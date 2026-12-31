# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Доступ в подземелье, оплата, дыхание, ограничения вклада у жреца."""
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
from pathlib import Path

from l2hub import builder, modes
from tests.test_new_companions import ROOT, jdk
from tests.test_hunter_market_chat import method, run_java

sys.path.insert(0, str(ROOT / "tools"))
import catacomb_journeys as journey  # noqa: E402

H5 = ROOT / "phantoms/ct26_highfive"
DATA = H5 / "dist/game/data"
PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
JAVA = H5 / "java" / PACKAGE.replace(".", "/")
SITES = DATA / "L2HubCatacombs.xml"
WAYS = DATA / "L2HubCatacombTravel.xml"


class JourneyTest(unittest.TestCase):
    def test_h5_switch(self):
        """Установленный профиль не начинает походы от одной пересборки или общего выключателя."""
        common = ROOT / "phantoms/core/dist"
        rel = "game/config/Custom/PhantomHunters.ini"
        content = (common / rel).read_bytes()
        sid, key = "huntercatacombs", "HunterCatacombs"
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            with self.subTest(cid=cid), patch.object(modes.catalog, "server_dir", return_value=common):
                profile = {"id": cid, "type": "mobius"}
                data = builder.chronicle_configs(cid, {rel: content})[rel]
                self.assertIn(b"\nHunterCatacombs = False", data)
                switches = {s["id"]: s for s in modes.switches(profile)}
                found = [s["id"] for s in switches.values() if key in s["keys"] and s["available"]]
                self.assertEqual(found, [sid] if cid == "ct26_highfive" else [])
                if not found:
                    continue
                self.assertFalse(switches[sid]["value"])
                places = [(p["id"], s.get("title")) for p in modes.pages(profile)
                          for s in p["subs"] if sid in s.get("ids", [])]
                self.assertEqual(places, [("hunters", "Занятия")])
                self.assertTrue(modes.requirements(profile, switches)[sid][0]["met"])
                with patch.object(modes, "_read", return_value="False"):
                    self.assertFalse(modes.requirements(profile, switches)[sid][0]["met"])
                for state in (True, False):
                    with patch.object(modes, "_save") as save:
                        modes.set_switch(profile, sid, state)
                        save.assert_called_once_with(profile, [
                            {"part": "game", "file": "PhantomHunters.ini", "key": key, "value": str(state)}
                        ])

    def test_trips(self):
        gates = {s.find("entrance").get("id") for s in ET.parse(SITES).findall("dungeon")}
        trips = ET.parse(WAYS).findall("route")
        self.assertEqual(len(trips), 14)
        self.assertEqual({t.get("gate") for t in trips}, gates)
        self.assertEqual(len({t.get("shore") for t in trips}), len(trips))
        pairs = set()
        for route in trips:
            self.assertEqual([n.tag for n in route[:2]], ["shaft", "tunnel"])
            for priest in route.findall("priest"):
                self.assertGreater(int(priest.get("gnosis")), 0)
                self.assertLessEqual(int(priest.get("gnosis")), int(priest.get("price")))
                pair = (priest.get("dawn"), priest.get("dusk"))
                self.assertNotIn((pair, route.get("gate")), pairs)
                pairs.add((pair, route.get("gate")))
        self.assertEqual(len(pairs), 40)
        self.assertEqual(len({p for p, _ in pairs}), 11)

    def test_adjacent_water(self):
        shaft = journey.Water(0, 0, 100, 100, -200, 90)
        self.assertTrue(shaft.adjacent(journey.Water(100, 10, 140, 90, -200, -100)))
        self.assertFalse(shaft.adjacent(journey.Water(100, 100, 130, 150, -200, -100)))
        self.assertFalse(shaft.adjacent(journey.Water(100, 10, 140, 90, -400, -200)))
        self.assertFalse(shaft.adjacent(journey.Water(101, 10, 140, 90, -200, -100)))

    def test_fares(self):
        with tempfile.TemporaryDirectory() as folder:
            page = Path(folder) / "city.htm"
            link = '<a action="bypass -h npc_%objectId%_SevenSigns 11 -8 3 -4 55">Путь (55)</a>'
            page.write_text(link, encoding="utf-8")
            self.assertEqual(journey._fares(page), {(-8, 3, -4): 55})
            for bad in ("", link * 2, link.replace("(55)", "(155)"), link.replace("55", "0"), link + link.replace("55", "-7")):
                with self.subTest(bad=bad):
                    page.write_text(bad, encoding="utf-8")
                    with self.assertRaises(ValueError):
                        journey._fares(page)

    def test_return(self):
        """Два сбоя обратного пути. Движение зависло или сервер отметил сушу на такт позже."""
        walk = (JAVA / "PhantomCatacombWalk.java").read_text("utf-8")
        run_java(self, r"""
class Check {
    public static void main(String[] args) {
        var w=new PhantomCatacombWalk();
        var p=new Player();
        var shore=new Point(90,0,0);
        p.moving=true;
        assert w.waitForMove(p,0) && w.waitForMove(p,14000);
        p.x=30;
        assert w.waitForMove(p,16000) && w.waitForMove(p,31000);
        assert !w.waitForMove(p,32000) && p.stops==1;
        assert !PhantomCatacombWalk.ashore(p,shore);
        w.begin();
        var route=List.of(new Point(30,0,0),shore);
        p.water=true;
        assert w.go(p,route,true,34000)==PhantomCatacombWalk.Move.MOVING;
        p.x=90;
        assert w.go(p,route,true,36000)==PhantomCatacombWalk.Move.BLOCKED;
        assert !PhantomCatacombWalk.ashore(p,shore);
        p.water=false;
        p.inside=true;
        assert !PhantomCatacombWalk.ashore(p,shore);
        p.inside=false;
        p.moving=true;
        assert !PhantomCatacombWalk.ashore(p,shore);
        p.moving=false;
        p.z=1200;
        assert !PhantomCatacombWalk.ashore(p,shore);
        p.z=0;
        assert PhantomCatacombWalk.ashore(p,shore);
        // На пути туда одной координаты у ворот недостаточно.
        w.begin();
        assert w.resume(shore,route);
        assert w.go(p,route,true,38000)==PhantomCatacombWalk.Move.BLOCKED;
        assert !w.resume(new Point(90,0,1800),route);
        w.begin();
        p.x=30;
        p.water=true;
        assert w.go(p,route,true,42000)==PhantomCatacombWalk.Move.MOVING;
        p.x=90;
        p.water=false;
        assert w.go(p,route,true,44000)==PhantomCatacombWalk.Move.ARRIVED;
        assert w.trail(0).equals(route);
    }
}
enum ZoneId { WATER }
record Point(int x,int y,int z) {
    double distance(Point p) { return Math.hypot(x-p.x,y-p.y); }
}
class PhantomCatacombGeo { boolean clear(Point here,Point dest) { return true; } }
class Player {
    int x,z,stops;
    boolean moving,inside,water;
    int getX() { return x; }
    int getY() { return 0; }
    int getZ() { return z; }
    boolean isInsideZone(ZoneId zone) { return water; }
    boolean isInWater() { return false; }
    boolean isIn7sDungeon() { return inside; }
    boolean isMoving() { return moving; }
    boolean isCastingNow() { return false; }
    boolean isAttackingNow() { return false; }
    void stopMove(Object where) { moving=false; stops++; }
    void setRunning() {}
    void moveToLocation(int x,int y,int z,int offset) {}
}
""" + walk[walk.index("final class PhantomCatacombWalk"):])

    def test_return_marker(self):
        """На H5 переменные отложены. При выходе нельзя стереть путь раньше записи берега."""
        src = (JAVA / "PhantomCatacombRun.java").read_text("utf-8")
        first = src.index("private static void mark(")
        run_java(self, r"""
class Check {
    static final String TRAVEL="L2HubCatacombReturn";
    static class Player {
        int number, disk, saves, flushes;
        boolean safe;
        Player getVariables() { return this; }
        void set(String k,int v){assert k.equals(TRAVEL); number=v;}
        void remove(String k){assert k.equals(TRAVEL); number=0;}
        boolean saveNow(){assert number!=0 || safe; disk=number; flushes++; return true;}
    }
    static class PhantomCompat {
        static void store(Player p) {assert p.number!=0 && p.disk==p.number; p.safe=true; p.saves++;}
    }
    static int saved(Player p){return p.number;}
    public static void main(String[] args) {
        var p=new Player();
        mark(p,0);
        assert p.flushes==0 && p.saves==0;
        mark(p,31118);
        assert p.disk==31118 && p.flushes==1 && p.saves==0;
        mark(p,31118);
        assert p.flushes==1;
        mark(p,-31118);
        assert p.disk==-31118 && p.flushes==2 && p.saves==0;
        mark(p,0);
        mark(p,0);
        assert p.disk==0 && p.flushes==3 && p.saves==1;
    }
""" + src[first:src.index("private static boolean close(", first)] + "}")

    def test_escape_while_attacked(self):
        """У выхода идут удары. Плыть обратно можно, пока хватает дыхания. Входить в бой по дороге туда нельзя."""
        kit = (JAVA / "PhantomCatacombKit.java").read_text("utf-8")
        run = (JAVA / "PhantomCatacombRun.java").read_text("utf-8")
        run_java(self, r"""
class Check {
    enum Step { AIR, BREATHE }
    enum Dive { READY, USE, STOP }
    enum ZoneId { WATER }
    static class Player {
        boolean combat=true, cast, move, dead, wet, controlled=true, teleport, guest, human, companion, away, other;
        boolean isOnline(){return !away;}
        boolean isAlikeDead(){return dead;}
        boolean isInCombat(){return combat;}
        boolean isCastingNow(){return cast;}
        boolean isMoving(){return move;}
        boolean isTeleporting(){return teleport;}
        boolean isInWater(){return wet;}
        boolean isInsideZone(ZoneId z){return wet;}
        int getInstanceId(){return other?1:0;}
        int getObjectId(){return 1;}
    }
    static class PhantomGuests { static boolean is(Player p){return p.guest;} }
    static class PhantomHunterLoot { static boolean hasHumanParty(Player p){return p.human;} }
    static class PhantomCompanionManager { static boolean living(Player p){return p.companion;} }
    static class PhantomHunterManager {
        static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
        boolean isHunter(Player p){return p.controlled;}
    }
    record Passage(int back) {}
    record Breath(int normal) {}
    record Order(boolean ready) {}
    static class PhantomCatacombProvision {
        static Dive decision=Dive.READY;
        static Dive home(Breath air,int back,long tick,long n,long boost,long duration){return decision;}
        static boolean canUse(Order order,long bottles){return false;}
    }
    static class PhantomCatacombKit {
        static final int FACTOR=5;
        static Breath breath(Player p){return new Breath(60000);}
        static long bottles(Player p){return 1;}
        static long duration(){return 400000;}
        static Order plan(Player p,Passage path,long tick){return new Order(true);}
        static boolean drink(Player p,Passage path,long tick,boolean back){return back;}
""" + kit[kit.index("static boolean ready("):kit.index("/** Дыхание")] +
            kit[kit.index("static Dive prepare("):kit.index("static boolean drink(")] + r"""
    }
    static class Walker {
        Player player=new Player();
        Walker walk=this;
        long since, drank;
        boolean waitForMove(Player p,long now){return p.move;}
    }
    final Check _march=this;
    final Passage _water=new Passage(1);
    static final long TICK=2000;
    Step next;
    boolean cancelled;
    void arrived(int id,Step step){next=step;}
    void cancel(String why){cancelled=true;}
    boolean prepared(){return true;}
""" + run[run.index("private void prepare("):run.index("private void cross(")] + r"""
    public static void main(String[] args){
        var c=new Check();
        var w=new Walker();
        var p=w.player;
        assert !PhantomCatacombKit.ready(p);
        c.prepare(w,false,1000);
        assert c.next==null && !c.cancelled;
        c.prepare(w,true,1000);
        assert c.next==Step.AIR && !c.cancelled && w.drank==0;
        for(int i=0;i<11;i++){
            Player q=new Player();
            switch(i){
                case 0 -> q.cast=true;
                case 1 -> q.move=true;
                case 2 -> q.dead=true;
                case 3 -> q.wet=true;
                case 4 -> q.controlled=false;
                case 5 -> q.teleport=true;
                case 6 -> q.guest=true;
                case 7 -> q.human=true;
                case 8 -> q.companion=true;
                case 9 -> q.away=true;
                case 10 -> q.other=true;
            }
            assert PhantomCatacombKit.prepare(q,c._water,TICK,true)==Dive.STOP;
        }
        c.next=null;
        PhantomCatacombProvision.decision=Dive.USE;
        c.prepare(w,true,3000);
        assert c.next==null && !c.cancelled && w.drank==3000;
        PhantomCatacombProvision.decision=Dive.READY;
        c.prepare(w,true,5000);
        assert c.next==Step.AIR && !c.cancelled;
        PhantomCatacombProvision.decision=Dive.STOP;
        c=new Check(); c.prepare(new Walker(),true,5000);
        assert c.cancelled && c.next==null;
        p.combat=false;
        c=new Check(); c.prepare(w,false,5000);
        assert c.next==Step.BREATHE && !c.cancelled && PhantomCatacombKit.ready(p);
        c=new Check(); w=new Walker(); w.since=2000;
        c.prepare(w,false,31999);
        assert !c.cancelled && c.next==null;
        c.prepare(w,false,32000);
        assert c.cancelled && c.next==null;
    }
}
""")

    def test_fight_on_dry_land(self):
        """После отмены на берегу управление получает обычный ИИ без бесплатного телепорта."""
        run = (JAVA / "PhantomCatacombRun.java").read_text("utf-8")
        start = run.index("case HOME ->")
        stop = run.index("case FREE ->", start)
        run_java(self, r"""
class Check {
    enum Step { HOME }
    enum Drive { LEADS, TOWN, RETURN, FREE }
    enum ZoneId { TOWN }
    static final Check LOGGER=new Check();
    boolean _entered;
    static class Player {
        boolean inside,wet,town,combat=true;
        int flag=1;
        boolean isIn7sDungeon(){return inside;}
        boolean isInCombat(){return combat;}
        boolean isInsideZone(ZoneId z){return town;}
        long getAdena(){return 1;}
        long getAncientAdena(){return 1;}
    }
    static class PhantomCatacombWalk { static boolean wet(Player p){return p.wet;} }
    int gate(){return 1;}
    void info(String message){}
    void mark(Player p,int value){p.flag=value;}
    Drive go(Player p) {
        int id=1, now=10, _start=0;
        switch(Step.HOME) {
""" + run[start:stop] + r"""
        }
        throw new AssertionError();
    }
    public static void main(String[] argv){
        Check r=new Check(); Player p=new Player();
        p.inside=true;
        assert r.go(p)==Drive.LEADS && p.flag==1;
        p.inside=false; p.wet=true;
        assert r.go(p)==Drive.LEADS && p.flag==1;
        p.wet=false;
        assert r.go(p)==Drive.FREE && p.flag==0;
        p.combat=false;
        assert r.go(p)==Drive.RETURN;
        p.town=true;
        assert r.go(p)==Drive.TOWN;
    }
}
""")

    def test_partner_for_seal_hunt(self):
        """Поиск попутчика не должен сам стать платной поездкой без допустимых целей."""
        src = (JAVA / "PhantomCatacombHunt.java").read_text("utf-8")
        start = src.index("town.removeIf(")
        end = src.index("final var request =", start)
        run_java(self, r"""
import java.util.*;
class Check {
    record Player(int id, int level) {
        int getObjectId() { return id; }
        int getLevel() { return level; }
    }
    static final Map<Integer,Long> NEXT = new HashMap<>();
    static final Map<String,Long> UNAVAILABLE = new HashMap<>();
    static int _nextLeader, _catalog;
    static boolean hasRoute;
    static List<Player> booked = List.of();
    static final List<Integer> requested = new ArrayList<>();
    static class PhantomHunterLoot { static boolean pressured(Player p) { return false; } }
    static class PhantomDungeonPass { static int week() { return 1; } }
    static boolean compatible(Player a, Player b) { return Math.abs(a.level - b.level) <= 5; }
    static class PhantomCatacombSurvey {
        static List<Integer> offers(int c, List<Player> party, int w, Set<String> skipped) {
            requested.add(party.size());
            return hasRoute || party.size()==1 ? List.of(1) : List.of();
        }
    }
    static void control(List<Player> town, long now) {
        """ + src[start:end] + r"""
        booked = List.copyOf(members);
    }
    static void ask(Player... town) { control(new ArrayList<>(List.of(town)), 100L); }
    public static void main(String[] argv) {
        Player a = new Player(1,45), b = new Player(2,55), c = new Player(3,54);
        ask(a);
        assert requested.isEmpty() && NEXT.isEmpty() && booked.isEmpty();
        ask(a,b);
        assert requested.isEmpty() && NEXT.isEmpty();
        _nextLeader = 0;
        ask(b,c);
        assert requested.equals(List.of(2)) && booked.isEmpty();
        NEXT.clear();
        requested.clear();
        _nextLeader = 0;
        hasRoute = true;
        ask(a,b,c);
        assert requested.isEmpty() && NEXT.isEmpty();
        ask(a,b,c);
        assert booked.equals(List.of(b,c)) && NEXT.size()==1;
        NEXT.clear();
        _nextLeader = Integer.MAX_VALUE;
        ask(a,b,c);
        NEXT.clear();
        var many = new ArrayList<Player>();
        for (int i=0; i<12; i++) many.add(new Player(i,46));
        control(many, 101L);
        assert booked.size()==9 && Set.copyOf(booked).size()==9;
    }
}
""")

    def test_hunter_tick(self):
        """Срок записи наступил в дороге, при расчёте или на стыке с воскрешением."""
        think = method("HunterManager", "private void think(Hunter hunter,")
        self.assertLess(think.index("played(hunter, player, now)"), think.index("catacombTick("))
        self.assertLess(think.index("catacombTick("), think.index("saveIfDue("))
        actions = "\n".join(method("HunterManager", s) for s in (
            "private static void saveIfDue(", "private static boolean catacombTick(", "void catacombStarts("))
        run_java(self, r"""
class Check {
    static final String PLAYED_VARIABLE = "played";
    static final long STORE_INTERVAL = 300000;
    static int saves, paths, towns, buffs;
    static final Check SAVES = new Check();
    final Map<String, Hunter> _hunters = new HashMap<>();
    static class Hunter { boolean needBuff; boolean guest; long lastStore, lastActive, played; }
    static class Player {
        boolean flying, human, sitting = true;
        long seconds;
        String getName() { return "Hero"; }
        Player getVariables() { return this; }
        void set(String key, long value) { assert key.equals("played"); seconds = value; }
        boolean isTeleporting() { return flying; }
        boolean isSitting() { return sitting; }
        void standUp() { sitting = false; }
    }
    static class PhantomCatacombHunt {
        enum Drive { LEADS, RETURN, TOWN, FREE }
        static Drive mode;
        static boolean moving;
        static boolean busy(Player p) { return mode != null; }
        static boolean travelling(Player p) { return moving; }
        static Drive drive(Player p, long now) { return mode; }
    }
    static class AutoUseTaskManager {
        static Check getInstance() { return SAVES; }
    }
    static class PhantomCompanionManager {
        static boolean living(Player p) { return p.human; }
    }
    void startAutoUseTask(Player p) {}
    void prepareForRaid(Player p) {}
    void stop(Player p) {}
    void keepBuffs(Hunter h, Player p, long now) { assert h.needBuff && !p.sitting; buffs++; }
    void request(Player p) { saves++; }
    static void goToTown(Hunter h, Player p, long now, String why) { paths++; }
    static void enterTown(Hunter h, Player p, long now, String why) { towns++; }
""" + actions + r"""
    public static void main(String[] args) {
        Player p = new Player();
        Hunter h = new Hunter();
        long t = STORE_INTERVAL + 1;
        h.played = 452345;
        assert !catacombTick(h, p, t);
        SAVES._hunters.put("hero", h);
        SAVES.catacombStarts(p);
        assert buffs == 1;
        PhantomCatacombHunt.mode = PhantomCatacombHunt.Drive.LEADS;
        assert catacombTick(h, p, t) && saves == 0; // ждёт кассу, там своя запись
        PhantomCatacombHunt.moving = true;
        p.flying = true;
        assert catacombTick(h, p, t) && saves == 0;
        p.flying = false;
        assert catacombTick(h, p, t) && saves == 1 && h.lastStore == t && p.seconds == 452;
        assert catacombTick(h, p, t+1) && saves == 1 && h.lastActive == t+1;
        assert catacombTick(h, p, t+t) && saves == 2;
        h.guest = true;
        assert !catacombTick(h, p, t*3) && saves == 2;
        h.guest = false;
        PhantomCatacombHunt.mode = PhantomCatacombHunt.Drive.RETURN;
        assert catacombTick(h, p, t*3) && paths == 1 && towns == 0;
        PhantomCatacombHunt.mode = PhantomCatacombHunt.Drive.TOWN;
        assert catacombTick(h, p, t*3) && paths == 1 && towns == 1;
        PhantomCatacombHunt.mode = PhantomCatacombHunt.Drive.FREE;
        assert !catacombTick(h, p, t*3); // в том числе обычная обработка гибели
        p.human = true;
        assert catacombTick(h, p, t*3) && saves == 2 && paths == 1 && towns == 1;
    }
}
""")

    def test_route_and_counter(self):
        found = jdk()
        if not found:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        java, javac = found
        sources = ["PhantomCatacombs", "PhantomCatacombRoads", "PhantomCatacombTravel", "PhantomCatacombFare",
                   "PhantomCatacombSwim", "PhantomCatacombProvision", "PhantomSealStones", "PhantomSealAccount",
                   "PhantomSealCounter", "PhantomCatacombRooms", "PhantomCatacombFight",
                   "PhantomCatacombMarch", "PhantomCatacombPlan", "PhantomCatacombDrops"]
        with tempfile.TemporaryDirectory() as temp:
            checks = []
            for name, code in CASES.items():
                check = Path(temp) / (name + ".java")
                check.write_text(code, encoding="utf-8")
                checks.append(check)

            def run(args):
                proc = subprocess.run(args, capture_output=True, encoding="utf-8", errors="replace", timeout=90)
                self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)

            run([javac, "-encoding", "UTF-8", "-proc:none", "-d", temp,
                 *[JAVA / (f + ".java") for f in sources], *checks])
            for name in CASES:
                with self.subTest(name=name):
                    run([java, "-ea", "-cp", temp, PACKAGE + "." + name, SITES, WAYS])


CASES = {
    "CheckMarch": r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Set;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Week;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Group;
import static org.l2jmobius.gameserver.managers.phantom.PhantomCatacombMarch.Step.*;

public class CheckMarch {
    static final Group G = new Group(10,Set.of(10,11,12));
    static final Week WEEK = new Week(1,1,0,0,0);
    static final List<Integer> ACTORS = List.of(10,12,11);
    static PhantomCatacombMarch begin() {
        var run = new PhantomCatacombMarch(G,WEEK);
        run.validate(true,G,WEEK);
        assert run.reason()==null && run.step(9)==FREE;
        assert !run.arrived(9,MEET) && !run.sent(10,PAY);
        assert run.arrived(10,MEET);
        assert !run.arrived(10,MEET) && !run.request(10,PAY);
        assert run.arrived(11,MEET) && run.arrived(12,MEET);
        assert !run.waiting(10) && run.step(10)==PAY;
        return run;
    }
    static PhantomCatacombMarch shore() {
        var run = begin();
        for (int id:ACTORS) {
            assert run.request(id,PAY) && !run.exitRefused(id) && !run.request(id,PAY);
            assert run.sent(id,PAY) && !run.sent(id,PAY);
            assert run.arrived(id,FLIGHT);
            if(id!=11) assert run.waiting(id) && run.step(id)==FLIGHT && !run.arrived(id,LAND);
        }
        for (int id:ACTORS) assert run.arrived(id,LAND);
        for (int id:ACTORS) assert run.arrived(id,BREATHE);
        for (int id:ACTORS) assert run.step(id)==SWIM && !run.waiting(id);
        return run;
    }
    static PhantomCatacombMarch gate() {
        var run=shore();
        for (int id:ACTORS) assert run.arrived(id,SWIM);
        for (int id:ACTORS) assert run.step(id)==GATE;
        return run;
    }
    static void back(PhantomCatacombMarch run, int id) {
        assert run.step(id)==AIR;
        assert run.arrived(id,AIR) && run.step(id)==BACK;
        assert run.recall(id,false,true,true)==BACK;
        assert run.arrived(id,BACK) && run.step(id)==HOME;
        run.release(id);
        assert run.step(id)==FREE;
    }
    static void leave(PhantomCatacombMarch run,int id) {
        assert run.recall(id,true,false,false)==TO_EXIT;
        assert run.arrived(id,TO_EXIT) && run.step(id)==LEAVE;
        assert run.recall(id,true,false,false)==LEAVE;
        assert !run.exitRefused(id) && run.request(id,LEAVE) && !run.request(id,LEAVE);
        assert run.exitRefused(id) && !run.sent(id,LEAVE) && !run.exitRefused(id);
        assert run.request(id,LEAVE) && run.sent(id,LEAVE) && !run.exitRefused(id);
        assert run.arrived(id,OUT);
        back(run,id);
    }
    public static void main(String[] args) {
        var main=gate();
        for(int id:ACTORS) {
            assert main.request(id,GATE) && !main.request(id,GATE);
            assert main.sent(id,GATE) && main.arrived(id,THROUGH);
            if(id!=11) assert !main.arrived(id,APPROACH);
        }
        for(int id:ACTORS) assert main.arrived(id,APPROACH);
        for(int id:ACTORS) assert main.step(id)==HUNT;
        main.validate(false,G,WEEK);
        for(int id:ACTORS) leave(main,id);

        var refused=gate();
        assert refused.request(10,GATE) && refused.sent(10,GATE);
        assert refused.arrived(10,THROUGH) && refused.step(10)==THROUGH;
        assert refused.step(11)==GATE && refused.request(11,GATE);
        refused.cancel("отказ");
        assert !refused.request(12,GATE);
        leave(refused,10);
        for (int id:List.of(11,12)) {
            assert refused.recall(id,false,false,true)==AIR;
            back(refused,id);
        }

        var week=shore();
        week.validate(true,G,new Week(1,3,2,2,2));
        assert week.reason()!=null;
        assert week.recall(10,false,true,false)==SWIM;
        assert week.arrived(10,SWIM);
        back(week,10);
        assert week.recall(11,false,false,false)==HOME;
        assert week.recall(12,false,false,true)==AIR;
        back(week,12);

        var owner=begin();
        owner.validate(true,new Group(12,Set.of(10,11,12)),WEEK);
        assert !owner.request(10,PAY);
        owner.release(12);
        assert owner.step(12)==FREE && owner.recall(12,true,false,false)==FREE;
        var death=gate();
        death.release(10);
        assert death.reason()!=null;
        assert !death.request(11,GATE);
        assert death.recall(11,false,false,true)==AIR;

        var restore=new PhantomCatacombMarch(G,WEEK);
        restore.resume(10,true,false,false,false);
        restore.resume(11,false,true,true,false);
        restore.resume(12,false,true,false,false);
        leave(restore,10);
        assert restore.step(11)==BACK && restore.step(12)==SWIM;
        assert restore.arrived(11,BACK) && restore.arrived(12,SWIM);
        back(restore,12);
    }
}
""",
    "CheckRooms": r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFight.*;

public class CheckRooms {
    static Point p(int x) { return new Point(x, 0, -50); }
    static Point q(int x, int y) { return new Point(x, y, -50); }
    static final Area FIELD = new Area("A", -62, -28,
        List.of(q(0,-500), q(2000,-500), q(2000,500), q(0,500)),
        List.of(new Mob(1, 54, 4, 250, 2500)));
    static final Room FIRST = new Room(31116, "A"), OTHER = new Room(31116, "B");
    static final Group A = new Group(1, Set.of(1,2)), B = new Group(3, Set.of(3,4));
    static void claims() throws Exception {
        var rooms = new PhantomCatacombRooms(1000);
        var same = new Presence(2, p(200), true);
        var below = new Presence(7, new Point(200,0,-110), true);
        var dead = new Presence(7, p(600), false);
        var away = new Presence(7, p(2030), true);
        var stranger = new Presence(9, p(1000), true);
        assert !PhantomCatacombRooms.occupied(FIELD, A, List.of(same,below,dead,away));
        assert PhantomCatacombRooms.occupied(FIELD, A, List.of(away,stranger));
        assert rooms.take(FIRST,A,true,0)==null;
        var one = rooms.take(FIRST,A,false,0);
        assert one != null && rooms.take(FIRST,B,false,1)==null;
        assert rooms.take(OTHER,new Group(2,Set.of(2,3)),false,2)==null;
        var two = rooms.take(OTHER,B,false,3);
        assert rooms.pass(one,3) && !rooms.pass(two,4);
        rooms.clearPassage(one);
        assert rooms.pass(two,5) && !rooms.pass(one,6);
        assert rooms.renew(one,A,false,800) && !rooms.renew(two,B,true,801);
        assert rooms.pass(one,802);
        assert !rooms.renew(one,new Group(2,Set.of(1,2)),false,803);
        var next = rooms.take(FIRST,A,false,804);
        assert next!=null && !rooms.renew(one,A,false,805);
        rooms.release(one);
        assert rooms.pass(next,806) && !rooms.pass(one,807);
        assert rooms.take(FIRST,B,false,1803)==null;
        var lost = rooms.take(FIRST,B,false,1804);
        assert lost!=null && rooms.pass(lost,1805);
        assert !rooms.renew(lost,new Group(3,Set.of(3)),false,1805);
        var held = rooms.take(FIRST,A,false,2100);
        assert rooms.pass(held,2101);
        assert rooms.change(held,FIRST,false,2102)==null;
        assert rooms.change(held,OTHER,true,2102)==null;
        assert rooms.change(held,new Room(31119,"C"),false,2102)==null;
        var nextRoom = rooms.change(held,OTHER,false,2103);
        assert nextRoom!=null && !rooms.renew(held,A,false,2104);
        var peer = rooms.take(FIRST,B,false,2104);
        assert peer!=null && !rooms.pass(peer,2104) && rooms.pass(nextRoom,2104);
        rooms.release(held);
        assert !rooms.pass(peer,2105);
        rooms.release(nextRoom);
        assert rooms.pass(peer,2106);
        rooms.release(peer);
        Claim first=rooms.choose(FIRST,OTHER,A,2500);
        assert first.room.equals(FIRST);
        assert rooms.choose(FIRST,new Room(31118,"C"),B,2501)==null;
        Claim backup=rooms.choose(FIRST,OTHER,B,2502);
        assert backup.room.equals(OTHER);
        assert rooms.choose(FIRST,OTHER,new Group(5,Set.of(5)),2503)==null;
        assert rooms.pass(first,2503);
        rooms.returning(31116,2720);
        // Разрешение уже выдано группе, оставшимся можно пройти.
        assert rooms.pass(first,2504);
        rooms.clearPassage(first);
        assert !rooms.pass(backup,2505);
        rooms.returning(31116,2700);
        assert !rooms.pass(backup,2710) && rooms.pass(backup,2720);
        rooms.release(backup);
        rooms.returning(31118,3000);
        assert rooms.pass(first,2800);
        rooms.release(first);
        try (var pool=Executors.newFixedThreadPool(2)) {
            for (int i=0;i<500;i++) {
                var latch=new CountDownLatch(1);
                var a=pool.submit(()->{latch.await();return rooms.take(FIRST,A,false,4000);});
                var b=pool.submit(()->{latch.await();return rooms.take(FIRST,B,false,4000);});
                latch.countDown();
                Claim ra=a.get(3,TimeUnit.SECONDS), rb=b.get(3,TimeUnit.SECONDS);
                assert (ra==null) != (rb==null);
                rooms.release(ra);
                rooms.release(rb);
            }
        }
    }
    static final Pace RATE = new Pace();
    static final Member SOLO = new Member(900,1000,300,500,false,false,100,300,RATE);
    static final Member HELP = new Member(680,700,650,700,true,true,100,300,new Pace());
    static final Member TIRED = new Member(680,700,150,700,true,true,100,300,new Pace());
    static final List<Point> TRAIL = List.of(p(-300), p(200), p(600));
    static Enemy mob(int id, int x, int aggro, boolean strong, boolean us) {
        return new Enemy(id,p(x),p(x),aggro,2500,300,us,false,true,strong);
    }
    static Choice choose(List<Enemy> seen, Member... members) {
        return PhantomCatacombFight.choose(FIELD,TRAIL,seen,List.of(members),1);
    }
    static void entrance() {
        // Край зала со стороны входа. Допуск ходьбы 32 не оставляет пешку снаружи.
        var left=PhantomCatacombPlan.edge(FIELD,p(-500),p(1000));
        assert left.x()>32 && left.x()<=64 && left.y()==0 && left.z()==-50;
        assert FIELD.contains(p(left.x()-32));
        var right=PhantomCatacombPlan.edge(FIELD,p(2300),p(1000));
        assert right.x()>=1936 && right.x()<1968 && FIELD.contains(p(right.x()+32));
        var corner=PhantomCatacombPlan.edge(FIELD,q(-500,-1000),p(1000));
        for(int i:new int[]{-32,32})for(int j:new int[]{-32,32}){
            assert FIELD.contains(q(corner.x()+i,corner.y()+j));
        }
        assert corner.distance(q(-500,-1000))<p(1000).distance(q(-500,-1000));
        assert PhantomCatacombPlan.edge(FIELD,p(200),p(1000)).equals(p(1000));

        // Против уже связавшей группу пары хватит времени добить первого и отойти.
        // В расчёте урона остаются оба. При третьем преследователе уходить надо сразу.
        var pace=new Pace();
        pace.sample(1000,1,40,0,200);
        var a=new Member(900,1000,300,500,false,false,100,300,pace);
        var x=mob(101,700,100,false,true);
        var y=mob(102,740,100,false,true);
        var z=mob(103,820,100,false,true);
        var answer=choose(List.of(x,y),a);
        assert answer.act()==Act.ATTACK && answer.count()==2;
        assert choose(List.of(x,y,z),a).act()==Act.WITHDRAW;
        assert choose(List.of(mob(101,700,100,false,false),mob(102,740,100,false,false)),a).act()==Act.WAIT;
    }
    static void choice() {
        var solo = mob(1,800,0,false,false);
        var giant = mob(2,900,0,true,false);
        var pair = mob(3,950,240,false,false);
        var behind = mob(4,-200,60,false,false);
        var foreign = new Enemy(5,p(500),p(500),100,2500,300,false,true,true,false);
        var restless = mob(6,700,120,false,true);
        var distant = new Enemy(7,p(620),p(2200),0,2500,300,false,false,true,false);
        var lower = new Enemy(8,new Point(-180,0,-350),p(-180),180,2500,300,false,false,true,false);
        // До своих вещей можно дотянуться на месте. Под ударом к ним никогда не бежим.
        assert PhantomCatacombFight.collect(FIELD,p(70),p(92),List.of(),true,true);
        assert !PhantomCatacombFight.collect(FIELD,p(70),p(130),List.of(),true,false);
        assert PhantomCatacombFight.collect(FIELD,p(70),p(130),List.of(),false,false);
        assert !PhantomCatacombFight.collect(FIELD,p(70),p(-400),List.of(behind),false,false);
        assert !PhantomCatacombFight.collect(FIELD,p(70),new Point(80,0,-350),List.of(),true,true);
        assert !PhantomCatacombFight.collect(FIELD,new Point(70,0,-350),p(80),List.of(),true,true);
        assert !PhantomCatacombFight.quiet(FIELD,List.of(),List.of());
        assert PhantomCatacombFight.quiet(FIELD,TRAIL,List.of(lower));
        assert !PhantomCatacombFight.quiet(FIELD,TRAIL.reversed(),List.of(behind));
        assert PhantomCatacombFight.quiet(FIELD,TRAIL,List.of(restless));
        var steps = List.of(p(600),p(-450),p(-640));
        assert !PhantomCatacombFight.quiet(FIELD,p(100),steps,1,List.of(behind));
        assert PhantomCatacombFight.quiet(FIELD,p(-490),steps,2,List.of(behind));
        assert !PhantomCatacombFight.quiet(FIELD,p(-490),steps,4,List.of());
        assert !PhantomCatacombFight.quiet(FIELD,new Point(0,0,-350),steps,0,List.of());
        assert choose(List.of(),SOLO).act()==Act.WAIT;
        assert choose(List.of(solo),SOLO).id()==1;
        assert choose(List.of(giant),SOLO).act()==Act.WAIT;
        assert choose(List.of(giant),SOLO,HELP).act()==Act.ATTACK;
        for(int template=21166;template<=21207;template++){
            assert PhantomCatacombFight.groupOnly(template);
            var pairOnly=mob(template,700,100,PhantomCatacombFight.groupOnly(template),false);
            assert choose(List.of(pairOnly),SOLO).act()==Act.WAIT;
            assert choose(List.of(pairOnly),SOLO,HELP).act()==Act.ATTACK;
        }
        assert !PhantomCatacombFight.groupOnly(21165) && !PhantomCatacombFight.groupOnly(21208);
        var rushing=mob(8,700,120,true,true);
        assert choose(List.of(rushing),SOLO).act()==Act.WITHDRAW;
        assert choose(List.of(rushing),SOLO,HELP).act()==Act.ATTACK;
        assert choose(List.of(solo),SOLO,TIRED).act()==Act.REST;
        assert choose(List.of(foreign),SOLO).act()==Act.WAIT;
        assert choose(List.of(solo,behind),SOLO).act()==Act.WAIT;
        assert choose(List.of(distant),SOLO).act()==Act.WAIT;
        assert choose(List.of(solo,lower),SOLO).act()==Act.ATTACK;
        assert choose(List.of(solo,pair),SOLO).id()==3;
        var add = mob(9,880,200,false,false);
        assert choose(List.of(add,pair),SOLO).act()==Act.WAIT;
        assert choose(List.of(restless),SOLO,TIRED).act()==Act.WITHDRAW;
        // Последнему удару осталась единица HP. Одинаковый темп за четыре секунды должен давать одно решение.
        for(double first:new double[]{599,300,1}){
            var known=new Pace();
            var fighter=new Member(900,1000,300,500,false,false,100,300,known);
            known.sample(2000,1,100,0,first);
            known.sample(2000,1,100,0,600-first);
            known.sample(12000,0,0,0,0); // Без выбранной цели длительность боя не растёт.
            assert choose(List.of(restless),fighter).act()==Act.ATTACK : first;
            known.sample(12000,1,0,0,0); // Противник рядом, а урона нет. Запаса на продолжение уже не хватает.
            assert choose(List.of(restless),fighter).act()==Act.WITHDRAW : first;
        }
        RATE.sample(10000,1,50,0,600);
        assert choose(List.of(solo,pair),SOLO).count()==2;
        RATE.sample(1000,1,55,0,100);
        assert choose(List.of(add,pair),SOLO).act()==Act.WAIT;
        var slow = new Member(900,1000,200,400,false,false,15,300,RATE);
        assert choose(List.of(restless),slow).act()==Act.WITHDRAW;
        assert choose(List.of(restless),SOLO).act()==Act.ATTACK;
        HELP.pace().sample(5000,1,60,400,100);
        assert choose(List.of(restless),SOLO,HELP).act()==Act.WITHDRAW;
    }
    public static void main(String[] args) throws Exception {
        claims();
        entrance();
        choice();
        var drops = new PhantomCatacombDrops(FIELD);
        assert !drops.ground(p(1), 70, 1);
        drops.fell(501, new Point(40,0,80), 1);
        assert !drops.recent(2);
        drops.fell(502, p(-280), 1000);
        assert drops.recent(1001) && drops.sweep(502, p(-280), 1001);
        assert !drops.sweep(501, p(-280), 1001) && !drops.sweep(502, p(-250), 1001);
        assert drops.ground(q(-350,70),70,1001);
        assert !drops.ground(q(-351,70),70,1001);
        assert !drops.ground(new Point(-280,0,-100),70,1001);
        drops.fell(502, p(-280), 3500);
        assert drops.ground(p(500),70,15999) && !drops.ground(p(500),70,16000);
        assert !drops.sweep(502,p(-280),16000) && !drops.recent(16000);
        drops.fell(503,p(100),17000);
        assert drops.ground(p(100),70,17000) && !drops.ground(p(-280),70,17000);
    }
}
""",
    "Check": r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.file.Path;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombProvision;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombProvision.*;
public class Check {
    private static int supplies(Passage route, long tick) {
        int checked=0;
        long steady=48000;
        long boost=steady*5;
        long until=400000;
        var ids=List.of(11,12);
        var dry=new Breath(50,steady,steady,0);
        var fresh=new Breath(50,steady,boost,until);
        var safe=new Breath(50,90000,90000,0);
        var a=new Swimmer(11,true,true,fresh,1);
        var b=new Swimmer(12,true,true,safe,0);
        var c=new Swimmer(11,true,true,fresh,0);
        assert PhantomCatacombProvision.ready(ids,List.of(a,b),route,tick,false);
        assert PhantomCatacombProvision.ready(ids,List.of(b,a),route,tick,false);
        assert PhantomCatacombProvision.ready(ids,List.of(b,c),route,tick,true);
        for(var pair:List.of(List.of(a),List.of(a,a),List.of(b,b),List.of(a,b,c),
                List.of(c,b),List.of(a,new Swimmer(13,true,true,safe,1)),
                List.of(a,new Swimmer(12,true,false,safe,0)),List.of(a,new Swimmer(12,false,true,safe,0)),
                List.of(b,new Swimmer(11,true,true,dry,2)))) {
            assert !PhantomCatacombProvision.ready(ids,pair,route,tick,false);
            checked++;
        }
        assert !PhantomCatacombProvision.ready(List.of(11,11),List.of(a,a),route,tick,false);
        assert !PhantomCatacombProvision.ready(List.of(),List.of(),route,tick,false);
        assert PhantomCatacombProvision.home(dry,route.back(),tick,1,boost,until)==Dive.USE;
        assert PhantomCatacombProvision.home(dry,route.back(),tick,0,boost,until)==Dive.STOP;
        assert PhantomCatacombProvision.home(fresh,route.back(),tick,0,boost,until)==Dive.READY;
        var first=PhantomCatacombProvision.outward(dry,route,tick,0,boost,until);
        assert first!=null && first.buy()==2 && first.keep()==1 && first.use();
        assert first.affordable(1100,100,500) && !first.affordable(1099,100,500);
        assert !first.affordable(Long.MAX_VALUE,0,Long.MAX_VALUE);
        assert !first.affordable(1500,0,0) && !first.affordable(1500,-1,500);
        assert PhantomCatacombProvision.outward(safe,route,tick,0,0,0).ready();
        assert PhantomCatacombProvision.outward(dry,route,tick,2,0,until)==null;
        assert PhantomCatacombProvision.outward(dry,route,tick,2,boost,1)==null;
        bad(()->new Order(2,false,1));
        bad(()->new Order(0,true,-1));
        for(double speed:new double[]{0,1,40,50,60,85,150,Double.NaN,Double.POSITIVE_INFINITY}) {
            var in=route.into().budget(speed,tick);
            var out=route.back().budget(speed,tick);
            for(long base:new long[]{48000,54000,60000,90000,in,out}) {
                for(long end:new long[]{0,400000,in,Math.max(0,in-1)}) {
                    var breath=new Breath(speed,base,boost,end);
                    for(long n:new long[]{0,1,2,3,Long.MAX_VALUE}) {
                        var order=PhantomCatacombProvision.outward(breath,route,tick,n,boost,until);
                        final boolean need=base<=in && (boost<=in || end<=in);
                        final int back=base<=out ? 1 : 0;
                        if ((need && (boost<=in || until<=in)) || (back>0 && (boost<=out || until<=out))) {
                            assert order==null;
                        } else {
                            assert order.use()==need && order.keep()==back;
                            assert order.buy()==Math.max(0,(need?1:0)+back-n);
                            assert PhantomCatacombProvision.canUse(order,n)==(need && n>back);
                            assert PhantomCatacombProvision.ready(List.of(11),List.of(new Swimmer(11,true,true,breath,n)),route,tick,false)==order.ready();
                        }
                        checked++;
                    }
                }
            }
        }
        return checked;
    }
    static void bad(Runnable action) {
        try {action.run(); throw new AssertionError("ожидался отказ");}
        catch (IllegalArgumentException expected) {}
    }

    public static void main(String[] args) throws Exception {
        var all = PhantomCatacombs.read(Path.of(args[0]));
        var routes = PhantomCatacombTravel.read(Path.of(args[1]), all);
        assert routes.size()==14;
        var fight = new Week(8,1,1,2,2);
        var win = new Week(8,3,2,1,2);
        var tie = new Week(8,3,0,0,0);
        var dusk = new Visitor(123,1,2);
        var dawn = new Visitor(144,2,2);
        var visitor = new Visitor(145,0,0);
        int tickets=0;
        for (var route: routes) {
            var lines = route.fares();
            var shore = route.shore();
            for (var line: lines) {
                var ticket = PhantomCatacombFare.offer(win,dawn,line.dawn(),shore,lines);
                assert ticket.price()==line.reduced();
                assert ticket.valid(win,dawn,line.dawn(),ticket.price(),shore,lines);
                assert !ticket.valid(win,dawn,line.dawn(),ticket.price()-1,shore,lines);
                assert !ticket.valid(win,dawn,line.dusk(),Long.MAX_VALUE,shore,lines);
                assert !ticket.valid(win,new Visitor(333,2,2),line.dawn(),ticket.price(),shore,lines);
                assert !ticket.valid(new Week(9,3,2,1,2),dawn,line.dawn(),line.price(),shore,lines);
                assert !ticket.valid(fight,dawn,line.dawn(),line.price(),shore,lines);
                assert !ticket.valid(win,dawn,line.dawn(),ticket.price(),route.site().entrance().at(),lines);
                assert PhantomCatacombFare.offer(win,new Visitor(1,2,1),line.dawn(),shore,lines).price()==line.price();
                assert PhantomCatacombFare.offer(new Week(8,3,2,0,0),dawn,line.dawn(),shore,lines).price()==line.price();
                assert PhantomCatacombFare.offer(fight,dusk,line.dusk(),shore,lines).price()==line.price();
                assert PhantomCatacombFare.offer(fight,dawn,line.dawn(),shore,lines).price()==line.price();
                assert PhantomCatacombFare.offer(tie,dusk,line.dusk(),shore,lines)==null;
                assert PhantomCatacombFare.offer(win,dusk,line.dusk(),shore,lines)==null;
                assert PhantomCatacombFare.offer(win,visitor,line.dawn(),shore,lines)==null;
                assert PhantomCatacombFare.offer(new Week(8,2,2,1,2),dawn,line.dawn(),shore,lines)==null;
                if (route.site().entrance().id()==31114 && line.dawn()==31080) {
                    assert ticket.command().endsWith(" 1500") && line.price()==2600;
                }
                tickets++;
            }
        }
        assert tickets==40;
        assert dawn.gate(win,"cata",false) && !dawn.gate(win,"necro",false);
        assert dusk.gate(fight,"cata",false) && !dusk.gate(win,"cata",false);
        assert !dusk.gate(win,"necro",false) && dusk.gate(tie,"necro",false);
        assert !visitor.gate(tie,"necro",false) && visitor.gate(win,"necro",true);
        assert !visitor.gate(fight,"cata",false) && visitor.gate(fight,"cata",true);
        assert !dawn.gate(win,"exit",true) && !dawn.gate(new Week(8,4,2,2,2),"necro",true);
        var a=new Point(0,0,0);var b=new Point(0,200,-20);
        var c=new Point(200,200,-2220); var d=new Point(200,600,-2220);
        var way=new Way(List.of(a,b,c,d),1);
        var back=new Way(List.of(d,c,b,a),1);
        assert way.length()>2800 && way.budget(50,2000)>64000;
        assert way.budget(0,1000)==Long.MAX_VALUE;
        bad(()->new Way(List.of(a,b,new Point(0,200,-2220),d),1));
        bad(()->new Way(List.of(a,b,c,new Point(901,200,-2220)),1));
        var pair=new Passage(way,back);
        System.out.println("Проверок запаса "+supplies(pair,2000));
        var ready=new Breath(50,48000,240000,400000);
        assert ready.enough(way,2000) && ready.potions(pair,2000)==1;
        assert new Breath(50,48000,240000,5000).potions(pair,2000)==2;
        assert new Breath(50,90000,90000,0).potions(pair,2000)==0;
        assert !new Breath(50,48000,64000,400000).enough(way,2000);
        assert !new Breath(0,90000,90000,400000).enough(way,2000);
        System.out.println(routes.size()+" спусков, "+tickets+" направлений");
    }
}
""",
    "CheckStones": r"""
package org.l2jmobius.gameserver.managers.phantom;

public final class CheckStones {
    // Поштучно, от красного к синему, пока цена следующего не превышает остаток.
    static PhantomSealStones visit(long b, long g, long r, long left) {
        long red = 0, green = 0, blue = 0;
        while (red < r && left >= 10) { red++; left -= 10; }
        while (green < g && left >= 5) { green++; left -= 5; }
        while (blue < b && left >= 3) { blue++; left -= 3; }
        return new PhantomSealStones(blue, green, red);
    }

    public static void main(String[] args) {
        for (int b = 0; b <= 9; ++b)
            for (int g = 0; g <= 9; ++g)
                for (int r = 0; r <= 9; ++r) {
                    var bag = new PhantomSealStones(b, g, r);
                    for (int left = -1; left <= bag.score() + 2; ++left) {
                        var part = visit(b, g, r, left);
                        assert bag.contribution(12 + left, 12, 0).equals(part);
                        assert bag.contribution(1000, 0, (long) Integer.MAX_VALUE - left).equals(part);
                        assert bag.minus(part).plus(part).equals(bag);
                    }
                }
        long m = Long.MAX_VALUE;
        var bag = new PhantomSealStones(m, m, m);
        assert bag.contribution(m, 0, 0).equals(new PhantomSealStones(0, 1, 214748364));
        assert bag.contribution(m, m, 0).empty();
        assert bag.contribution(m, -5, 0).empty();
        assert bag.contribution(m, 100, m).empty();
        try { bag.score(); throw new AssertionError(); } catch (ArithmeticException ok) {}
    }
}
""",
    "CheckAccount": r"""
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.*;
import static org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.*;
import static org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Action.*;

public final class CheckAccount {
    private static long value(Balance state){return state.stones().score()+state.purse()+state.owed();}
    private static int rights;
    private static int steps;
    static void same(Step q){
        assert value(q.before())==value(q.after());
        assert q.before().stones().minus(q.give()).equals(q.after().stones());
        assert !q.current(q.visit(),q.after(),50000);
        assert q.give().red()==0 || (q.give().blue()==0 && q.give().green()==0);
        assert q.give().green()==0 || q.give().blue()==0;
        switch(q.action()){
            case CONTRIBUTE -> {assert q.before().purse()==q.after().purse(); assert q.before().score()+q.give().score()==q.after().score();}
            case EXCHANGE -> {assert q.before().score()==q.after().score();assert q.before().purse()+q.give().score()==q.after().purse();}
            case RECEIVE -> {assert q.after().owed()==0;assert q.before().score()==q.after().score();assert q.give().empty();}
        }
        steps++;
    }
    public static void main(String[] args) {
        Balance init=new Balance(new PhantomSealStones(15,10,3),232,1040,49);
        for(int cabal=0;cabal<=2;cabal++)for(int side=1;side<=2;side++)for(int period=0;period<=3;period++)
            for(int winner=0;winner<=2;winner++)for(boolean own:new boolean[]{false,true})for(Action a:Action.values()){
                Visit v=new Visit(111,31114,side,9,period,winner,cabal,1,own);
                Step step=next(v,init,a,10000);
                boolean allowed=own && side==cabal && (a==CONTRIBUTE?period==1:period==3 && cabal==winner);
                assert (step!=null)==allowed;
                rights++;
                if(allowed){
                    assert step.current(v,init,10000);
                    assert !step.current(new Visit(112,31114,side,9,period,winner,cabal,1,own),init,10000);
                    assert !step.current(new Visit(111,31115,side,9,period,winner,cabal,1,own),init,10000);
                    assert !step.current(new Visit(111,31114,side,10,period,winner,cabal,1,own),init,10000);
                    assert !step.current(new Visit(111,31114,side,9,period,winner,cabal,1,false),init,10000);
                    assert !step.current(new Visit(111,31114,side,9,2,winner,cabal,1,true),init,10000);
                    same(step);
                }
            }
        Visit fight=new Visit(1,30,2,14,1,0,2,3,true);
        Visit win=new Visit(1,30,2,14,3,2,2,3,true);
        for(int cap=0;cap<300;cap++){
            Balance state=init;
            Step cmd;
            while((cmd=next(fight,state,CONTRIBUTE,cap))!=null){
                assert cmd.current(fight,state,cap);
                same(cmd);
                state=cmd.after();
                assert state.score()<=cap;
            }
            assert init.stones().minus(state.stones()).equals(init.stones().contribution(cap,init.score(),init.owed()));
            cmd=next(win,state,RECEIVE,cap); same(cmd);
            state=cmd.after();
            assert next(win,state,RECEIVE,cap)==null;
            while((cmd=next(win,state,EXCHANGE,cap))!=null){same(cmd);state=cmd.after();}
            assert state.stones().empty() && state.owed()==0 && state.purse()==value(init);
        }
        Balance full=new Balance(init.stones(),Long.MAX_VALUE,10,1);
        assert next(win,full,RECEIVE,10)==null;
        assert next(win,full,EXCHANGE,10)==null;
        assert next(fight,init,CONTRIBUTE,100).current(fight,init,63)==false;
        System.out.println("Rights "+rights+", checked transfers "+steps+", 300 cycles");
    }
}
""",
    "CheckCounter": r"""
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.concurrent.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.*;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.*;
import static org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Action.*;
import static org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.Result.*;
import static org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.serve;

public final class CheckCounter {
    static final Visit fight=new Visit(45,830,2,21,1,0,2,3,true);
    static final Visit win=new Visit(45,830,2,21,3,2,2,3,true);
    static final Snapshot seed=new Snapshot(fight,new Totals(new Balance(new PhantomSealStones(10,8,3),4,30,0),
            new PhantomSealStones(0,0,3),300),64);
    static class Bank implements Desk {
        volatile Snapshot state=seed;
        int reads,writes,fail;
        boolean frozen,room=true,decline,block;
        CountDownLatch in=new CountDownLatch(1), out=new CountDownLatch(1);
        public Snapshot read(){reads++; return frozen?null:state;}
        public boolean fits(Step step){return room || step.action()==CONTRIBUTE;}
        public boolean post(Snapshot before,Step step,Totals result)throws SQLException {
            if(block){
                in.countDown();
                try{if(!out.await(5,TimeUnit.SECONDS)) throw new AssertionError("no reply");}
                catch(InterruptedException e){throw new AssertionError(e);}
            }
            if(!state.equals(before)||decline)return false;
            if(fail==1)throw new SQLException("before");
            state=new Snapshot(state.visit(),result,state.cap());
            writes++;
            if (fail==2) throw new SQLException("after");
            return true;
        }
        public void uncertain(Step step,Exception reason){frozen=true;}
        void visit(Visit v){state=new Snapshot(v,state.totals(),state.cap());}
        void change(Visit v,long cap){state=new Snapshot(v,state.totals(),cap);}
        Balance wallet(){return state.totals().wallet();}
        Step ask(Action action){return state.preview(action);}
    }
    static void conserved(Bank bank){
        var t=bank.state.totals();var b=t.wallet();
        assert b.purse()+b.owed()+b.stones().score()==134;
        assert t.deposited().score()==b.owed();
        assert t.side()==300+b.score();
    }
    public static void main(String[] args)throws Exception{
        var bank=new Bank();
        var red=bank.ask(CONTRIBUTE);
        int tries=0;
        for(int i=0;i<100;i++){
            assert bank.ask(CONTRIBUTE).equals(red);
            assert bank.ask(RECEIVE)==null && bank.ask(EXCHANGE)==null;
        }
        assert bank.state.equals(seed) && bank.writes==0;
        bank.block=true;
        var first=new FutureTask<Result>(()->serve(bank,red));
        Thread t=new Thread(first);t.start();
        assert bank.in.await(5,TimeUnit.SECONDS);
        var other=new Bank();
        for(int i=0;i<1000;i++) assert serve(other,red)==BUSY;
        assert other.reads==0;
        bank.out.countDown();
        assert first.get(5,TimeUnit.SECONDS)==PAID;
        t.join(5000);assert !t.isAlive();
        bank.block=false;
        assert bank.writes==1 && serve(bank,red)==CHANGED;
        assert bank.state.totals().deposited().equals(new PhantomSealStones(0,0,6));
        assert bank.wallet().score()==30 && bank.wallet().owed()==60 && bank.wallet().purse()==4;
        conserved(bank);
        var green=bank.ask(CONTRIBUTE);var afterRed=bank.state;
        assert green.give().equals(new PhantomSealStones(0,6,0));
        bank.decline=true;
        assert serve(bank,green)==REFUSED && bank.state==afterRed;
        bank.decline=false;
        for(var changed:new Visit[]{
            new Visit(45,831,2,21,1,0,2,3,true),
            new Visit(45,830,2,22,1,0,2,3,true),
            new Visit(45,830,2,21,1,0,2,3,false),
            new Visit(45,830,2,21,1,0,1,3,true),
            new Visit(45,830,2,21,1,0,2,2,true),
            new Visit(44,830,2,21,1,0,2,3,true),win}) {
            bank.visit(changed);tries++;
            assert serve(bank,green)==CHANGED && bank.writes==1;
        }
        bank.change(fight,35);
        assert serve(bank,green)==CHANGED;
        bank.state=afterRed;
        assert serve(bank,green)==PAID && serve(bank,bank.ask(CONTRIBUTE))==PAID;
        assert bank.wallet().score()==63 && bank.ask(CONTRIBUTE)==null;
        conserved(bank);
        bank.visit(win);
        var payment=bank.ask(RECEIVE);
        bank.room=false;
        assert serve(bank,payment)==NO_ROOM && serve(bank,bank.ask(EXCHANGE))==NO_ROOM;
        conserved(bank);
        bank.room=true;
        assert serve(bank,payment)==PAID && serve(bank,payment)==CHANGED;
        assert bank.wallet().purse()==97 && bank.ask(RECEIVE)==null;
        conserved(bank);
        int swaps=0;
        while(bank.ask(EXCHANGE)!=null){
            assert serve(bank,bank.ask(EXCHANGE))==PAID;conserved(bank);swaps++;
        }
        assert swaps==2 && bank.wallet().purse()==134 && bank.wallet().stones().empty();
        for(int i=1;i<=2;i++){
            var broken=new Bank();broken.fail=i;
            assert serve(broken,red)==UNCERTAIN && broken.frozen;
            assert serve(broken,red)==CHANGED && broken.writes==i-1;
            conserved(broken);
        }
        System.out.println("Reads 300, overlaps 1000, changed visits "+tries+", one deposit per colour, reward once, swaps "+swaps+", faults 2");
    }
}
""",
}
