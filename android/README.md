# Android 客户端

`mobile` 是可独立安装的 Android 8.0+ 调试客户端（包名 `dev.amdl.mobile.preview`）。使用系统文件选择器，不需要 Root、Termux、Windows 或全盘文件权限。

当前分支在原有公开目录、试听、本地资料库和直链下载之外，接入了 Wrapper Lite 引擎：通过 Wrapper 自己的 Apple ID + 密码 + 双重验证流程登录，并在引擎可用时把 Apple Music 单曲下载到应用私有目录后播放。

## 使用

- **主页 / 新发现**：使用 Apple 的公开地区榜单，点击右上角切换地区。最近播放只记录本机实际开始播放的歌曲。
- **搜索**：输入歌曲或艺人并提交，也可粘贴 `music.apple.com` 单曲、专辑分享链接。链接使用其中的地区和歌曲 ID。公开接口可能没有对应地区的搜索结果、曲目表或试听地址，不会自动切区。歌单链接暂不支持。
- **试听**：点标有「试听」的歌曲播放官方片段；「仅目录」可跳转到 Apple Music。片段不自动连播、不保存为音频文件。
- **资料库 → Apple Music 账号**：默认界面走 Wrapper Lite 内置的 Apple ID 登录流程，凭据通过 Wrapper 的 AuthInteraction v1 在受保护弹窗中提交，支持密码、验证码、取消和超时；成功后加载云端歌单与歌曲。账号会话与令牌缓存保存在应用私有 `noBackupFilesDir/wrapper-lite`，不进入日志、Intent 或备份。
- **整曲下载**：当 Wrapper Lite 引擎可用且账号已登录时，Apple Music 列表中的歌曲会显示整曲下载按钮；也可在「下载」页查看进度和错误。下载由 Go 桥接复用 Wrapper Lite 的 `/m3u8` 与 `/native/decrypt`，完成后保存到应用私有目录，并加入现有本地音乐列表。整曲在下载完成后播放，不做边下边播流式播放。
- **资料库**：通过「导入音乐」选取自己的音频文件，允许应用继续读取。移动原文件或撤回授权后需重新导入。移出资料库不删除原文件。最多导入 100 首，收藏 300 首，最近播放保留 50 首。
- **播放**：底栏打开播放页，可拖动、切歌、打开队列和收藏。播放时长来自媒体。返回桌面或锁屏后继续播放，通知栏、锁屏和耳机按键共用同一媒体会话。选择本地曲目后可以在歌词页关联 UTF-8 LRC（最大 256 KiB、2,000 行），普通歌词按行同步，增强时间戳按字词同步。下载的整曲与本地音频共用同一播放器。
- **直链下载**：输入有权保存的 HTTPS 音频直链，点「加入队列」，单文件最大 512 MiB。不接受 Apple Music 试听、网页及跳转链接。

## 设计与功能对照

功能以 [Native](https://github.com/Andrew05213/applemusic-downloader-native) 的使用流程为对照，界面参考 [AM++](https://github.com/Zennmn/AM-plus-plus) 的悬浮底栏、沉浸式封面、圆角分组和横屏双栏，使用 Jetpack Compose 实现。音量滑块只调节应用播放音量。

当前并行队列适用于 HTTPS 音频直链。分享链接用于打开公开目录，专辑、歌单批量任务尚未接入该队列。

## 设置与状态

在任一主页面顶部点齿轮进入。手机底部可切换「设置」和「关于」，横屏宽度达到 620 dp 时切换到侧栏。点关闭返回原页面，再点当前底栏标签可回到列表顶部。

- **账号与浏览**　进入账号页可查看订阅和云端资料库。浏览地区与首页、搜索共用，修改后刷新榜单和当前搜索，保留账号地区。
- **下载与存储**　与下载页共用音质、模板、目录和 1–8 路并行数。点已下载行进入任务列表。下载偏好中的「恢复默认」只修改草稿，保存后才生效。
- **外观与交互**　首次使用跟随系统，升级时保留原来的深浅色选择。太阳或月亮快捷键会切换成固定主题。可以关闭滚动时收起底栏。
- **歌词**　更改字号、行距和远处歌词模糊效果后，可在示例中预览。模糊需要 Android 12 及以上。设置仅影响本机显示。
- **本机数据**　封面磁盘缓存上限支持自动、64、256 或 512 MiB，修改后下次冷启动生效。封面缓存和最近播放分别清理，均需确认。清理不会删除下载、导入的音乐和收藏。
- **关于**　点「检查更新」才会请求此 Android 仓库的 GitHub 正式版信息。可打开发布页手动下载、反馈问题或复制 QQ 群号。应用不自动安装更新。点「导出诊断」可预览简短的设备与队列状态，再用系统选择器保存为文本，内容不含账号标识、路径和曲目信息。

[设置测试](mobile/src/test/java/dev/amdl/mobile/SettingsTest.kt)离线验证旧主题迁移、显示默认值、版本比较和更新失败处理。[模拟器验收](stability.py)覆盖账号往返、下载设置共用、歌词调整、离线提示、重启保留、横屏导航和清空播放历史。

## 下载偏好

在「设置 → 下载偏好」或「下载 → 下载偏好」中设置，点「保存设置」确认。新完成的直链任务和手动导出使用当时的设置。修改设置不会批量改名、移动或重新转换旧文件。

| 输出 | 行为 |
| --- | --- |
| 原格式（默认） | 直接复制音频 |
| ALAC / FLAC | 接受受支持的 16 或 24 位整数无损音源，检查采样率、位深和声道数。拒绝将有损音源标成无损 |
| MP3 / AAC-LC | 双声道 MP3 320 kbps 或 AAC-LC 目标 256 kbps，48 kHz 输入保留采样率，其余转为 44.1 kHz。转码不会提升原始音质 |

- **命名**　默认 `{artist} - {title}`。可选 `{album}`、`{album_artist}`、`{composer}`、`{genre}`、`{disk}`、`{tracknum}`、`{year}`、`{codec}`，曲序可写成 `{tracknum:02d}`。缺失标签留空，扩展名自动添加。模板限 256 个 UTF-8 字节，不填路径。示例使用演示数据。
- **位置**　默认保留在应用内，点「导出文件」时选择位置。选定系统文件夹并保存后，自动为新完成的直链任务另存副本。重名时追加 ` (2)`、` (3)` 等序号。权限失效时，重新授权再手动导出。选择「改为应用内」并保存可解除目录绑定。
- **空间**　应用内保留播放原件和最近一次成功转换的版本。删除曲目会清掉两者，已导出到应用外的文件不受影响。设备空间不足或格式不兼容时保留原件，并在曲目下显示错误。转换器串行运行，退出进程时中断的转换可手动重新导出。
- **实现**　使用 [FFmpegKit Audio](https://github.com/ffmpegkit-maintained/ffmpeg) 的本地音频编码器。文件夹使用 Android Storage Access Framework 的持久授权，无需全盘权限。[音频验收](mobile/src/androidTest/java/dev/amdl/mobile/AudioOutputTest.kt)使用合成波形验证编解码、命名、目录持久化和同名处理。

## M6 直链下载管理

- **排队与取消**　每行粘贴一条有权保存的 HTTPS 音频直链。队列最多保留 50 个未完成任务（含失败、暂停任务），自动跳过重复链接。点右上角「并行」可选 1–8 路，默认 3 路，修改后自动保存。降低并行数不会中断正在下载的文件，后续按新上限启动。各任务独立显示速度和进度。
- **暂停与继续**　点暂停可释放下载位置，其他任务继续。点「继续」会将暂停的文件放到队尾重新下载。暂停状态在重启后保留。点取消或移除会从队列中删除该任务。
- **分享链接**　粘贴 Apple Music 单曲或专辑链接时，点「查看曲目」可前往搜索页查看公开目录与试听。分享链接不会当作音频直链保存。
- **失败重试**　网络中断或 HTTP 408、500、502、503、504 时，分别等待 2 秒和 5 秒再试，最多自动重试两次。格式错误、空间不足和常见的访问权限错误直接提示原因。点「重试」可将失败任务放到队尾。链接过期时，请移除任务后添加新链接。
- **退出与恢复**　队列在应用进程内运行。系统结束进程后，下次打开应用会从头下载未完成的文件。已失败的任务等待手动处理。暂不支持断点续传，也不保证应用进程退出后继续传输。
- **隐私与存储**　未完成的直链可能含有临时参数，队列使用 Android Keystore 管理的密钥加密，存放在应用私有的非备份目录。成功、取消或移除后清除对应记录。下载页显示已下载音频的大小和可用空间，下载时预留 8 MiB。删除前需要确认，已导出的副本不受影响。
- **离线验收**　GitHub Actions 使用 OkHttp 拦截器模拟网络响应，并用合成 WAV 验证队列、重试、取消、加密保存和文件发布。随后在 Android 14、15 模拟器上强制停止并重新打开应用，检查失败任务恢复、残留临时文件清理、并行数保存、深浅色界面以及横屏播放器。

## M5 后台播放与离线验收

`PlaybackService` 在应用进程内持有 Media3 媒体会话、播放器和资料库。界面重新创建时连接现有服务，播放历史由实际开始播放的曲目更新。系统接管媒体通知和锁屏控件，耳机媒体键与界面共享同一播放进度。停止应用进程会结束播放。

[系统播放测试](mobile/src/androidTest/java/dev/amdl/mobile/PlaybackTest.kt)使用静音 WAV，从前台通知取得系统媒体控制器，验证播放、暂停、拖动、切歌、耳机按键和页面重建。[模拟器验收脚本](stability.py)仅在 GitHub 托管的一次性模拟器中使用独立包名 `dev.amdl.mobile.fixture`，检查实际通知栏、锁屏和返回前台后的状态。结果保存在 `stability-api-34` 和 `stability-api-35` 两组附件中。

## Wrapper Lite 引擎边界

- `WrapperLiteService` 运行在独立的 `:engine` 进程，避免 Apple 原生库崩溃拖垮 Compose UI 进程。UI 进程只通过 `Messenger` IPC 调用登录、启动、下载与取消，不直接加载 `libamdl_lite.so`。
- 原生库由 `scripts/build_wrapper_lite.sh` 从固定 Wrapper 提交（`14a3f7b`，ARM64 适配文件来自 `a557c75`）与 NDK 27.2.12479018 构建；Go 桥接从固定 Native 提交（`0bd54fbb`）的 `utils/runv2` 构建。脚本会逐个核对下载源码的 SHA-256。
- 本机引擎只监听 `127.0.0.1` 的临时端口，所有服务端路由（包括 `/status`）都要求进程内随机生成的 `X-AMDL-Capability` 请求头；该能力值不落盘、不写日志，也不传给 Go 桥接以外的组件。
- `libamdl_lite.so` 需要运行时可解析的 Apple 专有动态库（如 `libCoreFP.so`、`libCoreADI.so`、`libstoreservicescore.so` 等）。**这些库不随本仓库或 CI APK 分发**。仓库只提供构建管线、补丁和 ABI/协议适配；使用者必须从自己合法拥有的设备或安装包中取得，并自行承担授权与合规责任。
- 本地个人构建可把合法取得的 arm64 Apple 库目录通过 `WRAPPER_APPLE_LIBS_DIR=/path/to/amlibs-apple bash scripts/build_wrapper_lite.sh` 传给脚本（支持扁平目录或 `arm64-v8a/` 子目录）；脚本会把它们与引擎一起放进本地 APK，且该目录中的 `libc++_shared.so` 会覆盖 NDK 版本。优先使用与 Apple 库同代的 NDK r23b 运行库，NDK 27 编译产物在真机上的 C++ ABI 仍需实测确认。
- 默认 CI 构建只验证 `libamdl_lite.so`、`libamdl_bridge.so` 能编译、打包并通过静态/单元测试。没有上述 Apple 库时，`:engine` 进程无法加载引擎，界面会明确显示不可用，公开目录、试听和本地音乐仍可使用。
- ARM64 真机上的真实 Apple 账号登录、双重验证、FairPlay `decryptContext` 块解密、整曲下载与播放尚未由 CI 验收；CI 不使用真实账号或商业媒体。部分账号要求「账户恢复」或未支持的协议对话框时，Wrapper 会按不支持处理并结束本次登录。

## 构建与测试

需要 JDK 17、Gradle 8.9、Android SDK 35、NDK 27.2.12479018、CMake 3.25+（引擎独立构建）、Go 1.25.0 和 Python 3。在 `android` 目录执行：

```sh
python3 fetch-auth.py
bash scripts/build_wrapper_lite.sh
(cd bridge && go test ./...)
gradle :mobile:testDebugUnitTest :mobile:assembleDebug :mobile:assembleDebugAndroidTest
gradle :mobile:connectedDebugAndroidTest
```

`build_wrapper_lite.sh` 会把 `libamdl_lite.so`、`libamdl_bridge.so` 和 `libc++_shared.so` 输出到 `mobile/build/wrapper-lite/jniLibs/{arm64-v8a,x86_64}/`；CMake 首次运行会从公开仓库拉取固定版本的 cJSON 与 Dobby，并从 GitHub 下载固定提交的 Wrapper Lite / Native Go 源码。目标是 Linux 或 macOS 构建机；Windows 开发可使用 WSL/Git Bash 或交由 GitHub Actions 构建。

Actions 的 `AMDL-M3` 附件仍沿用现有命名，包含应用、仪器测试包和 SHA256SUMS。普通安装请使用 `AMDL-M3.apk`。注意 CI 产物不含 Apple 专有库，整曲 Wrapper 功能需要自行准备合法运行时；没有该运行时属于预期降级状态。

## 保留的 M3 账号组件（可选/回归）

仓库仍保留上一阶段的 MusicKit AccountProvider 源码、`fetch-auth.py` 和 `AccountTest`，用于兼容已有授权构建与离线契约回归；当前 `MusicActivity` 已改用 `LiteAccountModel`。其约束如下：

- `fetch-auth.py` 从 [Wrapper work 固定提交](https://github.com/Andrew05213/wrapper/tree/14a3f7b9845e78e3ff46f73f05c2630be0333f60) 获取账号组件、认证交互源码和许可证并校验 SHA-256。
- 可选 MusicKit 构建仍需从 Apple 取得已授权认证 AAR 和可信令牌服务，通过 `-PmusicKitAuthAar=...`、`-PmusicKitTokenUrl=...` 传入；这些不属于 Wrapper Lite 登录路径，也不进入普通 CI APK。
- 该路径只读取云端资料库并显示订阅状态确认结果，不提供整曲解密；旧限制与测试说明继续以 `AccountModel`、`WrapperNative` 与 `AccountTest` 源码为准。

## M0 环境探针

`app` 是单独的离线探针，验证标准应用 UID 下的 JNI 加载和私有文件读写。PASS 不代表 Apple 认证或整曲引擎可用。需 NDK 27.2.12479018、CMake 3.22.1：

```sh
gradle :app:assembleDebug
bash smoke.sh app/build/outputs/apk/debug/app-debug.apk
```

模拟器不能替代 ARM64 真机验证。
