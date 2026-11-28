package org.digitaldost;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import static org.digitaldost.Dost.Mode;

public final class MainActivity extends Activity {
    private static final int INK = 0xff16352f, PAPER = 0xfff8f5ec, GREEN = 0xff1d5548;
    private static final int MINT = 0xffe0f0db, WHITE = 0xffffffff, RUST = 0xff8a3327;
    private final Portal portal = new Portal(false);
    private final Dost dost = new Dost(portal);
    private LinearLayout root, column, panel;
    private ScrollView scroll;
    private TextView helpStatus;
    private boolean help, mascot = true, trace, conflict, speechReady;
    private String request = "", lastSpoken = "";
    private TextToSpeech voice;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        voice = new TextToSpeech(this, status -> speechReady = status == TextToSpeech.SUCCESS);
        SharedPreferences prefs = getSharedPreferences("dost", MODE_PRIVATE);
        dost.aloud = prefs.getBoolean("aloud", false);
        dost.larger = prefs.getBoolean("larger", false);
        trace = prefs.getBoolean("trace", false);
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        render();
    }

    private void renderEverywhere() {
        LinearLayout card = stack();
        card.setPadding(dp(16), dp(14), dp(16), dp(8));
        card.setBackground(surface(WHITE, 20));
        add(column, card);
        label(card, "Dost everywhere", 24, INK, true);
        DostService service = DostService.instance;
        if (service == null) {
            label(card, "Turn Dost on to get help in any app: open apps, call, go back or home, scroll, read the screen, "
                + "type and tap buttons. Dost works offline and never presses send, pay, delete, call or confirm for you.",
                17, INK, false);
            button(card, "Turn on Dost everywhere", true, this::explainEnable);
        } else if (service.bubbleVisible()) {
            label(card, "Dost is on. Tap the mascot on any screen, or use the accessibility button, to ask for help.",
                17, INK, false);
            button(card, "Open Dost help now", true, service::openPanel);
            button(card, "Hide floating mascot", false, () -> { service.hideBubble(); render(); });
        } else {
            label(card, "Dost is on, but the floating mascot is hidden.", 17, INK, false);
            button(card, "Show floating mascot", true, () -> { service.showBubble(); render(); });
            button(card, "Open Dost help now", false, service::openPanel);
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            button(card, "Allow microphone and contacts", false, () -> requestPermissions(new String[]{
                android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.READ_CONTACTS}, 2));
        }
    }

    private void explainEnable() {
        new AlertDialog.Builder(this).setTitle("Turn on Dost everywhere")
            .setMessage("On the next screen choose DigitalDost (it may be under Downloaded apps or Installed apps) and "
                + "switch it on. Dost reads the current screen only to help you, keeps everything on this phone, "
                + "never reads password boxes, and leaves sending, paying, deleting, calling and confirming to you.")
            .setPositiveButton("Open settings", (d, w) -> startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)))
            .setNegativeButton("Not now", null).show();
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private LinearLayout stack() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void add(LinearLayout parent, View view) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = dp(8);
        parent.addView(view, size);
    }

    private TextView label(LinearLayout parent, String value, int size, int color, boolean heading) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size + (dost.larger ? 4 : 0));
        text.setTextColor(color);
        text.setLineSpacing(dp(3), 1);
        if (heading) {
            text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
        }
        add(parent, text);
        return text;
    }

    private Button button(LinearLayout parent, String value, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(value);
        button.setTextSize(dost.larger ? 22 : 18);
        button.setTextColor(primary ? WHITE : INK);
        button.setBackground(surface(primary ? GREEN : MINT, 16));
        button.setMinHeight(dp(56));
        button.setPadding(dp(14), dp(10), dp(14), dp(10));
        button.setOnClickListener(view -> action.run());
        add(parent, button);
        return button;
    }

    private EditText field(LinearLayout parent, String title, String value, int type) {
        TextView caption = label(parent, title, 17, INK, false);
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        caption.setLabelFor(field.getId());
        field.setText(value);
        field.setTextColor(INK);
        field.setTextSize(dost.larger ? 22 : 18);
        field.setInputType(type);
        field.setMinHeight(dp(56));
        add(parent, field);
        return field;
    }

    private void watch(EditText edit, java.util.function.Consumer<String> update) {
        edit.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { update.accept(s.toString()); }
            public void afterTextChanged(Editable s) {}
        });
    }

    private void render() {
        root = stack();
        root.setBackgroundColor(PAPER);
        root.setFocusableInTouchMode(true);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        column = stack();
        column.setPadding(dp(20), dp(20), dp(20), dp(12));
        scroll.addView(column);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.requestApplyInsets();
        root.requestFocus();

        LinearLayout banner = stack();
        banner.setPadding(dp(20), dp(18), dp(20), dp(12));
        banner.setBackground(surface(GREEN, 24));
        label(banner, "DigitalDost", 32, WHITE, true);
        label(banner, "Digital independence for everyone", 17, WHITE, false);
        label(banner, "Demo Mode  /  Simulated appointment portal", 16, WHITE, false);
        add(column, banner);
        helpStatus = null;
        renderEverywhere();
        label(column, "Practice: simulated booking", 20, INK, true);
        if (help) showHelp();
        renderPortal();
        button(column, "Demo settings", false, this::settings);
        if (trace) {
            label(column, "Developer trace", 22, INK, true);
            for (String event : dost.trace) label(column, event, 14, INK, false);
        }
        LinearLayout dock = stack();
        dock.setPadding(dp(20), dp(4), dp(20), dp(4));
        if (mascot && !help) {
            Button summon = button(dock, "Ask Dost", true, this::openHelp);
            summon.setCompoundDrawables(new MascotDrawable(dp(34)), null, null, null);
            summon.setCompoundDrawablePadding(dp(12));
        } else {
            button(dock, help ? "Close help" : "Open help", true, () -> {
                if (help) closeHelp(); else openHelp();
            });
        }
        root.addView(dock);
    }

    private void closeHelp() {
        help = false;
        if (dost.pending != null) dost.mode(Mode.SHOW);
        silence();
        render();
    }

    private void openHelp() {
        help = true;
        render();
        readCurrent(false);
    }

    private void showHelp() {
        panel = stack();
        panel.setPadding(dp(16), dp(14), dp(16), dp(8));
        panel.setBackground(surface(WHITE, 20));
        add(column, panel);
        label(panel, "Dost assistance", 24, INK, true);
        if (!dost.active || dost.goal == null || dost.repair.needsPreference()) {
            EditText input = field(panel, "What would you like to do?", request, 1);
            watch(input, value -> request = value);
            button(panel, "Ask", true, () -> submit(input.getText().toString()));
            button(panel, "Speak request", false, this::startVoice);
            if (!dost.active) button(panel, "Use example request", false,
                () -> submit("Mujhe next week subah ki appointment chahiye."));
        }
        String instruction = instruction();
        if (dost.active) {
            helpStatus = label(panel, instruction, 18, INK, false);
            helpStatus.setVisibility(instruction.isEmpty() ? View.GONE : View.VISIBLE);
            helpStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        if (dost.pending != null) {
            Dost.Proposal offered = dost.pending;
            label(panel, "Allow Dost to select " + offered.label() + "?", 18, INK, true);
            button(panel, "Approve selection", true, () -> refresh(() -> dost.approve(offered)));
            button(panel, "Decline", false, () -> refresh(dost::decline));
        }
        if (dost.active) {
            button(panel, "Show me", false, () -> refresh(() -> dost.mode(Mode.SHOW)));
            if (dost.step.canSelect()) button(panel, "Do this step", false, () -> refresh(() -> dost.mode(Mode.DO)));
            button(panel, "Let me try", false, () -> refresh(() -> dost.mode(Mode.TRY)));
            button(panel, "Repeat", false, () -> readCurrent(true));
            button(panel, "Stop", false, () -> {
                dost.stop();
                silence();
                render();
                column.announceForAccessibility("Assistance stopped.");
            });
        }
    }

    private String instruction() {
        if (!dost.active) return "";
        if (dost.repair.needsPreference()) return dost.repair.message();
        String guidance = dost.mode == Mode.TRY && dost.goal != null ? "" : dost.step.message();
        if (dost.latest != null && dost.latest.verified() && dost.screen.page() == Portal.Page.SLOTS) {
            guidance = dost.latest.message() + " " + guidance;
        }
        if (!dost.oneStep && dost.mode != Mode.TRY && dost.screen.page() == Portal.Page.DETAILS) {
            guidance += " On the next screen you can review your details before confirming.";
        }
        return (dost.repair.message() + " " + guidance).trim();
    }

    private void renderPortal() {
        Portal.Screen screen = portal.observe();
        label(column, switch (screen.page()) {
            case SLOTS -> "Choose an appointment";
            case DETAILS -> "Your details";
            case REVIEW -> "Review your appointment";
            case CONFIRMED -> "Booking confirmed";
        }, 25, INK, true);
        if (!screen.error().isEmpty()) {
            TextView error = label(column, screen.error(), 18, RUST, false);
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        }
        if (screen.page() == Portal.Page.SLOTS) {
            if (screen.selected() != null) label(column, "Selected: " + screen.selected().label(), 17, INK, false);
            if (!screen.name().isEmpty()) label(column, "Details saved for this booking.", 17, INK, false);
        } else if (screen.page() == Portal.Page.DETAILS) {
            label(column, "Use sample details for this simulated booking.", 17, INK, false);
            EditText name = field(column, screen.label("name"), screen.name(), 1);
            EditText phone = field(column, screen.label("phone"), screen.phone(), 3);
            watch(name, value -> updateDetails(value, phone.getText().toString()));
            watch(phone, value -> updateDetails(name.getText().toString(), value));
            highlight(name, "name");
            highlight(phone, "phone");
        } else {
            label(column, screen.selected().label(), 20, INK, false);
            label(column, screen.name() + "\n" + screen.phone(), 18, INK, false);
            if (screen.page() == Portal.Page.CONFIRMED) {
                label(column, "Demo reference " + screen.reference(), 20, INK, true);
            }
        }
        for (Portal.Control control : screen.controls()) {
            String id = control.id();
            if (id.equals("name") || id.equals("phone")) continue;
            Button target = button(column, control.label(),
                id.equals("confirm") || id.equals("details") || id.equals("review"),
                () -> refresh(() -> { portal.tap(id); dost.latest = null; dost.update(); }));
            highlight(target, id);
        }
        if (screen.page() != Portal.Page.CONFIRMED) button(column, "Cancel booking", false, this::cancel);
        else button(column, "Start another demo", false, this::chooseRun);
    }

    private void updateDetails(String name, String phone) {
        portal.edit(name, phone);
        dost.update();
        if (helpStatus != null) {
            String message = instruction();
            if (!message.contentEquals(helpStatus.getText())) {
                helpStatus.setText(message);
                helpStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
    }

    private void highlight(View view, String id) {
        if (!dost.active || dost.mode == Mode.TRY || !id.equals(dost.step.target())) return;
        GradientDrawable outline = surface(MINT, 16);
        outline.setStroke(dp(3), GREEN);
        view.setBackground(outline);
        if (view instanceof Button) ((Button) view).setTextColor(INK);
    }

    private void submit(String value) {
        request = value;
        refresh(() -> dost.request(value));
    }

    private void refresh(Runnable action) {
        action.run();
        render();
        readCurrent(false);
    }

    private void readCurrent(boolean force) {
        String message = instruction();
        if (dost.pending != null) message += " Allow Dost to select " + dost.pending.label() + "?";
        message = message.trim();
        if (message.isEmpty()) message = "Choose Show me or ask Dost for help.";
        if (force || (dost.aloud && !message.equals(lastSpoken))) {
            if (speechReady) {
                android.speech.tts.Voice offline = voice.getVoices() == null ? null : voice.getVoices().stream()
                    .filter(v -> !v.isNetworkConnectionRequired() && v.getLocale().getLanguage().equals("en"))
                    .findFirst().orElse(null);
                if (offline != null && voice.setVoice(offline) == TextToSpeech.SUCCESS) {
                    voice.speak(message, TextToSpeech.QUEUE_FLUSH, null, "dost");
                    lastSpoken = message;
                    return;
                }
            }
            if (force) column.announceForAccessibility(message);
        }
    }

    private void silence() {
        lastSpoken = "";
        if (voice != null) voice.stop();
    }

    private void startVoice() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask Dost for appointment help");
        try {
            startActivityForResult(intent, 1);
        } catch (ActivityNotFoundException unavailable) {
            new AlertDialog.Builder(this).setMessage("Voice input is unavailable. You can type your request.")
                .setPositiveButton("OK", null).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int result, Intent data) {
        super.onActivityResult(requestCode, result, data);
        if (requestCode == 1 && result == RESULT_OK && data != null) {
            ArrayList<String> values = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (values != null && !values.isEmpty()) submit(values.get(0));
        }
    }

    private void settings() {
        String[] options = {"Read aloud", "Larger text", "One step at a time", "Show Dost mascot", "Developer trace"};
        boolean[] values = {dost.aloud, dost.larger, dost.oneStep, mascot, trace};
        new AlertDialog.Builder(this).setTitle("Demo settings")
            .setMultiChoiceItems(options, values, (dialog, index, checked) -> {
                switch (index) {
                    case 0 -> { dost.aloud = checked; if (!checked) silence(); }
                    case 1 -> dost.larger = checked;
                    case 2 -> dost.oneStep = checked;
                    case 3 -> mascot = checked;
                    case 4 -> trace = checked;
                }
            })
            .setPositiveButton("Done", (dialog, which) -> {
                getSharedPreferences("dost", MODE_PRIVATE).edit().putBoolean("aloud", dost.aloud)
                    .putBoolean("larger", dost.larger).putBoolean("trace", trace).apply();
                refresh(dost::update);
            })
            .setNeutralButton("Reset demo", (dialog, which) -> chooseRun())
            .setOnCancelListener(dialog -> render()).show();
    }

    private void chooseRun() {
        String[] runs = {"Run A: Slot stays available", "Run B: Morning slots become unavailable"};
        new AlertDialog.Builder(this).setTitle("Reset demo")
            .setItems(runs, (dialog, which) -> reset(which == 1))
            .setNegativeButton("Back", null).show();
    }

    private void reset(boolean scenario) {
        conflict = scenario;
        dost.stop();
        silence();
        dost.goal = null;
        dost.completed.clear();
        dost.trace.clear();
        request = "";
        portal.reset(conflict);
        dost.update();
        help = false;
        render();
    }

    private void cancel() {
        new AlertDialog.Builder(this).setMessage("Cancel this simulated booking and clear its details?")
            .setPositiveButton("Cancel booking", (dialog, which) -> reset(conflict))
            .setNegativeButton("Keep booking", null).show();
    }

    @Override public void onBackPressed() {
        if (help) {
            closeHelp();
        } else if (!portal.observe().label("back").isEmpty()) {
            refresh(() -> { portal.tap("back"); dost.update(); });
        } else if (portal.observe().page() == Portal.Page.CONFIRMED) {
            chooseRun();
        } else {
            cancel();
        }
    }

    @Override protected void onDestroy() {
        if (voice != null) voice.shutdown();
        super.onDestroy();
    }
}
