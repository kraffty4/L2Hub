# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Диалог установки получает заметки целиком на языке окна. В списке версий остаётся выдержка."""
import json
import unittest
from unittest.mock import patch

from l2hub import updates


class UpdateDialog(unittest.TestCase):
    def test_dialog_preserves_end_on_both_languages(self):
        ru = "Заметки к выпуску\n\n" + "Описание. " * 340 + "Последний пункт."
        en = "Release notes\n\n" + "Description. " * 270 + "Last item."
        release = {"tag_name": "v1.2.5", "body": ru + "\n\n---\n\n" + en}
        for lang, text in (("ru", ru), ("en", en)):
            with self.subTest(lang=lang), patch.object(updates.i18n, "lang", return_value=lang), \
                    patch.object(updates, "_api", return_value="test"), \
                    patch.object(updates, "_get", return_value=json.dumps(release).encode()):
                self.assertEqual(updates.check()["notes"], text)
                self.assertLessEqual(len(updates.news_item(release, lang)["text"]), updates.NEWS_CHARS + 1)
