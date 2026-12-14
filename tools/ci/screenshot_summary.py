#!/usr/bin/env python3
"""Lists the screenshots that changed, for the CI job summary (issue #58).

Roborazzi writes <name>_compare.png (reference, diff, new side by side) and <name>_actual.png
for every screenshot that differs from its golden. Usage:
  screenshot_summary.py app/build/outputs/roborazzi >> "$GITHUB_STEP_SUMMARY"
"""
from __future__ import annotations

import sys
from pathlib import Path


def changed(directory: Path) -> list[str]:
    if not directory.is_dir():
        return []
    return sorted(p.name[: -len("_compare.png")] for p in directory.glob("*_compare.png"))


def summary(names: list[str]) -> str:
    if not names:
        return "### Screenshots\nNo screenshot changed.\n"
    rows = "\n".join(f"| `{n}` |" for n in names)
    return (
        f"### Screenshots: {len(names)} changed\n"
        "Download the **screenshot-diffs** artifact: each `<name>_compare.png` shows the golden, the diff "
        "and the new picture side by side. If the change is intended, update the goldens "
        "(docs/ci-cd.md, \"Screenshot tests\").\n\n| Screenshot |\n|---|\n" + rows + "\n"
    )


def main() -> int:
    print(summary(changed(Path(sys.argv[1]))))
    return 0


if __name__ == "__main__":
    sys.exit(main())
