package io.github.gonicdrive.api;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.LexicalHandler;
import org.xml.sax.helpers.DefaultHandler;

/** A synchronous, dependency-free Subsonic client. Invoke network methods off the UI thread. */
public final class GonicClient {
    private static final int CONNECT_TIMEOUT_MILLIS = 10000;
    private static final int READ_TIMEOUT_MILLIS = 15000;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_XML_DEPTH = 64;

    private final ServerConfig config;
    private final SecureRandom random = new SecureRandom();

    public GonicClient(ServerConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("服务器配置不能为空。");
        }
        this.config = config;
    }

    public void ping() throws IOException {
        request("ping", null, null, ResponseKind.PING);
    }

    public List<Song> randomSongs(int size) throws IOException {
        if (size <= 0) {
            throw new IllegalArgumentException("随机歌曲数量必须大于零。");
        }
        return request("getRandomSongs", "size", Integer.toString(size),
                ResponseKind.RANDOM_SONGS).songs();
    }

    public List<Playlist> playlists() throws IOException {
        return request("getPlaylists", null, null, ResponseKind.PLAYLISTS).playlists();
    }

    public List<Song> playlistSongs(String id) throws IOException {
        requireId(id);
        return request("getPlaylist", "id", id, ResponseKind.PLAYLIST).songs();
    }

    public List<Album> albums(int size, int offset) throws IOException {
        requirePage(size, offset);
        return request("getAlbumList2", new String[][] {
                {"type", "alphabeticalByName"}, {"size", Integer.toString(size)},
                {"offset", Integer.toString(offset)}}, ResponseKind.ALBUMS).albums();
    }

    public List<Song> albumSongs(String id) throws IOException {
        requireId(id);
        return request("getAlbum", "id", id, ResponseKind.ALBUM).songs();
    }

    /** Gonic uses a pair of literal quotes as the explicit search-all query. */
    public List<Song> songs(int size, int offset) throws IOException {
        requirePage(size, offset);
        return request("search3", new String[][] {
                {"query", "\"\""}, {"artistCount", "0"}, {"albumCount", "0"},
                {"songCount", Integer.toString(size)}, {"songOffset", Integer.toString(offset)}},
                ResponseKind.SONGS).songs();
    }

    private static void requirePage(int size, int offset) {
        if (size < 1 || size > 500 || offset < 0) {
            throw new IllegalArgumentException("每页数量必须在 1 到 500 之间，分页位置不能为负数。");
        }
    }

    /** Returns the authenticated original-audio URL, without bitrate or format conversion. */
    public String streamUrl(String songId) {
        requireId(songId);
        return authenticatedUrl("stream", "id", songId);
    }

    private ResponseHandler request(String endpoint, String key, String value, ResponseKind kind)
            throws IOException {
        return request(endpoint, key == null ? new String[0][0] : new String[][] {{key, value}}, kind);
    }

    private ResponseHandler request(String endpoint, String[][] parameters, ResponseKind kind)
            throws IOException {
        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            connection = (HttpURLConnection) new URL(authenticatedUrl(endpoint, parameters))
                    .openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(READ_TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/xml, text/xml");
            connection.setRequestProperty("Accept-Encoding", "identity");

            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) {
                throw new ApiIOException("服务器返回重定向（HTTP " + status
                        + "），请直接配置最终的服务器地址。");
            }
            if (status < 200 || status >= 300) {
                throw new ApiIOException(httpError(status));
            }
            if (connection.getContentLengthLong() > MAX_RESPONSE_BYTES) {
                throw responseTooLarge();
            }
            input = new LimitedInputStream(connection.getInputStream());
            // Consume the bounded HTTP body before Expat's BOM/encoding probing.
            // This also keeps parser reads independent of the platform HTTP source.
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int received;
            while ((received = input.read(buffer, 0, buffer.length)) != -1) {
                body.write(buffer, 0, received);
            }
            ResponseHandler handler = parseResponse(new ByteArrayInputStream(body.toByteArray()), kind);
            handler.checkResponse();
            return handler;
        } catch (ApiIOException exception) {
            throw exception;
        } catch (SocketTimeoutException exception) {
            throw new IOException("连接服务器超时，请检查网络后重试。");
        } catch (SAXException | ParserConfigurationException exception) {
            throw new IOException("服务器返回的 XML 无效，或包含不允许的 DOCTYPE/实体声明。");
        } catch (IOException exception) {
            // Do not retain network/parser causes: they may contain the authenticated URL or body.
            throw new IOException("无法连接服务器，请检查服务器地址和网络。");
        } finally {
            closeQuietly(input);
            if (connection != null) {
                closeQuietly(connection.getErrorStream());
                connection.disconnect();
            }
        }
    }

    private String authenticatedUrl(String endpoint, String key, String value) {
        return authenticatedUrl(endpoint, key == null ? new String[0][0] : new String[][] {{key, value}});
    }

    private String authenticatedUrl(String endpoint, String[][] parameters) {
        byte[] saltBytes = new byte[16];
        random.nextBytes(saltBytes);
        String salt = ServerConfig.hex(saltBytes);
        String token;
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            token = ServerConfig.hex(digest.digest(
                    (config.password + salt).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("MD5 is required by the Java platform.");
        }
        StringBuilder result = new StringBuilder(config.baseUrl).append("/rest/")
                .append(endpoint).append(".view?u=").append(encode(config.username))
                .append("&t=").append(token).append("&s=").append(salt)
                .append("&v=1.16.1&c=GonicDrive&f=xml");
        for (String[] parameter : parameters) {
            result.append('&').append(encode(parameter[0])).append('=').append(encode(parameter[1]));
        }
        return result.toString();
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException exception) {
            throw new AssertionError("UTF-8 is required by the Java platform.");
        }
    }

    private static void requireId(String id) {
        if (id == null || id.trim().isEmpty()) {
            throw new IllegalArgumentException("歌曲或歌单编号不能为空。");
        }
    }

    private static ResponseHandler parseResponse(InputStream input, ResponseKind kind)
            throws ParserConfigurationException, SAXException, IOException {
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        XMLReader reader = factory.newSAXParser().getXMLReader();
        setOptionalFeature(reader, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        setOptionalFeature(reader, "http://apache.org/xml/features/disallow-doctype-decl", true);
        setOptionalFeature(reader, "http://xml.org/sax/features/external-general-entities", false);
        setOptionalFeature(reader, "http://xml.org/sax/features/external-parameter-entities", false);
        setOptionalFeature(reader, "http://apache.org/xml/features/nonvalidating/load-external-dtd",
                false);
        ResponseHandler handler = new ResponseHandler(kind);
        // Both JDK SAX and Android ExpatReader support this property. Fail closed if unavailable.
        reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
        reader.setEntityResolver(handler);
        reader.setContentHandler(handler);
        reader.setErrorHandler(handler);
        reader.parse(new InputSource(input));
        return handler;
    }

    private static void setOptionalFeature(XMLReader reader, String feature, boolean enabled)
            throws SAXException {
        try {
            reader.setFeature(feature, enabled);
        } catch (SAXNotRecognizedException | SAXNotSupportedException ignored) {
            // Android/JDK expose different features. Mandatory DTD and entity handlers remain active.
        }
    }

    private static String httpError(int status) {
        switch (status) {
            case 401:
                return "HTTP 401：服务器认证失败，请检查用户名和密码。";
            case 403:
                return "HTTP 403：账号没有访问权限。";
            case 404:
                return "HTTP 404：未找到接口，请检查服务器地址和反向代理路径。";
            case 408:
            case 504:
                return "HTTP " + status + "：服务器请求超时，请稍后重试。";
            case 429:
                return "HTTP 429：请求过于频繁，请稍后重试。";
            default:
                if (status >= 500 && status <= 599) {
                    return "HTTP " + status + "：服务器暂时无法处理请求，请稍后重试。";
                }
                return "HTTP " + status + "：服务器请求失败。";
        }
    }

    private static String protocolError(int code) {
        switch (code) {
            case 40:
                return "用户名或密码错误，请检查服务器配置。";
            case 50:
                return "此账号没有执行该操作的权限。";
            case 20:
                return "客户端协议版本过旧，无法连接此服务器。";
            case 30:
                return "服务器协议版本过旧，请更新服务器。";
            case 70:
                return "歌曲或歌单不存在，可能已被删除。";
            default:
                return code < 0 ? "服务器拒绝了请求。" : "服务器返回错误（代码 " + code + "）。";
        }
    }

    private static ApiIOException responseTooLarge() {
        return new ApiIOException("服务器响应过大，请减少歌曲数量后重试。");
    }

    private static void closeQuietly(InputStream input) {
        if (input != null) {
            try {
                input.close();
            } catch (IOException ignored) {
                // Closing errors must not leak an authenticated URL or obscure a safe message.
            }
        }
    }

    private enum ResponseKind {
        PING(null), RANDOM_SONGS("randomSongs"), PLAYLISTS("playlists"), PLAYLIST("playlist"),
        ALBUMS("albumList2"), ALBUM("album"), SONGS("searchResult3");

        final String container;

        ResponseKind(String container) {
            this.container = container;
        }
    }

    private static final class ApiIOException extends IOException {
        private static final long serialVersionUID = 1L;

        ApiIOException(String message) {
            super(message);
        }
    }

    private static final class LimitedInputStream extends FilterInputStream {
        private long count;

        LimitedInputStream(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            int value = in.read();
            if (value >= 0 && ++count > MAX_RESPONSE_BYTES) {
                throw responseTooLarge();
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int allowed = (int) Math.min((long) length, MAX_RESPONSE_BYTES - count + 1);
            int received = in.read(buffer, offset, allowed);
            if (received > 0 && (count += received) > MAX_RESPONSE_BYTES) {
                throw responseTooLarge();
            }
            return received;
        }

        @Override
        public long skip(long length) throws IOException {
            long skipped = in.skip(Math.min(length, MAX_RESPONSE_BYTES - count + 1));
            if ((count += skipped) > MAX_RESPONSE_BYTES) {
                throw responseTooLarge();
            }
            return skipped;
        }
    }

    private static final class ResponseHandler extends DefaultHandler implements LexicalHandler {
        private final ResponseKind kind;
        private final List<Song> songs = new ArrayList<>();
        private final List<Playlist> playlists = new ArrayList<>();
        private final List<Album> albums = new ArrayList<>();
        private int depth;
        private int containerDepth = -1;
        private boolean rootSeen;
        private boolean failed;
        private boolean errorSeen;
        private boolean containerSeen;
        private int errorCode = -1;

        ResponseHandler(ResponseKind kind) {
            this.kind = kind;
        }

        @Override
        public void startElement(String uri, String localName, String qualifiedName,
                Attributes attributes) throws SAXException {
            String name = localName.isEmpty() ? qualifiedName : localName;
            if (++depth > MAX_XML_DEPTH) {
                throw invalidXml();
            }
            if (depth == 1) {
                if (rootSeen || !"subsonic-response".equals(name)) {
                    throw invalidXml();
                }
                rootSeen = true;
                String status = attributes.getValue("status");
                if (!"ok".equals(status) && !"failed".equals(status)) {
                    throw invalidXml();
                }
                failed = "failed".equals(status);
                return;
            }
            if (depth == 2 && "error".equals(name)) {
                errorSeen = true;
                errorCode = nonNegativeInt(attributes.getValue("code"), -1);
            }
            if (depth == 2 && kind.container != null && kind.container.equals(name)) {
                if (containerSeen) {
                    throw invalidXml();
                }
                containerSeen = true;
                containerDepth = depth;
                return;
            }
            if (failed || containerDepth < 0 || depth != containerDepth + 1) {
                return;
            }
            if (((kind == ResponseKind.RANDOM_SONGS || kind == ResponseKind.ALBUM
                    || kind == ResponseKind.SONGS) && "song".equals(name))
                    || (kind == ResponseKind.PLAYLIST && "entry".equals(name))) {
                String id = requiredAttribute(attributes, "id");
                String title = attributeOr(attributes, "title", id);
                songs.add(new Song(id, title, attributeOr(attributes, "artist", ""),
                        attributeOr(attributes, "album", ""),
                        durationSeconds(attributes.getValue("duration"))));
            } else if (kind == ResponseKind.ALBUMS && "album".equals(name)) {
                String id = requiredAttribute(attributes, "id");
                albums.add(new Album(id, attributeOr(attributes, "name", id),
                        attributeOr(attributes, "artist", ""),
                        nonNegativeInt(attributes.getValue("songCount"), 0),
                        nonNegativeInt(attributes.getValue("year"), 0),
                        durationSeconds(attributes.getValue("duration"))));
            } else if (kind == ResponseKind.PLAYLISTS && "playlist".equals(name)) {
                String id = requiredAttribute(attributes, "id");
                playlists.add(new Playlist(id, attributeOr(attributes, "name", id),
                        nonNegativeInt(attributes.getValue("songCount"), 0)));
            }
        }

        @Override
        public void endElement(String uri, String localName, String qualifiedName) {
            if (depth == containerDepth) {
                containerDepth = -1;
            }
            depth--;
        }

        void checkResponse() throws ApiIOException {
            if (!rootSeen || depth != 0) {
                throw new ApiIOException("服务器返回的 XML 无效。");
            }
            if (failed || errorSeen) {
                throw new ApiIOException(protocolError(errorCode));
            }
            if (kind.container != null && !containerSeen) {
                throw new ApiIOException("服务器响应缺少歌曲或歌单数据。");
            }
        }

        List<Song> songs() {
            return Collections.unmodifiableList(songs);
        }

        List<Playlist> playlists() {
            return Collections.unmodifiableList(playlists);
        }

        List<Album> albums() {
            return Collections.unmodifiableList(albums);
        }

        @Override
        public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw invalidXml();
        }

        @Override
        public void error(SAXParseException exception) throws SAXException {
            throw invalidXml();
        }

        @Override
        public void fatalError(SAXParseException exception) throws SAXException {
            throw invalidXml();
        }

        @Override
        public void startDTD(String name, String publicId, String systemId) throws SAXException {
            throw invalidXml();
        }

        @Override public void endDTD() { }
        @Override public void startEntity(String name) { }
        @Override public void endEntity(String name) { }
        @Override public void startCDATA() { }
        @Override public void endCDATA() { }
        @Override public void comment(char[] text, int offset, int length) { }

        private static SAXException invalidXml() {
            return new SAXException("不允许的 XML 响应。");
        }

        private static String requiredAttribute(Attributes attributes, String name)
                throws SAXException {
            String value = attributes.getValue(name);
            if (value == null || value.trim().isEmpty()) {
                throw invalidXml();
            }
            return value;
        }

        private static String attributeOr(Attributes attributes, String name, String fallback) {
            String value = attributes.getValue(name);
            return value == null || value.isEmpty() ? fallback : value;
        }

        private static int nonNegativeInt(String value, int fallback) {
            try {
                int parsed = Integer.parseInt(value);
                return parsed < 0 ? fallback : parsed;
            } catch (NumberFormatException exception) {
                return fallback;
            }
        }

        private static long durationSeconds(String value) {
            if (value == null) {
                return 0;
            }
            value = value.trim();
            // Some compatible servers emit fractional seconds. Discard only a valid fraction.
            int dot = value.indexOf('.');
            if (dot >= 0) {
                if (dot == 0 || dot == value.length() - 1) {
                    return 0;
                }
                for (int index = dot + 1; index < value.length(); index++) {
                    if (value.charAt(index) < '0' || value.charAt(index) > '9') {
                        return 0;
                    }
                }
                value = value.substring(0, dot);
            }
            try {
                long parsed = Long.parseLong(value);
                return parsed < 0 ? 0 : parsed;
            } catch (NumberFormatException exception) {
                return 0;
            }
        }
    }
}
