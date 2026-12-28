# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Капитан и пункт управления. Реальные классы High Five на маленьком стенде без мира."""
import unittest

from tests.test_hunter_market_chat import ROOT, run_java

JAVA = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/mechanics/siege"
PATCH = ROOT / "patches/ct26_highfive/0755-fort-objectives.patch"


def source(name):
    text = (JAVA / f"{name}.java").read_text(encoding="utf-8")
    return text[text.index("final class "):]


class FortObjectivesTest(unittest.TestCase):
    def test_power(self):
        """Не списать карту дважды, не открыть штаб по одному условию, забыть блокировку при сбросе."""
        run_java(self, """
import java.util.function.BooleanSupplier;
public class Check {
 public static void main(String[] args) {
  var p=new FortPower(2, 927);
  assert !p.cut(1,false,.1) && !p.cut(1,true,.26) && !p.cut(1,true,0);
  assert p.cut(0,true,.25) && !p.cut(0,true,.25);
  assert p.enter(()->{throw new AssertionError();})==FortPower.Result.CLOSED;
  assert p.cut(1,true,.1) && p.remaining()==0;
  assert p.hint(0,false).equals("9**") && p.hint(1,false).equals("*2*") && p.hint(2,false).equals("**7");
  assert p.type("927",0)==FortPower.Result.CLOSED;
  assert p.enter(()->false)==FortPower.Result.CARD;
  assert p.enter(()->true)==FortPower.Result.OPEN;
  assert p.enter(()->{throw new AssertionError();})==FortPower.Result.CLOSED;
  assert !p.win(true,true);
  for(int i=0;i<2;i++) assert p.type("123",0)==FortPower.Result.WRONG;
  assert p.type("123",0)==FortPower.Result.LOCKED;
  assert p.type("927",59999)==FortPower.Result.LOCKED;
  assert p.type("927",60000)==FortPower.Result.OFF;
  assert !p.win(false,true) && !p.win(true,false) && p.win(true,true) && !p.win(true,true);
  p.reset(351);
  assert !p.off() && !p.open() && p.remaining()==2 && !p.won() && p.hint(1,true).equals("351");
  var small=new FortPower(0,123);
  assert small.off() && !small.win(true,false) && small.win(true,true);
 }
}
""" + source("FortPower"))

    def test_siege(self):
        """Капитан, две очередности захвата, чужая сторона, повторное нажатие, старый таймер."""
        run_java(self, STAND + source("FortPower") + source("FortObjectives"))

    def test_delayed_restore_without_objectives(self):
        """Запоздалый сброс без ключа не закрывает штаб и не отменяет чужой таймер."""
        text = (PATCH.parent / "0762-fort-restore.patch").read_text(encoding="utf8")
        new = "\n".join(s[1:] for s in text.splitlines() if s.startswith("+") and not s.startswith("+++"))
        stamp = new[new.index("private final int _stamp"):new.index("synchronized (FortSiege.this)")]
        run = new[new.index("synchronized (FortSiege.this)"):new.index("private int _restoreStamp")]
        run_java(self, """
class Check {
 public static void main(String[] args) {
  var s=new FortSiege();
  var old=s.new Timer();s._restoreStamp++;var current=s.new Timer();
  old.run();assert s._siegeRestore!=null && s.resets==0;
  current.run();current.run();assert s.resets==1 && s._siegeRestore==null;
  s._siegeRestore=new Object();s._commanders.clear();current.run();assert s.resets==1;
 }
}
class FortSiege {
 int _restoreStamp,resets; boolean _isInProgress=true;
 Object _siegeRestore=new Object(); List<Integer> _commanders=new ArrayList<>(List.of(1));
 void resetSiege(){resets++;} void announceToPlayer(Object m){}
 class Timer {
""" + stamp + "void run(){" + run + "}}}" + """
record SystemMessage(int id){} class SystemMessageId{static int THE_BARRACKS_FUNCTION_HAS_BEEN_RESTORED;}
""")

    def test_patch(self):
        """Без ключа обычная осада, с ключом карта и число казарм следуют за питанием."""
        plus = "\n".join(s[1:] for s in PATCH.read_text(encoding="utf-8").splitlines() if s.startswith("+"))
        for token in ('FortObjectives = False', 'getProperty("FortObjectives", "false")',
                      'if (FortSiegeManager.getInstance().useObjectives())', 'FortObjectives.start(this, this::openHeadquarters)',
                      '_objectives.close()', '_objectives.reset()', '_objectives.progress()', 'else if (_commanders.isEmpty())',
                      'if (_fort.getSiege().replacesGuard(spawnDat))', 'buffer.writeInt(_siege.controlRoomTaken())',
                      '4 - _csize2 + (_control ? 1 : 0)'):
            self.assertIn(token, plus)


STAND = """
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
public class Check {
 static int flags;
 static void play(boolean powerFirst,boolean occupied,boolean killed) {
  flags=0; Npc.all.clear(); ThreadPool.task=null;
  FortSiege siege=new FortSiege(); siege.owner=occupied?2:0;
  var game=FortObjectives.start(siege,()->flags++); siege.game=game;
  assert game!=null && game.replaces(siege.guards.get(0)) && !game.replaces(siege.guards.get(4));
  Player hero=new Player(1), foe=new Player(2);
  World.inside=hero;World.outside=foe;foe.z=160;
  if(occupied){
   Npc cap=Npc.all.get(4);
   assert cap.isAutoAttackable(foe) && !cap.isAutoAttackable(hero);
   assert FortObjectives.duty(siege,false,false)==FortObjectives.Duty.STRIKE;
   assert FortObjectives.duty(siege,true,true)==FortObjectives.Duty.POST;
   if(killed){
    cap.reduceCurrentHp(500,foe,true,false,null);
    assert siege.message.contains("Капитан") && FortObjectives.duty(siege,true,true)==FortObjectives.Duty.LEAVE;
   }
  }
  if(!powerFirst){siege.commanders.clear();game.progress();assert flags==0;
    assert siege.message.contains("питание") && FortObjectives.duty(siege,true,false)==FortObjectives.Duty.WAIT;}
  Npc machine=Npc.all.get(0), panel=Npc.all.get(3);
  for(Npc n:Npc.all.subList(1,3)){
   assert n.isAutoAttackable(hero) && !n.isAutoAttackable(foe);
   n.reduceCurrentHp(500,hero,true,false,null); assert n.hp==2 && !n.isAutoAttackable(hero);
   hero.job=PlayerClass.OTHER; n.onBypassFeedback(hero,"cut");
   panel.onBypassFeedback(hero,"unlock"); assert hero.cards==2;
   hero.job=PlayerClass.MAESTRO; n.onBypassFeedback(hero,"cut");
  }
  panel.onBypassFeedback(foe,"unlock");assert foe.cards==2;
  hero.job=PlayerClass.OTHER;
  hero.near=false;panel.onBypassFeedback(hero,"unlock");hero.near=true;assert hero.cards==2;
  panel.onBypassFeedback(hero,"unlock");panel.onBypassFeedback(hero,"unlock");
  assert hero.cards==1 && siege.doors.get(0).open && siege.doors.get(1).open && !siege.doors.get(2).open;
  machine.onBypassFeedback(hero,"code 123"); assert game.off();
  if(powerFirst){ assert flags==0; siege.commanders.clear(); game.progress(); }
  game.progress();assert flags==(killed?0:1);
  Runnable late=ThreadPool.task; assert late!=null;
  if(killed){late.run();assert !game.off() && siege.resets==1 && Npc.all.get(1).hp==100 && hero.moved && !foe.moved;}
  game.close(); late.run(); assert siege.resets==(killed?1:0);
  assert Npc.all.stream().noneMatch(Npc::isSpawned);
 }
 public static void main(String[] a){
  play(true,false,false);play(false,true,false);play(true,true,true);
  for(int i=0;i<=4;i++){
   FortSiege siege=new FortSiege();siege.small=true;siege.owner=2;siege.commanders.clear();
   for(int j=0;j<i;j++)siege.commanders.add(j);
   assert FortObjectives.duty(siege,true,true)==FortObjectives.Duty.NORMAL;
   flags=0;var game=FortObjectives.start(siege,()->flags++);siege.game=game;
   assert game.off() && FortObjectives.captain(siege)!=null;
   game.progress();assert flags==(i==0?1:0);
   if(i!=0){
    FortObjectives.captain(siege).doDie(new Player(2));siege.commanders.clear();game.progress();assert flags==0;
    assert FortObjectives.duty(siege,true,false)==FortObjectives.Duty.LEAVE;
   }
   game.close();assert FortObjectives.captain(siege)==null;
  }
 }
}
class FortSiege {
 boolean small;String message="";int owner,resets;FortObjectives game;
 List<Spawn> guards=List.of(new Spawn(35707),new Spawn(35708),new Spawn(35708),new Spawn(35709),new Spawn(35711));
 List<Door> doors=List.of(new Door("DoorName1"),new Door("DoorName2"),new Door("HQ"));
 List<Integer> commanders=new ArrayList<>(List.of(1));
 Fort getFort(){return new Fort(this);} FortSiege getSiegeGuardManager(){return this;}
 Map<Integer,List<Spawn>> getSiegeGuardSpawn(){return Map.of(102,guards);}
 List<Integer> getCommanders(){return commanders;} void announceToPlayer(SystemMessage s){message=s.s().toString();}
 boolean isInProgress(){return true;} boolean checkIsAttacker(int clan){return clan==1;}boolean checkIsDefender(int clan){return owner==clan;}
 void resetSiege(){resets++;game.reset();}
}
record Fort(FortSiege s){
 int getResidenceId(){return 102;} int getFortType(){return s.small?0:1;}
 List<Door> getDoors(){return s.doors;} Object getOwnerClan(){return s.owner==0?null:this;}
}
class Door {String name;boolean open;Door(String s){name=s;}String getDoorName(){return name;} void openMe(){open=true;}}
record Spawn(int getId){int getX(){return 0;}int getY(){return 0;}int getZ(){return 0;}int getHeading(){return 0;}}
class World{static Player inside,outside;static List<Player> getVisibleObjectsInRange(Npc n,Class<?> c,int r){return List.of(inside,outside);}}
class Creature {int z;int getZ(){return z;}Object getLocation(){return this;}Player asPlayer(){return (Player)this;}}
enum PlayerClass {WARSMITH,MAESTRO,OTHER}
class Player extends Creature {
 boolean moved;void teleToLocation(Object o,boolean b){moved=true;}boolean isTeleporting(){return false;}int clan,cards=2;boolean near=true; PlayerClass job;Player(int c){clan=c;}int getClan(){return clan;}PlayerClass getPlayerClass(){return job;}
 void sendPacket(Object o){}void sendMessage(String s){}
 boolean destroyItemByItemId(ItemProcessType t,int id,int count,Npc n,boolean msg){assert id==10014 && count==1;return cards-->0;}
}
class Npc extends Creature {
 static List<Npc> all=new ArrayList<>();double hp;boolean live;Npc(int id){all.add(this);}
 Npc getTemplate(){return this;} Npc getParameters(){return this;} int getInt(String key){return 10014;}String getString(String k){return k;}
 void setCurrentHp(double h){hp=h;}void setCurrentHpMp(double h,double m){hp=h;}int getMaxHp(){return 100;}int getMaxMp(){return 10;}
 void setHeading(int h){}void setInvul(boolean v){}void setImmobilized(boolean b){}void setRandomWalking(boolean b){}
 void spawnMe(int x,int y,int z){live=true;}boolean isSpawned(){return live;}void deleteMe(){live=false;}
 void broadcastInfo(){}boolean isDead(){return hp<=0;} boolean isAutoAttackable(Creature a){return false;}
 void reduceCurrentHp(double d,Creature a,boolean b,boolean dot,Skill k){hp-=d;if(hp<=0)doDie(a);}boolean doDie(Creature c){hp=0;return true;}double getCurrentHp(){return hp;}
 Npc getStatus(){return this;}void stopHpMpRegeneration(){}int getObjectId(){return 1;}
 void showChatWindow(Player p){}void onBypassFeedback(Player p,String c){}boolean canInteract(Player p){return p.near;}
}
class GeoEngine {static GeoEngine getInstance(){return new GeoEngine();}boolean canSeeTarget(Player p,Npc n){return true;}}
class Skill {}
enum ItemProcessType {FEE}
class NpcHtmlMessage {NpcHtmlMessage(int n){}void setHtml(String s){}}
class PhantomSpeech {static boolean en(){return false;}}
class Rnd {static int get(int a,int b){return 123;}}
class FortSiegeManager {static FortSiegeManager getInstance(){return new FortSiegeManager();}int getCountDownLength(){return 10;}}
enum SystemMessageId {THE_BARRACKS_HAVE_BEEN_SEIZED,THE_BARRACKS_FUNCTION_HAS_BEEN_RESTORED}
record SystemMessage(Object s){}
class ThreadPool {static Runnable task;static ScheduledFuture<?> schedule(Runnable r,long t){assert t==600000;task=r;return new Future();}}

class Future extends FutureTask<Object> implements ScheduledFuture<Object> {
 Future(){super(()->null);}public long getDelay(TimeUnit u){return 0;}public int compareTo(Delayed o){return 0;}
}
"""
