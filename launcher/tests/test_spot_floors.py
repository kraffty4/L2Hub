# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Этажи на контрольных парах, общая бронь для двух друзей и горячее выключение."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
SRC = next(CORE.rglob("HuntSpotData.java")).parent


def method(name, signature):
    text = (SRC / (name + ".java")).read_text(encoding="utf8")
    start = text.index("\t" + signature)
    return text[start:text.index("\n\t}", start) + 3] + "\n"


def source():
    floors = (SRC / "PhantomSpotFloors.java").read_text(encoding="utf8")
    return (STUBS.replace("/* соседи */", method("HuntSpotData", "static boolean near(")) + re.sub(r"(?m)^(package|import) .*;\n", "", floors)
            + MANAGER + method("PhantomHunterManager", "private int crowd(")
            + method("PhantomRegulars", "private static HuntSpot nearLiving(") + CHECKS)


class SpotFloorsTest(unittest.TestCase):
    def test_wiring(self):
        self.assertRegex(next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf8"),
                         r"(?m)^HunterSpotFloors = False$")
        self.assertIn('config.getBoolean("HunterSpotFloors", false)',
                      next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf8"))
        # Таблица не строится, пока ключ выключен, и сбрасывается вместе со списком спотов.
        self.assertRegex(method("HuntSpotData", "public synchronized void load("), r"(?s)_spots = .*_floors = null;")
        self.assertNotIn("new PhantomSpotFloors", method("HuntSpotData", "public synchronized void load("))
        self.assertIn("HUNTER_SPOT_FLOORS ? HuntSpotData.getInstance().floors() : null", method("PhantomHunterManager", "private int crowd("))
        self.assertIn("PhantomSpotFloors.close(", method("PhantomHunterManager", "private void regularsReport("))

    def test_spot_pairs(self):
        paths = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            paths.append(Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((p / "bin" / exe for p in paths if (p / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            check = Path(tmp) / "Check.java"
            check.write_text(source(), encoding="utf8")
            r = subprocess.run([java, "-Dfile.encoding=UTF-8", check], capture_output=True, timeout=45)
            self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace"))


STUBS = r"""
import java.util.*;
import java.util.function.*;
import java.nio.file.*;

class Check {
    public static void main(String[] args) throws Exception { new Manager().check(args); }
}
class PhantomHuntersConfig {
    static boolean HUNTER_SPOT_FLOORS;
    static int HUNTER_REGULARS_NEAR_LIVING = 1;
}
record Location(int getX, int getY, int getZ) {}
class HuntSpot {
    final Location entry;
    final int radius = 900;
    HuntSpot(int x,int y,int z) { entry = new Location(x,y,z); }
}
class HuntSpotData {
    static final HuntSpotData DATA = new HuntSpotData();
    static HuntSpotData getInstance() { return DATA; }
    PhantomSpotFloors index;
    int asked;
    PhantomSpotFloors floors() { asked++; return index; }
    /* соседи */
}
class GeoEngine {
    static GeoEngine getInstance() { return geo; }
    static final GeoEngine geo = new GeoEngine();
    static final Map<Location,Integer> cells = new HashMap<>();
    static int reads;
    boolean hasGeo(int x,int y) { reads++; return !cells.isEmpty(); }
    int getHeight(int x,int y,int z) { reads++; return cells.getOrDefault(new Location(x,y,z), z); }
}
class PhantomManager {
    static PhantomManager getInstance() { return new PhantomManager(); }
    boolean isPhantom(Player p) { return false; }
}
record Player(String getName, int getX, int getY, int getZ) {
    Player getClient() { return this; }
    boolean isDetached() { return false; }
}
class World {
    static final List<Player> getPlayers = new ArrayList<>();
    static List<Player> getPlayers() { return getPlayers; }
}
class Hunter {
    HuntSpot spot;
    Hunter(HuntSpot s) { spot=s; }
}
"""
MANAGER = r"""
class Manager {
    static final int LIVING_MARGIN = 500;
    static final int CROWD_RANGE = 2500;
    final Map<String,Hunter> _hunters = new HashMap<>();
    static Player _testLiving;
    static boolean regularOf(String a,String b) { return true; }
    static void ok(boolean b) { if (!b) throw new AssertionError(); }
"""
CHECKS = r"""
    void check(String[] args) throws Exception {
        HuntSpot low = new HuntSpot(114648,16079,-3608), high = new HuntSpot(114647,16068,-2120);
        HuntSpot a = new HuntSpot(51929,211263,-3024), b = new HuntSpot(52220,210994,-2464);
        HuntSpot c = new HuntSpot(53207,121350,-3224), d = new HuntSpot(50951,120897,-2648);
        HuntSpot g = new HuntSpot(-5818,-94262,-2440), h = new HuntSpot(-5818,-94262,-2440);
        var list = List.of(low,high,a,b,c,d,g,h);
        var data = HuntSpotData.getInstance();
        PhantomHuntersConfig.HUNTER_SPOT_FLOORS=true;
        data.index = new PhantomSpotFloors(list);
        ok(!data.index.near(low,high) && data.index.near(a,b));
        ok(PhantomSpotFloors.close(0,0,0,0,0,800,2500));
        ok(!PhantomSpotFloors.close(0,0,0,0,0,801,2500));
        ok(!PhantomSpotFloors.close(0,0,0,2500,0,0,2500));
        for (var p: List.of(a,b,c,d)) for(var q: List.of(a,b,c,d)) {
            int z = p==a || p==b ? q.entry.getZ() : p.entry.getZ();
            if (p==b && q==a) continue;
            GeoEngine.cells.put(new Location(p.entry.getX(), p.entry.getY(), q.entry.getZ()|1),z);
        }
        // Неизвестный слой возвращает запрошенный Z. Это не доказательство двух этажей.
        ok(new PhantomSpotFloors(list).near(a,b));
        GeoEngine.cells.put(new Location(b.entry.getX(),b.entry.getY(),a.entry.getZ()|1),a.entry.getZ());
        data.index = new PhantomSpotFloors(list);
        int reads = GeoEngine.reads;
        ok(!data.index.near(low,high) && !data.index.near(high,low));
        ok(!data.index.near(a,b) && !data.index.near(b,a) && data.index.near(c,d));
        ok(data.index.near(g,h) && data.index.near(h,g));
        Player player = new Player("one",0,0,0);
        _hunters.put("one", new Hunter(a));
        _hunters.put("shop", new Hunter(null));
        Hunter onWay = new Hunter(b);
        _hunters.put("two", onWay);
        ok(crowd(a,player)==0 && crowd(b,player)==1 && GeoEngine.reads==reads);
        World.getPlayers.add(new Player("friend1",52220,210994,-2464));
        World.getPlayers.add(new Player("friend2",52220,210994,-2464));
        ToIntFunction<HuntSpot> count = s -> crowd(s,player);
        ok(nearLiving(player,List.of(a,b),count)==null);
        onWay.spot=null;
        ok(nearLiving(player,List.of(a,b),count)==b);
        onWay.spot=b;
        PhantomHuntersConfig.HUNTER_SPOT_FLOORS=false;
        // Выключено: прежний счёт по горизонтали, ни таблицы, ни обращений к карте.
        int asked = data.asked, before = GeoEngine.reads;
        ok(crowd(a,player)==1 && crowd(low,player)==0 && data.asked==asked);
        ok(PhantomSpotFloors.close(0,0,0,0,0,5000,2500) && GeoEngine.reads==before);
        onWay.spot=null;
        ok(nearLiving(player,List.of(a,b),count)==a);
        PhantomHuntersConfig.HUNTER_SPOT_FLOORS=true;
        ok(!data.index.near(a,b));
    }
}
"""
