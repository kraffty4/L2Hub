# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Расписание Samurai Crow и совместимость со страницей «Ивенты»."""

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, event_schedule, modes


class EventScheduleCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.profile = {"id": "ess_crow"}
        self.config = self.root / "game/config"
        (self.config / "Custom").mkdir(parents=True)
        self.siege = self.config / "SiegeSchedule.xml"
        self.siege.write_bytes(
            b'<list>\r\n<!-- <schedule castleId="3" hour="1" /> -->\r\n'
            b'<schedule castleId="3" siegeEnabled="true" day="1" hour="18" siegeLength="60" />\r\n'
            b'<schedule castleId="7" siegeEnabled="false" day="SUNDAY" hour="16" />\r\n</list>\r\n'
        )
        self.olympiad = self.config / "Olympiad.ini"
        self.olympiad.write_bytes(b'OlympiadStartTime = 20\nOlympiadMin = 00\nOlympiadCompetitionDays = 1,6,7\n')
        self.calendar = self.config / modes.CAL_FILE
        self.calendar.write_bytes(b'Enabled = True\nHolidayOutOfSchedule = 03 01-05 01\nTvT = 00 20 * * fri\nElpiesSchedule =\n')
        self.enterContext(patch.object(event_schedule.catalog, "server_dir", return_value=self.root))
        self.enterContext(patch.object(event_schedule.paths, "BACKUPS", self.root / "backups"))
        self.enterContext(patch.object(modes.servers, "part_process", return_value=None))

    def test_schedule_roundtrip_and_backup(self):
        original_siege = self.siege.read_bytes()
        settings = {
            "siege:3": {"time": "17:28", "days": ["SATURDAY"]},
            "olympiad": {"time": "20:49", "days": ["FRIDAY", "SUNDAY"]},
            "TvT": "12 18 * * fri",
            "HolidayOutOfSchedule": "03 01 10:30-05 01 12:45",
        }
        self.assertEqual(event_schedule.save(self.profile, settings)["saved"], 6)
        rows = {row["id"]: row for row in event_schedule.state(self.profile)}
        self.assertNotIn("siege:7", rows)
        for key in ("siege:3", "olympiad"):
            self.assertEqual(rows[key]["time"], settings[key]["time"])
            self.assertCountEqual(rows[key]["days"], settings[key]["days"])
        for key in ("TvT", "HolidayOutOfSchedule"):
            self.assertEqual(rows[key]["value"], settings[key])
        self.assertEqual(self.siege.read_bytes(), original_siege.replace(
            b'day="1" hour="18" siegeLength="60"', b'day="SATURDAY" hour="17" siegeLength="60" minute="28"',
        ))
        self.assertEqual(next((self.root / "backups").rglob("SiegeSchedule.xml")).read_bytes(), original_siege)

    def test_invalid_batch_leaves_config_unchanged(self):
        original = {path: path.read_bytes() for path in (self.siege, self.olympiad, self.calendar)}
        for key, value in (("TvT", "60 23 * * *"), ("HolidayOutOfSchedule", "31 02 10:00-03 03 20:00"),
                           ("olympiad", {"days": ["MONDAY"], "time": "24:05"})):
            with self.subTest(key=key), self.assertRaises(ValueError):
                event_schedule.save(self.profile, {"siege:3": {"time": "07:03", "days": ["SUNDAY"]}, key: value})
        self.assertEqual({path: path.read_bytes() for path in original}, original)
        self.assertFalse((self.root / "backups").exists())

    def test_seasonal_calendar_retains_timed_rows_for_samurai_crow(self):
        value = "31 12 23:30-01 01 02:00"
        with patch.object(api.catalog, "profile", return_value=self.profile), patch.object(api.Api, "running", return_value=None):
            response = api.Api().save_calendar("ess_crow", {"HolidayOutOfSchedule": value})
        self.assertEqual(response, {"ok": True, "changed": 1, "restart": False})
        self.assertIn(value.encode(), self.calendar.read_bytes())
        with self.assertRaises(ValueError):
            modes.set_calendar({"id": "ct26_highfive"}, {"HolidayOutOfSchedule": value})

    def test_last_castle_record_wins_and_numeric_day(self):
        self.siege.write_bytes(
            b'<list>\n<schedule castleId="3" siegeEnabled="false" day="SUNDAY" hour="16" />\n'
            b'<schedule castleId="3" siegeEnabled="true" day="01" hour="20" />\n</list>\n'
        )
        rows = {row["id"]: row for row in event_schedule.state(self.profile)}
        self.assertEqual((rows["siege:3"]["days"], rows["siege:3"]["time"]), (["SUNDAY"], "20:00"))
        event_schedule.save(self.profile, {"siege:3": {"time": "17:28", "days": ["SATURDAY"]}})
        self.assertEqual(self.siege.read_bytes(),
                         b'<list>\n<schedule castleId="3" siegeEnabled="false" day="SUNDAY" hour="16" />\n'
                         b'<schedule castleId="3" siegeEnabled="true" day="SATURDAY" hour="17" minute="28" />\n</list>\n')

    def test_wrapping_cron_range_and_duplicate_olympiad_days(self):
        event_schedule.save(self.profile, {"TvT": "0 20 * * fri-mon"})
        self.assertIn(b"TvT = 0 20 * * fri-mon", self.calendar.read_bytes())
        self.olympiad.write_bytes(b'OlympiadStartTime = 20\nOlympiadMin = 00\nOlympiadCompetitionDays = 1,1,7\n')
        rows = {row["id"]: row for row in event_schedule.state(self.profile)}
        self.assertEqual(rows["olympiad"]["days"], ["SUNDAY", "SATURDAY"])

    def test_ready_needs_minute_in_server_schema(self):
        self.assertFalse(event_schedule.ready(self.profile))
        xsd = self.root / "game/data/xsd"
        xsd.mkdir(parents=True)
        (xsd / "SiegeSchedule.xsd").write_bytes(b'<xs:attribute name="minute" use="optional">')
        self.assertTrue(event_schedule.ready(self.profile))

    def test_tab_and_api_are_scoped_to_samurai_crow(self):
        for chronicle in ("ess_crow", "interlude", "classic_tales", "ct26_highfive"):
            with self.subTest(chronicle=chronicle):
                profile = {"id": chronicle}
                page_ids = [page["id"] for page in modes.pages(profile)]
                if chronicle == "ess_crow":
                    self.assertEqual(page_ids[page_ids.index("events") + 1], "event-schedule")
                else:
                    self.assertNotIn("event-schedule", page_ids)
                    with self.assertRaises(ValueError):
                        event_schedule.state(profile)
