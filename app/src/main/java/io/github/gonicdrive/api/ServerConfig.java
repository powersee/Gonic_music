package io.github.gonicdrive.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Immutable connection settings. Validation does not perform any network or DNS requests. */
public final class ServerConfig {
    public final String baseUrl;
    public final String username;
    public final String password;

    private final String fingerprint;

    public ServerConfig(String baseUrl, String username, String password) {
        if (username == null || username.trim().isEmpty()) {
            throw new IllegalArgumentException("用户名不能为空。");
        }
        if (password == null || password.trim().isEmpty()) {
            throw new IllegalArgumentException("密码不能为空。");
        }
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.username = username;
        this.password = password;
        this.fingerprint = createFingerprint(this.baseUrl, username, password);
    }

    /** Opaque, stable identifier; never embeds the address, account, or password as plain text. */
    public String fingerprint() {
        return fingerprint;
    }

    private static String normalizeBaseUrl(String value) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("服务器地址不能为空。");
        }
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme)
                    && !"https".equalsIgnoreCase(scheme))) {
                throw invalidAddress();
            }
            uri = uri.parseServerAuthority();
            if (uri.isOpaque() || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.getPort() == 0
                    || uri.getPort() > 65535) {
                throw invalidAddress();
            }
            // Reparse the ASCII representation so non-ASCII proxy paths remain URL encoded.
            URI ascii = new URI(uri.toASCIIString());
            String path = ascii.getRawPath();
            if (path == null) {
                path = "";
            }
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            if (path.endsWith("/rest")) {
                path = path.substring(0, path.length() - "/rest".length());
                while (path.endsWith("/")) {
                    path = path.substring(0, path.length() - 1);
                }
            }
            String host = ascii.getHost().toLowerCase(Locale.ROOT);
            if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
                host = "[" + host + "]";
            }
            return scheme.toLowerCase(Locale.ROOT) + "://" + host
                    + (ascii.getPort() < 0 ? "" : ":" + ascii.getPort()) + path;
        } catch (URISyntaxException exception) {
            throw invalidAddress();
        }
    }

    private static IllegalArgumentException invalidAddress() {
        return new IllegalArgumentException("服务器地址无效：请填写不含账号、查询参数或片段的 HTTP/HTTPS 地址。");
    }

    private static String createFingerprint(String baseUrl, String username, String password) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            // Length prefixes keep adjacent values unambiguous, including embedded separators.
            for (String value : new String[] {baseUrl, username, password}) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update((byte) (bytes.length >>> 24));
                digest.update((byte) (bytes.length >>> 16));
                digest.update((byte) (bytes.length >>> 8));
                digest.update((byte) bytes.length);
                digest.update(bytes);
            }
            return hex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("SHA-256 is required by the Java platform.");
        }
    }

    static String hex(byte[] bytes) {
        final char[] alphabet = "0123456789abcdef".toCharArray();
        char[] encoded = new char[bytes.length * 2];
        for (int index = 0; index < bytes.length; index++) {
            encoded[index * 2] = alphabet[(bytes[index] & 0xff) >>> 4];
            encoded[index * 2 + 1] = alphabet[bytes[index] & 0x0f];
        }
        return new String(encoded);
    }
}
