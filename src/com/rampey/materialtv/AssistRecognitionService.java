package com.rampey.materialtv;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextParams;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import com.rampey.voice.Dictation;
import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import java.util.TreeSet;

/**
 * The system speech recognizer for voice typing (Gboard's mic on Google TV).
 *
 * Google's own recognizer has offline packs for English and Indonesian, but Google TV's keyboard asks for Indonesian
 * with Android's legacy code "in", which the pack lookup rejects ("MDD does not support locale: id"), so Indonesian
 * only worked online. When Google's recognizer is installed this service passes each request to it unchanged except
 * for that code ("in" -> "id-ID"), so its offline packs serve both languages. Without it, on-device Whisper
 * (English or Indonesian; model pushed by install-whisper.sh) answers instead.
 *
 * Runs in its own process (":speech"). Also the recognizer Android requires for an assistant app.
 */
public class AssistRecognitionService extends RecognitionService {
    static final String TAG = "MaterialTvDictation";
    // Google TV's keyboard hands the remote's audio over in Google's own extras, not RecognizerIntent's.
    private static final String GOOGLE_AUDIO = "com.google.recognition.extra.AUDIO_SOURCE";
    private static final String GOOGLE_RATE = "com.google.recognition.extra.AUDIO_SOURCE_SAMPLING_RATE";
    private static final String GOOGLE_PACKAGE = "com.google.android.tts";
    private static final int RATE = 16000;
    private static final long UNLOAD_AFTER_MS = 3 * 60_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable unload = Dictation::unload;
    private Dictation current;
    private SpeechRecognizer relay;

    @Override protected void onStartListening(Intent intent, Callback cb) {
        main.removeCallbacks(unload);
        stopCurrent();
        String tag = intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE);
        ComponentName google = google();
        // Metadata only: which extras arrived (names, not values), never audio or text.
        Log.i(TAG, "start caller=" + cb.getCallingAttributionSource().getPackageName() + " language=" + tag
                + " engine=" + (google != null ? "google" : "whisper")
                + " extras=" + (intent.getExtras() == null ? "[]" : new TreeSet<>(intent.getExtras().keySet())));
        if (google != null) relay(google, intent, tag, cb);
        else whisper(intent, tag, cb);
    }

    @Override protected void onStopListening(Callback cb) {
        if (relay != null) relay.stopListening();
        if (current != null) current.finish();
    }

    @Override protected void onCancel(Callback cb) {
        stopCurrent();
        scheduleUnload();
    }

    @Override public void onDestroy() {
        stopCurrent();
        main.removeCallbacks(unload);
        super.onDestroy();
    }

    /** Google's speech recognizer, if installed and enabled. */
    private ComponentName google() {
        for (ResolveInfo r : getPackageManager().queryIntentServices(
                new Intent(RecognitionService.SERVICE_INTERFACE).setPackage(GOOGLE_PACKAGE), 0))
            return new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
        return null;
    }

    /** "in" / "in-ID" / "in_ID" -> "id-ID"; everything else unchanged. */
    static String googleLanguage(String tag) {
        if (tag == null) return null;
        String t = tag.trim().replace('_', '-');
        if (t.equalsIgnoreCase("in") || t.equalsIgnoreCase("in-ID")) return "id-ID";
        return tag;
    }

    private void relay(ComponentName google, Intent intent, String tag, Callback cb) {
        Intent forward = new Intent(intent);
        String language = googleLanguage(tag);
        if (language != null) {
            forward.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
            if (forward.hasExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE))
                forward.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language);
        }
        SpeechRecognizer r;
        try {
            r = SpeechRecognizer.createSpeechRecognizer(this, google);
        } catch (RuntimeException e) {
            Log.w(TAG, "google recognizer unavailable: " + e.getClass().getSimpleName());
            whisper(intent, tag, cb);
            return;
        }
        relay = r;
        r.setRecognitionListener(new RecognitionListener() {
            private boolean live() { return relay == r; }
            @Override public void onReadyForSpeech(Bundle b) { if (live()) call(() -> cb.readyForSpeech(b)); }
            @Override public void onBeginningOfSpeech() { if (live()) call(cb::beginningOfSpeech); }
            @Override public void onRmsChanged(float v) { if (live()) call(() -> cb.rmsChanged(v)); }
            @Override public void onBufferReceived(byte[] b) { if (live()) call(() -> cb.bufferReceived(b)); }
            @Override public void onEndOfSpeech() { if (live()) call(cb::endOfSpeech); }
            @Override public void onPartialResults(Bundle b) { if (live()) call(() -> cb.partialResults(b)); }
            @Override public void onSegmentResults(Bundle b) { if (live()) call(() -> cb.segmentResults(b)); }
            @Override public void onEndOfSegmentedSession() { if (live()) call(cb::endOfSegmentedSession); }
            @Override public void onLanguageDetection(Bundle b) { if (live()) call(() -> cb.languageDetection(b)); }
            @Override public void onEvent(int type, Bundle b) { }
            @Override public void onResults(Bundle b) {
                if (!live()) return;
                Log.i(TAG, "relay result language=" + language);
                end(r);
                call(() -> cb.results(b));
            }
            @Override public void onError(int code) {
                if (!live()) return;
                Log.i(TAG, "relay error " + code + " language=" + language);
                end(r);
                send(cb, code);
            }
        });
        r.startListening(forward);
    }

    private void end(SpeechRecognizer r) {
        if (relay == r) relay = null;
        r.destroy();
    }

    private void whisper(Intent intent, String tag, Callback cb) {
        String lang = Dictation.language(tag != null ? tag : Locale.getDefault().toLanguageTag());
        if (lang == null) { send(cb, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED); return; }
        Object audio = intent.getExtras() == null ? null : intent.getExtras().get(GOOGLE_AUDIO);
        if (audio == null && intent.getExtras() != null) audio = intent.getExtras().get(RecognizerIntent.EXTRA_AUDIO_SOURCE);
        int rate = intent.getIntExtra(GOOGLE_RATE, intent.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE));
        File dir = VoiceAssets.detector(this, new File(getExternalFilesDir(null), "asr"));
        Dictation.Source source;
        String sourceName;
        try {
            ParcelFileDescriptor fd = null;
            if (audio instanceof ParcelFileDescriptor) fd = (ParcelFileDescriptor) audio;
            else if (audio instanceof Uri) fd = getContentResolver().openFileDescriptor((Uri) audio, "r");
            if (fd != null) {
                source = Dictation.pipe(fd);
                sourceName = "pipe";
            } else {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    send(cb, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
                    return;
                }
                // Blame the caller for the mic, with this service as its proxy.
                Context attributed = createContext(new ContextParams.Builder()
                        .setNextAttributionSource(cb.getCallingAttributionSource()).build());
                AudioRecord rec = new AudioRecord.Builder().setContext(attributed)
                        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                        .setBufferSizeInBytes(Math.max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                                AudioFormat.ENCODING_PCM_16BIT), RATE * 2)).build();
                rec.startRecording();
                source = Dictation.mic(rec);
                sourceName = "mic";
                rate = RATE;
            }
        } catch (Exception | LinkageError e) {
            Log.w(TAG, "audio unavailable: " + e.getClass().getSimpleName());
            send(cb, SpeechRecognizer.ERROR_AUDIO);
            return;
        }
        Dictation[] self = new Dictation[1];
        self[0] = new Dictation(dir, lang, new Dictation.Sink() {
            @Override public void ready() { call(() -> cb.readyForSpeech(new Bundle())); }
            @Override public void speechStarted() { call(cb::beginningOfSpeech); }
            @Override public void level(float db) { call(() -> cb.rmsChanged((db + 60) / 4)); }
            @Override public void speechEnded() { call(cb::endOfSpeech); }
            @Override public void result(String text) {
                done(self[0]);
                Bundle b = new Bundle();
                ArrayList<String> list = new ArrayList<>();
                list.add(text);
                b.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, list);
                b.putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, new float[]{1f});
                call(() -> cb.results(b));
            }
            @Override public void error(int code) {
                done(self[0]);
                send(cb, code);
            }
        });
        current = self[0];
        current.start(source, rate, sourceName);
    }

    private void stopCurrent() {
        if (current != null) current.cancel();
        current = null;
        if (relay != null) {
            SpeechRecognizer r = relay;
            relay = null;
            r.cancel();
            r.destroy();
        }
    }

    private void done(Dictation d) {
        if (d != null && d == current) current = null;
        scheduleUnload();
    }

    private void scheduleUnload() {
        main.removeCallbacks(unload);
        main.postDelayed(unload, UNLOAD_AFTER_MS);
    }

    private interface Remote { void run() throws Exception; }

    private static void call(Remote r) {
        try { r.run(); } catch (Exception ignored) { }   // the caller went away
    }

    private static void send(Callback cb, int code) {
        call(() -> cb.error(code));
    }
}
