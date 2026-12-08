package io.github.gonicdrive;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;

/** A home transport control with a native, labelled button accessibility role. */
public final class TransportButton extends View {
    public static final int PREVIOUS = 0, PLAY = 1, NEXT = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path icon = new Path();
    private final Typeface labelTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final CornerPathEffect roundedIcon;
    private HomePalette palette;
    private Shader iconFill;
    private int kind = PLAY;
    private boolean playing;
    private String label = "播放";
    private float iconSize, cx, cy;

    public TransportButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        setFocusable(true);
        setMinimumWidth(dp(48));
        setMinimumHeight(dp(48));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        roundedIcon = new CornerPathEffect(dp(4));
        palette = HomePalette.create(context, HomeAppearanceSettings.GLASS);
    }

    public void configure(int kind) {
        this.kind = kind;
        setAppearance(palette);
        setPlaybackState(false, false);
    }

    void setAppearance(HomePalette palette) {
        this.palette = palette;
        setBackground(HomeAppearance.controlBackground(this, palette, kind == PLAY,
                palette.style == HomeAppearanceSettings.CLASSIC ? 24 : 1000));
        updateGeometry();
        invalidate();
    }

    public void setPlaybackState(boolean playing, boolean buffering) {
        String nextLabel = kind == PREVIOUS ? getResources().getString(R.string.previous)
                : kind == NEXT ? getResources().getString(R.string.next)
                : buffering ? (playing ? "缓冲中 · 暂停" : "加载中")
                : getResources().getString(playing ? R.string.pause : R.string.play);
        if (this.playing == playing && nextLabel.equals(label)) return;
        this.playing = playing;
        label = nextLabel;
        setContentDescription(label);
        updateIcon();
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        updateGeometry();
    }

    private void updateGeometry() {
        cx = getWidth() / 2f;
        cy = getHeight() * .42f;
        iconSize = Math.min(Math.min(getWidth(), getHeight()) * .28f, dp(80));
        iconFill = getHeight() > 0 && palette.style == HomeAppearanceSettings.AURORA
                ? new LinearGradient(0, cy - iconSize / 2, 0, cy + iconSize / 2,
                        new int[]{0xFFD9FFF9, palette.green, palette.cyan}, null, Shader.TileMode.CLAMP)
                : null;
        updateIcon();
    }

    private void updateIcon() {
        icon.reset();
        float s = iconSize;
        if (kind == PLAY && playing) {
            icon.addRoundRect(cx - s * .30f, cy - s * .43f, cx - s * .09f, cy + s * .43f,
                    dp(3), dp(3), Path.Direction.CW);
            icon.addRoundRect(cx + s * .09f, cy - s * .43f, cx + s * .30f, cy + s * .43f,
                    dp(3), dp(3), Path.Direction.CW);
        } else if (kind == PLAY) {
            icon.moveTo(cx - s * .29f, cy - s * .48f);
            icon.lineTo(cx + s * .48f, cy);
            icon.lineTo(cx - s * .29f, cy + s * .48f);
            icon.close();
        } else {
            float d = kind == NEXT ? 1 : -1;
            icon.moveTo(cx - d * s * .37f, cy - s * .40f);
            icon.lineTo(cx + d * s * .18f, cy);
            icon.lineTo(cx - d * s * .37f, cy + s * .40f);
            icon.close();
            float barX = cx + d * s * .32f;
            icon.addRoundRect(barX - s * .058f, cy - s * .40f, barX + s * .058f, cy + s * .40f,
                    dp(2), dp(2), Path.Direction.CW);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float opacity = isEnabled() ? 1f : .42f;
        paint.setShader(null);
        if (palette.style != HomeAppearanceSettings.CLASSIC) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(palette.style == HomeAppearanceSettings.GLASS
                    ? kind == PLAY ? 0x256FE3D5 : 0x127BCEDB : 0x306AE6DC);
            float inset = Math.min(getWidth(), getHeight()) * .10f;
            canvas.drawOval(inset, inset, getWidth() - inset, getHeight() - inset, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        int foreground = kind == PLAY && palette.style != HomeAppearanceSettings.GLASS
                ? palette.onAccent : palette.primary;
        paint.setColor(foreground);
        if (kind != PLAY) paint.setShader(iconFill);
        paint.setAlpha(Math.round(255 * opacity));
        paint.setPathEffect(roundedIcon);
        canvas.drawPath(icon, paint);
        paint.setShader(null);
        paint.setColor(foreground);
        paint.setAlpha(Math.round(255 * opacity));
        paint.setPathEffect(null);
        paint.setTypeface(labelTypeface);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Math.max(dp(12), Math.min(dp(22), getHeight() * .10f))
                * getResources().getConfiguration().fontScale);
        float maxWidth = getWidth() * .72f;
        String displayLabel = label;
        float measured = paint.measureText(displayLabel);
        if (measured > maxWidth && kind == PLAY && playing) {
            // Keep the action readable on phones; accessibility retains the full buffering state.
            displayLabel = getResources().getString(R.string.pause);
            measured = paint.measureText(displayLabel);
        }
        if (measured > maxWidth) paint.setTextSize(paint.getTextSize() * maxWidth / measured);
        float baseline = getHeight() * .73f - (paint.ascent() + paint.descent()) / 2;
        canvas.drawText(displayLabel, cx, baseline, paint);
        paint.setAlpha(255);
    }

    @Override protected void drawableStateChanged() { super.drawableStateChanged(); invalidate(); }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(Button.class.getName());
        info.setText(label);
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
