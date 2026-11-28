package dev.pocket.agent;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import org.json.JSONObject;

/**
 * Non-touchable warm-amber highlight outline drawn over reliably located target control bounds.
 * Matches the DigitalDost amber mascot style (0x22ffcc79 fill + #d97706 stroke) and auto-clears
 * when cleared, stopped, or after timeout.
 */
final class DostHighlightOverlay {
    private static final int AMBER_FILL = 0x26ffcc79;
    private static final int AMBER_STROKE = 0xffd97706;

    private final Context context;
    private final WindowManager windows;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable autoClear = this::clear;
    private View ring;
    private boolean attached;
    private String lastBoundsKey = "";

    DostHighlightOverlay(Context context) {
        this.context = context;
        this.windows = context.getSystemService(WindowManager.class);
    }

    void show(JSONObject bounds, boolean suspended) {
        if (suspended || bounds == null) { clear(); return; }
        int left = bounds.optInt("left", -1);
        int top = bounds.optInt("top", -1);
        int right = bounds.optInt("right", -1);
        int bottom = bounds.optInt("bottom", -1);
        showRect(new Rect(left, top, right, bottom), suspended, false);
    }

    void showRect(Rect rect, boolean suspended, boolean autoDismiss) {
        if (suspended || rect == null || !Settings.canDrawOverlays(context)) {
            clear();
            return;
        }
        int width = rect.width();
        int height = rect.height();
        if (rect.left < 0 || rect.top < 0 || width < 12 || height < 12) {
            clear();
            return;
        }
        String key = rect.left + "," + rect.top + "," + rect.right + "," + rect.bottom;
        main.removeCallbacks(autoClear);
        if (autoDismiss) main.postDelayed(autoClear, 8000);
        if (attached && key.equals(lastBoundsKey)) return;
        lastBoundsKey = key;

        int pad = AgentStyle.dp(context, 6);
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
            width + pad * 2,
            height + pad * 2,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = Math.max(0, rect.left - pad);
        params.y = Math.max(0, rect.top - pad);

        if (ring == null) {
            ring = new View(context);
            ring.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            GradientDrawable border = new GradientDrawable();
            border.setColor(AMBER_FILL);
            border.setStroke(AgentStyle.dp(context, 4), AMBER_STROKE);
            border.setCornerRadius(AgentStyle.dp(context, 12));
            ring.setBackground(border);
        }
        try {
            if (attached) windows.updateViewLayout(ring, params);
            else { windows.addView(ring, params); attached = true; }
        } catch (Exception ignored) {
            clear();
        }
    }

    void clear() {
        main.removeCallbacks(autoClear);
        lastBoundsKey = "";
        if (attached && ring != null) {
            try { windows.removeView(ring); } catch (Exception ignored) {}
        }
        attached = false;
    }
}
