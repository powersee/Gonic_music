package io.github.gonicdrive;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Stationary decorative scene shared by the player, library, settings and their glass surfaces. */
final class HomeBackdropDrawable extends Drawable {
    final GlassScene scene;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF destination = new RectF();

    HomeBackdropDrawable(Context context) { scene = new GlassScene(context); }

    @Override protected void onBoundsChange(Rect bounds) {
        destination.set(bounds);
        scene.resize(bounds.width(), bounds.height());
    }
    @Override public void draw(Canvas canvas) {
        if (scene.backdrop() != null) canvas.drawBitmap(scene.backdrop(), null, destination, paint);
    }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public int getAlpha() { return paint.getAlpha(); }
    @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); invalidateSelf(); }
    @Override public int getOpacity() { return paint.getAlpha() == 255 ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT; }
}
