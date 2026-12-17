"""Снимок конструктора на отдельном минимальном профиле High Five."""

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, live_presets, modes, paths, population, servers, world_recipes
from l2hub.api import Api


class WorldRecipesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.p = {"id": "test_h5", "chronicle": "ct26_highfive", "type": "mobius", "server": "servers/test/server"}
        self.folder = self.home / self.p["server"] / "game" / "config"
        self.folder.mkdir(parents=True)
        for mock in (patch.object(paths, "HOME", self.home), patch.object(paths, "DATA", self.home / "data"),
                     patch.object(paths, "BACKUPS", self.home / "data/backups"),
                     patch.object(catalog, "profile", return_value=self.p),
                     patch.object(servers, "part_process", return_value=None),
                     patch.object(population, "state", return_value={"packs": [], "available": False})):
            mock.start()
            self.addCleanup(mock.stop)
        self.api = Api()

    def snapshot(self):
        return self.api.server_modes(self.p["id"]).get("worldBuilder")

    def write(self, filename, text):
        (self.folder / filename).write_bytes(b"\xef\xbb\xbf" + text.replace("\n", "\r\n").encode())

    def test_recipes_cover_only_selected_keys_and_read_only(self):
        self.write("Rates.ini", "RateXp = 3\nRateQuestRewardXP = 3.0\nRateSp = 3\nRateQuestRewardSP = 3\n"
                   "DropAmountMultiplierByItemId = 100,8;57,2;200,3\nRateQuestRewardAdena = 2\n"
                   "DeathDropAmountMultiplier = 1.5\nSpoilDropAmountMultiplier = 1.5\n")
        self.write("Player.ini", "AutoLoot = True\nAutoLearnSkills = false\n")
        book = json.loads((paths.PACKAGE / "world_recipes.json").read_bytes())
        files = {}
        ids = set(book["switches"]) | set(live_presets.ALL)
        for s in modes.table()["switches"]:
            if s["id"] in ids:
                for k in s.get("keys") or [s["key"]]:
                    files.setdefault(s["file"], []).append(k)
        for file, keys in files.items():
            if file.endswith(".xml"):
                self.write(file, "<classMaster " + " ".join(f'{k}="false"' for k in keys) + " />")
            else:
                self.write(file, "".join(f"{k} = false\n" for k in keys))

        def tree():
            return {p: p.read_bytes() for p in self.home.rglob("*") if p.is_file()}

        before = tree()
        # Проверяем дерево целиком, включая новые файлы и пустые папки.
        dirs = set(self.home.rglob("*"))
        data = self.snapshot()
        self.assertEqual(set(self.home.rglob("*")), dirs)
        self.assertEqual(tree(), before)
        self.assertEqual(data["profile"], self.p["id"])
        self.assertEqual(len(data["current"]), 36)
        self.assertEqual(data["current"]["adena"], 2)
        self.assertEqual(data["current"]["drop"], 1.5)
        self.assertFalse(data["current"]["gmshop"])
        self.assertTrue(data["current"]["AutoLoot"])
        self.assertEqual(len({s["id"] for s in data["scenarios"]}), 8)
        for item, scenario in zip(book["scenarios"], data["scenarios"], strict=True):
            values = scenario["values"]
            self.assertEqual(values.keys(), data["current"].keys())
            self.assertFalse(set(values) & set(live_presets.PERFORMANCE))
            self.assertEqual({k for k in live_presets.ALL if values[k]}, set(live_presets.PRESETS[item["live"]][2]))
            self.assertEqual({k for k in values if values[k] is True and k not in live_presets.ALL}, set(item["enabled"]))
            self.assertEqual({k: values[k] for k in book["rates"]}, item["rates"])

    def test_preserve_mixed_dynamic_missing_and_prices(self):
        self.write("Rates.ini", "RateXp = 3\nRateQuestRewardXP = 4\nRateSp = 3\nRateQuestRewardSP = 3\n"
                   "DropAmountMultiplierByItemId = 100,3\nRateQuestRewardAdena = 1\n")
        self.write("DynamicExpRates.xml", '<dynamic level="1" exp="5" sp="3" />')
        self.write("BossAnnouncements.ini", "RaidBossSpawnAnnouncements = True\nRaidBossDefeatAnnouncements = False\n")
        self.write("PhantomHunters.ini", "HunterHardSpots = True\n")
        self.write("Player.ini", "AutoLoot = unknown\n")
        price = paths.DATA / "gmshop" / "test_h5.json"
        price.parent.mkdir(parents=True)
        price.write_text('{"prices":{"1":{"example":137}}}', encoding="utf-8")
        data = self.snapshot()
        self.assertTrue(data["customPrices"])
        self.assertTrue(data["dynamicExp"])
        self.assertEqual(data["fields"]["xp"]["parts"], {"RateXp": 3, "RateQuestRewardXP": 4})
        self.assertEqual(data["current"], {"adena": 1, "hardspots": True})
        for key, why in (("xp", "mixed"), ("rbannounce", "mixed"), ("sp", "dynamic"), ("AutoLoot", "missing"),
                         ("enchantstores", "missing")):
            self.assertEqual(data["fields"][key]["skip"], why)
        for scenario in data["scenarios"]:
            self.assertEqual(scenario["values"].keys(), data["current"].keys())

    def test_ambiguous_adena(self):
        for raw in (None, "57,", "57,-1", "57,2;57,3", "57,3junk", "57,nan", "57,inf"):
            self.assertIsNone(world_recipes._multiplier(raw, True))
        self.assertEqual(world_recipes._multiplier("99,8; 57,0.7;3,1", True), 0.7)

    def test_empty_and_other_chronicles(self):
        self.assertIsNone(self.snapshot())
        self.write("Player.ini", "AutoLoot = True\n")
        self.assertIn("AutoLoot", self.snapshot()["current"])
        self.p["chronicle"] = "interlude"
        self.assertIsNone(self.snapshot())
        self.assertIsNone(world_recipes.describe({"id": "ct26_highfive"}, {"ok": False}))
