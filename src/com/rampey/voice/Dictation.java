package com.rampey.voice;

import android.media.AudioRecord;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.SpeechRecognizer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * Voice typing for another app (the system speech recognizer): one utterance from a caller's audio stream or the mic,
 * Silero to find where speech ends, then Whisper on the whole clip in the requested language. Audio lives in memory
 * for one request only; nothing is kept or logged except timing metadata.
 */
public final class Dictation {
    /** Events of one request, on the main thread. None arrive after {@link #cancel}. */
    public interface Sink {
        void ready();
        void speechStarted();
        void level(float db);
        void speechEnded();
        void result(String text);
        /** A {@link SpeechRecognizer} ERROR_* code. */
        void error(int code);
    }

    /** Where the audio comes from: 16-bit mono PCM samples. */
    public interface Source {
        /** Fills buf; the count read, or -1 at the end of the stream. */
        int read(short[] buf) throws IOException;
        void close();
    }

    static final String TAG = "MaterialTvDictation";
    private static final int RATE = 16000;
    private static final long FIRST_WORDS_MS = 6000, MAX_MS = 15000, QUIET_MS = 300, MIN_SPEECH_MS = 200;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final File dir;
    private final Sink sink;
    private final String lang;
    private volatile boolean active = true, finishRequested;

    public Dictation(File modelDir, String lang, Sink sink) {
        this.dir = modelDir;
        this.lang = lang;
        this.sink = sink;
    }

    /** "en-US" -> "en", "in"/"in-ID"/"id-ID" -> "id" (Android's legacy code for Indonesian); null if unsupported. */
    public static String language(String tag) {
        return DictationText.language(tag);
    }

    /** A Whisper model and its tokens are in dir. */
    public static boolean installed(File dir) {
        return LocalSpeech.installed(dir, Hear.Model.WHISPER);
    }

    /** Loads Whisper (blocking; once per process). */
    public static void preload(File dir) {
        LocalSpeech.get(dir, Hear.Model.WHISPER);
    }

    /** Frees the model. Not while a request runs. */
    public static void unload() {
        LocalSpeech.unload();
    }

    /** A stream of 16-bit little-endian mono PCM from the caller (closed with the request). */
    public static Source pipe(ParcelFileDescriptor fd) {
        InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fd);
        return new Source() {
            private final byte[] bytes = new byte[RATE / 50 * 2];
            private int carry = -1;
            @Override public int read(short[] buf) throws IOException {
                int want = Math.min(buf.length * 2, bytes.length), got = 0;
                if (carry >= 0) bytes[got++] = (byte) carry;
                carry = -1;
                int n = in.read(bytes, got, want - got);
                if (n < 0 && got == 0) return -1;
                got += Math.max(0, n);
                if ((got & 1) == 1) carry = bytes[--got] & 0xff;
                for (int i = 0; i < got / 2; i++) buf[i] = (short) ((bytes[2 * i] & 0xff) | (bytes[2 * i + 1] << 8));
                return got / 2;
            }
            @Override public void close() {
                try { in.close(); } catch (IOException ignored) { }
            }
        };
    }

    /** A started 16-bit mono recording. */
    public static Source mic(AudioRecord rec) {
        return new Source() {
            @Override public int read(short[] buf) {
                int n = rec.read(buf, 0, buf.length);
                return n < 0 ? -1 : n;
            }
            @Override public void close() {
                try { rec.stop(); } catch (RuntimeException ignored) { }
                rec.release();
            }
        };
    }

    /** Starts the request on its own thread. rate: the source's sample rate. */
    public void start(Source source, int rate, String sourceName) {
        new Thread(() -> run(source, rate, sourceName), "dictation").start();
    }

    /** The caller stopped listening (key released): end capture now and transcribe what was said. */
    public void finish() {
        finishRequested = true;
    }

    /** Drop the request: no more events. */
    public void cancel() {
        active = false;
    }

    private void post(Runnable r) {
        MAIN.post(() -> { if (active) r.run(); });
    }

    private void fail(int code) {
        MAIN.post(() -> {
            if (!active) return;
            active = false;
            sink.error(code);
        });
    }

    private void run(Source source, int rate, String sourceName) {
        long started = SystemClock.elapsedRealtime();
        // Load in parallel with capture; LocalSpeech.get is synchronized, so the transcription below waits for it.
        post(sink::ready);   // the stream is already flowing; nothing is lost while the detector loads
        boolean model = installed(dir);
        if (model) new Thread(() -> preload(dir), "whisper-load").start();
        com.k2fsa.sherpa.onnx.Vad vad = rate == RATE ? LocalSpeech.newVad(dir) : null;
        int frame = Math.max(1, rate / 50);
        short[] buf = new short[frame];
        short[] all = new short[rate * 4];
        int count = 0;
        float[] window = new float[512];
        int fill = 0;
        long vadSamples = 0, firstSpeech = -1, lastSpeech = -1, speechMs = 0;
        double peak = -90;
        double[] levels = new double[(int) (MAX_MS / 20) + 2];
        int frames = 0;
        long lastLevelAt = 0;
        boolean eof = false, stopped = false, timeout = false;
        String failure = null;
        try {
            while (active) {
                if (finishRequested) { stopped = true; break; }
                int n = source.read(buf);
                if (n < 0) { eof = true; break; }
                if (n == 0) continue;
                if (count + n > all.length) all = Arrays.copyOf(all, all.length * 2);
                System.arraycopy(buf, 0, all, count, n);
                count += n;
                double sum = 0;
                for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                double db = 10 * Math.log10(sum / n / (32768.0 * 32768.0) + 1e-12);
                if (frames < levels.length) levels[frames++] = db;
                if (vad != null) {
                    for (int i = 0; i < n; i++) {
                        window[fill++] = buf[i] / 32768f;
                        if (fill == window.length) {
                            vad.acceptWaveform(window);
                            vadSamples += fill;
                            fill = 0;
                            if (vad.isSpeechDetected()) {
                                if (firstSpeech < 0) {
                                    firstSpeech = vadSamples - window.length;
                                    post(sink::speechStarted);
                                }
                                lastSpeech = vadSamples;
                                speechMs += window.length * 1000L / RATE;
                            }
                            while (!vad.empty()) vad.pop();
                        }
                    }
                }
                if (firstSpeech >= 0) peak = Math.max(peak, db);
                long now = SystemClock.elapsedRealtime();
                if (now - lastLevelAt >= 100) {
                    lastLevelAt = now;
                    final float level = (float) db;
                    post(() -> sink.level(level));
                }
                long audioMs = count * 1000L / rate;
                if (vad != null && firstSpeech >= 0 && speechMs >= MIN_SPEECH_MS
                        && (count - lastSpeech) * 1000L / rate > QUIET_MS) break;
                if (vad != null && firstSpeech < 0 && audioMs > FIRST_WORDS_MS) { timeout = true; break; }
                if (audioMs > MAX_MS) break;
            }
        } catch (IOException | RuntimeException e) {
            failure = e.getClass().getSimpleName();
        } finally {
            source.close();
            if (vad != null) vad.release();
        }
        long captureMs = SystemClock.elapsedRealtime() - started;
        if (!active) return;
        post(sink::speechEnded);
        double floor = percentile(levels, frames, 0.1);
        String stats = "src=" + sourceName + " rate=" + rate + " lang=" + lang + " audio_ms=" + (count * 1000L / Math.max(1, rate))
                + " capture_ms=" + captureMs + " speech_ms=" + speechMs + " peak=" + Math.round(peak)
                + " floor=" + Math.round(floor) + " vad=" + (vad != null) + " eof=" + eof + " stop=" + stopped;
        if (failure != null) { log(stats, "error_audio:" + failure); fail(SpeechRecognizer.ERROR_AUDIO); return; }
        if (count == 0) { log(stats, "no_audio"); fail(SpeechRecognizer.ERROR_AUDIO); return; }
        if (timeout || (vad != null && firstSpeech < 0)) { log(stats, "no_speech"); fail(SpeechRecognizer.ERROR_SPEECH_TIMEOUT); return; }
        if (!model) { log(stats, "no_model"); fail(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE); return; }
        long waitStart = SystemClock.elapsedRealtime();
        preload(dir);
        long waitMs = SystemClock.elapsedRealtime() - waitStart;
        if (LocalSpeech.peekOffline() == null) { log(stats, "model_failed"); fail(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE); return; }
        float[] samples = new float[count];
        for (int i = 0; i < count; i++) samples[i] = all[i] / 32768f;
        if (rate != RATE) samples = resample(samples, rate);
        long from = firstSpeech < 0 ? 0 : firstSpeech, to = lastSpeech < 0 ? samples.length : lastSpeech;
        String text;
        long transcribeMs;
        try {
            OfflineHearing.Decoded d = OfflineHearing.decode(samples, from, to, vad == null ? count * 1000L / rate : speechMs,
                    peak, floor, dir, true, () -> active, lang);
            text = DictationText.clean(d.text, speechMs);
            transcribeMs = d.transcribeMs;
        } catch (RuntimeException | LinkageError e) {
            log(stats, "transcribe_failed:" + e.getClass().getSimpleName());
            fail(SpeechRecognizer.ERROR_CLIENT);
            return;
        }
        if (!active) return;
        log(stats + " load_ms=" + LocalSpeech.loadMs + " wait_ms=" + waitMs + " transcribe_ms=" + transcribeMs
                + " total_ms=" + (SystemClock.elapsedRealtime() - started) + " chars=" + text.length(), text.isEmpty() ? "no_match" : "ok");
        if (text.isEmpty()) { fail(SpeechRecognizer.ERROR_NO_MATCH); return; }
        final String out = text;
        MAIN.post(() -> {
            if (!active) return;
            active = false;
            sink.result(out);
        });
    }

    private static void log(String stats, String result) {
        android.util.Log.i(TAG, "dictation " + stats + " result=" + result);
    }

    private static double percentile(double[] v, int n, double p) {
        if (n == 0) return -90;
        double[] s = Arrays.copyOf(v, n);
        Arrays.sort(s);
        return s[(int) Math.min(n - 1, Math.floor(n * p))];
    }

    /** Linear resampling to 16 kHz (enough for speech). */
    private static float[] resample(float[] x, int rate) {
        int n = (int) ((long) x.length * RATE / rate);
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            double pos = (double) i * rate / RATE;
            int j = (int) pos;
            double f = pos - j;
            float a = x[Math.min(j, x.length - 1)], b = x[Math.min(j + 1, x.length - 1)];
            y[i] = (float) (a + (b - a) * f);
        }
        return y;
    }
}
