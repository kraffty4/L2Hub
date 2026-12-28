# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка сведённых починок аудита 2026-12-27: сорванный вайп, порядок отказа при запуске, отметка недолитой базы, сброс новичка нового поколения,
роспуск кланов с владением, вард в остальных телепортах."""
import json
import re
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, backups, builder, paths, wipe, world_changes, worlds

ROOT = Path(__file__).resolve().parents[2]
PHANTOM = "java/org/l2jmobius/gameserver/managers/phantom"
WORLD = {"id": "ct26_highfive", "type": "mobius", "database": "world"}


def java(name, part="core", folder=PHANTOM):
    return (ROOT / "phantoms" / part / folder / f"{name}.java").read_text(encoding="utf-8")


class TornWipe(unittest.TestCase):
    """Вайп оборвался, пока уносил файлы: база прежняя, вернуть надо только их."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        self.log = []
        for p in (patch.object(paths, "HOME", self.home), patch.object(paths, "BACKUPS", self.home / "data/backups"), patch.object(wipe, "check", lambda p: None),
                  patch.object(wipe, "blocker", lambda p: None), patch.object(backups, "_log", lambda p, text: self.log.append(text)),
                  patch.object(backups, "_with_mariadb", side_effect=AssertionError("база не нужна"))):
            p.start()
            self.addCleanup(p.stop)
        self.files = ["servers/x/L2HubChronicle.json", "servers/x/L2HubMarket.json"]
        for f in self.files:
            (self.home / f).parent.mkdir(parents=True, exist_ok=True)
            (self.home / f).write_text(f, encoding="utf-8")
        self.items = wipe._describe([self.home / f for f in self.files])
        self.folder = wipe.wipe_root(WORLD) / "2026-12-27_03-00-00"
        wipe._write_manifest(self.folder, {"kind": "wipe", "id": WORLD["id"], "stamp": self.folder.name, "state": "wiping", "guard": True, "backup": "b.sql.gz", "files": self.items, "before": {}})

    def state(self):
        return json.loads((self.folder / "manifest.json").read_text(encoding="utf-8"))

    def test_half_carried_files_come_back(self):
        wipe._stash(self.items[:1], self.folder, [])
        self.assertIn("прервался", wipe.start_blocker(WORLD))
        self.assertIn("База не тронется", "\n".join(wipe.undo_plan(WORLD, None)))
        r = wipe.undo(WORLD, None, WORLD["id"], out=lambda *_: None)
        self.assertEqual((r["safety"], r["files"]), (None, 1))
        self.assertEqual([(self.home / f).read_text(encoding="utf-8") for f in self.files], self.files)
        self.assertEqual(self.state()["state"], "failed")
        self.assertIsNone(wipe.start_blocker(WORLD))

    def test_newer_file_is_kept_aside(self):
        wipe._stash(self.items[:1], self.folder, [])
        (self.home / self.files[0]).write_text("новое", encoding="utf-8")
        wipe.undo(WORLD, None, WORLD["id"], out=lambda *_: None)
        self.assertEqual((self.home / self.files[0]).read_text(encoding="utf-8"), self.files[0])
        self.assertEqual((self.folder / "replaced" / self.files[0]).read_text(encoding="utf-8"), "новое")

    def test_carried_whole_goes_the_usual_way(self):
        """Унесены все файлы: база могла смениться, одним возвратом файлов не обойтись. Пропавший файл — тоже отказ."""
        wipe._stash(self.items, self.folder, [])
        self.assertFalse(wipe._half_stashed(WORLD, self.state()))
        (self.folder / "files" / self.files[0]).unlink()
        self.assertFalse(wipe._half_stashed(WORLD, self.state()))
        with self.assertRaisesRegex(RuntimeError, "Нет бэкапа"):
            wipe.undo(WORLD, None, WORLD["id"], out=lambda *_: None)

    def test_new_world_lets_the_server_start(self):
        wipe.release_guards(WORLD)
        self.assertIsNone(wipe.start_blocker(WORLD))
        self.assertEqual(self.state()["state"], "wiping")

    def test_refusal_leaves_no_record(self):
        code = Path(wipe.__file__).read_text(encoding="utf-8")
        body = code[code.index("def _wipe("):code.index("# ---------- Откат")]
        self.assertLess(body.index("blocker(p)"), body.index("_write_manifest("))
        self.assertEqual(body.count("blocker(p)"), 1)


class Start(unittest.TestCase):
    def test_refused_before_the_first_step(self):
        """Иначе мозги уже подняты и сами не дают откатить вайп."""
        a, steps = api.Api.__new__(api.Api), []
        with patch.object(api.threading, "Lock"), patch.object(api.Api, "running", lambda s: None), patch.object(api.catalog, "profile", lambda c: WORLD), \
                patch.object(world_changes, "start_blocker", lambda p: None), patch.object(worlds, "start_blocker", lambda p: None), patch.object(wipe, "start_blocker", lambda p: "Вайп прервался"):
            a._lock, a._job = __import__("threading").Lock(), None
            for action in ("start", "restart"):
                self.assertEqual(a._start_job(WORLD["id"], action, [("x", lambda: steps.append(1))]), {"ok": False, "error": "Вайп прервался"})
        self.assertEqual(steps, [])
        self.assertIsNone(a._job)


class Filling(unittest.TestCase):
    """Отметка недолитой базы вернулась вместе с живым миром."""

    def alive(self, tables, people):
        done = []
        with tempfile.TemporaryDirectory() as tmp:
            sql = Path(tmp) / "a.sql"
            sql.write_text("CREATE TABLE IF NOT EXISTS `characters` (a INT);\nCREATE TABLE `items` (a INT);", encoding="utf-8")
            with patch.object(builder, "_query", lambda q: tables if "information_schema" in q else people), patch.object(builder, "_filled", done.append):
                return builder._alive("world", [sql], lambda *_: None), done

    def test_living_world_is_kept(self):
        self.assertEqual(self.alive(["characters", "items", builder.FILLING], ["1"]), (True, ["world"]))

    def test_empty_base_is_filled_again(self):
        self.assertEqual(self.alive(["characters", builder.FILLING], []), (False, []))
        self.assertEqual(self.alive([builder.FILLING], []), (False, []))

    def test_missing_tables_are_named(self):
        with self.assertRaisesRegex(RuntimeError, "Не хватает таблиц: items"):
            self.alive(["characters", builder.FILLING], ["1"])


class Pawns(unittest.TestCase):
    def test_newcomer_keeps_the_place(self):
        code = java("PhantomLifecycle")
        self.assertIn("life.newcomer() && life.active() ? PhantomLifecycleModel.create(name, 1, ", code)
        reset = code[code.index("synchronized void onReset("):code.index("private static Life reborn(")]
        self.assertEqual(reset.count("names == null ? null : reborn(") + reset.count("SHADOW_DAY.equals(name) ? null : reborn("), 2)
        self.assertLess(reset.index("variables.set(variable"), reset.index("PhantomGlobals.save("))

    def test_clan_with_a_castle_stays(self):
        code = java("PhantomHunterClans")
        reset = code[code.index("synchronized int reset("):]
        self.assertLess(reset.index("PhantomClanFate.holds(clan)"), reset.index("dissolve(clan"))

    def test_ward_stays_on_the_field(self):
        """Телепорт по кнопке и команде вард не выносит — ни с одной страницы."""
        for name in ("PhantomRaidCommand", "PhantomKamalokaCommand", "PhantomRiftCommand", "PhantomHunterUi"):
            self.assertEqual(java(name).count("PhantomCompat.holdsFlag(player)"), 1, name)
        world = PHANTOM.replace("phantom", "world")
        held = java("WorldDaily", folder=world)
        self.assertRegex(held, r"boolean held\(Player player\)\s*\{\s*return [^;]*PhantomCompat\.holdsFlag\(player\)")
        self.assertRegex(java("X10World", "ct26_highfive", world), r"String teleportError\(Player player\)\s*\{\s*if \([^{]*PhantomCompat\.holdsFlag\(player\)")
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            self.assertEqual(len(re.findall(r"public static boolean holdsFlag\(Player player\)", java("PhantomCompat", cid))), 1, cid)


if __name__ == "__main__":
    unittest.main()
