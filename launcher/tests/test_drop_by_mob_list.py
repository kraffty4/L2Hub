# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Выбор предмета в группе и оба места учёта лимита, без установки сервера."""
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes, paths

if __package__:
    from .test_party_roles import ROOT, run_java
else:
    from test_party_roles import ROOT, run_java


PATCH = ROOT / "patches/ct26_highfive/0772-mob-drop-list.patch"


def fragment(src, start, stop):
    i = src.index(start)
    return src[i:src.index(stop, i)]


def probe():
    """Реальные условия допуска, выбора, вытеснения и учёта из двух циклов NpcTemplate."""
    lines = PATCH.read_text(encoding="utf-8").splitlines()
    src = "\n".join(line[1:] for line in lines if line.startswith((" ", "+")) and not line.startswith("+++"))
    first, second = src.split("final List<DropHolder> dropList =")
    code = WORLD
    for marker, part in (("GROUP", first), ("SINGLE", second)):
        code = code.replace(f"/*{marker}_SCOPE*/", fragment(part, "final boolean byList", "\n"))
        code = code.replace(f"/*{marker}_ITEM*/", fragment(part, "final boolean outsideLimit", "\n"))
        code = code.replace(f"/*{marker}_FULL*/", fragment(part, "if (!outsideLimit", "\n"))
        code = code.replace(f"/*{marker}_COUNT*/", fragment(part, "final Float itemChance", "calculatedDrops.add(drop);"))
    code = code.replace("/*ROLL*/", fragment(first, "double groupRoll", "\n"))
    code = code.replace("/*SELECT*/", fragment(first, "final double groupItemChance", "final boolean outsideLimit"))
    code = code.replace("/*CALL*/", fragment(first, "final ItemHolder drop = calculateGroupDrop(", "\n"))
    return code.replace("/*SUCCESS*/", fragment(second, "if (selected ||", "\n"))


class DropByMobListTest(unittest.TestCase):
    def test_defaults(self):
        patch = PATCH.read_text(encoding="utf-8")
        self.assertIn("+DropByMobList = False\n", patch)
        self.assertIn('DROP_BY_MOB_LIST = config.getBoolean("DropByMobList", false);', patch)
        self.assertIn("calculateGroupDrop(false, adena, victim, killer, 100)", patch)
        self.assertEqual(patch.count("+\t\t\t\tdouble groupRoll = -1;\n \t\t\t\ttotalChance = 0;"), 1)

    def test_rates_switch(self):
        """Только High Five с новым ключом. Готовые режимы его сбрасывают, сценарии мира сохраняют."""
        sid = "drop-by-mob-list"
        profile = {"id": "h5_test", "chronicle": "ct26_highfive", "type": "mobius", "server": "test"}
        other = dict(profile, chronicle="interlude")
        table = modes.table()
        switch = next(s for s in table["switches"] if s["id"] == sid)
        self.assertEqual((switch["file"], switch["key"], switch["restart"]), ("Rates.ini", "DropByMobList", "game"))
        self.assertFalse(switch["bulk"])
        pages = [p["id"] for p in modes.pages(profile) for sub in p["subs"] if sid in sub.get("ids", [])]
        self.assertEqual(pages, ["mode"])
        self.assertFalse(any(sid in sub.get("ids", []) for page in modes.pages(other) for sub in page["subs"]))
        self.assertNotIn(sid, json.loads((paths.PACKAGE / "world_recipes.json").read_bytes())["switches"])
        for key in ("title", "note"):
            self.assertNotIn("лимит", switch[key].lower())
            en = (paths.UI / "i18n/en.js").read_text(encoding="utf-8")
            self.assertTrue(json.loads(en.split("= ", 1)[1].strip().rstrip(";"))[switch[key]])

        with tempfile.TemporaryDirectory() as tmp, patch.object(paths, "HOME", Path(tmp)), \
                patch.object(paths, "BACKUPS", Path(tmp) / "backups"), patch.object(modes.gmshop, "set_mode_grades"):
            ini = Path(tmp) / "test/game/config/Rates.ini"
            ini.parent.mkdir(parents=True)
            old = b"\xef\xbb\xbfDropMaxOccurrencesNormal = 2\r\n"
            ini.write_bytes(old)
            with self.assertRaises(ValueError):
                modes.set_switch(profile, sid, True)
            self.assertEqual(ini.read_bytes(), old)
            normal = old + b"DropByMobList = False\r\n"
            ini.write_bytes(normal)
            self.assertFalse(modes._present(other, switch))
            for mode in table["modes"]:
                with self.subTest(mode=mode["id"]):
                    modes.set_switch(profile, sid, True)
                    self.assertEqual(ini.read_bytes(), old + b"DropByMobList = True\r\n")
                    modes.apply_mode(profile, mode["id"])
                    self.assertEqual(ini.read_bytes(), normal)
            self.assertIn(normal, [p.read_bytes() for p in paths.BACKUPS.rglob("Rates.ini")])

    def test_selection_and_limit(self):
        src = probe()
        run_java(self, "Check", src)
        for old, broken in (("groupRoll < 0", "true"),
                            ("groupRoll >= groupItemChance", "groupRoll > groupItemChance"),
                            ("selected || ((", "false || (("),
                            ("!victim.isRaid()", "true"),
                            ("(dropType == DropType.DROP)", "true"),
                            ("!outsideLimit && (dropOccurrenceCounter", "(dropOccurrenceCounter"),
                            ("!outsideLimit && ((", "((")):
            with self.subTest(old=old):
                self.assertIn(old, src)
                with self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                    run_java(self, "Check", src.replace(old, broken))


WORLD = r"""
import java.util.*;
class Check {
    enum DropType { DROP, SPOIL }
    record Creature(boolean isMonster, boolean isRaid) {}
    record ItemHolder(int id) {}
    record DropHolder(int getItemId, double getChance) {}
    record Group(double getChance) {}
    record ItemData(boolean hasExImmediateEffect) {
        static ItemData getInstance() { return new ItemData(false); }
        ItemData getTemplate(int id) { return new ItemData(id == 8600); }
    }
    static class RatesConfig {
        static boolean DROP_BY_MOB_LIST;
        static final Map<Integer,Float> RATE_DROP_CHANCE_BY_ID = Map.of(57, 1f);
    }
    static class Inventory { static final int ADENA_ID = 57; }
    static class Rnd {
        static int calls;
        static double value;
        static double nextDouble() { ++calls; return value; }
    }
    static final Creature monster = new Creature(true, false), boss = new Creature(true, true), npc = new Creature(false, false);
    static final DropType DROP = DropType.DROP, SPOIL = DropType.SPOIL;

    static ItemHolder calculateGroupDrop(boolean selected, DropHolder dropItem, Creature victim, Creature killer, double chance) {
        /*SUCCESS*/ return new ItemHolder(dropItem.getItemId());
        return null;
    }
    // Две строки весом 25 и 75 с общим шансом 50%. Проверяем и провал по разнице уровней.
    static int pick(Creature victim, double rateChance, double value, boolean rejectFirst, int calls) {
        /*GROUP_SCOPE*/
        Creature killer = monster;
        Rnd.value = value;
        Rnd.calls = 0;
        Group group = new Group(50);
        /*ROLL*/
        double totalChance = 0;
        int id = 0;
        GROUP_DROP: for (DropHolder dropItem : List.of(new DropHolder(1,25), new DropHolder(2,75))) {
            totalChance = (rateChance == 1 ? totalChance : 0) + dropItem.getChance();
            /*SELECT*/
            if (rejectFirst && dropItem.getItemId() == 1) continue GROUP_DROP;
            /*CALL*/
            if (drop != null) {
                id = drop.id();
                if (rateChance == 1) break;
            }
        }
        assert Rnd.calls == calls : "бросков " + Rnd.calls;
        return id;
    }
    // Попытка вытеснения при исчерпанном лимите и списание места после успеха.
    static void limit(Creature victim, DropType dropType, int itemId, boolean free, boolean single) {
        DropHolder dropItem = new DropHolder(itemId, 70);
        ItemHolder drop = new ItemHolder(itemId);
        List<ItemHolder> randomDrops = new ArrayList<>(), calculatedDrops = new ArrayList<>();
        int dropOccurrenceCounter = 0;
        boolean evict = false;
        if (single) {
            /*SINGLE_SCOPE*/
            /*SINGLE_ITEM*/
            /*SINGLE_FULL*/ evict = true;
            dropOccurrenceCounter = 1;
            /*SINGLE_COUNT*/
        } else {
            double groupItemChance = 70, rateChance = 1;
            ItemData item = ItemData.getInstance().getTemplate(itemId);
            /*GROUP_SCOPE*/
            /*GROUP_ITEM*/
            /*GROUP_FULL*/ evict = true;
            dropOccurrenceCounter = 1;
            /*GROUP_COUNT*/
        }
        assert evict == !free : "вытеснение " + itemId;
        assert (dropOccurrenceCounter == 1) == free : "места " + itemId;
        assert randomDrops.isEmpty() == free : "очередь " + itemId;
    }
    public static void main(String[] args) {
        assert pick(monster, 1, .2, false, 2) == 2;
        for (boolean single : List.of(false, true)) limit(monster, DROP, 57, false, single);
        RatesConfig.DROP_BY_MOB_LIST = true;
        assert pick(monster, 1, 0, false, 1) == 1;
        assert pick(monster, 1, .125, false, 1) == 2;
        assert pick(monster, 1, .49999, false, 1) == 2;
        assert pick(monster, 1, .50, false, 1) == 0;
        assert pick(monster, 1, .05, true, 1) == 0;
        assert pick(monster, 2, .20, false, 2) == 2;
        assert pick(boss, 1, .20, false, 2) == 2;
        assert pick(npc, 1, .20, false, 2) == 2;
        for (boolean single : List.of(false, true)) {
            for (int id : List.of(57, 8600, 1868)) {
                limit(monster, DROP, id, id != 1868, single);
                limit(boss, DROP, id, false, single);
                limit(npc, DROP, id, false, single);
                if (single) limit(monster, SPOIL, id, false, true);
            }
        }
    }
}
"""
