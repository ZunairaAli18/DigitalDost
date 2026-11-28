package dev.pocket.agent;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import java.util.Locale;

/** Shared Android TextToSpeech manager for DigitalDost Read Aloud mode. */
public final class DostSpeech {
    private static volatile TextToSpeech tts;
    private static volatile boolean ready;
    private static volatile String pending = "";

    private DostSpeech() {}

    public static synchronized void init(Context context) {
        if (tts != null) return;
        Context app = context.getApplicationContext();
        tts = new TextToSpeech(app, status -> {
            if (status == TextToSpeech.SUCCESS && tts != null) {
                int res = tts.setLanguage(Locale.US);
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.getDefault());
                }
                tts.setSpeechRate(0.95f);
                ready = true;
                String queued = pending;
                pending = "";
                if (queued != null && !queued.isEmpty()) {
                    tts.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "dost-" + System.currentTimeMillis());
                }
            }
        });
    }

    public static void speak(Context context, String text, boolean force) {
        if (text == null || text.trim().isEmpty()) return;
        boolean enabled = context.getSharedPreferences("dost-prefs", 0).getBoolean("readAloud", false);
        if (!force && !enabled) return;
        init(context);
        String clean = text.replaceAll("[*_`#]+", "").replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return;
        if (ready && tts != null) {
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "dost-" + System.currentTimeMillis());
        } else {
            pending = clean;
        }
    }

    public static void stop() {
        pending = "";
        if (tts != null) {
            try { tts.stop(); } catch (Exception ignored) {}
        }
    }
}
