"""CPU-friendly 9:16 render/transcript pipeline with real FFmpeg verification.

No SaaS services, licensing, quotas or mandatory API calls. Optional Gemini
translation/scoring is enabled only with GEMINI_API_KEY.
"""
from __future__ import annotations

import json
import math
import os
from pathlib import Path
import re
import subprocess
import urllib.error
import urllib.request


def run(*args: str, cwd: Path | None = None) -> str:
    result = subprocess.run(list(args), cwd=cwd, capture_output=True, text=True, check=False)
    if result.returncode:
        raise RuntimeError(f"{args[0]} failed ({result.returncode}): {result.stderr[-2000:]}")
    return result.stdout


def probe(path: Path) -> dict:
    info = json.loads(run("ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", str(path)))
    video = next((s for s in info.get("streams", []) if s["codec_type"] == "video"), None)
    if not video:
        raise ValueError("Video akışı bulunamadı")
    duration = float(info["format"].get("duration") or video.get("duration") or 0)
    if duration <= 0:
        raise ValueError("Video süresi okunamadı")
    return {"width": int(video["width"]), "height": int(video["height"]), "duration": duration,
            "video_codec": video.get("codec_name"),
            "audio": any(s["codec_type"] == "audio" for s in info.get("streams", [])),
            "fps": video.get("avg_frame_rate")}


def _timestamp(value: float) -> str:
    milliseconds = max(0, int(round(value * 1000)))
    hours, rem = divmod(milliseconds, 3600000)
    minutes, rem = divmod(rem, 60000)
    seconds, ms = divmod(rem, 1000)
    return f"{hours:02d}:{minutes:02d}:{seconds:02d},{ms:03d}"


def _seconds(timestamp: str) -> float:
    m = re.fullmatch(r"(\d{2}):(\d{2}):(\d{2})[,.](\d{3})", timestamp.strip())
    if not m:
        raise ValueError(f"Geçersiz SRT zaman kodu: {timestamp!r}")
    h, minute, sec, ms = (int(n) for n in m.groups())
    if minute > 59 or sec > 59:
        raise ValueError("Geçersiz zaman kodu")
    return h * 3600 + minute * 60 + sec + ms / 1000


def parse_srt(raw: str) -> list[dict]:
    result = []
    raw = raw.replace("\ufeff", "").replace("\r\n", "\n").replace("\r", "\n")
    for block in re.split(r"\n\s*\n", raw.strip()):
        lines = block.strip().splitlines()
        if not lines:
            continue
        times_idx = next((i for i, line in enumerate(lines[:2]) if "-->" in line), -1)
        if times_idx < 0:
            raise ValueError("SRT zaman satırı eksik")
        a, b = lines[times_idx].split("-->", 1)
        start, end = _seconds(a), _seconds(b)
        if end <= start:
            raise ValueError("SRT bitiş zamanı başlangıçtan büyük olmalı")
        text = " ".join(line.strip() for line in lines[times_idx+1:] if line.strip())
        if text:
            result.append({"start": start, "end": end, "text": text})
    if not result:
        raise ValueError("SRT içinde altyazı bulunamadı")
    return sorted(result, key=lambda c: c["start"])


def to_srt(captions: list[dict]) -> str:
    return "\n\n".join(
        f"{i}\n{_timestamp(item['start'])} --> {_timestamp(item['end'])}\n{item['text']}"
        for i, item in enumerate(captions, 1)
    ) + ("\n" if captions else "")


def relative_captions(captions: list[dict], start: float, end: float) -> list[dict]:
    result = []
    for c in captions:
        if c["end"] <= start or c["start"] >= end:
            continue
        result.append({"start": max(0.0, c["start"] - start),
                       "end": min(end-start, c["end"] - start), "text": c["text"]})
    return result


def transcribe(source: Path) -> tuple[list[dict], str]:
    try:
        from faster_whisper import WhisperModel
    except ImportError as exc:
        raise RuntimeError("ASR için 'pip install faster-whisper' gerekli; alternatif olarak SRT yükleyin") from exc
    model = WhisperModel(os.getenv("WHISPER_MODEL", "base"),
                         device=os.getenv("WHISPER_DEVICE", "cpu"),
                         compute_type=os.getenv("WHISPER_COMPUTE", "int8"))
    segments, info = model.transcribe(str(source), beam_size=5, vad_filter=True,
                                      word_timestamps=True, condition_on_previous_text=False)
    captions: list[dict] = []
    for segment in segments:
        words = getattr(segment, "words", None) or []
        if words:
            chunk, start, end = [], None, None
            for w in words:
                word = (w.word or "").strip()
                if not word:
                    continue
                if start is None:
                    start = float(w.start or segment.start)
                end = float(w.end or segment.end)
                chunk.append(word)
                if len(" ".join(chunk)) >= 54 or len(chunk) >= 10 or (end-start) >= 3.5:
                    captions.append({"start": start, "end": end, "text": " ".join(chunk)})
                    chunk, start, end = [], None, None
            if chunk and start is not None and end is not None:
                captions.append({"start": start, "end": end, "text": " ".join(chunk)})
        elif segment.text.strip():
            captions.append({"start": float(segment.start), "end": float(segment.end),
                             "text": segment.text.strip()})
    if not captions:
        raise ValueError("Konuşma algılanamadı. Manuel SRT yükleyerek devam edebilirsiniz")
    return captions, info.language


def gemini_json(prompt: str) -> object:
    key = os.getenv("GEMINI_API_KEY", "").strip()
    if not key:
        raise RuntimeError("Yabancı dilden Türkçeye çeviri için GEMINI_API_KEY gerekiyor")
    model = os.getenv("RAVNEX_GEMINI_MODEL", "gemini-2.5-flash-lite")
    if not re.fullmatch(r"[a-zA-Z0-9_.-]+", model):
        raise ValueError("Geçersiz Gemini model adı")
    endpoint = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
    body = {"contents": [{"parts": [{"text": prompt}]}],
            "generationConfig": {"responseMimeType": "application/json", "temperature": 0.1}}
    request = urllib.request.Request(endpoint, data=json.dumps(body).encode("utf-8"), method="POST",
                                     headers={"Content-Type": "application/json", "x-goog-api-key": key})
    try:
        with urllib.request.urlopen(request, timeout=120) as response:
            payload = json.load(response)
    except urllib.error.HTTPError as exc:
        raise RuntimeError(f"Gemini API HTTP {exc.code}: {exc.read(250).decode(errors='replace')}") from exc
    try:
        return json.loads(payload["candidates"][0]["content"]["parts"][0]["text"])
    except (KeyError, IndexError, ValueError, TypeError) as exc:
        raise RuntimeError("Gemini beklenen JSON çıktısını vermedi") from exc


def translate_to_tr(captions: list[dict]) -> list[dict]:
    if not captions:
        return []
    translated = []
    # Bounded batches keep requests cheap and within model output limits.
    for offset in range(0, len(captions), 35):
        subset = captions[offset:offset+35]
        values = [{"id": i, "text": c["text"]} for i, c in enumerate(subset)]
        result = gemini_json("Translate the following spoken subtitles into natural Turkish. "
                             "Keep meaning, do not add information. Return ONLY a JSON array "
                             "of objects with integer id and Turkish text; preserve all ids exactly.\n" +
                             json.dumps(values, ensure_ascii=False))
        if not isinstance(result, list) or len(result) != len(subset):
            raise RuntimeError("Çeviri sonuç sayısı uyuşmuyor")
        translation_map = {item["id"]: item["text"] for item in result
                           if isinstance(item, dict) and isinstance(item.get("id"), int)
                           and isinstance(item.get("text"), str)}
        if set(translation_map) != set(range(len(subset))):
            raise RuntimeError("Çeviri kimlikleri uyuşmuyor")
        for i, c in enumerate(subset):
            translated.append({**c, "text": translation_map[i].strip()})
    return translated


def select_windows(captions: list[dict], duration: float, count: int = 3,
                   seconds: float = 30.0) -> list[dict]:
    """Deterministic speech-density fallback (NOT semantic AI ranking)."""
    if not 1 <= count <= 20 or not 5 <= seconds <= 180:
        raise ValueError("Klip sayısı 1-20, süre 5-180 saniye arasında olmalı")
    window = min(seconds, duration)
    if duration <= window + 1:
        return [{"start": 0.0, "end": duration, "score": 0.0}]
    step = min(5.0, max(1.0, window / 5))
    starts = [i * step for i in range(math.floor((duration-window)/step)+1)]
    starts.append(max(0.0, duration-window))
    candidates = []
    for start in starts:
        end = start + window
        words = sum(len(c["text"].split()) for c in captions
                    if c["start"] < end and c["end"] > start)
        # Prefer a speaking segment and avoid clipped opening/closing sentences.
        boundary_cost = sum(1 for c in captions
                            if c["start"] < start < c["end"] or c["start"] < end < c["end"])
        score = words - 2 * boundary_cost
        candidates.append({"start": round(start, 3), "end": round(end, 3), "score": score})
    candidates.sort(key=lambda c: (-c["score"], c["start"]))
    picked = []
    for candidate in candidates:
        if all(candidate["end"] <= p["start"] or candidate["start"] >= p["end"] for p in picked):
            picked.append(candidate)
            if len(picked) == count:
                break
    return sorted(picked, key=lambda c: c["start"])


def render(source: Path, output: Path, start: float, end: float, captions: list[dict],
           *, preset: str = "veryfast") -> dict:
    """Always renders validated 1080x1920 H.264/AAC MP4 and adjacent SRT."""
    source, output = Path(source).resolve(), Path(output).resolve()
    meta = probe(source)
    if start < 0 or end <= start or end > meta["duration"] + 0.15:
        raise ValueError("Geçersiz kesim başlangıcı/bitişi")
    if not re.fullmatch(r"clip_\d+\.mp4", output.name):
        raise ValueError("Çıktı adı clip_NN.mp4 biçiminde olmalı")
    output.parent.mkdir(parents=True, exist_ok=True)
    srt = output.with_suffix(".srt")
    # The input is relative because FFmpeg's subtitles filter cannot safely
    # parse unescaped paths with colons or quotes. Fixed filename is safe.
    srt.write_text(to_srt(captions), encoding="utf-8")
    vf = "scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920,setsar=1,fps=30,format=yuv420p"
    if captions:
        vf += ",subtitles=filename=" + srt.name + ":force_style='FontName=DejaVu Sans,FontSize=21,Alignment=2,MarginV=170,Outline=2,Shadow=0'"
    tmp = output.with_name(output.stem + "_partial.mp4")
    command = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-ss", str(start),
               "-i", str(source), "-t", str(end-start), "-map", "0:v:0"]
    if meta["audio"]:
        command += ["-map", "0:a:0"]
    command += ["-vf", vf, "-c:v", "libx264", "-preset", preset, "-crf", "23",
                "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", str(tmp)]
    try:
        run(*command, cwd=output.parent)
        final_meta = probe(tmp)
        if final_meta["width"] != 1080 or final_meta["height"] != 1920 or final_meta["video_codec"] != "h264":
            raise RuntimeError("MP4 çözünürlük veya codec doğrulaması başarısız")
        if not (0.5 <= final_meta["duration"] <= (end-start)+2):
            raise RuntimeError("MP4 süre doğrulaması başarısız")
        os.replace(tmp, output)
        return final_meta
    finally:
        tmp.unlink(missing_ok=True)
