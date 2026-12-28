# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настройки командного боя High Five и локальный прогноз окна."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes, tvt


class TeamBattle(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        custom = root / "server/game/config/Custom"
        custom.mkdir(parents=True)
        self.file = custom / "L2HubEvents.ini"
        self.backups = root / "backups"
        self.profile = {"id": "ct26_highfive"}
        self.enterContext(patch.object(modes.catalog, "server_dir", return_value=root / "server"))
        self.enterContext(patch.object(modes.servers, "part_process", return_value=None))
        self.enterContext(patch.object(modes.paths, "BACKUPS", self.backups))
        self.original = (
            "PvpEvents = True\nPvpMinLevel = 1\nPvpLevelGap = 3\nPvpRegistrationMinutes = 10\n"
            "PvpRewardMobs = 60\nPvpRewardWinnerFactor = 2\nPvpRewardScrolls = True\nPvpRewardMedals = 10\n"
            "TvTMinParticipants = 4\nTvTMaxParticipants = 24\nTvTReservedSlots = 0\nTvTFightMinutes = 7\n"
            "TvT = 0 */3 * * *\nDeathmatch = 0 19 * * *\nCtF = 15 20 * * *\n"
        )
        self.file.write_bytes((self.original + "TvTMaxLevel = 200\nTvTMinLive = 0\nTvTWinnerAdena = 100000\n"
                               + "".join(f"{k} =\n" for k, (_, _, parent) in tvt.FIELDS.items() if parent)).encode())
        (custom / "PhantomHunters.ini").write_bytes(b"HunterPvpEventMax = 13\n")

    def test_upgrade_is_optional(self):
        self.file.write_bytes(self.original.encode())
        self.assertIsNone(modes.calendar(self.profile)["tvt"])
        with self.assertRaises(ValueError):
            modes.set_calendar(self.profile, {"TvTMinLive": "1"})
        self.assertEqual(self.file.read_bytes(), self.original.encode())

    def test_backup_inherit_and_no_neighbour_changes(self):
        before = self.file.read_bytes()
        r = modes.calendar(self.profile)
        self.assertEqual(r["events"], [])
        self.assertEqual(r["tvt"]["hunters"]["HunterPvpEventMax"], "13")
        self.assertEqual(before, self.file.read_bytes())
        self.assertFalse(self.backups.exists())
        changes = {"TvTMinLive": "2", "TvTRewardScrolls": "False", "TvTRegistrationMinutes": "4",
                   "TvTHunterMax": "0", "TvTWinnerAdena": "0", "TvT": "45 19 * * mon,fri"}
        modes.set_calendar(self.profile, changes)
        self.assertTrue(any(f.read_bytes() == before for f in self.backups.rglob("L2HubEvents.ini")))
        after = modes.calendar(self.profile)
        for key, field in r["pvp"].items():
            self.assertEqual(after["pvp"][key]["value"], changes.get(key, field["value"]))
        modes.set_calendar(self.profile, {"TvTRewardScrolls": "", "TvTHunterMax": "", "TvTRegistrationMinutes": ""})
        for key in ("TvTRewardScrolls", "TvTHunterMax", "TvTRegistrationMinutes"):
            self.assertEqual(modes.calendar(self.profile)["pvp"][key]["value"], "")

    def test_shared_rules_keep_server_semantics(self):
        modes.set_calendar(self.profile, {"PvpRegistrationMinutes": "45", "PvpMinLevel": "0", "PvpRewardScrolls": "true"})
        modes.set_calendar(self.profile, {"TvTRegistrationMinutes": "", "TvTMinLevel": "", "TvTRewardScrolls": ""})
        pvp = modes.calendar(self.profile)["pvp"]
        for key, expected in (("PvpRegistrationMinutes", "45"), ("PvpMinLevel", "0"), ("PvpRewardScrolls", "True")):
            self.assertEqual(pvp[key]["value"], expected)
            self.assertEqual(pvp["TvT" + key[3:]]["value"], "")
        for key, value in (("PvpRegistrationMinutes", "abc"), ("PvpRewardScrolls", "yes"), ("TvTRegistrationMinutes", "45")):
            with self.assertRaisesRegex(ValueError, key):
                modes.set_calendar(self.profile, {key: value})
        modes.set_calendar(self.profile, {"TvTMaxLevel": "60"})
        with self.assertRaisesRegex(ValueError, "PvpMinLevel"):
            modes.set_calendar(self.profile, {"PvpMinLevel": "70"})
        modes.set_calendar(self.profile, {"TvTMinLevel": "50", "PvpMinLevel": "70"})

    def test_invalid_draft_is_atomic(self):
        before = self.file.read_bytes()
        for bad in ({"TvT": "70 25 * * *"}, {"TvT": "0 */0 * * *"}, {"TvTMinParticipants": "26"},
                    {"TvTMinLive": "25"}, {"TvTReservedSlots": "25"}, {"TvTWinnerAdena": "2147483648"},
                    {"TvTHunterMax": "-1"}, {"TvTMinLevel": "65", "TvTMaxLevel": "60"},
                    {"PvpMinLevel": "70", "TvTMaxLevel": "60"}, {"TvTRewardScrolls": "on"},
                    {"TvTFightMinutes": ""}, {"TvTRegistrationMinutes": "31"}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                modes.set_calendar(self.profile, {"TvTRewardMobs": "21", **bad})
            self.assertEqual(self.file.read_bytes(), before)
        self.assertFalse(self.backups.exists())

    def test_mobius_schedule_extensions(self):
        # SchedulingPattern Mobius: последний день месяца, сдвиги перед полем, шестое поле недель.
        for pattern in ("0 20 L * *", "~15:0 20 * * fri", "+5:30 21 * * *", "0 20 * * sat +2", "0 20 1,L * *|0 9 * * mon"):
            with self.subTest(pattern=pattern):
                modes.set_calendar(self.profile, {"TvT": pattern})
                self.assertEqual(modes.calendar(self.profile)["pvp"]["TvT"]["value"], pattern)
        before = self.file.read_bytes()
        for bad in ("0 20 * L *", "0 20 L", "~x:0 20 * * *", "0 20 * * sat 2", "0 20 * * sat +2 +3", "61 20 L * *"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                modes.set_calendar(self.profile, {"TvT": bad})
        self.assertEqual(self.file.read_bytes(), before)

    def test_empty_required_key_is_named(self):
        self.file.write_bytes(self.file.read_bytes().replace(b"TvTMaxParticipants = 24\n", b"TvTMaxParticipants =\n"))
        with self.assertRaisesRegex(ValueError, "^TvTMaxParticipants"):
            modes.set_calendar(self.profile, {"TvTMinParticipants": "6"})

    def test_busy_file_is_an_answer(self):
        from types import SimpleNamespace

        from l2hub.api import Api

        # Профиль подменён: на чистой папке данных High Five не установлен, и ответ «не установлена» пришёл бы раньше.
        with patch.object(modes.catalog, "profile", return_value=self.profile), \
                patch.object(modes, "set_calendar", side_effect=PermissionError("файл занят")) as save:
            self.assertEqual(Api.save_calendar(SimpleNamespace(), "ct26_highfive", {"TvTMinLive": "1"}),
                             {"ok": False, "error": "файл занят"})
        save.assert_called_once_with(self.profile, {"TvTMinLive": "1"})

    def test_snapshot_is_anonymous_and_excludes_busy(self):
        self.assertIsNone(tvt.snapshot({"time": 20, "hunters": [{"online": True, "level": 80}]}))
        s = tvt.snapshot({"time": 20, "hunters": [
            {"name": "A", "online": True, "pvpFree": True, "level": 72},
            {"online": True, "pvpFree": False, "level": 71}, {"online": False}]})
        self.assertEqual(s, {"at": 20, "levels": [72]})

    @unittest.skipUnless(shutil.which("node"), "Для расчёта прогноза нужен Node.js")
    def test_preview(self):
        js = Path(modes.__file__).parent / "ui/tvt.js"
        subprocess.run(["node", "-"], input=js.read_bytes() + b"""
const assert = require('node:assert/strict');
const rules = {min:8, max:8, gap:3, floor:1, ceiling:85, reserve:2, cap:12, required:1, hunters:true};
const party = {people:1, lowest:80, highest:80, manual:17};
const a = tvtEstimate(rules, party);
assert.deepEqual([a.need, a.fill], [7,6]);
rules.reserve = 1;
assert.equal(tvtEstimate(rules, party).fill, 7);
assert.equal(tvtEstimate({...rules,cap:0}, party).fill, 0);
assert.equal(tvtEstimate({...rules,hunters:false}, party).fill, 0);
assert.equal(tvtEstimate(rules, {...party,people:2}).need, 6);
const snap = {at:1000, levels:[75,77,79,81,84]};
assert.equal(tvtEstimate(rules, party, snap, 1200).available, 3);
assert.equal(tvtEstimate(rules, party, snap, 61000).available, 17);
assert.equal(tvtEstimate(rules, {...party,people:2,highest:83}, snap, 1200).available, 1);
const periodic = tvtPlan("0 */3 * * *");
assert.equal(periodic.time, "");
assert.equal(periodic.days, "");
assert.ok(periodic.note.includes("3"));
assert.equal(tvtPlan("30 9,21 * * *").time, "");
assert.deepEqual(tvtPlan("5 9 * * 1,5"), {time:"09:05", days:"1,5", note:""});
assert.equal(tvtPlan("0 20 * * *").days, "*");
const start = new Date(2026,11,17,23,55);
assert.equal(+tvtNext("0 */3 * * *",start), +new Date(2026,11,18,0,0));
assert.equal(+tvtNext("45 19 * * mon,fri",start), +new Date(2026,11,18,19,45));
assert.equal(tvtNext("61 25 * * *",start), null);
""", check=True, timeout=10)
