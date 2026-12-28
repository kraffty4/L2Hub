# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Новые настройки High Five и ограничения по хроникам без запуска сервера."""
from pathlib import Path
import unittest
from unittest.mock import patch

from l2hub import modes


MODULE = Path(__file__).resolve().parents[2] / "phantoms/core/dist"
FILE = "PhantomHunters.ini"
H5 = "ct26_highfive"
QUEST = "HunterGuildTrial"
GROUPS = {
    "HunterClanWarMap": ("clans", "Кланы между собой"),
    "HunterCraftOrders": ("hunters", "Торговля"),
    "HunterLeatherCommand": ("hunters", "Торговля"),
    "HunterSpotFloors": ("hunters", "Охота"),
    "HunterLearningSourceTrust": ("hunters", "Общение"),
    QUEST: ("hunters", "Задания на профессию"),
    "HunterTickBudget": ("people", "Нагрузка сервера"),
    "HunterFarLife": ("people", "Вдали от игроков"),
}


class WorldWaveTwoSettings(unittest.TestCase):
    def setUp(self):
        self.profile = {"id": H5, "type": "mobius"}
        self.server = patch.object(modes.catalog, "server_dir", return_value=MODULE)
        self.server.start()
        self.addCleanup(self.server.stop)

    def test_visible_only_where_supported(self):
        for cid in (H5, "epilogue", "interlude", "classic_tales", "ess_crow"):
            with self.subTest(chronicle=cid):
                profile = dict(self.profile, id="extra", chronicle=cid)
                pages = modes.pages(profile)
                rows = modes.switches(profile)
                for key, section in GROUPS.items():
                    row, = [r for r in rows if key in r["keys"]]
                    enabled_here = key not in (QUEST, "HunterFarLife") or cid == H5
                    self.assertEqual(row["available"], enabled_here)
                    self.assertFalse(row["value"])
                    self.assertEqual(row["file"], FILE)
                    self.assertEqual(row["keys"], [key])
                    self.assertFalse(row["bulk"])
                    places = [(p["id"], sub.get("title")) for p in pages for sub in p["subs"]
                              for sid in sub.get("ids", []) if sid == row["id"]]
                    self.assertEqual(places, [section] if enabled_here else [])
                    for mode in modes.table()["modes"]:
                        self.assertNotIn(row["id"], modes._mode_switches(profile, mode))

    def test_each_switch_leaves_other_settings_untouched(self):
        with patch.object(modes, "_save") as save:
            for row in modes.switches(self.profile):
                key = row.get("key")
                if key not in GROUPS:
                    continue
                for value in (True, False):
                    with self.subTest(key=key, value=value):
                        modes.set_switch(self.profile, row["id"], value)
                        save.assert_called_once_with(self.profile, [
                            {"part": "game", "file": FILE, "key": key, "value": str(value)}
                        ])
                        save.reset_mock()

    def test_guild_trial_is_blocked_outside_high_five_even_with_shared_ini(self):
        sid, = [s["id"] for s in modes.switches(self.profile) if s.get("key") == QUEST]
        other = dict(self.profile, id="interlude")
        with patch.object(modes, "_save") as save:
            with self.assertRaises(ValueError):
                modes.set_switch(other, sid, True)
            self.assertEqual(modes.set_switches(other, {sid: True})["changed"], [])
            save.assert_not_called()

    def test_previous_server_with_no_new_keys(self):
        with patch.object(modes, "_read", return_value=None), patch.object(modes, "_save") as save:
            rows = [s for s in modes.switches(self.profile) if s.get("key") in GROUPS]
            self.assertEqual(len(rows), len(GROUPS))
            self.assertFalse(any(s["available"] for s in rows))
            result = modes.set_switches(self.profile, {s["id"]: True for s in rows})
            self.assertEqual(result["changed"], [])
            save.assert_not_called()


if __name__ == "__main__":
    unittest.main()
