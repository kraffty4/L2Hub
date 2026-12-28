# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Проверка премии чемпиона после объединения групп и отдельных предметов."""
import unittest
import xml.etree.ElementTree as ET

if __package__:
    from .test_party_roles import ROOT, method, run_java
    from .test_elpies_drop import SERVERS
else:
    from test_party_roles import ROOT, method, run_java
    from test_elpies_drop import SERVERS


PATCH = ROOT / "patches/ct26_highfive/0769-champion-drop-once.patch"
DATA = SERVERS / "ct26_highfive/server/game/data/stats/npcs"


class ChampionDropTest(unittest.TestCase):
    def test_tables(self):
        """У 22320 есть оба типа обычного дропа, у 22651 только группы. Спойл есть у обоих."""
        if not DATA.is_dir():
            self.skipTest("Нужен датапак High Five")
        for number, expected in ((22320, (3, 1, 3)), (22651, (10, 0, 3)), (18352, (0, 1, 0))):
            start = number // 100 * 100
            root = ET.parse(DATA / f"{start:05d}-{start + 99:05d}.xml")
            lists = root.find(f"./npc[@id='{number}']/dropLists")
            self.assertEqual(tuple(len(lists.findall(k)) for k in ("drop/group", "drop/item", "spoil/item")), expected)

    def test_one_roll(self):
        lines = PATCH.read_text(encoding="utf-8").splitlines()
        self.assertEqual(sum(line.startswith("-") and "CHAMPION_REWARD_LOWER_LEVEL_ITEM_CHANCE" in line for line in lines), 2)
        code = "\n".join(line[1:] for line in lines if line.startswith((" ", "+")) and not line.startswith("+++"))
        self.assertEqual(code.count("CHAMPION_REWARD_LOWER_LEVEL_ITEM_CHANCE"), 1)
        calc = method(code, "public List<ItemHolder> calculateDrops(")
        calc = calc.replace("org.l2jmobius.gameserver.config.custom.", "")
        run_java(self, "Check", WORLD.replace("/*CODE*/", calc))
        for old, broken in (("!seeded && victim.isChampion()", "victim.isChampion()"),
                            ("drops.addAll(rewards);", "drops.addAll(rewards); drops.addAll(rewards);"),
                            ("Rnd.get(100) < chance", "Rnd.get(100) <= chance"),
                            ("return calculateUngroupedDrops(dropType, victim, killer);",
                             "return calculateDrops(DropType.DROP, victim, killer);")):
            self.assertEqual(calc.count(old), 1)
            with self.subTest(old=old), self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                run_java(self, "Check", WORLD.replace("/*CODE*/", calc.replace(old, broken)))


WORLD = r"""
import java.util.*;
class Check {
    List<DropGroupHolder> _dropGroups;
    List<DropHolder> _dropListDeath, _dropListSpoil;
    boolean empty;
    static final ItemHolder coin = new ItemHolder(40001, 250), other = new ItemHolder(123, 3);
    static final ItemHolder adena = new ItemHolder(57, 90), seal = new ItemHolder(6361, 1);
    static final ItemHolder stack = new ItemHolder(17, 4), spoil = new ItemHolder(33, 1);
    /*CODE*/
    List<ItemHolder> calculateGroupDrops(Creature victim, Creature killer) {
        return empty ? null : new ArrayList<>(List.of(adena, stack));
    }
    List<ItemHolder> calculateUngroupedDrops(DropType kind, Creature victim, Creature killer) {
        if (kind == DropType.SPOIL) return new ArrayList<>(List.of(spoil));
        return empty ? null : new ArrayList<>(List.of(seal, stack));
    }
    ItemHolder calculateGroupDrop(DropGroupHolder g, DropHolder d, Creature v, Creature k, double chance) {
        assert d.getItemId() == 57;
        return adena;
    }
    void check(DropType type, Creature v, Creature k, int expectedRolls, ItemHolder... want) {
        Rnd.calls = 0;
        var got = calculateDrops(type, v, k);
        assert Rnd.calls == expectedRolls : "число бросков " + Rnd.calls;
        assert got == null ? want.length == 0 : got.equals(List.of(want)) : "список " + got;
    }
    void test() {
        final DropType drop = DropType.DROP, sweep = DropType.SPOIL;
        final Creature victim = new Creature(), killer = new Creature();
        victim.tier = new Tier(List.of(coin, other));
        _dropListSpoil = List.of(new DropHolder(33));
        check(drop, victim, killer, 0);
        check(sweep, victim, killer, 0, spoil);
        _dropListDeath = List.of(new DropHolder(6361));
        check(drop, victim, killer, 1, seal, stack, coin, other);
        _dropGroups = List.of(new DropGroupHolder(List.of(new DropHolder(57))));
        check(drop, victim, killer, 1, adena, stack, seal, stack, coin, other);
        check(sweep, victim, killer, 0, spoil);
        victim.seeded = true;
        check(drop, victim, killer, 0, adena, seal);
        check(sweep, victim, killer, 0, spoil);
        victim.seeded = false;
        killer.level++;
        check(drop, victim, killer, 1, adena, stack, seal, stack);
        killer.level -= 2;
        Rnd.value = 40;
        check(drop, victim, killer, 1, adena, stack, seal, stack);
        Rnd.value = 39;
        check(drop, victim, killer, 1, adena, stack, seal, stack, coin, other);
        _dropListDeath = null;
        check(drop, victim, killer, 1, adena, stack, coin, other);
        empty = true;
        check(drop, victim, killer, 1, coin, other);
        L2HubX10Config.ADENA_ALWAYS_DROP = true;
        check(drop, victim, killer, 1, adena, coin, other);
        victim.seeded = true;
        check(drop, victim, killer, 0, adena);
        victim.seeded = false;
        victim.tier = new Tier(List.of());
        check(drop, victim, killer, 0, adena);
        victim.tier = null;
        check(drop, victim, killer, 0, adena);
        check(sweep, victim, killer, 0, spoil);
    }
    public static void main(String[] args) { new Check().test(); }
}
class Rnd {
    static int calls, value;
    static int get(int bound) { assert bound == 100; calls++; return value; }
}
class ChampionMonstersConfig {
    static final int CHAMPION_REWARD_HIGHER_LEVEL_ITEM_CHANCE = 40;
    static final int CHAMPION_REWARD_LOWER_LEVEL_ITEM_CHANCE = 0;
}
class L2HubX10Config { static boolean ADENA_ALWAYS_DROP; }
enum DropType { DROP, SPOIL }
record ItemHolder(int getId, long getCount) {}
record DropHolder(int getItemId) {}
record DropGroupHolder(List<DropHolder> getDropList) {}
record Tier(List<ItemHolder> rewardItems) {}
class Creature {
    Tier tier;
    int level = 81;
    boolean seeded;
    int getLevel() { return level; }
    boolean isChampion() { return tier != null; }
    Tier getChampionTier() { return tier; }
    boolean isMonster() { return true; }
    boolean isRaid() { return false; }
    boolean isSeeded() { return seeded; }
    Creature asMonster() { return this; }
    Creature asNpc() { return this; }
    Creature getVariables() { return this; }
    boolean getBoolean(String s, boolean fallback) { return fallback; }
}
"""


if __name__ == "__main__":
    unittest.main()
