# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Караван между городами (раздел 4.241). Книга — настоящая, с настоящей кассой и кошельком High Five: обрыв перед каждым обращением к базе и после него. Ход каравана — настоящий класс на маленьком мире."""
import json
import math
import re
import unittest
import xml.etree.ElementTree as ET

from l2hub import worlds

try:
    from .test_craft_chain import store as craft_store
    from .test_escrow import CORE, ENGINE, IMPORTS, MODS, ROOT, WORLD, body, money, nested
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_craft_chain import store as craft_store
    from test_escrow import CORE, ENGINE, IMPORTS, MODS, ROOT, WORLD, body, money, nested
    from test_hunter_market_chat import method, run_java, source

INI = ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini"
ROADS = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubCaravanRoads.xml"


def store():
    src = nested(body(source("CaravanStore")), "PhantomEscrow", "Deal", "Share")
    return nested(src, "PhantomCaravanModel", "Man") + body(source("CaravanModel"))


def caravan():
    src = nested(body(source("Caravan")), "PhantomCaravanModel", "End", "Man", "Road", "Side")
    src = nested(src, "PhantomCaravanStore", "Lot", "Trip")
    src = src.split("\t// ---------- Самопроверка ----------")[0] + "\tvoid tested(){}\n\t// ---------- Дороги ----------" + src.split("\t// ---------- Дороги ----------")[1]
    src = src.replace("return SingletonHolder.INSTANCE;", "return Check.caravan;").replace("private PhantomCaravan()", "PhantomCaravan()").replace("System.currentTimeMillis()", "Check.now").replace('new File("data/L2HubCaravanRoads.xml")', "Check.FILE")
    return re.sub(r"(?<![\w.])tr\(", "PhantomText.tr(", src).replace("public final class", "class") + body(source("CaravanModel"))


def store_only():
    return store().split("final class PhantomCaravanModel")[0]


def top(src):
    """Классы верхнего уровня: имя -> текст."""
    out, at = {}, 0
    for m in re.finditer(r"(?:/\*\*[^/]*\*/\n)?(?:final |abstract )*(?:class|enum|record|interface) (\w+)", src):
        if m.start() < at:
            continue
        i = src.index("{", m.end())
        depth, j = 0, i
        while True:
            depth += {"{": 1, "}": -1}.get(src[j], 0)
            j += 1
            if not depth:
                break
        out[m[1]], at = src[m.start():j], j
    return out


def real_world():
    """Мир настоящей кассы, в котором пешки ещё и ходят: заглушки хода — из LIVE_WORLD, всё про вещи и деньги — из WORLD."""
    base, live = top(WORLD), top(LIVE_WORLD)
    for name in ("PhantomCaravanStore", "PhantomEscrow", "PhantomCraftChainStore", "PhantomManager", "ItemTemplate", "ItemData", "Item", "Player", "PhantomHunterOutfit"):
        del live[name]
    creature = live["Creature"].replace("class Creature{", "class Creature{Player asPlayer(){return null;}")
    player = base["Player"]
    for a, b in (("boolean pawn,offline,dead;", "boolean pawn,offline;"), ("Clan home;Clan getClan(){return home;}", ""), ("int x;boolean isInvisible", "boolean isInvisible"), ("double calculateDistance2D(Player p){return Math.abs(x-p.x);}", ""),
                 ("boolean isDead(){return dead;}", ""), ("final String name;", ""), ("void teleToLocation(Location to,boolean r){x=to.x;}", "void teleToLocation(Location l,boolean r){x=l.x;y=l.y;to=null;}"), ("boolean isInCombat(){return false;}", "boolean isInCombat(){return combat;}"),
                 ("boolean isMoving(){return false;}", "boolean isMoving(){return to!=null;}"), ("this.id=id;this.name=name;account", "this.id=id;this.name=name;super.name=name;account")):
        assert player.count(a) == 1, a
        player = player.replace(a, b)
    player = player.replace("{", "{final String name;boolean poor;int paid,refused;" + WALKER, 1)
    world = base["World"].replace("static final Map<Integer,Player> players=", "static Collection<Player> getPlayers(){return players.values();}static final Map<Integer,Player> players=")
    old = re.search(r"static <T> List<Player> getVisibleObjectsInRange.*\n", world)[0]
    world = world.replace(old, "@SuppressWarnings(\"unchecked\") static <T> List<T> getVisibleObjectsInRange(Creature at,Class<T> c,int range){final List<T> l=new ArrayList<>();if((Class<?>)c==Player.class)for(Player o:players.values())if(o!=at&&o.calculateDistance2D(at)<=range)l.add((T)o);return l;}\n")
    base.update(Creature=creature, Player=player, World=world)
    for name in ("Location", "ZoneId"):
        base[name] = live[name] if name == "Location" else base[name]
    live = {name: src for name, src in live.items() if name not in base}
    live["PhantomCraftChain"] = live["PhantomCraftChain"].replace("static Item stack(Player p,int i){return p.stock?new Item():null;}", "static Item stack(Player p,int i){return p.stock?p.bag.getItemByItemId(i):null;}")
    live["TradeItem"] = live["TradeItem"].replace("new Item()", "null")
    return "\n".join([*base.values(), *live.values(), "class PhantomHunterOutfit{static Creature victimOf(Monster m){return m.getTarget();}static long spareAdena(Player p){return p.getAdena();}}"]) + "\n"


class CaravanTest(unittest.TestCase):
    def test_every_break(self):
        run_java(self, IMPORTS + STORE + ENGINE + WORLD + "class PhantomText{static String tr(String s){return s;}}\n" + money() + craft_store() + store())

    def test_busy_supplier_does_not_claim_other_stock(self):
        """Первый продаёт уголь. Его запас руды не мешает купить руду у второго."""
        src = caravan().replace("private record Offer(", "record Offer(").replace(
            "private static List<Offer> offers(", "static List<Offer> offers(")
        world = LIVE_WORLD.replace("return p.stock?new Item():null;",
                                   "if(!p.stock||p.id==2&&i==500)return null;Item s=new Item();s.id=i;return s;")
        run_java(self, LIVE_IMPORTS + OFFERS + world + src)

    def test_road(self):
        run_java(self, LIVE_IMPORTS + LIVE + LIVE_WORLD + caravan())

    def test_whole_trip_on_real_book(self):
        """Сквозной: настоящий караван, настоящая книга, касса и кошелёк. Дошёл, ограблен, погиб, отменён, сбой посреди закупки — рейс закрыт, деньги и вещи сошлись."""
        run_java(self, LIVE_IMPORTS + IMPORTS + WHOLE + ENGINE + real_world() + money() + craft_store() + store_only() + caravan())

    def test_no_foreign_party(self):
        """Настоящие ответы на приглашение и отбор: участник каравана занят для всех, выбывший — нет."""
        parts = "\n".join(method("HunterManager", head).replace("private ", "") for head in ("public boolean isHunting(", "boolean hunts(", "static boolean awaited(", "String inviteRefusal(", "String clanInviteRefusal(", "Player callToSpot(",
                          "static boolean booked(", "static boolean engaged(", "boolean sortieFree(", "boolean festive(", "boolean freeForRaid(", "private boolean freeForGroup(", "boolean canAnswer(", "static boolean leavesSoon("))
        self.assertIn("PhantomHunterManager.leavesSoon(hunter, now)", method("Mentors", "private boolean canTeach("))
        self.assertIn("PhantomHunterManager.booked(p)", method("Raid", "private Plan orderPlan("))
        # Пачку патилидер набирает только отсюда.
        self.assertIn("PhantomHunterManager.getInstance().freeForRaid(other, now)", method("PackLeader", "private static boolean assemble("))
        # Смерть: строки до вычёркивания из каравана и условие «дальше мобы послабее» — настоящие.
        killed, died = method("HunterManager", "private void onKilled("), method("HunterManager", "private void died(")
        fell = "PhantomCaravan.fell(player, enemy);"
        parts += "static void killed(Hunter hunter,Player player,Player enemy){" + killed[killed.index("\t\t// До fell:"):killed.index(fell) + len(fell)] + "}\n"
        parts += "static boolean shies(Hunter hunter,Player player,long now){final boolean slain=false;return " + re.search(r"\n\t+if \((!slain .*)\)\n", died)[1] + ";}\n" + re.search(r"static final long SLAIN_TIME = [^;]+;", source("HunterManager"))[0]
        run_java(self, IMPORTS + INVITES.replace("/* методы */", parts))
        # Кого ждёт другое дело, тот сам пачку не собирает; занятого соседа с кача не зовёт.
        self.assertIn("!leavesSoon(player, now) && PhantomHunterParty.getInstance().tick(player, hunter.template, now)", source("HunterManager"))
        self.assertIn("if (leavesSoon(player, now))", method("HunterManager", "private boolean strategy("))
        around = method("HunterParty", "public boolean tick(")
        self.assertIn("isHunting(other) || PhantomEvents.getInstance().isBusy(other) || PhantomOlympiad.getInstance().isBusy(other) || (PhantomRaid.getInstance().raidOf(other) != null))", around)

    def test_long_deal_and_meeting(self):
        """Встреча внутри рейса мешает, до и после него — нет."""
        run_java(self, MEETING.replace("/* метод */", method("MeetingModel", "static boolean during(")))

    def test_model(self):
        run_java(self, IMPORTS + MODEL + body(source("CaravanModel")))

    def test_roads_file(self):
        """Дорога — цепочка коротких прямых между своими городами: длиннее Mobius ведёт без геодаты. Саму геодату проверяет tools/caravan_roads.py --check."""
        roads = list(ET.parse(ROADS).getroot().iter("road"))
        self.assertIn(("Oren Castle Town", "Giran Castle Town"), [(r.get("from"), r.get("to")) for r in roads])
        ends = {}
        for road in roads:
            points = [tuple(int(p.get(k)) for k in "xyz") for p in road.iter("point")]
            self.assertLessEqual(max(math.dist(a[:2], b[:2]) for a, b in zip(points, points[1:])), 1501)
            self.assertLess(abs(sum(math.dist(a[:2], b[:2]) for a, b in zip(points, points[1:])) - int(road.get("length"))), 100)
            for town, at in ((road.get("from"), points[0]), (road.get("to"), points[-1])):
                self.assertLess(math.dist(ends.setdefault(town, at)[:2], at[:2]), 300, town)

    def test_wiring(self):
        manager = source("HunterManager")
        self.assertLess(manager.index("PhantomCaravan.getInstance().control(residents, now)"), manager.index("\n\t\tif (_wanted)\n"))
        think = manager[manager.index("private void think("):]
        self.assertLess(think.index("PhantomSiege.getInstance().drive("), think.index("PhantomCaravan.getInstance().drive("))
        damaged = method("HunterManager", "private void onDamaged(")
        self.assertLess(damaged.index("PhantomCaravan.struck(player, enemy)"), damaged.index("PhantomPk.getInstance().fleeFromAttacker"))
        killed = method("HunterManager", "private void onKilled(")
        self.assertLess(killed.index("PhantomCaravan.fell(player, enemy)"), killed.index("addGrudge("))
        self.assertIn("|| PhantomCaravan.busy(player)", source("Events"))
        # Вещи выдаёт книга заказов: её надо разбудить и при выключенных заказах.
        self.assertRegex(source("CraftChain"), r"void wake\(\)\s*\{\s*_absent = false;\s*_nextWork = 0;")
        for name in ("Caravan", "CaravanCommand"):
            live = source(name).split("// ---------- Самопроверка ----------")[0]
            self.assertNotRegex(live, r"addAdena|reduceAdena|addItem\(|destroyItem|DatabaseFactory", name)
        for path in ("phantoms/core", "phantoms/ct26_highfive"):
            world = (ROOT / path / "java/org/l2jmobius/gameserver/managers/world/X10World.java").read_text(encoding="utf8")
            for head in ("ambush(int x, int y, int z, int level, int count)", "sic(Creature mob, Player prey)", "dismiss(Creature mob)", "long mobAdena(int level)"):
                self.assertEqual(world.count(head), 1, path + head)
        self.assertRegex(world, r"new Monster\(template\)\s*\{\s*@Override\s*public boolean isAggressive\(\)\s*\{\s*return false;")

    def test_tick_has_no_database(self):
        src = source("Caravan")
        for name in ("void control(", "private void watch(", "private void gather(", "PhantomEvents.Drive drive(", "private void lead(", "private void raid(", "private void close(", "String ask(", "View view(", "static void fell(", "static boolean busy("):
            start = src.index(name)
            self.assertNotRegex(src[start:src.index("\n\t}\n", start)], r"PhantomCaravanStore|PhantomEscrow\.(?!supported|ready)", name)
        self.assertRegex(src, r"synchronized \(PhantomEscrow\.DESK\)\s*\{\s*work\(")

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        ini = INI.read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        switch, = [s for s in table["switches"] if s["id"] == "caravan"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("CaravanEnabled", False, ["ct26_highfive"]))
        self.assertIn("\nCaravanEnabled = False\n", ini)
        for cid in MODS:
            path = ROOT / "phantoms" / cid / "config.json"
            if path.is_file():
                self.assertNotIn("CaravanEnabled", path.read_text(encoding="utf8"), "автор включит сам")
        # Один только караван ничего не везёт: окно и подсказка называют, откуда берётся спрос.
        self.assertIn({"fields": ["caravan"], "needs": ["scarcity"], "or": ["craftchain"]}, table["requires"])
        hint = ini[:ini.index("\nCaravanEnabled = ")].rsplit("\n\n", 1)[1]
        for word in ("HunterScarcity", "HunterCraftChain", ".wtb"):
            self.assertIn(word, hint)
        wanted = method("Caravan", "private static Map<Integer, Long> wanted(")
        for word in ("PhantomScarcity.scarce()", "PhantomCraftChain.missing()", "PhantomRequests.missing()"):
            self.assertIn(word, wanted)
        page, = [p for p in table["pages"] if p["id"] == "event-caravan"]
        shown = [key[0] for sub in page["subs"] for key in sub.get("keys", [])]
        wanted = re.findall(r"(?m)^(Caravan\w+) = (\d+)$", ini)
        self.assertEqual(sorted(shown), sorted(key for key, _ in wanted))
        for key, value in wanted:
            self.assertRegex(config, rf'"{key}", {value}\)')

    def test_tables_known(self):
        tables = re.findall(r"CREATE TABLE IF NOT EXISTS (\w+)", source("CaravanStore"))
        self.assertEqual(len(tables), 3)
        code = (ROOT / "launcher/l2hub/worlds.py").read_text(encoding="utf8")
        for name in tables:
            self.assertRegex(code, rf"\b{name}\b")

    def test_lines_have_english(self):
        speech, text = source("Speech"), source("Text")
        for line in set(re.findall(r'"([^"\\\n]*[А-Яа-яё][^"\\\n]*)"', source("Caravan") + source("CaravanCommand"))):
            self.assertTrue(f'EN.put("{line}"' in speech or f'EN.put("{line}"' in text, line)


STORE = r"""
class Check {
    static final int COAL=100, ORE=200;
    static Player ann, bob, cat, dan, rob;
    static long now;
    static final long START=3000+2000+5000+0+0;

    static void world(){
        Db.wipe();World.clear();PhantomTownStop.blocked.clear();now=1000;
        ann=new Player(1,"Ann",3000);bob=new Player(2,"Bob",2000);cat=new Player(3,"Cat",5000);dan=new Player(4,"Dan",0);rob=new Player(5,"Rob",0);
        bob.put(COAL,50);cat.put(ORE,20);
        try{PhantomEscrow.create();PhantomCaravanStore.create();}catch(SQLException e){throw new AssertionError(e);}
    }
    static List<Player> all(){return List.of(ann,bob,cat,dan,rob);}
    static void reboot(){PhantomTownStop.blocked.clear();World.clear();ann=ann.reload();bob=bob.reload();cat=cat.reload();dan=dan.reload();rob=rob.reload();}
    static Player settle(Player p){if(PhantomTownStop.blocked.contains(p))return p.reload();p.updateDatabase();return p;}
    static void settleDown(){ann=settle(ann);bob=settle(bob);cat=settle(cat);dan=settle(dan);rob=settle(rob);}
    static long num(Map<String,Object> r,String c){return ((Number)r.get(c)).longValue();}
    static long items(int item){return Db.rows("items").stream().filter(r->num(r,"item_id")==item).mapToLong(r->num(r,"count")).sum();}
    static long due(int item){return Db.rows("l2hub_craft_due").stream().filter(r->num(r,"item")==item).mapToLong(r->num(r,"rest")).sum();}
    static long lots(int item,String... states){return Db.rows("l2hub_caravan_lot").stream().filter(r->num(r,"item")==item&&List.of(states).contains(r.get("state"))).mapToLong(r->num(r,"amount")).sum();}
    /** Пропало в дороге: из партии минус то, что досталось грабителям. */
    static long lost(int item){return lots(item,"GONE")-Db.rows("l2hub_craft_due").stream().filter(d->Db.rows("l2hub_caravan_lot").stream().anyMatch(l->num(l,"id")==-num(d,"job")&&num(l,"item")==item&&"GONE".equals(l.get("state")))).mapToLong(d->num(d,"amount")).sum();}
    static void same(String where){
        final long money=items(57)+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");
        assert money==START:where+": adena "+money;
        assert items(COAL)+lots(COAL,"LOADED","PAID")+due(COAL)+lost(COAL)==50:where+": coal "+items(COAL)+" "+lots(COAL,"LOADED","PAID")+" "+due(COAL)+" "+lost(COAL);
        assert items(ORE)+lots(ORE,"LOADED","PAID")+due(ORE)+lost(ORE)==20:where+": ore";
        assert lost(COAL)>=0&&lost(ORE)>=0:where;
    }
    static PhantomCaravanModel.Man man(Player p,boolean live,long seconds,long cap){return new PhantomCaravanModel.Man(p.id,p.name,live,seconds,cap);}
    static long trip;
    static void load()throws SQLException{
        trip=PhantomCaravanStore.start("A>B","Dan",now);
        PhantomCaravanStore.buy(trip,ann,bob,bob.bag.getItemByItemId(COAL),40,800,"coal",now);
        PhantomCaravanStore.buy(trip,ann,cat,cat.bag.getItemByItemId(ORE),20,400,"ore",now);
        PhantomEscrow.payOut(now);
    }
    static void giveAll()throws SQLException{for(var due:PhantomCraftChainStore.waiting())PhantomCraftChainStore.give(World.getPlayer(due.owner()),due,due.rest(),due.item(),null,0,now);}
    interface Steps{void run()throws SQLException;}
    /** Довезли: уголь продан Кэт, руду никто не взял. */
    static void arrived()throws SQLException{
        load();PhantomCaravanStore.depart(trip);PhantomCaravanStore.depart(trip);
        PhantomCaravanStore.arrive(trip,List.of(man(dan,false,60,0),man(rob,true,60,50)),5000);
        for(var lot:PhantomCaravanStore.lots("PAID"))if(lot.item()==COAL){PhantomCaravanStore.sell(lot,cat,1600,40,"coal",now);PhantomCaravanStore.sell(lot,cat,1600,40,"coal",now);}
        PhantomCaravanStore.back(trip,now);PhantomCaravanStore.back(trip,now);PhantomEscrow.payOut(now);giveAll();
    }
    static void robbed()throws SQLException{
        load();PhantomCaravanStore.depart(trip);PhantomCaravanStore.depart(trip);
        for(int i=0;i<2;i++)PhantomCaravanStore.rob(trip,List.of(man(rob,false,60,0),man(dan,true,60,100)),50,now);
        PhantomCaravanStore.lose(trip,now);PhantomCaravanStore.back(trip,now);giveAll();
    }
    static void lostAll()throws SQLException{load();PhantomCaravanStore.depart(trip);PhantomCaravanStore.lose(trip,now);PhantomCaravanStore.back(trip,now);giveAll();}
    static void calledOff()throws SQLException{load();PhantomCaravanStore.back(trip,now);giveAll();}

    static void recover()throws SQLException{
        PhantomCaravanStore.mend(now);
        for(var one:PhantomCaravanStore.trips())PhantomCaravanStore.back(one.id(),now);
        PhantomEscrow.payOut(now);giveAll();
    }
    static int breaks(String name,Steps steps)throws SQLException{
        int runs=0;
        for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();Db.arm(fault,at);
                boolean killed=false;
                try{steps.run();}catch(Killed e){killed=true;}catch(SQLException|RuntimeException e){}
                final boolean fired=Db.fired;Db.arm(Db.Fault.NONE,0);
                final String where=name+" "+fault+" at "+at;
                if(killed)reboot();else settleDown();
                same(where+", after the break");
                recover();settleDown();same(where+", recovered");
                recover();settleDown();same(where+", again");
                assert PhantomCaravanStore.trips().isEmpty()&&PhantomEscrow.open("cargo").isEmpty()&&PhantomEscrow.open("carsale").isEmpty()&&PhantomCraftChainStore.waiting().isEmpty():where;
                assert Db.sum("l2hub_escrow_due","rest")==0&&lots(COAL,"NEW","LOADED","PAID")==0&&lots(ORE,"NEW","LOADED","PAID")==0:where;
                for(Player p:all())for(int item:new int[]{57,COAL,ORE})assert p.has(item)==Db.bag(p.id,item):where+" "+p.name+" "+item;
                assert rob.purse()<=50:where+": a live guard got more than the cap, "+rob.purse();
                if(!fired)break;
                runs++;
            }
        }
        return runs;
    }

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        world();load();
        assert bob.purse()==2800&&cat.purse()==5400&&ann.purse()==1800&&bob.has(COAL)==10&&cat.has(ORE)==0:bob.purse()+" "+cat.purse()+" "+ann.purse();
        world();arrived();same("arrived");
        // Прибыль 800, охране 40 %: возница 160, живому — предел 50, остальное вкладчику.
        assert cat.has(COAL)==40&&cat.purse()==5400-1600&&dan.purse()==160&&rob.purse()==50&&ann.purse()==1800+1600-210&&ann.has(ORE)==20:cat.purse()+" "+dan.purse()+" "+rob.purse()+" "+ann.purse();
        world();robbed();same("robbed");
        // Половина груза: живому — не дороже 100 аден (по 20 за штуку), остальное пешке; вкладчику ничего.
        assert dan.has(COAL)+dan.has(ORE)==5&&rob.has(COAL)+rob.has(ORE)==25&&ann.purse()==1800&&ann.has(COAL)==0:dan.has(COAL)+" "+rob.has(COAL)+" "+rob.has(ORE);
        world();lostAll();same("lost");assert lost(COAL)==40&&lost(ORE)==20&&due(COAL)==0&&ann.purse()==1800;
        world();calledOff();same("called off");assert ann.has(COAL)==40&&ann.has(ORE)==20;

        final int a=breaks("arrived",Check::arrived),b=breaks("robbed",Check::robbed),c=breaks("lost",Check::lostAll),d=breaks("called off",Check::calledOff);
        assert a>900&&b>600&&c>500&&d>400:a+" "+b+" "+c+" "+d;

        // Лишнего, чужого и без денег не берут; закрытый рейс груза не принимает.
        world();trip=PhantomCaravanStore.start("A>B","Dan",now);
        final var coal=bob.bag.getItemByItemId(COAL);
        assert !PhantomCaravanStore.buy(trip,ann,bob,coal,51,100,"x",now)&&!PhantomCaravanStore.buy(trip,ann,bob,coal,10,3001,"x",now);same("refused");
        assert ann.purse()+Db.sum("l2hub_escrow_due","rest")==3000&&bob.has(COAL)==50;
        PhantomCaravanStore.back(trip,now);
        boolean refused=false;try{PhantomCaravanStore.buy(trip,ann,bob,coal,1,1,"x",now);}catch(SQLException e){refused=true;}assert refused;
        PhantomEscrow.payOut(now);
        // Кассу закрыли без нас, а вещь уже у каравана: она возвращается продавцу, деньги — вкладчику.
        int orphans=0;
        for(int at=1;at<200;at++){
            world();Db.arm(Db.Fault.KILL_AFTER,at);try{load();}catch(Killed e){}Db.arm(Db.Fault.NONE,0);reboot();
            if(lots(COAL,"LOADED")==0||PhantomEscrow.open("cargo").isEmpty())continue;
            PhantomEscrow.settle(PhantomEscrow.open("cargo").get(0).id(),null,true,now);recover();settleDown();same("orphan");
            assert bob.has(COAL)==50&&bob.purse()==2000&&ann.purse()==3000:bob.has(COAL)+" "+ann.purse();orphans++;
        }
        assert orphans>0;
        // Из пути — либо довёз, либо ограбили, но не оба.
        world();load();PhantomCaravanStore.depart(trip);PhantomCaravanStore.arrive(trip,List.of(man(dan,false,1,0)),5000);
        PhantomCaravanStore.rob(trip,List.of(man(rob,false,1,0)),50,now);PhantomCaravanStore.lose(trip,now);assert lots(COAL,"PAID")==40&&due(COAL)==0;
        PhantomCaravanStore.depart(trip);assert "MARKET".equals(PhantomCaravanStore.trips().get(0).state());
        // Покупателю не по карману — партия осталась, деньги целы.
        assert !PhantomCaravanStore.sell(PhantomCaravanStore.lots("PAID").get(0),dan,1600,40,"x",now)&&lots(COAL,"PAID")==40;same("poor buyer");
        // Уборка: ждущую вещь не трогает, выданное и закрытое убирает.
        PhantomCaravanStore.back(trip,now);PhantomCaravanStore.tidy(now+40L*86400000);assert Db.count("l2hub_caravan")==1;
        giveAll();PhantomCaravanStore.tidy(now+40L*86400000);assert Db.count("l2hub_caravan")==0&&Db.count("l2hub_caravan_lot")==0&&Db.count("l2hub_craft_due")==0;
        System.out.println("OK");
    }
}
"""

MODEL = r"""
class Check {
    static PhantomCaravanModel.Man man(int who,boolean live,long seconds,long cap){return new PhantomCaravanModel.Man(who,"m"+who,live,seconds,cap);}
    public static void main(String[] args){
        final Random random=new Random(1);
        for(int n=0;n<500;n++){
            final var places=PhantomCaravanModel.ambushes(100000,3,random);
            assert places.size()==3&&places.get(0)>=12000&&places.get(2)<=88000&&places.get(1)-places.get(0)>9000&&places.get(2)-places.get(1)>9000:places;
            // Доли: ни адены сверх прибыли, живому не сверх предела, отрицательных нет.
            final List<PhantomCaravanModel.Man> men=new ArrayList<>();for(int i=0;i<1+random.nextInt(8);i++)men.add(man(i,random.nextBoolean(),random.nextInt(3000),random.nextInt(5000)));
            final long profit=random.nextInt(200000)-50000;final Map<Integer,Long> got=new HashMap<>(Map.of(0,1000L));
            final var pay=PhantomCaravanModel.pay(profit,40,men,got);
            assert pay.values().stream().mapToLong(v->v).sum()<=Math.max(0,profit)*40/100&&pay.values().stream().allMatch(v->v>0);
            for(var m:men)if(m.live())assert pay.getOrDefault(m.who(),0L)<=Math.max(0,m.cap()-got.getOrDefault(m.who(),0L));
            final Map<Integer,Long> taken=new HashMap<>();long all=0,first=0;
            for(int lot=0;lot<3;lot++){final long amount=random.nextInt(500);first+=amount*50/100;all+=PhantomCaravanModel.loot(amount,50,30,men,taken).values().stream().mapToLong(v->v).sum();}
            assert all<=first;for(var m:men)if(m.live())assert taken.getOrDefault(m.who(),0L)<=m.cap();
            if(men.stream().anyMatch(m->!m.live()))assert all==first:all+" "+first;
        }
        assert PhantomCaravanModel.pay(-5,40,List.of(man(1,false,10,0)),Map.of()).isEmpty();
        // Предел: 2 моба в минуту по 1000 аден за 30 минут.
        assert PhantomCaravanModel.cap(1000,1800,2)==60000&&PhantomCaravanModel.cap(1000,0,2)==0;
        assert PhantomCaravanModel.earned(500,1000)&&!PhantomCaravanModel.earned(499,1000)&&!PhantomCaravanModel.earned(0,0);
        for(long price=1;price<500;price++)assert PhantomCaravanModel.buyPrice(price)>price/2;
        assert PhantomCaravanModel.sellPrice(130,0)==130&&PhantomCaravanModel.sellPrice(130,110)==110&&PhantomCaravanModel.count(50,100,10,300)==30&&PhantomCaravanModel.count(50,20,10,300)==20&&PhantomCaravanModel.count(5,5,0,9)==0;
        final var road=new PhantomCaravanModel.Road("A","B",20,new int[][]{{0,0,0},{100,0,10},{100,100,20}});
        assert road.length()==200&&road.passed(1)==100&&road.place(50)[0]==50&&road.place(150)[1]==50&&road.place(150)[2]==15&&road.place(-5)[0]==0&&road.place(999)[1]==100;
        assert !PhantomCaravanModel.goes(true,false,0,5)&&!PhantomCaravanModel.goes(false,true,4,5)&&PhantomCaravanModel.goes(false,true,5,5)&&PhantomCaravanModel.goes(false,false,0,5);
        assert PhantomCaravanModel.town("Oren Castle Town",true,false).equals("Орена")&&PhantomCaravanModel.town("Giran Castle Town",false,true).equals("Giran");
        System.out.println("OK");
    }
}
"""

LIVE_IMPORTS = "import java.io.*;import java.sql.SQLException;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.function.*;import java.util.logging.*;import javax.xml.parsers.*;import org.w3c.dom.Element;import org.w3c.dom.NodeList;\n"

OFFERS = r"""
class Check {
    static final File FILE=new File(".");
    static PhantomCaravan caravan;
    static long now;
    public static void main(String[] args){
        Player a=new Player(1,"A",0),b=new Player(2,"B",0);
        a.stock=b.stock=true;
        var sellers=List.of(a,b);
        var wanted=Map.of(500,400L,501,300L);
        var best=PhantomCaravan.offers(sellers,wanted,Set.of());
        assert best.size()==2:"offers="+best;
        assert best.get(0).item()==500 && best.get(0).seller()==a;
        assert best.get(1).item()==501 && best.get(1).seller()==b;
        assert PhantomCaravan.offers(sellers,wanted,Set.of(500)).size()==1;
        assert PhantomCaravan.offers(List.of(a),wanted,Set.of()).size()==1;
        assert PhantomCaravan.offers(List.of(b),wanted,Set.of()).get(0).item()==501;
    }
}
"""

LIVE = r"""
class Check {
    static final File FILE=Files.roads();
    static PhantomCaravan caravan;
    static Player ann, bob, cat, dan, eve, rob, max, kid;
    static long now;
    static void world()throws Exception{
        World.all.clear();ThreadPool.tasks.clear();PhantomChat.lines.clear();PhantomNews.news.clear();X10World.mobs.clear();PhantomCaravanStore.wipe();PhantomTownNames.siege=false;PhantomHunterOutfit.poor=false;PhantomHunterManager.busy.clear();PhantomMeetings.at.clear();PhantomConsta.at.clear();PhantomCompanionManager.hits.clear();
        PhantomHuntersConfig.CARAVAN_ENABLED=true;PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE=0;PhantomHuntersConfig.CARAVAN_AMBUSHES=1;
        ann=new Player(1,"Ann",0);bob=new Player(2,"Bob",100);cat=new Player(3,"Cat",200);dan=new Player(4,"Dan",300);
        eve=new Player(5,"Eve",0);eve.live=true;max=new Player(6,"Max",0);max.live=true;kid=new Player(7,"Kid",0);kid.live=true;kid.level=15;
        ann.crafter=true;ann.stock=true;
        rob=null;
        
        now=System.currentTimeMillis();caravan=new PhantomCaravan();
    }
    static List<Player> pawns(){return World.all.values().stream().filter(p->!p.live).toList();}
    /** Десять секунд мира: проход, рабочий поток, тик каждого раз в секунду, все идут и бьют. */
    static void step(){
        caravan.control(pawns(),now);ThreadPool.drain(now);
        for(int i=0;i<10;i++){now+=1000;for(Player p:List.copyOf(World.all.values())){if(!p.live&&p.online)p.drive=caravan.drive(p,now);p.walk();}}
    }
    static void until(BooleanSupplier done,int steps){for(int i=0;i<steps;i++){if(done.getAsBoolean())return;step();}assert done.getAsBoolean():"not reached: "+PhantomCaravanStore.log;}
    static void gathered()throws Exception{world();caravan.control(pawns(),now);now+=16*60000L;until(()->!PhantomChat.lines.isEmpty(),10);}
    static boolean road(){final var v=caravan.view(eve,now);return v!=null&&v.road();}
    static void leave(){until(Check::road,80);}

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Собрались: крик, груз куплен, возница — гном-крафтер, охрана — остальные; живые сами собой никуда не попали.
        gathered();
        assert PhantomCaravanStore.log.equals("start buy ")&&PhantomCaravan.busy(ann)&&PhantomCaravan.busy(bob)&&!PhantomCaravan.busy(eve):PhantomCaravanStore.log;
        assert PhantomChat.lines.get(0).contains("Орена")&&PhantomChat.lines.get(0).contains("Гиран"):PhantomChat.lines;
        assert caravan.view(eve,now).guard()==null&&caravan.view(eve,now).guards()==3;
        // Запись — по слову; мелкого не берут, дважды не записывают.
        assert caravan.ask(kid,"guard").contains("уровень")&&caravan.ask(eve,"guard").contains("Ты в охране")&&caravan.ask(eve,"rob").contains("уже записан")&&caravan.ask(max,"rob").contains("грабителей")&&caravan.ask(max,"dance")==null;
        assert caravan.view(eve,now).guard()&&!caravan.view(max,now).guard()&&!PhantomCaravan.busy(eve):"a live player is free to walk away";
        eve.follow=ann;leave();assert ann.walking&&caravan.ask(kid,"guard").contains("уже в пути");
        // Засада: моб появляется впереди, возница стоит, охрана дерётся, потом идут дальше.
        until(()->!X10World.mobs.isEmpty(),200);final int at=ann.x;
        assert X10World.mobs.size()==5&&X10World.level==40:X10World.mobs.size();
        step();step();assert Math.abs(ann.x-at)<900&&PhantomCompanionManager.hits.stream().anyMatch(h->h.startsWith("Bob>mob"))&&PhantomCompanionManager.hits.stream().noneMatch(h->h.contains("Max")):PhantomCompanionManager.hits;
        X10World.mobs.forEach(m->m.dead=true);
        // Раненого ждут, но не дольше сорока секунд; здоровых не ждут.
        bob.hp=30;step();final int rest=ann.x;step();assert ann.x==rest;for(int i=0;i<4;i++)step();assert ann.x>rest;bob.hp=100;
        // Дорожный моб напал на возницу — стоят и бьют его; мирного и того, кто дерётся с прохожим, не трогают.
        final Monster wolf=new Monster(),lamb=new Monster();wolf.name="wolf";lamb.name="lamb";wolf.x=lamb.x=ann.x;lamb.target=kid;World.wild.add(wolf);World.wild.add(lamb);
        step();assert PhantomCompanionManager.hits.stream().noneMatch(h->h.endsWith("wolf"));wolf.x=ann.x;wolf.target=ann;step();final int stop=ann.x;step();
        assert ann.x==stop&&PhantomCompanionManager.hits.contains("Bob>wolf")&&PhantomCompanionManager.hits.stream().noneMatch(h->h.endsWith("lamb"));World.wild.clear();
        // Дошли: доля пешкам и живому с пределом, посторонним и грабителю — нет.
        until(()->PhantomCaravanStore.log.contains("arrive"),400);
        final var names=PhantomCaravanStore.men.stream().map(PhantomCaravanModel.Man::name).sorted().toList();
        assert names.equals(List.of("Ann","Bob","Cat","Dan","Eve")):names;
        final var live=PhantomCaravanStore.men.stream().filter(m->m.name().equals("Eve")).findFirst().orElseThrow();
        assert live.live()&&live.cap()==live.seconds()*2*600/60&&live.cap()>0:live;
        assert max.said.getLast().contains("добычи нет")&&eve.said.getLast().contains("доля придёт")&&PhantomNews.news.size()==1;
        // Отпущены: каждый один раз возвращается на кач и снова бегает.
        step();for(Player p:List.of(ann,bob,cat,dan))assert p.done==1&&!p.walking&&!PhantomCaravan.busy(p):p.name+" "+p.done;
        until(()->PhantomCaravanStore.trips().isEmpty(),100);assert PhantomCaravanStore.log.contains("sell")&&PhantomCaravanStore.log.contains("back"):PhantomCaravanStore.log;
        // Следующий — не раньше срока.
        final String was=PhantomCaravanStore.log;for(int i=0;i<60;i++)step();assert PhantomCaravanStore.log.equals(was);
        for(Player p:pawns())p.x=0;now+=3*3600000L;until(()->PhantomCaravanStore.log.length()>was.length(),20);

        // Живой охранник ушёл с полдороги — доли нет, караван дошёл без него.
        gathered();caravan.ask(eve,"guard");eve.follow=ann;leave();until(()->!X10World.mobs.isEmpty(),200);X10World.mobs.forEach(m->m.dead=true);eve.follow=null;eve.x=-50000;
        until(()->PhantomCaravanStore.log.contains("arrive"),400);assert PhantomCaravanStore.men.stream().noneMatch(m->m.name().equals("Eve"))&&eve.said.getLast().contains("доли нет");

        // Живой грабитель: пока не бьёт — не враг; убил возницу — добыча его, доля охраны сгорела.
        gathered();caravan.ask(max,"rob");caravan.ask(eve,"guard");leave();max.x=ann.x;max.y=ann.y;PhantomCompanionManager.hits.clear();step();
        assert PhantomCompanionManager.hits.isEmpty();
        max.target=ann;max.flag=1;max.combat=true;step();assert PhantomCompanionManager.hits.contains("Bob>Max"):PhantomCompanionManager.hits;
        assert PhantomCaravan.opposed(bob,max)&&!PhantomCaravan.opposed(bob,eve)&&!PhantomCaravan.opposed(bob,kid);
        max.x=ann.x;max.y=ann.y;ann.dead=true;PhantomCaravan.fell(ann,max);step();step();
        assert PhantomCaravanStore.log.endsWith("depart rob ")&&PhantomCaravanStore.men.size()==1&&PhantomCaravanStore.men.get(0).live()&&PhantomCaravanStore.men.get(0).cap()>0:PhantomCaravanStore.log;
        assert !ann.dead||ann.done==0;ann.dead=false;step();assert ann.done==1;

        // Прохожий или моб убил возницу — груз пропал, никому ничего.
        gathered();leave();until(()->!X10World.mobs.isEmpty(),200);step();X10World.mobs.forEach(m->m.dead=true);step();final int fit=ann.x;step();assert ann.x>fit;caravan.ask(max,"rob");ann.dead=true;PhantomCaravan.fell(ann,kid);step();step();assert PhantomCaravanStore.log.endsWith("depart lose "):PhantomCaravanStore.log;
        gathered();leave();ann.dead=true;PhantomCaravan.fell(ann,null);step();step();assert PhantomCaravanStore.log.endsWith("lose ");
        // До выхода — возврат, а не потеря.
        gathered();ann.dead=true;PhantomCaravan.fell(ann,kid);step();step();assert PhantomCaravanStore.log.endsWith("back "):PhantomCaravanStore.log;

        // Пешки-грабители: боевой нрав, не родня охране; отбились — уходят, караван идёт дальше.
        gathered();PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE=100;
        rob=new Player(8,"Rob",0);rob.temper=PhantomClanTrialModel.Style.WAR;rob.clan=9;final Player kin=new Player(9,"Kin",0);kin.temper=PhantomClanTrialModel.Style.WAR;kin.clan=5;bob.clan=5;final Player calm=new Player(10,"Calm",0);calm.temper=PhantomClanTrialModel.Style.TRADE;calm.clan=9;
        leave();until(()->PhantomCaravan.busy(rob),200);assert !PhantomCaravan.busy(kin)&&!PhantomCaravan.busy(calm)&&PhantomCaravan.opposed(rob,bob);
        until(()->PhantomCompanionManager.hits.stream().anyMatch(h->h.startsWith("Rob>")),200);assert PhantomCompanionManager.hits.stream().anyMatch(h->h.endsWith(">Rob"));
        rob.dead=true;PhantomCaravan.fell(rob,bob);until(()->PhantomCaravanStore.log.contains("arrive"),400);assert PhantomCaravanStore.men.stream().noneMatch(m->m.name().equals("Rob"));
        // Взяли с боем.
        gathered();PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE=100;rob=new Player(8,"Rob",0);rob.temper=PhantomClanTrialModel.Style.WAR;rob.clan=9;
        leave();until(()->PhantomCompanionManager.hits.stream().anyMatch(h->h.startsWith("Rob>")),300);ann.dead=true;PhantomCaravan.fell(ann,rob);step();step();
        assert PhantomCaravanStore.log.endsWith("rob ")&&PhantomCaravanStore.men.get(0).name().equals("Rob")&&rob.done==1:PhantomCaravanStore.log+rob.done;

        // Выключили, осада, возница вышел из мира — груз назад, люди свободны, мобов нет.
        for(int why=0;why<3;why++){
            gathered();leave();until(()->!X10World.mobs.isEmpty(),200);
            if(why==0)PhantomHuntersConfig.CARAVAN_ENABLED=false;else if(why==1)PhantomTownNames.siege=true;else ann.online=false;
            step();step();assert PhantomCaravanStore.log.endsWith("back ")&&X10World.mobs.stream().allMatch(m->m.dead)&&!PhantomCaravan.busy(bob)&&bob.done==1&&caravan.view(eve,now)==null:why+" "+PhantomCaravanStore.log;
        }
        // Перезапуск посреди пути: груз вкладчикам. Посреди торга: торг продолжается.
        gathered();leave();caravan=new PhantomCaravan();step();assert PhantomCaravanStore.log.endsWith("back ");
        gathered();leave();until(()->!X10World.mobs.isEmpty(),200);X10World.mobs.forEach(m->m.dead=true);PhantomHunterOutfit.poor=true;until(()->PhantomCaravanStore.log.endsWith("arrive "),400);PhantomHunterOutfit.poor=false;caravan=new PhantomCaravan();step();assert PhantomCaravanStore.log.endsWith("arrive sell "):PhantomCaravanStore.log;

        // Сбой базы посреди закупки: рейс без хозяина закрывается следующим же проходом, без перезапуска; и при выключенном ключе.
        for(boolean off:new boolean[]{false,true}){
            world();PhantomCaravanStore.broken=true;caravan.control(pawns(),now);now+=16*60000L;until(()->PhantomCaravanStore.log.contains("start"),10);
            assert PhantomCaravanStore.trips().size()==1;if(off)PhantomHuntersConfig.CARAVAN_ENABLED=false;
            step();step();step();assert PhantomCaravanStore.log.equals("start back ")&&PhantomCaravanStore.trips().isEmpty():off+" "+PhantomCaravanStore.log;
        }

        // Перезашёл: новый объект с тем же номером и охраняет дальше, и получает долю, и слышит итог.
        gathered();caravan.ask(eve,"guard");eve.follow=ann;leave();for(int i=0;i<4;i++)step();
        eve.online=false;eve=new Player(5,"Eve",ann.x);eve.live=true;eve.follow=ann;
        until(()->!X10World.mobs.isEmpty(),200);X10World.mobs.forEach(m->m.dead=true);until(()->PhantomCaravanStore.log.contains("arrive"),400);
        assert PhantomCaravanStore.men.stream().anyMatch(m->m.name().equals("Eve"))&&eve.said.getLast().contains("доля придёт"):PhantomCaravanStore.men;
        gathered();caravan.ask(max,"rob");leave();max.online=false;max=new Player(6,"Max",ann.x);max.live=true;ann.dead=true;PhantomCaravan.fell(ann,max);step();step();
        assert PhantomCaravanStore.men.size()==1&&PhantomCaravanStore.men.get(0).name().equals("Max");

        // Живой охранник ударил своих: выгнан, охрана его бьёт, доли нет, обратно не берут. Задел мимоходом, целясь в другого, — не предатель.
        gathered();caravan.ask(eve,"guard");caravan.ask(max,"guard");eve.follow=ann;max.follow=ann;leave();
        max.target=ann;max.flag=1;max.combat=true;PhantomCompanionManager.hits.clear();step();assert PhantomCompanionManager.hits.isEmpty():"a guard who only targets the driver heals, not kills";
        max.target=eve;assert PhantomCaravan.struck(bob,max)&&caravan.view(max,now).guard();
        max.target=ann;assert PhantomCaravan.struck(ann,max)&&caravan.view(max,now).guard()==null&&max.said.getLast().contains("ударил своих")&&caravan.ask(max,"rob").contains("не возьмут");
        step();assert PhantomCompanionManager.hits.contains("Bob>Max")&&!PhantomCaravan.opposed(bob,max);
        assert !PhantomCaravan.struck(kid,max)&&PhantomCaravan.struck(bob,kid);
        ann.dead=true;PhantomCaravan.fell(ann,max);step();step();assert PhantomCaravanStore.log.endsWith("lose ");

        // Погибший охранник вернулся к своим делам: для него грабитель — обычный обидчик.
        gathered();caravan.ask(max,"rob");leave();assert PhantomCaravan.opposed(bob,max);bob.dead=true;PhantomCaravan.fell(bob,max);bob.dead=false;
        assert !PhantomCaravan.opposed(bob,max)&&!PhantomCaravan.struck(bob,max)&&!PhantomCaravan.busy(bob)&&PhantomCaravan.opposed(cat,max);

        // Встреча или конста посреди рейса: пешку не берут. Назначили уже в пути — охранника отпускают, возница раньше времени не обещает.
        world();caravan.control(pawns(),now);now+=16*60000L;PhantomMeetings.at.put("Bob",now+20*60000L);step();step();assert PhantomCaravanStore.log.isEmpty():"two guards are not enough";
        world();caravan.control(pawns(),now);now+=16*60000L;PhantomConsta.at.put("Bob",now+33*60000L);step();step();assert PhantomCaravanStore.log.isEmpty();
        world();caravan.control(pawns(),now);now+=16*60000L;PhantomConsta.at.put("Bob",now+1818000);step();assert PhantomCaravanStore.log.isEmpty():"the evening begins and ends on the road";
        gathered();leave();PhantomMeetings.at.put("Bob",now+60000L);step();assert !PhantomCaravan.busy(bob)&&bob.drive==PhantomEvents.Drive.NONE&&bob.done==0&&!bob.walking&&PhantomCaravan.busy(cat);
        assert PhantomCaravan.leads(ann,now+60000)&&!PhantomCaravan.leads(ann,now+3*3600000L)&&!PhantomCaravan.leads(cat,now+60000);

        // Успел попасть в пати: охранник выбывает и остаётся в ней, рейс возницы отменяется, на свой спот из пати никого не уводят.
        gathered();leave();bob.party=true;step();assert !PhantomCaravan.busy(bob)&&bob.drive==PhantomEvents.Drive.NONE&&road();
        ann.party=true;step();step();assert PhantomCaravanStore.log.endsWith("depart back ")&&ann.done==0&&bob.done==0&&cat.done==1;

        // Возницу унесло далеко от дороги: на дорогу его возвращают, а не ведут прямой через карту.
        gathered();leave();step();final int was2=ann.x;ann.y=20000;ann.to=null;step();assert ann.y==0&&ann.x>=was2-200&&road():ann.x+" "+ann.y;

        // Шайка вступает вся, даже если караван встал перед первым из неё; не взяли за три минуты — уходят.
        gathered();PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE=100;final List<Player> gang=new ArrayList<>();
        for(int i=0;i<4;i++){final Player one=new Player(20+i,"Gang"+i,0);one.temper=PhantomClanTrialModel.Style.WAR;one.clan=9;gang.add(one);}
        leave();until(()->PhantomCompanionManager.hits.stream().anyMatch(h->h.endsWith(">Ann")||h.startsWith("Gang")),300);step();
        for(Player one:gang)assert PhantomCompanionManager.hits.stream().anyMatch(h->h.startsWith(one.name+">")):one.name+" just stands: "+PhantomCompanionManager.hits;
        for(int i=0;i<20;i++)step();for(Player one:gang)assert !PhantomCaravan.busy(one)&&one.done==1:one.name;
        until(()->PhantomCaravanStore.log.contains("arrive"),400);

        // Некого в охрану, нечего везти, осада, выключено — рейса нет.
        world();cat.level=dan.level=10;caravan.control(pawns(),now);now+=16*60000L;for(int i=0;i<5;i++)step();assert PhantomCaravanStore.log.isEmpty();
        world();ann.stock=false;caravan.control(pawns(),now);now+=16*60000L;for(int i=0;i<5;i++)step();assert PhantomCaravanStore.log.isEmpty();
        world();PhantomTownNames.siege=true;caravan.control(pawns(),now);now+=16*60000L;for(int i=0;i<5;i++)step();assert PhantomCaravanStore.log.isEmpty();
        world();PhantomHuntersConfig.CARAVAN_ENABLED=false;caravan.control(pawns(),now);now+=16*60000L;for(int i=0;i<5;i++)step();assert PhantomCaravanStore.log.isEmpty()&&caravan.ask(eve,"guard").contains("нет");
        // Возница застрял: возвращается на дорогу, а не бросает груз.
        gathered();leave();ann.stuck=true;for(int i=0;i<8;i++)step();assert ann.teleports>0&&road();ann.stuck=false;

        // Секретной пешки в караване нет: ни вкладчиком, ни покупателем, хоть она и богата, и торговец, и стоит в городе прибытия.
        world();final Player shade=PhantomManager.secret=new Player(13,"Shade",20000);shade.temper=PhantomClanTrialModel.Style.TRADE;caravan.control(pawns(),now);now+=16*60000L;until(()->!PhantomChat.lines.isEmpty(),10);leave();until(()->!X10World.mobs.isEmpty(),200);X10World.mobs.forEach(m->m.dead=true);
        until(()->PhantomCaravanStore.trips().isEmpty(),500);assert PhantomCaravanStore.log.contains("sell ")&&PhantomCaravanStore.men.stream().noneMatch(m->m.name().equals("Shade")):PhantomCaravanStore.log;PhantomManager.secret=null;

        // Дорога до каравана за свои (раздел 4.244): бедных не зовут ни в возницы, ни в охрану, ни в шайку.
        world();ann.poor=true;caravan.control(pawns(),now);now+=16*60000L;for(int i=0;i<5;i++)step();assert !PhantomCaravan.busy(ann);
        world();final Player low=new Player(11,"Low",0);low.poor=true;caravan.control(pawns(),now);now+=16*60000L;until(()->!PhantomChat.lines.isEmpty(),10);
        assert PhantomCaravan.busy(bob)&&!PhantomCaravan.busy(low);
        gathered();PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE=100;rob=new Player(8,"Rob",0);rob.temper=PhantomClanTrialModel.Style.WAR;rob.clan=9;final Player broke=new Player(12,"Broke",0);broke.temper=PhantomClanTrialModel.Style.WAR;broke.clan=9;broke.poor=true;
        leave();until(()->PhantomCaravan.busy(rob),200);assert !PhantomCaravan.busy(broke)&&broke.refused==0:"hired without money";
        // Едет издалека — платит один раз; стоит рядом — ничего.
        world();bob.x=-90000;caravan.control(pawns(),now);now+=16*60000L;until(()->PhantomCaravan.busy(bob)&&bob.teleports>0,20);step();step();assert bob.paid==1&&cat.paid==0:bob.paid+" "+cat.paid;
        // Деньги ушли между набором и дорогой: охранник остаётся при своём, груз возницы возвращается.
        gathered();bob.x=-90000;bob.to=null;bob.poor=true;step();assert !PhantomCaravan.busy(bob)&&bob.x==-90000&&PhantomCaravan.busy(ann);
        gathered();ann.x=-90000;ann.to=null;ann.poor=true;step();step();assert PhantomCaravanStore.log.endsWith("back ")&&ann.x==-90000&&!PhantomCaravan.busy(ann):PhantomCaravanStore.log+ann.x;
        System.out.println("OK");
    }
}
"""

LIVE_WORLD = r"""
class Files{static File roads(){try{
    final File f=File.createTempFile("caravan",".xml");f.deleteOnExit();final StringBuilder sb=new StringBuilder("<roads><road from=\"Oren Castle Town\" to=\"Giran Castle Town\" level=\"30\">");
    for(int i=0;i<=20;i++)sb.append("<point x=\""+i*1000+"\" y=\"0\" z=\"0\"/>");java.nio.file.Files.writeString(f.toPath(),sb.append("</road></roads>").toString());return f;}catch(IOException e){throw new AssertionError(e);}}}
class Location{final int x,y,z;Location(int x,int y,int z){this.x=x;this.y=y;this.z=z;}int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
class Creature{int x,y,z;boolean dead;String name="mob";int getX(){return x;}int getY(){return y;}int getZ(){return z;}boolean isDead(){return dead;}boolean isAlikeDead(){return dead;}boolean isSpawned(){return true;}
    double calculateDistance2D(Creature o){return Math.hypot(x-o.x,y-o.y);}double calculateDistance2D(Location o){return Math.hypot(x-o.x,y-o.y);}double calculateDistance3D(Creature o){return calculateDistance2D(o);}}
class AI{final Player p;AI(Player p){this.p=p;}void setIntentionActive(){p.to=null;}void setIntentionMoveTo(Location l){p.to=l;}}
class ItemTemplate{boolean isStackable(){return true;}boolean isTradeable(){return true;}long getReferencePrice(){return 100;}}
class ItemData{static ItemData getInstance(){return new ItemData();}ItemTemplate getTemplate(int id){return new ItemTemplate();}}
class Item{int id=500;long getCount(){return 1000;}int getId(){return id;}}
class TradeItem{Item getItem(){return new Item();}}class TradeList{List<TradeItem> getItems(){return List.of();}}
enum PrivateStoreType{NONE,SELL}enum ZoneId{SIEGE}
class Player extends Creature{
    final int id;boolean party,live,online=true,walking,crafter,stock,combat,stuck,poor;int paid,refused,level=40,clan,flag,done,teleports;Location to;Creature target;Player follow;PhantomClanTrialModel.Style temper;final List<String> said=new ArrayList<>(List.of(""));PhantomEvents.Drive drive;
    Player(int id,String name,int x){this.id=id;this.name=name;this.x=x;World.all.put(id,this);}
    void walk(){if(drive==PhantomEvents.Drive.DONE){done++;drive=null;}if(follow!=null){x=follow.x;y=follow.y;return;}if(to==null||dead||stuck)return;final double d=Math.hypot(to.x-x,to.y-y),s=walking?80:200;if(d<=s){x=to.x;y=to.y;to=null;}else{x+=(int)((to.x-x)*s/d);y+=(int)((to.y-y)*s/d);}}
    int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}boolean isOnline(){return online;}boolean isTeleporting(){return false;}boolean isCastingNow(){return false;}boolean isAutoPlaying(){return false;}boolean isSitting(){return false;}void standUp(){}
    AI getAI(){return new AI(this);}void setRunning(){walking=false;}void setWalking(){walking=true;}boolean isMoving(){return to!=null;}int getInstanceId(){return 0;}Creature getTarget(){return target;}int getClanId(){return clan;}int getAllyId(){return 0;}Player getClan(){return this;}
    boolean isInParty(){return party;}int getPvpFlag(){return flag;}boolean isInsideZone(ZoneId z){return false;}boolean isInvisible(){return false;}PrivateStoreType getPrivateStoreType(){return PrivateStoreType.NONE;}TradeList getSellList(){return new TradeList();}boolean isInStoreMode(){return false;}boolean isInCombat(){return combat;}
    long purse(){return 5000000;}void sendMessage(String s){said.add(s);}double hp=100;double getCurrentHp(){return hp;}double getMaxHp(){return 100;}boolean isInOlympiadMode(){return false;}boolean isOnEvent(){return false;}void teleToLocation(Location l,boolean r){x=l.x;y=l.y;to=null;teleports++;}
}
class World{static final Map<Integer,Player> all=new TreeMap<>();static Player getPlayer(int id){return all.get(id);}static Collection<Player> getPlayers(){return all.values();}
    static final List<Attackable> wild=new ArrayList<>();
    static <T extends Creature> List<T> getVisibleObjectsInRange(Creature at,Class<T> c,int range){return (c==Player.class?all.values().stream().filter(p->p.online):wild.stream()).filter(p->p!=at&&p.calculateDistance2D(at)<=range).map(c::cast).toList();}}
class Attackable extends Creature{Creature target;Creature getTarget(){return target;}boolean isInCombat(){return target!=null;}}
class Monster extends Attackable{}
class ThreadPool{static final Deque<Runnable> tasks=new ArrayDeque<>();static void execute(Runnable r){tasks.add(r);}static void drain(long now){while(!tasks.isEmpty())tasks.poll().run();}}
class Rnd{static int get(int n){return 0;}}class L2HubWorldConfig{static String LANGUAGE="ru";}
class PhantomHuntersConfig{static boolean CARAVAN_ENABLED;static int CARAVAN_MINUTES=180,CARAVAN_IDLE_MINUTES=720,CARAVAN_GATHER_MINUTES=10,CARAVAN_GUARDS=5,CARAVAN_AMBUSHES,CARAVAN_ROBBER_CHANCE,CARAVAN_ROBBERS=4,CARAVAN_GUARD_SHARE=40,CARAVAN_LOOT_PERCENT=50;static double CARAVAN_MOBS_PER_MINUTE=2;static long CARAVAN_CARGO_ADENA=1000000;}
class MapRegionData{static MapRegionData getInstance(){return new MapRegionData();}String getClosestTownName(Player p){return p.x<10000?"Oren Castle Town":"Giran Castle Town";}}
class PhantomTownNames{static boolean siege;}
class Siege{boolean isInProgress(){return PhantomTownNames.siege;}}class Castle{Siege getSiege(){return new Siege();}}class CastleManager{static CastleManager getInstance(){return new CastleManager();}List<Castle> getCastles(){return List.of(new Castle());}}
class X10World{static final List<Creature> mobs=new ArrayList<>();static int level;static List<Creature> ambush(int x,int y,int z,int l,int n){level=l;final List<Creature> out=new ArrayList<>();for(int i=0;i<n;i++){final Creature c=new Creature();c.x=x;c.y=y;out.add(c);}mobs.addAll(out);return out;}static void sic(Creature m,Player p){m.x=p.x;m.y=p.y;}static void dismiss(Creature m){m.dead=true;}static long mobAdena(int l){return 600;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void stopAutoPlay(Player p){}}
class PhantomEvents{enum Drive{NONE,FIGHTS,DONE}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}static Player secret;boolean isPhantom(Player p){return !p.live;}boolean isSecret(Player p){return p==secret;}}
class PhantomNear{static boolean isHuman(Player p){return p.live;}}
class PhantomCompat{static int karma(Player p){return 0;}}
class PhantomChat{static final List<String> lines=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}String hunterShout(Player p,String s){lines.add(s);return "";}void hunterSay(Player p,String s,String t){}}
class PhantomBanter{static boolean audience(Player p){return true;}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}class PhantomText{static String tr(String s){return s;}}
class PhantomNews{static final List<String> news=new ArrayList<>();static void post(String k,String t,String w,Player p){news.add(t);}}
class PhantomCaravanCommand{static void register(){}static void show(Player p,String s){}}
class PhantomHunterManager{static final Set<Player> busy=new HashSet<>();static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean sortieFree(Player p,long now){return !p.live&&!p.dead&&!PhantomCaravan.busy(p);}static boolean payTrip(Player p,Location l){if(!PhantomFares.affords(p,l)){p.refused++;return false;}p.paid++;return true;}static void runTo(Player p,Location l){p.to=l;}static boolean free;static boolean teleportFree(Player p){return free;}}
class PhantomFares{static boolean on=true;static long fare,home,there;static boolean enabled(){return on;}static long ticket(Player p,Location l){return Math.abs(p.x-l.x)<=4000?0:fare;}static long reserve(Player p){return home;}static long back(Player p,int x,int y){return there;}static boolean affords(Player p,Location l){return !p.poor&&(!on||p.purse()>=ticket(p,l));}}
class PhantomCompanionManager{static final List<String> hits=new ArrayList<>();static void fight(Player p,Creature e){hits.add(p.name+">"+e.name);}}
class PhantomClanTrialModel{enum Style{WAR,RAID,TRADE,FRIENDS}}class PhantomClanTemper{static PhantomClanTrialModel.Style of(Player p){return p.temper;}}
class PhantomTemplate{enum Role{HEALER,BUFFER,TANK,DAMAGE}Role getRole(){return Role.DAMAGE;}boolean isReckless(){return false;}}class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate();}}
class PhantomRelations{static PhantomRelations getInstance(){return new PhantomRelations();}boolean isFriend(Player a,Player b){return false;}boolean isEnemy(Player a,Player b){return false;}}
class PhantomSiege{static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return false;}}
class PhantomMeetings{static final Map<String,Long> at=new HashMap<>();static boolean during(String n,long a,long b){return at.containsKey(n)&&at.get(n)>=a&&at.get(n)<=b;}static boolean goes(String n,long now){return at.containsKey(n)&&now>=at.get(n)-180000;}}
class PhantomConsta{static final Map<String,Long> at=new HashMap<>();static boolean due(String n,long now){return at.containsKey(n)&&now>=at.get(n)-1800000&&now<=at.get(n);}}
class PhantomCraft{static boolean isCrafter(Player p){return p.crafter;}}class PhantomHunterOutfit{static Creature victimOf(Monster m){return m.getTarget();}static boolean poor;static long spareAdena(Player p){return poor?0:5000000;}}
class PhantomRequests{static Map<Integer,Long> missing(){return Map.of();}}
class PhantomScarcity{static class Good{int item;long demand;}static List<Good> scarce(){return List.of();}static long price(int i,long p){return p+20;}static String name(int i){return "Coal";}static void traded(int i,long n){}}
class PhantomCraftChain{static PhantomCraftChain getInstance(){return new PhantomCraftChain();}void wake(){}static Map<Integer,Long> missing(){return Map.of(500,400L);}static long offer(int i,long n){return 0;}static Item stack(Player p,int i){return p.stock?new Item():null;}}
class PhantomCraftChainStore{record Due(long job){}static List<Due> waiting(){return List.of();}}
class PhantomEscrow{static final Object DESK=new Object();record Paid(String subject,long amount,boolean back){}static void voice(String k,Function<Paid,String> f){}static boolean supported(){return true;}static boolean ready(){return true;}static boolean present(Player p){return p.online;}static List<Paid> payOut(long n){return List.of();}static void tell(List<Paid> l){}static void warn(String w,Exception e){if(!String.valueOf(e.getMessage()).equals("lost"))throw new AssertionError(w,e);}}
class PhantomCaravanStore{
    static final String SALE="s";record Trip(long id,String road,String driver,String state,long created,long until){}record Lot(long id,long trip,int item,long amount,long cost,int owner,int seller){}
    static String log="";static final List<Trip> open=new ArrayList<>();static final List<Lot> lots=new ArrayList<>();static List<PhantomCaravanModel.Man> men=List.of();static long last;static boolean broken;
    static void wipe(){broken=false;log="";open.clear();lots.clear();men=List.of();last=0;}
    static void state(long id,String s,long until){open.replaceAll(t->t.id==id?new Trip(id,t.road,t.driver,s,t.created,until):t);}
    static boolean exists(){return true;}static void create(){}static void mend(long n){}static void tidy(long n){}static long last(){return last;}
    static long start(String r,String d,long n){log+="start ";last=n;open.add(new Trip(1,r,d,"LOAD",n,0));return 1;}
    static boolean buy(long t,Player o,Player s,Item i,long a,long c,String name,long n)throws SQLException{if(open.stream().noneMatch(p->p.id==t&&p.state.equals("LOAD")))throw new SQLException("the caravan is closed");if(broken){broken=false;throw new SQLException("lost");}assert o!=s&&!o.live&&!s.live&&c==a*80&&o!=PhantomManager.secret&&s!=PhantomManager.secret:o.name;log+="buy ";lots.add(new Lot(1,t,500,a,c,o.id,s.id));return true;}
    static void depart(long t){if(open.stream().anyMatch(o->o.state.equals("LOAD"))){log+="depart ";state(t,"ROAD",0);}}
    /** Как у настоящей: переход не из того состояния ничего не меняет. */
    static boolean road(long t){return open.stream().anyMatch(o->o.id==t&&o.state.equals("ROAD"));}
    static void arrive(long t,List<PhantomCaravanModel.Man> m,long u){if(!road(t))return;log+="arrive ";men=m;state(t,"MARKET",u);}
    static void rob(long t,List<PhantomCaravanModel.Man> m,int p,long n){if(!road(t))return;log+="rob ";men=m;open.clear();lots.clear();}static void lose(long t,long n){if(!road(t))return;log+="lose ";open.clear();lots.clear();}
    static void back(long t,long n){if(open.stream().noneMatch(o->o.id==t))return;log+="back ";open.clear();lots.clear();}
    static List<Trip> trips(){return List.copyOf(open);}static List<Lot> lots(String s){return List.copyOf(lots);}
    static boolean sell(Lot l,Player b,long price,int p,String name,long n){if(!lots.contains(l))return false;assert b.id!=l.owner&&b.id!=l.seller&&price==l.amount*120&&b!=PhantomManager.secret:b.name;log+="sell ";lots.remove(l);return true;}
}
"""

WALKER = r"""
    boolean live,walking,crafter,stock,combat;int done;Location to;Creature target;Player follow;PhantomClanTrialModel.Style temper;PhantomEvents.Drive drive;
    void walk(){if(drive==PhantomEvents.Drive.DONE){done++;drive=null;}if(follow!=null){x=follow.x;y=follow.y;return;}if(to==null||dead)return;final double d=Math.hypot(to.x-x,to.y-y),s=walking?80:200;if(d<=s){x=to.x;y=to.y;to=null;}else{x+=(int)((to.x-x)*s/d);y+=(int)((to.y-y)*s/d);}}
    boolean isTeleporting(){return false;}boolean isCastingNow(){return false;}boolean isAutoPlaying(){return false;}boolean isSitting(){return false;}void standUp(){}AI getAI(){return new AI(this);}void setRunning(){walking=false;}void setWalking(){walking=true;}Creature getTarget(){return target;}Player getClan(){return this;}
    PrivateStoreType getPrivateStoreType(){return PrivateStoreType.NONE;}TradeList getSellList(){return new TradeList();}boolean isInStoreMode(){return false;}boolean isInOlympiadMode(){return false;}boolean isOnEvent(){return false;}boolean isInParty(){return party!=null;}
"""

WHOLE = r"""
class Check {
    static final File FILE=Files.roads();static final int COAL=500;
    static PhantomCaravan caravan;static Player ann,bob,cat,dan,eve,max,zed;static long now;static long START;
    static Player man(int id,String name,int x,long purse,boolean live){final Player p=new Player(id,name,purse);p.x=x;p.live=live;p.pawn=!live;p.level=40;return p;}
    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomStoreSafety.between=null;X10World.mobs.clear();PhantomMeetings.at.clear();PhantomConsta.at.clear();PhantomTownNames.siege=false;ItemTemplate.prices.put(COAL,100L);
        PhantomHuntersConfig.CARAVAN_ENABLED=true;PhantomHuntersConfig.CARAVAN_ROBBER_CHANCE=0;PhantomHuntersConfig.CARAVAN_AMBUSHES=0;
        ann=man(1,"Ann",0,40000,false);ann.crafter=true;bob=man(2,"Bob",100,1000,false);bob.stock=true;bob.put(COAL,300);cat=man(3,"Cat",200,1000,false);dan=man(4,"Dan",300,1000,false);
        eve=man(5,"Eve",0,10,true);max=man(6,"Max",0,10,true);zed=man(7,"Zed",20000,90000,false);zed.level=10;
        START=money();now=System.currentTimeMillis();caravan=new PhantomCaravan();
        try{PhantomEscrow.create();}catch(SQLException e){throw new AssertionError(e);}
    }
    static long num(Map<String,Object> r,String c){return ((Number)r.get(c)).longValue();}
    static long money(){return Db.rows("items").stream().filter(r->num(r,"item_id")==57).mapToLong(r->num(r,"count")).sum()+Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static long coal(){return Db.rows("items").stream().filter(r->num(r,"item_id")==COAL).mapToLong(r->num(r,"count")).sum()+Db.sum("l2hub_craft_due","rest");}
    static List<Player> pawns(){return World.players.values().stream().filter(p->p.pawn).toList();}
    static void step(){
        caravan.control(pawns(),now);ThreadPool.drain(now);
        for(int i=0;i<10;i++){now+=1000;for(Player p:List.copyOf(World.players.values())){if(p.pawn)p.drive=caravan.drive(p,now);p.walk();}}
    }
    static void until(BooleanSupplier done,int steps){for(int i=0;i<steps;i++){if(done.getAsBoolean())return;step();}assert done.getAsBoolean():"not reached: "+state()+" "+lots();}
    static String state(){final var rows=Db.rows("l2hub_caravan");return rows.isEmpty()?"-":(String)rows.get(rows.size()-1).get("state");}
    static List<Object> lots(){return Db.rows("l2hub_caravan_lot").stream().map(r->r.get("state")).toList();}
    static void ready(){world();caravan.control(pawns(),now);now+=16*60000L;}
    static void gathered(){ready();until(()->caravan.view(eve,now)!=null,10);assert state().equals("LOAD")&&lots().equals(List.of("PAID"))&&coal()==50:state()+" "+lots()+" "+coal();}
    /** Вышел и прошёл не один проход рабочего потока. */
    static void road(){until(()->state().equals("ROAD"),80);for(int i=0;i<8;i++)step();assert state().equals("ROAD")&&caravan.view(eve,now)!=null;}
    /** Книга закрыта, касса пуста, у каждой вещи и адены один хозяин. */
    static void closed(String end,long left)throws SQLException{
        until(()->state().equals(end),80);step();step();step();
        assert PhantomCaravanStore.trips().isEmpty()&&PhantomEscrow.open("cargo").isEmpty()&&PhantomEscrow.open("carsale").isEmpty()&&!lots().contains("PAID")&&!lots().contains("LOADED")&&!lots().contains("NEW"):end+" "+lots();
        assert Db.sum("l2hub_escrow_due","rest")==0&&money()==START:end+" "+money()+" of "+START;assert coal()==left:end+" coal "+coal();
        for(var due:PhantomCraftChainStore.waiting())PhantomCraftChainStore.give(World.getPlayer(due.owner()),due,due.rest(),due.item(),null,0,now);
        assert coal()==left&&PhantomCraftChainStore.waiting().isEmpty();for(Player p:World.players.values())for(int item:new int[]{57,COAL})assert p.has(item)==Db.bag(p.id,item):end+" "+p.name;
    }
    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Дошёл: Зед купил, охране заплатили, живому не больше предела.
        gathered();final long spent=40000-ann.purse(),bought=300-bob.has(COAL);assert spent==bought*80&&bought>0:spent+" "+bought;
        caravan.ask(eve,"guard");eve.follow=ann;road();closed("DONE",300);
        assert lots().equals(List.of("SOLD"))&&zed.has(COAL)==bought&&cat.purse()>1000&&eve.purse()>10&&eve.purse()-10<=(now-caravanStart())/1000*2*600/60:cat.purse()+" "+eve.purse();
        // Ограблен живым: половина груза пропала.
        gathered();caravan.ask(max,"rob");road();max.x=ann.x;ann.dead=true;PhantomCaravan.fell(ann,max);final long took=ann.purse();closed("ROBBED",300-lostOf(max));assert max.has(COAL)>0&&ann.has(COAL)==0&&ann.purse()==took;
        // Погиб от моба: груза нет.
        gathered();final long all=300-bob.has(COAL);road();ann.dead=true;PhantomCaravan.fell(ann,null);closed("LOST",300-all);assert lots().equals(List.of("GONE"));
        // Отменён в пути, до выхода и выключением: груз вкладчику.
        gathered();road();PhantomTownNames.siege=true;closed("BACK",300);assert ann.has(COAL)>0;
        gathered();ann.dead=true;PhantomCaravan.fell(ann,null);closed("BACK",300);
        gathered();road();PhantomHuntersConfig.CARAVAN_ENABLED=false;closed("BACK",300);
        // Возница едет издалека: в груз идёт только то, что останется от билета и от дороги домой уже оттуда, куда придут. Иначе он не доехал бы, и рейс сорвался.
        assert cargo(21000,0,0)==118&&ann.purse()>=21000:ann.purse();until(()->ann.x>-10000,10);assert ann.paid==1&&ann.refused==0;road();closed("DONE",300);
        assert cargo(21000,1000,7000)==81:300-bob.has(COAL);
        // Не хватает и на пол-партии — вкладывает другой, и с него билета не спрашивают: он не едет.
        assert cargo(31000,0,0)==300&&cargo(31000,0,40000)==300&&ann.purse()==40000&&zed.purse()==90000-24000;
        // Возят даром или билеты по-старому — как раньше.
        PhantomHunterManager.free=true;assert cargo(31000,0,15000)==250;PhantomHunterManager.free=false;PhantomFares.on=false;assert cargo(31000,0,15000)==250;PhantomFares.on=true;PhantomFares.fare=PhantomFares.home=PhantomFares.there=0;
        // База сбоит в любом месте сборов и закупки: хозяин или есть, или рейс закрывается сам, без перезапуска; с включённым ключом и с выключенным.
        int orphans=0;
        for(boolean off:new boolean[]{false,true})for(Db.Fault fault:List.of(Db.Fault.THROW,Db.Fault.LOST_ACK)){
            for(int at=1;;at++){
                ready();caravan.control(pawns(),now);Db.arm(fault,at);ThreadPool.drain(now);final boolean fired=Db.fired;Db.arm(Db.Fault.NONE,0);
                final String where=fault+" at "+at+" off "+off;
                if(!fired)break;
                if(caravan.view(eve,now)==null&&PhantomCaravanStore.trips().size()>0)orphans++;
                for(Player p:List.copyOf(World.players.values()))if(PhantomTownStop.blocked.contains(p)){final Player q=p.reload();q.x=p.x;q.live=p.live;q.crafter=p.crafter;q.stock=p.stock;}else p.updateDatabase();
                if(off)PhantomHuntersConfig.CARAVAN_ENABLED=false;
                for(int i=0;i<4;i++)step();
                assert caravan.view(eve,now)!=null||PhantomCaravanStore.trips().isEmpty():where+" "+state()+" "+lots();
                if(off)assert PhantomCaravanStore.trips().isEmpty()&&coal()==300:where+" "+coal();
                assert money()==START:where+" "+money();
            }
        }
        assert orphans>20:orphans;
        System.out.println("OK");
    }
    /** Собрать рейс с возницей издалека: сколько угля закупили. */
    static long cargo(long fare,long home,long there){world();PhantomFares.fare=fare;PhantomFares.home=home;PhantomFares.there=there;ann.x=-90000;caravan.control(pawns(),now);now+=16*60000L;caravan.control(pawns(),now);ThreadPool.drain(now);assert PhantomCaravan.busy(ann):state()+" "+lots();return 300-bob.has(COAL);}
    static long caravanStart(){return num(Db.rows("l2hub_caravan").get(0),"created");}
    /** Сколько пропало при грабеже: партия без доли грабителя. */
    static long lostOf(Player thief)throws SQLException{until(()->state().equals("ROBBED"),80);final long lot=Db.rows("l2hub_caravan_lot").stream().mapToLong(r->num(r,"amount")).sum();return lot-Db.sum("l2hub_craft_due","amount");}
}
"""

INVITES = r"""
class Check {
    static final Player ann=new Player("Ann"),bob=new Player("Bob"),live=new Player("Live");
    public static void main(String[] args){
        final PhantomHunterManager m=new PhantomHunterManager();ann.clan=live.clan=1;
        for(Player p:List.of(ann,bob)){final PhantomHunterManager.Hunter h=new PhantomHunterManager.Hunter();h.template=new PhantomTemplate(p.name);h.spot=new HuntSpot();m._hunters.put(p.name.toLowerCase(),h);PhantomManager.all.put(p.name,p);}
        final PhantomTemplate a=new PhantomTemplate("Ann");
        assert m.inviteRefusal(a,live)==null&&m.clanInviteRefusal(a,live)==null&&m.isHunting(ann)&&m.callToSpot(bob)==ann;
        PhantomCaravan.on=ann;PhantomHunterManager.moved=0;
        assert m.inviteRefusal(a,live).contains("караван")&&m.clanInviteRefusal(a,live).contains("караван")&&!m.isHunting(ann)&&m.callToSpot(bob)==null&&PhantomHunterManager.moved==0;
        // Позвали криком раньше, чем наняли: караван важнее.
        m._hunters.get("ann").phase=PhantomHunterManager.Phase.RECRUIT;m._hunters.get("ann").phaseUntil=Long.MAX_VALUE;assert m.inviteRefusal(a,live).contains("караван");
        // Одно дело за раз: пока Ann на сцене, гость праздника или на традиции, её не берут ни рейд, ни пачка, ни дуэль, ни караван, ни вылазка, ни соседи.
        PhantomCaravan.on=null;m._hunters.get("ann").phase=PhantomHunterManager.Phase.HUNT;assert open(m)==7&&m.canAnswer(ann,live)&&!PhantomHunterManager.engaged(ann):open(m);
        // Вызов в другую группу не перехватывает участника похода в катакомбы.
        PhantomCatacombHunt.on=ann;assert open(m)==0&&PhantomHunterManager.engaged(ann):"катакомбы "+open(m);
        PhantomCatacombHunt.on=null;assert open(m)==7&&!PhantomHunterManager.engaged(ann);
        PhantomNewYear.guest=ann;assert open(m)==0&&PhantomHunterManager.engaged(ann):"праздник "+open(m);
        // Живой зовёт сам — с праздника отпускают.
        assert m.canAnswer(ann,live)&&m.inviteRefusal(a,live)==null;PhantomNewYear.guest=null;
        PhantomTraditions.on=ann;assert open(m)==0&&m.inviteRefusal(a,live)==null:"традиция "+open(m);PhantomTraditions.on=null;
        // А со сцены и из испытания — нет: ушла бы и сорвала чужое задание. Самого нищего пати живого не касается.
        PhantomOutcast.on=ann;assert open(m)==0&&!m.canAnswer(ann,live)&&m.inviteRefusal(a,live).contains("потом")&&m.clanInviteRefusal(a,live)!=null:"сцена "+open(m);
        PhantomOutcast.child=true;assert m.inviteRefusal(a,live)==null;PhantomOutcast.child=false;PhantomOutcast.on=null;assert open(m)==7;
        // Секретный: ни в пачку патилидера, ни в добор рейда, ни в вылазку, ни на праздник.
        PhantomManager.secret=ann;assert !m.freeForRaid(ann,1)&&!m.sortieFree(ann,1)&&!m.festive(ann,1)&&!m.canAnswer(ann,live)&&m.clanInviteRefusal(a,live)!=null;PhantomManager.secret=null;assert m.freeForRaid(ann,1);
        // Лёг от мобов на своём споте — дальше мобы послабее; в засаде каравана или по дороге на сцену — нет, хотя занятым он уже не числится. Через время снова как все.
        final PhantomHunterManager.Hunter h=m._hunters.get("ann");final long now=System.currentTimeMillis();PhantomHunterManager.killed(h,ann,null);assert PhantomHunterManager.shies(h,ann,now);
        PhantomCaravan.on=ann;PhantomHunterManager.killed(h,ann,null);assert !PhantomCaravan.busy(ann)&&!PhantomHunterManager.shies(h,ann,now+2000)&&PhantomHunterManager.shies(h,ann,now+3600000):"охранник";
        h.awayAt=0;PhantomOutcast.on=ann;PhantomHunterManager.killed(h,ann,null);PhantomOutcast.on=null;assert !PhantomHunterManager.shies(h,ann,now+2000);h.awayAt=0;
        // Объявил нападение или услышал угрозу: до удара другие пешки не зовут; живому не отказывает.
        PhantomPkNature.on=ann;assert !m.isHunting(ann)&&m.hunts(ann)&&!m.freeForRaid(ann,1)&&!m.sortieFree(ann,1)&&!m.festive(ann,1)&&PhantomHunterManager.leavesSoon(ann,1)&&!PhantomHunterManager.awaited(ann,1)&&m.canAnswer(ann,live)&&m.inviteRefusal(a,live)==null&&m.clanInviteRefusal(a,live)==null;PhantomPkNature.on=null;assert m.isHunting(ann);
        // Боец дуэли кланов до выхода ещё качается: сам пати не собирает и к чужим не просится; так же рейд, караван, встреча, праздник и сцена.
        PhantomSupportCalls.waits=ann;assert PhantomHunterManager.leavesSoon(ann,1)&&!PhantomHunterManager.awaited(ann,1)&&!m.freeForRaid(ann,1)&&!m.sortieFree(ann,1)&&m.inviteRefusal(a,live)==null:"ждёт ответа живого: другим не достаётся, приглашение примет";PhantomSupportCalls.waits=null;
        assert !PhantomHunterManager.leavesSoon(ann,1);PhantomDuel.on=ann;assert PhantomHunterManager.leavesSoon(ann,1)&&open(m)==0&&!m.canAnswer(ann,live);PhantomDuel.on=null;
        PhantomRaid.on=ann;assert PhantomHunterManager.leavesSoon(ann,1);PhantomRaid.on=null;PhantomCaravan.on=ann;assert PhantomHunterManager.leavesSoon(ann,1);PhantomCaravan.on=null;
        PhantomMeetings.on="Ann";assert PhantomHunterManager.leavesSoon(ann,1)&&!m.canAnswer(ann,live);PhantomMeetings.on="";PhantomNewYear.guest=ann;assert PhantomHunterManager.leavesSoon(ann,1);PhantomNewYear.guest=null;PhantomOutcast.on=ann;assert PhantomHunterManager.leavesSoon(ann,1);PhantomOutcast.on=null;
        System.out.println("OK");
    }
    /** Сколько отборов возьмут Ann сейчас. */
    static int open(PhantomHunterManager m){
        int n=0;PhantomHunterManager.moved=0;for(boolean yes:new boolean[]{m.isHunting(ann),m.sortieFree(ann,1),m.festive(ann,1),m.freeForRaid(ann,1),m.freeForGroup(m._hunters.get("ann"),ann,1),m.callToSpot(bob)==ann,PhantomHunterManager.moved==1})if(yes)n++;return n;
    }
}
class HuntSpot{}class PhantomTemplate{final String name;PhantomTemplate(String n){name=n;}String getName(){return name;}}
class Party{List<Player> getMembers(){return List.of();}}
class Player{final String name;int clan;Player(String n){name=n;}String getName(){return name;}int getObjectId(){return name.hashCode();}int getLevel(){return 40;}boolean isDead(){return false;}boolean isInParty(){return false;}Party getParty(){return null;}boolean isOnEvent(){return false;}boolean isInOlympiadMode(){return false;}boolean isTeleporting(){return false;}boolean isCursedWeaponEquipped(){return false;}}
class PhantomFocus{static PhantomFocus getInstance(){return new PhantomFocus();}String of(Player p){return "";}}class PhantomEvents{static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return PhantomCaravan.busy(p);}}
class PhantomTrade{static PhantomTrade getInstance(){return new PhantomTrade();}boolean holds(Player p){return false;}}class PhantomConsta{static boolean due(String n,long t){return false;}}class PhantomFavors{static PhantomFavors getInstance(){return new PhantomFavors();}boolean frozen(Player p){return false;}}
class PhantomOlympiad{static PhantomOlympiad getInstance(){return new PhantomOlympiad();}boolean isBusy(Player p){return false;}}enum PhantomMood{TIRED,CALM}
class PhantomNewYear{static Player guest;static PhantomNewYear getInstance(){return new PhantomNewYear();}boolean isGuest(Player p){return p==guest;}}class PhantomTraditions{static Player on;static PhantomTraditions getInstance(){return new PhantomTraditions();}boolean awaits(Player p){return p==on;}}
class PhantomCatacombHunt{static Player on;static boolean busy(Player p){return p==on;}}
class PhantomCaravan{static Player on;static boolean busy(Player p){return p==on;}static boolean opposed(Player a,Player b){return false;}static void fell(Player p,Player by){if(p==on)on=null;}}
class PhantomManager{static Player secret;static final Map<String,Player> all=new HashMap<>();static PhantomManager getInstance(){return new PhantomManager();}Player getPhantom(PhantomTemplate t){return all.get(t.name);}boolean isPhantom(Player p){return all.containsValue(p);}boolean isSecret(Player p){return p==secret;}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return s;}}class PhantomText{static String tr(String s){return s;}}
class PhantomRelations{static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return false;}}
class PhantomRed{static boolean is(Player p){return false;}}
class PhantomPkNature{static Player on;static PhantomPkNature getInstance(){return new PhantomPkNature();}boolean holds(Player p,long n){return p==on;}}
class PhantomDuel{static Player on;static PhantomDuel getInstance(){return new PhantomDuel();}boolean isBusy(Player p){return p==on;}}class PhantomSupportCalls{static PhantomSupportCalls getInstance(){return new PhantomSupportCalls();}boolean offered(Player a,Player b){return false;} static Player waits;boolean waits(Player p,long n){return p==waits;}}
class PhantomRoles{static int inviteGap(Player a,Player b,int g){return g;}}class PhantomSiege{static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return false;}}class PhantomRaid{static Player on;static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return p==on?p:null;}boolean takesPart(Player p){return p==on;}boolean justLeft(Player p,long t){return false;}}
class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean ownedByOther(PhantomTemplate t,Player p){return false;}}
class PhantomMeetings{static PhantomMeetings getInstance(){return new PhantomMeetings();}static String on="";boolean attends(Player p){return false;}static boolean due(String n,long t){return n.equals(on);}static boolean with(Player a,Player b){return false;}}
class PhantomTrial{static PhantomTrial getInstance(){return new PhantomTrial();}boolean standIn(Player p){return false;}}
class PhantomOutcast{static Player on;static boolean child;static PhantomOutcast getInstance(){return new PhantomOutcast();}boolean plays(Player p){return p==on;}static boolean child(PhantomTemplate t){return child;}}class PhantomRegulars{static boolean knows(Player a,Player b){return true;}}class PhantomNear{static PhantomNear getInstance(){return new PhantomNear();}boolean isTestPlayer(Player p){return false;}}class PhantomHardSpots{static boolean avoid(Player p,HuntSpot s,long t){return false;}}
class PhantomHunterManager{
    enum Phase{HUNT,TOWN,STORE,RECRUIT,PARTY,CURSED}static class Hunter{Phase phase=Phase.HUNT;int enemyId,recruiterId;long phaseUntil,walkBackUntil,afkUntil,awayAt;HuntSpot spot,gatekeeperSpot;Object shop;PhantomTemplate template;}
    PhantomMood mood(Player p){return PhantomMood.CALM;}
    static final int LFM_LEVEL_GAP=5;static int moved;final Map<String,Hunter> _hunters=new LinkedHashMap<>();
    static int recruitmentSlots(Player p){return 1;}static boolean inNearTest(Hunter h){return false;}static void moveToSpot(Hunter h,Player p,HuntSpot s){moved++;}
static long roadCost(Hunter h,Player p,HuntSpot s,long n){return 0;}
    /* методы */
}
"""

MEETING = r"""
class Check {
    static final long LEAVE=180000,STAY=300000;static class Meeting{long at;boolean open=true;boolean open(){return open;}long end(long wait){return at+wait;}}
/* метод */
    public static void main(String[] args){
        final Meeting m=new Meeting();m.at=10000000;final long hour=3600000;
        assert during(m,m.at-hour,m.at+hour,600000)&&during(m,m.at-1200000,m.at-60000,600000)&&during(m,m.at+60000,m.at+hour,600000);
        assert !during(m,m.at-hour,m.at-600000,600000)&&!during(m,m.at+hour,m.at+hour*2,600000);m.open=false;assert !during(m,m.at-hour,m.at+hour,600000);
        System.out.println("OK");
    }
}
"""

if __name__ == "__main__":
    unittest.main()
