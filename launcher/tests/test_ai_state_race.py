# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч 0659: чужой поток обнуляет цель слежения, пока движение показывают игроку. Код из патча, заглушки Mobius.

Гонка воспроизводится без потоков: заглушка обнуляет поле ИИ из вызова, который стоит между проверкой и вторым чтением.
Прежний код из того же патча обязан на этом упасть, иначе проверка ничего не ловит."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
NAME = "0659-ai-state-race.patch"
FIELDS = {"ct26_highfive": "_followTarget", "interlude": "_followTarget", "epilogue": "_followTarget",
          "classic_tales": "_target", "ess_crow": "_target"}


def images(cid):
    """Куски AbstractAI до и после патча: [(было, стало), …]."""
    text = (ROOT / "patches" / cid / NAME).read_bytes().decode("utf-8").replace("\r\n", "\n")
    result = []
    for hunk in re.split(r"^@@ .*\n", text, flags=re.M)[1:]:
        lines = hunk.splitlines()
        result.append(tuple("\n".join(x[1:] for x in lines if not x.startswith(skip)) for skip in "+-"))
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


def ai_class(name, field, describe, following, pet):
    """Класс ИИ из кусков патча: describeStateToPlayer, isFollowing и ветка питомца из clientStartAutoAttack.
    Конец describeStateToPlayer (ветка «идёт в точку») патч не трогает, в куске его нет — дописан как в Mobius."""
    type_ = "Creature" if field == "_followTarget" else "WorldObject"
    pet = f"void startAutoAttack()\n{pet}\n}}" if pet else ""
    return (f"static class {name} extends AI {{\n{type_} {field};\n"
            f"void target(WorldObject t) {{ {field} = ({type_}) t; }}\n"
            f"public void describeStateToPlayer(Player player)\n{describe}\nplayer.sendPacket(new MoveToLocation(_actor));\n}}\n}}\n}}\n"
            f"{following[:following.rindex('/**')]}\n{pet}\n}}\n")


class AiStateRaceTest(unittest.TestCase):
    def test_fields_are_read_once(self):
        for cid, field in FIELDS.items():
            with self.subTest(cid):
                describe, following = (new for _, new in images(cid)[-2:])
                self.assertEqual((describe.count(field), following.count(field)), (1, 1))
                self.assertEqual(describe.count("_clientMovingToPawnOffset"), 1)

    def test_field_cleared_between_check_and_use(self):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime, JAVA_HOME или PATH")
        classes, calls = [], []
        for cid, field in FIELDS.items():
            *pet, describe, following = images(cid)
            pet = pet[0] if pet else ("", "")
            self.assertEqual(bool(pet[0]), field == "_followTarget")  # Classic и Essence питомца и так берут один раз
            for i, kind in enumerate(("Old", "New")):
                classes.append(ai_class(f"{cid}{kind}", field, describe[i], following[i], pet[i]))
                calls.append(f'check("{cid}{kind}", {cid}{kind}::new, {str(i == 1).lower()});')
                if pet[i]:
                    calls.append(f'checkPet("{cid}{kind}", new {cid}{kind}(), {cid}{kind}::startAutoAttack, {str(i == 1).lower()});')
        source = STUBS.replace("/*classes*/", "\n".join(classes)).replace("/*calls*/", "\n".join(calls))
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "AiStateRace.java"
            file.write_bytes(source.encode())
            result = subprocess.run([str(java), "-Xmx128m", "-Dfile.encoding=UTF-8", str(file)],
                                    timeout=60, capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("OK", result.stdout)


STUBS = r"""
import java.util.*;
import java.util.function.*;
public class AiStateRace {
    enum Intention { IDLE, FOLLOW }
    static class WorldObject {
        Runnable onCheck = () -> {};
        int getObjectId() { return 7; }
        boolean isCreature() { onCheck.run(); return false; }
    }
    static class Creature extends WorldObject {
        List<Object> sent = new ArrayList<>();
        boolean isCreature() { onCheck.run(); return true; }
        boolean isVisibleFor(Player player) { return true; }
        boolean isMoving() { return true; }
        boolean isPlayer() { return this instanceof Player; }
        Player asPlayer() { return (Player) this; }
        void sendPacket(Object packet) { sent.add(packet); }
        void broadcastPacket(Object packet) { sent.add(packet); }
    }
    static class Summon extends Creature {}
    static class Player extends Creature {
        Summon summon;
        Runnable onSummonCheck = () -> {};
        boolean hasSummon() { boolean has = summon != null; onSummonCheck.run(); return has; }
        Summon getSummon() { return summon; }
    }
    record AutoAttackStart(int id) {}
    record MoveToLocation(Creature creature) {}
    static class MoveToPawn {
        final int target, distance;
        MoveToPawn(Creature creature, WorldObject target, int distance) { this.target = target.getObjectId(); this.distance = distance; }
    }
    static class CreatureFollowTaskManager {
        static final CreatureFollowTaskManager INSTANCE = new CreatureFollowTaskManager();
        static boolean following;
        static CreatureFollowTaskManager getInstance() { return INSTANCE; }
        boolean isFollowing(Creature creature) { return following; }
    }
    static abstract class AI {
        final Player _actor = new Player();
        Intention _intention = Intention.IDLE;
        int _clientMovingToPawnOffset = 40;
        abstract void target(WorldObject target);
        public abstract void describeStateToPlayer(Player player);
    }
    /*classes*/

    static void expect(boolean ok, String what) { if (!ok) { throw new AssertionError(what); } }

    static Object packet(AI ai) {
        Player viewer = new Player();
        ai.describeStateToPlayer(viewer);
        expect(viewer.sent.size() == 1, "один пакет");
        return viewer.sent.get(0);
    }

    static void check(String name, Supplier<AI> create, boolean fixed) {
        // Без гонки старый и новый код шлют одно и то же.
        for (boolean byTask : new boolean[] {true, false}) {
            CreatureFollowTaskManager.following = byTask;
            AI ai = create.get();
            ai._intention = byTask ? Intention.IDLE : Intention.FOLLOW;
            ai.target(new Creature());
            expect(packet(ai) instanceof MoveToPawn p && (p.target == 7) && (p.distance == 40), name + ": идёт за целью");
            ai._clientMovingToPawnOffset = 0;
            expect(packet(ai) instanceof MoveToLocation, name + ": идёт в точку");
            ai._clientMovingToPawnOffset = 40;
            ai.target(null);
            expect(packet(ai) instanceof MoveToLocation, name + ": цели нет");
        }
        CreatureFollowTaskManager.following = false;
        AI idle = create.get();
        idle.target(new Creature());
        expect(packet(idle) instanceof MoveToLocation, name + ": не следует");

        // Чужой поток снимает слежение между проверкой цели и пакетом.
        CreatureFollowTaskManager.following = true;
        AI ai = create.get();
        Creature target = new Creature();
        target.onCheck = () -> { ai.target(null); ai._clientMovingToPawnOffset = 0; };
        ai.target(target);
        try {
            expect(packet(ai) instanceof MoveToPawn p && (p.target == 7) && (p.distance == 40), name + ": пакет из одного чтения");
            expect(fixed, name + ": прежний код обязан упасть");
        } catch (NullPointerException e) {
            expect(!fixed, name + ": NPE после патча");
        }
    }

    static <T extends AI> void checkPet(String name, T ai, Consumer<T> start, boolean fixed) {
        start.accept(ai);
        Summon summon = new Summon();
        ai._actor.summon = summon;
        start.accept(ai);
        expect(summon.sent.size() == 1, name + ": питомец показан в бою");
        ai._actor.onSummonCheck = () -> ai._actor.summon = null;
        try {
            start.accept(ai);
            expect(fixed, name + ": прежний код обязан упасть на питомце");
        } catch (NullPointerException e) {
            expect(!fixed, name + ": NPE питомца после патча");
        }
    }

    public static void main(String[] args) {
        /*calls*/
        System.out.println("OK");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
