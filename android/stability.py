"""Offline checks. Only for the disposable CI emulator and the fixture package."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import time
import wave
from xml.etree import ElementTree

APP = "dev.amdl.mobile.fixture"
ENGINE = APP + ":engine"
ACTIVITY = APP + "/dev.amdl.mobile.MusicActivity"
CACHE = "no_backup/wrapper-lite/token_cache.json"
TRACK = "files/music/48c655e1-7e7e-49e9-8b29-19fb4b38dc3f"
OUT = Path("evidence")
REPORT = OUT / "results.md"


def adb(*args, timeout=60, check=True):
    return subprocess.run(["adb", "-e", *args], capture_output=True, check=check, timeout=timeout)


def shell(*args, **options):
    return adb("shell", *args, **options).stdout.decode().strip()


def passed(label):
    print("PASS", label)
    with REPORT.open("a") as report:
        report.write(f"- PASS {label}\n")


def pid(name):
    value = shell("pidof", name, check=False)
    if not value.isdecimal() or int(value) <= 1:
        raise RuntimeError(f"Expected one running process for {name}")
    return value


def capture(name):
    png = adb("exec-out", "screencap", "-p").stdout
    if not png.startswith(b"\x89PNG"):
        raise RuntimeError("Invalid screenshot")
    (OUT / f"{name}.png").write_bytes(png)


def wait_for_launcher(tree):
    # On fresh AVDs the launcher can time out while Android is optimizing apps.
    # Only acknowledge this named system dialog, never an ANR for the fixture.
    nodes = [n for n in tree.iter("node") if n.get("package") == "android"]
    if not any(n.get("text", "").replace("’", "'") == "Pixel Launcher isn't responding" for n in nodes):
        return False
    for node in nodes:
        if node.get("text") == "Wait" and node.get("enabled") == "true":
            capture("launcher-timeout")
            print("Waiting for the emulator's Pixel Launcher")
            tap({"Wait": node.get("bounds")}, "Wait")
            time.sleep(1)
            return True
    return False


def anr_has_focus():
    # Accessibility dumps lag behind the active window on a busy AVD.
    # Never tap through an ANR. Only wait_for_launcher can dismiss a dialog.
    focus = shell("dumpsys window | grep mCurrentFocus", check=False)
    return "Application Not Responding" in focus


def screen(name, *required, absent=(), interrupted_menu=None):
    labels = {}
    interrupted = False
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        try:
            dump = shell("uiautomator", "dump", "/sdcard/stability.xml", timeout=15, check=False)
            if "dumped to" in dump:
                tree = ElementTree.fromstring(adb("exec-out", "cat", "/sdcard/stability.xml").stdout)
                if wait_for_launcher(tree):
                    interrupted = True
                    continue
                labels = {}
                for node in tree.iter("node"):
                    if node.get("package") != APP:
                        continue
                    for key in ("text", "content-desc"):
                        if label := node.get(key):
                            if label in ("未测", "异常") and label in labels:
                                continue
                            labels[label] = node.get("bounds")
                if all(label in labels for label in required) and not any(label in labels for label in absent):
                    capture(name)
                    if os.environ["API"] == "35" and anr_has_focus():
                        continue
                    return labels
                # A launcher dialog can appear between the previous dump and tap.
                # Reopen only the named menu if it is still closed after dismissing it.
                if interrupted and interrupted_menu in labels and not any(label in labels for label in required):
                    tap(labels, interrupted_menu)
                    interrupted = False
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ElementTree.ParseError):
            pass
        time.sleep(1)
    raise RuntimeError(f"{name}: expected {required}, forbidden {absent}, visible {list(labels)[:40]}")


def tap(labels, label):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", labels[label]))
    shell("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def launch(cold=False):
    result = shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                   "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", ACTIVITY)
    if "Status: ok" not in result or (cold and "LaunchState: COLD" not in result):
        raise RuntimeError(f"Unexpected launch: {result}")
    print(result)


def check_compatibility():
    page = "16384" if os.environ.get("IMAGE_TAG") == "google_apis_ps16k" else "4096"
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.CompatibilityTest",
                   "-e", "expectedPageBytes", page, APP + ".test/androidx.test.runner.AndroidJUnitRunner",
                   timeout=120)
    log = shell("logcat", "-d", "-s", "AMDLPerf:I", "*:S")
    (OUT / "compatibility.txt").write_text(result + "\n" + log)
    print(result, log)
    if not re.search(r"^OK \(2 tests\)$", result, re.MULTILINE):
        raise RuntimeError("Compatibility checks failed; see compatibility.txt")
    passed(f"{page} byte pages, WAV to FLAC, 64 cached tracks and selective index recovery")
    for metric in re.findall(r"AMDLPerf\s*:\s*(.*)", log):
        with REPORT.open("a") as report:
            report.write(f"  - {metric}\n")


def prepare_oreo():
    # Oreo can restore Wi-Fi and the default display during first-boot setup.
    # Boot with radios disabled and verify the actual network in the app.
    for key, value in (("wifi_on", "0"), ("mobile_data", "0"), ("airplane_mode_on", "1")):
        shell("settings", "put", "global", key, value)
    adb("reboot")
    time.sleep(6)
    adb("wait-for-device", timeout=120)
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        if shell("getprop", "sys.boot_completed", check=False) == "1":
            return
        time.sleep(2)
    raise RuntimeError("Oreo did not finish booting")


def compatibility_smoke():
    if os.environ["API"] == "26":
        prepare_oreo()
    else:
        shell("cmd", "connectivity", "airplane-mode", "enable")
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
    if shell("settings", "get", "global", "airplane_mode_on") != "1":
        raise RuntimeError("Offline mode required")
    shell("settings", "put", "system", "screen_off_timeout", "600000")
    shell("settings", "put", "system", "font_scale", "1.35")
    shell("wm", "size", "720x1280")
    shell("wm", "density", "340")
    shell("input", "keyevent", "82")
    shell("wm", "dismiss-keyguard", check=False)
    print(shell("wm", "size"), shell("wm", "density"), "wifi_on=", shell("settings", "get", "global", "wifi_on"))
    if shell("settings", "get", "system", "font_scale") != "1.35":
        raise RuntimeError("Expected 135% system font size")
    for apk in ("app", "tests"):
        adb("install", "-t", f"fixture/{apk}.apk", timeout=120)
    if os.environ["API"] == "35":
        # First-boot setup can restore Wi-Fi while the two APKs are installing.
        for attempt in range(8):
            shell("svc", "wifi", "disable")
            shell("svc", "data", "disable")
            time.sleep(1)
            if shell("settings", "get", "global", "wifi_on") == "0":
                break
        print("After install: wifi_on=", shell("settings", "get", "global", "wifi_on"))
    check_compatibility()
    shell("am", "force-stop", APP)
    launch()
    tap(screen("compact-home", "打开设置"), "打开设置")
    labels = screen("compact-settings", "设置与状态", "设备自检")
    png = (OUT / "compact-settings.png").read_bytes()
    if (int.from_bytes(png[16:20], "big"), int.from_bytes(png[20:24], "big")) != (720, 1280):
        raise RuntimeError("Unexpected portrait dimensions")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", labels["设置与状态"]))
    if y2 - y1 > 110 or x2 - x1 < 255:
        raise RuntimeError(f"Unexpected compact heading bounds: {labels['设置与状态']}")
    shell("settings", "put", "system", "accelerometer_rotation", "0")
    shell("settings", "put", "system", "user_rotation", "1")
    time.sleep(2)
    screen("compact-landscape", "设备自检", "设置与状态")
    png = (OUT / "compact-landscape.png").read_bytes()
    if int.from_bytes(png[16:20], "big") <= int.from_bytes(png[20:24], "big"):
        raise RuntimeError("Expected landscape after rotation")
    passed("Compact display, 135% font size, home to settings and landscape recreation")


def install_and_test_audio():
    shell("cmd", "package", "wait-for-handler", "--timeout", "30000")
    shell("settings", "put", "system", "screen_off_timeout", "600000")
    shell("wm", "size", "720x1560")
    shell("wm", "density", "280")
    shell("input", "keyevent", "82")
    # Enable the swipe lock screen only on this fresh, disposable AVD.
    shell("locksettings", "set-disabled", "false")
    shell("settings", "put", "secure", "lock_screen_lock_after_timeout", "0")
    shell("wm", "dismiss-keyguard")
    shell("cmd", "connectivity", "airplane-mode", "enable")
    shell("svc", "wifi", "disable")
    if shell("settings", "get", "global", "airplane_mode_on") != "1":
        raise RuntimeError("Offline mode required")
    for apk in ("app", "tests"):
        adb("install", "-t", f"fixture/{apk}.apk", timeout=120)
    shell("cmd", "package", "compile", "-m", "speed", "-f", APP, timeout=120)
    check_compatibility()
    check_output()
    # First-boot provisioning on API 35 can restore Wi-Fi and the keyguard
    # preference after sys.boot_completed. Reapply both after the picker flow.
    shell("svc", "wifi", "disable")
    shell("svc", "data", "disable")
    shell("pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
    transfers = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.TransferIntegrationTest",
                      APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=120)
    (OUT / "transfers.txt").write_text(transfers)
    print(transfers)
    if not re.search(r"^OK \(3 tests\)$", transfers, re.MULTILINE):
        raise RuntimeError("Transfer integration failed; see transfers.txt")
    passed("Offline foreground actions, Android TTML parser and Media3 cache hit/eviction")
    shell("am", "force-stop", APP)
    shell("locksettings", "set-disabled", "false")
    shell("settings", "put", "secure", "lock_screen_lock_after_timeout", "0")
    shell("settings", "put", "global", "stay_on_while_plugged_in", "0")
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.PlaybackTest",
                   "-e", "m5SystemUi", "true",
                   APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=240)
    shots = ("notification", "notification-paused", "lockscreen", "lockscreen-paused")
    for name in (*shots, "failure"):
        png = adb("exec-out", "run-as", APP, "cat", f"files/ci-{name}.png", check=False).stdout
        if png.startswith(b"\x89PNG"):
            (OUT / f"system-{name}.png").write_bytes(png)
    (OUT / "playback.txt").write_text(result)
    print(result)
    if not re.search(r"^OK \(3 tests\)$", result, re.MULTILINE):
        raise RuntimeError("Local playback instrumentation failed; see playback.txt")
    if not all((OUT / f"system-{name}.png").is_file() for name in shots):
        raise RuntimeError("Missing SystemUI evidence")
    passed("Three Media3 tests including notification token, media keys, activity recreation, seek and queue")
    passed("System notification and lock screen each displayed the track and toggled real playback")


def check_downloads():
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.DownloadQueueTest",
                   "-e", "m6Seed", "true", APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=140)
    (OUT / "downloads.txt").write_text(result)
    print(result)
    if not re.search(r"^OK \(6 tests\)$", result, re.MULTILINE):
        raise RuntimeError("Download queue instrumentation failed; see downloads.txt")
    passed("Batch, parallel limit, pause/resume, deduplication, automatic and manual retry, cancellation, encrypted restore and storage")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("download-home", "下载", "资料库"), "下载")
    queue = screen("downloads", "加入队列", "Summer", "服务器返回 HTTP 404", "重试", "移除")
    if ".part" in shell("run-as", APP, "ls", "files/music"):
        raise RuntimeError("Interrupted transfer left a partial file")
    tap(queue, "下载历史与文件")
    tap(screen("file-history", "下载历史与文件", "批次", "专辑", "艺人", "返回"), "返回")
    queue = screen("queue-restored", "并行 3", "Summer")
    tap(queue, "并行 3")
    tap(screen("parallel-menu", "2 路", "3 路（默认）"), "2 路")
    tap(screen("parallel", "并行 2", "切换外观"), "切换外观")
    time.sleep(1)
    dark = screen("downloads-dark", "并行 2", "Summer", "移除")
    tap(dark, "切换外观")
    tap(screen("light", "移除", "并行 2"), "移除")
    screen("queue-empty", "加入队列", absent=("Summer", "重试", "移除"))
    if "direct-queue" in shell("run-as", APP, "ls", "no_backup"):
        raise RuntimeError("Queue snapshot remains after removal")
    passed("Cold launch restores failed task, cleans partial file and removes task via UI")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("download-restart", "下载", "资料库"), "下载")
    screen("parallel-restored", "并行 2", "加入队列", absent=("Summer", "移除"))
    passed("Parallel setting survives process restart, both themes render")


def tap_picker(*labels, interrupted_button=None):
    # Only the CI emulator's system document picker, scoped to the synthetic test directory.
    deadline = time.monotonic() + 22
    retry_after = time.monotonic() + 4
    interrupted = False
    while time.monotonic() < deadline:
        try:
            shell("uiautomator", "dump", "/sdcard/output-picker.xml", timeout=12)
            tree = ElementTree.fromstring(adb("exec-out", "cat", "/sdcard/output-picker.xml").stdout)
            if wait_for_launcher(tree):
                interrupted = True
                continue
            if interrupted and interrupted_button:
                controls = {n.get("text"): n.get("bounds") for n in tree.iter("node")
                            if n.get("package") == APP and n.get("enabled") == "true"}
                if interrupted_button in controls and not anr_has_focus():
                    tap(controls, interrupted_button)
                    interrupted = False
                    continue
            picker = [n for n in tree.iter("node") if n.get("package") in
                      ("com.google.android.documentsui", "com.android.documentsui")]
            # A transition can eat the first tap. Retry only inside the dedicated fixture folder.
            if labels == ("allow",) and time.monotonic() >= retry_after:
                controls = {n.get("text", "").strip().lower(): n.get("bounds") for n in picker
                            if n.get("enabled") == "true"}
                if "amdl-exports" in controls and "use this folder" in controls and not any(
                        n.get("text", "").strip().lower() == "allow" for n in tree.iter("node")):
                    tap(controls, "use this folder")
                    retry_after = time.monotonic() + 5
                    time.sleep(0.8)
                    continue
            for node in tree.iter("node"):
                if node.get("package") not in ("com.google.android.documentsui", "com.android.documentsui", "android"):
                    continue
                label = node.get("text", "").strip().lower()
                if label in labels and node.get("enabled") == "true":
                    tap({label: node.get("bounds")}, label)
                    time.sleep(0.8)
                    return
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ElementTree.ParseError):
            pass
        time.sleep(0.5)
    raise RuntimeError(f"Missing system picker option {labels}")


def output_tests(name, classes, count, tree=False):
    tests = ",".join("dev.amdl.mobile.AudioOutputTest#" + method for method in classes)
    result = shell("am", "instrument", "-w", "-e", "class", tests, "-e", "m6Tree", str(tree).lower(),
                   APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=150)
    (OUT / f"{name}.txt").write_text(result)
    print(result)
    if not re.search(rf"^OK \({count} tests?\)$", result, re.MULTILINE):
        raise RuntimeError(f"Audio output test failed: {name}")


def check_output():
    output_tests("codecs", ["realCodecsAndLosslessRoundTrip", "privateExportAndCleanup"], 2)
    passed("16/24-bit ALAC and FLAC PCM round trip, MP3 320k, AAC-LC, template and cache cleanup")
    shell("mkdir", "-p", "/sdcard/Download/AMDL-Exports")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("output-home", "下载"), "下载")
    screen("output-entry", "下载偏好")
    # Let the navigation transition settle before reading the tap bounds.
    time.sleep(0.5)
    tap(screen("output-ready", "下载偏好", "并行 3"), "下载偏好")
    tap(screen("preferences", "默认导出格式", "选择文件夹", "保存设置"), "默认导出格式")
    tap(screen("quality", "ALAC 无损", "FLAC 无损", "MP3 · 320 kbps", "AAC-LC · 256 kbps",
               interrupted_menu="默认导出格式"), "FLAC 无损")
    tap(screen("flac", "FLAC 无损", "选择文件夹"), "选择文件夹")
    tap_picker("amdl-exports", interrupted_button="选择文件夹")
    tap_picker("use this folder")
    tap_picker("allow")
    tap(screen("output-selected", "保存设置", "FLAC 无损"), "保存设置")
    tap(screen("output-saved", "下载偏好", "FLAC 无损", absent=("保存设置", "FLAC 无损 · AMDL-Exports")), "下载偏好")
    screen("output-reopened", "默认导出格式", "FLAC 无损", "AMDL-Exports", "保存设置")
    shell("am", "force-stop", APP)
    output_tests("tree", ["persistedTreeReceivesQueuedDownloads"], 1, tree=True)
    for filename in ("AMDL - Summer.flac", "AMDL - Summer (2).flac"):
        data = adb("exec-out", f"cat '/sdcard/Download/AMDL-Exports/{filename}'").stdout
        if not data.startswith(b"fLaC") or len(data) < 1000:
            raise RuntimeError("Missing or invalid FLAC export")
    files = shell("ls", "'/sdcard/Download/AMDL-Exports/AMDL - FLAC'").splitlines()
    if files != ["AMDL - Summer.flac"]:
        raise RuntimeError(f"Unexpected nested exports or temporary files: {files}")
    nested = adb("exec-out", "cat '/sdcard/Download/AMDL-Exports/AMDL - FLAC/AMDL - Summer.flac'").stdout
    if not nested.startswith(b"fLaC") or len(nested) < 1000:
        raise RuntimeError("Missing replaced FLAC")
    passed("System grant, folder template, persisted conflict policies, numbering, skip, report, short write and replacement")
    # Reset only the disposable fixture so playback and queue checks still start from a fresh install.
    if shell("pm", "clear", APP) != "Success":
        raise RuntimeError("Could not reset isolated fixture")


def seed_files():
    # Seed only this fresh install, after instrumentation has finished.
    shell("am", "force-stop", APP)
    with wave.open("fixture/silence.wav", "wb") as wav:
        wav.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
        wav.writeframes(bytes(16000 * 2 * 120))
    adb("push", "fixture/silence.wav", "/data/local/tmp/stability.wav")
    shell("run-as", APP, "mkdir", "-p", "files/music", "no_backup/wrapper-lite")
    shell(f"cat /data/local/tmp/stability.wav | run-as {APP} dd of={TRACK} bs=65536")
    shell("run-as", APP, "touch", CACHE)


def check_account(home):
    tap(home, "资料库")
    library = screen("library", "导入音乐", "Apple Music 账号", "下载的音乐")
    tap(library, "Apple Music 账号")
    blocked = ("前往 Apple Music 授权", "恢复已有会话", "正在验证账号…")
    screen("fallback", "暂时无法登录", "清除本机记录", absent=blocked + ("退出登录",))
    passed("Missing runtime leaves the synthetic cache removable and login unavailable")

    # Simulate loss of our own secondary process, never the foreground app or another package.
    ui = pid(APP)
    service = pid(ENGINE)
    if service == ui:
        raise RuntimeError("Account service is not isolated")
    shell("run-as", APP, "kill", "-9", service)
    time.sleep(2)
    shell("input", "keyevent", "4")
    library = screen("survived", "导入音乐", "Apple Music 账号")
    tap(library, "Apple Music 账号")
    account = screen("reopened", "暂时无法登录", "清除本机记录", absent=blocked + ("退出登录",))
    if pid(APP) != ui or pid(ENGINE) == service:
        raise RuntimeError("Unexpected UI restart or missing service restart")
    passed("Service loss and rebind preserve the original UI process")

    tap(account, "清除本机记录")
    tap(screen("account-clear-confirm", "清除本机账号记录？", "取消"), "取消")
    tap(screen("account-clear-cancel", "清除本机记录"), "清除本机记录")
    tap(screen("account-clear-retry", "确认清除"), "确认清除")
    screen("cleared", "暂时无法登录", absent=blocked + ("退出登录", "清除本机记录", "确认清除"))
    if shell("run-as", APP, "ls", "no_backup").splitlines().count("wrapper-lite"):
        raise RuntimeError("Cached account data remains after logout")
    if pid(APP) != ui:
        raise RuntimeError("Unexpected UI restart during cache removal")
    passed("Account cache removed via UI without a native runtime")
    shell("input", "keyevent", "4")


def check_synced_lyrics():
    # A synthetic TTML binding for the two-minute local silence.wav fixture.
    song_id = "download:" + Path(TRACK).name
    key = hashlib.sha256(song_id.encode()).hexdigest()
    cues = "".join(f'<p begin="{90+i}s">第 {i} 拍</p>' for i in range(1, 26))
    sample = ('<tt><body><div><p begin="0s" end="80s">'
              '<span begin="0s" end="3s">微光</span><span begin="3s" end="60s">穿过海面</span>'
              '<span role="x-roman">wei guang chuan guo hai mian</span>'
              '<span role="x-translation">Light across the sea</span></p>'
              '<p begin="80s">远处的帆</p><p begin="85s">潮水轻拍</p>'
              '<p begin="90s">又一个清晨</p>' + cues + '</div></body></tt>')
    Path("fixture/lyrics.ttml").write_text(sample, encoding="utf-8")
    adb("push", "fixture/lyrics.ttml", "/data/local/tmp/lyrics.ttml")
    shell("run-as", APP, "mkdir", "-p", "files/lyrics")
    shell(f"cat /data/local/tmp/lyrics.ttml | run-as {APP} dd of=files/lyrics/{key}.lrc")
    tap(screen("lyrics-player", "暂停", "歌词"), "暂停")
    tap(screen("lyrics-paused", "播放", "歌词"), "歌词")
    labels = screen("lyrics-synced", "微光穿过海面", "Light across the sea",
                    "wei guang chuan guo hai mian", "歌词设置", "远处的帆")
    tap(labels, "歌词设置")
    tap(screen("lyrics-options", "显示译文", "显示注音", "逐字扫光", "完成"), "显示译文")
    tap(screen("lyrics-options-off", "完成"), "完成")
    screen("lyrics-original", "微光穿过海面", "wei guang chuan guo hai mian",
           absent=("Light across the sea",))
    shell("input", "swipe", "345", "620", "345", "265", "480")
    tap(screen("lyrics-browse", "回到当前行"), "回到当前行")
    time.sleep(1)
    tap(screen("lyrics-follow", "远处的帆", absent=("回到当前行",)), "远处的帆")
    screen("lyrics-seek", "1:20", "播放", "远处的帆")
    passed("TTML pronunciation, translation switch, manual browse, resume following and seek to 80 seconds")


def check_playback():
    local = screen("local", "下载的音乐", "导入音乐")
    tap(local, "下载的音乐")
    screen("playing", "播放队列", "暂停")
    ui = pid(APP)
    shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    launch()
    screen("resumed", "播放队列", "暂停")
    if pid(APP) != ui:
        raise RuntimeError("App was restarted instead of resumed")
    passed("UI reattaches to ongoing playback without restarting")
    try:
        shell("wm", "size", "1920x1280")
        time.sleep(2)
        screen("landscape", "播放队列", "暂停", "选择 LRC 歌词", "播放器音量")
        passed("Wide player displays lyrics and controls side by side")
    finally:
        shell("wm", "size", "720x1560")
        time.sleep(1)

    check_synced_lyrics()
    shell("am", "force-stop", APP)
    launch(cold=True)
    home = screen("restarted", "最近播放", "资料库", absent=("暂停",))
    tap(home, "资料库")
    local = screen("retained", "下载的音乐", "Apple Music 账号")
    tap(local, "Apple Music 账号")
    screen("clean-account", "暂时无法登录", absent=("退出登录", "清除本机记录", "恢复已有会话", "正在验证账号…"))
    passed("Cold restart retains local history and does not restore the cleared account")


def scroll_settings_to_bottom():
    # The first swipe may be shortened while the resized activity settles.
    # Avoid depending on fling velocity or a fixed content height.
    for _ in range(3):
        shell("input", "swipe", "350", "1180", "350", "300", "450")
        time.sleep(0.45)


def check_settings():
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("settings-home", "打开设置", "最近播放"), "打开设置")
    settings = screen("settings", "设置与状态", "浅色", "并行 2", "下载偏好", "浏览地区")
    tap(settings, "Apple Music 账号")
    screen("settings-account", "暂时无法登录", "返回")
    shell("input", "keyevent", "4")
    tap(screen("settings-return", "设置与状态", "外观"), "外观")
    tap(screen("theme-menu", "跟随系统", "浅色", "深色"), "跟随系统")
    tap(screen("theme-system", "跟随系统", "外观"), "外观")
    tap(screen("theme-select", "浅色", "深色"), "深色")
    tap(screen("settings-dark", "深色", "浏览地区"), "浏览地区")
    tap(screen("settings-regions", "日本", "美国"), "日本")
    tap(screen("settings-japan", "日本", "并行下载数"), "并行下载数")
    tap(screen("settings-parallel", "4 路"), "4 路")
    tap(screen("settings-parallel-changed", "并行 4", "下载偏好"), "下载偏好")
    tap(screen("settings-output", "保存设置", "文件夹与重名"), "文件夹与重名")
    tap(screen("folder-options", "已有文件", "文件夹名称模板", "{artist}"), "{artist}")
    tap(screen("folder-preview", "自动编号", "已有文件"), "已有文件")
    tap(screen("conflicts", "覆盖", "跳过", "报告冲突"), "报告冲突")
    tap(screen("conflict-report", "报告冲突", "取消"), "取消")
    passed("Settings return from account, change theme and region, and open download preferences")
    screen("settings-dismissed", "自动播放动态封面", "滚动时收起底栏", absent=("保存设置",))
    scroll_settings_to_bottom()
    tap(screen("settings-lyrics", "歌词字号", "宽松行距", "模糊远处歌词"), "歌词字号")
    tap(screen("size-menu", "大号", "小号"), "大号")
    tap(screen("settings-large", "大号", "宽松行距"), "宽松行距")
    tap(screen("settings-spacing", "封面缓存上限"), "封面缓存上限")
    tap(screen("cache-menu", "64 MiB", "自动"), "64 MiB")
    tap(screen("cache-limit", "64 MiB", "清理封面缓存"), "清理封面缓存")
    tap(screen("cache-confirm", "清理封面缓存？", "确认清空"), "确认清空")
    scroll_settings_to_bottom()
    tap(screen("settings-data", "清空最近播放", absent=("确认清空",)), "清空最近播放")
    tap(screen("settings-confirm", "确认清空", "取消"), "取消")
    tap(screen("settings-cancel", "清空最近播放", "关于", absent=("确认清空",)), "关于")
    tap(screen("about", "检查更新", "查看发布页", "反馈问题", "导出诊断"), "反馈问题")
    summary_hint = "仅附系统、运行状态和手测结果。"
    tap(screen("feedback-form", "首页与搜索", "附设备摘要", "预览反馈", absent=(summary_hint,)), "首页与搜索")
    tap(screen("feedback-area", "播放与歌词", "下载与导出"), "播放与歌词")
    tap(screen("feedback-selected", "播放与歌词", "预览反馈"), "预览反馈")
    minimal = screen("feedback-minimal", "反馈预览", "复制", "分享", "修改")
    if not any("播放与歌词" in s and "复现步骤" in s for s in minimal) or any("主进程退出" in s for s in minimal):
        raise RuntimeError("Unexpected minimal feedback fields")
    tap(minimal, "修改")
    tap(screen("feedback-edit", "切换设备摘要", "播放与歌词"), "切换设备摘要")
    time.sleep(1)
    tap(screen("feedback-ready", "预览反馈", "播放与歌词", summary_hint), "预览反馈")
    full = screen("feedback-preview", "反馈预览", "修改", "复制", "分享")
    body = next((s for s in full if "复现步骤" in s), "")
    if "主进程退出" not in body or "x86_64" not in body or any(
            value in body for value in ("content:", "https:", "/sdcard", "AMDL-Exports", "Morning", "@", "账号状态")):
        raise RuntimeError("Expected a sanitized device summary")
    tap(full, "修改")
    tap(screen("feedback-close", "预览反馈", "取消"), "取消")
    passed("Feedback template, category, opt-in device summary, redaction and return without submitting")
    tap(screen("about-return", "检查更新", "导出诊断"), "导出诊断")
    tap(screen("diagnostics", "诊断预览", "另存为文本", "取消"), "取消")
    tap(screen("check-release", "检查更新", absent=("诊断预览",)), "检查更新")
    screen("update-offline", "无法连接 GitHub，请检查网络")
    passed("Lyric controls, cover cleanup, history cancellation, diagnostics preview and offline release check")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("settings-restart", "打开设置", "日本", "最近播放"), "打开设置")
    tap(screen("settings-retained", "深色", "日本", "并行 4", "已下载 1 首"), "已下载 1 首")
    tap(screen("shared-parallel", "加入队列", "并行 4", "打开设置"), "打开设置")
    try:
        shell("wm", "size", "1920x1280")
        time.sleep(2)
        tap(screen("settings-wide", "设置与状态", "关于", "并行 4"), "关于")
        screen("about-wide", "检查更新", "查看发布页")
        shell("input", "keyevent", "4")
        screen("settings-wide-back", "设置与状态", "关闭设置")
    finally:
        shell("wm", "size", "720x1560")
        time.sleep(1)
    scroll_settings_to_bottom()
    tap(screen("lyrics-retained", "大号", "清空最近播放", "磁盘 0 KiB / 64.0 MiB"), "清空最近播放")
    tap(screen("history-confirm", "确认清空"), "确认清空")
    tap(screen("history-cleared", "关闭设置", absent=("清空最近播放",)), "关闭设置")
    screen("settings-closed", "下载任务", "并行 4", "已下载 1 首")
    passed("Cold restart retains settings, download controls share state, wide layout navigates back and history clearing preserves downloads")


def check_video_frames(moving):
    def sample():
        # Raw emulator screencap, 32-bit pixels. Sample only the middle of the
        # artwork, away from status bar, controls and audio progress.
        pixels = adb("exec-out", "screencap").stdout
        width = int.from_bytes(pixels[:4], "little")
        height = int.from_bytes(pixels[4:8], "little")
        header = len(pixels) - width * height * 4
        if (width, height) != (720, 1560) or header not in (12, 16):
            raise RuntimeError(f"Unexpected screenshot dimensions {width} {height} {header}")
        return [pixels[header + (y * width + x) * 4 + c] for y in range(230, 640, 40)
                for x in range(80, 640, 40) for c in range(3)]

    before = sample()
    # Use staggered samples so a busy runner cannot alias a full loop. A
    # paused cover must stay still across every sample, not just one pair.
    differences = []
    for interval in (0.55, 0.9, 0.65):
        time.sleep(interval)
        after = sample()
        differences.append(sum(abs(a - b) for a, b in zip(before, after)) / len(before))
        before = after
    print(f"Cover moving={moving} mean channel differences={[round(d, 2) for d in differences]}")
    if (moving and sum(d >= 5 for d in differences) < 2) or (not moving and max(differences) > 1):
        raise RuntimeError("Cover pixels did not match requested playback state")


def check_motion():
    shell("am", "force-stop", APP)
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.MotionArtworkTest",
                   APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=90)
    (OUT / "artwork.txt").write_text(result)
    print(result)
    if not re.search(r"^OK \(1 test\)$", result, re.MULTILINE):
        raise RuntimeError("Video import and rollback failed")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("motion-home", "资料库"), "资料库")
    tap(screen("motion-library", "下载的音乐", "导入音乐"), "下载的音乐")
    cover = screen("motion-playing", "暂停动态封面", "动态封面", "暂停")
    check_video_frames(moving=True)
    tap(cover, "暂停动态封面")
    paused = screen("motion-paused", "播放动态封面", "动态封面", "暂停")
    check_video_frames(moving=False)
    tap(paused, "播放动态封面")
    resumed = screen("motion-resumed", "暂停动态封面", "动态封面", "暂停")
    check_video_frames(moving=True)
    tap(resumed, "动态封面")
    tap(screen("motion-remove-menu", "移除本地封面"), "移除本地封面")
    tap(screen("motion-confirm", "移除动态封面？", "移除"), "移除")
    screen("motion-static", "动态封面", "暂停", absent=("暂停动态封面", "播放动态封面", "移除"))
    passed("MP4 import, reject invalid replacement, decode first frame, pause/resume and restore poster while audio continues")


def check_batches():
    shell("am", "force-stop", APP)
    sample = OUT / "AMDL.m3u"
    sample.write_text("#EXTM3U\n#PLAYLIST:Morning\n" + "".join(
        f"#EXTINF:60,Studio - {song}\nhttps://example.org/{song}.wav\n"
        for song in ("Dawn", "Waves", "Forest")))
    adb("push", str(sample), "/sdcard/Download/AMDL.m3u")
    launch(cold=True)
    tap(screen("batch-home", "下载"), "下载")
    tap(screen("batch-entry", "批量下载"), "批量下载")
    tap(screen("batch-sources", "专辑", "歌单", "导入 M3U 清单"), "专辑")
    tap(screen("batch-album", "专辑名称"), "导入 M3U 清单")
    tap_picker("amdl.m3u", "amdl")
    tap(screen("batch-preview", "Dawn", "Waves", "Forest", "加入队列 · 3 首"), "Waves")
    tap(screen("batch-selection", "加入队列 · 2 首", "加入后暂停"), "加入后暂停")
    action = "加入队列 · 2 首"
    preview = screen("batch-paused", action)
    # The test AVD uses 720x1560 at 280 dpi. Reserve at least 24 dp for gesture navigation.
    bottom = int(re.findall(r"\d+", preview[action])[-1])
    if bottom > 1560 - 42:
        raise RuntimeError(f"Batch action overlaps navigation bar: {preview[action]}")
    tap(preview, action)
    screen("batch-queue", "管理队列", "管理批次", "已暂停", "Dawn", absent=("Waves",))
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("batch-reopen", "下载"), "下载")
    tap(screen("batch-restored", "管理批次", "已暂停", "专辑 · Morning · 2"), "管理批次")
    tap(screen("batch-menu", "继续暂停项", "重试失败项", "移除任务"), "移除任务")
    tap(screen("batch-remove", "确认移除"), "确认移除")
    screen("batch-empty", "批量下载", absent=("管理批次", "管理队列", "Dawn"))
    passed("M3U picker, original order, selective enqueue, paused group after cold restart and group removal")


def send_link(path):
    result = shell("am", "start", "-W", "-a", "android.intent.action.SEND", "-t", "text/plain",
                   "--es", "android.intent.extra.TEXT", "https://music.apple.com/us/" + path, "-p", APP)
    if "Status: ok" not in result:
        raise RuntimeError(f"Failed to share collection: {result}")


def check_shares():
    # Reuse the synthetic three-song M3U from check_batches; no real account or web access.
    shell("am", "force-stop", APP)
    send_link("album/morning/123")
    tap(screen("share-album", "Apple Music 专辑", "下载全部", "查看曲目", "音源库"), "下载全部")
    tap(screen("share-library", "关联音源库", "选择清单"), "选择清单")
    tap_picker("amdl.m3u", "amdl")
    screen("share-linked", "已关联音源库", "下载全部", absent=("管理批次",))
    send_link("playlist/summer/pl.123456")
    tap(screen("share-playlist", "Apple Music 歌单", "已关联音源库", "下载全部"), "下载全部")
    screen("share-unavailable", "此版本未配置歌单目录服务，可在下载页导入 M3U 歌单", absent=("管理批次",))
    shell("am", "force-stop", APP)
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.ShareDownloadsTest",
                   "-e", "m10Share", "true", APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=100)
    (OUT / "shares.txt").write_text(result)
    print(result)
    if not re.search(r"^OK \(1 test\)$", result, re.MULTILINE):
        raise RuntimeError("Shared collection download test failed; see shares.txt")


def check_discovery():
    shell("am", "force-stop", APP)
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.DiscoveryIntegrationTest",
                   "-e", "seedDiscovery", "true", APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=120)
    (OUT / "discovery.txt").write_text(result)
    if not re.search(r"^OK \(1 test\)$", result, re.MULTILINE):
        raise RuntimeError("Discovery cache test failed; see discovery.txt")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("home-mix", "为你推荐", "换一批", "打开设置"), "换一批")
    tap(screen("discovery-home", "新发现", "为你推荐", "打开设置"), "新发现")
    passed("Home recommendations and rotation with offline chart")
    saved = "刷新失败，仍显示上次的榜单"
    tap(screen("discovery-start", "本区热播榜", "全部风格", "午后列车", "上榜专辑", "电子", saved), "电子")
    tap(screen("discovery-filter", "海边散步", "晚风电台", "热播 · #2",
               absent=("午后列车", "晴天手记")), "晚风电台")
    screen("discovery-album", "‹ 返回上一级", "晚风电台", "完整资料暂不可用，仅显示本区上榜歌曲",
           "海边散步", absent=("星河漫游",))
    shell("input", "keyevent", "4")
    tap(screen("discovery-back", "刷新榜单", "海边散步", "晚风电台", absent=("午后列车",)), "刷新榜单")
    screen("discovery-retry", saved, "海边散步", "晚风电台", absent=("午后列车",))
    shell("input", "swipe", "342", "1160", "342", "345", "450")
    screen("discovery-songs", "榜上艺人", "榜单歌曲", "星河漫游", absent=("午后列车",))
    passed("Discovery snapshot, original ranks, genre shelves, partial album, back navigation and failed refresh")


def check_details():
    tap(screen("details-chart", "榜上艺人", "南岸"), "南岸")
    tap(screen("details-offline-artist", "南岸", "上榜专辑", "晚风电台", "上榜歌曲", "海边散步",
               absent=("最新发布",)), "晚风电台")
    screen("details-offline-album", "晚风电台", "查看艺人", "海边散步",
           "完整资料暂不可用，仅显示本区上榜歌曲", absent=("曲目",))
    shell("input", "keyevent", "4")
    screen("details-offline-back", "南岸", "上榜专辑", "晚风电台")
    shell("am", "force-stop", APP)
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.DetailsIntegrationTest",
                   "-e", "details", "true", APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=120)
    (OUT / "details.txt").write_text(result)
    print(result)
    details = ("artist", "album", "return", "best-overview", "best-song", "best-album", "best-back", "best-return",
               "playlist", "playlist-full", "playlist-back")
    for name in details:
        png = adb("exec-out", "run-as", APP, "cat", f"files/details-{name}.png", check=False).stdout
        if png.startswith(b"\x89PNG"):
            (OUT / f"details-{name}.png").write_bytes(png)
    if not re.search(r"^OK \(3 tests\)$", result, re.MULTILINE):
        raise RuntimeError("Catalog details test failed; see details.txt")
    if not all((OUT / f"details-{name}.png").is_file() for name in details):
        raise RuntimeError("Missing details screenshots")
    passed("Playlist credits, duration, expandable description and back navigation")
    passed("Best results, song metadata, album navigation and return to search")
    passed("Catalog details, latest release, duration, artist navigation, offline albums and search isolation")


def check_search():
    shell("am", "force-stop", APP)
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.SearchIntegrationTest",
                   "-e", "seedSearch", "true", APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=120)
    (OUT / "search.txt").write_text(result)
    if not re.search(r"^OK \(1 test\)$", result, re.MULTILINE):
        raise RuntimeError("Search state test failed; see search.txt")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("search-home", "搜索", "打开设置"), "搜索")
    tap(screen("search-start", "在本机搜索", "全部", "最近搜索", "Moonlight"), "在本机搜索")
    tap(screen("search-local", "下载的音乐", "Moonlight"), "Moonlight")
    tap(screen("search-empty", "没有匹配的本地音乐", "清空搜索", absent=("下载的音乐",)), "清空搜索")
    tap(screen("search-recent", "下载的", "最近搜索"), "下载的")
    tap(screen("search-match", "下载的音乐", "清空搜索", absent=("最近搜索",)), "清空搜索")
    tap(screen("search-edit", "移除搜索记录 Moonlight"), "移除搜索记录 Moonlight")
    tap(screen("search-removed", "下载的", "清空记录", absent=("Moonlight",)), "清空记录")
    tap(screen("search-confirm", "确认清空"), "确认清空")
    screen("search-cleared", "下载的音乐", absent=("最近搜索", "确认清空"))
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("search-relaunch", "搜索", "打开设置"), "搜索")
    screen("search-clean", "在本机搜索", absent=("最近搜索", "下载的", "Moonlight"))
    passed("Local search, region isolation, draft privacy, history replay, deletion and clearing across restarts")


def check_unlink():
    shell("am", "force-stop", APP)
    send_link("album/morning/123")
    tap(screen("share-restored", "Apple Music 专辑", "已关联音源库"), "已关联音源库")
    tap(screen("share-settings", "解除关联", "更换清单"), "解除关联")
    tap(screen("share-cleared", "音源库", "打开设置", absent=("已关联音源库",)), "打开设置")
    tap(screen("device-unlinked-entry", "设备自检"), "设备自检")
    screen("device-unlinked", "M3U 音源库", "未关联", absent=("授权有效",))
    passed("Android Sharesheet, persisted M3U grant, offline catalog matching, ordered WAV downloads, deduplication and unlink")


def check_device():
    # The test records and then clears a synthetic result to exercise persistence.
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("device-home", "打开设置"), "打开设置")
    tap(screen("device-entry", "设备自检", "尚未检查账号"), "设备自检")
    tap(screen("device-checks", "本机存储与队列就绪", "真机手测", "尚未检查账号", "重新检查"), "重新检查")
    tap(screen("device-refreshed", "设备详情", "已测 0 / 5 · 异常 0", absent=("音频索引",)), "设备详情")
    tap(screen("device-details", "设备详情", "音频索引"), "设备详情")
    tap(screen("device-collapsed", "真机手测", absent=("音频索引",)), "真机手测")
    tap(screen("device-manual", "本地音频", "未测", "异常", "返回自检"), "异常")
    tap(screen("device-marked", "已测 1 / 5 · 异常 1", "返回自检"), "返回自检")
    tap(screen("device-returned", "Apple Music 账号", "已测 1 / 5 · 异常 1"), "Apple Music 账号")
    screen("device-account", "暂时无法登录", "返回", absent=("退出登录", "清除本机记录"))
    shell("input", "keyevent", "4")
    screen("device-account-result", "设备自检", "暂时无法登录", "真机手测")
    scroll_settings_to_bottom()
    tap(screen("device-storage", "导出诊断", "M3U 音源库", "后台活动", "授权有效"), "导出诊断")
    tap(screen("device-report", "诊断预览", "另存为文本"), "另存为文本")
    tap_picker("save")
    screen("device-exported", "诊断文件已保存")
    filenames = shell("find", "/sdcard/Download", "-name", "AMDL-diagnostics.txt").splitlines()
    if len(filenames) != 1:
        raise RuntimeError("Expected one diagnostic report in Downloads")
    report = adb("exec-out", "cat", filenames[0]).stdout.decode()
    for text in ("x86_64", "离线测试版", "本地音频 异常", "已测 1 / 5", "导出目录  应用内", "音源库  授权有效",
                 "账号状态  暂时无法登录", "内存页  4 KiB", "下载通知", "音频索引  命中", "最近一次主进程退出"):
        if text not in report:
            raise RuntimeError(f"Diagnostic field missing: {text}")
    if any(value in report for value in ("content:", "http:", "https:", "/sdcard", "AMDL-Exports", "AMDL.m3u",
                                         "Morning", "example.org", "token_cache", "Bearer ", "@")):
        raise RuntimeError("Unexpected private data in diagnostic export")
    if "amdl-check-" in shell("run-as", APP, "ls", "files/music"):
        raise RuntimeError("Storage probe left a temporary file")
    shell("am", "force-stop", APP)
    launch(cold=True)
    tap(screen("device-relaunch", "打开设置"), "打开设置")
    tap(screen("device-after-restart", "设备自检"), "设备自检")
    tap(screen("device-retained", "真机手测", "已测 1 / 5 · 异常 1"), "真机手测")
    tap(screen("device-reset", "未测", "本地音频"), "未测")
    screen("device-reset-done", "已测 0 / 5 · 异常 0")
    passed("Local storage probe and cleanup, account status, manual checklist persistence, system export and redaction")


def check_events():
    events = shell("logcat", "-d", "-b", "events", "-s", "am_anr", "am_crash")
    if APP in events:
        raise RuntimeError("App crash or ANR in Android event log")
    passed("No fixture app crash or ANR in Android event log")


def main():
    if os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted" or shell("getprop", "ro.kernel.qemu") != "1":
        raise SystemExit("Requires a disposable GitHub-hosted emulator")
    api = shell("getprop", "ro.build.version.sdk")
    abi = shell("getprop", "ro.product.cpu.abi")
    if api != os.environ["API"] or abi != "x86_64":
        raise SystemExit(f"Unexpected emulator: API {api} {abi}")
    OUT.mkdir(exist_ok=True)
    REPORT.write_text(f"## Android offline emulator · API {api} · {abi}\n\n")
    try:
        if os.environ.get("PROFILE") == "compat":
            compatibility_smoke()
            check_events()
            return
        install_and_test_audio()
        check_downloads()
        seed_files()
        launch(cold=True)
        home = screen("cold", "热门歌曲", "资料库")
        passed("Cold launch reaches the home screen")
        check_account(home)
        check_playback()
        check_settings()
        check_motion()
        check_batches()
        check_shares()
        check_device()
        check_unlink()
        check_search()
        check_discovery()
        check_details()
        check_events()
    except Exception:
        try:
            capture("failure")
        except (subprocess.SubprocessError, RuntimeError):
            print("The emulator did not return a failure screenshot")
        try:
            state = adb("get-state", timeout=8, check=False)
            print("ADB state:", (state.stdout + state.stderr).decode(errors="replace").strip())
            crashes = shell("logcat", "-d", "-b", "crash", "-t", "80", timeout=10, check=False)
            (OUT / "crash.txt").write_text(crashes)
        except (subprocess.SubprocessError, UnicodeError):
            print("The emulator did not return crash diagnostics")
        raise
    finally:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write(REPORT.read_text())


if __name__ == "__main__":
    main()
