package dev.pocket.agent;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/**
 * Original amber speech-bubble DigitalDost mascot (ported from DigitalDost fb6d47c).
 * Drawn procedurally in code so it scales crisply to any size inside PockoBots' glass UI and floating pill.
 */
public final class MascotDrawable extends Drawable {
    private static final int INK = 0xff16352f;
    private static final int AMBER_BUBBLE = 0xffffcc79;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float blink = 1f;

    public MascotDrawable(int sizePx) {
        setBounds(0, 0, sizePx, sizePx);
    }

    public void setBlink(float value) {
        if (Math.abs(blink - value) > 0.01f) {
            blink = value;
            invalidateSelf();
        }
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        canvas.save();
        canvas.translate(b.left, b.top);
        canvas.scale(b.width() / 34f, b.height() / 34f);

        // Warm amber rounded speech bubble + tail
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(AMBER_BUBBLE);
        canvas.drawRoundRect(2f, 5f, 32f, 29f, 11f, 11f, paint);
        Path tail = new Path();
        tail.moveTo(8f, 25f);
        tail.lineTo(8f, 33f);
        tail.lineTo(17f, 27f);
        tail.close();
        canvas.drawPath(tail, paint);

        // Friendly smiling face in deep forest ink
        paint.setColor(INK);
        float eyeRy = Math.max(0.45f, 2f * blink);
        canvas.drawOval(10f, 15f - eyeRy, 14f, 15f + eyeRy, paint);
        canvas.drawOval(20f, 15f - eyeRy, 24f, 15f + eyeRy, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawArc(13f, 16f, 21f, 23f, 15f, 150f, false, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.restore();
    }

    @Override public int getIntrinsicWidth() { return getBounds().width(); }
    @Override public int getIntrinsicHeight() { return getBounds().height(); }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
