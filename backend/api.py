"""Private single-user RAVNEX CLIP API. No billing, analytics or cloud API dependencies."""
from __future__ import annotations
import json
import os
import re
import secrets
import shutil
import threading
import uuid
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urlparse

from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import FileResponse
from pydantic import BaseModel
from engine import pipeline, probe, render, SIZES, FPS
import tempfile

ROOT = Path(os.environ.get('RAVNEX_DATA', './ravnex-data')).resolve()
ROOT.mkdir(parents=True, exist_ok=True)
API_KEY = os.environ.get('RAVNEX_API_KEY', '')
MAX_BYTES = int(os.environ.get('RAVNEX_MAX_UPLOAD_BYTES', 2 * 1024**3))
QUEUE = ThreadPoolExecutor(max_workers=1, thread_name_prefix='ravnex-worker')
LOCK = threading.RLock()
JOBS: dict[str, dict] = {}
app = FastAPI(title='RAVNEX CLIP Local Engine', version='0.1.0')



def persist_job(job):
    """Durable private job metadata; atomic write before announcing ready state."""
    location = Path(job['directory']).resolve()
    if location.parent != ROOT.resolve():
        raise ValueError('İş klasörü geçersiz')
    location.mkdir(parents=True, exist_ok=True)
    tmp = location / '.state.partial'
    tmp.write_text(json.dumps(job, ensure_ascii=False), encoding='utf-8')
    os.replace(tmp, location / 'state.json')


def restore_jobs():
    """Recover completed jobs on restart; interrupted jobs remain transparently failed."""
    recovered = {}
    for state in ROOT.glob('*/state.json'):
        try:
            job = json.loads(state.read_text('utf-8'))
            if job['id'] != state.parent.name: continue
            if Path(job['directory']).resolve() != state.parent.resolve(): continue
            if job['state'] not in ('ready', 'error'):
                job['state'] = 'error'
                job['error'] = 'Sunucu işlem sırasında yeniden başlatılmış; videoyu tekrar gönderin.'
                job['progress'] = 0
                persist_job(job)
            recovered[job['id']] = job
        except (KeyError, ValueError, OSError, json.JSONDecodeError):
            continue
    with LOCK:
        JOBS.update(recovered)
    return len(recovered)


restore_jobs()

def guard(x_api_key):
    if API_KEY and not secrets.compare_digest(x_api_key or '', API_KEY):
        raise HTTPException(401, 'Geçersiz erişim anahtarı')
    if not API_KEY:
        raise HTTPException(503, 'RAVNEX_API_KEY sunucuda ayarlanmalı')


def validate_options(value):
    if isinstance(value, str):
        try: value = json.loads(value)
        except json.JSONDecodeError: raise HTTPException(422, 'Geçersiz ayar JSON')
    if not isinstance(value, dict): raise HTTPException(422, 'Ayar nesnesi bekleniyor')
    opts = {
        'duration': int(value.get('duration', 30)),
        'count': int(value.get('count', 3)),
        'resolution': str(value.get('resolution', '1080p')),
        'fps': int(value.get('fps', 30)),
        'caption_style': str(value.get('caption_style', 'bold')),
        'caption_position': str(value.get('caption_position', 'bottom')),
    }
    if opts['duration'] < 10 or opts['duration'] > 600: raise HTTPException(422, 'Süre 10–600 saniye arasında olmalı')
    if opts['count'] < 1 or opts['count'] > 12: raise HTTPException(422, 'Klip sayısı 1–12 arasında olmalı')
    if opts['resolution'] not in SIZES or opts['fps'] not in FPS: raise HTTPException(422, 'Geçersiz kalite/FPS seçimi')
    if opts['caption_style'] not in ('bold','small','yellow','box'): raise HTTPException(422, 'Geçersiz altyazı stili')
    if opts['caption_position'] not in ('bottom','middle','top'): raise HTTPException(422, 'Geçersiz altyazı konumu')
    if 'focus_x' in value and value['focus_x'] is not None:
        try: opts['focus_x'] = float(value['focus_x'])
        except (ValueError, TypeError): raise HTTPException(422, 'Geçersiz kadraj')
        if not 0 <= opts['focus_x'] <= 1: raise HTTPException(422, 'Kadraj 0–1 arasında olmalı')
    return opts


def public(job):
    return {k: v for k,v in job.items() if k not in ('directory','source','options')}


def progress(job_id, phase, amount):
    with LOCK:
        JOBS[job_id]['state'] = phase
        JOBS[job_id]['progress'] = amount
        persist_job(JOBS[job_id])


def worker(job_id, link=None):
    with LOCK:
        record = JOBS[job_id].copy()
    try:
        source = Path(record['source']); directory = Path(record['directory'])
        if link:
            progress(job_id, 'downloading', 2)
            try:
                import yt_dlp
            except ImportError as e:
                raise RuntimeError('Bağlantı indirmek için yt-dlp yüklenmelidir') from e
            with yt_dlp.YoutubeDL({
                'format': 'bestvideo[ext=mp4]+bestaudio[ext=m4a]/best[ext=mp4]/best',
                'merge_output_format':'mp4', 'outtmpl': str(directory/'download.%(ext)s'),
                'noplaylist':True, 'quiet':True,
                'max_filesize':MAX_BYTES, 'socket_timeout':30,
            }) as ydl:
                ydl.download([link])
            candidates = sorted(directory.glob('download.*'))
            if not candidates: raise RuntimeError('Bağlantıdan desteklenen video indirilemedi')
            source = candidates[0]
            with LOCK: JOBS[job_id]['source'] = str(source)
        result = pipeline(source, directory, record['options'], progress=lambda state,percent:progress(job_id,state,percent))
        result['source_info'] = result.pop('source')
        with LOCK:
            JOBS[job_id].update(result)
            JOBS[job_id]['state']='ready'; JOBS[job_id]['progress']=100
            persist_job(JOBS[job_id])
    except Exception as e:
        with LOCK:
            JOBS[job_id]['state']='error'; JOBS[job_id]['error']=str(e)[:500]; JOBS[job_id]['progress']=0
            persist_job(JOBS[job_id])


def create_job(source, opts, url=None):
    job_id = uuid.uuid4().hex
    directory = ROOT / job_id
    directory.mkdir(parents=True, exist_ok=False)
    record = {'id': job_id, 'state':'queued','progress':0, 'source':str(source),
              'directory':str(directory),'options':opts,'clips':[], 'warnings':[]}
    with LOCK:
        JOBS[job_id] = record
        persist_job(record)
    QUEUE.submit(worker, job_id, url)
    return public(record)


@app.get('/health')
def health():
    return {'ok':shutil.which('ffmpeg') is not None and shutil.which('ffprobe') is not None,
            'model':'faster-whisper (lazy-load)', 'private': True, 'version':'0.1.0'}


@app.post('/jobs/file')
async def file_job(video: UploadFile = File(...), settings: str = Form('{}'), x_api_key: str | None = Header(None)):
    guard(x_api_key)
    opts = validate_options(settings)
    job_id = uuid.uuid4().hex
    directory = ROOT / job_id
    directory.mkdir(parents=True, exist_ok=False)
    output = directory / 'input.mp4'
    total = 0
    try:
        with output.open('wb') as out:
            while chunk := await video.read(1024 * 1024):
                total += len(chunk)
                if total > MAX_BYTES: raise HTTPException(413, 'Video boyut sınırı aşıldı')
                out.write(chunk)
        probe(output)
    except Exception:
        shutil.rmtree(directory, ignore_errors=True)
        raise
    finally:
        await video.close()
    record = {'id': job_id, 'state':'queued','progress':0, 'source':str(output),
              'directory':str(directory),'options':opts,'clips':[], 'warnings':[]}
    with LOCK:
        JOBS[job_id] = record
        persist_job(record)
    QUEUE.submit(worker, job_id)
    return public(record)


class URLJob(BaseModel):
    url: str
    settings: dict = {}


@app.post('/jobs/url')
def url_job(payload: URLJob, x_api_key: str | None = Header(None)):
    guard(x_api_key)
    parsed = urlparse(payload.url)
    host = (parsed.hostname or '').lower()
    # Only known video provider web URLs, never arbitrary internal/public URLs (SSRF).
    if parsed.scheme != 'https' or host not in ('youtube.com','www.youtube.com','m.youtube.com','youtu.be','vimeo.com','www.vimeo.com'):
        raise HTTPException(422, 'Yalnızca HTTPS YouTube/Vimeo video bağlantıları desteklenir')
    if parsed.username or parsed.password or not parsed.path or any(x in parsed.path.lower() for x in ('/playlist','/channel','/user','/@')):
        raise HTTPException(422, 'Tek video bağlantısı gerekli')
    opts = validate_options(payload.settings)
    return create_job(ROOT / 'pending', opts, payload.url)


@app.get('/jobs/{job_id}')
def get_job(job_id: str, x_api_key: str | None = Header(None)):
    guard(x_api_key)
    with LOCK:
        job = JOBS.get(job_id)
        if not job: raise HTTPException(404,'İş bulunamadı')
        return public(job)


def safe_job(job_id):
    with LOCK:
        job = JOBS.get(job_id)
        if not job or job['state'] != 'ready': raise HTTPException(404,'Hazır iş bulunamadı')
        return job


@app.get('/jobs/{job_id}/clips/{index}')
def get_clip(job_id: str, index: int, x_api_key: str | None = Header(None)):
    guard(x_api_key)
    job = safe_job(job_id)
    if index < 0 or index >= len(job['clips']): raise HTTPException(404, 'Klip bulunamadı')
    path = Path(job['directory']) / job['clips'][index]['name']
    return FileResponse(path, media_type='video/mp4', filename=path.name)


@app.get('/jobs/{job_id}/bundle')
def get_bundle(job_id: str, x_api_key: str | None = Header(None)):
    guard(x_api_key)
    job = safe_job(job_id)
    directory = Path(job['directory'])
    output = directory / 'ravnex-clips.zip'
    if not output.exists():
        with zipfile.ZipFile(output,'w', compression=zipfile.ZIP_STORED) as z:
            for clip in job['clips']:
                z.write(directory/clip['name'], clip['name'])
    return FileResponse(output, media_type='application/zip', filename='ravnex-clips.zip')


class CaptionCorrection(BaseModel):
    words: list[str]


@app.post('/jobs/{job_id}/clips/{index}/captions')
def correct_clip(job_id: str, index: int, correction: CaptionCorrection, x_api_key: str | None = Header(None)):
    """Correct individual word spellings without destroying their ASR time alignment."""
    guard(x_api_key)
    with LOCK:
        job = safe_job(job_id)
        if not 0 <= index < len(job['clips']):
            raise HTTPException(404, 'Klip bulunamadı')
        clip = job['clips'][index]
        old = clip['captions']
        if len(old) != len(correction.words):
            raise HTTPException(422, 'Kelime adedi aynı kalmalı; zamanlama korunuyor')
        if any(not w.strip() or len(w) > 60 or '\n' in w for w in correction.words):
            raise HTTPException(422, 'Geçersiz altyazı sözcüğü')
        updated = [dict(word, text=correction.words[i].strip()) for i,word in enumerate(old)]
        source = job['source']
        directory = Path(job['directory'])
        options = dict(job['options'])
        start, end = clip['start'],clip['end']
        info = probe(source)
        # An update is atomic: only replace the existing MP4 after a valid render.
        with tempfile.TemporaryDirectory(prefix='ravnex-correction-') as scratch:
            output = Path(scratch)/'corrected.mp4'
            render(source, output, start, end, info, options, updated, scratch)
            os.replace(output, directory / clip['name'])
        clip['captions'] = updated
        bundle = directory / 'ravnex-clips.zip'
        if bundle.exists(): bundle.unlink()
        persist_job(job)
        return {'ok': True, 'clip': clip}


@app.delete('/jobs/{job_id}')
def delete_job(job_id: str, x_api_key: str | None = Header(None)):
    """Delete finished job media safely, freeing disk without touching an active worker."""
    guard(x_api_key)
    with LOCK:
        job = JOBS.get(job_id)
        if job is None: raise HTTPException(404, 'İş bulunamadı')
        if job['state'] not in ('ready', 'error'):
            raise HTTPException(409, 'Çalışan işlem silinemez')
        directory = Path(job['directory']).resolve()
        if directory.parent != ROOT.resolve():
            raise HTTPException(500, 'İş klasörü güvenli değil')
        shutil.rmtree(directory, ignore_errors=False)
        del JOBS[job_id]
    return {'ok':True, 'deleted':job_id}