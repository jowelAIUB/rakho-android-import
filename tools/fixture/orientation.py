#!/usr/bin/env python3
"""Make orientation test sources and check that an export shows them the right way up.

A source shows four coloured quadrants as displayed: top-left red, top-right green, bottom-left
blue, bottom-right yellow. Rotated sources store the pixels turned and carry a display rotation,
as phone cameras store portrait video. After export, the checker decodes the first frame upright
(ffmpeg applies the rotation tag), works out where the picture must be for the canvas and fit,
and samples the centre of each quadrant there. Wrong rotation, mirroring, crop or fit all move or
lose colours. For "fit", the bars outside the picture must be black.

Issue #68. Exit status: 0 pass, 1 failure, 2 unreadable input.

Usage:
  orientation.py make out.mp4 --size 640x360 [--rotation 90] [--seconds 2]
  orientation.py check export.mp4 --source 640x360 --fit fill
  orientation.py check-manifest orientation.json --dir evidence
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np

COLOURS = {
    "red": (220, 30, 30),
    "green": (30, 200, 30),
    "blue": (30, 30, 220),
    "yellow": (230, 220, 30),
    "black": (0, 0, 0),
}
QUADRANTS = (("red", 0.25, 0.25), ("green", 0.75, 0.25), ("blue", 0.25, 0.75), ("yellow", 0.75, 0.75))

# Pixel transform before tagging, so that applying the display rotation shows the picture upright.
# Measured with ffmpeg 6.1: transpose=1 + display_rotation 90 decodes back to the original.
STORE = {0: None, 90: "transpose=1", 180: "hflip,vflip", 270: "transpose=2"}
TAG = {0: None, 90: "90", 180: "180", 270: "-90"}


def run(cmd: list[str]) -> bytes:
    proc = subprocess.run(cmd, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode(errors="replace").strip() or f"{cmd[0]} failed")
    return proc.stdout


def make(out: Path, width: int, height: int, rotation: int = 0, seconds: int = 2) -> None:
    """A 30 fps H.264 + AAC clip that displays as quadrants at width x height."""
    if rotation not in STORE:
        raise ValueError(f"rotation {rotation}: use 0, 90, 180 or 270")
    hw, hh = width // 2, height // 2
    hexes = {name: "0x%02x%02x%02x" % rgb for name, rgb in COLOURS.items()}
    src = (f"color=c={hexes['red']}:s={width}x{height}:r=30:d={seconds}[bg];"
           f"color=c={hexes['green']}:s={width - hw}x{hh}:r=30:d={seconds}[g];"
           f"color=c={hexes['blue']}:s={hw}x{height - hh}:r=30:d={seconds}[b];"
           f"color=c={hexes['yellow']}:s={width - hw}x{height - hh}:r=30:d={seconds}[y];"
           f"[bg][g]overlay={hw}:0[t1];[t1][b]overlay=0:{hh}[t2];[t2][y]overlay={hw}:{hh}")
    store = STORE[rotation]
    graph = src + (f",{store}" if store else "") + "[v]"
    with tempfile.TemporaryDirectory() as tmp:
        stored = Path(tmp) / "stored.mp4"
        run(["ffmpeg", "-v", "error", "-y", "-filter_complex", graph, "-f", "lavfi", "-i",
             f"sine=frequency=440:duration={seconds}", "-map", "[v]", "-map", "0:a",
             "-c:v", "libx264", "-preset", "veryfast", "-crf", "12", "-pix_fmt", "yuv420p", "-bf", "0",
             "-c:a", "aac", "-shortest", str(stored)])
        if TAG[rotation]:
            run(["ffmpeg", "-v", "error", "-y", "-display_rotation", TAG[rotation], "-i", str(stored),
                 "-c", "copy", str(out)])
        else:
            stored.replace(out)


def displayed_size(path: Path) -> tuple[int, int, int]:
    info = json.loads(run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                           "stream=width,height:stream_side_data=rotation", "-of", "json", str(path)]))
    s = info["streams"][0]
    rotation = next((int(d.get("rotation", 0)) for d in s.get("side_data_list", [])), 0)
    w, h = int(s["width"]), int(s["height"])
    return (h, w, rotation) if rotation % 180 else (w, h, rotation)


def picture_rect(out_w: int, out_h: int, src_w: int, src_h: int, fit: str) -> tuple[float, float, float, float]:
    """Where the source picture lies in the output frame: (x, y, w, h). Fill crops, fit scales whole."""
    if fit == "fill":
        return 0.0, 0.0, float(out_w), float(out_h)
    scale = min(out_w / src_w, out_h / src_h)
    w, h = src_w * scale, src_h * scale
    return (out_w - w) / 2, (out_h - h) / 2, w, h


def nearest(rgb: np.ndarray) -> tuple[str, float]:
    name, ref = min(COLOURS.items(), key=lambda kv: float(np.sum((rgb - np.array(kv[1])) ** 2)))
    return name, float(np.sqrt(np.sum((rgb - np.array(ref)) ** 2)))


def check(path: Path, src_w: int, src_h: int, fit: str) -> list[str]:
    """Failures, or an empty list if the first frame shows the source the right way up."""
    width, height, rotation = displayed_size(path)
    raw = run(["ffmpeg", "-v", "error", "-i", str(path), "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"])
    frame = np.frombuffer(raw, dtype=np.uint8)
    if frame.size != width * height * 3:
        return [f"decoded {frame.size} bytes, expected {width}x{height} upright (rotation {rotation})"]
    frame = frame.reshape(height, width, 3).astype(float)
    x0, y0, w, h = picture_rect(width, height, src_w, src_h, fit)
    failures = []

    def sample(x: float, y: float) -> np.ndarray:
        cx, cy = int(round(x)), int(round(y))
        r = max(1, min(width, height) // 60)
        return frame[max(0, cy - r):cy + r + 1, max(0, cx - r):cx + r + 1].reshape(-1, 3).mean(axis=0)

    for want, fx, fy in QUADRANTS:
        got, distance = nearest(sample(x0 + fx * w, y0 + fy * h))
        if got != want or distance > 90:
            failures.append(f"{want} quadrant at ({fx:.2f}, {fy:.2f}) of the picture shows {got} (distance {distance:.0f})")
    if fit == "fit":
        bars = []
        if x0 >= 4:
            bars += [(x0 / 2, height / 2), (width - x0 / 2, height / 2)]
        if y0 >= 4:
            bars += [(width / 2, y0 / 2), (width / 2, height - y0 / 2)]
        for bx, by in bars:
            got, distance = nearest(sample(bx, by))
            if got != "black" or distance > 60:
                failures.append(f"bar at ({bx:.0f}, {by:.0f}) shows {got}, expected black")
    return failures


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("make")
    m.add_argument("out", type=Path)
    m.add_argument("--size", required=True)
    m.add_argument("--rotation", type=int, default=0)
    m.add_argument("--seconds", type=int, default=2)
    c = sub.add_parser("check")
    c.add_argument("file", type=Path)
    c.add_argument("--source", required=True, help="displayed source size, WxH")
    c.add_argument("--fit", choices=["fill", "fit"], required=True)
    mf = sub.add_parser("check-manifest")
    mf.add_argument("manifest", type=Path)
    mf.add_argument("--dir", type=Path, default=None)
    a = p.parse_args()

    if a.cmd == "make":
        w, h = (int(v) for v in a.size.split("x"))
        make(a.out, w, h, a.rotation, a.seconds)
        return 0
    cases = ([{"file": str(a.file), "source": a.source, "fit": a.fit}] if a.cmd == "check"
             else json.loads(a.manifest.read_text()))
    base = a.dir if a.cmd == "check-manifest" and a.dir else (a.manifest.parent if a.cmd == "check-manifest" else Path("."))
    status = 0
    for case in cases:
        path = Path(case["file"]) if a.cmd == "check" else base / case["file"]
        w, h = (int(v) for v in case["source"].split("x"))
        try:
            failures = check(path, w, h, case["fit"])
        except (RuntimeError, ValueError, KeyError, IndexError) as e:
            print(f"UNREADABLE {path.name}: {e}")
            status = max(status, 2)
            continue
        print(("PASS " if not failures else "FAIL ") + f"{path.name} (source {case['source']}, {case['fit']})")
        for f in failures:
            print(f"  - {f}")
        if failures:
            status = max(status, 1)
    return status


if __name__ == "__main__":
    sys.exit(main())
