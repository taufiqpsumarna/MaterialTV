package com.rampey.dictationprobe;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.SpeechRecognizer;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.ArrayList;

/**
 * am start -n com.rampey.dictationprobe/.Probe --es wav clip.wav --es lang in [--ez system true] [--ez release true]
 * Streams files/<wav> (16 kHz 16-bit mono) in real time through a pipe in Google's audio extra, like Google TV's
 * keyboard, and logs each callback under the tag DictationProbe. system=true uses the default recognizer setting;
 * release=true calls stopListening when the clip ends (a released key).
 */
public class Probe extends Activity {
    private static final String TAG = "DictationProbe";
    private SpeechRecognizer recognizer;
    private long t0;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        String wav = in.getStringExtra("wav"), lang = in.getStringExtra("lang");
        boolean system = in.getBooleanExtra("system", false), release = in.getBooleanExtra("release", false);
        try {
            File f = new File(getExternalFilesDir(null), wav);
            byte[] all = new byte[(int) f.length()];
            try (FileInputStream s = new FileInputStream(f)) { int o = 0; while (o < all.length) o += s.read(all, o, all.length - o); }
            int data = 44;
            for (int i = 12; i + 8 < all.length; ) {   // find the "data" chunk
                int size = (all[i + 4] & 0xff) | (all[i + 5] & 0xff) << 8 | (all[i + 6] & 0xff) << 16 | (all[i + 7] & 0xff) << 24;
                if (all[i] == 'd' && all[i + 1] == 'a' && all[i + 2] == 't' && all[i + 3] == 'a') { data = i + 8; break; }
                i += 8 + size;
            }
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            recognizer = system ? SpeechRecognizer.createSpeechRecognizer(this)
                    : SpeechRecognizer.createSpeechRecognizer(this, new ComponentName("com.rampey.materialtv", "com.rampey.materialtv.AssistRecognitionService"));
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) { log("ready"); }
                @Override public void onBeginningOfSpeech() { log("begin"); }
                @Override public void onRmsChanged(float v) { }
                @Override public void onBufferReceived(byte[] b) { }
                @Override public void onEndOfSpeech() { log("end"); }
                @Override public void onError(int e) { log("error " + e); finishSoon(); }
                @Override public void onResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    log("results " + r);
                    finishSoon();
                }
                @Override public void onPartialResults(Bundle b) { log("partial " + b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)); }
                @Override public void onEvent(int t, Bundle b) { }
            });
            Intent rec = new Intent("android.speech.action.RECOGNIZE_SPEECH")
                    .putExtra("android.speech.extra.LANGUAGE", lang)
                    .putExtra("com.google.recognition.extra.AUDIO_SOURCE", pipe[0])
                    .putExtra("com.google.recognition.extra.EXTRA_AUDIO_SOURCE_NON_MIC", true)
                    .putExtra("com.google.recognition.extra.AUDIO_SOURCE_SAMPLING_RATE", 16000)
                    .putExtra("android.speech.extra.MAX_RESULTS", 1)
                    .putExtra("android.speech.extra.PARTIAL_RESULTS", true);
            final int start = data;
            new Thread(() -> {
                // The mic permission counts only once this activity is in front.
                SystemClock.sleep(800);
                runOnUiThread(() -> { t0 = SystemClock.elapsedRealtime(); recognizer.startListening(rec); });
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    for (int o = start; o < all.length; o += 640) {   // 20 ms frames, in real time
                        out.write(all, o, Math.min(640, all.length - o));
                        out.flush();
                        SystemClock.sleep(20);
                    }
                    // A second of room noise after the words, as a key is held a little past them.
                    byte[] quiet = new byte[640];
                    for (int i = 0; i < 50; i++) { out.write(quiet); SystemClock.sleep(20); }
                } catch (Exception e) {
                    log("pipe closed: " + e.getClass().getSimpleName());
                }
                log("audio sent");
                if (release) runOnUiThread(() -> recognizer.stopListening());
            }, "probe-audio").start();
        } catch (Exception e) {
            log("probe failed: " + e);
            finish();
        }
    }

    private void log(String what) {
        Log.i(TAG, "t=" + (SystemClock.elapsedRealtime() - t0) + "ms " + what);
    }

    private void finishSoon() {
        runOnUiThread(() -> { recognizer.destroy(); finish(); });
    }
}
