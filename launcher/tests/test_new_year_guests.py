# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Новый год: настоящий PhantomNewYear на заглушках мира и своих часах. День 31 декабря, сбор в 23:45, счёт и залп по секундам, кого зовут и кого отпускают."""
import subprocess
import tempfile
import unittest
from pathlib import Path

if __package__:
    from .test_clan_recruit_result import JAVA, java_command
else:
    from test_clan_recruit_result import JAVA, java_command

GAME = "org.l2jmobius.gameserver"
PHANTOM = GAME + ".managers.phantom"
ENTITY = f"import java.util.*;import {GAME}.entity.*;import {GAME}.entity.actor.Player;import {GAME}.entity.zone.ZoneId;import {GAME}.geoengine.GeoEngine;"

STUBS = {
    "org.l2jmobius.commons.threads.ThreadPool": """import java.util.*;public class ThreadPool{public static long now;static long order;public static TreeMap<long[],Runnable> tasks=new TreeMap<>((a,b)->a[0]!=b[0]?Long.compare(a[0],b[0]):Long.compare(a[1],b[1]));
 public static void schedule(Runnable r,long d){tasks.put(new long[]{now+Math.max(0,d),order++},r);}
 public static void until(long to){while(!tasks.isEmpty()&&tasks.firstKey()[0]<=to){var e=tasks.pollFirstEntry();now=e.getKey()[0];e.getValue().run();}now=to;}}""",
    "org.l2jmobius.commons.util.Rnd": "public class Rnd{static java.util.Random r=new java.util.Random(1);public static int get(int n){return r.nextInt(n);}public static int get(int a,int b){return a+r.nextInt(b-a+1);}public static boolean nextBoolean(){return r.nextBoolean();}}",
    GAME + ".config.custom.PhantomHuntersConfig": "public class PhantomHuntersConfig{public static boolean HUNTER_NEW_YEAR=true;public static int HUNTER_NEW_YEAR_CROWD=80;}",
    GAME + ".entity.WorldObject": "public class WorldObject{}",
    GAME + ".entity.Location": "public class Location{public int x,y,z;public Location(int a,int b,int c){x=a;y=b;z=c;}public int getX(){return x;}public int getY(){return y;}public int getZ(){return z;}}",
    GAME + ".entity.zone.ZoneId": "public enum ZoneId{PEACE,SIEGE}",
    GAME + ".entity.actor.Attackable": "public class Attackable{public boolean isRaid(){return true;}public boolean isDead(){return false;}public boolean isInCombat(){return true;}}",
    GAME + ".data.xml.MapRegionData": ENTITY + "public class MapRegionData{static MapRegionData i=new MapRegionData();public static MapRegionData getInstance(){return i;}public int getMapRegionLocId(Player p){return p.region;}}",
    GAME + ".entity.World": ENTITY + "public class World{public static boolean boss;public static <T> void forEachVisibleObjectInRange(Object o,Class<T> c,int r,java.util.function.Consumer<T> f){if(boss)f.accept(c.cast(new org.l2jmobius.gameserver.entity.actor.Attackable()));}public static Map<Integer,Player> all=new LinkedHashMap<>();public static Collection<Player> getPlayers(){return all.values();}public static Player getPlayer(int id){return all.get(id);}}",
    GAME + ".mechanics.events.EventType": "public enum EventType{ON_PLAYER_DLG_ANSWER}",
    GAME + ".mechanics.events.holders.actor.player.OnPlayerDlgAnswer": "public class OnPlayerDlgAnswer{int a,k;public OnPlayerDlgAnswer(int answer,int key){a=answer;k=key;}public int getAnswer(){return a;}public int getRequesterId(){return k;}}",
    GAME + ".mechanics.events.returns.TerminateReturn": "public class TerminateReturn{public TerminateReturn(boolean a,boolean b,boolean c){}}",
    GAME + ".mechanics.events.listeners.FunctionEventListener": f"import {GAME}.mechanics.events.EventType;import {GAME}.mechanics.events.holders.actor.player.OnPlayerDlgAnswer;import {GAME}.mechanics.events.returns.TerminateReturn;public class FunctionEventListener{{public java.util.function.Function<OnPlayerDlgAnswer,TerminateReturn> f;public FunctionEventListener(Object c,EventType t,java.util.function.Function<OnPlayerDlgAnswer,TerminateReturn> f,Object o){{this.f=f;}}}}",
    GAME + ".network.serverpackets.ServerPacket": "public class ServerPacket{}",
    GAME + ".network.serverpackets.ConfirmDlg": "public class ConfirmDlg extends ServerPacket{public String text;public int time,key;public ConfirmDlg(String t){text=t;}public ConfirmDlg addTime(int t){time=t;return this;}public ConfirmDlg addRequesterId(int k){key=k;return this;}}",
    GAME + ".network.serverpackets.MagicSkillUse": "public class MagicSkillUse extends ServerPacket{public Object who;public int type;public MagicSkillUse(Object a,Object b,int c,int d,int e,int f){who=a;type=c;}}",
    GAME + ".mechanics.skill.Skill": "public record Skill(String getName){}",
    # 2025 здесь — чужое умение, как на Essence.
    GAME + ".data.xml.SkillData": f"import {GAME}.mechanics.skill.Skill;public class SkillData{{static SkillData i=new SkillData();public static SkillData getInstance(){{return i;}}public int getMaxLevel(int id){{return id>=2023&&id<=2025?1:0;}}public Skill getSkill(int id,int l){{if(getMaxLevel(id)==0)throw new AssertionError(\"незнакомое умение \"+id);return id==2023?new Skill(\"Elven Firework\"):id==2024?new Skill(\"Firecracker\"):id==2025?new Skill(\"Lightning Strike\"):null;}}}}",
    GAME + ".network.serverpackets.SocialAction": "public class SocialAction extends ServerPacket{public SocialAction(int a,int b){}}",
    GAME + ".entity.actor.Player": ENTITY + f"import {GAME}.network.serverpackets.*;import {GAME}.mechanics.events.listeners.*;import {GAME}.mechanics.events.holders.actor.player.*;import org.l2jmobius.commons.threads.ThreadPool;" + """public class Player extends WorldObject{
 public int id,level,pvp,tele,x,y,z,instance,region;public List<String> told=new ArrayList<>();public Vars vars=new Vars();public static class Vars{public Map<String,Object> m=new HashMap<>();public void set(String k,String v){m.put(k,v);}public String getString(String k,String d){return (String)m.getOrDefault(k,d);}public void remove(String k){m.remove(k);}}
 public Vars getVariables(){return vars;}public boolean jailed,ship;public boolean isJailed(){return jailed;}public boolean isInVehicle(){return ship;}public boolean isFlying(){return false;}
 public boolean human,dead,combat,auto,lair,watching,called,store,arena,moving;public WorldObject target;public Party party;
 public List<Long> salutes=new ArrayList<>();public Map<Integer,Integer> fired=new HashMap<>();public Set<Integer> types=new TreeSet<>();public int dances;public ConfirmDlg dlg;public List<FunctionEventListener> listeners=new ArrayList<>();
 public Player(int i,int l,int x,int y){this.x=x;this.y=y;id=i;level=l;}
 public static class Party{public List<Player> members=new ArrayList<>();public List<Player> getMembers(){return members;}}
 public Party getParty(){return party;}
 public int getX(){return x;}public int getY(){return y;}public int getZ(){return z;}
 public int getObjectId(){return id;}public String getName(){return "P"+id;}public int getLevel(){return level;}public boolean isOnline(){return World.all.get(id)==this;}public boolean isDead(){return dead;}
 public boolean isInStoreMode(){return store;}public int getInstanceId(){return instance;}public boolean isInOlympiadMode(){return arena;}public boolean inObserverMode(){return watching;}public boolean isInDuel(){return false;}
 // Города стенда: круг в 2000 вокруг начала координат. Поле у замка мирным не бывает.
 public boolean isInsideZone(ZoneId z){return z==ZoneId.PEACE&&Math.hypot(x,y)<2000;}public boolean isInParty(){return party!=null;}public boolean isTeleporting(){return false;}public boolean isInCombat(){return combat;}
 public int getPvpFlag(){return pvp;}public WorldObject getTarget(){return target;}
 public double calculateDistance2D(Player o){return Math.hypot(x-o.x,y-o.y);}public double calculateDistance3D(Player o){return Math.hypot(calculateDistance2D(o),z-o.z);}
 public double calculateDistance2D(Location o){return Math.hypot(x-o.x,y-o.y);}public double calculateDistance3D(Location o){return Math.hypot(calculateDistance2D(o),z-o.z);}
 public boolean isMoving(){return moving;}public boolean isCastingNow(){return false;}public boolean isSitting(){return false;}public void standUp(){}public void setRunning(){}
 public void sendMessage(String s){told.add(s);}public void sendPacket(ServerPacket p){if(p instanceof MagicSkillUse m){salutes.add(ThreadPool.now);fired.merge(((Player)m.who).id,1,Integer::sum);types.add(m.type);}if(p instanceof SocialAction)dances++;if(p instanceof ConfirmDlg d)dlg=d;}
 public void addListener(FunctionEventListener l){listeners.add(l);}public void removeListener(FunctionEventListener l){listeners.remove(l);}
 public boolean answer(boolean yes){ConfirmDlg d=dlg;dlg=null;boolean took=false;for(var l:List.copyOf(listeners)){if(l.f.apply(new OnPlayerDlgAnswer(1,d.key+1))!=null)throw new AssertionError("чужой ответ");took|=l.f.apply(new OnPlayerDlgAnswer(yes?1:0,d.key))!=null;}return took;}
 public boolean isAutoPlaying(){return auto;}public AI getAI(){return new AI();}public static class AI{public void setIntentionActive(){}}
 public void teleToLocation(Location l,boolean r){x=l.x;y=l.y;z=l.z;tele++;}
}""",
    GAME + ".geoengine.GeoEngine": "public class GeoEngine{static GeoEngine i=new GeoEngine();public static GeoEngine getInstance(){return i;}public int getHeight(int x,int y,int z){return z;}}",
    GAME + ".taskmanagers.AutoPlayTaskManager": ENTITY + "public class AutoPlayTaskManager{static AutoPlayTaskManager i=new AutoPlayTaskManager();public static AutoPlayTaskManager getInstance(){return i;}public void startAutoPlay(Player p){p.auto=true;}public void stopAutoPlay(Player p){p.auto=false;}}",
    GAME + ".managers.ZoneManager": ENTITY + "public class ZoneManager{static ZoneManager i=new ZoneManager();static class BossZone{}static class TownZone{}public static ZoneManager getInstance(){return i;}public List<Object> getZones(Player p){return p.lair?List.of(new TownZone(),new BossZone()):List.of(new TownZone());}}",
}
SINGLES = {
    "PhantomNews": "static int posts;static void post(String a,String b,Object c,Object d){posts++;}",
    "PhantomText": "static String tr(String s){return s;}",
    "PhantomNear": "boolean isLive(Player p){return p.human;}",
    "PhantomEvents": "enum Drive{NONE,FIGHTS,DONE} boolean isBusy(Player p){return false;}",
    "PhantomOlympiad": "boolean isBusy(Player p){return false;}",
    "PhantomRaid": "String raidOf(Player p){return null;}",
    "PhantomRelations": "boolean isFriend(Player a,Player b){return a.id==40;}",
    "PhantomSpeech": "static boolean en(){return false;}static String line(String s){return s;}static String format(String s,Object... a){return String.format(s,a);}",
    "PhantomChat": "record Said(long at,int id,String text){}static final List<Said> said=new ArrayList<>();static final List<Player> cried=new ArrayList<>();void hunterSay(Player p,String a,String b){said.add(new Said(org.l2jmobius.commons.threads.ThreadPool.now,p.id,a));}void hunterAlarm(Player p,String a){cried.add(p);}",
    "PhantomManager": "static int secret;boolean isSecret(Player p){return p.id==secret;}boolean isPhantom(Player p){return !p.human;}",
    "PhantomDuel": "static Player bitten;static Object attacker(Player p){return p==bitten?p:null;}",
    # Пешка идёт к цели только там, где дорога есть: на своём этаже.
    "PhantomHunterManager": "static void runTo(Player p,Location l){runs++;if(Math.abs(p.z-l.z)<300&&!stuck){p.x=l.x;p.y=l.y;p.z=l.z;}}static boolean stuck;static int runs;boolean festive(Player p,long now){return !p.called;}boolean isHunting(Player p){return !p.human;}",
    "PhantomCompat": "static int wide=1000000;static boolean canMoveToTarget(GeoEngine g,int a,int b,int c,int d,int e,int f,int h){return Math.hypot(a-d,b-e)<=wide;}static void leave7sDungeon(Player p){}static boolean holdsFlag(Player p){return false;}",
}
CHECK = "import java.lang.reflect.*;import java.time.*;import java.util.stream.*;import org.l2jmobius.commons.threads.ThreadPool;" + ENTITY + """
public class Check{
 static final Location FIELD=new Location(147480,15336,-1376);static PhantomNewYear n;static List<Player> home=new ArrayList<>();static long control;static int most;
 static long at(int month,int day,int h,int m,int s){return ZonedDateTime.of(month==1?2027:2026,month,day,h,m,s,0,java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();}
 static List<Player> pawns(){return World.all.values().stream().filter(p->!p.human).toList();}
 static List<Player> guests(){return pawns().stream().filter(n::isGuest).toList();}
 static List<Player> near(Player o,int r){return pawns().stream().filter(p->p.calculateDistance3D(o)<r).toList();}
 static void fresh(long now)throws Exception{Constructor<PhantomNewYear> c=PhantomNewYear.class.getDeclaredConstructor();c.setAccessible(true);n=c.newInstance();
  World.all.clear();home.clear();PhantomChat.said.clear();PhantomChat.cried.clear();PhantomNews.posts=0;PhantomManager.secret=0;PhantomDuel.bitten=null;World.boss=false;PhantomNewYear.clock=()->ThreadPool.now;org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD=80;PhantomHunterManager.stuck=false;PhantomCompat.wide=1000000;ThreadPool.tasks.clear();ThreadPool.now=now;control=now;most=0;}
 static Player live(int id,int level,int x,int y){Player l=new Player(id,level,x,y);l.human=true;World.all.put(id,l);return l;}
 static void crowd(int from,int to,int level){for(int i=from;i<to;i++)World.all.put(i,new Player(i,level,30000+i*10,5000));}
 // Мир живёт до этого мига: праздник смотрит раз в 10 с, охотники думают каждые 2 с.
 static void run(long to){while(ThreadPool.now<to){long now=Math.min(to,ThreadPool.now+2000);ThreadPool.until(now);
   if(now>=control){n.control(pawns(),now);control=now+10000;}
   for(Player p:pawns()){boolean was=n.isGuest(p);var d=n.drive(p,now,p.called);if(was&&!n.isGuest(p)){home.add(p);if(d==PhantomEvents.Drive.DONE){p.x=30000+p.id*10;p.y=5000;p.z=0;}}}
   most=Math.max(most,guests().size());}}
 static void is(Object want,Object got,String what){if(!want.equals(got))throw new AssertionError(what+": "+got+" вместо "+want);}
 static void between(int a,int b,int got,String what){if(got<a||got>b)throw new AssertionError(what+": "+got+", ждали "+a+"–"+b);}
 static List<PhantomChat.Said> said(String part){return PhantomChat.said.stream().filter(s->s.text().contains(part)).toList();}

 static void day()throws Exception{
  // Три часа в городе: забегают по двое-четверо каждые 10–20 минут, новые люди, поздравляют с наступающим, зовут на вечер и уходят.
  fresh(at(12,31,12,0,0));Player live=live(1,80,0,0);crowd(2,30,20);crowd(30,50,80);PhantomManager.secret=30;run(at(12,31,12,1,50));is(0,guests().size(),"сразу после входа никого");
  run(at(12,31,15,0,0));between(9,19,said("собира").size()+said("общий сбор").size()+said("толпа").size()+said("сходимся").size(),"приглашений на вечер за три часа");between(2,4,most,"гостей разом");
  List<PhantomChat.Said> wishes=PhantomChat.said.stream().filter(s->s.text().contains("P1")).toList();between(20,70,wishes.size(),"поздравлений");
  is(true,wishes.stream().allMatch(s->s.text().contains("наступающ")),"с наступающим, а не с новым");is(true,wishes.stream().limit(4).anyMatch(s->s.id()==40),"друг — в первой же компании");
  is(true,wishes.stream().limit(20).map(PhantomChat.Said::id).distinct().count()==20,"люди не повторяются");is(true,wishes.stream().noneMatch(s->s.id()==30),"секретный не приходит");
  is(true,live.salutes.size()>=wishes.size(),"салют от каждого: "+live.salutes.size());between(0,4,guests().size(),"остальные ушли");is(0,PhantomChat.cried.size(),"днём не орут");
  // В поле — один-двое и только сверстники. В лавке, на арене и в логове не трогают.
  fresh(at(12,31,12,0,0));live=live(1,80,100000,100000);crowd(2,30,20);crowd(30,50,75);run(at(12,31,14,0,0));between(1,2,most,"в поле");is(true,home.stream().allMatch(p->p.level==75),"в поле сверстники");
  for(int k=0;k<4;k++){fresh(at(12,31,12,0,0));live=live(1,80,0,0);crowd(2,30,80);live.store=k==0;live.arena=k==1;live.lair=k==2;live.dead=k==3;run(at(12,31,13,0,0));is(0,most,"занят "+k);}
  // Живых нет — никто никуда не идёт.
  fresh(at(12,31,23,40,0));crowd(2,100,80);run(at(1,1,0,30,0));is(0,most,"без живых");is(0,PhantomChat.cried.size(),"без живых не кричат");is(1,PhantomNews.posts,"запись в летописи");
 }

 static void night()throws Exception{
  // Согласился: перенесли на поле, толпа собралась за пять минут, у каждого своё место.
  fresh(at(12,31,23,44,0));Player live=live(1,30,500,0);crowd(2,40,5);crowd(40,200,80);Player mate=new Player(300,30,500,50);mate.party=new Player.Party();live.party=mate.party;mate.party.members.addAll(List.of(live,mate));World.all.put(300,mate);
  run(at(12,31,23,45,20));if(live.dlg==null)throw new AssertionError("не спросили");is(60000,live.dlg.time,"минута на ответ");is(true,live.dlg.text.startsWith("P40 "),"зовёт друг: "+live.dlg.text);
  is(true,live.answer(true),"ответ принят");is(true,live.calculateDistance3D(FIELD)<1,"на поле");mate.x=live.x+60;mate.y=live.y;mate.z=live.z;for(int i=0;i<8&&guests().isEmpty();i++)run(ThreadPool.now+2000);is(50,guests().size(),"первая пачка");
  run(at(12,31,23,51,0));is(80,guests().size(),"толпа");PhantomHunterManager.runs=0;live.dances=0;int spoke=PhantomChat.said.size();run(at(12,31,23,55,0));var noise=PhantomChat.said.subList(spoke,PhantomChat.said.size());between(90,260,noise.size(),"четыре минуты болтовни");
  is(true,noise.stream().map(PhantomChat.Said::text).distinct().count()>45,"не одно и то же");is(true,PhantomHunterManager.runs>60,"кто-то носится: "+PhantomHunterManager.runs);is(true,live.dances>300,"кто-то пляшет: "+live.dances);run(at(12,31,23,55,40));is(true,guests().stream().map(p->p.x+","+p.y).distinct().count()>70,"места свои");is(true,guests().stream().allMatch(p->p.calculateDistance2D(live)<900),"вокруг");
  is(false,n.isGuest(mate),"напарник остаётся с хозяином");between(1,3,PhantomChat.cried.size(),"зовут криком");
  // Счёт: каждую секунду своё число, вразнобой, по порядку.
  run(at(12,31,23,59,48));PhantomChat.said.clear();live.salutes.clear();run(at(12,31,23,59,59)+900);
  for(int k=10;k>0;k--){int number=k;long want=at(1,1,0,0,0)-k*1000L;var rows=PhantomChat.said.stream().filter(s->s.text().matches(number+"[!.]+")).toList();is(6,rows.size(),"голосов на "+k);is(true,rows.stream().allMatch(s->s.at()>=want&&s.at()<=want+250),"вовремя "+k);}
  is(60,PhantomChat.said.size(),"счёт никто не перебивает");is(0,live.salutes.size(),"раньше времени не пускают");
  // Полночь: треть толпы пускает сразу, остальные следом, у каждого свой запас и свой салют.
  live.fired.clear();live.types.clear();run(at(1,1,0,0,0)+1300);between(15,50,live.salutes.size(),"первый залп");is(true,live.salutes.stream().allMatch(t->t>=at(1,1,0,0,0)),"не раньше полуночи");is(true,live.salutes.stream().map(t->t/100).distinct().count()>5,"вразнобой");
  run(at(1,1,0,1,58));is(12,said("P1").size(),"по имени");is(true,said("P1").stream().allMatch(s->!s.text().contains("наступающ")),"уже с новым годом");between(250,500,live.salutes.size(),"салютов");is(true,live.fired.size()>=80,"пустил каждый: "+live.fired.size());is(true,live.fired.values().stream().anyMatch(n->n>=9)&&live.fired.values().stream().anyMatch(n->n<=2),"у кого один, у кого десять");is("[2023, 2024]",live.types.toString(),"салюты разные, чужого умения нет");
  // Расходятся постепенно, в 00:20 никого; живого зовут обратно.
  run(at(1,1,0,7,50));is(80,guests().size(),"ещё стоят");run(at(1,1,0,14,0));between(20,65,guests().size(),"расходятся");run(at(1,1,0,20,30));is(0,guests().size(),"разошлись");
  if(live.dlg==null)throw new AssertionError("обратно не позвали");live.answer(true);is(500,live.x,"вернулся");is(80L,home.stream().map(p->p.id).distinct().count(),"все дома");is(true,home.stream().allMatch(p->p.x==30000+p.id*10&&p.y==5000),"вернули даром туда, откуда взяли");is(true,live.vars.m.isEmpty(),"точка возврата снята");
  // Лишних ушей не осталось.
  run(at(1,1,0,23,0));is(0,live.listeners.size(),"слушатели сняты");
 }

 static void stays()throws Exception{
  // Отказался: толпа прыгает к нему. Поле с мобами — слабых не зовут, сильных берут.
  fresh(at(12,31,23,44,0));Player live=live(1,60,100000,100000);crowd(2,60,20);crowd(60,100,55);crowd(100,200,85);run(at(12,31,23,45,20));live.answer(false);is(100000,live.x,"остался");
  run(at(12,31,23,50,30));is(80,near(live,900).size(),"у него");is(true,guests().stream().allMatch(p->p.level>=50),"слабых не зовут");
  // Прошёлся — стоят, встал в стороне — перешли; убежал далеко — прыгнули следом.
  live.x+=1000;live.moving=true;run(at(12,31,23,51,0));is(0,near(live,100).size(),"на бегу не дёргаются");live.moving=false;run(at(12,31,23,51,40));is(80,near(live,900).size(),"перешли");
  live.x+=50000;live.moving=true;run(at(12,31,23,52,20));is(80,near(live,900).size(),"прыгнули следом");
  // Клиент упал: три минуты толпа ждёт на месте, вернулся — всё как было. Не вернулся — расходятся.
  live.moving=false;run(at(12,31,23,53,0));World.all.remove(1);run(at(12,31,23,55,0));is(80,guests().size(),"ждут вылетевшего");World.all.put(1,live);live.dlg=null;run(at(12,31,23,55,30));is(80,near(live,900).size(),"дождались");is(true,live.dlg==null,"второй раз не спрашивают");
  World.all.remove(1);run(at(12,31,23,59,20));is(0,guests().size(),"не вернулся — разошлись");
  // Промолчал минуту — то же, что отказ; поздний ответ уже ничего не решает.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);crowd(2,200,20);run(at(12,31,23,45,50));is(0,guests().size(),"ждут ответа");run(at(12,31,23,50,30));is(80,near(live,900).size(),"молчание — придут сами");is(false,live.answer(true),"поздно");is(0,live.x,"не перенесли");
  // Тесно: сколько мест, столько и придёт.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);crowd(2,200,60);PhantomCompat.wide=250;run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,52,0));between(20,29,guests().size(),"тесно");
  // В инстансе: ждут на поле, вышел — спросили.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);live.instance=7;crowd(2,200,60);run(at(12,31,23,50,0));is(true,live.dlg==null,"в инстансе не спрашивают");is(50,pawns().stream().filter(p->p.calculateDistance2D(FIELD)<900).toList().size(),"на поле ждёт одна пачка: туда ещё никто не согласился");
  live.instance=0;run(at(12,31,23,50,20));is(true,live.answer(true),"спросили на выходе");run(at(12,31,23,51,10));is(80,near(live,900).size(),"сразу со всеми");
  // Двое живых: один на поле, другой у себя — две толпы; двое рядом — одна.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);Player two=live(401,60,300,0),far=live(402,60,-300000,0);crowd(2,400,60);run(at(12,31,23,45,20));live.answer(false);two.answer(false);far.answer(true);run(at(12,31,23,52,0));
  is(160,guests().size(),"толп две");is(80,near(live,1300).size(),"на двоих одна");is(80,near(far,900).size(),"на поле своя");
  // Зашёл в 00:05: толпы нет, забежали двое-трое и поздравили уже с новым.
  fresh(at(1,1,0,5,0));live=live(1,60,0,0);crowd(2,60,60);run(at(1,1,0,20,30));between(2,4,most,"опоздавшему");is(true,said("P1").size()>=2&&said("наступающ").isEmpty(),"с новым");is(0,guests().size(),"ушли");
 }

 static void thousand()throws Exception{
  // Вся тысяча: пачками по полсотни, не больше двадцати пяти появлений за две секунды, к полуночи на месте.
  fresh(at(12,31,23,44,0));org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD=1000;Player live=live(1,60,0,0);crowd(2,1202,60);run(at(12,31,23,45,20));live.answer(true);
  int worst=0;for(int was=0;ThreadPool.now<at(12,31,23,57,0);){run(ThreadPool.now+2000);int tele=pawns().stream().mapToInt(p->p.tele).sum();worst=Math.max(worst,tele-was);was=tele;}
  is(1000,guests().size(),"тысяча");between(5,25,worst,"появлений за две секунды");is(1000,near(live,2000).size(),"все вокруг");
  run(at(12,31,23,59,50));live.salutes.clear();run(at(1,1,0,1,59));Map<Long,Integer> sky=new TreeMap<>();for(long t:live.salutes)sky.merge(t/1000,1,Integer::sum);long zero=at(1,1,0,0,0)/1000;
  between(150,300,sky.get(zero),"первая секунда");between(1,62,sky.entrySet().stream().filter(e->e.getKey()>zero+1).mapToInt(Map.Entry::getValue).max().getAsInt(),"салютов в секунду потом");is(true,live.salutes.size()>3000,"салютов всего: "+live.salutes.size());
  // Залп прошёл, а стадия сменится только со следующим тиком: предполуночных реплик уже нет.
  Set<String> eve=new HashSet<>(List.of(PhantomNewYearTalk.EVE));for(String[] t:PhantomNewYearTalk.EVE_TALKS)eve.addAll(List.of(t));
  is(List.of(),PhantomChat.said.stream().filter(s->s.at()>zero*1000+3000&&eve.contains(s.text())).toList(),"после залпа о полуночи не спрашивают");
  run(at(1,1,0,20,40));is(0,guests().size(),"разошлись");is(1000L,home.stream().map(p->p.id).distinct().count(),"все дома");
 }

 static int[] jumps(long to){int worst=0,was=pawns().stream().mapToInt(p->p.tele).sum(),first=was;while(ThreadPool.now<to){run(ThreadPool.now+2000);int tele=pawns().stream().mapToInt(p->p.tele).sum();worst=Math.max(worst,tele-was);was=tele;}return new int[]{worst,was-first};}
 static void moves()throws Exception{
  // Тысяча вокруг живого, а он улетел в другой край: переезжают пачками, не за один тик.
  fresh(at(12,31,23,44,0));org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD=1000;Player live=live(1,60,0,0);crowd(2,1202,60);run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,55,0));is(1000,near(live,2000).size(),"собрались");
  live.x=-200000;int[] j=jumps(at(12,31,23,57,30));between(10,45,j[0],"появлений за две секунды");is(1000,near(live,2000).size(),"все у него");
  // Второй живой зашёл позже: мир делят, а не достаётся всё первому.
  fresh(at(12,31,23,44,0));org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD=1000;live=live(1,60,0,0);crowd(2,1202,60);run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,52,0));Player two=live(1500,60,-300000,0);run(at(12,31,23,52,40));two.answer(false);run(at(12,31,23,58,30));
  between(350,420,near(live,2000).size(),"у первого");between(350,420,near(two,2000).size(),"у второго");
  // Вышел из инстанса и промолчал: толпа поля его не обделила.
  fresh(at(12,31,23,44,0));org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_NEW_YEAR_CROWD=1000;live=live(1,60,0,0);live.instance=7;crowd(2,1202,60);run(at(12,31,23,50,0));live.instance=0;run(at(12,31,23,58,30));is(true,near(live,2000).size()>700,"своя толпа: "+near(live,2000).size());
 }

 static void leaves()throws Exception{
  // Согласился и ушёл с поля: толпа находит его там, где он встал.
  fresh(at(12,31,23,44,0));Player live=live(1,60,0,0);crowd(2,200,60);run(at(12,31,23,45,20));live.answer(true);run(at(12,31,23,50,0));live.x=0;live.y=0;live.z=0;run(at(12,31,23,55,30));is(80,near(live,900).size(),"пришли следом");
  run(at(12,31,23,59,50));live.salutes.clear();run(at(1,1,0,0,0)+1300);between(15,50,live.salutes.size(),"и залп при нём");run(at(1,1,0,20,40));is(true,live.dlg==null&&live.vars.m.isEmpty(),"ушёл сам — возвращать некуда");
  // Ушёл с поля уже после залпа: толпа допразднует на поле, за ним не бежит.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);crowd(2,200,60);run(at(12,31,23,45,20));live.answer(true);run(at(1,1,0,0,12));live.x=0;live.y=0;live.z=0;run(at(1,1,0,4,0));is(80,guests().size(),"праздник не бросили");is(0,near(live,2000).size(),"и следом не бегут");
  // Вышел спать в 00:05: вернуться предложат, когда зайдёт. «Нет» — больше не спросят.
  fresh(at(12,31,23,44,0));live=live(1,60,700,0);crowd(2,200,60);run(at(12,31,23,45,20));live.answer(true);run(at(1,1,0,5,0));World.all.remove(1);live.dlg=null;run(at(1,1,0,21,0));is(0,guests().size(),"разошлись");
  World.all.put(1,live);control=ThreadPool.now=at(1,1,9,0,0);run(at(1,1,9,0,40));if(live.dlg==null)throw new AssertionError("наутро не предложили");live.answer(true);is(700,live.x,"наутро вернулся");run(at(1,1,9,30,0));is(true,live.dlg==null,"и отстали");
  fresh(at(1,1,9,0,0));live=live(1,60,0,0);live.teleToLocation(FIELD,false);live.vars.set("NEW_YEAR_HOME","700 0 0");run(at(1,1,9,0,40));live.answer(false);run(at(1,1,9,30,0));is(true,live.dlg==null&&live.vars.m.isEmpty(),"отказался — забыли");
  // Перезапуск в 23:50: он уже на поле — не спрашивают, точка возврата цела.
  fresh(at(12,31,23,50,0));live=live(1,60,0,0);live.teleToLocation(FIELD,false);live.vars.set("NEW_YEAR_HOME","700 0 0");crowd(2,200,60);run(at(12,31,23,55,0));is(true,live.dlg==null,"уже на поле");is(80,near(live,900).size(),"толпа на поле");is("700 0 0",live.vars.getString("NEW_YEAR_HOME",""),"точка возврата цела");
  // «Да» из лавки: перенести нельзя — сказали и пришли сами. На корабле и в тюрьме не спрашивают.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);live.store=true;crowd(2,200,60);run(at(12,31,23,45,20));live.answer(true);is(0,live.x,"из лавки не переносят");is(1,live.told.size(),"сказали почему");run(at(12,31,23,51,0));is(80,near(live,900).size(),"пришли к лавке");
  for(int k=0;k<2;k++){fresh(at(12,31,23,44,0));live=live(1,60,0,0);live.ship=k==0;live.jailed=k==1;crowd(2,200,60);run(at(12,31,23,47,0));is(true,live.dlg==null,"не спрашивают "+k);}
  // Мир ещё пуст: спросят, как только будет кому звать.
  fresh(at(12,31,23,46,0));live=live(1,60,0,0);run(at(12,31,23,46,40));is(true,live.dlg==null,"звать некому");crowd(2,200,60);run(at(12,31,23,47,0));is(false,live.dlg==null,"позвали");
 }

 static void late()throws Exception{
  // Вошёл в 23:57: «пятнадцать минут» уже не кричат, в 23:59:45 счёт никто не перебивает.
  fresh(at(12,31,23,57,0));Player live=live(1,60,0,0);crowd(2,200,60);run(at(12,31,23,59,48));is(0,PhantomChat.cried.size(),"поздно звать криком");PhantomChat.said.clear();run(at(12,31,23,59,59)+900);is(true,PhantomChat.said.stream().allMatch(s->s.text().matches("[0-9]+[!.]+")),"счёт чистый");
  // Кричат только в его краю карты.
  fresh(at(12,31,23,59,0));live=live(1,60,0,0);live.region=5;crowd(2,200,60);for(Player p:pawns())if(p.id>190)p.region=5;run(at(1,1,0,1,58));is(true,PhantomChat.cried.stream().allMatch(p->p.region==5),"свой край");
  // Обогнал весь мир: сверстников нет — придут ближние по уровню.
  fresh(at(12,31,12,0,0));live=live(1,85,100000,100000);crowd(2,60,20);crowd(60,80,60);run(at(12,31,13,0,0));is(true,most>0&&home.stream().allMatch(p->p.level==60),"днём ближние по уровню");
  fresh(at(12,31,23,44,0));live=live(1,85,100000,100000);crowd(2,60,20);crowd(60,80,60);run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,52,0));between(12,80,guests().size(),"и в полночь не один");
  // Рядом бьют рейдового босса: днём не лезут, ночью ждут до последнего.
  fresh(at(12,31,12,0,0));live=live(1,60,0,0);crowd(2,60,60);World.boss=true;run(at(12,31,13,0,0));is(0,most,"в рейд не лезут");
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);crowd(2,200,60);World.boss=true;run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,56,50));is(0,guests().size(),"ждут конца боя");run(at(12,31,23,59,30));is(true,guests().size()>20,"но полночь не пропустят");
  // Откуда-то выталкивает: шесть прыжков — и домой, а не до утра.
  fresh(at(12,31,23,44,0));live=live(1,60,0,0);crowd(2,3,60);run(at(12,31,23,45,20));live.answer(false);Player g=World.all.get(2);g.tele=0;for(int i=0;i<40;i++){run(ThreadPool.now+2000);if(n.isGuest(g))g.x=900000;}between(6,24,g.tele,"прыжков");
  // Кусает моб в поле: отбивается, а не пляшет.
  fresh(at(12,31,23,44,0));live=live(1,60,100000,100000);crowd(2,30,60);run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,48,0));g=guests().get(0);PhantomDuel.bitten=g;g.combat=true;run(ThreadPool.now+4000);is(true,g.auto,"отбивается");PhantomDuel.bitten=null;g.combat=false;run(ThreadPool.now+4000);is(false,g.auto,"и снова стоит");
 }

 static void rules()throws Exception{
  // Позвали в пати или бьёт персонаж: дела важнее, но вернётся. Погиб — домой. Не дойти — появится рядом, а не вышло — уйдёт.
  fresh(at(12,31,23,44,0));Player live=live(1,60,0,0);crowd(2,30,60);World.all.get(3).called=true;run(at(12,31,23,45,20));live.answer(false);run(at(12,31,23,50,0));
  Player g=World.all.get(2);is(false,n.isGuest(World.all.get(3)),"занятого не зовут");is(PhantomEvents.Drive.FIGHTS,n.drive(g,ThreadPool.now,false),"стоит");is(PhantomEvents.Drive.NONE,n.drive(g,ThreadPool.now,true),"дела важнее");is(true,n.isGuest(g),"и вернётся");
  g.dead=true;is(PhantomEvents.Drive.NONE,n.drive(g,ThreadPool.now,false),"погиб");is(false,n.isGuest(g),"место свободно");g.dead=false;g.called=true;
  Player s=World.all.get(4);s.z=-900;s.tele=0;run(ThreadPool.now+60000);between(1,2,s.tele,"с другого этажа");is(true,s.calculateDistance3D(live)<900,"дошёл");
  PhantomHunterManager.stuck=true;s.x=2500;s.z=0;s.tele=0;home.clear();run(ThreadPool.now+20000);is(true,n.isGuest(s),"ещё пробует");
  // Вечером большие события мира ждут.
  is(false,PhantomNewYear.night(at(12,31,22,0,0)),"22:00");is(true,PhantomNewYear.night(at(12,31,22,31,0)),"22:31");is(true,PhantomNewYear.night(at(1,1,0,19,0)),"00:19");is(false,PhantomNewYear.night(at(1,1,0,20,0)),"00:20");is(false,PhantomNewYear.night(at(12,27,23,0,0)),"27 декабря");
 }
 public static void main(String[] a)throws Exception{day();night();thousand();moves();stays();leaves();late();rules();}}"""


class NewYearGuests(unittest.TestCase):
    def test_guests(self):
        java = java_command()
        if not java:
            self.skipTest("Нужен JDK 17+")
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))

        def put(full: str, body: str):
            package, name = full.rsplit(".", 1)
            path = root / "src" / package.replace(".", "/")
            path.mkdir(parents=True, exist_ok=True)
            (path / f"{name}.java").write_text(body if "\npackage " in "\n" + body else f"package {package};\n{body}\n", encoding="utf8")
        for full, body in STUBS.items():
            put(full, body)
        for name, body in SINGLES.items():
            put(f"{PHANTOM}.{name}", f"{ENTITY}public class {name}{{static {name} i=new {name}();static {name} getInstance(){{return i;}}{body}}}")
        for name in ("PhantomNewYear", "PhantomNewYearModel", "PhantomNewYearTalk"):
            put(f"{PHANTOM}.{name}", (JAVA / f"{name}.java").read_text(encoding="utf8"))
        put(f"{PHANTOM}.Check", CHECK)
        javac = java.with_name("javac" + java.suffix)
        r = subprocess.run([javac, "-encoding", "UTF-8", "-d", root / "out", *map(str, (root / "src").rglob("*.java"))], capture_output=True, timeout=90)
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace")[-3000:])
        r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Duser.timezone=America/Moncton", "-cp", root / "out", f"{PHANTOM}.Check"], capture_output=True, timeout=60)
        self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace")[-3000:])


if __name__ == "__main__":
    unittest.main()
