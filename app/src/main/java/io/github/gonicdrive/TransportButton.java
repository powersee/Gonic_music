package io.github.gonicdrive;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;

/** A circular glass transport control with a native, labelled button accessibility role. */
public final class TransportButton extends View {
    public static final int PREVIOUS = 0, PLAY = 1, NEXT = 2;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final RectF glowBounds = new RectF();
    private final Path clip = new Path();
    private final Path icon = new Path();
    private final Path waveform = new Path();
    private final Typeface labelTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final CornerPathEffect roundedIcon;
    private final int primaryText, borderColor, accentColor, onPrimary;
    private final int iconHighlight, iconMid, iconBottom, iconShadow, pressOverlay;
    private Shader surface, sheen, iconFill, edge;
    private int kind = PLAY;
    private boolean playing;
    private String label = "播放";
    private float radius, iconSize, cx, cy;

    public TransportButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClickable(true);
        setFocusable(true);
        setMinimumWidth(dp(48));
        setMinimumHeight(dp(48));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        primaryText = color(R.color.home_text_primary);
        borderColor = color(R.color.home_card_border);
        accentColor = color(R.color.home_accent);
        onPrimary = color(R.color.home_on_primary);
        iconHighlight = color(R.color.home_icon_highlight);
        iconMid = color(R.color.home_icon_mid);
        iconBottom = color(R.color.home_icon_bottom);
        iconShadow = color(R.color.home_icon_shadow);
        pressOverlay = color(R.color.home_press_overlay);
        roundedIcon = new CornerPathEffect(dp(4));
    }

    public void configure(int kind) {
        this.kind = kind;
        updateGeometry();
        setPlaybackState(false, false);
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
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float inset = dp(3);
        float diameter = Math.min(w, h) - inset * 2;
        bounds.set((w - diameter) / 2, (h - diameter) / 2,
                (w + diameter) / 2, (h + diameter) / 2);
        radius = diameter / 2;
        cx = w / 2;
        cy = h * .42f;
        iconSize = Math.min(Math.min(w, h) * .32f, dp(116));
        clip.reset();
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW);
        boolean primary = kind == PLAY;
        surface = new LinearGradient(0, 0, primary ? w : w * .18f, h,
                primary ? new int[] {color(R.color.home_aurora_cyan), color(R.color.home_aurora_green)}
                        : new int[] {color(R.color.home_card_top), color(R.color.home_card_bottom)},
                null, Shader.TileMode.CLAMP);
        sheen = new RadialGradient(w * .45f, 0, Math.max(w, h) * .9f,
                primary ? new int[] {0x38FFFFFF, 0x04FFFFFF, Color.TRANSPARENT}
                        : new int[] {color(R.color.home_card_highlight), 0x0879D6E4, Color.TRANSPARENT},
                new float[] {0, .5f, 1}, Shader.TileMode.CLAMP);
        edge = new LinearGradient(0, 0, w * .15f, h,
                new int[] {primary ? 0xC6D1FFF6 : borderColor, 0x244E7D91, primary ? 0xA8BAFFE8 : 0x787EAAC0},
                new float[] {0, .5f, 1}, Shader.TileMode.CLAMP);
        iconFill = new LinearGradient(cx - iconSize * .35f, cy - iconSize * .5f,
                cx + iconSize * .35f, cy + iconSize * .5f,
                primary ? new int[] {iconHighlight, iconMid, iconBottom}
                        : new int[] {0xCCBCE7F3, 0xFF3C667A, 0xFF243B4A},
                new float[] {0, .5f, 1}, Shader.TileMode.CLAMP);
        waveform.reset();
        for (int i = 0; i <= 80; i++) {
            float x = bounds.left + bounds.width() * i / 80f;
            float normalized = (i - 40) / 40f;
            float envelope = (float) Math.exp(-Math.pow((Math.abs(normalized) - .58) * 4, 2));
            float wave = .2f + .8f * (float) Math.abs(Math.sin(i * 1.73) * Math.cos(i * .31));
            float amplitude = Math.min(h * .16f, dp(62)) * envelope * wave + dp(2);
            waveform.moveTo(x, cy - amplitude);
            waveform.lineTo(x, cy + amplitude);
        }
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
        if (surface == null) return;
        boolean primary = kind == PLAY;
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        // A few translucent strokes keep the edge softly lit without a software shadow layer.
        paint.setColor(primary ? accentColor : borderColor);
        for (int i = 3; i >= 1; i--) {
            paint.setAlpha(primary ? 8 : 4);
            paint.setStrokeWidth(dp(i * 3));
            canvas.drawRoundRect(bounds, radius, radius, paint);
        }
        paint.setAlpha(255);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(surface);
        canvas.drawRoundRect(bounds, radius, radius, paint);
        paint.setShader(sheen);
        canvas.drawRoundRect(bounds, radius, radius, paint);
        paint.setShader(null);
        if (primary) {
            canvas.save();
            canvas.clipPath(clip);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(iconHighlight);
            for (int i = 1; i <= 4; i++) {
                paint.setAlpha(30 - i * 4);
                canvas.drawCircle(cx, cy, iconSize * (.7f + i * .32f), paint);
            }
            paint.setAlpha(40);
            canvas.drawPath(waveform, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(22);
            canvas.drawCircle(cx, cy, iconSize * .83f, paint);
            canvas.restore();
        }
        paint.setAlpha(255);
        if (isPressed()) {
            paint.setColor(pressOverlay);
            canvas.drawRoundRect(bounds, radius, radius, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.3f));
        paint.setAlpha(255);
        paint.setShader(edge);
        canvas.drawRoundRect(bounds, radius, radius, paint);
        paint.setShader(null);
        if (isFocused() || isAccessibilityFocused()) {
            paint.setStrokeWidth(dp(3));
            paint.setColor(primaryText);
            glowBounds.set(bounds);
            glowBounds.inset(dp(3), dp(3));
            canvas.drawRoundRect(glowBounds, radius - dp(3), radius - dp(3), paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setPathEffect(roundedIcon);
        // Slight offset below the bevel makes the symbol legible on its luminous surface.
        canvas.save();
        canvas.translate(0, dp(4));
        paint.setColor(iconShadow);
        paint.setAlpha(isEnabled() ? 170 : 70);
        canvas.drawPath(icon, paint);
        canvas.restore();
        paint.setAlpha(isEnabled() ? 255 : 90);
        paint.setShader(iconFill);
        canvas.drawPath(icon, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.2f));
        paint.setColor(primary ? iconHighlight : accentColor);
        paint.setAlpha(isEnabled() ? 170 : 60);
        canvas.drawPath(icon, paint);
        paint.setPathEffect(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(primary ? onPrimary : primaryText);
        paint.setAlpha(isEnabled() ? 255 : 130);
        float h = getHeight();
        float textSize = 20 * getResources().getDisplayMetrics().scaledDensity;
        paint.setTextSize(Math.min(textSize, h * .14f));
        paint.setTypeface(labelTypeface);
        paint.setTextAlign(Paint.Align.CENTER);
        float maxWidth = bounds.width() - dp(24);
        float measured = paint.measureText(label);
        if (measured > maxWidth) paint.setTextSize(paint.getTextSize() * maxWidth / measured);
        float baseline = h * .74f - (paint.ascent() + paint.descent()) / 2;
        canvas.drawText(label, cx, baseline, paint);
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
    private int color(int id) { return getContext().getColor(id); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
