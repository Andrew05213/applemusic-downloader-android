"""Exercise only the offline preview on a disposable CI emulator, never a phone."""
import argparse
import json
import re
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "dev.amdl.mobile.preview"
SERIAL = "emulator-5554"
PNG = b"\x89PNG\r\n\x1a\n"


class Device:
    def __init__(self, out, invoke=subprocess.run):
        self.out = out
        self.invoke = invoke
        self.current = "setup"
        self.last_ok = None
        self.reconnects = 0
        out.mkdir(parents=True, exist_ok=True)

    def mark(self, stage):
        self.current = stage
        self.record("started")

    def ok(self):
        self.last_ok = self.current
        self.record("passed")

    def record(self, status):
        entry = dict(stage=self.current, last_success=self.last_ok, status=status,
                     reconnects=self.reconnects)
        print(json.dumps(entry, ensure_ascii=False), flush=True)
        with (self.out / "timeline.jsonl").open("a", encoding="utf-8") as f:
            f.write(json.dumps(entry, ensure_ascii=False) + "\n")

    def raw(self, args, limit):
        return self.invoke(["adb", "-s", SERIAL, *args], capture_output=True, timeout=limit)

    def adb(self, *args, limit=15, safe_retry=False):
        for attempt in range(2):
            hint = ""
            try:
                p = self.raw(args, limit)
                if p.returncode == 0:
                    return p.stdout
                hint = (p.stderr + p.stdout).decode(errors="replace")[-400:]
                transport = any(x in hint.lower() for x in ("offline", "error: closed", "device not found", "device 'emulator-5554' not found"))
            except subprocess.TimeoutExpired:
                hint = f"timeout after {limit}s"
                transport = True
            if not (safe_retry and transport and attempt == 0 and self.reconnects == 0):
                raise RuntimeError(f"{self.current}: adb {args[0]} failed: {hint}")
            # Retry an observation only; never replay an ambiguous input/tap/write.
            self.reconnects += 1
            self.record("reconnecting")
            self.raw(["reconnect"], 6)
            deadline = time.monotonic() + 15
            while time.monotonic() < deadline:
                try:
                    state = self.raw(["get-state"], 3)
                    if state.returncode == 0 and state.stdout.strip() == b"device":
                        break
                except subprocess.TimeoutExpired:
                    pass
                time.sleep(1)
            else:
                raise RuntimeError(f"{self.current}: emulator did not reconnect")

    def shot(self, name, *labels, landscape=False):
        self.mark(name)
        last = "no UI dump"
        for _ in range(3):
            # Fail promptly on transport loss; retry only transient UI/animation mismatch.
            time.sleep(1)
            self.adb("shell", "uiautomator", "dump", "/sdcard/amdl_preview.xml", limit=15, safe_retry=True)
            xml = self.adb("exec-out", "cat", "/sdcard/amdl_preview.xml", safe_retry=True)
            try:
                tree = ET.fromstring(xml)
                (self.out / (name + ".xml")).write_bytes(xml)
                missing = [label for label in labels if not nodes(tree, label)]
                if missing:
                    last = f"missing UI labels: {missing}"
                    continue
                image = self.adb("exec-out", "screencap", "-p", safe_retry=True)
                if len(image) < 24 or not image.startswith(PNG):
                    raise RuntimeError("incomplete PNG")
                width, height = struct.unpack(">II", image[16:24])
                if landscape and width <= height:
                    last = f"not landscape: {width}x{height}"
                    continue
                (self.out / (name + ".png")).write_bytes(image)
                self.ok()
                return tree
            except ET.ParseError as e:
                last = str(e)
        raise AssertionError(f"{name}: {last}")

    def tap(self, tree, label):
        self.mark("tap:" + label)
        choices = nodes(tree, label)
        if not choices:
            raise AssertionError(f"no tap target: {label}")
        bounds = list(map(int, re.findall(r"-?\d+", choices[0].get("bounds", ""))))
        if len(bounds) != 4:
            raise AssertionError(f"invalid bounds: {label}")
        a,b,c,d = bounds
        self.adb("shell", "input", "tap", str((a+c)//2), str((b+d)//2))
        self.ok()


def nodes(tree, label):
    return [n for n in tree.iter("node") if any(label in n.get(k, "") for k in ("text","content-desc"))]


def exercise(d, phase, apk):
    d.mark("prepare")
    d.adb("shell", "wm", "size", "720x1560")
    d.adb("shell", "wm", "density", "280")
    d.adb("shell", "cmd", "uimode", "night", "no")
    d.adb("shell", "input", "keyevent", "82")
    d.adb("shell", "wm", "dismiss-keyguard")
    d.adb("shell", "settings", "put", "system", "screen_off_timeout", "600000")
    d.adb("shell", "cmd", "package", "wait-for-handler", "--timeout", "30000", limit=35)
    d.adb("install", "-r", apk, limit=55)
    # Preview-only package on an ephemeral AVD; guarantee a deterministic starting state.
    d.adb("shell", "pm", "clear", PKG, limit=25)
    d.ok()

    def launch():
        d.mark("launch")
        result = d.adb("shell", "am", "start", "-W", "-n", PKG + "/dev.amdl.mobile.MusicActivity", limit=35)
        if b"Status: ok" not in result:
            raise RuntimeError("activity launch failed")
        d.ok()

    launch()
    home = d.shot("home", "最近播放", "展开播放页，当前曲目：落日巡游")
    if phase == "navigation":
        d.tap(home, "切换外观：当前浅色")
        dark = d.shot("dark", "切换外观：当前深色")
        d.tap(dark, "切换外观：当前深色")
        home = d.shot("light", "切换外观：当前浅色")
    d.tap(home, "下一首")
    selected = d.shot("selection", "展开播放页，当前曲目：红色来信")
    d.tap(selected, "展开播放页")
    opened = d.shot("player", "收藏歌曲", "演示模式")
    d.tap(opened, "收藏歌曲")
    liked = d.shot("favorite-on", "取消收藏")
    if phase == "navigation":
        d.tap(liked, "歌词")
        d.shot("lyrics", "歌词")
        d.adb("shell","input","keyevent","4")
        d.adb("shell","input","keyevent","4")
        dock = d.shot("home-again","展开播放页，当前曲目：红色来信")
        d.tap(dock, "搜索")
        search = d.shot("search", "歌曲或艺人")
        d.tap(search, "主页")
        d.shot("before-scroll", "最近播放")
        # Match the base preview: drag in the list margin, outside the clickable carousel.
        d.adb("shell", "input", "swipe", "18", "1020", "18", "530", "550")
        d.shot("scrolled", "为你推荐")
        d.adb("shell", "am", "force-stop", PKG)
        launch()
        fresh = d.shot("cold-restored", "最近播放", "展开播放页，当前曲目：红色来信")
        d.tap(fresh, "展开播放页")
        d.shot("cold-favorite", "取消收藏", "演示模式")
    else:
        d.adb("shell", "settings", "put", "system", "font_scale", "1.3")
        d.shot("large-player", "红色来信", "取消收藏", "演示模式")
        d.adb("shell", "wm", "user-rotation", "lock", "1")
        d.shot("landscape", "红色来信", "取消收藏", landscape=True)
        # Require usable portrait navigation after recreation as well.
        d.adb("shell", "wm", "user-rotation", "lock", "0")
        d.shot("portrait-restored","取消收藏", "演示模式")
        d.adb("shell", "input", "keyevent", "4")
        d.shot("large-dock", "展开播放页，当前曲目：红色来信")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--phase", required=True, choices=["navigation", "layout"])
    parser.add_argument("--apk", default="android/AMDL-M1.apk")
    args = parser.parse_args()
    d = Device(Path("screens") / args.phase)
    try:
        exercise(d, args.phase, args.apk)
    except Exception as e:
        d.record("failed")
        print(f"FAILED: {e}; last success: {d.last_ok}", file=sys.stderr)
        # Never wait indefinitely while collecting evidence from a lost emulator.
        for name, cmd in [("device-state", ["get-state"]), ("activity-events", ["logcat","-d","-b","events","-s","am_anr","am_crash","am_activity_launch_time"])]:
            try:
                p = d.raw(cmd, 4)
                (d.out / (name + ".txt")).write_bytes((p.stdout + p.stderr)[-8000:])
            except subprocess.TimeoutExpired:
                pass
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
