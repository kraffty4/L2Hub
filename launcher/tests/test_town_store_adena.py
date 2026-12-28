# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Лавка городского фейка: покупка ровно на всю адену и скупка, выручку которой тут же потратил другой поток.

PhantomStores общий для пяти хроник. Сумка и кошелёк — чистый Mobius (так у четырёх хроник) и High Five с врезками."""
import unittest

try:
    from .mobius_deals import model
    from .test_hunter_market_chat import method, run_java
except ImportError:
    from mobius_deals import model
    from test_hunter_market_chat import method, run_java


CALM = """\
			final Item adena = player.getInventory().getAdenaInstance();
			if (adena != null)%s
			{
				update.addItem(adena);
			}
"""


class TownStoreAdenaTest(unittest.TestCase):
    def check(self, now, highfive):
        code = "".join(method("Stores", name) + "\n" for name in ("public static boolean buy(", "public static boolean sell(", "private static Item sellable("))
        if not now:
            for tail in ("", " // Выручку мог уже потратить другой поток."):
                self.assertEqual(code.count(CALM % tail), 1)
                code = code.replace(CALM % tail, "\t\t\tupdate.addItem(player.getInventory().getAdenaInstance());\n")
        run_java(self, "import java.util.concurrent.*;\nimport java.util.concurrent.locks.*;\nimport java.util.logging.Logger;\n"
                 + MODEL.replace("/*now*/", str(now).lower()).replace("/*stores*/", code) + model(highfive))

    def test_all_adena(self):
        for highfive in (False, True):
            with self.subTest(highfive=highfive):
                self.check(True, highfive)

    def test_all_adena_before(self):
        for highfive in (False, True):
            with self.subTest(highfive=highfive):
                self.check(False, highfive)


MODEL = r"""
class Check {
    static final boolean NOW = /*now*/;
    static final int ORE = 1865, COAL = 1870;

    public static void main(String[] args) {
        for (long cash : new long[] {1000, 1500}) {
            Player player = new Player();
            player.bag.put(new Item(57, 1, cash, true, 0));
            PhantomStores.Store store = new PhantomStores.Store(false, 101, ORE, 50, 10, 102, COAL, 5, 100);
            boolean fell = false;
            try {assert PhantomStores.buy(player, 1, new LinkedHashSet<>(List.of(new RequestTrade(101, ORE, 50, 10), new RequestTrade(102, COAL, 5, 100))));}
            catch (NullPointerException e) {fell = true;}
            Race.equal(fell, !NOW && (cash == 1000));
            Race.equal(player.getAdena(), cash - 1000); // деньги взяты в любом случае
            Race.equal(player.bag.total(ORE), fell ? 0L : 50L);
            Race.equal(player.bag.total(COAL), fell ? 0L : 5L);
            Race.equal(store.goods.get(0).count, fell ? 50L : 0L);
            Race.equal(PhantomMarketDeals.done, fell ? List.of() : List.of("101 x50", "102 x5")); // брони покупателя сняты
            PhantomMarketDeals.done.clear();
        }
        for (boolean spent : new boolean[] {false, true}) {
            Player player = new Player();
            player.bag.put(new Item(ORE, 7, 60, true, 20));
            new PhantomStores.Store(true, 101, ORE, 50, 10);
            if (spent) {PhantomCompat.paid = () -> Race.join(Race.start(() -> player.bag.reduceAdena(ItemProcessType.FEE, 500, player, null)));}
            boolean fell = false;
            try {assert PhantomStores.sell(player, 1, new RequestTrade[] {new RequestTrade(7, ORE, 50, 10)});}
            catch (NullPointerException e) {fell = true;}
            Race.equal(fell, !NOW && spent);
            Race.equal(player.bag.total(ORE), 10L);
            Race.equal(player.getAdena(), spent ? 0L : 500L);
        }
    }
}
class PhantomStores {
    static final Logger LOGGER = Logger.getLogger("test");
    static final Object NO_ADENA = "", TOO_HEAVY = "", YOU_BOUGHT_ONE = "", YOU_BOUGHT_MANY = "", YOU_SOLD_ONE = "", YOU_SOLD_MANY = "";
    static final Map<Integer, Store> STORES = new HashMap<>();
    static class Good {
        int objectId, itemId, enchant;
        long price, count;
    }
    static class Store {
        final String name = "лавка";
        final boolean buying;
        final List<Good> goods = new ArrayList<>();
        Store(boolean buying, int... rows) {
            this.buying = buying;
            for (int i = 0; i < rows.length; i += 4) {
                Good good = new Good();
                good.objectId = rows[i]; good.itemId = rows[i + 1]; good.count = rows[i + 2]; good.price = rows[i + 3];
                goods.add(good);
            }
            STORES.put(1, this);
        }
        Good byObject(int id) {return goods.stream().filter(x -> x.objectId == id).findFirst().orElse(null);}
        Good byItem(int id) {return goods.stream().filter(x -> x.itemId == id).findFirst().orElse(null);}
        void spent(long now) {}
    }
    static Npc npc(int id) {return new Npc();}
    static boolean canTradeHere(Player player, Npc npc) {return true;}
    static void notice(Player player, Object message, String name, int itemId, long count) {}
/*stores*/
}
class PhantomCompat {
    static Runnable paid;
    static boolean reduceAdena(Player player, ItemProcessType process, long count, WorldObject reference, boolean message) {return player.reduceAdena(process, count, reference, message);}
    static Item addItem(Player player, ItemProcessType process, int id, long count, Object reference) {return player.bag.addItem(process, id, count, player, reference);}
    static void addAdena(Player player, ItemProcessType process, long count, WorldObject reference, boolean message) {
        player.addAdena(process, count, reference, message);
        Item.once(paid, () -> paid = null);
    }
}
class PhantomMarket {static double rateFactor() {return 1;}}
class PhantomMarketDeals {
    static final List<String> done = new ArrayList<>();
    static int done(Player player, int shop, int object, int item, long count, long price) {done.add(object + " x" + count); return item;}
}
class PhantomClanTrials { static PhantomClanTrials getInstance() { return new PhantomClanTrials(); } void onDeal(Player player, int itemId, long adena) {} }
class PhantomMarketMemory {
    enum Origin {PHANTOM, PLAYER}
    static void deal(Object... args) {}
}
class PhantomManager {
    static PhantomManager getInstance() {return new PhantomManager();}
    boolean isPhantom(Player player) {return false;}
}
"""


if __name__ == "__main__":
    unittest.main()
