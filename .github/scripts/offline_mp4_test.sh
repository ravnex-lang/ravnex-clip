#!/usr/bin/env bash
set -euo pipefail

SUITE_MODE="${1:-all}"
EVIDENCE_DIR=/tmp/ravnex-evidence
mkdir -p "$EVIDENCE_DIR"
echo "=== RAVNEX Clip V4.2 AI Director E2E Suite Mode: $SUITE_MODE ==="

echo "=== 1. Installing RAVNEX Clip V4.2 (v42) Debug & AndroidTest APKs ==="
adb install -r -g native-android/app/build/outputs/apk/debug/app-debug.apk
if [ "$SUITE_MODE" != "app_flows" ]; then
  adb install -r -g native-android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
fi

echo "=== 1b. Staging Realistic V4.2 Director, VFR, SAR & Regression Fixtures ==="
case "$SUITE_MODE" in
  app_flows)
    FIXTURES=(ravnex-fixture.mp4 ravnex-podcast-2speaker.mp4 ravnex-short-17s.mp4)
    ;;
  director)
    FIXTURES=(ravnex-director-v42.mp4 ravnex-vfr-cut-v42.mp4 ravnex-sar-anamorphic-v42.mp4)
    ;;
  v41_multiscene)
    FIXTURES=(ravnex-multiscene-v41.mp4 ravnex-rotated90.mp4)
    ;;
  formats_psnr)
    FIXTURES=(ravnex-fixture.mp4 ravnex-podcast-2speaker.mp4 ravnex-group-3person.mp4 ravnex-gaming-hud.mp4 ravnex-portrait-9x16.mp4 ravnex-tutorial-screen.mp4 ravnex-short-17s.mp4)
    ;;
  real_footage_ab)
    FIXTURES=()
    for name in real_cinema_cuts.mp4 real_dialogue_bridge.mp4 real_panel_passerby.mp4 real_panel_6person.mp4 real_cinema_walking.mp4 real_burned_sub_source.mp4; do
      if [ -s "/tmp/$name" ]; then
        FIXTURES+=("$name")
      fi
    done
    ;;
  *)
    FIXTURES=(
      ravnex-fixture.mp4
      ravnex-podcast-2speaker.mp4
      ravnex-group-3person.mp4
      ravnex-gaming-hud.mp4
      ravnex-portrait-9x16.mp4
      ravnex-tutorial-screen.mp4
      ravnex-short-17s.mp4
      ravnex-multiscene-v41.mp4
      ravnex-rotated90.mp4
      ravnex-director-v42.mp4
      ravnex-vfr-cut-v42.mp4
      ravnex-sar-anamorphic-v42.mp4
    )
    ;;
esac
for name in "${FIXTURES[@]}"; do
  adb push "/tmp/$name" "/data/local/tmp/$name"
done
adb shell "run-as com.ravnex.clip sh -c 'rm -rf files/ravnex_jobs files/RAVNEX_CLIP files/e2e_instrumented files/e2e_v41 files/e2e_v42 files/e2e_real_ab files/e2e && mkdir -p files/e2e'"
for name in "${FIXTURES[@]}"; do
  adb shell "cat /data/local/tmp/$name | run-as com.ravnex.clip sh -c 'cat > files/e2e/$name'"
done
adb shell "run-as com.ravnex.clip ls -lh files/e2e/"

if [ "$SUITE_MODE" != "app_flows" ]; then
INSTR_CLASS="com.ravnex.clip.ClipEngineInstrumentedTest"
case "$SUITE_MODE" in
  director)
    INSTR_CLASS="com.ravnex.clip.ClipEngineInstrumentedTest#v42DirectorShotAccuracyPtsSyncCfrVfrSarAndV41VsV42AbComparison,com.ravnex.clip.ClipEngineInstrumentedTest#subtitleRendererCentersEveryTurkishLineIndependentlyKeepsFixedFontSizeAndRendersAll26Presets"
    ;;
  v41_multiscene)
    INSTR_CLASS="com.ravnex.clip.ClipEngineInstrumentedTest#v41FiveMultiSceneClipsThreeRatiosRotatedCustomAndLegacyComparison"
    ;;
  formats_psnr)
    INSTR_CLASS="com.ravnex.clip.ClipEngineInstrumentedTest#renderEngineExportsAllMandatoryFormatsResolutionsFpsScenesAndMultiRatioCovers"
    ;;
  real_footage_ab)
    INSTR_CLASS="com.ravnex.clip.ClipEngineInstrumentedTest#v42RealFootageCinemaInterviewPanelAbComparison"
    ;;
esac
echo "=== 2. Running Instrumented Suite ($SUITE_MODE): $INSTR_CLASS ==="
adb shell am instrument -w -r \
  -e class "$INSTR_CLASS" \
  com.ravnex.clip.test/androidx.test.runner.AndroidJUnitRunner | tee "$EVIDENCE_DIR/instrumented-test.log"

if grep -q 'FAILURES!!!' "$EVIDENCE_DIR/instrumented-test.log" || ! grep -q 'OK (' "$EVIDENCE_DIR/instrumented-test.log"; then
  echo "INSTRUMENTED TESTS FAILED"
  adb logcat -d -s AndroidRuntime:E ClipRenderEngine:W SmartCropEngine:W > "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  cat "$EVIDENCE_DIR/logcat-instrumented-fail.txt"
  exit 1
fi

if [ "$SUITE_MODE" = "formats_psnr" ] || [ "$SUITE_MODE" = "instrumented" ] || [ "$SUITE_MODE" = "all" ]; then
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
fi

if [ "$SUITE_MODE" = "v41_multiscene" ] || [ "$SUITE_MODE" = "instrumented" ] || [ "$SUITE_MODE" = "all" ]; then
echo "=== 3c. Pulling & Verifying V4.1 15 Multi-Scene MP4s (5 Clips x 3 Ratios), Custom 960x1200, Rotated 90-Deg, Bitrate Profiles, V4 vs V4.1 Contact Sheets & Independent Ground-Truth Checks ==="
mkdir -p "$EVIDENCE_DIR/v41"
adb exec-out "run-as com.ravnex.clip cat files/e2e_v41/v41_crop_debug_trace.json" > "$EVIDENCE_DIR/v41_crop_debug_trace.json"
test -s "$EVIDENCE_DIR/v41_crop_debug_trace.json"

pull_and_probe_v41() {
  local fname="$1"
  local exp_w="$2"
  local exp_h="$3"
  local local_mp4="$EVIDENCE_DIR/v41/$fname"
  adb exec-out "run-as com.ravnex.clip cat files/e2e_v41/$fname" > "$local_mp4"
  test -s "$local_mp4"
  local vcodec acodec dims avg_fps bitrate
  vcodec=$(ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of csv=p=0 "$local_mp4")
  acodec=$(ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of csv=p=0 "$local_mp4")
  dims=$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$local_mp4")
  avg_fps=$(ffprobe -v error -select_streams v:0 -show_entries stream=avg_frame_rate -of csv=p=0 "$local_mp4")
  bitrate=$(ffprobe -v error -show_entries format=bit_rate -of csv=p=0 "$local_mp4")
  echo "[V4.1 ffprobe] $fname -> ${vcodec}/${acodec} ${dims} fps=${avg_fps} bitrate=${bitrate}bps"
  test "$vcodec" = "h264"
  test "$acodec" = "aac"
  test "$dims" = "${exp_w},${exp_h}"
}

# Pull & probe all 15 V4.1 multi-scene MP4s (5 clips x 9:16, 4:5, 1:1)
for idx in 1 2 3 4 5; do
  pull_and_probe_v41 "v41_clip${idx}_9x16.mp4" 1080 1920
  pull_and_probe_v41 "v41_clip${idx}_4x5.mp4" 1080 1350
  pull_and_probe_v41 "v41_clip${idx}_1x1.mp4" 1080 1080
  for tag in 9x16 4x5 1x1; do
    ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$EVIDENCE_DIR/v41/v41_clip${idx}_${tag}.mp4" -frames:v 1 "$EVIDENCE_DIR/v41/v41_clip${idx}_${tag}_pre.png"
    ffmpeg -hide_banner -loglevel error -y -ss 4.5 -i "$EVIDENCE_DIR/v41/v41_clip${idx}_${tag}.mp4" -frames:v 1 "$EVIDENCE_DIR/v41/v41_clip${idx}_${tag}_post.png"
  done
done

# Pull & probe Custom 960x1200, Rotated 90-deg upright, and BALANCED vs HIGH quality profile MP4s
pull_and_probe_v41 "v41_custom_960x1200.mp4" 960 1200
pull_and_probe_v41 "v41_rotated90_upright.mp4" 1080 1920
pull_and_probe_v41 "v41_quality_balanced.mp4" 1080 1920
pull_and_probe_v41 "v41_quality_high.mp4" 1080 1920
ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$EVIDENCE_DIR/v41/v41_custom_960x1200.mp4" -frames:v 1 "$EVIDENCE_DIR/v41/frame_v41_custom_960x1200.png"
ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$EVIDENCE_DIR/v41/v41_rotated90_upright.mp4" -frames:v 1 "$EVIDENCE_DIR/v41/frame_v41_rotated90_upright.png"

# Pull all 7 V4 Legacy showcase comparison MP4s & extract PRE/POST frames
LEGACY_PAIRS=(
  "v4legacy_clip1_9x16.mp4:1080:1920"
  "v4legacy_clip1_1x1.mp4:1080:1080"
  "v4legacy_clip2_9x16.mp4:1080:1920"
  "v4legacy_clip3_4x5.mp4:1080:1350"
  "v4legacy_clip3_1x1.mp4:1080:1080"
  "v4legacy_clip4_1x1.mp4:1080:1080"
  "v4legacy_clip5_9x16.mp4:1080:1920"
)
for spec in "${LEGACY_PAIRS[@]}"; do
  IFS=':' read -r lfile lw lh <<< "$spec"
  pull_and_probe_v41 "$lfile" "$lw" "$lh"
  base="${lfile%.mp4}"
  ffmpeg -hide_banner -loglevel error -y -ss 1.5 -i "$EVIDENCE_DIR/v41/$lfile" -frames:v 1 "$EVIDENCE_DIR/v41/${base}_pre.png"
  ffmpeg -hide_banner -loglevel error -y -ss 4.5 -i "$EVIDENCE_DIR/v41/$lfile" -frames:v 1 "$EVIDENCE_DIR/v41/${base}_post.png"
done

python3 - "$EVIDENCE_DIR/v41_crop_debug_trace.json" "$EVIDENCE_DIR/v41" "$EVIDENCE_DIR/v41_summary_table.txt" <<'PY'
import json, os, subprocess, sys
from PIL import Image, ImageDraw

trace_path, v41_dir, summary_path = sys.argv[1], sys.argv[2], sys.argv[3]
trace = json.load(open(trace_path, encoding="utf-8"))

assert trace["totalV41MultiSceneMp4s"] == 15, f"Expected 15 V4.1 MP4s, got {trace['totalV41MultiSceneMp4s']}"
assert trace.get("orderIndependenceVerified") is True, "Order independence check did not pass!"

qc = trace["qualityProfileCheck"]
print(f"Quality Profile Reachability: BALANCED target={qc['balancedTargetKbps']}kbps actual={qc['balancedActualKbps']}kbps | HIGH target={qc['highTargetKbps']}kbps actual={qc['highActualKbps']}kbps")
assert qc["highTargetKbps"] > qc["balancedTargetKbps"], f"HIGH target bitrate must exceed BALANCED: {qc}"

def kf_at(kfs, t_ms):
    return min(kfs, key=lambda k: abs(k["tMs"] - t_ms))

def crop_half_w(src_ar, target_ar, zoom):
    base_w = min(1.0, target_ar / src_ar) if src_ar > target_ar else 1.0
    return (base_w / max(1.0, zoom)) / 2.0

def probe_mp4_metrics(path):
    out = subprocess.check_output([
        "ffprobe", "-v", "error",
        "-select_streams", "v:0",
        "-show_entries", "stream=width,height,avg_frame_rate:format=bit_rate,duration",
        "-of", "json", path
    ], text=True)
    d = json.loads(out)
    st = d["streams"][0]
    fmt = d["format"]
    num, den = st["avg_frame_rate"].split("/")
    fps = float(num) / float(den) if float(den) else 0.0
    br_kbps = int(round(int(fmt["bit_rate"]) / 1000.0)) if fmt.get("bit_rate") else 0
    return st["width"], st["height"], fps, br_kbps, float(fmt.get("duration", 0.0))

# Independent ground-truth overlay centers in ravnex-multiscene-v41.mp4 (1280x720)
SRC_AR = 1280.0 / 720.0
GT_SOLO_X = {
    (1, "post"): 410.0 / 1280.0,   # s1b woman solo (0.320)
    (2, "pre"):  1030.0 / 1280.0,  # s2a man right (0.805) vs left door/floor
    (2, "post"): 250.0 / 1280.0,   # s2b person3 left (0.195) vs right door
    (3, "post"): 250.0 / 1280.0,   # s3b man solo after woman exits (0.195)
    (5, "post"): 870.0 / 1280.0,   # s5b person3 solo right (0.680)
}

rows = []
rows.append("File | Dims | FPS | Actual/Target kbps | V4.1 Scenes/Sw | V4.1 Blur% | V4.1 Seam/Dup | V4 Legacy Mode (Blur%)")
rows.append("--- | --- | --- | --- | --- | --- | --- | ---")

by_key = {}
for c in trace["clips"]:
    idx = c["clipIndex"]
    ar_id = c["aspectRatio"]
    mp4_path = os.path.join(v41_dir, c["file"])
    w, h, fps, br_kbps, dur = probe_mp4_metrics(mp4_path)
    target_ar = w / float(h)
    assert c["v41SeamViolations"] == 0, f"Seam violation on {c['file']}: {c}"
    assert c["v41DupViolations"] == 0, f"Duplicate violation on {c['file']}: {c}"
    assert abs(fps - 30.0) <= 2.2, f"FPS drift on {c['file']}: {fps:.2f}"

    pre_kf = kf_at(c["keyframes"], 1500)
    post_kf = kf_at(c["keyframes"], 4500)

    # Independent Ground-Truth face containment check against known FFmpeg overlay positions!
    for phase, kf in (("pre", pre_kf), ("post", post_kf)):
        if (idx, phase) in GT_SOLO_X:
            gt_x = GT_SOLO_X[(idx, phase)]
            assert kf["mode"] == "FACE_TRACK", f"GT FAIL {c['file']} {phase}: expected FACE_TRACK, got {kf['mode']}"
            hw = crop_half_w(SRC_AR, target_ar, kf["zoom"])
            clamped_cx = min(max(kf["cx"], hw), 1.0 - hw)
            left, right = clamped_cx - hw, clamped_cx + hw
            assert left + 0.03 <= gt_x <= right - 0.03, (
                f"GT FACE OUTSIDE CROP {c['file']} {phase}: gt_x={gt_x:.3f}, crop=[{left:.3f}..{right:.3f}] (cx={kf['cx']:.3f}, zoom={kf['zoom']:.2f})"
            )

    if idx == 3:
        # Pre-cut duo split: verify distinct left & right speakers + zero overlap
        assert pre_kf["mode"] == "SPLIT_SCREEN", f"GT FAIL {c['file']} pre: expected SPLIT_SCREEN, got {pre_kf['mode']}"
        assert abs(pre_kf["secX"] - pre_kf["cx"]) >= 0.35, f"GT SPLIT DUPLICATE SPEAKERS on {c['file']}: cx={pre_kf['cx']}, secX={pre_kf['secX']}"

    if idx == 4 and ar_id == "1:1":
        # Close duo in center (0.402 & 0.598) must fit inside ONE crisp 1:1 FACE_TRACK frame!
        assert pre_kf["mode"] == "FACE_TRACK", f"GT FAIL {c['file']} pre: expected unsplit FACE_TRACK, got {pre_kf['mode']}"
        hw = crop_half_w(SRC_AR, target_ar, pre_kf["zoom"])
        clamped_cx = min(max(pre_kf["cx"], hw), 1.0 - hw)
        assert (clamped_cx - hw) <= 0.34 and (clamped_cx + hw) >= 0.66, (
            f"GT CLOSE DUO CLIPPED on {c['file']}: crop=[{clamped_cx-hw:.3f}..{clamped_cx+hw:.3f}]"
        )

    rows.append(
        f"{c['file']} | {w}x{h} | {fps:.2f} | {br_kbps}/{c['targetBitrateKbps']} | "
        f"{c['v41SceneCount']}/{c['v41ModeSwitches']} | {c['v41BlurRatio']*100:.0f}% | "
        f"{c['v41SeamViolations']}/{c['v41DupViolations']} | {c['v4LegacyMode']} ({c['v4LegacyBlurRatio']*100:.0f}%)"
    )
    by_key[(idx, ar_id)] = c

with open(summary_path, "w", encoding="utf-8") as f:
    f.write("\n".join(rows) + "\n")
print("\n".join(rows))

# Generate 7 Labeled Side-by-Side V4 Legacy vs V4.1 Contact Sheets (PRE-CUT 1.5s top row, POST-CUT 4.5s bottom row)
def make_comparison_sheet(clip_idx, ar_id, tag, title):
    c = by_key[(clip_idx, ar_id)]
    l_pre = Image.open(os.path.join(v41_dir, f"v4legacy_clip{clip_idx}_{tag}_pre.png")).convert("RGB")
    l_post = Image.open(os.path.join(v41_dir, f"v4legacy_clip{clip_idx}_{tag}_post.png")).convert("RGB")
    n_pre = Image.open(os.path.join(v41_dir, f"v41_clip{clip_idx}_{tag}_pre.png")).convert("RGB")
    n_post = Image.open(os.path.join(v41_dir, f"v41_clip{clip_idx}_{tag}_post.png")).convert("RGB")

    tile_w = 460
    tile_h = int(round(tile_w * (n_pre.height / float(n_pre.width))))
    pad = 16
    header_h = 62
    label_h = 26
    canvas_w = pad * 3 + tile_w * 2
    canvas_h = header_h + (label_h + tile_h + pad) * 2 + pad

    sheet = Image.new("RGB", (canvas_w, canvas_h), (15, 23, 42))
    draw = ImageDraw.Draw(sheet)
    draw.text((pad, 10), f"RAVNEX CLIP V4 vs V4.1  |  Clip {clip_idx} ({ar_id}) - {title}", fill=(248, 250, 252))
    draw.text(
        (pad, 34),
        f"V4 Legacy: {c['v4LegacyMode']} (blur {c['v4LegacyBlurRatio']*100:.0f}%, seam={c['v4LegacySeamViolations']}, dup={c['v4LegacyDupViolations']})   vs   "
        f"V4.1: {c['v41SceneCount']} scenes, {c['v41ModeSwitches']} switches (blur {c['v41BlurRatio']*100:.0f}%, seam=0, dup=0)",
        fill=(125, 211, 252)
    )

    pre_kf = kf_at(c["keyframes"], 1500)
    post_kf = kf_at(c["keyframes"], 4500)

    def paste_tile(img, col, row, caption, color):
        x = pad + col * (tile_w + pad)
        y = header_h + row * (label_h + tile_h + pad)
        draw.text((x, y + 4), caption, fill=color)
        sheet.paste(img.resize((tile_w, tile_h), Image.Resampling.LANCZOS), (x, y + label_h))

    paste_tile(l_pre, 0, 0, f"V4 LEGACY - PRE-CUT (1.5s) [{c['v4LegacyMode']}]", (252, 165, 165))
    paste_tile(n_pre, 1, 0, f"V4.1 FIXED - PRE-CUT (1.5s) [{pre_kf['mode']}]", (134, 239, 172))
    paste_tile(l_post, 0, 1, f"V4 LEGACY - POST-CUT (4.5s) [{c['v4LegacyMode']}]", (252, 165, 165))
    paste_tile(n_post, 1, 1, f"V4.1 FIXED - POST-CUT (4.5s) [{post_kf['mode']}]", (134, 239, 172))

    out_png = os.path.join(v41_dir, f"compare_clip{clip_idx}_{tag}.png")
    sheet.save(out_png)
    print(f"Generated contact sheet: {out_png}")

sheets = [
    (1, "9:16", "9x16", "3-Person Group -> Solo Close-Up (4855/4864 Blur Lock Fix)"),
    (1, "1:1",  "1x1",  "3-Person Group -> Solo Close-Up (4857/4869 Square Blur Fix)"),
    (2, "9:16", "9x16", "Right Speaker -> Hard Cut Left Speaker (4858 Door/Floor Fix)"),
    (3, "4:5",  "4x5",  "2-Speaker Split -> Solo Exit (4862 Duplicate Panel Fix)"),
    (3, "1:1",  "1x1",  "2-Speaker Split -> Solo Exit (4863 Face-Slicing Seam Fix)"),
    (4, "1:1",  "1x1",  "Close Duo -> 3-Person Group (Group-Fit Unsplit 1:1 Fix)"),
    (5, "9:16", "9x16", "Wide 3-Person Group -> Right Close-Up (Smart Blur + Exit Fix)"),
]
for args in sheets:
    make_comparison_sheet(*args)

# Generate Subtitle Legibility Side-by-Side (9:16 vs 1:1 normalized to identical phone viewport width!)
im_9x16 = Image.open(os.path.join(v41_dir, "v41_clip1_9x16_post.png")).convert("RGB")
im_1x1 = Image.open(os.path.join(v41_dir, "v41_clip1_1x1_post.png")).convert("RGB")
vw = 500
h1 = int(round(vw * im_9x16.height / float(im_9x16.width)))
h2 = int(round(vw * im_1x1.height / float(im_1x1.width)))
sub_sheet = Image.new("RGB", (vw * 2 + 48, max(h1, h2) + 64), (15, 23, 42))
sd = ImageDraw.Draw(sub_sheet)
sd.text((16, 12), "V4.1 Subtitle Legibility & Safe-Zone Comparison (Equal Phone Width: 9:16 1.18x vs 1:1 1.00x)", fill=(248, 250, 252))
sd.text((16, 36), "9:16 (1080x1920) - aspectLegibilityMultiplier 1.18x", fill=(134, 239, 172))
sd.text((vw + 32, 36), "1:1 (1080x1080) - aspectLegibilityMultiplier 1.00x", fill=(125, 211, 252))
sub_sheet.paste(im_9x16.resize((vw, h1), Image.Resampling.LANCZOS), (16, 56))
sub_sheet.paste(im_1x1.resize((vw, h2), Image.Resampling.LANCZOS), (vw + 32, 56))
sub_sheet.save(os.path.join(v41_dir, "compare_subtitles_9x16_vs_1x1.png"))
print("V4.1_GROUND_TRUTH_AND_CONTACT_SHEETS_VERIFIED_OK")
PY
fi

if [ "$SUITE_MODE" = "director" ] || [ "$SUITE_MODE" = "instrumented" ] || [ "$SUITE_MODE" = "all" ]; then
echo "=== 3d. Pulling & Verifying V4.2 AI Director Telemetry, Shot P/R, ±3-Frame Cut Strips, VFR/SAR & Side-by-Side V4.1 vs V4.2 A/B MP4s ==="
mkdir -p "$EVIDENCE_DIR/v42"
adb exec-out "run-as com.ravnex.clip cat files/e2e_v42/v42_director_telemetry.json" > "$EVIDENCE_DIR/v42_director_telemetry.json"
test -s "$EVIDENCE_DIR/v42_director_telemetry.json"

pull_and_probe_v42() {
  local fname="$1"
  local exp_w="$2"
  local exp_h="$3"
  local local_mp4="$EVIDENCE_DIR/v42/$fname"
  adb exec-out "run-as com.ravnex.clip cat files/e2e_v42/$fname" > "$local_mp4"
  test -s "$local_mp4"
  local vcodec acodec dims avg_fps bitrate dur
  vcodec=$(ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of csv=p=0 "$local_mp4")
  acodec=$(ffprobe -v error -select_streams a:0 -show_entries stream=codec_name -of csv=p=0 "$local_mp4")
  dims=$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$local_mp4")
  avg_fps=$(ffprobe -v error -select_streams v:0 -show_entries stream=avg_frame_rate -of csv=p=0 "$local_mp4")
  bitrate=$(ffprobe -v error -show_entries format=bit_rate -of csv=p=0 "$local_mp4")
  dur=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$local_mp4")
  echo "[V4.2 ffprobe] $fname -> ${vcodec}/${acodec} ${dims} fps=${avg_fps} dur=${dur}s bitrate=${bitrate}bps"
  test "$vcodec" = "h264"
  test "$acodec" = "aac"
  test "$dims" = "${exp_w},${exp_h}"
}

for fps in 24 30 45 60; do
  pull_and_probe_v42 "v42_clipA_9x16_${fps}fps.mp4" 1080 1920
done
pull_and_probe_v42 "v41_clipA_9x16_30fps.mp4" 1080 1920
pull_and_probe_v42 "v42_clipB_9x16.mp4" 1080 1920
pull_and_probe_v42 "v41_clipB_9x16.mp4" 1080 1920
pull_and_probe_v42 "v42_clipC_9x16.mp4" 1080 1920
pull_and_probe_v42 "v41_clipC_9x16.mp4" 1080 1920
pull_and_probe_v42 "v42_vfr_cut_30fps.mp4" 1080 1920
pull_and_probe_v42 "v42_vfr_cut_60fps.mp4" 1080 1920
pull_and_probe_v42 "v42_sar_anamorphic_9x16.mp4" 1080 1920

# Generate TRUE Side-by-Side V4.1 (Left) vs V4.2 (Right) A/B Comparison MP4 Videos!
make_ab_mp4() {
  local v41_in="$1"
  local v42_in="$2"
  local ab_out="$3"
  ffmpeg -hide_banner -loglevel error -y -i "$v41_in" -i "$v42_in" \
    -filter_complex "[0:v]scale=540:960[l];[1:v]scale=540:960[r];[l][r]hstack=inputs=2[v]" \
    -map "[v]" -map 1:a -c:v libx264 -preset fast -crf 20 -pix_fmt yuv420p -c:a copy "$ab_out"
  test -s "$ab_out"
}
make_ab_mp4 "$EVIDENCE_DIR/v42/v41_clipA_9x16_30fps.mp4" "$EVIDENCE_DIR/v42/v42_clipA_9x16_30fps.mp4" "$EVIDENCE_DIR/v42/v41_vs_v42_ab_clipA_9x16.mp4"
make_ab_mp4 "$EVIDENCE_DIR/v42/v41_clipB_9x16.mp4" "$EVIDENCE_DIR/v42/v42_clipB_9x16.mp4" "$EVIDENCE_DIR/v42/v41_vs_v42_ab_clipB_9x16.mp4"
make_ab_mp4 "$EVIDENCE_DIR/v42/v41_clipC_9x16.mp4" "$EVIDENCE_DIR/v42/v42_clipC_9x16.mp4" "$EVIDENCE_DIR/v42/v41_vs_v42_ab_clipC_9x16.mp4"

python3 - "$EVIDENCE_DIR/v42_director_telemetry.json" "$EVIDENCE_DIR/v42" <<'PY'
import json, os, subprocess, sys
from PIL import Image, ImageDraw

tel_path, v42_dir = sys.argv[1], sys.argv[2]
d = json.load(open(tel_path, encoding="utf-8"))

sd = d["shotDetection"]
print(f"[V4.2 Shot Detection] frames={sd['decodedFrameCount']} scanMs={sd['scanDurationMs']} "
      f"TP={sd['truePositives']}/{len(sd['groundTruthHardCutsMs'])} "
      f"P={sd['precision']:.3f} R={sd['recall']:.3f} avgErr={sd['avgBoundaryErrorMs']:.1f}ms maxErr={sd['maxBoundaryErrorMs']:.1f}ms "
      f"flashFP={sd['falseCutOnFlash']} walkFP={sd['falseCutOnWalker']} dissolveFP={sd['falseCutOnDissolve']}")
assert sd["precision"] >= 0.95 and sd["recall"] >= 0.95, f"Shot detection P/R below 95%: {sd}"
assert sd["maxBoundaryErrorMs"] <= 36.0, f"Shot boundary error > 1 frame: {sd}"
assert not sd["falseCutOnFlash"] and not sd["falseCutOnWalker"] and not sd["falseCutOnDissolve"], f"False positive cut detected: {sd}"

for row in d["cfrMatrixClipA"]:
    print(f"[V4.2 CFR {row['fps']}fps] emitted={row['emittedFrames']} measuredFps={row['measuredFps']:.2f} "
          f"dur={row['durationMs']}ms (delta={row['durationDeltaMs']}ms) mismatches={row['crossShotMismatches']} gpuFb={row['gpuFallbacks']} renderMs={row['renderMs']}")
    assert row["crossShotMismatches"] == 0, f"Cross-shot PTS mismatch at {row['fps']}fps!"
    assert row["gpuFallbacks"] == 0, f"GPU fallback triggered at {row['fps']}fps!"

for vrow in d.get("vfrVerification", []):
    print(f"[V4.2 VFR -> {vrow['fps']}fps] vfrDetected={vrow['sourceVfrDetected']} cuts={vrow['detectedHardCuts']} mismatches={vrow['crossShotMismatches']}")
    assert vrow["crossShotMismatches"] == 0, f"Cross-shot mismatch on VFR @{vrow['fps']}fps!"

ab = d["abSummary"]
print(f"[V4.2 A/B Summary] clipA shots={ab['clipA_v42_shots']} hardCuts={ab['clipA_v42_hardCuts']} jitterRms={ab['clipA_v42_jitterRms']:.5f} "
      f"crossLeaks={ab['clipA_v42_crossShotLeaks']} | clipB splitRatio={ab['clipB_v42_splitRatio']:.2f} seam={ab['clipB_v42_seamViol']} dup={ab['clipB_v42_dupViol']} "
      f"| clipC sharpArea={ab['clipC_v42_avgSharpArea']:.2f} | overrides splitOff={ab['overrideSplitDisabledVerified']} blurOff={ab['overrideBlurDisabledVerified']}")
assert ab["clipA_v42_crossShotLeaks"] == 0
assert ab["clipB_v42_seamViol"] == 0 and ab["clipB_v42_dupViol"] == 0
assert ab["overrideSplitDisabledVerified"] and ab["overrideBlurDisabledVerified"]

def extract_exact_frame(mp4_path, frame_idx, out_png):
    subprocess.check_call([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-i", mp4_path,
        "-vf", f"select='eq(n,{frame_idx})'",
        "-vsync", "0", "-frames:v", "1", out_png
    ])

def build_cut_strip(title, rows_spec, out_png):
    """rows_spec: list of (row_label, mp4_path, center_frame_idx, color_rgb)"""
    tile_w, tile_h = 190, 338
    pad = 8
    header_h = 46
    row_lbl_h = 26
    cols = 7 # f-3 .. f+3
    canvas_w = pad + cols * (tile_w + pad)
    canvas_h = header_h + len(rows_spec) * (row_lbl_h + tile_h + pad) + pad
    sheet = Image.new("RGB", (canvas_w, canvas_h), (15, 23, 42))
    draw = ImageDraw.Draw(sheet)
    draw.text((pad, 12), title, fill=(248, 250, 252))

    tmp_dir = os.path.join(v42_dir, "_tmp_strip")
    os.makedirs(tmp_dir, exist_ok=True)
    for r_i, (r_label, mp4_path, center_n, color) in enumerate(rows_spec):
        y0 = header_h + r_i * (row_lbl_h + tile_h + pad)
        draw.text((pad, y0 + 4), r_label, fill=color)
        for c_i, offset in enumerate(range(-3, 4)):
            f_idx = max(0, center_n + offset)
            fp = os.path.join(tmp_dir, f"r{r_i}_c{c_i}.png")
            extract_exact_frame(mp4_path, f_idx, fp)
            im = Image.open(fp).convert("RGB").resize((tile_w, tile_h), Image.Resampling.LANCZOS)
            x0 = pad + c_i * (tile_w + pad)
            y_img = y0 + row_lbl_h
            sheet.paste(im, (x0, y_img))
            tag = f"f{offset:+d}" if offset != 0 else "CUT f0"
            tag_bg = (220, 38, 38) if offset == 0 else (30, 41, 59)
            draw.rectangle([x0, y_img, x0 + 76, y_img + 22], fill=tag_bg)
            draw.text((x0 + 6, y_img + 4), f"{tag} (n={f_idx})", fill=(255, 255, 255))
            os.remove(fp)
    sheet.save(out_png)
    print(f"Generated ±3-frame cut strip: {out_png}")

# Strip 1: Hard Cut #1 @ 2.500s (frame 75 @ 30fps) — V4.1 Legacy (Top) vs V4.2 AI Director (Bottom)!
build_cut_strip(
    "V4.1 vs V4.2 Cut-Boundary Audit (±3 Frames @ 2.500s Hard Cut, 30fps: Right Speaker -> Left Speaker)",
    [
        ("V4.1 LEGACY (2.5fps + Output-PTS Eval)", os.path.join(v42_dir, "v41_clipA_9x16_30fps.mp4"), 75, (252, 165, 165)),
        ("V4.2 AI DIRECTOR (Frame-Exact Shot + Source-PTS STEP_HOLD)", os.path.join(v42_dir, "v42_clipA_9x16_30fps.mp4"), 75, (134, 239, 172)),
    ],
    os.path.join(v42_dir, "v42_cutstrip_clipA_2500ms_v41_vs_v42.png")
)

# Strip 2: Rapid 0.40s Cut @ 5.000s (frame 150) & 5.400s (frame 162) — V4.1 vs V4.2!
build_cut_strip(
    "V4.1 vs V4.2 Rapid 0.40s Cut Audit (±3 Frames @ 5.000s Cut -> Center Teal Speaker, 30fps)",
    [
        ("V4.1 LEGACY", os.path.join(v42_dir, "v41_clipA_9x16_30fps.mp4"), 150, (252, 165, 165)),
        ("V4.2 AI DIRECTOR", os.path.join(v42_dir, "v42_clipA_9x16_30fps.mp4"), 150, (134, 239, 172)),
    ],
    os.path.join(v42_dir, "v42_cutstrip_clipA_rapid_5000ms.png")
)

# Strip 3: Split-Screen -> Solo Exit Cut @ 3.000s inside Clip B (source 11.500s, frame 90) — V4.1 vs V4.2!
build_cut_strip(
    "V4.1 vs V4.2 Split-Screen Exit Audit (±3 Frames @ 11.500s Hard Cut: 2-Speaker Split -> Solo Left)",
    [
        ("V4.1 LEGACY", os.path.join(v42_dir, "v41_clipB_9x16.mp4"), 90, (252, 165, 165)),
        ("V4.2 AI DIRECTOR", os.path.join(v42_dir, "v42_clipB_9x16.mp4"), 90, (134, 239, 172)),
    ],
    os.path.join(v42_dir, "v42_cutstrip_clipB_split_exit.png")
)

# Strip 4: Real VFR (15fps -> 30fps @ 3.000s) rendered to 30fps & 60fps — Zero Texture/Crop Mismatch!
build_cut_strip(
    "V4.2 Real VFR (15fps -> 30fps) Cut-Boundary Audit (±3 Frames @ 3.000s Hard Cut, 30fps & 60fps Outputs)",
    [
        ("V4.2 VFR -> 30fps CFR (frame 90)", os.path.join(v42_dir, "v42_vfr_cut_30fps.mp4"), 90, (134, 239, 172)),
        ("V4.2 VFR -> 60fps CFR (frame 180)", os.path.join(v42_dir, "v42_vfr_cut_60fps.mp4"), 180, (125, 211, 252)),
    ],
    os.path.join(v42_dir, "v42_cutstrip_vfr_3000ms.png")
)

# Also grab single inspection frame from SAR!=1 anamorphic output
extract_exact_frame(os.path.join(v42_dir, "v42_sar_anamorphic_9x16.mp4"), 30, os.path.join(v42_dir, "v42_sar_pre_frame.png"))
extract_exact_frame(os.path.join(v42_dir, "v42_sar_anamorphic_9x16.mp4"), 90, os.path.join(v42_dir, "v42_sar_post_frame.png"))

# V4.5 Multilingual Subtitle Proof Sheet (tr-TR, en-US, en-GB, zh-CN, ja-JP, ko-KR, ar RTL, ru-RU)
lang_tags = [
    ("tr_TR", "Turkish (tr-TR)"),
    ("en_US", "English US (en-US)"),
    ("en_GB", "English UK (en-GB)"),
    ("zh_CN", "Chinese Simplified (zh-CN)"),
    ("ja_JP", "Japanese (ja-JP)"),
    ("ko_KR", "Korean (ko-KR)"),
    ("ar_RTL", "Arabic RTL (ar)"),
    ("ru_RU", "Russian (ru-RU)"),
]
sub_tiles = []
for tag, label in lang_tags:
    dst = os.path.join(v42_dir, f"v45_sub_{tag}.png")
    with open(dst, "wb") as out_f:
        subprocess.run(["adb", "exec-out", f"run-as com.ravnex.clip cat files/e2e_v42/v45_sub_{tag}.png"], stdout=out_f, check=True)
    assert os.path.getsize(dst) > 4000, f"Missing/tiny multilingual proof frame: {dst}"
    sub_tiles.append((label, dst))
for ext in ("srt", "vtt"):
    dst = os.path.join(v42_dir, f"v45_multilingual_subtitles.{ext}")
    with open(dst, "wb") as out_f:
        subprocess.run(["adb", "exec-out", f"run-as com.ravnex.clip cat files/e2e_v42/v45_multilingual_subtitles.{ext}"], stdout=out_f, check=True)
    assert os.path.getsize(dst) > 200, f"Missing/tiny multilingual {ext}"

tw, th, pad, hdr, lh = 460, 306, 12, 44, 24
msheet = Image.new("RGB", (pad * 3 + tw * 2, hdr + 4 * (lh + th + pad) + pad), (15, 23, 42))
mdraw = ImageDraw.Draw(msheet)
mdraw.text((pad, 12), "RAVNEX Clip V4.5 - Real Android Canvas Multilingual Subtitle Burn-In Proof (CJK, Arabic RTL, Cyrillic, UK/US, TR)", fill=(248, 250, 252))
for i, (lbl, path) in enumerate(sub_tiles):
    col, row = i % 2, i // 2
    x0 = pad + col * (tw + pad)
    y0 = hdr + row * (lh + th + pad)
    mdraw.text((x0, y0 + 3), lbl, fill=(134, 239, 172))
    im = Image.open(path).convert("RGB").resize((tw, th), Image.Resampling.LANCZOS)
    msheet.paste(im, (x0, y0 + lh))
msheet.save(os.path.join(v42_dir, "v45_multilingual_subtitles_sheet.png"))
print("V4.5_DIRECTOR_TELEMETRY_MULTILINGUAL_SUBTITLES_AND_AB_MP4S_VERIFIED_OK")
PY
fi

if [ "$SUITE_MODE" = "real_footage_ab" ]; then
echo "=== 3e. Pulling Real Live-Action V4.1 vs V4.2-Fixed MP4s, Generating Side-by-Side A/B MP4s & Visual Contact Sheets ==="
mkdir -p "$EVIDENCE_DIR/real_ab"
adb exec-out "run-as com.ravnex.clip cat files/e2e_real_ab/v42_real_footage_ab.json" > "$EVIDENCE_DIR/v42_real_footage_ab.json"
test -s "$EVIDENCE_DIR/v42_real_footage_ab.json"
cat "$EVIDENCE_DIR/v42_real_footage_ab.json"

python3 - "$EVIDENCE_DIR/v42_real_footage_ab.json" "$EVIDENCE_DIR/real_ab" "$EVIDENCE_DIR/v42_real_footage_summary.txt" <<'PY'
import json, os, subprocess, sys
from PIL import Image, ImageDraw

json_path, out_dir, summary_path = sys.argv[1], sys.argv[2], sys.argv[3]
data = json.load(open(json_path, encoding="utf-8"))
clips = data.get("clips", [])
assert len(clips) >= 3, f"Expected >= 3 real live-action clips, got {len(clips)}"

def pull_file(rel_name, dest):
    with open(dest, "wb") as f:
        subprocess.run(["adb", "exec-out", f"run-as com.ravnex.clip cat files/e2e_real_ab/{rel_name}"], stdout=f, check=True)
    assert os.path.getsize(dest) > 20_000, f"Pulled file too small: {dest}"

def probe_mp4(path):
    vcodec = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=codec_name", "-of", "csv=p=0", path], text=True).strip()
    dims = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=p=0", path], text=True).strip()
    assert vcodec == "h264", f"Expected h264 on {path}, got {vcodec}"
    assert dims == "1080,1920", f"Expected 1080x1920 on {path}, got {dims}"

lines = [
    "=== RAVNEX CLIP V4.2 CRITICAL QUALITY FIX — REAL LIVE-ACTION FOOTAGE A/B COMPARISON (V4.1 vs V4.2-FIXED) ===",
    f"{'Clip':<18} | {'Ver':<4} | {'Shots':<5} | {'Cuts':<4} | {'Moves':<5} | {'PathX':<6} | {'JitRMS':<6} | {'Face%':<5} | {'Split%':<6} | {'Blur%':<5} | {'Sharp%':<6} | Mode"
]
lines.append("-" * 125)

for c in clips:
    key = c["key"]
    src_mp4 = os.path.join("/tmp", c["sourceFile"])
    v41_mp4 = os.path.join(out_dir, c["v41Mp4"])
    v42_mp4 = os.path.join(out_dir, c["v42Mp4"])
    pull_file(c["v41Mp4"], v41_mp4)
    pull_file(c["v42Mp4"], v42_mp4)
    probe_mp4(v41_mp4)
    probe_mp4(v42_mp4)

    for tag, st in [("V4.1", c["v41"]), ("V4.2", c["v42"])]:
        lines.append(
            f"{key:<18} | {tag:<4} | {st['detectedShots']:<5} | {st['hardCuts']:<4} | "
            f"{st['nonCutCropMoves']:<5} | {st['smoothCameraPathX']:<6.3f} | {st['stationaryJitterRms']:<6.4f} | "
            f"{st['faceInFrameRatio']*100:<5.1f} | {st['splitPct']:<6.1f} | {st['blurPct']:<5.1f} | "
            f"{st['avgSharpAreaPct']:<6.1f} | {st['resolvedMode']}"
        )

    # Render side-by-side comparison MP4 (Left: V4.1 Legacy | Right: V4.2-Fixed)
    cmp_mp4 = os.path.join(out_dir, f"compare_v41_vs_v42_{key}.mp4")
    subprocess.run([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-i", v41_mp4, "-i", v42_mp4,
        "-filter_complex",
        "[0:v]scale=540:960,drawbox=x=0:y=0:w=540:h=46:color=black@0.72:t=fill,"
        "drawtext=fontfile=/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf:text='V4.1 LEGACY':fontcolor=#FCA5A5:fontsize=24:x=18:y=11[l];"
        "[1:v]scale=540:960,drawbox=x=0:y=0:w=540:h=46:color=black@0.72:t=fill,"
        "drawtext=fontfile=/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf:text='V4.2 FIXED':fontcolor=#86EFAC:fontsize=24:x=18:y=11[r];"
        "[l][r]hstack=inputs=2[v]",
        "-map", "[v]", "-map", "1:a?",
        "-c:v", "libx264", "-preset", "fast", "-crf", "23", "-pix_fmt", "yuv420p", "-c:a", "copy", cmp_mp4
    ], check=True)

    # Build 3-row visual inspection contact sheet (Row 1: Source 16:9, Row 2: V4.1 Legacy 9:16, Row 3: V4.2-Fixed 9:16) across 6 timestamps!
    dur_s = c["durationMs"] / 1000.0
    times = [round(dur_s * f, 2) for f in (0.06, 0.22, 0.40, 0.58, 0.76, 0.92)]
    tw_src, th_src = 256, 144
    tw_v, th_v = 180, 320
    col_w = 266
    canvas_w = 180 + len(times) * col_w + 16
    canvas_h = 84 + th_src + 16 + th_v + 16 + th_v + 24
    sheet = Image.new("RGB", (canvas_w, canvas_h), (15, 23, 42))
    dr = ImageDraw.Draw(sheet)
    v41s, v42s = c["v41"], c["v42"]
    dr.text((16, 12), f"REAL LIVE-ACTION A/B: {key} ({c['srcDims']}, {dur_s:.1f}s) — Faces in {c['facesDetectedFrames']}/{c['totalSampleFrames']} frames", fill=(248, 250, 252))
    dr.text((16, 34), f"V4.1: shots={v41s['detectedShots']} cuts={v41s['hardCuts']} moves={v41s['nonCutCropMoves']} pathX={v41s['smoothCameraPathX']:.3f} split={v41s['splitPct']:.0f}% blur={v41s['blurPct']:.0f}% [{v41s['resolvedMode']}]", fill=(252, 165, 165))
    dr.text((16, 54), f"V4.2: shots={v42s['detectedShots']} cuts={v42s['hardCuts']} moves={v42s['nonCutCropMoves']} pathX={v42s['smoothCameraPathX']:.3f} jit={v42s['stationaryJitterRms']:.4f} split={v42s['splitPct']:.0f}% blur={v42s['blurPct']:.0f}% [{v42s['resolvedMode']}]", fill=(134, 239, 172))

    y_src = 84
    y_v41 = y_src + th_src + 16
    y_v42 = y_v41 + th_v + 16
    dr.text((14, y_src + 55), "SOURCE\n16:9", fill=(203, 213, 225))
    dr.text((14, y_v41 + 135), "V4.1\nLEGACY\n9:16", fill=(252, 165, 165))
    dr.text((14, y_v42 + 135), "V4.2\nFIXED\n9:16", fill=(134, 239, 172))

    for idx_t, ts in enumerate(times):
        x0 = 180 + idx_t * col_w
        for row_tag, mp4_p, y_row, rw, rh in [
            ("src", src_mp4, y_src, tw_src, th_src),
            ("v41", v41_mp4, y_v41, tw_v, th_v),
            ("v42", v42_mp4, y_v42, tw_v, th_v),
        ]:
            tmp_png = os.path.join(out_dir, f"_tmp_{key}_{row_tag}_{idx_t}.png")
            subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-ss", f"{ts:.2f}", "-i", mp4_p, "-frames:v", "1", tmp_png], check=True)
            im = Image.open(tmp_png).convert("RGB").resize((rw, rh), Image.LANCZOS)
            sheet.paste(im, (x0 + (col_w - rw) // 2, y_row))
            os.remove(tmp_png)
        dr.text((x0 + 8, y_src - 16), f"t={ts:.2f}s", fill=(148, 163, 184))
    sheet.save(os.path.join(out_dir, f"sheet_ab_{key}.png"))

# Also pull burned-text guard MP4 & extract frame if present
btg = data.get("burnedTextGuard")
if btg and btg.get("mp4"):
    bt_mp4 = os.path.join(out_dir, btg["mp4"])
    pull_file(btg["mp4"], bt_mp4)
    probe_mp4(bt_mp4)
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-ss", "1.6", "-i", bt_mp4, "-frames:v", "1", os.path.join(out_dir, "frame_burned_text_safe.png")], check=True)
    lines.append(f"\nBURNED-TEXT GUARD: detectedZone={btg['detectedZone']} -> auto-shifted Y={btg['shiftedY']:.2f} ({btg['noteTr']})")

summary_txt = "\n".join(lines) + "\n"
open(summary_path, "w", encoding="utf-8").write(summary_txt)
print(summary_txt)
print("V4.2_REAL_LIVE_ACTION_FOOTAGE_AB_VERIFIED_OK")
PY
fi

if [ "$SUITE_MODE" = "instrumented" ] || [ "$SUITE_MODE" = "director" ] || [ "$SUITE_MODE" = "v41_multiscene" ] || [ "$SUITE_MODE" = "formats_psnr" ] || [ "$SUITE_MODE" = "real_footage_ab" ]; then
  echo "=== V4.2 INSTRUMENTED SUITE ($SUITE_MODE) PASSED! ==="
  exit 0
fi
fi

echo "=== 4. Running V4.1 Full App Multi-Clip + Re-Generation Exclude-Previous E2E (Pass 1 + Pass 2 on Spoken Turkish Studio Fixture) ==="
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

echo "=== 5. Pulling & Verifying V4.1 Pass 1 (3 Clips + SRT/VTT + Fixed-Size + CropMetrics) & Pass 2 (Re-Gen History Preserved) ==="
python3 - "$EVIDENCE_DIR/e2e_v4_multipass.json" "$EVIDENCE_DIR" <<'PY'
import json, subprocess, sys, os

report_path, out_dir = sys.argv[1], sys.argv[2]
with open(report_path, encoding="utf-8") as f:
    data = json.load(f)

assert data["versionCode"] == 45, f"Expected versionCode=45, got {data.get('versionCode')}"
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

print(f"V45_MULTIPASS_VERIFIED_OK (p1={len(p1)} clips, p2={len(p2)} clips, history={data['historyJobsCount']})")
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

echo "=== 6b. Running V4.5 Single-Job Multi-Format Batch E2E (9:16 + 16:9 + 1:1 Sharing ONE Analysis!) ==="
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

echo "=== 9. Real 2-Version In-Place Emulator Upgrade Proof (v45 -> v46 Preserving History, StudioPrefs, Guest ID & Locale!) ==="
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_upgrade_probe true \
  --es probe_phase "seed"
sleep 4
adb exec-out "run-as com.ravnex.clip cat files/e2e/upgrade_probe_seed.json" > "$EVIDENCE_DIR/upgrade_probe_v45_seed.json"
cat "$EVIDENCE_DIR/upgrade_probe_v45_seed.json"

# Install v46 IN-PLACE without uninstalling v45!
adb install -r /tmp/app-debug-v46.apk
adb shell am force-stop com.ravnex.clip || true
adb shell am start -W -n com.ravnex.clip/.MainActivity \
  --ez ravnex_upgrade_probe true \
  --es probe_phase "verify"
sleep 4
adb exec-out "run-as com.ravnex.clip cat files/e2e/upgrade_probe_verify.json" > "$EVIDENCE_DIR/upgrade_probe_v46_verify.json"
cat "$EVIDENCE_DIR/upgrade_probe_v46_verify.json"

python3 - "$EVIDENCE_DIR/upgrade_probe_v45_seed.json" "$EVIDENCE_DIR/upgrade_probe_v46_verify.json" <<'PY'
import json, sys
v45 = json.load(open(sys.argv[1], encoding="utf-8"))
v46 = json.load(open(sys.argv[2], encoding="utf-8"))
assert v45["versionCode"] == 45 and v45["foundSentinelJob"] and v45["foundSentinelStyle"] and v45["preservedV45StudioPrefs"] and v45["preservedGuestAndLocale"], f"Seed failed: {v45}"
assert v46["versionCode"] == 46 and v46["foundSentinelJob"] and v46["foundSentinelStyle"] and v46["preservedAspectRatio"] and v46["preservedV4SubtitleStyle"] and v46["preservedV45StudioPrefs"] and v46["preservedGuestAndLocale"], f"In-place upgrade lost V4.5 data: {v46}"
assert v45["guestId"] == v46["guestId"], f"Guest ID changed across upgrade: {v45['guestId']} vs {v46['guestId']}"
print("EMULATOR_IN_PLACE_UPGRADE_V45_TO_V46_DATA_PRESERVED_OK")
PY

echo "=== ALL V4.5 AI DIRECTOR, MULTILINGUAL SUBTITLES, VFR/SAR, PSNR/SSIM & v45->v46 UPGRADE TESTS PASSED! ==="