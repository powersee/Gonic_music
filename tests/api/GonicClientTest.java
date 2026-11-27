import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import io.github.gonicdrive.api.Album;
import io.github.gonicdrive.api.GonicClient;
import io.github.gonicdrive.api.Playlist;
import io.github.gonicdrive.api.ServerConfig;
import io.github.gonicdrive.api.Song;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Standalone contract and security tests. No Android runtime, JUnit, or real server is required. */
public final class GonicClientTest {
    private static final String USERNAME = "测试 用户+&=/?:#";
    private static final String PASSWORD = "秘密 password+&=/?:#";
    private static final String RAW_ERROR = "PRIVATE_SERVER_RESPONSE_SENTINEL";
    private static final String OK = "<subsonic-response xmlns=\"http://subsonic.org/restapi\""
            + " status=\"ok\" version=\"1.16.1\"/>";
    private static int assertions;
    private static int cases;

    private GonicClientTest() { }

    public static void main(String[] args) throws Exception {
        run("configuration normalization and validation without DNS", new CheckedRunnable() {
            @Override public void run() throws Exception { testConfig(); }
        });
        run("opaque configuration fingerprint and immutable model contract", new CheckedRunnable() {
            @Override public void run() throws Exception { testFingerprintAndModels(); }
        });
        try (Fixture fixture = new Fixture()) {
            run("ping token authentication, UTF-8 query and proxy path", new CheckedRunnable() {
                @Override public void run() throws Exception { testPing(fixture); }
            });
            run("fresh random salt for every URL", new CheckedRunnable() {
                @Override public void run() throws Exception { testFreshSalt(fixture); }
            });
            run("namespaced random songs, XML escapes and long durations", new CheckedRunnable() {
                @Override public void run() throws Exception { testRandomSongs(fixture); }
            });
            run("missing, fractional, negative and invalid durations", new CheckedRunnable() {
                @Override public void run() throws Exception { testDurations(fixture); }
            });
            run("empty playlists and playlist summaries", new CheckedRunnable() {
                @Override public void run() throws Exception { testPlaylists(fixture); }
            });
            run("playlist entries and reserved-character playlist ID", new CheckedRunnable() {
                @Override public void run() throws Exception { testPlaylistSongs(fixture); }
            });
            run("album listing metadata, pagination and immutable results", new CheckedRunnable() {
                @Override public void run() throws Exception { testAlbums(fixture); }
            });
            run("album songs, reserved ID and safe XML parsing", new CheckedRunnable() {
                @Override public void run() throws Exception { testAlbumSongs(fixture); }
            });
            run("search-all songs, parameters and safe XML parsing", new CheckedRunnable() {
                @Override public void run() throws Exception { testSongs(fixture); }
            });
            run("album and song invalid pagination performs no network", new CheckedRunnable() {
                @Override public void run() throws Exception { testPageArguments(fixture); }
            });
            run("original stream URL and reserved-character song ID", new CheckedRunnable() {
                @Override public void run() throws Exception { testStreamUrl(fixture); }
            });
            run("Subsonic authentication, permission and protocol failures", new CheckedRunnable() {
                @Override public void run() throws Exception { testProtocolErrors(fixture); }
            });
            run("HTTP error mapping and confidential error bodies", new CheckedRunnable() {
                @Override public void run() throws Exception { testHttpErrors(fixture); }
            });
            run("malformed and structurally invalid XML", new CheckedRunnable() {
                @Override public void run() throws Exception { testMalformedXml(fixture); }
            });
            run("DOCTYPE, internal entities, external entities and UTF-16 rejection", new CheckedRunnable() {
                @Override public void run() throws Exception { testEntities(fixture); }
            });
            run("all redirect statuses rejected without following Location", new CheckedRunnable() {
                @Override public void run() throws Exception { testRedirects(fixture); }
            });
            run("declared and chunked response size limits", new CheckedRunnable() {
                @Override public void run() throws Exception { testResponseLimits(fixture); }
            });
            run("deep XML rejected and successful requests after failures", new CheckedRunnable() {
                @Override public void run() throws Exception { testDepthAndRecovery(fixture); }
            });
            run("invalid arguments rejected without network requests", new CheckedRunnable() {
                @Override public void run() throws Exception { testArguments(fixture); }
            });
            run("local slow response triggers read timeout", new CheckedRunnable() {
                @Override public void run() throws Exception { testReadTimeout(); }
            });
            run("network failure stays Chinese and contains no URL or cause", new CheckedRunnable() {
                @Override public void run() throws Exception { testNetworkFailure(fixture); }
            });
        }
        System.out.println("PASS: " + cases + " test groups, " + assertions + " assertions");
    }

    private static void testConfig() throws Exception {
        equals("https://example.invalid/proxy/music", new ServerConfig(
                "  HTTPS://EXAMPLE.invalid/proxy/music/rest///  ", "u", "p").baseUrl,
                "strip trailing rest without losing proxy prefix");
        equals("http://example.invalid:8080", new ServerConfig(
                "http://EXAMPLE.invalid:8080/rest/", "u", "p").baseUrl, "root rest");
        equals("https://example.invalid", new ServerConfig(
                "https://example.invalid////", "u", "p").baseUrl, "root trailing slash");
        equals("https://example.invalid/restaurant", new ServerConfig(
                "https://example.invalid/restaurant/", "u", "p").baseUrl, "rest is a path segment");
        equals("https://example.invalid/rest/proxy", new ServerConfig(
                "https://example.invalid/rest/proxy/rest/", "u", "p").baseUrl,
                "only final rest removed");
        equals("http://[::1]:65535/prefix", new ServerConfig(
                "http://[::1]:65535/prefix/rest", "u", "p").baseUrl, "IPv6 literal");
        equals("https://example.invalid/%E9%9F%B3%E4%B9%90", new ServerConfig(
                "https://example.invalid/音乐/rest/", "u", "p").baseUrl, "Unicode proxy prefix");
        equals("https://example.invalid/a%20b", new ServerConfig(
                "https://example.invalid/a%20b/rest/", "u", "p").baseUrl,
                "encoded path not double encoded");
        String[] invalid = {null, "", " ", "ftp://example.invalid", "file:///tmp/music",
                "example.invalid", "//example.invalid", "http://", "http:///music",
                "http://bad_host", "http://-bad.invalid", "http://bad-.invalid",
                "http://bad..invalid", "http://999.999.999.999", "http://example.invalid:0",
                "http://example.invalid:65536", "http://example.invalid:-1",
                "http://example.invalid:abc", "http://example.invalid?", "http://example.invalid?a=b",
                "http://example.invalid#", "http://example.invalid#fragment",
                "http://user@example.invalid", "http://user:password@example.invalid",
                "http://example.invalid/path with space", "http://[broken]"};
        for (final String address : invalid) {
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() { new ServerConfig(address, "u", "p"); }
            });
        }
        for (final String empty : new String[] {null, "", " \t "}) {
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() { new ServerConfig("http://example.invalid", empty, "p"); }
            });
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() { new ServerConfig("http://example.invalid", "u", empty); }
            });
        }
        ServerConfig preserved = new ServerConfig("http://unresolved-name.invalid", " u ", " p ");
        equals(" u ", preserved.username, "username spaces preserved");
        equals(" p ", preserved.password, "password spaces preserved");
    }

    private static void testFingerprintAndModels() throws Exception {
        ServerConfig a = new ServerConfig("http://example.invalid/proxy/rest/", "ab", "c");
        ServerConfig same = new ServerConfig("http://example.invalid/proxy", "ab", "c");
        equals(a.fingerprint(), same.fingerprint(), "normalized configuration has stable fingerprint");
        check(a.fingerprint().matches("[0-9a-f]{64}"), "fingerprint is SHA-256 hex");
        check(!a.fingerprint().equals(new ServerConfig(
                "http://example.invalid/other", "ab", "c").fingerprint()), "base URL affects fingerprint");
        check(!a.fingerprint().equals(new ServerConfig(
                "http://example.invalid/proxy", "different", "c").fingerprint()), "user affects fingerprint");
        check(!a.fingerprint().equals(new ServerConfig(
                "http://example.invalid/proxy", "ab", "different").fingerprint()), "password affects fingerprint");
        check(!a.fingerprint().equals(new ServerConfig(
                "http://example.invalid/proxy", "a", "bc").fingerprint()), "fingerprint inputs unambiguous");
        String fingerprint = new ServerConfig("https://private.example.invalid", USERNAME, PASSWORD).fingerprint();
        check(!fingerprint.contains(USERNAME) && !fingerprint.contains(PASSWORD)
                && !fingerprint.contains("private.example.invalid"), "fingerprint contains no plain values");
        Song song = new Song("id", "title", "artist", "album", 4294967296L);
        equals("id", song.id, "Song.id");
        equals("title", song.title, "Song.title");
        equals("artist", song.artist, "Song.artist");
        equals("album", song.album, "Song.album");
        equals(4294967296L, song.durationSeconds, "Song.durationSeconds");
        Playlist playlist = new Playlist("pid", "name", 3);
        equals("pid", playlist.id, "Playlist.id");
        equals("name", playlist.name, "Playlist.name");
        equals(3, playlist.songCount, "Playlist.songCount");
    }

    private static void testPing(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml(OK);
        fixture.client.ping();
        Request request = fixture.last;
        equals("/proxy/music/rest/ping.view", request.path, "proxy ping path");
        equals(6, request.query.size(), "only authentication query parameters");
        assertAuth(request.query);
        check(request.rawQuery.contains("%E6%B5%8B%E8%AF%95"), "UTF-8 username encoded");
        check(request.rawQuery.contains("%2B%26%3D%2F%3F%3A%23"), "query delimiters encoded");
        check(!request.rawQuery.contains(PASSWORD), "password absent from request URL");
    }

    private static void testFreshSalt(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml(OK);
        Set<String> salts = new HashSet<>();
        for (int index = 0; index < 12; index++) {
            fixture.client.ping();
            check(salts.add(fixture.last.query.get("s")), "network salt is unique");
            Map<String, String> streamQuery = query(new URI(fixture.client.streamUrl("song")).getRawQuery());
            check(salts.add(streamQuery.get("s")), "stream salt is unique");
            assertAuth(streamQuery);
        }
    }

    private static void testRandomSongs(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<s:subsonic-response xmlns:s=\"http://subsonic.org/restapi\" status=\"ok\">"
                + "<s:randomSongs><s:song id=\"a&amp;1\" title=\"一 &amp; 二\" artist=\"歌手\""
                + " album=\"专辑\" duration=\"4294967296\"/></s:randomSongs></s:subsonic-response>");
        List<Song> songs = fixture.client.randomSongs(37);
        equals(1, songs.size(), "song count");
        Song song = songs.get(0);
        equals("a&1", song.id, "XML escaped id");
        equals("一 & 二", song.title, "XML escaped title");
        equals("歌手", song.artist, "artist");
        equals("专辑", song.album, "album");
        equals(4294967296L, song.durationSeconds, "duration wider than int");
        equals("/proxy/music/rest/getRandomSongs.view", fixture.last.path, "random endpoint");
        equals("37", fixture.last.query.get("size"), "requested size");
        equals(7, fixture.last.query.size(), "random query fields");
        assertAuth(fixture.last.query);
    }

    private static void testDurations(Fixture fixture) throws Exception {
        String[] values = {"185", "0", "4294967296", "3.875", null, "-1", "garbage",
                "9223372036854775808", "12.a", "NaN", "-0.8", ".8", "1.2.3"};
        long[] expected = {185, 0, 4294967296L, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        StringBuilder xml = new StringBuilder("<subsonic-response status=\"ok\"><randomSongs>");
        for (int index = 0; index < values.length; index++) {
            xml.append("<song id=\"s").append(index).append("\"");
            if (values[index] != null) {
                xml.append(" duration=\"").append(values[index]).append("\"");
            }
            xml.append("/>");
        }
        xml.append("</randomSongs></subsonic-response>");
        fixture.reply = Reply.xml(xml.toString());
        List<Song> songs = fixture.client.randomSongs(values.length);
        equals(values.length, songs.size(), "duration fixture count");
        for (int index = 0; index < expected.length; index++) {
            equals(expected[index], songs.get(index).durationSeconds, "duration fixture " + index);
        }
        equals("s0", songs.get(0).title, "missing title falls back to id");
        equals("", songs.get(0).artist, "missing artist safe default");
        equals("", songs.get(0).album, "missing album safe default");
    }

    private static void testPlaylists(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<subsonic-response xmlns=\"http://subsonic.org/restapi\""
                + " status=\"ok\"><playlists/></subsonic-response>");
        check(fixture.client.playlists().isEmpty(), "empty playlists supported");
        equals("/proxy/music/rest/getPlaylists.view", fixture.last.path, "playlist summary endpoint");
        fixture.reply = Reply.xml("<s:subsonic-response xmlns:s=\"http://subsonic.org/restapi\" status=\"ok\">"
                + "<s:playlists><s:playlist id=\"p1\" name=\"收藏 &amp; 通勤\" songCount=\"12\"/>"
                + "<s:playlist id=\"p2\" songCount=\"-5\"/><s:playlist id=\"p3\" songCount=\"bad\"/>"
                + "<s:playlist id=\"p4\"/></s:playlists></s:subsonic-response>");
        List<Playlist> playlists = fixture.client.playlists();
        equals(4, playlists.size(), "playlist count");
        equals("p1", playlists.get(0).id, "playlist id");
        equals("收藏 & 通勤", playlists.get(0).name, "playlist name");
        equals(12, playlists.get(0).songCount, "playlist song count");
        equals("p2", playlists.get(1).name, "missing playlist name fallback");
        equals(0, playlists.get(1).songCount, "negative song count");
        equals(0, playlists.get(2).songCount, "invalid song count");
        equals(0, playlists.get(3).songCount, "missing song count");
    }

    private static void testPlaylistSongs(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><playlist id=\"p\">"
                + "<entry id=\"s1\" title=\"第一首\" duration=\"100\"/>"
                + "<entry id=\"s2\" title=\"第二首\" duration=\"200\"/>"
                + "<ignored><entry id=\"hidden\"/></ignored></playlist></subsonic-response>");
        String playlistId = "列表 /?&=+#测";
        List<Song> songs = fixture.client.playlistSongs(playlistId);
        equals(2, songs.size(), "only direct playlist entries returned");
        equals("s1", songs.get(0).id, "playlist order first");
        equals("s2", songs.get(1).id, "playlist order second");
        equals("/proxy/music/rest/getPlaylist.view", fixture.last.path, "playlist songs endpoint");
        equals(playlistId, fixture.last.query.get("id"), "playlist ID round trip");
        equals(7, fixture.last.query.size(), "ID cannot inject extra fields");
        assertAuth(fixture.last.query);
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><playlist/></subsonic-response>");
        check(fixture.client.playlistSongs("empty").isEmpty(), "empty playlist contents supported");
    }

    private static void testAlbums(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<s:subsonic-response xmlns:s=\"http://subsonic.org/restapi\" status=\"ok\">"
                + "<s:albumList2><s:album id=\"专辑 /?&amp;=+#测\" name=\"Café &amp; 夜\""
                + " artist=\"艺术家 &amp; 伙伴\" songCount=\"12\" year=\"2023\" duration=\"125.75\"/>"
                + "<s:ignored><s:album id=\"nested\" name=\"must be ignored\"/></s:ignored>"
                + "<s:album id=\"fallback\" songCount=\"-1\" year=\"bad\"/></s:albumList2>"
                + "</s:subsonic-response>");
        List<Album> albums = fixture.client.albums(37, 19);
        equals(2, albums.size(), "only direct albums returned");
        Album album = albums.get(0);
        equals("专辑 /?&=+#测", album.id, "escaped album id");
        equals("Café & 夜", album.name, "escaped album name");
        equals("艺术家 & 伙伴", album.artist, "escaped album artist");
        equals(12, album.songCount, "album song count");
        equals(2023, album.year, "album year");
        equals(125L, album.durationSeconds, "fractional album duration truncates seconds");
        Album fallback = albums.get(1);
        equals("fallback", fallback.name, "missing album name falls back to ID");
        equals("", fallback.artist, "missing album artist default");
        equals(0, fallback.songCount, "negative album song count defaults to zero");
        equals(0, fallback.year, "invalid album year defaults to zero");
        equals(0L, fallback.durationSeconds, "missing album duration defaults to zero");
        equals("/proxy/music/rest/getAlbumList2.view", fixture.last.path, "album listing endpoint");
        equals("alphabeticalByName", fixture.last.query.get("type"), "album order is alphabetical by name");
        equals("37", fixture.last.query.get("size"), "album page size");
        equals("19", fixture.last.query.get("offset"), "album page offset");
        equals(9, fixture.last.query.size(), "album listing has only paging and required parameters");
        assertAuth(fixture.last.query);
        assertImmutable(albums, "album list is immutable");

        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><albumList2/></subsonic-response>");
        List<Album> empty = fixture.client.albums(1, 0);
        check(empty.isEmpty(), "empty album list supported");
        assertImmutable(empty, "empty album list is immutable");
        equals("1", fixture.last.query.get("size"), "minimum album page size accepted");
        equals("0", fixture.last.query.get("offset"), "zero album offset accepted");

        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><albumList/></subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.albums(1, 0); }
        });
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><albumList2>"
                + "<album name=\"missing-id\"/></albumList2></subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.albums(1, 0); }
        });
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><albumList2/><albumList2/>"
                + "</subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.albums(1, 0); }
        });
    }

    private static void testAlbumSongs(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><album id=\"al\">"
                + "<song id=\"曲 &amp; /?=+#测\" title=\"一 &amp; 二\" artist=\"歌手\""
                + " album=\"专辑\" duration=\"41.9\"/>"
                + "<nested><song id=\"hidden\" title=\"must be ignored\"/></nested>"
                + "<song id=\"defaults\"/></album></subsonic-response>");
        String id = "专辑 /?&=+#测";
        List<Song> songs = fixture.client.albumSongs(id);
        equals(2, songs.size(), "only direct album songs returned");
        equals("曲 & /?=+#测", songs.get(0).id, "escaped song ID");
        equals("一 & 二", songs.get(0).title, "escaped song title");
        equals("歌手", songs.get(0).artist, "song artist metadata");
        equals("专辑", songs.get(0).album, "song album metadata");
        equals(41L, songs.get(0).durationSeconds, "fractional album-song duration truncates seconds");
        equals("defaults", songs.get(1).title, "missing title falls back to song ID");
        equals("", songs.get(1).artist, "missing song artist default");
        equals("", songs.get(1).album, "missing song album default");
        equals(0L, songs.get(1).durationSeconds, "missing song duration default");
        equals("/proxy/music/rest/getAlbum.view", fixture.last.path, "album songs endpoint");
        equals(id, fixture.last.query.get("id"), "reserved album ID round trip");
        equals(7, fixture.last.query.size(), "album ID cannot inject extra query fields");
        assertAuth(fixture.last.query);
        assertImmutable(songs, "album songs list is immutable");

        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><album id=\"empty\"/></subsonic-response>");
        List<Song> empty = fixture.client.albumSongs("empty");
        check(empty.isEmpty(), "empty album songs supported");
        assertImmutable(empty, "empty album songs list is immutable");
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><albumList2/></subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.albumSongs("id"); }
        });
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><album id=\"id\"><song/></album>"
                + "</subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.albumSongs("id"); }
        });
    }

    private static void testSongs(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<s:subsonic-response xmlns:s=\"http://subsonic.org/restapi\" status=\"ok\">"
                + "<s:searchResult3><s:ignored><s:song id=\"hidden\"/></s:ignored>"
                + "<s:song id=\"song&amp;1\" title=\"Rock &amp; Roll\" artist=\"Artist\""
                + " album=\"Album\" duration=\"3.875\"/><s:song id=\"defaults\"/></s:searchResult3>"
                + "</s:subsonic-response>");
        List<Song> songs = fixture.client.songs(42, 8);
        equals(2, songs.size(), "only direct search songs returned");
        equals("song&1", songs.get(0).id, "escaped search song ID");
        equals("Rock & Roll", songs.get(0).title, "escaped search title");
        equals("Artist", songs.get(0).artist, "search artist metadata");
        equals("Album", songs.get(0).album, "search album metadata");
        equals(3L, songs.get(0).durationSeconds, "fractional search duration truncates seconds");
        equals("defaults", songs.get(1).title, "missing search title falls back to ID");
        equals("", songs.get(1).artist, "missing search artist default");
        equals("", songs.get(1).album, "missing search album default");
        equals(0L, songs.get(1).durationSeconds, "missing search duration default");
        equals("/proxy/music/rest/search3.view", fixture.last.path, "search-all endpoint");
        equals("\"\"", fixture.last.query.get("query"), "search query is two literal quotes");
        equals("0", fixture.last.query.get("artistCount"), "search requests no artist summaries");
        equals("0", fixture.last.query.get("albumCount"), "search requests no album summaries");
        equals("42", fixture.last.query.get("songCount"), "search song page size");
        equals("8", fixture.last.query.get("songOffset"), "search song page offset");
        equals(11, fixture.last.query.size(), "search includes only required parameters");
        assertAuth(fixture.last.query);
        assertImmutable(songs, "search songs list is immutable");

        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><searchResult3/></subsonic-response>");
        List<Song> empty = fixture.client.songs(500, Integer.MAX_VALUE);
        check(empty.isEmpty(), "empty search results supported");
        assertImmutable(empty, "empty search results are immutable");
        equals("500", fixture.last.query.get("songCount"), "maximum page size accepted");
        equals(Integer.toString(Integer.MAX_VALUE), fixture.last.query.get("songOffset"),
                "largest nonnegative page offset accepted");
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><randomSongs/></subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.songs(1, 0); }
        });
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><searchResult3><song/></searchResult3>"
                + "</subsonic-response>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.songs(1, 0); }
        });
    }

    private static void testPageArguments(Fixture fixture) throws Exception {
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><albumList2/></subsonic-response>");
        fixture.client.albums(1, 0);
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><searchResult3/></subsonic-response>");
        fixture.client.songs(500, Integer.MAX_VALUE);
        int before = fixture.requests.get();
        for (final int size : new int[] {0, -1, 501, Integer.MAX_VALUE}) {
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.albums(size, 0); }
            });
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.songs(size, 0); }
            });
        }
        for (final int offset : new int[] {-1, Integer.MIN_VALUE}) {
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.albums(1, offset); }
            });
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.songs(1, offset); }
            });
        }
        equals(before, fixture.requests.get(), "invalid album/song pagination performs no IO");
    }

    private static void testStreamUrl(Fixture fixture) throws Exception {
        int before = fixture.requests.get();
        String id = "原曲 /?&=+#测";
        URI uri = new URI(fixture.client.streamUrl(id));
        equals("/proxy/music/rest/stream.view", uri.getRawPath(), "stream endpoint");
        Map<String, String> parameters = query(uri.getRawQuery());
        equals(id, parameters.get("id"), "stream id encoding");
        equals(new HashSet<>(Arrays.asList("u", "t", "s", "v", "c", "f", "id")),
                parameters.keySet(), "stream contains only auth and ID, no transcoding");
        assertAuth(parameters);
        equals(before, fixture.requests.get(), "stream URL generation performs no IO");
    }

    private static void testProtocolErrors(Fixture fixture) throws Exception {
        int[] codes = {40, 50, 20, 30, 70, 999};
        for (int code : codes) {
            fixture.reply = Reply.xml("<s:subsonic-response xmlns:s=\"http://subsonic.org/restapi\" status=\"failed\">"
                    + "<s:error code=\"" + code + "\" message=\"" + RAW_ERROR
                    + "\"/></s:subsonic-response>");
            IOException error = expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.ping(); }
            });
            if (code == 40) {
                check(error.getMessage().contains("用户名或密码"), "code 40 mapped to bad credentials");
            } else if (code == 50) {
                check(error.getMessage().contains("权限"), "code 50 mapped to permission failure");
            }
        }
        for (String status : new String[] {"ok", "failed"}) {
            for (String code : new String[] {null, "garbage", "-2"}) {
                fixture.reply = Reply.xml("<subsonic-response status=\"" + status
                        + "\"><error" + (code == null ? "" : " code=\"" + code + "\"")
                        + " message=\"" + RAW_ERROR + "\"/></subsonic-response>");
                expectIOException(new CheckedRunnable() {
                    @Override public void run() throws Exception { fixture.client.ping(); }
                });
            }
        }
        fixture.reply = Reply.xml("<subsonic-response status=\"failed\"/>");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.ping(); }
        });
    }

    private static void testHttpErrors(Fixture fixture) throws Exception {
        for (final int status : new int[] {400, 401, 403, 404, 408, 418, 429, 500, 503, 504}) {
            fixture.reply = new Reply(status, (RAW_ERROR + PASSWORD + USERNAME
                    + " http://private.invalid/rest/ping.view?u=hidden&t=secret")
                    .getBytes(StandardCharsets.UTF_8), false, null);
            IOException error = expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.ping(); }
            });
            check(error.getMessage().contains("HTTP " + status), "HTTP status retained safely");
        }
        fixture.reply = new Reply(204, new byte[0], false, null);
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.ping(); }
        });
    }

    private static void testMalformedXml(Fixture fixture) throws Exception {
        String[] invalid = {"", "not XML " + RAW_ERROR,
                "<subsonic-response status=\"ok\"><randomSongs>",
                "<wrong status=\"ok\"><randomSongs/></wrong>",
                "<subsonic-response><randomSongs/></subsonic-response>",
                "<subsonic-response status=\"unknown\"><randomSongs/></subsonic-response>",
                "<subsonic-response status=\"ok\"/>",
                "<subsonic-response status=\"ok\"><playlists/></subsonic-response>",
                "<subsonic-response status=\"ok\"><randomSongs/><randomSongs/></subsonic-response>",
                "<subsonic-response status=\"ok\"><randomSongs><song/></randomSongs></subsonic-response>",
                "<subsonic-response status=\"ok\"><randomSongs><song id=\"s\" title=\"&unknown;\"/>"
                        + "</randomSongs></subsonic-response>"};
        for (String xml : invalid) {
            fixture.reply = Reply.xml(xml);
            expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.randomSongs(1); }
            });
        }
    }

    private static void testEntities(Fixture fixture) throws Exception {
        String external = fixture.origin + "/external-entity";
        String[] attacks = {
                "<!DOCTYPE subsonic-response>" + OK,
                "<!DOCTYPE subsonic-response [<!ENTITY secret '" + RAW_ERROR + "'>]>"
                        + "<subsonic-response status=\"ok\">&secret;</subsonic-response>",
                "<!DOCTYPE subsonic-response [<!ENTITY secret SYSTEM '" + external + "'>]>"
                        + "<subsonic-response status=\"ok\">&secret;</subsonic-response>",
                "<!DOCTYPE subsonic-response SYSTEM '" + external + "'>" + OK,
                "<!DOCTYPE subsonic-response [<!ENTITY % remote SYSTEM '" + external + "'>%remote;]>" + OK,
                "<!DOCTYPE subsonic-response [<!ENTITY a '1234567890'><!ENTITY b '&a;&a;&a;&a;'>"
                        + "<!ENTITY c '&b;&b;&b;&b;'>]><subsonic-response status=\"ok\">&c;</subsonic-response>"};
        for (String xml : attacks) {
            fixture.reply = Reply.xml(xml);
            expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.ping(); }
            });
        }
        String utf16 = "<?xml version=\"1.0\" encoding=\"UTF-16\"?>" + attacks[0];
        fixture.reply = new Reply(200, utf16.getBytes(StandardCharsets.UTF_16), false, null);
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.ping(); }
        });
        equals(0, fixture.entityRequests.get(), "no external entity or DTD requests");
        // Literal text inside comments/CDATA is safe and must not be confused with a DTD.
        fixture.reply = Reply.xml("<subsonic-response status=\"ok\"><!-- <!DOCTYPE harmless> -->"
                + "<![CDATA[<!DOCTYPE harmless>]]></subsonic-response>");
        fixture.client.ping();
    }

    private static void testRedirects(Fixture fixture) throws Exception {
        for (final int status : new int[] {301, 302, 303, 307, 308}) {
            fixture.reply = new Reply(status, RAW_ERROR.getBytes(StandardCharsets.UTF_8), false,
                    fixture.origin + "/redirect-target?u=private&t=secret");
            IOException error = expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.ping(); }
            });
            check(error.getMessage().contains("重定向"), "redirect explains configuration remedy");
            check(error.getMessage().contains(Integer.toString(status)), "redirect status retained");
        }
        equals(0, fixture.redirectRequests.get(), "redirect target never requested");
        fixture.reply = new Reply(302, new byte[0], false,
                "http://must-not-resolve.invalid/" + RAW_ERROR + "?t=secret");
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.ping(); }
        });
    }

    private static void testResponseLimits(Fixture fixture) throws Exception {
        char[] padding = new char[4 * 1024 * 1024 + 2048];
        Arrays.fill(padding, ' ');
        byte[] bytes = ("<subsonic-response status=\"ok\"><!--" + new String(padding)
                + "--></subsonic-response>").getBytes(StandardCharsets.UTF_8);
        for (boolean chunked : new boolean[] {false, true}) {
            fixture.reply = new Reply(200, bytes, chunked, null);
            IOException error = expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.ping(); }
            });
            check(error.getMessage().contains("过大"), "response byte limit enforced");
        }
    }

    private static void testDepthAndRecovery(Fixture fixture) throws Exception {
        StringBuilder xml = new StringBuilder("<subsonic-response status=\"ok\">");
        for (int index = 0; index < 80; index++) { xml.append("<node>"); }
        for (int index = 0; index < 80; index++) { xml.append("</node>"); }
        xml.append("</subsonic-response>");
        fixture.reply = Reply.xml(xml.toString());
        expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.ping(); }
        });
        fixture.reply = Reply.xml(OK);
        for (int index = 0; index < 8; index++) { fixture.client.ping(); }
        check(fixture.requests.get() > 40, "many requests succeed in one server lifecycle");
    }

    private static void testArguments(Fixture fixture) throws Exception {
        int before = fixture.requests.get();
        expectIllegalArgument(new CheckedRunnable() {
            @Override public void run() { new GonicClient(null); }
        });
        for (final int size : new int[] {0, -1, Integer.MIN_VALUE}) {
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.randomSongs(size); }
            });
        }
        for (final String id : new String[] {null, "", " \t "}) {
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() { fixture.client.streamUrl(id); }
            });
            expectIllegalArgument(new CheckedRunnable() {
                @Override public void run() throws Exception { fixture.client.playlistSongs(id); }
            });
        }
        equals(before, fixture.requests.get(), "argument validation performs no IO");
    }

    private static void testReadTimeout() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger received = new AtomicInteger();
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        slow.createContext("/", new HttpHandler() {
            @Override public void handle(HttpExchange exchange) {
                received.incrementAndGet();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } finally {
                    exchange.close();
                }
            }
        });
        slow.setExecutor(worker);
        slow.start();
        final GonicClient client = new GonicClient(new ServerConfig(
                "http://127.0.0.1:" + slow.getAddress().getPort(), USERNAME, PASSWORD));
        try {
            long started = System.nanoTime();
            IOException error = expectIOException(new CheckedRunnable() {
                @Override public void run() throws Exception { client.ping(); }
            });
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            check(error.getMessage().contains("超时"), "slow response mapped to timeout");
            equals(1, received.get(), "slow server received the request");
            check(elapsedMillis >= 10000 && elapsedMillis < 30000,
                    "configured read timeout terminates a stalled response");
        } finally {
            release.countDown();
            slow.stop(0);
            worker.shutdownNow();
        }
    }

    private static void testNetworkFailure(Fixture fixture) throws Exception {
        fixture.close();
        IOException error = expectIOException(new CheckedRunnable() {
            @Override public void run() throws Exception { fixture.client.ping(); }
        });
        check(error.getMessage().contains("服务器地址和网络"), "connection refused mapped safely");
    }

    private static void assertImmutable(List<?> values, String message) {
        try {
            values.clear();
        } catch (UnsupportedOperationException expected) {
            check(true, message);
            return;
        }
        check(false, message);
    }

    private static void assertAuth(Map<String, String> parameters) throws Exception {
        equals(USERNAME, parameters.get("u"), "authentication username");
        equals("1.16.1", parameters.get("v"), "protocol version");
        equals("GonicDrive", parameters.get("c"), "client identifier");
        equals("xml", parameters.get("f"), "XML format");
        String salt = parameters.get("s");
        check(salt != null && salt.matches("[0-9a-f]{32}"), "random salt format");
        byte[] token = MessageDigest.getInstance("MD5").digest(
                (PASSWORD + salt).getBytes(StandardCharsets.UTF_8));
        equals(hex(token), parameters.get("t"), "MD5 of UTF-8 password plus salt");
        check(!parameters.containsKey("p") && !parameters.containsKey("password"), "no password parameter");
    }

    private static IOException expectIOException(CheckedRunnable action) throws Exception {
        try {
            action.run();
        } catch (IOException exception) {
            String message = exception.getMessage();
            check(message != null && message.matches("(?s).*[\\u4e00-\\u9fff].*"), "Chinese error explanation");
            for (String forbidden : new String[] {RAW_ERROR, USERNAME, PASSWORD, "http://", "https://", "?u=", "&t="}) {
                check(!message.contains(forbidden), "error does not disclose private response or auth URL");
            }
            check(exception.getCause() == null, "unsafe original cause is not retained");
            equals(0, exception.getSuppressed().length, "unsafe suppressed exceptions not retained");
            return exception;
        }
        throw new AssertionError("Expected IOException");
    }

    private static void expectIllegalArgument(CheckedRunnable action) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            assertions++;
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }

    private static Map<String, String> query(String raw) throws Exception {
        Map<String, String> result = new HashMap<>();
        if (raw != null && !raw.isEmpty()) {
            for (String pair : raw.split("&")) {
                String[] parts = pair.split("=", 2);
                String key = URLDecoder.decode(parts[0], "UTF-8");
                String value = URLDecoder.decode(parts.length == 2 ? parts[1] : "", "UTF-8");
                check(result.put(key, value) == null, "query contains no duplicate key");
            }
        }
        return result;
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) {
            result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xff));
        }
        return result.toString();
    }

    private static void run(String name, CheckedRunnable action) throws Exception {
        action.run();
        cases++;
        System.out.println("PASS " + name);
    }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) { throw new AssertionError(message); }
    }

    private static void equals(Object expected, Object actual, String message) {
        assertions++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private static void equals(long expected, long actual, String message) {
        assertions++;
        if (expected != actual) {
            throw new AssertionError(message + ": expected=" + expected + ", actual=" + actual);
        }
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private static final class Reply {
        final int status;
        final byte[] body;
        final boolean chunked;
        final String location;

        Reply(int status, byte[] body, boolean chunked, String location) {
            this.status = status;
            this.body = body;
            this.chunked = chunked;
            this.location = location;
        }

        static Reply xml(String body) {
            return new Reply(200, body.getBytes(StandardCharsets.UTF_8), false, null);
        }
    }

    private static final class Request {
        final String path;
        final String rawQuery;
        final Map<String, String> query;

        Request(HttpExchange exchange) throws Exception {
            this.path = exchange.getRequestURI().getRawPath();
            this.rawQuery = exchange.getRequestURI().getRawQuery();
            this.query = GonicClientTest.query(rawQuery);
        }
    }

    private static final class Fixture implements AutoCloseable {
        final HttpServer server;
        final ExecutorService executor = Executors.newCachedThreadPool();
        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger entityRequests = new AtomicInteger();
        final AtomicInteger redirectRequests = new AtomicInteger();
        final String origin;
        final GonicClient client;
        volatile Reply reply = Reply.xml(OK);
        volatile Request last;
        private boolean closed;

        Fixture() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            origin = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", new HttpHandler() {
                @Override public void handle(HttpExchange exchange) throws IOException {
                    try {
                        last = new Request(exchange);
                    } catch (Exception exception) {
                        exchange.close();
                        throw new IOException("Invalid test request");
                    }
                    requests.incrementAndGet();
                    Reply selected = reply;
                    if ("/external-entity".equals(last.path)) {
                        entityRequests.incrementAndGet();
                        selected = Reply.xml(RAW_ERROR);
                    } else if ("/redirect-target".equals(last.path)) {
                        redirectRequests.incrementAndGet();
                        selected = Reply.xml(OK);
                    }
                    exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=UTF-8");
                    if (selected.location != null) {
                        exchange.getResponseHeaders().set("Location", selected.location);
                    }
                    if (selected.status == 204) {
                        exchange.sendResponseHeaders(204, -1);
                        exchange.close();
                        return;
                    }
                    exchange.sendResponseHeaders(selected.status,
                            selected.chunked || selected.body.length == 0 ? 0 : selected.body.length);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(selected.body);
                    } catch (IOException ignored) {
                        // Rejecting an oversized body closes the connection before the server finishes.
                    } finally {
                        exchange.close();
                    }
                }
            });
            server.setExecutor(executor);
            server.start();
            client = new GonicClient(new ServerConfig(origin + "/proxy/music/rest/", USERNAME, PASSWORD));
        }

        @Override public void close() {
            if (!closed) {
                closed = true;
                server.stop(0);
                executor.shutdownNow();
            }
        }
    }
}
