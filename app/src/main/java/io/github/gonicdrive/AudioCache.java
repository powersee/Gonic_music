package io.github.gonicdrive;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import androidx.media3.common.C;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSink;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheEvictor;
import androidx.media3.datasource.cache.CacheSpan;
import androidx.media3.datasource.cache.ContentMetadata;
import androidx.media3.datasource.cache.ContentMetadataMutations;
import androidx.media3.datasource.cache.SimpleCache;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Application-wide audio disk cache with authenticated-URL-safe keys and maintenance. */
@SuppressWarnings("UnsafeOptInUsageError")
public final class AudioCache {
    private static final String KEY_PREFIX = "gonic-audio-v1:";
    private static final String KEY_SUFFIX = ":original-v1";
    private static final String CLEAR_TOMBSTONE_NAME = "gonic-audio-v1.clear-pending";
    private static final String EXPIRY_METADATA_KEY = ContentMetadata.KEY_CUSTOM_PREFIX + "gonic_expiry_ms";
    private static final long RESOURCE_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long MIB = 1024L * 1024L;
    private static final long CACHE_FRAGMENT_BYTES = 2L * MIB;
    private static final Object SINGLETON_LOCK = new Object();
    private static volatile AudioCache singleton;

    private final Context appContext;
    private final Object cacheInitLock = new Object();
    private final Object stateLock = new Object();
    private final Object lifecycleLock = new Object();
    private final Object keyMetadataLock = new Object();
    private final Object clearTombstoneLock = new Object();
    private final ExecutorService maintenance = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "GonicDrive-AudioCache");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger activeCacheReaders = new AtomicInteger();
    private final Map<String, Integer> activeKeys = new HashMap<>();
    private final Set<String> pendingRemovalKeys = new HashSet<>();
    private final Set<String> blockedKeys = new HashSet<>();
    private final Set<String> retiredNamespacePrefixes = new HashSet<>();
    private final Set<String> retainedNamespacePrefixes = new HashSet<>();
    private final DynamicLruCacheEvictor evictor = new DynamicLruCacheEvictor(this, 512L * MIB);

    private volatile int limitMiB = 512;
    private volatile SimpleCache cache;
    private boolean cacheInitializationFailed;
    private boolean clearingRequested;
    private boolean clearingInProgress;
    private boolean limitEvictionPending;
    private boolean retentionConfigured;
    private long clearGeneration;
    private boolean evictionInProgress;

    private AudioCache(Context context) {
        Context application = context.getApplicationContext();
        appContext = application != null ? application : context;
    }

    /** Returns the single process-wide cache instance; this method performs no disk I/O. */
    public static AudioCache get(Context context) {
        if (context == null) throw new IllegalArgumentException("缺少应用上下文");
        AudioCache current = singleton;
        if (current != null) return current;
        synchronized (SINGLETON_LOCK) {
            current = singleton;
            if (current == null) {
                current = new AudioCache(context);
                singleton = current;
            }
        }
        return current;
    }

    /** Factory for cache-backed streams. The cache directory is initialized lazily on open(). */
    public DataSource.Factory dataSourceFactory() {
        return dataSourceFactory(uri -> uri);
    }

    /** Creates a source whose opaque request URI is resolved only inside the playback process. */
    public DataSource.Factory dataSourceFactory(SecureStreamDataSource.UriResolver uriResolver) {
        if (uriResolver == null) throw new IllegalArgumentException("缺少安全音频解析器");
        return () -> new SafeCacheDataSource(uriResolver);
    }

    /** Builds a stable content key without retaining namespace or song identifiers in the key. */
    public String key(String namespace, String songId) {
        if (namespace == null || namespace.trim().isEmpty()
                || songId == null || songId.trim().isEmpty()) {
            throw new IllegalArgumentException("缺少安全音频标识");
        }
        return KEY_PREFIX + sha256(namespace) + ":" + sha256(songId) + KEY_SUFFIX;
    }

    /** Applies a dynamic LRU byte limit. Supported values are 0, 256, 512 and 1024 MiB. */
    public void applyLimit(int requestedLimitMiB) {
        if (requestedLimitMiB != 0 && requestedLimitMiB != 256
                && requestedLimitMiB != 512 && requestedLimitMiB != 1024) {
            throw new IllegalArgumentException("缓存大小设置无效");
        }
        if (requestedLimitMiB == 0) {
            limitMiB = 0;
            evictor.setMaximumBytes(0);
            synchronized (clearTombstoneLock) {
                if (!writeClearTombstoneLocked()) throw new IllegalStateException("音频缓存清理标记写入失败");
                synchronized (stateLock) {
                    clearingRequested = true;
                    clearGeneration++;
                }
            }
        } else {
            limitMiB = requestedLimitMiB;
            evictor.setMaximumBytes(requestedLimitMiB * MIB);
            synchronized (stateLock) { limitEvictionPending = true; }
        }
        requestMaintenance();
    }

    /** Returns the current disk-cache size. Call from a worker thread; initialization may read the index. */
    public long sizeBytes() {
        SimpleCache current = ensureCache();
        if (current == null) return 0;
        try { return current.getCacheSpace(); }
        catch (RuntimeException ignored) { return 0; }
    }

    /** Defers removal until open readers finish and persists intent for restart recovery. */
    public void clear() {
        synchronized (clearTombstoneLock) {
            if (!writeClearTombstoneLocked()) throw new IllegalStateException("音频缓存清理标记写入失败");
            synchronized (stateLock) {
                clearingRequested = true;
                clearGeneration++;
            }
        }
        requestMaintenance();
    }

    /** Keeps only the supplied hashed namespaces and eventually removes all others. */
    public void retainNamespaces(Set<String> namespaces) {
        Set<String> keep = new HashSet<>();
        if (namespaces != null) {
            for (String namespace : namespaces) {
                if (namespace != null && !namespace.trim().isEmpty()) {
                    keep.add(namespacePrefix(namespace));
                }
            }
        }
        synchronized (stateLock) {
            retentionConfigured = true;
            retainedNamespacePrefixes.clear();
            retainedNamespacePrefixes.addAll(keep);
            retiredNamespacePrefixes.clear();
            for (String key : activeKeys.keySet()) {
                String prefix = namespacePrefixFromKey(key);
                if (prefix != null && !keep.contains(prefix)) retiredNamespacePrefixes.add(prefix);
            }
        }
        requestMaintenance();
    }

    /** Marks one hashed namespace for eventual removal without interrupting active playback. */
    public void removeNamespace(String namespace) {
        if (namespace == null || namespace.trim().isEmpty()) return;
        String prefix = namespacePrefix(namespace);
        synchronized (stateLock) {
            retiredNamespacePrefixes.add(prefix);
            retainedNamespacePrefixes.remove(prefix);
        }
        requestMaintenance();
    }

    private SimpleCache ensureCache() {
        SimpleCache current = cache;
        if (current != null) return current;
        synchronized (cacheInitLock) {
            current = cache;
            if (current != null || cacheInitializationFailed) return current;
            SimpleCache created = null;
            try {
                File directory = new File(appContext.getCacheDir(), "gonic-audio-v1");
                synchronized (clearTombstoneLock) {
                    AtomicFile tombstone = clearTombstoneFile();
                    boolean recoverClear = hasClearTombstone(tombstone);
                    if (recoverClear && !deleteCacheDirectorySafely(directory)) {
                        throw new IOException("音频缓存恢复清理失败");
                    }
                    created = new SimpleCache(directory, evictor, new StandaloneDatabaseProvider(appContext));
                    created.checkInitialization();
                    if (recoverClear && !deleteClearTombstoneLocked()) {
                        throw new IOException("音频缓存清理标记删除失败");
                    }
                }
                cache = created;
                evictor.setMaximumBytes(limitMiB * MIB);
                synchronized (stateLock) { limitEvictionPending = true; }
                requestMaintenance();
                current = created;
            } catch (Exception ignored) {
                if (created != null) {
                    try { created.release(); }
                    catch (RuntimeException ignoredRelease) { }
                }
                cacheInitializationFailed = true;
                current = null;
            }
        }
        return current;
    }

    private boolean beginCacheUse(SimpleCache target, String key) {
        synchronized (keyMetadataLock) {
            int priorCount;
            synchronized (lifecycleLock) {
                if (evictionInProgress) return false;
                synchronized (stateLock) {
                    String prefix = namespacePrefixFromKey(key);
                    if (limitMiB == 0 || clearingRequested || clearingInProgress
                            || blockedKeys.contains(key)
                            || (prefix != null && (retiredNamespacePrefixes.contains(prefix)
                                    || (retentionConfigured && !retainedNamespacePrefixes.contains(prefix))))) {
                        return false;
                    }
                    priorCount = activeKeys.containsKey(key) ? activeKeys.get(key) : 0;
                    activeKeys.put(key, priorCount + 1);
                    activeCacheReaders.incrementAndGet();
                }
            }

            try {
                long expiry = target.getContentMetadata(key).get(EXPIRY_METADATA_KEY, C.TIME_UNSET);
                boolean expired = expiry != C.TIME_UNSET && System.currentTimeMillis() >= expiry;
                if (expired && priorCount != 0) {
                    markFailedResource(key);
                    endCacheUse(key);
                    return false;
                }
                if (expired && !removeResourceAndMetadata(target, key)) {
                    markFailedResource(key);
                    endCacheUse(key);
                    return false;
                }

                // Older CacheDataSource versions may have saved a redirected authenticated URI.
                // Always strip it before CacheDataSource can consult or mutate content metadata.
                ContentMetadataMutations safeMetadata = new ContentMetadataMutations()
                        .remove(ContentMetadata.KEY_REDIRECTED_URI);
                if (expiry == C.TIME_UNSET || expired) {
                    safeMetadata.set(EXPIRY_METADATA_KEY, System.currentTimeMillis() + RESOURCE_TTL_MS);
                }
                target.applyContentMetadataMutations(key, safeMetadata);
                return true;
            } catch (Exception ignored) {
                markFailedResource(key);
                endCacheUse(key);
                return false;
            }
        }
    }

    private void decrementActiveKeyLocked(String key) {
        Integer count = activeKeys.get(key);
        if (count == null) return;
        if (count <= 1) activeKeys.remove(key);
        else activeKeys.put(key, count - 1);
        activeCacheReaders.decrementAndGet();
    }

    private void endCacheUse(String key) {
        if (key == null) return;
        boolean keyInactive;
        synchronized (lifecycleLock) {
            synchronized (stateLock) {
                decrementActiveKeyLocked(key);
                keyInactive = !activeKeys.containsKey(key);
            }
            if (keyInactive) evictor.releaseReservationsForKey(key);
        }
        requestMaintenance();
    }

    private void markFailedResource(String key) {
        if (key == null) return;
        synchronized (stateLock) {
            blockedKeys.add(key);
            pendingRemovalKeys.add(key);
        }
    }

    private boolean enterEviction() {
        synchronized (lifecycleLock) {
            if (evictionInProgress || activeCacheReaders.get() != 0) return false;
            evictionInProgress = true;
            return true;
        }
    }

    private void leaveEviction() {
        synchronized (lifecycleLock) {
            evictionInProgress = false;
        }
    }

    private void requestMaintenance() {
        try {
            maintenance.execute(() -> {
                if (cache == null && !cacheInitializationFailed) ensureCache();
                runMaintenance();
            });
        } catch (RuntimeException ignored) { }
    }

    private void runMaintenance() {
        SimpleCache target = cache;
        if (target == null) return;
        while (true) {
            boolean clearNow = false;
            long generation = 0;
            Set<String> keysToRemove = new HashSet<>();
            boolean evictToLimit = false;
            Set<String> knownKeys;
            try { knownKeys = new HashSet<>(target.getKeys()); }
            catch (RuntimeException ignored) { return; }
            synchronized (stateLock) {
                if (cache != target) return;
                if (clearingRequested) {
                    if (clearingInProgress || !activeKeys.isEmpty()) return;
                    clearingInProgress = true;
                    clearNow = true;
                    generation = clearGeneration;
                } else {
                    if (activeCacheReaders.get() == 0 && limitEvictionPending) {
                        limitEvictionPending = false;
                        evictToLimit = true;
                    }
                    for (String key : pendingRemovalKeys) {
                        if (!activeKeys.containsKey(key)) keysToRemove.add(key);
                    }
                    for (String key : knownKeys) {
                        String prefix = namespacePrefixFromKey(key);
                        if (prefix != null && (retiredNamespacePrefixes.contains(prefix)
                                || (retentionConfigured && !retainedNamespacePrefixes.contains(prefix)))
                                && !activeKeys.containsKey(key)) keysToRemove.add(key);
                    }
                }
            }

            if (clearNow) {
                boolean success = removeAllResources(target);
                synchronized (clearTombstoneLock) {
                    boolean sameGeneration;
                    synchronized (stateLock) {
                        clearingInProgress = false;
                        sameGeneration = success && generation == clearGeneration;
                    }
                    if (sameGeneration && deleteClearTombstoneLocked()) {
                        synchronized (stateLock) {
                            if (generation == clearGeneration) {
                                clearingRequested = false;
                                blockedKeys.clear();
                                pendingRemovalKeys.clear();
                            }
                        }
                    } else if (sameGeneration) {
                        return;
                    }
                }
                if (!success) return;
                continue;
            }

            if (evictToLimit) {
                if (enterEviction()) {
                    try { evictor.evictToLimit(target); }
                    finally { leaveEviction(); }
                } else {
                    noteLimitEvictionPending();
                }
            }
            if (keysToRemove.isEmpty()) return;
            boolean success = true;
            for (String key : keysToRemove) {
                if (!removeResourceAndMetadata(target, key)) success = false;
            }
            if (!success) return;
            synchronized (stateLock) {
                pendingRemovalKeys.removeAll(keysToRemove);
                blockedKeys.removeAll(keysToRemove);
            }
        }
    }

    private static boolean removeAllResources(Cache target) {
        Set<String> keys;
        try { keys = new HashSet<>(target.getKeys()); }
        catch (RuntimeException ignored) { return false; }
        boolean success = true;
        for (String key : keys) {
            if (!removeResourceAndMetadata(target, key)) success = false;
        }
        return success;
    }

    private AtomicFile clearTombstoneFile() {
        return new AtomicFile(new File(appContext.getNoBackupFilesDir(), CLEAR_TOMBSTONE_NAME));
    }

    private static boolean hasClearTombstone(AtomicFile tombstone) {
        File base = tombstone.getBaseFile();
        return base.exists() || new File(base.getPath() + ".bak").exists()
                || new File(base.getPath() + ".new").exists();
    }

    /** Must be called while holding clearTombstoneLock. */
    private boolean writeClearTombstoneLocked() {
        AtomicFile tombstone = clearTombstoneFile();
        FileOutputStream output = null;
        try {
            output = tombstone.startWrite();
            output.write(1);
            tombstone.finishWrite(output);
            return hasClearTombstone(tombstone);
        } catch (IOException | RuntimeException ignored) {
            if (output != null) {
                try { tombstone.failWrite(output); }
                catch (RuntimeException ignoredRollback) { }
            }
            return false;
        }
    }

    /** Must be called while holding clearTombstoneLock. */
    private boolean deleteClearTombstoneLocked() {
        AtomicFile tombstone = clearTombstoneFile();
        try {
            tombstone.delete();
            return !hasClearTombstone(tombstone);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean deleteCacheDirectorySafely(File directory) {
        try {
            File cacheRoot = appContext.getCacheDir().getCanonicalFile();
            File expected = new File(cacheRoot, "gonic-audio-v1").getAbsoluteFile();
            if (!expected.getCanonicalFile().equals(expected)
                    || !directory.getCanonicalFile().equals(expected)) return false;
            return deleteCacheTree(expected);
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    private static boolean deleteCacheTree(File target) {
        if (!target.exists()) return true;
        try {
            File absolute = target.getAbsoluteFile();
            File canonical = target.getCanonicalFile();
            if (!canonical.equals(absolute)) return target.delete();
            if (target.isDirectory()) {
                File[] children = target.listFiles();
                if (children == null) return false;
                for (File child : children) {
                    if (!deleteCacheTree(child)) return false;
                }
            }
            return target.delete() || !target.exists();
        } catch (IOException | SecurityException ignored) {
            return false;
        }
    }

    private static boolean removeResourceAndMetadata(Cache target, String key) {
        try {
            target.removeResource(key);
            ContentMetadataMutations mutations = new ContentMetadataMutations()
                    .remove(ContentMetadata.KEY_CONTENT_LENGTH)
                    .remove(ContentMetadata.KEY_REDIRECTED_URI)
                    .remove(EXPIRY_METADATA_KEY);
            target.applyContentMetadataMutations(key, mutations);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String namespacePrefix(String namespace) {
        return KEY_PREFIX + sha256(namespace) + ":";
    }

    private static String namespacePrefixFromKey(String key) {
        if (!isSafeCacheKey(key)) return null;
        return key.substring(0, KEY_PREFIX.length() + 64 + 1);
    }

    private static boolean isSafeCacheKey(String key) {
        if (key == null || !key.startsWith(KEY_PREFIX) || !key.endsWith(KEY_SUFFIX)) return false;
        String body = key.substring(KEY_PREFIX.length(), key.length() - KEY_SUFFIX.length());
        int separator = body.indexOf(':');
        if (separator != 64 || body.indexOf(':', separator + 1) >= 0) return false;
        return isLowerHex(body.substring(0, separator)) && isLowerHex(body.substring(separator + 1));
    }

    private static boolean isLowerHex(String value) {
        if (value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) return false;
        }
        return true;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            char[] digits = "0123456789abcdef".toCharArray();
            char[] output = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int octet = digest[i] & 0xff;
                output[i * 2] = digits[octet >>> 4];
                output[i * 2 + 1] = digits[octet & 0x0f];
            }
            return new String(output);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("安全摘要不可用");
        }
    }

    private final class SafeCacheDataSource implements DataSource {
        private final SecureStreamDataSource.Factory directFactory;
        private final List<TransferListener> listeners = new ArrayList<>();
        private DataSource direct;
        private DataSource cached;
        private DataSpec originalSpec;
        private Uri safeUri;
        private String activeKey;
        private boolean cacheLease;
        private boolean opened;
        private boolean usingCache;
        private long bytesDelivered;

        SafeCacheDataSource(SecureStreamDataSource.UriResolver uriResolver) {
            directFactory = new SecureStreamDataSource.Factory(uriResolver);
            direct = directFactory.createDataSource();
        }

        @Override public long open(DataSpec dataSpec) throws IOException {
            if (opened || cacheLease) throw new IOException("音频请求状态无效");
            originalSpec = dataSpec;
            safeUri = Uri.parse("gonic-cache://content/" + (isSafeCacheKey(dataSpec.key)
                    ? sha256(dataSpec.key) : "stream"));
            bytesDelivered = 0;
            if (!isSafeCacheKey(dataSpec.key)) return openDirect(dataSpec);
            SimpleCache target = ensureCache();
            if (target == null || !beginCacheUse(target, dataSpec.key)) return openDirect(dataSpec);
            activeKey = dataSpec.key;
            cacheLease = true;
            try {
                CacheDataSink.Factory sinkFactory = new CacheDataSink.Factory()
                        .setCache(target)
                        .setFragmentSize(CACHE_FRAGMENT_BYTES)
                        .setBufferSize(64 * 1024);
                CacheDataSource.Factory factory = new CacheDataSource.Factory()
                        .setCache(target)
                        .setCacheWriteDataSinkFactory(sinkFactory)
                        .setUpstreamDataSourceFactory(directFactory)
                        .setCacheKeyFactory(spec -> {
                            if (!isSafeCacheKey(spec.key)) throw new IllegalArgumentException("缺少安全音频标识");
                            return spec.key;
                        })
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
                cached = factory.createDataSource();
                for (TransferListener listener : listeners) cached.addTransferListener(listener);
                DataSpec cacheSpec = dataSpec.buildUpon()
                        .setFlags(dataSpec.flags | DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                        .build();
                long length = cached.open(cacheSpec);
                usingCache = true;
                opened = true;
                return length;
            } catch (IOException | RuntimeException cacheFailure) {
                return failover(dataSpec);
            }
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (!opened) throw new IOException("音频读取状态无效");
            int count;
            if (usingCache) {
                try {
                    count = cached.read(buffer, offset, length);
                } catch (IOException | RuntimeException cacheFailure) {
                    failover(originalSpec);
                    count = direct.read(buffer, offset, length);
                }
            } else {
                count = direct.read(buffer, offset, length);
            }
            if (count > 0) bytesDelivered += count;
            return count;
        }

        @Override public Uri getUri() { return safeUri; }

        @Override public Map<String, List<String>> getResponseHeaders() { return Collections.emptyMap(); }

        @Override public void close() throws IOException {
            boolean hadCacheLease = cacheLease;
            String leasedKey = activeKey;
            boolean wasCache = usingCache;
            opened = false;
            usingCache = false;
            cacheLease = false;
            activeKey = null;
            if (wasCache && cached != null) {
                try { cached.close(); }
                catch (IOException | RuntimeException ignored) { }
            } else {
                direct.close();
            }
            if (hadCacheLease) endCacheUse(leasedKey);
            cached = null;
            originalSpec = null;
            safeUri = null;
            bytesDelivered = 0;
        }

        @Override public void addTransferListener(TransferListener transferListener) {
            if (transferListener == null) return;
            listeners.add(transferListener);
            direct.addTransferListener(transferListener);
            if (cached != null) cached.addTransferListener(transferListener);
        }

        private long openDirect(DataSpec dataSpec) throws IOException {
            try {
                long length = direct.open(dataSpec);
                opened = true;
                usingCache = false;
                return length;
            } catch (IOException failure) {
                if (cacheLease) {
                    markFailedResource(activeKey);
                    endCacheUse(activeKey);
                    cacheLease = false;
                    activeKey = null;
                }
                throw failure;
            }
        }

        private long failover(DataSpec failedSpec) throws IOException {
            markFailedResource(activeKey);
            if (cached != null) {
                try { cached.close(); }
                catch (IOException | RuntimeException ignored) { }
            }
            usingCache = false;
            if (cacheLease) {
                endCacheUse(activeKey);
                cacheLease = false;
                activeKey = null;
            }
            DataSpec resume = adjustedSpec(failedSpec, bytesDelivered);
            try {
                long openedLength = direct.open(resume);
                opened = true;
                return openedLength;
            } catch (IOException failure) {
                opened = false;
                throw failure;
            }
        }

        private DataSpec adjustedSpec(DataSpec spec, long alreadyRead) throws IOException {
            if (alreadyRead == 0) return spec;
            if (spec.position > Long.MAX_VALUE - alreadyRead) throw new IOException("音频数据范围无效");
            DataSpec.Builder builder = spec.buildUpon().setPosition(spec.position + alreadyRead);
            if (spec.length != C.LENGTH_UNSET) builder.setLength(Math.max(0, spec.length - alreadyRead));
            return builder.build();
        }
    }

    /** LRU evictor whose maximum can change while a cache instance remains alive. */
    private static final class DynamicLruCacheEvictor implements CacheEvictor {
        private final AudioCache owner;
        private final TreeSet<CacheSpan> leastRecentlyUsed = new TreeSet<>((left, right) -> {
            long delta = left.lastTouchTimestamp - right.lastTouchTimestamp;
            if (delta == 0) return left.compareTo(right);
            return delta < 0 ? -1 : 1;
        });
        private final Map<String, Long> reservations = new HashMap<>();
        private long maximumBytes;
        private long currentSize;
        private long reservedBytes;

        DynamicLruCacheEvictor(AudioCache owner, long maximumBytes) {
            this.owner = owner;
            this.maximumBytes = maximumBytes;
        }

        synchronized void setMaximumBytes(long value) {
            maximumBytes = Math.max(0, value);
        }

        @Override public boolean requiresCacheSpanTouches() { return true; }

        @Override public void onCacheInitialized() { }

        @Override public synchronized void onStartFile(Cache cache, String key, long position, long length) {
            long reservation = length == C.LENGTH_UNSET
                    ? CACHE_FRAGMENT_BYTES : Math.min(CACHE_FRAGMENT_BYTES, Math.max(0L, length));
            String id = reservationKey(key, position);
            if (reservations.containsKey(id) || !evictWithinBudget(cache, reservation)) {
                owner.noteLimitEvictionPending();
                throw new CacheWriteBudgetExceededException();
            }
            reservations.put(id, reservation);
            reservedBytes += reservation;
        }

        @Override public synchronized void onSpanAdded(Cache cache, CacheSpan span) {
            Long reservation = reservations.remove(reservationKey(span.key, span.position));
            if (reservation != null) reservedBytes = Math.max(0, reservedBytes - reservation);
            if (leastRecentlyUsed.add(span)) currentSize += span.length;
            if (!evictWithinBudget(cache, 0)) owner.noteLimitEvictionPending();
        }

        @Override public synchronized void onSpanRemoved(Cache cache, CacheSpan span) {
            if (leastRecentlyUsed.remove(span)) currentSize = Math.max(0, currentSize - span.length);
        }

        @Override public synchronized void onSpanTouched(Cache cache, CacheSpan oldSpan, CacheSpan newSpan) {
            if (leastRecentlyUsed.remove(oldSpan)) currentSize = Math.max(0, currentSize - oldSpan.length);
            if (leastRecentlyUsed.add(newSpan)) currentSize += newSpan.length;
            if (!evictWithinBudget(cache, 0)) owner.noteLimitEvictionPending();
        }

        synchronized void releaseReservationsForKey(String key) {
            String prefix = key + '\u0000';
            List<String> staleReservations = new ArrayList<>();
            for (String id : reservations.keySet()) {
                if (id.startsWith(prefix)) staleReservations.add(id);
            }
            for (String id : staleReservations) {
                Long length = reservations.remove(id);
                if (length != null) reservedBytes = Math.max(0, reservedBytes - length);
            }
        }

        void evictToLimit(Cache cache) {
            while (true) {
                CacheSpan oldest;
                synchronized (this) {
                    if (currentSize <= maximumBytes || leastRecentlyUsed.isEmpty()) return;
                    oldest = leastRecentlyUsed.first();
                }
                // Cache invokes the evictor under its own lock. Never hold this monitor while
                // calling back into Cache from a non-evictor thread.
                cache.removeSpan(oldest);
            }
        }

        /** Called from CacheEvictor callbacks, where Cache already holds its own lock. */
        private boolean evictWithinBudget(Cache cache, long additionalBytes) {
            while (exceedsLimit(additionalBytes)) {
                CacheSpan candidate = null;
                for (CacheSpan span : leastRecentlyUsed) {
                    if (!owner.isCacheKeyActive(span.key)) {
                        candidate = span;
                        break;
                    }
                }
                if (candidate == null) return false;
                cache.removeSpan(candidate);
            }
            return true;
        }

        private boolean exceedsLimit(long additionalBytes) {
            if (additionalBytes < 0 || currentSize < 0 || reservedBytes < 0) return true;
            if (additionalBytes > maximumBytes || reservedBytes > maximumBytes - additionalBytes) return true;
            return currentSize > maximumBytes - additionalBytes - reservedBytes;
        }

        private static String reservationKey(String key, long position) {
            return key + '\u0000' + position;
        }
    }

    private static final class CacheWriteBudgetExceededException extends IllegalStateException {
        CacheWriteBudgetExceededException() { super("音频缓存空间不足"); }
    }

    private boolean isCacheKeyActive(String key) {
        synchronized (stateLock) { return activeKeys.containsKey(key); }
    }

    private void noteLimitEvictionPending() {
        synchronized (stateLock) { limitEvictionPending = true; }
    }
}
