#!/usr/bin/env bash
set -euo pipefail
pkg=dev.amdl.mobile.preview
mkdir -p screens
adb shell wm size 720x1560
adb shell wm density 280
adb shell cmd uimode night no
adb shell input keyevent 82
adb shell wm dismiss-keyguard
adb shell settings put system screen_off_timeout 600000
# The fresh emulator is still finishing setup after sys.boot_completed.
adb shell cmd package wait-for-handler --timeout 30000
adb install -r android/AMDL-M1.apk
adb shell cmd package compile -m speed -f "$pkg"
adb shell cmd package wait-for-handler --timeout 30000
trap 'adb logcat -d -b events -s am_anr am_crash am_activity_launch_time || true' EXIT
adb shell am start -W -n "$pkg/dev.amdl.mobile.MusicActivity"
screen() {
  sleep 3
  for n in {1..5}; do
    adb shell pidof "$pkg" || break
    if timeout 12 adb shell uiautomator dump "/sdcard/$1.xml" &&
       adb exec-out cat "/sdcard/$1.xml" > "screens/$1.xml" &&
       grep -q "$2" "screens/$1.xml"; then
      adb exec-out screencap -p > "screens/$1.png"
      return
    fi
    sleep 3
  done
  adb exec-out screencap -p > "screens/$1.png"
  adb logcat -d -b crash -t 50
  echo "Missing $2 on $1"
  return 1
}
tap() {
  local point
  point=$(python3 - "$1" "$2" <<'PY'
import sys, re, xml.etree.ElementTree as ET
for node in ET.parse('screens/'+sys.argv[1]+'.xml').iter('node'):
    if any(sys.argv[2] in (node.get(k) or '') for k in ('content-desc','text')):
        a,b,c,d=map(int,re.findall(r'\d+',node.get('bounds')))
        print((a+c)//2,(b+d)//2)
        break
else:
    raise SystemExit("Missing: "+sys.argv[2])
PY
)
  adb shell input tap $point
}
screen home "最近播放"
tap home "切换外观"
screen dark "最近播放"
tap dark "切换外观"
sleep 2
tap home "下一首"
screen next "红色来信"
tap next "下一首"
adb shell am force-stop "$pkg"
adb shell am start -W -n "$pkg/dev.amdl.mobile.MusicActivity"
screen cold "展开播放页"
tap cold "展开播放页"
screen player "演示模式"
tap player "歌词"
screen lyrics "直到天色微亮"
adb shell input keyevent 4
sleep 2
adb shell input keyevent 4
screen restored "资料库"
tap restored "搜索"
screen search "歌曲或艺人"
tap search "主页"
sleep 3
adb shell input swipe 350 840 350 560 180
screen scrolled "为你推荐"
adb shell settings put system font_scale 1.3
sleep 3
screen large "展开播放页"
tap large "展开播放页"
screen large_player "演示模式"
adb shell settings put system font_scale 1.0
sleep 3
adb shell wm user-rotation lock 1
sleep 4
screen landscape "直到天色微亮"
python3 - <<'PY'
import struct
with open("screens/landscape.png","rb") as f:
    w,h = struct.unpack(">II", f.read(24)[16:])
assert w > h, (w,h)
PY
adb shell wm user-rotation free
