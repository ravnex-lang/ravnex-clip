"""Exercise the model downloader with controlled transport failures and real digests."""

import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
REVISION = "1" * 40
WHISPER_SOURCE = "a8d002cfd879315632a579e73f0148d06959de36"
SPEECH = b"fixture whisper weights"
SEMANTIC = b"fixture ONNX weights"
TOKENIZER = b'{"fixture": true}'
CARD = b"fixture model card"
FACE = b"fixture MediaPipe weights"


def blob_id(data):
    return hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()


class ModelPreparationTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.temp = Path(work.name)
        self.assets = self.temp / ".offline/assets"
        source = self.temp / ".offline/whisper.cpp"
        (source / ".git").mkdir(parents=True)
        (source / "LICENSE").write_text("fixture license")
        shutil.copy(ROOT / "native-android/prepare-offline.sh", self.temp / "prepare-offline.sh")

        self.bin = self.temp / "bin"
        self.bin.mkdir()
        git = shutil.which("git")
        self.install("git", f"""#!/usr/bin/env bash
if [[ "$1" == -C && "$3" == rev-parse ]]; then
    echo {WHISPER_SOURCE}
else
    exec {git!s} "$@"
fi
""")
        self.responses = self.temp / "responses.json"
        hub = "https://huggingface.co"
        cases = {
            "ggerganov/whisper.cpp": {"ggml-small-q5_1.bin": SPEECH},
            "Xenova/multilingual-e5-small": {
                "onnx/model_quantized.onnx": SEMANTIC,
                "tokenizer.json": TOKENIZER,
                "README.md": CARD,
            },
        }
        responses = {}
        for repo, files in cases.items():
            siblings = []
            for name, data in files.items():
                metadata = {"blobId": blob_id(data)} if name.endswith((".json", ".md")) else {
                    "lfs": {"sha256": hashlib.sha256(data).hexdigest()}
                }
                siblings.append({"rfilename": name, **metadata})
                for host in (hub, "https://hf-mirror.com"):
                    responses[f"{host}/{repo}/resolve/{REVISION}/{name}"] = data.decode()
            responses[f"{hub}/api/models/{repo}?blobs=true"] = json.dumps({
                "sha": REVISION, "siblings": siblings,
            })
        face = "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"
        responses[face] = FACE.decode()
        responses["HEAD " + face] = "x-goog-hash: crc32c=fixture,md5=" + base64.b64encode(
            hashlib.md5(FACE).digest()
        ).decode() + "\r\n"
        responses["https://raw.githubusercontent.com/google-ai-edge/mediapipe/v0.10.21/LICENSE"] = "fixture license"
        self.responses.write_text(json.dumps(responses))
        self.install("curl", """#!/usr/bin/env python3
import json, os, pathlib, sys
args = sys.argv[1:]
url = next(x for x in args if x.startswith("https://"))
mode = os.environ["MOCK_TRANSPORT"]
with open(os.environ["MOCK_LOG"], "a") as log:
    print(url, file=log)
if mode == "offline" or "/resolve/" in url and url.startswith("https://huggingface.co/") and (
    mode == "corrupt-mirror" or "ravnex_refresh=" not in url
):
    sys.exit(22)
key = ("HEAD " if "--head" in args else "") + url.split("?download=true")[0]
payload = json.loads(pathlib.Path(os.environ["MOCK_RESPONSES"]).read_text())[key]
if mode == "corrupt-mirror" and url.startswith("https://hf-mirror.com"):
    payload = "wrong model"
pathlib.Path(args[args.index("-o") + 1]).write_bytes(payload.encode())
""")
        self.log = self.temp / "requests"

    def install(self, name, contents):
        command = self.bin / name
        command.write_text(contents)
        command.chmod(0o755)

    def prepare(self, mode):
        return subprocess.run(
            ["bash", str(self.temp / "prepare-offline.sh")],
            env={**os.environ, "PATH": f"{self.bin}:{os.environ['PATH']}",
                 "MOCK_TRANSPORT": mode, "MOCK_RESPONSES": str(self.responses), "MOCK_LOG": str(self.log)},
            capture_output=True, text=True,
        )

    def test_recovers_from_403_then_reuses_verified_cache_without_network(self):
        first = self.prepare("fresh-url")
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertIn("ravnex_refresh=", self.log.read_text())
        for name, body in (("whisper-small-q5_1.bin", SPEECH), ("e5-small-int8.onnx", SEMANTIC),
                           ("e5-tokenizer.json", TOKENIZER), ("face-landmarker.task", FACE)):
            self.assertEqual((self.assets / name).read_bytes(), body)
            self.assertIn(f"{hashlib.sha256(body).hexdigest()}  {name}",
                          (self.assets / "model-checksums.txt").read_text())
        self.log.unlink()
        second = self.prepare("offline")
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertFalse(self.log.exists())

    def test_rejects_wrong_mirrored_bytes(self):
        result = self.prepare("corrupt-mirror")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publisher digest mismatch", result.stderr)
        self.assertFalse((self.assets / "whisper-small-q5_1.bin").exists())
        self.assertFalse((self.assets / "model-checksums.txt").exists())

    def test_reports_metadata_denial_before_weights(self):
        result = self.prepare("offline")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Official model metadata is inaccessible", result.stderr)
        self.assertNotIn("/resolve/", self.log.read_text())


if __name__ == "__main__":
    unittest.main()
