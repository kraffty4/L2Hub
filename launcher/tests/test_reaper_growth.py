# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Танатос растёт вместе с миром, но не выше потолка своей хроники (docs/PHANTOMS.md, 4.45)."""
import re
import unittest
import xml.etree.ElementTree as ET

from tests.test_free_buffs import CORE, JAVA, ROOT, java, method

THANATOS = (CORE / "PhantomThanatos.java").read_text(encoding="utf-8").replace("\r\n", "\n")
MODS = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")
# Хроники, где вещи выше S есть; у остальных комплект один на все уровни.
HIGH = ("ct26_highfive", "epilogue")
NEEDS = {"S": 76, "S80": 80, "S84": 84}


def reaper(chronicle):
    root = ET.parse(ROOT / "phantoms" / chronicle / "dist/game/data/L2HubPhantoms.xml").getroot()
    return next(p for p in root.iter("phantom") if p.get("kind") == "reaper")


class ReaperGrowth(unittest.TestCase):
    @unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
    def test_level(self):
        java("Grow", r"""
import java.util.*;public class Grow{static final int MIN_LEVEL=76,WORLD_TOP=10;
""" + method(THANATOS, "static int worldLevel(") + r"""
static List<Integer> world(int... pairs){final List<Integer> all=new ArrayList<>();for(int i=0;i<pairs.length;i+=2)all.addAll(Collections.nCopies(pairs[i],pairs[i+1]));Collections.shuffle(all,new Random(1));return all;}
public static void main(String[] a){
assert worldLevel(List.of(),76,85)==76:"мир пуст";assert worldLevel(world(900,40,3,70),76,85)==76:"молодой мир — нижний уровень";
assert worldLevel(world(900,60,53,84),76,85)==84;assert worldLevel(world(900,60,1,85),76,85)==76:"одиночка его не поднимет";assert worldLevel(world(20,78,5,85),76,85)==82;
assert worldLevel(world(3,85),76,85)==85:"охотников меньше десяти";
// Потолки хроник: Interlude 80, High Five и Epilogue 85, Classic 90, Essence 98-99; на сервере с низким потолком — он сам.
for(int max:new int[]{80,85,90,99})assert worldLevel(world(50,99),76,max)==max&&worldLevel(world(50,30),76,max)==76:max;assert worldLevel(world(50,70),76,60)==60;
// Мир с историей: взрослый бывает и сорокового.
assert worldLevel(world(900,30),40,85)==40&&worldLevel(world(20,52),40,85)==52;}}
""")

    def test_same_level_everywhere(self):
        """Уровень зашит в одном месте: выход, вещи, споты и охота считаются от него."""
        for name in ("PhantomThanatos", "PhantomRaid", "PhantomPk", "PhantomSpeech"):
            text = (CORE / f"{name}.java").read_text(encoding="utf-8")
            self.assertNotRegex(text, r"\bHUNT_LEVEL\b|\bSPOT_MAX\b|Танатос[^\"]*70\+", name)
        self.assertIn("(player.getLevel() >= level)", (CORE / "PhantomRaid.java").read_text(encoding="utf-8"))
        self.assertIn("ExperienceData.getInstance().getMaxLevel() - 1", method(THANATOS, "private static int maxLevel("))
        for chronicle in MODS:  # предел сабкласса у каждой хроники свой, и метод есть у всех
            compat = (ROOT / "phantoms" / chronicle / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java").read_text(encoding="utf-8")
            self.assertIn("static void raiseSubClass(Player player, int classIndex, int level)", compat, chronicle)

    def test_keeps_level_and_chest(self):
        """Тело выше предела сабкласса не падает на 80-й от опыта за задетого моба, а нагрудник S80 — своей категории класса."""
        appear = method(THANATOS, "private void appear(")
        listen = appear.index("EventType.ON_PLAYABLE_EXP_CHANGED")
        self.assertIn("new TerminateReturn(true, true, true)", appear[listen:listen + 200])
        for built in ("PhantomOutfit.wearBody(", "PhantomOutfit.build("):  # раньше сборки он не дал бы поставить и сам уровень
            self.assertLess(appear.index(built), listen)
        self.assertIn("me.removeListener(_expListener)", method(THANATOS, "private void leave("))
        generator = (ROOT / "tools/fake_players.py").read_text(encoding="utf-8")
        parts = generator[generator.index("def reaper_parts("):generator.index("gears = []")]
        self.assertEqual(parts.count('label, who, kit_["shield"])'), 2)
        for call in ('reaper_parts(kit, name, gr, low, r["chain"][-1])', "gr, low, chain[-1])"):
            self.assertIn(call, generator)

    def test_gear(self):
        """Вещи — не старше своего уровня: на Interlude, Classic и Essence только S, на High Five и Epilogue ещё S80 и S84."""
        for chronicle in MODS:
            with self.subTest(chronicle):
                him = reaper(chronicle)
                tiers = [(g.get("grade"), int(g.get("minLevel"))) for g in him.iter("gear")]
                want = [("S", 76), ("S80", 80), ("S84", 84)] if chronicle in HIGH else [("S", 76)]
                self.assertEqual(tiers, want)
                kits = {}
                for body in him.iter("body"):
                    kits.setdefault(body.get("kit"), []).append(body)
                self.assertGreaterEqual(len(kits), 8)
                for kit, sets in kits.items():
                    self.assertEqual([int(b.get("minLevel", 76)) for b in sets], [level for _, level in want], kit)
                    self.assertEqual(len({b.get("classes") for b in sets}), 1, kit)
                    self.assertEqual(len({b.get("rhand") for b in sets}), len(want), kit)
                    for body in sets:
                        self.assertTrue(all(int(body.get(slot, 0)) > 0 for slot in ("rhand", "chest", "neck", "ear", "ring", "shots")), kit)

    def test_order_of_bodies(self):
        """Номер тела лежит в базе: старшие комплекты не сдвигают его."""
        for chronicle in MODS:
            seen = []
            for body in reaper(chronicle).iter("body"):
                if body.get("minLevel") is None:
                    seen.append(body.get("kit"))
            wanted = [k for k in re.findall(r'dict\(kit="(\w+)", chain=\[\d+, \d+\]\)', (ROOT / "tools/fake_players.py").read_text(encoding="utf-8")) if k in seen]
            self.assertEqual(seen, wanted, chronicle)


if __name__ == "__main__":
    unittest.main()
