# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Бафы всех классов: что держит бард и шаман, кому, сколько при этой мане и как его об этом просят (docs/PHANTOMS.md, «Бафы всех классов»)."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

try:
    from .test_escrow import body, nested
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_escrow import body, nested
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]
CATALOG = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubPartyBuffs.xml"

# Что учит ветка к 85-му (по датапаку High Five): песни и танцы, чанты, Pa'agrio.
SWS = (264, 265, 266, 267, 268, 269, 304, 305, 349, 363, 364, 529, 914)
BD = (271, 272, 273, 274, 275, 276, 277, 310, 365, 530, 915)
WC = (1002, 1006, 1007, 1009, 1229, 1251, 1252, 1253, 1284, 1308, 1309, 1310, 1362, 1363, 1390, 1391, 1413, 1461, 1517, 1518, 1519, 1535, 1549, 1562)
OL = (1002, 1003, 1004, 1005, 1006, 1007, 1008, 1009, 1229, 1249, 1250, 1256, 1260, 1261, 1282, 1364, 1365, 1414, 1415, 1536, 1537, 1538, 1563)
SONGS = set(SWS + BD)
CLANNISH = {1003, 1004, 1005, 1008, 1249, 1250, 1256, 1260, 1261, 1282, 1364, 1365, 1414, 1415, 1536, 1537, 1538, 1563}
TYPES = {"PA_UP": (1003, 1007), "PD_UP": (1005, 1009, 1010), "MD_UP": (1006, 1008), "CASTING_TIME_DOWN": (1002, 1004), "ATTACK_TIME_DOWN": (1251, 1563), "SPEED_UP": (1282,), "AVOID_UP": (1252, 1260, 1087), "HIT_UP": (1249, 1309),
         "CRITICAL_PROB_UP": (1308,), "CRITICAL_DMG_UP": (1253,), "VAMPIRIC_ATTACK": (1310, 1268), "BERSERKER": (1261, 1562, 1062), "PA_PD_UP": (1390, 1391), "MULTI_BUFF": (1355, 1356, 1357, 1363, 1413, 1414), "LIFE_FORCE_ORC": (1229, 1256),
         "IMPROVE_PA_PD_UP": (1517, 1536), "IMPROVE_CRT_RATE_DMG_UP": (1502, 1518, 1537), "IMPROVE_MA_MD_UP": (1365, 1500), "MA_UP": (1059,)}
# Уровень умения у Overlord: чанты шамана у него слабее своих Pa'agrio.
LEVELS = {1002: 1, 1006: 1, 1007: 2, 1009: 2, 1003: 3, 1004: 3, 1005: 3, 1008: 3}


def entries():
    return {int(e.get("id")): e for e in ET.parse(CATALOG).getroot()}


def kind(skill_id):
    return next((name for name, ids in TYPES.items() if skill_id in ids), "T%d" % skill_id)


def java_set(values):
    return "Set.of(" + ",".join('"%s"' % v for v in values) + ")"


def book(name, ids, reach=None):
    """Список умений ветки в порядке каталога — настоящий файл, а не копия в тесте."""
    lines = []
    for skill_id, e in entries().items():
        if skill_id not in ids:
            continue
        song = skill_id in SONGS
        lines.append('new Buff(%d,%s,Aim.%s,When.%s,%s,"%s",%d,%s,Reach.%s,1000,%s,false)' % (
            skill_id, str(song).lower(), e.get("for").upper(), (e.get("when") or "always").upper(), e.get("guard") or "false", kind(skill_id), LEVELS.get(skill_id, 1),
            java_set(filter(None, (e.get("closes") or "").split(","))), reach or ("PARTY_CLAN" if skill_id in CLANNISH else "PARTY"), "60" if song else "100"))
    return "static final List<Buff> %s=List.of(\n%s);\n" % (name, ",\n".join(lines))


PLAN = nested(body(source("BuffPlan")).replace("final class PhantomBuffPlan", "class PhantomBuffPlan"), "PhantomBuffPlan")
HARNESS = "import java.util.stream.*;\n" + PLAN + """
public class Check extends PhantomBuffPlan2 {
/** Один человек: что на нём висит, меняется по ходу. */
static class Man{final int id;boolean mage,shield,party=true,clan,songSlot=true,buffSlot=true;double far,hp=100;Set<Integer> on=new HashSet<>(),has=new HashSet<>(),loses=new HashSet<>();Man(int i,boolean m){id=i;mage=m;}
PhantomBuffPlan.Member see(){Set<Integer> h=new HashSet<>(on);h.addAll(has);return new PhantomBuffPlan.Member(id,mage,shield,party,clan,far,hp,Set.copyOf(on),h,Set.copyOf(loses),songSlot,buffSlot);}}
static Man f(int id){return new Man(id,false);}static Man m(int id){return new Man(id,true);}
static class Fight{int songs=Integer.MAX_VALUE;boolean fight=true,hard,boss,asked,waited;double mp=100;int max=1500;PhantomBuffPlan.Aim only=PhantomBuffPlan.Aim.ALL;Set<Integer> wishes=Set.of();
PhantomBuffPlan.Scene see(){return new PhantomBuffPlan.Scene(fight,hard,boss,asked,waited,mp,(int)(max*mp/100),max,only,wishes);}}
static PhantomBuffPlan.Step step(List<PhantomBuffPlan.Buff> book,Fight s,Man self,Man... mates){return PhantomBuffPlan.next(book,self.see(),Arrays.stream(mates).map(Man::see).toList(),s.see(),s.songs);}
/** Бафает, пока есть что; каст ложится на всех в радиусе. Возвращает порядок. */
static List<Integer> all(List<PhantomBuffPlan.Buff> book,Fight s,Man self,Man... mates){List<Integer> done=new ArrayList<>();List<PhantomBuffPlan.Buff> now=new ArrayList<>(book);
for(int i=0;i<40;i++){var step=step(now,s,self,mates);if(step.what()!=PhantomBuffPlan.Do.CAST)return done;done.add(step.buff());
for(int k=0;k<now.size();k++){var b=now.get(k);if(b.id()!=step.buff())continue;now.set(k,new PhantomBuffPlan.Buff(b.id(),b.song(),b.aim(),b.when(),b.guard(),b.type(),b.level(),b.closes(),b.reach(),b.range(),b.cost(),true));
for(Man x:concat(self,mates))if(x==self||(x.far<=b.range()&&PhantomBuffPlan.reaches(b,x.see())))x.on.add(b.id());}}throw new AssertionError("поёт без конца "+done);}
static List<Man> concat(Man a,Man... b){List<Man> r=new ArrayList<>(List.of(b));r.add(a);return r;}
static void eq(Object want,Object got){if(!want.equals(got))throw new AssertionError("ждали "+want+", вышло "+got);}
"""


def check(test, books, main):
    text = HARNESS.replace(" extends PhantomBuffPlan2", "") + books + "public static void main(String[] a){\n" + main + "\n}}"
    for name in ("Buff", "Aim", "When", "Reach"):
        text = text.replace("new %s(" % name, "new PhantomBuffPlan.%s(" % name)
    text = text.replace("List<Buff>", "List<PhantomBuffPlan.Buff>")
    head, tail = text.split("public class Check", 1)
    for name in ("Aim", "When", "Reach"):
        tail = __import__("re").sub(r"(?<![\w.])%s\." % name, "PhantomBuffPlan.%s." % name, tail)
    run_java(test, head + "public class Check" + tail)


class Choice(unittest.TestCase):
    def test_bards(self):
        """Воинам — воинские, магам — магические, вперемешку — по очереди; больше, чем тянет мана, не держит."""
        check(self, book("BD", BD) + book("SWS", SWS), """
Fight limited=new Fight();limited.songs=2;
eq(List.of(271,275),all(BD,limited,f(1),f(2),f(3)));
eq(List.of(269,264),all(SWS,limited,f(1),f(2),f(3)));
limited.songs=3;eq(List.of(271,275,274),all(BD,limited,f(1),f(2),f(3)));
limited.mp=29;eq(List.of(),all(BD,limited,f(1),f(2),f(3)));
eq(List.of(271,275,274,310,272),all(BD,new Fight(),f(1),f(2),f(3),f(4)));
eq(List.of(273,276,365),all(BD,new Fight(),f(1),m(2),m(3),m(4)));
eq(List.of(271,273,275,276,274),all(BD,new Fight(),f(1),f(2),m(3),f(4)));
eq(List.of(269,264,349,304,268),all(SWS,new Fight(),f(1),f(2),f(3)));
eq(List.of(363,264,349,304,268),all(SWS,new Fight(),f(1),m(2),m(3),m(4),m(5)));
// Один маг на семерых воинов: его танцы после общих, а не вместо них.
eq(List.of(271,275,274,310,272),all(BD,new Fight(),f(1),f(2),f(3),f(4),f(5),f(6),f(7),m(8)));
""")

    def test_alone_and_mana(self):
        """Одиночка поёт две песни и только в бою; с пустой маной не поёт никто, а на боссе держит защиту."""
        check(self, book("BD", BD) + book("SWS", SWS), """
eq(List.of(271,275),all(BD,new Fight(),f(1)));
Fight s=new Fight();s.fight=false;eq(List.of(),all(BD,s,f(1),f(2)));
s=new Fight();s.mp=59;eq(List.of(),all(BD,s,f(1)));eq(4,all(BD,s,f(1),f(2)).size());
s.mp=49;eq(2,all(BD,s,f(1),f(2)).size());s.mp=29;eq(List.of(),all(BD,s,f(1),f(2)));
s=new Fight();s.boss=s.hard=true;s.mp=20;eq(List.of(264,304,267),all(SWS,s,f(1),f(2)));s.mp=9;eq(List.of(),all(SWS,s,f(1),f(2)));
s=new Fight();s.boss=true;s.fight=false;eq(true,all(SWS,s,f(1),f(2)).size()==5);
// Маны на саму песню нет.
s=new Fight();s.max=59;eq(List.of(),all(BD,s,f(1),f(2)));
// Висит много песен, каждая прибавляет к цене: дорогая ждёт тяжёлого боя.
s=new Fight();s.max=160;eq(List.of(),all(BD,s,f(1),f(2)));s.hard=true;eq(false,all(BD,s,f(1),f(2)).isEmpty());
""")

    def test_free_set(self):
        """Что дал бесплатный набор, в счёт не идёт: бард добавляет только недостающее; полные слоты и чужой долгий баф не трогает."""
        check(self, book("SWS", SWS), """
Man self=f(1),b=f(2);self.on.addAll(List.of(269,264,349,304,268,267));b.on.addAll(self.on);eq(List.of(364,265,266),all(SWS,new Fight(),self,b));
self=f(1);b=f(2);b.songSlot=false;eq(List.of(),all(SWS,new Fight(),self,b));
b=f(2);b.songSlot=false;b.has.add(269);eq(List.of(269),all(SWS,new Fight(),f(1),b));
// На третьем висит трёхчасовая: двухминутной её не заменит, но по просьбе споёт.
b=f(2);Man c=f(3);c.on.add(269);c.loses.add(269);eq(false,all(SWS,new Fight(),f(1),b,c).contains(269));
b=f(2);Fight s=new Fight();s.wishes=Set.of(269);eq(269,all(SWS,s,f(1),b,c).get(0));
// Себе одному в пати не поёт.
b=f(2);SWS.forEach(x->{});b.on.addAll(List.of(269,264,349,304,268,267,364,265,266));eq(List.of(),all(SWS,new Fight(),f(1),b));
""")

    def test_range(self):
        """Отставших ждёт, потом бафает тех, кто рядом; в бою не ждёт; ради пустого места не кастует."""
        check(self, book("WC", WC), """
Man near=f(2),far=f(3);far.far=1500;Fight s=new Fight();s.fight=false;var w=step(WC,s,f(1),near,far);
eq(PhantomBuffPlan.Do.WAIT,w.what());eq(List.of(3),w.far());s.waited=true;eq(PhantomBuffPlan.Do.CAST,step(WC,s,f(1),near,far).what());
s=new Fight();eq(PhantomBuffPlan.Do.CAST,step(WC,s,f(1),near,far).what());
Man self=f(1);self.on.addAll(WC.stream().map(PhantomBuffPlan.Buff::id).toList());near.on.addAll(self.on);eq(PhantomBuffPlan.Do.NOTHING,step(WC,s,self,near,far).what());
""")

    def test_shamans(self):
        """Сильный чант закрывает простые, из двух одного типа — сильнее или нужнее; на босса — свои."""
        check(self, book("WC", WC) + book("OL", OL), """
Fight s=new Fight();s.fight=false;
var done=all(WC,s,f(1),f(2),f(3),m(4));eq(List.of(1517,1519,1518,1535),done.subList(0,4));for(int weak:List.of(1007,1009,1251,1310,1308,1253,1252,1391,1363,1413,1229,1284))if(done.contains(weak))throw new AssertionError(weak+" "+done);
if(!done.contains(1390)||!done.contains(1002))throw new AssertionError(done);
done=all(WC,s,f(1),m(2),m(3),m(4));if(!done.contains(1391)||done.contains(1390))throw new AssertionError("магам Earth Chant: "+done);
done=all(OL,s,f(1),f(2),m(3));for(int weak:List.of(1002,1006,1007,1009,1003,1005,1008,1249,1414,1250))if(done.contains(weak))throw new AssertionError(weak+" "+done);if(!done.contains(1004)||!done.contains(1365))throw new AssertionError(done);
// Одни воины: Soul магам не нужен, и м. защита ложится простой, сильной из двух.
done=all(OL,s,f(1),f(2),f(3));if(done.contains(1365)||!done.contains(1008)||done.contains(1006))throw new AssertionError(done);
Man shield=f(2);shield.shield=true;if(!all(OL,s,f(1),shield).contains(1250))throw new AssertionError("щит");
s.boss=true;if(!all(WC,s,f(1),f(2),m(3)).contains(1363)||all(WC,s,f(1),f(2),m(3)).contains(1413))throw new AssertionError("Victory");
s=new Fight();s.fight=false;s.mp=29;eq(List.of(),all(WC,s,f(1),f(2)));s.asked=true;eq(false,all(WC,s,f(1),f(2)).isEmpty());
// Себе одному долгий чант — пока маны много.
s=new Fight();s.fight=false;s.mp=59;eq(List.of(),all(WC,s,f(1)));s.mp=60;eq(false,all(WC,s,f(1)).isEmpty());
s=new Fight();Man x=f(2),y=f(3);x.hp=y.hp=60;eq(1229,all(WC,s,f(1),x,y).get(0));y.hp=100;x.on.clear();eq(false,all(WC,s,f(1),x,y).contains(1229));
// Мана на исходе: лечащий чант — только когда кто-то при смерти, и не досуха.
y.hp=60;s.mp=29;eq(PhantomBuffPlan.Do.NOTHING,step(WC,s,f(1),x,y).what());y.hp=30;eq(1229,step(WC,s,f(1),x,y).buff());s.mp=9;eq(PhantomBuffPlan.Do.NOTHING,step(WC,s,f(1),x,y).what());
""")

    def test_clan(self):
        """Pa'agrio на свой клан: чужому в пати он не ляжет, и мана на него не тратится; PARTY_CLAN берёт и пати, и клан."""
        check(self, book("CLAN", OL, "CLAN") + book("OL", [i for i in OL if i in CLANNISH]), """
Fight s=new Fight();s.fight=false;s.mp=50;eq(List.of(),all(CLAN,s,f(1),f(2),f(3)));Man mate=f(2);mate.clan=true;eq(false,all(CLAN,s,f(1),mate,f(3)).isEmpty());
eq(false,all(OL,s,f(1),f(2)).isEmpty());mate=f(2);mate.party=false;eq(List.of(),all(OL,s,f(1),mate));mate.clan=true;eq(false,all(OL,s,f(1),mate).isEmpty());
""")

    def test_asked(self):
        """«Танцы магам» — только магам, просьба по имени — первой и вне очереди, даже без боя."""
        check(self, book("BD", BD), """
Fight s=new Fight();s.only=PhantomBuffPlan.Aim.MAGE;eq(List.of(273,276,365),all(BD,s,f(1),f(2),m(3)));s.only=PhantomBuffPlan.Aim.FIGHTER;eq(false,all(BD,s,f(1),f(2),m(3)).contains(273));
s=new Fight();s.fight=false;s.wishes=Set.of(277);eq(List.of(277),all(BD,s,f(1),f(2)));s.mp=5;eq(List.of(277),all(BD,s,f(1),f(2)));
""")


WORLD = """
class Clock{static long now=1000000;}enum AbnormalType{NONE,SONG,PA_UP,PD_UP,MD_UP,CRITICAL_PROB_UP,CRITICAL_DMG_UP,IMPROVE_CRT_RATE_DMG_UP,IMPROVE_PA_PD_UP,MULTI_BUFF,VAMPIRIC_ATTACK,BERSERKER,MAX_HP_UP,MAX_MP_UP,MA_UP,HIT_UP,ATTACK_TIME_DOWN,SPEED_UP,AVOID_UP,SHIELD_PROB_UP,SHIELD_DEFENCE_UP,IMPROVE_HP_MP_UP,IMPROVE_MA_MD_UP,
S269,S264,S349,S304,S268,S267,S271,S275,S274,S310,S272,S277,S273,S276,S365;}
enum TargetType{PARTY,PARTY_CLAN,CLAN,ONE,PARTY_MEMBER,SELF}enum ItemProcessType{REWARD}
class Skill{final int id;final boolean dance;final AbnormalType type;final int time;TargetType target;int level=1,cost=60,ore;boolean off,wrong;Skill(int i,boolean d,AbnormalType t,int sec,TargetType g){id=i;dance=d;type=t;time=sec;target=g;}
String getName(){return "S"+id;}int getId(){return id;}boolean isDance(){return dance;}AbnormalType getAbnormalType(){return type;}int getAbnormalTime(){return time;}int getAbnormalLevel(){return level;}TargetType getTargetType(){return target;}int getAffectRange(){return target==TargetType.ONE||target==TargetType.PARTY_MEMBER?0:1000;}int getItemConsumeId(){return ore>0?3031:0;}int getItemConsumeCount(){return 1;}boolean checkCondition(Player a,Player b,boolean c){return !wrong;}}
class SkillData{static Map<Integer,Skill> all=new HashMap<>();static SkillData getInstance(){return new SkillData();}Skill getSkill(int id,int level){return all.get(id);}}
class BuffInfo{final Skill skill;final Player by;int left;BuffInfo(Skill s,Player p,int t){skill=s;by=p;left=t;}Skill getSkill(){return skill;}Player getEffector(){return by;}int getTime(){return left;}}
class EffectList{final Map<Integer,BuffInfo> on=new HashMap<>();BuffInfo getBuffInfoBySkillId(int id){return on.get(id);}}
class Creature{}class Monster extends Creature{boolean raid;boolean isRaid(){return raid;}boolean isAlikeDead(){return false;}}
class Item{boolean isArmor(){return true;}}class Bag{Item left;long ore;Item getPaperdollItem(int s){return left;}long getInventoryItemCount(int id,int e){return ore;}}class Inventory{static final int PAPERDOLL_LHAND=7;}
class Stat{int getMpConsume(Skill s){return s.cost;}int getMpInitialConsume(Skill s){return 0;}}
class Ai{Player to;void setIntentionMoveTo(Player p){to=p;}}class Party{final List<Player> all=new ArrayList<>();List<Player> getMembers(){return all;}}
class Player extends Creature{static int ids;final int id=++ids;final String name;boolean mage,fight,dead,cast,sit,moving;double x,mp=1500,hp=100;int clan,dances,buffs;Creature target;Party party;final EffectList effects=new EffectList();final Map<Integer,Skill> known=new LinkedHashMap<>();final Bag bag=new Bag();final Ai ai=new Ai();Player(String n){name=n;}
String getName(){return name;}int getObjectId(){return id;}boolean isDead(){return dead;}boolean isCastingNow(){return cast;}boolean isSitting(){return sit;}void standUp(){sit=false;}boolean isMoving(){return moving;}void setRunning(){}Ai getAI(){return ai;}boolean isInCombat(){return fight;}boolean isInParty(){return party!=null;}Party getParty(){return party;}boolean isOnline(){return true;}int getInstanceId(){return 0;}
double calculateDistance2D(Creature c){return c instanceof Player?Math.abs(x-((Player)c).x):100;}double calculateDistance3D(Creature c){return calculateDistance2D(c);}double getCurrentMp(){return mp;}int getMaxMp(){return 1500;}double getCurrentHp(){return hp;}int getMaxHp(){return 100;}int getClanId(){return clan;}Creature getTarget(){return target;}Skill getKnownSkill(int i){return known.get(i);}boolean isSkillDisabled(Skill s){return s.off;}Stat getStat(){return new Stat();}EffectList getEffectList(){return effects;}Bag getInventory(){return bag;}int getBuffCount(){return buffs;}int getDanceCount(){return dances;}}
class World{static final List<Player> all=new ArrayList<>();static List<Player> getVisibleObjectsInRange(Player p,Class<?> c,int r){return all.stream().filter(x->x!=p&&p.calculateDistance2D(x)<=r).toList();}}class ServerConfig{static java.io.File DATAPACK_ROOT;}class PhantomHuntersConfig{static boolean HUNTER_SUPPORT_FULL_BUFFS;}class X10World{static boolean inPveEvent(Player p){return false;}}class PhantomHunterOutfit{static boolean caster(Player p){return p.mage;}}
class PhantomClassCards{static int songs(Player p,boolean asked,boolean danger,double mp){return Integer.MAX_VALUE;}}
class PhantomFarLife{static boolean far;static PhantomFarLife getInstance(){return new PhantomFarLife();}boolean isFar(Player p){return far;}}
class PhantomTemplate{enum Role{HEALER,BUFFER,DAMAGE}final Role role;final boolean hunter;PhantomTemplate(Role r,boolean h){role=r;hunter=h;}Role getRole(){return role;}boolean isHunter(){return hunter;}}
class PhantomData{static Map<String,PhantomTemplate> all=new HashMap<>();static PhantomData getInstance(){return new PhantomData();}PhantomTemplate getTemplate(String n){return all.get(n);}}
class PhantomCompanionManager{static boolean mate=true,stay;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean isCompanion(PhantomTemplate t){return mate;}boolean stays(Player p){return stay;}}
class PhantomCompat{static int max=12,given;static BuffInfo buffByAbnormal(Player p,AbnormalType t){return p.effects.on.values().stream().filter(b->b.skill.type==t).findFirst().orElse(null);}static boolean buffSlotFree(Player p,boolean dance,int buffs,int dances){return dance?dances<max:buffs<20;}static void addItem(Player p,ItemProcessType t,int id,long n,Object o){given+=n;p.bag.ore+=n;}}
class PhantomSupport{static List<Integer> cast=new ArrayList<>();static boolean lands=true;static Boolean answer=true;static boolean hasSkillSupply(Player p,Skill s){return p.bag.ore>=s.ore;}
static Boolean castAround(Player p,Skill s,long now){cast.add(s.id);if(answer!=null&&answer&&lands)land(s,p,p.party==null?List.of(p):p.party.all);return answer;}
static void land(Skill s,Player by,List<Player> to){for(Player x:to)if(by.calculateDistance2D(x)<=1000||s.getAffectRange()==0){x.effects.on.values().removeIf(b->b.skill.type==s.type);x.effects.on.put(s.id,new BuffInfo(s,by,s.time));}}}
"""

ENGINE = """
public class Check{
static Player man(String n,Player... with){Player p=new Player(n);Party g=with.length>0?with[0].party:new Party();p.party=g;g.all.add(p);return p;}
static void song(Player p,int... ids){for(int id:ids)p.known.put(id,new Skill(id,true,AbnormalType.valueOf("S"+id),120,TargetType.PARTY));}
static Skill learn(Player p,int id,AbnormalType t,TargetType g,int time){Skill s=new Skill(id,false,t,time,g);p.known.put(id,s);return s;}
static List<Integer> run(Player p,long from,int ticks){PhantomSupport.cast.clear();for(int i=0;i<ticks;i++)PhantomPartyBuffs.act(p,from+i*1000L);return List.copyOf(PhantomSupport.cast);}
static void eq(Object want,Object got){if(!want.equals(got))throw new AssertionError("ждали "+want+", вышло "+got);}
static void bard(String n){PhantomData.all.put(n,new PhantomTemplate(PhantomTemplate.Role.BUFFER,true));}
public static void main(String[] a)throws Exception{
ServerConfig.DATAPACK_ROOT=new java.io.File(ROOT);long t=1000000;bard("Bard");
Skill crit=new Skill(1518,false,AbnormalType.IMPROVE_CRT_RATE_DMG_UP,2400,TargetType.PARTY);SkillData.all.put(1518,crit);SkillData.all.put(1502,new Skill(1502,false,AbnormalType.IMPROVE_CRT_RATE_DMG_UP,2400,TargetType.ONE));
Player b=man("Bard"),f=man("Fighter",b);song(b,271,275,274,310,272,277,273);
// Без боя не поёт, в бою — по одной раз в пять секунд, обновляет перед самым концом.
eq(List.of(),run(b,t,5));f.fight=true;eq(List.of(271,275,274),run(b,t+10000,11));eq(List.of(310,272),run(b,t+30000,30));eq(List.of(),run(b,t+60000,30));
b.effects.on.get(275).left=f.effects.on.get(275).left=16;eq(List.of(),run(b,t+100000,3));f.effects.on.get(275).left=15;eq(List.of(275),run(b,t+110000,3));
// Умерла песня только у него самого — не повод.
b.effects.on.remove(271);eq(List.of(),run(b,t+120000,3));
// Каст сбивают ударами: в бою пробует всё реже, бой кончился — сразу снова. Не ложится и в покое — три попытки и пауза.
f.effects.on.remove(271);b.effects.on.remove(271);PhantomSupport.lands=false;for(Skill s:b.known.values())if(s.id!=271)s.off=true;eq(6,run(b,t+200000,120).size());PhantomSupport.lands=true;f.fight=false;Skill chant=learn(b,1007,AbnormalType.PA_UP,TargetType.PARTY,1200);PhantomSupport.lands=false;f.fight=true;for(int i=0;i<60;i++)PhantomPartyBuffs.act(b,t+330000+i*1000L);f.fight=false;eq(1007,run(b,t+390000,1).get(0));eq(2,run(b,t+391000,300).size());PhantomSupport.lands=true;b.known.remove(1007);f.fight=true;t+=600000;
// «Бафни» — снова и сразу, без пяти секунд между песнями; потом просьба выполнена.
for(Skill s:b.known.values())s.off=false;PhantomPartyBuffs.order(b,t+460000);eq(List.of(271,275,274,310,272,277),run(b,t+400000,20));
// Песен много, касты долгие: каждая перекидывается один раз, а не по кругу.
PhantomPartyBuffs.order(b,t+560000);PhantomSupport.cast.clear();for(int i=0;i<12;i++)PhantomPartyBuffs.act(b,t+500000+i*4000L);eq(List.of(271,275,274,310,272,277),PhantomSupport.cast);
// Встаёт — это ещё не каст.
b=man("Bard");f=man("Fighter",b);song(b,271);f.fight=true;PhantomSupport.answer=null;eq(List.of(271,271),run(b,t,2));PhantomSupport.answer=true;eq(List.of(271),run(b,t+3000,1));
// Нет парных мечей, спит вдали от игроков, кастует — молчит.
b=man("Bard");f=man("Fighter",b);song(b,271);f.fight=true;b.known.get(271).wrong=true;eq(List.of(),run(b,t,2));b.known.get(271).wrong=false;PhantomFarLife.far=true;eq(List.of(),run(b,t,2));PhantomFarLife.far=false;b.cast=true;eq(List.of(),run(b,t,2));b.cast=false;
// Трёхчасовую от городского баффера не портит; короткую чужую — обновляет.
Skill own=b.known.get(271);f.effects.on.put(271,new BuffInfo(own,f,10000));Player g=man("Third",b);eq(List.of(),run(b,t+5000,2));f.effects.on.put(271,new BuffInfo(own,f,100));eq(List.of(271),run(b,t+10000,2));
// Слоты полны — чужое не вытесняет.
b=man("Bard");f=man("Fighter",b);song(b,271);f.fight=true;f.dances=12;eq(List.of(),run(b,t,2));f.dances=11;eq(List.of(271),run(b,t+5000,2));
// Босс в цели у товарища — песни до боя и чант на босса, если есть руда.
b=man("Bard");f=man("Fighter",b);Skill cov=learn(b,1363,AbnormalType.MULTI_BUFF,TargetType.PARTY,300);cov.ore=40;song(b,269);Monster boss=new Monster();f.target=boss;eq(List.of(),run(b,t,3));boss.raid=true;eq(List.of(269),run(b,t+5000,3));b.bag.ore=40;eq(List.of(1363),run(b,t+10000,3));
// Большинство отстало — напарник идёт к ним, лидер ждёт на месте, через двенадцать секунд бафает кого достал.
b=man("Bard");f=man("Fighter",b);g=man("Third",b);learn(b,1007,AbnormalType.PA_UP,TargetType.PARTY,1200);f.x=g.x=1500;eq(List.of(),run(b,t,1));eq(f,b.ai.to);b.ai.to=null;PhantomCompanionManager.mate=false;eq(List.of(),run(b,t+1000,2));eq(true,b.ai.to==null);PhantomCompanionManager.mate=true;PhantomCompanionManager.stay=true;run(b,t+3000,1);eq(true,b.ai.to==null);PhantomCompanionManager.stay=false;
eq(List.of(),run(b,t+4000,8));eq(List.of(1007),run(b,t+13000,3));f.x=0;eq(List.of(1007),run(b,t+20000,3));
// Отстал один из троих — ждёт, но не бежит.
b=man("Bard");f=man("Fighter",b);g=man("Third",b);Player z=man("Fourth",b);learn(b,1007,AbnormalType.PA_UP,TargetType.PARTY,1200);z.x=1500;eq(List.of(),run(b,t,3));eq(true,b.ai.to==null);
// Забежавший на минуту перекидывает и то, чему осталось две; остальные ждут последней минуты.
b=man("Bard");f=man("Fighter",b);learn(b,1007,AbnormalType.PA_UP,TargetType.PARTY,1200);eq(List.of(1007),run(b,t,1));f.effects.on.get(1007).left=b.effects.on.get(1007).left=142;eq(List.of(),run(b,t+20000,3));eq(false,PhantomPartyBuffs.canHelp(b,f));PhantomPartyBuffs.early(b,150);eq(true,PhantomPartyBuffs.canHelp(b,f));eq(List.of(1007),run(b,t+40000,3));eq(false,PhantomPartyBuffs.canHelp(b,f));
// Просьбы: «без песен», одна по имени, только магам.
b=man("Bard");f=man("Fighter",b);song(b,271,277,273);f.fight=true;PhantomPartyBuffs.silent(b,true);eq(List.of(),run(b,t,3));PhantomPartyBuffs.wish(b,277,t);eq(List.of(277),run(b,t+4000,3));eq(true,PhantomPartyBuffs.has(b,f,277));PhantomPartyBuffs.silent(b,false);PhantomPartyBuffs.only(b,PhantomBuffPlan.Aim.MAGE);eq(List.of(),run(b,t+20000,3));Player m=man("Mage",b);m.mage=true;eq(List.of(277,273),run(b,t+30000,8));
// Новая пати — просьбы прежней забыты.
PhantomPartyBuffs.silent(b,true);b.party=null;f=man("Fighter");f.fight=true;b.party=f.party;b.party.all.add(b);eq(List.of(271),run(b,t+50000,3));
// Одиночные: у охотника-бафера полный список, у лекаря — прежний, пока ключ выключен.
Player p=man("Bard"),h=man("Healer",p);PhantomData.all.put("Healer",new PhantomTemplate(PhantomTemplate.Role.HEALER,true));int[] table={1068,1077};
for(Player x:List.of(p,h)){learn(x,1068,AbnormalType.PA_UP,TargetType.ONE,1200);learn(x,1077,AbnormalType.CRITICAL_PROB_UP,TargetType.ONE,1200);learn(x,1502,AbnormalType.IMPROVE_CRT_RATE_DMG_UP,TargetType.ONE,2400);learn(x,1268,AbnormalType.VAMPIRIC_ATTACK,TargetType.ONE,1200);learn(x,1356,AbnormalType.MULTI_BUFF,TargetType.PARTY_MEMBER,300);learn(x,1059,AbnormalType.MD_UP,TargetType.ONE,1200);}
Player s=man("Sword",p);eq("[1068, 1077, 1502, 1268]",Arrays.toString(PhantomPartyBuffs.singles(p,s,false,table)));eq("[1068, 1077]",Arrays.toString(PhantomPartyBuffs.singles(h,s,false,table)));eq(true,PhantomPartyBuffs.outclassed(p,s,1077));eq(false,PhantomPartyBuffs.outclassed(p,s,1068));eq(false,PhantomPartyBuffs.outclassed(h,s,1077));m=man("Mage",p);m.mage=true;eq(false,PhantomPartyBuffs.outclassed(p,m,1077));
PhantomHuntersConfig.HUNTER_SUPPORT_FULL_BUFFS=true;eq("[1068, 1077, 1502, 1268]",Arrays.toString(PhantomPartyBuffs.singles(h,s,false,table)));s.buffs=20;eq("[1068, 1077]",Arrays.toString(PhantomPartyBuffs.singles(h,s,false,table)));s.buffs=0;s.target=boss;Clock.now+=5000;eq("[1068, 1077, 1356, 1502, 1268]",Arrays.toString(PhantomPartyBuffs.singles(h,s,false,table)));PhantomHuntersConfig.HUNTER_SUPPORT_FULL_BUFFS=false;
// Прежний напарник-бафер — тоже по ключу.
PhantomData.all.put("Mate",new PhantomTemplate(PhantomTemplate.Role.BUFFER,false));eq(false,PhantomPartyBuffs.full(new Player("Mate")));eq(true,PhantomPartyBuffs.full(p));eq(false,PhantomPartyBuffs.full(h));
// Трёхчасовой набор на месте: сильный чант на 40 минут его не сбивает; нет хоть одного — кастует. По просьбе — тоже.
bard("Over");Player o=man("Over"),live=man("Live",o);Skill combat=learn(o,1536,AbnormalType.IMPROVE_PA_PD_UP,TargetType.PARTY_CLAN,2400);AbnormalType[] kit={AbnormalType.PA_UP,AbnormalType.PD_UP};
for(Player x:List.of(o,live))for(AbnormalType k:kit)x.effects.on.put(9000+k.ordinal(),new BuffInfo(new Skill(9000+k.ordinal(),false,k,10800,TargetType.ONE),x,10800));
long n=t+9000000;eq(List.of(),run(o,n,5));eq(false,PhantomPartyBuffs.canHelp(o,live));live.effects.on.get(9000+AbnormalType.PD_UP.ordinal()).left=2000;eq(List.of(1536),run(o,n+10000,2));
live.effects.on.clear();o.effects.on.clear();for(Player x:List.of(o,live))for(AbnormalType k:kit)x.effects.on.put(9000+k.ordinal(),new BuffInfo(new Skill(9000+k.ordinal(),false,k,10800,TargetType.ONE),x,10800));PhantomPartyBuffs.wish(o,1536,n+20000);eq(List.of(1536),run(o,n+20000,2));
// И самому себе, в одиночку, набор не сбивает.
o=man("Over");o.known.put(1536,combat);for(AbnormalType k:kit)o.effects.on.put(9000+k.ordinal(),new BuffInfo(new Skill(9000+k.ordinal(),false,k,10800,TargetType.ONE),o,10800));eq(List.of(),run(o,n,3));o.effects.on.clear();eq(List.of(1536),run(o,n+5000,3));
// Soul нужен магу, а у воина рядом сбил бы трёхчасовую м. защиту.
o=man("Over");live=man("Live",o);Player w=man("Wiz",o);w.mage=true;learn(o,1365,AbnormalType.IMPROVE_MA_MD_UP,TargetType.PARTY_CLAN,1200);eq(List.of(1365),run(o,n+40000,2));w.effects.on.clear();live.effects.on.clear();live.effects.on.put(1,new BuffInfo(new Skill(1,false,AbnormalType.MD_UP,10800,TargetType.ONE),live,10800));eq(List.of(),run(o,n+60000,3));
// Соклановец вне пати: его долгий баф цел, а каст откладывается; чужой клан и пати не мешают.
o=man("Over");live=man("Live",o);Skill fury=learn(o,1563,AbnormalType.ATTACK_TIME_DOWN,TargetType.PARTY_CLAN,1200);Player mate=new Player("Mate2");o.clan=mate.clan=7;mate.effects.on.put(1086,new BuffInfo(new Skill(1086,false,AbnormalType.ATTACK_TIME_DOWN,10800,TargetType.ONE),mate,10800));World.all.add(mate);
eq(List.of(),run(o,n+80000,20));mate.clan=8;eq(List.of(1563),run(o,n+112000,2));live.effects.on.clear();mate.clan=7;mate.effects.on.clear();eq(List.of(1563),run(o,n+130000,2));live.effects.on.clear();mate.buffs=20;eq(List.of(),run(o,n+140000,2));World.all.clear();
// Два певца в одном тике берут разные песни.
bard("Bard2");Player b1=man("Bard"),b2=man("Bard2",b1),sword=man("Fighter",b1);song(b1,269,264,349);song(b2,269,264,349);sword.fight=true;PhantomSupport.lands=false;PhantomSupport.cast.clear();PhantomPartyBuffs.act(b1,n);PhantomPartyBuffs.act(b2,n);eq(List.of(269,264),PhantomSupport.cast);PhantomSupport.lands=true;
// Просят простой, а кастует он сильный.
eq(1502,PhantomPartyBuffs.stronger(p,s,1077));eq(0,PhantomPartyBuffs.stronger(p,s,1068));
// Чант крита на человеке: Focus и Death Whisper поверх не лягут.
eq(false,PhantomPartyBuffs.blocked(s,AbnormalType.CRITICAL_PROB_UP));s.effects.on.put(1518,new BuffInfo(crit,p,2000));eq(true,PhantomPartyBuffs.blocked(s,AbnormalType.CRITICAL_PROB_UP));eq(true,PhantomPartyBuffs.blocked(s,AbnormalType.CRITICAL_DMG_UP));eq(false,PhantomPartyBuffs.blocked(s,AbnormalType.PA_UP));
// Руда: напарнику даром, охотник закупает сам, лекарю без ключа не нужна.
p.known.get(1356).ore=10;h.known.get(1356).ore=10;eq(120L,PhantomPartyBuffs.oreNeed(p));eq(0L,PhantomPartyBuffs.oreNeed(h));PhantomPartyBuffs.supply(p);eq(0,PhantomCompat.given);PhantomData.all.put("Bard",new PhantomTemplate(PhantomTemplate.Role.BUFFER,false));learn(p,1007,AbnormalType.PA_UP,TargetType.PARTY,1200);PhantomPartyBuffs.supply(p);eq(120,PhantomCompat.given);
// Напарник-Prophet с ключом полных бафов: руда на пророчество есть и у него.
Player pro=man("Mate");pro.known.putAll(h.known);PhantomPartyBuffs.supply(pro);eq(120,PhantomCompat.given);PhantomHuntersConfig.HUNTER_SUPPORT_FULL_BUFFS=true;PhantomPartyBuffs.supply(pro);eq(240,PhantomCompat.given);PhantomHuntersConfig.HUNTER_SUPPORT_FULL_BUFFS=false;
// Хроника без каталога — как раньше.
var none=PhantomPartyBuffs.load(new java.io.File("нет.xml"));eq(true,none.isEmpty());
}}"""


class Engine(unittest.TestCase):
    def test_world(self):
        engine = source("PartyBuffs").replace("System.currentTimeMillis()", "Clock.now")
        engine = nested(body(engine), "PhantomBuffPlan", "Aim", "Buff", "Do", "Member", "Reach", "Scene", "Step", "When")
        head = "import java.io.File;import java.util.concurrent.*;import javax.xml.parsers.DocumentBuilderFactory;import org.w3c.dom.*;\n"
        root = "static final String ROOT=%s;" % ('"' + (ROOT / "phantoms/ct26_highfive/dist/game").as_posix() + '"')
        run_java(self, head + PLAN + engine + WORLD + ENGINE.replace("public class Check{", "public class Check{" + root, 1))


# Жалобы и просьбы с отрицанием: замолчать не просят.
COMPLAINTS = ("песни не висят", "почему не поешь", "ты не поешь", "песен не вижу", "чего не танцуешь", "без песен тяжело спой", "песни спали не забывай", "не забудь спеть песню", "танцы не легли на меня", "why no songs", "dont forget songs",
              "i have no songs", "песни не прекращай", "не прекращай петь песни")


class Words(unittest.TestCase):
    def test_parse(self):
        talk = source("BuffTalk")
        src = "class PhantomBuffTalk{enum Kind{LIST,SILENT,ONLY,NAMED,SING,CHANT}enum Aim{FIGHTER,MAGE,SHIELD,ALL}record Ask(Kind kind,Aim aim,String words,String rest){}\n"
        src += "\n".join(line for line in talk.splitlines() if line.startswith("\tprivate static final"))
        src += "\n".join("\t" + method("BuffTalk", s).strip() for s in ("private static Pattern words(", "static Ask parse(", "private static String asked(", "private static String tidy(", "static int match(", "private static int match(")) + "}\n"
        stems = "".join('ASK.put(%d,List.of(%s));' % (i, ",".join('"%s"' % s for s in e.get("ask").split("|"))) for i, e in entries().items() if e.get("ask"))
        run_java(self, src + """
public class Check{static final Map<Integer,List<String>> ASK=new LinkedHashMap<>();
static void is(String text,Object kind,Object aim){var ask=PhantomBuffTalk.parse(text);String got=ask==null?"null":ask.kind()+(ask.kind()==PhantomBuffTalk.Kind.ONLY?" "+ask.aim():"");String want=kind==null?"null":kind+(aim==null?"":" "+aim);if(!want.equals(got))throw new AssertionError(text+": "+got+" вместо "+want);}
/** Лучшее совпадение среди песен и танцев, как их знают двое бардов. */
static void song(String text,int id){var ask=PhantomBuffTalk.parse(text);if(ask==null||ask.kind()!=PhantomBuffTalk.Kind.NAMED)throw new AssertionError(text+": "+ask);int best=0,len=0;for(var e:ASK.entrySet()){if(e.getKey()>1000)continue;int m=PhantomBuffTalk.match(ask.words(),e.getValue());if(m>len){len=m;best=e.getKey();}}if(best!=id)throw new AssertionError(text+": "+best+" по «"+ask.words()+"»");}
public static void main(String[] a){""" + stems + """
is("какие у тебя бафы","LIST",null);is("что умеешь бафать","LIST",null);is("what buffs do you have","LIST",null);is("какие песни есть","LIST",null);is("список бафов","LIST",null);
is("без песен","SILENT",null);is("не пой","SILENT",null);is("хватит танцев","SILENT",null);is("no songs","SILENT",null);is("stop dancing pls","SILENT",null);is("песни не надо","SILENT",null);is("stop singing","SILENT",null);is("dont sing","SILENT",null);is("выключи танцы","SILENT",null);
"""+"".join('is("%s",null,null);' % s for s in COMPLAINTS)+"""
is("бафни магов и воинов","ONLY","ALL");is("бафни мага",null,null);is("бафни лучника",null,null);is("buff the mage",null,null);is("танец магу","SING",null);is("танцы физам","ONLY","FIGHTER");
for(String[] x:new String[][]{{"бафни всех и за мной","и за мной"},{"стой тут и бафни магов","стой тут и"},{"buff all and follow me","and follow"},{"без песен и за мной","и за мной"},{"бафни всех",""},{"танцы магам",""},{"stop singing",""}}){String rest=PhantomBuffTalk.parse(x[0]).rest();if(!rest.equals(x[1]))throw new AssertionError(x[0]+": осталось «"+rest+"»");}
is("танцы магам","ONLY","MAGE");is("бафы только воинам","ONLY","FIGHTER");is("песни всем","ONLY","ALL");is("dances for mages","ONLY","MAGE");is("buff mages","ONLY","MAGE");is("бафай магов","ONLY","MAGE");
is("шамань","CHANT",null);is("пошамань плиз","CHANT",null);is("chant me","CHANT",null);is("не шамань",null,null);is("our shaman is oom",null,null);is("shaman up","CHANT",null);is("пой","SING",null);is("давай танцы","SING",null);is("sing","SING",null);
is("бафни",null,null);is("buff me",null,null);is("не бафай",null,null);is("привет как дела",null,null);is("",null,null);is("что за баф",null,null);is("какие бафы","LIST",null);is("я вчера на рейде видел как бард без песен помер",null,null);is("какой баф выпал из этого босса",null,null);
song("песню на скорость",268);song("дай танец на крит",269);song("дай песню на хп",304);song("танец на скорость атаки",275);song("танец на скорость каста",276);song("song of wind",268);song("дай маг крит танец",365);song("можешь песню на откат",349);song("dance for attack speed",275);song("песню на мдеф",267);song("song of earth",264);song("танец вампира",310);song("песню на физ деф",264);song("дай танец на физ атаку",271);
}}""")


class Between(unittest.TestCase):
    def test_who_fights(self):
        """Певец и шаман дерутся всегда, Prophet — там, где бафы и так дают; прежний напарник-Prophet и хилер остаются саппортами."""
        parts = "\n".join(method("Support", s) for s in ("static boolean fights(", "private static boolean casting(", "private static boolean calmBuffer(", "private static boolean fightingBuffer(", "private static boolean buffInFight(", "static boolean huntBuffs(Player player, PhantomTemplate", "static Boolean castAround(", "static boolean buffsParty("))
        run_java(self, """
class WorldObject{}class Skill{}class PhantomTemplate{enum Role{HEALER,BUFFER,DAMAGE}Role role;boolean hunter;Object prof;PhantomTemplate(Role r,boolean h){role=r;hunter=h;}Role getRole(){return role;}boolean isHunter(){return hunter;}Object getProfession(){return prof;}}
class Party{Player lead;Player getLeader(){return lead;}boolean containsPlayer(Player p){return true;}}enum Intention{CAST,ATTACK}class Ai{Intention now;Intention getIntention(){return now;}void setIntentionActive(){now=null;}}class PhantomSiege{static boolean on;static PhantomSiege getInstance(){return new PhantomSiege();}boolean inBattle(Player p){return on;}}
class Player extends WorldObject{boolean sit,cast,fight,move,songs,dead,duel,event,stadium;int bare;final Ai ai=new Ai();Ai getAI(){return ai;}void abortCast(){cast=false;}boolean isDead(){return dead;}boolean isInDuel(){return duel;}boolean isOnEvent(){return event;}boolean isInOlympiadMode(){return stadium;}double mp=100;Party party;WorldObject target;boolean isSitting(){return sit;}void standUp(){sit=false;}boolean isCastingNow(){return cast;}boolean isInParty(){return party!=null;}Party getParty(){return party;}boolean isInCombat(){return fight;}boolean isMoving(){return move;}WorldObject getTarget(){return target;}void setTarget(WorldObject t){target=t;}}
class PhantomCompanionManager{static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}Player commanderOf(Player p){return null;}}class X10World{static boolean inPveEvent(Player p){return false;}}class PhantomFarLife{static boolean far;static PhantomFarLife getInstance(){return new PhantomFarLife();}boolean isFar(Player p){return far;}}
class PhantomPartyBuffs{static boolean file=true,sing;static int asked;static boolean loaded(){return file;}static boolean knows(Player p){return p.songs;}static boolean act(Player p,long now){asked++;return sing;}static boolean raid;static boolean boss(Player p,long now){return raid;}}
public class Check{static final int OWN_BUFF_MIN_MP=50,BARE=4;static final long FIGHT_BUFF_GAP=4000,CAST_WATCHDOG=10000;static class State{long castSince=7,refreshUntil,fightBuffAt;boolean sitOrdered;}static boolean may=true;static boolean mayBuff(Player p,long now){return may;}static boolean ordered,dead;static boolean orders(State s,Player p,long now){return ordered;}static boolean raise(State s,Player p,List<Player> m,long now){return dead;}static List<Skill> missingBuffs(Player a,Player b){return Collections.nCopies(b.bare,new Skill());}static final State st=new State();static State state(Player p){return st;}static boolean free,danger,rests;static int buffs,singles;
static boolean freeBuffs(){return free;}static boolean attacked(Player p){return danger;}static List<Player> partyNearby(Player p){return List.of(p);}static double mpPercent(Player p){return p.mp;}
static Player standInHurt(Player p,List<Player> m,int below){return null;}static boolean rest(State s,Player p,Player owner,boolean d,boolean u,boolean w,long now){assert owner==(p.party==null?p:p.party.lead);return rests;}static boolean buff(State s,Player p,List<Player> m,long now){buffs++;return true;}static boolean giveBuffs(State s,Player p,List<Player> m,long now){singles++;return true;}
static boolean cast(State s,Player p,Skill k,Player t,long now){assert t==p;p.setTarget(p);return true;}
""" + parts + """
public static void main(String[] a){var R=PhantomTemplate.Role.BUFFER;Player bard=new Player(),pp=new Player();bard.songs=true;var hunter=new PhantomTemplate(R,true);var mate=new PhantomTemplate(R,false);var healer=new PhantomTemplate(PhantomTemplate.Role.HEALER,true);
assert fights(bard,hunter)&&fights(bard,mate);assert !fights(pp,hunter)&&!fights(pp,mate);free=true;assert fights(pp,hunter)&&!fights(pp,mate)&&!fights(pp,healer)&&!fights(bard,null);PhantomPartyBuffs.file=false;assert !fights(bard,hunter):"хроника без каталога";PhantomPartyBuffs.file=true;mate.prof="BARD";assert !fights(bard,mate):"профессии Essence — своим путём";
assert calmBuffer(bard,1)&&buffs==1&&st.castSince==0;rests=true;assert calmBuffer(bard,1)&&buffs==1;ordered=true;rests=false;assert calmBuffer(bard,1)&&buffs==1:"«хильни» раньше бафов";
// Посреди боя приказ и павший — раньше песни и удара; идущий каст на своего не сбивается, но и не держит вечно.
assert fightingBuffer(bard,1)&&PhantomPartyBuffs.asked==0;ordered=false;dead=true;assert fightingBuffer(bard,1)&&PhantomPartyBuffs.asked==0;dead=false;
pp.party=new Party();pp.target=bard;pp.ai.now=Intention.CAST;assert fightingBuffer(pp,100)&&fightingBuffer(pp,10100)&&PhantomPartyBuffs.asked==0;assert !fightingBuffer(pp,10101)&&PhantomPartyBuffs.asked==1&&pp.ai.now==null;pp.target=new WorldObject();pp.ai.now=Intention.CAST;assert !fightingBuffer(pp,1):"удар по мобу — не каст на своего";pp.ai.now=null;
// Prophet в бою: по «бафни» — сразу, на рейд-боссе и поднятому без бафов — раз в четыре секунды и не из последней маны.
long t=50000;assert !fightingBuffer(pp,t)&&singles==0;st.refreshUntil=t+9;pp.mp=10;assert fightingBuffer(pp,t+1)&&singles==1;st.refreshUntil=0;PhantomPartyBuffs.raid=true;assert !fightingBuffer(pp,t+5000)&&singles==1;pp.mp=60;assert fightingBuffer(pp,t+5000)&&singles==2;assert !fightingBuffer(pp,t+6000)&&fightingBuffer(pp,t+9000)&&singles==3;PhantomPartyBuffs.raid=false;pp.bare=3;assert !fightingBuffer(pp,t+14000);pp.bare=4;assert fightingBuffer(pp,t+19000)&&singles==4;singles=0;PhantomPartyBuffs.asked=0;
// Ману бережёт только ради своей пати.
assert buffsParty(pp)&&!buffsParty(bard);pp.duel=true;assert !buffsParty(pp);pp.duel=false;pp.event=true;assert !buffsParty(pp);pp.event=false;pp.stadium=true;assert !buffsParty(pp);pp.stadium=false;PhantomSiege.on=true;assert !buffsParty(pp);PhantomSiege.on=false;
bard.sit=true;assert fightingBuffer(bard,1)&&!bard.sit&&PhantomPartyBuffs.asked==0:"сел отдохнуть — встаёт";bard.sit=st.sitOrdered=true;assert fightingBuffer(bard,1)&&bard.sit:"велено сидеть";danger=true;assert fightingBuffer(bard,1)&&!bard.sit;assert !fightingBuffer(bard,1)&&PhantomPartyBuffs.asked==1:"петь нечего — бьёт";
Player s=new Player();PhantomPartyBuffs.asked=0;assert !huntBuffs(s,hunter,1)&&PhantomPartyBuffs.asked==1&&singles==0;s.party=new Party();s.party.lead=s;assert huntBuffs(s,hunter,1)&&singles==1:"лидер бафает своих";s.mp=49;assert !huntBuffs(s,hunter,1);s.mp=100;s.fight=true;assert !huntBuffs(s,hunter,1)&&singles==1:"в бою — только песни";s.fight=false;s.move=true;int was=PhantomPartyBuffs.asked;assert !huntBuffs(s,hunter,1)&&PhantomPartyBuffs.asked==was:"на бегу — ничего";s.move=false;PhantomFarLife.far=true;assert !huntBuffs(s,hunter,1);PhantomFarLife.far=false;assert !huntBuffs(s,healer,1);
WorldObject mob=new WorldObject();s.target=mob;assert castAround(s,new Skill(),1)&&s.target==mob:"цель боя та же";s.sit=true;assert castAround(s,new Skill(),1)==null&&!s.sit;}}""")

    def test_hooks(self):
        """Дерущийся бафер идёт веткой бойца, и обе её точки бафов ведут сюда."""
        think = method("CompanionManager", "private void think(")
        fights = think.index("final boolean fights = PhantomSupport.fights(phantom, template);")
        support = think.index("if (PhantomSupport.isSupport(template) && !fights && !armed)")
        self.assertLess(fights, think.index("final boolean armed = !fights && "))
        self.assertLess(support, think.index("PhantomSupport.combatBuff(phantom, template, enemy, now)"))
        self.assertLess(fights, support)
        self.assertIn("return calmBuffer(phantom, now);", method("Support", "static boolean routineBuffs("))
        self.assertIn("return fightingBuffer(phantom, now);", method("Support", "static boolean combatBuff("))
        self.assertIn("PhantomPartyBuffs.act(phantom, now) || giveBuffs(", method("Support", "private static boolean buff("))
        self.assertIn("PhantomPartyBuffs.order(phantom, state.refreshUntil);", method("Support", "static String orderBuff("))
        hunters = source("HunterManager")
        self.assertIn("PhantomSupport.huntBuffs(player, hunter.template, now)", hunters)
        self.assertLess(hunters.index("(PhantomRaid.getInstance().raidOf(player) != null) && PhantomSupport.huntBuffs(player, now)"), hunters.index("PhantomRaid.getInstance().drive(player, now)"), "рейд и походы ведут лидера сами")
        self.assertIn("!PhantomSupport.buffsParty(phantom) ||", (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PersonalRoles.java").read_text(encoding="utf-8"))
        for path in ("private static boolean buff(", "private static boolean healerBuffs("):
            self.assertIn("PhantomPartyBuffs.supply(phantom);", method("Support", path), "руда нужна и тому, кто не дерётся")
        chat = source("Chat")
        self.assertEqual(chat.count("PhantomBuffTalk.onChat("), 2)
        self.assertLess(chat.index("PhantomBuffTalk.onChat(speaker, phantoms"), chat.index("final List<Order> orders = PhantomOrders.parse(text);"), "«танцы магам» раньше простого «бафни»")

    def test_free_set_role(self):
        """Бесплатный набор: шаману с оружием — воинский, с посохом — как прежде."""
        role = method("BufferSets", "public static String classRole(")
        sets = "\n".join(line for line in source("BufferSets").splitlines() if "_CLASSES = Set.of" in line)
        run_java(self, """enum PlayerClass{OVERLORD,CARDINAL,DUELIST,ARCHMAGE}class Player{PlayerClass c;boolean staff;Player(PlayerClass x,boolean s){c=x;staff=s;}PlayerClass getPlayerClass(){return c;}boolean isMageClass(){return c!=PlayerClass.DUELIST;}}class PhantomHunterOutfit{static boolean caster(Player p){return p.staff;}}
public class Check{""" + sets + role + """
public static void main(String[] a){assert classRole(new Player(PlayerClass.OVERLORD,false)).equals("FIGHTER");assert classRole(new Player(PlayerClass.OVERLORD,true)).equals("HEALER");assert classRole(new Player(PlayerClass.CARDINAL,true)).equals("HEALER");assert classRole(new Player(PlayerClass.DUELIST,false)).equals("FIGHTER");assert classRole(new Player(PlayerClass.ARCHMAGE,true)).equals("MAGE");}}""")


class Chat(unittest.TestCase):
    def test_answers(self):
        """Приказ во фразе не теряется, вместо закрытого простого обещан сильный, чего не умеет — в том признаётся."""
        talk = nested(body(source("BuffTalk")), "PhantomBuffPlan", "Aim")
        stems = "".join('B.put(%d,new PhantomPartyBuffs.Entry(%d,"%s",List.of(%s)));' % (i, i, e.get("name"), ",".join('"%s"' % s for s in e.get("ask").split("|"))) for i, e in entries().items())
        run_java(self, talk + """
class PhantomBuffPlan{enum Aim{FIGHTER,MAGE,SHIELD,ALL}}enum ChatType{PARTY,WHISPER}record CreatureSay(Player who,ChatType how,String name,String text){}
class Skill{boolean dance;Skill(boolean d){dance=d;}boolean isDance(){return dance;}}class Party{final List<Player> all=new ArrayList<>();void broadcastCreatureSay(CreatureSay s,Player p){Check.said.add(s.text());}}
class Player{final Set<Integer> known=new HashSet<>();Party party;Party getParty(){return party;}boolean isInParty(){return party!=null;}String getName(){return "P";}Skill getKnownSkill(int i){return known.contains(i)?new Skill(i<1000):null;}void sendPacket(CreatureSay s){Check.said.add("шёпот "+s.text());}}
class PhantomTemplate{enum Role{HEALER,BUFFER,DAMAGE}final Role role;PhantomTemplate(Role r){role=r;}Role getRole(){return role;}Object getProfession(){return null;}}
class PhantomPartyPlan{enum Kind{SHAMAN,BARD}}class PhantomPartyRoster{static PhantomPartyPlan.Kind kindOf(Player p){return p.known.stream().anyMatch(i->i<1000)?PhantomPartyPlan.Kind.BARD:PhantomPartyPlan.Kind.SHAMAN;}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}}
class PhantomOrders{static String normalize(String s){return s;}static String withoutNames(String s){return s;}static List<String> parse(String s){List<String> r=new ArrayList<>();if(s.contains("за мной"))r.add("FOLLOW");if(s.contains("стой"))r.add("STAY");if((" "+s+" ").contains(" хп "))r.add("HEAL");return r;}}
class PhantomSupport{static int asked;static boolean canBuff(Player p){return !p.known.isEmpty();}static String orderBuff(Player p){asked++;return "";}static boolean hasSkillSupply(Player p,Skill s){return true;}static boolean outclassed(Player a,Player b,int id){return PhantomPartyBuffs.stronger(a,b,id)!=0;}}
class PhantomPartyBuffs{record Entry(int id,String name,List<String> ask){}static final Map<Integer,Entry> B=new LinkedHashMap<>();static final List<Object> did=new ArrayList<>();static{""" + stems + """}
static boolean loaded(){return true;}static Map<Integer,Entry> entries(){return B;}static Object reach(Skill s){return s.dance?"":null;}static boolean knows(Player p){return p.known.stream().anyMatch(i->i<1000);}static boolean has(Player a,Player b,int id){return false;}static void silent(Player p,boolean s){did.add("тихо "+s);}static void only(Player p,PhantomBuffPlan.Aim a){did.add(a);}static void wish(Player p,int id,long now){did.add(id);}static int stronger(Player a,Player b,int id){return id==1068&&a.known.contains(1499)?1499:0;}}
public class Check{static final List<String> said=new ArrayList<>();
static String ask(Player speaker,Player buffer,String text){said.clear();PhantomPartyBuffs.did.clear();boolean done=PhantomBuffTalk.onChat(speaker,Map.of(new PhantomTemplate(PhantomTemplate.Role.BUFFER),buffer),List.of(),text,false);return done+" "+PhantomPartyBuffs.did+" "+said;}
static void eq(String want,String got){if(!want.equals(got))throw new AssertionError("ждали "+want+", вышло "+got);}
public static void main(String[] a){Party party=new Party();Player me=new Player(),bard=new Player(),pp=new Player();me.party=bard.party=pp.party=party;bard.known.addAll(List.of(268,269,304));pp.known.addAll(List.of(1068,1499,1204));
eq("true [ALL, тихо false] [ок, бафаю всех]",ask(me,pp,"бафни всех"));eq("false [ALL, тихо false] []",ask(me,pp,"бафни всех и за мной"));eq("false [MAGE, тихо false] []",ask(me,pp,"стой тут и бафни магов"));eq("false [тихо true] []",ask(me,bard,"без песен и за мной"));
eq("true [304] [ок, ща Song of Vitality]",ask(me,bard,"дай песню на хп"));eq("false [268] []",ask(me,bard,"песню на скорость и за мной"));eq("true [] [такого не умею]",ask(me,bard,"спой на скорость атаки"));
eq("true [1499] [ок, ща Improved Combat]",ask(me,pp,"кинь баф майт"));eq("true [1204] [ок, ща Wind Walk]",ask(me,pp,"баф на скорость"));eq("false [] []",ask(me,pp,"бафни мага"));eq("false [] []",ask(me,pp,"бафни меня"));eq("false [] []",ask(new Player(),bard,"песни всем"));}}""")


class Catalog(unittest.TestCase):
    def test_file(self):
        """Каждая ветка баферов чем-то бафает и воинов, и магов; просьбы записаны строчными без «ё», как их слышит разборщик."""
        known = entries()
        self.assertEqual(len(known), len(list(ET.parse(CATALOG).getroot())), "умение записано дважды")
        for e in known.values():
            self.assertIn(e.get("for"), ("fighter", "mage", "shield", "all"))
            self.assertIn(e.get("when") or "always", ("always", "boss", "hurt"))
            self.assertEqual(e.get("ask"), e.get("ask").lower().replace("ё", "е"))
        for branch in (SWS, BD, WC, OL):
            self.assertFalse(set(branch) - set(known))
            for aim in ("fighter", "mage"):
                self.assertTrue(any(known[i].get("for") in (aim, "all") and not known[i].get("when") for i in branch))


if __name__ == "__main__":
    unittest.main()