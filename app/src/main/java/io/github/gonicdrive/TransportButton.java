package io.github.gonicdrive;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;

/** A large, density-independent transport control with a native button accessibility role. */
public final class TransportButton extends View {
    public static final int PREVIOUS = 0, PLAY = 1, NEXT = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final Path icon = new Path();
    private int kind = PLAY;
    private boolean playing;
    private String label = "播放";

    public TransportButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        setFocusable(true);
        setMinimumHeight(dp(96));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void configure(int kind) {
        this.kind = kind;
        setPlaybackState(false, false);
    }

    public void setPlaybackState(boolean playing, boolean buffering) {
        this.playing = playing;
        String nextLabel = kind == PREVIOUS ? "上一曲" : kind == NEXT ? "下一曲"
                : buffering ? (playing ? "缓冲中 · 暂停" : "加载中") : playing ? "暂停" : "播放";
        if (!nextLabel.equals(label)) {
            label = nextLabel;
            setContentDescription(label);
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        float radius = Math.min(dp(32), h * .16f);
        boolean primary = kind == PLAY;
        int surface = color(primary ? (isPressed() ? R.color.accent_pressed : R.color.accent)
                : (isPressed() ? R.color.surface_pressed : R.color.surface));
        int foreground = color(primary ? R.color.on_accent : R.color.text_primary);
        paint.setAlpha(255);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(surface);
        bounds.set(dp(2), dp(2), w - dp(2), h - dp(2));
        canvas.drawRoundRect(bounds, radius, radius, paint);
        if (isFocused() || isAccessibilityFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(3));
            paint.setColor(color(R.color.text_primary));
            canvas.drawRoundRect(bounds, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        paint.setColor(foreground);
        paint.setAlpha(isEnabled() ? 255 : 100);
        float size = Math.min(Math.min(w * .28f, h * .30f), dp(128));
        float cx = w / 2, cy = h * .40f;
        icon.reset();
        if (kind == PLAY && playing) {
            canvas.drawRoundRect(cx - size * .29f, cy - size * .42f, cx - size * .08f, cy + size * .42f, dp(3), dp(3), paint);
            canvas.drawRoundRect(cx + size * .08f, cy - size * .42f, cx + size * .29f, cy + size * .42f, dp(3), dp(3), paint);
        } else if (kind == PLAY) {
            icon.moveTo(cx - size * .25f, cy - size * .45f);
            icon.lineTo(cx + size * .43f, cy);
            icon.lineTo(cx - size * .25f, cy + size * .45f);
            icon.close();
            canvas.drawPath(icon, paint);
        } else {
            float direction = kind == NEXT ? 1 : -1;
            icon.moveTo(cx - direction * size * .35f, cy - size * .38f);
            icon.lineTo(cx + direction * size * .15f, cy);
            icon.lineTo(cx - direction * size * .35f, cy + size * .38f);
            icon.close();
            canvas.drawPath(icon, paint);
            float barX = cx + direction * size * .29f;
            canvas.drawRoundRect(barX - size * .055f, cy - size * .38f, barX + size * .055f, cy + size * .38f, dp(2), dp(2), paint);
        }
        float preferred = 28 * getResources().getDisplayMetrics().scaledDensity;
        paint.setTextSize(Math.min(preferred, h * .15f));
        paint.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
        float maxWidth = w - dp(16);
        if (paint.measureText(label) > maxWidth) paint.setTextSize(paint.getTextSize() * maxWidth / paint.measureText(label));
        float baseline = h * .74f - (paint.ascent() + paint.descent()) / 2;
        canvas.drawText(label, cx, baseline, paint);
    }

    @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(Button.class.getName());
        info.setText(label);
    }
    private int color(int id) { return getContext().getColor(id); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
