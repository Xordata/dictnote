package world.xor.dictnote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.MediaRecorder;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

// Движок + диктовка живут здесь: сворачивание/потеря фокуса диктовку НЕ прерывает
// (foreground-сервис типа microphone — иначе Android 9+ глушит микрофон в фоне).
// Канон текста — здесь же; Activity — лишь «приставка отображения».
public class DictService extends Service implements Dictation.Callback, FileTrans.Preparer {
    public static final String ACTION_STOP = "world.xor.dictnote.STOP";
    static final String CHANNEL = "dictation";
    static final int NOTIF = 1;

    public interface Listener {
        void onDisplay(String full, int partialStart);
        void onState(boolean recording, String status);
        void onLevel(int rms);
        void onEngine(boolean ready, String err);
        void onLang(String code, double p);
        void onWarn(String msg);
    }

    static volatile Listener listener;
    static volatile DictService instance;

    public class LocalBinder extends Binder {
        public DictService getService() { return DictService.this; }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());

    long models, lid;
    String currentPack = "";
    volatile String lastLangCode = "ru";
    volatile double lastLangProb = -1;
    volatile boolean engineReady;
    final StringBuilder text = new StringBuilder();
    int sessionStart;
    String partial = "";
    volatile boolean recording;
    Dictation dict;
    ModelManager mm;
    String status = "Загрузка модели…";
    volatile boolean fileBusy;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        mm = new ModelManager(this);
        TranslManager.init(this);
        tts = new TtsHelper(this);
        makeChannel();
        restoreNote();
        initEngine();
    }

    @Override
    public IBinder onBind(Intent i) { return binder; }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i != null && ACTION_STOP.equals(i.getAction())) stopDictation();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (tts != null) tts.shutdown();
        if (dict != null) dict.stop();
        saveNote();
        if (models != 0) { Native.nativeFreeModels(models); models = 0; }
        if (lid != 0) { Native.nativeFreeLid(lid); lid = 0; }
        instance = null;
        super.onDestroy();
    }

    // ---------------- движок ----------------

    void initEngine() {
        new Thread(new Runnable() {
            public void run() {
                long t0 = System.currentTimeMillis();
                try {
                    mm.extractIfNeeded();
                    models = Native.nativeLoadModels(
                            mm.file("en-ru-uk.tzf").getAbsolutePath(),
                            mm.file("silero_vad.onnx").getAbsolutePath(),
                            mm.file("tinypar.tpar").getAbsolutePath());
                    currentPack = "en-ru-uk.tzf";
                    try {
                        lid = Native.nativeLidLoad(mm.file("tinylid.bin").getAbsolutePath(),
                                mm.file("silero_vad.onnx").getAbsolutePath());
                    } catch (Exception e) { lid = 0; }
                    engineReady = true;
                    status = "Готов";
                    L.d("engine ok in " + (System.currentTimeMillis() - t0) + " ms, langs="
                            + String.join(",", Native.nativeLangs(models)));
                    fireEngine(true, null);
                } catch (Exception e) {
                    L.e("engine fail", e);
                    status = "Ошибка движка: " + e.getMessage();
                    fireEngine(false, e.getMessage());
                }
            }
        }, "engine-init").start();
    }

    // ---------------- диктовка ----------------

    public boolean isRecording() { return recording; }
    public boolean isEngineReady() { return engineReady; }

    // закрыть сервис, когда Activity отвязалась и ничего не обрабатывается
    public void maybeStop() {
        if (!recording && !fileBusy) stopSelf();
    }

    // ---- обеспечение модели для языка: из текущей -> переключить -> докачать при нужде ----
    public synchronized long prepare(String code) throws Exception {
        if (models != 0 && langInModels(code)) return models;
        ModelManager.Pack p = mm.packFor(code);
        if (p == null) throw new Exception("неизвестный язык: " + code);
        L.d("prepare(" + code + ") -> pack " + p.file + (mm.file(p.file).exists() ? " (есть)" : " (скачать)"));
        if (!mm.file(p.file).exists()) {
            status = "Скачиваю модель " + p.file + "…";
            fireState();
            mm.downloadSync(p.file);
        }
        if (models != 0) Native.nativeFreeModels(models);
        models = Native.nativeLoadModels(
                mm.file(p.file).getAbsolutePath(),
                mm.file("silero_vad.onnx").getAbsolutePath(),
                mm.file("tinypar.tpar").getAbsolutePath());
        currentPack = p.file;
        return models;
    }

    boolean langInModels(String code) {
        String[] langs = Native.nativeLangs(models);
        if (langs == null) return false;
        for (String l : langs) if (l.equalsIgnoreCase(code)) return true;
        return false;
    }

    int audioSource() {
        int[] SRC = {
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.UNPROCESSED,
        };
        int i = getSharedPreferences("prefs", 0).getInt("audiosrc", 0);
        return SRC[Math.max(0, Math.min(SRC.length - 1, i))];
    }
    public String getStatus() { return status; }
    public String getDisplayText() {
        if (partial.isEmpty()) return text.toString();
        String sep = (text.length() > 0 && text.charAt(text.length() - 1) != ' ' && text.charAt(text.length() - 1) != '\n') ? " " : "";
        return text + sep + partial;
    }
    public int getPartialStart() {
        if (partial.isEmpty()) return -1;
        String d = getDisplayText();
        return d.length() - partial.length();
    }

    public void startDictation(String lang) {
        if (recording || !engineReady) return;
        // шапка сессии: таймкоды новой диктовки считаются с нуля — отделяем заголовком.
        // в режиме «диалога» (commitSink) шапку пишет TransactActivity — один раз на сессию
        if (commitSink == null) {
            if (text.length() > 0) {
                if (text.charAt(text.length() - 1) != '\n') text.append("\n");
                text.append("\n\n"); // две пустые строки перед сообщением
            }
            text.append("Диктовка начата ")
                    .append(new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                            .format(new java.util.Date()))
                    .append("\n");
        }
        sessionStart = text.length();
        partial = "";
        recording = true;
        status = "Диктовка…";
        startForegroundNotif();
        dict = new Dictation(lid, lang, mm.allCodes(), audioSource(), this);
        dict.start();
        fireState();
    }

    public void stopDictation() {
        if (dict != null) dict.stop();
    }

    // колбэки дикт-потока (приходят НЕ из UI-потока) -> переносим в main
    public void onEvents(final JSONArray ev) {
        main.post(new Runnable() { public void run() { applyEvents(ev); pushDisplay(); } });
    }

    // «двусторонняя» активити перехватывает коммиты себе (не в заметку)
    public volatile java.util.function.Consumer<String> commitSink;
    volatile long lastLagWarnMs; // предупреждение «телефон не успевает» — не чаще раза в 30 с
    TtsHelper tts;               // озвучка перевода в живом режиме
    volatile boolean ttsWarned;  // «нет голоса» — один раз за сессию

    // живой перевод: каждый коммит сразу в очередь переводчика, результат — «↳ ...»
    void maybeLiveTranslate(final String t) {
        final SharedPreferences sp = getSharedPreferences("prefs", 0);
        if (!sp.getBoolean("liveTransl", false)) return;
        final String pair = sp.getString("translPair", "ru-en");
        if (!new TranslManager(this).pairComplete(pair)) return;
        final String src = "auto".equals(sp.getString("lang", "ru")) ? lastLangCode : sp.getString("lang", "ru");
        final long t0 = System.currentTimeMillis();
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String tr = TranslManager.translate(pair, src, t);
                    final long lag = System.currentTimeMillis() - t0;
                    main.post(new Runnable() {
                        public void run() {
                            appendToText("\n↳ " + tr); saveNote(); pushDisplay();
                            // озвучка на язык-получатель (вторая половина пары относительно src)
                            if (tts != null && tts.enabled()) {
                                String[] ps = pair.split("-");
                                String dst = src.equals(ps[0]) ? ps[1] : ps[0];
                                if (!tts.speak(tr, dst) && !ttsWarned) {
                                    ttsWarned = true;
                                    Toast.makeText(DictService.this, "Нет голоса TTS для языка перевода — добавьте его в настройках телефона (Синтез речи)", Toast.LENGTH_LONG).show();
                                }
                            }
                            // очередь живого перевода отстала больше чем на 8 с — предупредить (не чаще раза в 30 с)
                            long now = System.currentTimeMillis();
                            if (lag > 8000 && now - lastLagWarnMs > 30000) {
                                lastLagWarnMs = now;
                                Toast.makeText(DictService.this,
                                        "⚠ Телефон не успевает: перевод отстаёт от речи. Говорите короче или выключите «⚡ Переводить сразу»",
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (Exception e) {
                    L.e("live translate", e);
                }
            }
        }, "live-transl").start();
    }

    public void appendNoteText(final String s) {
        main.post(new Runnable() {
            public void run() { appendToText(s); saveNote(); pushDisplay(); }
        });
    }

    // заголовок сессии в заметку (для «Переговоров») — с абзацным отступом, как у диктовок
    public void appendNoteHeader(final String title) {
        main.post(new Runnable() {
            public void run() {
                if (text.length() > 0) {
                    if (text.charAt(text.length() - 1) != '\n') text.append("\n");
                    text.append("\n\n");
                }
                text.append(title).append("\n");
                saveNote();
                pushDisplay();
            }
        });
    }

    public void onLevel(final int rms) {
        Listener l = listener;
        if (l != null) l.onLevel(rms);
    }

    public void onLangDetected(final String code, final double p) {
        main.post(new Runnable() {
            public void run() {
                lastLangCode = code;
                lastLangProb = p;
                status = "Диктовка…";
                fireState();
                Listener l = listener;
                if (l != null) l.onLang(code, p);
            }
        });
    }

    public void onWarn(final String msg) {
        main.post(new Runnable() {
            public void run() {
                status = msg;
                fireState();
                Listener l = listener;
                if (l != null) l.onWarn(msg);
            }
        });
    }

    public void onDone(final String err) {
        main.post(new Runnable() {
            public void run() {
                partial = "";
                recording = false;
                status = err == null ? "Готов" : "Ошибка: " + err;
                saveNote();
                stopForeground(true);
                fireState();
                pushDisplay();
                dict = null;
            }
        });
    }

    // ---------------- текст: события движка -> канон (с таймкодами по настройке) ----------------

    boolean times() {
        return getSharedPreferences("prefs", 0).getBoolean("times", false);
    }

    boolean tsNewline() {
        return getSharedPreferences("prefs", 0).getBoolean("tsNewline", false);
    }

    void applyEvents(JSONArray ev) {
        try {
            boolean withTime = times();
            for (int i = 0; i < ev.length(); i++) {
                JSONObject o = ev.getJSONObject(i);
                String type = o.optString("type");
                if (type.equals("commit")) {
                    String t = wordsText(o, "words");
                    if (t.isEmpty()) continue;
                    if (commitSink != null) { commitSink.accept(t); continue; }
                    // переводим БЕЗ таймкод-префикса: «(0:03)» на входе модели
                    // провоцирует поток скобок/двоеточий вместо перевода
                    final String forTransl = t;
                    if (withTime) {
                        double st = firstStart(o, "words");
                        if (st >= 0) t = "(" + fmtT(st) + ")" + (tsNewline() ? "\n" : " ") + t;
                    }
                    partial = "";
                    appendToText(t);
                    maybeLiveTranslate(forTransl);
                } else if (type.equals("replace")) {
                    if (commitSink != null) continue; // «диалог» не переживает replace — коммиты уже в окне
                    String t = withTime ? paraWithTimes(o, "words", tsNewline()) : wordsText(o, "words");
                    partial = "";
                    text.setLength(Math.min(sessionStart, text.length()));
                    appendToText(t);
                } else if (type.equals("partial")) {
                    partial = (wordsText(o, "open") + " " + wordsText(o, "tail")).trim();
                }
            }
        } catch (Exception ignored) { }
    }

    void appendToText(String t) {
        if (t.isEmpty()) return;
        if (text.length() > 0) {
            char last = text.charAt(text.length() - 1);
            if (last != ' ' && last != '\n' && !t.startsWith("\n")) {
                // при «таймкод с новой строки» новый сегмент начинается с новой строки,
                // иначе таймкод приклеивается хвостом к предыдущему тексту
                text.append(tsNewline() && t.startsWith("(") ? "\n" : " ");
            }
        }
        text.append(t);
    }

    // текст replace-события с таймкодами: абзацы размечены маркером \n\n в тексте слова (порт DictNote.cs ParaWithTimes)
    static String paraWithTimes(JSONObject o, String key, boolean nl) throws Exception {
        JSONArray a = o.optJSONArray(key);
        if (a == null) return "";
        StringBuilder para = new StringBuilder();
        double paraStart = -1;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < a.length(); i++) {
            JSONObject w = a.getJSONObject(i);
            String s = w.optString("text", "");
            if (s.isEmpty()) continue;
            if (paraStart < 0 && w.has("start")) paraStart = w.getDouble("start");
            if (s.contains("\n\n")) {
                para.append(s.replace("\n\n", " "));
                String p = para.toString().trim();
                if (p.length() > 0) {
                    if (out.length() > 0) out.append("\n\n");
                    if (paraStart >= 0) out.append("(").append(fmtT(paraStart)).append(nl ? ")\n" : ") ");
                    out.append(p);
                }
                para.setLength(0);
                paraStart = -1;
            } else {
                if (para.length() > 0) para.append(' ');
                para.append(s);
            }
        }
        String last = para.toString().trim();
        if (last.length() > 0) {
            if (out.length() > 0) out.append("\n\n");
            if (paraStart >= 0) out.append("(").append(fmtT(paraStart)).append(nl ? ")\n" : ") ");
            out.append(last);
        }
        return out.toString();
    }

    static double firstStart(JSONObject o, String key) throws Exception {
        JSONArray a = o.optJSONArray(key);
        if (a == null || a.length() == 0) return -1;
        return a.getJSONObject(0).optDouble("start", -1);
    }

    static String fmtT(double s) {
        int t = (int) (s + 0.5);
        if (t >= 3600) return String.format("%d:%02d:%02d", t / 3600, (t / 60) % 60, t % 60);
        return String.format("%d:%02d", t / 60, t % 60);
    }

    static String wordsText(JSONObject o, String key) throws Exception {
        JSONArray a = o.optJSONArray(key);
        if (a == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length(); i++) {
            String t = a.getJSONObject(i).optString("text", "");
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(t);
        }
        return sb.toString();
    }

    // результат расшифровки файла — тоже в канон
    public void appendFileText(final String s) {
        main.post(new Runnable() {
            public void run() {
                partial = "";
                appendToText(s);
                saveNote();
                pushDisplay();
            }
        });
    }

    // правка пользователем (когда диктовка не идёт) — канон за ним
    public void setUserText(String s) {
        if (recording) return;
        text.setLength(0);
        text.append(s);
        partial = "";
    }

    public void clearText() {
        text.setLength(0);
        partial = "";
        sessionStart = 0;
        saveNote();
        pushDisplay();
    }

    // ---------------- отображение/состояние в Activity ----------------

    void pushDisplay() {
        Listener l = listener;
        if (l != null) l.onDisplay(getDisplayText(), getPartialStart());
    }

    void fireState() {
        Listener l = listener;
        if (l != null) l.onState(recording, status);
    }

    void fireEngine(boolean ok, String err) {
        Listener l = listener;
        if (l != null) l.onEngine(ok, err);
    }

    // ---------------- уведомление ----------------

    void makeChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Диктовка", NotificationManager.IMPORTANCE_LOW);
                nm.createNotificationChannel(ch);
            }
        }
    }

    void startForegroundNotif() {
        Intent stop = new Intent(this, DictService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent pi = PendingIntent.getService(this, 0, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setContentTitle("DictNote — диктовка")
         .setContentText("Идёт распознавание речи")
         .setSmallIcon(android.R.drawable.ic_btn_speak_now)
         .addAction(new Notification.Action.Builder(null, "Стоп", pi).build());
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else
            startForeground(NOTIF, n);
    }

    // ---------------- автосохранение ----------------

    File noteFile() { return new File(getFilesDir(), "note.txt"); }

    public void saveNote() {
        try {
            FileOutputStream fo = new FileOutputStream(noteFile());
            fo.write(text.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Exception ignored) { }
    }

    void restoreNote() {
        try {
            File f = noteFile();
            if (!f.exists()) return;
            FileInputStream fi = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = fi.read(b, off, b.length - off);
                if (n <= 0) break;
                off += n;
            }
            fi.close();
            text.append(new String(b, 0, off, "UTF-8"));
        } catch (Exception ignored) { }
    }
}
