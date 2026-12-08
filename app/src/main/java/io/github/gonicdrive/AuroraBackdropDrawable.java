package io.github.gonicdrive;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** The original aurora ribbons, cached on resize and confined to the homepage. */
final class AuroraBackdropDrawable extends Drawable {
    private static final float[] FALLOFF = {0f, .30f, .66f, 1f};
    private final HomePalette palette;
    private final Paint background = new Paint();
    private final Paint[] glows = new Paint[9];
    private final Path[] paths = new Path[9];
    private final RectF area = new RectF();
    private final Matrix matrix = new Matrix();
    private int alpha = 255;
    private ColorFilter filter;

    AuroraBackdropDrawable(HomePalette palette) {
        this.palette = palette;
        background.setColor(palette.background);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        area.set(bounds);
        if (bounds.isEmpty()) return;
        int blue = Color.rgb((Color.red(palette.cyan) + Color.red(palette.violet)) / 2,
                (Color.green(palette.cyan) + Color.green(palette.violet)) / 2,
                (Color.blue(palette.cyan) + Color.blue(palette.violet)) / 2);
        glow(0, .075f, .275f, .30f, .14f, 26f, palette.violet, 27);
        glow(1, .935f, .285f, .30f, .16f, -26f, blue, 24);
        glow(2, .105f, .285f, .28f, .060f, 29f, palette.violet, 57);
        glow(3, .155f, .345f, .235f, .042f, 36f, blue, 43);
        glow(4, .215f, .375f, .19f, .050f, 48f, palette.cyan, 48);
        glow(5, .880f, .255f, .28f, .066f, -35f, palette.violet, 43);
        glow(6, .865f, .325f, .28f, .054f, -29f, palette.cyan, 49);
        glow(7, .820f, .375f, .20f, .045f, -31f, palette.green, 57);
        glow(8, .500f, .225f, .29f, .23f, 0f, palette.background, 155);
    }

    private void glow(int index, float x, float y, float rx, float ry, float rotation, int color, int strength) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        RadialGradient shader = new RadialGradient(0, 0, 1,
                new int[]{tint(color, strength), tint(color, strength * 2 / 3),
                        tint(color, strength / 6), tint(color, 0)}, FALLOFF, Shader.TileMode.CLAMP);
        matrix.setScale(area.width() * rx, area.height() * ry);
        matrix.postRotate(rotation);
        matrix.postTranslate(area.left + area.width() * x, area.top + area.height() * y);
        shader.setLocalMatrix(matrix);
        paint.setShader(shader);
        paint.setAlpha(alpha);
        paint.setColorFilter(filter);
        glows[index] = paint;
        Path path = new Path();
        path.addCircle(0, 0, 1, Path.Direction.CW);
        path.transform(matrix);
        paths[index] = path;
    }

    @Override public void draw(Canvas canvas) {
        if (area.isEmpty() || alpha == 0) return;
        int save = canvas.save();
        canvas.clipRect(area);
        canvas.drawRect(area, background);
        for (int i = 0; i < glows.length; i++) canvas.drawPath(paths[i], glows[i]);
        canvas.restoreToCount(save);
    }

    @Override public void setAlpha(int alpha) {
        this.alpha = Math.max(0, Math.min(255, alpha));
        background.setAlpha(this.alpha);
        for (Paint glow : glows) if (glow != null) glow.setAlpha(this.alpha);
        invalidateSelf();
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter filter) {
        this.filter = filter;
        background.setColorFilter(filter);
        for (Paint glow : glows) if (glow != null) glow.setColorFilter(filter);
        invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return filter; }
    @Override public int getOpacity() {
        return alpha == 255 && filter == null ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT;
    }
    private static int tint(int color, int alpha) { return (color & 0x00FFFFFF) | (alpha << 24); }
}
