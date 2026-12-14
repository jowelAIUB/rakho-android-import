"""Self-tests for the fixture generator and verifier.

Run: python3 -m unittest discover -s tools/fixture -v

Generates a small (270x480) fixture once, then proves the verifier accepts the
uninterrupted reference and rejects a duplicated frame, a dropped frame, a
reordered pair, audio drift beyond one frame and a truncated ending. Drift
within one frame must still pass.
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import fixture_spec as S  # noqa: E402
import rescue_proof as R  # noqa: E402
import verify as V  # noqa: E402

FIXTURE: Path


def setUpModule():
    global FIXTURE
    FIXTURE = Path(tempfile.mkdtemp(prefix="rakho-fixture-"))
    subprocess.run([sys.executable, "-I", str(HERE / "generate.py"), "--out", str(FIXTURE),
                    "--width", "270", "--height", "480"], check=True, stdout=subprocess.DEVNULL)


def tearDownModule():
    shutil.rmtree(FIXTURE, ignore_errors=True)

X264 = ["-c:v", "libx264", "-preset", "veryfast", "-crf", "18", "-pix_fmt", "yuv420p"]


def ffmpeg(*args: str) -> None:
    subprocess.run(["ffmpeg", "-v", "error", "-y", *args], check=True)


def check(path: Path, **kw) -> V.Report:
    opts = dict(start=0, count=S.TOTAL_FRAMES, timeline_frames=S.TOTAL_FRAMES, check_audio=True,
                profile=None, priming_samples=0)
    opts.update(kw)
    return V.verify(path, **opts)


class SpecTest(unittest.TestCase):
    def test_barcode_round_trip_and_checksum(self):
        for index in (0, 1, 209, 210, 1019, 1020, 1199, 4095):
            self.assertEqual(V.S.decode_bits(S.encode_bits(index)), index)
        bits = S.encode_bits(1020)
        bits[3] ^= 1  # single flipped cell must not decode to another valid index
        self.assertIsNone(S.decode_bits(bits))

    def test_timeline_constants(self):
        self.assertEqual(S.TOTAL_FRAMES, 1200)
        self.assertEqual(S.CLIP_START_FRAMES, (0, 210, 450, 720, 960))
        self.assertEqual(S.SAMPLES_PER_FRAME * S.FPS, S.SAMPLE_RATE)
        self.assertTrue(S.is_flash_frame(1199))
        self.assertTrue(S.is_flash_frame(960))
        self.assertFalse(S.is_flash_frame(1020 + 1))


class VerifierTest(unittest.TestCase):
    tmp: Path
    ref: Path

    @classmethod
    def setUpClass(cls):
        cls.tmp = FIXTURE
        cls.ref = FIXTURE / "reference.mp4"

    def variant(self, name: str, vf: str | None = None, af: str | None = None) -> Path:
        out = self.tmp / f"{name}.mp4"
        args = ["-i", str(self.ref)]
        args += ["-vf", vf, *X264] if vf else ["-c:v", "copy"]
        args += ["-af", af, "-c:a", "aac", "-ar", "48000"] if af else ["-c:a", "copy"]
        ffmpeg(*args, str(out))
        return out

    def assertFailsWith(self, report: V.Report, fragment: str):
        self.assertFalse(report.passed, "verifier accepted a corrupted export")
        self.assertTrue(any(fragment in f for f in report.failures),
                        f"expected a failure mentioning {fragment!r}, got {report.failures}")

    def test_reference_passes(self):
        report = check(self.ref)
        self.assertTrue(report.passed, report.failures)
        self.assertEqual(report.metrics["decoded_frames"], 1200)
        self.assertEqual(report.metrics["flashes"], 41)
        self.assertLessEqual(abs(report.metrics["av_offset_ms"]["max"]), 1000 / 30)

    def test_each_source_clip_passes_as_a_section(self):
        for clip, (start, frames) in enumerate(zip(S.CLIP_START_FRAMES, S.CLIP_FRAMES)):
            report = check(self.tmp / f"clip{clip + 1}-avc.mp4", start=start, count=frames)
            self.assertTrue(report.passed, (clip, report.failures))

    def test_rejects_duplicated_frame(self):
        path = self.variant("dup", vf="loop=loop=1:size=1:start=500,setpts=N/30/TB")
        report = check(path)
        self.assertFailsWith(report, "duplicate of index 499")
        self.assertEqual(report.metrics["duplicates"], 1)

    def test_rejects_dropped_frame(self):
        path = self.variant("drop", vf=r"select=not(eq(n\,500)),setpts=N/30/TB")
        report = check(path)
        self.assertFailsWith(report, "1 missing")
        self.assertEqual(report.metrics["dropped"], 1)

    def test_rejects_reordered_frames(self):
        # Swap frames 600 and 601 by selecting them out of order.
        order = r"select=not(eq(n\,600)),setpts=N/30/TB"
        out = self.tmp / "reorder.mp4"
        ffmpeg("-i", str(self.ref), "-filter_complex",
               f"[0:v]split[a][b];[a]{order}[rest];[b]select=eq(n\\,600),setpts=N/30/TB[one];"
               f"[rest]trim=end_frame=601,setpts=N/30/TB[head];"
               f"[0:v]select=gte(n\\,602),setpts=N/30/TB[tail];[head][one][tail]concat=n=3:v=1:a=0[v]",
               "-map", "[v]", "-map", "0:a", *X264, "-c:a", "copy", str(out))
        report = check(out)
        self.assertFailsWith(report, "index 600 after 601")

    def test_rejects_audio_drift_beyond_one_frame(self):
        path = self.variant("drift50", af="adelay=50:all=1,atrim=end=40")
        report = check(path)
        self.assertFailsWith(report, "exceeds one frame")

    def test_accepts_audio_drift_within_one_frame(self):
        path = self.variant("drift20", af="adelay=20:all=1,atrim=end=40")
        report = check(path)
        self.assertTrue(report.passed, report.failures)
        self.assertGreater(report.metrics["av_offset_ms"]["mean"], 15)

    def test_rejects_truncated_ending(self):
        out = self.tmp / "short.mp4"
        ffmpeg("-i", str(self.ref), "-t", "39.5", "-c", "copy", str(out))
        report = check(out)
        self.assertFalse(report.passed)
        self.assertTrue(any("expected 1199" in f or "frames, expected 1200" in f for f in report.failures),
                        report.failures)

    def rotated(self, name: str, transpose: int, display_rotation: int) -> Path:
        """Landscape pixels plus a display-matrix rotation, as Transformer and phone cameras write them."""
        land = self.tmp / f"{name}-land.mp4"
        out = self.tmp / f"{name}.mp4"
        ffmpeg("-i", str(self.ref), "-vf", f"transpose={transpose}", *X264, "-c:a", "copy", str(land))
        ffmpeg("-display_rotation", str(display_rotation), "-i", str(land), "-c", "copy", str(out))
        return out

    def test_accepts_a_quarter_turn_that_displays_upright(self):
        # Issue #47: encoders that state limits for landscape only get landscape pixels plus a tag.
        report = check(self.rotated("quarter", transpose=1, display_rotation=90))
        self.assertTrue(report.passed, report.failures)
        self.assertEqual(report.metrics["size"], "270x480")
        self.assertEqual(report.metrics["rotation"], 90)

    def test_rejects_a_quarter_turn_that_displays_upside_down(self):
        report = check(self.rotated("wrongway", transpose=2, display_rotation=90))
        self.assertFalse(report.passed)

    def test_rejects_a_half_turn(self):
        out = self.tmp / "half.mp4"
        ffmpeg("-display_rotation", "180", "-i", str(self.ref), "-c", "copy", str(out))
        self.assertFailsWith(check(out), "only upright pixels or a quarter turn")

    def test_a_silent_clip_passes_when_declared_silent(self):
        # Issue #66: clip 3 (15-24 s) without audio, as screen recordings have.
        path = self.variant("clip3silent", af="volume=enable='between(t,15,23.99)':volume=0")
        self.assertFailsWith(check(path), "no click for flash at 16.000 s")
        report = check(path, silent=[(15.0, 24.0)])
        self.assertTrue(report.passed, report.failures)
        self.assertLess(report.metrics["silent_rms"][0], V.SILENCE_RMS)

    def test_sound_where_silence_was_declared_fails(self):
        report = check(self.ref, silent=[(15.0, 24.0)])
        self.assertFailsWith(report, "should be silent")
        self.assertFailsWith(report, "click at 16.000 s inside a silent range")

    def test_drift_outside_the_silent_range_still_fails(self):
        path = self.variant("silentdrift", af="volume=enable='between(t,15,23.99)':volume=0,adelay=50:all=1,atrim=end=40")
        self.assertFailsWith(check(path, silent=[(15.0, 24.0)]), "exceeds one frame")

    def test_profile_mismatch_is_reported(self):
        report = check(self.ref, profile="1080p-avc")
        self.assertFailsWith(report, "size 270x480, expected 1080x1920")

    def test_any_size_profile_checks_codec_and_size(self):
        # Issue #87: the emulator's HEVC encoder may only take small canvases.
        self.assertFailsWith(check(self.ref, profile="270x480-hevc"), "video codec h264, expected hevc")
        self.assertNotIn("size", " ".join(check(self.ref, profile="270x480-hevc").failures))
        with self.assertRaises(V.argparse.ArgumentTypeError):
            V.profile_spec("big-hevc")


class RescueTest(unittest.TestCase):
    """Section store behaviour behind the rescue proof."""

    def setUp(self):
        self.work = Path(tempfile.mkdtemp(prefix="rakho-rescue-"))
        self.sources = [FIXTURE / f"clip{i + 1}-avc.mp4" for i in range(5)]
        self.profile = R.Profile(270, 480)
        self.plan = R.Plan(self.sources, [R.sha256(s) for s in self.sources], self.profile)

    def tearDown(self):
        shutil.rmtree(self.work, ignore_errors=True)

    def commit_sections(self, store, plan, indices):
        for i in indices:
            sec = plan.sections[i]
            tmp = store.dir / f".{sec.name}.part"
            R.render_section(plan, sec, tmp, None)
            store.commit(plan, sec, tmp)

    def test_end_to_end_failure_at_34_seconds(self):
        out = self.work / "report.json"
        proc = subprocess.run([sys.executable, "-I", str(HERE / "rescue_proof.py"), "--fixture", str(FIXTURE),
                               "--work", str(self.work / "run"), "--json", str(out)],
                              stdout=subprocess.DEVNULL)
        import json
        result = json.loads(out.read_text())
        self.assertEqual(proc.returncode, 0, result)
        self.assertEqual(result["reconcile"]["reusable"], list(range(8)))
        self.assertEqual(result["verified_frames_before_resume"], 960)
        self.assertEqual(result["frames_rendered_on_resume"], 240)
        self.assertTrue(result["reused_sections_unchanged"])
        self.assertTrue(result["final"]["passed"], result["final"]["failures"])

    def test_relative_work_directory(self):
        # Regression: the concat list once held relative paths, which ffmpeg resolves against the list file.
        rel = os.path.relpath(self.work / "rel", Path.cwd())
        proc = subprocess.run([sys.executable, "-I", str(HERE / "rescue_proof.py"), "--fixture", str(FIXTURE),
                               "--work", rel], stdout=subprocess.DEVNULL)
        self.assertEqual(proc.returncode, 0)

    def test_corrupt_section_is_not_reused(self):
        store = R.Store(self.work)
        self.commit_sections(store, self.plan, [0, 1])
        path = store.dir / self.plan.sections[1].name
        data = bytearray(path.read_bytes())
        data[len(data) // 2] ^= 0xFF
        path.write_bytes(bytes(data))
        rec = R.Store(self.work).reconcile(self.plan)
        self.assertEqual(rec["reusable"], [0])
        self.assertEqual(rec["invalidated"], [{"section": 1, "reason": "checksum mismatch"}])
        self.assertFalse(path.exists())

    def test_changed_source_invalidates_only_sections_that_read_it(self):
        store = R.Store(self.work)
        self.commit_sections(store, self.plan, [0, 1, 2])
        digests = [R.sha256(s) for s in self.sources]
        digests[0] = "0" * 64  # clip 1 (frames 0-209) was relinked to different media
        changed = R.Plan(self.sources, digests, self.profile)
        rec = R.Store(self.work).reconcile(changed)
        self.assertEqual(rec["reusable"], [2])
        self.assertEqual([i["section"] for i in rec["invalidated"]], [0, 1])
        self.assertTrue(all(i["reason"] == "dependencies changed" for i in rec["invalidated"]))

    def test_changed_profile_invalidates_every_section(self):
        store = R.Store(self.work)
        self.commit_sections(store, self.plan, [0, 1])
        other = R.Plan(self.sources, self.plan.source_digests, R.Profile(270, 480, x264=self.profile.x264[:-2]))
        rec = R.Store(self.work).reconcile(other)
        self.assertEqual(rec["reusable"], [])

    def test_unverified_section_is_never_committed(self):
        store = R.Store(self.work)
        sec = self.plan.sections[3]
        tmp = store.dir / f".{sec.name}.part"
        R.render_section(self.plan, self.plan.sections[2], tmp, None)  # wrong frames for section 3
        with self.assertRaises(RuntimeError):
            store.commit(self.plan, sec, tmp)
        self.assertNotIn("3", store.manifest["sections"])
        self.assertFalse(tmp.exists())

    def test_mixed_codec_configuration_requires_full_render(self):
        store = R.Store(self.work)
        self.commit_sections(store, self.plan, range(10))
        store.manifest["sections"]["4"]["config"]["level"] = 31
        with self.assertRaisesRegex(RuntimeError, "full render is required"):
            R.assemble(store, self.plan, FIXTURE / "music.m4a", self.work / "out.mp4")


if __name__ == "__main__":
    unittest.main()
