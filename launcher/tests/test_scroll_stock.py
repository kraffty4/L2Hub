# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Покупка партии, одна попытка заточки и выставление излишка. Запуск без базы, клиента и портов."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import modes
from tests.test_hunter_market_chat import one_town

from tests.guest_stub import with_guests


CORE = Path(__file__).resolve().parents[2] / "phantoms/core"
PACKAGE = CORE / "java/org/l2jmobius/gameserver/managers/phantom"


class ScrollStockTest(unittest.TestCase):
    def test_settings(self):
        for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
            profile = {"id": cid, "type": "mobius"}
            with self.subTest(cid=cid), patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
                rows = modes.switches(profile)
                for key in ("HunterEnchantStock", "HunterEnchantResale"):
                    row, = [r for r in rows if r.get("key") == key]
                    self.assertTrue(row["available"])
                    self.assertFalse(row["value"] or row["bulk"])
                    self.assertEqual([(p["id"], s.get("title")) for p in modes.pages(profile)
                                      for s in p["subs"] if row["id"] in s.get("ids", [])], [("hunters", "Торговля")])
                    for mode in modes.table()["modes"]:
                        self.assertNotIn(row["id"], modes._mode_switches(profile, mode))
                    with patch.object(modes, "_save") as save:
                        modes.set_switch(profile, row["id"], True)
                        save.assert_called_once_with(profile, [
                            {"part": "game", "file": "PhantomHunters.ini", "key": key, "value": "True"}
                        ])

    def test_scroll_market(self):
        jdks = list((CORE.parents[1] / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((d / "bin" / exe for d in jdks if (d / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        source = WORLD
        for name in ("PhantomScrollStock", "PhantomEnchantMarketModel"):
            text = (PACKAGE / (name + ".java")).read_text(encoding="utf-8")
            source += "\n" + text[text.index("final class " + name):]
        for name, methods in {
            "PhantomEnchantMarket": ["record Need(", "static boolean turn(", "static String defer(", "static PhantomMarket.Offer offer(",
                                     "static PhantomMarket.Offer find(", "private static long purse(", "static boolean buy(",
                                     "private static TradeItem trade(", "private static long count("],
            "PhantomHunterManager": ["static double priceFactor(", "private boolean canResell("],
            "PhantomMarket": ["record Offer("],
            "PhantomEnchant": ["private enum Result", "enum Mode", "static boolean isScroll(",
                               "static List<String> chore(Player player, PhantomTemplate template, Mode mode"],
        }.items():
            text = (PACKAGE / (name + ".java")).read_text(encoding="utf-8")
            parts = []
            for method in methods:
                start = text.index("\t" + method)
                parts.append(text[start:text.index("\n\t}", start) + 3])
            if name == "PhantomEnchant":
                parts.extend(line for line in text.splitlines() if "_SCROLLS = {" in line)
            source = source.replace("/* " + name + " */", "\n".join(parts))
        source += one_town().replace("ticket(Object buyer,Object shop){return 0;}", "ticket(Object buyer,Object shop){return far;}")
        with tempfile.TemporaryDirectory() as tmp:
            test = Path(tmp) / "ScrollTest.java"
            test.write_bytes(with_guests(source).encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(test)], timeout=60,
                                 capture_output=True, encoding="utf-8", errors="replace")
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertIn("OK", run.stdout)


# Настоящие методы выбора лавки, покупки, заточки и подготовки лота. Движением вещей и денег управляет заглушка TradeList.
WORLD = """
import java.util.*;
import java.util.concurrent.*;

class ScrollTest extends PhantomEnchantMarket {
    static long now() { return System.currentTimeMillis(); }
    static Player seller(int count, int price) {
        Player s = new Player(false);
        s.phantom = false;
        s.inv.scroll = new Item(s.id, count);
        s.list.line = new TradeItem(s.inv.scroll, count, price);
        World.seller = s;
        return s;
    }
    static PhantomMarket.Offer shop(Player p, long budget) {
        assert defer(p, 947, 100, budget, false) != null;
        return Objects.requireNonNull(offer(p));
    }
    static void prices() {
        for (int n = 1; n <= 100; n++) {
            int count = n <= 25 ? 4 : n <= 50 ? 3 : n <= 75 ? 2 : 1;
            assert PhantomScrollStock.quantity(n, 100, 1000, 10, false) == count;
            assert PhantomScrollStock.quantity(n, 100, 1000, 10, true) == (count > 1 ? count + 2 : 1);
        }
        assert PhantomScrollStock.quantity(76, 101, 1000, 8, true) == 1;
        assert PhantomScrollStock.quantity(15, 100, 44, 8, true) == 2;
        assert PhantomScrollStock.quantity(15, 100, 14, 8, true) == 0;
        assert PhantomScrollStock.quantity(0, 100, 200, 8, true) == 0;
        assert PhantomScrollStock.asking(15, 100) == 19;
        assert PhantomScrollStock.asking(75, 100) == 90;
        assert PhantomScrollStock.asking(9, 10) == 0;
        assert PhantomScrollStock.asking(Long.MAX_VALUE / 2, Long.MAX_VALUE) > Long.MAX_VALUE / 2;
    }
    static void limits() {
        Player s = seller(40, 15);
        Player a = new Player(true);
        PhantomHuntersConfig.HUNTER_ENCHANT_STOCK = false;
        assert buy(a, s, shop(a, 200)) && a.coins == 985 && a.inv.scroll == null;
        PhantomHuntersConfig.HUNTER_ENCHANT_STOCK = true;
        PhantomHuntersConfig.HUNTER_ENCHANT_RESALE = false;
        Player b = new Player(true);
        assert buy(b, s, shop(b, 200)) && b.coins == 940 && b.inv.scroll.count == 3;
        PhantomHuntersConfig.HUNTER_ENCHANT_RESALE = true;
        assert PhantomScrollStock.offer(b, now()) == null;
        Player c = new Player(false);
        var plan = shop(c, 200);
        c.spare = 35;
        assert buy(c, s, plan) && c.coins == 970 && c.inv.scroll.count == 1;
        Player d = new Player(true);
        d.inv.weightLimit = 3;
        assert buy(d, s, shop(d, 200)) && d.coins == 955;
        Player e = new Player(true);
        e.inv.space = false;
        assert !buy(e, s, shop(e, 200)) && e.coins == 1000;
        e.inv.space = true;
        s.coins = Inventory.MAX_ADENA - 35;
        assert buy(e, s, shop(e, 200)) && e.coins == 970;
        s = seller(8, 15);
        Player f = new Player(true);
        var old = shop(f, 200);
        s.list.line.price++;
        assert !buy(f, s, old) && f.coins == 1000;
        s.list.line.count = 3;
        assert buy(f, s, shop(f, 200)) && f.coins == 952 && s.inv.scroll.count == 5;
        // Придержано для живого: пешка берёт только остаток, а всё придержано — ничего.
        s = seller(6, 15);
        Player g = new Player(true);
        old = shop(g, 200);
        PhantomMarketDeals.held = 6;
        assert !buy(g, s, old) && g.coins == 1000 && LOGGER.last.contains("held for a player") && find(g, 947, 100, 200) == null;
        PhantomMarketDeals.held = 4;
        assert buy(g, s, shop(g, 200)) && g.coins == 970 && s.inv.scroll.count == 4;
        PhantomMarketDeals.held = 0;
    }
    /** Свиток на дальнем рынке: деньги на него там те, что останутся после билета и дороги домой уже оттуда. */
    static void road() {
        seller(8, 15);
        Player p = new Player(true);
        PhantomMarketTowns.far = 50;
        PhantomFares.on = true;
        p.spare = 64;
        assert find(p, 947, 100, 100) == null : "свободных хватит на билет, а на свиток уже нет";
        p.spare = 65;
        assert find(p, 947, 100, 100) != null;
        PhantomMarketTowns.more = 10;
        assert find(p, 947, 100, 100) == null : "оттуда до спота дороже на десять";
        p.spare = 75;
        assert find(p, 947, 100, 100) != null;
        // Рынок здесь или прежний единый билет — как раньше, по всему кошельку.
        p.spare = 0;
        PhantomFares.on = false;
        assert find(p, 947, 100, 100) != null;
        PhantomFares.on = true;
        PhantomMarketTowns.far = 0;
        assert find(p, 947, 100, 100) != null;
        PhantomFares.on = false;
        PhantomMarketTowns.more = 0;
    }
    static void resale() {
        Player s = seller(8, 15), p = new Player(true);
        assert buy(p, s, shop(p, 200));
        assert p.coins == 910 && s.coins == 1090 && s.list.calls == 1 && s.inv.scroll.count == 2;
        assert PhantomMarketMemory.last.equals("PLAYER 6 15") && p.inv.scroll.count == 5 && p.tries == 1;
        assert PhantomScrollStock.keeps(p, p.inv.scroll);
        var mgr = new PhantomHunterManager();
        assert mgr.canSell(p, now());
        mgr.used = PhantomHuntersConfig.HUNTER_MAX_STORES;
        assert !mgr.canSell(p, now());
        mgr.used = 0;
        mgr.hunter.lastStoreSession = now();
        assert !mgr.canSell(p, now());
        // Перезагрузка. Переменные и вещь восстановлены, а карта решений пустая.
        Player owner = new Player(true);
        owner.vars.putAll(p.vars);
        owner.inv.scroll = new Item(p.inv.scroll.oid + 1, 5);
        assert PhantomScrollStock.offer(owner, now()) == null;
        owner.inv.scroll = new Item(p.inv.scroll.oid, 5);
        assert PhantomScrollStock.offer(owner, now() + 21600001) == null;
        owner.town = 16;
        assert PhantomScrollStock.offer(owner, now()) == null;
        owner.town = 100;
        var lot = PhantomScrollStock.offer(owner, now());
        assert lot.price() == 19 && lot.count() == 4;
        owner.list.reject = true;
        assert lot.list(owner, owner.list) == 0 && PhantomScrollStock.offer(owner, now()) != null;
        owner.list.reject = false;
        assert lot.list(owner, owner.list) == 4 && lot.list(owner, owner.list) == 0;
        assert PhantomScrollStock.offer(owner, now()) == null;
        World.seller = owner;
        Player next = new Player(true);
        assert buy(next, owner, shop(next, 200));
        assert owner.coins == 1076 && owner.inv.scroll.count == 1 && next.coins == 924;
        assert next.inv.scroll.count == 3 && PhantomMarketMemory.last.equals("PHANTOM 4 19");
        assert PhantomScrollStock.offer(next, now()) == null;
        next.vars.replaceAll((k,v) -> "bad:15:1:99");
        assert !PhantomScrollStock.keeps(next, next.inv.scroll);
    }
    static void fiveScrolls() {
        Player s = seller(5, 15), trader = new Player(true);
        assert buy(trader, s, shop(trader, 200));
        assert s.inv.scroll == null && s.coins == 1075 && trader.coins == 925 && trader.tries == 1;
        var lot = PhantomScrollStock.offer(trader, now());
        assert lot.count() == 3 && lot.price() == 19;
        // Если за время поисков места ещё два свитка ушли на заточку, на продажу останется только один.
        trader.inv.scroll.count -= 2;
        assert lot.list(trader, trader.list) == 0;
        var smaller = PhantomScrollStock.offer(trader, now());
        assert smaller.count() == 1 && smaller.list(trader, trader.list) == 1;
    }
    static void interlude() {
        Player s = new Player(false), trader = new Player(true);
        World.seller = s;
        s.phantom = false;
        for (int i = 0; i < 8; i++) {
            // Среди шести дешёвых есть дорогая строка того же вида и другой вид по той же цене.
            Item item = new Single(200 + i, i == 2 ? 948 : 947);
            s.inv.pieces.add(item);
            s.list.pieces.add(new TradeItem(item, 1, i == 1 ? 25 : 15));
        }
        assert buy(trader, s, shop(trader, 200));
        assert s.list.calls == 1 && s.coins == 1090 && trader.coins == 910 && trader.tries == 1;
        assert s.inv.pieces.size() == 2 && s.list.pieces.size() == 2 && trader.inv.pieces.size() == 5;
        assert s.inv.getItemByObjectId(201) != null && s.inv.getItemByObjectId(202) != null;
        assert trader.inv.pieces.stream().allMatch(i -> PhantomScrollStock.keeps(trader, i));
        Item drop = new Single(300, 947);
        trader.inv.pieces.add(0, drop);
        assert !PhantomScrollStock.keeps(trader, drop);
        var lot = PhantomScrollStock.offer(trader, now());
        assert lot.count() == 3 && lot.list(trader, trader.list) == 3;
        assert trader.list.pieces.stream().allMatch(t -> t.price == 19 && t.item != drop);
        World.seller = trader;
        Player next = new Player(true);
        assert buy(next, trader, shop(next, 200));
        assert next.inv.pieces.size() == 2 && trader.coins == 967 && trader.inv.pieces.size() == 3;
        assert PhantomScrollStock.offer(next, now()) == null;
        World.seller = s;
        Player last = new Player(false);
        assert buy(last, s, shop(last, 200)) && last.coins == 975 && last.tries == 1;
        assert s.list.pieces.size() == 1 && s.list.pieces.get(0).item.getId() == 948;
    }
    static void failures() {
        Player s = seller(8, 15), p = new Player(true);
        s.list.fault = 1;
        assert !buy(p, s, shop(p, 200));
        assert p.coins == 1000 && s.coins == 1000 && p.inv.scroll == null && p.vars.isEmpty();
        s.list.fault = 2;
        assert !buy(p, s, shop(p, 200));
        assert p.inv.scroll.count == 1 && p.tries == 0 && p.vars.isEmpty() && !NEEDS.containsKey(p.id);
    }
    static void race() throws Exception {
        for (int n = 0; n < 40; n++) {
            int left = (n % 2 == 0) ? 7 : 5;
            Player s = seller(left, 15), a = new Player(false), b = new Player(false);
            var first = shop(a, 200);
            var second = shop(b, 200);
            var gate = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var one = pool.submit(() -> {gate.await(); return buy(a, s, first);});
                var two = pool.submit(() -> {gate.await(); return buy(b, s, second);});
                assert one.get() && two.get();
            }
            assert s.coins == 1000 + left * 15 && s.inv.scroll == null && s.list.calls == 2;
            assert a.coins + b.coins == 2000 - left * 15 && Math.min(a.coins, b.coins) == 940;
            long stockA = a.inv.scroll == null ? 0 : a.inv.scroll.count;
            long stockB = b.inv.scroll == null ? 0 : b.inv.scroll.count;
            assert Math.max(stockA, stockB) == 3 && Math.min(stockA, stockB) == left - 5;
            assert a.tries == 1 && b.tries == 1;
        }
    }
    public static void main(String[] args) throws Exception {
        prices(); limits(); road(); resale(); fiveScrolls(); interlude(); failures(); race();
        System.out.println("OK");
    }
}
class PhantomHuntersConfig {
    static boolean HUNTER_ENCHANT = true, HUNTER_ENCHANT_BUY_FROM_STORES = true;
    static boolean HUNTER_ENCHANT_STOCK = true, HUNTER_ENCHANT_RESALE = true;
    static int HUNTER_MAX_STORES = 8, HUNTER_TELEPORT_FEE = 100;
}
class PhantomEnchantMarket {
    static final ThreadLocal<Boolean> TURN = new ThreadLocal<>();
    static Map<Integer, Need> NEEDS = new ConcurrentHashMap<>();
    static long NEED_TTL = 60000, TELEPORT_DISTANCE = 3000;
    /* PhantomEnchantMarket */
}
class PhantomEnchant {
    static final int TRIES = 3, BUDGET_DIVIDER = 4, DREAM_BUDGET_DIVIDER = 2;
    static int temper(String name) { return 0; }
    static Item next(Player p, int t) { return new Item(42, 1); }
    static int scrollId(Item i) { return 947; }
    static long marketPrice(int i) { return 100; }
    static Result attempt(Player p, Item scroll, Item item) {
        if (!scroll.isStackable()) {
            assert p.inv.pieces.remove(scroll);
        } else if (--scroll.count == 0) {
            p.inv.scroll = null;
        }
        p.tries++;
        return Result.DONE;
    }
    static void announce(Player p, String n, int i, boolean broke) {}
    /* PhantomEnchant */
}
class PhantomHunterManager {
    class Hunter {long lastStoreSession;}
    Hunter hunter = new Hunter();
    int used, STORE_COOLDOWN = 1800000;
    int stores() { return used; }
    boolean canSell(Player p, long now) { return canResell(hunter, p, now); }
    static boolean teleportFree(Player p) { return true; }
    /* PhantomHunterManager */
}
class PhantomMarket {
    static int GIRAN_SQUARE = 0, MARKET_RANGE = 1500;
    static Object findGear(Player p) { return null; }
    static Player seller(Offer o) { return World.seller; }
    static double rateFactor() { return 1; }
    static double priceCeiling(long price, boolean phantom, double rate) { return price; }
    static void sold(Player p, TradeList list) {}
    /* PhantomMarket */
}
class PhantomReputeModel {enum Kind {CRAFT, TRADE}}
class PhantomRepute {
    static boolean enabled() {return false;}
    static boolean shuns(Player customer, Player worker, PhantomReputeModel.Kind kind) {return false;}
    static long asking(Player customer, Player seller, long price) {return price;}
    static void dealt(Player keeper, Player visitor, int item, long count, long price, boolean buys) {}
}
class PhantomMarketDeals {
    static long held;
    static long spare(int store, int object, int item, long count) {return Math.max(0, count - held);}
    static boolean taken(Player shop, TradeList list, int object, int item, long count) {return held > 0;}
}
class PhantomMarketMemory {
    enum Origin {PLAYER, PHANTOM, SYSTEM}
    static volatile String last;
    static void deal(int id, long count, long price, boolean buy, double rate, Origin origin) {
        assert id == 947 && origin != Origin.SYSTEM;
        last = origin + " " + count + " " + price;
    }
}
class PhantomScarcity { static long price(int item, long price) { return price; } }
class PhantomHeroDream { static boolean dreams(Player p) { return false; } }
class PhantomDreamModel { enum Kind { ENCHANT } }
class PhantomDreams { static boolean wants(Player p, PhantomDreamModel.Kind kind) { return false; } }
class PhantomHunterOutfit {
    static long spareAdena(Player p) { return p.spare; }
    static Map<Integer, Long> townGoods(Player p) { return Map.of(947, p.town); }
}
class PhantomManager {
    static PhantomManager getInstance() { return new PhantomManager(); }
    boolean isPhantom(Player p) { return p.phantom; }
}
record PhantomTemplate(String getName) {}
class PhantomData {
    static PhantomData getInstance() { return new PhantomData(); }
    PhantomTemplate getTemplate(String n) { return new PhantomTemplate(n); }
}
class World {
    static Player seller;
    static List<Player> getPlayers() { return List.of(seller); }
}
class LOGGER {
    static String last = "";
    static void info(String s) {last = s;}
    static void warning(String s) {}
}
enum PrivateStoreType {SELL}
enum ItemProcessType {BUY, TRANSFER}
record RequestTrade(int oid, int id, long count, long price) {}
class Vars extends HashMap<String, String> {
    void set(String k, String v) { put(k,v); }
    String getString(String k, String v) { return getOrDefault(k,v); }
}
class Player {
    static int serial;
    int id = ++serial, tries;
    boolean phantom = true;
    long coins = 1000, spare = 500, town = 100;
    String name;
    Vars vars = new Vars();
    Inventory inv = new Inventory();
    TradeList list = new TradeList(this);
    Player(boolean trader) {
        name = trader ? "8" : "a";
        assert (PhantomHunterManager.priceFactor(new PhantomTemplate(name)) >= 1.36) == trader;
    }
    String getName() { return name; }
    int getObjectId() { return id; }
    long getAdena() { return coins; }
    int getPrivateSellStoreLimit() { return 3; }
    PrivateStoreType getPrivateStoreType() { return PrivateStoreType.SELL; }
    TradeList getSellList() { return list; }
    int calculateDistance2D(Object o) { return 10; }
    Vars getVariables() { return vars; }
    Inventory getInventory() { return inv; }
}
class Inventory {
    static final long MAX_ADENA = 2000000000L;
    int weightLimit = 100;
    boolean space = true;
    Item scroll;
    List<Item> pieces = new ArrayList<>();
    List<Item> getItems() { return scroll == null ? pieces : List.of(scroll); }
    List<Item> getAllItemsByItemId(int id) { return getItems().stream().filter(i -> i.getId() == id).toList(); }
    Item getItemByItemId(int id) { return getAllItemsByItemId(id).stream().findFirst().orElse(null); }
    Item getItemByObjectId(int oid) { return getItems().stream().filter(i -> i.oid == oid).findFirst().orElse(null); }
    boolean validateWeightByItemId(int id, long n) { return n <= weightLimit; }
    boolean validateCapacityByItemId(int id, long n) { return space; }
}
class ItemData {
    static ItemData getInstance() { return new ItemData(); }
    ItemTemplate getTemplate(int id) { return new ItemTemplate(); }
}
class ItemTemplate { long getReferencePrice() { return 100; } }
class Item {
    int oid;
    long count;
    Item(int id, long n) { oid = id; count = n; }
    int getId() { return 947; }
    int getObjectId() { return oid; }
    long getCount() { return count; }
    String getName() { return "B"; }
    int getEnchantLevel() { return 0; }
    boolean isStackable() { return true; }
    boolean isTradeable() { return true; }
    ItemTemplate getTemplate() { return new ItemTemplate(); }
}
class Single extends Item {
    int type;
    Single(int oid, int type) { super(oid, 1); this.type = type; }
    boolean isStackable() { return false; }
    int getId() { return type; }
}
class TradeItem {
    Item item;
    long count, price;
    TradeItem(Item i, long n, long p) { item = i; count = n; price = p; }
    Item getItem() { return item; }
    int getObjectId() { return item.oid; }
    long getPrice() { return price; }
    long getCount() { return count; }
}
class TradeList {
    Player s;
    TradeItem line;
    int calls, fault;
    boolean reject;
    TradeList(Player owner) { s = owner; }
    boolean isPackaged() { return false; }
    List<TradeItem> pieces = new ArrayList<>();
    List<TradeItem> getItems() { return line == null ? pieces : List.of(line); }
    int privateStoreBuy(Player p, Set<RequestTrade> requests) {
        assert Thread.holdsLock(this) && !requests.isEmpty();
        calls++;
        if (!pieces.isEmpty()) {
            for (var r : requests) {
                TradeItem t = pieces.stream().filter(i -> i.getObjectId() == r.oid()).findFirst().orElseThrow();
                assert r.count() == 1 && r.id() == t.item.getId() && r.price() == t.price;
                assert pieces.remove(t) && s.inv.pieces.remove(t.item);
                p.inv.pieces.add(t.item);
                p.coins -= t.price;
                s.coins += t.price;
            }
            return 0;
        }
        assert requests.size() == 1;
        var r = requests.iterator().next();
        assert r.oid() == line.item.oid && r.id() == 947 && r.price() == line.price;
        assert r.count() > 0 && r.count() <= line.count && r.count() <= line.item.count;
        long cost = r.count() * r.price();
        p.coins -= cost;
        s.coins += cost;
        if (fault == 1) return 1;
        long n = fault == 2 ? 1 : r.count();
        p.inv.scroll = new Item(100 + p.id, n);
        if ((line.item.count -= n) == 0) s.inv.scroll = null;
        if ((line.count -= n) == 0) line = null;
        return 0;
    }
}
class PhantomCompat {
    static RequestTrade requestTrade(int oid, int id, long n, long price) { return new RequestTrade(oid,id,n,price); }
    static TradeItem addTradeItem(TradeList l, int oid, long n, long price) {
        if (l.reject) return null;
        TradeItem t = new TradeItem(l.s.inv.getItemByObjectId(oid), n, price);
        if (t.item.isStackable()) l.line = t;
        else {
            assert n == 1 && l.pieces.size() < l.s.getPrivateSellStoreLimit();
            l.pieces.add(t);
        }
        return t;
    }
    static boolean reduceAdena(Player p, ItemProcessType t, long n, Player other, boolean notify) {
        p.coins -= n;
        return true;
    }
    static void addAdena(Player p, ItemProcessType t, long n, Player other, boolean notify) { p.coins += n; }
    static void addItem(Player p, ItemProcessType t, int id, int n, Player other) { throw new AssertionError(); }
}
"""
