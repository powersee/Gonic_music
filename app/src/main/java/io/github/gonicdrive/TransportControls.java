package io.github.gonicdrive;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/** Centres the circular controls while respecting both window height and touch target sizes. */
public final class TransportControls extends ViewGroup {
    private static final float PRIMARY_RATIO = 232f / 200f;
    private static final float GAP_RATIO = 76f / 200f;
    private int sideSize, primarySize, gap;

    public TransportControls(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClipChildren(false);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int availableWidth = Math.max(0, width - getPaddingLeft() - getPaddingRight());
        int minimum = dp(48);
        int maximum = getResources().getDimensionPixelSize(R.dimen.home_transport_max_side);
        int preferredSide = Math.max(minimum, Math.min(maximum, Math.round(availableWidth * 200f / 1365f)));
        int preferredHeight = Math.round(preferredSide * PRIMARY_RATIO)
                + getPaddingTop() + getPaddingBottom();
        int height = resolveSize(preferredHeight, heightMeasureSpec);
        int availableHeight = Math.max(0, height - getPaddingTop() - getPaddingBottom());
        sideSize = Math.min(preferredSide, (int) (availableHeight / PRIMARY_RATIO));
        gap = Math.max(dp(8), Math.round(sideSize * GAP_RATIO));
        if (sideSize * (2 + PRIMARY_RATIO) + 2 * gap > availableWidth) {
            sideSize = Math.max(0, (int) ((availableWidth - 2 * dp(8)) / (2 + PRIMARY_RATIO)));
            gap = dp(8);
        }
        primarySize = Math.round(sideSize * PRIMARY_RATIO);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int size = i == 1 ? primarySize : sideSize;
            int spec = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY);
            child.measure(spec, spec);
        }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int groupWidth = sideSize * 2 + primarySize + gap * 2;
        int x = getPaddingLeft() + (right - left - getPaddingLeft() - getPaddingRight() - groupWidth) / 2;
        int availableHeight = bottom - top - getPaddingTop() - getPaddingBottom();
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int size = child.getMeasuredWidth();
            int y = getPaddingTop() + (availableHeight - size) / 2;
            child.layout(x, y, x + size, y + size);
            x += size + gap;
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
