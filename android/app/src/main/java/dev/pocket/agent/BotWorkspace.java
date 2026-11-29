package dev.pocket.agent;

import android.content.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;

/** Clean Settings shell for DigitalDost: Accessibility, BYOK, BYOS, and Permissions. */
final class BotWorkspace {
    private final BotsActivity app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout body;
    private String project = "", screen = "";
    private int generation;

    BotWorkspace(BotsActivity app) { this.app = app; }
    void resetDirectory() {}
    void stop() { generation++; main.removeCallbacksAndMessages(null); }

    private int dp(int n) { return app.dp(n); }
    private LinearLayout column() { return app.column(); }
    private LinearLayout row() { return app.row(); }
    private TextView text(String s, int n) { return app.text(s, n); }
    private Button button(LinearLayout p, String s, Runnable click) { return app.button(p, s, click, false); }

    private LinearLayout scrolling() {
        ScrollView scroll = new ScrollView(app);
        scroll.setClipToPadding(false);
        scroll.setPadding(0, 0, 0, dp(96));
        LinearLayout content = column();
        content.setPadding(dp(4), dp(12), dp(4), dp(16));
        scroll.addView(content);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        return content;
    }

    void show(LinearLayout parent, String tab, String id) {
        stop();
        body = parent;
        body.removeAllViews();
        project = id;
        screen = tab;
        if (tab.equals("Settings")) settingsHome();
        else if (tab.equals("Accessibility")) accessibilitySettings();
        else if (tab.equals("BYOK")) settings();
        else if (tab.equals("Remote")) remoteBackendSettings();
        else if (tab.equals("Subscriptions")) subscriptions();
        else if (tab.equals("Permissions")) app.permissionSettings(scrolling());
    }

    private void settings() {
        final int epoch = generation;
        LinearLayout content = scrolling();
        JSONObject backendSaved = app.currentState().optJSONObject("settings");
        final boolean hasBackend = backendSaved != null;
        JSONObject saved = hasBackend ? backendSaved : DostAiAgent.loadAsSettingsJson(app);
        content.addView(app.muted("Connect your own LLM API key for DigitalDost (BYOK).", 13));
        final int[] protocol = { saved.optString("api").equals("anthropic-messages") ? 2 : saved.optString("api").equals("openai-completions") ? 1 : 0 };
        LinearLayout protocols = AgentStyle.segment(app);
        Button openai = button(protocols, "OpenAI Compatible", () -> {});
        Button anthropic = button(protocols, "Anthropic Compatible", () -> {});
        for (Button choice : new Button[]{openai, anthropic}) {
            choice.setTextSize(AgentStyle.scaled(12));
            choice.setLayoutParams(new LinearLayout.LayoutParams(0, dp(48), 1));
        }
        Runnable renderProtocol = () -> {
            AgentStyle.selected(openai, protocol[0] != 2);
            AgentStyle.selected(anthropic, protocol[0] == 2);
        };
        openai.setOnClickListener(v -> { protocol[0] = 1; renderProtocol.run(); });
        anthropic.setOnClickListener(v -> { protocol[0] = 2; renderProtocol.run(); });
        renderProtocol.run();
        content.addView(protocols, new LinearLayout.LayoutParams(-1, dp(56)));

        EditText base = app.field(content, "Base URL", saved.optString("baseUrl"), false);
        EditText key = app.field(content, saved.optBoolean("hasKey") ? "API key - saved; blank keeps it" : "API key", "", true);
        EditText model = app.field(content, "Model name", saved.optString("model"), false);
        if (saved.optBoolean("hasKey")) {
            key.setHint("Loading saved key…");
            app.marketplaceRequest("GET", "/settings/key", null, value -> {
                if (epoch == generation && key.getText().length() == 0) {
                    key.setText(((JSONObject) value).optString("apiKey"));
                    key.setHint("API key");
                }
            }, error -> {
                if (epoch == generation) key.setHint("Saved key; leave blank to keep or enter a replacement");
            });
        }
        CheckBox reveal = new CheckBox(app);
        reveal.setText("Show API key");
        reveal.setTextColor(AgentStyle.MUTED);
        reveal.setMinHeight(dp(48));
        content.addView(reveal);
        reveal.setOnCheckedChangeListener((v, on) -> key.setTransformationMethod(on ? null : android.text.method.PasswordTransformationMethod.getInstance()));

        LinearLayout advanced = column();
        button(content, "Advanced model options", () -> advanced.setVisibility(advanced.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        content.addView(advanced);
        advanced.setVisibility(View.GONE);
        CheckBox responses = new CheckBox(app);
        responses.setText("Use OpenAI Responses API");
        responses.setTextColor(AgentStyle.TEXT);
        responses.setChecked(protocol[0] == 0);
        responses.setMinHeight(dp(48));
        advanced.addView(responses);
        responses.setOnCheckedChangeListener((v, on) -> { protocol[0] = on ? 0 : 1; renderProtocol.run(); });
        EditText context = app.field(advanced, "Context tokens", saved.optString("contextWindow"), false);
        EditText max = app.field(advanced, "Maximum output tokens", saved.optString("maxTokens"), false);

        java.util.function.Supplier<JSONObject> connection = () -> app.json(
            "provider", protocol[0] == 2 ? "anthropic" : "openai",
            "api", protocol[0] == 2 ? "anthropic-messages" : protocol[0] == 1 ? "openai-completions" : "openai-responses",
            "baseUrl", base.getText().toString().trim(),
            "model", model.getText().toString().trim(),
            "apiKey", key.getText().toString(),
            "contextWindow", Integer.parseInt(context.getText().toString()),
            "maxTokens", Integer.parseInt(max.getText().toString())
        );

        LinearLayout actions = row();
        content.addView(actions);
        app.button(actions, "Save settings", () -> {
            try {
                String prov = protocol[0] == 2 ? "anthropic" : "openai";
                DostAiAgent.saveConfig(app, prov, base.getText().toString().trim(), key.getText().toString(), model.getText().toString().trim());
                if (hasBackend) {
                    app.request("PUT", "/settings", connection.get(), v -> {
                        app.currentState().put("settings", v);
                        Toast.makeText(app, "Model connection saved", Toast.LENGTH_SHORT).show();
                    });
                } else {
                    Toast.makeText(app, "Model connection saved", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) { app.error(e); }
        }, true);
        button(actions, "Test API", () -> {
            try {
                if (hasBackend) {
                    app.request("POST", "/settings/test", connection.get(), v -> Toast.makeText(app, "Connected", Toast.LENGTH_SHORT).show());
                } else {
                    String prov = protocol[0] == 2 ? "anthropic" : "openai";
                    String enteredKey = key.getText().toString().trim();
                    String effectiveKey = enteredKey.isEmpty() ? DostAiAgent.loadConfig(app).apiKey : enteredKey;
                    DostAiAgent.Config cfg = new DostAiAgent.Config(prov, base.getText().toString().trim(), effectiveKey, model.getText().toString().trim());
                    Toast.makeText(app, "Testing API...", Toast.LENGTH_SHORT).show();
                    DostAiAgent.testConnection(cfg,
                        () -> Toast.makeText(app, "Connected!", Toast.LENGTH_SHORT).show(),
                        err -> Toast.makeText(app, "API test failed: " + err, Toast.LENGTH_LONG).show());
                }
            } catch (Exception e) { app.error(e); }
        });

        boolean byokCurrent = saved.optString("executionProvider", "byok").equals("byok");
        LinearLayout useAs = row();
        content.addView(useAs);
        app.button(useAs, byokCurrent ? "Your own key is active" : "Use your own key as the model", () -> {
            try {
                String prov = protocol[0] == 2 ? "anthropic" : "openai";
                DostAiAgent.saveConfig(app, prov, base.getText().toString().trim(), key.getText().toString(), model.getText().toString().trim());
                if (hasBackend) {
                    JSONObject payload = connection.get();
                    payload.put("executionProvider", "byok");
                    app.request("PUT", "/settings", payload, v -> {
                        app.currentState().put("settings", v);
                        Toast.makeText(app, "Your own key is now active", Toast.LENGTH_SHORT).show();
                    });
                } else {
                    Toast.makeText(app, "Your own key is now active", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) { app.error(e); }
        }, !byokCurrent);
        content.addView(app.muted("Companion logic and screen checks run on your phone. Model requests go only to your configured provider.", 12));
    }

    private void settingsRow(LinearLayout parent, String title, String subtitle, Runnable action, int icon) {
        LinearLayout item = row();
        item.setPadding(dp(8), dp(18), dp(8), dp(18));
        item.setMinimumHeight(dp(56));
        item.setFocusable(true);
        item.setContentDescription(title + (subtitle.isEmpty() ? "" : ". " + subtitle));
        if (icon != 0) {
            ImageView glyph = new ImageView(app);
            glyph.setImageResource(icon);
            glyph.setColorFilter(AgentStyle.MUTED);
            glyph.setPadding(dp(3), dp(3), dp(3), dp(3));
            item.addView(glyph, new LinearLayout.LayoutParams(dp(32), dp(32)));
        }
        LinearLayout labels = column();
        TextView heading = text(title, 17);
        heading.setTypeface(AgentStyle.font(app), Typeface.BOLD);
        labels.addView(heading);
        if (!subtitle.isEmpty()) labels.addView(app.muted(subtitle, 12));
        item.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        item.addView(app.muted(">", 20));
        item.setOnClickListener(v -> action.run());
        parent.addView(item);
        View divider = new View(app);
        divider.setBackgroundColor(AgentStyle.BORDER);
        parent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private void settingsHome() {
        LinearLayout content = scrolling();
        settingsRow(content, "Accessibility & Companion", "Read aloud, larger text, one step at a time, and developer trace", () -> app.showSettingsPage("Accessibility"), R.drawable.lucide_accessibility);
        settingsRow(content, "Bring your own subscription", "Install and sign in to a vendor CLI (BYOS)", () -> app.showSettingsPage("Subscriptions"), R.drawable.lucide_store);
        settingsRow(content, "Bring your own key", "Configure your LLM provider, base URL, and API key (BYOK)", () -> app.showSettingsPage("BYOK"), R.drawable.lucide_key_round);
        settingsRow(content, "Remote Backend (OCI / Server)", AgentApi.hasRemote(app) ? "Connected to " + AgentApi.loadRemoteUrl(app) : "Point DigitalDost to a cloud-hosted backend (e.g. OCI)", () -> app.showSettingsPage("Remote"), R.drawable.lucide_store);
        settingsRow(content, "Permissions & background", "Floating pill overlay, ARTEMIS accessibility, and voice data", () -> app.showSettingsPage("Permissions"), R.drawable.lucide_shield_check);
        if (!app.getSharedPreferences("bot-setup", 0).getBoolean("seen-v2", false)) {
            app.button(content, "Continue to Dost", app::completeSetup, true);
        }
    }

    private void remoteBackendSettings() {
        LinearLayout content = scrolling();
        content.addView(app.muted("Connect DigitalDost to a hosted backend (such as an Oracle Cloud / OCI VM or your laptop on LAN). Leave blank to use the local on-device mode.", 13));
        EditText urlField = app.field(content, "Backend URL (e.g. http://<OCI-IP>:8787)", AgentApi.loadRemoteUrl(app), false);
        EditText tokenField = app.field(content, "Backend Bearer Token (from token.json)", AgentApi.loadRemoteToken(app), true);

        LinearLayout actions = row();
        content.addView(actions);
        app.button(actions, "Save & Connect", () -> {
            String u = urlField.getText().toString().trim();
            String t = tokenField.getText().toString().trim();
            AgentApi.saveRemote(app, u, t);
            Toast.makeText(app, u.isEmpty() ? "Cleared remote backend (using local mode)" : "Saved remote backend — reconnecting...", Toast.LENGTH_SHORT).show();
            app.recreate();
        }, true);
        button(actions, "Test", () -> {
            String u = urlField.getText().toString().trim();
            String t = tokenField.getText().toString().trim();
            if (u.isEmpty() || t.isEmpty()) {
                Toast.makeText(app, "Enter both Backend URL and Token first", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(app, "Testing connection...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    AgentApi probe = new AgentApi(u, t, 15000);
                    probe.get("/state");
                    app.runOnUiThread(() -> Toast.makeText(app, "Connected to remote backend!", Toast.LENGTH_SHORT).show());
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                    app.runOnUiThread(() -> Toast.makeText(app, "Connection failed: " + msg, Toast.LENGTH_LONG).show());
                }
            }).start();
        });
        button(content, "Clear Remote Backend (Use Local)", () -> {
            AgentApi.saveRemote(app, "", "");
            Toast.makeText(app, "Cleared remote backend", Toast.LENGTH_SHORT).show();
            app.recreate();
        });
    }

    private void accessibilitySettings() {
        LinearLayout content = scrolling();
        content.addView(app.muted("These preferences apply immediately in both the main app and the floating Dost pill without losing your current step.", 13));
        SharedPreferences prefs = app.getSharedPreferences("dost-prefs", 0);
        addPrefSwitch(content, "Offline system-wide mode", "Handle English & Roman Urdu phone commands (open apps, call, read screen, scroll, tap safe buttons) 100% offline", prefs.getBoolean("offlineMode", true), on -> app.updateAccessibilityPref("offlineMode", on));
        addPrefSwitch(content, "Read aloud", "Speak guidance, errors, and review summaries using Android speech", prefs.getBoolean("readAloud", false), on -> app.updateAccessibilityPref("readAloud", on));
        addPrefSwitch(content, "Larger text", "Scale text across DigitalDost with clean vertical reflow", prefs.getBoolean("largerText", false), on -> app.updateAccessibilityPref("largerText", on));
        addPrefSwitch(content, "One step at a time", "Hide secondary chat history and show only the current step and primary controls", prefs.getBoolean("oneStepAtATime", false), on -> app.updateAccessibilityPref("oneStepAtATime", on));
        View divider = new View(app);
        divider.setBackgroundColor(AgentStyle.BORDER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(1));
        dlp.setMargins(0, dp(10), 0, dp(10));
        content.addView(divider, dlp);
        addPrefSwitch(content, "Developer trace", "Show the optional 5-agent decision, approval, and verification log", prefs.getBoolean("developerTrace", false), on -> app.updateAccessibilityPref("developerTrace", on));
    }

    private void addPrefSwitch(LinearLayout parent, String title, String subtitle, boolean checked, java.util.function.Consumer<Boolean> onChanged) {
        LinearLayout item = row();
        item.setPadding(dp(8), dp(14), dp(8), dp(14));
        item.setMinimumHeight(dp(56));
        LinearLayout labels = column();
        TextView heading = text(title, 16);
        heading.setTypeface(AgentStyle.font(app), Typeface.BOLD);
        labels.addView(heading);
        labels.addView(app.muted(subtitle, 12));
        item.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        Switch toggle = new Switch(app);
        toggle.setChecked(checked);
        toggle.setContentDescription(title);
        toggle.setMinWidth(dp(52));
        toggle.setMinHeight(dp(48));
        toggle.setOnCheckedChangeListener((v, on) -> onChanged.accept(on));
        item.addView(toggle);
        item.setOnClickListener(v -> toggle.setChecked(!toggle.isChecked()));
        parent.addView(item);
        View line = new View(app);
        line.setBackgroundColor(AgentStyle.BORDER);
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private void subscriptions() {
        final int epoch = generation;
        body.removeAllViews();
        SubscriptionsController controller = new SubscriptionsController(app, terminal -> login(terminal, epoch));
        body.addView(ModernSubscriptions.create(app, controller), new LinearLayout.LayoutParams(-1, -1));
        controller.load();
    }

    void login(JSONObject terminal, int epoch) {
        String id = terminal.optString("id");
        app.getSharedPreferences("bot-tools", 0).edit().putString("shell-root", id).apply();
        AgentSheet sheet = new AgentSheet(app, "Sign in to your subscription");
        TextView output = text("Starting vendor sign-in…", 13);
        output.setTextIsSelectable(true);
        sheet.content.addView(output);
        sheet.action("Refresh account status", () -> { sheet.dialog.dismiss(); show(body, "Subscriptions", project); }, true);
        sheet.show();
        pollLogin(id, output, sheet, epoch, new java.util.HashSet<>());
    }

    private void pollLogin(String id, TextView output, AgentSheet sheet, int epoch, java.util.Set<String> opened) {
        if (epoch != generation || !sheet.dialog.isShowing()) return;
        app.marketplaceRequest("GET", "/terminals/" + id, null, value -> {
            if (epoch != generation || !sheet.dialog.isShowing()) return;
            JSONObject terminal = (JSONObject) value;
            String clean = new String(android.util.Base64.decode(terminal.optString("output"), android.util.Base64.DEFAULT), java.nio.charset.StandardCharsets.UTF_8).replaceAll("\\x1B\\[[0-?]*[ -/]*[@-~]", "");
            output.setText(clean.substring(Math.max(0, clean.length() - 5000)));
            java.util.regex.Matcher urls = java.util.regex.Pattern.compile("https://[a-zA-Z0-9./?&=_~%+:#-]+").matcher(clean);
            while (urls.find()) {
                String url = urls.group();
                try {
                    String host = Uri.parse(url).getHost();
                    if (host != null && (host.equals("auth.openai.com") || host.equals("chatgpt.com") || host.equals("claude.ai") || host.equals("console.anthropic.com") || host.equals("accounts.google.com") || host.equals("opencode.ai")) && opened.add(url)) {
                        app.openUrl(url);
                        break;
                    }
                } catch (Exception ignored) {}
            }
            main.postDelayed(() -> pollLogin(id, output, sheet, epoch, opened), 1500);
        }, error -> {
            if (epoch == generation && sheet.dialog.isShowing()) {
                output.setText(error);
                main.postDelayed(() -> pollLogin(id, output, sheet, epoch, opened), 2500);
            }
        });
    }
}
