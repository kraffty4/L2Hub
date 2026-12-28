# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Оружие, парные слоты и расчёт с кузнецом High Five без сервера."""
import re
import unittest

if __package__:
    from .test_hunter_market_chat import run_java, source
else:
    from test_hunter_market_chat import run_java, source


class EquipmentTest(unittest.TestCase):
    def test_weapon_and_jewels(self):
        src = source("Equipment", "ct26_highfive")
        run_java(self, EQUIPMENT + src[src.index("final class PhantomEquipment"):])

    def test_smith(self):
        src = source("Augment", "ct26_highfive")
        shop = source("GemShop", "ct26_highfive")
        trip = source("GemTrip", "ct26_highfive")
        plan = source("TownPlan", "ct26_highfive")
        trip += "\n" + plan[plan.index("final class PhantomTownPlan"):]
        run_java(self, "import java.util.logging.Logger;\n" + SMITH + src[src.index("final class PhantomAugment"):].replace("final class PhantomAugment", "final class PhantomAugment extends AbstractRefinePacket")
                 + shop[shop.index("final class PhantomGemShop"):].replace("Plan ", "PhantomAugment.Plan ")
                 + re.sub(r"\bPlan ", "PhantomAugment.Plan ", trip[trip.index("final class PhantomGemTrip"):])
                 .replace("List<Plan>", "List<PhantomAugment.Plan>").replace("Offer ", "PhantomGemShop.Offer "))


EQUIPMENT = r"""
class Check {
    public static void main(String[] args){
        Player p=new Player();
        Item old=new Item(100,30), phys=new Item(110,10), magic=new Item(90,80);
        p.slots[0]=old;
        assert PhantomEquipment.weapon(p,phys)>1;
        assert PhantomEquipment.weapon(p,magic)==0;
        old.magic=magic.magic=phys.magic=true;
        assert PhantomEquipment.weapon(p,phys)==0 && PhantomEquipment.weapon(p,magic)>1;
        old.magic=phys.magic=false;
        old.bonus=15; old.enchant=3;
        assert PhantomEquipment.weapon(p,phys)==0;
        phys.bonus=16; phys.enchant=3;
        assert PhantomEquipment.weapon(p,phys)>1;
        old.special=true; assert PhantomEquipment.weapon(p,phys)==0; old.special=false;
        old.aug=true; assert PhantomEquipment.weapon(p,phys)==0; old.aug=false;
        phys.type=2; assert PhantomEquipment.weapon(p,phys)==0; phys.type=1;
        phys.part=BodyPart.LR_HAND; assert PhantomEquipment.weapon(p,phys)==0;
        p.slots[0]=null; p.slots[1]=old;
        assert PhantomEquipment.weapon(p,phys)==0;
        phys.part=BodyPart.R_HAND; assert PhantomEquipment.weapon(p,phys)>0;
        Item weak=new Item(0,18), strong=new Item(0,50), jewel=new Item(0,25);
        weak.part=strong.part=jewel.part=BodyPart.LR_EAR;
        p.slots[2]=weak; p.slots[3]=strong;
        assert PhantomEquipment.jewel(p,jewel,false)>1 && p.slots[2]==weak;
        weak.special=true; assert PhantomEquipment.jewel(p,jewel,false)==0;
        weak.special=false; weak.loan=true; assert PhantomEquipment.jewel(p,jewel,false)==0;
        weak.loan=false;
        p.reject=jewel; assert PhantomEquipment.jewel(p,jewel,true)==0 && p.slots[2]==weak;
        p.reject=null; assert PhantomEquipment.jewel(p,jewel,true)>1;
        assert p.slots[2]==jewel && p.slots[3]==strong;
        p.slots[2]=null;
        assert PhantomEquipment.jewel(p,weak,true)>1 && p.slots[2]==weak;
        upgrades();
    }
    static Item gear(int id,int attack,int grade,BodyPart part){Item i=new Item(attack,attack);i.id=id;i.grade=grade;i.part=part;ItemTemplate.all.put(id,i);return i;}
    /** «Богатый в старье» (HunterGearUpgrades, раздел 4.201). */
    static void upgrades(){
        Player p=new Player(); p.slots[2]=p.slots[3]=null;
        Item worn=gear(1,100,4,BodyPart.R_HAND), next=gear(2,140,5,BodyPart.R_HAND), same=gear(3,107,4,BodyPart.R_HAND), better=gear(4,109,4,BodyPart.R_HAND);
        p.slots[0]=worn; worn.enchant=6; worn.bonus=24;
        // Ключ выключен — всё как раньше: точёное не снимается ни ради чего и ничего сверх плана не ищется.
        assert PhantomEquipment.keeps(p,worn,next) && !PhantomEquipment.better(p,worn,better) && PhantomEquipment.offers(p,Map.of(2,10L,4,10L),1000).isEmpty();
        PhantomHuntersConfig.HUNTER_GEAR_UPGRADES=true;
        // Старший грейд сильнее и вместе с заточкой — меняем; слабее старой с прибавками — носит дальше.
        assert !PhantomEquipment.keeps(p,worn,next); worn.bonus=41; assert PhantomEquipment.keeps(p,worn,next); worn.bonus=24;
        // Аугментация и атрибут — ещё 10 и 15 % форы.
        worn.aug=true; assert !PhantomEquipment.keeps(p,worn,next); worn.element=new Object(); assert PhantomEquipment.keeps(p,worn,next); worn.aug=false; worn.element=null;
        // Точёное того же грейда — никогда; геройское и клановое — тоже.
        assert PhantomEquipment.keeps(p,worn,better) && !PhantomEquipment.better(p,worn,better);
        worn.hero=true; assert PhantomEquipment.keeps(p,worn,next); worn.hero=false; worn.loan=true; assert PhantomEquipment.keeps(p,worn,next); worn.loan=false;
        // Без заточки: тот же грейд ради пары процентов не берём, ради заметной разницы берём.
        worn.enchant=worn.bonus=0;
        assert !PhantomEquipment.keeps(p,worn,next) && !PhantomEquipment.better(p,worn,same) && PhantomEquipment.better(p,worn,better);
        better.type=2; assert !PhantomEquipment.better(p,worn,better); better.type=1;
        // С прилавка — самое сильное из доступного; дороже лимита, только у NPC и уже своё не предлагается.
        Item best=gear(5,120,4,BodyPart.R_HAND), dear=gear(6,130,4,BodyPart.R_HAND), npc=gear(7,125,4,BodyPart.R_HAND); npc.npcOnly=true;
        var shop=Map.of(3,10L,4,10L,5,500L,6,5000L,7,10L);
        assert ids(p,shop).equals(List.of(5)):ids(p,shop); p.bag=best; assert ids(p,shop).equals(List.of(4)); p.bag=null;
        // Эпическую бижу не меняем и на старший грейд, обычную того же грейда — на лучшую.
        Item epic=gear(8,50,4,BodyPart.LR_EAR), ring=gear(9,60,4,BodyPart.LR_EAR), high=gear(10,90,5,BodyPart.LR_EAR); epic.special=true;
        assert PhantomEquipment.keeps(p,epic,high); p.slots[2]=epic; p.slots[3]=gear(11,40,4,BodyPart.LR_EAR);
        assert ids(p,Map.of(9,10L)).equals(List.of(9)); p.slots[3]=epic; assert ids(p,Map.of(9,10L)).isEmpty();
        // Броня: у цельного доспеха верх сравнивается со своей долей.
        Item full=gear(12,100,4,BodyPart.FULL_ARMOR), chest=gear(13,70,5,BodyPart.CHEST); full.enchant=1;
        assert !PhantomEquipment.keeps(p,full,chest); chest.attack=chest.other=60; assert PhantomEquipment.keeps(p,full,chest);
        assert !PhantomEquipment.better(p,gear(14,50,4,BodyPart.CHEST),gear(15,90,4,BodyPart.CHEST));
        PhantomHuntersConfig.HUNTER_GEAR_UPGRADES=false;
    }
    static List<Integer> ids(Player p,Map<Integer,Long> shop){return PhantomEquipment.offers(p,shop,1000).stream().map(PhantomHunterOutfit.Offer::itemId).toList();}
}
class PhantomHuntersConfig {static boolean HUNTER_GEAR_UPGRADES;}
enum Stat {POWER_ATTACK,MAGIC_ATTACK,MAGIC_DEFENCE,POWER_DEFENCE}
class Func {
    Stat key; int value;
    Func(Stat k,int v){key=k;value=v;} Stat getStat(){return key;}
    Object getApplyCond(){return null;} int getValue(){return value;}
    double calc(Player a,Player b,Object c,double d){return value;}
}
class FuncSet extends Func {FuncSet(Stat k,int v){super(k,v);}}
class FuncAdd extends Func {FuncAdd(Stat k,int v){super(k,v);}}
class FuncEnchant extends Func {FuncEnchant(Stat k,int v){super(k,v);}}
enum BodyPart {R_HAND,LR_HAND,LR_EAR,CHEST,FULL_ARMOR}
class ItemTemplate {
    static final Map<Integer,Item> all=new HashMap<>();
    BodyPart part=BodyPart.R_HAND; boolean magic,special,hero,npcOnly; int type=1,id,grade=4;
    int getId(){return id;} String getName(){return "Item "+id;} String name(){return "G"+grade;} boolean isPvpItem(){return false;}
    boolean isWeapon(){return part==BodyPart.R_HAND || part==BodyPart.LR_HAND;}
    List<Func> getStatFuncs(Item i,Player p){return ((Item)this).getStatFuncs(p);}
    BodyPart getBodyPart(){return part;} int getItemType(){return type;}
    boolean isMagicWeapon(){return magic;} boolean hasSkills(){return special;}
    boolean checkCondition(Player a,Player b,boolean msg){return true;}
    boolean isHeroItem(){return hero;} ItemTemplate getCrystalType(){return this;} int getLevel(){return grade;}
}
class Item extends ItemTemplate {
    int attack,other,bonus,enchant;boolean aug,loan,equipped;Object element;
    Item(int a,int m){attack=a;other=m;}
    List<Func> getStatFuncs(Player p){return List.of(new FuncSet(Stat.POWER_ATTACK,attack),
        new FuncSet(Stat.MAGIC_ATTACK,other),new FuncAdd(Stat.MAGIC_DEFENCE,other),new FuncAdd(Stat.POWER_DEFENCE,other),
        new FuncEnchant(Stat.POWER_ATTACK,bonus));
    }
    ItemTemplate getTemplate(){return this;}
    boolean isShadowItem(){return false;} boolean isTimeLimitedItem(){return false;}
    boolean isAugmented(){return aug;} Object getElementals(){return element;}
    int getEnchantLevel(){return enchant;} boolean isEquipped(){return equipped;}
}
class Player {
    Item[] slots=new Item[4]; Item reject,bag; Item getItemByItemId(int id){return bag!=null && bag.id==id?bag:null;}
    String getName(){return "Test";} Player getInventory(){return this;}
    Item getPaperdollItem(int i){return slots[i];}
    void unEquipItemInSlot(int i){slots[i]=null;}
    void equipItem(Item item){if(item!=reject){slots[slots[2]==null?2:3]=item;item.equipped=true;}}
}
class Inventory {static int PAPERDOLL_RHAND=0,PAPERDOLL_LHAND=1;}
class PhantomClanStock {static boolean isLoan(Player p,Item i){return i.loan;}}
class PhantomHunterOutfit {
    record Offer(int itemId,String name,long price,int count,String slot,String grade,boolean upgrade){}
    static final Set<BodyPart> JEWELS=Set.of(BodyPart.LR_EAR);
    static boolean npcOnly(ItemTemplate i){return i.npcOnly;}
    static int wornGrade(Item i){return i.grade;}
    static List<PhantomTemplate.Gear> allowedGrades(Player p,PhantomTemplate t){return List.of(new PhantomTemplate.Gear());}
    static int[] jewelSlots(BodyPart b){return new int[]{2,3};}
}
class PhantomTemplate {static class Gear {int rhand=1;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();} PhantomTemplate getTemplate(String s){return new PhantomTemplate();}}
class ItemData {static ItemData getInstance(){return new ItemData();} ItemTemplate getTemplate(int id){return ItemTemplate.all.getOrDefault(id,new Item(0,0));}}
"""

SMITH = r"""
class Check {
    static Player ready(){
        Player p=new Player(); p.put(8723,1); p.put(2130,13);return p;
    }
    static void arrive(Player p, Location target){
        assert target!=null;
        p.x=target.x;p.y=target.y;
    }
    public static void main(String[] args){
        Npc n=SpawnTable.smith;
        Merchant seller=SpawnTable.seller;
        Player p=ready();
        assert PhantomGemTrip.start(p)==null;
        PhantomHuntersConfig.HUNTER_AUGMENT=true;
        assert PhantomGemTrip.start(new Player())==null;
        p.cash=169;assert PhantomGemTrip.start(p)==null;
        p.cash=170;p.loan=true;assert PhantomGemTrip.start(p)==null;p.loan=false;
        var plan=PhantomAugment.plans(p).getFirst();
        var offer=PhantomGemShop.quote(p,seller,1,plan);
        assert offer.quantity()==7 && offer.unit()==10;
        assert !PhantomGemShop.buy(p,plan,offer);
        p.x=n.x;assert !PhantomAugment.visit(p,n,plan); // кузнец не продаёт
        p.x=seller.x;
        p.visible=false; assert !PhantomGemShop.buy(p,plan,offer);p.visible=true;
        p.capacity=false;assert !PhantomGemShop.buy(p,plan,offer);p.capacity=true;
        BuyListData.shop.price=11;assert !PhantomGemShop.buy(p,plan,offer);BuyListData.shop.price=10;
        BuyListData.shop.listed=false;assert !PhantomGemShop.buy(p,plan,offer);BuyListData.shop.listed=true;
        seller.alive=false;assert !PhantomGemShop.buy(p,plan,offer);seller.alive=true;
        p.buyFailure=true;assert !PhantomGemShop.buy(p,plan,offer);p.buyFailure=false;
        assert p.cash==170 && p.count(8723)==1 && p.count(2130)==13;

        // У магазина в Гиране ближние места закрыты из-за ГК. У первого мастера нет подхода.
        p.x=0;PhantomTownStop.outer=true;
        SpawnTable.alternate=new Npc();SpawnTable.alternate.x=2100;
        PhantomTownStop.blocked=n;
        var retry=PhantomGemTrip.start(p);
        arrive(p,retry.next(p));
        assert p.calculateDistance2D(seller)>200 && p.calculateDistance2D(seller)<=250;
        arrive(p,retry.next(p));
        assert p.calculateDistance2D(SpawnTable.alternate)<=250 && p.cash==100;
        assert retry.next(p)==null && p.weapon.aug!=null;
        PhantomTownStop.outer=false;PhantomTownStop.blocked=null;SpawnTable.alternate=null;
        p=ready();

        // По дороге изменились припасы. Приход к торговцу и к кузнецу разделены.
        p.set("L2HubTownPlan","0,47,61");
        p.x=0;var trip=PhantomGemTrip.start(p);
        assert p.stored.equals("100000,47,61");
        var first=trip.next(p);
        assert p.stores==0 && p.updates==0;
        assert p.cash==170 && p.count(2130)==13 && first.x<seller.x;
        p.put(2130,2);arrive(p,first);
        var second=trip.next(p);
        assert p.cash==120 && p.count(2130)==20 && p.count(8723)==1 && p.weapon.aug==null;
        assert second!=null && second.x>first.x;
        arrive(p,second);assert trip.next(p)==null && p.weapon.aug!=null && p.weapon.equipped;
        assert p.cash==120 && p.count(2130)==0 && p.count(8723)==0 && trip.applied();
        assert p.stores==1 && p.updates==1 && p.stored.equals("0,47,61");
        assert trip.next(p)==null && p.cash==120;
        // Из центра Гирана до лавки нужны промежуточные точки. Проход через них бесплатный.
        seller.x=5000;n.x=5250;p=ready();
        assert PhantomGemTrip.start(p,PhantomAugment.plans(p),15000)==null && p.cash==170;
        trip=PhantomGemTrip.start(p,PhantomAugment.plans(p),120000);
        for(int i=0;i<4;i++){
            Location step=trip.next(p);
            assert step!=null && p.calculateDistance2D(step)<=1500 && p.cash==170;
            arrive(p,step);
        }
        second=trip.next(p);assert p.cash==100 && second!=null && p.weapon.aug==null;
        arrive(p,second);assert trip.next(p)==null && p.weapon.aug!=null;
        seller.x=600;n.x=1200;
        // Прерывание после оплаты. В следующий раз сразу к мастеру даже без продавца.
        p=ready();trip=PhantomGemTrip.start(p);arrive(p,trip.next(p));second=trip.next(p);
        assert p.cash==100 && p.count(2130)==20 && p.stores==1;
        n.alive=false;arrive(p,second);assert trip.next(p)==null && p.count(8723)==1 && p.count(2130)==20;
        assert !trip.applied() && trip.targetId()==p.weapon.getObjectId();
        n.alive=true;seller.alive=false;p.x=0;
        trip=PhantomGemTrip.start(p);arrive(p,trip.next(p));assert p.x>seller.x;
        p.failGem=true;assert trip.next(p)==null;
        assert p.cash==100 && p.count(8723)==1 && p.count(2130)==20 && p.weapon.equipped;
        p.failGem=false;p.weapon.reject=true;plan=PhantomAugment.plans(p).getFirst();
        assert !PhantomAugment.visit(p,n,plan);
        assert p.cash==100 && p.count(8723)==1 && p.count(2130)==20 && p.weapon.equipped;
        p.weapon.reject=false;assert PhantomAugment.visit(p,n,plan);
        assert p.cash==100 && p.count(8723)==0 && p.count(2130)==0 && p.weapon.aug!=null && p.weapon.equipped;
        p.put(8723,1);p.put(2130,20);assert PhantomGemTrip.start(p)==null;
        p.put(12754,1);p.put(2130,180);
        assert PhantomAugment.visit(p,n,PhantomAugment.plans(p).getFirst()) && p.neck.equipped && p.neck.aug!=null;
        assert PhantomAugment.report(p,false).contains("с аугментацией");
        assert PhantomAugment.report(p,true).contains("Augmented jewels 1");
        assert p.count(12754)==0 && p.count(8723)==1 && p.count(2130)==0;
        // Нет торговца, нет пути, другой город, смена цены, нехватка денег на месте, другой предмет.
        p=ready();assert PhantomGemTrip.start(p)==null;seller.alive=true;
        GeoEngine.blocked=true;assert PhantomGemTrip.start(p)==null;GeoEngine.blocked=false;
        seller.town="Other";assert PhantomGemTrip.start(p)==null;seller.town="Giran";
        for(int mode=0;mode<6;mode++){
            p=ready(); trip=PhantomGemTrip.start(p);arrive(p,trip.next(p));
            if(mode==0)p.cash=169;
            if(mode==1)BuyListData.shop.price=9;
            if(mode==2)p.weapon.equipped=false;
            if(mode==3)seller.alive=false;
            if(mode==4)p.loan=true;
            if(mode==5)PhantomHuntersConfig.HUNTER_AUGMENT=false;
            assert trip.next(p)==null && p.count(2130)==13 && p.count(8723)==1 && p.cash==(mode==0?169:170);
            seller.alive=true; BuyListData.shop.price=10; PhantomHuntersConfig.HUNTER_AUGMENT=true;
        }
        // В Гиране Kiki и кузнец почти рядом. Оплата с налогом и отдельный шаг к мастеру.
        p=ready();p.cash=200;seller.tax=0.1;n.x=seller.x+134;
        p.x=seller.x;trip=PhantomGemTrip.start(p);second=trip.next(p);
        assert p.cash==123 && seller.treasury==7 && p.count(2130)==20;
        assert second!=null && p.weapon.aug==null;
        arrive(p,second);assert trip.next(p)==null && p.weapon.aug!=null;
    }
}
class Location {
    int x,y,z;String town="Giran";
    Location(){}Location(int a,int b,int c){x=a;y=b;z=c;}
    int getX(){return x;}int getY(){return y;}int getZ(){return z;}
    int getInstanceId(){return 0;}
    double calculateDistance2D(Location q){return Math.hypot(x-q.x,y-q.y);}
}
record Spawn(Npc getLastSpawn){}
class SpawnTable {
    static Npc smith=new Npc(), alternate;static Merchant seller=new Merchant();
    static {smith.x=1200;seller.x=600;seller.id=31442;}
    static SpawnTable getInstance(){return new SpawnTable();}
    List<Spawn> getSpawns(int id){return id==30298?(alternate==null?List.of(new Spawn(smith)):List.of(new Spawn(smith),new Spawn(alternate))):id==31442?List.of(new Spawn(seller)):List.of();}
}
class MapRegionData {
    static MapRegionData getInstance(){return new MapRegionData();}
    String getClosestTownName(Location at){return at.town;}
}
class Merchant extends Npc {
    long treasury;double tax;
    Merchant getMpc(){return this;}Merchant getCastle(){return this;}
    double getBaseTaxRate(){return 0;}double getCastleTaxRate(){return tax;}
    void addToTreasury(long n){treasury+=n;}
}
class BuyListData {
    static BuyListData shop=new BuyListData();boolean listed=true;long price=10;
    static BuyListData getInstance(){return shop;} BuyListData getBuyList(int id){return id==1?this:null;}
    Set<Integer> getNpcsAllowed(){return Set.of(31442);}List<BuyListData> getProducts(){return List.of(this);}
    boolean isNpcAllowed(int id){return id==31442;}int getItemId(){return 2130;}
    BuyListData getProductByItemId(int i){return listed&&i==2130?this:null;}
    long getPrice(){return price;}boolean hasLimitedStock(){return false;}
}
class PeaceZone {}
class ZoneManager {
    static ZoneManager getInstance(){return new ZoneManager();}
    PeaceZone getZone(int x,int y,int z,Class<?> type){return new PeaceZone();}
}
class PhantomRoutes { // своя проверка — test_route_memory.py
    static void follow(Object player, Object way) {}
    static void stuck(Object player) {}
}
class PhantomPath {
    static List<Location> findTown(int x,int y,int z,int tx,int ty,int tz,int instance,boolean outer){
        if(GeoEngine.blocked)return null;
        return List.of(new Location(1300,0,0),new Location(2600,0,0),new Location(3900,0,0),
                       new Location(tx,ty,tz));
    }
}
class AbstractRefinePacket {
    static final int GRADE_ACC=4,GEMSTONE_D=2130,GEMSTONE_C=2131,GEMSTONE_B=2132;
    record LifeStone(int getGrade,int getLevel){int getPlayerLevel(){return 46;}}
    static LifeStone getLifeStone(int id){return id==8723?new LifeStone(0,0):id==12754?new LifeStone(4,0):null;}
    static int getGemStoneId(Item grade){return 2130;}
    static int getGemStoneCount(Item grade,int q){return q==4?200:20;}
    static boolean isValid(Player p){return true;}
    static boolean isValid(Player p,Item t){return t.aug==null;}
    static boolean isValid(Player p,Item t,Item s){return isValid(p,t) && (t==p.weapon)==(s.id==8723);}
    static boolean isValid(Player p,Item t,Item s,Item g){return isValid(p,t,s) && g.count>=getGemStoneCount(t,getLifeStone(s.id).getGrade());}
}
class PhantomHuntersConfig {static boolean HUNTER_AUGMENT,HUNTER_TOWN_PLAN_LATER;}
class Creature extends Location {}
class Npc extends Creature {
    boolean alive=true;
    static final int INTERACTION_DISTANCE=250;int id=30298;
    int getId(){return id;} boolean isSpawned(){return alive;} boolean isDead(){return !alive;} int getInstanceId(){return 0;}
}
class Item {
    int id;long count;boolean equipped,reject; Object aug;
    Item(int i){id=i;equipped=i<2;} int getId(){return id;} int getObjectId(){return 100000+id;}
    String getName(){return "Test";} boolean isAugmented(){return aug!=null;}
    long getCount(){return count;} Item getTemplate(){return this;} Item getCrystalType(){return this;}
    int getLevel(){return 2;} int getLocationSlot(){return id;} int getBodyPart(){return id;}
    Object getAugmentation(){return aug;} boolean setAugmentation(Object a){if(reject)return false;aug=a;return true;}
    boolean isEquipped(){return equipped;}
}
class Inventory {static final int PAPERDOLL_RHAND=0,PAPERDOLL_NECK=1,PAPERDOLL_LEAR=2,PAPERDOLL_REAR=3,PAPERDOLL_LFINGER=4,PAPERDOLL_RFINGER=5;}
class Player extends Creature {
    Player getVariables(){return this;}
    String state,stored;
    boolean dirty;
    int stores,updates;
    void set(String k,String v){state=v;dirty=true;}
    void remove(String k){state=null;dirty=true;}
    boolean hasChanges(){return dirty;}
    boolean saveNow(){stored=state;dirty=false;return true;}
    void storeMe(){stores++;}
    void updateDatabase(){updates++;}
    String getString(String k,String d){return state==null?d:state;}
    int getRunSpeed(){return 125;}
    Map<Integer,Item> bag=new HashMap<>();Item weapon=put(0,1),neck=put(1,1);
    long cash=170;boolean loan,near=true,visible=true,capacity=true,failGem,buyFailure;
    Item put(int i,long n){Item t=bag.computeIfAbsent(i,Item::new);t.count+=n;return t;}
    long count(int i){return bag.get(i).count;}Player getInventory(){return this;}
    int getLevel(){return 48;} String getName(){return "Test";}boolean isInsideRadius3D(Npc n,int d){return near && calculateDistance2D(n)<=d;}
    Item getPaperdollItem(int k){Item t=bag.get(k);return t!=null&&t.equipped?t:null;}
    Item getItemByItemId(int i){return bag.get(i);}Item getItemByObjectId(int i){return bag.get(i-100000);}
    Collection<Item> getItems(){return bag.values();}
    boolean validateCapacityByItemId(int i,int n){return capacity;} boolean validateWeightByItemId(int i,int n){return capacity;}
    void unEquipItemInSlot(int k){bag.get(k).equipped=false;}
    void equipItem(Item i){i.equipped=true;}void broadcastUserInfo(){}
    boolean destroyItem(ItemProcessType type,Item i,int n,Npc npc,boolean msg){
        if((failGem&&i.id==2130)||i.count<n)return false;
        i.count-=n;return true;
    }
}
class PhantomCompat {
    static void store(Player p){p.storeMe();}
    static boolean canMoveToTarget(GeoEngine geo,int... coords){return !GeoEngine.blocked;}
    static int expertiseLevel(Player p){return 2;}
    static boolean reduceAdena(Player p,ItemProcessType t,long n,Npc npc,boolean msg){p.cash-=n;return true;}
    static void addAdena(Player p,ItemProcessType t,long n,Npc npc,boolean msg){p.cash+=n;}
    static Item addItem(Player p,ItemProcessType t,int i,int n,Npc npc){return p.buyFailure?null:p.put(i,n);}
}
class DatabaseFactoryWait implements AutoCloseable {public void close(){}}
class PhantomTownLedger {
    static Item buy(Player p,Npc n,int id,int count,long cost){
        if(p.buyFailure || p.cash<cost)return null;
        p.cash-=cost;
        return p.put(id,count);
    }
    static boolean augment(Player p,Npc n,Item t,Item s,Item g,int count,Object b){
        if(p.failGem || !t.setAugmentation(b))return false;
        s.count--;g.count-=count;return true;
    }
}
enum ItemProcessType {BUY,FEE}
class PhantomTownStop {
    interface Errand {Location next(Player p);}
    static boolean safe(Player p){return true;}
    static boolean outer;
    static Npc blocked;
    static boolean free(Player p,Npc n,Location l){
        return n!=blocked && (!outer || n.calculateDistance2D(l)>200);
    }
}
class GeoEngine {
    static boolean blocked;
    static GeoEngine getInstance(){return new GeoEngine();}
    boolean canSeeTarget(Player p,Npc n){return p.visible;}
    boolean canSeeTarget(Npc n,Location q){return true;}
    int getHeight(int x,int y,int z){return z;}
}
class PhantomHunterManager {static PhantomHunterManager getInstance(){return new PhantomHunterManager();} boolean isHunter(Player p){return true;}}
class PhantomClanStock {static boolean isLoan(Player p,Item i){return p.loan;}}
class PhantomHunterOutfit {static Set<Integer> fileIds(String... paths){return Set.of(1);}}
record PhantomWallet(long cash){static PhantomWallet budget(Player p){return new PhantomWallet(p.cash);} long market(boolean careful){return cash-100;}}
class AugmentationData {
    static AugmentationData getInstance(){return new AugmentationData();}
    Object generateRandomAugmentation(int a,int b,int c,int d,Item item){return new Object();}
}
"""
