# 纯 Java Gonic / Subsonic API

生产代码位于 `app/src/main/java/io/github/gonicdrive/api/`，只使用 Java / Android 标准库，目标 Java 8+、Android 11。网络方法是同步调用，应在工作线程执行。

固定公开契约：

```java
ServerConfig(String baseUrl, String username, String password)
// public final String baseUrl, username, password
String ServerConfig.fingerprint()

Song(String id, String title, String artist, String album, long durationSeconds)
// public final String id, title, artist, album; public final long durationSeconds

Playlist(String id, String name, int songCount)
// public final String id, name; public final int songCount

Album(String id, String name, String artist, int songCount, int year, long durationSeconds)
// public final String id, name, artist; public final int songCount, year;
// public final long durationSeconds

GonicClient(ServerConfig config)
void GonicClient.ping() throws IOException
List<Song> GonicClient.randomSongs(int size) throws IOException
List<Playlist> GonicClient.playlists() throws IOException
List<Song> GonicClient.playlistSongs(String id) throws IOException
List<Album> GonicClient.albums(int size, int offset) throws IOException
List<Song> GonicClient.albumSongs(String id) throws IOException
List<Song> GonicClient.songs(int size, int offset) throws IOException
String GonicClient.streamUrl(String songId)
```

`ServerConfig` 通过 URI 语法校验 HTTP/HTTPS 地址，不解析 DNS。地址去除末尾斜杠与一个末尾 `/rest` 段，保留反向代理前缀及已有百分号编码；拒绝 query、fragment、userinfo、无效 host 和端口。用户名与密码不能为 null、空字符串或全空白；保留非空凭据的原始字符。`fingerprint()` 对规范地址、用户名和密码进行带长度前缀的 SHA-256，返回 64 位十六进制，不返回任何原文。这是配置区分标识，不能替代密码加密存储。

每个请求和流地址都生成 16 字节随机盐，以 UTF-8 计算 `md5(password + salt)`，请求参数为 `u/t/s/v=1.16.1/c=GonicDrive/f=xml`。接口采用 `/rest/endpoint.view`。`streamUrl()` 只额外添加 `id`，不添加转码参数，也不发起网络请求。返回的流地址包含短期使用的认证材料，请勿记录或展示。

连接超时 10 秒，读取超时 15 秒。HTTP 重定向一律拒绝，每个 XML 响应限制为 4 MiB，XML 深度限制为 64。响应流与错误流均关闭，连接最终断开。SAX 支持默认与带前缀命名空间；必须成功安装的 LexicalHandler 拒绝所有 DOCTYPE，EntityResolver 拒绝外部解析，同时尽可能禁用各解析器的外部实体特性。Android ExpatReader 与 JDK SAX 支持必需的 lexical-handler 属性；不支持时解析失败，不降低安全要求。

Subsonic 40 / 50、其他协议错误与 HTTP 状态映射为中文 `IOException`。错误不包含服务器响应正文、认证地址或原始底层异常。歌曲时长使用 `long` 秒数；缺失、负值或无效值视为 0，有效小数秒向下截断。缺失歌名回退为 id，缺失歌手与专辑为空字符串。缺失或无效的歌单曲目数为 0；空歌单列表与空歌单内容返回空列表。缺失必需的列表容器、重复容器或缺少歌曲/歌单 id 视为无效响应。无效本地参数抛出不含参数原文的 `IllegalArgumentException`。

## 独立 JVM 测试

在项目根目录使用 PowerShell：

```powershell
& .\tests\api\run-tests.ps1
```

默认使用 `C:\Program Files\Android\Android Studio\jbr\bin`。其他 JDK 9+：

```powershell
& .\tests\api\run-tests.ps1 -JavaBin 'C:\path\to\jdk\bin'
```

脚本用 `javac --release 8 -encoding UTF-8 -Xlint:all,-options` 编译生产代码和测试，使用内置 `com.sun.net.httpserver.HttpServer` 绑定随机回环端口，不连接真实服务器。`.class` 与编译/运行日志全部位于 `tests/api/build/`，不写全局临时目录、不修改 Gradle 或其他构建文件。运行约 16 秒，其中一个故意不返回响应头的本地接口用于验证 15 秒读取超时。

也可在任意安装完整 JDK 9+ 的系统直接运行：

```text
javac --release 8 -encoding UTF-8 -d tests/api/build/classes app/src/main/java/io/github/gonicdrive/api/ServerConfig.java app/src/main/java/io/github/gonicdrive/api/Song.java app/src/main/java/io/github/gonicdrive/api/Playlist.java app/src/main/java/io/github/gonicdrive/api/Album.java app/src/main/java/io/github/gonicdrive/api/GonicClient.java tests/api/GonicClientTest.java
java -cp tests/api/build/classes GonicClientTest
```

JDK 8 可省略 `--release 8`（其默认编译目标即 Java 8）。

测试覆盖：配置验证与规范化、指纹隔离、模型字段、随机盐和 MD5 认证、UTF-8/保留字符参数编码、反向代理路径、默认与前缀命名空间、XML 转义、专辑列表与详情、全曲列表与分页参数、缺失专辑元数据、不可变返回列表、空歌单与顺序、64 位与异常时长、Subsonic 认证/权限错误、HTTP 错误、无效 XML、DOCTYPE、内部/外部实体与参数实体、UTF-16 实体攻击、所有常用重定向状态、已知长度及分块响应上限、XML 深度上限、错误后继续请求、参数校验、读取超时和网络失败脱敏。

最终结果见 `tests/api/build/test-results.log`。
