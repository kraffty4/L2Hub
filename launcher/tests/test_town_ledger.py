# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Транзакции у NPC High Five. Настоящий код расчёта, модель JDBC с разрывом в заданной точке."""
import unittest

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source


class TownLedgerTest(unittest.TestCase):
    def test_schema(self):
        src = source("TownSchema", "ct26_highfive")
        run_java(self, "import java.util.logging.*;import java.sql.*;import java.net.SocketTimeoutException;\n" + SCHEMA
                 + src[src.index("final class PhantomTownSchema"):])

    def test_atomic(self):
        src = source("TownLedger", "ct26_highfive")
        program = "\n".join(line for line in src.splitlines()
                            if not line.startswith(("package ", "import ")))
        run_java(self, "import java.util.logging.*;import java.sql.*;\nimport java.lang.reflect.Proxy;\n" + MODEL + program)


MODEL = r"""
class PhantomTownSchema {static boolean enabled(){return true;}}
class Check {
    public static void main(String[] args) {
        // Упали между выдачей предмета и записью дорожки — адена цела и пустого билета нет.
        for(String failure : List.of("lane","reject","ok")){
            Player spectator=new Player();
            DatabaseFactory.reset(failure);
            Item t=PhantomTownLedger.buy(spectator,new Npc(),4443,1,100,123,7);
            assert (t!=null)==failure.equals("ok") : failure;
            assert spectator.cash.n==DatabaseFactory.cash && DatabaseFactory.cash==(t==null?170:70);
            assert spectator.ticket==t;
        }
        for(String fault : List.of("connect","debit","credit","stale","reject","noAck","unknown","close","ok")){
            Player p = new Player();
            DatabaseFactory.reset(fault);
            Item got = PhantomTownLedger.buy(p,new Npc(),2130,7,70);
            boolean committed = Set.of("ok","close","noAck","unknown").contains(fault);
            assert DatabaseFactory.cash == (committed ? 100 : 170) : fault;
            assert DatabaseFactory.gems == (committed ? 20 : 13) : fault;
            boolean applied = committed && !fault.equals("unknown");
            assert p.cash.n == (applied ? 100 : 170) : fault;
            assert p.gems.n == (applied ? 20 : 13) : fault;
            assert got == (applied ? p.gems : null) : fault;
            if(fault.equals("unknown")){
                DatabaseFactory.fail = "ok";
                assert PhantomTownLedger.buy(p,new Npc(),2130,7,70)==null;
                assert DatabaseFactory.attempts==1;
            }
        }
        Player p = new Player();
        DatabaseFactory.reset("ok");
        assert PhantomTownLedger.buy(p,new Npc(),2130,7,171)==null;
        assert PhantomTownLedger.buy(p,new Npc(),57,1,5)==null;
        assert PhantomTownLedger.sell(p,p.gems,Inventory.MAX_ADENA)==0;
        assert DatabaseFactory.attempts==0;
        assert PhantomTownLedger.sell(p,p.gems,20)==20;
        assert p.cash.n==190 && p.gems.n==0;
        assert DatabaseFactory.cash==190 && DatabaseFactory.gems==0;
        DatabaseFactory.reset("ok");
        p=new Player();
        p.gems.worn=true;
        assert PhantomTownLedger.buy(p,new Npc(),2130,7,70)==p.gems;
        assert p.gems.n==20 && p.cash.n==100 && DatabaseFactory.slot;
        assert PhantomTownLedger.sell(p,p.gems,20)==0;
        assert PhantomTownLedger.sell(p,p.gems,20)==0;
        // Две вещи одной сделкой: либо проданы обе, либо ни одной ни в базе, ни в сумке.
        for(String fault : List.of("connect","debit","stale","reject","noAck","unknown","close","ok")){
            p=new Player();
            DatabaseFactory.reset(fault);
            boolean sold=PhantomTownLedger.sellAll(p,List.of(p.gems,p.ore),new long[]{13,5},30);
            boolean committed=Set.of("ok","close","noAck","unknown").contains(fault);
            assert DatabaseFactory.cash==(committed?200:170) && DatabaseFactory.gems==(committed?0:13) && DatabaseFactory.ore==(committed?0:5):fault;
            boolean applied=committed && !fault.equals("unknown");
            assert sold==applied:fault;
            assert p.cash.n==(applied?200:170) && p.gems.n==(applied?0:13) && p.ore.n==(applied?0:5):fault;
        }
        // Количество изменилось после оценки, надетая вещь, адена в списке: сделки нет.
        DatabaseFactory.reset("ok");
        p=new Player();
        assert !PhantomTownLedger.sellAll(p,List.of(p.gems,p.ore),new long[]{13,6},30);
        assert !PhantomTownLedger.sellAll(p,List.of(p.gems,p.cash),new long[]{13,170},30);
        p.ore.worn=true;
        assert !PhantomTownLedger.sellAll(p,List.of(p.gems,p.ore),new long[]{13,5},30);
        assert !PhantomTownLedger.sellAll(p,List.of(),new long[0],30);
        assert DatabaseFactory.attempts==0 && DatabaseFactory.gems==13;
    }
}
class DatabaseFactory {
    static long cash,gems,balance,stock,ore,oreStock;
    static int attempts;static boolean flushed,lane;
    static String fail;
    static void reset(String f){cash=170;gems=13;ore=5;attempts=0;fail=f;flushed=false;lane=false;}
    interface Call {Object run(String name,Object[] args)throws SQLException;}
    static <T> T proxy(Class<T> cl,Call c){
        return cl.cast(Proxy.newProxyInstance(cl.getClassLoader(),new Class<?>[]{cl},
                     (o,m,a)->c.run(m.getName(),a)));
    }
    static Connection getConnection() throws SQLException {
        if(fail.equals("connect") || (fail.equals("unknown") && attempts>0))throw new SQLException();
        assert flushed;balance=cash;stock=gems;oreStock=ore;
        return proxy(Connection.class,(m,a)->{
            switch(m){
                case "prepareStatement":return prepare((String)a[0]);
                case "commit":
                    if(fail.equals("reject"))throw new SQLException();
                    cash=balance;gems=stock;ore=oreStock;
                    if(Set.of("noAck","unknown").contains(fail))throw new SQLException();
                    break;
                case "close":if(fail.equals("close"))throw new SQLException();
            }
            return null;
        });
    }
    static boolean slot;
    static PreparedStatement prepare(String sql){
        if(sql.contains("PAPERDOLL") && sql.contains("loc_data=?"))slot=true;
        Map<Integer,Long> v=new HashMap<>();
        return proxy(PreparedStatement.class,(m,a)->{
            if(m.startsWith("set") && a.length==2)v.put((int)a[0],((Number)a[1]).longValue());
            if(m.equals("executeQuery"))return proxy(ResultSet.class,(k,b)->switch(k){
                // Проверка исхода читает строку списанной вещи. Проданной целиком в базе уже нет.
                case "next"->v.get(1)!=2140L || gems>0;
                case "getInt"->sql.contains("information_schema")?4:((int)b[0]==1?42:v.get(1)==2140L?2130:57);
                case "getLong"->v.get(1)==2140L?gems:cash;
                default->null;
            });
            if(m.equals("executeUpdate")){
                if(sql.startsWith("INSERT INTO items")){
                    assert v.get(1)==42 && v.get(2)==4453 && v.get(3)==4443 && v.get(4)==1;
                    return 1;
                }
                if(sql.startsWith("UPDATE items SET enchant_level")){
                    assert v.equals(Map.of(1,123L,2,7L,3,1L,4,4453L,5,42L));
                    if(fail.equals("lane"))throw new SQLException();
                    lane=true;return 1;
                }
                if(sql.startsWith("DELETE FROM item_"))return 0;
                boolean delete=sql.startsWith("DELETE FROM items");
                int i=delete?1:2;
                assert v.get(i)==42;
                boolean money=v.get(i+2)==57;
                if(v.get(i+2)==1867){
                    if((oreStock!=v.get(i+3)) || !delete)return 0;
                    oreStock=0;return 1;
                }
                assert v.get(i+1)==v.get(i+2)+10;
                if((money?balance:stock)!=v.get(i+3) || fail.equals("stale"))return 0;
                if(money)balance=delete?0:v.get(1);else stock=delete?0:v.get(1);
                attempts+=money?1:0;
                if(fail.equals(money?"debit":"credit"))throw new SQLException();
                return 1;
            }
            return null;
        });
    }
}
class Player {
    void sendInventoryUpdate(InventoryUpdate u){}
    Item cash=new Item(57,170),gems=new Item(2130,13),ore=new Item(1867,5);
    Player getInventory(){return this;}int getObjectId(){return 42;}
    void updateDatabase(){cash.updateDatabase(true);gems.updateDatabase(true);DatabaseFactory.flushed=true;}
    Item getItemByItemId(int id){return id==57?cash:id==1867?ore:gems;}
    Item getAdenaInstance(){return cash;}
    Item getItemByObjectId(int id){return getItemByItemId(id-10);}
    Item ticket;
    Item addItem(ItemProcessType t,Item it,Player p,Object ref){assert it.id==4443 && DatabaseFactory.cash==70;return ticket=it;}
    boolean destroyItem(ItemProcessType t,Item it,Player p,boolean b){it.n=0;return true;}
    boolean destroyItem(ItemProcessType t,Item it,int n,Npc npc,boolean b){throw new AssertionError();}
    boolean destroyItem(ItemProcessType t,Item it,long n,Player p,boolean b){throw new AssertionError();}
    boolean validateCapacityByItemId(int id,long n){return true;}boolean validateWeightByItemId(int id,long n){return true;}
    void broadcastUserInfo(){}
}
class Item {
    int id;long n;Item(int i,long c){id=i;n=c;}
    int getObjectId(){return id+10;}int getId(){return id;}long getCount(){return n;}
    boolean worn;boolean isStackable(){return true;} boolean isEquipped(){return worn;}boolean isAugmented(){return false;}int getLocationSlot(){return 0;}
    boolean setAugmentation(Augmentation b){throw new AssertionError();}
    void updateDatabase(boolean force){assert force;}
    static Item restoreFromDb(int owner,ResultSet rs){assert DatabaseFactory.lane;return new Item(4443,1);}
}
class PhantomSaveTogether {static void items(Player p){p.getInventory().updateDatabase();}}
class PhantomCompat {
    static boolean reduceAdena(Player p,ItemProcessType t,long amount,Object ref,boolean b){
        assert DatabaseFactory.cash==p.cash.n-amount;
        assert DatabaseFactoryWait.own:"повтор сделки в сумке без своего срока";
        p.cash.n-=amount;return true;
    }
    static Item addItem(Player p,ItemProcessType t,int id,long amount,Object ref){
        assert DatabaseFactoryWait.own:"повтор сделки в сумке без своего срока";
        Item it=p.getItemByItemId(id);it.n+=amount;return it;
    }
}
enum ItemProcessType {BUY,SELL,FEE,REWARD,TRANSFER}
// own: срок открыт заново, а не унаследован от похода по городу, где его мог съесть поиск дороги.
class DatabaseFactoryWait implements AutoCloseable {
    static boolean own;
    final boolean was=own;
    DatabaseFactoryWait(){}
    DatabaseFactoryWait(boolean fresh){own=fresh;}
    public void close(){own=was;}
}
class PhantomStoreSafety implements AutoCloseable {
    public void close(){}
    static PhantomStoreSafety reserve(Player a,Player b){return new PhantomStoreSafety();}
    static boolean frozen(Player p){return false;}
    static class Guard implements AutoCloseable {
        boolean hold(Player p){return true;}
        public void close(){}
    }
    static void freeze(Player player){PhantomTownStop.requireReload(player);}}
class PhantomTownStop {
    static final Set<Player> blocked=new HashSet<>();
    static boolean needsReload(Player p){return blocked.contains(p);}
    static void requireReload(Player p){blocked.add(p);}
}
class Npc {}
class Inventory {static long MAX_ADENA=1000;}
class InventoryUpdate {void addNewItem(Item i){}void addModifiedItem(Item i){}}
class World {static void addObject(Item i){assert i.id==4443;}}
class Augmentation {int getAugmentationId(){return 1;}void applyBonus(Player p){}}
class IdManager {
    static IdManager getInstance(){return new IdManager();}
    int getNextId(){return 4453;}void releaseId(int id){}
}
class ItemData {
    int id;static ItemData getInstance(){return new ItemData();}ItemData getTemplate(int id){this.id=id;return this;}
    boolean isStackable(){return id!=4443;}int getDefaultEnchantLevel(){return 0;}
    int getDuration(){return -1;}int getTime(){return -1;}
}
"""


SCHEMA = r"""
class Check {
    static void reject(String name, String engine, String type, String nullable, String key, String extra) {
        try {
            PhantomTownSchema.verify(PhantomTownSchema.expected(),name,engine,type,nullable,key,extra);
            throw new AssertionError(name);
        } catch(SQLException expected) {assert expected.getMessage().contains(name);}
    }
    public static void main(String[] args) throws Exception {
        var schema = PhantomTownSchema.expected();
        assert schema.size()==20 && !PhantomTownSchema.enabled();
        PhantomTownSchema.verify(schema,"items.count","InnoDB","bigint(20) unsigned","NO","","");
        PhantomTownSchema.verify(schema,"items.object_id","InnoDB","int(11)","NO","PRI","");
        PhantomTownSchema.verify(schema,"item_variables.id","InnoDB","int(10) unsigned","NO","PRI","");
        reject("items.count","InnoDB","bigint","NO","","");
        reject("items.count","InnoDB","bigint unsigned","YES","","");
        reject("items.loc","InnoDB","varchar(12)","YES","","");
        reject("item_variables.var","InnoDB","varchar(191)","NO","","");
        reject("items.unknown","InnoDB","int","YES","","");
        reject("item_attributes.itemId","MyISAM","int","NO","PRI","");
        reject("item_elementals.elemType","InnoDB","tinyint","NO","PRI","auto_increment");
        var log = new ArrayList<String>();
        Logger.getLogger("PhantomTownSchema").addHandler(new Handler(){
            public void publish(LogRecord r){log.add(r.getMessage());}
            public void close(){} public void flush(){}
        });
        PhantomTownSchema.start();
        assert DatabaseFactory.attempts==2 && DatabaseFactory.queries==8 && DatabaseFactory.closed==2;
        assert PhantomTownSchema.enabled() && !PhantomHuntersConfig.legacy;
        assert log.getFirst().contains("timeout 1/3");
        DatabaseFactory.engine="MyISAM";
        PhantomTownSchema.start();
        assert DatabaseFactory.attempts==3 && DatabaseFactory.closed==3;
        assert !PhantomTownSchema.enabled() && PhantomHuntersConfig.legacy;
        assert log.getLast().contains("expected InnoDB") && !log.getLast().contains("timeout");
        DatabaseFactory.fail=true;
        PhantomTownSchema.start();
        assert DatabaseFactory.attempts==6 && !PhantomTownSchema.enabled();
        assert log.getLast().contains("disabled") && log.getLast().contains("timeout 3/3");
        Thread.currentThread().interrupt();
        PhantomTownSchema.start();
        assert Thread.interrupted() && DatabaseFactory.attempts==7 && log.getLast().contains("interrupted");
    }
}
class DatabaseFactory {
    static int attempts, queries, closed;
    static boolean fail;
    static String engine="InnoDB";
    static <T> T proxy(Class<T> type,java.lang.reflect.InvocationHandler handler){
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},handler));
    }
    static Connection getConnection() throws SQLException {
        attempts++;
        if(fail)throw new RuntimeException(new SQLTransientConnectionException("request timed out after 60000ms"));
        return proxy(Connection.class,(c,m,a)->switch(m.getName()){
            case "close" -> {closed++; yield null;}
            case "createStatement" -> proxy(Statement.class,(s,n,b)->switch(n.getName()){
                case "setQueryTimeout" -> {assert b[0].equals(30); yield null;}
                case "close" -> null;
                case "executeQuery" -> {
                    if(attempts==1)throw new SQLTimeoutException();
                    queries++;
                    yield rows((String)b[0]);
                }
                default -> throw new AssertionError(n);
            });
            default -> throw new AssertionError(m);
        });
    }
    static ResultSet rows(String sql){
        boolean status=sql.startsWith("SELECT ENGINE");
        assert status ? sql.contains("TABLE_SCHEMA=DATABASE() AND TABLE_NAME=") : sql.startsWith("SHOW FULL COLUMNS FROM ");
        String table=sql.substring(sql.lastIndexOf(sql.charAt(sql.length()-1),sql.length()-2)+1,sql.length()-1);
        var data=new ArrayList<Map<String,String>>();
        if(status)data.add(Map.of("1",engine));
        else PhantomTownSchema.expected().forEach((name,type)->{
            if(name.startsWith(table+"."))data.add(Map.of("Field",name.substring(table.length()+1),
                "Type",type.replace(" pk","").replace(" required",""),"Null",type.endsWith(" required")?"NO":"YES",
                "Key",type.endsWith(" pk")?"PRI":"","Extra",""));
        });
        var it=data.iterator();
        var row=new java.util.concurrent.atomic.AtomicReference<Map<String,String>>();
        return proxy(ResultSet.class,(r,m,a)->switch(m.getName()){
            case "next" -> {if(!it.hasNext())yield false; row.set(it.next()); yield true;}
            case "getString" -> row.get().get(a[0].toString());
            case "close" -> null;
            default -> throw new AssertionError(m);
        });
    }
}
class PhantomHuntersConfig {static boolean legacy;static void disableTownDeals(){legacy=true;}}
"""
