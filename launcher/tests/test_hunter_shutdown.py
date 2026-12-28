# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Остановка мира до тика, при поиске героя и между двумя входами охотников; база пропала до тика и посреди него."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
MANAGER = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java"


class ShutdownTickTest(unittest.TestCase):
    def test_shutdown_even_without_budget(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")

        src = MANAGER.read_text(encoding="utf8")
        begin = src.index("\tprivate void tick()")
        end = src.index("\n\t}", begin) + 3
        # Отключённый персонаж не найден. Ветвь для присутствующего в мире игрока не нужна.
        online = src.index("\n\t\t\t\tif (!_wanted ||", begin, end)
        catch = src.index("\n\t\t\t}\n\t\t\tcatch", online, end)
        tick = src[begin:online] + "\n\t\t\t\tthrow new AssertionError();" + src[catch:end]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "ShutdownTick.java"
            # Героев хозяина (раздел 4.250) здесь нет: проверяется только общий список.
            tick = tick.replace("for (Hunter hunter : _hunters.guests.values())", "for (Hunter hunter : List.<Hunter>of())").replace("guest(hunter, now);", "")
            path.write_bytes((STUBS + tick + CASES).encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


STUBS = """
import java.util.*;
import java.util.logging.*;
class ShutdownTick {
    static final Logger LOGGER = Logger.getAnonymousLogger();
    static class PhantomHuntersConfig {
        static boolean HUNTER_TOWN_ERRANDS=true;
        static boolean HUNTER_TICK_BUDGET, HUNTER_PATH_STATES;
        static final long HUNTER_SPAWN_TICK_MS = 60000;
    }
    static class Shutdown {
        static final Shutdown hook = new Shutdown();
        static Shutdown getInstance() { return hook; }
        boolean isAlive() { return closing; }
    }
    static class Queue {
        void limitBacklog(boolean value){}
        boolean open;
        void begin(boolean enabled) { assert !open; open = true; }
        void end() { assert open; open = false; }
    }
    static class PhantomPersons { static boolean mayEnter(String name) { return true; } }
    static class Player {}
    static class Hunter {
        Object question;
        boolean scheduled = true;
        long retryAt;
        Hunter template = this;
        String getName() { return "test"; }
        boolean expired(long now) { return true; }
    }
    static class PhantomManager {
        static final PhantomManager instance = new PhantomManager();
        static PhantomManager getInstance() { return instance; }
        Player getPhantom(Hunter template) {
            lookups++;
            if (stopOnLookup) closing = true;
            return null;
        }
    }
    static class PhantomDatabase {
        static long SLOW = Long.MAX_VALUE;
        static int asked, answers = Integer.MAX_VALUE;
        boolean down(long now) { return ++asked > answers; }
    }
    final PhantomDatabase _database = new PhantomDatabase();
    static boolean closing, stopOnLookup, stopOnEntry;
    static int controls, lookups, entered;
    final int CONTROL_INTERVAL = 1;
    final boolean _wanted = true;
    long _lastControl;
    static class PhantomCompat {static boolean MARKET_GEAR=true;}
    final Queue TOWN_FINISH = new Queue(), TOWN_RETURN = new Queue();
    final Queue SAVES = new Queue(), GATE_QUEUE = new Queue();
    final Map<Integer, Hunter> ROUTES = Map.of();
    final Map<Integer, Hunter> _hunters = Map.of(1, new Hunter(), 2, new Hunter());
    void control(long now) { controls++; }
    void spawn(Hunter h, long now) { entered++; if (stopOnEntry) closing = true; }
    void noteTick(long elapsed, long now) {}
    static class PhantomFarLife { static PhantomFarLife getInstance() { return new PhantomFarLife(); } void tickTook(long nanos) {} void after(Player p, Object spot, String phase, long now) {} }
"""

CASES = """
    static void runCase(boolean budget, int mode, int c, int l, int n) {
        PhantomHuntersConfig.HUNTER_TICK_BUDGET = budget;
        controls = lookups = entered = 0;
        closing = mode == 1;
        stopOnLookup = mode == 2;
        stopOnEntry = mode == 3;
        PhantomDatabase.asked = 0;
        PhantomDatabase.answers = mode == 4 ? 0 : mode == 5 ? 2 : Integer.MAX_VALUE;
        // Думали долго — спрашиваем базу; быстрый тик её не спрашивает.
        PhantomDatabase.SLOW = mode == 5 ? -1 : Long.MAX_VALUE;
        var world = new ShutdownTick();
        world.tick();
        assert controls == c && lookups == l && entered == n :
            "budget=" + budget + " mode=" + mode + " control=" + controls + " lookups=" + lookups + " entered=" + entered;
        assert !world.SAVES.open && !world.GATE_QUEUE.open && !world.TOWN_FINISH.open && !world.TOWN_RETURN.open;
        assert mode != 0 || PhantomDatabase.asked == 1 : "лишний вопрос базе: " + PhantomDatabase.asked;
    }
    public static void main(String[] args) {
        for (boolean budget : new boolean[] {false, true}) {
            runCase(budget, 0, 1, 2, 2);
            runCase(budget, 1, 0, 0, 0);
            runCase(budget, 2, 1, 1, 0);
            runCase(budget, 3, 1, 1, 1);
            runCase(budget, 4, 0, 0, 0);
            runCase(budget, 5, 1, 1, 1);
        }
    }
}
"""
