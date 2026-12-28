# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Доска Alt+B: земли, клан, почта, друзья (docs/BOARD.md): решения PhantomBoardPick и то, через что идут кнопки."""
import os
import re
import shutil
import tempfile
import unittest
from pathlib import Path

try:
    from . import board_lands_world
    from .board_client import check
    from .test_clan_trials import body
    from .test_hunter_market_chat import ROOT, method, run_java, source
except ImportError:
    import board_lands_world
    from board_client import check
    from test_clan_trials import body
    from test_hunter_market_chat import ROOT, method, run_java, source

H5 = "ct26_highfive"
PAGES = ("BoardLands", "BoardClan", "BoardMail", "BoardFriends")

# Каждая поломка — одно решение: проверка обязана её заметить.
BROKEN = {
    "свой уровень": ("place.level() <= (level + wider)", "place.level() <= (level + wider + 9)"),
    "свободное место": ("(place.crowd() < perSpot) && ", ""),
    "мобов хватает": (" && (place.share() >= PhantomSpotLoad.ENOUGH)", ""),
    "вблизи — ближнее": ("(walk ? near : roomy)", "roomy"),
    "роль": ("Comparator.comparing((Place place) -> !place.suits()).thenComparing(Comparator.comparingDouble(Place::share).reversed())", "Comparator.comparingDouble(Place::share).reversed()"),
    "чужая роль": ("fair.isEmpty() ? places : fair", "places"),
    "тесно везде": ("roomy == null ? -1 : roomy.index()", "-1"),
    "дорога": ("minutes > FAR ? -1 : (int) minutes", "(int) minutes"),
    "полоса": ("Math.min(80, (level / 10) * 10)", "(level / 10) * 10"),
    "день осады": ("at > now ? 0 : -1", "at > 0 ? 0 : -1"),
    "город": ('case "Rune" -> "Руна";', ""),
    "продают первыми": ("Comparator.comparing(Stall::buys).thenComparingInt(Stall::distance)", "Comparator.comparingInt(Stall::distance)"),
    "пустое поле": ('text.replaceAll("\\\\$\\\\w+", "")', "text"),
    "уровень клана": ("level < 10 ? Create.LEVEL", "level < 9 ? Create.LEVEL"),
    "штраф клана": ("now < penaltyUntil ? Create.PENALTY", "now > penaltyUntil ? Create.PENALTY"),
    "сильнейший": ("Comparator.comparingInt(Rank::power).reversed()", "Comparator.comparingInt(Rank::power)"),
    "место клана": ("return i + 1;", "return i;"),
    "друг дважды": ("faces.stream().noneMatch(one -> one.id() == face.id())", "true"),
    "друзья по порядку": ("faces.sort(Comparator.comparingInt(Face::part)", "faces.sort(Comparator.comparingInt((Face one) -> 0)"),
    "разница уровней": ("Math.abs(one.level() - level) <= LEVELS", "true"),
    "свободные первыми": ("Comparator.comparing((Near one) -> !one.free())", "Comparator.comparing((Near one) -> one.free())"),
    "страница есть": ("Math.min(asked, pages(count, size) - 1)", "asked"),
    "дороже показанного": ("(now <= shown)", "true"),
    "лететь некуда": ("(now >= 0)", "true"),
    "место незнакомого": ("pawn || friend || party ? Look.FULL : met ? Look.NICK : Look.NONE", "pawn || friend || party || met ? Look.FULL : Look.NONE"),
    "чужой номер": ("met ? Look.NICK : Look.NONE", "Look.NICK"),
    "свой в пати": ("pawn || friend || party ?", "pawn || friend ?"),
    "длинный ник": ("line.length() <= most ? line", "true ? line"),
}


# Поломки самих страниц: страница, что испорчено.
TORN = {
    "цена не на кнопке": ("BoardLands", '(fee > 0 ? " " + PhantomBoardKit.money(fee) : "")', '""'),
    "цена не в команде": ("BoardLands", '" " + fee + " " + page', '" 999999 " + page'),
    "билет не сверяют": ("BoardLands", "!PhantomBoardPick.agreed(shown, fee)", "false"),
    "лавка закрылась": ("BoardLands", "PhantomBoardPeople.trades(seller) ?", "true ?"),
    "занятого везут": ("BoardLands", "String said = PhantomBoardKit.busy(player);", "String said = null;"),
    "газета закрыта": ("BoardLands", "PhantomBoardHerald.open() ?", "PhantomHerald.enabled() ?"),
    "место живого": ("BoardFriends", "(look(viewer, other) != Look.FULL)", "false"),
    "уровень живого": ("BoardFriends", "final boolean full = look(player, other) == Look.FULL;", "final boolean full = true;"),
    "живой по номеру": ("BoardFriends", " && (look(viewer, other) != Look.NONE)", ""),
}

# Поломки вида: клиент покажет их кашей, страница обязана не пройти.
UGLY = {
    "строка шире карточки": ("BoardFriends", "PhantomBoardSheet.act(95, ", "PhantomBoardSheet.act(105, "),
    "лавок больше экрана": ("BoardLands", "STALLS = 7;", "STALLS = 9;"),
    "кланхоллов больше экрана": ("BoardLands", "HALLS = 8;", "HALLS = 11;"),
    "третья пешка не влезает": ("BoardFriends", "NEAR - 1 : NEAR;", "NEAR : NEAR;"),
}
# Поломки поведения: падает сама проверка мира.
WORLD = {
    "билет прежней страницы": ("BoardPawns", "!PhantomBoardPick.agreed(shown, fee)", "false"),
    "скрытое имя в чёрном списке": ("BoardFriends", """if ((name != null) && !PhantomBiography.hidden(name))
			{
				names.add(name);""", """if (name != null)
			{
				names.add(name);"""),
}


def wide(html):
    """Строки, чьи столбцы вместе шире карточки: клиент раздвинет таблицу, и кнопки съедут за край."""
    rows = re.findall(r"<table width=505 cellpadding=0 cellspacing=0><tr>((?:(?!<table|</tr>).)*)</tr></table>", html)
    return [f"столбцы шире карточки: {row[:80]}" for row in rows if sum(map(int, re.findall(r"<td (?:fix)?width=(\d+)", row))) > 505]


class BoardLandsTest(unittest.TestCase):
    def looks(self, *broken):
        """Беды всех страниц глазами клиента: оба языка, пустой и полный мир, без клана, рядовой, глава."""
        with tempfile.TemporaryDirectory() as tmp:
            board_lands_world.dump(self, tmp, *broken)
            found = {}
            pages = sorted(Path(tmp).glob("*.html"))
            for path in pages:
                html = path.read_text(encoding="utf-8")
                bad = check(html, "noscrollbar" not in html) + wide(html) + (["длиннее куска пакета"] if len(html) > 16250 else [])
                if bad:
                    found[path.stem] = bad
            if not broken and os.environ.get("BOARD_DUMP"):
                Path(os.environ["BOARD_DUMP"]).mkdir(parents=True, exist_ok=True)
                for path in pages:
                    shutil.copy(path, os.environ["BOARD_DUMP"])
            self.assertGreater(len(pages), 150)
            return found

    def test_client_sees_it_right(self):
        """BOARD_DUMP=<папка> — сложить туда готовый html: рисует его data/agents/board/draw.py."""
        self.assertEqual(self.looks(), {})

    def test_client_notices_every_mess(self):
        for name, change in UGLY.items():
            with self.subTest(name):
                self.assertNotEqual(self.looks(change), {})
        for name, change in WORLD.items():
            with self.subTest(name):
                with self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                    self.looks(change)

    def code(self, *change):
        pick = source("BoardPick", H5)
        if change:
            self.assertEqual(pick.count(change[0]), 1, change[0])
            pick = pick.replace(*change)
        return "import java.util.function.*;\n" + CHECK + body(pick) + body(source("SpotLoad"))

    def test_rules(self):
        run_java(self, self.code())

    def test_every_rule_is_checked(self):
        for name, change in BROKEN.items():
            with self.subTest(name):
                with self.assertRaises(self.failureException, msg="поломка не замечена") as caught:
                    run_java(self, self.code(*change))
                # Падает именно проверка, а не сборка испорченного текста.
                self.assertRegex(str(caught.exception), r"AssertionError|IndexOutOfBounds|IllegalArgument")

    def pages(self, page=None, *change):
        """Настоящие методы страниц на заглушках."""
        def cut(name, *signatures):
            code = "\n".join(method(name, one, H5) for one in signatures)
            if name == page:
                self.assertEqual(code.count(change[0]), 1, change[0])
                code = code.replace(*change)
            return code
        lands = cut("BoardLands", "private static String visit(", "private static String stall(", "private static String doors(")
        friends = cut("BoardFriends", "private static Player online(", "private static Look look(", "private static String doing(Player viewer", "private static String person(")
        pick = body(source("BoardPick", H5))
        return "import java.util.function.*;\n" + STAGE.replace("/*lands*/", lands).replace("/*friends*/", friends.replace("Look.", "PhantomBoardPick.Look.").replace("static Look ", "static PhantomBoardPick.Look ")) + pick + body(source("SpotLoad"))

    def test_pages(self):
        """Цена билета видна до нажатия, место живого — только своим, «Сделки» — только при открытой газете."""
        run_java(self, self.pages())

    def test_every_page_rule_is_checked(self):
        for name, change in TORN.items():
            with self.subTest(name):
                with self.assertRaises(self.failureException, msg="поломка не замечена") as caught:
                    run_java(self, self.pages(*change))
                self.assertIn("AssertionError", str(caught.exception))

    def test_fee_is_what_teleport_takes(self):
        """Цена на кнопке и списание считаются одинаково: тот же билет до того же места."""
        fee, fly = method("HunterUi", "static long fee("), method("HunterUi", "static String teleport(Player player, String name, long most)")
        for same in ("find(name)", "destination(view)", "PhantomFares.ticket(player, target)"):
            self.assertIn(same, fee)
            self.assertIn(same, fly)
        # Прежние страницы пешек и поиска вещи возят через ту же сверку: мимо неё к пешкам не летают.
        pawns = method("BoardPawns", "public static String fly(", H5)
        self.assertLess(pawns.index("!PhantomBoardPick.agreed(shown, fee)"), pawns.index("PhantomHunterUi.teleport(player, name, shown)"))
        patch = (ROOT / f"patches/{H5}/0765-board-lands-air.patch").read_text(encoding="utf-8")
        added = "\n".join(line[1:] for line in patch.splitlines() if line.startswith("+"))
        self.assertIn("PhantomBoardPawns.fly(player, args[2], number(args, 3))", added)
        self.assertNotIn("PhantomHunterUi.teleport(", added)
        for page in PAGES:
            self.assertNotIn("_bbshubhunters go", source(page, H5), page)

    def test_nobody_extra(self):
        """В сводку мира попадает только тот, кого доска вправе назвать: одно место на всех, и оно смотрит оба признака."""
        shown = method("BoardPeople", "static boolean shown(", H5)
        self.assertIn("isSecret(player)", shown)
        self.assertIn("PhantomBiography.hidden(player.getName())", shown)
        collect = method("BoardPeople", "private static Sum collect(", H5)
        self.assertLess(collect.index("!shown(pawn)"), collect.index("pawns.put("))
        self.assertLess(collect.index("PhantomBiography.hidden(clan.getLeaderName())"), collect.index("houses.put("))
        # Друзья: и в списке, и по прямой команде с чужим номером.
        self.assertIn("PhantomBoardPeople.shown(other)", method("BoardFriends", "private static Player online(", H5))
        for name in ("call", "add", "say", "pact", "story"):
            self.assertIn("= online(player, id);", method("BoardFriends", f"private static String {name}(", H5))
        self.assertIn("PhantomBiography.hidden(name)", method("BoardFriends", "private static String list(", H5))
        self.assertIn("PhantomBiography.hidden(seat.name)", method("BoardFriends", "private static String one(", H5))

    def test_click_reads_summary(self):
        """Щелчок не обходит мир и не ходит в базу: обход пешек и кланов — только в сводке."""
        for page in PAGES:
            text = source(page, H5)
            for heavy in (".views()", "World.getPlayers()", "getClans()", "DatabaseFactory", "prepareStatement"):
                self.assertNotIn(heavy, text, page)
        self.assertIn("KEEP = 60000", source("BoardPeople", H5))
        self.assertNotIn("fort.getSiege()", "".join(source(page, H5) for page in PAGES))

    def test_board_never_sticks(self):
        """Кнопка наших страниц ведёт на доску: «voice» открыла бы окно без новой страницы. Рядом с окном писем страница уходит всегда."""
        for page in PAGES:
            self.assertNotIn("voice .", source(page, H5), page)
        letters = method("BoardMail", "private static String letters(", H5)
        self.assertLess(letters.index("new ExShowReceivedPostList("), letters.rindex("PhantomBoardKit.show("))
        self.assertLess(letters.index("!GeneralConfig.ALLOW_MAIL"), letters.index("new ExShowReceivedPostList("))

    def test_actions_ask_first(self):
        """Занятый игрок ничего не делает, а зовут и пишут прежними путями: отказ остаётся за пешкой."""
        friends = source("BoardFriends", H5)
        self.assertIn("RequestJoinParty.invite(player, other, PartyDistributionType.BY_TURN)", friends)
        self.assertIn("RequestFriendInvite.invite(player, other)", friends)
        self.assertNotIn("acceptPartyJoin", friends)
        for page, name, act in (("BoardFriends", "call", "RequestJoinParty.invite("), ("BoardFriends", "say", ".onChat("), ("BoardFriends", "pact", ".make(other"), ("BoardClan", "ask", ".onChat("), ("BoardMail", "wanted", ".ask(player"), ("BoardMail", "orders", ".ask(player")):
            code = method(page, f"private static String {name}(", H5)
            self.assertRegex(code[:code.index(act)], r"busy", f"{page}.{name}")
        self.assertRegex(method("BoardKit", "static String busy(", H5), r"(?s)getKarma.*isInCombat.*isInOlympiadMode.*isOnEvent.*ZoneId\.PEACE")

    def test_russian_and_english(self):
        """Каждая строка игроку — на двух языках: русский текст стоит только первым доводом t(…) или у town."""
        for page in PAGES + ("BoardKit", "BoardSheet", "BoardPawns"):
            code = re.sub(r"/\*.*?\*/|//[^\n]*", "", source(page, H5), flags=re.S)
            code = re.sub(r't\("[^"]*[А-Яа-яЁё][^"]*", "[^"А-Яа-яЁё]*"\)', "", code)
            self.assertIsNone(re.search(r'"[^"\n]*[А-Яа-яЁё][^"\n]*"', code), page)

    def test_menu(self):
        """Выключенное в мире не стоит в меню."""
        board = source("Board", H5)
        for command, key in (("clan top", "() -> PhantomHuntersConfig.HUNTER_CLAN_TOP"), ("mail wanted", "PhantomRequests::enabled"), ("mail orders", "PhantomCraftChain::working"), ("friends consta", "PhantomConsta::enabled")):
            self.assertIn(f'"_bbspage {command}", {key})', board)


CHECK = r"""
class Check {
    static PhantomBoardPick.Place at(int index,int level,int mobs,int crowd,int distance){return new PhantomBoardPick.Place(index,level,mobs,crowd,distance,false,false);}
    static PhantomBoardPick.Place role(int index,int mobs,boolean suits,boolean against){return new PhantomBoardPick.Place(index,30,mobs,0,100,suits,against);}
    static int spot(int level,boolean walk,PhantomBoardPick.Place... places){return PhantomBoardPick.spot(List.of(places),level,2,walk);}
    static PhantomBoardPick.Near near(int id,int level,boolean free,int distance){return new PhantomBoardPick.Near(id,level,free,distance);}
    static PhantomBoardPick.Face face(int id,String name,int part){return new PhantomBoardPick.Face(id,name,part);}
    static String ids(List<PhantomBoardPick.Face> faces){String s="";for(var f:faces)s+=f.id()+" ";return s.strip();}
    public static void main(String[] args) {
        // Куда идти. Свой уровень раньше просторного чужого, потолок — свой уровень.
        assert spot(30,false,at(1,28,20,0,900),at(2,33,90,0,10))==1;
        assert spot(30,false,at(1,27,20,0,900),at(2,26,90,0,10))==1;
        assert spot(30,false,at(2,33,90,0,10))==2 : "ближе ничего нет — берём чуть выше";
        assert spot(30,false)==-1 && spot(30,false,at(1,60,50,0,1))==-1;
        // Занятое и пустое поле уступают свободному.
        assert spot(30,true,at(1,30,40,2,10),at(2,30,10,1,900))==2;
        assert spot(30,true,at(1,30,1,0,10),at(2,30,10,0,900))==2;
        // Пешком — ближнее, по воздуху — просторнее, а куда зовут эту роль — раньше всех.
        assert spot(30,true,at(1,30,90,0,900),at(2,30,10,0,10))==2 && spot(30,false,at(1,30,90,0,900),at(2,30,10,0,10))==1;
        assert spot(30,false,role(1,90,false,false),role(2,10,true,false))==2;
        assert spot(30,false,role(1,90,false,true),role(2,10,false,false))==2 && spot(30,false,role(1,90,false,true))==1;
        // Тесно везде: туда, где на каждого больше мобов.
        assert spot(30,false,at(1,30,12,5,1),at(2,30,90,5,900))==2;
        assert PhantomBoardPick.minutes(6000,130)==1 && PhantomBoardPick.minutes(60000,130)==10 && PhantomBoardPick.minutes(10,130)==1;
        assert PhantomBoardPick.minutes(300000,130)==-1 && PhantomBoardPick.minutes(100,0)==-1;
        assert PhantomBoardPick.band(3)==1 && PhantomBoardPick.band(10)==10 && PhantomBoardPick.band(59)==50 && PhantomBoardPick.band(97)==80;
        assert PhantomBoardPick.siege(true,0,5)==1 && PhantomBoardPick.siege(false,9,5)==0 && PhantomBoardPick.siege(false,3,5)==-1 && PhantomBoardPick.siege(false,0,5)==-1;
        for (String castle : "Gludio Dion Giran Oren Aden Innadril Goddard Rune Schuttgart".split(" ")) assert PhantomBoardPick.town(castle,false).matches("[А-Яа-я]+") && PhantomBoardPick.town(castle,true).equals(castle) : castle;
        assert PhantomBoardPick.town("Giran Castle Town",false).equals("Гиран") && PhantomBoardPick.town("Town of Oren",true).equals("Oren") && PhantomBoardPick.town("Hunters Village",false).equals("Hunters Village");
        // Рынок.
        var stalls=PhantomBoardPick.stalls(List.of(new PhantomBoardPick.Stall(1,true,5),new PhantomBoardPick.Stall(2,false,900),new PhantomBoardPick.Stall(3,false,20)));
        assert stalls.get(0).id()==3 && stalls.get(1).id()==2 && stalls.get(2).id()==1;
        assert PhantomBoardPick.typed("$count ; 300 ; coal").equals("; 300 ; coal") && PhantomBoardPick.typed("$what").isEmpty() && PhantomBoardPick.typed(" 1 000 ").equals("1 000");
        // Клан.
        assert PhantomBoardPick.create(true,80,0,5)==PhantomBoardPick.Create.MEMBER && PhantomBoardPick.create(false,9,0,5)==PhantomBoardPick.Create.LEVEL;
        assert PhantomBoardPick.create(false,10,0,5)==PhantomBoardPick.Create.READY && PhantomBoardPick.create(false,10,9,5)==PhantomBoardPick.Create.PENALTY;
        var ranks=PhantomBoardPick.ranks(List.of(new PhantomBoardPick.Rank(1,10,"b"),new PhantomBoardPick.Rank(2,90,"c"),new PhantomBoardPick.Rank(3,10,"A")));
        assert PhantomBoardPick.rank(ranks,2)==1 && PhantomBoardPick.rank(ranks,3)==2 && PhantomBoardPick.rank(ranks,1)==3 && PhantomBoardPick.rank(ranks,7)==0;
        // Билет: не дороже, чем стояло на кнопке.
        assert PhantomBoardPick.agreed(6800,6800) && PhantomBoardPick.agreed(6800,3400) && PhantomBoardPick.agreed(0,0) && !PhantomBoardPick.agreed(6800,6801) && !PhantomBoardPick.agreed(0,1) && !PhantomBoardPick.agreed(6800,-1);
        // Живой: друг и свой в пати — целиком, с кем играли — ник, незнакомый — никак. Пешка — всегда целиком.
        assert PhantomBoardPick.look(false,false,false,false)==PhantomBoardPick.Look.NONE && PhantomBoardPick.look(false,false,false,true)==PhantomBoardPick.Look.NICK;
        assert PhantomBoardPick.look(false,true,false,false)==PhantomBoardPick.Look.FULL && PhantomBoardPick.look(false,false,true,false)==PhantomBoardPick.Look.FULL && PhantomBoardPick.look(true,false,false,false)==PhantomBoardPick.Look.FULL;
        // Друзья: в игре по имени, знакомые как пришли, остальные; друг не повторяется знакомым.
        assert ids(PhantomBoardPick.faces(List.of(face(1,"zed",0),face(2,"off",2),face(9,"new",1),face(8,"brand",1),face(1,"zed",1),face(3,"Abe",0)))).equals("3 1 9 8 2");
        var near=PhantomBoardPick.near(List.of(near(1,30,false,1),near(2,33,true,1),near(3,31,true,900),near(4,31,true,5),near(5,40,true,1)),30,3);
        assert near.size()==3 && near.get(0).id()==4 && near.get(1).id()==3 && near.get(2).id()==2;
        assert PhantomBoardPick.near(List.of(near(5,40,true,1)),30,3).isEmpty();
        // Листы: пусто, ровно, с хвостом, страница, которой больше нет.
        var twenty=new ArrayList<Integer>(); for (int i=0;i<20;i++) twenty.add(i);
        assert PhantomBoardPick.pages(0,6)==1 && PhantomBoardPick.pages(12,6)==2 && PhantomBoardPick.pages(20,6)==4;
        assert PhantomBoardPick.sheet(twenty,3,6).equals(List.of(18,19)) && PhantomBoardPick.sheet(twenty,99,6).equals(List.of(18,19)) && PhantomBoardPick.sheet(List.of(),5,6).isEmpty();
        assert PhantomBoardPick.cut("Kozodoy",16).equals("Kozodoy") && PhantomBoardPick.cut("WWWWWWWWWWWWWWWWW",16).length()==16 && PhantomBoardPick.cut(null,5).isEmpty();
    }
}
"""

STAGE = r"""
class Check {
    static final String LANDS="_bbspage lands", FRIENDS="_bbspage friends";
    static String t(String ru,String en){return ru;}
    /*lands*/
    static String market(Player p,int page,String said){return "MARKET "+page+" "+said;}
    static String visit(Player p,int id,long shown){return visit(p,id,shown,2);}
    /*friends*/
    static String doing(Pawn pawn,int most){return "pawn at "+pawn.spot();}
    static String word(String kind){return kind;}
    static String pacts(Player p,Player o){return "";}
    static boolean has(String text,String... parts){for(String part:parts)if(text==null||!text.contains(part))return false;return true;}
    public static void main(String[] args) {
        Player me=new Player(1,"Me",30), shop=new Player(2,"Shop",31); shop.pawn=true; shop.store=true;
        var row=new Stall(2,"Shop",false,"wts",3,"Giran",5,6,7);
        PhantomFares.now=6800;
        assert has(stall(me,row,2),"К лавке 6 800","lands fly 2 6800 2") : stall(me,row,2);
        PhantomFares.now=0;
        assert has(stall(me,row,0),"\"К лавке\"","lands fly 2 0 0");
        // Летит за показанную цену и дешевле, но не дороже.
        PhantomFares.now=6800; assert visit(me,2,6800)==null && PhantomHunterUi.flew==1 && visit(me,2,9000)==null && PhantomHunterUi.flew==2;
        PhantomFares.now=7000; String said=visit(me,2,6800);
        assert PhantomHunterUi.flew==2 && has(said,"MARKET 2","7 000") : said;
        // Цена выросла между сверкой и списанием: улететь дороже, чем на кнопке, нельзя.
        final long before=PhantomFares.now; PhantomFares.now=500; PhantomHunterUi.rises=500; assert has(visit(me,2,500),"подорожал") && PhantomHunterUi.flew==2; PhantomHunterUi.rises=0; PhantomFares.now=before;
        shop.store=false; assert has(visit(me,2,9000),"уже нет") && PhantomHunterUi.flew==2;
        shop.store=true; PhantomHunterUi.nowhere=true; assert has(visit(me,2,9000),"уже нет"); PhantomHunterUi.nowhere=false;
        assert has(visit(me,77,9000),"уже нет");
        PhantomBoardKit.busy="бой"; assert has(visit(me,2,9000),"бой") && PhantomHunterUi.flew==2; PhantomBoardKit.busy=null;
        // Газета: ключ жителей включён, а сама вкладка закрыта.
        assert !doors().contains("herald"); PhantomBoardHerald.on=true; assert doors().contains("_bbspage herald market");
        // Незнакомый живой по номеру — как тот, кого нет.
        Player human=new Player(3,"Human",55);
        assert online(me,3)==null && person(me,3,"").equals(person(me,999,"")) && !person(me,3,"").contains("Human");
        // Играли вместе: ник и письмо, без места, уровня и класса.
        PhantomRecent.rows.add(new Row(3,"Human")); String met=person(me,3,"");
        assert has(met,"Human","say 3") && !met.contains("Giran") && !met.contains("55") && !met.contains("Gladiator") && doing(me,human).isEmpty() : met;
        PhantomRecent.rows.clear(); PhantomRecent.rows.add(new Row(3,"Another")); assert online(me,3)==null;
        // Друг и свой в пати — целиком.
        me.friends.add(3); assert has(person(me,3,""),"Human","Giran","55","Gladiator"); me.friends.clear();
        me.party=human.party=new Object(); assert has(person(me,3,""),"Human","в твоей пати"); me.party=null; assert online(me,3)==null;
        // Пешка мира места не прячет.
        PhantomBoardPeople.pawns.put(2,new Pawn("Cruma")); assert has(person(me,2,""),"Shop","pawn at Cruma");
    }
}
class Player{static Map<Integer,Player> all=new HashMap<>();int id,level;String name;boolean pawn,store;Object party;Set<Integer> friends=new HashSet<>();
    Player(int i,String n,int l){id=i;name=n;level=l;all.put(i,this);} int getObjectId(){return id;} String getName(){return name;} int getLevel(){return level;} boolean isInOfflineMode(){return false;} boolean isInParty(){return party!=null;} Object getParty(){return party;} Set<Integer> getFriendList(){return friends;} Clan getClan(){return null;}}
class Clan{String getName(){return "";}}
class World{static Player getPlayer(int id){return Player.all.get(id);}}
record Location(int x,int y,int z){}
record Stall(int id,String name,boolean buys,String title,int goods,String town,int x,int y,int z){}
record Pawn(String spot){}
record Known(int id,String kind,long at){}
record Row(int id,String name){}
enum Tab{LANDS,FRIENDS}
class PhantomFares{static long now;static long ticket(Player p,Location to){return now;}}
class PhantomHunterUi{static int flew;static boolean nowhere;static long fee(Player p,String n){return nowhere?-1:PhantomFares.now;}static long rises;static String teleport(Player p,String n,long most){PhantomFares.now+=rises;if(PhantomFares.now>most)return "билет подорожал";flew++;return null;}}
class PhantomBoardHerald{static boolean on;static boolean open(){return on;}}
class PhantomHerald{static boolean enabled(){return true;}}
class PhantomBoardTown{static boolean on(String key){return false;}}
class PhantomSpeech{static boolean en(){return false;}}
class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.pawn;}}
class PhantomRelations{static boolean isHunter(Player p){return p.pawn;}}
class PhantomBiography{static boolean enabled(){return true;}}
class PhantomUi{static String className(Player p){return "Gladiator";}}
class MapRegionData{static MapRegionData getInstance(){return new MapRegionData();}String getClosestTownName(Player p){return "Giran.";}}
class PhantomRecent{static List<Row> rows=new ArrayList<>();static boolean visible(Player a,Player b){return b!=null&&a!=b;}static PhantomRecent history(Player p){return new PhantomRecent();}List<Row> select(String f){return rows;}}
class Sum{Map<Integer,Pawn> pawns(){return PhantomBoardPeople.pawns;}}
class PhantomBoardPeople{static Map<Integer,Pawn> pawns=new HashMap<>();static boolean shown(Player p){return p!=null;}static boolean trades(Player p){return p!=null&&p.store;}static Sum sum(){return new Sum();}static List<Known> known(Player p){return List.of();}}
class PhantomBoard{static final String NOTE="",HOT="",GOOD="";static String clean(String s){return s;}static String note(String s){return s;}static String color(String c,String s){return s;}static String title(String a,String b){return a+"|"+b+"|";}static String box(String a,String b){return a+b;}static String button(String l,String c,int w){return "\""+l+"\" "+c+";";}}
class PhantomBoardSheet{static String small(String l,String c,int w){return PhantomBoardKit.small(l,c,w);}static String text(int w,String s){return s;}static String act(int w,String s){return s;}static String row(String... s){return String.join("",s);}static String buttons(String... s){return String.join("",s);}static String gold(String s){return s;}static String good(String s){return s;}static String name(String n,String c){return n;}}
class PhantomBoardKit{static String busy;static String busy(Player p){return busy;}static String money(long n){return String.format(Locale.ROOT,"%,d",n).replace(',',' ');}static String name(String s,int n){return s;}static String said(String s){return s;}static String day(long at){return "";}static String small(String l,String c,int w){return "\""+l+"\" "+c+";";}static String show(Player p,Tab t,String page,String c){return c;}}
"""

if __name__ == "__main__":
    unittest.main()
