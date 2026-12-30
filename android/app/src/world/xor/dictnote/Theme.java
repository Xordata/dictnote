package world.xor.dictnote;

import android.content.Context;
import android.content.res.Configuration;

// Подбор цветов в коде под текущий режим (светлый/тёмный).
// Сама тема окна переключается системно через values/values-night styles.xml.
public final class Theme {
    private Theme() { }

    // «theme» в prefs: auto | light | dark. wrap() подменяет uiMode контекста,
    // чтобы values-night применялся и при принудительном выборе темы.
    public static Context wrap(Context base) {
        String t = base.getSharedPreferences("prefs", 0).getString("theme", "auto");
        int mode = "light".equals(t) ? Configuration.UI_MODE_NIGHT_NO
                 : "dark".equals(t)  ? Configuration.UI_MODE_NIGHT_YES : 0;
        if (mode == 0) return base;
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        cfg.uiMode = (cfg.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
        return base.createConfigurationContext(cfg);
    }

    // выбрана принудительная тема, а контекст активити ей не соответствует → recreate()
    public static boolean mismatch(Context c) {
        String t = c.getSharedPreferences("prefs", 0).getString("theme", "auto");
        int want = "light".equals(t) ? Configuration.UI_MODE_NIGHT_NO
                 : "dark".equals(t)  ? Configuration.UI_MODE_NIGHT_YES : 0;
        if (want == 0) return false;
        return (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) != want;
    }

    public static boolean dark(Context c) {
        return (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    // фон текстовых полей («бумажный» в светлом, графитовый в тёмном)
    public static int noteBg(Context c) { return dark(c) ? 0xFF1E1E1E : 0xFFFFFFFF; }
    // зелёная подпись языка
    public static int accent(Context c) { return dark(c) ? 0xFF9CCC65 : 0xFF006400; }
    // строка «пара уже скачана» / обычная строка
    public static int rowHave(Context c) { return dark(c) ? 0xFF81C784 : 0xFF2E7D32; }
    public static int rowPlain(Context c) { return dark(c) ? 0xFFD0D0D0 : 0xFF333333; }
    // второстепенный текст (заголовки секций, подсказки)
    public static int hint(Context c) { return dark(c) ? 0xFF9E9E9E : 0xFF666666; }
    public static int hint2(Context c) { return dark(c) ? 0xFF8A8A8A : 0xFF888888; }
}
