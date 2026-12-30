# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Постановка мастера дворянства при загрузке города и эвакуации торговцев Ордой."""
from pathlib import Path
import unittest

from l2hub.patching import apply_file, parse_patch
from tests.test_hunter_market_chat import run_java


ROOT = Path(__file__).resolve().parents[2]
TOWN = "dist/game/data/scripts/custom/L2HubTown/L2HubTown.java"


def source_text(chronicle):
    source = None
    for patch in sorted((ROOT / "patches" / chronicle).glob("*.patch")):
        raw = patch.read_bytes()
        if TOWN.encode() in raw:
            for change in parse_patch(raw):
                if change.path == TOWN:
                    source = apply_file(source, change)
    return source.decode().replace("\r\n", "\n")


def town(chronicle):
    text = source_text(chronicle)
    start = text.index("private static final int TOWN_BUFFER")
    end = text.index("\n\t}", text.index("private void run(int attempt)")) + 3
    return text[start:end]


class TownSpawnOrder(unittest.TestCase):
    def test_wait_for_spawn_data(self):
        code = town("ct26_highfive")
        for chronicle in ("interlude", "epilogue"):
            self.assertEqual(town(chronicle), code)
        run_java(self, CHECK.replace("// TOWN", code))

    def test_evacuated_shop(self):
        text = source_text("ct26_highfive")
        self.assertIn("final Spawn shop = nearestShopSpawn(buffer);", text)
        start = text.index("private static Spawn nearestShopSpawn(")
        end = text.index("\n\t}", start) + 3
        run_java(self, EVACUATION.replace("// SHOP", text[start:end]))


EVACUATION = """
class Check {
    static final int TOWN_SHOP = 50010;
    static record Npc(int x, int y) {
        double calculateDistance2D(Spawn s) { return Math.hypot(x - s.x(), y - s.y()); }
    }
    static record Spawn(int x, int y, Npc getLastSpawn) {}
    static class SpawnTable {
        static Spawn[] shops;
        static SpawnTable getInstance() { return new SpawnTable(); }
        Spawn[] getSpawns(int id) { assert id == TOWN_SHOP; return shops; }
    }
    // SHOP
    public static void main(String[] args) {
        Npc dion = new Npc(15551, 142888);
        Npc gludio = new Npc(-12672, 122776);
        Spawn local = new Spawn(15690, 142939, gludio);
        Spawn foreign = new Spawn(-12690, 122739, new Npc(15552, 142888));
        Spawn overlap = new Spawn(dion.x(), dion.y(), dion);
        Spawn limit = new Spawn(dion.x() + 400, dion.y(), null);
        Spawn farther = new Spawn(dion.x() + 399, dion.y(), null);
        SpawnTable.shops = new Spawn[] {farther, foreign, local, overlap};
        assert nearestShopSpawn(dion) == local;
        assert nearestShopSpawn(gludio) == foreign;
        SpawnTable.shops = new Spawn[] {overlap, limit, foreign};
        assert nearestShopSpawn(dion) == null;
        SpawnTable.shops = new Spawn[] {farther};
        assert nearestShopSpawn(dion) == farther;
        SpawnTable.shops = new Spawn[0];
        assert nearestShopSpawn(dion) == null;
    }
}
"""


CHECK = """
class Check {
    public static void main(String[] args) {
        L2HubTown.start(false, false, true);
        ThreadPool.tick(); // пока пусто, не запускаем загрузку сами
        assert !SpawnData.loaded && ThreadPool.next != null;
        SpawnTable.buffers = 2;
        SpawnTable.shops = 1; // первая пара и один баффер в Дионе
        ThreadPool.tick();
        assert ThreadPool.next == null;
        assert L2HubTown.placed == 2;
        assert SpawnTable.buffers == 0 && SpawnTable.shops == 0;

        SpawnData.loaded = false;
        L2HubTown.start(true, false, false);
        for (int i = 0; i < 100 && ThreadPool.next != null; i++) ThreadPool.tick();
        assert !SpawnData.loaded && ThreadPool.next == null; // спавны отключены

        SpawnTable.buffers = 2;
        SpawnTable.shops = 1;
        L2HubTown.start(true, false, false);
        ThreadPool.tick();
        assert SpawnData.loaded && SpawnTable.shops == 0 && SpawnTable.buffers == 2;
        assert L2HubTown.placed == 2;
    }
}
class ThreadPool {
    static Runnable next;
    static void schedule(Runnable r, long delay) { assert next == null; next = r; }
    static void tick() { Runnable r = next; next = null; r.run(); }
}
class SpawnTable {
    static int buffers, shops;
    static SpawnTable getInstance() { return new SpawnTable(); }
    int getSpawnCount(int id) { return id == 50008 ? buffers : shops; }
}
class SpawnData {
    static boolean loaded;
    static SpawnData getInstance() {
        // При входе в уже инициализируемый SingletonHolder дождёмся оставшегося магазина.
        assert SpawnTable.buffers == 2 && SpawnTable.shops == 1;
        SpawnTable.shops++;
        loaded = true;
        return new SpawnData();
    }
}
class L2HubTown {
    static final Logger LOGGER = Logger.getAnonymousLogger();
    static int placed;
    static void start(boolean buffer, boolean shop, boolean noblesse) {
        new L2HubTown(buffer, shop, noblesse);
    }
    static int spawnNoblesse() {
        assert SpawnTable.buffers == 2 && SpawnTable.shops == 2;
        placed += 2;
        return 2;
    }
    static int remove(int id) {
        assert SpawnData.loaded;
        if (id == TOWN_BUFFER) SpawnTable.buffers = 0;
        else SpawnTable.shops = 0;
        return 2;
    }
    // TOWN
}
"""
