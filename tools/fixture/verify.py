#!/usr/bin/env python3
"""Verify an export of the Dhaka Diaries fixture frame by frame.

Checks, independently of the renderer that produced the file:
  * every decoded frame carries a readable barcode;
  * frame indices run start..start+count-1 with no duplicate, drop or reorder;
  * presentation timestamps strictly increase at a constant 1/fps step;
  * the flash appears exactly on whole seconds and the final timeline frame;
  * each flash has a 6 kHz click within one frame, with no stray clicks;
  * video and audio durations are within one frame of the expected length;
  * optionally, the codec, size and audio format of a delivery profile;
  * optionally, ranges that must be silent (clips without audio, muted clips): no click there
    and no signal above the noise floor.

Exit status: 0 pass, 1 verification failure, 2 unreadable input.

Usage:
  python3 tools/fixture/verify.py export.mp4
  python3 tools/fixture/verify.py export.mp4 --profile 1080p-avc --json report.json
  python3 tools/fixture/verify.py section-08.mp4 --start 840 --frames 120 --no-audio
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from dataclasses import dataclass, field
from fractions import Fraction
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fixture_spec as S  # noqa: E402

BAND_W = 320  # decoded marker band is scaled to this width
PROFILES = {
    "1080p-avc": {"codec": "h264", "width": 1080, "height": 1920, "audio": "aac", "sample_rate": 48000},
    "720p-avc": {"codec": "h264", "width": 720, "height": 1280, "audio": "aac", "sample_rate": 48000},
    "1080p-hevc": {"codec": "hevc", "width": 1080, "height": 1920, "audio": "aac", "sample_rate": 48000},
    "720p-hevc": {"codec": "hevc", "width": 720, "height": 1280, "audio": "aac", "sample_rate": 48000},
}
MAX_LISTED = 20
CODECS = {"avc": "h264", "hevc": "hevc"}


def profile_spec(name: str) -> dict:
    """A named delivery profile, or any "WIDTHxHEIGHT-avc|hevc" (issue #87's small HEVC canvas)."""
    if name in PROFILES:
        return PROFILES[name]
    m = re.fullmatch(r"(\d+)x(\d+)-(avc|hevc)", name)
    if not m:
        raise argparse.ArgumentTypeError(f"unknown profile {name}")
    return {"codec": CODECS[m[3]], "width": int(m[1]), "height": int(m[2]), "audio": "aac", "sample_rate": 48000}


class Unreadable(Exception):
    pass


@dataclass
class Report:
    file: str
    passed: bool = True
    failures: list[str] = field(default_factory=list)
    metrics: dict = field(default_factory=dict)

    def fail(self, message: str) -> None:
        self.passed = False
        if len(self.failures) < MAX_LISTED:
            self.failures.append(message)
        elif len(self.failures) == MAX_LISTED:
            self.failures.append("further failures omitted")


def run(cmd: list[str]) -> bytes:
    proc = subprocess.run(cmd, capture_output=True)
    if proc.returncode != 0:
        raise Unreadable(proc.stderr.decode(errors="replace").strip() or "ffmpeg failed")
    return proc.stdout


def probe(path: Path) -> dict:
    out = run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", str(path)])
    return json.loads(out)


def frame_times(path: Path) -> list[float]:
    out = run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
               "frame=best_effort_timestamp_time", "-of", "csv=p=0", str(path)])
    times = []
    for line in out.decode().split():
        value = line.strip().strip(",")
        if value and value != "N/A":
            times.append(float(value))
    return times


def marker_band(path: Path, width: int, height: int) -> np.ndarray:
    band_h = max(2, round(BAND_W * S.MARKER_BAND * height / width / 2) * 2)
    vf = (f"crop=iw:trunc(ih*{S.MARKER_BAND}/2)*2:0:0,"
          f"scale={BAND_W}:{band_h}:flags=area,format=gray")
    # passthrough keeps every decoded frame: no duplication or dropping to a nominal rate.
    raw = run(["ffmpeg", "-v", "error", "-i", str(path), "-map", "0:v:0", "-fps_mode", "passthrough",
               "-vf", vf, "-f", "rawvideo", "-"])
    frames = np.frombuffer(raw, dtype=np.uint8)
    return frames.reshape(-1, band_h, BAND_W)


def read_markers(band: np.ndarray, width: int, height: int) -> tuple[list[int | None], np.ndarray]:
    _, bh, bw = band.shape
    band_frac_h = S.MARKER_BAND  # band covers this fraction of frame height
    sy = bh / band_frac_h  # band pixels per unit of frame height
    sx = bw  # band pixels per unit of frame width
    cell_w = S.CELL_W * sx
    cell_h = S.CELL_W * width / height * sy
    cy0 = S.BARCODE_Y * sy
    values = np.empty((band.shape[0], S.CELLS))
    for b in range(S.CELLS):
        x0 = S.BARCODE_X * sx + b * cell_w
        xs = slice(int(x0 + cell_w * 0.3), max(int(x0 + cell_w * 0.3) + 1, int(x0 + cell_w * 0.7)))
        ys = slice(int(cy0 + cell_h * 0.3), max(int(cy0 + cell_h * 0.3) + 1, int(cy0 + cell_h * 0.7)))
        values[:, b] = band[:, ys, xs].reshape(band.shape[0], -1).mean(axis=1)
    bits = values > 128
    indices = [S.decode_bits(row.astype(int).tolist()) for row in bits]
    fx = slice(int((S.FLASH_X + S.FLASH_W * 0.25) * sx), int((S.FLASH_X + S.FLASH_W * 0.75) * sx))
    fy = slice(int((S.FLASH_Y + S.FLASH_H * 0.25) * sy), int((S.FLASH_Y + S.FLASH_H * 0.75) * sy))
    flash = band[:, fy, fx].reshape(band.shape[0], -1).mean(axis=1) > 128
    return indices, flash


def decode_audio(path: Path) -> np.ndarray:
    raw = run(["ffmpeg", "-v", "error", "-i", str(path), "-map", "0:a:0", "-ac", "1",
               "-ar", str(S.SAMPLE_RATE), "-f", "f32le", "-"])
    return np.frombuffer(raw, dtype="<f4").astype(np.float64)


def click_onsets(audio: np.ndarray) -> list[float]:
    """Onset times (s) of 6 kHz clicks. A second difference suppresses the hum and music."""
    hp = np.abs(np.diff(audio, n=2))
    if hp.size == 0:
        return []
    threshold = max(0.05, 0.25 * float(hp.max()))
    above = np.flatnonzero(hp > threshold)
    onsets, last = [], -10**9
    refractory = S.SAMPLE_RATE // 10
    for i in above:
        if i - last > refractory:
            onsets.append((i + 1) / S.SAMPLE_RATE)
        last = i
    return onsets


SILENCE_RMS = 0.003  # well below the fixture's quietest content (the hum)


def verify(path: Path, start: int, count: int, timeline_frames: int, check_audio: bool,
           profile: str | None, priming_samples: int,
           silent: list[tuple[float, float]] | None = None) -> Report:
    report = Report(file=path.name)
    fps = S.FPS
    frame = 1 / fps
    info = probe(path)
    video = next((s for s in info["streams"] if s["codec_type"] == "video"), None)
    audio_stream = next((s for s in info["streams"] if s["codec_type"] == "audio"), None)
    if video is None:
        raise Unreadable("no video track")
    coded_w, coded_h = int(video["width"]), int(video["height"])
    rotation = next((int(sd.get("rotation", 0)) for sd in video.get("side_data_list", [])), 0)
    # Encoders that state their limits for landscape only get landscape pixels plus a quarter-turn
    # tag, as phone cameras store portrait video (issue #47). ffmpeg rotates frames upright when
    # decoding, so everything below works on the displayed size.
    quarter_turn = rotation % 180 != 0
    width, height = (coded_h, coded_w) if quarter_turn else (coded_w, coded_h)
    report.metrics.update(codec=video["codec_name"], size=f"{width}x{height}", rotation=rotation,
                          frame_rate=video.get("r_frame_rate"))

    if profile:
        want = profile_spec(profile)
        if video["codec_name"] != want["codec"]:
            report.fail(f"video codec {video['codec_name']}, expected {want['codec']}")
        if (width, height) != (want["width"], want["height"]):
            report.fail(f"size {width}x{height}, expected {want['width']}x{want['height']}")
        if Fraction(video.get("r_frame_rate", "0/1")) != fps:
            report.fail(f"frame rate {video.get('r_frame_rate')}, expected {fps}")
        if check_audio:
            if audio_stream is None:
                report.fail("no audio track")
            else:
                if audio_stream["codec_name"] != want["audio"]:
                    report.fail(f"audio codec {audio_stream['codec_name']}, expected {want['audio']}")
                if int(audio_stream["sample_rate"]) != want["sample_rate"]:
                    report.fail(f"sample rate {audio_stream['sample_rate']}, expected {want['sample_rate']}")
    if rotation % 360 != 0 and not (quarter_turn and rotation % 90 == 0):
        report.fail(f"rotation metadata {rotation}; only upright pixels or a quarter turn are allowed")

    # Frame sequence
    band = marker_band(path, width, height)
    indices, flash = read_markers(band, width, height)
    times = frame_times(path)
    report.metrics["decoded_frames"] = len(indices)
    if len(times) != len(indices):
        report.fail(f"{len(times)} timestamps for {len(indices)} decoded frames")
    duplicates = dropped = reordered = unreadable = 0
    prev = start - 1
    for k, idx in enumerate(indices):
        if idx is None:
            unreadable += 1
            report.fail(f"frame {k}: unreadable marker")
            continue
        if idx == prev:
            duplicates += 1
            report.fail(f"frame {k}: duplicate of index {idx}")
        elif idx < prev:
            reordered += 1
            report.fail(f"frame {k}: index {idx} after {prev}")
        elif idx > prev + 1:
            dropped += idx - prev - 1
            report.fail(f"frame {k}: index {idx} after {prev}, {idx - prev - 1} missing")
        if flash[k] != S.is_flash_frame(idx, timeline_frames):
            report.fail(f"frame {k} (index {idx}): flash {'present' if flash[k] else 'missing'}")
        prev = max(prev, idx)
    last_expected = start + count - 1
    if prev < last_expected:
        dropped += last_expected - prev
        report.fail(f"ends at index {prev}, expected {last_expected}")
    readable = [i for i in indices if i is not None]
    if readable and readable[0] != start:
        report.fail(f"starts at index {readable[0]}, expected {start}")
    if len(indices) != count:
        report.fail(f"{len(indices)} frames, expected {count}")
    report.metrics.update(duplicates=duplicates, dropped=dropped, reordered=reordered,
                          unreadable=unreadable, first_index=readable[0] if readable else None,
                          last_index=readable[-1] if readable else None)

    # Timestamps and duration
    if times:
        steps = np.diff(times)
        if steps.size and steps.min() <= 0:
            report.fail("presentation timestamps do not strictly increase")
        if steps.size:
            report.metrics["max_step_ms"] = round(float(steps.max()) * 1000, 3)
            report.metrics["min_step_ms"] = round(float(steps.min()) * 1000, 3)
            if np.abs(steps - frame).max() > 0.002:
                report.fail(f"irregular frame timing: steps {steps.min() * 1000:.2f}–{steps.max() * 1000:.2f} ms")
        video_duration = times[-1] - times[0] + frame
        report.metrics["first_pts_s"] = round(times[0], 6)
        report.metrics["video_duration_s"] = round(video_duration, 6)
        if abs(times[0]) > frame:
            report.fail(f"video starts at {times[0]:.3f} s")
        if abs(video_duration - count * frame) > frame + 1e-6:
            report.fail(f"video duration {video_duration:.3f} s, expected {count * frame:.3f} s ± 1 frame")

    # Audio sync
    if check_audio:
        if audio_stream is None:
            report.fail("no audio track")
            return report
        audio = decode_audio(path)[priming_samples:]
        audio_duration = audio.size / S.SAMPLE_RATE
        report.metrics["audio_duration_s"] = round(audio_duration, 6)
        if abs(audio_duration - count * frame) > frame + 1e-6:
            report.fail(f"audio duration {audio_duration:.3f} s, expected {count * frame:.3f} s ± 1 frame")
        onsets = click_onsets(audio)
        t0 = times[0] if times else 0.0
        flash_times = [times[k] - t0 for k in range(min(len(times), len(flash))) if flash[k]]
        # Silent ranges [start, end), by frame: their flashes expect no click, and the audio
        # there must be silence. In the first and last frame, an onset is the cut itself (the
        # previous clip's sound stopping), not a click, so it is ignored; inside, any click
        # fails. Silence is measured over the inside too.
        silent = silent or []

        def frame_of(t: float) -> int:
            return round(t * fps)

        def in_range(t: float) -> bool:
            return any(round(a * fps) <= frame_of(t) < round(b * fps) for a, b in silent)

        def at_edge(t: float) -> bool:
            return any(frame_of(t) in (round(a * fps), round(b * fps) - 1) for a, b in silent)

        for a, b in silent:
            chunk = audio[int((a + frame) * S.SAMPLE_RATE):int((b - frame) * S.SAMPLE_RATE)]
            rms = float(np.sqrt(np.mean(chunk ** 2))) if chunk.size else 0.0
            report.metrics.setdefault("silent_rms", []).append(round(rms, 5))
            if chunk.size == 0:
                report.fail(f"silent range {a:.3f}-{b:.3f} s lies outside the audio")
            elif rms > SILENCE_RMS:
                report.fail(f"audio in {a:.3f}-{b:.3f} s should be silent (RMS {rms:.4f})")
        for o in [o for o in onsets if in_range(o) and not at_edge(o)]:
            report.fail(f"click at {o:.3f} s inside a silent range")
        onsets = [o for o in onsets if not in_range(o)]
        flash_times = [ft for ft in flash_times if not in_range(ft)]
        offsets, used = [], set()
        for ft in flash_times:
            near = [(abs(o - ft), j) for j, o in enumerate(onsets) if abs(o - ft) <= 0.25 and j not in used]
            if not near:
                report.fail(f"no click for flash at {ft:.3f} s")
                continue
            _, j = min(near)
            used.add(j)
            offset = onsets[j] - ft
            offsets.append(offset)
            if abs(offset) > frame + 1e-6:
                report.fail(f"A/V offset {offset * 1000:+.1f} ms at {ft:.3f} s exceeds one frame")
        for j, o in enumerate(onsets):
            if j not in used:
                report.fail(f"click at {o:.3f} s has no matching flash")
        report.metrics["flashes"] = len(flash_times)
        report.metrics["clicks"] = len(onsets)
        if offsets:
            report.metrics["av_offset_ms"] = {
                "min": round(min(offsets) * 1000, 2), "max": round(max(offsets) * 1000, 2),
                "mean": round(sum(offsets) / len(offsets) * 1000, 2)}
    return report


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("file", type=Path)
    p.add_argument("--start", type=int, default=0, help="expected first timeline frame index")
    p.add_argument("--frames", type=int, default=S.TOTAL_FRAMES, help="expected number of frames")
    p.add_argument("--timeline-frames", type=int, default=S.TOTAL_FRAMES,
                   help="length of the full timeline, which places the final-frame flash")
    p.add_argument("--no-audio", action="store_true", help="skip audio checks (video-only sections)")
    p.add_argument("--profile", help=f"{', '.join(sorted(PROFILES))}, or WIDTHxHEIGHT-avc|hevc")
    p.add_argument("--audio-priming-samples", type=int, default=0,
                   help="samples to discard when a muxer wrote no edit list; reported in the result")
    p.add_argument("--json", type=Path, help="write the report as JSON")
    p.add_argument("--silent", action="append", default=[], metavar="START:END",
                   help="seconds of output that must be silent (repeatable)")
    a = p.parse_args()
    if a.profile:
        try:
            profile_spec(a.profile)
        except argparse.ArgumentTypeError as e:
            p.error(str(e))
    silent = [tuple(float(v) for v in r.split(":")) for r in a.silent]
    try:
        report = verify(a.file, a.start, a.frames, a.timeline_frames, not a.no_audio, a.profile,
                        a.audio_priming_samples, silent)
    except Unreadable as e:
        print(f"UNREADABLE {a.file.name}: {e}", file=sys.stderr)
        return 2
    report.metrics["audio_priming_samples_discarded"] = a.audio_priming_samples
    result = {"file": report.file, "passed": report.passed, "failures": report.failures,
              "metrics": report.metrics, "fixtureRevision": S.FIXTURE_REVISION}
    if a.json:
        a.json.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", "utf-8")
    print(("PASS " if report.passed else "FAIL ") + report.file)
    print(json.dumps(report.metrics, ensure_ascii=False))
    for f in report.failures:
        print("  - " + f)
    return 0 if report.passed else 1


if __name__ == "__main__":
    sys.exit(main())
