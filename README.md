# 随行音乐 · GonicDrive

面向横屏使用的 Android 音乐播放器，通过 Subsonic API 连接 Gonic，直接播放服务器提供的音频流。支持 Android 10（API 29）及以上版本。

![playing](artifacts\playing.png)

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

本机环境已通过 `tools/build.ps1` 配置 JDK 和 Android SDK：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tools/build.ps1 :app:assembleDebug :app:lintDebug
```

生成的测试安装包：`app/build/outputs/apk/debug/app-debug.apk`。v1.4 的 `versionCode` 为 5，沿用项目原来的调试签名，可覆盖安装同签名旧版。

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

清理中断的冷启动恢复可单独验证（会清空所选模拟器中本应用的数据）：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File tests/cache-recovery-smoke.ps1 -Device emulator-5580
```

## 接口与凭证

新增使用 `getAlbumList2`、`getAlbum` 和 `search3`；全曲列表使用 Gonic 支持的字面双引号查询标记 `""`，并按 `songOffset` 分页。

服务器凭证存入 Android Keystore 保护的加密设置。持久化队列只包含歌曲元数据、索引和进度，不保存流媒体 URL 或明文密码。切换播放列表由后台播放服务完成，音乐库页面不接收带认证参数的流地址。
