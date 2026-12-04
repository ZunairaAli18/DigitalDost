package dev.pocket.agent;

import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;

/**
 * DigitalDost companion avatar using the amber speech-bubble MascotDrawable (from fb6d47c)
 * with PockoBots' signature gentle breathing, tilt, and blinking animation while working.
 */
final class WorkingAvatarView extends FrameLayout {
    private static final boolean EMULATOR = android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish") || android.os.Build.FINGERPRINT.startsWith("generic");
    private final View image;
    private final MascotDrawable mascot;
    private boolean working, ticking;

    WorkingAvatarView(android.content.Context app, JSONObject bot, int textSize) {
        super(app);
        setClipChildren(false);
        setClipToPadding(false);
        mascot = new MascotDrawable(AgentStyle.dp(app, Math.max(32, textSize * 2)));
        View face = new View(app);
        face.setBackground(mascot);
        image = face;
        addView(image, new FrameLayout.LayoutParams(-1, -1));
        setContentDescription("DigitalDost mascot");
    }

    void setWorking(boolean value) {
        if (working == value) return;
        working = value;
        if (value && isAttachedToWindow()) start();
        else if (!value) stop();
    }

    private final Runnable frame = new Runnable() {
        public void run() {
            if (!working || !isAttachedToWindow() || getWindowVisibility() != VISIBLE) {
                ticking = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            double phase = now % 1700 / 1700d * Math.PI * 2;
            float wave = (float) Math.sin(phase);
            float scale = .96f + .075f * (wave + 1) / 2;
            image.setScaleX(scale);
            image.setScaleY(1.025f - .04f * (wave + 1) / 2);
            image.setRotation(7f * wave);
            image.setTranslationY(-AgentStyle.dp(getContext(), 3) * (float) Math.cos(phase));
            long blink = now % 3100;
            mascot.setBlink(blink < 150 ? Math.max(.12f, Math.abs(blink - 75) / 75f) : 1f);
            postDelayed(this, 33);
        }
    };

    private void start() { if (ticking || EMULATOR) return; ticking = true; post(frame); }
    private void stop() {
        removeCallbacks(frame);
        ticking = false;
        image.setScaleX(1); image.setScaleY(1); image.setRotation(0); image.setTranslationY(0);
        mascot.setBlink(1f);
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (image != null) { if (visibility == VISIBLE && working) start(); else stop(); }
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (working) start(); }
    @Override protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }
}
