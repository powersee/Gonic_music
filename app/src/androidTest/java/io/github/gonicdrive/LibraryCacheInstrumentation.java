package io.github.gonicdrive;

import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.os.Bundle;
import io.github.gonicdrive.api.ServerConfig;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Focused device checks for immutable, versioned library snapshots and private cache contents. */
public final class LibraryCacheInstrumentation extends Instrumentation {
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
        ConfigStore.Connection testConnection = null;
        LibraryRepository repository = LibraryRepository.get(getTargetContext());
        try {
            MockServer server = new MockServer();
            server.start();
            ConfigStore config = new ConfigStore(getTargetContext());
            ServerConfig testConfig = new ServerConfig("http://127.0.0.1:" + server.port(),
                    "cache-test-user", "cache-test-secret");
            config.save("", "Library cache test", testConfig, new ConfigStore.Source("", ""));
            testConnection = config.current();
            require(testConnection != null && config.isCurrent(testConnection), "fixture connection is current");

            LibraryRepository.Query query = new LibraryRepository.Query("albums", "", 0, 100);
            LibraryRepository.Snapshot first = repository.fetch(testConnection, query);
            LibraryRepository.Snapshot second = repository.fetch(testConnection, query);
            require(first.albums.size() == 1 && "Fixture album 1".equals(first.albums.get(0).name),
                    "first response parsed");
            require(second.albums.size() == 1 && "Fixture album 2".equals(second.albums.get(0).name),
                    "second response replaces current snapshot");
            require(repository.cached(testConnection, query).version == second.version,
                    "cached returns newest snapshot");
            require(repository.exact(testConnection, query, Long.toString(first.version)) == first,
                    "exact selects requested historical version");

            java.lang.reflect.Field singleton = LibraryRepository.class.getDeclaredField("instance");
            singleton.setAccessible(true);
            singleton.set(null, null);
            repository = LibraryRepository.get(getTargetContext());
            LibraryRepository.Snapshot restored = repository.exact(testConnection, query,
                    Long.toString(first.version));
            require(restored != null && restored.version == first.version
                    && "Fixture album 1".equals(restored.albums.get(0).name),
                    "cold repository restores exact version from disk");
            boolean immutable = false;
            try { second.albums.clear(); }
            catch (UnsupportedOperationException expected) { immutable = true; }
            require(immutable, "snapshot lists are immutable");
            server.join();

            File cacheDir = new File(getTargetContext().getNoBackupFilesDir(), "library-cache");
            File cacheFile = new File(cacheDir, "library-" + digest(testConnection.namespace) + ".json");
            require(cacheFile.isFile(), "snapshot is persisted in private storage");
            String saved = read(cacheFile);
            require(!saved.contains("cache-test-secret") && !saved.contains(testConfig.baseUrl),
                    "cache omits credentials and server URL");

            String originalProfile = testConnection.profileId;
            config.save("", "Second cache profile", testConfig, new ConfigStore.Source("", ""));
            ConfigStore.Connection secondProfile = config.current();
            require(secondProfile != null && !secondProfile.namespace.equals(testConnection.namespace),
                    "separate profiles have isolated cache namespaces");
            require(repository.cached(secondProfile, query) == null,
                    "same query identifier is not shared across profiles");
            config.save(originalProfile, "Library cache test", testConfig, new ConfigStore.Source("", ""));
            testConnection = config.current();
            repository.removeNamespace(testConnection.namespace);
            require(!cacheFile.exists(), "removed identity cache is purged");
            require(repository.exact(testConnection, query, Long.toString(first.version)) == null,
                    "purged version cannot be selected");

            SongServer songs = new SongServer();
            songs.start();
            ServerConfig songsConfig = new ServerConfig("http://127.0.0.1:" + songs.port(),
                    testConfig.username, testConfig.password);
            config.save(originalProfile, "Library cache test", songsConfig, new ConfigStore.Source("", ""));
            ConfigStore.Connection firstSongProfile = config.current();
            LibraryRepository.Query songsQuery = new LibraryRepository.Query("songs", "", 0, 100);
            LibraryRepository.Snapshot firstSongList = repository.fetch(firstSongProfile, songsQuery);
            config.save("", "Second song profile", songsConfig, new ConfigStore.Source("", ""));
            ConfigStore.Connection secondSongProfile = config.current();
            require(!firstSongProfile.namespace.equals(secondSongProfile.namespace),
                    "profiles using the same server retain separate owners");
            require(repository.cached(secondSongProfile, songsQuery) == null,
                    "same song ID has no cross-profile cached list");
            LibraryRepository.Snapshot secondSongList = repository.fetch(secondSongProfile, songsQuery);
            require("same-song-id".equals(firstSongList.songs.get(0).id)
                    && firstSongList.songs.get(0).id.equals(secondSongList.songs.get(0).id)
                    && !firstSongList.songs.get(0).title.equals(secondSongList.songs.get(0).title),
                    "same song ID resolves only from each profile snapshot");
            songs.join();
            config.save(originalProfile, "Library cache test", testConfig, new ConfigStore.Source("", ""));
            testConnection = config.current();

            BlockingServer delayed = new BlockingServer();
            delayed.start();
            ServerConfig delayedConfig = new ServerConfig("http://127.0.0.1:" + delayed.port(),
                    testConfig.username, testConfig.password);
            config.save(originalProfile, "Library cache test", delayedConfig, new ConfigStore.Source("", ""));
            testConnection = config.current();
            LibraryRepository.Query delayedQuery = new LibraryRepository.Query("albums", "", 0, 100);
            AtomicReference<Throwable> fetchError = new AtomicReference<>();
            ConfigStore.Connection delayedConnection = testConnection;
            LibraryRepository activeRepository = repository;
            Thread fetchThread = new Thread(() -> {
                try { activeRepository.fetch(delayedConnection, delayedQuery); }
                catch (Throwable error) { fetchError.set(error); }
            }, "library-cache-inflight-test");
            fetchThread.start();
            require(delayed.awaitRequest(), "in-flight fetch reached fixture server");
            repository.clear();
            delayed.respond();
            fetchThread.join(10000);
            delayed.join();
            require(!fetchThread.isAlive() && fetchError.get() instanceof java.io.IOException,
                    "clear rejects an in-flight successful network response");
            require(repository.cached(delayedConnection, delayedQuery) == null,
                    "clear leaves no in-flight snapshot behind");
            config.save(originalProfile, "Library cache test", testConfig, new ConfigStore.Source("", ""));
            testConnection = config.current();
            result.putString("stream", "\nPASS: " + checks + " library cache checks\n");
        } catch (Exception | AssertionError error) {
            code = 0;
            result.putString("stream", "\nFAIL: " + error.getClass().getSimpleName() + ": "
                    + (error.getMessage() == null ? "library cache check failed" : error.getMessage()) + "\n");
        } finally {
            if (testConnection != null) {
                try { repository.removeNamespace(testConnection.namespace); }
                catch (Exception ignored) { }
            }
            SharedPreferences.Editor restore = prefs.edit().clear();
            for (Map.Entry<String, ?> entry : original.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String) restore.putString(entry.getKey(), (String) value);
            }
            if (!restore.commit()) {
                code = 0;
                result.putString("stream", "\nFAIL: could not restore emulator preferences\n");
            }
        }
        finish(code, result);
    }

    private void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        checks++;
    }

    private static String digest(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte item : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", item & 0xff));
        return result.toString();
    }

    private static String read(File file) throws Exception {
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            return new String(bytes, 0, offset, StandardCharsets.UTF_8);
        }
    }

    private static byte[] response(int number) {
        String xml = "<?xml version=\"1.0\"?><subsonic-response status=\"ok\" version=\"1.16.1\">"
                + "<albumList2><album id=\"fixture\" name=\"Fixture album " + number
                + "\" artist=\"Fixture artist\" songCount=\"1\" year=\"2026\" duration=\"123\"/>"
                + "</albumList2></subsonic-response>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    private static void sendResponse(Socket client, byte[] body) throws Exception {
        OutputStream output = client.getOutputStream();
        output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/xml; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        output.write(body);
        output.flush();
    }

    private static void drainRequest(Socket client) throws Exception {
        BufferedReader input = new BufferedReader(new InputStreamReader(
                client.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = input.readLine()) != null && !line.isEmpty()) { }
    }

    private static final class MockServer {
        private final ServerSocket socket;
        private final Thread thread;
        private volatile Exception failure;

        MockServer() throws Exception {
            socket = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                try {
                    for (int request = 1; request <= 2; request++) {
                        try (Socket client = socket.accept()) {
                            drainRequest(client);
                            sendResponse(client, response(request));
                        }
                    }
                } catch (Exception error) { failure = error; }
                finally { try { socket.close(); } catch (Exception ignored) { } }
            }, "library-cache-fixture");
        }

        int port() { return socket.getLocalPort(); }
        void start() { thread.start(); }
        void join() throws Exception {
            thread.join(15000);
            if (thread.isAlive()) throw new AssertionError("mock server timed out");
            if (failure != null) throw failure;
        }
    }

    private static final class SongServer {
        private final ServerSocket socket;
        private final Thread thread;
        private volatile Exception failure;

        SongServer() throws Exception {
            socket = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                try {
                    for (int request = 1; request <= 2; request++) {
                        try (Socket client = socket.accept()) {
                            drainRequest(client);
                            String xml = "<?xml version=\"1.0\"?><subsonic-response status=\"ok\" "
                                    + "version=\"1.16.1\"><searchResult3><song id=\"same-song-id\" "
                                    + "title=\"Profile song " + request + "\" artist=\"Fixture artist\" "
                                    + "album=\"Fixture album\" duration=\"123\"/></searchResult3>"
                                    + "</subsonic-response>";
                            sendResponse(client, xml.getBytes(StandardCharsets.UTF_8));
                        }
                    }
                } catch (Exception error) { failure = error; }
                finally { try { socket.close(); } catch (Exception ignored) { } }
            }, "library-cache-song-fixture");
        }

        int port() { return socket.getLocalPort(); }
        void start() { thread.start(); }
        void join() throws Exception {
            thread.join(15000);
            if (thread.isAlive()) throw new AssertionError("song server timed out");
            if (failure != null) throw failure;
        }
    }

    private static final class BlockingServer {
        private final ServerSocket socket;
        private final CountDownLatch request = new CountDownLatch(1);
        private final CountDownLatch response = new CountDownLatch(1);
        private final Thread thread;
        private volatile Exception failure;

        BlockingServer() throws Exception {
            socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                try (Socket client = socket.accept()) {
                    drainRequest(client);
                    request.countDown();
                    if (!response.await(10, TimeUnit.SECONDS)) throw new AssertionError("fixture response timed out");
                    sendResponse(client, response(3));
                } catch (Exception error) { failure = error; }
                finally { try { socket.close(); } catch (Exception ignored) { } }
            }, "library-cache-delayed-fixture");
        }

        int port() { return socket.getLocalPort(); }
        void start() { thread.start(); }
        boolean awaitRequest() throws InterruptedException { return request.await(10, TimeUnit.SECONDS); }
        void respond() { response.countDown(); }
        void join() throws Exception {
            thread.join(12000);
            if (thread.isAlive()) throw new AssertionError("delayed fixture did not stop");
            if (failure != null) throw failure;
        }
    }
}
