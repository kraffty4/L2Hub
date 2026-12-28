# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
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
enum WeaponType{SWORD,BOW,CROSSBOW,DUAL,BLUNT,DUALFIST}
class ItemTemplate{WeaponType type=WeaponType.SWORD;WeaponType getItemType(){return type;}final int id,slot,grade;final long price;ItemTemplate(int i,int s,int g,long p){id=i;slot=s;grade=g;price=p;}int getId(){return id;}long getReferencePrice(){return price;}boolean isHeroItem(){return false;}int getBodyPart(){return slot;}Crystal getCrystalType(){return new Crystal(grade);}String getName(){return "item"+id;}}
class ItemData{static final Map<Integer,ItemTemplate> all=new HashMap<>();static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return all.get(id);}}
class Item{final int id;boolean on,augmented;int enchant;int getEnchantLevel(){return enchant;}boolean isAugmented(){return augmented;}Item(int i){id=i;}int getId(){return id;}boolean isEquipped(){return on;}boolean isEquipable(){return true;}boolean isWeapon(){return getTemplate().slot==0;}ItemTemplate getTemplate(){return ItemData.all.get(id);}}
class BodyPart{static int getPaperdollIndex(int p){return p;}}
class Player{int level=60,cls=7;record Cls(int getId){}Cls getPlayerClass(){return new Cls(cls);}final Inventory inventory=new Inventory();long adena;PrivateStoreType store=PrivateStoreType.NONE;Inventory getInventory(){return inventory;}long getAdena(){return adena;}boolean isMageClass(){return false;}int getLevel(){return level;}PrivateStoreType getPrivateStoreType(){return store;}void broadcastUserInfo(){}
    Map<String,Boolean> vars=new HashMap<>();Map<String,Boolean> getVariables(){return vars;}Item on(int slot){return inventory.worn.get(slot);}Item bag(int id){final Item i=new Item(id);inventory.bag.add(i);return i;}void wear(int id){inventory.equipItem(bag(id));}}
class PhantomTemplate{static class Gear{final int rhand,lhand,head;Gear(int r,int l,int h){rhand=r;lhand=l;head=h;}}}
class PlayerConfig{static int MAX_FREE_TELEPORT_LEVEL=40;}
class HunterShopPrices{static boolean notForSale(ItemTemplate i){return false;}static long buyPrice(ItemTemplate i){return i.price;}}
class PhantomCompat{static boolean isCrossbow(Object t){return t==WeaponType.CROSSBOW;}static boolean reduceAdena(Player p,ItemProcessType t,long n,Player r,boolean m){if(p.adena<n)return false;p.adena-=n;return true;}static void refreshExpertisePenalty(Player p){}static int expertiseLevel(Player p){return 5;}static void addItem(Player p,ItemProcessType t,int id,long n,Object r){}}
class PhantomClassCards{static boolean on;static boolean enabled(){return on;}}
class PhantomCraftChain{static int slot=-1;static int promised(Player p){return slot;}}
"""

CHECK = r"""
class Check{
    static final int WARRIOR=1,ORC_MYSTIC=49;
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
        // Лучнику с мечом нужен лук и того же грейда (карточки классов, раздел 4.251); другой лук на лук он не меняет.
        ItemData.all.get(100).type=WeaponType.BOW;ItemData.all.put(101,new ItemTemplate(101,0,4,50));ItemData.all.put(102,new ItemTemplate(102,0,4,50));ItemData.all.get(102).type=WeaponType.BOW;
        p=new Player();p.wear(101);p.adena=60000;assert !buy(p).contains("item100"):"без ключа — как раньше";PhantomClassCards.on=true;assert buy(p).contains("item100")&&p.on(0).id==100&&buy(p).isEmpty();
        p=new Player();p.wear(101);p.bag(100);p.adena=0;buyGear(p,null,0,false,true);assert p.on(0).id==100:"лежащий в сумке лук надевает";p=new Player();p.wear(101);p.adena=10;assert gearWant(p,null,0,null).itemId()==100:"и копит на него";
        // Warrior с дуалами до сорокового: ударов под них нет, меч того же грейда нужнее. С сорокового дуалы — его оружие, а прочим и раньше годились.
        ItemData.all.get(100).type=WeaponType.SWORD;ItemData.all.get(101).type=WeaponType.DUAL;p=new Player();p.wear(101);p.cls=1;p.level=30;p.adena=10000;assert buy(p).contains("item100")&&p.on(0).id==100&&buy(p).isEmpty();
        for(int[] who:new int[][]{{1,40},{2,30},{7,30}}){p=new Player();p.wear(101);p.cls=who[0];p.level=who[1];p.adena=10000;assert !buy(p).contains("item100"):who[0]+" "+who[1];}
        ItemData.all.get(100).type=WeaponType.BOW;ItemData.all.get(101).type=WeaponType.SWORD;
        p=new Player();p.wear(102);p.adena=60000;assert !buy(p).contains("item100");PhantomClassCards.on=false;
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


ON_FOOT = r"""
class PhantomWallet{record Budget(long all){long market(boolean b){return all;}long shots(){return 0;}long ammo(){return 0;}}}
class PhantomEquipment{static boolean precious;static boolean keeps(Player p,Item old,ItemTemplate next){return precious&&old!=null;}static boolean better(Player p,Item old,ItemTemplate next){return false;}}
class PhantomHunterOutfit{static final Set<Integer> JEWELS=Set.of();static boolean blockedSlot(Player p,int s){return false;}static int[] jewelSlots(int part){return new int[0];}static long weaponSupplies(Player p,ItemTemplate i){return 0;}
    static boolean outranks(Player p,Item old,ItemTemplate next){return Check.outranks(p,old,next);}}
class Check{
    static final int WARRIOR=1,ORC_MYSTIC=49;
    static final int[] SLOTS={0},JEWEL_SLOTS={};static final String[] SLOT_NAMES={"оружие"},JEWEL_NAMES={};static final Set<Integer> GENERIC_SLOTS=Set.of();static final long UNFIT=-1;
    record Offer(int itemId,String name,long price,long count,String part,String grade,boolean afford){}
    static final List<PhantomTemplate.Gear> grades=List.of(new PhantomTemplate.Gear(100,0,0));static List<PhantomTemplate.Gear> allowedGrades(Player p,PhantomTemplate t){return grades;}static boolean blockedSlot(Player p,int s){return false;}static long buyBudget(Player p){return p.adena;}
    static int itemFor(PhantomTemplate.Gear g,int s){return g.rhand;}static int wornGrade(Item i){return i==null?-1:i.getTemplate().grade;}static int grade(int id){return 0;}static String gradeName(ItemTemplate i){return "";}static boolean isRanged(int id){return ItemData.all.get(id).type!=WeaponType.SWORD;}
    static ItemTemplate sold(Map<Integer,Long> g,ItemTemplate w,long b){return null;}static ItemTemplate soldForSlot(Map<Integer,Long> g,int s,int r,long b){return null;}static ItemTemplate[] soldJewels(Map<Integer,Long> g,int r){return new ItemTemplate[0];}static int jewelKind(int s){return 0;}
/* код */
    public static void main(String[] a){
        // Орк-мистик меняет стартовый кастет на получше того же грейда; другой класс, чуть дороже и без карточек — нет.
        for(int[] i:new int[][]{{301,106},{302,41600},{303,200}}){ItemData.all.put(i[0],new ItemTemplate(i[0],0,0,i[1]));ItemData.all.get(i[0]).type=WeaponType.DUALFIST;}
        final Player orc=new Player();orc.cls=49;orc.level=15;orc.wear(301);PhantomClassCards.on=true;assert outranks(orc,orc.on(0),ItemData.all.get(302))&&!outranks(orc,orc.on(0),ItemData.all.get(303))&&!outranks(orc,orc.on(0),ItemData.all.get(301));
        orc.cls=44;assert !outranks(orc,orc.on(0),ItemData.all.get(302));orc.cls=49;PhantomClassCards.on=false;assert !outranks(orc,orc.on(0),ItemData.all.get(302));orc.wear(302);PhantomClassCards.on=true;assert !outranks(orc,orc.on(0),ItemData.all.get(301)):"обратно не меняет";PhantomClassCards.on=false;ItemData.all.clear();
        for(int id:new int[]{100,101,102})ItemData.all.put(id,new ItemTemplate(id,0,0,590));ItemData.all.get(100).type=ItemData.all.get(102).type=WeaponType.BOW;final Map<Integer,Long> goods=Map.of(100,590L);final var wallet=new PhantomWallet.Budget(5000);
        final Player p=new Player();p.wear(101);p.adena=5000;assert buyOffers(p,null,goods).isEmpty()&&allowance(p,100,wallet)==UNFIT:"без ключа — как раньше";
        PhantomClassCards.on=true;assert buyOffers(p,null,goods).get(0).itemId()==100:"прилавок предлагает лук";assert allowance(p,100,wallet)==5000:"и кошелёк не отказывает";
        PhantomEquipment.precious=true;assert allowance(p,100,wallet)==UNFIT:"точёный меч ради лука того же грейда не снимает";PhantomEquipment.precious=false;
        final Player archer=new Player();archer.wear(102);assert buyOffers(archer,null,goods).isEmpty()&&allowance(archer,100,wallet)==UNFIT:"лук на лук не меняет";
    }
}
"""


GEAR = ("private static int weaponGrade(", "static int ammoId(Player player)", "static long ammoReserve(Player player)", "private static long ammoReserve(ItemTemplate weapon,", "private static void wearOwn(", "private static boolean needsBow(", "private static boolean needsSword(", "private static boolean needsClaws(", "static boolean outranks(", "static List<String> buyGear(", "static boolean equipBought(", "static Want gearWant(Player player, PhantomTemplate template, long professionReserve, List<Want> affordable)")

# Стенд тот же, а вещи хозяина помечены; само правило проверяет test_phantom_pilot.
HERO = CHECK[:CHECK.index("    public static void main")] + r"""
    static Player hero(int plus,long adena,boolean own){ItemData.all.get(200).type=WeaponType.SWORD;final Player p=new Player();p.wear(200);p.wear(110);p.wear(120);p.adena=adena;PhantomGuests.owners.clear();PhantomGuests.owners.add(p.on(0));p.on(0).enchant=plus;if(own)PhantomGuests.owners.add(p.bag(100));return p;}
    static long spares(Player p){return p.inventory.bag.stream().filter(i->i.id==100).count();}
    public static void main(String[] a){
        for(int[] i:new int[][]{{100,0,4},{110,1,4},{120,2,4},{200,0,3},{210,1,3},{220,2,3}})ItemData.all.put(i[0],new ItemTemplate(i[0],i[1],i[2],i[2]==4?650:300));
        PhantomGuests.hero=true;
        // В руках C, хоть простое, хоть точёное, в сумке хозяйское B: не надевает и второго не покупает, сколько бы денег ни было.
        for(int plus:new int[]{0,10})for(long adena:new long[]{0,90000}){Player p=hero(plus,adena,true);assert buy(p).isEmpty()&&p.on(0).id==200&&spares(p)==1&&p.adena==adena:plus+" "+adena+" "+p.on(0).id+" "+spares(p);assert gearWant(p,null,0,null)==null:"и не копит на неё";}
        // Своего B нет: простое C меняет на купленное, точёное не снимает и не покупает.
        Player p=hero(0,90000,false);assert buy(p).equals(List.of("item100"))&&p.on(0).id==100;p=hero(10,90000,false);assert buy(p).isEmpty()&&p.on(0).id==200&&p.adena==90000;
        // Добытое самим надевает вместо простого, вместо точёного — нет.
        p=hero(0,0,false);p.bag(100);buy(p);assert p.on(0).id==100;p=hero(10,0,false);p.bag(100);buy(p);assert p.on(0).id==200;
        // Пусто в руках — хозяйское годится.
        p=new Player();PhantomGuests.owners.add(p.bag(100));buy(p);assert p.on(0).id==100;
        // Пешка — как раньше.
        PhantomGuests.hero=false;p=hero(10,0,true);buy(p);assert p.on(0).id==100;
    }
}
class PhantomGuests{static boolean hero;static final Set<Item> owners=new HashSet<>();static boolean is(Player p){return hero;}static long purse(Player p){return p.adena;}static boolean keeps(Player p,Item i){return hero&&owners.contains(i);}
    static boolean mayReplace(Player p,Item w,ItemTemplate n){return w==null||!keeps(p,w)||(w.enchant==0&&!w.augmented&&n.grade>w.getTemplate().grade);}static boolean mayWear(Player p,Item i){final Item w=p.on(i.getTemplate().slot);return w==null||(!keeps(p,i)&&mayReplace(p,w,i.getTemplate()));}
    static boolean spare(Player p,int id){return p.inventory.bag.stream().anyMatch(i->i.id==id&&!i.on&&keeps(p,i));}static boolean mayBuy(Player p,ItemTemplate t){return !spare(p,t.id)&&mayReplace(p,p.on(t.slot),t);}}
"""


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class OrderedGear(unittest.TestCase):
    def test_no_second(self):
        code = "\n".join(method(OUTFIT, s) for s in GEAR)
        java("Check", WORLD + CHECK.replace("/* код */", code.replace("player.getVariables().set(kit, true)", "player.getVariables().put(kit, true)")))

    def test_heros_own_gear(self):
        """Герой хозяина под ИИ: из сумки хозяйское не надевает, точёное не снимает, а второй такой же вещи не покупает."""
        code = "\n".join(method(OUTFIT, s) for s in GEAR)
        java("Check", WORLD + HERO.replace("/* код */", code.replace("player.getVariables().set(kit, true)", "player.getVariables().put(kit, true)")))

    def test_bow_on_foot(self):
        """Кто покупает ногами (HunterTownErrands), тоже меняет меч новичка на лук: прилавок его предлагает, кошелёк не отказывает."""
        errands = (ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom/PhantomTownErrands.java").read_text(encoding="utf-8")
        code = "\n".join([method(OUTFIT, s) for s in ("private static boolean needsBow(", "private static boolean needsSword(", "private static boolean needsClaws(", "static boolean outranks(", "static List<Offer> buyOffers(Player player, PhantomTemplate template, Map<Integer, Long> goods)")]
                         + [method(errands, "private static long allowance(").replace("final BodyPart part", "final int part")])
        world = WORLD.replace("class BodyPart{", "class BodyPart{static final int FULL_ARMOR=90,LR_HAND=91;").replace("class Inventory{", "class Inventory{static final int PAPERDOLL_LEGS=3;Item getItemByItemId(int id){return null;}")
        java("Check", world + ON_FOOT.replace("/* код */", code))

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