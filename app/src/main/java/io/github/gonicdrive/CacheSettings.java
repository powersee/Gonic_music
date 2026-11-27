package io.github.gonicdrive;

import android.content.Context;
import android.content.SharedPreferences;

/** Cache preferences are independent of connection settings and never reload a queue. */
public final class CacheSettings {
    public static final int PRELOAD_OFF = 0, PRELOAD_UNMETERED = 1, PRELOAD_ALWAYS = 2;
    private final SharedPreferences preferences;

    public CacheSettings(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences("cache_settings", Context.MODE_PRIVATE);
    }

    public int audioLimitMiB() {
        int value = preferences.getInt("audio_limit_mib", 512);
        return value == 0 || value == 256 || value == 512 || value == 1024 ? value : 512;
    }

    public void setAudioLimitMiB(int value) {
        if (value != 0 && value != 256 && value != 512 && value != 1024)
            throw new IllegalArgumentException("缓存容量无效");
        preferences.edit().putInt("audio_limit_mib", value).apply();
    }

    public int preloadMode() {
        int value = preferences.getInt("preload_mode", PRELOAD_UNMETERED);
        return value >= PRELOAD_OFF && value <= PRELOAD_ALWAYS ? value : PRELOAD_UNMETERED;
    }

    public void setPreloadMode(int value) {
        if (value < PRELOAD_OFF || value > PRELOAD_ALWAYS)
            throw new IllegalArgumentException("预加载选项无效");
        preferences.edit().putInt("preload_mode", value).apply();
    }

    public void register(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.registerOnSharedPreferenceChangeListener(listener);
    }

    public void unregister(SharedPreferences.OnSharedPreferenceChangeListener listener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener);
    }
}
