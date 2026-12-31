# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Разгрузка полной сумки охотника. Настоящие отбор, порядок, продажа и хранение."""
import unittest

try:
    from .test_party_roles import body, method, run_java
except ImportError:
    from test_party_roles import body, method, run_java


class EmergencyBagTest(unittest.TestCase):
    def test_old_jewels(self):
        kit = body("PhantomHunterOutfit")
        methods = ("private static List<String> buyJewels(", "private static void retire(")
        run_java(self, "Check", JEWELS.replace("// KIT", "".join(method(kit, name) for name in methods)))

    def test_full_bag(self):
        kit = body("PhantomHunterOutfit")
        methods = (
            "static int bagLimit(", "static boolean bagFull(Player player)", "static boolean bagFull(Player player,",
            "static long sellCheapGoods(Player player, Map<Integer, Integer> unsold,",
            "static List<Item> storeGoods(", "static boolean junk(", "static boolean isStoreGood(",
            "static long storeMinPrice(", "private static long sell(", "interface Sale",
        )
        manager = body("PhantomHunterManager")
        bag = ("private static void rememberBag(", "private static boolean newPressure(",
               "private static boolean pressureGrew(", "private static boolean bagNeedsTown(")
        loot = body("PhantomHunterLoot")
        run_java(self, "Check", CHECK
                 .replace("// TOWN", "".join(method(manager, head) for head in bag))
                 .replace("// KIT", "".join(method(kit, name) for name in methods))
                 .replace("// KEEP", method(loot, "public static boolean keep(")
                          + method(loot, "public static boolean pressured(int")))


CHECK = r"""
import java.util.*;
class Check {
    static class Hunter {int bagAfterTown,slotsAfterTown;long loadAfterTown;}
    static final double TOWN_BAG_GROWTH=0.1;
    // TOWN
    public static void main(String[] args) {
        Player p=new Player();
        Map<Integer,Integer> misses=new HashMap<>();
        for (int i=0;i<49;i++) p.items.add(new Item(20000+i,20,0));
        for (int i=0;i<3;i++) p.items.add(new Item(20100+i,200000,0));
        Item old=new Item(20103,100000,3), upgrade=new Item(20104,110000,0);
        Item plain=new Item(20105,120000,0), reserved=new Item(20106,130000,0);
        p.items.addAll(List.of(old,upgrade,plain,reserved));
        misses.put(old.getObjectId(),1);misses.put(plain.getObjectId(),1);
        assert PhantomHunterOutfit.bagFull(p) && PhantomHunterLoot.keep(old);
        long paid=PhantomHunterOutfit.sellCheapGoods(p,misses,Set.of(reserved.getId()));
        assert p.items.contains(old):"sold enchanted gear, paid="+paid;
        assert p.items.contains(upgrade):"sold upgrade";
        assert paid==60000 && p.adena==paid && p.items.size()==55;
        assert !p.items.contains(plain) && p.items.contains(reserved);
        assert misses.containsKey(old.getObjectId()) && !misses.containsKey(plain.getObjectId());
        // Для обычной торговли старые условия отбора остаются в силе.
        assert PhantomHunterOutfit.storeGoods(p).containsAll(List.of(old,upgrade));
        // Все 80 мест заняты защищёнными вещами. Проверяем обе причины поездки на каждом тике.
        p.items.clear();
        for(int i=0;i<80;i++) p.items.add(new Item(21000+i,100000,1));
        Hunter h=new Hunter();
        assert bagNeedsTown(h,p) && newPressure(h,p);
        assert PhantomHunterOutfit.sellCheapGoods(p,misses,Set.of())==0 && p.items.size()==80;
        rememberBag(h,p);
        for(int i=0;i<1800;i++) assert !bagNeedsTown(h,p) && !newPressure(h,p);
        // Новая нехватка места после разгрузки по-прежнему видна.
        p.items.subList(60,80).clear();rememberBag(h,p);
        for(int i=0;i<9;i++) p.items.add(new Item(22000+i,100000,1));
        assert bagNeedsTown(h,p) && newPressure(h,p);
    }
}
record Item(int id,long price,int enchant) {
    int getId(){return id;} int getObjectId(){return id+100000;} int getEnchantLevel(){return enchant;}
    boolean isAugmented(){return false;} boolean isEquipped(){return false;} boolean isQuestItem(){return false;}
    boolean isTradeable(){return true;} boolean isSellable(){return true;} boolean isStackable(){return false;}
    long getCount(){return 1;} int getLocationSlot(){return 0;}
    Item getTemplate(){return this;} long getReferencePrice(){return price;}
}
enum ItemProcessType { SELL }
enum Race { HUMAN }
class Player {
    List<Item> items=new ArrayList<>();long adena;
    Race getRace(){return Race.HUMAN;} int getPrivateSellStoreLimit(){return 3;}
    int getInventoryLimit(){return 80;} int getLevel(){return 40;}
    int getNonQuestSize(){return items.size();} long getCurrentLoad(){return items.size()*10L;} long getMaxLoad(){return 1200L;}
    Player getInventory(){return this;} int getSize(){return items.size();} List<Item> getItems(){return items;}
    void unEquipItemInSlot(int slot){throw new AssertionError();}
    boolean destroyItem(ItemProcessType type,Item i,Player p,boolean send){return items.remove(i);}
}
class PhantomCompat {
    static boolean catacombStock(int id){return false;}
    static void addAdena(Player p,ItemProcessType type,long n,Player who,boolean send){p.adena+=n;}
}
class PhantomHuntersConfig {
    static boolean HUNTER_AUGMENT=true;
    static TreeMap<Integer,Long> HUNTER_STORE_MIN_PRICES=new TreeMap<>(Map.of(40,20000L));
}
class PhantomClanStock { static boolean isLoan(Player p,Item i){return false;} }
class PhantomSupport { static Map<Integer,Integer> supplyNeeds(Player p){return Map.of();} }
class PhantomSummoner { static Map<Integer,Integer> crystalNeeds(Player p){return Map.of();} }
class PhantomHunterLoot {
    // KEEP
}
class PhantomHunterOutfit {
    static final double BAG_FULL=0.7,BAG_ROOMY=0.6;
    static final int[] HEALING_POTIONS={},MANA_POTIONS={};
    static final ThreadLocal<Sale> COUNTER=new ThreadLocal<>();
    static boolean bound(Player p,Item i){return false;}
    static boolean isUpgrade(Player p,Item i){return i.id()==20104;}
    static int shotId(Player p){return 0;} static boolean ownShot(Player p,int id){return id==shotId(p);} static int ammoId(Player p){return 0;}
    // KIT
}
"""


JEWELS = r"""
import java.util.*;
class Check {
    static final int[] JEWEL_SLOTS={1};
    static int jewel(int grade,int slot){return 637;}
    static long sell(Player p,Item i){assert !i.isEquipped();p.sold.add(i);return 100;}
    // KIT
    public static void main(String[] args){
        for(boolean keep:new boolean[]{false,true})for(int grade:new int[]{0,1}){
            PhantomHuntersConfig.HUNTER_SELL_OLD_GEAR=keep;
            Player p=new Player();
            Item old=p.worn=new Item(grade);
            assert buyJewels(p,2,0,false,false).size()==1;
            assert p.worn.getTemplate().grade()==2 && !old.isEquipped();
            boolean toMarket=keep && grade>0;
            assert p.sold.isEmpty()==toMarket:"grade="+grade+", keep="+keep+", sold="+p.sold.size();
            assert toMarket || p.sold.equals(List.of(old));
        }
    }
}
record ItemTemplate(int grade){
    ItemTemplate getCrystalType(){return this;} int getLevel(){return grade;}
    String getName(){return "ring";}
}
class Item {
    ItemTemplate template;
    boolean worn=true;
    Item(int grade){template=new ItemTemplate(grade);}
    ItemTemplate getTemplate(){return template;}
    boolean isEquipped(){return worn;} boolean isEtcItem(){return false;} boolean isTradeable(){return true;}
    boolean isAugmented(){return false;} int getEnchantLevel(){return 0;} int getId(){return 612;}
}
class ItemData {static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return new ItemTemplate(2);}}
class PhantomHuntersConfig {static boolean HUNTER_SELL_OLD_GEAR;}
class PhantomClanStock {static boolean isLoan(Player p,Item i){return false;}}
class PhantomHunterLoot {static boolean keep(Item i){return false;}}
class HunterShopPrices {static boolean notForSale(ItemTemplate t){return false;}static long buyPrice(ItemTemplate t){return 500;}}
enum ItemProcessType {REWARD,BUY}
class PhantomCompat {static boolean reduceAdena(Player p,ItemProcessType t,long amount,Player ref,boolean show){return true;}}
class Player {
    Item worn;
    List<Item> sold=new ArrayList<>();
    Player getInventory(){return this;}long getAdena(){return 10000;}
    Item getPaperdollItem(int s){return worn;}
    void unEquipItemInSlot(int s){worn.worn=false;worn=null;}
    void equipItem(Item i){worn=i;}
    Item addItem(ItemProcessType t,int id,long n,Player p,Object ref){return new Item(2);}
}
"""
