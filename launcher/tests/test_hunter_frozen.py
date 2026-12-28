# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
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
    blocks = re.findall(r"\tprivate static final \w+ (?:FROZEN_\w+|RESTED_HP|DANGER_RANGE) = [\d.]+;", source)
    for signature in ("private boolean frozen(", "private static Monster anotherTarget(", "private static String frozenTarget(", "private static void stop(",
                      "private static boolean rest(", "static double restHp(", "static boolean inDanger("):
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
        mana();
        rested();
        stuck(false);
        stuck(true);
        shortPause();
        invisible(false, false);
        invisible(true, false);
        invisible(false, true);
    }

    /** Воин с полным здоровьем и пустой маной бьёт дальше (автор, 2026-12-27: до уровня три моба, а он сидит); маг копит. Кому мана нужна, решает {@code PhantomClassCards.mana}. */
    static void mana() {
        final Check c = new Check();
        c.player.mp = 7;
        assert !rest(c.player, new PhantomTemplate()) && !c.player.sitting : "воин";
        c.player.hp = 40;
        assert rest(c.player, new PhantomTemplate()) && c.player.sitting : "побитый воин садится";
        c.player.hp = 100;
        rest(c.player, new PhantomTemplate());
        assert c.player.standing : "вылечился — встал, хоть маны и нет";
        final Check mage = new Check();
        mage.player.mp = 7;
        PhantomClassCards.need = new PhantomClassCards.Mana(0.3, 0.9);
        assert rest(mage.player, new PhantomTemplate()) && mage.player.sitting : "маг";
        mage.player.mp = 50;
        rest(mage.player, new PhantomTemplate());
        assert !mage.player.standing : "маг сидит до запаса";
        final Check spoiler = new Check();
        spoiler.player.mp = 20;
        PhantomClassCards.need = new PhantomClassCards.Mana(0.25, 0.5);
        assert rest(spoiler.player, new PhantomTemplate()) && spoiler.player.sitting;
        spoiler.player.mp = 50;
        rest(spoiler.player, new PhantomTemplate());
        assert spoiler.player.standing : "спойлеру полная мана не нужна";
        PhantomClassCards.need = null;
        // Побит, а лечиться умеет: сперва хил, и порог у карточки свой.
        final Check elf = new Check();
        elf.player.hp = 55;
        assert !rest(elf.player, new PhantomTemplate());
        PhantomClassCards.restHp = 0.6;
        PhantomClassCards.heals = 2;
        assert rest(elf.player, new PhantomTemplate()) && rest(elf.player, new PhantomTemplate()) && !elf.player.sitting : "лечится";
        assert rest(elf.player, new PhantomTemplate()) && elf.player.sitting : "лечить больше нечем — сел";
        // Добил побитым, автобой уже остановлен, а замах или заряд ещё идёт: ждёт его конца, а не идёт за новым мобом. Живую цель — бьёт.
        for (int i = 0; i < 2; i++) {
            final Check worn = new Check(); worn.player.hp = 40; worn.player.auto = false; worn.player.casting = i == 0; worn.player.attacking = i == 1; worn.player.target = null;
            assert rest(worn.player, new PhantomTemplate()) && !worn.player.sitting : i == 0 ? "заряд" : "замах"; worn.player.casting = worn.player.attacking = false; assert rest(worn.player, new PhantomTemplate()) && worn.player.sitting;
        }
        PhantomClassCards.restHp = 0;
        // Маны мало, а HP полно: переливает и не садится; побитый — садится.
        final Check wizard = new Check();
        wizard.player.mp = 10;
        PhantomClassCards.need = new PhantomClassCards.Mana(0.3, 0.9);
        PhantomClassCards.converts = true;
        assert rest(wizard.player, new PhantomTemplate()) && !wizard.player.sitting;
        wizard.player.hp = 40;
        assert rest(wizard.player, new PhantomTemplate()) && wizard.player.sitting;
        PhantomClassCards.converts = false;
        PhantomClassCards.need = null;
        // Моба бьёт слуга, хозяин стоит и ждёт — он не застыл.
        final Check summoner = new Check();
        PhantomClassCards.servitor = true;
        summoner.player.target = new Monster();
        for (int i = 0; i < 40; i++) assert !summoner.tick();
        PhantomClassCards.servitor = false;
        LOG.clear();
        switches = 0;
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

    /** За стеной — смена цели с сохранением AutoPlay. «В бою» только потому, что ИИ держит эту цель, не помеха: ударить её он ни разу не смог. Цель видна — старое поведение. */
    static void invisible(boolean combat, boolean visible) {
        final Check c = new Check();
        final Player p = c.player;
        final Monster mob = new Monster(), busy = new Monster(), hidden = new Monster(), noWalk = new Monster(), valid = new Monster();
        busy.victim = new Player();
        hidden.visible = false;
        noWalk.x = 999;
        World.mobs=List.of(mob, busy, hidden, noWalk, valid);
        c.hunter.spot = new HuntSpot();
        p.combat = combat;
        p.target = mob;
        p.intention = Intention.CAST;
        mob.visible = visible;
        for (int i=0; i<15; i++) assert !c.tick();
        assert c.tick();
        assert PhantomTrouble.snapshot.equals(new PhantomTroubleModel.Freeze("CAST", 640, 50, visible));
        if (!visible) {
            assert p.target == valid && !p.stopped && p.active && c.hunter.frozenMob == mob.getObjectId();
            assert c.hunter.frozenAvoidUntil > c.now;
        } else {
            assert p.target == null && p.stopped && !p.active;
        }
        World.mobs=List.of();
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
enum Intention { ATTACK, IDLE, CAST }
class HuntSpot { String name; int min=1, max=80, radius=1500; Object entry; }
class PhantomTroubleModel { record Freeze(String intention,int skillRange,int targetDistance,Boolean visible){} }
class PhantomTrouble {
    static PhantomTroubleModel.Freeze snapshot;
    static void froze(Player p, String spot, WorldObject target, PhantomTroubleModel.Freeze freeze) {
        assert p.getTarget()==target;
        snapshot=freeze;
    }
}
class Skill {}
class PhantomPartyHunt { static boolean tough(Monster m,Player p){return false;} }
class GeoEngine {
    static GeoEngine getInstance(){return new GeoEngine();}
    boolean canSeeTarget(Player p,Monster m){return m.visible;}
}
class Hunter { HuntSpot spot; int frozenMob; long frozenAvoidUntil; int frozenX, frozenY, frozenResets; long frozenSince, frozenCheck; }
class PhantomTemplate { boolean isCautious() { return false; } boolean isReckless() { return false; } }
class WorldObject { String getName() { return "Mob"; } }
class Creature extends WorldObject { boolean isAlikeDead() { return false; } }
class Player extends Creature {
    boolean sitting, standing, attacking, moving, combat, stopped, active;
    Intention intention=Intention.IDLE;
    boolean isInCombat(){return combat;}
    double mp = 100; boolean party; boolean isInParty(){return party;}
    int getInstanceId(){return 0;}
    int getZ(){return 0;}
    Skill getKnownSkill(int id){return id==123 ? new Skill() : null;}
    int getMagicalAttackRange(Skill s){return 640;}
    double hp = 100;
    WorldObject target;
    String getName() { return "Other"; }
    WorldObject getTarget() { return target; }
    void setTarget(WorldObject t) { target = t; }
    Summon pet; boolean auto = true, casting; boolean isAttackingNow() { return attacking; } boolean isAutoPlaying() { return auto; }
    boolean isCastingNow() { return casting; }
    boolean isSitting() { return sitting; }
    boolean isMovementDisabled() { return sitting; }
    boolean isMoving() { return moving; }
    void stopMove(Object o) { moving = false; }
    void abortAttack() {} void abortCast() {}
    void sitDown() { sitting = true; }
    void standUp() { standing = true; }
    int getX() { return 5000; } int getY() { return 5000; }
    double getCurrentHp() { return hp; } double getMaxHp() { return 100; }
    double getCurrentMp() { return mp; } double getMaxMp() { return 100; }
    double calculateDistance2D(Monster m) { return 50; }
    Player getAI() { return this; }
    Intention getIntention() { return intention; }
    void setIntentionIdle() {} void setIntentionActive() {active=true;}
}
class Monster extends Creature {
    Player victim;
    int x=5005;
    boolean visible=true;
    int getObjectId(){return 74;}
    int getLevel(){return 40;}
    int getX(){return x;} int getY(){return 5000;} int getZ(){return 0;}
    int calculateDistance2D(Object o){return 50;}
    boolean isTargetable(){return true;} boolean isInvul(){return false;}
    boolean isAutoAttackable(Player p){return true;}
    boolean isChampion(){return false;} boolean isRaid(){return false;}
    boolean isAlikeDead() { return false; }
    boolean isInCombat() { return false; }
    WorldObject getTarget() { return victim; }
    Monster getAI() { return this; }
    Intention getIntention() { return Intention.IDLE; }
}
class World {
    static List<Monster> mobs=List.of();
    static List<Monster> getVisibleObjectsInRange(Player p, Class<?> c, int r) { return mobs; }
    static Monster getNearestVisibleObjectInRange(Player p, Class<?> c, int r, java.util.function.Predicate<Monster> f){return mobs.stream().filter(f).findFirst().orElse(null);}
}
class Summon extends Creature { }
class PhantomCompat {
    static Summon pet(Player p) { return p.pet; }
    static boolean canMoveToTarget(GeoEngine g,int... a){return a[3]!=999;}
    static int castingSkillId(Player p){return 123;}
    static Creature attackTarget(Monster m) { return m.victim; } }
class PhantomClassCards {
    record Mana(double sit, double stand) {}
    static Mana need;
    static double restHp;
    static int heals;
    static Mana mana(Player p) { return need; }
    static boolean tired(Player p, Mana m) { return p.mp / 100 < m.sit(); }
    static boolean needsForm(Player p) { return false; }
    static double restHp(Player p, double usual) { return Math.max(usual, restHp); }
    static boolean heals(Player p, boolean hurt, long now) { return hurt && (heals-- > 0); }
    static void sit(Player p, boolean hurt) { p.sitDown(); }
    static boolean converts, servitor;
    static boolean converts(Player p, boolean tired) { return tired && converts; }
    static boolean servitorFights(Player p) { return servitor; }
}
class PhantomHunterOutfit {
    static WorldObject victimOf(Monster m) { return m.victim; }
}
class AutoPlayTaskManager {
    static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); }
    void stopAutoPlay(Player p) {p.stopped=true;}
}
"""