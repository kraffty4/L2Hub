"""Застрявшая пешка не улетает на спот на глазах у игрока: ждёт, пробует снова и через три минуты всё же улетает."""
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


class PawnLeap(unittest.TestCase):
    def test_leap(self):
        run_java(self, WORLD.replace("METHOD", method("HunterManager", "private static void leap(") + method("HunterManager", "private static void land(") + method("HunterManager", "private static void arrived(")))

    def test_every_way_home_waits(self):
        """Застрял, не дойти ногами, унесло далеко — все три идут через leap; ожидание ведёт поводок и сбрасывает новый спот."""
        leash = method("HunterManager", "private void leash(")
        walk = method("HunterManager", "private static void walkTo(") + method("HunterManager", "private static void noWalkNearby(")
        self.assertEqual(leash.count("leap(hunter, player, spot, now);"), 3)
        self.assertEqual(walk.count("leap(hunter, player, spot, now);"), 1)
        for body in (leash, walk):
            self.assertNotIn("teleToLocation", body)
        self.assertIn("hunter.leapSince = 0;", walk)
        self.assertLess(leash.index("if (hunter.leapSince != 0)"), leash.index("PhantomTrouble.stuck("))
        # Дальний перелёт с места — тоже; в городе у гейткипера и без него — как раньше, сразу.
        travel = method("HunterManager", "private static void toGatekeeper(")
        self.assertIn("hunter.leapPays = true;\n\t\t\tleap(hunter, player, spot, System.currentTimeMillis());", travel.replace("\r\n", "\n"))
        # Новое решение, возвращение и смерть начинают ожидание заново.
        for signature in ("private static void moveToSpot(", "private void backToHunt(", "private void died("):
            self.assertIn("hunter.leapSince = 0;", method("HunterManager", signature), signature)


if __name__ == "__main__":
    unittest.main()
