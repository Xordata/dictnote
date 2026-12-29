package world.xor.dictnote;

import android.util.Log;

// единый тег логов для отладки по adb: adb logcat -s DictNote:V
final class L {
    static void d(String m) { Log.d("DictNote", m); }
    static void e(String m, Throwable t) { Log.e("DictNote", m, t); }
}
