# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Главный выключатель мозгов: обычный пользователь может выключить запросы к модели из окна."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, modes, paths


class BrainsSwitchCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.ini = self.root / "server" / "game" / "config" / "Custom" / "FakePlayers.ini"
        self.ini.parent.mkdir(parents=True)
        for target, name, value in ((catalog, "server_dir", lambda p: self.root / "server"), (paths, "BACKUPS", self.root / "backups")):
            patcher = patch.object(target, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.p = {"id": "world", "type": "mobius"}

    def test_switch_is_in_the_table_and_on_a_settings_page(self):
        table = modes.table()
        row = next(s for s in table["switches"] if s["id"] == "brains")
        self.assertEqual((row["file"], row["key"]), ("FakePlayers.ini", "FakePlayerBrain"))
        self.assertTrue(any("brains" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))

    def test_state_follows_the_config_key(self):
        self.assertIsNone(modes.brains_enabled(self.p))  # файла нет — выключателя нет
        self.ini.write_bytes(b"# Fake players\r\nFakePlayerBrain = True\r\n")
        self.assertIs(modes.brains_enabled(self.p), True)
        modes.set_switch(self.p, "brains", False)
        self.assertIs(modes.brains_enabled(self.p), False)
        self.assertIn(b"FakePlayerBrain = False\r\n", self.ini.read_bytes())
        modes.set_switch(self.p, "brains", True)
        self.assertIs(modes.brains_enabled(self.p), True)

    def test_non_mobius_build_has_no_switch(self):
        self.assertIsNone(modes.brains_enabled({"id": "c4", "type": "l2solo"}))


if __name__ == "__main__":
    unittest.main()
