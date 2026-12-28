# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящие страницы доски Alt+B (рамка, главная, закладки, «Мой день», живая строка) на заглушках мира: для test_board_home."""
import re

if __package__:
    from .test_hunter_market_chat import run_java, source
else:
    from test_hunter_market_chat import run_java, source

PAGES = ("Board", "BoardClient", "BoardRows", "BoardSoon", "BoardLine", "BoardFavorite", "BoardDay", "BoardAway", "BoardHome")


def page(name):
    """Класс без пакета и импорта; вложенные типы чужих классов в модели лежат отдельно."""
    text = source(name, "ct26_highfive")
    text = re.sub(r"(?m)^(package|import) .*\n", "", text)
    text = re.sub(r"(?m)^public final class", "final class", text)
    if name != "Board":
        text = re.sub(r"(?<![\w.])Tab\.", "PhantomBoard.Tab.", text)
    if name == "BoardDay":
        text = re.sub(r"(?<![\w.])Act\b", "PhantomBoardRows.Act", text)
    text = re.sub(r"\bZoneId\.(PEACE|SIEGE|PVP)", r"Zone.\1", text)  # в мире два ZoneId: зона Mobius и часовой пояс
    return text.replace("BoardTasks.Row", "Row").replace("java.util.Arrays", "Arrays")


def run_pages(test, check, broken=()):
    """check — тело main. broken — намеренные поломки: (класс без Phantom, было, стало); без них проверка обязана пройти."""
    code = {name: page(name) for name in PAGES}
    code["TeleportLands"] = re.sub(r"(?m)^(package|import) .*\n", "", source("TeleportLands"))
    for name, old, new in broken:
        test.assertEqual(code[name].count(old), 1, f"{name}: {old}")
        code[name] = code[name].replace(old, new)
    run_java(test, IMPORTS + CHECK.replace("//BODY", check) + STUBS + "\n".join(code.values()))


IMPORTS = """import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.*;
"""

CHECK = r"""
class Check {
    static void is(Object want, Object got, String what) { if (!Objects.equals(want, got)) throw new AssertionError(what + ": ждали " + want + ", вышло " + got); }
    static void yes(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    /** Страница ушла игроку: теги закрыты по порядку, влезает в первый кусок пакета. Клиент о кривой разметке не скажет, а нарисует кашу. */
    static String shown(String command) {
        CommunityBoardHandler.sent = null;
        PhantomBoard.open(Player.me, command);
        final String html = CommunityBoardHandler.sent;
        yes(html != null, command + ": страницы нет");
        yes(!html.contains("could not be opened") && !html.contains("Страница не открылась"), command + ": ошибка страницы " + Logged.last);
        whole(command, html);
        return html;
    }
    /** Куда сложить готовые страницы ({@code -Ddump} не нужен: папку ставит тест). */
    static String dump = null;
    static void whole(String what, String html) {
        yes(html.length() < 16250, what + ": знаков " + html.length());
        final Deque<String> open = new ArrayDeque<>();
        final Matcher tag = Pattern.compile("<(/?)(html|body|table|tr|td|font|a)\\b[^>]*>").matcher(html);
        while (tag.find()) {
            if (tag.group(1).isEmpty()) { open.push(tag.group(2)); }
            else if (open.isEmpty() || !open.pop().equals(tag.group(2))) { throw new AssertionError(what + ": теги у «" + html.substring(Math.max(0, tag.start() - 120), tag.end()) + "»"); }
        }
        is(0, open.size(), what + ": не закрыто " + open);
        yes(!html.contains("null") && !html.contains("%navigation%"), what + ": дыра в тексте");
        if (dump != null) { try { java.nio.file.Files.writeString(java.nio.file.Path.of(dump, what + ".html"), html); } catch (Exception e) { throw new RuntimeException(e); } }
    }
    static void put(String name, Player player, String page) { whole(name, PhantomBoard.render(player, "_bbspage " + page)); }
    static PhantomBoardRows.Act act(String label) { return new PhantomBoardRows.Act(label, "bypass _bbshubevents x"); }
    /** Прежние страницы вкладки Home: слова — как у скриптов, самые длинные. */
    static void legacy(String t, Player player, boolean en) {
        final StringBuilder kits = new StringBuilder(PhantomBoardRows.about(en ? "Free, once per character for each grade. Inside: a weapon for your class, armor of your choice, jewelry and 1000 shots." : "Бесплатно, один раз на персонажа на каждый грейд. Внутри оружие по классу, броня на выбор, бижутерия и 1000 сосок."));
        final List<PhantomBoardRows.Act> armor = List.of(new PhantomBoardRows.Act(en ? "Heavy" : "Тяжёлая", "_bbshubkits take ng heavy"), new PhantomBoardRows.Act(en ? "Light" : "Лёгкая", "_bbshubkits take ng light"), new PhantomBoardRows.Act(en ? "Robe" : "Роба", "_bbshubkits take ng robe"));
        kits.append(PhantomBoardRows.kits(List.of(new PhantomBoardRows.Kit(en ? "No grade" : "Без грейда", en ? "from any level" : "с любого уровня", "Voodoo Doll", "Soulshot: No Grade for Beginners x1000", en ? "Already taken" : "Уже получен", armor), new PhantomBoardRows.Kit(en ? "D grade" : "D-грейд", en ? "from level 20" : "с 20-го уровня", "Elven Long Sword", "Soulshot: D-grade x1000", "", armor), new PhantomBoardRows.Kit(en ? "C grade" : "C-грейд", en ? "from level 40" : "с 40-го уровня", "Homunkulus's Sword", "Blessed Spiritshot: C Grade x1000", en ? "Too early" : "Рано", armor))));
        old("kits" + t, player, "_bbshubkits", en ? "Starter kits" : "Стартовые наборы", kits.toString());
        final StringBuilder world = new StringBuilder();
        for (String[] row : en ? new String[][] { { "Played together", "Find a hunting companion or a trader." }, { "Pawns' raid", "Who is going to fight whom, where they gather, how long until the fight." }, { "Item search", "GM shop prices and who sells what in private stores." } } : new String[][] { { "Недавно играли вместе", "Найти напарника по охоте или торговца." }, { "Рейд пешек", "Кто кого собирается бить, где сбор, сколько до боя." }, { "Мир сейчас", "Суперчемпионы, сезонные события и расписание ивентов." } }) { world.append(PhantomBoardRows.open(row[0], row[1], "voice .raid")); }
        old("world" + t, player, "_bbshubworld", en ? "World" : "Мир", PhantomBoardRows.card("", world.toString()));
        final StringBuilder rows = new StringBuilder();
        rows.append(PhantomBoardRows.command(".play", en ? "auto-play window: settings, start, stop. The AutoPlay shortcut on your bar does the same" : "окно автобоя: настройки, пуск и стоп. Ярлык «Автобой» на панели — то же одной кнопкой", en ? "Run" : "Выполнить", "_bbshubhelp run play")).append(PhantomBoardRows.command(".autopots", en ? "auto potions: which potions and at what percent" : "автопоты: какие банки и с какого процента", en ? "Run" : "Выполнить", "_bbshubhelp run autopots")).append(PhantomBoardRows.command(".changepassword", en ? "change account password" : "сменить пароль учётки", "", "")).append(PhantomBoardRows.command("/partymatching", en ? "party matching (Alt+P is not bound on this client)" : "поиск пати (Alt+P на этом клиенте не привязан)", "", ""));
        old("commands" + t, player, "_bbshubhelp", en ? "Commands" : "Команды", PhantomBoardRows.about(en ? "Type commands in chat with a dot: .play, .help. The Run button does the same without chat." : "Команды пишутся в чат с точкой: .play, .help. Кнопка «Выполнить» делает то же без чата.") + PhantomBoardRows.card(en ? "Combat" : "Бой", rows.toString()));
        final List<PhantomBoardRows.Act> tabs = new ArrayList<>();
        for (String[] tab : new String[][] { { "Ивенты", "Events", "" }, { "На день", "Daily", " daily" }, { "На неделю", "Weekly", " weekly" }, { "Валюты", "Currency", " coins" }, { "Магазин", "Shop", " shop" } }) { tabs.add(new PhantomBoardRows.Act(tab[en ? 1 : 0], "bypass _bbshubevents" + tab[2])); }
        final String wallet = PhantomBoardRows.wallet(en ? "Coins: 12500" : "Коины: 12500", en ? "Style Tokens: 40" : "Жетоны стиля: 40");
        final List<PhantomBoardRows.Event> events = new ArrayList<>();
        events.add(new PhantomBoardRows.Event(en ? "Defence — invasion at the gates" : "Оборона — нашествие у ворот", en ? "Starts 20:00, 20 min, coins per wave: from 40" : "Старт 20:00, 20 мин, коинов за волну: от 40", en ? "Sign-up is open" : "Запись открыта", true, List.of(act(en ? "Sign up" : "Записаться"), act(en ? "Details" : "Подробнее"))));
        events.add(new PhantomBoardRows.Event(en ? "Hunger games" : "Голодные игры", en ? "Starts 21:00, 15 min, adena and experience for time and place" : "Старт 21:00, 15 мин, адена и опыт за время и место", en ? "Sign-up opens 10 min before the start" : "Запись откроется за 10 мин до старта", false, List.of(act(en ? "Details" : "Подробнее"))));
        old("events" + t, player, "_bbshubevents", en ? "Events" : "Ивенты", PhantomBoardRows.tabs(tabs, "bypass _bbshubevents") + wallet + PhantomBoardRows.events(events) + PhantomBoardRows.foot(List.of(act(en ? "TvT, DM and CtF arenas" : "Арены TvT, DM и CtF"), act(en ? "Caravan between towns" : "Караван между городами")), 200)
            + PhantomBoardRows.card("", PhantomBoardRows.open(en ? "Master of Enchanting" : "Мастер заточки", en ? "Enchant the Yogi staff, trade it in for a reward. Until 11.10" : "Точи посох Yogi и сдавай за награду. До 11.10", "_bbshubyogi")) + PhantomBoardRows.article("<br><br><font color=\"909090\">" + (en ? "While you are signed up for an event or on its arena, you cannot leave the game." : "Пока ты записан на ивент или стоишь на арене, из игры не выйти.") + "</font>"));
        final String about = en ? "Defeat suitable regular monsters, solo or with a party.<br1>Location: Forest of the Dead (74–78 lvl)" : "Побеждай обычных мобов своего уровня, соло или с пати.<br1>Локация: Forest of the Dead · северо-восток (74–78 ур.)";
        old("contracts" + t, player, "_bbshubevents daily", en ? "Events" : "Ивенты", PhantomBoardRows.tabs(tabs, "bypass _bbshubevents daily") + PhantomBoardRows.about(en ? "Taken today 2 of 5, a new day starts at 06:30" : "Взято сегодня 2 из 5, новый день в 06:30") + PhantomBoardRows.job(new PhantomBoardRows.Job(en ? "Clearing the area" : "Зачистка окрестностей", 37, 150, about, en ? "Reward: 40 Coins" : "Награда: 40 коинов", "", List.of(act(en ? "Go for 12000" : "Туда за 12000"), act(en ? "Track" : "Следить"), act(en ? "Abandon" : "Отказаться"))))
            + PhantomBoardRows.job(new PhantomBoardRows.Job(en ? "Coal" : "Уголь", 300, 300, about, en ? "Reward: 40 Coins" : "Награда: 40 коинов", "", List.of(act(en ? "Claim" : "Получить")))) + PhantomBoardRows.job(new PhantomBoardRows.Job(en ? "Raid" : "Рейд", 0, 1, about, en ? "Reward: 40 Coins" : "Награда: 40 коинов", en ? "abandoned for today" : "отменено на сегодня", List.of())) + PhantomBoardRows.pager(1, 3, "bypass _bbshubevents daily page ") + PhantomBoardRows.foot(List.of(act(en ? "Auto-claim: on" : "Автонаграда: вкл."), act(en ? "Refresh" : "Обновить")), 170));
        old("shop" + t, player, "_bbshubevents shop", en ? "Events" : "Ивенты", PhantomBoardRows.tabs(tabs, "bypass _bbshubevents shop") + wallet + PhantomBoardRows.card(en ? "Shelves" : "Витрины", PhantomBoardRows.good("icon.weapon_dynasty_ancient_sword_i01", en ? "S-grade gear" : "S-снаряжение", en ? "S-grade weapons and armour from level 76. Paid in Coins." : "Оружие и броня S с 76-го уровня. Цена — коины.", en ? "Open" : "Открыть", "bypass _bbshubevents shop open gear") + PhantomBoardRows.good("icon.etc_scroll_of_enchant_weapon_i04", en ? "Upgrades" : "Улучшения", en ? "Blessed and crystal enchant scrolls D–S, top-grade life stones, attribute stones and crystals. Arena goods live here too." : "Благословенные и кристальные свитки D–S, топовые камни жизни, камни и кристаллы атрибута. Сюда же переехали товары арены.", en ? "Open" : "Открыть", "bypass _bbshubevents shop open enhance"))
            + PhantomBoardRows.card(en ? "Style services" : "Услуги стиля", PhantomBoardRows.good("", en ? "Name colour, 30 tokens for 30 days (29 d left)" : "Цвет ника, 30 жетонов на 30 дн. (ещё 29 дн.)", en ? "Everyone sees it. Comes back to white when the time is over." : "Видят все. Когда срок выйдет, ник снова станет белым.", en ? "Renew" : "Продлить", "bypass _bbshubevents style name")));
        old("event" + t, player, "_bbshubevents defence", en ? "Events" : "Ивенты", PhantomBoardRows.tabs(tabs, "bypass _bbshubevents") + PhantomBoardRows.said(en ? "You are signed up." : "Ты записан.") + PhantomBoardRows.article("<font color=\"LEVEL\">" + (en ? "Defence — invasion at the gates" : "Оборона — нашествие у ворот") + "</font><br1>" + (en ? "Invasion at Giran, Aden or Dion gates in a private instance. A leader signs up the whole party; individual sign-up brings only you, without companions." : "Нашествие у ворот Гирана, Адена или Диона в отдельной копии. Лидер записывает всю пати; личная запись переносит только тебя, без напарников.") + "<br1>" + (en ? "Next start: 20:00" : "Ближайший старт: 20:00") + "<br1>" + PhantomBoardRows.small(en ? "Cancel" : "Отменить", "bypass _bbshubevents defence cancel", 130)));
    }
    static void old(String name, Player player, String command, String title, String content) { whole(name, PhantomBoard.wrap(player, command, title, content)); }
    public static void main(String[] args) throws Exception {
//BODY
    }
}
"""

STUBS = r"""
class Logged { static Object last; static { Logger.getLogger("").setUseParentHandlers(false); for (var h : Logger.getLogger("").getHandlers()) Logger.getLogger("").removeHandler(h);
    Logger.getLogger("").addHandler(new Handler() { public void publish(LogRecord r) { last = r.getThrown(); } public void flush() { } public void close() { } }); } }
class PhantomHuntersConfig { static boolean HUNTER_BOARD_TABS = true; static boolean HUNTER_CLAN_TOP = true; static String HUNTERS_SELF_TEST = ""; }
class PhantomSpeech { static boolean english; static boolean en() { return english; } }
class CommunityBoardConfig { static boolean COMMUNITYBOARD_KARMA_DISABLED = true, COMMUNITYBOARD_PEACE_ONLY, COMMUNITYBOARD_COMBAT_DISABLED = true; static int COMMUNITYBOARD_TELEPORT_PRICE; }
class PlayerConfig { static boolean ENABLE_VITALITY = true; }
class ServerConfig { static int SERVER_ID = 1; }
enum Zone { PEACE, SIEGE, PVP }
class CommunityBoardHandler {
    static final CommunityBoardHandler INSTANCE = new CommunityBoardHandler(); static String sent, last, asked;
    static CommunityBoardHandler getInstance() { return INSTANCE; }
    void addBypass(Player p, String title, String bypass) { last = title + "&" + bypass; }
    String removeBypass(Player p) { final String was = last; last = null; return was; }
    void handleParseCommand(String command, Player p) { asked = command; }
    static void separateAndSend(String html, Player p) { sent = html; }
}
class Vars { final Map<String, Object> all = new HashMap<>(); void set(String k, Object v) { all.put(k, v); } void remove(String k) { all.remove(k); }
    String getString(String k, String d) { return (String) all.getOrDefault(k, d); } boolean getBoolean(String k, boolean d) { return (Boolean) all.getOrDefault(k, d); } }
class PlayerStat { static final int MAX_VITALITY_POINTS = 20000; int points = 9000; double times = 2; int getVitalityPoints() { return points; } double getVitalityMultiplier() { return times; } }
class Player {
    static final Player me = new Player(1, "Mama<LLIa>");
    final int id; final String name; int level = 14, karma, x, y; boolean peace, combat, gm, party; Clan clan; long lastAccess; final Vars vars = new Vars(); final PlayerStat stat = new PlayerStat(); final List<Integer> friends = new ArrayList<>(); final List<String> said = new ArrayList<>(); final List<Object> packets = new ArrayList<>();
    Player(int id, String name) { this.id = id; this.name = name; }
    int getObjectId() { return id; } String getName() { return name; } int getLevel() { return level; } int getKarma() { return karma; } int getX() { return x; } int getY() { return y; }
    boolean isInsideZone(Zone z) { return (z == Zone.PEACE) && peace; } void sendMessage(String s) { said.add(s); } void sendPacket(Object p) { packets.add(p); }
    boolean isCastingNow() { return false; } boolean isCastingSimultaneouslyNow() { return false; } boolean isInCombat() { return combat; } boolean isInDuel() { return false; } boolean isInOlympiadMode() { return false; } int getPvpFlag() { return 0; }
    boolean isAlikeDead() { return false; } boolean isOnEvent() { return false; } boolean isInStoreMode() { return false; } boolean isGM() { return gm; } boolean isMageClass() { return true; } boolean isOnline() { return true; } boolean isInvisible() { return false; } boolean isInParty() { return party; }
    int online = 5000; int getOnlineTimeMillis() { return online; } long getExp() { return 62; } long getLastAccess() { return lastAccess; } Clan getClan() { return clan; } Vars getVariables() { return vars; } PlayerStat getStat() { return stat; } List<Integer> getFriendList() { return friends; }
}
class Clan { String name = "Smashora"; int crest = 7; String getName() { return name; } int getCrestId() { return crest; } }
class ClanTable { static final ClanTable I = new ClanTable(); static final Map<Integer, Clan> clans = new TreeMap<>(); static ClanTable getInstance() { return I; } Clan getClan(int id) { return clans.get(id); } Collection<Clan> getClans() { return clans.values(); } }
class Castle { final String name; int owner; Castle(String name) { this.name = name; } String getName() { return name; } int getOwnerId() { return owner; } }
class CastleManager { static final CastleManager I = new CastleManager(); static final List<Castle> castles = new ArrayList<>(List.of(new Castle("Gludio"), new Castle("Giran"), new Castle("Aden"))); static CastleManager getInstance() { return I; } List<Castle> getCastles() { return castles; } }
class World { static final Map<Integer, Player> all = new HashMap<>(); static Player getPlayer(int id) { return all.get(id); } }
class CharInfoTable { static final CharInfoTable I = new CharInfoTable(); static CharInfoTable getInstance() { return I; } String getNameById(int id) { return World.all.containsKey(id) ? World.all.get(id).name : null; } }
class ExperienceData { static final ExperienceData I = new ExperienceData(); static ExperienceData getInstance() { return I; } int getMaxLevel() { return 86; } long getExpForLevel(int level) { return (level - 14) * 100L; } }
class ItemTemplate { String getName() { return "Coal"; } }
class ItemData { static final ItemData I = new ItemData(); static ItemData getInstance() { return I; } ItemTemplate getTemplate(int id) { return new ItemTemplate(); } }
class Location { final int x, y; Location(int x, int y) { this.x = x; this.y = y; } int getX() { return x; } int getY() { return y; } }
class HuntSpot { final int min, max, level, radius = 1000; final String name; final Location entry; String foes = ""; HuntSpot(String name, int min, int max, int level, int x) { this.name = name; this.min = min; this.max = max; this.level = level; entry = new Location(x, 0); } boolean against(String role) { return foes.contains(role); } }
class HuntSpotData { static final HuntSpotData I = new HuntSpotData(); static final List<HuntSpot> spots = new ArrayList<>(List.of(new HuntSpot("Cruma Tower", 40, 45, 42, 10), new HuntSpot("Neutral Zone", 12, 18, 14, 50000), new HuntSpot("Elven Fortress", 11, 16, 13, 9000))); static HuntSpotData getInstance() { return I; } static String role(Player p) { return "mage"; } List<HuntSpot> getSpots() { return spots; } }
class PhantomText { static String spotName(String s) { return s; } }
class PhantomUi { static String className(Player p) { return "Elven Mystic"; } }
class PhantomManager { static final PhantomManager I = new PhantomManager(); static final Set<String> secret = new HashSet<>(); static PhantomManager getInstance() { return I; } boolean isSecret(Player p) { return secret.contains(p.name); } }
class PhantomBiography { static boolean hidden(String name) { return PhantomManager.secret.contains(name); } static boolean hiddenText(String text) { return PhantomManager.secret.stream().anyMatch(text::contains); } }
class PhantomWorldTime { static int day = 1; static int today() { return day; } }
class PhantomBoardTown { static final Set<String> off = new HashSet<>(Set.of("TownBuffer", "TownGmShop")); static boolean tp; static boolean on(String key) { return !off.contains(key); } static boolean buffs() { return on("TownBuffer"); } static boolean buffer() { return buffs(); } static boolean recent() { return true; } static boolean teleports() { return tp; } static boolean autoPlay() { return true; } }
class PhantomBoardFolk { static int stores, ready = 3; static int stores() { return stores; } static List<Player> buffers(Player p, int limit) { final List<Player> all = new ArrayList<>(); for (int i = 0; i < Math.min(limit, ready); i++) { all.add(new Player(100 + i, "Zelenka" + i)); } return all; } static String call(Player p, String name) { return "Спросили: " + name; } }
class PhantomBoardArt { static String show(Player p, String name) { return ""; } }
class PhantomServices { static boolean enabled() { return true; } }
class PledgeCrest { PledgeCrest(int id) { } }
class ShowBoard { }
class HtmlUtil { static String getExpGauge(int w, long a, long b, boolean c) { return ""; } static String getHpGauge(int w, long a, long b, boolean c) { return ""; } static String getMpGauge(int w, long a, long b, boolean c) { return ""; } }
abstract class Blank implements PhantomBoard.Page { public String html(Player p, String[] a) { return a.length > 0 && a[0].equals("fall") ? String.valueOf(((Object) null).hashCode()) : PhantomBoard.title("x", ""); } }
class PhantomBoardHerald extends Blank { static final PhantomBoardHerald INSTANCE = new PhantomBoardHerald(); static boolean on = true; static boolean open() { return on; } static String head; static String headline(Player p) { return head; } }
class PhantomHorde { static String news(){return "";} }
class PhantomBoardPeople { static boolean shown(Player p) { return p != null && !PhantomManager.getInstance().isSecret(p) && !PhantomBiography.hidden(p.getName()); } }
class PhantomBoardPick { static int page(int asked, int count, int size) { return Math.clamp(asked, 0, Math.max(0, (count - 1) / size)); } static <T> List<T> sheet(List<T> all, int page, int size) { return all.subList(Math.min(all.size(), page * size), Math.min(all.size(), (page + 1) * size)); } }
class PhantomBoardKit { static int number(String[] args, int i) { return args.length > i && args[i].matches("\\d{1,9}") ? Integer.parseInt(args[i]) : 0; } static String pager(int page, int count, int size, String command) { return count <= size ? "" : "<table width=505><tr><td>" + ((page + 1) * size < count ? "<button value=\"Дальше\" action=\"bypass " + command + " " + (page + 1) + "\" width=80 height=19 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">" : "") + "</td></tr></table>"; } }
class PhantomBoardLands extends Blank { static String castleName(int i, boolean en) { return i == 2 ? en ? "Giran" : "Гиран" : ""; } static String currency = "аден"; static String currency() { return currency; } static final PhantomBoardLands INSTANCE = new PhantomBoardLands(); }
class PhantomBoardClan extends Blank { static final PhantomBoardClan INSTANCE = new PhantomBoardClan(); }
class PhantomBoardMail extends Blank { static final PhantomBoardMail INSTANCE = new PhantomBoardMail(); }
class PhantomBoardFriends extends Blank { static final PhantomBoardFriends INSTANCE = new PhantomBoardFriends(); }
/** Таблица закладок в памяти: те же три запроса, что шлёт страница. */
class PhantomArchive {
    interface Read<T> { T row(Rs rs) throws SQLException; }
    static class Rs { Object[] row; int getInt(int i) { return (Integer) row[i - 1]; } String getString(int i) { return (String) row[i - 1]; } }
    static final List<Object[]> table = new ArrayList<>(); static int ids; static boolean down;
    static String cut(String text, int length) { return text.length() > length ? text.substring(0, length) : text; }
    static <T> List<T> select(String sql, Read<T> read, Object... args) throws SQLException { if (down) throw new SQLException("нет базы"); final List<T> out = new ArrayList<>(); for (int i = table.size() - 1; i >= 0; i--) { final Rs rs = new Rs(); rs.row = table.get(i); out.add(read.row(rs)); } return out; }
    static int update(String sql, Object... args) { if (sql.startsWith("INSERT")) { table.add(new Object[] { ++ids, args[1], args[2] }); return 1; } final int was = table.size(); table.removeIf(row -> row[2].equals(args[1])); return was - table.size(); }
}
class PhantomEventBoard { record Soon(String name, String title, long start, boolean open, boolean joined) { } static List<Soon> events = List.of(); static List<Soon> soon(Player p) { return events; } }
class X10World { record Upcoming(String id, String title, long start, boolean open, boolean joined) { } static Upcoming next; static Upcoming upcoming(Player p) { return next; } }
record Row(String title, int done, int goal, boolean over, boolean paid) { }
class BoardTasks { static int fee; static int fee(Player p) { return fee; } static boolean on = true, contracts = true, travels; static String locked = ""; static List<Row> rows = List.of(); static boolean enabled() { return on; } static boolean contracts() { return contracts; } static String locked(Player p) { return locked; } static List<Row> today(Player p) { return rows; } static boolean travels(Player p) { return travels; } static String travel(Player p) { return null; } }
class Meeting { final String place; Meeting(String place) { this.place = place; } }
class PhantomMeetings { static final PhantomMeetings I = new PhantomMeetings(); static boolean on = true; static final Map<String, Meeting> all = new LinkedHashMap<>(); static PhantomMeetings getInstance() { return I; } static boolean enabled() { return on; } List<Map.Entry<String, Meeting>> mine(Player p) { return List.copyOf(all.entrySet()); } boolean cancel(String name, Player p) { return all.remove(name) != null; } static String when(Meeting m) { return "сегодня в 20:00"; } }
enum Kind { TOURNAMENT }
record Tradition(int id, Kind kind, String name, String place, long next) { }
class PhantomTraditionModel { static String title(Kind k, boolean en) { return "Турнир"; } }
class PhantomTraditions { static final PhantomTraditions I = new PhantomTraditions(); static final List<Tradition> all = new ArrayList<>(); static final Set<Integer> guest = new HashSet<>(); static PhantomTraditions getInstance() { return I; } List<Tradition> today(long now) { return all; } boolean visits(int id, Player p) { return guest.contains(id); }
    boolean visit(int id, Player p, boolean comes, long now) { if (all.stream().noneMatch(t -> t.id() == id)) return false; if (comes) guest.add(id); else guest.remove(id); return true; } }
class Consta { String leader = "Zerkalo"; }
class PhantomConsta { static final PhantomConsta I = new PhantomConsta(); static boolean enabled() { return false; } static PhantomConsta getInstance() { return I; } Consta of(Player p) { return null; } static long nextAt(Consta c, long now) { return 0; } }
class PhantomPact { static final PhantomPact I = new PhantomPact(); static final Map<String, String> all = new TreeMap<>(); static PhantomPact getInstance() { return I; } static boolean enabled() { return true; } Map<String, String> mine(Player p) { return all; } boolean cancel(String name, Player p) { return all.remove(name) != null; } }
class PhantomBoardTest { static void start(List<Player> online) { } }
class PhantomCraftChain { static boolean working() { return true; } }
class PhantomRequests { static final PhantomRequests I = new PhantomRequests(); static final Map<Integer, Long> all = new HashMap<>(); static PhantomRequests getInstance() { return I; } static boolean enabled() { return true; } Map<Integer, Long> waits(Player p) { return all; } }
record Away(long since, long until, int from, int to, List<String> company) { }
class PhantomAlts { static Away last; static Away lastAway(int id) { return last; } }
class PhantomWelcome { static List<String> notes = List.of(); static long since, until; static int read; static Collection<String> friends; static List<String> lines(Player p, long from, long to, Collection<String> names, int limit) { read++; since = from; until = to; friends = names; return notes.subList(0, Math.min(limit, notes.size())); } }
"""
