import io
import os
import sys
import time
import json
import re
import subprocess
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
os.environ['RAVNEX_API_KEY'] = 'integration-test-key'

import engine
import api
from fastapi.testclient import TestClient
import pytest

WORDS = [
    {'start': .2, 'end': .55, 'text':'Merhaba'},
    {'start': .58, 'end': .9, 'text':'Türkiye.'},
    {'start':1.05, 'end':1.3,'text':'Şimdi'},
    {'start':1.35, 'end':1.55,'text':'güzel'},
    {'start':1.6, 'end':1.85,'text':'klip.'},
]

@pytest.fixture(scope='module')
def source(tmp_path_factory):
    directory=tmp_path_factory.mktemp('media')
    path=directory/'source.mp4'
    engine.command(['ffmpeg','-hide_banner','-loglevel','error','-y','-f','lavfi','-i','testsrc2=size=640x360:rate=30',
        '-f','lavfi','-i','sine=frequency=500:sample_rate=48000','-t','4','-c:v','libx264','-preset','ultrafast',
        '-pix_fmt','yuv420p','-c:a','aac',str(path)])
    return path


def test_probe_metadata(source):
    data=engine.probe(source)
    assert data['width']==640 and data['height']==360
    assert data['audio'] is True and 3.9 < data['duration'] < 4.1


def test_clip_sentence_boundaries():
    words = [
        {'start': 0, 'end': 2, 'text':'Başlıyoruz.'},
        {'start': 4, 'end': 6, 'text':'Tekrar.'},
        {'start': 8, 'end': 10, 'text':'Bitirdik.'},
    ]
    picked=engine.select_clips(words,12,target=10,count=1)
    assert picked and picked[0][0] >= 0
    assert picked[0][1] <= 12


def test_ass_turkish_and_timing(tmp_path):
    out=tmp_path/'sub.ass';engine.write_ass(out,WORDS,0,3)
    content=out.read_text('utf-8')
    assert 'Türkiye.' in content and 'Şimdi' in content
    assert 'Dialogue: 0' in content and 'PlayResY: 1920' in content
    assert 'Merhaba' not in engine.write_ass.__doc__ if engine.write_ass.__doc__ else True


def test_render_real_mp4_audio_and_captions(source,tmp_path):
    out=tmp_path/'render.mp4'
    details=engine.probe(source)
    result=engine.render(source,out,0,2.5,details,
        {'resolution':'1080p','fps':30,'focus_x':.75}, WORDS,tmp_path)
    assert out.stat().st_size > 10000
    assert result['width']==1080 and result['height']==1920
    assert result['audio'] and abs(result['duration']-2.5) < .25
    assert 'Türkiye' in (tmp_path/'subtitles.ass').read_text('utf-8')
    ff=json.loads(engine.command(['ffprobe','-v','quiet','-print_format','json','-show_streams',str(out)]))
    v=next(s for s in ff['streams'] if s['codec_type']=='video')
    a=next(s for s in ff['streams'] if s['codec_type']=='audio')
    assert abs(float(v['duration'])-float(a['duration'])) < .18


def test_api_invalid_links_and_auth():
    client=TestClient(api.app)
    assert client.get('/health').status_code==200
    assert client.get('/jobs/nonexistent').status_code==401
    headers={'X-Api-Key':'integration-test-key'}
    assert client.post('/jobs/url',headers=headers,json={'url':'http://127.0.0.1/private','settings':{}}).status_code==422
    assert client.post('/jobs/url',headers=headers,json={'url':'https://youtube.com/playlist?list=xxx','settings':{}}).status_code==422
    assert client.post('/jobs/url',headers=headers,json={'url':'https://youtube.com/watch?v=abc','settings':{'fps':123}}).status_code==422


def test_api_real_upload_and_zip(source,tmp_path,monkeypatch):
    monkeypatch.setattr(api,'ROOT',tmp_path)
    real_pipeline=api.pipeline
    monkeypatch.setattr(api,'pipeline',lambda path,directory,options,progress:real_pipeline(path,directory,options,
        provided_words=WORDS,progress=progress))
    headers={'X-Api-Key':'integration-test-key'}
    client=TestClient(api.app)
    with source.open('rb') as f:
        r=client.post('/jobs/file',headers=headers,files={'video':('test.mp4',f,'video/mp4')},
            data={'settings':json.dumps({'duration':10,'count':1,'resolution':'1080p','fps':30,'focus_x':0.5})})
    assert r.status_code==200,r.text
    job_id=r.json()['id']
    for _ in range(100):
        data=client.get(f'/jobs/{job_id}',headers=headers).json()
        if data['state'] in ('ready','error'):break
        time.sleep(.2)
    assert data['state']=='ready', data
    assert len(data['clips'])==1
    video=client.get(f'/jobs/{job_id}/clips/0',headers=headers)
    assert video.status_code==200 and len(video.content)>10000
    old=data['clips'][0]['captions']
    corrected=[('Düzelttik' if i==0 else x['text']) for i,x in enumerate(old)]
    correction=client.post(f'/jobs/{job_id}/clips/0/captions',headers=headers,json={'words':corrected})
    assert correction.status_code==200, correction.text
    assert correction.json()['clip']['captions'][0]['text']=='Düzelttik'
    bundle=client.get(f'/jobs/{job_id}/bundle',headers=headers)
    with zipfile.ZipFile(io.BytesIO(bundle.content)) as archive:
        assert archive.namelist()==['clip_01.mp4']


def test_moving_subject_tracks_crop_commands(tmp_path):
    """Synthetic moving subject validates nonconstant automatic crop; not a real face benchmark."""
    import cv2
    import numpy as np
    path = tmp_path / 'moving.mp4'
    writer = cv2.VideoWriter(str(path), cv2.VideoWriter_fourcc(*'mp4v'), 12, (640, 360))
    assert writer.isOpened()
    for i in range(72):
        frame = np.zeros((360, 640, 3), dtype=np.uint8)
        x = 55 + round(i * 440 / 71)
        cv2.rectangle(frame, (x, 125), (x+85, 230), (245,245,245), -1)
        writer.write(frame)
    writer.release()
    movement = engine.get_focus(path, 0, 5, 640, 360)
    assert len(movement) >= 3
    assert len({round(x, 2) for _, x in movement}) >= 2, movement
    meta = engine.probe(path)
    output = tmp_path / 'moving_vertical.mp4'
    result = engine.render(path, output, 0, 4, meta, {'resolution':'1080p','fps':24}, [], tmp_path)
    assert result['width'] == 1080 and result['height'] == 1920
    command_text = (tmp_path/'focus.txt').read_text('utf8')
    x_values = re.findall(r'crop@rc x (\d+)', command_text)
    assert len(set(x_values)) >= 2, command_text
    assert len(x_values) >= 16, "Crop commands must be interpolated at least 4Hz"


def test_caption_style_position_options(tmp_path):
    for position, expected in (("bottom", "2"), ("middle", "5"), ("top", "8")):
        ass = tmp_path / f"captions_{position}.ass"
        engine.write_ass(ass, WORDS, 0, 3, style="yellow", position=position)
        style = next(line for line in ass.read_text("utf8").splitlines() if line.startswith("Style: Base,"))
        fields = style.split(',')
        assert fields[3] == '&H0000FFFF'
        assert fields[18] == expected, (style, fields)
    assert api.validate_options({'caption_style':'box','caption_position':'middle'})['caption_position']=='middle'
    with pytest.raises(Exception):
        api.validate_options({'caption_position':'invalid'})


def test_durable_job_records_and_delete(tmp_path, monkeypatch):
    monkeypatch.setattr(api, 'ROOT', tmp_path)
    job_id='ff'*16
    path=tmp_path/job_id
    path.mkdir()
    (path/'clip.mp4').write_bytes(b'video')
    record={'id':job_id, 'state':'ready', 'progress':100, 'source':str(path/'input.mp4'),
            'directory':str(path),'options':{},'clips':[],'warnings':[]}
    api.persist_job(record)
    assert (path/'state.json').is_file()
    with api.LOCK:
        api.JOBS.pop(job_id,None)
    assert api.restore_jobs() >= 1
    headers={'X-Api-Key':'integration-test-key'}
    client=TestClient(api.app)
    assert client.get(f'/jobs/{job_id}',headers=headers).json()['state']=='ready'
    removed=client.delete(f'/jobs/{job_id}',headers=headers)
    assert removed.status_code==200
    assert not path.exists()


def test_interrupted_job_restoration(tmp_path, monkeypatch):
    monkeypatch.setattr(api, 'ROOT', tmp_path)
    job_id='aa'*16
    path=tmp_path/job_id
    path.mkdir()
    record={'id':job_id,'state':'rendering','progress':50,'source':str(path/'input.mp4'),
            'directory':str(path),'options':{},'clips':[], 'warnings':[]}
    api.persist_job(record)
    with api.LOCK:
        api.JOBS.pop(job_id,None)
    api.restore_jobs()
    with api.LOCK:
        assert api.JOBS[job_id]['state']=='error'
    assert json.loads((path/'state.json').read_text('utf8'))['state']=='error'