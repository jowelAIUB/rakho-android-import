"""Tests for assert_tests_ran.py (issue #77)."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from assert_tests_ran import check  # noqa: E402


def report(directory: Path, name: str, cases: str) -> None:
    (directory / name).write_text(f'<testsuite name="s">{cases}</testsuite>', encoding="utf-8")


PASS = '<testcase classname="app.A" name="one"/>'
FAIL = '<testcase classname="app.B" name="two"><failure message="boom">trace</failure></testcase>'
ERROR = '<testcase classname="app.B" name="three"><error message="crash"/></testcase>'
SKIP = '<testcase classname="app.C" name="four"><skipped/></testcase>'


class AssertTestsRanTest(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.glob = str(self.dir / "*.xml")

    def test_no_reports_means_no_test_ran(self):
        # The APK failed to install: Gradle wrote no results but reported success.
        ok, message = check([self.glob], 1, [])
        self.assertFalse(ok)
        self.assertIn("no test ran", message)

    def test_an_empty_report_fails(self):
        report(self.dir, "empty.xml", "")
        ok, message = check([self.glob], 1, [])
        self.assertFalse(ok)
        self.assertIn("0 test(s) ran", message)

    def test_skipped_cases_do_not_count(self):
        report(self.dir, "skip.xml", SKIP)
        ok, message = check([self.glob], 1, ["app.C"])
        self.assertFalse(ok)
        self.assertIn("no test ran in app.C", message)

    def test_failures_and_errors_fail(self):
        report(self.dir, "r.xml", PASS + FAIL + ERROR)
        ok, message = check([self.glob], 1, [])
        self.assertFalse(ok)
        self.assertIn("2 test(s) failed", message)

    def test_a_missing_expected_class_fails(self):
        report(self.dir, "r.xml", PASS)
        ok, message = check([self.glob], 1, ["app.A", "app.Missing"])
        self.assertFalse(ok)
        self.assertIn("no test ran in app.Missing", message)

    def test_every_expected_class_ran(self):
        report(self.dir, "a.xml", PASS)
        report(self.dir, "c.xml", SKIP + '<testcase classname="app.C" name="five"/>')
        ok, message = check([self.glob], 2, ["app.A", "app.C"])
        self.assertTrue(ok, message)
        self.assertEqual(message, "2 test(s) ran, 0 failed, 1 skipped, 2 report(s)")

    def test_an_unreadable_report_fails(self):
        (self.dir / "bad.xml").write_text("<testsuite", encoding="utf-8")
        ok, message = check([self.glob], 1, [])
        self.assertFalse(ok)
        self.assertIn("unreadable", message)


if __name__ == "__main__":
    unittest.main()
