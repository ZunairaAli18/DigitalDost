package com.artemis.helper;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;

/**
 * Lightweight, non-touchable animated ghost cursor + tap ripple overlay drawn
 * directly over live apps via TYPE_ACCESSIBILITY_OVERLAY while Artemis acts.
 */
public final class GhostCursorOverlay {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static WindowManager wm;
    private static CursorView view;
    private static boolean attached;
    private static float lastX = -1f, lastY = -1f;
    private static final Runnable HIDE = GhostCursorOverlay::hideInternal;

    private GhostCursorOverlay() {}

    public static void showTap(AccessibilityService service, float x, float y, String label) {
        if (service == null || x < 0 || y < 0) return;
        UI.post(() -> {
            ensureAttached(service);
            if (view == null) return;
            float sx = lastX >= 0 ? lastX : x;
            float sy = lastY >= 0 ? lastY : y;
            lastX = x;
            lastY = y;
            view.animateTo(sx, sy, x, y, label, true);
            scheduleHide();
        });
    }

    public static void showSwipe(AccessibilityService service, float x1, float y1, float x2, float y2) {
        if (service == null || x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return;
        UI.post(() -> {
            ensureAttached(service);
            if (view == null) return;
            lastX = x2;
            lastY = y2;
            view.animateTo(x1, y1, x2, y2, "Swipe", false);
            scheduleHide();
        });
    }

    public static void hide() {
        UI.post(GhostCursorOverlay::hideInternal);
    }

    private static void scheduleHide() {
        UI.removeCallbacks(HIDE);
        UI.postDelayed(HIDE, 2600);
    }

    private static void ensureAttached(AccessibilityService service) {
        if (attached && view != null) {
            view.setVisibility(View.VISIBLE);
            return;
        }
        try {
            wm = (WindowManager) service.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            view = new CursorView(service);
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1
                ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            );
            lp.gravity = Gravity.TOP | Gravity.START;
            wm.addView(view, lp);
            attached = true;
        } catch (Throwable ignored) {
            attached = false;
            view = null;
        }
    }

    private static void hideInternal() {
        UI.removeCallbacks(HIDE);
        if (view != null) {
            view.cancelAnim();
            view.setVisibility(View.GONE);
        }
    }

    private static final class CursorView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pointer = new Path();
        private final float density;

        private float curX = -100, curY = -100;
        private float rippleProgress = 1f;
        private boolean showRipple = false;
        private String badge = "";
        private ValueAnimator moveAnim;
        private ValueAnimator rippleAnim;

        CursorView(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;

            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setColor(0xFFFFCC79);
            ringPaint.setStrokeWidth(3f * density);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(0xFFFFB74D);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(0xFF141417);
            strokePaint.setStrokeWidth(2f * density);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);

            pillPaint.setStyle(Paint.Style.FILL);
            pillPaint.setColor(0xE6141417);

            textPaint.setColor(0xFFFFCC79);
            textPaint.setTextSize(11f * density);
            textPaint.setFakeBoldText(true);
        }

        void cancelAnim() {
            if (moveAnim != null) moveAnim.cancel();
            if (rippleAnim != null) rippleAnim.cancel();
        }

        void animateTo(float x1, float y1, float x2, float y2, String label, boolean pulse) {
            cancelAnim();
            badge = label == null ? "" : label;
            showRipple = false;
            rippleProgress = 0f;

            moveAnim = ValueAnimator.ofFloat(0f, 1f);
            moveAnim.setDuration(220);
            moveAnim.setInterpolator(new DecelerateInterpolator());
            moveAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                curX = x1 + (x2 - x1) * f;
                curY = y1 + (y2 - y1) * f;
                invalidate();
            });
            moveAnim.start();

            if (pulse) {
                showRipple = true;
                rippleAnim = ValueAnimator.ofFloat(0f, 1f);
                rippleAnim.setStartDelay(160);
                rippleAnim.setDuration(380);
                rippleAnim.setInterpolator(new DecelerateInterpolator());
                rippleAnim.addUpdateListener(a -> {
                    rippleProgress = (float) a.getAnimatedValue();
                    invalidate();
                });
                rippleAnim.start();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (curX < 0 || curY < 0) return;

            if (showRipple && rippleProgress < 1f) {
                float radius = (10f + 26f * rippleProgress) * density;
                ringPaint.setAlpha((int) ((1f - rippleProgress) * 230));
                canvas.drawCircle(curX, curY, radius, ringPaint);
            }

            // Crisp pointer arrow anchored at (curX, curY)
            float s = 22f * density;
            pointer.reset();
            pointer.moveTo(curX, curY);
            pointer.lineTo(curX, curY + s);
            pointer.lineTo(curX + s * 0.28f, curY + s * 0.72f);
            pointer.lineTo(curX + s * 0.68f, curY + s * 0.72f);
            pointer.close();
            canvas.drawPath(pointer, fillPaint);
            canvas.drawPath(pointer, strokePaint);

            if (!badge.isEmpty()) {
                float tw = textPaint.measureText(badge);
                float px = curX + 18f * density;
                float py = curY + 24f * density;
                float padH = 7f * density;
                float padV = 4f * density;
                canvas.drawRoundRect(
                    px, py - 11f * density - padV,
                    px + tw + padH * 2, py + padV,
                    10f * density, 10f * density, pillPaint
                );
                canvas.drawText(badge, px + padH, py - 1f * density, textPaint);
            }
        }
    }
}
