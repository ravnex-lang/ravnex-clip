"""Integration-style CPU checks for RAVNEX private advanced MP4 export."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from ravnex_export import FRAME_RATES, PRESETS, export_video, probe_video


@unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "FFmpeg tools required")
class AdvancedExportTests(unittest.TestCase):
    def test_requested_profiles_are_explicit(self):
        self.assertEqual(PRESETS["1080p"], (1080, 1920))
        self.assertEqual(PRESETS["2k"], (1440, 2560))
        self.assertEqual(PRESETS["4k"], (2160, 3840))
        self.assertEqual(FRAME_RATES, {24, 30, 45, 60, 90, 120})

    def test_invalid_profile_and_fps_rejected(self):
        with self.assertRaises(ValueError):
            export_video("fake.mp4", "out.mp4", resolution="8k", fps=30)
        with self.assertRaises(ValueError):
            export_video("fake.mp4", "out.mp4", resolution="1080p", fps=59)
        with self.assertRaises(ValueError):
            export_video("fake.mp4", "out.mp4", resolution="1080p", fps=True)

    def test_real_h264_mp4_export_has_correct_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = str(Path(tmp) / "input.mp4")
            dst = str(Path(tmp) / "output.mp4")
            subprocess.run([
                "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "testsrc2=size=320x568:rate=24",
                "-f", "lavfi", "-i", "sine=frequency=400:sample_rate=48000",
                "-t", "1.5", "-shortest", "-c:v", "libx264",
                "-preset", "veryfast", "-pix_fmt", "yuv420p", "-c:a", "aac", src
            ], check=True, timeout=60)
            before = os.stat(src).st_size
            info = export_video(src, dst, "1080p", 45)
            self.assertEqual(info["width"], 1080)
            self.assertEqual(info["height"], 1920)
            self.assertEqual(info["fps"], 45)
            self.assertTrue(info["upscaled"])
            self.assertTrue(info["synthetic_frames"])
            self.assertFalse(info["interpolated_frames"])
            self.assertAlmostEqual(info["duration"], 1.5, delta=0.15)
            self.assertEqual(os.stat(src).st_size, before)
            self.assertEqual(probe_video(dst)["fps"], 45)


if __name__ == "__main__":
    unittest.main()
