# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящие страницы земель, клана, почты и друзей (docs/BOARD.md) на заглушках мира: пустой мир, полный, без клана, рядовой, глава. Для test_board_lands."""
import re

if __package__:
    from .test_clan_trials import body
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_clan_trials import body
    from test_hunter_market_chat import method, run_java, source

H5 = "ct26_highfive"
PAGES = ("Board", "BoardClient", "BoardKit", "BoardSheet", "BoardPick", "BoardLands", "BoardClan", "BoardMail", "BoardFriends", "BoardPawns")


def nested(text):
    """В одном файле без пакета вложенный тип соседа не импортировать: имя раскрывается прямо в коде. Строки не трогаем."""
    types = {name: owner for owner, name in re.findall(r"(?m)^import org\.l2jmobius\.gameserver\.managers\.phantom\.(\w+)\.(\w+);", text)}
    names = "|".join(types) or "(?!)"
    bare = "|(?<![\\w.])(t)(?=\\()" if "import static" in text else ""
    text = body(text)
    return re.sub(rf'"(?:[^"\\\n]|\\.)*"|(?<![\w.])({names})\b{bare}', lambda m: f"{types[m[1]]}.{m[1]}" if m[1] else "PhantomBoardKit.t" if bare and m[2] else m[0], text)


def people():
    """Сводка мира — настоящими записями; собирает её тест."""
    text = nested(source("BoardPeople", H5))
    return "class PhantomBoardPeople {\n" + text[text.index("\t/** Пешка на минуту сводки"):text.index("\tprivate record Memory")] + PEOPLE + "}\n"


def pages(*broken):
    """Все страницы одним файлом. broken — намеренная поломка: (класс без Phantom, было, стало)."""
    code = {}
    for name in PAGES:
        text = source(name, H5)
        for page, old, new in broken:
            if page == name:
                assert text.count(old) == 1, (name, old)
                text = text.replace(old, new)
        code[name] = nested(text).replace("public final class", "final class").replace("java.time.ZoneId.systemDefault()", 'java.time.ZoneId.of("UTC")')
    code["TeleportLands"] = body(source("TeleportLands"))
    model = body(source("ConstaModel"))
    order = source("CraftChainStore")
    order = order[order.index("\trecord Order("):]
    order = order[:order.index("\n\t}\n", order.index("boolean full()")) + 4].replace("Need", "PhantomCraftChainModel.Need")
    combo = method("ClanBoard", "static String levelCombo(").replace("Integer.toString", "String.valueOf")
    return "\n".join(code.values()) + people() + body(source("SpotLoad")) + model + STUBS.replace("/*order*/", order).replace("/*combo*/", combo)


def dump(test, folder, *broken):
    """Нарисовать все страницы на обоих языках в папку."""
    run_java(test, IMPORTS + MAIN.replace("FOLDER", str(folder).replace("\\", "/")) + pages(*broken))


IMPORTS = """import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.function.*;
import java.util.stream.*;
"""

PEOPLE = r"""
    static Sum sum = new Sum(0, Map.of(), Map.of(), Map.of(), List.of(), Map.of(), List.of());
    static List<Known> known = List.of();
    static Sum sum() { return sum; }
    static List<Known> known(Player p) { return known; }
    static boolean shown(Player p) { return p != null; }
    static boolean trades(Player p) { return p != null; }
    static FortSiege siege(Fort f) { return null; }
    static int around(Map<HuntSpotData.HuntSpot, Integer> counted, HuntSpotData.HuntSpot s) { return counted.getOrDefault(s, 0); }
"""

MAIN = r"""
class Check {
    static String state;
    static int count;
    static void open(String... commands) throws Exception {
        for (String command : commands) {
            CommunityBoardHandler.sent = null;
            if (command.startsWith("_bbspage")) { PhantomBoard.open(Player.me, command); }
            else { CommunityBoardHandler.sent = PhantomBoard.wrap(Player.me, command, "Прежняя страница", old(command.split(" "))); }
            final String html = CommunityBoardHandler.sent;
            if (html == null || html.contains("could not be opened") || html.contains("Страница не открылась")) { throw new AssertionError(state + " " + command + ": страницы нет " + Logged.trace()); }
            if (html.contains("null") || html.contains("%navigation%")) { throw new AssertionError(state + " " + command + ": дыра в тексте"); }
            java.nio.file.Files.writeString(java.nio.file.Path.of("FOLDER", (PhantomSpeech.english ? "en_" : "ru_") + state + "_" + command.replace("_bbspage ", "").replaceAll("[^A-Za-z0-9]+", "_") + ".html"), html);
            count++;
        }
    }
    static void yes(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    static String page(String command) { PhantomBoard.open(Player.me, command); return CommunityBoardHandler.sent; }
    static String old(String[] args) {
        return switch (args[0]) {
            case "_bbshubwars" -> PhantomBoardPawns.wars(Player.me, args);
            case "_bbshubclan" -> PhantomBoardPawns.recruit(Player.me, args);
            default -> PhantomBoardPawns.hunters(Player.me, args);
        };
    }
    static final String[] LANDS = { "_bbspage lands", "_bbspage lands castle 2", "_bbspage lands castle 99", "_bbspage lands forts", "_bbspage lands market", "_bbspage lands market 99", "_bbshubhunters", "_bbshubhunters all 1", "_bbshubhunters store 0" };
    static final String[] CLAN = { "_bbspage clan", "_bbspage clan find", "_bbspage clan find 1", "_bbspage clan top", "_bbspage clan top 9", "_bbspage clan of 12", "_bbshubwars", "_bbshubwars confirm 12 all 0", "_bbshubclan" };
    static final String[] MAIL = { "_bbspage mail", "_bbspage mail wanted", "_bbspage mail orders", "_bbspage mail orders 9", "_bbspage mail orders new 3", "_bbspage mail wanted new 10 ; 300 ; coal", "_bbspage mail wanted new 10 ; 300 ; stone", "_bbspage mail wanted item 1870 100 0" };
    static final String[] FRIENDS = { "_bbspage friends", "_bbspage friends 1", "_bbspage friends 99", "_bbspage friends see 100", "_bbspage friends see 777", "_bbspage friends ignore", "_bbspage friends consta", "_bbspage friends consta 9", "_bbspage friends consta show 1", "_bbspage friends consta show 77" };

    public static void main(String[] args) throws Exception {
        for (boolean en : new boolean[] { false, true }) {
            PhantomSpeech.english = en;
            Stage.empty();
            state = "empty"; open(LANDS); open(CLAN); open(MAIL); open(FRIENDS);
            CommunityBoardConfig.COMMUNITYBOARD_ENABLE_TELEPORTS = false; state = "walk"; open("_bbspage lands"); CommunityBoardConfig.COMMUNITYBOARD_ENABLE_TELEPORTS = true;
            Stage.full();
            state = "full"; open(LANDS); open(MAIL); open(FRIENDS);
            // Счёт чёрного списка — только из тех, кого доска называет; скрытое имя в него не попадает.
            yes(page("_bbspage friends").contains(": 39"), "счёт чёрного списка"); yes(!page("_bbspage friends ignore 1").contains("Nobody"), "лишнее имя");
            // Прежняя страница пешек и поиск вещи: дороже показанного на кнопке не везут.
            final int flew = PhantomHunterUi.flew; yes(PhantomBoardPawns.fly(Player.me, "DarkLordOfAde101", 99999) != null && PhantomHunterUi.flew == flew, "билет дороже показанного"); yes(PhantomBoardPawns.fly(Player.me, "DarkLordOfAde101", 100000) == null && PhantomHunterUi.flew == flew + 1, "билет за показанную цену");
            state = "noclan"; Player.me.clan = null; Player.me.penalty = System.currentTimeMillis() + 90000000L; open(CLAN);
            Player.me.clan = Stage.own; state = "leader"; Stage.own.leader = Player.me; open(CLAN);
            state = "quiet"; Stage.own.notice = ""; Stage.own.wars.clear(); PhantomClanBoard.waiting = 0; PhantomClanBoard.hopefuls = List.of(); open("_bbspage clan", "_bbshubclan");
            state = "small"; Stage.own.level = 1; open("_bbspage clan");
            Stage.full(); state = "member"; Stage.own.leader = World.getPlayer(100); PhantomClanBoard.waiting = -1; open(CLAN);
        }
        System.out.println(count);
    }
}
/** Два мира: первый день и такой, где всего помногу, а имена длиннее некуда. */
class Stage {
    static Clan own;
    static void empty() {
        Player.all.clear(); ClanTable.all.clear(); PhantomConsta.all.clear(); PhantomRequests.own = List.of(); PhantomRequests.due = Map.of(); PhantomCraftChain.offers = List.of(); PhantomCraftChain.orders = List.of(); PhantomCraftChain.own = null; PhantomCraftChain.taken = List.of(); PhantomPlayerCrafter.on = false;
        PhantomClanBoard.hopefuls = List.of(); PhantomClanBoard.waiting = 0; PhantomRecent.rows = List.of(); MailManager.letters = 0; PhantomFares.fee = 0; CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE = 0; PhantomCaravan.view = null;
        for (Castle one : CastleManager.all) one.owner = null;
        for (Fort one : FortManager.all) one.owner = null;
        PhantomBoardPeople.sum = new PhantomBoardPeople.Sum(0, Map.of(), Map.of(), Map.of(), List.of(), Map.of(), List.of());
        Player.me = new Player(1, "Newcomer", 14);
    }
    static void full() {
        empty();
        final long now = System.currentTimeMillis();
        final Map<Integer, PhantomBoardPeople.Pawn> pawns = new HashMap<>();
        final List<PhantomBoardPeople.Stall> stalls = new ArrayList<>();
        final Map<Integer, PhantomBoardPeople.House> houses = new HashMap<>();
        final List<PhantomBoardPick.Rank> ranks = new ArrayList<>();
        Player.me = new Player(1, "DarkLordOfAden16", 78);
        for (int i = 0; i < 60; i++) {
            final Player pawn = new Player(100 + i, "DarkLordOfAde" + (100 + i), 76 + (i % 5));
            final boolean store = i % 3 == 0;
            pawns.put(pawn.id, new PhantomBoardPeople.Pawn(pawn.id, pawn.name, pawn.level, "Phoenix Knight", HuntSpotData.spots.get(i % HuntSpotData.spots.size()), store ? "Schuttgart Castle Town" : "", !store, i % 4 == 1, store, i % 17 == 0, 1, 1));
            if (store) stalls.add(new PhantomBoardPeople.Stall(pawn.id, pawn.name, i % 2 == 0, i % 9 == 0 ? "" : "WTS <b>S80</b> \"cheap\" & fast all goods", 12, "Schuttgart", 1, 1, 0));
            if (i < 20) Player.me.friends.add(pawn.id);
            if (i > 20) Player.me.ignored.add(pawn.id);
        }
        Player.me.ignored.add(new Player(900, "Nobody", 80).id);
        for (int i = 0; i < 30; i++) {
            final Clan clan = i == 0 ? (own = new Clan(5, "KnightsOfTheNort", 5, Player.me)) : new Clan(11 + i, "WarriorsOfAden" + (10 + i), i % 11, World.getPlayer(100 + i));
            houses.put(clan.id, new PhantomBoardPeople.House(clan.id, clan.name, clan.level, 40, 3, clan.leader.name, 123456, i % 3 == 0 ? "WarriorsOfAden11" : ""));
            ranks.add(new PhantomBoardPick.Rank(clan.id, 1000 - i, clan.name));
            if (i > 0 && i < 7) own.wars.add(clan.id);
        }
        Player.me.clan = own;
        own.notice = "Сегодня в 21:00 на Core, лекарям быть обязательно. ".repeat(9);
        CastleManager.all.get(2).owner = own; CastleManager.all.get(4).owner = ClanTable.all.get(13);
        FortManager.all.get(3).owner = own; FortManager.all.get(9).owner = ClanTable.all.get(14);
        PhantomBoardPeople.sum = new PhantomBoardPeople.Sum(0, pawns, Map.of(), Map.of(), stalls, houses, PhantomBoardPick.ranks(ranks));
        PhantomFares.fee = 100000; CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE = 100000; MailManager.letters = 240;
        PhantomRecent.rows = List.of(new Row(101, "DarkLordOfAde101"), new Row(102, "DarkLordOfAde102"), new Row(103, "DarkLordOfAde103"));
        final List<PhantomRequestStore.Request> asks = new ArrayList<>(); final Map<Integer, Long> due = new TreeMap<>();
        for (int i = 0; i < 5; i++) asks.add(new PhantomRequestStore.Request(i, 1870 + i, 1000000, 1234567, 1, "me", true, now, now + 80000000L, 340000, 0));
        for (int i = 0; i < 9; i++) due.put(1870 + i, 100000L);
        PhantomRequests.own = asks; PhantomRequests.due = due;
        final Map<Integer, PhantomCraftChainModel.Need> needs = new LinkedHashMap<>();
        for (int i = 0; i < 9; i++) needs.put(1870 + i, new PhantomCraftChainModel.Need(500, 1200));
        final List<PhantomCraftChainStore.Order> orders = new ArrayList<>(); final List<PhantomCraftChain.Offer> offers = new ArrayList<>();
        for (int i = 0; i < 8; i++) orders.add(new PhantomCraftChainStore.Order(i, i, 5000 + i, 1, i == 0 ? 1 : 500, "DarkLordOfAde101", needs, 500000, true, 100, "DarkLordOfAde100", now, now, now + 7000000L, Map.of(1870, 300L), 0, now, "2026-12-01"));
        for (int i = 0; i < 25; i++) offers.add(new PhantomCraftChain.Offer(new PhantomCraftChainModel.Plan(i, 0, List.of(5000 + i)), null, 100));
        PhantomCraftChain.orders = orders; PhantomCraftChain.own = orders.get(0); PhantomCraftChain.taken = orders.subList(1, 5); PhantomCraftChain.offers = offers; PhantomPlayerCrafter.on = true;
        final List<PhantomClanBoard.Hopeful> hopefuls = new ArrayList<>();
        for (int i = 0; i < 10; i++) hopefuls.add(new PhantomClanBoard.Hopeful(100 + i, "DarkLordOfAde" + (100 + i), 80, "Spectral Dancer", i == 1));
        PhantomClanBoard.hopefuls = hopefuls; PhantomClanBoard.waiting = 10;
        for (int i = 1; i < 25; i++) {
            final PhantomConstaModel.Consta one = new PhantomConstaModel.Consta(i);
            one.leader = "DarkLordOfAde" + (100 + i); one.target = 80; one.length = 90;
            for (int j = 0; j < 9 - (i % 3); j++) one.seats.add(new PhantomConstaModel.Seat("DarkLordOfAde" + (100 + j), j == 8, PhantomConstaModel.Role.values()[j % 4], 78, 0, j == 7));
            PhantomConsta.all.add(one);
        }
        PhantomCaravan.view = new PhantomCaravan.View("Giran", "Schuttgart", true, 900000, 40, "DarkLordOfAde105", 7, List.of("Coal"), true, 1, 1, 1);
    }
}
"""

STUBS = r"""
class Logged { static Throwable last; static { Logger.getLogger("").setUseParentHandlers(false); for (var h : Logger.getLogger("").getHandlers()) Logger.getLogger("").removeHandler(h);
    Logger.getLogger("").addHandler(new Handler() { public void publish(LogRecord r) { last = r.getThrown(); } public void flush() { } public void close() { } }); }
    static String trace() { return last == null ? "" : last + " " + Arrays.toString(Arrays.copyOf(last.getStackTrace(), 4)); } }
class PhantomHuntersConfig { static boolean HUNTER_BOARD_TABS = true, HUNTER_CLAN_TOP = true, HUNTER_CLANS = true, HUNTER_CLAN_WAR_MAP = true; static int HUNTERS_PER_SPOT = 2, HUNTER_CLAN_RECRUIT_MAX = 10; }
class CommunityBoardConfig { static boolean COMMUNITYBOARD_KARMA_DISABLED, COMMUNITYBOARD_PEACE_ONLY, COMMUNITYBOARD_COMBAT_DISABLED, COMMUNITYBOARD_ENABLE_TELEPORTS = true; static int COMMUNITYBOARD_TELEPORT_PRICE, COMMUNITYBOARD_CURRENCY = 57; }
class GeneralConfig { static boolean ALLOW_MAIL = true; }
class PhantomSpeech { static boolean english; static boolean en() { return english; } }
enum ZoneId { PEACE, SIEGE, PVP }
enum ChatType { WHISPER }
enum PartyDistributionType { BY_TURN }
class Inventory { static final int ADENA_ID = 57; static final long MAX_ADENA = 99900000000L; }
class CommunityBoardHandler { static String sent; static final CommunityBoardHandler I = new CommunityBoardHandler(); static CommunityBoardHandler getInstance() { return I; } static void separateAndSend(String html, Player p) { sent = html; } void addBypass(Player p, String t, String b) { } void handleParseCommand(String c, Player p) { } }
class Player {
    static final Map<Integer, Player> all = new HashMap<>(); static Player me;
    final int id, level; final String name; Clan clan; long penalty; final Set<Integer> friends = new LinkedHashSet<>(), ignored = new LinkedHashSet<>();
    Player(int id, String name, int level) { this.id = id; this.name = name; this.level = level; all.put(id, this); }
    int getObjectId() { return id; } String getName() { return name; } int getLevel() { return level; } Clan getClan() { return clan; } int getClanId() { return clan == null ? 0 : clan.id; }
    boolean isClanLeader() { return clan != null && clan.leader == this; } long getClanJoinExpiryTime() { return penalty; } long getClanCreateExpiryTime() { return penalty; }
    Set<Integer> getFriendList() { return friends; } Ignored getBlockList() { return new Ignored(ignored); }
    int getX() { return 0; } int getY() { return 0; } int getZ() { return 0; } double getRunSpeed() { return 130; } int getInstanceId() { return 0; } int getKarma() { return 0; } int getPvpFlag() { return 0; }
    boolean isInParty() { return false; } Object getParty() { return null; } boolean isOnline() { return true; } boolean isInOfflineMode() { return false; } boolean isProcessingRequest() { return false; } boolean isChatBanned() { return false; }
    boolean isCastingNow() { return false; } boolean isInCombat() { return false; } boolean isInDuel() { return false; } boolean isInOlympiadMode() { return false; } boolean isInsideZone(ZoneId z) { return true; } boolean isAlikeDead() { return false; } boolean isOnEvent() { return false; } boolean isInStoreMode() { return false; }
    void sendMessage(String s) { } boolean isCastingSimultaneouslyNow() { return false; } double calculateDistance2D(Location l) { return 40000; }
    void sendPacket(Object o) { } Player getRadar() { return this; } void addMarker(int x, int y, int z) { }
}
record Ignored(Set<Integer> all) { Set<Integer> getBlockList() { return all; } }
class World { static Player getPlayer(int id) { return Player.all.get(id); } }
class CharInfoTable { static final CharInfoTable I = new CharInfoTable(); static CharInfoTable getInstance() { return I; } String getNameById(int id) { final Player p = World.getPlayer(id); return p == null ? null : p.name; } }
class Clan {
    final int id; final String name; int level; Player leader; String notice = ""; final Set<Integer> wars = new LinkedHashSet<>();
    Clan(int id, String name, int level, Player leader) { this.id = id; this.name = name; this.level = level; this.leader = leader; ClanTable.all.put(id, this); }
    int getId() { return id; } String getName() { return name; } int getLevel() { return level; } String getLeaderName() { return leader.name; } Clan getLeader() { return this; } Player getPlayer() { return leader; } int getObjectId() { return leader.id; }
    int getAllyId() { return 7; } String getAllyName() { return "NorthernAlliance"; } int getMembersCount() { return 140; } int getOnlineMembersCount() { return 38; } int getReputationScore() { return 1234567; } int getMaxNrOfMembers(int p) { return 40; } int getSubPledgeMembersCount(int p) { return 38; }
    boolean isNoticeEnabled() { return !notice.isEmpty(); } String getNotice() { return notice; } Set<Integer> getWarList() { return wars; } Set<Integer> getAttackerList() { return Set.of(); } boolean isAtWarWith(int id) { return wars.contains(id); }
}
class ClanTable { static final Map<Integer, Clan> all = new HashMap<>(); static final ClanTable I = new ClanTable(); static ClanTable getInstance() { return I; } Clan getClan(int id) { return all.get(id); } }
class ClanHall { final int id; ClanHall(int id) { this.id = id; } int getId() { return id; } String getName() { return "The Golden Chamber"; } String getLocation() { return "Giran"; } int getOwnerId() { return id == 3 ? 13 : 0; } }
class ClanHallTable { static final ClanHallTable I = new ClanHallTable(); static ClanHallTable getInstance() { return I; } Map<Integer, ClanHall> getAllAuctionableClanHalls() { final Map<Integer, ClanHall> all = new HashMap<>(); for (int i = 1; i < 12; i++) all.put(i, new ClanHall(i)); return all; } }
class FortSiege { boolean checkIsAttacker(Clan c) { return false; } boolean checkIsDefender(Clan c) { return false; } }
class Castle { final String name; Clan owner; Castle(String name) { this.name = name; } String getName() { return name; } Clan getOwner() { return owner; } int getOwnerId() { return owner == null ? 0 : owner.id; } int getTaxPercent() { return 15; } Castle getSiege() { return this; } boolean checkIsAttacker(Clan c) { return false; } boolean checkIsDefender(Clan c) { return false; } boolean isInProgress() { return name.equals("Rune"); } Calendar getSiegeDate() { final Calendar day = Calendar.getInstance(); day.add(Calendar.DATE, 20); return name.equals("Oren") ? null : day; } }
class CastleManager { static final List<Castle> all = Stream.of("Gludio", "Dion", "Giran", "Oren", "Aden", "Innadril", "Goddard", "Rune", "Schuttgart").map(Castle::new).toList(); static final CastleManager I = new CastleManager(); static CastleManager getInstance() { return I; } List<Castle> getCastles() { return all; } }
class Fort { final String name; Clan owner; Fort(String name) { this.name = name; } String getName() { return name; } Clan getOwnerClan() { return owner; } }
class FortManager { static final List<Fort> all = Stream.of("Shanty,Southern,Hive,Valley,Ivory,Narsell,Bayou,White Sands,Borderland,Swamp,Archaic,Floran,Cloud Mountain,Tanor,Dragonspine,Antharas,Western,Hunters,Aaru,Demon,Monastic".split(",")).map(Fort::new).toList(); static final FortManager I = new FortManager(); static FortManager getInstance() { return I; } List<Fort> getForts() { return all; } }
class Location { final int x, y, z; Location(int x, int y, int z) { this.x = x; this.y = y; this.z = z; } int getX() { return x; } int getY() { return y; } int getZ() { return z; } }
class HuntSpotData { static class HuntSpot { final String name, region; final int min, max, level, mobs, radius = 1500; final String foes = "", roles = ""; final Location entry = new Location(9000, 9000, 0); boolean suits(String role) { return false; } boolean against(String role) { return false; } HuntSpot(String name, int min, int max) { this(name, "Gludio", min, max, min, 40); }
        HuntSpot(String name, String region, int min, int max, int level, int mobs) { this.name = name; this.region = region; this.min = min; this.max = max; this.level = level; this.mobs = mobs; } }
    static final List<HuntSpot> spots = List.of(new HuntSpot("Baraq Orc", 10, 13), new HuntSpot("Forest of the Dead · northwest", 74, 78), new HuntSpot("Garden of Wild Beasts · southeast", 76, 79)); static final HuntSpotData I = new HuntSpotData(); static HuntSpotData getInstance() { return I; } List<HuntSpot> getSpots() { return spots; } int mobsAround(HuntSpot s) { return 40; } static String role(Object p) { return ""; } }
class PhantomPacks { static boolean deadly(Object... o) { return false; } static boolean needsPack(Object... o) { return false; } }
class PhantomText { static String spotName(String s) { return s; } }
class PhantomUi { static String className(Player p) { return "Phoenix Knight"; } }
class PhantomManager { static final PhantomManager I = new PhantomManager(); static PhantomManager getInstance() { return I; } boolean isPhantom(Player p) { return p.id >= 100; } boolean isSecret(Player p) { return false; } }
class PhantomRelations { enum Kind { HUNTED, HEALED, REVIVED, BUFFED, SAVED, DEFENDED, CLAN_HELP, GIFTED, SOLD, DUEL_WIN, DUEL_LOSS, PROMISE_KEPT, MEETING_KEPT, APOLOGIZED, RECONCILED, RESPECTED, FRIENDED } static boolean isHunter(Player p) { return p.id >= 100; } }
class PhantomBiography { static boolean enabled() { return true; } static boolean hidden(String name) { return name.equals("Nobody"); } }
class PhantomBoardTown { static boolean on(String key) { return true; } static boolean autoPlay() { return true; } static boolean teleports() { return true; } static boolean recent() { return true; } static boolean buffs() { return true; } static boolean buffer() { return true; } }
class PhantomBounty { static boolean enabled() { return true; } }
class PhantomBountyBoard { static final String COMMAND = "_bbshubbounty"; }
class PhantomFares { static long fee; static long ticket(Player p, Location to) { return fee; } }
class PhantomWarContacts { PhantomWarContacts(long now) {} String describe(Clan clan) { return clan.getId() % 2 == 0 ? "рядом 3 против 2, Cruma Tower" : ""; } }
class PhantomHunterUi { static final int NEAR_LEVELS = 5; static Map<String, Long> fees(Player p, Collection<String> names) { final Map<String, Long> out = new HashMap<>(); int i = 0; for (String name : names) { if (i++ % 3 != 2) { out.put(name, PhantomFares.fee); } } return out; } static long fee(Player p, String n) { return PhantomFares.fee; } static int flew; static String teleport(Player p, String n, long most) { flew++; return null; } }
class PhantomMarketTowns { static String names(boolean en) { return en ? "Giran, Aden, Rune" : "Гиран, Аден, Руна"; } }
class PhantomCaravan { record View(String from, String to, boolean road, long left, int percent, String driver, int guards, List<String> cargo, Boolean guard, int x, int y, int z) { } static View view; static final PhantomCaravan I = new PhantomCaravan(); static boolean enabled() { return true; } static PhantomCaravan getInstance() { return I; } View view(Player p, long now) { return view; } }
class PhantomCaravanCommand { static final String COMMAND = "_bbshubcaravan"; }
class PhantomCompat { static boolean atWar(Clan a, Clan b) { return a.wars.contains(b.id) && b.id % 2 == 0; } static boolean warDeclaredBy(Clan a, Clan b) { return a.wars.contains(b.id); } }
class PhantomClanWars { static final PhantomClanWars I = new PhantomClanWars(); static PhantomClanWars getInstance() { return I; } String score(Clan c, int id) { return "120 : 118"; } static String requirements() { return PhantomSpeech.en() ? "A war needs a clan of level 3 and 15 members; for hunters' clans the size does not matter." : "Для войны клан должен быть от 3-го уровня и иметь не меньше 15 участников; у клана пешек число участников не важно."; } }
class PhantomClanTrials { static final PhantomClanTrials I = new PhantomClanTrials(); static PhantomClanTrials getInstance() { return I; } String mine(Player p) { return null; } }
class PhantomHunterClans { static final PhantomHunterClans I = new PhantomHunterClans(); static PhantomHunterClans getInstance() { return I; } static boolean isHunterClan(Clan c) { return c != null && c.id != 5; } boolean recruiting(Clan c) { return c.id % 5 != 0; } }
class PhantomClanBoard {
    record Step(String tab, int page, String message, Clan target, String token) { }
    record Hopeful(int id, String name, int level, String profession, boolean picked) { }
    record Recruiting(boolean open, int room, int min, int max, List<String> roles, List<Hopeful> hopefuls, int most, String message, boolean leader, boolean recruiter) { }
    static int levelCap() { return 85; } static int waiting; static List<Hopeful> hopefuls = List.of(); static final PhantomClanBoard I = new PhantomClanBoard(); static PhantomClanBoard getInstance() { return I; }
    int waiting(Player p) { return waiting; }
    Step step(Player p, String[] args) { final boolean ask = args.length > 1 && args[1].equals("confirm"); return new Step("all", 0, "", ask ? ClanTable.getInstance().getClan(12) : null, "token"); }
    Recruiting recruiting(Player p, String[] args) { return new Recruiting(!hopefuls.isEmpty(), 2, 40, 85, List.of("Любые", "Лекари"), hopefuls, 10, "", p.isClanLeader(), p.isClanLeader()); }
    static String refusal(Player p, Clan own, Clan target) { return own.level < 3 || own == target || own.wars.contains(target.id) ? "нет" : null; }
/*combo*/
}
class PhantomConsta { enum Answer { TAKEN, TRIAL, ALREADY, FULL, LEVEL, REFUSED, TWIN, OFF } enum Come { ASKED, NO, ENEMY } Come come(Player p) { return null; } boolean skip(Player p) { return true; } static final List<PhantomConstaModel.Consta> all = new ArrayList<>(); static final PhantomConsta I = new PhantomConsta(); static PhantomConsta getInstance() { return I; } static boolean enabled() { return true; } List<PhantomConstaModel.Consta> all() { return all; } PhantomConstaModel.Consta of(Player p) { return null; }
    static int freeLive(PhantomConstaModel.Consta c) { return 9 - c.seats.size(); } static String week(PhantomConstaModel.Consta c, long now) { return PhantomSpeech.en() ? "Mon, Wed, Fri 20:00" : "пн, ср, пт 20:00"; } static String nextTime(PhantomConstaModel.Consta c, long now, boolean w) { return PhantomSpeech.en() ? "Mon 20:00" : "пн 20:00"; } static Player player(PhantomConstaModel.Seat s) { return s.live ? Player.me : null; }
    Answer apply(Player p, int id) { return Answer.OFF; } boolean leave(Player p) { return false; } }
class PhantomPact { enum Answer { MADE, TAKEN, REFUSED, MANY, OFF } static final PhantomPact I = new PhantomPact(); static PhantomPact getInstance() { return I; } static boolean enabled() { return true; } String mode(String n, Player p) { return "slow"; } Answer make(Player a, Player b, String w) { return Answer.MADE; } boolean cancel(String n, Player p) { return true; } }
record Row(int id, String name) { }
class PhantomRecent { static List<Row> rows = List.of(); static final PhantomRecent I = new PhantomRecent(); static boolean visible(Player a, Player b) { return b != null && a != b; } static PhantomRecent history(Player p) { return I; } List<Row> select(String f) { return rows; } }
class ItemTemplate { final int id; ItemTemplate(int id) { this.id = id; } String getName() { return PhantomScarcity.name(id); } long getReferencePrice() { return 200; } int getId() { return id; } }
class ItemData { static final ItemData I = new ItemData(); static ItemData getInstance() { return I; } ItemTemplate getTemplate(int id) { return new ItemTemplate(id); } }
class PhantomScarcity { static String name(int id) { return id == 57 ? "Adena" : id >= 5000 ? "Sealed Dynasty Breastplate " + id % 100 : id % 2 == 0 ? "Coal" : "Synthetic Cokes of Purity"; } }
class PhantomRequestModel { record Named(int id, String name) { } static final int MAX_OPEN = 5; static long amount(String s) { try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0; } } static long lowest(long price) { return 100; } static long total(long a, long b, long most) { return a * b; } static PhantomMarketQuery fields(String s) { final String[] all = s.split(" *; *"); return new PhantomMarketQuery(true, all[2], amount(all[0]), amount(all[1])); } }
record PhantomMarketQuery(boolean buying, String name, long count, long limit) { }
class PhantomRequestStore { record Request(long id, int item, long amount, long price, int owner, String name, boolean open, long created, long expires, long got, int unpaid) { } }
class PhantomRequests { static List<PhantomRequestStore.Request> own = List.of(); static Map<Integer, Long> due = Map.of(); static final PhantomRequests I = new PhantomRequests(); static PhantomRequests getInstance() { return I; } static boolean enabled() { return true; } List<PhantomRequestStore.Request> own(Player p) { return own; } Map<Integer, Long> waits(Player p) { return due; } String ask(Object... o) { return "готово"; }
    List<PhantomRequestModel.Named> find(String s) { final List<PhantomRequestModel.Named> all = new ArrayList<>(); for (int i = 0; i < (s.equals("coal") ? 1 : 8); i++) all.add(new PhantomRequestModel.Named(1870 + i, "Synthetic Cokes of Purity " + i)); return all; } }
class PhantomCraftChainModel { record Plan(int recipe, long unseal, List<Integer> variants) { } record Need(long count, long top) { } static long offer(long top, long created, long expires, long now) { return top; } }
class PhantomCraftChainStore {
/*order*/
}
class PhantomCraftChain { record Offer(PhantomCraftChainModel.Plan plan, Object recipe, int mp) { int product() { return plan.variants().get(0); } } record Bill(Map<Integer, PhantomCraftChainModel.Need> needs, long fee, double scarcity) { long total() { return 1887410; } }
    static List<Offer> offers = List.of(); static List<PhantomCraftChainStore.Order> orders = List.of(), taken = List.of(); static PhantomCraftChainStore.Order own; static final PhantomCraftChain I = new PhantomCraftChain(); static PhantomCraftChain getInstance() { return I; }
    static boolean enabled() { return true; } static boolean working() { return true; } static long shop(Player p, Offer o) { return 0; } PhantomCraftChainStore.Order own(Player p) { return own; } List<PhantomCraftChainStore.Order> taken(Player p) { return taken; } List<PhantomCraftChainStore.Order> orders() { return orders; } Map<Integer, Offer> offers() { final Map<Integer, Offer> all = new LinkedHashMap<>(); for (Offer one : offers) all.put(one.plan.recipe(), one); return all; } long waits(Player p) { return orders.size(); } Bill bill(Player p, int recipe) { return orders.isEmpty() ? null : new Bill(orders.get(0).needs(), 500000, 1); } String ask(Object... o) { return "готово"; } }
class PhantomPlayerCrafter { static boolean on; static boolean enabled() { return true; } static boolean crafter(Player p) { return on; } static boolean open(Player p) { return on; } static void toggle(Player p) { } }
class MailManager { static int letters; static final MailManager I = new MailManager(); static MailManager getInstance() { return I; } int getInboxSize(int id) { return letters; } boolean hasUnreadPost(Player p) { return letters > 0; } }
class ExShowReceivedPostList { ExShowReceivedPostList(int id) { } }
class ShowMiniMap { ShowMiniMap(int id) { } }
class RadarControl { RadarControl(int a, int b, int x, int y, int z) { } }
class ThreadPool { static void schedule(Runnable r, long ms) { } }
class MapRegionData { static final MapRegionData I = new MapRegionData(); static MapRegionData getInstance() { return I; } String getClosestTownName(Player p) { return "Giran Castle Town"; } }
class RequestJoinParty { static void invite(Object... o) { } }
class RequestFriendInvite { static void invite(Object... o) { } }
interface Chat { void onChat(ChatType t, Player p, String to, String text); }
class ChatHandler { static final ChatHandler I = new ChatHandler(); static ChatHandler getInstance() { return I; } Chat getHandler(ChatType t) { return null; } }
interface IVoicedCommandHandler { boolean onCommand(String c, Player p, String s); }
class VoicedCommandHandler { static final VoicedCommandHandler I = new VoicedCommandHandler(); static VoicedCommandHandler getInstance() { return I; } IVoicedCommandHandler getHandler(String s) { return null; } }
class Blank implements PhantomBoard.Page { public String html(Player p, String[] a) { return ""; } }
class PhantomBoardHome extends Blank { static final PhantomBoardHome INSTANCE = new PhantomBoardHome(); static boolean probing() { return false; } }
class PhantomBoardFavorite extends Blank { static final PhantomBoardFavorite INSTANCE = new PhantomBoardFavorite(); }
class PhantomBoardDay extends Blank { static final PhantomBoardDay INSTANCE = new PhantomBoardDay(); }
class PhantomBoardHerald extends Blank { static final PhantomBoardHerald INSTANCE = new PhantomBoardHerald(); static boolean open() { return true; } }
class PhantomBoardTest { static void start(Object hunters) { } }
class PhantomBoardLine { static String text(Player p) { return ""; } }
"""
