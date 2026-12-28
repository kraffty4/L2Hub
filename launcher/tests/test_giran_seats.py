# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Граничные условия посадки на продажу в Гиране. Никакой зависимости от сервера."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
try:
    import giran_seats as gs
finally:
    sys.path.pop(0)


class GiranSeatsTest(unittest.TestCase):
    def setUp(self):
        self.market = dict(npc=100, player=50, actors=[[82652, 148716, -3464, 7, "row", 80491]], seats=[],
                           zones=[[82735, 147000, -3500, 84320, 149780, -3350]])

    def test_ranges(self):
        # Учитываются оба радиуса и высота, равенство ещё запрещено.
        self.assertTrue(gs.too_close((0, 0, 0), (116, 0, 0, 7), 100, 9))
        self.assertFalse(gs.too_close((0, 0, 0), (116, 0, 1, 7), 100, 9))
        self.assertFalse(gs.too_close((0, 0, 0), (1, 0, 0, 7), 0, 9))
        self.market["seats"] = [[82000, 148500, -3464, 9]]
        self.assertEqual(gs.reason((82068, 148500, -3464), self.market, 9), "seated")
        self.assertEqual(gs.reason((82069, 148500, -3464), self.market, 9), "free")

    def test_missing_geometry(self):
        class Missing:
            def cell(self, *args):
                return None

        self.assertEqual(gs.approaches(Missing(), gs.CENTER), 0)
        for kind in ("класса", "NPC"):
            with self.assertRaisesRegex(ValueError, f"{kind} 42"):
                gs.collision_radius({}, 42, kind)
            self.assertEqual(gs.collision_radius({42: 0}, 42, kind), 0)

    def test_zone(self):
        self.assertTrue(gs.no_store((82735, 147000, -3500), self.market["zones"]))
        self.assertTrue(gs.no_store((82735, 147000, -3350), self.market["zones"]))
        self.assertFalse(gs.no_store((84320, 147000, -3464), self.market["zones"]))
        self.assertFalse(gs.no_store((82735, 149780, -3464), self.market["zones"]))

    def test_center_and_temple(self):
        class Flat:
            def cell(self, *args):
                return -3464, 15

        versions = dict(gs.variants(self.market, Flat()))
        self.assertEqual(gs.reason((82698, 148638, -3464), self.market, 9), "row")
        for key in ("move80491", "npc60"):
            self.assertEqual(gs.reason((82698, 148638, -3464), versions[key], 11), "free")
            self.assertEqual(gs.reason((82735, 148638, -3464), versions[key], 11), "zone")
        self.assertEqual(gs.reason((82698, 148638, None), self.market, 9), "geo")
        self.assertEqual(gs.approaches(Flat(), (82698, 148638, -3464)), 360)
