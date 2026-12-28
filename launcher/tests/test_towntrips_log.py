# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка обезличенной сводки по визитам и расходам."""
import importlib.util
import json
from pathlib import Path
import unittest

_spec = importlib.util.spec_from_file_location("towntrips", Path(__file__).resolve().parents[2] / "tools/towntrips.py")
tool = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tool)


def line(stamp, text):
    return f"2026.12.15 12:{stamp},000 INFO PhantomHunterManager: {text}\n"


FIRST = "2026.12.15 12:00:00,000 INFO PhantomManager: Alpha entered the world at 0, 0, 0.\n"
ENTER = "Alpha enters town: inventory pressure, slots 25/200, weight 52/100, since last 60 s"
EMPTY = "Alpha (80) in Town: nothing to do; 123 adena."


class TownLogTest(unittest.TestCase):
    def test_pairing_and_fees(self):
        rows = [
            FIRST,
            line("01:00", ENTER + "."),
            line("01:01", ENTER.replace("Alpha", "Beta").replace("inventory pressure", "goods to sell") + "."),
            line("01:20", EMPTY),
            line("01:21", EMPTY.replace("Alpha", "Beta").replace("nothing to do", "сдал хлам на 1")),
            line("01:22", "Beta opens a store in Giran: 1 items."),
            line("01:40", "Alpha teleports back to Field (50000)."),
            line("02:00", ENTER + ", cancelled gatekeeper trip."),
            line("02:21", EMPTY),
            line("02:49", "Alpha paid teleport fee: 123 adena."),
            line("03:00", "Alpha paid teleport fee: 15000 adena."),
        ]
        result = tool.measure(rows, seconds=180, hunters=2)
        self.assertTrue(result["complete"])
        self.assertNotIn("Alpha", json.dumps(result))
        self.assertEqual(result["paid_adena"], 123)
        self.assertEqual(result["adena_per_hunter_hour"], 1230)
        self.assertEqual(result["reasons"]["goods to sell"]["store_opened"], 1)
        pressure = result["reasons"]["inventory pressure"]
        self.assertEqual(pressure["empty_intervals"], 1)
        self.assertEqual(pressure["empty_median_s"], 60)
        self.assertEqual(pressure["empty_weight_only"], 2)
        self.assertEqual(pressure["empty_cancelled_gate"], 1)
        self.assertEqual(pressure["empty_return_announced"], 1)

    def test_home_by_road_or_gatekeeper(self):
        rows = [FIRST]
        for at, name, then in (("01", "Alpha", "walks to Field (мобы 50-52, 9000, маршрут 9, дорога 12000) from town."),
                               ("02", "Beta", "runs to gatekeeper Ilyana (900) for Field."), ("03", "Gamma", "runs to gatekeeper Ilyana (900) for Other.")):
            rows += [line(f"{at}:00", ENTER.replace("Alpha", name) + "."), line(f"{at}:20", EMPTY.replace("Alpha", name))]
            if name != "Gamma":
                rows.append(line(f"{at}:30", f"{name} leaves town for Field (9000)."))
            rows.append(line(f"{at}:32", f"{name} {then}"))
        self.assertEqual(tool.measure(rows, seconds=300)["all"]["return_announced"], 1)

    def test_old_log(self):
        rows = [FIRST, line("00:30", EMPTY), line("01:30", EMPTY), line("02:00", EMPTY)]
        result = tool.measure(rows, seconds=120, hunters=1)
        self.assertIsNone(result["paid_adena"])
        self.assertIsNone(result["adena_per_hunter_hour"])
        self.assertEqual(result["reasons"]["unknown"]["empty_median_s"], 60)

    def test_incomplete_log(self):
        result = tool.measure([FIRST, line("01:00", "Alpha paid teleport fee: 30 adena.")], hunters=1)
        self.assertFalse(result["complete"])
        self.assertEqual(result["paid_adena"], 30)
        self.assertIsNone(result["adena_per_hunter_hour"])
