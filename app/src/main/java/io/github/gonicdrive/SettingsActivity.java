package io.github.gonicdrive;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import io.github.gonicdrive.api.GonicClient;
import io.github.gonicdrive.api.ServerConfig;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private ConfigStore store;
    private EditText name, url, username, password;
    private TextView message, serverStatus;
    private Button save, serverButton, addButton, deleteButton;
    private List<ConfigStore.Profile> profiles = new ArrayList<>();
    // Preserve the saved source when editing connections created by earlier versions.
    private ConfigStore.Source selected = new ConfigStore.Source("", "");
    private String editingId = "", activeId = "", sourceOwner = "";
    private boolean busy, destroyed, filling, dirty;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_settings);
        UiWindow.fit(this, findViewById(R.id.settings_root));
        store = new ConfigStore(this);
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
        findViewById(R.id.back_button).setOnClickListener(view -> onBackPressed());
        findViewById(R.id.cache_settings_button).setOnClickListener(view ->
                startActivity(new android.content.Intent(this, CacheSettingsActivity.class)));
        save.setOnClickListener(view -> saveConnection());
        serverButton.setOnClickListener(view -> chooseServer());
        addButton.setOnClickListener(view -> discardThen(() -> openProfile("")));
        deleteButton.setOnClickListener(view -> deleteServer());
        try {
            refreshProfiles();
            String initial = state == null ? activeId : state.getString("editing_id", "");
            if (state == null && initial.isEmpty() && !profiles.isEmpty()) initial = profiles.get(0).id;
            openProfile(initial);
        } catch (GeneralSecurityException e) {
            showMessage("无法读取已保存的服务器，请重新打开连接设置后重试", true);
        }
        if (state != null) {
            selected = new ConfigStore.Source(state.getString("source_id", ""), state.getString("source_name", ""));
            sourceOwner = state.getString("source_owner", "");
        }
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
    }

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
        findViewById(R.id.settings_scroll).scrollTo(0, 0);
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
        new AlertDialog.Builder(this).setTitle(R.string.choose_server)
                .setSingleChoiceItems(choices, checked, (dialog, which) -> {
                    String id = profiles.get(which).id;
                    dialog.dismiss();
                    if (!id.equals(editingId) || !id.equals(activeId)) discardThen(() -> switchServer(id));
                }).setNegativeButton(R.string.cancel, null).show();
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
        new AlertDialog.Builder(this).setTitle(R.string.unsaved_title).setMessage(R.string.unsaved_message)
                .setPositiveButton(R.string.discard_changes, (dialog, which) -> action.run())
                .setNegativeButton(R.string.keep_editing, null).show();
    }

    private void deleteServer() {
        ConfigStore.Profile value = profile(editingId);
        if (busy || value == null) return;
        hideKeyboard();
        new AlertDialog.Builder(this).setTitle(getString(R.string.delete_server_title, value.name))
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
        try { return new ServerConfig(url.getText().toString(), username.getText().toString(), password.getText().toString()); }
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
        super.onDestroy();
    }
}
