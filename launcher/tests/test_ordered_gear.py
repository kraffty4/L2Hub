"""Пешка, заказавшая вещь мастеру, не покупает такую же в магазине, а готовое из сумки надевает (docs/PHANTOMS.md, 4.204)."""
import re
import unittest
from pathlib import Path

from tests.test_free_buffs import CORE, JAVA, ROOT, java, method

OUTFIT = (CORE / "PhantomHunterOutfit.java").read_text(encoding="utf-8").replace("\r\n", "\n")

WORLD = r"""
import java.util.*;
class Inventory{static final int PAPERDOLL_RHAND=0,PAPERDOLL_LHAND=1,PAPERDOLL_HEAD=2;
    final Map<Integer,Item> worn=new HashMap<>();final List<Item> bag=new ArrayList<>();
    Item getPaperdollItem(int s){return worn.get(s);}List<Item> getAllItemsByItemId(int id){return bag.stream().filter(i->i.id==id).toList();}
    Item addItem(ItemProcessType t,int id,long n,Player p,Object r){final Item i=new Item(id);bag.add(i);return i;}void equipItem(Item i){final Item old=worn.put(i.getTemplate().slot,i);if(old!=null)old.on=false;i.on=true;}}
enum ItemProcessType{BUY,REWARD}enum PrivateStoreType{NONE,SELL}
class Crystal{final int level;Crystal(int l){level=l;}int getLevel(){return level;}}
enum WeaponType{SWORD,BOW,CROSSBOW}
class ItemTemplate{WeaponType type=WeaponType.SWORD;WeaponType getItemType(){return type;}final int id,slot,grade;final long price;ItemTemplate(int i,int s,int g,long p){id=i;slot=s;grade=g;price=p;}int getId(){return id;}boolean isHeroItem(){return false;}int getBodyPart(){return slot;}Crystal getCrystalType(){return new Crystal(grade);}String getName(){return "item"+id;}}
class ItemData{static final Map<Integer,ItemTemplate> all=new HashMap<>();static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return all.get(id);}}
class Item{final int id;boolean on,augmented;int enchant;int getEnchantLevel(){return enchant;}boolean isAugmented(){return augmented;}Item(int i){id=i;}int getId(){return id;}boolean isEquipped(){return on;}boolean isEquipable(){return true;}boolean isWeapon(){return getTemplate().slot==0;}ItemTemplate getTemplate(){return ItemData.all.get(id);}}
class BodyPart{static int getPaperdollIndex(int p){return p;}}
class Player{final Inventory inventory=new Inventory();long adena;PrivateStoreType store=PrivateStoreType.NONE;Inventory getInventory(){return inventory;}long getAdena(){return adena;}boolean isMageClass(){return false;}int getLevel(){return 60;}PrivateStoreType getPrivateStoreType(){return store;}void broadcastUserInfo(){}
    Map<String,Boolean> vars=new HashMap<>();Map<String,Boolean> getVariables(){return vars;}Item on(int slot){return inventory.worn.get(slot);}Item bag(int id){final Item i=new Item(id);inventory.bag.add(i);return i;}void wear(int id){inventory.equipItem(bag(id));}}
class PhantomTemplate{static class Gear{final int rhand,lhand,head;Gear(int r,int l,int h){rhand=r;lhand=l;head=h;}}}
class PlayerConfig{static int MAX_FREE_TELEPORT_LEVEL=40;}
class HunterShopPrices{static boolean notForSale(ItemTemplate i){return false;}static long buyPrice(ItemTemplate i){return i.price;}}
class PhantomCompat{static boolean isCrossbow(Object t){return t==WeaponType.CROSSBOW;}static boolean reduceAdena(Player p,ItemProcessType t,long n,Player r,boolean m){if(p.adena<n)return false;p.adena-=n;return true;}static void refreshExpertisePenalty(Player p){}static int expertiseLevel(Player p){return 5;}static void addItem(Player p,ItemProcessType t,int id,long n,Object r){}}
class PhantomCraftChain{static int slot=-1;static int promised(Player p){return slot;}}
"""

CHECK = r"""
class Check{
    static final int[] SLOTS={0,1,2},ARROWS={17,1341,1342,1343,1344,1345,1345,1345},BOLTS={9632,9633,9634,9635,9636,9637,9637,9637};static final int SHOT_RESERVE=0,AMMO_RESERVE=500,KIT_SHOTS=1000;
    record Want(int itemId,long price,long missing){}
    static final List<PhantomTemplate.Gear> grades=List.of(new PhantomTemplate.Gear(100,110,120),new PhantomTemplate.Gear(200,210,220));
    static List<PhantomTemplate.Gear> allowedGrades(Player p,PhantomTemplate t){return grades;}static String kitFor(Player p,List<PhantomTemplate.Gear> g){return null;}static boolean blockedSlot(Player p,int s){return false;}
    static boolean caster(Player p,PhantomTemplate.Gear g){return false;}static long travelReserve(Player p){return 0;}
    static int itemFor(PhantomTemplate.Gear g,int s){return s==0?g.rhand:s==1?g.lhand:g.head;}static int wornGrade(Item i){return i==null?-1:i.getTemplate().grade;}static int grade(int id){return ItemData.all.get(id).grade;}static long price(int id){return id==9636?20:id==1344?10:0;}static int shotId(boolean m,int g){return 1;}static boolean isRanged(int id){return ItemData.all.get(id).type!=WeaponType.SWORD;}
    static void retire(Player p,Item i){}static ItemTemplate spareWeapon(Player p,ItemTemplate t,int g){return null;}static Map<Integer,Long> townGoods(Player p){return Map.of();}static long jewels;static List<String> buyJewels(Player p,int g,long r,boolean k,boolean o){jewels=r;return List.of();}static String gradeName(int g){return "B";}
/* код */
    static Player tank(long adena){final Player p=new Player();p.adena=adena;p.wear(100);p.wear(210);return p;}
    static List<String> buy(Player p){return buyGear(p,null,0,false,false);}
    public static void main(String[] a){
        for(int[] i:new int[][]{{100,0,4},{110,1,4},{120,2,4},{200,0,3},{210,1,3},{220,2,3}})ItemData.all.put(i[0],new ItemTemplate(i[0],i[1],i[2],i[2]==4?650:300));
        Player p=tank(2000);assert buy(p).equals(List.of("item110","item120"))&&p.adena==700:"без заказа покупает как раньше";
        // Щит заказан: остальное покупает, на щит не тратится и не копит.
        PhantomCraftChain.slot=1;p=tank(2000);assert buy(p).equals(List.of("item120"))&&p.adena==1350&&p.on(1).id==210:p.adena;
        p=tank(100);final Want want=gearWant(p,null,0,null);assert want.itemId()==220:"копит на шлем, а не на второй щит "+want;
        // Заказ отменён — снова покупает.
        PhantomCraftChain.slot=-1;p=tank(100);assert gearWant(p,null,0,null).itemId()==110;
        // Выдали, а отметки уже нет (перезапуск, пати с игроком): надевает своё, адена цела — и в пустой слот тоже.
        p=tank(100);p.bag(110);assert buy(p).isEmpty()&&p.on(1).id==110&&p.adena==100;
        p=new Player();p.adena=100;p.wear(100);p.bag(110);buy(p);assert p.on(1).id==110;
        // Заказ ещё числится, а вещь уже в сумке — тоже надевает.
        PhantomCraftChain.slot=1;p=tank(100);p.bag(110);buy(p);assert p.on(1).id==110;PhantomCraftChain.slot=-1;
        // Кто покупает ногами, зовёт только стартовый набор: своё из сумки надевает и так.
        p=new Player();p.adena=100;p.wear(100);p.bag(110);assert buyGear(p,null,0,false,true).isEmpty()&&p.on(1).id==110&&p.adena==100;
        // Точёное и аугментированное ради одного грейда ногами не снимает, заточенное до безопасного — снимает.
        for(int plus:new int[]{0,3,4,9}){p=tank(100);p.on(1).enchant=plus;p.bag(110);buyGear(p,null,0,false,true);assert p.on(1).id==(plus>3?210:110):plus;}
        p=tank(100);p.on(1).augmented=true;p.bag(110);buyGear(p,null,0,false,true);assert p.on(1).id==210;
        // В сумке грейд ниже лучшего, но лучше надетого.
        p=new Player();p.wear(100);p.bag(210);p.bag(220);buy(p);assert p.on(1).id==210&&p.on(2).id==220;
        // Лавка открыта: выставленное не трогает.
        p=tank(100);p.bag(110);p.store=PrivateStoreType.SELL;buy(p);assert p.on(1).id==210;
        // При одинаковом грейде и разных ценах на стрелы и болты на арбалет пока не хватает.
        ItemData.all.get(100).type=WeaponType.CROSSBOW;
        p=new Player();p.wear(200);p.adena=5650;
        Want next=gearWant(p,null,0,null);
        assert next!=null&&next.itemId()==100&&next.missing()==5000:next;
        assert buy(p).isEmpty()&&p.on(0).id==200&&p.adena==5650;
        p.adena=10650;
        next=gearWant(p,null,0,null);
        assert next!=null&&next.itemId()==210&&next.missing()==300:next;
        assert buy(p).equals(List.of("item100"))&&p.adena==10000:p.adena;
        p.adena+=1300;
        assert buy(p).equals(List.of("item110","item120"))&&p.adena==10000&&jewels==10000:jewels;
        ItemData.all.get(100).type=WeaponType.BOW;
        p=new Player();p.wear(200);p.adena=5650;
        assert buy(p).equals(List.of("item100"))&&p.adena==5000;
    }
}
"""


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class OrderedGear(unittest.TestCase):
    def test_no_second(self):
        code = "\n".join(method(OUTFIT, s) for s in ("private static int weaponGrade(", "static int ammoId(Player player)", "static long ammoReserve(Player player)", "private static long ammoReserve(ItemTemplate weapon,", "private static void wearOwn(", "static List<String> buyGear(", "static boolean equipBought(", "static Want gearWant(Player player, PhantomTemplate template, long professionReserve, List<Want> affordable)"))
        java("Check", WORLD + CHECK.replace("/* код */", code.replace("player.getVariables().set(kit, true)", "player.getVariables().put(kit, true)")))

    def test_everyone_asks(self):
        """Рынок, склад клана и лавка тоже знают о заказе."""
        offers = method(OUTFIT, "static List<Offer> buyOffers(Player player, PhantomTemplate template, Map<Integer, Long> goods)")
        self.assertIn("PhantomCraftChain.promised(player)", offers)  # покупка ногами и по решению стратега
        self.assertIn("(slot == promised) || blockedSlot(player, slot)", offers)
        for name, call in (("PhantomMarket", "PhantomCraftChain.promised(buyer)"), ("PhantomClanStock", "PhantomCraftChain.promised(player) == slot"), ("PhantomHunterOutfit", "PhantomCraftChain.keeps(player, item)")):
            self.assertIn(call, (CORE / f"{name}.java").read_text(encoding="utf-8"), name)


class Stubs(unittest.TestCase):
    """Класс только для одной хроники и его заглушка в общем ядре: ядро зовёт обоих одинаково, иначе остальные хроники не соберутся."""

    @staticmethod
    def methods(path, public=False):
        found = set()
        for line in path.read_text(encoding="utf-8").splitlines():
            head = re.match(r"\s+(?:public |protected |private |static |final |synchronized )[^()=;]*?\b(\w+)\(([^()]*)\)", line)
            if not head or (public and "private " in line[:head.start(1)]):
                continue
            args = head[2].replace("final ", "")
            while re.search(r"<[^<>]*>", args):
                args = re.sub(r"<[^<>]*>", "", args)
            found.add((head[1], tuple(a.split()[-2].rsplit(".", 1)[-1] for a in args.split(",") if len(a.split()) > 1)))
        return found

    def test_same_heads(self):
        checked = 0
        for path in sorted((ROOT / "phantoms").glob("*/java/**/*.java")):
            chronicle, rel = path.relative_to(ROOT / "phantoms").parts[0], Path(*path.relative_to(ROOT / "phantoms").parts[1:])
            stub = ROOT / "phantoms/core" / rel
            if chronicle != "core" and stub.exists() and "аглушка" in stub.read_text(encoding="utf-8"):
                checked += 1
                with self.subTest(f"{chronicle}: {path.name}"):
                    self.assertEqual(self.methods(stub, True) - self.methods(path), set())
        self.assertGreaterEqual(checked, 5)


if __name__ == "__main__":
    unittest.main()