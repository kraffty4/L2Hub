# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Лавка двух игроков, скупка, прямой обмен, расчёт пешки у NPC и счёт стопок High Five: другой поток меняет стопку или адену посреди сделки.

Код Mobius и врезки — mobius_deals.py. Чужой поток настоящий, вклинивается в названную точку, и ждём мы его по состоянию
(закончил или встал на мониторе), поэтому исход не зависит от скорости машины. Те же сцены идут и на чистом Mobius:
он обязан ошибиться, иначе проверка ничего не ловит. Сделки с пешками идут другим путём (PhantomPrivateStore)."""
import unittest

try:
    from .mobius_deals import EXCHANGE, TRADE, body, model, patched, quiet
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from mobius_deals import EXCHANGE, TRADE, body, model, patched, quiet
    from test_hunter_market_chat import run_java, source


IMPORTS = "import java.util.concurrent.*;\nimport java.util.concurrent.locks.*;\n"


BUY = "int buy(Player player, Set<RequestTrade> items, long totalPrice)\n{\nfinal PlayerInventory ownerInventory = _owner.getInventory();\n"


def trade(now):
    """Тела finishPurchase и finishSale. В Mobius это хвосты privateStoreBuy и privateStoreSell."""
    if now:
        code = patched(TRADE, "TradeList.java", 8)
        limit = code[code.index("\t\t// L2Hub: продавцу с почти полным"):]
        limit = limit[:limit.index("\t\ttry (var ticket")]
        return BUY + limit + "return finishPurchase(player, items, totalPrice);\n}\n" + "".join(body(code, "private " + name) for name in ("int finishPurchase(", "int handOver(", "boolean finishSale(", "boolean handOver(")).replace("private ", "")
    buy = TRADE[TRADE.index("\t\tif (!playerInventory.reduceAdena("):]
    sell = TRADE[TRADE.index("\t\tboolean ok = false;"):]
    return BUY + "return finishPurchase(player, items, totalPrice);\n}\n" + ("int finishPurchase(Player player, Set<RequestTrade> items, long totalPrice)\n{\n"
            "final PlayerInventory ownerInventory = _owner.getInventory();\nfinal PlayerInventory playerInventory = player.getInventory();\n"
            + buy[:buy.index("\n\t}\n") + 4] + "boolean finishSale(Player player, RequestTrade[] items)\n{\n" + sell)


class DealRaceTest(unittest.TestCase):
    def check(self, java, now):
        run_java(self, IMPORTS + java.replace("/*now*/", str(now).lower()).replace("/*trade*/", trade(now)) + model(now))

    def test_store_pays_for_transferred(self):
        self.check(STORE, True)

    def test_store_mobius_overpays(self):
        self.check(STORE, False)

    def exchange(self, now):
        code = quiet(patched(EXCHANGE, "TradeList.java", 6) if now else EXCHANGE)
        run_java(self, IMPORTS + "import java.util.logging.*;\n" + EXCHANGE_CHECK.replace("/*now*/", str(now).lower()).replace("/*exchange*/", code.replace("private ", "")) + model(now))

    def test_exchange_all_or_nothing(self):
        self.exchange(True)

    def test_exchange_mobius_breaks_in_half(self):
        self.exchange(False)

    def ledger(self, code, now):
        code = "\n".join(line for line in code.splitlines() if not line.startswith(("package ", "import ")))
        run_java(self, IMPORTS + "import java.sql.*;\nimport java.util.logging.*;\n" + LEDGER.replace("/*now*/", str(now).lower()) + model(True) + code)

    def test_ledger_takes_what_it_priced(self):
        self.ledger(source("TownLedger", "ct26_highfive"), True)

    def protected(self, stale):
        """Защищённая лавка целиком: PhantomPrivateStore, PhantomTownLedger, TradeList и сумка. stale — кошелёк, как до правки."""
        code = source("PrivateStore", "ct26_highfive")
        code = code[code.index("public final class"):].replace("public final class", "final class")
        for name in ("check(", "require("):
            code = code.replace(name, "PhantomTownLedger." + name)
        ledger = "\n".join(line for line in source("TownLedger", "ct26_highfive").splitlines() if not line.startswith(("package ", "import ")))
        bag = model(True)
        if stale:
            for new, old in (("final Item adena = getItemByItemId(ADENA_ID);", "final Item adena = _adena;"), ("(adena == null) || !_items.contains(adena)", "false")):
                self.assertEqual(bag.count(new), 1, new)
                bag = bag.replace(new, old)
        java = PROTECTED + LIST.replace("/*trade*/", trade(True)) + LEDGER[LEDGER.index("/** Таблица items"):]
        run_java(self, IMPORTS + "import java.sql.*;\nimport java.util.function.*;\nimport java.util.logging.*;\n"
                 + java.replace("/*now*/", str(not stale).lower()) + bag + code + ledger)

    def test_protected_store_finds_adena(self):
        self.protected(False)

    def test_protected_store_before(self):
        self.protected(True)

    def test_ledger_before(self):
        """Код расчёта до 1.5.16 включительно: остаток читался заново, стопка для пополнения не сверялась под замком."""
        code = source("TownLedger", "ct26_highfive")
        # Та же сверка стопки — и у вещей без оплаты (PhantomTownLedger.goods).
        for new, old, times in (("item, count, count)", "item, item.getCount())", 1), ("counts[0], counts[0])", "counts[0])", 1),
                                ("check(!template.isStackable() || (inv.getItemByItemId(id) == stack));", "", 2),
                                ("check((process != ItemProcessType.BUY) || (inv.getAdenaInstance() == debit));", "", 1)):
            self.assertEqual(code.count(new), times, new)
            code = code.replace(new, old)
        self.ledger(code, False)

    def test_stacks_keep_every_change(self):
        self.check(STACKS, True)

    def test_stacks_mobius_loses_changes(self):
        self.check(STACKS, False)


LIST = r"""
class TradeList {
    static final long MAX_ADENA = Item.MAX_ADENA;
    final Player _owner;
    final List<TradeItem> _items = new ArrayList<>();
    boolean locked;
    TradeList(Player owner) {_owner = owner;}
    void lock() {locked = true;}
    void removeItem(int objectId, int itemId, long count) {}
    Player getOwner() {return _owner;}
    boolean isLocked() {return locked;}
    boolean isPackaged() {return false;}
    int getItemCount() {return _items.size();}
    List<TradeItem> getItems() {return _items;}
/*trade*/
}
"""

STORE = LIST + r"""
class Check {
    static final boolean NOW = /*now*/;
    static final int ORE = 1865, COAL = 1870;
    enum Where {CHECKED, TAKING}
    /** Отдал покупатель, получил продавец, пришло покупателю, осталось у продавца, забрал чужой поток. */
    record Result(long paid, long earned, long received, long left, long stolen) {}

    static Item stack(Player player, int id, int objectId, long count) {return player.bag.put(new Item(id, objectId, count, true, 20));}
    static void at(Where where, Player seller, Runnable work) {
        if (where == Where.CHECKED) {seller.onCheck = work;}
        if (where == Where.TAKING) {seller.bag.onTransfer = work;}
    }

    /** order — скупка: владелец лавки покупает. Иначе он продаёт. */
    static Result deal(boolean order, long stock, long want, long steal, Where where, long cash) {
        Player buyer = new Player(), seller = new Player();
        stack(buyer, 57, 1, cash);
        stack(seller, 57, 2, 5);
        Item ore = stack(seller, ORE, 7, stock);
        AtomicLong stolen = new AtomicLong();
        List<Thread> threads = new ArrayList<>();
        at(where, seller, () -> threads.add(Race.start(() -> {
            if (seller.bag.destroyItem(ItemProcessType.FEE, ore, steal, seller, null) != null) {stolen.set(steal);}
        })));
        RequestTrade row = new RequestTrade(7, ORE, want, 10);
        if (order) {
            TradeList list = new TradeList(buyer);
            list._items.add(new TradeItem(ORE, 10, want));
            list.finishSale(seller, new RequestTrade[] {row});
        } else {
            new TradeList(seller).finishPurchase(buyer, new LinkedHashSet<>(List.of(row)), want * 10);
        }
        assert threads.size() == (where == null ? 0 : 1);
        threads.forEach(Race::join);
        Result result = new Result(cash - buyer.bag.total(57), seller.bag.total(57) - 5, buyer.bag.total(ORE), seller.bag.total(ORE), stolen.get());
        assert result.received + result.left + result.stolen == stock : result;
        assert (buyer.getAdena() == buyer.bag.total(57)) && (seller.getAdena() == seller.bag.total(57));
        assert !NOW || ((result.paid == result.received * 10) && (result.earned == result.paid)) : result;
        return result;
    }

    public static void main(String[] args) {
        for (boolean order : new boolean[] {false, true}) {
            // Без чужого потока. Во второй строке у покупателя адены ровно на покупку: стопка исчезает целиком. В чистом Mobius
            // лавка на этом падала с NPE (закрыто раньше), поэтому на нём такую сцену не разыгрываем.
            Race.equal(deal(order, 100, 40, 0, null, 5000), new Result(400, 400, 40, 60, 0));
            if (NOW || order) {Race.equal(deal(order, 100, 100, 0, null, 1000), new Result(1000, 1000, 100, 0, 0));}
            for (long cash : new long[] {5000, 1000}) {
                if (NOW) {
                    // Списали раньше: не хватает — сделки нет, плата вернулась. Хватает — передано и оплачено заявленное.
                    Race.equal(deal(order, 100, 100, 60, Where.CHECKED, cash), new Result(0, 0, 0, 40, 60));
                    Race.equal(deal(order, 100, 100, 60, Where.TAKING, cash), new Result(1000, 1000, 100, 0, 0));
                } else if (order || (cash > 1000)) {
                    // Mobius: пришло 40, заплачено за 100.
                    Race.equal(deal(order, 100, 100, 60, Where.CHECKED, cash), new Result(1000, 1000, 40, 0, 60));
                    Race.equal(deal(order, 100, 100, 60, Where.TAKING, cash), new Result(1000, 1000, 40, 0, 60));
                }
            }
            Race.equal(deal(order, 100, 30, 60, Where.CHECKED, 5000), new Result(300, 300, 30, 10, 60));
            // Вещи не стало совсем. В лавке Mobius берёт полную цену ни за что, в скупке пропускает строку.
            Race.equal(deal(order, 100, 100, 100, Where.CHECKED, 5000), NOW || order ? new Result(0, 0, 0, 0, 100) : new Result(1000, 1000, 0, 0, 100));
        }
        basket(false);
        basket(true);
        spentAdena(Where.CHECKED);
        spentAdena(Where.TAKING);
        wrongRow();
        busyBag();
        packets();
        purses();
        limit();
    }

    /** Сорвалась вторая строка из трёх. Лавка на ней останавливается, скупка идёт дальше. */
    static void basket(boolean order) {
        Player buyer = new Player(), seller = new Player();
        stack(buyer, 57, 1, 4000);
        TradeList list = new TradeList(order ? buyer : seller);
        List<RequestTrade> rows = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            Item item = stack(seller, ORE + n, 7 + n, 100);
            rows.add(new RequestTrade(7 + n, ORE + n, 100, 10));
            list._items.add(new TradeItem(ORE + n, 10, 100));
            if (n == 1) {
                // Крадём из второй стопки, пока идёт первая.
                seller.bag.onTransfer = () -> seller.onCheck = () ->
                    Race.join(Race.start(() -> seller.bag.destroyItem(ItemProcessType.FEE, item, 1, seller, null)));
            }
        }
        if (order) {assert list.finishSale(seller, rows.toArray(new RequestTrade[0]));}
        else {Race.equal(list.finishPurchase(buyer, new LinkedHashSet<>(rows), 3000), NOW ? 2 : 0);}
        long got = buyer.bag.total(ORE) + buyer.bag.total(ORE + 1) + buyer.bag.total(ORE + 2);
        Race.equal(got, !NOW ? 299L : order ? 200L : 100L);
        Race.equal(seller.bag.total(57), NOW ? got * 10 : 3000L);
        Race.equal(buyer.bag.total(57) + seller.bag.total(57), 4000L);
    }

    /** Скупка: адену скупщика тратит другой поток. Mobius отдавал вещи и уходил, не заплатив. */
    static void spentAdena(Where where) {
        Player buyer = new Player(), seller = new Player();
        Item cash = stack(buyer, 57, 1, 1000);
        stack(seller, ORE, 7, 100);
        TradeList list = new TradeList(buyer);
        list._items.add(new TradeItem(ORE, 10, 100));
        AtomicBoolean spent = new AtomicBoolean();
        at(where, seller, () -> Race.join(Race.start(() -> spent.set(buyer.bag.destroyItem(ItemProcessType.FEE, cash, 1000, buyer, null) != null))));
        boolean ok = list.finishSale(seller, new RequestTrade[] {new RequestTrade(7, ORE, 100, 10)});
        long moved = buyer.bag.total(ORE);
        Race.equal(moved, !NOW || (where == Where.TAKING) ? 100L : 0L);
        Race.equal(seller.bag.total(57), NOW ? moved * 10 : 0L);
        Race.equal(spent.get(), !NOW || (where == Where.CHECKED));
        Race.equal(ok, NOW && (where == Where.TAKING));
    }

    /** Скупка: вторая строка ссылается на чужую вещь. За первую всё равно платят. */
    static void wrongRow() {
        Player buyer = new Player(), seller = new Player();
        stack(buyer, 57, 1, 5000);
        stack(seller, ORE, 7, 100);
        stack(seller, COAL, 8, 100);
        TradeList list = new TradeList(buyer);
        list._items.add(new TradeItem(ORE, 10, 100));
        list._items.add(new TradeItem(COAL + 1, 10, 100));
        list.finishSale(seller, new RequestTrade[] {new RequestTrade(7, ORE, 100, 10), new RequestTrade(8, COAL + 1, 100, 10)});
        assert seller.punished && (seller.bag.total(COAL) == 100) && (buyer.bag.total(ORE) == 100);
        Race.equal(seller.bag.total(57), NOW ? 1000L : 0L);
        Race.equal(buyer.bag.total(57), NOW ? 4000L : 5000L);
    }

    /** Срывается сама передача, когда вещь уже ушла (at = 0), или сборка пакета на каждой записи по очереди. Адена не пропадает, продавцу заплачено за всё переданное. */
    static void packets() {
        for (boolean order : new boolean[] {false, true}) {
            int broken = 0, failed = 0;
            for (int at = 0; at < 12; at++) {
                Player buyer = new Player(), seller = new Player();
                stack(buyer, 57, 1, 5000);
                TradeList list = new TradeList(order ? buyer : seller);
                List<RequestTrade> rows = new ArrayList<>();
                for (int n = 0; n < 3; n++) {
                    stack(seller, ORE + n, 7 + n, 100);
                    rows.add(new RequestTrade(7 + n, ORE + n, 100, 10));
                    list._items.add(new TradeItem(ORE + n, 10, 100));
                }
                InventoryUpdate.failAt = at;
                if (at == 0) {seller.bag.onMoved = () -> {throw new IllegalStateException("передача");};}
                try {
                    if (order) {list.finishSale(seller, rows.toArray(new RequestTrade[0]));}
                    else {list.finishPurchase(buyer, new LinkedHashSet<>(rows), 3000);}
                } catch (IllegalStateException e) {failed++;}
                InventoryUpdate.failAt = 0;
                long got = buyer.bag.total(ORE) + buyer.bag.total(ORE + 1) + buyer.bag.total(ORE + 2);
                if ((seller.bag.total(57) != got * 10) || (buyer.bag.total(57) != 5000 - (got * 10))) {broken++;}
            }
            assert failed >= 6 : failed;
            assert NOW ? broken == 0 : broken > 0 : broken;
        }
    }

    /** Кошелёк покупателя пуст в миг, когда читают его стопку, а адена приходит следом из другого потока. */
    static void purses() {
        for (boolean order : new boolean[] {false, true}) {
            Player buyer = new Player(), seller = new Player();
            stack(seller, ORE, 7, 100);
            RequestTrade row = new RequestTrade(7, ORE, 100, 10);
            TradeList list = new TradeList(order ? buyer : seller);
            list._items.add(new TradeItem(ORE, 10, 100));
            Runnable come = () -> Race.join(Race.start(() -> buyer.bag.addAdena(ItemProcessType.PICKUP, 1000, buyer, null)));
            if (order) {
                Item cash = stack(buyer, 57, 1, 1000);
                seller.onCheck = () -> {
                    Race.join(Race.start(() -> buyer.bag.destroyItem(ItemProcessType.FEE, cash, 1000, buyer, null)));
                    if (NOW) {buyer.bag.onAdena = come;} else {come.run();}
                };
            } else if (NOW) {buyer.bag.onAdena = come;}
            else {come.run();} // Mobius читал стопку после оплаты: потраченная до конца исчезала и без чужого потока.
            boolean fell = false;
            try {
                if (order) {assert list.finishSale(seller, new RequestTrade[] {row});}
                else {Race.equal(list.finishPurchase(buyer, Set.of(row), 1000), 0);}
            } catch (NullPointerException e) {fell = true;}
            Race.equal(buyer.bag.total(57), 0L);
            Race.equal(fell, !NOW && !order);
            Race.equal(buyer.bag.total(ORE), fell ? 0L : 100L);
            Race.equal(seller.bag.total(57), fell ? 0L : 1000L);
        }
    }

    /** Предел адены у продавца. Mobius срезал выручку, покупатель платил полностью. */
    static void limit() {
        for (boolean order : new boolean[] {false, true}) {
            for (long over = 0; over < 2; over++) {
                Player buyer = new Player(), seller = new Player();
                stack(buyer, 57, 1, 5000);
                long purse = Item.MAX_ADENA - 1000 + over;
                stack(seller, 57, 2, purse);
                stack(seller, ORE, 7, 100);
                RequestTrade row = new RequestTrade(7, ORE, 100, 10);
                TradeList list = new TradeList(order ? buyer : seller);
                list._items.add(new TradeItem(ORE, 10, 100));
                if (order) {list.finishSale(seller, new RequestTrade[] {row});} else {list.buy(buyer, Set.of(row), 1000);}
                boolean sold = !NOW || (over == 0);
                Race.equal(buyer.bag.total(ORE), sold ? 100L : 0L);
                Race.equal(buyer.getAdena(), sold ? 4000L : 5000L);
                Race.equal(seller.getAdena() - purse, sold ? 1000L - over : 0L);
                assert !list.locked;
            }
        }
    }

    /** Сумку продавца закрыл расчёт, который ждёт монитор этой же вещи. Сделка не ждёт в ответ: отказ, плата вернулась. */
    static void busyBag() {
        if (!NOW) {return;}
        for (boolean order : new boolean[] {false, true}) {
            Player buyer = new Player(), seller = new Player();
            stack(buyer, 57, 1, 1000);
            Item ore = stack(seller, ORE, 7, 100);
            List<Thread> threads = new ArrayList<>();
            seller.bag.onTransfer = () -> threads.add(Race.start(() -> {
                seller.bag.lock.writeLock().lock();
                try {synchronized (ore) {assert ore.getCount() == 100;}} finally {seller.bag.lock.writeLock().unlock();}
            }));
            RequestTrade row = new RequestTrade(7, ORE, 100, 10);
            TradeList list = new TradeList(order ? buyer : seller);
            list._items.add(new TradeItem(ORE, 10, 100));
            if (order) {assert !list.finishSale(seller, new RequestTrade[] {row});}
            else {
                // Начисление продавцу дождалось бы закрытой сумки. Платить не за что, поэтому сумку не трогаем.
                Race.equal(list.finishPurchase(buyer, Set.of(row), 1000), 2);
            }
            threads.forEach(Race::join);
            assert (ore.getCount() == 100) && (buyer.getAdena() == 1000) && (seller.bag.total(57) == 0) && (buyer.bag.total(ORE) == 0);
        }
    }
}
"""

STACKS = LIST + r"""
class Check {
    static final boolean NOW = /*now*/;
    static final int ORE = 1865;
    static Item stack(Player player, int id, int objectId, long count) {return player.bag.put(new Item(id, objectId, count, true, 20));}

    /** Чужое изменение вклинивается между чтением и записью количества. */
    static long between(int id, Runnable[] works, Player player, Item item) {
        List<Thread> threads = new ArrayList<>();
        item.onSet = () -> threads.add(Race.start(works[1]));
        works[0].run();
        assert threads.size() == 1;
        threads.forEach(Race::join);
        return player.bag.total(id);
    }

    public static void main(String[] args) throws Exception {
        for (int id : new int[] {57, ORE}) {
            for (int first = 0; first < 6; first++) {
                Player player = new Player(), other = new Player();
                Item item = stack(player, id, 7, 100);
                stack(other, id, 8, 100);
                Runnable pick = () -> player.bag.addItem(ItemProcessType.PICKUP, id, 10, player, null);
                Runnable loot = () -> player.bag.addItem(ItemProcessType.PICKUP, new Item(id, 90, 10, true, 20), player, null);
                Runnable spend = () -> {assert player.bag.destroyItem(ItemProcessType.FEE, item, 60, player, null) != null;};
                Runnable give = () -> {assert other.bag.transferItem(ItemProcessType.TRANSFER, 8, 10, player.bag, other, null) != null;};
                Runnable[][] pairs = {{pick, spend}, {spend, pick}, {loot, spend}, {spend, give}, {give, spend}, {pick, loot}};
                long mobius = new long[] {110, 40, 110, 40, 110, 110}[first];
                Race.equal(between(id, pairs[first], player, item), NOW ? (first == 5 ? 120L : 50L) : mobius);
            }
            last(id);
        }
        grown();
        moved();
        wallet();
        purse();
        pointer();
        arrows();
        frozen();
        if (NOW) {crowd();}
    }

    /** Стопку списывают целиком, она уже выходит из сумки, и в этот миг приходит ещё 10. */
    static void last(int id) {
        for (int way = 0; way < 4; way++) {
            Player player = new Player(), other = new Player();
            Item item = stack(player, id, 7, 100);
            stack(other, id, 8, 50);
            Runnable add = way < 3
                ? () -> player.bag.addItem(ItemProcessType.PICKUP, id, 10, player, null)
                : () -> other.bag.transferItem(ItemProcessType.TRANSFER, 8, 10, player.bag, other, null);
            // Пополнение не ждёт монитора, который держит списание: чужой поток доходит до конца прямо здесь.
            Runnable late = () -> Race.join(Race.start(add));
            if (way == 1) {item.onSpend = late;} else {item.onRemove = late;}
            if (!NOW && (way == 1)) {continue;}
            if (way == 2) {
                assert player.bag.transferItem(ItemProcessType.TRANSFER, 7, 100, other.bag, player, null) != null;
                Race.equal(other.bag.total(id), 150L);
            } else {
                assert player.bag.destroyItem(ItemProcessType.FEE, item, 100, player, null) != null;
            }
            Race.equal(player.bag.total(id), NOW ? 10L : 0L);
            // Кошелёк видит новую стопку.
            if (NOW && (id == 57)) {Race.equal(player.getAdena(), 10L);}
        }
    }

    /** Списание нашло стопку в сумке, но её успели выбросить и поднял другой. Его стопка цела. */
    static void moved() {
        for (long count : new long[] {10, 100}) {
            Player player = new Player(), other = new Player();
            Item item = stack(player, ORE, 7, 100);
            assert player.bag.dropItem(ItemProcessType.NONE, item, player, null) == item;
            other.bag.addItem(ItemProcessType.PICKUP, item, other, null);
            boolean took = player.bag.destroyItem(ItemProcessType.FEE, item, count, player, null) != null;
            Race.equal(took, !NOW && (count == 10));
            Race.equal(other.bag.total(ORE), took ? 90L : 100L);
        }
    }

    /** Стопку адены тратят целиком посреди чужой передачи или выброса: поле с ней обнуляется между чтениями. */
    static void wallet() {
        for (int id : new int[] {57, 5575}) {
            for (int way = 0; way < 3; way++) {
                Player player = new Player(), other = new Player();
                Item ore = stack(player, ORE, 7, 100), purse = stack(player, id, 8, 50);
                purse.onCount = () -> Race.join(Race.start(() -> player.bag.destroyItem(ItemProcessType.FEE, purse, 50, player, null)));
                boolean fell = false;
                try {
                    if (way == 0) {player.bag.transferItem(ItemProcessType.TRANSFER, 7, 40, other.bag, player, null);}
                    if (way == 1) {player.bag.dropItem(ItemProcessType.NONE, ore, player, null);}
                    if (way == 2) {player.bag.dropItem(ItemProcessType.NONE, 7, 40, player, null);}
                } catch (NullPointerException e) {fell = true;}
                assert purse.onCount == null;
                Race.equal(fell, !NOW);
                Race.equal(player.bag.total(ORE), way == 1 ? 0L : 60L); // вещь ушла в любом случае
                assert (player.getAdena() == 0) && (player.bag.getAncientAdena() == 0);
            }
        }
    }

    /** Начисленное сразу потратили целиком. И трата всей древней адены: на ней Mobius падал и без чужого потока. */
    static void purse() {
        for (int way = 0; way < 3; way++) {
            Player player = new Player();
            int id = way == 0 ? 57 : 5575;
            Item purse = stack(player, id, 7, 50);
            Runnable spend = () -> Race.join(Race.start(() -> player.bag.destroyItem(ItemProcessType.FEE, purse, 60, player, null)));
            boolean fell = false;
            try {
                if (way == 0) {
                    purse.countReads = 2;
                    purse.onCount = spend;
                    player.addAdena(ItemProcessType.PICKUP, 10, null, true);
                } else if (way == 1) {
                    player.bag.onAncient = spend;
                    player.addAncientAdena(ItemProcessType.PICKUP, 10, null, true);
                } else {assert player.reduceAncientAdena(ItemProcessType.FEE, 50, null, true);}
            } catch (NullPointerException e) {fell = true;}
            Race.equal(fell, !NOW);
            Race.equal(player.bag.total(id), 0L);
        }
    }

    /** Первый поток завёл стопку и не успел записать её в поле. Второй потратил её целиком и завёл новую, потом первый дописал. */
    static void pointer() {
        for (int id : new int[] {57, 5575}) {
            Player player = new Player();
            player.bag.onRemember = () -> Race.join(Race.start(() -> {
                Item first = player.bag.getItemByItemId(id);
                assert player.bag.destroyItem(ItemProcessType.FEE, first, 10, player, null) != null;
                player.bag.addItem(ItemProcessType.PICKUP, id, 25, player, null);
            }));
            player.bag.addItem(ItemProcessType.PICKUP, id, 10, player, null);
            Race.equal(player.bag.total(id), 25L);
            Race.equal(id == 57 ? player.getAdena() : player.bag.getAncientAdena(), NOW ? 25L : 0L);
            // Поле пусто, стопка жива: так выглядит запоздалое обнуление.
            player.bag._adena = player.bag._ancientAdena = null;
            Item found = id == 57 ? player.bag.getAdenaInstance() : player.bag.getAncientAdenaInstance();
            assert NOW ? found == player.bag.getItemByItemId(id) : found == null;
        }
    }

    /** Выстрел прочёл стрелы в руке, а их успели выбросить и поднял другой. Или их осталась одна. */
    static void arrows() {
        for (int way = 0; way < 3; way++) {
            Player player = new Player(), other = new Player();
            Item arrows = stack(player, ORE, 7, 2);
            player.bag.worn = arrows;
            if (way == 1) {
                arrows.onCount = () -> Race.join(Race.start(() -> {
                    player.bag.dropItem(ItemProcessType.NONE, arrows, player, null);
                    other.bag.addItem(ItemProcessType.PICKUP, arrows, other, null);
                }));
            }
            if (way == 2) {arrows.onCount = () -> Race.join(Race.start(() -> player.bag.destroyItem(ItemProcessType.FEE, arrows, 1, player, null)));}
            player.reduceArrowCount(false);
            if (way == 1) {Race.equal(other.bag.total(ORE), NOW ? 2L : 1L);}
            else {Race.equal(player.bag.total(ORE), NOW || (way == 0) ? 1L : 0L);}
        }
    }

    /** Сумка ждёт перезагрузки и ничего не принимает. Выдача добычи на ней не обрывается. */
    static void frozen() {
        if (NOW) {
            Player player = new Player();
            PhantomStoreSafety.freeze(player);
            player.give(ItemProcessType.PICKUP, new Item(ORE, 9, 5, true, 20), null);
            assert player.give(ItemProcessType.PICKUP, ORE, 5, -1, null) == null;
            assert player.give(ItemProcessType.PICKUP, ORE, 5, 3, null) == null;
            Race.equal(player.bag.total(ORE), 0L);
        } else {
            for (int way = 0; way < 2; way++) {
                Player player = new Player();
                PhantomStoreSafety.freeze(player);
                boolean fell = false;
                try {if (way == 0) {player.give(ItemProcessType.PICKUP, new Item(ORE, 9, 5, true, 20), null);} else {player.give(ItemProcessType.PICKUP, ORE, 5, -1, null);}}
                catch (NullPointerException e) {fell = true;}
                assert fell;
            }
        }
        Player healthy = new Player();
        Race.equal(healthy.give(ItemProcessType.PICKUP, ORE, 5, -1, null).getCount(), 5L);
    }

    /** Передают всю стопку, а она выросла после подсчёта: уходит ровно запрошенное. */
    static void grown() {
        if (!NOW) {return;}
        Player player = new Player(), other = new Player();
        Item item = stack(player, ORE, 7, 100);
        item.onSpend = () -> Race.join(Race.start(() -> player.bag.addItem(ItemProcessType.PICKUP, ORE, 10, player, null)));
        assert player.bag.transferItem(ItemProcessType.TRANSFER, 7, 100, other.bag, player, null) != null;
        Race.equal(player.bag.total(ORE), 10L);
        Race.equal(other.bag.total(ORE), 100L);
    }

    /** Встречные передачи, подбор и списания разом: ни взаимной блокировки, ни потерянной штуки. Исход случаен, сумма — нет. */
    static void crowd() throws Exception {
        Player a = new Player(), b = new Player();
        stack(a, ORE, 7, 1000);
        stack(b, ORE, 8, 1000);
        AtomicLong expected = new AtomicLong(2000);
        List<Thread> threads = new ArrayList<>();
        for (int n = 0; n < 6; n++) {
            Player from = (n & 1) == 0 ? a : b, to = from == a ? b : a;
            int role = n / 2;
            Thread thread = new Thread(() -> {
                for (int i = 1; i <= 20000; i++) {
                    Item item = from.bag.getItemByItemId(ORE);
                    long count = 1 + (i * 7919L % 40);
                    if (role == 0) {
                        if (item != null) {from.bag.transferItem(ItemProcessType.TRANSFER, item.getObjectId(), i % 5 == 0 ? Long.MAX_VALUE : count, to.bag, from, null);}
                    } else if (role == 1) {
                        from.bag.addItem(ItemProcessType.PICKUP, ORE, count, from, null);
                        expected.addAndGet(count);
                    } else if ((item != null) && (from.bag.destroyItem(ItemProcessType.FEE, item, i % 5 == 0 ? (count = Math.max(1, item.getCount())) : count, from, null) != null)) {
                        expected.addAndGet(-count);
                    }
                }
            });
            thread.setDaemon(true);
            threads.add(thread);
        }
        threads.forEach(Thread::start);
        threads.forEach(Race::join);
        Race.equal(a.bag.total(ORE) + b.bag.total(ORE), expected.get());
    }
}
"""


LEDGER = r"""
class Check {
    static final boolean NOW = /*now*/;
    static final int ORE = 1865, COAL = 1870, GEM = 2130;
    static Item stack(Player player, int id, int objectId, long count) {return player.bag.put(new Item(id, objectId, count, true, 20));}

    /** Пополнение после каждого чтения количества по очереди. В базе и в сумке остаётся то, что не продано. */
    static void sell(boolean batch) {
        int lost = 0, sold = 0;
        for (int reads = 1; reads <= 5; reads++) {
            Player player = new Player();
            stack(player, 57, 1, 170);
            Item ore = stack(player, ORE, 7, 100), coal = stack(player, COAL, 8, 5);
            Db.fresh(player);
            List<Thread> threads = new ArrayList<>();
            ore.countReads = reads;
            ore.onCount = () -> threads.add(Race.start(() -> player.bag.addItem(ItemProcessType.PICKUP, ORE, 10, player, null)));
            boolean paid = batch
                ? PhantomTownLedger.sellAll(player, List.of(ore, coal), new long[] {100, 5}, 1000)
                : PhantomTownLedger.sell(player, ore, 1000) > 0;
            ore.onCount = null;
            threads.forEach(Race::join);
            long came = threads.isEmpty() ? 0 : 10, left = player.bag.total(ORE);
            assert !PhantomStoreSafety.frozen(player);
            Race.equal(player.getAdena(), paid ? 1170L : 170L);
            Race.equal(player.bag.total(COAL), paid && batch ? 0L : 5L);
            if (left != came + (paid ? 0 : 100)) {lost++;}
            else {
                if (paid) {sold++;}
                Db.save(player);
                Race.equal(Db.total(ORE), left);
            }
        }
        assert NOW ? (lost == 0) && (sold > 0) : lost > 0 : lost + " " + sold;
    }

    /** Покупка первой такой вещи, и в этот миг такая же приходит из другого потока. */
    static void buy() {
        for (int way = 0; way < 3; way++) {
            Player player = new Player();
            stack(player, 57, 1, 170);
            if (way == 1) {stack(player, GEM, 7, 13);}
            Db.fresh(player);
            if (way == 2) {
                PhantomStoreSafety.onGuard = () -> {
                    Race.join(Race.start(() -> player.bag.addItem(ItemProcessType.PICKUP, GEM, 10, player, null)));
                    Db.save(player);
                };
            }
            Item got = PhantomTownLedger.buy(player, new Npc(), GEM, 7, 70);
            if (way < 2) {
                Race.equal(got.getCount(), way == 0 ? 7L : 20L);
                Race.equal(Db.total(GEM), got.getCount());
                Race.equal(Db.total(57), 100L);
                continue;
            }
            // Прежний код: адена в базе списана, купленного нет, пешка ждёт перезагрузки.
            assert got == null;
            Race.equal(Db.total(GEM), 10L);
            Race.equal(Db.total(57), NOW ? 170L : 100L);
            Race.equal(PhantomStoreSafety.frozen(player), !NOW);
            if (NOW) {
                assert (player.getAdena() == 170) && (player.bag.total(GEM) == 10);
                assert (PhantomTownLedger.buy(player, new Npc(), GEM, 7, 70).getCount() == 17) && (Db.total(GEM) == 17) && (Db.total(57) == 100);
            }
        }
    }

    /** Стопок адены две, и кошелёк смотрит не на ту, которую спишут. */
    static void second() {
        Player player = new Player();
        stack(player, 57, 1, 170);
        stack(player, 57, 2, 170);
        Item first = player.bag.getItemByItemId(57), other = player.bag._items.stream().filter(x -> x != first).findFirst().orElseThrow();
        other.setCount(50);
        player.bag._adena = other;
        Db.fresh(player);
        boolean bought = PhantomTownLedger.buy(player, new Npc(), GEM, 7, 70) != null;
        Race.equal(PhantomStoreSafety.frozen(player), !NOW);
        if (NOW) {assert bought && (Db.total(57) == 150) && (player.bag.total(57) == 150) && (player.bag.total(GEM) == 7);}
    }

    public static void main(String[] args) {
        Logger.getLogger("PhantomTownLedger").setLevel(Level.OFF);
        Item.onStore = item -> {if (item.getCount() == 0) {Db.rows.remove(item.getObjectId());}};
        sell(false);
        sell(true);
        buy();
        second();
    }
}
/** Таблица items: номер вещи — владелец, вид и количество. Изменения видны после COMMIT. */
class Db {
    record Row(int owner, int id, long count) {}
    static Map<Integer, Row> rows = new HashMap<>();
    static void fresh(Player player) {rows.clear(); save(player);}
    static void save(Player player) {
        rows.values().removeIf(x -> x.owner == player.id);
        for (Item item : player.bag._items) {rows.put(item.getObjectId(), new Row(player.id, item.getId(), item.getCount()));}
    }
    static long total(int id) {return rows.values().stream().filter(x -> x.id == id).mapToLong(Row::count).sum();}
    static long total(Player player, int id) {return rows.values().stream().filter(x -> (x.owner == player.id) && (x.id == id)).mapToLong(Row::count).sum();}
    interface Call {Object run(String name, Object[] args) throws SQLException;}
    static <T> T proxy(Class<T> type, Call call) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (o, m, a) -> call.run(m.getName(), a)));
    }
    static Connection open() {
        Map<Integer, Row> work = new HashMap<>(rows);
        return proxy(Connection.class, (name, args) -> {
            if (name.equals("commit")) {rows = new HashMap<>(work);}
            return name.equals("prepareStatement") ? prepare((String) args[0], work) : null;
        });
    }
    static PreparedStatement prepare(String sql, Map<Integer, Row> work) {
        Map<Integer, Object> v = new HashMap<>();
        return proxy(PreparedStatement.class, (name, args) -> {
            if (name.startsWith("set") && (args.length == 2)) {v.put((int) args[0], args[1]);}
            if (name.equals("executeQuery")) {
                Row row = work.get((int) v.get(1));
                return proxy(ResultSet.class, (get, key) -> switch (get) {
                    case "next" -> row != null;
                    case "getInt" -> key[0].equals("object_id") ? (int) v.get(1) : row.id;
                    case "getLong" -> row.count;
                    default -> null;
                });
            }
            if (!name.equals("executeUpdate") || sql.startsWith("DELETE FROM item_")) {return name.equals("executeUpdate") ? 0 : null;}
            if (sql.startsWith("INSERT INTO items ")) {
                work.put((int) v.get(2), new Row((int) v.get(1), (int) v.get(3), (long) v.get(4)));
                return 1;
            }
            boolean delete = sql.startsWith("DELETE FROM items ");
            assert delete || sql.startsWith("UPDATE items SET count=?") : sql;
            int i = delete ? 2 : 3;
            Row row = work.get((int) v.get(i));
            if ((row == null) || (row.owner != (int) v.get(i - 1)) || (row.id != (int) v.get(i + 1)) || (row.count != (long) v.get(i + 2))) {return 0;}
            if (delete) {work.remove((int) v.get(i));} else {work.put((int) v.get(i), new Row(row.owner, row.id, (long) v.get(1)));}
            return 1;
        });
    }
}
class DatabaseFactory {static Connection getConnection() {return Db.open();}}
class DatabaseFactoryWait implements AutoCloseable {DatabaseFactoryWait() {} DatabaseFactoryWait(boolean fresh) {} public void close() {}}
class PhantomSaveTogether {static void items(Player player) {Db.save(player);}}
class PhantomTownSchema {static boolean enabled() {return true;}}
class PhantomTownStop {static boolean needsReload(Player player) {return PhantomStoreSafety.frozen(player);}}
class PhantomCompat {
    static boolean reduceAdena(Player player, ItemProcessType process, long count, Object reference, boolean message) {return player.reduceAdena(process, count, (WorldObject) null, message);}
    static Item addItem(Player player, ItemProcessType process, int id, long count, Object reference) {return player.bag.addItem(process, id, count, player, reference);}
}
class World {static void addObject(Item item) {}}
class PhantomManager {
    static PhantomManager getInstance() {return new PhantomManager();}
    boolean isPhantom(Player player) {return player.phantom;}
}
class PhantomSpeech {static boolean en() {return false;}}
class IdManager {
    static IdManager getInstance() {return new IdManager();}
    int getNextId() {return ItemManager.IDS.incrementAndGet();}
    void releaseId(int id) {}
}
"""


PROTECTED = r"""
class Check {
    static final boolean NOW = /*now*/;
    static final int ORE = 1865;
    static Item stack(Player player, int id, int objectId, long count) {return player.bag.put(new Item(id, objectId, count, true, 20));}

    /** 0 — исправен, 1 — поле пусто, 2 — в поле потраченная стопка, 3 — стопок две и поле смотрит на вторую, 4 — адены нет совсем. */
    static void purse(Player player, int kind, int objectId) {
        if (kind == 4) {return;}
        stack(player, 57, objectId, 600);
        if (kind == 1) {player.bag._adena = null;}
        if (kind == 2) {player.bag._adena = new Item(57, objectId + 1, 0, true, 0);}
        if (kind == 3) {
            stack(player, 57, objectId + 1, 600);
            Item first = player.bag.getItemByItemId(57);
            player.bag._adena = player.bag._items.stream().filter(x -> (x.getId() == 57) && (x != first)).findFirst().orElseThrow();
        }
    }

    public static void main(String[] args) {
        Logger.getLogger("PhantomTownLedger").setLevel(Level.OFF);
        PlayerInventory.claim = PhantomPrivateStore::claim;
        int broken = 0, refused = 0;
        for (int mask = 0; mask < 80; mask++) {
            boolean order = (mask & 1) != 0;
            long unit = (mask & 2) != 0 ? 6 : 3;                    // вся первая стопка адены или половина
            int paying = mask / 4 % 4, earning = mask / 16;
            Player buyer = new Player(), seller = new Player();
            buyer.phantom = true;
            for (Player player : List.of(buyer, seller)) {player.onSave = () -> Db.save(player);}
            purse(buyer, paying, 1);
            purse(seller, earning, 3);
            stack(seller, ORE, 7, 150);
            Db.rows.clear();
            Db.save(buyer);
            Db.save(seller);
            long adena = buyer.bag.total(57) + seller.bag.total(57);
            RequestTrade row = new RequestTrade(7, ORE, 100, unit);
            TradeList list = new TradeList(order ? buyer : seller);
            list._items.add(new TradeItem(ORE, unit, 100, 7));
            boolean ok;
            synchronized (list) {
                ok = order
                    ? PhantomPrivateStore.settle(list, seller, List.of(row), true, -1, () -> list.finishSale(seller, new RequestTrade[] {row}))
                    : PhantomPrivateStore.settle(list, buyer, List.of(row), false, unit * 100, () -> list.finishPurchase(buyer, Set.of(row), unit * 100) == 0);
            }
            if (PhantomStoreSafety.frozen(buyer) || PhantomStoreSafety.frozen(seller)) {broken++; assert !NOW : mask; continue;}
            // Сделка либо прошла целиком, либо не началась, и сумки сходятся с базой.
            if (!ok) {refused++;}
            Race.equal(buyer.bag.total(ORE), ok ? 100L : 0L);
            Race.equal(buyer.bag.total(57) + seller.bag.total(57), adena);
            Race.equal(seller.bag.total(57), (earning == 4 ? 0 : earning == 3 ? 1200 : 600) + (ok ? unit * 100 : 0));
            for (Player player : List.of(buyer, seller)) {
                for (int id : new int[] {57, ORE}) {Race.equal(player.bag.total(id), Db.total(player, id));}
            }
        }
        assert NOW ? refused == 0 : broken > 0 : broken + " " + refused;
    }
}
"""


EXCHANGE_CHECK = r"""
class TradeList {
    static final long MAX_ADENA = Item.MAX_ADENA;
    static final Logger LOGGER = Logger.getLogger("TradeList");
    final Player _owner, _partner;
    final List<TradeItem> _items = new ArrayList<>();
    TradeList(Player owner, Player partner) {_owner = owner; _partner = partner; owner.partner = partner;}
    Player getOwner() {return _owner;}
/*exchange*/
}
class Check {
    static final boolean NOW = /*now*/;
    static final int ORE = 1865, COAL = 1870, SWORD = 2500;
    static final List<String> warned = new ArrayList<>();

    static class Sides {
        final Player a = new Player(), b = new Player();
        final TradeList mine = new TradeList(a, b), his = new TradeList(b, a);
        Item give(TradeList list, int id, int objectId, long stock, long count) {
            Item item = new Item(id, objectId, stock, id != SWORD, 20);
            list._owner.bag.put(item);
            list._items.add(new TradeItem(id, 0, count, objectId));
            return item;
        }
        /** Подтвердил последним a: первыми уходят вещи b. */
        void run() {
            try {mine.doExchange(his);} catch (IllegalStateException e) {assert !NOW;}
        }
        void has(Player player, int id, long count) {Race.equal(player.bag.total(id), count);}
        void ended(boolean ok) {
            if (NOW) {assert (a.traded == ok) && (b.traded == ok);}
        }
    }

    static void steal(Player player, Item item, long count) {
        Race.join(Race.start(() -> {assert player.bag.destroyItem(ItemProcessType.FEE, item, count, player, null) != null;}));
    }

    public static void main(String[] args) {
        Logger.getLogger("TradeList").setUseParentHandlers(false);
        Logger.getLogger("TradeList").addHandler(new Handler() {
            public void publish(LogRecord record) {warned.add(record.getMessage());}
            public void flush() {}
            public void close() {}
        });
        ItemTemplate.SINGLE.add(SWORD);
        plain();
        for (int left : new int[] {40, 0}) {short_(left);}
        blocked();
        middle();
        spent();
        packets();
        limit();
        empty();
    }

    /** Без чужого потока: вещи и адена меняются местами, стопки вливаются в имеющиеся. */
    static void plain() {
        Sides s = new Sides();
        s.give(s.mine, ORE, 7, 100, 60);
        s.give(s.mine, SWORD, 8, 1, 1);
        s.give(s.his, 57, 9, 1000, 1000);
        s.give(s.his, COAL, 10, 50, 50);
        s.a.bag.put(new Item(COAL, 11, 5, true, 20));
        s.run();
        s.ended(true);
        s.has(s.a, ORE, 40); s.has(s.b, ORE, 60);
        s.has(s.a, SWORD, 0); s.has(s.b, SWORD, 1);
        s.has(s.a, 57, 1000); s.has(s.b, 57, 0);
        s.has(s.a, COAL, 55); s.has(s.b, COAL, 0);
        Race.equal(s.a.getAdena(), 1000L);
        assert warned.isEmpty();
    }

    /** Стопку первой стороны уменьшили, когда вещи второй уже ушли. Mobius отдавал остаток или ничего, а плату забирал всю. */
    static void short_(int left) {
        Sides s = new Sides();
        Item ore = s.give(s.mine, ORE, 7, 100, 100);
        s.give(s.his, 57, 9, 1000, 1000);
        s.give(s.his, SWORD, 10, 1, 1);
        s.b.bag.onMoved = () -> steal(s.a, ore, 100 - left);
        s.run();
        s.ended(false);
        s.has(s.b, 57, NOW ? 1000 : 0); s.has(s.a, 57, NOW ? 0 : 1000);
        s.has(s.b, SWORD, NOW ? 1 : 0); s.has(s.a, SWORD, NOW ? 0 : 1);
        s.has(s.a, ORE, NOW ? left : 0); s.has(s.b, ORE, NOW ? 0 : left);
        Race.equal(s.b.getAdena(), NOW ? 1000L : 0L);
        assert warned.isEmpty();
    }

    /** Списание пришло уже под передачу: ждёт монитора, обмен проходит целиком. */
    static void blocked() {
        if (!NOW) {return;}
        Sides s = new Sides();
        Item ore = s.give(s.mine, ORE, 7, 100, 100);
        s.give(s.his, 57, 9, 1000, 1000);
        List<Thread> threads = new ArrayList<>();
        s.a.bag.onTransfer = () -> threads.add(Race.start(() -> {
            assert s.a.bag.destroyItem(ItemProcessType.FEE, ore, 60, s.a, null) == null;
        }));
        s.run();
        threads.forEach(Race::join);
        s.ended(true);
        s.has(s.b, ORE, 100); s.has(s.a, 57, 1000);
    }

    /** Срыв на третьей вещи: две прошлые возвращаются, в том числе из стопки, в которую влились. */
    static void middle() {
        Sides s = new Sides();
        s.give(s.mine, ORE, 7, 100, 30);
        s.give(s.mine, SWORD, 8, 1, 1);
        Item coal = s.give(s.mine, COAL, 12, 50, 50);
        s.give(s.his, 57, 9, 1000, 400);
        s.b.bag.put(new Item(ORE, 11, 5, true, 20));
        s.a.bag.put(new Item(57, 13, 70, true, 20));
        s.a.bag.onMoved = () -> steal(s.a, coal, 1);
        s.run();
        s.ended(false);
        s.has(s.a, ORE, NOW ? 100 : 70); s.has(s.b, ORE, NOW ? 5 : 35);
        s.has(s.a, SWORD, NOW ? 1 : 0); s.has(s.b, SWORD, NOW ? 0 : 1);
        s.has(s.a, 57, NOW ? 70 : 470); s.has(s.b, 57, NOW ? 1000 : 600);
        s.has(s.a, COAL, NOW ? 49 : 0); s.has(s.b, COAL, NOW ? 0 : 49);
        assert warned.isEmpty();
    }

    /** Получатель успел потратить часть полученного до срыва: возвращается остаток, недостача в журнале. */
    static void spent() {
        if (!NOW) {return;}
        Sides s = new Sides();
        Item ore = s.give(s.mine, ORE, 7, 100, 100);
        s.give(s.his, 57, 9, 1000, 1000);
        s.b.bag.onMoved = () -> {
            steal(s.a, s.a.bag.getItemByItemId(57), 300);
            steal(s.a, ore, 10);
        };
        s.run();
        s.ended(false);
        s.has(s.b, 57, 700); s.has(s.a, 57, 0);
        s.has(s.a, ORE, 90); s.has(s.b, ORE, 0);
        Race.equal(warned.size(), 1);
        assert warned.get(0).contains("returned 700 of 1000 item 57") : warned;
        warned.clear();
    }

    /** Срывается сборка пакета на каждой записи по очереди, в том числе внутри самой передачи: либо обмен целиком, либо ничего. */
    static void packets() {
        int whole = 0, none = 0, half = 0;
        for (int at = 1; at <= 9; at++) {
            Sides s = new Sides();
            s.give(s.mine, ORE, 7, 100, 60);
            s.give(s.mine, SWORD, 8, 1, 1);
            s.give(s.his, 57, 9, 1000, 1000);
            InventoryUpdate.failAt = at;
            s.run();
            InventoryUpdate.failAt = 0;
            long ore = s.b.bag.total(ORE), sword = s.b.bag.total(SWORD), cash = s.a.bag.total(57);
            if ((ore == 60) && (sword == 1) && (cash == 1000)) {whole++;}
            else if ((ore == 0) && (sword == 0) && (cash == 0)) {none++;}
            else {half++;}
            Race.equal(s.a.bag.total(ORE) + ore, 100L);
            Race.equal(s.b.bag.total(57) + cash, 1000L);
        }
        assert NOW ? (half == 0) && (none == 8) && (whole == 1) : half > 0 : whole + " " + none + " " + half;
        warned.clear();
    }

    /** Адена не помещается в кошелёк получателя. Mobius срезал лишнее. */
    static void limit() {
        for (long over = 0; over < 2; over++) {
            Sides s = new Sides();
            s.a.bag.put(new Item(57, 13, Item.MAX_ADENA - 1000 + over, true, 20));
            s.give(s.mine, ORE, 7, 100, 100);
            s.give(s.his, 57, 9, 1000, 1000);
            s.run();
            boolean done = !NOW || (over == 0);
            s.ended(done);
            s.has(s.b, ORE, done ? 100 : 0);
            s.has(s.b, 57, done ? 0 : 1000);
            s.has(s.a, 57, done ? Item.MAX_ADENA : (Item.MAX_ADENA - 1000) + over);
        }
    }

    /** Пустой обмен и подарок в одну сторону проходят, как раньше. */
    static void empty() {
        Sides s = new Sides();
        s.run();
        s.ended(true);
        s = new Sides();
        s.give(s.his, SWORD, 8, 1, 1);
        s.run();
        s.ended(true);
        s.has(s.a, SWORD, 1);
    }
}
"""


if __name__ == "__main__":
    unittest.main()
