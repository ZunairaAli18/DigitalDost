package org.digitaldost;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Original amber speech-bubble mascot, drawn in code so it scales to any size. */
final class MascotDrawable extends Drawable {
    private static final int INK = 0xff16352f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    MascotDrawable(int sizePx) { setBounds(0, 0, sizePx, sizePx); }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        canvas.save();
        canvas.translate(b.left, b.top);
        canvas.scale(b.width() / 34f, b.height() / 34f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffffcc79);
        canvas.drawRoundRect(2, 5, 32, 29, 11, 11, paint);
        Path tail = new Path();
        tail.moveTo(8, 25); tail.lineTo(8, 33); tail.lineTo(17, 27); tail.close();
        canvas.drawPath(tail, paint);
        paint.setColor(INK);
        canvas.drawCircle(12, 15, 2, paint);
        canvas.drawCircle(22, 15, 2, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.7f);
        canvas.drawArc(13, 16, 21, 23, 15, 150, false, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.restore();
    }

    @Override public int getIntrinsicWidth() { return getBounds().width(); }
    @Override public int getIntrinsicHeight() { return getBounds().height(); }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
