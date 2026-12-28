# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Один человек — два героя (docs/PHANTOMS.md, §4.188). Настоящий код модуля, мир, база и чат — заглушки."""
from collections import Counter
from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3
import tempfile
import unittest
from unittest import mock

from l2hub import brain

try:
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def body(src):
    return "\n".join(line for line in src.splitlines() if not line.startswith(("package ", "import ")))


def cut(name, start, end):
    """Кусок настоящего файла от start до end, не включая end."""
    text = source(name)
    at = text.index(start)
    return text[at:text.index(end, at)]


def java():
    model = body(source("PersonModel"))
    model = re.sub(r"\bRelation\b(?!s)", "PhantomRelations.Relation", model)
    persons = body(source("Persons")).replace("public final class", "class").replace("\tprivate PhantomPersons()", "\tPhantomPersons()")
    persons = persons.replace("protected static final PhantomPersons INSTANCE", "static PhantomPersons INSTANCE").replace("private static class SingletonHolder", "static class SingletonHolder")
    persons = re.sub(r"\b(Person|Candidate|Kind)\b(?=[ >.)\[(:])", r"PhantomPersonModel.\1", persons)
    # В одном файле нет импортов вложенных имён; методы и переменные с такими же словами не задеты: у них другой регистр.
    persons = persons.replace("new PhantomPersonModel.PhantomPersonModel.", "new PhantomPersonModel.")
    cycle = body(source("DayCycle")).replace("public final class", "class").split("\t// ---------- Самопроверка ----------")[0] + "}\n"
    absence = ("class PhantomAbsence {\n" + cut("Absence", "\tprivate static final int WINDOW", "\tprivate static final int SALT_FAREWELL")
               + cut("Absence", "\tprivate static final String AWAY", "\t/** Глобальная переменная: с какого дня") + cut("Absence", "\tprivate static final String[][] WHY", "\tprivate static final String[] FAREWELL_LINES")
               + cut("Absence", "\tprivate record Break(", "\tprivate PhantomAbsence()") + method("Absence", "private static long day(") + method("Absence", "private static Break at(")
               + method("Absence", "static boolean away(") + method("Absence", "private static boolean told(") + method("Absence", "private static boolean others(") + method("Absence", "private static void said(")
               + "\tstatic List<String> notices=new ArrayList<>();\n\tstatic void notice(String name,boolean female,long now){final Break b=at(name,day(now));"
                 "if(!told(SAID,name,b)){said(name,b.from());notices.add(name);}}\n\tstatic boolean others(String name,long from){return others(name,new Break(from,from+5,0));}\n\tstatic void saying(String name,long from){said(name,from);}\n}\n")
    relations = ("class PhantomRelations {\n\tstatic final Logger LOGGER=Logger.getLogger(\"r\");\n" + cut("Relations", "\tstatic final String VARIABLE", "\tprivate static final long COOLDOWN")
                 + "\tprivate static final double FRIEND = 3;\n" + cut("Relations", "\tpublic enum Kind", "\t/** Охотник (objectId) → игрок")
                 + "\tprivate final Map<Integer, Map<Integer, Relation>> _relations = new ConcurrentHashMap<>();\n\tvoid forget(){_relations.clear();}\n"
                 + "".join(method("Relations", s) for s in ("public boolean isEnemy(", "public boolean isFriend(", "public double grudge(", "public double gratitude(", "public int kills("))
                 + cut("Relations", "\tprivate Relation get(", "\tpublic static PhantomRelations getInstance()") + "\tstatic final PhantomRelations ONE=new PhantomRelations();static PhantomRelations getInstance(){return ONE;}\n}\n")
    template = "".join(method("Template", s) for s in ("void setPerson(", "public float getSocial(", "public float getTemper(", "public float getRisk(", "public boolean isCautious(", "public boolean isReckless("))
    manager = (cut("HunterManager", "\t\tPhantomPersons.getInstance().control(_roster, now);", "\t\tPhantomLifecycle.getInstance().control(now, this::tableNames);")
               .replace("hunter.spareSince == 0", "true").replace("hunter.spareSince = now;", "").replace("hunter.spareSince = 0;", "")) + "\t}\n"
    manager += cut("HunterManager", "\tprivate final PhantomPersons.Roster _roster", "\t/**\n\t * @return имена всей таблицы охотников")
    regulars = "class PhantomRegulars {\n" + cut("Regulars", "\tprivate static final int LIVING_SHARE", "\t/** Такая доля пар") + "\tprivate static final int PAIR_SHARE = 15;\n" \
        + method("Regulars", "static boolean regularOf(") + method("Regulars", "static boolean knows(") + method("Regulars", "private static long mix(") + "}\n"
    clock = lambda text: text.replace("System.currentTimeMillis()", "Check.now")
    return CHECK.replace("/*TEMPLATE*/", template).replace("/*MANAGER*/", manager) + model + body(source("Globals")) + "\n" + "".join(map(clock, (persons, cycle, absence, relations, regulars)))


class PersonsTest(unittest.TestCase):
    def test_rules(self):
        run_java(self, java())

    def test_wiring(self):
        manager = (CORE / "PhantomManager.java").read_text(encoding="utf8")
        # Память — до уговора и простоя: им нужны уже общие отношения и отметка об оплаченном простое.
        self.assertLess(manager.index("PhantomPersons.getInstance().onEnter(phantom)"), manager.index("PhantomWorldTime.getInstance().onEnter(phantom)"))
        self.assertLess(manager.index("PhantomPersons.getInstance().onEnter(phantom)"), manager.index("PhantomPact.getInstance().onEnter(phantom)"))
        self.assertLess(manager.index("PhantomPersons.getInstance().onEnter(phantom)"), manager.index("PhantomOfflineWorld.getInstance().onEnter(phantom)"))
        hunters = source("HunterManager")
        self.assertRegex(hunters, r"if \(_wanted && hunter\.scheduled .*&& PhantomPersons\.mayEnter\(hunter\.template\.getName\(\)\)\)")
        # Уходя ради второго героя, не прощаются на неделю.
        self.assertRegex(hunters, r"if \(!hunter\.switching\)\s*\{\s*PhantomAbsence\.onLeave\(player, now\);")
        self.assertIn("PhantomPersons.enrich(", (CORE.parent / "FakePlayerBrain.java").read_text(encoding="utf8"))
        self.assertIn("PhantomPersons.getInstance().json(sb, hunter, player);", source("Relations"))
        # Общая запись всей таблицы глобальных переменных при смене героя не нужна. Окну связь героев не показываем.
        self.assertNotRegex(re.sub(r"/\*.*?\*/", "", source("Persons"), flags=re.S), r"storeMe\(")
        self.assertNotIn("PhantomPersons", method("HunterManager", "private void writeStatus("))

    def test_switch(self):
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "hunterpersons"]
        self.assertEqual((switch["file"], switch["key"], switch["chronicles"]), ("PhantomHunters.ini", "HunterPersons", ["ct26_highfive"]))
        sub, = [sub for page in modes["pages"] for sub in page.get("subs", []) if "hunterpersons" in sub.get("ids", [])]
        self.assertIn("HunterPersonCount", [row[0] for row in sub["keys"]])
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        self.assertIn("\nHunterPersons = False\n", ini)
        self.assertIn("\nHunterPersonCount = 10\n", ini)

    def test_lines_have_english(self):
        speech, src = source("Speech"), source("Persons")
        lines = [part for row in src.splitlines() if re.search(r"_LINES(_F)? = \{", row) for part in row.split('"')[1::2]]
        self.assertEqual(len(lines), 14)
        for line in lines + ["хила", "баффера", "гнома", "танка"]:
            self.assertIn(f'EN.put("{line}"', speech)


class BrainTest(unittest.TestCase):
    """Правда для модели и тайна: настоящие промпты мозгов и настоящая память в отдельном файле."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.b = b = brain.Brain.__new__(brain.Brain)
        b.db_path = Path(folder.name) / "memory.db"
        b._db = lambda: closing(sqlite3.connect(b.db_path))
        with b._db() as db:
            db.execute("CREATE TABLE lines (fpc TEXT, player TEXT, role TEXT, text TEXT, ts REAL)")
            db.execute("INSERT INTO lines VALUES ('Pine', 'Rain', 'player', 'ну что, на баюма завтра?', 1000)")
            db.execute("INSERT INTO lines VALUES ('Pine', 'Rain', 'fpc', 'иду, бери хила', 1001)")
            db.commit()
        b.personas = {"Pine": {"traits": "ворчун", "style": "коротко", "bio": "рубит с детства", "class": "воин"},
                      "Moss": {"traits": "болтун", "style": "длинно", "bio": "лечит всех", "class": "епископ"}}
        b._summary = lambda fpc, player: ("Rain — старый приятель.", 0) if (fpc, player) == ("Pine", "Rain") else ("", 0)
        self.logs = []
        b._log = lambda text, *rest: self.logs.append(text)

    @staticmethod
    def req(tell=None, fpc="Moss", channel="whisper", message="привет"):
        player = {"name": "Rain"} | ({"tell": tell} if tell else {})
        return {"fpc": fpc, "channel": channel, "message": message, "player": player, "phantom": {},
                "person": {"main": "Pine", "other": "Moss" if fpc == "Pine" else "Pine"}}

    def test_field(self):
        self.assertEqual(brain.second_hero(self.req("friend")), {"main": "Pine", "other": "Pine", "tell": "friend"})
        self.assertEqual(brain.second_hero(self.req()), {"main": "Pine", "other": "Pine", "tell": "stranger"})
        for junk in (None, "x", 5, {}, {"main": "Pine"}, {"main": "", "other": "Pine"}, {"main": "Other", "other": "Pine"}, {"main": "Moss", "other": "Moss"}):
            self.assertEqual(brain.second_hero({"fpc": "Moss", "person": junk}), {}, junk)
        self.assertEqual(self.b.second_hero_text({"fpc": "Moss", "player": {"name": "Rain"}}), "")

    def test_character_is_the_persons(self):
        p = self.b.character(self.req())
        self.assertEqual((p["traits"], p["style"], p["bio"], p["class"]), ("ворчун", "коротко", "", "епископ"))
        self.assertIs(self.b.character(self.req(fpc="Pine")), self.b.personas["Pine"])
        self.assertIs(self.b.character({"fpc": "Moss"}), self.b.personas["Moss"])

    def test_two_meetings_one_memory(self):
        """Вчера говорили с основным, сегодня встретили твинка: помнит, но рассказывает только другу."""
        for tell in ("friend", "stranger", "enemy"):
            text = self.b.second_hero_text(self.req(tell))
            self.assertIn("на баюма завтра", text)
            self.assertIn("старый приятель", text)
            self.assertIn("Сумка, деньги, уровень и клан у них разные", text)
            self.assertEqual("ему можно сказать" in text, tell == "friend")
        self.assertIn("Никогда не признавайся", self.b.second_hero_text(self.req("enemy")))
        self.assertIn("сам ты этого не скажешь", self.b.second_hero_text(self.req("stranger")))
        # И в обратную сторону: основной помнит разговор твинка.
        with self.b._db() as db:
            db.execute("INSERT INTO lines VALUES ('Moss', 'Snow', 'player', 'спасибо за рес', 1000)")
            db.commit()
        req = self.req("friend", fpc="Pine")
        req["player"]["name"] = "Snow"
        self.assertIn("спасибо за рес", self.b.second_hero_text(req))

    def test_acquaintance_only_when_told(self):
        self.assertFalse(self.b.acquaintance("Moss", "Rain")["met"])
        self.assertTrue(self.b.acquaintance("Moss", "Rain", "Pine")["met"])
        self.assertFalse(self.b._met_before("Moss", "Rain"))
        self.assertTrue(self.b._met_before("Moss", "Rain", "Pine"))

    def test_slip_is_stopped(self):
        gives = self.b.gives_away
        self.assertTrue(gives(self.req("stranger"), "да я pine, мы же вчера ходили"))
        self.assertTrue(gives(self.req("enemy"), "это Pine"))
        self.assertFalse(gives(self.req("friend"), "да это я, Pine"))
        self.assertTrue(gives(self.req("friend", channel="party"), "да это я, Pine"))
        self.assertFalse(gives(self.req("stranger", message="ты Pine?"), "какой ещё Pine"))
        self.assertFalse(gives(self.req("stranger"), "привет"))
        self.assertFalse(gives({"fpc": "Moss", "player": {}}, "Pine"))

    def test_gossip_is_not_about_self(self):
        self.b.talk = type("Talk", (), {"close": staticmethod(lambda fpc: ["Pine"])})()
        self.assertEqual(self.b.heard("Moss", "Rain", "Pine"), "")

    def test_friend_does_not_pass_the_secret_on(self):
        """Другу о втором герое сказал, другим он этого не перескажет, и окно «Разум» связь не показывает."""
        folder = self.b.db_path.parent
        with mock.patch.object(brain, "BRAIN_DIR", folder):
            with brain.mind_db("t") as db:
                db.execute("INSERT INTO summaries VALUES ('Pine', 'Rain', 'Знает, что Moss — тоже я.', 0, 10)")
                db.execute("INSERT INTO summaries VALUES ('Fern', 'Rain', 'Хороший лекарь.', 0, 5)")
            self.b._db = lambda: brain.mind_db("t")
            self.b.heroes, self.b._probe = {}, lambda req: False
            self.b.talk = type("Talk", (), {"close": staticmethod(lambda fpc: ["Pine", "Fern"]), "retold": staticmethod(lambda text: text)})()
            self.assertIn("Moss", self.b.heard("Cone", "Rain"))
            self.b.note_heroes(self.req("friend"))
            self.assertEqual(self.b.heroes, {"Moss": "Pine", "Pine": "Moss"})
            self.assertEqual(self.b.heard("Cone", "Rain"), "Fern рассказывал про Rain: Хороший лекарь.")
            with brain.mind_db("t") as db:
                db.execute("INSERT INTO lines (fpc, player, role, channel, text, ts) VALUES ('Moss', 'Rain', 'event', 'event', 'Ты перезашёл с Pine', 20)")
                db.execute("INSERT INTO lines (fpc, player, role, channel, text, ts) VALUES ('Moss', 'Rain', 'event', 'event', 'Rain вылечил тебя', 21)")
            talks = brain.mind_view("t")["talks"]
            self.assertEqual([r["text"] for r in talks[0]["recent"]], ["Rain вылечил тебя"])

    def test_initiative_knows_whom_he_told(self):
        """«Знакомы ли» спрашивают о человеке, а не о нике, но только если собеседник знает о втором герое."""
        for name in ("Initiative", "FarWhisper"):
            text = source(name)
            at = text.index('"kind", "acquaintance"')
            self.assertIn("PhantomPersons.getInstance().json(sb, hunter, player);", text[at:at + 400], name)

    def test_prompt(self):
        """Собранный промпт: характер основного, правда и правило; у обычной пешки — ни слова."""
        b = self.b
        b.cfg = Counter({"maxTokens": 120}) | {"alphabet": "cyrillic"}
        b.chronicle_name, b.stats, b.tl = "High Five", Counter(), None
        for name in ("life", "world_talk", "spot_advice", "refresh_personas"):
            setattr(b, name, lambda *a, **k: "")
        asked = []
        b.voice = lambda fpc: asked.append(fpc) or ""
        b.translit_nick = lambda fpc: False
        b.ini_on = lambda *a: False
        text = b.phantom_prompt(self.req("friend"))
        self.assertIn("ворчун", text)
        self.assertNotIn("болтун", text)
        self.assertNotIn("лечит всех", text)
        self.assertIn("Pine — это тоже ты", text)
        self.assertEqual(asked, ["Pine"])
        plain = self.req()
        del plain["person"]
        text = b.phantom_prompt(plain)
        self.assertIn("болтун", text)
        self.assertNotIn("Pine", text)


CHECK = r"""
import java.sql.*;
import java.util.function.*;
import java.util.logging.*;
import java.util.concurrent.ConcurrentHashMap;
import java.time.*;
import java.time.temporal.ChronoField;
class Check {
    static long now=java.time.LocalDate.of(2026,11,2).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    static PhantomHunterManager M(){return PhantomHunterManager.getInstance();}
    static PhantomPersons P(){return PhantomPersons.getInstance();}
    static Map<String,String> twins(){
        final Map<String,String> map=new TreeMap<>();
        for(String n:M()._hunters.keySet()){final String main=PhantomPersons.person(n);if(main.equals(n)&&PhantomPersons.other(n)!=null)map.put(n,PhantomPersons.other(n));}
        return map;
    }
    static Player in(String n){return M()._hunters.get(n).player;}
    static void step(){now+=10_000;M().tick();ThreadPool.run();}
    static void steps(int n){for(int i=0;i<n;i++)step();}
    /** Новый процесс: в памяти пусто, глобальные переменные — строки из базы, все вышли. */
    static void restart(){
        for(Hunter h:M()._hunters.values())if(h.player!=null)M().leave(h);
        GlobalVariablesManager.vars=new ConcurrentHashMap<>(Db.globals);
        PhantomPersons.SingletonHolder.INSTANCE=new PhantomPersons();PhantomRelations.getInstance().forget();
        ThreadPool.tasks.clear();
        for(Hunter h:M()._hunters.values()){h.scheduled=true;h.switching=false;h.playedLoaded=false;h.template.setPerson(null);}
    }
    /** Крутить мир и на каждом шаге смотреть: двоих нет; пусто дольше перерыва между героями — только когда человек спит. */
    static int[] live(int ticks,boolean sleeps){
        final Map<String,Integer> empty=new HashMap<>();int main=0,twin=0,switches=0;final Map<String,String> last=new HashMap<>();
        for(int i=0;i<ticks;i++){
            step();
            for(var e:twins().entrySet()){
                final String a=e.getKey(),b=e.getValue();
                assert in(a)==null||in(b)==null:"двое сразу: "+a+", "+b;
                final String who=in(a)!=null?a:in(b)!=null?b:null;
                if(who!=null){
                    empty.remove(a);if(who==a)main++;else twin++;
                    final String was=last.put(a,who);if(was!=null&&was!=who)switches++;
                    continue;
                }
                final boolean asleep=!PhantomDayCycle.wantsOnline(a,now)&&PhantomHuntersConfig.DAILY_RHYTHM||PhantomHuntersConfig.HUNTER_ABSENCES&&PhantomAbsence.away(a,now);
                assert sleeps||!asleep;
                if(asleep)empty.remove(a);
                else assert empty.merge(a,1,Integer::sum)<=20:a+" пропал из мира, хотя не спит";
            }
        }
        return new int[]{main,twin,switches};
    }
    static boolean until(int ticks,BooleanSupplier done){for(int i=0;i<ticks;i++){if(done.getAsBoolean())return true;step();}return done.getAsBoolean();}
    /** Просьба друга — самый прямой способ сменить героя в тесте. */
    static void relog(Player friend,String from,String to){
        assert P().onWhisper(friend,in(from),"зайди "+M()._hunters.get(to).ask()+" плиз"):from+" → "+to;
        final long asked=now;
        assert until(40,()->in(from)==null);final long left=now;
        assert until(40,()->in(to)!=null);
        assert left-asked<=20_000&&now-left>=50_000&&now-left<=190_000:"перерыв "+(now-left);
    }
    /** Процесс убит: выйти никто не успел, в базе — только записанное. */
    static void crash(){for(Hunter h:M()._hunters.values())h.player=null;restart();}
    static String part(Object stored,int i){return String.valueOf(stored).split(":")[i];}
    static void friend(Player hunter,Player who,Player second){final String h=String.format(Locale.ROOT,"%.3f",M().playedHours(hunter));hunter.vars.set("L2HubRelations",who.id+":0.00:4.00:"+h+":0:saved@5;"+second.id+":0.00:4.00:"+h+":0:saved@5");PhantomRelations.getInstance().forget();}
    static void friend(Player hunter,Player who){hunter.vars.set("L2HubRelations",who.id+":0.00:4.00:"+String.format(Locale.ROOT,"%.3f",M().playedHours(hunter))+":0:saved@5");PhantomRelations.getInstance().forget();}

    static void model(){
        final var one=new PhantomPersonModel.Person(3,"Pine","Moss",1,0,77);
        assert one.equals(PhantomPersonModel.decode("Pine",PhantomPersonModel.encode(one)));
        for(String bad:new String[]{null,"","3:Moss:1:0","3:Moss:2:0:7","3:Moss:1:5:7","3::1:0:7","3:Pine:1:0:7","x:Moss:1:0:7","-1:Moss:1:0:7","3:Moss:1:0:-7","3:Moss:1:0:7:8"})
            assert PhantomPersonModel.decode("Pine",bad)==null:bad;
        final boolean[] yes={true,true},no={false,false},a={true,false},b={false,true};
        assert PhantomPersonModel.choose(one,a,b,1,0)==0:"ушедшим насовсем не играют, как ни проси";
        assert PhantomPersonModel.choose(one,no,yes,1,0)==-1;
        assert PhantomPersonModel.choose(one,yes,a,1,0)==0:"встреча важнее просьбы";
        assert PhantomPersonModel.choose(one,yes,yes,0,0)==1:"ждут обоих — не метаться";
        assert PhantomPersonModel.choose(one,yes,no,0,0)==0;
        for(String s:new String[]{"зайди хилом","перезайди на хила плиз","можешь зайти хилером?","relog healer pls","can you switch to your healer","ты не зайдёшь на хила?","перезайди пж своим хилом","relog to your heal"})assert PhantomPersonModel.asked(s)==PhantomPersonModel.Kind.HEALER:s;
        assert PhantomPersonModel.asked("заходи баффом")==PhantomPersonModel.Kind.BUFFER&&PhantomPersonModel.asked("зайди гномом")==PhantomPersonModel.Kind.DWARF;
        assert PhantomPersonModel.asked("перезайди танком")==PhantomPersonModel.Kind.TANK&&PhantomPersonModel.asked("зайди основой")==PhantomPersonModel.Kind.FIGHTER;
        for(String s:new String[]{"есть хил?","не заходи хилом","нужен хил в пати","зайди в пати","привет","go hunt","main тут?","могу зайти хилом, пойдём?","не могу зайти хилом","не надо заходить хилом","ты вчера заходил хилом?","заходи в кх, в основном вечером сидим","заходи к нам, у нас есть хил","заходи к нам у нас нет хила","зайди к гному","come on, heal me","come on heal me","log in heal me","switch target, i will tank","don't switch to healer"})assert PhantomPersonModel.asked(s)==null:s;
        // Память: 1 — взять у другого, 0 — своя свежая, 2 — жили врозь.
        final var fresh=new PhantomPersonModel.Person(0,"Pine","Moss",0,-1,0);
        assert PhantomPersonModel.handover(fresh,0,0,0)==2;
        assert PhantomPersonModel.handover(fresh.withCarrier(0,3600),1,3700,9000)==1&&PhantomPersonModel.handover(fresh.withCarrier(0,3600),0,9000,3700)==0;
        assert PhantomPersonModel.handover(fresh.withCarrier(0,3600),1,9000,9000)==2&&PhantomPersonModel.handover(fresh.withCarrier(0,3600),0,9000,9000)==2;
        assert PhantomPersonModel.social("7:100:1;8:50:0","7:200:0;9:10:0;junk",2,2).equals("7:200:0;8:50:0"):PhantomPersonModel.social("7:100:1;8:50:0","7:200:0;9:10:0;junk",2,2);
    }

    static void busy(){
        // Каждое дело само по себе держит героя в мире.
        final String name=twins().keySet().iterator().next();final Hunter h=M()._hunters.get(name);
        assert until(40,()->in(name)!=null||in(PhantomPersons.other(name))!=null);
        final Hunter w=in(name)!=null?h:M()._hunters.get(PhantomPersons.other(name));final Player p=w.player;final var roster=M().roster();
        assert roster.free(w.template.name,now);
        final List<Consumer<Boolean>> all=List.of(b->p.party=b?p:null,b->p.teleporting=b,b->p.store=b,b->p.olympiad=b,b->w.storeOpen=b,b->w.shop=b?p:null,b->w.townStop=b?p:null,b->w.shopping=b?p:null,b->w.townTask=b?p:null,
            b->w.gatekeeperSpot=b?p:null,b->w.eventNpcId=b?5:0,b->w.partyAsk=b?p:null,b->w.recruiterId=b?5:0,b->w.choice=b?p:null,b->p.order=b,b->p.siege=b,b->w.fight=b,b->w.phase=b?Phase.TOWN:Phase.HUNT);
        int i=0;for(var one:all){one.accept(true);assert !roster.free(w.template.name,now):"дело "+i;one.accept(false);assert roster.free(w.template.name,now);i++;}
    }

    public static void main(String[] args) throws Exception{
        Logger.getLogger("").setLevel(Level.OFF);
        model();

        // Ключ выключен: никто ни с кем не связан, расписание — у каждого своё, в базе ни строки.
        PhantomHuntersConfig.DAILY_RHYTHM=true;PhantomHuntersConfig.HUNTER_ABSENCES=true;
        for(int i=0;i<3000;i++){
            step();
            for(Hunter h:M()._hunters.values())if(!h.reserve)assert h.scheduled==(PhantomDayCycle.wantsOnline(h.template.name,now)&&!PhantomAbsence.away(h.template.name,now))&&!h.switching;
        }
        assert twins().isEmpty()&&Db.globals.isEmpty()&&P().enrich("{\"fpc\":\"F01\"}").equals("{\"fpc\":\"F01\"}")&&PhantomPersons.person("F01").equals("F01")&&PhantomPersons.plays("F01")&&PhantomPersons.mayEnter("F01");

        // Все всегда в сети: ключ включили, когда в мире были оба, — лишний выходит, дальше ровно один.
        PhantomHuntersConfig.DAILY_RHYTHM=true;PhantomHuntersConfig.DAILY_RHYTHM_STRENGTH=0;PhantomHuntersConfig.HUNTER_ABSENCES=false;
        steps(200);PhantomHuntersConfig.HUNTER_PERSONS=true;steps(3);
        final Map<String,String> people=twins();
        assert people.size()==6:people;
        // Подбор: основной — боец, твинк — полезный герой того же пола, виды разные, никто не занят дважды, секретного и запасных нет.
        final Set<String> once=new HashSet<>();final Set<Object> kinds=new HashSet<>();
        for(var e:people.entrySet()){
            final PhantomTemplate a=M()._hunters.get(e.getKey()).template,b=M()._hunters.get(e.getValue()).template;
            assert a.role==PhantomTemplate.Role.DAMAGE&&a.start!=53&&(b.role!=PhantomTemplate.Role.DAMAGE||b.start==53)&&a.female==b.female;
            assert once.add(a.name)&&once.add(b.name)&&!once.contains("Secret")&&!once.contains("Spare");kinds.add(PhantomPersonModel.Kind.of(b));
            assert a.getSocial()==b.getSocial()&&a.getTemper()==b.getTemper()&&a.getRisk()==b.getRisk()&&a.isReckless()==b.isReckless():"характер — человека";
            // Завсегдатай живого и знакомые — человек, а не герой.
            for(int i=0;i<40;i++)assert PhantomRegulars.regularOf(a.name,"Living"+i)==PhantomRegulars.regularOf(b.name,"Living"+i);
            for(Hunter h:M()._hunters.values())if(h.player!=null)assert PhantomRegulars.knows(new Player(1,a.name,false),h.player)==PhantomRegulars.knows(new Player(1,b.name,false),h.player);
        }
        assert kinds.size()==4:kinds;
        int[] got=live(3*8640,false);
        final double share=100.0*got[1]/(got[0]+got[1]);
        assert share>15&&share<50&&got[2]>=20:"твинком "+share+"%, смен "+got[2];
        busy();

        // Настоящие сутки и перерывы: спит и пропадает человек целиком.
        PhantomHuntersConfig.DAILY_RHYTHM_STRENGTH=100;PhantomHuntersConfig.HUNTER_ABSENCES=true;PhantomAbsence.notices.clear();
        got=live(40*8640,true);
        assert got[0]>0&&got[1]>0;
        final Map<String,Integer> told=new HashMap<>();for(String n:PhantomAbsence.notices)told.merge(PhantomPersons.person(n),1,Integer::sum);
        assert people.keySet().stream().anyMatch(told::containsKey)&&people.keySet().stream().allMatch(n->told.getOrDefault(n,0)<=3):told;
        PhantomHuntersConfig.DAILY_RHYTHM_STRENGTH=0;PhantomHuntersConfig.HUNTER_ABSENCES=false;steps(60);

        // Перезапуск: пары и нынешний герой те же, хотя таблица теперь в другом порядке.
        final Map<String,Object> stored=new HashMap<>(Db.globals);
        final Map<String,Boolean> hero=new HashMap<>();for(String n:people.keySet())hero.put(n,PhantomPersons.rests(n));
        M().reverse();restart();step();
        assert twins().equals(people):twins();
        for(String n:people.keySet())assert stored.get("L2HubPerson_"+n).toString().split(":")[1].equals(people.get(n));
        live(600,false);

        // Две встречи с одним знакомым под разными никами: память общая, сумка и часы игры — свои.
        final Player rain=World.add(new Player(9001,"Rain",false)),snow=World.add(new Player(9002,"Snow",false)),foe=World.add(new Player(9003,"Foe",false));
        M()._realPlayers=3;
        String main=null;for(var e:people.entrySet())if(M()._hunters.get(e.getValue()).template.role==PhantomTemplate.Role.HEALER)main=e.getKey();
        final String fighter=main,healer=people.get(main);
        if(in(healer)!=null){friend(in(healer),rain);relog(rain,healer,fighter);}
        assert until(60,()->in(fighter)!=null);
        Player one=in(fighter);
        PhantomRelations.getInstance().forget();one.vars.set("L2HubRelations","");one.vars.set("adena","500");
        final var R=PhantomRelations.getInstance();
        final double hour=M().playedHours(one);
        one.vars.set("L2HubRelations","9001:0.00:4.00:"+String.format(Locale.ROOT,"%.3f",hour)+":0:revived@50;9003:5.00:0.00:"+String.format(Locale.ROOT,"%.3f",hour)+":2:killed@60");R.forget();
        one.vars.set("L2HubWorldDownPaid","777");one.vars.set("L2HubSocial","9001:100:1");
        assert P().tell(one,rain).equals("friend")&&P().tell(one,snow).equals("stranger")&&P().tell(one,foe).equals("enemy")&&P().tell(one,in(M()._hunters.values().stream().filter(h->h.player!=null&&h.player!=fighterOf(fighter)).findFirst().get().template.name)).equals("stranger");
        final double before=R.gratitude(one,rain);PhantomChat.said.clear();
        relog(rain,fighter,healer);
        Player two=in(healer);
        assert two!=one&&two.id!=one.id&&Math.abs(R.gratitude(two,rain)-before)<0.3:"помнит Rain: "+R.gratitude(two,rain)+" было "+before;
        // Обидчика второй герой видит впервые: холоден, но не мстит и не «опять ты».
        assert R.isFriend(two,rain)&&!R.isEnemy(two,foe)&&R.kills(two,foe)==0&&R.grudge(two,foe)>0.9&&R.grudge(two,foe)<=1&&R.gratitude(two,snow)==0;
        assert !two.vars.getString("L2HubRelations","").contains("killed");
        // Память уже в базе, когда там появляется запись, что она у него.
        assert Db.vars(two.id).get("L2HubRelations").contains("9001:")&&Db.vars(two.id).get("L2HubSocial").equals("9001:100:1");
        assert two.vars.getString("adena","").isEmpty()&&Math.abs(M().playedHours(two)-M().playedHours(one))>0.01:"сумка и время — свои";
        assert two.vars.getLong("L2HubWorldDownPaid",-1)==-1&&two.vars.getString("L2HubSocial","").equals("9001:100:1");
        assert P().tell(two,rain).equals("friend")&&P().tell(two,foe).equals("stranger");
        steps(12);
        assert PhantomChat.said.contains("PERSON_ASKED:Rain")&&PhantomChat.said.contains("PERSON_HERE:Rain"):PhantomChat.said;
        // И обратно: твинка обидели — основной холоден к обидчику, а своего врага помнит.
        two.vars.set("L2HubRelations",two.vars.getString("L2HubRelations","")+";9002:6.00:0.00:"+String.format(Locale.ROOT,"%.3f",M().playedHours(two))+":1:killed@70");R.forget();
        assert R.isEnemy(two,snow);
        relog(rain,healer,fighter);
        assert !R.isEnemy(in(fighter),snow)&&R.grudge(in(fighter),snow)>0.9&&R.isEnemy(in(fighter),foe)&&R.kills(in(fighter),foe)==2&&R.isFriend(in(fighter),rain)&&in(fighter).vars.getString("adena","").equals("500");
        // Враг и чужой попросить не могут, и узнать — тоже; у обычного охотника второго героя нет.
        assert !P().onWhisper(snow,in(fighter),"зайди хилом")&&!P().onWhisper(foe,in(fighter),"зайди хилом")&&!P().onWhisper(rain,in(fighter),"зайди танком")&&!P().onWhisper(rain,in(fighter),"привет");
        final var sb=new StringBuilder();P().json(sb,in(fighter),foe);P().json(sb,in(fighter),rain);P().json(sb,new Player(5,"F99",true),rain);
        assert sb.toString().equals("\"tell\":\"enemy\",\"tell\":\"friend\","):sb;
        assert PhantomPersons.enrich("{\"fpc\":\""+healer+"\",\"x\":1}").equals("{\"person\":{\"main\":\""+fighter+"\",\"other\":\""+fighter+"\"},\"fpc\":\""+healer+"\",\"x\":1}");

        // Встреча: уговор основного, и друг в игре — играет основной, что бы ни говорила смена; уговор твинка — твинк.
        for(String who:new String[]{healer,fighter}){
            steps(800);   // просьбы забыты
            PhantomPromises.open.put(who,snow.id);
            // Уговор хранится у героя: в мире — в памяти, вне мира — в базе.
            Db.vars(M()._hunters.get(who).id).put("L2HubPromises","open");if(in(who)!=null)in(who).vars.set("L2HubPromises","open");
            M().forgetOffline(who);
            assert until(400,()->in(who)!=null):who+" не пришёл на встречу";
            for(int i=0;i<3000;i++){step();assert in(who)!=null:who+" ушёл, хотя его ждут";}
            assert !P().onWhisper(rain,in(who),"привет");
            PhantomChat.said.clear();
            assert P().onWhisper(rain,in(who),"зайди "+(who==healer?"основой":"хилом"))&&PhantomChat.said.equals(List.of("PERSON_ASKED:Rain"));
            steps(100);assert in(who)!=null:"просьба не отменяет встречу";
            PhantomPromises.open.clear();Db.vars(M()._hunters.get(who).id).remove("L2HubPromises");in(who).vars.map.remove("L2HubPromises");
            steps(800);
            PhantomPact.friend.put(who,snow.id);final String other=PhantomPersons.other(who);
            assert until(400,()->in(who)!=null);
            for(int i=0;i<2500;i++){step();assert in(other)==null:"уговор о прокачке — у "+who;}
            PhantomPact.friend.clear();
            steps(800);PhantomMeetings.soon.add(who);
            assert until(400,()->in(who)!=null):"скоро встреча — входит тот, с кем договорились";
            steps(100);assert in(other)==null;PhantomMeetings.soon.clear();
        }

        // Занят — остаётся, освободился — перезашёл. В пати с живым просьба ждёт.
        steps(800);if(in(fighter)==null){if(in(healer)==null)until(40,()->in(healer)!=null||in(fighter)!=null);if(in(healer)!=null)relog(rain,healer,fighter);}
        in(fighter).party=rain;PhantomChat.said.clear();
        assert P().onWhisper(rain,in(fighter),"зайди хилом");
        for(int i=0;i<100;i++){step();assert in(fighter)!=null&&in(healer)==null:"бросил пати";}
        // Повтор — обычный разговор; друг, который ждёт, важнее нового просителя.
        assert !P().onWhisper(rain,in(fighter),"ну зайди хилом, ждём");
        in(fighter).party=null;assert until(40,()->in(healer)!=null);
        friend(in(healer),rain,snow);PhantomChat.said.clear();
        assert P().onWhisper(snow,in(healer),"зайди основой")&&PhantomChat.said.equals(List.of("PERSON_ASKED:Snow"));
        steps(60);assert in(healer)!=null:"его ждёт Rain";

        // Друг попросил, а человеку пора спать: доиграет вторым героем, срок просьбы вышел — ушёл.
        steps(800);if(in(healer)!=null)relog(rain,healer,fighter);
        steps(800);assert until(400,()->in(fighter)!=null||in(healer)!=null);if(in(healer)!=null)relog(rain,healer,fighter);
        in(fighter).party=rain;friend(in(fighter),rain);PhantomHuntersConfig.DAILY_RHYTHM_STRENGTH=100;PhantomHuntersConfig.DAILY_RHYTHM=true;
        for(int i=0;i<1000&&(PhantomDayCycle.wantsOnline(fighter,now)||PhantomDayCycle.wantsOnline(fighter,now+3000000));i++)now+=600000;
        assert !PhantomDayCycle.wantsOnline(fighter,now);steps(5);
        assert P().onWhisper(rain,in(fighter),"зайди хилом");in(fighter).party=null;
        assert until(60,()->in(healer)!=null):"обещал и не пришёл";steps(100);assert in(healer)!=null:"зашёл и сразу вышел";
        for(int i=0;i<1000&&PhantomDayCycle.wantsOnline(fighter,now+3600000);i++)now+=600000;
        assert until(1000,()->in(healer)==null&&in(fighter)==null):"просьба держит его в игре вечно";
        PhantomHuntersConfig.DAILY_RHYTHM_STRENGTH=0;
        PhantomHuntersConfig.DAILY_RHYTHM=false;steps(800);

        // Героя не пускает имя: играет второй, а не никто. Не входят оба — пробуют оба.
        M()._hunters.get(healer).taken=true;
        if(in(healer)!=null){friend(in(healer),rain);assert P().onWhisper(rain,in(healer),"зайди основой");}
        assert until(12000,()->in(fighter)!=null);
        int none=0;for(int i=0;i<6000;i++){step();if(in(fighter)==null)none++;}
        assert none<200:"основной ждёт того, кто не войдёт: "+none;
        M()._hunters.get(fighter).taken=true;crash();steps(200);assert in(fighter)==null&&in(healer)==null;
        M()._hunters.get(fighter).taken=false;M()._hunters.get(healer).taken=false;assert until(400,()->in(fighter)!=null||in(healer)!=null);
        for(String n:new String[]{fighter,healer})M()._hunters.get(n).stuckUntil=0;

        // Сервер убит сразу после смены героя, и дважды подряд: люди не забыты.
        for(String who:new String[]{healer,fighter}){
            final String was=who==healer?fighter:healer;
            if(in(was)==null){assert until(400,()->in(who)!=null);friend(in(who),rain);relog(rain,who,was);}
            friend(in(was),rain);steps(800);assert until(400,()->in(was)!=null||in(who)!=null);if(in(was)!=null)relog(rain,was,who);
            crash();assert until(12000,()->in(was)!=null);assert R.gratitude(in(was),rain)>1:"забыл Rain после убитого сервера";
        }
        // База на миг отказала: запись о памяти подождёт саму память.
        if(in(healer)!=null){friend(in(healer),rain);relog(rain,healer,fighter);}
        assert until(400,()->in(fighter)!=null);friend(in(fighter),rain);
        final Object carrier=Db.globals.get("L2HubPerson_"+fighter);Vars.failing=true;relog(rain,fighter,healer);
        assert part(Db.globals.get("L2HubPerson_"+fighter),3).equals(part(carrier,3));steps(3);Vars.failing=false;steps(8);
        assert part(Db.globals.get("L2HubPerson_"+fighter),3).equals("1")&&Db.vars(in(healer).id).get("L2HubRelations").contains("9001:");

        // Простой: новому герою прошлое не платят, но и у второго оно не пропадает; отыгранное одним второму не положено.
        for(String n:new String[]{fighter,healer}){Db.vars(M()._hunters.get(n).id).remove("L2HubWorldDownPaid");Db.vars(M()._hunters.get(n).id).remove("L2HubPersonPaidFrom");if(in(n)!=null){in(n).vars.map.remove("L2HubWorldDownPaid");in(n).vars.map.remove("L2HubPersonPaidFrom");}}
        friend(in(healer),rain);relog(rain,healer,fighter);
        GlobalVariablesManager.getInstance().set("L2HubWorldDown",500);
        in(fighter).vars.set("L2HubWorldDownPaid",100);friend(in(fighter),rain);relog(rain,fighter,healer);
        assert in(healer).vars.getLong("L2HubWorldDownPaid",-1)==-1:"первая встреча — PhantomOfflineWorld";in(healer).vars.set("L2HubWorldDownPaid",500);
        relog(rain,healer,fighter);assert in(fighter).vars.getLong("L2HubWorldDownPaid",-1)==100:"простой пропал у обоих";
        in(fighter).vars.set("L2HubWorldDownPaid",700);relog(rain,fighter,healer);assert in(healer).vars.getLong("L2HubWorldDownPaid",-1)==700:"простой оплачен дважды";

        // Об уходе и возвращении говорит один и тот же ник.
        PhantomAbsence.saying(healer,50);assert PhantomAbsence.others(fighter,50)&&!PhantomAbsence.others(healer,50);
        PhantomAbsence.saying(fighter,60);assert PhantomAbsence.others(healer,60)&&!PhantomAbsence.others(fighter,60)&&!PhantomAbsence.others(healer,70);
        final String lone=M()._hunters.keySet().stream().filter(n->PhantomPersons.other(n)==null).findFirst().get();
        PhantomAbsence.saying(lone,50);assert !PhantomAbsence.others(lone,50);

        // «Это я» — не чаще раза в сутки на человека и только знакомым.
        // Rain — в друзьях только у основного: твинк об этом знает, а список друзей не трогает.
        Db.friends.put(M()._hunters.get(fighter).id,Set.of(rain.id));R.forget();if(in(fighter)!=null)in(fighter).friends.add(rain.id);
        PhantomChat.said.clear();Rnd.low=true;int days=6;live(days*8640,false);Rnd.low=false;
        assert Db.globals.containsKey("L2HubPersonHi_9001")&&!Db.globals.containsKey("L2HubPersonHi_9002");
        if(in(healer)==null)relog(rain,fighter,healer);
        assert P().friendOfOther(in(healer),rain)&&!P().friendOfOther(in(healer),snow)&&in(healer).friends.isEmpty()&&P().tell(in(healer),rain).equals("friend");
        final Map<String,Integer> hi=new HashMap<>();for(String s:PhantomChat.said)if(s.startsWith("PERSON_HELLO"))hi.merge(s,1,Integer::sum);
        assert hi.keySet().equals(Set.of("PERSON_HELLO:Rain"))&&hi.get("PERSON_HELLO:Rain")<=days+1:hi;

        // База не ответила: никто не потерялся, память прежняя.
        final String kept=in(fighter)!=null?fighter:healer;assert until(40,()->in(kept)!=null||in(PhantomPersons.other(kept))!=null);
        Db.broken=true;live(300,false);Db.broken=false;live(300,false);

        // Общий квест не закончен, и друг в игре: нужен тот, кто его взял.
        for(String who:new String[]{healer,fighter}){
            steps(800);PhantomQuestTogether.friend.put(who,snow.id);Db.vars(M()._hunters.get(who).id).put("L2HubQuestTogether",String.valueOf(snow.id));M().forgetOffline(who);
            assert until(800,()->in(who)!=null):who+" не пришёл доделывать квест";
            for(int i=0;i<2500;i++){step();assert in(PhantomPersons.other(who))==null:"квест — у "+who;}
            PhantomQuestTogether.friend.clear();in(who).vars.map.remove("L2HubQuestTogether");Db.vars(M()._hunters.get(who).id).remove("L2HubQuestTogether");M().forgetOffline(who);
        }

        // Герой ушёл насовсем: играет оставшийся, и пара та же после перезапуска. Ушли оба — на их место новый человек.
        final String lost=people.keySet().stream().filter(n->!n.equals(fighter)).findFirst().get(),left=people.get(lost);
        PhantomLifecycle.gone.add(lost);
        assert until(400,()->in(left)!=null);for(int i=0;i<9000;i++){step();assert in(lost)==null&&in(left)!=null;}
        restart();steps(30);assert PhantomPersons.person(left).equals(lost)&&in(left)!=null&&in(lost)==null;
        PhantomLifecycle.gone.add(left);steps(100);
        final Map<String,String> after=twins();
        assert after.size()==6&&!after.containsKey(lost)&&!after.containsValue(left):after;
        for(var e:people.entrySet())if(!e.getKey().equals(lost))assert after.get(e.getKey()).equals(e.getValue()):"остальные те же";

        // Сброс героя: персонажа удалили и создали заново — он берёт память у второго, а не наоборот.
        if(in(healer)!=null){friend(in(healer),rain);relog(rain,healer,fighter);}
        friend(in(fighter),rain);Db.wipe(M()._hunters.get(healer));M()._hunters.get(healer).playedLoaded=false;R.forget();
        relog(rain,fighter,healer);assert R.isFriend(in(healer),rain);
        Db.wipe(M()._hunters.get(healer));in(healer).vars.map.clear();R.forget();M()._hunters.get(healer).playedLoaded=false;
        relog2(healer,fighter);assert R.isFriend(in(fighter),rain):"пустая память сброшенного героя не стирает память второго";

        // Меньше пар: играют первые. Выключили: каждый снова сам по себе.
        steps(10);PhantomHuntersConfig.HUNTER_PERSON_COUNT=2;steps(2);assert twins().size()==2&&Db.globals.size()>=6;
        PhantomHuntersConfig.HUNTER_PERSONS=false;steps(100);
        assert twins().isEmpty();
        for(Hunter h:M()._hunters.values())assert h.template.getSocial()==h.template._social&&h.template.getRisk()==h.template._risk;
        for(Hunter h:M()._hunters.values())assert h.reserve||PhantomLifecycle.gone.contains(h.template.name)||h.player!=null:h.template.name;
        // Включили снова: пары прежние.
        PhantomHuntersConfig.HUNTER_PERSON_COUNT=6;PhantomHuntersConfig.HUNTER_PERSONS=true;steps(3);assert twins().equals(after);
        // Пар больше, чем полезных героев: заняты все, кроме секретного, запасного и ушедших; прежние пары на месте.
        PhantomHuntersConfig.HUNTER_PERSON_COUNT=200;steps(70);
        final Map<String,String> many=twins();assert many.entrySet().containsAll(after.entrySet());
        for(Hunter h:M()._hunters.values())if(PhantomPersonModel.Kind.of(h.template)!=PhantomPersonModel.Kind.FIGHTER)
            assert many.containsValue(h.template.name)==!(h.reserve||h.template.isReaper()||PhantomLifecycle.gone.contains(h.template.name)):h.template.name;
        live(300,false);

        // Вечер консты ждёт своего героя и без живых в мире: играл сменой другой — перезайдёт.
        M()._realPlayers=0;int evenings=0;
        for(var pair:many.entrySet())for(String[] w:new String[][]{{pair.getKey(),pair.getValue()},{pair.getValue(),pair.getKey()}}){
            if(PhantomLifecycle.gone.contains(w[0])||PhantomLifecycle.gone.contains(w[1])||!until(9000,()->in(w[1])!=null)||evenings++>=8)continue;
            steps(40);if(in(w[1])==null)continue;
            PhantomConsta.evening.add(w[0]);assert until(300,()->in(w[0])!=null):w[0]+" не пришёл к своей консте";
            for(int i=0;i<1500;i++){step();assert in(w[1])==null:"вечер консты — у "+w[0];}
            PhantomConsta.evening.clear();
        }
        assert evenings>=8:evenings;
    }
    static Player fighterOf(String n){return in(n);}
    static void relog2(String from,String to){assert until(12000,()->in(to)!=null);}
}
class PhantomTemplate {
    enum Role {HEALER,BUFFER,TANK,DAMAGE}
    final String name;final Role role;final int start;final boolean female;final float _social,_temper,_risk;volatile PhantomTemplate _person;
    PhantomTemplate(String n,Role r,int s,boolean f,int i){name=n;role=r;start=s;female=f;_social=i;_temper=i*2;_risk=i%2==0?0.5f:1.5f;}
    String getName(){return name;}Role getRole(){return role;}int getStartClassId(){return start;}boolean isFemale(){return female;}boolean isReaper(){return name.equals("Secret");}boolean isHunter(){return true;}
/*TEMPLATE*/
}
enum Phase {HUNT,TOWN}
class Hunter {
    final PhantomTemplate template;final boolean reserve;int id;
    volatile boolean scheduled=true;boolean switching,storeOpen,fight;Object shop,townStop,shopping,townTask,gatekeeperSpot,partyAsk,choice;int eventNpcId,recruiterId;Phase phase=Phase.HUNT;
    Player player;long played,stuckUntil;boolean playedLoaded,taken;
    Hunter(PhantomTemplate t,boolean r,int i){template=t;reserve=r;id=i;}
    boolean spare(){return reserve;}
    String ask(){return switch(PhantomPersonModel.Kind.of(template)){case HEALER->"хилом";case BUFFER->"баффом";case DWARF->"гномом";case TANK->"танком";default->"основой";};}
}
class PhantomHunterManager {
    static final String PLAYED_VARIABLE="L2HubPlayed",GRUDGE_VARIABLE="L2HubGrudges";
    static final PhantomHunterManager ONE=new PhantomHunterManager();static PhantomHunterManager getInstance(){return ONE;}
    Map<String,Hunter> _hunters=new LinkedHashMap<>(){
        private final Map<String,Hunter> low=new HashMap<>();
        public Hunter put(String key,Hunter h){low.put(key.toLowerCase(),h);return super.put(key,h);}
        public Hunter get(Object key){final Hunter h=super.get(key);return h!=null?h:low.get(((String)key).toLowerCase());}
    };
    int _realPlayers;
    PhantomHunterManager(){
        int id=100;
        for(int i=1;i<=24;i++)add(new PhantomTemplate(String.format("F%02d",i),PhantomTemplate.Role.DAMAGE,0,i%2==0,i),false,id++);
        final var roles=new PhantomTemplate.Role[]{PhantomTemplate.Role.HEALER,PhantomTemplate.Role.BUFFER,PhantomTemplate.Role.TANK,PhantomTemplate.Role.DAMAGE};
        for(int i=0;i<16;i++)add(new PhantomTemplate("T"+(char)('a'+i),roles[i%4],i%4==3?53:10,i/4%2==0,40+i),false,id++);
        add(new PhantomTemplate("Secret",PhantomTemplate.Role.HEALER,10,true,90),false,id++);
        add(new PhantomTemplate("Spare",PhantomTemplate.Role.HEALER,10,false,91),true,id++);
    }
    void add(PhantomTemplate t,boolean reserve,int id){_hunters.put(t.name,new Hunter(t,reserve,id));}
    void reverse(){final var all=new ArrayList<>(_hunters.values());Collections.reverse(all);_hunters.clear();for(Hunter h:all)_hunters.put(h.template.name,h);}
    PhantomPersons.Roster roster(){return _roster;}
    void forgetOffline(String name){try{final var f=PhantomPersons.class.getDeclaredField("_offline");f.setAccessible(true);((Map<?,?>)f.get(PhantomPersons.getInstance())).remove(name);}catch(Exception e){throw new AssertionError(e);}}
    double playedHours(Player p){final Hunter h=_hunters.get(p.name);if(h==null)return 0;if(!h.playedLoaded){h.played=p.vars.getLong(PLAYED_VARIABLE,0)*1000;h.playedLoaded=true;}return h.played/3600000.0;}
    void leave(Hunter h){h.player.vars.set(PLAYED_VARIABLE,h.played/1000);final var row=Db.vars(h.id);row.clear();h.player.vars.map.forEach((k,v)->row.put(k,String.valueOf(v)));h.player=null;}
    void tick(){
        control(Check.now);
        for(Hunter h:_hunters.values()){
            if(h.player==null){
                if(h.scheduled&&!h.reserve&&PhantomPersons.mayEnter(h.template.name)){
                    if(h.taken){h.stuckUntil=Check.now+7200000;continue;}
                    Db.names.put(h.template.name,h.id);h.player=new Player(h.id,h.template.name,true);h.player.vars.map.putAll(Db.vars(h.id));h.player.friends.addAll(Db.friends.getOrDefault(h.id,Set.of()));h.player.female=h.template.female;
                    PhantomRelations.getInstance().forget();playedHours(h.player);PhantomPersons.getInstance().onEnter(h.player);
                }
                continue;
            }
            playedHours(h.player);h.played+=10_000;
            if(!h.scheduled&&mayLeave(h,h.player))leave(h);
        }
    }
    /** По расписанию из пати пешек уходят, живого не бросают. */
    boolean mayLeave(Hunter h,Player p){return !h.fight&&!(p.party instanceof Player q&&!q.bot);}
    boolean inNearTest(Hunter h){return false;}
    void control(long now){
        final boolean rhythm=PhantomDayCycle.enabled(),absences=PhantomHuntersConfig.HUNTER_ABSENCES;
/*MANAGER*/
}
class Vars {
    final Map<String,Object> map=new ConcurrentHashMap<>();int id;boolean changed;static boolean failing;static int saves;
    boolean hasChanges(){return changed;}
    boolean saveNow(){if(!changed)return false;if(failing)throw new RuntimeException("off");saves++;changed=false;map.forEach((k,v)->Db.vars(id).put(k,String.valueOf(v)));return true;}
    void set(String k,Object v){map.put(k,v);changed=true;}String getString(String k,String d){final Object v=map.get(k);return v==null?d:String.valueOf(v);}
    long getLong(String k,long d){final Object v=map.get(k);return v==null?d:Long.parseLong(String.valueOf(v));}
}
class Player {
    final int id;final String name;final boolean bot;final Vars vars=new Vars();Object party;boolean teleporting,store,olympiad,order,siege,female;
    final Set<Integer> friends=new HashSet<>();
    Player(int i,String n,boolean b){id=i;name=n;bot=b;vars.id=i;}
    int getObjectId(){return id;}String getName(){return name;}Vars getVariables(){return vars;}Set<Integer> getFriendList(){return friends;}
    boolean isOnline(){return true;}boolean isDead(){return false;}boolean isInOfflineMode(){return bot;}Object getClan(){return null;}
    boolean isInParty(){return party!=null;}boolean isTeleporting(){return teleporting;}boolean isInStoreMode(){return store;}boolean isInOlympiadMode(){return olympiad;}
    Player getAppearance(){return this;}boolean isFemale(){return female;}
}
class PhantomOutcast {static PhantomOutcast getInstance(){return new PhantomOutcast();}static boolean child(PhantomTemplate t){return false;}boolean mayPlay(long now){return true;}}
class PhantomHuntersConfig {
    static boolean HUNTER_PERSONS,DAILY_RHYTHM,HUNTER_ABSENCES,HUNTER_RELATIONS=true;static int HUNTER_PERSON_COUNT=6,DAILY_RHYTHM_STRENGTH=100,DAILY_RHYTHM_SHIFT;
    static int HUNTER_ABSENCE_CHANCE=60,HUNTER_ABSENCE_DAYS_MIN=3,HUNTER_ABSENCE_DAYS_MAX=10,HUNTER_RELATION_HALF_LIFE=48,HUNTER_RELATION_ENEMY=3;
}
class PhantomsConfig {static String PHANTOM_ACCOUNT="bots";}
class World {
    static final Map<Integer,Player> living=new LinkedHashMap<>();static Player add(Player p){living.put(p.id,p);return p;}
    static Player getPlayer(int id){return living.get(id);}static Collection<Player> getPlayers(){return living.values();}
}
class GlobalVariablesManager extends Vars {
    static Map<String,Object> vars=new ConcurrentHashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
    void set(String k,Object v){vars.put(k,v);}String getString(String k,String d){final Object v=vars.get(k);return v==null?d:String.valueOf(v);}
    long getLong(String k,long d){final Object v=vars.get(k);return v==null?d:Long.parseLong(String.valueOf(v));}Map<String,Object> getSet(){return vars;}
}
class PhantomManager {
    static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.bot;}
    Player getPhantom(PhantomTemplate t){return PhantomHunterManager.ONE._hunters.get(t.name).player;}
}
class PhantomData {
    static PhantomData getInstance(){return new PhantomData();}
    PhantomTemplate getTemplate(String n){final Hunter h=PhantomHunterManager.ONE._hunters.get(n);return h==null?null:h.template;}PhantomTemplate getReaper(){return getTemplate("Secret");}
}
class PhantomLifecycle {static final Set<String> gone=new HashSet<>();static PhantomLifecycle getInstance(){return new PhantomLifecycle();}boolean retired(String n){return gone.contains(n);}}
class PhantomConsta {static final Set<String> evening=new HashSet<>();static boolean due(String n,long now){return evening.contains(n);}}
class PhantomMeetings {static final Set<String> soon=new HashSet<>();static boolean due(String n,long now){return soon.contains(n);}}
class PhantomPact {static final Map<String,Integer> friend=new HashMap<>();static boolean waitsOnline(String n,int except){final Integer id=friend.get(n);return id!=null&&id!=except&&World.getPlayer(id)!=null;}}
class PhantomQuestTogether {static final String DEAL="L2HubQuestTogether";static final Map<String,Integer> friend=new HashMap<>();static boolean waitsOnline(Player hero,String saved,int except,long now){final Integer id=hero!=null?friend.get(hero.getName()):saved.isEmpty()?null:Integer.valueOf(saved);return id!=null&&id!=except&&World.getPlayer(id)!=null;}}
class PhantomPromises {
    static final String VARIABLE="L2HubPromises";static final Map<String,Integer> open=new HashMap<>();static PhantomPromises getInstance(){return new PhantomPromises();}
    boolean waitsOnline(String stored,int except){return stored.equals("open");}
}
class PhantomOfflineWorld {static final String PAID="L2HubWorldDownPaid";}
class PhantomWorldTime {static final String DOWN_TOTAL="L2HubWorldDown";}
class PhantomInitiative {
    static final String SOCIAL_VARIABLE="L2HubSocial";static PhantomInitiative getInstance(){return new PhantomInitiative();}
    static boolean ignored(Player h,int id){return false;}boolean mayAddress(Player h,Player p,long t){return true;}Runnable book(Player h,Player p,long t){return ()->{};}
}
class PhantomCraftOrders {static boolean pending(Player p){return p.order;}}
class PhantomSiege {static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return p.siege;}}
class PhantomFort {static PhantomFort getInstance(){return new PhantomFort();}boolean expects(String n){return false;}}
class PhantomSpeech {static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomChat {
    static final List<String> said=new ArrayList<>();static PhantomChat getInstance(){return new PhantomChat();}
    void hunterEvent(Player h,Player p,String kind,String what,String line,long gap,boolean whisper){assert whisper&&!line.isBlank()&&!line.contains("%");said.add(kind+":"+p.name);}
}
class ThreadPool {
    static final List<Object[]> tasks=new ArrayList<>();static void schedule(Runnable r,long delay){tasks.add(new Object[]{Check.now+delay,r});}
    static void run(){for(Object[] t:new ArrayList<>(tasks))if((long)t[0]<=Check.now){tasks.remove(t);((Runnable)t[1]).run();}}
}
class Rnd {static final Random random=new Random(7);static boolean low;static int get(int n){return low?0:random.nextInt(n);}static int get(int a,int b){return a+random.nextInt(b-a+1);}}
class DatabaseFactory {static Connection getConnection() throws SQLException{if(Db.broken)throw new SQLException("off");return Db.open();}}
class Db {
    static final Map<String,Object> globals=new ConcurrentHashMap<>();static final Map<String,Integer> names=new HashMap<>();static final Map<Integer,Map<String,String>> vars=new HashMap<>();static final Map<Integer,Set<Integer>> friends=new HashMap<>();static boolean broken;
    static Map<String,String> vars(int id){return vars.computeIfAbsent(id,k->new ConcurrentHashMap<>());}
    static void wipe(Hunter h){vars.remove(h.id);}
    static Connection open(){return fake(Connection.class,(m,a)->m.equals("prepareStatement")?statement((String)a[0]):null);}
    static PreparedStatement statement(String sql){
        final Object[] in=new Object[3];
        return fake(PreparedStatement.class,(m,a)->{
            if(m.startsWith("set"))in[(int)a[0]]=a[1];
            if(m.equals("execute")){assert sql.startsWith("REPLACE INTO global_variables")&&((String)in[2]).length()<=255;globals.put((String)in[1],in[2]);return true;}
            if(m.equals("executeQuery")){
                final List<Map<String,Object>> rows=new ArrayList<>();
                if(sql.contains("FROM characters ")){assert in[2].equals("bots");final Integer id=names.get(in[1]);if(id!=null)rows.add(Map.of("charId",id));}
                else if(sql.contains("character_variables"))vars((int)in[1]).forEach((k,v)->rows.add(Map.of("var",k,"val",v)));
                else{assert sql.contains("character_friends");friends.getOrDefault(in[1],Set.of()).forEach(id->rows.add(Map.of("friendId",id)));}
                final int[] at={-1};
                return fake(ResultSet.class,(m2,a2)->m2.equals("next")?++at[0]<rows.size():m2.equals("close")?null:rows.get(at[0]).get(a2[0]));
            }
            return null;
        });
    }
    interface Call {Object on(String method,Object[] args);}
    static <T> T fake(Class<T> type,Call call){return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->call.on(m.getName(),a)));}
}
"""


if __name__ == "__main__":
    unittest.main()
