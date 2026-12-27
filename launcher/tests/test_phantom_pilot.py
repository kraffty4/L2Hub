"""ИИ за рулём. Старый тик, смерть, выход и обрыв не оставляют управление второму владельцу."""
import unittest
from tests.test_hunter_market_chat import ROOT
from tests.test_hunter_fishing import body, source, run_java


class Pilot(unittest.TestCase):
    def test_switch(self):
        pilot = body(source("Pilot", "ct26_highfive")).replace("System.currentTimeMillis()", "Check.now")
        for bad in ("setPlayer(", "setClient(", ".store(", "setExp(", ".addItem(", "Driver.prepare("):
            self.assertNotIn(bad, pilot)
        packets = "Say2 Appearing RequestNetPing GameGuardReply Logout RequestRestart RequestItemList RequestSkillList RequestSkillCoolTime RequestQuestList RequestShowMiniMap Move Attack Trade".split()
        # Берём именно развилки Player.doDie из двух последовательных патчей.
        def added(name, part):
            lines = (ROOT / "patches/ct26_highfive" / name).read_text(encoding="utf8").splitlines()
            line, = [s[1:].strip() for s in lines if s.startswith("+") and part in s]
            return line.replace("org.l2jmobius.gameserver.managers.phantom.", "")
        delivery = "0760-watch-delivery.patch"
        death = "\n".join([added(delivery, "final boolean insured ="), "dead=true;",
            added(delivery, "final boolean driven ="), added("0710-alts.patch", "if (!driven)"), "items--;",
            added("0710-alts.patch", "if (!driven &&"), "xp--;",
            added(delivery, "if (!insured &&"), "penalty++;", added(delivery, "PhantomPilot.passed(this)")])
        run_java(self, STUB.replace("// DEATH", death) + pilot + "".join("class "+k+" extends ClientPacket{}\n" for k in packets))


STUB = """
import java.util.concurrent.*;
class Check {
 static Player p=World.p; static long now=1;
 static boolean consume(ClientPacket packet,String s){return PhantomPilot.consume(p,packet,s);}
 static void swap(){assert consume(new Say2(),".pilot");}
 public static void main(String[] args){
  swap();assert !PhantomPilot.active(p);
  PhantomHuntersConfig.HUNTER_PILOT=true;
  p.flag=1;swap();assert !PhantomPilot.active(p);p.flag=0;
  p.karma=1;swap();assert !PhantomPilot.active(p);p.karma=0;
  p.cursed=true;swap();assert !PhantomPilot.active(p);p.cursed=false;
  swap();assert PhantomPilot.active(p);
  var old=ThreadPool.job;old.run();assert PhantomAltsDriver.calls==1;
  for(var x:List.of(new Move(),new Attack(),new Trade()))assert consume(x,"");
  assert p.failed==3;
  for(var x:List.of(new RequestItemList(),new RequestSkillList(),new RequestQuestList(),new RequestShowMiniMap()))assert !consume(x,"");
  assert !consume(new Say2(),"привет") && consume(new Say2(),".trade");
  swap();assert p.failed==4;swap();old.run();assert PhantomAltsDriver.calls==1;
  PhantomPilot.disconnected(p.c);assert !PhantomPilot.active(p);
  ThreadPool.job.run();assert PhantomAltsDriver.calls==1;
  swap();p.dead=true;ThreadPool.job.run();assert !PhantomPilot.active(p);
  p.dead=false;swap();assert !consume(new Logout(),"") && PhantomPilot.active(p);
  assert !consume(new RequestRestart(),"") && PhantomPilot.active(p);
  Creature mob=new Creature(); now+=29999;assert !PhantomPilot.insured(p,mob);
  now++;assert PhantomPilot.insured(p,mob);
  // Приглашение в пати от пешки рядом управление не снимает, открытый обмен — снимает.
  p.asked=true;assert PhantomPilot.insured(p,mob);int thought=PhantomAltsDriver.calls;ThreadPool.job.run();assert PhantomPilot.active(p) && PhantomAltsDriver.calls==thought+1;
  p.trade=mob;ThreadPool.job.run();assert !PhantomPilot.active(p);p.trade=null;
  swap();assert !PhantomPilot.active(p);p.asked=false;swap();assert PhantomPilot.active(p);now+=30000;
  assert !PhantomPilot.insured(p,p); p.pvp=true;assert !PhantomPilot.insured(p,mob);p.pvp=false;
  p.die(mob);assert !PhantomPilot.active(p) && p.xp==100 && p.items==2 && p.penalty==0;
  p.dead=false;swap();p.die(mob);assert p.xp<100 && p.items==1 && p.penalty==1;
  p.dead=false;swap();PhantomPilot.passed(p);assert !PhantomPilot.active(p);
  swap();PhantomHuntersConfig.HUNTER_PILOT=false;ThreadPool.job.run();assert !PhantomPilot.active(p);
 }
}
class PhantomHuntersConfig {static boolean HUNTER_PILOT;}
class ThreadPool{static Runnable job;static void schedule(Runnable r,int ms){job=r;}}
class ClientPacket{}
class World{static Player p=new Player();static Player getPlayer(int id){return p;}}
class GameClient{Player getPlayer(){return World.p;}boolean isDetached(){return false;}}
class PhantomAlts{static boolean unfit(Player p){return false;}static boolean isDriven(Player p){return false;}}
class PhantomWatch{static boolean hidden(Player p){return false;}}
class PhantomSpeech{static boolean en(){return false;}}
class PhantomAltsDriver{static int calls; static void think(Session s,long t){assert s.hero==World.p && s.drive.pilot; calls++;}static void halt(Player p){}}
record Location(int x,int y,int z,int h){}
enum Right{HUNT}
class Hero{Hero(Object...o){}}
class ActionFailed{static Object STATIC_PACKET=new Object();}
enum ZoneId{PVP}
class OlympiadManager{static OlympiadManager getInstance(){return new OlympiadManager();}boolean isRegistered(Player p){return false;}}
class Creature{boolean isMonster(){return true;}boolean isPlayable(){return false;}}
class Session{Session drive=this;boolean pilot,giveBack;int id;Player hero; Location anchor;long since;Session(Hero r,Player o,Set<Right> rights){}}
class Player extends Creature{
 int failed,flag,karma,xp=100,items=2,penalty; boolean cursed,pvp;
 boolean isMonster(){return false;}boolean isPlayable(){return true;}
 void sendPacket(Object o){assert o==ActionFailed.STATIC_PACKET;failed++;}
 int getPvpFlag(){return flag;}int getKarma(){return karma;}boolean isCursedWeaponEquipped(){return cursed;}
 boolean isInsideZone(ZoneId z){return pvp;}
 void die(Creature killer){
  boolean insidePvpZone=pvp,insideSiegeZone=false;
  // DEATH
 }
 Player _nevitSystem=this;
 boolean isLucky(){return false;}boolean isOnEvent(){return false;}
 boolean asked;Object trade;boolean isProcessingTransaction(){return asked;}Object getActiveTradeList(){return trade;}
 boolean isAdventBlessingActive(){return false;}
 static class PlayerConfig{static boolean PLAYER_DELEVEL=true;
 }
 GameClient c=new GameClient();boolean dead;
 GameClient getClient(){return c;}void sendMessage(String s){}
 boolean isOnline(){return true;}boolean isAlikeDead(){return dead;}boolean isDead(){return dead;}
 Player getPlayerClass(){return this;}
""" + "".join("boolean is"+k+"(){return false;}\n" for k in
              "Teleporting ProcessingRequest AutoPlaying InOfflineMode InStoreMode Fishing InDuel InSiege Mounted RegisteredOnEvent".split()) + "".join(
    "int get"+k+"(){return 0;}\n" for k in "X Y Z Heading ObjectId AccountName Level Name Id CurrentHp CurrentMp CurrentCp".split()) + "}\n"

