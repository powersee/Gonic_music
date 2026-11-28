# AGENTS.md — GonicDrive（随行音乐）

Android 横屏音乐播放器，纯 Java + AndroidX Media3，通过 Subsonic API 播放 Gonic 服务器音频流。
无 Kotlin、无 Compose、无 BuildConfig。包名 `io.github.gonicdrive`。

## 构建：必须用 tools/build.ps1，不要直接跑 gradlew
```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tools/build.ps1 :app:assembleDebug :app:lintDebug
```

- 脚本硬性要求：JDK **17**（精确版本）、SDK platform **android-35**、build-tools **36.0.0**；不安装/不改全局 JDK 或 SDK。
- 它会把 Gradle/JDK/SDK 缓存隔离到 gitignore 的 `.tools/`，并重写 `local.properties` 的 `sdk.dir`。
- 工具链：Gradle 9.6.0 / AGP 9.2.1 / compileSdk 35 / minSdk 29 (Android 10) / targetSdk 35；`org.gradle.daemon=false`。
- 产物：`app/build/outputs/apk/debug/app-debug.apk`。

## 测试
- **纯 JVM API 测试**（无需服务器，约 16s）：`pwsh -NoProfile -ExecutionPolicy Bypass -File tests/api/run-tests.ps1`
  - 默认用 Android Studio jbr；其他 JDK 9+ 传 `-JavaBin <jdk>\bin`。日志在 `tests/api/build/`。
- **UI 冒烟测试**：只能对可丢弃的 `emulator-*` 运行（脚本会拒绝实体设备），需先起演示服务并安装 debug APK：
  - `python tests/demo_server.py --port 8798 --extra-songs 100`（多服务器场景再加 `--port 8799`）
  - 先跑 `tests/library-smoke.ps1`，再跑 `tests/library-network-smoke.ps1`（后者会临时断开端口转发）。
  - 脚本用 `adb reverse` 转发端口；截图写入 `artifacts/`。
- **Keystore 设备校验**：`ConfigStoreInstrumentation`（真实 Android Keystore，仅模拟器，跑完恢复原设置）。

## 架构（改代码前先读）
- `app/src/main/java/io/github/gonicdrive/api/`：**纯 Java、零依赖、同步网络**。被独立 `javac --release 8` 编译，**不得用 Java 9+ API**；公开签名是契约（见 `tests/api/README.md`），不要改。
- `PlaybackService`（Media3 `MediaSessionService`）**独占所有队列变更**。Activity 只发 `SessionCommand`（`PLAY_LIBRARY`/`RELOAD`/`RETRY`），不要从 Activity 直接改播放器或队列。
- `ConfigStore`：多服务器配置存 SharedPreferences `connection`，密码用 AES/GCM + Android Keystore（别名 `gonic_drive_credentials_v1`），并迁移旧单服务器配置。
- `QueueStore`：仅把歌曲元数据/索引/进度写入 `playback.json`（AtomicFile），不存流 URL。
- `SettingsActivity` 是**单页三页签**（连接/缓存/播放），页签用普通 View 显隐实现，**不要为单个页签新建 Activity**；缓存页签复用 `CacheSettings`，播放页签复用 `PlaybackSettings`（SharedPreferences `playback_settings`），由 `PlaybackService` 监听变化并映射到 `player.setRepeatMode`（列表循环=`REPEAT_MODE_ALL`、顺序播放=`REPEAT_MODE_OFF`、单曲循环=`REPEAT_MODE_ONE`）。
- 地址栏允许只填主机/IP（无 `://` 时补 `http://`），该处理只在 Activity 层做，`ServerConfig` 的地址契约不变。
- 三个 Activity（`MainActivity`/`SettingsActivity`/`LibraryActivity`）均横屏，必须调用 `UiWindow.fit(...)` 处理车机导航栏/键盘安全区。

## 安全红线（不可放松）
- 密码、认证 token、流 URL 绝不写日志、明文落盘或塞进播放快照/Intent。
- `GonicClient` 的安全约束（禁重定向、4 MiB 响应上限、XML 深度 64、拒绝 DOCTYPE/外部实体）不可降低。
- 用户可见文案用中文。

## 其他
- `.tools/`、`**/build/`、`local.properties`、`*.jks`/`*.keystore` 均被 gitignore。
- 仓库当前 `master` 无任何提交，不要假设存在 CI 或发布流程。
