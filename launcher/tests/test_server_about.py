# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«О сервере». Версия и активные режимы гейма, маршруты, перевод и ограничения клиента High Five."""

import re
import sys
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

if __package__:
    from . import board_client, board_home_world as home
    from .test_hunter_market_chat import ROOT, method, run_java, source
else:
    import board_client
    import board_home_world as home
    from test_hunter_market_chat import ROOT, method, run_java, source

sys.path.insert(0, str(ROOT / "launcher"))
from l2hub import __version__, modes, servers  # noqa: E402
from l2hub.patching import parse_patch  # noqa: E402

H5 = "ct26_highfive"


class ServerAbout(unittest.TestCase):
    def test_active_modes(self):
        p = {"id": "guest", "chronicle": H5, "type": "mobius"}
        for active, expected in [([], "custom"), (["hardcore"], "hardcore"), (["x10", "live"], "x10,live")]:
            with self.subTest(active=active):
                env = {"L2HUB_VERSION": "old", "L2HUB_MODES": "old", "other": "keep"}
                switches = [{"id": "auto", "value": False}]
                cards = [{"id": key, "active": key in active, "title": "private"} for key in ("hardcore", "x10", "live")]
                with patch.object(modes, "switches", return_value=switches), patch.object(modes, "mode_list", return_value=(cards, {})) as read:
                    servers._board_environment(p, env)
                    read.assert_called_once_with(p, {"auto": switches[0]})
                self.assertEqual(env, {"other": "keep", "L2HUB_VERSION": __version__, "L2HUB_MODES": expected})

    def test_no_inherited_caption_or_failed_start(self):
        for p in [{"id": "interlude"}, {"id": "other", "chronicle": "epilogue"}]:
            env = {"L2HUB_VERSION": "1.2.3", "L2HUB_MODES": "live"}
            with patch.object(modes, "switches", side_effect=AssertionError):
                servers._board_environment(p, env)
            self.assertEqual(env, {})
        env = {"L2HUB_MODES": "live"}
        with patch.object(modes, "switches", side_effect=ValueError("private")), self.assertLogs(servers.__name__, "WARNING") as log:
            servers._board_environment({"id": H5}, env)
        self.assertNotIn("private", "".join(log.output))
        self.assertEqual(env, {"L2HUB_VERSION": __version__})

    def test_game_only(self):
        for part in ("game", "login"):
            p = {"id": H5, "ports": {"game": 123, "login": 456}}
            parent = {"L2HUB_MODES": "inherited"}
            with (
                patch.object(servers, "_hidden_console") as launch,
                patch.object(servers, "_part_command", return_value=["test"]),
                patch.object(servers, "read_pids", return_value={}),
                patch.object(servers, "_write_pids"),
                patch.object(servers, "_wait_start"),
                patch.object(servers, "log_file"),
                patch.object(modes, "switches", return_value=[]),
                patch.object(modes, "mode_list", return_value=([{"id": "live", "active": True}], {})),
                patch.object(servers, "os", SimpleNamespace(environ=parent)),
            ):
                servers._spawn_part(p, part, ROOT)
                self.assertEqual(parent, {"L2HUB_MODES": "inherited"})
                if part == "game":
                    self.assertEqual(launch.call_args.kwargs["env"]["L2HUB_MODES"], "live")
                else:
                    self.assertNotIn("env", launch.call_args.kwargs)

    def test_routes(self):
        menu = source("Board", H5).split("List<Item> MENU", 1)[1].split("item(Tab.FAVORITE", 1)[0]
        self.assertLess(menu.index('"_bbshubworld"'), menu.index('"_bbshubserver"'))
        self.assertLess(menu.index('"_bbshubserver"'), menu.index('"_bbshubhelp"'))
        raw = (ROOT / "patches" / H5 / "0812-server-about.patch").read_bytes()
        self.assertEqual(len(parse_patch(raw)), 5)
        added = "\n".join(line[1:] for line in raw.decode().splitlines() if line.startswith("+"))
        for text in ('"server".equalsIgnoreCase(command) ? L2HubHelp.ABOUT : L2HubHelp.COMMAND',
                     'String ABOUT = "_bbshubserver"', 'worldRow(sb, tr("О сервере"), L2HubHelp.ABOUT',
                     'html = about(player)', 'PhantomBoardAbout.content(player)', 'getHandler("server")',
                     'PhantomServerFacts.professions(', 'ASKED.get().equals(L2HubHelp.ABOUT)'):
            self.assertIn(text, added)
        self.assertIn('"_bbshubhelp"', source("BoardAbout", H5))

    def test_public_fields_only(self):
        facts = source("ServerFacts", H5)
        about = source("BoardAbout", H5)
        self.assertNotIn("PhantomBoardSheet", facts)
        self.assertNotIn("Config.", about)
        self.assertEqual(set(re.findall(r'System.getenv\("([^"]+)"\)', facts)), {"L2HUB_VERSION", "L2HUB_MODES"})
        self.assertEqual(re.findall(r"\bplayer\.(\w+)\(", about), ["getLevel"])
        for private in ("getAccountName(", "getName(", "getHostAddress(", "getAddress(", "getClient(",
                        "getProperty(", "Files.", "PhantomOnline.count(", "World.getPlayers(", "World.getVisibleObjects("):
            self.assertNotIn(private, facts + about)
        self.assertIn("PhantomOnline.latest()", facts)
        self.assertIn("_latest = new Sample(counts,", source("Online"))

    def test_loaded_page(self):
        """Настоящие сборщик, страница, рамка и счётчик размеров. Вместо мира только источники значений."""
        # Запускаем также проверку из мира на исходной разметке. В ней есть неразрывные пробелы.
        patch = (ROOT / "patches" / H5 / "0812-server-about.patch").read_text(encoding="utf-8")
        condition, = re.findall(r'check\("about: rates and commands", (.+)\);', patch)
        body = CHECK.replace("// ABOUT_PROBE", f"yes({condition}, about);")
        with tempfile.TemporaryDirectory() as tmp:
            run_java(self, model(body.replace("DUMP", Path(tmp).as_posix())))
            pages = sorted(Path(tmp).glob("*.html"))
            self.assertEqual(len(pages), 6)
            for path in pages:
                with self.subTest(page=path.stem):
                    html = path.read_text(encoding="utf-8")
                    self.assertLess(len(html.encode("utf-16le")) // 2, 14500)
                    self.assertNotIn("noscrollbar", html)
                    self.assertEqual(board_client.check(html), [])
                    self.assertLessEqual(board_client.Page(html).height, 705)


def model(body):
    code = {name: home.page(name) for name in (*home.PAGES, "BoardSheet", "ServerFacts", "BoardAbout")}
    code["TeleportLands"] = re.sub(r"(?m)^(package|import) .*\n", "", source("TeleportLands"))
    # В стенде все классы лежат в одном пакете. Вложенные типы сборщика заменяют снятые импорты.
    for record in re.findall(r"record (\w+)\(", code["ServerFacts"]):
        code["BoardAbout"] = re.sub(rf'(?<![\w."]){record}\b', "PhantomServerFacts." + record, code["BoardAbout"])
    assert home.STUBS.count("return new ItemTemplate();") == 1
    stubs = home.STUBS.replace("return new ItemTemplate();", "return new ItemTemplate(id);")
    for name, extra in (
        ("PhantomBoardPick", method("BoardPick", "static int pages(", H5)),
        ("PhantomBoardKit", "\n".join(method("BoardKit", "static String " + sig, H5) for sig in ("t(", "small(", "money("))),
        ("CommunityBoardConfig", "static boolean COMMUNITYBOARD_ENABLE_HEAL=true; static int COMMUNITYBOARD_CURRENCY=57;"),
        ("ItemTemplate", "final int id; ItemTemplate(int id){this.id=id;}"),
        ("ServerConfig", "static int MAX_CHARACTERS_NUMBER_PER_ACCOUNT=7;"),
        ("PhantomHuntersConfig", HUNTERS),
        ("PhantomAlts", "static boolean enabled(){return true;}"),
        ("PlayerConfig", PLAYER),
        ("Castle", "Calendar date; Calendar getSiegeDate(){return date;} Castle getSiege(){return this;} boolean isInProgress(){return false;}"),
    ):
        original = "class " + name + " {"
        assert stubs.count(original) == 1, name
        stubs = stubs.replace(original, original + "\n" + extra + "\n")
    return home.IMPORTS + "import java.math.BigDecimal;\n" + home.CHECK.replace("//BODY", body) + stubs + STUBS + "\n".join(code.values())


HUNTERS = """
static boolean HORDE_ENABLED, HUNTER_CLANS, HUNTER_PK_PLAYERS, HUNTER_QUESTS, HUNTER_REAL_QUESTS, HUNTER_RAIDS, HUNTER_TWINKS;
static int HUNTER_PK_SHARE, HUNTER_TWINK_COUNT;
static String HUNTERS_MODE="ALWAYS";
"""

PLAYER = """
static int PLAYER_MAXIMUM_LEVEL=86, MAX_SUBCLASS=3, DEATH_PENALTY_CHANCE=20;
static boolean AUTO_LOOT, AUTO_LOOT_RAIDS, AUTO_LEARN_SKILLS, ALT_GAME_SUBCLASS_WITHOUT_QUESTS;
"""

STUBS = r"""
class RatesConfig {
    static float RATE_XP=1, RATE_SP=1, RATE_DEATH_DROP_AMOUNT_MULTIPLIER=1, RATE_DEATH_DROP_CHANCE_MULTIPLIER=1;
    static Map<Integer,Float> RATE_DROP_AMOUNT_BY_ID=new HashMap<>(), RATE_DROP_CHANCE_BY_ID=new HashMap<>();
    static float RATE_SPOIL_DROP_AMOUNT_MULTIPLIER=1, RATE_SPOIL_DROP_CHANCE_MULTIPLIER=1, RATE_RAID_DROP_AMOUNT_MULTIPLIER=1, RATE_RAID_DROP_CHANCE_MULTIPLIER=1;
    static float RATE_QUEST_REWARD_XP=1, RATE_QUEST_REWARD_SP=1, RATE_PARTY_XP=1, RATE_PARTY_SP=1, RATE_QUEST_REWARD_ADENA=1, QUEST_ITEM_DROP_AMOUNT_MULTIPLIER=1;
    static float RATE_VITALITY_LEVEL_1=1.5f, RATE_VITALITY_LEVEL_2=2, RATE_VITALITY_LEVEL_3=2.5f, RATE_VITALITY_LEVEL_4=3, RATE_KARMA_EXP_LOST=1;
    static float RATE_KARMA_LOST=0.5f;
    static int PLAYER_RATE_DROP, PLAYER_DROP_LIMIT, KARMA_RATE_DROP=40, KARMA_DROP_LIMIT=10;
    static int PLAYER_RATE_DROP_ITEM, PLAYER_RATE_DROP_EQUIP, PLAYER_RATE_DROP_EQUIP_WEAPON;
    static int KARMA_RATE_DROP_ITEM=50, KARMA_RATE_DROP_EQUIP=40, KARMA_RATE_DROP_EQUIP_WEAPON=10;
}
class DynamicExpRateData {
    static boolean active;
    static DynamicExpRateData getInstance(){return new DynamicExpRateData();}
    boolean isEnabled(){return active;}
    float getDynamicExpRate(int n){assert n>=1 && n<=85;return n<21?15:n<80?5:1;}
    float getDynamicSpRate(int n){assert n>=1 && n<=85;return n<21?15:n<76?6:n<80?5:3;}
}
class PvpConfig {static int PVP_NORMAL_TIME=120000, PVP_PVP_TIME=60000, KARMA_PK_LIMIT=6;}
class ChampionMonstersConfig {
    record Tier(double frequency){}
    static boolean CHAMPION_ENABLE=true, SUPER_CHAMPION_ENABLE=true;
    static Tier CHAMPION_RED=new Tier(1), CHAMPION_BLUE=new Tier(2), CHAMPION_SUPER=new Tier(0.04);
}
class DualboxCheckConfig {static int DUALBOX_CHECK_MAX_PLAYERS_PER_IP=2;}
class L2HubX10Config {static boolean ADENA_ALWAYS_DROP;}
class OlympiadConfig {static boolean OLYMPIAD_ENABLED=true;}
class L2HubOlympiadForecast {static long competitionStart(){return -1;}}
class PhantomsConfig {static boolean PHANTOMS_ENABLED=true;}
class PhantomFort {static boolean enabled(){return true;}}
class PhantomSorties {static boolean enabled(){return true;}}
class PhantomChat {static boolean brainEnabled(){return true;}}
class PhantomOnline {
    record Counts(int live,int hunters,int phantoms){}
    static Counts counts=new Counts(3,271,9876);
    static Counts latest(){return counts;}
}
class ExperienceLossData {static ExperienceLossData getInstance(){return new ExperienceLossData();} double getPercentLost(int n){return 3.125;}}
record EnchantItemGroup(int safe){double getChance(int n){return n<safe ? 100:66;}}
class EnchantItemGroupsData {
    static EnchantItemGroupsData getInstance(){return new EnchantItemGroupsData();}
    Object getScrollGroup(int n){return n==0?this:null;}
    EnchantItemGroup getItemGroup(ItemTemplate item,int group){return new EnchantItemGroup(item.id==6379?4:3);}
}
"""

CHECK = r"""
        Player p = new Player(51, "private");
        PhantomBoardTown.tp = true;
        CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE = 1500;
        PhantomBoardTown.off.clear();
        PhantomWorldTime.day = 97;
        PhantomServerFacts.professions(true, true, false);
        var bad = PhantomServerFacts.launch("1.2.3<img>", "live,<img>,live,private");
        is("", bad.version(), "версия");
        is(List.of("live"), bad.modes(), "режимы");
        is(List.of(), PhantomServerFacts.launch(null, null).modes(), "без лаунчера");
        is("_bbshubserver", PhantomBoard.bookmark("_bbshubserver"), "закладка");
        for (int i=0; i<3; i++) {
            p.level = i==0 ? 1 : i==1 ? 33 : 75;
            RatesConfig.RATE_XP = RatesConfig.RATE_SP = i==0 ? 1 : i==1 ? 3 : 10;
            DynamicExpRateData.active = i==2;
            RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER = i==0 ? 1 : 3;
            RatesConfig.RATE_DEATH_DROP_CHANCE_MULTIPLIER = i==2 ? 2 : 1;
            RatesConfig.RATE_DROP_AMOUNT_BY_ID.put(57,i==2 ? 5f:RatesConfig.RATE_XP);
            var s = PhantomServerFacts.read(p.level);
            is(97, s.world().day(), "день");
            is(3, s.world().people(), "игроки");
            is(271, s.world().pawns(), "пешки");
            is(i==2 ? 5f:RatesConfig.RATE_XP,s.rates().scale().current().xp(),"опыт");
            is(i==2 ? 2f:1f, s.rates().adena().chance(), "шанс по умолчанию");
            is(3, s.rules().weapon().safe(), "оружие");
            is(4, s.rules().full().safe(), "цельная броня");
            for (boolean en : List.of(false,true)) {
                PhantomSpeech.english = en;
                String prefix = (en ? "en" : "ru")+i;
                String actual = PhantomBoardAbout.content(p);
                final String about = actual;
                final int PAGE_LIMIT = 16250;
                // ABOUT_PROBE
                String html = actual.replace("&nbsp;", " ");
                yes(html.contains("High Five") && html.contains("1500") && html.contains("3.125%"), html);
                yes(!html.contains("private") && !html.contains("9876") && !html.contains("null"), html);
                yes(html.contains("bypass _bbshubhelp\"") && html.contains(en ? "Commands" : "Команды"), html);
                yes(html.contains(en ? "Class master 1, 2" : "Профессии у мастера 1, 2"), html);
                if(i==0) yes(html.contains(en?"retail":"как на официале"),html);
                if(i==1) yes(html.contains("SP x3"),html);
                if(i==2) {
                    yes(html.contains("SP x6") && html.contains("76") && html.contains("SP x5"), html);
                    yes(html.contains(en?"Drops x3, chance x2":"Дроп x3, шанс x2"),html);
                }
                String wrapped = PhantomBoard.wrap(p, "_bbshubserver", en?"About the server":"О сервере",actual);
                java.nio.file.Files.writeString(java.nio.file.Path.of("DUMP", prefix+".html"),wrapped);
            }
        }
        var cap = PhantomServerFacts.read(100).rates().scale();
        is(85,cap.level(),"предел");
        is(1f,cap.current().xp(),"последняя ступень");
        is(3f,cap.current().sp(),"последний SP");
        is(0,cap.nextLevel(),"нет следующего");
        is(21,PhantomServerFacts.read(20).rates().scale().nextLevel(),"первый переход");
        RatesConfig.RATE_DROP_CHANCE_BY_ID.put(57,1.25f);
        RatesConfig.RATE_DROP_AMOUNT_BY_ID.clear();
        is(new PhantomServerFacts.Drop(3f,1.25f),PhantomServerFacts.read(1).rates().adena(),"отдельные списки");
        ChampionMonstersConfig.CHAMPION_ENABLE = false;
        RatesConfig.PLAYER_RATE_DROP = 12;
        RatesConfig.PLAYER_RATE_DROP_ITEM = 10;
        PhantomOnline.counts = null;
        PhantomsConfig.PHANTOMS_ENABLED = false;
        PhantomHuntersConfig.HUNTER_PK_SHARE = 50;
        PhantomHuntersConfig.HORDE_ENABLED = true;
        PhantomBoardTown.tp = false;
        PhantomBoardTown.off.add("TownBuffer");
        PlayerConfig.ENABLE_VITALITY = false;
        var last = PhantomServerFacts.read(1);
        yes(!last.life().pk() && !last.life().pawns() && !last.life().horde() && !last.life().brain(),"модуль выключен");
        yes(!last.services().heal() && !last.services().buffer() && !last.services().alts(),"нет услуг");
        yes(!last.rules().superChampions(), "общий выключатель");
        is(new PhantomServerFacts.Loss(12,1),last.rules().plain(),"лимит после первой вещи");
        String empty = PhantomBoardAbout.render(last, true).replace("&nbsp;", " ");
        yes(empty.contains("Karma decay per XP x2"),empty);
        yes(!empty.contains("Players ") && !empty.contains("1500") && empty.contains("Vitality off"),empty);
        PhantomHuntersConfig.HUNTER_BOARD_TABS = false;
        is(null,PhantomBoard.wrap(p,"_bbshubserver","",empty),"рамку даёт прежняя доска");
"""


if __name__ == "__main__":
    unittest.main()
