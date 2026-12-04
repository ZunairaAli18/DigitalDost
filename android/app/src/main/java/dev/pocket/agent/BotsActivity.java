package dev.pocket.agent;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/**
 * Unified DigitalDost companion shell adapted directly from PockoBots.
 * Preserves PockoBots' obsidian/glass UI/UX, Cupertino chat, BYOK/BYOS settings,
 * ARTEMIS accessibility bridge, and floating Dost pill front-and-center, while
 * removing multi-bot creation, Marketplace, MCP management, and developer chrome.
 */
public class BotsActivity extends androidx.activity.ComponentActivity {
    static volatile boolean foreground;
    private static final int VOICE_REQUEST_CODE = 7101;
    private static final int ATTACH_IMAGE_REQUEST_CODE = 7102;
    private static final int TAKE_IMAGE_REQUEST_CODE = 7103;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final ExecutorService inputs = Executors.newSingleThreadExecutor();

    private AgentApi api;
    private JSONObject state = new JSONObject(), detail;
    private String selected = "", screen = "Chat", draft = "", signature = "";
    private LinearLayout page, body, thread, replyBanner;
    private FrameLayout root, dockOverlay;
    private EditText composer;
    private ChatScrollView chatScroll;
    private boolean visible, polling, pendingRefresh, pendingRebuild, follow = true;
    private String replyQuote = "", pendingRead = "";
    private final ArrayList<String> messageRows = new ArrayList<>();
    private View jumpToLatest;
    private WorkingAvatarView headerAvatar;
    private AgentIcon composerAction;
    private boolean chatBusy;
    private JSONObject currentJob;
    private int pendingMotion = 0, navigationEpoch = 0;
    private boolean animatePage;
    private BotWorkspace workspace;
    private ChatMarkdown markdown;
    private final Runnable poll = () -> refresh(false);
    private JSONArray providerList;
    private JSONObject modelCatalogue;
    private String modelCatalogueProvider = "";
    private LinearLayout dostPanelContainer;
    private JSONObject dostState = new JSONObject();
    private String lastSpokenStep = "";
    private String lastOfflineReply = "";
    private String pendingAttachmentLabel = "";
    private TextView floatingHintTag;
    private DostOfflineController offline;
    private final DostOfflineController.Listener offlineListener = () -> {
        if (isDestroyed()) return;
        if (offline != null && offline.isActive() && !offline.isRunning()) {
            String st = offline.getStatus();
            if (st != null && !st.isEmpty() && !st.equals(lastOfflineReply) && !selected.isEmpty() && api != null) {
                lastOfflineReply = st;
                requestQuiet("POST", "/bots/" + selected + "/note", json("role", "assistant", "text", st), v -> refresh(false), () -> {});
            }
        }
        if (screen.equals("Chat")) renderDostPanel();
    };

    interface Result { void done(Object value) throws Exception; }

    void marketplaceRequest(String method, String path, JSONObject data, Result done, java.util.function.Consumer<String> failed) {
        if (api == null) return;
        AgentApi connection = api;
        io.execute(() -> {
            try {
                Object value = connection.request(method, path, data);
                main.post(() -> {
                    if (!isDestroyed()) try { done.done(value); } catch (Exception e) { failed.accept(e.getMessage()); }
                });
            } catch (Exception e) {
                main.post(() -> { if (!isDestroyed()) failed.accept(e.getMessage()); });
            }
        });
    }

    int dp(int n) { return AgentStyle.dp(this, n); }
    String getSelectedBotId() { return selected; }
    JSONObject json(Object... pairs) {
        JSONObject value = new JSONObject();
        try { for (int i = 0; i < pairs.length; i += 2) value.put((String) pairs[i], pairs[i + 1]); }
        catch (Exception e) { throw new IllegalArgumentException(e); }
        return value;
    }
    JSONObject currentState() { return state; }
    Handler mainHandler() { return main; }
    LinearLayout column() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    LinearLayout row() { LinearLayout v = new LinearLayout(this); v.setGravity(Gravity.CENTER_VERTICAL); return v; }
    TextView text(String value, int size) { TextView v = AgentStyle.text(this, value, size); v.setPadding(dp(8), dp(6), dp(8), dp(6)); return v; }
    TextView muted(String value, int size) { TextView v = text(value, size); v.setTextColor(AgentStyle.MUTED); return v; }
    Button button(LinearLayout parent, String title, Runnable action, boolean primary) {
        Button v = new Button(this); v.setText(title); AgentStyle.button(v, primary); parent.addView(v);
        v.setOnClickListener(w -> action.run()); return v;
    }
    EditText field(LinearLayout parent, String label, String value, boolean secret) {
        parent.addView(text(label, 12)); EditText v = new EditText(this); AgentStyle.input(v);
        v.setSingleLine(true); if (secret) v.setInputType(129); v.setText(value); parent.addView(v); return v;
    }
    void request(String method, String path, JSONObject data, Result done) { requestQuiet(method, path, data, done, () -> {}, true); }
    void requestQuiet(String method, String path, JSONObject data, Result done, Runnable failed) { requestQuiet(method, path, data, done, failed, false); }
    private void requestQuiet(String method, String path, JSONObject data, Result done, Runnable failed, boolean showError) {
        if (api == null) return;
        AgentApi connection = api;
        io.execute(() -> {
            try {
                Object value = connection.request(method, path, data);
                main.post(() -> {
                    if (!isDestroyed()) try { done.done(value); } catch (Exception e) { android.util.Log.e("DIGITAL_DOST", "done callback error", e); error(e); }
                });
            } catch (Exception e) {
                android.util.Log.e("DIGITAL_DOST", "request error: " + method + " " + path, e);
                main.post(() -> { if (!isDestroyed()) { failed.run(); if (showError) error(e); } });
            }
        });
    }
    void terminalInput(String id, JSONObject data) {
        AgentApi connection = api; if (connection == null) return;
        inputs.execute(() -> { try { connection.request("POST", "/terminals/" + id + "/input", data); } catch (Exception ignored) {} });
    }
    void error(Exception e) { AgentSheet.message(this, "DigitalDost", e.getMessage()); }
    void openUrl(String url) {
        try {
            Uri parsed = Uri.parse(url);
            if (!Arrays.asList("http", "https").contains(parsed.getScheme())) throw new IllegalArgumentException("Use an HTTP or HTTPS link");
            Intent chromeIntent = new Intent(Intent.ACTION_VIEW, parsed);
            chromeIntent.setPackage("com.android.chrome");
            try { startActivity(chromeIntent); }
            catch (android.content.ActivityNotFoundException notChrome) { startActivity(new Intent(Intent.ACTION_VIEW, parsed)); }
        } catch (Exception e) { error(e); }
    }

    private void showLoadingScreen(String subtitle) {
        FrameLayout loading = new FrameLayout(this);
        loading.setBackgroundColor(AgentStyle.BACK);
        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        center.setPadding(dp(32), dp(32), dp(32), dp(32));

        View logo = new View(this);
        logo.setBackground(new MascotDrawable(dp(96)));
        logo.setContentDescription("DigitalDost amber mascot");
        center.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(96)));

        TextView title = new TextView(this);
        title.setText("DigitalDost");
        title.setTextColor(AgentStyle.TEXT);
        title.setTextSize(AgentStyle.scaled(26));
        title.setLetterSpacing(-0.04f);
        title.setTypeface(AgentStyle.font(this), Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.topMargin = dp(20);
        center.addView(title, tlp);

        TextView sub = new TextView(this);
        sub.setText(subtitle != null && !subtitle.isEmpty() ? subtitle : "Starting your DigitalDost companion…");
        sub.setTextColor(AgentStyle.MUTED);
        sub.setTextSize(AgentStyle.scaled(14));
        sub.setLetterSpacing(-0.04f);
        sub.setTypeface(AgentStyle.font(this));
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.topMargin = dp(6);
        slp.bottomMargin = dp(32);
        center.addView(sub, slp);

        loading.addView(center, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setContentView(loading);
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            getWindow().setNavigationBarContrastEnforced(false);
            getWindow().setStatusBarContrastEnforced(false);
        }
        AgentStyle.applyTheme(this);
        if (!AgentStyle.dark) setTheme(R.style.AppThemeLight);
        androidx.core.view.WindowInsetsControllerCompat bars = new androidx.core.view.WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(!AgentStyle.dark);
        bars.setAppearanceLightNavigationBars(!AgentStyle.dark);
        workspace = new BotWorkspace(this);
        markdown = new ChatMarkdown(this);
        DostSpeech.init(this);
        offline = DostOfflineController.get(this);
        offline.addListener(offlineListener);
        selected = getIntent().getStringExtra("botId");
        if (selected == null || !selected.matches("[0-9a-f-]{36}")) selected = "";
        if (saved != null) {
            selected = saved.getString("bot", selected);
            screen = saved.getString("screen", "Chat");
        }
        if (screen.equals("Setup") || screen.equals("Marketplace") || screen.equals("Browser") || screen.equals("Terminal") || screen.equals("Files")) {
            screen = "Chat";
        }
        if (!getSharedPreferences("bot-setup", 0).getBoolean("seen-v2", false)) {
            screen = "Permissions";
        }
        showLoadingScreen("Starting your DigitalDost companion…");
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("bot", selected);
        out.putString("screen", screen);
        super.onSaveInstanceState(out);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String id = intent.getStringExtra("botId");
        if (id != null && id.matches("[0-9a-f-]{36}")) {
            selected = id;
            if (api != null) showScreen("Chat");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        foreground = true;
        if (BotLocationService.enabled(this)) {
            if (BotLocationService.permitted(this)) try { BotLocationService.enable(this); } catch (RuntimeException ignored) {}
            else BotLocationService.disable(this);
        }
        if (!AgentApi.hasRemote(this) && RuntimeInstaller.hasSupportedRuntime(this)) {
            getSharedPreferences("bot-runtime", 0).edit().putBoolean("enabled", true).apply();
            startForegroundService(new Intent(this, RuntimeService.class).putExtra("botsEnabled", true));
        }
        connect();
    }

    private void connect() {
        if (!visible) return;
        if (AgentApi.hasRemote(this)) {
            try {
                ArtemisRelay.ensureRunning(this);
                api = AgentApi.fromContext(this);
                refresh(true);
                marketplaceRequest("GET", "/providers", null, value -> {}, error -> {});
            } catch (Exception e) { error(e); }
            return;
        }
        if (!RuntimeInstaller.hasSupportedRuntime(this)) {
            if (body == null) shell();
            renderDostPanel();
            if (screen.equals("Chat")) renderThread();
            return;
        }
        if (!RuntimeService.ready) {
            showLoadingScreen(RuntimeService.status);
            main.postDelayed(this::connect, 1000);
            return;
        }
        try {
            api = AgentApi.fromContext(this);
            refresh(true);
            marketplaceRequest("GET", "/providers", null, value -> {}, error -> {});
        } catch (Exception e) { error(e); }
    }

    @Override protected void onPause() {
        saveDraft();
        visible = false;
        foreground = false;
        main.removeCallbacks(poll);
        workspace.stop();
        BotBrowserInstance.flushCookies();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (offline != null) offline.removeListener(offlineListener);
        main.removeCallbacksAndMessages(null);
        workspace.stop();
        io.shutdownNow();
        inputs.shutdownNow();
        super.onDestroy();
    }

    private void saveDraft() {
        if (composer != null) getSharedPreferences("bot-chats", 0).edit().putString("draft-" + selected, composer.getText().toString()).apply();
    }

    private void refresh(boolean rebuild) {
        if (!visible || api == null) return;
        if (polling) {
            pendingRefresh = true;
            if (rebuild) pendingRebuild = true;
            return;
        }
        main.removeCallbacks(poll);
        polling = true;
        io.execute(() -> {
            try {
                JSONObject next = api.get("/state");
                String id = selected;
                JSONArray bots = next.optJSONArray("bots");
                if ((id == null || id.isEmpty()) && bots != null && bots.length() > 0) {
                    id = bots.optJSONObject(0).optString("id");
                }
                JSONObject nextDetail = (id == null || id.isEmpty()) ? null : api.get("/bots/" + id);
                final String resolvedId = id == null ? "" : id;
                final JSONObject fetchedDost = next.optJSONObject("dost");
                final String detailJson = nextDetail == null ? "" : nextDetail.toString();
                final String dostJson = fetchedDost == null ? "" : fetchedDost.toString();
                main.post(() -> {
                    polling = false;
                    if (!visible) return;
                    boolean selectionChanged = !resolvedId.equals(selected);
                    selected = resolvedId;
                    state = next;
                    detail = nextDetail;
                    if (fetchedDost != null) {
                        dostState = fetchedDost;
                        maybeSpeakStep(fetchedDost);
                    }
                    if (!next.optBoolean("botEngineEnabled")) request("PUT", "/bots/engine", json("enabled", true), v -> {});
                    String changed = detailJson + "|" + (fetchedDost != null ? dostJson : dostState.toString()) + "|" + MobileOverlayService.pinnedFor(selected) + "|" + Settings.canDrawOverlays(this) + "|" + accessibility();
                    if (rebuild || selectionChanged || body == null) { shell(); signature = ""; }
                    if (!signature.equals(changed)) {
                        signature = changed;
                        renderDostPanel();
                        if (screen.equals("Chat") && !selected.isEmpty()) renderThread();
                    }
                    if (pendingRefresh) {
                        boolean nextRebuild = pendingRebuild;
                        pendingRefresh = false;
                        pendingRebuild = false;
                        refresh(nextRebuild);
                    } else {
                        main.removeCallbacks(poll);
                        main.postDelayed(poll, 1000);
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    polling = false;
                    pendingRefresh = false;
                    pendingRebuild = false;
                    if (visible) {
                        main.removeCallbacks(poll);
                        main.postDelayed(poll, 2000);
                        if (rebuild) error(e);
                    }
                });
            }
        });
    }

    void toggleFloatingBot() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow display over other apps, then tap Floating Pill again.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            return;
        }
        boolean pinned = MobileOverlayService.pinnedFor(selected);
        startForegroundService(pinned
            ? new Intent(this, MobileOverlayService.class).setAction("close")
            : new Intent(this, MobileOverlayService.class).putExtra("botId", selected).putExtra("expand", true));
        Toast.makeText(this, pinned ? "Floating Dost pill dismissed" : "Floating Dost pill is now active over other apps", Toast.LENGTH_SHORT).show();
        if (floatingHintTag != null) {
            floatingHintTag.setVisibility(pinned ? View.VISIBLE : View.GONE);
        }
        // Update state without tearing down the chat view hierarchy (prevents blank-screen flash)
        main.postDelayed(() -> {
            if (floatingHintTag != null) {
                floatingHintTag.setVisibility(MobileOverlayService.pinnedFor(selected) ? View.GONE : View.VISIBLE);
            }
            refresh(false);
        }, 200);
    }

    private void chatOptions(View anchor) {
        JSONObject bot = detail == null ? null : detail.optJSONObject("bot");
        String botId = selected;
        LinearLayout menu = column(); menu.setPadding(dp(10), dp(10), dp(10), dp(10));
        View glass = GlassControls.wrap(menu, 22f, false);
        menu.setLayoutParams(new FrameLayout.LayoutParams(-1, -2));
        GlassControls.bindPopup(glass, this);
        PopupWindow popup = new PopupWindow(glass, dp(290), -2, true);
        popup.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(8));

        TextView floating = text(MobileOverlayService.pinnedFor(selected) ? "Dismiss Floating Pill" : "Open Floating Pill", 14);
        floating.setPadding(dp(10), dp(14), dp(10), dp(14));
        menu.addView(floating);
        floating.setOnClickListener(v -> { popup.dismiss(); toggleFloatingBot(); });

        View dividerOffline = new View(this); dividerOffline.setBackgroundColor(AgentStyle.BORDER);
        menu.addView(dividerOffline, new LinearLayout.LayoutParams(-1, dp(1)));

        boolean offlineOnly = getSharedPreferences("dost-prefs", 0).getBoolean("offlineOnly", true);
        LinearLayout offlineRow = row(); offlineRow.setPadding(dp(10), dp(14), dp(10), dp(14));
        TextView offlineTitle = text("Offline mode (No LLM)", 14);
        offlineTitle.setPadding(0, 0, dp(8), 0);
        offlineTitle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        offlineRow.addView(offlineTitle, new LinearLayout.LayoutParams(0, -2, 1));
        TextView offlineBadge = text(offlineOnly ? "ON" : "OFF", 12);
        offlineBadge.setPadding(0, 0, 0, 0);
        offlineBadge.setTextColor(offlineOnly ? AgentStyle.GREEN : AgentStyle.MUTED);
        offlineBadge.setTypeface(AgentStyle.font(this), Typeface.BOLD);
        offlineRow.addView(offlineBadge);
        menu.addView(offlineRow);
        offlineRow.setOnClickListener(v -> {
            boolean next = !getSharedPreferences("dost-prefs", 0).getBoolean("offlineOnly", true);
            getSharedPreferences("dost-prefs", 0).edit().putBoolean("offlineOnly", next).apply();
            offlineBadge.setText(next ? "ON" : "OFF");
            offlineBadge.setTextColor(next ? AgentStyle.GREEN : AgentStyle.MUTED);
            Toast.makeText(this, next ? "Offline mode ON — LLM disabled" : "Offline mode OFF — LLM enabled", Toast.LENGTH_SHORT).show();
        });

        if (bot == null) {
            popup.showAsDropDown(anchor, 0, dp(8), Gravity.END);
            return;
        }

        View divider = new View(this); divider.setBackgroundColor(AgentStyle.BORDER);
        menu.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));

        JSONObject settings = state.optJSONObject("settings");
        String currentProvider = settings == null ? "byok" : settings.optString("executionProvider", "byok");
        String currentModel = settings == null ? "default" : settings.optString("providerModel", "default");
        JSONObject selection = state.optJSONObject("selection");
        String providerTitle = selection == null ? "" : selection.optString("providerName");
        String modelTitle = selection == null ? "" : selection.optString("modelName");

        LinearLayout providerChoices = column(); providerChoices.setVisibility(View.GONE);
        LinearLayout providerRow = row(); providerRow.setPadding(dp(10), dp(12), dp(10), dp(12));
        TextView providerLabel = text("Provider:", 14); providerLabel.setPadding(0, 0, dp(8), 0); providerRow.addView(providerLabel);
        ImageView providerMark = new ImageView(this); providerMark.setColorFilter(AgentStyle.MUTED); providerMark.setImageResource(MarketplaceIcons.provider(currentProvider));
        providerRow.addView(providerMark, new LinearLayout.LayoutParams(dp(19), dp(19)));
        TextView providerName = text(currentProvider.equals("byok") ? "Your own key  \u2304" : (providerTitle.isEmpty() ? currentProvider : providerTitle) + "  \u2304", 14);
        providerName.setPadding(dp(6), 0, 0, 0); providerRow.addView(providerName, new LinearLayout.LayoutParams(0, -2, 1));
        menu.addView(providerRow); menu.addView(providerChoices);

        LinearLayout modelChoices = column(); modelChoices.setVisibility(View.GONE);
        LinearLayout modelRow = row(); modelRow.setPadding(dp(10), dp(12), dp(10), dp(12));
        TextView modelLabel = text("Model:", 14); modelLabel.setPadding(0, 0, dp(8), 0); modelRow.addView(modelLabel);
        TextView modelName = text((modelTitle.isEmpty() ? currentModel : modelTitle) + "  \u2304", 14);
        modelName.setPadding(dp(6), 0, 0, 0); modelName.setSingleLine(true); modelName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        modelRow.addView(modelName, new LinearLayout.LayoutParams(0, -2, 1));
        menu.addView(modelRow); menu.addView(modelChoices);

        String currentEffort = bot.optString("effort", "high");
        LinearLayout effortChoices = column(); effortChoices.setVisibility(View.GONE);
        LinearLayout effortRow = row(); effortRow.setPadding(dp(10), dp(12), dp(10), dp(12));
        TextView effortLabel = text("Effort:", 14); effortLabel.setPadding(0, 0, dp(8), 0); effortRow.addView(effortLabel);
        TextView effortName = text(effortLabel(currentEffort) + "  \u2304", 14);
        effortName.setPadding(dp(6), 0, 0, 0);
        effortRow.addView(effortName, new LinearLayout.LayoutParams(0, -2, 1));
        menu.addView(effortRow); menu.addView(effortChoices);
        String[][] efforts = {
            {"low", "Low"},
            {"medium", "Medium"},
            {"high", "High"},
            {"xhigh", "X-High"},
            {"max", "Max (Ultra)"}
        };
        for (String[] e : efforts) {
            boolean active = e[0].equals(currentEffort);
            TextView opt = text((active ? "✓ " : "   ") + e[1], 14);
            opt.setPadding(dp(14), dp(10), dp(14), dp(10));
            if (active) {
                opt.setTextColor(AgentStyle.BLUE);
                opt.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            }
            opt.setOnClickListener(v -> {
                effortName.setText(e[1] + "  \u2304");
                effortChoices.setVisibility(View.GONE);
                popup.update(dp(290), -2);
                request("PUT", "/bots/" + botId, json("effort", e[0]), r -> refresh(false));
            });
            effortChoices.addView(opt);
        }

        View divider2 = new View(this); divider2.setBackgroundColor(AgentStyle.BORDER);
        menu.addView(divider2, new LinearLayout.LayoutParams(-1, dp(1)));

        TextView openSettings = text("Accessibility & Model Settings", 14);
        openSettings.setPadding(dp(10), dp(14), dp(10), dp(14));
        menu.addView(openSettings);
        openSettings.setOnClickListener(v -> { popup.dismiss(); showScreen("Settings"); });

        View divider3 = new View(this); divider3.setBackgroundColor(AgentStyle.BORDER);
        menu.addView(divider3, new LinearLayout.LayoutParams(-1, dp(1)));

        TextView clearChat = text("Clear chat", 14);
        clearChat.setTextColor(AgentStyle.RED);
        clearChat.setPadding(dp(10), dp(14), dp(10), dp(14));
        menu.addView(clearChat);
        clearChat.setOnClickListener(v -> {
            popup.dismiss();
            new AlertDialog.Builder(this)
                .setTitle("Clear chat")
                .setMessage("Clear conversation history with Dost?")
                .setPositiveButton("Clear", (d, w) -> {
                    if (offline != null) offline.clearSession();
                    request("DELETE", "/bots/" + selected + "/messages", json(), r -> refresh(false));
                })
                .setNegativeButton("Cancel", null)
                .show();
        });

        providerRow.setOnClickListener(v -> { providerChoices.setVisibility(providerChoices.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); modelChoices.setVisibility(View.GONE); effortChoices.setVisibility(View.GONE); popup.update(dp(290), -2); });
        modelRow.setOnClickListener(v -> { modelChoices.setVisibility(modelChoices.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); providerChoices.setVisibility(View.GONE); effortChoices.setVisibility(View.GONE); popup.update(dp(290), -2); });
        effortRow.setOnClickListener(v -> { effortChoices.setVisibility(effortChoices.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE); providerChoices.setVisibility(View.GONE); modelChoices.setVisibility(View.GONE); popup.update(dp(290), -2); });
        popup.showAsDropDown(anchor, 0, dp(8), Gravity.END);
        fillProviderChoices(providerChoices, popup, currentProvider, providerMark, providerName);
        fillModelChoices(modelChoices, popup, currentProvider, currentModel, modelTitle, modelName);
    }

    private static String effortLabel(String effort) {
        if ("low".equals(effort)) return "Low";
        if ("medium".equals(effort)) return "Medium";
        if ("xhigh".equals(effort)) return "X-High";
        if ("max".equals(effort)) return "Max (Ultra)";
        return "High";
    }

    private void fillProviderChoices(LinearLayout choices, PopupWindow popup, String currentProvider, ImageView mark, TextView title) {
        JSONArray providers = providerList;
        if (providers == null) {
            marketplaceRequest("GET", "/providers", null, value -> {
                if (!(value instanceof JSONArray)) return;
                providerList = (JSONArray) value;
                fillProviderChoices(choices, popup, currentProvider, mark, title);
            }, error -> {});
            return;
        }
        choices.removeAllViews();
        boolean byokActive = currentProvider.equals("byok");
        LinearLayout byokRow = row(); byokRow.setPadding(dp(6), dp(6), dp(6), dp(6));
        ImageView byokMark = new ImageView(this); byokMark.setImageResource(MarketplaceIcons.provider("byok")); byokMark.setColorFilter(byokActive ? AgentStyle.BLUE : AgentStyle.MUTED);
        byokRow.addView(byokMark, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView byokLabel = text("Your own key" + (byokActive ? "  ✓" : ""), 14); byokLabel.setPadding(dp(10), 0, 0, 0); byokLabel.setTextColor(byokActive ? AgentStyle.BLUE : AgentStyle.TEXT);
        byokRow.addView(byokLabel, new LinearLayout.LayoutParams(0, -2, 1));
        choices.addView(byokRow);
        byokRow.setOnClickListener(v -> { popup.dismiss(); requestQuiet("PUT", "/settings", json("executionProvider", "byok"), saved -> { state.put("settings", saved); providerList = null; modelCatalogue = null; refresh(false); Toast.makeText(this, "Your own key is now active", Toast.LENGTH_SHORT).show(); }, () -> Toast.makeText(this, "Couldn't change provider", Toast.LENGTH_SHORT).show()); });
        for (int i = 0; i < providers.length(); i++) {
            JSONObject entry = providers.optJSONObject(i);
            String id = entry.optString("id");
            if (!entry.optBoolean("supported")) continue;
            boolean active = id.equals(currentProvider), installed = entry.optBoolean("installed");
            LinearLayout row = row(); row.setPadding(dp(6), dp(6), dp(6), dp(6));
            ImageView rowMark = new ImageView(this); rowMark.setImageResource(MarketplaceIcons.provider(id)); rowMark.setColorFilter(active ? AgentStyle.BLUE : AgentStyle.MUTED);
            row.addView(rowMark, new LinearLayout.LayoutParams(dp(20), dp(20)));
            TextView label = text(entry.optString("name") + (installed ? "" : " · not installed") + (active ? "  ✓" : ""), 14);
            label.setPadding(dp(10), 0, 0, 0); label.setTextColor(active ? AgentStyle.BLUE : installed ? AgentStyle.TEXT : AgentStyle.MUTED);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            choices.addView(row);
            row.setOnClickListener(v -> { popup.dismiss(); requestQuiet("PUT", "/settings", json("executionProvider", id, "providerModel", "default"), saved -> { state.put("settings", saved); providerList = null; modelCatalogue = null; refresh(false); Toast.makeText(this, "Provider set to " + entry.optString("name"), Toast.LENGTH_SHORT).show(); }, () -> Toast.makeText(this, "Couldn't change provider", Toast.LENGTH_SHORT).show()); });
            if (active) { mark.setImageResource(MarketplaceIcons.provider(id)); title.setText(entry.optString("name") + "  ⌄"); }
        }
        popup.update(dp(290), -2);
    }

    private void fillModelChoices(LinearLayout choices, PopupWindow popup, String currentProvider, String currentModel, String modelTitle, TextView title) {
        if (currentProvider.equals("byok")) {
            title.setText(modelTitle.isEmpty() ? "Your own key  ⌄" : modelTitle + "  ⌄");
            choices.removeAllViews();
            choices.addView(muted("Configure your BYOK model in Settings", 12));
            popup.update(dp(290), -2);
            return;
        }
        JSONObject catalogue = modelCatalogue;
        if (catalogue == null || !currentProvider.equals(modelCatalogueProvider)) {
            marketplaceRequest("GET", "/providers/" + currentProvider + "/models", null, value -> {
                if (!(value instanceof JSONObject)) return;
                modelCatalogue = (JSONObject) value;
                modelCatalogueProvider = currentProvider;
                fillModelChoices(choices, popup, currentProvider, currentModel, modelTitle, title);
            }, error -> {});
            return;
        }
        choices.removeAllViews();
        JSONArray models = catalogue.optJSONArray("models");
        String modelText = modelTitle.isEmpty() ? currentModel : modelTitle;
        if (models != null) for (int j = 0; j < models.length(); j++) {
            JSONObject model = models.optJSONObject(j);
            String modelId = model.optString("id");
            boolean modelActive = modelId.equals(currentModel);
            if (modelActive) modelText = model.optString("name", modelId);
            TextView modelItem = text(model.optString("name", modelId) + (modelActive ? "  ✓" : ""), 14);
            modelItem.setPadding(dp(10), dp(8), dp(6), dp(8));
            modelItem.setTextColor(modelActive ? AgentStyle.BLUE : AgentStyle.TEXT);
            choices.addView(modelItem);
            modelItem.setOnClickListener(v -> { popup.dismiss(); requestQuiet("PUT", "/settings", json("providerModel", modelId), saved -> { state.put("settings", saved); refresh(false); Toast.makeText(this, "Model set to " + model.optString("name", modelId), Toast.LENGTH_SHORT).show(); }, () -> Toast.makeText(this, "Couldn't change model", Toast.LENGTH_SHORT).show()); });
        }
        title.setText(modelText + "  ⌄");
        popup.update(dp(290), -2);
    }

    void showSetup() { showScreen("Permissions"); }
    void showSettingsPage(String name) { showScreen(name); }
    void completeSetup() { getSharedPreferences("bot-setup", 0).edit().putBoolean("seen-v2", true).apply(); showScreen("Chat"); }

    void updateAccessibilityPref(String key, boolean value) {
        getSharedPreferences("dost-prefs", 0).edit().putBoolean(key, value).apply();
        if ("largerText".equals(key)) {
            AgentStyle.applyTheme(this);
            shell();
        }
        if ("readAloud".equals(key) && !value) {
            DostSpeech.stop();
        }
        if (api != null) {
            requestQuiet("PUT", "/dost/preferences", json(key, value), v -> {}, () -> {});
        }
    }

    private boolean settingsChild() { return Arrays.asList("Accessibility", "BYOK", "Subscriptions", "Permissions").contains(screen); }

    private void toggleAppearance() {
        saveDraft();
        getSharedPreferences("appearance", 0).edit().putString("theme", AgentStyle.dark ? "light" : "dark").apply();
        AgentStyle.applyTheme(this);
        setTheme(AgentStyle.dark ? R.style.AppTheme : R.style.AppThemeLight);
        androidx.core.view.WindowInsetsControllerCompat bars = new androidx.core.view.WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(!AgentStyle.dark);
        bars.setAppearanceLightNavigationBars(!AgentStyle.dark);
        pendingMotion = 0; animatePage = true;
        shell();
        if (screen.equals("Chat") && !selected.isEmpty()) renderThread();
    }

    void showScreen(String next) {
        pendingMotion = 0; animatePage = true;
        if (page != null) {
            View current = root == null ? page : root;
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(current.getWindowToken(), 0);
            current.clearFocus();
        }
        saveDraft();
        screen = next;
        signature = "";
        shell();
        if (screen.equals("Chat") && !selected.isEmpty()) renderThread();
    }

    private void shell() {
        navigationEpoch++;
        if (animatePage) { UiMotion.change(findViewById(android.R.id.content), pendingMotion); animatePage = false; }
        workspace.stop();
        messageRows.clear();
        jumpToLatest = null;
        dockOverlay = null;
        headerAvatar = null;
        composerAction = null;
        dostPanelContainer = null;
        chatBusy = false;
        currentJob = null;

        page = column();
        page.setBackgroundColor(AgentStyle.BACK);
        page.setPadding(dp(12), dp(8), dp(12), 0);

        FrameLayout header = new FrameLayout(this);
        boolean chatScreen = screen.equals("Chat");
        if (settingsChild()) {
            AgentIcon back = new AgentIcon(this, "back", "Back to Settings", () -> showScreen("Settings"));
            header.addView(GlassControls.wrap(back, 28f, false), new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START | Gravity.CENTER_VERTICAL));
        }

        if (chatScreen) {
            // Top-left: Floating Dost Pill circle button
            AgentIcon pillIcon = new AgentIcon(this, "floating", "Toggle Floating Dost Pill", this::toggleFloatingBot);
            header.addView(GlassControls.wrap(pillIcon, 24f, MobileOverlayService.pinnedFor(selected)),
                new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START | Gravity.CENTER_VERTICAL));

            // Center: Dost mascot + "Dost" title pill
            JSONObject bot = detail != null && detail.optJSONObject("bot") != null ? detail.optJSONObject("bot") : json("name", "Dost", "avatar", "dost:mascot", "accent", "#FFCC79");
            LinearLayout identity = row();
            identity.setClipChildren(false);
            identity.setClipToPadding(false);
            identity.setPadding(dp(10), dp(6), dp(14), dp(6));
            identity.setBackground(AgentStyle.surface(this, AgentStyle.PANEL, 24, true));
            identity.setMinimumHeight(dp(48));
            headerAvatar = new WorkingAvatarView(this, bot, 14);
            identity.addView(headerAvatar, new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView name = text("Dost", 17);
            name.setTextColor(AgentStyle.TEXT);
            name.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            name.setSingleLine(true);
            identity.addView(name);
            header.addView(GlassControls.wrap(identity, 24f, false), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

            // Top-right: Companion options
            AgentIcon menu = new AgentIcon(this, "chatmenu", "Companion options", () -> {});
            menu.setOnClickListener(this::chatOptions);
            header.addView(GlassControls.wrap(menu, 24f, false), new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL));
        } else {
            String title = screen.equals("Accessibility") ? "Accessibility"
                : screen.equals("Permissions") ? "Permissions & background"
                : screen.equals("BYOK") ? "Bring your own key"
                : screen.equals("Subscriptions") ? "Bring your own subscription"
                : "Settings";
            TextView name = text(title, settingsChild() ? 22 : 26);
            name.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(AgentStyle.font(this), 800, false) : Typeface.create(AgentStyle.font(this), Typeface.BOLD));
            FrameLayout.LayoutParams titlePosition = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
            titlePosition.leftMargin = settingsChild() ? dp(56) : dp(4);
            header.addView(name, titlePosition);
            if (screen.equals("Settings")) {
                AgentIcon appearance = new AgentIcon(this, AgentStyle.dark ? "sun" : "moon", AgentStyle.dark ? "Switch to light mode" : "Switch to dark mode", this::toggleAppearance);
                header.addView(GlassControls.wrap(appearance, 28f, false), new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL));
            }
        }
        page.addView(header, new LinearLayout.LayoutParams(-1, dp(58)));
        if (chatScreen) {
            TextView tag = new TextView(this);
            tag.setText("↑ Click to enable your always-on assistant");
            tag.setTextSize(AgentStyle.scaled(11));
            tag.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            tag.setTextColor(AgentStyle.dark ? 0xffFFCC79 : 0xff92400E);
            tag.setBackground(AgentStyle.surface(this, AgentStyle.dark ? 0xff262015 : 0xffFEF3C7, 12, true));
            tag.setPadding(dp(10), dp(4), dp(10), dp(4));
            tag.setOnClickListener(v -> toggleFloatingBot());
            tag.setVisibility(MobileOverlayService.pinnedFor(selected) ? View.GONE : View.VISIBLE);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
            tlp.setMargins(0, dp(2), 0, dp(4));
            page.addView(tag, tlp);
            floatingHintTag = tag;
        } else {
            floatingHintTag = null;
        }

        body = column();
        page.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        composer = null;
        thread = null;
        root = new FrameLayout(this);
        // Keep hidden browser stage mounted under the hood so agent browser tools keep working seamlessly
        FrameLayout hiddenStage = new FrameLayout(this);
        hiddenStage.setAlpha(0.01f);
        hiddenStage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        root.addView(hiddenStage, 0, new FrameLayout.LayoutParams(1080, 1920));
        BotBrowserManager.get().setHiddenStage(hiddenStage);
        root.addView(page);
        setContentView(root);

        if (!chatScreen) {
            page.setOnApplyWindowInsetsListener((v, insets) -> {
                int navigation = Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.navigationBars()).bottom : insets.getStableInsetBottom();
                v.setPadding(dp(12) + insets.getSystemWindowInsetLeft(), dp(8) + insets.getSystemWindowInsetTop(), dp(12) + insets.getSystemWindowInsetRight(), Math.max(0, insets.getSystemWindowInsetBottom() - navigation));
                positionDock(navigation);
                return insets.consumeSystemWindowInsets();
            });
            workspace.show(body, screen, "");
            dock();
            return;
        }

        chatScroll = new ChatScrollView(this, atEnd -> {
            follow = atEnd;
            if (jumpToLatest != null) jumpToLatest.setVisibility(atEnd ? View.GONE : View.VISIBLE);
            if (atEnd) markChatRead();
        });
        dostPanelContainer = column();
        dostPanelContainer.setPadding(0, dp(4), 0, dp(4));
        thread = column();
        thread.setPadding(0, dp(4), 0, dp(8));
        chatScroll.addView(thread);
        body.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        renderDostPanel();

        // Cupertino bottom composer bar (PockoBots signature UX) + Voice button
        LinearLayout bottomBarContainer = column();
        bottomBarContainer.setPadding(0, dp(2), 0, dp(4));

        replyBanner = row();
        replyBanner.setVisibility(View.GONE);
        replyBanner.setPadding(dp(12), dp(6), dp(12), dp(6));
        replyBanner.setBackground(AgentStyle.surface(this, AgentStyle.PANEL, 16, true));
        bottomBarContainer.addView(replyBanner, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout bottomRow = row();
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        bottomRow.setPadding(0, dp(4), 0, dp(2));

        AgentIcon attach = new AgentIcon(this, "plus", "Attach image, take image, or quick prompts", () -> {
            CompoundMessaging.showAttachmentSheet(this, this::attachImage, this::takeImage, prompt -> {
                if (composer != null) composer.setText(prompt);
            }, () -> new AlertDialog.Builder(this)
                .setTitle("Clear messages")
                .setMessage("Clear conversation history with Dost?")
                .setPositiveButton("Clear", (d, w) -> request("DELETE", "/bots/" + selected + "/messages", json(), r -> refresh(false)))
                .setNegativeButton("Cancel", null)
                .show());
        });
        bottomRow.addView(GlassControls.wrap(attach, 24f, false), new LinearLayout.LayoutParams(dp(48), dp(48)));
        bottomRow.addView(new View(this), new LinearLayout.LayoutParams(dp(6), dp(1)));

        LinearLayout inputCapsule = row();
        inputCapsule.setGravity(Gravity.CENTER_VERTICAL);
        inputCapsule.setPadding(dp(12), dp(4), dp(8), dp(4));
        inputCapsule.setBackground(AgentStyle.surface(this, AgentStyle.PANEL, 24, true));

        composer = new EditText(this);
        AgentStyle.input(composer);
        composer.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        composer.setTextColor(AgentStyle.TEXT);
        composer.setHintTextColor(AgentStyle.MUTED);
        composer.setHint("Ask Dost Anything");
        composer.setMaxLines(4);
        composer.setText(getSharedPreferences("bot-chats", 0).getString("draft-" + selected, draft));
        inputCapsule.addView(composer, new LinearLayout.LayoutParams(0, -2, 1));

        AgentIcon mic = new AgentIcon(this, "mic", "Speak your request", this::startVoiceInput);
        mic.setBackground(null);
        inputCapsule.addView(mic, new LinearLayout.LayoutParams(dp(44), dp(44)));

        bottomRow.addView(GlassControls.wrap(inputCapsule, 24f, false), new LinearLayout.LayoutParams(0, -2, 1));
        bottomRow.addView(new View(this), new LinearLayout.LayoutParams(dp(6), dp(1)));

        AgentIcon send = new AgentIcon(this, "send", "Send to Dost", this::handleComposerAction);
        composerAction = send;
        composer.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int c, int f) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { updateComposerAction(); }
            public void afterTextChanged(android.text.Editable text) {}
        });
        bottomRow.addView(GlassControls.wrap(send, 24f, true), new LinearLayout.LayoutParams(dp(48), dp(48)));

        bottomBarContainer.addView(bottomRow, new LinearLayout.LayoutParams(-1, -2));

        // Add clean 2-tab GlassDock below composer with red badge when any permission is not allowed
        View inlineDock = GlassDock.create(this, AgentStyle.dark, 0, hasMissingPermissions(), index -> {
            if (index == 1) showScreen("Settings");
        });
        bottomBarContainer.addView(inlineDock, new LinearLayout.LayoutParams(-1, dp(72)));

        floatChatControls(header, dostPanelContainer, bottomBarContainer);
    }

    private void attachImage() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, "Attach image"), ATTACH_IMAGE_REQUEST_CODE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No image picker found on this device.", Toast.LENGTH_SHORT).show();
        }
    }

    private void takeImage() {
        Intent intent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
        try {
            startActivityForResult(intent, TAKE_IMAGE_REQUEST_CODE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No camera app found on this device.", Toast.LENGTH_SHORT).show();
        }
    }

    private void startVoiceInput() {
        if (DeepgramVoice.hasKey(this)) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 101);
                return;
            }
            DostSpeech.stop();
            DeepgramVoice.toggle(this, new DeepgramVoice.Callback() {
                @Override public void onState(String status) {
                    Toast.makeText(BotsActivity.this, status, Toast.LENGTH_SHORT).show();
                }
                @Override public void onTranscript(String text) {
                    if (composer != null) {
                        composer.setText(text);
                        composer.setSelection(composer.getText().length());
                        send();
                    }
                }
                @Override public void onError(String message) {
                    Toast.makeText(BotsActivity.this, message, Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Dost in English or Urdu");
        try {
            startActivityForResult(intent, VOICE_REQUEST_CODE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Voice input is not available on this device. Please type your request.", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == VOICE_REQUEST_CODE) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty() && composer != null) {
                composer.setText(matches.get(0));
                composer.setSelection(composer.getText().length());
            }
        } else if (requestCode == ATTACH_IMAGE_REQUEST_CODE && data.getData() != null) {
            Uri uri = data.getData();
            String name = uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "image";
            pendingAttachmentLabel = "[Attached image: " + name + "]";
            Toast.makeText(this, "Image attached: " + name, Toast.LENGTH_SHORT).show();
            if (composer != null && composer.getText().toString().trim().isEmpty()) {
                composer.setText("Help me with this attached image: " + name);
                composer.setSelection(composer.getText().length());
            }
        } else if (requestCode == TAKE_IMAGE_REQUEST_CODE) {
            pendingAttachmentLabel = "[Captured photo]";
            Toast.makeText(this, "Photo captured and ready to send", Toast.LENGTH_SHORT).show();
            if (composer != null && composer.getText().toString().trim().isEmpty()) {
                composer.setText("Help me with this photo I just took");
                composer.setSelection(composer.getText().length());
            }
        }
    }

    private android.graphics.drawable.GradientDrawable edgeFade(boolean top) {
        int color = AgentStyle.BACK & 0x00ffffff;
        int[] colors = top ? new int[]{color | 0xaa000000, color | 0x44000000, color} : new int[]{color, color | 0x33000000, color | 0x99000000};
        return new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, colors);
    }

    private void floatChatControls(View header, View topBanner, LinearLayout input) {
        page.removeView(header);
        page.removeView(body);
        root.removeView(page);
        root.setBackgroundColor(AgentStyle.BACK);
        FrameLayout viewport = new FrameLayout(this);
        root.addView(viewport, new FrameLayout.LayoutParams(-1, -1));
        viewport.addView(body, new FrameLayout.LayoutParams(-1, -1));

        ScrollView scroll = chatScroll;
        scroll.setClipToPadding(false);

        FrameLayout top = new FrameLayout(this);
        top.setBackground(edgeFade(true));
        LinearLayout controls = column();
        controls.addView(header, new LinearLayout.LayoutParams(-1, dp(58)));
        if (topBanner != null) controls.addView(topBanner);
        top.addView(controls, new FrameLayout.LayoutParams(-1, -2));
        viewport.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout bottomShade = column();
        bottomShade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        View feather = new View(this); feather.setBackground(edgeFade(false));
        bottomShade.addView(feather, new LinearLayout.LayoutParams(-1, 0));
        View below = new View(this); below.setBackgroundColor((AgentStyle.BACK & 0x00ffffff) | 0x88000000);
        bottomShade.addView(below, new LinearLayout.LayoutParams(-1, 0));
        viewport.addView(bottomShade, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        input.setPadding(dp(12), dp(12), dp(12), dp(4));
        input.setBackground(null);
        viewport.addView(input, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        AgentIcon down = new AgentIcon(this, "down", "Jump to latest message", () -> chatScroll.latest());
        View jump = GlassControls.wrap(down, 24f, false);
        jumpToLatest = jump;
        jump.setVisibility(follow ? View.GONE : View.VISIBLE);
        viewport.addView(jump, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        int[] safe = {dp(144), 0};
        Runnable updatePadding = () -> {
            int topH = top.getHeight() > 0 ? top.getHeight() + dp(6) : safe[0];
            if (feather.getLayoutParams().height != input.getHeight()) feather.setLayoutParams(new LinearLayout.LayoutParams(-1, input.getHeight()));
            if (below.getLayoutParams().height != safe[1]) below.setLayoutParams(new LinearLayout.LayoutParams(-1, safe[1]));
            int bottom = input.getHeight() + safe[1] + dp(8);
            FrameLayout.LayoutParams jumpParams = (FrameLayout.LayoutParams) jump.getLayoutParams();
            if (jumpParams.bottomMargin != bottom + dp(8)) { jumpParams.bottomMargin = bottom + dp(8); jump.setLayoutParams(jumpParams); }
            if (scroll.getPaddingTop() != topH || scroll.getPaddingBottom() != bottom) {
                boolean atEnd = follow;
                scroll.setPadding(0, topH, 0, bottom);
                if (atEnd) scroll.requestLayout();
            }
        };

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(viewport, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            int bottom = Math.max(bars.bottom, insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom);
            FrameLayout.LayoutParams position = (FrameLayout.LayoutParams) controls.getLayoutParams();
            position.leftMargin = dp(12) + bars.left;
            position.rightMargin = dp(12) + bars.right;
            position.topMargin = bars.top + dp(8);
            controls.setLayoutParams(position);
            FrameLayout.LayoutParams inputPosition = (FrameLayout.LayoutParams) input.getLayoutParams();
            inputPosition.bottomMargin = bottom;
            input.setLayoutParams(inputPosition);
            input.setPadding(dp(12) + bars.left, dp(12), dp(12) + bars.right, dp(4));
            safe[1] = bottom;
            updatePadding.run();
            return androidx.core.view.WindowInsetsCompat.CONSUMED;
        });
        top.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updatePadding.run());
        input.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updatePadding.run());
        viewport.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (follow && b - t != ob - ot) scroll.requestLayout(); });
        androidx.core.view.ViewCompat.requestApplyInsets(viewport);
    }

    private void dock() {
        int tab = (screen.equals("Settings") || settingsChild()) ? 1 : 0;
        dockOverlay = new FrameLayout(this);
        View fade = new View(this);
        fade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        fade.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{AgentStyle.BACK & 0x00ffffff, (AgentStyle.BACK & 0x00ffffff) | 0x33000000, (AgentStyle.BACK & 0x00ffffff) | 0x66000000}));
        dockOverlay.addView(fade, new FrameLayout.LayoutParams(-1, -1));
        dockOverlay.addView(GlassDock.create(this, AgentStyle.dark, tab, hasMissingPermissions(), index -> {
            if (index == 0) showScreen("Chat");
            if (index == 1) showScreen("Settings");
        }), new FrameLayout.LayoutParams(-1, dp(78), Gravity.BOTTOM));
        root.addView(dockOverlay, new FrameLayout.LayoutParams(-1, dp(112), Gravity.BOTTOM));
        WindowInsets insets = root.getRootWindowInsets();
        if (insets != null) positionDock(Build.VERSION.SDK_INT >= 30 ? insets.getInsets(WindowInsets.Type.navigationBars()).bottom : insets.getStableInsetBottom());
    }

    private void positionDock(int navigation) {
        if (dockOverlay == null || dockOverlay.getLayoutParams() == null) return;
        FrameLayout.LayoutParams frame = (FrameLayout.LayoutParams) dockOverlay.getLayoutParams();
        frame.height = dp(112) + navigation;
        frame.bottomMargin = 0;
        dockOverlay.setLayoutParams(frame);
        View bar = dockOverlay.getChildAt(1);
        if (bar != null) {
            FrameLayout.LayoutParams position = (FrameLayout.LayoutParams) bar.getLayoutParams();
            position.bottomMargin = navigation;
            bar.setLayoutParams(position);
        }
    }

    public void copyConversation() {
        if (detail == null) return;
        JSONArray messages = detail.optJSONArray("messages");
        StringBuilder text = new StringBuilder();
        if (messages != null) for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.optJSONObject(i);
            if (message != null) text.append(message.optString("role")).append(": ").append(message.optString("text")).append("\n\n");
        }
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("DigitalDost conversation", text.toString()));
        Toast.makeText(this, "Conversation copied", Toast.LENGTH_SHORT).show();
    }

    private void maybeSpeakStep(JSONObject stateObj) {
        JSONObject g = stateObj.optJSONObject("currentGuidance");
        if (g == null) return;
        String spoken = g.optString("spokenSummary", g.optString("stepSummary", "")).trim();
        if (!spoken.isEmpty() && !spoken.equals(lastSpokenStep)) {
            lastSpokenStep = spoken;
            DostSpeech.speak(this, spoken, false);
        }
    }

    private void dostAction(String method, String path, JSONObject payload) {
        request(method, path, payload == null ? json() : payload, v -> {
            if (v instanceof JSONObject) {
                dostState = (JSONObject) v;
                maybeSpeakStep(dostState);
                renderDostPanel();
            }
            refresh(false);
        });
    }

    private void renderDostPanel() {
        if (dostPanelContainer == null || !screen.equals("Chat")) return;
        dostPanelContainer.removeAllViews();

        if (offline != null && offline.isActive() && (!offline.getPlan().isEmpty() || api == null)) {
            LinearLayout card = column();
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            AgentStyle.card(card);
            card.addView(text(offline.getStatus(), 13));
            if (offline.isRunning()) {
                LinearLayout actions = row();
                actions.setPadding(0, dp(8), 0, 0);
                button(actions, "Stop", () -> offline.stop(), false);
                card.addView(actions);
            } else if (!offline.getPlan().isEmpty()) {
                LinearLayout actions = row();
                actions.setPadding(0, dp(8), 0, 0);
                button(actions, "Do it", () -> offline.runPlan(), true);
                button(actions, "Show me", () -> offline.showMe(), false);
                button(actions, "Cancel", () -> offline.cancelPlan(), false);
                card.addView(actions);
            }
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.setMargins(0, 0, 0, dp(8));
            dostPanelContainer.addView(card, clp);
        }

        // Optional Developer Trace view (visible ONLY when toggled on in Settings)
        if (getSharedPreferences("dost-prefs", 0).getBoolean("developerTrace", false)) {
            JSONArray trace = dostState.optJSONArray("developerTrace");
            LinearLayout traceCard = column();
            traceCard.setPadding(dp(12), dp(10), dp(12), dp(10));
            AgentStyle.card(traceCard);
            TextView traceTitle = text("Developer Trace (5-Agent Decisions)", 13);
            traceTitle.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            traceCard.addView(traceTitle);
            if (trace == null || trace.length() == 0) {
                traceCard.addView(muted("No agent decisions recorded yet. Send a request or open the Floating Pill over an app.", 12));
            } else {
                int start = Math.max(0, trace.length() - 8);
                for (int i = start; i < trace.length(); i++) {
                    JSONObject entry = trace.optJSONObject(i);
                    if (entry == null) continue;
                    String line = "[" + entry.optString("agent") + "] " + entry.optString("action") + " -> " + entry.optString("outputSummary");
                    if (!entry.optString("approvalStatus").isEmpty()) line += " (approval=" + entry.optString("approvalStatus") + ")";
                    traceCard.addView(muted(line, 11));
                }
            }
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
            tlp.setMargins(0, 0, 0, dp(8));
            dostPanelContainer.addView(traceCard, tlp);
        }
    }

    private void send() {
        String value = composer.getText().toString().trim();
        if (value.isEmpty()) return;
        DostSpeech.acknowledgeCommand(this, value);
        String id = selected;
        boolean offlineOnly = getSharedPreferences("dost-prefs", 0).getBoolean("offlineOnly", true);
        boolean offlineEnabled = getSharedPreferences("dost-prefs", 0).getBoolean("offlineMode", true);

        // Route through DostOfflineController only when Offline mode (No LLM) is ON or backend is unavailable
        if (offline != null && (offlineOnly || api == null)) {
            lastOfflineReply = "";
            if (composer != null) composer.setText("");
            draft = "";
            if (!id.isEmpty()) getSharedPreferences("bot-chats", 0).edit().remove("draft-" + id).apply();
            if (!id.isEmpty() && api != null) {
                requestQuiet("POST", "/bots/" + id + "/note", json("role", "user", "text", value), v -> {
                    refresh(false);
                    offline.submit(value);
                }, () -> offline.submit(value));
            } else {
                offline.submit(value);
            }
            return;
        }
        // Native on-device BYOK AI phone-control loop when Linux/Node backend is absent (e.g. armeabi-v7a)
        if (offline != null && api == null) {
            if (composer != null) composer.setText("");
            draft = "";
            offline.submitWithAi(value);
            return;
        }
        if (offline != null) offline.clearSession();
        if (id.isEmpty()) return;

        JSONObject s = state.optJSONObject("settings");
        boolean hasModel = s != null && (!s.optString("executionProvider", "byok").equals("byok") || s.optBoolean("hasActiveKey", s.optBoolean("hasKey")));

        // Always update the 5-agent DigitalDost Intent + Session state immediately
        dostAction("POST", "/dost/request", json("text", value));

        if (!hasModel) {
            requestQuiet("POST", "/bots/" + id + "/note", json("role", "user", "text", value), v -> refresh(false), () -> {});
            if (composer != null) { composer.setText(""); if (chatScroll != null) chatScroll.latest(); }
            draft = "";
            getSharedPreferences("bot-chats", 0).edit().remove("draft-" + id).apply();
            return;
        }
        request("POST", "/bots/" + id + "/messages", json("text", replyQuote.isEmpty() ? value : replyQuote + "\n\n" + value), v -> {
            replyQuote = "";
            if (replyBanner != null) { replyBanner.setVisibility(View.GONE); replyBanner.removeAllViews(); }
            if (id.equals(selected) && composer != null) { composer.setText(""); if (chatScroll != null) chatScroll.latest(); }
            draft = "";
            getSharedPreferences("bot-chats", 0).edit().remove("draft-" + id).apply();
            request("POST", "/bots/" + id + "/resume", json(), r -> refresh(false));
        });
    }

    private void setReplyQuote(String author, String snippet) {
        if (replyBanner == null) return;
        replyQuote = "> " + author + ": " + snippet.substring(0, Math.min(800, snippet.length())).replace("\n", "\n> ");
        replyBanner.removeAllViews();
        replyBanner.setVisibility(View.VISIBLE);
        View bar = new View(this); bar.setBackgroundColor(0xFF007AFF);
        replyBanner.addView(bar, new LinearLayout.LayoutParams(dp(3), -1));
        LinearLayout textCol = column(); textCol.setPadding(dp(8), 0, dp(8), 0);
        TextView title = text("Replying to " + author, 12); title.setTypeface(AgentStyle.font(this), Typeface.BOLD);
        textCol.addView(title);
        TextView quote = muted(snippet.replace("\n", " "), 11); quote.setMaxLines(1);
        textCol.addView(quote);
        replyBanner.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1));
        AgentIcon close = new AgentIcon(this, "close", "Cancel reply", () -> {
            replyQuote = ""; replyBanner.setVisibility(View.GONE); replyBanner.removeAllViews();
        });
        replyBanner.addView(close, new LinearLayout.LayoutParams(dp(36), dp(36)));
    }

    private void bubble(String value, boolean user, boolean isFirst, boolean isLast, long time) {
        String botName = detail != null && detail.optJSONObject("bot") != null ? detail.optJSONObject("bot").optString("name") : "Dost";
        String botAvatar = detail != null && detail.optJSONObject("bot") != null ? detail.optJSONObject("bot").optString("avatar", "bloub:cercle:sourire") : "bloub:cercle:sourire";
        String botAccent = detail != null && detail.optJSONObject("bot") != null ? detail.optJSONObject("bot").optString("accent", "#007AFF") : "#007AFF";
        CompoundMessaging.renderBubble(this, thread, value, user, isFirst, isLast, botName, botAvatar, botAccent, markdown, time, this::setReplyQuote);
    }

    private void renderThread() {
        if (thread == null || detail == null || !screen.equals("Chat")) return;
        chatScroll.beginUpdate();
        JSONObject bot = detail.optJSONObject("bot");
        JSONArray messages = detail.optJSONArray("messages");
        boolean oneStepOnly = getSharedPreferences("dost-prefs", 0).getBoolean("oneStepAtATime", false);

        ArrayList<String> nextRows = new ArrayList<>();
        int startIndex = 0;
        if (oneStepOnly && messages != null && messages.length() > 2) {
            startIndex = messages.length() - 2;
        }
        if (messages != null) {
            for (int i = startIndex; i < messages.length(); i++) {
                nextRows.add(messages.optJSONObject(i).toString() + "|" + oneStepOnly + "|" + AgentStyle.textScale);
            }
        }
        int stable = 0;
        while (stable < messageRows.size() && stable < nextRows.size() && stable < thread.getChildCount() && messageRows.get(stable).equals(nextRows.get(stable))) stable++;
        if (thread.getChildCount() > stable) thread.removeViews(stable, thread.getChildCount() - stable);
        messageRows.clear();
        messageRows.addAll(nextRows);

        if (messages != null) {
            for (int idx = stable; idx < nextRows.size(); idx++) {
                int i = startIndex + idx;
                JSONObject message = messages.optJSONObject(i);
                boolean isUser = message.optString("role").equals("user");
                boolean isFirst = i == startIndex || !messages.optJSONObject(i - 1).optString("role").equals(message.optString("role"));
                boolean isLast = i == messages.length() - 1 || !messages.optJSONObject(i + 1).optString("role").equals(message.optString("role"));
                bubble(message.optString("text"), isUser, isFirst, isLast, message.optLong("time"));
            }
        }

        JSONObject session = detail.optJSONObject("session");
        if (session != null) {
            JSONObject streaming = session.optJSONObject("streaming");
            if (streaming != null) {
                StringBuilder output = new StringBuilder();
                JSONArray parts = streaming.optJSONArray("content");
                if (parts != null) for (int i = 0; i < parts.length(); i++) if (parts.optJSONObject(i).optString("type").equals("text")) output.append(parts.optJSONObject(i).optString("text"));
                if (output.length() > 0) bubble(output.toString(), false, true, true, System.currentTimeMillis());
            }
            JSONArray approvals = session.optJSONArray("approvals");
            if (approvals != null) for (int i = 0; i < approvals.length(); i++) {
                JSONObject approval = approvals.optJSONObject(i);
                thread.addView(text("Allow " + approval.optString("tool") + "?\n" + approval.opt("args"), 13));
                LinearLayout actions = row(); thread.addView(actions);
                for (boolean allow : new boolean[]{true, false}) button(actions, allow ? "Approve" : "Decline", () -> request("POST", "/approvals/" + approval.optString("id"), json("allow", allow), v -> refresh(false)), allow);
            }
        }

        JSONObject phone = detail.optJSONObject("mobileTask");
        if (phone != null && phone.optJSONObject("question") != null) {
            JSONObject question = phone.optJSONObject("question");
            bubble(question.optString("text"), false, true, true, System.currentTimeMillis());
            EditText reply = new EditText(this); AgentStyle.input(reply); reply.setHint("Reply to Dost…"); thread.addView(reply);
            button(thread, "Send reply", () -> {
                String answer = reply.getText().toString().trim(); if (answer.isEmpty()) return;
                startForegroundService(new Intent(this, MobileOverlayService.class).putExtra("taskId", phone.optString("id")).putExtra("expand", true));
                main.postDelayed(() -> request("POST", "/mobile/tasks/" + phone.optString("id") + "/answer", json("questionId", question.optString("id"), "text", answer), v -> refresh(false)), 400);
            }, true);
        }

        JSONArray jobs = detail.optJSONArray("jobs");
        boolean busy = false, paused = false, needsPhoneAccess = false;
        currentJob = null;
        if (jobs != null) for (int i = 0; i < jobs.length(); i++) {
            JSONObject job = jobs.optJSONObject(i);
            String status = job.optString("status");
            if (Arrays.asList("completed", "cancelled", "failed").contains(status)) continue;
            busy |= Arrays.asList("running", "arming", "waiting").contains(status);
            if (currentJob == null && Arrays.asList("running", "arming", "waiting").contains(status)) currentJob = job;
            paused |= status.equals("paused");
            needsPhoneAccess |= job.optBoolean("phoneArming");
        }
        chatBusy = busy;
        updateComposerAction();
        if (headerAvatar != null) headerAvatar.setWorking(busy);
        if (needsPhoneAccess) {
            thread.addView(muted("Enable Screen Guide and Floating Pill permissions to assist across apps.", 13));
            button(thread, "Open Permissions", this::showSetup, false);
        }
        if (busy) {
            LinearLayout thinking = row(); thinking.setClipChildren(false); thinking.setClipToPadding(false);
            WorkingAvatarView avatar = new WorkingAvatarView(this, bot, 13); avatar.setWorking(true);
            thinking.addView(avatar, new LinearLayout.LayoutParams(dp(30), dp(30)));
            ShimmerTextView work = new ShimmerTextView(this, "Dost is thinking…"); work.active(true); work.setPadding(dp(10), 0, dp(10), 0);
            thinking.addView(work);
            JSONObject progress = session == null ? null : session.optJSONObject("progress");
            long started = progress == null ? currentJob.optLong("created") : progress.optLong("started", currentJob.optLong("created"));
            thinking.addView(new ElapsedTimeView(this, started, System.currentTimeMillis(), true));
            thread.addView(thinking);
        }
        if (paused || (bot != null && !bot.optBoolean("enabled"))) {
            LinearLayout controls = row(); thread.addView(controls);
            button(controls, "Resume Dost", () -> request("POST", "/bots/" + selected + "/resume", json(), v -> refresh(false)), false);
            if (paused) button(controls, "Permissions", this::showSetup, false);
        }
        chatScroll.finishUpdate();
    }

    String terminalScope() { return selected.isEmpty() ? "root" : selected; }
    String workspaceFilesTitle() { return "Dost files"; }

    private void updateComposerAction() {
        if (composerAction == null || composer == null) return;
        boolean hasText = !composer.getText().toString().trim().isEmpty();
        boolean stop = chatBusy && !hasText;
        composerAction.setSymbol(stop ? "stop" : "send");
        composerAction.setContentDescription(stop ? "Stop current task" : "Send to Dost");
        composerAction.setEnabled(stop || hasText);
    }

    private void handleComposerAction() {
        if (chatBusy && composer != null && composer.getText().toString().trim().isEmpty()) {
            if (currentJob != null) request("POST", "/bots/" + selected + "/jobs/" + currentJob.optString("id") + "/cancel", json(), value -> refresh(false));
        } else {
            send();
        }
    }

    private void markChatRead() {
        if (!visible || !screen.equals("Chat") || selected.isEmpty() || detail == null || !follow || !pendingRead.isEmpty()) return;
        JSONArray messages = detail.optJSONArray("messages");
        JSONObject bot = detail.optJSONObject("bot");
        if (messages == null || messages.length() == 0 || bot == null) return;
        String id = messages.optJSONObject(messages.length() - 1).optString("id");
        if (id.isEmpty() || id.equals(bot.optString("lastReadMessageId"))) return;
        pendingRead = id;
        requestQuiet("POST", "/bots/" + selected + "/read", json("messageId", id), value -> pendingRead = "", () -> pendingRead = "");
    }

    private boolean accessibility() {
        if (com.artemis.helper.ArtemisAccessibilityService.getInstance() != null) return true;
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(getPackageName() + "/com.artemis.helper.ArtemisAccessibilityService");
    }

    boolean hasMissingPermissions() {
        boolean notifications = getSystemService(NotificationManager.class).areNotificationsEnabled();
        boolean overlay = Settings.canDrawOverlays(this);
        boolean a11y = accessibility();
        boolean unrestricted = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        boolean mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        return !notifications || !overlay || !a11y || !unrestricted || !mic;
    }

    private void permissionRow(LinearLayout content, String title, String status, Runnable action, int icon) {
        LinearLayout item = row(); item.setPadding(dp(8), dp(18), dp(8), dp(18)); item.setMinimumHeight(dp(56));
        if (icon != 0) { ImageView glyph = new ImageView(this); glyph.setImageResource(icon); glyph.setColorFilter(AgentStyle.MUTED); glyph.setPadding(dp(3), dp(3), dp(3), dp(3)); item.addView(glyph, new LinearLayout.LayoutParams(dp(32), dp(32))); }
        LinearLayout labels = column(); labels.addView(text(title, 16));
        TextView stateView = muted(status, 12);
        if (status.startsWith("Allowed") || status.equals("Unrestricted")) stateView.setTextColor(AgentStyle.GREEN);
        else if (status.startsWith("Not ") || status.contains("Restricted")) stateView.setTextColor(AgentStyle.RED);
        labels.addView(stateView);
        item.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) { item.addView(muted(">", 20)); item.setOnClickListener(v -> action.run()); }
        content.addView(item);
        View line = new View(this); line.setBackgroundColor(AgentStyle.BORDER);
        content.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    void permissionSettings(LinearLayout content) {
        content.addView(muted("Screen inspection runs strictly during active, user-enabled assistance sessions. Pressing Stop immediately cancels pending approvals and halts inspection.", 13));
        boolean notifications = getSystemService(NotificationManager.class).areNotificationsEnabled();
        permissionRow(content, "Notifications", notifications ? "Allowed" : "Not allowed", () -> {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
            else startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        }, R.drawable.lucide_bell);
        permissionRow(content, "Screen Guide (ARTEMIS Accessibility)", accessibility() ? "Allowed" : "Not allowed", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)), R.drawable.lucide_accessibility);
        permissionRow(content, "Floating Dost Mascot (Display over apps)", Settings.canDrawOverlays(this) ? "Allowed" : "Not allowed", () -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))), R.drawable.lucide_layers);
        boolean micOk = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean contactsOk = checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        permissionRow(content, "Microphone & Contacts (Offline Voice & Call)", (micOk && contactsOk) ? "Allowed" : (micOk ? "Mic allowed · Contacts optional" : "Not allowed"), () -> requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.READ_CONTACTS}, 62), R.drawable.lucide_phone);
        boolean unrestricted = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        permissionRow(content, "Background battery access", unrestricted ? "Unrestricted" : "Restricted by Android", () -> startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)), R.drawable.lucide_battery);
        permissionRow(content, "Android voice data (Read Aloud)", "Manage installed offline voices", () -> {
            try { startActivity(new Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); }
            catch (ActivityNotFoundException e) { Toast.makeText(this, "Install an offline voice in Android text-to-speech settings", Toast.LENGTH_LONG).show(); }
        }, R.drawable.lucide_volume_2);
        if (!getSharedPreferences("bot-setup", 0).getBoolean("seen-v2", false)) button(content, "Continue to Dost", this::completeSetup, true);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 61 && BotLocationService.permitted(this)) BotLocationService.enable(this);
        if (screen.equals("Permissions")) showScreen("Permissions");
    }

    @Override public void onBackPressed() {
        if (settingsChild()) { showScreen("Settings"); return; }
        if (!screen.equals("Chat")) { showScreen("Chat"); return; }
        super.onBackPressed();
    }
}
