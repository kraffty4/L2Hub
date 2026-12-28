# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Вход охотника из сохранения. Настоящие методы Java, часы и участники мира подставные."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def method(text, header):
    start = text.index("\t" + header)
    return text[start:text.index("\n\t}", start) + 3]


class HunterEntryTest(unittest.TestCase):
    def test_spawn_path(self):
        manager = (CORE / "PhantomManager.java").read_text(encoding="utf8")
        hunters = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        spawn = method(manager, "public synchronized Player spawnHunter(")
        self.assertIn("enterWorld(phantom, template, existed ? hunterEntry(phantom, location) : location);", spawn)
        self.assertLess(spawn.index("restoreEffects()"), spawn.index("hunterEntry("))
        self.assertEqual(manager.count("hunterEntry("), 2)
        self.assertIn("hunter.entryProtected = player.isSpawnProtected();", method(hunters, "private void spawn("))
        first = method(hunters, "private void tick(")
        self.assertLess(first.index("player.setSpawnProtection(false);"), first.index("think(hunter, player, now);"))

    def test_saved_and_live_hunters(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        manager = (CORE / "PhantomManager.java").read_text(encoding="utf8")
        hunters = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        tick = method(hunters, "private void tick(")
        tick = tick[tick.index("if (hunter.entryProtected)"):tick.index("think(hunter, player, now);")]
        source = (WORLD.replace("/* вход */", method(manager, "private static Location hunterEntry("))
                  .replace("/* защита */", method(hunters, "static void protectEntry("))
                  .replace("/* первый ход */", tick))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_text(source, encoding="utf8")
            result = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=60)
        self.assertEqual(result.returncode, 0, (result.stdout + result.stderr).decode("utf8", "replace"))


WORLD = """
import java.util.logging.Logger;

class Check {
    static final Logger LOGGER = Logger.getLogger("entry");
    static final Location TOWN = new Location(), FIELD = new Location();
    /* вход */

    public static void main(String[] args) {
        Player dead = new Player();
        dead.dead = true;
        dead.hp = 0;
        assert hunterEntry(dead, FIELD) == TOWN;
        assert !dead.dead && dead.hp == 650 && dead.cp == 40 && dead.mp == 90;
        assert dead.instance == 0 && !dead.protectedNow && ThreadPool.task == null;

        // Нулевое восстановление из конфига не должно оставить живого с нулём HP.
        PlayerConfig.RESPAWN_RESTORE_HP = 0;
        dead.dead = true;
        dead.hp = dead.mp = 0;
        assert hunterEntry(dead, FIELD) == TOWN;
        assert dead.hp == 1 && dead.mp == 20 && !dead.dead;

        Player live = new Player();
        assert hunterEntry(live, FIELD) == FIELD;
        assert live.hp == 7 && live.mp == 90 && live.cp == 5 && live.instance == 3;
        assert live.protectedNow && ThreadPool.delay == 4000;
        Hunter hunter = new Hunter();
        hunter.entryProtected = live.isSpawnProtected();
        PhantomHunterManager.think(hunter, live);
        assert !hunter.entryProtected && !live.protectedNow;
        ThreadPool.task.run();

        // Повторный ход не снимает чужую защиту.
        live.setSpawnProtection(true);
        PhantomHunterManager.think(hunter, live);
        assert live.protectedNow;

        // Даже если первый ход пропущен, таймер работает для своего объекта.
        Player slow = new Player();
        assert hunterEntry(slow, FIELD) == FIELD && slow.isSpawnProtected();
        ThreadPool.task.run();
        assert !slow.isSpawnProtected() && live.isSpawnProtected();

        ThreadPool.task = null;
        live.protectionAllowed = false;
        assert hunterEntry(live, FIELD) == FIELD && !live.isSpawnProtected();
        assert ThreadPool.task == null;
    }

    static class Location {}
    static class PhantomManager {}
    static class Hunter { boolean entryProtected; }
    static class PhantomHunterManager {
        static final long TICK = 2000;
        /* защита */
        static void think(Hunter hunter, Player player) { /* первый ход */ }
    }
    static class PlayerConfig {
        static double RESPAWN_RESTORE_HP = 0.65, RESPAWN_RESTORE_MP = 0.2, RESPAWN_RESTORE_CP = 0.4;
    }
    static class ThreadPool {
        static Runnable task;
        static long delay;
        static void schedule(Runnable fn, long ms) { task = fn; delay = ms; }
    }
    static class Player {
        boolean dead, protectedNow, protectionAllowed = true;
        int instance = 3;
        double hp = 7, mp = 90, cp = 5;
        String getName() { return "test"; }
        boolean isDead() { return dead; }
        void setDead(boolean b) { dead = b; }
        int getMaxHp() { return 1000; }
        int getMaxMp() { return 100; }
        int getMaxCp() { return 100; }
        double getCurrentMp() { return mp; }
        double getCurrentCp() { return cp; }
        void setCurrentHp(double n) { assert !dead; hp = n; }
        void setCurrentMp(double n) { assert !dead; mp = n; }
        void setCurrentCp(double n) { assert !dead; cp = n; }
        void setSpawnProtection(boolean b) { protectedNow = protectionAllowed && b; }
        boolean isSpawnProtected() { return protectedNow; }
    }
    static class PhantomCompat { static void setInstanceId(Player p, int id) { p.instance = id; } }
    enum TeleportWhereType { TOWN }
    static class MapRegionData {
        static MapRegionData getInstance() { return new MapRegionData(); }
        Location getTeleToLocation(Player p, TeleportWhereType t) {
            assert p.dead && t == TeleportWhereType.TOWN;
            return TOWN;
        }
    }
}
"""
