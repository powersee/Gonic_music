package io.github.gonicdrive;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewParent;
import androidx.annotation.RequiresApi;

/** Glass samples only the decorative scene: foreground text and credentials never enter a bitmap. */
final class GlassDrawable extends Drawable {
    static final int PANEL = 0, BUTTON = 1, PRIMARY = 2, FIELD = 3, ROW = 4;
    private final View host;
    private final float density, corner;
    private final int kind;
    private final RectF area = new RectF(), rim = new RectF();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private final int[] hostPosition = new int[2], rootPosition = new int[2];
    private View sourceRoot;
    private GlassScene scene;
    private Bitmap bitmap;
    private BitmapShader sampling;
    private Lens lens;
    private boolean lensUnavailable;
    private Shader highlight, border;
    private int alpha = 255;
    private boolean focused, pressed, selected, enabled = true;

    GlassDrawable(View host, float cornerDp, int kind) {
        this.host = host;
        this.density = host.getResources().getDisplayMetrics().density;
        this.corner = cornerDp * density;
        this.kind = kind;
    }

    GlassDrawable(View host, View sourceRoot, float cornerDp, int kind) {
        this(host, cornerDp, kind);
        this.sourceRoot = sourceRoot;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        area.set(bounds);
        rim.set(area);
        rim.inset(.7f * density, .7f * density);
        highlight = new LinearGradient(area.left, area.top, area.right * .75f, area.bottom,
                new int[]{0x24FFFFFF, 0x04FFFFFF, 0x02FFFFFF, 0x1264DED6},
                new float[]{0f, .35f, .65f, 1f}, Shader.TileMode.CLAMP);
        border = new LinearGradient(area.left, area.top, area.right, area.bottom,
                new int[]{0xA3E0F9FF, 0x256CA4B8, 0x104C8A9F, 0x658ED9DA},
                new float[]{0f, .37f, .62f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void draw(Canvas canvas) {
        if (area.isEmpty() || alpha == 0) return;
        locateScene();
        float radius = Math.min(corner, Math.min(area.width(), area.height()) / 2f);
        float opacity = alpha / 255f * (enabled ? 1f : .62f);
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(Math.round(255 * opacity));
        paint.setColorFilter(null);
        boolean refracted = false;
        if (scene != null && scene.softened() != null) {
            if (bitmap != scene.softened()) {
                bitmap = scene.softened();
                sampling = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                lens = null;
            }
            host.getLocationOnScreen(hostPosition);
            sourceRoot.getLocationOnScreen(rootPosition);
            float x = hostPosition[0] - rootPosition[0];
            float y = hostPosition[1] - rootPosition[1];
            if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated()) {
                if (lens == null && !lensUnavailable) {
                    lens = Lens.create(sampling);
                    lensUnavailable = lens == null;
                }
                if (lens != null) {
                    lens.update(area, radius, x, y, bitmap.getWidth() / (float) scene.width(),
                            bitmap.getHeight() / (float) scene.height(), density, kind == PRIMARY || selected);
                    paint.setShader(lens.shader);
                    refracted = true;
                }
            }
            if (!refracted) {
                matrix.setScale(scene.width() / (float) bitmap.getWidth(),
                        scene.height() / (float) bitmap.getHeight());
                matrix.postTranslate(-x, -y);
                sampling.setLocalMatrix(matrix);
                paint.setShader(sampling);
            }
            canvas.drawRoundRect(area, radius, radius, paint);
        }
        paint.setShader(null);
        paint.setColor(kind == FIELD ? 0x57061724 : kind == ROW ? 0x340E2331 : 0x30172838);
        paint.setAlpha(Math.round(paint.getAlpha() * opacity));
        canvas.drawRoundRect(area, radius, radius, paint);
        if (kind == PRIMARY || selected) {
            paint.setColor(selected ? 0x3F72DED4 : 0x566EDFD0);
            paint.setAlpha(Math.round(paint.getAlpha() * opacity));
            canvas.drawRoundRect(area, radius, radius, paint);
        }
        paint.setShader(highlight);
        paint.setAlpha(Math.round(255 * opacity));
        canvas.drawRoundRect(area, radius, radius, paint);
        paint.setShader(border);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((selected ? 1.3f : .8f) * density);
        canvas.drawRoundRect(rim, Math.max(0, radius - .7f * density), Math.max(0, radius - .7f * density), paint);
        paint.setShader(null);
        if (focused || pressed) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(pressed ? 0x24C2FFF5 : 0x126EE6DC);
            canvas.drawRoundRect(area, radius, radius, paint);
            if (focused) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2 * density);
                paint.setColor(host.getContext().getColor(R.color.accent));
                canvas.drawRoundRect(rim, radius, radius, paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
    }

    private void locateScene() {
        if (sourceRoot != null && sourceRoot.getBackground() instanceof HomeBackdropDrawable) {
            scene = ((HomeBackdropDrawable) sourceRoot.getBackground()).scene;
            scene.resize(sourceRoot.getWidth(), sourceRoot.getHeight());
            return;
        }
        View candidate = host;
        while (candidate != null) {
            if (candidate.getBackground() instanceof HomeBackdropDrawable) {
                sourceRoot = candidate;
                scene = ((HomeBackdropDrawable) candidate.getBackground()).scene;
                scene.resize(candidate.getWidth(), candidate.getHeight());
                return;
            }
            ViewParent parent = candidate.getParent();
            candidate = parent instanceof View ? (View) parent : null;
        }
    }

    @Override public boolean isStateful() { return true; }
    @Override protected boolean onStateChange(int[] states) {
        boolean nextPressed = false, nextFocused = false, nextSelected = false, nextEnabled = false;
        for (int state : states) {
            if (state == android.R.attr.state_pressed) nextPressed = true;
            if (state == android.R.attr.state_focused) nextFocused = true;
            if (state == android.R.attr.state_selected || state == android.R.attr.state_checked) nextSelected = true;
            if (state == android.R.attr.state_enabled) nextEnabled = true;
        }
        if (pressed == nextPressed && focused == nextFocused && selected == nextSelected && enabled == nextEnabled) return false;
        pressed = nextPressed; focused = nextFocused; selected = nextSelected; enabled = nextEnabled;
        invalidateSelf();
        return true;
    }
    @Override public void getOutline(Outline outline) {
        outline.setRoundRect(getBounds(), Math.min(corner, Math.min(area.width(), area.height()) / 2));
        outline.setAlpha(.2f);
    }
    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter colorFilter) { /* Glass preserves its scene colors. */ }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    /** Kept behind an API boundary so Android 10 never loads RuntimeShader. */
    @RequiresApi(33)
    private static final class Lens {
        private static final String SOURCE =
                "uniform shader scene;\n" +
                "uniform float2 size; uniform float2 start; uniform float2 origin; uniform float2 scale;\n" +
                "uniform float radius; uniform float density; uniform float emphasis;\n" +
                "float sdf(float2 p) { float2 q = abs(p - size * 0.5) - size * 0.5 + radius;\n" +
                " return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius; }\n" +
                "half4 main(float2 pos) {\n" +
                " float2 p = pos - start; float d = sdf(p);\n" +
                " float2 n = normalize(float2(sdf(p + float2(0.5,0.0)) - sdf(p - float2(0.5,0.0)),\n" +
                "  sdf(p + float2(0.0,0.5)) - sdf(p - float2(0.0,0.5))) + float2(0.0001));\n" +
                " float band = max(4.0, min(19.0 * density, min(size.x,size.y) * 0.18));\n" +
                " float rim = 1.0 - smoothstep(0.0, band, -d);\n" +
                " float bend = sin(rim * 1.570796) * rim * 9.0 * density;\n" +
                " float2 uv = (pos + origin - n * bend) * scale;\n" +
                " float2 split = n * rim * 0.65 * density * scale;\n" +
                " half3 col = half3(scene.eval(uv + split).r,scene.eval(uv).g,scene.eval(uv - split).b);\n" +
                " float light = pow(max(0.0,dot(n,normalize(float2(-0.6,-0.8)))),4.0);\n" +
                " col += half3(0.15,0.21,0.23) * half(rim * rim * light);\n" +
                " col += half3(0.02,0.045,0.04) * half(emphasis);\n" +
                " return half4(col,1.0); }";
        final RuntimeShader shader;
        private Lens(BitmapShader sampling) {
            sampling.setLocalMatrix(null);
            sampling.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            shader = new RuntimeShader(SOURCE);
            shader.setInputShader("scene", sampling);
        }
        static Lens create(BitmapShader sampling) {
            try { return new Lens(sampling); }
            catch (IllegalArgumentException exception) { return null; }
        }
        void update(RectF area, float radius, float x, float y, float sx, float sy, float density, boolean emphasis) {
            shader.setFloatUniform("size", area.width(), area.height());
            shader.setFloatUniform("start", area.left, area.top);
            shader.setFloatUniform("origin", x, y);
            shader.setFloatUniform("scale", sx, sy);
            shader.setFloatUniform("radius", radius);
            shader.setFloatUniform("density", density);
            shader.setFloatUniform("emphasis", emphasis ? 1 : 0);
        }
    }
}
