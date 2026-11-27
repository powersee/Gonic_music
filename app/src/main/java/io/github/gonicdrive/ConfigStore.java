package io.github.gonicdrive;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import io.github.gonicdrive.api.ServerConfig;

/** Credentials never enter playback snapshots, logs, or Android backups. */
public final class ConfigStore {
    private static final String KEY_ALIAS = "gonic_drive_credentials_v1";
    private static final String SERVERS = "servers_v2", ACTIVE = "active_server_id";
    private static final Object LOCK = new Object();
    private final SharedPreferences prefs;
    private final Context context;

    /** Read identity, credentials and playback source under one lock to avoid profile-switch races. */
    public static final class Connection {
        public final String profileId, namespace;
        public final ServerConfig config;
        public final Source source;

        private Connection(String profileId, ServerConfig config, Source source) {
            this.profileId = profileId;
            this.config = config;
            this.source = source;
            namespace = CacheIdentity.namespace(profileId, config.fingerprint());
        }
    }

    /** Server picker metadata; passwords are decrypted only when a profile is opened. */
    public static final class Profile {
        public final String id, name, baseUrl, username;
        private Profile(JSONObject value) throws JSONException {
            id = value.getString("id");
            baseUrl = value.getString("url");
            username = value.getString("username");
            name = value.optString("name", defaultName(baseUrl));
        }
    }

    public static final class Source {
        public final String id, name;
        public Source(String id, String name) {
            this.id = id == null ? "" : id;
            this.name = this.id.isEmpty() ? "随机取歌 · 100 首循环" : name;
        }
        public String key() { return id.isEmpty() ? "random" : "playlist:" + id; }
    }

    public ConfigStore(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("connection", Context.MODE_PRIVATE);
    }

    public Connection current() throws GeneralSecurityException {
        synchronized (LOCK) {
            JSONArray values = readProfiles();
            String id = prefs.getString(ACTIVE, "");
            if (id.isEmpty()) return null;
            ServerConfig config = decrypt(find(values, id));
            return new Connection(id, config, source(id, config));
        }
    }

    /** Cheap identity check used just before publishing a background result. */
    public boolean isCurrent(Connection connection) {
        if (connection == null) return false;
        synchronized (LOCK) {
            try {
                if (!connection.profileId.equals(prefs.getString(ACTIVE, ""))) return false;
                JSONObject value = find(readProfiles(), connection.profileId);
                String fingerprint = value.optString("source_owner", "");
                if (fingerprint.isEmpty()) fingerprint = decrypt(value).fingerprint();
                return connection.namespace.equals(CacheIdentity.namespace(connection.profileId, fingerprint));
            } catch (GeneralSecurityException ignored) { return false; }
        }
    }

    /** All saved identities, including inactive profiles, own separate cache partitions. */
    public Set<String> cacheNamespaces() throws GeneralSecurityException {
        synchronized (LOCK) {
            JSONArray values = readProfiles();
            Set<String> result = new HashSet<>();
            try {
                for (int i = 0; i < values.length(); i++) {
                    JSONObject value = values.getJSONObject(i);
                    String fingerprint = value.optString("source_owner", "");
                    if (fingerprint.isEmpty()) fingerprint = decrypt(value).fingerprint();
                    result.add(CacheIdentity.namespace(value.getString("id"), fingerprint));
                }
                return result;
            } catch (JSONException error) { throw unreadable(); }
        }
    }

    public boolean hasConfiguration() {
        synchronized (LOCK) {
            return prefs.contains(SERVERS) ? !prefs.getString(ACTIVE, "").isEmpty()
                    : prefs.contains("password_cipher");
        }
    }

    public List<Profile> profiles() throws GeneralSecurityException {
        synchronized (LOCK) {
            try {
                JSONArray values = readProfiles();
                List<Profile> result = new ArrayList<>();
                for (int i = 0; i < values.length(); i++) result.add(new Profile(values.getJSONObject(i)));
                return result;
            } catch (JSONException e) { throw unreadable(); }
        }
    }

    public String activeId() throws GeneralSecurityException {
        synchronized (LOCK) {
            readProfiles();
            return prefs.getString(ACTIVE, "");
        }
    }

    public ServerConfig load() throws GeneralSecurityException {
        synchronized (LOCK) {
            JSONArray values = readProfiles();
            String id = prefs.getString(ACTIVE, "");
            return id.isEmpty() ? null : decrypt(find(values, id));
        }
    }

    public ServerConfig load(String id) throws GeneralSecurityException {
        synchronized (LOCK) { return decrypt(find(readProfiles(), id)); }
    }

    /** Activates saved credentials without rewriting the profile or requiring a network request. */
    public void activate(String id) throws GeneralSecurityException {
        synchronized (LOCK) {
            JSONObject value = find(readProfiles(), id);
            if (id.equals(prefs.getString(ACTIVE, ""))) return;
            // Reject unreadable credentials before changing the active server.
            decrypt(value);
            if (!prefs.edit().putString(ACTIVE, id).commit())
                throw new GeneralSecurityException("保存失败，请检查车机存储空间后重试");
        }
    }

    /** Atomically saves one profile and makes it current after the caller has tested it. */
    public String save(String id, String name, ServerConfig config, Source source) throws GeneralSecurityException {
        synchronized (LOCK) {
            JSONArray values = readProfiles();
            String savedId = id == null || id.isEmpty() ? UUID.randomUUID().toString() : id;
            if (id != null && !id.isEmpty()) find(values, id);
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key());
                byte[] encrypted = cipher.doFinal(config.password.getBytes(StandardCharsets.UTF_8));
                JSONObject value = new JSONObject().put("id", savedId)
                        .put("name", name == null || name.trim().isEmpty() ? defaultName(config.baseUrl) : name.trim())
                        .put("url", config.baseUrl).put("username", config.username)
                        .put("password_iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                        .put("password_cipher", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                        .put("source_id", source.id).put("source_name", source.name)
                        .put("source_owner", config.fingerprint());
                JSONArray updated = new JSONArray();
                boolean replaced = false;
                for (int i = 0; i < values.length(); i++) {
                    JSONObject existing = values.getJSONObject(i);
                    if (savedId.equals(existing.getString("id"))) {
                        updated.put(value);
                        replaced = true;
                    } else updated.put(existing);
                }
                if (!replaced) updated.put(value);
                writeProfiles(updated, savedId);
                return savedId;
            } catch (JSONException e) { throw unreadable(); }
        }
    }

    /** Removing the current profile disconnects; other saved servers are never selected implicitly. */
    public boolean remove(String id) throws GeneralSecurityException {
        synchronized (LOCK) {
            JSONArray values = readProfiles();
            find(values, id);
            try {
                JSONArray updated = new JSONArray();
                for (int i = 0; i < values.length(); i++) {
                    JSONObject value = values.getJSONObject(i);
                    if (!id.equals(value.getString("id"))) updated.put(value);
                }
                boolean current = id.equals(prefs.getString(ACTIVE, ""));
                writeProfiles(updated, current ? "" : prefs.getString(ACTIVE, ""));
                return current;
            } catch (JSONException e) { throw unreadable(); }
        }
    }

    public Source source(ServerConfig config) {
        synchronized (LOCK) {
            try { return source(prefs.getString(ACTIVE, ""), config); }
            catch (GeneralSecurityException e) { return new Source("", ""); }
        }
    }

    public Source source(String id, ServerConfig config) throws GeneralSecurityException {
        synchronized (LOCK) {
            if (config == null || id == null || id.isEmpty()) return new Source("", "");
            JSONObject value = find(readProfiles(), id);
            if (!config.fingerprint().equals(value.optString("source_owner"))) return new Source("", "");
            return new Source(value.optString("source_id"), value.optString("source_name", "歌单"));
        }
    }

    /** Copies legacy ciphertext unchanged, then removes the old single-server keys in the same commit. */
    private JSONArray readProfiles() throws GeneralSecurityException {
        try {
            if (prefs.contains(SERVERS)) return new JSONArray(prefs.getString(SERVERS, "[]"));
            JSONArray values = new JSONArray();
            if (prefs.contains("password_cipher")) {
                String address = prefs.getString("url", "");
                JSONObject legacy = new JSONObject().put("id", "legacy").put("name", defaultName(address));
                for (String field : new String[] {"url", "username", "password_iv", "password_cipher",
                        "source_id", "source_name", "source_owner"}) {
                    legacy.put(field, prefs.getString(field, ""));
                }
                values.put(legacy);
                writeProfiles(values, "legacy");
            }
            return values;
        } catch (JSONException e) { throw unreadable(); }
    }

    private void writeProfiles(JSONArray values, String active) throws GeneralSecurityException {
        SharedPreferences.Editor editor = prefs.edit().putString(SERVERS, values.toString()).putString(ACTIVE, active);
        for (String field : new String[] {"url", "username", "password_iv", "password_cipher",
                "source_id", "source_name", "source_owner"}) editor.remove(field);
        if (!editor.commit()) throw new GeneralSecurityException("保存失败，请检查车机存储空间后重试");
        CacheMaintenance.schedule(context);
    }

    private static JSONObject find(JSONArray values, String id) throws GeneralSecurityException {
        try {
            for (int i = 0; i < values.length(); i++) {
                JSONObject value = values.getJSONObject(i);
                if (value.getString("id").equals(id)) return value;
            }
        } catch (JSONException e) { throw unreadable(); }
        throw new GeneralSecurityException("服务器配置已变更，请重新打开连接设置");
    }

    private static ServerConfig decrypt(JSONObject value) throws GeneralSecurityException {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128,
                    Base64.decode(value.getString("password_iv"), Base64.NO_WRAP)));
            String password = new String(cipher.doFinal(Base64.decode(
                    value.getString("password_cipher"), Base64.NO_WRAP)), StandardCharsets.UTF_8);
            return new ServerConfig(value.getString("url"), value.getString("username"), password);
        } catch (GeneralSecurityException e) { throw e; }
        catch (Exception e) { throw unreadable(); }
    }

    private static String defaultName(String address) {
        try {
            String host = URI.create(address).getHost();
            if (host != null && !host.isEmpty()) return host;
        } catch (IllegalArgumentException ignored) { }
        return "我的服务器";
    }

    private static GeneralSecurityException unreadable() {
        return new GeneralSecurityException("无法读取服务器配置，请重新打开连接设置后重试");
    }

    private static synchronized SecretKey key() throws GeneralSecurityException {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            return generator.generateKey();
        } catch (GeneralSecurityException e) { throw e; }
        catch (Exception e) { throw new GeneralSecurityException("系统密钥不可用，请重试"); }
    }
}
