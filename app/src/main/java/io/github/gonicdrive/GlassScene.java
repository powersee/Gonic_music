package io.github.gonicdrive;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/** A single in-memory backdrop and its softened copy, shared by every glass surface in a window. */
final class GlassScene {
    private final Context context;
    private Bitmap backdrop, softened;
    private int width, height;

    GlassScene(Context context) { this.context = context; }

    void resize(int width, int height) {
        if (width <= 0 || height <= 0 || this.width == width && this.height == height) return;
        this.width = width;
        this.height = height;
        float scale = Math.min(1f, 1280f / Math.max(width, height));
        int w = Math.max(1, Math.round(width * scale));
        int h = Math.max(1, Math.round(height * scale));
        backdrop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(backdrop);
        canvas.scale(w / 1200f, h / 720f);
        drawScene(canvas);
        float softScale = Math.min(1f, 480f / Math.max(w, h));
        softened = Bitmap.createBitmap(Math.max(1, Math.round(w * softScale)),
                Math.max(1, Math.round(h * softScale)), Bitmap.Config.ARGB_8888);
        Paint sampling = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(softened).drawBitmap(backdrop, null,
                new RectF(0, 0, softened.getWidth(), softened.getHeight()), sampling);
        soften(softened);
    }

    Bitmap backdrop() { return backdrop; }
    Bitmap softened() { return softened; }
    int width() { return width; }
    int height() { return height; }

    private void drawScene(Canvas canvas) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        paint.setShader(new LinearGradient(0, 0, 1200, 720,
                new int[]{color(R.color.glass_scene_top), color(R.color.background),
                        color(R.color.glass_scene_bottom)}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, 1200, 720, paint);
        glow(canvas, paint, 40, 480, 630, 340, color(R.color.glass_scene_teal), 124);
        glow(canvas, paint, 1110, 100, 550, 380, color(R.color.glass_scene_blue), 116);
        glow(canvas, paint, 820, 720, 600, 270, color(R.color.glass_scene_teal), 60);
        glow(canvas, paint, 650, -100, 660, 390, color(R.color.glass_scene_violet), 75);

        // Broad flowing ribbons provide a visible scene to refract, without a busy image behind text.
        Path ribbon = new Path();
        ribbon.moveTo(-160, 710);
        ribbon.cubicTo(60, 230, 220, 280, 470, 425);
        ribbon.cubicTo(660, 540, 880, 520, 1360, 45);
        ribbon.lineTo(1360, 225);
        ribbon.cubicTo(960, 680, 660, 675, 415, 505);
        ribbon.cubicTo(180, 355, 65, 490, -80, 900);
        ribbon.close();
        paint.setShader(new LinearGradient(0, 510, 1100, 340,
                new int[]{0x005BD8D0, 0x6A5BD8D0, 0x153B828B, 0x385F82CE, 0x004B6DAB},
                new float[]{0f, .18f, .47f, .8f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(ribbon, paint);

        Path crest = new Path();
        crest.moveTo(-100, 750);
        crest.cubicTo(90, 295, 225, 340, 445, 469);
        crest.cubicTo(700, 630, 1020, 395, 1280, 82);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f);
        paint.setShader(new LinearGradient(0, 500, 1200, 300,
                new int[]{0x005ACFC9, 0x665ACFC9, 0x09488091, 0x506E99D3, 0x006E99D3},
                null, Shader.TileMode.CLAMP));
        canvas.drawPath(crest, paint);
        paint.setStyle(Paint.Style.FILL);
        glow(canvas, paint, 600, 160, 700, 300, color(R.color.background), 125);
        paint.setShader(new LinearGradient(0, 420, 0, 720,
                new int[]{Color.TRANSPARENT, 0x60071420}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 420, 1200, 720, paint);
    }

    private static void glow(Canvas canvas, Paint paint, float x, float y,
            float rx, float ry, int color, int alpha) {
        Matrix matrix = new Matrix();
        matrix.setScale(rx, ry);
        matrix.postTranslate(x, y);
        RadialGradient gradient = new RadialGradient(0, 0, 1,
                new int[]{alpha(color, alpha), alpha(color, alpha / 2), alpha(color, 0)},
                new float[]{0f, .43f, 1f}, Shader.TileMode.CLAMP);
        gradient.setLocalMatrix(matrix);
        paint.setShader(gradient);
        canvas.drawOval(x - rx, y - ry, x + rx, y + ry, paint);
    }

    // Two small box-blur passes run only when the window size changes; no per-frame capture or CPU blur.
    private static void soften(Bitmap bitmap) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] source = new int[w * h], target = new int[source.length];
        bitmap.getPixels(source, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 2; pass++) {
            blur(source, target, w, h, true);
            blur(target, source, w, h, false);
        }
        bitmap.setPixels(source, 0, w, 0, 0, w, h);
    }

    private static void blur(int[] source, int[] target, int w, int h, boolean horizontal) {
        final int radius = 3, count = radius * 2 + 1;
        int length = horizontal ? w : h, lines = horizontal ? h : w;
        for (int line = 0; line < lines; line++) {
            int r = 0, g = 0, b = 0;
            for (int i = -radius; i <= radius; i++) {
                int p = source[index(line, Math.max(0, Math.min(length - 1, i)), w, horizontal)];
                r += Color.red(p); g += Color.green(p); b += Color.blue(p);
            }
            for (int i = 0; i < length; i++) {
                target[index(line, i, w, horizontal)] = Color.rgb(r / count, g / count, b / count);
                int left = source[index(line, Math.max(0, i - radius), w, horizontal)];
                int right = source[index(line, Math.min(length - 1, i + radius + 1), w, horizontal)];
                r += Color.red(right) - Color.red(left);
                g += Color.green(right) - Color.green(left);
                b += Color.blue(right) - Color.blue(left);
            }
        }
    }

    private static int index(int line, int position, int width, boolean horizontal) {
        return horizontal ? line * width + position : position * width + line;
    }
    private int color(int id) { return context.getColor(id); }
    private static int alpha(int color, int alpha) { return color & 0x00ffffff | alpha << 24; }
}
