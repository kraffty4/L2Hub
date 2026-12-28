# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Рынок не только в Гиране (раздел 4.240): где открыть второй, сколько там лавок, куда идти покупать и продавать, что отвечают лавки."""
import json
import math
import os
from pathlib import Path
import re
import sys
import unittest
from xml.etree import ElementTree as ET

from tests.test_hunter_market_chat import MARKET, ROOT, deals, method, run_java, source
from tests.test_repute import BRIDGE, bridge, model as repute_model

H5 = "ct26_highfive"
DATA = ROOT / "phantoms" / H5 / "dist/game/data/L2HubMarketTowns.xml"


def model():
    text = source("MarketTownModel")
    return "\n" + text[text.index("final class PhantomMarketTownModel"):]


def towns():
    """Настоящий PhantomMarketTowns с настоящим файлом мест, без самопроверки."""
    text = source("MarketTowns")
    text = text[text.index("final class PhantomMarketTowns"):]
    for name in ("Person", "Seat", "State", "Town"):
        text = re.sub(rf"(?<![\w.\"]){name}(?=\b)", f"PhantomMarketTownModel.{name}", text)
    return "\n" + text.replace('new File("data/L2HubMarketTowns.xml")', f"new File({json.dumps(str(DATA))})") + model()


def fares():
    text = source("MarketFares")
    return "\n" + text[text.index("final class PhantomMarketFares"):].replace("Town town", "PhantomMarketTownModel.Town town")


def trip():
    text = source("StoreTrip")
    return "\n" + re.sub(r"(?<![\w.])Town town", "PhantomMarketTownModel.Town town", text[text.index("record PhantomStoreTrip("):])


def gates(data):
    """Городские гейткиперы датапака: где стоят и куда возят за адену."""
    zones = []
    for file in (data / "zones").rglob("*.xml"):
        for zone in ET.parse(file).getroot().iter("zone"):
            if zone.get("type") == "PeaceZone":
                zones.append([(int(node.get("X")), int(node.get("Y"))) for node in zone.iter("node")])
    lists = {}
    for file in (data / "teleporters").rglob("*.xml"):
        for npc in ET.parse(file).getroot().iter("npc"):
            for one in npc.iter("teleport"):
                if one.get("type") == "NORMAL" and not one.get("name"):
                    lists[npc.get("id")] = [(int(to.get("x")), int(to.get("y")), int(to.get("feeCount") or 0)) for to in one.iter("location") if to.get("feeId") in (None, "57")]
    at = {}
    for file in (data / "spawns").rglob("*.xml"):
        for npc in ET.parse(file).getroot().iter("npc"):
            if npc.get("id") in lists and npc.get("x"):
                at.setdefault(npc.get("id"), (int(npc.get("x")), int(npc.get("y"))))
    return {npc: (*at[npc], roads) for npc, roads in lists.items() if npc in at}


# Два рынка для лавок и советчиков: в каком городе стоит, говорит поле town.
TWO = """
class PhantomMarketTowns {
    static final PhantomMarketTownModel.Town DION=new PhantomMarketTownModel.Town("dion","Дион","Дионе","Диона","Dion",20,45,19025,145245,-3107,List.of());
    static final Map<Integer,PhantomMarketTownModel.Town> AT=new HashMap<>(); static boolean two=true;
    static boolean enabled(){return true;} static boolean several(){return two;}
    static PhantomMarketTownModel.Town of(@ o){return AT.containsKey(o.getObjectId())?AT.get(o.getObjectId()):PhantomMarketTownModel.GIRAN;}
    static PhantomMarketTownModel.Town name(@ o){final var t=of(o);return t==null?PhantomMarketTownModel.GIRAN:t;}
    static boolean square(@ o){return of(o)!=null;}
    static String names(boolean en){return en?"Giran, Dion":"Гиран, Дион";}
}
"""


class MarketTownsTest(unittest.TestCase):
    def test_where_people_live(self):
        run_java(self, MODEL + model())

    def test_trade_between_towns(self):
        market = "\n".join(method("Market", head) for head in ("static Offer findGear(", "static Offer findSale(", "static double desperation(Player player, PhantomTemplate template, boolean unsoldBefore, long",
                                                              "static Order buyOrder(Player player, PhantomTemplate template)", "static Order buyOrder(Player player, PhantomTemplate template, long"))
        manager = "\n".join(method("HunterManager", head) for head in ("private static boolean goToStore(", "private PhantomStoreTrip planStore(", "private static boolean payTicket(", "static double storeFactor(", "static long storePrice(",
                                                                      "private java.util.Map<String, Integer> storesByTown("))
        run_java(self, "import java.io.File;\nimport javax.xml.parsers.DocumentBuilderFactory;\nimport org.w3c.dom.Element;\nimport org.w3c.dom.NodeList;\nimport java.util.stream.Collectors;\n"
                 + TRADE.replace("// MARKET", market).replace("// MANAGER", manager.replace("\tprivate ", "\t")) + fares() + trip() + towns())

    def test_the_gatekeeper_sets_the_price(self):
        """Цены рынков — из датапака High Five, по настоящим гейткиперам на настоящих местах."""
        servers = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
        data = servers / H5 / "server/game/data"
        if not (data / "teleporters").is_dir():
            self.skipTest("Нет датапака")
        found = gates(data)
        self.assertGreater(len(found), 15)
        rows = ",".join("new PhantomMarketFares.Gate(%d,%d,List.of(%s))" % (x, y, ",".join("new PhantomMarketFares.Road(%d,%d,%d)" % road for road in roads)) for x, y, roads in found.values())
        run_java(self, "import java.util.Calendar;\n" + PRICES.replace("// GATES", rows) + fares() + model())

    def test_stores_answer_from_another_town(self):
        query, chat = source("MarketQuery"), source("MarketChat")
        stubs = MARKET[MARKET.index("class PhantomHuntersConfig"):].replace("// NPC", method("Stores", "static void quotes(")) \
            .replace("map(type::cast).toList()", "filter(o->PhantomMarketTowns.of((WorldObject)o)==PhantomMarketTowns.of(p)).map(type::cast).toList()")
        run_java(self, CHAT + stubs + query[query.index("record PhantomMarketQuery("):] + chat[chat.index("final class PhantomMarketChat"):].replace("Quote", "PhantomMarketQuery.Quote")
                 + deals() + model() + TWO.replace("@", "WorldObject"))

    def test_advice_names_the_town(self):
        run_java(self, "import java.io.*;\nimport java.nio.charset.*;\nimport java.nio.file.*;\n" + ADVICE + BRIDGE[BRIDGE.index("class Clear"):] + repute_model() + bridge() + model() + TWO.replace("@", "Player"))

    def test_seats(self):
        """Места посчитаны: хватает, не вплотную, не на точке прилёта; города — из тех, что решил автор."""
        found = {town.get("id"): town for town in ET.parse(DATA).getroot()}
        self.assertEqual(set(found), {"gludio", "dion", "aden", "goddard", "rune"})
        spacing = int(re.search(r"STORE_SPACING = (\d+);", source("HunterManager"))[1])
        for name, town in found.items():
            center = tuple(int(town.get(k)) for k in "xyz")
            seats = [tuple(int(seat.get(k)) for k in "xyz") for seat in town]
            self.assertGreaterEqual(len(seats), 10, name)
            for i, seat in enumerate(seats):
                self.assertTrue(150 < math.dist(seat[:2], center[:2]) < 1000, (name, seat))
                self.assertLess(abs(seat[2] - center[2]), 50, (name, seat))
                self.assertTrue(all(math.dist(seat[:2], other[:2]) > spacing for other in seats[:i]), (name, seat))
            for field in ("ru", "ruIn", "ruOf", "en"):
                self.assertTrue(town.get(field), name)
            self.assertLess(int(town.get("min")), int(town.get("max")))

    def test_seats_follow_the_datapack(self):
        servers = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
        data = servers / H5 / "server/game/data"
        if not (data / "geodata").is_dir() or not any((data / "geodata").glob("*.l2j")):
            self.skipTest("Нет датапака с геодатой")
        sys.path.insert(0, str(ROOT / "tools"))
        try:
            import market_towns as mt
            import town_npcs as tn
        finally:
            sys.path.pop(0)
        # Дальше всего от подделки: каждое место заново проверяется путём, зонами и соседями. Геодата у пользователя бывает исправленной, поэтому сверяем правила, а не байты.
        geo = tn.Geo(data / "geodata")
        closed, peace, places = mt.polygons(data, "NoStoreZone"), mt.polygons(data, "PeaceZone", "TownZone"), mt.arrivals(data)
        self.assertTrue(closed and peace)
        for town in ET.parse(DATA).getroot():
            center = tuple(int(town.get(k)) for k in "xyz")
            npcs, _ = mt.neighbours(data, center)
            landing = [p for group in places.values() for p in group]
            good = 0
            for seat in town:
                x, y, z = (int(seat.get(k)) for k in "xyz")
                self.assertFalse(any(mt.inside(zone, x, y, z) for zone in closed), town.get("id"))
                self.assertTrue(any(mt.inside(zone, x, y, z) for zone in peace), town.get("id"))
                self.assertTrue(all(math.dist((x, y), p[:2]) >= mt.ARRIVAL for p in landing), town.get("id"))
                self.assertTrue(all(math.dist((x, y), p[:2]) >= mt.NPC_RANGE + mt.SELLER for p in npcs), town.get("id"))
                good += tn.check_point(geo, *center, x, y) is not None
            self.assertGreaterEqual(good, 10, town.get("id"))

    def test_tool_rules(self):
        sys.path.insert(0, str(ROOT / "tools"))
        try:
            import market_towns as mt
        finally:
            sys.path.pop(0)
        square = ("a", "NPoly", [(0, 0), (100, 0), (100, 100), (0, 100)], 0, -10, 10)
        self.assertTrue(mt.inside(square, 50, 50, 0))
        self.assertFalse(mt.inside(square, 150, 50, 0))
        self.assertFalse(mt.inside(square, 50, 50, 20))
        self.assertTrue(mt.inside(("b", "Cylinder", [(0, 0)], 50, -10, 10), 30, 30, 0))
        self.assertFalse(mt.inside(("b", "Cylinder", [(0, 0)], 50, -10, 10), 40, 40, 0))

        class Flat:
            """Ровное поле со стеной поперёк: в ней один проход."""

            def cell(self, x, y, z):
                return None if x // 16 == 10 and y // 16 != 0 else (0, 15)

        road = mt.roads(Flat(), (0, 0, 0), [(400, 200)])
        self.assertIn((10, 0), road)
        self.assertNotIn((10, 5), road)

    def test_settings_and_wiring(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "markettowns"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("HunterMarketTowns", False, [H5]))
        self.assertTrue(any("markettowns" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterMarketTowns = False\n", ini)
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        self.assertIn('config.getBoolean("HunterMarketTowns", false)', config)
        own = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf8"))["configs"]["game/config/Custom/PhantomHunters.ini"]
        self.assertEqual(own["HunterMarketTowns"], "True")
        # Рынок узнают только через PhantomMarketTowns: прямой привязки к площади Гирана в торговле не осталось.
        for name in ("Market", "MarketChat", "MarketDeals", "EnchantMarket", "Repute", "ChatFlow"):
            text = source(name).split("SelfTest")[0]
            self.assertNotRegex(text, r"calculateDistance2D\((?:PhantomMarket\.)?GIRAN_SQUARE\)", name)
        # Предел лавок один на мир: второй рынок его не поднимает.
        manager = source("HunterManager")
        self.assertIn("_freeStores = PhantomHuntersConfig.HUNTER_MAX_STORES - stores(true);", manager)
        # Файл и база — не в тике.
        control = method("MarketTowns", "static void control(")
        self.assertIn("ThreadPool.execute(PhantomMarketTowns::load)", control)
        self.assertIn("ThreadPool.execute(() -> save(after))", control)
        self.assertNotRegex(control, r"GlobalVariablesManager|FILE\b")
        self.assertIn("PhantomMarketTownsTest.start(inWorld())", manager)


MODEL = r"""
class Check {
    static final List<PhantomMarketTownModel.Town> TOWNS=List.of(town("dion",20,45,1000),town("aden",55,85,9000),town("rune",60,85,12000));
    static PhantomMarketTownModel.Town town(String id,int min,int max,int x){return new PhantomMarketTownModel.Town(id,id,id,id,id,min,max,PhantomMarketTownModel.GIRAN.x()+x,PhantomMarketTownModel.GIRAN.y(),0,List.of(new PhantomMarketTownModel.Seat(0,0,0,0)));}
    static List<PhantomMarketTownModel.Person> crowd(Object... a){final List<PhantomMarketTownModel.Person> l=new ArrayList<>();for(int i=0;i<a.length;i+=3)for(int n=0;n<(int)a[i];n++)l.add(new PhantomMarketTownModel.Person((int)a[i+1],PhantomMarketTownModel.GIRAN.x()+(int)a[i+2],PhantomMarketTownModel.GIRAN.y()));return l;}
    static final long HOUR=3600000;
    static PhantomMarketTownModel.State s=PhantomMarketTownModel.State.NONE;static long now;
    static String review(List<PhantomMarketTownModel.Person> who){now+=300000;s=PhantomMarketTownModel.review(s,PhantomMarketTownModel.count(TOWNS,who),who.size(),now);return s.town();}
    static String days(List<PhantomMarketTownModel.Person> who,long time){String at="";for(long t=0;t<time;t+=300000)at=review(who);return at;}
    public static void main(String[] a){
        // Считаются свои уровни и ближайший город; у стен Гирана — не в счёт.
        final var young=crowd(60,25,1100,30,40,0,5,70,1100,10,30,9100);
        assert PhantomMarketTownModel.count(TOWNS,young).equals(Map.of("dion",60,"aden",0,"rune",0)):PhantomMarketTownModel.count(TOWNS,young);
        // Молодой мир — Дион, но не с первого взгляда.
        assert review(young).isEmpty()&&review(young).isEmpty()&&review(young).equals("dion")&&s.since()==now;
        // Народ вырос: рынок переезжает, но не раньше двенадцати часов и не туда-сюда.
        final var old=crowd(100,75,9100,80,75,12100,20,25,1100);final long opened=now;
        while(review(old).equals("dion"))assert now-opened<13*HOUR;
        assert s.town().equals("aden")&&now-opened>=12*HOUR&&now-opened<=12*HOUR+600000:now-opened;
        // Соперник чуть больше — остаёмся; больше на четверть и дольше срока — переезд.
        assert days(crowd(80,75,9100,99,75,12100),40*HOUR).equals("aden")&&s.votes()==0;
        assert days(crowd(80,75,9100,101,75,12100),HOUR).equals("rune");
        // Всплеск на одну проверку ничего не решает.
        final var rune=crowd(20,75,9100,100,75,12100);days(rune,20*HOUR);review(old);review(old);assert review(rune).equals("rune")&&s.votes()==0;
        // Мир пуст (перезапуск, все вышли) — рынок на месте. Народ ушёл к Гирану — рынок закрылся.
        assert review(List.of()).equals("rune")&&days(crowd(5,75,0),20*HOUR).equals("rune")&&days(crowd(100,75,0),20*HOUR).isEmpty();
        // Мало людей или малая доля мира — второго рынка нет.
        s=PhantomMarketTownModel.State.NONE;assert days(crowd(14,25,1100,20,40,0),HOUR).isEmpty()&&days(crowd(20,25,1100,300,40,0),HOUR).isEmpty()&&days(crowd(40,25,1100,300,40,0),HOUR).equals("dion");
        // Перезапуск: город и срок помнит, испорченное — забывает.
        final var back=PhantomMarketTownModel.load(PhantomMarketTownModel.save(s),TOWNS);assert back.town().equals("dion")&&back.since()==s.since();
        for(String junk:List.of("","dion","dion:x","oren:5","dion:-5",":"))assert PhantomMarketTownModel.load(junk,TOWNS)==PhantomMarketTownModel.State.NONE:junk;

        // Доля: по населению, не больше 40 %, и всегда меньше, чем в Гиране.
        for(int stores=0;stores<=60;stores++)for(int here=0;here<=100;here+=5){final int q=PhantomMarketTownModel.quota(stores,here,100);assert q>=0&&q<=stores*.4&&(q==0||q<stores-q)&&(here>0||q==0):stores+" "+here+" "+q;}
        assert PhantomMarketTownModel.quota(8,36,100)==3&&PhantomMarketTownModel.quota(20,20,100)==4&&PhantomMarketTownModel.quota(8,2,100)==1&&PhantomMarketTownModel.quota(2,90,100)==0;
        // Где стоит, там и садится; мест нет — на другой; издали — кто живёт у второго рынка и по уровню.
        final var dion=TOWNS.get(0);final var giran=PhantomMarketTownModel.GIRAN;
        assert PhantomMarketTownModel.second(dion,dion,80,0,900,0,0,3,8)&&!PhantomMarketTownModel.second(dion,dion,80,0,900,3,0,3,8)&&!PhantomMarketTownModel.second(giran,dion,30,900,0,0,0,3,8)&&PhantomMarketTownModel.second(giran,dion,30,900,0,0,5,3,8);
        assert PhantomMarketTownModel.second(null,dion,30,100,900,0,0,3,8)&&!PhantomMarketTownModel.second(null,dion,60,100,900,0,0,3,8)&&!PhantomMarketTownModel.second(null,dion,30,900,100,0,0,3,8);
    }
}
"""

PRICES = r"""
class Check {
    static final List<PhantomMarketFares.Gate> GATES=List.of(// GATES
    );
    static final int[] GIRAN={82698,148638},GLUDIO={-14393,123671},DION={19025,145245},ADEN={147450,28081},GODDARD={147728,-56331},RUNE={43889,-49101};
    static void price(int[] a,int[] b,long price){final long there=PhantomMarketFares.way(GATES,a[0],a[1],b[0],b[1]),back=PhantomMarketFares.way(GATES,b[0],b[1],a[0],a[1]);assert there==price&&back==price:there+" "+back+" "+price;}
    public static void main(String[] args){
        price(GIRAN,DION,6800);price(GIRAN,GLUDIO,29000);price(GIRAN,ADEN,13000);price(GIRAN,GODDARD,63000);price(GIRAN,RUNE,59000);
        price(DION,GLUDIO,3400);price(DION,ADEN,52000);price(ADEN,GODDARD,8100);price(RUNE,GODDARD,10000);price(GIRAN,GIRAN,0);
        // Прямого телепорта нет — самая дешёвая дорога с пересадкой; дороги нет вовсе — это видно.
        final var gates=List.of(gate(0,road(20000,900),road(40000,100)),gate(20000,road(60000,50)),gate(40000,road(20000,300),road(60000,700)),gate(90000));
        assert way(gates,0,60000)==450&&way(gates,0,20000)==900&&way(gates,0,90000)==-1&&way(gates,90000,0)==-1&&way(List.of(),0,60000)==-1;
        // Скидка сервера: понедельник и вторник с восьми вечера.
        assert cheap(2026,Calendar.DECEMBER,21,20)&&cheap(2026,Calendar.DECEMBER,22,23)&&!cheap(2026,Calendar.DECEMBER,21,19)&&!cheap(2026,Calendar.DECEMBER,23,20)&&!cheap(2026,Calendar.DECEMBER,20,22);
    }
    static boolean cheap(int y,int m,int d,int h){return PhantomMarketFares.cheap(new GregorianCalendar(y,m,d,h,5));}
    static long way(List<PhantomMarketFares.Gate> gates,int x,int to){return PhantomMarketFares.way(gates,x,0,to,0);}
    static PhantomMarketFares.Road road(int x,long price){return new PhantomMarketFares.Road(x,0,price);}
    static PhantomMarketFares.Gate gate(int x,PhantomMarketFares.Road... roads){return new PhantomMarketFares.Gate(x,0,List.of(roads));}
}
class PhantomHuntersConfig{static int HUNTER_TELEPORT_FEE=15000;}
class PhantomGates{static final int RANGE=%d;static List<Npc> towns(){return List.of();}}
class Player{int getX(){return 0;}int getY(){return 0;}}
class Npc extends Player{int getId(){return 0;}}
class TeleportLocation extends Player{int getFeeId(){return 57;}long getFeeCount(){return 0;}}
class TeleportHolder{List<TeleportLocation> getLocations(){return List.of();}}
class TeleporterData{static TeleporterData getInstance(){return null;}TeleportHolder getHolder(int id,String list){return null;}}
""".replace("%d", re.search(r"RANGE = (\d+);", source("Gates"))[1])

TRADE = r"""
class Check {
    static long now=1000000;static final List<Player> field=new ArrayList<>();
    static PhantomMarketTownModel.Town at(String id){return PhantomMarketTowns.towns().stream().filter(t->t.id().equals(id)).findFirst().orElseThrow();}
    static Player shop(String id,int item,long price,boolean buy){final var t=id.equals("giran")?PhantomMarketTownModel.GIRAN:at(id);final Player p=new Player(50,t.x()+200,t.y());p.type=buy?PrivateStoreType.BUY:PrivateStoreType.SELL;p.sale=new TradeItem(item,price,10);p.adena=1000000;World.all.add(p);return p;}
    static Player pawn(int level,String id,int off){final var t=id.equals("giran")?PhantomMarketTownModel.GIRAN:at(id);final Player p=new Player(level,t.x()+off,t.y());p.adena=100000;p.goods=List.of(new Item(2000000,1));World.all.add(p);return p;}
    static void reset(){World.all.clear();PhantomHunterManager._hunters.clear();PhantomHuntersConfig.HUNTER_MAX_STORES=8;PhantomHunterManager.free=false;PhantomCraft.fee=-1;PhantomFares.on=false;PhantomFares.home=PhantomFares.giran=15000;}
    static void days(String id,int level,int count){field.clear();final var t=at(id);for(int i=0;i<count;i++)field.add(new Player(level,t.x()+5000,t.y()));for(int i=0;i<4;i++){now+=300000;PhantomMarketTowns.control(field,now);}}
    static PhantomHunterManager.Hunter sit(Player p){final var h=new PhantomHunterManager.Hunter();h.template=new PhantomTemplate(p);PhantomHunterManager._hunters.put(p.id,h);if(fly(h,p))p.type=PrivateStoreType.SELL;return h;}
    static boolean fly(PhantomHunterManager.Hunter h,Player p){final var trip=new PhantomHunterManager().planStore(h,p,now);return trip!=null&&PhantomHunterManager.goToStore(h,p,trip);}
    /** Дошла ли до лавки: с чем полетел и сколько уплатил. */
    static String went(Player p){final long had=p.adena;final var h=new PhantomHunterManager.Hunter();h.template=new PhantomTemplate(p);return fly(h,p)?h.storeKind+" "+(had-p.adena):had==p.adena?"stays":"stays, but paid "+(had-p.adena);}

    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        final int[][] towns={{82698,148638},{-14393,123671},{19025,145245},{147450,28081},{147728,-56331},{43889,-49101}};
        final long[][] prices={{0,29000,6800,13000,63000,59000},{29000,0,3400,56000,71000,53000},{6800,3400,0,52000,71000,57000},{13000,56000,52000,0,8100,37000},{63000,71000,71000,8100,0,10000},{59000,53000,57000,37000,10000,0}};
        for(int i=0;i<6;i++){final Npc gate=new Npc(i,towns[i][0]+900,towns[i][1]);PhantomGates.list.add(gate);for(int j=0;j<6;j++)if(i!=j)gate.roads.add(new TeleportLocation(towns[j][0]-900,towns[j][1],57,prices[i][j]));gate.roads.add(new TeleportLocation(towns[(i+1)%6][0],towns[(i+1)%6][1],13722,1));}
        // Ключ выключен: один Гиран, дорога даром, как раньше.
        PhantomMarketTowns.control(field,now);assert ThreadPool.tasks.isEmpty()&&!PhantomMarketTowns.several()&&PhantomMarketTowns.towns().isEmpty();
        PhantomHuntersConfig.HUNTER_MARKET_TOWNS=true;PhantomMarketTowns.control(field,now);ThreadPool.run();assert PhantomMarketTowns.towns().size()==5&&!PhantomMarketTowns.several();
        // Стоят в городе и торгуют — это ещё не «живут».
        for(int kind=0;kind<2;kind++){field.clear();for(int i=0;i<60;i++){final Player p=new Player(30,at("dion").x()+5000,at("dion").y());p.peace=kind==0;if(kind==1)p.type=PrivateStoreType.SELL;field.add(p);}for(int i=0;i<50;i++)field.add(new Player(30,PhantomMarketTownModel.GIRAN.x(),PhantomMarketTownModel.GIRAN.y()));for(int i=0;i<5;i++){now+=300000;PhantomMarketTowns.control(field,now);}assert !PhantomMarketTowns.several();}
        // Молодёжь у Диона — рынок в Дионе; решение записано.
        for(int i=0;i<2;i++){days("dion",30,60);ThreadPool.run();}
        assert PhantomMarketTowns.second()==at("dion")&&PhantomMarketTowns.names(false).equals("Гиран, Дион")&&GlobalVariablesManager.saved.startsWith("dion:")&&PhantomGlobals.names.equals(List.of("L2HubMarketTown")):PhantomMarketTowns.second();
        // Праздник собрал мир у Адена: рынок за толпой не едет и не закрывается, хоть срок ему и вышел.
        now+=13*3600000L;field.clear();for(int i=0;i<60;i++){final Player g=new Player(75,at("aden").x()+5000,at("aden").y());field.add(g);if(i<40)PhantomHunterManager.guests.add(g);}// двадцать остались качаться у Адена: по ним о мире судить нельзя
        for(int i=0;i<5;i++){now+=300000;PhantomMarketTowns.control(field,now);ThreadPool.run();}
        assert PhantomMarketTowns.second()==at("dion"):"праздник увёл рынок: "+PhantomMarketTowns.second();PhantomHunterManager.guests.clear();days("dion",30,60);ThreadPool.run();
        final var t=at("dion");final Player idle=new Player(30,t.x(),t.y());idle.peace=true;idle.z=t.z();
        assert PhantomMarketTowns.square(idle)&&PhantomMarketTowns.of(idle)==t;idle.z=t.z()+900;assert !PhantomMarketTowns.square(idle);idle.z=t.z();idle.instance=3;assert !PhantomMarketTowns.square(idle);

        // Покупка: та же вещь по той же цене — в своём городе; дальняя выгодна, только если дешевле вместе с перелётом.
        reset();final Player near=shop("dion",7,50000,false),far=shop("giran",7,45000,false);Player buyer=pawn(60,"dion",0);
        assert PhantomMarket.findGear(buyer).storeId()==near.id;far.sale.price=43100;assert PhantomMarket.findGear(buyer).storeId()==far.id:"6800, а не 15000";far.sale.price=30000;assert PhantomMarket.findGear(buyer).storeId()==far.id;
        // Ниже цены магазина, но с дорогой дороже него — не летит; даром возят новичков.
        World.all.remove(near);buyer.adena=500000;far.sale.price=95000;assert PhantomMarket.findGear(buyer)==null;PhantomHunterManager.free=true;assert PhantomMarket.findGear(buyer).storeId()==far.id;PhantomHunterManager.free=false;
        // На дорогу тоже нужны деньги.
        far.sale.price=80000;buyer.adena=86799;assert PhantomMarket.findGear(buyer)==null;buyer.adena=86800;assert PhantomMarket.findGear(buyer)!=null;
        // Бесплатный лот нельзя купить через PhantomMarket.buy. Не тратим деньги на дорогу к нему.
        far.sale.price=0;assert PhantomMarket.findGear(buyer)==null:"полетел к бесплатному лоту";
        // Лавка в городе без рынка пешек не собирает.
        reset();shop("aden",7,10,false);assert PhantomMarket.findGear(pawn(60,"aden",0))==null;

        // Продажа в скупку: выручка за вычетом дороги, и больше, чем даст торговец на месте.
        reset();final Player home=shop("dion",9,600,true),away=shop("giran",9,700,true);Player seller=pawn(60,"dion",0);seller.bag=new Item(9,10);
        assert PhantomMarket.findSale(seller).storeId()==home.id;away.sale.price=4000;assert PhantomMarket.findSale(seller).storeId()==away.id;
        // Дальняя скупка не окупает дорогу туда и обратно (6800 и 15000) — не заслоняет ближнюю.
        away.sale.price=2600;assert PhantomMarket.findSale(seller).storeId()==home.id;
        World.all.remove(home);away.sale.price=2680;assert PhantomMarket.findSale(seller)==null:"торговец на месте дал бы 5000, а тут 26800 минус дорога 21800";away.sale.price=2681;assert PhantomMarket.findSale(seller)!=null;
        seller.adena=6799;assert PhantomMarket.findSale(seller)==null:"нет денег на билет";

        reset();
        // Своя лавка. Прилетать ей из Руны в Гиран: билет 59000 и 15000 обратно. Не лучше, чем сдать торговцу, — не летит и ничего не платит.
        final Player gnome=pawn(60,"rune",0);gnome.adena=300000;
        gnome.goods=List.of(new Item(20000,1));assert went(gnome).equals("stays"):went(gnome);gnome.goods=List.of(new Item(148000,1));assert went(gnome).equals("stays"):"ровно в ноль";
        gnome.goods=List.of(new Item(148002,1));assert went(gnome).equals("GOODS 59000")&&PhantomMarketTowns.of(gnome)==PhantomMarketTownModel.GIRAN;
        // Уже на рынке, рядом с ним или возят даром — летит с чем угодно, как раньше.
        gnome.goods=List.of(new Item(20000,1));assert went(gnome).equals("ANY 0");final Player lucky=pawn(60,"rune",0);lucky.goods=gnome.goods;PhantomHunterManager.free=true;assert went(lucky).equals("ANY 0");PhantomHunterManager.free=false;
        // Не хватает на билет; нужда сбивает цену, и билет её увеличивает.
        final Player poor=pawn(60,"rune",0);poor.goods=List.of(new Item(300000,1));poor.adena=58999;assert went(poor).equals("stays")&&PhantomStoreTrip.plan(poor,new PhantomTemplate(poor),Map.of(),PhantomMarketTownModel.GIRAN,now)==null;
        poor.adena=59000;poor.missing=1;assert went(poor).equals("stays"):"за 210000 вместо 300000 дорога не окупится: "+went(poor);poor.missing=0;assert went(poor).equals("GOODS 59000")&&poor.adena==0;
        // Что в лавку не влезет, в расчёт не идёт.
        final Player many=pawn(60,"rune",0);many.slots=1;many.goods=List.of(new Item(140000,1),new Item(140000,1));assert went(many).equals("stays");many.slots=2;assert went(many).equals("GOODS 59000");
        // Мастерская летит ради работы, и товар не заставит открыть лавку вместо неё; наоборот — тоже.
        final Player smith=pawn(60,"rune",0);smith.goods=List.of(new Item(20000,1));PhantomCraft.fee=74000;assert went(smith).equals("stays");PhantomCraft.fee=74001;assert went(smith).equals("WORKSHOP 59000");PhantomCraft.fee=-1;
        final var kind=PhantomStoreTrip.Kind.GOODS;for(boolean goods:new boolean[]{true,false})assert PhantomStoreTrip.Kind.WORKSHOP.workshop(goods)&&!kind.workshop(goods)&&!PhantomStoreTrip.Kind.BUY.workshop(goods);assert PhantomStoreTrip.Kind.ANY.workshop(false);
        // Скупка: билет не съедает отложенное на вещь. Заказ до дороги есть, после — был бы пуст.
        final Player saver=pawn(60,"rune",0);saver.goods=List.of();saver.want=400000;saver.adena=230000;final var self=new PhantomTemplate(saver);
        assert PhantomMarket.buyOrder(saver,self)!=null&&PhantomMarket.buyOrder(saver,self,59000)==null&&went(saver).equals("stays"):went(saver);
        saver.adena=300000;final long promised=PhantomMarket.buyOrder(saver,self,59000).price();assert went(saver).equals("BUY 59000")&&PhantomMarket.buyOrder(saver,self).price()==promised&&promised==226000:promised;
        // Выгода скупки меньше дороги — не летит.
        final Player small=pawn(60,"rune",0);small.goods=List.of();small.want=100000;small.adena=170000;assert PhantomMarket.buyOrder(small,new PhantomTemplate(small),59000)!=null&&went(small).equals("stays");

        // Честные билеты: с рынка домой дороже, чем отсюда. Купить и остаться там ни с чем — не покупка: дома то же видно до билета.
        reset();PhantomFares.on=true;PhantomFares.home=5000;PhantomFares.giran=63000;shop("giran",7,30000,false);final Player goer=pawn(60,"goddard",0);
        goer.adena=155999;assert PhantomMarket.findGear(goer)==null:"63000 туда, 30000 за вещь, 63000 обратно";goer.adena=156000;assert PhantomMarket.findGear(goer)!=null&&PhantomWallet.given==93000:PhantomWallet.given;
        // Спот ближе к рынку, чем к дому, — отложенное на долгую дорогу освобождается. Новичку дорога ничего не стоит.
        PhantomFares.home=50000;PhantomFares.giran=1000;goer.adena=93999;assert PhantomMarket.findGear(goer)==null;goer.adena=94000;assert PhantomMarket.findGear(goer)!=null;
        goer.adena=30000;PhantomHunterManager.free=true;assert PhantomMarket.findGear(goer)!=null;PhantomHunterManager.free=false;
        // Лавка скупки: заказ на месте — тот же, что обещан дома, и не хватит на него там — билет не оплачен.
        reset();PhantomFares.on=true;PhantomFares.home=5000;PhantomFares.giran=59000;final Player hopes=pawn(60,"rune",0);hopes.goods=List.of();hopes.want=400000;final var plan=new PhantomTemplate(hopes);
        hopes.adena=317999;assert went(hopes).equals("stays"):went(hopes);hopes.adena=318000;assert went(hopes).equals("BUY 59000")&&PhantomMarket.buyOrder(hopes,plan).price()==200000;
        reset();PhantomFares.on=true;PhantomFares.home=50000;PhantomFares.giran=1000;final Player closer=pawn(60,"rune",0);closer.goods=List.of();closer.want=400000;closer.adena=260000;assert went(closer).equals("BUY 59000"):"оттуда до спота ближе";
        // Второй рынок выключен, а билеты честные: до Гирана — за ту же цену, и в счёт она идёт. Выключено и то и другое — даром и как раньше.
        reset();PhantomHuntersConfig.HUNTER_MARKET_TOWNS=false;PhantomFares.on=true;shop("giran",7,80000,false);final Player alone=pawn(60,"goddard",0);assert PhantomMarket.findGear(alone)==null:"вещь по карману, а билет к ней — нет";
        PhantomFares.on=false;assert PhantomMarket.findGear(alone)!=null;PhantomFares.on=true;
        final Player sole=pawn(60,"rune",0);sole.goods=List.of(new Item(200000,1));sole.adena=58999;assert went(sole).equals("stays"):"в долг к своей лавке не возят: "+went(sole);
        sole.adena=59000;assert went(sole).equals("GOODS 59000")&&sole.adena==0&&sole.x==PhantomMarketTownModel.GIRAN.x()+300;assert went(sole).equals("ANY 0");
        PhantomFares.on=false;final Player before=pawn(60,"rune",0);before.adena=5;assert went(before).equals("ANY 0")&&before.x==PhantomMarketTownModel.GIRAN.x()+300;PhantomHuntersConfig.HUNTER_MARKET_TOWNS=true;

        // Лавки: в сумме не больше прежнего, на втором рынке — не больше доли; место свободное, дорога оплачена.
        reset();days("dion",30,60);int fees=0;final Set<String> seats=new HashSet<>();int dion=0;
        for(int i=0;i<8;i++){final Player p=pawn(30,"dion",60);final var h=sit(p);fees+=p.adena==93200?1:p.adena==100000?0:100;if(h.storeTown.equals("dion")){dion++;assert PhantomMarketTowns.of(p)==t&&seats.add(p.x+","+p.y):"на занятое место";}}
        assert dion==3:dion;assert fees==5:"в Гиран — за 6800, у себя — даром: "+fees;
        // Стоит в Гиране — там и садится; Гиран полон — летит на второй. Не сел в Дионе — пробует там же.
        reset();final Player giran=pawn(80,"giran",0);assert sit(giran).storeTown.equals("giran")&&giran.adena==100000;
        for(int i=0;i<4;i++)sit(pawn(80,"giran",0));assert sit(pawn(80,"giran",0)).storeTown.equals("dion");
        reset();final Player again=pawn(30,"dion",0);final var h=sit(again);assert h.storeTown.equals("dion")&&h.storeTries==1;assert fly(h,again)&&h.storeTown.equals("dion")&&h.storeTries==2;

        // Мир вырос: рынок переезжает, в прежнем городе лавки ещё два часа видны.
        reset();now+=13*3600000L;days("rune",80,90);ThreadPool.run();assert PhantomMarketTowns.second()==at("rune")&&PhantomMarketTowns.of(shop("dion",7,1,false))==t;
        now+=2*3600000L;PhantomMarketTowns.control(field,now);assert PhantomMarketTowns.of(World.all.get(0))==null&&PhantomMarketTowns.names(true).equals("Giran, Rune");
        // Ключ выключили — снова один Гиран; включили — рынок там же.
        PhantomHuntersConfig.HUNTER_MARKET_TOWNS=false;assert !PhantomMarketTowns.several();PhantomMarketTowns.control(field,now);PhantomHuntersConfig.HUNTER_MARKET_TOWNS=true;assert !PhantomMarketTowns.several();now+=300000;PhantomMarketTowns.control(field,now);assert PhantomMarketTowns.second()==at("rune");
        // Народ ушёл, а нового города нет: рынок закрылся, но прежние лавки покупатели видят ещё два часа, а не до следующей проверки.
        reset();now+=13*3600000L;final Player late=shop("rune",7,1,false);days("rune",50,60);assert PhantomMarketTowns.second()==null&&PhantomMarketTowns.of(late)==at("rune");
        for(int i=0;i<20;i++){now+=300000;PhantomMarketTowns.control(field,now);assert PhantomMarketTowns.of(late)==at("rune"):"пропал через "+(i+1)*5+" минут";}
        now+=3600000;PhantomMarketTowns.control(field,now);assert PhantomMarketTowns.of(late)==null&&!PhantomMarketTowns.several();
        reset();PhantomHuntersConfig.HUNTER_MARKET_TOWNS=false;final Player plain=pawn(80,"rune",0);plain.goods=List.of();plain.adena=5;sit(plain);assert plain.x==PhantomMarketTownModel.GIRAN.x()+300&&plain.adena==5:"с выключенным ключом дорога и точка прежние";
    }
}
class PhantomHuntersConfig{static boolean HUNTER_MARKET_TOWNS,HUNTER_BUY_STORES=true,HUNTER_STORE_PRICES_FOLLOW_RATES;static int HUNTER_TELEPORT_FEE=15000,HUNTER_MAX_STORES=8;}
class ThreadPool{static final Deque<Runnable> tasks=new ArrayDeque<>();static void execute(Runnable r){tasks.add(r);}static void run(){while(!tasks.isEmpty())tasks.poll().run();}}
class Rnd{static boolean nextBoolean(){return true;}static int get(int n){return 0;}static double nextDouble(){return 0;}}
class GlobalVariablesManager{static String saved="";static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}String getString(String k,String d){return saved;}void set(String k,Object v){saved=v.toString();}void storeMe(){throw new AssertionError("вся таблица мира ради одной строки");}}
class PhantomGlobals{static final List<String> names=new ArrayList<>();static boolean save(String... all){names.addAll(List.of(all));return true;}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}int getHeight(int x,int y,int z){return z;}}
enum ZoneId{PEACE}
enum PrivateStoreType{NONE,SELL,BUY}
class WorldObject{int x,y,z,instance;int getX(){return x;}int getY(){return y;}int getZ(){return z;}int getInstanceId(){return instance;}boolean isSpawned(){return true;}double calculateDistance2D(WorldObject o){return Math.hypot(x-o.x,y-o.y);}double calculateDistance2D(Location o){return Math.hypot(x-o.x,y-o.y);}}
class Location{final int x,y,z;Location(int x,int y,int z){this.x=x;this.y=y;this.z=z;}Location(int x,int y,int z,int h){this(x,y,z);}int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
class ItemTemplate{final int id;ItemTemplate(int id){this.id=id;}int getId(){return id;}long getReferencePrice(){return id==7?100000:id>1000?id:1000;}boolean isTradeable(){return true;}String getName(){return "item";}int getBodyPart(){return 0;}}
class Item{final int id;final long n;Item(int id,long n){this.id=id;this.n=n;}int getId(){return id;}int getObjectId(){return id;}long getCount(){return n;}String getName(){return "item";}boolean isTradeable(){return true;}ItemTemplate getTemplate(){return new ItemTemplate(id);}}
class TradeItem{final int id;long price;final long n;TradeItem(int id,long price,long n){this.id=id;this.price=price;this.n=n;}long getPrice(){return price;}long getCount(){return n;}int getObjectId(){return id;}ItemTemplate getItem(){return new ItemTemplate(id);}}
class TradeList{final Player p;TradeList(Player p){this.p=p;}List<TradeItem> getItems(){return List.of(p.sale);}boolean isPackaged(){return false;}boolean isLocked(){return false;}}
class Bag{final Player p;Bag(Player p){this.p=p;}Item getItemByObjectId(int id){return new Item(id,10);}List<Item> getAllItemsByItemId(int id){return p.bag!=null&&p.bag.id==id?List.of(p.bag):List.of();}}
class Player extends WorldObject{
    static int last;final int id=++last,level;long adena;boolean peace;PrivateStoreType type=PrivateStoreType.NONE;TradeItem sale;Item bag;List<Item> goods=List.of();int slots=8;long want,missing;Player(int level,int x,int y){this.level=level;this.x=x;this.y=y;}
    int getObjectId(){return id;}int getLevel(){return level;}int getPrivateSellStoreLimit(){return slots;}String getName(){return "p"+id;}long getAdena(){return adena;}PrivateStoreType getPrivateStoreType(){return type;}boolean isInStoreMode(){return type!=PrivateStoreType.NONE;}boolean isInsideZone(ZoneId z){return peace;}
    TradeList getSellList(){return new TradeList(this);}TradeList getBuyList(){return new TradeList(this);}Bag getInventory(){return new Bag(this);}boolean isSitting(){return false;}void standUp(){}void teleToLocation(Location l,boolean r){x=l.x;y=l.y;z=l.z;}
}
class World{static final List<Player> all=new ArrayList<>();static List<Player> getPlayers(){return all;}}
class PhantomTemplate{final Player p;PhantomTemplate(Player p){this.p=p;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return true;}Player getPhantom(PhantomTemplate t){return t.p;}}
class PhantomWallet{static long given;static long market(Player p){return p.adena-(PhantomFares.on?PhantomFares.reserve(p):0);}static boolean careful(){return false;}static boolean fits(Player a,Player b,Item i,long price,long free,boolean trip){given=free;return true;}}
class BodyPart{static int getPaperdollIndex(int p){return 0;}}
class PhantomHunterOutfit{static double upgradeRank(Player p,Item i){return 2;}static boolean junk(Player p,Item i){return true;}
    record Want(int itemId,long price,long missing){} static List<Item> storeGoods(Player p){return p.goods;}static long shortfall(Player p,PhantomTemplate t){return p.missing;}
    /** Копит на вещь за want, на дорогу домой держит сколько надо: без честных билетов — 15000. */
    static Want want(Player p,PhantomTemplate t){return p.want==0?null:new Want((int)p.want,p.want,p.want-(p.adena-PhantomFares.reserve(p)));}}
class ItemData{static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return new ItemTemplate(id);}}
class PhantomCraftOrders{static PhantomMarket.Order buyOrder(Player p,long spent){return null;}}
class PhantomScarcity{static PhantomMarket.Order buyOrder(Player p,long spent){return null;}static long price(int item,long price){return price;}}
class PhantomCraft{static long fee=-1;static boolean canOpenWorkshop(Player p){return fee>=0;}static long averageFee(Player p){return fee;}}
class PhantomScrollStock{record Lot(Item item,long count,long price){}static Lot offer(Player p,long now){return null;}}
class Npc extends WorldObject{final int id;final List<TeleportLocation> roads=new ArrayList<>();Npc(int id,int x,int y){this.id=id;this.x=x;this.y=y;}int getId(){return id;}}
/** Ключ HunterRealFares выключен — назад по одной цене; включён — из Гирана и из своего города по-разному. */
class PhantomFares{static boolean on;static long home=15000,giran=15000;static boolean enabled(){return on;}static long back(Player p,int x,int y){return !on?PhantomHuntersConfig.HUNTER_TELEPORT_FEE:Math.hypot(x-PhantomMarketTownModel.GIRAN.x(),y-PhantomMarketTownModel.GIRAN.y())<5000?giran:home;}static long reserve(Player p){return PhantomHunterManager.free?0:back(p,p.x,p.y);}}
class PhantomGates{static final int RANGE=7000;static final List<Npc> list=new ArrayList<>();static List<Npc> towns(){return list;}}
class TeleportLocation extends Location{final int item;final long fee;TeleportLocation(int x,int y,int item,long fee){super(x,y,0);this.item=item;this.fee=fee;}int getFeeId(){return item;}long getFeeCount(){return fee;}}
class TeleportHolder{final Npc npc;TeleportHolder(Npc npc){this.npc=npc;}List<TeleportLocation> getLocations(){return npc.roads;}}
class TeleporterData{static TeleporterData getInstance(){return new TeleporterData();}TeleportHolder getHolder(int id,String list){return new TeleportHolder(PhantomGates.list.get(id));}}
/** Дневной час: вечерняя скидка гейткиперов в счёт не вмешивается. */
class Calendar{static final int DAY_OF_WEEK=0,HOUR_OF_DAY=1,MONDAY=2,TUESDAY=3;static Calendar getInstance(){return new Calendar();}int get(int what){return 12;}}
enum ItemProcessType{FEE}
class PhantomCompat{static boolean reduceAdena(Player p,ItemProcessType t,long n,Player by,boolean m){assert n<=p.adena;p.adena-=n;return true;}}
class PhantomCraftChain{static int promised(Player p){return -1;}}
class PhantomReputeModel{enum Kind{CRAFT,TRADE}}
class PhantomRepute{static boolean enabled(){return false;}static boolean shuns(Player a,Player b,PhantomReputeModel.Kind k){return false;}static long asking(Player a,Player b,long price){return price;}}
class PhantomMarketDeals{static boolean taken(Player s,TradeList l,int object,int item,long n){return false;}}
class PhantomMarket{
    static final int MARKET_RANGE=2500;static double rateFactor(){return 1;}static double priceCeiling(long price,boolean phantom,double rates){return price;}
    record Offer(int storeId,int objectId,int itemId,long count,long price,String name,boolean sale){}
    record Order(int itemId,long price,long shopPrice,String name,long count){Order(int i,long p,long s,String n){this(i,p,s,n,1);}}
    static final double DESPERATION=.3,UNSOLD_DISCOUNT=.85,MIN_BUY_FACTOR=.5;static double buyFactor(PhantomTemplate t){return .7;}
    // MARKET
}
class PhantomHunterManager{
    static final int MARKET_WALK=4000,STORE_SPACING=80;static boolean free;static final Set<Player> guests=new HashSet<>();static boolean booked(Player p){return guests.contains(p);}static final Map<Integer,Hunter> _hunters=new HashMap<>();
    enum Phase{TOWN,STORE}
    static class Hunter{Phase phase=Phase.TOWN;boolean storeOpen;int storeTries;String storeTown="giran";PhantomTemplate template;PhantomStoreTrip.Kind storeKind=PhantomStoreTrip.Kind.ANY;final Map<Integer,Integer> unsold=new HashMap<>();}
    static double priceFactor(PhantomTemplate t){return 1;}
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}static boolean teleportFree(Player p){return free;}static void payTeleport(Player p){throw new AssertionError("прежняя цена");}static void stop(Player p){}static Location storePoint(){return new Location(PhantomMarketTownModel.GIRAN.x()+300,PhantomMarketTownModel.GIRAN.y(),0);}
    // MANAGER
}
"""

CHAT = r"""
class Check {
    static Player me;
    static void reset(){World.objects.clear();PhantomStores.STORES.clear();ThreadPool.tasks.clear();PhantomMarketTowns.AT.clear();PhantomMarketTowns.two=true;me=new Player(false,0,0);me.closed=true;PhantomHuntersConfig.HUNTER_MARKET_CHAT=PhantomHuntersConfig.HUNTER_MARKET_DEALS=true;}
    static Player shop(PhantomMarketTownModel.Town town,long price){final Player p=new Player(true,price,100);PhantomMarketTowns.AT.put(p.id,town);return p;}
    static void ask(String text){assert PhantomMarketChat.hear(me,text):text;ThreadPool.finish();}
    public static void main(String[] a){
        final var dion=PhantomMarketTowns.DION;final var giran=PhantomMarketTownModel.GIRAN;
        // Спросили в Дионе: отвечает своя площадь и называет город, дальний Гиран молчит, даже если дешевле.
        reset();PhantomMarketTowns.AT.put(me.id,dion);shop(dion,300);shop(giran,100);ask("куплю уголь");
        assert me.lines.size()==1&&me.lines.get(0).contains("по 300 аден, Дион /target"):me.lines;
        // Здесь такого нет — отвечает лавка другого города: как зовётся и как добраться.
        reset();PhantomMarketTowns.AT.put(me.id,dion);final Player far=shop(giran,100);far.dist=60000;ask("куплю уголь");
        assert me.lines.size()==1&&me.lines.get(0).contains("Гиран /target")&&me.lines.get(0).contains("на площади Гирана, туда возит гейткипер")&&me.radar==far.id:me.lines;
        reset();final Player other=shop(dion,100);other.dist=60000;ask("почём уголь");assert me.lines.size()==1&&me.lines.get(0).contains("Дион /target")&&me.lines.get(0).contains("на площади Диона"):me.lines;
        // Городской фейк другого рынка — тоже лавка: среди игроков его нет, а товар обычно у него.
        for(boolean buying:new boolean[]{false,true}){
            reset();PhantomMarketTowns.AT.put(me.id,dion);final Npc fake=new Npc();fake.dist=60000;PhantomMarketTowns.AT.put(fake.id,giran);final var goods=new PhantomStores.Store();goods.buying=buying;PhantomStores.STORES.put(fake.id,goods);
            ask(buying?"продам уголь":"куплю уголь");assert me.lines.size()==1&&me.lines.get(0).contains("Гиран /target")&&me.lines.get(0).contains("туда возит гейткипер")&&me.radar==fake.id:me.lines;
            me.lines.clear();ThreadPool.tasks.clear();
        }
        // Нигде нет — перечислены оба рынка. Рынок один — слова прежние.
        reset();ask("куплю уголь");assert me.lines.get(0).endsWith("никто не продаёт: Гиран, Дион."):me.lines;
        reset();PhantomMarketTowns.two=false;ask("продам уголь");assert me.lines.get(0).contains("На площади Гирана этого сейчас никто не скупает"):me.lines;
        // Спросивший не на рынке — торговый чат не отвечает, как и раньше.
        reset();PhantomMarketTowns.AT.put(me.id,null);shop(dion,100);assert !PhantomMarketChat.hear(me,"куплю уголь");
    }
}
"""

ADVICE = r"""
class Check {
    static final Path FILE=Paths.get("no-such-file");
    public static void main(String[] args) throws Exception {
        final Player me=new Player("Живой"),hunter=new Player("Hunter"),a=new Player("Alpha"),b=new Player("Gamma");hunter.phantom=a.phantom=b.phantom=true;
        a.type=b.type=PrivateStoreType.MANUFACTURE;PhantomHuntersConfig.HUNTER_REPUTE=true;World.players=new ArrayList<>(List.of(me,hunter,a,b));
        PhantomMarketTowns.AT.put(b.id,PhantomMarketTowns.DION);PhantomMarketTowns.AT.put(me.id,PhantomMarketTowns.DION);
        for(Player maker:List.of(a,b))for(int i=0;i<6;i++){final Player c=new Player("c"+maker.id+i);PhantomRepute.crafted(UUID.randomUUID(),maker,c,100,100);}
        // Спросил в Дионе — советуют мастерскую Диона, с названием города.
        PhantomRepute.onWhisper(me,hunter,"посоветуй мастера");ThreadPool.run();assert me.said.contains("Gamma, на площади Диона")&&me.radar==b.id:me.said;
        // Там пусто — советуют ту, что в Гиране; сидящий сам говорит, где он.
        b.type=PrivateStoreType.NONE;Clear.asked();PhantomRepute.onWhisper(me,hunter,"посоветуй мастера");ThreadPool.run();assert me.said.contains("Alpha, на площади Гирана"):me.said;
        a.type=PrivateStoreType.NONE;b.type=PrivateStoreType.MANUFACTURE;Clear.asked();PhantomRepute.onWhisper(me,b,"посоветуй мастера");ThreadPool.run();assert me.said.contains("сижу на площади Диона"):me.said;
        b.type=PrivateStoreType.NONE;Clear.asked();PhantomRepute.onWhisper(me,hunter,"посоветуй мастера");ThreadPool.run();assert me.said.contains("загляни позже: Гиран, Дион"):me.said;
    }
}
"""


if __name__ == "__main__":
    unittest.main()