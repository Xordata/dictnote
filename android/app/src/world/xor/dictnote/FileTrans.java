package world.xor.dictnote;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.IOException;

// Расшифровка аудиофайла: MediaExtractor+MediaCodec -> 16 кГц моно float -> tinyasr_file_*
// (скользящее окно, ~57x realtime). Предложения: перенос строки после .!?, таймкод в начале строки.
public final class FileTrans {
    public interface Sink {
        void onProgress(int pct);
        void onLine(String line);
        void onLang(String code);
    }

    // обеспечивает загруженную модель для языка (переключает/докачивает) — реализует DictService
    public interface Preparer { long prepare(String code) throws Exception; }

    final double[] sentStartBox = { -1 }; // старт текущего предложения (сквозь все дренажи)

    public static void run(Preparer prep, long lid, String lang, String candidates,
                           Context ctx, Uri uri, boolean withTime, Sink sink) throws Exception {
        new FileTrans().go(prep, lid, lang, candidates, ctx, uri, withTime, sink);
    }

    void go(Preparer prep, long lid, String lang, String candidates,
            Context ctx, Uri uri, boolean withTime, Sink sink) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, uri, null);
        } catch (IOException e) {
            // file:// URI в new-scoped-storage extractor не берёт — читать прямой путь
            if (uri.getPath() != null) ex.setDataSource(uri.getPath());
            else throw e;
        }
        int track = -1;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("audio/")) { track = i; break; }
        }
        if (track < 0) { ex.release(); throw new Exception("в файле нет аудиодорожки"); }
        ex.selectTrack(track);
        MediaFormat fmt = ex.getTrackFormat(track);
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;

        MediaCodec dec = MediaCodec.createDecoderByType(mime);
        dec.configure(fmt, null, null, 0);
        dec.start();

        int srcRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 16000;
        int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
        L.d("filetrans: mime=" + mime + " rate=" + srcRate + " ch=" + ch + " lang=" + lang);

        boolean auto = "auto".equals(lang);
        float[] autoBuf = auto ? new float[16000 * 30] : null; // до 30 с для tinylid
        int autoN = 0;
        long file = 0;
        long models = 0;
        if (!auto) {
            models = prep.prepare(lang);
            file = Native.nativeFileNew(models, lang);
        }
        Resampler rs = new Resampler(srcRate, ch);
        float[] pending = new float[16000]; // копит 1 с
        int pendN = 0;
        StringBuilder sent = new StringBuilder();
        boolean eosIn = false, eosOut = false;
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();

        try {
            while (!eosOut) {
                if (!eosIn) {
                    int in = dec.dequeueInputBuffer(20000);
                    if (in >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(in);
                        long st = ex.getSampleTime();
                        int sz = ex.readSampleData(ib, 0);
                        if (sz < 0) { dec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eosIn = true; }
                        else {
                            dec.queueInputBuffer(in, 0, sz, st, 0);
                            if (durUs > 0 && sink != null && st >= 0)
                                sink.onProgress((int) Math.min(99, st * 100 / durUs));
                            ex.advance();
                        }
                    }
                }
                int out = dec.dequeueOutputBuffer(bi, 20000);
                if (out < 0) continue;
                boolean eos = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if (bi.size > 0 && (bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    MediaFormat of = dec.getOutputFormat(out);
                    if (of != null) {
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    ByteBuffer ob = dec.getOutputBuffer(out);
                    ob.order(ByteOrder.LITTLE_ENDIAN);
                    ob.position(bi.offset);
                    ob.limit(bi.offset + bi.size);
                    short[] pcm = new short[bi.size / 2];
                    ob.asShortBuffer().get(pcm);
                    float[] mono = rs.put(pcm);

                    int from = 0;
                    if (auto && file == 0) { // фаза auto-определения языка
                        int room = autoBuf.length - autoN;
                        int c = Math.min(room, mono.length);
                        System.arraycopy(mono, 0, autoBuf, autoN, c);
                        autoN += c;
                        from = c;
                        if (autoN >= autoBuf.length || eos) {
                            String use = lang;
                            if (auto) {
                                use = "ru";
                                if (lid != 0 && autoN > 16000) {
                                    String det = Native.nativeLidDetect(lid, java.util.Arrays.copyOf(autoBuf, autoN), candidates);
                                    if (det != null) use = det.split(" ")[0];
                                }
                            }
                            if (sink != null) sink.onLang(use);
                            models = prep.prepare(use);
                            file = Native.nativeFileNew(models, use);
                            Native.nativeFilePush(file, java.util.Arrays.copyOf(autoBuf, autoN));
                            drainFile(file, sink, withTime, sent);
                        }
                    }
                    if (file != 0) {
                        int off = from;
                        while (off < mono.length) {
                            int c = Math.min(pending.length - pendN, mono.length - off);
                            System.arraycopy(mono, off, pending, pendN, c);
                            pendN += c; off += c;
                            if (pendN == pending.length) {
                                Native.nativeFilePush(file, pending);
                                drainFile(file, sink, withTime, sent);
                                pendN = 0;
                            }
                        }
                    }
                }
                dec.releaseOutputBuffer(out, false);
                if (eos) eosOut = true;
            }
            if (file == 0) { // совсем короткий файл
                String use = lang;
                if (auto) {
                    use = "ru";
                    if (lid != 0 && autoN > 16000) {
                        String det = Native.nativeLidDetect(lid, java.util.Arrays.copyOf(autoBuf, autoN), candidates);
                        if (det != null) use = det.split(" ")[0];
                    }
                    if (sink != null) sink.onLang(use);
                }
                models = prep.prepare(use);
                file = Native.nativeFileNew(models, use);
                if (autoN > 0) Native.nativeFilePush(file, java.util.Arrays.copyOf(autoBuf, autoN));
            }
            if (pendN > 0) { Native.nativeFilePush(file, java.util.Arrays.copyOf(pending, pendN)); pendN = 0; }
            Native.nativeFileFinish(file);
            drainFile(file, sink, withTime, sent);
            flushSentence(sent, sink, withTime);
            if (sink != null) sink.onProgress(100);
        } finally {
            try { dec.stop(); } catch (Exception ignored) { }
            dec.release();
            ex.release();
            if (file != 0) Native.nativeFileFree(file);
        }
    }

    void drainFile(long file, Sink sink, boolean withTime, StringBuilder sent) {
        String j;
        while ((j = Native.nativeFileNext(file)) != null) collect(j, sink, withTime, sent);
    }

    // слова -> предложения: перенос после слова, кончающегося на .!?
    void collect(String json, Sink sink, boolean withTime, StringBuilder sent) {
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject w = a.getJSONObject(i);
                String t = w.optString("text", "");
                if (t.isEmpty()) continue;
                if (sent.length() == 0) sentStartBox[0] = w.optDouble("start", -1);
                else sent.append(' ');
                sent.append(t);
                String tr = t.trim();
                if (tr.endsWith(".") || tr.endsWith("!") || tr.endsWith("?") || tr.endsWith("…")) {
                    flushSentence(sent, sink, withTime);
                }
            }
        } catch (Exception ignored) { }
    }

    void flushSentence(StringBuilder sent, Sink sink, boolean withTime) {
        if (sent.length() == 0) return;
        String line = sent.toString().trim();
        if (!line.isEmpty() && sink != null) {
            if (withTime && sentStartBox[0] >= 0) line = "(" + DictService.fmtT(sentStartBox[0]) + ") " + line;
            sink.onLine(line);
        }
        sent.setLength(0);
        sentStartBox[0] = -1;
    }

    // PCM16 -> mono float + линеарное ресемплирование в 16 кГц
    static final class Resampler {
        final int srcRate, ch;
        double pos; // дробная позиция в исходных сэмпл-фреймах
        Resampler(int srcRate, int ch) { this.srcRate = srcRate; this.ch = Math.max(1, ch); }
        float[] put(short[] pcm) {
            int frames = pcm.length / ch;
            if (frames == 0) return new float[0];
            double step = srcRate / 16000.0; // исходных фреймов на один выходной сэмпл
            float[] out = new float[(int) (frames / step) + 2];
            int n = 0;
            while (pos < frames) {
                int i0 = (int) pos;
                double f = pos - i0;
                int i1 = Math.min(i0 + 1, frames - 1);
                float a, b;
                if (ch == 1) {
                    a = pcm[i0] / 32768f; b = pcm[i1] / 32768f;
                } else {
                    a = (pcm[i0 * ch] + pcm[i0 * ch + 1]) / 65536f;
                    b = (pcm[i1 * ch] + pcm[i1 * ch + 1]) / 65536f;
                }
                out[n++] = (float) (a + (b - a) * f);
                pos += step;
            }
            pos -= frames;
            return java.util.Arrays.copyOf(out, n);
        }
    }
}
