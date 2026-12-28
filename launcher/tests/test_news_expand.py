# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Полный текст в «О программе» и переход именно к выбранной версии."""
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import paths, updates
from l2hub.api import Api


class ExpandedNews(unittest.TestCase):
    def test_long_notes_in_both_languages(self):
        ru = "L2Hub 1.2.13 — новое\n\n" + ("Важная правка. " * 80).rstrip() + "\nПоследняя строка!"
        en = "L2Hub 1.2.13 — changes\n\n" + ("Important fix. " * 80).rstrip() + "\nFinal line!"
        release = {"tag_name": "v1.2.13", "body": ru + "\n---\n" + en}
        for lang, expected in (("ru", ru), ("en", en)):
            with self.subTest(lang=lang):
                item = updates.news_item(release, lang)
                self.assertLessEqual(len(item["text"]), updates.NEWS_CHARS + 1)
                self.assertTrue(item["text"].endswith("…"))
                self.assertTrue(item["truncated"])
                self.assertEqual(item["notes"], expected)

    def test_short_notes_with_title_and_local_command(self):
        item = updates.news_item({"tag_name": "v1.2.13", "body": "L2Hub 1.2.13 — title\n\nShort."}, "en")
        self.assertFalse(item["truncated"])
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "CHANGELOG.md"
            log.write_text("- **1.2.13** · 2026-12-14 — `check <папка>`.\n", encoding="utf-8")
            with patch.object(paths, "CHANGELOG", log):
                item, = Api().about()["news"]
            self.assertEqual(item["notes"], "check <папка>.")
            self.assertEqual(item["text"], item["notes"])
            self.assertFalse(item["truncated"])

    def test_local_changelog_without_github(self):
        notes = "Правка. " * 120 + "До конца!"
        with tempfile.TemporaryDirectory() as tmp, patch.object(updates, "_get") as get:
            log = Path(tmp) / "CHANGELOG.md"
            log.write_text(f"- **1.2.13** · 2026-12-14 — {notes}\n", encoding="utf-8")
            with patch.object(paths, "CHANGELOG", log):
                item, = Api().about()["news"]
            get.assert_not_called()
            self.assertTrue(item["text"].endswith("…"))
            self.assertEqual(item["notes"], notes)

    def test_one_request_and_offline_cache(self):
        notes = "Text " * 400 + "END"
        raw = json.dumps([{"tag_name": "v1.2.13", "body": notes}]).encode()
        with tempfile.TemporaryDirectory() as tmp, patch.object(paths, "HOME", Path(tmp)), \
                patch.object(updates, "repo", return_value="example/test"), \
                patch.object(updates, "_get", return_value=raw) as get:
            item, = Api().release_news(lang="en")["items"]
            get.assert_called_once()
            self.assertEqual(item["notes"], notes)
            get.side_effect = OSError()
            self.assertEqual(updates.recent("en"), [item])

    def test_open_selected_tag_without_changing_latest(self):
        api = Api()
        latest = "https://github.com/example/test/releases/latest"
        api._update = {"page": latest}
        with patch.object(updates, "repo", return_value="example/test"), patch.object(os, "startfile", create=True) as open_url:
            self.assertFalse(api.update_page("../other")["ok"])
            open_url.assert_not_called()
            self.assertTrue(api.update_page("1.2.13")["ok"])
            open_url.assert_called_once_with("https://github.com/example/test/releases/tag/v1.2.13")
            self.assertTrue(api.update_page()["ok"])
            open_url.assert_called_with(latest)
