# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Список последних версий в «О программе» для английского окна: заметки релизов вместо русского CHANGELOG.md."""

import json
import tempfile
import unittest
import urllib.error
from pathlib import Path
from unittest.mock import patch

from l2hub import paths, updates

BODY = ("**L2Hub 1.1.2 — английский в «Моём мире»**\n\nОбе правки прислал aegames1.\n\n**Окно**\n- Статусы пешек.\n\n---\n\n"
        "**L2Hub 1.1.2 — English in “My World”**\n\nBoth changes were sent by aegames1.\n\n**The window**\n- Pawn statuses no longer stay Russian.\n")


def release(tag, body=BODY, **extra):
    return {"tag_name": tag, "body": body, "published_at": "2026-12-14T15:19:31Z", **extra}


class NewsCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.home = Path(temporary.name)
        for target, value in ((paths, {"HOME": self.home}), (updates, {"__version__": "1.1.2"})):
            for name, v in value.items():
                patcher = patch.object(target, name, v)
                patcher.start()
                self.addCleanup(patcher.stop)

    def test_english_half_becomes_a_line_without_cyrillic(self):
        item = updates.news_item(release("v1.1.2"), "en")
        self.assertEqual((item["version"], item["date"], item["title"]), ("1.1.2", "2026-12-14", "English in “My World”"))
        self.assertEqual(item["text"], "Both changes were sent by aegames1. The window Pawn statuses no longer stay Russian.")
        self.assertNotRegex(item["title"] + item["text"], "[А-Яа-яЁё]")
        self.assertEqual(updates.news_item(release("v1.1.2"), "ru")["title"], "Английский в «Моём мире»")
        self.assertEqual(updates.news_item(release("v1.0.25", "Fixes 1.0.25 — the schedule page\n\nAll fixed."), "en")["title"], "The schedule page")

    def test_release_without_english_half_draft_and_empty_are_skipped(self):
        self.assertIsNone(updates.news_item(release("v1.0.0", "Только по-русски."), "en"))
        self.assertIsNone(updates.news_item(release("v1.0.0", ""), "en"))
        self.assertIsNone(updates.news_item(release("v1.0.0", draft=True), "en"))
        self.assertIsNone(updates.news_item(release("v1.0.0", prerelease=True), "en"))

    def test_long_notes_are_cut_at_a_word(self):
        item = updates.news_item(release("v1.0.0", "Title line\n\n" + "word " * 400), "en")
        self.assertLessEqual(len(item["text"]), updates.NEWS_CHARS + 1)
        self.assertTrue(item["text"].endswith("word…"))

    def test_recent_keeps_installed_and_older_versions_newest_first_and_remembers_them(self):
        answer = json.dumps([release("v1.0.25"), release("v1.2.0"), release("v1.1.2"), release("v0.4.176", ""), "мусор"]).encode()
        with patch.object(updates, "_get", return_value=answer), patch.object(updates, "repo", return_value="owner/name"):
            items = updates.recent("en", 6)
        self.assertEqual([x["version"] for x in items], ["1.1.2", "1.0.25"])
        # Без связи — то, что запомнили в прошлый раз.
        with patch.object(updates, "_get", side_effect=urllib.error.URLError("нет сети")), patch.object(updates, "repo", return_value="owner/name"):
            self.assertEqual([x["version"] for x in updates.recent("en", 1)], ["1.1.2"])

    def test_recent_without_network_and_cache_is_empty(self):
        with patch.object(updates, "_get", side_effect=TimeoutError()), patch.object(updates, "repo", return_value="owner/name"):
            self.assertEqual(updates.recent("en"), [])
        with patch.object(updates, "repo", return_value=""):
            self.assertEqual(updates.recent("en"), [])


if __name__ == "__main__":
    unittest.main()
