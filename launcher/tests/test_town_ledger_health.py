# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Проверить всё» говорит, выключил ли гейм High Five сделки пешек при старте (ревью 2026-12-19, список B).

Проверка схемы таблиц предметов (PhantomTownSchema) при отказе выключает HunterAugment и HunterTownErrands только
в памяти сервера, а окно по ini показывало их включёнными. Вердикт — одна строка в начале лога гейма."""
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import health

VERIFIED = ("2026.12.21 13:00:44,660\tINFO\t3\torg.l2jmobius.gameserver.managers.phantom.PhantomTownSchema\t"
            "PhantomTownLedger: High Five inventory schema verified.\n")
DISABLED = ("2026.12.21 13:00:44,660\tWARNING\t3\torg.l2jmobius.gameserver.managers.phantom.PhantomTownSchema\t"
            "PhantomTownLedger disabled, using legacy stores and supplies: schema check failed: java.sql.SQLException: "
            "items.count bigint , expected bigint unsigned required\n")
REGISTERED = "2026.12.21 13:01:10,100\tINFO\t57\torg.l2jmobius.gameserver.LoginServerThread\tRegistered on login as Server 2: Sieghardt\n"
NOISE = "2026.12.21 13:05:18,662\tINFO\t93\torg.l2jmobius.gameserver.managers.phantom.PhantomSpoil\tPhantomSpoil: Menyala spoils Salamander Rowin.\n"


class FakeProc:
    def create_time(self) -> float:
        return time.time() - 600


class TownLedgerCheck(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.log = Path(self.tmp.name) / "java0.log"
        health._start_cache.clear()
        self.p = {"id": "test_h5"}

    def tearDown(self):
        self.tmp.cleanup()

    def check(self, text: str):
        self.log.write_bytes(text.encode("utf-8"))
        with patch.object(health, "log_path", lambda p, part, kind="java": self.log), \
                patch.object(health.servers, "part_process", lambda p, part: FakeProc()):
            return health.town_ledger_check(self.p, health.game_facts(self.p))

    def test_verified(self):
        status, title, detail, _ = self.check(VERIFIED + REGISTERED)
        self.assertEqual((status, title), ("ok", "Сделки пешек в городе"))
        self.assertIn("проверена", detail)

    def test_disabled_shows_reason_and_keys(self):
        status, _, detail, hint = self.check(DISABLED + REGISTERED)
        self.assertEqual(status, "warn")
        self.assertIn("items.count bigint", detail)
        self.assertTrue(detail.startswith("выключены при старте: schema check failed"))
        self.assertIn("Аугментация у кузнеца", hint)
        self.assertIn("Походы к торговцам", hint)

    def test_verdict_scrolled_out_of_tail(self):
        # Сотни пешек за минуты уносят строку старта из хвоста в 200 КБ: вердикт берётся из начала лога этого запуска.
        status, *_ = self.check(DISABLED + REGISTERED + NOISE * 8000)
        self.assertNotIn("PhantomTownLedger", health._tail(self.log))
        self.assertEqual(status, "warn")

    def test_no_line_no_check(self):
        # Не High Five или старая сборка без проверки схемы — строки нет, в «Проверить всё» пункта нет.
        self.assertIsNone(self.check(REGISTERED + NOISE * 10))

    def test_last_verdict_wins(self):
        self.assertEqual(self.check(DISABLED + VERIFIED + REGISTERED)[0], "ok")


if __name__ == "__main__":
    unittest.main()
