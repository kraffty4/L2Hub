# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка настоящей выдачи эмблем с медленным каталогом и подставными таблицами кланов."""
import unittest

from tests.test_hunter_fishing import body, run_java, source


class CrestLoading(unittest.TestCase):
    def probe(self, scenario):
        src = body(source("ClanCrests"))
        start = src.index("// ---------- Самопроверка")
        stop = src.index("private static byte[] crestData", start)
        run_java(self, HARNESS.replace("/*сценарий*/", scenario) + src[:start] + src[stop:])

    def test_disabled_and_live_enable(self):
        self.probe(r"""
        var clan = new Clan(7);
        clan.ally = 7;
        ClanTable.list.add(clan);
        PhantomClanCrests.refreshOnStartup();
        var crests = PhantomClanCrests.getInstance();
        crests.control(1);
        PhantomHuntersConfig.HUNTER_CLANS = false;
        PhantomHuntersConfig.HUNTER_CLAN_CRESTS = true;
        crests.control(2);
        assert Files.opens.get() == 0 && ThreadPool.jobs == 0 : "чтение при выключенной функции";

        PhantomHuntersConfig.HUNTER_CLANS = true;
        Files.slow = true;
        crests.control(3);
        assert Files.entered.await(3, TimeUnit.SECONDS);
        try {
            crests.control(60003);
            assert ThreadPool.jobs == 1 && CrestTable.rows.isEmpty() : "повторная загрузка или ранняя выдача";
            PhantomHuntersConfig.HUNTER_CLAN_CRESTS = false;
        } finally {
            Files.finish.countDown();
        }
        ThreadPool.join();
        crests.control(120003);
        assert clan.idCrest == 0 && clan.idAlly == 0 : "выдача после выключения";
        PhantomHuntersConfig.HUNTER_CLAN_CRESTS = true;
        crests.control(120004);
        assert clan.idCrest != 0 && clan.idAlly != 0;
        assert CrestTable.rows.get(clan.idAlly).getData().length == 192;
        int calls = ClanTable.visits;
        crests.control(180003);
        assert ClanTable.visits == calls : "повтор раньше минуты";
        crests.control(180004);
        assert ClanTable.visits > calls && CrestTable.rows.size() == 2;
        assert ThreadPool.jobs == 1 && Files.opens.get() == 1 && Files.reads.get() == 2;
        """)

    def test_startup_retirement_before_restore(self):
        self.probe(r"""
        var clan = new Clan(9);
        var player = new Clan(10);
        player.hunter = false;
        clan.idCrest = player.idCrest = 5;
        ClanTable.list.addAll(List.of(clan, player));
        CrestTable.rows.put(5, new Crest(5, Files.old(), CrestType.PLEDGE));
        assert PhantomClanCrests.repairOnStartup() == 0;
        assert Files.opens.get() == 0 : "правке формата не нужен каталог";
        PhantomHuntersConfig.HUNTER_CLAN_CRESTS = true;
        PhantomClanCrests.refreshOnStartup();
        assert clan.idCrest != 5 && player.idCrest == 5 : "замена до входа игроков только у клана охотников";
        PhantomClanCrests.getInstance().control(1);
        assert Files.opens.get() == 1 && ThreadPool.jobs == 0;
        """)

    def test_self_test_can_retry_after_failed_read(self):
        self.probe(r"""
        var crests = PhantomClanCrests.getInstance();
        Files.fail = true;
        assert !crests.ready();
        try {
            ThreadPool.join();
            throw new AssertionError("проба должна прервать чтение");
        } catch (ExecutionException failure) {
            assert failure.getCause() instanceof java.io.UncheckedIOException;
        }
        Files.fail = false;
        assert !crests.ready();
        ThreadPool.join();
        assert crests.ready() && ThreadPool.jobs == 2 && Files.opens.get() == 2;
        assert ClanTable.visits == 0 && CrestTable.rows.isEmpty();
        """)
        manager = source("HunterManager")
        self.assertLess(manager.index("clanCrest && !PhantomClanCrests.getInstance().ready()"),
                        manager.index("set(SELF_TEST_VARIABLE,"))

    def test_empty_pool(self):
        self.probe(r"""
        Files.present = false;
        PhantomHuntersConfig.HUNTER_CLAN_CRESTS = true;
        PhantomClanCrests.refreshOnStartup();
        var crests = PhantomClanCrests.getInstance();
        crests.control(1);
        ThreadPool.join();
        crests.control(60001);
        crests.control(120001);
        assert ThreadPool.jobs == 1 && Files.opens.get() == 1 : "пустой набор тоже загружен";
        assert Files.reads.get() == 0 && CrestTable.rows.isEmpty();
        """)


HARNESS = r"""
import java.io.IOException;
import java.nio.*;
import java.nio.file.Path;
import java.security.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

class Check {
    static final Thread caller = Thread.currentThread();
    public static void main(String[] args) throws Exception {
        /*сценарий*/
    }
}
class ThreadPool {
    static int jobs;
    static FutureTask<Void> pending;
    static void execute(Runnable task) {
        ++jobs;
        pending = new FutureTask<>(task, null);
        var t = new Thread(pending);
        t.setDaemon(true);
        t.start();
    }
    static void join() throws Exception { pending.get(5, TimeUnit.SECONDS); }
}
class Files {
    static boolean slow, fail, present = true;
    static final AtomicInteger opens = new AtomicInteger(), reads = new AtomicInteger();
    static final CountDownLatch entered = new CountDownLatch(1), finish = new CountDownLatch(1);
    static boolean isDirectory(Path p) {
        opens.incrementAndGet();
        if (fail) throw new java.io.UncheckedIOException(new IOException());
        if (slow) {
            assert Thread.currentThread() != Check.caller : "вызов из тика";
            assert !Thread.holdsLock(PhantomClanCrests.getInstance()) : "диск под монитором";
            entered.countDown();
            try { assert finish.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        }
        return present;
    }
    static boolean isRegularFile(Path p) { return present; }
    static Stream<Path> list(Path p) throws IOException { return Stream.of(p.resolve("clan.dds")); }
    static byte[] image() {
        return ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).putInt(0,0x20534444)
            .putInt(4,124).putInt(12,16).putInt(16,16).putInt(20,128).putInt(76,32).putInt(84,0x31545844).array();
    }
    static byte[] old() { byte[] b = image(); b[128] = 1; return b; }
    static byte[] readAllBytes(Path p) throws IOException { reads.incrementAndGet(); return image(); }
    static List<String> readAllLines(Path p) throws IOException {
        reads.incrementAndGet();
        try { return List.of(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(old()))); }
        catch (NoSuchAlgorithmException e) { throw new IOException(e); }
    }
}
class PhantomHuntersConfig {
    static boolean HUNTER_CLANS = true, HUNTER_CLAN_CRESTS;
    static int HUNTER_CLAN_CREST_LEVEL = 3;
}
class PhantomHunterClans { static boolean isHunterClan(Clan c) { return c.hunter; } }
enum CrestType { PLEDGE, ALLY }
record Crest(int getId, byte[] getData, CrestType getType) {}
class Clan {
    int id, ally, idCrest, idAlly;
    boolean hunter = true;
    Clan(int k) { id = k; }
    int getId() { return id; }
    int getLevel() { return 5; }
    int getAllyId() { return ally; }
    int getCrestId() { return idCrest; }
    int getAllyCrestId() { return idAlly; }
    String getName() { return "Clan"; }
    String getAllyName() { return "Ally"; }
    void changeClanCrest(int x) { idCrest = x; }
    void changeAllyCrest(int x, boolean member) { idAlly = x; }
}
class ClanTable {
    static int visits;
    static List<Clan> list = new ArrayList<>();
    static ClanTable getInstance() { assert Thread.currentThread() == Check.caller; return new ClanTable(); }
    List<Clan> getClans() { ++visits; return list; }
}
class CrestTable {
    static Map<Integer,Crest> rows = new HashMap<>();
    static CrestTable getInstance() { assert Thread.currentThread() == Check.caller; return new CrestTable(); }
    Crest getCrest(int id) { return rows.get(id); }
    Crest createCrest(byte[] data, CrestType type) {
        var c = new Crest(100 + rows.size(), data, type);
        rows.put(c.getId(), c);
        return c;
    }
}
"""
