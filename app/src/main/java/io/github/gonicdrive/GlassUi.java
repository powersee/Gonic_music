package io.github.gonicdrive;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

/** Shared visual setup; all behavior remains in the existing activities and playback service. */
final class GlassUi {
    private GlassUi() { }

    static void install(View root) {
        root.setBackground(new HomeBackdropDrawable(root.getContext()));
        decorate(root);
        // A scrolled field must sample its new position in the stationary scene. Invalidate only
        // on an actual scroll, never on an unconditional frame callback.
        ViewTreeObserver.OnScrollChangedListener scroll = () -> invalidateSurfaces(root);
        root.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) invalidateSurfaces(view);
        });
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                view.getViewTreeObserver().addOnScrollChangedListener(scroll);
            }
            @Override public void onViewDetachedFromWindow(View view) {
                if (view.getViewTreeObserver().isAlive())
                    view.getViewTreeObserver().removeOnScrollChangedListener(scroll);
            }
        });
        if (root.isAttachedToWindow()) root.getViewTreeObserver().addOnScrollChangedListener(scroll);
    }

    private static void decorate(View view) {
        if (view instanceof EditText) field(view);
        else if (view instanceof Button) button(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) decorate(group.getChildAt(i));
        }
    }

    static void surface(View view, float radiusDp) { apply(view, radiusDp, GlassDrawable.PANEL); }
    static void button(View view) { apply(view, 16, GlassDrawable.BUTTON); }
    static void primary(View view) { apply(view, 16, GlassDrawable.PRIMARY); }
    static void field(View view) { apply(view, 14, GlassDrawable.FIELD); }
    static void row(View view) { apply(view, 16, GlassDrawable.ROW); }

    private static void apply(View view, float radius, int kind) {
        int left = view.getPaddingLeft(), top = view.getPaddingTop();
        int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
        view.setBackgroundTintList(null);
        view.setBackground(new GlassDrawable(view, radius, kind));
        view.setPadding(left, top, right, bottom);
        view.setElevation(0);
        view.setStateListAnimator(null);
        if (view instanceof Button) {
            ((Button) view).setCompoundDrawableTintList(ColorStateList.valueOf(
                    view.getContext().getColor(R.color.text_secondary)));
        }
    }

    private static void invalidateSurfaces(View view) {
        if (view.getBackground() instanceof GlassDrawable) view.invalidate();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) invalidateSurfaces(group.getChildAt(i));
        }
    }

    static void dialog(AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window == null) return;
        View decor = window.getDecorView();
        View source = null;
        android.content.Context context = dialog.getContext();
        while (context instanceof android.content.ContextWrapper && !(context instanceof Activity)) {
            android.content.Context base = ((android.content.ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        if (context instanceof Activity) {
            ViewGroup content = ((Activity) context).findViewById(android.R.id.content);
            if (content != null && content.getChildCount() > 0) source = content.getChildAt(0);
        }
        window.setBackgroundDrawable(new GlassDrawable(decor, source, 28, GlassDrawable.PANEL));
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.46f);
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) message.setTextColor(dialog.getContext().getColor(R.color.text_secondary));
        for (int id : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL}) {
            Button button = dialog.getButton(id);
            if (button == null) continue;
            button.setTextColor(dialog.getContext().getColor(R.color.accent));
            button.setBackgroundTintList(null);
            button.setBackground(new GlassDrawable(button, source, 14, GlassDrawable.BUTTON));
            button.setMinimumHeight(Math.round(48 * decor.getResources().getDisplayMetrics().density));
        }
    }
}
