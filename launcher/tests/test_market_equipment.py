# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Покупка экипировки без сервера. Исполняем методы PhantomMarket с управляемым ответом лавки."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class EquipmentMarketTest(unittest.TestCase):
    def test_purchase(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((jdk / "bin" / exe for jdk in jdks if (jdk / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
        source = next((ROOT / "phantoms/core/java").rglob("PhantomMarket.java")).read_text(encoding="utf-8")
        methods = []
        for signature in ("record Offer(", "static Player seller(", "static boolean buy(", "static void sold("):
            start = source.index("\t" + signature)
            methods.append(source[start:source.index("\n\t}", start) + 3])
        with tempfile.TemporaryDirectory() as tmp:
            test = Path(tmp) / "PhantomMarket.java"
            test.write_bytes(WORLD.replace("/* методы */", "\n".join(methods)).encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(test)], timeout=60,
                                 capture_output=True, encoding="utf-8", errors="replace")
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertIn("OK", run.stdout)


WORLD = """
import java.util.*;
import java.util.concurrent.*;

class PhantomMarket {
    /* методы */

    enum PrivateStoreType { NONE, BUY, SELL }
    record Item(int id, boolean stack, long count) {
        int getId() { return id; }
        boolean isStackable() { return stack; }
        long getCount() { return count; }
    }
    record TradeItem(int object, Item item, long price, long count) {
        int getObjectId() { return object; }
        Item getItem() { return item; }
        long getPrice() { return price; }
        long getCount() { return count; }
    }
    record RequestTrade(int object, int id, long count, long price) {}
    static class PhantomCompat {
        static RequestTrade requestTrade(int obj, int id, long n, long price) {
            return new RequestTrade(obj, id, n, price);
        }
    }

    static class Player {
        final Map<Integer, Item> bag = new HashMap<>();
        long adena = 500;
        PrivateStoreType type = PrivateStoreType.SELL;
        PrivateStoreType getPrivateStoreType() { return type; }
        void setPrivateStoreType(PrivateStoreType value) { type = value; }
        void broadcastUserInfo() { closed++; }
        TradeList getSellList() { return list; }
        Player getInventory() { return this; }
        Item getItemByObjectId(int obj) { return bag.get(obj); }
        long getInventoryItemCount(int id, int level) {
            return bag.values().stream().filter(i -> i.id == id).mapToLong(Item::count).sum();
        }
        long getAdena() { return adena; }
        String getName() { return "test"; }
        Player getClient() { return this; }
        boolean isDetached() { return false; }
    }
    static class World {
        static Player getPlayer(int id) { return id == 1 ? store : null; }
    }
    static class TradeList {
        TradeItem line;
        boolean packaged;
        String mode = "";
        int calls;
        List<TradeItem> getItems() { assert Thread.holdsLock(this); return line == null ? List.of() : List.of(line); }
        int getItemCount() { return line == null ? 0 : 1; }
        boolean isPackaged() { return packaged; }

        synchronized int privateStoreBuy(Player buyer, Set<RequestTrade> requests) {
            calls++;
            assert requests.size() == 1;
            RequestTrade req = requests.iterator().next();
            assert req.count == 1 && req.id == 69 && req.object == 42 && req.price == 100;
            // Даже нулевой код не гарантирует, что строка дошла до передачи.
            if (line == null || line.price != req.price || line.object != req.object || mode.equals("noop")) return 0;
            if (mode.equals("error")) return 1;
            if (!mode.equals("unpaid")) buyer.adena -= req.price;
            if (!mode.equals("uncredited")) store.adena += req.price;
            if (mode.equals("moneyOnly")) return 0;
            Item item = store.bag.remove(req.object);
            if (item.stack) {
                store.bag.put(req.object, new Item(69, true, item.count - 1));
                buyer.bag.put(77, new Item(69, true, buyer.bag.get(77).count + 1));
            } else {
                buyer.bag.put(mode.equals("wrongObject") ? 88 : req.object, item);
            }
            line = null;
            return 0;
        }
    }
    static class OfflineTradeConfig {
        static boolean OFFLINE_TRADE_ENABLE, STORE_OFFLINE_TRADE_IN_REALTIME;
    }
    static class OfflineTraderTable {
        static OfflineTraderTable getInstance() { throw new AssertionError(); }
        void onTransaction(Player p, boolean gone, boolean sale) {}
    }
    static class PhantomManager {
        static PhantomManager getInstance() { return new PhantomManager(); }
        boolean isPhantom(Player p) { return false; }
    }
    static class PhantomEnchantMarket {
        static boolean buy(Player b, Player s, Offer o) { throw new AssertionError(); }
    }
    static class PhantomWallet {
        static boolean allowed = true;
        static boolean canBuy(Player b, Player s, Item item, long price) { return allowed; }
    }
    static class PhantomHunterOutfit {
        static void equipBetterDrops(Player p) { equips++; }
    }
    static class PhantomMarketDeals {
        static boolean held;
        static boolean taken(Player shop, TradeList list, int object, int item, long count) { return held; }
    }
    static class PhantomRepute {
        static void dealt(Player keeper, Player visitor, int item, long count, long price, boolean buys) { deals += 10; }
    }
    static class PhantomClanTrials { static PhantomClanTrials getInstance() { return new PhantomClanTrials(); } void onDeal(Player player, int itemId, long adena) {} }
    static class PhantomMarketMemory {
        enum Origin { PLAYER, PHANTOM }
        static void deal(int id, long n, long price, boolean demand, double rate, Origin origin) {
            assert id == 69 && n == 1 && price == 100 && demand && origin == Origin.PLAYER;
            deals++;
        }
    }
    static double rateFactor() { return 1; }
    static class LOGGER {
        static void info(String message) { logs++; }
    }

    static Player store, a, b;
    static TradeList list;
    static int deals, logs, equips, closed;
    static final Offer offer = new Offer(1, 42, 69, 1, 100, "item", false);
    static void init(boolean stack) {
        deals = logs = equips = closed = 0;
        store = new Player(); a = new Player(); b = new Player(); list = new TradeList();
        Item item = new Item(69, stack, stack ? 3 : 1);
        store.bag.put(42, item);
        a.bag.put(77, new Item(69, stack, stack ? 4 : 1));
        list.line = new TradeItem(42, item, 100, 1);
    }
    static void sideEffects(int n) {
        assert deals == (n * 11) && logs == n && equips == n && closed == n;
    }
    static void reject(String why) {
        assert !buy(a, offer) : why;
        sideEffects(0);
        assert store.type == PrivateStoreType.SELL;
    }
    static void stale(String why) {
        reject(why);
        assert list.calls == 0 && store.adena == 500 && a.adena == 500;
        assert store.bag.containsKey(42) && !a.bag.containsKey(42);
    }
    public static void main(String[] args) throws Exception {
        init(false); PhantomWallet.allowed = false; stale("budget"); PhantomWallet.allowed = true;
        init(false); PhantomMarketDeals.held = true; stale("held for a player"); PhantomMarketDeals.held = false;
        init(false); list.line = null; stale("removed");
        init(false); list.line = new TradeItem(42, store.bag.get(42), 101, 1); stale("repriced");
        init(false); list.line = new TradeItem(43, store.bag.get(42), 100, 1); stale("relisted");
        init(false); list.line = new TradeItem(42, new Item(70, false, 1), 100, 1); stale("wrongId");
        init(false); list.packaged = true; stale("package");
        init(false); list.line = new TradeItem(42, store.bag.get(42), 100, 0); stale("empty");
        for (String mode : List.of("noop", "error", "moneyOnly", "unpaid", "uncredited", "wrongObject")) {
            init(false); list.mode = mode; reject(mode);
            assert list.calls == 1;
        }
        init(false);
        assert buy(a, offer) && store.adena == 600 && a.adena == 400;
        assert a.bag.containsKey(42) && a.bag.containsKey(77) && !store.bag.containsKey(42);
        sideEffects(1);
        // Тест твинков использует этот же путь для покупки по штуке из стопки.
        init(true);
        assert buy(a, offer) && store.bag.get(42).count == 2 && a.bag.get(77).count == 5;
        sideEffects(1);
        init(false);
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> x = pool.submit(() -> { barrier.await(); return buy(a, offer); });
            Future<Boolean> y = pool.submit(() -> { barrier.await(); return buy(b, offer); });
            boolean first = x.get(5, TimeUnit.SECONDS);
            assert first != y.get(5, TimeUnit.SECONDS);
            Player winner = first ? a : b, other = first ? b : a;
            assert winner.adena == 400 && other.adena == 500 && store.adena == 600;
            assert winner.bag.containsKey(42) && !other.bag.containsKey(42) && !store.bag.containsKey(42);
            assert list.calls == 1 && store.type == PrivateStoreType.NONE;
            sideEffects(1);
        } finally {
            pool.shutdownNow();
        }
        System.out.println("OK");
    }
}
"""
