# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Продажа торговцу NPC на High Five: другой поток уменьшает стопку, пока идёт продажа, и предел адены посреди корзины.

Код Mobius, врезки и заглушки — mobius_deals.py.

Чужое списание вклинивается в две точки: сразу после проверки количества и прямо перед изъятием. Чужой поток настоящий, но
ждём мы его по состоянию (закончил или встал на мониторе вещи), поэтому исход не зависит от скорости машины.
Код Mobius и код 1.5.5–1.5.15 обязаны заплатить лишнее, иначе проверка ничего не ловит."""
import unittest

try:
    from .mobius_deals import NPC_SALE, model, patched
    from .test_hunter_market_chat import run_java
except ImportError:
    from mobius_deals import NPC_SALE, model, patched
    from test_hunter_market_chat import run_java


def sale(name, code):
    code = code.replace("return;", "return -1;")
    return f"static long {name}(Player player, List<UniqueItemHolder> _items)\n{{\nfinal Object merchant = null;\n{code}\nreturn totalPrice;\n}}\n"


class SellRaceTest(unittest.TestCase):
    def test_pays_only_for_taken(self):
        loop = NPC_SALE.index("\t\t\tif (GeneralConfig.ALLOW_REFUND)")
        sales = sale("mobius", NPC_SALE) + sale("before", NPC_SALE[:loop] + BEFORE) + sale("now", patched(NPC_SALE, "RequestSellItem.java", 1))
        java = IMPORTS + MODEL.replace("/*sales*/", sales) + model(True)
        run_java(self, java)


IMPORTS = "import java.util.concurrent.*;\nimport java.util.concurrent.locks.*;\n"

# Врезка 1.5.5–1.5.15: не платим, только если вещь не изъята совсем.
BEFORE = """\
			if (GeneralConfig.ALLOW_REFUND)
			{
				if (player.getInventory().transferItem(ItemProcessType.TRANSFER, i.getObjectId(), i.getCount(), player.getRefund(), player, merchant) == null)
				{
					totalPrice -= price * i.getCount();
				}
			}
			else if (player.getInventory().destroyItem(ItemProcessType.SELL, i.getObjectId(), i.getCount(), player, merchant) == null)
			{
				totalPrice -= price * i.getCount();
			}
		}
"""

MODEL = r"""
class Check {
    static final long MAX_ADENA = 99900000000L;
    interface Sale {long run(Player player, List<UniqueItemHolder> items);}
    enum Where {CHECKED, TAKING}
    /** Уплачено, осталось в стопке, лежит на возврате, забрал чужой поток. */
    record Result(long paid, long left, long refund, long stolen) {}

    /*sales*/

    static Thread start(Runnable work) {return Race.start(work);}
    static void join(Thread thread) {Race.join(thread);}

    static Result race(Sale sale, long stock, long sell, long steal, Where where) {
        Player player = new Player();
        Item item = player.bag.put(new Item(1865, 7, stock, true, 20));
        AtomicLong stolen = new AtomicLong();
        List<Thread> threads = new ArrayList<>();
        Runnable thief = () -> threads.add(start(() -> {
            if (player.bag.destroyItem(ItemProcessType.NONE, item, steal, player, null) != null) {stolen.set(steal);}
        }));
        if (where == Where.CHECKED) {item.onPrice = thief;}
        if (where == Where.TAKING) {player.onRefund = thief;}
        long paid = sale.run(player, List.of(new UniqueItemHolder(1865, 7, sell)));
        assert threads.size() == (where == null ? 0 : 1);
        threads.forEach(Check::join);
        Item left = player.bag.getItemByObjectId(7);
        Item refund = player.refund.getItemByItemId(1865);
        Result result = new Result(paid, left == null ? 0 : left.getCount(), refund == null ? 0 : refund.getCount(), stolen.get());
        if (GeneralConfig.ALLOW_REFUND) {assert result.left + result.refund + result.stolen == stock : result;}
        assert !player.bag.lock.isWriteLocked() && (player.bag.lock.getReadLockCount() == 0);
        return result;
    }
    static void equal(Object got, Object want) {assert got.equals(want) : got + " != " + want;}

    public static void main(String[] args) {
        for (Sale sale : List.<Sale>of(Check::mobius, Check::before, Check::now)) {
            // Без чужого потока все три варианта ведут себя одинаково.
            equal(race(sale, 100, 100, 0, null), new Result(1000, 0, 100, 0));
            equal(race(sale, 100, 40, 0, null), new Result(400, 60, 40, 0));
            equal(race(sale, 100, 101, 0, null), new Result(0, 100, 0, 0));
        }

        // Прежний код: торговец получил 40, заплатил за 100.
        for (Where where : Where.values()) {
            equal(race(Check::before, 100, 100, 60, where), new Result(1000, 0, 40, 60));
            equal(race(Check::mobius, 100, 100, 60, where), new Result(1000, 0, 40, 60));
        }
        // Исчезла вся стопка: это закрыто с 1.5.5, в чистом Mobius — плата ни за что.
        equal(race(Check::mobius, 100, 100, 100, Where.CHECKED), new Result(1000, 0, 0, 100));
        equal(race(Check::before, 100, 100, 100, Where.CHECKED), new Result(0, 0, 0, 100));

        // Чужое списание успело первым: не хватает — строка отменена, хватает — продано ровно заявленное.
        equal(race(Check::now, 100, 100, 60, Where.CHECKED), new Result(0, 40, 0, 60));
        equal(race(Check::now, 100, 50, 60, Where.CHECKED), new Result(0, 40, 0, 60));
        equal(race(Check::now, 100, 30, 60, Where.CHECKED), new Result(300, 10, 30, 60));
        equal(race(Check::now, 100, 100, 100, Where.CHECKED), new Result(0, 0, 0, 100));
        // Остаток уже сверен: чужой поток ждёт монитора и берёт из того, что осталось.
        equal(race(Check::now, 100, 100, 60, Where.TAKING), new Result(1000, 0, 100, 0));
        equal(race(Check::now, 100, 50, 60, Where.TAKING), new Result(500, 50, 50, 0));
        equal(race(Check::now, 100, 50, 30, Where.TAKING), new Result(500, 20, 50, 30));

        basket();
        busyBag();
        limit();

        // Без возврата (AllowRefund = False) проверка и списание и так под одним монитором.
        GeneralConfig.ALLOW_REFUND = false;
        for (Sale sale : List.<Sale>of(Check::before, Check::now)) {
            equal(race(sale, 100, 40, 0, null), new Result(400, 60, 0, 0));
            equal(race(sale, 100, 100, 60, Where.CHECKED), new Result(0, 40, 0, 60));
        }
    }

    /** Сорвалась одна строка корзины: остальные проданы и оплачены. */
    static void basket() {
        for (int raced = 0; raced < 3; raced++) {
            Player player = new Player();
            List<UniqueItemHolder> items = new ArrayList<>();
            for (int n = 0; n < 3; n++) {
                Item item = player.bag.put(new Item(1865 + n, 7 + n, n == 2 ? 1 : 100, n != 2, 20));
                items.add(new UniqueItemHolder(item.getId(), item.getObjectId(), item.getCount()));
                if (n == raced) {
                    item.onPrice = () -> join(start(() -> player.bag.destroyItem(ItemProcessType.NONE, item, 1, player, null)));
                }
            }
            equal(now(player, items), raced == 2 ? 2000L : 1010L);
            for (int n = 0; n < 3; n++) {
                assert (player.refund.getItemByItemId(1865 + n) == null) == (n == raced);
            }
        }
    }

    /** Предел адены. Mobius уходил, не заплатив за изъятое, а с аденой на руках изымал всё и срезал выплату при начислении. */
    static void limit() {
        for (int n = 0; n < 3; n++) {
            Sale sale = List.<Sale>of(Check::mobius, Check::before, Check::now).get(n);
            for (long purse : new long[] {0, 500}) {
                for (long over = 0; over < 2; over++) {
                    Player player = new Player();
                    if (purse > 0) {player.bag.put(new Item(57, 6, purse, true, 0));}
                    // Две строки: первая помещается всегда, вторая — ровно до предела или на адену больше.
                    long rest = MAX_ADENA - purse - 1000;
                    player.bag.put(new Item(1865, 7, 100, true, 20));
                    player.bag.put(new Item(1866, 8, rest + over, true, 2));
                    long paid = sale.run(player, List.of(new UniqueItemHolder(1865, 7, 100), new UniqueItemHolder(1866, 8, rest + over)));
                    long taken = player.refund.total(1865) * 10 + player.refund.total(1866);
                    player.bag.addAdena(ItemProcessType.SELL, paid, player, null);
                    long gained = player.getAdena() - purse;
                    if (over == 0) {equal(List.of(taken, gained), List.of(1000 + rest, 1000 + rest)); continue;}
                    if (n == 2) {equal(List.of(taken, gained), List.of(1000L, 1000L));}
                    else if (purse == 0) {equal(List.of(taken, gained), List.of(1000L, 0L));}
                    else {equal(List.of(taken, gained), List.of(1001 + rest, 1000 + rest));}
                }
            }
        }
    }

    /** Сумка закрыта расчётом, который ждёт монитор этой же вещи. Продажа не ждёт в ответ: отказ без оплаты. */
    static void busyBag() {
        Player player = new Player();
        Item item = player.bag.put(new Item(1865, 7, 100, true, 20));
        CountDownLatch closed = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        player.onRefund = () -> threads.add(start(() -> {
            player.bag.lock.writeLock().lock();
            try {
                closed.countDown();
                synchronized (item) {assert item.getCount() == 100;}
            } finally {player.bag.lock.writeLock().unlock();}
        }));
        equal(now(player, List.of(new UniqueItemHolder(1865, 7, 100))), 0L);
        assert closed.getCount() == 0;
        threads.forEach(Check::join);
        assert (item.getCount() == 100) && player.refund._items.isEmpty();
    }
}
"""


if __name__ == "__main__":
    unittest.main()
