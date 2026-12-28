# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отдельные дороги орды и стыки на мостах. Саму геодату проверяет caravan_roads.py --horde --check."""
import contextlib
import io
import math
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from tests.test_hunter_fishing import source

ROOT = Path(__file__).resolve().parents[2]
with patch.object(sys, "path", [str(ROOT / "tools"), *sys.path]):
    import caravan_roads as roads


class RouteBench:
    server = ROOT

    def __init__(self, broken=False):
        self.broken = broken

    def run(self, folder, lines):
        rows = {}
        for line in lines:
            cmd, key, *coords = line.split()
            if cmd == "move":
                rows[key] = ["true"]
                continue
            x, y, z = map(int, coords[3:6])
            # Первая дорога упёрлась в дно пролива под мостом. До верхней точки она не довела.
            below = self.broken or key.endswith("/safe")
            rows[key] = ["READY", "100", "0", f"{x} {y} {z - 296 if below else z}"]
        return rows


class Roads(unittest.TestCase):
    def test_separate_files(self):
        expected = {
            ("Giran Castle Town", "Heine Town"),
            ("Oren Castle Town", "Aden Castle Town"),
            ("Rune Town", "Goddard Town"),
            ("Goddard Town", "Rune Town"),
            ("Goddard Town", "Town of Schuttgart"),
        }
        self.assertSetEqual(expected, {(a, b) for a, b, _ in roads.HORDE_ROADS})
        caravan = list(ET.parse(roads.FILE).getroot().iter("road"))
        self.assertEqual(len(caravan), 6)
        self.assertFalse({r.get("to") for r in caravan} & {b for _, b in expected})
        self.assertNotIn(roads.HORDE_FILE.name, source("Caravan"))
        self.assertIn(roads.HORDE_FILE.name, source("Horde", "ct26_highfive"))
        for r in ET.parse(roads.HORDE_FILE).getroot().iter("road"):
            a, b = r.get("from"), r.get("to")
            expected.remove((a, b))
            points = [tuple(int(p.get(k)) for k in "xyz") for p in r.iter("point")]
            self.assertEqual(points[0], roads.TOWNS[a])
            self.assertEqual(points[-1], roads.TOWNS[b])
            self.assertGreaterEqual(len(points), 3)
            steps = [math.dist(p[:2], q[:2]) for p, q in zip(points, points[1:])]
            self.assertGreater(min(steps), 0)
            self.assertLessEqual(max(steps), 1501)
            self.assertAlmostEqual(sum(steps), int(r.get("length")), delta=2)
        self.assertFalse(expected)
        cfg = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHordeTowns = dion\n", cfg)

    def test_bridge(self):
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            horde = Path(folder) / "horde.xml"
            caravan = Path(folder) / "caravan.xml"
            caravan.write_bytes(b"original")
            route = (("Giran Castle Town", "Heine Town", 0),)
            with patch.multiple(roads, HORDE_FILE=horde, FILE=caravan, HORDE_ROADS=route):
                roads.build(RouteBench(), [], horde=True)
                original = horde.read_bytes()
                r = ET.parse(horde).find("road")
                steps = [tuple(int(p.get(k)) for k in "xyz") for p in r.iter("point")]
                self.assertEqual(steps, [roads.TOWNS[route[0][0]], *roads.VIA["Heine Town"], roads.TOWNS["Heine Town"]])
                self.assertEqual(roads.check(RouteBench(), horde=True), 0)
                # На обоих путях оборван подъём. Старый файл должен сохраниться.
                with self.assertRaises(SystemExit):
                    roads.build(RouteBench(broken=True), [], horde=True)
                self.assertEqual(horde.read_bytes(), original)
                self.assertEqual(caravan.read_bytes(), b"original")
                horde.write_bytes(b"<roads/>")
                self.assertGreater(roads.check(RouteBench(), horde=True), 0)
