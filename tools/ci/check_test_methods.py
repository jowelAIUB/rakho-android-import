#!/usr/bin/env python3
"""Fail if a JUnit @Test function could return a value (issue #84).

JUnit rejects a whole test class when a test method isn't void ("Method x() should be void").
In Kotlin, `@Test fun x() = runBlocking { ... }` returns whatever the block's last statement
returns, so an innocent edit at the end of a test silently disables every test in its class.
Every @Test function must therefore have a block body `{ ... }` or declare `: Unit =`.

Usage: check_test_methods.py [root ...]   (default: every src/test and src/androidTest tree)
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

# @Test, then other annotations or blank lines, then the function header up to its body.
TEST_FUN = re.compile(r"@Test\b(?:\s*@[\w.]+(?:\([^)]*\))?)*\s*(?:(?:private|internal|public|override|open)\s+)*"
                      r"fun\s+(`[^`]+`|\w+)\s*\(([^)]*)\)\s*(:\s*[\w.<>?, ]+)?\s*([={])")


def problems(text: str) -> list[tuple[int, str]]:
    found = []
    for m in TEST_FUN.finditer(text):
        name, _, return_type, body = m.groups()
        if body == "=" and (return_type is None or return_type.replace(":", "").strip() != "Unit"):
            line = text.count("\n", 0, m.start()) + 1
            found.append((line, name))
    return found


def main(argv: list[str]) -> int:
    roots = [Path(a) for a in argv] or [p for p in Path(".").glob("*/src/*") if p.name in ("test", "androidTest")]
    bad = 0
    for root in roots:
        for path in sorted(root.rglob("*.kt")):
            for line, name in problems(path.read_text(encoding="utf-8")):
                print(f"::error file={path},line={line}::@Test {name} has an expression body without ': Unit'. "
                      "JUnit would reject the whole class if it returned a value; declare ': Unit =' or use a block body.")
                bad += 1
    print(f"{bad} problem(s)" if bad else "every @Test function is void")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
