#!/usr/bin/env python3
"""Make an HDR (HLG) test source and check that an export converted it to SDR.

A tone-mapping curve is a design choice, so "colours close to the original" depends on the curve
(measured: mean distance 37 to 160 for legitimate ffmpeg tone maps). What doesn't depend on it:
  * the export is 8-bit and not tagged HLG or PQ (an HDR passthrough fails this);
  * its first frame is far from the washed-out picture, i.e. the HDR source decoded as if it were
    SDR (a missing conversion fails this). Measured: legitimate tone maps are 62-125 away, a
    re-encoded washed-out picture 1.8, so the threshold is 20.
Issue #65. Exit status: 0 pass, 1 failure, 2 unreadable input.

Usage:
  hdr_check.py make hlg.mp4 [--size 360x640] [--seconds 2]
  hdr_check.py check export.mp4 --source hlg.mp4
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

import numpy as np

MIN_DISTANCE = 20.0
HDR_TRANSFERS = {"arib-std-b67", "smpte2084"}


def run(cmd: list[str]) -> bytes:
    proc = subprocess.run(cmd, capture_output=True)
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.decode(errors="replace").strip() or f"{cmd[0]} failed")
    return proc.stdout


def make(out: Path, width: int, height: int, seconds: int) -> None:
    """A true HLG clip: an SDR test pattern converted to BT.2020 HLG, 10-bit HEVC, with audio."""
    vf = ("zscale=transferin=bt709:primariesin=bt709:matrixin=bt709:rangein=tv:"
          "transfer=arib-std-b67:primaries=bt2020:matrix=2020_ncl:range=tv,format=yuv420p10le")
    run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"testsrc2=size={width}x{height}:rate=30:duration={seconds}",
         "-f", "lavfi", "-i", f"sine=frequency=440:duration={seconds}", "-vf", vf,
         "-c:v", "libx265", "-preset", "ultrafast",
         "-x265-params", "colorprim=bt2020:transfer=arib-std-b67:colormatrix=bt2020nc:log-level=error",
         "-color_primaries", "bt2020", "-color_trc", "arib-std-b67", "-colorspace", "bt2020nc", "-tag:v", "hvc1",
         "-c:a", "aac", "-shortest", str(out)])


def stream(path: Path) -> dict:
    info = json.loads(run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                           "stream=width,height,pix_fmt,color_transfer", "-of", "json", str(path)]))
    return info["streams"][0]


def first_frame(path: Path, width: int, height: int, as_sdr: bool = False) -> np.ndarray:
    # as_sdr: decode ignoring the colour tags, as an app without tone mapping would show it.
    vf = f"scale={width}:{height}" + (":in_color_matrix=bt709:out_color_matrix=bt709" if as_sdr else "")
    raw = run(["ffmpeg", "-v", "error", "-i", str(path), "-frames:v", "1", "-vf", vf, "-f", "rawvideo", "-pix_fmt", "rgb24", "-"])
    return np.frombuffer(raw, dtype=np.uint8).reshape(height, width, 3).astype(float)


def check(export: Path, source: Path) -> tuple[list[str], dict]:
    s = stream(export)
    width, height = int(s["width"]), int(s["height"])
    failures = []
    if s.get("color_transfer") in HDR_TRANSFERS:
        failures.append(f"export is tagged {s['color_transfer']}: still HDR, not converted to SDR")
    if "10" in s.get("pix_fmt", "") or "12" in s.get("pix_fmt", ""):
        failures.append(f"export is {s['pix_fmt']}, expected 8-bit SDR")
    washed = first_frame(source, width, height, as_sdr=True)
    out = first_frame(export, width, height)
    distance = float(np.sqrt(((out - washed) ** 2).sum(axis=2)).mean())
    if distance < MIN_DISTANCE:
        failures.append(f"first frame is {distance:.1f} from the washed-out picture (< {MIN_DISTANCE}): HDR was not converted")
    return failures, {"distance_from_washed_out": round(distance, 1), "pix_fmt": s.get("pix_fmt"),
                      "color_transfer": s.get("color_transfer", "unknown")}


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("make")
    m.add_argument("out", type=Path)
    m.add_argument("--size", default="360x640")
    m.add_argument("--seconds", type=int, default=2)
    c = sub.add_parser("check")
    c.add_argument("export", type=Path)
    c.add_argument("--source", type=Path, required=True)
    a = p.parse_args()
    if a.cmd == "make":
        w, h = (int(v) for v in a.size.split("x"))
        make(a.out, w, h, a.seconds)
        return 0
    try:
        failures, metrics = check(a.export, a.source)
    except (RuntimeError, ValueError, KeyError, IndexError) as e:
        print(f"UNREADABLE {a.export.name}: {e}")
        return 2
    print(("PASS " if not failures else "FAIL ") + a.export.name)
    print(json.dumps(metrics))
    for f in failures:
        print(f"  - {f}")
    return 0 if not failures else 1


if __name__ == "__main__":
    sys.exit(main())
