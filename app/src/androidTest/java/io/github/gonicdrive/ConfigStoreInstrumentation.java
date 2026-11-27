package io.github.gonicdrive;

import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.os.Bundle;
import io.github.gonicdrive.api.ServerConfig;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Device checks use the real Android Keystore and restore the emulator's original preferences. */
public final class ConfigStoreInstrumentation extends Instrumentation {
    private int checks;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        SharedPreferences prefs = getTargetContext().getSharedPreferences("connection", 0);
        Map<String, ?> original = prefs.getAll();
        Bundle result = new Bundle();
        int code = -1;
        try {
            require(prefs.edit().clear().commit(), "clear fixture preferences");
            runChecks(prefs);
            result.putString("stream", "\nPASS: " + checks + " configuration checks\n");
        } catch (Exception | AssertionError error) {
            code = 0;
            result.putString("stream", "\nFAIL: " + error.getClass().getSimpleName() + ": " + error.getMessage() + "\n");
        } finally {
            SharedPreferences.Editor restore = prefs.edit().clear();
            for (Map.Entry<String, ?> entry : original.entrySet()) {
                restore.putString(entry.getKey(), (String) entry.getValue());
            }
            if (!restore.commit()) {
                code = 0;
                result.putString("stream", "\nFAIL: could not restore emulator preferences\n");
            }
        }
        finish(code, result);
    }

    private void runChecks(SharedPreferences prefs) throws Exception {
        ConfigStore store = new ConfigStore(getTargetContext());
        ConfigStore.Source playlist = new ConfigStore.Source("road", "Road playlist");
        ServerConfig first = new ServerConfig("https://first.example/gonic", "fixture-one", "fixture-secret-one");
        ServerConfig second = new ServerConfig("https://second.example/gonic", "fixture-two", "fixture-secret-two");
        require(!store.hasConfiguration() && store.load() == null && store.profiles().isEmpty(), "empty installation");
        String firstId = store.save("", "Home", first, playlist);
        require(store.hasConfiguration() && store.activeId().equals(firstId), "first server becomes current");
        require(store.load().fingerprint().equals(first.fingerprint()), "Keystore credential round trip");
        ConfigStore.Connection firstConnection = store.current();
        require(firstConnection != null && firstConnection.profileId.equals(firstId)
                && firstConnection.source.id.equals("road"), "connection snapshot binds profile credentials and source");
        require(firstConnection.namespace.matches("[0-9a-f]{64}")
                && !firstConnection.namespace.contains("fixture"), "cache namespace is opaque");
        require(store.isCurrent(firstConnection), "current connection identity is accepted");
        String sameAccountId = store.save("", "Same account", first, playlist);
        ConfigStore.Connection sameAccount = store.current();
        require(!sameAccount.namespace.equals(firstConnection.namespace), "identical credentials in separate profiles have separate caches");
        require(!store.isCurrent(firstConnection), "previous profile is rejected after switching");
        String sameAccountProfiles = prefs.getString("servers_v2", "[]");
        store.activate(firstId);
        require(store.isCurrent(firstConnection) && !store.isCurrent(sameAccount)
                && store.current().namespace.equals(firstConnection.namespace), "activation distinguishes profiles with identical credentials and restores cache identity");
        require(sameAccountProfiles.equals(prefs.getString("servers_v2", "[]")), "switching between identical accounts leaves saved ciphertext unchanged");
        store.remove(sameAccountId);
        require(store.cacheNamespaces().size() == 1 && store.cacheNamespaces().contains(firstConnection.namespace),
                "only saved profiles retain cache ownership");
        JSONObject encrypted = new JSONArray(prefs.getString("servers_v2", "[]")).getJSONObject(0);
        require(!prefs.getAll().toString().contains(first.password), "password is encrypted in preferences");

        // Recreate the previous app's on-disk schema using the existing Keystore ciphertext.
        SharedPreferences.Editor legacy = prefs.edit().clear();
        for (String field : new String[] {"url", "username", "password_iv", "password_cipher",
                "source_id", "source_name", "source_owner"}) legacy.putString(field, encrypted.getString(field));
        require(legacy.commit(), "write legacy fixture");
        ConfigStore migrated = new ConfigStore(getTargetContext());
        require(migrated.hasConfiguration(), "legacy configuration remains visible before migration");
        require(migrated.profiles().size() == 1, "legacy server migrates once");
        String migratedId = migrated.activeId();
        require(migrated.load().fingerprint().equals(first.fingerprint()), "migration keeps credentials");
        require(migrated.source(migrated.load()).id.equals("road"), "migration keeps playlist source");
        require(!prefs.contains("password_cipher") && !prefs.contains("url"), "legacy keys removed after migration");
        JSONObject copied = new JSONArray(prefs.getString("servers_v2", "[]")).getJSONObject(0);
        require(copied.getString("password_cipher").equals(encrypted.getString("password_cipher")), "migration copies ciphertext unchanged");
        require(migrated.profiles().size() == 1 && migrated.activeId().equals(migratedId), "repeated load does not duplicate migrated profile");

        String secondId = migrated.save("", "Car", second, new ConfigStore.Source("", ""));
        require(migrated.profiles().size() == 2 && !secondId.equals(migratedId), "adding preserves existing server");
        require(migrated.load(migratedId).fingerprint().equals(first.fingerprint()), "inactive credentials remain available");
        require(migrated.source(migratedId, first).id.equals("road"), "each server retains its own source");
        require(migrated.source(second).id.isEmpty(), "second server has independent random source");
        ConfigStore reopened = new ConfigStore(getTargetContext());
        require(reopened.load().fingerprint().equals(second.fingerprint()), "new store restores current server");
        ConfigStore.Connection secondConnection = reopened.current();
        // Whitespace makes a read/serialize/write implementation observable even without re-encryption.
        String profilesBeforeActivation = new JSONArray(prefs.getString("servers_v2", "[]")).toString(2);
        require(prefs.edit().putString("servers_v2", profilesBeforeActivation).commit(), "write formatted saved-profile fixture");
        Map<String, Object> activatedPreferences = new HashMap<>(prefs.getAll());
        activatedPreferences.put("active_server_id", migratedId);
        reopened.activate(migratedId);
        require(prefs.getString("active_server_id", "").equals(migratedId)
                && new ConfigStore(getTargetContext()).activeId().equals(migratedId), "activation persists the selected active ID across store recreation");
        require(activatedPreferences.equals(prefs.getAll()), "activation changes only the persisted active ID");
        require(profilesBeforeActivation.equals(prefs.getString("servers_v2", "[]")), "activation preserves serialized profiles including IVs and ciphertext byte for byte");
        ConfigStore.Connection activated = reopened.current();
        require(activated.profileId.equals(migratedId) && activated.config.fingerprint().equals(first.fingerprint())
                && activated.source.id.equals(playlist.id) && activated.source.name.equals(playlist.name)
                && activated.namespace.equals(CacheIdentity.namespace(migratedId, first.fingerprint())), "activation restores one coherent profile credential source and cache identity");
        require(reopened.isCurrent(activated) && !reopened.isCurrent(secondConnection), "activation accepts target identity and rejects the previous server snapshot");
        Map<String, ?> beforeCurrentActivation = prefs.getAll();
        reopened.activate(migratedId);
        reopened.activate(migratedId);
        require(beforeCurrentActivation.equals(prefs.getAll()) && reopened.isCurrent(activated), "repeated activation of the current ID is idempotent");
        requireActivationRejected(reopened, prefs, "missing-profile", "unknown ID");
        requireActivationRejected(reopened, prefs, "", "empty ID");
        requireActivationRejected(reopened, prefs, null, "null ID");
        reopened.activate(secondId);
        ConfigStore.Connection reactivatedSecond = reopened.current();
        require(reactivatedSecond.profileId.equals(secondId) && reactivatedSecond.source.id.isEmpty()
                && reactivatedSecond.source.name.equals(new ConfigStore.Source("", "").name)
                && reactivatedSecond.namespace.equals(secondConnection.namespace)
                && reopened.isCurrent(secondConnection) && !reopened.isCurrent(activated), "switching back restores the random source and original server identity");
        require(profilesBeforeActivation.equals(prefs.getString("servers_v2", "[]")), "round-trip activation never rewrites either saved profile");

        ServerConfig changed = new ServerConfig(first.baseUrl, first.username, "fixture-updated-secret");
        String previousNamespace = CacheIdentity.namespace(migratedId, first.fingerprint());
        String editedId = reopened.save(migratedId, "Renamed", changed, playlist);
        require(!reopened.current().namespace.equals(previousNamespace)
                && !reopened.cacheNamespaces().contains(previousNamespace), "credential edits invalidate the previous cache partition");
        require(editedId.equals(migratedId) && reopened.profiles().size() == 2, "editing retains stable ID without duplication");
        require(reopened.load().fingerprint().equals(changed.fingerprint()), "edit updates encrypted credentials");
        require(reopened.profiles().get(0).name.equals("Renamed"), "edit updates display name");
        require(reopened.load(secondId).fingerprint().equals(second.fingerprint()), "edit leaves other server intact");
        reopened.activate(secondId);

        JSONArray damaged = new JSONArray(prefs.getString("servers_v2", "[]"));
        damaged.getJSONObject(0).put("password_cipher", "invalid");
        String damagedProfiles = damaged.toString();
        require(prefs.edit().putString("servers_v2", damagedProfiles).commit(), "write damaged credential fixture");
        require(reopened.profiles().size() == 2 && reopened.load().fingerprint().equals(second.fingerprint()), "damaged inactive password does not block other servers");
        requireActivationRejected(reopened, prefs, migratedId, "damaged target password");
        ConfigStore.Profile repairProfile = reopened.profiles().get(0);
        require(repairProfile.id.equals(migratedId) && repairProfile.name.equals("Renamed")
                && repairProfile.baseUrl.equals(changed.baseUrl) && repairProfile.username.equals(changed.username),
                "failed activation keeps target metadata available for password repair");
        boolean rejected = false;
        try { reopened.load(migratedId); } catch (GeneralSecurityException expected) { rejected = true; }
        require(rejected, "damaged password remains available to the repair form as an error");

        JSONArray damagedCurrent = new JSONArray(damagedProfiles);
        damagedCurrent.getJSONObject(1).put("password_cipher", "invalid");
        require(prefs.edit().putString("servers_v2", damagedCurrent.toString()).commit(), "write damaged current-password fixture");
        Map<String, ?> beforeDamagedCurrentActivation = prefs.getAll();
        reopened.activate(secondId);
        require(beforeDamagedCurrentActivation.equals(prefs.getAll()) && reopened.activeId().equals(secondId), "current-ID activation is a no-op without decrypting even a damaged current password");
        require(prefs.edit().putString("servers_v2", damagedProfiles).commit(), "restore readable current credentials");

        reopened.save(migratedId, "Repaired", changed, playlist);
        require(reopened.load().fingerprint().equals(changed.fingerprint())
                && reopened.current().source.id.equals(playlist.id), "damaged server can be repaired with its own credentials and source");
        reopened.activate(secondId);
        require(!reopened.remove(migratedId), "removing inactive server does not disconnect");
        require(reopened.load().fingerprint().equals(second.fingerprint()) && reopened.profiles().size() == 1, "inactive delete preserves current connection");
        require(reopened.remove(secondId), "removing current server reports disconnection");
        require(reopened.load() == null && !reopened.hasConfiguration() && reopened.profiles().isEmpty(), "last server deletion leaves clean setup state");
        String generatedName = reopened.save("", "  ", first, playlist);
        require(reopened.profiles().get(0).name.equals("first.example"), "blank name falls back to hostname");
        require(reopened.activeId().equals(generatedName), "new server can be added after all are removed");
        require(!prefs.getAll().toString().contains(first.password) && !prefs.getAll().toString().contains(second.password), "no fixture password stored in plaintext");
    }

    private void requireActivationRejected(ConfigStore store, SharedPreferences prefs, String id, String description) throws Exception {
        Map<String, ?> before = prefs.getAll();
        ConfigStore.Connection previous = store.current();
        boolean rejected = false;
        try { store.activate(id); } catch (GeneralSecurityException expected) { rejected = true; }
        require(rejected, description + " rejects activation");
        ConfigStore.Connection current = store.current();
        require(before.equals(prefs.getAll()) && current.profileId.equals(previous.profileId)
                && current.namespace.equals(previous.namespace) && store.isCurrent(previous),
                description + " preserves all saved preferences and the previous active connection");
    }

    private void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        checks++;
        Bundle progress = new Bundle();
        progress.putString("stream", "PASS: " + description + "\n");
        sendStatus(0, progress);
    }
}
