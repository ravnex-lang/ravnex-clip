#!/usr/bin/env bash
set -euo pipefail
adb install -r native-android/app/build/outputs/apk/debug/app-debug.apk
adb shell mkdir -p /sdcard/Android/data/com.ravnex.clip/files/Movies
adb push /tmp/ravnex-fixture.mp4 /sdcard/Android/data/com.ravnex.clip/files/Movies/ravnex-fixture.mp4
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity --ez ravnex_local_smoke true
success=0
last_size=-1
stable=0
for i in $(seq 1 120); do
  remote=$(adb shell find /sdcard/Android/data/com.ravnex.clip/files/Movies/RAVNEX_CLIP -name '*.mp4' 2>/dev/null | tr -d '\r' | head -1 || true)
  if [ -n "$remote" ]; then
    size=$(adb shell stat -c %s "$remote" 2>/dev/null | tr -dc '0-9' || true)
    size=${size:-0}
    if [ "$size" -gt 100000 ] && [ "$size" = "$last_size" ]; then stable=$((stable+1)); else stable=0; fi
    last_size=$size
    if [ "$stable" -ge 3 ]; then
      adb pull "$remote" /tmp/ravnex-android-output.mp4
      if ffprobe -v error -show_entries format=duration -of default=nw=1 /tmp/ravnex-android-output.mp4 >/tmp/ravnex-probe.txt 2>&1; then
        success=1
        break
      fi
      stable=0
    fi
  fi
  sleep 4
done
adb exec-out screencap -p > /tmp/ravnex-local-emulator.png
adb logcat -d -s AndroidRuntime:E > /tmp/ravnex-local-logcat.txt
if grep -q 'FATAL EXCEPTION' /tmp/ravnex-local-logcat.txt; then tail -100 /tmp/ravnex-local-logcat.txt; exit 1; fi
if [ "$success" -ne 1 ]; then
  echo 'OFFLINE MP4 EXPORT NOT VERIFIED'
  adb shell dumpsys activity activities | tail -70
  exit 1
fi
ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height -of default=nw=1 /tmp/ravnex-android-output.mp4
ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of default=nw=1 /tmp/ravnex-android-output.mp4
ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 /tmp/ravnex-android-output.mp4 | grep -x '1080,1920'
ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of default=nw=1 /tmp/ravnex-android-output.mp4 | grep -q 'aac'
echo 'OFFLINE_MP4_TEST_PASSED'