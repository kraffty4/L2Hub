"""Заказ гному. Реальные переходы и журнал, вместо сервера — инвентари и хранилище в памяти."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = next(CORE.rglob("PhantomCraft.java")).parent


def method(source, signature):
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3] + "\n"


def java_source():
    craft = (JAVA / "PhantomCraft.java").read_text(encoding="utf-8")
    parts = re.findall(r"private static final int(?:\[\])? (?:CRAFTER_CLASSES|CREATE_ITEM) = [^;]+;", craft)
    parts.extend(method(craft, sig) for sig in (
        "private static boolean isCrafter(", "private static int createItemLevel(", "static RecipeList leatherRecipe(",
    ))
    src = WORLD.replace("/* рецепт */", "\n".join(parts))
    market = (JAVA / "PhantomMarket.java").read_text(encoding="utf-8")
    src = src.replace("/* рынок */", "".join(method(market, signature) for signature in (
        "record Order(", "record Offer(", "static Player seller(", "static Order buyOrder(", "static boolean sell(",
    )))
    for name in ("PhantomCraftOrders", "PhantomCraftLedger"):
        code = (JAVA / (name + ".java")).read_text(encoding="utf-8")
        src += code[code.index("final class " + name):]
    return src


class CraftOrdersTest(unittest.TestCase):
    def test_off_by_default(self):
        settings = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        config = next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^HunterCraftOrders = (.*)$", settings, re.M), ["False"])
        self.assertIn('getBoolean("HunterCraftOrders", false)', config)

    def test_orders(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((jdk / "bin" / exe for jdk in jdks if (jdk / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "Orders.java"
            src.write_bytes(java_source().encode())
            result = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(src)], timeout=60,
                                    capture_output=True, encoding="utf-8", errors="replace")
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("OK", result.stdout)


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
        RecipeList.quantity = 6;
    }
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
    }
    public static void main(String[] args) throws Exception {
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
        assert PhantomCraftOrders.buyOrder(a) == null;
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
        assert !PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        assert PhantomCraftOrders.requestWorkshop(a,2).isEmpty();
        b.type = PrivateStoreType.NONE; tick(); totals(900,1000,6,0,30);
        b.type = PrivateStoreType.MANUFACTURE; tick(); totals(900,1100,0,1,20);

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
class PhantomHuntersConfig { static boolean HUNTER_CRAFT_ORDERS, HUNTER_BUY_STORES=true; }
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
class Item {
    long count; Item(long n){count=n;} long getCount(){return count;}
    void updateDatabase(boolean force){assert force;}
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
        bag=DatabaseFactory.items.computeIfAbsent(id,k->new HashMap<>(Map.of(57,1000L)));
        mp=DatabaseFactory.mp.getOrDefault(id,30);
    }
    long n(int id){return bag.getOrDefault(id,0L);}
    void add(int id,long delta){bag.put(id,n(id)+delta);assert n(id)>=0;}
    Player getVariables(){return this;}
    TradeList getBuyList(){return new TradeList();}
    void setPrivateStoreType(PrivateStoreType newType){type=newType;}
    String getName(){return "test";}
    void broadcastUserInfo(){}
    boolean isDetached(){return false;}
    Player getClient(){return this;}
    String getString(String key,String def){return value;}
    void set(String key,String next){value=next;}
    void saveNow(){if(!DatabaseFactory.dropWrite) DatabaseFactory.vars.put(id,value); DatabaseFactory.dropWrite=false;}
    int getObjectId(){return id;} boolean isOnline(){return true;} boolean isInOfflineMode(){return phantom;}
    Player getPlayerClass(){return this;} int getId(){return id==2 ? 56 : 1;}
    int getSkillLevel(int id){return id==172 ? skill : 0;}
    boolean isDead(){return false;} boolean isInCombat(){return false;} boolean isCastingNow(){return false;}
    boolean isTeleporting(){return false;} boolean isInOlympiadMode(){return false;}
    Object getActiveTradeList(){return null;} boolean isInsideZone(ZoneId z){return true;}
    PrivateStoreType getPrivateStoreType(){return type;} int getInstanceId(){return 0;}
    double calculateDistance3D(Player p){return far ? 151 : 150;}
    double getCurrentMp(){return mp;} void reduceCurrentMp(double d){mp-=d;DatabaseFactory.mp.put(id,mp);}
    long getAdena(){return n(57);} Player getInventory(){return this;}
    long getInventoryItemCount(int id,int level){return n(id);}
    boolean validateCapacityByItemId(int id,long count){return !full;}
    boolean validateWeightByItemId(int id,long count){return true;}
    Item destroyItemByItemId(ItemProcessType t,int id,int n,Player p,Player ref){add(id,-n);return new Item(n);}
    Item getItemByItemId(int id){return n(id)==0 ? null : new Item(n(id));}
}
class PhantomCompat {
    static RequestTrade requestTrade(int obj,int id,long n,long price){return new RequestTrade(id,n,price);}
    static boolean reduceAdena(Player p,ItemProcessType t,long n,Player ref,boolean msg){p.add(57,-n);return true;}
    static void addAdena(Player p,ItemProcessType t,long n,Player ref,boolean msg){p.add(57,n);}
    static Item addItem(Player p,ItemProcessType t,int id,int n,Player ref){p.add(id,n);return new Item(n);}
}
class DatabaseFactory {
    static final Map<Integer,String> vars = new HashMap<>();
    static final Map<Integer,Map<Integer,Long>> items = new HashMap<>();
    static final Map<Integer,Integer> mp = new HashMap<>();
    static int failItem;
    static boolean dropWrite;
    static void reset(){vars.clear();items.clear();mp.clear();failItem=0;dropWrite=false;}
    static Connection getConnection(){return new Connection();}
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
