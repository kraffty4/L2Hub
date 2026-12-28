# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""tools/geo_paths.py: отбор маршрутов, двери, приговор и поиск изменившихся регионов — без Java и без геодаты."""

import importlib.util
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("geo_paths", ROOT / "tools" / "geo_paths.py")
gp = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(gp)


def spot(x, y, low=50, high=52):
    return {"name": "S", "x": x, "y": y, "z": 0, "radius": 1000, "min": low, "max": high}


class GeoPaths(unittest.TestCase):
    def test_region_of_world_point(self):
        self.assertEqual(gp.region(0, 0), "20_18")
        self.assertEqual(gp.region(73456, -51822), "22_16")
        self.assertEqual(gp.region(-1, -1), "19_17")

    def test_pairs_keep_walking_range_level_and_region(self):
        spots = [spot(0, 0), spot(5000, 0), spot(20000, 0), spot(4000, 0, 70, 72), spot(-3000, 0)]
        self.assertEqual(gp.pairs(spots, {"20_18"}), [(0, 4), (0, 1), (1, 0), (1, 4), (4, 0), (4, 1)])
        self.assertEqual(gp.pairs(spots, {"19_18"}), [(0, 4), (1, 4), (4, 0), (4, 1)])
        self.assertEqual(gp.pairs(spots, {"25_25"}), [])

    def test_towns_and_their_gatekeepers(self):
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp)
            for name, text in {
                "mapregion/a.xml": '<list><region town="Rune"><respawnPoint X="1" Y="2" Z="3"/><respawnPoint X="9" Y="9" Z="9" isChaotic="true"/></region>'
                                   '<region town="Arena"><respawnPoint X="1" Y="2" Z="3"/></region></list>',
                "stats/npcs/a.xml": '<list><npc id="1" type="Teleporter"/><npc id="2" type="Teleporter"/><npc id="3" type="ClanHallManager"/></list>',
                # 1 — городской, 2 — подъёмник между ярусами, 3 — управляющий кланхолла с дальним списком, 4 — в мире не стоит.
                "teleporters/a.xml": '<list>' + "".join(f'<npc id="{i}"><teleport type="{t}"><location x="{x}" y="0"/></teleport></npc>'
                                                        for i, t, x in ((1, "NORMAL", 50000), (2, "NORMAL", 100), (3, "OTHER", 50000), (4, "NORMAL", 50000))) + '</list>',
                "spawns/a.xml": '<list>' + "".join(f'<npc id="{i}" x="{i}" y="0" z="0"/>' for i in (1, 2, 3)) + '</list>',
            }.items():
                (data / name).parent.mkdir(parents=True, exist_ok=True)
                (data / name).write_text(text, encoding="utf-8")
            self.assertEqual(gp.town_points(data), {"Rune": [(1, 2, 3)]})
            self.assertEqual(gp.gatekeepers(data), [(1, 0, 0)])
        java = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom")
        self.assertIn(f"LONGEST = {gp.TOWN_ROAD};", (java / "PhantomTownRoads.java").read_text(encoding="utf-8"))
        self.assertIn(f"RANGE = {gp.GATE_RANGE};", (java / "PhantomGates.java").read_text(encoding="utf-8"))

    def test_verdict_needs_half_of_the_starts(self):
        base = {"a": 1.0, "b": 0.0, "c": 0.5, "d": 1.0, "e": 0.0, "f": 0.9}
        other = {"a": 1.0, "b": 0.5, "c": 0.75, "d": 0.25, "e": 0.0, "f": 0.5}
        self.assertEqual(gp.verdict(base, other), (["b"], ["d"], 1))

    def test_road_under_the_map_is_not_a_road(self):
        self.assertTrue(gp.passable(["READY", "900", "-4500"], -4000))
        self.assertFalse(gp.passable(["READY", "900", "-16104"], -12088))
        self.assertFalse(gp.passable(["NO_PATH", "0", "-4000"], -4000))
        self.assertFalse(gp.passable(["TEMPORARY", "0", "-4000"], -4000))

    def test_open_and_ghost_doors_are_skipped(self):
        door = '<door id="{}" node1="1,2" node2="3,4" node3="5,6" node4="7,8" nodeZ="-10" height="30" {}/>'
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "Doors.xml"
            f.write_text("<list>" + door.format(1, "") + door.format(2, 'default_status="open" ')
                         + door.format(3, 'default_status="close" ') + door.format(4, 'check_collision="false" ') + "</list>")
            self.assertEqual(gp.read_doors(f), ["1 3 5 7 2 4 6 8 -10 20"] * 2)

    def test_changed_regions_by_content(self):
        with tempfile.TemporaryDirectory() as tmp:
            a, b = Path(tmp) / "a", Path(tmp) / "b"
            for d in (a, b):
                d.mkdir()
                (d / "20_18.l2j").write_bytes(b"same")
            (a / "21_18.l2j").write_bytes(b"1")
            (b / "21_18.l2j").write_bytes(b"2")
            (a / "22_18.l2j").write_bytes(b"1")
            self.assertEqual(gp.changed_regions(a, b), {"21_18", "22_18"})


if __name__ == "__main__":
    unittest.main()
