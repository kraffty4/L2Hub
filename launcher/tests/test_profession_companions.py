# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Напарники по профессии (Essence): бафы, поводок, очередь атак, отход, следование без пола, ключ PhantomProfessionBoosts.

Настоящие методы ядра и PhantomCompat Essence на заглушках Mobius со своими часами."""
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "java/org/l2jmobius/gameserver/managers/phantom"
CORE = ROOT / "phantoms/core" / PACKAGE
CHRONICLES = ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow")
JAVA = Path(os.environ.get("JAVA_HOME", "")) / "bin"


def read(path):
    return path.read_text(encoding="utf-8").replace("\r\n", "\n")


SUPPORT, MANAGER, TACTICS, RETREAT = (read(CORE / f"{name}.java") for name in ("PhantomSupport", "PhantomCompanionManager", "PhantomTactics", "PhantomMageRetreat"))
ESSENCE = read(ROOT / "phantoms/ess_crow" / PACKAGE / "PhantomCompat.java")


def method(source, signature):
    """Метод целиком: от сигнатуры до парной скобки."""
    start = source.index(signature)
    depth, i = 0, source.index("{", start)
    while True:
        depth += {"{": 1, "}": -1}.get(source[i], 0)
        i += 1
        if not depth:
            return source[start:i] + "\n"


def cut(source, start, end):
    at = source.index(start)
    return source[at:source.index(end, at) + len(end)] + "\n"


def java(name, code):
    with tempfile.TemporaryDirectory() as tmp:
        Path(tmp, name + ".java").write_text(code, encoding="utf-8")
        for args in ([str(JAVA / "javac"), "-encoding", "UTF-8", "-nowarn", name + ".java"], [str(JAVA / "java"), "-ea", "-Dstderr.encoding=UTF-8", name]):
            run = subprocess.run(args, cwd=tmp, capture_output=True, timeout=120)
            if run.returncode:
                raise AssertionError((run.stdout + run.stderr).decode("utf-8", "replace")[-3500:])


BUFFS = """
import java.util.*;import java.util.function.*;import java.util.stream.*;
enum Intention{ACTIVE,CAST}enum ZoneId{PEACE}enum AbnormalType{NONE}
class BuffInfo{final Skill s;final long at;BuffInfo(Skill k,long t){s=k;at=t;}Skill getSkill(){return s;}int getTime(){return (int)(s.time-(Buffs.now-at)/1000);}}
class Effects{final Map<Integer,BuffInfo> on=new HashMap<>();BuffInfo getBuffInfoBySkillId(int id){BuffInfo i=on.get(id);return i==null||i.getTime()<=0?null:i;}}
class Skill{final int id;int time=1200,reuse,range=600;boolean lands=true;Skill(int i){id=i;}int getId(){return id;}int getCastRange(){return range;}int getAbnormalTime(){return time;}}
class Ai{Intention i=Intention.ACTIVE;Intention getIntention(){return i;}}
class Party{final List<Player> m=new ArrayList<>();List<Player> getMembers(){return m;}boolean containsPlayer(Player p){return m.contains(p);}}
class Player{final int id;final String name;boolean bot,owned=true,peace,sit,fight;double hp=50;Party party;final Effects e=new Effects();final Ai ai=new Ai();Player target,castOn;Skill casting;long castEnd;final List<Skill> skills=new ArrayList<>();final Map<Integer,Long> reuse=new HashMap<>();Consumer<Skill> watch;
Player(int i){id=i;name="P"+i;}int getObjectId(){return id;}String getName(){return name;}boolean isSitting(){return sit;}void standUp(){sit=false;}boolean isCastingNow(){return casting!=null;}Party getParty(){return party;}boolean isInCombat(){return fight;}boolean isAlikeDead(){return false;}int getInstanceId(){return 0;}
boolean isInsideRadius3D(Player p,int r){return true;}boolean isInsideZone(ZoneId z){return peace;}Effects getEffectList(){return e;}List<Skill> getAllSkills(){return skills;}Player getTarget(){return target;}void setTarget(Player p){target=p;}Ai getAI(){return ai;}boolean isDead(){return false;}
void abortCast(){casting=null;}void step(){if(casting!=null&&Buffs.now>=castEnd){if(watch!=null)watch.accept(casting);if(casting.lands)castOn.e.on.put(casting.id,new BuffInfo(casting,Buffs.now));casting=null;}}}
class PhantomTemplate{final Object prof;PhantomTemplate(Object p){prof=p;}Object getProfession(){return prof;}}
class PersonalCompanions{static boolean owned(Player p){return p.owned;}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Player a,Player b){return true;}}
class PhantomCompanionManager{static boolean far;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}boolean leftBehind(Player p){return far;}}
class PhantomPartyBuffs{static void supply(Player p){}static void order(Player p,long until){}static boolean act(Player p,long now){return false;}}
class PhantomCompat{static boolean essence=true;static boolean isAccountCompanion(Player p){return false;}static boolean usesManualCompanionBuffsInPeace(){return essence;}static int professionSkillId(Player p,int id){return id;}static Buffs.BuffTarget professionBuffTarget(Player p,Skill s){return Buffs.BuffTarget.ALLY;}
static List<Player> professionAreaRecipients(Player p,Skill s){return p.party.m;}static boolean professionBuffFits(Player p,Skill s){return true;}static boolean watchProfessionCasts(Player p,Consumer<Skill> f){if(p.watch==null)p.watch=f;return true;}}
public class Buffs{enum BuffTarget{NONE,SELF,AREA,ALLY}static long now=1000000;static int casts,given;static boolean profession=true;
static final int REBUFF_SECONDS=60;static final long BUFF_SETTLE=8000,BUFF_GIVE_UP=600000,REFRESH_TIME=60000;static final Set<Integer> PROFESSION_BUFF_PRIORITY=Set.of();
static class State{volatile long refreshUntil;final Map<Long,long[]> buffAttempts=new HashMap<>();final Set<Long> refreshed=new HashSet<>();volatile BuffCast buffCast;}
static final Map<Integer,State> ST=new HashMap<>();static State state(Player p){return ST.computeIfAbsent(p.id,i->new State());}static final PhantomTemplate T=new PhantomTemplate("prophet");
static PhantomTemplate professionTemplate(Player p){return profession&&p.bot?T:null;}static boolean canBuff(Player p){return true;}static boolean fights(Player p,PhantomTemplate t){return false;}static boolean calmBuffer(Player p,long n){return false;}static boolean bardPartyAura(Player p,PhantomTemplate t,long n){return false;}static boolean bardPartyAura(Player p,long n,Set<Integer> only){return false;}
static boolean raise(State s,Player p,List<Player> m,long n){return false;}static boolean giveBuffs(State s,Player p,List<Player> m,long n){given++;return true;}
static Skill usable(Player p,int id){return p.reuse.getOrDefault(id,0L)>now?null:p.skills.stream().filter(s->s.id==id).findFirst().orElse(null);}static boolean hasBuff(Player p,Skill s){return p.e.getBuffInfoBySkillId(s.id)!=null;}
static boolean cast(State s,Player p,Skill k,Player t,long n){p.casting=k;p.castOn=t;p.castEnd=n+1000;p.reuse.put(k.id,n+k.reuse);casts++;return true;}
""" + cut(SUPPORT, "private record BuffCast(", "\n\t}") + "".join(method(SUPPORT, s).replace("System.currentTimeMillis()", "now") for s in (
    "static String orderBuff(", "static boolean canAutoBuff(", "static boolean mayBuff(", "private static boolean buff(", "private static boolean auraFades(", "private static void buffStarted(", "private static void settleBuff(",
    "static boolean routineBuffs(", "private static boolean routineBuffs(Player phantom, long now, Set<Integer> selected)", "static boolean accountBuffs(", "private static boolean applyRoutineBuff(")) + """
static Player[] world(boolean peace,int buffs){ST.clear();casts=0;Party q=new Party();Player l=new Player(1),b=new Player(2);b.bot=true;for(Player p:new Player[]{l,b}){p.party=q;p.peace=peace;q.m.add(p);}for(int i=0;i<buffs;i++)b.skills.add(new Skill(100+i));return new Player[]{l,b};}
static void tick(Player b,int seconds){for(int i=0;i<seconds;i++){now+=1000;b.step();routineBuffs(b,T,now);}}
public static void main(String[] a){
Player[] w=world(true,4);tick(w[1],30);assert casts==0:"в городе сам не бафает";for(Skill s:w[1].skills)s.reuse=6000;orderBuff(w[1]);tick(w[1],50);assert w[0].e.on.size()==4&&w[1].e.on.size()==4&&casts==8:"по приказу — всем и по разу "+casts;assert w[0].hp==50:"даром не лечит";
tick(w[1],100);w[0].e.on.clear();tick(w[1],20);assert casts==8:"приказ кончился";
w=world(false,2);tick(w[1],30);assert casts==4&&w[0].e.on.size()==2:"за городом — сам";now+=1100000;tick(w[1],10);assert casts==4:"до конца ещё далеко";now+=45000;tick(w[1],20);assert casts==8:"за минуту до конца — заново "+casts;now+=1150000;w[1].fight=true;tick(w[1],20);assert casts==8:"в бою плановых нет";w[1].fight=false;
PhantomCompanionManager.far=true;tick(w[1],20);assert casts==8:"сперва догнать";PhantomCompanionManager.far=false;tick(w[1],20);assert casts==12;
w=world(false,1);for(int i=0;i<8;i++){tick(w[1],1);assert w[1].casting!=null:i;w[1].abortCast();}tick(w[1],4);assert w[0].e.on.size()==1:"сорванный каст — не попытка";
w=world(true,1);orderBuff(w[1]);tick(w[1],1);w[1].abortCast();tick(w[1],10);assert w[0].e.on.size()==1&&w[1].e.on.size()==1&&casts==3:"сорванный по приказу — ещё раз "+casts;
w=world(false,1);w[1].skills.get(0).lands=false;w[1].party.m.remove(w[0]);tick(w[1],300);assert casts==3:"три настоящие неудачи — пауза "+casts;
Skill song=new Skill(1),aura=new Skill(2);aura.time=8;assert auraFades(null,true)&&!auraFades(new BuffInfo(aura,now),false):"восьмисекундную заранее не обновляет";assert !auraFades(new BuffInfo(song,now),false)&&auraFades(new BuffInfo(song,now-1150000),false)&&!auraFades(new BuffInfo(song,now-1150000),true);
// Обычный баффер: на Essence в мирной зоне — только по приказу, на остальных хрониках — сам.
profession=false;for(boolean essence:new boolean[]{true,false}){PhantomCompat.essence=essence;w=world(true,1);given=0;assert buff(state(w[1]),w[1],w[1].party.m,now)==!essence&&given==(essence?0:1);orderBuff(w[1]);assert buff(state(w[1]),w[1],w[1].party.m,now)&&given==(essence?1:2);w[1].peace=false;state(w[1]).refreshUntil=0;assert buff(state(w[1]),w[1],w[1].party.m,now);}
profession=true;w=world(false,3);assert !accountBuffs(w[1],Set.of(),now);for(int i=0;i<20;i++){now+=1000;w[1].step();accountBuffs(w[1],Set.of(101),now);}assert w[0].e.on.keySet().equals(Set.of(101)):"только выбранный владельцем "+w[0].e.on.keySet();profession=false;
PhantomCompat.essence=true;w=world(true,1);w[1].owned=false;assert canAutoBuff(w[1]):"охотника это не касается";}}
"""

DEBUFFS = """
import java.util.*;import java.util.concurrent.*;
enum AbnormalType{NONE,PA_DOWN,SLEEP}
class BuffInfo{final Skill s;BuffInfo(Skill k){s=k;}Skill getSkill(){return s;}}
class Skill{final int id,level;final AbnormalType type;boolean debuff=true;Skill(int i,AbnormalType t,int l){id=i;type=t;level=l;}int getId(){return id;}AbnormalType getAbnormalType(){return type;}int getAbnormalLevel(){return level;}boolean isDebuff(){return debuff;}}
class Creature{static int next;final int id=++next;final List<Skill> on=new ArrayList<>();int getObjectId(){return id;}Creature getEffectList(){return this;}BuffInfo getBuffInfoBySkillId(int i){return on.stream().filter(s->s.id==i).findFirst().map(BuffInfo::new).orElse(null);}}
class Player extends Creature{}
class PhantomCompat{static BuffInfo buffByAbnormal(Creature c,AbnormalType t){return c.on.stream().filter(s->s.type==t).findFirst().map(BuffInfo::new).orElse(null);}}
""" + re.sub(r"^package .*$|^import .*$", "", read(CORE / "ProfessionDebuffs.java"), flags=re.M) + """
public class Debuffs{public static void main(String[] a){Player p=new Player();Creature mob=new Creature(),other=new Creature();Skill one=new Skill(1,AbnormalType.PA_DOWN,3),two=new Skill(2,AbnormalType.PA_DOWN,3),strong=new Skill(3,AbnormalType.PA_DOWN,5),plain=new Skill(4,AbnormalType.NONE,0);
assert ProfessionDebuffs.ready(p,one,mob,0)&&ProfessionDebuffs.ready(p,two,mob,0);mob.on.add(one);assert !ProfessionDebuffs.ready(p,one,mob,0)&&!ProfessionDebuffs.ready(p,two,mob,0):"второй того же вида";assert ProfessionDebuffs.ready(p,strong,mob,0):"сильнее — можно";mob.on.clear();
ProfessionDebuffs.started(p,one,mob,1000);assert !ProfessionDebuffs.ready(p,two,mob,1000+14999)&&ProfessionDebuffs.ready(p,two,mob,1000+15000):"устоял — пауза на весь вид";assert ProfessionDebuffs.ready(p,plain,mob,1001):"другой вид ни при чём";
ProfessionDebuffs.started(p,plain,mob,1001);assert !ProfessionDebuffs.ready(p,plain,mob,1002)&&!ProfessionDebuffs.ready(p,one,mob,1002);assert ProfessionDebuffs.ready(p,one,other,1002):"новая цель";ProfessionDebuffs.started(p,one,other,1002);assert ProfessionDebuffs.ready(p,one,mob,1003);
Skill hit=new Skill(5,AbnormalType.NONE,0);hit.debuff=false;ProfessionDebuffs.started(p,hit,other,2000);assert ProfessionDebuffs.ready(p,hit,other,2001);}}
"""

ATTACKS = """
import java.util.*;
enum AbnormalType{NONE,TARGET_LOCK,PROVOKE,TURN_FLEE,CONFUSION,TURN_PASSIVE,SLEEP,STUN,PA_DOWN}enum EffectScope{GENERAL}enum AffectScope{SINGLE,RANGE,POINT_BLANK,FAN}
class AbstractEffect{}class GetAgro extends AbstractEffect{}class Fear extends AbstractEffect{}class Confuse extends AbstractEffect{}class PhysicalAttack extends AbstractEffect{}
class WorldObject{boolean isPlayable(){return this instanceof Player;}}
class Creature extends WorldObject{WorldObject target;boolean isMonster(){return this instanceof Monster;}}
class Monster extends Creature{final boolean ours;boolean dead;Monster(boolean o){ours=o;}boolean isAlikeDead(){return dead;}}
class Stat{int getMpInitialConsume(Skill s){return 0;}int getMpConsume(Skill s){return 0;}}
class Player extends Creature{double hp=100;boolean isSkillDisabled(Skill s){return false;}int getCharges(){return 0;}double getCurrentMp(){return 100;}Stat getStat(){return new Stat();}int getOriginalSkill(int id){return id;}int getReplacementSkill(int id){return id;}double getCurrentHpPercent(){return hp;}Player getInventory(){return this;}long getInventoryItemCount(int i,int e){return 0;}Object getPlayerClass(){return this;}}
class Skill{final int id;AbnormalType type=AbnormalType.NONE;AffectScope scope=AffectScope.SINGLE;boolean self,debuff,damage=true;final List<AbstractEffect> effects=new ArrayList<>();List<WorldObject> hit=List.of();
Skill(int i){id=i;}int getId(){return id;}int getLevel(){return 1;}int getSubLevel(){return 0;}boolean isActive(){return true;}boolean isToggle(){return false;}boolean isTransformation(){return false;}AbnormalType getAbnormalType(){return type;}List<AbstractEffect> getEffects(EffectScope s){return effects;}AffectScope getAffectScope(){return scope;}int getAffectRange(){return 200;}boolean hasNegativeEffect(){return true;}boolean isDebuff(){return debuff;}int getChargeConsumeCount(){return 0;}int getItemConsumeCount(){return 0;}int getItemConsumeId(){return 0;}
WorldObject getTarget(Player p,Creature e,boolean a,boolean b,boolean c){return self?p:e;}boolean checkCondition(Player p,WorldObject t,boolean m){return true;}List<WorldObject> getTargetsAffected(Player p,WorldObject t){return hit;}
Skill kind(AbnormalType t){type=t;return this;}Skill effect(AbstractEffect e){effects.add(e);return this;}Skill area(AffectScope s,WorldObject... h){scope=s;hit=List.of(h);return this;}}
class SkillTreeData{static SkillTreeData getInstance(){return new SkillTreeData();}Object getClassSkill(int i,int l,Object c){return this;}}
class ProfessionDebuffs{static boolean ready=true;static boolean ready(Player p,Skill s,Creature e,long n){return ready;}}
class PhantomAreaSkills{static boolean ours(Player p,Monster m){return m.ours;}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(WorldObject a,WorldObject b){return true;}}
class World{static final List<Monster> around=new ArrayList<>();@SuppressWarnings("unchecked")static <T> List<T> getVisibleObjectsInRange(WorldObject c,Class<T> t,int r){return (List<T>)around;}}
public class Attacks{static Skill professionEnemySkill(Player p,Skill s){return s;}static boolean isAttackSkillTarget(Skill s){return true;}static boolean isSelfTarget(Skill s){return s.self;}static boolean professionDirectDamage(Skill s){return s.damage;}static Creature attackTarget(Creature c){return (Creature)c.target;}
""" + cut(ESSENCE, "private static final Set<String> PROFESSION_HARMFUL_KINDS", "PROFESSION_HATE_DROPS = Set.of(1034, 1075);") + "".join(method(ESSENCE, s) for s in (
    "private static boolean professionHarmful(", "static boolean professionAttackSkill(", "static boolean professionAttackReady(", "private static boolean professionWakes(")) + """
public static void main(String[] a){Player p=new Player(),friend=new Player();
for(AbnormalType t:new AbnormalType[]{AbnormalType.TARGET_LOCK,AbnormalType.PROVOKE,AbnormalType.TURN_FLEE,AbnormalType.CONFUSION,AbnormalType.TURN_PASSIVE,AbnormalType.SLEEP})assert !professionAttackSkill(p,new Skill(1).kind(t)):t;
assert professionAttackSkill(p,new Skill(1))&&professionAttackSkill(p,new Skill(1).kind(AbnormalType.STUN))&&professionAttackSkill(p,new Skill(1).kind(AbnormalType.PA_DOWN).effect(new PhysicalAttack()));
assert !professionAttackSkill(p,new Skill(10015).effect(new GetAgro()))&&!professionAttackSkill(p,new Skill(1213).effect(new Confuse()))&&!professionAttackSkill(p,new Skill(5).kind(AbnormalType.STUN).effect(new GetAgro())):"агро внутри оглушения";
for(int id:new int[]{47608,88441,89155})assert !professionAttackSkill(p,new Skill(id)):id;
// Удар по площади — только когда в круге все свои.
Monster enemy=new Monster(false),ours=new Monster(true),sleeping=new Monster(false);assert professionAttackReady(p,new Skill(1),enemy);assert professionAttackReady(p,new Skill(2).area(AffectScope.RANGE,enemy,ours),enemy);assert !professionAttackReady(p,new Skill(2).area(AffectScope.RANGE,enemy,ours,sleeping),enemy);
World.around.addAll(List.of(enemy,ours,sleeping));assert !professionAttackReady(p,new Skill(2).area(AffectScope.RANGE,enemy,ours),enemy):"лишний не вошёл в список из-за предела целей";sleeping.dead=true;assert professionAttackReady(p,new Skill(2).area(AffectScope.RANGE,enemy,ours),enemy);sleeping.dead=false;assert professionAttackReady(p,new Skill(1),enemy):"одиночному всё равно";
World.around.clear();assert !professionAttackReady(p,new Skill(2).area(AffectScope.FAN,p,enemy,friend),enemy):"чужой игрок";assert professionAttackReady(p,new Skill(2).area(AffectScope.FAN,p,enemy),enemy);
Skill weak=new Skill(3);weak.debuff=true;weak.damage=false;ProfessionDebuffs.ready=false;assert !professionAttackReady(p,weak,enemy);weak.damage=true;assert professionAttackReady(p,weak,enemy):"удар с дебафом бьёт и так";
for(int id:new int[]{1034,1075}){p.hp=50;enemy.target=friend;assert !professionAttackReady(p,new Skill(id),enemy):"агро с танка не сбрасывает";enemy.target=p;assert professionAttackReady(p,new Skill(id),enemy);p.hp=90;assert !professionAttackReady(p,new Skill(id),enemy);}}}
"""

MOVES = """
import java.util.*;import java.util.concurrent.*;
record Location(int x,int y,int z,int h){Location(int x,int y,int z){this(x,y,z,0);}int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
class PhantomPartyConfig{static final int PHANTOM_DEFEND_RANGE=900;}
class Player{int x,y,z;boolean moving,sit;Location to;Player(int x){this.x=x;}int getX(){return x;}int getY(){return y;}int getZ(){return z;}int getHeading(){return 0;}int getInstanceId(){return 0;}boolean isSitting(){return sit;}void standUp(){sit=false;}boolean isMoving(){return moving;}void setRunning(){}Player getAI(){return this;}void setIntentionMoveTo(Location l){to=l;moving=true;}
double calculateDistance2D(Location l){return Math.hypot(x-l.x(),y-l.y());}boolean isInsideRadius3D(Player p,int r){return Math.abs(x-p.x)<=r;}}
class GeoEngine{static GeoEngine getInstance(){return new GeoEngine();}int getHeight(int x,int y,int z){return 0;}}
class PhantomPath{static boolean floor=true;static boolean hasFloor(GeoEngine g,int x,int y,int z){return floor;}}
class PhantomCompat{static boolean way=true;static boolean professionSwims(Player p){return false;}static Location professionSwimmingSlot(Player a,Player b,Location l){return l;}static boolean canMoveToTarget(GeoEngine g,int... w){return way;}}
class PhantomCompanionManager{static Player anchor;static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}Player professionAnchor(Player p){return anchor;}}
class Companion{Location lastDestination,leaderFloor;int lastX,lastY,lastZ,stuckTicks;}
public class Moves{static final int SETTLED_RANGE=60,STUCK_TICKS=4,REPATH_DELTA=80,PARTY_KITE_RANGE=600;static final List<Location> teleports=new ArrayList<>();static Location slot(Player p,int i){return new Location(p.x-50,p.y,p.z);}static void teleport(Companion c,Player p,Location l){teleports.add(l);p.x=l.x();resetFollowPosition(c,p.x,p.y,p.z);}
""" + "".join(method(MANAGER, s) for s in ("private static void follow(", "private static void moveToPosition(", "private static void resetFollowPosition(", "private static boolean professionLeftBehind(")) + method(TACTICS, "static boolean onLeash(") + """
public static void main(String[] a){Companion c=new Companion();Player bot=new Player(0),lead=new Player(500);
follow(c,bot,lead,0,true,false);assert bot.to.x()==450;bot.x=250;bot.moving=false;lead.x=700;PhantomPath.floor=false;follow(c,bot,lead,0,true,false);assert bot.to.x()==500:"туда, где у лидера был пол "+bot.to;
bot.x=500;bot.moving=false;follow(c,bot,lead,0,true,false);assert bot.to.x()==650:"дошёл — дальше прямо к лидеру, а не столбом "+bot.to;bot.x=560;follow(c,bot,lead,0,true,false);assert bot.to.x()==650:"и назад не возвращается";
// Застрял: телепорт — только на пол, без пола просто пробует снова.
bot.moving=false;for(int i=0;i<12;i++)follow(c,bot,lead,0,true,true);assert teleports.isEmpty();c=new Companion();PhantomPath.floor=true;bot.x=0;follow(c,bot,lead,0,true,true);PhantomPath.floor=false;lead.x=900;for(int i=0;i<8;i++)follow(c,bot,lead,0,true,true);assert teleports.size()==1&&teleports.get(0).x()==700:teleports;
// Поводок — по расстоянию: бегущий рядом лидер боя и хила не отменяет.
bot.x=0;lead.x=900;lead.moving=true;assert !professionLeftBehind(bot,lead);lead.x=901;assert professionLeftBehind(bot,lead)&&!professionLeftBehind(bot,null);
// Отход мага.
lead.x=0;assert onLeash(bot,5000,0,0):"обычных поводок не держит";PhantomCompanionManager.anchor=lead;assert onLeash(bot,600,0,0)&&!onLeash(bot,601,0,0)&&!onLeash(bot,100,0,200);PhantomCompat.way=false;assert !onLeash(bot,100,0,0):"к лидеру не пройти";}}
"""

BOOSTS = """
import java.util.*;
class Skill{final int id,level,sub;Skill(int i,int l,int s){id=i;level=l;sub=s;}int getId(){return id;}int getLevel(){return level;}int getSubLevel(){return sub;}boolean isEnchantable(){return true;}}
class SkillData{static SkillData getInstance(){return new SkillData();}Skill getSkillExact(int i,int l,int s){return new Skill(i,l,s);}Skill getSkill(int i,int l,int s){return new Skill(i,l,s);}}
class SkillTreeData{static SkillTreeData getInstance(){return new SkillTreeData();}Object getClassSkill(int i,int l,Object c){return i<900?this:null;}}
class EnchantSkillGroupsData{static EnchantSkillGroupsData getInstance(){return new EnchantSkillGroupsData();}Set<Integer> getRouteForSkill(int i,int l){return Set.of(1001);}}
class PhantomPartyConfig{static boolean PHANTOM_PROFESSION_BOOSTS;}class ProfessionRelics{static int calls;static void refresh(Player p,boolean b){calls++;}}
class Player{final Map<Integer,Skill> known=new TreeMap<>(),stored=new TreeMap<>();final Map<Integer,Integer> replaced=new HashMap<>();Object getPlayerClass(){return this;}List<Skill> getAllSkills(){return new ArrayList<>(known.values());}Skill getKnownSkill(int i){return known.get(i);}int getOriginalSkill(int i){return replaced.entrySet().stream().filter(e->e.getValue()==i).map(Map.Entry::getKey).findFirst().orElse(i);}
void addSkill(Skill s,boolean store){known.put(s.id,s);if(store)stored.put(s.id,s);}void removeSkill(Skill s,boolean store,boolean cancel){known.remove(s.id);}}
public class Boosts{
""" + "".join(method(ESSENCE, s) for s in ("static void refreshProfessionRelics(", "static void restoreProfessionEnchants(", "private static void dropProfessionEnchants(", "private static void learnProfessionSkill(")) + """
public static void main(String[] a){Player p=new Player();p.addSkill(new Skill(10,5,1015),true);p.addSkill(new Skill(11,3,0),true);p.addSkill(new Skill(20,7,1003),true);p.known.remove(20);p.addSkill(new Skill(25,7,1003),false);p.replaced.put(20,25);p.addSkill(new Skill(999,1,1001),true);List<Skill> previous=p.getAllSkills();
dropProfessionEnchants(p);assert p.known.get(10).sub==0&&p.known.get(10).level==5&&p.stored.get(10).sub==0:"и в базе";assert p.known.get(25).sub==0&&p.stored.get(20).sub==0&&!p.known.containsKey(20)&&!p.stored.containsKey(25):"замена";assert p.known.get(999).sub==1001:"не классовое — не трогает";
restoreProfessionEnchants(p,previous);assert p.known.get(10).sub==0:"ключ выключен — заточка не возвращается";refreshProfessionRelics(p);assert ProfessionRelics.calls==0;
PhantomPartyConfig.PHANTOM_PROFESSION_BOOSTS=true;restoreProfessionEnchants(p,previous);assert p.known.get(10).sub==1015;refreshProfessionRelics(p);assert ProfessionRelics.calls==1;}}
"""

ORDER = """
enum Role{HEALER,BUFFER}class PhantomTemplate{final Object prof;PhantomTemplate(Object p){prof=p;}Object getProfession(){return prof;}}class PhantomSupport{static boolean undead;static boolean smitesUndead(Object p){return undead;}}
public class Order{static String reply(PhantomTemplate template){final boolean support=true;final Object phantom=null;final String job="лечишь";
""" + cut(MANAGER, "final boolean helps = support &&", ";\n") + cut(MANAGER, "final String noFight = ", ";\n") + """
return noFight;}
public static void main(String[] a){String pro=reply(new PhantomTemplate("cardinal"));assert pro.startsWith("сделано:")&&pro.contains("бить цель лидера")&&!pro.contains("не лезешь"):pro;assert reply(new PhantomTemplate(null)).startsWith("нельзя:");}}
"""


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class ProfessionCompanions(unittest.TestCase):
    def test_buffs(self):
        """В мирной зоне — только по приказу, за городом — сами и за минуту до конца; сорванный каст не попытка."""
        java("Buffs", BUFFS)

    def test_debuffs_do_not_circle(self):
        java("Debuffs", DEBUFFS)

    def test_attack_queue(self):
        """В очереди нет агро, провокации, страха, сна и растерянности; площадь — только по мобам, что дерутся с пати."""
        java("Attacks", ATTACKS)

    def test_follow_and_leash(self):
        java("Moves", MOVES)

    def test_boosts_key(self):
        java("Boosts", BOOSTS)

    def test_order_reply(self):
        java("Order", ORDER)


class Wiring(unittest.TestCase):
    def test_support_acts_before_following(self):
        """Лидер побежал: хил, рес и баф доводятся до конца, обрывается только атака по врагу."""
        think = method(MANAGER, "private void think(")
        left = think.index("final boolean leftBehind = profession &&")
        self.assertNotIn("abortCast", think[left:])
        self.assertLess(think.index("stopProfessionAssist(companion, phantom);", left), think.index("PhantomSupport.act(phantom, profession ? owner : anchor, template.getRole(), now)", left))
        self.assertLess(think.index("PhantomSupport.act(phantom, profession ? owner : anchor, template.getRole(), now)", left), think.index("follow(companion, phantom, anchor, slotIndex, profession, catchUpByTeleport);"))
        self.assertIn("!leftBehind && PhantomTactics.tauntForProfession(", think)
        self.assertIn("professionLeftBehind(phantom, leader)", method(MANAGER, "private static boolean canAssistProfessionTarget("))

    def test_retreats_keep_the_leash(self):
        self.assertIn("PhantomTactics.onLeash(player, x, y, z)", method(RETREAT, "private static Location place("))
        self.assertIn("onLeash(player, x, y, z)", method(TACTICS, "private static boolean away("))

    def test_no_free_recovery(self):
        for chronicle in CHRONICLES:
            self.assertNotIn("professionPartyBuffProgress", read(ROOT / "phantoms" / chronicle / PACKAGE / "PhantomCompat.java"), chronicle)
        self.assertNotIn("professionPartyBuffProgress", SUPPORT)

    def test_only_essence_waits_for_the_order(self):
        for chronicle in CHRONICLES:
            body = method(read(ROOT / "phantoms" / chronicle / PACKAGE / "PhantomCompat.java"), "static boolean usesManualCompanionBuffsInPeace()")
            self.assertIn(f"return {str(chronicle == 'ess_crow').lower()};", body, chronicle)

    def test_boosts_are_off_by_default(self):
        self.assertIn("\nPhantomProfessionBoosts = False\n", read(ROOT / "phantoms/core/dist/game/config/Custom/PhantomParty.ini"))
        self.assertIn('getBoolean("PhantomProfessionBoosts", false)', read(ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomPartyConfig.java"))
        tail = method(ESSENCE, "static void completeProfessionSkills(").split("if (PhantomPartyConfig.PHANTOM_PROFESSION_BOOSTS)")
        self.assertEqual(len(tail), 2)
        for call in ("maximizeProfessionEnchants(player)", "ProfessionRelics.refresh(player, true)"):
            self.assertNotIn(call, tail[0])
            self.assertLess(tail[1].index(call), tail[1].index("else"))
        self.assertIn("dropProfessionEnchants(player)", tail[1][tail[1].index("else"):])


if __name__ == "__main__":
    unittest.main()
