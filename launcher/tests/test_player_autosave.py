# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Очередь периодических сохранений. Секундные тики по часам стенда, без ожидания и базы."""
import unittest

try:
    from .test_hunter_market_chat import ROOT, run_java
except ImportError:
    from test_hunter_market_chat import ROOT, run_java


class PlayerAutoSaveTest(unittest.TestCase):
    def test_autosave(self):
        patches = []
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            path, = (ROOT / "patches" / cid).glob("*-player-autosave.patch")
            patches.append(path.read_bytes())
        self.assertEqual(len(set(patches)), 1)

        # В одном блоке есть весь изменённый класс до remove включительно. Статический getInstance не нужен.
        patch = patches[0].decode()
        self.assertEqual(patch.count("\n@@ "), 1)
        body = "\n".join(line[1:] for line in patch.splitlines() if line.startswith(("+", " ")))
        task = body[body.index("class PlayerAutoSaveTaskManager"):].rstrip() + "\n}"
        run_java(self, "import java.util.Map.Entry;\nimport java.util.concurrent.ConcurrentHashMap;\n" + CHECK + task)


CHECK = """
class Check {
    static final PlayerAutoSaveTaskManager task = new PlayerAutoSaveTaskManager();

    static Player add(int number, boolean human) {
        Player p = new Player(number, human);
        task.add(p);
        return p;
    }

    static void tick(int second) {
        Clock.now = second * 1000L;
        Player.botWrites = 0;
        task.run();
    }

    static void population(int n) {
        Clock.now = 0;
        var list = new ArrayList<Player>();
        for (int i = 0; i < n; i++)
            list.add(add(i, i == 0 || i == n/2 || i == n-1));
        for (int s = 1; s <= 3600; s++) {
            tick(s);
            assert Player.botWrites <= (n + 899) / 900;
        }
        for (Player p : list) {
            assert p.saved >= 3 : p.id;
            if (p.client != null) assert p.saved == 4 && p.last == 3600000;
            task.remove(p);
        }
    }

    public static void main(String[] args) {
        for (int n : new int[]{21, 900, 901, 1211, 1300, 3000}) population(n);

        GeneralConfig.CHAR_DATA_STORE_INTERVAL = 0;
        Clock.now = 0;
        var disabled = add(1, true);
        tick(999);
        assert disabled.saved == 0;
        task.remove(disabled);

        // Засидевшийся без клиента и пешка с техническим клиентом пишутся в порядке срока.
        GeneralConfig.CHAR_DATA_STORE_INTERVAL = 60000;
        Clock.now = 0;
        var first = add(2, false);
        first.client = new Client(true);
        Clock.now = 1000;
        var second = add(3, false);
        second.client = new Client(false);
        second.phantom = true;
        var human = add(4, true);
        var gone = add(5, true);
        gone.online = false;
        tick(63);
        assert human.saved == 1 && first.saved == 1 && second.saved == 0;
        gone.online = true;
        tick(64);
        assert gone.saved == 0 && second.saved == 1;
        task.remove(first);
        task.remove(second);
        task.remove(human);
        task.remove(gone);

        // Ошибка одного игрока не останавливает других. Следующий вызов пробует ещё раз.
        Clock.now = 0;
        var bad = add(6, true);
        var next = add(7, true);
        var bot = add(8, false);
        bad.once = () -> { throw new IllegalStateException("test"); };
        tick(60);
        assert bad.saved == 0 && next.saved == 1 && bot.saved == 1;
        tick(65);
        assert bad.saved == 1;
        task.remove(bad);
        task.remove(next);
        task.remove(bot);

        // Выход во время сохранения не возвращает старый объект в очередь.
        Clock.now = 0;
        var leaving = add(9, true);
        leaving.once = () -> task.remove(leaving);
        tick(60);
        tick(120);
        assert leaving.saved == 1;
        var fatal = add(10, true);
        fatal.once = () -> { throw new AssertionError("test"); };
        boolean failed = false;
        try { tick(180); } catch (AssertionError e) { failed = true; }
        assert failed;
        tick(181);
        assert fatal.saved == 1;
        task.remove(fatal);

        Clock.now = 0;
        for (int i = 0; i < 1000; i++) add(20+i, false);
        tick(60);
        assert Player.botWrites == 8;
    }
}
class Clock { static long now; }
class System { static long currentTimeMillis() { return Clock.now; } }
class ThreadPool {
    static void scheduleAtFixedRate(Runnable r, long first, long period) { assert first == 1000 && period == 1000; }
}
class GeneralConfig { static int CHAR_DATA_STORE_INTERVAL = 900000; }
record Client(boolean isDetached) {}
class PhantomManager {
    static final PhantomManager instance = new PhantomManager();
    static PhantomManager getInstance() { return instance; }
    boolean isPhantom(Player p) { return p.phantom; }
}
class Player {
    static int botWrites;
    final int id;
    Client client;
    boolean online = true, phantom;
    int saved;
    long last;
    Runnable once;
    Player(int id, boolean human) {
        this.id = id;
        if (human) client = new Client(false);
    }
    int getObjectId() { return id; }
    boolean isOnline() { return online; }
    Client getClient() { return client; }
    void autoSave() {
        if (client == null || client.isDetached() || phantom) botWrites++;
        else assert botWrites == 0;
        var step = once;
        once = null;
        if (step != null) step.run();
        last = Clock.now;
        saved++;
    }
}
"""
