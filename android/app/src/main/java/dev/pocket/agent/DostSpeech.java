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
        boolean enabled = context.getSharedPreferences("dost-prefs", 0).getBoolean("readAloud", true);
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

    public static void acknowledgeCommand(Context context, String command) {
        if (command == null || command.trim().isEmpty()) return;
        String t = command.toLowerCase(Locale.ROOT);
        boolean urdu = t.matches(".*(\\b(kholo|chalao|karo|kardo|kar\\s+do|bhejo|mera|meri|apna|yaar|pe|ki|ka|se|upar|neechay|kam|barhao|band|mat|karna|ji|haan)\\b|[\\u0600-\\u06FF]).*");
        String reply;
        if (t.contains("youtube") || t.matches(".*\\byt\\b.*")) {
            reply = urdu ? "Ji, YouTube khol kar video chala raha hoon." : "Got it, opening YouTube for you.";
        } else if (t.contains("bykea")) {
            reply = urdu ? "Ji, Bykea khol kar ride check kar raha hoon." : "Got it, opening Bykea to check your ride.";
        } else if (t.contains("indrive")) {
            reply = urdu ? "Ji, inDrive khol kar ride check kar raha hoon." : "Got it, opening inDrive to check your ride.";
        } else if (t.contains("foodpanda")) {
            reply = urdu ? "Ji, foodpanda khol raha hoon." : "Got it, opening foodpanda for you.";
        } else if (t.contains("ssgc") || t.contains("sngpl") || t.contains("sui") || t.contains("gas") || t.contains("viewbill")) {
            reply = urdu ? "Ji, Sui Gas bill khol raha hoon." : "Got it, opening the Sui Gas bill page.";
        } else if (t.contains("brightness")) {
            reply = urdu ? "Ji, screen ki brightness adjust kar raha hoon." : "Got it, adjusting your screen brightness.";
        } else if (t.contains("flash") || t.contains("torch")) {
            reply = urdu ? "Ji, flashlight adjust kar raha hoon." : "Got it, toggling your flashlight.";
        } else if (t.contains("whatsapp")) {
            reply = urdu ? "Ji, WhatsApp khol raha hoon." : "Got it, opening WhatsApp for you.";
        } else {
            reply = urdu ? "Ji, samajh gaya, abhi kar raha hoon." : "Got it, working on that now.";
        }
        speak(context, reply, false);
    }

    public static void stop() {
        pending = "";
        if (tts != null) {
            try { tts.stop(); } catch (Exception ignored) {}
        }
    }
}
