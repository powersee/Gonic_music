package io.github.gonicdrive;

import android.content.Context;
import android.util.AtomicFile;
import io.github.gonicdrive.api.Album;
import io.github.gonicdrive.api.GonicClient;
import io.github.gonicdrive.api.Playlist;
import io.github.gonicdrive.api.Song;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Identity-partitioned, bounded cache for library query snapshots.
 *
 * <p>All methods are synchronous by design: callers must invoke any operation that may touch disk
 * or network from their own worker thread. The repository never waits on an executor, so callers
 * may safely use their existing worker pools.</p>
 */
public final class LibraryRepository {
    private static final long MAX_BYTES = 20L * 1024L * 1024L;
    private static final int MAX_QUERIES = 100;
    private static final int MAX_VERSIONS_PER_QUERY = 3;
    private static final long FRESH_MILLIS = 5L * 60L * 1000L;
    private static final int SCHEMA_VERSION = 1;
    private static final AtomicLong VERSIONS = new AtomicLong(System.currentTimeMillis());
    private static volatile LibraryRepository instance;

    private final Context context;
    private final File directory;
    private final ConfigStore configs;
    private final LinkedHashMap<CacheKey, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, Long> epochs = new HashMap<>();
    private final Set<String> retainedNamespaces = new HashSet<>();
    private final Set<String> loadedNamespaces = new HashSet<>();
    private boolean retentionInitialized;
    private long globalEpoch;

    public static LibraryRepository get(Context context) {
        LibraryRepository value = instance;
        if (value == null) {
            synchronized (LibraryRepository.class) {
                value = instance;
                if (value == null) {
                    value = new LibraryRepository(context.getApplicationContext());
                    instance = value;
                }
            }
        }
        return value;
    }

    private LibraryRepository(Context context) {
        this.context = context;
        configs = new ConfigStore(context);
        directory = new File(context.getNoBackupFilesDir(), "library-cache");
    }

    /** A stable key for one logical library request. */
    public static final class Query {
        public final String kind;
        public final String id;
        public final int offset;
        public final int size;

        public Query(String kind, String id, int offset, int size) {
            if (!("albums".equals(kind) || "songs".equals(kind) || "playlists".equals(kind)
                    || "album".equals(kind) || "playlist".equals(kind))) {
                throw new IllegalArgumentException("音乐库查询类型无效");
            }
            String queryId = id == null ? "" : id;
            if (("album".equals(kind) || "playlist".equals(kind)) && queryId.trim().isEmpty()) {
                throw new IllegalArgumentException("专辑或歌单编号不能为空");
            }
            if (("albums".equals(kind) || "songs".equals(kind) || "playlists".equals(kind))
                    && !queryId.isEmpty()) {
                throw new IllegalArgumentException("列表查询不能带编号");
            }
            if (offset < 0 || size < 1 || size > 500) {
                throw new IllegalArgumentException("分页参数无效");
            }
            this.kind = kind;
            this.id = queryId;
            this.offset = offset;
            this.size = size;
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Query)) return false;
            Query value = (Query) other;
            return offset == value.offset && size == value.size && kind.equals(value.kind)
                    && id.equals(value.id);
        }

        @Override public int hashCode() {
            int result = kind.hashCode();
            result = 31 * result + id.hashCode();
            result = 31 * result + offset;
            return 31 * result + size;
        }
    }

    /** Immutable result and identity for one library query. */
    public static final class Snapshot {
        public final String owner;
        public final Query query;
        public final long version;
        public final long updatedAt;
        public final List<Album> albums;
        public final List<Playlist> playlists;
        public final List<Song> songs;

        private Snapshot(String owner, Query query, long version, long updatedAt,
                List<Album> albums, List<Playlist> playlists, List<Song> songs) {
            this.owner = owner;
            this.query = query;
            this.version = version;
            this.updatedAt = updatedAt;
            this.albums = immutable(albums);
            this.playlists = immutable(playlists);
            this.songs = immutable(songs);
        }

        /** True for five minutes after the successful response was received. */
        public boolean fresh() {
            long age = System.currentTimeMillis() - updatedAt;
            return age >= 0 && age <= FRESH_MILLIS;
        }

        private static <T> List<T> immutable(List<T> values) {
            return Collections.unmodifiableList(new ArrayList<>(values));
        }
    }

    /** Returns the newest memory/disk snapshot, or null when this query has no saved result. */
    public Snapshot cached(ConfigStore.Connection connection, Query query) throws IOException {
        requireIdentity(connection);
        synchronized (this) {
            ensureAllowed(connection.namespace);
            CacheKey key = new CacheKey(connection.namespace, query);
            Entry value = entries.get(key);
            if (value == null) {
                try {
                    loadNamespaceLocked(connection.namespace);
                    trimLocked();
                } catch (IOException ignored) {
                    // A broken/unavailable cache must never block a normal network request.
                }
                value = entries.get(key);
            }
            return value == null || value.versions.isEmpty() ? null : value.versions.get(0);
        }
    }

    /** Fetches one query and stores a versioned immutable snapshot. Call only from a worker thread. */
    public Snapshot fetch(ConfigStore.Connection connection, Query query) throws IOException {
        requireIdentity(connection);
        final long epoch;
        final long startedGlobalEpoch;
        synchronized (this) {
            ensureAllowed(connection.namespace);
            epoch = epoch(connection.namespace);
            startedGlobalEpoch = globalEpoch;
        }

        GonicClient api = new GonicClient(connection.config);
        List<Album> albums = Collections.emptyList();
        List<Playlist> playlists = Collections.emptyList();
        List<Song> songs = Collections.emptyList();
        if ("albums".equals(query.kind)) albums = api.albums(query.size, query.offset);
        else if ("songs".equals(query.kind)) songs = api.songs(query.size, query.offset);
        else if ("playlists".equals(query.kind)) playlists = api.playlists();
        else if ("album".equals(query.kind)) songs = api.albumSongs(query.id);
        else songs = api.playlistSongs(query.id);

        requireIdentity(connection);
        Snapshot result = new Snapshot(connection.namespace, query, nextVersion(),
                System.currentTimeMillis(), albums, playlists, songs);
        synchronized (this) {
            if (epoch(connection.namespace) != epoch || globalEpoch != startedGlobalEpoch
                    || !isAllowed(connection.namespace)) {
                throw new IOException("连接身份已变更，请刷新音乐库后重试");
            }
            CacheKey key = new CacheKey(connection.namespace, query);
            Entry entry = entries.get(key);
            if (entry == null) {
                entry = new Entry();
                entries.put(key, entry);
            }
            entry.versions.add(0, result);
            loadedNamespaces.add(connection.namespace);
            while (entry.versions.size() > MAX_VERSIONS_PER_QUERY) entry.versions.remove(entry.versions.size() - 1);
            try {
                trimLocked();
                if (entries.containsKey(key)) persistNamespaceLocked(connection.namespace);
            } catch (IOException ignored) {
                // Return the successful response even when private storage is full or unavailable.
            }
        }
        return result;
    }

    /** Returns the requested historical version; never substitutes a newer list. */
    public Snapshot exact(ConfigStore.Connection connection, Query query, String version)
            throws IOException {
        requireIdentity(connection);
        if (version == null || version.isEmpty()) return null;
        final long wanted;
        try {
            wanted = Long.parseLong(version);
        } catch (NumberFormatException invalid) {
            return null;
        }
        synchronized (this) {
            ensureAllowed(connection.namespace);
            CacheKey key = new CacheKey(connection.namespace, query);
            Entry entry = entries.get(key);
            if (entry == null) {
                try {
                    loadNamespaceLocked(connection.namespace);
                    trimLocked();
                } catch (IOException ignored) {
                    // Historical cache misses are handled as an explicit reselect by the service.
                }
                entry = entries.get(key);
            }
            if (entry == null) return null;
            for (Snapshot snapshot : entry.versions) {
                if (snapshot.version == wanted && connection.namespace.equals(snapshot.owner)) return snapshot;
            }
            return null;
        }
    }

    /** Removes every cached query for one identity and invalidates its outstanding fetches. */
    public synchronized void removeNamespace(String namespace) throws IOException {
        if (namespace == null || namespace.isEmpty()) return;
        bumpEpoch(namespace);
        retainedNamespaces.remove(namespace);
        loadedNamespaces.remove(namespace);
        Iterator<Map.Entry<CacheKey, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            if (namespace.equals(iterator.next().getKey().namespace)) iterator.remove();
        }
        deleteFile(namespace);
    }

    /** Retains cache partitions for the currently saved profiles and purges all others. */
    public synchronized void retainNamespaces(Set<String> namespaces) throws IOException {
        cleanupAtomicArtifactsLocked();
        Set<String> keep = namespaces == null ? Collections.emptySet() : new HashSet<>(namespaces);
        Set<String> known = new HashSet<>(retainedNamespaces);
        known.addAll(loadedNamespaces);
        for (CacheKey key : entries.keySet()) known.add(key.namespace);
        File[] files = listFiles();
        for (File file : files) {
            if (file.length() > MAX_BYTES) {
                deleteAtomicFile(file);
                continue;
            }
            String owner = readOwner(file);
            if (owner != null) known.add(owner);
            else deleteAtomicFile(file);
        }
        for (String namespace : known) {
            if (!keep.contains(namespace)) removeNamespace(namespace);
        }
        for (String namespace : keep) {
            if (namespace != null && !namespace.isEmpty()) {
                retainedNamespaces.add(namespace);
                epochs.putIfAbsent(namespace, 0L);
            }
        }
        retentionInitialized = true;
        trimLocked();
    }

    /** Clears all memory and private files; in-flight results cannot recreate a deleted cache. */
    public synchronized void clear() throws IOException {
        cleanupAtomicArtifactsLocked();
        Set<String> known = new HashSet<>(retainedNamespaces);
        known.addAll(loadedNamespaces);
        for (CacheKey key : entries.keySet()) known.add(key.namespace);
        for (File file : listFiles()) {
            String owner = readOwner(file);
            if (owner != null) known.add(owner);
        }
        for (String namespace : known) bumpEpoch(namespace);
        globalEpoch++;
        entries.clear();
        loadedNamespaces.clear();
        retainedNamespaces.clear();
        retentionInitialized = false;
        for (File file : listFiles()) deleteAtomicFile(file);
    }

    /** Returns persisted cache bytes. Call from a worker thread. */
    public synchronized long sizeBytes() throws IOException {
        cleanupAtomicArtifactsLocked();
        long total = 0;
        for (File file : listFiles()) total += file.length();
        return total;
    }

    private void requireIdentity(ConfigStore.Connection connection) throws IOException {
        if (connection == null || connection.config == null || connection.namespace == null
                || connection.namespace.isEmpty() || !configs.isCurrent(connection)) {
            throw new IOException("连接身份已变更，请刷新音乐库后重试");
        }
    }

    private void ensureAllowed(String namespace) throws IOException {
        if (isAllowed(namespace)) return;
        try {
            ConfigStore.Connection current = configs.current();
            if (current != null && namespace.equals(current.namespace)) {
                retainedNamespaces.add(namespace);
                return;
            }
        } catch (java.security.GeneralSecurityException ignored) {
            // Continue to reject identities that cannot be verified.
        }
        throw new IOException("此服务器配置已删除，请重新连接后重试");
    }

    private boolean isAllowed(String namespace) {
        return !retentionInitialized || retainedNamespaces.contains(namespace);
    }

    private long epoch(String namespace) {
        Long value = epochs.get(namespace);
        return value == null ? 0L : value;
    }

    private void bumpEpoch(String namespace) {
        epochs.put(namespace, epoch(namespace) + 1L);
    }

    private void loadNamespaceLocked(String namespace) throws IOException {
        File file = fileFor(namespace);
        if (!file.isFile() && new File(file.getPath() + ".bak").isFile()) {
            cleanupAtomicArtifactsLocked();
        }
        if (!loadedNamespaces.add(namespace)) return;
        if (!file.isFile()) return;
        if (file.length() > MAX_BYTES) {
            deleteAtomicFile(file);
            return;
        }
        byte[] buffer = new byte[8192];
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (java.io.InputStream input = new AtomicFile(file).openRead()) {
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
        try {
            JSONObject root = new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            if (root.optInt("schema", -1) != SCHEMA_VERSION
                    || !namespace.equals(root.optString("owner", ""))) {
                deleteAtomicFile(file);
                return;
            }
            JSONArray queries = root.optJSONArray("queries");
            if (queries == null) {
                deleteAtomicFile(file);
                return;
            }
            for (int i = 0; i < queries.length(); i++) {
                JSONObject saved = queries.optJSONObject(i);
                if (saved == null) continue;
                Query query;
                try {
                    query = new Query(saved.getString("kind"), saved.optString("id", ""),
                            saved.getInt("offset"), saved.getInt("size"));
                } catch (Exception malformed) {
                    continue;
                }
                CacheKey key = new CacheKey(namespace, query);
                Entry entry = new Entry();
                JSONArray versions = saved.optJSONArray("versions");
                if (versions != null) {
                    for (int j = 0; j < versions.length() && entry.versions.size() < MAX_VERSIONS_PER_QUERY; j++) {
                        JSONObject data = versions.optJSONObject(j);
                        if (data == null) continue;
                        try { entry.versions.add(parseSnapshot(namespace, query, data)); }
                        catch (Exception malformed) { /* Ignore an incomplete record, not other queries. */ }
                    }
                }
                if (!entry.versions.isEmpty()) entries.put(key, entry);
            }
        } catch (JSONException malformed) {
            deleteAtomicFile(file);
        }
    }

    private String readOwner(File file) {
        if (file.length() > MAX_BYTES) return null;
        try (java.io.InputStream input = new AtomicFile(file).openRead()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8))
                    .optString("owner", "");
        } catch (Exception malformed) {
            return null;
        }
    }

    private void cleanupAtomicArtifactsLocked() throws IOException {
        if (!directory.isDirectory()) return;
        File[] artifacts = directory.listFiles((parent, name) -> name.startsWith("library-")
                && (name.endsWith(".json.new") || name.endsWith(".json.bak")));
        if (artifacts == null) return;
        for (File artifact : artifacts) {
            String name = artifact.getName();
            boolean isNew = name.endsWith(".json.new");
            String baseName = name.substring(0, name.length() - (isNew ? 4 : 4));
            File base = new File(directory, baseName);
            if (isNew) {
                if (!artifact.delete() && artifact.exists()) throw new IOException("无法清理音乐库临时缓存");
                continue;
            }
            try (java.io.InputStream ignored = new AtomicFile(base).openRead()) {
                // AtomicFile.openRead promotes a valid backup to its base file.
            } catch (IOException unavailable) {
                if (!base.exists()) new AtomicFile(base).delete();
                // Keep a backup beside an existing base when storage is temporarily unreadable.
            }
        }
    }

    private void trimLocked() throws IOException {
        cleanupAtomicArtifactsLocked();
        File[] diskFiles = listFiles();
        List<File> loadOrder = new ArrayList<>();
        Collections.addAll(loadOrder, diskFiles);
        Collections.sort(loadOrder, (left, right) -> Long.compare(left.lastModified(), right.lastModified()));
        for (File file : loadOrder) {
            String owner = readOwner(file);
            if (owner == null || owner.isEmpty()) file.delete();
            else if (!loadedNamespaces.contains(owner)) {
                try { loadNamespaceLocked(owner); }
                catch (IOException unavailable) { /* An unreadable cache must not block networking. */ }
            }
        }
        Set<String> changed = new HashSet<>();
        while (entries.size() > MAX_QUERIES || estimatedBytesLocked() > MAX_BYTES) {
            Iterator<Map.Entry<CacheKey, Entry>> iterator = entries.entrySet().iterator();
            if (!iterator.hasNext()) break;
            CacheKey removed = iterator.next().getKey();
            changed.add(removed.namespace);
            iterator.remove();
        }
        for (String namespace : changed) persistNamespaceLocked(namespace);
    }

    private long estimatedBytesLocked() {
        long total = 0;
        for (Map.Entry<CacheKey, Entry> entry : entries.entrySet()) {
            total += queryJson(entry.getKey().query, entry.getValue()).toString()
                    .getBytes(StandardCharsets.UTF_8).length;
        }
        return total;
    }

    private void persistNamespaceLocked(String namespace) throws IOException {
        JSONArray queries = new JSONArray();
        for (Map.Entry<CacheKey, Entry> entry : entries.entrySet()) {
            if (namespace.equals(entry.getKey().namespace)) {
                queries.put(queryJson(entry.getKey().query, entry.getValue()));
            }
        }
        if (queries.length() == 0) {
            deleteFile(namespace);
            return;
        }
        JSONObject root = new JSONObject();
        try {
            root.put("schema", SCHEMA_VERSION).put("owner", namespace).put("queries", queries);
        } catch (JSONException impossible) {
            throw new IOException("无法保存音乐库缓存");
        }
        byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
        AtomicFile atomic = new AtomicFile(fileFor(namespace));
        FileOutputStream output = null;
        try {
            output = atomic.startWrite();
            output.write(bytes);
            output.flush();
            atomic.finishWrite(output);
        } catch (IOException failure) {
            if (output != null) atomic.failWrite(output);
            throw new IOException("无法保存音乐库缓存");
        }
        trimDiskLocked();
    }

    private void trimDiskLocked() throws IOException {
        cleanupAtomicArtifactsLocked();
        File[] files = listFiles();
        long bytes = 0;
        for (File file : files) bytes += file.length();
        if (bytes <= MAX_BYTES) return;
        // Evict least-recently-updated namespace snapshots. The in-memory query LRU remains authoritative.
        List<File> ordered = new ArrayList<>();
        Collections.addAll(ordered, files);
        Collections.sort(ordered, (left, right) -> Long.compare(left.lastModified(), right.lastModified()));
        for (File file : ordered) {
            if (bytes <= MAX_BYTES) break;
            long fileBytes = file.length();
            deleteAtomicFile(file);
            bytes -= fileBytes;
        }
    }

    private void deleteFile(String namespace) throws IOException {
        deleteAtomicFile(fileFor(namespace));
    }

    private void deleteAtomicFile(File file) throws IOException {
        new AtomicFile(file).delete();
        for (String suffix : new String[] {".bak", ".new"}) {
            File companion = new File(file.getPath() + suffix);
            if (!companion.delete() && companion.exists()) throw new IOException("无法清理音乐库缓存");
        }
        if (!file.delete() && file.exists()) throw new IOException("无法清理音乐库缓存");
    }

    private File fileFor(String namespace) throws IOException {
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("无法创建音乐库缓存目录");
        }
        return new File(directory, "library-" + digest(namespace) + ".json");
    }

    private File[] listFiles() {
        File[] files = directory.listFiles((parent, name) -> name.startsWith("library-") && name.endsWith(".json"));
        return files == null ? new File[0] : files;
    }

    private static String digest(String value) throws IOException {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", item & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("无法创建音乐库缓存文件名");
        }
    }

    private static long nextVersion() {
        return VERSIONS.updateAndGet(previous -> Math.max(System.currentTimeMillis(), previous + 1));
    }

    private static JSONObject queryJson(Query query, Entry entry) {
        JSONObject object = new JSONObject();
        JSONArray versions = new JSONArray();
        try {
            object.put("kind", query.kind).put("id", query.id).put("offset", query.offset)
                    .put("size", query.size);
            for (Snapshot snapshot : entry.versions) versions.put(snapshotJson(snapshot));
            object.put("versions", versions);
        } catch (JSONException impossible) {
            throw new IllegalStateException("JSON encoding failure", impossible);
        }
        return object;
    }

    private static JSONObject snapshotJson(Snapshot snapshot) {
        JSONObject object = new JSONObject();
        JSONArray albums = new JSONArray(), playlists = new JSONArray(), songs = new JSONArray();
        try {
            object.put("version", snapshot.version).put("updated_at", snapshot.updatedAt);
            for (Album album : snapshot.albums) albums.put(new JSONObject()
                    .put("id", album.id).put("name", album.name).put("artist", album.artist)
                    .put("song_count", album.songCount).put("year", album.year)
                    .put("duration", album.durationSeconds));
            for (Playlist playlist : snapshot.playlists) playlists.put(new JSONObject()
                    .put("id", playlist.id).put("name", playlist.name).put("song_count", playlist.songCount));
            for (Song song : snapshot.songs) songs.put(new JSONObject()
                    .put("id", song.id).put("title", song.title).put("artist", song.artist)
                    .put("album", song.album).put("duration", song.durationSeconds));
            object.put("albums", albums).put("playlists", playlists).put("songs", songs);
        } catch (JSONException impossible) {
            throw new IllegalStateException("JSON encoding failure", impossible);
        }
        return object;
    }

    private static Snapshot parseSnapshot(String owner, Query query, JSONObject object)
            throws JSONException {
        List<Album> albums = new ArrayList<>();
        List<Playlist> playlists = new ArrayList<>();
        List<Song> songs = new ArrayList<>();
        JSONArray values = object.optJSONArray("albums");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.getJSONObject(i);
            albums.add(new Album(item.getString("id"), item.optString("name", ""),
                    item.optString("artist", ""), item.optInt("song_count"), item.optInt("year"),
                    item.optLong("duration")));
        }
        values = object.optJSONArray("playlists");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.getJSONObject(i);
            playlists.add(new Playlist(item.getString("id"), item.optString("name", ""),
                    item.optInt("song_count")));
        }
        values = object.optJSONArray("songs");
        if (values != null) for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.getJSONObject(i);
            songs.add(new Song(item.getString("id"), item.optString("title", ""),
                    item.optString("artist", ""), item.optString("album", ""), item.optLong("duration")));
        }
        return new Snapshot(owner, query, object.getLong("version"), object.getLong("updated_at"),
                albums, playlists, songs);
    }

    private static final class CacheKey {
        final String namespace;
        final Query query;
        CacheKey(String namespace, Query query) { this.namespace = namespace; this.query = query; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof CacheKey)) return false;
            CacheKey key = (CacheKey) other;
            return namespace.equals(key.namespace) && query.equals(key.query);
        }
        @Override public int hashCode() { return 31 * namespace.hashCode() + query.hashCode(); }
    }

    private static final class Entry {
        final List<Snapshot> versions = new ArrayList<>();
    }
}
