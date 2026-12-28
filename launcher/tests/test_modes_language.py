# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Смена языка мира: язык, запомненный у персонажей в базе, сбрасывается, чтобы английский мир не показывал русские страницы."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, modes, paths, servers


class WorldLanguageCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.ini = self.root / "server" / "game" / "config" / "Custom" / "L2HubWorld.ini"
        self.ini.parent.mkdir(parents=True)
        self.queries = []
        for target, name, value in ((catalog, "server_dir", lambda p: self.root / "server"), (paths, "BACKUPS", self.root / "backups"),
                                    (servers, "db_query", self.query)):
            patcher = patch.object(target, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.p = {"id": "world", "type": "mobius"}

    def query(self, _p, sql):
        self.queries.append(sql)
        return [["language"]] if sql.startswith("SHOW COLUMNS") else []

    def test_language_switch_resets_stored_character_language_once(self):
        self.ini.write_bytes(b"# L2Hub\r\nL2HubLanguage = ru\r\n")
        modes.sync_language(self.p, "en")
        self.assertEqual(modes.world_language(self.p), "en")
        self.assertEqual(self.queries, ["SHOW COLUMNS FROM characters LIKE 'language'",
                                        "UPDATE characters SET language=NULL WHERE language IS NOT NULL"])
        self.queries.clear()
        modes.sync_language(self.p, "en")  # язык тот же — базу не трогаем
        self.assertEqual(self.queries, [])

    def test_missing_key_counts_as_russian(self):
        self.ini.write_bytes(b"# L2Hub\r\n")
        self.assertEqual(modes.world_language(self.p), "ru")
        modes.sync_language(self.p, "ru")
        self.assertEqual(self.queries, [])
        self.ini.write_bytes(b"# L2Hub\r\n")
        modes.sync_language(self.p, "en")
        self.assertEqual(len(self.queries), 2)

    def test_no_module_file_and_database_failure_do_not_break_the_start(self):
        self.assertIsNone(modes.world_language(self.p))
        modes.sync_language(self.p, "en")
        self.assertEqual(self.queries, [])
        self.ini.write_bytes(b"L2HubLanguage = ru\r\n")
        with patch.object(servers, "db_query", side_effect=RuntimeError("база не отвечает")):
            modes.sync_language(self.p, "en")  # не бросает
        self.assertEqual(modes.world_language(self.p), "en")

    def test_table_without_language_column_is_left_alone(self):
        with patch.object(servers, "db_query", return_value=[]) as query:
            self.assertFalse(modes.reset_character_language(self.p))
        self.assertEqual(query.call_count, 1)


if __name__ == "__main__":
    unittest.main()
