# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Оценка памяти, верхняя граница рекомендации и предупреждение берутся из одной таблицы."""
import unittest
from unittest.mock import patch

from l2hub import machine


class HeapCurveTest(unittest.TestCase):
    def test_warning_uses_base_and_full_interpolated_cost(self):
        t = machine.table()
        t["hunter"]["liveCurve"] = [[0, 2.85], [500, 4.35], [1000, 4.65]]
        t["limits"]["heapComfort"] = 0.85
        facts = dict(freeGb=400, heapGb=5, cores=6, speed=4)
        with patch.object(machine, "facts", return_value=facts), patch.object(machine, "table", return_value=t):
            info = machine.assess({}, 850, 1200)
            self.assertEqual((info["limitedBy"], info["recommended"]), ("heap", 460))
            message, = info["warnings"]
            for number in ("850", "460", "5 ГБ", "2,85 ГБ", "4,56 ГБ"):
                self.assertIn(number, message)
            self.assertEqual(machine.assess({}, 460, 1200)["warnings"], [])

    def test_heap_limit_uses_last_safe_multiple_of_ten(self):
        t = machine.table()
        points = t["hunter"]["liveCurve"]
        self.assertEqual(points[0][0], 0)
        self.assertTrue(all(a < b and 0 < x <= y for (a, x), (b, y) in zip(points, points[1:])))
        self.assertGreater(t["hunter"]["liveSlope"], 0)
        for count, gb in points:
            self.assertAlmostEqual(machine.live_gb(count, t), gb)
        for size in range(3, 10):
            room = size * t["limits"]["heapComfort"]
            limit = machine.heap_limit(size, t)
            self.assertEqual(limit % 10, 0)
            if limit:
                self.assertLessEqual(machine.live_gb(limit, t), room)
            if limit < machine.TOP_SEARCH:
                self.assertGreater(machine.live_gb(limit + 10, t), room)
