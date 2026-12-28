# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка очереди сохранений на времени стенда, с повторным входом и дорогой базой."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
MANAGER = next(CORE.rglob("PhantomHunterManager.java"))


class SaveQueueTest(unittest.TestCase):
    def test_only_scheduled_and_level(self):
        source = MANAGER.read_text(encoding="utf8")
        self.assertEqual(source.count("SAVES.request(player);"), 2)
        self.assertEqual(source.count("SAVES.saveNow(player);"), 2)
        self.assertIn("SAVES.begin(budget);", source)
        self.assertIn("GATE_QUEUE.end();\n\t\tSAVES.end();", source)
        self.assertIn("hunter.played / 1000);\n\t\t\tif (!hunter.guest)\n\t\t\t{\n\t\t\t\tSAVES.request(player);", source)

    def test_delays(self):
        paths = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            paths.append(Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((p / "bin" / exe for p in paths if (p / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 17+ в runtime или JAVA_HOME")
        queue = MANAGER.with_name("PhantomSaveQueue.java").read_text(encoding="utf8")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_text(STUB + queue[queue.index("/**"):], encoding="utf8")
            r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=50)
            self.assertEqual(r.returncode, 0, r.stderr.decode("utf8", "replace"))


STUB = """
import java.util.*;
import java.util.function.LongSupplier;
import java.util.logging.*;
class Check {
    static long nanos;
    static long cost = 500_000_000L;
    static List<Player> written = new ArrayList<>();
    public static void main(String[] args) {
        PhantomSaveQueue q = new PhantomSaveQueue(() -> nanos);
        Player a = new Player(1), b = new Player(2), c = new Player(3);
        q.begin(false);
        q.request(a); q.request(a);
        assert written.equals(List.of(a,a));
        written.clear();
        q.begin(true);
        q.request(a); q.request(b); q.request(a); q.request(c);
        assert written.isEmpty();
        q.end();
        assert written.equals(List.of(a));
        q.request(a); q.request(b); q.end();
        assert written.equals(List.of(a,b));
        q.saveNow(a); q.end(); q.end();
        assert written.equals(List.of(a,b,a,c));
        written.clear();
        q.request(a); q.request(b); q.request(c);
        nanos += 30_000_000_000L;
        q.request(a); q.request(b); q.end();
        assert written.equals(List.of(a,b,c));
        written.clear();
        q.request(a); q.request(b); q.request(c);
        q.end();
        q.begin(false); q.request(c); q.end();
        assert written.equals(List.of(a,c,b));
        written.clear();
        q.begin(true);
        q.request(a); q.request(b); q.request(c);
        a.online=false; b.bot=false;
        Player next = new Player(3);
        q.end();
        assert written.isEmpty();
        a.online=true; b.bot=true;
        q.request(next); q.request(a);
        Player newer = new Player(3);
        q.request(newer);
        q.end(); q.end();
        assert written.equals(List.of(a,newer));
        written.clear();
        a.fail=true; q.request(a); q.request(b); q.end(); q.end();
        assert written.equals(List.of(b));
        a.fail=false;
        written.clear();
        // Все просят каждый тик. На медленной БД каждому достанется место, свежие не обходят старых.
        List<Player> all = new ArrayList<>();
        for (int i=0;i<1000;++i) all.add(new Player(10+i));
        cost=5_000_000L;
        for (int i=0;i<20;++i) {
            for (Player p : all) q.request(p);
            q.end();
            assert written.size()==(i+1)*100;
        }
        assert written.subList(0,1000).equals(all);
        assert written.subList(1000,2000).equals(all);
        q.limitBacklog(true);
        nanos+=45_000_000_000L;
        int before=written.size();
        q.end();
        assert written.size()==before+100;
        assert written.subList(before,before+100).equals(all.subList(0,100));
        // При перегрузке сверх лимита старейшая запись не теряется.
        var bounded=new PhantomSaveQueue(()->nanos);
        bounded.begin(true);bounded.limitBacklog(true);written.clear();
        List<Player> backlog=new ArrayList<>();
        for(int i=0;i<1024;i++){
            var p=new Player(2000+i);
            backlog.add(p); bounded.request(p);
        }
        assert written.isEmpty();
        bounded.request(backlog.get(200));
        assert written.isEmpty();
        bounded.request(new Player(4000));
        assert written.equals(List.of(backlog.get(0)));
        bounded.end();
        assert written.equals(backlog.subList(0,101));
    }
}
class World {
    static Map<Integer,Player> world = new HashMap<>();
    static Player getPlayer(int id) {return world.get(id);}
}
class Player {
    int id;
    boolean online=true,bot=true,fail=false;
    Player(int id) {this.id=id;World.world.put(id,this);}
    int getObjectId() {return id;}
    boolean isOnline() {return online;}
    void storeMe() {
        Check.nanos+=Check.cost;
        if (fail) throw new IllegalStateException();
        Check.written.add(this);
    }
}
class PhantomCompat {static void store(Player p) {p.storeMe();} static void storePlanned(Player p) {store(p);}}
class PhantomManager {
    static PhantomManager getInstance() {return new PhantomManager();}
    boolean isPhantom(Player p) {return p.bot;}
}
"""
