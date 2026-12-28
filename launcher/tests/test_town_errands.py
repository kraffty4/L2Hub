# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Городской маршрут High Five. Исполняем Java модуля, подменяем только мир и службы Mobius."""
import re
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_hunter_market_chat import method, run_java, source


class TownErrandsTest(unittest.TestCase):
    def test_trip(self):
        program = "import java.util.logging.Logger;\n" + WORLD.replace("/* доля */", method("HunterOutfit", "static long shotShare("))
        for name in ("TownRetail", "TownForge", "TownPlan", "TownErrands"):
            src = source(name, "ct26_highfive")
            src = src[src.index("final class Phantom" + name):]
            if name == "TownErrands":
                src = src.replace("Stall", "PhantomTownRetail.Stall").replace("Offer ", "PhantomHunterOutfit.Offer ")
                src = src.replace("<Offer>", "<PhantomHunterOutfit.Offer>")
            program += src
        run_java(self, program)

    def test_plan_later_key(self):
        """Запись плана вместе с персонажем (HunterTownPlanLater, §4.185) — ключ, по умолчанию выключен."""
        settings = source_file("PhantomHunters.ini")
        self.assertEqual(re.findall(r"^HunterTownPlanLater = (.*)$", settings, re.M), ["False"])
        self.assertIn('HUNTER_TOWN_PLAN_LATER = config.getBoolean("HunterTownPlanLater", false);', source_file("PhantomHuntersConfig.java"))


def source_file(name):
    return next((Path(__file__).resolve().parents[2] / "phantoms/core").rglob(name)).read_text(encoding="utf-8")


WORLD = r"""
class Check {
    static Merchant shop=new Merchant(10), supply=new Merchant(20), gm=new Merchant(50010);
    static Npc smith=new Npc(30), keeper=new Npc(40);
    static Player p;
    static PhantomTownStop.Shopping job;
    static PhantomTownErrands trip;
    static void begin(boolean gear) {
        p=new Player(); p.gear=gear;
        job=new PhantomTownStop.Shopping(null,new HashMap<>(),"Sword",null,new ArrayList<>());
        trip=new PhantomTownErrands(p,job);
    }
    static long funds(Player p,int id,PhantomWallet.Budget b){try{final var m=PhantomTownErrands.class.getDeclaredMethod("funds",Player.class,int.class,PhantomWallet.Budget.class);m.setAccessible(true);return (long)m.invoke(null,p,id,b);}catch(ReflectiveOperationException e){throw new AssertionError(e);}}
    static void bothShots() {
        begin(false); p.rapier=true;
        assert trip.next(p)==supply;
        p.here=supply;
        assert trip.next(p)==null && p.money==600 && p.bag.get(2)==100 && p.bag.get(3)==100 : "рапира "+p.bag;
        assert funds(p,2,PhantomWallet.budget(p))==250 && funds(p,3,PhantomWallet.budget(p))==250;
        begin(false); p.rapier=true; p.money=299;
        assert trip.next(p)==null && p.money==299 : "и на один вид нет минимальной пачки";
        begin(false); p.rapier=true; p.money=499;
        assert trip.next(p)==supply;
        p.here=supply;
        assert trip.next(p)==null && p.money==299 && p.bag.get(2)==100 && !p.bag.containsKey(3) : "на оба вида не хватает — всё на соулшоты: "+p.bag;
        begin(false); p.rapier=true; p.money=600;
        assert trip.next(p)==supply;
        p.here=supply;
        assert trip.next(p)==null && p.money==200 && p.bag.get(2)==100 && p.bag.get(3)==100 : p.bag;
        begin(false); p.rapier=true; p.bag.put(2,100L);
        assert trip.next(p)==supply;
        p.here=supply;
        assert trip.next(p)==null && p.money==800 && p.bag.get(3)==100 : "закончились только спиритшоты";
        PhantomHuntersConfig.HUNTER_SHOT_COUNT=500;
        begin(false); p.rapier=true; p.bag.put(2,500L); p.bag.put(3,498L);
        assert trip.next(p)==null && p.money==1000;
        PhantomHuntersConfig.HUNTER_SHOT_COUNT=100;
    }
    public static void main(String[] args) {
        bothShots();
        begin(true);
        assert trip.next(p)==shop && p.money==1000 && p.sales==0;
        p.here=shop;
        assert trip.next(p)==supply && p.money==890 && p.sales==1 && p.worn!=null;
        assert shop.tax==11 && job.receipts().contains("bought Sword");
        assert trip.next(p)==gm && p.money==890; // Не дошёл, есть другой продавец.
        begin(true);
        assert trip.next(p)==shop;
        p.here=shop; assert trip.next(p)==supply;
        p.here=supply; p.bag.put(3,20L);
        assert trip.next(p)==null && p.money==730 && p.bag.get(3)==100 && !p.bag.containsKey(2);
        assert trip.next(p)==null && p.money==730 && p.sales==1;
        begin(false); assert trip.next(p)==supply; p.here=supply;
        Product.price=4;
        assert trip.next(p)==null && p.money==1000;
        Product.price=2;
        begin(false); assert trip.next(p)==supply; p.here=supply;
        p.fail=true; assert trip.next(p)==null && p.money==1000 && p.refunds==0;
        begin(false); assert trip.next(p)==supply; p.here=supply;
        p.safe=false; assert trip.next(p)==null && p.money==1000 && p.sales==0;
        begin(false); p.money=200;
        assert trip.next(p)==null && p.money==200;
        begin(true); assert trip.next(p)==shop;
        p.here=shop; p.worn=new Item(); p.worn.protectedGear=true;
        trip.next(p); assert p.money==1000 && p.worn.protectedGear;
        begin(true); assert trip.next(p)==shop;
        shop.dead=true; p.here=shop; trip.next(p); assert p.money==1000 && p.sales==0; shop.dead=false;
        shop.dead=true;
        begin(true);
        assert trip.next(p)==gm;
        p.here=gm;
        assert trip.next(p)==supply && p.worn!=null && p.money==880 && !p.bag.containsKey(3);
        p.here=supply;
        assert trip.next(p)==null && p.money==680 && p.bag.get(3)==100;
        shop.dead=false;
        // Купленная ранее экипировка всё ещё годится. Прежде похода за улучшением пополняем заряды.
        begin(true);p.worn=new Item();p.worn.grade=1;
        assert trip.next(p)==supply;
        // Того же грейда, но сильнее (раздел 4.201): покупает, пока цена не больше половины свободного.
        PhantomEquipment.stronger=true;
        begin(false);p.worn=new Item();p.worn.grade=1;
        assert trip.next(p)==shop; p.here=shop; trip.next(p);
        assert p.money==890 && p.sales==1:p.money;
        // Запас 200 неприкосновенен, вещь стоит 110: до 420 адены её половина свободного не покрывает.
        for (int cash : new int[] {418, 420}) {
            begin(false);p.worn=new Item();p.worn.grade=1;p.money=cash;
            assert (trip.next(p)==shop)==(cash==420):cash;
            p.here=shop;trip.next(p);
            assert p.money==(cash==420?310:418):cash+" "+p.money;
        }
        PhantomEquipment.stronger=false;
        PhantomHuntersConfig.HUNTER_CRAFT=true;
        PhantomGemTrip.noForge=true;
        begin(false); assert trip.next(p)==supply;
        p.here=supply; trip.next(p);
        assert p.bag.get(1867)==6 && p.protectedSkins;
        PhantomGemTrip.noForge=false;
        begin(false); assert trip.next(p)==smith && p.bag.get(1867)==6;
        p.here=smith; assert trip.next(p)==supply && p.bag.get(1867)==0 && p.bag.get(1882)==1;
        assert job.receipts().contains("crafted 1882");
        begin(false); assert trip.next(p)==smith; p.here=smith;
        PhantomCraftOrders.hold=true;
        assert trip.next(p)==supply && p.bag.get(1867)==6;
        begin(false); assert trip.next(p)==supply;
        PhantomCraftOrders.hold=false; PlayerConfig.ALT_GAME_CREATION=true;
        begin(false); assert trip.next(p)==supply;
        var general=new PhantomTownRetail.Stall(gm,List.of());
        p.here=gm; assert general.unit(9)==8;
        PhantomLootSell.on=false;
        assert general.buy(p,9,8,2,500)==null;
        PhantomLootSell.on=true;
        MultisellData.price=9;
        assert general.buy(p,9,8,2,500)==null;
        assert general.buy(p,9,9,2,500)!=null && p.money==982;
        assert general.buy(p,9,9,Long.MAX_VALUE,500)==null;
        assert general.buy(p,9,9,1,8)==null;
        p.full=true;
        assert general.buy(p,9,9,2,500)==null && p.money==982;
        planning();
        crash();
        detours();
        poor();
        warehouse();
        // С HunterTownPlanLater маршруты, покупки и цели те же, сам поход план в базу не пишет.
        PhantomHuntersConfig.HUNTER_TOWN_PLAN_LATER=true;
        planning();
        later();
    }
    // Дорога сорвалась: теряем одну цель, а не весь поход, и не платим за то, до чего не дошли.
    static void detours(){
        begin(true); PhantomGemTrip.walls.add(shop);
        assert trip.next(p)==gm && p.money==1000 : "первая точка закрыта — к другому продавцу";
        PhantomGemTrip.walls.clear();
        begin(true); assert trip.next(p)==shop && trip.reroute(p);
        p.here=shop; // Застрял, до прилавка не дошёл: сделки нет, даже если торговец рядом.
        assert trip.next(p)==gm && p.money==1000 && p.sales==0 && job.receipts().isEmpty();
        assert trip.reroute(p) && !trip.reroute(p);
        // Лавка закрылась, пока шёл: остановка в счёт не идёт.
        begin(true); assert trip.next(p)==shop && visits()==1;
        shop.dead=true; p.here=shop;
        assert trip.next(p)==gm && visits()==1 && p.money==1000;
        shop.dead=false;
    }
    static int visits(){
        try{var f=PhantomTownErrands.class.getDeclaredField("visits");f.setAccessible(true);return f.getInt(trip);}
        catch(Exception e){throw new RuntimeException(e);}
    }
    // Не на что купить даже пачку: в план на следующий визит она всё равно попадает.
    static void poor(){
        begin(false); p.money=150;
        assert trip.next(p)==null && p.money==150 && p.variables.get("L2HubTownPlan").equals("0,2") : p.variables;
        p.money=1000; trip=new PhantomTownErrands(p,job);
        assert new PhantomTownPlan(p).carried(2) && trip.next(p)==supply;
        // Вещь выше уровня не ждёт денег: она ему просто не подходит.
        begin(true); p.worn=new Item(); p.worn.grade=1; p.money=150;
        assert trip.next(p)==null && !new PhantomTownPlan(p).carried(1);
        begin(true); p.money=150;
        assert trip.next(p)==null && new PhantomTownPlan(p).carried(1);
    }
    static void warehouse(){
        PhantomGates.near=List.of(keeper);
        PhantomClanStock.gifts=Set.of(77);
        begin(false); assert trip.next(p)==supply; p.here=supply;
        assert trip.next(p)==null && p.stockVisits==0 && !p.reserved.contains(77) : "без ключа — как было";
        PhantomHuntersConfig.HUNTER_TOWN_WAREHOUSE=true;
        begin(false); assert trip.next(p)==supply; p.here=supply;
        assert trip.next(p)==keeper && p.stockVisits==0 && p.reserved.contains(77) && !job.stocked();
        p.here=keeper;
        assert trip.next(p)==null && p.stockVisits==1 && job.stocked() && job.receipts().contains("stock");
        assert trip.next(p)==null && p.stockVisits==1;
        // Продавать, кроме вещей для склада, нечего: к торговцу не идём.
        PhantomHunterOutfit.junk=List.of(new PhantomHunterOutfit.Offer(77,"Old"));
        begin(false); p.bag.put(2,100L); assert trip.next(p)==keeper;
        // Не дошёл: дела нет, до следующего визита. Второй раз за визит не пробуем.
        assert trip.reroute(p) && trip.next(p)==null && p.stockVisits==0 && !job.stocked();
        begin(false); p.bag.put(2,100L); PhantomGemTrip.closed.add(keeper);
        assert trip.next(p)==null && !job.stocked();
        PhantomGemTrip.closed.clear();
        begin(false); p.bag.put(2,100L); assert trip.next(p,3000)==null;
        p.needStock=false; trip=new PhantomTownErrands(p,job); assert trip.next(p)==null;
        PhantomHunterOutfit.junk=List.of();
        PhantomHuntersConfig.HUNTER_TOWN_WAREHOUSE=false; PhantomClanStock.gifts=Set.of();
    }
    static void later(){
        PhantomHuntersConfig.HUNTER_POTION_COUNT=0;
        PhantomHuntersConfig.HUNTER_SHOT_COUNT=100;
        begin(false);
        assert trip.next(p)==supply && p.flushes==0 && p.dirty && p.durable.isEmpty();
        assert p.variables.get("L2HubTownPlan").equals("0,2");
        // Сервер упал до планового сохранения: списка нет, следующий визит собирает его заново.
        p.variables=new HashMap<>(p.durable);
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==supply;
        p.here=supply;
        assert trip.next(p)==null && p.money==800 && p.bag.get(2)==100 && p.bagWrites==1;
        assert p.flushes==0 && !p.variables.containsKey("L2HubTownPlan");
        // Успели записать старый список, а покупка уже прошла: второй раз не покупаем.
        p.here=null;p.variables=new HashMap<>(Map.of("L2HubTownPlan","202,2"));
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==null && p.money==800 && p.applied==0;
        // База не отвечала — пометка об изменении остаётся, план уйдёт со следующим сохранением персонажа.
        begin(false);p.dbDown=true;trip.next(p);
        assert p.dirty; p.dbDown=false;
        assert p.saveNow() && p.durable.get("L2HubTownPlan").equals("0,2");
        PhantomHuntersConfig.HUNTER_TOWN_PLAN_LATER=false;
    }
    static void crash(){
        PhantomHuntersConfig.HUNTER_POTION_COUNT=0;
        PhantomHuntersConfig.HUNTER_SHOT_COUNT=100;
        begin(false);p.dbDown=true;
        assert trip.next(p)==null && p.money==1000 && p.dirty && p.durable.isEmpty();
        p.dbDown=false;
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==supply && p.durable.get("L2HubTownPlan").equals("0,2");
        int flushes=p.flushes;
        p.variables=new HashMap<>(p.durable);
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==supply && p.flushes==flushes && p.bagWrites==0;
        p.here=supply;
        assert trip.next(p)==null && p.durable.isEmpty() && p.flushes==flushes+1 && p.bagWrites==1;
        assert p.money==800 && p.bag.get(2)==100;
    }
    static void planning(){
        PhantomHuntersConfig.HUNTER_CRAFT=false;
        PhantomHuntersConfig.HUNTER_SHOT_COUNT=1000;
        PhantomHuntersConfig.HUNTER_POTION_COUNT=5;
        begin(false);p.bag.put(2,998L);p.bag.put(9,5L);
        assert trip.next(p)==null && p.money==1000 && p.variables.isEmpty();
        // Дефицит зарядов невелик. Если времени мало, не выходим за далёкой покупкой.
        begin(false);p.bag.put(2,900L);
        assert trip.next(p,5000)==null && p.money==1000;
        var saved=new PhantomTownPlan(p);
        assert saved.carried(2)&&saved.carried(9);
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p,12000)==supply;
        p.here=supply;
        assert trip.next(p,8000)==null && p.money==800;
        saved=new PhantomTownPlan(p);
        assert !saved.carried(2)&&saved.carried(9);
        // На следующем заходе снова израсходовал часть зарядов. Отложенные банки важнее небольшой дозакупки.
        p.here=null;p.bag.put(2,900L);
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==gm;
        p.here=gm;
        assert trip.next(p)==supply && p.bag.get(9)==5 && p.money==755;
        p.here=supply;
        assert trip.next(p)==null && p.money==555 && p.variables.isEmpty();
        // По пути в город нужные банки уже добыты. Старый план не даёт разрешения купить их снова.
        p.set("L2HubTownPlan","0,9");
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==null && p.variables.isEmpty() && p.money==555;
        // Нужный предмет остался в списке, деньги закончились. Старую цену не применяем.
        p.here=null;p.money=200;p.bag.remove(9);p.set("L2HubTownPlan","0,9");
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==null && p.money==200 && !p.bag.containsKey(9);
        // Срочные заряды опережают отложенные банки, повреждённая строка не ломает маршрут.
        p.money=1000;p.bag.remove(2);
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==supply;
        p.set("L2HubTownPlan","broken,7");
        assert !new PhantomTownPlan(p).carried(7);
        // Ограничение размера действует для старой записи и для заново собранного списка.
        var ids=new LinkedHashSet<Integer>();
        for(int i=1;i<=90;i++)ids.add(i);
        saved=new PhantomTownPlan(p);
        saved.shopping(p,ids);
        assert new PhantomTownPlan(p).carried(24) && !new PhantomTownPlan(p).carried(25);
        saved.shopping(p,Set.of());
        assert p.variables.isEmpty();
        // Два нужных товара рядом выгоднее одной чуть более близкой остановки.
        p.bag.put(2,900L);p.distance=30;
        PhantomSupport.extra=true;
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==gm;
        PhantomSupport.extra=false;
        // За расходником карточки идёт к прилавку, берёт только недостающее.
        PhantomClassCards.materials=List.of(new PhantomClassCardModel.Pick(8,4));
        begin(false); p.bag.put(2,900L); p.bag.put(8,1L); p.distance=30;
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==gm : "расходник из карточки пропал из списка покупок";
        p.here=gm; trip.next(p);
        assert p.bag.get(8)==4 && job.receipts().contains("stock 8 x3") : job.receipts();
        PhantomClassCards.materials=List.of();
        begin(false); p.bag.put(2,900L);p.distance=30;
        // Руда на слугу: покупает на те же деньги, по которым за ней пошёл, даже когда копит на профессию.
        final long money=p.money;p.money=5000;PhantomSummoner.needs=Map.of(3031,270L);
        assert funds(p,3031,new PhantomWallet.Budget(5000,0,0,0,10000000,0))==PhantomHunterOutfit.crystalBudget(p) && PhantomHunterOutfit.crystalBudget(p)==500;
        PhantomSummoner.needs=Map.of();p.money=money;
        // Если в прошлый раз не дошёл до кузнеца, посещаем его перед прочими покупками.
        PhantomHuntersConfig.HUNTER_AUGMENT=true;
        p.set("L2HubTownPlan","202,9"); p.here=null;
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p)==smith && new PhantomTownPlan(p).target()==202;
        p.here=smith;
        assert trip.next(p)==gm && new PhantomTownPlan(p).target()==0;
        assert p.applied==1;
        // Записанная цель больше не подходит. Не тратим ничего и продолжаем за покупками.
        p.set("L2HubTownPlan","202,9");p.here=null;
        PhantomAugment.available=false;
        trip=new PhantomTownErrands(p,job);
        long before=p.money;
        assert trip.next(p)==gm && new PhantomTownPlan(p).target()==0;
        assert p.applied==1 && p.money==before;
        // Оба мастера заняты. После другой остановки один освободился.
        p.set("L2HubTownPlan","202,9"); p.here=null;
        PhantomAugment.available=true; PhantomGemTrip.block=true;
        trip=new PhantomTownErrands(p,job);
        assert trip.next(p,90000)==gm;
        p.here=gm; PhantomGemTrip.block=false;
        assert trip.next(p,74000)==smith;
        p.here=smith;trip.next(p,62000);
        assert p.applied==2 && new PhantomTownPlan(p).target()==0;
        PhantomHuntersConfig.HUNTER_AUGMENT=false;
    }
}
class PhantomHuntersConfig {
    static boolean HUNTER_TOWN_WAREHOUSE,HUNTER_TOWN_PLAN_LATER,HUNTER_TOWN_ERRANDS=true,HUNTER_AUGMENT,HUNTER_CRAFT,HUNTER_ENCHANT,HUNTER_ENCHANT_BUY_FROM_STORES;
    static int HUNTER_AMMO_COUNT=100,HUNTER_SHOT_COUNT=100,HUNTER_POTION_COUNT=0;
}
class PhantomTownStop {
    interface Errand {Location next(Player p); Location next(Player p,long left); boolean reroute(Player p);}
    record Shopping(Object template,Map<Integer,Integer> unsold,String buy,String sell,List<String> receipts,boolean[] stock){
        Shopping(Object t,Map<Integer,Integer> u,String b,String s,List<String> r){this(t,u,b,s,r,new boolean[1]);}
        void arrived(){} void keeper(){assert !stock[0];stock[0]=true;} boolean stocked(){return stock[0];}
    }
    static boolean safe(Player p){return p.safe;}
}
class Location {}
class PhantomRoutes { // своя проверка — test_route_memory.py
    static void follow(Object player, Object way) {}
    static void stuck(Object player) {}
}
class Creature extends Location {}
class Npc extends Creature {
    static int INTERACTION_DISTANCE=200;
    int id; boolean dead;
    Npc(int id){this.id=id;}
    int getId(){return id;}
    int getInstanceId(){return 0;}
    boolean isSpawned(){return true;}
    boolean isDead(){return dead;}
}
class Merchant extends Npc {
    long tax;
    Merchant(int id){super(id);}
    Merchant getMpc(){return this;}
    double getCastleTaxRate(){return id==10?.1:0;}
    double getBaseTaxRate(){return 0;}
    Merchant getCastle(){return this;}
    void addToTreasury(long n){tax+=n;}
}
class Player extends Creature {
    Map<String,String> variables=new HashMap<>();
    Player getVariables(){return this;}
    int flushes,bagWrites,stockVisits; boolean needStock=true; Set<Integer> reserved=Set.of();
    boolean dirty,dbDown;
    Map<String,String> durable=new HashMap<>();
    void set(String k,String v){variables.put(k,v);dirty=true;}
    void remove(String k){variables.remove(k);dirty=true;}
    boolean hasChanges(){return dirty;}
    boolean saveNow(){flushes++; if(dbDown||!dirty)return false;durable=new HashMap<>(variables);dirty=false;return true;}
    void updateDatabase(){bagWrites++;}
    String getString(String k,String d){return variables.getOrDefault(k,d);}
    int getRunSpeed(){return 125;}
    long money=1000; int sales,refunds; boolean rapier,gear,fail,full,safe=true;
    Npc here; boolean protectedSkins;
    Item worn;
    Map<Integer,Long> bag=new HashMap<>(Map.of(1867,6L));
    Player getInventory(){return this;}
    String getName(){return "Hunter";}
    int distance=50010,applied;
    double calculateDistance2D(Npc n){return here==n?0:n.id==50010?distance:n.id;}
    boolean isInsideRadius3D(Npc n,int r){return here==n;}
    Item getPaperdollItem(int slot){return worn;}
    Item getItemByItemId(int id){return bag.containsKey(id)?new Item():null;}
    boolean validateCapacityByItemId(int id,long n){return !full;}
    boolean validateWeightByItemId(int id,long n){return !full;}
    void broadcastUserInfo(){}
    List<RecipeList> getDwarvenRecipeBook(){return List.of(RecipeData.r);}
}
class Item {
    boolean protectedGear;int grade;
    int getObjectId(){return 202;}
    boolean isAugmented(){return protectedGear;}
    Object getElementals(){return null;}
    Item getTemplate(){return this;}
    Item getCrystalType(){return this;}
    int getLevel(){return 1;}
    int getEnchantLevel(){return 0;}
    boolean hasSkills(){return false;}
    boolean isHeroItem(){return false;}
    boolean isStackable(){return true;}
    boolean isQuestItem(){return false;}
    long getCount(){return 6;}
    BodyPart getBodyPart(){return BodyPart.RHAND;}
    boolean checkCondition(Player p,Player q,boolean b){return true;}
}
class PhantomEquipment {
    static boolean stronger;
    static boolean keeps(Player p,Item worn,Item next){return worn!=null && worn.protectedGear;}
    static boolean better(Player p,Item worn,Item next){return stronger && worn!=null;}
    static List<PhantomHunterOutfit.Offer> offers(Player p,Map<Integer,Long> goods,long limit){return stronger && goods.containsKey(1) && goods.get(1)<=limit?List.of(new PhantomHunterOutfit.Offer(1,"Sword")):List.of();}
}
enum BodyPart {RHAND,FULL_ARMOR,LR_HAND; static int getPaperdollIndex(BodyPart b){return 1;}}
class Inventory {static int PAPERDOLL_RHAND=1,PAPERDOLL_LEGS=2,PAPERDOLL_LHAND=3;}
enum ItemProcessType {BUY}
class ItemData {
    static ItemData getInstance(){return new ItemData();}
    Item getTemplate(int id){return new Item();}
}
class PhantomCompat {
    static int expertiseLevel(Player p){return 2;}
    static void refreshExpertisePenalty(Player p){}
    static void merchantGoods(Npc n,List<Integer> ids,Map<Integer,Long> map){map.put(1,110L);}
    static boolean reduceAdena(Player p,Object why,long cost,Npc n,boolean b){p.money-=cost;return true;}
    static void addAdena(Player p,Object why,long cost,Npc n,boolean b){p.money+=cost;p.refunds++;}
    static Item addItem(Player p,Object why,int id,long count,Npc n){
        if(p.fail)return null;
        p.bag.merge(id,count,Long::sum); return new Item();
    }
}
class PhantomWallet {
    record Budget(long cash,long shots,long ammo,long travel,long profession,long clan){
        long market(boolean strict){return Math.max(0,cash-travel-profession-clan-shots-ammo);}
    }
    static Budget budget(Player p){return new Budget(p.money,0,0,50,100,50);}
}
class DatabaseFactoryWait implements AutoCloseable {public void close(){}}
class PhantomTownLedger {
    static Item buy(Player p,Npc n,int id,long count,long cost){
        if(p.fail || p.money<cost)return null;
        p.money-=cost;
        return PhantomCompat.addItem(p,null,id,count,n);
    }
    static long sell(Player p,Item i,long amount){return amount;}
    static boolean sellAll(Player p,List<Item> items,long[] counts,long price){return true;}
}
class PhantomSaveTogether {static void items(Player p){p.getInventory().updateDatabase();}}
class PhantomHunterOutfit {
    interface Sale {long execute(Player p,Item i,long amount);}
    interface BulkSale {boolean execute(Player p,List<Item> items,long[] counts,long price);}
    static void atCounter(Sale sale,BulkSale bulk,Runnable r){r.run();}
    static int GM_SHOP=50010,RESTOCK_MIN=100;
    static Set<BodyPart> JEWELS=Set.of();
    record Offer(int itemId,String name){}
    static Set<Integer> fileIds(String... dirs){return Set.of(10,20);}
    static void equipBetterDrops(Player p){}
    static List<String> buyGear(Player p,Object t,long r,boolean b,boolean kit){assert kit;return List.of();}
    static long professionReserve(Player p){return 100;}
    static boolean gearBehind(Player p){return false;}
    static List<Offer> buyOffers(Player p,Object t,Map<Integer,Long> g){
        var list=new ArrayList<Offer>(); if(p.gear&&g.containsKey(1))list.add(new Offer(1,"Sword"));return list;
    }
    static List<Offer> junk=List.of();
    static List<Offer> sellOffers(Player p){return junk;}
    static boolean clanStockNeeded(Player p,Object t){return p.needStock;}
    static void clanStock(Player p,Object t,List<String> done){assert p.here==Check.keeper;p.stockVisits++;p.needStock=false;done.add("stock");}
    static String sellNamed(Player p,String s,boolean b,StringBuilder l,Set<Integer> reserved){return null;}
    static long sellJunk(Player p,Object u,Set<Integer> reserved){p.sales++;p.reserved=reserved;p.protectedSkins=reserved.contains(1867);return 0;}
    static long sellCheapGoods(Player p,Object u,Set<Integer> reserved){return 0;}
    static long count(Player p,int id){return p.bag.getOrDefault(id,0L);}
    static int secondShot(Player p){return p.rapier?3:0;} static long price(int id){return 2;}
/* доля */
    static int shotId(Player p){return p.worn==null?2:3;}static int shotToBuy(Player p){return shotId(p);}static int ordinaryShot(Player p){return shotId(p);}static int shotStock(Player p){return PhantomHuntersConfig.HUNTER_SHOT_COUNT;}
    static int ammoId(Player p){return 0;}
    static int potionId(Player p){return 9;}
    static long shotBudget(Player p,long reserve){return p.money-reserve;}static long crystalBudget(Player p){return p.money/10;}
    static void wear(Player p,Item item){p.worn=item;}
    static int wornGrade(Item item){return item==null?-1:item.grade;}static boolean outranks(Player p,Item old,Item wanted){return wornGrade(old)<wanted.getCrystalType().getLevel();}
    static long weaponSupplies(Player p,Item item){return 20;}
    static void syncShots(Player p){}
    static boolean blockedSlot(Player p,int slot){return false;}
    static int[] jewelSlots(BodyPart b){return new int[0];}
}
class PhantomSummoner {static Map<Integer,Long> needs=Map.of();static Map<Integer,Long> crystalNeeds(Player p){return needs;}}
class PhantomClassCards {
    static List<PhantomClassCardModel.Pick> materials=List.of();
    static List<PhantomClassCardModel.Pick> stock(Player p){return materials;}
}
class PhantomSupport {static boolean extra; static Map<Integer,Long> supplyNeeds(Player p){return extra?Map.of(8,1L):Map.of();}}
class PhantomGates {static List<Npc> near=List.of();static List<Npc> keepers(Player p){return near;}}
class PhantomDeathPenalty {static String lift(Player p) {return null;}}
class PhantomClanStock {static Set<Integer> gifts=Set.of();static Set<Integer> gifts(Player p){return gifts;}static boolean isLoan(Player p,Item i){return false;}}
class PhantomLootSell {static boolean on=true; static boolean shopOn(){return on;}}
class PhantomEnchant {
    static int temper(String n){return 0;}
    static int scrollId(Item item){return 0;}
    static Item next(Player p,int t){return null;}
    static boolean isScroll(int id){return false;}
}
class PhantomGemTrip {
    static boolean noForge,block;
    static Set<Npc> walls=new HashSet<>(),closed=new HashSet<>();
    static List<Npc> smiths(Player p){return noForge?List.of():List.of(Check.smith);}
    static PhantomGemTrip start(Player p,List<PhantomAugment.Plan> plans,long remaining,Set<Npc> unreachable){return block?null:new PhantomGemTrip();}
    boolean done;
    boolean applied(){return done;}
    int targetId(){return 202;}
    Location next(Player p){if(p.here!=Check.smith)return Check.smith;done=true;p.applied++;return null;}
    static boolean inTown(Creature p,Npc n,String t){return true;}
    static boolean path(Player p,Npc n,boolean b,ArrayDeque<Location> pts){if(closed.contains(n))return false;pts.add(n);return true;}
    static boolean canReach(Player p,Location n){return !walls.contains(n);}
}
class PhantomAugment {
    record Plan(Item target){}
    static boolean available=true;
    static List<Plan> plans(Player p){return available?List.of(new Plan(new Item())):List.of();}
    static Set<Integer> SMITHS=Set.of(30);
    static boolean smith(Npc n){return n.id==30;}
}
class MapRegionData {
    static MapRegionData getInstance(){return new MapRegionData();}
    String getClosestTownName(Creature p){return "Town";}
}
class GeoEngine {
    static GeoEngine getInstance(){return new GeoEngine();}
    boolean canSeeTarget(Player p,Npc n){return true;}
}
class SpawnTable {
    static SpawnTable getInstance(){return new SpawnTable();}
    record Spawn(Npc getLastSpawn){}
    List<Spawn> getSpawns(int id){return List.of(new Spawn(switch(id){
        case 10 -> Check.shop;case 20 -> Check.supply;case 30 -> Check.smith;default -> Check.gm;}));}
}
record Product(int id){
    static int price=2;
    long getPrice(){return id==1?100:price;}
    boolean hasLimitedStock(){return false;}
}
class BuyListData {
    static BuyListData getInstance(){return new BuyListData();}
    record Buy(int seller) {
        boolean isNpcAllowed(int id){return id==seller;}
        List<Integer> getNpcsAllowed(){return List.of(seller);}
        Product getProductByItemId(int id){
            return seller==10&&id==1 || seller==20&&(id==2||id==3)?new Product(id):null;
        }
    }
    Buy getBuyList(int id){return new Buy(id);}
}
class MultisellData {
    static int price=8;
    static MultisellData getInstance(){return new MultisellData();}
    MultisellData getList(int id){return this;}
    int item=9;
    MultisellData(){}
    MultisellData(int id){item=id;}
    List<MultisellData> getEntries(){return List.of(this,new MultisellData(1),new MultisellData(3),new MultisellData(8));}
    boolean isNpcAllowed(int id){return id==50010;}
    double getUseRate(){return 1;}
    boolean getApplyTaxes(){return false;}
    boolean getMaintainEnchantment(){return false;}
    record Part(int getItemId,int getItemCount,int getEnchantLevel){}
    List<Part> getIngredients(){return List.of(new Part(57,item==1?120:item==3?1:price,0));}
    List<Part> getProducts(){return List.of(new Part(item,1,0));}
}
class PlayerConfig {static boolean IS_CRAFTING_ENABLED=true,ALT_GAME_CREATION;}
class PhantomCraftOrders {static int SKIN=1867;static boolean hold;static boolean keepsSkins(Player p){return hold;}}
class PhantomCraft {
    static boolean isCrafter(Player p){return true;}
    static int createItemLevel(Player p){return 1;}
}
class RecipeData {
    static RecipeList r=new RecipeList();
    static RecipeData getInstance(){return new RecipeData();}
    RecipeList getRecipeList(int id){return r;}
}
class RecipeList {
    int getItemId(){return 1882;}
    int getId(){return 25;}
    int getLevel(){return 1;}
    int getCount(){return 1;}
    int getSuccessRate(){return 100;}
    boolean isDwarvenRecipe(){return true;}
    record Material(int getItemId,int getQuantity){}
    Material[] getRecipes(){return new Material[]{new Material(1867,6)};}
}
class RecipeManager {
    static RecipeManager getInstance(){return new RecipeManager();}
    void requestMakeItem(Player p,int id){
        assert id==25 && p.here==Check.smith;
        p.bag.put(1867,0L);p.bag.put(1882,1L);
    }
}
"""
