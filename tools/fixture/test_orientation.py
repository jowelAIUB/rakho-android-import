"""Tests for orientation.py (issue #68): sources display upright, and the checker accepts correct
fill and fit outputs and rejects mirrored, turned and wrongly fitted ones. Exports are simulated
with ffmpeg scale, crop and pad, independently of the app."""

from __future__ import annotations

import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import orientation as O  # noqa: E402


def ffmpeg(*args: str) -> None:
    subprocess.run(["ffmpeg", "-v", "error", "-y", *args], check=True)


@unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
class OrientationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp())
        cls.sources = {}
        for rotation in (0, 90, 180, 270):
            path = cls.tmp / f"src-{rotation}.mp4"
            O.make(path, 640, 360, rotation, seconds=1)
            cls.sources[rotation] = path

    def export(self, name: str, source: Path, vf: str) -> Path:
        """A simulated export: decoded upright (ffmpeg applies the tag), then filtered."""
        out = self.tmp / f"{name}.mp4"
        ffmpeg("-i", str(source), "-vf", vf, "-c:v", "libx264", "-preset", "ultrafast", "-crf", "12",
               "-pix_fmt", "yuv420p", "-an", str(out))
        return out

    FILL_PORTRAIT = "scale=-2:640,crop=360:640"
    FIT_PORTRAIT = "scale=360:-2,pad=360:640:(ow-iw)/2:(oh-ih)/2:black"

    def test_every_rotation_displays_upright(self):
        for rotation, path in self.sources.items():
            w, h, tag = O.displayed_size(path)
            self.assertEqual((w, h), (640, 360), rotation)
            self.assertEqual(O.check(path, 640, 360, "fill"), [], rotation)
            if rotation:
                self.assertNotEqual(tag, 0, rotation)

    def test_fill_and_fit_into_portrait_pass(self):
        for rotation, path in self.sources.items():
            fill = self.export(f"fill-{rotation}", path, self.FILL_PORTRAIT)
            fit = self.export(f"fit-{rotation}", path, self.FIT_PORTRAIT)
            self.assertEqual(O.check(fill, 640, 360, "fill"), [], rotation)
            self.assertEqual(O.check(fit, 640, 360, "fit"), [], rotation)

    def test_a_tagged_export_is_read_upright(self):
        # Landscape pixels plus a tag (issue #47), as the app writes on some encoders.
        fill = self.export("fill-0", self.sources[0], self.FILL_PORTRAIT)
        tagged = self.tmp / "tagged.mp4"
        turned = self.export("turned", fill, "transpose=1")
        ffmpeg("-display_rotation", "90", "-i", str(turned), "-c", "copy", str(tagged))
        self.assertEqual(O.check(tagged, 640, 360, "fill"), [])

    def test_mirrored_output_fails(self):
        out = self.export("mirror", self.sources[0], self.FILL_PORTRAIT + ",hflip")
        failures = O.check(out, 640, 360, "fill")
        self.assertTrue(any("red quadrant" in f and "shows green" in f for f in failures), failures)

    def test_upside_down_output_fails(self):
        out = self.export("upside", self.sources[0], self.FILL_PORTRAIT + ",vflip,hflip")
        self.assertEqual(len(O.check(out, 640, 360, "fill")), 4)

    def test_a_quarter_turn_too_many_fails(self):
        # The classic bug: rotation applied twice. Pixels turned, no tag.
        out = self.export("twice", self.sources[0], "transpose=1,scale=360:640")
        self.assertNotEqual(O.check(out, 640, 360, "fill"), [])

    def test_filled_when_fit_was_asked_fails(self):
        out = self.export("wrongfit", self.sources[0], self.FILL_PORTRAIT)
        failures = O.check(out, 640, 360, "fit")
        self.assertTrue(failures)

    def test_fit_with_stretched_picture_fails(self):
        out = self.export("stretch", self.sources[0], "scale=360:640")
        self.assertTrue(any("bar" in f for f in O.check(out, 640, 360, "fit")))

    def test_square_and_four_by_three_sources(self):
        for w, h in ((360, 360), (480, 360)):
            src = self.tmp / f"src-{w}x{h}.mp4"
            O.make(src, w, h, 0, seconds=1)
            fit = self.export(f"fit-{w}x{h}", src, self.FIT_PORTRAIT)
            fill = self.export(f"fill-{w}x{h}", src, self.FILL_PORTRAIT)
            self.assertEqual(O.check(fit, w, h, "fit"), [], (w, h))
            self.assertEqual(O.check(fill, w, h, "fill"), [], (w, h))

    def test_picture_rect(self):
        self.assertEqual(O.picture_rect(360, 640, 640, 360, "fill"), (0, 0, 360, 640))
        x, y, w, h = O.picture_rect(360, 640, 640, 360, "fit")
        self.assertEqual((x, round(w)), (0, 360))
        self.assertAlmostEqual(h, 202.5)
        self.assertAlmostEqual(y, (640 - 202.5) / 2)

    def test_make_rejects_odd_rotation(self):
        with self.assertRaises(ValueError):
            O.make(self.tmp / "bad.mp4", 64, 64, 45)


if __name__ == "__main__":
    unittest.main()
