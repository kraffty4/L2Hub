# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Essence 542: ступени и параметры умений (0420–0425), следование и бой стража (0403, 0410, 0426, 0431), приём координат (0427).

Сервер не нужен: данные и код берутся из самих патчей, для Java — заглушки Mobius."""

import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
PATCHES = ROOT / "patches/ess_crow"
SKILL_PATCHES = ("0300", "0301", "0420", "0421", "0422", "0423", "0424", "0425", "0426")
# Templar's Armor Mastery: в тексте клиента M. Def. +160 на первой ступени и +122 на второй.
STATED_DROPS = {("88000-88099.xml", (160, 122))}
# Что читает конструктор PhysicalDamage; незнакомый тег сервер молча пропускает.
PHYSICAL_DAMAGE = {"power", "pAtkMod", "pDefMod", "criticalChance", "ignoreShieldDefence", "overHit", "abnormalType", "damageModifier",
                   "powerModifier", "raceModifier", "races", "repeatCount", "chanceToRepeat", "amount", "mode"}
VALUE = re.compile(r'\s*<value ([^>]*)>(-?[\d.]+)</value>')


def hunks(number):
    """Куски после патча: [(файл, текст), …]."""
    text = next(PATCHES.glob(f"{number}-*.patch")).read_bytes().decode("utf-8").replace("\r\n", "\n")
    result = []
    for section in re.split(r"^--- .*\n", text, flags=re.M)[1:]:
        name = re.match(r"\+\+\+ b/(\S+)", section)[1]
        for hunk in re.split(r"^@@ .*\n", section, flags=re.M)[1:]:
            result.append((name, "\n".join(x[1:] for x in hunk.splitlines() if x[:1] in (" ", "+") or not x)))
    return result


def ladders(text):
    """Подряд идущие таблицы значений: {(начало, уровень заточки): [(ступень, число), …]} и заточка одной ступени."""
    block = []
    for line in text.split("\n") + [""]:
        if match := VALUE.match(line):
            a = {k: int(v) for k, v in re.findall(r'(\w+)="(\d+)"', match[1])}
            block.append((a.get("level", a.get("fromLevel")), a.get("fromSubLevel", 0), float(match[2])))
            continue
        for sub in {x[1] for x in block}:
            yield [x[2] for x in sorted(x for x in block if x[1] == sub)]
        for level in {x[0] for x in block}:
            yield [x[2] for x in sorted(x for x in block if x[0] == level and x[1])]
        block = []


def weaker(values):
    """Пары соседних ступеней, где значение пошло обратно общему направлению таблицы."""
    if len(values) < 2:
        return []
    up = values[-1] >= values[0] or values[0] >= 0 and max(values) > values[0]
    return [(a, b) for a, b in zip(values, values[1:]) if (b < a if up else b > a)]


def method(text, signature):
    start = text.index(signature)
    depth = 0
    for i in range(text.index("{", start), len(text)):
        depth += {"{": 1, "}": -1}.get(text[i], 0)
        if not depth:
            return text[start:i + 1]
    raise AssertionError(f"метод обрезан: {signature}")


def java_part(number, file, signature):
    return next(method(text, signature) for name, text in hunks(number) if name.endswith(file) and signature in text)


def java_command():
    name = "java.exe" if os.name == "nt" else "java"
    jdks = [Path(os.environ["JAVA_HOME"])] if os.environ.get("JAVA_HOME") else []
    jdks += (ROOT / "runtime").glob("jdk-*")
    if javac := shutil.which("javac"):
        jdks.append(Path(javac).resolve().parents[1])
    for jdk in jdks:
        release = jdk / "release"
        if (jdk / "bin" / name).is_file() and release.is_file():
            version = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8"))
            if version and int(version[1]) >= 21:
                return jdk / "bin" / name
    return None


class EssenceSkillDataTest(unittest.TestCase):
    def test_next_level_is_not_weaker(self):
        self.assertEqual(weaker([9508, 9793, 8069]), [(9793, 8069)])
        for number in SKILL_PATCHES:
            for name, text in hunks(number):
                if not name.endswith(".xml"):
                    continue
                for values in ladders(text):
                    drops = [x for x in weaker(values) if (Path(name).name, x) not in STATED_DROPS]
                    self.assertEqual(drops, [], f"{number} {name}: {values}")

    def test_damage_parameters_are_read_by_effect(self):
        seen = 0
        for number in SKILL_PATCHES:
            for name, text in hunks(number):
                for body in re.findall(r'<effect name="PhysicalDamage"[^>]*>(.*?)</effect>', text, re.S):
                    tags = set(re.findall(r"^\t{4}<(\w+)", body, re.M))
                    self.assertLessEqual(tags, PHYSICAL_DAMAGE, f"{number} {name}")
                    seen += 1
        self.assertGreater(seen, 3)

    def test_defence_share_matches_client_text(self):
        # «Ignores 15% of the target's defense» у Walk in Monster Woods и Flying Dagger, 10 % у Effective Disarm.
        text = {n: "\n".join(t for _, t in hunks(n)) for n in ("0422", "0423")}
        for number, last, share, count in (("0422", 8520, 0.85, 1), ("0422", 8100, 0.85, 2), ("0423", 6620, 0.9, 1)):
            found = re.findall(rf">{last}</value>\s*</power>\s*<ignoreShieldDefence>true</ignoreShieldDefence>\s*<pDefMod>([\d.]+)<", text[number])
            self.assertEqual([float(x) for x in found], [share] * count, last)

    def test_decoy_radius_is_data(self):
        parts = hunks("0425")
        data = "\n".join(t for n, t in parts if n.endswith("87800-87899.xml"))
        self.assertRegex(data, r'<effect name="DebuffRedirectRange">\s*<amount>\d+</amount>')
        core = java_part("0425", "Skill.java", "private Creature decoyRecipient(")
        self.assertNotRegex(core, r"\b\d{2,}\b")
        self.assertTrue(any('registerHandler("DebuffRedirectRange"' in t for _, t in parts))


class EssenceGuardianTest(unittest.TestCase):
    def test_autoplay_uses_the_same_rules(self):
        loot = "\n".join(t for n, t in hunks("0431") if n.endswith("Pet.java"))
        self.assertIn("isAttackingNow() || isFightingNearOwner() ||", loot)
        recover = java_part("0426", "Pet.java", "public boolean recoverAutoFollow()")
        self.assertIn("!isFightingNearOwner()", recover)
        order = "\n".join(t for n, t in hunks("0426") if n.endswith("AutoPlayTaskManager.java"))
        self.assertIn("(!pet.isMoving() || (pet.getAI().getIntention() == Intention.FOLLOW))", order)

    def test_behaviour(self):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 21+ в runtime, JAVA_HOME или PATH")
        progress = next(t for n, t in hunks("0403") if n.endswith("GuardianFollowProgress.java"))
        pet = [java_part("0410", "Pet.java", x) for x in ("public void followOwner()", "public boolean recoverAutoFollow()",
               "public boolean isFightingNearOwner()", "private boolean catchUpToOwner(boolean")]
        radius = next(re.search(r"private static final int FIGHT_RADIUS = \d+;", t)[0] for n, t in hunks("0410") if "FIGHT_RADIUS =" in t)
        decoy = java_part("0425", "Skill.java", "private Creature decoyRecipient(")
        validate = "\n".join(t for n, t in hunks("0427") if n.endswith("ValidatePosition.java"))
        drift = re.search(r"private static final int MAX_ACCEPTED_DRIFT = \d+;", validate)[0]
        sync = validate[validate.index("// Check out of sync."):]
        sync = sync[:sync.index("\t}\n}")]
        source = (STUBS.replace("/*progress*/", progress[progress.index("public class"):].replace("public class", "static class", 1))
                  .replace("/*pet*/", radius + "\n" + "\n".join(pet).replace("System.currentTimeMillis()", "clock"))
                  .replace("/*decoy*/", decoy).replace("/*drift*/", drift).replace("/*sync*/", sync))
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "Guardian.java"
            file.write_bytes(source.encode())
            result = subprocess.run([str(java), "-Xmx128m", "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)],
                                    timeout=90, capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("OK", result.stdout)


STUBS = r"""
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
public class Guardian {
    static long clock = 1_000_000;
    static boolean visible = true;
    enum Intention { IDLE, ACTIVE, FOLLOW, ATTACK, CAST, MOVE_TO }
    enum ZoneId { PEACE }
    enum Stat { DEBUFF_REDIRECT_RANGE }
    static class Location {
        int x, y, z;
        Location(int x, int y, int z) { setXYZ(x, y, z); }
        Location(Location other) { setXYZ(other.x, other.y, other.z); }
        void setXYZ(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
        int getX() { return x; } int getY() { return y; } int getZ() { return z; }
        double calculateDistance2D(Location o) { return Math.hypot(x - o.x, y - o.y); }
        double calculateDistance3D(Location o) { return calculateDistance3D(o.x, o.y, o.z); }
        double calculateDistance3D(int ox, int oy, int oz) { return Math.sqrt(Math.pow(x - ox, 2) + Math.pow(y - oy, 2) + Math.pow(z - oz, 2)); }
        boolean isInsideRadius3D(Location o, int r) { return calculateDistance3D(o) < r; }
    }
    static class CreatureStat {
        double redirect;
        double getAdd(Stat stat) { return redirect; }
        double getMoveSpeed() { return 200; }
    }
    static class WorldObject extends Location {
        WorldObject() { super(0, 0, 0); }
        boolean isCreature() { return this instanceof Creature; }
        Creature asCreature() { return (Creature) this; }
        boolean isSpawned() { return true; }
        int getInstanceId() { return 0; }
    }
    static class Creature extends WorldObject {
        boolean dead;
        final CreatureStat stat = new CreatureStat();
        Party party;
        CreatureStat getStat() { return stat; }
        Party getParty() { return party; }
        boolean isAlikeDead() { return dead; }
        boolean isPlayer() { return this instanceof Player; }
        boolean isTeleporting() { return false; }
        boolean isInsideZone(ZoneId zone) { return false; }
        double getMoveSpeed() { return 200; }
    }
    static class Party { final List<Player> members = new ArrayList<>(); List<Player> getMembers() { return members; } }
    static class Player extends Creature {
        Pet pet;
        final List<Object> sent = new ArrayList<>();
        int serverUpdates;
        boolean cursor;
        Pet getPet() { return pet; }
        boolean isOnline() { return true; }
        boolean isAutoPlaying() { return true; }
        boolean isFlying() { return false; }
        boolean isInWater() { return false; }
        void sendPacket(Object packet) { sent.add(packet); }
        void broadcastPacket(Object packet) {}
        boolean isBlinkActive() { return false; }
        void setBlinkActive(boolean value) {}
        void setSyncedXYZ(int x, int y, int z) { setXYZ(x, y, z); serverUpdates++; }
        void setClientX(int v) {} void setClientY(int v) {} void setClientZ(int v) {} void setClientHeading(int v) {}
        void setLastServerPosition(int x, int y, int z) {}
        Object getInstanceWorld() { return null; }
        boolean isCursorKeyMovement() { return cursor; }
    }
    static class GeoEngine {
        static GeoEngine getInstance() { return new GeoEngine(); }
        boolean canSeeTarget(Object a, Object b) { return visible; }
        boolean hasGeo(int x, int y) { return false; }
        int getHeight(int x, int y, int z) { return z; }
    }
    static class ThreadPool { static void schedule(Runnable task, long delay) {} }
    static class DoorData {
        static DoorData getInstance() { return new DoorData(); }
        boolean checkIfDoorsBetween(int a, int b, int c, int d, int e, int f, Object world, boolean g) { return false; }
    }
    record ValidateLocation(Object who) {}
    record PetSummonInfo(Object who, int value) {}
    static class SummonAI {
        Intention intention = Intention.FOLLOW;
        WorldObject target, castTarget;
        Intention getIntention() { return intention; }
        WorldObject getTarget() { return target; }
        WorldObject getCastTarget() { return castTarget; }
        void setStartFollowController(boolean value) {}
        void setIntentionMoveTo(Location to) { intention = Intention.MOVE_TO; }
    }
    static class Summon extends Creature {
        final SummonAI ai = new SummonAI();
        Player owner;
        boolean follow = true;
        SummonAI getAI() { return ai; }
        boolean hasAI() { return true; }
        Player getOwner() { return owner; }
        boolean getFollowStatus() { return follow; }
        void setFollowStatus(boolean value) { follow = value; ai.intention = value ? Intention.FOLLOW : Intention.IDLE; }
        public void followOwner() { setFollowStatus(true); }
        boolean isAttackingNow() { return false; }
        boolean isCastingNow() { return false; }
        boolean isUncontrollable() { return false; }
        boolean isBetrayed() { return false; }
        boolean isMovementDisabled() { return false; }
        boolean isMoving() { return true; }
        Object getInstanceWorld() { return null; }
        void updateAndBroadcastStatus(int value) {}
    }
    /*progress*/
    static class Pet extends Summon {
        final AtomicLong _lastFollowTeleport = new AtomicLong();
        final GuardianFollowProgress _followProgress = new GuardianFollowProgress();
        volatile boolean _ownerFollowRequested = true;
        int teleports;
        void teleToLocation(Location to, boolean random, Object world) { setXYZ(to.x, to.y, to.z); teleports++; }
        /*pet*/
    }
    static class Skill {
        boolean _isDebuff = true;
        final Skill _operateType = this;
        boolean isContinuous() { return true; }
        /*decoy*/
    }
    static class ValidatePosition {
        /*drift*/
        static void run(Player player, int _x, int _y, int _z) {
            final int _heading = 0, realX = player.getX(), realY = player.getY(), realZ = player.getZ();
            final double diffSq = Math.pow(_x - realX, 2) + Math.pow(_y - realY, 2);
            /*sync*/
        }
    }

    static void expect(boolean ok, String what) { if (!ok) { throw new AssertionError(what); } }

    static Pet pet(int x) {
        Pet pet = new Pet();
        pet.owner = new Player();
        pet.owner.pet = pet;
        pet.setXYZ(x, 0, 0);
        return pet;
    }

    static void fight() {
        Creature mob = new Creature();
        mob.setXYZ(900, 0, 0);
        for (Intention intention : new Intention[] {Intention.ATTACK, Intention.CAST}) {
            for (boolean sight : new boolean[] {true, false}) {
                visible = sight;
                mob.dead = false;
                Pet pet = pet(400);
                pet.follow = false; // так следование оставляет умение посреди боя
                pet.ai.intention = intention;
                pet.ai.target = pet.ai.castTarget = mob;
                expect(!pet.recoverAutoFollow() && (pet.ai.intention == intention) && (pet.teleports == 0), "страж не бросает живую цель: " + intention);
                mob.dead = true;
                expect(pet.recoverAutoFollow() == sight || !sight, "цель мертва");
                expect((pet.ai.intention == Intention.FOLLOW) && pet.follow, "после боя страж возвращается");
            }
        }
        visible = true;
        mob.dead = false;
        mob.setXYZ(2600, 0, 0);
        Pet pet = pet(1500);
        pet.follow = false;
        pet.ai.intention = Intention.ATTACK;
        pet.ai.target = mob;
        expect(pet.recoverAutoFollow() && pet.follow, "цель увела стража слишком далеко");
    }

    static void corner() {
        visible = false;
        // Обход угла: расстояние до хозяина почти не меняется, но страж идёт.
        Pet walker = pet(600);
        for (int i = 0; i < 12; i++) {
            clock += 1000;
            walker.setXYZ(600, i * 120, 0);
            expect(!walker.catchUpToOwner(false), "страж идёт сам");
        }
        expect(walker.teleports == 0, "угол — не повод для телепорта");
        // Застрял: стоит на месте.
        Pet stuck = pet(600);
        int seconds = 0;
        while ((stuck.teleports == 0) && (seconds < 30)) { clock += 1000; seconds++; stuck.catchUpToOwner(false); }
        expect((seconds >= 4) && (seconds <= 6), "застрявший возвращается за несколько секунд: " + seconds);
        expect(stuck.calculateDistance3D(stuck.owner) < 16, "телепорт к хозяину");
        // Ходит туда-сюда и не приближается.
        Pet lost = pet(600);
        seconds = 0;
        while ((lost.teleports == 0) && (seconds < 60)) { clock += 1000; seconds++; lost.setXYZ(600, (seconds % 2) * 200, 0); lost.catchUpToOwner(false); }
        expect((seconds >= 15) && (seconds <= 18), "заблудившийся возвращается: " + seconds);
        // После боя в той же точке отсчёт начинается заново.
        Pet idle = pet(600);
        idle.catchUpToOwner(false);
        clock += 60_000;
        idle.catchUpToOwner(false);
        expect(idle.teleports == 0, "перерыв в проверках — не застревание");
        // Отстал дальше 3000 — сразу.
        Pet far = pet(4000);
        clock += 1000;
        far.catchUpToOwner(false);
        expect(far.teleports == 1, "далеко отставший возвращается сразу");
        visible = true;
        Pet near = pet(600);
        for (int i = 0; i < 20; i++) { clock += 1000; near.catchUpToOwner(false); }
        expect(near.teleports == 0, "на виду телепорта нет");
    }

    static void drift() {
        Player player = new Player();
        ValidatePosition.run(player, 150, 0, 0);
        expect((player.serverUpdates == 0) && player.sent.isEmpty(), "малое расхождение не трогаем");
        ValidatePosition.run(player, 400, 0, 0);
        expect((player.getX() == 400) && player.sent.isEmpty(), "обычное отставание сервера принимается");
        for (boolean cursor : new boolean[] {false, true}) {
            player.cursor = cursor;
            player.sent.clear();
            ValidatePosition.run(player, 5000, 0, 0);
            expect((player.getX() == 400) && (player.sent.size() == 1), "дальний скачок клиента отвергается, клиенту шлётся место сервера");
        }
    }

    static void decoy() {
        Party party = new Party();
        Player[] p = new Player[4];
        for (int i = 0; i < 4; i++) { p[i] = new Player(); p[i].party = party; p[i].setXYZ(i * 300, 0, 0); party.members.add(p[i]); }
        Creature mob = new Creature();
        Skill skill = new Skill();
        expect(skill.decoyRecipient(mob, p[0]) == p[0], "без Приманки дебаф остаётся на цели");
        p[2].stat.redirect = 500;
        expect(skill.decoyRecipient(mob, p[0]) == p[0], "радиус берётся из эффекта");
        expect(skill.decoyRecipient(mob, p[1]) == p[2], "дебаф уходит владельцу Приманки");
        p[2].stat.redirect = p[3].stat.redirect = 900;
        expect(skill.decoyRecipient(mob, p[0]) == p[2], "ближняя Приманка");
        expect(skill.decoyRecipient(mob, p[3]) == p[3], "своя Приманка");
        p[2].dead = true;
        expect(skill.decoyRecipient(mob, p[0]) == p[3], "павший не принимает");
        skill._isDebuff = false;
        expect(skill.decoyRecipient(mob, p[0]) == p[0], "бафы не перенаправляются");
    }

    public static void main(String[] args) {
        fight();
        corner();
        drift();
        decoy();
        System.out.println("OK");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
