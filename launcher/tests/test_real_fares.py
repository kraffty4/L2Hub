# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Билет по цене гейткипера, и в долг не возят (раздел 4.244): цены по датапаку, мягкий выбор места, плата пачки и дорога тех, кому не хватает."""
import json
import os
from pathlib import Path
import re
import unittest

from tests.test_hunter_market_chat import ROOT, method, run_java, source
from tests.test_market_towns import fares as lists, gates, model

H5 = "ct26_highfive"


def fares():
    text = source("Fares")
    return "\n" + re.sub(r"(?<![\w.])(Gate|Road)(?=\b)", r"PhantomMarketFares.\1", text[text.index("final class PhantomFares"):])


class RealFaresTest(unittest.TestCase):
    def test_prices_follow_the_datapack(self):
        """Настоящие гейткиперы High Five: город, точка в поле, пересадка, свой город и место, куда не возят."""
        data = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers") / H5 / "server/game/data"
        if not (data / "teleporters").is_dir():
            self.skipTest("Нет датапака")
        rows = ",".join("new PhantomMarketFares.Gate(%d,%d,List.of(%s))" % (x, y, ",".join("new PhantomMarketFares.Road(%d,%d,%d)" % road for road in roads)) for x, y, roads in gates(data).values())
        run_java(self, "import java.util.Calendar;\nimport java.util.function.*;\n" + PRICES.replace("// GATES", rows) + STUBS + fares() + lists() + model())

    def test_who_pays_and_who_walks(self):
        heads = ("private void goToSpot(", "private static boolean walks(", "private static long roadCost(", "private List<HuntSpot> affordable(", "private static boolean returns(", "private HuntSpot poorSpot(",
                 "private void earned(", "private static void broke(", "private static boolean sellTrip(", "void lent(", "void paid(", "void leaveBehind(", "private static void forsake(", "private static void tellPoor(", "private HuntSpot earnPlace(", "private static boolean toGuest(",
                 "private HuntSpot packSpot(", "private boolean dropPoor(", "long packFare(", "private static void fly(", "private static void leap(", "static boolean payTrip(", "private static void payTeleport(", "static boolean teleportFree(",
                 "private HuntSpot pickSpot(Player player, HuntSpot avoid)", "private HuntSpot pickSpot(Player player, HuntSpot avoid, String", "private HuntSpot quietest(", "private HuntSpot nearestFreeSpot(")
        manager = "\n".join(method("HunterManager", head) for head in heads).replace("\tprivate ", "\t")
        outfit = "\n".join(method("HunterOutfit", head) for head in ("static boolean sellForTrip(", "static boolean sellOwn(", "private static boolean bound("))
        load = source("SpotLoad")
        load = "\n" + load[load.index("final class PhantomSpotLoad"):]
        run_java(self, "import java.util.concurrent.*;\nimport java.util.function.*;\nimport java.util.stream.*;\n"
                 + WORLD.replace("// MANAGER", manager).replace("// OUTFIT", outfit) + STUBS.replace("// OWN", "").replace("class PhantomHunterManager{", "class Unused{") + load + fares() + lists() + model())

    def test_income_of_a_party(self):
        """Заработанное в чужой пати — тоже доход захода; город и лавка — нет."""
        think = source("HunterManager")
        start = think.index("\t\tfinal long adena = player.getAdena();\n\t\tif (((hunter.phase == Phase.HUNT)")
        run_java(self, INCOME.replace("// TICK", think[start:think.index("hunter.lastAdena = adena;", start) + 25].replace("org.l2jmobius.gameserver.entity.zone.ZoneId.PEACE", "null")))

    def test_poor_are_not_called(self):
        """Патилидер не зовёт того, кому не доехать до места, и не собирает пачку, если не доехать ему самому."""
        text = source("PackLeader")
        code = "\n".join(method("PackLeader", head) for head in ("private static boolean assemble(", "private static boolean pays(", "static List<Integer> compose(", "private static boolean take(", "private static boolean heals(", "private static boolean fights("))
        record = text[text.index("\trecord Candidate("):]
        run_java(self, CREW.replace("// CODE", record[:record.index("\n\t}") + 3] + code))

    def test_meeting_costs_a_ticket(self):
        """На встречу в другом городе едет за плату; не хватает — друг узнаёт сразу."""
        run_java(self, MEETING.replace("// CODE", method("Meetings", "Drive drive(") + method("Meetings", "private Drive cannotPay(")))

    def test_every_paid_trip(self):
        """Прежней платы «сколько есть» с включённым ключом нет нигде: ни в одном из мест, где ездят за адену."""
        for name, cid, count in (("Bounty", "core", 1), ("Raid", "core", 2), ("Fishing", H5, 1), ("QuestTogether", H5, 1), ("Meetings", "core", 1), ("ClanDuels", "core", 1)):
            text = source(name, cid)
            self.assertNotIn("payTeleportFee", text)
            self.assertEqual(text.count("PhantomHunterManager.payTrip("), count, name)
        manager = source("HunterManager")
        self.assertEqual(manager.count("payTeleport(player);"), 2, "мимо честной платы")  # payTrip и payTicket: оба — только с выключенным ключом
        for head in ("static boolean payTrip(", "private static boolean payTicket("):
            body = method("HunterManager", head)
            self.assertLess(body.index("PhantomFares.enabled()"), body.index("payTeleport(player);"))
        # Живой платит столько же, и отказ — словами.
        self.assertIn("PhantomFares.ticket(player, raid.rally)", method("Raid", "synchronized String teleport("))
        self.assertIn("Не хватает адены на телепорт", method("Raid", "synchronized String teleport("))
        self.assertIn("PhantomFares.ticket(player, target)", method("HunterUi", "static String teleport(Player player, String name, long most)"))
        self.assertIn("Не хватает адены: телепорт стоит", method("HunterUi", "static String teleport(Player player, String name, long most)"))
        # В рейд зовут тех, кому хватает, и лидер — тоже.
        self.assertIn("PhantomFares.covers(leader, rally)", manager + source("Raid"))
        self.assertIn("PhantomFares.covers(member, rally)", source("Raid"))
        # Запас на дорогу — цена своей дороги, а не одна на всех.
        outfit = source("HunterOutfit")
        self.assertNotIn("HUNTER_TELEPORT_FEE", outfit)
        self.assertIn("PhantomFares.reserve(player)", method("HunterOutfit", "static long travelReserve("))
        # Подработка: «перерос» с этого места не гонит.
        self.assertIn("(hunter.spot != hunter.earnSpot) && outgrown(", manager)

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "realfares"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("HunterRealFares", False, [H5]))
        self.assertTrue(any("realfares" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        self.assertIn("\nHunterRealFares = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8"))
        self.assertIn('config.getBoolean("HunterRealFares", false)', (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8"))
        own = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf8"))["configs"]["game/config/Custom/PhantomHunters.ini"]
        self.assertEqual(own["HunterRealFares"], "True")


PRICES = r"""
class Check {
    static final List<PhantomMarketFares.Gate> GATES=List.of(// GATES
    );
    static final int[] GIRAN={82698,148638},DION={19025,145245},ADEN={147450,28081},CRUMA={17225,114173};
    static PhantomFares.Net net;
    static long price(int[] a,int[] b){return PhantomFares.price(net,a[0],a[1],b[0],b[1]);}
    public static void main(String[] args){
        net=PhantomFares.net(GATES);
        assert price(GIRAN,DION)==6800&&price(GIRAN,GIRAN)==0&&price(DION,CRUMA)==2300:price(DION,CRUMA);
        // С пересадкой: из Гирана к башне Крумы — через Дион; из Диона в Аден прямой телепорт 52000, а через Гиран дешевле.
        assert price(GIRAN,CRUMA)==9100&&price(DION,ADEN)==19800:price(GIRAN,CRUMA)+" "+price(DION,ADEN);
        // Место в стороне от точки — цена ближайшей точки; ближе своего города не подвозят — дороги нет.
        assert price(GIRAN,new int[]{CRUMA[0]+4000,CRUMA[1]-3000})==9100;
        final var one=PhantomFares.net(List.of(gate(0,road(50000,700),road(51000,400),road(60000,90)),gate(300000)));
        assert at(one,0,56000)==90&&at(one,0,49000)==400&&at(one,0,50500)==400:"из соседних точек — дешёвая";
        assert at(one,0,10000)==-1&&at(one,0,6000)==0&&at(one,300000,50000)==-1&&at(PhantomFares.net(List.of()),0,1)==-1;
        // Мягко: до трети захода места равны; дороже — только если дешевле нет, и тогда из самых дешёвых.
        final Map<String,Long> cost=new LinkedHashMap<>();cost.put("near",0L);cost.put("mid",9000L);cost.put("dear",20000L);cost.put("never",-1L);
        assert pick(cost,10000).equals(List.of("near","mid"))&&pick(cost,20000).size()==3;
        cost.remove("near");cost.remove("mid");cost.put("dearer",24000L);cost.put("dearest",26000L);assert pick(cost,10000).equals(List.of("dear","dearer")):pick(cost,10000);
        cost.values().removeIf(v->v>=0);assert pick(cost,10000).isEmpty();
        // Доход: пока свой не измерен — обычный для уровня; один пустой заход бедным не делает.
        assert PhantomFares.limit(-1,45)==41000/3&&PhantomFares.limit(300000,45)==100000&&PhantomFares.haul(-1,0,45)==20500&&PhantomFares.haul(60000,100000,45)==80000&&PhantomFares.haul(60000,-5,45)==30000;
        assert PhantomFares.income(1)<PhantomFares.income(40)&&PhantomFares.income(40)<PhantomFares.income(85);
    }
    static List<String> pick(Map<String,Long> cost,long limit){return PhantomFares.choose(new ArrayList<>(cost.keySet()),cost::get,limit);}
    static long at(PhantomFares.Net net,int x,int to){return PhantomFares.price(net,x,0,to,0);}
    static PhantomMarketFares.Road road(int x,long price){return new PhantomMarketFares.Road(x,0,price);}
    static PhantomMarketFares.Gate gate(int x,PhantomMarketFares.Road... roads){return new PhantomMarketFares.Gate(x,0,List.of(roads));}
}
class PlayerConfig{static int MAX_FREE_TELEPORT_LEVEL=40;}
class PhantomHuntersConfig{static int HUNTER_TELEPORT_FEE=15000;static boolean HUNTER_REAL_FARES=true;}
class Location{int getX(){return 0;}int getY(){return 0;}}
class HuntSpot{Location entry;}
class Party{Player getLeader(){return null;}List<Player> getMembers(){return null;}boolean isLeader(Player p){return false;}}
class Item{long getCount(){return 0;}int getObjectId(){return 0;}}
class Player extends Location{void sendMessage(String text){}Player getInventory(){return this;}Item getAdenaInstance(){return null;}boolean isProcessingTransaction(){return false;}int getObjectId(){return 0;}String getName(){return "";}int getLevel(){return 50;}long getAdena(){return 0;}boolean isDead(){return false;}boolean isInParty(){return false;}Party getParty(){return null;}double calculateDistance2D(Location l){return 0;}}
enum ItemProcessType{FEE}
class PhantomCompat{static boolean reduceAdena(Player p,ItemProcessType t,long n,Player by,boolean m){return true;}static Object transferItem(Player a,int id,long n,Player b){return null;}}
class PhantomRelations{static PhantomRelations getInstance(){return null;}boolean isFriend(Player a,Player b){return false;}}
class PhantomHunterManager{static final int MARKET_WALK=4000;static PhantomHunterManager getInstance(){return null;}static boolean teleportFree(Player p){return false;}boolean isHunter(Player p){return true;}HuntSpot huntSpot(Player p){return null;}void lent(Player p){}void leaveBehind(Player p,List<Player> late,boolean all){}}
class PhantomHunterLoot{static boolean hasHumanParty(Player p){return false;}}
class PhantomPackTown{static boolean travels(Player p){return false;}}
"""

STUBS = r"""
class PhantomGates{static final int RANGE=%d;static final List<Npc> list=new ArrayList<>();static List<Npc> towns(){return list;}}
class PhantomTownStop{static boolean needsReload(Player p){return false;}}
class Npc{final int id,x;final List<TeleportLocation> roads=new ArrayList<>();Npc(int id,int x){this.id=id;this.x=x;}int getId(){return id;}int getX(){return x;}int getY(){return 0;}}
class TeleportLocation{final int x;final long fee;TeleportLocation(int x,long fee){this.x=x;this.fee=fee;}int getX(){return x;}int getY(){return 0;}int getFeeId(){return 57;}long getFeeCount(){return fee;}}
class TeleportHolder{final Npc npc;TeleportHolder(Npc npc){this.npc=npc;}List<TeleportLocation> getLocations(){return npc.roads;}}
class TeleporterData{static TeleporterData getInstance(){return new TeleporterData();}TeleportHolder getHolder(int id,String list){return new TeleportHolder(PhantomGates.list.get(id));}}
""".replace("%d", re.search(r"RANGE = (\d+);", source("Gates"))[1])

WORLD = r"""
class Check {
    static final PhantomHunterManager M=new PhantomHunterManager();static long now=System.currentTimeMillis();
    static HuntSpot spot(String name,int level,int x,boolean road){final HuntSpot s=new HuntSpot(name,level,x,road);HuntSpotData.spots.add(s);return s;}
    /** Город в нуле. Билеты: к 50000 — 5000, к 80000 — 300, к 120000 — 20000. */
    static Player pawn(int level,long adena){final Player p=new Player(level,adena);M._hunters.put(p.getName().toLowerCase(),p.hunter);World.all.add(p);return p;}
    static void reset(){HuntSpotData.spots.clear();M._hunters.clear();World.all.clear();PhantomTownRoads.none.clear();PhantomHuntersConfig.HUNTER_REAL_FARES=true;PhantomHuntersConfig.HUNTER_TELEPORT_FEE=15000;PhantomHunterParty.leaders.clear();PhantomRelations.friends.clear();PhantomHunterManager.towns=0;PhantomHunterManager.flights=0;PhantomPackTown.out.clear();PhantomCompanionManager.said.clear();PhantomHunterOutfit.keep=0;}
    /** Как think: пока без места — выбирает. */
    static void think(Player p){for(int i=0;i<40&&p.hunter.spot==null;i++)step(p);}
    static void step(Player p){final var h=p.hunter;if((h.spot==null)&&(System.currentTimeMillis()<h.poorUntil))return;final HuntSpot near=M.nearestFreeSpot(p);if(near!=null)PhantomHunterManager.moveToSpot(h,p,near);else M.goToSpot(h,p,null);}
    static String at(Player p){return p.hunter.spot==null?"город":p.hunter.spot.name;}

    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        final Npc gate=new Npc(0,0);gate.roads.add(new TeleportLocation(50000,5000));gate.roads.add(new TeleportLocation(80000,300));gate.roads.add(new TeleportLocation(120000,20000));PhantomGates.list.add(gate);
        // Хватает — платит ровно билет.
        reset();spot("own",50,50000,false);Player p=pawn(50,7000);think(p);assert at(p).equals("own")&&p.adena==2000&&p.x==50000:at(p)+" "+p.adena;
        // Не хватает одной адены: сдаёт торговцу, сперва хлам, и ровно сколько нужно.
        reset();spot("own",50,50000,false);p=pawn(50,4999);p.bag.addAll(List.of(new Item(1,90000,false),new Item(2,40,false),new Item(3,600,false)));think(p);
        assert at(p).equals("own")&&p.adena==19&&p.bag.size()==2:at(p)+" "+p.adena+" "+p.bag.size();
        // Хлама нет — товар для лавки; апгрейд себе не сдаст.
        reset();spot("own",50,50000,false);p=pawn(50,0);p.bag.addAll(List.of(new Item(1,90000,false),new Item(4,30000,false)));PhantomHunterOutfit.upgrade=4;think(p);assert at(p).equals("own")&&p.adena==40000&&p.bag.get(0).id==4:at(p)+p.adena;PhantomHunterOutfit.upgrade=0;
        // Продать нечего, есть дорога ногами — идёт, адену не тратит.
        reset();spot("own",50,50000,false);spot("foot",49,9000,true);p=pawn(50,100);think(p);assert at(p).equals("foot")&&p.adena==100&&PhantomHunterManager.flights==0;
        // Дорога ногами только казалась: не летит туда даром, пробует следующее, потом — место попроще, куда хватает.
        reset();spot("own",50,50000,false);spot("cliff",49,9000,false);final HuntSpot first=spot("low",30,80000,false);spot("lower",20,80000,false);p=pawn(50,400);think(p);
        assert at(p).equals("low")&&p.adena==100&&PhantomHunterManager.flights==1&&p.hunter.earnSpot==first:at(p)+" "+p.adena;
        // Дорога ногами оказалась тупиком, а в сумке есть что сдать: сдаёт и платит у того же гейткипера (сюда не возят — запасная цена).
        reset();spot("cliff",50,9000,false);p=pawn(50,0);p.bag.add(new Item(8,41000,false));think(p);assert at(p).equals("cliff")&&p.adena==5500&&p.hunter.noWay.isEmpty():at(p)+p.adena;
        // Из мест попроще — самое дешёвое по дороге, а не то, что съест весь кошелёк.
        reset();spot("own",50,120000,false);spot("dearer",40,50000,false);spot("low",30,80000,false);p=pawn(50,5500);think(p);assert at(p).equals("low")&&p.adena==5200:at(p);
        reset();spot("own",50,50000,false);spot("low",30,80000,false);p=pawn(50,400);think(p);final HuntSpot low=p.hunter.spot;
        // Подработал: пока мало — сидит; набрал — на своё, и билет снова уплачен.
        p.hunter.earnCheckAt=0;p.adena=4999;M.earned(p.hunter,p,now);assert p.hunter.spot==low&&p.hunter.earnCheckAt==now+PhantomHunterManager.EARN_CHECK;
        p.adena=5001;M.earned(p.hunter,p,now);assert p.hunter.spot==low:"не каждый тик";M.earned(p.hunter,p,now+PhantomHunterManager.EARN_CHECK);assert p.hunter.spot==null&&p.hunter.earnSpot==null;
        think(p);assert at(p).equals("own")&&p.adena==1:at(p)+p.adena;
        // Ни дойти, ни долететь, ни сдать: продаёт вещь с себя, самую дешёвую из хватающих; оружие оставляет.
        reset();spot("own",50,50000,false);p=pawn(50,10);p.bag.addAll(List.of(new Item(5,20000,true),new Item(6,9000,true),new Item(7,30000,true)));p.bag.get(0).weapon=true;think(p);
        assert at(p).equals("own")&&p.bag.stream().map(i->i.id).toList().equals(List.of(5,6))&&p.adena==10010:p.adena+" "+p.bag.size();
        // И этого нет: остаётся в городе, минуту не ищет и пробует снова; в долг не летит.
        reset();spot("own",50,50000,false);p=pawn(50,10);think(p);assert at(p).equals("город")&&p.hunter.poorUntil>now&&p.adena==10&&PhantomHunterManager.flights==0;
        p.adena=5000;p.hunter.poorUntil=0;think(p);assert at(p).equals("own");
        // Новичкам и с HunterTeleportFee = 0 — даром куда угодно, как у живых.
        reset();spot("own",40,120000,false);p=pawn(40,0);think(p);assert at(p).equals("own")&&p.adena==0;
        reset();PhantomHuntersConfig.HUNTER_TELEPORT_FEE=0;spot("own",50,120000,false);p=pawn(50,3);think(p);assert at(p).equals("own")&&p.adena==3;
        // Ключ выключен: одна цена, сколько есть, как раньше.
        reset();PhantomHuntersConfig.HUNTER_REAL_FARES=false;spot("own",50,50000,false);p=pawn(50,700);think(p);assert at(p).equals("own")&&p.adena==0;

        // Мягкий выбор: дорогое — только пока оно меньше трети захода; тысяча туда-сюда ничего не решает.
        reset();spot("own",50,50000,false);spot("far",50,120000,false);p=pawn(50,1000000);p.hunter.haul=45000;assert M.affordable(p,HuntSpotData.spots).size()==1;p.hunter.haul=60000;assert M.affordable(p,HuntSpotData.spots).size()==2;
        // Дорога и так дорога или всей сумки не хватит — товар лавки цел.
        reset();final HuntSpot home=spot("own",50,120000,false);p=pawn(50,1000);p.hunter.haul=30000;p.bag.add(new Item(8,41000,false));assert !PhantomHunterManager.returns(p.hunter,p,home,now)&&p.bag.size()==1&&p.adena==1000;
        p.hunter.haul=90000;p.bag.clear();p.bag.addAll(List.of(new Item(8,30000,false),new Item(9,600,false)));assert !PhantomHunterManager.returns(p.hunter,p,home,now)&&p.bag.size()==2&&p.adena==1000;
        think(p);assert p.bag.size()==2||p.adena>=20000:"сдал, а не хватило";
        reset();spot("own",50,50000,false);spot("far",50,120000,false);p=pawn(50,1000000);p.hunter.haul=60000;
        // Свой спот: по карману и не дорог — назад; дороже трети захода — выберет другой; не хватает — сперва сдаст.
        final HuntSpot far=HuntSpotData.spots.get(1);assert PhantomHunterManager.returns(p.hunter,p,far,now);p.hunter.haul=30000;assert !PhantomHunterManager.returns(p.hunter,p,far,now);
        p.hunter.haul=90000;p.adena=0;assert !PhantomHunterManager.returns(p.hunter,p,far,now);p.bag.add(new Item(8,41000,false));assert PhantomHunterManager.returns(p.hunter,p,far,now)&&p.adena==20500&&p.hunter.lastAdena==20500:"выручка — не доход";
        PhantomHunterManager.getInstance().lent(p);assert p.hunter.lastAdena==p.adena;
        // Касса заплатила: караван, заказ, возврат взноса — не доход. Поднятые с прошлого тика 50 — доход. Ещё не мерили — и не начинают; живому считать нечего.
        p.hunter.lastAdena=100;p.adena=150+3000;M.paid(p,3000);assert p.adena-p.hunter.lastAdena==50:p.hunter.lastAdena;p.hunter.lastAdena=-1;M.paid(p,3000);assert p.hunter.lastAdena==-1;M.paid(new Player(50,0),10);

        // Застрял в дороге из города и платить нечем — не долетит даром, а вернётся в город. Прочие застрявшие — как раньше.
        reset();HuntSpot own=spot("own",50,50000,false);p=pawn(50,100);p.x=30000;p.hunter.spot=own;p.hunter.leftTown=true;PhantomHunterManager.leap(p.hunter,p,own,now);
        assert p.x==0&&p.hunter.spot==null&&!p.hunter.leftTown&&p.adena==100&&PhantomHunterManager.towns==1&&p.hunter.noWay.containsKey(own);
        p.x=30000;p.hunter.spot=own;PhantomHunterManager.leap(p.hunter,p,own,now);assert p.x==50000&&p.adena==100:"сбился на охоте — даром";
        p.x=30000;p.hunter.leapPays=true;p.adena=5100;PhantomHunterManager.leap(p.hunter,p,own,now);assert p.x==50000&&p.adena==100;

        // Пачка: каждый за себя, выбирают по самому бедному; другу ведущий добавит.
        reset();own=spot("own",50,50000,false);final HuntSpot cheap=spot("cheap",49,80000,false);final Player boss=pawn(50,30000),mate=pawn(50,6000),poor=pawn(50,350);new Party(boss,mate,poor);PhantomHunterParty.leaders.add(boss);
        assert M.affordable(boss,HuntSpotData.spots).equals(List.of(cheap));think(boss);assert at(boss).equals("cheap")&&boss.adena==29700&&mate.adena==5700&&poor.adena==50:boss.adena+" "+mate.adena+" "+poor.adena;
        for(Player one:List.of(boss,mate,poor))one.x=0;PhantomRelations.friends.add(poor);boss.hunter.spot=null;assert M.affordable(boss,HuntSpotData.spots).size()==2;assert PhantomHunterManager.payTrip(boss,own.entry)&&boss.adena==29700-5000-4950&&mate.adena==700&&poor.adena==0;
        // Денег хватало, списание у одного спутника не прошло. Остальные летят, повторного списания нет.
        final Player payLeader=pawn(50,8100), denied=pawn(50,7200), paid=pawn(50,6200);
        new Party(payLeader,denied,paid);
        PhantomHunterParty.leaders.add(payLeader);
        PhantomCompat.denied=denied;
        assert PhantomHunterManager.payTrip(payLeader,own.entry);
        assert payLeader.adena==3100 && paid.adena==1200 && denied.adena==7200;
        assert denied.party==null && paid.party==payLeader.party && payLeader.party!=null;
        PhantomCompat.denied=null;
        // Не хватает и на друга — не платит никто.
        boss.adena=9000;mate.adena=5000;assert !PhantomHunterManager.payTrip(boss,own.entry)&&boss.adena==9000&&mate.adena==5000;
        // Кто ещё в общем походе по городу, платит сам, когда полетит следом; ведущий добавляет ему сейчас.
        boss.adena=12000;mate.adena=5000;poor.adena=0;PhantomPackTown.out.add(mate);PhantomPackTown.out.add(poor);assert PhantomHunterManager.payTrip(boss,own.entry)&&boss.adena==2000&&mate.adena==5000&&poor.adena==5000;PhantomPackTown.out.clear();
        // Рядовой в походе бережёт на дорогу к месту пачки, а не к споту, с которого его позвали; вне похода и без пати — к своему.
        mate.hunter.spot=cheap;boss.hunter.spot=own;assert PhantomFares.reserve(mate)==300;PhantomPackTown.out.add(mate);PhantomPackTown.out.add(boss);assert PhantomFares.reserve(mate)==5000&&PhantomFares.reserve(boss)==5000:PhantomFares.reserve(mate);
        mate.hunter.spot=null;assert PhantomFares.reserve(mate)==5000:"своего спота нет — билет всё равно до места пачки";final Player gone=pawn(50,0);gone.hunter.spot=cheap;PhantomPackTown.out.add(gone);assert PhantomFares.reserve(gone)==300:"пати уже распустили";
        // Туда и обратно: 300 до места и 5000 оттуда на свой спот. Рядом, новичку и с выключенным ключом — просто можно.
        final Player fan=pawn(50,5299);fan.hunter.spot=own;final Location party=new Location(80000);assert !PhantomFares.bothWays(fan,party);fan.adena=5300;assert PhantomFares.bothWays(fan,party);fan.adena=0;assert PhantomFares.bothWays(fan,new Location(3000))&&!PhantomFares.bothWays(fan,party)&&PhantomFares.bothWays(pawn(40,0),party);PhantomHuntersConfig.HUNTER_REAL_FARES=false;assert PhantomFares.bothWays(fan,party);PhantomHuntersConfig.HUNTER_REAL_FARES=true;
        // Ведущий ещё выбирает место — запасная цена; новичка возят даром.
        boss.hunter.spot=null;assert PhantomFares.reserve(mate)==15000;PhantomPackTown.out.clear();
        // Живой в его пати платит сам, упавший не летит.
        boss.adena=5000;mate.adena=0;poor.adena=0;mate.live=true;poor.dead=true;assert PhantomHunterManager.payTrip(boss,own.entry)&&boss.adena==0;
        // Живого из-за чужого кошелька не бросают: ведущий добавит любому, а нечем — летит без бедного и говорит кто.
        reset();own=spot("own",50,50000,false);final Player guide=pawn(50,11000),rich=pawn(50,9000),needy=pawn(50,0),guest=pawn(50,0);guest.live=true;final Party four=new Party(guide,rich,needy,guest);PhantomHunterParty.leaders.add(guide);
        guide.x=rich.x=needy.x=guest.x=30000;step(guide);assert at(guide).equals("own")&&guide.adena==1000&&rich.adena==4000&&needy.adena==0&&four.members.size()==4&&PhantomHunterManager.towns==0&&PhantomCompanionManager.said.isEmpty():guide.adena+" "+PhantomCompanionManager.said;
        guide.hunter.spot=null;guide.adena=5000;for(Player one:List.of(guide,rich,needy,guest))one.x=30000;rich.adena=5000;step(guide);assert at(guide).equals("own")&&guide.adena==0&&rich.adena==0&&needy.party==null&&four.members.size()==3&&PhantomHunterManager.towns==0&&PhantomCompanionManager.said.toString().contains(needy.getName()):PhantomCompanionManager.said;
        // Самому ведущему не хватает: остаются, где были, и он говорит почему. Есть место рядом — туда.
        reset();own=spot("own",60,50000,false);final HuntSpot was=spot("old",40,30000,false);final Player lone=pawn(60,0),friend=pawn(60,0);friend.live=true;new Party(lone,friend);PhantomHunterParty.leaders.add(lone);lone.x=friend.x=30000;lone.hunter.spot=was;PhantomTownRoads.none.add(was);lone.hunter.noWay.put(was,System.currentTimeMillis());
        M.goToSpot(lone.hunter,lone,was);assert lone.hunter.spot==was&&lone.hunter.earnSpot==was&&PhantomHunterManager.towns==0:"некуда — остаются, где были";lone.hunter.earnSpot=null;
        // Застрял с живым по дороге из города, а платить нечем: остаётся с ним в поле.
        lone.hunter.leftTown=true;PhantomHunterManager.leap(lone.hunter,lone,own,now);assert lone.x==30000&&lone.party!=null&&PhantomHunterManager.towns==0&&lone.hunter.spot==null;lone.hunter.spot=was;
        M.goToSpot(lone.hunter,lone,null);assert lone.hunter.spot==was&&lone.hunter.earnSpot==was&&PhantomHunterManager.towns==0&&lone.party!=null&&PhantomCompanionManager.said.toString().contains("пока покачаемся рядом"):at(lone)+PhantomCompanionManager.said;
        spot("foot",45,33000,true);M.goToSpot(lone.hunter,lone,null);assert at(lone).equals("foot")&&lone.adena==0&&PhantomCompanionManager.said.size()==1;
        // К живому на споте не долететь: сперва займёт у своей пешки, а не у кого — говорит причину и прощается.
        reset();own=spot("own",50,50000,false);final Player back=pawn(50,0),purse=pawn(50,11000),waits=pawn(50,0);waits.live=true;new Party(back,purse,waits);PhantomHunterParty.leaders.add(back);back.hunter.spot=back.hunter.guestSpot=own;PhantomPackTown.out.add(purse);
        PhantomHunterManager.fly(back.hunter,back,own);assert back.x==50000&&back.adena==0&&purse.adena==6000&&PhantomCompanionManager.said.isEmpty();
        back.x=0;purse.adena=0;PhantomHunterManager.fly(back.hunter,back,own);assert back.x==0&&back.party==null&&back.hunter.guestSpot==null&&PhantomCompanionManager.said.toString().contains("дальше без меня"):PhantomCompanionManager.said;
        // С пустого места без денег уходит: в город, и какое-то время туда не возвращается.
        reset();final HuntSpot empty=spot("empty",50,120000,false);p=pawn(50,10);p.x=120000;p.hunter.spot=empty;M.goToSpot(p.hunter,p,empty);assert PhantomHunterManager.towns==1&&p.hunter.spot==null&&p.hunter.badSpot==empty;
        p.adena=60000;think(p);assert p.hunter.spot==null&&p.adena==60000:"снова на пустое";p.hunter.poorUntil=0;p.hunter.badUntil=0;think(p);assert at(p).equals("empty");
        // Бедные не сбиваются на один спот: сперва свободные, потом — где просторнее.
        reset();spot("own",60,120000,false);for(int level=30;level<34;level++)spot("low"+level,level,80000,false);HuntSpotData.spots.get(1).mobs=90;final Map<HuntSpot,Integer> taken=new HashMap<>();
        for(int i=0;i<8;i++){final Player one=pawn(60,400);think(one);assert one.hunter.spot!=null;taken.merge(one.hunter.spot,1,Integer::sum);}assert taken.size()==4&&taken.values().stream().allMatch(n->n==2):taken.values();
        final Player ninth=pawn(60,400);think(ninth);assert at(ninth).equals("low30"):"все заняты — туда, где мобов больше: "+at(ninth);
        // Последней вещью не станет отложенное под заказ, заточку, рыбалку, шкуры, чужое и вещь питомца.
        reset();spot("own",50,50000,false);p=pawn(50,10);for(int id=90;id<97;id++)p.bag.add(new Item(id,20000,false));p.bag.add(new Item(7,30000,true));PhantomHunterOutfit.keep=90;think(p);assert at(p).equals("own")&&p.bag.size()==7&&p.bag.stream().allMatch(i->i.id>=90)&&p.hunter.lastAdena==15010:p.bag.size()+" "+p.hunter.lastAdena;
        // Пачка патилидера: из-за одного бедного на месте не сидит, летит без него.
        reset();final HuntSpot heavy=spot("heavy",50,50000,false);heavy.pack=true;final Player chief=pawn(50,6000),able=pawn(50,6000),short1=pawn(50,100);final Party trio=new Party(chief,able,short1);PhantomHunterParty.leaders.add(chief);
        assert M.packFare(chief)==5000&&M.packSpot(chief.hunter,chief,now)==heavy&&trio.members.equals(List.of(chief,able))&&PhantomCompanionManager.said.toString().contains(short1.getName());
        chief.adena=0;able.adena=0;assert M.packSpot(chief.hunter,chief,now)==null&&trio.members.size()==2:"не хватает ведущему — никого не гонит";
        // Никуда не хватает — пачка расходится, и каждый решает сам.
        reset();spot("own",50,50000,false);final Player lead=pawn(50,9000),broke=pawn(50,0);new Party(lead,broke);PhantomHunterParty.leaders.add(lead);step(lead);assert lead.party==null&&lead.adena==9000;think(lead);assert at(lead).equals("own")&&lead.adena==4000;
    }
}
class Rnd{static int get(int n){return 0;}}
/** Дневной час: вечерняя скидка гейткиперов в счёт не вмешивается. */
class Calendar{static final int DAY_OF_WEEK=0,HOUR_OF_DAY=1,MONDAY=2,TUESDAY=3;static Calendar getInstance(){return new Calendar();}int get(int what){return 12;}}
class PhantomCompanionManager{static final List<String> said=new ArrayList<>();static void partySay(Player p,String s){if(p.party!=null)said.add(s);}static void partySayAsIs(Player p,String s){partySay(p,s);}}
class PhantomSpeech{static boolean en(){return false;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomPackTown{static final Set<Player> out=new HashSet<>();static boolean travels(Player p){return out.contains(p);}static void returned(Player p){out.remove(p);}static boolean guestAlone(Player p){return p.party!=null&&p.x<40000;}}
class PhantomPackFame{static boolean enabled(){return false;}}class PhantomSpotWeights{static PhantomSpotWeights of(HuntSpot s){return new PhantomSpotWeights();}double total(){return 1;}}
class PhantomScrollStock{static boolean keeps(Player p,Item i){return i.id==90;}}class PhantomFishing{static boolean keeps(Player p,Item i){return i.id==91;}}class PhantomCraftChain{static boolean keeps(Player p,Item i){return i.id==92;}}
class PhantomCardGear{static boolean keeps(Player p,Item i){return false;}}
class PhantomCraftOrders{static final int SKIN=93;static boolean keepsSkins(Player p){return true;}}class PhantomPets{static boolean isPetItem(int id){return id==94;}}
class World{static final List<Player> all=new ArrayList<>();}
class PlayerConfig{static int MAX_FREE_TELEPORT_LEVEL=40;}
class PhantomHuntersConfig{static int HUNTER_TELEPORT_FEE=15000,HUNTERS_PER_SPOT=2;static boolean HUNTER_REAL_FARES,HUNTER_TOWN_ROADS=true,HUNTER_PATH_STATES,HUNTER_SPOT_LOAD,HUNTER_AUGMENT;}
class Location{int x;Location(int x){this.x=x;}int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}}
class HuntSpot{boolean isStarter(){return false;}final String name,region="World";final int level,min,max,radius=1500;final Location entry;final boolean road;boolean pack;int mobs=10;HuntSpot(String name,int level,int x,boolean road){this.name=name;this.level=min=max=level;entry=new Location(x);this.road=road;}}
class HuntSpotData{static final List<HuntSpot> spots=new ArrayList<>();static HuntSpotData getInstance(){return new HuntSpotData();}List<HuntSpot> getSpots(){return spots;}static HuntSpot choose(Player p,List<HuntSpot> all){return all.get(0);}int mobsAround(HuntSpot s){return s.mobs;}}
class PhantomTemplate{final String name;PhantomTemplate(String name){this.name=name;}String getName(){return name;}boolean isCautious(){return false;}boolean isReckless(){return false;}}
class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String name){return null;}}
class ItemTemplate{final long price;final boolean armor;ItemTemplate(long price,boolean armor){this.price=price;this.armor=armor;}long getReferencePrice(){return price;}boolean isArmor(){return armor;}}
class Item{final int id;final long price;final boolean worn;boolean weapon;long count=1;Item(int id,long price,boolean worn){this.id=id;this.price=price;this.worn=worn;}int getObjectId(){return id;}long getCount(){return count;}boolean isEquipped(){return worn;}int getId(){return id;}boolean isAugmented(){return false;}boolean isSellable(){return true;}boolean isQuestItem(){return false;}ItemTemplate getTemplate(){return new ItemTemplate(price,!weapon);}}
class Party{final List<Player> members;Party(Player... all){members=new ArrayList<>(List.of(all));for(Player p:all)p.party=this;}List<Player> getMembers(){return members;}Player getLeader(){return members.get(0);}boolean isLeader(Player p){return members.get(0)==p;}}
class Player extends Location{void sendMessage(String text){}
    static int last;final int id=++last,level;long adena;boolean dead,live;Party party;final List<Item> bag=new ArrayList<>();final PhantomHunterManager.Hunter hunter=new PhantomHunterManager.Hunter();Player(int level,long adena){super(0);this.level=level;this.adena=adena;}
    int getObjectId(){return id;}int getLevel(){return level;}String getName(){return "Pawn"+id;}String getRace(){return "";}long getAdena(){return adena;}boolean isDead(){return dead;}boolean isInCombat(){return false;}boolean isInParty(){return party!=null;}Party getParty(){return party;}Location getLocation(){return this;}
    double calculateDistance2D(Location l){return Math.abs(l.x-x);}Player getInventory(){return this;}Item getAdenaInstance(){final Item i=new Item(57,1,false);i.count=adena;return i;}boolean isProcessingTransaction(){return false;}
}
enum ItemProcessType{FEE}
class PhantomCompat{static boolean catacombStock(int id){return false;}static Player denied;static boolean isInTown(Player p){return Math.abs(p.x)<2000;}static boolean reduceAdena(Player p,ItemProcessType t,long n,Player by,boolean m){if(p==denied)return false;assert n<=p.adena;p.adena-=n;return true;}static boolean keepStone(Item i){return false;}static boolean keepBook(Player p,Item i){return i.id==95;}static Object transferItem(Player a,int id,long n,Player b){assert n<=a.adena;a.adena-=n;b.adena+=n;return b;}}
class PhantomRelations{static final Set<Player> friends=new HashSet<>();static PhantomRelations getInstance(){return new PhantomRelations();}boolean isFriend(Player a,Player b){return friends.contains(b);}}
class PhantomHardSpots{static boolean avoid(Player p,HuntSpot s,long now){return false;}}
class PhantomRealQuests{static boolean keeps(Player p,Item item){return false;}static List<HuntSpot> places(Player p,long now){return List.of();}}
class PhantomScarcity{static HuntSpot choose(Player p,List<HuntSpot> all,ToIntFunction<HuntSpot> crowd){return null;}}
class PhantomRegulars{static boolean enabled(){return false;}static HuntSpot choose(Player p,List<HuntSpot> all,ToIntFunction<HuntSpot> crowd){return null;}static List<HuntSpot> own(String n,List<HuntSpot> known,int count){return List.of();}}
class PhantomPacks{static double risk(Player p,HuntSpot s){return 0;}static boolean needsPack(HuntSpot s){return s.pack;}static boolean deadly(Player p,HuntSpot s){return false;}}
class PhantomPath{enum State{EMPTY;boolean expired(long since,long now){return true;}}}
class PhantomDetour{static void haltWalk(Player p){}}
class PhantomNear{static boolean watched(Location at,int range){return false;}}
class PhantomTownRoads{static final Set<HuntSpot> none=new HashSet<>();static boolean closed(Player p,HuntSpot s){return none.contains(s);}}
class PhantomHunterParty{static final Set<Player> leaders=new HashSet<>();static PhantomHunterParty getInstance(){return new PhantomHunterParty();}boolean isLeader(Player p){return leaders.contains(p);}void part(Player p,String why,long now){leaders.remove(p);for(Player m:p.party.members)m.party=null;}void pull(Player p,long now){p.party.members.remove(p);p.party=null;}}
class PhantomHunterLoot{static boolean hasHumanParty(Player p){return p.party!=null&&p.party.members.stream().anyMatch(m->m.live);}static boolean keep(Item i){return false;}static List<Item> saleOrder(Player p){return p.bag.stream().sorted(Comparator.comparingLong(i->i.price)).toList();}}
class PhantomClanStock{static boolean isLoan(Player p,Item i){return i.id==96;}}
class PhantomHunterOutfit{
    static int upgrade,keep;static boolean junk(Player p,Item i){return !i.worn&&(keep==0||i.id<keep);}static boolean isStoreGood(Player p,Item i){return i.price>=20000;}static boolean isUpgrade(Player p,Item i){return i.id==upgrade;}static long sell(Player p,Item i){p.bag.remove(i);p.adena+=i.price/2;return i.price/2;}
    // OUTFIT
}
class PhantomHunterManager{
    static final int MARKET_WALK=4000,WALK_TRAVEL=12000,WALK_RANGE=6000,HOME_LEVEL=15,SPAWN_LEVEL_UP=0,NEAREST_CHOICE=3,LEAP_SEEN=2500;static final long NO_WAY=1800000,EARN_CHECK=60000,POOR_SAY=300000,LEAP_RETRY=15000,LEAP_WAIT=180000;
    static final String NO_FARE="на гейткипера не хватает адены";static final int PACK_OWN_PLACES=3,PACK_OWN_PLACE=75;static final Logger LOGGER=Logger.getLogger("manager");static final Map<String,String> HOME_REGIONS=Map.of();static int towns,flights;final Map<String,Hunter> _hunters=new HashMap<>();
    static void redBroken(Hunter h, Player p, HuntSpot s, long now) { }
    static class Hunter{long red;boolean redMove;HuntSpot spot,earnSpot,emptySpot,badSpot,guestSpot;long lastAdena,badUntil,poorSaid,emptySince,earnCheckAt,poorUntil,haul=-1,walkBackUntil,leapSince;boolean leapPays,leftTown;final Map<HuntSpot,Long> noWay=new ConcurrentHashMap<>();final Map<Integer,Integer> unsold=new HashMap<>();PhantomTemplate template=new PhantomTemplate("pawn");}
    static PhantomHunterManager getInstance(){return Check.M;}boolean isHunter(Player p){return !p.live;}HuntSpot huntSpot(Player p){return p.hunter.spot;}
    static int shy(Hunter h,long now){return 0;}int shy(Player p){return 0;}static boolean outgrown(HuntSpot s,int level,int shy,PhantomTemplate t){return level>s.max+3||level<s.min-4;}ToIntFunction<HuntSpot> crowds(Player p){return s->(int)World.all.stream().filter(o->o!=p&&o.hunter.spot==s).count();}HuntSpot leastLoaded(Player p,HuntSpot a,ToIntFunction<HuntSpot> c){return null;}static boolean onSpot(Hunter h){return true;}
    static void stop(Player p){}static void clearGatekeeper(Hunter h){}static void goToTown(Hunter h,Player p,long now,String why){towns++;p.x=0;}
    /** Прилёт: сколько списали, проверяет тест; даром — только тем, кому можно. */
    static void land(Hunter h,Player p,HuntSpot s,long now){flights++;h.leftTown=false;p.x=s.entry.x;}
    static void moveToSpot(Hunter h,Player p,HuntSpot s){h.spot=s;travel(h,p,s);}
    static void travel(Hunter h,Player p,HuntSpot s){if(p.calculateDistance2D(s.entry)<=WALK_TRAVEL&&!PhantomTownRoads.closed(p,s)){if(s.road){p.x=s.entry.x;return;}PhantomTownRoads.none.add(s);}if(PhantomCompat.isInTown(p))fly(h,p,s);else{h.leapPays=true;leap(h,p,s,System.currentTimeMillis());}}
    // MANAGER
}
"""


INCOME = r"""
enum Phase{HUNT,PARTY,TOWN,STORE}
class Hunter{Phase phase;long earned,lastAdena=100;}
class Player{long adena;boolean peace;long getAdena(){return adena;}boolean isInsideZone(Object zone){return peace;}}
class Check{
    static long tick(Phase phase,boolean peace,long before,long after){final Hunter hunter=new Hunter();hunter.phase=phase;hunter.lastAdena=before;final Player player=new Player();player.adena=after;player.peace=peace;
// TICK
        assert hunter.lastAdena==after;return hunter.earned;}
    public static void main(String[] a){
        assert tick(Phase.HUNT,false,100,350)==250&&tick(Phase.PARTY,false,100,350)==250:"в пати доход тоже его";
        assert tick(Phase.PARTY,true,100,350)==0&&tick(Phase.TOWN,true,100,350)==0&&tick(Phase.STORE,true,100,350)==0:"город и лавка не в счёт";
        assert tick(Phase.PARTY,false,350,100)==0&&tick(Phase.HUNT,false,-1,100)==0;
    }
}
"""

CREW = r"""
class Check{
    static final int LEVEL_GAP=5,SALT_SIZE=1,SMALLEST=3;static final Logger LOGGER=Logger.getLogger("pack");static final Map<Integer,March> MARCHES=new HashMap<>();record March(long at){}
    enum Kind{TANK,HEALER,ELDER,BUFFER,SHAMAN,BARD,FIGHTER,MAGE}
// CODE
    static String crew(Player p){return "";}
    public static void main(String[] a){
        LOGGER.setLevel(Level.OFF);final Player boss=new Player(1,Kind.TANK,50,9000),healer=new Player(2,Kind.HEALER,50,5000),poor=new Player(3,Kind.FIGHTER,50,4999),young=new Player(4,Kind.FIGHTER,40+6,0),fighter=new Player(5,Kind.MAGE,50,5000);young.free=true;
        World.all.addAll(List.of(boss,healer,poor,young,fighter));PhantomHunterManager.fare=5000;
        assert assemble(boss,1)&&PhantomHunterParty.crew.containsAll(List.of(2,4,5))&&!PhantomHunterParty.crew.contains(3):PhantomHunterParty.crew;
        // Самому не доехать — не собирает; место рядом — зовёт и бедных.
        PhantomHunterParty.crew=null;boss.adena=4999;assert !assemble(boss,1)&&PhantomHunterParty.crew==null;
        PhantomHunterManager.fare=0;World.all.remove(fighter);assert assemble(boss,1)&&PhantomHunterParty.crew.contains(3);
        // Лекарь в лавке или по делам в городе отказал бы. Берём второго, который сейчас на охоте.
        final Player active=new Player(6,Kind.HEALER,50,9000);
        World.all.add(active);
        healer.hunting=false;
        assert assemble(boss,2)&&PhantomHunterParty.crew.contains(6)&&!PhantomHunterParty.crew.contains(2):PhantomHunterParty.crew;
        // Если нет доступного лекаря, подмена профетом, без принудительного закрытия лавки.
        active.hunting=false;
        World.all.add(new Player(7,Kind.BUFFER,50,9000));
        assert assemble(boss,3)&&PhantomHunterParty.crew.contains(7)&&!PhantomHunterParty.crew.contains(2):PhantomHunterParty.crew;
    }
}
class Party{int getMemberCount(){return 4;}}
class Player{final int id,level;final Check.Kind kind;long adena;boolean free,hunting=true;Player(int id,Check.Kind kind,int level,long adena){this.id=id;this.kind=kind;this.level=level;this.adena=adena;}int getObjectId(){return id;}int getLevel(){return level;}String getName(){return "p"+id;}long getAdena(){return adena;}Party getParty(){return new Party();}double calculateDistance2D(Player p){return id;}}
class World{static final List<Player> all=new ArrayList<>();static List<Player> getPlayers(){return all;}}
class PhantomPartyRoster{static Check.Kind kindOf(Player p){return p.kind;}}class PhantomRelations{static boolean isHunter(Player p){return true;}}class PhantomDayCycle{static int mix(String s,int a,int b,int c){return 1;}}class PhantomSupport{static boolean townBuffer(){return true;}}class PhantomPackLeader{}
class PhantomHunterParty{static List<Integer> crew;static PhantomHunterParty getInstance(){return new PhantomHunterParty();}boolean wouldJoin(Player a,Player b,long now){return true;}int warmth(Player a,Player b){return 0;}boolean pack(Player p,List<Integer> all,long now){crew=all;return true;}}
class PhantomHunterManager{static long fare;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}long packFare(Player p){return fare;}boolean isHunting(Player p){return p.hunting;}boolean freeForRaid(Player p,long now){return true;}static boolean teleportFree(Player p){return p.free;}}
"""

MEETING = r"""
class Check{
    static final int WALK=3000,ARRIVED=100,STAND=50,NEAR=500;static final long FIGHT_GRACE=1,LOST=100000;static final Logger LOGGER=Logger.getLogger("meet");enum Drive{NONE,FIGHTS,DONE}enum State{OPEN,THERE}
    static class Walk{long fight,since;boolean left;int tries;}static class Meeting{int x=50000,y,z,player=2;String place="Гиран",name="Друг";State state=State.OPEN;void arrive(long now){state=State.THERE;}}
    final Map<String,Meeting> _meetings=new HashMap<>();final Map<Integer,Walk> _walks=new HashMap<>();final Map<Integer,Long> _called=new HashMap<>();static final List<String> told=new ArrayList<>();
    static boolean enabled(){return true;}static long patience(){return 0;}boolean busy(Player p,Meeting m,long now){return false;}void save(String n){}void remove(String n,String why){_meetings.remove(n);}static void whisper(Player a,Player b,String s){told.add(s);}static void go(Player p,Location at){}
// CODE
    public static void main(String[] a){
        LOGGER.setLevel(Level.OFF);final Check c=new Check();final Player p=new Player(1),friend=new Player(2);World.all.put(2,friend);
        // Хватает — платит и едет.
        c._meetings.put(p.getName(),new Meeting());p.adena=7000;PhantomFares.price=5000;c.drive(p,10,false);assert p.adena==2000&&p.x==50000&&PhantomHunterManager.left==1;
        // Не хватает — никуда не уходит, друг узнаёт почему, встречи больше нет.
        p.x=0;c._walks.clear();assert c.drive(p,20,false)==Drive.NONE&&p.x==0&&p.adena==2000&&PhantomHunterManager.left==1&&c._meetings.isEmpty()&&told.size()==1&&told.get(0).contains("не хватает"):told;
        // Друга нет в игре — встреча остаётся: извинится, когда он придёт.
        World.all.clear();c._meetings.put(p.getName(),new Meeting());assert c.drive(p,30,false)==Drive.NONE&&p.x==0&&c._meetings.size()==1&&told.size()==1;
        // Ключ выключен — как раньше, даром.
        PhantomFares.on=false;c.drive(p,40,false);assert p.x==50000&&p.adena==2000;
    }
}
class Location{int x;Location(int x,int y,int z){this.x=x;}}
class Player extends Location{void sendMessage(String text){}final int id;long adena;Player(int id){super(0,0,0);this.id=id;}int getObjectId(){return id;}String getName(){return "p"+id;}int getZ(){return 0;}int getX(){return x;}int getY(){return 0;}Object getParty(){return null;}boolean isInParty(){return false;}boolean isDead(){return false;}boolean isTeleporting(){return false;}boolean isInCombat(){return false;}boolean isInsideZone(ZoneId z){return true;}boolean isAutoPlaying(){return false;}boolean isOnline(){return true;}boolean isMoving(){return false;}Player getAI(){return this;}void setIntentionActive(){}double calculateDistance2D(Location l){return Math.abs(l.x-x);}double calculateDistance3D(Location l){return calculateDistance2D(l);}void teleToLocation(Location l,boolean r){x=l.x;}}
enum ZoneId{PEACE}class World{static final Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}class PhantomDuel{static Object attacker(Player p){return null;}}class PhantomMeetingModel{static boolean goes(Object m,long now,long p){return true;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return null;}void startAutoPlay(Player p){}void stopAutoPlay(Player p){}}class PhantomNewYear{static Location arrival(int x,int y,int z,int id){return new Location(x,y,z);}}class PhantomSpeech{static boolean en(){return false;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomFares{static boolean on=true;static long price;static boolean enabled(){return on;}static boolean affords(Player p,Location to){return !on||p.adena>=price;}}
class PhantomHunterManager{static int left;static PhantomHunterManager getInstance(){return new PhantomHunterManager();}void leaveForMeeting(Player p,long now){left++;}static boolean payTrip(Player p,Location to){if(p.adena<PhantomFares.price)return false;p.adena-=PhantomFares.price;return true;}}
"""


if __name__ == "__main__":
    unittest.main()
