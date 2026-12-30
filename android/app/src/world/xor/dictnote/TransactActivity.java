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

// «Переговоры»: два окна, у каждого свой язык, две кнопки перевода (⬇ и ⬆).
// Диктовка идёт в верхнее окно; при старте записи оба окна очищаются.
// Пары языков — только из загруженных переводных пакетов.
public class TransactActivity extends Activity {
    Spinner spTop, spBottom;
    EditText top, bottom;
    Button recBtn, downBtn, upBtn;
    TextView status;
    final Handler ui = new Handler(Looper.getMainLooper());
    DictService svc;
    boolean bound;
    TranslManager tm;
    List<String> langs = new ArrayList<>(); // коды из загруженных пар

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Переговоры");
        TranslManager.init(this);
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
        if (svc != null) {
            svc.commitSink = null;
            if (svc.isRecording()) svc.stopDictation();
        }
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

        spTop = new Spinner(this);
        spTop.setAdapter(ad);
        root.addView(spTop);
        top = mkEdit();
        root.addView(top, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        downBtn = new Button(this); downBtn.setText("⬇"); downBtn.setTextSize(20);
        upBtn = new Button(this); upBtn.setText("⬆"); upBtn.setTextSize(20);
        recBtn = new Button(this); recBtn.setText("🎙"); recBtn.setTextSize(20);
        Button helpBtn = new Button(this); helpBtn.setText("📖"); helpBtn.setTextSize(20);
        downBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { doTranslate(true); } });
        upBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { doTranslate(false); } });
        recBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleRec(); } });
        helpBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showHelp(); } });
        mid.addView(downBtn, weight(1f));
        mid.addView(recBtn, weight(1.2f));
        mid.addView(upBtn, weight(1f));
        mid.addView(helpBtn, weight(0.6f));
        root.addView(mid);

        spBottom = new Spinner(this);
        spBottom.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, displayLangs()));
        root.addView(spBottom);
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
        e.setBackgroundColor(Color.WHITE);
        return e;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    void toggleRec() {
        if (svc == null) return;
        if (svc.isRecording()) { svc.stopDictation(); recBtn.setText("🎙"); return; }
        if (!svc.isEngineReady()) { Toast.makeText(this, "Модель ещё грузится", Toast.LENGTH_SHORT).show(); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { android.Manifest.permission.RECORD_AUDIO }, 1);
            return;
        }
        if (langs.isEmpty()) { Toast.makeText(this, "Скачайте пару перевода в Настройках", Toast.LENGTH_SHORT).show(); return; }
        top.setText("");
        bottom.setText("");
        final String lt = langOf(spTop);
        svc.commitSink = new java.util.function.Consumer<String>() {
            public void accept(String s) {
                ui.post(new Runnable() { public void run() {
                    String cur = top.getText().toString();
                    if (!cur.isEmpty() && !cur.endsWith(" ")) top.append(" ");
                    top.append(s);
                } });
            }
        };
        svc.startDictation(lt);
        recBtn.setText("⏹");
        status.setText("Говорите (" + LangNames.name(lt) + ")…");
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
                        status.setText(el > 8000 ? "⚠ Готово медленно — телефон не успевает за речью, говорите короче" : "Готов");
                    } });
                } catch (final Exception e) {
                    ui.post(new Runnable() { public void run() { status.setText("Ошибка: " + e.getMessage()); } });
                }
            }
        }, "transact").start();
    }

    static final String HELP =
        "«Переговоры» — разговор на двух языках: говорите по очереди, текст переводится.\n\n" +
        "1. Верхнее окно — ваша речь, нижнее — реплика собеседника.\n" +
        "2. Языки выбираются в спиннерах над каждым окном (только загруженные пары).\n" +
        "3. 🎙 — начать/закончить запись. При старте оба окна очищаются; каждая фраза после паузы появляется в верхнем окне.\n" +
        "4. ⬇ — перевести верхнее окно в нижнее. ⬆ — нижнее в верхнее.\n" +
        "5. Реплику собеседника можно напечатать или вставить в нижнее окно и нажать ⬆.\n" +
        "6. Нет нужной пары? Настройки → «⬇ Загрузить языки перевода…» — пара качается целиком, ~300 МБ.\n" +
        "7. На главном экране есть «⚡ Переводить сразу»: при обычной диктовке каждая строка переводится сама и помечается «↳».\n\n" +
        "Совет: держите телефон между собеседниками и говорите по очереди. Если телефон не успевает переводить за речью — говорите короче или выключите живой перевод.";

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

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
