<h1 align="center">Apple Music Downloader Android</h1>

<p align="center">在 Android 上浏览 Apple Music 榜单、试听歌曲、播放本地音乐和管理下载。支持后台播放、锁屏控制和逐字歌词，无需 Root、Termux 或电脑常驻。</p>

<p align="center">
  <a href="https://github.com/Andrew05213/applemusic-downloader-android/actions/workflows/android-stability.yml?query=branch%3Acodex%2Fandroid-m6-downloads"><img alt="Android Verify" src="https://img.shields.io/github/actions/workflow/status/Andrew05213/applemusic-downloader-android/android-stability.yml?branch=codex%2Fandroid-m6-downloads&amp;style=flat-square&amp;label=Android%20Verify&amp;labelColor=2B3245"></a>
  <a href="#下载与安装"><img alt="Android 8.0 及以上" src="https://img.shields.io/badge/Android-8.0%2B-4B67B4?style=flat-square&amp;logo=android&amp;logoColor=white&amp;labelColor=2B3245"></a>
  <a href="LICENSE"><img alt="许可证 Apache-2.0" src="https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF%E8%AF%81-Apache--2.0-4B67B4?style=flat-square&labelColor=2B3245"></a>
  <a href="https://github.com/Andrew05213/applemusic-downloader-android/issues"><img alt="问题反馈" src="https://img.shields.io/badge/%E9%97%AE%E9%A2%98%E5%8F%8D%E9%A6%88-GitHub%20Issues-4B67B4?style=flat-square&logo=github&logoColor=white&labelColor=2B3245"></a>
  <a href="https://qun.qq.com/universal-share/share?ac=1&amp;authKey=aRFZEm8UHKTmbnDbXMIS9Pb71v0OtSxD%2FEnrQXar%2Bg3%2FkZfYZQKMVCRleIwcV13Q&amp;busi_data=eyJncm91cENvZGUiOiIxMTMxMjc3MDM2IiwidG9rZW4iOiJubVVESUNBODJRSkQ3Q2xMK2VpZWtudjFaNEFlNkloc3ZNVGlaT2hvVWZCVzkwYWJ6MU9ocWJwRExFcFFPQWZzIiwidWluIjoiMzEyOTk0NjcwMSJ9&amp;data=CPyNCmgNvrBf-z0RY3PcYqswhr2yYWEGmBocySkcnBszLAjpuZckyrAk9wups58lj6uLA26mDcYhj1Q9TjhHNw&amp;svctype=4&amp;tempid=h5_group_info"><img alt="QQ 群 1131277036" src="https://img.shields.io/badge/QQ%20%E7%BE%A4-1131277036-4B67B4?style=flat-square&logo=qq&logoColor=white&labelColor=2B3245"></a>
</p>

<p align="center">
  <a href="#下载与安装">下载与安装</a> · <a href="#界面与快速上手">界面与快速上手</a> · <a href="#功能">功能</a> · <a href="android/README.md">开发文档</a> · <a href="https://github.com/Andrew05213/applemusic-downloader-native">Windows 版</a> · <a href="https://github.com/Andrew05213/applemusic-downloader-android/issues">问题反馈</a>
</p>

## 下载与安装

当前为 **0.3.0-alpha.2 开发预览版**，支持 Android 8.0 及以上系统，尚未发布正式安装包。正式版本将在 [GitHub Releases](https://github.com/Andrew05213/applemusic-downloader-android/releases) 提供。

| 版本 | 适用场景 | 获取方式 |
| --- | --- | --- |
| 开发预览版 | 浏览、试听、导入本地音乐和管理音频文件 | 见 [Android 客户端文档](android/README.md) |
| 离线测试版 | 在模拟器上验证播放与系统媒体控件 | [GitHub Actions](https://github.com/Andrew05213/applemusic-downloader-android/actions/workflows/android-stability.yml?query=branch%3Acodex%2Fandroid-m6-downloads) 中的 `offline-fixture` |

离线测试包中的 `app.apk` 是测试应用，`tests.apk` 是自动化测试组件，`SHA256SUMS` 用于核对文件。测试包使用独立包名，不包含 Apple 专有库。无需登录即可体验本地播放。

## 界面与快速上手

以下截图来自 [Android 15 模拟器的离线验收](https://github.com/Andrew05213/applemusic-downloader-android/actions/runs/52786010739)，系统媒体卡片使用示例曲目《夏至》。点击图片可查看大图。

<p align="center">
  <a href="docs/screenshots/library.png"><img src="docs/screenshots/library.png" width="24%" alt="资料库中的导入音乐按钮、本地曲目和收藏"></a>
  <a href="docs/screenshots/playing.png"><img src="docs/screenshots/playing.png" width="24%" alt="播放页的曲目信息、进度条和队列入口"></a>
  <a href="docs/screenshots/notification.png"><img src="docs/screenshots/notification.png" width="24%" alt="下拉通知栏中的媒体卡片"></a>
  <a href="docs/screenshots/lockscreen.png"><img src="docs/screenshots/lockscreen.png" width="24%" alt="锁屏时的歌曲信息和播放控制"></a>
</p>

### 导入音乐与同步歌词

1. 打开「资料库」，点「导入音乐」，通过系统文件选择器选取音频。移出资料库不会删除原文件。
2. 点一首歌进入播放页。拖动进度条定位，点「播放队列」切歌，点爱心收藏。
3. 宽屏下，播放控件和歌词并排显示。点「歌词 → 选择 LRC 歌词」，选取 UTF-8 编码的 LRC 文件。普通歌词按行同步，带字词时间戳的歌词会逐字高亮。

### 后台播放与耳机控制

1. 播放音乐后返回桌面或锁屏，歌曲会继续播放。下拉通知栏或点亮锁屏，即可查看歌名、艺人并控制播放。
2. 用耳机的播放键暂停或继续。在连续的本地播放队列中，还可以用上一首、下一首按键切歌。具体按键和锁屏样式取决于耳机及系统设置。
3. 点击媒体卡片回到应用，再点底栏封面展开播放页。拔出耳机或断开当前蓝牙音频输出时，播放器会响应系统的音频输出变化提醒并暂停。

### 选择音质、文件名和目录

1. 打开「下载 → 下载偏好」，选择原格式、ALAC、FLAC、MP3 320 kbps 或 AAC-LC 256 kbps。ALAC 和 FLAC 需要受支持的无损音源。
2. 点击字段组合文件名，例如 `{tracknum:02d}. {artist} - {title}`。预览会自动加上扩展名。
3. 点击「选择文件夹」，在系统选择器里授权后点「保存设置」。新完成的直链任务会自动另存到该目录，同名文件会追加序号。已下载的曲目可点「导出文件」应用新设置。

## 功能

- **浏览与搜索**　在「主页」或「新发现」切换地区，在「搜索」中输入歌名、艺人，或粘贴 Apple Music 单曲、专辑链接。
- **试听**　点标有「试听」的曲目播放官方片段。试听不会自动连播下一段，也不会保存为音频文件。
- **资料库**　管理本地曲目、收藏和最近播放。只有实际开始播放的歌曲才会记入历史。
- **直链下载**　在「下载」页粘贴有权保存的 HTTPS 音频直链，每行一条，点「加入队列」。支持 1–8 路并行（默认 3 路），可查看速度、暂停、继续和重试。队列最多保留 50 个任务，单文件最大 512 MiB。粘贴 Apple Music 单曲或专辑分享链接会进入目录查看曲目和试听。
- **存储管理**　查看下载占用和剩余空间，按需导出或删除文件。卸载前请先导出需要保留的音乐。
- **外观**　点击右上角的月亮或太阳切换深浅色模式，应用会记住选择。

## 参与开发

Android 客户端使用 Kotlin、Jetpack Compose 和 Media3。离线验收使用 JDK 17、Gradle 8.9、Android SDK 35、NDK 27.2.12479018、CMake 3.22.1 和 Python 3。进入 `android` 目录后执行以下命令。

```sh
python3 -m unittest -v test_fetch_auth
python3 fetch-auth.py
gradle -Pm3Fixture=true :mobile:assembleDebug :mobile:assembleDebugAndroidTest
```

[下载与播放验收](.github/workflows/android-stability.yml)使用 Android 14 和 15 的 x86_64 模拟器与合成音频。[账号回归](.github/workflows/android-account.yml)独立验证账号状态和依赖校验。实体耳机、厂商锁屏和 ARM64 真机仍需单独验证。

欢迎通过 [GitHub Issues](https://github.com/Andrew05213/applemusic-downloader-android/issues) 反馈问题，加入交流 QQ 群（**1131277036**）讨论，或提交 Pull Request。反馈时请附应用版本、机型、Android 版本和复现步骤。请勿上传密码、验证码、令牌、会话文件或私人音乐。

## 项目文档

- [Android 客户端与构建说明](android/README.md)
- [早期移植设计与实验记录](reports/design.md)
- [第三方来源与授权](NOTICE)

## 许可证

本项目的原创代码和修改采用 [Apache License 2.0](LICENSE)。第三方组件保留各自的版权和许可证声明。

## 第三方说明

本项目与 Apple 无隶属关系，不分发 Apple 专有二进制文件。请只访问和保存你有权使用的内容。目录和试听的可用性因地区而异。
