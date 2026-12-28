# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Походы пешек в Камалоку, Rift и на эпика (docs/PHANTOMS.md, 4.226): кто ведёт, сколько мест живым, кого не пустят. Настоящий код, мир — заглушки."""
import re
from pathlib import Path
import unittest

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]
CHRONICLES = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")
IMPORTS = "import java.util.concurrent.*;\nimport java.util.function.*;\n"


def body(name):
    return "\n".join(line for line in source(name).splitlines() if not line.startswith(("package ", "import ")))


class Trips(unittest.TestCase):
    def test_model(self):
        """Чистые решения: замена ведущего, состав, места живым, откат зала."""
        run_java(self, IMPORTS + MODEL + body("TripModel"))

    def test_lead(self):
        """Настоящий PhantomTrip: ведущий лёг, пропал, выкинут; живой ведёт пати; лежат все."""
        run_java(self, IMPORTS + LEAD + body("Trip") + body("TripModel"))

    def test_kamaloka(self):
        """Кто зал сегодня закрыл или вышел за уровни, выходит из пати один, остальных скрипт пускает."""
        code = "".join(method("Kamaloka", x) for x in ("private boolean enter(", "private static String refusal("))
        run_java(self, IMPORTS + ENTER.replace("//CODE", code))

    def test_wiring(self):
        for name in ("Kamaloka", "Rift"):
            text = source(name)
            self.assertIn("PhantomTrip.lead(run.leaderId, run.members, run.players, run.down,", text)
            check = method(name, "synchronized void check(")
            self.assertEqual(check.count("keepLeader(run, now)"), 2, "и на сборе, и внутри")
            self.assertIn("PhantomTrip.release(run.leaderId, run.members, _justLeft)", method(name, "private void release("))
            # Живых в своей пати зовут словами, «хил есть» — только когда он есть.
            self.assertNotIn("isInParty()", method(name, "private static List<Player> livePlayersFor("))
            self.assertIn("выйдите из неё и вступайте по одному", method(name, "private static void callPlayers("))
            self.assertRegex(text, r"PhantomTrip\.healed\(leader\) \? GATHER_SHOUTS\[.*\] : GATHER_NO_HEALER")
            self.assertNotIn("хил", re.search(r"WHISPER_LINES =\n\t\{(.*?)\n\t\}", text, re.S)[1])
        # Из Rift сначала выводят, потом расходятся: без пати комната живых уже не отпустит.
        release = method("Rift", "private void release(")
        self.assertLess(release.index("PhantomCompat::riftExit"), release.index("PhantomTrip.release("))
        for cid in CHRONICLES:
            self.assertIn("static void riftExit(Player player)", source("Compat", cid))
        # Откаты живых читает база: до замка и не в общем тике.
        self.assertNotIn("synchronized", method("Kamaloka", "String join(").split("{")[0])
        self.assertIn("ThreadPool.execute(() -> call(run, live))", method("Kamaloka", "synchronized void control("))
        call = method("Kamaloka", "private void call(")
        self.assertLess(call.index("closedUntil("), call.index("synchronized (this)"))
        # Живой лекарь в рейде — лекарь.
        self.assertIn("return PhantomTrip.healer(player);", method("Raid", "private static boolean isHealer("))
        self.assertIn("raid.players", method("Raid", "private static Admission admission("))

    def test_halls(self):
        """Зал, его шаблон и слова: списки одной длины, у каждой реплики есть английская строка."""
        text = source("Kamaloka")
        halls, templates = (re.search(name + r" =\n\t\{\n\t\t([\d, ]+)\n", text)[1].split(", ") for name in ("HALL_LEVELS", "HALL_TEMPLATES"))
        self.assertEqual(len(halls), len(templates))
        english = source("Speech")
        for name in ("Kamaloka", "Rift", "Trip"):
            code = source(name)
            lines = set(re.findall(r'^\t\t"([^"\n]*[а-я][^"\n]*)",?$', code, re.M))
            lines |= set(re.findall(r'(?:String \w+ = |partySay\([^\n]*?|hunterShout\(\w+, |PhantomSpeech\.format\([^"\n]*)"([^"\n]*[а-я][^"\n]*)"', code))
            self.assertTrue(lines)
            for line in lines:
                self.assertIn(f'EN.put("{line}"', english)


MODEL = r"""
class Check {
    record P(String name, boolean healer, int level) { }
    static P p(String name, int level) { return new P(name, name.startsWith("Heal"), level); }
    static void is(Object got, Object want, String what) { if (!Objects.equals(got, want)) throw new AssertionError(what + ": " + got + " вместо " + want); }
    static P next(P... up) { return PhantomTripModel.next(List.of(up), P::healer, P::level); }
    public static void main(String[] a) {
        final var hand = PhantomTripModel.Step.HAND_OVER; final var wait = PhantomTripModel.Step.WAIT; final var living = PhantomTripModel.Step.LIVING; final var over = PhantomTripModel.Step.OVER;
        is(PhantomTripModel.step(true, true, true, true, true, 0), hand, "боец на ногах — ведёт сразу");
        is(PhantomTripModel.step(true, false, true, false, true, 0), wait, "один лекарь: пусть поднимет");
        is(PhantomTripModel.step(true, false, true, false, true, PhantomTripModel.HEALER_WAIT), hand, "не поднял — ведёт сам");
        is(PhantomTripModel.step(false, false, true, false, true, 0), hand, "ведущий пропал, поднимать некого");
        is(PhantomTripModel.step(true, false, false, true, true, 0), living, "лежат все пешки, живой стоит");
        is(PhantomTripModel.step(true, false, false, true, true, PhantomTripModel.LIVING_WAIT), over, "не поднял за минуту");
        is(PhantomTripModel.step(false, false, false, true, false, 0), over, "поднимать некого");
        is(PhantomTripModel.step(true, false, false, false, true, 0), over, "легли все");
        // Проверка раз в 10 с, а через минуту мёртвого выкидывает из инстанса: передать надо раньше.
        is(PhantomTripModel.HEALER_WAIT + 20000 < 60000, true, "срок лекаря");

        is(next(p("Heal", 80), p("Ann", 76), p("Bob", 78)), p("Bob", 78), "старший не лекарь");
        is(next(p("HealA", 76), p("HealB", 78)), p("HealB", 78), "одни лекари");
        is(next(), null, "никого");

        final List<P> fit = List.of(p("Heal", 80), p("A", 79), p("B", 78), p("C", 77), p("D", 76), p("E", 76));
        for (int i = 0; i < 200; i++) {
            final List<P> team = PhantomTripModel.pick(fit, 4, P::healer, P::level);
            is(team.size(), 4, "размер"); is(new HashSet<>(team).size(), 4, "без повторов");
            is(team.get(0), p("A", 79), "ведёт старший не лекарь"); is(team.get(1), p("Heal", 80), "лекарь есть всегда");
        }
        is(PhantomTripModel.pick(List.of(p("HealA", 70), p("HealB", 75)), 4, P::healer, P::level).size(), 2, "мало — берём всех");
        is(PhantomTripModel.pick(List.<P> of(), 4, P::healer, P::level).size(), 0, "никого");

        // Эпик: пати 9, пешек не меньше пяти. Пати Эссенса — 5, минимум четыре.
        int[] want = {1, 1, 2, 3, 3, 3};
        for (int n = 0; n < want.length; n++) is(PhantomTripModel.seats(n, 9, 5), want[n], "эпик, живых " + n);
        is(PhantomTripModel.seats(3, 9, 7), 2, "минимум пешек важнее"); is(PhantomTripModel.seats(3, 5, 4), 1, "Эссенс"); is(PhantomTripModel.seats(3, 9, 9), 1, "место живому есть всегда");
        // Камалока: шесть мест, пешек не меньше трёх.
        is(PhantomTripModel.size(4, 0, 6, 3), 4, "живых нет"); is(PhantomTripModel.size(6, 0, 6, 3), 6, "живых нет, пати полная");
        is(PhantomTripModel.size(6, 1, 6, 3), 5, "один"); is(PhantomTripModel.size(4, 2, 6, 3), 4, "двое"); is(PhantomTripModel.size(4, 3, 6, 3), 3, "трое"); is(PhantomTripModel.size(4, 9, 6, 3), 3, "много");

        is(PhantomTripModel.reserved(1, 1, 0), true, "последнее место"); is(PhantomTripModel.reserved(2, 1, 0), false, "ещё есть"); is(PhantomTripModel.reserved(1, 1, 1), false, "живой уже в пати");
        is(PhantomTripModel.reserved(3, 3, 0), true, "ждём троих"); is(PhantomTripModel.reserved(3, 3, 1), false, "один пришёл"); is(PhantomTripModel.reserved(2, 3, 1), true, "ждём двоих");

        final IntFunction<String> names = id -> id == 57 || id == 58 ? "Hall" : "Labyrinth";
        is(PhantomTripModel.closedUntil(Map.of(58, 900L), "Hall", names, 500), 900L, "другой зал той же зоны тоже закрыт");
        is(PhantomTripModel.closedUntil(Map.of(58, 900L), "Hall", names, 900), 0L, "срок вышел");
        is(PhantomTripModel.closedUntil(Map.of(73, 900L), "Hall", names, 500), 0L, "другая зона");
        is(PhantomTripModel.closedUntil(null, "Hall", names, 500), 0L, "откатов нет"); is(PhantomTripModel.closedUntil(Map.of(57, 900L), null, names, 500), 0L, "нет API");
    }
}
"""

LEAD = r"""
class Check {
    static final Set<Player> INSIDE = new HashSet<>();
    static final Set<Integer> members = ConcurrentHashMap.newKeySet(), players = ConcurrentHashMap.newKeySet();
    static PhantomTrip.Down down;
    static int leader;
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    static Player pawn(int id, boolean healer, int level) { return new Player(id, true, healer, level); }
    /** Поход: ведущий 1, участники 2 и 3 (лекарь), живые — после них. */
    static Party trip(Player... all) {
        World.all.clear(); INSIDE.clear(); members.clear(); players.clear(); PhantomCompanionManager.owners.clear(); PhantomCompanionManager.said.clear(); down = new PhantomTrip.Down(); leader = 1;
        final Party party = new Party();
        for (Player p : all) { World.all.put(p.id, p); INSIDE.add(p); party.members.add(p); p.party = party; if (!p.phantom) players.add(p.id); else if (p.id != 1) { members.add(p.id); PhantomCompanionManager.owners.put(p.id, 1); } }
        return party;
    }
    static boolean tick(long now) {
        final int id = PhantomTrip.lead(leader, members, players, down, INSIDE::contains, now);
        if (id == 0) return false;
        leader = id; members.remove(id); return true;
    }
    public static void main(String[] a) {
        java.util.logging.Logger.getLogger("PhantomTrip").setLevel(java.util.logging.Level.OFF);
        Player one = pawn(1, false, 78), two = pawn(2, false, 76), heal = pawn(3, true, 80), friend = new Player(10, false, false, 77), other = new Player(11, false, false, 79);
        Party party = trip(one, two, heal, friend);
        ok(tick(1000) && leader == 1 && down.since == 0, "всё в порядке");
        // Лёг ведущий: сразу ведёт боец, прежний — участник, хозяин у всех новый.
        one.dead = true;
        ok(tick(11000) && leader == 2 && members.equals(Set.of(1, 3)), leader + " " + members);
        ok(party.getLeader() == two && PhantomHunterManager.leads == two && PhantomCompanionManager.owners.equals(Map.of(1, 2, 3, 2)), PhantomCompanionManager.owners);
        one.dead = false; ok(tick(21000) && leader == 2, "подняли прежнего — ведёт новый");
        // Остался один лекарь: полминуты поднимает, потом ведёт сам.
        two.dead = one.dead = true;
        ok(tick(30000) && leader == 2 && tick(50000) && leader == 2, "лекарь поднимает"); ok(tick(60000) && leader == 3 && down.since == 0, "ведёт лекарь");
        // Легли все пешки: лидерство живому, минуту ждём, говорим один раз.
        heal.dead = true; PhantomCompanionManager.said.clear();
        ok(tick(70000) && party.getLeader() == friend && leader == 3, "лид живому"); ok(tick(80000) && PhantomCompanionManager.said.size() == 1, PhantomCompanionManager.said);
        // Живой поднял бойца: поход ведёт он, но пати остаётся за живым.
        two.dead = false; ok(tick(90000) && leader == 2 && party.getLeader() == friend, "лид у живого не забирают");
        two.dead = true; ok(tick(100000) && tick(159999), "ещё минута"); ok(!tick(160000), "не подняли — поход кончен");
        // Живой тоже лёг — ждать нечего.
        party = trip(one, two, heal, friend); friend.dead = true; ok(!tick(1000), "легли все");
        // Расходимся: пешки уходят, друзья остаются в одной пати.
        party = trip(one, two, heal, friend, other); final Set<Integer> left = new HashSet<>();
        PhantomTrip.release(1, members, left);
        ok(party.members.equals(List.of(friend, other)) && left.equals(Set.of(1, 2, 3)), party.members.size() + " " + left);

        // Ведущий вылетел из мира: ведёт следующий, прежний в напарники не попадает.
        one.dead = two.dead = heal.dead = friend.dead = false;
        party = trip(one, two, heal, friend); World.all.remove(1); party.members.remove(one); one.party = null;
        ok(tick(1000) && leader == 2 && members.equals(Set.of(3)) && PhantomCompanionManager.owners.equals(Map.of(3, 2)), PhantomCompanionManager.owners);
        // Лежачего выкинуло из инстанса, а внутри лекарь: поднимать некого, ведёт сразу.
        party = trip(one, two, heal, friend); one.dead = two.dead = true; INSIDE.remove(one); INSIDE.remove(two);
        ok(tick(1000) && leader == 3, "выкинут"); one.dead = two.dead = false;
        // Участник ушёл из пати или живым оказался снаружи — он больше не в походе.
        party = trip(one, two, heal, friend); two.party = null; INSIDE.remove(heal);
        ok(tick(1000) && members.isEmpty() && heal.party == null && leader == 1, members);
        // Живой вышел из пати — поход его больше не числит своим.
        party = trip(one, two, heal, friend, other); friend.party = null;
        ok(tick(1000) && players.equals(Set.of(11)), players);
        // Живой ушёл в другой инстанс: пешки лежат, ждать его незачем.
        party = trip(one, two, heal, friend); one.dead = two.dead = heal.dead = true; INSIDE.remove(friend);
        ok(!tick(1000), "живой не здесь");
    }
}
class Player {
    final int id, level; final boolean phantom, healer; boolean dead; Party party;
    Player(int id, boolean phantom, boolean healer, int level) { this.id = id; this.phantom = phantom; this.healer = healer; this.level = level; }
    int getObjectId() { return id; } int getLevel() { return level; } String getName() { return "P" + id; } boolean isDead() { return dead; }
    boolean isInParty() { return party != null; } Party getParty() { return party; } void leaveParty() { party.members.remove(this); party = null; }
    Player getClient() { return this; } boolean isDetached() { return false; } boolean isInOfflineMode() { return false; }
}
class Party {
    final List<Player> members = new ArrayList<>();
    List<Player> getMembers() { return members; } Player getLeader() { return members.get(0); }
    void changePartyLeader(String name) { final Player p = members.stream().filter(x -> x.getName().equals(name)).findFirst().get(); members.remove(p); members.add(0, p); }
}
class World { static final Map<Integer, Player> all = new HashMap<>(); static Player getPlayer(int id) { return all.get(id); } }
class PhantomManager { static PhantomManager getInstance() { return new PhantomManager(); } boolean isPhantom(Player p) { return p.phantom; } }
class PhantomRoles { static String role(Player p) { return p.healer ? "HEALER" : "DAMAGE"; } }
class PhantomSpeech { static String format(String s, Object... args) { return String.format(s, args); } }
record PhantomTemplate(Player player) { }
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String name) { return new PhantomTemplate(World.all.get(Integer.parseInt(name.substring(1)))); } }
class PhantomHunterManager { static Player leads; static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } void takeRaidLead(Player p) { leads = p; } }
class PhantomCompanionManager {
    static final Map<Integer, Integer> owners = new TreeMap<>(); static final List<String> said = new ArrayList<>();
    static PhantomCompanionManager getInstance() { return new PhantomCompanionManager(); }
    static void partySay(Player p, String line) { said.add(line); }
    void handOver(Player old, Player next) { handOver(old.id, next); owners.put(old.id, next.id); }
    void handOver(int old, Player next) { owners.remove(next.id); owners.replaceAll((k, v) -> v == old ? next.id : v); }
    void release(PhantomTemplate t, boolean quiet) { owners.remove(t.player().id); if (t.player().party != null) t.player().leaveParty(); }
}
"""

ENTER = r"""
class Check {
    static final int[] HALL_LEVELS = {40}; static final String[] GO_SHOUTS = {"кама %d"};
    static class Run { int hall, instanceId; boolean entered; long startedAt; final Set<Integer> players = new HashSet<>(); final Map<Integer, Map<?, ?>> before = new HashMap<>(); }
    static class Player {
        final int id, level; final boolean phantom, near; Party party; int instance; String told;
        Player(int id, int level, boolean phantom, boolean near) { this.id = id; this.level = level; this.phantom = phantom; this.near = near; }
        int getObjectId() { return id; } int getLevel() { return level; } boolean isInParty() { return party != null; } Party getParty() { return party; } int getInstanceId() { return instance; }
        boolean isInsideRadius3D(Player p, int range) { return near; } void teleToLocation(int at, boolean b) { moved.add(id); } int getLocation() { return 0; }
        void sendMessage(String text) { told = text; } void leaveParty() { party.members.remove(this); party = null; }
    }
    static class Party { final List<Player> members = new ArrayList<>(); List<Player> getMembers() { return members; } }
    static class World { static Player getPlayer(int id) { return null; } }
    static class PhantomTrip { static void takeLead(Player leader) { leader.party.members.remove(leader); leader.party.members.add(0, leader); } }
    static class PhantomManager { static PhantomManager getInstance() { return new PhantomManager(); } boolean isPhantom(Player p) { return p.phantom; } }
    static class PhantomChat { static PhantomChat getInstance() { return new PhantomChat(); } void hunterShout(Player p, String s) { } }
    static class PhantomSpeech { static String line(String s) { return s; } }
    static class Rnd { static int get(int n) { return 0; } }
    static final Set<Integer> moved = new HashSet<>(); static final Map<Integer, Long> closed = new HashMap<>();
    static String tr(String s) { return s; }
    static long closedUntil(Player p, int hall, long now) { return closed.getOrDefault(p.id, 0L); }
    /** Как скрипт Mobius: один неподходящий — не пускают никого. */
    static boolean enterKamaloka(Player leader, int hall) {
        if (leader.party.members.get(0) != leader) return false;
        for (Player p : leader.party.members) if (Math.abs(p.level - HALL_LEVELS[hall]) > 5 || closed.containsKey(p.id) || (!p.near && !moved.contains(p.id))) return false;
        leader.party.members.forEach(p -> p.instance = 7); return true;
    }
    static boolean inKamaloka(Player p) { return p.instance != 0; } static List<Integer> hunters(Run run) { return List.of(1, 2); }
    static void markToday(Player p) { } static Map<?, ?> instanceTimes(int id) { return null; } static void release(Run run) { throw new AssertionError("отбой всем"); }
//CODE
    public static void main(String[] a) {
        final Player leader = new Player(1, 40, true, true), pawn = new Player(2, 42, true, false), fine = new Player(10, 41, false, true), done = new Player(11, 41, false, true), grown = new Player(12, 46, false, true), far = new Player(13, 40, false, false);
        final Party party = new Party(); final Run run = new Run();
        for (Player p : List.of(fine, leader, pawn, done, grown, far)) { party.members.add(p); p.party = party; if (!p.phantom) run.players.add(p.id); }
        closed.put(11, 2 * 3600000L + 5 * 60000 + 1000);
        if (!new Check().enter(run, leader, 1000) || !run.entered || run.instanceId != 7) throw new AssertionError("не вошли");
        if (!party.members.equals(List.of(leader, fine, pawn)) || !run.players.equals(Set.of(10))) throw new AssertionError(run.players);
        if (!done.told.contains("2 ч 5 мин") || !grown.told.contains("35–45") || !far.told.contains("далеко") || fine.told != null) throw new AssertionError(done.told + grown.told + far.told);
        if (!moved.equals(Set.of(2))) throw new AssertionError(moved);
    }
}
"""


if __name__ == "__main__":
    unittest.main()
