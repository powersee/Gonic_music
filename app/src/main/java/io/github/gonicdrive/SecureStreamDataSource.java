package io.github.gonicdrive;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HTTP audio source that never follows redirects or exposes an authenticated URI in errors. */
@SuppressWarnings("UnsafeOptInUsageError")
public final class SecureStreamDataSource extends BaseDataSource {
    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final String USER_AGENT = "GonicDrive/1.0";
    private static final Pattern CONTENT_RANGE = Pattern.compile(
            "(?i)^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)\\s*$");
    private static final Pattern UNSATISFIED_RANGE = Pattern.compile(
            "(?i)^bytes\\s+\\*/(\\d+)\\s*$");

    /** Resolves an opaque in-process stream URI to its authenticated HTTP endpoint. */
    public interface UriResolver {
        Uri resolve(Uri uri) throws IOException;
    }

    /** Factory for non-redirecting audio HTTP sources. */
    public static final class Factory implements DataSource.Factory {
        private final int connectTimeoutMs;
        private final int readTimeoutMs;
        private final UriResolver uriResolver;

        public Factory() {
            this(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, uri -> uri);
        }

        public Factory(UriResolver uriResolver) {
            this(CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, uriResolver);
        }

        public Factory(int connectTimeoutMs, int readTimeoutMs) {
            this(connectTimeoutMs, readTimeoutMs, uri -> uri);
        }

        public Factory(int connectTimeoutMs, int readTimeoutMs, UriResolver uriResolver) {
            if (uriResolver == null) throw new IllegalArgumentException("缺少安全音频解析器");
            this.connectTimeoutMs = Math.max(1, connectTimeoutMs);
            this.readTimeoutMs = Math.max(1, readTimeoutMs);
            this.uriResolver = uriResolver;
        }

        @Override public SecureStreamDataSource createDataSource() {
            return new SecureStreamDataSource(connectTimeoutMs, readTimeoutMs, uriResolver);
        }
    }

    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final UriResolver uriResolver;
    private volatile HttpURLConnection connection;
    private volatile InputStream inputStream;
    private Uri openedUri;
    private long bytesToRead = C.LENGTH_UNSET;
    private long bytesRead;
    private boolean transferStarted;
    private boolean opened;

    private SecureStreamDataSource(int connectTimeoutMs, int readTimeoutMs, UriResolver uriResolver) {
        super(true);
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.uriResolver = uriResolver;
    }

    @Override public long open(DataSpec dataSpec) throws IOException {
        if (opened) throw new IOException("音频请求状态无效");
        bytesRead = 0;
        bytesToRead = C.LENGTH_UNSET;
        openedUri = null;
        transferInitializing(dataSpec);
        HttpURLConnection openedConnection = null;
        try {
            if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) {
                throw new IOException("音频请求方式无效");
            }
            Uri resolvedUri = uriResolver.resolve(dataSpec.uri);
            if (resolvedUri == null) throw new IOException("音频地址无效");
            URL url = new URL(resolvedUri.toString());
            String protocol = url.getProtocol();
            if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
                throw new IOException("音频地址协议无效");
            }
            openedConnection = (HttpURLConnection) url.openConnection();
            connection = openedConnection;
            openedConnection.setConnectTimeout(connectTimeoutMs);
            openedConnection.setReadTimeout(readTimeoutMs);
            openedConnection.setInstanceFollowRedirects(false);
            openedConnection.setUseCaches(false);
            openedConnection.setDoInput(true);
            openedConnection.setRequestMethod("GET");
            openedConnection.setRequestProperty("User-Agent", USER_AGENT);
            openedConnection.setRequestProperty("Accept-Encoding", "identity");
            for (Map.Entry<String, String> header : dataSpec.httpRequestHeaders.entrySet()) {
                String name = header.getKey();
                if (name == null || name.equalsIgnoreCase("Range")
                        || name.equalsIgnoreCase("Accept-Encoding")
                        || name.equalsIgnoreCase("User-Agent")) continue;
                openedConnection.setRequestProperty(name, header.getValue());
            }
            addRangeHeader(openedConnection, dataSpec);
            openedConnection.connect();

            int responseCode = openedConnection.getResponseCode();
            if (responseCode == 416) {
                long resourceLength = parseUnsatisfiedLength(openedConnection.getHeaderField("Content-Range"));
                if (resourceLength >= 0 && dataSpec.position == resourceLength) {
                    bytesToRead = 0;
                    openedUri = dataSpec.uri;
                    transferStarted = true;
                    opened = true;
                    transferStarted(dataSpec);
                    return 0;
                }
                throw new IOException("音频数据范围无效");
            }
            if (responseCode >= 300 && responseCode < 400) {
                throw new IOException("服务器拒绝音频重定向");
            }
            if (responseCode < 200 || responseCode > 299) {
                throw new IOException("音频服务器响应异常");
            }
            String contentEncoding = openedConnection.getHeaderField("Content-Encoding");
            if (contentEncoding != null && !contentEncoding.trim().isEmpty()
                    && !"identity".equalsIgnoreCase(contentEncoding.trim())) {
                throw new IOException("音频响应编码不受支持");
            }

            long skipBytes = 0;
            long responseReadLength = C.LENGTH_UNSET;
            long exposedLength = C.LENGTH_UNSET;
            if (responseCode == HttpURLConnection.HTTP_PARTIAL) {
                Matcher range = CONTENT_RANGE.matcher(valueOrEmpty(openedConnection.getHeaderField("Content-Range")));
                if (!range.matches()) throw new IOException("音频数据范围无效");
                long rangeStart = Long.parseLong(range.group(1));
                long rangeEnd = Long.parseLong(range.group(2));
                if (rangeEnd < rangeStart || rangeStart != dataSpec.position) {
                    throw new IOException("音频数据范围无效");
                }
                long responseLength = rangeEnd - rangeStart + 1;
                String totalText = range.group(3);
                long totalLength = "*".equals(totalText) ? C.LENGTH_UNSET : Long.parseLong(totalText);
                if (totalLength != C.LENGTH_UNSET) {
                    if (rangeStart >= totalLength || rangeEnd >= totalLength) {
                        throw new IOException("音频数据范围无效");
                    }
                    long expectedLength = totalLength - rangeStart;
                    if (dataSpec.length != C.LENGTH_UNSET) {
                        expectedLength = Math.min(expectedLength, dataSpec.length);
                    }
                    if (responseLength < expectedLength) throw new IOException("音频数据未完整接收");
                    responseReadLength = expectedLength;
                    exposedLength = expectedLength;
                } else if (dataSpec.length == C.LENGTH_UNSET) {
                    // The server only disclosed this response slice, not the resource's total size.
                    responseReadLength = responseLength;
                    exposedLength = C.LENGTH_UNSET;
                } else {
                    if (responseLength < dataSpec.length) throw new IOException("音频数据未完整接收");
                    responseReadLength = dataSpec.length;
                    exposedLength = dataSpec.length;
                }
            } else {
                // Some servers ignore Range and answer 200. Preserve byte-seek behavior.
                skipBytes = dataSpec.position;
                long contentLength = openedConnection.getContentLengthLong();
                if (contentLength >= 0) {
                    if (skipBytes > contentLength) throw new IOException("音频数据范围无效");
                    responseReadLength = contentLength - skipBytes;
                    exposedLength = responseReadLength;
                }
                if (dataSpec.length != C.LENGTH_UNSET) {
                    responseReadLength = responseReadLength == C.LENGTH_UNSET
                            ? dataSpec.length : Math.min(responseReadLength, dataSpec.length);
                    exposedLength = responseReadLength;
                }
            }

            InputStream stream = openedConnection.getInputStream();
            inputStream = stream;
            skipFully(stream, skipBytes);
            bytesToRead = responseReadLength;
            openedUri = dataSpec.uri;
            transferStarted = true;
            opened = true;
            transferStarted(dataSpec);
            return exposedLength;
        } catch (IOException | RuntimeException failure) {
            cleanupConnection();
            openedUri = null;
            opened = false;
            throw new IOException("音频请求失败");
        }
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (!opened || openedUri == null || inputStream == null) {
            if (opened && bytesToRead == 0) return C.RESULT_END_OF_INPUT;
            throw new IOException("音频读取状态无效");
        }
        if (bytesToRead != C.LENGTH_UNSET) {
            long remaining = bytesToRead - bytesRead;
            if (remaining <= 0) return C.RESULT_END_OF_INPUT;
            length = (int) Math.min((long) length, remaining);
        }
        try {
            if (Thread.currentThread().isInterrupted()) throw new IOException("音频请求已取消");
            int count = inputStream.read(buffer, offset, length);
            if (count == -1) {
                if (bytesToRead != C.LENGTH_UNSET && bytesRead < bytesToRead) {
                    throw new IOException("音频数据未完整接收");
                }
                return C.RESULT_END_OF_INPUT;
            }
            bytesRead += count;
            bytesTransferred(count);
            return count;
        } catch (IOException | RuntimeException failure) {
            throw new IOException("音频读取失败");
        }
    }

    /** The non-redirecting upstream URI is only consumed by CacheDataSource internally. */
    @Override public Uri getUri() {
        return openedUri;
    }

    /** No response headers are required for playback; hiding them also avoids leaking redirect data. */
    @Override public Map<String, List<String>> getResponseHeaders() {
        return Collections.emptyMap();
    }

    @Override public void close() {
        boolean wasStarted = transferStarted;
        transferStarted = false;
        opened = false;
        openedUri = null;
        bytesRead = 0;
        bytesToRead = C.LENGTH_UNSET;
        cleanupConnection();
        if (wasStarted) transferEnded();
    }

    private static void addRangeHeader(HttpURLConnection connection, DataSpec dataSpec)
            throws IOException {
        if (dataSpec.position == 0 && dataSpec.length == C.LENGTH_UNSET) return;
        StringBuilder range = new StringBuilder("bytes=").append(dataSpec.position).append('-');
        if (dataSpec.length != C.LENGTH_UNSET) {
            if (dataSpec.length <= 0 || dataSpec.position > Long.MAX_VALUE - dataSpec.length) {
                throw new IOException("音频数据范围无效");
            }
            range.append(dataSpec.position + dataSpec.length - 1);
        }
        connection.setRequestProperty("Range", range.toString());
    }

    private static void skipFully(InputStream stream, long bytes) throws IOException {
        byte[] scratch = new byte[8192];
        long remaining = bytes;
        while (remaining > 0) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("音频请求已取消");
            int count = stream.read(scratch, 0, (int) Math.min((long) scratch.length, remaining));
            if (count < 0) throw new IOException("音频数据范围无效");
            remaining -= count;
        }
    }

    private static long parseUnsatisfiedLength(String header) {
        Matcher matcher = UNSATISFIED_RANGE.matcher(valueOrEmpty(header));
        if (!matcher.matches()) return -1;
        try { return Long.parseLong(matcher.group(1)); }
        catch (NumberFormatException ignored) { return -1; }
    }

    private static String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }

    private void cleanupConnection() {
        InputStream stream = inputStream;
        inputStream = null;
        if (stream != null) {
            try { stream.close(); }
            catch (IOException ignored) { }
        }
        HttpURLConnection current = connection;
        connection = null;
        if (current != null) {
            try { current.disconnect(); }
            catch (RuntimeException ignored) { }
        }
    }
}
