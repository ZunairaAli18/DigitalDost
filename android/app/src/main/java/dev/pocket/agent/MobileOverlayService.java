package dev.pocket.agent;

import android.app.*;
import android.animation.ValueAnimator;
import android.content.*;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.concurrent.*;

/**
 * Floating DigitalDost Companion Pill adapted directly from PockoBots' MobileOverlayService.
 * Preserves the obsidian glass pill, draggable mascot avatar, live shimmer/clock, and ARTEMIS
 * pass-through suspension, while adding DigitalDost's accessible 5-agent controls:
 * - Assistance modes (Show me / Do this step / Let me try) switchable mid-task
 * - Explicit Approve / Decline for single proposed actions
 * - Always-reachable Repeat / Back / Cancel / Stop safety controls
 * - Target highlight overlay + Read Aloud TTS + optional Developer Trace
 */
public class MobileOverlayService extends Service {
    public static volatile String activeTask = "";
    private static volatile MobileOverlayService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService requests = Executors.newFixedThreadPool(2);
    private final ScheduledExecutorService polling = Executors.newSingleThreadScheduledExecutor();

    private WindowManager windows;
    private WindowManager.LayoutParams layout;
    private LinearLayout surface;
    private DostHighlightOverlay highlightOverlay;

    private AgentApi api;
    private JSONObject task = new JSONObject();
    private JSONObject dostState = new JSONObject();
    private String id = "", draft = "";
    private boolean expanded, attached, closing, suspended, pinned, sending, built, renderedCircle;
    private EditText answer;
    private float startX, startY;
    private int windowX, windowY;
    private String ownerId = "", bodySignature = "", feedback = "", lastSpokenGuidance = "";
    private JSONObject botState = new JSONObject();
    private LinearLayout header, captions, meta, logs, modeRow, approvalBox, safetyRow, controls;
    private TextView heading, detail, questionLabel;
    private ScrollView logScroll;
    private AgentIcon send;
    private int keyboardBottom, beforeKeyboardY = -1;
    private long clockStart, clockEnd;
    private boolean clockLive;
    private String builtAvatar = "";
    private long armingUntil;
    private int passThroughRequests;
    private NotificationManager notifications;
    private ChatMarkdown markdown;
    private WorkingAvatarView botAvatar;
    private JSONObject avatarBot = new JSONObject();
    private ValueAnimator morph;
    private boolean renderedExpanded;

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        markdown = new ChatMarkdown(this);
        DostSpeech.init(this);
        highlightOverlay = new DostHighlightOverlay(this);
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("mobile-tasks", "DigitalDost Floating Pill", NotificationManager.IMPORTANCE_LOW));
        startForeground(2, notification("DigitalDost floating pill is ready"));
        windows = getSystemService(WindowManager.class);
        layout = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        layout.x = 0;
        layout.y = dp(24);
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
                    if (bottom > 0 && keyboardBottom == 0) beforeKeyboardY = layout.y;
                    if (bottom == 0 && keyboardBottom > 0) resetToBottomMiddle();
                    keyboardBottom = bottom;
                    main.post(this::sizePanel);
                }
            }
            return insets;
        });
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        try {
            api = new AgentApi((String) new JSONTokener(Io.text(new File(getFilesDir(), "state/token.json"))).nextValue());
        } catch (Exception e) {
            MobileAccess.authorize(false);
            stopSelf();
            return;
        }
        polling.scheduleWithFixedDelay(this::poll, 0, 800, TimeUnit.MILLISECONDS);
    }

    int dp(int value) { return AgentStyle.dp(this, value); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            String restored = getSharedPreferences("floating-bot", 0).getString("botId", "");
            if (restored.isEmpty()) { stopSelf(); return START_NOT_STICKY; }
            intent = new Intent(this, MobileOverlayService.class).putExtra("botId", restored);
        }
        String action = intent.getAction();
        if ("pause".equals(action) || "stop".equals(action)) {
            if ("stop".equals(action)) dostStop();
            else control(action);
            return START_NOT_STICKY;
        }
        if ("close".equals(action)) { dismiss(); return START_NOT_STICKY; }

        String owner = intent.getStringExtra("botId");
        if (owner != null && !owner.isEmpty()) {
            if (!owner.equals(ownerId)) {
                hideKeyboard(); answer = null; ownerId = owner; id = ""; activeTask = "";
                task = new JSONObject(); botState = new JSONObject(); avatarBot = new JSONObject(); draft = ""; built = false;
            }
            pinned = true;
            getSharedPreferences("floating-bot", 0).edit().putString("botId", owner).apply();
        }
        String next = intent.getStringExtra("taskId");
        if (next != null && !next.equals(id)) {
            String hint = intent.getStringExtra("ownerBotId");
            if (hint == null || !hint.equals(ownerId)) {
                hideKeyboard(); answer = null; draft = ""; ownerId = hint == null ? "" : hint;
                botState = new JSONObject(); avatarBot = new JSONObject(); built = false;
            }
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
            .setContentTitle("DigitalDost · Floating Pill")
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
        return service != null && service.pinned && (bot == null || bot.isEmpty() || service.ownerId.equals(bot));
    }

    static boolean visibleFor(String bot) {
        MobileOverlayService service = instance;
        return service != null && service.attached && service.surface.getAlpha() > 0;
    }

    private void poll() {
        if (closing || api == null) return;
        String selected = id, owner = ownerId;
        try {
            JSONObject mobile = null;
            if (!selected.isEmpty()) {
                try { mobile = api.get("/mobile/tasks/" + selected); } catch (Exception ignored) {}
            }
            if (owner.isEmpty() && mobile != null) owner = mobile.optString("ownerBotId");
            JSONObject state = owner.isEmpty() ? null : api.get("/bots/" + owner);
            if (state != null && state.optJSONObject("mobileTask") != null) mobile = state.optJSONObject("mobileTask");
            JSONObject fetchedDost = null;
            try { fetchedDost = api.get("/dost/state"); } catch (Exception ignored) {}

            final JSONObject fetched = mobile, identity = state, nextDost = fetchedDost;
            final String fetchedOwner = owner;
            main.post(() -> {
                if (closing) return;
                AgentStyle.applyTheme(this);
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
                    maybeSpeakGuidance(nextDost);
                    updateHighlightFromDost(nextDost);
                }
                String previous = task.optString("status");
                if (fetched != null) { task = fetched; id = task.optString("id"); activeTask = id; }
                else if (identity != null) { task = new JSONObject(); id = ""; activeTask = ""; }
                if (!mobileLive() && !dostState.optBoolean("active", false) && System.currentTimeMillis() > armingUntil) {
                    MobileAccess.authorize(false);
                }
                if (task.optString("status").equals("waiting") && !previous.equals("waiting") && !expanded) {
                    expanded = true; built = false;
                }
                feedback = "";
                render();
                String statusLabel = dostState.optBoolean("active", false)
                    ? "Dost · " + dostState.optString("status", "ready")
                    : (busy() ? "Dost is working" : "Dost is ready");
                notifications.notify(2, notification(statusLabel));
            });
        } catch (Exception error) {
            main.post(() -> { if (!closing) { feedback = "Reconnecting to DigitalDost…"; render(); } });
        }
    }

    private JSONObject defaultDostAvatar() {
        JSONObject obj = new JSONObject();
        try { obj.put("name", "Dost"); obj.put("avatar", "bloub:cercle:sourire"); obj.put("accent", "#007AFF"); } catch (Exception ignored) {}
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
        if (!state.optBoolean("active", false) || suspended) {
            highlightOverlay.clear();
            return;
        }
        String status = state.optString("status", "idle");
        if (status.equals("stopped") || status.equals("idle") || status.equals("completed")) {
            highlightOverlay.clear();
            return;
        }
        JSONObject guidance = state.optJSONObject("currentGuidance");
        JSONObject bounds = guidance == null ? null : guidance.optJSONObject("targetBounds");
        highlightOverlay.show(bounds, suspended);
    }

    private boolean mobileLive() {
        return !id.isEmpty() && (task.optString("status").equals("running") || task.optString("status").equals("waiting"));
    }

    private JSONObject activeJob() {
        JSONArray jobs = botState.optJSONArray("jobs");
        if (jobs != null) for (int i = 0; i < jobs.length(); i++) {
            JSONObject job = jobs.optJSONObject(i);
            if (job != null && java.util.Arrays.asList("running", "waiting", "arming", "queued").contains(job.optString("status"))) return job;
        }
        return null;
    }

    private boolean busy() {
        String ds = dostState.optString("status", "idle");
        return mobileLive() || activeJob() != null || ds.equals("observing") || ds.equals("executing");
    }

    private void applyGlass() {
        android.graphics.drawable.GradientDrawable glass = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            AgentStyle.dark ? new int[]{0xf5141417, 0xf00b0b0d, 0xf518181c} : new int[]{0xf21c1c20, 0xeb151518, 0xf2202025});
        glass.setCornerRadius(dp(28));
        glass.setStroke(dp(1), 0x33ffffff);
        surface.setBackground(glass);
    }

    private void resetToBottomMiddle() {
        layout.x = 0; layout.y = dp(24); beforeKeyboardY = -1;
        if (surface != null && attached) { clampPosition(surface.getWidth(), surface.getHeight()); windows.updateViewLayout(surface, layout); }
    }

    private void hideKeyboard() {
        if (answer != null) {
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(answer.getWindowToken(), 0);
            answer.clearFocus();
        }
        keyboardBottom = 0;
        resetToBottomMiddle();
    }

    private void toggle() {
        hideKeyboard();
        expanded = !expanded;
        built = false;
        render();
        if (ValueAnimator.areAnimatorsEnabled()) {
            surface.setAlpha(.85f); surface.setScaleX(.97f); surface.setScaleY(.97f);
            surface.animate().alpha(1).scaleX(1).scaleY(1).setDuration(180).start();
        }
    }

    private void dismiss() {
        hideKeyboard();
        pinned = false;
        DostSpeech.stop();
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
        DostSpeech.stop();
        if (highlightOverlay != null) highlightOverlay.clear();
        if (mobileLive()) control("stop");
        dostPost("/dost/stop", new JSONObject(), false);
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
        boolean circle = pinned && !expanded && !live && !dostState.optBoolean("active", false);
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
            botAvatar = new WorkingAvatarView(this, avatarBot, 16);
            builtAvatar = avatarBot.toString();
            header.addView(botAvatar, new LinearLayout.LayoutParams(dp(38), dp(38)));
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
                detail = text("", 11);
                detail.setTextIsSelectable(false);
                detail.setTextColor(0xffa1a1aa);
                detail.setPadding(0, 0, dp(8), 0);
                meta.addView(detail);
                captions.addView(meta);
                header.addView(captions, new LinearLayout.LayoutParams(0, -2, 1));
                icon(header, expanded ? "down" : "up", expanded ? "Collapse DigitalDost panel" : "Expand DigitalDost panel", this::toggle);
                if (expanded) icon(header, "close", "Dismiss Floating Dost Pill", this::dismiss);
            }
            surface.addView(header);
            header.setOnClickListener(v -> toggle());
            header.setOnTouchListener(this::drag);
            surface.setOnTouchListener(expanded ? null : this::drag);
            surface.setOnClickListener(v -> { if (!expanded) toggle(); });

            if (expanded) {
                // Assistance Mode Switcher (Show me | Do this step | Let me try)
                modeRow = new LinearLayout(this);
                modeRow.setGravity(Gravity.CENTER_VERTICAL);
                modeRow.setPadding(0, dp(6), 0, dp(4));
                surface.addView(modeRow);

                // Guidance + Status Live Region
                logScroll = new ScrollView(this);
                logs = new LinearLayout(this);
                logs.setOrientation(LinearLayout.VERTICAL);
                logs.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                logScroll.addView(logs);
                surface.addView(logScroll, new LinearLayout.LayoutParams(-1, dp(148)));

                // Explicit Pending Approval Card (only visible in Do this step when approval is pending)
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

                // Input Composer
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
                send = new AgentIcon(this, "send", "Ask Dost", this::sendMessage);
                send.setIconTint(0xffffffff);
                send.setBackground(AgentStyle.surface(this, AgentStyle.BLUE, 24, false));
                LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(dp(48), dp(48));
                sendParams.leftMargin = dp(6);
                composer.addView(send, sendParams);
                surface.addView(composer);

                answer.setOnEditorActionListener((view, action, event) -> {
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND || action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                        sendMessage(); hideKeyboard(); resetToBottomMiddle(); return true;
                    }
                    return false;
                });
                answer.addTextChangedListener(new android.text.TextWatcher() {
                    public void beforeTextChanged(CharSequence v, int s, int c, int a) {}
                    public void onTextChanged(CharSequence v, int s, int b, int c) { draft = v.toString(); if (send != null) send.setAlpha(draft.trim().isEmpty() ? .5f : 1f); }
                    public void afterTextChanged(android.text.Editable v) { main.post(MobileOverlayService.this::sizePanel); }
                });

                // Always-reachable Safety Bar: Repeat | Back | Cancel | Stop
                safetyRow = new LinearLayout(this);
                safetyRow.setGravity(Gravity.CENTER_VERTICAL);
                safetyRow.setPadding(0, dp(6), 0, 0);
                surface.addView(safetyRow);

                controls = new LinearLayout(this);
                controls.setGravity(Gravity.CENTER_VERTICAL);
                controls.setPadding(0, dp(4), 0, 0);
                surface.addView(controls);
            }
        }

        if (botAvatar != null) {
            if (!builtAvatar.equals(avatarBot.toString())) {
                header.removeView(botAvatar);
                botAvatar = new WorkingAvatarView(this, avatarBot, 16);
                header.addView(botAvatar, 0, new LinearLayout.LayoutParams(dp(38), dp(38)));
                builtAvatar = avatarBot.toString();
            }
            botAvatar.setWorking(live);
        }

        if (!circle) {
            String dostStatus = dostState.optString("status", "idle");
            heading.setText(live ? "Dost is checking screen…" : "DigitalDost · " + formatStatus(dostStatus));
            ((ShimmerTextView) heading).active(live);
            JSONArray completed = dostState.optJSONArray("completedSteps");
            int steps = completed == null ? 0 : completed.length();
            detail.setText(steps + (steps == 1 ? " step verified" : " steps verified"));

            if (expanded) {
                renderModes();
                String body = panelText();
                if (!bodySignature.equals(body)) {
                    bodySignature = body;
                    logs.removeAllViews();
                    TextView tv = text(body, 13);
                    tv.setTextColor(0xfff4f4f5);
                    logs.addView(tv);
                    logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
                }
                renderApprovalBox();

                JSONObject question = task.optJSONObject("question");
                String notice = !feedback.isEmpty() ? feedback : question == null ? "" : question.optString("text");
                questionLabel.setText(notice);
                questionLabel.setVisibility(notice.isEmpty() ? View.GONE : View.VISIBLE);
                answer.setHint("Ask Dost in English or Roman Urdu…");
                send.setEnabled(!sending);
                send.setAlpha(sending || draft.trim().isEmpty() ? .5f : 1f);

                renderSafetyBar();
                renderBottomActions();
            }
        }
        sizePanel();
    }

    private void renderModes() {
        if (modeRow == null) return;
        modeRow.removeAllViews();
        JSONObject prefs = dostState.optJSONObject("accessibilityPreferences");
        String current = prefs == null ? "show_me" : prefs.optString("assistMode", "show_me");
        String[][] modes = {{"show_me", "Show me"}, {"do_this_step", "Do this step"}, {"let_me_try", "Let me try"}};
        for (String[] m : modes) {
            boolean active = m[0].equals(current);
            pillButton(modeRow, m[1], () -> setAssistMode(m[0]), active, active ? AgentStyle.BLUE : 0xff27272a);
        }
    }

    private void renderApprovalBox() {
        if (approvalBox == null) return;
        approvalBox.removeAllViews();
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
            JSONObject g = dostState.optJSONObject("currentGuidance");
            String spoken = g == null ? panelText() : g.optString("spokenSummary", g.optString("stepSummary", panelText()));
            DostSpeech.speak(this, spoken, true);
            dostPost("/dost/repeat", new JSONObject(), false);
        }, false, 0xff27272a);
        pillButton(row1, "Back", () -> dostPost("/dost/back", new JSONObject(), false), false, 0xff27272a);
        pillButton(row2, "Cancel", () -> {
            if (highlightOverlay != null) highlightOverlay.clear();
            MobileAccess.authorize(false);
            dostPost("/dost/cancel", new JSONObject(), false);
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
        JSONObject prefs = dostState.optJSONObject("accessibilityPreferences");
        String mode = prefs == null ? "show_me" : prefs.optString("assistMode", "show_me");
        String observeLabel = "let_me_try".equals(mode) ? "I did this step" : "Check screen";
        pillButton(controls, observeLabel, () -> dostPost("/dost/observe", new JSONObject(), true), false, 0xff1d4ed8);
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
        JSONObject guidance = dostState.optJSONObject("currentGuidance");
        if (guidance != null && !guidance.optString("stepSummary").isEmpty()) {
            out.append(guidance.optString("stepSummary"));
        } else {
            out.append("Tell Dost what you need in English or Roman Urdu, then tap Check screen over any app or website.");
        }
        JSONObject outcome = dostState.optJSONObject("latestActionOutcome");
        if (outcome != null && !outcome.optString("summary").isEmpty()) {
            out.append("\n\nLatest result: ").append(outcome.optString("summary"));
        }
        boolean showTrace = getSharedPreferences("dost-prefs", 0).getBoolean("developerTrace", false);
        if (showTrace) {
            JSONArray trace = dostState.optJSONArray("developerTrace");
            if (trace != null && trace.length() > 0) {
                out.append("\n\n--- Developer Trace ---");
                int start = Math.max(0, trace.length() - 4);
                for (int i = start; i < trace.length(); i++) {
                    JSONObject e = trace.optJSONObject(i);
                    if (e != null) {
                        out.append("\n[").append(e.optString("agent")).append("] ")
                            .append(e.optString("action")).append(": ")
                            .append(e.optString("outputSummary"));
                    }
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

    private void sendMessage() {
        if (answer == null || sending) return;
        String value = answer.getText().toString().trim();
        if (value.isEmpty()) return;
        hideKeyboard();
        resetToBottomMiddle();
        draft = "";
        answer.setText("");
        dostPost("/dost/request", jsonObj("text", value), true);
    }

    private boolean drag(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: if (morph != null) morph.cancel(); startX = event.getRawX(); startY = event.getRawY(); windowX = layout.x; windowY = layout.y; return true;
            case MotionEvent.ACTION_MOVE: layout.x = windowX + (int) (event.getRawX() - startX); layout.y = windowY - (int) (event.getRawY() - startY); clampPosition(surface.getWidth(), surface.getHeight()); if (attached) windows.updateViewLayout(surface, layout); return true;
            case MotionEvent.ACTION_UP: if (Math.abs(event.getRawX() - startX) < dp(8) && Math.abs(event.getRawY() - startY) < dp(8)) view.performClick(); return true;
            default: return true;
        }
    }

    private void sizePanel() {
        if (surface == null || !attached || closing) return;
        layout.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            | (expanded ? 0 : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            | (suspended || passThroughRequests > 0 ? WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : 0);
        int width = renderedCircle ? dp(58) : Math.min(dp(expanded ? 364 : 292), getResources().getDisplayMetrics().widthPixels - dp(20));
        if (expanded && logScroll != null) {
            int available = getResources().getDisplayMetrics().heightPixels - keyboardBottom - dp(340);
            logScroll.getLayoutParams().height = Math.max(dp(64), Math.min(dp(156), available));
            logScroll.requestLayout();
        }
        surface.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(Math.max(dp(160), getResources().getDisplayMetrics().heightPixels - keyboardBottom - dp(40)), View.MeasureSpec.AT_MOST));
        int height = surface.getMeasuredHeight();
        layout.width = width;
        layout.height = height;
        clampPosition(width, height);
        windows.updateViewLayout(surface, layout);
    }

    private void clampPosition(int width, int height) {
        int horizontal = Math.max(0, (getResources().getDisplayMetrics().widthPixels - width) / 2 - dp(8));
        layout.x = Math.max(-horizontal, Math.min(horizontal, layout.x));
        int maxBottom = Math.max(dp(12), getResources().getDisplayMetrics().heightPixels - height - dp(12));
        layout.y = Math.max(keyboardBottom + dp(12), Math.min(maxBottom, layout.y));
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
