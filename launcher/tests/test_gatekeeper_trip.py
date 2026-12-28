# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Возврат в город по дороге к гейткиперу. Один охотник, один платный перелёт, без сервера."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.guest_stub import with_guests


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def block(text, header):
    start = text.index("\t" + header)
    return text[start:text.index("\n\t}", start) + 3]


def stand(manager, loot):
    methods = [block(manager, header) for header in (
        "private static void travel(", "private static void leaveTown(", "private static void toGatekeeper(", "private static void fly(", "private static boolean flyWithoutWay(",
        "private static void gatekeeper(", "private static void turnToGate(", "private static void payTeleport(", "static boolean payTrip(",
        "static boolean teleportFree(", "private void backToHunt(", "private static void goToTown(",
        "private static void enterTown(", "private static void clearGatekeeper(",
        "private static void leap(", "private static void land(", "private static void arrived(", "private static boolean closedMeanwhile(", "private static boolean newPressure(", "private static boolean pressureGrew(", "private static void walkTo(", "private static void noWalkNearby(",
    )]
    # В боевом тике проверка перегруза идёт до продолжения пути к гейткиперу.
    start = manager.index("\t\t\tif (!red && (hunter.enemyId == 0) && ((now - hunter.lastTown) >= TOWN_COOLDOWN)")
    emergency = manager[start:manager.index("\n\t\t\t}", start) + 5].replace("!red && ", "")  # красный — в test_pk_nature.py
    pressure = block(loot, "public static boolean pressured(int") + block(loot, "public static boolean pressured(Player")
    # Вошёл в мир с полной сумкой: дела раньше перелёта.
    start = manager.index("\t\tif ((hunter.spot == null) && PhantomCompat.isInTown(player) && (bagNeedsTown(")
    loaded = manager[start:manager.index("\n\t\t}", start) + 4]
    return (WORLD.replace("/* переходы */", "\n".join(methods)).replace("/* вход с грузом */", loaded)
            .replace("/* разгрузка */", emergency).replace("/* пороги */", pressure))


class GatekeeperTripTest(unittest.TestCase):
    def test_one_trip_one_fee(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((d / "bin" / exe for d in jdks if (d / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK в runtime или JAVA_HOME")
        source = stand((JAVA / "PhantomHunterManager.java").read_text(encoding="utf-8"),
                       (JAVA / "PhantomHunterLoot.java").read_text(encoding="utf-8"))
        with tempfile.TemporaryDirectory() as folder:
            test = Path(folder) / "PhantomHunterManager.java"
            test.write_bytes(with_guests(source).encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(test)],
                                 timeout=60, capture_output=True, encoding="utf-8", errors="replace")
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            self.assertIn("OK", run.stdout)


WORLD = """
import java.util.*;

class PhantomHunterManager {
    /* переходы */

    static void tick(Hunter hunter, Player player, long now) {
        /* разгрузка */
        if (hunter.gatekeeperSpot != null) gatekeeper(hunter, player, now);
    }
    static boolean cleared(Hunter h) {
        return h.gatekeeperSpot == null && h.gatekeeperAt == null && h.gatekeeperUntil == 0;
    }
    static void interrupted(long balance) {
        var m = new PhantomHunterManager();
        Hunter h = new Hunter();
        Player p = new Player();
        p.adena = balance;
        m.backToHunt(h, p);
        long until = h.gatekeeperUntil;
        assert h.gatekeeperSpot != null && p.fees == 0;
        h.lastTown = until - 120000;
        p.used = 70;
        tick(h, p, until - 60000);
        assert h.phase == Phase.TOWN && p.townTrips == 1;
        boolean cancelled = cleared(h);
        p.used = 40;
        p.near = false;
        m.backToHunt(h, p);
        long after = p.adena;
        tick(h, p, until + 2000);
        System.out.println(balance + " -> " + after + " -> " + p.adena + ", fees=" + p.fees + ", flights=" + p.flights);
        assert cancelled && cleared(h);
        assert p.fees == 1 && p.flights == 1 && p.adena == after && after == balance - 15000;
        assert LOGGER.lines.stream().filter(t -> t.contains("enters town: inventory pressure") && t.contains("slots 70/100")
            && t.contains("weight 30/100") && t.contains("cancelled gatekeeper trip")).count() == 1;
    }
    // Ведёт пачку, которая ходит в город вместе: с набитой сумкой один не уходит.
    static void packed() {
        for (boolean pack : new boolean[] {true, false}) {
            Hunter h = new Hunter();
            h.phase = Phase.HUNT;
            h.gatekeeperSpot = null;
            Player p = new Player();
            p.used = 70;
            PhantomPackTown.pack = pack;
            tick(h, p, 10000000);
            assert (h.phase == Phase.TOWN) == !pack && p.townTrips == (pack ? 0 : 1) : pack;
        }
    }
    static void ordinary(boolean timeout, int level) {
        Hunter h = new Hunter();
        Player p = new Player();
        p.level = level;
        travel(h, p, h.spot);
        long until = h.gatekeeperUntil;
        tick(h, p, until - 5000);
        assert h.gatekeeperSpot == h.spot && p.fees == 0 && p.flights == 0;
        if (!timeout) p.at = h.gatekeeperAt;
        tick(h, p, timeout ? until : until - 1000);
        tick(h, p, until + 5000);
        assert cleared(h) && p.flights == 1 && p.fees == (level > 40 ? 1 : 0);
    }
    static void direct() {
        Player p = new Player();
        Hunter h = new Hunter();
        travel(h, p, h.spot);
        long until = h.gatekeeperUntil;
        p.near = false;
        HuntSpot next = new HuntSpot();
        travel(h, p, next);
        tick(h, p, until + 1000);
        assert cleared(h) && p.fees == 1 && p.flights == 1 && p.at == next.entry;
    }
    // Из города далеко или без пешего пути — к гейткиперу с платой; рядом — ногами. Вне города всё по-прежнему.
    static void onFoot(int from, int to, boolean way, boolean gate, int fees, int flights) {
        path = way; lastWalk = null;
        Player p = new Player();
        p.at = new Location(from,0,0);
        Hunter h = new Hunter();
        h.gatekeeperSpot = null;
        HuntSpot spot = new HuntSpot();
        spot.entry = new Location(to,0,0);
        walkTo(h, p, spot);
        assert (h.gatekeeperSpot == spot) == gate : from + " -> " + to;
        assert (lastWalk == spot) == (way && !gate) : from + " -> " + to;
        if (gate) {
            assert p.fees == 0 && p.flights == 0;
            p.at = h.gatekeeperAt;
            tick(h, p, h.gatekeeperUntil - 1000);
        }
        assert p.fees == fees && p.flights == flights && (flights == 0 || p.at == spot.entry) : p.fees + " " + p.flights;
        path = false;
    }
    // Пути к гейткиперу нет вовсе: одна плата и один перелёт сразу, а не через полторы минуты у берега. Встал в дороге — ждёт срока, как раньше.
    static void noWay(boolean queued, int replans, boolean now) {
        Hunter h = new Hunter();
        Player p = new Player();
        p.at = new Location(-4000,0,0);
        ROUTES.put(p.getObjectId(), new Route(List.of(), 2)); // остался с прошлого захода
        way = queued;
        next = new Route(null, replans);
        travel(h, p, h.spot);
        long until = h.gatekeeperUntil;
        if (queued) {
            assert p.fees == 0 && h.gatekeeperSpot == h.spot;
            way = false;
            tick(h, p, until - 80000);
        }
        assert (p.fees == 1 && p.flights == 1 && cleared(h)) == now : p.fees + " " + p.flights;
        tick(h, p, until + 1000);
        tick(h, p, until + 5000);
        assert p.fees == 1 && p.flights == 1 && cleared(h) : p.fees + " " + p.flights;
        way = true;
        next = null;
        ROUTES.clear();
    }
    // Над гейткипером, но на другом этаже — ещё не дошёл.
    static void upstairs() {
        Hunter h = new Hunter();
        Player p = new Player();
        travel(h, p, h.spot);
        long until = h.gatekeeperUntil;
        p.at = new Location(0,0,1700);
        tick(h, p, until - 5000);
        assert p.fees == 0 && p.flights == 0 && h.gatekeeperSpot == h.spot;
        p.at = new Location(0,0,0);
        tick(h, p, until - 3000);
        assert p.fees == 1 && p.flights == 1;
    }
    // Пока бежал, место закрыли чужие смерти: не платит и не летит, спот выберет заново. Досталось опасным сразу — летит, иначе ходил бы по кругу.
    static void closedOnTheWay() {
        for (boolean reached : new boolean[] {true, false}) {
            Hunter h = new Hunter();
            Player p = new Player();
            travel(h, p, h.spot);
            closed = h.spot;
            if (reached) p.at = h.gatekeeperAt;
            tick(h, p, h.gatekeeperUntil + (reached ? -1000 : 1));
            assert p.fees == 0 && p.flights == 0 && cleared(h) && h.spot == null && h.landedSpot == null : "закрыли в дороге";
            closed = null;
        }
        Hunter h = new Hunter();
        Player p = new Player();
        closed = h.spot;
        travel(h, p, h.spot);
        p.at = h.gatekeeperAt;
        tick(h, p, h.gatekeeperUntil - 1000);
        assert p.fees == 1 && p.flights == 1 && h.landedSpot == h.spot : "других мест не было";
        closed = null;
    }
    static void enters(Hunter hunter, Player player, long now) {
        /* вход с грузом */
        travel(hunter, player, new HuntSpot());
    }
    static void loaded(int used, boolean bag) {
        Hunter h = new Hunter();
        h.spot = null;
        h.phase = Phase.HUNT;
        Player p = new Player();
        p.used = used;
        fullBag = bag;
        enters(h, p, 1000);
        boolean heavy = bag || used >= 50;
        assert (h.phase == Phase.TOWN) == heavy && (h.gatekeeperSpot == null) == heavy && p.fees == 0 : used + " " + bag;
        fullBag = false;
    }
    // Дальний спот вне города: при игроке ждёт на месте и не платит, отошёл — одна плата и один перелёт.
    static void watchedFlight() {
        watcher = true;
        Hunter h = new Hunter();
        h.gatekeeperSpot = null;
        Player p = new Player();
        p.at = new Location(100000,0,0);
        HuntSpot spot = new HuntSpot();
        travel(h, p, spot);
        assert p.fees == 0 && p.flights == 0 && h.leapSince != 0 && h.walkBackUntil != 0;
        watcher = false;
        leap(h, p, spot, h.walkBackUntil + 1);
        assert p.fees == 1 && p.flights == 1 && p.at == spot.entry && h.leapSince == 0 && !h.leapPays;
    }
    // HunterTownRoads: дорогу считает другой поток. Пока ответа нет — стоит; есть дорога — ногами и бесплатно; нет или не дождался — к гейткиперу и одна плата.
    static void townRoad(String answer) {
        PhantomHuntersConfig.HUNTER_TOWN_ROADS = true;
        lastWalk = null; PhantomTownRoads.asked = null;
        Player p = new Player();
        Hunter h = new Hunter();
        h.gatekeeperSpot = null;
        h.spot.entry = new Location(10500,0,0);
        PhantomTownRoads.known = answer.equals("known");
        new PhantomHunterManager().backToHunt(h, p);
        if (!answer.equals("known")) {
            var asked = PhantomTownRoads.asked;
            long until = h.gatekeeperUntil;
            assert h.gatekeeperSpot == h.spot && h.gatekeeperAt == null && h.road == asked;
            tick(h, p, until - 1000);
            assert h.road == asked && p.fees == 0 && lastWalk == null : "ответа ещё нет";
            if (answer.equals("bag")) {
                p.used = 70;
                h.lastTown = until - 120000;
                tick(h, p, until - 900);
                assert asked.isCancelled() && cleared(h) && h.road == null && p.townTrips == 1 && p.fees == 0;
                PhantomHuntersConfig.HUNTER_TOWN_ROADS = false;
                return;
            }
            if (answer.equals("road")) asked.complete(List.of(new Location(10000,0,0)));
            if (answer.equals("none")) asked.complete(null);
            tick(h, p, answer.equals("late") ? until : until - 900);
            assert h.road == null && asked.isDone();
        }
        boolean walks = answer.equals("road");
        assert (lastWalk == h.spot) == walks && (h.gatekeeperSpot == h.spot && h.gatekeeperAt != null) == !walks : answer;
        if (!walks) {
            p.at = h.gatekeeperAt;
            tick(h, p, h.gatekeeperUntil - 1000);
        }
        assert cleared(h) && p.fees == (walks ? 0 : 1) && p.flights == (walks ? 0 : 1) : answer;
        // Дальше 12000 не спрашивает.
        PhantomTownRoads.asked = null;
        HuntSpot far = new HuntSpot();
        travel(h, new Player(), far);
        assert PhantomTownRoads.asked == null && h.gatekeeperAt != null;
        PhantomHuntersConfig.HUNTER_TOWN_ROADS = false;
    }
    // Вышел из города ногами и не дошёл: перелёт с места платный, один раз. Дошёл или вернулся в город — долга нет.
    static void leftTown() {
        for (boolean both : new boolean[] {false, true}) {
            Hunter h = new Hunter();
            h.gatekeeperSpot = null;
            h.leftTown = true;
            h.leapPays = both;
            Player p = new Player();
            p.at = new Location(20000,0,0);
            leap(h, p, h.spot, 1000);
            assert p.fees == 1 && p.flights == 1 && !h.leftTown : p.fees;
            leap(h, p, h.spot, 2000);
            assert p.fees == 1 && p.flights == 2 : "дальше — как все";
        }
        Hunter h = new Hunter();
        h.leftTown = true;
        enterTown(h, new Player(), 1000, "test");
        assert !h.leftTown;
        LOGGER.lines.clear();
    }
    public static void main(String[] args) {
        leftTown();
        for (String answer : new String[] {"road", "none", "late", "known", "bag"}) townRoad(answer);
        LOGGER.lines.clear();
        watchedFlight();
        closedOnTheWay();
        noWay(false, 0, true);
        noWay(true, 0, true);
        noWay(false, 2, false);
        upstairs();
        loaded(10, false);
        loaded(70, false);
        loaded(10, true);
        onFoot(2076, 2076 + 8000, true, true, 1, 1);
        onFoot(2076, 2076 + 8000, false, true, 1, 1);
        onFoot(2076, 2076 + 3000, true, false, 0, 0);
        onFoot(2076, 2076 + 3000, false, true, 1, 1);
        onFoot(20000, 28000, true, false, 0, 0);
        onFoot(20000, 28000, false, false, 0, 1);
        interrupted(args.length == 0 ? 100000 : Long.parseLong(args[0]));
        packed();
        ordinary(false, 58);
        ordinary(true, 58);
        ordinary(false, 40);
        direct();
        System.out.println("OK");
    }

    static final int TOWN_COOLDOWN=60000, TOWN_SOFT_COOLDOWN=600000, GATEKEEPER_TIMEOUT=90000, GATEKEEPER_REACH=150;
    static final int WALK_RANGE=6000, WALK_TRAVEL=12000, WALK_BACK_TIMEOUT=30000;
    static final int[] WALK_TURNS = {0};
    static boolean inDanger(Player p){return false;}
    static long walkTime(int d){return 1000;}
    static void stop(Player p){}
    static boolean shy(Hunter h,long now){return false;}
    static boolean outgrown(HuntSpot s,int level,boolean shy,Object t){return false;}
    static class PhantomHardSpots {static boolean avoid(Player p,HuntSpot s,long now){return false;}}
    // Ключ HunterRealFares выключен: одна цена, как раньше. Настоящие цены — test_real_fares.
    static class PhantomFares {static boolean enabled(){return false;} static boolean pay(Player p,Location to){throw new AssertionError();} static long ticket(Player p,Location to){return 15000;} static long haul(long before,long got,int level){return got;} static boolean borrow(Player p,Location to){return false;}}
    static boolean sellTrip(Hunter h,Player p,Location to){return false;}
    static void broke(Hunter h,Player p,HuntSpot s,long now){throw new AssertionError();}
    static boolean returns(Hunter h,Player p,HuntSpot s,long now){return true;}
    static HuntSpot questSpot(Hunter h,Player p,HuntSpot s){return null;}
    static class PhantomScarcity {static boolean leaves(Player p,HuntSpot s){return false;}}
    static void closeStore(Hunter h,Player p){}
    static boolean path;
    static HuntSpot lastWalk;
    static boolean startWalk(Hunter h,Player p,HuntSpot s,boolean nearby){if(path)lastWalk=s; return path;}
    static boolean setOut(Hunter h,Player p,HuntSpot s,List<Location> way,boolean town){assert town; lastWalk=s; return true;}
    static final long ROAD_WAIT=20000;
    static class PhantomTownRoads {
        static java.util.concurrent.CompletableFuture<List<Location>> asked;
        static boolean known;
        static java.util.concurrent.CompletableFuture<List<Location>> ask(Player p,HuntSpot s){return asked = known ? null : new java.util.concurrent.CompletableFuture<>();}
        static int length(int x,int y,List<Location> way){return 0;}
    }
    static HuntSpot nearestSpot(Player p,HuntSpot avoid){return null;}
    static final int MOVE_STEP=1500, LEAP_SEEN=2500;
    static final long LEAP_RETRY=15000, LEAP_WAIT=180000;
    static class PhantomLandings {static void landed(HuntSpot s,boolean pack,long now){}}
    static void rememberPack(Hunter h,Player p,HuntSpot s){}
    static HuntSpot closed;
    static boolean toGuest(Hunter h,Player p){return false;}
    static class PhantomPackTown {static boolean pack; static boolean handles(Player p){return pack;}}
    static class PhantomPacks {static boolean avoid(Player p,HuntSpot s){return s==closed;} static boolean counted(Player p){return true;}}
    static class PhantomTrouble {static void noWay(Player p,Location to,String spot){}}
    // Рядом с перелётом стоит игрок.
    static boolean watcher;
    static class PhantomDetour {static void haltWalk(Player p){}}
    static class PhantomNear {static boolean watched(Location at,int range){return watcher;}}
    record Route(List<Location> points, int replans) {}
    static final Map<Integer, Route> ROUTES = new HashMap<>();
    static boolean way = true, fullBag;
    static Route next;
    static boolean bagNeedsTown(Hunter h,Player p){return fullBag;}
    static boolean runRoute(Player p,Location l,Hunter... h){
        assert !ROUTES.containsKey(p.getObjectId()) || ROUTES.get(p.getObjectId()) == next : "старый маршрут";
        if(!way && next!=null)ROUTES.put(p.getObjectId(),next);
        return way;
    }
    static void runTo(Player p,Location l,int... angle){}
    static class PhantomGates {
        static Npc nearest(Player p){return p.near ? new Npc() : null;}
        static Location stand(Player p,Npc npc){return new Location(npc.x,npc.y,npc.z);}
        static boolean sameFloor(Player p,Location at){return Math.abs(p.at.z-at.z)<=200;}
    }
    enum ItemProcessType {FEE}
    static final int ESCAPE_SCROLL=736;
    enum TeleportWhereType {TOWN}
    enum Phase {TOWN,HUNT}
    static class PlayerConfig {static int MAX_FREE_TELEPORT_LEVEL=40;}
    static class PhantomHuntersConfig {static long HUNTER_TELEPORT_FEE=15000; static boolean HUNTER_TOWN_ROADS;}
    static class LOGGER {
        static final List<String> lines = new ArrayList<>();
        static void info(String text){lines.add(text); System.out.println(text);}
    }
    static void redBroken(Hunter h, Player p, HuntSpot s, long now) { }
    static void finishDetour(Hunter h,Player p,long now){throw new AssertionError();}
    static class Hunter {
        boolean questWalk;
        long lastAdena;
        Object detour;
        long red; final Map<HuntSpot,Long> noWay=new HashMap<>(); long haul=-1, earned, earnedInTown; final Map<Integer,Integer> unsold=new HashMap<>();
        Object shopping;
        HuntSpot gatekeeperSpot, landedSpot, spot=new HuntSpot();
        boolean gatekeeperRisky;
        Location gatekeeperAt;
        Phase phase=Phase.TOWN;
        long gatekeeperUntil, walkBackUntil, leapSince, lastActive, phaseUntil, lastTown, eventStandUntil, spotSince, spotExp;
        double walkLastDistance;
        int enemyId, walkTurn, eventNpcId, recruiterId, roams, walkFails;
        int slotsAfterTown;
        long loadAfterTown;
        long landedAt; boolean landedPack, leapPays, storeTrip, choresDone, recruitArrived, needBuff;
        Object shop;
        List<Location> walkRoute=List.of();
        boolean leftTown;
        java.util.concurrent.CompletableFuture<List<Location>> road;
    }
    static class Location {
        int x,y,z;
        Location(int a,int b,int c){x=a;y=b;z=c;}
        int getX(){return x;}
        int getY(){return y;}
        int getZ(){return z;}
    }
    static class Npc extends Location {
        Npc(){super(0,0,0);}
        String getName(){return "Gate";}
    }
    static class HuntSpot {
        Location entry = new Location(28502,0,0);
        String name = "Field";
        int min=50,max=60,radius=500;
    }
    static class Player {
        Location at=new Location(2076,0,0);
        boolean near=true;
        int fees, townTrips, flights, used, level=58;
        long adena=100000;
        String getName(){return "Hunter";}
        int getObjectId(){return 7;}
        int getLevel(){return level;}
        int getX(){return at.x;}
        int getY(){return at.y;}
        long getAdena(){return adena;}
        Location getLocation(){return at;}
        long getExp(){return 0;}
        Player getInventory(){return this;}
        int getNonQuestSize(){return used;}
        int getInventoryLimit(){return 100;}
        int getCurrentLoad(){return 30;}
        int getMaxLoad(){return 100;}
        double calculateDistance2D(Location to){return Math.hypot(at.x-to.x,at.y-to.y);}
        void setRunning(){}
        boolean isMoving(){return false;}
        boolean isSitting(){return false;}
        boolean isInOlympiadMode(){return false;}
        boolean isInDuel(){return false;}
        Player getTarget(){return null;}
        boolean isPlayable(){return false;}
        void standUp(){}
        boolean isInParty(){return false;}
        void teleToLocation(Location where,boolean random) {
            at=where;
            if(at.x<0)townTrips++; else flights++;
        }
    }
    static class PhantomCompat {
        static boolean isInTown(Player p){return p.at.x<10000;}
        static boolean reduceAdena(Player p,ItemProcessType type,long fee,Player other,boolean notify){
            assert fee<=p.adena && fee>0;
            p.adena-=fee;
            p.fees++;
            return true;
        }
    }
    static class PhantomHunterLoot {
        /* пороги */
        static boolean hasHumanParty(Player p){return false;}
    }
    static class PhantomWorldTime {static long natural(Player p){return p.getExp();}}
    static class PhantomEnchantMarket {static void leftTown(Player p){}}
    static class PhantomHunterOutfit {static long price(int item){return 400;}static boolean sellForTrip(Player p,Map<Integer,Integer> unsold,long need){return false;} static void clearMana(Player p){}}
    static class Rnd {static int get(int a,int b){return a;}}
    static class MapRegionData {
        static MapRegionData getInstance(){return new MapRegionData();}
        Location getTeleToLocation(Player p,TeleportWhereType t){return new Location(-11621,0,0);}
    }
    static class AutoUseTaskManager {
        static AutoUseTaskManager getInstance(){return new AutoUseTaskManager();}
        void stopAutoUseTask(Player p){}
    }
    static class GeoEngine {
        static GeoEngine getInstance(){return new GeoEngine();}
        int getHeight(int x,int y,int z){return z;}
    }
}
"""
