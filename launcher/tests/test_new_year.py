# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Новый год: календарь ночи и узнавание поздравления (PhantomNewYearModel), дата для мозгов, английские реплики."""
import re
import subprocess
import tempfile
import unittest
from datetime import datetime
from pathlib import Path

from l2hub import brain

if __package__:
    from .test_clan_recruit_result import JAVA, java_command
else:
    from test_clan_recruit_result import JAVA, java_command

CHECK = """package org.l2jmobius.gameserver.managers.phantom;

import java.time.ZoneId;
import java.time.ZonedDateTime;

public class Check
{
	static void stage(PhantomNewYearModel.Stage want, int month, int day, int hour, int minute)
	{
		final PhantomNewYearModel.Stage got = PhantomNewYearModel.stage(ZonedDateTime.of(2026, month, day, hour, minute, 30, 0, ZoneId.of("America/Moncton")));
		if (got != want)
		{
			throw new AssertionError(month + "-" + day + " " + hour + ":" + minute + " " + got);
		}
	}

	static void season(boolean want, int month, int day)
	{
		if (PhantomNewYearModel.season(ZonedDateTime.of(2026, month, day, 12, 0, 0, 0, ZoneId.of("UTC"))) != want)
		{
			throw new AssertionError(month + "-" + day);
		}
	}

	public static void main(String[] args)
	{
		stage(PhantomNewYearModel.Stage.DAY, 12, 31, 0, 0);
		stage(PhantomNewYearModel.Stage.DAY, 12, 31, 15, 30);
		stage(PhantomNewYearModel.Stage.DAY, 12, 31, 23, 44);
		stage(PhantomNewYearModel.Stage.GATHER, 12, 31, 23, 45);
		stage(PhantomNewYearModel.Stage.GATHER, 12, 31, 23, 59);
		stage(PhantomNewYearModel.Stage.MIDNIGHT, 1, 1, 0, 0);
		stage(PhantomNewYearModel.Stage.MIDNIGHT, 1, 1, 0, 1);
		stage(PhantomNewYearModel.Stage.AFTER, 1, 1, 0, 2);
		stage(PhantomNewYearModel.Stage.AFTER, 1, 1, 0, 19);
		stage(PhantomNewYearModel.Stage.NONE, 1, 1, 0, 20);
		stage(PhantomNewYearModel.Stage.NONE, 1, 1, 23, 55);
		stage(PhantomNewYearModel.Stage.NONE, 12, 30, 23, 55);
		stage(PhantomNewYearModel.Stage.NONE, 11, 30, 23, 55);
		final ZoneId zone = ZoneId.of("America/Moncton");
		if ((PhantomNewYearModel.untilMidnight(ZonedDateTime.of(2026, 12, 31, 23, 59, 50, 0, zone)) != 10000) || (PhantomNewYearModel.untilMidnight(ZonedDateTime.of(2026, 12, 31, 0, 0, 0, 0, zone)) != 86400000) || (PhantomNewYearModel.untilMidnight(ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, zone)) != -1))
		{
			throw new AssertionError("untilMidnight");
		}
		for (String text : new String[] {"где собираемся?", "во сколько встречаем новый год", "а когда салют", "где отмечаем?", "куда вы собираетесь", "когда залп", "куда идти на новый год?", "Where do we meet new year?", "what time are the fireworks", "где встречаем нг"})
		{
			if (!PhantomNewYearModel.asks(text))
			{
				throw new AssertionError("asks: " + text);
			}
		}
		for (String text : new String[] {"где купить сборку", "с новым годом!", "где качаешься", "где салют купить", "когда сбор на рб", "куда собираешься", "где собирать ресы", "где тут собирают пати", "когда осада, после нового года?", "когда рб", "новый год же", "where are you"})
		{
			if (PhantomNewYearModel.asks(text))
			{
				throw new AssertionError("not asks: " + text);
			}
		}
		season(false, 12, 24);
		season(true, 12, 25);
		season(true, 1, 7);
		season(false, 1, 8);
		season(false, 7, 1);
		for (String text : new String[] {"С Новым годом!", "с новым годом! как ты?", "с новым годом, народ", "всех с наступающим)", "с наступившим", "с нг!", "Happy New Year!!", "hny all", "новый год же"})
		{
			if (!PhantomNewYearModel.wish(text))
			{
				throw new AssertionError(text);
			}
		}
		for (String text : new String[] {"привет", "купил новый меч", "год назад тут качался", "какие планы на новый год?", "где встречаем новый год?", "наступаю на пятки", "new year"})
		{
			if (PhantomNewYearModel.wish(text))
			{
				throw new AssertionError(text);
			}
		}
	}
}
"""


class NewYear(unittest.TestCase):
    def test_model(self):
        java = java_command()
        if not java:
            self.skipTest("Нужен JDK 17+")
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (root / "PhantomNewYearModel.java").write_text((JAVA / "PhantomNewYearModel.java").read_text(encoding="utf8"), encoding="utf8")
        (root / "Check.java").write_text(CHECK, encoding="utf8")
        javac = java.with_name("javac" + java.suffix)
        r = subprocess.run([javac, "-encoding", "UTF-8", "-d", ".", "PhantomNewYearModel.java", "Check.java"], cwd=root, capture_output=True, timeout=60)
        self.assertEqual(r.returncode, 0, (r.stdout + r.stderr).decode("utf8", "replace"))
        r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", ".", "org.l2jmobius.gameserver.managers.phantom.Check"], cwd=root, capture_output=True, timeout=40)
        self.assertEqual(r.returncode, 0, (r.stdout + r.stderr).decode("utf8", "replace"))

    def test_brain_date(self):
        holiday = brain.Brain.holiday
        self.assertEqual(holiday(datetime(2026, 12, 24, 12)), "")
        self.assertIn("25 декабря: скоро Новый год", holiday(datetime(2026, 12, 25, 12)))
        self.assertIn("ночью Новый год", holiday(datetime(2026, 12, 31, 20)))
        self.assertIn("1 января: только что наступил", holiday(datetime(2027, 1, 1, 0, 5)))
        self.assertIn("новогодние праздники", holiday(datetime(2027, 1, 7, 12)))
        self.assertEqual(holiday(datetime(2027, 1, 8, 12)), "")
        self.assertEqual(holiday(datetime(2027, 7, 1, 12)), "")

    def test_lines_have_english(self):
        code = (JAVA / "PhantomNewYear.java").read_text(encoding="utf8")
        speech = (JAVA / "PhantomSpeech.java").read_text(encoding="utf8")
        lines = [x for block in re.findall(r"_LINES =\s*\{(.*?)\};", code, re.S) for x in re.findall(r'"([^"]+)"', block)]
        self.assertGreater(len(lines), 25)
        for line in lines:
            self.assertIn(f'EN.put("{line}", ', speech)


if __name__ == "__main__":
    unittest.main()
