# Android M0 · 独立环境探针

这个调试 APK 只检查标准 Android 应用能否加载随包的 JNI 库，在普通应用 UID 下读写自己的文件。它不包含 Lite、Apple 组件、账号、音频或网络权限。**PASS 不代表引擎、登录、播放、下载通过，也不检测手机是否已 Root。**

## 手机测试

1. 在本仓库 Actions 的 Android M0 运行页面下载 AMDL-M0，解压并安装 AMDL-M0.apk。无需电脑、Termux、Root 或存储权限。不同 CI 运行使用不同调试签名，如遇签名冲突仅卸载旧的 AMDL · M0 探针。
2. 断网打开，记录 PASS/FAIL、ABI、页大小、API 级别。ARM64 真机预期 abi=arm64-v8a，uid=app，io=ok。长按文字可复制，不要提供账号或设备序列号。
3. 从系统应用设置强行停止探针，再打开，核对第二次结果。模拟器的 x86_64 结果不能替代这一步。
4. 测完可卸载。没有后台服务，不会访问其他应用数据。

## 从源码验证

在 android 目录使用 JDK 17、Gradle 8.9、Android SDK 35、NDK 27.2.12479018、CMake 3.22.1：

```sh
gradle :app:assembleDebug
bash smoke.sh app/build/outputs/apk/debug/app-debug.apk
```

smoke.sh 只用于单台已授权测试设备或模拟器。它安装调试包，连续两次强停并冷启动，每次先清除旧报告，再通过调试包的 run-as 读取新报告。手机用户直接打开即可，不需要 adb。
