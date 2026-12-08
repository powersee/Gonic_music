package io.github.gonicdrive;

import android.content.Context;
import android.content.SharedPreferences;

/** Homepage visuals are independent of connection and playback preferences. */
final class HomeAppearanceSettings {
    static final int CLASSIC = 0, AURORA = 1, GLASS = 2;
    private static final String KEY_STYLE = "home_style";
    private static final Object LOCK = new Object();
    // A failed commit may still update SharedPreferences' in-memory map. Keep all instances
    // on the last accepted style even if restoring that map also encounters a storage error.
    private static int failedWriteStyle = -1;
    private final SharedPreferences preferences;

    HomeAppearanceSettings(Context context) {
        SharedPreferences loaded;
        try {
            loaded = context.getApplicationContext().getSharedPreferences(
                    "home_appearance", Context.MODE_PRIVATE);
        } catch (RuntimeException error) {
            loaded = null;
        }
        preferences = loaded;
    }

    int style() {
        synchronized (LOCK) {
            if (preferences == null) return GLASS;
            if (failedWriteStyle != -1) return failedWriteStyle;
            try {
                int value = preferences.getInt(KEY_STYLE, GLASS);
                return valid(value) ? value : GLASS;
            } catch (RuntimeException error) {
                return GLASS;
            }
        }
    }

    @android.annotation.SuppressLint("ApplySharedPref") // Synchronous result and rollback are deliberate.
    boolean setStyle(int style) {
        synchronized (LOCK) {
            if (!valid(style) || preferences == null) return false;
            int previous = style();
            try {
                if (preferences.edit().putInt(KEY_STYLE, style).commit()) {
                    failedWriteStyle = -1;
                    return true;
                }
            } catch (RuntimeException error) {
                // Restore below whether commit returned false or threw after changing memory.
            }
            failedWriteStyle = previous;
            try {
                preferences.edit().putInt(KEY_STYLE, previous).commit();
            } catch (RuntimeException ignored) {
                // style() still returns the previous value for this process.
            }
            return false;
        }
    }

    private static boolean valid(int style) {
        return style >= CLASSIC && style <= GLASS;
    }
}
