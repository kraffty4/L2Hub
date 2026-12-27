"""При отключении HunterQuests таймер взятого квеста стоит до следующего включения."""
import unittest

from tests.test_hunter_market_chat import method, run_java


class HunterQuestsTest(unittest.TestCase):
    def test_paused_quest_survives_another_shift(self):
        run_java(self, TEST + method("HunterManager", "private void restoreQuest(")
                 + method("HunterManager", "private static void saveQuest(") + "\n}")


TEST = """
class Check {
    static final String QUEST_VARIABLE = "given", QUEST_TAKEN_VARIABLE = "taken";
    static final Logger LOGGER = Logger.getLogger("test");
    static final int QUEST_SAVE_INTERVAL = 300000;
    static class Hunter { int questLevel; boolean questReady; long questUntil, questSaved; }
    static class Rnd { static long get(long x) { return 0; } }
    static class PhantomHuntersConfig { static boolean HUNTER_QUESTS; }
    static class Player {
        String value = "20;900000";
        int reads, saves;
        Player getVariables() { return this; }
        int getInt(String key, int def) { return def; }
        String getString(String key, String def) { reads++; return value; }
        String getName() { return "pawn"; }
        int getLevel() { return 22; }
        void remove(String key) { value = null; }
        void set(String key, String v) { value = v; }
        void storeMe() { saves++; }
    }
    public static void main(String[] args) {
        final Check m = new Check();
        final Player p = new Player();
        final Hunter h = new Hunter();
        // Перед входом охотник мог играть при включённом ключе.
        h.questLevel=20;
        h.questReady=true;
        m.restoreQuest(h, p, 1000);
        if (h.questLevel > 0) saveQuest(h, p, 1201000);
        assert "20;900000".equals(p.value) : "при выключенных квестах изменился остаток " + p.value;
        assert h.questLevel == 0 && !h.questReady && p.reads == 0 && p.saves == 0;
        PhantomHuntersConfig.HUNTER_QUESTS = true;
        m.restoreQuest(h, p, 1301000);
        assert h.questLevel == 20 && h.questUntil == 2201000;
        saveQuest(h, p, 1901000);
        assert "20;300000".equals(p.value) && p.reads == 1 && p.saves == 1 : p.value;
    }
"""
