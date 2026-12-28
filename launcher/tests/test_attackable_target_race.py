# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч 0660: чужой поток обнуляет цель моба или питомца между проверкой и вторым чтением. Код из патча, заглушки Mobius.

Гонка воспроизводится без потоков: getTarget() заглушки обнуляет цель сразу после чтения с заданным номером.
Прежний код из того же патча обязан на этом упасть, иначе проверка ничего не ловит."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
NAME = "0660-attackable-target-race.patch"
OLD_CORE = {"AttackableAI", "SummonAI"}                     # High Five, Interlude, Эпилог: питомец подбирает предмет
NEW_CORE = {"AttackableAI", "SummonAI", "DoppelgangerAI"}   # Classic и Essence: питомец и двойник запоминают цель перед кастом
FILES = {"ct26_highfive": OLD_CORE, "interlude": OLD_CORE, "epilogue": OLD_CORE, "classic_tales": NEW_CORE, "ess_crow": NEW_CORE}


def images(cid):
    """Куски патча по файлам: {класс: [(было, стало), …]}."""
    text = (ROOT / "patches" / cid / NAME).read_bytes().decode("utf-8").replace("\r\n", "\n")
    result = {}
    for part in re.split(r"^--- a/", text, flags=re.M)[1:]:
        hunks = []
        for hunk in re.split(r"^@@ .*\n", part, flags=re.M)[1:]:
            lines = hunk.splitlines()
            hunks.append(tuple("\n".join(x[1:] for x in lines if not x.startswith(skip)) for skip in "+-"))
        result[Path(part.splitlines()[0]).stem] = hunks
    return result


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


def mob_class(name, home, corpse):
    """Хвост thinkActive из двух кусков. Между ними в Mobius одна строка return, начало и конец метода дописаны."""
    return (f"static class {name} extends AI {{\nvoid act()\n{{\nfinal Creature npc = _actor;\nif (npc.stays)\n{{\n{home}\nreturn;\n{corpse}\n"
            'log.add("дальше");\n}\n}\n')


def pickup_class(name, pickup):
    return f"static class {name} extends AI {{\n{pickup[:pickup.index('private void thinkInteract')]}\nvoid act() {{ thinkPickUp(); }}\n}}\n"


def cast_class(name, cast):
    """Начало setIntentionCast; ветка else обрывается на скобке и дописана как в Mobius."""
    brace = "" if cast.lstrip().startswith("{") else "{\n"
    return (f"static class {name} extends AI {{\nvoid remember()\n{brace}{cast}\n_lastAttack = null;\n}}\n}}\n"
            "void act() { remember(); log.add(_lastAttack); }\n}\n")


class AttackableTargetRaceTest(unittest.TestCase):
    def test_target_is_read_once(self):
        for cid, files in FILES.items():
            hunks = images(cid)
            self.assertEqual(set(hunks), files, cid)
            for name, pairs in hunks.items():
                with self.subTest(f"{cid} {name}"):
                    self.assertGreater(sum(old.count("getTarget()") for old, _ in pairs), 1)
                    self.assertEqual(sum(new.count("getTarget()") for _, new in pairs), 1)

    def test_target_cleared_between_check_and_use(self):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime, JAVA_HOME или PATH")
        classes, calls = [], []
        for cid in FILES:
            hunks = images(cid)
            kinds = {"Mob": lambda name, i: mob_class(name, *(h[i] for h in hunks["AttackableAI"]))}
            if "DoppelgangerAI" in hunks:
                kinds["Pet"] = lambda name, i: cast_class(name, hunks["SummonAI"][0][i])
                kinds["Clone"] = lambda name, i: cast_class(name, hunks["DoppelgangerAI"][0][i])
            else:
                kinds["PickUp"] = lambda name, i: pickup_class(name, hunks["SummonAI"][0][i])
            for kind, build in kinds.items():
                name = f"{cid}{kind}"
                classes += [build(f"{name}Old", 0), build(f"{name}New", 1)]
                calls.append(f'check("{name}", {name}Old::new, {name}New::new);')
        source = STUBS.replace("/*classes*/", "\n".join(classes)).replace("/*calls*/", "\n".join(calls))
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "TargetRace.java"
            file.write_bytes(source.encode())
            result = subprocess.run([str(java), "-Xmx128m", "-Dfile.encoding=UTF-8", str(file)],
                                    timeout=60, capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("OK", result.stdout)


STUBS = r"""
import java.util.*;
import java.util.function.*;
public class TargetRace {
    enum Intention { ACTIVE, ATTACK }
    static class NpcConfig { static int MAX_DRIFT_RANGE = 300; static boolean ATTACKABLES_CAMP_PLAYER_CORPSES; }
    static class WorldObject {
        final String name;
        boolean invisible, far;
        WorldObject(String name) { this.name = name; }
        boolean isInvisible() { return invisible; }
        boolean isPlayer() { return this instanceof Player; }
        boolean isCreature() { return this instanceof Creature; }
        boolean isItem() { return !isCreature(); }
        Player asPlayer() { return (Player) this; }
        Creature asCreature() { return (Creature) this; }
        public String toString() { return name; }
    }
    static class Territory { boolean inside; boolean isInsideZone(int x, int y) { return inside; } }
    static class Spawn {
        Territory territory;
        Territory getSpawnTerritory() { return territory; }
        boolean hasSpawnTerritory() { return territory != null; }
        boolean isInsideSpawnTerritory(int x, int y) { return territory.inside; }
    }
    static class Creature extends WorldObject {
        List<Object> log;
        boolean dead, walker, stays;
        double distance;
        Spawn spawn;
        Creature(String name) { super(name); }
        boolean isAlikeDead() { return dead; }
        boolean isWalker() { return walker; }
        Spawn getSpawn() { return spawn; }
        int getX() { return 1; }
        int getY() { return 2; }
        double calculateDistance2D(Spawn to) { return distance; }
        void setWalking() { log.add("шагом"); }
        void returnHome() { log.add("домой"); }
        Creature asSummon() { return this; }
        // Как Pet.doPickupItem: null здесь не ждут.
        void doPickupItem(WorldObject object) { log.add(object.isItem() ? "поднял " + object : "не предмет"); }
    }
    static class Player extends Creature { Player(String name) { super(name); } }
    static abstract class AI {
        final Creature _actor = new Creature("моб");
        final List<Object> log = _actor.log = new ArrayList<>();
        Intention _intention = Intention.ATTACK;
        Creature _lastAttack = new Creature("старая цель");
        WorldObject target;
        int reads, clearAfter;
        WorldObject getTarget() {
            final WorldObject seen = target;
            if (++reads == clearAfter) { target = null; }  // чужой поток обнулил цель сразу после этого чтения
            return seen;
        }
        Intention getIntention() { return _intention; }
        void stopAvoidTask() {}
        void setIntentionIdle() { log.add("ожидание"); }
        // Как в CreatureAI: null обе проверки переносят.
        boolean checkTargetLost(WorldObject object) { if (object == null) { log.add("цели нет"); } return object == null; }
        boolean maybeMoveToPawn(WorldObject object, int offset) { if ((object == null) || !object.far) { return false; } log.add("идёт"); return true; }
        abstract void act();
    }
    /*classes*/

    static void expect(boolean ok, String what) { if (!ok) { throw new AssertionError(what); } }

    static List<WorldObject> targets() {
        List<WorldObject> result = new ArrayList<>();
        result.add(null);
        for (int bits = 0; bits < 4; bits++) {
            Creature mob = new Creature("моб" + bits), player = new Player("игрок" + bits);
            WorldObject item = new WorldObject("предмет" + bits);
            for (WorldObject object : new WorldObject[] {mob, player, item}) { object.invisible = object.far = (bits & 1) != 0; result.add(object); }
            mob.dead = player.dead = (bits & 2) != 0;
        }
        return result;
    }

    /** Один проход в заданной обстановке. null — NullPointerException. */
    static List<Object> run(Supplier<AI> create, int scene, WorldObject target, int clearAfter) {
        AI ai = create.get();
        ai._intention = (scene & 1) != 0 ? Intention.ATTACK : Intention.ACTIVE;
        ai._actor.walker = (scene & 2) != 0;
        ai._actor.stays = (scene & 4) != 0;
        ai._actor.distance = (scene & 8) != 0 ? 1000 : 0;
        NpcConfig.ATTACKABLES_CAMP_PLAYER_CORPSES = (scene & 16) != 0;
        if ((scene & 32) != 0) {
            ai._actor.spawn = new Spawn();
            if ((scene & 64) != 0) { ai._actor.spawn.territory = new Territory(); ai._actor.spawn.territory.inside = (scene & 128) != 0; }
        }
        ai.target = target;
        ai.clearAfter = clearAfter;
        try { ai.act(); return ai.log; } catch (NullPointerException e) { return null; }
    }

    static void check(String name, Supplier<AI> before, Supplier<AI> after) {
        int crashes = 0;
        Set<List<Object>> outcomes = new HashSet<>();
        for (int scene = 0; scene < 256; scene++) {
            for (WorldObject target : targets()) {
                String where = name + ", обстановка " + scene + ", цель " + target;
                List<Object> calm = run(after, scene, target, 0);
                expect(calm != null, where + ": NPE без гонки");
                expect(calm.equals(run(before, scene, target, 0)), where + ": без гонки поведение изменилось");
                outcomes.add(calm);
                for (int read = 1; read <= 7; read++) {
                    expect(calm.equals(run(after, scene, target, read)), where + ": после патча гонка видна, чтение " + read);
                    if (run(before, scene, target, read) == null) { crashes++; }
                }
            }
        }
        expect(outcomes.size() > 2, name + ": обстановки не различаются");
        expect(crashes > 0, name + ": прежний код обязан упасть");
        System.out.println(name + ": исходов " + outcomes.size() + ", падений прежнего кода " + crashes);
    }

    public static void main(String[] args) {
        /*calls*/
        System.out.println("OK");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
