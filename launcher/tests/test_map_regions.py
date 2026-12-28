# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Клетки карты: у каждой, где кто-то живёт, один город (патч 0799). Восток острова Душ числили за собой и камаэли, и тёмные эльфы, сервер брал тёмных: погибший камаэль вставал на другом материке.

Сервер кладёт регионы в HashMap и раздаёт клетки в её порядке, побеждает последний, — здесь тот же порядок. Без исходников Mobius на этой машине проверяются только сами патчи."""
import collections
import os
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

try:
    from .test_hunter_market_chat import method, run_java
except ImportError:
    from test_hunter_market_chat import method, run_java

ROOT = Path(__file__).resolve().parents[2]
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS", ROOT / "servers"))
PATCH = "0799-map-tiles-one-owner.patch"


def datapack(chronicle):
    return next((d for d in (SERVERS / chronicle).glob("L2J_*/dist/game/data") if (d / "mapregion").is_dir()), None)


def cuts(chronicle):
    """Что патчи хроники убирают из mapregion: {(файл, строка)}. Исходники могли собрать и до патча."""
    gone = set()
    for patch in sorted((ROOT / "patches" / chronicle).glob("*.patch")):
        for part in re.split(r"(?m)^diff --git ", patch.read_text(encoding="utf-8"))[1:]:
            name = re.match(r"a/dist/game/data/mapregion/(\S+)", part)
            if name:
                gone |= {(name[1], row[1:].strip()) for row in part.split("\n") if row.startswith("-") and not row.startswith("---")}
    return gone


def regions(data, gone=frozenset()):
    """{имя: (номер города, первая точка возврата, клетки)} — как прочёл бы сервер после патчей."""
    found = {}
    for f in sorted((data / "mapregion").glob("*.xml")):
        text = "\n".join(row for row in f.read_text(encoding="utf-8").split("\n") if (f.name, row.strip()) not in gone)
        for r in ET.fromstring(text.encode("utf-8")).iter("region"):
            home = next((tuple(int(p.get(k)) for k in "XYZ") for p in r.iter("respawnPoint") if not any(p.get(k) for k in ("isChaotic", "isOther", "isBanish"))), None)
            found[r.get("name")] = (int(r.get("locId")), home, [(int(m.get("X")), int(m.get("Y"))) for m in r.iter("map")])
    return found


def owners(found):
    """{клетка: регион} в порядке HashMap сервера."""
    def bucket(name):
        h = 0
        for c in name:
            h = (31 * h + ord(c)) & 0xFFFFFFFF
        return (h ^ (h >> 16)) & (size - 1)
    size = 16
    while size * 0.75 < len(found):
        size *= 2
    return {tile: name for name in sorted(found, key=bucket) for tile in found[name][2]}


def tile(x, y):
    return (x >> 15) + 20, (y >> 15) + 18


def spawned(data):
    """{клетка: {файл спавна: точек}}; у территории — её центр."""
    tiles = collections.defaultdict(collections.Counter)
    for f in (data / "spawns").rglob("*.xml"):
        for spawn in re.findall(r"<spawn\b.*?</spawn>", re.sub(r"<!--.*?-->", "", f.read_text(encoding="utf-8", errors="replace"), flags=re.S), re.S):
            nodes = [tuple(map(int, n)) for n in re.findall(r'<node[^>]*?\bx="(-?\d+)"[^>]*?\by="(-?\d+)"', spawn, re.I)]
            for npc in re.findall(r"<npc\s+([^>]*)>", spawn):
                a = dict(re.findall(r'(\w+)="([^"]*)"', npc))
                at = (int(a["x"]), int(a["y"])) if "x" in a and "y" in a else nodes and (sum(x for x, _ in nodes) // len(nodes), sum(y for _, y in nodes) // len(nodes))
                if at:
                    tiles[tile(*at)][f.stem] += 1
    return tiles


class MapRegionsTest(unittest.TestCase):
    def data(self, chronicle):
        return datapack(chronicle) or self.skipTest("нет исходников " + chronicle)

    def test_patch(self):
        for chronicle in ("ct26_highfive", "epilogue"):
            self.assertEqual({row for row in cuts(chronicle)}, {("darkelf_town.xml", '<map X="17" Y="19" />'), ("gludin_town.xml", '<map X="16" Y="20" />'), ("orc_town.xml", '<map X="19" Y="16" />')}, chronicle)
            raw = (ROOT / "patches" / chronicle / PATCH).read_bytes()
            self.assertIn(b'-\t\t<map X="17" Y="19" />\r\n', raw, "файлы датапака в CRLF")

    def test_isle_of_souls_returns_to_its_village(self):
        for chronicle in ("ct26_highfive", "epilogue"):
            with self.subTest(chronicle):
                data = self.data(chronicle)
                found = regions(data, cuts(chronicle))
                own = owners(found)
                isle = [t for t, files in spawned(data).items() if files["IsleOfSouls"]]
                self.assertEqual(sorted(isle), [(16, 19), (16, 20), (17, 19)])
                self.assertEqual({own[t] for t in isle}, {"kamael_town"})
                self.assertEqual(own[19, 16], "rune_town", "Языческий храм — у Руны")

    def test_nobody_lives_on_a_disputed_tile(self):
        for chronicle in ("ct26_highfive", "epilogue"):
            with self.subTest(chronicle):
                data = self.data(chronicle)
                tiles = collections.Counter(t for _, _, tiles in regions(data, cuts(chronicle)).values() for t in tiles)
                alive = spawned(data)
                self.assertEqual({t: alive[t].most_common(2) for t, n in tiles.items() if n > 1 and alive[t]}, {})

    def test_other_chronicles_guess_right(self):
        """Двойные клетки есть и там, но в живых верх берёт свой: чинить нечего."""
        for chronicle, right in (("interlude", {(19, 16): "rune_town"}), ("classic_tales", {(20, 17): "primeval_island"}), ("ess_crow", {(20, 17): "primeval_island"})):
            with self.subTest(chronicle):
                data = self.data(chronicle)
                found = regions(data, cuts(chronicle))
                own, alive = owners(found), spawned(data)
                tiles = collections.Counter(t for _, _, tiles in found.values() for t in tiles)
                self.assertEqual({t: own[t] for t, n in tiles.items() if n > 1 and alive[t]}, right)

    def test_module_asks_the_zone_first(self):
        """Город, куда вернёт свиток, модуль узнаёт как сервер: зона возврата, потом клетка (раздел 4.252)."""
        town = (CORE / "PhantomReturnTown.java").read_text(encoding="utf-8")
        run_java(self, RETURN + method("HunterOutfit", "static Map<Integer, Long> townGoods(Player player)") + "\n}\n" + town[town.index("final class PhantomReturnTown"):])
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        for line in ("options.put(Decision.TOWN, PhantomReturnTown.name(player));", '"купить в " + PhantomReturnTown.name(player) + "', '": goes to " + PhantomReturnTown.name(player) + " to "'):
            self.assertIn(line, manager)
        for name, who in (("HunterStrategy", "player"), ("Chat", "phantom")):
            self.assertIn(f'FakePlayerBrain.field(sb, "town", PhantomReturnTown.name({who}))', (CORE / f"Phantom{name}.java").read_text(encoding="utf-8"))


CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
RETURN = """
import java.util.*;
import java.util.function.*;
enum Race { HUMAN, ELF, DARK_ELF }
enum TeleportWhereType { TOWN }
class Location { final int x, y; Location(int x, int y) { this.x = x; this.y = y; } int getX() { return x; } int getY() { return y; } }
class Creature { int x, y; int getX() { return x; } int getY() { return y; } int getZ() { return 0; } }
class Player extends Creature { Race race = Race.HUMAN; Race getRace() { return race; } }
class RespawnZone { final Map<Race, String> points = new EnumMap<>(Race.class); Map<Race, String> getAllRespawnPoints() { return points; } String getRespawnPoint(Player p) { return points.get(p.getRace()); } }
class ZoneManager { static final Map<Integer, RespawnZone> ZONES = new HashMap<>(); static ZoneManager getInstance() { return new ZoneManager(); } <T> T getZone(int x, int y, int z, Class<T> type) { return type.cast(ZONES.get(x)); } }
/** Клетка — y, регион назван своим городом. */
class MapRegionData {
    static MapRegionData getInstance() { return new MapRegionData(); }
    String getClosestTownName(Creature c) { return "town" + c.y; } String getMapRegionTown(String name) { return name; } int getMapRegionLocId(int x, int y) { return y; }
    Location getSpawnLocByRegionName(String name) { return new Location(0, Integer.parseInt(name.substring(4))); }
    Location getTeleToLocation(Creature c, TeleportWhereType where) { return new Location(0, c.y); }
}
class Check {
    static Map<String, Map<Integer, Long>> townGoods() { return Map.of("town1", Map.of(1, 10L), "town2", Map.of(2, 20L)); }
    static Player at(int x, int y) { final Player p = new Player(); p.x = x; p.y = y; return p; }
    static void zone(int x, String... towns) { final RespawnZone zone = new RespawnZone(); for (int i = 0; i < towns.length; i++) zone.points.put(Race.values()[i], towns[i]); ZoneManager.ZONES.put(x, zone); }
    public static void main(String[] args) {
        zone(5, "town1", "town1", "town1"); zone(6, "town1", "town2"); zone(7, "town9", "town9", "town9");
        assert PhantomReturnTown.name(at(0, 2)).equals("town2") && PhantomReturnTown.locId(0, 2, 0) == 2 : "зоны нет — по клетке";
        assert PhantomReturnTown.name(at(5, 2)).equals("town1") && PhantomReturnTown.locId(5, 2, 0) == 1 : "зона главнее клетки";
        final Player elf = at(6, 3); elf.race = Race.ELF; assert PhantomReturnTown.name(elf).equals("town2") && PhantomReturnTown.locId(6, 3, 0) == 3 : "каждой расе свой город"; elf.race = Race.DARK_ELF; assert PhantomReturnTown.name(elf).equals("town3") : "про его расу зона молчит";
        final Creature npc = new Creature(); npc.x = 5; npc.y = 2; assert PhantomReturnTown.landing(at(0, 3), npc).y == 1 : "где стоит NPC, а не пешка"; npc.x = 0; assert PhantomReturnTown.landing(at(5, 3), npc).y == 2;
        npc.x = 0; npc.y = 4; assert PhantomReturnTown.square(npc).stream().map(Location::getY).toList().equals(List.of(4)); npc.x = 6; assert Set.copyOf(PhantomReturnTown.square(npc).stream().map(Location::getY).toList()).equals(Set.of(1, 2)) : "у каждой расы своя деревня — обе";
        assert townGoods(at(5, 2)).containsKey(1) && townGoods(at(0, 2)).containsKey(2) : "купит там, куда вернётся"; assert townGoods(at(7, 2)).containsKey(2) : "про тот город неизвестно — ближний"; assert townGoods(at(0, 8)).isEmpty();
    }
"""


if __name__ == "__main__":
    unittest.main()
