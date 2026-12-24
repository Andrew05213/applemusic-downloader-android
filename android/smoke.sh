#!/usr/bin/env bash
set -euo pipefail
pkg=dev.amdl.probe
adb install -r "${1:?APK path required}"
for run in 1 2; do
  adb shell am force-stop "$pkg"
  adb shell run-as "$pkg" rm -f files/result
  adb shell am start -W -n "$pkg/.MainActivity"
  result=""
  for i in {1..15}; do
    result=$(adb exec-out run-as "$pkg" cat files/result || true)
    [[ "$result" == PASS* || "$result" == FAIL* ]] && break
    sleep 1
  done
  echo "Launch $run: $result"
  [[ "$result" =~ ^PASS\ abi=(arm64-v8a|x86_64)\ page=[0-9]+\ uid=app\ io=ok\ api=[0-9]+$ ]]
  adb shell pidof "$pkg"
done
