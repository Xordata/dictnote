package world.xor.dictnote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

// Модели: распаковка из assets при первом запуске, список языков (packs.json),
// докачка недостающих пакетов: зеркало из настройки (по умолчанию пусто) -> фолбэк HuggingFace (.gz).
public final class ModelManager {
    public static final String HF_BASE = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/";
    private static final String[] BUNDLED = { "en-ru-uk.tzf", "silero_vad.onnx", "tinylid.bin", "tinypar.tpar", "packs.json" };

    public static class Pack {
        public String file;
        public List<String> langs = new ArrayList<>();
    }

    private final Context ctx;
    private final File dir;

    public ModelManager(Context ctx) {
        this.ctx = ctx;
        this.dir = new File(ctx.getFilesDir(), "models");
    }

    public File dir() { return dir; }
    public File file(String name) { return new File(dir, name); }

    public void extractIfNeeded() throws Exception {
        File done = new File(dir, ".extracted");
        if (done.exists()) return;
        dir.mkdirs();
        for (String name : BUNDLED) {
            try (InputStream in = ctx.getAssets().open("models/" + name)) {
                copy(in, file(name));
            }
        }
        done.createNewFile();
    }

    public List<Pack> packs() {
        List<Pack> out = new ArrayList<>();
        try {
            byte[] b = read(file("packs.json"));
            JSONArray arr = new JSONArray(new String(b, "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Pack p = new Pack();
                p.file = o.getString("file");
                JSONArray l = o.getJSONArray("langs");
                for (int j = 0; j < l.length(); j++) p.langs.add(l.getString(j));
                out.add(p);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public Pack packFor(String code) {
        for (Pack p : packs())
            for (String l : p.langs)
                if (l.equalsIgnoreCase(code)) return p;
        return null;
    }

    public boolean havePack(String code) {
        Pack p = packFor(code);
        return p != null && file(p.file).exists();
    }

    public String allCodes() {
        StringBuilder sb = new StringBuilder();
        for (Pack p : packs())
            for (String l : p.langs) {
                if (sb.length() > 0) sb.append(',');
                sb.append(l);
            }
        return sb.toString();
    }

    public interface Progress { void onDone(String err); void onProgress(int pct); }

    // блокирующая докачка (для потока диктовки: авто-язык распознан — модель сразу нужна)
    public void downloadSync(String packFile) throws Exception {
        downloadSync(packFile, null);
    }

    public void downloadSync(String packFile, Progress cb) throws Exception {
        SharedPreferences sp = ctx.getSharedPreferences("prefs", 0);
        String mirror = sp.getString("mirror", "");
        if (mirror.length() > 0) {
            try { fetch(mirror.trim().replaceAll("/+$", "") + "/" + packFile, false, cb); return; }
            catch (Exception e) { /* фолбэк на HF */ }
        }
        fetch(HF_BASE + packFile + ".gz", true, cb);
    }

    // Скачивание в фоне: зеркало (настройка Mirror, по умолчанию пусто) -> HuggingFace (.gz).
    public void download(final String packFile, final Progress cb) {
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try {
                    downloadSync(packFile, cb);
                } catch (Exception e) {
                    err = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                if (cb != null) cb.onDone(err);
            }
        }, "pack-dl").start();
    }

    private void fetch(String url, boolean gz, final Progress cb) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("User-Agent", "DictNote-Android/1.0");
        int rc = c.getResponseCode();
        if (rc != 200) throw new Exception("HTTP " + rc + " " + url);
        final long total = c.getContentLength();
        InputStream in = c.getInputStream();
        if (cb != null && total > 0) {
            // считаем прогресс по сырым сетевым байтам (до gunzip)
            in = new java.io.FilterInputStream(in) {
                long done; int lastPct = -1;
                public int read() throws java.io.IOException {
                    int b = super.read();
                    if (b >= 0) tick(1);
                    return b;
                }
                public int read(byte[] b, int off, int len) throws java.io.IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) tick(n);
                    return n;
                }
                void tick(int n) {
                    done += n;
                    int pct = (int) (done * 100 / total);
                    if (pct != lastPct) { lastPct = pct; cb.onProgress(Math.min(pct, 99)); }
                }
            };
        }
        if (gz) in = new GZIPInputStream(in);
        File tmp = new File(dir, "dl.tmp");
        try { copy(in, tmp); } finally { in.close(); }
        File dst = file(url.substring(url.lastIndexOf('/') + 1).replace(".gz", ""));
        if (!tmp.renameTo(dst)) throw new Exception("rename failed");
        if (cb != null) cb.onProgress(100);
    }

    private static void copy(InputStream in, File out) throws Exception {
        FileOutputStream fo = new FileOutputStream(out);
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
        fo.close();
    }

    private static byte[] read(File f) throws Exception {
        java.io.FileInputStream fi = new java.io.FileInputStream(f);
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
