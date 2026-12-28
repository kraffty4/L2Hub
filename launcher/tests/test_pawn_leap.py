# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Повторы перелёта и приглашение на охоту. Такты ожидания проверяет test_hunter_path_states."""
import unittest

if __package__:
    from .test_hunter_market_chat import method, run_java
else:
    from test_hunter_market_chat import method, run_java

WORLD = """
import java.util.*;
class Check {
    static final int LEAP_SEEN = 2500; static final long LEAP_RETRY = 15000, LEAP_WAIT = 180000;
    static class Log { void info(String s) { log.add(s); } }
    static final Log LOGGER = new Log();
    static final List<String> log = new ArrayList<>();
    record Location(int x) {}
    static class HuntSpot { String name = "Spot"; Location entry = new Location(9000); }
    static void redBroken(Hunter h, Player p, HuntSpot s, long now) { }
    static class Hunter { long red; HuntSpot spot; long leapSince, walkBackUntil, landedAt; boolean leapPays, landedPack, leftTown; HuntSpot landedSpot; }
    static int paid;
    static boolean payTrip(Player p, Location to) { paid++; return true; }
    static void broke(Hunter h, Player p, HuntSpot s, long now) { throw new AssertionError(); }
    static class PhantomPacks { static boolean counted(Player p) { return true; } }
    static class PhantomLandings { static int landed, packs; static void landed(HuntSpot s, boolean pack, long now) { if (pack) packs++; else landed++; } }
    static class Player { int x; boolean party; boolean isInParty() { return party; } String getName() { return "Pawn"; } Location getLocation() { return new Location(x); } void teleToLocation(Location to, boolean random) { x = to.x(); leaps++; } }
    static class PhantomHunterManager {}
    static class PhantomDetour { static void haltWalk(Player p) {} }
    static class PhantomNear { static boolean watched(Location at, int range) { return live != null && Math.abs(live - at.x()) < range; } }
    static Integer live; static int leaps;
    static void stop(Player p) {}
    static void clearGatekeeper(Hunter h) {}
METHOD
    public static void main(String[] args) {
        final HuntSpot spot = new HuntSpot();
        // Никого рядом — сразу.
        Hunter h = new Hunter(); Player p = new Player();
        leap(h, p, spot, 1000); assert leaps == 1 && p.x == 9000 && h.leapSince == 0 && h.walkBackUntil == 0;
        // Игрок у пешки: ждёт; отошёл — улетел.
        h = new Hunter(); p = new Player(); live = 500;
        for (long now = 1000; now < 100000; now += 15000) { leap(h, p, spot, now); assert leaps == 1 && h.walkBackUntil == now + LEAP_RETRY : now; }
        live = 30000; leap(h, p, spot, 100000); assert leaps == 2 && h.leapSince == 0;
        // Игрок стоит на самом споте — тоже ждёт.
        h = new Hunter(); p = new Player(); live = 9100;
        leap(h, p, spot, 1000); assert leaps == 2 && h.leapSince == 1000;
        // И не дольше трёх минут; в журнале одна строка на ожидание.
        leap(h, p, spot, 1000 + LEAP_WAIT - 1); assert leaps == 2;
        leap(h, p, spot, 1000 + LEAP_WAIT); assert leaps == 3 && h.leapSince == 0;
        assert log.size() == 2 : log;
        // Прилёт засчитан месту и пешке: по этому счёту закрываются места, где гибнут сразу.
        assert PhantomLandings.landed == 3 && h.landedAt == 1000 + LEAP_WAIT && h.landedSpot == spot;
        // Прилёт с пати идёт в счёт пачек, а не одиночек.
        p.party = true; live = null; h.leapSince = 0; leaps--; leap(h, p, spot, 900000); assert PhantomLandings.landed == 3 && PhantomLandings.packs == 1 && h.landedPack && h.landedSpot == spot;
        // Платный перелёт списывает один раз — в момент полёта, а не ожидания.
        h = new Hunter(); h.leapPays = true; p = new Player(); live = 500;
        leap(h, p, spot, 1000); leap(h, p, spot, 16000); assert paid == 0 && h.leapPays;
        live = null; leap(h, p, spot, 31000); assert paid == 1 && !h.leapPays && leaps == 4;
    }
}
"""


SHARE = r"""
import java.util.*;
class Check {
    static final long INVITE_GAP=600000, INVITE_WAIT=600000;
    static final double SPOT_MARGIN=1.3;
    static final java.util.logging.Logger LOGGER=java.util.logging.Logger.getLogger("test");
    record Player(int getObjectId,int x) {
        double calculateDistance2D(int at){return Math.abs(x-at);}
        boolean isInParty(){return false;} Object getParty(){return null;} String getName(){return "pawn";}
    }
    static class HuntSpot {int entry=30000,radius=1000,min=15,max=19;String name="spot";}
    static class HuntSpotData {
        static HuntSpotData getInstance(){return new HuntSpotData();}
        List<HuntSpot> getSpots(){return List.of();}
    }
    static class Choice {String arg="", thought=""; void result(boolean ok,String why){assert ok;}}
    static class PhantomRelations {static Check getInstance(){return instance;}}
    static class PhantomSpeech {static String format(String s,Object... args){return String.format(s,args);}}
    static class PhantomText {static String spotName(String s){return s;}}
    static class PhantomCompanionManager {static void whisper(Player p, Player o,String s){messages++;}}
    static class FakePlayerBrain {static StringBuilder field(StringBuilder b,String key,String v){return b.append(v);}}
    record Invite(Choice choice,int playerId,HuntSpot spot,long until){}
    final Map<Integer,Long> _inviteNext=new HashMap<>();
    final Map<Integer,Invite> _invites=new HashMap<>();
    boolean shared(Player p,Player o,long now){return false;}
    boolean isEnemy(Player p,Player o){return false;}
    void shareNow(Player p,Player o,long now){shares++;}
    void say(Player p,Choice c){}
    static int messages, shares;
    static final Check instance=new Check();
    static final Player viewer=new Player(2,0);
    Player find(Player p,String arg){return viewer;}
    METHODS
    public static void main(String[] args) {
        var spot=new HuntSpot();
        var here=new Player(1,28700);
        var away=new Player(1,0);
        var options=List.of(viewer);
        var choice=new Choice();
        assert instance.shareChoices(away,spot,options,1)==null : "наш спот — пока лишь цель";
        assert instance.shareChoices(here,spot,options,2)!=null;
        // Пока думал, ушёл с места. Старый ответ не шлёт приглашения, не отнимает и попытку.
        assert instance.share(away,spot,choice,3)!=null;
        assert messages==0 && shares==0 && instance._invites.isEmpty() && instance._inviteNext.isEmpty();
        assert instance.share(here,spot,choice,4)==null;
        assert messages==1 && instance._invites.size()==1;
        spot.entry=0;
        assert instance.share(away,spot,choice,5)==null && shares==1;
    }
}
"""


class PawnLeap(unittest.TestCase):
    def test_share_from_current_spot(self):
        run_java(self, SHARE.replace("METHODS", "".join(method("Near", head) for head in (
            "static HuntSpot spotOf(", "String shareChoices(", "String share("))))

    def test_leap(self):
        run_java(self, WORLD.replace("METHOD", method("HunterManager", "private static void leap(") + method("HunterManager", "private static void land(") + method("HunterManager", "private static void arrived(")))

    def test_every_way_home_waits(self):
        """Застрял, не дойти ногами, унесло далеко — все три идут через leap; ожидание ведёт поводок и сбрасывает новый спот."""
        leash = method("HunterManager", "private void leash(")
        walk = method("HunterManager", "private static void walkTo(") + method("HunterManager", "private static void noWalkNearby(")
        retry = method("HunterManager", "private static void retryLeap(")
        self.assertEqual((leash + retry).count("leap(hunter, player, spot, now);"), 3)
        self.assertEqual(walk.count("leap(hunter, player, spot, now);"), 1)
        for body in (leash, retry, walk):
            self.assertNotIn("teleToLocation", body)
        self.assertIn("hunter.leapSince = 0;", walk)
        self.assertLess(leash.index("waitingForLeap(hunter)"), leash.index("walkLeft("))
        # Дальний перелёт с места — тоже; в городе у гейткипера и без него — как раньше, сразу.
        travel = method("HunterManager", "private static void toGatekeeper(")
        self.assertIn("hunter.leapPays = true;\n\t\t\tleap(hunter, player, spot, System.currentTimeMillis());", travel.replace("\r\n", "\n"))
        # Новое решение, возвращение и смерть начинают ожидание заново.
        for signature in ("private static void moveToSpot(", "private void backToHunt(", "private void died("):
            self.assertIn("hunter.leapSince = 0;", method("HunterManager", signature), signature)


if __name__ == "__main__":
    unittest.main()
