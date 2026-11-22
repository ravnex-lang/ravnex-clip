"""RAVNEX CLIP original, self-hosted FFmpeg/faster-whisper video engine."""
from __future__ import annotations
import json
import math
import os
import re
import shutil
import subprocess
import tempfile
import threading
from pathlib import Path

SIZES = {"1080p": (1080, 1920), "2K": (1440, 2560), "4K": (2160, 3840)}
FPS = {24, 30, 45, 60, 90, 120}
MODEL = None
MODEL_LOCK = threading.Lock()


def command(args, timeout=14400):
    p = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    if p.returncode:
        raise RuntimeError((p.stderr or p.stdout)[-2200:])
    return p.stdout


def probe(path):
    info = json.loads(command(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", str(path)]))
    video = next((s for s in info["streams"] if s["codec_type"] == "video"), None)
    if not video:
        raise ValueError("Video akışı bulunamadı")
    audio = any(s["codec_type"] == "audio" for s in info["streams"])
    fps = video.get("avg_frame_rate", "30/1")
    a, b = (float(x) for x in fps.split("/"))
    return {"width": int(video["width"]), "height": int(video["height"]), "duration": float(info["format"]["duration"]), "fps": round(a / b if b else 30, 3), "audio": audio}


def transcribe(path, model_name="small", device="cpu"):
    """Real ASR, no hard-coded/generated captions; fails visibly if model unavailable."""
    global MODEL
    try:
        from faster_whisper import WhisperModel
    except ImportError as e:
        raise RuntimeError("Türkçe ASR için faster-whisper yüklenmeli") from e
    with MODEL_LOCK:
        if MODEL is None or getattr(MODEL, "_ravnex_name", None) != (model_name, device):
            MODEL = WhisperModel(model_name, device=device, compute_type="int8" if device == "cpu" else "float16")
            MODEL._ravnex_name = (model_name, device)
        model = MODEL
    segments, _ = model.transcribe(str(path), language="tr", beam_size=5, word_timestamps=True,
                                   vad_filter=True, condition_on_previous_text=False)
    words = []
    for segment in segments:
        for word in segment.words or []:
            value = word.word.strip()
            if value and word.start is not None and word.end is not None and word.end > word.start:
                words.append({"start": round(float(word.start), 3), "end": round(float(word.end), 3), "text": value})
    return words


def select_clips(words, duration, target=30, count=3):
    """Keep complete phrases and prefer sustained speech; no fabricated viral score."""
    if duration <= 0:
        raise ValueError("Video süresi geçersiz")
    target = max(10, min(600, int(target)))
    count = max(1, min(12, int(count)))
    if not words:
        # A silent video is allowed but no subtitles are fabricated.
        return [(min(i * target, max(0, duration - target)), min(duration, (i + 1) * target))
                for i in range(min(count, max(1, math.ceil(duration / target))))]
    phrases, current = [], []
    for word in words:
        if current and (word["start"] - current[-1]["end"] > 1.5 or len(current) >= 28):
            phrases.append(current); current = []
        current.append(word)
        if re.search(r'[.!?…]$', word["text"]):
            phrases.append(current); current = []
    if current: phrases.append(current)
    candidates = []
    for i in range(len(phrases)):
        chunk = []
        for p in phrases[i:]:
            if chunk and p[-1]["end"] - chunk[0]["start"] > target + 7: break
            chunk.extend(p)
            span = chunk[-1]["end"] - chunk[0]["start"]
            if span >= min(target * .55, duration) or p is phrases[-1]:
                density = len(chunk) / max(span, 1)
                punctuation = sum(1 for w in chunk if re.search(r'[.!?]$', w["text"]))
                score = density + min(2, punctuation) * .08 - abs(span - target) * .012
                start = max(0, chunk[0]["start"] - .22)
                end = min(duration, chunk[-1]["end"] + .30)
                candidates.append((score, start, end))
    candidates.sort(reverse=True)
    picked = []
    for _, start, end in candidates:
        if end - start < 1: continue
        overlap = any(max(0, min(end, e) - max(start, s)) > min(end - start, e - s) * .18 for s, e in picked)
        if not overlap:
            picked.append((start, end))
        if len(picked) >= count: break
    if not picked:
        picked = [(max(0, words[0]["start"] - .2), min(duration, words[-1]["end"] + .3))]
    return sorted(picked)


def get_focus(path, start, end, width, height, focus_x=None):
    """Sample Haar frontal faces, prefer stable focus, fallback to motion and manual control."""
    if focus_x is not None:
        return [(0., float(focus_x))]
    try:
        import cv2
        video = cv2.VideoCapture(str(path))
        # OpenCV builds without objdetect/CascadeClassifier can still follow motion.
        cascade = None
        if hasattr(cv2, 'CascadeClassifier') and hasattr(cv2, 'data'):
            possible = cv2.CascadeClassifier(cv2.data.haarcascades + "haarcascade_frontalface_default.xml")
            if not possible.empty():
                cascade = possible
        if not video.isOpened(): return [(0., .5)]
        results, previous = [], None
        t = start
        while t < end:
            video.set(cv2.CAP_PROP_POS_MSEC, t * 1000)
            ok, frame = video.read()
            if not ok: break
            ratio = min(1., 640. / max(frame.shape[0], frame.shape[1]))
            small = cv2.resize(frame, None, fx=ratio, fy=ratio)
            gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
            faces = cascade.detectMultiScale(gray, scaleFactor=1.12, minNeighbors=4, minSize=(25, 25)) if cascade is not None else []
            if len(faces):
                faces = sorted(faces, key=lambda f: f[2] * f[3], reverse=True)[:2]
                center = sum((x + w / 2) * w * h for x, y, w, h in faces) / sum(w*h for x,y,w,h in faces)
                x = center / gray.shape[1]
            elif previous is not None:
                difference = cv2.absdiff(gray, previous)
                col = difference.mean(axis=0)
                x = float(col.argmax()) / max(1, len(col)-1) if col.max() > 5 else .5
            else: x = .5
            results.append((round(t - start, 3), max(.0, min(1., float(x)))))
            previous = gray
            t += 1.0
        video.release()
        if not results: return [(0., .5)]
        # Exponential smoothing reduces abrupt jumps; reset per clip/scene group.
        smooth, last = [], results[0][1]
        for sec, x in results:
            last = last * .72 + x * .28
            smooth.append((sec, last))
        return smooth
    except (ImportError, ValueError):
        return [(0., .5)]


def _ass_time(t):
    n = max(0, int(round(float(t) * 100)))
    return f"{n//360000}:{(n//6000)%60:02d}:{(n//100)%60:02d}.{n%100:02d}"


def ass_escape(value):
    return str(value).replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}").replace("\n", " ")


def write_ass(path, words, start, end, width=1080, height=1920, style="bold", position="bottom"):
    # Bottom-safe margin; captions never cover the full frame.
    font_size = round(width * (.057 if style == "small" else .069))
    margin_v = round(height * .145)
    alignment = {"bottom": 2, "middle": 5, "top": 8}[position]
    foreground = "&H0000FFFF" if style == "yellow" else "&H00FFFFFF"
    background = "&H95000000" if style == "box" else "&H80000000"
    border_style = 3 if style == "box" else 1
    outline = 3 if style == "box" else 5
    title = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {width}
PlayResY: {height}
WrapStyle: 0
ScaledBorderAndShadow: yes
[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Base,Noto Sans,{font_size},{foreground},&H0000FFFF,&H00000000,{background},-1,0,0,0,100,100,0,0,{border_style},{outline},1,{alignment},90,90,{margin_v},1
[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    visible = [w for w in words if w["end"] > start and w["start"] < end]
    groups, group = [], []
    for word in visible:
        if group and (len(group) >= 3 or word["start"] - group[-1]["end"] > .38):
            groups.append(group); group=[]
        group.append(word)
    if group: groups.append(group)
    for grp in groups:
        s = max(0., grp[0]["start"] - start)
        e = min(end-start, grp[-1]["end"] - start + .08)
        if e > s:
            title += f"Dialogue: 0,{_ass_time(s)},{_ass_time(e)},Base,,0,0,0,,{ass_escape(' '.join(w['text'] for w in grp))}\n"
    Path(path).write_text(title, encoding="utf-8")


def render(path, output, start, end, meta, opts, words, work):
    ow, oh = SIZES[opts.get("resolution", "1080p")]
    fps = int(opts.get("fps", 30))
    if fps not in FPS: raise ValueError("Desteklenmeyen FPS")
    focus_x = opts.get("focus_x")
    if focus_x is not None and not 0 <= float(focus_x) <= 1:
        raise ValueError("focus_x 0–1 aralığında olmalıdır")
    w,h = meta["width"],meta["height"]
    if w * 16 > h * 9:
        cw = max(2, int(h * 9 / 16) // 2 * 2); ch = h
    else:
        cw = w; ch = max(2, int(w * 16 / 9) // 2 * 2)
    track = get_focus(path, start, end, w, h, focus_x)
    # Track is sampled at 1Hz. sendcmd updates x position on decoded video frames.
    commands = Path(work) / "focus.txt"
    max_x = max(0, w-cw)
    max_y = max(0, h-ch)
    # Interpolate 1 Hz face/motion samples at 4 Hz to avoid 1-second crop jumps.
    # Manual focus remains constant. All FFmpeg crop coordinates are even.
    duration = max(0., end - start)
    lines = []
    if not track: track = [(0., .5)]
    sample_index = 0
    for frame in range(int(math.ceil(duration * 4)) + 1):
        time = min(duration, frame / 4.)
        while sample_index + 1 < len(track) and track[sample_index + 1][0] <= time:
            sample_index += 1
        s, fx = track[sample_index]
        if sample_index + 1 < len(track):
            next_t, next_x = track[sample_index + 1]
            frac = max(0., min(1., (time - s) / max(.001, next_t - s)))
            fx = fx * (1. - frac) + next_x * frac
        x = int(max(0, min(max_x, fx * w - cw / 2))) // 2 * 2
        y = max_y // 2
        lines.append(f"{time:.3f} crop@rc x {x};")
        if frame == 0: lines.append(f"{time:.3f} crop@rc y {y};")
    commands.write_text("\n".join(lines) + "\n")
    ass = Path(work) / "subtitles.ass"
    write_ass(ass, words, start, end, ow, oh, opts.get("caption_style", "bold"), opts.get("caption_position", "bottom"))
    # FFmpeg draw & ASR are completely local. No external paid API.
    vf = f"setpts=PTS-STARTPTS,sendcmd=f={commands},crop@rc={cw}:{ch}:0:0,scale={ow}:{oh}:flags=lanczos,setsar=1,ass={ass}"
    args = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-ss", str(start), "-i", str(path),
            "-t", str(end-start), "-vf", vf, "-r", str(fps), "-c:v", "libx264", "-preset", "veryfast",
            "-crf", "21", "-pix_fmt", "yuv420p", "-movflags", "+faststart"]
    if meta["audio"]:
        args += ["-map", "0:v:0", "-map", "0:a:0?", "-c:a", "aac", "-b:a", "192k", "-af", "aresample=async=1:first_pts=0"]
    else: args += ["-an"]
    args += [str(output)]
    command(args)
    result = probe(output)
    if not (result["duration"] > 0 and result["width"] == ow and result["height"] == oh):
        raise RuntimeError("Render doğrulaması başarısız")
    return result


def pipeline(source, directory, options=None, provided_words=None, progress=None):
    options = options or {}
    directory = Path(directory); directory.mkdir(parents=True, exist_ok=True)
    info = probe(source)
    if info["duration"] > 4*3600: raise ValueError("Tek video için 4 saat sınırı")
    if progress: progress("transcribing", 10)
    words = provided_words if provided_words is not None else transcribe(source, os.environ.get("RAVNEX_WHISPER_MODEL", "small"), os.environ.get("RAVNEX_WHISPER_DEVICE", "cpu"))
    target = int(options.get("duration", 30)); count=int(options.get("count", 3))
    slices = select_clips(words, info["duration"], target, count)
    clips = []
    for ix, (a,b) in enumerate(slices):
        if progress: progress("rendering", int(20 + 75 * ix/max(1,len(slices))))
        output=directory / f"clip_{ix+1:02d}.mp4"
        with tempfile.TemporaryDirectory(prefix="ravnex-render-") as temporary:
            result = render(source, output, a,b,info,options,words,temporary)
        clips.append({"index":ix, "name":output.name, "start":a,"end":b,"duration":result["duration"],"width":result["width"],"height":result["height"], "fps":result["fps"], "captions":[w for w in words if w["start"] < b and w["end"] > a]})
    return {"source":info,"clips":clips,"warnings":(["İstenen FPS kaynak FPS değerinden yüksek; kareler tekrarlanabilir."] if int(options.get("fps",30)) > info["fps"] else [])}