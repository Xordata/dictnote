package world.xor.dictnote;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import java.util.Locale;

// Системный TTS: озвучивание перевода, если в системе есть голос языка.
// Настройка ttsSpeak (по умолчанию вкл). Коды языков — OPUS (jap -> ja).
public class TtsHelper {
    private TextToSpeech tts;
    private boolean ready;
    private final Context ctx;

    public TtsHelper(Context c) {
        ctx = c.getApplicationContext();
        tts = new TextToSpeech(ctx, new TextToSpeech.OnInitListener() {
            public void onInit(int status) { ready = status == TextToSpeech.SUCCESS; }
        });
    }

    public static String tag(String code) { return "jap".equals(code) ? "ja" : code; }

    // true — поставлено в очередь; false — выключено/не готово/нет голоса языка
    public boolean speak(String text, String langCode) {
        if (!enabled() || !ready || tts == null || text == null || text.isEmpty()) return false;
        Locale loc = Locale.forLanguageTag(tag(langCode));
        int av = tts.isLanguageAvailable(loc);
        if (av == TextToSpeech.LANG_MISSING_DATA || av == TextToSpeech.LANG_NOT_SUPPORTED) return false;
        tts.setLanguage(loc);
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "dictnote");
        return true;
    }

    public boolean enabled() {
        return ctx.getSharedPreferences("prefs", 0).getBoolean("ttsSpeak", true);
    }

    public void shutdown() {
        if (tts != null) { tts.shutdown(); tts = null; }
    }
}
