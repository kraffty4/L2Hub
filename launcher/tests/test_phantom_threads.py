# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Визуальные связи видит только вызвавший. Таймеры старого показа и скрытая пешка молчат."""
import unittest
from tests.test_hunter_fishing import body, source, run_java


class Threads(unittest.TestCase):
    def test_story(self):
        src = body(source("Threads", "ct26_highfive")).replace("final class PhantomThreads", "final class PhantomThreads extends Config")
        for forbidden in ("broadcastPacket(", "doCast(", ".setTarget(", ".addItem(", ".reduceAdena("):
            self.assertNotIn(forbidden, src)
        run_java(self, STUB + src)


STUB = """
import java.util.concurrent.*;
class Check {
 public static void main(String[] args){
  var v=new Player(0);var a=World.a;var b=World.b;
  PhantomThreads.show(v,"");assert v.packets.isEmpty();
  Config.HUNTER_THREADS=true;
  PhantomThreads.show(v,"p3");assert v.packets.isEmpty();
  PhantomThreads.show(v,"p1");
  assert v.packets.get(0).toString().contains("day 7");
  assert v.packets.get(1).toString().equals("1218");
  assert a.packets.isEmpty() && b.packets.isEmpty();
  PhantomThreads.show(v,"");ThreadPool.drain();assert v.packets.size()==2;
  PhantomRelations.enemy=true; PhantomThreads.show(v,"p1");
  assert v.packets.get(3).toString().equals("1230");
  b.secret=true; ThreadPool.drain();assert v.packets.size()==4;
  b.secret=false; PhantomThreads.show(v,"");ThreadPool.drain();
  assert v.packets.size()==7 && v.packets.get(6) instanceof MagicSkillLaunched;
  PhantomRelations.enemy=false; PhantomBiography.old=true;
  PhantomThreads.show(v,"p1"); ThreadPool.drain();
  assert v.packets.get(7).toString().contains("used to be friends");
  PhantomBiography.hide=true;PhantomThreads.show(v,"p1");ThreadPool.drain();assert v.packets.size()==10;
 }
}
class Config{static boolean HUNTER_THREADS;static int HUNTER_THREADS_DELAY=2400,HUNTER_THREADS_RADIUS=1200,HUNTER_THREADS_COUNT=6;}
class ThreadPool{static Queue<Runnable> q=new ArrayDeque<>();static void schedule(Runnable r,int t){q.add(r);}static void execute(Runnable r){r.run();}static void drain(){while(!q.isEmpty())q.remove().run();}}
class World{static Player a=new Player(1),b=new Player(2),secret=new Player(3);static List<Player> getVisibleObjectsInRange(Player p,Class<?> c,int r){return List.of(a,b,secret);}}
class Player{
 final int id;boolean secret;List<Object> packets=new ArrayList<>();
 Player(int id){this.id=id;secret=id==3;}
 Player getClient(){return this;}boolean isDetached(){return false;} boolean isOnline(){return true;}boolean isSpawned(){return true;}
 boolean isDead(){return false;}boolean isInvisible(){return false;}boolean isTeleporting(){return false;}
 boolean isInParty(){return false;}int getInstanceId(){return 0;}int getClanId(){return 0;}int getObjectId(){return id;}
 String getName(){return "p"+id;}Object getParty(){return null;}double calculateDistance3D(Player p){return p.id;}
 void sendMessage(String s){}void sendPacket(Object o){packets.add(o);}
}
class PhantomSpeech{static boolean en(){return true;}}
class PhantomWatch{static boolean hidden(Player p){return false;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return p.secret;}}
class PhantomHunterManager{static PhantomHunterManager getInstance(){return new PhantomHunterManager();}boolean isHunter(Player p){return true;}}
class PhantomBiographyModel{enum Kind{HELP,PEACE,RAID_WITH,FRIEND,MET,MEETING}record Row(int who,long at,int day,Kind kind){}}
class PhantomBiography{static boolean old,hide;static boolean hidden(String n){return hide&&n.equals("p2");}static List<PhantomBiographyModel.Row> story(Player p){return List.of(new PhantomBiographyModel.Row(2,123L,7,old?PhantomBiographyModel.Kind.FRIEND:PhantomBiographyModel.Kind.HELP));}}
class PhantomRelations{static boolean enemy;static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return enemy&&a.id==1&&b.id==2;}boolean isFriend(Player a,Player b){return false;}}
record ExShowScreenMessage(String s,int ms){}
record MagicSkillUse(Player a,Player b,int id,int lvl,int t,int r){public String toString(){return ""+id;}}
record MagicSkillLaunched(Player a,int id,int lvl,Player b){}
"""

