package io.github.gonicdrive;

import android.app.Instrumentation;
import android.net.Uri;
import android.os.Bundle;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.cache.CacheSpan;
import androidx.media3.datasource.cache.SimpleCache;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Device-side audio cache checks using only loopback HTTP fixtures. */
@SuppressWarnings("UnsafeOptInUsageError")
public final class AudioCacheInstrumentation extends Instrumentation {
    private static final byte[] FIXTURE_BODY = fixtureBytes(128 * 1024);
    private static final byte[] RANGE_BODY = "01234567".getBytes(StandardCharsets.US_ASCII);
    private int checks;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = -1;
        AudioCache cache = AudioCache.get(getTargetContext());
        String testNamespace = "audio-cache-instrumentation-" + System.currentTimeMillis();
        Set<String> savedNamespaces = Collections.emptySet();
        int originalLimit = 512;
        long originalEvictorLimit = 512L * 1024L * 1024L;
        boolean haveNamespaces = false;
        try {
            ConfigStore store = new ConfigStore(getTargetContext());
            savedNamespaces = new HashSet<>(store.cacheNamespaces());
            haveNamespaces = true;
            Set<String> retained = new HashSet<>(savedNamespaces);
            retained.add(testNamespace);
            retained.add(testNamespace + "-one");
            retained.add(testNamespace + "-two");
            cache.retainNamespaces(retained);

            originalLimit = readIntField(cache, "limitMiB");
            Object evictor = readField(cache, "evictor");
            originalEvictorLimit = readLongField(evictor, "maximumBytes");
            cache.applyLimit(512);
            waitUntilNotClearing(cache, 10000);

            testAuthenticatedVariantsUseOfflineCache(cache, testNamespace);
            testNamespaceIsolation(cache, testNamespace);
            testKeylessBypass(cache);
            testOpaqueMediaUriResolution(cache, testNamespace);
            testOpaqueUriAndRedirectRejection(cache, testNamespace);
            testRangeAndEof();
            testShortRangeRejected();
            testClearWaitsForActiveLease(cache, testNamespace);
            testZeroLimitBypasses(cache, testNamespace, originalLimit);
            testHardBudgetOnUnknownLongStream(cache, testNamespace, evictor, 512L * 1024L * 1024L);
            testNamespaceRetention(cache, testNamespace);

            result.putString("stream", "\nPASS: " + checks + " audio cache checks\n");
        } catch (Exception | AssertionError error) {
            code = 0;
            result.putString("stream", "\nFAIL: " + error.getClass().getSimpleName() + ": "
                    + (error.getMessage() == null ? "audio cache check failed" : error.getMessage()) + "\n");
        } finally {
            try {
                Object evictor = readField(cache, "evictor");
                writeLongField(evictor, "maximumBytes", originalEvictorLimit);
            } catch (Exception ignored) { }
            try { cache.applyLimit(originalLimit); }
            catch (RuntimeException ignored) { }
            try {
                cache.removeNamespace(testNamespace);
                if (haveNamespaces) cache.retainNamespaces(savedNamespaces);
                awaitNoBytes(cache, cache.key(testNamespace, "cleanup"), 5000);
            } catch (Exception ignored) { }
        }
        finish(code, result);
    }

    private void testAuthenticatedVariantsUseOfflineCache(AudioCache cache, String namespace)
            throws Exception {
        String key = cache.key(namespace, "offline-song");
        try (LocalServer server = new LocalServer()) {
            server.start();
            StreamResult first = readCached(cache,
                    server.url("/audio?token=first-private-value"), key);
            require(equal(FIXTURE_BODY, first.body), "authenticated stream is cached completely");
            require(first.uri != null && "gonic-cache".equals(first.uri.getScheme())
                    && !first.uri.toString().contains("token"), "outer stream URI is opaque");
            require(server.requests() == 1, "first cache fill makes one request");
            server.stop();
            StreamResult offline = readCached(cache,
                    "http://127.0.0.1:1/audio?token=rotated-private-value", key);
            require(equal(FIXTURE_BODY, offline.body), "same key plays offline after auth URL changes");
            require(server.requests() == 1, "offline cache hit performs no second network request");
        }
    }

    private void testNamespaceIsolation(AudioCache cache, String namespace) throws Exception {
        String keyA = cache.key(namespace + "-one", "same-song-id");
        String keyB = cache.key(namespace + "-two", "same-song-id");
        try (LocalServer server = new LocalServer()) {
            server.start();
            readCached(cache, server.url("/audio?token=namespace-test"), keyA);
            readCached(cache, server.url("/audio?token=namespace-test"), keyB);
            readCached(cache, server.url("/audio?token=namespace-test"), keyA);
            require(server.requests() == 2, "song keys are isolated by namespace");
        }
    }

    private void testKeylessBypass(AudioCache cache) throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.start();
            DataSource source = cache.dataSourceFactory().createDataSource();
            Uri uri = Uri.parse(server.url("/audio?token=keyless-private-value"));
            byte[] body;
            try {
                source.open(new DataSpec.Builder().setUri(uri).build());
                Uri exposed = source.getUri();
                require(exposed != null && !exposed.toString().contains("token"),
                        "keyless stream still exposes an opaque URI");
                body = drain(source);
            } finally { source.close(); }
            require(equal(FIXTURE_BODY, body), "keyless request streams directly");
            require(server.requests() == 1, "keyless request bypasses cache without retry");
        }
    }

    private void testOpaqueMediaUriResolution(AudioCache cache, String namespace) throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.start();
            String token = "resolver-private-value";
            Uri opaqueUri = new Uri.Builder().scheme("gonic").authority("stream")
                    .appendPath(namespace).appendPath("resolver-song").build();
            DataSource source = cache.dataSourceFactory(uri -> {
                require(opaqueUri.equals(uri), "upstream resolves only the opaque media identity");
                return Uri.parse(server.url("/audio?token=" + token));
            }).createDataSource();
            byte[] body;
            try {
                source.open(new DataSpec.Builder().setUri(opaqueUri)
                        .setKey(cache.key(namespace, "resolver-song")).build());
                Uri exposed = source.getUri();
                require(exposed != null && "gonic-cache".equals(exposed.getScheme())
                        && !exposed.toString().contains(token), "authenticated endpoint stays behind opaque data source");
                body = drain(source);
            } finally { source.close(); }
            require(equal(FIXTURE_BODY, body), "opaque media identifier resolves to playable audio");
            require(server.requests() == 1, "opaque media playback makes one authenticated request");
        }
    }

    private void testOpaqueUriAndRedirectRejection(AudioCache cache, String namespace) throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.start();
            DataSource source = cache.dataSourceFactory().createDataSource();
            Uri requestUri = Uri.parse(server.url("/redirect?token=redirect-private-value"));
            boolean rejected = false;
            try {
                source.open(new DataSpec.Builder().setUri(requestUri)
                        .setKey(cache.key(namespace, "redirect-song")).build());
            } catch (Exception expected) {
                rejected = true;
                require(expected.toString().indexOf("redirect-private-value") < 0,
                        "redirect error omits credential query");
            } finally {
                Uri exposed = source.getUri();
                require(exposed != null && "gonic-cache".equals(exposed.getScheme())
                        && exposed.toString().indexOf("redirect-private-value") < 0,
                        "failed open retains only an opaque URI");
                source.close();
            }
            require(rejected, "HTTP redirects are rejected");
            require(server.requests() >= 1, "redirect fixture received request");
        }
    }

    private void testRangeAndEof() throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.start();
            SecureStreamDataSource source = new SecureStreamDataSource.Factory().createDataSource();
            Uri uri = Uri.parse(server.url("/range"));
            byte[] actual;
            try {
                long openedLength = source.open(new DataSpec.Builder().setUri(uri)
                        .setPosition(2).setLength(3).build());
                require(openedLength == 3, "206 range reports requested byte count");
                actual = drain(source);
            } finally { source.close(); }
            require(equal("234".getBytes(StandardCharsets.US_ASCII), actual), "206 range bytes match");

            SecureStreamDataSource eof = new SecureStreamDataSource.Factory().createDataSource();
            try {
                long length = eof.open(new DataSpec.Builder().setUri(Uri.parse(server.url("/range")))
                        .setPosition(RANGE_BODY.length).build());
                require(length == 0, "416 at exact EOF is an empty successful open");
                byte[] scratch = new byte[8];
                require(eof.read(scratch, 0, scratch.length) == C.RESULT_END_OF_INPUT,
                        "416 exact EOF reads as end of input");
            } finally { eof.close(); }
            require(server.requests() == 2, "range and EOF each use one request");
        }
    }

    private void testShortRangeRejected() throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.start();
            SecureStreamDataSource source = new SecureStreamDataSource.Factory().createDataSource();
            boolean rejected = false;
            try {
                source.open(new DataSpec.Builder().setUri(Uri.parse(server.url("/short")))
                        .setPosition(0).setLength(RANGE_BODY.length).build());
            } catch (Exception expected) {
                rejected = true;
                require(expected.toString().indexOf(server.url("/short")) < 0,
                        "short-range error omits request URL");
            } finally { source.close(); }
            require(rejected, "206 response ending before requested end is rejected");
            require(server.requests() == 1, "short range does not trigger a redirect or retry");
        }
    }

    private void testClearWaitsForActiveLease(AudioCache cache, String namespace) throws Exception {
        String key = cache.key(namespace, "clear-active-song");
        try (LocalServer server = new LocalServer()) {
            server.start();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread reader = new Thread(() -> {
                DataSource source = cache.dataSourceFactory().createDataSource();
                try {
                    source.open(new DataSpec.Builder().setUri(Uri.parse(server.url("/delayed")))
                            .setKey(key).build());
                    drain(source);
                } catch (Throwable error) { failure.set(error); }
                finally {
                    try { source.close(); }
                    catch (Exception error) { failure.compareAndSet(null, error); }
                    done.countDown();
                }
            }, "audio-cache-clear-reader");
            reader.start();
            require(server.awaitDelayedRequest(10, TimeUnit.SECONDS), "active reader reached delayed server");
            cache.clear();
            require(clearTombstoneFile().exists(), "full clear persists tombstone while reader is active");
            server.releaseDelayedResponse();
            require(done.await(15, TimeUnit.SECONDS), "active reader completes after clear request");
            reader.join(1000);
            if (failure.get() != null) throw new AssertionError("active reader failed", failure.get());
            require(awaitKeyBytes(cache, key, 0, 10000), "clear removes writes after active lease ends");
            require(awaitClearTombstone(false, 10000), "successful full clear removes its tombstone");
        }
    }

    private void testZeroLimitBypasses(AudioCache cache, String namespace, int originalLimit)
            throws Exception {
        String key = cache.key(namespace, "zero-limit-song");
        cache.applyLimit(0);
        try (LocalServer server = new LocalServer()) {
            server.start();
            StreamResult result = readCached(cache, server.url("/audio?token=zero-limit"), key);
            require(equal(FIXTURE_BODY, result.body), "zero limit preserves direct playback");
            require(server.requests() == 1, "zero limit sends a direct network request");
            require(awaitKeyBytes(cache, key, 0, 5000), "zero limit adds no cache bytes");
        } finally {
            cache.applyLimit(originalLimit == 0 ? 512 : originalLimit);
            waitUntilNotClearing(cache, 10000);
        }
    }

    private void testHardBudgetOnUnknownLongStream(AudioCache cache, String namespace,
            Object evictor, long originalBudget) throws Exception {
        String key = cache.key(namespace, "bounded-long-stream");
        writeLongField(evictor, "maximumBytes", 256L * 1024L);
        try (LocalServer server = new LocalServer()) {
            server.start();
            DataSource source = cache.dataSourceFactory().createDataSource();
            long bytes = 0;
            try {
                source.open(new DataSpec.Builder().setUri(Uri.parse(server.url("/stream")))
                        .setKey(key).build());
                byte[] buffer = new byte[32 * 1024];
                int count;
                while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
                    if (count > 0) bytes += count;
                }
            } finally { source.close(); }
            require(bytes == LocalServer.STREAM_BYTES, "long unknown-length stream completes under budget");
            require(server.requests() >= 1 && server.requests() <= 2,
                    "budget fallback completes without an unbounded retry loop");
            require(awaitKeyBytes(cache, key, 0, 5000), "256 KiB hard budget never commits an oversized fragment");
        } finally {
            writeLongField(evictor, "maximumBytes", originalBudget);
        }
    }

    private void testNamespaceRetention(AudioCache cache, String namespace) throws Exception {
        String key = cache.key(namespace, "retention-song");
        try (LocalServer server = new LocalServer()) {
            server.start();
            readCached(cache, server.url("/audio?token=retention"), key);
            require(awaitKeyBytes(cache, key, FIXTURE_BODY.length, 5000), "namespace fixture is cached");
            cache.removeNamespace(namespace);
            require(awaitKeyBytes(cache, key, 0, 10000), "retired namespace is removed");
        }
    }

    private StreamResult readCached(AudioCache cache, String url, String key) throws Exception {
        DataSource source = cache.dataSourceFactory().createDataSource();
        byte[] body;
        Uri uri;
        try {
            source.open(new DataSpec.Builder().setUri(Uri.parse(url)).setKey(key).build());
            uri = source.getUri();
            body = drain(source);
        } finally { source.close(); }
        return new StreamResult(body, uri);
    }

    private static byte[] drain(DataSource source) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[32 * 1024];
        int count;
        while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
            if (count > 0) output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static long cachedBytes(AudioCache audioCache, String key) throws Exception {
        audioCache.sizeBytes();
        SimpleCache simpleCache = (SimpleCache) readField(audioCache, "cache");
        if (simpleCache == null) return 0;
        long size = 0;
        for (CacheSpan span : simpleCache.getCachedSpans(key)) size += span.length;
        return size;
    }

    private static boolean awaitKeyBytes(AudioCache cache, String key, long expected, long timeoutMs)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        do {
            if (cachedBytes(cache, key) == expected) return true;
            Thread.sleep(50);
        } while (System.currentTimeMillis() < deadline);
        return cachedBytes(cache, key) == expected;
    }

    private static void awaitNoBytes(AudioCache cache, String key, long timeoutMs) throws Exception {
        awaitKeyBytes(cache, key, 0, timeoutMs);
    }

    private File clearTombstoneFile() {
        return new File(getTargetContext().getNoBackupFilesDir(), "gonic-audio-v1.clear-pending");
    }

    private boolean awaitClearTombstone(boolean expectedExists, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        do {
            if (clearTombstoneFile().exists() == expectedExists) return true;
            Thread.sleep(50);
        } while (System.currentTimeMillis() < deadline);
        return clearTombstoneFile().exists() == expectedExists;
    }

    private static void waitUntilNotClearing(AudioCache cache, long timeoutMs) throws Exception {
        Field field = AudioCache.class.getDeclaredField("clearingRequested");
        field.setAccessible(true);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (field.getBoolean(cache) && System.currentTimeMillis() < deadline) Thread.sleep(50);
        if (field.getBoolean(cache)) throw new AssertionError("audio cache clear did not finish");
    }

    private void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        checks++;
    }

    private static boolean equal(byte[] left, byte[] right) {
        if (left.length != right.length) return false;
        for (int i = 0; i < left.length; i++) if (left[i] != right[i]) return false;
        return true;
    }

    private static byte[] fixtureBytes(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) bytes[i] = (byte) ((i * 31 + 17) & 0xff);
        return bytes;
    }

    private static Object readField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static int readIntField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

    private static long readLongField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(target);
    }

    private static void writeLongField(Object target, String name, long value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.setLong(target, value);
    }

    private static final class StreamResult {
        final byte[] body;
        final Uri uri;
        StreamResult(byte[] body, Uri uri) { this.body = body; this.uri = uri; }
    }

    private static final class LocalServer implements AutoCloseable {
        static final long STREAM_BYTES = 4L * 1024L * 1024L;
        private final ServerSocket socket;
        private final Thread thread;
        private final CountDownLatch delayedRequest = new CountDownLatch(1);
        private final CountDownLatch delayedResponse = new CountDownLatch(1);
        private volatile int requestCount;
        private volatile Throwable failure;

        LocalServer() throws Exception {
            socket = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(this::serve, "audio-cache-loopback-server");
        }

        void start() { thread.start(); }
        int requests() { return requestCount; }
        String url(String path) { return "http://127.0.0.1:" + socket.getLocalPort() + path; }

        boolean awaitDelayedRequest(long timeout, TimeUnit unit) throws InterruptedException {
            return delayedRequest.await(timeout, unit);
        }

        void releaseDelayedResponse() { delayedResponse.countDown(); }

        private void serve() {
            try {
                while (!socket.isClosed()) {
                    try (Socket client = socket.accept()) {
                        Request request = readRequest(client);
                        requestCount++;
                        respond(client, request);
                    }
                }
            } catch (Exception error) {
                if (!socket.isClosed()) failure = error;
            }
        }

        private void respond(Socket client, Request request) throws Exception {
            if (request.path.startsWith("/redirect")) {
                send(client, "302 Found", "Location: http://127.0.0.1:" + socket.getLocalPort()
                        + "/secret?token=redirect-private-value\r\n", new byte[0]);
            } else if (request.path.startsWith("/short")) {
                send(client, "206 Partial Content", "Content-Range: bytes 0-2/8\r\n",
                        new byte[] { '0', '1', '2' });
            } else if (request.path.startsWith("/range")) {
                handleRange(client, request.range);
            } else if (request.path.startsWith("/delayed")) {
                delayedRequest.countDown();
                if (!delayedResponse.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("delayed audio fixture timed out");
                }
                send(client, "200 OK", "", FIXTURE_BODY);
            } else if (request.path.startsWith("/stream")) {
                sendUnknownLongStream(client);
            } else {
                send(client, "200 OK", "", FIXTURE_BODY);
            }
        }

        private static void handleRange(Socket client, String range) throws Exception {
            if (range == null || !range.startsWith("bytes=")) {
                send(client, "200 OK", "", RANGE_BODY);
                return;
            }
            String value = range.substring("bytes=".length());
            int dash = value.indexOf('-');
            int start = Integer.parseInt(value.substring(0, dash));
            if (start >= RANGE_BODY.length) {
                send(client, "416 Range Not Satisfiable",
                        "Content-Range: bytes */" + RANGE_BODY.length + "\r\n", new byte[0]);
                return;
            }
            String endText = value.substring(dash + 1);
            int end = endText.isEmpty() ? RANGE_BODY.length - 1
                    : Math.min(Integer.parseInt(endText), RANGE_BODY.length - 1);
            byte[] body = new byte[end - start + 1];
            System.arraycopy(RANGE_BODY, start, body, 0, body.length);
            send(client, "206 Partial Content", "Content-Range: bytes " + start + "-" + end
                    + "/" + RANGE_BODY.length + "\r\n", body);
        }

        private static void sendUnknownLongStream(Socket client) throws Exception {
            OutputStream output = client.getOutputStream();
            output.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n"
                    + "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            byte[] chunk = fixtureBytes(32 * 1024);
            long remaining = STREAM_BYTES;
            while (remaining > 0) {
                int count = (int) Math.min(chunk.length, remaining);
                output.write(Integer.toHexString(count).getBytes(StandardCharsets.US_ASCII));
                output.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                output.write(chunk, 0, count);
                output.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                remaining -= count;
            }
            output.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            output.flush();
        }

        private static Request readRequest(Socket client) throws Exception {
            BufferedReader input = new BufferedReader(new InputStreamReader(
                    client.getInputStream(), StandardCharsets.US_ASCII));
            String first = input.readLine();
            String path = "/";
            if (first != null) {
                String[] parts = first.split(" ");
                if (parts.length > 1) path = parts[1];
            }
            String range = null;
            String line;
            while ((line = input.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && "range".equalsIgnoreCase(line.substring(0, colon).trim())) {
                    range = line.substring(colon + 1).trim();
                }
            }
            return new Request(path, range);
        }

        private static void send(Socket client, String status, String extraHeaders, byte[] body)
                throws Exception {
            OutputStream output = client.getOutputStream();
            output.write(("HTTP/1.1 " + status + "\r\nContent-Type: audio/mpeg\r\n"
                    + extraHeaders + "Content-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            output.write(body);
            output.flush();
        }

        void stop() throws Exception {
            releaseDelayedResponse();
            socket.close();
            thread.join(3000);
            if (thread.isAlive()) throw new AssertionError("loopback audio server did not stop");
            if (failure != null) throw new AssertionError("loopback audio server failed", failure);
        }

        @Override public void close() throws Exception { stop(); }
    }

    private static final class Request {
        final String path;
        final String range;
        Request(String path, String range) { this.path = path; this.range = range; }
    }
}
