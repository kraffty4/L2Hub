# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Поручения напарнику. Настоящие разбор фраз, исполнение, касса и кошелёк High Five; база — маленький SQL в памяти из test_escrow.

Обрыв перед каждым обращением к базе и после него, всех видов: аден и товара у хозяина ровно столько, сколько потрачено и куплено.
"""
import json
from pathlib import Path
import re
import unittest

try:
    from .test_escrow import ENGINE, IMPORTS, WORLD as MONEY_WORLD, body, money, nested
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_escrow import ENGINE, IMPORTS, WORLD as MONEY_WORLD, body, money, nested
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
H5 = "ct26_highfive"


def swap(text, *pairs):
    for old, new in pairs:
        assert text.count(old) == 1, (text.count(old), old)
        text = text.replace(old, new)
    return text


def world():
    """Стенд кассы, где в сумке и товар, а по миру можно ходить."""
    return swap(
        MONEY_WORLD,
        ("class Npc{}\n", NPC),
        ("static final long MAX_ADENA=100000;", "static final long MAX_ADENA=1000000;boolean full;"),
        ("boolean validateWeightByItemId(int id,long n){return true;}", "boolean validateWeightByItemId(int id,long n){return !full;}"),
        ("class Creature{Player asPlayer(){return null;}}", "class Creature{Player asPlayer(){return null;}int x;int getX(){return x;}int getY(){return 0;}int getZ(){return 0;}double calculateDistance2D(Creature c){return Math.abs(x-c.x);}double calculateDistance2D(Location c){return Math.abs(x-c.x);}}"),
        ("    double calculateDistance2D(Player p){return Math.abs(x-p.x);}int x;boolean isInvisible()", WALKER + "    boolean isInvisible()"),
        ("boolean isInCombat(){return false;}", ""),
        ("void teleToLocation(Location to,boolean r){x=to.x;}", "void teleToLocation(Location to,boolean r){x=to.x;tele++;}int tele;"),
        ("class Location{final int x;Location(int x){this.x=x;}}", "class Location{final int x;Location(int x){this.x=x;}Location(int x,int y,int z){this.x=x;}Location(int x,int y,int z,int h){this.x=x;}}"),
        ("String getName(){return \"item\"+id;}", "String getName(){return id==1463?\"Soulshot: D-grade\":id==1864?\"Stem\":\"Item \"+id;}int getWeight(){return 3;}"),
    )


def errands():
    src = body(source("Errands", H5))
    src = swap(src[:src.index("\t// ---------- Самопроверка ----------")] + "}\n", ("final long started", "long started"))
    src = nested(src, "PhantomEscrow", "Deal", "Share")
    src = nested(src, "PhantomErrandModel", "Ask", "Reply", "Word")
    src = nested(src, "PhantomTownRetail", "Stall")
    # Перезапуск сервера в тесте — чистые статические поля.
    return re.sub(r"\bprivate (static|enum|record)", r"\1", src).replace("public final class", "class") + model()


def model():
    return body(source("ErrandModel"))


class ErrandsTest(unittest.TestCase):
    def test_words(self):
        run_java(self, "import java.util.regex.*;\n" + WORDS + model())

    def test_every_break(self):
        engine = swap(ENGINE, ("( ORDER BY id)?", "( ORDER BY \\\\w+)?"),
                      ("if(!s.group(1).equals(\"items\"))", "if(s.group(1).equals(\"l2hub_errand\"))for(Map<String,Object> r:rows)if(r.get(\"deal\").equals(row.get(\"deal\")))throw new SQLException(\"duplicate\");\n            if(!s.group(1).equals(\"items\"))"))
        run_java(self, IMPORTS + ERRANDS + engine + world() + PEOPLE + money() + errands())

    def test_wiring(self):
        companion, chat, manager = source("CompanionManager"), source("Chat"), source("HunterManager")
        # Поручение — раньше догонялки и драки, но только у своего напарника.
        drive = companion.index("PhantomErrands.drive(phantom, owner, now)")
        self.assertIn("if (!companion.hunter && !profession && PhantomErrands.drive(phantom, owner, now))", companion)
        self.assertLess(drive, companion.index("// В «паровозике» впереди идёт охотник"))
        self.assertEqual(chat.count("PhantomErrands.onChat("), 2)
        self.assertLess(manager.index("PhantomErrands.control(now)"), manager.index("\n\t\tif (_wanted)\n"))
        # Деньги и товар — только через кассу и одну фиксацию.
        self.assertNotRegex(source("Errands", H5), r"addAdena|reduceAdena|addItem|destroyItem")
        self.assertNotIn("Connection", source("Errands"))

    def test_settings(self):
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "buddyerrands"]
        self.assertEqual((switch["key"], switch["file"], switch["bulk"], switch["chronicles"]), ("PhantomCompanionErrands", "PhantomParty.ini", False, [H5]))
        self.assertTrue(any("buddyerrands" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomParty.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomPartyConfig.java").read_text(encoding="utf8")
        self.assertIn("\nPhantomCompanionErrands = False\n", ini)
        self.assertIn('config.getBoolean("PhantomCompanionErrands", false)', config)

    def test_lines_have_english(self):
        src, speech, text = source("Errands", H5), source("Speech"), source("Text")
        lines = {line for row in re.findall(r"\bsay\((.*)", src) for line in re.findall(r'"([^"]*[а-яё][^"]*)"', row)}
        self.assertGreater(len(lines), 22)
        for line in lines:
            pair = re.search(r'EN\.put\("' + re.escape(line) + r'", "((?:[^"\\]|\\.)*)"\)', speech)
            self.assertIsNotNone(pair, line)
            self.assertEqual(pair[1].count("%s"), line.count("%s"), line)
        for line in re.findall(r'PhantomText\.tr\("([^"]+)"\)', src):
            self.assertIn(f'EN.put("{line}"', text)


NPC = r"""
class Npc extends Creature{static final int INTERACTION_DISTANCE=150;final String name;Npc(String name,int x){this.name=name;this.x=x;}String getName(){return name;}}
"""

# Чего поручению нужно от игрока. Шаг дороги — сразу до точки.
WALKER = r"""
    boolean fight,sits,olympiad;int instance,maxLoad=1000000;
    boolean isInCombat(){return fight;}boolean isCastingNow(){return false;}boolean isSitting(){return sits;}void standUp(){sits=false;}boolean isAutoPlaying(){return false;}
    void abortAttack(){}void abortCast(){}void stopMove(Location l){}void setTarget(Object o){}void setRunning(){}int getHeading(){return 0;}
    boolean isInsideRadius3D(Creature c,int r){return calculateDistance2D(c)<=r;}Player getAI(){return this;}void setIntentionMoveTo(Location l){x=l.x;}
    boolean isInOlympiadMode(){return olympiad;}boolean isOnEvent(){return false;}boolean isInSiege(){return false;}boolean isInDuel(){return false;}
    int getMaxLoad(){return maxLoad;}int getCurrentLoad(){return 0;}ItemTemplate getActiveWeaponItem(){return new ItemTemplate(1);}
"""

PEOPLE = r"""
class ThreadPool {
    static final Deque<Runnable> tasks=new ArrayDeque<>();
    static void execute(Runnable r){tasks.add(r);}static void drain(){while(!tasks.isEmpty())tasks.poll().run();}
}
class PhantomPartyConfig{static boolean PHANTOM_COMPANION_ERRANDS=true;}
class PhantomTemplate {
    enum Role{DAMAGE,HEALER,TANK}
    final String name;final Role role;boolean hunter;PhantomTemplate(String name,Role role){this.name=name;this.role=role;}
    String getName(){return name;}Role getRole(){return role;}boolean isHunter(){return hunter;}Object getProfession(){return null;}List<String> getAliases(){return List.of(name.toLowerCase());}
}
class PhantomData{static final Map<String,PhantomTemplate> all=new HashMap<>();static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return all.get(n);}}
class PhantomCompanionManager {
    static final List<String> lines=new ArrayList<>();static final Map<String,Integer> owners=new HashMap<>();static boolean party=true;
    boolean isPartiedWith(Player p,PhantomTemplate t){return party;}static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
    boolean isOwner(Player p,PhantomTemplate t){return Objects.equals(owners.get(t.name),p.getObjectId());}
    static void whisper(Player from,Player to,String text){lines.add(text);}
}
class PhantomSpeech{static boolean en(){return false;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomText{static String tr(String s){return s;}}
class PhantomHunterOutfit{static int potionId(Player p){return 1539;}}
class PhantomMarketQuery{final String what;PhantomMarketQuery(boolean buy,String what,int a,int b){this.what=what;}boolean matches(int id,String name,int n){return name.toLowerCase().contains(what);}}
class MapRegionData{static MapRegionData getInstance(){return new MapRegionData();}String getClosestTownName(Npc npc){return npc.name;}}
class PhantomGates{
    static final Npc GIRAN=new Npc("Giran Castle Town",50000),ADEN=new Npc("Aden Castle Town",90000);
    static List<Npc> towns(){return List.of(ADEN,GIRAN);}static Location stand(Player p,Npc gate){return new Location(gate.x+100);}
}
class PhantomGemTrip{static boolean road=true;static boolean path(Player p,Npc npc,boolean b,ArrayDeque<Location> route){if(road)route.add(new Location(npc.x+50));return road;}}
class PhantomTownRetail {
    static final class Stall{
        final Npc npc;final Map<Integer,Long> goods=new HashMap<>();boolean open=true;long taxed;Stall(Npc npc){this.npc=npc;}
        Npc npc(){return npc;}boolean open(){return open;}long unit(int id){return goods.getOrDefault(id,0L);}void tax(long cost){taxed+=cost;}
    }
    static final Map<Npc,List<Stall>> towns=new HashMap<>();
    static List<Stall> stalls(Creature at){return towns.getOrDefault(at,List.of());}
    static Map<Integer,Long> catalog(List<Stall> list){final Map<Integer,Long> all=new HashMap<>();for(Stall s:list)s.goods.forEach((k,v)->all.merge(k,v,Math::min));return all;}
}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}int getHeight(int x,int y,int z){return z;}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();}void stopAutoPlay(Player p){}}
"""

ERRANDS = r"""
class Check {
    static final int SHOT=1463;static final long PRICE=10,START=50000;
    static Player boss,buddy;static PhantomTemplate mate;static PhantomTownRetail.Stall cheap,dear;

    static void world(){
        Db.wipe();World.clear();ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();PhantomTownSchema.ok=true;PhantomPartyConfig.PHANTOM_COMPANION_ERRANDS=true;PhantomGemTrip.road=true;forget();
        boss=new Player(1,"Boss",START);mate=new PhantomTemplate("Lina",PhantomTemplate.Role.DAMAGE);PhantomData.all.put("Lina",mate);
        cheap=new PhantomTownRetail.Stall(new Npc("Helvetia",51000));cheap.goods.put(SHOT,PRICE);dear=new PhantomTownRetail.Stall(new Npc("Denkus",50500));dear.goods.put(SHOT,PRICE+3);
        PhantomTownRetail.towns.clear();PhantomTownRetail.towns.put(PhantomGates.GIRAN,List.of(dear,cheap));
        summon();
    }
    static void summon(){buddy=new Player(2,"Lina",0);buddy.pawn=true;PhantomCompanionManager.owners.put("Lina",1);}
    static void forget(){PhantomErrands.ERRANDS.clear();PhantomErrands._ready=false;PhantomErrands._absent=false;PhantomErrands._nextWork=0;PhantomErrands.WORKING.set(false);PhantomErrands._warned=0;PhantomCompanionManager.lines.clear();}
    /** Сервер упал: в памяти ничего, напарника нет, хозяин зашёл. */
    static void reboot(){ThreadPool.tasks.clear();PhantomTownStop.blocked.clear();World.clear();forget();boss=boss.reload();}
    static void save(){if(PhantomTownStop.blocked.contains(boss))boss=boss.reload();else boss.updateDatabase();}
    static boolean say(String text){return PhantomErrands.onChat(boss,Map.of(mate,buddy),List.of(),text);}
    static PhantomErrands.Errand errand(){return PhantomErrands.ERRANDS.get(2);}
    static String stage(){return errand()==null?"":errand().stage.toString();}
    static void step(){for(var e:PhantomErrands.ERRANDS.values())e.retryAt=0;PhantomErrands.drive(buddy,boss,System.currentTimeMillis());ThreadPool.drain();}
    static void until(String stage){for(int i=0;i<40&&!stage().equals(stage);i++)step();assert stage().equals(stage):stage+" "+stage()+" "+PhantomCompanionManager.lines;}
    static void pass(){PhantomErrands._nextWork=0;PhantomErrands.control(System.currentTimeMillis());ThreadPool.drain();}
    static String last(){return PhantomCompanionManager.lines.isEmpty()?"":PhantomCompanionManager.lines.getLast();}
    static long escrow(){return Db.sum("l2hub_escrow_part","rest")+Db.sum("l2hub_escrow_due","rest");}
    static long paid(){return Db.rows("l2hub_escrow_due").stream().filter(r->"SHOP".equals(r.get("reason"))).mapToLong(r->((Number)r.get("amount")).longValue()).sum();}
    static long waiting(){return Db.sum("l2hub_errand","goods");}
    /** Главное: ни адены, ни соски не пропало и не появилось. */
    static void fair(String where){
        assert boss.purse()+escrow()+paid()==START:where+" purse "+boss.purse()+" escrow "+escrow()+" paid "+paid();
        assert (boss.has(SHOT)+waiting())*PRICE==paid():where+" has "+boss.has(SHOT)+" waiting "+waiting()+" paid "+paid();
        final long stored=Db.rows("items").stream().filter(r->((Number)r.get("item_id")).intValue()==SHOT).mapToLong(r->((Number)r.get("count")).longValue()).sum();
        assert stored==boss.has(SHOT):where+" stored "+stored+" has "+boss.has(SHOT);
    }
    static void done(String where,long goods,long spent)throws SQLException{
        fair(where);
        assert boss.has(SHOT)==goods && boss.purse()==START-spent && escrow()==0 && waiting()==0:where+" has "+boss.has(SHOT)+" purse "+boss.purse()+" escrow "+escrow()+" waiting "+waiting();
        assert PhantomEscrow.audit(1)==0:where;
    }

    public static void main(String[] args)throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        // Весь путь: город по имени, прилавок дешевле, сдача назад.
        world();boss.x=0;
        assert say("Лина, сгоняй в Гиран за 500 сосок d, дороже 15 не бери");ThreadPool.drain();
        assert boss.purse()==START-7500 && escrow()==7500 && last().contains("Гиране"):last();
        assert !say("ты классная") && say("как там поручение?") && last().contains("7500"):last();
        until("WALK");assert buddy.x==50100;until("BUY");assert buddy.x==51050 && buddy.tele==1;until("BACK");assert paid()==5000 && cheap.taxed==5000 && dear.taxed==0 && waiting()==500;
        assert say("отмена") && last().contains("Поздно") && stage().equals("BACK");
        until("");assert buddy.x==0 && last().equals("Держи: Soulshot: D-grade, 500 шт. по 10. Потратил 5000, сдачи 2500."):last();done("path",500,5000);
        assert boss.said.getLast().equals("Вернулось с поручения: 2500 аден.");
        // Второй раз — в ту же стопку.
        assert say("купи 100 сосок d по 10");ThreadPool.drain();until("");assert boss.has(SHOT)==600;done("again",600,6000);

        // Недосказанное — спросит. Число на вопрос о цене — предел, «по любой» — нынешняя.
        world();assert say("купи сосок d") && stage().equals("COUNT") && say("200") && stage().equals("LIMIT") && last().contains("по 10");
        assert say("12");ThreadPool.drain();assert escrow()==2400;until("");done("asked",200,2000);
        world();say("купи сосок d");say("200");assert say("по любой");ThreadPool.drain();assert escrow()==2000;until("");done("any",200,2000);
        world();say("купи сосок d");assert say("нет") && errand()==null && last().contains("никуда");done("no count",0,0);
        world();say("купи 100 сосок d");assert say("отмена") && errand()==null;done("no limit",0,0);
        // На сумму: сколько влезет, сдача назад.
        world();assert say("купи сосок d на 1005");ThreadPool.drain();assert escrow()==1005;until("");done("total",100,1000);

        // Дороже предела: спросил, ждёт; «нет» — деньги назад, «да» — доплата, меньшее число — не отдают.
        world();say("купи 100 сосок d по 5");ThreadPool.drain();until("ASK");assert last().contains("а ты говорил до 5");
        step();assert stage().equals("ASK") && say("бери до 7") && last().contains("По 7 не отдают") && stage().equals("ASK");
        assert say("нет");until("");done("dear no",0,0);
        world();say("купи 100 сосок d по 5");ThreadPool.drain();until("ASK");assert say("нет, 10 дорого");until("");done("no with the price",0,0);
        world();say("купи 100 сосок d по 5");ThreadPool.drain();until("ASK");assert say("не дороже 12");ThreadPool.drain();assert escrow()==1000:"предел, а не отказ";until("");done("cap",100,1000);
        // Без пати напарник стоит на месте: не берёт, а выгнали с деньгами — возврат сразу, а не через двадцать минут.
        world();PhantomCompanionManager.party=false;assert say("купи 100 сосок d по 10")&&last().contains("в пати")&&errand()==null;done("no party",0,0);PhantomCompanionManager.party=true;
        world();say("купи 100 сосок d по 10");ThreadPool.drain();assert escrow()==1000;PhantomCompanionManager.party=false;PhantomErrands.control(System.currentTimeMillis());ThreadPool.drain();assert errand()==null;done("kicked",0,0);PhantomCompanionManager.party=true;
        world();say("купи 100 сосок d по 5");ThreadPool.drain();until("ASK");assert say("да");ThreadPool.drain();assert escrow()==1000;until("");done("dear yes",100,1000);
        world();say("купи 100 сосок d по 5");ThreadPool.drain();until("ASK");boss.set(100);say("да");ThreadPool.drain();until("");
        assert boss.has(SHOT)==50 && boss.purse()==100 && escrow()==0;
        world();say("купи 100 сосок d по 5");ThreadPool.drain();until("ASK");errand().since-=200000;step();assert last().contains("Не дождался");until("");done("silence",0,0);
        // Цена выросла между вопросом и покупкой.
        world();say("купи 100 сосок d по 11");ThreadPool.drain();until("BUY");cheap.goods.put(SHOT,12L);dear.goods.put(SHOT,20L);until("ASK");assert last().contains("тут по 12");say("нет");until("");done("raised",0,0);
        // Прилавок закрылся, дороги нет: через телепорт один раз, не нашёл — деньги назад.
        world();PhantomGemTrip.road=false;say("купи 100 сосок d по 10");ThreadPool.drain();until("");assert buddy.tele>=3:buddy.tele;done("no road",100,1000);
        world();say("купи 100 сосок d по 10");ThreadPool.drain();until("BUY");cheap.open=false;until("");done("closed",0,0);

        // Не за что, не унести, не до того.
        world();assert say("купи 100000 сосок d по 10") && errand()==null && last().contains("1000000");ThreadPool.drain();done("poor",0,0);
        world();boss.maxLoad=300;assert say("купи 101 сосок d по 10") && last().contains("не унесёшь") && errand()==null;assert say("купи 100 сосок d по 10");ThreadPool.drain();until("");done("weight",100,1000);
        world();boss.instance=0;boss.olympiad=true;assert say("купи 100 сосок d по 10") && errand()==null;
        world();say("купи 100 сосок d по 10");ThreadPool.drain();boss.fight=true;step();assert stage().equals("GO");errand().since-=70000;step();boss.fight=false;until("");assert buddy.tele==0;done("fight",0,0);
        world();boss.bag.full=true;say("купи 100 сосок d по 10");ThreadPool.drain();until("HAND");step();step();assert stage().equals("HAND") && last().contains("освободи сумку") && waiting()==100;boss.bag.full=false;until("");done("full bag",100,1000);
        // Незнакомое: «купи» переспросит, «возьми» и чужая фраза пройдут мимо. Чужой хозяин и охотник не слышат.
        world();assert say("купи 5 драконов") && last().contains("Не знаю") && !say("возьми моба") && !say("го мочить");
        PhantomCompanionManager.owners.put("Lina",9);assert !say("купи 100 сосок d по 10");PhantomCompanionManager.owners.put("Lina",1);
        mate.hunter=true;assert !say("купи 100 сосок d по 10");mate.hunter=false;
        PhantomPartyConfig.PHANTOM_COMPANION_ERRANDS=false;assert !say("купи 100 сосок d по 10");
        // Занят — второе не берёт.
        world();say("купи 100 сосок d по 10");ThreadPool.drain();assert say("купи 200 сосок d по 10") && last().contains("ещё не закончил");until("");done("busy",100,1000);
        // Едет тот, кто бьёт, а лекарь остаётся.
        world();final Player healer=new Player(3,"Heal",0);healer.pawn=true;final PhantomTemplate cure=new PhantomTemplate("Heal",PhantomTemplate.Role.HEALER);PhantomData.all.put("Heal",cure);PhantomCompanionManager.owners.put("Heal",1);
        PhantomErrands.onChat(boss,Map.of(cure,healer,mate,buddy),List.of(),"купи 100 сосок d по 10");assert PhantomErrands.ERRANDS.keySet().equals(Set.of(2));
        world();PhantomErrands.onChat(boss,Map.of(cure,healer,mate,buddy),List.of(cure),"купи 100 сосок d по 10");assert PhantomErrands.ERRANDS.keySet().equals(Set.of(3));

        // Отмена на каждом шаге до покупки, в том числе пока рабочий поток занят, — вернулось всё.
        for(String at:List.of("PAY","GO","WALK","ASK","BUY")){
            world();say("купи 100 сосок d по "+(at.equals("ASK")?5:10));
            if(!at.equals("PAY")){ThreadPool.drain();until(at);}
            assert say("отмена"):at;ThreadPool.drain();until("");done("cancel "+at,0,0);
        }
        world();say("купи 100 сосок d по 10");ThreadPool.drain();until("BUY");PhantomErrands.drive(buddy,boss,System.currentTimeMillis());assert errand().busy && say("отмена") && last().contains("сворачиваюсь");ThreadPool.drain();until("");done("cancel busy",0,0);

        // Напарника отпустили, хозяин вышел, ключ выключили — на любом шаге; товар и деньги приносит проход, один раз.
        for(String at:List.of("GO","WALK","BUY","BACK","HAND"))for(int how=0;how<4;how++){
            world();say("купи 100 сосок d по 12");ThreadPool.drain();until(at);
            final boolean bought=paid()>0;final String where="left "+how+" at "+at;
            switch(how){
                case 0->PhantomCompanionManager.owners.remove("Lina");
                case 1->World.players.remove(1);
                case 2->PhantomPartyConfig.PHANTOM_COMPANION_ERRANDS=false;
                default->errand().started-=1300000;
            }
            pass();pass();
            if(how==1){assert boss.purse()==START-1200:where;boss=boss.reload();pass();}
            assert errand()==null:where;done(where,bought?100:0,bought?1000:0);
            if(bought)assert boss.said.stream().anyMatch(s->s.contains("передал покупку")):where;
        }
        // Ключ выключен и поручений никогда не было — таблиц не заводим.
        world();PhantomPartyConfig.PHANTOM_COMPANION_ERRANDS=false;pass();assert !Db.data.containsKey("l2hub_errand"):Db.data;
        // Пока поручение живо, проход не трогает ни его денег, ни товара: их привезёт напарник.
        world();say("купи 100 сосок d по 12");ThreadPool.drain();until("BACK");pass();assert boss.has(SHOT)==0 && escrow()==200 && errand()!=null;
        // Одну и ту же запись о товаре дважды не отдать; номер персонажа достался другому — не отдать вовсе.
        final var row=PhantomErrands.bought(errand().deal);assert PhantomErrands.give(boss,row) && !PhantomErrands.give(boss,row) && boss.has(SHOT)==100;until("");done("twice",100,1000);
        world();say("купи 100 сосок d по 10");ThreadPool.drain();until("BACK");Db.set("characters","charId",1,"createDate","2026-02-02");assert !PhantomErrands.give(boss,PhantomErrands.bought(errand().deal)) && boss.has(SHOT)==0;
        // Прошлая сделка этого напарника осталась открытой: её деньги — назад, а не в новую покупку.
        world();say("купи 100 сосок d по 12");ThreadPool.drain();PhantomErrands.ERRANDS.clear();say("купи 100 сосок d по 10");ThreadPool.drain();assert errand().held==1000;until("");done("old deal",100,1000);
        // Персонажа удалили, номер достался другому: чужого он не получит.
        world();say("купи 100 сосок d по 10");ThreadPool.drain();until("BACK");Db.set("characters","charId",1,"createDate","2026-02-02");reboot();pass();pass();assert boss.has(SHOT)==0 && boss.purse()==START-1000 && waiting()==0;

        // Обрыв в каждой точке: взнос, доплата, покупка, передача, сдача.
        int runs=0;
        for(int story=0;story<3;story++)for(Db.Fault fault:Db.Fault.values()){
            if(fault==Db.Fault.NONE)continue;
            for(int at=1;;at++){
                world();
                final String where=story+" "+fault+" at "+at;
                Db.arm(fault,at);
                boolean killed=false;
                try{
                    say("купи 100 сосок d по "+(story==1?5:25));ThreadPool.drain();
                    for(int i=0;i<30&&errand()!=null;i++){
                        if(stage().equals("ASK"))say("да");
                        if(story==2&&stage().equals("BUY")&&i>4)say("отмена");
                        if(PhantomTownStop.blocked.contains(boss))boss=boss.reload();
                        step();
                        if(i==12)Db.down=false;
                    }
                }catch(Killed e){killed=true;}
                final boolean fired=Db.fired;
                Db.arm(Db.Fault.NONE,0);
                if(killed)reboot();else save();
                fair(where);
                // Посреди всего ещё раз выключили и включили.
                if(at%2==0)reboot();
                for(int i=0;i<3;i++){pass();save();}
                for(int i=0;i<20&&errand()!=null;i++){step();save();}
                pass();save();
                assert errand()==null && escrow()==0 && waiting()==0:where+" "+stage()+" "+escrow()+" "+waiting();
                fair(where);
                // Доплата не прошла — купит, на сколько хватило, и скажет об этом.
                assert Set.of(0L,100L).contains(boss.has(SHOT)) || (story==1 && boss.has(SHOT)==50):where;
                assert Db.rows("l2hub_escrow").stream().allMatch(r->!"OPEN".equals(r.get("state"))) && PhantomEscrow.audit(1)==0:where;
                if(!fired)break;
                runs++;
            }
        }
        assert runs>900:runs;
    }
}
"""

WORDS = r"""
class Check {
    static final List<String> NAMES=List.of("лина","linochka");
    static void ask(String text,String want){
        final var a=PhantomErrandModel.parse(text,NAMES);
        final String got=a==null?"-":a.goods()+(a.goods()==PhantomErrandModel.Goods.NAMED?"("+a.name()+")":"")+" g"+a.grade()+" n"+a.count()+" l"+a.limit()+" t"+a.total()+" "+a.town()+(a.sure()?"":" ?");
        assert got.equals(want):text+" -> "+got;
    }
    static void hear(String text,PhantomErrandModel.Word word,long number,boolean any){
        final var r=PhantomErrandModel.reply(text,NAMES);assert r.word()==word && r.number()==number && r.any()==any:text+" -> "+r;
    }
    public static void main(String[] args){
        ask("Сгоняй в Гиран за 5000 сосок B, дороже 30 за штуку не бери","SOULSHOT g3 n5000 l30 t0 giran castle");
        ask("сбегай за 5 000 бсс а-грейд до 200","BLESSED g4 n5000 l200 t0 null");
        ask("купи мне в адене 500 мана банок не дороже 1к","MANA g-1 n500 l1000 t0 aden castle");
        ask("купи стрел с 3000 по 5","ARROW g2 n3000 l5 t0 null");
        ask("докупи сосок на 100к","SOULSHOT g-1 n0 l0 t100000 null");
        ask("купи 1000 сосок, потрать не больше 50к","SOULSHOT g-1 n1000 l0 t50000 null");
        ask("купи тысячу соулшотов","SOULSHOT g-1 n1000 l0 t0 null");
        ask("Лина, купи 200 банок","HEALING g-1 n200 l0 t0 null");
        ask("купи уголь 300 по 100","NAMED(уголь) g-1 n300 l100 t0 null");
        ask("слетай в руну, возьми 50 свитков воскрешения","RESURRECTION g-1 n50 l0 t0 rune");
        ask("buy 5000 b soulshots no more than 30 each","SOULSHOT g3 n5000 l30 t0 null");
        ask("go to giran for 200 soe","ESCAPE g-1 n200 l0 t0 giran castle");
        ask("купи 10 blessed spiritshot (s-grade)","BLESSED g5 n10 l0 t0 null");
        ask("возьми моба","NAMED(моба) g-1 n0 l0 t0 null ?");
        for(String talk:List.of("возьми ассист","го мочить","сходи поспи","где купить сосок","привет","")){final var a=PhantomErrandModel.parse(talk,NAMES);assert a==null||!a.sure():talk;}
        hear("да",PhantomErrandModel.Word.YES,0,false);hear("Лина, да",PhantomErrandModel.Word.YES,0,false);hear("нет, дорого",PhantomErrandModel.Word.NO,0,false);
        hear("нет, 500 дорого",PhantomErrandModel.Word.NO,500,false);hear("не дороже 500",PhantomErrandModel.Word.NONE,500,false);hear("no more than 500",PhantomErrandModel.Word.NONE,500,false);
        hear("не бери",PhantomErrandModel.Word.NO,0,false);hear("бери до 40",PhantomErrandModel.Word.YES,40,false);hear("отмена",PhantomErrandModel.Word.CANCEL,0,false);
        hear("как там поручение?",PhantomErrandModel.Word.STATUS,0,false);hear("ты где",PhantomErrandModel.Word.STATUS,0,false);hear("5000",PhantomErrandModel.Word.NONE,5000,false);hear("по любой",PhantomErrandModel.Word.NONE,0,true);
        // Аванс и сколько на него взять.
        assert PhantomErrandModel.advance(100,30,0)==3000 && PhantomErrandModel.advance(0,0,777)==777 && PhantomErrandModel.advance(1000000,Long.MAX_VALUE/2,0)<0;
        assert PhantomErrandModel.affordable(100,30,3000)==100 && PhantomErrandModel.affordable(100,31,3000)==96 && PhantomErrandModel.affordable(0,7,100)==14 && PhantomErrandModel.affordable(5,0,100)==0;
        assert PhantomErrandModel.spoken("Giran Castle Town").equals("Гиране") && PhantomErrandModel.spoken("Nowhere").equals("Nowhere");
    }
}
"""


if __name__ == "__main__":
    unittest.main()