# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Зритель H5. Код камеры, выборка мира, параметры сохранения и публичный план с подставным окружением."""
import unittest
from tests.test_hunter_market_chat import ROOT, method, source, run_java
from tests.test_hunter_fishing import body

PATCH = ROOT / "patches/ct26_highfive"
CONFIG = ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini"


class Watch(unittest.TestCase):
    def test_defaults(self):
        self.assertIn("HunterWatch = False", CONFIG.read_text(encoding="utf8"))
        self.assertIn("HunterWatchGmOnly = True", CONFIG.read_text(encoding="utf8"))

    def test_observation(self):
        patch = (PATCH / "0760-watch-delivery.patch").read_text(encoding="utf8")
        alts = (PATCH / "0710-alts.patch").read_text(encoding="utf8")
        # Воспроизводим обход регионов World и запись четырёх столбцов storeCharBase.
        visit = patch[patch.index(" \tpublic static <T extends WorldObject> void forEachVisibleObject"):].split("--- a/")[0]
        visit = "\n".join(s[1:] for s in visit.splitlines() if s.startswith((" ", "+")))
        store = "\n".join(s[1:] for text, key in [(patch, "final Location altOrigin"), (alts, "ps.setInt(")]
                          for s in text.splitlines() if s.startswith("+") and key in s and "altOrigin" in s)
        src = STUB.replace("// VISIT", visit).replace("// STORE", store)
        src = src.replace("org.l2jmobius.gameserver.managers.phantom.", "")
        src = src.replace("// PLAN", method("HunterManager", "String watchPlan("))
        src = src.replace("// AWAKE", method("HunterManager", "static boolean awake("))
        src = src.replace("// LIVE", method("FarLife", "private boolean live("))
        for name in "Say2 Logout RequestRestart ObserverReturn RequestBypassToServer Appearing RequestNetPing GameGuardReply".split():
            src += "class " + name + " extends ClientPacket{}\n"
        for name in "ObservationMode MoveToPawn GMViewItemList GMViewSkillInfo GMViewCharacterInfo GmViewQuestInfo".split():
            src += "class " + name + "{" + name + "(Object... o){}}\n"
        run_java(self, src + body(source("Watch", "ct26_highfive")))


STUB = """
import java.util.concurrent.*;
import java.util.function.*;
class Check {
 static Player v=new Player("Viewer",1), pawn=new Player("A",2), secret=new Player("Hidden",3);
 static void watch(String name){assert PhantomWatch.consume(v,new Say2(),".watch "+name);}
 public static void main(String[] args){
  assert !PhantomWatch.consume(v,new Say2(),".threads");
  watch("A");assert v.messages==1 && !v.observer;
  PhantomHuntersConfig.HUNTER_WATCH=true;watch("A");assert v.messages==2 && !v.observer;
  v.gm=true;OlympiadManager.queued=true;watch("A");assert !v.observer;
  OlympiadManager.queued=false;watch("Hidden");assert !v.observer;
  watch("A");assert v.observer && PhantomWatch.hidden(v);
  assert v.x==200 && v.stores==1;v.store(true);assert v.saved.equals(List.of(10,100,11,12)):v.saved;
  assert PhantomWatch.participants(List.of(v,pawn)).equals(List.of(pawn));
  assert PhantomHunterManager.awake(0);
  assert PhantomFarLife.filming.getAsBoolean() && PhantomFarLife.full(pawn) && !PhantomFarLife.full(secret);
  var targets=new ArrayList<Player>();
  World.forEachVisibleObject(pawn,Player.class,targets::add);assert targets.isEmpty();
  World.forEachReceiver(pawn,Player.class,p->p.sendPacket("move"));
  World.forEachReceiver(pawn,Player.class,p->p.sendPacket("attack"));
  assert v.packets.equals(List.of("move","attack")) : v.packets;
  assert PhantomWatch.consume(v,new ClientPacket(),null) && v.failed==1;
  pawn.target=secret;ThreadPool.job.run();
  assert v.html.contains("кто-то") && !v.html.contains("Hidden") && v.html.contains("HUNT"):v.html;
  var manager=PhantomHunterManager.getInstance();manager.plan="читаю <чат>";
  manager.h.recruiterId=3;assert manager.watchPlan(pawn).equals("HUNT");
  manager.h.recruiterId=0;assert manager.watchPlan(pawn).equals(manager.plan);
  watch("");assert !v.observer && v.failed==2 && v.x==100;
  assert !PhantomFarLife.full(pawn) && !PhantomHunterManager.awake(0);
  watch("A");assert PhantomWatch.hidden(v);PhantomWatch.disconnected(v.client);
  ThreadPool.job.run();assert !PhantomWatch.hidden(v) && !PhantomFarLife.filming.getAsBoolean();
 }
}
class WorldRegion {
 WorldRegion[] getSurroundingRegions(){return new WorldRegion[]{this};}
 Collection<WorldObject> getVisibleObjects(){return List.of(Check.pawn,Check.v);}
}
class World{
 static Player getPlayer(int id){return id==1?Check.v:id==2?Check.pawn:Check.secret;}
 static WorldRegion getRegion(WorldObject p){return new WorldRegion();}
 // VISIT
 c.accept(clazz.cast(wo));}}}
}
class WorldObject{int getInstanceId(){return 0;}String getName(){return "";}boolean isInvisible(){return false;}}
class GameClient{Player getPlayer(){return Check.v;}boolean isDetached(){return false;}}
record Location(int getX,int getY,int getZ,int getHeading){
 Location(Player p){this(p.getX(),p.getY(),p.getZ(),p.getHeading());}
}
class ClientPacket{}
class ActionFailed{static Object STATIC_PACKET=new Object();}
record NpcHtmlMessage(String html){}
class Player extends WorldObject{
 String name,html;int id,x,stores,messages,failed;boolean gm,observer;GameClient client=new GameClient();
 List<Object> packets=new ArrayList<>();List<Integer> saved=new ArrayList<>();WorldObject target;
 Player(String n,int i){name=n;id=i;x=i*100;}
 String getName(){return name;}int getObjectId(){return id;}GameClient getClient(){return client;}
 void sendMessage(String m){messages++;}void sendPacket(Object o){packets.add(o);if(o==ActionFailed.STATIC_PACKET)failed++;if(o instanceof NpcHtmlMessage msg)html=msg.html();}
 void setInt(int i,int n){assert i==12+saved.size();saved.add(n);}
 void store(boolean b){stores++;Player ps=this;saved.clear();int lastX=0,lastY=0,lastZ=0;boolean returnToOrigin=false;
 // STORE
 }
 void enterObserverMode(Location l){observer=true;x=l.getX();}void leaveObserverMode(){observer=false;x=100;}
 boolean inObserverMode(){return observer;}boolean isGM(){return gm;}
 boolean isInsideZone(ZoneId z){return z==ZoneId.PEACE;}boolean hasSummon(){return false;}boolean hasPet(){return false;}
 boolean isOnline(){return true;}boolean isInvul(){return observer;}boolean isInvisible(){return observer;}
 boolean isSpawned(){return true;}void stopMove(Object o){}Location getLocation(){return new Location(this);}
 int getX(){return x;}int getY(){return x/10+1;}int getZ(){return x/10+2;}int getHeading(){return x/10;}
 int calculateDistance3D(Player p){return Math.abs(p.x-x);}int calculateDistance2D(Player p){return calculateDistance3D(p);}
 void setXYZ(int a,int b,int c){x=a;}void teleToLocation(Location l,boolean b){x=l.getX();}
 Player getAI(){return this;}String getIntention(){return "ATTACK";}WorldObject getTarget(){return target;}
""" + "".join("boolean is"+k+"(){return false;}\n" for k in
    "InOfflineMode AlikeDead InCombat CastingNow Teleporting InStoreMode InParty InDuel OnEvent RegisteredOnEvent InSiege InOlympiadMode ProcessingRequest ProcessingTransaction Jailed Fishing Mounted InVehicle Paralyzed Sitting AutoPlaying Dead Moving".split()) + "".join(
    "int get"+k+"(){return 1;}\n" for k in "Level CurrentHp CurrentMp MaxHp MaxMp".split()) + """
}
enum ZoneId{PEACE,SIEGE}
class OlympiadManager{static boolean queued;static OlympiadManager getInstance(){return new OlympiadManager();}boolean isRegistered(Player p){return queued;}}
class PhantomHuntersConfig{static boolean HUNTER_THREADS,HUNTER_WATCH,HUNTER_WATCH_GM=true;}
class ThreadPool{static Runnable job;static void schedule(Runnable r,int n){job=r;}}
class PhantomAlts{static boolean isDriven(Player p){return false;}static Location origin(Player p){return null;}}
class PhantomPilot{static boolean active(Player p){return false;}}
class PhantomSpeech{static boolean en(){return false;}}
class PhantomThreads{static void show(Player p,String s){}}
class PhantomRaid{static PhantomRaid getInstance(){return new PhantomRaid();}Object raidOf(Player p){return null;}}
class PhantomRelations{static PhantomRelations getInstance(){return new PhantomRelations();}boolean isEnemy(Player a,Player b){return false;}}
class PhantomRealQuests { static String note(Player p) { return ""; } }
class PhantomBiography{static boolean hidden(String s){return s.equals("Hidden");}static boolean hiddenText(String s){return s.contains("Hidden");}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isSecret(Player p){return p==Check.secret;}}
class PhantomFarLife{
 static Predicate<Player> camera=p->false;static BooleanSupplier filming=()->false;
 List<Player> _live=List.of();static boolean full(Player p){return new PhantomFarLife().live(p,1000);}
 // LIVE
}
enum Phase{HUNT}
class HunterView{Player player=Check.pawn;int professionDue;Phase phase=Phase.HUNT;}
class Choice{Phase decision;}
class Hunter{Choice lastChoice;int recruiterId;Object template;Hunter spot;String name;Phase phase=Phase.HUNT;}
class Mood{String getWord(){return "";}String getKey(){return "";}}
class PhantomHunterManager{
 static IntSupplier cameras=()->0;static PhantomHunterManager instance=new PhantomHunterManager();
 static PhantomHunterManager getInstance(){return instance;}
 Hunter h=new Hunter();Map<String,Hunter> _hunters=Map.of("a",h);String plan="просьба от Hidden";
 String stateForBrain(Object t){return plan;}Mood mood(Player p){return null;}
 List<HunterView> views(){return List.of(new HunterView());}
 HunterView watched(Player p){return p==Check.pawn?new HunterView():null;}
 boolean isHunter(Player p){return watched(p)!=null;}
 // PLAN
 // AWAKE
}
"""
