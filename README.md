# 随行音乐 · GonicDrive

面向横屏使用的 Android 音乐播放器，通过 Subsonic API 连接 Gonic，直接播放服务器提供的音频流。支持 Android 10（API 29）及以上版本。

![playing](artifacts/home.png)

## glass 分支：液态玻璃界面

![glass](artifacts/home-appearance/glass.png)

播放器、音乐库、连接 / 缓存 / 播放设置及原生对话框使用统一的蓝青色透明玻璃材质，保留横屏布局、中文操作标签、键盘焦点和至少 48dp 的操作目标。播放器采用圆形玻璃控制键；音乐库和设置采用左侧页签与右侧内容面板。缓存设置在宽屏并排显示，空间不足或字体放大时自动上下排列。

材质参考 [Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) 的视觉方向，以 Java 和原生 View 独立实现，不引入 Kotlin、Compose、NDK 或新的依赖。Android 13 / API 33 及以上的硬件画布使用 AGSL 折射、边缘高光和轻微色散；Android 10–12L、软件画布或着色器创建失败时使用柔化位图采样回退。

每个窗口共享缓存的装饰背景，按各个控件在屏幕中的位置采样。背景只在尺寸改变时生成，没有持续动画或前台画面截图，文字和密码不会进入玻璃采样位图。

[播放器截图](artifacts/glass/player.png) · [音乐库截图](artifacts/glass/library.png) · [设置截图](artifacts/glass/settings-connection.png)

## 首页样式

在「设置 → 外观 → 首页外观」中选择「经典」「极光」「玻璃」，保存后返回首页生效，默认使用玻璃。

三种样式共用当前首页结构，保留顶部的音乐库、播放队列和设置入口。经典使用绿色实色控件并跟随系统明暗模式；极光使用蓝紫光带和渐变圆形控件；玻璃沿用现有透明折射材质。音乐库、队列、设置和对话框始终保持玻璃外观。切换样式不重建首页、不重新加载播放队列，播放进度继续保留。

## v1.5 首页外观样式

在「设置 → 外观 → 首页外观」中可选择「经典」「极光」「玻璃」三种首页样式，默认使用玻璃。三种样式共用当前首页结构，音乐库、队列、设置和对话框始终保持玻璃外观；切换样式不重建首页、不重新加载播放队列，播放进度继续保留。

## v1.4 设置分页与播放模式

播放器右上角入口统一为「设置」。进入后分为「连接」「缓存」「播放」三个页签，页签内的改动均立即保存，切换页签不会丢失已填写但未保存的连接表单。

- **连接**：服务器管理功能不变。地址栏可直接填写局域网地址，例如 `192.168.1.10:4747` 或 `10.0.2.2/gonic`，未写协议时按 `http://` 处理；填写 `https://` 地址时保留原协议。
- **缓存**：原「缓存设置」页面并入此页签，音频上限、预加载网络范围和两类缓存的占用/清理保持不变。
- **播放**：新增播放模式。默认「列表循环」保持原有行为，播完最后一首后回到第一首继续；「顺序播放（播完即停）」在最后一首结束后停止；「单曲循环」反复播放当前歌曲。切换后立即作用于正在播放的队列，不重新加载。

![settings](artifacts/settings-tab-connection-light.png)

## v1.3 缓存与下一首预加载

「设置 → 缓存」可查看两类缓存占用，并分别清理音乐库列表和音频缓存；调整缓存设置不会重载播放队列。

- **音乐库**：专辑、歌曲分页、歌单与详情保存在应用私有目录，优先显示本地内容。五分钟内复用已有列表，过期后后台更新；更新失败保留已显示内容，可手动刷新。缓存最多 100 个查询、合计 20 MiB。
- **选曲**：播放服务复用用户看到的具体列表版本，不再为每次点播重复拉取同一列表。相同歌曲在歌单中重复出现时，仍按点选位置播放；原版本被清理或淘汰时提示刷新重选。
- **音频**：播放与预加载共用有限额的磁盘缓存，默认 512 MiB，可选择关闭、256 MiB、512 MiB 或 1 GiB，按最近使用情况回收。音频资源七天后重新读取，减少服务器替换同编号文件后长期使用旧缓存的问题。
- **下一首**：默认仅在非计费网络、当前播放就绪且未加载队列时预加载下一首约十秒；可关闭或允许所有网络。由 Media3 根据播放顺序调度，当前歌曲缓冲时停止预加载。
- **服务器隔离**：缓存按保存的服务器配置与账号身份隔离。切换服务器保留各自缓存；修改连接身份或删除服务器后，后台清理不再使用的分区。缓存键和列表快照不保存认证流地址。

音频清理不会中断正在使用缓存的播放，相关文件会在读取结束后释放，因此空间占用可能延迟下降。未完成的清理请求会持久保存，进程被结束后会在下次打开缓存前继续清理。列表可离线浏览不代表所有歌曲都能离线播放；完整离线播放需要该歌曲的全部音频已缓存，系统也可能回收应用缓存目录。

## v1.2 多服务器连接

连接设置支持保存多个服务器。原来的单服务器配置会自动迁移，账号和密码会保留，旧版播放来源配置继续兼容。

- **添加服务器**：点击「添加服务器」，填写名称、地址和账号；名称可留空，默认使用主机名。
- **切换服务器**：点击「已保存的服务器」下方的选择按钮，选中另一台已保存的服务器即可立即启用，并返回播放器加载该服务器的队列，无需再次测试保存；网络不可用时在播放器显示连接错误，可重试或切换其他服务器。
- **编辑服务器**：在连接设置中修改当前显示的服务器信息，再点击「测试连接并保存」；验证成功后更新原记录，不会新增重复记录，验证失败保留原配置。
- **选曲与队列**：在音乐库中浏览专辑、歌曲和歌单并选曲。连接设置不再提供播放来源选择；新连接默认请求 100 首随机歌曲，旧版保存的随机取歌或指定歌单配置继续兼容。切换服务器会停止当前播放并加载对应队列，点击播放后开始。
- **删除服务器**：删除前显示确认提示。删除当前使用的服务器会停止播放并断开连接；其他服务器保留，选择其中一台即可重新连接。

所有服务器的密码分别使用随机 IV 和 Android Keystore 加密。切换服务器、添加服务器或返回时，如有尚未保存的修改，会提示保留或放弃。

## v1.1 音乐库

播放器右上角新增「音乐库」和「播放队列」入口。

- **专辑**：按名称浏览专辑，显示歌手和曲目数量；进入专辑后可点播某首，或从第一首播放整张专辑。
- **歌曲**：每页读取 100 首，可上一页、下一页，也可点播或「播放本页」。播放本页会以当前页的歌曲替换播放队列。
- **歌单**：读取服务器已有歌单，查看曲目并点播或播放全部。
- **队列**：显示当前播放列表，标记当前歌曲，点选其他曲目即可跳转；返回播放器后继续使用上一曲、暂停/播放、下一曲。

在音乐库选曲时会确认已显示的列表快照，成功后才替换播放队列。列表版本失效会显示错误信息，保留原队列；可点「刷新」后重新选择。关闭或重启应用后会恢复保存的队列和进度；恢复后需要手动开始播放。

连接设置保持在原入口。音乐库使用当前已保存的服务器账户；切换账户后重新加载音乐库。应用内不提供创建、重命名或删除服务器歌单的操作。

## 构建与验证

在 GitHub 上手动构建时，先将工作流合入默认分支。在 **Actions → 构建调试 APK → Run workflow** 选择分支并运行。成功后，在该次运行页面的 **Artifacts** 下载 `GonicDrive-debug`，解压得到 `app-debug.apk`。

GitHub 托管的运行器每次都会生成新的调试签名，无法直接覆盖安装使用其他签名的版本。

本机环境已通过 `tools/build.ps1` 配置 JDK 和 Android SDK：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tools/build.ps1 :app:assembleDebug :app:lintDebug
```

生成的测试安装包：`app/build/outputs/apk/debug/app-debug.apk`。v1.5 的 `versionCode` 为 6，沿用项目原来的调试签名，可覆盖安装同签名旧版。

配置、音乐库缓存与音频缓存的设备测试（只在可丢弃模拟器运行；配置测试使用真实 Android Keystore，测试后恢复原连接设置）：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tools/build.ps1 :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5580 shell am force-stop io.github.gonicdrive
adb -s emulator-5580 shell am instrument -w io.github.gonicdrive.test/io.github.gonicdrive.ConfigStoreInstrumentation
adb -s emulator-5580 shell am instrument -w io.github.gonicdrive.test/io.github.gonicdrive.LibraryCacheInstrumentation
adb -s emulator-5580 shell am instrument -w io.github.gonicdrive.test/io.github.gonicdrive.AudioCacheInstrumentation
```

多服务器界面回归需要同时启动两个演示服务（分别在独立终端运行）：

```powershell
python tests/demo_server.py --port 8798 --extra-songs 100
python tests/demo_server.py --port 8799
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/connections-smoke.ps1 -Device emulator-5580
```

该脚本验证连接设置中已无播放来源按钮、新增服务器 A 的随机队列为 107 首（8798 演示服务忽略请求的 size=100，返回全部 107 首歌曲）、服务器 B 默认随机队列为 7 首，以及添加、编辑、选择、认证失败后保留当前服务器、播放中切换、进程重启、未保存提醒和删除流程。脚本会修改演示模拟器的连接设置，不操作实体设备；截图保存在 `artifacts/connections/`。

接口测试：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/api/run-tests.ps1 -JavaBin "$env:JAVA_HOME\bin"
```

模拟器测试使用本地演示服务器，无需真实音乐文件：

```powershell
python tests/demo_server.py --port 8798 --extra-songs 100
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/library-smoke.ps1 -Device emulator-5580
# 完整流程通过后，验证缓存列表复用和断网刷新（临时断开并恢复演示端口转发）
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/library-network-smoke.ps1 -Device emulator-5580
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/cache-smoke.ps1 -Device emulator-5580
```

演示服务仅监听本机。脚本通过 ADB reverse 转发演示端口，仅允许 emulator-* 设备，会把该模拟器中的连接设置改为演示账户；不会操作连接的实体手机。演示曲库包含 3 张专辑、1 个歌单和 107 首可播放曲目，用于验证跨页浏览。界面截图保存在 `artifacts/library/`。

播放计时持续更新时，`uiautomator dump` 可能无法等到界面空闲。安装上述 AndroidTest APK 后，曲库、离线曲库、缓存和多服务器冒烟脚本会自动使用独立测试进程中的 `UiSnapshotInstrumentation`，直接读取当前无障碍树，不重启播放器；密码节点仅写入等长掩码。未安装测试 APK 时仍可回退到系统快照，但无法取得新快照时会明确失败，避免复用旧 XML。

首页样式回归使用同一演示服务和已安装的 AndroidTest APK，仅允许可丢弃模拟器：

```powershell
adb -s emulator-5580 reverse tcp:8798 tcp:8798
adb -s emulator-5580 shell am instrument -w -e demoPort 8798 io.github.gonicdrive.test/io.github.gonicdrive.HomeAppearanceInstrumentation
```

该测试通过真实设置对话框连续选择六次样式，检查首页实例、安全区内边距、队列与播放连续性，以及其他页面的玻璃外观；同时覆盖软件 Canvas 绘制。提供 `demoPort` 会加载演示连接并替换测试模拟器的播放队列，结束时暂停播放，恢复原连接和首页偏好。省略 `demoPort` 可只验证外观流程。首页软件渲染预览保存在模拟器应用外部文件目录的 `home-appearance/` 下，可用 `adb pull` 导出。

清理中断的冷启动恢复可单独验证（会清空所选模拟器中本应用的数据）：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/cache-recovery-smoke.ps1 -Device emulator-5580
```

## 接口与凭证

新增使用 `getAlbumList2`、`getAlbum` 和 `search3`；全曲列表使用 Gonic 支持的字面双引号查询标记 `""`，并按 `songOffset` 分页。

服务器凭证存入 Android Keystore 保护的加密设置。持久化队列只包含歌曲元数据、索引和进度，不保存流媒体 URL 或明文密码。切换播放列表由后台播放服务完成，音乐库页面不接收带认证参数的流地址。
