"""Настоящий поиск PhantomPath и переходы менеджера. Карта, время и мир подставные."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import modes


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"


def stand():
    path = (JAVA / "PhantomPath.java").read_text(encoding="utf8")
    manager = (JAVA / "PhantomHunterManager.java").read_text(encoding="utf8")
    blocks = []
    for signature in ("private static boolean startWalk(", "private static void followRoute(",
                      "private static void failWalk(", "private static void pauseWalk(", "private static void retryWalk(",
                      "private static void walkStep(", "private static final class Route",
                      "private static boolean runRoute(", "private static List<Location> findRoute(",
                      "private void leash(", "private static Monster spotMonster("):
        begin = manager.index("\t" + signature)
        blocks.append(manager[begin:manager.index("\n\t}", begin) + 3])
    return (WORLD.replace("/* методы */", "\n".join(blocks))
            + path[path.index("public final class PhantomPath"):].replace("public final class", "final class", 1))


class HunterPathStatesTest(unittest.TestCase):
    def test_switch(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
                profile = {"id": cid, "type": "mobius"}
                row, = [r for r in modes.switches(profile) if r["id"] == "pathstates"]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])
                self.assertFalse(row["bulk"])
                self.assertEqual(row["keys"], ["HunterPathStates"])
                self.assertEqual(row["file"], "PhantomHunters.ini")
                places = [(p["id"], sub.get("title"), sub.get("file", p.get("file"))) for p in modes.pages(profile)
                          for sub in p["subs"] if row["id"] in sub.get("ids", [])]
                self.assertEqual(places, [("farming", "Маршруты", row["file"])])
                with patch.object(modes, "_save") as save:
                    for value in (True, False):
                        modes.set_switch(profile, row["id"], value)
                        save.assert_called_once_with(profile, [{"part": "game", "file": "PhantomHunters.ini",
                                                               "key": "HunterPathStates", "value": str(value)}])
                        save.reset_mock()

    def test_path_states(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Check.java"
            file.write_bytes(stand().encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", file], timeout=60, capture_output=True)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


WORLD = """
import java.util.*;
import java.util.logging.Logger;

class Check {
    static final Logger LOGGER = Logger.getLogger("test");
    static final int WALK_RANGE=6000, ROUTE_REPLANS=3, ROUTE_REACH=150, WALK_PROGRESS_MIN=300;
    static final int[] WALK_TURNS={0,40,-40};
    static final int WALK_PROGRESS_CHECK=30000, IDLE_ROAM=45000, ROAMS_BEFORE_SWITCH=3;
    static int changes, probes;
    static final int MOVE_STEP=1500;
    static final Map<Integer,Route> ROUTES=new HashMap<>();
    static boolean waitForGate(Hunter gate,Player p){return false;}
    static void goToSpot(Hunter h,Player p,HuntSpot s){changes++;}
    static HuntSpot nearestSpot(Player p,HuntSpot s){return null;}
    static void walkTo(Hunter h,Player p,HuntSpot s){}
    static boolean runRoute(Player p,Location l){probes++;return true;}
    static void runTo(Player p,Location t,int... angle){}
    static void stop(Player p){}
    static void clearGatekeeper(Hunter h){}
    static int walkTime(int distance){return 90000;}
    /* методы */

    public static void main(String[] args) {
        var m = new Check();
        var h = new Hunter();
        var p = new Player();
        HuntSpot s = h.spot;
        GeoEngine.wall = true;
        assert PhantomPath.plan(0,0,0,2000,0,0,0,0).state()==PhantomPath.State.NO_PATH;
        assert PhantomPath.find(0,0,0,2000,0,0,0,0)==null;
        assert !startWalk(h,p,s);
        GeoEngine.wall = false;
        // Дверь между рядами крупной сетки. На охоте сохраняется прежний шаг.
        GeoEngine.door = true;
        assert PhantomPath.find(0,0,0,2000,0,0,0,0,2400)==null;
        var throughDoor = PhantomPath.findTown(0,0,0,2000,0,0,0,false);
        assert throughDoor!=null && throughDoor.size()>1;
        // К гейткиперу — та же мелкая сетка, а времени — по длине дороги.
        var gate = new Hunter();
        assert findRoute(p,new Location(2000,0,0),null)==null && gate.gatekeeperUntil==0;
        assert findRoute(p,new Location(2000,0,0),gate)!=null && gate.gatekeeperUntil>=System.currentTimeMillis()+80000;
        GeoEngine.door = false;
        assert PhantomPath.search(0,0,0,2000,0,0,0,0,1).state()==PhantomPath.State.TEMPORARY;
        assert PhantomPath.find(0,0,0,2000,0,0,0,0,1)==null;
        assert startWalk(h,p,s) && !h.walkRoute.isEmpty();
        walkStep(h,p,s,2000);
        assert h.walkReplans==1 && h.walkRetryAt==0; // прежняя немедленная попытка

        PhantomHuntersConfig.HUNTER_PATH_STATES = true;
        // Синтетическое окно больше обычного перегона, чтобы достичь настоящего потолка A*.
        HuntSpot far=new HuntSpot();
        far.entry=new Location(19200,19200,0);
        GeoEngine.wallX=18000;
        assert PhantomPath.plan(0,0,0,19200,19200,0,far.radius,0).state()==PhantomPath.State.TEMPORARY;
        assert !startWalk(h,p,far) && h.walkRetryAt==0 && h.walkBackUntil==0;
        GeoEngine.wallX=Integer.MAX_VALUE;
        assert startWalk(h,p,far);
        pauseWalk(h,100);
        GeoEngine.wallX=18000;
        retryWalk(h,p,far,4100);
        assert h.walkReplans==1 && h.walkRetryAt==0 && h.walkRoute==null && h.walkBackUntil==1;
        GeoEngine.wallX=Integer.MAX_VALUE;

        assert startWalk(h,p,s);
        walkStep(h,p,s,2000);
        long wake = h.walkRetryAt;
        assert wake!=0 && h.walkReplans==0;
        retryWalk(h,p,s,wake-1);
        assert h.walkReplans==0;
        p.rooted=true;
        retryWalk(h,p,s,wake);
        assert h.walkReplans==0;
        p.rooted=false;
        GeoEngine.wall = true;
        retryWalk(h,p,s,wake);
        assert h.walkReplans==1 && h.walkRetryAt==wake+8000;
        retryWalk(h,p,s,wake+8000);
        assert h.walkReplans==2 && h.walkRetryAt==wake+24000;
        retryWalk(h,p,s,wake+24000);
        assert h.walkReplans==3 && h.walkRetryAt==0 && h.walkBackUntil==1;
        m.leash(h,p,wake+25000);
        assert p.teleports==1 && h.walkBackUntil==0 && h.emptySpot==null;

        GeoEngine.wall=false;
        assert startWalk(h,p,s);
        pauseWalk(h,100);
        assert h.walkRetryAt==4100;
        GeoEngine.wall=true;
        retryWalk(h,p,s,4100);
        GeoEngine.wall=false;
        retryWalk(h,p,s,12100);
        assert h.walkRetryAt==0 && h.walkReplans==2 && !h.walkRoute.isEmpty();
        assert p.teleports==1;

        var refused=new Route(s.entry,null);
        assert !refused.expired(refused.createdAt+59999);
        assert refused.expired(refused.createdAt+60000);
        var stuck=new Route(s.entry,List.of(s.entry));
        assert !stuck.expired(stuck.createdAt+179999) && stuck.expired(stuck.createdAt+180000);
        stuck.replans=ROUTE_REPLANS;
        stuck.lastDistance=2000;
        ROUTES.put(p.getObjectId(),stuck);
        assert !runRoute(p,s.entry,null);
        var failed=ROUTES.get(p.getObjectId());
        assert failed!=stuck && failed.points==null;
        assert failed.expired(failed.createdAt+15000); // первая проверка уже после срока
        assert !failed.expired(failed.createdAt+14999);
        assert !runRoute(p,s.entry,null) && ROUTES.get(p.getObjectId())==failed;

        // Уже внутри спота: живой моб, труп, рейдовый босс и моб за границей.
        p.x=2000;
        h.walkBackUntil=0;
        h.roams=3;
        Monster mob=new Monster(2020);
        Monster corpse=new Monster(2000); corpse.dead=true;
        Monster raid=new Monster(2001); raid.raid=true;
        Monster outside=new Monster(4000);
        World.mobs=List.of(corpse,raid,outside,mob);
        m.leash(h,p,50000);
        assert probes==1 && changes==0 && h.emptySpot==null;
        m.leash(h,p,100000);
        assert probes==1 && changes==1 && h.emptySpot==null;
        World.mobs=List.of(corpse,raid,outside);
        h.roams=3;
        m.leash(h,p,150000);
        assert changes==2 && h.emptySpot==s && h.emptySince==150000;
        assert !PhantomPath.State.EMPTY.expired(h.emptySince,239999);
        assert PhantomPath.State.EMPTY.expired(h.emptySince,240000);
    }
}
class PhantomHuntersConfig {static boolean HUNTER_PATH_STATES;}
class PhantomRoutes { // своя проверка — test_route_memory.py
    static List<Location> instead(int... way){return null;}
    static void follow(Player p,List<Location> way){}
    static void stuck(Player p){}
}
class Hunter {
    HuntSpot spot=new HuntSpot(),emptySpot;
    List<Location> walkRoute;
    long walkProgressAt, walkRetryAt, walkBackUntil, lastActive, emptySince;
    double walkProgressDistance, walkLastDistance;
    long gatekeeperUntil;
    int walkFails, walkTurn, walkReplans, walkRouteIndex, roams;
}
record Location(int getX,int getY,int getZ){}
class HuntSpot {
    Location entry=new Location(2000,0,0);
    int radius=500,min=60,max=62;
    String name="area";
}
class WorldObject {
    int x;
    int getX(){return x;} int getY(){return 0;} int getZ(){return 0;}
    Location getLocation(){return new Location(x,0,0);}
    double calculateDistance2D(Location p){return Math.abs(x-p.getX());}
    double calculateDistance2D(WorldObject p){return Math.abs(x-p.x);}
}
class Player extends WorldObject {
    boolean rooted; int teleports;
    int getObjectId(){return 1;}
    int getInstanceId(){return 0;}
    boolean isMovementDisabled(){return rooted;}
    boolean isAttackingNow(){return false;}
    boolean isCastingNow(){return false;}
    boolean isInCombat(){return false;}
    boolean isMoving(){return false;}
    String getName(){return "";}
    WorldObject getTarget(){return null;}
    void setTarget(WorldObject obj){}
    Player getAI(){return this;}
    void setIntentionMoveTo(Location l){}
    void setRunning(){}
    void teleToLocation(Location l,boolean b){teleports++;}
}
class Monster extends WorldObject {
    boolean dead,raid;
    Monster(int x){this.x=x;}
    boolean isRaid(){return raid;}
    boolean isAlikeDead(){return dead;}
    int getLevel(){return 61;}
}
class World {
    static List<Monster> mobs;
    static List<Monster> getVisibleObjectsInRange(Player p,Class<?> c,int d){return mobs;}
}
class Rnd {static int get(int a,int b){return a;} static double nextDouble(){return 0.5;}}
class GeoEngine {
    static boolean wall,door;
    static int wallX=Integer.MAX_VALUE;
    static GeoEngine getInstance(){return new GeoEngine();}
    boolean hasGeo(int x,int y){return true;}
    int getHeight(int x,int y,int z){return 0;}
}
class PhantomCompat {
    static boolean canMoveToTarget(GeoEngine g,int... points){
        if(GeoEngine.door && points[0]<1000 && points[3]>=1000)return points[1]==48 && points[4]==48;
        return !GeoEngine.wall && points[3]<GeoEngine.wallX;
    }
}
"""
