# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Камни Печатей и запас на погружение не превращаются в деньги на билет High Five."""
import unittest

from tests.test_hunter_market_chat import method, run_java


class CatacombStockTest(unittest.TestCase):
    def test_all_kinds_of_sale(self):
        check = CHECK.replace("//H5", method("Compat", "static boolean catacombStock(", "ct26_highfive"))
        kit = ("private static boolean bound(", "static boolean junk(", "static boolean sellOwn(",
               "private static long sell(", "private static long sellBatch(", "interface Sale", "interface BulkSale")
        check = check.replace("//KIT", "\n".join(method("HunterOutfit", sig) for sig in kit))
        check = check.replace("//KEEP", method("HunterLoot", "public static boolean keep("))
        for n, cid in enumerate(("interlude", "epilogue", "classic_tales", "ess_crow")):
            check += "\nclass Other%d {\n" % n + method("Compat", "static boolean catacombStock(", cid) + "\n}\n"
        run_java(self, check)


CHECK = r"""
import java.util.*;

class Check {
    //KIT
    static final ThreadLocal<Sale> COUNTER = new ThreadLocal<>();
    static final int[] MANA_POTIONS={}, HEALING_POTIONS={};
    static boolean ownShot(Player p, int id) {return false;}
    static int ammoId(Player p) {return 0;}

    public static void main(String[] args) {
        var protectedItems = Set.of(4679, 5575, 6360, 6361, 6362);
        for(int id=1; id<=7000; id++) {
            assert PhantomCompat.catacombStock(id) == protectedItems.contains(id);
            assert !Other0.catacombStock(id) && !Other1.catacombStock(id);
            assert !Other2.catacombStock(id) && !Other3.catacombStock(id);
        }
        for (int id : protectedItems) {
            Player p=new Player();
            Item medicine=new Item(id);
            p.bag.add(medicine);
            assert bound(p,medicine) && !junk(p,medicine);
            assert !sellOwn(p,1) && p.bag.equals(List.of(medicine)) && p.cash==0;
            assert sell(p,medicine)==0 && p.bag.equals(List.of(medicine)) && p.cash==0;
            Item a=new Item(300), b=new Item(301);
            p.bag.add(a); p.bag.add(b);
            List<Item> batch=new ArrayList<>(p.bag);
            assert sellBatch(p,batch,(who,items,counts,total)->{
                assert items.equals(List.of(a,b)) && total==40 && counts.length==2;
                assert counts[0]==2 && counts[1]==2;
                p.bag.removeAll(items);p.cash+=total;return true;
            },new HashMap<>())==40;
            assert batch.isEmpty() && p.cash==40 && p.bag.equals(List.of(medicine));
            p.bag.add(a);p.cash=0;
            assert sellOwn(p,20) && p.bag.equals(List.of(medicine)) && p.cash==20;
        }
    }
}
record Item(int id) {
    int getId(){return id;} int getObjectId(){return id;} long getCount(){return 2;}
    int getLocationSlot(){return 0;} int getEnchantLevel(){return 0;}
    boolean isAugmented(){return false;} boolean isEquipped(){return false;}
    boolean isArmor(){return false;} boolean isQuestItem(){return false;} boolean isSellable(){return true;}
    Item getTemplate(){return this;} long getReferencePrice(){return 20;}
}
class Player {
    List<Item> bag=new ArrayList<>(); long cash;
    Player getInventory(){return this;} void unEquipItemInSlot(int i){throw new AssertionError();}
    boolean destroyItem(ItemProcessType t,Item i,Player p,boolean b){return bag.remove(i);}
}
enum ItemProcessType {SELL}
class PhantomCompat {
    //H5
    static void addAdena(Player p,ItemProcessType t,long a,Player who,boolean b){p.cash+=a;}
    static boolean keepBook(Player p,Item i){return false;}
    static boolean keepStone(Item i){return false;}
}
class PhantomHunterLoot {
    //KEEP
    static List<Item> saleOrder(Player p){return List.copyOf(p.bag);}
}
class PhantomGuests {
    static long purse(Player p){return p.cash;}
    static boolean keeps(Player p,Item i){return false;}
    static boolean is(Player p){return false;}
}
class PhantomHuntersConfig {static boolean HUNTER_AUGMENT=true;}
class PhantomClassCards {static boolean stocks(Player p,int id){return false;}}
class PhantomSummoner {static Map<Integer,Long> crystalNeeds(Player p){return Map.of();}}
class PhantomSupport {static Map<Integer,Long> supplyNeeds(Player p){return Map.of();}}
class PhantomClanStock {static boolean isLoan(Player p,Item i){return false;}}
class PhantomPets {static boolean isPetItem(int id){return false;}}
class PhantomCraftOrders {static final int SKIN=-1;static boolean keepsSkins(Player p){return false;}}
class PhantomScrollStock {static boolean keeps(Player p,Item i){return false;}}
class PhantomCraftChain extends PhantomScrollStock {}
class PhantomFishing extends PhantomScrollStock {}
class PhantomRealQuests extends PhantomScrollStock {}
class PhantomCardGear extends PhantomScrollStock {}
"""
