#!/usr/bin/env bash
set -euo pipefail
adb() { timeout 60 "$ANDROID_HOME/platform-tools/adb" "$@"; }
adb shell wm size 720x1560
adb shell wm density 280
adb shell cmd uimode night no
adb shell input keyevent 82
adb shell wm dismiss-keyguard
adb shell settings put system screen_off_timeout 600000
# The fresh emulator is still finishing setup after sys.boot_completed.
adb shell cmd package wait-for-handler --timeout 30000
if [[ ${1:-all} == account ]]; then
  # Keep fixtures off the network. Only report a fixed test name or a pass count.
  adb shell cmd connectivity airplane-mode enable
  (cd android/preview && sha256sum -c SHA256SUMS)
  adb install -t android/preview/AMDL-M3.apk
  adb install -t android/preview/AMDL-tests.apk
  timeout 150 "$ANDROID_HOME/platform-tools/adb" shell am instrument -w \
    -e m3IsolatedProvider true -e class dev.amdl.wrapper.ProviderTest \
    dev.amdl.mobile.preview.test/androidx.test.runner.AndroidJUnitRunner |
    tr -d '\r' | awk '
      /^[0-9]+\) [a-zA-Z0-9_]+\(dev\.amdl\.wrapper\.ProviderTest\)$/ {print}
      /^OK \(3 tests\)$/ {print "Wrapper Provider: " $0; ok=1}
      END {if (!ok) exit 1}
    '
  adb install -r -t android/AMDL-fixture.apk
  adb install -r -t android/AMDL-fixture-tests.apk
  timeout 150 "$ANDROID_HOME/platform-tools/adb" shell am instrument -w \
    -e class dev.amdl.mobile.AccountTest \
    dev.amdl.mobile.fixture.test/androidx.test.runner.AndroidJUnitRunner |
    tr -d '\r' | awk '
      /^[0-9]+\) (accountPageStateTracksOnlyVerifiedSessions|restoreAndLogoutNeverCreateASession|deniedAndCancelledLoginsCannotRestore|onlyCurrentValidAnswersOpenTheLibrary)\(dev\.amdl\.mobile\.AccountTest\)$/ {print}
      /^OK \(([4-9]|[1-9][0-9]+) tests\)$/ {print; ok=1}
      END {if (!ok) exit 1}
    '
  exit 0
fi

pkg=dev.amdl.mobile.preview
mkdir -p screens
adb install -r android/AMDL-M3.apk
adb install -r -t android/AMDL-tests.apk
adb shell cmd package compile -m speed -f "$pkg"
adb shell cmd package wait-for-handler --timeout 30000
trap 'timeout 10 "$ANDROID_HOME/platform-tools/adb" logcat -d -b events -s am_anr am_crash am_activity_launch_time || true' EXIT
if [[ ${1:-all} != layout ]]; then
timeout 150 "$ANDROID_HOME/platform-tools/adb" shell am instrument -w \
  -e class dev.amdl.mobile.AccountTest,dev.amdl.mobile.PlaybackTest \
  dev.amdl.mobile.preview.test/androidx.test.runner.AndroidJUnitRunner | tee screens/tests.txt
grep -Eq 'OK \([1-9][0-9]* tests?\)' screens/tests.txt
# On the disposable emulator only, seed one completed track. No fixture data in the APK.
python3 - <<'PY'
import wave
with wave.open("fixture.wav", "wb") as f:
    f.setparams((1,2,16000,0,"NONE","not compressed"))
    f.writeframes(bytes(16000 * 2 * 100))
PY
adb shell run-as "$pkg" mkdir -p files/music
adb push fixture.wav /data/local/tmp/fixture.wav
adb shell "cat /data/local/tmp/fixture.wav | run-as $pkg dd of=files/music/48c655e1-7e7e-49e9-8b29-19fb4b38dc3f bs=65536"
adb shell run-as "$pkg" wc -c files/music/48c655e1-7e7e-49e9-8b29-19fb4b38dc3f | grep -q '3200044'
fi
adb shell am start -W -n "$pkg/dev.amdl.mobile.MusicActivity"
screen() {
  sleep 3
  for n in {1..5}; do
    adb shell pidof "$pkg" || break
    if timeout 15 "$ANDROID_HOME/platform-tools/adb" shell uiautomator dump "/sdcard/$1.xml" &&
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
    if any(sys.argv[2] == node.get(k) for k in ('content-desc','text')):
        a,b,c,d=map(int,re.findall(r'\d+',node.get('bounds')))
        print((a+c)//2,(b+d)//2)
        break
else:
    raise SystemExit("Missing: "+sys.argv[2])
PY
)
  adb shell input tap $point
}
screen home "热门歌曲"
if [[ ${1:-all} != layout ]]; then
tap home "切换外观"
screen dark "热门歌曲"
tap dark "资料库"
screen library "导入音乐"
tap library "Apple Music 账号"
screen account "此版本未配置 MusicKit 认证组件和令牌服务"
if grep -qE '前往 Apple Music 授权|恢复已有会话|退出登录' screens/account.xml; then
  echo 'Unexpected authorization action in unconfigured preview'
  exit 1
fi
adb shell input keyevent 4
sleep 2
screen local "下载的音乐"
tap local "下载的音乐"
screen player "播放队列"
tap player "收藏"
tap player "歌词"
screen lyrics "选择 LRC 歌词"
adb shell input keyevent 4
sleep 2
adb shell input keyevent 4
screen restored "展开播放页"
tap restored "下载"
screen downloads "音频直链"
tap downloads "搜索"
screen search "执行搜索"
tap search "主页"
fi
if [[ ${1:-all} != playback ]]; then
# Start in the list margin to avoid activating a song on slow emulators.
adb shell input swipe 18 1020 18 530 550
screen scrolled "资料库"
adb shell settings put system font_scale 1.3
sleep 3
screen large "资料库"
adb shell settings put system font_scale 1.0
sleep 3
adb shell wm user-rotation lock 1
sleep 4
screen landscape "主页"
python3 - <<'PY'
import struct
with open("screens/landscape.png","rb") as f:
    w,h = struct.unpack(">II", f.read(24)[16:])
assert w > h, (w,h)
PY
adb shell wm user-rotation free
fi
