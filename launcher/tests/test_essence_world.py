# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мир Essence (патчи 0405, 0406, 0407, 0413): срок Баюма, выбор цели автоохоты, карта пати, подсказки ключей.

Методы берутся прямо из патчей и запускаются на заглушках Mobius, сервер не нужен."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
PATCHES = ROOT / "patches" / "ess_crow"
sys.path.insert(0, str(ROOT / "tools"))
import i18n_extract as ie  # noqa: E402


def hunks(patch, file):
    """Новая сторона кусков патча по одному файлу."""
    text = next(PATCHES.glob(patch + "-*.patch")).read_bytes().decode("utf-8").replace("\r\n", "\n")
    part = next(p for p in re.split(r"^--- (?=a/|/dev/null)", text, flags=re.M)[1:] if p.splitlines()[0].endswith("/" + file))
    part = re.split(r"^diff --git ", part, flags=re.M)[0]
    return ["\n".join(line[1:] for line in hunk.splitlines() if not line.startswith("-"))
            for hunk in re.split(r"^@@ .*\n", part, flags=re.M)[1:]]


def method(patch, file, head):
    """Метод целиком: от строки объявления до закрывающей скобки с тем же отступом."""
    text = "\n".join(hunks(patch, file))
    found = re.search(rf"^(\t+){re.escape(head)}\([^\n]*\)\n\1\{{\n.*?^\1\}}$", text, re.M | re.S)
    if not found:
        raise AssertionError(f"{patch}, {file}: нет метода {head}")
    return found[0]


def java_command():
    name = "java.exe" if os.name == "nt" else "java"
    jdks = list((ROOT / "runtime").glob("jdk-*"))
    if os.environ.get("JAVA_HOME"):
        jdks.append(Path(os.environ["JAVA_HOME"]))
    if javac := shutil.which("javac"):
        jdks.append(Path(javac).resolve().parents[1])
    for jdk in jdks:
        release = jdk / "release"
        java = jdk / "bin" / name
        if java.is_file() and release.is_file():
            version = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8"))
            if version and int(version[1]) >= 17:
                return java
    return None


class EssenceWorldTest(unittest.TestCase):
    def run_java(self, name, source):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime, JAVA_HOME или PATH")
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / f"{name}.java"
            file.write_bytes(source.encode())
            result = subprocess.run([str(java), "-Xmx128m", "-Dfile.encoding=UTF-8", str(file)],
                                    timeout=60, capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(result.stdout.strip(), "OK")

    def test_small_world_baium_uses_epic_interval(self):
        """25 % официального интервала (42 ± 12 ч), а не остатка до ближайшего рейда Башни."""
        self.run_java("Baium", BAIUM.replace("/*method*/", method("0406", "Baium.java", "private long smallWorldDelay")))
        killed = "\n".join(hunks("0407", "Baium.java"))
        self.assertRegex(killed, r"if \(GrandBossConfig\.SMALL_WORLD_EPICS\)\s*\{\s*scheduleRaid\(smallWorldDelay\(\)\);")

    def test_auto_hunt_target(self):
        """Спойлер не бросает труп до свипа, недостижимый нападающий целью не становится."""
        heads = ("private WorldObject chooseTarget", "private boolean canSweep", "private boolean canReach", "private boolean canMoveTo")
        self.run_java("AutoHunt", AUTO_HUNT.replace("/*methods*/", "\n".join(method("0413", "AutoPlayTaskManager.java", head) for head in heads)))

    def test_unreachable_target_is_dropped(self):
        """Цель, ставшая недостижимой в бою, сбрасывается: сдвиг персонажа её не достанет."""
        text = "\n".join(hunks("0413", "AutoPlayTaskManager.java"))
        self.assertRegex(text, r"if \(\(idleCount > 10\) && !canReach\(player, creature\)\)\s*\{[^}]*player\.setTarget\(null\);")

    def test_party_positions(self):
        """Группе из пешек пакет не уходит, на месте — раз в 12 секунд, в движении — каждую секунду."""
        source = PARTY.replace("/*party*/", method("0405", "Party.java", "private void broadcastPositions"))
        self.run_java("PartyMap", source.replace("/*packet*/", method("0405", "PartyMemberPosition.java", "public boolean samePositions")))

    def test_baium_hints_are_translated(self):
        with tempfile.TemporaryDirectory() as directory:
            Path(directory, "GrandBoss.ini").write_text("\n\n".join(hunks("0406", "GrandBoss.ini")) + "\n", encoding="utf-8")
            wanted = ie.key_hints(Path(directory))
        have = ie.load_hints()
        keys = {f"GrandBoss.ini:{key}" for key in ("IntervalOfBaiumSpawn", "RandomOfBaiumSpawn")}
        self.assertLessEqual(keys, set(wanted))
        self.assertEqual(ie.stale_hints({key: wanted[key] for key in keys}, have), {})
        # У остальных хроник тот же ключ — порог к Белету, поэтому перевод один на оба случая.
        self.assertIn("Баюму", wanted["GrandBoss.ini:SmallWorldEpicsMinPlayers"])
        self.assertRegex(have["GrandBoss.ini:SmallWorldEpicsMinPlayers"][1], r"Beleth.*Baium")


BAIUM = r'''
import java.util.function.*;

public class Baium
{
    static final int TELEPORT_CUBE_LIFETIME_MILLIS = 900000;
    static LongBinaryOperator random;
    static class GrandBossConfig { static int BAIUM_SPAWN_INTERVAL, BAIUM_SPAWN_RANDOM; }
    static long getRandom(long min, long max) { return random.applyAsLong(min, max); }

/*method*/

    static void check(int interval, int spread, LongBinaryOperator pick, long expected)
    {
        GrandBossConfig.BAIUM_SPAWN_INTERVAL = interval;
        GrandBossConfig.BAIUM_SPAWN_RANDOM = spread;
        random = pick;
        final long delay = new Baium().smallWorldDelay();
        if (delay != expected) { throw new AssertionError(interval + "±" + spread + ": " + delay + ", ждали " + expected); }
    }

    public static void main(String[] args)
    {
        final long hour = 3600000L;
        check(42, 12, (min, max) -> min, 30 * hour);
        check(42, 12, (min, max) -> max, 54 * hour);
        check(1, 1, (min, max) -> min, 901000);  // раньше выхода из логова статуя не встаёт
        System.out.println("OK");
    }
}
'''

AUTO_HUNT = r'''
import java.util.*;
import java.util.function.*;

public class AutoHunt
{
    static class NpcConfig { static int CORPSE_CONSUME_SKILL_ALLOWED_TIME_BEFORE_DECAY = 2000; }
    static class Instance { }
    static class WorldObject
    {
        int x;
        int getX() { return x; }
        int getY() { return 0; }
        int getZ() { return 0; }
        boolean isCreature() { return this instanceof Creature; }
        boolean isMonster() { return this instanceof Monster; }
        Creature asCreature() { return (Creature) this; }
        Monster asMonster() { return (Monster) this; }
    }
    static class Creature extends WorldObject
    {
        boolean dead, threat, seen = true, reachable = true;
        boolean isDead() { return dead; }
        float getCollisionRadius() { return 10; }
    }
    static class Monster extends Creature
    {
        boolean mine = true;
        int left = 10000;
        Monster(int at) { x = at; }
        boolean checkSpoilOwner(Player player, boolean message) { return mine; }
        boolean isOldCorpse(Player player, int time, boolean message) { return left < time; }
        List<Object> getSpoilLootItems() { return List.of(); }
    }
    static class Skill { int getMpConsume() { return 3; } int getMpInitialConsume() { return 0; } }
    static class AutoUse { Set<Integer> skills = new HashSet<>(Set.of(254)); Set<Integer> getAutoSkills() { return skills; } }
    static class Inventory { boolean room = true; boolean checkInventorySlotsAndWeight(List<Object> items, boolean a, boolean b) { return room; } }
    static class Player extends Creature
    {
        WorldObject target;
        AutoUse use = new AutoUse();
        Inventory inventory = new Inventory();
        double mp = 100;
        int range = 40;
        boolean mage, rooted, sweeper = true;
        WorldObject getTarget() { return target; }
        void setTarget(WorldObject value) { target = value; }
        AutoUse getAutoUseSettings() { return use; }
        Skill getKnownSkill(int id) { return sweeper && (id == 42) ? new Skill() : null; }
        double getCurrentMp() { return mp; }
        Inventory getInventory() { return inventory; }
        boolean isMovementDisabled() { return rooted; }
        boolean isMageClass() { return mage; }
        int getPhysicalAttackRange() { return range; }
        double calculateDistance2D(WorldObject other) { return Math.abs(other.x - x); }
        Instance getInstanceWorld() { return null; }
    }
    static List<Creature> around = new ArrayList<>();
    static class World
    {
        static <T extends Creature> T getNearestVisibleObjectInRange(Player player, Class<T> type, int range, Predicate<T> filter)
        {
            return around.stream().filter(c -> player.calculateDistance2D(c) <= range).map(type::cast).filter(filter)
                .min(Comparator.comparingDouble(player::calculateDistance2D)).orElse(null);
        }
    }
    static class GeoEngine
    {
        static GeoEngine getInstance() { return new GeoEngine(); }
        boolean canSeeTarget(Player player, WorldObject target) { return target.asCreature().seen; }
        boolean canMoveToTarget(int x, int y, int z, int tx, int ty, int tz, Instance instance)
        {
            return around.stream().filter(c -> c.x == tx).allMatch(c -> c.reachable);
        }
    }
    boolean isCombatTarget(int mode, Player player, Creature creature) { return !creature.dead; }
    boolean isActiveThreat(int mode, Player player, Creature creature) { return !creature.dead && creature.threat; }
    boolean isMageCaster(Player player) { return player.mage; }

/*methods*/

    static void check(String what, Player player, WorldObject expected)
    {
        final WorldObject got = new AutoHunt().chooseTarget(1, player, 1400);
        if (got != expected || player.target != expected) { throw new AssertionError(what); }
    }

    static Monster corpse(int at)
    {
        final Monster monster = new Monster(at);
        monster.dead = true;
        return monster;
    }

    static Monster attacker(int at)
    {
        final Monster monster = new Monster(at);
        monster.threat = true;
        return monster;
    }

    static void spoiler(String what, Consumer<Player> player, Consumer<Monster> body, boolean sweeps)
    {
        final Player spoiler = new Player();
        final Monster corpse = corpse(100), attacker = attacker(50);
        spoiler.target = corpse;
        player.accept(spoiler);
        body.accept(corpse);
        around = List.of(corpse, attacker);
        check(what, spoiler, sweeps ? corpse : attacker);
    }

    static void fighter(String what, Consumer<Player> player, Monster attacker, boolean taken)
    {
        final Player fighter = new Player();
        player.accept(fighter);
        around = List.of(attacker);
        check(what, fighter, taken ? attacker : null);
    }

    static Monster behindFence(int at)
    {
        final Monster monster = attacker(at);
        monster.reachable = false;
        return monster;
    }

    public static void main(String[] args)
    {
        spoiler("свой заспойленный труп важнее нападающего", p -> { }, m -> { }, true);
        spoiler("чужой труп не держит", p -> { }, m -> m.mine = false, false);
        spoiler("истлевший труп не держит", p -> { }, m -> m.left = 1000, false);
        spoiler("автоспойл выключен", p -> p.use.skills.clear(), m -> { }, false);
        spoiler("свипа нет", p -> p.sweeper = false, m -> { }, false);
        spoiler("нет MP на свип", p -> p.mp = 2, m -> { }, false);
        spoiler("сумка полна", p -> p.inventory.room = false, m -> { }, false);
        spoiler("до трупа не дойти", p -> { }, m -> m.reachable = false, false);
        spoiler("ноги скованы, труп далеко", p -> p.rooted = true, m -> { }, false);
        spoiler("ноги скованы, труп под ногами", p -> p.rooted = true, m -> m.x = 30, true);

        fighter("обычный нападающий", p -> { }, attacker(500), true);
        fighter("ближний бой, нападающий за решёткой", p -> { }, behindFence(500), false);
        fighter("нападающий вплотную", p -> { }, behindFence(55), true);
        fighter("лучник достаёт с места", p -> p.range = 700, behindFence(500), true);
        fighter("лучник не достаёт", p -> p.range = 400, behindFence(500), false);
        fighter("маг достаёт с места", p -> p.mage = true, behindFence(800), true);
        fighter("маг не достаёт", p -> p.mage = true, behindFence(1000), false);

        final Player busy = new Player();
        final Monster current = new Monster(300);
        busy.target = current;
        around = List.of(current, attacker(50));
        check("живая цель не меняется", busy, current);
        System.out.println("OK");
    }
}
'''

PARTY = r'''
import java.time.Duration;
import java.util.*;

public class PartyMap
{
    static final Duration PARTY_POSITION_REPEAT_INTERVAL = Duration.ofSeconds(12);
    static class Player
    {
        final boolean offline;
        int x;
        Player(boolean offline) { this.offline = offline; }
        boolean isInOfflineMode() { return offline; }
    }
    static class PartyMemberPosition
    {
        final Map<Integer, Integer> locations = new HashMap<>();
        PartyMemberPosition(PartyMap party) { for (Player member : party._members) { locations.put(System.identityHashCode(member), member.x); } }
/*packet*/
    }
    List<Player> _members = new ArrayList<>();
    PartyMemberPosition _sentPositions;
    long _positionsSentAt;
    int sent;
    void broadcastPacket(PartyMemberPosition packet) { sent++; }

/*party*/

    void tick(String what, int expected)
    {
        sent = 0;
        broadcastPositions();
        if (sent != expected) { throw new AssertionError(what + ": " + sent); }
    }

    public static void main(String[] args)
    {
        final PartyMap party = new PartyMap();
        final Player pawn = new Player(true), other = new Player(true), human = new Player(false);
        party._members.addAll(List.of(pawn, other));
        party.tick("одни пешки", 0);
        party._members.add(human);
        party.tick("вошёл игрок", 1);
        party.tick("все стоят", 0);
        pawn.x = 5;
        party.tick("пешка идёт", 1);
        party._positionsSentAt -= 12000;
        party.tick("повтор стоящим", 1);
        party._members.remove(other);
        party.tick("состав сменился", 1);
        System.out.println("OK");
    }
}
'''


if __name__ == "__main__":
    unittest.main()
