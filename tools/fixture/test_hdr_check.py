"""Tests for hdr_check.py (issue #65): tone-mapped exports pass whatever the curve; an HDR
passthrough and a washed-out (unconverted) export fail. Exports are simulated with ffmpeg."""

from __future__ import annotations

import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import hdr_check as H  # noqa: E402


def ffmpeg(*args: str) -> None:
    subprocess.run(["ffmpeg", "-v", "error", "-y", *args], check=True)


@unittest.skipUnless(shutil.which("ffmpeg"), "ffmpeg not installed")
class HdrCheckTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp())
        cls.hlg = cls.tmp / "hlg.mp4"
        H.make(cls.hlg, 360, 640, 1)

    def export(self, name: str, vf: str, *extra: str) -> Path:
        out = self.tmp / f"{name}.mp4"
        ffmpeg("-i", str(self.hlg), "-vf", vf, *extra, "-an", str(out))
        return out

    def tone_mapped(self, curve: str, npl: int) -> Path:
        vf = (f"zscale=transfer=linear:npl={npl},format=gbrpf32le,zscale=primaries=bt709,tonemap={curve}:desat=0,"
              "zscale=transfer=bt709:matrix=bt709:range=tv,format=yuv420p")
        return self.export(f"tm-{curve}-{npl}", vf, "-c:v", "libx264", "-preset", "ultrafast", "-crf", "18",
                           "-color_trc", "bt709", "-color_primaries", "bt709", "-colorspace", "bt709")

    def test_the_source_is_hlg_10_bit(self):
        s = H.stream(self.hlg)
        self.assertEqual(s["color_transfer"], "arib-std-b67")
        self.assertIn("10", s["pix_fmt"])

    def test_every_tone_mapping_curve_passes(self):
        # The check must not depend on the curve: Media3's OpenGL curve is its own.
        for curve, npl in (("clip", 100), ("clip", 203), ("mobius", 203), ("hable", 100), ("hable", 203)):
            failures, metrics = H.check(self.tone_mapped(curve, npl), self.hlg)
            self.assertEqual(failures, [], (curve, npl, metrics))

    def test_a_washed_out_export_fails(self):
        washed = self.export("washed", "scale=in_color_matrix=bt709:out_color_matrix=bt709,format=yuv420p",
                             "-c:v", "libx264", "-preset", "ultrafast", "-crf", "18")
        failures, metrics = H.check(washed, self.hlg)
        self.assertTrue(any("washed-out" in f for f in failures), (failures, metrics))
        self.assertLess(metrics["distance_from_washed_out"], 5)

    def test_an_hdr_passthrough_fails(self):
        failures, _ = H.check(self.hlg, self.hlg)
        self.assertTrue(any("still HDR" in f for f in failures), failures)
        self.assertTrue(any("8-bit" in f for f in failures), failures)


if __name__ == "__main__":
    unittest.main()
