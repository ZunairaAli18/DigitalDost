package org.digitaldost;

import android.Manifest;
import android.accessibilityservice.AccessibilityButtonController;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import static org.digitaldost.Commands.Kind;
import static org.digitaldost.Commands.Step;

/**
 * System-wide Dost. The accessibility service hosts the floating mascot and help panel, observes the
 * foreground app (Screen Understanding), and performs approved actions (Execution) with verification
 * and recovery. All rules run offline; screen content is treated as data and never leaves the phone.
 */
public final class DostService extends AccessibilityService {
    static DostService instance;

    private static final String TAG = "DigitalDost";
    private static final int INK = 0xff16352f, PAPER = 0xfff8f5ec, GREEN = 0xff1d5548;
    private static final int MINT = 0xffe0f0db, WHITE = 0xffffffff, AMBER = 0xffd97706;

    private record Item(AccessibilityNodeInfo node, String label, AccessibilityNodeInfo clickTarget,
                        boolean editable, boolean password, Rect bounds) {}
    private record Result(boolean ok, String message) {}

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> trace = new ArrayList<>();
    private final Runnable clearHighlight = this::clearHighlight;
    private WindowManager windows;
    private Context themed;
    private SharedPreferences prefs;
    private View bubble, panel, highlight;
    private WindowManager.LayoutParams bubbleParams;
    private TextToSpeech voice;
    private boolean voiceReady;
    private SpeechRecognizer recognizer;

    // Shared session state.
    private List<Step> plan = List.of();
    private String plannedPackage = "";
    private boolean running, panelOpen, compact, panelAtTop;
    private int generation;
    private String status = "Hi, I'm Dost. Tell me what you'd like to do.";
    private String draft = "";

    static boolean isEnabled(Context context) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.contains(context.getPackageName() + "/");
    }

    // ---------------------------------------------------------------- lifecycle

    @Override protected void onServiceConnected() {
        instance = this;
        windows = (WindowManager) getSystemService(WINDOW_SERVICE);
        themed = new ContextThemeWrapper(this, android.R.style.Theme_Material_Light_NoActionBar);
        prefs = getSharedPreferences("dost", MODE_PRIVATE);
        voice = new TextToSpeech(this, s -> voiceReady = s == TextToSpeech.SUCCESS);
        getAccessibilityButtonController().registerAccessibilityButtonCallback(
            new AccessibilityButtonController.AccessibilityButtonCallback() {
                @Override public void onClicked(AccessibilityButtonController controller) { togglePanel(); }
            });
        if (prefs.getBoolean("mascot", true)) showBubble();
        log("Service", "connected");
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { if (voice != null) voice.stop(); }

    @Override public boolean onUnbind(Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void shutdown() {
        generation++;
        ui.removeCallbacksAndMessages(null);
        removeView(bubble); bubble = null;
        removeView(panel); panel = null;
        removeView(highlight); highlight = null;
        if (voice != null) { voice.shutdown(); voice = null; }
        if (recognizer != null) { recognizer.destroy(); recognizer = null; }
        if (instance == this) instance = null;
    }

    private void removeView(View view) {
        if (view == null || windows == null) return;
        try { windows.removeView(view); } catch (RuntimeException ignored) { }
    }

    // ---------------------------------------------------------------- mascot

    boolean bubbleVisible() { return bubble != null; }

    void showBubble() {
        prefs.edit().putBoolean("mascot", true).apply();
        if (bubble != null || windows == null) return;
        View view = new View(themed);
        view.setBackground(new MascotDrawable(dp(64)));
        view.setContentDescription("Dost assistant. Double tap to open help.");
        view.setFocusable(true);
        view.setOnClickListener(v -> togglePanel());
        view.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY;
            private int originX, originY;
            private boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startX = e.getRawX(); startY = e.getRawY();
                        originX = bubbleParams.x; originY = bubbleParams.y;
                        moved = false;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        int dx = Math.round(e.getRawX() - startX), dy = Math.round(e.getRawY() - startY);
                        if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true;
                        if (moved) {
                            bubbleParams.x = originX + dx;
                            bubbleParams.y = originY + dy;
                            windows.updateViewLayout(v, bubbleParams);
                        }
                    }
                    case MotionEvent.ACTION_UP -> { if (!moved) v.performClick(); }
                    default -> { return false; }
                }
                return true;
            }
        });
        bubbleParams = overlay(dp(64), dp(64), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        bubbleParams.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        bubbleParams.x = metrics.widthPixels - dp(80);
        bubbleParams.y = metrics.heightPixels / 3;
        windows.addView(view, bubbleParams);
        bubble = view;
    }

    void hideBubble() {
        prefs.edit().putBoolean("mascot", false).apply();
        removeView(bubble);
        bubble = null;
    }

    // ---------------------------------------------------------------- help panel

    void togglePanel() { if (panelOpen) closePanel(); else openPanel(); }

    void openPanel() {
        compact = false;
        panelAtTop = false;
        panelOpen = true;
        renderPanel();
    }

    private void closePanel() {
        panelOpen = false;
        removeView(panel);
        panel = null;
    }

    private int textSize(int base) { return base + (prefs.getBoolean("larger", false) ? 4 : 0); }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private TextView text(LinearLayout parent, String value, int size, boolean bold) {
        TextView view = new TextView(themed);
        view.setText(value);
        view.setTextColor(INK);
        view.setTextSize(textSize(size));
        view.setLineSpacing(dp(2), 1);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        }
        LinearLayout.LayoutParams size2 = new LinearLayout.LayoutParams(-1, -2);
        size2.bottomMargin = dp(6);
        parent.addView(view, size2);
        return view;
    }

    private Button button(LinearLayout parent, String value, boolean primary, Runnable action) {
        Button b = new Button(themed);
        b.setAllCaps(false);
        b.setText(value);
        b.setTextSize(textSize(17));
        b.setTextColor(primary ? WHITE : INK);
        b.setBackground(surface(primary ? GREEN : MINT, 14));
        b.setMinHeight(dp(52));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = parent.getOrientation() == LinearLayout.HORIZONTAL
            ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        parent.addView(b, lp);
        return b;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(themed);
        row.setOrientation(LinearLayout.HORIZONTAL);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void renderPanel() {
        if (!panelOpen || windows == null) return;
        LinearLayout content = new LinearLayout(themed);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(12), dp(16), dp(12));

        LinearLayout header = row(content);
        header.setGravity(Gravity.CENTER_VERTICAL);
        View face = new View(themed);
        face.setBackground(new MascotDrawable(dp(36)));
        face.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(face, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView title = new TextView(themed);
        title.setText("Dost");
        title.setTextColor(INK);
        title.setTextSize(textSize(22));
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        title.setPadding(dp(10), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        boolean small = compact && plan.isEmpty() && !running;
        if (small) {
            // After a result, stay small and keep the controls above a long message so they never scroll away.
            LinearLayout r = row(content);
            button(r, "Ask Dost", true, () -> { compact = false; renderPanel(); });
            button(r, "Repeat", false, () -> speak(status, true));
            button(r, "Close", false, this::closePanel);
        }
        TextView statusView = text(content, status, 18, false);
        statusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        if (running) {
            button(content, "Stop", true, this::stop);
        } else if (small) {
            // Controls already shown above.
        } else {
            if (!plan.isEmpty()) {
                text(content, "I can do this for you:", 18, true);
                for (int i = 0; i < plan.size(); i++) text(content, (i + 1) + ". " + plan.get(i).describe(), 18, false);
                LinearLayout choices = row(content);
                button(choices, "Do it", true, this::runPlan);
                button(choices, "Show me", false, this::showMe);
                button(choices, "Cancel", false, this::cancelPlan);
            }
            TextView prompt = text(content, "Tell Dost what to do", 16, false);
            EditText input = new EditText(themed);
            input.setId(View.generateViewId());
            prompt.setLabelFor(input.getId());
            input.setText(draft);
            input.setHint("e.g. YouTube kholo");
            input.setTextColor(INK);
            input.setTextSize(textSize(18));
            input.setMinHeight(dp(52));
            input.setSingleLine(true);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            input.setImeOptions(EditorInfo.IME_ACTION_GO);
            input.setOnEditorActionListener((v, actionId, event) -> {
                // A hardware Enter arrives as both key-down and key-up; submit once.
                if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) submit(input.getText().toString());
                return true;
            });
            input.setOnFocusChangeListener((v, focused) -> { if (!focused) draft = input.getText().toString(); });
            content.addView(input, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout ask = row(content);
            button(ask, "Go", true, () -> submit(input.getText().toString()));
            button(ask, "Speak", false, this::listen);

            String[][] quick = {
                {"Back", "back"}, {"Home", "home"},
                {"Scroll down", "scroll down"}, {"Scroll up", "scroll up"},
                {"Read screen", "read screen"}, {"Help", "help"}};
            for (int i = 0; i < quick.length; i += 2) {
                LinearLayout r = row(content);
                for (int j = i; j < i + 2; j++) {
                    String command = quick[j][1];
                    button(r, quick[j][0], false, () -> submit(command));
                }
            }
            LinearLayout r = row(content);
            button(r, "Repeat", false, () -> speak(status, true));
            button(r, "Stop", false, this::stop);
            LinearLayout r2 = row(content);
            button(r2, "Close help", false, this::closePanel);
            button(r2, "Hide mascot", false, () -> { hideBubble(); closePanel(); });
        }
        if (prefs.getBoolean("trace", false)) {
            text(content, "Developer trace", 14, true);
            for (int i = Math.max(0, trace.size() - 8); i < trace.size(); i++) text(content, trace.get(i), 12, false);
        }

        int maxHeight = Math.round(getResources().getDisplayMetrics().heightPixels * (running || compact ? 0.35f : 0.62f));
        ScrollView scroll = new ScrollView(themed) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
            }

            @Override public boolean dispatchKeyEvent(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (e.getAction() == KeyEvent.ACTION_UP) closePanel();
                    return true;
                }
                return super.dispatchKeyEvent(e);
            }
        };
        GradientDrawable bg = surface(PAPER, 24);
        bg.setStroke(dp(2), GREEN);
        scroll.setBackground(bg);
        scroll.addView(content);

        int flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            | (running || (compact && plan.isEmpty()) ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : 0);
        WindowManager.LayoutParams params = overlay(-1, -2, flags);
        // Move out of the way when the user must press something in the lower half of the screen.
        params.gravity = panelAtTop && compact ? Gravity.TOP : Gravity.BOTTOM;
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        removeView(panel);
        windows.addView(scroll, params);
        panel = scroll;
    }

    private WindowManager.LayoutParams overlay(int width, int height, int flags) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(width, height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return p;
    }

    /** A finished outcome: shown in the small panel. */
    private void setResult(String message) {
        compact = true;
        setStatus(message);
    }

    private void setStatus(String message) {
        status = message;
        panelOpen = true;
        renderPanel();
        speak(message, false);
    }

    private void speak(String message, boolean force) {
        if (!force && !prefs.getBoolean("aloud", false)) return;
        if (voice != null && voiceReady) {
            voice.speak(message, TextToSpeech.QUEUE_FLUSH, null, "dost");
        } else if (panel != null) {
            panel.announceForAccessibility(message);
        }
    }

    // ---------------------------------------------------------------- orchestrator

    /** understand -> observe -> decide -> guide or request approval -> act -> verify -> adapt. */
    void submit(String request) {
        compact = false;
        panelAtTop = false;
        draft = "";
        clearHighlight();
        Commands.Parse parsed = Commands.parse(request);
        if (parsed.steps().isEmpty()) {
            log("Intent", "asked a question");
            setStatus(parsed.question());
            return;
        }
        log("Intent", parsed.steps().stream().map(Step::describe).reduce((a, b) -> a + "; " + b).orElse(""));
        if (parsed.steps().stream().anyMatch(s -> s.kind() == Kind.STOP)) { stop(); return; }
        if (parsed.steps().stream().allMatch(Step::readOnly)) {
            plan = List.of();
            Step step = parsed.steps().get(0);
            execute(step, r -> { log("Verification", step.kind() + (r.ok() ? " done" : " not found")); setResult(r.message()); });
            return;
        }
        plan = parsed.steps();
        plannedPackage = currentPackage();
        log("Execution", "awaiting approval for " + plan.size() + " step(s) on " + plannedPackage);
        setStatus("Shall I do this? Choose Do it, Show me, or Cancel.");
    }

    private void runPlan() {
        if (plan.isEmpty()) return;
        if (plan.get(0).needsCurrentScreen() && !plannedPackage.equals(currentPackage())) {
            plan = List.of();
            log("Execution", "approval cleared: screen changed");
            setStatus("The screen changed before I started, so I cancelled that. Please ask again.");
            return;
        }
        List<Step> steps = plan;
        plan = List.of();
        running = true;
        int gen = ++generation;
        log("Execution", "approved");
        // Drop the panel's input focus first, so keys and gestures reach the app instead of Dost.
        status = "Starting...";
        renderPanel();
        ui.postDelayed(() -> runStep(steps, 0, gen, new ArrayList<>()), 400);
    }

    private void runStep(List<Step> steps, int index, int gen, List<String> done) {
        if (gen != generation) return;
        if (index >= steps.size()) {
            running = false;
            setResult(String.join(" ", done));
            return;
        }
        Step step = steps.get(index);
        status = "Step " + (index + 1) + " of " + steps.size() + ": " + step.describe() + "...";
        renderPanel();
        execute(step, result -> {
            if (gen != generation) return;
            log("Verification", step.describe() + ": " + (result.ok() ? "passed" : "stopped"));
            done.add(result.message());
            if (!result.ok()) {
                running = false;
                log("Recovery", "plan halted at step " + (index + 1));
                setResult(String.join(" ", done));
                return;
            }
            ui.postDelayed(() -> runStep(steps, index + 1, gen, done), 700);
        });
    }

    private void cancelPlan() {
        plan = List.of();
        log("Execution", "approval cleared: declined");
        setStatus("Okay, I won't do that. Nothing was changed.");
    }

    void stop() {
        generation++;
        running = false;
        plan = List.of();
        ui.removeCallbacksAndMessages(null);
        clearHighlight();
        if (voice != null) voice.stop();
        if (recognizer != null) recognizer.cancel();
        log("Execution", "stopped; any approval cleared");
        setStatus("Stopped. I won't do anything else.");
    }

    /** Guidance mode for the first pending step: explain and highlight, but do not act. */
    private void showMe() {
        if (plan.isEmpty()) return;
        Step step = plan.get(0);
        log("Guidance", "show me: " + step.describe());
        String suffix = " Or choose Do it and I'll do it for you.";
        switch (step.kind()) {
            case TAP -> show(step.target(), r -> setStatus(r.message() + (r.ok() ? suffix : "")));
            case SEARCH -> show("search", r -> setStatus((r.ok() ? r.message() + " Tap it, type "
                + step.target() + ", then press the search key on the keyboard." : r.message()) + (r.ok() ? suffix : "")));
            case OPEN_APP -> setStatus("Go to your home screen, find the " + step.target() + " icon and tap it." + suffix);
            case CALL -> setStatus("Open the Phone app, find " + step.target() + " and press Call." + suffix);
            case BACK -> setStatus("Press the Back button, or swipe in from the left or right edge of the screen." + suffix);
            case HOME -> setStatus("Press the Home button, or swipe up from the bottom of the screen." + suffix);
            case RECENTS -> setStatus("Swipe up from the bottom and hold, or press the square button." + suffix);
            case NOTIFICATIONS, QUICK_SETTINGS -> setStatus("Swipe down from the top of the screen." + suffix);
            case SCROLL_DOWN -> setStatus("Put your finger in the middle of the screen and slide it up." + suffix);
            case SCROLL_UP -> setStatus("Put your finger in the middle of the screen and slide it down." + suffix);
            case TYPE -> setStatus("Tap the text box, then type: " + step.target() + "." + suffix);
            default -> setStatus(step.describe() + "." + suffix);
        }
    }

    // ---------------------------------------------------------------- Screen Understanding

    private AccessibilityNodeInfo appRoot() {
        try {
            for (AccessibilityWindowInfo window : getWindows()) {
                // Skip floating picture-in-picture players: they sit on top but are not the app in use.
                if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && !window.isInPictureInPictureMode()) {
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root != null) return root;
                }
            }
        } catch (RuntimeException ignored) { }
        // Never fall back to Dost's own overlay: it is not the app the user wants help with.
        AccessibilityNodeInfo active = getRootInActiveWindow();
        return active != null && getPackageName().contentEquals(active.getPackageName())
            && panel != null ? null : active;
    }

    /** Title of a visible Android permission dialog, which only the user should answer. */
    private String permissionPrompt() {
        try {
            for (AccessibilityWindowInfo window : getWindows()) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                // Permission dialogs often refuse content access, so fall back to the window title.
                AccessibilityNodeInfo root = window.getRoot();
                CharSequence title = window.getTitle();
                boolean permission = root != null && root.getPackageName() != null
                    && root.getPackageName().toString().contains("permissioncontroller");
                boolean unreadable = root == null && title != null && title.toString().startsWith("Allow ");
                if (!permission && !unreadable) continue;
                return title != null && title.length() > 0 ? title.toString() : "Allow permission?";
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    /** Packages of every visible app window, so a dialog on top does not hide the app below it. */
    private Set<String> visiblePackages() {
        Set<String> packages = new HashSet<>();
        try {
            for (AccessibilityWindowInfo window : getWindows()) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && root.getPackageName() != null) packages.add(root.getPackageName().toString());
            }
        } catch (RuntimeException ignored) { }
        return packages;
    }

    private String currentPackage() {
        AccessibilityNodeInfo root = appRoot();
        return root == null || root.getPackageName() == null ? "" : root.getPackageName().toString();
    }

    private List<Item> observe() {
        List<Item> items = new ArrayList<>();
        AccessibilityNodeInfo root = appRoot();
        if (root != null) collect(root, null, items, 0);
        return items;
    }

    private void collect(AccessibilityNodeInfo node, AccessibilityNodeInfo clickableAncestor, List<Item> items, int depth) {
        if (node == null || items.size() > 400 || depth > 40) return;
        AccessibilityNodeInfo clickable = node.isClickable() ? node : clickableAncestor;
        if (node.isVisibleToUser()) {
            String label = label(node);
            if (!label.isEmpty() || node.isEditable()) {
                Rect bounds = new Rect();
                node.getBoundsInScreen(bounds);
                items.add(new Item(node, label, clickable, node.isEditable(), node.isPassword(), bounds));
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) collect(node.getChild(i), clickable, items, depth + 1);
    }

    private static String label(AccessibilityNodeInfo node) {
        if (node.isPassword()) return "Password box";
        for (CharSequence value : new CharSequence[]{node.getText(), node.getContentDescription(), node.getHintText()}) {
            if (value != null && value.toString().trim().length() > 0) return value.toString().trim();
        }
        return "";
    }

    private int signature() {
        StringBuilder b = new StringBuilder(currentPackage());
        for (Item item : observe()) b.append('|').append(item.label()).append(item.bounds().top);
        return b.toString().hashCode();
    }

    private Item find(String wanted, List<Item> items, boolean clickableOnly) {
        List<Item> pool = items.stream().filter(i -> !i.password() && !i.label().isEmpty()
            && (!clickableOnly || i.clickTarget() != null)).collect(java.util.stream.Collectors.toList());
        int index = Commands.best(wanted, pool.stream().map(Item::label).collect(java.util.stream.Collectors.toList()));
        return index < 0 ? null : pool.get(index);
    }

    private String notFound(String wanted, List<Item> items) {
        List<String> seen = Commands.suggestions(wanted, items.stream().filter(i -> i.clickTarget() != null && !i.password())
            .map(Item::label).collect(java.util.stream.Collectors.toList()), 4);
        return "I can't see \"" + wanted + "\" on this screen." + (seen.isEmpty() ? "" : " I can see: "
            + String.join(", ", seen) + ".") + " Try scrolling, or say the exact words on the button.";
    }

    private String readScreen() {
        List<String> lines = new ArrayList<>();
        for (Item item : observe()) {
            String line = item.label().length() > 120 ? item.label().substring(0, 120) + "..." : item.label();
            if (line.isEmpty()) continue;
            // Apps often repeat a title in nested views: keep only the most complete version.
            String key = line.toLowerCase(Locale.ROOT);
            if (lines.stream().anyMatch(l -> l.toLowerCase(Locale.ROOT).contains(key))) continue;
            lines.removeIf(l -> key.contains(l.toLowerCase(Locale.ROOT)));
            lines.add(line);
            if (lines.size() >= 15) break;
        }
        if (lines.isEmpty()) return "I can't read anything on this screen.";
        return "On " + appName(currentPackage()) + ": " + String.join(". ", lines) + ".";
    }

    private String appName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return "this screen";
        }
    }

    private static String where(Rect b, DisplayMetrics m) {
        String vertical = b.centerY() < m.heightPixels / 3 ? "near the top" : b.centerY() > m.heightPixels * 2 / 3
            ? "near the bottom" : "in the middle";
        String horizontal = b.centerX() < m.widthPixels / 3 ? " on the left" : b.centerX() > m.widthPixels * 2 / 3
            ? " on the right" : "";
        return vertical + horizontal;
    }

    // ---------------------------------------------------------------- Execution

    private void execute(Step step, Consumer<Result> done) {
        switch (step.kind()) {
            case OPEN_APP -> openApp(step.target(), done);
            case CALL -> call(step.target(), done);
            case BACK -> global(GLOBAL_ACTION_BACK, "Went back.", done);
            case HOME -> global(GLOBAL_ACTION_HOME, "Opened the home screen.", done);
            case RECENTS -> global(GLOBAL_ACTION_RECENTS, "Showing recent apps.", done);
            case NOTIFICATIONS -> global(GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications.", done);
            case QUICK_SETTINGS -> global(GLOBAL_ACTION_QUICK_SETTINGS, "Opened quick settings.", done);
            case SCROLL_DOWN -> scroll(true, done);
            case SCROLL_UP -> scroll(false, done);
            case TAP -> tap(step.target(), 0, done);
            case TYPE -> type(step.target(), done);
            case SEARCH -> search(step.target(), done);
            case READ_SCREEN -> done.accept(new Result(true, readScreen()));
            case SHOW -> show(step.target(), done);
            case HELP -> done.accept(new Result(true, Commands.HELP_TEXT));
            case STOP -> stop();
        }
    }

    private void global(int action, String message, Consumer<Result> done) {
        int before = signature();
        boolean ok = performGlobalAction(action);
        ui.postDelayed(() -> {
            if (!ok) done.accept(new Result(false, "Android didn't allow that action."));
            else if (signature() == before) done.accept(new Result(true, action == GLOBAL_ACTION_BACK
                ? "I pressed Back, but the screen didn't change. You may already be at the start of this app."
                : message.replace(".", "") + " was requested, but the screen didn't change."));
            else done.accept(new Result(true, message));
        }, 700);
    }

    private void openApp(String name, Consumer<Result> done) {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> apps = pm.queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        List<String> labels = apps.stream().map(a -> a.loadLabel(pm).toString()).collect(java.util.stream.Collectors.toList());
        int index = Commands.best(name, labels);
        if (index < 0) {
            List<String> close = Commands.suggestions(name, labels, 3);
            done.accept(new Result(false, "I couldn't find an app called \"" + name + "\"."
                + (close.isEmpty() ? "" : " Did you mean " + String.join(" or ", close) + "?")));
            return;
        }
        String pkg = apps.get(index).activityInfo.packageName;
        String label = labels.get(index);
        Intent launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) {
            launch = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(pkg, apps.get(index).activityInfo.name);
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(launch);
        } catch (RuntimeException e) {
            done.accept(new Result(false, "Android wouldn't open " + label + "."));
            return;
        }
        log("Execution", "launched " + pkg);
        waitFor(pkg, 0, label, done);
    }

    private void waitFor(String pkg, int attempt, String label, Consumer<Result> done) {
        if (visiblePackages().contains(pkg)) { done.accept(new Result(true, "Opened " + label + ".")); return; }
        String prompt = permissionPrompt();
        if (prompt != null) {
            log("Recovery", "permission prompt blocks " + pkg);
            done.accept(new Result(false, "Opened " + label + ". Android is asking: \"" + prompt
                + "\" Please choose an answer yourself, then ask me again."));
            return;
        }
        if (attempt >= 12) {
            done.accept(new Result(false, "I asked Android to open " + label + ", but I can't see it on screen yet."));
            return;
        }
        ui.postDelayed(() -> waitFor(pkg, attempt + 1, label, done), 300);
    }

    private void call(String who, Consumer<Result> done) {
        String digits = who.replaceAll("[^+0-9]", "");
        boolean contactsAllowed = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        String[] contact = digits.length() >= 3 ? new String[]{who, digits} : contactsAllowed ? lookup(who) : null;
        panelAtTop = true; // the dialer's Call button sits at the bottom
        Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse(contact == null ? "tel:" : "tel:" + Uri.encode(contact[1])))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(dial);
        } catch (RuntimeException e) {
            done.accept(new Result(false, "There's no phone app I can open."));
            return;
        }
        String message = contact != null
            ? "I opened the dialer for " + contact[0] + ". Press the green Call button yourself when you're ready."
            : contactsAllowed ? "I couldn't find \"" + who + "\" in your contacts, so I opened the dialer for you to type the number."
            : "I opened the dialer. To call people by name, open DigitalDost and allow Contacts.";
        ui.postDelayed(() -> done.accept(new Result(true, message)), 800);
    }

    private String[] lookup(String name) {
        String[] projection = {ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER};
        try (Cursor c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?", new String[]{"%" + name + "%"}, null)) {
            if (c != null && c.moveToFirst()) return new String[]{c.getString(0), c.getString(1)};
        } catch (RuntimeException ignored) { }
        return null;
    }

    private void tap(String wanted, int attempt, Consumer<Result> done) {
        List<Item> items = observe();
        Item match = find(wanted, items, true);
        if (match == null) {
            if (attempt < 2 && scrollOnce(true)) {
                log("Recovery", "\"" + wanted + "\" not visible; scrolled to look");
                ui.postDelayed(() -> tap(wanted, attempt + 1, done), 700);
            } else {
                done.accept(new Result(false, notFound(wanted, items)));
            }
            return;
        }
        if (Commands.sensitive(match.label())) {
            drawHighlight(match);
            done.accept(new Result(false, "\"" + match.label() + "\" could send, pay, call, delete or confirm something, "
                + "so I've outlined it " + where(match.bounds(), getResources().getDisplayMetrics())
                + ". Please press it yourself when you're ready."));
            return;
        }
        int before = signature();
        boolean ok = match.clickTarget().performAction(AccessibilityNodeInfo.ACTION_CLICK) || tapAt(match.bounds());
        ui.postDelayed(() -> {
            if (!ok) done.accept(new Result(false, "I couldn't tap \"" + match.label() + "\"."));
            else done.accept(new Result(true, "Tapped \"" + match.label() + "\"."
                + (signature() == before ? " The screen didn't visibly change." : "")));
        }, 800);
    }

    private void show(String wanted, Consumer<Result> done) {
        List<Item> items = observe();
        Item match = find(wanted, items, false);
        if (match == null) { done.accept(new Result(false, notFound(wanted, items))); return; }
        drawHighlight(match);
        match.node().performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
        done.accept(new Result(true, "I've outlined \"" + match.label() + "\". It's "
            + where(match.bounds(), getResources().getDisplayMetrics()) + "."));
    }

    private AccessibilityNodeInfo inputField() {
        AccessibilityNodeInfo root = appRoot();
        AccessibilityNodeInfo focused = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focused != null && focused.isEditable()) return focused;
        return observe().stream().filter(Item::editable).map(Item::node).findFirst().orElse(null);
    }

    private void type(String value, Consumer<Result> done) {
        AccessibilityNodeInfo field = inputField();
        if (field == null) { done.accept(new Result(false, "I can't find a text box here. Tap the box first, then ask me again.")); return; }
        if (field.isPassword()) { done.accept(new Result(false, "That's a password box. Please type passwords yourself.")); return; }
        setText(field, value, done, false);
    }

    private void setText(AccessibilityNodeInfo field, String value, Consumer<Result> done, boolean submit) {
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        ui.postDelayed(() -> {
            field.refresh();
            boolean verified = ok && field.getText() != null && field.getText().toString().contains(value);
            if (!verified) { done.accept(new Result(false, "I couldn't type into that box.")); return; }
            if (!submit) { done.accept(new Result(true, "Typed \"" + value + "\".")); return; }
            boolean entered = Build.VERSION.SDK_INT >= 30 && field.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
            ui.postDelayed(() -> done.accept(new Result(true, "Searched for \"" + value + "\"."
                + (entered ? "" : " Press the search key on the keyboard to finish."))), 600);
        }, 400);
    }

    private void search(String query, Consumer<Result> done) {
        AccessibilityNodeInfo field = observe().stream().filter(i -> i.editable() && !i.password())
            .map(Item::node).findFirst().orElse(null);
        if (field != null) { setText(field, query, done, true); return; }
        Item button = find("search", observe(), true);
        if (button == null) { done.accept(new Result(false, "I can't find a search box or Search button on this screen.")); return; }
        button.clickTarget().performAction(AccessibilityNodeInfo.ACTION_CLICK);
        log("Execution", "opened search via \"" + button.label() + "\"");
        ui.postDelayed(() -> {
            AccessibilityNodeInfo opened = inputField();
            if (opened == null || opened.isPassword()) done.accept(new Result(false, "I opened search, but I can't find the text box."));
            else setText(opened, query, done, true);
        }, 900);
    }

    private void scroll(boolean down, Consumer<Result> done) {
        int before = signature();
        boolean ok = scrollOnce(down);
        ui.postDelayed(() -> {
            if (!ok) done.accept(new Result(false, "There's nothing to scroll here."));
            else done.accept(new Result(true, signature() == before
                ? "I scrolled, but nothing moved. You may be at the " + (down ? "end." : "top.")
                : "Scrolled " + (down ? "down." : "up.")));
        }, 700);
    }

    private boolean scrollOnce(boolean down) {
        AccessibilityNodeInfo target = largestScrollable(appRoot(), null);
        if (target != null && target.performAction(down ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) return true;
        DisplayMetrics m = getResources().getDisplayMetrics();
        float x = m.widthPixels / 2f, top = m.heightPixels * 0.25f, bottom = m.heightPixels * 0.6f;
        return down ? gesture(x, bottom, x, top, 350) : gesture(x, top, x, bottom, 350);
    }

    private AccessibilityNodeInfo largestScrollable(AccessibilityNodeInfo node, AccessibilityNodeInfo best) {
        if (node == null) return best;
        if (node.isScrollable() && node.isVisibleToUser()) {
            Rect a = new Rect(), b = new Rect();
            node.getBoundsInScreen(a);
            if (best != null) best.getBoundsInScreen(b);
            if (best == null || a.width() * a.height() > b.width() * b.height()) best = node;
        }
        for (int i = 0; i < node.getChildCount(); i++) best = largestScrollable(node.getChild(i), best);
        return best;
    }

    private boolean tapAt(Rect b) { return gesture(b.centerX(), b.centerY(), b.centerX(), b.centerY(), 60); }

    private boolean gesture(float x1, float y1, float x2, float y2, long duration) {
        Path path = new Path();
        path.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) path.lineTo(x2, y2);
        return dispatchGesture(new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build(), null, null);
    }

    // ---------------------------------------------------------------- highlight

    private void drawHighlight(Item item) {
        clearHighlight();
        Rect b = item.bounds();
        View view = new View(themed);
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(0x22ffcc79);
        outline.setStroke(dp(4), AMBER);
        outline.setCornerRadius(dp(12));
        view.setBackground(outline);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int pad = dp(6);
        WindowManager.LayoutParams p = overlay(b.width() + 2 * pad, b.height() + 2 * pad,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = b.left - pad;
        p.y = b.top - pad;
        panelAtTop = b.centerY() > getResources().getDisplayMetrics().heightPixels / 2;
        windows.addView(view, p);
        highlight = view;
        ui.postDelayed(clearHighlight, 8000);
    }

    private void clearHighlight() {
        ui.removeCallbacks(clearHighlight);
        removeView(highlight);
        highlight = null;
    }

    // ---------------------------------------------------------------- voice

    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus("To talk to me, open DigitalDost and choose Allow microphone and contacts. You can type instead.");
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Voice input isn't available on this phone. You can type instead.");
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onResults(Bundle results) {
                    ArrayList<String> heard = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (heard != null && !heard.isEmpty()) submit(heard.get(0));
                    else setStatus("I didn't catch that. Try again or type it.");
                }
                @Override public void onError(int error) { setStatus("I didn't catch that. Try again or type it."); }
                @Override public void onReadyForSpeech(Bundle params) { }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float rmsdB) { }
                @Override public void onBufferReceived(byte[] buffer) { }
                @Override public void onEndOfSpeech() { }
                @Override public void onPartialResults(Bundle partialResults) { }
                @Override public void onEvent(int eventType, Bundle params) { }
            });
        }
        if (voice != null) voice.stop();
        status = "Listening...";
        renderPanel();
        recognizer.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName()));
    }

    // ---------------------------------------------------------------- trace

    private void log(String agent, String message) {
        String line = agent + " | " + message;
        Log.d(TAG, line);
        if (trace.size() >= 60) trace.remove(0);
        trace.add(line);
    }
}
