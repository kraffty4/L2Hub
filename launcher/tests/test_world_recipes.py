# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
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
                   "DeathDropAmountMultiplier = 1.5\nSpoilDropAmountMultiplier = 1.5\n"
                   "DeathDropChanceMultiplier = 2\nSpoilDropChanceMultiplier = 2\nRatePartyXp = 1.5\nRatePartySp = 1.5\n")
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
                self.write(file, "".join(f"{k} = false\n" for k in keys) + ("HunterWorldTempo = 140\n" if file == "PhantomHunters.ini" else ""))

        def tree():
            return {p: p.read_bytes() for p in self.home.rglob("*") if p.is_file()}

        before = tree()
        # Проверяем дерево целиком, включая новые файлы и пустые папки.
        dirs = set(self.home.rglob("*"))
        data = self.snapshot()
        self.assertEqual(set(self.home.rglob("*")), dirs)
        self.assertEqual(tree(), before)
        self.assertEqual(data["profile"], self.p["id"])
        self.assertEqual(len(data["current"]), 77)
        self.assertEqual(data["current"]["adena"], 2)
        self.assertEqual(data["current"]["drop"], 1.5)
        self.assertEqual({k: data["current"][k] for k in book["extras"]}, {"dropchance": 2, "spoilchance": 2, "party": 1.5, "tempo": 140})
        self.assertEqual((data["fields"]["tempo"]["min"], data["fields"]["tempo"]["max"], data["fields"]["tempo"]["unit"]), (10, 300, "%"))
        self.assertFalse(data["current"]["gmshop"])
        self.assertTrue(data["current"]["AutoLoot"])
        self.assertEqual(len({s["id"] for s in data["scenarios"]}), 8)
        for item, scenario in zip(book["scenarios"], data["scenarios"], strict=True):
            values = scenario["values"]
            self.assertEqual(values.keys(), data["current"].keys())
            self.assertFalse(set(values) & set(live_presets.PERFORMANCE))
            self.assertEqual({k for k in live_presets.ALL if values[k]}, set(live_presets.PRESETS[item["live"]][2]))
            self.assertEqual({k for k in values if values[k] is True and k not in live_presets.ALL}, set(item["enabled"]))
            # Сценарий задаёт и то, что после режима «x10» осталось бы от него: шансы ×2 и прибавку пати ×1,5.
            usual = {k: extra["usual"] for k, extra in book["extras"].items()}
            self.assertEqual({k: values[k] for k in [*book["rates"], *book["extras"]]}, {**usual, **item["rates"]})

    def test_loot_amount_is_whole(self):
        """Сервер отбрасывает дробь у количества: ×0,8 убрал бы вещи и рецепты, ×1,5 ничего бы не добавил. Доли — только шансом."""
        for item in json.loads((paths.PACKAGE / "world_recipes.json").read_bytes())["scenarios"]:
            for key in ("drop", "spoil"):
                self.assertEqual(item["rates"][key], int(item["rates"][key]), (item["id"], key))
                self.assertGreaterEqual(item["rates"][key], 1, (item["id"], key))

    def test_scenarios_within_limits(self):
        book = json.loads((paths.PACKAGE / "world_recipes.json").read_bytes())
        table = json.loads((paths.PACKAGE / "server_modes.json").read_bytes())["validation"]["PhantomHunters.ini"]["HunterWorldTempo"]
        tempo = book["extras"]["tempo"]
        self.assertEqual((tempo["min"], tempo["max"]), (table["min"], table["max"]))
        for item in book["scenarios"]:
            self.assertLessEqual(set(item["rates"]), {*book["rates"], *book["extras"]})
            self.assertTrue(tempo["min"] <= item["rates"].get("tempo", 100) <= 100, item["id"])

    def test_new_program_does_not_touch_world(self):
        """Обновление программы меняет сценарии, а не мир: файлы прежние, новые числа видны только как предложение."""
        self.write("Rates.ini", "RateXp = 10\nRateQuestRewardXP = 10\nDeathDropAmountMultiplier = 3\n")
        self.write("PhantomHunters.ini", "HunterWorldTempo = 100\nHunterHardSpots = True\n")
        before = {p: p.read_bytes() for p in self.home.rglob("*") if p.is_file()}
        old = self.snapshot()
        book = json.loads((paths.PACKAGE / "world_recipes.json").read_bytes())
        for item in book["scenarios"]:
            item["rates"].update(xp=77, tempo=33)
        package = self.home.parent / (self.home.name + "_package")
        package.mkdir()
        self.addCleanup(lambda: [f.unlink() for f in package.iterdir()] and package.rmdir())
        for name in ("server_modes.json", "settings_words.json"):
            (package / name).write_bytes((paths.PACKAGE / name).read_bytes())
        (package / "world_recipes.json").write_text(json.dumps(book), encoding="utf-8")
        with patch.object(paths, "PACKAGE", package):
            new = world_recipes.describe(self.p, {"ok": True, "switches": modes.switches(self.p), "rates": modes.rates_now(self.p),
                                                  "livePresets": live_presets.describe(self.p, modes.switches(self.p))})
        self.assertEqual(new["scenarios"][0]["values"]["xp"], 77)
        self.assertEqual(new["current"], old["current"])
        self.assertEqual({p: p.read_bytes() for p in self.home.rglob("*") if p.is_file()}, before)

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
