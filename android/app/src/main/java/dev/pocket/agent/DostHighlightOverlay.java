package dev.pocket.agent;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import org.json.JSONObject;

/**
 * Non-touchable translucent highlight ring drawn over reliably located target control bounds.
 * Always secondary to plain-language spoken/written labels so guidance never relies on visuals alone.
 */
final class DostHighlightOverlay {
    private final Context context;
    private final WindowManager windows;
    private View ring;
    private boolean attached;
    private String lastBoundsKey = "";

    DostHighlightOverlay(Context context) {
        this.context = context;
        this.windows = context.getSystemService(WindowManager.class);
    }

    void show(JSONObject bounds, boolean suspended) {
        if (suspended || bounds == null || !Settings.canDrawOverlays(context)) {
            clear();
            return;
        }
        int left = bounds.optInt("left", -1);
        int top = bounds.optInt("top", -1);
        int right = bounds.optInt("right", -1);
        int bottom = bounds.optInt("bottom", -1);
        int width = right - left;
        int height = bottom - top;
        if (left < 0 || top < 0 || width < 12 || height < 12) {
            clear();
            return;
        }
        String key = left + "," + top + "," + right + "," + bottom;
        if (attached && key.equals(lastBoundsKey)) return;
        lastBoundsKey = key;

        int pad = AgentStyle.dp(context, 4);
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
        params.x = Math.max(0, left - pad);
        params.y = Math.max(0, top - pad);

        if (ring == null) {
            ring = new View(context);
            ring.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            GradientDrawable border = new GradientDrawable();
            border.setColor(Color.argb(34, 0, 122, 255));
            border.setStroke(AgentStyle.dp(context, 3), 0xFF38BDF8);
            border.setCornerRadius(AgentStyle.dp(context, 12));
            ring.setBackground(border);
        }
        try {
            if (attached) {
                windows.updateViewLayout(ring, params);
            } else {
                windows.addView(ring, params);
                attached = true;
            }
        } catch (Exception ignored) {
            clear();
        }
    }

    void clear() {
        lastBoundsKey = "";
        if (attached && ring != null) {
            try { windows.removeView(ring); } catch (Exception ignored) {}
        }
        attached = false;
    }
}
