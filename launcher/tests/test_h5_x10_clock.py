# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Часы High Five в последней записи глобальных переменных и запоздалый тик."""
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]
WORLD = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/world/X10World.java"


class ClockShutdownTest(unittest.TestCase):
    def test_single_final_save(self):
        source = WORLD.read_text(encoding="utf8")
        self.assertNotIn("addShutdownHook", source)
        fields = source[source.index("private static final String CLOCK"):source.index("static synchronized void start()")]
        methods = source[source.index("static long activeSeconds()"):source.index("private static void tick()")]
        run_java(self, "class Check {\n" + fields + methods + MODEL)


MODEL = """
    static class System {
        static long now;
        static long nanoTime() { return now; }
    }
    static class GlobalVariablesManager {
        static final GlobalVariablesManager db = new GlobalVariablesManager();
        static GlobalVariablesManager getInstance() { return db; }
        long memory, persisted;
        int writes, updates;
        boolean closed;
        void set(String key, long value) {
            assert !closed && key.equals("L2HubX10ActiveSeconds");
            updates++;
            memory = value;
        }
        boolean storeMe() {
            assert !closed;
            writes++;
            persisted = memory;
            return true;
        }
    }
    public static void main(String[] args) {
        var db = GlobalVariablesManager.getInstance();
        saveClock();
        assert db.updates == 0 && db.writes == 0;
        enabled = true;
        savedSeconds = 350;
        startedNanos = 9_000_000_000L;
        System.now = startedNanos + 10_000_000_000L;
        saveClock();
        assert db.persisted == 360 && db.writes == 1;
        System.now += 57_900_000_000L;
        prepareClockForShutdown();
        assert db.memory == 417 && db.persisted == 360 && db.writes == 1;
        db.storeMe();
        db.closed = true;
        System.now += 8_000_000_000L;
        saveClock();
        prepareClockForShutdown();
        assert db.persisted == 417 && db.updates == 2 && db.writes == 2;
    }
}
"""
