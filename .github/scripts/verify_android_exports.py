"""Verify the generated Android MP4 bitstreams, subtitle pixels and face path."""
import hashlib
import json
import re
import subprocess
import sys
from fractions import Fraction
from pathlib import Path
from zipfile import ZipFile

root = Path(sys.argv[1])
project = json.loads((root / "project.json").read_text())
reference = json.loads((root / "reference.json").read_text())


def words(text):
    return re.findall(r"[^\W_]+", text.replace("I", "ı").replace("İ", "i").lower())


def distance(left, right):
    row = list(range(len(right) + 1))
    for i, word in enumerate(left, 1):
        current = [i]
        for j, other in enumerate(right, 1):
            current.append(min(current[-1] + 1, row[j] + 1, row[j - 1] + (word != other)))
        row = current
    return row[-1]


expected = words(" ".join(reference))
actual = words(" ".join(token[0] for token in project["words"]))
wer = distance(expected, actual) / len(expected)
results = {"turkish_human_voice_wer": wer, "transcript": " ".join(actual), "clips": []}


def frame(path, stamp, crop=None):
    filter_spec = "scale=360:640" if crop is None else f"crop=1080:1920:{crop}:0,scale=360:640"
    return subprocess.check_output(["ffmpeg", "-hide_banner", "-loglevel", "error", "-ss", str(stamp),
                                    "-i", str(path), "-frames:v", "1", "-vf", filter_spec,
                                    "-pix_fmt", "rgb24", "-f", "rawvideo", "-"])


assert len(project["clips"]) >= 2
for clip in project["clips"]:
    path = root / (clip["id"] + ".mp4")
    video = json.loads(subprocess.check_output(["ffprobe", "-v", "error", "-show_streams",
                                               "-show_format", "-of", "json", str(path)]))
    picture = next(track for track in video["streams"] if track["codec_type"] == "video")
    audio = next(track for track in video["streams"] if track["codec_type"] == "audio")
    assert picture["codec_name"] == "h264" and audio["codec_name"] == "aac", path
    dims = (picture["width"], picture["height"])
    if any(abs(tag.get("rotation", 0)) == 90 for tag in picture.get("side_data_list", [])):
        dims = dims[::-1]
    assert dims == (1080, 1920), path
    assert abs(float(Fraction(picture["avg_frame_rate"])) - 24) < 0.35, path
    duration = (clip["end"] - clip["start"]) / 1000
    assert abs(float(video["format"]["duration"]) - duration) < 0.30, path
    assert abs(float(audio["duration"]) - float(picture["duration"])) < 0.25, path
    points = [point[1] for point in clip["track"] if point[3]]
    assert len(points) > 2 and max(points) - min(points) > 0.07, ("Face movement", path)
    moving_crop = False
    for time, x, _, face in sorted(clip["track"], key=lambda p: abs(p[1] - 0.5), reverse=True)[:12]:
        if not face or not clip["start"] + 100 < time < clip["end"] - 100:
            continue
        left = min(720, max(0, round(x * 1800 - 540)))
        if abs(left - 360) < 100:
            continue
        def section(rgb):
            return rgb[360 * 170 * 3:360 * 360 * 3]
        expected_crop = section(frame("/tmp/ravnex-source.mp4", time / 1000, left))
        unchanged = section(frame("/tmp/ravnex-source.mp4", time / 1000, 360))
        exported = section(frame(path, (time - clip["start"]) / 1000))
        if len(exported) != len(expected_crop) or len(exported) != len(unchanged):
            continue
        moving_error = sum(abs(a - b) for a, b in zip(exported, expected_crop))
        static_error = sum(abs(a - b) for a, b in zip(exported, unchanged))
        if moving_error < 0.75 * static_error:
            moving_crop = True
            break
    assert moving_crop, ("Rendered crop did not match face trajectory", path)
    seen = 0
    for _, _, tokens in clip["captions"][:12]:
        if not tokens:
            continue
        _, start, end = max(tokens, key=lambda word: word[2] - word[1])
        stamp = ((start + end) / 2 - clip["start"]) / 1000
        if not 0.05 < stamp < duration - 0.05:
            continue
        sample = frame(path, stamp)
        bottom = sample[360 * 420 * 3:360 * 600 * 3]
        seen += sum(1 for r, g, b in zip(bottom[0::3], bottom[1::3], bottom[2::3])
                    if r > 168 and g > 130 and b + 40 < g) > 15
        if seen >= 3:
            break
    assert seen >= 2, ("Timed yellow subtitle pixels not visible", path)
    results["clips"].append({"id": clip["id"], "duration": duration, "resolution": "1080x1920",
                             "fps": picture["avg_frame_rate"], "subtitle_frames": seen,
                             "face_x_range": max(points) - min(points)})
with ZipFile(root / "RAVNEX-CLIP.zip") as bundle:
    entries = bundle.infolist()
    assert len(entries) == len(results["clips"]), "ZIP must contain each generated MP4 once"
    expected_files = set()
    for clip in results["clips"]:
        with (root / (clip["id"] + ".mp4")).open("rb") as video:
            expected_files.add(hashlib.file_digest(video, "sha256").hexdigest())

    bundled_files = set()
    for entry in entries:
        assert entry.filename.endswith(".mp4") and not entry.is_dir(), entry.filename
        with bundle.open(entry) as video:
            bundled_files.add(hashlib.file_digest(video, "sha256").hexdigest())
    assert bundled_files == expected_files, "ZIP video bytes differ from the verified MP4s"
    results["zip_mp4s_verified"] = len(entries)

(root / "metrics.json").write_text(json.dumps(results, ensure_ascii=False, indent=2))
print(json.dumps(results, ensure_ascii=False, indent=2))
assert wer <= 0.45, "Turkish ASR WER exceeded the integration ceiling"
