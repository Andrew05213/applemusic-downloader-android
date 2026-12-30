"""M5 offline checks. Only for the disposable CI emulator and the fixture package."""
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


def screen(name, *required, absent=(), package=APP):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        try:
            dump = shell("uiautomator", "dump", "/sdcard/stability.xml", timeout=15)
            if "dumped to" in dump:
                tree = ElementTree.fromstring(adb("exec-out", "cat", "/sdcard/stability.xml").stdout)
                labels = {}
                for node in tree.iter("node"):
                    if node.get("package") != package:
                        continue
                    for key in ("text", "content-desc"):
                        if label := node.get(key):
                            labels[label] = node.get("bounds")
                if all(label in labels for label in required) and not any(label in labels for label in absent):
                    capture(name)
                    return labels
        except (subprocess.TimeoutExpired, ElementTree.ParseError):
            pass
        time.sleep(1)
    if package == "com.android.systemui":
        print("Last system labels:", list(labels) if "labels" in locals() else [])
    raise RuntimeError(f"{name}: expected {required}, forbidden {absent}")


def tap(labels, label):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", labels[label]))
    shell("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def launch(cold=False):
    result = shell("am", "start", "-W", "-a", "android.intent.action.MAIN",
                   "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", ACTIVITY)
    if "Status: ok" not in result or (cold and "LaunchState: COLD" not in result):
        raise RuntimeError(f"Unexpected launch: {result}")
    print(result)


def install_and_test_audio():
    shell("cmd", "package", "wait-for-handler", "--timeout", "30000")
    shell("settings", "put", "system", "screen_off_timeout", "600000")
    shell("wm", "size", "720x1560")
    shell("wm", "density", "280")
    shell("input", "keyevent", "82")
    # Enable the swipe lock screen only on this fresh, disposable AVD.
    shell("locksettings", "set-disabled", "false")
    shell("wm", "dismiss-keyguard")
    shell("cmd", "connectivity", "airplane-mode", "enable")
    shell("svc", "wifi", "disable")
    if shell("settings", "get", "global", "airplane_mode_on") != "1":
        raise RuntimeError("Offline mode required")
    for apk in ("app", "tests"):
        adb("install", "-t", f"fixture/{apk}.apk", timeout=120)
    shell("cmd", "package", "compile", "-m", "speed", "-f", APP, timeout=120)
    result = shell("am", "instrument", "-w", "-e", "class", "dev.amdl.mobile.PlaybackTest",
                   APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=150)
    (OUT / "playback.txt").write_text(result)
    print(result)
    if not re.search(r"^OK \(3 tests\)$", result, re.MULTILINE):
        raise RuntimeError("Local playback instrumentation failed; see playback.txt")
    passed("Three Media3 tests including notification token, media keys, activity recreation, seek and queue")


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
    screen("fallback", "暂时无法登录", "退出登录", absent=blocked)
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
    account = screen("reopened", "暂时无法登录", "退出登录", absent=blocked)
    if pid(APP) != ui or pid(ENGINE) == service:
        raise RuntimeError("Unexpected UI restart or missing service restart")
    passed("Service loss and rebind preserve the original UI process")

    tap(account, "退出登录")
    screen("cleared", "暂时无法登录", absent=blocked + ("退出登录",))
    if shell("run-as", APP, "ls", "no_backup").splitlines().count("wrapper-lite"):
        raise RuntimeError("Cached account data remains after logout")
    if pid(APP) != ui:
        raise RuntimeError("Unexpected UI restart during cache removal")
    passed("Account cache removed via UI without a native runtime")
    shell("input", "keyevent", "4")


def check_playback():
    local = screen("local", "下载的音乐", "导入音乐")
    tap(local, "下载的音乐")
    screen("playing", "播放队列", "暂停")
    ui = pid(APP)
    shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    shell("cmd", "statusbar", "expand-notifications")
    panel = screen("notification", "下载的音乐", "Pause", package="com.android.systemui")
    tap(panel, "Pause")
    paused = screen("notification-paused", "下载的音乐", "Play", package="com.android.systemui")
    tap(paused, "Play")
    screen("notification-resumed", "下载的音乐", "Pause", package="com.android.systemui")
    shell("cmd", "statusbar", "collapse")
    passed("Notification shade displays the current track and controls background playback")

    shell("input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(3)
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    time.sleep(2)
    policy = shell("dumpsys", "window", "policy")
    if not re.search(r"\b(showing|mShowingLockscreen|mKeyguardShowing)=true", policy):
        raise RuntimeError("Emulator did not show the lock screen")
    locked = screen("lockscreen", "下载的音乐", "Pause", package="com.android.systemui")
    tap(locked, "Pause")
    screen("locked-paused", "下载的音乐", "Play", package="com.android.systemui")
    shell("input", "keyevent", "KEYCODE_MEDIA_PLAY")
    screen("locked-resumed", "下载的音乐", "Pause", package="com.android.systemui")
    passed("Lock screen displays media controls and responds to pause and media play")
    shell("wm", "dismiss-keyguard")
    launch()
    screen("resumed", "播放队列", "暂停")
    if pid(APP) != ui:
        raise RuntimeError("App was restarted instead of resumed")
    passed("UI reattaches to ongoing playback without restarting")

    shell("am", "force-stop", APP)
    launch(cold=True)
    home = screen("restarted", "最近播放", "资料库", absent=("暂停",))
    tap(home, "资料库")
    local = screen("retained", "下载的音乐", "Apple Music 账号")
    tap(local, "Apple Music 账号")
    screen("clean-account", "暂时无法登录", absent=("退出登录", "恢复已有会话", "正在验证账号…"))
    passed("Cold restart retains local history and does not restore the cleared account")


def main():
    if os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted" or shell("getprop", "ro.kernel.qemu") != "1":
        raise SystemExit("Requires a disposable GitHub-hosted emulator")
    api = shell("getprop", "ro.build.version.sdk")
    abi = shell("getprop", "ro.product.cpu.abi")
    if api != os.environ["API"] or abi != "x86_64":
        raise SystemExit(f"Unexpected emulator: API {api} {abi}")
    OUT.mkdir(exist_ok=True)
    REPORT.write_text(f"## M5 offline emulator · API {api} · {abi}\n\n")
    try:
        install_and_test_audio()
        seed_files()
        launch(cold=True)
        home = screen("cold", "热门歌曲", "资料库")
        passed("Cold launch reaches the home screen")
        check_account(home)
        check_playback()
        events = shell("logcat", "-d", "-b", "events", "-s", "am_anr", "am_crash")
        if APP in events:
            raise RuntimeError("App crash or ANR in Android event log")
        passed("No fixture app crash or ANR in Android event log")
    except Exception:
        capture("failure")
        raise
    finally:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
            summary.write(REPORT.read_text())


if __name__ == "__main__":
    main()
