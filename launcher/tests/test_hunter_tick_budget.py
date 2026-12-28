# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Очередь маршрутов на тике, поиск онлайн и обработка уже запущенного маршрута."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

from tests.guest_stub import with_guests

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
P = next(CORE.rglob("PhantomHunterManager.java")).parent


def method(name, signature):
    text = (P / (name + ".java")).read_text(encoding="utf8")
    start = text.index("\t" + signature)
    return text[start:text.index("\n\t}", start) + 3] + "\n"


class TickBudgetTest(unittest.TestCase):
    def test_wiring(self):
        self.assertRegex(next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf8"),
                         "(?m)^HunterTickBudget = False$")
        self.assertIn('config.getBoolean("HunterTickBudget", false)',
                      next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf8"))
        manager = (P / "PhantomManager.java").read_text(encoding="utf8")
        self.assertEqual(manager.count("_hunterIds.remove(phantom.getName(), phantom.getObjectId())"), 2)
        self.assertIn("_hunterIds.put(phantom.getName(), phantom.getObjectId())", manager)
        tick = method("PhantomHunterManager", "private void tick(")
        self.assertLess(tick.index("Shutdown.getInstance().isAlive()"), tick.index("control(now)"))
        self.assertLess(tick.index("GATE_QUEUE.begin"), tick.index("think(hunter, player, now)"))
        self.assertLess(tick.index("think(hunter, player, now)"), tick.index("GATE_QUEUE.end"))

    def test_fairness_and_routes(self):
        paths = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            paths.append(Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((p / "bin" / exe for p in paths if (p / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        queue = (P / "PhantomGateQueue.java").read_text(encoding="utf8")
        code = STUBS + method("PhantomManager", "public Player getPhantom(")
        for signature in ("static boolean runRoute(", "private static boolean waitForGate(",
                          "private static boolean runRoute("):
            code += method("PhantomHunterManager", signature)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_text(with_guests("import java.util.*;\n" + code + CHECKS + queue[queue.index("/**"):]), encoding="utf8")
            r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=55)
            self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace"))


STUBS = r"""
class Trial {
    static final PhantomGateQueue GATE_QUEUE = new PhantomGateQueue();
    static final int TICK=2000, MOVE_STEP=1500, ROUTE_REACH=90, ROUTE_REPLANS=2;
    static final Map<Integer,Route> ROUTES = new HashMap<>();
    Map<String,Integer> _hunterIds = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    static boolean isPhantom(Player p) {return p!=null && p.bot;}
    static class PhantomHuntersConfig { static boolean HUNTER_TICK_BUDGET; }
    static class PhantomRoutes { static void follow(Object player, Object way) {} static void stuck(Object player) {} } // своя проверка — test_route_memory.py
    record PhantomTemplate(String getName, boolean isHunter) {}
    record Location(int getX, int getY, int getZ) {}
    static class World {
        static Player p;
        static int queries;
        static Player getPlayer(int id) {return p!=null && p.id==id?p:null;}
        static Player getPlayer(String name) {queries++;return p;}
    }
    static class Route {
        Location target; List<Location> points; int index,replans;
        double lastDistance=Double.MAX_VALUE;
        Route(Location l, List<Location> pts) {target=l;points=pts;}
    }
    static class Player {
        int id, moves; boolean bot=true;
        String name="Last";
        Player(int id){this.id=id;}
        int getObjectId(){return id;}
        int getX(){return 0;}
        int getY(){return 0;}
        int getZ(){return 0;}
        int getInstanceId(){return 0;}
        String getName(){return name;}
        double calculateDistance2D(Location l){return Math.hypot(l.getX(),l.getY());}
        Player getAI(){return this;}
        void setIntentionMoveTo(Location l){moves++;}
    }
    static class Hunter {long gatekeeperUntil=90000;}
    static List<Location> findRoute(Player p,Location to,Hunter gate){return PhantomPath.find();}
    static class PhantomPath {
        static int calls;
        static List<Location> find(int... a) {calls++; return List.of(new Location(1700,0,0));}
    }
"""
CHECKS = r"""
    public static void main(String[] args) throws Exception {
        var q = GATE_QUEUE;
        final int n = 1000;
        final int limit = PhantomGateQueue.LIMIT;
        final int bound = (n+limit-1)/limit;
        int[] stamp = new int[n], counts = new int[n];
        int maxWait=0;
        for(int t=1;t<=bound*4;t++) {
            q.begin(true);
            int done = 0;
            for(int i=0;i<n;i++) {
                // Меняем порядок вызовов. Новые запросы не могут забрать резерв.
                int id=(t%2==0)?i:n-i-1;
                if(q.allow(id)) {
                    done++;
                    maxWait = Math.max(maxWait,t-stamp[id]);
                    stamp[id]=t;
                    counts[id]++;
                }
                assert !q.allow(id);
            }
            assert done==limit;
            q.end();
        }
        assert maxWait<=bound : maxWait;
        assert Arrays.stream(counts).min().getAsInt()>=4;
        // Все ушли, в том числе уже получившие резерв.
        q.begin(true); q.end();
        q.begin(true);
        for (int i=0;i<limit;i++) assert q.allow(i);
        Thread external=new Thread(()->{if(!q.allow(88)) throw new AssertionError();});
        external.setUncaughtExceptionHandler((t,e)->PhantomPath.calls=-1);
        external.start();external.join();
        Player p=new Player(1001);
        Location far = new Location(4000,0,0);
        Hunter h=new Hunter();
        assert runRoute(p,far,h) && h.gatekeeperUntil==92000 && ROUTES.isEmpty() && PhantomPath.calls==0;
        assert runRoute(new Player(1002),new Location(1000,0,0),h) && PhantomPath.calls==0;
        assert runRoute(new Player(1003),far) && PhantomPath.calls==1;
        q.end();q.begin(true);
        for (int i=0;i<limit;i++) assert q.allow(i)==(i<limit-1);
        assert runRoute(p,far,h) && p.moves==1 && PhantomPath.calls==2;
        assert runRoute(p,far,h) && ROUTES.get(p.id).replans==0 && h.gatekeeperUntil==94000;
        q.end();q.begin(false);
        assert runRoute(p,far,h) && ROUTES.get(p.id).replans==1 && p.moves==2;
        for(int i=0;i<5000;i++) assert q.allow(i);
        var m = new Trial();
        var bot = new PhantomTemplate("last",true);
        World.p=p;
        m._hunterIds.put("Last",p.id);
        PhantomHuntersConfig.HUNTER_TICK_BUDGET=true;
        assert m.getPhantom(bot)==p;
        assert m.getPhantom(new PhantomTemplate("Reserve",true))==null;
        p.bot=false;
        assert m.getPhantom(bot)==null;
        p.bot=true;p.name="Other";
        assert m.getPhantom(bot)==null;
        m._hunterIds.remove("Last");
        assert m.getPhantom(bot)==null && World.queries==0;
        p.name="Last";
        PhantomHuntersConfig.HUNTER_TICK_BUDGET=false;
        assert m.getPhantom(bot)==p && World.queries==1;
    }
}
"""
