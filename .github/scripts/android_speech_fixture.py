"""Compose licensed human Turkish speech and moving imagery for repeatable Android CI."""
import json
import subprocess
import urllib.parse
import urllib.request
from pathlib import Path

folder = Path("/tmp/ravnex-android-evidence")
folder.mkdir(exist_ok=True)


def download(url):
    with urllib.request.urlopen(url, timeout=45) as response:
        return response.read()


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *map(str, args)], check=True)


reference = []
files = []
for index, offset in enumerate((0, 30, 72, 120, 181, 251)):
    query = urllib.parse.urlencode(dict(dataset="google/fleurs", config="tr_tr", split="test",
                                        offset=offset, length=1))
    row = json.loads(download("https://datasets-server.huggingface.co/rows?" + query))["rows"][0]["row"]
    original = folder / f"speech-{index}.original"
    original.write_bytes(download(row["audio"][0]["src"]))
    pcm = folder / f"speech-{index}.wav"
    ffmpeg("-i", original, "-af", "apad=pad_dur=2.8", "-ar", "48000", "-ac", "1", pcm)
    files.append(pcm)
    reference.append(row["transcription"])
concat = folder / "concat.txt"
concat.write_text("".join(f"file '{file}'\n" for file in files))
(folder / "reference.json").write_text(json.dumps(reference, ensure_ascii=False))
portrait = folder / "astronaut.png"
portrait.write_bytes(download("https://raw.githubusercontent.com/scikit-image/scikit-image/v0.20.0/skimage/data/astronaut.png"))
ffmpeg("-f", "lavfi", "-i", "color=c=0x1b2330:s=1800x1920:r=24",
       "-loop", "1", "-i", portrait, "-f", "concat", "-safe", "0", "-i", concat,
       "-filter_complex_threads", "2", "-filter_complex",
       "[1:v]crop=230:230:112:24,scale=580:580[face];"
       "[0:v][face]overlay=x='(W-w)/2+(W-w)*0.44*sin(t*0.38)':y=530[v]",
       "-map", "[v]", "-map", "2:a", "-shortest", "-c:v", "libx264", "-threads", "3",
       "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "aac", "-movflags", "+faststart",
       "/tmp/ravnex-source.mp4")
(folder / "fixture-credit.txt").write_text(
    "Speech: Google FLEURS tr_tr test, CC BY 4.0.\n"
    "Moving image: NASA astronaut Eileen Collins still, public domain, from scikit-image.\n"
    "A composed fixture with real voices and moving imagery, without live lip movement.\n")
