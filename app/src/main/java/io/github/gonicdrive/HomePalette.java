package io.github.gonicdrive;

import android.content.Context;
import android.content.res.Configuration;

/** Home-only colors; other activities continue to use the shared glass resources. */
final class HomePalette {
    final int style;
    final float density;
    final boolean light;
    final int background, surface, surfaceEnd, pressed, primary, secondary;
    final int accent, onAccent, outline, error, track, cyan, green, violet;

    private HomePalette(Context context, int style, boolean light, int background, int surface,
            int surfaceEnd, int pressed, int primary, int secondary, int accent, int onAccent,
            int outline, int error, int track, int cyan, int green, int violet) {
        this.style = style;
        this.density = context.getResources().getDisplayMetrics().density;
        this.light = light;
        this.background = context.getColor(background);
        this.surface = context.getColor(surface);
        this.surfaceEnd = context.getColor(surfaceEnd);
        this.pressed = context.getColor(pressed);
        this.primary = context.getColor(primary);
        this.secondary = context.getColor(secondary);
        this.accent = context.getColor(accent);
        this.onAccent = context.getColor(onAccent);
        this.outline = context.getColor(outline);
        this.error = context.getColor(error);
        this.track = context.getColor(track);
        this.cyan = context.getColor(cyan);
        this.green = context.getColor(green);
        this.violet = context.getColor(violet);
    }

    static HomePalette create(Context context, int style) {
        if (style == HomeAppearanceSettings.CLASSIC) {
            boolean light = (context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
            return new HomePalette(context, style, light,
                    R.color.classic_home_background, R.color.classic_home_surface,
                    R.color.classic_home_surface, R.color.classic_home_pressed,
                    R.color.classic_home_primary, R.color.classic_home_secondary,
                    R.color.classic_home_accent, R.color.classic_home_on_accent,
                    R.color.classic_home_outline, R.color.classic_home_error,
                    R.color.classic_home_track, R.color.classic_home_accent,
                    R.color.classic_home_accent, R.color.classic_home_accent);
        }
        if (style == HomeAppearanceSettings.AURORA) {
            return new HomePalette(context, style, false,
                    R.color.aurora_home_background, R.color.aurora_home_surface,
                    R.color.aurora_home_surface_end, R.color.aurora_home_pressed,
                    R.color.aurora_home_primary, R.color.aurora_home_secondary,
                    R.color.aurora_home_accent, R.color.aurora_home_on_accent,
                    R.color.aurora_home_outline, R.color.aurora_home_error,
                    R.color.aurora_home_track, R.color.aurora_home_cyan,
                    R.color.aurora_home_green, R.color.aurora_home_violet);
        }
        return new HomePalette(context, HomeAppearanceSettings.GLASS, false,
                R.color.home_background, R.color.home_nav_surface, R.color.home_nav_surface,
                R.color.home_press_overlay, R.color.home_text_primary, R.color.home_text_secondary,
                R.color.home_accent, R.color.home_text_primary, R.color.home_accent,
                R.color.home_error, R.color.home_track, R.color.home_aurora_cyan,
                R.color.home_aurora_green, R.color.home_accent);
    }
}
