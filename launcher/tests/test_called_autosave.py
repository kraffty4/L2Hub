# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сроки вызванных героев High Five и выход во время очереди сохранений."""
import unittest

from l2hub.patching import apply_file, parse_patch

try:
    from .test_hunter_market_chat import ROOT, run_java
except ImportError:
    from test_hunter_market_chat import ROOT, run_java


class CalledAutoSaveTest(unittest.TestCase):
    def test_players_and_called(self):
        folder = ROOT / "patches/ct26_highfive"
        core, = parse_patch((folder / "0820-player-autosave.patch").read_bytes())
        extra, = parse_patch((folder / "0823-called-autosave.patch").read_bytes())
        self.assertEqual(core.path, extra.path)
        # Общий патч содержит весь диспетчер от полей до remove. Проверяем их в том же порядке, что и сборщик.
        (_, first, _, lines), = core.hunks
        part = b"\n" * (first - 1) + b"".join(lines)
        updated = apply_file(part, extra)
        self.assertEqual(apply_file(updated, extra, reverse=True), part)
        body = updated.decode()
        task = body[body.index("class PlayerAutoSaveTaskManager"):].rstrip() + "\n}"
        module = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom/PhantomAlts.java"
        text = module.read_text(encoding="utf-8-sig")
        start = text.index("public static void saveCalled(")
        guarded = text[start:text.index("\n\t}", start) + 3]
        run_java(self, "import java.util.Map.Entry;\nimport java.util.concurrent.ConcurrentHashMap;\n"
                 + CHECK.replace("// GUARDED", guarded) + task)


CHECK = r"""
class Check {
    static final PlayerAutoSaveTaskManager task = new PlayerAutoSaveTaskManager();
    static final List<Player> members = new ArrayList<>();

    static Player add(int kind) {
        var p = new Player(members.size(), kind);
        members.add(p);
        if (kind == 1) PhantomAlts.SESSIONS.put(p.id, new PhantomAlts.Session(p));
        task.add(p);
        return p;
    }
    static void tick(int second) {
        Clock.now = 1000L * second;
        PhantomAlts.lookups.clear();
        Player.stored.clear();
        task.run();
    }
    static void clear() {
        members.forEach(task::remove);
        members.clear();
        PhantomAlts.SESSIONS.clear();
        Clock.now = 0;
    }

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < 1175; i++) add(2);
        Clock.now = 1000;
        for (int i = 0; i < 4; i++) {
            add(0);
            for (int j = 0; j < 8; j++) add(1);
        }
        tick(899);
        assert Player.stored.isEmpty() && PhantomAlts.lookups.isEmpty();
        tick(900);
        assert Player.stored.equals(List.of(2, 2));
        assert PhantomAlts.lookups.size() == 1175;
        members.get(1176).once = task::run;
        tick(901);
        assert Player.stored.size() == 38;
        assert Player.stored.subList(0, 4).equals(Collections.nCopies(4, 0));
        assert Player.stored.subList(4, 36).equals(Collections.nCopies(32, 1));
        assert Player.stored.subList(36, 38).equals(List.of(2, 2));
        assert PhantomAlts.lookups.size() == 1173 + 32;
        tick(902);
        assert PhantomAlts.lookups.size() == 1171;
        for (Player p : members) if (p.kind != 2) assert p.saves == 1;
        clear();

        // Один покинул мир ещё до очереди героев, второй уходит прямо во время записи.
        var owner = add(0);
        var early = add(1);
        var during = add(1);
        var other = add(1);
        owner.once = () -> task.remove(early);
        during.once = () -> task.remove(during);
        tick(900);
        assert early.saves == 0 && during.saves == 1 && other.saves == 1;
        tick(1800);
        assert early.saves == 0 && during.saves == 1 && other.saves == 2;
        clear();

        // Новая регистрация того же персонажа не наследует срок из текущего прохода.
        var again = add(1);
        again.once = () -> {
            task.remove(again);
            Clock.now += 5000;
            task.add(again);
        };
        tick(900);
        tick(1800);
        assert again.saves == 1 && PhantomAlts.lookups.isEmpty();
        tick(1805);
        assert again.saves == 2;
        clear();

        var broken = add(1);
        var good = add(1);
        add(2);
        broken.once = () -> { throw new IllegalStateException("test"); };
        tick(900);
        assert broken.saves == 0 && good.saves == 1 && Player.stored.contains(2);
        tick(904);
        assert Player.stored.isEmpty();
        tick(905);
        assert broken.saves == 1 && good.saves == 1;
        clear();

        // Отзыв захватил сеанс до таймера. Вторая запись всё равно проходит, старый объект больше не пишет.
        var leaving = add(1);
        var busy = add(1);
        var neighbor = add(1);
        var session = PhantomAlts.session(busy);
        var first = PhantomAlts.session(leaving);
        var ready = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        var closer = new Thread(() -> {
            first.lock.lock();
            session.lock.lock();
            try {
                ready.countDown();
                resume.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                session.lock.unlock();
                first.lock.unlock();
            }
        });
        closer.setDaemon(true);
        closer.start();
        try {
            assert ready.await(5, java.util.concurrent.TimeUnit.SECONDS);
            tick(900);
            assert leaving.saves == 0 && busy.saves == 0 && neighbor.saves == 1;
            task.remove(leaving);
            PhantomAlts.SESSIONS.remove(leaving.id);
        } finally {
            resume.countDown();
            closer.join(5000);
        }
        assert !closer.isAlive();
        tick(901);
        assert leaving.saves == 0 && busy.saves == 1 && neighbor.saves == 1;
        clear();

        GeneralConfig.CHAR_DATA_STORE_INTERVAL = 0;
        add(0);
        add(1);
        tick(3600);
        assert Player.stored.isEmpty() && PhantomAlts.lookups.isEmpty();
    }
}
class Clock { static long now; }
class System { static long currentTimeMillis() { return Clock.now; } }
class ThreadPool {
    static void scheduleAtFixedRate(Runnable r, long first, long period) {}
}
class GeneralConfig { static int CHAR_DATA_STORE_INTERVAL = 900000; }
class PhantomAlts {
    static final class Session {
        final Player hero;
        final int id;
        final Object owner = new Object();
        final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        String ending;
        Session(Player p) { hero = p; id = p.id; }
    }
    static final Map<Integer, Session> SESSIONS = new ConcurrentHashMap<>();
    static Session session(Player p) { return SESSIONS.get(p.id); }
    // GUARDED
    static final Set<Player> lookups = new HashSet<>();
    static boolean isCalled(Player p) {
        assert lookups.add(p) : "second lookup " + p.id;
        return p.kind == 1;
    }
}
class PhantomManager {
    static final PhantomManager instance = new PhantomManager();
    static PhantomManager getInstance() { return instance; }
    boolean isPhantom(Player p) { return p.kind == 2; }
}
class Client { boolean isDetached() { return false; } }
class Player {
    static final List<Integer> stored = new ArrayList<>();
    final int id, kind; // 0 — с клиентом, 1 — вызванный герой, 2 — пешка
    int saves;
    Runnable once;
    Player(int id, int kind) { this.id = id; this.kind = kind; }
    int getObjectId() { return id; }
    boolean isOnline() { return true; }
    Client getClient() { return kind == 0 ? new Client() : null; }
    void autoSave() {
        if (kind == 1) assert PhantomAlts.session(this).lock.isHeldByCurrentThread();
        var step = once;
        once = null;
        if (step != null) step.run();
        stored.add(kind);
        saves++;
    }
}
"""
