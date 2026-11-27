#!/usr/bin/env bash
set -euo pipefail

EVIDENCE_DIR=/tmp/ravnex-evidence
mkdir -p "$EVIDENCE_DIR"

echo "=== 1. Installing RAVNEX Clip Debug & AndroidTest APKs ==="
adb install -r -g native-android/app/build/outputs/apk/debug/app-debug.apk
adb install -r -g native-android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

echo "=== 1b. Staging 40s Moving-Face H.264/AAC Fixture via run-as (Android 11+ Scoped Storage Safe) ==="
adb push /tmp/ravnex-fixture.mp4 /data/local/tmp/ravnex-fixture.mp4
adb shell "run-as com.ravnex.clip sh -c 'rm -rf files/RAVNEX_CLIP files/e2e_instrumented files/e2e && mkdir -p files/e2e'"
adb shell "cat /data/local/tmp/ravnex-fixture.mp4 | run-as com.ravnex.clip sh -c 'cat > files/e2e/ravnex-fixture.mp4'"
adb shell "run-as com.ravnex.clip ls -lh files/e2e/ravnex-fixture.mp4"

echo "=== 2. Running Instrumented Tests (Turkish Subtitle Pixel Symmetry + 24/30/45/60 FPS 1080p Render) ==="
adb shell am instrument -w -r \
  -e class com.ravnex.clip.ClipEngineInstrumentedTest \
  com.ravnex.clip.test/androidx.test.runner.AndroidJUnitRunner | tee "$EVIDENCE_DIR/instrumented-test.log"

if grep -q 'FAILURES!!!' "$EVIDENCE_DIR/instrumented-test.log" || ! grep -q 'OK (' "$EVIDENCE_DIR/instrumented-test.log"; then
  echo "INSTRUMENTED TESTS FAILED"
  adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  cat "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  exit 1
fi

echo "=== 3. Pulling & Verifying 24 / 30 / 45 / 60 FPS Exported MP4s with ffprobe ==="
for fps in 24 30 45 60; do
  local_file="$EVIDENCE_DIR/verify_${fps}fps.mp4"
  adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_${fps}fps.mp4" > "$local_file"
  echo "--- ffprobe verify_${fps}fps.mp4 ---"
  ffprobe -v error -show_entries stream=codec_type,codec_name,width,height,avg_frame_rate,r_frame_rate:format=duration,bit_rate,size -of default=nw=1 "$local_file" | tee "$EVIDENCE_DIR/probe_${fps}fps.txt"
  ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$local_file" | grep -x '1080,1920'
  ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of csv=p=0 "$local_file" | grep -x 'h264'
  ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of csv=p=0 "$local_file" | grep -x 'aac'
  avg_fps=$(ffprobe -v error -select_streams v:0 -show_entries stream=avg_frame_rate -of csv=p=0 "$local_file")
  python3 - "$avg_fps" "$fps" <<'PY'
import sys
num, den = sys.argv[1].split('/')
actual = float(num) / float(den) if float(den) else 0.0
target = float(sys.argv[2])
print(f"Target FPS={target}, Actual MP4 avg_frame_rate={actual:.2f}")
assert abs(actual - target) <= 2.0, f"FPS mismatch: target={target}, actual={actual:.2f}"
PY
  ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$local_file" -frames:v 1 "$EVIDENCE_DIR/frame_${fps}fps.png"
done

echo "=== 4. Running Full App Multi-Clip E2E Pipeline (3 Clips, 1080x1920, 30 FPS, Dynamic Crop + Turkish Subtitles) ==="
adb shell am force-stop com.ravnex.clip || true
adb logcat -c
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --ei clip_count 3 \
  --ei min_sec 10 \
  --ei max_sec 15 \
  --ei target_fps 30 \
  --ez with_subtitles true

found=0
prev_sig=""
stable=0
for i in $(seq 1 210); do
  files=$(adb shell "run-as com.ravnex.clip sh -c 'ls files/RAVNEX_CLIP/*.mp4 2>/dev/null'" | tr -d '\r' | sort || true)
  count=$(echo "$files" | grep -c '\.mp4$' || true)
  if [ "$count" -ge 3 ]; then
    sig=""
    all_big=1
    for f in $files; do
      sz=$(adb shell "run-as com.ravnex.clip stat -c %s '$f' 2>/dev/null" | tr -dc '0-9' || echo 0)
      sz=${sz:-0}
      sig="${sig}${f}:${sz};"
      if [ "$sz" -lt 100000 ]; then all_big=0; fi
    done
    if [ "$all_big" -eq 1 ] && [ "$sig" = "$prev_sig" ]; then
      stable=$((stable + 1))
    else
      stable=0
    fi
    prev_sig="$sig"
    if [ "$stable" -ge 3 ]; then
      found=1
      break
    fi
  fi
  sleep 4
done

adb exec-out screencap -p > "$EVIDENCE_DIR/emulator-clips-screen.png"
adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W ClipPipeline:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-e2e.txt"

if grep -q 'FATAL EXCEPTION' "$EVIDENCE_DIR/logcat-e2e.txt"; then
  echo "FATAL EXCEPTION DETECTED"
  tail -n 100 "$EVIDENCE_DIR/logcat-e2e.txt"
  exit 1
fi

if [ "$found" -ne 1 ]; then
  echo "MULTI-CLIP E2E DID NOT PRODUCE 3 CLIPS"
  adb shell "run-as com.ravnex.clip ls -la files/RAVNEX_CLIP" || true
  tail -n 100 "$EVIDENCE_DIR/logcat-e2e.txt"
  exit 1
fi

echo "=== 5. Pulling & Verifying ALL 3 Exported Clips + Dynamic Smart Crop + Burned Turkish Subtitles ==="
idx=0
for remote in $(adb shell "run-as com.ravnex.clip sh -c 'ls files/RAVNEX_CLIP/*.mp4 2>/dev/null'" | tr -d '\r' | sort); do
  idx=$((idx + 1))
  out="$EVIDENCE_DIR/e2e_clip_${idx}.mp4"
  adb exec-out "run-as com.ravnex.clip cat '$remote'" > "$out"
  echo "--- ffprobe e2e_clip_${idx}.mp4 ---"
  ffprobe -v error -show_entries stream=codec_type,codec_name,width,height,avg_frame_rate:format=duration,bit_rate,size -of default=nw=1 "$out" | tee "$EVIDENCE_DIR/probe_clip_${idx}.txt"
  ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$out" | grep -x '1080,1920'
  ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of csv=p=0 "$out" | grep -x 'h264'
  ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of csv=p=0 "$out" | grep -x 'aac'
  dur=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$out")
  python3 - "$dur" "$idx" <<'PY'
import sys
d = float(sys.argv[1])
print(f"Clip #{sys.argv[2]} duration={d:.2f}s")
assert d >= 9.0, f"Clip too short: {d}s"
PY
  ffmpeg -hide_banner -loglevel error -y -ss 5.0 -i "$out" -frames:v 1 "$EVIDENCE_DIR/e2e_clip_${idx}_frame.png"
done

echo "=== 6. Verifying Dynamic Crop Tracked Left (Blue Panel) vs Right (Warm Panel) & Burned Subtitles ==="
python3 - "$EVIDENCE_DIR/e2e_clip_1_frame.png" "$EVIDENCE_DIR/e2e_clip_2_frame.png" "$EVIDENCE_DIR/e2e_clip_3_frame.png" <<'PY'
import sys
from PIL import Image

def avg_top_rgb(path):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    px = list(im.crop((0, 0, w, int(h * 0.14))).getdata())
    r = sum(p[0] for p in px) / len(px)
    g = sum(p[1] for p in px) / len(px)
    b = sum(p[2] for p in px) / len(px)
    return r, g, b

def count_bright_subtitle_pixels(path):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    # Bottom subtitle safe zone: y in [65%..87%], centered horizontally [10%..90%]
    px = list(im.crop((int(w * 0.10), int(h * 0.65), int(w * 0.90), int(h * 0.87))).getdata())
    return sum(1 for (r, g, b) in px if r > 220 and g > 220 and b > 220)

c1 = avg_top_rgb(sys.argv[1])
c2 = avg_top_rgb(sys.argv[2])
print(f"Clip 1 top-bg RGB={tuple(round(v,1) for v in c1)} (left blue panel expected)")
print(f"Clip 2 top-bg RGB={tuple(round(v,1) for v in c2)} (right warm panel expected)")
assert c1[2] > c1[0] + 15, f"Clip 1 did not track left subject (RGB={c1})"
assert c2[0] > c2[2] + 15, f"Clip 2 did not track right subject (RGB={c2})"

for i, p in enumerate(sys.argv[1:], 1):
    white_px = count_bright_subtitle_pixels(p)
    print(f"Clip {i} burned white subtitle pixels in bottom safe zone = {white_px}")
    assert white_px > 1500, f"Clip {i} missing burned subtitles in frame ({white_px} px)"

print("DYNAMIC_SMART_CROP_AND_SUBTITLES_VERIFIED_OK")
PY

echo "=== ALL ANDROID E2E MP4 TESTS PASSED (3 CLIPS + 24/30/45/60 FPS + DYNAMIC CROP + TURKISH SUBTITLES) ==="