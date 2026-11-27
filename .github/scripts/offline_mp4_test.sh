#!/usr/bin/env bash
set -euo pipefail

EVIDENCE_DIR=/tmp/ravnex-evidence
mkdir -p "$EVIDENCE_DIR"

echo "=== 1. Installing RAVNEX Clip V4 (v40) Debug & AndroidTest APKs ==="
adb install -r -g native-android/app/build/outputs/apk/debug/app-debug.apk
adb install -r -g native-android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

echo "=== 1b. Staging Realistic V4 Fixtures (Studio, 2-Speaker Podcast, 3-Person Group, Gaming HUD, Portrait 9:16, Tutorial, 17s) ==="
FIXTURES=(
  ravnex-fixture.mp4
  ravnex-podcast-2speaker.mp4
  ravnex-group-3person.mp4
  ravnex-gaming-hud.mp4
  ravnex-portrait-9x16.mp4
  ravnex-tutorial-screen.mp4
  ravnex-short-17s.mp4
)
for name in "${FIXTURES[@]}"; do
  adb push "/tmp/$name" "/data/local/tmp/$name"
done
adb shell "run-as com.ravnex.clip sh -c 'rm -rf files/ravnex_jobs files/RAVNEX_CLIP files/e2e_instrumented files/e2e && mkdir -p files/e2e'"
for name in "${FIXTURES[@]}"; do
  adb shell "cat /data/local/tmp/$name | run-as com.ravnex.clip sh -c 'cat > files/e2e/$name'"
done
adb shell "run-as com.ravnex.clip ls -lh files/e2e/"

echo "=== 2. Running V4 Instrumented Tests (Fixed-Size Subtitles, All 26 Presets, All 8 Aspect Ratios, 360p-1080p, 24-60 FPS, Multi-Scene Smart Crop & Multi-Ratio Covers) ==="
adb shell am instrument -w -r \
  -e class com.ravnex.clip.ClipEngineInstrumentedTest \
  com.ravnex.clip.test/androidx.test.runner.AndroidJUnitRunner | tee "$EVIDENCE_DIR/instrumented-test.log"

if grep -q 'FAILURES!!!' "$EVIDENCE_DIR/instrumented-test.log" || ! grep -q 'OK (' "$EVIDENCE_DIR/instrumented-test.log"; then
  echo "INSTRUMENTED TESTS FAILED"
  adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  cat "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  exit 1
fi

echo "=== 3. Pulling & Verifying EVERY Mandatory Format, Resolution & FPS MP4 with ffprobe + Extracting Visual Inspection Frames ==="
verify_mp4() {
  local tag="$1"
  local expected_aspect="$2"
  local target_fps="$3"
  local sample_sec="$4"
  local local_file="$EVIDENCE_DIR/verify_${tag}.mp4"
  adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_${tag}.mp4" > "$local_file"
  echo "--- ffprobe verify_${tag}.mp4 ---"
  ffprobe -v error -show_entries stream=codec_type,codec_name,width,height,display_aspect_ratio,sample_aspect_ratio,avg_frame_rate,r_frame_rate,color_space,color_transfer,color_primaries:format=duration,bit_rate,size -of default=nw=1 "$local_file" | tee "$EVIDENCE_DIR/probe_${tag}.txt"
  ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of csv=p=0 "$local_file" | grep -x 'h264'
  ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of csv=p=0 "$local_file" | grep -x 'aac'
  local dims avg_fps
  dims=$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$local_file")
  avg_fps=$(ffprobe -v error -select_streams v:0 -show_entries stream=avg_frame_rate -of csv=p=0 "$local_file")
  python3 - "$tag" "$dims" "$expected_aspect" "$avg_fps" "$target_fps" <<'PY'
import sys
tag, dims, exp_ar, avg_fps, target_fps = sys.argv[1], sys.argv[2], float(sys.argv[3]), sys.argv[4], float(sys.argv[5])
w, h = [int(x) for x in dims.split(',')]
num, den = avg_fps.split('/')
actual_fps = float(num) / float(den) if float(den) else 0.0
actual_ar = w / float(h)
print(f"[{tag}] {w}x{h} (AR={actual_ar:.4f}, expected={exp_ar:.4f}), FPS={actual_fps:.2f} (target={target_fps})")
assert w % 2 == 0 and h % 2 == 0, f"Odd dimensions on {tag}: {w}x{h}"
assert abs(actual_ar - exp_ar) <= 0.04, f"Aspect mismatch on {tag}: actual={actual_ar:.4f}, expected={exp_ar:.4f}"
assert abs(actual_fps - target_fps) <= 2.2, f"FPS mismatch on {tag}: actual={actual_fps:.2f}, target={target_fps}"
PY
  ffmpeg -hide_banner -loglevel error -y -ss "$sample_sec" -i "$local_file" -frames:v 1 "$EVIDENCE_DIR/frame_${tag}.png"
}

# 9:16 1080p @ 24, 30, 45, 60 FPS (V3 regression proof)
for fps in 24 30 45 60; do
  verify_mp4 "${fps}fps" "0.5625" "$fps" "1.8"
done

# All other mandatory aspect ratios at 1080p (or exact-aspect safe fallback)
verify_mp4 "ratio_16x9_30fps" "1.7778" "30" "1.8"
verify_mp4 "ratio_16x9_60fps" "1.7778" "60" "1.8"
verify_mp4 "ratio_1x1_30fps" "1.0000" "30" "1.8"
verify_mp4 "ratio_1x1_60fps" "1.0000" "60" "1.8"
verify_mp4 "ratio_4x5_30fps" "0.8000" "30" "1.8"
verify_mp4 "ratio_4x3_30fps" "1.3333" "30" "1.8"
verify_mp4 "ratio_3x4_30fps" "0.7500" "30" "1.8"
verify_mp4 "ratio_21x9_30fps" "2.3333" "30" "1.8"
verify_mp4 "ratio_original_portrait" "0.5625" "30" "1.8"
verify_mp4 "portrait_to_16x9_blur" "1.7778" "30" "1.8"

# Resolution tiers (720p, 480p, 360p)
verify_mp4 "res_720p_9x16" "0.5625" "30" "1.5"
verify_mp4 "res_480p_9x16" "0.5625" "30" "1.5"
verify_mp4 "res_360p_9x16" "0.5625" "30" "1.5"

# Multi-scene Smart Crop V4 renders (2-speaker split, 3-person group blur, gaming HUD, tutorial 16:9)
verify_mp4 "split_screen" "0.5625" "30" "1.8"
verify_mp4 "group3_blur_9x16" "0.5625" "30" "1.8"
verify_mp4 "gaming_facecam" "0.5625" "30" "1.8"
verify_mp4 "tutorial_16x9" "1.7778" "30" "1.8"

# Also extract short-cue frame (0.5s) vs long-cue frame (1.8s) from 30fps render to visually verify Fixed-Size consistency!
ffmpeg -hide_banner -loglevel error -y -ss 0.6 -i "$EVIDENCE_DIR/verify_30fps.mp4" -frames:v 1 "$EVIDENCE_DIR/frame_30fps_short_cue.png"
ffmpeg -hide_banner -loglevel error -y -ss 2.1 -i "$EVIDENCE_DIR/verify_30fps.mp4" -frames:v 1 "$EVIDENCE_DIR/frame_30fps_long_cue.png"

adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_clean_30fps.mp4" > "$EVIDENCE_DIR/verify_clean_30fps.mp4"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_cover.jpg" > "$EVIDENCE_DIR/verify_cover.jpg"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_cover_16x9.jpg" > "$EVIDENCE_DIR/verify_cover_16x9.jpg"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_cover_1x1.jpg" > "$EVIDENCE_DIR/verify_cover_1x1.jpg"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_subtitles.srt" > "$EVIDENCE_DIR/verify_subtitles.srt"
adb exec-out "run-as com.ravnex.clip cat files/e2e_instrumented/verify_subtitles.vtt" > "$EVIDENCE_DIR/verify_subtitles.vtt"
test -s "$EVIDENCE_DIR/verify_cover.jpg"
test -s "$EVIDENCE_DIR/verify_cover_16x9.jpg"
test -s "$EVIDENCE_DIR/verify_cover_1x1.jpg"
grep -q "WEBVTT" "$EVIDENCE_DIR/verify_subtitles.vtt"
grep -q "00:00:00,000 -->" "$EVIDENCE_DIR/verify_subtitles.srt"

echo "=== 3b. Measuring Objective Video Fidelity (FFmpeg SSIM & PSNR vs Equivalent Center Source Crop) ==="
ffmpeg -hide_banner -loglevel error -y -i /tmp/ravnex-fixture.mp4 -t 3.5 \
  -vf "crop=405:720:438:0,scale=1080:1920:flags=lanczos,fps=30" \
  -c:v libx264 -crf 12 -preset fast -pix_fmt yuv420p -an /tmp/ref_clean_30fps.mp4

ffmpeg -hide_banner -i "$EVIDENCE_DIR/verify_clean_30fps.mp4" -i /tmp/ref_clean_30fps.mp4 \
  -lavfi "[0:v]setpts=PTS-STARTPTS,trim=duration=3.0,fps=30,split[v0a][v0b];[1:v]setpts=PTS-STARTPTS,trim=duration=3.0,fps=30,split[v1a][v1b];[v0a][v1a]ssim=stats_file=$EVIDENCE_DIR/ssim_frames.log;[v0b][v1b]psnr=stats_file=$EVIDENCE_DIR/psnr_frames.log" \
  -f null - 2>&1 | tee "$EVIDENCE_DIR/video_quality_psnr_ssim.txt"

python3 - "$EVIDENCE_DIR/video_quality_psnr_ssim.txt" <<'PY'
import re, sys
txt = open(sys.argv[1], encoding="utf-8", errors="ignore").read()
m_ssim = re.search(r"All:([0-9.]+)", txt)
m_psnr = re.search(r"average:([0-9.]+)", txt)
assert m_ssim and m_psnr, f"Missing real finite SSIM/PSNR summary in log:\n{txt[-800:]}"
ssim = float(m_ssim.group(1))
psnr = float(m_psnr.group(1))
print(f"OBJECTIVE VIDEO FIDELITY: SSIM={ssim:.4f}, PSNR={psnr:.2f} dB")
assert ssim >= 0.90, f"SSIM too low ({ssim:.4f}) — unexpected video distortion/blur!"
assert psnr >= 28.0, f"PSNR too low ({psnr:.2f} dB) — excessive compression artifacting!"
PY

echo "=== 4. Running V4 Full App Multi-Clip + Re-Generation Exclude-Previous E2E (Pass 1 + Pass 2 on Spoken Turkish Studio Fixture) ==="
adb shell am force-stop com.ravnex.clip || true
adb logcat -c
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-fixture.mp4" \
  --es aspect_ratios "9:16" \
  --es resolution "1080p" \
  --ei clip_count 3 \
  --ei min_sec 10 \
  --ei max_sec 14 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous true \
  --ez run_second_pass true \
  --es report_name "e2e_v4_multipass.json"

found_mp=0
for i in $(seq 1 240); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v4_multipass.json" 2>/dev/null; then
    found_mp=1
    break
  fi
  sleep 4
done

adb exec-out screencap -p > "$EVIDENCE_DIR/emulator-v4-clips-screen.png"
adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W ClipPipeline:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-e2e-multipass.txt"

if grep -q 'FATAL EXCEPTION' "$EVIDENCE_DIR/logcat-e2e-multipass.txt"; then
  echo "FATAL EXCEPTION DETECTED"
  tail -n 100 "$EVIDENCE_DIR/logcat-e2e-multipass.txt"
  exit 1
fi
test "$found_mp" -eq 1

adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v4_multipass.json" > "$EVIDENCE_DIR/e2e_v4_multipass.json"
cat "$EVIDENCE_DIR/e2e_v4_multipass.json"

echo "=== 5. Pulling & Verifying V4 Pass 1 (3 Clips + SRT/VTT + Fixed-Size + CropMetrics) & Pass 2 (Re-Gen History Preserved) ==="
python3 - "$EVIDENCE_DIR/e2e_v4_multipass.json" "$EVIDENCE_DIR" <<'PY'
import json, subprocess, sys, os

report_path, out_dir = sys.argv[1], sys.argv[2]
with open(report_path, encoding="utf-8") as f:
    data = json.load(f)

assert data["versionCode"] == 40, f"Expected versionCode=40, got {data.get('versionCode')}"
p1 = data["pass1"]
p2 = data["pass2"]
assert len(p1) == 3, f"Expected 3 clips in pass1, got {len(p1)}"
assert data["historyJobsCount"] >= 2, f"Expected historyJobsCount >= 2 after re-gen, got {data['historyJobsCount']}"
assert len(p2) >= 1, f"Expected >= 1 fresh clip in pass2 re-generation, got {len(p2)}"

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
    assert c["subtitleSizingMode"] == "FIXED", f"Expected FIXED subtitle sizing, got {c.get('subtitleSizingMode')}"
    assert c["srtLength"] > 40 and c["vttLength"] > 40, f"Missing SRT/VTT on clip {idx}"
    assert c["hasSeo"] and c["seoTitle"], f"Missing SEO on clip {idx}"
    assert c["healthPassed"], f"Health check failed on clip {idx}"
    assert c["avSyncDriftMs"] <= 350, f"Excessive A/V drift on clip {idx}: {c['avSyncDriftMs']}ms"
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

print(f"V4_MULTIPASS_VERIFIED_OK (p1={len(p1)} clips, p2={len(p2)} clips, history={data['historyJobsCount']})")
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
    assert sub_px > 900, f"Clip {i} missing burned subtitles ({sub_px} px)"

print("DYNAMIC_STUDIO_CROP_AND_BURNED_SUBTITLES_VERIFIED_OK")
PY

echo "=== 6b. Running V4 Single-Job Multi-Format Batch E2E (9:16 + 16:9 + 1:1 Sharing ONE Analysis!) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-fixture.mp4" \
  --es aspect_ratios "9:16,16:9,1:1" \
  --es resolution "720p" \
  --ei clip_count 1 \
  --ei min_sec 10 \
  --ei max_sec 12 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous false \
  --ez run_second_pass false \
  --es report_name "e2e_v4_multiformat_batch.json"

found_mf=0
for i in $(seq 1 160); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v4_multiformat_batch.json" 2>/dev/null; then
    found_mf=1
    break
  fi
  sleep 3
done
test "$found_mf" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v4_multiformat_batch.json" > "$EVIDENCE_DIR/e2e_v4_multiformat_batch.json"
cat "$EVIDENCE_DIR/e2e_v4_multiformat_batch.json"

python3 - "$EVIDENCE_DIR/e2e_v4_multiformat_batch.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1], encoding="utf-8"))
clips = d["pass1"]
assert len(clips) == 3, f"Single-job 3-ratio batch must output 3 format variants, got {len(clips)}"
job_ids = {c["jobId"] for c in clips}
assert len(job_ids) == 1, f"All 3 format variants must belong to ONE shared job, got {job_ids}"
paths = {c["outputPath"] for c in clips}
assert len(paths) == 3, f"Filenames must NEVER collide across ratios: {paths}"
ratios = {c["aspectRatio"]: (c["width"], c["height"]) for c in clips}
assert ratios.get("9:16") == (720, 1280), f"Bad 9:16 720p dims: {ratios}"
assert ratios.get("16:9") == (1280, 720), f"Bad 16:9 720p dims: {ratios}"
assert ratios.get("1:1") == (720, 720), f"Bad 1:1 720p dims: {ratios}"
assert all(c["status"] == "READY" and c["healthPassed"] for c in clips)
print(f"SINGLE_JOB_MULTI_FORMAT_BATCH_VERIFIED_OK: {ratios}")
PY

echo "=== 7. Running Realistic 2-Speaker Podcast Studio E2E (Auto SPLIT_SCREEN + Face-Safe Cover) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-podcast-2speaker.mp4" \
  --es aspect_ratios "9:16" \
  --es content_type "PODCAST_INTERVIEW" \
  --es crop_mode "SMART_AUTO" \
  --ei clip_count 1 \
  --ei min_sec 10 \
  --ei max_sec 16 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous false \
  --ez run_second_pass false \
  --es report_name "e2e_v4_podcast2sp.json"

found_pod=0
for i in $(seq 1 120); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v4_podcast2sp.json" 2>/dev/null; then
    found_pod=1
    break
  fi
  sleep 3
done
test "$found_pod" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v4_podcast2sp.json" > "$EVIDENCE_DIR/e2e_v4_podcast2sp.json"
cat "$EVIDENCE_DIR/e2e_v4_podcast2sp.json"

python3 - "$EVIDENCE_DIR/e2e_v4_podcast2sp.json" "$EVIDENCE_DIR" <<'PY'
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
  --es aspect_ratios "9:16" \
  --ei clip_count 3 \
  --ei min_sec 10 \
  --ei max_sec 60 \
  --ei target_fps 30 \
  --ez with_subtitles true \
  --ez exclude_previous false \
  --ez allow_short false \
  --ez run_second_pass false \
  --es report_name "e2e_v4_short17s.json"

found_short=0
for i in $(seq 1 120); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v4_short17s.json" 2>/dev/null; then
    found_short=1
    break
  fi
  sleep 3
done
test "$found_short" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v4_short17s.json" > "$EVIDENCE_DIR/e2e_v4_short17s.json"
python3 - "$EVIDENCE_DIR/e2e_v4_short17s.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as f:
    d = json.load(f)
assert d["shortSourceWarning"], "17s source MUST trigger shortSourceWarning!"
assert len(d["pass1"]) == 1, f"17s source with 10-60s range must produce 1 honest clip, got {len(d['pass1'])}"
assert d["pass1"][0]["status"] == "READY"
assert d["pass1"][0]["durationMs"] >= 10000
print("SHORT_17S_10_60_GUARD_VERIFIED_OK")
PY

adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_e2e_test true \
  --es fixture_name "ravnex-short-17s.mp4" \
  --es aspect_ratios "9:16" \
  --ei clip_count 3 \
  --ei min_sec 30 \
  --ei max_sec 60 \
  --ei target_fps 30 \
  --ez with_subtitles false \
  --ez exclude_previous false \
  --ez allow_short false \
  --ez run_second_pass false \
  --es report_name "e2e_v4_short17s_strict30.json"

found_strict=0
for i in $(seq 1 60); do
  if adb shell "run-as com.ravnex.clip test -s files/e2e/e2e_v4_short17s_strict30.json" 2>/dev/null; then
    found_strict=1
    break
  fi
  sleep 2
done
test "$found_strict" -eq 1
adb exec-out "run-as com.ravnex.clip cat files/e2e/e2e_v4_short17s_strict30.json" > "$EVIDENCE_DIR/e2e_v4_short17s_strict30.json"
python3 - "$EVIDENCE_DIR/e2e_v4_short17s_strict30.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as f:
    d = json.load(f)
assert len(d["pass1"]) == 0, f"17s video with 30-60s strict guard MUST produce 0 out-of-range clips, got {len(d['pass1'])}"
print("SHORT_17S_STRICT_30S_REJECTION_VERIFIED_OK")
PY

echo "=== 9. Real 2-Version In-Place Emulator Upgrade Proof (v40 -> v41 Preserving Multi-Format History & V4 Subtitle Styles) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_upgrade_probe true \
  --es probe_phase "seed"
sleep 4
adb exec-out "run-as com.ravnex.clip cat files/e2e/upgrade_probe_seed.json" > "$EVIDENCE_DIR/upgrade_probe_v40_seed.json"
cat "$EVIDENCE_DIR/upgrade_probe_v40_seed.json"

# Install v41 IN-PLACE without uninstalling v40!
adb install -r /tmp/app-debug-v41.apk
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_upgrade_probe true \
  --es probe_phase "verify"
sleep 4
adb exec-out "run-as com.ravnex.clip cat files/e2e/upgrade_probe_verify.json" > "$EVIDENCE_DIR/upgrade_probe_v41_verify.json"
cat "$EVIDENCE_DIR/upgrade_probe_v41_verify.json"

python3 - "$EVIDENCE_DIR/upgrade_probe_v40_seed.json" "$EVIDENCE_DIR/upgrade_probe_v41_verify.json" <<'PY'
import json, sys
v40 = json.load(open(sys.argv[1], encoding="utf-8"))
v41 = json.load(open(sys.argv[2], encoding="utf-8"))
assert v40["versionCode"] == 40 and v40["foundSentinelJob"] and v40["foundSentinelStyle"], f"Seed failed: {v40}"
assert v41["versionCode"] == 41 and v41["foundSentinelJob"] and v41["foundSentinelStyle"] and v41["preservedAspectRatio"] and v41["preservedV4SubtitleStyle"], f"In-place upgrade lost V4 data: {v41}"
print("EMULATOR_IN_PLACE_UPGRADE_V40_TO_V41_DATA_PRESERVED_OK")
PY

echo "=== ALL V4 MULTI-FORMAT ANDROID E2E MP4, PODCAST, GROUP, GAMING, TUTORIAL, PSNR/SSIM & UPGRADE TESTS PASSED! ==="