# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящие квесты пешек (HunterRealQuests, раздел 4.252): настоящие код модуля, сценарии и диалоги High Five, остальной мир — заглушки."""
import json
import os
from pathlib import Path
import re
import unittest

try:
    from .test_hunter_fishing import package_methods
    from .test_hunter_market_chat import method, run_java
    from .test_hunter_quests_data import DATA, FILE, HEAD, ROOT, geography, run, tool, villagers
except ImportError:
    from test_hunter_fishing import package_methods
    from test_hunter_market_chat import method, run_java
    from test_hunter_quests_data import DATA, FILE, HEAD, ROOT, geography, run, tool, villagers

SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS", ROOT / "servers"))
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
H5 = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom"
GAME = tool.GAME


def talks():
    """Квесты из одних разговоров: номер — имя сценария."""
    text = FILE.read_text(encoding="utf-8")
    return {int(m[1]): m[2] for m in re.finditer(r'<quest id="(\d+)" script="(\w+)"[^>]*>(.*?)</quest>', text, re.S) if "mobs=" not in m[3]}


class RealQuestsTest(unittest.TestCase):
    def test_wiring(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8")
        self.assertIn("\nHunterRealQuests = False\n", ini)
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in modes["switches"] if s["id"] == "realquests"]
        self.assertEqual((switch["key"], switch["bulk"], switch["chronicles"]), ("HunterRealQuests", False, ["ct26_highfive"]))
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        # Квесты из базы — раньше всего, что спросит о них при входе.
        self.assertLess(manager.index("PhantomRealQuests.entered(player);"), manager.index("PhantomQuestTogether.restored(player, now);"))
        # Идёт к менеджеру улучшать пета — квест подождёт: иначе один такт тянул бы его к NPC, другой обратно.
        self.assertIn("!PhantomPetVisit.busy(player, hunter.lastTown, now) && PhantomRealQuests.town(player, now)", (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8"))
        # Пачку и начатый поход по лавкам не рвут. Что можно за героя хозяина, решает сам PhantomRealQuests (test_pilot).
        for call in ("PhantomRealQuests.wantsTown(player, now)", "PhantomRealQuests.town(player, now)"):
            line, = [row for row in manager.splitlines() if call in row]
            self.assertIn("(hunter.enemyId == 0)", line)
            self.assertIn("!PhantomOutcast.child(player)", line)
        # Квест — до прилавков: срок похода по ним считается от захода в город.
        town = manager[manager.index("private void town(Hunter hunter, Player player, long now)"):]
        self.assertLess(town.index("PhantomRealQuests.town(player, now)"), town.index("new PhantomTownStop("))
        # Квест увёл за ворота: к прилавкам — свитком, а не на расстоянии.
        self.assertLess(town.index('goToTown(hunter, player, now, "back from the quest")'), town.index("new PhantomTownStop("))
        # Свиток вернул бы туда же, где стоит (пещера острова Душ), — не тратит.
        self.assertRegex(town, r"final Location shops = hunter\.choresDone \|\| PhantomCompat\.isInTown\(player\) \? null : PhantomReturnTown\.landing\(player, player\);\s*if \(\(shops != null\) && \(player\.calculateDistance2D\(shops\) > SAME_PLACE\)\)\s*\{\s*goToTown\(hunter, player, now, \"back from the quest\"\);")
        # Видно в окне GM, в .watch и в лаунчере.
        self.assertIn('FakePlayerBrain.field(sb, "realQuest", realQuest);', manager)
        for file in (CORE / "PhantomHunterUi.java", H5 / "PhantomWatch.java"):
            self.assertIn("PhantomRealQuests.note(", file.read_text(encoding="utf-8"))
        self.assertIn('realQuest=h.get("realQuest", "")', (ROOT / "launcher/l2hub/api.py").read_text(encoding="utf-8"))
        self.assertIn("x.realQuest", (ROOT / "launcher/l2hub/ui/world.js").read_text(encoding="utf-8"))
        self.assertIn("PhantomRealQuests.paid(player)", manager[manager.index("private static int nextQuest(Player player)"):][:900])

        # За мобами квеста — раньше обычного выбора места; домой к ним же; чужой спот раз в десять минут меняет.
        think = manager[manager.index("private void think(Hunter hunter, Player player, long now)"):]
        self.assertLess(think.index("questSpot(hunter, player, hunter.spot)"), think.index("nearestFreeSpot(player)"))
        line, = [row for row in manager.splitlines() if "PhantomRealQuests.hunts(player, hunter.spot, now)" in row]
        self.assertIn("onSpot(hunter)", line)
        # Уезжая с переросшего места — сперва сдать; с уступленного, отданного и пустого уходит надолго; приказ стратега сильнее квеста.
        self.assertLess(think.index("questSpot(hunter, player, hunter.spot)"), think.index("PhantomRealQuests.parting(player, now)"))
        self.assertLess(think.index("PhantomRealQuests.parting(player, now)"), think.index("nearestFreeSpot(player)"))
        self.assertEqual((manager.count("questShun(hunter, "), manager.count("PhantomRealQuests.ordered(player, target, now);")), (3, 2))
        back = manager[manager.index("private void backToHunt(Hunter hunter, Player player)"):]
        self.assertLess(back.index("questSpot(hunter, player, hunter.spot) == null"), back.index("returns(hunter, player, hunter.spot, now)"))

    def test_struck_on_the_way(self):
        """Между NPC, за воротами, его ударил игрок: дерётся, а не исчезает телепортом. Отдыхать велел стратег — отдыхает."""
        town = method("HunterManager", "private void town(")
        part = town[town.index("\t\t// Настоящий квест (HunterRealQuests): к NPC"):town.index("\t\tif (!hunter.choresDone)\n")]
        run_java(self, STRUCK.replace("/* город */", part))

    def test_roads(self):
        """Каждая дорога первой волны от NPC к NPC на настоящей геодате сервера, по шестнадцать пешек. Прежний поиск, прямо к точке NPC, половину не проходил."""
        server = SERVERS / "ct26_highfive/server"
        if not (server / "game/data/geodata").is_dir() or not (server / "libs/GameServer.jar").is_file():
            self.skipTest("нужен собранный сервер High Five с геодатой: L2HUB_TEST_SERVERS")
        # 175 и 283 — с охотой, но дорога у них та самая: с круглой площади камаэлей в узкий проход поиск не находил, пока не шёл в обход через другую её точку.
        wave = {*talks(), 175, 283}
        rows = tool.roads(server, wave)
        self.assertEqual({row[0] for row in rows}, wave)
        # От Нерупы и из зала вождя орков — свитком в деревню и оттуда; Zenya стоит на помосте без хода, с ней говорят снизу.
        known = {(160, 30370, 30147): "SCROLL", (4, 30566, 30578): "SCROLL", (172, "город", 32140): "BELOW"}
        for quest, start, npc, done, tries, _, _, why in rows:
            self.assertEqual({w.split()[0] for w in why} - {known.get((quest, start, npc))}, set(), (quest, start, npc, done, tries, why))

    def test_place(self):
        run_java(self, PLACE + method("HunterManager", "static boolean questSuits(") + method("HunterManager", "private HuntSpot questSpot(") + method("HunterManager", "private List<HuntSpot> questFree(") + method("HunterManager", "boolean questOpen(") + method("HunterManager", "private static void questShun(") + method("HunterManager", "private static boolean outgrown(HuntSpot spot, int level, int shy") + "\n}")

    def test_stub_matches(self):
        self.assertEqual(package_methods(CORE / "PhantomRealQuests.java") - package_methods(H5 / "PhantomRealQuests.java"), set())
        self.assertEqual(len(package_methods(CORE / "PhantomRealQuests.java")), 16)

    def test_first_wave(self):
        self.assertEqual(sorted(talks()), [1, 2, 4, 5, 7, 8, 9, 10, 160, 168, 172, 174])

    def test_pilot(self):
        """Герой хозяина под ИИ: доводит начатое им, перед выбором, платой и чужой вещью останавливается, из журнала не бросает ничего."""
        people = "\n".join(f"{n} {x} {y} {z}" for n, (x, y, z) in villagers().items())
        scripts = re.findall(r'<quest id="\d+" script="(\w+)"', FILE.read_text(encoding="utf-8"))
        start, helpers = FIELD[:FIELD.index("        final Set<Integer> played")], FIELD[FIELD.index("    static final List<Player> crowd"):]
        run(self, HELP + start + PILOT + helpers, scripts, MODULE, {**STUBS, **geography(self), "npcs.txt": people})

    def test_pilot_wiring(self):
        manager = (CORE / "PhantomHunterManager.java").read_text(encoding="utf-8")
        back = method("HunterManager", "public void releaseGuest(")
        self.assertLess(back.index("finally"), back.index("PhantomRealQuests.released(player);"))
        self.assertLess(back.index("PhantomRealQuests.released(player);"), back.index("PhantomGuests.close(player);"))
        doing = method("HunterManager", "String guestDoing(")
        self.assertLess(doing.index("PhantomRealQuests.doing("), doing.index("selling loot"))
        self.assertIn("PhantomRealQuests.report(session.hero, session.lock)", (H5 / "PhantomAltsCommand.java").read_text(encoding="utf-8"))
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8")
        self.assertIn("\nHunterPilotQuests = True\nHunterPilotNewQuests = False\n", ini)
        # Самопроверка сперва поднимает журнал из базы: иначе затёрла бы «сдан» и потеряла остальные квесты из виду.
        check = (H5 / "PhantomPilotTest.java").read_text(encoding="utf-8")
        self.assertIn("PhantomQuestStates.broken(session.hero) ? null : PhantomRealQuests.ownerTakes(session.hero)", check)
        # Всё, что герою дают не за охоту и не за его деньги, — вещь хозяина; считает ближняя к сумке врезка.
        world = (H5.parent / "world/X10World.java").read_text(encoding="utf-8")
        body = world[world.index("public static void itemObtained("):]
        self.assertTrue(body.split("{", 1)[1].lstrip().startswith("org.l2jmobius.gameserver.managers.phantom.PhantomGuests.received(player, process, itemId, count);"))
        self.assertLess(manager.index("PhantomHunterOutfit.spareGifts(player);"), manager.index("think(hunter, player, now);\n\t\t\tPhantomClassCards.settle(player, now);\n\t\t}\n\t\tcatch (Exception e)\n\t\t{\n\t\t\tLOGGER.log(Level.WARNING, getClass().getSimpleName() + \": \" + hunter.template.getName() + \" (guest)"))
        # Брошенное живым на землю помнит слушатель сервера, а не ключ событий; адена товарища на билет — единственное исключение из «дали — хозяйское».
        start = world[world.index("static synchronized void start("):]
        self.assertLess(start.index("PhantomGuests.dropped(event.getPlayer(), event.getItem())"), start.index("if (enabled || clockStopped"))
        lend = method("Fares", "private static boolean lend(")
        self.assertLess(lend.index("PhantomCompat.transferItem("), lend.index("PhantomGuests.lent(to, amount);"))
        # Свиток за героя — по цене и только на свободные деньги.
        self.assertIn("(PhantomGuests.purse(player) >= price)", method("HunterManager", "static boolean payScroll("))

    def test_village(self):
        if not (DATA / "spawns").is_dir():
            self.skipTest("задайте L2HUB_H5_DATA — dist/game/data исходников High Five")
        people = "\n".join(f"{n} {x} {y} {z}" for n, (x, y, z) in villagers().items())
        run(self, HELP + VILLAGE, talks().values(), MODULE, {**STUBS, "npcs.txt": people})

    def test_field(self):
        """Каждый квест с охотой, которому нашлось место: взял, набил на месте, сдал — каждой расой."""
        people = "\n".join(f"{n} {x} {y} {z}" for n, (x, y, z) in villagers().items())
        scripts = re.findall(r'<quest id="\d+" script="(\w+)"', FILE.read_text(encoding="utf-8"))
        self.table = run(self, HELP + FIELD, scripts, MODULE, {**STUBS, **geography(self), "npcs.txt": people})


MODULE = ("PhantomQuestTalk", "PhantomRealQuestModel", "PhantomRealQuests", "PhantomQuestStates")
P = GAME + "managers/phantom/"
STRUCK = r"""
class Check {
    static final List<String> did = new ArrayList<>(); static boolean fights = true;
    static class Stop { boolean idle() { return true; } } static class Hunter { boolean questWalk, choresDone; int enemyId; long afkUntil, lastTown, lastActive, phaseUntil; Stop townStop; Object shopping; }
    static class Player { boolean combat, town; double calculateDistance2D(Location l) { return l.far; } boolean isInCombat() { return combat; } Player getAI() { return this; } void setIntentionActive() { did.add("calm"); } }
    static void endFight(Hunter h, Player p) { did.add("end"); h.enemyId = 0; }
    static class PhantomOutcast { static boolean child(Player p) { return false; } } static class PhantomPackTown { enum Stage { NONE } } static class PhantomPetVisit { static boolean busy(Player p, long town, long now) { return false; } }
    static class PhantomRealQuests { static boolean busy = true; static boolean town(Player p, long now) { if (busy) did.add("quest"); return busy; } }
    static final int SAME_PLACE = 1500; static class Location { int far; } static class PhantomReturnTown { static int far = 9000; static Location landing(Player p, Player at) { final Location l = new Location(); l.far = far; return l; } }
    static class PhantomCompat { static boolean isInTown(Player p) { return p.town; } } static class AutoUseTaskManager { static AutoUseTaskManager getInstance() { return new AutoUseTaskManager(); } void stopAutoUseTask(Player p) { } }
    boolean fight(Hunter h, Player p, long now) { did.add("fight"); if (!fights) h.enemyId = 0; return fights; } static void stop(Player p) { did.add("stop"); } static void goToTown(Hunter h, Player p, long now, String why) { did.add("teleport"); }
    void town(Hunter hunter, Player player, long now) { final PhantomPackTown.Stage pack = PhantomPackTown.Stage.NONE;
/* город */
        did.add("chores");
    }
    static String tick(Check m, Hunter h, Player p, long now) { did.clear(); m.town(h, p, now); return String.join(" ", did); }
    public static void main(String[] args) {
        final Check m = new Check(); final Hunter h = new Hunter(); final Player p = new Player();
        assert tick(m, h, p, 1000).equals("quest") && h.questWalk;
        h.enemyId = 5; p.combat = true; assert tick(m, h, p, 3000).equals("fight") && h.phaseUntil >= 11000 : did; assert tick(m, h, p, 5000).equals("fight");
        fights = false; assert tick(m, h, p, 7000).equals("fight stop") && h.questWalk : did; assert tick(m, h, p, 9000).equals("quest") : "драка кончилась — дальше по квесту";
        fights = true; h.enemyId = 5; p.town = true; assert tick(m, h, p, 9500).equals("end calm stop") && h.questWalk : "за обидчиком по деревне не бегает: " + did; assert tick(m, h, p, 9700).equals("quest"); p.town = false;
        PhantomRealQuests.busy = false; assert tick(m, h, p, 11000).equals("teleport") && !h.questWalk : did;
        // Пещера острова Душ: свиток вернёт в неё же — остаётся и не платит.
        PhantomReturnTown.far = 400; h.questWalk = true; assert tick(m, h, p, 12000).equals("chores") && !h.questWalk : did; PhantomReturnTown.far = 9000;
        PhantomRealQuests.busy = true; h.questWalk = false; p.town = true; h.afkUntil = 20000; assert tick(m, h, p, 13000).equals("chores") : "отдыхает"; assert tick(m, h, p, 21000).equals("quest");
    }
}
"""
PLACE = r"""
import java.util.function.ToIntFunction;
class Check {
    static class HuntSpot { final String name; final int level, min, max, crowd; final Player entry; HuntSpot(String n, int lv, int x, int crowd) { name = n; level = lv; min = lv - 1; max = lv + 1; entry = new Player(); entry.x = x; this.crowd = crowd; } }
    static class Hunter { boolean guest; HuntSpot badSpot, questShun, spot; long badUntil, questShunUntil; }
    static class PhantomTemplate { boolean isReckless() { return false; } }
    static class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String n) { return null; } }
    static class Player { int x, level = 6; int getLevel() { return level; } String getName() { return "Pine"; } double calculateDistance2D(Player o) { return Math.abs(x - o.x); } }
    static class PhantomRealQuests { static List<HuntSpot> places = List.of(); static List<HuntSpot> places(Player p, long now) { return places; } }
    static class PhantomHardSpots { static HuntSpot deadly; static boolean avoid(Player p, HuntSpot s, long now) { return s == deadly; } }
    static class PhantomHuntersConfig { static int HUNTERS_PER_SPOT = 3; }
    static final Map<String, Hunter> _hunters = new HashMap<>(); static final long NO_WAY = 1800000;
    static Check getInstance() { return new Check(); } static int shy; int shy(Player p) { return shy; } static int early(PhantomTemplate t) { return 4; }
    static ToIntFunction<HuntSpot> crowds(Player p) { return spot -> spot.crowd; } static boolean poor; static List<HuntSpot> affordable(Player p, List<HuntSpot> places) { return poor ? List.of() : places; }
    public static void main(String[] args) {
        final HuntSpot far = new HuntSpot("far", 6, 9000, 0), near = new HuntSpot("near", 7, 500, 2), full = new HuntSpot("full", 6, 10, 3), late = new HuntSpot("late", 1, 20, 0), early = new HuntSpot("early", 9, 30, 0), other = new HuntSpot("other", 6, 0, 0);
        final Check m = new Check(); final Hunter h = new Hunter(); final Player p = new Player(); PhantomRealQuests.places = List.of(far, near, full, late, early);
        assert m.questSpot(h, p, other) == near : "ближнее из свободных и по уровню"; assert m.questSpot(h, p, null) == near; assert m.questSpot(h, p, far) == null : "уже на месте — не гоняет к ближнему";
        PhantomHardSpots.deadly = near; assert m.questSpot(h, p, other) == far; PhantomHardSpots.deadly = null; h.badSpot = near; h.badUntil = Long.MAX_VALUE; assert m.questSpot(h, p, other) == far; h.badSpot = null;
        h.spot = near; questShun(h, System.currentTimeMillis()); assert m.questSpot(h, p, other) == far : "уступленное и пустое — полчаса мимо"; _hunters.put("pine", h); assert m.questOpen(p, List.of(far), 0) && m.questOpen(p, List.of(near, full), 0) : "уже стоит на месте квеста"; h.spot = other; assert !m.questOpen(p, List.of(near, full), System.currentTimeMillis()) : "занято и уступлено"; h.questShun = null; assert m.questOpen(p, List.of(near), 0) && !m.questOpen(p, List.of(full, early), 0);
        poor = true; assert m.questSpot(h, p, other) == null; poor = false;
        shy = 4; assert m.questSpot(h, p, other) == late : "после смертей — где мобы слабее"; shy = 0; p.level = 11; assert m.questSpot(h, p, other) == near || m.questSpot(h, p, other) == early; PhantomRealQuests.places = List.of(); assert m.questSpot(h, p, other) == null;
    }
"""
STUBS = {
    "org/l2jmobius/commons/database/DatabaseFactory.java": r"""package org.l2jmobius.commons.database;
import java.lang.reflect.Proxy; import java.sql.*; import java.util.*;
/** character_quests — та же таблица, куда пишет QuestState. */
public class DatabaseFactory {
    public static boolean broken;
    public static Connection getConnection() throws SQLException { if (broken) throw new SQLException("база молчит"); return make(Connection.class); }
    private static List<String[]> rows; private static int index;
    private static <T> T make(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(DatabaseFactory.class.getClassLoader(), new Class<?>[] { type }, (o, m, a) -> switch (m.getName()) {
            case "prepareStatement" -> make(PreparedStatement.class);
            case "executeQuery" -> { rows = new ArrayList<>(); index = -1; org.l2jmobius.gameserver.mechanics.script.Quest.DB.forEach((quest, vars) -> vars.forEach((var, value) -> rows.add(new String[] { quest, var, value }))); yield make(ResultSet.class); }
            case "next" -> ++index < rows.size();
            case "getString" -> rows.get(index)[(Integer) a[0] - 1];
            default -> null;
        }));
    }
}
""",
    GAME + "config/custom/PhantomHuntersConfig.java": "package org.l2jmobius.gameserver.config.custom;\npublic class PhantomHuntersConfig { public static boolean HUNTER_REAL_QUESTS, HUNTER_PET_QUESTS, HUNTER_BABY_PETS = true, HUNTER_PILOT_QUESTS = true, HUNTER_PILOT_NEW_QUESTS, HUNTER_PROFESSION_QUESTS, HUNTER_QUEST_TOGETHER; public static int[] HUNTER_QUEST_LEVELS = { 6, 10, 14, 17, 20, 23 }; }\n",
    GAME + "config/ServerConfig.java": "package org.l2jmobius.gameserver.config;\npublic class ServerConfig { public static java.io.File DATAPACK_ROOT; }\n",
    GAME + "data/xml/MapRegionData.java": r"""package org.l2jmobius.gameserver.data.xml;
import java.util.*; import org.l2jmobius.gameserver.entity.Location; import org.l2jmobius.gameserver.entity.actor.*; import org.l2jmobius.gameserver.entity.zone.type.RespawnZone; import org.l2jmobius.gameserver.managers.ZoneManager;
public class MapRegionData {
    public static Location town; /** Точек у деревни несколько, сервер бросает на случайную: здесь — по очереди. */ public static final List<Location> SQUARE = new ArrayList<>(); private static int turn; public static final Map<String, Integer> TILES = new HashMap<>(); public static final Map<String, Location> REGIONS = new HashMap<>();
    public static MapRegionData getInstance() { return new MapRegionData(); }
    /** Как у сервера: в зоне возврата он спрашивает расу, а у NPC её нет, — и отвечает Говорящим островом. */
    public Location getTeleToLocation(Object who, Object where) { return (who instanceof Npc npc) && REGIONS.containsKey("talking_island_town") && (ZoneManager.getInstance().getZone(npc.x, npc.y, npc.z, RespawnZone.class) != null) ? REGIONS.get("talking_island_town") : SQUARE.isEmpty() ? town : SQUARE.get(turn++ % SQUARE.size()); }
    public int getMapRegionLocId(int x, int y) { return TILES.getOrDefault(((x >> 15) + 20) + " " + ((y >> 15) + 18), 0); }
    public Location getSpawnLocByRegionName(String name) { return REGIONS.get(name); }
    public String getMapRegionTown(String name) { return name; }
    public String getClosestTownName(Object who) { return "по клетке"; }
}
""",
    GAME + "entity/zone/type/RespawnZone.java": r"""package org.l2jmobius.gameserver.entity.zone.type;
import java.util.*; import org.l2jmobius.gameserver.entity.actor.Player; import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
public class RespawnZone {
    final int low, high; final int[][] nodes; final Map<Race, String> points = new EnumMap<>(Race.class);
    public RespawnZone(String row) { final String[] r = row.split(" "); low = Integer.parseInt(r[0]); high = Integer.parseInt(r[1]); nodes = Arrays.stream(r[2].split(",")).map(n -> new int[] { Integer.parseInt(n.split(":")[0]), Integer.parseInt(n.split(":")[1]) }).toArray(int[][]::new); for (String one : r[3].split(",")) points.put(Race.valueOf(one.split(":")[0]), one.split(":")[1]); }
    public Map<Race, String> getAllRespawnPoints() { return points; } public String getRespawnPoint(Player p) { return points.get(p.getRace()); }
    public boolean holds(int x, int y, int z) {
        if (z < low || z > high) return false;
        if (nodes.length == 2) return x >= Math.min(nodes[0][0], nodes[1][0]) && x <= Math.max(nodes[0][0], nodes[1][0]) && y >= Math.min(nodes[0][1], nodes[1][1]) && y <= Math.max(nodes[0][1], nodes[1][1]);
        boolean in = false; for (int i = 0, k = nodes.length - 1; i < nodes.length; k = i++) if ((nodes[i][1] > y) != (nodes[k][1] > y) && x < (double) (nodes[k][0] - nodes[i][0]) * (y - nodes[i][1]) / (nodes[k][1] - nodes[i][1]) + nodes[i][0]) in = !in; return in;
    }
}
""",
    GAME + "managers/ZoneManager.java": r"""package org.l2jmobius.gameserver.managers;
import java.util.*; import org.l2jmobius.gameserver.entity.zone.type.RespawnZone;
public class ZoneManager { public static final List<RespawnZone> ZONES = new ArrayList<>(); public static ZoneManager getInstance() { return new ZoneManager(); } public <T> T getZone(int x, int y, int z, Class<T> type) { return type.cast(ZONES.stream().filter(zone -> zone.holds(x, y, z)).findFirst().orElse(null)); } }
""",
    P + "PhantomReturnTown.java": (CORE / "PhantomReturnTown.java").read_text(encoding="utf-8"),
    GAME + "entity/actor/enums/player/TeleportWhereType.java": "package org.l2jmobius.gameserver.entity.actor.enums.player;\npublic enum TeleportWhereType { TOWN }\n",
    GAME + "taskmanagers/AutoPlayTaskManager.java": "package org.l2jmobius.gameserver.taskmanagers;\npublic class AutoPlayTaskManager { public static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); } public void stopAutoPlay(Object p) { } }\n",
    GAME + "taskmanagers/AutoUseTaskManager.java": "package org.l2jmobius.gameserver.taskmanagers;\npublic class AutoUseTaskManager { public static AutoUseTaskManager getInstance() { return new AutoUseTaskManager(); } public void stopAutoUseTask(Object p) { } }\n",
    P + "PhantomHunterOutfit.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomHunterOutfit { static long spareAdena(org.l2jmobius.gameserver.entity.actor.Player p) { return p.getAdena() - 80000; } static int wornGrade(org.l2jmobius.gameserver.entity.item.instance.Item weapon) { return weapon == null ? -1 : 1; } static Object victimOf(org.l2jmobius.gameserver.entity.actor.instance.Monster m) { return m.victim; } }\n",
    P + "PhantomProfessionQuest.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomProfessionQuest { static int blows; static void attack(org.l2jmobius.gameserver.entity.actor.Player p, org.l2jmobius.gameserver.entity.actor.instance.Monster m) { blows++; } }\n",
    P + "HuntSpotData.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass HuntSpotData { static class HuntSpot { String name; int min, max, radius; org.l2jmobius.gameserver.entity.Location entry; public String toString() { return name; } } static java.util.List<HuntSpot> SPOTS = java.util.List.of(); static HuntSpotData getInstance() { return new HuntSpotData(); } java.util.List<HuntSpot> getSpots() { return SPOTS; } }\n",
    "org/l2jmobius/commons/threads/ThreadPool.java": "package org.l2jmobius.commons.threads;\npublic class ThreadPool { public static boolean defer; public static final java.util.ArrayDeque<Runnable> LATER = new java.util.ArrayDeque<>(); public static void execute(Runnable r) { if (defer) LATER.add(r); else r.run(); } }\n",
    GAME + "geoengine/GeoEngine.java": "package org.l2jmobius.gameserver.geoengine;\npublic class GeoEngine { public static GeoEngine getInstance() { return null; } }\n",
    # Настоящие дороги — test_roads: здесь только место у NPC и «пешком не дойти» оттуда, откуда скажет проверка.
    P + "PhantomQuestRoad.java": r"""package org.l2jmobius.gameserver.managers.phantom;
import java.util.List; import org.l2jmobius.gameserver.entity.Location; import org.l2jmobius.gameserver.geoengine.GeoEngine;
class PhantomQuestRoad { static final int PLACES = 8; static java.util.function.Predicate<Location> wall = from -> false; /** Проверка дорог при старте: откуда к кому хода нет. */ static java.util.function.BiPredicate<Location, Location> cut = (from, npc) -> false;
    static List<Location> find(GeoEngine geo, Location from, Location npc, int who, int instance, List<Location> square) { return wall.test(from) || (square.isEmpty() && cut.test(from, npc)) ? null : List.of(new Location(npc.x - 200, npc.y, npc.z), new Location(npc.x + 60 + (who * 20), npc.y + 10, npc.z)); }
    static boolean talks(GeoEngine geo, Location at, Location npc, int instance) { return (Math.hypot(at.x - npc.x, at.y - npc.y) <= 240) && (at.z == npc.z); } }
""",
    GAME + "entity/item/ItemTemplate.java": "package org.l2jmobius.gameserver.entity.item;\npublic record ItemTemplate(int id) { public String getName() { return \"Item\" + id; } }\n",
    GAME + "data/xml/ItemData.java": "package org.l2jmobius.gameserver.data.xml;\npublic class ItemData { public static ItemData getInstance() { return new ItemData(); } public org.l2jmobius.gameserver.entity.item.ItemTemplate getTemplate(int id) { return new org.l2jmobius.gameserver.entity.item.ItemTemplate(id); } }\n",
    P + "PhantomTemplate.java": "package org.l2jmobius.gameserver.managers.phantom;\npublic class PhantomTemplate { }\n",
    P + "PhantomData.java": "package org.l2jmobius.gameserver.managers.phantom;\npublic class PhantomData { static PhantomTemplate soon; public static PhantomData getInstance() { return new PhantomData(); } public PhantomTemplate getTemplate(String name) { return soon; } }\n",
    P + "PhantomPets.java": "package org.l2jmobius.gameserver.managers.phantom;\nimport org.l2jmobius.gameserver.entity.actor.Player;\npublic class PhantomPets { static int fresh; static boolean babies() { return org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.HUNTER_BABY_PETS; } static boolean owned(Player p) { return java.util.stream.Stream.of(6648, 6650, 10311, 10313).anyMatch(id -> p.getInventory().getItemByItemId(id) != null); } static boolean servitorAhead(PhantomTemplate path) { return path != null; } static void improved(Player p) { fresh++; } }\n",
    P + "HunterShopPrices.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass HunterShopPrices { static long buyPrice(int id) { return 315000; } }\n",
    P + "PhantomTownLedger.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomTownLedger { static org.l2jmobius.gameserver.entity.item.instance.Item buy(org.l2jmobius.gameserver.entity.actor.Player p, org.l2jmobius.gameserver.entity.actor.Npc npc, int id, long count, long cost) { if (p.getAdena() < cost) return null; p.bag.merge(57, -cost, Long::sum); p.bag.merge(id, count, Long::sum); return p.getInventory().getItemByItemId(id); } }\n",
    P + "PhantomBanter.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomBanter { static boolean near; static boolean audience(Object p) { return near; } }\n",
    P + "PhantomSpeech.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomSpeech { static boolean en; static boolean en() { return en; } static String format(String line, Object... args) { return String.format(line, args); } }\n",
    P + "PhantomChat.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomChat { static final java.util.List<String> SAID = new java.util.ArrayList<>(); static PhantomChat getInstance() { return new PhantomChat(); } void hunterSay(Object p, String text, String topic) { SAID.add(text); } }\n",
    P + "PhantomEvents.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomEvents { static PhantomEvents getInstance() { return new PhantomEvents(); } static Object busy; boolean isBusy(Object p) { return p == busy; } }\n",
    P + "PhantomGuests.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomGuests { static Object guest; static java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock(); static boolean watched = true; static long floor; static boolean is(Object p) { return p != null && p == guest; } static boolean watched(Object p) { return watched; } static java.util.concurrent.locks.ReentrantLock lock(org.l2jmobius.gameserver.entity.actor.Player p) { return lock; } static long purse(org.l2jmobius.gameserver.entity.actor.Player p) { return Math.max(0, p.getAdena() - floor); } }\n",
    P + "PhantomCompat.java": "package org.l2jmobius.gameserver.managers.phantom;\nclass PhantomClanStock { static boolean isLoan(Object p, Object item) { return false; } }\nclass PhantomCompat { static boolean town = true; static boolean isInTown(org.l2jmobius.gameserver.entity.actor.Player p) { return town; } static int expertiseLevel(org.l2jmobius.gameserver.entity.actor.Player p) { return p.level >= 20 ? 1 : 0; } static int saves; static void store(Object p) { saves++; } static boolean farKill(org.l2jmobius.gameserver.entity.actor.Player p, org.l2jmobius.gameserver.entity.actor.instance.Monster m) { for (var q : org.l2jmobius.gameserver.managers.ScriptManager.SCRIPTS.values()) if (q.kills.contains(m.getId()) && (q.getQuestState(p, false) != null)) q.onKill(m, p, false); return true; } }\n",
    P + "PhantomHunterManager.java": r"""package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.Location; import org.l2jmobius.gameserver.entity.actor.Player;
class PhantomHunterManager { static java.util.List<Player> world = java.util.List.of(); java.util.List<Player> inWorld() { return world; } static boolean open = true, pays = true; static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } boolean questOpen(Player p, java.util.Collection<HuntSpotData.HuntSpot> places, long now) { return open; } static boolean payTrip(Player p, Location to) { return pays; } static boolean payScroll(Player p) { return pays; } /** После смертей: мобы на столько слабее ещё не переросшие. */ static int shy; static boolean questSuits(Player p, HuntSpotData.HuntSpot spot) { return ((p.level - shy) <= spot.max + 3) && (p.level >= spot.min - 4); } static int roads; static void giveRoute(Player p, java.util.List<Location> road) { roads++; p.route = new java.util.ArrayList<>(road); }
    /** По точкам, как живой: на каждой останавливается. */
    static boolean runRoute(Player p, Location to) { if (p.stuck) return false; while (!p.route.isEmpty() && p.calculateDistance2D(p.route.get(0)) <= 150) p.route.remove(0); p.goal = p.route.isEmpty() ? to : p.route.get(0); return true; } }
""",
}

HELP = HEAD + r"""
import java.nio.file.Files; import java.util.logging.*;
import org.l2jmobius.commons.database.DatabaseFactory; import org.l2jmobius.gameserver.config.ServerConfig; import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable; import org.l2jmobius.gameserver.data.xml.MapRegionData; import org.l2jmobius.gameserver.entity.Location;
public class Check {
    static final Logger logger = Logger.getLogger("org.l2jmobius.gameserver.managers.phantom.PhantomRealQuests"), states = Logger.getLogger("org.l2jmobius.gameserver.managers.phantom.PhantomQuestStates");
    static final List<String> log = new ArrayList<>(); static long now = 1_800_000_000_000L; static int ids = 100;
    static Player pawn(int level, int classId, int nearNpc) {
        final Player p = new Player(level, classId); p.id = ids++; for (int i = 0; !PhantomRealQuestModel.likes(p.name = "Pine" + i); i++) { }
        final Npc npc = SpawnTable.NPCS.get(nearNpc); p.x = npc.x + 900; p.y = npc.y + 700; p.bag.put(57, 100L); PhantomRealQuests.entered(p); return p;
    }
    static void fresh() { org.l2jmobius.gameserver.mechanics.script.Quest.DB.clear(); log.clear(); PhantomCompat.saves = 0; now += 3600000L; }
    static boolean tick(Player p) { now += 2000; p.step(); return PhantomRealQuests.town(p, now); }
    static int run(Player p, int ticks) { int busy = 0; for (int i = 0; i < ticks; i++) busy += tick(p) ? 1 : 0; return busy; }
    static boolean done(Player p, String script) { final QuestState q = p.getQuestState(script); return q != null && q.isCompleted(); }
    static boolean on(Player p, String script) { final QuestState q = p.getQuestState(script); return q != null && q.isStarted(); }
    /** Вышел и вошёл: тот же персонаж, вещи и переменные, а квестов в памяти нет. */
    static Player again(Player p) { final Player q = new Player(p.level, p.job.getId()); q.id = p.id; q.name = p.name; q.x = p.x; q.y = p.y; q.exp = p.exp; q.bag.putAll(p.bag); q.vars.putAll(p.vars); PhantomRealQuests.entered(q); return q; }
    static boolean said(String part) { return log.stream().anyMatch(line -> line.contains(part)); }

    static void world(String[] args) throws Exception {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() { public void publish(LogRecord r) { log.add(r.getMessage()); } public void flush() { } public void close() { } });
        states.setLevel(Level.OFF);
        org.l2jmobius.gameserver.mechanics.script.Quest.pages = Path.of(args[0]); ServerConfig.DATAPACK_ROOT = Path.of(args[1]).getParent().getParent().toFile();
        for (String row : Files.readAllLines(Path.of(args[2], "npcs.txt"))) { final String[] r = row.split(" "); final int id = Integer.parseInt(r[0]); final Npc npc = new Npc(id, Integer.parseInt(r[1]), Integer.parseInt(r[2])); npc.z = Integer.parseInt(r[3]); SpawnTable.NPCS.put(id, npc); }
        for (String name : List.of("ai.others.NewbieGuide.NewbieGuide", "quests.Dummy.Q00057_NewbieShots")) { final var q = (org.l2jmobius.gameserver.mechanics.script.Quest) Class.forName(name).getConstructor().newInstance(); ScriptManager.SCRIPTS.put(q.getName(), q); }
    }
"""

VILLAGE = r"""
    public static void main(String[] args) throws Exception {
        world(args);
        final var all = PhantomRealQuestModel.read(new File(args[1])); final List<PhantomRealQuestModel.Quest> talks = all.values().stream().filter(PhantomRealQuestModel.Quest::talks).toList();
        for (var q : talks) { final var script = (org.l2jmobius.gameserver.mechanics.script.Quest) Class.forName("quests." + q.script() + "." + q.script()).getConstructor().newInstance(); ScriptManager.SCRIPTS.put(q.script(), script); }

        // Ключ выключен: ни из города, ни с охоты.
        Player p = pawn(3, 0, 30048); MapRegionData.town = new Location(p.x, p.y, 0);
        assert !tick(p) && !PhantomRealQuests.wantsTown(p, now) && p.vars.isEmpty();
        // Включили в идущем мире: сданное до этого поднимается из базы, вторая награда не нужна.
        for (var q : talks) if (q.id() != 1) org.l2jmobius.gameserver.mechanics.script.Quest.DB.computeIfAbsent(q.script(), name -> new TreeMap<>()).put("<state>", "Completed");
        PhantomHuntersConfig.HUNTER_REAL_QUESTS = true;
        assert tick(p) && done(p, "Q00005_MinersFavor") && done(p, "Q00174_SupplyCheck") : p.quests.keySet(); p = pawn(3, 0, 30048); org.l2jmobius.gameserver.mechanics.script.Quest.DB.computeIfAbsent("Q00001_LettersOfLove", name -> new TreeMap<>()).put("<state>", "Completed"); p = again(p); assert run(p, 60) == 0 && p.exp == 0;

        // Каждый квест первой волны — ногами от старта до награды, у каждой расы, которой он доступен. Мимо остальных: сделанными считаем их.
        for (var q : talks) for (int job : new TreeSet<>(q.who())) {
            fresh(); p = pawn(q.level(), job, q.start());
            for (var other : talks) if (other != q) new QuestState(ScriptManager.SCRIPTS.get(other.script()), p, State.COMPLETED);
            String seen = ""; int shifts = 0;
            for (int i = 0; i < 900 && !done(p, q.script()); i++) {
                tick(p);
                final String at = PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(q.script()));
                if (!at.equals(seen) && !at.equals("-") && !at.equals("n0/0")) {
                    // Сдвинулся — значит, стоит у его человека, а не говорит через полмира.
                    final Player me = p; assert q.steps().stream().map(s -> SpawnTable.NPCS.get(s.npc())).anyMatch(npc -> me.calculateDistance2D(npc) <= 240) && !p.isMoving() : q.id() + " сдвиг издалека " + at;
                    seen = at;
                    // Посреди квеста выходит и входит: продолжает с того же места.
                    if (++shifts == 2) { p = again(p); assert PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(q.script())).equals(at) : q.id() + " после входа"; for (var other : talks) if (other != q) new QuestState(ScriptManager.SCRIPTS.get(other.script()), p, State.COMPLETED); }
                }
            }
            assert done(p, q.script()) : q.id() + " класс " + job + " " + PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(q.script())) + " " + log;
            assert shifts == q.steps().size() : q.id() + " лишние разговоры: " + shifts;
            assert p.exp > 0 || p.bag.size() > 1 || p.getAdena() > 100 : q.id() + " без награды";
            assert !p.vars.containsKey("L2HubRealQuest") && PhantomRealQuests.paid(p) == 6 && said("takes Q" + q.id() + " ") && said("finishes Q" + q.id() + " ") && PhantomCompat.saves == shifts : p.vars + " " + PhantomCompat.saves;
            // Вошёл снова: награда одна, квест больше не предлагают.
            final long exp = p.exp, adena = p.getAdena(); p = again(p);
            assert done(p, q.script()) && !PhantomQuestTalk.converse(ScriptManager.SCRIPTS.get(q.script()), SpawnTable.NPCS.get(q.start()), p, new Dialog(q, false)) && p.exp == exp && p.getAdena() == adena : q.id() + " вторая награда";
        }

        // Одному — всё, что есть в деревне его уровня; старше, чужой расе и нелюбителю квестов — ничего.
        fresh(); p = pawn(3, 44, 30578); run(p, 900); assert done(p, "Q00004_LongLiveThePaagrioLord") && done(p, "Q00009_IntoTheCityOfHumans") : log;
        for (int[] who : new int[][] { { 7, 0, 30048 }, { 1, 0, 30048 }, { 3, 53, 30578 }, { 30, 44, 30578 } }) { fresh(); p = pawn(who[0], who[1], who[2]); assert run(p, 60) == 0 && p.quests.isEmpty() : Arrays.toString(who) + log; }
        fresh(); p = pawn(3, 0, 30048); for (int i = 0; PhantomRealQuestModel.likes(p.name = "Oak" + i); i++) { } assert run(p, 60) == 0;
        final long fans = java.util.stream.IntStream.range(0, 2000).filter(i -> PhantomRealQuestModel.likes("Hunter" + i)).count(); assert fans > 1500 && fans < 1700 : fans;

        // Герой хозяина: сам не берёт и чужое не трогает.
        fresh(); p = pawn(3, 0, 30048); PhantomGuests.guest = p; assert run(p, 60) == 0 && !PhantomRealQuests.wantsTown(p, now) && p.quests.isEmpty(); PhantomGuests.guest = null;

        // Временное: полная сумка, вес, пати, бой. Квест не теряется, а продолжается.
        fresh(); p = pawn(3, 0, 30048); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p);
        assert on(p, "Q00001_LettersOfLove") && p.vars.get("L2HubRealQuest").equals(1);
        p.crowded = true; assert run(p, 30) == 0 && !PhantomRealQuests.wantsTown(p, now); p.crowded = false; assert !tick(p) : "пауза, а не долбёжка каждый такт"; now += 600000L; assert tick(p);
        p.party = true; assert run(p, 30) == 0; p.party = false; assert tick(p) : "отпустили из пати — дальше";
        // По дороге напал моб: сперва он, потом дальше. Сам по себе флаг боя не держит.
        final var wolf = new org.l2jmobius.gameserver.entity.actor.instance.Monster(20120, p.x + 100, p.y); wolf.victim = p; p.goal = null; org.l2jmobius.gameserver.entity.World.VISIBLE.add(wolf); p.combat = true;
        final int x = p.x, y = p.y; assert run(p, 5) == 5 && PhantomProfessionQuest.blows == 5 && p.getTarget() == wolf && p.x == x && p.y == y : "отбивается, а не бежит с мобом на хвосте";
        wolf.dead = true; assert run(p, 3) == 3 && PhantomProfessionQuest.blows == 5 && p.getTarget() != wolf; org.l2jmobius.gameserver.entity.World.VISIBLE.clear(); p.combat = false;
        run(p, 900); assert done(p, "Q00001_LettersOfLove") && !said("puts off") : log;

        // С охоты в деревню: ждёт новый или начатый. Далёкая деревня не зовёт.
        fresh(); p = pawn(3, 0, 30048); MapRegionData.town = new Location(p.x, p.y, 0); p.x += 40000;
        assert PhantomRealQuests.wantsTown(p, now); assert !tick(p) || true;
        fresh(); p = pawn(3, 0, 30048); p.x += 40000; MapRegionData.town = new Location(p.x, p.y, 0); assert !PhantomRealQuests.wantsTown(p, now); MapRegionData.town = new Location(p.x - 40000, p.y, 0); assert !PhantomRealQuests.wantsTown(p, now + 1000) : "смотрит не чаще раза в минуту"; assert PhantomRealQuests.wantsTown(p, now + 61000);

        // Пешком не дойти, как от Нерупы, — свитком в деревню и оттуда; квест на этом не кончается.
        fresh(); p = pawn(3, 0, 30048); MapRegionData.town = new Location(p.x, p.y, 0); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p);
        final Location island = new Location(p.x, p.y, 0); PhantomQuestRoad.wall = from -> from.x == island.x && from.y == island.y;
        run(p, 900); assert done(p, "Q00001_LettersOfLove") && !said("puts off") && log.stream().filter(line -> line.contains("returns to the village by scroll")).count() == 2 : "от Дарина уходил дважды: " + log;
        // Застревает по дороге — до завтра, но не насовсем, сколько бы дней ни шло.
        fresh(); PhantomQuestRoad.wall = from -> false; p = pawn(3, 0, 30048); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p); p.stuck = true;
        for (int day = 0; day < 4; day++) { log.clear(); run(p, 100); assert said("till tomorrow: gets stuck on the way to ") && !said("for good") && on(p, "Q00001_LettersOfLove") : log; now += 24 * 3600000L; }
        p.stuck = false; run(p, 900); assert done(p, "Q00001_LettersOfLove") : log;
        // Десять минут без сдвига — до завтра. Завтра у него снова десять минут, а не один такт: тот же вход, тот же этап.
        fresh(); p = pawn(3, 0, 30048); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p);
        for (int i = 0; i < 400 && !said("puts off"); i++) { now += 2000; p.goal = new Location(p.x + 5000, p.y, 0); PhantomRealQuests.town(p, now); }
        assert said("puts off Q1 till tomorrow: stalled") : log; now += 24 * 3600000L; p.goal = null; run(p, 900); assert done(p, "Q00001_LettersOfLove") && !said("for good") : log;
        // Записан на ивент или ждёт ответа клана: с охоты в деревню не уводит.
        fresh(); p = pawn(3, 0, 30048); MapRegionData.town = new Location(p.x, p.y, 0); PhantomEvents.busy = p; assert !PhantomRealQuests.wantsTown(p, now); PhantomEvents.busy = null; assert PhantomRealQuests.wantsTown(p, now) : "кончилось — сразу";
        // Отметка «взял сам» ложится в базу раньше самого квеста; данных нет — она ждёт, и чужой квест её не затирает.
        fresh(); p = pawn(3, 0, 30048); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p); assert Integer.valueOf(1).equals(p.saved.get("L2HubRealQuest")) : p.saved;
        final File data = ServerConfig.DATAPACK_ROOT; ServerConfig.DATAPACK_ROOT = new File("нет такой папки"); HuntSpotData.SPOTS = new ArrayList<>(); assert run(p, 60) == 0 && Integer.valueOf(1).equals(p.vars.get("L2HubRealQuest")) : p.vars;
        ServerConfig.DATAPACK_ROOT = data; HuntSpotData.SPOTS = new ArrayList<>(); run(p, 900); assert done(p, "Q00001_LettersOfLove") && !p.vars.containsKey("L2HubRealQuest") : log;

        // Из данных ушёл один его квест, остальные на месте: за другой не берётся, пока свой не вернётся.
        fresh(); p = pawn(3, 44, 30578); for (int i = 0; i < 400 && p.quests.isEmpty(); i++) tick(p); final int mine = (Integer) p.vars.get("L2HubRealQuest"); final Npc away = SpawnTable.NPCS.remove(mine == 4 ? 30585 : 30583); HuntSpotData.SPOTS = new ArrayList<>();
        assert run(p, 400) == 0 && p.vars.get("L2HubRealQuest").equals(mine) && p.quests.size() == 1 : p.vars + " " + log; SpawnTable.NPCS.put(away.id, away); HuntSpotData.SPOTS = new ArrayList<>(); run(p, 1500); assert done(p, "Q00004_LongLiveThePaagrioLord") && done(p, "Q00009_IntoTheCityOfHumans") : log;

        // Дороги нет и из деревни: до завтра. Завтра снова нет — насовсем, а взятый квест бросает.
        fresh(); p = pawn(3, 0, 30048); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p); PhantomQuestRoad.wall = from -> true;
        for (int i = 0; i < 200 && !said("till tomorrow"); i++) tick(p);
        assert said("puts off Q1 till tomorrow: no way to ") && on(p, "Q00001_LettersOfLove") && !p.vars.get("L2HubRealQuestLater").toString().isEmpty() : log;
        PhantomQuestRoad.wall = from -> false; log.clear(); now += 120000; assert run(p, 100) == 0 && on(p, "Q00001_LettersOfLove") : "сутки не берётся, другого поверх не берёт";
        now += 24 * 3600000L; PhantomQuestRoad.wall = from -> true; for (int i = 0; i < 200 && !said("for good"); i++) tick(p); assert said("for good") && said("gives up Q1") && !p.hasQuestState("Q00001_LettersOfLove") && !p.vars.containsKey("L2HubRealQuest") : log;
        PhantomQuestRoad.wall = from -> false; now += 48 * 3600000L; run(p, 400); assert !p.hasQuestState("Q00001_LettersOfLove") : "после второго раза больше не берётся";

        // К NPC не дойти никому: после третьего квест больше не предлагают, а не гоняют каждого.
        PhantomQuestRoad.wall = from -> true; for (int i = 0; i < 4; i++) { fresh(); p = pawn(3, 0, 30048); final int went = run(p, 60); assert i == 0 ? went > 0 && said("no way to ") : went == 0 : i + " " + log; } PhantomQuestRoad.wall = from -> false;
        { final var field = PhantomRealQuests.class.getDeclaredField("NO_ROAD"); field.setAccessible(true); ((Map<?, ?>) field.get(null)).clear(); }

        // Чужой начатый квест (профессия, хозяин) не его: не ведёт и не бросает.
        fresh(); p = pawn(3, 0, 30048); ScriptManager.SCRIPTS.get("Q00001_LettersOfLove").getQuestState(p, true).startQuest(); p.stuck = true; run(p, 300); assert on(p, "Q00001_LettersOfLove") && !said("gives up") : log;

        // Обрыв: вещь пропала, а этап записан. Спросил всех по кругу и отложил, а не ходит вечно.
        fresh(); p = pawn(3, 0, 30048); for (int i = 0; i < 200 && !on(p, "Q00001_LettersOfLove"); i++) tick(p); p.bag.remove(687); int busy = run(p, 900); assert said("till tomorrow") && busy < 400 : busy + " " + log;

        // База не прочиталась: что сдано, неизвестно — ни шагу до следующего входа.
        fresh(); DatabaseFactory.broken = true; p = again(pawn(3, 0, 30048)); DatabaseFactory.broken = false; assert run(p, 60) == 0 && !PhantomRealQuests.wantsTown(p, now) && p.quests.isEmpty(); p = again(p); assert tick(p);

        // Толпа: на один квест не больше восьми, у одного NPC говорят трое, остальные ждут — каждый на своём месте, а не в точке NPC.
        fresh(); now += 3600000L; final List<Player> crowd = new ArrayList<>(); for (int i = 0; i < 12; i++) crowd.add(pawn(3, 18, 30146));
        for (var other : talks) if (other.id() != 7) for (Player one : crowd) new QuestState(ScriptManager.SCRIPTS.get(other.script()), one, State.COMPLETED);
        int most = 0, talking = 0, near = 0; final Npc maid = SpawnTable.NPCS.get(30146);
        for (int i = 0; i < 40; i++) { now += 2000; int walks = 0; for (Player one : crowd) { one.step(); walks += PhantomRealQuests.town(one, now) ? 1 : 0; } most = Math.max(most, walks); talking = Math.max(talking, (int) crowd.stream().filter(one -> one.getTarget() == maid).count());
            final List<Player> here = crowd.stream().filter(one -> !one.isMoving() && one.getTarget() == maid).toList(); near = Math.max(near, here.size()); assert here.stream().map(one -> one.x + " " + one.y).distinct().count() == here.size() && here.stream().allMatch(one -> one.x > maid.x) : "друг в друге: " + here.stream().map(one -> one.x + " " + one.y).toList(); }
        assert most <= 8 && most >= 5 && talking >= 3 && talking <= 4 && near >= 3 : most + " " + talking + " " + near;

        // Правила без мира.
        final Later later = new Later("5:x:1;7:1:9:3;9:" + (now + 1000) + ":1"); assert later.waits(9, now) && !later.waits(9, now + 2000) && !later.waits(5, now) && !later.put(5, false, now) && !later.put(5, false, now) && !later.put(5, true, now) && later.put(5, true, now) && later.waits(5, now + 90 * Later.DAY) && new Later(later.toString()).toString().equals(later.toString());
        final int[] steps = { 6, 10, 14, 17, 20, 23 }; assert PhantomRealQuestModel.paidStep(2, steps) == 6 && PhantomRealQuestModel.paidStep(6, steps) == 6 && PhantomRealQuestModel.paidStep(7, steps) == 10 && PhantomRealQuestModel.paidStep(18, steps) == 0 && PhantomRealQuestModel.paidStep(30, steps) == 0;
        // Застой — это 30 минут охоты без добычи, а не полчаса по часам.
        final Stall stall = new Stall(); long t = 0; for (int i = 0; i < 890; i++) assert !stall.over("0 клыков", Stall.HUNT, t += 2000); t += 3600000L; assert !stall.over("0 клыков", Stall.HUNT, t) : "час в городе и бою не в счёт"; assert !stall.over("1 клык", Stall.HUNT, t += 2000) : "есть добыча — заново"; boolean over = false; for (int i = 0; i < 901; i++) over = stall.over("1 клык", Stall.HUNT, t += 2000); assert over;
    }
}
"""


FIELD = r"""
    static HuntSpotData.HuntSpot spot(String row) { final String[] r = row.split(" ", 8); final var s = new HuntSpotData.HuntSpot(); s.min = Integer.parseInt(r[0]); s.max = Integer.parseInt(r[1]); s.entry = new Location(Integer.parseInt(r[2]), Integer.parseInt(r[3]), Integer.parseInt(r[4])); s.radius = Integer.parseInt(r[5]); s.name = r[7]; return s; }
    static String name(PhantomRealQuestModel.Quest q) { return "Q" + q.id(); }
    /** Набивает: пока квесту нужна охота, бьёт на его месте его мобов. */
    static int hunt(Player p, PhantomRealQuestModel.Quest q) {
        int kills = 0; final var script = ScriptManager.SCRIPTS.get(q.script()); final List<Integer> mobs = List.copyOf(q.mobs());
        for (List<HuntSpotData.HuntSpot> places; !(places = PhantomRealQuests.places(p, now)).isEmpty() && kills < 3000; kills++) {
            final var place = places.get(0); p.x = place.entry.x; p.y = place.entry.y;
            assert !PhantomRealQuests.hunts(p, place, now += 2000) : "на месте — никуда не зовёт";
            script.onKill(new Npc(mobs.get(kills % mobs.size()), p.x, p.y), p, false);
        }
        return kills;
    }
    static void home(Player p, PhantomRealQuestModel.Quest q) { final Npc npc = SpawnTable.NPCS.get(q.start()); p.x = npc.x + 900; p.y = npc.y + 700; MapRegionData.town = new Location(p.x, p.y, 0); now += 61000; }

    public static void main(String[] args) throws Exception {
        world(args); PhantomHuntersConfig.HUNTER_REAL_QUESTS = true;
        for (String row : Files.readAllLines(Path.of(args[2], "tiles.txt"))) { final String[] r = row.split(" "); MapRegionData.TILES.put(r[0] + " " + r[1], Integer.parseInt(r[2])); }
        for (String row : Files.readAllLines(Path.of(args[2], "regions.txt"))) { final String[] r = row.split(" "); MapRegionData.REGIONS.put(r[0], new Location(Integer.parseInt(r[1]), Integer.parseInt(r[2]), Integer.parseInt(r[3]))); }
        for (String row : Files.readAllLines(Path.of(args[2], "zones.txt"))) org.l2jmobius.gameserver.managers.ZoneManager.ZONES.add(new org.l2jmobius.gameserver.entity.zone.type.RespawnZone(row));
        for (String row : Files.readAllLines(Path.of(args[2], "spawns.txt"))) { final String[] r = row.split(" "); final Npc npc = new Npc(Integer.parseInt(r[0]), Integer.parseInt(r[1]), Integer.parseInt(r[2])); npc.z = Integer.parseInt(r[3]); SpawnTable.SPAWNS.computeIfAbsent(npc.id, id -> new HashSet<>()).add(new org.l2jmobius.gameserver.entity.spawns.Spawn(npc)); }
        final List<HuntSpotData.HuntSpot> spots = new ArrayList<>(); for (String row : Files.readAllLines(Path.of(args[2], "spots.txt"))) spots.add(spot(row)); HuntSpotData.SPOTS = spots;
        final var all = PhantomRealQuestModel.read(new File(args[1]));
        for (var q : all.values()) ScriptManager.SCRIPTS.put(q.script(), (org.l2jmobius.gameserver.mechanics.script.Quest) Class.forName("quests." + q.script() + "." + q.script()).getConstructor().newInstance());

        final Set<Integer> played = new TreeSet<>(), once = new TreeSet<>(), never = new TreeSet<>(); final StringBuilder table = new StringBuilder();
        for (var q : all.values()) if (!q.talks()) for (int job : new TreeSet<>(q.who())) {
            fresh(); Player p = pawn(q.level(), job, q.start()); p.bag.put(57, q.gift() == null ? 1000L : 400000L); // за Q347 просят двести
            // Пет — кому какой: чужому виду квест не нужен.
            PhantomHuntersConfig.HUNTER_PET_QUESTS = q.gift() != null; if (q.gift() != null && q.gift().mage() != p.isMageClass()) { home(p, q); assert run(p, 100) == 0 && !PhantomRealQuests.wantsTown(p, now) : name(q); continue; }
            for (var other : all.values()) if (other != q) new QuestState(ScriptManager.SCRIPTS.get(other.script()), p, State.COMPLETED);
            home(p, q); for (int i = 0; i < 1500 && PhantomRealQuests.places(p, now).isEmpty() && (i < 200 || on(p, q.script())); i++) tick(p);
            if (!on(p, q.script())) { assert log.stream().noneMatch(line -> line.contains("puts off")) : name(q) + log; never.add(q.id()); break; }
            // Взял — и в городе с ним больше делать нечего, на споте зовёт к мобам; чужой спот — раз в десять минут.
            assert run(p, 40) == 0 && !PhantomRealQuests.places(p, now).isEmpty() : name(q);
            final var away = new HuntSpotData.HuntSpot(); assert PhantomRealQuests.hunts(p, away, now) && !PhantomRealQuests.hunts(p, away, now + 2000) && PhantomRealQuests.hunts(p, away, now + 601000) : name(q);
            int kills = 0, trips = 0; final long adena = p.getAdena(), exp = p.exp; final int things = p.bag.size();
            for (; trips < 20 && !said("finishes") && !said("hands in"); trips++) {
                kills += hunt(p, q); home(p, q);
                // Одноразовый ведёт в город сам, повторяемый — если за новой пачкой туда же.
                final boolean same = q.steps().get(q.steps().size() - 1).npc() == q.start() && q.suits(p.level, job);
                assert PhantomRealQuests.wantsTown(p, now) == (q.once() || same) : name(q) + " " + trips + log;
                if (trips == 0) p = againOnly(p, q, all);
                run(p, 1500);
            }
            assert said("finishes") || said("hands in") : name(q) + " класс " + job + " " + PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(q.script())) + " " + log;
            assert log.stream().noneMatch(line -> line.contains("puts off") || line.contains("gives up")) : log;
            assert p.getAdena() > adena || p.exp > exp || p.bag.size() > things : name(q) + " без награды";
            if (q.gift() != null) { run(p, 20); assert p.bag.containsKey(q.gift().pet()) && !p.bag.containsKey(q.gift().ticket()) && !p.bag.containsKey(q.gift().needs()) && p.getAdena() == adena && adena == 85000 && said("buys item ") && said("gets pet item ") : p.bag + " " + log; assert !p.vars.containsKey("L2HubRealQuestItem"); for (boolean on : new boolean[] { false, true }) { PhantomHuntersConfig.HUNTER_PET_QUESTS = on; assert keeps(p, q.gift().ticket()) && keeps(p, q.gift().pet()) && !keeps(p, q.gift().needs()) : "и при выключенном ключе"; } }
            played.add(q.id()); if (q.once()) { once.add(q.id()); assert run(p, 100) == 0 && done(p, q.script()) : name(q) + " второй раз"; }
            if (job == new TreeSet<>(q.who()).first()) table.append(String.format("%s: %d убийств, %d заход., +%d адены%n", name(q), kills, trips, p.getAdena() - adena));
        }
        System.out.println(table + "без места " + never);
        assert played.size() >= 40 && played.containsAll(Set.of(257, 260, 265, 273, 281, 293)) && once.containsAll(Set.of(152, 154, 165, 169)) && never.equals(Set.of(105, 107, 159, 291, 303, 341, 385, 644)) : played + " " + never;

        // Пачка: сдаёт сразу десятком — с надбавкой, и тут же берёт снова.
        final var orcs = all.get(260); fresh(); Player p = pawn(6, 18, orcs.start()); for (var other : all.values()) if (other != orcs) new QuestState(ScriptManager.SCRIPTS.get(other.script()), p, State.COMPLETED);
        home(p, orcs); run(p, 100); final long before = p.getAdena(); hunt(p, orcs); assert p.getAdena() == before : "не по одному"; home(p, orcs); run(p, 100); assert p.getAdena() >= before + 1100 : p.getAdena() - before; assert on(p, orcs.script()) && log.stream().filter(line -> line.contains("takes Q260")).count() == 2 : log;
        // Строка для окон: сколько набрал и чей квест; у чужого и у нелюбителя пусто.
        assert PhantomRealQuests.note(p).equals("Orc Hunting 0/10"); p.bag.put(1115, 7L); assert PhantomRealQuests.note(p).equals("Orc Hunting 7/10"); p.bag.put(1114, 5L); assert PhantomRealQuests.note(p).equals("Orc Hunting 10/10") : "набрал и несёт"; p.bag.remove(1114); assert PhantomRealQuests.note(pawn(6, 18, orcs.start())).isEmpty();
        // Вслух — когда есть кому слышать, один раз в час, и сколько осталось.
        final var here = PhantomRealQuests.places(p, now).get(0); assert PhantomChat.SAID.isEmpty() : PhantomChat.SAID; PhantomBanter.near = true;
        for (int i = 0; i < 200; i++) PhantomRealQuests.hunts(p, here, now += 2000); assert PhantomChat.SAID.size() == 1 && PhantomChat.SAID.get(0).contains("Orc Hunting") && PhantomChat.SAID.get(0).contains("3") : PhantomChat.SAID;
        now += 3600000L; PhantomRealQuests.hunts(p, here, now); assert PhantomChat.SAID.size() == 2; PhantomBanter.near = false; p.bag.remove(1115);
        // Условной ступени при начатом настоящем не дают: заплатили бы дважды.
        assert PhantomRealQuests.paid(p) == 6; p.level = 7; assert PhantomRealQuests.paid(p) == 10 : "и за ту, что впереди"; p.level = 6;
        // Полчаса на месте без добычи — до завтра, место свободно.
        final var place = PhantomRealQuests.places(p, now).get(0); for (int i = 0; i < 905 && !said("puts off"); i++) assert !PhantomRealQuests.hunts(p, place, now += 2000); assert said("puts off Q260 till tomorrow: 30 min at ") && PhantomRealQuests.places(p, now).isEmpty() && on(p, orcs.script()) : log;
        // Перерос: три трофея сдаёт без надбавки, пустой — бросает.
        for (int trophies : new int[] { 3, 0 }) { fresh(); p = pawn(6, 18, orcs.start()); for (var other : all.values()) if (other != orcs) new QuestState(ScriptManager.SCRIPTS.get(other.script()), p, State.COMPLETED); home(p, orcs); run(p, 100); assert on(p, orcs.script()); if (trophies > 0) p.bag.put(1115, 3L); p.level = 19; home(p, orcs); final long had = p.getAdena(); run(p, 100); assert !on(p, orcs.script()) && (trophies > 0 ? p.getAdena() > had && p.getAdena() < had + 1000 : said("gives up Q260: outgrown")) : trophies + " " + (p.getAdena() - had) + log; }
        // Ради пета: ключ выключен, денег только на копилку, пет уже есть — не идёт. Билет остался с прошлого раза — менять, а не продавать.
        final var son = all.get(44); for (int i = 0; i < 4; i++) { fresh(); p = pawn(24, 10, son.start()); PhantomHuntersConfig.HUNTER_PET_QUESTS = i != 0; p.bag.put(57, i == 1 ? 390000L : 400000L); if (i == 2) p.bag.put(6648, 1L); assert PhantomRealQuests.awaitsPet(p) == (i == 1 || i == 3) : "волк ему ни к чему, пока он копит: " + i; home(p, son); final boolean goes = PhantomRealQuests.wantsTown(p, now); assert goes == (i == 3) : i + " " + log; if (i < 3) assert run(p, 60) == 0; }
        fresh(); p = pawn(26, 10, son.start()); new QuestState(ScriptManager.SCRIPTS.get(son.script()), p, State.COMPLETED); p.bag.put(7585, 1L); home(p, son); assert PhantomRealQuests.awaitsPet(p); PhantomPets.fresh = 0; run(p, 100); assert p.bag.containsKey(6650) && !p.bag.containsKey(7585) : p.bag + " " + log; assert PhantomPets.fresh == 1 && !PhantomRealQuests.awaitsPet(p) : "дудочка сразу видна тому, кто зовёт пета"; PhantomHuntersConfig.HUNTER_PET_QUESTS = false;
        // Петов вызывать некому, в руках не по грейду, копит на своё — не время. Шаман с молотом — всё равно маг.
        PhantomHuntersConfig.HUNTER_PET_QUESTS = true; final var uncle = all.get(42);
        for (int i = 0; i < 3; i++) { fresh(); p = pawn(24, 10, son.start()); p.bag.put(57, 400000L); home(p, son); PhantomHuntersConfig.HUNTER_BABY_PETS = i != 0; if (i == 1) p.worn = 0; assert PhantomRealQuests.wantsTown(p, now) == (i == 2) : i + " " + log; }
        fresh(); p = pawn(25, 49, uncle.start()); p.bag.put(57, 400000L); home(p, uncle); assert !PhantomRealQuests.wantsTown(p, now) : "шаману буйвол не нужен"; p = pawn(25, 49, son.start()); p.bag.put(57, 400000L); home(p, son); assert PhantomRealQuests.wantsTown(p, now);
        // Взрослая птица — тоже пет. Кому место займёт слуга следующей профессии, за петом не идёт и волка купить может. Рано или другой путь — тоже волк.
        fresh(); p = pawn(26, 10, son.start()); p.bag.put(57, 400000L); p.bag.put(10313, 1L); home(p, son); assert !PhantomRealQuests.awaitsPet(p) && !PhantomRealQuests.wantsTown(p, now);
        fresh(); PhantomData.soon = new PhantomTemplate(); p = pawn(26, 10, son.start()); p.bag.put(57, 400000L); home(p, son); assert !PhantomRealQuests.awaitsPet(p) && !PhantomRealQuests.wantsTown(p, now); PhantomData.soon = null; assert PhantomRealQuests.awaitsPet(p);
        fresh(); p = pawn(20, 10, son.start()); assert !PhantomRealQuests.awaitsPet(p); PhantomHuntersConfig.HUNTER_REAL_QUESTS = false; p = pawn(26, 10, son.start()); assert !PhantomRealQuests.awaitsPet(p); PhantomHuntersConfig.HUNTER_REAL_QUESTS = true;
        // Застрял до покупки и вырос, или пета звать больше нечем: за вещь не платит. Уже куплена — не бросает.
        for (int[] how : new int[][] { { 27, 1, 0, 1 }, { 60, 1, 0, 0 }, { 27, 0, 0, 0 }, { 27, 0, 1, 1 } }) { fresh(); PhantomHuntersConfig.HUNTER_BABY_PETS = how[1] == 1; p = pawn(how[0], 10, son.start()); only(all, son, p); final QuestState begun = ScriptManager.SCRIPTS.get(son.script()).getQuestState(p, true); begun.startQuest(); p.vars.put("L2HubRealQuest", 44); p.bag.put(57, 900000L); if (how[2] == 1) { p.bag.put(168, 1L); p.vars.put("L2HubRealQuestItem", 168); } home(p, son); run(p, 600); assert (on(p, son.script()) && p.getQuestState(son.script()).getCond() == 2) == (how[3] == 1) && (p.getAdena() == 900000L) == (how[2] == 1 || how[3] == 0) && said("too late for the pet") == (how[3] == 0) : Arrays.toString(how) + " " + p.getAdena() + " " + log; } PhantomHuntersConfig.HUNTER_BABY_PETS = true;
        // Копейщик со своим Trident в руках: квесту его не отдаёт. Купленным успел вооружиться — бросает квест, а не копьё.
        fresh(); p = pawn(25, 0, uncle.start()); p.bag.put(57, 900000L); p.bag.put(291, 1L); p.worn = 291; home(p, uncle); assert !PhantomRealQuests.wantsTown(p, now) && run(p, 100) == 0 && p.bag.containsKey(291) : log;
        fresh(); p = pawn(25, 0, uncle.start()); p.bag.put(57, 900000L); home(p, uncle); for (int i = 0; i < 400 && !on(p, uncle.script()); i++) { tick(p); if (p.bag.containsKey(291)) assert keeps(p, 291) : "купленное для квеста не товар"; } p.worn = 291; run(p, 100); assert p.bag.containsKey(291) && !on(p, uncle.script()) && said("gives up Q42: item 291 is his own weapon") && !p.vars.containsKey("L2HubRealQuestItem") : log;
        // Купил, а вещь пропала: вторую — только на свободные.
        fresh(); p = pawn(25, 0, uncle.start()); p.bag.put(57, 400000L); home(p, uncle); for (int i = 0; i < 400 && !on(p, uncle.script()); i++) tick(p); p.bag.remove(291); run(p, 400); assert said("could not buy item 291") && p.getAdena() == 85000 : log;
        // Старше тридцати трёх начатое доводит: сдаёт собранное, меняет билет, переросшее бросает.
        fresh(); p = pawn(25, 0, uncle.start()); p.bag.put(57, 400000L); home(p, uncle); run(p, 600); assert on(p, uncle.script()) && PhantomRealQuests.awaitsPet(p) : log; hunt(p, uncle); p.level = 34; assert PhantomRealQuests.awaitsPet(p) : "хетчлинга не покупать, пока ведёт квест"; home(p, uncle); assert PhantomRealQuests.wantsTown(p, now); run(p, 900); assert p.bag.containsKey(6648) : log;
        fresh(); p = pawn(36, 10, son.start()); new QuestState(ScriptManager.SCRIPTS.get(son.script()), p, State.COMPLETED); p.bag.put(7585, 1L); home(p, son); p.x += 60000; MapRegionData.town = new Location(p.x - 60000, p.y, 0); run(p, 100); assert p.bag.containsKey(6650) && said("takes the gatekeeper to ") : log;
        fresh(); p = pawn(25, 0, uncle.start()); p.bag.put(57, 400000L); home(p, uncle); run(p, 600); p.level = 40; home(p, uncle); run(p, 60); assert on(p, uncle.script()) && !p.vars.containsKey("L2HubRealQuest") && said("sets aside Q42: outgrown") : "вещь за триста тысяч уже отдана: " + log;
        PhantomHuntersConfig.HUNTER_PET_QUESTS = false;

        // Уехал в другой край. Перерос — откладывает в первом же городе; нет — на третий заход. И берётся за новое, а трофеи целы: вернулся — сдал.
        for (long trophies : new long[] { 10, 3 }) { fresh(); p = quest(all, orcs, 6); p.bag.put(1115, trophies); p.level = 19; home(p, orcs); p.x += 60000; run(p, 5); assert on(p, orcs.script()) && p.bag.get(1115) == trophies && said("sets aside Q260: left the region") && !p.vars.containsKey("L2HubRealQuest") && p.vars.get("L2HubRealQuestAside").equals("260") : p.vars + " " + log; final long had = p.getAdena(); now += 700000L; run(p, 60); assert p.getAdena() == had && !p.vars.containsKey("L2HubRealQuest") : "там сдать некому"; home(p, orcs); run(p, 300); assert said("returns to Q260") && !p.bag.containsKey(1115) && p.getAdena() > had && !p.vars.containsKey("L2HubRealQuestAside") : p.vars + " " + log; }
        fresh(); p = quest(all, orcs, 6); p.bag.put(1115, 10L); home(p, orcs); p.x += 60000; run(p, 5); assert on(p, orcs.script()); now += 700000L; run(p, 5); assert on(p, orcs.script()); now += 700000L; run(p, 5); assert on(p, orcs.script()) && p.bag.get(1115) == 10L && said("sets aside Q260: left the region") : log;
        // Ничего не набрал — бросает по-настоящему: терять нечего.
        fresh(); p = quest(all, orcs, 6); p.bag.put(1115, 10L); PhantomRealQuests.wantsTown(p, now); p.bag.remove(1115); p.level = 19; home(p, orcs); run(p, 100); assert !on(p, orcs.script()) && said("gives up Q260: outgrown") && !p.vars.containsKey("L2HubRealQuestAside") : p.vars + " " + log;
        // А перед отъездом сдаёт, что набрал: полную пачку и остатки. Пустому заезжать незачем.
        fresh(); p = quest(all, orcs, 6); home(p, orcs); assert !PhantomRealQuests.parting(p, now); p.bag.put(1115, 3L); assert !PhantomRealQuests.parting(p, now) : "ещё не перерос"; p.level = 19; assert PhantomRealQuests.parting(p, now); p.level = 6; p.bag.put(1115, 10L); assert PhantomRealQuests.parting(p, now); MapRegionData.town = new Location(p.x + 60000, p.y, 0); assert !PhantomRealQuests.parting(p, now) : "город уже другой";
        // Отложен, а место перерос — ждать нечего.
        fresh(); p = quest(all, orcs, 6); p.bag.put(1115, 3L); home(p, orcs); p.stuck = true; p.level = 19; run(p, 100); assert said("till tomorrow") : log; p.stuck = false; run(p, 60); assert on(p, orcs.script()) && p.bag.get(1115) == 3L && said("sets aside Q260: outgrown") : log; now += 24 * 3600000L; run(p, 200); assert said("returns to Q260") && !p.bag.containsKey(1115) : "отложил на завтра — завтра и сдал: " + log;
        // После смерти место «по силам» меряют уровнем пониже, а «перерос» — настоящим. Отложил — и молчит, а не возвращается и откладывает каждый такт. И нового такого не берёт.
        for (int id : new int[] { 102, 277 })
        {
            final var aged = all.get(id); fresh(); p = quest(all, aged, aged.level()); if (id == 102) for (int i = 0; i < 400 && PhantomRealQuests.places(p, now).isEmpty(); i++) tick(p);
            // У 277 место ниже уровня квеста: перерастают его раньше, чем сам квест.
            final int top = PhantomRealQuests.places(p, now).stream().mapToInt(one -> one.max).max().getAsInt(); assert top > 0; PhantomHunterManager.shy = 2; p.level = top + 4; home(p, aged); log.clear(); final int saves = PhantomCompat.saves; final int busy = run(p, 100);
            assert log.stream().noneMatch(line -> line.contains("returns to")) && log.stream().filter(line -> line.contains(id == 102 ? "sets aside Q102" : "gives up Q277")).count() == 1 && log.stream().noneMatch(line -> line.contains("takes Q" + id)) && PhantomCompat.saves - saves <= 1 && busy <= 1 : id + " " + busy + " " + (PhantomCompat.saves - saves) + log;
            PhantomHunterManager.shy = 0;
        }
        // Ключ выключен — дорог не ищет, хотя данные нужны и тогда; включили на ходу — ищет, один раз. Сколько заняло — в журнале.
        { PhantomHuntersConfig.HUNTER_REAL_QUESTS = false; HuntSpotData.SPOTS = new ArrayList<>(HuntSpotData.SPOTS); log.clear(); assert !keeps(p, 1) && said(" quests, ") && !said("roads checked") : log; PhantomHuntersConfig.HUNTER_REAL_QUESTS = true; for (int i = 0; i < 3; i++) keeps(p, 1); assert log.stream().filter(line -> line.matches(".*roads checked in \\d+ ms.*")).count() == 1 : log; }
        // До NPC нет дороги ни с одной точки деревни — квест не предлагается никому, и об стену никто не стучится. Хоть с одной есть — предлагается.
        for (boolean open : new boolean[] { false, true })
        {
            final Npc rayen = SpawnTable.NPCS.get(orcs.start()); MapRegionData.SQUARE.clear(); for (int i = 0; i < 4; i++) MapRegionData.SQUARE.add(new Location(rayen.x + 1000 + (i * 500), rayen.y, rayen.z)); PhantomQuestRoad.cut = (from, npc) -> npc.x == rayen.x && npc.y == rayen.y && !(open && from.x == rayen.x + 2500);
            fresh(); HuntSpotData.SPOTS = new ArrayList<>(HuntSpotData.SPOTS); p = pawn(6, 18, orcs.start()); only(all, orcs, p); home(p, orcs); final int busy = run(p, 200); assert on(p, orcs.script()) == open && (open || (busy == 0 && said("no way to the npc of [102, 260]") && !said("puts off"))) : open + " " + busy + log; MapRegionData.SQUARE.clear();
        }
        PhantomQuestRoad.cut = (from, npc) -> false; HuntSpotData.SPOTS = new ArrayList<>(HuntSpotData.SPOTS);
        // Пройденный путь одноразового тоже не пропадает: дважды нет дороги — «больше не пробует», но журнал и вещи целы.
        { final var spore = all.get(102); fresh(); p = quest(all, spore, 12); hunt(p, spore); final Map<Integer, Long> bag = new TreeMap<>(p.bag); PhantomQuestRoad.wall = from -> true; for (int day = 0; day < 4 && !said("for good"); day++) { home(p, spore); run(p, 200); now += 24 * 3600000L; } PhantomQuestRoad.wall = from -> false; assert said("for good") && said("sets aside Q102") && on(p, spore.script()) && p.bag.equals(bag) : p.bag + " " + bag + log; }
        // Точек у деревни камаэлей четыре, до Perwan от 10089 до 11972. С какой ни начни — доходит и сдаёт, поход не срывается, ничего не бросает.
        for (int id : new int[] { 283, 175 }) for (int start = 0; start < 4; start++)
        {
            final var crab = all.get(id); final Npc perwan = SpawnTable.NPCS.get(32133); fresh(); p = quest(all, crab, Math.max(10, crab.level()));
            for (int i = 0; i < 400 && PhantomRealQuests.places(p, now).isEmpty(); i++) tick(p); hunt(p, crab);
            final int[][] square = { { -118092, 46955 }, { -116739, 45949 }, { -118087, 45021 }, { -119401, 45949 } }; MapRegionData.SQUARE.clear(); for (int i = 0; i < 4; i++) MapRegionData.SQUARE.add(new Location(square[(i + start) % 4][0], square[(i + start) % 4][1], 342));
            p.x = -80000; p.y = 46000; now += 61000; assert PhantomRealQuests.wantsTown(p, now) : id + " с точки " + start; p.x = square[start][0]; p.y = square[start][1]; final String was = PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(crab.script())); log.clear(); run(p, 400);
            assert !was.equals(PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(crab.script()))) && log.stream().noneMatch(line -> line.contains("gives up") || line.contains("sets aside") || line.contains("puts off")) : id + " " + start + " " + was + log; MapRegionData.SQUARE.clear();
        }

        // Свободного места нет — не берёт. Взял, а место заняли: ищет три раза; с пустой сумкой бросает, с трофеями откладывает.
        fresh(); PhantomHunterManager.open = false; p = pawn(6, 18, orcs.start()); only(all, orcs, p); home(p, orcs); assert run(p, 100) == 0 && !on(p, orcs.script()) : log; PhantomHunterManager.open = true;
        final var away = new HuntSpotData.HuntSpot(); for (long trophies : new long[] { 0, 3 }) { fresh(); p = quest(all, orcs, 6); if (trophies > 0) p.bag.put(1115, trophies); int asked = 0; for (int i = 0; i < 4; i++) { asked += PhantomRealQuests.hunts(p, away, now) ? 1 : 0; now += 601000; } assert asked == 3 && said("no free spot") && on(p, orcs.script()) == (trophies > 0) : asked + " " + log; }
        // Ушёл с места квеста не ради него — десять минут там и побудет. Послал стратег — час.
        fresh(); p = quest(all, orcs, 6); final var elves = PhantomRealQuests.places(p, now).get(0); assert !PhantomRealQuests.hunts(p, elves, now) && !PhantomRealQuests.hunts(p, away, now + 2000) && PhantomRealQuests.hunts(p, away, now + 602000);
        PhantomRealQuests.ordered(p, elves, now); assert !PhantomRealQuests.places(p, now).isEmpty() : "послал туда же, куда и квест"; PhantomRealQuests.ordered(p, away, now); assert PhantomRealQuests.places(p, now + 3500000L).isEmpty() && !PhantomRealQuests.hunts(p, away, now + 3500000L) && !PhantomRealQuests.places(p, now + 3700000L).isEmpty();
        // Двенадцать минут без добычи на охоте — не застой разговора: остатки сдаёт.
        fresh(); p = quest(all, orcs, 6); p.bag.put(1115, 3L); for (int i = 0; i < 360; i++) PhantomRealQuests.hunts(p, elves, now += 2000); p.level = 19; final long poor = p.getAdena(); home(p, orcs); run(p, 100); assert p.getAdena() > poor && !said("puts off") : log;
        // Дорогу ищут долго, по две сразу: ожидание не застой, и дождутся все.
        fresh(); org.l2jmobius.commons.threads.ThreadPool.defer = true; final List<Player> eight = new ArrayList<>(); for (int i = 0; i < 8; i++) { final Player one = pawn(6, 18, orcs.start()); only(all, orcs, one); eight.add(one); }
        for (int i = 0; i < 400; i++) { now += 2000; for (Player one : eight) assert PhantomRealQuests.town(one, now); } final var later = org.l2jmobius.commons.threads.ThreadPool.LATER; assert later.size() == 2 && !said("puts off") : later.size() + " " + log;
        while (!later.isEmpty()) later.poll().run(); org.l2jmobius.commons.threads.ThreadPool.defer = false; now += 2000; for (Player one : eight) PhantomRealQuests.town(one, now); assert eight.stream().allMatch(Player::isMoving) : "кто-то остался без дороги";

        // Мест на квест — по двое на спот: у Q157 спот один.
        final var smug = all.get(157); final int job = new TreeSet<>(smug.who()).first(); fresh(); now += 3600000L; int took = 0;
        for (int i = 0; i < 6; i++) { org.l2jmobius.gameserver.mechanics.script.Quest.DB.clear(); final Player one = pawn(smug.level(), job, smug.start()); for (var other : all.values()) if (other != smug) new QuestState(ScriptManager.SCRIPTS.get(other.script()), one, State.COMPLETED); one.x -= 850; one.y -= 650; for (int t = 0; t < 12 && !on(one, smug.script()); t++) { now += 1000; one.step(); PhantomRealQuests.town(one, now); } if (on(one, smug.script())) took++; crowd.add(one); for (Player other : crowd) PhantomRealQuests.hunts(other, new HuntSpotData.HuntSpot(), now); }
        assert took == 2 : took;
        // Набрал пачку, но стоит там же до планового города: его место всё ещё занято.
        { fresh(); now += 3600000L; final Player full = quest(all, orcs, 6); full.bag.put(1115, 10L); final var field = PhantomRealQuests.class.getDeclaredField("WALKS"); field.setAccessible(true); final Object walk = ((Map<?, ?>) field.get(null)).get(full.getObjectId()); final var seen = walk.getClass().getDeclaredField("seenAt"); seen.setAccessible(true); final var spot = HuntSpotData.SPOTS.stream().filter(one -> one == elves).findFirst().get(); assert !PhantomRealQuests.hunts(full, spot, now += 60000) && seen.getLong(walk) == now; }

        // Самопроверка сама проходит по этому миру: по две пешки каждой расы. База в стенде одна на всех, поэтому раса за расой.
        for (int id : new int[] { 257, 260, 265, 273, 281, 293 }) for (int mob : all.get(id).mobs()) for (var at : SpawnTable.SPAWNS.getOrDefault(mob, Set.of())) org.l2jmobius.gameserver.entity.World.VISIBLE.add(new org.l2jmobius.gameserver.entity.actor.instance.Monster(mob, at.getX(), at.getY()));
        for (int race : new int[] { 0, 18, 31, 44, 53, 123 }) {
            org.l2jmobius.gameserver.mechanics.script.Quest.DB.clear(); log.clear(); now = System.currentTimeMillis(); final long until = now + 14 * 60000L;
            final List<Player> two = List.of(pawn(30, race, 30048), pawn(30, race, 30048)); PhantomRealQuests.selfTest(two);
            while (now < until && !said("REALQUESTS: done")) { now += 2000; for (Player one : two) { one.step(); PhantomRealQuests.testing(one, now); } }
            assert said("pawns 2, wrong 2.") && log.stream().filter(line -> line.contains("OK: +")).count() == 2 && log.stream().filter(line -> line.contains("adena, kills ")).count() == 1 && log.stream().noneMatch(line -> line.matches(".*kills [1-4]\\.")) && (race != 123 || said("Q281 OK")) : race + "\n" + String.join("\n", log);
        }
        // Соседи позвали подопытного в пати: на его место — другая той же расы, и проверенных столько же. Мест замены нет или он давно стоял без толку — ошибка, а не «пати».
        for (int how : new int[] { 0, 1, 2 }) for (int which : new int[] { 0, 1 })
        {
            org.l2jmobius.gameserver.mechanics.script.Quest.DB.clear(); log.clear(); now = System.currentTimeMillis(); final long until = now + 30 * 60000L;
            final List<Player> folk = new ArrayList<>(); for (int i = 0; i < (how == 1 ? 2 : 4); i++) folk.add(pawn(30, 18, 30048)); PhantomHunterManager.world = folk; PhantomRealQuests.selfTest(folk); final Player called = folk.get(which);
            for (int tick = 0; now < until && !said("REALQUESTS: done"); tick++) { now += 2000; if (how == 2 && tick == 0) { called.stuck = true; called.x += 3000; } if (how == 2 && tick == 1) now += 5 * 60000L; if (tick == 3) called.party = true; for (Player one : folk) { if (one != called || how != 2) one.step(); PhantomRealQuests.testing(one, now); } }
            final String tail = String.join("\n", log); final boolean replaced = how == 0;
            assert said("REALQUESTS: done") && log.stream().filter(line -> line.contains("OK: +")).count() == (replaced ? 2 : 1) && log.stream().filter(line -> line.contains("another one takes his place.")).count() == (replaced ? 1 : 0) : how + " " + which + "\n" + tail;
            assert replaced ? said("pawns 2, wrong 2, replaced 1 taken into parties.") : said("pawns 2, wrong 3.") && said(how == 1 ? "nobody to replace him" : "nothing had moved for 5 min before that") : how + " " + which + "\n" + tail;
        }
        // С охоты к NPC — свитком в деревню, а не прыжком вплотную: у стены проверка искала бы дорогу, которой обычная пешка не ходит.
        { org.l2jmobius.gameserver.mechanics.script.Quest.DB.clear(); log.clear(); now = System.currentTimeMillis(); final Player elf = pawn(30, 18, 30048), mate = pawn(30, 18, 30048); final List<Player> two = List.of(elf, mate); final Npc rayen = SpawnTable.NPCS.get(30221); MapRegionData.town = new Location(rayen.x + 1500, rayen.y - 900, 0); final Set<String> landed = new TreeSet<>(); final var mobs = List.copyOf(org.l2jmobius.gameserver.entity.World.VISIBLE); org.l2jmobius.gameserver.entity.World.VISIBLE.removeIf(mob -> Math.hypot(mob.getX() - rayen.x, mob.getY() - rayen.y) > 9000); // охота только рядом: с дальнего места и раньше возвращали прыжком
            PhantomRealQuests.selfTest(two); assert mate.x == rayen.x + 1500 && mate.y == rayen.y - 900 : mate.x + " " + mate.y; while (!said("REALQUESTS: done")) { now += 2000; for (Player one : two) { final int x = one.x, y = one.y; one.step(); PhantomRealQuests.testing(one, now); if (one == mate && Math.hypot(one.x - x, one.y - y) > 1000) landed.add(one.x + " " + one.y); } }
            assert landed.contains((rayen.x + 1500) + " " + (rayen.y - 900)) && !landed.contains((rayen.x + 150) + " " + (rayen.y + 150)) && said("Q260 OK") : landed + "\n" + String.join("\n", log); org.l2jmobius.gameserver.entity.World.VISIBLE.clear(); org.l2jmobius.gameserver.entity.World.VISIBLE.addAll(mobs); }
    }
    static final List<Player> crowd = new ArrayList<>();
    static boolean keeps(Player p, int id) { return PhantomRealQuests.keeps(p, new org.l2jmobius.gameserver.entity.item.instance.Item(id, 1, false, 0)); }
    static void only(Map<Integer, PhantomRealQuestModel.Quest> all, PhantomRealQuestModel.Quest q, Player p) { for (var other : all.values()) if (other != q) new QuestState(ScriptManager.SCRIPTS.get(other.script()), p, State.COMPLETED); }
    /** Пешка со взятым квестом. */
    static Player quest(Map<Integer, PhantomRealQuestModel.Quest> all, PhantomRealQuestModel.Quest q, int level) { final Player p = pawn(level, new TreeSet<>(q.who()).first(), q.start()); only(all, q, p); home(p, q); run(p, 200); assert on(p, q.script()) : log; return p; }
    static Player againOnly(Player p, PhantomRealQuestModel.Quest q, Map<Integer, PhantomRealQuestModel.Quest> all) { final Player r = again(p); for (var other : all.values()) if (other != q) new QuestState(ScriptManager.SCRIPTS.get(other.script()), r, State.COMPLETED); return r; }
}
"""


PILOT = r"""
        final var love = all.get(1); final var women = all.get(2); final var orcs = all.get(260); final var uncle = all.get(42); final var calc = all.get(347);
        // Хозяин прошёл половину и ушёл: герой доводит с того же места, в переменные персонажа не пишет ничего.
        fresh(); Player p = hero(all, 3, 0, love); script(love, p, 2, 688); PhantomGuests.floor = p.getAdena(); home(p, love); for (int i = 0; i < 900 && !done(p, love.script()); i++) tick(p);
        assert done(p, love.script()) && p.vars.isEmpty() && p.saved.isEmpty() && p.getAdena() > 1000 : p.vars + " " + log; assert PhantomRealQuests.moved(p, PhantomGuests.lock); String said = report(p); assert !PhantomRealQuests.moved(p, PhantomGuests.lock); assert said.startsWith("Letters of Love: сдал, +") && said.contains(" аден") && said.contains(" опыта") && report(p).isEmpty() : said;
        // Взял на третьем, а сейчас двадцать пятый: хозяин не бросил — доводит и это.
        fresh(); p = hero(all, 25, 0, love); script(love, p, 2, 688); home(p, love); run(p, 900); assert done(p, love.script()) : log;
        // Перед выбором награды останавливается: говорит хозяину один раз, квест цел, к NPC не ходит.
        fresh(); p = hero(all, 3, 0, women); script(women, p, 3, 1094); home(p, women); assert run(p, 600) == 0 && on(p, women.script()) && women(p) == 3 && p.bag.containsKey(1094) : log;
        assert p.told.size() == 1 && p.told.get(0).startsWith("Квест What Women Want: к ") && p.told.get(0).endsWith(" сходи сам: там можно решить по-разному.") : p.told; said = report(p); assert said.contains("сходи сам") : said;
        // Скопил на вещь, а ИИ отдал бы всё за адену; калькулятор; шкуры, которые берёт и другой NPC. Доказать, что выбора нет, нельзя — не трогает, сколько бы ни было.
        for (int[] pile : new int[][] { { 280, 9810, 45, 3 }, { 280, 9810, 10, 3 }, { 281, 9796, 60, 2 }, { 281, 9796, 12, 2 }, { 259, 1495, 40, 2 }, { 347, 4285, 1, 6 } })
        {
            final var hoard = all.get(pile[0]); fresh(); p = hero(all, Math.max(12, hoard.level()), new TreeSet<>(hoard.who()).first(), hoard); final String[] at = hoard.steps().get(pile[3]).at().split("[/ ]"); script(hoard, p, Integer.parseInt(at[0]), 0); p.bag.put(pile[1], (long) pile[2]); p.x = SpawnTable.NPCS.get(hoard.steps().get(pile[3]).npc()).x; p.y = SpawnTable.NPCS.get(hoard.steps().get(pile[3]).npc()).y; MapRegionData.town = new Location(p.x, p.y, 0); final long purse = p.getAdena();
            run(p, 300); assert p.bag.get(pile[1]) == pile[2] && p.getAdena() == purse && on(p, hoard.script()) && p.told.size() == 1 && p.told.get(0).contains(" сходи сам") : name(hoard) + " " + p.bag + p.told + log;
        }
        // В сумке предмет квеста не с того места: этой дорогой не проверяли — не трогает.
        fresh(); p = hero(all, 3, 0, love); script(love, p, 2, 688); p.bag.put(1080, 1L); home(p, love); run(p, 300); assert on(p, love.script()) && p.bag.containsKey(688) && p.bag.containsKey(1080) && p.told.size() == 1 : p.bag + " " + p.told + log;
        // Дошёл до выбора сам, прямо с прошлого разговора: останавливается и тут.
        fresh(); p = hero(all, 3, 0, women); script(women, p, 2, 1093); home(p, women); run(p, 1500); assert women(p) == 3 && on(p, women.script()) && p.bag.containsKey(1094) && !p.bag.containsKey(113) && p.told.size() == 1 : women(p) + " " + p.bag + log; said = report(p); assert said.contains("продвинулся, разговоров: 1; к ") : said;
        // «Убей и собери»: семь было, добил, сдал пачкой с надбавкой. «Бросить квест» после награды не жмёт: он остаётся в журнале.
        fresh(); p = hero(all, 6, 18, orcs); script(orcs, p, 1, 0); p.bag.put(1115, 7L); home(p, orcs); assert run(p, 60) == 0 && !PhantomRealQuests.places(p, now).isEmpty(); final var spot = PhantomRealQuests.places(p, now).get(0);
        assert PhantomRealQuests.doing(p, spot).equals("Делаю квест Orc Hunting: 7 из 10.") && PhantomRealQuests.doing(p, new HuntSpotData.HuntSpot()).isEmpty() : PhantomRealQuests.doing(p, spot);
        hunt(p, orcs); now += 61000; assert PhantomRealQuests.wantsTown(p, now) : "полная пачка — сразу"; home(p, orcs); final long before = p.getAdena(); tick(p); assert PhantomRealQuests.doing(p, null).startsWith("Делаю квест Orc Hunting, иду к ") : PhantomRealQuests.doing(p, null); run(p, 200);
        assert p.getAdena() >= before + 1100 && on(p, orcs.script()) && p.vars.isEmpty() && log.stream().noneMatch(line -> line.contains("gives up")) : p.getAdena() - before + " " + log; said = report(p); assert said.startsWith("Orc Hunting: 7/10 → 0/10, +") : said;
        // Счёт не уходит за пачку, а набранное видно как набранное.
        fresh(); p = hero(all, 6, 18, orcs); script(orcs, p, 1, 0); p.bag.put(1115, 37L); home(p, orcs); PhantomCompat.town = false; PhantomRealQuests.places(p, now); assert PhantomRealQuests.doing(p, spot).equals("Делаю квест Orc Hunting: набрал, сдам, когда буду в городе.") : PhantomRealQuests.doing(p, spot); assert PhantomRealQuests.note(p).equals("Orc Hunting 10/10") : PhantomRealQuests.note(p); PhantomCompat.town = true;
        // Редкий трофей не выпал, а выбора у NPC нет — сдаёт и без него.
        for (int[] rare : new int[][] { { 293, 1488, 53 }, { 273, 1475, 44 } }) { final var vein = all.get(rare[0]); fresh(); p = hero(all, Math.max(8, vein.level()), rare[2], vein); script(vein, p, 1, 0); p.bag.put(rare[1], 10L); home(p, vein); final long had = p.getAdena(); run(p, 300); assert !p.bag.containsKey(rare[1]) && p.getAdena() > had && p.told.isEmpty() : name(vein) + " " + p.bag + p.told + log; }
        final var veins = all.get(293); final int hand = veins.steps().size() - 1; assert PhantomRealQuestModel.proven(veins, hand, "1/0 1488") && PhantomRealQuestModel.proven(veins, hand, "1/0 1488 1489") && !PhantomRealQuestModel.proven(veins, hand, "1/0 1488 1490") && !PhantomRealQuestModel.proven(veins, hand, "2/0 1488");
        // С охоты — в город тем же тактом: отказ «неполное подождёт» и «за этой пачкой уже ходил» не закрывают квесты в самом городе. И у пешки, и у героя, и когда уезжает с неполной пачкой.
        for (boolean led : new boolean[] { false, true }) for (long pack : new long[] { 10, 3 })
        {
            fresh(); p = hero(all, 6, 18, orcs); if (!led) PhantomGuests.guest = null; script(orcs, p, 1, 0); if (!led) p.vars.put("L2HubRealQuest", 260); p.bag.put(1115, pack); home(p, orcs); PhantomCompat.town = false; if (pack == 3) p.level = 19;
            PhantomRealQuests.places(p, now); assert PhantomRealQuests.wantsTown(p, now += 2000) == (pack == 10) : led + " " + pack; for (int i = 0; i < 5; i++) assert !PhantomRealQuests.wantsTown(p, now += 2000); assert pack == 10 || PhantomRealQuests.parting(p, now) : led + " " + log; PhantomCompat.town = true; now += 2000; assert PhantomRealQuests.town(p, now) : led + " " + pack + " " + log; run(p, 40); assert !p.bag.containsKey(1115) : led + " " + pack + " " + p.bag + log;
        }
        // Занят охотой по другому квесту, зашёл в город — сперва сдаёт набранную пачку, хотя выбирал минуты не прошло.
        // Полная пачка: в бою не уходит, ради одной — один раз, наберёт новую — снова; перерос или за новой к другому NPC — только если тот ближе города.
        for (boolean led : new boolean[] { false, true }) {
            fresh(); p = hero(all, 6, 18, orcs); if (!led) PhantomGuests.guest = null; script(orcs, p, 1, 0); if (!led) p.vars.put("L2HubRealQuest", 260); p.bag.put(1115, 9L); home(p, orcs); PhantomCompat.town = false; assert !PhantomRealQuests.wantsTown(p, now) : "девять из десяти"; p.bag.put(1115, 10L); p.combat = true; assert !PhantomRealQuests.wantsTown(p, now += 61000) : "бой не бросает"; p.combat = false;
            assert PhantomRealQuests.wantsTown(p, now += 2000) : led; for (int i = 0; i < 90; i++) assert !PhantomRealQuests.wantsTown(p, now += 61000) : "второй раз с той же пачкой: " + i;
            p.bag.put(1115, 4L); PhantomRealQuests.hunts(p, spot, now); p.bag.put(1115, 10L); assert PhantomRealQuests.wantsTown(p, now += 61000) : "новая пачка"; p.bag.put(1115, 4L); PhantomRealQuests.hunts(p, spot, now); p.bag.put(1115, 10L); p.level = 12; assert !PhantomRealQuests.wantsTown(p, now += 61000) : "за новой не вернётся";
            final Npc rayen = SpawnTable.NPCS.get(30221); p.x = rayen.x + 3000; p.y = rayen.y; MapRegionData.town = new Location(rayen.x - 5000, rayen.y, 0); assert PhantomRealQuests.wantsTown(p, now += 61000) : "NPC ближе города"; PhantomCompat.town = true;
        }
        // Деревня NPC — по зоне возврата: у самого NPC расы нет, и сервер счёл бы его жителем Говорящего острова. Герой сдаёт и там.
        { final var spiders = all.get(283); fresh(); p = hero(all, 15, 123, spiders); script(spiders, p, 1, 0); p.bag.put(9747, 10L); home(p, spiders); final long had = p.getAdena(); run(p, 300); assert !p.bag.containsKey(9747) && p.getAdena() > had && p.told.isEmpty() : p.told + " " + p.bag + log; }
        final var first = all.get(257); { fresh(); p = hero(all, 15, 0, all.get(151)); final var sickness = all.get(151); final int go = java.util.stream.IntStream.range(1, sickness.steps().size()).filter(i -> sickness.steps().get(i).npc() == 0).findFirst().getAsInt(); final String[] way = sickness.steps().get(go).at().split("[/ ]"); script(sickness, p, Integer.parseInt(way[0]), 0); for (int i = 2; i < way.length; i++) p.bag.put(Integer.parseInt(way[i]), 1L);
            p.quests.remove(first.script()); script(first, p, 1, 1084); p.bag.put(752, 10L); home(p, first); PhantomCompat.town = false; assert !PhantomRealQuests.places(p, now).isEmpty() : "на охоте"; PhantomCompat.town = true; now += 2000; assert PhantomRealQuests.town(p, now) : "в городе " + PhantomRealQuests.note(p) + p.told + p.bag + log; run(p, 60); assert !p.bag.containsKey(752) : p.bag + " " + log; }
        // Одноразовый хозяина не ждёт, пока герой перерастёт повторяемый: и рядом, и с набранной пачкой повторяемого в сумке.
        final var guard = all.get(257); final var fever = all.get(151);
        final int hunting = java.util.stream.IntStream.range(1, fever.steps().size()).filter(i -> fever.steps().get(i).npc() == 0).findFirst().getAsInt(); final String[] sick = fever.steps().get(hunting).at().split("[/ ]");
        for (long pack : new long[] { 0, 10 }) { fresh(); p = hero(all, 15, 0, fever); script(fever, p, Integer.parseInt(sick[0]), 0); for (int i = 2; i < sick.length; i++) p.bag.put(Integer.parseInt(sick[i]), 1L); home(p, guard); PhantomCompat.town = false; final var alone = PhantomRealQuests.places(p, now); p.quests.remove(guard.script()); script(guard, p, 1, 1084); if (pack > 0) p.bag.put(752, pack); PhantomGuests.lock = new java.util.concurrent.locks.ReentrantLock(); final var both = PhantomRealQuests.places(p, now); assert !alone.isEmpty() && both.equals(alone) : pack + " " + alone.size() + " " + both.size() + log; PhantomCompat.town = true; }
        // NPC сдачи в глуши, далеко от любого города: за ним не везёт и говорит об этом один раз.
        final var farm = all.get(260); fresh(); p = hero(all, 6, 18, farm); script(farm, p, 1, 0); home(p, farm); MapRegionData.town = new Location(p.x + 30000, p.y, 0); assert PhantomRealQuests.places(p, now).isEmpty(); run(p, 100); assert p.told.size() == 1 && p.told.get(0).contains("далеко от города") : p.told;
        // Перерос с тремя трофеями — сдаёт неполную пачку; сдавать нечего — так и говорит в отчёте. Ни там, ни там не бросает.
        for (long trophies : new long[] { 3, 0 }) { fresh(); p = hero(all, 19, 18, orcs); script(orcs, p, 1, 0); if (trophies > 0) p.bag.put(1115, trophies); home(p, orcs); final long had = p.getAdena(); run(p, 300); assert on(p, orcs.script()) && !p.bag.containsKey(1115) && (p.getAdena() > had) == (trophies > 0) : trophies + " " + p.bag + log; said = report(p); assert said.contains(trophies > 0 ? "продвинулся, разговоров: 1" : "мобы не по уровню") || said.contains("3/10 → 0/10") : said; }
        // Перерос, в другом краю, дороги нет, мобов бьют другие — не бросает ничего и никогда.
        fresh(); p = hero(all, 40, 18, orcs); script(orcs, p, 1, 0); p.bag.put(1115, 3L); home(p, orcs); run(p, 300); final var away = new HuntSpotData.HuntSpot(); for (int i = 0; i < 10; i++) PhantomRealQuests.hunts(p, away, now += 601000); p.x += 60000; run(p, 300); assert on(p, orcs.script()) && !said("gives up") : log;
        fresh(); p = hero(all, 6, 18, orcs); script(orcs, p, 1, 0); p.bag.put(1115, 10L); home(p, orcs); PhantomQuestRoad.wall = from -> true; for (int day = 0; day < 4; day++) { run(p, 60); now += 24 * 3600000L; } assert on(p, orcs.script()) && p.bag.get(1115) == 10L && log.stream().anyMatch(line -> line.contains("guest) leaves Q260 for an hour: no way to ")) : log; assert !PhantomRealQuests.moved(p, PhantomGuests.lock); said = report(p); assert said.contains("пешком туда не дойти") : said; PhantomQuestRoad.wall = from -> false;
        // Бездорожье героя остальным не приговор: квест пешкам по-прежнему предлагают.
        fresh(); PhantomGuests.guest = null; Player other = pawn(6, 18, orcs.start()); only(all, orcs, other); run(other, 900); assert on(other, orcs.script()) : log;
        // Не понял, на чём хозяин остановился, — не трогает.
        fresh(); p = hero(all, 3, 0, love); script(love, p, 9, 0); home(p, love); assert run(p, 200) == 0 && on(p, love.script()) && p.told.isEmpty(); assert report(p).equals("Letters of Love: не понял, на чём ты остановился");
        // Своё оружие квесту не отдаст, а собранное сдаст; билет на пета хозяин обменяет сам.
        fresh(); p = hero(all, 25, 0, uncle); script(uncle, p, 1, 0); p.bag.put(291, 1L); home(p, uncle); assert run(p, 200) == 0 && p.bag.containsKey(291) && p.told.get(0).contains("заберёт твою вещь: Item291") : p.told;
        fresh(); p = hero(all, 25, 0, uncle); script(uncle, p, 3, 0); p.bag.put(7548, 30L); home(p, uncle); run(p, 900); assert done(p, uncle.script()) && p.bag.containsKey(7583) && !p.bag.containsKey(6648) : p.bag + " " + log; said = report(p); assert said.contains("сдал, Item7583") : said;
        // Платить — только в пределах того, что хозяин разрешил тратить.
        for (long mine : new long[] { 50, 500 }) { fresh(); p = hero(all, 12, 53, calc); script(calc, p, 2, 0); p.bag.put(57, 5000L); PhantomGuests.floor = 5000 - mine; home(p, calc); run(p, 200); assert (p.getAdena() == 5000) == (mine == 50) : mine + " " + p.getAdena() + log; if (mine == 50) assert p.told.get(0).contains("просит аден: 100") : p.told; } PhantomGuests.floor = 0;
        // Новые — только по ключу, в городе, без выбора и платы, один повторяемый, пока в журнале меньше двадцати.
        fresh(); p = hero(all, 3, 0, null); home(p, love); assert run(p, 200) == 0 && p.getAllActiveQuests().isEmpty() : log; PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS = true; assert !PhantomRealQuests.wantsTown(p, now) : "ради нового в город не гонит"; now += 61000; run(p, 1500); assert done(p, love.script()) && p.vars.isEmpty() && p.saved.isEmpty() : p.vars + " " + log; said = report(p); assert said.contains("Letters of Love: взял и сдал, +") : said;
        fresh(); p = hero(all, 3, 0, null); final Npc maid = SpawnTable.NPCS.get(women.start()); p.x = maid.x + 900; p.y = maid.y + 700; run(p, 900); assert !p.hasQuestState(women.script()) || !on(p, women.script()) : "там выбор";
        fresh(); p = hero(all, 6, 18, null); for (int i = 0; i < 4; i++) { home(p, orcs); run(p, 1500); } assert p.getAllActiveQuests().stream().filter(q -> all.values().stream().anyMatch(one -> one.script().equals(q.getQuestName()) && !one.once())).count() == 1 : p.quests.keySet() + " " + log;
        fresh(); p = hero(all, 3, 0, null); for (int i = 0; i < 20; i++) { final var filler = new QuestState(ScriptManager.SCRIPTS.get(List.copyOf(all.values()).get(40 + i).script()), p, State.STARTED); } home(p, love); run(p, 300); assert !on(p, love.script()) && !done(p, love.script()) : log; PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS = false;
        // Повторяемый сдан насовсем и взят снова: в отчёте и то и другое, а взял первый раз хозяин — так и сказано.
        final var dream = all.get(261); final int trophy = 1087; PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS = true;
        fresh(); p = hero(all, 15, 0, dream); p.quests.remove(dream.script()); script(dream, p, 1, 0); p.bag.put(trophy, 8L); p.getQuestState(dream.script()).setCond(2); home(p, dream); run(p, 400); assert on(p, dream.script()) && !p.bag.containsKey(trophy) : p.bag + " " + log; said = report(p); assert said.startsWith(dream.name() + ": сдал, взял снова") && !said.contains("взял и сдал") : said;
        fresh(); p = hero(all, 15, 0, dream); p.quests.remove(dream.script()); home(p, dream); run(p, 400); assert on(p, dream.script()) : log; for (int i = 0; i < 2; i++) { p.bag.put(trophy, 8L); p.getQuestState(dream.script()).setCond(2); now += 61000; run(p, 400); } said = report(p); assert said.contains("взял и сдал, раз: 2, взял снова") : said; PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS = false;
        // Чужой сеанс в отчёт не попадает: связь оборвалась, а вечером героя позвали снова.
        fresh(); p = hero(all, 3, 0, love); script(love, p, 2, 688); home(p, love); run(p, 900); assert done(p, love.script()) && PhantomRealQuests.moved(p, PhantomGuests.lock); { final var evening = new java.util.concurrent.locks.ReentrantLock(); assert !PhantomRealQuests.moved(p, evening) && PhantomRealQuests.report(p, evening).isEmpty(); }
        // Доводить свои выключено — ни шагу, и новых не берёт: недоделанное копилось бы в журнале от сеанса к сеансу.
        fresh(); PhantomHuntersConfig.HUNTER_PILOT_QUESTS = false; PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS = true; p = hero(all, 3, 0, null); home(p, love); assert run(p, 300) == 0 && p.getAllActiveQuests().isEmpty() : log; PhantomHuntersConfig.HUNTER_PILOT_NEW_QUESTS = false; fresh(); p = hero(all, 3, 0, love); script(love, p, 2, 688); home(p, love); assert run(p, 200) == 0 && report(p).isEmpty(); PhantomHuntersConfig.HUNTER_PILOT_QUESTS = true;
        // Хозяин забрал его посреди дороги, посреди поиска дороги и у самого NPC: этап и вещи те же, а следующий сеанс доводит.
        for (int when : new int[] { 0, 1, 5, 9 }) { fresh(); org.l2jmobius.commons.threads.ThreadPool.defer = when == 0; p = hero(all, 3, 0, love); script(love, p, 2, 688); home(p, love); run(p, when + 1); final String at = PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(love.script())); final Map<Integer, Long> bag = new TreeMap<>(p.bag);
            PhantomRealQuests.released(p); { final var walks = PhantomRealQuests.class.getDeclaredField("WALKS"); walks.setAccessible(true); assert !((Map<?, ?>) walks.get(null)).containsKey(p.getObjectId()) : "место у NPC и очередь — другим"; } PhantomGuests.guest = null; org.l2jmobius.commons.threads.ThreadPool.defer = false; while (!org.l2jmobius.commons.threads.ThreadPool.LATER.isEmpty()) org.l2jmobius.commons.threads.ThreadPool.LATER.poll().run(); p.goal = null; assert run(p, 60) == 0 && PhantomQuestTalk.signature(p, ScriptManager.SCRIPTS.get(love.script())).equals(at) && p.bag.equals(bag) && p.vars.isEmpty() : when + " " + log;
            PhantomGuests.guest = p; PhantomGuests.lock = new java.util.concurrent.locks.ReentrantLock(); run(p, 900); assert done(p, love.script()) : when + " " + log; }
        // Английский мир — английский отчёт.
        PhantomSpeech.en = true; fresh(); p = hero(all, 3, 0, love); script(love, p, 2, 688); home(p, love); run(p, 900); said = report(p); assert said.matches("Letters of Love: turned in, .*adena.*exp.*") : said; PhantomSpeech.en = false; PhantomGuests.guest = null;
    }
    /** Герой хозяина: сеанс новый, в журнале — только то, что скажут. */
    static Player hero(Map<Integer, PhantomRealQuestModel.Quest> all, int level, int job, PhantomRealQuestModel.Quest q) { final Player p = pawn(level, job, q == null ? 30048 : q.start()); if (q != null) only(all, q, p); p.bag.put(57, 1000L); PhantomGuests.guest = p; PhantomGuests.lock = new java.util.concurrent.locks.ReentrantLock(); return p; }
    /** Хозяин остановился здесь. */
    static void script(PhantomRealQuestModel.Quest q, Player p, int cond, int item) { final QuestState s = ScriptManager.SCRIPTS.get(q.script()).getQuestState(p, true); s.startQuest(); s.setCond(cond); if (item > 0) p.bag.put(item, 1L); }
    static int women(Player p) { return p.getQuestState("Q00002_WhatWomenWant").getCond(); }
    static String report(Player p) { return String.join("|", PhantomRealQuests.report(p, PhantomGuests.lock)); }
"""


if __name__ == "__main__":
    unittest.main()
