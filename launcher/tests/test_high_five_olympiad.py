# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Олимпиада High Five в окне лаунчера. Все конфиги и их бэкапы временные."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, event_schedule, modes, paths


class HighFiveOlympiadCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.h5 = {"id": "h5_copy", "chronicle": "ct26_highfive", "server": "h5"}
        self.ess = {"id": "ess_crow", "server": "ess"}
        self.enterContext(patch.object(paths, "HOME", self.root))
        self.enterContext(patch.object(paths, "BACKUPS", self.root / "backups"))
        config = self.root / "h5/game/config"
        (config / "Custom").mkdir(parents=True)
        self.ini = config / "Olympiad.ini"
        self.ini.write_bytes(
            b"# H5\r\nOlympiadStartTime = 18\r\nOlympiadMin = 00\r\nOlympiadCPeriod = 21600000\r\n"
            b"OlympiadUseCustomPeriodSettings = True\r\nOlympiadCompetitionDays = 1,2,3,4,5,6,7\r\n"
            b"OlympiadClassedParticipants = 2\r\nOlympiadNonClassedParticipants = 2\r\n"
            b"OlympiadTeamsParticipants = 6\r\nOlympiadMinMatchesForPoints = 15\r\n"
            b"OlympiadBattle = 300000\r\nOlympiadPeriod = WEEK\r\n"
        )
        self.hunters = config / "Custom/PhantomHunters.ini"
        self.hunters.write_bytes(b"HunterOlympiadLevel = 76\nHunterOlympiadMax = 10\nHunterOlympiadChance = 30\n")
        self.other = self.root / "ess/game/config/Olympiad.ini"
        self.other.parent.mkdir(parents=True)
        self.other.write_bytes(b"OlympiadStartTime = 20\nOlympiadMin = 00\nOlympiadCompetitionDays = 1,6,7\n")

    def test_page_and_save_with_backup(self):
        pages = [p for p in modes.pages(self.h5) if p.get("kind") == "eventSchedule"]
        self.assertEqual([p["id"] for p in pages], ["olympiad"])
        files = {path: path.read_bytes() for path in (self.ini, self.hunters, self.other)}
        with patch.object(api.catalog, "profile", return_value=self.h5), patch.object(api.Api, "running", return_value="h5_copy"):
            bridge = api.Api()
            state = bridge.server_event_schedule("h5_copy")
            self.assertTrue(state["ready"])
            rows = {r["id"]: r for r in state["rows"]}
            self.assertEqual(rows["olympiad"]["time"], "18:00")
            self.assertEqual(rows["olympiad"]["days"], list(event_schedule.DAYS))
            self.assertEqual(rows["OlympiadCPeriod"]["value"], "360")
            self.assertEqual(rows["HunterOlympiadLevel"]["value"], "76")
            self.assertEqual(files, {path: path.read_bytes() for path in files})
            values = {
                "olympiad": {"time": "09:05", "days": ["MONDAY", "SUNDAY"]}, "OlympiadCPeriod": "90",
                "OlympiadClassedParticipants": "4", "OlympiadNonClassedParticipants": "3",
                "OlympiadTeamsParticipants": "2", "OlympiadMinMatchesForPoints": "8",
                "HunterOlympiadLevel": "80", "HunterOlympiadMax": "0", "HunterOlympiadChance": "100",
            }
            result = bridge.save_server_event_schedule("h5_copy", values)
        self.assertTrue(result["ok"], result)
        self.assertTrue(result["restart"])
        self.assertEqual(result["files"], 2)
        rows = {r["id"]: r for r in event_schedule.state(self.h5)}
        self.assertEqual(rows["olympiad"]["time"], "09:05")
        for key, value in values.items():
            if key != "olympiad":
                self.assertEqual(rows[key]["value"], value)
        self.assertIn(b"OlympiadCompetitionDays = 1,2\r\n", self.ini.read_bytes())
        self.assertIn(b"OlympiadCPeriod = 5400000\r\n", self.ini.read_bytes())
        self.assertIn(b"OlympiadBattle = 300000\r\nOlympiadPeriod = WEEK\r\n", self.ini.read_bytes())
        self.assertEqual(self.other.read_bytes(), files[self.other])
        for path in (self.ini, self.hunters):
            self.assertEqual((Path(result["backup"]) / path.relative_to(self.root / "h5")).read_bytes(), files[path])

    def test_validation_precedes_writes(self):
        original = self.ini.read_bytes(), self.hunters.read_bytes()
        for key, value in (
            ("olympiad", {"time": "24:00", "days": ["MONDAY"]}),
            ("olympiad", {"time": "07:05", "days": []}),
            ("OlympiadCPeriod", "10"), ("OlympiadCPeriod", "25"), ("OlympiadCPeriod", "1450"),
            ("OlympiadClassedParticipants", "1"), ("OlympiadTeamsParticipants", "1"),
            ("OlympiadNonClassedParticipants", "2.5"), ("OlympiadMinMatchesForPoints", "-1"),
            ("HunterOlympiadLevel", "86"), ("HunterOlympiadMax", "-1"), ("HunterOlympiadChance", "101"),
        ):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                event_schedule.save(self.h5, {"OlympiadClassedParticipants": "4", "HunterOlympiadMax": "2", key: value})
        self.assertEqual((self.ini.read_bytes(), self.hunters.read_bytes()), original)
        self.assertFalse(paths.BACKUPS.exists())

    def test_standard_period_ignores_days(self):
        self.ini.write_bytes(self.ini.read_bytes().replace(b"True", b"False"))
        self.assertIsNone(event_schedule.state(self.h5)[0]["days"])
        with self.assertRaises(ValueError):
            event_schedule.save(self.h5, {"olympiad": {"time": "15:15", "days": ["TUESDAY"]}})
        event_schedule.save(self.h5, {"olympiad": {"time": "15:15", "days": None}})
        self.assertIn(b"OlympiadCompetitionDays = 1,2,3,4,5,6,7\r\n", self.ini.read_bytes())

    def test_no_cross_chronicle_edits(self):
        original = self.ini.read_bytes()
        self.assertEqual([r["id"] for r in event_schedule.state(self.ess)], ["olympiad"])
        with self.assertRaises(KeyError):
            event_schedule.save(self.ess, {"HunterOlympiadLevel": "85"})
        with self.assertRaises(KeyError):
            event_schedule.save(self.h5, {"siege:3": {"time": "11:00", "days": ["SUNDAY"]}})
        event_schedule.save(self.ess, {"olympiad": {"time": "10:00", "days": ["TUESDAY"]}})
        self.assertIn(b"OlympiadCompetitionDays = 3\n", self.other.read_bytes())
        self.assertEqual(self.ini.read_bytes(), original)
