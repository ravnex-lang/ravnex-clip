"""Private, mobile-friendly RAVNEX CLIP upload/process/download API."""
from __future__ import annotations

from fastapi import BackgroundTasks, Depends, FastAPI, File, Form, HTTPException, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, PlainTextResponse
from fastapi.security import HTTPBasic, HTTPBasicCredentials
from pydantic import BaseModel
import json
import os
from pathlib import Path
import re
import secrets
import threading
import uuid

from .pipeline import parse_srt, probe, relative_captions, render, select_windows, to_srt, transcribe, translate_to_tr

app = FastAPI(title="RAVNEX CLIP – Private", docs_url=None, redoc_url=None, openapi_url=None)
security = HTTPBasic(auto_error=False)
render_lock = threading.Lock()  # jobs are unlimited, one CPU render at a time


def auth(credentials: HTTPBasicCredentials | None = Depends(security)) -> None:
    expected = os.getenv("RAVNEX_CLIP_PASSWORD", "")
    username = os.getenv("RAVNEX_CLIP_USERNAME", "ravnex")
    if not expected:
        raise HTTPException(503, "Özel erişim şifresi yapılandırılmamış")
    if (credentials is None or not secrets.compare_digest(credentials.username.encode(), username.encode())
            or not secrets.compare_digest(credentials.password.encode(), expected.encode())):
        raise HTTPException(401, "Giriş gerekli", headers={"WWW-Authenticate": 'Basic realm="RAVNEX CLIP"'})


def data_dir() -> Path:
    folder = Path(os.getenv("RAVNEX_DATA_DIR", "/tmp/ravnex-clip-data")).resolve()
    folder.mkdir(parents=True, exist_ok=True)
    return folder


def folder_for(job_id: str) -> Path:
    if not re.fullmatch(r"[0-9a-f]{32}", job_id):
        raise HTTPException(404, "İş bulunamadı")
    folder = data_dir() / job_id
    if not folder.is_dir():
        raise HTTPException(404, "İş bulunamadı")
    return folder


def write_state(folder: Path, state: dict) -> None:
    temp = folder / "state.tmp"
    temp.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(temp, folder / "state.json")


def state_of(folder: Path) -> dict:
    try:
        return json.loads((folder / "state.json").read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        raise HTTPException(500, "İş durumu okunamadı") from exc


def process_job(job_id: str, count: int, seconds: float, translate: bool, source_language: str) -> None:
    folder = folder_for(job_id)
    with render_lock:
        try:
            status = {"id": job_id, "status": "processing", "progress": "Kaynak video doğrulanıyor", "clips": []}
            write_state(folder, status)
            source = folder / "source.mp4"
            meta = probe(source)
            status["source"] = meta
            if (folder / "input.srt").exists():
                captions = parse_srt((folder / "input.srt").read_text(encoding="utf-8-sig"))
                detected = source_language
            else:
                status["progress"] = "Konuşma tanınıyor (Faster-Whisper)"
                write_state(folder, status)
                captions, detected = transcribe(source)
            status["source_language"] = detected
            status["selection_method"] = "speech_density_heuristic"
            status["progress"] = "Klip aralıkları seçiliyor"
            write_state(folder, status)
            windows = select_windows(captions, meta["duration"], count, seconds)
            for i, window in enumerate(windows, 1):
                status["progress"] = f"{i}/{len(windows)} klip hazırlanıyor"
                write_state(folder, status)
                rel = relative_captions(captions, window["start"], window["end"])
                if translate and detected.lower() != "tr":
                    if detected == "auto":
                        raise ValueError("SRT yükleyerek çeviri istiyorsanız kaynak dili seçin")
                    rel = translate_to_tr(rel)
                filename = f"clip_{i:02d}.mp4"
                result = render(source, folder / filename, window["start"], window["end"], rel)
                status["clips"].append({"index": i, "start": window["start"], "end": window["end"],
                                        "mp4": filename, "srt": f"clip_{i:02d}.srt", "metadata": result})
                write_state(folder, status)
            status["status"] = "completed"
            status["progress"] = "MP4 ve SRT dosyaları doğrulandı"
            write_state(folder, status)
        except Exception as exc:
            status = state_of(folder)
            status.update({"status": "failed", "progress": "İşlem başarısız", "error": str(exc)[:1200]})
            write_state(folder, status)


@app.get("/", response_class=HTMLResponse, dependencies=[Depends(auth)])
def index():
    return (Path(__file__).parent / "index.html").read_text(encoding="utf-8")


@app.get("/health", dependencies=[Depends(auth)])
def health():
    return {"ok": True}


@app.post("/api/jobs", dependencies=[Depends(auth)], status_code=202)
async def create_job(background: BackgroundTasks, video: UploadFile = File(...),
                     subtitles: UploadFile | None = File(None), count: int = Form(3),
                     seconds: float = Form(30.0), translate: bool = Form(True),
                     source_language: str = Form("auto")):
    if not 1 <= count <= 20 or not 5 <= seconds <= 180:
        raise HTTPException(422, "Klip sayısı 1-20, süre 5-180 saniye olmalı")
    if source_language not in {"auto", "tr", "en", "es", "de", "fr", "it", "ru", "ar"}:
        raise HTTPException(422, "Desteklenmeyen kaynak dili")
    if subtitles and subtitles.filename and translate and source_language == "auto":
        raise HTTPException(422, "SRT çevirisi için kaynak dilini seçin; Türkçe SRT ise Türkçe seçin")
    if not (video.filename or "").lower().endswith((".mp4", ".mov", ".mkv", ".webm", ".m4v")):
        raise HTTPException(422, "MP4/MOV/MKV/WEBM/M4V video yükleyin")
    job_id = uuid.uuid4().hex
    folder = data_dir() / job_id
    folder.mkdir(mode=0o700)
    try:
        with (folder / "source.mp4").open("wb") as output:
            while chunk := await video.read(1024 * 1024):
                output.write(chunk)
        if subtitles and subtitles.filename:
            raw = await subtitles.read()
            if len(raw) > 5 * 1024 * 1024:
                raise HTTPException(422, "SRT dosyası çok büyük")
            try:
                parsed = parse_srt(raw.decode("utf-8-sig"))
            except (ValueError, UnicodeError) as exc:
                raise HTTPException(422, f"SRT okunamadı: {exc}") from exc
            (folder / "input.srt").write_text(to_srt(parsed), encoding="utf-8")
        try:
            probe(folder / "source.mp4")
        except (ValueError, RuntimeError) as exc:
            raise HTTPException(422, f"Video okunamadı: {str(exc)[:150]}") from exc
        write_state(folder, {"id": job_id, "status": "queued", "progress": "Sırada", "clips": []})
        background.add_task(process_job, job_id, count, seconds, translate, source_language)
        return {"job_id": job_id, "status": "queued"}
    except Exception:
        # An incomplete upload must not remain as a valid job.
        if not (folder / "state.json").exists():
            import shutil
            shutil.rmtree(folder, ignore_errors=True)
        raise
    finally:
        await video.close()
        if subtitles:
            await subtitles.close()


@app.get("/api/jobs/{job_id}", dependencies=[Depends(auth)])
def job_info(job_id: str):
    return state_of(folder_for(job_id))


@app.get("/api/jobs/{job_id}/files/{filename}", dependencies=[Depends(auth)])
def download(job_id: str, filename: str):
    folder = folder_for(job_id)
    if not re.fullmatch(r"clip_\d{2}\.(mp4|srt)", filename):
        raise HTTPException(404, "Dosya bulunamadı")
    state = state_of(folder)
    if not any(filename in (c["mp4"], c["srt"]) for c in state.get("clips", [])):
        raise HTTPException(404, "Dosya bulunamadı")
    path = folder / filename
    if not path.is_file():
        raise HTTPException(404, "Dosya bulunamadı")
    return FileResponse(path, media_type="video/mp4" if filename.endswith(".mp4") else "text/plain; charset=utf-8",
                        filename=filename)


class EditRequest(BaseModel):
    start: float
    end: float
    srt: str


@app.put("/api/jobs/{job_id}/clips/{index}", dependencies=[Depends(auth)])
def edit_clip(job_id: str, index: int, edit: EditRequest):
    folder = folder_for(job_id)
    with render_lock:
        state = state_of(folder)
        if state.get("status") != "completed":
            raise HTTPException(409, "İş tamamlanmadan düzenlenemez")
        clip = next((c for c in state["clips"] if c["index"] == index), None)
        if clip is None:
            raise HTTPException(404, "Klip bulunamadı")
        if edit.start < 0 or edit.end <= edit.start or edit.end > state["source"]["duration"]:
            raise HTTPException(422, "Kesim aralığı geçersiz")
        try:
            captions = parse_srt(edit.srt)
            if any(c["end"] > edit.end-edit.start + 0.1 for c in captions):
                raise ValueError("SRT zamanları klip süresini aşıyor (klibe göre sıfırdan başlamalı)")
            result = render(folder / "source.mp4", folder / clip["mp4"], edit.start, edit.end, captions)
        except (ValueError, RuntimeError) as exc:
            raise HTTPException(422, str(exc)[:1200]) from exc
        clip.update({"start": edit.start, "end": edit.end, "metadata": result})
        write_state(folder, state)
        return clip


@app.get("/api/jobs/{job_id}/clips/{index}/subtitles", dependencies=[Depends(auth)], response_class=PlainTextResponse)
def get_subtitles(job_id: str, index: int):
    folder = folder_for(job_id)
    state = state_of(folder)
    clip = next((c for c in state.get("clips", []) if c["index"] == index), None)
    if not clip:
        raise HTTPException(404, "Klip bulunamadı")
    return (folder / clip["srt"]).read_text(encoding="utf-8")
