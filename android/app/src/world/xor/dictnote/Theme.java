package world.xor.dictnote;

import android.content.Context;
import android.content.res.Configuration;

// Подбор цветов в коде под текущий режим (светлый/тёмный).
// Сама тема окна переключается системно через values/values-night styles.xml.
public final class Theme {
    private Theme() { }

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
