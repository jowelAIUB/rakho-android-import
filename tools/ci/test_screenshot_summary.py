import tempfile
import unittest
from pathlib import Path

import screenshot_summary as S


class ScreenshotSummaryTest(unittest.TestCase):
    def test_lists_each_changed_screenshot_once(self):
        with tempfile.TemporaryDirectory() as d:
            for n in ["studio_phone_compare.png", "studio_phone_actual.png", "trim_bangla_compare.png", "other.png"]:
                (Path(d) / n).write_bytes(b"")
            self.assertEqual(S.changed(Path(d)), ["studio_phone", "trim_bangla"])
            text = S.summary(S.changed(Path(d)))
            self.assertIn("2 changed", text)
            self.assertIn("`trim_bangla`", text)

    def test_nothing_changed_or_no_directory(self):
        self.assertEqual(S.changed(Path("/nonexistent/roborazzi")), [])
        self.assertIn("No screenshot changed", S.summary([]))


if __name__ == "__main__":
    unittest.main()
