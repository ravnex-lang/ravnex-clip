"""RAVNEX CLIP: local/self-hosted advanced export.

Deliberately separates the output container specification from source quality:
upscaling does NOT create native detail and high FPS without interpolation
duplicates frames. The original clip remains untouched.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import subprocess
from fractions import Fraction

PRESETS = {
    "1080p": (1080, 1920),
    "2k": (1440, 2560),   # vertical QHD
    "4k": (2160, 3840),   # vertical UHD
}
FRAME_RATES = frozenset((24, 30, 45, 60, 90, 120))


class ExportError(RuntimeError):
    pass


def probe_video(filename: str) -> dict:
    completed = subprocess.run(
        ["ffprobe", "-v", "error", "-select_streams", "v:0",
         "-show_entries", "stream=width,height,avg_frame_rate",
         "-show_entries", "format=duration",
         "-of", "json", filename],
        capture_output=True, text=True, timeout=45,
    )
    if completed.returncode:
        raise ExportError("Cannot read the input video.")
    try:
        parsed = json.loads(completed.stdout)
        stream = parsed["streams"][0]
        rate = float(Fraction(stream["avg_frame_rate"]))
        duration = float(parsed["format"]["duration"])
        width, height = int(stream["width"]), int(stream["height"])
    except (KeyError, IndexError, ValueError, TypeError, ZeroDivisionError):
        raise ExportError("Video metadata is missing or unsupported.") from None
    if duration <= 0 or width <= 0 or height <= 0 or rate <= 0:
        raise ExportError("Invalid source dimensions, duration or frame rate.")
    return {"width": width, "height": height, "fps": rate, "duration": duration}


def export_video(source: str, destination: str, resolution: str = "1080p",
                 fps: int = 30, interpolate: bool = False) -> dict:
    """Render a real, inspectable MP4 at an exact encoded raster and frame rate.

    The source determines content length; this function never repeats/extends
    unrelated footage to fake a 120-second story.
    """
    if resolution not in PRESETS:
        raise ValueError("Resolution must be 1080p, 2k or 4k.")
    if type(fps) is not int or fps not in FRAME_RATES:
        raise ValueError("FPS must be 24, 30, 45, 60, 90 or 120.")
    if not isinstance(interpolate, bool):
        raise ValueError("interpolate must be a boolean.")
    src = Path(source).resolve(strict=True)
    dest = Path(destination).resolve()
    if src == dest:
        raise ValueError("Export cannot overwrite its source.")
    if src.suffix.lower() not in {".mp4", ".mov", ".mkv", ".webm"}:
        raise ValueError("Unsupported source format.")
    if dest.suffix.lower() != ".mp4":
        raise ValueError("Export destination must be MP4.")

    info = probe_video(str(src))
    w, h = PRESETS[resolution]
    filters = [
        f"scale={w}:{h}:flags=lanczos:force_original_aspect_ratio=increase",
        f"crop={w}:{h}",
        "setsar=1",
    ]
    if interpolate and fps > info["fps"]:
        filters.append(f"minterpolate=fps={fps}:mi_mode=mci:mc_mode=obmc")
    else:
        filters.append(f"fps=fps={fps}:round=near")
    filters.append("format=yuv420p")
    dest.parent.mkdir(parents=True, exist_ok=True)
    temporary = dest.with_name(dest.stem + ".incomplete.mp4")
    command = [
        "ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
        "-i", str(src), "-map", "0:v:0", "-map", "0:a:0?",
        "-vf", ",".join(filters),
        "-c:v", "libx264", "-preset", "fast", "-crf", "19",
        "-pix_fmt", "yuv420p", "-r", str(fps),
        "-c:a", "aac", "-b:a", "192k", "-ar", "48000",
        "-movflags", "+faststart", "-map_metadata", "-1",
        "-max_muxing_queue_size", "1024", str(temporary),
    ]
    try:
        done = subprocess.run(
            command, capture_output=True, text=True,
            timeout=int(os.environ.get("RAVNEX_EXPORT_TIMEOUT", "1800")),
        )
        if done.returncode:
            raise ExportError((done.stderr or "FFmpeg export failed.")[-1100:])
        if not temporary.is_file() or temporary.stat().st_size == 0:
            raise ExportError("FFmpeg did not produce an output.")
        actual = probe_video(str(temporary))
        if (actual["width"], actual["height"]) != (w, h):
            raise ExportError("Export dimensions did not match request.")
        if abs(actual["fps"] - fps) > 0.15:
            raise ExportError("Export frame rate did not match request.")
        if abs(actual["duration"] - info["duration"]) > max(1, 2 / info["fps"]):
            raise ExportError("Export duration drifted unexpectedly.")
        os.replace(temporary, dest)
        return {
            **actual,
            "filename": str(dest),
            "source_width": info["width"],
            "source_height": info["height"],
            "source_fps": info["fps"],
            "upscaled": w > info["width"] or h > info["height"],
            "synthetic_frames": fps > info["fps"],
            "interpolated_frames": interpolate and fps > info["fps"],
        }
    finally:
        if temporary.exists():
            temporary.unlink()
