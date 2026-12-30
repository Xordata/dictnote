package world.xor.dictnote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

// UI — «приставка» к DictService: показывает канон текста, управляет диктовкой и расшифровкой файлов.
// Потеря фокуса диктовку НЕ прерывает (сервис foreground-ный).
public class MainActivity extends Activity {
    static final int REQ_MIC = 1, REQ_SAVE = 2, REQ_FILE = 3;
    static final int GRAY = Color.rgb(150, 150, 150);

    Spinner langSpinner;
    TextView langLabel;
    EditText text;
    ScrollView sv;
    Button recBtn, fileBtn, saveBtn, shareBtn, clearBtn, dialogBtn, translBtn, liveBtn;
    android.graphics.drawable.Drawable liveBtnBg; // родной фон ⚡ — без него кнопка «вылезает» из ряда
    android.content.res.ColorStateList liveBtnFg; // родной цвет текста ⚡ (возвращать при выключении)
    TextView status;
    ProgressBar level;
    final Handler ui = new Handler(Looper.getMainLooper());

    DictService svc;
    boolean bound, updating;
    ModelManager mm;
    boolean engineReady;
    String debugFile, debugLang; // adb-отладка: am start --es debug_file <путь> --es debug_lang ru

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Theme.wrap(base));
    }

    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mm = new ModelManager(this);
        debugFile = getIntent().getStringExtra("debug_file");
        debugLang = getIntent().getStringExtra("debug_lang");
        setContentView(buildUi());
        // Android 15 edge-to-edge: контент не должен залезать под плашку/статус-бар
        findViewById(android.R.id.content).setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets in) {
                v.setPadding(0, in.getSystemWindowInsetTop(), 0, in.getSystemWindowInsetBottom());
                return in.consumeSystemWindowInsets();
            }
        });
        if (!checkMic()) requestMic();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Theme.mismatch(this)) { recreate(); return; } // тему сменили в настройках
        // настройки из окна настроек: язык и «не гасить экран»
        SharedPreferences sp = getSharedPreferences("prefs", 0);
        String want = sp.getString("lang", "ru");
        if (langSpinner.getAdapter() != null) {
            for (int i = 0; i < langSpinner.getAdapter().getCount(); i++)
                if (((LangItem) langSpinner.getAdapter().getItem(i)).code.equals(want)) {
                    langSpinner.setSelection(i);
                    break;
                }
        }
        if (sp.getBoolean("keepAwake", false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updateLiveBtn();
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
        if (bound) {
            DictService.listener = null;
            unbindService(conn);
            bound = false;
        }
        super.onStop();
        // диктовку НЕ останавливаем — она в foreground-сервисе
        if (svc != null) {
            svc.saveNote();
            svc.maybeStop(); // закрыть сервис, если ничего не идёт — не держать модель в RAM
        }
    }

    final ServiceConnection conn = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {
            svc = ((DictService.LocalBinder) b).getService();
            DictService.listener = listener;
            refreshFromService();
            buildLangList();
            L.d("bound, engineReady=" + svc.engineReady + " debugFile=" + debugFile);
            if (debugFile != null && svc.engineReady) runDebugFile();
        }
        public void onServiceDisconnected(ComponentName n) { svc = null; }
    };

    final DictService.Listener listener = new DictService.Listener() {
        public void onDisplay(final String full, final int partialStart) {
            ui.post(new Runnable() { public void run() { showText(full, partialStart); } });
        }
        public void onState(final boolean recording, final String st) {
            ui.post(new Runnable() { public void run() { applyState(recording, st); } });
        }
        public void onLevel(final int rms) {
            ui.post(new Runnable() { public void run() { level.setProgress(rms); } });
        }
        public void onEngine(final boolean ready, final String err) {
            ui.post(new Runnable() {
                public void run() {
                    engineReady = ready;
                    if (ready) {
                        buildLangList();
                        refreshFromService();
                        if (debugFile != null) runDebugFile();
                    }
                    if (err != null) Toast.makeText(MainActivity.this, "Движок: " + err, Toast.LENGTH_LONG).show();
                }
            });
        }
        public void onLang(final String code, final double p) {
            ui.post(new Runnable() {
                public void run() {
                    langLabel.setText(p >= 0
                            ? displayName(code) + " — " + String.format("%.0f%%", p * 100)
                            : displayName(code));
                }
            });
        }
        public void onWarn(final String msg) {
            ui.post(new Runnable() { public void run() { status.setText(msg); } });
        }
    };

    void refreshFromService() {
        if (svc == null) return;
        showText(svc.getDisplayText(), svc.getPartialStart());
        applyState(svc.isRecording(), svc.getStatus());
        engineReady = svc.isEngineReady();
        langLabel.setText(displayName(svc.lastLangCode)
                + (svc.lastLangProb >= 0 ? " — " + String.format("%.0f%%", svc.lastLangProb * 100) : ""));
    }

    // ---------------- UI ----------------

    View buildUi() {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (8 * d);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        langSpinner = new Spinner(this);
        top.addView(langSpinner, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        // панель определённого языка: «Русский — 81%» (при авто-определении) или выбранный язык
        langLabel = new TextView(this);
        langLabel.setTextSize(14);
        langLabel.setTextColor(Theme.accent(this));
        langLabel.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        langLabel.setText("Русский");
        top.addView(langLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        level = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        level.setMax(100);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams((int) (90 * d), ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.gravity = Gravity.CENTER_VERTICAL;
        llp.leftMargin = pad;
        top.addView(level, llp);
        root.addView(top);

        text = new EditText(this);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setGravity(Gravity.TOP | Gravity.START);
        text.setBackgroundColor(Theme.noteBg(this));
        text.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            public void onTextChanged(CharSequence s, int a, int b, int c) { }
            public void afterTextChanged(Editable s) {
                if (!updating && svc != null && !svc.isRecording()) svc.setUserText(s.toString());
            }
        });
        sv = new ScrollView(this);
        sv.addView(text);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        status = new TextView(this);
        status.setText("Загрузка модели…");
        root.addView(status);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        recBtn = iconBtn("🎙", "Диктовка", "Начать/остановить диктовку");
        recBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleRec(); } });
        fileBtn = iconBtn("📂", "Расшифровать файл", "Расшифровать аудиофайл (mp3/m4a/ogg/flac/wav)");
        fileBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { pickFile(); } });
        saveBtn = iconBtn("💾", "Сохранить в файл", "Сохранить текст в файл (.txt)");
        saveBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { saveViaPicker(); } });
        shareBtn = iconBtn("📤", "Поделиться", "Отправить текст в другое приложение");
        shareBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { share(); } });
        clearBtn = iconBtn("🗑", "Очистить", "Очистить заметку");
        clearBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (svc != null) svc.clearText(); }
        });
        row.addView(recBtn, weight(1.2f));
        row.addView(fileBtn, weight(1f));
        row.addView(saveBtn, weight(1f));
        row.addView(shareBtn, weight(1f));
        row.addView(clearBtn, weight(1f));
        root.addView(row);

        // второй ряд: перевод
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        dialogBtn = iconBtn("💬", "Переговоры на двух языках", "Экран разговора двух языков с автопереводом");
        dialogBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { startActivity(new Intent(MainActivity.this, TransactActivity.class)); } });
        translBtn = iconBtn("🌐", "Перевести весь текст", "Перевести всю заметку на язык пары");
        translBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { translateAll(); } });
        liveBtn = iconBtn("⚡", "Переводить сразу", "Живой перевод каждой фразы диктовки (строки «↳»)");
        liveBtnBg = liveBtn.getBackground();
        liveBtnFg = liveBtn.getTextColors();
        liveBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleLive(); } });
        row2.addView(dialogBtn, weight(1f));
        row2.addView(translBtn, weight(1f));
        row2.addView(liveBtn, weight(1f));
        root.addView(row2);
        return root;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    Button iconBtn(String icon, String desc) { return iconBtn(icon, desc, desc); }

    Button iconBtn(String icon, String desc, String tip) {
        Button b = new Button(this);
        b.setText(icon);
        b.setTextSize(18);
        b.setAllCaps(false);
        b.setContentDescription(desc);
        b.setTooltipText(tip); // долгое удержание — подсказка о команде
        return b;
    }

    // канон из сервиса -> EditText целиком (курсор и прокрутка в конец)
    void showText(String full, int partialStart) {
        updating = true;
        SpannableStringBuilder sb = new SpannableStringBuilder(full);
        if (partialStart >= 0 && partialStart <= full.length())
            sb.setSpan(new ForegroundColorSpan(GRAY), partialStart, full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setText(sb);
        text.setSelection(text.length());
        updating = false;
        sv.post(new Runnable() { public void run() { sv.fullScroll(View.FOCUS_DOWN); } });
    }

    void applyState(boolean recording, String st) {
        recBtn.setText(recording ? "⏹" : "🎙");
        recBtn.setContentDescription(recording ? "Остановить диктовку" : "Начать диктовку");
        recBtn.setTooltipText(recording ? "Остановить диктовку" : "Начать/остановить диктовку");
        fileBtn.setEnabled(!recording);
        status.setText(st);
        if (!recording) level.setProgress(0);
    }

    // ---------------- языки ----------------

    void buildLangList() {
        List<ModelManager.Pack> packs = mm.packs();
        ArrayAdapter<LangItem> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item);
        ad.add(new LangItem("auto", "🌐 авто", true));
        // язык может входить в несколько пакетов — показываем один раз; в основном меню
        // только локально доступные языки, скачка — через Настройки
        java.util.LinkedHashMap<String, Boolean> seen = new java.util.LinkedHashMap<>();
        for (ModelManager.Pack p : packs) {
            boolean ready = mm.file(p.file).exists();
            for (String code : p.langs) {
                Boolean had = seen.get(code);
                seen.put(code, (had != null && had) || ready);
            }
        }
        for (String code : seen.keySet())
            if (seen.get(code)) ad.add(new LangItem(code, displayName(code), true));
        langSpinner.setAdapter(ad);
        String saved = getSharedPreferences("prefs", 0).getString("lang", "ru");
        for (int i = 0; i < ad.getCount(); i++)
            if (ad.getItem(i).code.equals(saved)) { langSpinner.setSelection(i); break; }
        langSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View v, int pos, long id) {
                LangItem it = (LangItem) parent.getItemAtPosition(pos);
                getSharedPreferences("prefs", 0).edit()
                        .putString("lang", it.code)
                        .putBoolean("autoLang", "auto".equals(it.code))
                        .apply();
                if (!"auto".equals(it.code)) langLabel.setText(displayName(it.code));
                if (!it.ready) offerDownload(it);
            }
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
    }

    String selectedLang() {
        LangItem it = (LangItem) langSpinner.getSelectedItem();
        return it == null ? "ru" : it.code;
    }

    static class LangItem {
        String code, name; boolean ready;
        LangItem(String c, String n, boolean r) { code = c; name = n; ready = r; }
        public String toString() { return name; }
    }

    String displayName(String code) {
        return LangNames.name(code);
    }

    // ---------------- диктовка ----------------

    void toggleRec() {
        if (svc == null) return;
        if (svc.isRecording()) { svc.stopDictation(); return; }
        if (!svc.isEngineReady()) { Toast.makeText(this, "Модель ещё грузится", Toast.LENGTH_SHORT).show(); return; }
        if (!checkMic()) { requestMic(); return; }
        String lang = selectedLang();
        if (!"auto".equals(lang) && !mm.havePack(lang)) {
            offerDownload((LangItem) langSpinner.getSelectedItem());
            return;
        }
        svc.startDictation(lang);
    }

    // ---------------- расшифровка файла ----------------

    void pickFile() {
        if (svc == null || !svc.isEngineReady()) { Toast.makeText(this, "Модель ещё грузится", Toast.LENGTH_SHORT).show(); return; }
        String lang = selectedLang();
        if (!"auto".equals(lang) && !mm.havePack(lang)) {
            offerDownload((LangItem) langSpinner.getSelectedItem());
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try { startActivityForResult(i, REQ_FILE); }
        catch (Exception e) { Toast.makeText(this, "Нет проводника файлов", Toast.LENGTH_SHORT).show(); }
    }

    void runFile(final Uri uri) {
        final String lang = selectedLang();
        final boolean withTime = getSharedPreferences("prefs", 0).getBoolean("times", false);
        fileBtn.setEnabled(false);
        status.setText("Расшифровка файла…");
        svc.fileBusy = true;
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder acc = new StringBuilder();
                try {
                    FileTrans.run(svc, svc.lid, lang, mm.allCodes(), getApplicationContext(), uri, withTime,
                            new FileTrans.Sink() {
                                public void onProgress(final int pct) {
                                    ui.post(new Runnable() { public void run() { status.setText("Файл: " + pct + "%"); } });
                                }
                                public void onLine(final String line) {
                                    if (acc.length() > 0) acc.append("\n");
                                    acc.append(line);
                                    ui.post(new Runnable() { public void run() { svc.appendFileText(line); } });
                                }
                                public void onLang(final String code) {
                                    ui.post(new Runnable() { public void run() { status.setText("Файл, язык: " + displayName(code)); } });
                                }
                            });
                    ui.post(new Runnable() { public void run() { status.setText("Файл расшифрован"); } });
                } catch (final Exception e) {
                    ui.post(new Runnable() { public void run() { status.setText("Файл: ошибка — " + e.getMessage()); } });
                } finally {
                    ui.post(new Runnable() { public void run() { fileBtn.setEnabled(true); if (svc != null) svc.fileBusy = false; } });
                }
            }
        }, "file-trans").start();
    }

    // ------- adb-отладка: расшифровать файл без UI, результат в debug_out.txt -------
    void runDebugFile() {
        final String f = debugFile;
        final String lang = debugLang == null ? "ru" : debugLang;
        debugFile = null;
        L.d("runDebugFile: " + f + " lang=" + lang);
        new Thread(new Runnable() {
            public void run() {
                final StringBuilder acc = new StringBuilder();
                long t0 = System.currentTimeMillis();
                try {
                    java.io.File local;
                    if (f.startsWith("http")) {
                        // скачать по HTTP в кэш (adb-push файлы приложение не видит — EACCES на ColorOS)
                        local = new java.io.File(getCacheDir(), f.substring(f.lastIndexOf('/') + 1));
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(f).openConnection();
                        c.setConnectTimeout(10000);
                        c.setReadTimeout(30000);
                        java.io.InputStream in = c.getInputStream();
                        java.io.FileOutputStream fd = new java.io.FileOutputStream(local);
                        byte[] buf = new byte[64 * 1024];
                        int r;
                        while ((r = in.read(buf)) > 0) fd.write(buf, 0, r);
                        fd.close();
                        in.close();
                        L.d("debug file downloaded: " + local.length() + " bytes");
                    } else {
                        local = new java.io.File(f);
                    }
                    FileTrans.run(svc, svc.lid, lang, mm.allCodes(), getApplicationContext(),
                            Uri.fromFile(local), false, new FileTrans.Sink() {
                                public void onProgress(int pct) { }
                                public synchronized void onLine(String line) {
                                    if (acc.length() > 0) acc.append("\n");
                                    acc.append(line);
                                }
                                public void onLang(String code) { L.d("debug file: lang=" + code); }
                            });
                    java.io.File out = new java.io.File(getExternalFilesDir(null), "debug_out.txt");
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(out);
                    fo.write(acc.toString().getBytes("UTF-8"));
                    fo.close();
                    L.d("debug file done in " + (System.currentTimeMillis() - t0) + " ms, "
                            + acc.length() + " chars -> " + out.getAbsolutePath());
                } catch (Exception e) {
                    L.e("debug file fail", e);
                    try {
                        java.io.File out = new java.io.File(getExternalFilesDir(null), "debug_out.txt");
                        java.io.FileOutputStream fe = new java.io.FileOutputStream(out);
                        fe.write(android.util.Log.getStackTraceString(e).getBytes("UTF-8"));
                        fe.close();
                    } catch (Exception ignored) { }
                }
            }
        }, "debug-file").start();
    }

    // ---------------- сохранение ----------------

    void saveViaPicker() {
        if (svc == null) return;
        svc.saveNote();
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/plain");
        java.util.Calendar c = java.util.Calendar.getInstance();
        i.putExtra(Intent.EXTRA_TITLE, String.format("dictnote-%04d%02d%02d-%02d%02d.txt",
                c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH),
                c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE)));
        try { startActivityForResult(i, REQ_SAVE); }
        catch (Exception e) { Toast.makeText(this, "Нет приложения для сохранения файла", Toast.LENGTH_SHORT).show(); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_SAVE) {
            try {
                java.io.OutputStream os = getContentResolver().openOutputStream(data.getData());
                os.write(text.getText().toString().getBytes("UTF-8"));
                os.close();
                Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Не удалось сохранить: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        } else if (req == REQ_FILE && data.getData() != null) {
            runFile(data.getData());
        }
    }

    void share() {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, text.getText().toString());
        startActivity(Intent.createChooser(i, "Поделиться"));
    }

    // ---------------- перевод ----------------

    void translateAll() {
        if (svc == null) return;
        SharedPreferences sp = getSharedPreferences("prefs", 0);
        final String pair = sp.getString("translPair", "ru-en");
        TranslManager tm = new TranslManager(this);
        if (!tm.pairComplete(pair)) {
            Toast.makeText(this, "Сначала скачайте пару «" + pair + "» в Настройках", Toast.LENGTH_LONG).show();
            return;
        }
        final String src = "auto".equals(selectedLang()) ? svc.lastLangCode : selectedLang();
        final String body = svc.getDisplayText();
        if (body.trim().isEmpty()) return;
        status.setText("Перевожу…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String tr = TranslManager.translate(pair, src, body);
                    ui.post(new Runnable() { public void run() { svc.appendNoteText("\n\n=== перевод ===\n" + tr); status.setText("Готов"); } });
                } catch (final Exception e) {
                    ui.post(new Runnable() { public void run() { status.setText("Перевод: " + e.getMessage()); } });
                }
            }
        }, "transl-all").start();
    }

    void toggleLive() {
        final SharedPreferences sp = getSharedPreferences("prefs", 0);
        boolean on = !sp.getBoolean("liveTransl", false);
        if (on) {
            String pair = sp.getString("translPair", "ru-en");
            if (!new TranslManager(this).pairComplete(pair)) {
                Toast.makeText(this, "Сначала скачайте пару «" + pair + "» в Настройках", Toast.LENGTH_LONG).show();
                return;
            }
        }
        sp.edit().putBoolean("liveTransl", on).apply();
        updateLiveBtn();
        Toast.makeText(this, on ? "Переводить сразу: вкл" : "Переводить сразу: выкл", Toast.LENGTH_SHORT).show();
    }

    void updateLiveBtn() {
        boolean on = getSharedPreferences("prefs", 0).getBoolean("liveTransl", false);
        liveBtn.setText(on ? "⚡✓" : "⚡");
        // setBackgroundColor() подменяет inset-drawable кнопки плоским цветом —
        // плашка становится выше/шире соседей и «вылезает» из ряда. Красим
        // родной фон тинтом: форма, скругления и отступы сохраняются.
        if (on) {
            // копия родного фона: mutate() вернул бы тот же объект и «заразил»
            // зелёным и выключенное состояние
            android.graphics.drawable.Drawable d = liveBtnBg.getConstantState() != null
                ? liveBtnBg.getConstantState().newDrawable().mutate() : null;
            if (d != null) {
                d.setTint(Color.rgb(150, 210, 150));
                liveBtn.setBackground(d);
            } else {
                liveBtn.setBackgroundColor(Color.rgb(150, 210, 150));
            }
        } else {
            liveBtn.setBackground(liveBtnBg);
        }
        // на зелёной плашке в тёмной теме белый текст читается плохо — красим в чёрный
        if (on) liveBtn.setTextColor(Color.BLACK); else liveBtn.setTextColor(liveBtnFg);
    }

    // ---------------- разрешения ----------------

    boolean checkMic() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    void requestMic() {
        requestPermissions(new String[] { android.Manifest.permission.RECORD_AUDIO }, REQ_MIC);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        if (req == REQ_MIC && grants.length > 0 && grants[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
            status.setText("Готов");
        else
            status.setText("Нет доступа к микрофону — диктовка недоступна");
    }

    // ---------------- меню: настройки / о программе ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Настройки");
        menu.add(0, 2, 1, "О программе");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) { startActivity(new Intent(this, SettingsActivity.class)); return true; }
        if (item.getItemId() == 2) { showAbout(); return true; }
        return super.onOptionsItemSelected(item);
    }


    void offerDownload(final LangItem it) {
        new AlertDialog.Builder(this)
                .setTitle("Нужна модель")
                .setMessage("Язык «" + it.name + "» — модель скачается один раз (~30–40 МБ) и дальше работает офлайн.")
                .setPositiveButton("Скачать", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        status.setText("Скачиваю " + it.code + "…");
                        ModelManager.Pack p = mm.packFor(it.code);
                        mm.download(p.file, new ModelManager.Progress() {
                            public void onProgress(int pct) { }
                            public void onDone(final String err) {
                                ui.post(new Runnable() {
                                    public void run() {
                                        status.setText(err == null ? "Готов" : "Скачивание не удалось: " + err);
                                        buildLangList();
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("DictNote")
                .setMessage("Локальный блокнот-диктофон. Распознавание речи — tinyasr (GPL-3.0), полностью офлайн.\n\n"
                        + "Движок: github.com/dkaraush/tinyasr\nМодели: huggingface.co/TelegramMessenger/TinyASR\nПриложение: github.com/Xordata/dictnote\n\n"
                        + "tinyasr API v" + Native.nativeVersion())
                .setPositiveButton("Закрыть", null)
                .show();
    }
}
