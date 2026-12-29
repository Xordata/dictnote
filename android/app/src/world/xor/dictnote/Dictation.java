package world.xor.dictnote;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;

import org.json.JSONArray;

import java.util.Arrays;

// Поток диктовки: AudioRecord 16 кГц моно -> tinyasr session -> события JSON в колбэк.
// "auto": первые 3.5 с буферизуются, язык определяется tinylid'ом (p < 0.75 -> ru), как в Windows-версии.
// Модель языка (в т.ч. докачку) обеспечивает cb.prepare(code) — см. DictService.prepare.
public final class Dictation implements Runnable {
    public static final int SR = 16000;
    static final int CHUNK = 1600; // 100 мс

    public interface Callback {
        void onEvents(JSONArray events);
        void onLevel(int rms0to100);
        void onLangDetected(String code, double p);
        void onWarn(String msg);
        void onDone(String err);
        // убедиться, что языковая модель загружена (скачает при необходимости); возвращает handle models
        long prepare(String code) throws Exception;
    }

    private final long lid;          // 0 = нет tinylid
    private final String lang;       // код или "auto"
    private final String candidates; // для auto
    private final int source;        // MediaRecorder.AudioSource.*
    private final Callback cb;
    private volatile boolean stop;
    private Thread th;

    public Dictation(long lid, String lang, String candidates, int source, Callback cb) {
        this.lid = lid;
        this.lang = lang;
        this.candidates = candidates;
        this.source = source;
        this.cb = cb;
    }

    public void start() {
        th = new Thread(this, "dictation");
        th.start();
    }

    public void stop() { stop = true; }

    public void join() {
        try { if (th != null) th.join(5000); } catch (InterruptedException ignored) { }
    }

    public void run() {
        int big = Native.nativePinBigCores();
        L.d("dictation start: lang=" + lang + " bigCores=" + big + " src=" + source);
        String err = null;
        long session = 0;
        AudioRecord ar = null;
        try {
            int minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf < CHUNK * 2) minBuf = CHUNK * 2;
            // буфер с запасом на 15 с: re-decode конца предложения блокирует push на ~1-2 с,
            // с маленьким буфером Android молча сливает речь (те самые «промахи»)
            int bufBytes = Math.max(minBuf * 2, SR * 2 * 15);
            int src = source;
            if (src == MediaRecorder.AudioSource.UNPROCESSED && Build.VERSION.SDK_INT < 24)
                src = MediaRecorder.AudioSource.VOICE_RECOGNITION;
            ar = openMic(src, bufBytes);
            if (ar == null) {
                if (src != MediaRecorder.AudioSource.VOICE_RECOGNITION) {
                    cb.onWarn("источник не поддерживается — беру обычный микрофон");
                    ar = openMic(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufBytes);
                }
                if (ar == null) throw new Exception("микрофон недоступен");
            }
            ar.startRecording();
            try { L.d("mic buffer: requested " + bufBytes / 2 / SR + "s, got "
                    + (android.os.Build.VERSION.SDK_INT >= 26 ? ar.getBufferSizeInFrames() / SR : -1) + "s"); }
            catch (Exception ignored) { }

            boolean needAuto = "auto".equals(lang);
            float[] autoBuf = needAuto ? new float[(int) (SR * 3.5)] : null;
            int autoN = 0;
            if (!needAuto) {
                long models = cb.prepare(lang);
                Native.nativeSetThreads(models, big);
                session = Native.nativeSessionNew(models, lang, true);
            }

            short[] sbuf = new short[CHUNK];
            float[] fbuf = new float[CHUNK];
            long startNs = 0, samples = 0;
            boolean lagWarned = false;
            while (!stop) {
                int n = ar.read(sbuf, 0, CHUNK);
                if (n == 0) continue;
                if (n < 0) { err = "ошибка чтения микрофона " + n; break; }
                if (startNs == 0) startNs = System.nanoTime();
                samples += n;
                // сторож: реальные часы ушли дальше обработанного аудио глубже буфера => речь теряется
                if (!lagWarned) {
                    long wallNs = System.nanoTime() - startNs;
                    if (wallNs - samples * 1_000_000_000L / SR > 8_000_000_000L) {
                        lagWarned = true;
                        cb.onWarn("распознавание не успевает за речью — часть звука теряется");
                    }
                }
                long acc = 0;
                for (int i = 0; i < n; i++) { acc += (long) sbuf[i] * sbuf[i]; fbuf[i] = sbuf[i] / 32768f; }
                int rms = (int) Math.min(100, Math.sqrt((double) acc / n) / 8000.0 * 100.0);
                cb.onLevel(rms);

                if (needAuto) {
                    int room = autoBuf.length - autoN;
                    int c = Math.min(room, n);
                    System.arraycopy(fbuf, 0, autoBuf, autoN, c);
                    autoN += c;
                    if (autoN < autoBuf.length) continue;
                    String use = "ru";
                    double p = 0;
                    if (lid != 0) {
                        String det = Native.nativeLidDetect(lid, Arrays.copyOf(autoBuf, autoN), candidates);
                        if (det != null) {
                            String[] parts = det.split(" ");
                            use = parts[0];
                            p = Double.parseDouble(parts[1]);
                            if (p < 0.75) use = "ru";
                        }
                    }
                    cb.onLangDetected(use, p);
                    long models = cb.prepare(use);
                    Native.nativeSetThreads(models, big);
                    session = Native.nativeSessionNew(models, use, true);
                    String j = Native.nativeSessionPush(session, autoBuf);
                    if (j != null) cb.onEvents(new JSONArray(j));
                    needAuto = false;
                    continue;
                }
                String j = Native.nativeSessionPush(session, fbuf);
                if (j != null) cb.onEvents(new JSONArray(j));
            }
        } catch (Throwable t) {
            err = t.getMessage() == null ? t.toString() : t.getMessage();
            L.e("dictation aborted", t);
        } finally {
            if (ar != null) {
                try { ar.stop(); } catch (Exception ignored) { }
                ar.release();
            }
            if (session != 0) {
                String j = Native.nativeSessionFinish(session);
                if (j != null) {
                    try { cb.onEvents(new JSONArray(j)); } catch (Exception ignored) { }
                }
                Native.nativeSessionFree(session);
            }
            cb.onDone(err);
            L.d("dictation done err=" + err);
        }
    }

    static AudioRecord openMic(int src, int minBuf) {
        try {
            AudioRecord ar = new AudioRecord(src, SR, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, minBuf * 2);
            if (ar.getState() != AudioRecord.STATE_INITIALIZED) { ar.release(); return null; }
            return ar;
        } catch (Exception e) { return null; }
    }
}
