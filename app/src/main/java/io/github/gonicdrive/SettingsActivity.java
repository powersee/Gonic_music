package io.github.gonicdrive;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import io.github.gonicdrive.api.GonicClient;
import io.github.gonicdrive.api.ServerConfig;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One settings screen with connection, cache, appearance and playback tabs. */
public final class SettingsActivity extends Activity {
    private static final int TAB_CONNECTION = 0, TAB_CACHE = 1, TAB_APPEARANCE = 2, TAB_PLAYBACK = 3;
    private static final int[] AUDIO_LIMIT_VALUES = {0, 256, 512, 1024};
    private static final int[] PRELOAD_MODE_VALUES = {
            CacheSettings.PRELOAD_OFF,
            CacheSettings.PRELOAD_UNMETERED,
            CacheSettings.PRELOAD_ALWAYS
    };
    private static final int[] PLAYBACK_MODE_VALUES = {
            PlaybackSettings.MODE_LIST_LOOP,
            PlaybackSettings.MODE_SEQUENTIAL,
            PlaybackSettings.MODE_SINGLE_LOOP
    };
    private static final int[] HOME_STYLE_VALUES = {
            HomeAppearanceSettings.CLASSIC,
            HomeAppearanceSettings.AURORA,
            HomeAppearanceSettings.GLASS
    };

    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private ConfigStore store;
    private CacheSettings cacheSettings;
    private PlaybackSettings playbackSettings;
    private HomeAppearanceSettings homeAppearanceSettings;
    private EditText name, url, username, password;
    private TextView message, serverStatus;
    private Button save, serverButton, addButton, deleteButton;
    private Button tabConnection, tabCache, tabAppearance, tabPlayback;
    private ScrollView connectionScroll, cacheScroll, appearanceScroll, playbackScroll;
    private Button audioLimitButton, preloadModeButton, playbackModeButton, homeStyleButton;
    private Switch autoPlayOnStartupSwitch;
    private Button clearLibraryButton, clearAudioButton, refreshButton;
    private TextView librarySize, audioSize, cacheMessage, playbackMessage, homeStyleMessage;
    private ProgressBar cacheProgress;
    private List<ConfigStore.Profile> profiles = new ArrayList<>();
    // Preserve the saved source when editing connections created by earlier versions.
    private ConfigStore.Source selected = new ConfigStore.Source("", "");
    private String editingId = "", activeId = "", sourceOwner = "";
    private int tab = TAB_CONNECTION;
    private boolean busy, cacheBusy, destroyed, filling, dirty;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_settings);
        UiWindow.fit(this, findViewById(R.id.settings_root), false);
        GlassUi.install(findViewById(R.id.settings_root));
        GlassUi.surface(findViewById(R.id.settings_header), 24);
        GlassUi.surface(findViewById(R.id.settings_tabs), 24);
        GlassUi.surface(findViewById(R.id.settings_content_pane), 26);
        GlassUi.surface(findViewById(R.id.settings_server_pane), 22);
        GlassUi.surface(findViewById(R.id.settings_cache_options_pane), 22);
        GlassUi.surface(findViewById(R.id.settings_cache_usage_pane), 22);
        GlassUi.surface(findViewById(R.id.settings_playback_pane), 22);
        GlassUi.surface(findViewById(R.id.settings_home_appearance_pane), 22);
        GlassUi.row(findViewById(R.id.cache_library_row));
        GlassUi.row(findViewById(R.id.cache_audio_row));
        fitSettingsRows();
        store = new ConfigStore(this);
        cacheSettings = new CacheSettings(this);
        playbackSettings = new PlaybackSettings(this);
        homeAppearanceSettings = new HomeAppearanceSettings(this);
        name = findViewById(R.id.server_name);
        url = findViewById(R.id.server_url);
        username = findViewById(R.id.username);
        password = findViewById(R.id.password);
        message = findViewById(R.id.settings_message);
        serverStatus = findViewById(R.id.server_status);
        serverButton = findViewById(R.id.server_button);
        addButton = findViewById(R.id.add_server_button);
        deleteButton = findViewById(R.id.delete_server_button);
        save = findViewById(R.id.save_button);
        GlassUi.primary(save);
        tabConnection = findViewById(R.id.settings_tab_connection);
        tabCache = findViewById(R.id.settings_tab_cache);
        tabAppearance = findViewById(R.id.settings_tab_appearance);
        tabPlayback = findViewById(R.id.settings_tab_playback);
        connectionScroll = findViewById(R.id.settings_scroll);
        cacheScroll = findViewById(R.id.settings_cache_scroll);
        appearanceScroll = findViewById(R.id.settings_appearance_scroll);
        playbackScroll = findViewById(R.id.settings_playback_scroll);
        audioLimitButton = findViewById(R.id.cache_audio_limit_button);
        preloadModeButton = findViewById(R.id.cache_preload_mode_button);
        playbackModeButton = findViewById(R.id.playback_mode_button);
        homeStyleButton = findViewById(R.id.home_style_button);
        homeStyleMessage = findViewById(R.id.home_style_message);
        renderHomeStyle(homeAppearanceSettings.style());
        autoPlayOnStartupSwitch = findViewById(R.id.playback_auto_play_on_startup);
        clearLibraryButton = findViewById(R.id.cache_clear_library_button);
        clearAudioButton = findViewById(R.id.cache_clear_audio_button);
        refreshButton = findViewById(R.id.cache_refresh_button);
        librarySize = findViewById(R.id.cache_library_size);
        audioSize = findViewById(R.id.cache_audio_size);
        cacheMessage = findViewById(R.id.cache_message);
        playbackMessage = findViewById(R.id.playback_message);
        cacheProgress = findViewById(R.id.cache_progress);

        findViewById(R.id.back_button).setOnClickListener(view -> onBackPressed());
        tabConnection.setOnClickListener(view -> selectTab(TAB_CONNECTION));
        tabCache.setOnClickListener(view -> selectTab(TAB_CACHE));
        tabAppearance.setOnClickListener(view -> selectTab(TAB_APPEARANCE));
        tabPlayback.setOnClickListener(view -> selectTab(TAB_PLAYBACK));
        save.setOnClickListener(view -> saveConnection());
        serverButton.setOnClickListener(view -> chooseServer());
        addButton.setOnClickListener(view -> discardThen(() -> openProfile("")));
        deleteButton.setOnClickListener(view -> deleteServer());
        audioLimitButton.setOnClickListener(view -> chooseAudioLimit());
        preloadModeButton.setOnClickListener(view -> choosePreloadMode());
        playbackModeButton.setOnClickListener(view -> choosePlaybackMode());
        homeStyleButton.setOnClickListener(view -> chooseHomeStyle());
        clearLibraryButton.setOnClickListener(view -> confirmClear(true));
        clearAudioButton.setOnClickListener(view -> confirmClear(false));
        refreshButton.setOnClickListener(view -> refreshCacheSizes());

        try {
            refreshProfiles();
            String initial = state == null ? activeId : state.getString("editing_id", "");
            if (state == null && initial.isEmpty() && !profiles.isEmpty()) initial = profiles.get(0).id;
            openProfile(initial);
        } catch (GeneralSecurityException e) {
            showMessage("无法读取已保存的服务器，请重新打开设置后重试", true);
        }
        if (state != null) {
            selected = new ConfigStore.Source(state.getString("source_id", ""), state.getString("source_name", ""));
            sourceOwner = state.getString("source_owner", "");
        }
        try {
            renderAudioLimit(cacheSettings.audioLimitMiB());
            renderPreloadMode(cacheSettings.preloadMode());
        } catch (RuntimeException error) {
            renderAudioLimit(512);
            renderPreloadMode(CacheSettings.PRELOAD_UNMETERED);
            showCacheMessage(R.string.cache_settings_read_error, true);
        }
        try {
            renderPlaybackMode(playbackSettings.repeatMode());
        } catch (RuntimeException error) {
            renderPlaybackMode(PlaybackSettings.MODE_LIST_LOOP);
            showPlaybackMessage(R.string.playback_settings_read_error, true);
        }
        try {
            autoPlayOnStartupSwitch.setChecked(playbackSettings.autoPlayOnStartup());
        } catch (RuntimeException error) {
            autoPlayOnStartupSwitch.setChecked(false);
            showPlaybackMessage(R.string.playback_settings_read_error, true);
        }
        autoPlayOnStartupSwitch.setOnCheckedChangeListener(this::onAutoPlayOnStartupChanged);
        TextWatcher changes = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!filling) dirty = true;
            }
            @Override public void afterTextChanged(Editable editable) { }
        };
        name.addTextChangedListener(changes);
        url.addTextChangedListener(changes);
        username.addTextChangedListener(changes);
        password.addTextChangedListener(changes);
        selectTab(state == null ? TAB_CONNECTION : state.getInt("tab", TAB_CONNECTION));
    }

    private void fitSettingsRows() {
        fitResponsiveRow(R.id.settings_cache_columns, 640, 12);
        fitResponsiveRow(R.id.settings_identity_fields, 480, 0);
        fitResponsiveRow(R.id.settings_credentials_fields, 480, 0);
        fitResponsiveRow(R.id.settings_server_actions, 400, 8);
        fitResponsiveRow(R.id.settings_save_row, 400, 12);
    }

    private void fitResponsiveRow(int rowId, int minimumContentWidthDp, int verticalGapDp) {
        LinearLayout row = findViewById(rowId);
        LinearLayout.LayoutParams[] original = new LinearLayout.LayoutParams[row.getChildCount()];
        int margins = 0;
        for (int i = 0; i < row.getChildCount(); i++) {
            original[i] = new LinearLayout.LayoutParams(
                    (LinearLayout.LayoutParams) row.getChildAt(i).getLayoutParams());
            margins += original[i].getMarginStart() + original[i].getMarginEnd();
        }
        final int horizontalMargins = margins;
        row.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            float density = getResources().getDisplayMetrics().density;
            float fontScale = getResources().getConfiguration().fontScale;
            int available = right - left - row.getPaddingLeft() - row.getPaddingRight();
            boolean horizontal = available >= Math.round(
                    minimumContentWidthDp * density * Math.max(1f, fontScale)) + horizontalMargins;
            int orientation = horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
            if (row.getOrientation() == orientation) return;
            row.setOrientation(orientation);
            for (int i = 0; i < row.getChildCount(); i++) {
                // Restore the XML widths, weights and margins when the window grows again.
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(original[i]);
                if (!horizontal) {
                    params.width = LinearLayout.LayoutParams.MATCH_PARENT;
                    params.weight = 0;
                    params.setMarginStart(0);
                    params.setMarginEnd(0);
                    if (i < row.getChildCount() - 1) params.bottomMargin += Math.round(verticalGapDp * density);
                }
                row.getChildAt(i).setLayoutParams(params);
            }
        });
    }

    // ---- tabs -----------------------------------------------------------------

    private void selectTab(int value) {
        if (value != TAB_CONNECTION && value != TAB_CACHE && value != TAB_APPEARANCE
                && value != TAB_PLAYBACK) value = TAB_CONNECTION;
        tab = value;
        if (tab != TAB_CONNECTION) hideKeyboard();
        connectionScroll.setVisibility(tab == TAB_CONNECTION ? View.VISIBLE : View.GONE);
        cacheScroll.setVisibility(tab == TAB_CACHE ? View.VISIBLE : View.GONE);
        appearanceScroll.setVisibility(tab == TAB_APPEARANCE ? View.VISIBLE : View.GONE);
        playbackScroll.setVisibility(tab == TAB_PLAYBACK ? View.VISIBLE : View.GONE);
        styleTab(tabConnection, tab == TAB_CONNECTION);
        styleTab(tabCache, tab == TAB_CACHE);
        styleTab(tabAppearance, tab == TAB_APPEARANCE);
        styleTab(tabPlayback, tab == TAB_PLAYBACK);
        if (tab == TAB_CACHE && !cacheBusy) refreshCacheSizes();
    }

    private void styleTab(Button button, boolean active) {
        button.setSelected(active);
        button.setTextColor(getColor(active ? R.color.accent : R.color.text_secondary));
        int label = button == tabConnection ? R.string.settings_tab_connection
                : button == tabCache ? R.string.settings_tab_cache
                : button == tabAppearance ? R.string.settings_tab_appearance
                : R.string.settings_tab_playback;
        button.setText(active ? getString(label) + " · 当前" : getString(label));
    }

    // ---- connection -------------------------------------------------------------

    private void refreshProfiles() throws GeneralSecurityException {
        profiles = store.profiles();
        activeId = store.activeId();
        refreshServerLabels();
    }

    private ConfigStore.Profile profile(String id) {
        for (ConfigStore.Profile value : profiles) if (value.id.equals(id)) return value;
        return null;
    }

    private void refreshServerLabels() {
        ConfigStore.Profile current = profile(activeId), editing = profile(editingId);
        serverStatus.setText(current == null ? getString(R.string.server_none, profiles.size())
                : getString(R.string.server_current, current.name, profiles.size()));
        serverButton.setText(editing == null ? getString(R.string.server_new)
                : editing.name + (editing.id.equals(activeId) ? " · 当前使用" : " · 点击选择以切换"));
        serverButton.setEnabled(!busy && !profiles.isEmpty());
        deleteButton.setVisibility(editing == null ? View.GONE : View.VISIBLE);
        deleteButton.setEnabled(!busy);
    }

    private void openProfile(String id) {
        filling = true;
        editingId = id;
        selected = new ConfigStore.Source("", "");
        sourceOwner = "";
        name.setText(""); url.setText(""); username.setText(""); password.setText("");
        for (EditText field : new EditText[] {name, url, username, password}) field.setError(null);
        ConfigStore.Profile value = profile(id);
        if (value != null) {
            name.setText(value.name);
            url.setText(value.baseUrl);
            username.setText(value.username);
        }
        try {
            if (!id.isEmpty()) {
                ServerConfig config = store.load(id);
                password.setText(config.password);
                selected = store.source(id, config);
                sourceOwner = config.fingerprint();
            }
            showMessage(getString(id.isEmpty() ? R.string.server_add_tip : R.string.settings_play_tip), false);
        } catch (GeneralSecurityException e) {
            showMessage("无法解密该服务器的密码，请重新填写密码后保存；其他服务器不受影响", true);
        }
        filling = false;
        dirty = false;
        refreshServerLabels();
        connectionScroll.scrollTo(0, 0);
    }

    private void chooseServer() {
        if (busy || profiles.isEmpty()) return;
        hideKeyboard();
        String[] choices = new String[profiles.size()];
        int checked = -1;
        for (int i = 0; i < profiles.size(); i++) {
            ConfigStore.Profile value = profiles.get(i);
            choices[i] = value.name + (value.id.equals(activeId) ? " · 当前使用" : "")
                    + "\n" + value.baseUrl + "  ·  " + value.username;
            if (value.id.equals(editingId)) checked = i;
        }
        AlertDialog sheet = new AlertDialog.Builder(this).setTitle(R.string.choose_server)
                .setSingleChoiceItems(choices, checked, (dialog, which) -> {
                    String id = profiles.get(which).id;
                    dialog.dismiss();
                    if (!id.equals(editingId) || !id.equals(activeId)) discardThen(() -> switchServer(id));
                }).setNegativeButton(R.string.cancel, null).show();
        GlassUi.dialog(sheet);
    }

    private void switchServer(String id) {
        if (id.equals(activeId)) {
            openProfile(id);
            return;
        }
        try {
            store.activate(id);
            dirty = false;
            // MainActivity reloads through PlaybackService when this result is delivered.
            setResult(RESULT_OK);
            finish();
        } catch (GeneralSecurityException e) {
            openProfile(id);
            showMessage(getString(R.string.server_switch_failed), true);
        }
    }

    private void discardThen(Runnable action) {
        if (busy) return;
        hideKeyboard();
        if (!dirty) { action.run(); return; }
        AlertDialog sheet = new AlertDialog.Builder(this).setTitle(R.string.unsaved_title).setMessage(R.string.unsaved_message)
                .setPositiveButton(R.string.discard_changes, (dialog, which) -> action.run())
                .setNegativeButton(R.string.keep_editing, null).show();
        GlassUi.dialog(sheet);
    }

    private void deleteServer() {
        ConfigStore.Profile value = profile(editingId);
        if (busy || value == null) return;
        hideKeyboard();
        AlertDialog sheet = new AlertDialog.Builder(this).setTitle(getString(R.string.delete_server_title, value.name))
                .setMessage(value.id.equals(activeId) ? R.string.delete_current_message : R.string.delete_server_message)
                .setPositiveButton(R.string.delete_server, (dialog, which) -> {
                    try {
                        boolean disconnected = store.remove(value.id);
                        if (disconnected) {
                            setResult(RESULT_OK);
                            finish();
                        } else {
                            refreshProfiles();
                            openProfile(activeId);
                            showMessage(getString(R.string.server_deleted), false);
                        }
                    } catch (GeneralSecurityException e) {
                        showMessage("删除失败，请检查存储空间后重试", true);
                    }
                }).setNegativeButton(R.string.cancel, null).show();
        GlassUi.dialog(sheet);
    }

    /** A bare host or LAN address is assumed to be plain HTTP; full URLs keep their scheme. */
    static String address(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.contains("://")) return value;
        return "http://" + value;
    }

    private ServerConfig readForm(boolean report) {
        if (url.getText().toString().trim().isEmpty()) {
            if (report) { url.setError("请填写服务器地址"); url.requestFocus(); }
            return null;
        }
        if (username.getText().toString().trim().isEmpty()) {
            if (report) { username.setError("请填写用户名"); username.requestFocus(); }
            return null;
        }
        if (password.getText().toString().trim().isEmpty()) {
            if (report) { password.setError("请填写密码"); password.requestFocus(); }
            return null;
        }
        try { return new ServerConfig(address(url.getText().toString()), username.getText().toString(), password.getText().toString()); }
        catch (IllegalArgumentException e) {
            if (report) { url.setError(e.getMessage()); url.requestFocus(); }
            return null;
        }
    }

    private ConfigStore.Source sourceFor(ServerConfig config) {
        return config != null && config.fingerprint().equals(sourceOwner) ? selected : new ConfigStore.Source("", "");
    }
    private void setBusy(boolean busy, String text) {
        this.busy = busy;
        name.setEnabled(!busy); url.setEnabled(!busy); username.setEnabled(!busy); password.setEnabled(!busy);
        save.setEnabled(!busy); addButton.setEnabled(!busy);
        refreshServerLabels();
        save.setText(busy ? R.string.test_connecting : R.string.save_connect);
        if (text != null) showMessage(text, false);
    }
    private void showMessage(String text, boolean error) {
        message.setText(text);
        message.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
    }
    private boolean gone() { return destroyed || isFinishing() || isDestroyed(); }
    private void hideKeyboard() {
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(url.getWindowToken(), 0);
    }

    private void saveConnection() {
        if (busy) return;
        ServerConfig config = readForm(true);
        if (config == null) return;
        ConfigStore.Source source = sourceFor(config);
        String savedId = editingId, savedName = name.getText().toString();
        hideKeyboard();
        setBusy(true, getString(R.string.test_connecting));
        network.execute(() -> {
            try {
                new GonicClient(config).ping();
                runOnUiThread(() -> {
                    if (gone()) return;
                    try {
                        store.save(savedId, savedName, config, source);
                        dirty = false;
                        setResult(RESULT_OK);
                        finish();
                    } catch (GeneralSecurityException e) {
                        setBusy(false, null);
                        showMessage("本机加密保存失败，请检查存储空间后重试", true);
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (gone()) return;
                    setBusy(false, null);
                    showMessage(safeError(error), true);
                });
            }
        });
    }

    private static String safeError(Exception error) {
        return error instanceof java.io.IOException && error.getMessage() != null
                ? error.getMessage() : "连接失败，请检查网络、地址和账号后重试";
    }

    // ---- cache ------------------------------------------------------------------

    private void chooseAudioLimit() {
        if (cacheBusy || gone()) return;
        int current = cacheSettings.audioLimitMiB();
        int checked = indexOf(AUDIO_LIMIT_VALUES, current);
        String[] options = getResources().getStringArray(R.array.cache_audio_limit_options);
        AlertDialog sheet = new AlertDialog.Builder(this)
                .setTitle(R.string.cache_audio_limit_label)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int value = AUDIO_LIMIT_VALUES[which];
                    try {
                        cacheSettings.setAudioLimitMiB(value);
                        renderAudioLimit(value);
                        showCacheMessage(R.string.cache_settings_saved, false);
                    } catch (RuntimeException error) {
                        showCacheMessage(R.string.cache_settings_save_error, true);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        GlassUi.dialog(sheet);
    }

    private void choosePreloadMode() {
        if (cacheBusy || gone()) return;
        int checked = indexOf(PRELOAD_MODE_VALUES, cacheSettings.preloadMode());
        String[] options = getResources().getStringArray(R.array.cache_preload_mode_options);
        AlertDialog sheet = new AlertDialog.Builder(this)
                .setTitle(R.string.cache_preload_mode_label)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int value = PRELOAD_MODE_VALUES[which];
                    try {
                        cacheSettings.setPreloadMode(value);
                        renderPreloadMode(value);
                        showCacheMessage(R.string.cache_settings_saved, false);
                    } catch (RuntimeException error) {
                        showCacheMessage(R.string.cache_settings_save_error, true);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        GlassUi.dialog(sheet);
    }

    private void confirmClear(boolean library) {
        if (cacheBusy || gone()) return;
        AlertDialog sheet = new AlertDialog.Builder(this)
                .setTitle(library ? R.string.cache_clear_library_title : R.string.cache_clear_audio_title)
                .setMessage(library ? R.string.cache_clear_library_message : R.string.cache_clear_audio_message)
                .setPositiveButton(R.string.cache_clear, (dialog, which) -> clearCache(library))
                .setNegativeButton(R.string.cancel, null)
                .show();
        GlassUi.dialog(sheet);
    }

    private void clearCache(boolean library) {
        if (cacheBusy || gone()) return;
        setCacheBusy(true, getString(library ? R.string.cache_clearing_library : R.string.cache_clearing_audio), false);
        Context appContext = getApplicationContext();
        disk.execute(() -> {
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
                    setCacheBusy(false, getString(R.string.cache_clear_error), true);
                } else if (sizes.hasFailure()) {
                    setCacheBusy(false, getString(R.string.cache_cleared_size_error), true);
                } else {
                    setCacheBusy(false, getString(library ? R.string.cache_library_cleared : R.string.cache_audio_cleared), false);
                }
            });
        });
    }

    private void refreshCacheSizes() {
        if (cacheBusy || gone()) return;
        setCacheBusy(true, getString(R.string.cache_scanning), false);
        librarySize.setText(R.string.cache_usage_loading);
        audioSize.setText(R.string.cache_usage_loading);
        Context appContext = getApplicationContext();
        disk.execute(() -> {
            CacheSizes sizes = collectCacheSizes(appContext);
            runOnUiThread(() -> {
                if (gone()) return;
                renderCacheSizes(sizes);
                if (sizes.hasFailure()) {
                    setCacheBusy(false, getString(R.string.cache_size_error), true);
                } else {
                    setCacheBusy(false, getString(R.string.cache_scan_complete), false);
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

    private void setCacheBusy(boolean busy, String text, boolean error) {
        cacheBusy = busy;
        audioLimitButton.setEnabled(!busy);
        preloadModeButton.setEnabled(!busy);
        clearLibraryButton.setEnabled(!busy);
        clearAudioButton.setEnabled(!busy);
        refreshButton.setEnabled(!busy);
        cacheProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        showCacheMessage(text, error);
    }

    private void showCacheMessage(int resourceId, boolean error) {
        showCacheMessage(getString(resourceId), error);
    }

    private void showCacheMessage(String text, boolean error) {
        cacheMessage.setText(text);
        cacheMessage.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
    }

    // ---- playback ---------------------------------------------------------------

    private void choosePlaybackMode() {
        if (gone()) return;
        int checked = indexOf(PLAYBACK_MODE_VALUES, playbackSettings.repeatMode());
        String[] options = getResources().getStringArray(R.array.playback_mode_options);
        AlertDialog sheet = new AlertDialog.Builder(this)
                .setTitle(R.string.playback_mode_label)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int value = PLAYBACK_MODE_VALUES[which];
                    try {
                        playbackSettings.setRepeatMode(value);
                        renderPlaybackMode(value);
                        showPlaybackMessage(R.string.playback_mode_saved, false);
                    } catch (RuntimeException error) {
                        showPlaybackMessage(R.string.playback_settings_save_error, true);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        GlassUi.dialog(sheet);
    }

    private void onAutoPlayOnStartupChanged(CompoundButton button, boolean enabled) {
        try {
            playbackSettings.setAutoPlayOnStartup(enabled);
            showPlaybackMessage(R.string.playback_autoplay_saved, false);
        } catch (RuntimeException error) {
            button.setOnCheckedChangeListener(null);
            button.setChecked(!enabled);
            button.setOnCheckedChangeListener(this::onAutoPlayOnStartupChanged);
            showPlaybackMessage(R.string.playback_settings_save_error, true);
        }
    }

    private void renderPlaybackMode(int value) {
        int index = indexOf(PLAYBACK_MODE_VALUES, value);
        if (index < 0) index = 0;
        playbackModeButton.setText(getResources().getStringArray(R.array.playback_mode_options)[index]);
    }

    private void showPlaybackMessage(int resourceId, boolean error) {
        playbackMessage.setText(resourceId);
        playbackMessage.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
    }

    // ---- home appearance --------------------------------------------------------

    private void chooseHomeStyle() {
        if (gone()) return;
        int current = homeAppearanceSettings.style();
        int checked = indexOf(HOME_STYLE_VALUES, current);
        String[] options = getResources().getStringArray(R.array.home_style_options);
        AlertDialog sheet = new AlertDialog.Builder(this)
                .setTitle(R.string.home_style_label)
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    int value = HOME_STYLE_VALUES[which];
                    if (homeAppearanceSettings.setStyle(value)) {
                        renderHomeStyle(value);
                        showHomeStyleMessage(R.string.home_style_saved, false);
                    } else {
                        renderHomeStyle(current);
                        showHomeStyleMessage(R.string.home_style_save_error, true);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
        GlassUi.dialog(sheet);
    }

    private void renderHomeStyle(int value) {
        int index = indexOf(HOME_STYLE_VALUES, value);
        if (index < 0) index = 2;
        String label = getResources().getStringArray(R.array.home_style_options)[index];
        homeStyleButton.setText(getString(R.string.home_style_current, label));
    }

    private void showHomeStyleMessage(int resourceId, boolean error) {
        homeStyleMessage.setText(resourceId);
        homeStyleMessage.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
    }

    private static int indexOf(int[] values, int value) {
        for (int index = 0; index < values.length; index++) {
            if (values[index] == value) return index;
        }
        return -1;
    }

    @Override public void onBackPressed() {
        // Leaving during a request cancels its pending save; the callback also checks isFinishing().
        if (busy) { finish(); return; }
        discardThen(this::finish);
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("editing_id", editingId);
        state.putString("source_id", selected.id);
        state.putString("source_name", selected.name);
        state.putString("source_owner", sourceOwner);
        state.putBoolean("dirty", dirty);
        state.putInt("tab", tab);
        super.onSaveInstanceState(state);
    }
    @Override protected void onRestoreInstanceState(Bundle state) {
        filling = true;
        super.onRestoreInstanceState(state);
        filling = false;
        dirty = state.getBoolean("dirty");
    }
    @Override protected void onDestroy() {
        destroyed = true;
        network.shutdownNow();
        disk.shutdownNow();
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
