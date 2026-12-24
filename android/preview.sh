#!/usr/bin/env bash
set -euo pipefail
pkg=dev.amdl.mobile.preview
mkdir -p screens
adb shell wm size 1080x1920
adb shell wm density 420
adb shell cmd uimode night no
adb shell input keyevent 82
adb install -r android/AMDL-M1.apk
adb shell am start -W -n "$pkg/dev.amdl.mobile.MusicActivity"
screen() {
  sleep 3
  adb exec-out screencap -p > "screens/$1.png"
  adb shell pidof "$pkg"
  adb shell uiautomator dump /sdcard/view.xml
  adb exec-out cat /sdcard/view.xml > "screens/$1.xml"
  grep -q "$2" "screens/$1.xml" || { echo "Missing $2 on $1"; return 1; }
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
adb shell input swipe 525 1340 525 690 600
screen scrolled "为你推荐"
adb shell input swipe 525 600 525 1480 320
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
tap restored "切换外观"
screen dark "最近播放"
tap dark "搜索"
screen search "歌曲或艺人"
