import json
import unittest
from pathlib import Path

import check_vosk_models as C


class CheckVoskModelsTest(unittest.TestCase):
    def test_the_shipped_catalog_yields_one_zip_url_per_language(self):
        catalog = json.loads(C.CATALOG.read_text("utf-8"))
        entries = C.urls(catalog)
        self.assertGreaterEqual(len(entries), 15)
        self.assertEqual(len({e[0] for e in entries}), len(entries))
        for locale, url, mb in entries:
            self.assertTrue(url.startswith("https://alphacephei.com/vosk/models/vosk-model-"), url)
            self.assertTrue(url.endswith(".zip"))
            self.assertGreater(mb, 0)


if __name__ == "__main__":
    unittest.main()
