"""Tests for check_test_methods.py (issue #84)."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from check_test_methods import problems  # noqa: E402


class CheckTestMethodsTest(unittest.TestCase):
    def test_expression_body_without_unit_is_flagged(self):
        # The shape that disabled PortraitQualityExportTest and HdrExportTest.
        text = "class A {\n    @Test\n    fun exportsHdr() = runBlocking {\n        copy()\n    }\n}\n"
        self.assertEqual(problems(text), [(2, "exportsHdr")])

    def test_one_line_expression_body_is_flagged(self):
        self.assertEqual(problems("@Test fun rung1() = run()\n"), [(1, "rung1")])

    def test_declared_unit_is_allowed(self):
        self.assertEqual(problems("@Test\nfun ok(): Unit = runBlocking {\n}\n"), [])

    def test_block_body_is_allowed(self):
        self.assertEqual(problems("@Test\nfun ok() {\n    export()\n}\n"), [])

    def test_backtick_names_and_other_annotations(self):
        text = '@Test\n@Config(qualifiers = "en")\nfun `a long name`() = runTest {\n}\n'
        self.assertEqual(problems(text), [(1, "`a long name`")])

    def test_other_return_types_are_flagged(self):
        self.assertEqual(problems("@Test fun x(): Long = 1L\n"), [(1, "x")])

    def test_functions_without_test_are_ignored(self):
        self.assertEqual(problems("private fun export(q: Quality) = runBlocking {\n}\n"), [])


if __name__ == "__main__":
    unittest.main()
