#!/usr/bin/env bash
set -euo pipefail

EVIDENCE_DIR=/tmp/ravnex-evidence
mkdir -p "$EVIDENCE_DIR"

echo "=== 1. Installing RAVNEX Clip V3 (v30) Debug & AndroidTest APKs ==="
adb install -r -g native-android/app/build/outputs/apk/debug/app-debug.apk
adb install -r -g native-android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

echo "=== 1b. Staging Realistic Studio, 2-Speaker Podcast, Gaming HUD & 17s Fixtures via run-as ==="
for name in ravnex-fixture.mp4 ravnex-podcast-2speaker.mp4 ravnex-gaming-hud.mp4 ravnex-short-17s.mp4; do
  adb push "/tmp/$name" "/data/local/tmp/$name"
done
adb shell "run-as com.ravnex.clip sh -c 'rm -rf files/ravnex_jobs files/RAVNEX_CLIP files/e2e_instrumented files/e2e && mkdir -p files/e2e'"
for name in ravnex-fixture.mp4 ravnex-podcast-2speaker.mp4 ravnex-gaming-hud.mp4 ravnex-short-17s.mp4; do
  adb shell "cat /data/local/tmp/$name | run-as com.ravnex.clip sh -c 'cat > files/e2e/$name'"
done
adb shell "run-as com.ravnex.clip ls -lh files/e2e/"

echo "=== 2. Running V3 Instrumented Tests (Anti-Orphan 2-Line Subtitles, 24/30/45/60 FPS, 2-Speaker Split, Gaming Facecam, Clean PSNR/SSIM Render & Face-Safe Cover) ==="
adb shell am instrument -w -r \
  -e class com.ravnex.clip.ClipEngineInstrumentedTest \
  com.ravnex.clip.test/androidx.test.runner.AndroidJUnitRunner | tee "$EVIDENCE_DIR/instrumented-test.log"

if grep -q 'FAILURES!!!' "$EVIDENCE_DIR/instrumented-test.log" || ! grep -q 'OK (' "$EVIDENCE_DIR/instrumented-test.log"; then
  echo "INSTRUMENTED TESTS FAILED"
  adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  cat "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  exit 1
fi

echo "=== 3. Pulling & Verifying 24 / 30 / 45 / 60 FPS + SPLIT_SCREEN + GAMING_FACECAM MP4s, Cover JPG & PSNR/SSIM ==="
for fps in 24 30 45 60; do
  local_file="$EVIDENCE_DIR/verify_${fps}fps.mp4"
  adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_${fps}fps.mp4" > "$local_file"
  echo "--- ffprobe verify_${fps}fps.mp4 ---"
  ffprobe -v error -show_entries stream=codec_type,codec_name,width,height,avg_frame_rate,r_frame_rate,color_space,color_transfer,color_primaries:format=duration,bit_rate,size -of default=nw=1 "$local_file" | tee "$EVIDENCE_DIR/probe_${fps}fps.txt"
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

adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_split_screen.mp4" > "$EVIDENCE_DIR/verify_split_screen.mp4"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_gaming_facecam.mp4" > "$EVIDENCE_DIR/verify_gaming_facecam.mp4"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_clean_30fps.mp4" > "$EVIDENCE_DIR/verify_clean_30fps.mp4"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_cover.jpg" > "$EVIDENCE_DIR/verify_cover.jpg"

ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$EVIDENCE_DIR/verify_split_screen.mp4" | grep -x '1080,1920'
ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$EVIDENCE_DIR/verify_gaming_facecam.mp4" | grep -x '1080,1920'
ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$EVIDENCE_DIR/verify_split_screen.mp4" -frames:v 1 "$EVIDENCE_DIR/frame_split_screen.png"
ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$EVIDENCE_DIR/verify_gaming_facecam.mp4" -frames:v 1 "$EVIDENCE_DIR/frame_gaming_facecam.png"
test -s "$EVIDENCE_DIR/verify_cover.jpg"

echo "=== 3b. Measuring Objective Video Fidelity (FFmpeg SSIM & PSNR vs Equivalent Center Source Crop) ==="
# Reference crop matching verify_clean_30fps.mp4 (center 9:16 crop of 1280x720 -> 405x720 -> scaled to 1080x1920 at 30fps, 0..3.5s)
ffmpeg -hide_banner -loglevel error -y -i /tmp/ravnex-fixture.mp4 -t 3.5 \
  -vf "crop=405:720:438:0,scale=1080:1920:flags=lanczos,fps=30" \
  -c:v libx264 -crf 12 -preset fast -pix_fmt yuv420p -an /tmp/ref_clean_30fps.mp4

ffmpeg -hide_banner -i "$EVIDENCE_DIR/verify_clean_30fps.mp4" -i /tmp/ref_clean_30fps.mp4 \
  -lavfi "[0:v]setpts=PTS-STARTPTS,trim=duration=3.0,fps=30[v0];[1:v]setpts=PTS-STARTPTS,trim=duration=3.0,fps=30[v1];[v0][v1]ssim=stats_file=$EVIDENCE_DIR/ssim_frames.log;[v0][v1]psnr=stats_file=$EVIDENCE_DIR/psnr_frames.log" \
  -f null - 2>&1 | tee "$EVIDENCE_DIR/video_quality_psnr_ssim.txt"

python3 - "$EVIDENCE_DIR/video_quality_psnr_ssim.txt" <<'PY'
import re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
m_ssim = re.search(r"All:([0-9.]+)", txt)
m_psnr = re.search(r"average:([0-9.]+|inf)", txt)
assert m_ssim and m_psnr, f"Missing SSIM/PSNR summary in log:\n{txt[-800:]}"
ssim = float(m_ssim.group(1))
psnr = 99.0 if m_psnr.group(1) == "inf" else float(m_psnr.group(1))
print(f"OBJECTIVE VIDEO FIDELITY: SSIM={ssim:.4f}, PSNR={psnr:.2f} dB")
assert ssim >= 0.88, f"SSIM too low ({ssim:.4f}) — unexpected video distortion/blur!"
assert psnr >= 26.0, f"PSNR too low ({psnr:.2f} dB) — excessive compression artifacting!"
PY

echo "=== 4. Running V3 Full App Multi-Clip + Re-Generation Exclude-Previous E2E (Pass 1 + Pass 2 on Spoken Turkish Studio Fixture) ==="
adb shell am force-stop com.ravnex.clip || true
adb logcat -c
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-fixture.mp4" \
  --ei clip_count 3 \
  --ei min_sec 10 \
  --ei max_sec 14 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous true \
  --ez run_second_pass true \
  --es report_name "e2e_v3_multipass.json"

found_mp=0
for i in $(seq 1 240); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v3_multipass.json" 2>/dev/null; then
    found_mp=1
    break
  fi
  sleep 4
done

adb exec-out screencap -p > "$EVIDENCE_DIR/emulator-v3-clips-screen.png"
adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W ClipPipeline:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-e2e-multipass.txt"

if grep -q 'FATAL EXCEPTION' "$EVIDENCE_DIR/logcat-e2e-multipass.txt"; then
  echo "FATAL EXCEPTION DETECTED"
  tail -n 100 "$EVIDENCE_DIR/logcat-e2e-multipass.txt"
  exit 1
fi
test "$found_mp" -eq 1

adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v3_multipass.json" > "$EVIDENCE_DIR/e2e_v3_multipass.json"
cat "$EVIDENCE_DIR/e2e_v3_multipass.json"

echo "=== 5. Pulling & Verifying V3 Pass 1 (3 Clips + CropMetrics + A/V Sync + Covers + SEO) & Pass 2 (Re-Gen History Preserved & Distinct) ==="
python3 - "$EVIDENCE_DIR/e2e_v3_multipass.json" "$EVIDENCE_DIR" <<'PY'
import json, subprocess, sys, os

report_path, out_dir = sys.argv[1], sys.argv[2]
with open(report_path, encoding="utf-8") as f:
    data = json.load(f)

assert data["versionCode"] == 30, f"Expected versionCode=30, got {data.get('versionCode')}"
p1 = data["pass1"]
p2 = data["pass2"]
assert len(p1) == 3, f"Expected 3 clips in pass1, got {len(p1)}"
assert data["historyJobsCount"] >= 2, f"Expected historyJobsCount >= 2 after re-gen, got {data['historyJobsCount']}"
assert len(p2) >= 1, f"Expected >= 1 fresh clip in pass2 re-generation, got {len(p2)}"

# Verify <= 100ms overlap between clips in Pass 1
for i in range(len(p1) - 1):
    ov = p1[i]["endMs"] - p1[i + 1]["startMs"]
    assert ov <= 100, f"Pass1 clips {i+1} & {i+2} overlap by {ov}ms (>100ms)"

p1_job = p1[0]["jobId"]
p2_job = p2[0]["jobId"]
assert p1_job != p2_job and p1_job and p2_job, f"Distinct jobIds required: {p1_job} vs {p2_job}"

def pull_app_file(abs_path, dest):
    rel = abs_path.split("/files/", 1)[1]
    with open(dest, "wb") as out:
        subprocess.check_call(["adb", "exec-out", f"run-as com.ravnex.clip cat 'files/{rel}'"], stdout=out)

for idx, c in enumerate(p1, 1):
    assert c["status"] == "READY", f"Pass1 clip {idx} not READY: {c}"
    assert c["width"] == 1080 and c["height"] == 1920, f"Bad dims: {c}"
    assert c["hasSeo"] and c["seoTitle"], f"Missing SEO on clip {idx}"
    assert c["healthPassed"], f"Health check failed on clip {idx}"
    assert c["avSyncDriftMs"] <= 350, f"Excessive A/V drift on clip {idx}: {c['avSyncDriftMs']}ms"
    assert c["renderDurationMs"] > 0, f"Missing renderDurationMs on clip {idx}"
    cm = c.get("cropMetrics")
    assert cm is not None and cm["faceInFrameRatio"] >= 0.80, f"Low faceInFrameRatio on clip {idx}: {cm}"
    mp4_local = os.path.join(out_dir, f"e2e_p1_clip_{idx}.mp4")
    cov_local = os.path.join(out_dir, f"e2e_p1_cover_{idx}.jpg")
    pull_app_file(c["outputPath"], mp4_local)
    pull_app_file(c["coverPath"], cov_local)
    assert os.path.getsize(mp4_local) > 80_000
    assert os.path.getsize(cov_local) > 8_000
    subprocess.check_call([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-ss", "4.5", "-i", mp4_local, "-frames:v", "1",
        os.path.join(out_dir, f"e2e_p1_clip_{idx}_frame.png")
    ])

for idx, c in enumerate(p2, 1):
    assert c["status"] == "READY", f"Pass2 clip {idx} not READY"
    mp4_local = os.path.join(out_dir, f"e2e_p2_clip_{idx}.mp4")
    pull_app_file(c["outputPath"], mp4_local)
    assert os.path.getsize(mp4_local) > 80_000

print(f"V3_MULTIPASS_VERIFIED_OK (p1={len(p1)} clips, p2={len(p2)} clips, history={data['historyJobsCount']})")
PY

echo "=== 6. Verifying Dynamic Studio Crop (Left Cool vs Right Warm) & Burned Turkish Subtitles ==="
python3 - "$EVIDENCE_DIR/e2e_p1_clip_1_frame.png" "$EVIDENCE_DIR/e2e_p1_clip_2_frame.png" "$EVIDENCE_DIR/e2e_p1_clip_3_frame.png" <<'PY'
import sys
from PIL import Image

def avg_top_rgb(path):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    px = list(im.crop((0, 0, w, int(h * 0.14))).getdata())
    return tuple(sum(p[c] for p in px) / len(px) for c in range(3))

def count_bright_subtitle_pixels(path):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    px = list(im.crop((int(w * 0.06), int(h * 0.62), int(w * 0.94), int(h * 0.90))).getdata())
    return sum(1 for (r, g, b) in px if (r > 215 and g > 205))

c1 = avg_top_rgb(sys.argv[1])
c2 = avg_top_rgb(sys.argv[2])
print(f"Clip 1 top-bg RGB={tuple(round(v,1) for v in c1)} (left cool studio wash)")
print(f"Clip 2 top-bg RGB={tuple(round(v,1) for v in c2)} (right warm studio wash)")
assert (c1[2] - c1[0]) > (c2[2] - c2[0]) + 15, f"Expected Clip 1 cooler/left than Clip 2 warm/right: c1={c1}, c2={c2}"

for i, p in enumerate(sys.argv[1:], 1):
    sub_px = count_bright_subtitle_pixels(p)
    print(f"Clip {i} burned subtitle pixels in bottom safe zone = {sub_px}")
    assert sub_px > 1200, f"Clip {i} missing burned subtitles ({sub_px} px)"

print("DYNAMIC_STUDIO_CROP_AND_BURNED_SUBTITLES_VERIFIED_OK")
PY

echo "=== 7. Running Realistic 2-Speaker Podcast Studio E2E (Auto SPLIT_SCREEN + Face-Safe Cover) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-podcast-2speaker.mp4" \
  --es content_type "PODCAST_INTERVIEW" \
  --es crop_mode "SMART_AUTO" \
  --ei clip_count 1 \
  --ei min_sec 10 \
  --ei max_sec 16 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous false \
  --ez run_second_pass false \
  --es report_name "e2e_v3_podcast2sp.json"

found_pod=0
for i in $(seq 1 120); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v3_podcast2sp.json" 2>/dev/null; then
    found_pod=1
    break
  fi
  sleep 3
done
test "$found_pod" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v3_podcast2sp.json" > "$EVIDENCE_DIR/e2e_v3_podcast2sp.json"
cat "$EVIDENCE_DIR/e2e_v3_podcast2sp.json"

python3 - "$EVIDENCE_DIR/e2e_v3_podcast2sp.json" "$EVIDENCE_DIR" <<'PY'
import json, subprocess, sys, os
with open(sys.argv[1], encoding="utf-8") as f:
    d = json.load(f)
c = d["pass1"][0]
assert c["status"] == "READY"
assert c["resolvedCropMode"] == "SPLIT_SCREEN", f"Expected auto SPLIT_SCREEN on 2-speaker podcast, got {c['resolvedCropMode']}"
assert c["cropMetrics"]["faceInFrameRatio"] >= 0.85, f"Expected >=0.85 faceInFrameRatio, got {c['cropMetrics']}"
rel_mp4 = c["outputPath"].split("/files/", 1)[1]
rel_cov = c["coverPath"].split("/files/", 1)[1]
mp4_out = os.path.join(sys.argv[2], "e2e_podcast_split.mp4")
cov_out = os.path.join(sys.argv[2], "e2e_podcast_cover.jpg")
with open(mp4_out, "wb") as o: subprocess.check_call(["adb", "exec-out", f"run-as com.ravnex.clip cat 'files/{rel_mp4}'"], stdout=o)
with open(cov_out, "wb") as o: subprocess.check_call(["adb", "exec-out", f"run-as com.ravnex.clip cat 'files/{rel_cov}'"], stdout=o)
subprocess.check_call(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-ss", "3.0", "-i", mp4_out, "-frames:v", "1", os.path.join(sys.argv[2], "e2e_podcast_split_frame.png")])
print("PODCAST_2SPEAKER_AUTO_SPLIT_SCREEN_VERIFIED_OK")
PY

echo "=== 8. Running Short-Source (17s) Strict Guard Verification (Both 10-60s & 30-60s Rejection) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-short-17s.mp4" \
  --ei clip_count 3 \
  --ei min_sec 10 \
  --ei max_sec 60 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous false \
  --ez allow_short false \
  --ez run_second_pass false \
  --es report_name "e2e_v3_short17s.json"

found_short=0
for i in $(seq 1 120); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v3_short17s.json" 2>/dev/null; then
    found_short=1
    break
  fi
  sleep 3
done
test "$found_short" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v3_short17s.json" > "$EVIDENCE_DIR/e2e_v3_short17s.json"
python3 - "$EVIDENCE_DIR/e2e_v3_short17s.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as f:
    d = json.load(f)
assert d["shortSourceWarning"], "17s source MUST trigger shortSourceWarning!"
assert len(d["pass1"]) == 1, f"17s source with 10-60s range must produce 1 honest clip, got {len(d['pass1'])}"
assert d["pass1"][0]["status"] == "READY"
assert d["pass1"][0]["durationMs"] >= 10000
print("SHORT_17S_10_60_GUARD_VERIFIED_OK")
PY

# Strict out-of-range test: 17s video with 30-60s range & allow_short=false MUST produce 0 clips (never silent out-of-range!)
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-short-17s.mp4" \
  --ei clip_count 3 \
  --ei min_sec 30 \
  --ei max_sec 60 \
  --ei target_fps 30 \
  --ez with_subtitles false \
  --ez exclude_previous false \
  --ez allow_short false \
  --ez run_second_pass false \
  --es report_name "e2e_v3_short17s_strict30.json"

found_strict=0
for i in $(seq 1 60); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v3_short17s_strict30.json" 2>/dev/null; then
    found_strict=1
    break
  fi
  sleep 2
done
test "$found_strict" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v3_short17s_strict30.json" > "$EVIDENCE_DIR/e2e_v3_short17s_strict30.json"
python3 - "$EVIDENCE_DIR/e2e_v3_short17s_strict30.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as f:
    d = json.load(f)
assert len(d["pass1"]) == 0, f"17s video with 30-60s strict guard MUST produce 0 out-of-range clips, got {len(d['pass1'])}"
print("SHORT_17S_STRICT_30S_REJECTION_VERIFIED_OK")
PY

echo "=== 9. Real 2-Version In-Place Emulator Upgrade Proof (v30 -> v31 Preserving History & Custom Styles) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_upgrade_probe true \
  --es probe_phase "seed"
sleep 4
adb exec-out "run-as com.ravnex.clip cat files/e2e/upgrade_probe_seed.json" > "$EVIDENCE_DIR/upgrade_probe_v30_seed.json"
cat "$EVIDENCE_DIR/upgrade_probe_v30_seed.json"

# Install v31 IN-PLACE without uninstalling v30!
adb install -r /tmp/app-debug-v31.apk
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_upgrade_probe true \
  --es probe_phase "verify"
sleep 4
adb exec-out "run-as com.ravnex.clip cat files/e2e/upgrade_probe_verify.json" > "$EVIDENCE_DIR/upgrade_probe_v31_verify.json"
cat "$EVIDENCE_DIR/upgrade_probe_v31_verify.json"

python3 - "$EVIDENCE_DIR/upgrade_probe_v30_seed.json" "$EVIDENCE_DIR/upgrade_probe_v31_verify.json" <<'PY'
import json, sys
v30 = json.load(open(sys.argv[1], encoding="utf-8"))
v31 = json.load(open(sys.argv[2], encoding="utf-8"))
assert v30["versionCode"] == 30 and v30["foundSentinelJob"] and v30["foundSentinelStyle"], f"Seed failed: {v30}"
assert v31["versionCode"] == 31 and v31["foundSentinelJob"] and v31["foundSentinelStyle"], f"In-place upgrade lost data: {v31}"
print("EMULATOR_IN_PLACE_UPGRADE_V30_TO_V31_DATA_PRESERVED_OK")
PY

echo "=== ALL V3 ANDROID E2E MP4, PODCAST, GAMING, PSNR/SSIM & UPGRADE TESTS PASSED! ==="