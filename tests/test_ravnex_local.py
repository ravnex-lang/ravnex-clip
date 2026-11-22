"""MVP tests: no cloud credentials, no model downloads required."""
from pathlib import Path
import shutil
import subprocess

import pytest

from ravnex_local.pipeline import parse_srt, probe, relative_captions, render, select_windows, to_srt


def test_turkish_srt_roundtrip():
    originals = [{"start": 0.125, "end": 1.77, "text": "Şimdi güçlü bir başlangıç!"},
                 {"start": 2.01, "end": 3.0, "text": "İğne, çiçek, öğüt ve özgürlük."}]
    assert parse_srt(to_srt(originals)) == originals


def test_srt_rejects_bad_times():
    with pytest.raises(ValueError):
        parse_srt("1\n00:00:03,000 --> 00:00:01,000\nYanlış")


def test_clip_selection_and_relative_times():
    captions = [{"start": float(i), "end": float(i + 1), "text": "Merhaba bugün nasılsın"} for i in range(120)]
    windows = select_windows(captions, duration=120, count=3, seconds=25)
    assert len(windows) == 3
    assert all(a["end"] <= b["start"] for a, b in zip(windows, windows[1:]))
    rel = relative_captions(captions, windows[0]["start"], windows[0]["end"])
    assert rel and min(c["start"] for c in rel) >= 0


def test_requires_private_password(monkeypatch):
    from fastapi.testclient import TestClient
    from ravnex_local.app import app
    monkeypatch.delenv("RAVNEX_CLIP_PASSWORD", raising=False)
    with TestClient(app) as client:
        assert client.get("/").status_code == 503
        monkeypatch.setenv("RAVNEX_CLIP_PASSWORD", "unique-test-secret")
        assert client.get("/").status_code == 401
        assert client.get("/", auth=("ravnex", "wrong")).status_code == 401
        assert client.get("/", auth=("ravnex", "unique-test-secret")).status_code == 200


@pytest.mark.skipif(not shutil.which("ffmpeg") or not shutil.which("ffprobe"), reason="needs FFmpeg")
def test_real_uploaded_video_produces_verified_vertical_turkish_mp4(tmp_path, monkeypatch):
    from fastapi.testclient import TestClient
    from ravnex_local.app import app
    monkeypatch.setenv("RAVNEX_CLIP_PASSWORD", "test-only-password")
    monkeypatch.setenv("RAVNEX_DATA_DIR", str(tmp_path / "jobs"))
    source = tmp_path / "source.mp4"
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                    "-f", "lavfi", "-i", "color=c=blue:s=640x360:r=12:d=4",
                    "-f", "lavfi", "-i", "sine=frequency=440:duration=4",
                    "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-shortest", str(source)], check=True)
    srt = to_srt([{"start": 0.2, "end": 2.2, "text": "Türkçe altyazı: Çalışıyor, şüğİö."}])
    with TestClient(app) as client:
        response = client.post("/api/jobs", auth=("ravnex", "test-only-password"),
                               data={"count": "1", "seconds": "5", "source_language": "tr", "translate": "true"},
                               files={"video": ("sample.mp4", source.read_bytes(), "video/mp4"),
                                      "subtitles": ("source.srt", srt.encode(), "text/plain")})
        assert response.status_code == 202, response.text
        job_id = response.json()["job_id"]
        result = client.get(f"/api/jobs/{job_id}", auth=("ravnex", "test-only-password")).json()
        assert result["status"] == "completed", result
        assert result["source_language"] == "tr"
        assert result["selection_method"] == "speech_density_heuristic"
        assert len(result["clips"]) == 1
        assert client.get(f"/api/jobs/{job_id}/files/clip_01.mp4").status_code == 401
        video = client.get(f"/api/jobs/{job_id}/files/clip_01.mp4", auth=("ravnex", "test-only-password"))
        assert video.status_code == 200 and len(video.content) > 20000
        output = tmp_path / "jobs" / job_id / "clip_01.mp4"
        metadata = probe(output)
        assert metadata["width"] == 1080 and metadata["height"] == 1920
        assert metadata["video_codec"] == "h264" and metadata["audio"]
        assert 3.0 < metadata["duration"] < 5.0
        subtitles = client.get(f"/api/jobs/{job_id}/files/clip_01.srt", auth=("ravnex", "test-only-password"))
        assert "Türkçe altyazı" in subtitles.text
        edited = client.put(f"/api/jobs/{job_id}/clips/1", auth=("ravnex", "test-only-password"),
                            json={"start": 0.0, "end": 2.0, "srt": to_srt([{"start": .1, "end": 1.0, "text": "Yeni klip, başarılı!"}])})
        assert edited.status_code == 200, edited.text
        assert 1.8 <= probe(output)["duration"] <= 2.2
