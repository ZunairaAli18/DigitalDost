package dev.pocket.agent;

import android.Manifest;
import android.app.*;
import android.animation.ValueAnimator;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.*;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.DisplayMetrics;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;

/**
 * Floating DigitalDost Companion Pill combining:
 * - PockoBots' obsidian glass floating pill, draggable mascot, live shimmer, and ARTEMIS pass-through
 * - DigitalDost's original amber speech-bubble MascotDrawable (from fb6d47c)
 * - Offline system-wide Dost mode (DostOfflineController: open apps, dialer, read screen, scroll, safe taps, voice)
 * - Online/5-Agent Backend mode (/api/dost/*: bilingual appointment guidance, BYOK/BYOS)
 */
public class MobileOverlayService extends Service implements DostOfflineController.Listener {
    public static volatile String activeTask = "";
    private static volatile MobileOverlayService instance;
    public static boolean isShowing() { return instance != null && !instance.closing; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newFixedThreadPool(2);
    private final ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor();

    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private LinearLayout surface;
    private DostHighlightOverlay highlightOverlay;
    private DostOfflineController offline;
    private SpeechRecognizer recognizer;
    private ChatMarkdown markdown;

    private AgentApi api;
    private JSONObject task = new JSONObject();
    private JSONObject dostState = new JSONObject();
    private String id = "", draft = "";
    private boolean expanded, attached, closing, suspended, pinned, sending, built, renderedCircle, listening, wasCollapsedWorking;
    private EditText answer;
    private float startX, startY;
    private int windowX, windowY;
    private String ownerId = "", bodySignature = "", feedback = "", lastSpokenGuidance = "", lastSyncedOffline = "", pendingUserEcho = "", lastNotifiedLabel = "", lastPollSignature = "", lastAutoExpandedQuestionId = "", lastSpokenTaskOutput = "";
    private long pendingUserEchoAt = 0L;
    private JSONObject botState = new JSONObject();
    private LinearLayout header, captions, meta, logs, modeRow, approvalBox, quickRow, safetyRow, controls;
    private TextView heading, detail, questionLabel;
    private ScrollView logScroll;
    private AgentIcon send, mic;
    private int keyboardBottom, beforeKeyboardY = -1;
    private String builtAvatar = "";
    private long armingUntil;
    private int passThroughRequests;
    private NotificationManager notifications;
    private WorkingAvatarView botAvatar;
    private JSONObject avatarBot = new JSONObject();
    private ValueAnimator morph;
    private boolean renderedExpanded;

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        DostSpeech.init(this);
        highlightOverlay = new DostHighlightOverlay(this);
        offline = DostOfflineController.get(this);
        offline.attachHighlight(highlightOverlay);
        offline.addListener(this);
        markdown = new ChatMarkdown(this);

        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("mobile-tasks", "DigitalDost Floating Pill", NotificationManager.IMPORTANCE_LOW));
        startForeground(2, notification("DigitalDost floating mascot is ready"));
        windows = getSystemService(WindowManager.class);
        layout = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int circleSize = dp(66);
        layout.x = Math.max(0, dm.widthPixels - circleSize - dp(12));
        layout.y = Math.max(dp(48), (dm.heightPixels - circleSize) / 2);
        surface = new LinearLayout(this);
        surface.setOrientation(LinearLayout.VERTICAL);
        surface.setPadding(dp(12), dp(10), dp(12), dp(10));
        AgentStyle.applyTheme(this);
        surface.setElevation(dp(16));
        applyGlass();
        surface.setClipToOutline(true);
        layout.softInputMode = (Build.VERSION.SDK_INT >= 30 ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        surface.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                int bottom = windows.getCurrentWindowMetrics().getWindowInsets().getInsets(WindowInsets.Type.ime()).bottom;
                if (bottom != keyboardBottom) {
                    keyboardBottom = bottom;
                    main.post(() -> {
                        sizePanel();
                        if (expanded && !offline.isPanelAtTop()) placeExpandedBottomCenter();
                    });
                }
            }
            return insets;
        });
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        // Offline mascot works even if backend token/runtime isn't ready yet!
        try {
            if (AgentApi.hasRemote(this)) ArtemisRelay.ensureRunning(this);
            api = AgentApi.fromContext(this);
        } catch (Exception ignored) {
            api = null;
        }
        polling.scheduleWithFixedDelay(this::poll, 0, 900, TimeUnit.MILLISECONDS);
    }

    int dp(int value) { return AgentStyle.dp(this, value); }

    @Override public void onOfflineStateChanged() {
        if (closing) return;
        bodySignature = "";
        String offlineMsg = offline.getStatus();
        if (offline.isActive() && !offline.isRunning() && offlineMsg != null && !offlineMsg.isEmpty() && !offlineMsg.equals(lastSyncedOffline)) {
            lastSyncedOffline = offlineMsg;
            syncNote("assistant", offlineMsg);
        }
        render();
        if (expanded) {
            if (offline.isPanelAtTop()) placeExpandedTopCenter();
            else placeExpandedBottomCenter();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            String restored = getSharedPreferences("floating-bot", 0).getString("botId", "dost-offline");
            intent = new Intent(this, MobileOverlayService.class).putExtra("botId", restored);
        }
        String action = intent.getAction();
        if ("toggle".equals(action)) {
            if (!attached && Settings.canDrawOverlays(this)) {
                pinned = true;
                expanded = true;
                windows.addView(surface, layout);
                attached = true;
                render();
            } else if (attached) {
                toggle();
            }
            return pinned ? START_STICKY : START_NOT_STICKY;
        }
        if ("pause".equals(action) || "stop".equals(action)) {
            if ("stop".equals(action)) dostStop();
            else control(action);
            return START_NOT_STICKY;
        }
        if ("close".equals(action)) { dismiss(); return START_NOT_STICKY; }

        String owner = intent.getStringExtra("botId");
        if (owner != null && !owner.isEmpty()) {
            ownerId = owner;
            pinned = true;
            getSharedPreferences("floating-bot", 0).edit().putString("botId", owner).apply();
        } else if (ownerId.isEmpty()) {
            ownerId = "dost-offline";
            pinned = true;
        }
        String next = intent.getStringExtra("taskId");
        if (next != null && !next.equals(id)) {
            String hint = intent.getStringExtra("ownerBotId");
            if (hint != null && !hint.isEmpty()) ownerId = hint;
            id = next; activeTask = next; task = new JSONObject();
        }
        if (intent.getBooleanExtra("expand", false)) expanded = true;
        if (!Settings.canDrawOverlays(this)) { MobileAccess.authorize(false); stopSelf(); return START_NOT_STICKY; }
        MobileAccess.syncToken(this);
        if (next != null) { armingUntil = System.currentTimeMillis() + 5000; MobileAccess.authorize(true); }
        if (!attached) { windows.addView(surface, layout); attached = true; }
        render();
        pollSoon();
        return pinned ? START_STICKY : START_NOT_STICKY;
    }

    private Notification notification(String value) {
        Intent open = new Intent(this, BotsActivity.class).putExtra("botId", ownerId);
        Notification.Builder builder = new Notification.Builder(this, "mobile-tasks")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("DigitalDost · Floating Mascot")
            .setContentText(value)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        builder.addAction(new Notification.Action.Builder(null, "Stop",
            PendingIntent.getService(this, 4, new Intent(this, MobileOverlayService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)).build());
        builder.addAction(new Notification.Action.Builder(null, "Dismiss",
            PendingIntent.getService(this, 5, new Intent(this, MobileOverlayService.class).setAction("close"), PendingIntent.FLAG_IMMUTABLE)).build());
        return builder.build();
    }

    public static boolean pinnedFor(String bot) {
        MobileOverlayService service = instance;
        return service != null && service.pinned;
    }

    static boolean visibleFor(String bot) {
        MobileOverlayService service = instance;
        return service != null && service.attached && service.surface.getAlpha() > 0;
    }

    private void poll() {
        if (closing) return;
        if (api == null) {
            try { api = new AgentApi((String) new JSONTokener(Io.text(new File(getFilesDir(), "state/token.json"))).nextValue()); }
            catch (Exception ignored) { return; }
        }
        String selected = id, owner = ownerId;
        try {
            JSONObject mobile = null;
            if (!selected.isEmpty()) {
                try { mobile = api.get("/mobile/tasks/" + selected); } catch (Exception ignored) {}
            }
            if (owner.isEmpty() || "dost-offline".equals(owner)) {
                try {
                    JSONObject rootState = api.get("/state");
                    JSONArray bots = rootState.optJSONArray("bots");
                    if (bots != null && bots.length() > 0) owner = bots.optJSONObject(0).optString("id");
                } catch (Exception ignored) {}
            }
            if ((owner.isEmpty() || "dost-offline".equals(owner)) && mobile != null) owner = mobile.optString("ownerBotId");
            JSONObject state = (owner.isEmpty() || "dost-offline".equals(owner)) ? null : api.get("/bots/" + owner);
            if (state != null && state.optJSONObject("mobileTask") != null) mobile = state.optJSONObject("mobileTask");
            JSONObject fetchedDost = null;
            try { fetchedDost = api.get("/dost/state"); } catch (Exception ignored) {}

            final JSONObject fetched = mobile, identity = state, nextDost = fetchedDost;
            final String fetchedOwner = owner;
            final String pollSignature = (mobile == null ? "" : mobile.toString()) + "|" + (state == null ? "" : state.toString()) + "|" + (fetchedDost == null ? "" : fetchedDost.toString());
            main.post(() -> {
                if (closing) return;
                boolean changed = !pollSignature.equals(lastPollSignature);
                if (changed) {
                    lastPollSignature = pollSignature;
                    AgentStyle.applyTheme(this);
                }
                if (identity != null) {
                    botState = identity;
                    avatarBot = identity.optJSONObject("bot");
                    if (avatarBot == null) avatarBot = defaultDostAvatar();
                    ownerId = fetchedOwner;
                } else if (avatarBot.length() == 0) {
                    avatarBot = defaultDostAvatar();
                }
                if (nextDost != null) {
                    dostState = nextDost;
                    boolean dostActive = nextDost.optBoolean("active", false);
                    if (!dostActive && !mobileLive() && System.currentTimeMillis() > armingUntil) {
                        MobileAccess.authorize(false);
                    }
                    if (!offline.isActive()) {
                        maybeSpeakGuidance(nextDost);
                        updateHighlightFromDost(nextDost);
                    }
                }
                if (fetched != null) { task = fetched; id = task.optString("id"); activeTask = id; }
                else if (identity != null) { task = new JSONObject(); id = ""; activeTask = ""; }
                JSONObject pendingQ = task.optJSONObject("question");
                String pendingQid = pendingQ == null ? "" : pendingQ.optString("id", "");
                if (!pendingQid.isEmpty() && !pendingQid.equals(lastAutoExpandedQuestionId)) {
                    lastAutoExpandedQuestionId = pendingQid;
                    expanded = true;
                    changed = true;
                    String qText = pendingQ.optString("text", "").trim();
                    if (!qText.isEmpty()) DostSpeech.speak(this, qText, false);
                }
                String taskStatus = task.optString("status", "");
                String taskOut = task.optString("output", "").trim();
                if ("completed".equals(taskStatus) && !taskOut.isEmpty() && !taskOut.equals(lastSpokenTaskOutput)) {
                    lastSpokenTaskOutput = taskOut;
                    DostSpeech.speak(this, taskOut, false);
                }
                feedback = "";
                if (changed) render();
                String statusLabel = offline.isRunning() ? "Dost is helping offline…"
                    : (dostState.optBoolean("active", false) ? "Dost · " + dostState.optString("status", "ready") : "Dost mascot is ready");
                if (!statusLabel.equals(lastNotifiedLabel)) {
                    lastNotifiedLabel = statusLabel;
                    notifications.notify(2, notification(statusLabel));
                }
            });
        } catch (Exception ignored) {
            // Silently keep offline mode functional even when backend isn't reachable.
        }
    }

    private JSONObject defaultDostAvatar() {
        JSONObject obj = new JSONObject();
        try { obj.put("name", "Dost"); obj.put("avatar", "dost:mascot"); obj.put("accent", "#FFCC79"); } catch (Exception ignored) {}
        return obj;
    }

    private void maybeSpeakGuidance(JSONObject state) {
        JSONObject guidance = state.optJSONObject("currentGuidance");
        if (guidance == null) return;
        String spoken = guidance.optString("spokenSummary", guidance.optString("stepSummary", "")).trim();
        if (!spoken.isEmpty() && !spoken.equals(lastSpokenGuidance)) {
            lastSpokenGuidance = spoken;
            DostSpeech.speak(this, spoken, false);
        }
    }

    private void updateHighlightFromDost(JSONObject state) {
        if (highlightOverlay == null) return;
        if (!state.optBoolean("active", false) || suspended) { highlightOverlay.clear(); return; }
        String status = state.optString("status", "idle");
        if (status.equals("stopped") || status.equals("idle") || status.equals("completed")) { highlightOverlay.clear(); return; }
        JSONObject guidance = state.optJSONObject("currentGuidance");
        JSONObject bounds = guidance == null ? null : guidance.optJSONObject("targetBounds");
        highlightOverlay.show(bounds, suspended);
    }

    private boolean mobileLive() {
        return !id.isEmpty() && (task.optString("status").equals("running") || task.optString("status").equals("waiting"));
    }

    private boolean isBotJobBusy() {
        JSONArray jobs = botState.optJSONArray("jobs");
        if (jobs == null) return false;
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject job = jobs.optJSONObject(i);
            if (job == null) continue;
            String st = job.optString("status");
            if ("running".equals(st) || "arming".equals(st) || "waiting".equals(st)) return true;
        }
        return false;
    }

    private boolean busy() {
        String ds = dostState.optString("status", "idle");
        return offline.isRunning() || listening || mobileLive() || isBotJobBusy() || ds.equals("observing") || ds.equals("executing");
    }

    private void applyGlass() {
        android.graphics.drawable.GradientDrawable glass = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            AgentStyle.dark ? new int[]{0xf5141417, 0xf00b0b0d, 0xf518181c} : new int[]{0xf21c1c20, 0xeb151518, 0xf2202025});
        glass.setCornerRadius(dp(28));
        glass.setStroke(dp(1), 0x44ffcc79); // Subtle warm-amber glass rim matching Dost mascot
        surface.setBackground(glass);
    }

    private void placeCollapsedRightMiddle() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = layout.width > 0 ? layout.width : dp(66);
        int h = layout.height > 0 ? layout.height : dp(66);
        layout.gravity = Gravity.TOP | Gravity.START;
        layout.x = Math.max(0, dm.widthPixels - w - dp(12));
        layout.y = Math.max(dp(48), (dm.heightPixels - h) / 2);
        if (surface != null && attached) windows.updateViewLayout(surface, layout);
    }

    private void placeExpandedBottomCenter() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = layout.width > 0 ? layout.width : Math.min(dp(364), dm.widthPixels - dp(20));
        int h = layout.height > 0 ? layout.height : dp(360);
        layout.gravity = Gravity.TOP | Gravity.START;
        layout.x = Math.max(dp(8), (dm.widthPixels - w) / 2);
        layout.y = Math.max(dp(36), dm.heightPixels - h - keyboardBottom - dp(16));
        if (surface != null && attached) windows.updateViewLayout(surface, layout);
    }

    private void placeExpandedTopCenter() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = layout.width > 0 ? layout.width : Math.min(dp(364), dm.widthPixels - dp(20));
        layout.gravity = Gravity.TOP | Gravity.START;
        layout.x = Math.max(dp(8), (dm.widthPixels - w) / 2);
        layout.y = dp(48);
        if (surface != null && attached) windows.updateViewLayout(surface, layout);
    }

    private void resetToBottomMiddle() {
        placeExpandedBottomCenter();
    }

    private void hideKeyboard() {
        if (answer != null) {
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(answer.getWindowToken(), 0);
            answer.clearFocus();
        }
        keyboardBottom = 0;
        if (expanded && !offline.isPanelAtTop()) placeExpandedBottomCenter();
    }

    private void toggle() {
        hideKeyboard();
        expanded = !expanded;
        built = false;
        render();
        if (expanded) {
            if (offline.isPanelAtTop()) placeExpandedTopCenter();
            else placeExpandedBottomCenter();
        } else if (busy() || offline.isRunning()) {
            placeExpandedBottomCenter();
        } else {
            placeCollapsedRightMiddle();
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            surface.setAlpha(.85f); surface.setScaleX(.97f); surface.setScaleY(.97f);
            surface.animate().alpha(1).scaleX(1).scaleY(1).setDuration(180).start();
        }
    }

    private void dismiss() {
        hideKeyboard();
        pinned = false;
        stopListening();
        DostSpeech.stop();
        offline.clearSession();
        if (highlightOverlay != null) highlightOverlay.clear();
        getSharedPreferences("floating-bot", 0).edit().remove("botId").apply();
        MobileAccess.authorize(false);
        if (mobileLive()) control("pause");
        stopSelf();
    }

    private void dostPost(String path, JSONObject body, boolean authorizeScreen) {
        if (api == null) return;
        if (authorizeScreen) {
            MobileAccess.syncToken(this);
            armingUntil = System.currentTimeMillis() + 8000;
            MobileAccess.authorize(true);
        }
        sending = true;
        render();
        requests.execute(() -> {
            try {
                if (authorizeScreen) suspendOverlay(true);
                JSONObject updated = (JSONObject) api.request("POST", path, body == null ? new JSONObject() : body);
                if (authorizeScreen) suspendOverlay(false);
                main.post(() -> {
                    if (closing) return;
                    sending = false;
                    dostState = updated;
                    maybeSpeakGuidance(updated);
                    updateHighlightFromDost(updated);
                    bodySignature = "";
                    render();
                });
            } catch (Exception error) {
                if (authorizeScreen) suspendOverlay(false);
                main.post(() -> {
                    sending = false;
                    feedback = error.getMessage() != null ? error.getMessage() : "Could not complete request";
                    render();
                });
            }
        });
    }

    private void dostStop() {
        armingUntil = 0;
        MobileAccess.authorize(false);
        stopListening();
        DostSpeech.stop();
        offline.stop();
        if (highlightOverlay != null) highlightOverlay.clear();
        if (mobileLive()) control("stop");
        cancelActiveBotJobs();
        if (api != null) dostPost("/dost/stop", new JSONObject(), false);
    }

    private void cancelActiveBotJobs() {
        pendingUserEcho = "";
        if (api == null) return;
        final String targetOwner = ownerId;
        final JSONArray jobs = botState.optJSONArray("jobs");
        requests.execute(() -> {
            try {
                String botId = targetOwner;
                if (botId == null || botId.isEmpty() || "dost-offline".equals(botId)) {
                    JSONArray bots = api.get("/state").optJSONArray("bots");
                    if (bots != null && bots.length() > 0) botId = bots.optJSONObject(0).optString("id");
                }
                if (botId != null && !botId.isEmpty() && !"dost-offline".equals(botId) && jobs != null) {
                    for (int i = 0; i < jobs.length(); i++) {
                        JSONObject job = jobs.optJSONObject(i);
                        if (job == null) continue;
                        String st = job.optString("status");
                        if ("running".equals(st) || "arming".equals(st) || "waiting".equals(st) || "paused".equals(st)) {
                            String jobId = job.optString("id");
                            if (!jobId.isEmpty()) {
                                try { api.request("POST", "/bots/" + botId + "/jobs/" + jobId + "/cancel", new JSONObject()); }
                                catch (Exception ignored) {}
                            }
                        }
                    }
                }
                pollSoon();
            } catch (Exception ignored) {}
        });
    }

    private void setAssistMode(String mode) {
        if (api == null) return;
        requests.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("assistMode", mode);
                JSONObject updated = (JSONObject) api.request("PUT", "/dost/preferences", body);
                main.post(() -> {
                    if (closing) return;
                    dostState = updated;
                    bodySignature = "";
                    render();
                });
            } catch (Exception ignored) {}
        });
    }

    private void call(String endpoint, JSONObject body, Runnable done) {
        String selected = id;
        requests.execute(() -> {
            try { api.request("POST", "/mobile/tasks/" + selected + "/" + endpoint, body); main.post(done); }
            catch (Exception e) {
                main.post(() -> {
                    MobileAccess.authorize(false);
                    try { task.put("error", e.getMessage()); } catch (Exception ignored) {}
                    expanded = true; render();
                });
            }
        });
    }

    private void control(String action) {
        armingUntil = 0;
        MobileAccess.authorize(false);
        if (!id.isEmpty() && api != null) call(action, new JSONObject(), this::pollSoon);
    }

    private void pollSoon() { if (!closing && !polling.isShutdown()) polling.execute(this::poll); }

    private Button pillButton(LinearLayout parent, String title, Runnable click, boolean primary, int customBg) {
        Button view = new Button(this);
        view.setText(title);
        view.setAllCaps(false);
        view.setTextSize(AgentStyle.scaled(12));
        view.setTypeface(AgentStyle.font(this), Typeface.BOLD);
        view.setTextColor(0xffffffff);
        view.setMinHeight(dp(44));
        view.setMinimumHeight(dp(44));
        view.setPadding(dp(10), dp(6), dp(10), dp(6));
        view.setStateListAnimator(null);
        int bg = customBg != 0 ? customBg : (primary ? AgentStyle.BLUE : 0xff27272a);
        view.setBackground(AgentStyle.surface(this, bg, 16, !primary && customBg == 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        parent.addView(view, lp);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private void icon(LinearLayout parent, String symbol, String description, Runnable action) {
        AgentIcon view = new AgentIcon(this, symbol, description, action);
        view.setIconTint(0xfff4f4f5);
        if (symbol.equals("close")) view.setBackground(AgentStyle.surface(this, 0xffe93636, 28, false));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
        params.setMargins(dp(4), 0, 0, 0);
        parent.addView(view, params);
    }

    private TextView text(String value, int size) {
        TextView view = AgentStyle.text(this, value, size);
        view.setTextColor(0xfff4f4f5);
        view.setPadding(0, dp(4), 0, dp(4));
        view.setTextIsSelectable(true);
        return view;
    }

    private void render() {
        if (surface == null || !attached) return;
        boolean live = busy();
        boolean circle = pinned && !expanded && !live && !offline.isRunning();
        if (!built || renderedExpanded != expanded || renderedCircle != circle) {
            if (answer != null) draft = answer.getText().toString();
            answer = null;
            surface.removeAllViews();
            renderedExpanded = expanded;
            renderedCircle = circle;
            built = true;
            bodySignature = "";
            surface.setPadding(dp(circle ? 10 : 12), dp(10), dp(circle ? 10 : 12), dp(10));

            header = new LinearLayout(this);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setClipChildren(false);
            if (avatarBot.length() == 0) avatarBot = defaultDostAvatar();
            botAvatar = new WorkingAvatarView(this, avatarBot, circle ? 22 : 18);
            builtAvatar = avatarBot.toString();
            int avatarPx = dp(circle ? 46 : 40);
            header.addView(botAvatar, new LinearLayout.LayoutParams(avatarPx, avatarPx));
            if (!circle) {
                captions = new LinearLayout(this);
                captions.setOrientation(LinearLayout.VERTICAL);
                captions.setPadding(dp(10), 0, 0, 0);
                heading = new ShimmerTextView(this, "DigitalDost");
                heading.setTypeface(AgentStyle.font(this), Typeface.BOLD);
                heading.setTextSize(AgentStyle.scaled(14));
                heading.setMaxLines(2);
                captions.addView(heading);
                meta = new LinearLayout(this);
                meta.setGravity(Gravity.CENTER_VERTICAL);
                meta.setPadding(0, dp(2), 0, 0);
                meta.setVisibility(View.GONE);
                detail = text("", 11);
                detail.setVisibility(View.GONE);
                meta.addView(detail);
                captions.addView(meta);
                header.addView(captions, new LinearLayout.LayoutParams(0, -2, 1));
                if (expanded) icon(header, "open", "Open DigitalDost app", () -> startActivity(new Intent(this, BotsActivity.class).putExtra("botId", ownerId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
                icon(header, expanded ? "down" : "up", expanded ? "Collapse DigitalDost panel" : "Expand DigitalDost panel", this::toggle);
                if (expanded) icon(header, "close", "Dismiss Floating Dost Mascot", this::dismiss);
            }
            surface.addView(header);
            header.setOnClickListener(v -> toggle());
            header.setOnTouchListener(this::drag);
            surface.setOnTouchListener(expanded ? null : this::drag);
            surface.setOnClickListener(v -> { if (!expanded) toggle(); });

            if (expanded) {
                logScroll = new ScrollView(this);
                logScroll.setNestedScrollingEnabled(true);
                logScroll.setFillViewport(false);
                logs = new LinearLayout(this);
                logs.setOrientation(LinearLayout.VERTICAL);
                logs.setPadding(0, dp(4), 0, dp(4));
                logs.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                logScroll.addView(logs);
                surface.addView(logScroll, new LinearLayout.LayoutParams(-1, dp(210)));

                approvalBox = new LinearLayout(this);
                approvalBox.setOrientation(LinearLayout.VERTICAL);
                approvalBox.setVisibility(View.GONE);
                approvalBox.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
                surface.addView(approvalBox);

                questionLabel = text("", 12);
                questionLabel.setMaxLines(3);
                questionLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
                questionLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
                surface.addView(questionLabel);

                // Simplified Composer: Text Input + Deepgram Voice Mic + Send
                LinearLayout composer = new LinearLayout(this);
                composer.setGravity(Gravity.CENTER_VERTICAL);
                composer.setPadding(0, dp(6), 0, 0);
                answer = new EditText(this);
                AgentStyle.input(answer);
                answer.setTextColor(0xffffffff);
                answer.setHintTextColor(0xffa1a1aa);
                answer.setBackground(AgentStyle.surface(this, 0xff1f1f24, 18, true));
                answer.setText(draft);
                answer.setMaxLines(3);
                answer.setMinLines(1);
                answer.setTextSize(AgentStyle.scaled(13));
                answer.setSingleLine(false);
                answer.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                answer.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
                composer.addView(answer, new LinearLayout.LayoutParams(0, -2, 1));

                mic = new AgentIcon(this, "mic", "Speak offline command", this::startOfflineVoice);
                mic.setIconTint(0xffffcc79);
                mic.setBackground(AgentStyle.surface(this, 0xff27272a, 24, true));
                LinearLayout.LayoutParams micParams = new LinearLayout.LayoutParams(dp(46), dp(46));
                micParams.leftMargin = dp(6);
                composer.addView(mic, micParams);

                send = new AgentIcon(this, "send", "Ask Dost", this::sendMessage);
                send.setIconTint(0xffffffff);
                send.setBackground(AgentStyle.surface(this, AgentStyle.BLUE, 24, false));
                LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(dp(46), dp(46));
                sendParams.leftMargin = dp(6);
                composer.addView(send, sendParams);
                surface.addView(composer);

                answer.setOnEditorActionListener((view, action, event) -> {
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND || action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                        sendMessage(); hideKeyboard(); return true;
                    }
                    return false;
                });
                answer.addTextChangedListener(new android.text.TextWatcher() {
                    public void beforeTextChanged(CharSequence v, int s, int c, int a) {}
                    public void onTextChanged(CharSequence v, int s, int b, int c) { draft = v.toString(); if (send != null) send.setAlpha(draft.trim().isEmpty() ? .5f : 1f); }
                    public void afterTextChanged(android.text.Editable v) { main.post(MobileOverlayService.this::sizePanel); }
                });

                safetyRow = new LinearLayout(this);
                safetyRow.setGravity(Gravity.CENTER_VERTICAL);
                safetyRow.setPadding(0, dp(6), 0, 0);
                safetyRow.setVisibility(View.GONE);
                surface.addView(safetyRow);
                controls = null;
                quickRow = null;
            }
        }

        if (botAvatar != null) {
            botAvatar.setWorking(live);
        }

        if (!circle) {
            JSONObject activeQuestion = task.optJSONObject("question");
            String activeQuestionText = activeQuestion == null ? "" : activeQuestion.optString("text", "").trim();
            String liveStep = "";
            if (mobileLive()) {
                JSONArray tr = task.optJSONArray("trace");
                if (tr != null && tr.length() > 0) {
                    JSONObject lastTr = tr.optJSONObject(tr.length() - 1);
                    if (lastTr != null) liveStep = lastTr.optString("text", "").trim();
                }
            }
            boolean botJobRunning = isBotJobBusy();
            String statusTitle = !activeQuestionText.isEmpty() ? "DigitalDost · Question"
                : listening ? "Listening (EN/UR)…"
                : !liveStep.isEmpty() ? "Dost · " + liveStep
                : (live || botJobRunning) ? "Dost is thinking…"
                : offline.isRunning() ? "Dost is working offline…"
                : "DigitalDost";
            heading.setText(statusTitle);
            ((ShimmerTextView) heading).active((live || botJobRunning) && activeQuestionText.isEmpty());
            detail.setVisibility(View.GONE);

            if (expanded) {
                String chatSig = buildFloatingChatSignature();
                if (!bodySignature.equals(chatSig)) {
                    bodySignature = chatSig;
                    renderFloatingChatBubbles();
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                }
                renderApprovalBox();

                String notice = !activeQuestionText.isEmpty() ? activeQuestionText : (!feedback.isEmpty() ? feedback : "");
                questionLabel.setText(notice);
                questionLabel.setTextColor(!activeQuestionText.isEmpty() ? 0xffffcc79 : AgentStyle.TEXT);
                questionLabel.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
                answer.setHint(!activeQuestionText.isEmpty() ? "Type or speak your reply…" : "Ask Dost in English or Urdu…");
                send.setEnabled(!sending);
                send.setAlpha(sending || draft.trim().isEmpty() ? .5f : 1f);

                if (safetyRow != null) {
                    safetyRow.removeAllViews();
                    if (live || botJobRunning || offline.isRunning()) {
                        safetyRow.setVisibility(View.VISIBLE);
                        pillButton(safetyRow, "Stop", this::dostStop, false, 0xff7f1d1d);
                    } else {
                        safetyRow.setVisibility(View.GONE);
                    }
                }
            }
        }
        sizePanel();
        if (!expanded) {
            boolean workingPill = !circle;
            if (workingPill && !wasCollapsedWorking) {
                placeExpandedBottomCenter();
            } else if (!workingPill && wasCollapsedWorking) {
                placeCollapsedRightMiddle();
            }
            wasCollapsedWorking = workingPill;
        } else {
            wasCollapsedWorking = false;
        }
    }

    private void renderQuickActions() {
        if (quickRow == null) return;
        quickRow.removeAllViews();
        String[][] quick = {
            {"Read screen", "read screen"}, {"Back", "back"}, {"Home", "home"},
            {"Scroll ↓", "scroll down"}, {"Scroll ↑", "scroll up"}, {"Help", "help"}
        };
        for (String[] q : quick) {
            Button chip = new Button(this);
            chip.setText(q[0]);
            chip.setAllCaps(false);
            chip.setTextSize(AgentStyle.scaled(11));
            chip.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            chip.setTextColor(0xfff4f4f5);
            chip.setMinHeight(dp(40));
            chip.setMinimumHeight(dp(40));
            chip.setPadding(dp(12), dp(4), dp(12), dp(4));
            chip.setStateListAnimator(null);
            chip.setBackground(AgentStyle.surface(this, 0xff27272a, 14, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(dp(3), dp(2), dp(3), dp(2));
            String cmd = q[1];
            chip.setOnClickListener(v -> offline.submit(cmd));
            quickRow.addView(chip, lp);
        }
    }

    private void renderApprovalBox() {
        if (approvalBox == null) return;
        approvalBox.removeAllViews();

        boolean missingA11y = com.artemis.helper.ArtemisAccessibilityService.getInstance() == null;
        if (missingA11y) {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null && enabled.contains(getPackageName() + "/com.artemis.helper.ArtemisAccessibilityService")) {
                missingA11y = false;
            }
        }
        boolean phoneArming = false;
        JSONArray jobs = botState.optJSONArray("jobs");
        if (jobs != null) {
            for (int i = 0; i < jobs.length(); i++) {
                JSONObject job = jobs.optJSONObject(i);
                if (job != null && job.optBoolean("phoneArming")) {
                    phoneArming = true;
                    break;
                }
            }
        }
        if (missingA11y || phoneArming) {
            approvalBox.setVisibility(View.VISIBLE);
            approvalBox.setPadding(dp(10), dp(8), dp(10), dp(8));
            approvalBox.setBackground(AgentStyle.surface(this, 0xff262015, 16, true));
            TextView permTitle = text(
                missingA11y ? "Permission needed: Enable Artemis Screen Guide" : "Permissions needed to assist across apps",
                13
            );
            permTitle.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            permTitle.setTextColor(0xffffcc79);
            approvalBox.addView(permTitle);
            LinearLayout permRow = new LinearLayout(this);
            if (missingA11y) {
                pillButton(permRow, "Enable Artemis", () -> {
                    Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                }, true, AgentStyle.BLUE);
            }
            pillButton(permRow, "Open Permissions", () -> {
                Intent i = new Intent(this, BotsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }, false, 0xff3f3f46);
            approvalBox.addView(permRow);
            return;
        }

        // 1. Offline multi-step plan approval (from fb6d47c)
        List<DostCommands.Step> offlinePlan = offline.getPlan();
        if (!offlinePlan.isEmpty() && !offline.isRunning()) {
            approvalBox.setVisibility(View.VISIBLE);
            approvalBox.setPadding(dp(10), dp(8), dp(10), dp(8));
            approvalBox.setBackground(AgentStyle.surface(this, 0xff1e293b, 16, true));
            TextView heading = text("I can do this offline:", 13);
            heading.setTypeface(AgentStyle.font(this), Typeface.BOLD);
            heading.setTextColor(0xffffcc79);
            approvalBox.addView(heading);
            for (int i = 0; i < offlinePlan.size(); i++) {
                approvalBox.addView(text((i + 1) + ". " + offlinePlan.get(i).describe(), 13));
            }
            LinearLayout row = new LinearLayout(this);
            pillButton(row, "Do it", () -> offline.runPlan(), true, AgentStyle.GREEN);
            pillButton(row, "Show me", () -> offline.showMe(), false, AgentStyle.BLUE);
            pillButton(row, "Cancel", () -> offline.cancelPlan(), false, 0xff3f3f46);
            approvalBox.addView(row);
            return;
        }

        // 2. Backend 5-Agent single-step approval
        JSONObject pending = dostState.optJSONObject("pendingApproval");
        if (pending == null || !"pending".equals(pending.optString("status"))) {
            approvalBox.setVisibility(View.GONE);
            return;
        }
        JSONObject action = pending.optJSONObject("action");
        String summary = action == null ? "Perform proposed step?" : action.optString("plainLanguageSummary", action.optString("targetLabel"));
        String approvalId = pending.optString("approvalId");

        approvalBox.setVisibility(View.VISIBLE);
        approvalBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        approvalBox.setBackground(AgentStyle.surface(this, 0xff1e293b, 16, true));
        TextView prompt = text("Approve single step: " + summary, 13);
        prompt.setTypeface(AgentStyle.font(this), Typeface.BOLD);
        approvalBox.addView(prompt);
        LinearLayout row = new LinearLayout(this);
        pillButton(row, "Approve", () -> dostPost("/dost/approve", jsonObj("approvalId", approvalId), true), true, AgentStyle.GREEN);
        pillButton(row, "Decline", () -> dostPost("/dost/decline", jsonObj("approvalId", approvalId), false), false, 0xff3f3f46);
        approvalBox.addView(row);
    }

    private void renderSafetyBar() {
        if (safetyRow == null) return;
        safetyRow.removeAllViews();
        boolean largeScale = getResources().getConfiguration().fontScale >= 1.3f || AgentStyle.textScale > 1.05f;
        safetyRow.setOrientation(largeScale ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout row1 = largeScale ? new LinearLayout(this) : safetyRow;
        LinearLayout row2 = largeScale ? new LinearLayout(this) : safetyRow;
        pillButton(row1, "Repeat", () -> {
            String spoken = offline.isActive() ? offline.getStatus() : panelText();
            DostSpeech.speak(this, spoken, true);
            if (api != null) dostPost("/dost/repeat", new JSONObject(), false);
        }, false, 0xff27272a);
        pillButton(row1, "Back", () -> {
            if (offline.isActive()) offline.submit("back");
            else if (api != null) dostPost("/dost/back", new JSONObject(), false);
        }, false, 0xff27272a);
        pillButton(row2, "Cancel", () -> {
            if (highlightOverlay != null) highlightOverlay.clear();
            MobileAccess.authorize(false);
            if (offline.isRunning()) offline.stop();
            else offline.cancelPlan();
            if (mobileLive()) control("stop");
            cancelActiveBotJobs();
            if (api != null) dostPost("/dost/cancel", new JSONObject(), false);
        }, false, 0xff3f3f46);
        pillButton(row2, "Stop", this::dostStop, true, 0xffdc2626);
        if (largeScale) {
            safetyRow.addView(row1, new LinearLayout.LayoutParams(-1, -2));
            safetyRow.addView(row2, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void renderBottomActions() {
        if (controls == null) return;
        controls.removeAllViews();
        pillButton(controls, "Read screen", () -> offline.submit("read screen"), false, 0xff1d4ed8);
        pillButton(controls, "Check 5-Agent", () -> {
            offline.clearSession();
            dostPost("/dost/observe", new JSONObject(), true);
        }, false, 0xff27272a);
        icon(controls, "open", "Open DigitalDost app", () -> startActivity(new Intent(this, BotsActivity.class).putExtra("botId", ownerId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
    }

    private String formatStatus(String s) {
        switch (s) {
            case "awaiting_approval": return "Waiting for approval";
            case "waiting_user_confirmation": return "Your final confirmation";
            case "recovering": return "Adapting to change";
            case "completed": return "Confirmed";
            case "clarifying": return "Quick question";
            case "stopped": return "Stopped";
            case "guiding": return "Guiding";
            default: return "Ready";
        }
    }

    private String panelText() {
        StringBuilder out = new StringBuilder();
        if (offline.isActive()) {
            out.append(offline.getStatus());
        } else {
            JSONObject guidance = dostState.optJSONObject("currentGuidance");
            if (guidance != null && !guidance.optString("stepSummary").isEmpty()) {
                out.append(guidance.optString("stepSummary"));
            } else {
                out.append(offline.getStatus());
            }
            JSONObject outcome = dostState.optJSONObject("latestActionOutcome");
            if (outcome != null && !outcome.optString("summary").isEmpty()) {
                out.append("\n\nLatest result: ").append(outcome.optString("summary"));
            }
        }
        boolean showTrace = getSharedPreferences("dost-prefs", 0).getBoolean("developerTrace", false);
        if (showTrace) {
            List<String> offTrace = offline.getTrace();
            if (!offTrace.isEmpty()) {
                out.append("\n\n--- Offline Trace ---");
                for (int i = Math.max(0, offTrace.size() - 5); i < offTrace.size(); i++) {
                    out.append("\n").append(offTrace.get(i));
                }
            }
            JSONArray trace = dostState.optJSONArray("developerTrace");
            if (trace != null && trace.length() > 0) {
                out.append("\n\n--- 5-Agent Trace ---");
                for (int i = Math.max(0, trace.length() - 4); i < trace.length(); i++) {
                    JSONObject e = trace.optJSONObject(i);
                    if (e != null) out.append("\n[").append(e.optString("agent")).append("] ").append(e.optString("action")).append(": ").append(e.optString("outputSummary"));
                }
            }
        }
        return out.toString();
    }

    private JSONObject jsonObj(String k, String v) {
        JSONObject o = new JSONObject();
        try { o.put(k, v); } catch (Exception ignored) {}
        return o;
    }

    private String buildFloatingChatSignature() {
        JSONArray messages = botState.optJSONArray("messages");
        JSONArray jobs = botState.optJSONArray("jobs");
        JSONObject session = botState.optJSONObject("session");
        String stream = "";
        String progress = "";
        if (session != null) {
            if (session.optJSONObject("streaming") != null) stream = session.optJSONObject("streaming").toString();
            if (session.optJSONObject("progress") != null) progress = session.optJSONObject("progress").toString();
        }
        return (messages == null ? "" : messages.toString()) + "|" + (jobs == null ? "" : jobs.toString())
            + "|" + stream + "|" + progress + "|" + pendingUserEcho + "|" + offline.isRunning() + "|" + panelText();
    }

    private void renderFloatingChatBubbles() {
        if (logs == null) return;
        logs.removeAllViews();

        String lastBotMsg = "";
        String lastUserMsg = "";
        JSONArray messages = botState.optJSONArray("messages");
        if (messages != null && messages.length() > 0) {
            int start = Math.max(0, messages.length() - 12);
            for (int i = start; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "");
                if ("toolResult".equals(role)) {
                    String toolName = m.optString("toolName", "tool");
                    String toolOut = m.optString("text", "").trim();
                    addFloatingToolChip("Tool · " + toolName, toolOut);
                    continue;
                }
                JSONArray parts = m.optJSONArray("content");
                StringBuilder partTools = new StringBuilder();
                if (parts != null) {
                    for (int j = 0; j < parts.length(); j++) {
                        JSONObject p = parts.optJSONObject(j);
                        if (p != null && "toolCall".equals(p.optString("type"))) {
                            if (partTools.length() > 0) partTools.append("\n");
                            partTools.append("→ ").append(p.optString("name"));
                        }
                    }
                }
                String msgText = m.optString("text", "").trim();
                boolean isUser = "user".equals(role);
                if (!msgText.isEmpty()) {
                    addFloatingBubble(msgText, isUser);
                    if (isUser) lastUserMsg = msgText;
                    else lastBotMsg = msgText;
                }
                if (partTools.length() > 0) {
                    addFloatingToolChip("Tools used", partTools.toString());
                }
            }
        } else if (pendingUserEcho.isEmpty()) {
            String fallback = panelText();
            addFloatingBubble(fallback, false);
            lastBotMsg = fallback == null ? "" : fallback.trim();
        }

        if (!pendingUserEcho.isEmpty()) {
            if (pendingUserEcho.equals(lastUserMsg) || System.currentTimeMillis() - pendingUserEchoAt > 15000L) {
                pendingUserEcho = "";
            } else {
                addFloatingBubble(pendingUserEcho, true);
            }
        }

        // Live streaming LLM text & tool calls if currently generating
        JSONObject session = botState.optJSONObject("session");
        if (session != null && session.optJSONObject("streaming") != null) {
            JSONArray parts = session.optJSONObject("streaming").optJSONArray("content");
            StringBuilder sb = new StringBuilder();
            StringBuilder toolSb = new StringBuilder();
            if (parts != null) {
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.optJSONObject(i);
                    if (p == null) continue;
                    String pType = p.optString("type");
                    if ("text".equals(pType)) sb.append(p.optString("text"));
                    else if ("toolCall".equals(pType)) {
                        if (toolSb.length() > 0) toolSb.append("\n");
                        toolSb.append("→ ").append(p.optString("name"));
                    }
                }
            }
            if (toolSb.length() > 0) addFloatingToolChip("Using tool", toolSb.toString());
            if (sb.length() > 0) addFloatingBubble(sb.toString(), false);
        } else if (offline.isActive()) {
            String statusText = offline.getStatus() == null ? "" : offline.getStatus().trim();
            if (!statusText.isEmpty() && !statusText.equals(lastBotMsg)) {
                addFloatingBubble(statusText, false);
            }
        }

        // Thinking & Elapsed Time indicator (matching main chat UI)
        JSONArray jobs = botState.optJSONArray("jobs");
        boolean busy = false;
        long started = System.currentTimeMillis();
        if (jobs != null) {
            for (int i = 0; i < jobs.length(); i++) {
                JSONObject job = jobs.optJSONObject(i);
                if (job == null) continue;
                String st = job.optString("status");
                if ("running".equals(st) || "arming".equals(st) || "waiting".equals(st)) {
                    busy = true;
                    started = job.optLong("created", started);
                    break;
                }
            }
        }
        if (session != null && session.optJSONObject("progress") != null) {
            JSONObject prog = session.optJSONObject("progress");
            started = prog.optLong("started", started);
            String activeTool = prog.optString("tool", "").trim();
            if (!activeTool.isEmpty()) {
                addFloatingToolChip("Running · " + activeTool, prog.optString("summary", ""));
            }
        }
        if (busy || offline.isRunning()) {
            LinearLayout thinking = new LinearLayout(this);
            thinking.setOrientation(LinearLayout.HORIZONTAL);
            thinking.setGravity(Gravity.CENTER_VERTICAL);
            thinking.setPadding(dp(2), dp(6), dp(2), dp(4));
            WorkingAvatarView avatar = new WorkingAvatarView(this, avatarBot.length() > 0 ? avatarBot : defaultDostAvatar(), 12);
            avatar.setWorking(true);
            thinking.addView(avatar, new LinearLayout.LayoutParams(dp(24), dp(24)));
            ShimmerTextView work = new ShimmerTextView(this, offline.isRunning() ? "Dost is working offline…" : "Dost is thinking…");
            work.active(true);
            work.setPadding(dp(8), 0, dp(8), 0);
            thinking.addView(work);
            thinking.addView(new ElapsedTimeView(this, started, System.currentTimeMillis(), true));
            logs.addView(thinking, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void addFloatingToolChip(String title, String detailText) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(6), dp(10), dp(6));
        card.setBackground(AgentStyle.surface(this, 0xff1c1c22, 12, true));
        TextView head = new TextView(this);
        head.setText("⚙ " + title);
        head.setTextSize(AgentStyle.scaled(11));
        head.setTypeface(AgentStyle.font(this), Typeface.BOLD);
        head.setTextColor(0xffFFCC79);
        card.addView(head);
        if (detailText != null && !detailText.trim().isEmpty()) {
            TextView sub = new TextView(this);
            String trimmed = detailText.trim();
            if (trimmed.length() > 140) trimmed = trimmed.substring(0, 140) + "…";
            sub.setText(trimmed);
            sub.setTextSize(AgentStyle.scaled(11));
            sub.setTypeface(AgentStyle.font(this));
            sub.setTextColor(0xffa1a1aa);
            card.addView(sub);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        logs.addView(card, lp);
    }

    private void addFloatingBubble(String message, boolean isUser) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(isUser ? Gravity.END : Gravity.START);
        row.setPadding(dp(2), dp(3), dp(2), dp(3));

        if (!isUser) {
            View avatar = new View(this);
            avatar.setBackground(new MascotDrawable(dp(24)));
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(24), dp(24));
            alp.rightMargin = dp(6);
            alp.gravity = Gravity.BOTTOM;
            row.addView(avatar, alp);
        }

        TextView bubble = new TextView(this);
        if (!isUser && markdown != null) {
            markdown.set(bubble, message);
            bubble.setLinkTextColor(0xffffcc79);
        } else {
            bubble.setText(message);
        }
        bubble.setTextSize(AgentStyle.scaled(13));
        bubble.setTypeface(AgentStyle.font(this));
        bubble.setTextColor(0xffffffff);
        bubble.setTextIsSelectable(true);
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        bubble.setMaxWidth(dp(248));
        bubble.setBackground(AgentStyle.asymmetricSurface(
            this,
            isUser ? AgentStyle.BLUE : 0xff242429,
            16f, 16f, isUser ? 4f : 16f, isUser ? 16f : 4f,
            !isUser
        ));
        row.addView(bubble);
        logs.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private void syncNote(String role, String text) {
        if (api == null || text == null || text.trim().isEmpty()) return;
        final String targetId = ownerId;
        requests.execute(() -> {
            try {
                String botId = targetId;
                if (botId == null || botId.isEmpty() || "dost-offline".equals(botId)) {
                    JSONArray bots = api.get("/state").optJSONArray("bots");
                    if (bots != null && bots.length() > 0) {
                        botId = bots.optJSONObject(0).optString("id");
                        ownerId = botId;
                    }
                }
                if (botId != null && !botId.isEmpty() && !"dost-offline".equals(botId)) {
                    JSONObject body = new JSONObject();
                    body.put("role", role);
                    body.put("text", text.trim());
                    api.request("POST", "/bots/" + botId + "/note", body);
                    pollSoon();
                }
            } catch (Exception ignored) {}
        });
    }

    private void sendMessage() {
        if (answer == null || sending) return;
        String value = answer.getText().toString().trim();
        if (value.isEmpty()) return;
        hideKeyboard();
        draft = "";
        answer.setText("");
        dispatchCommand(value);
    }

    private void dispatchCommand(String value) {
        pendingUserEcho = value == null ? "" : value.trim();
        pendingUserEchoAt = System.currentTimeMillis();
        bodySignature = "";
        JSONObject pendingQ = task.optJSONObject("question");
        String pendingQid = pendingQ == null ? "" : pendingQ.optString("id", "");
        if (!id.isEmpty() && !pendingQid.isEmpty() && api != null) {
            DostSpeech.speak(this, "Got it, entering that now.", false);
            sending = true;
            feedback = "Sending reply…";
            render();
            final String taskId = id;
            requests.execute(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("questionId", pendingQid);
                    body.put("text", pendingUserEcho);
                    api.request("POST", "/mobile/tasks/" + taskId + "/answer", body);
                    main.post(() -> {
                        sending = false;
                        feedback = "";
                        expanded = false;
                        render();
                        pollSoon();
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        sending = false;
                        feedback = "Could not send reply: " + e.getMessage();
                        render();
                    });
                }
            });
            return;
        }
        DostSpeech.acknowledgeCommand(this, pendingUserEcho);
        render();
        boolean offlineOnly = getSharedPreferences("dost-prefs", 0).getBoolean("offlineOnly", true);
        if (offlineOnly || api == null) {
            syncNote("user", value);
            offline.submit(value);
            return;
        }
        offline.clearSession();
        if (api != null) {
            // Send to 5-Agent Dost AND the configured LLM model (BYOK/BYOS), syncing into main app chat
            dostPost("/dost/request", jsonObj("text", value), true);
            requests.execute(() -> {
                try {
                    String botId = ownerId;
                    if (botId == null || botId.isEmpty() || "dost-offline".equals(botId)) {
                        JSONArray bots = api.get("/state").optJSONArray("bots");
                        if (bots != null && bots.length() > 0) {
                            botId = bots.optJSONObject(0).optString("id");
                            ownerId = botId;
                        }
                    }
                    if (botId != null && !botId.isEmpty() && !"dost-offline".equals(botId)) {
                        JSONObject msgBody = new JSONObject();
                        msgBody.put("text", value);
                        api.request("POST", "/bots/" + botId + "/messages", msgBody);
                        api.request("POST", "/bots/" + botId + "/resume", new JSONObject());
                        pollSoon();
                    }
                } catch (Exception ignored) {}
            });
        } else {
            if (!offlineOnly) offline.submitWithAi(value);
            else offline.submit(value);
        }
    }

    // ---------------------------------------------------------------- Offline Voice Input (from fb6d47c)

    private void startOfflineVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            feedback = "Allow microphone in DigitalDost > Settings > Permissions to speak, or type below.";
            render();
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            feedback = "Voice input isn't available on this phone. Please type your command.";
            render();
            return;
        }
        if (DeepgramVoice.hasKey(this)) {
            DostSpeech.stop();
            DeepgramVoice.toggle(this, new DeepgramVoice.Callback() {
                @Override public void onState(String status) {
                    listening = DeepgramVoice.isRecording();
                    feedback = status;
                    render();
                }
                @Override public void onTranscript(String text) {
                    listening = false;
                    feedback = "";
                    dispatchCommand(text);
                }
                @Override public void onError(String message) {
                    listening = false;
                    feedback = message;
                    render();
                }
            });
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onResults(Bundle results) {
                    listening = false;
                    ArrayList<String> heard = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (heard != null && !heard.isEmpty()) dispatchCommand(heard.get(0));
                    else { feedback = "I didn't catch that. Try again or type it."; render(); }
                }
                @Override public void onError(int error) {
                    listening = false;
                    feedback = "Couldn't hear clearly. Try speaking again or type your command.";
                    render();
                }
                @Override public void onReadyForSpeech(Bundle params) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}
            });
        }
        DostSpeech.stop();
        listening = true;
        feedback = "Listening… speak in English or Roman Urdu";
        render();
        recognizer.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName()));
    }

    private void stopListening() {
        listening = false;
        DeepgramVoice.stop();
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Exception ignored) {}
        }
    }

    private boolean drag(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: if (morph != null) morph.cancel(); startX = event.getRawX(); startY = event.getRawY(); windowX = layout.x; windowY = layout.y; return true;
            case MotionEvent.ACTION_MOVE: layout.x = windowX + (int) (event.getRawX() - startX); layout.y = windowY + (int) (event.getRawY() - startY); clampPosition(surface.getWidth(), surface.getHeight()); if (attached) windows.updateViewLayout(surface, layout); return true;
            case MotionEvent.ACTION_UP: if (Math.abs(event.getRawX() - startX) < dp(8) && Math.abs(event.getRawY() - startY) < dp(8)) view.performClick(); return true;
            default: return true;
        }
    }

    private void sizePanel() {
        if (surface == null || !attached || closing) return;
        boolean nonFocusable = !expanded || offline.isRunning();
        layout.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            | (nonFocusable ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : 0)
            | (suspended || passThroughRequests > 0 ? WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : 0);
        int width = renderedCircle ? dp(66) : Math.min(dp(expanded ? 364 : 292), getResources().getDisplayMetrics().widthPixels - dp(20));
        if (expanded && logScroll != null) {
            int available = getResources().getDisplayMetrics().heightPixels - keyboardBottom - dp(390);
            logScroll.getLayoutParams().height = Math.max(dp(64), Math.min(dp(168), available));
            logScroll.requestLayout();
        }
        surface.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Math.max(dp(66), getResources().getDisplayMetrics().heightPixels - keyboardBottom - dp(40)), View.MeasureSpec.AT_MOST));
        int height = surface.getMeasuredHeight();
        layout.width = width;
        layout.height = height;
        clampPosition(width, height);
        windows.updateViewLayout(surface, layout);
    }

    private void clampPosition(int width, int height) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int maxX = Math.max(0, dm.widthPixels - width - dp(8));
        layout.x = Math.max(dp(8), Math.min(maxX, layout.x));
        int maxY = Math.max(dp(24), dm.heightPixels - height - keyboardBottom - dp(12));
        layout.y = Math.max(dp(24), Math.min(maxY, layout.y));
    }

    public static void passThrough(boolean active) {
        MobileOverlayService service = instance;
        if (service == null) return;
        CountDownLatch ready = new CountDownLatch(1);
        service.main.post(() -> {
            try {
                service.passThroughRequests = Math.max(0, service.passThroughRequests + (active ? 1 : -1));
                if (service.attached) {
                    if (service.passThroughRequests > 0 || service.suspended) service.layout.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    else service.layout.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    service.windows.updateViewLayout(service.surface, service.layout);
                }
            } finally { ready.countDown(); }
        });
        try { ready.await(1, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    public static void suspendOverlay(boolean hide) {
        MobileOverlayService service = instance;
        if (service == null || !service.attached) return;
        CountDownLatch ready = new CountDownLatch(1);
        service.main.post(() -> {
            try {
                if (service.attached) {
                    service.suspended = hide;
                    service.surface.setAlpha(hide ? 0 : 1);
                    if (hide) {
                        service.layout.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                        if (service.highlightOverlay != null) service.highlightOverlay.clear();
                    } else if (service.passThroughRequests == 0) {
                        service.layout.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    }
                    service.windows.updateViewLayout(service.surface, service.layout);
                }
            } finally { ready.countDown(); }
        });
        try { ready.await(1, TimeUnit.SECONDS); if (hide) Thread.sleep(80); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Override public void onDestroy() {
        if (morph != null) morph.cancel();
        closing = true;
        if (offline != null) offline.removeListener(this);
        if (recognizer != null) { try { recognizer.destroy(); } catch (Exception ignored) {} recognizer = null; }
        MobileAccess.authorize(false);
        DostSpeech.stop();
        if (highlightOverlay != null) highlightOverlay.clear();
        if (instance == this) { instance = null; activeTask = ""; }
        if (api != null && mobileLive()) requests.execute(() -> { try { api.request("POST", "/mobile/tasks/" + id + "/pause", new JSONObject()); } catch (Exception ignored) {} });
        polling.shutdownNow();
        requests.shutdown();
        main.removeCallbacksAndMessages(null);
        if (attached) { windows.removeView(surface); attached = false; }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
