package world.xor.dictnote;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

// Полноэкранное окно настроек: не закрывается тапом «мимо», показывает прогресс
// скачивания моделей. Все изменения применяются сразу (в prefs).
public class SettingsActivity extends Activity {
    SharedPreferences sp;
    ModelManager mm;
    final Handler ui = new Handler(Looper.getMainLooper());

    Spinner langSpinner, srcSpinner, pairSpinner;
    CheckBox autoChk;
    LinearLayout modelsBox;
    android.app.AlertDialog dlDialog;
    ProgressBar dlBar;
    TextView dlText;
    boolean showAllPacks; // список моделей: по умолчанию только скачанные
    boolean loading = true; // пока строим UI, листенеры не пишут prefs
    volatile boolean downloading;

    static final String[] SRC_NAMES = {
            "распознавание речи (VOICE_RECOGNITION)", "обычный микрофон (MIC)",
            "камера (CAMCORDER)", "без обработки (UNPROCESSED)" };

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Theme.wrap(base));
    }

    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Настройки");
        sp = getSharedPreferences("prefs", 0);
        mm = new ModelManager(this);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);

        // ---- язык диктовки ----
        box.addView(section("Оформление"));
        android.widget.RadioGroup themeGr = new android.widget.RadioGroup(this);
        themeGr.setOrientation(android.widget.RadioGroup.VERTICAL);
        String tm0 = sp.getString("theme", "auto");
        String[][] tms = { { "auto", "Системная (как в Android)" }, { "light", "Светлая" }, { "dark", "Тёмная" } };
        for (String[] t : tms) {
            android.widget.RadioButton rb = new android.widget.RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(t[1]);
            rb.setChecked(tm0.equals(t[0]));
            final String val = t[0];
            rb.setOnCheckedChangeListener((b, checked) -> {
                if (checked) { sp.edit().putString("theme", val).apply(); recreate(); }
            });
            themeGr.addView(rb);
        }
        box.addView(themeGr);

        box.addView(section("Язык диктовки"));
        langSpinner = new Spinner(this);
        box.addView(langSpinner);
        autoChk = new CheckBox(this);
        autoChk.setText("Автоопределение (язык скачается сам при распознавании)");
        box.addView(autoChk);
        TextView langHint = small("«Авто» определяет язык по первым секундам речи. Конкретный язык из списка — диктовка сразу на нём, без определения.");
        box.addView(langHint);

        // ---- источник звука ----
        box.addView(section("Источник звука"));
        srcSpinner = new Spinner(this);
        srcSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, SRC_NAMES));
        srcSpinner.setSelection(Math.max(0, Math.min(3, sp.getInt("audiosrc", 0))));
        srcSpinner.setOnItemSelectedListener(sel(i -> sp.edit().putInt("audiosrc", i).apply()));
        box.addView(srcSpinner);

        // ---- текст ----
        box.addView(section("Текст"));
        CheckBox timesChk = new CheckBox(this);
        timesChk.setText("Таймкоды к абзацам (м:сс)");
        timesChk.setChecked(sp.getBoolean("times", false));
        timesChk.setOnCheckedChangeListener((v, on) -> { if (!loading) sp.edit().putBoolean("times", on).apply(); });
        box.addView(timesChk);
        CheckBox tsNlChk = new CheckBox(this);
        tsNlChk.setText("Таймкод с новой строки");
        tsNlChk.setChecked(sp.getBoolean("tsNewline", false));
        tsNlChk.setOnCheckedChangeListener((v, on) -> { if (!loading) sp.edit().putBoolean("tsNewline", on).apply(); });
        box.addView(tsNlChk);

        // ---- экран ----
        box.addView(section("Экран"));
        CheckBox keepChk = new CheckBox(this);
        keepChk.setText("Не давать экрану гаснуть (пока открыт DictNote)");
        keepChk.setChecked(sp.getBoolean("keepAwake", false));
        keepChk.setOnCheckedChangeListener((v, on) -> { if (!loading) sp.edit().putBoolean("keepAwake", on).apply(); });
        box.addView(keepChk);

        // ---- модели ----
        box.addView(section("Модели языков (~30–40 МБ на пакет, дальше офлайн)"));
        modelsBox = new LinearLayout(this);
        modelsBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(modelsBox);

        // ---- перевод ----
        box.addView(section("Перевод (OPUS, офлайн; ~300 МБ на пару)"));
        final CheckBox liveChk = new CheckBox(this);
        liveChk.setText("Переводить сразу (живой режим диктовки)");
        liveChk.setChecked(sp.getBoolean("liveTransl", false));
        liveChk.setOnCheckedChangeListener((v, on) -> { if (!loading) sp.edit().putBoolean("liveTransl", on).apply(); });
        box.addView(liveChk);
        final CheckBox ttsChk = new CheckBox(this);
        ttsChk.setText("🔊 Озвучивать перевод голосом телефона");
        ttsChk.setChecked(sp.getBoolean("ttsSpeak", true));
        ttsChk.setOnCheckedChangeListener((v, on) -> { if (!loading) sp.edit().putBoolean("ttsSpeak", on).apply(); });
        box.addView(ttsChk);
        pairSpinner = new Spinner(this);
        box.addView(pairSpinner);
        android.widget.Button dlPairsBtn = new android.widget.Button(this);
        dlPairsBtn.setAllCaps(false);
        dlPairsBtn.setText("⬇ Загрузить языки перевода…");
        dlPairsBtn.setOnClickListener(v -> showPairPicker());
        box.addView(dlPairsBtn);

        // ---- зеркало ----
        box.addView(section("Зеркало моделей"));
        EditText mirror = new EditText(this);
        mirror.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI);
        mirror.setText(sp.getString("mirror", ""));
        mirror.setHint("URL (пусто = HuggingFace)");
        mirror.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                if (!loading) sp.edit().putString("mirror", s.toString().trim()).apply();
            }
        });
        box.addView(mirror);
        EditText tmirror = new EditText(this);
        tmirror.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI);
        tmirror.setText(sp.getString("translMirror", ""));
        tmirror.setHint("Зеркало перевода (пусто = " + TranslManager.DEFAULT_MIRROR + ")");
        tmirror.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                if (!loading) sp.edit().putString("translMirror", s.toString().trim()).apply();
            }
        });
        box.addView(tmirror);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        setContentView(sv);

        buildLangSpinner();
        buildModelList();
        buildPairSpinner();
        loading = false;
    }

    // ------- перевод: пары -------

    TranslManager tm;

    void buildPairSpinner() {
        if (tm == null) tm = new TranslManager(this);
        final List<TranslManager.Pair> ready = new ArrayList<>();
        for (TranslManager.Pair p : tm.pairs())
            if (tm.pairComplete(p.name)) ready.add(p);
        List<String> labels = new ArrayList<>();
        for (TranslManager.Pair p : ready) labels.add(p.label);
        if (labels.isEmpty()) labels.add("— пары не загружены —");
        pairSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, labels));
        String cur = sp.getString("translPair", "ru-en");
        for (int i = 0; i < ready.size(); i++)
            if (ready.get(i).name.equals(cur)) { pairSpinner.setSelection(i); break; }
        pairSpinner.setOnItemSelectedListener(sel(i -> {
            if (i < ready.size()) sp.edit().putString("translPair", ready.get(i).name).apply();
        }));
    }

    void showPairPicker() {
        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.widget.LinearLayout v = new android.widget.LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        v.setPadding(pad, pad, 0, 0);
        final TextView info = new TextView(this);
        info.setText("Обновляю список…");
        v.addView(info);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        android.widget.ScrollView lsv = new android.widget.ScrollView(this);
        lsv.addView(list);
        v.addView(lsv);
        holder[0] = new android.app.AlertDialog.Builder(this)
                .setTitle("Языки перевода")
                .setView(v)
                .setPositiveButton("Закрыть", null)
                .create();
        holder[0].show();
        tm.refreshManifest(new Runnable() {
            public void run() {
                ui.post(new Runnable() {
                    public void run() {
                        info.setText(tm.pairs().isEmpty() ? "Список недоступен (нет связи с зеркалом?)" : "Пара качается целиком (оба направления):");
                        list.removeAllViews();
                        for (final TranslManager.Pair p : tm.pairs()) {
                            TextView row = new TextView(SettingsActivity.this);
                            row.setTextSize(15);
                            int pv = dp(8);
                            row.setPadding(0, pv, dp(16), pv);
                            boolean have = tm.pairComplete(p.name);
                            row.setText((have ? "✓ " : "⬇ ") + p.label + "  (" + (p.size / 1048576) + " МБ)");
                            row.setTextColor(have ? Theme.rowHave(SettingsActivity.this) : Theme.rowPlain(SettingsActivity.this));
                            if (!have) row.setOnClickListener(x -> startPairDownload(p.name, holder[0], list));
                            list.addView(row);
                        }
                    }
                });
            }
        });
    }

    void startPairDownload(final String pair, final android.app.AlertDialog parent, final LinearLayout list) {
        if (dlDialog != null && dlDialog.isShowing()) { Toast.makeText(this, "Уже качается", Toast.LENGTH_SHORT).show(); return; }
        dlText = new TextView(this);
        dlText.setText("Скачиваю пару " + pair + "… 0%");
        dlBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        dlBar.setMax(100);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        v.setPadding(pad, pad / 2, pad, 0);
        v.addView(dlText);
        v.addView(dlBar);
        dlDialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Скачивание пары перевода")
                .setView(v)
                .setCancelable(false)
                .create();
        dlDialog.show();
        tm.downloadPair(pair, new TranslManager.Progress() {
            public void onProgress(final int pct) {
                ui.post(() -> {
                    dlBar.setProgress(pct);
                });
            }
            public void onBytes(final long done, final long total) {
                ui.post(() -> dlText.setText("Скачиваю пару " + pair + "… "
                        + (done / 1048576) + " из " + (total / 1048576) + " МБ"));
            }
            public void onDone(final String err) {
                ui.post(() -> {
                    if (dlDialog != null && dlDialog.isShowing()) dlDialog.dismiss();
                    if (err != null) Toast.makeText(SettingsActivity.this, "Ошибка: " + err, Toast.LENGTH_LONG).show();
                    else { sp.edit().putString("translPair", pair).apply(); Toast.makeText(SettingsActivity.this, "Пара " + pair + " загружена", Toast.LENGTH_SHORT).show(); }
                    buildPairSpinner();
                    if (parent != null && parent.isShowing()) showPairRefresh(list);
                });
            }
        });
    }

    void showPairRefresh(LinearLayout list) {
        list.removeAllViews();
        for (final TranslManager.Pair p : tm.pairs()) {
            TextView row = new TextView(this);
            row.setTextSize(15);
            int pv = dp(8);
            row.setPadding(0, pv, dp(16), pv);
            boolean have = tm.pairComplete(p.name);
            row.setText((have ? "✓ " : "⬇ ") + p.label + "  (" + (p.size / 1048576) + " МБ)");
            row.setTextColor(have ? Theme.rowHave(SettingsActivity.this) : Theme.rowPlain(SettingsActivity.this));
            list.addView(row);
        }
    }

    void buildLangSpinner() {
        List<LangItem> items = new ArrayList<>();
        items.add(new LangItem("auto", "🌐 авто"));
        java.util.LinkedHashMap<String, Boolean> seen = new java.util.LinkedHashMap<>();
        for (ModelManager.Pack p : mm.packs()) {
            boolean ready = mm.file(p.file).exists();
            for (String code : p.langs) {
                Boolean had = seen.get(code);
                seen.put(code, (had != null && had) || ready);
            }
        }
        for (String code : seen.keySet())
            items.add(new LangItem(code, langName(code) + (seen.get(code) ? "" : " ⬇")));
        ArrayAdapter<LangItem> ad = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, items);
        langSpinner.setAdapter(ad);
        String cur = sp.getString("lang", "auto");
        for (int i = 0; i < items.size(); i++)
            if (items.get(i).code.equals(cur)) { langSpinner.setSelection(i); break; }
        autoChk.setChecked("auto".equals(cur));
        langSpinner.setOnItemSelectedListener(sel(i -> {
            String code = ((LangItem) langSpinner.getItemAtPosition(i)).code;
            sp.edit().putString("lang", code).apply();
            autoChk.setChecked("auto".equals(code));
        }));
        autoChk.setOnCheckedChangeListener((v, on) -> {
            if (loading || !on) return; // снятие галочки ничего не меняет — язык берут из спиннера
            ArrayAdapter<LangItem> a = (ArrayAdapter<LangItem>) langSpinner.getAdapter();
            for (int i = 0; i < a.getCount(); i++) {
                if (a.getItem(i).code.equals("auto")) {
                    langSpinner.setSelection(i);
                    sp.edit().putString("lang", "auto").apply();
                    break;
                }
            }
        });
    }

    void buildModelList() {
        modelsBox.removeAllViews();
        int hidden = 0;
        for (ModelManager.Pack p : mm.packs()) {
            boolean have = mm.file(p.file).exists();
            if (!have && !showAllPacks) { hidden++; continue; }
            StringBuilder names = new StringBuilder();
            for (int j = 0; j < p.langs.size(); j++) {
                if (j > 0) names.append(", ");
                names.append(langName(p.langs.get(j)));
            }
            TextView row = new TextView(this);
            row.setText((have ? "✓ " : "⬇ ") + names + "\n" + p.file);
            row.setTextSize(15);
            int pv = dp(8);
            row.setPadding(0, pv, 0, pv);
            row.setTextColor(have ? Theme.rowHave(SettingsActivity.this) : Theme.rowPlain(SettingsActivity.this));
            if (!have) {
                final String file = p.file;
                row.setOnClickListener(v -> startDownload(file));
            }
            modelsBox.addView(row);
        }
        android.widget.Button toggle = new android.widget.Button(this);
        toggle.setAllCaps(false);
        if (showAllPacks) {
            toggle.setText("Скрыть нескачанные");
            toggle.setOnClickListener(v -> { showAllPacks = false; buildModelList(); });
        } else {
            toggle.setText("⬇ Скачать другие языки (" + hidden + " пакетов)…");
            toggle.setOnClickListener(v -> { showAllPacks = true; buildModelList(); });
        }
        modelsBox.addView(toggle);
    }

    // модалка с прогрессом: не закрывается тапом мимо и кнопкой «назад»
    void startDownload(String file) {
        if (downloading) { Toast.makeText(this, "Уже качается", Toast.LENGTH_SHORT).show(); return; }
        downloading = true;
        dlText = new TextView(this);
        dlText.setText("Скачиваю " + file + "… 0%");
        dlBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        dlBar.setMax(100);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        v.setPadding(pad, pad / 2, pad, 0);
        v.addView(dlText);
        v.addView(dlBar);
        dlDialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Скачивание модели")
                .setView(v)
                .setCancelable(false)
                .create();
        dlDialog.show();
        mm.download(file, new ModelManager.Progress() {
            public void onProgress(final int pct) {
                ui.post(() -> {
                    dlBar.setProgress(pct);
                    dlText.setText("Скачиваю " + file + "… " + pct + "%");
                });
            }
            public void onDone(final String err) {
                downloading = false;
                ui.post(() -> {
                    if (dlDialog != null && dlDialog.isShowing()) dlDialog.dismiss();
                    if (err != null) Toast.makeText(SettingsActivity.this, "Ошибка: " + err, Toast.LENGTH_LONG).show();
                    buildModelList();
                });
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (dlDialog != null && dlDialog.isShowing()) dlDialog.dismiss();
    }

    // ------- мелочи UI -------
    interface OnSel { void on(int i); }

    static AdapterViewListener sel(OnSel f) { return new AdapterViewListener(f); }

    static class AdapterViewListener implements android.widget.AdapterView.OnItemSelectedListener {
        final OnSel f;
        AdapterViewListener(OnSel f) { this.f = f; }
        public void onItemSelected(android.widget.AdapterView<?> p, View v, int i, long id) { f.on(i); }
        public void onNothingSelected(android.widget.AdapterView<?> p) { }
    }

    TextView section(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(13);
        v.setTextColor(Theme.hint(this));
        v.setPadding(0, dp(14), 0, dp(4));
        return v;
    }

    TextView small(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(Theme.hint2(this));
        return v;
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    static String langName(String code) {
        return LangNames.name(code);
    }

    static class LangItem {
        final String code, name;
        LangItem(String code, String name) { this.code = code; this.name = name; }
        public String toString() { return name; }
    }
}
