"""Конструктор мира на копии из трёх файлов. Игра, база и профили пользователя не нужны."""

import json
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

from l2hub import backups, catalog, configs, paths, population, servers, space, world_changes, world_recipes
from l2hub.api import Api


class WorldChangesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        home = Path(tmp.name)
        self.cid = "isolated_h5"
        self.p = {"id": self.cid, "type": "mobius", "chronicle": "ct26_highfive", "server": "test/server"}
        self.server = home / self.p["server"]
        self.cfg = self.server / "game/config"
        self.cfg.mkdir(parents=True)
        self.rates = self.cfg / "Rates.ini"
        self.rates.write_bytes(b"\xef\xbb\xbf# keep\r\nRateXp = 2\r\nRateQuestRewardXP = 2.0\r\n"
                               b"DropAmountMultiplierByItemId = 10,3;\\\r\n    57,1;99,2\r\nRateQuestRewardAdena = 1\r\n")
        self.player = self.cfg / "Player.ini"
        self.player.write_bytes(b"AutoLoot=False\nAutoLearnSkills=True")
        self.xml = self.cfg / "ClassMaster.xml"
        self.xml.write_bytes(b'<classMaster classChangeEnabled="false" spawnClassMasters="false" showPopupWindow="false">'
                             b'<classChangeOption name="My price"/></classMaster>')
        for mock in (patch.object(paths, "HOME", home), patch.object(paths, "DATA", home / "data"),
                     patch.object(paths, "BACKUPS", home / "data/backups"),
                     patch.object(catalog, "profile", return_value=self.p),
                     patch.object(servers, "part_process", return_value=None),
                     patch.object(population, "state", return_value={"packs": [], "available": False})):
            mock.start()
            self.addCleanup(mock.stop)
        self.api = Api()
        self.before = self.files()
        self.initial = self.state()
        self.target = dict(self.initial["current"], xp=5, adena=2.25, AutoLoot=True, classmaster=True)
        self.root = paths.BACKUPS / "config" / self.cid / "world"

    def files(self):
        return {p.relative_to(self.server): p.read_bytes() for p in self.server.rglob("*") if p.is_file()}

    def state(self):
        return self.api.server_modes(self.cid)["worldBuilder"]

    def prepare(self, action="apply", target=None):
        d = self.state()
        return self.api.preview_world_changes(self.cid, d.get("revision"), action, self.target if target is None else target)

    def confirm(self, preview):
        self.assertTrue(preview["ok"], preview)
        return self.api.confirm_world_changes(self.cid, preview["token"])

    def apply(self):
        res = self.confirm(self.prepare())
        self.assertTrue(res["ok"], res)
        return Path(res["backup"])

    def test_complete_roundtrip(self):
        plan = self.prepare()
        self.assertEqual(len(plan["changes"]), 4)
        self.assertEqual(len(plan["files"]), 3)
        self.assertEqual(self.before, self.files())
        self.assertFalse(paths.BACKUPS.exists())
        res = self.confirm(plan)
        self.assertTrue(res["ok"], res)
        folder = Path(res["backup"])
        for rel, raw in self.before.items():
            self.assertEqual((folder / rel).read_bytes(), raw)
        self.assertEqual(self.state()["current"], self.target)
        self.assertIn(b"57,2.25;10,3;99,2", self.rates.read_bytes())
        self.assertIn(b"RateQuestRewardXP = 5\r\n", self.rates.read_bytes())
        self.assertTrue(self.rates.read_bytes().startswith(configs.BOM))
        self.assertIn(b"My price", self.xml.read_bytes())
        self.api = Api()  # Повторное открытие окна.
        undo = self.prepare("restore")
        self.assertTrue(self.confirm(undo)["ok"])
        self.assertEqual(self.files(), self.before)
        self.assertNotIn("rollback", self.state())
        self.assertFalse(self.confirm(undo)["ok"])
        self.assertFalse(self.prepare("restore")["ok"])

    def test_reject_invalid_input_or_empty(self):
        for changes in ({"xp": True}, {"xp": "2"}, {"adena": 1.001}, {"AutoLoot": 1}, {"xp": -3},
                        {"xp": float("nan")}, {"xp": 1001}, {"xp": float("inf")}, {"file": "Database.ini"},
                        {"tickbudget": True}, {"sp": 5}):
            self.assertFalse(self.prepare(target={**self.target, **changes})["ok"], changes)
        for values in ({}, [], self.initial["current"]):
            self.assertFalse(self.prepare(target=values)["ok"])
        self.assertFalse(paths.BACKUPS.exists())

    def test_reject_stale_and_running(self):
        plan = self.prepare()
        self.assertFalse(self.api.confirm_world_changes("elsewhere", plan["token"])["ok"])
        self.assertFalse(self.api.confirm_world_changes(self.cid, "bad")["ok"])
        self.player.write_bytes(self.player.read_bytes() + b"\n# external")
        self.assertFalse(self.confirm(plan)["ok"])
        self.assertFalse(self.api.preview_world_changes(self.cid, self.initial["revision"], "apply", self.target)["ok"])
        plan = self.prepare()
        with patch.object(servers, "part_process", return_value=object()):
            self.assertFalse(self.confirm(plan)["ok"])
            self.assertFalse(self.prepare()["ok"])
        self.assertTrue(self.player.read_bytes().endswith(b"external"))
        self.assertFalse(paths.BACKUPS.exists())

    def test_double_confirmation(self):
        plan = self.prepare()
        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(self.confirm, [plan, plan]))
        self.assertEqual(sum(r["ok"] for r in results), 1)
        self.assertEqual(len(list(self.root.glob("*/game"))), 1)

    def test_backup_failure(self):
        plan = self.prepare()
        with patch.object(world_changes.os, "fsync", side_effect=OSError("full")):
            self.assertFalse(self.confirm(plan)["ok"])
        self.assertEqual(self.files(), self.before)
        self.assertNotIn("rollback", self.state())

    def interrupt(self, exception, fail_recovery=False):
        real = configs._replace_config
        writes = []
        def fail(path, content, **kw):
            if self.server in path.parents:
                writes.append(path)
                if len(writes) == 2 or (len(writes) > 2 and fail_recovery):
                    raise exception
            real(path, content, **kw)
        with patch.object(configs, "_replace_config", side_effect=fail):
            return self.confirm(self.prepare())

    def test_error_on_second_file(self):
        result = self.interrupt(OSError("busy"))
        self.assertFalse(result["ok"])
        self.assertIn("восстановлены", result["error"])
        self.assertEqual(self.files(), self.before)
        self.assertNotIn("rollback", self.state())

    def test_recovery_after_process_exit(self):
        with self.assertRaises(SystemExit):
            self.interrupt(SystemExit())
        self.api = Api()
        self.assertTrue(self.state()["rollback"]["pending"])
        self.assertFalse(self.prepare()["ok"])
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.files(), self.before)

    def test_recovery_after_failed_compensation(self):
        self.assertFalse(self.interrupt(OSError("busy"), True)["ok"])
        self.assertTrue(self.state()["rollback"]["pending"])
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.files(), self.before)

    def test_external_edit_or_damaged_backup(self):
        backup = self.apply()
        undo = self.prepare("restore")
        data = self.player.read_bytes()
        self.player.write_bytes(data + b"\n# manual")
        now = self.files()
        self.assertFalse(self.confirm(undo)["ok"])
        self.assertFalse(self.prepare("restore")["ok"])
        self.assertEqual(now, self.files())
        self.player.write_bytes(data)
        undo = self.prepare("restore")
        (backup / self.player.relative_to(self.server)).write_bytes(b"oops")
        self.assertFalse(self.confirm(undo)["ok"])
        self.assertEqual(self.state()["current"], self.target)

    def test_journal_cannot_supply_another_path(self):
        self.apply()
        path = self.root / "last.json"
        journal = json.loads(path.read_bytes())
        journal["files"]["../../outside"] = {}
        path.write_text(json.dumps(journal), "utf8")
        self.assertFalse(self.prepare("restore")["ok"])
        path.write_text("{", "utf8")
        self.assertIn("rollbackError", self.state())
        self.assertNotIn("blocked", self.state())
        self.assertFalse(self.prepare("restore")["ok"])
        self.assertEqual(self.state()["current"], self.target)
        self.target = self.initial["current"]
        self.apply()
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])

    def test_previous_rollback_survives_failed_apply(self):
        self.apply()
        previous = self.state()["rollback"]["id"]
        self.target = self.initial["current"]
        self.assertFalse(self.interrupt(OSError("busy"))["ok"])
        self.assertEqual(self.state()["rollback"]["id"], previous)
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.files(), self.before)

    def test_concurrent_external_edit_during_write(self):
        real = configs._replace_config
        def clash(path, content, **kw):
            real(path, content, **kw)
            if path == self.rates and content != self.before[path.relative_to(self.server)]:
                self.player.write_bytes(b"AutoLoot=False\n# newer")
        with patch.object(configs, "_replace_config", side_effect=clash):
            result = self.confirm(self.prepare())
        self.assertFalse(result["ok"])
        self.assertEqual(self.rates.read_bytes(), self.before[self.rates.relative_to(self.server)])
        self.assertTrue(self.player.read_bytes().endswith(b"newer"))
        self.assertTrue(self.state()["rollback"]["pending"])
        self.assertFalse(self.prepare("restore")["ok"])
        before = self.files()
        self.assertIn("changed", self.state()["rollback"]["states"].values())
        self.assertIn("Player.ini", self.state()["rollbackError"])
        self.assertTrue(self.confirm(self.prepare("forget"))["ok"])
        self.assertEqual(self.files(), before)
        self.assertIsNone(world_changes.start_blocker(self.p))
        self.assertFalse(self.prepare("forget")["ok"])
        self.assertFalse(self.prepare("restore")["ok"])
        self.target = dict(self.state()["current"], xp=8)
        self.apply()

    def test_mixed_line_endings_and_duplicate_key(self):
        raw = b"AutoLoot=False\nAutoLearnSkills=True\r\n# tail\n"
        self.player.write_bytes(raw)
        self.apply()
        self.assertEqual(self.player.read_bytes(), raw.replace(b"False", b"True"))
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.player.read_bytes(), raw)
        self.player.write_bytes(raw + b"AutoLoot=True\n")
        self.assertFalse(self.prepare()["ok"])

    def test_interrupted_undo_can_continue(self):
        self.apply()
        undo = self.prepare("restore")
        real = configs._replace_config
        def locked(path, content, **kw):
            if path == self.player:
                raise OSError("busy")
            real(path, content, **kw)
        with patch.object(configs, "_replace_config", side_effect=locked):
            self.assertFalse(self.confirm(undo)["ok"])
        self.api = Api()
        self.assertTrue(self.state()["rollback"]["pending"])
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.before, self.files())

    def test_cp1251_comment_and_failed_description(self):
        self.rates.write_bytes(self.rates.read_bytes() + "# привет".encode("cp1251"))
        self.assertEqual(self.state()["current"]["adena"], 1)
        raw = self.rates.read_bytes()
        self.apply()
        self.assertTrue(self.rates.read_bytes().endswith("# привет".encode("cp1251")))
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.rates.read_bytes(), raw)
        for exc in (PermissionError("busy"), ValueError("bad")):
            with patch.object(world_recipes, "describe", side_effect=exc):
                state = self.api.server_modes(self.cid)
                self.assertTrue(state["ok"])
                self.assertTrue(state["switches"])
                self.assertNotIn("worldBuilder", state)

    def test_unicode_line_separator_in_comment(self):
        raw = "# keep\u2028AutoLoot=True\u2029\u0085\nAutoLoot=False\r\nAutoLearnSkills=True".encode()
        self.player.write_bytes(raw)
        plan = configs.plan_edits(self.server, [{"part": "game", "file": "Player.ini",
                                               "key": "AutoLoot", "value": "True"}])
        self.assertEqual(plan[self.player], (raw, raw.replace(b"False", b"True")))

    def test_missing_backup_and_external_change_explained(self):
        backup = self.apply()
        now = self.player.read_bytes()
        self.player.write_bytes(now + b"\n#edit")
        self.assertIn("Player.ini", self.state()["rollbackError"])
        self.player.write_bytes(now)
        copy = backup / self.player.relative_to(self.server)
        copy.rename(copy.with_suffix(".saved"))
        d = self.state()
        self.assertIn("Player.ini", d["rollbackError"])
        self.assertNotIn("Errno", d["rollbackError"])
        self.assertEqual(d["backupPath"], str(backup))
        self.assertFalse(self.prepare("restore")["ok"])
        self.target = self.initial["current"]
        self.apply()

    def test_foreign_server(self):
        self.apply()
        path = self.root / "last.json"
        j = json.loads(path.read_bytes())
        j.update(server="a" * 64, phase="pending")
        path.write_text(json.dumps(j), "utf8")
        d = self.state()
        self.assertIn("другой папке", d["rollbackError"])
        self.assertEqual(d["journalPath"], str(path))
        self.assertNotIn("blocked", d)
        self.assertIsNone(world_changes.start_blocker(self.p))
        self.assertFalse(self.prepare("restore")["ok"])
        self.assertFalse(self.prepare("forget")["ok"])
        self.target = self.initial["current"]
        self.apply()

    def test_interrupted_apply_preserves_previous_point(self):
        self.apply()
        old = self.state()["rollback"]["id"]
        self.target = self.initial["current"]
        with self.assertRaises(SystemExit):
            self.interrupt(SystemExit())
        self.api = Api()
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.state()["rollback"]["id"], old)
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.files(), self.before)

    def test_forget_before_first_write_preserves_previous_rollback(self):
        previous = self.apply()
        after_first = self.files()
        self.target = self.initial["current"]
        with patch.object(world_changes, "_write", side_effect=SystemExit), self.assertRaises(SystemExit):
            self.confirm(self.prepare())
        self.api = Api()
        self.assertTrue(self.state()["rollback"]["pending"])
        with patch.object(world_changes, "_write", side_effect=AssertionError):
            self.assertTrue(self.confirm(self.prepare("forget"))["ok"])
        self.assertEqual(self.files(), after_first)
        d = self.state()
        self.assertEqual(d["rollback"]["id"], previous.name)
        self.assertFalse(d["rollback"]["pending"])
        self.assertEqual(d["backupRoot"], str(self.root))
        self.assertTrue(self.confirm(self.prepare("restore"))["ok"])
        self.assertEqual(self.files(), self.before)

    def test_forget_does_not_offer_incompatible_previous_rollback(self):
        self.apply()
        self.target = self.initial["current"]
        with self.assertRaises(SystemExit):
            self.interrupt(SystemExit())
        mixed = self.files()
        self.assertTrue(self.confirm(self.prepare("forget"))["ok"])
        self.assertEqual(self.files(), mixed)
        self.assertNotIn("rollback", self.state())
        self.assertEqual(self.state()["backupRoot"], str(self.root))
        self.assertEqual(json.loads((self.root / "last.json").read_bytes())["phase"], "forgotten")

    def test_missing_server_in_profile_does_not_break_start_check(self):
        self.apply()
        self.assertIsNone(world_changes.start_blocker({k: v for k, v in self.p.items() if k != "server"}))

    def test_pending_protects_game_and_backup(self):
        with self.assertRaises(SystemExit):
            self.interrupt(SystemExit())
        d = self.state()
        other = self.root.parent / "ordinary"
        other.mkdir()
        with patch.object(self.api, "running", return_value=None), patch("l2hub.api.threading.Thread") as thread:
            for action in ("start", "restart"):
                self.assertIn("Конструктор", self.api._start_job(self.cid, action, [])["error"])
            thread.assert_not_called()
        with self.assertRaisesRegex(RuntimeError, "Конструктор"):
            servers.start_part(self.p, "game")
        with patch.object(space, "check"), patch.object(space, "blocker", return_value=None), \
                patch.object(backups, "to_recycle_bin") as recycle:
            space.trash(self.p, "configs", out=lambda s: None)
            recycle.assert_called_once_with(other)
            self.assertIn("папка world сохранена", backups.last_log(self.p))
        self.assertTrue(Path(d["backupPath"]).is_dir())
        plan = self.prepare("forget")
        self.player.write_bytes(self.player.read_bytes() + b"\n#later")
        self.assertFalse(self.confirm(plan)["ok"])
        self.assertTrue(self.confirm(self.prepare("forget"))["ok"])
        self.assertTrue(Path(d["backupPath"]).is_dir())

    def test_second_check_before_apply_and_rollback(self):
        for action in ("apply", "restore"):
            if action == "restore":
                self.apply()
            plan = self.prepare(action)
            before = self.files()
            with patch.object(servers, "part_process", side_effect=[None, object()]):
                self.assertIn("останови", self.confirm(plan)["error"])
            self.assertEqual(before, self.files())
            self.assertIsNone(world_changes.start_blocker(self.p))

    def test_job_blocks_confirmation_and_invalidates_plan(self):
        plan = self.prepare()
        with patch.object(self.api, "_job") as job:
            job.done = False
            self.assertIn("операции", self.confirm(plan)["error"])
        self.assertFalse(self.confirm(plan)["ok"])
        plan = self.prepare()
        with patch.object(self.api, "running", return_value=None), patch("l2hub.api.threading.Thread"):
            self.assertTrue(self.api._start_job(self.cid, "start", [])["ok"])
        self.api._job = None
        self.assertFalse(self.confirm(plan)["ok"])
        self.assertEqual(self.files(), self.before)
