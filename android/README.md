# Android 客户端

`mobile` 是可独立安装的 Android 8.0+ 调试客户端（包名 `dev.amdl.mobile.preview`）。使用系统文件选择器，不需要 Root、Termux、Windows 或全盘文件权限。它不是 Windows 版的整曲下载引擎。

## 使用

- **主页 / 新发现**：使用 Apple 的公开地区榜单，点击右上角切换地区。最近播放只记录本机实际开始播放的歌曲。
- **搜索**：输入歌曲或艺人并提交，也可粘贴 `music.apple.com` 单曲、专辑分享链接。链接使用其中的地区和歌曲 ID。公开接口可能没有对应地区的搜索结果、曲目表或试听地址，不会自动切区。歌单链接暂不支持。
- **试听**：点标有「试听」的歌曲播放官方片段；「仅目录」可跳转到 Apple Music。片段不自动连播、不保存为音频文件。没有接入订阅整曲播放。
- **资料库 → Apple Music 账号**：M3 已集成 Wrapper 的原生验证交互层和只读资料库客户端。普通预览包不包含真实账号引擎，不会要求你输入凭据，不能登录或同步真实资料库。详见下文。
- **资料库**：通过「导入音乐」选取自己的音频文件，允许应用继续读取。移动原文件或撤回授权后需重新导入。移出资料库不删除原文件。最多导入 100 首，收藏 300 首，最近播放保留 50 首。
- **播放**：底栏打开播放页，可拖动、切歌、打开队列和收藏。播放时长来自媒体。应用退到后台会暂停。选择本地曲目后可以在歌词页关联 UTF-8 LRC（最大 256 KiB、2,000 行），普通歌词按行同步，增强时间戳按字词同步。
- **下载**：手动输入自己有权保存的 HTTPS 音频直链，一次一个，单文件最大 512 MiB。不接受 Apple Music 试听、网页及跳转链接。失败后可重新发起，进程退出后不会自动重试。仅完成的文件保存在应用私有目录；如需长期保留，请先导出，卸载应用会删除应用内文件和记录。

## 构建与测试

使用 JDK 17、Gradle 8.9、Android SDK 35、NDK 27.2.12479018 和 CMake 3.22.1，在 android 目录运行：

```sh
python3 fetch-auth.py
gradle :mobile:testDebugUnitTest :mobile:assembleDebug :mobile:assembleDebugAndroidTest
gradle :mobile:connectedDebugAndroidTest
```

Actions 的 AMDL-M3 附件包含应用、仪器测试包和 SHA256SUMS。普通试用只安装 AMDL-M3.apk，不要安装 AMDL-tests.apk。不同 CI 环境可能使用不同的调试签名，覆盖安装前先导出应用内音频。验证用的模拟器脚本仅用于可重置的测试设备，会调整字号、分辨率和方向。

## M3 账号组件

- `fetch-auth.py` 从 [Wrapper work 的固定提交](https://github.com/Andrew05213/wrapper/tree/ce4f10cbd1f9c926b8dd9b8a1719be1c8e182a88) 获取认证交互源码和许可证，逐个验证 SHA-256。Gradle clean 后应重新运行。交互层负责请求、输入校验和取消，并非发起认证的 SDK。
- 账号组件需要提供 [provider.h](mobile/src/main/cpp/provider.h) 的实现，使用同一份交互运行时，在应用私有目录管理授权会话。构建时可用 `-PamdlAccountProvider=/绝对路径/provider.cpp` 链接，不在手机上运行命令行、开放端口或加载外部插件。登录只接受当前请求的回答；恢复不弹窗；退出应清除会话。不得记录凭据、令牌或响应正文。
- 授权后先核对账号地区，再按需读取歌单、歌曲和歌单曲目。只有账号组件明确提供订阅权益时才显示有效或无效；地区、资料库可读性和网络失败均不作为订阅依据。
- `-Pm3Fixture=true` 仅用于独立的 `dev.amdl.mobile.fixture` 测试包。模拟器使用合成挑战及离线 HTTP 响应；没有真实 Apple 登录、订阅或资料库访问，也不会保存测试会话。

## M0 环境探针

`app` 是单独的离线探针，验证标准应用 UID 下的 JNI 加载和私有文件读写。PASS 不代表 Apple 认证或整曲引擎可用。需 NDK 27.2.12479018、CMake 3.22.1：

```sh
gradle :app:assembleDebug
bash smoke.sh app/build/outputs/apk/debug/app-debug.apk
```

模拟器不能替代 ARM64 真机验证。
