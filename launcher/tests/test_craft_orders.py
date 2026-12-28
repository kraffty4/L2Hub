# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Заказ гному. Реальные переходы и журнал, вместо сервера — инвентари и хранилище в памяти.

Отдельная проверка завершения всех операций после обрыва с выводом остатков:
python -X utf8 launcher/tests/test_craft_orders.py audit
"""
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = next(CORE.rglob("PhantomCraft.java")).parent
H5 = next((ROOT / "phantoms/ct26_highfive").rglob("PhantomStoreSafety.java")).parent


def method(source, signature):
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3] + "\n"


def java_source(live=False):
    craft = (JAVA / "PhantomCraft.java").read_text(encoding="utf-8")
    parts = re.findall(r"private static final int(?:\[\])? (?:CRAFTER_CLASSES|CREATE_ITEM) = [^;]+;", craft)
    parts.extend(method(craft, sig) for sig in (
        "static boolean isCrafter(", "static int createItemLevel(", "static RecipeList leatherRecipe(",
    ))
    src = WORLD.replace("/* рецепт */", "\n".join(parts))
    market = (JAVA / "PhantomMarket.java").read_text(encoding="utf-8")
    src = src.replace("/* рынок */", "".join(method(market, signature) for signature in (
        "record Order(", "record Offer(", "static Player seller(", "static Order buyOrder(Player player, PhantomTemplate template)", "static Order buyOrder(Player player, PhantomTemplate template, long", "static boolean sell(",
    )))
    for name in ("PhantomCraftOrders", "PhantomCraftLedger"):
        code = (JAVA / (name + ".java")).read_text(encoding="utf-8")
        src += code[code.index("final class " + name):]
    if live:
        # Бронь High Five — настоящая: и сам реестр занятых, и то, как его зовёт PhantomCompat.
        safety = (H5 / "PhantomStoreSafety.java").read_text(encoding="utf-8")
        busy = re.search(r"private static final Set<Integer> BUSY = [^;]+;", safety)[0]
        src += "class PhantomStoreSafety {\n" + busy + "\n" + "".join(method(safety, sig) for sig in (
            "public static final class Reservation", "static Reservation reserve(", "public static boolean frozen(",
        )) + "}\n"
        compat = (H5 / "PhantomCompat.java").read_text(encoding="utf-8")
        src, n = re.subn(r"    static PhantomCraftOrders\.DealTicket dealTicket\(.*?\n    }\n",
                         lambda _m: method(compat, "static PhantomCraftOrders.DealTicket dealTicket("), src, count=1, flags=re.S)
        assert n == 1
        src = src.replace("/* живая сделка */", LIVE)
    return src


def run_orders(*args):
    jdks = list((ROOT / "runtime").glob("jdk-*"))
    if os.environ.get("JAVA_HOME"):
        jdks.insert(0, Path(os.environ["JAVA_HOME"]))
    exe = "java.exe" if os.name == "nt" else "java"
    java = next((jdk / "bin" / exe for jdk in jdks if (jdk / "bin" / exe).is_file()), None)
    if java is None:
        raise unittest.SkipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "Orders.java"
        src.write_bytes(java_source("live" in args).encode())
        return subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                               str(src), *args], timeout=60,
                              capture_output=True, encoding="utf-8", errors="replace")


class CraftOrdersTest(unittest.TestCase):
    def test_off_by_default(self):
        settings = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        config = next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^HunterCraftOrders = (.*)$", settings, re.M), ["False"])
        self.assertIn('getBoolean("HunterCraftOrders", false)', config)
        self.assertEqual(re.findall(r"^HunterLeatherCommand = (.*)$", settings, re.M), ["False"])
        self.assertIn('getBoolean("HunterLeatherCommand", false)', config)

    def test_orders(self):
        result = run_orders()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("OK", result.stdout)
        # Журнал — единственная возможность сверить спорный заказ после нового резерва.
        warnings = re.findall(r"unresolved ([a-f0-9-]{36}) stage=(\w+) owner=1 maker=2 adena=100 skins=6 leather=1 stacks=", result.stderr)
        self.assertGreaterEqual(len(warnings), 38 + 3)
        self.assertEqual(len(warnings), len({token for token, stage in warnings}))
        self.assertEqual({stage for token, stage in warnings}, {"DEBIT", "CRAFT", "DELIVERY", "PAYMENT", "REFUND"})

    def test_hunter_order_waits_for_live_deal(self):
        """High Five: живой игрок торгует с заказчиком или мастером — заказ ждёт, а не закрывается как UNRESOLVED."""
        result = run_orders("live")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("LIVE OK", result.stdout)
        self.assertNotIn("PhantomCraftOrders:", result.stderr)


LIVE = """
    static void live() throws Exception {
        reset(6);
        final Player trader = new Player(3);
        for (Player partner : new Player[] {a, b}) {
            try (var deal = PhantomStoreSafety.reserve(trader, partner)) {
                assert deal != null;
                visit(); assert token().isEmpty(); totals(1000,1000,6,0,30);
            }
        }
        visit();
        final String id = token(); assert !id.isEmpty();
        for (Player partner : new Player[] {a, b}) {
            try (var deal = PhantomStoreSafety.reserve(trader, partner)) {
                final int asked = DatabaseFactory.asked;
                tick(); now += HOUR; tick(); now -= HOUR;
                assert token().equals(id) && DatabaseFactory.asked == asked : "Занятый заказ не трогает базу";
                totals(900,1000,6,0,30);
            }
        }
        tick(); totals(900,1100,0,1,20); assert a.value.startsWith("DONE:");

        // Обмен с мастером идёт одновременно с тиком: его кошелёк меняется, пока заказ сверяет остатки.
        for (int round = 0; round < 300; round++) {
            reset(6); visit(); assert !token().isEmpty();
            final CyclicBarrier start = new CyclicBarrier(2);
            final var stop = new java.util.concurrent.atomic.AtomicBoolean();
            final Thread trade = new Thread(() -> {
                try { start.await(); } catch (Exception e) { throw new IllegalStateException(e); }
                while (!stop.get()) {
                    try (var deal = PhantomStoreSafety.reserve(trader, b)) {
                        if (deal != null) { b.add(57,1); Thread.onSpinWait(); b.add(57,-1); }
                    }
                }
            });
            trade.start(); start.await();
            while (!a.value.startsWith("DONE:") && !a.value.startsWith("UNRESOLVED:")) tick();
            stop.set(true); trade.join();
            totals(900,1100,0,1,20);
        }
        assert PhantomStoreSafety.reserve(a,b) != null : "Бронь не освобождена";
        System.out.println("LIVE OK");
    }
"""

WORLD = """
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import java.sql.SQLException;

class Orders {
    static final long HOUR = 3600000;
    static long now;
    static Player a, b;

    static void reset(int skins) {
        now = System.currentTimeMillis();
        PhantomHuntersConfig.HUNTER_CRAFT_ORDERS = true;
        DatabaseFactory.reset();
        a = new Player(1);
        b = new Player(2);
        a.bag.put(1867, (long)skins);
        a.saveBag();
        RecipeList.quantity = 6;
    }
    /* живая сделка */
    static void visit() { PhantomCraftOrders.visit(a, now); }
    static void tick() { PhantomCraftOrders.tick(a, now); }
    static String token() { return PhantomCraftOrders.orderToken(a); }
    static void totals(long owner, long smith, long skins, long product, int mp) {
        assert a.getAdena() == owner && b.getAdena() == smith;
        assert a.n(1867) == skins && a.n(1882) == product && b.mp == mp;
    }
    static void restart() {
        a = new Player(1);
        b = new Player(2);
    }
    static void buySkin() {
        Player vendor = new Player(3);
        vendor.bag.put(1867,1L);
        a.type=PrivateStoreType.BUY;
        var row=PhantomMarket.buyOrder(a,null);
        var offer=new PhantomMarket.Offer(1,21,row.itemId(),1,row.price(),row.name(),true);
        assert PhantomMarket.sell(vendor,offer);
        assert !PhantomMarket.sell(vendor,offer);
        assert vendor.getAdena()==1076 && vendor.n(1867)==0;
        assert a.type==PrivateStoreType.NONE;
        // Обрыв внутри отдельной сделки с лавкой здесь не моделируем.
        a.saveBag();
        vendor.saveBag();
    }
    record Snapshot(String stage,long owner,long maker,long skins,long leather,int mp) {
        static Snapshot read(){
            return new Snapshot(a.value.split(":")[0], a.getAdena(), b.getAdena(), a.n(1867), a.n(1882), b.mp);
        }
    }
    static int interrupted(boolean audit, String op, int skins, int cash, int smith, String... points) {
        int failures = 0;
        for(String point : points) {
            reset(skins);
            a.bag.put(57,(long)cash); a.saveBag();
            b.bag.put(57,(long)smith); b.saveBag();
            if(!op.equals("debit")) visit();
            String id=token();
            if(op.equals("expire")) now+=HOUR;
            DatabaseFactory.stop=point;
            try {
                switch(op) {
                    case "debit" -> visit();
                    case "craft", "expire" -> tick();
                    case "cancel" -> PhantomCraftOrders.cancel(a,id);
                    default -> throw new AssertionError(op);
                }
                throw new AssertionError("Нет точки обрыва " + op + "/" + point);
            } catch(DatabaseFactory.PowerLoss expected) {
                // Пропускаем штатное сохранение при выходе. Новый Player видит только записанные строки.
            } finally {
                DatabaseFactory.stop=null;
            }
            restart();
            Snapshot saved=Snapshot.read();
            if(op.equals("debit")) now+=HOUR; // Даже незакрытый резерв уже должен вернуться.
            tick();
            Snapshot recovered=Snapshot.read();
            restart(); tick();
            assert !PhantomCraftOrders.cancel(a,id);
            assert Snapshot.read().equals(recovered) : op + "/" + point + ": повторное движение";
            assert recovered.owner<=cash && recovered.maker<=smith+100 && recovered.leather<=1;
            assert recovered.owner+recovered.maker<=cash+smith;
            assert recovered.skins+6*recovered.leather<=skins;
            Snapshot target=op.equals("craft")
                ? new Snapshot("DONE",cash-100,smith+100,skins-6,1,20)
                : new Snapshot(op.equals("cancel")?"CANCELLED":"EXPIRED",cash,smith,skins,0,30);
            boolean complete=recovered.equals(target);
            // Даже без строгой проверки запрещены поломки рабочих стадий и неверный итог закрытого заказа.
            if(Set.of("HELD","DONE","CANCELLED","EXPIRED").contains(saved.stage)
                    || Set.of("DONE","CANCELLED","EXPIRED").contains(recovered.stage)) {
                assert complete : op + "/" + point + ": " + recovered;
            }
            if(!complete && !recovered.stage.equals("UNRESOLVED")) failures++;
            String[] fields=a.value.split(":");
            assert fields.length==14 && fields[6].equals("2") && fields[7].equals("100");
            assert fields[8].equals("6") && fields[9].equals("1");
            assert fields[10].equals("100057") && fields[11].equals("101867");
            if(!op.equals("debit")) assert fields[5].equals(id);
            if(recovered.stage.equals("DONE")) assert fields[12].equals("101882") && fields[13].equals("200057");
            if(!complete) assert recovered.stage.equals("UNRESOLVED") && !PhantomCraftOrders.keepsSkins(a);
            // Заказ доступен снова после штатной паузы. Убираем ограничения сценария на остатки.
            now+=HOUR;
            a.bag.put(1867,6L); a.bag.put(57,1000L); a.bag.remove(1882); a.saveBag();
            visit();
            assert !token().isEmpty() && !token().equals(id) : "Повторный заказ заблокирован";
            assert PhantomCraftOrders.cancel(a,token());
            if(audit) System.out.printf("%s %d/%d/%d %s %s -> %s %s%n",
                op,skins,cash,smith,point,saved,recovered,complete?"OK":recovered.stage);
        }
        return failures;
    }
    static void interruptions(boolean audit) {
        int failures=0;
        for(int cash : new int[]{1000,100}) {
            failures+=interrupted(audit,"debit",5,cash,1000,"DEBIT","ram-1-57","db-1-57","HELD");
            failures+=interrupted(audit,"cancel",5,cash,1000,"REFUND","ram-1-57","db-1-57","CANCELLED");
            failures+=interrupted(audit,"expire",5,cash,1000,"REFUND","ram-1-57","db-1-57","EXPIRED");
        }
        for(int skins : new int[]{6,7}) {
            failures+=interrupted(audit,"craft",skins,1000,skins==6?0:1000,"CRAFT","ram-1-1867",
                "db-1-1867","MP","DELIVERY","ram-1-1882","db-1-1882","PAYMENT","ram-2-57","db-2-57","DONE");
        }
        if(audit && failures>0) throw new AssertionError("Не завершены после обрыва: "+failures);
    }
    public static void main(String[] args) throws Exception {
        Logger logger=Logger.getLogger(PhantomCraftOrders.class.getName());
        logger.setUseParentHandlers(false);
        logger.setLevel(java.util.logging.Level.WARNING);
        logger.addHandler(new java.util.logging.Handler(){
            public void publish(java.util.logging.LogRecord rec){System.err.println(rec.getMessage());}
            public void flush(){}
            public void close(){}
        });
        if (args.length>0 && args[0].equals("live")) {
            Orders.class.getDeclaredMethod("live").invoke(null);
            return;
        }
        interruptions(args.length>0 && args[0].equals("audit"));
        for(String stage : List.of("DEBIT","CRAFT","REFUND","HELD")){
            reset(6);
            String id=UUID.randomUUID().toString();
            DatabaseFactory.vars.put(1,stage+":1:2:"+(now+HOUR)+":0:"+id);
            restart(); tick(); restart(); tick();
            if(stage.equals("HELD")){
                assert a.value.startsWith("DONE:");
                totals(1000,1100,0,1,20);
            }else{
                assert a.value.startsWith("UNRESOLVED:") && a.value.contains(id+":2:100:6:1:");
                totals(1000,1000,6,0,30);
            }
            assert !PhantomCraftOrders.cancel(a,id);
        }

        // Имя мастера: исполнено — да, срок вышел — разберутся, отмена и выключение — ничего.
        PhantomRepute.log.clear();
        reset(6); visit(); tick(); assert PhantomRepute.log.equals(List.of("done")) : PhantomRepute.log;
        reset(5); visit(); tick(); now += HOUR; tick(); tick(); assert PhantomRepute.log.equals(List.of("done", "watch", "expired")) : PhantomRepute.log;
        reset(5); visit(); PhantomCraftOrders.cancel(a, token());
        reset(5); visit(); PhantomHuntersConfig.HUNTER_CRAFT_ORDERS = false; tick();
        assert a.value.startsWith("CANCELLED:") && PhantomRepute.log.size() == 3 : PhantomRepute.log;

        reset(6);
        PhantomHuntersConfig.HUNTER_CRAFT_ORDERS = false;
        visit(); tick(); totals(1000,1000,6,0,30); assert token().isEmpty();

        reset(6);
        a.spare = 99; visit(); a.spare = 1000;
        b.skill = 0; visit(); b.skill = 1;
        b.far = true; visit(); b.far = false;
        RecipeList.quantity = 5; visit(); RecipeList.quantity = 6;
        totals(1000,1000,6,0,30); assert token().isEmpty();
        visit(); visit(); totals(900,1000,6,0,30);
        String id = token(); assert !id.isEmpty();
        restart(); assert token().equals(id);
        b.skill = 0; tick(); b.skill = 1;
        b.mp = 9; tick(); b.mp = 30;
        b.far = true; tick(); b.far = false;
        a.full = true; tick(); a.full = false;
        totals(900,1000,6,0,30);
        tick(); tick(); restart(); tick(); visit();
        assert !PhantomCraftOrders.cancel(a,id);
        totals(900,1100,0,1,20);

        reset(5);
        visit(); tick(); assert PhantomCraftOrders.keepsSkins(a);
        PhantomHuntersConfig.HUNTER_BUY_STORES=false;
        assert PhantomMarket.buyOrder(a,null)==null;
        PhantomHuntersConfig.HUNTER_BUY_STORES=true;
        for (int i = 0; i < 3; i++) {
            var offer = PhantomMarket.buyOrder(a,null);
            assert offer.itemId() == 1867 && offer.price() == 76;
            totals(900,1000,5,0,30);
        }
        buySkin();
        assert PhantomCraftOrders.buyOrder(a, 0) == null;
        totals(824,1000,6,0,30);
        tick(); totals(824,1100,0,1,20);

        reset(5);
        visit(); id = token();
        buySkin();
        assert !PhantomCraftOrders.cancel(b,id);
        assert !PhantomCraftOrders.cancel(a,"bad");
        assert PhantomCraftOrders.cancel(a,id);
        restart(); assert !PhantomCraftOrders.cancel(a,id);
        tick(); totals(924,1000,6,0,30);
        now += HOUR;
        visit(); assert !token().isEmpty() && !PhantomCraftOrders.cancel(a,id);
        totals(824,1000,6,0,30);

        reset(5);
        visit(); now += HOUR; restart(); tick(); tick(); restart(); tick();
        totals(1000,1000,5,0,30); assert token().isEmpty();
        reset(6);
        visit(); PhantomHuntersConfig.HUNTER_CRAFT_ORDERS = false;
        tick(); tick(); totals(1000,1000,6,0,30);

        // Потеря подтверждения после реальной операции не должна запускать её второй раз.
        reset(6);
        DatabaseFactory.failItem = 57; visit(); restart(); tick(); visit();
        totals(900,1000,6,0,30); assert token().isEmpty();
        reset(6);
        visit(); id = token(); DatabaseFactory.failItem = 1882; tick();
        restart(); tick(); visit(); assert !PhantomCraftOrders.cancel(a,id);
        totals(900,1000,0,1,20);
        reset(6);
        visit(); id = token(); DatabaseFactory.failItem = 57;
        assert !PhantomCraftOrders.cancel(a,id);
        restart(); tick(); assert !PhantomCraftOrders.cancel(a,id);
        totals(1000,1000,6,0,30);
        reset(6);
        visit(); DatabaseFactory.dropWrite = true; tick(); totals(900,1000,6,0,30);
        restart(); tick(); totals(900,1100,0,1,20);
        reset(6);
        DatabaseFactory.vars.put(1,"HELD:bad"); restart(); visit(); tick();
        totals(1000,1000,6,0,30);

        reset(6);
        a.phantom = false;
        visit(); assert token().isEmpty();
        assert PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        b.type = PrivateStoreType.MANUFACTURE;
        PhantomHuntersConfig.HUNTER_LEATHER_COMMAND = false;
        assert PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        PhantomHuntersConfig.HUNTER_LEATHER_COMMAND = true;
        PhantomCompat.busy = true;
        assert PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        PhantomCompat.busy = false;
        totals(1000,1000,6,0,30);
        assert !PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        assert PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        b.type = PrivateStoreType.NONE; tick(); totals(900,1000,6,0,30);
        b.type = PrivateStoreType.MANUFACTURE;
        PhantomCompat.busy = true; tick();
        assert !PhantomCraftOrders.cancel(a,token());
        PhantomCompat.busy = false; totals(900,1000,6,0,30);
        tick(); totals(900,1100,0,1,20);
        assert a.notified == 1 && PhantomCompat.open == 0;

        // Заказ охотника от ключа .leather не зависит. Бронь та же: пока она занята, не меняем ничего и не спрашиваем базу.
        reset(6);
        PhantomHuntersConfig.HUNTER_LEATHER_COMMAND = false;
        PhantomCompat.busy = true;
        int asked = DatabaseFactory.asked;
        visit(); assert token().isEmpty(); totals(1000,1000,6,0,30);
        assert DatabaseFactory.asked == asked;
        PhantomCompat.busy = false; visit(); assert !token().isEmpty();
        PhantomCompat.busy = true; asked = DatabaseFactory.asked;
        tick(); totals(900,1000,6,0,30); assert a.value.startsWith("HELD:");
        assert DatabaseFactory.asked == asked;
        PhantomCompat.busy = false; tick(); totals(900,1100,0,1,20);
        assert a.notified == 0 && PhantomCompat.open == 0;
        // Возврат по сроку тоже ждёт освобождения.
        reset(6); visit(); now += HOUR;
        PhantomCompat.busy = true; tick(); totals(900,1000,6,0,30);
        PhantomCompat.busy = false; tick(); totals(1000,1000,6,0,30);
        assert a.value.startsWith("EXPIRED:") && PhantomCompat.open == 0;
        PhantomHuntersConfig.HUNTER_LEATHER_COMMAND = true;

        reset(6);
        visit();
        final String code = token();
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> craft = pool.submit(() -> { start.await(); tick(); return null; });
            Future<Boolean> cancel = pool.submit(() -> { start.await(); return PhantomCraftOrders.cancel(a,code); });
            craft.get(5,TimeUnit.SECONDS);
            if (cancel.get(5,TimeUnit.SECONDS)) totals(1000,1000,6,0,30);
            else totals(900,1100,0,1,20);
        } finally { pool.shutdownNow(); }
        System.out.println("OK");
    }
}
class PhantomCraft {
    /* рецепт */
}
class PhantomReputeModel {enum Kind {CRAFT, TRADE}}
class PhantomRepute {
    static final List<String> log = new ArrayList<>();
    static List<Player> choose(Player customer, List<Player> makers, PhantomReputeModel.Kind kind) {return makers;}
    static void watch(UUID order, boolean customerReady, boolean makerHere) {if (!customerReady && makerHere) log.add("watch");}
    static void crafted(UUID order, Player maker, Player customer, long paid, long usual) {log.add("done");}
    static void expired(UUID order, int maker, Player customer) {log.add("expired");}
    static void dealt(Player keeper, Player visitor, int item, long count, long price, boolean buys) {}
}
class PhantomMarketDeals {
    static boolean taken(Player shop, TradeList list, int object, int item, long count) {return false;}
}
class PhantomScarcity { static PhantomMarket.Order buyOrder(Player player, long spent) { return null; } }
class PhantomClanTrials { static PhantomClanTrials getInstance() { return new PhantomClanTrials(); } void onDeal(Player player, int itemId, long adena) {} }
class PhantomHuntersConfig { static boolean HUNTER_CRAFT_ORDERS, HUNTER_LEATHER_COMMAND=true, HUNTER_BUY_STORES=true; }
class PhantomHunterOutfit {
    record Want(int itemId,long price,long missing) {}
    static Want want(Player p,PhantomTemplate t) { return null; }
    static long spareAdena(Player p) { return Math.min(p.spare,p.getAdena()); } }
class PhantomMarket {
    static final double MIN_BUY_FACTOR=0.5;
    static final Logger LOGGER=Logger.getLogger("test");
    static double buyFactor(PhantomTemplate t){return 1;}
    /* рынок */
}
class PhantomTemplate {}
class OfflineTradeConfig { static boolean OFFLINE_TRADE_ENABLE, STORE_OFFLINE_TRADE_IN_REALTIME; }
class OfflineTraderTable {
    static OfflineTraderTable getInstance(){throw new AssertionError();}
    void onTransaction(Player p,boolean empty,boolean sold){}
}
class PhantomMarketMemory {
    static void deal(int id,long n,long price,boolean demand){
        assert id==1867 && n==1 && price==76 && !demand;
    }
}
record RequestTrade(int id,long n,long price) {}
class TradeList {
    int getItemCount(){return 0;}
    boolean privateStoreSell(Player vendor,RequestTrade[] rows) {
        assert rows.length==1;
        RequestTrade row=rows[0];
        vendor.add(row.id(),-row.n()); vendor.add(57,row.price());
        Orders.a.add(row.id(),row.n()); Orders.a.add(57,-row.price());
        return true;
    }
}
class PhantomTownStop {static boolean needsReload(Player player){return false;}}
class PhantomManager {
    static PhantomManager getInstance() { return new PhantomManager(); }
    boolean isPhantom(Player p) { return p.phantom; }
}
class PhantomHunterManager {
    static PhantomHunterManager getInstance() { return new PhantomHunterManager(); }
    boolean isHunter(Player p) { return p.phantom; }
}
class World {
    static Player getPlayer(int id) { return id==1 ? Orders.a : id==2 ? Orders.b : null; }
    static List<Player> getVisibleObjectsInRange(Player p, Class<Player> c, int range) { return List.of(Orders.b); }
}
enum ZoneId { PEACE }
enum PrivateStoreType { NONE, MANUFACTURE, BUY, SELL }
enum ItemProcessType { TRANSFER, CRAFT }
class Inventory { static final int MAX_ADENA=2000000000; }
class RecipeData {
    static RecipeData getInstance() { return new RecipeData(); }
    RecipeList getRecipeList(int id) { return id==25 ? new RecipeList() : null; }
}
class RecipeList {
    static int quantity;
    enum Stat { MP }
    int getRecipeId(){return 1814;} int getLevel(){return 1;} int getItemId(){return 1882;}
    boolean isDwarvenRecipe(){return true;} int getSuccessRate(){return 100;} int getCount(){return 1;}
    RecipeList[] getRecipes(){return new RecipeList[]{new RecipeList(){int getItemId(){return 1867;}}};}
    int getQuantity(){return quantity;} RecipeList[] getStatUse(){return new RecipeList[]{this};}
    Stat getType(){return Stat.MP;} int getValue(){return 10;}
}
class ItemData {
    static ItemData getInstance(){return new ItemData();}
    ItemTemplate getTemplate(int id){return new ItemTemplate();}
}
class ItemTemplate {
    boolean isTradeable(){return true;} long getReferencePrice(){return 150;} String getName(){return "skin";}
}
record Item(Player owner, int id, long count) {
    int getObjectId(){return owner.id*100000+id;}
    long getCount(){return count;}
    void updateDatabase(boolean force){assert force; owner.saveItem(id);}
}
class Player {
    final int id;
    boolean phantom=true, far, full;
    int skill=1, mp, spare=1000;
    PrivateStoreType type=PrivateStoreType.NONE;
    volatile String value;
    final Map<Integer,Long> bag;
    Player(int id) {
        this.id=id;
        value=DatabaseFactory.vars.getOrDefault(id,"");
        bag=new HashMap<>(DatabaseFactory.items.computeIfAbsent(id,k->new HashMap<>(Map.of(57,1000L))));
        mp=DatabaseFactory.mp.getOrDefault(id,30);
    }
    long n(int id){return bag.getOrDefault(id,0L);}
    void saveBag(){DatabaseFactory.items.put(id,new HashMap<>(bag));}
    void saveItem(int item){
        var saved=DatabaseFactory.items.get(id);
        if(n(item)==0) saved.remove(item);
        else saved.put(item,n(item));
        DatabaseFactory.after("db-"+id+"-"+item);
    }
    void add(int item,long delta){
        bag.put(item,n(item)+delta);
        assert n(item)>=0;
        DatabaseFactory.after("ram-"+id+"-"+item);
        // Mobius удаляет последнюю единицу сразу. Для непустой стопки нужен updateDatabase.
        if(n(item)==0) saveItem(item);
    }
    Player getVariables(){return this;}
    TradeList getBuyList(){return new TradeList();}
    void setPrivateStoreType(PrivateStoreType newType){type=newType;}
    String getName(){return "test";}
    void broadcastUserInfo(){}
    boolean isDetached(){return false;}
    Player getClient(){return this;}
    String getString(String key,String def){return value;}
    void set(String key,String next){value=next;}
    void saveNow(){
        if(!DatabaseFactory.dropWrite){
            DatabaseFactory.vars.put(id,value);
            DatabaseFactory.after(value.split(":")[0]);
        }
        DatabaseFactory.dropWrite=false;
    }
    int getObjectId(){return id;} boolean isOnline(){return true;} boolean isInOfflineMode(){return phantom;}
    Player getPlayerClass(){return this;} int getId(){return id==2 ? 56 : 1;}
    int getSkillLevel(int id){return id==172 ? skill : 0;}
    boolean isDead(){return false;} boolean isInCombat(){return false;} boolean isCastingNow(){return false;}
    boolean isTeleporting(){return false;} boolean isInOlympiadMode(){return false;}
    Object getActiveTradeList(){return null;} boolean isInsideZone(ZoneId z){return true;}
    PrivateStoreType getPrivateStoreType(){return type;} int getInstanceId(){return 0;}
    double calculateDistance3D(Player p){return far ? 151 : 150;}
    double getCurrentMp(){return mp;}
    // Модель без регенерации и отложенной записи персонажа.
    void reduceCurrentMp(double d){mp-=d;DatabaseFactory.mp.put(id,mp);DatabaseFactory.after("MP");}
    long getAdena(){return n(57);} Player getInventory(){return this;}
    long getInventoryItemCount(int id,int level){return n(id);}
    boolean validateCapacityByItemId(int id,long count){return !full;}
    boolean validateWeightByItemId(int id,long count){return true;}
    Item destroyItemByItemId(ItemProcessType t,int id,int n,Player p,Player ref){add(id,-n);return new Item(this,id,n);}
    // Метод Player сообщает клиенту о списании, метод сумки — нет.
    int notified;
    boolean destroyItemByItemId(ItemProcessType t,int id,int n,Player ref,boolean msg){add(id,-n);notified++;return true;}
    Item getItemByItemId(int id){return n(id)==0 ? null : new Item(this,id,n(id));}
}
class PhantomCompat {
    static boolean busy;
    static int tickets, open;
    static PhantomCraftOrders.DealTicket dealTicket(Player customer,Player maker){
        if(busy) return null;
        tickets++; open++;
        return () -> open--;
    }
    static RequestTrade requestTrade(int obj,int id,long n,long price){return new RequestTrade(id,n,price);}
    static boolean reduceAdena(Player p,ItemProcessType t,long n,Player ref,boolean msg){p.add(57,-n);return true;}
    static void addAdena(Player p,ItemProcessType t,long n,Player ref,boolean msg){p.add(57,n);}
    static Item addItem(Player p,ItemProcessType t,int id,int n,Player ref){p.add(id,n);return p.getItemByItemId(id);}
}
class DatabaseFactory {
    static final Map<Integer,String> vars = new HashMap<>();
    static final Map<Integer,Map<Integer,Long>> items = new HashMap<>();
    static final Map<Integer,Integer> mp = new HashMap<>();
    static int failItem, asked;
    static boolean dropWrite;
    static String stop;
    static class PowerLoss extends Error {}
    static void after(String point){
        if(point.equals(stop)) throw new PowerLoss();
    }
    static void reset(){vars.clear();items.clear();mp.clear();failItem=0;dropWrite=false;}
    static Connection getConnection(){asked++;return new Connection();}
}
class Connection implements AutoCloseable {
    public void close(){}
    PreparedStatement prepareStatement(String sql){assert sql.startsWith("SELECT ");return new PreparedStatement();}
}
class PreparedStatement implements AutoCloseable {
    int owner,id;
    public void close(){}
    void setInt(int n,int v){if(n==1) owner=v; else id=v;}
    void setString(int n,String v){assert n==2;}
    ResultSet executeQuery(){return new ResultSet(owner,id);}
}
record ResultSet(int owner,int id) implements AutoCloseable {
    public void close(){}
    boolean next(){return id!=0 || DatabaseFactory.vars.containsKey(owner);}
    String getString(int n){return DatabaseFactory.vars.get(owner);}
    long getLong(int n){
        if(id==DatabaseFactory.failItem){DatabaseFactory.failItem=0;return -1;}
        return DatabaseFactory.items.get(owner).getOrDefault(id,0L);
    }
}
"""


if __name__ == "__main__":
    if sys.argv[1:] == ["audit"]:
        audit = run_orders("audit")
        print(audit.stdout, end="")
        if audit.returncode:
            print(audit.stderr, end="", file=sys.stderr)
        sys.exit(audit.returncode)
    unittest.main()
