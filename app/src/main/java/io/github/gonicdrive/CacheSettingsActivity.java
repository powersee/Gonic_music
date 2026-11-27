package io.github.gonicdrive;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Settings for local library metadata and audio caching. */
public final class CacheSettingsActivity extends Activity {
    private static final int[] AUDIO_LIMIT_VALUES = {0, 256, 512, 1024};
    private static final int[] PRELOAD_MODE_VALUES = {
            CacheSettings.PRELOAD_OFF,
            CacheSettings.PRELOAD_UNMETERED,
            CacheSettings.PRELOAD_ALWAYS
    };

    private final ExecutorService diskExecutor = Executors.newSingleThreadExecutor();
    private CacheSettings settings;
    private Button audioLimitButton;
    private Button preloadModeButton;
    private Button clearLibraryButton;
    private Button clearAudioButton;
    private Button refreshButton;
    private TextView librarySize;
    private TextView audioSize;
    private TextView message;
    private ProgressBar progress;
    private boolean busy;
    private boolean destroyed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_cache_settings);
        UiWindow.fit(this, findViewById(R.id.cache_settings_root));

        settings = new CacheSettings(getApplicationContext());
        audioLimitButton = findViewById(R.id.cache_audio_limit_button);
        preloadModeButton = findViewById(R.id.cache_preload_mode_button);
        clearLibraryButton = findViewById(R.id.cache_clear_library_button);
        clearAudioButton = findViewById(R.id.cache_clear_audio_button);
        refreshButton = findViewById(R.id.cache_refresh_button);
        librarySize = findViewById(R.id.cache_library_size);
        audioSize = findViewById(R.id.cache_audio_size);
        message = findViewById(R.id.cache_message);
        progress = findViewById(R.id.cache_progress);

        findViewById(R.id.cache_back_button).setOnClickListener(view -> finish());
        audioLimitButton.setOnClickListener(view -> chooseAudioLimit());
        preloadModeButton.setOnClickListener(view -> choosePreloadMode());
        clearLibraryButton.setOnClickListener(view -> confirmClear(true));
        clearAudioButton.setOnClickListener(view -> confirmClear(false));
        refreshButton.setOnClickListener(view -> refreshCacheSizes());

        try {
            renderAudioLimit(settings.audioLimitMiB());
            renderPreloadMode(settings.preloadMode());
        } catch (RuntimeException error) {
            renderAudioLimit(512);
            renderPreloadMode(CacheSettings.PRELOAD_UNMETERED);
            showMessage(R.string.cache_settings_read_error, true);
        }
        refreshCacheSizes();
    }

    private void chooseAudioLimit() {
        if (gone()) return;
        int current = settings.audioLimitMiB();
        int checked = indexOf(AUDIO_LIMIT_VALUES, current);
        String[] options = getResources().getStringArray(R.array.cache_audio_limit_options);
        new AlertDialog.Builder(this)
                .setTitle(R.string.cache_audio_limit_label)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int value = AUDIO_LIMIT_VALUES[which];
                    try {
                        settings.setAudioLimitMiB(value);
                        renderAudioLimit(value);
                        showMessage(R.string.cache_settings_saved, false);
                    } catch (RuntimeException error) {
                        showMessage(R.string.cache_settings_save_error, true);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void choosePreloadMode() {
        if (gone()) return;
        int checked = indexOf(PRELOAD_MODE_VALUES, settings.preloadMode());
        String[] options = getResources().getStringArray(R.array.cache_preload_mode_options);
        new AlertDialog.Builder(this)
                .setTitle(R.string.cache_preload_mode_label)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int value = PRELOAD_MODE_VALUES[which];
                    try {
                        settings.setPreloadMode(value);
                        renderPreloadMode(value);
                        showMessage(R.string.cache_settings_saved, false);
                    } catch (RuntimeException error) {
                        showMessage(R.string.cache_settings_save_error, true);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmClear(boolean library) {
        if (busy || gone()) return;
        new AlertDialog.Builder(this)
                .setTitle(library ? R.string.cache_clear_library_title : R.string.cache_clear_audio_title)
                .setMessage(library ? R.string.cache_clear_library_message : R.string.cache_clear_audio_message)
                .setPositiveButton(R.string.cache_clear, (dialog, which) -> clearCache(library))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void clearCache(boolean library) {
        if (busy || gone()) return;
        setBusy(true, getString(library ? R.string.cache_clearing_library : R.string.cache_clearing_audio), false);
        Context appContext = getApplicationContext();
        diskExecutor.execute(() -> {
            boolean clearFailed = false;
            try {
                if (library) LibraryRepository.get(appContext).clear();
                else AudioCache.get(appContext).clear();
            } catch (Exception error) {
                clearFailed = true;
            }
            CacheSizes sizes = collectCacheSizes(appContext);
            boolean failed = clearFailed;
            runOnUiThread(() -> {
                if (gone()) return;
                renderCacheSizes(sizes);
                if (failed) {
                    setBusy(false, getString(R.string.cache_clear_error), true);
                } else if (sizes.hasFailure()) {
                    setBusy(false, getString(R.string.cache_cleared_size_error), true);
                } else {
                    setBusy(false, getString(library ? R.string.cache_library_cleared : R.string.cache_audio_cleared), false);
                }
            });
        });
    }

    private void refreshCacheSizes() {
        if (busy || gone()) return;
        setBusy(true, getString(R.string.cache_scanning), false);
        librarySize.setText(R.string.cache_usage_loading);
        audioSize.setText(R.string.cache_usage_loading);
        Context appContext = getApplicationContext();
        diskExecutor.execute(() -> {
            CacheSizes sizes = collectCacheSizes(appContext);
            runOnUiThread(() -> {
                if (gone()) return;
                renderCacheSizes(sizes);
                if (sizes.hasFailure()) {
                    setBusy(false, getString(R.string.cache_size_error), true);
                } else {
                    setBusy(false, getString(R.string.cache_scan_complete), false);
                }
            });
        });
    }

    private static CacheSizes collectCacheSizes(Context context) {
        long libraryBytes = 0L;
        long audioBytes = 0L;
        boolean libraryFailed = false;
        boolean audioFailed = false;
        try {
            libraryBytes = LibraryRepository.get(context).sizeBytes();
        } catch (Exception error) {
            libraryFailed = true;
        }
        try {
            audioBytes = AudioCache.get(context).sizeBytes();
        } catch (Exception error) {
            audioFailed = true;
        }
        return new CacheSizes(libraryBytes, audioBytes, libraryFailed, audioFailed);
    }

    private void renderCacheSizes(CacheSizes sizes) {
        librarySize.setText(sizes.libraryFailed
                ? getString(R.string.cache_usage_unavailable)
                : getString(R.string.cache_usage_value, Formatter.formatFileSize(this, Math.max(0L, sizes.libraryBytes))));
        audioSize.setText(sizes.audioFailed
                ? getString(R.string.cache_usage_unavailable)
                : getString(R.string.cache_usage_value, Formatter.formatFileSize(this, Math.max(0L, sizes.audioBytes))));
    }

    private void renderAudioLimit(int value) {
        int index = indexOf(AUDIO_LIMIT_VALUES, value);
        if (index < 0) index = 2;
        audioLimitButton.setText(getResources().getStringArray(R.array.cache_audio_limit_options)[index]);
    }

    private void renderPreloadMode(int value) {
        int index = indexOf(PRELOAD_MODE_VALUES, value);
        if (index < 0) index = 1;
        preloadModeButton.setText(getResources().getStringArray(R.array.cache_preload_mode_options)[index]);
    }

    private static int indexOf(int[] values, int value) {
        for (int index = 0; index < values.length; index++) {
            if (values[index] == value) return index;
        }
        return -1;
    }

    private void setBusy(boolean busy, String text, boolean error) {
        this.busy = busy;
        clearLibraryButton.setEnabled(!busy);
        clearAudioButton.setEnabled(!busy);
        refreshButton.setEnabled(!busy);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
        showMessage(text, error);
    }

    private void showMessage(int resourceId, boolean error) {
        showMessage(getString(resourceId), error);
    }

    private void showMessage(String text, boolean error) {
        message.setText(text);
        message.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
    }

    private boolean gone() {
        return destroyed || isFinishing() || isDestroyed();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        diskExecutor.shutdown();
        super.onDestroy();
    }

    private static final class CacheSizes {
        final long libraryBytes;
        final long audioBytes;
        final boolean libraryFailed;
        final boolean audioFailed;

        CacheSizes(long libraryBytes, long audioBytes, boolean libraryFailed, boolean audioFailed) {
            this.libraryBytes = libraryBytes;
            this.audioBytes = audioBytes;
            this.libraryFailed = libraryFailed;
            this.audioFailed = audioFailed;
        }

        boolean hasFailure() {
            return libraryFailed || audioFailed;
        }
    }
}
