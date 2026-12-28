# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Аудит 2026-12-27: красный на празднике, убитый наставник, мечты и чужие, жизненный цикл после сбоя и сброса, учёт расхода мозгов."""
import errno
import io
import json
import os
import tempfile
import threading
import unittest
from collections import Counter, deque
from pathlib import Path
from unittest.mock import Mock, patch

from l2hub import brain
from tests import test_dreams, test_olympiad_season
from tests.test_audit_clans import taken, text
from tests.test_free_buffs import JAVA, java, method
from tests.test_hunter_market_chat import run_java

HAS_JDK = (JAVA / "javac.exe").exists() or (JAVA / "javac").exists()


def stand(source, scenario):
    """Те же заглушки, что у соседнего теста, свой сценарий."""
    head = source[:source.index("    public static void main(")]
    return head + "    public static void main(String[] a)throws Exception{" + scenario + "}\n}\n" + source[source.index("\nclass Player {"):]


@unittest.skipUnless(HAS_JDK, "нет JDK")
class AuditMindTest(unittest.TestCase):
    def test_red_and_called_do_not_go_to_a_tradition(self):
        java("RedGuest", """
import java.util.*;import java.util.concurrent.*;
class Location{final int x,y;Location(int a,int b,int c){x=a;y=b;}}
class Player{final int id;boolean red;int x;String tele="";Player(int i){id=i;}int getObjectId(){return id;}String getName(){return "P"+id;}int getLevel(){return 40;}boolean isOnline(){return true;}boolean isDead(){return false;}boolean isInParty(){return false;}boolean isInStoreMode(){return false;}boolean isTeleporting(){return false;}boolean isInDuel(){return false;}
boolean isInCombat(){return false;}int getPvpFlag(){return 0;}Object getTarget(){return null;}boolean isAutoPlaying(){return false;}double calculateDistance2D(Location l){return Math.abs(l.x-x);}boolean isSitting(){return false;}void standUp(){}boolean isMoving(){return false;}void setRunning(){}Player getAI(){return this;}void setIntentionActive(){}void teleToLocation(Location l,boolean r){x=l.x;tele+="t";}}
class AutoPlayTaskManager{static AutoPlayTaskManager getInstance(){return null;}void stopAutoPlay(Player p){}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return true;}boolean isSecret(Player p){return false;}}
class PhantomRed{static boolean is(Player p){return p.red;}}
class PhantomMeetings{static boolean goes(String n,long t){return false;}}
class PhantomOutcast{static PhantomOutcast getInstance(){return new PhantomOutcast();}boolean plays(Player p){return false;}}
class PhantomEvents{enum Drive{NONE,FIGHTS,DONE}static PhantomEvents getInstance(){return new PhantomEvents();}boolean isBusy(Player p){return false;}}
class PhantomOlympiad{static PhantomOlympiad getInstance(){return new PhantomOlympiad();}boolean isBusy(Player p){return false;}}
class PhantomRaid{static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;}}
class PhantomHunterManager{static void runTo(Player p,Location l){}}
class PhantomTraditions{static final int LEVEL_MIN=20,STAND=150,WALK=3000;static final long FIGHT_GRACE=30000;
static class Call{int x=9000,y,z;long until,fight;boolean came;}final Map<Integer,Call> _calls=new ConcurrentHashMap<>();
""" + taken("Traditions", "private static boolean fits(", "PhantomEvents.Drive drive(") + """
}
public class RedGuest{public static void main(String[] a){var FIGHTS=PhantomEvents.Drive.FIGHTS;var NONE=PhantomEvents.Drive.NONE;var t=new PhantomTraditions();
Player p=new Player(1);var call=new PhantomTraditions.Call();call.until=100;t._calls.put(1,call);
p.red=true;assert !PhantomTraditions.fits(p)&&t.drive(p,1,false)==NONE&&p.tele.isEmpty():"красного к страже не ведём";
p.red=false;assert PhantomTraditions.fits(p)&&t.drive(p,2,true)==NONE&&p.tele.isEmpty():"его ждёт живой";
assert t.drive(p,3,false)==FIGHTS&&p.tele.equals("t");
p.red=true;assert t.drive(p,4,false)==NONE&&t.drive(p,100,false)==NONE&&t._calls.isEmpty():"покраснел на месте — отпустили";}}
""")
        flag = "(hunter.phase == Phase.RECRUIT) || (hunter.phase == Phase.CURSED) || (hunter.enemyId != 0)"
        self.assertIn(f"PhantomTraditions.getInstance().drive(player, now, {flag});", text("HunterManager"))

    def test_revived_mentor_still_has_his_lesson(self):
        java("Lessons", """
import java.util.*;import java.util.concurrent.*;import java.util.logging.*;
class Location{Location(int x,int y,int z){}}
class PhantomTemplate{}
class Player{final int id;final String n;boolean online=true,dead;Object party;int level=15;Player(int i,String s){id=i;n=s;}int getObjectId(){return id;}String getName(){return n;}boolean isOnline(){return online;}boolean isDead(){return dead;}boolean isInParty(){return party!=null;}Object getParty(){return party;}int getLevel(){return level;}int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}
double calculateDistance3D(Player p){return 0;}boolean isMoving(){return false;}void stopMove(Object o){}Player getAI(){return this;}void setIntentionIdle(){}}
class PhantomHuntersConfig{static int HUNTER_MENTORS_NOVICE_LEVEL=20;}
class PhantomHunterManager{static void runTo(Player p,Location l){}}
class PhantomFavors{static PhantomFavors getInstance(){return new PhantomFavors();}void unfreeze(Player p){}}
class PhantomCompanionManager{static int owner;static List<Boolean> released=new ArrayList<>();static Player mentor;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean isCompanion(PhantomTemplate t){return owner!=0;}int ownerId(Player p){return owner;}void release(PhantomTemplate t,boolean quiet){owner=0;mentor.party=null;released.add(quiet);}}
class PhantomMentors{static final Logger LOGGER=Logger.getLogger("t");static final int NEAR=150;static final long RUN_MAX=40000;enum Stage{RUN,TALK,BUFF,ASK,PARTY}
static class Lesson{Player mentor,novice;PhantomTemplate template=new PhantomTemplate();Stage stage=Stage.PARTY;long since,nextMove,nextBuff,until;ScheduledFuture<?> task;}
final Map<Integer,Lesson> _lessons=new ConcurrentHashMap<>();void talk(Lesson l,long n){}boolean buffs(Lesson l,long n){return false;}void ask(Lesson l,long n){}
""" + taken("Mentors", "boolean isMentor(", "private void step(", "private void end(") + """
Lesson begin(Stage stage){Lesson l=new Lesson();l.mentor=new Player(1,"Old");l.novice=new Player(2,"New");l.mentor.party=l.novice.party="party";l.stage=stage;l.until=System.currentTimeMillis()+60000;_lessons.put(1,l);PhantomCompanionManager.owner=2;PhantomCompanionManager.mentor=l.mentor;PhantomCompanionManager.released.clear();return l;}
}
public class Lessons{public static void main(String[] a){PhantomMentors.LOGGER.setLevel(Level.OFF);var m=new PhantomMentors();var released=PhantomCompanionManager.released;
var l=m.begin(PhantomMentors.Stage.PARTY);l.mentor.dead=true;m.step(l);assert m.isMentor(l.mentor)&&released.isEmpty():"убитого ждём";
l.until=0;m.step(l);assert m.isMentor(l.mentor)&&released.isEmpty():"мёртвый не прощается";
l.mentor.dead=false;m.step(l);assert !m.isMentor(l.mentor)&&released.equals(List.of(false))&&l.mentor.party==null:"подняли, срок вышел — ушёл";
l=m.begin(PhantomMentors.Stage.PARTY);l.novice.online=false;m.step(l);assert m._lessons.isEmpty()&&released.equals(List.of(true)):"новичок вылетел — напарником не остаётся";
l=m.begin(PhantomMentors.Stage.PARTY);l.mentor.party=null;PhantomCompanionManager.owner=0;m.step(l);assert m._lessons.isEmpty()&&released.isEmpty():"не дождался реса — отпустили без нас";
l=m.begin(PhantomMentors.Stage.TALK);l.mentor.dead=true;m.step(l);assert m._lessons.isEmpty()&&released.isEmpty():"до пати урок со смертью кончается";}}
""")

    def test_rod_is_not_a_broken_weapon(self):
        run_java(self, stand(test_dreams.ENGINE, """
        Logger.getLogger("PhantomDreams").setLevel(Level.OFF);PhantomHuntersConfig.HUNTER_DREAMS=true;
        final Player pine=new Player(1,"Pine");pine.weapon.enchant=8;put("Pine",PhantomDreamModel.Kind.ENCHANT,10,408);final Item own=pine.weapon,rod=new Item(4,0);rod.rod=true;
        final var next=(Map<?,?>)field(PhantomDreams.getInstance(),"_next");
        look(pine);final Object at=next.get("Pine");
        pine.weapon=rod;look(pine);pine.weapon=own;PhantomFishing.busy=true;look(pine);PhantomFishing.busy=false;pine.weapon=new Item(4,0);pine.bow=77;look(pine);pine.bow=0;pine.cursed=true;look(pine);pine.cursed=false;
        assert PhantomGlobals.saves==0&&next.get("Pine").equals(at)&&PhantomBiography.log.isEmpty():PhantomBiography.log;
        // Удочку взял уже после того, как попал в проход.
        pine.weapon=rod;final var review=PhantomDreams.class.getDeclaredMethod("review",List.class);review.setAccessible(true);review.invoke(PhantomDreams.getInstance(),List.of(pine));assert PhantomGlobals.saves==0;
        pine.weapon=own;look(pine);assert PhantomGlobals.saves==0&&!next.get("Pine").equals(at):"вернул своё — осмотр сразу, срыва нет";
        pine.weapon=new Item(4,0);look(pine);assert PhantomBiography.log.size()==1:"сломал по-настоящему";
        """) + test_dreams.dreams_source() + test_dreams.body(test_dreams.source("DreamModel")))

    def test_dream_is_for_those_he_knows(self):
        run_java(self, stand(test_dreams.ENGINE, """
        Logger.getLogger("PhantomDreams").setLevel(Level.OFF);PhantomHuntersConfig.HUNTER_DREAMS=true;
        final Player pine=new Player(1,"Pine"),me=new Player(99,"Me");put("Pine",PhantomDreamModel.Kind.ENCHANT,10,400);
        PhantomRelations.friend=false;final String joke=ask(pine);assert !joke.contains("заточ")&&joke.equals(PhantomDreams.joke()):joke;
        final var sb=new StringBuilder();PhantomDreams.getInstance().json(sb,pine,me);assert sb.toString().equals("\\"dreamSecret\\":true,"):sb;
        PhantomRelations.good=1;assert ask(pine).startsWith("Мечта — оружие");PhantomRelations.enemy=true;assert ask(pine).equals(joke):"врагу — нет";PhantomRelations.enemy=false;PhantomRelations.good=0;
        pine.party=me.party="party";assert PhantomDreams.confides(pine,me);me.party="other";assert !PhantomDreams.confides(pine,me);
        pine.clan=me.clan=new Clan(3);assert PhantomDreams.confides(pine,me);me.clan=null;assert !PhantomDreams.confides(pine,me);
        PhantomConsta.one=new PhantomConstaModel.Consta();assert !PhantomDreams.confides(pine,me);PhantomConsta.one.with=99;assert PhantomDreams.confides(pine,me);PhantomConsta.one=null;
        // Сброс приходит с именами в нижнем регистре.
        PhantomDreams.getInstance().onReset(List.of("pine"));assert !GlobalVariablesManager.vars.containsKey("L2HubDream_Pine");
        PhantomSpeech.en=true;assert !PhantomDreams.joke().equals(joke);
        """) + test_dreams.dreams_source() + test_dreams.body(test_dreams.source("DreamModel")))
        run_java(self, stand(test_olympiad_season.BRIDGE, """
        Logger.getLogger("PhantomHeroDream").setLevel(Level.OFF);PhantomHuntersConfig.HUNTER_HERO_DREAM=true;PhantomDreams.known=false;
        final Player pine=new Player(1,"Pine",true),snow=new Player(7,"Snow",false),rain=new Player(8,"Rain",false);d=PhantomHeroDream.getInstance();fight(pine,snow,false,true);
        PhantomHeroDream.onWhisper(rain,pine,"мечта");assert PhantomCompanionManager.last.equals("шутка"):PhantomCompanionManager.last;
        PhantomHeroDream.onWhisper(snow,pine,"мечта");assert PhantomCompanionManager.last.contains("тебе я ещё должен реванш"):PhantomCompanionManager.last;
        final var sb=new StringBuilder();d.json(sb,pine,rain);assert sb.toString().equals("\\"dreamSecret\\":true,"):sb;d.json(sb,pine,snow);assert sb.toString().contains("\\"you\\":true"):sb;
        d.onReset(List.of("snow"));assert !saved().equals("null");d.onReset(List.of("pine"));assert saved().equals("null")&&d.rival(pine)==null;
        fight(pine,snow,false,true);d.onReset(null);assert saved().equals("null");
        """) + test_olympiad_season.dream_source() + "".join(test_olympiad_season.body(test_olympiad_season.source(x)) for x in ("HeroDreamModel", "OlympiadQueueModel")))

    def test_life_survives_a_crash_and_not_a_reset(self):
        model = text("LifecycleModel")
        java("Lives", """
import java.util.*;import java.util.concurrent.*;import java.util.function.*;import java.util.logging.*;import java.nio.file.*;import java.nio.charset.StandardCharsets;import java.io.IOException;
""" + model[model.index("final class PhantomLifecycleModel"):] + """
class Player{int getLevel(){return 40;}Player getAppearance(){return this;}boolean isFemale(){return false;}}
class World{static Player getPlayer(String n){return null;}}
class CharInfoTable{static Set<String> made=new HashSet<>();static CharInfoTable getInstance(){return new CharInfoTable();}int getIdByName(String n){return made.contains(n)?1:0;}}
class PhantomHuntersConfig{static int HUNTERS_MAX,HUNTER_LIFECYCLE_NEW_PER_DAY=3,HUNTER_LIFECYCLE_MAX_NEW_PER_DAY=4;static boolean live=true;}
class PhantomTemplate{final boolean r;PhantomTemplate(boolean b){r=b;}boolean isReserve(){return r;}}
class PhantomData{static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return new PhantomTemplate(n.startsWith("New"));}}
class PhantomPact{static boolean waits(String n){return false;}}class PhantomConsta{static boolean waits(String n){return false;}}class PhantomMeetings{static boolean waits(String n){return false;}}
class PhantomNews{static void post(String a,String b,String c,Player p){}}
class ThreadPool{static void execute(Runnable r){r.run();}}
class PhantomDayCycle{static long day(long t){return 19;}}class PhantomWorldTime{static long now(){return 0;}}
class GlobalVariablesManager{static Map<String,Object> vars=new ConcurrentHashMap<>();static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}Map<String,Object> getSet(){return vars;}void set(String k,Object v){vars.put(k,String.valueOf(v));}void remove(String k){vars.remove(k);}String getString(String k,String d){return String.valueOf(vars.getOrDefault(k,d));}long getLong(String k,long d){return vars.containsKey(k)?Long.parseLong(getString(k,"")):d;}}
class PhantomGlobals{static Map<String,Object> base=new HashMap<>();static int saves;static boolean save(String... names){saves++;for(String n:names){final Object v=GlobalVariablesManager.vars.get(n);if(v==null)base.remove(n);else base.put(n,v);}return true;}}
class PhantomLifecycle{static final Logger LOGGER=Logger.getLogger("t");static final String VARIABLE="L2HubLife_",DAY_VARIABLE="L2HubLifeDay",SHADOW_FILE="shadow.txt",SHADOW_DAY="#day";
final Map<String,Life> _shadow=new ConcurrentHashMap<>();boolean _shadowLoaded,_shadowDirty;final Map<Integer,Player> _capped=new ConcurrentHashMap<>();final Set<String> _broken=ConcurrentHashMap.newKeySet(),_existing=ConcurrentHashMap.newKeySet();int _lastSeats;
static int maxLevel(){return 85;}static boolean live(){return PhantomHuntersConfig.live;}static boolean en(){return false;}static void append(String s){}
""".replace("Life>", "PhantomLifecycleModel.Life>") + lifecycle() + """
}
public class Lives{
static PhantomLifecycleModel.Life life(String n){return PhantomLifecycleModel.decode(GlobalVariablesManager.getInstance().getString("L2HubLife_"+n,""));}
public static void main(String[] a)throws Exception{PhantomLifecycle.LOGGER.setLevel(Level.OFF);final var life=new PhantomLifecycle();final List<String> table=new ArrayList<>(List.of("Ash","Elm","Oak"));for(int i=0;i<20;i++)table.add("New"+i);
final var ripe=new PhantomLifecycleModel.Life(PhantomLifecycleModel.Kind.REGULAR,20,1,400,1,1,-1,false,false);
for(String n:List.of("Ash","Elm","Oak"))life.put(n,ripe);PhantomGlobals.base.putAll(GlobalVariablesManager.vars);
int day=10;for(;day<20;day++)life.direct(day,table,85,false);
final List<String> joined=new ArrayList<>();for(String n:table)if(life(n)!=null&&life(n).newcomer()&&life(n).active())joined.add(n);
assert joined.size()>1&&!life("Ash").active():joined;
// Сервер убит: в памяти то, что было в базе. Решённое сегодня на месте.
final Map<String,Object> before=new HashMap<>(GlobalVariablesManager.vars);GlobalVariablesManager.vars.clear();GlobalVariablesManager.vars.putAll(PhantomGlobals.base);assert before.equals(GlobalVariablesManager.vars):"в базе нет решений дня";
// Сброс двоих: их жизнь забыта, остальные при своём; имена приходят в нижнем регистре.
life._existing.addAll(List.of("New7","New8"));life.onReset(List.of("ash","new7"));
assert life("Ash")==null&&life("Elm")!=null&&life._existing.equals(Set.of("New8"))&&!PhantomGlobals.base.containsKey("L2HubLife_Ash")&&life.directedDay()==19;
// Новичок нового поколения занимает место ушедшего: сброшенный начинает на нём же, иначе в мир больше не войдёт.
final String novice=joined.stream().filter(n->!n.equalsIgnoreCase("new7")).findFirst().get();life.put(novice,new PhantomLifecycleModel.Life(PhantomLifecycleModel.Kind.REGULAR,20,1,400,1,1,-1,true,false));
life.onReset(List.of(novice.toLowerCase()));assert life(novice)!=null&&life(novice).newcomer()&&life(novice).active()&&life(novice).played()==0&&PhantomGlobals.base.containsKey("L2HubLife_"+novice):life(novice);
Files.writeString(Path.of("shadow.txt"),"#day="+PhantomLifecycleModel.encode(ripe)+"\\nElm="+PhantomLifecycleModel.encode(ripe)+"\\nOak="+PhantomLifecycleModel.encode(ripe)+"\\n");life._shadowLoaded=false;
life.onReset(List.of("elm"));final String kept=Files.readString(Path.of("shadow.txt"));assert kept.contains("#day=")&&kept.contains("Oak=")&&!kept.contains("Elm="):kept;
life.onReset(null);assert GlobalVariablesManager.vars.isEmpty()&&PhantomGlobals.base.isEmpty()&&Files.readString(Path.of("shadow.txt")).isEmpty()&&life.directedDay()==Long.MIN_VALUE;
// Тень мира не меняет и базу не трогает.
final int saves=PhantomGlobals.saves;PhantomHuntersConfig.live=false;life.direct(20,table,85,true);assert PhantomGlobals.saves==saves&&GlobalVariablesManager.vars.isEmpty();}}
""")

    def test_reset_forgets_everything_of_the_old_character(self):
        reset = method(text("HunterManager"), "private void reset()")
        for name in ("Consta", "Dreams", "HeroDream", "Pact", "Lifecycle"):
            call = f"Phantom{name}.getInstance().onReset(all ? null : list);"
            self.assertLess(reset.index("resetHunter("), reset.index(call))
        java("Pacts", """
import java.util.*;import java.util.concurrent.*;
class PhantomPact{final Map<String,String> _pacts=new ConcurrentHashMap<>(Map.of("Pine","Rain","Oak","Rain","Elm","Snow"));void end(String n,String why){_pacts.remove(n);}
""" + taken("Pact", "synchronized void onReset(") + """
}
public class Pacts{public static void main(String[] a){var p=new PhantomPact();p.onReset(List.of("pine"));assert p._pacts.keySet().equals(Set.of("Oak","Elm"));p.onReset(null);assert p._pacts.isEmpty();}}
""")


def lifecycle():
    code = taken("Lifecycle", "synchronized void onReset(", "private static Life reborn(", "private void direct(", "private static boolean reserve(", "private static int level(", "private Life get(", "private void put(", "private long directedDay(",
                 "private void setDirectedDay(", "private void loadShadow(", "private void saveShadow(", "private void journal(", "private static String escape(")
    for name in ("Life", "Plan", "Kind"):
        for old, new in ((f"{name} ", f"PhantomLifecycleModel.{name} "), (f"new {name}(", f"new PhantomLifecycleModel.{name}("), (f"<{name},", f"<PhantomLifecycleModel.{name},"), (f", {name}>", f", PhantomLifecycleModel.{name}>"), (f"({name}.", f"(PhantomLifecycleModel.{name}.")):
            code = code.replace(old, new)
    return code.replace("PhantomLifecycleModel.PhantomLifecycleModel.", "PhantomLifecycleModel.")


class AuditBrainTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.usage = Path(tmp.name) / "usage.json"
        self.enterContext(patch.object(brain, "USAGE_FILE", self.usage))
        self.naps = self.enterContext(patch.object(brain.time, "sleep"))

    @staticmethod
    def denied():
        e = PermissionError(errno.EACCES, "Отказано в доступе")
        e.winerror = 5
        return e

    def total(self):
        row, = json.loads(self.usage.read_text(encoding="utf-8"))["days"].values()
        return row["api:m"]

    def test_busy_usage_file_is_tried_again(self):
        brain.record_usage("api", "m", {"prompt_tokens": 5, "completion_tokens": 2})
        real, calls = Path.replace, []

        def busy(path, target):
            calls.append(path.name)
            if len(calls) < 3:
                raise self.denied()
            return real(path, target)
        with patch.object(Path, "replace", busy):
            brain.record_usage("api", "m", {"prompt_tokens": 5, "completion_tokens": 2})
        self.assertEqual(self.total(), {"requests": 2, "in": 10, "out": 4})
        self.assertEqual(len(calls), 3)
        self.assertIn(str(os.getpid()), calls[0])
        self.assertEqual([p.name for p in self.usage.parent.iterdir()], ["usage.json"])

    def test_unreadable_usage_file_is_not_an_empty_one(self):
        brain.record_usage("api", "m", {"prompt_tokens": 5})
        with patch.object(Path, "read_text", side_effect=self.denied()), self.assertRaises(PermissionError):
            brain.record_usage("api", "m", {"prompt_tokens": 5})
        self.assertEqual(self.total()["in"], 5)

    def test_paid_answer_survives_a_failed_record(self):
        b = brain.Brain.__new__(brain.Brain)
        b.tl, b.stats, b.calls, b.echo = threading.local(), Counter(), deque(), False
        b.cfg = {"mode": "api", "model": "m", "baseUrl": "https://example.invalid", "maxTokens": 80, "alphabet": "cyrillic"}
        b.refresh, b._log, b.english, b.key = Mock(), Mock(), lambda: False, lambda: "stub"
        answer = io.BytesIO(json.dumps({"choices": [{"message": {"content": "ку"}}], "usage": {}}).encode())
        with patch.object(brain.urllib.request, "urlopen", return_value=answer), patch.object(brain, "record_usage", side_effect=self.denied()):
            self.assertEqual(b.call_llm([{"role": "user", "content": "hey"}]), "ку")
        self.assertTrue(b.stats["llmOk"])
        self.assertEqual(b.stats["errors"], 0)
        b._log.assert_called_once()

    def test_stranger_gets_a_joke(self):
        self.assertIn("отшутись", brain.secret_dream(True))
        for junk in (None, False, "", 1, {}):
            self.assertEqual(brain.secret_dream(junk), "")


if __name__ == "__main__":
    unittest.main()
