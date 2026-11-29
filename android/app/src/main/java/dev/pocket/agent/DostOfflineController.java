package dev.pocket.agent;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import com.artemis.helper.ArtemisAccessibilityService;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Offline system-wide Dost execution engine ported from commit fb6d47c (DostService)
 * and adapted to run cleanly over DigitalDost's existing ArtemisAccessibilityService
 * while rendering inside PockoBots' obsidian Floating Pill and main companion UI.
 *
 * Works 100% offline with zero external model keys: opens apps, opens the dialer for
 * contacts/numbers, navigates Back/Home/Recents/Notifications, scrolls, reads screens,
 * outlines controls, types text, searches, and taps safe buttons — always pausing for
 * approval and never pressing sensitive irreversible buttons (Send/Pay/Delete/Call/Confirm).
 */
public final class DostOfflineController {
    private static final String TAG = "DigitalDostOffline";
    private static volatile DostOfflineController instance;

    public interface Listener {
        void onOfflineStateChanged();
    }

    private static final class Item {
        final AccessibilityNodeInfo node;
        final String label;
        final AccessibilityNodeInfo clickTarget;
        final boolean editable;
        final boolean password;
        final Rect bounds;

        Item(AccessibilityNodeInfo node, String label, AccessibilityNodeInfo clickTarget,
             boolean editable, boolean password, Rect bounds) {
            this.node = node;
            this.label = label;
            this.clickTarget = clickTarget;
            this.editable = editable;
            this.password = password;
            this.bounds = bounds;
        }
    }

    private static final class Result {
        final boolean ok;
        final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    private final Context appContext;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final List<String> trace = new ArrayList<>();
    private DostHighlightOverlay highlightOverlay;

    private List<DostCommands.Step> plan = Collections.emptyList();
    private String plannedPackage = "";
    private boolean running = false;
    private boolean active = false;
    private boolean panelAtTop = false;
    private int generation = 0;
    private DostAiAgent aiAgent;
    private List<Item> lastAiItems = Collections.emptyList();
    private String status = "Offline Dost ready. Say or type a command like \"YouTube kholo\", \"call Ammi\", \"screen parho\", or \"tap Settings\".";

    private DostOfflineController(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static DostOfflineController get(Context context) {
        if (instance == null) {
            synchronized (DostOfflineController.class) {
                if (instance == null) instance = new DostOfflineController(context);
            }
        }
        return instance;
    }

    public void attachHighlight(DostHighlightOverlay overlay) {
        this.highlightOverlay = overlay;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyChanged() {
        ui.post(() -> {
            for (Listener l : listeners) {
                try { l.onOfflineStateChanged(); } catch (Exception ignored) {}
            }
        });
    }

    public boolean isActive() { return active; }
    public boolean isRunning() { return running; }
    public boolean isPanelAtTop() { return panelAtTop; }
    public String getStatus() { return status; }
    public List<DostCommands.Step> getPlan() { return plan; }
    public List<String> getTrace() { synchronized (trace) { return new ArrayList<>(trace); } }

    public boolean canHandleOffline(String request) {
        if (request == null || request.trim().isEmpty()) return false;
        DostCommands.Parse parsed = DostCommands.parse(request);
        return !parsed.steps().isEmpty();
    }

    // ---------------------------------------------------------------- orchestrator

    public void submit(String request) {
        active = true;
        panelAtTop = false;
        clearHighlight();
        DostCommands.Parse parsed = DostCommands.parse(request);
        if (parsed.steps().isEmpty()) {
            log("Intent", "asked clarifying question");
            setStatus(parsed.question(), true);
            return;
        }
        StringBuilder desc = new StringBuilder();
        for (int i = 0; i < parsed.steps().size(); i++) {
            if (i > 0) desc.append("; ");
            desc.append(parsed.steps().get(i).describe());
        }
        log("Intent", desc.toString());

        for (DostCommands.Step s : parsed.steps()) {
            if (s.kind() == DostCommands.Kind.STOP) {
                stop();
                return;
            }
        }

        boolean allReadOnly = true;
        boolean needsApproval = DostCommands.sensitive(request);
        for (DostCommands.Step s : parsed.steps()) {
            if (!s.readOnly()) allReadOnly = false;
            if (requiresApproval(s)) needsApproval = true;
        }
        if (allReadOnly) {
            plan = Collections.emptyList();
            DostCommands.Step step = parsed.steps().get(0);
            execute(step, r -> {
                log("Verification", step.kind() + (r.ok ? " done" : " not found"));
                setStatus(r.message, true);
            });
            return;
        }

        if (!needsApproval) {
            ensureFloatingMascot();
            log("Execution", "running " + parsed.steps().size() + " safe step(s) directly");
            runSteps(parsed.steps(), "auto-executed");
            return;
        }

        ensureFloatingMascot();
        plan = parsed.steps();
        plannedPackage = currentPackage();
        log("Execution", "awaiting approval for " + plan.size() + " sensitive step(s) on " + plannedPackage);
        setStatus("Shall I do this? Choose Do it, Show me, or Cancel.", true);
    }

    private static boolean requiresApproval(DostCommands.Step step) {
        if (step == null) return false;
        if (step.kind() == DostCommands.Kind.CALL) return true;
        return DostCommands.sensitive(step.target());
    }

    public void runPlan() {
        if (plan.isEmpty()) return;
        if (plan.get(0).needsCurrentScreen() && !plannedPackage.equals(currentPackage())) {
            plan = Collections.emptyList();
            log("Execution", "approval cleared: screen changed");
            setStatus("The screen changed before I started, so I cancelled that. Please ask again.", true);
            return;
        }
        runSteps(plan, "approved");
    }

    private void runSteps(List<DostCommands.Step> stepsToRun, String reason) {
        final List<DostCommands.Step> steps = new ArrayList<>(stepsToRun);
        plan = Collections.emptyList();
        running = true;
        final int gen = ++generation;
        log("Execution", reason);
        status = "Starting…";
        notifyChanged();
        ui.postDelayed(() -> runStep(steps, 0, gen, new ArrayList<>()), 120);
    }

    private void runStep(List<DostCommands.Step> steps, int index, int gen, List<String> done) {
        if (gen != generation) return;
        if (index >= steps.size()) {
            running = false;
            setStatus(joinSpaces(done), true);
            return;
        }
        DostCommands.Step step = steps.get(index);
        status = "Step " + (index + 1) + " of " + steps.size() + ": " + step.describe() + "…";
        notifyChanged();
        execute(step, result -> {
            if (gen != generation) return;
            log("Verification", step.describe() + ": " + (result.ok ? "passed" : "stopped"));
            done.add(result.message);
            if (!result.ok) {
                running = false;
                log("Recovery", "plan halted at step " + (index + 1));
                setStatus(joinSpaces(done), true);
                return;
            }
            ui.postDelayed(() -> runStep(steps, index + 1, gen, done), 700);
        });
    }

    public void cancelPlan() {
        plan = Collections.emptyList();
        log("Execution", "approval cleared: declined");
        setStatus("Okay, I won't do that. Nothing was changed.", true);
    }

    public void stop() {
        generation++;
        running = false;
        if (aiAgent != null) aiAgent.cancel();
        plan = Collections.emptyList();
        ui.removeCallbacksAndMessages(null);
        clearHighlight();
        DostSpeech.stop();
        log("Execution", "stopped; any approval cleared");
        setStatus("Stopped. I won't do anything else.", true);
    }

    public void clearSession() {
        generation++;
        running = false;
        if (aiAgent != null) aiAgent.cancel();
        active = false;
        plan = Collections.emptyList();
        panelAtTop = false;
        clearHighlight();
        notifyChanged();
    }

    public void submitWithAi(String request) {
        if (request == null || request.trim().isEmpty()) return;
        generation++;
        final int gen = generation;
        if (aiAgent != null) aiAgent.cancel();
        active = true;
        running = true;
        plan = Collections.emptyList();
        panelAtTop = false;
        clearHighlight();
        log("AI", "starting native AI agent for: " + request.trim());
        ensureFloatingMascot();
        aiAgent = new DostAiAgent(this);
        aiAgent.run(appContext, request.trim(), gen);
    }

    private void ensureFloatingMascot() {
        try {
            if (!android.provider.Settings.canDrawOverlays(appContext)) return;
            if (MobileOverlayService.isShowing()) return;
            Intent intent = new Intent(appContext, MobileOverlayService.class);
            intent.putExtra("expand", false);
            appContext.startForegroundService(intent);
        } catch (Exception e) {
            Log.w(TAG, "Could not auto-start floating mascot", e);
        }
    }

    boolean isGeneration(int gen) {
        return generation == gen;
    }

    void updateAiStatus(int gen, String message, boolean speakAloud) {
        ui.post(() -> {
            if (generation != gen) return;
            setStatus(message, speakAloud);
        });
    }

    void finishAi(int gen, String message) {
        ui.post(() -> {
            if (generation != gen) return;
            running = false;
            setStatus(message, true);
        });
    }

    String installedAppsSummary() {
        PackageManager pm = appContext.getPackageManager();
        List<ResolveInfo> apps = pm.queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        StringBuilder sb = new StringBuilder();
        int count = Math.min(apps.size(), 40);
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(", ");
            sb.append(apps.get(i).loadLabel(pm));
        }
        return sb.toString();
    }

    String observeScreenForAi() {
        final String[] out = { "" };
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        ui.post(() -> {
            try {
                if (a11y() == null) {
                    out[0] = "(Accessibility service not enabled — can still open apps, dial, or answer questions.)";
                } else {
                    String pkg = currentPackage();
                    List<Item> items = observe();
                    lastAiItems = items;
                    StringBuilder sb = new StringBuilder();
                    sb.append("Active package: ").append(pkg).append("\n");
                    int limit = Math.min(items.size(), 80);
                    for (int i = 0; i < limit; i++) {
                        Item it = items.get(i);
                        sb.append("[").append(i).append("] ").append(it.label);
                        if (it.editable) sb.append(" (editable)");
                        else if (it.clickTarget != null) sb.append(" (clickable)");
                        sb.append("\n");
                    }
                    if (items.isEmpty()) sb.append("(No readable elements on screen)\n");
                    out[0] = sb.toString();
                }
            } finally {
                latch.countDown();
            }
        });
        try { latch.await(4, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return out[0];
    }

    String executeAiActionBlocking(int gen, org.json.JSONObject cmd) {
        final String[] out = { "Timed out." };
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final String action = cmd.optString("action", "").trim().toLowerCase(Locale.ROOT);
        ui.post(() -> {
            if (generation != gen) { out[0] = "Cancelled."; latch.countDown(); return; }
            Consumer<Result> cb = r -> {
                out[0] = (r.ok ? "OK: " : "FAILED: ") + r.message;
                latch.countDown();
            };
            switch (action) {
                case "open_app":
                    openApp(cmd.optString("app", ""), cb);
                    break;
                case "dial":
                    call(cmd.optString("target", ""), cb);
                    break;
                case "tap_index": {
                    int idx = cmd.optInt("index", -1);
                    List<Item> items = lastAiItems;
                    if (idx < 0 || idx >= items.size()) {
                        cb.accept(new Result(false, "Invalid element index " + idx));
                    } else {
                        Item match = items.get(idx);
                        if (DostCommands.sensitive(match.label)) {
                            cb.accept(new Result(false, "Blocked sensitive button \"" + match.label + "\" — ask user to tap it."));
                        } else {
                            drawHighlight(match.bounds);
                            boolean ok = (match.clickTarget != null && match.clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                                || tapAt(match.bounds);
                            ui.postDelayed(() -> {
                                clearHighlight();
                                cb.accept(new Result(ok, ok ? "Tapped \"" + match.label + "\"." : "Could not tap \"" + match.label + "\"."));
                            }, 500);
                        }
                    }
                    break;
                }
                case "tap_text":
                    tap(cmd.optString("text", ""), 0, cb);
                    break;
                case "type_text": {
                    String txt = cmd.optString("text", "");
                    if (cmd.optBoolean("submit", false)) search(txt, cb);
                    else type(txt, cb);
                    break;
                }
                case "scroll":
                    scroll(!"up".equalsIgnoreCase(cmd.optString("direction", "down")), cb);
                    break;
                case "press_key": {
                    String k = cmd.optString("key", "back").toLowerCase(Locale.ROOT);
                    if ("home".equals(k)) global(AccessibilityService.GLOBAL_ACTION_HOME, "Went home.", cb);
                    else if ("recents".equals(k)) global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Opened recents.", cb);
                    else if ("notifications".equals(k)) global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications.", cb);
                    else global(AccessibilityService.GLOBAL_ACTION_BACK, "Went back.", cb);
                    break;
                }
                case "wait": {
                    long ms = Math.max(200, Math.min(4000, cmd.optLong("ms", 1000)));
                    ui.postDelayed(() -> cb.accept(new Result(true, "Waited " + ms + "ms.")), ms);
                    break;
                }
                default:
                    cb.accept(new Result(false, "Unknown action: " + action));
            }
        });
        try { latch.await(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return out[0];
    }

    /** Guidance mode for the first pending step: explain & highlight without acting. */
    public void showMe() {
        if (plan.isEmpty()) return;
        DostCommands.Step step = plan.get(0);
        log("Guidance", "show me: " + step.describe());
        String suffix = " Or choose Do it and I'll do it for you.";
        switch (step.kind()) {
            case TAP:
                show(step.target(), r -> setStatus(r.message + (r.ok ? suffix : ""), true));
                break;
            case SEARCH:
                show("search", r -> setStatus((r.ok
                    ? r.message + " Tap it, type " + step.target() + ", then press Search."
                    : r.message) + (r.ok ? suffix : ""), true));
                break;
            case OPEN_APP:
                setStatus("Go to your home screen, find the " + step.target() + " icon and tap it." + suffix, true);
                break;
            case CALL:
                setStatus("Open the Phone app, find " + step.target() + " and press Call." + suffix, true);
                break;
            case BACK:
                setStatus("Press the Back button, or swipe in from the left or right edge of the screen." + suffix, true);
                break;
            case HOME:
                setStatus("Press the Home button, or swipe up from the bottom of the screen." + suffix, true);
                break;
            case RECENTS:
                setStatus("Swipe up from the bottom and hold, or press the square Recents button." + suffix, true);
                break;
            case NOTIFICATIONS:
            case QUICK_SETTINGS:
                setStatus("Swipe down from the top of the screen." + suffix, true);
                break;
            case SCROLL_DOWN:
                setStatus("Put your finger in the middle of the screen and slide it up." + suffix, true);
                break;
            case SCROLL_UP:
                setStatus("Put your finger in the middle of the screen and slide it down." + suffix, true);
                break;
            case TYPE:
                setStatus("Tap the text box, then type: " + step.target() + "." + suffix, true);
                break;
            default:
                setStatus(step.describe() + "." + suffix, true);
                break;
        }
    }

    private void setStatus(String message, boolean speakAloud) {
        status = message;
        notifyChanged();
        if (speakAloud) DostSpeech.speak(appContext, message, false);
    }

    // ---------------------------------------------------------------- Screen Understanding (over ArtemisAccessibilityService)

    private ArtemisAccessibilityService a11y() {
        return ArtemisAccessibilityService.getInstance();
    }

    private AccessibilityNodeInfo appRoot() {
        ArtemisAccessibilityService svc = a11y();
        if (svc == null) return null;
        try {
            List<AccessibilityWindowInfo> windows = svc.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo window : windows) {
                    if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        && (Build.VERSION.SDK_INT < 26 || !window.isInPictureInPictureMode())) {
                        AccessibilityNodeInfo root = window.getRoot();
                        if (root != null) return root;
                    }
                }
            }
        } catch (RuntimeException ignored) {}
        AccessibilityNodeInfo activeWin = svc.getRootInActiveWindow();
        if (activeWin != null && appContext.getPackageName().contentEquals(activeWin.getPackageName())) {
            return activeWin;
        }
        return activeWin;
    }

    private String permissionPrompt() {
        ArtemisAccessibilityService svc = a11y();
        if (svc == null) return null;
        try {
            for (AccessibilityWindowInfo window : svc.getWindows()) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = window.getRoot();
                CharSequence title = window.getTitle();
                boolean permission = root != null && root.getPackageName() != null
                    && root.getPackageName().toString().contains("permissioncontroller");
                boolean unreadable = root == null && title != null && title.toString().startsWith("Allow ");
                if (!permission && !unreadable) continue;
                return title != null && title.length() > 0 ? title.toString() : "Allow permission?";
            }
        } catch (RuntimeException ignored) {}
        return null;
    }

    private Set<String> visiblePackages() {
        Set<String> packages = new HashSet<>();
        ArtemisAccessibilityService svc = a11y();
        if (svc == null) return packages;
        try {
            for (AccessibilityWindowInfo window : svc.getWindows()) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && root.getPackageName() != null) packages.add(root.getPackageName().toString());
            }
        } catch (RuntimeException ignored) {}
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
            String lbl = label(node);
            if (!lbl.isEmpty() || node.isEditable()) {
                Rect bounds = new Rect();
                node.getBoundsInScreen(bounds);
                items.add(new Item(node, lbl, clickable, node.isEditable(), node.isPassword(), bounds));
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) collect(node.getChild(i), clickable, items, depth + 1);
    }

    private static String label(AccessibilityNodeInfo node) {
        if (node.isPassword()) return "Password box";
        CharSequence hint = Build.VERSION.SDK_INT >= 26 ? node.getHintText() : null;
        for (CharSequence value : new CharSequence[]{node.getText(), node.getContentDescription(), hint}) {
            if (value != null && value.toString().trim().length() > 0) return value.toString().trim();
        }
        return "";
    }

    private int signature() {
        StringBuilder b = new StringBuilder(currentPackage());
        for (Item item : observe()) b.append('|').append(item.label).append(item.bounds.top);
        return b.toString().hashCode();
    }

    private Item find(String wanted, List<Item> items, boolean clickableOnly) {
        List<Item> pool = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (Item i : items) {
            if (!i.password && !i.label.isEmpty() && (!clickableOnly || i.clickTarget != null)) {
                pool.add(i);
                labels.add(i.label);
            }
        }
        int idx = DostCommands.best(wanted, labels);
        return idx < 0 ? null : pool.get(idx);
    }

    private String notFound(String wanted, List<Item> items) {
        List<String> clickableLabels = new ArrayList<>();
        for (Item i : items) if (i.clickTarget != null && !i.password) clickableLabels.add(i.label);
        List<String> seen = DostCommands.suggestions(wanted, clickableLabels, 4);
        return "I can't see \"" + wanted + "\" on this screen."
            + (seen.isEmpty() ? "" : " I can see: " + String.join(", ", seen) + ".")
            + " Try scrolling, or say the exact words on the button.";
    }

    private String readScreen() {
        if (a11y() == null) return "Enable DigitalDost Screen Guide in Settings > Permissions first so Dost can read screens.";
        List<String> lines = new ArrayList<>();
        for (Item item : observe()) {
            String line = item.label.length() > 120 ? item.label.substring(0, 120) + "…" : item.label;
            if (line.isEmpty()) continue;
            String key = line.toLowerCase(Locale.ROOT);
            boolean duplicate = false;
            for (String existing : lines) if (existing.toLowerCase(Locale.ROOT).contains(key)) { duplicate = true; break; }
            if (duplicate) continue;
            lines.removeIf(l -> key.contains(l.toLowerCase(Locale.ROOT)));
            lines.add(line);
            if (lines.size() >= 15) break;
        }
        if (lines.isEmpty()) return "I can't read anything on this screen.";
        return "On " + appName(currentPackage()) + ": " + String.join(". ", lines) + ".";
    }

    private String appName(String pkg) {
        try {
            PackageManager pm = appContext.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return "this screen";
        }
    }

    private static String where(Rect b, DisplayMetrics m) {
        String vertical = b.centerY() < m.heightPixels / 3 ? "near the top"
            : b.centerY() > m.heightPixels * 2 / 3 ? "near the bottom" : "in the middle";
        String horizontal = b.centerX() < m.widthPixels / 3 ? " on the left"
            : b.centerX() > m.widthPixels * 2 / 3 ? " on the right" : "";
        return vertical + horizontal;
    }

    // ---------------------------------------------------------------- Execution

    private void execute(DostCommands.Step step, Consumer<Result> done) {
        switch (step.kind()) {
            case OPEN_APP: openApp(step.target(), done); break;
            case CALL: call(step.target(), done); break;
            case BACK: global(AccessibilityService.GLOBAL_ACTION_BACK, "Went back.", done); break;
            case HOME: global(AccessibilityService.GLOBAL_ACTION_HOME, "Opened the home screen.", done); break;
            case RECENTS: global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Showing recent apps.", done); break;
            case NOTIFICATIONS: global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications.", done); break;
            case QUICK_SETTINGS: global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Opened quick settings.", done); break;
            case SCROLL_DOWN: scroll(true, done); break;
            case SCROLL_UP: scroll(false, done); break;
            case TAP: tap(step.target(), 0, done); break;
            case TYPE: type(step.target(), done); break;
            case SEARCH: search(step.target(), done); break;
            case READ_SCREEN: done.accept(new Result(true, readScreen())); break;
            case SHOW: show(step.target(), done); break;
            case HELP: done.accept(new Result(true, DostCommands.HELP_TEXT)); break;
            case STOP: stop(); break;
        }
    }

    private void global(int action, String message, Consumer<Result> done) {
        ArtemisAccessibilityService svc = a11y();
        if (svc == null) { done.accept(new Result(false, "Enable DigitalDost Screen Guide in Settings > Permissions first.")); return; }
        int before = signature();
        boolean ok = svc.performGlobalAction(action);
        ui.postDelayed(() -> {
            if (!ok) done.accept(new Result(false, "Android didn't allow that action."));
            else if (signature() == before) done.accept(new Result(true, action == AccessibilityService.GLOBAL_ACTION_BACK
                ? "I pressed Back, but the screen didn't change. You may already be at the start of this app."
                : message.replace(".", "") + " was requested, but the screen didn't change."));
            else done.accept(new Result(true, message));
        }, 700);
    }

    private void openApp(String name, Consumer<Result> done) {
        PackageManager pm = appContext.getPackageManager();
        List<ResolveInfo> apps = pm.queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        List<String> labels = new ArrayList<>();
        for (ResolveInfo a : apps) labels.add(a.loadLabel(pm).toString());
        int index = DostCommands.best(name, labels);
        if (index < 0) {
            List<String> close = DostCommands.suggestions(name, labels, 3);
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
            appContext.startActivity(launch);
        } catch (RuntimeException e) {
            done.accept(new Result(false, "Android wouldn't open " + label + "."));
            return;
        }
        log("Execution", "launched " + pkg);
        if (a11y() == null) {
            ui.postDelayed(() -> done.accept(new Result(true, "Opened " + label + ".")), 700);
            return;
        }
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
        boolean contactsAllowed = appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        String[] contact = digits.length() >= 3 ? new String[]{who, digits} : contactsAllowed ? lookup(who) : null;
        panelAtTop = true;
        Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse(contact == null ? "tel:" : "tel:" + Uri.encode(contact[1])))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            appContext.startActivity(dial);
        } catch (RuntimeException e) {
            done.accept(new Result(false, "There's no phone app I can open."));
            return;
        }
        String message = contact != null
            ? "I opened the dialer for " + contact[0] + ". Press the Call button yourself when you're ready."
            : contactsAllowed ? "I couldn't find \"" + who + "\" in your contacts, so I opened the dialer for you to type the number."
            : "I opened the dialer. To call people by name, open DigitalDost > Settings > Permissions and allow Contacts.";
        ui.postDelayed(() -> done.accept(new Result(true, message)), 800);
    }

    private String[] lookup(String name) {
        String[] projection = {ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER};
        try (Cursor c = appContext.getContentResolver().query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
            new String[]{"%" + name + "%"}, null)) {
            if (c != null && c.moveToFirst()) return new String[]{c.getString(0), c.getString(1)};
        } catch (RuntimeException ignored) {}
        return null;
    }

    private void tap(String wanted, int attempt, Consumer<Result> done) {
        if (a11y() == null) { done.accept(new Result(false, "Enable DigitalDost Screen Guide in Settings > Permissions first.")); return; }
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
        if (DostCommands.sensitive(match.label)) {
            drawHighlight(match.bounds);
            done.accept(new Result(false, "\"" + match.label + "\" could send, pay, call, delete or confirm something, "
                + "so I've outlined it " + where(match.bounds, appContext.getResources().getDisplayMetrics())
                + ". Please press it yourself when you're ready."));
            return;
        }
        int before = signature();
        boolean ok = match.clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK) || tapAt(match.bounds);
        ui.postDelayed(() -> {
            if (!ok) done.accept(new Result(false, "I couldn't tap \"" + match.label + "\"."));
            else done.accept(new Result(true, "Tapped \"" + match.label + "\"."
                + (signature() == before ? " The screen didn't visibly change." : "")));
        }, 800);
    }

    private void show(String wanted, Consumer<Result> done) {
        if (a11y() == null) { done.accept(new Result(false, "Enable DigitalDost Screen Guide in Settings > Permissions first.")); return; }
        List<Item> items = observe();
        Item match = find(wanted, items, false);
        if (match == null) { done.accept(new Result(false, notFound(wanted, items))); return; }
        drawHighlight(match.bounds);
        match.node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
        done.accept(new Result(true, "I've outlined \"" + match.label + "\". It's "
            + where(match.bounds, appContext.getResources().getDisplayMetrics()) + "."));
    }

    private AccessibilityNodeInfo inputField() {
        AccessibilityNodeInfo root = appRoot();
        AccessibilityNodeInfo focused = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focused != null && focused.isEditable()) return focused;
        for (Item i : observe()) if (i.editable) return i.node;
        return null;
    }

    private void type(String value, Consumer<Result> done) {
        if (a11y() == null) { done.accept(new Result(false, "Enable DigitalDost Screen Guide in Settings > Permissions first.")); return; }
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
        if (a11y() == null) { done.accept(new Result(false, "Enable DigitalDost Screen Guide in Settings > Permissions first.")); return; }
        AccessibilityNodeInfo field = null;
        for (Item i : observe()) if (i.editable && !i.password) { field = i.node; break; }
        if (field != null) { setText(field, query, done, true); return; }
        Item button = find("search", observe(), true);
        if (button == null) { done.accept(new Result(false, "I can't find a search box or Search button on this screen.")); return; }
        button.clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        log("Execution", "opened search via \"" + button.label + "\"");
        ui.postDelayed(() -> {
            AccessibilityNodeInfo opened = inputField();
            if (opened == null || opened.isPassword()) done.accept(new Result(false, "I opened search, but I can't find the text box."));
            else setText(opened, query, done, true);
        }, 900);
    }

    private void scroll(boolean down, Consumer<Result> done) {
        if (a11y() == null) { done.accept(new Result(false, "Enable DigitalDost Screen Guide in Settings > Permissions first.")); return; }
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
        DisplayMetrics m = appContext.getResources().getDisplayMetrics();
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
        ArtemisAccessibilityService svc = a11y();
        if (svc == null) return false;
        Path path = new Path();
        path.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) path.lineTo(x2, y2);
        return svc.dispatchGesture(new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path, 0, duration)).build(), null, null);
    }

    private void drawHighlight(Rect rect) {
        if (rect == null) return;
        panelAtTop = rect.centerY() > appContext.getResources().getDisplayMetrics().heightPixels / 2;
        if (highlightOverlay != null) highlightOverlay.showRect(rect, false, true);
    }

    private void clearHighlight() {
        if (highlightOverlay != null) highlightOverlay.clear();
    }

    private void log(String agent, String message) {
        String line = "[" + agent + "] " + message;
        Log.d(TAG, line);
        synchronized (trace) {
            if (trace.size() >= 60) trace.remove(0);
            trace.add(line);
        }
    }

    private static String joinSpaces(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (s == null || s.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(" ");
            sb.append(s.trim());
        }
        return sb.toString();
    }
}
