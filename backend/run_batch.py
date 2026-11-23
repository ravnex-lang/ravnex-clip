"""RAVNEX CLIP one-shot GitHub Actions worker. No always-on video server required."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path

from engine import FPS, SIZES, pipeline, probe


def main():
    parser = argparse.ArgumentParser(description="Transcribe and render vertical MP4 shorts")
    parser.add_argument("--input", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--duration", type=int, default=30)
    parser.add_argument("--count", type=int, default=3)
    parser.add_argument("--resolution", default="1080p", choices=list(SIZES))
    parser.add_argument("--fps", type=int, default=30, choices=sorted(FPS))
    parser.add_argument("--model", default="small", choices=["tiny", "base", "small", "medium"])
    parser.add_argument("--smoke", action="store_true",
                        help="Synthetic build/render verification only; does NOT verify AI ASR.")
    args = parser.parse_args()
    source = Path(args.input).resolve()
    output = Path(args.out).resolve()
    if not source.is_file() or source.stat().st_size == 0:
        parser.error("Input video missing or empty")
    if not 10 <= args.duration <= 600:
        parser.error("Duration must be between 10 and 600 seconds")
    if not 1 <= args.count <= 12:
        parser.error("Count must be between 1 and 12")
    meta = probe(source)
    if meta["duration"] > 4 * 3600:
        parser.error("Input is longer than 4 hours; one-shot runner cannot process it")
    if source.stat().st_size > 2 * 1024**3:
        parser.error("Input is over 2 GB")
    output.mkdir(parents=True, exist_ok=True)
    os.environ["RAVNEX_WHISPER_MODEL"] = args.model
    os.environ["RAVNEX_WHISPER_DEVICE"] = "cpu"
    opts = {
        "duration": args.duration,
        "count": args.count,
        "resolution": args.resolution,
        "fps": args.fps,
        "caption_style": "bold",
        "caption_position": "bottom",
    }

    def progress(stage, percentage):
        print(f"RAVNEX {stage}: {percentage}%", flush=True)

    if args.smoke:
        print("SMOKE ONLY: synthetic MP4, no AI transcription.", flush=True)
        result = pipeline(source, output, opts, provided_words=[], progress=progress)
    else:
        result = pipeline(source, output, opts, progress=progress)
    report = {
        "mode": "synthetic-smoke-no-ai" if args.smoke else "actual-ai-worker",
        "input": {"duration": meta["duration"], "width": meta["width"],
                  "height": meta["height"], "fps": meta["fps"], "audio": meta["audio"]},
        "output": result,
        "limitations": [
            "Semantic highlights are heuristic; not verified viral detection.",
            "Speech-to-text may contain errors.",
            "FPS above source FPS duplicates/interpolates no new motion detail.",
            "Transcoding does not create original 4K detail.",
            "Outputs and upload are temporary GitHub Action artifacts, not a phone app.",
        ],
    }
    (output / "run_report.json").write_text(
        json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8"
    )
    print("Ready MP4 outputs: " + ", ".join(c["name"] for c in result["clips"]), flush=True)
    if not result["clips"]:
        raise RuntimeError("No clips were rendered")


if __name__ == "__main__":
    main()
