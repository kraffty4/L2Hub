# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""История Танатоса в движении (docs/PHANTOMS.md, 4.227): настоящие PhantomOutcast и PhantomOutcastModel, мир вокруг — заглушки.
Тик охотника, удары между тиками и раз в 10 с — control, как на сервере. Каждый случай — в своей JVM: у классов есть статика."""
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

from l2hub import brain
from tests.test_free_buffs import CORE, JAVA, method

PACKAGE = "org.l2jmobius.gameserver.managers.phantom"


def read(name):
    return (CORE / f"{name}.java").read_text(encoding="utf-8").replace("\r\n", "\n")


STUBS = r"""package org.l2jmobius.gameserver.managers.phantom;
import java.util.*;import java.util.function.*;
class Clock{static long now=1_800_000_000_000L;}
class Location{final int x,y,z;Location(int a,int b,int c){x=a;y=b;z=c;}int getX(){return x;}int getY(){return y;}int getZ(){return z;}}
enum ZoneId{PEACE,SIEGE}enum ChatType{WHISPER}enum EventType{ON_PLAYABLE_EXP_CHANGED}
interface IBaseEvent{}class TerminateReturn{TerminateReturn(boolean a,boolean b,boolean c){}}
class FunctionEventListener{FunctionEventListener(Object o,EventType t,Function<IBaseEvent,Object> f,Object owner){}}
class CreatureSay{final String text;CreatureSay(Player p,ChatType t,String n,String s){text=s;}}class SocialAction{SocialAction(int a,int b){}}
class Vars{final Map<String,String> m=new HashMap<>();String getString(String k,String d){return m.getOrDefault(k,d);}void set(String k,Object v){m.put(k,String.valueOf(v));}void storeMe(){}}
class GlobalVariablesManager extends Vars{static final GlobalVariablesManager I=new GlobalVariablesManager();static GlobalVariablesManager getInstance(){return I;}}
class PhantomGlobals{static boolean save(String... n){return true;}}
class DatabaseFactory{static java.sql.Connection getConnection(){return null;}}
class Rnd{static final Random R=new Random(7);static int get(int n){return R.nextInt(n);}static int get(int a,int b){return a+R.nextInt(b-a+1);}static long get(long a,long b){return a+(long)(R.nextDouble()*(b-a));}static boolean nextBoolean(){return R.nextBoolean();}}
class ThreadPool{record Job(long at,Runnable run){}static final List<Job> JOBS=new ArrayList<>();static void execute(Runnable r){r.run();}static void schedule(Runnable r,long d){JOBS.add(new Job(Clock.now+d,r));}
 static void run(){for(Job j:List.copyOf(JOBS))if(j.at<=Clock.now){JOBS.remove(j);j.run.run();}}}
class AI{final Player p;AI(Player p){this.p=p;}void setIntentionActive(){p.foe=null;}void setIntentionAttack(Player f){p.foe=f;}}
class Party{final List<Player> members=new ArrayList<>();List<Player> getMembers(){return members;}Player getLeader(){return members.get(0);}}
class Player{static int ids=100;final int id=++ids;final String name;int level;boolean human,combat,online=true,gm,busy;double hp=100;int blows=1,damage=10;Player foe;Object target;Location at=new Location(0,0,0);Party party;final Vars vars=new Vars();final List<String> heard=new ArrayList<>();long diedAt;final AI ai=new AI(this);final Calendar created=Calendar.getInstance();int karma;boolean auto;
 Player(String n,int l){name=n;level=l;created.setTimeInMillis(Clock.now-86400000L*30);}
 int getObjectId(){return id;}String getName(){return name;}int getLevel(){return level;}Vars getVariables(){return vars;}Calendar getCreateDate(){return created;}boolean isGM(){return gm;}
 boolean isDead(){return hp<=0;}double getCurrentHp(){return hp;}int getMaxHp(){return 100;}void doDie(Player k){hp=0;diedAt=Clock.now;}
 boolean isInParty(){return party!=null;}Party getParty(){return party;}boolean isInCombat(){return combat;}int getInstanceId(){return 0;}boolean isInsideZone(ZoneId z){return false;}
 boolean store;boolean isInStoreMode(){return store;}boolean isInOlympiadMode(){return false;}boolean inObserverMode(){return false;}boolean isInDuel(){return false;}boolean isOnEvent(){return false;}boolean isTeleporting(){return false;}
 boolean isSitting(){return false;}boolean isMoving(){return false;}boolean isCastingNow(){return false;}boolean isAttackingNow(){return foe!=null;}boolean isAutoPlaying(){return auto;}boolean isOnline(){return online;}
 void standUp(){}void setRunning(){}void abortAttack(){foe=null;}Object getTarget(){return target;}void setTarget(Object t){target=t;}AI getAI(){return ai;}void addListener(FunctionEventListener l){}
 void teleToLocation(Location l,boolean r){at=l;}Location getLocation(){return at;}double calculateDistance2D(Location l){return Math.hypot(at.x-l.x,at.y-l.y);}double calculateDistance2D(Player p){return calculateDistance2D(p.at);}double calculateDistance3D(Player p){return calculateDistance2D(p.at);}
 void sendPacket(Object o){if(o instanceof CreatureSay s)heard.add(s.text);}void broadcastPacket(Object o){}}
class World{static final List<Player> ALL=new ArrayList<>();static Collection<Player> getPlayers(){return List.copyOf(ALL);}static Player getPlayer(int id){return ALL.stream().filter(p->p.id==id).findFirst().orElse(null);}}
class GeoEngine{static final GeoEngine I=new GeoEngine();static GeoEngine getInstance(){return I;}int getHeight(int x,int y,int z){return z;}}
class MapRegionData{static final MapRegionData I=new MapRegionData();static MapRegionData getInstance(){return I;}int getMapRegionLocId(Player p){return 1;}String getClosestTownName(Player p){return "Orc Village";}}
class AutoPlayTaskManager{static final AutoPlayTaskManager I=new AutoPlayTaskManager();static AutoPlayTaskManager getInstance(){return I;}void startAutoPlay(Player p){p.auto=true;}void stopAutoPlay(Player p){p.auto=false;}}
class PhantomHuntersConfig{static int HUNTERS_IDLE_TIMEOUT=300;}
class PhantomCompat{static final boolean OUTCAST_STORY=true;static boolean canMoveToTarget(Object g,int a,int b,int c,int d,int e,int f,int i){return true;}static int karma(Player p){return p.karma;}}
class PhantomTemplate{final String name;final float temper;float risk=1;final boolean hunter;PhantomTemplate(String n,double t,boolean h){name=n;temper=(float)t;hunter=h;}String getName(){return name;}float getTemper(){return temper;}void setRisk(float r){risk=r;}boolean isReckless(){return risk>=1.25f;}boolean sameClasses(PhantomTemplate o){return true;}PhantomTemplate child(PhantomTemplate p){return new PhantomTemplate(name,1,true);}PhantomTemplate grown(PhantomTemplate p,int own){return new PhantomTemplate(name,1,false);}}
class PhantomData{static final PhantomData I=new PhantomData();static PhantomData getInstance(){return I;}final List<PhantomTemplate> hunters=new ArrayList<>();PhantomTemplate reaper=new PhantomTemplate("Thanatos",1,false);List<PhantomTemplate> getHunters(){return hunters;}PhantomTemplate getReaper(){return reaper;}void setReaper(PhantomTemplate r,PhantomTemplate shown){reaper=r;}PhantomTemplate getTemplate(String n){return hunters.stream().filter(t->t.name.equals(n)).findFirst().orElse(null);}}
class PhantomManager{static final PhantomManager I=new PhantomManager();static PhantomManager getInstance(){return I;}static boolean isPhantomAccount(Player p){return !p.human;}boolean isPhantom(Player p){return p!=null&&!p.human;}boolean isSecret(Player p){return p.name.equals("Thanatos");}Player getPhantom(PhantomTemplate t){return World.ALL.stream().filter(p->p.name.equals(t.name)).findFirst().orElse(null);}boolean despawn(PhantomTemplate t){return World.ALL.removeIf(p->p.name.equals(t.name));}boolean resetHunter(PhantomTemplate t){return despawn(t);}}
class PhantomEvents{enum Drive{NONE,FIGHTS,DONE}}
class PhantomDuel{static Object attacker(Player p){return null;}}
class PhantomRaid{static final PhantomRaid I=new PhantomRaid();static PhantomRaid getInstance(){return I;}String raidOf(Player p){return null;}}
class PhantomTrade{static final PhantomTrade I=new PhantomTrade();static PhantomTrade getInstance(){return I;}boolean holds(Player p){return false;}}
class PhantomRelations{boolean isEnemy(Player a,Player b){return false;}enum Kind{KILLED,ATTACKED,HEALED,REVIVED,SAVED,HUNTED,GIFTED,BUFFED,INSULTED}static final PhantomRelations I=new PhantomRelations();static PhantomRelations getInstance(){return I;}static boolean isHunter(Player p){return !p.human&&!(p.name.equals("Thanatos")&&!PhantomOutcast.child(p));}int record(Player a,Player b,Kind k){return 0;}}
class PhantomNear{static final PhantomNear I=new PhantomNear();static PhantomNear getInstance(){return I;}static Player test;void testPlayer(Player p){test=p;}boolean isTestPlayer(Player p){return p!=null&&p==test;}boolean isLive(Player p){return p.human||p==test;}static boolean watched(Location l,int r){return World.ALL.stream().anyMatch(p->p.human&&p.calculateDistance2D(l)<=r);}}
class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}static boolean en(){return false;}}
class PhantomChat{static final PhantomChat I=new PhantomChat();static PhantomChat getInstance(){return I;}static final List<String> SAID=new ArrayList<>(),SHOUTS=new ArrayList<>();void hunterSay(Player p,String s,String t){SAID.add(p.name+": "+s);}void hunterAlarm(Player p,String s){SHOUTS.add(s);}}
class PhantomCompanionManager{static void partySay(Player p,String s){}}
class PhantomSaid{static int did;static void did(Player a,Player b,String s){did++;}}
class PhantomHunterManager{static final PhantomHunterManager I=new PhantomHunterManager();static PhantomHunterManager getInstance(){return I;}static PhantomTemplate waits;static void runTo(Player p,Location l){p.at=l;}HuntSpotData.HuntSpot spot;HuntSpotData.HuntSpot huntSpot(Player p){return spot;}boolean festive(Player p,long now){return !p.isDead()&&!p.busy&&!p.name.equals("Thanatos");}boolean outcastFree(Player p,long now){return !p.isDead();}void adoptOutcast(PhantomTemplate t){waits=t;}void releaseOutcast(PhantomTemplate t){waits=null;PhantomManager.I.despawn(t);}}
class PhantomTrial{static final PhantomTrial I=new PhantomTrial();static PhantomTrial getInstance(){return I;}void load(PhantomOutcastModel.World w){}boolean gone(){return false;}boolean calm(){return false;}boolean guards(){return false;}boolean keeps(Player p){return true;}boolean hit(Player a,Player b){return false;}void killed(Player p){}boolean plays(Player p){return false;}boolean struck(Player a,Player b){return false;}boolean heard(Player p,String s,Player to){return false;}PhantomEvents.Drive drive(Player p,long n,boolean c){return PhantomEvents.Drive.NONE;}void control(List<Player> a,List<Player> b,long n){}}
class PhantomThanatos{static final int MIN_LEVEL=76;static final PhantomThanatos I=new PhantomThanatos();static PhantomThanatos getInstance(){return I;}static boolean enabled,task,soon;void disable(){enabled=false;}void arrive(){soon=true;}static boolean is(Player p){return p.name.equals("Thanatos")&&!PhantomOutcast.child(p);}
 Player get(){return World.ALL.stream().filter(p->is(p)&&!p.isDead()).findFirst().orElse(null);}static void voice(Player me,String e,Player p,String m,int n,Consumer<String> d,Runnable silent){silent.run();}
 // Начало настоящего think(): без проверки «он ещё растёт» взрослый выгоняет ребёнка каждую секунду.
 static void think(){final boolean _bodyTest=false;final PhantomTemplate template=PhantomData.I.getReaper();
/*GUARD*/
  final Player me=PhantomManager.I.getPhantom(template);if(!enabled){if(me!=null)PhantomManager.I.despawn(template);return;}
  if(me==null&&soon){final Player p=new Player("Thanatos",PhantomOutcast.getInstance().level(76));p.karma=9999;World.ALL.add(p);}}}
"""

# Отдельно: у второй части истории споты свои.
SPOTS = 'class HuntSpotData{static class HuntSpot{final String name="Orc Starting";}}'

CHECK = r"""package org.l2jmobius.gameserver.managers.phantom;
import java.util.*;import java.util.logging.*;import org.l2jmobius.gameserver.managers.phantom.PhantomOutcastModel.*;
public class Check{
static final List<String> LOG=new ArrayList<>();static PhantomOutcast o=PhantomOutcast.getInstance();
static List<Player> hunters(){return World.ALL.stream().filter(p->!p.human).toList();}
static Player pawn(String name,double temper,int level){final Player p=new Player(name,level);PhantomData.I.hunters.add(new PhantomTemplate(name,temper,true));World.ALL.add(p);return p;}
static Player live(String name,int level){final Player p=new Player(name,level);p.human=true;p.created.setTimeInMillis(Clock.now+86400000L);p.at=new Location(-14170,126760,-3150);World.ALL.add(p);return p;}
static Player him(){return World.ALL.stream().filter(p->p.name.equals("Thanatos")).findFirst().orElse(null);}
/** Две секунды мира: база вводит его, тик каждого, удары между тиками, раз в 10 с — control. */
static int ticks;
static void step(){Clock.now+=1000;if(PhantomThanatos.task)PhantomThanatos.think();Clock.now+=1000;if(PhantomThanatos.task)PhantomThanatos.think();ThreadPool.run();
 if(++ticks%5==0){o.control(hunters().stream().filter(p->!p.isDead()).toList(),Clock.now);if(o.grown(Clock.now)&&PhantomThanatos.task)PhantomThanatos.enabled=true;}
 if(PhantomHunterManager.waits!=null&&him()==null){final Player p=new Player("Thanatos",1);World.ALL.add(p);o.onEnter(p);}
 for(Player p:hunters()){if(PhantomThanatos.is(p))continue;if(p.isDead()&&Clock.now-p.diedAt>20000){p.hp=100;p.foe=null;}o.drive(p,Clock.now,revenge&&o._scene!=null&&o._scene.hitter!=0&&(p.id==o._scene.hitter||p.id==o._scene.victim)&&!o.doomed(p));}
 blows();}
/** Друг даёт сдачи: у обоих появился враг, как enemyId в PhantomHunterManager. */
static boolean revenge;
static void blows(){for(int i=0;i<8;i++)for(Player p:hunters())if(i<p.blows&&p.foe!=null&&!p.isDead()&&!p.foe.isDead()){final Player v=p.foe;v.hp-=p.damage;if(v.hp<=0){v.diedAt=Clock.now;p.foe=null;}else o.struck(v,p);}}
static void run(int seconds){for(int i=0;i<seconds/2;i++)step();}
static void child(Act act){o._world.act(act);o.dress();o.save();PhantomHunterManager.waits=o.template();}
/** Мир на 20-м: друг, обидчик и сцена, где обидчик уже бьёт. */
static PhantomOutcast.Scene last(Player hero){child(Act.BEGGAR);ready();o._world.friend("Tihon");o._world.chief("Zloy");for(int i=0;i<600;i++){step();if(o._scene!=null&&o._scene.kind==PhantomOutcast.Kind.LAST&&o._scene.hitter!=0)return o._scene;}throw new AssertionError("сцены нет: "+LOG);}

/** Самопроверка на мире, который давно идёт: пешки высокие, взрослый Танатос в мире и его задача тикает. */
static void selftest(){for(int i=0;i<60;i++){final Player p=pawn("Pawn"+i,i%3==0?1.5:i%3==1?0.5:1,20+i);p.combat=i%2==0;p.damage=15;}
 PhantomThanatos.task=PhantomThanatos.enabled=true;final Player old=new Player("Thanatos",80);World.ALL.add(old);
 o.selfTest(hunters().stream().filter(p->p!=old).toList());for(int i=0;i<1800&&o._test!=null;i++)step();
 final String end=LOG.get(LOG.size()-1);assert end.matches(".*SelfTest OUTCAST: done, (\\d+) of \\1 ok.*"):String.join("\n",LOG);assert LOG.stream().noneMatch(x->x.contains("WRONG")):LOG;}
/** Четыре часа сыграны, травлю видели дважды: за другом уже могут прийти. */
static void ready(){o._world.row().put("ct",20000);o._world.row().put("cs",2);}
static int far(Player a){return (int)a.calculateDistance2D(PhantomOutcast.gate());}
/** Прохожий: подошёл, рассказал, позвал; злые ждут у ворот, пока живой не придёт. */
static void tale(){people();for(int i=0;i<6;i++)pawn("Mirny"+i,1,6);final Player hero=live("Hero",6);hero.at=new Location(50000,50000,0);child(Act.BEGGAR);o._nextBeg=Long.MAX_VALUE;run(20);run(700);assert LOG.stream().noneMatch(x->x.contains("goes to")):"рано: "+LOG;PhantomChat.SAID.clear();
 for(int i=0;i<900&&o.bond(hero).told()==0;i++)step();assert o.bond(hero).told()==1:o.bond(hero).encode()+LOG;final List<String> said=new ArrayList<>(PhantomChat.SAID);final String who=said.get(0).split(":")[0];assert said.stream().filter(x->x.startsWith(who+":")).count()==5&&said.stream().anyMatch(x->x.startsWith(who)&&x.contains("Глудио"))&&said.stream().anyMatch(x->x.startsWith(who)&&x.contains("Thanatos")):said;
 assert o.answer(hero,o.online(who),"а кто он?")!=null&&PhantomSaid.did==1:"можно расспросить";
 run(20);final var s=o._scene;assert s!=null&&s.kind==PhantomOutcast.Kind.BEG&&s.called==hero.id:"у ворот никого: "+LOG;run(240);assert s.called==hero.id&&s.actor(PhantomOutcast.Role.EVIL)==null&&o._scene==s&&o._world.seen()==0:"злые не ждут живого";
 hero.at=PhantomOutcast.gate();run(100);assert s.called==0&&s.actors.values().stream().anyMatch(a->a.role==PhantomOutcast.Role.EVIL&&a.came)&&o._world.seen()==1:o._world.encode()+" "+LOG;assert o.heard(hero,"отстаньте от него")&&o.bond(hero).stood()==1;run(600);assert o._world.seen()==1:"одна сцена — один раз";assert o.bond(hero).told()==1;}
/** Его уже травят, когда прохожий рассказывает: обидчики не расходятся, пока живой не дойдёт; все разошлись — придут другие. */
static void already(){people();pawn("Hudoy",1.5,9);final Player hero=live("Hero",6);hero.at=new Location(50000,50000,0);child(Act.BEGGAR);o._nextBeg=Long.MAX_VALUE;run(20);final Player me=him(),z=o.online("Zloy");scene(me,z,hero);final var s=o._scene;s.actors.get(z.id).said=3;s.until=Clock.now+60000;
 assert o.invites(hero.id,false,Clock.now)&&s.called==hero.id&&!o.invites(hero.id,true,Clock.now);run(330);assert o._scene==s&&!s.actors.get(z.id).leaving&&o._world.seen()==0:"не дождались";hero.at=PhantomOutcast.gate();run(40);assert s.called==0&&o._world.seen()==1:o._world.encode();
 o._scene=null;o._world.row().put("cs",0);hero.at=new Location(50000,50000,0);final var empty=new PhantomOutcast.Scene(PhantomOutcast.Kind.BEG,0,PhantomOutcast.gate(),Clock.now+500000);final var self=new PhantomOutcast.Actor(PhantomOutcast.Role.SELF,0);self.came=true;empty.actors.put(me.id,self);o._scene=empty;
 assert o.invites(hero.id,false,Clock.now);run(20);assert empty.actors.values().stream().anyMatch(a->a.role==PhantomOutcast.Role.EVIL&&a.from==Long.MAX_VALUE):"у ворот пусто";hero.at=PhantomOutcast.gate();run(90);assert o._world.seen()==1;}
/** Обидчик долго занят: друга не убивают без зова, рассказывают, как только он свободен. «Позвал» помнит сам рассказ. */
static void patient(){people();for(int i=0;i<4;i++)pawn("Mirny"+i,1,20);final Player hero=live("Hero",20);hero.at=new Location(50000,50000,0);child(Act.BEGGAR);ready();o._nextBeg=Long.MAX_VALUE;o._world.friend("Tihon");o._world.chief("Zloy");final Player z=o.online("Zloy");z.busy=true;run(4000);
 assert o._scene==null&&o._world.fate()==Friend.WITH&&LOG.stream().noneMatch(x->x.contains("LAST")||x.contains("FRIEND")):LOG;z.busy=false;for(int i=0;i<300&&o._scene==null;i++)step();run(30);assert o._scene!=null&&o._scene.kind==PhantomOutcast.Kind.LAST&&o._scene.called==hero.id&&o.bond(hero).told(Story.FRIEND):LOG;
 // Главный упал, пока ждали: сцена ждёт его, потом откладывается, и живому расскажут ещё раз.
 z.busy=true;z.party=new Party();hero.at=PhantomOutcast.gate();run(100);assert o._scene.called==hero.id&&o._world.fate()==Friend.WITH;run(900);assert o._world.fate()==Friend.WITH&&!o.bond(hero).told(Story.FRIEND):o.bond(hero).encode();}
/** Моб задел рассказчика — он отбивается и договаривает; ушёл на полуслове, но суть сказал — рассказал. */
static void bitten(){people();for(int i=0;i<3;i++)pawn("Mirny"+i,1,6);final Player hero=live("Hero",6);hero.at=new Location(50000,50000,0);child(Act.BEGGAR);o._nextBeg=Long.MAX_VALUE;run(400);o.bond(hero).play(900000);for(int i=0;i<200&&(o._tales._tale==null||o._tales._tale.stage<1);i++)step();assert o._tales._tale!=null:LOG+" "+o.bond(hero).encode();
 final Player who=World.getPlayer(o._tales._tale.teller);PhantomDuel.mob=who;who.combat=true;final int stage=o._tales._tale.stage;run(20);assert o._tales._tale!=null&&o._tales._tale.stage==stage&&who.auto:"бросил рассказ";PhantomDuel.mob=null;for(int i=0;i<60&&o._tales._tale!=null&&o._tales._tale.stage<3;i++)step();assert !who.auto;
 who.party=new Party();run(10);assert o._tales._tale==null&&o.bond(hero).told()==1:o.bond(hero).encode();}
/** Одному рассказать никак не выходит — другой слышит вовремя, а к первому ходят всё реже. */
static void two(){people();for(int i=0;i<6;i++)pawn("Mirny"+i,1,6);final Player bad=live("Bad",6),good=live("Good",6);bad.at=new Location(50000,50000,0);good.at=new Location(-50000,50000,0);child(Act.BEGGAR);o._nextBeg=Long.MAX_VALUE;run(400);o.bond(bad).play(900000);int tries=0;
 for(int i=0;i<5400;i++){final var t=o._tales._tale;if(t!=null&&t.live==bad.id&&t.stage>0){World.getPlayer(t.teller).party=new Party();step();tries++;for(Player p:hunters())if(p.name.startsWith("Mirny"))p.party=null;}else step();}
 assert o.bond(bad).told()==0&&o.bond(good).told()>=2&&tries>=4&&tries<=9:tries+" "+o.bond(good).encode();}
/** Позвали, а живой не пришёл: восемь минут подождали и начали без него. */
static void noshow(){people();for(int i=0;i<6;i++)pawn("Mirny"+i,1,6);final Player hero=live("Hero",6);hero.at=new Location(50000,50000,0);child(Act.BEGGAR);o._nextBeg=Long.MAX_VALUE;run(20);for(int i=0;i<2000&&(o._scene==null||o._scene.called==0);i++)step();final var s=o._scene;assert s!=null&&s.called==hero.id;run(470);assert s.called!=0;run(60);assert s.called==0;run(60);assert s.actors.values().stream().anyMatch(a->a.role==PhantomOutcast.Role.EVIL&&a.came)&&o._world.seen()==0;}
/** Прохожего увели, живой в лавке, на осаде или он сам рядом — рассказа нет; потом попробует снова. */
static void quiet(){people();final Player hero=live("Hero",6);hero.at=new Location(50000,50000,0);child(Act.BEGGAR);run(20);o.bond(hero).play(3600000);hero.store=true;run(120);assert o._tales._tale==null;hero.store=false;him().at=new Location(50500,50000,0);o._nextBeg=Long.MAX_VALUE;run(60);assert o._tales._tale==null:"он и так рядом";
 him().at=new Location(0,0,0);for(int i=0;i<200&&o._tales._tale==null;i++)step();final int id=o._tales._tale.teller;assert o.plays(World.getPlayer(id))&&!World.getPlayer(id).name.equals("Tihon")&&!World.getPlayer(id).name.equals("Zloy")||o._world.friend().isEmpty();World.getPlayer(id).busy=true;World.getPlayer(id).party=new Party();run(20);assert o._tales._tale==null&&o.bond(hero).told()==0;}
/** Уровень убежал на рейтах x3, а детство идёт своим чередом: и доброе дело, и заступничество успеваешь. */
static void slow(){people();for(int i=0;i<4;i++)pawn("Mirny"+i,1,30);final Player hero=live("Hero",45);child(Act.BEGGAR);run(3600);assert o._world.act()==Act.BEGGAR&&o._world.time()>3000000:o._world.encode();o._world.row().put("ct",21600);o._world.row().put("cs",3);o._world.fate(Friend.SAVED);o._scene=null;him().at=new Location(0,0,0);PhantomHunterManager.I.spot=new HuntSpotData.HuntSpot();run(60);assert o._world.act()==Act.BITTER&&o._world.time()<100000:o._world.encode();run(900);
 assert LOG.stream().anyMatch(x->x.contains(" SNAP"))&&PhantomChat.SAID.stream().anyMatch(x->x.contains("Orc Starting, ближе всего Orc Village")):LOG+" "+PhantomChat.SAID;run(1200);assert o._world.act()==Act.BITTER:"озлобленный тоже живёт свои часы";o._world.row().put("ct",14400);run(30);assert o._world.act()==Act.REAPER;}
static void people(){pawn("Tihon",0.5,18);pawn("Zloy",1.5,19);pawn("Vovan",1,20);}
static void rescue(){people();final Player hero=live("Hero",20);final var s=last(hero);final Player friend=o.online("Tihon"),z=o.online("Zloy");z.damage=25;while(z.foe==null)step();assert z.foe==friend&&!friend.isDead();
 assert o.heard(hero,"отстаньте от него")&&o.bond(hero).stood()==1;assert o.online("Zloy").foe==null:"бьёт дальше";run(90);
 assert o._world.fate()==Friend.SAVED&&!s.killed&&friend.hp>0:o._world.encode();assert PhantomChat.SHOUTS.stream().noneMatch(x->x.contains("Tihon")):PhantomChat.SHOUTS;assert !o.heard(hero,"отстаньте от него")||o.bond(hero).stood()==1;}
/** Вступился ударом. */
static void blow(){people();final Player hero=live("Hero",20);last(hero);o.struck(o.online("Zloy"),hero);run(90);assert o._world.fate()==Friend.SAVED&&o.bond(hero).stood()==1&&o._world.defended();}
/** Друг умер между тиками, и его тик — раньше тика обидчика. */
static void order(){people();live("Hero",20);final Player z=o.online("Zloy");z.damage=60;z.blows=3;final var s=last(null);final Player me=him();World.ALL.remove(z);World.ALL.add(z);for(int i=0;i<20;i++){s.nextLine=0;step();}assert World.ALL.indexOf(me)<World.ALL.indexOf(z);assert o._world.fate()==Friend.DEAD:o._world.encode();run(60);assert PhantomChat.SHOUTS.stream().anyMatch(x->x.contains("Tihon"))||o._rumors.size()>0;}
/** Без заступника сдача друга не спасает: живьём 2026-12-24 сцена кончалась «спасён», едва он ударил в ответ. */
static void revenge(){people();live("Hero",20);final Player z=o.online("Zloy");z.damage=10;final var s=last(null);revenge=true;run(90);assert s.killed&&o._world.fate()==Friend.DEAD:o._world.encode();}
/** Побои не насмерть: новичок жив, как бы часто ни били между тиками. */
static void beating(){people();live("Hero",10);child(Act.BEGGAR);run(20);final Player me=him(),z=o.online("Zloy");z.damage=25;z.blows=4;
 final var s=new PhantomOutcast.Scene(PhantomOutcast.Kind.BEG,0,PhantomOutcast.gate(),Clock.now+120000);s.actors.put(me.id,new PhantomOutcast.Actor(PhantomOutcast.Role.SELF,0));s.actors.put(z.id,new PhantomOutcast.Actor(PhantomOutcast.Role.EVIL,0));o._scene=s;run(8);
 s.hit=true;PhantomOutcast.hit(s,z,me,false,Clock.now);run(20);assert me.hp>0&&me.hp<100:me.hp;assert z.foe==null&&s.hitter==0;assert PhantomOutcast.HIT_LEVELS<=3;}
static void words(){people();final Player hero=live("Hero",10);child(Act.BEGGAR);run(20);final Player me=him(),z=o.online("Zloy");
 for(String line:new String[]{"отвали, нытик","хватит ныть","отстань от меня","Thanatos, отвали","back off, beggar"}){final Bond b=scene(me,z,hero);assert o.heard(hero,line)&&b.stood()==0&&b.harm()==1&&!o._world.defended()&&!o._scene.defended:line+" "+b.encode();}
 for(String line:new String[]{"вали отсюда, урод","shut up","ты идиот?"}){final Bond b=scene(me,z,hero);assert o.heard(hero,line)&&b.stood()==0&&b.harm()==0:line+" "+b.encode();}
 for(String line:new String[]{"отстаньте от нытика","заткнитесь","отвали от него, урод","не трогайте попрошайку","отстаньте от Thanatos","leave him alone","не бейте, он же нуб","Танатос, не бойся. отвалите, уроды","Thanatos со мной, отстаньте","отвалите от пацана, лох","оставь новичка, лох","back off, loser","stop bullying the noob"}){o._world=new PhantomOutcastModel.World(o._world.encode().replace(",d=1",""));final Bond b=scene(me,z,hero);assert o.heard(hero,line)&&b.stood()==1&&b.harm()==0&&o._world.defended():line+" "+b.encode();}}
static Bond scene(Player me,Player z,Player hero){o._bonds.clear();hero.vars.m.clear();final var s=new PhantomOutcast.Scene(PhantomOutcast.Kind.BEG,0,PhantomOutcast.gate(),Clock.now+120000);for(var e:Map.of(me,PhantomOutcast.Role.SELF,z,PhantomOutcast.Role.EVIL).entrySet()){final var a=new PhantomOutcast.Actor(e.getValue(),0);a.came=true;e.getKey().at=s.place;s.actors.put(e.getKey().id,a);}o._scene=s;return o.bond(hero);}
/** Обидчики уже уходят, а живой договаривает им вслед; непонятно кому — не считается никак. */
static void after(){people();final Player hero=live("Hero",10);child(Act.BEGGAR);run(20);final Player me=him(),z=o.online("Zloy");final Bond b=scene(me,z,hero);assert o.heard(hero,"отстаньте от него")&&o.heard(hero,"вали отсюда, урод")&&b.stood()==1&&b.harm()==0:b.encode();
 final Bond c=scene(me,z,hero);assert o.heard(hero,"Танатос, привет! отвали уже")&&c.stood()==0&&c.harm()==0:c.encode();o.talk(hero,me,"whisper","отвали, лох");assert c.harm()==1;}
/** Яд друга — один удар, сколько бы раз ни пришёл урон; пятый настоящий удар — предательство. */
static void poison(){people();final Player hero=live("Hero",50);o._world.act(Act.REAPER);final Player me=new Player("Thanatos",50);World.ALL.add(me);final Bond b=o.bond(hero);for(int i=1;i<6;i++)b.stand(i);assert o.spares(hero);
 for(int i=0;i<30;i++){Clock.now+=3000;assert o.forgives(hero,me,true);}assert b.verdict()==Verdict.FRIEND;for(int i=0;i<4;i++)assert o.forgives(hero,me,false);assert !o.forgives(hero,me,false)&&b.verdict()==Verdict.BETRAYER;}
/** Рассказчик говорит о нём, только когда спрашивают о нём, и не дольше 15 минут. */
static void gossip(){people();final Player hero=live("Hero",20);child(Act.BEGGAR);run(20);final Player v=o.online("Vovan");o._tellers.add("Vovan");o._told.put(hero.id,new long[]{v.id,Clock.now});
 for(String q:new String[]{"почём отдашь?","где фармишь?","го в пати?","ты как?","кто со мной?","привет"})assert o.answer(hero,v,q)==null:q;
 for(String q:new String[]{"а кто он?","где он?","за что его?","расскажи","who is he?","почему?"})assert o.answer(hero,v,q)!=null:q;
 Clock.now+=600000;assert o.answer(hero,v,"а кто он?")!=null;Clock.now+=400000;assert o.answer(hero,v,"а кто он?")==null:"срок не продлевается";
 final Player t=o.online("Tihon");assert Arrays.asList(PhantomOutcast.IGNORANT_LINES).contains(o.answer(hero,t,"слышал про нытика?"));
 o._world.act(Act.REAPER);assert o.answer(hero,t,"где Танатос?")==null:"после перелома о нём знают все";assert o.answer(hero,v,"где Танатос?")!=null;}
/** Слух о первом убийстве — один на мир, и после перезапуска, и если первым был обидчик. */
static void first(){people();live("Hero",50);o._world.act(Act.REAPER);o._foes.put("Zloy",3);o.killed(o.online("Zloy"));assert o._rumors.size()==1;o.killed(o.online("Vovan"));assert o._rumors.size()==1:"второй уже не первый";
 final PhantomOutcast again=new PhantomOutcast();again.start();assert again._world.killed();Clock.now+=86400000;again.killed(o.online("Vovan"));assert again._rumors.isEmpty();}
/** Ветеран, что вырос до рождения Танатоса, историю не двигает; первый игрок мира — двигает, хотя создан раньше. */
static void veteran(){people();final Player old=live("Veteran",45),fresh=live("Fresh",1);for(Player p:List.of(old,fresh))p.created.setTimeInMillis(Clock.now-3600000);o._world.act(Act.BEGGAR);o.dress();o.save();run(60);assert o._world.act()==Act.BEGGAR&&o._world.peak()==0:"не родился — история стоит: "+o._world.encode();
 PhantomHunterManager.waits=o.template();run(60);assert o._world.born()>0&&o._world.act()==Act.BEGGAR&&o._world.peak()==1:o._world.encode();assert o.bond(old).veteran()&&!o.bond(fresh).veteran();
 final Player late=live("Late",30);run(20);assert !o.bond(late).veteran()&&o._world.peak()==30;}
/** Новости о нём, пока растёт, в ленту не идут; о взрослом — как раньше. */
static void news(){people();assert !PhantomOutcast.named("Thanatos","x");child(Act.BEGGAR);assert PhantomOutcast.named("Thanatos","x")&&PhantomOutcast.named("Vovan","Дуэль: игрок Vovan победил Thanatos (пешка, 12)")&&!PhantomOutcast.named("Vovan","Дуэль")&&!PhantomOutcast.named(null,null);}
public static void main(String[] a)throws Exception{Logger.getLogger("").setUseParentHandlers(false);for(Handler h:Logger.getLogger("").getHandlers())Logger.getLogger("").removeHandler(h);Logger.getLogger("").addHandler(new Handler(){public void publish(LogRecord r){LOG.add(r.getMessage());}public void flush(){}public void close(){}});
 switch(a[0]){case "selftest"->selftest();case "rescue"->rescue();case "blow"->blow();case "order"->order();case "beating"->beating();case "words"->words();case "after"->after();case "poison"->poison();case "gossip"->gossip();case "first"->first();case "veteran"->veteran();case "news"->news();case "revenge"->revenge();case "tale"->tale();case "noshow"->noshow();case "quiet"->quiet();case "slow"->slow();case "already"->already();case "patient"->patient();case "bitten"->bitten();case "two"->two();default->throw new AssertionError(a[0]);}}
}
"""


@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class OutcastScenes(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        root = Path(cls.tmp.name)
        code = "\n".join(x for x in read("PhantomOutcast").splitlines() if not x.startswith("import org.") or ".PhantomOutcastModel." in x)
        think = method(read("PhantomThanatos"), "private synchronized void think(")
        guard = re.search(r"if \(\(template == null\)[^\n]*\n\s*\{\s*return;\s*\}", think)[0]
        (root / "PhantomOutcast.java").write_text(code.replace("System.currentTimeMillis()", "Clock.now").replace("private ", ""), encoding="utf-8")
        tale = "\n".join(x for x in read("PhantomOutcastTale").splitlines() if not x.startswith("import org.") or ".PhantomOutcast" in x)
        (root / "PhantomOutcastTale.java").write_text(tale.replace("System.currentTimeMillis()", "Clock.now").replace("private ", ""), encoding="utf-8")
        (root / "PhantomOutcastModel.java").write_text(read("PhantomOutcastModel"), encoding="utf-8")
        (root / "Stubs.java").write_text(STUBS.replace("/*GUARD*/", guard).replace("static Object attacker(Player p){return null;}", "static Player mob;static Object attacker(Player p){return p==mob?p:null;}") + SPOTS, encoding="utf-8")
        (root / "Check.java").write_text(CHECK, encoding="utf-8")
        run = subprocess.run([str(JAVA / "javac"), "-encoding", "UTF-8", "-nowarn", "-d", ".", *(f.name for f in root.glob("*.java"))], cwd=root, capture_output=True, timeout=120)
        assert run.returncode == 0, (run.stdout + run.stderr).decode("utf-8", "replace")[-4000:]

    def play(self, name):
        run = subprocess.run([str(JAVA / "java"), "-ea", "-Dstderr.encoding=UTF-8", "-cp", ".", PACKAGE + ".Check", name], cwd=self.tmp.name, capture_output=True, timeout=120)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf-8", "replace")[-4000:])

    def test_selftest_in_a_begun_world(self):
        self.play("selftest")

    def test_defender_saves_the_friend(self):
        self.play("rescue")
        self.play("blow")

    def test_dead_friend_is_not_saved(self):
        self.play("order")

    def test_fighting_back_is_not_a_rescue(self):
        self.play("revenge")
        self.assertIn("((hunter.enemyId != 0) && !PhantomOutcast.getInstance().doomed(player))", read("PhantomHunterManager"))

    def test_passer_by_tells_and_calls(self):
        """Прохожий рассказывает живому и зовёт к воротам; злые ждут, пока тот придёт (автор, 2026-12-26: «пока я качался я вообще не знал ничего о нём»)."""
        self.play("tale")
        self.play("noshow")
        self.play("quiet")
        self.play("already")

    def test_nobody_dies_uninvited(self):
        self.play("patient")

    def test_tale_survives_the_field(self):
        self.play("bitten")
        self.play("two")

    def test_window_hides_his_name(self):
        """Окно «Разум»: пешки рассказывают о нём другим, но в строках и заметках окна его имени нет."""
        api = (Path(brain.__file__).parent / "api.py").read_text(encoding="utf-8")
        view = api[api.index("def mind_view("):api.index("def mind_forget(")]
        self.assertIn('talk["recent"] = [x for x in talk["recent"] if not any(n in x["text"].lower() for n in names)]', view)
        told = method(read("PhantomOutcast"), "void told(")
        self.assertNotIn("name()", told, "имя не уходит в память разговора")

    def test_childhood_goes_by_hours(self):
        self.play("slow")

    def test_every_word_is_translated(self):
        tale = read("PhantomOutcastTale")
        words = re.findall(r'"([^"]+)"', tale[tale.index("// ---------- Слова ----------"):tale.index("private static final class Tale")])
        speech = read("PhantomSpeech")
        self.assertGreater(len(words), 40)
        for line in words:
            self.assertIn(f'EN.put("{line}", ', speech)
            self.assertEqual(line.count("%s"), re.search(re.escape(f'EN.put("{line}", ') + r'"([^"]*)"', speech)[1].count("%s"), line)

    def test_beating_does_not_kill(self):
        self.play("beating")

    def test_words_have_an_addressee(self):
        self.play("words")
        self.play("after")

    def test_poison_is_not_betrayal(self):
        self.play("poison")

    def test_teller_answers_only_about_him(self):
        self.play("gossip")

    def test_first_kill_is_told_once(self):
        self.play("first")

    def test_veteran_does_not_move_the_story(self):
        self.play("veteran")

    def test_news(self):
        self.play("news")
        post = method(read("PhantomNews"), "static void post(")
        self.assertLess(post.index("PhantomOutcast.named(who, text)"), post.index("ITEMS.addLast"))

    def test_window_does_not_name_him(self):
        """Состав пати и отношения в L2HubHunters.json — без секретного; ведёт пати он — пати в окне нет вовсе."""
        from tests.test_free_buffs import java
        java("Window", """
import java.util.*;public class Window{
static class Party{final List<Player> all;Party(Player... p){all=List.of(p);}Player getLeader(){return all.get(0);}List<Player> getMembers(){return all;}}
static class Player{final String name;Party party;Player(String n){name=n;}String getName(){return name;}boolean isInParty(){return party!=null;}Party getParty(){return party;}}
static class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return p.name.equals("Thanatos");}}
""" + method(read("PhantomHunterManager"), "private static void partyStatus(") + """
static String of(Player me,Player... party){me.party=party.length==0?null:new Party(party);final StringBuilder sb=new StringBuilder();partyStatus(sb,me);return sb.toString();}
public static void main(String[] a){final Player v=new Player("Vovan"),h=new Player("Hero"),t=new Player("Thanatos");
assert of(v).equals("\\"party\\":\\"\\"");assert of(v,h,t,v).equals("\\"party\\":\\"Hero\\",\\"partyMembers\\":[\\"Hero\\",\\"Vovan\\"]"):of(v,h,t,v);assert of(v,t,v).equals("\\"party\\":\\"\\""):of(v,t,v);}}
""")
        self.assertIn("partyStatus(sb, player);", method(read("PhantomHunterManager"), "private void writeStatus("))
        self.assertIn("PhantomManager.isSecret(name)", method(read("PhantomRelations"), "void top("))

    def test_stays_apart(self):
        """Ни «лфм», ни дуэли, ни кидков в обмене: он молчит и занял бы чужое место, а исход ушёл бы в летопись."""
        manager = read("PhantomHunterManager")
        cut = manager[manager.index("final int gap = raid ? RAID_LFM_LEVEL_GAP"):manager.index("candidates.add(hunter);")]
        self.assertIn("PhantomOutcast.child(hunter.template)", cut)
        self.assertIn("if (PhantomOutcast.getInstance().plays(hunter))", method(read("PhantomDuel"), "private String busy("), "участник сцены на дуэль не идёт")
        duel = method(read("PhantomDuel"), "public synchronized void onChallenged(")
        self.assertIn("PhantomOutcast.child(phantom)", duel[:duel.index("return;")])
        self.assertIn("!PhantomManager.getInstance().isSecret(hunter)", method(read("PhantomMoments"), "private boolean canDeal("))
        wait = method(manager, "private void selfTest()")
        self.assertLess(wait.index('"OUTCAST".equalsIgnoreCase'), wait.index("GlobalVariablesManager.getInstance().set(SELF_TEST_VARIABLE"))


if __name__ == "__main__":
    unittest.main()
