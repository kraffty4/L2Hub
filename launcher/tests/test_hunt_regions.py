# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Земля подземелья и имена мест охоты на пяти хрониках. Датапак Mobius не нужен."""
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import fake_players as fp  # noqa: E402


def write(root, name, body):
    f = root / name
    f.parent.mkdir(parents=True, exist_ok=True)
    f.write_text(body, encoding="utf-8")


def place(x=101, y=200, z=-6000, name="Ghost · запад"):
    return dict(name=name, region="Wrong", x=x, y=y, z=z, level=78, by_mobs=True)


class HuntRegions(unittest.TestCase):
    def test_entry_and_surface(self):
        """Название точки внутри то же. Выбираем ближний одноимённый вход, не затрагивая поверхность над залом."""
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            write(d, "teleporters/town/100.xml", """<list>
                <location name="Cave" x="110000" y="0" z="-400" />
                <location name="Center of the Cave" x="100" y="200" z="-6100" />
                <location name="Cave" x="-60000" y="0" z="-1200" />
                <location name="Farm" x="50000" y="0" z="-900" />
            </list>""")
            tiles = {(18, 18): "Coast", (21, 18): "Farm", (23, 18): "Hill"}
            hall, above, beside = place(), place(z=-3800), place(x=-10)
            fp.dungeon_places([hall, above, beside], tiles, fp.dungeon_gates(d, fp.landmarks(d)))
            self.assertEqual((hall["region"], hall["name"]), ("Coast", "Ghost · Cave · запад"))
            self.assertEqual((above["region"], beside["region"]), ("Wrong", "Wrong"))

    def test_pair_and_script(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            write(d, "teleporters/others/AncientRooms.xml", """<list>
                <npc id="2"><location x="-70000" y="220" z="-200" /></npc>
                <npc id="1"><location x="100" y="200" z="-6000" /></npc>
            </list>""")
            script = """    POINTS.put(FIRST, new Location(87500, -1000, 500));
    POINTS.put(SECOND, new Location(100, 220, -10000));"""
            write(d, "scripts/ai/areas/DeepTemple/Warp/MirrorTeleporters.java", script)
            write(d, "scripts/ai/areas/Forest/Warp/ManyTeleporters.java", script + """
    POINTS.put(THIRD, new Location(100, 300, -12000));""")
            marks = fp.dungeon_gates(d, fp.landmarks(d))
            self.assertEqual(len(marks), 2)
            ruins = place(name="Town Monster Spawns · юг")
            temple = place(z=-11000, name="Chapel Guard")
            fp.dungeon_places([ruins, temple], {(17, 18): "Sea", (22, 17): "Hill"}, marks)
            self.assertEqual((ruins["region"], ruins["name"]), ("Sea", "Ancient Rooms"))
            self.assertEqual((temple["region"], temple["name"]), ("Hill", "Chapel Guard · Deep Temple"))

    def test_names_and_regions(self):
        for cid, count in (("ct26_highfive", 29), ("interlude", 31), ("epilogue", 29), ("classic_tales", 0), ("ess_crow", 0)):
            with self.subTest(cid=cid):
                data = ROOT / "phantoms" / cid / "dist/game/data/L2HubHuntSpots.xml"
                spots = [s.attrib for s in ET.parse(data).iter("spot")]
                temple = [s for s in spots if "Pagan Temple" in s["name"]]
                self.assertEqual(len(temple), count)
                self.assertEqual(sum(s.get("interior") == "true" for s in spots), count + 5)
                self.assertTrue(all(s["region"] == "Rune" and s.get("interior") == "true" for s in temple))
                halls = [s for s in spots if "Elven Ruins" in s["name"] and int(s["z"]) < -6000]
                self.assertEqual(len(halls), 5)
                self.assertTrue(all(s["region"] == "TalkingIsland" and s.get("interior") == "true" for s in halls))
                if cid == "ct26_highfive":
                    maluk = [s for s in spots if s["name"].startswith("Maluk")]
                    self.assertEqual(len(maluk), 25)
                    for s in maluk:
                        self.assertIn("Lair" if int(s["level"]) == 85 else "Dragon Valley", s["name"])
                    self.assertEqual(sum(s["region"] == "DwarvenTerritory" and int(s["level"]) >= 45 for s in spots), 18)
