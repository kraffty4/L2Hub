# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Свитки H5. Покупка, перезапуск JVM, перепродажа и повторная встреча с живым продавцом.

Торговое решение, обе покупки, открытие лавки и тексты настоящие. Сумки, список
торговли Mobius, результат попытки заточки и доставка сообщения взяты из стендов.
Между процессами передаём только сохранённые поля игрока, без карты решений и лавки.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.test_hunter_market_chat import one_town

from tests.guest_stub import with_guests

if __package__:
    from .test_clan_recruit_result import java_command
    from .test_regular_buyers import method
    from .test_scroll_stock import PACKAGE, WORLD
else:
    from test_clan_recruit_result import java_command
    from test_regular_buyers import method
    from test_scroll_stock import PACKAGE, WORLD


def source(name):
    return (PACKAGE / f"Phantom{name}.java").read_text(encoding="utf-8")


def program():
    # Убираем прежний main и заглушки маршрута покупки. Остальные классы мира
    # (включая строгую проверку RequestTrade под монитором TradeList) общие.
    world = WORLD[WORLD.index("class PhantomHuntersConfig {"):]
    world = (world[:world.index("class PhantomHunterManager {")] + SUPPORT
             + world[world.index("class PhantomMarketMemory {"):])
    world = world.replace("class PhantomHuntersConfig {", """class PhantomHuntersConfig {
    static boolean HUNTER_REGULAR_BUYERS=true;
    static int HUNTER_STORE_MIN_MINUTES=1, HUNTER_STORE_MAX_MINUTES=5;""")
    world = world.replace("if (!scroll.isStackable()) {", """p.beforeAttempt=scroll.count;
        if (!scroll.isStackable()) {""")
    world = world.replace("class PhantomHunterOutfit {", """class PhantomWallet {
    static boolean canBuy(Player b, Player s, Item item, long price){throw new AssertionError();}
}
class PhantomHunterOutfit {
    static List<Item> storeGoods(Player p){return List.of();}
    static void equipBetterDrops(Player p){throw new AssertionError();}""")
    world = world.replace("class PhantomManager {", """class PhantomManager {
    boolean isSecret(Player p){return false;}""")
    world = world.replace("class World {", """class World {
    static Player getPlayer(int id){return seller.id==id ? seller : null;}
    static Player getFirstVisibleObject(Player p, Class<Player> c, Predicate<Player> test){return null;}""")
    world = world.replace("enum PrivateStoreType {SELL}", "enum PrivateStoreType {NONE, SELL, BUY}")
    world = world.replace("class Player {", PLAYER).replace("return PrivateStoreType.SELL;", "return type;")
    world = world.replace("class Inventory {", """class Inventory {
    long getInventoryItemCount(int id,int level){return getAllItemsByItemId(id).stream().mapToLong(Item::getCount).sum();}""")
    world = world.replace("class TradeList {", """class TradeList {
    int getItemCount(){return getItems().size();}
    void clear(){line=null; pieces.clear();}
    void setPackaged(boolean packaged){assert !packaged;}
    void setTitle(String title){}""")
    for name, heads in {
        "EnchantMarket": ("record Need(", "static List<String> townChores(", "static boolean turn(",
                          "static String defer(", "static PhantomMarket.Offer offer(", "static PhantomMarket.Offer find(", "private static long purse(",
                          "static boolean buy(", "static void leftTown(", "private static TradeItem trade(", "private static long count("),
        "HunterManager": ("static double priceFactor(", "private boolean canResell(", "private void shop(",
                          "private boolean openStore(", "static double storeFactor(", "static long storePrice("),
        "Market": ("record Offer(", "static Offer findOffer(", "static Player seller(", "static boolean buy(",
                   "static void sold(", "static double priceCeiling("),
        "Enchant": ("private enum Result", "enum Mode", "static boolean isScroll(",
                    "static List<String> chore(Player player, PhantomTemplate template)",
                    "static List<String> chore(Player player, PhantomTemplate template, Mode mode"),
    }.items():
        code = source(name)
        members = [method(code, head) for head in heads]
        members.extend(line for line in code.splitlines() if "_SCROLLS = {" in line or " MAX_PRICE_FACTOR =" in line)
        world = world.replace(f"/* Phantom{name} */", "\n".join(members))
    for name in ("ScrollStock", "EnchantMarketModel", "RegularBuyer"):
        code = source(name)
        world += "\n" + code[code.index("final class Phantom" + name):]
    return SCENARIO + world + one_town() + """
class PhantomReputeModel {enum Kind {CRAFT, TRADE}}
class PhantomRepute {
    static boolean enabled() {return false;}
    static boolean shuns(Player customer, Player worker, PhantomReputeModel.Kind kind) {return false;}
    static long asking(Player customer, Player seller, long price) {return price;}
    static void dealt(Player keeper, Player visitor, int item, long count, long price, boolean buys) {}
}
class PhantomMarketDeals {
    static long spare(int store, int object, int item, long count) {return count;}
    static boolean taken(Player shop, TradeList list, int object, int item, long count) {return false;}
}
class PhantomClanTrials { static PhantomClanTrials getInstance() { return new PhantomClanTrials(); } void onDeal(Player player, int itemId, long adena) {} }
"""


class ScrollMarketScenarioTest(unittest.TestCase):
    def test_scroll_market(self):
        java = java_command()
        if not java:
            self.skipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "ScrollScenario.java"
            path.write_bytes(with_guests(program()).encode())
            cmd = [java, "-ea", "-XX:ActiveProcessorCount=2", "-Xmx128m", "-Dfile.encoding=UTF-8", path]
            state = ""
            for phase in ("buy", "resell", "check"):
                result = subprocess.run([*cmd, phase, state], timeout=60, capture_output=True, encoding="utf-8",
                                        errors="replace")
                self.assertEqual(result.returncode, 0, f"{phase}\n{result.stdout}\n{result.stderr}")
                state = result.stdout.strip()
            self.assertEqual(state, "OK")


SCENARIO = """
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.logging.Logger;

class ScrollScenario {
    static final String KEY="L2HubScrollStock1_947";
    static long now(){return System.currentTimeMillis();}

    static Player seller(int quantity){
        Player s=new Player(false);
        s.phantom=false;
        s.type=PrivateStoreType.SELL;
        s.inv.scroll=new Item(s.id,quantity);
        s.list.line=new TradeItem(s.inv.scroll,quantity,15);
        World.seller=s;
        return s;
    }

    static void purchase(PhantomHunterManager manager, Player buyer, int expected, int price){
        Player s=World.seller;
        long cash=buyer.coins, revenue=s.coins, stock=s.inv.scroll.count;
        int calls=s.list.calls, attempts=buyer.tries;
        assert buyer.inv.scroll==null;
        var template=new PhantomTemplate(buyer.name);
        PhantomEnchantMarket.townChores(buyer,true,()->PhantomEnchant.chore(buyer,template));
        var offer=Objects.requireNonNull(PhantomMarket.findOffer(buyer));
        assert offer.enchant() && offer.itemId()==947 && offer.price()==price && offer.storeId()==s.id;
        assert buyer.coins==cash && buyer.inv.scroll==null && s.list.calls==calls;
        manager.visit(buyer,offer,now());
        assert s.list.calls==calls+1 && s.coins==revenue+expected*price && buyer.coins==cash-expected*price;
        assert s.inv.getInventoryItemCount(947,-1)==stock-expected;
        assert buyer.beforeAttempt==expected && buyer.tries==attempts+1;
        assert buyer.inv.getInventoryItemCount(947,-1)==expected-1;
        assert PhantomMarketMemory.last.equals((s.phantom?"PHANTOM ":"PLAYER ")+expected+" "+price);
        assert !PhantomEnchantMarket.NEEDS.containsKey(buyer.id);
    }

    static void save(Player p){
        System.out.print(p.id+" "+p.name+" "+p.coins+" "+p.inv.scroll.oid+" "+p.inv.scroll.count+" "+p.vars.get(KEY));
    }
    static Player restore(String state){
        assert PhantomEnchantMarket.NEEDS.isEmpty() && World.seller==null && PhantomMarketMemory.last==null;
        String[] f=state.split(" ");
        Player p=new Player(true);
        p.id=Integer.parseInt(f[0]); Player.serial=p.id;
        p.name=f[1]; p.coins=Long.parseLong(f[2]);
        p.inv.scroll=new Item(Integer.parseInt(f[3]),Long.parseLong(f[4]));
        p.vars.put(KEY,f[5]);
        assert p.list.getItemCount()==0 && p.type==PrivateStoreType.NONE;
        assert PhantomScrollStock.keeps(p,p.inv.scroll);
        return p;
    }

    static void walk(){
        var p=new Player(true);
        var t=new PhantomTemplate(p.name);
        long coins=p.coins;
        PhantomEnchant.chore(p,t,PhantomEnchant.Mode.WALK,-1);
        assert p.coins==coins && p.tries==0 && p.inv.scroll==null;
        seller(8);
        PhantomEnchantMarket.townChores(p,true,()->PhantomEnchant.chore(p,t,PhantomEnchant.Mode.WALK,-1));
        assert PhantomEnchantMarket.NEEDS.get(p.id).walked();
        World.seller=null;
        PhantomEnchantMarket.leftTown(p);
        assert p.coins==coins && p.tries==0 && p.inv.scroll==null && !PhantomEnchantMarket.NEEDS.containsKey(p.id);
    }

    static void buy(){
        Player s=seller(8), trader=new Player(true);
        var m=new PhantomHunterManager();
        purchase(m,trader,6,15);
        assert s.coins==1090 && s.inv.scroll.count==2 && s.list.line.count==2;
        assert trader.coins==910 && trader.inv.scroll.count==5 && m.wentToStore;
        assert s.messages.size()==1 && s.messages.get(0).contains("на продажу");
        assert trader.vars.get(KEY).startsWith(trader.inv.scroll.oid+":15:4:");
        save(trader);
    }

    static void resell(Player trader){
        assert trader.coins==910 && trader.inv.scroll.count==5;
        var m=new PhantomHunterManager();
        PhantomHuntersConfig.HUNTER_ENCHANT_RESALE=false;
        assert !m.canSell(trader);
        PhantomHuntersConfig.HUNTER_ENCHANT_RESALE=true;
        PhantomHuntersConfig.HUNTER_ENCHANT_STOCK=false;
        assert !m.canSell(trader);
        PhantomHuntersConfig.HUNTER_ENCHANT_STOCK=true;
        assert m.canSell(trader) && m.open(trader);
        var line=trader.list.line;
        assert trader.type==PrivateStoreType.SELL && line.item==trader.inv.scroll;
        assert line.price==19 && line.count==4 && trader.inv.scroll.count==5 && trader.coins==910;
        assert PhantomScrollStock.offer(trader,now())==null;
        World.seller=trader;
        Player next=new Player(true);
        var buyer=new PhantomHunterManager();
        purchase(buyer,next,4,19);
        assert next.coins==924 && trader.coins==986 && trader.inv.scroll.count==1 && next.inv.scroll.count==3;
        assert trader.list.line==null && trader.type==PrivateStoreType.NONE && trader.messages.isEmpty();
        assert !buyer.wentToStore && PhantomScrollStock.offer(next,now())==null;
        assert trader.vars.get(KEY).startsWith(trader.inv.scroll.oid+":15:0:");
        save(trader);
    }

    static void controls(boolean stock,boolean resale,int count){
        PhantomHuntersConfig.HUNTER_ENCHANT_STOCK=stock;
        PhantomHuntersConfig.HUNTER_ENCHANT_RESALE=resale;
        PhantomHuntersConfig.HUNTER_REGULAR_BUYERS=false;
        Player s=seller(8), p=new Player(true);
        var m=new PhantomHunterManager();
        purchase(m,p,count,15);
        assert s.messages.isEmpty() && m.h.regularBuyer==null;
        assert m.wentToStore==(stock && resale);
        assert (PhantomScrollStock.offer(p,now())!=null)==(stock && resale);
    }

    static void regular(){
        PhantomHuntersConfig.HUNTER_REGULAR_BUYERS=true;
        Player s=seller(18), p=new Player(true);
        var m=new PhantomHunterManager();
        long t=now();
        for(int delta:new int[]{0,179999,180000}){
            System.time=t+delta;
            purchase(m,p,6,15);
            if(delta==180000) break;
            assert s.messages.size()==1 && s.messages.get(0).contains("на продажу");
            // До следующей встречи израсходовал оставшиеся пять без новой покупки.
            for(int i=0;i<2;i++) PhantomEnchant.chore(p,new PhantomTemplate(p.name),PhantomEnchant.Mode.OWNED,-1);
            assert p.inv.scroll==null;
        }
        assert s.messages.size()==2 && s.messages.get(1).contains("снова к тебе за свитками");
        assert s.list.calls==3 && s.coins==1270 && p.coins==730 && p.tries==13;
        assert s.inv.scroll==null && p.inv.scroll.count==5;
        // Неуспешная покупка после изменения цены: ни сообщения, ни оплаты.
        s=seller(8); p=new Player(true);
        assert PhantomEnchantMarket.defer(p,947,100,200,false)!=null;
        var stale=PhantomMarket.findOffer(p);
        s.list.line.price++;
        new PhantomHunterManager().visit(p,stale,now());
        assert s.messages.isEmpty() && s.list.calls==0 && p.coins==1000 && p.inv.scroll==null;
    }

    public static void main(String[] args){
        switch(args[0]){
            case "buy" -> buy();
            case "resell" -> {
                System.time+=60000;
                resell(restore(args[1]));
            }
            case "check" -> {
                System.time+=120000;
                Player trader=restore(args[1]);
                assert trader.coins==986 && trader.inv.scroll.count==1;
                // Позже в ту же стопку попал дроп. Старая отметка уже не даёт права его выставить.
                trader.inv.scroll.count+=5;
                assert PhantomScrollStock.offer(trader,now())==null;
                controls(false,false,1);
                controls(false,true,1);
                controls(true,false,4);
                controls(true,true,6);
                regular();
                walk();
                System.out.println("OK");
            }
            default -> throw new AssertionError();
        }
    }
}
"""

PLAYER = """
class Player {
    boolean isDead(){return false;} boolean isInsideZone(ZoneId zone){return true;}
    long beforeAttempt;
    PrivateStoreType type=PrivateStoreType.NONE;
    List<String> messages=new ArrayList<>();
    void setPrivateStoreType(PrivateStoreType t){type=t;}
    boolean canOpenPrivateStore(){return type==PrivateStoreType.NONE;}
    boolean isInStoreMode(){return type!=PrivateStoreType.NONE;}
    void broadcastUserInfo(){} void broadcastPacket(Object packet){} void sitDown(){}
    boolean isOnline(){return true;} boolean isInOfflineMode(){return false;}
    Player getClient(){return this;} boolean isDetached(){return false;}
    int getInstanceId(){return 0;} boolean isChatBanned(){return false;}
    boolean isSilenceMode(int id){return false;} boolean getMessageRefusal(){return false;}
    boolean isMoving(){return false;} void setRunning(){}
    int getX(){return 0;} int getY(){return 0;} int getZ(){return 0;}
"""

SUPPORT = """
// Одна шкала времени у тика и у кода, читающего срок партии или решения.
class System {
    static long time=1000000000L;
    static long currentTimeMillis(){return time;}
    static final java.io.PrintStream out=java.lang.System.out;
}
enum ZoneId {PEACE}
class PhantomHunterManager {
    class Hunter {
        PhantomRegularBuyer regularBuyer;
        PhantomMarket.Offer shop;
        PhantomTemplate template;
        Map<Integer,Integer> unsold=new HashMap<>();
        long lastStoreSession, phaseUntil, shopUntil=Long.MAX_VALUE;
        boolean choresDone,storeTrip,wantStore,storeOpen;
        int storeTries;
        PhantomStoreTrip.Kind storeKind=PhantomStoreTrip.Kind.ANY;
    }
    final Hunter h=new Hunter();
    int STORE_COOLDOWN=1800000, STORE_SPACING=80, STORE_TRIES=6, SHOP_REACH=120;
    boolean wentToStore;
    void visit(Player p,PhantomMarket.Offer offer,long now){
        h.shop=offer;
        h.choresDone=false;
        shop(h,p,now);
        assert h.choresDone && h.shop==null;
    }
    boolean canSell(Player p){return canResell(h,p,System.currentTimeMillis());}
    boolean open(Player p){
        h.template=new PhantomTemplate(p.name);
        return openStore(h,p,System.currentTimeMillis());
    }
    int stores(){return 0;}
    boolean inNearTest(Hunter h){return false;}
    static boolean teleportFree(Player p){return true;}
    void backToHunt(Hunter h,Player p){throw new AssertionError();}
    boolean runRoute(Player p,Location a){throw new AssertionError();}
    void runTo(Player p,Location a){throw new AssertionError();}
    boolean takeStorePlace(long t){return true;}
    boolean goToStore(Hunter h,Player p,PhantomStoreTrip trip){return wentToStore=true;}
    PhantomStoreTrip planStore(Hunter h,Player p,long now){return new PhantomStoreTrip();}
    record PhantomStoreTrip(){enum Kind{ANY; boolean workshop(boolean goods){return !goods;}}}
    boolean openBuyStore(Hunter h,Player p,long t){throw new AssertionError();}
    String randomStoreTitle(){return "B";}
    /* PhantomHunterManager */
}
class PhantomMarket {
    static int GIRAN_SQUARE=0, MARKET_RANGE=1500;
    static Offer findGear(Player p){return null;}
    static double rateFactor(){return 1;}
    static double desperation(Player p,PhantomTemplate t,boolean unsold,long spent){return 1;}
    static void sell(Player p,Offer offer){throw new AssertionError();}
    /* PhantomMarket */
}
record PrivateStoreMsgSell(Player owner){}
record Location(int x,int y,int z){}
class Rnd {static boolean nextBoolean(){return false;} static int get(int a,int b){return a;}}
class PhantomCraft {static boolean openWorkshop(Player p){throw new AssertionError();}}
class PhantomPets {static void leaveSaddle(Player p){}}
class OfflineTradeConfig {static boolean OFFLINE_TRADE_ENABLE, STORE_OFFLINE_TRADE_IN_REALTIME;}
class OfflineTraderTable {
    static OfflineTraderTable getInstance(){throw new AssertionError();}
    void onTransaction(Player p,boolean empty,boolean sold){}
}
class BlockList {static boolean isBlocked(Player to,Player from){return false;}}
class PhantomSpeech {static boolean en(){return false;}}
class PhantomCompanionManager {
    static void whisper(Player from, Player to, String msg){
        assert to==World.seller && !to.phantom && from.phantom;
        to.messages.add(msg);
    }
}
"""
