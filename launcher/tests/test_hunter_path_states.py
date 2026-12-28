# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящий поиск PhantomPath и переходы менеджера. Карта, время и мир подставные."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import modes


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"


def stand():
    paths = (JAVA / "PhantomSpotPaths.java").read_text(encoding="utf8")
    path = (JAVA / "PhantomPath.java").read_text(encoding="utf8")
    manager = (JAVA / "PhantomHunterManager.java").read_text(encoding="utf8")
    blocks = []
    for signature in ("private static boolean startWalk(", "private static PhantomSpotPaths.Way spotWay(", "private static void finishDetour(", "private static boolean setOut(", "private static PhantomPath.Result replan(", "private static void followRoute(",
                      "private static void failWalk(", "private static void pauseWalk(", "private static void retryWalk(",
                      "private static void walkStep(", "private static final class Route",
                      "private static boolean runRoute(", "private static List<Location> findRoute(",
                      "private static boolean waitingForLeap(", "private static void retryLeap(",
                      "private void leash(", "private static void leap(", "private static void land(", "private static void arrived(", "private static double walkLeft(", "private static boolean roadAttacked(",
                      "private static boolean roadPause(", "private static boolean backToRoad(", "private static Monster spotMonster("):
        begin = manager.index("\t" + signature)
        blocks.append(manager[begin:manager.index("\n\t}", begin) + 3])
    # Развилка общего тика: пауза ради своих, бег или бой.
    begin = manager.index("\t\tfinal boolean road = hunter.leftTown")
    end = manager.index("\n\t\t}", manager.index("leash(hunter, player, now);", begin)) + 4
    blocks.append("\tstatic String tick(Check me, Hunter hunter, Player player, long now) { ways = null; me.step(hunter, player, now); return ways; }\n\tvoid step(Hunter hunter, Player player, long now)\n\t{\n"
                  + manager[begin:end].replace("hunter.lastActive = now;", 'hunter.lastActive = now;\n\t\t\tways = "ждёт";').replace("leash(hunter, player, now);", 'leash(hunter, player, now);\n\t\t\tways = "бежит";') + '\n\t\tways = "дерётся";\n\t}')
    # Место смерти в дороге.
    begin = manager.index("\t\t\t\tif (hunter.leftTown && (hunter.walkBackUntil != 0))\n\t\t\t\t{", manager.index("private void died("))
    first = manager[manager.index("\t\tif (hunter.deadSince == 0)", manager.index("private void died(")):]
    first = first[:first.index("\n\t\t}")]
    # Что ещё первый тик смерти делает с дорогой: любая правка этих полей попадёт в проверку сама.
    touched = re.findall(r"^\t\t\t(hunter\.(?:left|leap|walk)\w+ = .*;)$", first, re.M)
    blocks.append("\tstatic void dies(Hunter hunter, Player player)\n\t{\n" + manager[begin:manager.index("\n\t\t\t\t}", begin) + 6] + "\n" + "\n".join(touched) + "\n\t}")
    # Живой тик помнит, в пати ли он.
    alive, = re.findall(r"^\t\thunter\.deadSince = 0;\n(\t\thunter\.leftPack = .*;)$", manager, re.M)
    blocks.append("\tstatic void lives(Hunter hunter, Player player)\n\t{\n" + alive + "\n\t}")
    def methods(file, *signatures):
        text = (JAVA / ("Phantom" + file + ".java")).read_text(encoding="utf8")
        return "\n".join(text[i:text.index("\n\t}", i) + 3] for i in (text.index("\t" + s) for s in signatures))

    return (WORLD.replace("/* методы */", "\n".join(blocks))
            .replace("/* остановка */", methods("Detour", "static void haltWalk(", "static void halt("))
            .replace("/* жест */", methods("Gestures", "boolean farewell(", "boolean holds("))
            + paths[paths.index("final class PhantomSpotPaths"):]
            + path[path.index("public final class PhantomPath"):].replace("public final class", "final class", 1))


class HunterPathStatesTest(unittest.TestCase):
    def test_another_party_ends_the_road(self):
        """Ушёл в чужую пати или в рейд — долга за перелёт и «пришёл из города» больше нет."""
        manager = (JAVA / "PhantomHunterManager.java").read_text(encoding="utf8")
        for head in ("public void joinedParty(", "void raidStarts(", "void prepareForRaid(", "void prepareClanInvite("):
            body = manager[manager.index("\t" + head):]
            self.assertIn("hunter.leftTown = false;", body[:body.index("\n\t}")], head)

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
import java.util.logging.*;
import java.util.concurrent.*;

class Check {
    static void redBroken(Hunter h, Player p, HuntSpot s, long now) { }
    static final Logger LOGGER = Logger.getLogger("test");
    static final int WALK_RANGE=6000, ROUTE_REPLANS=3, ROUTE_REACH=150, WALK_PROGRESS_MIN=300;
    static final int[] WALK_TURNS={0,40,-40};
    static final int WALK_PROGRESS_CHECK=30000, IDLE_ROAM=45000, ROAMS_BEFORE_SWITCH=3;
    static int changes, probes;
    static final int MOVE_STEP=1500;
    static final Map<Integer,Route> ROUTES=new HashMap<>();
    static boolean waitForGate(Hunter gate,Player p){return false;}
    static void questShun(Hunter h,long now){}
    static void goToSpot(Hunter h,Player p,HuntSpot s){changes++;}
    static HuntSpot nearestSpot(Player p,HuntSpot s){return null;}
    static void walkTo(Hunter h,Player p,HuntSpot s){}
    static boolean runRoute(Player p,Location l){probes++;return true;}
    static void runTo(Player p,Location t,int... angle){p.runs++;}
    static void goToTown(Hunter h, Player p, long now, String why){p.towns++;}
    static void stop(Player p){}
    static final long ROAD_WAIT = 20000;
    static void clearGatekeeper(Hunter h){h.gatekeeperSpot=null; h.detour=null; h.gatekeeperUntil=0;}
    static int nearby, fresh;
    static void noWalkNearby(Hunter h,Player p,HuntSpot s,long now){nearby++;}
    static void travel(Hunter h,Player p,HuntSpot s){fresh++;}
    static int gates;
    static void toGatekeeper(Hunter h,Player p,HuntSpot s,boolean town){gates++;}
    static int paid;
    static String ways;
    static final long TICK=2000, ROAD_FIGHT=300000;
    static final int ROAD_DANGER=2000;
    static boolean fight;
    static boolean inDanger(Player p){return fight;}
    static boolean partyAttacked(Player p,int range){assert range==ROAD_DANGER; return fight;}
    static boolean payTrip(Player p,Location to){paid++;return true;}
    static void broke(Hunter h,Player p,HuntSpot s,long now){throw new AssertionError();}
    static final int LEAP_SEEN=2500; static final long LEAP_RETRY=15000, LEAP_WAIT=180000;
    static int walkTime(int distance){return 90000;}
    /* методы */

    // Дорога из города в обход: сперва прочь от спота, потом к нему.
    static Hunter out(Player p) {
        Hunter h=new Hunter();
        h.spot.entry=new Location(8000,0,0);
        assert setOut(h,p,h.spot,new ArrayList<>(List.of(new Location(-3000,0,0),new Location(-3000,9000,0),new Location(8000,0,0))),true);
        return h;
    }
    static void roads(Check m) {
        paid=0;
        // Идёт прочь от спота, но по дороге: время продлевается по остатку пути, а не по прямой.
        Player p=new Player();
        Hunter h=out(p);
        long start=h.walkProgressAt;
        p.x=-2000;
        m.leash(h,p,start+80000);
        assert h.walkBackUntil>=start+110000 : h.walkBackUntil-start;
        m.leash(h,p,start+100000);
        assert h.walkTown && p.teleports==0 && h.walkReplans==0;

        // Бой в дороге время не тратит, но не дольше пяти минут.
        p=new Player();
        h=out(p);
        long until=h.walkBackUntil, now=h.walkProgressAt;
        fight=true;
        assert tick(m,h,p,now).equals("дерётся") && h.walkBackUntil==until+TICK && h.walkProgressAt==now;
        for (int i=0;i<1000;i++) tick(m,h,p,now);
        assert h.walkBackUntil==until+ROAD_FIGHT : h.walkBackUntil-until;
        fight=false;
        assert tick(m,h,p,now).equals("бежит");

        // Время вышло: назад на дорогу, трижды. Потом перелёт — с платой: из города он вышел даром.
        PhantomTownRoads.rest=List.of(new Location(-3000,9000,0),new Location(8000,0,0));
        for (int i=1;i<=ROUTE_REPLANS;i++) {
            m.leash(h,p,h.walkBackUntil+1);
            assert h.walkReplans==i && h.walkRoute==PhantomTownRoads.rest && h.walkBackUntil>0 && p.teleports==0 : i;
        }
        h.walkFails=1;
        m.leash(h,p,h.walkBackUntil+1);
        assert p.teleports==1 && paid==1 && !h.leftTown;
        PhantomTownRoads.rest=null;

        // Дошёл: прибытие засчитано месту, как прилёт. Обычный поход не считается.
        int landed=PhantomLandings.landed;
        p=new Player();
        h=out(p);
        p.x=8000;
        m.leash(h,p,h.walkProgressAt+1000);
        assert PhantomLandings.landed==landed+1 && h.landedSpot==h.spot && h.landedAt!=0 && !h.leftTown && h.walkBackUntil==0 && p.teleports==0;
        m.leash(h,p,h.walkProgressAt+2000);
        assert PhantomLandings.landed==landed+1;
        h=new Hunter();
        p=new Player();
        assert startWalk(h,p,h.spot,false);
        p.x=2000;
        m.leash(h,p,1);
        assert PhantomLandings.landed==landed+1 && h.landedSpot==null;

        // Погиб в дороге — место запомнено, с тем, с кем вышел; на споте — нет.
        p=new Player();
        lives(h=out(p),p);
        p.party=true; // пачку собрал уже в дороге
        lives(h,p);
        p.party=false; // к разбору смерти пати уже распущена
        p.x=-1000;
        dies(h,p);
        assert PhantomTownRoads.graves.equals(List.of("-1000 true")) : PhantomTownRoads.graves;
        // Подняли на месте: дорога та же, и правила те же. Пачка разошлась, погиб снова — уже один.
        lives(h,p);
        p.x=-1500;
        dies(h,p);
        assert PhantomTownRoads.graves.equals(List.of("-1000 true","-1500 false")) : PhantomTownRoads.graves;
        p.party=true;
        fight=true;
        int still=p.moves;
        assert tick(m,h,p,h.walkProgressAt).equals("дерётся");
        m.leash(h,p,h.walkProgressAt);
        assert p.moves==still : "поднялся и убежал от своих";
        fight=false;
        paid=0;
        failWalk(h,h.walkProgressAt);
        h.walkFails=1;
        m.leash(h,p,h.walkProgressAt+1000);
        assert p.teleports==1 && paid==1 : "после реса перелёт тот же, платный";
        // На споте смерть — не дорога.
        h=out(p);
        h.walkBackUntil=0;
        dies(h,p);
        assert PhantomTownRoads.graves.size()==2;

        // Пачка: бьют отставшего — ведущий не бежит, а дерётся; отстали, лежат или без маны — стоит, и время стоит.
        p=new Player();
        p.party=true;
        h=out(p);
        now=h.walkProgressAt;
        fight=true;
        int moves=p.moves;
        assert tick(m,h,p,now).equals("дерётся");
        m.leash(h,p,now);
        assert p.moves==moves : "убежал от своих";
        fight=false;
        for (int why=0;why<3;why++) {
            PhantomPartyLead.road=why==0; PhantomPartyMind.holds=why==1; PhantomPartyMind.lags=why==2;
            until=h.walkBackUntil;
            p.moving=true;
            assert tick(m,h,p,now).equals("ждёт") && !p.moving && p.moves==moves && h.walkBackUntil==until+TICK : why;
        }
        PhantomPartyMind.lags=false;
        assert tick(m,h,p,now).equals("бежит") && p.moves==moves+1 && h.walkReplans==0 : "пошёл дальше к той же точке";
        // Не из города — как раньше: смотрит только на себя.
        h=new Hunter();
        p=new Player();
        p.party=true;
        PhantomPartyLead.road=true;
        assert startWalk(h,p,h.spot,false) && tick(m,h,p,1).equals("бежит");
        PhantomPartyLead.road=false;
        // Живой ещё едет на место: на споте его ждут, в дороге — нет.
        PhantomPartyLead.waits=true;
        p=new Player();
        p.party=true;
        h=out(p);
        assert tick(m,h,p,h.walkProgressAt).equals("бежит");
        PhantomPartyLead.waits=false;
    }

    static void detours() throws Exception {
        var p = new Player();
        var h = new Hunter();
        HuntSpot s = h.spot;
        s.entry = new Location(2600,0,0);
        var w=spotWay(p,s);
        for(var state:List.of(PhantomPath.State.READY, PhantomPath.State.TEMPORARY, PhantomPath.State.EMPTY))
            assert PhantomSpotPaths.ask(w,state,0,false)==null;
        assert PhantomSpotPaths.ask(w,PhantomPath.State.NO_PATH,1,false)==null;
        GeoEngine.corner=true;
        GeoEngine.release=new CountDownLatch(1);
        assert startWalk(h,p,s,true) && h.walkRoute==null && h.detour!=null;
        var ticket=h.detour;
        var second=PhantomSpotPaths.ask(w,PhantomPath.State.NO_PATH,0,false);
        assert second.result()==ticket.result() && !second.nearby();
        finishDetour(h,p,1);
        assert h.detour!=null && nearby==0 && p.moves==0;
        GeoEngine.release.countDown();
        var wide=ticket.result().get(5,TimeUnit.SECONDS);
        assert GeoEngine.worker && wide.state()==PhantomPath.State.READY && wide.expanded()<=30000;
        var cached=PhantomSpotPaths.ask(w,PhantomPath.State.NO_PATH,0,true);
        assert cached.result()==ticket.result() && ticket.points().get(0)!=cached.points().get(0);
        finishDetour(h,p,2);
        assert h.detour==null && h.gatekeeperSpot==null && h.walkRoute!=null && p.moves==1 && nearby==0;
        assert h.walkRoute.stream().anyMatch(q -> Math.abs(q.getY())>3400);
        assert startWalk(h,p,s,false);
        p.x=72;
        finishDetour(h,p,3);
        assert fresh==1 && p.moves==1 : "устаревший старт";
        p.x=0;
        assert startWalk(h,p,s,false);
        h.spot=new HuntSpot();
        finishDetour(h,p,4);
        assert fresh==1 && p.moves==1 : "другой спот";
        GeoEngine.corner=false;
        h.spot=s;
        h.gatekeeperSpot=s;
        h.gatekeeperUntil=8;
        var late=new CompletableFuture<PhantomPath.Result>();
        h.detour=new PhantomSpotPaths.Ticket(w,false,late);
        finishDetour(h,p,8);
        assert h.detour==null && h.gatekeeperSpot==null && gates==1 && p.moves==1;
        late.complete(wide);
        assert !late.isCancelled() && p.moves==1 : "просроченный ответ не двигает пешку";
        gates=0;
        assert PhantomPath.wide(0,0,0,2000,0,900,500).state()!=PhantomPath.State.READY : "вход этажом выше";
        h=new Hunter();
        p=new Player();
        s=h.spot;
        assert startWalk(h,p,s,false) && h.detour==null && p.moves==1;
        for(int mode=0;mode<3;mode++){
            p.combat=mode==0; p.attacking=mode==1; p.casting=mode==2;
            long now=h.walkBackUntil+1;
            new Check().leash(h,p,now);
            assert h.walkBackUntil==now+WALK_PROGRESS_CHECK && h.walkFails==0 && p.teleports==0 && h.walkRoute!=null;
        }
        p.casting=false;
        new Check().leash(h,p,h.walkBackUntil+1);
        assert p.teleports==1 : "бой окончен, стоять вечно нельзя";
    }

    static void watchedDeparture(boolean states) {
        PhantomHuntersConfig.HUNTER_PATH_STATES = states;
        long t=900000;
        int before=paid;
        var me=new Check();
        var h=new Hunter();
        var p=new Player();
        // Дальняя цель после выхода из пати. Зритель у старта, нет ни маршрута, ни повода бежать.
        h.spot.entry=new Location(30000,0,0);
        h.leapPays=true;
        PhantomNear.viewer=0;
        leap(h,p,h.spot,t);
        me.leash(h,p,t+TICK);
        assert p.runs==0 && p.moves==0 && p.teleports==0 && paid==before : "ожидание стало пешей дорогой";
        assert h.leapSince==t && h.walkBackUntil==t+LEAP_RETRY;
        // Даже если от старой дороги остались поворот, большой запас и стрелка к прошлой цели.
        h.walkProgressDistance=60000;
        h.walkProgressAt=t-WALK_PROGRESS_CHECK;
        h.walkRoute=List.of(new Location(9000,0,0));
        h.walkLastDistance=15000;
        p.moving=true;
        assert tick(me,h,p,t+2*TICK).equals("бежит");
        assert !p.moving && p.runs==0 && p.moves==0 && h.walkBackUntil==t+LEAP_RETRY : "продлил таймер по старой дороге";
        fight=true;
        assert tick(me,h,p,t+LEAP_RETRY).equals("дерётся");
        me.leash(h,p,t+LEAP_RETRY);
        fight=false;
        p.casting=true;
        me.leash(h,p,t+LEAP_RETRY);
        p.casting=false;
        assert p.waves==0 && p.towns==0 && p.teleports==0;
        // Всё ещё смотрят. Показали жест, после паузы ушли в город. Билет гейткипера не куплен.
        assert tick(me,h,p,t+LEAP_RETRY).equals("бежит");
        assert p.waves==1 && p.towns==0 && p.moves==0 && p.runs==0;
        assert PhantomGestures.getInstance().holds(p,t+LEAP_RETRY+TICK);
        assert !PhantomGestures.getInstance().holds(p,t+LEAP_RETRY+2*TICK);
        tick(me,h,p,t+LEAP_RETRY+2*TICK);
        assert p.waves==1 && p.towns==1 && p.teleports==0 && paid==before;
        assert h.leapSince==0 && h.walkBackUntil==0 && !h.leapPays && h.walkRoute==null;
        // Зритель уходит до повтора. Выполнен ровно один платный перелёт.
        h=new Hunter(); p=new Player();
        h.spot.entry=new Location(30000,0,0);
        h.leapPays=true;
        p.moving=true;
        leap(h,p,h.spot,t);
        assert !p.moving : "не остановил прежний бег";
        PhantomNear.viewer=null;
        tick(me,h,p,t+LEAP_RETRY-1);
        assert paid==before && p.runs==0 && p.moves==0;
        tick(me,h,p,t+LEAP_RETRY);
        assert paid==before+1 && p.teleports==1 && !h.leapPays && p.towns==0 && h.walkBackUntil==0;
        // Смотрят на пункт назначения или провожают ведущего пати. Прогресс и повторы не отодвигают предел.
        for (boolean party : new boolean[]{false,true}) {
            h=new Hunter(); p=new Player();
            h.spot.entry=new Location(30000,0,0);
            p.party=party;
            PhantomNear.viewer=party?0:30000;
            leap(h,p,h.spot,t);
            for(long now=t+TICK;now<t+LEAP_WAIT;now+=TICK) {
                tick(me,h,p,now);
                assert h.leapSince==t && p.runs==0 && p.moves==0 && p.teleports==0 && p.towns==0 && p.waves==0;
            }
            tick(me,h,p,t+LEAP_WAIT);
            assert p.teleports==1 && h.walkBackUntil==0 && h.leapSince==0;
        }
        // Подопечного игрока в город за его счёт не отправляем.
        p=new Player(); h=new Hunter(); h.guest=true;
        h.spot.entry=new Location(30000,0,0);
        PhantomNear.viewer=0;
        leap(h,p,h.spot,t);
        tick(me,h,p,t+LEAP_RETRY);
        assert h.leapSince==t && p.waves==0 && p.towns==0 && p.moves==0 && p.runs==0;
        PhantomNear.viewer=null;
        tick(me,h,p,t+LEAP_RETRY*2);
        assert p.teleports==1 && p.towns==0 && h.walkBackUntil==0;
        // Жеста нет — без лишней паузы. Если уже в городе, идёт к гейткиперу.
        PhantomHuntersConfig.HUNTER_GESTURES=false;
        int gateCount=gates;
        for(boolean inTown : new boolean[]{true,false}) {
            p=new Player(); h=new Hunter();
            h.spot.entry=new Location(30000,0,0);
            PhantomNear.viewer=0;
            PhantomCompat.town=inTown;
            p.moving=p.attacking=true;
            leap(h,p,h.spot,t);
            assert p.moving : "остановил сближение в бою";
            p.attacking=false;
            tick(me,h,p,t+LEAP_RETRY);
            assert !p.moving && p.waves==0 && p.teleports==0 && gates==gateCount+1 && p.towns==(inTown?0:1);
        }
        gates=gateCount;
        PhantomHuntersConfig.HUNTER_GESTURES=true;
        // Привели на место до повтора. Перелёт больше не нужен.
        p=new Player(); h=new Hunter();
        PhantomNear.viewer=0;
        leap(h,p,h.spot,t);
        p.x=h.spot.entry.getX();
        me.leash(h,p,t+TICK);
        assert p.teleports==0 && p.towns==0 && h.walkBackUntil==0 && h.leapSince==0;
        PhantomNear.viewer=null;
        paid=before;
    }
    public static void main(String[] args) throws Exception {
        watchedDeparture(true);
        watchedDeparture(false);
        detours();
        var m = new Check();
        var h = new Hunter();
        var p = new Player();
        HuntSpot s = h.spot;
        GeoEngine.wall = true;
        assert PhantomPath.plan(0,0,0,2000,0,0,0,0).state()==PhantomPath.State.NO_PATH;
        assert PhantomPath.find(0,0,0,2000,0,0,0,0)==null;
        assert startWalk(h,p,s,true) && h.detour!=null;
        assert h.detour.result().get(5,TimeUnit.SECONDS).state()==PhantomPath.State.NO_PATH;
        finishDetour(h,p,1);
        assert nearby==1 && h.walkBackUntil==0 && h.detour==null;
        PhantomCompat.town=true;
        assert !startWalk(h,p,s,false) && h.detour==null;
        PhantomCompat.town=false;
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
        assert startWalk(h,p,s,false) && !h.walkRoute.isEmpty();
        walkStep(h,p,s,2000);
        assert h.walkReplans==1 && h.walkRetryAt==0; // прежняя немедленная попытка

        PhantomHuntersConfig.HUNTER_PATH_STATES = true;
        // Синтетическое окно больше обычного перегона, чтобы достичь настоящего потолка A*.
        HuntSpot far=new HuntSpot();
        far.entry=new Location(19200,19200,0);
        GeoEngine.wallX=18000;
        assert PhantomPath.plan(0,0,0,19200,19200,0,far.radius,0).state()==PhantomPath.State.TEMPORARY;
        assert !startWalk(h,p,far,false) && h.walkRetryAt==0 && h.walkBackUntil==0;
        GeoEngine.wallX=Integer.MAX_VALUE;
        assert startWalk(h,p,far,false);
        pauseWalk(h,100);
        GeoEngine.wallX=18000;
        retryWalk(h,p,far,4100);
        assert h.walkReplans==1 && h.walkRetryAt==0 && h.walkRoute==null && h.walkBackUntil==1;
        GeoEngine.wallX=Integer.MAX_VALUE;

        assert startWalk(h,p,s,false);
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
        assert startWalk(h,p,s,false);
        pauseWalk(h,100);
        assert h.walkRetryAt==4100;
        GeoEngine.wall=true;
        retryWalk(h,p,s,4100);
        GeoEngine.wall=false;
        retryWalk(h,p,s,12100);
        assert h.walkRetryAt==0 && h.walkReplans==2 && !h.walkRoute.isEmpty();
        assert p.teleports==1;

        // Застрял, не выйдя из города: к гейткиперу с платой, а не перелёт с места. Без ключа — как раньше.
        PhantomCompat.town=true;
        for (boolean roads : new boolean[] {false, true}) {
            PhantomHuntersConfig.HUNTER_TOWN_ROADS=roads;
            h.walkFails=1;
            h.walkBackUntil=1;
            m.leash(h,p,wake+100000);
            assert gates==(roads?1:0) && p.teleports==2;
        }
        PhantomHuntersConfig.HUNTER_TOWN_ROADS=PhantomCompat.town=false;

        // Встал посреди дороги из города: назад на неё, а не новый поиск до спота. Обычный поход ищет заново.
        List<Location> road=List.of(new Location(500,0,0),new Location(1000,0,0),new Location(1000,5000,0),new Location(2000,0,0));
        assert setOut(h,p,s,road,true) && h.walkTown;
        assert replan(h,p,s).points().equals(PhantomTownRoads.rest) && PhantomTownRoads.from==0;
        PhantomTownRoads.rest=null;
        assert replan(h,p,s).points().size()==2 : "на дорогу не выйти";
        PhantomTownRoads.rest=road;
        assert startWalk(h,p,s,false) && !h.walkTown && replan(h,p,s).points()!=road;

        PhantomTownRoads.rest=null;
        roads(m);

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
class PhantomPartyLead{static boolean waits,road; static boolean waits(Player p){return waits;} static boolean waitsOnRoad(Player p){return road;}}
class PhantomPartyMind{static boolean holds,lags; static boolean holds(Player p,long now){return holds;} static boolean waitsForPack(Player p,Player o,long now){return lags;}}
class PhantomHuntersConfig {static boolean HUNTER_PATH_STATES, HUNTER_TOWN_ROADS, HUNTER_GESTURES=true;}
class PhantomRoutes { // своя проверка — test_route_memory.py
    static List<Location> instead(int... way){return null;}
    static void follow(Player p,List<Location> way){}
    static void stuck(Player p){}
}
class PhantomHunterManager {}
class PhantomTownRoads { // своя проверка — test_town_roads.py
    static List<Location> rest=List.of(new Location(7,7,7)); static int from=-1;
    static final List<String> graves=new ArrayList<>();
    static void died(int x,int y,int z,int level,boolean pack){graves.add(x+" "+pack);}
    static int left(int x,int y,List<Location> road,int index){
        double sum=0;
        for(Location at:road.subList(index,road.size())){sum+=Math.hypot(at.getX()-x,at.getY()-y); x=at.getX(); y=at.getY();}
        return (int)sum;
    }
    static List<Location> resume(int x,int y,int z,List<Location> road,int index){from=index; return rest;}
}
class PhantomPacks { static boolean counted(Player p){ return true; } }
class PhantomLandings { static int landed; static void landed(HuntSpot s, boolean pack, long now){landed++;} }
class PhantomTrouble { static void stuck(Player p, Location l, String s){} static void noWay(Player p, Location l, String s){} }
class PhantomNear { static Integer viewer; static boolean watched(Location l,int r){return viewer!=null && Math.abs(viewer-l.getX())<=r;} }
class PhantomGestures {
    static final PhantomGestures instance=new PhantomGestures();
    static PhantomGestures getInstance(){return instance;}
    static final long HOLD=3000; static final int GREETING=2;
    final Map<Integer,Long> _holdUntil=new HashMap<>();
    boolean counts(Player p){return true;}
    boolean busy(Player p){return p.casting || p.combat;}
    Player nearestLive(Player p){return PhantomNear.viewer==null?null:new Player();}
    void face(Player p,Player viewer){assert !p.moving;}
    void send(Player p,int id,String why,Player viewer){assert id==GREETING;p.waves++;}
    /* жест */
}
class PhantomDetour {
    /* остановка */
    void arrived(Player p) { } void leads(Location at) { }
}
class Hunter { final PhantomDetour around = new PhantomDetour();
    HuntSpot spot=new HuntSpot(),emptySpot;long red;boolean redMove;final Map<HuntSpot,Long> noWay=new HashMap<>();
    List<Location> walkRoute;
    long walkProgressAt, walkRetryAt, walkBackUntil, lastActive, emptySince, leapSince, wavedForLeap;
    boolean guest;
    boolean leapPays, landedPack, walkTown, leftTown, leftPack; long walkFought; long landedAt; HuntSpot landedSpot;
    double walkProgressDistance, walkLastDistance;
    long gatekeeperUntil; HuntSpot gatekeeperSpot; PhantomSpotPaths.Ticket detour;
    int walkFails, walkTurn, walkReplans, walkRouteIndex, roams;
}
record Location(int getX,int getY,int getZ){}
class HuntSpot {
    Location entry=new Location(2000,0,0);
    int radius=500,min=60,max=62;
    String name="area";
}
enum Intention { IDLE, ACTIVE, ATTACK, MOVE_TO }
class WorldObject {
    int x;
    int getX(){return x;} int getY(){return 0;} int getZ(){return 0;}
    Location getLocation(){return new Location(x,0,0);}
    double calculateDistance2D(Location p){return Math.abs(x-p.getX());}
    double calculateDistance2D(WorldObject p){return Math.abs(x-p.x);}
}
class Player extends WorldObject {
    boolean rooted, party, moving, combat, casting, attacking; int teleports, moves, runs, towns, waves;
    boolean isAutoPlaying(){return false;}
    void stopMove(Location at){moving=false;}
    int getLevel(){return 60;}
    int getObjectId(){return 1;}
    int getInstanceId(){return 0;}
    boolean isMovementDisabled(){return rooted;}
    boolean isAttackingNow(){return attacking;}
    boolean isCastingNow(){return casting;}
    boolean isInCombat(){return combat;}
    boolean isMoving(){return moving;} Intention getIntention(){return attacking?Intention.ATTACK:moving?Intention.MOVE_TO:Intention.ACTIVE;}
    void setIntentionActive(){assert !moving;}
    String getName(){return "";}
    WorldObject getTarget(){return null;}
    void setTarget(WorldObject obj){}
    Player getAI(){return this;}
    void setIntentionMoveTo(Location l){moves++;}
    void setRunning(){}
    void teleToLocation(Location l,boolean b){teleports++;}
    boolean isInParty(){return party;}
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
    static boolean wall,door,corner;
    static volatile boolean worker;
    static CountDownLatch release;
    static int wallX=Integer.MAX_VALUE;
    static GeoEngine getInstance(){return new GeoEngine();}
    boolean hasGeo(int x,int y){return true;}
    int getHeight(int x,int y,int z){return 0;}
}
class PhantomCompat {
    static boolean town;
    static boolean isInTown(Player p){return town;}
    static boolean canMoveToTarget(GeoEngine g,int... points){
        if (GeoEngine.corner){
            if (Math.abs(points[4])>3100){
                if (!Thread.currentThread().getName().equals("PhantomSpotPaths")) throw new AssertionError("поиск попал на тик");
                GeoEngine.worker=true;
                try { if(!GeoEngine.release.await(5,TimeUnit.SECONDS))throw new AssertionError("тик ждёт поиск"); }
                catch(InterruptedException e){throw new AssertionError(e);}
            }
            if(points[0]<1000 && points[3]>=1000 && Math.abs(points[4])<=3400)return false;
        }
        if(GeoEngine.door && points[0]<1000 && points[3]>=1000)return points[1]==48 && points[4]==48;
        return !GeoEngine.wall && points[3]<GeoEngine.wallX;
    }
}
"""
