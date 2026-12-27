# Android 客户端

`mobile` 是可独立安装的 Android 8.0+ 调试客户端（包名 `dev.amdl.mobile.preview`）。使用系统文件选择器，不需要 Root、Termux、Windows 或全盘文件权限。它不是 Windows 版的整曲下载引擎。

## 使用

- **主页 / 新发现**：使用 Apple 的公开地区榜单，点击右上角切换地区。最近播放只记录本机实际开始播放的歌曲。
- **搜索**：输入歌曲或艺人并提交，也可粘贴 `music.apple.com` 单曲、专辑分享链接。链接使用其中的地区和歌曲 ID。公开接口可能没有对应地区的搜索结果、曲目表或试听地址，不会自动切区。歌单链接暂不支持。
- **试听**：点标有「试听」的歌曲播放官方片段；「仅目录」可跳转到 Apple Music。片段不自动连播、不保存为音频文件。没有接入订阅整曲播放。
- **资料库 → Apple Music 账号**：M3 已集成 Wrapper Android Account Provider。普通预览包没有配置 MusicKit 认证 SDK 和令牌签发服务，不能发起真实登录。配置完成后由 Apple 界面完成认证，本应用不要求输入 Apple 密码或验证码。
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

- `fetch-auth.py` 从 [Wrapper work 固定提交](https://github.com/Andrew05213/wrapper/tree/14a3f7b9845e78e3ff46f73f05c2630be0333f60/android-account) 获取账号组件、认证交互源码和许可证，逐个验证 SHA-256。Gradle clean 后应重新运行。应用只链接一份交互运行时，不启动本地服务。
- 账号授权记录由 Android Keystore 保护，恢复已有会话不弹出认证界面；退出登录只清除本应用的本机会话，不影响其他应用。授权失败或网络异常不主动删除已保存的授权。
- 登录和恢复时由 Wrapper 验证账号，成功后直接加载云端歌单。点「查看账号地区」才单独查询地区代码，结果仅在本次会话内复用。地区查询失败不影响资料库使用。只有账号组件明确提供订阅权益时才显示有效或无效。
- 模拟器分别运行普通包的 Provider 测试（真实 JNI 与 Keystore，合成授权及地区响应）和 `-Pm3Fixture=true` 独立包的多步提示测试。仅在一次性测试设备上运行有存储写入的 Provider 测试；它需要独立的 instrumentation 开关。两者都不验证真实 Apple 登录、订阅或设备兼容性。

### 可选的官方授权构建

从 [Apple MusicKit](https://developer.apple.com/musickit/) 获取已获授权的 Android 认证 AAR。确认 SDK 版本、支持的授权界面和传递依赖。通过本地 Gradle 参数提供 AAR 路径和自有令牌服务的公开 HTTPS 端点，不要把 SDK、私钥或实际令牌提交到仓库。

```sh
python3 fetch-auth.py
gradle :mobile:assembleDebug \
  -PmusicKitAuthAar=/absolute/path/to/authentication.aar \
  -PmusicKitTokenUrl=https://issuer.example.org/music/developer
```

端点不允许包含账号、密码、查询参数或片段。客户端不向它发送用户授权信息，使用 GET，不跟随重定向。服务端应使用自己的 Media ID 与密钥签发开发者令牌，返回 HTTP 200、`Cache-Control: no-store` 和单字段 JSON `{"token":"<developer-token>"}`，正文最多 32 KiB，令牌最多 16 KiB。不要把服务端密钥放入应用。仅配置令牌服务可恢复已有会话，不能发起新授权。订阅权益未配置时显示「订阅状态未确认」。

CI 不包含官方 AAR；必须使用实际获授权版本单独编译适配器、验证依赖及真实账号流程。

## M0 环境探针

`app` 是单独的离线探针，验证标准应用 UID 下的 JNI 加载和私有文件读写。PASS 不代表 Apple 认证或整曲引擎可用。需 NDK 27.2.12479018、CMake 3.22.1：

```sh
gradle :app:assembleDebug
bash smoke.sh app/build/outputs/apk/debug/app-debug.apk
```

模拟器不能替代 ARM64 真机验证。
