# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Выбор одиночки и отход по геодате. Никаких подключений к игровому миру."""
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


class HardSpotsTest(unittest.TestCase):
    def test_switch(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
                profile = {"id": cid, "type": "mobius"}
                row, = [r for r in modes.switches(profile) if r["id"] == "hardspots"]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])
                self.assertFalse(row["bulk"])
                self.assertEqual(row["keys"], ["HunterHardSpots"])
                places = [(p["id"], sub["title"]) for p in modes.pages(profile)
                          for sub in p["subs"] if row["id"] in sub.get("ids", [])]
                self.assertEqual(places, [("hunters", "Охота")])
                with patch.object(modes, "_save") as save:
                    modes.set_switch(profile, row["id"], True)
                    save.assert_called_once_with(profile, [{"part": "game", "file": "PhantomHunters.ini",
                                                           "key": "HunterHardSpots", "value": "True"}])

    def test_spots_and_escape(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((j / "bin" / exe for j in jdks if (j / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")

        policy = (JAVA / "PhantomHardSpots.java").read_text(encoding="utf8")
        manager = (JAVA / "PhantomHunterManager.java").read_text(encoding="utf8")
        start = manager.index("\tprivate HuntSpot nearestFreeSpot(")
        nearest = manager[start:manager.index("\n\t}", start) + 3]
        # Кусок think() про отход, вместе с порядком проверок.
        start = manager.index("\t\t\tif (PhantomHuntersConfig.HUNTER_HARD_SPOTS && (hunter.enemyId == 0)")
        retreat = manager[start:manager.index("\n\t\t\t}", start) + 5]
        source = WORLD.replace("/* выбор */", nearest).replace("/* отход */", retreat) + policy[policy.index("final class PhantomHardSpots"):]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_bytes(source.encode())
            run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
        self.assertEqual(run.returncode, 0, (run.stdout + run.stderr).decode("utf8", "replace"))


WORLD = """
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;

class Check {
    static final int SPAWN_LEVEL_UP=3, HOME_LEVEL=15, WALK_TRAVEL=12000, NEAREST_CHOICE=3;
    int shy(Player p){return 0;}
    final Map<String,Hunter> _hunters=Map.of();
    static long roadCost(Hunter h,Player p,HuntSpot s,long now){return 0;}
    int crowd(HuntSpot s,Player p){return 0;}
    java.util.function.ToIntFunction<HuntSpot> crowds(Player p){return s->0;}
    boolean outgrown(HuntSpot s,int level,int shy,PhantomTemplate t){return level > s.max + 3;}
    /* выбор */

    static final java.util.logging.Logger LOGGER = java.util.logging.Logger.getLogger("test");
    static void stop(Player p) {p.auto = false;}
    /** Тик охотника: отступает, иначе автобой снова включён. */
    void think(Hunter hunter, Player player, long now) {
        /* отход */
        player.auto = true;
    }

    /** Отход не обрывается на полпути включённым автобоем. */
    static void retreat(Check manager) {
        final Player p = new Player();
        final Hunter hunter = new Hunter();
        World.visible = List.of(new Monster(p), new Monster(p));
        long now = 1000000;
        manager.think(hunter, p, now);
        assert !p.auto && p.moving && (p.moves == 1);
        assert PhantomClassCards.tickedAt == now : "при начале отхода потерял стойку";
        manager.think(hunter, p, now + 2000);
        assert PhantomClassCards.tickedAt == now + 2000 : "в пути забыл про охоту";
        assert !p.auto : "развернулся с полпути";
        p.moving = false;
        manager.think(hunter, p, now + 4000);
        assert p.auto && (p.moves == 1) : "дошёл — бой";
        p.moving = true;
        manager.think(hunter, p, now + 4500);
        assert p.auto : "бежит уже к цели, а не от пачки";
        manager.think(hunter, p, now + 8000);
        assert !p.auto && (p.moves == 2);
        manager.think(hunter, p, now + 14000);
        assert p.auto : "застрял в пути — хватит ждать";
        p.auto = false;
        manager.think(hunter, p, now + 17000);
        assert p.auto && (p.moves == 2) : "не больше двух отходов";
    }

    public static void main(String[] args) {
        Check manager = new Check();
        Player p = new Player(), other = new Player();
        Monster a = new Monster(p), b = new Monster(p);
        HuntSpot pack = new HuntSpot(100, true), safe = new HuntSpot(200, false);
        HuntSpotData.spots = List.of(pack, safe);
        assert manager.nearestFreeSpot(p) == pack;
        PhantomHuntersConfig.HUNTER_HARD_SPOTS = true;
        assert manager.nearestFreeSpot(p) == safe;
        p.party = true;
        assert manager.nearestFreeSpot(p) == pack;
        p.party = false;
        p.level = 66;
        assert manager.nearestFreeSpot(p) == pack;
        p.level = 62;
        long now = System.currentTimeMillis();
        PhantomHardSpots.killed(p, safe, a, now);
        assert manager.nearestFreeSpot(p) == null;
        assert PhantomHardSpots.avoid(other, safe, now + 299999);
        assert !PhantomHardSpots.avoid(other, safe, now + 300000);
        assert !PhantomHardSpots.avoid(other, new HuntSpot(200, false), now);
        PhantomHuntersConfig.HUNTER_HARD_SPOTS = false;
        assert !PhantomHardSpots.avoid(p, safe, now);
        PhantomHuntersConfig.HUNTER_HARD_SPOTS = true;
        HuntSpot far = new HuntSpot(3000, false);
        PhantomHardSpots.killed(p, far, a, now);
        assert !PhantomHardSpots.avoid(p, far, now);
        far.entry = new Location(10,0,1200);
        PhantomHardSpots.killed(p, far, a, now);
        assert !PhantomHardSpots.avoid(p, far, now);

        World.visible = List.of(a,b);
        b.target = other;
        assert PhantomHardSpots.escape(p) == null;
        b.target = p;
        b.dead = true;
        assert PhantomHardSpots.escape(p) == null;
        b.dead = false;
        assert PhantomHardSpots.escape(p).x() < 0;
        p.party = true;
        assert PhantomHardSpots.escape(p) == null;
        p.party = false;
        p.level = 65;
        assert PhantomHardSpots.escape(p) == null;
        a.champion = true;
        assert PhantomHardSpots.escape(p).x() < 0;
        GeoEngine.height = 500;
        assert PhantomHardSpots.escape(p) == null;
        GeoEngine.height = 0;
        PhantomCompat.blocked = true;
        assert PhantomHardSpots.escape(p) == null;
        assert PhantomHardSpots.tooMany(68, 5, 61, false);
        assert !PhantomHardSpots.tooMany(60, 1, 65, true);
        PhantomCompat.blocked = false;
        retreat(manager);
    }
}
class Hunter { HuntSpot badSpot; long badUntil;
    int enemyId;
    long lastActive;
    HuntSpot spot = new HuntSpot(100, false), gatekeeperSpot;
    final PhantomHardSpots.Retreat retreat = new PhantomHardSpots.Retreat();
}
record Location(int x,int y,int z){int getZ(){return z;}}
class HuntSpot {
    int level=62, max=63, radius=1000;
    String region="Aden";
    boolean isStarter(){return false;}
    Location entry;
    boolean group;
    HuntSpot(int x,boolean group){entry=new Location(x,0,0); this.group=group;}
    boolean suits(String role){return group && role.equals("party");}
}
class HuntSpotData {
    static List<HuntSpot> spots;
    static HuntSpotData getInstance(){return new HuntSpotData();}
    List<HuntSpot> getSpots(){return spots;}
}
class PhantomData {
    static PhantomData getInstance(){return new PhantomData();}
    PhantomTemplate getTemplate(String s){return null;}
}
class PhantomTemplate {}
class Rnd {static int get(int n){return 0;}}
class PhantomHuntersConfig {static boolean HUNTER_HARD_SPOTS, HUNTER_SPOT_LOAD; static int HUNTERS_PER_SPOT=2;}
class PhantomClassCards {
    static long tickedAt;
    static void hunts(Player player, long now) { tickedAt = now; }
}
class Player {
    int level=62;
    boolean party, auto = true, moving;
    int moves;
    boolean isInCombat(){return true;}
    boolean isMoving(){return moving;}
    void setRunning(){}
    Player getAI(){return this;}
    void setIntentionMoveTo(Location l){moving = true; moves++;}
    String getName(){return "";}
    boolean isInParty(){return party;}
    boolean isInDuel(){return false;}
    boolean isOnEvent(){return false;}
    boolean isInOlympiadMode(){return false;}
    boolean isSitting(){return false;}
    boolean isCastingNow(){return false;}
    boolean isPlayable(){return true;}
    Player getTarget(){return null;}
    int getInstanceId(){return 0;}
    int getLevel(){return level;}
    int getX(){return 0;} int getY(){return 0;} int getZ(){return 0;}
    double calculateDistance2D(Location l){return Math.hypot(l.x(),l.y());}
    double calculateDistance2D(Monster m){return Math.hypot(m.getX(),m.getY());}
}
enum Intention {ATTACK}
class Monster {
    Player target;
    boolean champion, dead;
    Monster(Player target){this.target=target;}
    int getX(){return 100;} int getY(){return 0;} int getLevel(){return 62;}
    boolean isAlikeDead(){return dead;}
    boolean isChampion(){return champion;}
    boolean isRaid(){return false;}
    boolean isInCombat(){return false;}
    Monster getAI(){return this;}
    Intention getIntention(){return Intention.ATTACK;}
}
class PhantomHunterOutfit {static Player victimOf(Monster m){return m.target;}}
class PhantomPacks {static boolean avoid(Player p,HuntSpot s){return false;}}
class World {
    static List<Monster> visible;
    static List<Monster> getVisibleObjectsInRange(Player p,Class<?> c,int range){return visible;}
}
class GeoEngine {
    static int height;
    static GeoEngine getInstance(){return new GeoEngine();}
    int getHeight(int x,int y,int z){return height;}
}
class PhantomCompat {
    static boolean blocked;
    static boolean canMoveToTarget(GeoEngine geo,int... coords){return !blocked;}
}
"""
