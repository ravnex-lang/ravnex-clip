#!/usr/bin/env bash
set -euo pipefail
package=com.ravnex.clip
evidence=/tmp/ravnex-android-evidence
mkdir -p "$evidence"
collect_log() {
    adb logcat -d -v threadtime > "$evidence/logcat.txt"
    adb exec-out screencap -p > "$evidence/emulator.png"
}
trap collect_log EXIT
adb shell wm dismiss-keyguard
adb install -r native-android/app/build/outputs/apk/debug/app-debug.apk
adb install -r native-android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb push /tmp/ravnex-source.mp4 /data/local/tmp/ravnex-source.mp4
adb shell mkdir -p /sdcard/Download
adb push /tmp/ravnex-source.mp4 /sdcard/Download/ravnex-source.mp4
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/ravnex-source.mp4
adb shell am instrument -w -r -e class com.ravnex.clip.StudioFlowTest#galleryProductionAndOutputControls \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$evidence/gallery.txt"
grep -Fq 'OK (1 test)' "$evidence/gallery.txt"
project="$(adb shell run-as "$package" cat files/current-project | tr -d '\r\n')"
adb exec-out run-as "$package" cat "files/project-$project/project.json" > "$evidence/project.json"
while IFS= read -r id; do
    adb exec-out run-as "$package" cat "files/project-$project/$id.mp4" > "$evidence/$id.mp4"
done < <(jq -r '.clips[] | select(.ready).id' "$evidence/project.json")
adb exec-out cat /sdcard/Download/RAVNEX-CLIP.zip > "$evidence/RAVNEX-CLIP.zip"
python .github/scripts/verify_android_exports.py "$evidence"
adb shell am instrument -w -r -e class com.ravnex.clip.StudioFlowTest#httpsImportAndResolutionRejection \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee "$evidence/url.txt"
grep -Fq 'OK (1 test)' "$evidence/url.txt"
