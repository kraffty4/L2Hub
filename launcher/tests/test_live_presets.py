# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пресеты поведения — проверка на отдельной копии конфигурации модуля."""

import tempfile
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import catalog, live_presets, modes, paths, population, servers
from l2hub.api import Api


class LivePresetsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        self.backups = home / "backups"
        self.p = {"id": "ct26_highfive", "type": "mobius", "server": "servers/test/server"}
        self.api = Api()
        for mock in (patch.object(paths, "HOME", home), patch.object(paths, "BACKUPS", self.backups),
                     patch.object(catalog, "profile", return_value=self.p),
                     patch.object(servers, "part_process", return_value=None),
                     patch.object(population, "state", return_value={"packs": []}),
                     patch.object(self.api, "running", return_value=None)):
            mock.start()
            self.addCleanup(mock.stop)
        rel = "game/config/Custom/PhantomHunters.ini"
        self.ini = home / self.p["server"] / rel
        self.ini.parent.mkdir(parents=True)
        src = Path(__file__).resolve().parents[2] / "phantoms/core/dist" / rel
        text = src.read_text("utf-8-sig").replace("HunterClanWarMap = False", "HunterClanWarMap = True")
        self.original = (text + "\nTestOther = 113\n").replace("\n", "\r\n").encode("utf-8-sig")
        self.ini.write_bytes(self.original)

    def state(self):
        return self.api.server_modes(self.p["id"]).get("livePresets")

    def apply(self, name, before, keep):
        return self.api.apply_live_preset(self.p["id"], name, before, keep)

    def test_first_view_keeps_stock_file(self):
        stock = Path(__file__).resolve().parents[2] / "phantoms/core/dist/game/config/Custom" / self.ini.name
        raw = stock.read_bytes()
        self.ini.write_bytes(raw)
        data = self.state()
        self.assertIsNone(data["active"])
        self.assertFalse(any(data["current"].values()))
        self.assertEqual(self.ini.read_bytes(), raw)
        self.assertFalse(self.backups.exists())

    def test_preview(self):
        data = self.state()
        choices = [set(k for k, v in c["values"].items() if v) for c in data["choices"]]
        self.assertEqual([len(c) for c in choices], [4, 16, 32, 51])
        self.assertTrue(choices[0] < choices[1] < choices[2] < choices[3])
        self.assertEqual(choices[0], {"enchantstores", "clanrecruitreply", "raidadmission", "hardspots"})
        grouped = [k for _, items in data["groups"] for k in items]
        self.assertCountEqual(grouped, data["current"].keys())
        self.assertEqual(choices[-1], set(data["current"]))
        self.assertIn("guildtrial", data["requirements"])
        self.assertIn("learningtrust", data["requirements"])
        self.assertEqual(self.ini.read_bytes(), self.original)
        self.assertFalse(self.backups.exists())

    def test_keep_both_directions_one_backup(self):
        before = self.state()["current"]
        result = self.apply("verified", before, ["clanwarmap", "hardspots"])
        self.assertTrue(result["ok"], result)
        self.assertCountEqual(result["changed"], ["enchantstores", "clanrecruitreply", "raidadmission"])
        expected = self.original
        for key in (b"HunterEnchantBuyFromStores", b"HunterClanRecruitReply", b"HunterRaidAdmission"):
            expected = expected.replace(key + b" = False", key + b" = True")
        self.assertEqual(self.ini.read_bytes(), expected)
        self.assertEqual([x.read_bytes() for x in self.backups.rglob(self.ini.name)], [self.original])

    def undo(self):
        d = self.api.server_modes(self.p["id"])["worldBuilder"]
        plan = self.api.preview_world_changes(self.p["id"], d["revision"], "restore", {})
        return self.api.confirm_world_changes(self.p["id"], plan["token"]) if plan["ok"] else plan

    def test_undo_while_server_runs(self):
        with patch.object(servers, "part_process", return_value=object()):
            for name in ("verified", "world"):
                self.assertTrue(self.apply(name, self.state()["current"], [])["ok"])
            point = self.api.server_modes(self.p["id"])["worldBuilder"]["rollback"]
            self.assertEqual((point["source"], point["steps"], point["pending"]), ("live", 2, False))
            self.assertTrue(self.undo()["ok"])
            self.assertEqual(self.state()["active"], "verified")
            self.assertTrue(self.undo()["ok"])
        self.assertEqual(self.ini.read_bytes(), self.original)
        self.assertFalse(self.undo()["ok"])

    def test_every_function_lives_in_the_file_the_server_rereads(self):
        """Пресет применяют при запущенном мире: ключ из другого файла молча ждал бы перезапуска."""
        files = {s["id"]: s["file"] for s in modes.table()["switches"] if s["id"] in live_presets.ALL}
        self.assertEqual(files.keys(), set(live_presets.ALL))
        self.assertEqual(set(files.values()), {self.ini.name})

    def test_undo_keeps_later_manual_edit(self):
        self.assertTrue(self.apply("all", self.state()["current"], [])["ok"])
        edited = self.ini.read_bytes() + b"# mine\r\n"
        self.ini.write_bytes(edited)
        self.assertIn("PhantomHunters.ini", self.undo()["error"])
        self.assertEqual(self.ini.read_bytes(), edited)

    def test_builder_changes_still_need_stopped_server(self):
        d = self.api.server_modes(self.p["id"])["worldBuilder"]
        values = dict(d["current"], hardspots=not d["current"]["hardspots"])
        plan = self.api.preview_world_changes(self.p["id"], d["revision"], "apply", values)
        self.assertTrue(self.api.confirm_world_changes(self.p["id"], plan["token"])["ok"])
        self.assertTrue(self.apply("all", self.state()["current"], [])["ok"])
        with patch.object(servers, "part_process", return_value=object()):
            self.assertTrue(self.undo()["ok"])  # сверху пресет
            self.assertIn("останови", self.undo()["error"])  # под ним конструктор
        self.assertTrue(self.undo()["ok"])
        self.assertEqual(self.ini.read_bytes(), self.original)

    def test_every_dependency_inside_preset(self):
        """Условие из самого списка входит в тот же набор: пресет не включает функцию, которая без соседней не работает."""
        ids = set(self.state()["current"])
        requires = self.api.server_modes(self.p["id"])["requires"]
        for choice in self.state()["choices"]:
            on = {k for k, v in choice["values"].items() if v}
            for key in on:
                needs = {c["id"] for c in requires.get(key, ())} & ids
                self.assertLessEqual(needs, on, (choice["id"], key))

    def test_custom_choice(self):
        before = self.state()["current"]
        chosen = dict(before, hunterwallet=True, spotfloors=True, clanwarmap=False)
        result = self.api.apply_live_preset(self.p["id"], "custom", before, [], chosen)
        self.assertTrue(result["ok"], result)
        self.assertCountEqual(result["changed"], ["hunterwallet", "spotfloors", "clanwarmap"])
        self.assertEqual(self.state()["current"], chosen)
        self.assertIsNone(self.state()["active"])
        self.assertTrue(self.undo()["ok"])
        self.assertEqual(self.ini.read_bytes(), self.original)

    def test_custom_rejects_bad_choice(self):
        before = self.state()["current"]
        for name, values in (("custom", None), ("custom", {}), ("custom", dict(before, tickbudget=True)), ("custom", dict(before, hardspots=1)),
                             ("custom", {k: v for k, v in before.items() if k != "hardspots"}), ("all", before)):
            result = self.api.apply_live_preset(self.p["id"], name, before, [], values)
            self.assertFalse(result["ok"], (name, values))
            self.assertIn("Выбор функций", result["error"])
        self.assertEqual(self.ini.read_bytes(), self.original)
        self.assertFalse(self.backups.exists())

    def test_no_changes(self):
        before = self.state()["current"]
        self.assertEqual(self.apply("all", before, list(before))["changed"], [])
        self.assertFalse(self.backups.exists())

    def test_manual_overrides_and_stale_view(self):
        before = self.state()["current"]
        with patch.object(servers, "part_process", return_value=object()):
            self.assertTrue(self.apply("all", before, [])["gameRunning"])
        new = self.ini.read_bytes()
        self.assertIn(b"HunterLearning = False", new)
        self.assertTrue(all(self.state()["current"].values()))
        self.assertFalse(self.apply("verified", before, [])["ok"])
        self.assertEqual(self.ini.read_bytes(), new)

    def test_reject_unknown_or_malformed(self):
        before = self.state()["current"]
        for name, view, keep in [("bogus", before, []), ("market", before, ["HunterEnchant"]),
                                 ("all", dict(before, clanwarmap=1), []), ("world", before, "hardspots")]:
            self.assertFalse(self.apply(name, view, keep)["ok"])
        self.assertFalse(self.backups.exists())
        self.assertEqual(self.ini.read_bytes(), self.original)

    def test_older_variant(self):
        self.p.update(id="variant", chronicle="ct26_highfive")
        self.ini.write_bytes(self.original.replace(b"HunterPathStates =", b"OldKey ="))
        data = self.state()
        self.assertEqual(data["missing"], ["pathstates"])
        self.assertTrue(self.apply("all", data["current"], [])["ok"])
        self.assertNotIn(b"HunterPathStates =", self.ini.read_bytes())

    def test_duplicate_requests(self):
        before = self.state()["current"]
        start = Barrier(2, timeout=10)

        def submit():
            start.wait()
            return self.apply("all", before, [])

        with ThreadPoolExecutor(max_workers=2) as pool:
            jobs = [pool.submit(submit) for _ in range(2)]
            results = [job.result(timeout=15) for job in jobs]
        self.assertEqual(sum(r["ok"] for r in results), 1, results)
        self.assertIn("Настройки изменились", next(r["error"] for r in results if not r["ok"]))
        self.assertEqual([p.read_bytes() for p in self.backups.rglob(self.ini.name)], [self.original])
        self.assertTrue(all(self.state()["current"].values()))

    def test_disabled_dependencies(self):
        raw = self.original
        for key in (b"HunterEnchant", b"HunterParties", b"HunterClans", b"HunterClanWars"):
            raw = raw.replace(key + b" = True", key + b" = False")
        self.ini.write_bytes(raw)
        req = self.state()["requirements"]
        self.assertIn("HunterEnchant", req["enchantstock"])
        self.assertIn("HunterClans", req["clanrecruitreply"])
        for sid in ("clanwarmap", "clanwarsurrender"):
            self.assertCountEqual(req[sid], ["HunterClans", "HunterClanWars"])
        self.assertEqual(self.ini.read_bytes(), raw)

    def test_non_string_profile(self):
        for bad in ([], {}, None, 1, ""):
            res = self.api.apply_live_preset(bad, "world", {}, [])
            self.assertFalse(res["ok"])
            self.assertIn("хроника", res["error"])
        self.assertFalse(self.backups.exists())

    def test_performance_is_independent(self):
        self.assertIsNone(self.state()["active"])
        for value in (b"False", b"True"):
            self.ini.write_bytes(self.original.replace(b"HunterTickBudget = False", b"HunterTickBudget = " + value))
            for name in ("all", "world", "market", "verified"):
                data = self.state()
                self.assertEqual(set(data["performance"]), {"tickbudget", "farlife"})
                for choice in data["choices"]:
                    self.assertTrue(set(data["performance"]).isdisjoint(choice["values"]))
                result = self.apply(name, data["current"], [])
                self.assertTrue(result["ok"], result)
                self.assertEqual(self.state()["active"], name)
                self.assertIn(b"HunterTickBudget = " + value, self.ini.read_bytes())

    def test_missing_parent_uses_java_default(self):
        raw = self.original
        for key in ("HunterEnchant", "HunterRaids", "HunterClans", "HunterClanWars", "HunterParties",
                    "HunterLearning", "HunterProfessionQuests", "HunterProfessionQuestTiers"):
            raw = raw.replace((key + " =").encode(), b"# removed =")
        self.ini.write_bytes(raw)
        req = self.state()["requirements"]
        self.assertEqual(set(req), {"guildtrial", "herald", "learningtrust", "levelpacts", "leathercommand"})
        self.assertEqual(req["leathercommand"], ["HunterCraft"])
        # Договариваются на странице доски: без неё ключ ничего не даёт.
        self.assertEqual(req["levelpacts"], ["CommunityEnableRecent"])
        self.assertEqual(req["herald"], ["CommunityEnableGazette"])
        self.assertIn("HunterProfessionQuests", req["guildtrial"])
        self.assertIn("HunterLearning", req["learningtrust"])
        self.assertEqual(self.ini.read_bytes(), raw)

    def test_uninstalled_chronicle(self):
        with patch.object(catalog, "profile", side_effect=KeyError("Хроника lost не установлена")):
            result = self.api.apply_live_preset("lost", "all", {}, [])
        self.assertEqual(result, {"ok": False, "error": "Хроника lost не установлена"})

    def test_other_chronicles(self):
        before = self.state()["current"]
        for chronicle in ("ess_crow", "interlude"):
            self.p["id"] = chronicle
            self.assertIsNone(self.state())
            self.assertIn("нет пресетов", self.apply("world", before, [])["error"])
        self.assertEqual(self.ini.read_bytes(), self.original)
