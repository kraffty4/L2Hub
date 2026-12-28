# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверяем корзину High Five на коде модуля до открытия транзакции."""
import unittest

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source


class PrivateStoreTest(unittest.TestCase):
    def test_basket(self):
        src = source("PrivateStore", "ct26_highfive")
        src = src[src.index("public final class PhantomPrivateStore"):]
        src = src.replace("public final class", "final class").replace("check(", "PhantomTownLedger.check(")
        src = src.replace("require(", "PhantomTownLedger.require(")
        run_java(self, "import java.sql.*;import java.util.function.BooleanSupplier;\n" + MODEL + src)


MODEL = r"""
class PhantomTownSchema {static boolean enabled(){return true;}}
class PhantomStoreSafety implements AutoCloseable {
    public void close(){}
    static PhantomStoreSafety reserve(Player a,Player b){return new PhantomStoreSafety();}
    static boolean frozen(Player p){return false;}
    static class Guard implements AutoCloseable {
        boolean hold(Player p){return true;}
        public void close(){}
    }
}
class PhantomSpeech {static boolean en(){return false;}}
class Check {
    static void test(TradeList list,Player visitor,boolean order,long amount,int calls,RequestTrade... rows){
        PhantomTownLedger.calls=0;
        synchronized(list){
            boolean ok=PhantomPrivateStore.settle(list,visitor,List.of(rows),order,amount,()->{throw new AssertionError();});
            assert !ok;
        }
        assert PhantomTownLedger.calls==calls : Arrays.toString(rows);
    }
    public static void main(String[] args) throws Exception{
        Player s=new Player(1,0),b=new Player(2,500);
        Item coal=new Item(10,1870,10,true),ring=new Item(11,847,1,false);
        s.bag.addAll(List.of(coal,ring));
        TradeList shop=new TradeList(s),order=new TradeList(b);
        shop.rows.addAll(List.of(new TradeItem(coal,5,20),new TradeItem(ring,1,200)));
        order.rows.addAll(shop.rows);
        var x=new RequestTrade(10,1870,3,20);
        var y=new RequestTrade(11,847,1,200);
        test(shop,b,false,260,1,x,y);
        ring.duration=100;test(shop,b,false,260,0,x,y);ring.duration=-1;
        test(order,s,true,-1,1,x,y);
        test(shop,b,false,280,0,x,y);
        test(shop,b,false,120,0,x,x);
        // Выкупленную строку buyLocked обнуляет и считает payment без неё: остальное продаётся, как у Mobius.
        test(shop,b,false,200,1,new RequestTrade(10,1870,0,20),y);
        test(shop,b,false,260,0,new RequestTrade(10,1870,0,20),y);
        test(shop,b,false,0,0,new RequestTrade(10,1870,0,20),new RequestTrade(11,847,0,200));
        test(order,s,true,-1,0,new RequestTrade(10,1870,0,20),y);
        test(order,s,true,-1,0,x,new RequestTrade(11,847,1,199));
        test(order,s,true,-1,0,new RequestTrade(10,1870,6,20));
        test(order,s,true,-1,0,new RequestTrade(10,1870,3,Long.MAX_VALUE));
        test(order,s,true,-1,0,new RequestTrade(10,847,1,200));
        shop.pack=true;
        test(shop,b,false,260,0,x,y);
        test(shop,b,false,300,1,new RequestTrade(10,1870,5,20),y);
        shop.pack=false;
        b.cash.n=259;test(shop,b,false,260,0,x,y);
        assert b.notice==SystemMessageId.YOU_DO_NOT_HAVE_ENOUGH_ADENA;
        b.cash.n=500;b.space=false;test(shop,b,false,260,0,x,y);
        assert b.notice==SystemMessageId.YOUR_INVENTORY_IS_FULL;
        b.space=true; b.heavy=true;test(shop,b,false,260,0,x,y);
        assert b.notice==SystemMessageId.YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT;
        b.heavy=false; b.notice=null; s.enchant=42;
        test(order,s,true,-1,0,x,y);s.enchant=Player.ID_NONE;
        // Проверка уже существующей стопки с обеих сторон, денег и целой вещи.
        Item stack=new Item(20,1870,4,true);
        b.bag.add(stack);
        PhantomTownLedger.held=List.of(coal,ring,stack,s.cash,b.cash);
        test(order,s,true,-1,1,x,y);
        PhantomTownLedger.held=List.of();
        b.bag.clear();
        b.cash.n=500;s.cash.n=900;test(shop,b,false,260,0,x,y);
        s.cash.n=0;b.space=false;test(order,s,true,-1,0,x,y);
        assert PhantomPrivateStore.claim(b,ItemProcessType.TRANSFER,1870,3)==null;
        // Начавшаяся заточка держит монитор кольца. Пока скупка ждёт его,
        // у неё нет монитора игрока и прав записи на сумку. Неудача уничтожит
        // кольцо до повторной проверки корзины и до открытия транзакции.
        b.space=true;
        var trade=new java.util.concurrent.FutureTask<Void>(()->{
            test(order,s,true,-1,0,y);
            return null;
        });
        Thread other=new Thread(trade);
        other.setDaemon(true);
        synchronized(ring){
            other.start();
            long end=System.nanoTime()+2_000_000_000L;
            while(other.getState()!=Thread.State.BLOCKED && !trade.isDone() && System.nanoTime()<end)
                Thread.sleep(1);
            assert other.getState()==Thread.State.BLOCKED;
            var info=java.lang.management.ManagementFactory.getThreadMXBean()
                .getThreadInfo(new long[]{other.threadId()},true,false)[0];
            assert info.getLockInfo().getIdentityHashCode()==System.identityHashCode(ring);
            for(var m:info.getLockedMonitors())
                assert m.getIdentityHashCode()!=System.identityHashCode(s) && m.getIdentityHashCode()!=System.identityHashCode(b);
            assert PhantomTownLedger.calls==0;
            s.bag.remove(ring);
        }
        trade.get(2,java.util.concurrent.TimeUnit.SECONDS);
    }
}
class PhantomTownLedger {
    static int calls; static List<Item> held=List.of();
    PhantomTownLedger(Player buyer,Item cash,long total){}
    interface Credit {void write(Connection c)throws SQLException;}
    boolean settle(Player p,Credit c,Runnable mirror){for(Item i:held)assert Thread.holdsLock(i);calls++;return false;}
    static void check(boolean ok){}
    static void require(boolean ok){assert ok;}
    static void change(Connection c,int owner,Item i,long a,long b){}
    Item insert(Connection c,int owner,int id,long count){return null;}
}
class PlayerInventory {
    List<Item> bag=new ArrayList<>();boolean space=true,heavy=false;Item cash;
    Item getAdenaInstance(){return cash;}
    Item getItemByObjectId(int id){return bag.stream().filter(i->i.obj==id).findFirst().orElse(null);}
    Item getItemByItemId(int id){return bag.stream().filter(i->i.id==id).findFirst().orElse(null);}
    boolean validateWeight(int w){return !heavy && w<=20;}
    boolean validateCapacity(int n){return space;}
}
enum SystemMessageId {YOU_DO_NOT_HAVE_ENOUGH_ADENA,YOU_HAVE_EXCEEDED_THE_WEIGHT_LIMIT,YOUR_INVENTORY_IS_FULL}
class Player extends PlayerInventory {
    static final int ID_NONE=-1;
    int enchant=ID_NONE;
    int getActiveEnchantItemId(){return enchant;}
    SystemMessageId notice;
    void sendPacket(SystemMessageId id){notice=id;}
    void sendMessage(String s){}
    int id;Player(int id,long n){this.id=id;cash=new Item(id+100,57,n,true);}
    int getObjectId(){return id;}boolean isOnline(){return true;}
    PlayerInventory getInventory(){return this;}long getAdena(){return cash.n;}
    Item checkItemManipulation(int obj,long count,String action){return getItemByObjectId(obj);}
}
class Item {
    int obj,id;long n;boolean stack;
    Item(int obj,int id,long n,boolean stack){this.obj=obj;this.id=id;this.n=n;this.stack=stack;}
    int getObjectId(){return obj;}int getId(){return id;}long getCount(){return n;}
    boolean isEquipped(){return false;}boolean isTradeable(){return true;}
    boolean isStackable(){return stack;}Item getTemplate(){return this;}int getWeight(){return 2;}
    int duration=-1;int getTime(){return -1;}int getDuration(){return duration;}
}
class TradeList {
    boolean pack;List<TradeItem> rows=new ArrayList<>(); Player owner;
    TradeList(Player p){owner=p;}boolean isLocked(){return false;}
    Player getOwner(){return owner;}boolean isPackaged(){return pack;}
    int getItemCount(){return rows.size();}List<TradeItem> getItems(){return rows;}
}
record TradeItem(Item getItem,long getCount,long getPrice){int getObjectId(){return getItem.getObjectId();}}
record RequestTrade(int getObjectId,int getItemId,long getCount,long getPrice){}
class Inventory {static final long MAX_ADENA=1000;}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return false;}
}
class World {static void addObject(Item item){}}
enum ItemProcessType {SELL,TRANSFER}
"""
