# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Кролики High Five. Открытие сундука и убийство эльпи дают одну и ту же награду."""
import re
import statistics
import unittest

if __package__:
    from .test_elpies_drop import ROOT, SERVERS, RICH, adena, prices, script, table
    from .test_party_roles import method, run_java
else:
    from test_elpies_drop import ROOT, SERVERS, RICH, adena, prices, script, table
    from test_party_roles import method, run_java


CID = "ct26_highfive"
PATCH = ROOT / f"patches/{CID}/0768-rabbits-level-drop.patch"


def new_side():
    return "\n".join(line[1:] for line in PATCH.read_text(encoding="utf-8").splitlines()
                     if line.startswith((" ", "+")) and not line.startswith("+++"))


class RabbitsDropTest(unittest.TestCase):
    def test_open(self):
        before, code = script(CID), new_side()
        self.assertIn("dropSupplies(npc, killer);", code)
        self.assertIn("custom.events.Elpies.Elpies.dropSupplies(npc, caster);", code)
        self.assertNotIn("DROPLIST", code)
        fields = "\n".join(line for line in before.splitlines()
                           if re.search(r"static final int(\[\])* (LEVELS|SOULSHOTS|SPIRITSHOTS|POTIONS|EXTRAS|REVITA_POP) ", line))
        original = method(before, "private void dropItem(Npc")
        drop = method(code, "public static void dropSupplies")
        opening = method(code, "public void onSkillSee").replace("custom.events.Elpies.Elpies.", "")
        world = WORLD.replace("/*CODE*/", fields + "\n" + original + drop + opening)
        run_java(self, "Check", world)
        for old, broken in ((" && _npcs.remove(npc)", ""),
                            ("player.getLevel() >= LEVELS", "player.getLevel() > LEVELS"),
                            ("player.isMageClass() ?", "false ?")):
            self.assertIn(old, drop + opening)
            with self.subTest(old=old), self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                run_java(self, "Check", WORLD.replace("/*CODE*/", fields + "\n" + original + (drop + opening).replace(old, broken)))

    def test_price(self):
        if not (SERVERS / CID / "server/game/data/stats/items").is_dir():
            self.skipTest("Нужен датапак High Five")
        code, cost, mobs = script(CID), prices(CID), adena(CID)
        levels = table(code, "LEVELS")
        self.assertEqual(levels, [1, 10, 20, 40, 52, 61, 76])
        pop = int(re.search(r"int REVITA_POP = (\d+)", code)[1])
        for tier, level in enumerate(levels):
            mid = (level + (levels + [82])[tier + 1]) // 2
            near = statistics.median(mobs[i] for i in range(mid - 2, mid + 3) if i in mobs)
            for shot in ("SOULSHOTS", "SPIRITSHOTS"):
                value = 0.02 * cost[pop]
                for name, chance in ((shot, .65), ("POTIONS", .20), ("EXTRAS", .13)):
                    item, low, high = table(code, name)[tier]
                    self.assertNotIn(item, RICH)
                    self.assertTrue(0 < low <= high)
                    value += chance * cost[item] * (low + high) / 2
                with self.subTest(level=level, shot=shot, value=value, mob=near):
                    self.assertTrue(.2 * near < value < 2 * near)


WORLD = r"""
import java.util.*;
import java.util.concurrent.*;

class Check {
    static final int CHEST = 900102;
    static final Skill RABBIT_TORNADO = new Skill(630), RABBIT_MAGIC_EYE = new Skill(629);
    final Set<Npc> _npcs = ConcurrentHashMap.newKeySet();
    boolean _isActive = true;
    int stops;
    void eventStop() { stops++; _isActive = false; }
    static int roll;
    static boolean min;
    static int getRandom(int n) { assert n == 100; return roll; }
    static int getRandom(int a, int b) { return min ? a : b; }
    /*CODE*/
    void cast(Npc n, Player p, Skill skill) { onSkillSee(n, p, skill, List.of(n), false); }
    public static void main(String[] args) throws Exception {
        var game = new Check();
        Npc manager = new Npc(900101), first = new Npc(CHEST), last = new Npc(CHEST);
        Player mage = new Player(85, true), warrior = new Player(1, false);
        Collections.addAll(game._npcs, manager, first, last);
        first.hidden = true;
        game.cast(first, mage, RABBIT_TORNADO);
        assert first.fell.isEmpty();
        game.cast(first, warrior, RABBIT_MAGIC_EYE);
        assert !first.hidden;
        game.cast(first, mage, new Skill(0));
        game.onSkillSee(first, warrior, RABBIT_TORNADO, List.of(last), false);
        game.cast(manager, mage, RABBIT_TORNADO);
        assert first.fell.isEmpty() && manager.fell.isEmpty();
        game.cast(first, warrior, RABBIT_TORNADO);
        game.cast(first, mage, RABBIT_TORNADO);
        assert first.fell.equals(List.of(new Drop(warrior, 1835, 10)));
        assert first.deleted == 1 && game.stops == 0;
        game.cast(last, mage, RABBIT_TORNADO);
        assert last.fell.equals(List.of(new Drop(mage, 2514, 60))) && game.stops == 1;
        Npc late = new Npc(CHEST);
        game._npcs.add(late);
        game.cast(late, warrior, RABBIT_TORNADO);
        assert late.fell.isEmpty();
        for (int level = 1; level <= 85; level++) {
            for (boolean magic : List.of(false, true)) {
                var p = new Player(level, magic);
                for (roll=0; roll<100; roll++) {
                    for (boolean lower : List.of(false, true)) {
                        min = lower;
                        var a = new Check();
                        var elpy = new Npc(1);
                        var chest = new Npc(CHEST);
                        a._npcs.add(chest);
                        a.dropItem(elpy, p);
                        a.cast(chest, p, RABBIT_TORNADO);
                        assert chest.fell.size() == 1 && chest.fell.equals(elpy.fell);
                        assert a.stops == 1 && chest.deleted == 1;
                    }
                }
            }
        }
        roll = 0;
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int n=0; n<100; n++) {
                var race = new Check();
                var chest = new Npc(CHEST);
                Collections.addAll(race._npcs, chest, new Npc(CHEST));
                var barrier = new CyclicBarrier(2);
                var f = pool.submit(() -> { barrier.await(); race.cast(chest, mage, RABBIT_TORNADO); return 0; });
                var g = pool.submit(() -> { barrier.await(); race.cast(chest, warrior, RABBIT_TORNADO); return 0; });
                f.get(); g.get();
                assert chest.fell.size() == 1 && chest.deleted == 1 && race.stops == 0;
            }
        }
    }
}
class World { static void broadcastToAllOnlinePlayers(String s) {} }
class WorldObject {}
record Player(int getLevel, boolean isMageClass) {}
record Skill(int getId) {
    int getSkillId() { return getId; }
    int getAffectRange() { return 10; }
}
record Drop(Player player, int id, long count) {}
class Npc extends WorldObject {
    final int id;
    int deleted;
    boolean hidden;
    List<Drop> fell = new CopyOnWriteArrayList<>();
    Npc(int id) { this.id = id; }
    int getId() { return id; }
    boolean isInvisible() { return hidden; }
    void setInvisible(boolean b) { hidden = b; }
    boolean isInsideRadius2D(Player p, int n) { return true; }
    void dropItem(Player p, int id, long count) { fell.add(new Drop(p, id, count)); }
    void deleteMe() { deleted++; }
}
"""


if __name__ == "__main__":
    unittest.main()
