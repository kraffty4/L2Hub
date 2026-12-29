# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Обычная погоня на трёх хрониках. Отдельно проверяем уже настроенные миры и видимость в окне."""

import os
import re
import shutil
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import builder, configs, modes, paths

ROOT = Path(__file__).resolve().parents[2]
OLD = ("ct26_highfive", "interlude", "epilogue")
LATER = ("classic_tales", "ess_crow")
NPC = "game/config/NPC.ini"
SWITCH = "AggroDistanceCheckEnabled"
RANGE = "AggroDistanceCheckRange"
STOCK = (f"{SWITCH} = False\r\n{RANGE} = 2000\r\n"
         "AggroDistanceCheckRaids = False\r\nAggroDistanceCheckInstances = False\r\n"
         "AggroDistanceCheckRestoreLife = True\r\nMaxDriftRange = 300\r\nShowNpcLevel = False\r\n").encode()
CURRENT = STOCK.replace(b"Enabled = False", b"Enabled = True").replace(b"Range = 2000", b"Range = 3000")


class ChaseSettings(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.archive = self.root / "config.zip"
        with zipfile.ZipFile(self.archive, "w") as z:
            z.writestr(NPC, STOCK)
            z.writestr("game/config/Other.ini", b"Local = False\n")

    def test_default_only_on_three_chronicles(self):
        for cid in (*OLD, *LATER):
            with self.subTest(cid=cid):
                self.assertEqual(builder.chronicle_configs(cid, {NPC: STOCK})[NPC], CURRENT if cid in OLD else STOCK)

    def test_deploy_preserves_player_settings_and_disabling_later(self):
        changed = STOCK.replace(b"Level = False", b"Level = True")
        for cid in OLD:
            for label, prev, cur, new in (
                ("stock", STOCK, STOCK, CURRENT),
                ("another setting", STOCK, changed, CURRENT.replace(b"Level = False", b"Level = True")),
                ("player limit", STOCK, changed.replace(b"2000", b"1234"),
                 changed.replace(b"2000", b"1234").replace(b"Enabled = False", b"Enabled = True")),
                ("already on", STOCK, changed.replace(b"Enabled = False", b"Enabled = True"),
                 CURRENT.replace(b"Level = False", b"Level = True")),
                ("disabled after update", CURRENT, STOCK, STOCK),
            ):
                with self.subTest(cid=cid, case=label), patch.object(paths, "SERVERS", self.root / cid / label), \
                        patch.object(paths, "BACKUPS", self.root / "backups"), patch.object(builder, "_mode_values", return_value={}):
                    world = paths.SERVERS / "variant"
                    srv = world / "server"
                    f = srv / NPC
                    f.parent.mkdir(parents=True)
                    f.write_bytes(cur)
                    f.with_name("Other.ini").write_bytes(b"Local = True\n")
                    base = world / ".config_base" / NPC
                    base.parent.mkdir(parents=True)
                    base.write_bytes(prev)
                    for _ in range(2):
                        builder.deploy_configs(cid, self.archive, srv, [], out=lambda _: None, world="variant")
                        self.assertEqual(f.read_bytes(), new)
                        self.assertEqual(base.read_bytes(), CURRENT)
                        self.assertEqual(f.with_name("Other.ini").read_bytes(), b"Local = True\n")

    def test_pages_and_switch_include_variant_but_not_classic(self):
        for cid in (*OLD, *LATER):
            with self.subTest(cid=cid):
                profile = {"id": "variant", "chronicle": cid, "type": "mobius"}
                pages = modes.pages(profile)
                rows = [(p["id"], sub) for p in pages for sub in p["subs"] if "mobchase" in sub.get("ids", ())]
                for raw in (CURRENT, STOCK):
                    with patch.object(modes, "_read", side_effect=lambda p, file, key, *a: configs.ini_values(raw).get(key) if file == "NPC.ini" else None):
                        switches = {s["id"]: s for s in modes.switches(profile)}
                        item = switches["mobchase"]
                        if cid in LATER:
                            self.assertFalse(item["available"])
                            self.assertFalse(rows)
                            with self.assertRaises(ValueError):
                                modes.set_switch(profile, "mobchase", True)
                            continue
                        self.assertTrue(item["available"])
                        self.assertEqual(item["value"], raw == CURRENT)
                        self.assertEqual([p for p, _ in rows], ["bosses"])
                        sub = rows[0][1]
                        self.assertEqual((sub["file"], sub["keys"][0][0]), ("NPC.ini", RANGE))
                        rule, = modes.requirements(profile, switches)["NPC.ini:" + RANGE]
                        self.assertEqual((rule["id"], rule["met"]), ("mobchase", raw == CURRENT))
                        self.assertFalse(item["bulk"])
                        for mode in modes.table()["modes"]:
                            self.assertNotIn("mobchase", modes._mode_switches(profile, mode))
                        with patch.object(modes, "_save") as save:
                            modes.set_switch(profile, "mobchase", False)
                            edit, = save.call_args.args[1]
                            self.assertEqual((edit["file"], edit["key"], edit["value"]), ("NPC.ini", SWITCH, "False"))

    def test_only_positive_integer_range(self):
        file = self.root / NPC
        file.parent.mkdir(parents=True)
        file.write_bytes(CURRENT)

        def plan(value):
            return configs.plan_edits(self.root, [{"file": "NPC.ini", "part": "game", "key": RANGE, "value": value}])

        for bad in ("0", "-50", "1.1", "NaN", "2147483648", "one"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                plan(bad)
        self.assertEqual(plan(" 2450 ")[file][1], CURRENT.replace(b"3000", b"2450"))


class MobChaseTests(unittest.TestCase):
    def test_hooks(self):
        for cid in OLD:
            with self.subTest(cid=cid):
                data = (ROOT / "patches" / cid / "0806-monster-chase.patch").read_text(encoding="utf8")
                added = "\n".join(line[1:] for line in data.splitlines() if line.startswith("+") and not line.startswith("+++"))
                for part in ("getMobChase().born(newlocx, newlocy, newlocz)", "chase.outside(npc, spawn.getChaseRange())",
                             "spawn.getNpcSpawnTemplateId() > 0", "MobChase.field(", "minion.getMobChase().leave(",
                             "!npc.isRaid() && !npc.isInInstance()", "getMobChase().tick(", "player.isAutoPlaying()",
                             "isPhantom(player)", "!returning(leaderTarget)", "returning(creature) || !creature.isTargetable()"):
                    self.assertIn(part, added)
                self.assertEqual(added.count("if (_mobChase.returning())"), 2)
                for part in ("PhantomPilot.active(player)", "PhantomAlts.isDriven(player)"):
                    self.assertEqual(part in added, cid == "ct26_highfive")
        for cid in LATER:
            self.assertFalse((ROOT / "patches" / cid / "0806-monster-chase.patch").exists())

    def test_return_to_birthplace(self):
        jdk = Path(os.environ.get("JAVA_HOME") or ROOT / "runtime/jdk-27") / "bin"
        javac = shutil.which("javac", path=str(jdk)) or shutil.which("javac")
        if not javac:
            self.skipTest("нет JDK")
        java = Path(javac).with_name("java" + Path(javac).suffix)
        src = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/world/MobChase.java"
        with tempfile.TemporaryDirectory() as tmp:
            # Убираются только импорты типов движка. Тело класса исполняется целиком.
            code = re.sub(r"^import org[.]l2jmobius[.].*;$", "", src.read_text(encoding="utf8"), flags=re.M)
            main = Path(tmp, src.name)
            main.write_text(code, encoding="utf8")
            tests = Path(__file__).with_name("MobChaseCases.java")
            subprocess.run([javac, "-proc:none", "-encoding", "UTF-8", "-d", tmp, main, tests], check=True, cwd=tmp)
            subprocess.run([java, "-cp", tmp, "org.l2jmobius.gameserver.managers.world.MobChaseCases"], check=True, cwd=tmp)
