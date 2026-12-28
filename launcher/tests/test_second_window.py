# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Твинк вторым окном (docs/PHANTOMS.md, 4.232)."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
    from .test_party_plan import core as plan
else:
    from test_hunter_market_chat import method, run_java, source
    from test_party_plan import core as plan

ROOT = Path(__file__).resolve().parents[2]


def pure():
    text = source("SecondWindow")
    window = text[text.index("	enum Window"):text.index("	/** Чей твинк")]
    return (window + "private static final int HAS=35;" + method("SecondWindow", "static Window of(") + method("SecondWindow", "static Set<Window> lacks(")).replace("Kind ", "PhantomPartyPlan.Kind ").replace("Kind>", "PhantomPartyPlan.Kind>").replace("Kind.", "PhantomPartyPlan.Kind.").replace("PhantomPartyPlan.PhantomPartyPlan.", "PhantomPartyPlan.")


class SecondWindow(unittest.TestCase):
    def test_who_has_what_and_when(self):
        """У танка бард, у мага старейшина; саппорту второй саппорт ни к чему; зовут, только когда роли нет."""
        run_java(self, "import java.util.*;\npublic class Check{" + plan() + pure() + """
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){var K=PhantomPartyPlan.Kind.class;
is(of(PhantomPartyPlan.Kind.TANK,0,0),Window.DANCER,"танк");is(of(PhantomPartyPlan.Kind.TANK,0,99),Window.ELDER,"танк, реже");is(of(PhantomPartyPlan.Kind.MAGE,0,10),Window.ELDER,"маг");is(of(PhantomPartyPlan.Kind.MAGE,0,99),Window.DANCER,"у мага два на выбор");
is(of(PhantomPartyPlan.Kind.TANK,35,0),null,"второго окна нет");for(var k:List.of(PhantomPartyPlan.Kind.HEALER,PhantomPartyPlan.Kind.ELDER,PhantomPartyPlan.Kind.BUFFER,PhantomPartyPlan.Kind.SHAMAN,PhantomPartyPlan.Kind.BARD))is(of(k,0,0),null,"саппорт "+k);
var two=List.of(PhantomPartyPlan.Kind.WARRIOR,PhantomPartyPlan.Kind.MAGE);var none=EnumSet.noneOf(Window.class);
is(lacks(two,none,false),EnumSet.allOf(Window.class),"двое бойцов: нет никого");
is(lacks(two,none,true),EnumSet.of(Window.DANCER,Window.SINGER,Window.ELDER,Window.BISHOP),"городской баффер: профет ни к чему");
is(lacks(List.of(PhantomPartyPlan.Kind.WARRIOR,PhantomPartyPlan.Kind.HEALER),none,true),none,"один боец: танцора ради него не водят");
is(lacks(List.of(PhantomPartyPlan.Kind.WARRIOR,PhantomPartyPlan.Kind.ARCHER,PhantomPartyPlan.Kind.HEALER,PhantomPartyPlan.Kind.SHAMAN,PhantomPartyPlan.Kind.BARD),EnumSet.of(Window.DANCER),false),EnumSet.of(Window.SINGER,Window.PROPHET),"шаман есть: не хватает певца и профета");
is(lacks(List.of(PhantomPartyPlan.Kind.WARRIOR,PhantomPartyPlan.Kind.HEALER,PhantomPartyPlan.Kind.BUFFER),none,false),EnumSet.of(Window.WARCRYER),"профет есть, варкраера нет");
is(Arrays.stream(Window.values()).filter(Window::visits).toList(),List.of(Window.WARCRYER,Window.PROPHET),"забегают бафферы");is(Arrays.stream(Window.values()).filter(Window::buffsStrangers).toList(),List.of(Window.PROPHET),"чанты — только своей пати");}}""")

    def test_how_long_he_stays(self):
        """Обкастовал — ушёл; мало маны — копит, но не дольше пяти минут; мана между приходами настоящая."""
        text = source("VisitModel")
        run_java(self, "public class Check{" + text[text.index("final class PhantomVisitModel") + len("final class PhantomVisitModel\n{"):text.rindex("}")].replace("\tprivate PhantomVisitModel()\n\t{\n\t}\n", "") + """
static void is(Object got,Object want,String what){if(!Objects.equals(got,want))throw new AssertionError(what+": "+got+" вместо "+want);}
public static void main(String[] a){is(step(1000,1000,true,90),Step.STAY,"кастует");is(step(40000,1000,false,60),Step.STAY,"последний баф ещё летит");is(step(40000,3000,false,60),Step.DONE,"всё висит");is(step(60000,30000,true,10),Step.STAY,"копит ману");is(step(60000,30000,true,60),Step.GIVE_UP,"мана есть, а каст не идёт");is(step(300000,1000,true,10),Step.GIVE_UP,"не дольше пяти минут");
is(needed(4,1),false,"одному не хватает");is(needed(4,2),true,"половине");is(needed(1,1),false,"один — не пачка");is(needed(0,0),false,"никого");
is(mana(200,2000,20,0),200.0,"сразу — с той же");is(mana(200,2000,20,300000),2000.0,"за пять минут накопил сто шагов");is(mana(200,2000,5,300000),700.0,"по пять");is(mana(200,2000,-1,300000),200.0,"не убывает");is(mana(200,2000,20,-5),200.0,"часы назад");}}""")

    def test_visit(self):
        """Обкастовывает живых рядом и уходит; руду покупает хозяин, лишнюю получает назад; пачка отходит или разошлась — уходит сразу."""
        code = "".join(method("SecondWindow", head) for head in ("private static void visit(", "private static List<Player> people(", "private static void buyOre(", "private static void settle("))
        run_java(self, VISIT + code + """
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what+" "+PhantomCompanionManager.said);}static long now=1000;static Open fresh(Player main,Player twin){Open o=new Open();o.owner=main.name;o.twinId=twin.id;o.since=o.castAt=now;return o;}
public static void main(String[] a){Party party=new Party();Player main=new Player("a",party),mate=new Player("b",party),dead=new Player("c",party),far=new Player("d",party),twin=new Player("a2",null);dead.dead=true;far.x=2000;main.adena=1000;PhantomPartyBuffs.ore=2;HunterShopPrices.price=100;
Open open=fresh(main,twin);PhantomSupport.queue=4;for(int i=0;i<4;i++){now+=1000;visit(open,now);check(!open.leaves,"кастует");}check(PhantomSupport.got.equals(Set.of(main,mate)),"живым рядом, без мёртвых и дальних");check(main.adena==800&&twin.ore==2,"руда на деньги хозяина: "+main.adena);
now+=1000;visit(open,now);check(!open.leaves,"ещё миг");now+=2000;visit(open,now);check(open.leaves&&PhantomCompanionManager.said.get(0).contains("обкастовал"),"попрощался");
twin.mp=300;settle(open,main,now);check(MANA.get("a2").mp()==300&&main.ore==2&&twin.ore==0,"мана в памяти, руда хозяину");
// Денег нет — руды нет, но остальное бафает. Маны нет — сел.
main.adena=50;open=fresh(main,twin);PhantomSupport.queue=0;PhantomSupport.owes=true;twin.mp=10;now+=5000;visit(open,now);check(main.adena==50&&twin.ore==0&&twin.sits&&!open.leaves,"без денег и маны");now+=PhantomVisitModel.LIMIT;visit(open,now);check(open.leaves,"не вечно");
// Далеко — сперва подбегает; каст не сбивает; хозяин лёг, пачка разошлась или отходит — уходит.
open=fresh(main,twin);twin.sits=false;twin.x=900;visit(open,now);check(twin.moves&&!open.leaves,"бежит");twin.moves=false;twin.casts=true;visit(open,now);check(!twin.moves,"каст");twin.casts=false;
for(int i=0;i<4;i++){open=fresh(main,twin);main.dead=i==0;main.party=i==1?null:party;PhantomPartyRetreat.busy=i==2;twin.dead=i==3;visit(open,now);check(open.leaves,"случай "+i);}
// Со стороны: в пати его нет, говорит хозяин.
main.dead=twin.dead=PhantomPartyRetreat.busy=false;main.party=party;PhantomSupport.owes=false;twin.x=0;PhantomCompanionManager.said.clear();open=fresh(main,twin);now+=4000;visit(open,now);check(PhantomCompanionManager.said.equals(List.of("a: бафать нечего, закрываю второе окно")),"зря звали");}}""")

    def test_visit_ends(self):
        """Хозяин улетел — твинк не бежит за ним через полкарты; не может дойти — уходит в срок. Оборвали не по его вине или бафы ещё висят — вернётся скоро, а не через полчаса."""
        code = "".join(method("SecondWindow", head) for head in ("private static void visit(", "private static List<Player> people(", "private static void buyOre(", "private static void settle(", "private static void close("))
        run_java(self, VISIT + code + """
static final long AGAIN=1800000;static final Map<String,Open> OPEN=new HashMap<>();static final Map<String,Long> NOT_BEFORE=new HashMap<>();static class PhantomTemplate{}static PhantomTemplate template(Known k){return null;}static class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}Player getPhantom(PhantomTemplate t){return null;}void despawnHunter(PhantomTemplate t){}}
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what+" "+PhantomCompanionManager.said);}static long now=1000;static Player main,twin;static Open fresh(){Open o=new Open();o.owner=main.name;o.twinId=twin.id;o.since=o.castAt=now;return o;}static long pause(Open o){close(o,null,now);return NOT_BEFORE.get("a")-now;}
public static void main(String[] a){Party party=new Party();main=new Player("a",party);twin=new Player("a2",party);Open open=fresh();PhantomSupport.bare=true;
main.x=5000;now+=1000;visit(open,now);check(open.leaves&&!twin.moves,"улетел");check(pause(open)==PhantomVisitModel.GAP,"вернётся к пачке скоро, хоть она и без бафов");
main.x=900;open=fresh();for(int i=0;i<299&&!open.leaves;i++){now+=1000;visit(open,now);}check(!open.leaves&&twin.moves,"ещё бежит");now+=1000;visit(open,now);check(open.leaves,"не дошёл за пять минут");check(pause(open)==AGAIN,"сюда ему не дойти");
main.x=0;open=fresh();PhantomPartyRetreat.busy=true;visit(open,now);check(pause(open)==PhantomVisitModel.GAP,"пачка отходила");PhantomPartyRetreat.busy=false;
// Каст идёт, а хозяин улетел: не ждать.
open=fresh();twin.casts=true;main.x=5000;visit(open,now);check(open.leaves,"каст не держит");twin.casts=false;main.x=0;
open=fresh();now+=4000;visit(open,now);check(open.leaves&&!open.buffed&&pause(open)==AGAIN,"дать нечего, а бафа нет: полчаса");open=fresh();PhantomSupport.bare=false;now+=4000;visit(open,now);check(!open.buffed&&pause(open)==PhantomVisitModel.GAP,"баф ещё висит: придёт, когда спадёт");
open=fresh();open.since=0;check(pause(open)==AGAIN,"окно не запустилось");open=fresh();twin.dead=true;visit(open,now);PhantomSupport.bare=true;check(pause(open)==AGAIN,"твинк лёг");}}""")

    def test_early_buffs(self):
        """Баф, которому осталось две минуты, забежавший перекидывает сразу, чужой — тоже, если свой не слабее; остальные саппорты — как раньше."""
        run_java(self, """
enum AbnormalType{NONE,HASTE}class Skill{int id,level,time=1200;Skill(int i,int l){id=i;level=l;}int getId(){return id;}int getAbnormalLevel(){return level;}int getAbnormalTime(){return time;}AbnormalType getAbnormalType(){return AbnormalType.HASTE;}}class BuffInfo{Skill s;int left;BuffInfo(Skill k,int l){s=k;left=l;}Skill getSkill(){return s;}int getTime(){return left;}}
class Player{BuffInfo buff;int getObjectId(){return 1;}Player getEffectList(){return this;}BuffInfo getBuffInfoBySkillId(int id){return buff;}}class PhantomCompat{static BuffInfo buffByAbnormal(Player p,AbnormalType t){return p.buff;}}
public class Check{static final int REBUFF_SECONDS=60;static class State{int early;Map<Long,long[]> buffAttempts=new HashMap<>();}static boolean slotBlocked(Player p,AbnormalType t){return false;}static boolean refreshing(State s,Player p,Skill k,long key,long now){return false;}""" + method("Support", "private static boolean needsBuff(") + method("Support", "private static boolean covered(Player member, Skill skill, int early)") + """
static void is(boolean got,boolean want,String what){if(got!=want)throw new AssertionError(what);}
public static void main(String[] a){Player p=new Player();Skill own=new Skill(1,2);State usual=new State(),visit=new State();visit.early=150;
p.buff=new BuffInfo(own,142);is(needsBuff(usual,p,own,1),false,"обычный ждёт последней минуты");is(needsBuff(visit,p,own,1),true,"забежавший перекидывает");p.buff.left=60;is(needsBuff(usual,p,own,1),true,"пора и обычному");p.buff.left=1200;is(needsBuff(visit,p,own,1),false,"свежий не трогает");
p.buff=new BuffInfo(new Skill(2,2),90);is(needsBuff(usual,p,own,1),false,"чужой пусть спадёт сам");is(needsBuff(visit,p,own,1),true,"чужой кончается");p.buff=new BuffInfo(new Skill(2,3),90);is(needsBuff(visit,p,own,1),false,"чужой сильнее");
Skill brief=new Skill(3,1);brief.time=120;p.buff=new BuffInfo(brief,120);is(needsBuff(visit,p,brief,1),false,"короткий по кругу не кастует");}}""")

    def test_visitor_does_not_count(self):
        """Забежавший бафнуть не лечит: подмена лекаря лечит в полную силу. И отставшим его не ждут."""
        stand = source("StandIn")
        run_java(self, """
enum Kind{TANK,WARRIOR,POLEARM,DAGGER,ARCHER,MAGE,SUMMONER,HEALER,ELDER,BUFFER,SHAMAN,BARD,DWARF}class Skill{}class X10World{static boolean inPveEvent(Player p){return false;}}class PhantomPartyConfig{static boolean PHANTOM_PARTY_MIND=true;}
class Party{List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}}class Player{static int ids;int id=++ids,x;double hp=100;Kind kind;boolean twin;Party party;Player(Kind k,Party p){kind=k;party=p;p.all.add(this);}Party getParty(){return party;}boolean isInParty(){return true;}boolean isInDuel(){return false;}boolean isInOlympiadMode(){return false;}boolean isDead(){return false;}int getInstanceId(){return 0;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}}
class PhantomSecondWindow{static boolean visiting(Player p){return p.twin;}}class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Player a,Player b){return true;}}class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean follows(Player p,Player o){return true;}}
class PhantomPartyRoster{static List<PhantomStandIn.Near> stand(List<Player> l){return l.stream().map(PhantomPartyRoster::stand).toList();}static PhantomStandIn.Near stand(Player p){return new PhantomStandIn.Near(p.id,p.kind,60,80,false,p.kind!=Kind.WARRIOR);}}
""" + stand[stand.index("final class PhantomStandIn"):] + """
public class Check{static final int CHANT_OF_LIFE=1229;static Object professionTemplate(Player p){return null;}static Skill chant(Player p){return null;}static Skill affordable(Player p,int id){return new Skill();}static Skill affordableHeal(Player p){return new Skill();}static double hpPercent(Player p){return p.hp;}static boolean hasBuff(Player p,Skill s){return false;}static boolean castingOn(Player a,Player b){return false;}
static class Gather{}static Map<Player,Gather> GATHERS=new HashMap<>();static double asked;static boolean gathers(Gather g,double far,long now){asked=far;return far>1200;}""" + method("Support", "private static Player standInHurt(") + method("PartyMind", "static boolean waitsForPack(") + """
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Party party=new Party();Player main=new Player(Kind.WARRIOR,party),prophet=new Player(Kind.BUFFER,party);main.hp=60;check(standInHurt(prophet,party.all,100)==main,"профет за лекаря лечит с 65 %");
Player twin=new Player(Kind.SHAMAN,party);check(standInHurt(prophet,party.all,100)==null,"настоящий шаман сильнее");twin.twin=true;check(standInHurt(prophet,party.all,100)==main,"а твинк на минуту — не лекарь");
twin.x=5000;check(!waitsForPack(main,main,1)&&asked==0,"его не ждут");prophet.x=1500;check(waitsForPack(main,main,1)&&asked==1500,"своего ждут");}}""")

    def test_visit_wiring(self):
        think = method("CompanionManager", "private void think(")
        self.assertLess(think.index("PhantomSecondWindow.visiting(phantom)"), think.index("PhantomHunterOutfit.partySupplies("))
        self.assertLess(think.index("phantom.isDead()"), think.index("PhantomSecondWindow.visiting(phantom)"))
        wanted = method("SecondWindow", "private static boolean wanted(")
        for part in ("window.buffsStrangers()", "PhantomSupport.buffFades("):
            self.assertIn(part, wanted)
        self.assertIn("!PhantomHunterManager.inDanger(main) && !PhantomPartyRetreat.busy(main)", method("SecondWindow", "private static boolean tick("))
        join = method("SecondWindow", "private static void join(")
        self.assertLess(join.index("spawnWindow("), join.index("twin.setCurrentMp(PhantomVisitModel.mana("))
        self.assertIn("settle(open, main, now);", method("SecondWindow", "private static void close("))
        # Даром ему не дают ни руды, ни банок.
        self.assertNotIn("supply(", method("Support", "static boolean visit("))
        for name, head in (("PartyMind", "private static List<Member> pack("), ("PartyRetreat", "private static boolean commands(")):
            self.assertIn("PhantomSecondWindow.visiting(member)", method(name, head))
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            self.assertIn("return", method("Compat", "static double mpRegen(", cid))

    def test_reaches(self):
        """Чужому достаётся только одиночный баф; кончается ли главный — по его настоящему сроку."""
        run_java(self, """
enum AbnormalType{ATTACK_TIME_DOWN,CASTING_TIME_DOWN}enum TargetType{TARGET,PARTY_MEMBER,SELF}class Player{Object party;boolean mage,closed;BuffInfo buff;AbnormalType type;boolean isInParty(){return party!=null;}Object getParty(){return party;}}
class Skill{TargetType t;int time=1200;TargetType getTargetType(){return t;}int getAbnormalTime(){return time;}}class BuffInfo{int left;Skill s=new Skill();int getTime(){return left;}Skill getSkill(){return s;}}
class PhantomHunterOutfit{static boolean caster(Player p){return p.mage;}}class PhantomCompat{static BuffInfo buffByAbnormal(Player p,AbnormalType t){return p.type==t?p.buff:null;}}
public class Check{static boolean selfOnly(Skill s){return s.t==TargetType.SELF;}static boolean slotBlocked(Player p,AbnormalType t){return p.closed;}""" + method("Support", "private static boolean reaches(") + method("Support", "static boolean buffFades(") + """
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Player twin=new Player(),mate=new Player();mate.party="p";Skill s=new Skill();s.t=TargetType.TARGET;check(reaches(twin,mate,s),"одиночный — и чужому");s.t=TargetType.PARTY_MEMBER;check(!reaches(twin,mate,s),"только своей пати");twin.party="p";check(reaches(twin,mate,s),"теперь свои");s.t=TargetType.SELF;check(!reaches(twin,mate,s)&&reaches(twin,twin,s),"на себя");
check(buffFades(mate,150),"пусто");mate.buff=new BuffInfo();mate.type=AbnormalType.ATTACK_TIME_DOWN;mate.buff.left=600;check(!buffFades(mate,150),"висит");mate.buff.left=150;check(buffFades(mate,150),"кончается");mate.buff.s.time=0;check(!buffFades(mate,150),"бессрочный");mate.mage=true;check(buffFades(mate,150),"магу хаст не замена");mate.closed=true;check(!buffFades(mate,150),"закрыт сильным");}}""")

    def test_wiring(self):
        self.assertIn("PhantomSecondWindow.control(now)", method("CompanionManager", "private void tick("))
        self.assertIn("_windows.get(key)", method("Data", "public PhantomTemplate getTemplate("))
        # Твинк один раз создан и сам после перезапуска не входит: в списке активных его нет.
        self.assertNotIn("setActive", method("Manager", "synchronized Player spawnWindow("))
        think = method("CompanionManager", "private void think(")
        self.assertLess(think.index("phantom.isDead()"), think.index("PhantomSecondWindow.busyElsewhere(phantom, now)"))
        self.assertLess(think.index("PhantomSecondWindow.busyElsewhere(phantom, now)"), think.index("PhantomErrands.drive("))
        self.assertIn("PhantomSecondWindow.onReset(", source("HunterManager"))
        self.assertIn("left(party.getLeader(), now) < WORTH", method("SecondWindow", "private static boolean launch("))
        population = (ROOT / "launcher/l2hub/population.py").read_text(encoding="utf-8")
        variable = re.search(r'WORLD_VARIABLE = "(\w+)"', source("SecondWindow")).group(1)
        self.assertIn(f'"{variable}"', population)
        self.assertIn(variable.rstrip("_"), (ROOT / "launcher/l2hub/society.py").read_text(encoding="utf-8"))
        self.assertIn("\nHunterSecondWindow = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterSecondWindow": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in table["switches"] if s["id"] == "secondwindow"]
        self.assertEqual((switch["file"], switch["key"]), ("PhantomHunters.ini", "HunterSecondWindow"))
        speech = source("Speech")
        text = source("SecondWindow")
        lines = re.findall(r'close\(open, "([^"]+)"', text) + re.findall(r'partySay\(twin, "([^"]+)"', text) + re.findall(r'partySay\(main, "([^"]+)"', text) + ["прикрой, станцую", "прикрой, спою", "бафать нечего, закрываю второе окно", "всё, обкастовал, пошёл. спадёт — вернусь", "мана всё, пошёл. кому не хватило — в другой раз"] + re.findall(r'\(\d+, "([^"]+)"\)', text)
        self.assertGreater(len(lines), 12)
        for line in lines:
            self.assertEqual(speech.count(f'EN.put("{line}",'), 1, line)


VISIT = r"""import java.util.*;import java.util.concurrent.*;
enum Intention{ACTIVE,CAST}enum ItemProcessType{BUY,TRANSFER}
class Party{final List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}}
class Player{static int ids;final int id=++ids;final String name;Party party;boolean dead,casts,sits,moves;int x;double mp=1000;long adena,ore;Player(String n,Party p){name=n;party=p;if(p!=null)p.all.add(this);World.all.add(this);}String getName(){return name;}Party getParty(){return party;}boolean isInParty(){return party!=null;}boolean isDead(){return dead;}int getInstanceId(){return 0;}double calculateDistance2D(Player o){return Math.abs(x-o.x);}boolean isCastingNow(){return casts;}Player getAI(){return this;}Intention getIntention(){return Intention.ACTIVE;}void setIntentionMoveTo(Player p){moves=true;}boolean isSitting(){return sits;}void sitDown(){sits=true;}void standUp(){sits=false;}boolean isMoving(){return moves;}void setRunning(){}double getCurrentMp(){return mp;}double getMaxMp(){return 1000;}long getAdena(){return adena;}Player getInventory(){return this;}long getInventoryItemCount(int i,int e){return ore;}boolean destroyItemByItemId(ItemProcessType t,int i,int n,Object r,boolean m){ore-=n;return true;}}
class World{static final List<Player> all=new ArrayList<>();static Player getPlayer(int id){return all.stream().filter(p->p.id==id).findFirst().orElse(null);}static Player getPlayer(String n){return all.stream().filter(p->p.name.equals(n)).findFirst().orElse(null);}}
class PhantomSupport{static boolean bare;static boolean buffFades(Player p,int s){return bare;}static int queue;static boolean owes;static final Set<Player> got=new HashSet<>();static boolean visit(Player t,List<Player> people,long now){got.addAll(people);return queue-->0;}static boolean owes(Player t,Player m){return owes;}static boolean attacked(Player p){return false;}}
class PhantomPartyBuffs{static long ore;static long orePerCast(Player p){return ore;}}class HunterShopPrices{static long price;static long buyPrice(int id){return price;}}class PhantomPartyRetreat{static boolean busy;static boolean busy(Player p){return busy;}}
class PhantomCompat{static boolean reduceAdena(Player p,ItemProcessType t,long n,Object r,boolean m){p.adena-=n;return true;}static void addItem(Player p,ItemProcessType t,int id,long n,Object r){p.ore+=n;}}
class PhantomHandover{static boolean pass(Player from,Player to,int id,long n){if(from.ore<n)return false;from.ore-=n;to.ore+=n;return true;}}
class PhantomCompanionManager{static final List<String> said=new ArrayList<>();static void partySay(Player p,String s){said.add(p.name+": "+s);}static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}void release(Object t,boolean q){}}
""" + "// MODEL\n" + """public class Check{static final Logger LOGGER=Logger.getLogger("x");static{LOGGER.setLevel(Level.OFF);}static final class PhantomSecondWindow{}static final int VISIT_NEAR=400,VISIT_RANGE=900,VISIT_LOST=2000,SPIRIT_ORE=3031;static final long VISIT_CAST=8000;record Left(double mp,long at){}static final Map<String,Left> MANA=new HashMap<>();static class Window{boolean visits(){return true;}}static class Known{String name(){return "a2";}Window window(){return new Window();}}static class Open{Known known=new Known();String owner;int twinId;long since,castAt;boolean buffed,cut,leaves;}
static boolean fits(Player p){return true;}static boolean isWindow(String n){return n.equals("a2");}
"""
VISIT = VISIT.replace("// MODEL\n", "class " + source("VisitModel").split("final class ", 1)[1])


if __name__ == "__main__":
    unittest.main()
