# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Бафы пешек слушают выключатели: нет ни баффера в городе, ни бафов доски — нет и бесплатного набора (docs/PHANTOMS.md, 4.206)."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

from tests.guest_stub import with_guests

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
JAVA = Path(os.environ.get("JAVA_HOME", "")) / "bin"


def method(source, signature):
    """Метод целиком: от сигнатуры до парной скобки."""
    start = source.index(signature)
    depth, i = 0, source.index("{", start)
    while True:
        depth += {"{": 1, "}": -1}.get(source[i], 0)
        i += 1
        if not depth:
            return source[start:i]


SUPPORT = (CORE / "PhantomSupport.java").read_text(encoding="utf-8").replace("\r\n", "\n")
MANAGER = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8").replace("\r\n", "\n")

HEAD = """
import java.io.*;import java.util.*;import java.util.concurrent.*;import java.util.logging.*;
class Skill{final int id;Skill(int i){id=i;}}
enum Phase{HUNT,PARTY,TOWN}
class Hunter{long red;boolean needBuff;int buffPeak;long buffCheckAt,rebuffAt;Phase phase=Phase.HUNT;}
class PhantomTemplate{enum Role{HEALER,BUFFER}}
class Player{int id=1;double mp=100;boolean sit,move,fight,cast,dead,asked;boolean isDead(){return dead;}boolean isReviveRequested(){return asked;}String getName(){return "Grom";}int getObjectId(){return id;}boolean isSitting(){return sit;}boolean isMoving(){return move;}boolean isInCombat(){return fight;}boolean isCastingNow(){return cast;}}
class PhantomHunterOutfit{static int armed;static void rearm(Player p){armed++;}}
"""


def java(name, code):
    with tempfile.TemporaryDirectory() as tmp:
        Path(tmp, name + ".java").write_text(with_guests(code), encoding="utf-8")
        for args in ([str(JAVA / "javac"), "-encoding", "UTF-8", name + ".java"], [str(JAVA / "java"), "-ea", name]):
            run = subprocess.run(args, cwd=tmp, capture_output=True, timeout=120)
            if run.returncode:
                raise AssertionError((run.stdout + run.stderr).decode("utf-8", "replace")[-3000:])


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class FreeBuffs(unittest.TestCase):
    def test_switches(self):
        """Набор есть, пока включён хотя бы один выключатель; нет файла — удобство есть."""
        java("Switches", HEAD + """
public class Switches{
static final Logger LOGGER=Logger.getLogger("t");static final String TOWN_CONFIG="town.ini",BOARD_CONFIG="board.ini";static Boolean _townBuffer,_boardBuffs;
static class PhantomSupport{}
""" + "\n".join(method(SUPPORT, s) for s in ("static boolean townBuffer()", "private static boolean switchedOn(", "static boolean freeBuffs()")) + """
static boolean ask(String town,String board)throws Exception{_townBuffer=_boardBuffs=null;put("town.ini",town);put("board.ini",board);return freeBuffs();}
static void put(String f,String s)throws Exception{if(s==null)new File(f).delete();else try(Writer w=new FileWriter(f)){w.write(s);}}
public static void main(String[] a)throws Exception{
String on="CustomCommunityBoard = True\\nCommunityEnableBuffs = True\\n",off="CustomCommunityBoard = True\\nCommunityEnableBuffs = False\\n",none="CustomCommunityBoard = False\\nCommunityEnableBuffs = True\\n";
assert ask(null,null);assert ask("TownBuffer = True",off);assert ask("TownBuffer = False",on);assert ask("TownBuffer = False",null);
assert !ask("TownBuffer = False",off);assert !ask("TownBuffer = false ",none);}}
""")

    def test_hunter(self):
        """Без набора охотник не бафается даром, а кастует свои бафы: стоя, вне боя и только не в пати."""
        java("Keep", HEAD + """
public class Keep{
static final long BUFF_CHECK=20000,OWN_BUFF_GAP=3000,REBUFF_GAP=300000;static final Logger LOGGER=Logger.getLogger("t");static int packs,own;static boolean free,can=true;
static class PhantomSupport{static boolean freeBuffs(){return free;}static boolean buffSelf(Player p,long now){if(can)own++;return can;}}
static int buff(Player p){packs++;return 10;}static int buffsOn(Player p){return 0;}
""" + method(MANAGER, "private void keepBuffs(") + """
public static void main(String[] a){Keep k=new Keep();Hunter h=new Hunter();Player p=new Player();
free=true;h.needBuff=true;k.keepBuffs(h,p,1);assert packs==1&&h.buffPeak==10;k.keepBuffs(h,p,30000);assert packs==2:"набор слетел";
free=false;h=new Hunter();h.needBuff=true;k.keepBuffs(h,p,1);assert packs==2&&h.buffPeak==0&&!h.needBuff&&PhantomHunterOutfit.armed==2:"даром ничего";
k.keepBuffs(h,p,10000);assert own==0;k.keepBuffs(h,p,20001);assert own==1&&h.buffCheckAt==23001:h.buffCheckAt;
p.fight=true;k.keepBuffs(h,p,23001);assert own==1;p.fight=false;p.move=true;k.keepBuffs(h,p,24000);assert own==1&&h.buffCheckAt==27000:"на бегу — скоро снова";
p.move=false;can=false;k.keepBuffs(h,p,27000);assert h.buffCheckAt==47000:"нечем — обычная пауза";
can=true;h.phase=Phase.PARTY;k.keepBuffs(h,p,47000);assert own==1&&h.buffCheckAt==67000:"в пати бафает саппорт";assert packs==2;}}
""")

    def test_own_buff(self):
        """Свой баф — кастом, из лишней маны, стоя."""
        java("Self", HEAD + """
public class Self{
static final int OWN_BUFF_MIN_MP=50;static class State{}static final Map<Integer,State> STATES=new ConcurrentHashMap<>();static List<Skill> missing=new ArrayList<>();static List<Integer> cast=new ArrayList<>();
static double mpPercent(Player p){return p.mp;}static List<Skill> missingBuffs(Player a,Player b){assert a==b;return missing;}static boolean cast(State s,Player p,Skill k,Player t,long now){assert t==p;cast.add(k.id);return true;}
""" + method(SUPPORT, "private static State state(") + method(SUPPORT, "static boolean buffSelf(") + """
public static void main(String[] a){Player p=new Player();assert !buffSelf(p,1);missing.add(new Skill(1204));missing.add(new Skill(1040));assert buffSelf(p,1)&&cast.equals(List.of(1204));
p.mp=49;assert !buffSelf(p,1);p.mp=50;p.sit=true;assert !buffSelf(p,1);p.sit=false;p.move=true;assert !buffSelf(p,1);assert cast.size()==1;}}
""")

    def test_healer_in_party(self):
        """Хилер бафает пати после хила: по просьбе — сразу, сам — пока его не бьют и мана есть."""
        act = method(SUPPORT, "static boolean act(")
        tail = act[act.rindex("if (role == PhantomTemplate.Role.HEALER)"):]
        java("Party", HEAD + """
class PhantomPartyBuffs{static void supply(Player p){}}
public class Party{
static final int OWN_BUFF_MIN_MP=50;static boolean heal,routine;static int given,buffed;static class State{long refreshUntil;}static final State state=new State();
static boolean buffAllowed=true;static boolean mayBuff(Player p,long now){return buffAllowed;}static double mpPercent(Player p){return p.mp;}static boolean healNormally(State s,Player p,List<Player> m,long n){return heal;}static boolean routineBuffs(Player p,Object f,long n){return routine;}
static boolean giveBuffs(State s,Player p,List<Player> m,long n){given++;return true;}static boolean buff(State s,Player p,List<Player> m,long n){buffed++;return true;}static boolean instead;static boolean standIn(Player p,long n){return instead;}
""" + method(SUPPORT, "private static boolean healerBuffs(") + """
static boolean act(Player phantom,PhantomTemplate.Role role,Object profession,boolean attacked){final List<Player> members=List.of();final long now=1;
""" + tail + """
public static void main(String[] a){Player p=new Player();var H=PhantomTemplate.Role.HEALER;
assert act(p,H,null,false)&&given==1;assert !act(p,H,null,true)&&given==1:"бьют его самого";p.mp=49;assert !act(p,H,null,false)&&given==1:"мана на хил";
state.refreshUntil=2;assert act(p,H,null,true)&&given==2:"попросили — бафает";p.mp=80;heal=true;assert act(p,H,null,true)&&given==2:"сначала хил";heal=false;state.refreshUntil=1;assert !act(p,H,null,true)&&given==2:"просьба кончилась";
buffAllowed=false;assert !act(p,H,null,false)&&given==2;buffAllowed=true;assert !act(p,H,new Object(),false)&&given==2:"у профессии свои бафы";assert act(p,PhantomTemplate.Role.BUFFER,null,true)&&buffed==1;instead=true;assert act(p,PhantomTemplate.Role.BUFFER,null,true)&&buffed==1:"за лекаря — сперва хил";}}
""")


    def test_rest_after_healing(self):
        """Хилер не садится на MP, пока есть кого и чем лечить; сидя встаёт только ради тяжёлого."""
        java("Rest", HEAD + """
class PhantomStyle{static int at;static int healAt(Player p){return at;}}
public class Rest{
static final int PACE_HEAL_HP=85;static double hpPercent(Player p){return p.mp;}static Skill heal=new Skill(1217);static Skill usableHeal(Player p){return heal;}
static final int RESURRECTION=1016;static Skill res=new Skill(1016);static Skill usable(Player p,int id){return res;}static Skill affordableHeal(Player p){return heal;}
""" + method(SUPPORT, "private static boolean needsHealer(") + method(SUPPORT, "private static boolean stillHurt(") + """
public static void main(String[] a){Player h=new Player(),t=new Player();var H=PhantomTemplate.Role.HEALER;List<Player> m=List.of(h,t);
assert !stillHurt(h,H,m);t.mp=84;assert stillHurt(h,H,m);assert !stillHurt(h,PhantomTemplate.Role.BUFFER,m);heal=null;assert !stillHurt(h,H,m):"лечить нечем — отдыхать";heal=new Skill(1);
h.sit=true;assert !stillHurt(h,H,m);h.sit=false;PhantomStyle.at=60;assert !stillHurt(h,H,m):"приучен лечить позже";t.mp=59;assert stillHurt(h,H,m);
t.mp=100;t.dead=true;assert stillHurt(h,H,m):"поднять";t.asked=true;assert !stillHurt(h,H,m):"рес предложен, друг отошёл";t.asked=false;res=null;assert !stillHurt(h,H,m):"на рес нет маны — копит";}}
""")

    def test_corner(self):
        """Своего за углом саппорт обходит сам, но недоступный не держит его вечно; моба и себя это не касается."""
        java("Corner", """
import java.util.*;class Creature{int id;int getObjectId(){return id;}}class Monster extends Creature{}class Skill{}enum How{FOLLOW,NONE}
class Ai{Creature follow;void setIntentionFollow(Creature c){follow=c;}}class Player extends Creature{boolean dead,sit;Ai ai=new Ai();Creature target;Player(int i){id=i;}boolean isDead(){return dead;}boolean isSitting(){return sit;}void standUp(){sit=false;}void setRunning(){}Ai getAI(){return ai;}void setTarget(Creature c){target=c;}}
class GeoEngine{static Set<Creature> hidden=new HashSet<>();static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Creature a,Creature b){return !hidden.contains(b);}}
class X10World{static boolean inPveEvent(Player p){return false;}static List<Player> pveAllies(Player p,int r){return List.of();}}
class PhantomCompat{static int casts;static boolean self;static boolean coreResLock(){return true;}static boolean isSelfTarget(Skill s){return self;}static boolean useMagic(Player p,Skill s,boolean a,boolean b){casts++;return true;}}
class PhantomCompanionManager{static boolean stay;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean stays(Player p){return stay;}static boolean near;static boolean inReach(Player p,Creature t,int range){return near;}}
class SupportResurrection{static int res;static boolean useMagic(Player p,Skill s,Creature t){res++;return true;}}
public class Corner{static final int SUPPORT_RANGE=900,BUFF_REACH=400;static final long CAST_WATCHDOG=10000;static class State{long castSince;Map<Integer,long[]> corners=new HashMap<>();}
""" + method(SUPPORT, "private static boolean aroundCorner(") + method(SUPPORT, "private static boolean gaveUp(") + method(SUPPORT, "private static boolean cutOff(") + method(SUPPORT, "private static boolean reachable(") + method(SUPPORT, "private static boolean cast(") + """
public static void main(String[] a){State s=new State();Player h=new Player(1),t=new Player(2),u=new Player(3);Skill k=new Skill();
assert cast(s,h,k,t,1)&&PhantomCompat.casts==1&&h.ai.follow==null;GeoEngine.hidden.add(t);
assert cast(s,h,k,t,1000)&&PhantomCompat.casts==1&&h.ai.follow==t:"идёт к нему";for(int i=2;i<=11;i++)assert cast(s,h,k,t,i*1000)&&PhantomCompat.casts==1:i;
h.ai.follow=null;cast(s,h,k,t,12000);assert h.ai.follow==null&&PhantomCompat.casts==2:"не дошёл — не держит";cast(s,h,k,t,32001);assert h.ai.follow==t&&PhantomCompat.casts==2:"потом пробует снова";
h.ai.follow=null;cast(s,h,k,u,32002);assert PhantomCompat.casts==3:"видимому — сразу";h.sit=true;cast(s,h,k,t,32003);assert h.ai.follow==null&&!h.sit:"сначала встаёт";
PhantomCompat.self=true;cast(s,h,k,t,33000);assert PhantomCompat.casts==4&&h.ai.follow==null:"скилл вокруг себя";PhantomCompat.self=false;Monster m=new Monster();GeoEngine.hidden.add(m);cast(s,h,k,m,34000);assert PhantomCompat.casts==5&&h.ai.follow==null;
t.dead=true;s=new State();cast(s,h,k,t,40000);assert SupportResurrection.res==0&&h.ai.follow==t:"к павшему тоже подходит";GeoEngine.hidden.clear();cast(s,h,k,t,41000);assert SupportResurrection.res==1;
t.dead=false;s=new State();h.ai.follow=null;GeoEngine.hidden.addAll(List.of(t,u));for(int i=0;i<=10;i++){cast(s,h,k,t,50000+i*1000);cast(s,h,k,u,50000+i*1000);}assert !gaveUp(s,t,60000);cast(s,h,k,t,61000);assert gaveUp(s,t,61000)&&!gaveUp(s,u,61000);cast(s,h,k,u,61000);assert gaveUp(s,u,61000):"срок у каждого свой";
h.ai.follow=null;final int before=PhantomCompat.casts;cast(s,h,k,t,62000);cast(s,h,k,u,62000);assert h.ai.follow==null&&PhantomCompat.casts==before+2;assert gaveUp(s,t,81000)&&!gaveUp(s,t,81001);
GeoEngine.hidden.remove(t);cast(s,h,k,t,63000);GeoEngine.hidden.add(t);cast(s,h,k,t,64000);assert h.ai.follow==t:"вышел из-за угла — счёт заново";
s=new State();cast(s,h,k,t,65000);cast(s,h,k,t,80000);assert !gaveUp(s,t,80000):"лечил другого — срок не шёл";
s=new State();assert reachable(s,h,t,1);for(int i=0;i<12;i++)cast(s,h,k,t,i*1000);assert !reachable(s,h,t,11000)&&reachable(s,h,new Player(4),11000):"сдался — браться незачем";
PhantomCompanionManager.stay=true;s=new State();h.ai.follow=null;cast(s,h,k,t,70000);assert h.ai.follow==null:"велено стоять";assert !reachable(s,h,t,70000);GeoEngine.hidden.clear();assert reachable(s,h,t,70000);PhantomCompanionManager.stay=false;
for(int i=0;i<11;i++)aroundCorner(s,-2,80000+i*1000);assert !cutOff(s,h,t,600,90000)&&reachable(s,h,t,90000):"ещё идёт";aroundCorner(s,-2,91000);assert cutOff(s,h,t,600,91000)&&!reachable(s,h,t,91000)&&reachable(s,h,u,91000):"видно, но не подойти";
PhantomCompanionManager.near=true;assert reachable(s,h,t,92000):"подошёл сам";PhantomCompanionManager.near=false;assert !reachable(s,h,t,111000)&&reachable(s,h,t,111001):"потом пробует снова";}}
""")

    def test_mana(self):
        """Ману держит тому, до кого достаёт: пустой маг за углом не оставляет без неё остальных."""
        java("Mana", """
import java.util.*;class Skill{}class State{}class Player{final int mp;final boolean mage;boolean dead,elder;Player(int m,boolean g){mp=m;mage=g;}Skill getKnownSkill(int id){return mp==5||elder?new Skill():null;}boolean isDead(){return dead;}boolean isMageClass(){return mage;}}
public class Mana{static final int RECHARGE=1013,RECHARGE_BELOW_MP=50;static final Set<Player> hidden=new HashSet<>();static double mpPercent(Player p){return p.mp;}static boolean reachable(State s,Player p,Player t,long now){return !hidden.contains(t);}
""" + method(SUPPORT, "private static Player drained(") + """
public static void main(String[] a){Player h=new Player(5,true),far=new Player(10,true),near=new Player(30,true),sword=new Player(20,false),full=new Player(60,true);List<Player> all=List.of(h,far,near,sword,full);State s=new State();
assert drained(s,h,all,1)==far;hidden.add(far);assert drained(s,h,all,1)==near;assert drained(s,h,List.of(h,far,sword),1)==sword;assert drained(s,h,List.of(h,far,full),1)==null;hidden.clear();far.elder=true;assert drained(s,h,all,1)==near:"старейшине Recharge не льют";}}
""")

    def test_who_first(self):
        """Видимый тяжёлый раньше невидимого, невидимый тяжёлый раньше царапины."""
        java("First", """
public class First{
""" + method(SUPPORT, "private static boolean worse(") + """
public static void main(String[] a){assert worse(99,false,100,false)&&worse(80,true,100,false)&&!worse(100,false,100,false);
assert worse(40,false,30,true)&&!worse(30,true,40,false):"видимый при смерти";assert worse(30,true,60,false)&&!worse(60,false,30,true):"у видимого царапина";
assert worse(20,true,30,true)&&!worse(40,true,30,true)&&worse(20,false,30,false)&&worse(60,false,70,true);}}
""")

    def test_step_is_not_a_cast(self):
        """Шаг к цели за углом — не баф, не выполненный приказ и не повод кричать «ресаю»."""
        java("Step", """
import java.util.*;import java.util.concurrent.*;enum Kind{SELF,TARGET}enum Heal{A}
class Skill{final int id;Kind kind=Kind.TARGET;Skill(int i){id=i;}Kind getTargetType(){return kind;}int getAffectRange(){return 0;}}
class Player{final int id;boolean dead,revive;double hp=90;List<String> party=new ArrayList<>();Player(int i){id=i;}boolean isInParty(){return true;}Object getParty(){return "p";}int getObjectId(){return id;}boolean isDead(){return dead;}boolean isReviveRequested(){return revive;}boolean isMageClass(){return false;}boolean isSitting(){return false;}String getName(){return "P"+id;}Skill getKnownSkill(int s){return null;}double calculateDistance2D(Player p){return 0;}}
class World{static Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);}}
class PhantomHunterOutfit{static boolean caster(Player p){return p.isMageClass();}}class PhantomPartyBuffs{static int[] singles(Player b,Player m,boolean c,int[] t){return t;}static boolean outclassed(Player b,Player m,int id){return false;}}
public class Step{
static final int SUPPORT_RANGE=900,RESURRECTION=1016;static final int[] STRONG_HEALS={},FAST_HEALS={},FIGHTER_BUFFS={1068,1086},MAGE_BUFFS={};static final Map<Integer,Integer> REPLACED_BY=Map.of();static final long BUFF_GIVE_UP=600000,BUFF_SETTLE=8000;
static class State{long castSince;int resTarget,healTarget;long resUntil=99999,healUntil=99999,refreshUntil=99999;Set<Long> refreshed=new HashSet<>();Map<Long,long[]> buffAttempts=new HashMap<>();}
static boolean walking;static Set<Player> hidden=new HashSet<>();static boolean reachable(State s,Player p,Player t,long now){return !hidden.contains(t);}static List<String> said=new ArrayList<>();static List<Integer> done=new ArrayList<>();static Skill own;
static boolean cast(State s,Player p,Skill k,Player t,long now){if(k==null)return false;if(walking){s.castSince=0;return true;}s.castSince=now;done.add(k.id);return true;}
static void partySay(Player p,String t){said.add(t);}static Skill usable(Player p,int id){return own!=null&&own.id==id?own:new Skill(id);}static Skill firstUsable(Player p,int[] ids,Integer skip){return new Skill(1217);}
static boolean claimRes(Player a,Player b,long n,boolean f){return true;}static double hpPercent(Player p){return p.hp;}static boolean needsBuff(State s,Player m,Skill k,long now){return !s.refreshed.contains(((long)m.id<<32)|k.id);}
""" + "".join(method(SUPPORT, s) for s in ("private static void sayRes(", "private static boolean selfOnly(", "private static boolean orders(", "private static boolean giveBuffs(", "private static boolean giveInOrder(", "private static boolean reaches(", "private static int[] buffsFor(", "static boolean outclassed(")) + """
public static void main(String[] a){State s=new State();Player h=new Player(1),t=new Player(2);World.all.put(1,h);World.all.put(2,t);
walking=true;t.dead=true;s.resTarget=2;for(int i=1;i<9;i++)assert orders(s,h,i);assert said.isEmpty()&&s.resTarget==2:said;walking=false;assert orders(s,h,9)&&said.equals(List.of("ресаю P2"))&&s.resTarget==0;
t.dead=false;walking=true;s.healTarget=2;assert orders(s,h,10)&&s.healTarget==2;walking=false;assert orders(s,h,11)&&s.healTarget==0;
walking=true;for(int i=12;i<20;i++)assert giveBuffs(s,h,List.of(h,t),i);assert s.refreshed.isEmpty()&&s.buffAttempts.isEmpty():"шёл — не бафал";walking=false;done.clear();for(int i=20;i<24;i++)assert giveBuffs(s,h,List.of(h,t),i);assert done.equals(List.of(1068,1086,1068,1086)):done;assert !giveBuffs(s,h,List.of(h,t),25);
s=new State();done.clear();own=new Skill(1086);own.kind=Kind.SELF;for(int i=30;i<33;i++)assert giveBuffs(s,h,List.of(h,t),i);assert !giveBuffs(s,h,List.of(h,t),33)&&done.equals(List.of(1068,1068,1086)):"личный баф — только себе "+done;
own=null;s=new State();done.clear();hidden.add(t);Player u=new Player(3);giveBuffs(s,h,List.of(h,t,u),40);assert s.refreshed.isEmpty()||s.refreshed.stream().allMatch(x->(x>>32)==3):"до кого не дойти — пропускает";t.dead=true;s.resTarget=2;s.healTarget=0;assert !orders(s,h,41)&&s.resTarget==2:"рес ждёт, пока труп видно";}}
""")


if __name__ == "__main__":
    unittest.main()