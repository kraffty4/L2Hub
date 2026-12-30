# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Вход, высота и независимая дорога к выходу из зон спавна."""
import contextlib
import io
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import catacomb_cells as cells  # noqa: E402
import catacomb_paths as roads  # noqa: E402
import catacomb_places as places  # noqa: E402
import fake_players as players  # noqa: E402


class PlacesTest(unittest.TestCase):
    def test_full_catalog(self):
        sites = ET.parse(cells.DEFAULT).findall("dungeon")
        self.assertEqual([s.get("action") for s in sites].count("cata"), 6)
        self.assertEqual([s.get("action") for s in sites].count("necro"), 8)
        self.assertEqual(len(sites), 14)
        self.assertEqual({int(s.find("entrance").get("id")) for s in sites}, {*range(31095, 31103), *range(31114, 31120)})
        self.assertEqual({int(s.find("exit").get("id")) for s in sites}, {*range(31103, 31111), *range(31120, 31126)})
        areas = [a for site in sites for a in site.findall("area")]
        self.assertEqual(len(areas), 429)
        self.assertEqual(len({a.get("id") for a in areas}), 429)
        residents = [n for a in areas for n in a.findall("npc")]
        self.assertEqual((len(residents), len({n.get("id") for n in residents})), (1716, 110))
        self.assertEqual(sum(int(n.get("count")) for n in residents), 2620)
        self.assertEqual({n.get("chase") for n in residents}, {"2500"})
        levels = [int(n.get("level")) for n in residents]
        self.assertEqual((min(levels), max(levels)), (20, 78))
        for area in areas:
            poly = [tuple(map(int, xy.split(","))) for xy in area.get("points").split()]
            probes = set(cells.samples(poly))
            self.assertEqual(len(probes), 5, area.get("id"))
            self.assertTrue(all(cells.inside(*p, poly) for p in probes), area.get("id"))

    def test_separate_from_round_spots(self):
        self.assertIn("Catacombs", players.HUNT_SKIP_DIRS)
        for xml in cells.DEFAULT.parents[4].glob("*/dist/game/data/L2HubHuntSpots.xml"):
            self.assertFalse(any(s.get("region") == "Catacombs" for s in ET.parse(xml).iter("spot")))
        self.assertEqual(list(cells.DEFAULT.parents[4].glob("*/dist/game/data/L2HubCatacombs.xml")), [cells.DEFAULT])

    def test_entrance_land_and_two_distinct_gates(self):
        with tempfile.TemporaryDirectory() as folder:
            data = Path(folder)
            for sub in ("html/teleporter", "teleporters/dungeon", "spawns/Others", "spawns/Catacombs"):
                (data / sub).mkdir(parents=True)
            for i, cmd, landing in ((80, "necro", -1600), (17, "exit", 70000)):
                (data / f"html/teleporter/{i}.htm").write_text(f'<a action="bypass -h npc_%objectId%_{cmd} 0">go</a>')
                (data / f"teleporters/dungeon/{i}.xml").write_text(
                    f'<list><npc id="{i}"><teleport type="OTHER"><location x="{landing}" y="8" z="-20"/></teleport></npc></list>')
            (data / "spawns/Others/a.xml").write_text(
                '<list><spawn><npc id="80" x="70016" y="8" z="-20"/><npc id="17" x="-1616" y="8" z="-20"/></spawn></list>')
            (data / "spawns/Catacombs/site.xml").write_text(
                '<list><spawn zone="z"><territory minZ="-30" maxZ="-10"><node x="-1600" y="0"/><node x="-1000" y="0"/>'
                '<node x="-1000" y="800"/><node x="-1600" y="800"/></territory><npc id="23" count="2" chaseRange="1900"/></spawn></list>')
            monsters = {23: ET.fromstring('<npc level="21" type="Monster"><ai aggroRange="800" isAggressive="false"/></npc>')}

            def build():
                return places.catalog(data, monsters, lambda x, y: "Dion" if x == 70016 else "Wrong")

            site = ET.fromstring(build()).find("dungeon")
            self.assertEqual((site.get("region"), site.get("action")), ("Dion", "necro"))
            self.assertEqual((site.find("entrance").get("id"), site.find("exit").get("id")), ("80", "17"))
            self.assertEqual(site.find("area/npc").attrib, {"id": "23", "count": "2", "level": "21", "aggro": "0", "chase": "1900"})
            (data / "html/teleporter/17.htm").write_text("npc_%objectId%_cata 0")
            with self.assertRaisesRegex(ValueError, "пары"):
                build()

    def test_bad_polygon(self):
        spawn = ET.fromstring(
            '<spawn zone="bad"><territory minZ="0" maxZ="10"><node x="1" y="1"/><node x="9" y="9"/>'
            '<node x="1" y="9"/><node x="9" y="1"/></territory></spawn>')
        with self.assertRaisesRegex(ValueError, "контур"):
            places._area(ET.Element("dungeon"), spawn, {})


class CellTest(unittest.TestCase):
    class Grid:
        def __init__(self, values):
            self.values = values

        def cell(self, i, j, z):
            return self.values.get((i, j), (z, 0))

    def floor(self, middle=(16, 3), doors=()):
        return cells.Floor(self.Grid({(0, 0): (16, 1), (1, 0): middle, (2, 0): (16, 2)}), (8, 8, 16), doors)

    def test_asymmetric_and_changed_floor(self):
        for middle, enter, leave in (((16, 3), True, True), ((16, 1), True, False), ((16, 2), False, True), ((32, 3), False, False)):
            with self.subTest(middle=middle):
                floor = self.floor(middle)
                self.assertEqual(bool(floor.search((8, 8, 16))[2]), enter)
                self.assertEqual(bool(floor.search((8, 8, 16), reverse=True)[2]), leave)

    def test_door_at_this_height_only(self):
        box = [20, 28, 28, 20, 1, 1, 13, 13]
        for height, possible in (([0, 24], False), ([32, 56], True)):
            floor = self.floor(doors=[box + height])
            path = list(floor.trace(floor.search((8, 8, 16), reverse=True), 2))
            self.assertEqual(path, [2, 1, 0] if possible else [])

    def test_negative_coordinates_and_no_wrap(self):
        grid = self.Grid({(-1, -2048): (0, 1), (-2048, -2047): (0, 2)})
        floor = cells.Floor(grid, (-8, -32760, 0), [])
        self.assertEqual(floor.xy(2047), (-8, -32760))
        self.assertIsNone(floor.index(0, -32760))
        self.assertFalse(floor.search((-8, -32760, 0))[2048])

    def test_engine_report_requires_distinct_points(self):
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stderr(io.StringIO()):
            report = Path(folder) / "roads.tsv"
            head = "dungeon\tarea\tsample\tlanding\tissue\n"
            samples = "".join(f"s\tz\t{n}\t0,0,0\t\n" for n in range(5))
            report.write_text(head + samples, encoding="utf-8")
            self.assertEqual(roads.check(report, {("s", "z")}), 1)
            report.write_text(head + samples.replace("0,0,0", "1,0,0", 1), encoding="utf-8")
            self.assertEqual(roads.check(report, {("s", "z")}), 0)
            report.write_text(head + samples * 2, encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "повторная проба"):
                roads.check(report, {("s", "z")})
