# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Ошибка в середине прохода не задерживает соседа и следующий такт."""
from pathlib import Path
import unittest

from l2hub.patching import parse_patch

try:
    from .test_hunter_market_chat import ROOT, run_java
except ImportError:
    from test_hunter_market_chat import ROOT, run_java


TASKS = {"AttackStance", "AutoPotion", "CreatureSee", "Decay", "ItemLifeTime", "ItemMana",
         "PvpFlag", "RandomAnimation", "Respawn", "SpawnGroup"}


def extract(blocks, signature):
    block, = (b for b in blocks if signature in b)
    pos = block.index(signature)
    return block[pos:block.index("\n\t}", pos) + 3]


class TaskGuardsTest(unittest.TestCase):
    def test_all_chronicles(self):
        variants = {}
        clients = set()
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            patch, = (ROOT / "patches" / cid).glob("*-task-guards.patch")
            names = set()
            for change in parse_patch(patch.read_bytes()):
                blocks = [b"".join(new).decode() for _, _, _, new in change.hunks]
                name = Path(change.path).stem.removesuffix("TaskManager")
                names.add(name)
                if name == "Player":
                    methods = []
                    for sig in ("void sendPacket(ServerPacket packet)", "int isOnlineInt()", "boolean isInOfflineMode()"):
                        s = extract(blocks, "public " + sig)
                        methods.append(s)
                        self.assertEqual(s.count("_client"), 1, (cid, sig))
                        self.assertIn("final GameClient client = _client;", s)
                    clients.add("\n".join(methods))
                    code = "\n".join(blocks)
                    self.assertEqual(code.count("final Summon pet = "), 1)
                    self.assertNotIn("new RelationChanged(_summon,", code)
                    self.assertNotIn("if (hasSummon())", code)
                    continue
                body = extract(blocks, "public void run()")
                variants.setdefault((name, body), len(variants))
            self.assertEqual(names, TASKS | {"Player"}, cid)

        # Общие тела проверяем один раз, в том числе обе ветви там, где различаются питомцы и спавн.
        classes = []
        checks = ["Session.verify();"]
        for (name, body), i in variants.items():
            classes.append(f"static class Tick{i} extends Check {{\n{body}\n}}")
            checks.append(f'new Tick{i}().verify("{name}");')
        harness = STAND.replace("// TASKS", "\n".join(classes)).replace("// RUN", "\n".join(checks))
        self.assertEqual(len(clients), 1)
        run_java(self, harness.replace("// PLAYER", clients.pop()))


STAND = r"""
import java.util.Map.Entry;

abstract class Check {
    static final Logger LOGGER = Logger.getLogger("check.tasks");
    boolean _working;
    abstract public void run();
    static final long COMBAT_TIME = 15000;
    static final Set<Player> PLAYERS = new LinkedHashSet<>();
    static final Set<Creature> CREATURES = new LinkedHashSet<>();
    static final Map<Creature, Long> CREATURE_ATTACK_STANCES = new LinkedHashMap<>();
    static final Map<Creature, Long> DECAY_SCHEDULES = new LinkedHashMap<>();
    static final Map<Item, Long> ITEMS = new LinkedHashMap<>();
    static final Map<Npc, Long> PENDING_ANIMATIONS = new LinkedHashMap<>();
    static final Map<Npc, Long> PENDING_RESPAWNS = new LinkedHashMap<>();
    static final Queue<PendingGroupSpawn> PENDING_SPAWNS = new ArrayDeque<>();
    static int calls, failure, logged;
    static Check running;
    static Spawn spawn;

    static void visit() {
        ++calls;
        if (calls == 1) running.run();
        if (calls != 2) return;
        if (failure == 1) throw new IllegalStateException("one");
        if (failure == 2) throw new AssertionError("fatal");
    }

    void tick(String name, int mode) {
        CREATURE_ATTACK_STANCES.clear();
        PLAYERS.clear();
        CREATURES.clear();
        DECAY_SCHEDULES.clear();
        ITEMS.clear();
        PENDING_ANIMATIONS.clear();
        PENDING_RESPAWNS.clear();
        PENDING_SPAWNS.clear();
        spawn = new Spawn();
        for (int i = 0; i < 3; i++) {
            var p = new Player();
            CREATURE_ATTACK_STANCES.put(p, 0L);
            PLAYERS.add(p);
            CREATURES.add(p);
            DECAY_SCHEDULES.put(p, 0L);
            ITEMS.put(new Item(), 0L);
            PENDING_ANIMATIONS.put(new Npc(), 0L);
            PENDING_RESPAWNS.put(new Npc(), 0L);
            PENDING_SPAWNS.add(new PendingGroupSpawn());
        }
        running = this;
        failure = mode;
        calls = logged = 0;
        boolean fatal = false;
        try { run(); }
        catch (AssertionError e) {
            if (!"fatal".equals(e.getMessage())) throw e;
            fatal = true;
        }
        assert fatal == (mode == 2) : name;
        assert !_working : name;
        assert logged == (mode == 1 ? 1 : 0) : name;
        assert calls == (fatal ? 2 : 3) : name + " " + calls;
        if (name.equals("Respawn")) assert spawn._scheduledCount == 3 - calls : name;
    }

    void verify(String name) {
        tick(name, 0);
        tick(name, 1);
        tick(name, 0);
        tick(name, 2);
        tick(name, 0);
    }

    public static void main(String[] args) {
        LOGGER.setUseParentHandlers(false);
        LOGGER.addHandler(new Handler() {
            public void publish(LogRecord row) {
                assert row.getLevel() == Level.WARNING;
                assert row.getThrown() instanceof IllegalStateException;
                logged++;
            }
            public void flush() {}
            public void close() {}
        });
        // RUN
    }

    // Без клиента, с активным клиентом и с отключённым, при обоих значениях признака входа.
    static class Session {
        boolean _isOnline;
        GameClient _client;
        record ServerPacket() {}
        static class GameClient {
            final boolean detached;
            ServerPacket sent;
            GameClient(boolean detached) { this.detached = detached; }
            boolean isDetached() { return detached; }
            void sendPacket(ServerPacket p) { sent = p; }
        }
        // PLAYER

        static void verify() {
            Session s = new Session();
            for (boolean online : new boolean[] {false, true}) {
                s._isOnline = online;
                for (GameClient c : new GameClient[] {null, new GameClient(false), new GameClient(true)}) {
                    s._client = c;
                    ServerPacket packet = new ServerPacket();
                    s.sendPacket(packet);
                    assert c == null || c.sent == packet;
                    assert s.isInOfflineMode() == (c == null || c.detached);
                    assert s.isOnlineInt() == ((!online || c == null) ? 0 : c.detached ? 2 : 1);
                }
            }
        }
    }

    // Соседние классы сводим к одному вызову visit() на запись.
    static class Actor {
        int getObjectId() { return 7; }
    }
    static class Creature extends Actor {
        void updateSeenCreatures() { visit(); }
        void onDecay() { visit(); }
        void broadcastPacket(AutoAttackStop p) { visit(); }
        Creature getAI() { return this; }
        void setAutoAttacking(boolean flag) {}
        boolean isPlayer() { return true; }
        Player asPlayer() { return (Player) this; }
        boolean hasSummon() { return false; }
        Summon getPet() { return null; }
        Map<Integer, Summon> getServitors() { return Map.of(); }
    }
    static class Summon extends Creature {}
    record AutoAttackStop(int id) {}
    static class Player extends Creature {
        void clearDamageTaken() {}
        Summon getSummon() { return null; }
        long getPvpFlagLasts() { return 0; }
        void stopPvPFlag() { visit(); }
        void updatePvPFlag(int i) {}
        boolean isInOfflineMode() { return false; }
        boolean isAlikeDead() { visit(); return false; }
        int isOnlineInt() { return 1; }
        boolean isInOlympiadMode() { return false; }
        void sendMessage(String text) {}
        Player getInventory() { return this; }
        Item getItemByItemId(int id) { return null; }
        Player getStatus() { return this; }
        double getCurrentHp() { return 1; }
        double getCurrentCp() { return 1; }
        double getCurrentMp() { return 1; }
        double getMaxHp() { return 1; }
        double getMaxCp() { return 1; }
        double getMaxMp() { return 1; }
    }
    static class Item extends Actor {
        final Player owner = new Player();
        Player asPlayer() { return owner; }
        void endOfLife() { visit(); }
        void decreaseMana(boolean use) { visit(); }
        boolean isEquipped() { return true; }
        int getCount() { return 1; }
        Object getEtcItem() { return this; }
    }
    static class Npc extends Creature {
        void onRandomAnimation(int id) { visit(); }
        Spawn getSpawn() { return spawn; }
        boolean isInActiveRegion() { return true; }
        boolean isAttackable() { return false; }
        boolean isDead() { return false; }
        boolean isInCombat() { return false; }
        boolean isMoving() { return false; }
        boolean isStunned() { return false; }
        boolean isSleeping() { return false; }
        boolean isParalyzed() { return false; }
        boolean hasBlockActions() { return false; }
    }
    static class Spawn {
        int _scheduledCount = 3;
        String getName() { return "test"; }
        void respawnNpc(Npc npc) { visit(); }
        void spawnUnits(Object e, int count) { visit(); }
        void spawnUnits(Object e, int count, Object instance) { visit(); }
    }
    static class PendingGroupSpawn {
        Spawn _group = spawn;
        long _time;
        Object _entry, _instance;
    }
    static class AutoPotionsConfig {
        static boolean AUTO_POTIONS_IN_OLYMPIAD, AUTO_HP_ENABLED, AUTO_CP_ENABLED, AUTO_MP_ENABLED;
        static int AUTO_HP_PERCENTAGE, AUTO_CP_PERCENTAGE, AUTO_MP_PERCENTAGE;
        static int[] AUTO_HP_ITEM_IDS, AUTO_CP_ITEM_IDS, AUTO_MP_ITEM_IDS;
    }
    static class ItemHandler {
        static ItemHandler getInstance() { return null; }
        ItemHandler getHandler(Object item) { return null; }
        void onItemUse(Player p, Item item, boolean flag) {}
    }
    boolean usePotion(Player p, Item item) { return true; }
    void remove(Player p) { PLAYERS.remove(p); }
    static class GeneralConfig {
        static int MIN_MONSTER_ANIMATION, MAX_MONSTER_ANIMATION, MIN_NPC_ANIMATION, MAX_NPC_ANIMATION;
    }
    static class Rnd {
        static int get(int min, int max) { return min; }
    }
    // TASKS
}
"""
