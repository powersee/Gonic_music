# 随行音乐首页确认稿：现有界面依据

这是已有 Android 首页的局部调整确认稿，不是新视觉方案。

- Logo：取自 `app/src/main/res/drawable/ic_mark.xml` 的原始矢量路径，在 HTML 中以 SVG data URL 内嵌，保持单文件离线可打开。
- 主要界面参考：`artifacts/home-style/home-playing.png`。
- 辅助视觉参考：项目根目录的 `Gemini_Generated_Image_oagjizoagjizoagj.jpg`。
- 背景、边框、文字和按钮色值：`app/src/main/res/values/home_colors.xml`。
- 极光背景依据：`app/src/main/java/io/github/gonicdrive/HomeBackdropDrawable.java`。
- 三颗控制键的材质、图标、中文标签依据：`app/src/main/java/io/github/gonicdrive/TransportButton.java`。
- 顶部导航图标路径：`app/src/main/res/drawable/ic_home_library.xml`、`ic_home_queue.xml`。

## 本次调整

1. 保留歌曲信息下方唯一的播放进度条。
2. 移除下方重复进度条和重复时间，底部仅显示 `2/12` 格式的曲目计数。
3. 上一曲、播放/暂停、下一曲均为正圆，缩小并居中排列，中文标签仍位于按钮内部。
4. 提供三档尺寸：紧凑（侧键 168 / 主键 200）、标准（侧键 200 / 主键 232）、舒展（侧键 224 / 主键 256），均为 1365×768 设计坐标像素。

## 原型说明

- 交付 `index.html`；所有样式、图标和脚本内嵌，无网络依赖，双击可打开。
- 界面使用演示曲目和 12 首示例队列；播放键只切换原型状态，没有实际音频。
- 可演示上一曲、下一曲、播放/暂停、拖动进度、尺寸切换、顶部导航面板及全屏。
- 1365×768 横屏画布自适应缩放；确认工具条位于 App 界面外，专注预览时可隐藏。
- 本轮不修改 Android 源码。
