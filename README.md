<h1 align="center">Apple Music Downloader Android</h1>

<p align="center">在 Android 上浏览 Apple Music 榜单、试听歌曲和播放本地音乐。支持专辑和歌单批量选曲、并行下载、音频转换、动态封面、同步歌词和后台播放，无需 Root、Termux 或电脑常驻。</p>

<p align="center">
  <a href="https://github.com/Andrew05213/applemusic-downloader-android/actions/workflows/android-stability.yml"><img alt="Android Verify" src="https://img.shields.io/github/actions/workflow/status/Andrew05213/applemusic-downloader-android/android-stability.yml?style=flat-square&amp;label=Android%20Verify&amp;labelColor=2B3245"></a>
  <a href="#下载与安装"><img alt="Android 8.0 及以上" src="https://img.shields.io/badge/Android-8.0%2B-4B67B4?style=flat-square&amp;logo=android&amp;logoColor=white&amp;labelColor=2B3245"></a>
  <a href="LICENSE"><img alt="许可证 Apache-2.0" src="https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF%E8%AF%81-Apache--2.0-4B67B4?style=flat-square&labelColor=2B3245"></a>
  <a href="https://github.com/Andrew05213/applemusic-downloader-android/issues"><img alt="问题反馈" src="https://img.shields.io/badge/%E9%97%AE%E9%A2%98%E5%8F%8D%E9%A6%88-GitHub%20Issues-4B67B4?style=flat-square&logo=github&logoColor=white&labelColor=2B3245"></a>
  <a href="https://qun.qq.com/universal-share/share?ac=1&amp;authKey=aRFZEm8UHKTmbnDbXMIS9Pb71v0OtSxD%2FEnrQXar%2Bg3%2FkZfYZQKMVCRleIwcV13Q&amp;busi_data=eyJncm91cENvZGUiOiIxMTMxMjc3MDM2IiwidG9rZW4iOiJubVVESUNBODJRSkQ3Q2xMK2VpZWtudjFaNEFlNkloc3ZNVGlaT2hvVWZCVzkwYWJ6MU9ocWJwRExFcFFPQWZzIiwidWluIjoiMzEyOTk0NjcwMSJ9&amp;data=CPyNCmgNvrBf-z0RY3PcYqswhr2yYWEGmBocySkcnBszLAjpuZckyrAk9wups58lj6uLA26mDcYhj1Q9TjhHNw&amp;svctype=4&amp;tempid=h5_group_info"><img alt="QQ 群 1131277036" src="https://img.shields.io/badge/QQ%20%E7%BE%A4-1131277036-4B67B4?style=flat-square&logo=qq&logoColor=white&labelColor=2B3245"></a>
</p>

<p align="center">
  <a href="#下载与安装">下载与安装</a> · <a href="#设备自检与真机手测">设备自检</a> · <a href="#批量下载与队列管理">批量下载与队列管理</a> · <a href="#动态封面与导出规则">动态封面与导出规则</a> · <a href="#设置与状态">设置与状态</a> · <a href="#下载与导出">下载与导出</a> · <a href="#本地播放与系统控制">本地播放</a> · <a href="#功能">功能</a> · <a href="android/README.md">开发文档</a> · <a href="https://github.com/Andrew05213/applemusic-downloader-native">Windows 版</a> · <a href="https://github.com/Andrew05213/applemusic-downloader-android/issues">问题反馈</a>
</p>

## 下载与安装

当前为 **0.3.0-alpha.2 开发预览版**，支持 Android 8.0 及以上系统，尚未发布正式安装包。正式版本将在 [GitHub Releases](https://github.com/Andrew05213/applemusic-downloader-android/releases) 提供。

| 版本 | 适用场景 | 获取方式 |
| --- | --- | --- |
| 开发预览版 | 浏览、试听、导入本地音乐和管理音频文件 | 见 [Android 客户端文档](android/README.md) |
| 离线测试版 | 体验设备自检、诊断导出、M3U 批量下载、音频转换和后台播放 | [GitHub Actions](https://github.com/Andrew05213/applemusic-downloader-android/actions/workflows/android-stability.yml) 中的 `offline-fixture` |

Actions 中的测试包仅保留 1 天。离线测试包中的 `app.apk` 是测试应用，`tests.apk` 是自动化测试组件，`SHA256SUMS` 用于核对文件。测试包使用独立包名，不包含 Apple 专有库。支持 ARM64 和 x86_64，安装后可直接体验本地播放和设备自检。

## 界面与快速上手

以下截图来自 [M11 的 Android 15 模拟器验收](https://github.com/Andrew05213/applemusic-downloader-android/actions/runs/52970731403)，使用离线测试版、合成音频和本地测试视频。点击图片可查看原图。

### 设备自检与真机手测

<p align="center">
  <a href="docs/screenshots/device-checks.png"><img src="docs/screenshots/device-checks.png" width="24%" alt="设备自检页显示系统架构、账号状态、网络和文件授权"></a>
  <a href="docs/screenshots/account-clear-confirm.png"><img src="docs/screenshots/account-clear-confirm.png" width="24%" alt="账号未登录时，清除本机记录前需要确认，已下载音乐和队列会保留"></a>
  <a href="docs/screenshots/device-manual.png"><img src="docs/screenshots/device-manual.png" width="24%" alt="真机手测清单中的本地音频、锁屏、耳机和文件导出均为未测"></a>
  <a href="docs/screenshots/device-report.png"><img src="docs/screenshots/device-report.png" width="24%" alt="诊断预览显示设备状态、队列统计和模拟的手测异常，可另存为文本"></a>
</p>

点右上角的齿轮，进入「设置与状态 → 设备自检」。遇到登录、下载或导出问题时，可以先看下面几项。

- **账号与订阅**　首次打开显示「尚未检查账号」。点「Apple Music 账号」查看本机组件和登录状态。即使有本机记录，也可能尚未登录。订阅状态单独显示，离线测试版不提供真实账号登录。
- **下载与文件**　自检会在应用目录写入、回读并删除一个临时文件。导出目录和 M3U 音源库只检查已保存的授权。如果文件已移动或权限失效，请回到「下载」重新选择。
- **真机手测**　在手机上实际测试播放、锁屏、耳机按键、导出和重启恢复，再逐项标记「通过」或「异常」。结果保存在本机，更新安装包后需重新记录。
- **导出诊断**　点自检页底部的「导出诊断」，预览后选择「另存为文本」。报告包含账号状态和手测结果，不含账号标识、链接、路径或令牌，也不会自动上传。[查看完整检查项](android/README.md#设备自检与真机手测)

图中「本地音频 异常」由测试脚本写入，用于验证手测记录能否在重启后保留并随报告导出。

### 批量下载与队列管理

<p align="center">
  <a href="docs/screenshots/batch-album.png"><img src="docs/screenshots/batch-album.png" width="24%" alt="选择专辑或歌单，导入 M3U 或粘贴音频直链"></a>
  <a href="docs/screenshots/batch-paused.png"><img src="docs/screenshots/batch-paused.png" width="24%" alt="从 Morning 的三首歌中选中第 1、3 首，勾选跳过已下载和加入后暂停"></a>
  <a href="docs/screenshots/batch-restored.png"><img src="docs/screenshots/batch-restored.png" width="24%" alt="重启后 Dawn 和 Forest 仍处于暂停状态，保留原序号 1 和 3"></a>
  <a href="docs/screenshots/batch-menu.png"><img src="docs/screenshots/batch-menu.png" width="24%" alt="管理批次菜单，可暂停、继续、重试失败项、优先下载或移除任务"></a>
</p>

1. **导入清单**　在「下载 → 批量下载」选择专辑或歌单，导入 UTF-8 M3U 文件（最多 2 MiB），也可以每行粘贴一条有权保存的 HTTPS 整曲直链，点「预览曲目」。
2. **选择曲目**　核对名称和曲序，取消勾选不需要的歌曲。默认跳过已下载的相同链接。想稍后再开始，可勾选「加入后暂停」。图中只选了第 1、3 首，重启后仍保留原序号和暂停状态。
3. **管理任务**　点「管理批次」只处理这张专辑或歌单，点「管理队列」处理全部未完成任务。两处都能暂停、继续、重试失败项或移除任务。给某个批次选「优先下载」时，正在传输的歌曲会继续下载。移除任务会保留已下载的文件。

**从分享链接下载全部**　首次使用时，在「下载 → 音源库」关联一份含有权保存的 HTTPS 整曲直链的 M3U 清单。以后粘贴 Apple Music 专辑或公开歌单链接，或从 Android 分享菜单选择「AMDL 音乐」，点「下载全部」即可按目录顺序匹配并入队。也可以在搜索结果中直接点「下载全部」，或用「批量下载」手动选曲。

分享链接提供曲目目录，音频来自关联的清单。公开歌单需要配置开发者令牌服务。缺曲或匹配不唯一时，应用会提示核对并保留原队列。[查看音源库格式与示例](android/README.md#分享链接一键下载)

<details>
<summary>查看音源库关联、专辑和歌单分享界面</summary>

<p align="center">
  <a href="docs/screenshots/share-library.png"><img src="docs/screenshots/share-library.png" width="24%" alt="首次关联音源库时的 M3U 格式说明和选择清单按钮"></a>
  <a href="docs/screenshots/share-linked.png"><img src="docs/screenshots/share-linked.png" width="24%" alt="已关联音源库的专辑分享链接，可查看曲目或下载全部"></a>
  <a href="docs/screenshots/share-playlist.png"><img src="docs/screenshots/share-playlist.png" width="24%" alt="下载页识别 Apple Music 公开歌单链接"></a>
  <a href="docs/screenshots/share-settings.png"><img src="docs/screenshots/share-settings.png" width="24%" alt="已关联的音源库可更换清单或解除关联"></a>
</p>

</details>

### 动态封面与导出规则

<p align="center">
  <a href="docs/screenshots/motion-playing.png"><img src="docs/screenshots/motion-playing.png" width="24%" alt="播放页显示动态封面，右上角可单独暂停视频"></a>
  <a href="docs/screenshots/motion-menu.png"><img src="docs/screenshots/motion-menu.png" width="24%" alt="动态封面菜单，可选择本地 MP4 或移除已导入的封面"></a>
  <a href="docs/screenshots/folder-preview.png"><img src="docs/screenshots/folder-preview.png" width="24%" alt="文件夹名称模板使用艺人字段，下方预览子文件夹和文件名"></a>
  <a href="docs/screenshots/conflicts.png"><img src="docs/screenshots/conflicts.png" width="24%" alt="已有文件菜单中的自动编号、跳过、覆盖和报告冲突四种策略"></a>
</p>

**为歌曲设置动态封面**　点播放页星标旁的动态封面按钮，选择本地 MP4（最长 60 秒、最大 24 MiB）。视频静音循环，点右上角的圆形按钮可单独暂停或恢复，音乐继续播放。在「设置 → 外观与交互」中可关闭自动播放。离线测试版仅支持本地视频。[查看在线封面条件](android/README.md#动态封面)

**按专辑整理导出文件**　在「下载偏好 → 音质与保存」中选择并授权保存目录，再进入「文件夹与重名」。例如，文件夹模板填 `{artist} - {album}`，文件名模板填 `{tracknum:02d}. {title}`，选择 FLAC 后可得到 `示例艺人 - 夏日来信/03. 夏至.flac`。文件夹模板留空时，文件直接放在所选目录。

| 遇到同名文件 | 导出结果 |
| --- | --- |
| 自动编号（默认） | 保留两份，新文件名追加 ` (2)`、` (3)` 等序号 |
| 跳过 | 保留原文件，在「已下载」中标记为已跳过 |
| 覆盖 | 写入并校验临时文件后替换同名音频。目录不支持安全替换时停止导出 |
| 报告冲突 | 保留原文件并显示冲突提示，可调整设置后重新导出 |

文件夹模板与重名策略只作用于导出到已授权目录的副本。修改设置不会移动以往导出的文件。[查看可用字段和覆盖失败后的恢复方法](android/README.md#文件夹与重名)

### 设置与状态

<p align="center">
  <a href="docs/screenshots/settings.png"><img src="docs/screenshots/settings.png" width="24%" alt="浅色设置页，分组显示账号、浏览地区、下载与外观选项"></a>
  <a href="docs/screenshots/settings-dark.png"><img src="docs/screenshots/settings-dark.png" width="24%" alt="深色设置页，可切换外观、动态封面自动播放和底栏滚动行为"></a>
  <a href="docs/screenshots/lyrics-settings.png"><img src="docs/screenshots/lyrics-settings.png" width="24%" alt="大号歌词、宽松行距与模糊效果预览，下方显示封面缓存用量和上限"></a>
  <a href="docs/screenshots/about.png"><img src="docs/screenshots/about.png" width="24%" alt="关于页显示应用版本、检查更新、反馈问题和导出诊断入口"></a>
</p>

点任一主页面右上角的齿轮进入「设置与状态」。关闭后回到原来的列表位置。想快速回到顶部，再点一次当前底栏标签即可。

- **设备自检**　查看系统架构、网络、省电模式和后台限制，核对账号、存储和队列状态。[查看自检步骤](#设备自检与真机手测)
- **账号与下载**　查看账号状态、切换浏览地区或调整下载偏好。并行数、音质、文件名模板和保存目录与下载页共用。截图中的离线测试版不支持登录。
- **外观与歌词**　可跟随系统或指定浅色、深色，也可关闭「滚动时收起底栏」。调整字号和行距时可直接预览效果，Android 12 及以上还可模糊远处歌词。
- **本机数据**　封面缓存上限可选自动、64、256 或 512 MiB，修改后下次冷启动生效。清理封面缓存或最近播放会保留音乐文件和收藏。
- **关于**　手动检查正式版更新、打开发布页、预览并导出诊断信息，或点群号复制到剪贴板。

<details>
<summary>查看横屏双栏设置</summary>

<p align="center">
  <a href="docs/screenshots/settings-wide.png"><img src="docs/screenshots/settings-wide.png" width="100%" alt="横屏设置页，左侧切换设置与关于，右侧管理账号、下载和外观"></a>
</p>
</details>

### 下载与导出

<p align="center">
  <a href="docs/screenshots/downloads.png"><img src="docs/screenshots/downloads.png" width="24%" alt="下载任务页，显示可用空间、并行数、保存目录和链接输入框"></a>
  <a href="docs/screenshots/quality.png"><img src="docs/screenshots/quality.png" width="24%" alt="默认音质菜单中的原格式、ALAC、FLAC、MP3 和 AAC-LC"></a>
  <a href="docs/screenshots/preferences.png"><img src="docs/screenshots/preferences.png" width="24%" alt="下载偏好中的 FLAC 输出、文件名预览和自定义文件夹"></a>
  <a href="docs/screenshots/queue-dark.png"><img src="docs/screenshots/queue-dark.png" width="24%" alt="深色模式下模拟的 HTTP 404 失败任务及重试、移除按钮"></a>
</p>

1. 从「设置」或「下载」打开「下载偏好」。默认保留原格式，也可选择 ALAC、FLAC、MP3 320 kbps 或 AAC-LC 256 kbps。ALAC 和 FLAC 需要受支持的 16 或 24 位无损音源。
2. 点字段按钮组合文件名，或直接输入模板。扩展名自动添加。点「恢复默认」会重置当前草稿，保存后生效。
3. 点「选择文件夹」，在系统选择器中授权，按需调整[文件夹与重名规则](#动态封面与导出规则)，再点「保存设置」。新完成的直链任务会自动另存到该目录。未选目录时，文件保留在应用内，可在「已下载」中点「导出文件」选择位置。
4. 回到「下载」，粘贴一条有权保存的 HTTPS 音频直链，点「加入队列」。粘贴多条链接时，会先进入[批量下载](#批量下载与队列管理)确认曲目。右上角的「并行」可选 1–8 路，默认 3 路。图中的 HTTP 404 是模拟失败示例，遇到失效链接可移除任务后添加新链接。

### 本地播放与系统控制

<p align="center">
  <a href="docs/screenshots/library.png"><img src="docs/screenshots/library.png" width="24%" alt="资料库中的导入音乐按钮、本地曲目和收藏"></a>
  <a href="docs/screenshots/playing.png"><img src="docs/screenshots/playing.png" width="24%" alt="播放页的曲目信息、进度条和队列入口"></a>
  <a href="docs/screenshots/notification.png"><img src="docs/screenshots/notification.png" width="24%" alt="下拉通知栏中的媒体卡片"></a>
  <a href="docs/screenshots/lockscreen.png"><img src="docs/screenshots/lockscreen.png" width="24%" alt="锁屏时的歌曲信息和播放控制"></a>
</p>

1. 打开「资料库 → 导入音乐」，用系统文件选择器选取音频。点一首歌进入播放页，拖动进度条定位，点星标收藏，点「播放队列」切歌。
2. 点「歌词 → 选择 LRC 歌词」，选取 UTF-8 编码的 LRC 文件。普通歌词按行同步，带字词时间戳的歌词会逐字高亮。宽屏横向布局中，播放控件与歌词并排显示。
3. 返回桌面或锁屏后，音乐会继续播放。可在通知栏、锁屏或耳机上暂停、继续和切歌。点击媒体卡片返回应用，点底栏封面展开播放页。

<details>
<summary>查看横屏双栏播放器</summary>

<p align="center">
  <a href="docs/screenshots/landscape.png"><img src="docs/screenshots/landscape.png" width="100%" alt="横屏播放器左侧显示曲目信息、进度和音量，右侧可选择 LRC 歌词"></a>
</p>
</details>

## 功能

- **浏览与搜索**　在「主页」或「新发现」切换地区，在「搜索」按歌曲、专辑、艺人或歌单分类查找，也可粘贴 Apple Music 单曲、专辑或歌单链接。
- **试听**　点标有「试听」的曲目播放官方片段。试听不会自动连播下一段，也不会保存为音频文件。
- **资料库**　管理本地曲目、收藏和最近播放。只有实际开始播放的歌曲才会记入历史。
- **批量下载**　支持从 M3U、专辑和歌单选曲。音频缺少专辑名或曲号时，导出模板可用批次名和原曲序补齐。[查看操作步骤](#批量下载与队列管理)
- **下载队列**　最多保留 500 个未完成任务，单文件最大 512 MiB。支持去重、查看速度、暂停、继续和失败重试。在「并行」菜单可选仅 Wi-Fi 和下载通知。服务器支持分段读取且文件版本一致时，暂停后可断点续传。应用进程结束后，下次打开会恢复队列，已暂停和失败的任务等待手动处理。
- **分享链接**　在下载页粘贴 Apple Music 单曲、专辑或歌单链接，点「查看曲目」进入公开目录浏览和试听。关联音源库后，专辑和公开歌单可点「下载全部」。
- **音质与存储**　设置变更适用于新完成的直链任务和手动导出。应用内保留原件和最近一次成功转换的版本，删除曲目不会删除已导出的副本。卸载前请先导出需要保留的音乐。[查看格式和模板字段](android/README.md#下载偏好)
- **标签与封面**　在已下载曲目下方匹配或编辑标签，保存高清封面。转换时写入副本，选择原格式时保留原件。
- **歌词**　支持本地或授权 HTTPS 来源的 LRC 和 TTML。在播放页调整时间、导出原文或带时间戳的 LRC。
- **在线播放**　在下载页粘贴允许播放和缓存的 HTTPS 音频直链，点「在线播放」。播放队列可调整顺序、切换循环模式和设置睡眠定时。
- **下载历史与文件**　点击下载页的历史图标，按批次、专辑或艺人找歌。支持分享文件，Android 10 及以上可以将副本添加至系统音乐库。[使用说明与限制](android/README.md#下载播放与文件管理)
- **后台播放**　支持通知栏、锁屏和耳机按键控制。耳机或蓝牙音频设备断开时，播放器会按系统的音频输出变化提醒暂停。
- **设置与状态**　主题、歌词样式和底栏偏好保存在本机。升级时会沿用之前选定的浅色或深色。[查看设置说明](android/README.md#设置与状态)

## 参与开发

Android 客户端使用 Kotlin、Jetpack Compose 和 Media3，音频转换由 FFmpegKit Audio 在设备上完成。离线验收使用 JDK 17、Gradle 8.9、Android SDK 35、NDK 27.2.12479018、CMake 3.22.1 和 Python 3。进入 `android` 目录后执行以下命令。

```sh
python3 -m unittest -v test_fetch_auth
python3 fetch-auth.py
gradle -Pm3Fixture=true :mobile:assembleDebug :mobile:assembleDebugAndroidTest
```

[模拟器验收](.github/workflows/android-stability.yml)在 Android 14 和 15 上检查账号状态变化、文件授权、手测记录持久化和诊断报告导出，也会验证 M3U 选曲、队列恢复、动态封面、音频导出、通知栏与锁屏控制。[单元测试](.github/workflows/android-account.yml)覆盖诊断信息脱敏、账号状态、清单解析、歌单分页、模板校验、封面来源、设置迁移和下载规则。真实账号、在线动态封面、实体耳机、厂商锁屏和 ARM64 真机仍需单独验证。

欢迎通过 [GitHub Issues](https://github.com/Andrew05213/applemusic-downloader-android/issues) 反馈问题，加入交流 QQ 群（**1131277036**）讨论，或提交 Pull Request。反馈时请附应用版本、机型、Android 版本和复现步骤。请勿上传密码、验证码、令牌、会话文件或私人音乐。

## 项目文档

- [Android 客户端与构建说明](android/README.md)
- [早期移植设计与实验记录](reports/design.md)
- [第三方来源与授权](NOTICE)

## 许可证

本项目的原创代码和修改采用 [Apache License 2.0](LICENSE)。第三方组件保留各自的版权和许可证声明。

## 第三方说明

本项目与 Apple 无隶属关系，不分发 Apple 专有二进制文件。请只访问和保存你有权使用的内容。目录和试听的可用性因地区而异。
