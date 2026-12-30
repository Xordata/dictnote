package world.xor.dictnote;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

// «Переговоры»: два окна, у каждого свой язык и свой микрофон (🎙 у спиннера).
// Коммиты с микрофона попадают в своё окно и сразу переводятся в противоположное.
// Кнопки ⬇/⬆ переводят окно целиком (для напечатанного текста). Пары — только загруженные.
public class TransactActivity extends Activity {
    Spinner spTop, spBottom;
    EditText top, bottom;
    Button micTop, micBottom, downBtn, upBtn;
    String recTarget; // null | "top" | "bottom" — какой микрофон сейчас пишет
    TtsHelper tts;
    boolean ttsWarned; // «нет голоса» показываем один раз за экран
    boolean noteHeader; // шапка «Переговоры начаты» пишется один раз за заход на экран
    TextView status;
    final Handler ui = new Handler(Looper.getMainLooper());
    DictService svc;
    boolean bound;
    TranslManager tm;
    List<String> langs = new ArrayList<>(); // коды из загруженных пар

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Theme.wrap(base));
    }

    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Переговоры");
        TranslManager.init(this);
        tts = new TtsHelper(this);
        tm = new TranslManager(this);
        setContentView(buildUi());
        findViewById(android.R.id.content).setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets in) {
                v.setPadding(0, in.getSystemWindowInsetTop(), 0, in.getSystemWindowInsetBottom());
                return in.consumeSystemWindowInsets();
            }
        });
        if (langs.isEmpty())
            status.setText("Нет загруженных пар перевода — скачайте в Настройках");
    }

    @Override
    protected void onStart() {
        super.onStart();
        Intent i = new Intent(this, DictService.class);
        startService(i);
        bindService(i, conn, Context.BIND_AUTO_CREATE);
        bound = true;
    }

    @Override
    protected void onStop() {
        stopRec();
        if (svc != null) svc.commitSink = null; // уходим с экрана — sink больше не нужен
        if (bound) { unbindService(conn); bound = false; }
        super.onStop();
    }

    final ServiceConnection conn = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) { svc = ((DictService.LocalBinder) b).getService(); }
        public void onServiceDisconnected(ComponentName n) { svc = null; }
    };

    View buildUi() {
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (8 * d);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        // языки из загруженных пар
        Set<String> seen = new LinkedHashSet<>();
        for (TranslManager.Pair p : tm.pairs())
            if (tm.pairComplete(p.name)) { seen.add(p.src); seen.add(p.tgt); }
        langs = new ArrayList<>(seen);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, displayLangs());

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        spTop = new Spinner(this);
        spTop.setAdapter(ad);
        topRow.addView(spTop, weight(1f));
        micTop = new Button(this); micTop.setText("🎙"); micTop.setTextSize(20);
        micTop.setTooltipText("Записать речь в верхнее окно (с автопереводом в нижнее)");
        micTop.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleRec("top"); } });
        topRow.addView(micTop, weight(0.5f));
        root.addView(topRow);
        top = mkEdit();
        root.addView(top, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        downBtn = new Button(this); downBtn.setText("⬇"); downBtn.setTextSize(20);
        downBtn.setTooltipText("Перевести верхнее окно в нижнее");
        upBtn = new Button(this); upBtn.setText("⬆"); upBtn.setTextSize(20);
        upBtn.setTooltipText("Перевести нижнее окно в верхнее");
        Button helpBtn = new Button(this); helpBtn.setText("📖"); helpBtn.setTextSize(20);
        helpBtn.setTooltipText("Как пользоваться «Переговорами»");
        downBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { doTranslate(true); } });
        upBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { doTranslate(false); } });
        helpBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showHelp(); } });
        mid.addView(downBtn, weight(1f));
        mid.addView(upBtn, weight(1f));
        mid.addView(helpBtn, weight(0.6f));
        root.addView(mid);

        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL);
        spBottom = new Spinner(this);
        spBottom.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, displayLangs()));
        botRow.addView(spBottom, weight(1f));
        micBottom = new Button(this); micBottom.setText("🎙"); micBottom.setTextSize(20);
        micBottom.setTooltipText("Записать речь в нижнее окно (с автопереводом в верхнее)");
        micBottom.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleRec("bottom"); } });
        botRow.addView(micBottom, weight(0.5f));
        root.addView(botRow);
        bottom = mkEdit();
        root.addView(bottom, new LinearLayout.LayoutParams(-1, 0, 1));

        status = new TextView(this);
        root.addView(status);

        // умолчание: из настройки пары (ru сверху, en снизу)
        String pair = getSharedPreferences("prefs", 0).getString("translPair", "ru-en");
        select(spTop, pair.split("-")[0]);
        select(spBottom, pair.split("-")[1]);
        return root;
    }

    String[] displayLangs() {
        String[] out = new String[langs.size()];
        for (int i = 0; i < langs.size(); i++) out[i] = LangNames.name(langs.get(i));
        return out;
    }

    void select(Spinner s, String code) {
        int i = langs.indexOf(code);
        if (i >= 0) s.setSelection(i);
    }

    String langOf(Spinner s) {
        int i = s.getSelectedItemPosition();
        return (i >= 0 && i < langs.size()) ? langs.get(i) : "ru";
    }

    EditText mkEdit() {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setBackgroundColor(Theme.noteBg(this));
        return e;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    @Override
    protected void onDestroy() {
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    void speakTr(String text, String langCode) {
        if (tts == null || !tts.enabled()) return;
        if (!tts.speak(text, langCode) && !ttsWarned) {
            ttsWarned = true;
            Toast.makeText(this, "Нет голоса TTS для этого языка — добавьте его в настройках телефона (Синтез речи)", Toast.LENGTH_LONG).show();
        }
    }

    void updateMics() {
        micTop.setText("top".equals(recTarget) ? "⏹" : "🎙");
        micBottom.setText("bottom".equals(recTarget) ? "⏹" : "🎙");
    }

    void stopRec() {
        recTarget = null;
        if (svc != null) {
            // commitSink НЕ обнуляем: последний коммит движка приходит асинхронно
            // после stop() и должен попасть в окно, а не в заметку сервиса
            if (svc.isRecording()) svc.stopDictation();
        }
        updateMics();
    }

    void toggleRec(final String tgt) {
        if (svc == null) return;
        if (tgt.equals(recTarget)) { stopRec(); return; }
        if (!svc.isEngineReady()) { Toast.makeText(this, "Модель ещё грузится", Toast.LENGTH_SHORT).show(); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { android.Manifest.permission.RECORD_AUDIO }, 1);
            return;
        }
        if (langs.isEmpty()) { Toast.makeText(this, "Скачайте пару перевода в Настройках", Toast.LENGTH_SHORT).show(); return; }
        final String lt = langOf(spTop), lb = langOf(spBottom);
        final String pair = findPair(lt, lb);
        if (pair == null) { Toast.makeText(this, "Нет загруженной пары " + LangNames.name(lt) + " ↔ " + LangNames.name(lb), Toast.LENGTH_LONG).show(); return; }
        if (svc.isRecording()) svc.stopDictation(); // переключение микрофона
        top.setText("");
        bottom.setText("");
        if (!noteHeader) {
            noteHeader = true;
            svc.appendNoteHeader("Переговоры начаты " + now());
        }
        final String src = "top".equals(tgt) ? lt : lb;
        final String dst = "top".equals(tgt) ? lb : lt;
        final EditText into = "top".equals(tgt) ? top : bottom;
        final EditText other = "top".equals(tgt) ? bottom : top;
        svc.commitSink = new java.util.function.Consumer<String>() {
            public void accept(String s) {
                ui.post(new Runnable() { public void run() {
                    String cur = into.getText().toString();
                    if (!cur.isEmpty() && !cur.endsWith(" ")) into.append(" ");
                    into.append(s);
                    svc.appendNoteText("(" + src + " " + now() + ") " + s + "\n");
                    autoTranslate(pair, src, dst, s, other);
                } });
            }
        };
        svc.startDictation(src);
        recTarget = tgt;
        updateMics();
        status.setText("Говорите (" + LangNames.name(src) + ")…");
    }

    // автоперевод одной реплики в окно «получателя» (+ озвучка на его языке)
    void autoTranslate(final String pair, final String src, final String dst, final String body, final EditText into) {
        final long t0 = System.currentTimeMillis();
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String tr = TranslManager.translate(pair, src, body);
                    final long el = System.currentTimeMillis() - t0;
                    ui.post(new Runnable() { public void run() {
                        String cur = into.getText().toString();
                        if (!cur.isEmpty() && !cur.endsWith("\n")) into.append("\n");
                        into.append(tr);
                        speakTr(tr, dst);
                        status.setText(el > 8000 ? "Готово (телефон отстаёт — говорите короче)" : "Готов");
                    } });
                } catch (final Exception e) {
                    ui.post(new Runnable() { public void run() { status.setText("Ошибка: " + e.getMessage()); } });
                }
            }
        }, "auto-transl").start();
    }

    void doTranslate(final boolean downward) {
        String lt = langOf(downward ? spTop : spBottom);
        String lb = langOf(downward ? spBottom : spTop);
        final String pair = findPair(lt, lb);
        if (pair == null) { Toast.makeText(this, "Нет загруженной пары " + LangNames.name(lt) + " ↔ " + LangNames.name(lb), Toast.LENGTH_LONG).show(); return; }
        final EditText from = downward ? top : bottom;
        final EditText to = downward ? bottom : top;
        final String body = from.getText().toString().trim();
        if (body.isEmpty()) return;
        status.setText("Перевожу…");
        final long t0 = System.currentTimeMillis();
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String tr = TranslManager.translate(pair, lt, body);
                    final long el = System.currentTimeMillis() - t0;
                    ui.post(new Runnable() { public void run() {
                        to.setText(tr);
                        speakTr(tr, downward ? lb : lt);
                        status.setText(el > 8000 ? "Готово (телефон отстаёт — говорите короче)" : "Готов");
                    } });
                } catch (final Exception e) {
                    ui.post(new Runnable() { public void run() { status.setText("Ошибка: " + e.getMessage()); } });
                }
            }
        }, "transact").start();
    }

    static final String HELP =
        "«Переговоры» — разговор на двух языках. У каждого окна свой язык и свой микрофон.\n\n" +
        "1. Верхнее окно — один собеседник, нижнее — другой.\n" +
        "2. Языки выбираются в спиннерах (только загруженные пары).\n" +
        "3. 🎙 у спиннера — начать/закончить запись для своего окна. При старте оба окна очищаются.\n" +
        "4. Каждая сказанная фраза появляется в своём окне и сразу переводится в окно собеседника.\n" +
        "5. Реплику можно напечатать или вставить в окно и перевести целиком: ⬇ — из верхнего в нижнее, ⬆ — наоборот.\n" +
        "6. Нет нужной пары? Настройки → «⬇ Загрузить языки перевода…» — пара качается целиком, ~300 МБ.\n" +
        "7. На главном экране «⚡ Переводить сразу» — живой перевод обычной диктовки (строки «↳»).\n" +
        "8. 🔊 Перевод озвучивается голосом телефона на языке окна-получателя (отключается в Настройках).\n" +
        "9. Диалог сохраняется в основную заметку: один заголовок «Переговоры начаты …» и реплики вида «(ru 30.12.2026 14:32) текст».\n\n" +
        "Совет: если телефон отстаёт — переводы всё равно добавятся, просто с задержкой; говорите короче.";

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    static String now() {
        return new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(new java.util.Date());
    }

    void showHelp() {
        TextView tv = new TextView(this);
        tv.setTextSize(14);
        tv.setText(HELP);
        tv.setPadding(dp(20), dp(12), dp(20), 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Как пользоваться «Переговорами»")
                .setView(sv)
                .setPositiveButton("Понятно", null)
                .show();
    }

    String findPair(String a, String b) {
        for (TranslManager.Pair p : tm.pairs()) {
            if (!tm.pairComplete(p.name)) continue;
            if ((p.src.equals(a) && p.tgt.equals(b)) || (p.src.equals(b) && p.tgt.equals(a))) return p.name;
        }
        return null;
    }
}
