package io.github.gonicdrive;

import android.content.Context;
import android.content.SharedPreferences;

/** Playback preferences are applied to the live player and never reload the queue. */
public final class PlaybackSettings {
    /** Repeat the whole queue: after the last song the first one starts again (historical default). */
    public static final int MODE_LIST_LOOP = 0;
    /** Play the queue once and stop silently on the last track. */
    public static final int MODE_SEQUENTIAL = 1;
    /** Keep repeating the current song. */
    public static final int MODE_SINGLE_LOOP = 2;

    public static final String KEY_REPEAT_MODE = "repeat_mode";
    public static final String KEY_AUTO_PLAY_ON_STARTUP = "auto_play_on_startup";

    private final SharedPreferences preferences;

    public PlaybackSettings(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences(
                "playback_settings", Context.MODE_PRIVATE);
    }

    public int repeatMode() {
        int value = preferences.getInt(KEY_REPEAT_MODE, MODE_LIST_LOOP);
        return value >= MODE_LIST_LOOP && value <= MODE_SINGLE_LOOP ? value : MODE_LIST_LOOP;
    }

    public void setRepeatMode(int value) {
        if (value < MODE_LIST_LOOP || value > MODE_SINGLE_LOOP)
            throw new IllegalArgumentException("播放模式无效");
        preferences.edit().putInt(KEY_REPEAT_MODE, value).apply();
    }

    public boolean autoPlayOnStartup() {
        return preferences.getBoolean(KEY_AUTO_PLAY_ON_STARTUP, false);
    }

    public void setAutoPlayOnStartup(boolean enabled) {
        preferences.edit().putBoolean(KEY_AUTO_PLAY_ON_STARTUP, enabled).apply();
    }

    public void register(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregister(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }
}
