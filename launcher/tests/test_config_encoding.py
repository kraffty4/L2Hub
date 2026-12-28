# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Ключи ini в файле не в UTF-8: дозапись перед стартом и чтение набора населения не должны молча пропадать."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import configs, population


class NotUtf8(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.custom = self.root / "server/game/config/Custom"
        self.custom.mkdir(parents=True)
        self.backups = self.root / "backups"
        self.note = "# язык мира\r\n".encode("cp1251")

    def ensure(self, file, key, value):
        return configs.ensure_value(self.root / "server", self.backups, "game", file, key, value, "заметка")

    def test_existing_key_changes_and_comment_bytes_stay(self):
        file = self.custom / "L2HubWorld.ini"
        file.write_bytes(self.note + b"L2HubLanguage = ru\r\nOther = 1\r\n")
        self.assertTrue(self.ensure("L2HubWorld.ini", "L2HubLanguage", "en"))
        self.assertEqual(file.read_bytes(), self.note + b"L2HubLanguage = en\r\nOther = 1\r\n")
        self.assertFalse(self.ensure("L2HubWorld.ini", "L2HubLanguage", "en"))

    def test_missing_key_is_appended(self):
        file = self.custom / "PhantomHunters.ini"
        file.write_bytes(self.note + b"HuntersMax = 5\r\n")
        self.assertTrue(self.ensure("PhantomHunters.ini", "HunterMind", "True"))
        raw = file.read_bytes()
        self.assertTrue(raw.startswith(self.note + b"HuntersMax = 5\r\n"))
        self.assertTrue(raw.endswith(b"HunterMind = True\r\n"))

    def test_population_choice(self):
        (self.custom / population.CONFIG_FILE).write_bytes(self.note + f"{population.CONFIG_KEY} = western_alt\r\n".encode())
        with patch.object(population.catalog, "server_dir", return_value=self.root / "server"):
            self.assertEqual(population.choice({"id": "ct26_highfive"}), "western_alt")


if __name__ == "__main__":
    unittest.main()
