# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запускаем разбор, отбор лавок и ответы без БД, портов, клиента и внешнего ИИ."""
import json
import os
import re
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.guest_stub import with_guests

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = Path("java/org/l2jmobius/gameserver/managers/phantom")


def source(name, cid="core"):
    return (ROOT / "phantoms" / cid / PACKAGE / f"Phantom{name}.java").read_text(encoding="utf-8")


def method(name, signature, cid="core"):
    text = source(name, cid)
    start = text.index("\t" + signature)
    return text[start:text.index("\n\t}", start) + 3]


def run_java(test, text):
    roots = list((ROOT / "runtime").glob("jdk-*"))
    if os.environ.get("JAVA_HOME"):
        roots.insert(0, Path(os.environ["JAVA_HOME"]))
    exe = "java.exe" if os.name == "nt" else "java"
    java = next((root / "bin" / exe for root in roots if (root / "bin" / exe).is_file()), None)
    if java is None:
        test.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "Check.java"
        path.write_bytes(("import java.util.*;\nimport java.util.regex.*;\nimport java.util.concurrent.atomic.*;\nimport java.util.logging.*;\n" + with_guests(text)).encode())
        result = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(path)], timeout=60,
                                encoding="utf-8", errors="replace", capture_output=True)
        test.assertEqual(result.returncode, 0, result.stdout + result.stderr)


def one_town(more=""):
    """Рынок один, в Гиране: HunterMarketTowns выключен (раздел 4.240)."""
    model = source("MarketTownModel")
    return "\n" + model[model.index("final class PhantomMarketTownModel"):] + """
class PhantomMarketTowns {
    static boolean enabled(){return false;} static boolean several(){return false;} static long fare(Object buyer,Object shop){return 0;} static long ticket(Object buyer,Object shop){return 0;} static long far,more;static long grows(Object player,Object town,long ticket){return ticket>0?more:0;}
    static PhantomMarketTownModel.Town of(Object o){return PhantomMarketTownModel.GIRAN;} static PhantomMarketTownModel.Town name(Object o){return PhantomMarketTownModel.GIRAN;}
    static String names(boolean en){return en?"Giran":"Гиран";}
    """ + more + "\n}\nclass PhantomFares{static boolean on;static boolean enabled(){return on;}}\n"


# Площадь — как было: в мире, не в копии, не дальше радиуса и на её высоте.
SQUARE = "static boolean square(WorldObject a){return a.isSpawned()&&(a.getInstanceId()==0)&&(Math.abs(a.getZ()-PhantomMarket.GIRAN_SQUARE.getZ())<250)&&(a.calculateDistance2D(PhantomMarket.GIRAN_SQUARE)<=PhantomMarket.MARKET_RANGE);}"


def deals():
    """Настоящие PhantomMarketDeals и PhantomMarketPledges для сборки одним файлом."""
    model = source("MarketPledges")
    bridge = source("MarketDeals")
    model = re.sub(r"\bQuote\b", "PhantomMarketQuery.Quote", model[model.index("final class PhantomMarketPledges"):])
    bridge = re.sub(r"\bQuote\b", "PhantomMarketQuery.Quote", bridge[bridge.index("public final class PhantomMarketDeals"):])
    return model + re.sub(r"(?<!\.)\b(Pledge|Change)\b", r"PhantomMarketPledges.\1", bridge).replace("public final class", "final class") + "\nclass PhantomRequests{static void hint(Player p){}}\n"


class MarketChatTest(unittest.TestCase):
    def test_switches(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        for key in ("HunterMarketChat", "HunterWallet", "HunterMarketGear", "HunterAugment", "HunterTownErrands"):
            s, = (s for s in table["switches"] if s.get("key") == key)
            self.assertFalse(s["bulk"])
            self.assertIn(key + " = False", ini)
            self.assertTrue(any(s["id"] in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))

    def test_offers(self):
        query = source("MarketQuery")
        chat = source("MarketChat")
        # Отложенные ответы выполняются вручную. Между выбором и ответом меняем прилавок.
        run_java(self, MARKET.replace("// NPC", method("Stores", "static void quotes("))
                 + query[query.index("record PhantomMarketQuery("):]
                 + chat[chat.index("final class PhantomMarketChat"):].replace("Quote", "PhantomMarketQuery.Quote") + deals() + one_town(SQUARE))

    def test_wallet(self):
        wallet = source("Wallet")
        sets = source("ArmorSets", "ct26_highfive")
        outfitting = "\n".join(method("HunterOutfit", sig) for sig in (
            "static boolean isUpgrade(", "static double upgradeRank(", "private static double rankForSlot(",
            "static int equipBetterDrops(", "static boolean blockedSlot(", "static BodyPart wornBodyPart(",
            "static int wornGrade("))
        run_java(self, WALLET.replace("// COMPAT", method("Compat", "static int setRank(", "ct26_highfive")
                                     + method("Compat", "static String setReport(", "ct26_highfive"))
                 .replace("// CHOICE", outfitting)
                 .replace("// MARKET", method("Market", "static Offer findGear("))
                 + sets[sets.index("final class PhantomArmorSets"):]
                 + wallet[wallet.index("final class PhantomWallet"):].replace("Want", "PhantomHunterOutfit.Want")
                 .replace("gearPhantomHunterOutfit.Want", "gearWant")
                 + one_town().replace("ticket(Object buyer,Object shop){return 0;}", "ticket(Player buyer,Player shop){return buyer.calculateDistance2D(shop)>PhantomHunterManager.MARKET_WALK?PhantomHunterOutfit.travelReserve(buyer):0;}"))


MARKET = r"""
class Check {
    static Player me;
    static void reset() {
        World.objects.clear(); PhantomStores.STORES.clear();
        ThreadPool.tasks.clear(); me = new Player(false,0,0);
    }
    static void ask(String query) {assert PhantomMarketChat.hear(me,query); ThreadPool.step();}
    public static void main(String[] args) {
        var q=PhantomMarketQuery.parse("!Куплю 300 угля по 500");
        assert q.buying() && q.count()==300 && q.matches(1870,"Coal",500);
        assert !q.matches(1870,"Coal",501) && !q.matches(1871,"Charcoal",100);
        assert PhantomMarketQuery.parse("куплю ДК перчи до 5кк").matches(5767,"Robe",5000000);
        assert !PhantomMarketQuery.parse("куплю ДК перчи").matches(5290,"Sealed",500);
        assert PhantomMarketQuery.parse("WTS EWD x5 at 10k").matches(955,"scroll",10000);
        assert !PhantomMarketQuery.parse("WTS EWD x5 at 10k").matches(955,"scroll",9999);
        assert PhantomMarketQuery.parse("WTB #955").matches(955,"scroll",1);
        assert !PhantomMarketQuery.parse("WTB Coal").matches(1871,"Charcoal",1);
        assert PhantomMarketQuery.parse("продам кожу до 100")==null;
        assert PhantomMarketQuery.parse("привет")==null;
        reset();
        assert !PhantomMarketChat.hear(me,"куплю угля");
        PhantomHuntersConfig.HUNTER_MARKET_CHAT=true;
        new Player(false,1,300); // за живых не отвечаем даже при лучшей цене
        Player small=new Player(true,100,120), full=new Player(true,500,300);
        new Player(true,501,999);
        new Player(true,400,300).instance=2;
        new Player(true,400,300).z=220;
        new Player(true,400,300).blocked=true;
        new Player(true,400,300).list.pack=true;
        new Player(true,400,300).inv.count=0;
        ask("куплю 300 угля по 500");
        assert ThreadPool.tasks.size()==2;
        assert PhantomMarketChat.hear(me,"куплю угля") && ThreadPool.tasks.size()==2;
        small.inv.count=12;
        ThreadPool.finish();
        assert me.lines.size()==2 && me.lines.get(0).contains("×300 по 500") && me.lines.get(1).contains("×12 по 100"):me.lines;
        assert me.radar==full.id && full.inv.count==300 && small.inv.count==12;
        reset();
        Player gone=new Player(true,300,50), changed=new Player(true,400,50);
        ask("куплю угля");
        gone.list.rows.clear(); changed.list.rows.get(0).price++;
        ThreadPool.finish(); assert me.lines.isEmpty() && me.radar==0;
        reset();
        gone=new Player(true,300,50);
        Player backup=new Player(true,400,50);
        ask("куплю угля");
        gone.list.rows.clear();
        ThreadPool.finish(); assert me.lines.size()==1 && me.radar==backup.id;
        reset();
        Player buyer=new Player(true,400,500); buyer.buy=true; buyer.money=1199;
        ask("продам уголь от 400"); ThreadPool.finish();
        assert me.lines.size()==1 && me.lines.get(0).contains("куплю Coal ×2 по 400") && buyer.money==1199;
        reset();
        buyer=new Player(true,500,20); buyer.buy=true; buyer.money=499;
        ask("продам уголь"); ThreadPool.finish(); assert me.lines.isEmpty();
        reset();
        Npc npc=new Npc(); PhantomStores.Store s=new PhantomStores.Store();
        PhantomStores.STORES.put(npc.id,s);
        ask("куплю уголь"); s.goods.get(0).count=3;
        ThreadPool.finish(); assert me.lines.size()==1 && me.lines.get(0).contains("×3 по 200");
        reset();
        npc=new Npc(); s=new PhantomStores.Store(); s.buying=true; PhantomStores.STORES.put(npc.id,s);
        ask("продам уголь"); s.goods.clear(); ThreadPool.finish(); assert me.lines.isEmpty();
        reset();
        new Player(true,100,10);
        ask("WTB Coal"); me.instance=1; ThreadPool.finish(); assert me.lines.isEmpty();
        reset();
        new Player(true,100,10);
        PhantomSpeech.en=true; ask("WTB Coal"); ThreadPool.finish();
        assert me.lines.get(0).contains("selling Coal ×10 at 100 adena");
    }
}
class PhantomHuntersConfig {static boolean HUNTER_MARKET_CHAT,HUNTER_MARKET_DEALS;}
class ThreadPool {
    static Queue<Runnable> tasks=new ArrayDeque<>();
    static Runnable watch; // слежение за обещаниями перезапускает само себя: тест зовёт его вручную
    static void schedule(Runnable r,long delay){if(delay==2000)watch=r;else tasks.add(r);}
    static void step(){tasks.remove().run();}
    static void finish(){while(!tasks.isEmpty())step();}
}
class World {
    static List<WorldObject> objects=new ArrayList<>();
    static Player getPlayer(int id){return findObject(id) instanceof Player p?p:null;}
    static List<Player> getPlayers(){return objects.stream().filter(Player.class::isInstance).map(Player.class::cast).toList();}
    static WorldObject findObject(int id){return objects.stream().filter(x->x.id==id).findFirst().orElse(null);}
    static <T> List<T> getVisibleObjectsInRange(Player p,Class<T> type,int d){
        return objects.stream().filter(type::isInstance).map(type::cast).toList();
    }
}
class WorldObject {
    static int last;
    int instance,z,dist=100,id=++last;
    WorldObject(){World.objects.add(this);}
    int getObjectId(){return id;} int getInstanceId(){return instance;}
    int getX(){return id;} int getY(){return 0;} int getZ(){return z;}
    String getName(){return "shop"+id;}
    boolean isDead(){return false;} boolean isSpawned(){return true;}
    double calculateDistance2D(WorldObject o){return Math.max(dist,o.dist);}
}
class PhantomMarket {static int MARKET_RANGE=2500;static WorldObject GIRAN_SQUARE=new WorldObject();}
class Npc extends WorldObject {
    int getId(){return id;} boolean isFakePlayer(){return true;} boolean isInCombat(){return false;}
}
class Player extends WorldObject {
    boolean fake,buy,blocked,closed; long money; int radar;
    List<String> lines=new ArrayList<>(); TradeList list=new TradeList(); Item inv=new Item();
    Player(boolean f,long price,long n){fake=f;list.rows.add(new TradeItem(price,n));inv.count=n;}
    boolean isOnline(){return true;} boolean isInOfflineMode(){return false;} boolean isInvisible(){return false;}
    boolean isChatBanned(){return false;} boolean getMessageRefusal(){return false;} boolean isSilenceMode(int id){return false;}
    boolean isInStoreMode(){return !closed;} long getAdena(){return money;}
    PrivateStoreType getPrivateStoreType(){return closed?PrivateStoreType.NONE:buy?PrivateStoreType.BUY:PrivateStoreType.SELL;}
    TradeList getBuyList(){return list;} TradeList getSellList(){return list;}
    Item getInventory(){return inv;}
    void sendPacket(CreatureSay s){lines.add(s.line());} void sendPacket(RadarControl r){radar=r.show()==1?0:r.x();}
    void sendMessage(String s){lines.add("sys:"+s);}
}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return p.fake;} boolean isSecret(Player p){return false;}
}
class PhantomHunterManager {
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    boolean isHunter(Player p){return p.fake;}
}
class BlockList {
    static boolean isBlocked(Player p,int id){return World.findObject(id) instanceof Player h && h.blocked;}
    static boolean isBlocked(Player p,Player h){return false;}
}
enum PrivateStoreType {NONE,BUY,SELL}
class TradeList {
    List<TradeItem> rows=new ArrayList<>(); boolean pack;
    List<TradeItem> getItems(){return rows;} boolean isPackaged(){return pack;} boolean isLocked(){return false;}
}
class TradeItem {
    long price,count; TradeItem(long p,long n){price=p;count=n;}
    long getPrice(){return price;} long getCount(){return count;} int getObjectId(){return 3;}
    int getEnchant(){return 0;} ItemTemplate getItem(){return new ItemTemplate();}
}
class ItemTemplate {int getId(){return 1870;} String getName(){return "Coal";}}
class Item extends ItemTemplate {
    long count; Item getItemByObjectId(int id){return this;}
    long getCount(){return count;} int getEnchantLevel(){return 0;}
    boolean isTradeable(){return true;} boolean isEquipped(){return false;}
}
class ItemData {
    static ItemData getInstance(){return new ItemData();}
    ItemTemplate getTemplate(int id){return new ItemTemplate();}
}
class PhantomStores {
    static final Map<Integer,Store> STORES=new HashMap<>();
    static class Good {int itemId=1870,objectId=4,enchant; long count=4,price=200;}
    static class Store {boolean buying; List<Good> goods=new ArrayList<>(List.of(new Good())); void refresh(long now){}}
    static boolean isStore(int id){return STORES.containsKey(id);}
    // NPC
    static List<Npc> keepers(){return World.objects.stream().filter(o->o instanceof Npc n&&STORES.containsKey(n.id)).map(o->(Npc)o).toList();}
}
class PhantomSpeech {static boolean en;static boolean en(){return en;}}
class PhantomCompanionManager {static void whisper(Player h,Player p,String line){p.lines.add(line);}}
enum ChatType {WHISPER}
record CreatureSay(Npc npc, ChatType t, String name,String line){}
record RadarControl(int show,int type,int x,int y,int z){}
"""

WALLET = r"""
class Check {
    public static void main(String[] args) {
        var b = new PhantomWallet.Budget(100000000,1000000,1900000,100000,5000000,20000000);
        assert b.market(true)==72000000 && b.market(false)==97000000 && b.optional()==77000000;
        assert new PhantomWallet.Budget(2,1,2,3,4,5).market(true)==0;
        Player me=new Player(), h=new Player();
        PhantomTemplate t=new PhantomTemplate();
        assert !PhantomWallet.onWhisper(me,h,t,"кошелёк");
        PhantomHuntersConfig.HUNTER_WALLET=true;
        assert !PhantomWallet.onWhisper(me,h,t,"привет");
        assert PhantomWallet.onWhisper(me,h,t,"Кошелёк?");
        assert me.reply.contains("97000000") && me.reply.contains("77000000"):me.reply;
        PhantomWallet.onWhisper(me,h,t,"оружие"); assert me.reply.contains("97000000");
        me=new Player(); PhantomWallet.onWhisper(me,h,t,"на что копишь?");
        assert me.reply.contains("Dark Crystal Gloves") && me.reply.contains("500");
        me=new Player(); PhantomWallet.onWhisper(me,h,t,"перчатки");
        assert me.reply.contains("нет грейда выше"):me.reply;
        PhantomHunterOutfit.needed=true; me=new Player(); PhantomWallet.onWhisper(me,h,t,"перчатки"); PhantomHunterOutfit.needed=false;
        assert me.reply.contains("Дальше по плану"):"копит на вещь того же грейда, а говорит, что лучше ничего нет: "+me.reply;
        // Мечта: сколько отложено, видно в кошельке, и на необязательное остаётся меньше. Покупать нечего — называет настоящую причину, почему деньги лежат.
        PhantomDreams.saving=7000000; me=new Player(); PhantomWallet.onWhisper(me,h,t,"кошелёк");
        assert me.reply.contains("на заточку 70000000. На мечту держу 7000000."):me.reply; PhantomDreams.saving=0;
        PhantomHunterOutfit.wanted=null; me=new Player(); PhantomWallet.onWhisper(me,h,t,"на что копишь?");
        assert me.reply.contains("Шмота лучше пока не купить. Держу на уровень клана: 20000000."):me.reply;
        PhantomHunterClans.held=0; PhantomDreams.brief="Остальное держу на мечту: замок."; me=new Player(); PhantomWallet.onWhisper(me,h,t,"на что копишь?");
        assert me.reply.endsWith("Остальное держу на мечту: замок."):me.reply; PhantomDreams.brief="";
        PhantomHuntersConfig.HUNTER_ENCHANT=true; PhantomEnchant.next=new Item(100,1); me=new Player(); PhantomWallet.onWhisper(me,h,t,"на что копишь?");
        assert me.reply.endsWith("Дальше точу Dark Crystal Gloves +1."):me.reply; PhantomEnchant.next=null;
        PhantomCompat.skills="Дальше точу умение."; me=new Player(); PhantomWallet.onWhisper(me,h,t,"на что копишь?");
        assert me.reply.endsWith("Дальше точу умение."):me.reply; PhantomCompat.skills="";
        me=new Player(); PhantomWallet.onWhisper(me,h,t,"на что копишь?"); assert me.reply.contains("пока не намечаются"):me.reply;
        PhantomHuntersConfig.HUNTER_ENCHANT=false; PhantomHunterClans.held=20000000; PhantomHunterOutfit.wanted=new PhantomHunterOutfit.Want(5767,1000,500);
        Item gloves=new Item(5767,50), wrong=new Item(5766,300);
        assert !PhantomHunterOutfit.isUpgrade(h,gloves);
        PhantomHuntersConfig.HUNTER_MARKET_GEAR=true;
        assert PhantomHunterOutfit.isUpgrade(h,gloves);
        assert !PhantomHunterOutfit.isUpgrade(h,wrong);
        assert PhantomWallet.canBuy(h,me,gloves,72000000);
        assert !PhantomWallet.canBuy(h,me,gloves,72000001);
        assert !PhantomWallet.fits(h,me,gloves,72000000,72000000,true);
        assert PhantomWallet.fits(h,me,gloves,71900000,72000000,true);
        assert !PhantomWallet.fits(h,me,new Item(100,1),72000000,72000000,false);
        h.inv.spare=5767; assert !PhantomWallet.canBuy(h,me,gloves,1); h.inv.spare=0;
        h.cash--; assert !PhantomWallet.canBuy(h,me,gloves,72000000); h.cash++;
        h.visible=false; assert !PhantomWallet.canBuy(h,me,gloves,1); h.visible=true;
        h.near=false; assert !PhantomWallet.canBuy(h,me,gloves,1); h.near=true;
        Item worn=h.inv.slots[4];
        worn.enchant=1; assert !PhantomHunterOutfit.isUpgrade(h,gloves); worn.enchant=0;
        worn.loan=true; assert !PhantomHunterOutfit.isUpgrade(h,gloves); worn.loan=false;
        worn.element=true; assert !PhantomHunterOutfit.isUpgrade(h,gloves); worn.element=false;
        h.inv.slots[5]=null; assert PhantomHunterOutfit.upgradeRank(h,gloves)==2; h.inv.slots[5]=new Item(5779,10);
        h.inv.slots[4]=gloves; assert !PhantomHunterOutfit.isUpgrade(h,wrong);
        assert !PhantomWallet.canBuy(h,me,gloves,1);
        assert h.cash==100000000;
        // Готовая роба. Нет места под поножи, чужой шлем не разрушит бонус.
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(388,10000));
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(547,10000));
        assert PhantomArmorSets.report(h,true).contains("complete.");
        h.inv.slots[3]=null;
        assert PhantomHunterOutfit.upgradeRank(h,new Item(512,5))==4;
        h.inv.slots[1]=null; h.inv.slots[3]=new Item(512,5);
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(365,1));
        assert PhantomHunterOutfit.upgradeRank(h,new Item(2407,1))==4;
        // Проверяем все основные слоты по очереди на тяжёлом комплекте.
        int[] ids={0,365,388,512,5765,5777,641};
        for(int i=1;i<=6;i++) h.inv.slots[i]=new Item(ids[i],1);
        for(int slot=1;slot<=6;slot++){
            Item piece=h.inv.slots[slot]; h.inv.slots[slot]=null;
            PhantomTemplate.planned=365;
            assert PhantomHunterOutfit.upgradeRank(h,piece)==(slot==6?3:4):slot;
            assert PhantomWallet.canBuy(h,me,piece,72000000);
            h.inv.spare=piece.id; assert !PhantomWallet.canBuy(h,me,piece,1); h.inv.spare=0;
            h.inv.slots[slot]=piece;
        }
        me=new Player(); PhantomWallet.onWhisper(me,h,t,"сет");
        assert me.reply.contains("бонус щита"):me.reply;
        me=new Player(); assert PhantomWallet.onWhisper(me,h,t,"аугментация?") && me.reply.equals("aug");
        h.inv.slots[6]=null; h.inv.slots[0]=new Item(101,1);
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(641,1));
        h.inv.slots[0]=null; h.inv.slots[2]=null;
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(641,1));
        h.inv.slots[3]=new Item(547,1);
        h.inv.slots[3].enchant=4;
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(512,5));
        h.inv.slots[3].enchant=0;
        h.inv.slots[5]=null;
        assert PhantomHunterOutfit.upgradeRank(h,new Item(388,100))==2;
        assert PhantomHunterOutfit.upgradeRank(h,new Item(11417,200))==2;
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(5779,1000));
        h.inv.bag=List.of(new Item(641,1),new Item(11417,1),new Item(5777,5),new Item(388,1));
        assert PhantomHunterOutfit.equipBetterDrops(h)==4;
        assert PhantomArmorSets.report(h,true).contains("Shield bonus active");
        // Комплект собран: любая его часть, и щит с бонусом. Без перчаток это просто вещи.
        for(int slot=1;slot<7;slot++)assert PhantomArmorSets.whole(h,h.inv.slots[slot]):slot;assert !PhantomArmorSets.whole(h,h.inv.slots[0]==null?new Item(101,1):h.inv.slots[0]):"оружие не часть";
        {Item part=h.inv.slots[4];h.inv.slots[4]=null;assert !PhantomArmorSets.whole(h,h.inv.slots[1]);h.inv.slots[4]=part;}
        assert PhantomHunterOutfit.equipBetterDrops(h)==0;
        // Цельный доспех снимает поножи. Проверяем побочный слот и смену типа брони.
        h.inv.slots[1]=new Item(361,1); h.inv.slots[2].loan=true;
        h.inv.slots[3]=new Item(547,1); h.inv.slots[4]=new Item(5768,1); h.inv.slots[5]=new Item(5780,1);
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(2382,1));
        h.inv.slots[2].loan=false;
        assert PhantomHunterOutfit.upgradeRank(h,new Item(2382,1))==4;
        assert !PhantomHunterOutfit.isUpgrade(h,new Item(2407,1));
        // Новый корпус в конце списка, щит первым. Покупка комплекта частями.
        h.inv.slots=new Item[7]; h.inv.slots[0]=new Item(102,1);
        h.inv.bag=List.of(new Item(641,2),new Item(388,3),new Item(512,4),new Item(365,1));
        assert PhantomHunterOutfit.equipBetterDrops(h)==3;
        assert h.inv.slots[6]==null;
        me=new Player(); PhantomWallet.onWhisper(me,h,t,"комплект");
        assert me.reply.contains("надето 3"):me.reply;
        h.inv.bag=List.of(new Item(5765,3)); assert PhantomHunterOutfit.equipBetterDrops(h)==1;
        // Последняя часть выгоднее более дорогой обычной замены. Две цены за одну вещь.
        World.shops=List.of(new Player(100,900,400),new Player(5777,20,18),new Player(5777,20,12));
        var offer=PhantomMarket.findGear(h);
        assert offer.itemId()==5777 && offer.price()==12;
        h.inv.slots[5]=new Item(5777,20);
        assert !PhantomWallet.canBuy(h,me,new Item(5777,20),12);
        assert PhantomMarket.findGear(h).itemId()==100;
        PhantomHuntersConfig.HUNTER_MARKET_GEAR=false;
        assert PhantomHunterOutfit.isUpgrade(h,new Item(547,800));
    }
}
class PhantomHuntersConfig {static boolean HUNTER_WALLET,HUNTER_MARKET_GEAR,HUNTER_GEAR_UPGRADES,HUNTER_ENCHANT;}
class PhantomEquipment {static boolean keeps(Player p,Item worn,ItemTemplate next){return worn!=null && worn.enchant>0;}}
class PhantomDreams {static boolean confides(Player a,Player b){return true;} static long saving; static String brief="";static long saving(Player p){return saving;} static String brief(Player p,PhantomTemplate t,boolean en){return brief;}}
class PhantomEnchant {static Item next;static Item next(Player p,int temper){return next;} static int temper(String n){return 0;}}
class PhantomCompat {
    static String skills="";static String skillPlan(Player p,PhantomTemplate t,boolean en){return skills;}
    static boolean keepsGear(Player p,Item worn,ItemTemplate next){return PhantomEquipment.keeps(p,worn,next);}
    static boolean MARKET_GEAR=true;
    static int expertiseLevel(Player p){return 4;}
    static void refreshExpertisePenalty(Player p){}
    static double weaponRank(Player p,Item i){return i.id==100?1:0;}
    static double jewelRank(Player p,Item i,boolean equip){return 0;}
    static String augmentReport(Player p,boolean en){return "aug";}
    // COMPAT
}
class ArmorSetData {
    static ArmorSetData getInstance(){return new ArmorSetData();}
    ArmorSet getSet(int chest){return switch(chest){
        case 2407 -> new ArmorSet(2407,0,512,5767,5779,0);
        case 365 -> new ArmorSet(365,388,512,5765,5777,641);
        case 2382 -> new ArmorSet(2382,0,547,5768,5780,0);
        default -> null;
    };}
}
record ArmorSet(int chest,int legs,int head,int gloves,int feet,int shield){
    List<Integer> getSkills(){return List.of(3535);}
    List<Integer> getShieldSkillId(){return shield==0?List.of():List.of(3550);}
    boolean containShield(int n){return shield>0 && n==shield;}
    boolean containShield(Player p){return containShield(p.inv.id(6));}
    boolean containItem(int slot,int id){return id>0 && (slot==3 && chest==365 && id==11417 ||
        id==new int[]{0,chest,legs,head,gloves,feet}[slot]);}
    boolean containAll(Player p){return containAll(chest,p.inv.id(2),p.inv.id(3),p.inv.id(4),p.inv.id(5));}
    boolean containAll(int c,int l,int h,int g,int f){return chest==c && (legs==0||legs==l) && containItem(3,h) && g==gloves && f==feet;}
}
enum Race {HUMAN,KAMAEL}
enum PrivateStoreType {SELL}
record TradeItem(Item item,long price) {int getObjectId(){return item.id;} long getPrice(){return price;}}
record TradeList(TradeItem line){boolean isPackaged(){return false;} boolean isLocked(){return false;} List<TradeItem> getItems(){return List.of(line);}}
class World {static List<Player> shops; static List<Player> getPlayers(){return shops;}}
class PhantomReputeModel {enum Kind {CRAFT, TRADE}}
class PhantomRepute {
    static boolean enabled() {return false;}
    static boolean shuns(Player customer, Player worker, PhantomReputeModel.Kind kind) {return false;}
    static long asking(Player customer, Player seller, long price) {return price;}
    static void dealt(Player keeper, Player visitor, int item, long count, long price, boolean buys) {}
}
class PhantomMarketDeals {static boolean taken(Player s,TradeList l,int object,int item,long n){return false;}}
class PhantomMarket {
    static final Player GIRAN_SQUARE=null; static int MARKET_RANGE=10000;
    static double rateFactor(){return 1;} static long priceCeiling(long price,boolean phantom,double rates){return price;}
    record Offer(int storeId,int objectId,int itemId,long count,long price,String name,boolean sale){}
    // MARKET
}
class Player {
    static int last;
    int id=++last; String reply; boolean visible=true,near=true; long cash=100000000;
    Inventory inv=new Inventory(); Inventory getInventory(){return inv;}
    Player(){}
    Player(int i,int base,long price){inv.line=new TradeItem(new Item(i,base),price);}
    TradeList getSellList(){return new TradeList(inv.line);} PrivateStoreType getPrivateStoreType(){return PrivateStoreType.SELL;}
    String getName(){return "Hunter";} Race getRace(){return Race.HUMAN;} void broadcastUserInfo(){}
    int getObjectId(){return id;} long getAdena(){return cash;}
    double calculateDistance2D(Player p){return 5000;}
    int getInstanceId(){return 0;} boolean isInsideRadius3D(Player p,int d){return near;}
    boolean isOnline(){return true;} boolean isInOfflineMode(){return false;} boolean getMessageRefusal(){return false;}
    boolean isChatBanned(){return false;} boolean isSilenceMode(int id){return false;}
}
class Inventory {
    static final int PAPERDOLL_RHAND=0,PAPERDOLL_CHEST=1,PAPERDOLL_LEGS=2,PAPERDOLL_HEAD=3,
        PAPERDOLL_GLOVES=4,PAPERDOLL_FEET=5,PAPERDOLL_LHAND=6;
    Item[] slots={null,new Item(2407,1),null,new Item(512,1),new Item(1234,100),new Item(5779,1),null};
    Item getPaperdollItem(int slot){return slots[slot];}
    int spare;
    int id(int slot){return slots[slot]==null?0:slots[slot].id;}
    List<Item> bag=List.of(); TradeItem line;
    Item getItemByObjectId(int id){return line.item();}
    List<Item> getItems(){return bag;}
    void equipItem(Item i){slots[i.part.slot]=i;i.equipped=true;}
    Item getItemByItemId(int id){return spare==id?new Item(id,1):null;}
}
enum ArmorType {HEAVY,MAGIC,NONE}
enum Grade {A; int getLevel(){return 4;}}
enum BodyPart {
    R_HAND(0),LR_HAND(0),CHEST(1),FULL_ARMOR(1),LEGS(2),HEAD(3),GLOVES(4),FEET(5),L_HAND(6);
    final int slot; BodyPart(int s){slot=s;} static int getPaperdollIndex(BodyPart p){return p.slot;}
}
class ItemTemplate {
    int id,price; BodyPart part;
    ItemTemplate(int i,int p){id=i;price=p;part=switch(i){
        case 100,102 -> BodyPart.R_HAND; case 101 -> BodyPart.LR_HAND;
        case 361,365 -> BodyPart.CHEST; case 2407,2382 -> BodyPart.FULL_ARMOR;
        case 388 -> BodyPart.LEGS; case 547,512,11417 -> BodyPart.HEAD;
        case 5777,5779,5780 -> BodyPart.FEET; case 641 -> BodyPart.L_HAND;
        default -> BodyPart.GLOVES;
    };}
    boolean checkCondition(Player a,Player b,boolean msg){return true;}
    int getId(){return id;} String getName(){return "Dark Crystal Gloves";} BodyPart getBodyPart(){return part;}
    ArmorType getItemType(){return id==2407?ArmorType.MAGIC:part.slot==1?ArmorType.HEAVY:ArmorType.NONE;}
    int getReferencePrice(){return price;} boolean isMagicWeapon(){return false;}
    Grade getCrystalType(){return Grade.A;}
}
class Item extends ItemTemplate {
    Item(int id,int price){super(id,price);}
    boolean loan,element,equipped; int enchant;
    ItemTemplate getTemplate(){return this;} boolean isWeapon(){return part.slot==0;} boolean isEtcItem(){return false;}
    boolean isEquipped(){return equipped;} boolean isArmor(){return !isWeapon();}
    boolean isEquipable(){return true;} boolean isShadowItem(){return false;} boolean isTimeLimitedItem(){return false;}
    int getEnchantLevel(){return enchant;} boolean isAugmented(){return false;} Object getElementals(){return element?this:null;}
}
class PhantomHunterOutfit {
    static boolean npcOnly(ItemTemplate item){return false;}
    /** Лук лучнику с мечом нужнее и того же грейда. */
    static boolean needed;static boolean outranks(Player p,Item worn,ItemTemplate item){return needed||(item.getCrystalType().getLevel()>wornGrade(worn));}
    static final Set<BodyPart> JEWELS=Set.of();
    static boolean equipJewel(Player p,Item item){return false;}
    static boolean jewelUpgrade(Player p,ItemTemplate item){return false;}
    // CHOICE
    record Want(int itemId,long price,long missing){}
    static Want wanted=new Want(5767,1000,500); static Want gearWant(Player p,PhantomTemplate t,long r,List<Want> first){return wanted;}
    static long freeAdena(Player p){return 97000000;} static long professionReserve(Player p){return 1000000;}
    static long shotReserve(Player p){return 1900000;} static long travelReserve(Player p){return 100000;}
    static long weaponSupplies(Player p,Item item){return 7000000;}
    static long ammoReserve(Player p){return 5000000;}
    static List<PhantomTemplate.Gear> allowedGrades(Player p,PhantomTemplate t){return List.of(new PhantomTemplate.Gear());}
    static int itemFor(PhantomTemplate.Gear g,int slot){return 5767;}
}
class ItemData {
    static ItemData getInstance(){return new ItemData();}
    ItemTemplate getTemplate(int id){return new ItemTemplate(id,500);}
}
class HunterShopPrices {static long buyPrice(ItemTemplate i){return 500;}}
class PhantomClanStock {static boolean isLoan(Player p,Item i){return i.loan;}}
class PhantomCraftChain {static int promised(Player p){return -1;}}
class PhantomHunterClans {static long held=20000000;static long levelSaving(Player p){return held;}}
class GeoEngine {static GeoEngine getInstance(){return new GeoEngine();} boolean canSeeTarget(Player p,Player s){return p.visible;}}
class PhantomTemplate {static int planned=2407; static class Gear {int chest=planned;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();} PhantomTemplate getTemplate(String s){return new PhantomTemplate();}}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}
    boolean isPhantom(Player p){return false;} boolean isSecret(Player p){return false;}
}
class PhantomHunterManager {
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    static final int MARKET_WALK=4000, SHOP_REACH=120;
    boolean isHunter(Player p){return true;}
}
class BlockList {static boolean isBlocked(Player p,Player h){return false;}}
class PhantomSpeech {static boolean en(){return false;}}
class PhantomCompanionManager {static void whisper(Player h,Player p,String line){p.reply=line;}}
"""
