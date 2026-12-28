# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Переключатели живого мира и границы шанса уговора, без запущенного сервера."""

import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import configs, modes

MODULE = Path(__file__).resolve().parents[2] / "phantoms/core/dist"
FILE = "PhantomHunters.ini"
CHANCE = "HunterPromiseChance"
SECTIONS = {
    "HunterEnchantBuyFromStores": ("hunters", "Торговля"),
    "HunterPromises": ("hunters", "Общение"),
    "HunterClanRecruitReply": ("clans", "Ты и кланы"),
    "HunterClanWarSurrender": ("clans", "Кланы между собой"),
    "HunterRaidAdmission": ("bosses", "Рейд-боссы"),
}


class LivingWorldSettings(unittest.TestCase):
    def setUp(self):
        self.profile = {"id": "ct26_highfive", "type": "mobius"}
        self.table = modes.table()
        self.sections = [(page["id"], sub) for page in modes.pages(self.profile) for sub in page["subs"]]

    def test_switch_placement_and_defaults(self):
        with patch.object(modes.catalog, "server_dir", return_value=MODULE):
            switches = modes.switches(self.profile)
        for key, expected in SECTIONS.items():
            with self.subTest(key=key):
                row, = [s for s in switches if key in s["keys"]]
                self.assertEqual((row["file"], row["keys"]), (FILE, [key]))
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])
                self.assertFalse(row.get("brain"))
                places = [(page, sub["title"]) for page, sub in self.sections
                          for sid in sub.get("ids", []) if sid == row["id"]]
                self.assertEqual(places, [expected])
                for mode in self.table["modes"]:
                    self.assertNotIn(row["id"], modes._mode_switches(self.profile, mode))

    def test_switch_changes_only_its_own_key(self):
        with patch.object(modes.catalog, "server_dir", return_value=MODULE), patch.object(modes, "_save") as save:
            for switch in self.table["switches"]:
                key = switch.get("key")
                if key not in SECTIONS:
                    continue
                for value in (True, False):
                    with self.subTest(key=key, value=value):
                        modes.set_switch(self.profile, switch["id"], value)
                        save.assert_called_once_with(self.profile, [
                            {"part": "game", "file": FILE, "key": key, "value": str(value)}
                        ])
                        save.reset_mock()

    def test_chance_is_an_integer_percentage(self):
        (page, sub, field), = [(page, sub, field) for page, sub in self.sections
                               for field in sub.get("keys", []) if field[0] == CHANCE]
        self.assertEqual((page, sub["title"]), SECTIONS["HunterPromises"])
        self.assertEqual(sub["file"], FILE)
        self.assertEqual(field[4], {"min": 0, "max": 100, "step": 1})
        rules = self.table["validation"]
        self.assertEqual(rules[FILE][CHANCE]["title"], field[1])
        edit = {"part": "game", "file": FILE, "key": CHANCE}
        for value in ("0", "35", "100"):
            self.assertEqual(configs._validated_edit(dict(edit, value=value), rules)["value"], value)
        for value in ("-1", "101", "12.5", "", "NaN"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                configs._validated_edit(dict(edit, value=value), rules)


if __name__ == "__main__":
    unittest.main()
