package world.xor.dictnote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Перевод (OPUS/Marian через candle в libdictnote_jni.so).
// Пак = пара папок <src>-<tgt> и <tgt>-<src> в filesDir/transl/, качается ВСЕГДА пара, с прогрессом.
// Зеркало: настройка translMirror (пусто = DEFAULT_MIRROR).
public final class TranslManager {
    public static final String DEFAULT_MIRROR = "https://files.xor.world/transl";
    static final String[] FILES = { "config.json", "generation_config.json", "model.safetensors",
            "source.spm", "target.spm", "vocab.json" };

    public static class Pair {
        public String name;      // "ru-en"
        public String src, tgt;  // "ru", "en"
        public long size;        // байт на обе папки (0 = неизвестно)
        public String label;     // "русский → английский"
    }

    public interface Progress {
        void onProgress(int pct);
        default void onBytes(long done, long total) { }
        void onDone(String err);
    }

    // один перевод в один момент: и модель в RAM одна, и candle не плодит потоки пачкой
    private static final ExecutorService SERIAL = Executors.newSingleThreadExecutor();
    private static long handle;
    private static String loadedDir;

    private final Context ctx;
    private final SharedPreferences sp;
    private final File dir;

    public TranslManager(Context ctx) {
        this.ctx = ctx;
        this.sp = ctx.getSharedPreferences("prefs", 0);
        this.dir = new File(ctx.getFilesDir(), "transl");
    }

    public String mirror() {
        String m = sp.getString("translMirror", "");
        if (m.isEmpty()) m = DEFAULT_MIRROR;
        return m.replaceAll("/+$", "");
    }

    public File pairDir(String pair) { return new File(dir, pair); }

    public boolean havePair(String pair) {
        return new File(pairDir(pair), "model.safetensors").exists();
    }

    // пара «загружена» = обе папки направления
    public boolean pairComplete(String pair) {
        return havePair(pair) && havePair(reverse(pair));
    }

    public static String reverse(String pair) {
        int i = pair.indexOf('-');
        return pair.substring(i + 1) + "-" + pair.substring(0, i);
    }

    // ---- список пар: скачанный манифест, фолбэк — встроенная ru-en ----
    public List<Pair> pairs() {
        List<Pair> out = new ArrayList<>();
        try {
            byte[] b = read(new File(dir, "transl.json"));
            JSONArray arr = new JSONArray(new String(b, "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Pair p = mkPair(o.getString("pair"), o.optLong("size", 0));
                if (p != null) out.add(p);
            }
        } catch (Exception ignored) { }
        if (out.isEmpty()) out.add(mkPair("ru-en", 315000000L));
        return out;
    }

    public Pair pairFor(String name) {
        for (Pair p : pairs()) if (p.name.equals(name)) return p;
        return mkPair(name, 0);
    }

    public Pair loadedPair() {
        String name = sp.getString("translPair", "ru-en");
        return pairFor(name);
    }

    private Pair mkPair(String name, long size) {
        int i = name.indexOf('-');
        if (i <= 0) return null;
        Pair p = new Pair();
        p.name = name;
        p.src = name.substring(0, i);
        p.tgt = name.substring(i + 1);
        p.size = size;
        p.label = LangNames.name(p.src) + " ↔ " + LangNames.name(p.tgt);
        return p;
    }

    // обновить манифест доступных пар с зеркала (в фоне)
    public void refreshManifest(final Runnable done) {
        SERIAL.execute(new Runnable() {
            public void run() {
                try {
                    File d = new File(ctx.getFilesDir(), "transl");
                    d.mkdirs();
                    get(mirror() + "/transl.json", new File(d, "transl.json"));
                } catch (Exception ignored) { }
                if (done != null) done.run();
            }
        });
    }

    // скачать пару (обе папки) с общим прогрессом
    public void downloadPair(final String pair, final Progress cb) {
        SERIAL.execute(new Runnable() {
            public void run() {
                String err = null;
                try {
                    long total = pairFor(pair).size;
                    if (total <= 0) total = 315000000L * 2;
                    final long totalF = total;
                    long done = 0;
                    String[] dirs = { pair, reverse(pair) };
                    for (String d : dirs) {
                        File dst = new File(dir, d);
                        dst.mkdirs();
                        for (String f : FILES) {
                            File to = new File(dst, f);
                            final long doneBefore = done;
                            if (!(to.exists() && to.length() > 0))
                                get(mirror() + "/" + d + "/" + f, to, new Bytes() {
                                    public void on(long got, long tot) {
                                        long all = doneBefore + got;
                                        cb.onBytes(all, totalF);
                                        cb.onProgress((int) Math.min(99, all * 100 / totalF));
                                    }
                                });
                            done += to.length();
                            cb.onProgress((int) Math.min(99, done * 100 / total));
                        }
                    }
                    cb.onProgress(100);
                } catch (Exception e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                cb.onDone(err);
            }
        });
    }

    // ---- движок ----

    // src — код языка исходного текста ("ru"/"en"); направление выбирает папку сам
    public static String translate(final String pair, final String srcCode, final String text) throws Exception {
        final String sub = srcCode.equalsIgnoreCase(pair.split("-")[1]) ? reverse(pair) : pair;
        java.util.concurrent.Future<String> f = SERIAL.submit(new java.util.concurrent.Callable<String>() {
            public String call() throws Exception {
                long h = ensure(sub);
                return scrub(Native.nativeTranslTranslate(h, text));
            }
        });
        try { return f.get(); }
        catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            throw new Exception(c == null ? e.getMessage() : c.getMessage());
        }
    }

    // строки без единой буквы — мусор ветвления модели («( ( :) ::»), на вывод — «…»
    static String scrub(String tr) {
        StringBuilder sb = new StringBuilder();
        for (String ln : tr.split("\n")) {
            boolean letters = false;
            for (int i = 0; i < ln.length(); i++)
                if (Character.isLetter(ln.charAt(i))) { letters = true; break; }
            if (sb.length() > 0) sb.append("\n");
            sb.append(letters ? ln : "…");
        }
        return sb.toString();
    }

    private static long ensure(String sub) throws Exception {
        // вызывается только из SERIAL-потока
        String path = new File(new File(ctxStatic.getFilesDir(), "transl"), sub).getAbsolutePath();
        if (handle != 0 && sub.equals(loadedDir)) return handle;
        if (handle != 0) { Native.nativeTranslFree(handle); handle = 0; loadedDir = null; }
        handle = Native.nativeTranslLoad(path);
        loadedDir = sub;
        return handle;
    }

    public static void unload() {
        SERIAL.execute(new Runnable() {
            public void run() {
                if (handle != 0) { Native.nativeTranslFree(handle); handle = 0; loadedDir = null; }
            }
        });
    }

    private static Context ctxStatic;
    public static void init(Context c) { ctxStatic = c.getApplicationContext(); }

    // ---- HTTP ----
    interface Bytes { void on(long got, long total); }

    private static void get(String url, File to) throws Exception { get(url, to, null); }

    private static void get(String url, File to, Bytes cb) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(120000);
        c.setRequestProperty("User-Agent", "DictNote-Android/1.0");
        int rc = c.getResponseCode();
        if (rc != 200) throw new Exception("HTTP " + rc + " " + url);
        InputStream in = c.getInputStream();
        long tot = c.getContentLength();
        File tmp = new File(to.getParentFile(), to.getName() + ".part");
        FileOutputStream fo = new FileOutputStream(tmp);
        byte[] buf = new byte[64 * 1024];
        int n;
        long got = 0, lastReport = 0;
        while ((n = in.read(buf)) > 0) {
            fo.write(buf, 0, n);
            got += n;
            // прогресс рывками по 256 КБ — не спамить в UI на каждом чанке
            if (cb != null && tot > 0 && (got - lastReport >= 256 * 1024 || got == tot)) {
                lastReport = got;
                cb.on(got, tot);
            }
        }
        fo.close();
        in.close();
        File old = to;
        if (old.exists()) old.delete();
        if (!tmp.renameTo(to)) throw new Exception("rename failed: " + to);
    }

    private static byte[] read(File f) throws Exception {
        InputStream fi = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = fi.read(b, off, b.length - off);
                if (n <= 0) break;
                off += n;
            }
            return b;
        } finally { fi.close(); }
    }
}
