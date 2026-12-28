# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Нашествие эльпи: с кролика — столько же, сколько с обычного моба уровня убийцы (автор, 2026-12-26: «очень много дают ништяков и на первых уровнях подняться по баблу очень быстро»).
Было 57 млн аден за нашествие, если сдать всё NPC. Таблица и код — из самого патча; цены — из датапака L2HUB_TEST_SERVERS или servers."""
import os
import re
import statistics
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

try:
    from .test_party_roles import run_java
except ImportError:
    from test_party_roles import run_java

ROOT = Path(__file__).resolve().parents[2]
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
CHRONICLES = ("ct26_highfive", "epilogue", "interlude")
SHARE = {"SOULSHOTS": 0.65, "SPIRITSHOTS": 0.65, "POTIONS": 0.2, "EXTRAS": 0.15}
# Кристаллы, блессед-свитки, кодексы и книги гигантов: дорого на любом уровне.
RICH = {1458, 1459, 1460, 1461, 1462, 1538, 3936, 6387, 6622, 1540}


def script(cid):
    """Новая сторона куска скрипта."""
    text = (ROOT / f"patches/{cid}/0766-elpies-level-drop.patch").read_bytes().decode("utf-8").replace("\r\n", "\n")
    text = text[text.index("+++ b/dist/game/data/scripts/custom/events/Elpies/Elpies.java"):]
    return "\n".join(line[1:] for line in text.split("\n") if line[:1] in ("+", " ") and not line.startswith("+++"))


def table(code, name):
    row = re.search(rf"\[\] {name} = \{{(.*)\}};", code)[1]
    return [tuple(map(int, part.split(","))) for part in re.findall(r"\{\s*([\d, ]+?)\s*\}", row)] or [int(x) for x in row.split(",")]


def prices(cid):
    result = {}
    for path in (SERVERS / cid / "server/game/data/stats/items").rglob("*.xml"):
        for item in ET.parse(path).getroot().iter("item"):
            values = {s.get("name"): s.get("val") for s in item.iter("set")}
            for key in ("price", "is_sellable"):
                if item.find(key) is not None:
                    values[key] = item.find(key).text
            result[int(item.get("id"))] = int(values.get("price") or 0) / 2 if values.get("is_sellable", "true") == "true" else 0
    return result


def adena(cid):
    """Уровень → сколько адены в среднем даёт обычный моб, медиана по мобам."""
    result = {}
    for path in (SERVERS / cid / "server/game/data/stats/npcs").glob("*.xml"):
        for npc in ET.parse(path).getroot().iter("npc"):
            if npc.get("type") == "Monster":
                for group in npc.iter("group"):
                    for item in group.iter("item"):
                        if item.get("id") == "57":
                            value = (float(item.get("min")) + float(item.get("max"))) / 2 * float(item.get("chance")) / 100 * float(group.get("chance")) / 100
                            result.setdefault(int(npc.get("level")), []).append(value)
    return {level: statistics.median(values) for level, values in result.items()}


class ElpiesDropTest(unittest.TestCase):
    def test_worth_a_mob(self):
        """Ни на одной ступени кролик не дороже двух обычных мобов её середины, и на каждой что-то стоит."""
        for cid in CHRONICLES:
            if not (SERVERS / cid / "server/game/data/stats/items").is_dir():
                self.skipTest("нет собранного сервера " + cid)
            code, price, mob = script(cid), prices(cid), adena(cid)
            levels = table(code, "LEVELS")
            for shots in ("SOULSHOTS", "SPIRITSHOTS"):
                for tier, low in enumerate(levels):
                    value = 0
                    for name in (shots, "POTIONS", "EXTRAS"):
                        rows = table(code, name)
                        self.assertEqual(len(rows), len(levels), name)
                        item, least, most = rows[tier]
                        self.assertIn(item, price, f"{cid}: нет предмета {item}")
                        self.assertNotIn(item, RICH)
                        self.assertTrue(0 < least <= most)
                        value += SHARE[name] * price[item] * (least + most) / 2
                    middle = (low + (levels + [82])[tier + 1]) // 2
                    near = statistics.median([mob[x] for x in range(middle - 2, middle + 3) if x in mob])
                    with self.subTest(cid, shots=shots, level=low, value=round(value), mob=round(near)):
                        self.assertLess(value, 2.0 * near)
                        self.assertGreater(value, 0.2 * near)

    def test_code(self):
        """Одна вещь с кролика, по уровню и классу убийцы; прежние таблицы не зовутся."""
        for cid in CHRONICLES:
            code = script(cid)
            self.assertNotIn("DROPLIST", code)
            self.assertNotIn("кристаллы!", code)
            fields = "\n".join(line for line in code.split("\n") if re.search(r"static final int(\[\])* (LEVELS|SOULSHOTS|SPIRITSHOTS|POTIONS|EXTRAS|REVITA_POP) ", line))
            start = code.index("\tprivate void dropItem(Npc mob, Player player)")
            java = WORLD.replace("/*fields*/", fields).replace("/*method*/", code[start:code.index("\n\t}\n", start) + 3]).replace("POP_AT", "98" if "REVITA_POP" in code else "100")
            run_java(self, "Check", java)


WORLD = r"""
import java.util.*;
class Check {
    /*fields*/
    static int roll; static final List<int[]> fell = new ArrayList<>();
    static int getRandom(int n) { return roll; } static int getRandom(int a, int b) { return b; }
    /*method*/
    static int[] kill(int level, boolean mage, int chance) { roll = chance; fell.clear(); new Check().dropItem(new Npc(), new Player(level, mage)); if (fell.size() != 1) throw new AssertionError("вещей " + fell.size()); return fell.get(0); }
    static void is(int want, int got, String why) { if (want != got) throw new AssertionError(why + ": " + got + " вместо " + want); }
    public static void main(String[] args) {
        is(1835, kill(1, false, 0)[0], "новичок"); is(10, kill(9, false, 64)[1], "до десятого мало"); is(35, kill(10, false, 0)[1], "с десятого больше"); is(2509, kill(15, true, 0)[0], "маг");
        is(1463, kill(20, false, 0)[0], "D"); is(1464, kill(51, false, 0)[0], "C"); is(1465, kill(52, false, 0)[0], "B"); is(1466, kill(75, false, 0)[0], "A"); is(2514, kill(85, true, 0)[0], "S");
        is(1060, kill(15, true, 65)[0], "зелье"); is(736, kill(15, true, 85)[0], "свиток"); is(735, kill(80, true, 97)[0], "скорость");
        if (POP_AT < 100) is(20034, kill(5, false, 98)[0], "ревита-поп");
    }
}
class Npc { void dropItem(Player p, int id, long count) { Check.fell.add(new int[] {id, (int) count}); } }
class Player { final int level; final boolean mage; Player(int l, boolean m) { level = l; mage = m; } int getLevel() { return level; } boolean isMageClass() { return mage; } }
"""


if __name__ == "__main__":
    unittest.main()
