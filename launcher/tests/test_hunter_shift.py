# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Смена персонажа и память охотника. Исполняем инициализацию после spawn и регистрацию смертей."""
import unittest

try:
    from .test_party_roles import body, method, run_java
except ImportError:
    from test_party_roles import body, method, run_java


class HunterShiftTest(unittest.TestCase):
    def test_return(self):
        src = body("PhantomHunterManager")
        spawn = method(src, "private void spawn(Hunter hunter, long now)")
        start = spawn[spawn.index("hunter.level = player.getLevel();"):spawn.index("PhantomNear.getInstance().drop(player);")]
        clear = method(src, "private static void clearGatekeeper(")
        clear += method(src, "private static void clearJourney(") + method(src, "private static void forgetRoad(")
        run_java(self, "Check", SHIFT.replace("// CLEAR", clear).replace("// SPAWN", start))

    def test_deaths_without_strategy(self):
        src = body("PhantomHunterManager")
        died = method(src, "private void died(")
        register = died[died.index("hunter.deadSince = now;"):died.index("hunter.lastDeath = now;")]
        prune = method(src, "private static int deathsHour(")
        run_java(self, "Check", DEATHS.replace("// REGISTER", register).replace("// PRUNE", prune))


SHIFT = r"""
import java.util.*;
import java.util.concurrent.*;
class Check {
    enum Phase { HUNT, TOWN }
    static class Player {
        int getObjectId(){return 7;} int getLevel(){return 1;} boolean isSpawnProtected(){return true;}
    }
    static class Retreat {void reset(){}}
    static class Hunter {
        int level=78,enemyId=5,eventNpcId=6,walkFails=3,walkRouteIndex=3,walkReplans=1,recruiterId=7;
        /** Обход к мобу: прошлый вход в мир и его забывает. */ static class Around {boolean kept=true;void forget(Player p){kept=false;}} final Around around=new Around();
        long walkRetryAt=5,redWaitUntil=5,deadSince=5,walkBackUntil=5,gatekeeperUntil=5,shopUntil=5,eventStandUntil=5,leapSince=5;
        boolean entryProtected,needBuff,storeOpen=true,leftTown=true,storeTrip=true,leapPays=true,walkTown=true;
        Object guestSpot=1,redFrom=1,redFly=1,redPlan=1,spot=1,gatekeeperSpot=1,gatekeeperAt=1,detour=1,walkRoute=1,shop=1,shopping=1,townTask=1,packSpot=1,earnSpot=1;
        Object townStop=new Object();
        Retreat retreat=new Retreat();
        Phase phase=Phase.TOWN;
        CompletableFuture<Object> road=new CompletableFuture<>(),redLeg=new CompletableFuture<>();
        Deque<Object> redRoad=new ArrayDeque<>(List.of(1));
    }
    static final Map<Integer,Object> ROUTES=new HashMap<>();
    // CLEAR
    static void enter(Hunter hunter, Player player) {
        // SPAWN
    }
    public static void main(String[] args){
        Player p=new Player();
        for(boolean road:new boolean[]{false,true}){
            Hunter h=new Hunter();
            if(!road) {h.detour=null;h.road=null;}
            var pending=h.road;var leg=h.redLeg;
            Object reservation=h.townStop;
            ROUTES.put(7,1);ROUTES.put(8,2);
            enter(h,p);
            assert h.level==1 && h.spot==null && h.phase==Phase.HUNT;
            assert h.gatekeeperSpot==null && h.gatekeeperAt==null && h.gatekeeperUntil==0:"stale flight";
            assert h.road==null && h.detour==null && (pending==null||pending.isCancelled()):"old road";
            assert h.redRoad.isEmpty() && leg.isCancelled() && h.redPlan==null && h.walkRetryAt==0;
            assert h.guestSpot==null && h.packSpot==null && h.earnSpot==null && h.recruiterId==0;
            assert !h.around.kept && h.walkBackUntil==0 && h.walkRoute==null && !h.leftTown && !h.leapPays:"old walk";
            assert h.shop==null && h.shopping==null && h.townTask==null && h.eventNpcId==0:"old shop";
            assert h.townStop==reservation:"townStop.finish must release the reservation";
            assert !ROUTES.containsKey(7) && ROUTES.containsKey(8);
        }
    }
}
"""

DEATHS = r"""
import java.util.*;
class Check {
    static class Hunter {long deadSince;final Deque<Long> deaths=new ArrayDeque<>();}
    // PRUNE
    static void recordDeath(Hunter hunter,long now){
        // REGISTER
    }
    public static void main(String[] args){
        Hunter h=new Hunter();
        for (int i=1;i<=240;i++) recordDeath(h,i*600000L);
        assert h.deaths.size()==7:"records after 40 hours: "+h.deaths.size();
        assert h.deaths.getFirst()==234*600000L;
        recordDeath(h,240*600000L+3600001L);
        assert h.deaths.size()==1;
    }
}
"""
