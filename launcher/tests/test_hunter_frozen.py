"""Сторож застывших (раздел 4.83): отдых не простой. Настоящие методы менеджера, мир и часы подставные."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
MANAGER = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java"


def stand():
    source = MANAGER.read_text(encoding="utf8")
    blocks = re.findall(r"\tprivate static final \w+ (?:FROZEN_\w+|DANGER_RANGE) = \d+;", source)
    for signature in ("private boolean frozen(", "private static String frozenTarget(", "private static void stop(",
                      "private static boolean rest(", "static boolean inDanger("):
        begin = source.index("\t" + signature)
        blocks.append(source[begin:source.index("\n\t}", begin) + 3])
    return WORLD.replace("/* методы */", "\n".join(blocks))


class HunterFrozenTest(unittest.TestCase):
    def test_rest_is_not_freeze(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Check.java"
            file.write_bytes(stand().encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", file], timeout=60, capture_output=True)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


WORLD = """
import java.util.*;

class Check {
    static final List<String> LOG = new ArrayList<>();
    static class LOGGER { static void info(String s) { LOG.add(s); } }
    static final double CAUTIOUS_REST_HP = 0.6, RECKLESS_REST_HP = 0.25;
    static int switches;
    void goToSpot(Hunter h, Player p, Object avoid) { switches++; }
    /* методы */

    long now = 1000000;
    final Hunter hunter = new Hunter();
    final Player player = new Player();

    /** Конец тика охотника: отдых кончает тик раньше сторожа. */
    boolean tick() {
        now += 2000;
        return !rest(player, new PhantomTemplate()) && frozen(hunter, player, now);
    }

    public static void main(String[] args) {
        rested();
        stuck(false);
        stuck(true);
        shortPause();
    }

    /** Дрался, просел, минуту сидел, встал; первый же тик застаёт его на том же месте с новой целью. */
    static void rested() {
        final Check c = new Check();
        c.player.attacking = true;
        assert !c.tick();
        c.player.attacking = false;
        c.player.hp = 40;
        assert !c.tick() && c.player.sitting;
        for (int i = 0; i < 30; i++) assert !c.tick() && c.player.sitting;
        c.player.hp = 100;
        assert !c.tick() && c.player.standing;
        c.player.sitting = false;
        c.player.target = new Monster();
        assert !c.tick() : LOG;
        assert LOG.isEmpty() : LOG;
        // Но если он и дальше стоит с целью, это уже настоящий простой: отсчёт пошёл с подъёма.
        for (int i = 0; i < 14; i++) assert !c.tick() : i;
        assert c.tick();
        assert LOG.size() == 1;
        LOG.clear();
    }

    /** Настоящий простой ловится за 30 с, второй подряд — другой спот. */
    static void stuck(boolean moving) {
        final Check c = new Check();
        final Monster mob = new Monster();
        final Player other = new Player();
        mob.victim = other;
        switches = 0;
        assert !c.tick();
        for (int round = 1; round <= 2; round++) {
            c.player.moving = moving;
            c.player.target = moving ? null : mob;
            for (int i = 0; i < 14; i++) assert !c.tick() : round + " " + i;
            assert c.tick() : round;
            assert (c.player.target == null) && !c.player.moving;
            assert switches == round - 1;
        }
        assert LOG.get(0).contains("resets.") && LOG.get(1).contains("tries another spot.") : LOG;
        assert moving || LOG.get(0).contains("alive, distance 50, hits Other") : LOG;
        LOG.clear();
    }

    /** Пара тиков мимо сторожа отсчёт не сбрасывает. */
    static void shortPause() {
        final Check c = new Check();
        assert !c.tick();
        c.player.target = new Monster();
        for (int i = 0; i < 7; i++) assert !c.tick();
        c.now += 6000;
        for (int i = 0; i < 4; i++) assert !c.tick();
        assert c.tick();
        LOG.clear();
    }
}
enum Intention { ATTACK, IDLE }
class HuntSpot { String name; }
class PhantomTrouble { static void froze(Player p, String spot) {} }
class Hunter { HuntSpot spot; int frozenX, frozenY, frozenResets; long frozenSince, frozenCheck; }
class PhantomTemplate { boolean isCautious() { return false; } boolean isReckless() { return false; } }
class WorldObject { String getName() { return "Mob"; } }
class Creature extends WorldObject {}
class Player extends Creature {
    boolean sitting, standing, attacking, moving;
    double hp = 100;
    WorldObject target;
    String getName() { return "Other"; }
    WorldObject getTarget() { return target; }
    void setTarget(WorldObject t) { target = t; }
    boolean isAttackingNow() { return attacking; }
    boolean isCastingNow() { return false; }
    boolean isSitting() { return sitting; }
    boolean isMovementDisabled() { return sitting; }
    boolean isMoving() { return moving; }
    void stopMove(Object o) { moving = false; }
    void abortAttack() {} void abortCast() {}
    void sitDown() { sitting = true; }
    void standUp() { standing = true; }
    int getX() { return 5000; } int getY() { return 5000; }
    double getCurrentHp() { return hp; } double getMaxHp() { return 100; }
    double getCurrentMp() { return 100; } double getMaxMp() { return 100; }
    double calculateDistance2D(Monster m) { return 50; }
    Player getAI() { return this; }
    Intention getIntention() { return Intention.IDLE; }
    void setIntentionIdle() {} void setIntentionActive() {}
}
class Monster extends Creature {
    Player victim;
    boolean isAlikeDead() { return false; }
    boolean isInCombat() { return false; }
    WorldObject getTarget() { return victim; }
    Monster getAI() { return this; }
    Intention getIntention() { return Intention.IDLE; }
}
class World { static List<Monster> getVisibleObjectsInRange(Player p, Class<?> c, int r) { return List.of(); } }
class PhantomCompat { static Creature attackTarget(Monster m) { return m.victim; } }
class PhantomHunterOutfit {
    static WorldObject victimOf(Monster m) { return m.victim; }
    static boolean isCaster(Player p) { return false; }
}
class AutoPlayTaskManager {
    static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); }
    void stopAutoPlay(Player p) {}
}
"""