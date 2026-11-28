package io.github.gonicdrive;

import android.content.Context;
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

/** Static, edge-lit aurora backdrop; the middle stays quiet behind song information. */
final class HomeBackdropDrawable extends Drawable {
    private static final int GLOW_COUNT = 9;
    private static final float[] FALLOFF = {0f, .30f, .66f, 1f};

    private final int backgroundColor;
    private final int cyanColor;
    private final int greenColor;
    private final int violetColor;
    private final int blueColor;
    private final Paint backgroundPaint = new Paint();
    private final Paint[] glowPaints = new Paint[GLOW_COUNT];
    private final Path[] glowPaths = new Path[GLOW_COUNT];
    private final RectF area = new RectF();
    private final Matrix glowMatrix = new Matrix();
    private int alpha = 255;
    private ColorFilter colorFilter;

    HomeBackdropDrawable(Context context) {
        backgroundColor = context.getColor(R.color.home_background);
        cyanColor = context.getColor(R.color.home_aurora_cyan);
        greenColor = context.getColor(R.color.home_aurora_green);
        violetColor = context.getColor(R.color.home_aurora_violet);
        // Derive the blue transition from the same theme resources, not another palette.
        blueColor = Color.rgb((Color.red(cyanColor) + Color.red(violetColor)) / 2,
                (Color.green(cyanColor) + Color.green(violetColor)) / 2,
                (Color.blue(cyanColor) + Color.blue(violetColor)) / 2);
        backgroundPaint.setColor(backgroundColor);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        // Root-view padding belongs to its controls; the background covers all its bounds.
        area.set(bounds);
        if (bounds.isEmpty()) return;

        // Broad, dim haze unifies the narrower ribbons without a visible outer edge.
        cacheGlow(0, .075f, .275f, .30f, .14f, 26f, violetColor, 27);
        cacheGlow(1, .935f, .285f, .30f, .16f, -26f, blueColor, 24);
        // The left fan slopes down toward the cards, leaving the title above it dark.
        cacheGlow(2, .105f, .285f, .28f, .060f, 29f, violetColor, 57);
        cacheGlow(3, .155f, .345f, .235f, .042f, 36f, blueColor, 43);
        cacheGlow(4, .215f, .375f, .19f, .050f, 48f, cyanColor, 48);
        // Slightly different lengths and angles keep the right fan from looking mirrored.
        cacheGlow(5, .880f, .255f, .28f, .066f, -35f, violetColor, 43);
        cacheGlow(6, .865f, .325f, .28f, .054f, -29f, cyanColor, 49);
        cacheGlow(7, .820f, .375f, .20f, .045f, -31f, greenColor, 57);
        // A soft base-colored veil absorbs any overlap behind the central song details.
        cacheGlow(8, .500f, .225f, .29f, .23f, 0f, backgroundColor, 155);
    }

    private void cacheGlow(int index, float x, float y, float radiusX, float radiusY,
            float rotation, int color, int strength) {
        Paint paint = glowPaints[index];
        if (paint == null) {
            paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
            glowPaints[index] = paint;
        }
        Path path = glowPaths[index];
        if (path == null) {
            path = new Path();
            glowPaths[index] = path;
        }

        // The last stop keeps the tint's RGB at zero alpha, avoiding dark gradient fringes.
        RadialGradient shader = new RadialGradient(0f, 0f, 1f,
                new int[]{withAlpha(color, strength), withAlpha(color, strength * 2 / 3),
                        withAlpha(color, strength / 6), withAlpha(color, 0)},
                FALLOFF, Shader.TileMode.CLAMP);
        glowMatrix.setScale(area.width() * radiusX, area.height() * radiusY);
        glowMatrix.postRotate(rotation);
        glowMatrix.postTranslate(area.left + area.width() * x, area.top + area.height() * y);
        shader.setLocalMatrix(glowMatrix);
        paint.setShader(shader);
        paint.setAlpha(alpha);
        paint.setColorFilter(colorFilter);

        path.rewind();
        path.addCircle(0f, 0f, 1f, Path.Direction.CW);
        path.transform(glowMatrix);
    }

    @Override public void draw(Canvas canvas) {
        if (alpha == 0 || area.isEmpty()) return;
        int saveCount = canvas.save();
        canvas.clipRect(area);
        canvas.drawRect(area, backgroundPaint);
        for (int i = 0; i < GLOW_COUNT; i++) {
            canvas.drawPath(glowPaths[i], glowPaints[i]);
        }
        canvas.restoreToCount(saveCount);
    }

    @Override public void setAlpha(int alpha) {
        int nextAlpha = Math.max(0, Math.min(255, alpha));
        if (this.alpha == nextAlpha) return;
        this.alpha = nextAlpha;
        backgroundPaint.setAlpha(Color.alpha(backgroundColor) * nextAlpha / 255);
        for (int i = 0; i < GLOW_COUNT; i++) {
            if (glowPaints[i] != null) glowPaints[i].setAlpha(nextAlpha);
        }
        invalidateSelf();
    }

    @Override public int getAlpha() { return alpha; }

    @Override public void setColorFilter(ColorFilter colorFilter) {
        if (this.colorFilter == colorFilter) return;
        this.colorFilter = colorFilter;
        backgroundPaint.setColorFilter(colorFilter);
        for (int i = 0; i < GLOW_COUNT; i++) {
            if (glowPaints[i] != null) glowPaints[i].setColorFilter(colorFilter);
        }
        invalidateSelf();
    }

    @Override public ColorFilter getColorFilter() { return colorFilter; }

    @Override public int getOpacity() {
        if (colorFilter != null) return PixelFormat.TRANSLUCENT;
        if (alpha == 0) return PixelFormat.TRANSPARENT;
        return alpha == 255 && Color.alpha(backgroundColor) == 255
                ? PixelFormat.OPAQUE : PixelFormat.TRANSLUCENT;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | ((Color.alpha(color) * alpha / 255) << 24);
    }
}
