# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Состав по ролям: рейд, пати пешек, конста, приём друзей. Настоящие методы, мир из заглушек."""
import json
from pathlib import Path
import re
import unittest

try:
    from .test_party_roles import body, method, plain, run_java
except ImportError:
    from test_party_roles import body, method, plain, run_java

ROOT = Path(__file__).resolve().parents[2]
IMPORTS = "import java.util.*;\nimport java.util.concurrent.*;\nimport java.util.function.*;\nimport java.util.logging.*;\nimport java.util.regex.*;\n"

TEAM = r"""
class TeamTest {
    record P(String name, String role, String cls) { String seat() { return PhantomPartyRoles.seat(role, cls); } }
    static P p(String name, String role, String cls) { return new P(name, role, cls); }
    static String team(P leader, boolean buffs, P... queue) {
        final StringBuilder sb = new StringBuilder();
        for (P one : PhantomPartyRoles.team(List.of(queue), P::role, P::seat, leader, buffs)) sb.append(sb.isEmpty() ? "" : " ").append(one.name());
        return sb.toString();
    }
    static void same(Object want, Object got) { if (!want.equals(got)) throw new AssertionError("ждали " + want + ", вышло " + got); }
    public static void main(String[] args) {
        final P dd = p("dd", "DAMAGE", "TITAN"), dd2 = p("dd2", "DAMAGE", "DUELIST"), heal = p("heal", "HEALER", "CARDINAL"), heal2 = p("heal2", "HEALER", "EVA_SAINT"), tank = p("tank", "TANK", "HELL_KNIGHT");
        final P tank2 = p("tank2", "TANK", "PALADIN"), pp = p("pp", "BUFFER", "HIEROPHANT"), sws = p("sws", "BUFFER", "SWORD_MUSE"), sws2 = p("sws2", "BUFFER", "SWORDSINGER"), wc = p("wc", "BUFFER", "DOOMCRYER"), ol = p("ol", "BUFFER", "DOMINATOR");
        // Прежняя очередь ставила вперёд всех хилеров: теперь один хилер, танк, саппорт и бойцы.
        same("heal tank pp dd2 heal2", team(dd, true, heal, heal2, dd2, tank, pp));
        // Бафы бесплатные: баффер последним, но не за бортом.
        same("heal tank dd2 heal2 pp", team(dd, false, heal, heal2, pp, dd2, tank));
        // Лидер — танк: второго вперёд не тащит. Лидер-саппорт своё место занял.
        same("heal pp dd tank2", team(tank, true, heal, dd, tank2, pp));
        same("heal tank dd ol", team(sws, true, heal, sws2, dd, ol, wc, tank));
        // Второй певец и второй шаман выпадают, разные саппорты уживаются.
        same("heal tank sws dd wc pp", team(dd2, true, sws, sws2, wc, ol, pp, dd, heal, tank));
        same("heal tank tank2 dd", team(dd2, true, heal, tank, tank2, dd));
        same("dd2", team(dd, true, dd2));
        same(List.of("TANK", "BUFFER"), PhantomPartyRoles.lacks(List.of("HEALER", "DAMAGE"), true));
        same(List.of("TANK"), PhantomPartyRoles.lacks(List.of("HEALER", "DAMAGE"), false));
        same(List.of(), PhantomPartyRoles.lacks(List.of("HEALER", "TANK", "BUFFER"), true));
    }
}
"""

CONSTA = r"""
class ConstaTest {
    static PhantomConstaModel.Candidate c(String name, PhantomConstaModel.Role role) { return new PhantomConstaModel.Candidate(name, role, 60); }
    static String seat(String name) { return name.startsWith("Sws") ? "SINGER" : name.startsWith("Bd") ? "DANCER" : name.startsWith("Wc") ? "SHAMAN" : name.startsWith("Pp") ? "PROPHET" : ""; }
    static List<String> team(int buffers) {
        PhantomConstaModel.supports(buffers, ConstaTest::seat);
        final var B = PhantomConstaModel.Role.BUFFER; final var D = PhantomConstaModel.Role.DAMAGE;
        final List<PhantomConstaModel.Candidate> pool = List.of(c("Swsa", B), c("Swsb", B), c("Bda", B), c("Wca", B), c("Ppa", B), c("Heal", PhantomConstaModel.Role.HEALER), c("Dda", D), c("Ddb", D), c("Ddc", D), c("Ddd", D));
        return PhantomConstaModel.compose(c("Tank", PhantomConstaModel.Role.TANK), pool, (a, b) -> 5, 1, 5, 9, 2, n -> n).stream().map(one -> one.name()).toList();
    }
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    public static void main(String[] args) {
        final List<String> free = team(1);
        ok(free.stream().filter(n -> !seat(n).isEmpty()).count() == 1, free);
        final List<String> bare = team(3);
        ok(bare.size() == 7 && bare.stream().filter(n -> !seat(n).isEmpty()).count() == 3, bare);
        ok(bare.stream().map(ConstaTest::seat).filter(s -> !s.isEmpty()).distinct().count() == 3, bare);
        // Живой певец в составе: пешку-певца не берут, и замена самому певцу — не «второй».
        final var consta = new PhantomConstaModel.Consta(1);
        ok(PhantomConstaModel.admit(consta, c("Swslive", PhantomConstaModel.Role.BUFFER), true, false, 1, 9, 2, n -> n) != null, "живой");
        ok(PhantomConstaModel.admit(consta, c("Swsa", PhantomConstaModel.Role.BUFFER), false, false, 1, 9, 2, n -> n) == null, "второй певец");
        ok(PhantomConstaModel.twin(consta, "Swsa", "") && !PhantomConstaModel.twin(consta, "Swsa", "Swslive") && !PhantomConstaModel.twin(consta, "Bda", "") && !PhantomConstaModel.twin(consta, "Dda", ""), "twin");
        ok(PhantomConstaModel.admit(consta, c("Swslate", PhantomConstaModel.Role.BUFFER), true, false, 1, 9, 2, n -> n) != null, "живому второй певец не помеха");
    }
}
"""

PARTY = r"""
class PartyTest {
    static class Player { final int id; final String role, cls; Player(int id, String role, String cls) { this.id = id; this.role = role; this.cls = cls; World.all.put(id, this); } int getObjectId() { return id; } String getName() { return "P" + id; } }
    static class World { static final Map<Integer, Player> all = new HashMap<>(); static Player getPlayer(int id) { return all.get(id); } }
    static class PhantomRoles {
        static boolean bare = true;
        static boolean buffsNeeded() { return bare; }
        static String seat(Player p) { return PhantomPartyRoles.seat(p.role, p.cls); }
        static String buffSeat(Player p) { return "BUFFER".equals(p.role) ? seat(p) : ""; }
    }
    static class PhantomHuntersConfig { static int HUNTER_PARTY_CHANCE_HEALER = 90; }
    static class Group { final Set<Integer> members = new HashSet<>(); }
    final Map<Integer, Group> _groups = new HashMap<>();
    static boolean isHealer(Player p) { return "HEALER".equals(p.role); }
//CODE
    static void ok(boolean good, String why) { if (!good) throw new AssertionError(why); }
    public static void main(String[] args) {
        final PartyTest t = new PartyTest();
        final Player dd = new Player(1, "DAMAGE", "TITAN"), dd2 = new Player(2, "DAMAGE", "DUELIST"), heal = new Player(3, "HEALER", "CARDINAL"), sws = new Player(4, "BUFFER", "SWORD_MUSE"), sws2 = new Player(5, "BUFFER", "SWORDSINGER"), bd = new Player(6, "BUFFER", "SPECTRAL_DANCER"), heal2 = new Player(7, "HEALER", "EVA_SAINT");
        ok(t.supportDeal(dd, heal) && t.supportDeal(heal, dd) && !t.supportDeal(dd, dd2), "хилер, как раньше");
        ok(t.supportDeal(dd, sws) && t.supportDeal(sws, dd), "без бесплатных бафов саппорт нарасхват");
        final Group group = new Group(); group.members.add(4); t._groups.put(1, group);
        ok(!t.supportDeal(dd, sws2) && t.supportDeal(dd, bd) && t.supportDeal(dd, heal), "певец уже есть, танцор и хилер ещё нужны");
        ok(t.twins(dd, sws2) && t.twins(sws2, dd) && !t.twins(dd, bd) && t.twins(sws, sws2) && !t.twins(sws, bd), "вторые такие же");
        ok(!t.twins(heal, heal2) && !t.twins(dd, dd2), "про хилеров и бойцов правило прежнее");
        PhantomRoles.bare = false;
        ok(!t.supportDeal(dd, bd) && t.supportDeal(dd, heal) && t.twins(dd, sws2), "бафы бесплатные: баффер как все, но второй не нужен");
        PhantomRoles.bare = true; PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER = 0;
        ok(!t.supportDeal(dd, heal) && !t.supportDeal(dd, bd), "ключ выключен");
    }
}
"""

INVITE = r"""
class InviteTest {
    enum Phase { HUNT, TOWN, STORE, RECRUIT, PARTY }
    static class Hunter { Phase phase = Phase.HUNT; int enemyId, recruiterId; long phaseUntil; }
    static class PhantomTemplate { String getName() { return "Grom"; } }
    static class Player { final int id, level; boolean dead; Player(int id, int level) { this.id = id; this.level = level; } int getObjectId() { return id; } int getLevel() { return level; } boolean isDead() { return dead; } String getName() { return "P" + id; } }
    static Player pawn;
    static class PhantomManager { static PhantomManager getInstance() { return new PhantomManager(); } Player getPhantom(PhantomTemplate t) { return pawn; } }
    static class PhantomRelations { static boolean enemy, friend; static PhantomRelations getInstance() { return new PhantomRelations(); } boolean isEnemy(Player a, Player b) { return enemy; } boolean isFriend(Player a, Player b) { return friend; } }
    static class PhantomMeetings { static boolean set; static boolean with(Player a, Player b) { return set; } }
    static class PhantomPromises { static boolean open; static PhantomPromises getInstance() { return new PhantomPromises(); } boolean isOpen(Player a, Player b) { return open; } }
    static class PhantomPact { static String mode = ""; static PhantomPact getInstance() { return new PhantomPact(); } String mode(String n, Player b) { return mode; } }
    static class PhantomCaravan { static boolean busy(Player p) { return false; } }
    static class PhantomOutcast { static PhantomOutcast getInstance() { return new PhantomOutcast(); } boolean plays(Player p) { return false; } static boolean child(PhantomTemplate t) { return false; } }
    static class PhantomDuel { static PhantomDuel getInstance() { return new PhantomDuel(); } boolean isBusy(Player p) { return false; } }
    static class PhantomSiege { static boolean fight; static PhantomSiege getInstance() { return new PhantomSiege(); } boolean inBattle(Player p) { return fight; } }
    static class PhantomSupportCalls { static boolean offered; static PhantomSupportCalls getInstance() { return new PhantomSupportCalls(); } boolean offered(Player a, Player b) { return offered; } }
    static class PhantomHuntersConfig { static boolean HUNTER_FRIEND_INVITES; }
    static class PhantomSpeech { static String line(String s) { return s; } static String format(String s, Object... a) { return String.format(s, a); } }
    static class PhantomRoles {
//ROLES
    }
    static final int LFM_LEVEL_GAP = 5;
    final Map<String, Hunter> _hunters = new HashMap<>();
    static int recruitmentSlots(Player p) { return 1; }
//CODE
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    public static void main(String[] args) {
        final InviteTest t = new InviteTest(); final Hunter h = new Hunter(); t._hunters.put("grom", h); final PhantomTemplate grom = new PhantomTemplate();
        pawn = new Player(1, 40); final Player near = new Player(2, 45), far = new Player(2, 49), alien = new Player(2, 50);
        ok(t.acceptsInvite(grom, near) && !t.acceptsInvite(grom, far), "чужому — пять уровней");
        ok(t.inviteRefusal(grom, far).contains("9 ур. разницы"), t.inviteRefusal(grom, far));
        // Ключ выключен — дружба ничего не меняет.
        PhantomRelations.friend = true; ok(!t.acceptsInvite(grom, far), "ключ выключен");
        PhantomHuntersConfig.HUNTER_FRIEND_INVITES = true; ok(t.acceptsInvite(grom, far) && !t.acceptsInvite(grom, alien), "друг — до девяти");
        PhantomRelations.friend = false; ok(!t.acceptsInvite(grom, far), "уже не друг");
        PhantomPromises.open = true; ok(t.acceptsInvite(grom, far), "обещал сходить"); PhantomPromises.open = false;
        PhantomPact.mode = "slow"; ok(t.acceptsInvite(grom, far), "уговор качаться вместе"); PhantomPact.mode = "";
        PhantomMeetings.set = true; ok(t.acceptsInvite(grom, far) && !t.acceptsInvite(grom, alien), "назначена встреча"); PhantomMeetings.set = false;
        PhantomRelations.enemy = true; ok(!t.acceptsInvite(grom, near), "враг"); PhantomRelations.enemy = false;
        h.enemyId = 7; ok(t.inviteRefusal(grom, near).contains("дерусь"), "в драке"); h.enemyId = 0;
        PhantomSiege.fight = true; ok(!t.acceptsInvite(grom, near), "с осады не уходит"); PhantomSiege.fight = false;
        h.phase = Phase.TOWN; ok(t.inviteRefusal(grom, near).contains("в городе"), "в городе");
        PhantomSupportCalls.offered = true; ok(t.acceptsInvite(grom, near) && !t.acceptsInvite(grom, alien), "сам попросился — бросает дела");
        h.phase = Phase.STORE; ok(!t.acceptsInvite(grom, near), "лавку не бросает");
        h.phase = Phase.RECRUIT; h.recruiterId = 2; h.phaseUntil = Long.MAX_VALUE; ok(t.acceptsInvite(grom, alien), "сам позвал криком");
        h.recruiterId = 3; ok(!t.acceptsInvite(grom, near), "бежит к другому");
        h.phase = Phase.HUNT; pawn.dead = true; ok(!t.acceptsInvite(grom, near), "мёртв");
        ok(PhantomRoles.strain(new Player(1, 40), new Player(2, 45), 5) == 0 && PhantomRoles.strain(new Player(1, 40), new Player(2, 47), 5) == 7, "strain");
    }
}
"""


TOPUP = r"""
class TopUpTest {
    static class Npc { }
    static class Player { final String name, role; boolean free = true; Player(String n, String r) { name = n; role = r; } String getName() { return name; } int getLevel() { return 70; } boolean isOnline() { return true; } }
    static class Raid { boolean thanatos, epic; Object boss = new Npc(); long lastTopUp; int bossLevel = 65, seats = 1; Object rally; final Set<Integer> members = new HashSet<>(); }
    static class PhantomHuntersConfig { static boolean HUNTER_RAID_ROLES = true; static int HUNTER_EPIC_MAX = 8, HUNTER_RAID_MAX = 5; }
    static class PhantomRoles { static String role(Player p) { return p.role; } }
    static class PhantomHunterManager { static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } boolean freeForRaid(Player p, long now) { return p.free; } }
    static final Logger LOGGER = Logger.getLogger("t"); static final long TOP_UP_GAP = 30000;
    List<Player> _candidates = new ArrayList<>(); static List<String> lacking = List.of(); static final List<String> joined = new ArrayList<>();
    static List<String> lacking(Player leader) { return lacking; } static int hunterLimit(int n, int seats) { return n; } static int curseLevel(Npc boss) { return 73; }
    static List<Player> members(Player leader, List<Player> all, int level, int curse) { return all; } String raidOf(Player p) { return null; }
    static class PhantomFares { static boolean covers(Player p, Object to) { return true; } }
    static boolean enlist(Player leader, Player p, Object rally, Set<Integer> into) { joined.add(p.name); into.add(p.name.hashCode()); return true; }
//CODE
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    public static void main(String[] args) {
        LOGGER.setLevel(Level.OFF);
        final TopUpTest t = new TopUpTest(); final Player leader = new Player("Boss", "DAMAGE"), busy = new Player("Busy", "TANK"), tank = new Player("Tank", "TANK"), dd = new Player("Dd", "DAMAGE");
        t._candidates.addAll(List.of(dd, busy, tank)); final Raid raid = new Raid(); long now = 1000000;
        t.topUp(raid, leader, now); ok(joined.isEmpty(), "всех хватает");
        lacking = List.of("TANK"); t.topUp(raid, leader, now += 1000); ok(joined.isEmpty(), "рано");
        // Busy уже летит к живому или нанят: в списке он ещё есть, но брать его нельзя.
        busy.free = false; t.topUp(raid, leader, now += 30000); ok(joined.equals(List.of("Tank")), joined);
        PhantomHuntersConfig.HUNTER_RAID_ROLES = false; t.topUp(raid, leader, now += 30000); ok(joined.size() == 1, "ключ выключен"); PhantomHuntersConfig.HUNTER_RAID_ROLES = true;
        PhantomHuntersConfig.HUNTER_RAID_MAX = 2; t.topUp(raid, leader, now += 30000); ok(joined.size() == 1, "рейд полон"); PhantomHuntersConfig.HUNTER_RAID_MAX = 5;
        tank.free = false; t.topUp(raid, leader, now += 30000); ok(joined.size() == 1, "свободных нет");
    }
}
"""

SHOUT = r"""
class ShoutTest {
    enum Phase { HUNT, TOWN, STORE, RECRUIT, PARTY }
    enum ChatType { SHOUT, TRADE, GENERAL }
    static class PhantomTemplate { enum Role { HEALER, BUFFER, TANK, DAMAGE } final String name, cls; final Role role; PhantomTemplate(String n, String r, String c) { name = n; role = Role.valueOf(r); cls = c; } Role getRole() { return role; } String getName() { return name; } }
    static class Hunter { final PhantomTemplate template; Phase phase = Phase.HUNT; int enemyId, recruiterId; long phaseUntil, recruitArriveAt; boolean recruitArrived, recruitRaid; Hunter(PhantomTemplate t) { template = t; } }
    static class Player { static int ids; final int id = ++ids; final String name; Party party; Player(String n) { name = n; } int getObjectId() { return id; } String getName() { return name; } int getLevel() { return 60; } boolean isDead() { return false; } boolean isInParty() { return false; } Party getParty() { return party; } double calculateDistance2D(Player p) { return 0; } Cls getPlayerClass() { return Cls.ANY; } }
    enum Cls { ANY }
    static class Party { boolean isLeader(Player p) { return true; } }
    static class PhantomManager { static final Map<PhantomTemplate, Player> all = new HashMap<>(); static PhantomManager getInstance() { return new PhantomManager(); } Player getPhantom(PhantomTemplate t) { return all.get(t); } boolean isPhantom(Player p) { return false; } }
    static class PhantomHuntersConfig { static boolean HUNTER_LFM = true; }
    static class PhantomRelations { static PhantomRelations getInstance() { return new PhantomRelations(); } boolean isEnemy(Player a, Player b) { return false; } }
    static class PhantomQuarrels { static PhantomQuarrels getInstance() { return new PhantomQuarrels(); } boolean bars(Player a, Player b) { return false; } boolean byTurn(Player a, Player b) { return false; } }
    static class PhantomRaid { static PhantomRaid getInstance() { return new PhantomRaid(); } String raidOf(Player p) { return null; } }
    static class PhantomEvents { static PhantomEvents getInstance() { return new PhantomEvents(); } boolean isBusy(Player p) { return false; } }
    static class PhantomRed { static String on = ""; static boolean is(Player p) { return p.name.equals(on); } }
    static class PhantomOutcast { static String on = ""; static PhantomOutcast getInstance() { return new PhantomOutcast(); } boolean plays(Player p) { return p.name.equals(on); } static boolean child(PhantomTemplate t) { return false; } }
    static class PhantomDuel { static String on = ""; static PhantomDuel getInstance() { return new PhantomDuel(); } boolean isBusy(Player p) { return p.name.equals(on); } }
    static class PhantomMeetings { static String on = ""; static boolean friend; static boolean due(String n, long t) { return n.equals(on); } static boolean with(Player a, Player b) { return friend; } }
    static class PhantomCompat { static int availablePartySlots(Player p) { return 8; } }
    static class PhantomSorties { static boolean on; static boolean calls() { return on; } }
    static class PhantomHunterClans { static final Set<String> mates = new HashSet<>(); static boolean clanmates(Player a, Player b) { return a != null && mates.contains(a.name); } }
    static class PhantomServices { static boolean hires, taken; static boolean hires(String s) { return hires; } static boolean onShout(Player p, String s) { return taken; } }
    static class PhantomSpeech { static String line(String s) { return s; } static String format(String s, Object... a) { return s; } }
    static class PhantomChat { static PhantomChat getInstance() { return new PhantomChat(); } void hunterEvent(Player a, Player b, String c, String d, String e, long f, boolean g) { } }
    static class Rnd { static int get(int a, int b) { return a; } }
    static class PhantomRoles {
        static boolean bare; static boolean buffsNeeded() { return bare; } static boolean bonded(Player a, Player b) { return false; } static int inviteGap(Player a, Player b, int gap) { return gap; }
        static String playerClass(PhantomTemplate t) { return t.cls; } static int rank(PhantomPartyRoles.Part p, PhantomTemplate t) { return PhantomPartyRoles.rank(p, t.role.name(), t.cls); }
        static String seat(PhantomTemplate t) { return PhantomPartyRoles.seat(t.role.name(), t.cls); } static String buffSeat(PhantomTemplate t) { return t.role == PhantomTemplate.Role.BUFFER ? seat(t) : ""; } static Set<String> seats(Player p) { return new HashSet<>(); } static boolean buffed(Set<String> s) { return s.stream().anyMatch(x -> !x.equals("HEALER")); }
    }
    static final Logger LOGGER = Logger.getLogger("t");
    final Map<String, Hunter> _hunters = new LinkedHashMap<>(); final Map<Integer, Long> _lfmCooldowns = new HashMap<>(); boolean _wanted = true;
    static String roleWord(PhantomTemplate t, Player p) { return "?"; }
//CODE
    void add(String name, String role, String cls) { final PhantomTemplate t = new PhantomTemplate(name, role, cls); _hunters.put(name, new Hunter(t)); PhantomManager.all.put(t, new Player(name)); }
    static ShoutTest world(boolean buffers) {
        final ShoutTest t = new ShoutTest(); PhantomManager.all.clear(); PhantomServices.hires = PhantomServices.taken = false;
        t.add("heal", "HEALER", "CARDINAL"); t.add("tank", "TANK", "PALADIN"); t.add("mage", "DAMAGE", "ARCHMAGE"); t.add("bow", "DAMAGE", "SAGITTARIUS"); t.add("dd", "DAMAGE", "TITAN");
        if (buffers) { t.add("pp", "BUFFER", "HIEROPHANT"); t.add("sws", "BUFFER", "SWORD_MUSE"); t.add("bd", "BUFFER", "SPECTRAL_DANCER"); }
        return t;
    }
    /** Кто пойдёт: случай разный, поэтому сорок криков. */
    static Set<String> came(boolean buffers, String text, int count) {
        final Set<String> all = new TreeSet<>();
        for (int i = 0; i < 40; i++) { final var came = world(buffers).lfm(new Player("Live"), ChatType.SHOUT, text, false); if (count >= 0 && came.size() != count) throw new AssertionError(text + ": пришло " + came.size()); came.forEach(h -> all.add(h.template.name)); }
        return all;
    }
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    public static void main(String[] args) {
        LOGGER.setLevel(Level.OFF);
        ok(came(true, "лфм нужен свс", 1).equals(Set.of("sws")), "свс");
        ok(came(true, "нужен баффер, пп не нужен", 1).equals(Set.of("sws", "bd")), came(true, "нужен баффер, пп не нужен", 1));
        ok(came(true, "нужен саппорт, хил не нужен", 1).equals(Set.of("pp", "sws", "bd")), "саппорт без хилера");
        ok(came(true, "нужен дд, магов не берем", 1).equals(Set.of("bow", "dd")), came(true, "нужен дд, магов не берем", 1));
        ok(!came(true, "собираю пати на рб, без бд", -1).contains("bd"), "рб без бд");
        // Обычные слова в «лфм» — двое любых, как всегда.
        for (String s : List.of("лфм, да хоть кто", "лфм ск мест", "lfm sb come", "need sb for party", "свс 40 нужна пати", "need party, sws 52")) ok(came(true, s, 2).size() > 2, s);
        // На хронике без бафферов «лфм нужен бафер» собирает двоих, а названный рядом хил идёт один.
        ok(came(false, "лфм нужен бафер", 2).size() > 2 && came(false, "лфм пп бд", 2).size() > 2, "нет таких в хронике");
        ok(came(false, "лфм нужен бафер и хил", 1).equals(Set.of("heal")), "хил есть"); ok(came(false, "нужен бафер", 0).isEmpty(), "не лфм — тишина, как раньше");
        // Зов клана (4.234): соклановцы первыми, но роли важнее; без ключа клан ни при чём.
        PhantomHunterClans.mates.addAll(Set.of("mage", "dd")); ok(came(true, "лфм ск мест", 2).size() > 2, "ключ выключен");
        PhantomSorties.on = true; ok(came(true, "лфм ск мест", 2).equals(Set.of("mage", "dd")), "свои первыми"); ok(came(true, "лфм нужен хил", 1).equals(Set.of("heal")), "хил чужой, но нужен");
        PhantomSorties.on = false; PhantomHunterClans.mates.clear();
        // Боец дуэли, участник сцены и тот, кого ждёт другой живой, на крик не бегут; своего друга встреча не держит.
        PhantomDuel.on = "heal"; ok(came(true, "лфм нужен хил", 0).isEmpty(), "дуэль"); PhantomDuel.on = ""; PhantomOutcast.on = "heal"; ok(came(true, "собираю пати на рб, нужен хил", -1).stream().noneMatch("heal"::equals), "сцена"); PhantomOutcast.on = "";
        PhantomMeetings.on = "heal"; ok(came(true, "лфм нужен хил", 0).isEmpty(), "встреча с другим"); PhantomMeetings.friend = true; ok(came(true, "лфм нужен хил", 1).equals(Set.of("heal")), "зовёт сам друг"); PhantomMeetings.on = "";
        // Наём: взялись — сбор молчит; некому — идёт обычный сбор. В белом чате услуг не слышат.
        ShoutTest t = world(true); PhantomServices.hires = PhantomServices.taken = true; ok(t.onLfm(new Player("Live"), ChatType.SHOUT, "нужен свс на час") && t._hunters.get("sws").phase == Phase.HUNT, "нанят");
        t = world(true); PhantomServices.hires = true; ok(t.onLfm(new Player("Live"), ChatType.TRADE, "нужен свс на час") && t._hunters.get("sws").phase == Phase.RECRUIT, "нанять некого");
        t = world(true); PhantomServices.hires = PhantomServices.taken = true; ok(t.onLfm(new Player("Live"), ChatType.GENERAL, "нужен свс на час") && t._hunters.get("sws").phase == Phase.RECRUIT, "белый чат");
    }
}
"""


class PartySupportTest(unittest.TestCase):
    def test_team(self):
        run_java(self, "TeamTest", IMPORTS + TEAM + plain(body("PhantomPartyRoles")))

    def test_consta(self):
        run_java(self, "ConstaTest", IMPORTS + CONSTA + plain(body("PhantomConstaModel")))

    def test_pawn_party(self):
        source = body("PhantomHunterParty")
        code = "".join(method(source, s) for s in ("private boolean supportDeal(", "private static boolean support(", "private boolean twins(", "private boolean covered("))
        run_java(self, "PartyTest", IMPORTS + PARTY.replace("//CODE", code) + plain(body("PhantomPartyRoles")))

    def test_invite(self):
        manager, roles = body("PhantomHunterManager"), body("PhantomRoles")
        code = method(manager, "public boolean acceptsInvite(") + method(manager, "String inviteRefusal(")
        bonds = re.search(r"static final int BOND_LEVEL_GAP = \d+;", roles)[0] + "".join(method(roles, s) for s in ("static boolean bonded(", "static int inviteGap(", "static int strain("))
        run_java(self, "InviteTest", IMPORTS + INVITE.replace("//CODE", code).replace("//ROLES", bonds))
        # Напоминание об обещании и «не пришёл» считают ту же разницу, что и приглашение.
        self.assertIn("PhantomRoles.inviteGap(hunter, player, LEVEL_GAP)", method(body("PhantomPromises"), "private static boolean invitable("))
        self.assertIn("inviteRefusal(template, requestor)", method(body("PhantomCompanionManager"), "public synchronized void onInvited("))

    def test_raid_wiring(self):
        raid = body("PhantomRaid")
        # Состав переставлен до проверки на хилера и до отсечения по размеру, у обычного рейда и у караула.
        for signature in ("private Plan plan(", "private Watch startWatch("):
            code = method(raid, signature)
            self.assertLess(code.index("byRoles(leader, members);"), code.index("noneMatch(PhantomRaid::isHealer)"))
        self.assertEqual(raid.count("+ vacancies(leader)"), 2)
        self.assertIn("+ vacancies(player))", raid)
        self.assertIn("HUNTER_RAID_ROLES", method(raid, "private static void byRoles("))
        self.assertIn("HUNTER_RAID_ROLES", method(raid, "private static List<String> lacking("))
        # Добор — только на сборе и до предела рейда.
        self.assertEqual(raid.count("topUp(raid, player, now);"), 1)
        self.assertIn("hunterLimit(", method(raid, "private void topUp("))

    def test_top_up(self):
        """Добор на сборе: недостающая роль из тех, кто свободен сейчас, а не десять секунд назад."""
        raid = body("PhantomRaid")
        run_java(self, "TopUpTest", IMPORTS + TOPUP.replace("//CODE", method(raid, "private void topUp(")))
        self.assertIn("return (hunter != null) && !PhantomManager.getInstance().isSecret(player) && freeForGroup(hunter, player, now);", method(body("PhantomHunterManager"), "boolean freeForRaid("))

    def test_shout(self):
        """Настоящий lfm(): кто идёт на крик, если роль вычеркнута, если таких в хронике нет и если нанять некого."""
        manager = body("PhantomHunterManager")
        fields = "\n".join(re.findall(r"(?m)^\tprivate static final (?:String (?:START|END|ROLE_WORD)|Pattern (?:LFM|WANT_PARTY|RAID_WORD|RAID_GATHER|OFFERING_OWN_ROLE|SEEKING_ITEM_OR_ADVICE)|(?:int|long) (?:LFM_LEVEL_GAP|RAID_LFM_LEVEL_GAP|RAID_LFM_SIZE|RECRUIT_WAIT|LFM_COOLDOWN)) = .*$", manager))
        code = fields + "\n" + "".join(method(manager, x) for x in ("static boolean isLfm(", "static boolean raidCall(", "static String recruitmentText(", "private static boolean gathering(", "public boolean onLfm(", "private static int recruitmentSlots(",
            "private synchronized List<Hunter> lfm(", "private static List<Hunter> byRoles(", "private static List<Hunter> mixed(", "private static List<Hunter> raidTeam("))
        run_java(self, "ShoutTest", IMPORTS + SHOUT.replace("//CODE", code) + plain(body("PhantomPartyRoles")))

    def test_settings(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        shown = {i for page in table["pages"] for sub in page.get("subs", []) for i in sub.get("ids", [])}
        for key, switch in (("HunterRaidRoles", "raidroles"), ("HunterFriendInvites", "friendinvites"), ("HunterSupportCalls", "supportcalls")):
            self.assertIn(f"\n{key} = False\n", ini)
            self.assertIn(f'config.getBoolean("{key}", false)', config)
            row, = [s for s in table["switches"] if s["id"] == switch]
            self.assertEqual((row["key"], row["file"]), (key, "PhantomHunters.ini"))
            self.assertIn(switch, shown)
        # Бафферы среди охотников есть только на High Five: на других хрониках ключ ничего бы не делал.
        row, = [x for x in table["switches"] if x["id"] == "supportcalls"]
        self.assertEqual(row["chronicles"], ["ct26_highfive"])

    def test_brain_words(self):
        """Профет не маг, оверлорд не хилер — и в списках рядом, и о себе; слова те же, что у ядра."""
        from l2hub import brain
        self.assertEqual(brain._readable("HIEROPHANT"), "Hierophant (профет, пп: бафер)")
        self.assertEqual(brain._readable("SAGITTARIUS"), "Sagittarius")
        self.assertEqual(brain._readable(""), "")
        self.assertEqual(brain._seen_class("spectral dancer"), "spectral dancer, танцор, бд: бафер с дуалами")
        self.assertEqual(brain._seen_class("titan"), "titan")
        self.assertIn("оверлорд", brain.Brain.players_text([{"name": "Ork", "class": "dominator", "level": 78, "role": "бафер"}]))
        note = method(body("PhantomPartyRoles"), "static String note(")
        for text in set(brain.CLASS_NOTE.values()):
            self.assertIn(f'"{text}"', note)


if __name__ == "__main__":
    unittest.main()
