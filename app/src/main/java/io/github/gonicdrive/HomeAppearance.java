package io.github.gonicdrive;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/** Applies appearance to existing home views without recreating the activity or touching playback. */
final class HomeAppearance {
    private final Activity activity;
    private final View root;
    private final HomeAppearanceSettings settings;
    private HomePalette palette;
    private int nightMode = -1;

    HomeAppearance(Activity activity) {
        this.activity = activity;
        root = activity.findViewById(R.id.home_root);
        settings = new HomeAppearanceSettings(activity);
    }

    HomePalette palette() { return palette; }

    boolean apply() {
        int style = settings.style();
        int night = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (palette != null && palette.style == style && nightMode == night) return false;
        palette = HomePalette.create(activity, style);
        nightMode = night;
        if (style == HomeAppearanceSettings.GLASS) {
            background(root, new HomeBackdropDrawable(activity));
        } else if (style == HomeAppearanceSettings.AURORA) {
            background(root, new AuroraBackdropDrawable(palette));
        } else {
            background(root, new ColorDrawable(palette.background));
        }
        panel(R.id.home_header, 24);
        panel(R.id.home_player_panel, 32);
        panel(R.id.status, 100);
        panel(R.id.home_footer, 100);
        text(R.id.home_app_name, palette.primary);
        text(R.id.song_title, palette.primary);
        for (int id : new int[]{R.id.song_artist, R.id.elapsed_time, R.id.duration_time, R.id.home_footer}) {
            text(id, palette.secondary);
        }
        text(R.id.status, palette.accent);
        ((ImageView) activity.findViewById(R.id.home_mark)).setImageTintList(ColorStateList.valueOf(palette.accent));
        for (int id : new int[]{R.id.library_button, R.id.queue_button, R.id.settings_button}) {
            Button button = activity.findViewById(id);
            background(button, controlBackground(button, palette, false, 16));
            button.setTextColor(palette.primary);
            button.setCompoundDrawableTintList(ColorStateList.valueOf(palette.secondary));
        }
        for (int id : new int[]{R.id.previous_button, R.id.play_button, R.id.next_button}) {
            ((TransportButton) activity.findViewById(id)).setAppearance(palette);
        }
        ProgressBar progress = activity.findViewById(R.id.song_progress);
        GradientDrawable fill = shape(palette, 3, false, false);
        if (style == HomeAppearanceSettings.CLASSIC) fill.setColor(palette.accent);
        else fill.setColors(new int[]{palette.green, palette.cyan});
        GradientDrawable track = new GradientDrawable();
        track.setColor(palette.track);
        track.setCornerRadius(dp(root, 3));
        LayerDrawable timeline = new LayerDrawable(new Drawable[]{track,
                new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)});
        timeline.setId(0, android.R.id.background);
        timeline.setId(1, android.R.id.progress);
        progress.setProgressDrawable(timeline);
        updateWindow();
        return true;
    }

    private void panel(int id, float radius) {
        View view = activity.findViewById(id);
        if (palette.style == HomeAppearanceSettings.GLASS) GlassUi.surface(view, radius);
        else background(view, shape(palette, radius, false, false));
    }

    private void text(int id, int color) { ((TextView) activity.findViewById(id)).setTextColor(color); }

    @SuppressWarnings("deprecation")
    private void updateWindow() {
        activity.getWindow().setBackgroundDrawable(new ColorDrawable(palette.background));
        activity.getWindow().setStatusBarColor(palette.background);
        activity.getWindow().setNavigationBarColor(palette.background);
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(
                activity.getWindow(), activity.getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(palette.light);
        bars.setAppearanceLightNavigationBars(palette.light);
    }

    static Drawable controlBackground(View host, HomePalette palette, boolean primary, float radius) {
        if (palette.style == HomeAppearanceSettings.GLASS) {
            return new GlassDrawable(host, radius, primary ? GlassDrawable.PRIMARY : GlassDrawable.BUTTON);
        }
        StateListDrawable states = new StateListDrawable();
        GradientDrawable disabled = shape(palette, radius, primary, false);
        disabled.setAlpha(100);
        states.addState(new int[]{-android.R.attr.state_enabled}, disabled);
        GradientDrawable focused = shape(palette, radius, primary, false);
        focused.setStroke(Math.max(1, Math.round(dp(host, 3))), palette.primary);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        GradientDrawable pressed = shape(palette, radius, primary, true);
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        GradientDrawable normal = shape(palette, radius, primary, false);
        if (palette.style == HomeAppearanceSettings.CLASSIC && !primary) {
            normal.setStroke(Math.max(1, Math.round(palette.density)), (palette.outline & 0x00FFFFFF) | 0x80000000);
        }
        states.addState(new int[0], normal);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(host, radius));
        return new RippleDrawable(ColorStateList.valueOf(palette.light ? 0x18000000 : 0x24FFFFFF), states, mask);
    }

    private static GradientDrawable shape(HomePalette palette, float radius, boolean primary, boolean pressed) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        if (palette.style == HomeAppearanceSettings.AURORA && (!pressed || primary)) {
            shape.setOrientation(GradientDrawable.Orientation.TL_BR);
            shape.setColors(primary ? new int[]{palette.cyan, palette.green}
                    : new int[]{palette.surface, palette.surfaceEnd});
        } else shape.setColor(pressed && !primary ? palette.pressed : primary ? palette.accent : palette.surface);
        shape.setCornerRadius(radius * palette.density);
        if (palette.style == HomeAppearanceSettings.AURORA && !primary) {
            shape.setStroke(Math.max(1, Math.round(palette.density)), palette.outline);
        }
        return shape;
    }

    private static void background(View view, Drawable drawable) {
        int left = view.getPaddingLeft(), top = view.getPaddingTop();
        int right = view.getPaddingRight(), bottom = view.getPaddingBottom();
        view.setBackgroundTintList(null);
        view.setBackground(drawable);
        view.setPadding(left, top, right, bottom);
        view.setElevation(0);
        view.setStateListAnimator(null);
    }

    private static float dp(View view, float value) { return value * view.getResources().getDisplayMetrics().density; }
}
