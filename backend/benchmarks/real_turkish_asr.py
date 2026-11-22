"""Evaluate real-human Turkish speech using CC BY 4.0 FLEURS TR test audio.

Source: google/fleurs, tr_tr/test, Hugging Face Dataset Viewer API.
Not used for end-user video processing; benchmark fixture is downloaded only in CI.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
import unicodedata
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from engine import transcribe

BASE = "https://datasets-server.huggingface.co/rows"
QUERY = urllib.parse.urlencode({"dataset":"google/fleurs", "config":"tr_tr", "split":"test", "offset":0, "length":3})


def tokens(text):
    text = text.replace('I', 'ı').replace('İ','i').lower()
    return re.findall(r"[^\W_]+", unicodedata.normalize('NFC', text), re.UNICODE)


def edit_distance(reference, prediction):
    prev = list(range(len(prediction)+1))
    for index, a in enumerate(reference, 1):
        cur = [index]
        for column, b in enumerate(prediction, 1):
            cur.append(min(cur[-1]+1, prev[column]+1, prev[column-1]+(a!=b)))
        prev = cur
    return prev[-1]


def fetch_json(url):
    req = urllib.request.Request(url, headers={"User-Agent":"RAVNEX-CLIP-ASR-Benchmark/1.0"})
    with urllib.request.urlopen(req, timeout=35) as response:
        return json.loads(response.read())


def fetch_audio(url, dest):
    req = urllib.request.Request(url, headers={"User-Agent":"RAVNEX-CLIP-ASR-Benchmark/1.0"})
    with urllib.request.urlopen(req, timeout=55) as response, open(dest, 'wb') as out:
        transferred=0
        while chunk := response.read(256 * 1024):
            transferred+=len(chunk)
            if transferred>20*1024*1024: raise ValueError('Unexpectedly large benchmark audio')
            out.write(chunk)


def main():
    model=os.getenv('RAVNEX_BENCH_MODEL','small')
    payload=fetch_json(BASE+'?'+QUERY)
    rows=payload.get('rows', [])
    if len(rows)<2: raise RuntimeError('FLEURS dataset viewer returned insufficient human speech clips')
    totals={"reference":0, "errors":0, "samples":[]}
    with tempfile.TemporaryDirectory() as temp:
        for ix, item in enumerate(rows[:3]):
            row=item['row']
            reference=row.get('transcription') or row.get('raw_transcription')
            audio=row.get('audio')
            if isinstance(audio, list):
                url=next((x.get('src') for x in audio if isinstance(x,dict) and x.get('src')), None)
            elif isinstance(audio,dict):
                url=audio.get('src')
            else:
                url=None
            if not url or not reference: raise RuntimeError('Dataset viewer missing audio src/transcript')
            if not url.startswith('https://'): raise RuntimeError('Benchmark requires https media URL')
            original=Path(temp)/f'sample{ix}.original'
            wav=Path(temp)/f'sample{ix}.wav'
            fetch_audio(url,original)
            subprocess.run(['ffmpeg','-hide_banner','-loglevel','error','-y','-i',str(original),'-ar','16000','-ac','1',str(wav)],check=True,timeout=60)
            words=transcribe(str(wav),model_name=model,device='cpu')
            transcript=' '.join(w['text'] for w in words)
            gold=tokens(reference); guess=tokens(transcript)
            if not gold: raise RuntimeError('Benchmark empty reference transcript')
            dist=edit_distance(gold,guess)
            totals['reference']+=len(gold);totals['errors']+=dist
            record={'reference':reference,'hypothesis':transcript,'reference_words':len(gold),'errors':dist,'wer':round(dist/len(gold),4)}
            totals['samples'].append(record)
            print('SAMPLE',ix+1,json.dumps(record,ensure_ascii=False),flush=True)
    totals['model']=model
    totals['word_error_rate']=round(totals['errors']/totals['reference'],4)
    totals['source']='FLEURS tr_tr test, real human speech, CC BY 4.0'
    print('RESULT:',json.dumps(totals,ensure_ascii=False,indent=2),flush=True)
    Path('/tmp/ravnex-asr-benchmark.json').write_text(json.dumps(totals,ensure_ascii=False,indent=2),encoding='utf8')
    if totals['word_error_rate']>0.5:
        raise SystemExit(f'Turkish ASR failed WER quality floor: {totals["word_error_rate"]:.1%} > 50%')


if __name__=='__main__':main()