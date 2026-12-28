# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Кого охотник считает городским гейткипером: PhantomGates целиком, мир и геодата подставные."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PhantomGates.java"


class TownGatesTest(unittest.TestCase):
    def test_gates(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((d / "bin" / exe for d in jdks if (d / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK в runtime или JAVA_HOME")
        source = SOURCE.read_text(encoding="utf-8")
        code = WORLD + re.sub(r"^(package|import) .*\n", "", source, flags=re.M)
        with tempfile.TemporaryDirectory() as folder:
            test = Path(folder) / "Check.java"
            test.write_bytes(code.encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(test)],
                                 timeout=60, capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)


WORLD = """
import java.util.*;

class Check {
    static Teleporter npc(int id, String title, int x, int y, int z) {
        Teleporter n = new Teleporter();
        n.id=id; n.title=title; n.x=x; n.y=y; n.z=z;
        World.objects.add(n);
        return n;
    }
    static Player at(int x, int y, int z) {
        Player p = new Player();
        p.x=x; p.y=y; p.z=z;
        return p;
    }
    static void list(int id, String type, int x, int y) {
        TeleporterData.lists.computeIfAbsent(id, k -> new HashMap<>()).put(type, new TeleportHolder(List.of(new Location(x,y,0))));
    }
    public static void main(String[] args) {
        World.objects.add(new WorldObject());
        // Руна по данным High Five: зеркало Триола и подъёмники ближе Ильяны, но из города не отправляют.
        npc(32039, null, 34842, -49756, -763);
        npc(31698, "Gatekeeper", 38208, -48048, 899);
        list(31698, "NORMAL", 38316, -48216);
        npc(31699, "Gatekeeper", 38384, -48064, -1151);
        list(31699, "OTHER", 38303, -48040);
        Teleporter ilyana = npc(31320, "Gatekeeper", 43824, -47664, -800);
        list(31320, "NORMAL", 147966, -55228);
        assert PhantomGates.nearest(at(38112, -49792, 899)) == ilyana;
        assert PhantomGates.nearest(at(38316, -48216, -1152)) == ilyana;
        assert World.scans == 1 : "мир обходим не на каждый вопрос";
        assert PhantomGates.nearest(at(43824, -40000, -800)) == null;
        // Кладовщики — тем же обходом мира: ближний первым, чужой город и пропавший не считаются.
        World.objects.clear();
        reset();
        World.scans = 0;
        int[] spots = {3000, 500, 9000, 1500};
        for (int x : spots) { Warehouse w = new Warehouse(); w.x = x; w.spawned = x != 1500; World.objects.add(w); }
        assert PhantomGates.keepers(at(0, 0, 0)).stream().map(n -> n.x).toList().equals(List.of(500, 3000));
        PhantomGates.keepers(at(0, 0, 0));
        // Единственный выход с острова — список OTHER; у Classic и Essence списков нет, есть титул.
        World.objects.clear();
        reset();
        Teleporter asher = npc(32714, "Gatekeeper", 11504, -23344, -3644);
        list(32714, "OTHER", 43835, -47749);
        Teleporter essence = npc(34112, "Fire Dragon's Gatekeeper", 80688, -82855, -3624);
        npc(34040, "Treasure Hunter", 81000, -82855, -3624);
        assert PhantomGates.nearest(at(10500, -23344, -3644)) == asher;
        assert PhantomGates.nearest(at(81100, -82855, -3624)) == essence;
        // Для поручений — все городские, где бы ни стоял игрок: вне мирной зоны не город.
        assert Set.copyOf(PhantomGates.towns()).equals(Set.of(asher, essence));
        asher.peace = false;
        assert PhantomGates.towns().equals(List.of(essence));
        essence.spawned = false;
        assert PhantomGates.towns().isEmpty();
        assert PhantomGates.nearest(at(81100, -82855, -3624)) == null;

        // Со стороны охотника навес: getHeight отвечает крышей, шагнуть туда нельзя — берём соседнюю сторону, а не точку на крыше.
        Location stand = PhantomGates.stand(at(13000, -23344, -3644), asher);
        assert stand.getX() == 11564 && stand.getZ() == -3644;
        GeoEngine.roofFromX = 11550;
        stand = PhantomGates.stand(at(13000, -23344, -3644), asher);
        assert stand.getZ() == -3644 && stand.getX() < 11550 && Math.hypot(stand.getX()-asher.x, stand.getY()-asher.y) < 61;
        assert PhantomGates.sameFloor(at(0, 0, -3500), stand) && !PhantomGates.sameFloor(at(0, 0, -1900), stand);
    }
    static void reset() {
        try {
            for (String name : new String[] {"_gates", "_scannedAt"}) {
                var f = PhantomGates.class.getDeclaredField(name);
                f.setAccessible(true);
                f.set(null, name.equals("_gates") ? List.of() : (Object) 0L);
            }
        } catch (Exception e) { throw new AssertionError(e); }
    }
}
class Location {
    int x, y, z;
    Location(int x,int y,int z){this.x=x;this.y=y;this.z=z;}
    int getX(){return x;} int getY(){return y;} int getZ(){return z;}
}
class WorldObject {
    int x, y, z;
    boolean spawned=true;
    int getX(){return x;} int getY(){return y;} int getZ(){return z;}
    boolean isSpawned(){return spawned;}
    boolean peace=true;
    boolean isInsideZone(ZoneId zone){return peace;}
    int getInstanceId(){return 0;}
    double calculateDistance2D(WorldObject o){return Math.hypot(x-o.x,y-o.y);}
}
class Npc extends WorldObject {
    int id; String title;
    int getId(){return id;}
    String getTitle(){return title;}
}
class Teleporter extends Npc {}
enum ZoneId { PEACE }
class Warehouse extends Npc {}
class Player extends WorldObject {}
class World {
    static final List<WorldObject> objects = new ArrayList<>();
    static int scans;
    static Collection<WorldObject> getVisibleObjects(){scans++; return objects;}
}
record TeleportHolder(List<Location> getLocations) {}
class TeleporterData {
    static final Map<Integer, Map<String, TeleportHolder>> lists = new HashMap<>();
    static TeleporterData getInstance(){return new TeleporterData();}
    TeleportHolder getHolder(int id,String type){return lists.getOrDefault(id, Map.of()).get(type);}
}
class GeoEngine {
    static int roofFromX = Integer.MAX_VALUE;
    static GeoEngine getInstance(){return new GeoEngine();}
    int getHeight(int x,int y,int z){return x>=roofFromX ? z+150 : z;}
}
class PhantomCompat {
    static boolean canMoveToTarget(GeoEngine g,int x,int y,int z,int tx,int ty,int tz,int instance){return Math.abs(tz-z)<40;}
}
"""
