# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Время мира (docs/PHANTOMS.md, §4.187). Настоящий код модуля: часы, уговор, доход за простой; сервер, база и компьютерные часы — заглушки."""
import json
from pathlib import Path
import tempfile
import unittest

from l2hub import worldtalk

try:
    from .test_hunter_market_chat import run_java, source
    from .test_level_pact import CHECK as PACT, body
except ImportError:
    from test_hunter_market_chat import run_java, source
    from test_level_pact import CHECK as PACT, body

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
STUBS = PACT[PACT.index("class Player {"):]


def clock():
    return body(source("WorldClock")).replace("final class PhantomWorldClock", "class PhantomWorldClock")


def time():
    src = body(source("WorldTime")).replace("public final class", "class").replace("System.currentTimeMillis()", "Time.now").replace("final Date date", "final java.sql.Date date")
    src = src.replace("private PhantomWorldTime()", "PhantomWorldTime()").replace("private static class SingletonHolder", "static class SingletonHolder").replace("protected static final PhantomWorldTime INSTANCE", "static PhantomWorldTime INSTANCE")
    # В одном файле нет пакетов: вложенные имена модели — полностью.
    for name in ("Clock", "Start"):
        src = src.replace(f"\t{name} ", f"\t PhantomWorldClock.{name} ").replace(f" {name} ", f" PhantomWorldClock.{name} ").replace(f"({name} ", f"(PhantomWorldClock.{name} ").replace(f"new {name}(", f"new PhantomWorldClock.{name}(")
    return src.replace("= Clock.decode", "= PhantomWorldClock.Clock.decode")


def pact():
    src = body(source("Pact")).replace("public final class", "class").replace("\tprivate PhantomPact()", "\tPhantomPact()")
    src = src.replace("Map<String, Pact>", "Map<String, PhantomPactModel.Pact>").replace("final Pact ", "final PhantomPactModel.Pact ")
    src = src.replace("new Pact(", "new PhantomPactModel.Pact(").replace(", Pact pact)", ", PhantomPactModel.Pact pact)")
    src = src.replace("final Mode mode", "final PhantomPactModel.Mode mode").replace("Mode.of(", "PhantomPactModel.Mode.of(")
    return src + body(source("PactModel")).replace("final class PhantomPactModel", "class PhantomPactModel")


def offline():
    return body(source("OfflineWorld")).replace("public final class", "class").replace("void start(Start ", "void start(PhantomWorldClock.Start ")


class WorldTimeTest(unittest.TestCase):
    def test_real_calendar_stays_real(self):
        """Встреча в пятницу, вечера и отлучки от темпа и паузы не зависят, а поколения — зависят."""
        for name in ("Promises", "PromiseModel", "DayCycle", "Absence", "Welcome"):
            self.assertNotIn("PhantomWorldTime", source(name), name)
        life = source("Lifecycle")
        self.assertEqual(life.count("PhantomDayCycle.day(PhantomWorldTime.now())"), 4)
        self.assertEqual(life.count("PhantomDayCycle.day(PhantomWorldTime.at(now))"), 1)
        self.assertNotIn("PhantomDayCycle.day(now)", life)

    def test_wiring(self):
        manager = source("Manager")
        order = [manager.index(x + ".getInstance().onEnter(phantom)") for x in ("PhantomWorldTime", "PhantomPact", "PhantomOfflineWorld")]
        self.assertEqual(order, sorted(order))
        self.assertIn("PhantomOfflineWorld.getInstance().start(start);", manager)
        # Часы идут и без фантомов.
        self.assertLess(manager.index("PhantomWorldTime.getInstance().start()"), manager.index("if (!PhantomsConfig.PHANTOMS_ENABLED)"))
        self.assertIn("hunter.lastStore = PhantomOfflineWorld.getInstance().unsaved(player) ? 0 : now", source("HunterManager"))
        # Полоса опыта при темпе, паузе и уговоре врёт: спот, обучение и журнал мозгов считают по одной мерке.
        self.assertIn("expGainPercent(player, choice)", source("Learning"))
        self.assertIn("final double exp = expGainPercent(player, last);", source("HunterStrategy"))
        self.assertNotIn("spotExp = player.getExp()", source("HunterManager"))
        # Целиком глобальные переменные Mobius пишет без транзакции: частым отметкам туда нельзя.
        for name in ("WorldTime", "OfflineWorld", "Pact"):
            self.assertNotIn(".storeMe()", source(name), name)
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterWorldTempo = 100\n", ini)
        self.assertIn("\nHunterWorldPause = False\n", ini)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        pause, = [s for s in modes["switches"] if s["id"] == "worldpause"]
        self.assertFalse(pause["bulk"])
        page, = [p for p in modes["pages"] if p["id"] == "people"]
        keys = {k[0]: k[4] for sub in page["subs"] for k in sub.get("keys", []) if len(k) > 4}
        self.assertEqual(set(keys), {"HunterWorldTempo", "HunterOfflineWorldShare", "HunterOfflineWorldMaxDays", "HunterWorldAgeDays", "HunterFarLifeLogMinutes"})
        # Поле, «Создатель» и сохранение держат одни границы; о том, чего не вернуть, сказано рядом.
        creator = (ROOT / "launcher/l2hub/ui/world.js").read_text(encoding="utf8")
        self.assertIn("не больше дней за раз', 'int', [1, 60], '']", creator)
        for key, field in keys.items():
            rule = modes["validation"]["PhantomHunters.ini"][key]
            self.assertEqual((rule["min"], rule["max"]), (field["min"], field["max"]), key)
        for words in ("Отменить нельзя", "один раз и только вверх", "бэкап базы"):
            self.assertIn(words, keys["HunterWorldAgeDays"]["hint"])

    def test_time(self):
        run_java(self, CHECK + clock() + time() + pact() + offline() + STUBS.replace("class PhantomGlobals {static void save(String... names){}}", GLOBALS)
                 .replace("class PhantomWorldTime {", "class PhantomWorldTimeStub {").replace("class PhantomHuntersConfig {", "class PhantomHuntersConfig {" + KEYS))

    def test_choice_measure(self):
        """Итог решения: взятые уровни — каждый по своей полосе, придержанное темпом — туда же."""
        text = source("HunterStrategy")
        start = text.index("\tstatic double expGainPercent(Player player, Choice choice)")
        run_java(self, MEASURE.replace("@CODE@", text[start:text.index("\t/**\n\t * @param since", start)]))

    def test_globals(self):
        run_java(self, SQL + body(source("Globals")).replace("final class PhantomGlobals", "class PhantomGlobals"))

    def test_talk(self):
        with tempfile.TemporaryDirectory() as tmp:
            talk = worldtalk.WorldTalk(Path(tmp), {})
            self.assertEqual(talk.age(), "")
            (Path(tmp) / "L2HubHunters.json").write_text(json.dumps({"world": {"day": 43, "tempo": 100}, "hunters": []}), encoding="utf-8")
            self.assertIn("Сервер открыт 43-й день.", worldtalk.WorldTalk(Path(tmp), {}).text("Pine"))


KEYS = "static int HUNTER_WORLD_TEMPO=100,HUNTER_OFFLINE_WORLD_MAX_DAYS=14,HUNTER_OFFLINE_WORLD_SHARE=10;static boolean HUNTER_WORLD_PAUSE,HUNTER_OFFLINE_WORLD=true;"

GLOBALS = """class PhantomGlobals {
    static Map<String,Object> base=new HashMap<>();
    static boolean save(String... names){for(String n:names){final Object v=GlobalVariablesManager.vars.get(n);if(v==null)base.remove(n);else base.put(n,String.valueOf(v));}return true;}
}"""

CHECK = r"""
import java.sql.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
class Check {
    static final long HOUR=3600000L,DAY=24*HOUR;
    static PhantomWorldTime time;static PhantomOfflineWorld world;
    static Player pine,rain;

    static long exp(Player p,long amount){final long was=p.exp;p.getStat().addExp(amount);return p.exp-was;}
    static void later(long ms){Time.now+=ms;}
    /** Пять минут прошло — отметка. */
    static void run(long ms){for(long t=0;t<ms;t+=300000){later(300000);ThreadPool.tick();}}
    /** Новый процесс: в памяти только то, что легло в базу. Штатная остановка перед этим кладёт в базу всё. */
    static long boot(boolean clean){
        if(clean)PhantomGlobals.save(GlobalVariablesManager.vars.keySet().toArray(new String[0]));
        GlobalVariablesManager.vars=new ConcurrentHashMap<>(PhantomGlobals.base);
        ThreadPool.jobs.clear();
        time=new PhantomWorldTime();PhantomWorldTime.SingletonHolder.INSTANCE=time;
        world=new PhantomOfflineWorld();
        final var start=time.start();world.start(start);
        return start.paid();
    }
    /** @return сколько часов простоя пешка получила при входе: из опыта — 1000 в час */
    static long enter(Player p){
        p.listeners.clear();time.onEnter(p);PhantomPact.getInstance().onEnter(p);
        final long adena=p.adena;world.onEnter(p);return p.adena-adena;
    }

    /** Сервер убивают сразу после выплаты: второй раз она не приходит, чего бы база ни успела записать. */
    static void killed(){
        final Player fir=new Player(20,"Fir",true,10_500);World.put(fir);
        for(int moment=0;moment<3;moment++){
            fir.adena=0;fir.exp=10_500;fresh(fir,0);fir.saveNow();
            later(DAY);boot(false);
            if(moment==0){
                // Отметку записать не вышло — сейчас не платим, но и не забываем.
                Db.broken=true;assert enter(fir)==0&&fir.exp==10_500&&!world.unsaved(fir);Db.broken=false;
                Db.lost=true;assert enter(fir)==0&&fir.exp==10_500&&!world.unsaved(fir);Db.lost=false;
                // Минутой позже Mobius запишет переменные сам: ложной отметки среди них быть не должно.
                fir.saveNow();
            }else assert enter(fir)>0&&fir.exp>10_500&&world.unsaved(fir)&&!world.unsaved(fir);
            // Опыт и вещи в базе (2) или ещё нет (1), переменные — только то, что записано сразу.
            fir.vars.clear();fir.vars.putAll(fir.kept);if(moment<2){fir.exp=10_500;fir.adena=0;}
            boot(false);
            final long exp=fir.exp,more=enter(fir);
            assert moment==0?more>0&&fir.exp>exp:more==0&&fir.exp==exp:moment+": "+more;
        }
        // Общий счёт пропал вместе с базой: отметка охотника больше него. Доход идёт дальше, а не ждёт, пока счёт догонит.
        fresh(fir,-50_000);assert enter(fir)==0;
        later(DAY);boot(false);assert enter(fir)>0;
        // Новорождённый старожил первые полминуты «секретный»: отметка ему всё равно ставится, и следующий простой он получает.
        final Player yew=new Player(21,"Yew",true,10_500);World.put(yew);PhantomManager.quiet.add(yew);
        assert enter(yew)==0;PhantomManager.quiet.clear();
        later(DAY);boot(false);assert enter(yew)>0;
    }

    static void model(){
        final var c=new PhantomWorldClock.Clock(1000*DAY,1000*DAY,100,990*DAY);
        assert c.equals(PhantomWorldClock.Clock.decode(c.encode()));
        for(String bad:new String[]{null,"","1:2:3","x:1:100:0","1:1:-5:0","0:1:100:0","1:2:3:4:5"})assert PhantomWorldClock.Clock.decode(bad)==null:bad;
        // Темп и пауза.
        assert PhantomWorldClock.at(c,1001*DAY)==1001*DAY;
        final var half=PhantomWorldClock.move(c,1000*DAY,50);assert PhantomWorldClock.at(half,1002*DAY)==1001*DAY;
        final var still=PhantomWorldClock.move(half,1002*DAY,0);assert PhantomWorldClock.at(still,1100*DAY)==1001*DAY;
        // Часы компьютера назад — мир не молодеет, и дальше идёт с этого места.
        assert PhantomWorldClock.at(c,900*DAY)==1000*DAY;
        final var back=PhantomWorldClock.move(c,900*DAY,100);assert PhantomWorldClock.at(back,901*DAY)==1001*DAY;
        // Простой: перезапуск, день, больше предела, мир ждёт.
        var s=PhantomWorldClock.start(c,1000*DAY+HOUR/2,100,true,14);assert s.paid()==0&&s.down()==0&&s.clock().world()==1000*DAY+HOUR/2;
        s=PhantomWorldClock.start(c,1001*DAY,100,true,14);assert s.paid()==1440&&s.down()==1440&&s.clock().world()==1001*DAY;
        s=PhantomWorldClock.start(c,1060*DAY,100,true,14);assert s.paid()==14*1440&&s.down()==60*1440&&s.clock().world()==1014*DAY;
        s=PhantomWorldClock.start(c,1060*DAY,100,false,14);assert s.paid()==0&&s.down()==60*1440&&s.clock().world()==1000*DAY;
        s=PhantomWorldClock.start(PhantomWorldClock.move(c,1000*DAY,200),1001*DAY,100,true,14);assert s.paid()==2880&&s.clock().world()==1002*DAY&&s.clock().tempo()==100;
        // Пауза стояла при выключении или её поставили до запуска: мир ждал.
        s=PhantomWorldClock.start(still,1100*DAY,100,true,14);assert s.paid()==0&&s.clock().world()==1001*DAY&&s.clock().tempo()==100;
        s=PhantomWorldClock.start(c,1001*DAY,0,true,14);assert s.paid()==0&&s.clock().world()==1000*DAY;
        assert PhantomWorldClock.scale(1,10)==1&&PhantomWorldClock.scale(1000,250)==2500&&PhantomWorldClock.scale(500,0)==0&&PhantomWorldClock.scale(7,100)==7;
        assert PhantomWorldClock.scale(0,300)==0;
        assert PhantomWorldClock.scale(Long.MAX_VALUE/4,100)==Long.MAX_VALUE/4&&PhantomWorldClock.scale(20_000_000_000L,300)==60_000_000_000L;
    }

    /** Пешке положено только это: остальной простой она уже получила. */
    static void fresh(Player p,long minutes){p.vars.put("L2HubWorldDownPaid",GlobalVariablesManager.getInstance().getLong("L2HubWorldDownMinutes",0)-minutes);}
    static String day(){final var sb=new StringBuilder();time.json(sb);return sb.toString();}

    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        model();
        Time.now=2000*DAY;Db.born=new java.sql.Date(1958*DAY);
        pine=new Player(1,"Pine",true,10_500);rain=new Player(7,"Rain",false,10_000);World.put(pine);World.put(rain);

        // Мир постарше часов: первый день — по самой старой пешке. Доход за прошлое не положен.
        // Прежняя отметка стоит с тех времён, когда мир без сервера не жил: месяцы игры — не простой.
        PhantomGlobals.base.put("L2HubWorldAlive",String.valueOf(1990*DAY));
        assert boot(false)==0&&day().equals("\"world\":{\"day\":43,\"tempo\":100},"):day();
        assert enter(pine)==0;

        // Сутки простоя — один расчёт, сколько ни перезапускай: штатно и убитым процессом сразу после старта.
        run(3*HOUR);later(DAY);
        assert boot(false)>=1440&&enter(pine)>0;
        final long got=pine.adena,was=pine.exp;
        assert boot(false)==0&&enter(pine)==0;
        assert boot(true)==0&&enter(pine)==0&&pine.adena==got&&pine.exp==was;
        // Другая пешка вошла только после второго перезапуска: свои сутки она получает, и один раз.
        final Player oak=new Player(2,"Oak",true,10_500);World.put(oak);oak.vars.put("L2HubWorldDownPaid",0L);
        assert enter(oak)>0&&enter(oak)==0;

        killed();enter(pine);
        spells();enter(pine);

        // Процесс убит после десяти часов работы: это не простой.
        run(10*HOUR);
        assert boot(false)==0&&enter(pine)==0;

        // Мир не живёт без сервера: время простоя не идёт и доход не копится, а включили ключ снова — прошлое не всплывает.
        PhantomHuntersConfig.HUNTER_OFFLINE_WORLD=false;
        final String today=day();later(9*DAY);
        assert boot(true)==0&&day().equals(today):day()+today;
        run(HOUR);PhantomHuntersConfig.HUNTER_OFFLINE_WORLD=true;
        assert boot(true)==0&&enter(pine)==0;

        // Темп: опыт вдвое меньше и больше; в пати с живым — обычный; опыт простоя темпом второй раз не режется.
        PhantomHuntersConfig.HUNTER_WORLD_TEMPO=50;time.control();
        assert exp(pine,1000)==500;
        PhantomHuntersConfig.HUNTER_WORLD_TEMPO=300;time.control();
        assert exp(pine,1000)==3000&&day().contains("\"tempo\":300");
        party(pine,rain);assert exp(pine,1000)==1000;apart();
        party(pine,oak);assert exp(pine,1000)==3000;apart();
        // День при темпе 300 % — ровно то же, что три дня при обычном.
        final Player ash=new Player(3,"Ash",true,10_500),elm=new Player(4,"Elm",true,10_500);
        later(DAY);assert boot(true)==3*1440;fresh(ash,3*1440);enter(ash);
        PhantomHuntersConfig.HUNTER_WORLD_TEMPO=100;time.control();
        later(3*DAY);assert boot(true)==3*1440;fresh(elm,3*1440);enter(elm);enter(pine);
        assert ash.exp>10_500&&ash.exp==elm.exp&&ash.adena==elm.adena:ash.exp+" "+elm.exp;

        // Уговор вместе с темпом: сначала темп, потом условие; предел отрыва темп не обходит.
        PhantomHuntersConfig.HUNTER_LEVEL_PACTS=true;
        time.forget(pine.id);pine.exp=10_500;enter(pine);final PhantomPact pact=PhantomPact.getInstance();
        assert pact.make(pine,rain,"slow")==PhantomPact.Answer.MADE;
        // Кто из двух слушателей первый, сервер не обещает.
        for(int order=0;order<2;order++){
            PhantomHuntersConfig.HUNTER_WORLD_TEMPO=50;time.control();assert exp(pine,800)==100;
            PhantomHuntersConfig.HUNTER_WORLD_TEMPO=300;time.control();assert exp(pine,800)==600;
            Collections.reverse(pine.listeners);
        }
        assert pact.make(pine,rain,"gap")==PhantomPact.Answer.MADE;
        exp(pine,1_000_000);assert pine.exp==12_999:pine.exp;
        party(pine,rain);assert exp(pine,500)==500;apart();
        pact.cancel("Pine",rain);

        // Пауза: опыт стоит, потерянное на смерти отыгрывается, с живым друг растёт как обычно, день мира не меняется.
        PhantomHuntersConfig.HUNTER_WORLD_TEMPO=100;PhantomHuntersConfig.HUNTER_WORLD_PAUSE=true;time.control();
        final String stopped=day();assert stopped.contains("\"tempo\":0");
        assert exp(pine,700)==0&&PhantomWorldTime.stands(pine);
        pine.exp-=300;assert exp(pine,200)==200&&exp(pine,200)==100&&exp(pine,200)==0;
        party(pine,rain);assert exp(pine,700)==700&&!PhantomWorldTime.stands(pine);apart();
        assert exp(pine,700)==0;
        run(30*HOUR);later(5*DAY);
        assert boot(true)==0&&enter(pine)==0&&exp(pine,50)==0&&day().equals(stopped):day()+stopped;
        // Паузу сняли в лаунчере, пока сервер стоял: дни под паузой не всплывают.
        later(5*DAY);PhantomHuntersConfig.HUNTER_WORLD_PAUSE=false;
        assert boot(true)==0&&enter(pine)==0&&exp(pine,700)==700&&day().equals(stopped.replace(":0}",":100}"));

        // Смерть раньше первого моба: отметку на входе берут с опыта до смерти.
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=true;time.control();
        pine.before=pine.exp;pine.exp-=300;enter(pine);
        // Вошёл с потерей, погиб ещё раз: вернуть можно обе.
        pine.before=pine.exp;pine.exp-=300;
        assert exp(pine,500)==500&&exp(pine,200)==100&&exp(pine,200)==0;
        // Пауза и уговор: дорос рядом с другом, погиб врозь — отыграл.
        final Player fig=new Player(22,"Fig",true,10_500);World.put(fig);enter(fig);
        assert pact.make(fig,rain,"slow")==PhantomPact.Answer.MADE;
        party(fig,rain);assert exp(fig,700)==700;apart();
        fig.exp-=300;assert exp(fig,300)==300&&exp(fig,300)==0;
        pact.cancel("Fig",rain);
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=false;time.control();

        deaths();
        ceiling();
        foes();

        // Возраст мира и сброс.
        time.aged(100);assert day().contains("\"day\":101,"):day();time.aged(3);assert day().contains("\"day\":101,");
        boot(false);assert day().contains("\"day\":101,");
        time.reborn();assert day().contains("\"day\":1,");boot(false);assert day().contains("\"day\":1,");
    }
    /** Компьютер спал или на нём перевели часы: мир проживает это по правилам простоя, дохода нет. */
    static void spells(){
        final Object down=GlobalVariablesManager.vars.get("L2HubWorldDownMinutes");
        long was=PhantomWorldTime.now();
        later(2200*DAY);assert PhantomWorldTime.now()-was==14*DAY;
        ThreadPool.tick();assert PhantomWorldTime.now()-was==14*DAY;
        run(HOUR);assert PhantomWorldTime.now()-was==14*DAY+HOUR;
        PhantomHuntersConfig.HUNTER_OFFLINE_WORLD=false;was=PhantomWorldTime.now();
        later(5*DAY);ThreadPool.tick();assert PhantomWorldTime.now()==was;
        PhantomHuntersConfig.HUNTER_OFFLINE_WORLD=true;
        assert down.equals(GlobalVariablesManager.vars.get("L2HubWorldDownMinutes"));
        // Сжатое время самопроверки поколений: завтра — следующий день.
        assert PhantomWorldTime.at(Time.now+DAY)==PhantomWorldTime.now()+DAY;

        // Неделю играли на прежней версии: она двигала только свою отметку. Простоя — час, а не неделя.
        was=PhantomWorldTime.now();later(7*DAY);
        PhantomGlobals.base.put("L2HubWorldAlive",String.valueOf(Time.now));later(HOUR);
        final long paid=boot(false);assert paid==60:paid;
        assert PhantomWorldTime.now()-was==7*DAY+HOUR;
    }

    /** Смерть снимает опыт мимо темпа. Значит, и возвращается он мимо темпа. */
    static void deaths(){
        final Player oak=new Player(30,"Ivy",true,50_000);World.put(oak);enter(oak);
        for(int tempo:new int[]{50,300,10}){
            PhantomHuntersConfig.HUNTER_WORLD_TEMPO=tempo;time.control();
            // Воскресили с возвратом 70 %, остальное добрал боем; дальше — обычный темп мира.
            final long top=oak.exp;long natural=PhantomWorldTime.natural(oak);
            oak.before=top;oak.exp-=400;assert exp(oak,280)==280:tempo;oak.before=0;
            assert exp(oak,120)==120&&oak.exp==top;
            assert exp(oak,1000)==10*tempo:tempo;
            // Спот и решение судят по тому, что принёс бой: 280+120+1000 минус потеря, какой бы темп ни стоял.
            assert PhantomWorldTime.natural(oak)-natural==1000:tempo;
            natural=PhantomWorldTime.natural(oak);
            party(oak,rain);exp(oak,500);apart();assert PhantomWorldTime.natural(oak)-natural==500;
        }
        // Сабкласс начинает с нуля: чужая вершина не даёт ему расти мимо темпа.
        PhantomHuntersConfig.HUNTER_WORLD_TEMPO=50;time.control();
        oak.body=1;oak.exp=100;assert exp(oak,1000)==500;
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=true;time.control();
        final long natural=PhantomWorldTime.natural(oak);
        assert exp(oak,1000)==0&&PhantomWorldTime.natural(oak)-natural==1000;
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=false;PhantomHuntersConfig.HUNTER_WORLD_TEMPO=100;time.control();
        // Уговор придерживает так же.
        final long before=PhantomWorldTime.natural(oak);
        assert PhantomPact.getInstance().make(oak,rain,"pause")==PhantomPact.Answer.MADE&&exp(oak,900)==0&&PhantomWorldTime.natural(oak)-before==900;
        PhantomPact.getInstance().cancel("Ivy",rain);
    }
    /** Опыт, которого и без темпа не было бы, придержанным не считается: иначе охотник на потолке видел бы убыток с каждого моба. Карму бой снимает и на паузе. */
    static void ceiling(){
        final Player yak=new Player(31,"Yak",true,50_000);World.put(yak);enter(yak);
        for(int tempo:new int[]{0,50,300}){
            PhantomHuntersConfig.HUNTER_WORLD_PAUSE=tempo==0;PhantomHuntersConfig.HUNTER_WORLD_TEMPO=Math.max(10,tempo);time.control();
            PhantomLifecycle.capped.add("Yak");final var cap=new FunctionEventListener(yak,EventType.ON_PLAYABLE_EXP_CHANGED,e->new TerminateReturn(true,true,true),yak);yak.listeners.add(cap);
            long natural=PhantomWorldTime.natural(yak);final long was=yak.exp;exp(yak,3000);
            assert yak.exp==was&&PhantomWorldTime.natural(yak)==natural:tempo;
            PhantomLifecycle.capped.clear();yak.listeners.remove(cap);
            yak.exp=85_999;time.forget(yak.id);natural=PhantomWorldTime.natural(yak);exp(yak,3000);
            assert yak.exp==85_999&&PhantomWorldTime.natural(yak)==natural:tempo;
            yak.exp=50_000;time.forget(yak.id);
        }
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=true;time.control();
        yak.karma=200;exp(yak,1000);assert yak.karma==100&&yak.exp==50_000;
        yak.zone=true;exp(yak,1000);assert yak.karma==100;yak.zone=false;
        // Две смерти до паузы: вернуть можно обе, и перезаход между ними ничего не стирает.
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=false;PhantomHuntersConfig.HUNTER_WORLD_TEMPO=100;time.control();
        exp(yak,400);exp(yak,1);final long top=yak.exp-1;
        yak.before=yak.exp;yak.exp-=300;yak.before=yak.exp;yak.exp-=300;enter(yak);
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=true;time.control();
        exp(yak,5000);assert yak.exp==top:top-yak.exp;
        // Номер удалённого персонажа достался новичку: чужой вершины у него нет.
        time.forget(yak.id);yak.before=0;yak.exp=10_000;enter(yak);assert exp(yak,5000)==0;
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=false;time.control();
    }

    /** Друг стал врагом посреди уговора: бой, на котором это выяснилось, темп и паузу не обходит и дважды не оплачивается. */
    static void foes(){
        final Player ox=new Player(32,"Ox",true,50_000);World.put(ox);enter(ox);
        for(int order=0;order<2;order++)for(int tempo:new int[]{0,50,300}){
            PhantomHuntersConfig.HUNTER_WORLD_PAUSE=tempo==0;PhantomHuntersConfig.HUNTER_WORLD_TEMPO=Math.max(10,tempo);time.control();
            assert PhantomPact.getInstance().make(ox,rain,"pause")==PhantomPact.Answer.MADE;
            PhantomRelations.enemy=true;ThreadPool.later=new ArrayList<>();
            final long got=exp(ox,1000);assert got==10*tempo:tempo+": "+got;
            ThreadPool.flush();PhantomRelations.enemy=false;
            assert !PhantomPact.waits("Ox")&&exp(ox,1000)==10*tempo;
            Collections.reverse(ox.listeners);
        }
        PhantomHuntersConfig.HUNTER_WORLD_PAUSE=false;PhantomHuntersConfig.HUNTER_WORLD_TEMPO=100;time.control();
    }
    static void party(Player a,Player b){final Party p=new Party(List.of(a,b));a.party=p;b.party=p;}
    static void apart(){for(Player p:World.ids.values())p.party=null;}
}
class Time {static long now;}
class PhantomWorldAge {static int given(){return 0;}}
class PhantomDayCycle {static long day(long ms){return ms/86400000L;}}
class PhantomsConfig {static String PHANTOM_ACCOUNT="bots";}
class L2HubWorldConfig {static String LANGUAGE="ru";}
class PhantomNews {static void post(String kind,String text,Object a,Object b){}}
class Inventory {static final int ADENA_ID=57;}
enum ItemProcessType {REWARD}
"""

MEASURE = r"""
class Check {
@CODE@
    static double gain(long from,long exp,long held){final Choice c=new Choice();c.expFrom=from;c.naturalFrom=from+70;return expGainPercent(new Player(exp,exp+70+held),c);}
    static void eq(double got,double want){assert Math.abs(got-want)<0.001:got+" вместо "+want;}
    public static void main(String[] args){
        // Полосы: 1-й — 100, 2-й — 1000, 3-й — 10000.
        eq(gain(0,50,0),50);eq(gain(50,600,0),100);eq(gain(600,100,0),-50);
        // Темп 300 %: на полосе целый 2-й уровень, бой без темпа принёс бы его треть.
        eq(gain(100,1100,-667),33.3);
        // Пауза: полоса стоит, бой принёс бы полтора уровня.
        eq(gain(100,100,1000+5000),150);
        // Последний уровень и ниже нуля — без выхода за таблицу.
        eq(gain(1100,11_099,50_000),100);eq(gain(0,0,-40),0);
    }
}
class Choice {long expFrom,naturalFrom;}
record Player(long exp,long natural){}
class PhantomWorldTime {static long natural(Player p){return p.natural();}}
class ExperienceData {static ExperienceData getInstance(){return new ExperienceData();}int getMaxLevel(){return 4;}long getExpForLevel(int level){return new long[]{0,0,100,1100,11_100}[level];}}
"""

SQL = r"""
import java.sql.*;
import java.util.logging.*;
class Check {
    static List<String> log=new ArrayList<>();static boolean broken;
    public static void main(String[] args){
        Logger.getLogger("").setLevel(Level.OFF);
        GlobalVariablesManager.vars.putAll(Map.of("A",5L,"B","x"));
        assert PhantomGlobals.save("A","B","Gone");
        // Что должно лечь вместе — одним запросом; чего нет в памяти — убрано; остальную таблицу не трогает.
        assert log.equals(List.of("REPLACE INTO global_variables (var, value) VALUES (?, ?), (?, ?) [A, 5, B, x]","DELETE FROM global_variables WHERE var=? [Gone]")):log;
        log.clear();broken=true;assert !PhantomGlobals.save("A")&&log.isEmpty();
    }
}
class GlobalVariablesManager {
    static Map<String,Object> vars=new HashMap<>();
    static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
    String getString(String k,String other){final Object v=vars.get(k);return v==null?other:String.valueOf(v);}
}
class DatabaseFactory {
    interface Call {Object on(String method,Object[] args);}
    static Connection getConnection() throws SQLException {
        if(Check.broken)throw new SQLException("off");
        return fake(Connection.class,(m,a)->{
            if(!m.equals("prepareStatement"))return null;
            final var row=new TreeMap<Integer,Object>();
            return fake(PreparedStatement.class,(m2,a2)->{
                if(m2.equals("setString"))row.put((Integer)a2[0],a2[1]);
                if(m2.equals("execute")){Check.log.add(a[0]+" "+row.values());return true;}
                return null;
            });
        });
    }
    static <T> T fake(Class<T> type,Call call){
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->call.on(m.getName(),a)));
    }
}
"""


if __name__ == "__main__":
    unittest.main()
