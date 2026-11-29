package dev.pocket.agent;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Native on-device BYOK AI phone-control agent (Anthropic & OpenAI compatible).
 * Works on both 32-bit (armeabi-v7a) and 64-bit phones without requiring the Linux/Node runtime.
 */
public final class DostAiAgent {
    private static final String TAG = "DostAiAgent";
    private static final String PREFS = "dost-byok";
    private static final int MAX_STEPS = 10;

    private static final ExecutorService NET = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());

    public static final class Config {
        public final String provider; // "anthropic" or "openai"
        public final String baseUrl;
        public final String apiKey;
        public final String model;

        public Config(String provider, String baseUrl, String apiKey, String model) {
            this.provider = provider == null || provider.isEmpty() ? "anthropic" : provider;
            this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
            this.apiKey = apiKey == null ? "" : apiKey.trim();
            this.model = model == null ? "" : model.trim();
        }

        public boolean isConfigured() {
            return !baseUrl.isEmpty() && !apiKey.isEmpty() && !model.isEmpty();
        }
    }

    public static Config loadConfig(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return new Config(
            p.getString("provider", "anthropic"),
            p.getString("baseUrl", ""),
            p.getString("apiKey", ""),
            p.getString("model", "")
        );
    }

    public static void saveConfig(Context ctx, String provider, String baseUrl, String apiKey, String model) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = p.edit()
            .putString("provider", provider == null || provider.isEmpty() ? "anthropic" : provider)
            .putString("baseUrl", baseUrl == null ? "" : baseUrl.trim())
            .putString("model", model == null ? "" : model.trim());
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            ed.putString("apiKey", apiKey.trim());
        }
        ed.apply();
    }

    public static JSONObject loadAsSettingsJson(Context ctx) {
        Config c = loadConfig(ctx);
        JSONObject o = new JSONObject();
        try {
            o.put("provider", c.provider);
            o.put("api", "anthropic".equals(c.provider) ? "anthropic-messages" : "openai-completions");
            o.put("baseUrl", c.baseUrl);
            o.put("model", c.model);
            o.put("hasKey", !c.apiKey.isEmpty());
            o.put("hasActiveKey", !c.apiKey.isEmpty());
            o.put("executionProvider", "byok");
            o.put("contextWindow", 128000);
            o.put("maxTokens", 1024);
        } catch (Exception ignored) {}
        return o;
    }

    public static void testConnection(Config cfg, Runnable onOk, Consumer<String> onError) {
        if (!cfg.isConfigured()) {
            UI.post(() -> onError.accept("Enter Base URL, API key, and Model name first."));
            return;
        }
        NET.execute(() -> {
            try {
                JSONArray msgs = new JSONArray();
                msgs.put(new JSONObject().put("role", "user").put("content", "Reply with OK"));
                String reply = callModel(cfg, "Reply with OK.", msgs);
                UI.post(() -> {
                    if (reply != null && !reply.isEmpty()) onOk.run();
                    else onError.accept("Empty response from model.");
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                UI.post(() -> onError.accept(msg));
            }
        });
    }

    private static final String SYSTEM_PROMPT =
        "You are Dost, a helpful bilingual (English & Roman Urdu) Android phone assistant.\n"
        + "You control the user's phone one step at a time using the live Accessibility UI tree.\n"
        + "ALWAYS respond with ONLY a single raw JSON object (no markdown fences, no extra prose).\n"
        + "Reply in the same language the user used (Roman Urdu if they used Roman Urdu, English otherwise).\n"
        + "\n"
        + "Available JSON actions:\n"
        + "1. {\"action\":\"open_app\",\"app\":\"YouTube\",\"say\":\"YouTube khol raha hoon\"}\n"
        + "2. {\"action\":\"tap_index\",\"index\":5,\"say\":\"Search button daba raha hoon\"}\n"
        + "3. {\"action\":\"tap_text\",\"text\":\"Search\",\"say\":\"Search daba raha hoon\"}\n"
        + "4. {\"action\":\"type_text\",\"text\":\"Junaid Jamshed naat\",\"submit\":true,\"say\":\"Naat search kar raha hoon\"}\n"
        + "5. {\"action\":\"scroll\",\"direction\":\"down\",\"say\":\"Neeche scroll kar raha hoon\"} (direction: down or up)\n"
        + "6. {\"action\":\"press_key\",\"key\":\"back\",\"say\":\"Wapas ja raha hoon\"} (key: back, home, recents, notifications)\n"
        + "7. {\"action\":\"dial\",\"target\":\"Ammi\",\"say\":\"Dialer khol raha hoon\"}\n"
        + "8. {\"action\":\"wait\",\"ms\":1500,\"say\":\"Thora intezar kar raha hoon\"}\n"
        + "9. {\"action\":\"done\",\"say\":\"Clear final reply to the user\"}\n"
        + "\n"
        + "Rules:\n"
        + "- Prefer tap_index using exact [index] from the current screen elements list.\n"
        + "- After opening an app or tapping Search, wait for the next screen observation before tapping results.\n"
        + "- SAFETY: NEVER send messages, make payments, delete data, or press the final Call/Confirm button—stop and use \"done\" to ask the user to press it themselves.\n"
        + "- If the user is just chatting or asking a general question that doesn't need phone navigation, immediately use \"done\" with a helpful answer.";

    private final DostOfflineController controller;
    private volatile boolean cancelled = false;

    public DostAiAgent(DostOfflineController controller) {
        this.controller = controller;
    }

    public void cancel() {
        cancelled = true;
    }

    public void run(Context ctx, String userRequest, int generation) {
        cancelled = false;
        Config cfg = loadConfig(ctx);
        if (!cfg.isConfigured()) {
            controller.finishAi(generation, "Configure your API key in Settings > Bring your own key first (or turn Offline mode ON).");
            return;
        }
        controller.updateAiStatus(generation, "Dost is thinking...", false);
        NET.execute(() -> {
            JSONArray history = new JSONArray();
            String installedApps = controller.installedAppsSummary();
            try {
                for (int step = 0; step < MAX_STEPS; step++) {
                    if (cancelled || !controller.isGeneration(generation)) return;

                    String screenSummary = controller.observeScreenForAi();
                    StringBuilder userTurn = new StringBuilder();
                    if (step == 0) {
                        userTurn.append("User request: ").append(userRequest).append("\n");
                        if (!installedApps.isEmpty()) {
                            userTurn.append("Installed apps (sample): ").append(installedApps).append("\n");
                        }
                    } else {
                        userTurn.append("Step ").append(step + 1).append(" observation after previous action.\n");
                    }
                    userTurn.append("Current screen:\n").append(screenSummary);

                    history.put(new JSONObject().put("role", "user").put("content", userTurn.toString()));

                    String raw = callModel(cfg, SYSTEM_PROMPT, history);
                    if (cancelled || !controller.isGeneration(generation)) return;

                    history.put(new JSONObject().put("role", "assistant").put("content", raw));

                    JSONObject cmd = parseJsonAction(raw);
                    if (cmd == null) {
                        controller.finishAi(generation, raw.trim());
                        return;
                    }
                    String action = cmd.optString("action", "done").trim().toLowerCase();
                    String say = cmd.optString("say", "").trim();

                    if ("done".equals(action) || "ask_user".equals(action)) {
                        controller.finishAi(generation, say.isEmpty() ? "Done." : say);
                        return;
                    }

                    if (!say.isEmpty()) {
                        controller.updateAiStatus(generation, say, false);
                    }

                    String outcome = controller.executeAiActionBlocking(generation, cmd);
                    if (cancelled || !controller.isGeneration(generation)) return;

                    history.put(new JSONObject().put("role", "user").put("content", "Action result: " + outcome));
                    Thread.sleep(1100);
                }
                controller.finishAi(generation, "Reached the step limit. Let me know if you want me to continue.");
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Log.w(TAG, "AI agent error", e);
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                controller.finishAi(generation, "AI error: " + msg);
            }
        });
    }

    private static JSONObject parseJsonAction(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(s.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private static String callModel(Config cfg, String systemPrompt, JSONArray messages) throws Exception {
        if ("anthropic".equals(cfg.provider)) {
            return callAnthropic(cfg, systemPrompt, messages);
        }
        return callOpenAi(cfg, systemPrompt, messages);
    }

    private static String callAnthropic(Config cfg, String systemPrompt, JSONArray messages) throws Exception {
        String endpoint = cfg.baseUrl.replaceAll("/+$", "");
        if (!endpoint.endsWith("/v1/messages")) {
            endpoint = endpoint.endsWith("/v1") ? endpoint + "/messages" : endpoint + "/v1/messages";
        }
        JSONObject body = new JSONObject();
        body.put("model", cfg.model);
        body.put("max_tokens", 512);
        body.put("system", systemPrompt);
        body.put("messages", messages);

        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("x-api-key", cfg.apiKey);
        conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey);
        conn.setRequestProperty("anthropic-version", "2023-06-01");

        byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) { os.write(out); }

        int code = conn.getResponseCode();
        String resp = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) {
            throw new RuntimeException("HTTP " + code + ": " + truncate(resp, 240));
        }
        JSONObject json = new JSONObject(resp);
        JSONArray content = json.optJSONArray("content");
        if (content != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject block = content.optJSONObject(i);
                if (block != null && "text".equals(block.optString("type"))) {
                    sb.append(block.optString("text"));
                }
            }
            return sb.toString().trim();
        }
        return resp;
    }

    private static String callOpenAi(Config cfg, String systemPrompt, JSONArray messages) throws Exception {
        String endpoint = cfg.baseUrl.replaceAll("/+$", "");
        if (!endpoint.endsWith("/chat/completions")) {
            endpoint = endpoint.endsWith("/v1") ? endpoint + "/chat/completions" : endpoint + "/v1/chat/completions";
        }
        JSONArray full = new JSONArray();
        full.put(new JSONObject().put("role", "system").put("content", systemPrompt));
        for (int i = 0; i < messages.length(); i++) full.put(messages.get(i));

        JSONObject body = new JSONObject();
        body.put("model", cfg.model);
        body.put("max_tokens", 512);
        body.put("messages", full);

        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey);

        byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) { os.write(out); }

        int code = conn.getResponseCode();
        String resp = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
        if (code < 200 || code >= 300) {
            throw new RuntimeException("HTTP " + code + ": " + truncate(resp, 240));
        }
        JSONObject json = new JSONObject(resp);
        JSONArray choices = json.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject msg = choices.optJSONObject(0).optJSONObject("message");
            if (msg != null) return msg.optString("content", "").trim();
        }
        return resp;
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[4096];
        int n;
        try (InputStream s = in) {
            while ((n = s.read(tmp)) != -1) buf.write(tmp, 0, n);
        }
        return buf.toString("UTF-8");
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
