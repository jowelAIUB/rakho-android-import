#!/usr/bin/env python3
"""Fail unless device tests actually ran: Gradle reports BUILD SUCCESSFUL when the APK fails to
install and no test runs at all (issue #77).

Usage: assert_tests_ran.py [--min N] [--expect-class CLASS]... <glob>...
  e.g. assert_tests_ran.py --expect-class app.rakho.AppSmokeTest '**/build/outputs/androidTest-results/**/*.xml'

Fails when no report exists, fewer than N test cases ran (skipped ones don't count), any case
failed or errored, or an expected class has no case that ran. Prints a one-line summary, also to
the GitHub job summary when available.
"""

from __future__ import annotations

import argparse
import glob
import os
import sys
import xml.etree.ElementTree as ET


def check(patterns: list[str], minimum: int, expected: list[str]) -> tuple[bool, str]:
    files = sorted({p for pattern in patterns for p in glob.glob(pattern, recursive=True)})
    if not files:
        return False, f"no test reports match {' '.join(patterns)}: no test ran"
    ran = failed = skipped = 0
    classes: set[str] = set()
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as e:
            return False, f"unreadable test report {path}: {e}"
        for case in root.iter("testcase"):
            if case.find("skipped") is not None:
                skipped += 1
                continue
            ran += 1
            classes.add(case.get("classname") or "")
            if case.find("failure") is not None or case.find("error") is not None:
                failed += 1
    summary = f"{ran} test(s) ran, {failed} failed, {skipped} skipped, {len(files)} report(s)"
    problems = []
    if ran < minimum:
        problems.append(f"expected at least {minimum} test(s) to run")
    if failed:
        problems.append(f"{failed} test(s) failed")
    missing = [c for c in expected if c not in classes]
    if missing:
        problems.append("no test ran in " + ", ".join(missing))
    return not problems, summary + ("" if not problems else ": " + "; ".join(problems))


def main() -> int:
    p = argparse.ArgumentParser()
    p.add_argument("--min", type=int, default=1)
    p.add_argument("--expect-class", action="append", default=[])
    p.add_argument("patterns", nargs="+")
    a = p.parse_args()
    ok, message = check(a.patterns, a.min, a.expect_class)
    print(message if ok else f"::error::{message}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(("✅ " if ok else "❌ ") + message + "\n")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
