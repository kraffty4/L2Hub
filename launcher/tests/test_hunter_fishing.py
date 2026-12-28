# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Вечер рыбака (HunterFishing): настоящий код модуля, мир, предметы, рыбалка Mobius и касса — заглушки."""
import json
from pathlib import Path
import re
import unittest

try:
    from .test_hunter_market_chat import run_java, source
except ImportError:
    from test_hunter_market_chat import run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
H5 = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom"


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import "))).replace("public final class", "final class")


def package_methods(path):
    """Подписи, которыми класс виден остальному модулю."""
    text = path.read_text(encoding="utf8")
    return {re.sub(r"\s+", " ", m) for m in re.findall(r"^\tstatic (?!final |class )(?:volatile )?([\w.<>\[\]]+ \w+\([^)]*\))", text, re.M)}


class HunterFishingTest(unittest.TestCase):
    def test_wiring(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterFishing = False\nHunterFishingMax = 3\nHunterFishingMinutes = 40\n", ini)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "hunterfishing"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("HunterFishing", False, ["ct26_highfive"]))
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf8")
        # Удочка раньше правил кача: иначе охотник с удочкой пойдёт бить мобов.
        self.assertLess(manager.index("PhantomFishing.drive(player, (hunter.phase == Phase.HUNT) && (hunter.enemyId == 0) && !red && !(PhantomFishing.busy(player) && PhantomConsta.due(player.getName(), now)), now)"), manager.index("PhantomRaid.getInstance().drive(player, now)"))
        self.assertIn("PhantomFishing.restored(player, now);", manager)
        # Арена, стадион и осада ведут охотника раньше рыбалки: удочку убирают до них, иначе он не ударит ни разу. Беглец обездвижен леской.
        self.assertLess(manager.index("PhantomFishing.drive(player, false, now);"), manager.index("PhantomEvents.getInstance().drive(player, hunter.template, now)"))
        self.assertLess(manager.index("if ((hunter.spot == null) && (hunter.enemyId != 0) && fight(hunter, player, now))"), manager.index("final HuntSpot near = nearestFreeSpot(player);"))
        flee = (CORE / "PhantomPk.java").read_text(encoding="utf8")
        self.assertRegex(flee, r"private static void flee\([^)]*\)\s*\{\s*//[^\n]*\s*PhantomFishing\.drive\(hunter, false,")
        fishing = (H5 / "PhantomFishing.java").read_text(encoding="utf8")
        for reason in ("PhantomEvents.getInstance().isBusy(player)", "PhantomOlympiad.getInstance().isBusy(player)", "PhantomConsta.due(player.getName(), System.currentTimeMillis())"):
            self.assertIn(reason, fishing)
        self.assertIn("|| PhantomFishing.busy(player)", (CORE / "PhantomEvents.java").read_text(encoding="utf8"))
        outfit = (CORE / "PhantomHunterOutfit.java").read_text(encoding="utf8")
        self.assertIn("|| PhantomFishing.keeps(player, item)", outfit)
        self.assertIn("!item.isEquipped() && !PhantomFishing.isRod(item)", outfit)

    def test_stub_matches(self):
        """На четырёх хрониках вместо рыбалки заглушка: разойдутся подписи — они не соберутся."""
        self.assertLessEqual(package_methods(CORE / "PhantomFishing.java") - {"void prepare(Player player, Evening evening)"}, package_methods(H5 / "PhantomFishing.java"))
        self.assertGreater(len(package_methods(CORE / "PhantomFishing.java")), 8)

    def test_lines_have_english(self):
        speech = (CORE / "PhantomSpeech.java").read_text(encoding="utf8")
        src = (H5 / "PhantomFishing.java").read_text(encoding="utf8")
        lines = [line for block in re.findall(r"_LINES =\n\t\{\n(.*?)\n\t\};", src, re.S) for line in re.findall(r'"([^"]+)"', block)]
        self.assertEqual(len(lines), 11)
        for line in lines:
            self.assertIn(f'EN.put("{line}"', speech)

    def test_world_names_stages(self):
        """Окно знает каждый этап вечера."""
        world = (ROOT / "launcher/l2hub/ui/world.js").read_text(encoding="utf8")
        for stage in ("SHOP", "SHORE", "MONSTER", "SELL"):
            self.assertRegex(world, rf"FISH_STAGE = \{{[^}}]*\b{stage}:")
        self.assertIn("a.stage === 'FISH'", world)

    def test_shore(self):
        run_java(self, SHORE + body(source("FishingShore", "ct26_highfive")).replace("@value #", "@code "))

    def test_evening(self):
        model = body(source("FishingModel"))
        bridge = body(source("Fishing", "ct26_highfive"))
        # В одном файле нет пакетов: вложенные имена модели — полностью.
        bridge = re.sub(r"(?<![\w.])(Stage|Trip)(?=[ .(>])", r"PhantomFishingModel.\1", bridge)
        bridge = bridge.replace("System.currentTimeMillis()", "Clock.now")
        bridge = bridge.replace("PhantomFishingModel.Stage stage(", "Stage stage(")
        bridge = bridge.replace("Shore ", "PhantomFishingShore.Shore ").replace("<Shore>", "<PhantomFishingShore.Shore>")
        run_java(self, EVENING + model + bridge)


SHORE = r"""
import java.util.stream.*;
class Location { final int x,y,z; Location(int a,int b,int c){x=a;y=b;z=c;} int getX(){return x;} int getY(){return y;} int getZ(){return z;} }
/** Суша на западе, вода с x=500, на востоке скала; стена у y=-300 закрывает воду. */
class GeoEngine {
    static final GeoEngine I=new GeoEngine(); static GeoEngine getInstance(){return I;}
    boolean hasGeo(int x,int y){return true;}
    boolean canMoveToTarget(int x,int y,int z,int tx,int ty,int tz,int i){return ty!=40;}
    int getHeight(int x,int y,int z){return x>=1500?400:x>=500?-200:0;}
    boolean canSeeTarget(int x,int y,int z,int tx,int ty,int tz,int i){return y>-300;}
}
class PhantomPath {
    static int calls;
    record Result(List<Location> points) {}
    static Result near(int x,int y,int z,int tx,int ty,int tz,int reach,int i,int nodes,int step,int floor){
        assert reach>=100 && reach<=126 && floor>0 && nodes<=30000;
        return new Result(ty==0?List.of(new Location(tx+reach,ty,tz)):null);
    }
    static List<Location> find(int x,int y,int z,int tx,int ty,int tz,int reach,int inst){calls++; return ty>1000?null:List.of(new Location((x+tx)/2,(y+ty)/2,0));} }
class Check {
    public static void main(String[] a){
        final var water=new PhantomFishingShore.Water(){
            public int surface(int x,int y){return x>=500?-50:PhantomFishingShore.NO_WATER;}
            public boolean wet(int x,int y,int z){return x>=500;}
        };
        final var shores=PhantomFishingShore.scan(water,0,0,0);
        assert shores.size()>=5:shores.size();
        for(var s:shores){
            // Стоит на суше, до воды достаёт, смотрит на неё, воду видно, дорога доходит до самого места.
            assert s.at().x<500 && s.at().x>=250:s.at().x;
            assert s.at().y>-300 && s.at().y<=1000;
            assert s.at().y!=40:"цель в радиусе поиска, но последний шаг закрыт";
            assert s.turn()<=3||s.turn()>=13:s.turn();
            final Location last=s.way().get(s.way().size()-1); assert last.x==s.at().x && last.y==s.at().y;
            for(var o:shores)assert o==s||Math.hypot(o.at().x-s.at().x,o.at().y-s.at().y)>=140;
        }
        final var back=PhantomFishingShore.back(shores.get(0).way(),new Location(0,0,0)); assert back.get(0)==shores.get(0).way().getLast() && back.getLast().x==0 && back.size()==shores.get(0).way().size()+1;
        assert IntStream.range(1,shores.size()).allMatch(i->shores.get(i-1).length()<=shores.get(i).length());
        assert PhantomPath.calls<=60;
        assert PhantomFishingShore.turn(water,400,0,0)==0 && PhantomFishingShore.turn(water,100,0,0)==-1;
        assert PhantomFishingShore.turn(water,400,-500,0)==-1:"за стеной воды не видно";
        assert PhantomFishingShore.headingOf(4)==16384;
        // До первого поворота от прилавка можно пройти только с одной стороны.
        final var bank=new Location(400,0,0);
        final var blocked=new PhantomFishingShore.Shore(bank,0,List.of(new Location(150,40,0),bank),700);
        assert PhantomFishingShore.outward(20,0,0,blocked,true).getFirst().x==210:"не пересчитан подход от кассы";
        assert PhantomFishingShore.outward(0,0,0,shores.get(0),true)==shores.get(0).way():"пропал готовый путь";
        final var close=PhantomFishingShore.home(1000,0,0,new Location(0,0,0),126);
        assert close.size()==1 && close.getFirst().x==126:"клетка самого рыбака не нужна";
        assert PhantomFishingShore.home(1000,0,0,new Location(0,20,0),126).getLast().y==20:"обычный поиск про запас";
        assert PhantomFishingShore.home(1000,0,0,new Location(0,1500,0),126)==null;
    }
}
"""

EVENING = r"""
import java.lang.reflect.Field;
import java.util.concurrent.*;
import java.util.logging.*;
class Check {
    static long clock; static Player pine; static Merchant npc=new Merchant(31569,0,0);
    static void check(boolean ok,Object what){if(!ok)throw new AssertionError(what);}
    static String trip(){return pine.vars.getOrDefault("L2HubFishing","").toString();}
    static Player hunter(long adena){final Player p=new Player(1,"Pine");p.x=2000;p.bag.add(p.sword=new Item(200,1));p.bag.add(p.shield=new Item(300,1));p.bag.equipItem(p.sword);p.bag.equipItem(p.shield);p.adena.count=adena;World.all.put(1,p);return p;}
    static PhantomFishing.Drive tick(){Clock.now+=2000;clock=Clock.now;return PhantomFishing.drive(pine,true,clock);}
    static void until(String stage){for(int i=0;i<400&&!trip().startsWith(stage);i++)tick();check(trip().startsWith(stage),stage+" <- "+trip()+" "+PhantomFishing.stateForBrain(pine));}
    static void hold(int seconds){for(int i=0;i<seconds&&ThreadPool.pole!=null;i++){Clock.now+=1000;clock=Clock.now;ThreadPool.pole.run();}}
    static void model(){
        final var M=PhantomFishingModel.Stage.FISH;
        final var one=new PhantomFishingModel.Trip(M,31569,7,8,100,200,3,40,50);
        check(one.equals(PhantomFishingModel.decode(one.encode())),"codec");
        for(String bad:new String[]{null,"","FISH;1;2;3;4;5;6;7","NOPE;1;2;3;4;5;6;7;8","FISH;x;2;3;4;5;6;7;8"})check(PhantomFishingModel.decode(bad)==null,bad);
        int fishers=0;for(int i=0;i<5000;i++)if(PhantomFishingModel.fisher("Hunter"+i,false))fishers++;
        check(fishers>300&&fishers<520,fishers);check(!PhantomFishingModel.fisher("Hunter1",true),"reckless");
        final long[] prices={2000,6000,40000,200000,0,900000};
        check(PhantomFishingModel.rod(-1,5,prices,100000)==2,"rod");check(PhantomFishingModel.rod(-1,1,prices,100000)==1,"grade");
        check(PhantomFishingModel.rod(-1,5,prices,1000)==-1&&PhantomFishingModel.rod(3,5,prices,0)==3,"own");
        check(PhantomFishingModel.periodLeft(360)==180&&PhantomFishingModel.periodLeft(1439)==0&&PhantomFishingModel.periodLeft(0)==60,"day");
        // Рыба устала — качать, упирается — крутить, хитрая — наоборот; изредка ошибка.
        check(PhantomFishingModel.pull(0,false,50)==1313&&PhantomFishingModel.pull(1,false,50)==1314&&PhantomFishingModel.pull(0,true,50)==1314&&PhantomFishingModel.pull(1,true,50)==1313,"pull");
        check(PhantomFishingModel.pull(0,false,0)==1314,"mistake");
        check(PhantomFishingModel.over(5,10,false,false,1,false)==null&&PhantomFishingModel.over(10,10,false,false,1,false)!=null&&PhantomFishingModel.over(5,10,true,false,1,false)!=null&&PhantomFishingModel.over(5,10,false,false,0,false)!=null&&PhantomFishingModel.over(5,10,false,false,1,true)!=null,"over");
        final long day=86400000L;
        final var trip=new PhantomFishingModel.Trip(M,1,0,0,day,day+1000,0,0,0);
        check(PhantomFishingModel.resume(trip,day+10,false)==PhantomFishingModel.Stage.SHORE&&PhantomFishingModel.resume(trip,day+2000,true)==PhantomFishingModel.Stage.SELL&&PhantomFishingModel.resume(trip,day+2000,false)==null&&PhantomFishingModel.resume(trip,3*day,true)==null&&PhantomFishingModel.resume(trip,1,true)==null,"resume");
        check(PhantomFishingModel.due(0,5)&&!PhantomFishingModel.due(day,day+1000)&&PhantomFishingModel.due(day,day-1000)&&PhantomFishingModel.due(day,2*day),"due");
    }
    public static void main(String[] args){
        Logger.getLogger("PhantomFishing").setLevel(Level.OFF);
        model();
        clock=Clock.now;SpawnTable.npc=npc;World.objects.add(npc);
        PhantomTemplate fisher=null;for(int i=0;fisher==null;i++)if(PhantomFishingModel.fisher("Pine"+i,false))fisher=new PhantomTemplate("Pine"+i);

        pine=hunter(4_000_000);
        // Ключ выключен — ничего; включён — сначала ищутся берега.
        PhantomFishing.control(clock);check(!PhantomFishing.start(pine,fisher,clock),"off");
        PhantomHuntersConfig.HUNTER_FISHING=true;
        check(!PhantomFishing.start(pine,fisher,clock),"no shores yet");
        PhantomFishing.control(clock);
        check(PhantomFishing.ready(),"scan");
        PhantomHunterManager.mood=PhantomMood.TIRED;check(!PhantomFishing.start(pine,fisher,clock),"tired");PhantomHunterManager.mood=PhantomMood.FOCUSED;
        final long rich=pine.adena.count;pine.adena.count=50000;check(!PhantomFishing.start(pine,fisher,clock),"poor");pine.adena.count=rich;
        PhantomHunterOutfit.room=9;check(!PhantomFishing.start(pine,fisher,clock),"no room for the catch");PhantomHunterOutfit.room=99;
        pine.party=true;check(!PhantomFishing.start(pine,fisher,clock),"party");pine.party=false;
        Busy.event=true;check(!PhantomFishing.start(pine,fisher,clock),"event");Busy.event=false;Busy.olympiad=true;check(!PhantomFishing.start(pine,fisher,clock),"olympiad");Busy.olympiad=false;
        Busy.consta=true;check(!PhantomFishing.start(pine,fisher,clock),"consta");Busy.consta=false;

        // Полный вечер.
        check(PhantomFishing.start(pine,fisher,clock)&&PhantomFishing.busy(pine),"start");
        until("SHORE");
        final long spent=rich-pine.adena.count;
        check(spent>0&&spent<=rich/4,"spent "+spent);
        check(spent==Till.paid,"every coin went through the till: "+spent+" "+Till.paid);
        check(trip().split(";")[7].equals(""+spent),"counts what it spent "+trip()+" "+spent);
        check(pine.count(6529+PhantomFishingModel.rod(-1,2,new long[]{2000,6000,40000,200000,0,0},rich/4))==1,"rod");
        check(pine.getSkillLevel(1312)==1&&pine.getSkillLevel(1313)>=1&&pine.getSkillLevel(1313)<=27,"skills");
        // Длинный заплыв в Руне. Остаток до одного поворота каждые две секунды по журналу сервера.
        pine.moving=true;
        for(int left:new int[]{1440,1335,1234,1128,1015,907,792,740,640,529,422,321,212,92}){
            pine.x=1500-left;
            check(tick()==PhantomFishing.Drive.LEADS && trip().startsWith("SHORE"),"плывёт к берегу, осталось "+left);
        }
        pine.moving=false;
        tick();check(pine.x==1500,"срезал обход на пути к воде: "+pine.x);
        until("FISH");
        check(Math.hypot(pine.x-1000,pine.y)<30,"at the water "+pine.x);
        // Оружие в сохранении раньше, чем удочка в руках.
        hold(12);
        check(PhantomFishing.isRod(pine.hand(0))&&pine.hand(1).type==EtcItemType.LURE,"rigged");
        check(trip().split(";")[2].equals(""+pine.sword.id)&&trip().split(";")[3].equals(""+pine.shield.id),trip());
        check(pine.fishing,"cast");
        // Улов считается, только когда рыба правда в сумке.
        pine.fishCombat=new Fishing(1);hold(3);check(pine.used.contains(1314),"reel "+pine.used);
        pine.fishCombat._mode=0;hold(3);check(pine.used.contains(1313),"pump");
        pine.bag.add(new Item(6411,1));pine.fishCombat=null;pine.fishing=false;hold(2);
        check(trip().split(";")[6].equals("1"),trip());
        pine.fishCombat=new Fishing(1);pine.fishing=true;hold(3);pine.fishCombat=null;pine.fishing=false;hold(2);
        check(trip().split(";")[6].equals("1"),"got away "+trip());

        // Монстр на крючке: удочка убрана, своё оружие и щит в руках, бой; потом снова к воде.
        hold(8);check(pine.fishing,"cast again");
        final Monster beast=new Monster(18323,pine.x+50,pine.y);beast.target=pine;World.objects.add(beast);
        check(tick()==PhantomFishing.Drive.LEADS&&PhantomCompanionManager.enemy==beast&&trip().startsWith("MONSTER"),trip());
        check(pine.hand(0)==pine.sword&&pine.hand(1)==pine.shield&&!pine.fishing&&ThreadPool.pole==null,"armed");
        beast.dead=true;World.objects.remove(beast);
        until("FISH");hold(12);check(PhantomFishing.isRod(pine.hand(0)),"rod again");

        // Рядом сел живой — перекинуться словом, но не каждый тик.
        final Player rain=new Player(7,"Rain");rain.live=true;rain.sitting=true;rain.x=pine.x+80;rain.y=pine.y;World.objects.add(rain);
        for(int i=0;i<20;i++)tick();
        check(PhantomChat.said.contains("FISHING_COMPANY"),PhantomChat.said);
        World.objects.remove(rain);

        // Перезапуск посреди ужения: оружие сразу в руках, вечер продолжается, деньги второй раз не тратит.
        final long purse=pine.adena.count;
        World.all.clear();PhantomFishing.control(clock);check(!PhantomFishing.busy(pine)&&ThreadPool.pole==null,"left the world");
        pine.fishing=false;pine.fishCombat=null;World.all.put(1,pine);
        PhantomFishing.restored(pine,clock);
        check(pine.hand(0)==pine.sword&&pine.hand(1)==pine.shield&&PhantomFishing.busy(pine)&&trip().startsWith("SHORE"),trip());
        until("FISH");check(pine.adena.count==purse,"no second shopping");

        // Время вышло: улов — рыбаку за полцены, снасти остаются, вечер забыт.
        hold(12);pine.fishing=false;Clock.now+=41*60000L;hold(8);
        // Обратной дороги поиск не нашёл: идёт той же, какой пришёл.
        PhantomFishingShore.blind=true;
        PhantomFishing.Drive end=null;for(int i=0;i<200&&end!=PhantomFishing.Drive.DONE;i++)end=tick();
        check(end==PhantomFishing.Drive.DONE,"end "+trip());
        check(pine.adena.count==purse+50&&pine.count(6411)==0,"sold "+(pine.adena.count-purse));
        check(pine.hand(0)==pine.sword&&trip().isEmpty()&&!PhantomFishing.busy(pine),"home");PhantomFishingShore.blind=false;
        check(PhantomFishing.keeps(pine,pine.bag.items.stream().filter(PhantomFishing::isRod).findFirst().get()),"keeps the rod");
        check(!PhantomFishing.start(pine,fisher,clock),"once a day");

        // В сохранении нет старого маршрута. Сам NPC недоступен, но можно подойти к нему со стороны дороги.
        pine.x=1000;pine.y=0;pine.bag.add(new Item(6411,19));
        final long previous=pine.adena.count;
        pine.vars.put("L2HubFishing","FISH;31569;0;0;"+(clock-900000)+";"+(clock-1000)+";19;0;0");
        PhantomFishingShore.blind=true;PhantomFishingShore.detour=true;
        PhantomFishing.restored(pine,clock);
        check(trip().startsWith("SELL;"),trip());
        check(tick()==PhantomFishing.Drive.LEADS && pine.x==1600 && pine.count(6411)==19,"пропустил первый поворот после перезапуска");
        final Monster guard=new Monster(18323,pine.x+40,pine.y);guard.target=pine;World.objects.add(guard);
        check(tick()==PhantomFishing.Drive.LEADS && PhantomCompanionManager.enemy==guard && trip().startsWith("SELL;"),"напали по дороге");
        guard.dead=true;World.objects.remove(guard);
        pine.x=200; // После погони последняя точка ближе, но за оградой.
        check(tick()==PhantomFishing.Drive.LEADS && pine.x==900 && pine.adena.count==previous,"пропустил поворот после драки");
        check(tick()==PhantomFishing.Drive.LEADS && pine.x==110,"не дошёл к прилавку");
        check(tick()==PhantomFishing.Drive.DONE && pine.count(6411)==0 && trip().isEmpty(),"продажа после перезапуска");
        check(tick()==PhantomFishing.Drive.NONE && pine.adena.count==previous+19*50,"неверная выплата");
        PhantomFishingShore.detour=false;
        pine.x=1000;pine.bag.add(new Item(6411,3));
        pine.vars.put("L2HubFishing","SELL;31569;0;0;"+clock+";0;3;0;0");
        PhantomFishing.restored(pine,clock);
        check(tick()==PhantomFishing.Drive.DONE && pine.x==1000 && pine.count(6411)==3 && pine.adena.count==previous+19*50,"нет пути, улов должен остаться в сумке");
        PhantomFishingShore.blind=false;

        // ИИ считает, что идёт, но по одним и тем же местам. На 26-й секунде после лучшей отметки сдаётся.
        pine.vars.put("L2HubFishing","SELL;31569;0;0;"+clock+";0;3;0;0");
        PhantomFishing.restored(pine,clock);
        pine.moving=true;
        for(int i=0;i<14;i++){
            pine.x=i%2==0?1000:940;
            check(tick()==PhantomFishing.Drive.LEADS,"ранний отказ у поворота "+i);
        }
        check(tick()==PhantomFishing.Drive.DONE && pine.count(6411)==3 && pine.adena.count==previous+19*50,"ходит по кругу у прилавка");
        pine.moving=false;

        // Позвали в пати, напал игрок, ключ выключили — удочка не остаётся в руках.
        for(int how=0;how<2;how++){
            pine.vars.remove("L2HubFishingLast");check(PhantomFishing.start(pine,fisher,clock),"again "+how);
            until("FISH");hold(12);check(PhantomFishing.isRod(pine.hand(0)),"fishing "+how);
            if(how==0)check(PhantomFishing.drive(pine,false,clock)==PhantomFishing.Drive.NONE,"called");
            else{PhantomHuntersConfig.HUNTER_FISHING=false;check(tick()==PhantomFishing.Drive.DONE,"off");}
            check(pine.hand(0)==pine.sword&&trip().isEmpty()&&!pine.fishing&&ThreadPool.pole==null,"free "+how);
        }
        // Ключ выключен, а сервер встал с удочкой в руках: оружие всё равно вернётся.
        pine.vars.put("L2HubFishing","FISH;31569;"+pine.sword.id+";"+pine.shield.id+";"+clock+";"+(clock+600000)+";0;0;0");
        pine.bag.equipItem(pine.bag.items.stream().filter(PhantomFishing::isRod).findFirst().get());
        PhantomFishing.restored(pine,clock);
        check(pine.hand(0)==pine.sword&&trip().isEmpty()&&!PhantomFishing.busy(pine),"restored while off");
        // Своего меча больше нет — берёт другое оружие, но не удочку.
        pine.bag.items.remove(pine.sword);pine.bag.doll[0]=null;final Item axe=new Item(201,1);pine.bag.add(axe);
        pine.vars.put("L2HubFishing","FISH;31569;"+pine.sword.id+";0;"+clock+";"+(clock+600000)+";0;0;0");
        pine.bag.equipItem(pine.bag.items.stream().filter(PhantomFishing::isRod).findFirst().get());
        PhantomFishing.restored(pine,clock);check(pine.hand(0)==axe,"another weapon");
    }
}
class Clock { static long now=System.currentTimeMillis(); }
class Busy { static boolean event,olympiad,consta; }
class PhantomEvents { static PhantomEvents getInstance(){return new PhantomEvents();} boolean isBusy(Player p){return Busy.event;} }
class PhantomOlympiad { static PhantomOlympiad getInstance(){return new PhantomOlympiad();} boolean isBusy(Player p){return Busy.olympiad;} }
class PhantomConsta { static boolean due(String n,long now){return Busy.consta;} }
class PhantomPersons { static String person(String n){return n;} }
class PhantomHuntersConfig { static boolean HUNTER_FISHING; static int HUNTER_FISHING_MAX=3,HUNTER_FISHING_MINUTES=40; }
enum PhantomMood { TIRED, GUARDED, FOCUSED }
class PhantomTemplate { final String n; PhantomTemplate(String s){n=s;} String getName(){return n;} boolean isReckless(){return false;} }
class ThreadPool {
    static Runnable pole;
    static void execute(Runnable r){r.run();}
    static ScheduledFuture<?> scheduleAtFixedRate(Runnable r,long a,long b){pole=r;return new Handle(r);}
    record Handle(Runnable r) implements ScheduledFuture<Object> {
        public boolean cancel(boolean b){if(pole==r)pole=null;return true;} public long getDelay(TimeUnit u){return 0;} public int compareTo(Delayed d){return 0;}
        public boolean isCancelled(){return false;} public boolean isDone(){return false;} public Object get(){return null;} public Object get(long l,TimeUnit u){return null;}
    }
}
class Rnd { static int get(int n){return n/2;} static int get(int a,int b){return a;} }
class WorldObject { int x,y,z; Location getLocation(){return new Location(x,y,z);} int getX(){return x;} int getY(){return y;} int getZ(){return z;}
    double calculateDistance2D(WorldObject o){return Math.hypot(x-o.x,y-o.y);} boolean isInsideRadius2D(WorldObject o,int r){return calculateDistance2D(o)<=r;} }
class Location extends WorldObject { Location(int a,int b,int c){x=a;y=b;z=c;} }
class Npc extends WorldObject { int id; boolean dead; WorldObject target; int getId(){return id;} String getName(){return "Npc"+id;} int getLevel(){return 60;} boolean isSpawned(){return true;} int getInstanceId(){return 0;}
    boolean isDead(){return dead;} WorldObject getTarget(){return target;} boolean isInCombat(){return target!=null;} boolean isAggressive(){return false;} }
class Merchant extends Npc { Merchant(int i,int a,int b){id=i;x=a;y=b;} }
class Monster extends Npc { Monster(int i,int a,int b){id=i;x=a;y=b;} }
class SpawnTable { static Npc npc; static SpawnTable getInstance(){return new SpawnTable();} List<Spawn> getSpawns(int id){return id==npc.id?List.of(new Spawn()):List.of();} static class Spawn{Npc getLastSpawn(){return npc;}} }
class World { static Map<Integer,Player> all=new HashMap<>(); static List<WorldObject> objects=new ArrayList<>(); static Player getPlayer(int id){return all.get(id);}
    static <T> List<T> getVisibleObjectsInRange(WorldObject o,Class<T> c,int r){return new ArrayList<>(objects).stream().filter(x->x!=o&&c.isInstance(x)&&x.calculateDistance2D(o)<=r).map(c::cast).toList();} }
interface ItemType {} enum WeaponType implements ItemType { FISHINGROD, SWORD } enum EtcItemType implements ItemType { LURE, NONE }
class Grade { final int l; Grade(int n){l=n;} int getLevel(){return l;} }
class Template { final Item i; Template(Item x){i=x;} Object getItemType(){return i.type;} Grade getCrystalType(){return new Grade(i.tid>=6529&&i.tid<6535?i.tid-6529:0);} long getReferencePrice(){return 100;} String getName(){return "item"+i.tid;} }
class ItemData { static ItemData getInstance(){return new ItemData();} Template getTemplate(int id){return new Template(new Item(id,1));} }
class Item { static int next=100; final int id=next++,tid; long count; ItemType type; boolean worn; Item(int t,long c){tid=t;count=c;type=t>=6529&&t<6535?WeaponType.FISHINGROD:t<300?WeaponType.SWORD:(t==6520||t==6523||t==6526||t==8506||t==8509||t==8512)?EtcItemType.LURE:EtcItemType.NONE;}
    int getObjectId(){return id;} int getId(){return tid;} long getCount(){return count;} boolean isWeapon(){return type instanceof WeaponType;} boolean isArmor(){return tid==300;} boolean isEquipped(){return worn;} ItemType getItemType(){return type;}
    boolean isSellable(){return true;} boolean isNightLure(){return tid>=8505;} Template getTemplate(){return new Template(this);} Object getEtcItem(){return null;} void updateDatabase(boolean f){} }
class Inventory { static final int PAPERDOLL_RHAND=0,PAPERDOLL_LHAND=1,ADENA_ID=57; final List<Item> items=new ArrayList<>(); final Item[] doll=new Item[2]; Item adena;
    void add(Item i){for(Item o:items)if(o.tid==i.tid&&!o.isWeapon()){o.count+=i.count;return;}items.add(i);}
    List<Item> getItems(){return new ArrayList<>(items);} Item getPaperdollItem(int s){return doll[s];} Item getItemByObjectId(int id){return items.stream().filter(i->i.id==id).findFirst().orElse(null);}
    Item getItemByItemId(int id){return items.stream().filter(i->i.tid==id).findFirst().orElse(null);} long getInventoryItemCount(int id,int e){return items.stream().filter(i->i.tid==id).mapToLong(i->i.count).sum();}
    void set(int s,Item i){if(doll[s]!=null)doll[s].worn=false;doll[s]=i;if(i!=null)i.worn=true;}
    // Как Mobius: удочка — две руки, наживка к ней — в левую; сняли удочку — наживка уходит в сумку.
    void equipItem(Item i){if(i.type==WeaponType.FISHINGROD){set(1,null);set(0,i);}else if(i.isWeapon()){if(doll[0]!=null&&doll[0].type==WeaponType.FISHINGROD)set(1,null);set(0,i);}
        else if(i.type==EtcItemType.LURE){if(doll[0]!=null&&doll[0].type==WeaponType.FISHINGROD)set(1,i);}else{if(doll[0]!=null&&doll[0].type==WeaponType.FISHINGROD)set(0,null);set(1,i);}}
    void unEquipItemInSlot(int s){set(s,null);} boolean validateCapacity(int n){return true;} boolean validateWeightByItemId(int id,long c){return true;} Item getAdenaInstance(){return adena;} }
class Vars { final Player p; Vars(Player x){p=x;} long getLong(String k,long d){return p.vars.containsKey(k)?(Long)p.vars.get(k):d;} String getString(String k,String d){return p.vars.getOrDefault(k,d).toString();} void set(String k,Object v){p.vars.put(k,v);} void remove(String k){p.vars.remove(k);} }
class AI { final Player p; AI(Player x){p=x;} void setIntentionMoveTo(WorldObject o){p.x=o.x;p.y=o.y;} }
class Player extends WorldObject { int getOlympiadGameId(){return -1;} final int id; final String name; final Map<String,Object> vars=new HashMap<>(); final Inventory bag=new Inventory(); final Item adena=new Item(57,0); Item sword,shield; final Map<Integer,Skill> skills=new HashMap<>(); final List<Integer> used=new ArrayList<>();
    boolean party,fishing,live,sitting,moving; Fishing fishCombat;
    Player(int i,String n){id=i;name=n;bag.adena=adena;} int getObjectId(){return id;} String getName(){return name;} int getLevel(){return 60;} Vars getVariables(){return new Vars(this);} Inventory getInventory(){return bag;} Item hand(int s){return bag.doll[s];} long count(int t){return bag.getInventoryItemCount(t,-1);}
    boolean isInParty(){return party;} boolean isDead(){return false;} boolean isInCombat(){return false;} boolean isInStoreMode(){return false;} boolean isMounted(){return false;} int getInstanceId(){return 0;} boolean isCursedWeaponEquipped(){return false;} boolean isSitting(){return sitting;} void standUp(){}
    int getSkillLevel(int s){return skills.containsKey(s)?skills.get(s).level:0;} void addSkill(Skill s,boolean b){skills.put(s.id,s);} Map<Integer,Skill> getSkills(){return skills;} boolean isFishing(){return fishing;} Fishing getFishCombat(){return fishCombat;} void endFishing(boolean w){fishing=false;fishCombat=null;} boolean isMoving(){return moving;} void setRunning(){} AI getAI(){return new AI(this);} void stopMove(Object o){} void setTarget(Object o){}
    void teleToLocation(WorldObject l,boolean b){x=l.x;y=l.y;} void setHeading(int h){} void broadcastPacket(Object o){} void broadcastUserInfo(){} boolean isCastingNow(){return false;} Item getActiveWeaponInstance(){return bag.doll[0];} }
class Skill { final int id,level; Skill(int i,int l){id=i;level=l;} }
class SkillData { static SkillData getInstance(){return new SkillData();} Skill getSkill(int i,int l){return new Skill(i,l);} }
class Price { int getId(){return 57;} }
class SkillLearn { final int id,lvl; SkillLearn(int i,int l){id=i;lvl=l;} int getSkillId(){return id;} int getSkillLevel(){return lvl;} int getLevelUpSp(){return 0;} List<Price> getRequiredItems(){return List.of(new Price());} }
class SkillTreeData { static SkillTreeData getInstance(){return new SkillTreeData();} List<SkillLearn> getAvailableFishingSkills(Player p){final List<SkillLearn> r=new ArrayList<>();for(int id:new int[]{1312,1313,1314,1315,1368}){final int n=p.getSkillLevel(id)+1;if(n<=(id==1312?1:27))r.add(new SkillLearn(id,n));}return r;} }
class Fishing { public int _mode,_deceptiveMode; Fishing(int m){_mode=m;} void doDie(boolean w){Check.pine.endFishing(w);} }
class FishingZone extends ZoneType {} class WaterZone extends ZoneType { int getWaterZ(){return -50;} } class ZoneType {}
class ZoneManager { static ZoneManager getInstance(){return new ZoneManager();} List<ZoneType> getZones(int x,int y){return x>=1200?List.of(new FishingZone(),new WaterZone()):List.of();} Object getZone(int x,int y,int z,Class<?> c){return x>=1200?this:null;} }
class GeoEngine { static GeoEngine getInstance(){return new GeoEngine();} int getHeight(int x,int y,int z){return 0;} Location getValidLocation(WorldObject from,WorldObject to){return new Location(to.x,to.y,to.z);} }
class PhantomHobbies {
 static void control(long now){} static boolean start(Player p,long now){return false;} static boolean busy(Player p){return false;}
 static PhantomFishing.Drive drive(Player p,boolean free,long now){throw new AssertionError();}
 static boolean keeps(Item i){return false;} static String state(Player p){return null;} static boolean activity(StringBuilder b,Player p){return false;}
}
class PhantomFishingShore { static boolean blind,detour;
    static List<Location> outward(int x,int y,int z,Shore s,boolean atShop){return atShop?s.way():way(x,y,z,s.at());}
    static List<Location> home(int x,int y,int z,Location k,int reach){
        return detour?List.of(new Location(1600,0,0),new Location(900,0,0),new Location(110,0,0)):way(x,y,z,k);
    }
    static List<Location> back(List<Location> w,Location k){final List<Location> l=new ArrayList<>(w.reversed());l.add(k);return l;} static final int NO_WATER=Integer.MIN_VALUE; interface Water{int surface(int x,int y);boolean wet(int x,int y,int z);} record Shore(Location at,int turn,List<Location> way,int length){}
    static List<Shore> scan(Water w,int x,int y,int z){final Location at=new Location(1000,0,0);return List.of(new Shore(at,0,List.of(new Location(1500,0,0),new Location(850,0,0),at),2300));} static List<Location> way(int x,int y,int z,Location to){return blind?null:List.of(to);} static int turn(Water w,int x,int y,int z){return w.surface(x+220,y)==NO_WATER?-1:0;} static int headingOf(int t){return 0;} }
class StopMove { StopMove(Object o){} }
interface IItemHandler { boolean onItemUse(Player p,Item i,boolean f); } class ItemHandler { static ItemHandler getInstance(){return new ItemHandler();} IItemHandler getHandler(Object o){return null;} }
class AutoPlayTaskManager { static AutoPlayTaskManager getInstance(){return new AutoPlayTaskManager();} void stopAutoPlay(Player p){} } class AutoUseTaskManager { static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();} void startAutoUseTask(Player p){} void stopAutoUseTask(Player p){} }
class GameTimeTaskManager { static GameTimeTaskManager getInstance(){return new GameTimeTaskManager();} int getGameTime(){return 720;} boolean isNight(){return false;} }
class FakePlayerBrain { static StringBuilder field(StringBuilder s,String k,String v){return s.append(k).append(v);} }
enum ItemProcessType { FEE }
class Till { static long paid; static boolean pay(Player p,long n){if(p.adena.count<n)return false;p.adena.count-=n;paid+=n;return true;} }
class HunterShopPrices { static long buyPrice(int id){return 30;} }
class PhantomTownLedger { static Item buy(Player p,Npc n,int id,long c,long cost){if(!Till.pay(p,cost))return null;final Item i=new Item(id,c);p.bag.add(i);return i;} static boolean sellAll(Player p,List<Item> l,long[] c,long price){p.bag.items.removeAll(l);p.adena.count+=price;return true;} }
class PhantomTownRetail { record Stall(Merchant npc,List<Integer> lists){ long unit(int id){return id==6529?2000:id==6530?6000:id==6531?40000:id==6532?200000:id==6533||id==6534?0:120;} Item deal(Player p,int id,long price,long count,long budget){return price*count>budget?null:PhantomTownLedger.buy(p,npc,id,count,price*count);} } }
class PhantomCompat { static long skillAdena(SkillLearn l){return l.lvl*100L;} static boolean reduceAdena(Player p,Object t,long n,Object r,boolean b){return Till.pay(p,n);} static int expertiseLevel(Player p){return 2;} static void refreshExpertisePenalty(Player p){} static void store(Player p){}
    static boolean useMagic(Player p,Skill s,boolean a,boolean b){p.used.add(s.id);if(s.id==1312&&p.bag.doll[1]!=null&&p.bag.doll[1].type==EtcItemType.LURE){p.bag.doll[1].count--;p.fishing=true;}return true;} }
class PhantomHunterOutfit { static WorldObject victimOf(Monster m){return m.getTarget();} static long freeAdena(Player p){return p.adena.count;} static int room=99;static boolean bagFull(Player p){return false;}static boolean bagFull(Player p,int more){return more>room;} static void syncShots(Player p){} static void setupCompanionCombat(Player p){} }
class PhantomHunterManager { static PhantomMood mood=PhantomMood.FOCUSED; static PhantomHunterManager getInstance(){return new PhantomHunterManager();} PhantomMood mood(Player p){return mood;} static boolean payTrip(Player p,Location to){return true;} }
class PhantomCompanionManager { static Object enemy; static void fight(Player p,Object e){enemy=e;} }
class PhantomRegulars { static boolean knows(Player a,Player b){return false;} } class PhantomRelations { static PhantomRelations getInstance(){return new PhantomRelations();} boolean isEnemy(Player a,Player b){return false;} }
class PhantomNear { static PhantomNear getInstance(){return new PhantomNear();} boolean isLive(Player p){return p.live;} } class PhantomQuiet { static PhantomQuiet getInstance(){return new PhantomQuiet();} boolean allowed(Player p,String k,long n){return true;} }
class PhantomChat { static List<String> said=new ArrayList<>(); static PhantomChat getInstance(){return new PhantomChat();} void hunterEvent(Player a,Player b,String k,String w,String l,long c){said.add(k);} }
"""


if __name__ == "__main__":
    unittest.main()
