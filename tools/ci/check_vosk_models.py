#!/usr/bin/env python3
"""Checks every offline speech model Rakho offers can be downloaded (issue #112).

Reads app/src/main/assets/vosk-models.json and sends a HEAD request for each model archive.
Fails if any answers other than 200, and prints each archive's real size next to the size the
app shows. Usage: check_vosk_models.py [catalog.json]
"""
from __future__ import annotations

import json
import sys
import urllib.request
from pathlib import Path

CATALOG = Path(__file__).resolve().parents[2] / "app/src/main/assets/vosk-models.json"


def urls(catalog: dict) -> list[tuple[str, str, int]]:
    base = catalog["base"]
    return [(m["locale"], f"{base}{m['name']}.zip", int(m["mb"])) for m in catalog["models"]]


def head(url: str) -> tuple[int, int | None]:
    request = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "rakho-ci"})
    try:
        with urllib.request.urlopen(request, timeout=30) as r:
            size = r.headers.get("Content-Length")
            return r.status, int(size) if size else None
    except urllib.error.HTTPError as e:
        return e.code, None


def main() -> int:
    catalog = json.loads(Path(sys.argv[1] if len(sys.argv) > 1 else CATALOG).read_text("utf-8"))
    failed = 0
    print("| Language | Model | Shown | Actual | |\n|---|---|---|---|---|")
    for locale, url, mb in urls(catalog):
        status, size = head(url)
        actual = f"{size / 1_000_000:.0f} MB" if size else "?"
        ok = status == 200
        failed += not ok
        print(f"| {locale} | {url.rsplit('/', 1)[-1]} | {mb} MB | {actual} | {'ok' if ok else f'HTTP {status}'} |")
    if failed:
        print(f"::error::{failed} speech model(s) can't be downloaded")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
