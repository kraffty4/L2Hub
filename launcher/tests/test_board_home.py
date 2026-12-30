# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Доска Alt+B по вкладкам (docs/BOARD.md): рамка, «Add Fav.», главная, закладки, «Мой день», живая строка и врезка патча 0748."""
import json
import os
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

if __package__:
    from . import board_client
    from .board_home_world import run_pages
    from .test_hunter_market_chat import ROOT, method, run_java, source
else:
    import board_client
    from board_home_world import run_pages
    from test_hunter_market_chat import ROOT, method, run_java, source

sys.path.insert(0, str(ROOT / "launcher"))
from l2hub import worlds  # noqa: E402

H5 = "ct26_highfive"
PATCH = ROOT / f"patches/{H5}/0748-board-tabs.patch"
DAILY = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/world/WorldDaily.java"


class BoardHomeTest(unittest.TestCase):
    def broken(self, check, *cases):
        """Каждая поломка настоящего кода обязана уронить проверку."""
        run_pages(self, check)
        for case in cases:
            with self.subTest(case[1][:60]):
                try:
                    run_pages(self, check, (case,))
                except AssertionError as e:
                    self.assertIn("AssertionError", str(e))
                else:
                    self.fail(f"проверка не заметила: {case}")

    def test_client_draws_every_page(self):
        """Каждая страница вкладок Home, Favorite и Memo и прежние в их рамке — глазами клиента: ни схлопнутых ячеек, ни узких столбцов, и по высоте. BOARD_DUMP=<папка> — сложить туда готовые."""
        with tempfile.TemporaryDirectory() as tmp:
            run_pages(self, GALLERY.replace("DUMP", tmp.replace("\\", "/")))
            pages = sorted(Path(tmp).glob("*.html"))
            if os.environ.get("BOARD_DUMP"):
                out = Path(os.environ["BOARD_DUMP"])
                out.mkdir(parents=True, exist_ok=True)
                for page in pages:
                    shutil.copy(page, out)
            self.assertGreater(len(pages), 45)
            for page in pages:
                with self.subTest(page.stem):
                    html = page.read_text(encoding="utf-8")
                    # Проба нарочно показывает «как было»: столбец без fixwidth.
                    # Без прокрутки видно ровно 495: окно не растёт, что ниже — срезано.
                    self.assertTrue("noscrollbar" not in html or board_client.Page(html).height <= 495, board_client.Page(html).height)
                    self.assertEqual([bad for bad in board_client.check(html) if not (page.stem.endswith("probe") and "fixwidth" in bad)], [])

    def test_frame(self):
        self.broken(FRAME,
                    ("Board", 'tall ? "<html>" : "<html noscrollbar>"', '"<html noscrollbar>"'),
                    ("Board", "(item.bypass().length() > best.bypass().length())", "false"),
                    ("Board", "return karmaShuts && karma ?", "return karma ?"),
                    ("Board", "tall = page.tall(args);", ""))

    def test_bookmarks(self):
        self.broken(BOOKMARKS,
                    ("Board", "!WORDS.containsKey(word) && ", "false && "),
                    ("Board", "(item.tab() == Tab.FAVORITE) || ", ""),
                    ("BoardFavorite", "if (marks.stream().anyMatch(other -> other.page().equals(mark.page())))", "if (false)"),
                    ("BoardFavorite", '|| page.contains("notice")', ""),
                    ("BoardFavorite", "unique(marks).size() >= LIMIT", "false"),
                    ("BoardFavorite", "marks.size() > LIMIT ? LIMIT - 1 : LIMIT", "LIMIT + 9"),
                    ("Board", "if (castle)", "if (false)"))

    def test_home(self):
        self.broken(HOME,
                    ("BoardHome", "if (kit)\n", "if (true)\n"),
                    ("BoardHome", "if (!steps.isEmpty())\n\t\t{\n\t\t\tsteps.add(Step.PROFESSION);", "if (true)\n\t\t{\n\t\t\tsteps.add(Step.PROFESSION);"),
                    ("BoardHome", "&& (max <= (level + 5))", ""),
                    ("BoardHome", "&& PhantomBoardPeople.shown(friend)", ""),
                    ("BoardAway", ".filter(text -> !PhantomBiography.hiddenText(text))", ""),
                    ("BoardAway", "(away != null) && ((away.until() + LAG) >= lastAccess)", "away != null"),
                    ("BoardAway", "new News(false, kept", "new News(true, kept"),
                    ("BoardAway", ".filter(one -> !PhantomBiography.hidden(one))", ""),
                    ("BoardAway", "led ? Math.max(away.until(), entered) : entered", "Long.MAX_VALUE"),
                    ("BoardAway", "Math.max(away.until(), entered)", "entered"),
                    ("BoardAway", "Math.max(away.until(), entered)", "away.until()"),
                    ("BoardAway", "Integer.toUnsignedLong(online)", "online"),
                    ("BoardAway", "new Key(player.getObjectId(), away)", "new Key(player.getObjectId(), true)"),
                    ("BoardHome", "final boolean open = PhantomBoardHerald.open();", "final boolean open = true;"),
                    ("BoardHome", "(event.open() || event.joined())", "true"),
                    ("BoardHome", "player.isGM() || probing()", "player.isGM()"),
                    ("BoardHome", "Math.min(DEEDS, rows.size()))));\n		}\n", "rows.size())));\n		}\n"),
                    ("BoardSoon", "return event.joined() ? 0 : event.open() ? 1 : 2;", "return 0;"))

    def test_day(self):
        self.broken(DAY,
                    ("BoardDay", 'text.equals("$note") ? "" : ', ""),
                    ("BoardDay", ".replaceAll(\"\\\\p{Cntrl}\", \"\")", ""),
                    ("BoardDay", "rows.stream().filter(Row::over).count()", "rows.size()"),
                    ("BoardDay", " || PhantomBoard.busy(player)", ""),
                    ("BoardDay", "travel(BoardTasks.fee(player), en)", "travel(0, en)"))

    def wrong(self, model, code, *cases):
        """То же для куска ядра: модель с кодом проходит, с каждой поломкой — падает."""
        run_java(self, model.replace("//CODE", code))
        for old, new in cases:
            with self.subTest(old[:60]):
                self.assertEqual(code.count(old), 1, old)
                with self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                    run_java(self, model.replace("//CODE", code.replace(old, new)))

    def test_place_of_the_day(self):
        """Из тюрьмы и инстанса на место дня не улететь ни с доски, ни командой, и адена цела; цена одна у надписи и у кассы."""
        text = DAILY.read_text(encoding="utf-8")
        code = ""
        for name in ("private static boolean held(", "static int fee(", "String teleport("):
            at = text.index("\t" + name)
            code += text[at:text.index("\n\t}", at) + 3] + "\n"
        self.wrong(PLACE, code, ("player.isJailed() || ", ""), ("player.isInInstance() || ", ""), ("fee(player);", "0;"))

    def test_absence_ends_at_login(self):
        """«Пока тебя не было»: сделанное при игроке в отлучку не попадает, друзья — раньше чужих."""
        text = source("Welcome")
        fields = "\n".join(line for line in text.splitlines() if "static final" in line and any(name in line for name in (" ENTRY ", " MINOR ", " SKIP ")))
        code = fields + "\n" + method("Welcome", "private static List<Note> notes(Player player, long since, long until") + "\n" + method("Welcome", "private static String unescape(")
        self.wrong(ABSENCE, code, (" || (time > until)", ""), ("friends.stream().anyMatch(text::contains) ? 1", "false ? 1"))

    def test_city_teleport_is_held(self):
        """Городской телепорт доски спрашивает о тюрьме и инстансе раньше, чем берёт плату."""
        text = (ROOT / f"patches/{H5}/0749-board-teleport-held.patch").read_text(encoding="utf-8")
        added = [line[1:].strip() for line in text.splitlines() if line.startswith("+") and not line.startswith("+++")]
        self.assertTrue(added[0].startswith("if (player.isJailed() || (player.getInstanceId() != 0))"))
        self.assertTrue(added[-1].startswith("else if (player.getInventory().getInventoryItemCount("))
        for cid in (H5, "epilogue", "interlude", "classic_tales", "ess_crow"):
            text = (ROOT / f"patches/{cid}/0749-board-teleport-held.patch").read_text(encoding="utf-8")
            self.assertLess(text.index("+			if (player.isJailed() || "), text.index("+			else if (player.getInventory()"), cid)

    def test_line(self):
        self.broken(LINE,
                    ("BoardLine", "if (day > 0)", "if (true)"),
                    ("BoardLine", "Math.floorMod(turn, (long) held.size())", "0"),
                    ("BoardLine", "KEEP = 60000", "KEEP = -1"))

    def test_patch(self):
        """Вкладку отдаёт её же обработчик и только на точную команду; без ключа не меняется ни одна прежняя строка."""
        text = PATCH.read_text(encoding="utf-8")
        added = [line[1:].strip() for line in text.splitlines() if line.startswith("+") and not line.startswith("+++")]
        gates = {re.search(r'"_bbspage (\w+)( add)?"', added[i + 2])[0].strip('"'): set(re.findall(r'command\.equals\("([^"]+)"\)', line)) for i, line in enumerate(added) if line.startswith("if (PhantomBoard.on() && ")}
        self.assertEqual(gates, {"_bbspage home": {"_bbshome", "_bbstop", "_bbstop;home.html"}, "_bbspage favorite": {"_bbsgetfav"}, "_bbspage favorite add": set(), "_bbspage herald": {"_bbslink"},
                                 "_bbspage lands": {"_bbsloc"}, "_bbspage clan": {"_bbsclan"}, "_bbspage day": {"_bbsmemo"}, "_bbspage mail": {"_bbsmail", "_maillist_0_1_0_"}, "_bbspage friends": {"_bbsfriends", "_friendlist_0_"}})
        self.assertEqual([line for line in added if "startsWith" in line], ['if (PhantomBoard.on() && command.startsWith("bbs_add_fav")) // L2Hub: без повторов, и действия вместо страниц не запоминаются'])
        # Убраны две строки, и каждая жива в ветке «ключ выключен».
        removed = [line[1:].strip() for line in text.splitlines() if line.startswith("-") and not line.startswith("---")]
        self.assertEqual(len(removed), 2)
        for line in removed:
            self.assertTrue(any(new.startswith(line.split(" = ")[0] + " = PhantomBoard.on() ? ") and new.endswith(" : " + line.split(" = ", 1)[1]) for new in added), line)

    def test_old_pages_patch(self):
        """Прежние страницы Home: без ключа рисуются прежними строками, новые — только в ветке доски по вкладкам."""
        lines = (ROOT / f"patches/{H5}/0764-board-home-air.patch").read_text(encoding="utf-8").splitlines()
        added = "\n".join(line[1:] for line in lines if line.startswith("+") and not line.startswith("+++"))
        for old in ("PhantomEventBoard.getInstance().page(player, args) + ((args.length > 1", "canOpen(player) ? PhantomEventBoard", ' : sb.append("</table>").toString());', ' ? "" : "<table width=500>")', '"<br><font color=\\"909090\\">" + intro', "return PhantomBoardRows.on() ? PhantomBoardRows.sheet(content) : content;",
                    "else if ((title != null) && (section.length() > 0))", 'tabs ? sb.toString() : sb.append("<font color=\\"909090\\">").append(L2HubBoard.tr("Остальное'):
            self.assertIn(old, added)
        self.assertEqual(sum(line.startswith("-") and not line.startswith("---") for line in lines), 10)

    def test_switch(self):
        """На High Five включено, в ядре нет; выключатель — на странице «Город»; записка игрока другу с миром не уходит."""
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = (one for one in table["switches"] if one["id"] == "boardtabs")
        self.assertEqual((switch["file"], switch["key"], switch["chronicles"]), ("PhantomHunters.ini", "HunterBoardTabs", [H5]))
        town = next(page for page in table["pages"] if page["id"] == "town")
        self.assertTrue(any("boardtabs" in sub.get("ids", []) for sub in town["subs"]))
        self.assertIn("\nHunterBoardTabs = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8"))
        self.assertIn('"HunterBoardTabs": "True"', (ROOT / f"phantoms/{H5}/config.json").read_text(encoding="utf8"))
        self.assertIn("L2HubBoardNote", worlds.PRIVATE_VARIABLES)


GALLERY = r"""
        dump = "DUMP";
        final long now = System.currentTimeMillis();
        final Player novice = new Player(1, "MamaLLIa"), old = new Player(2, "Longestnickname1"), friend = new Player(3, "Kozodoy");
        World.all.put(3, friend); old.level = 78; old.clan = new Clan(); old.friends.add(3); old.stat.points = 20000; old.stat.times = 3; old.lastAccess = now - 172800000; novice.lastAccess = now - 172800000;
        PhantomEventBoard.events = List.of(new PhantomEventBoard.Soon("CtF", "CtF, захват флага", now + 3600000, true, false));
        for (boolean en : new boolean[] { false, true }) {
            PhantomSpeech.english = en; final String t = en ? "_en" : "_ru";
            PhantomWelcome.notes = en ? List.of("Petrushka left the party after a fight with Mavka over a Leather Tunic, long story", "Player Bulava became an Orc Raider", "Bulava (hunter) reached level 20") : List.of("Petrushka ушёл из пати, поругавшись с Mavka из-за Leather Tunic, и не вернулся до утра", "Игрок Bulava стал Orc Raider", "Bulava (пешка) достиг 20-го уровня");
            PhantomBoardHerald.head = "<font color=\"FFD47A\">" + (en ? "No. 1. Berezhlivaya against Plotnik" : "№ 1. Berezhlivaya против Plotnik") + "</font>";
            // Новичок в первый день: всё выключено, ничего не взято.
            PhantomBoardTown.off.addAll(Set.of("TownBuffer", "TownGmShop")); PhantomBoardTown.tp = false; PhantomBoardFolk.stores = 0; PhantomBoardFolk.ready = 0; BoardTasks.rows = List.of(); PhantomMeetings.all.clear(); PhantomRequests.all.clear(); PhantomTraditions.all.clear(); PhantomPact.all.clear(); PhantomArchive.table.clear(); novice.vars.all.clear();
            for (String page : List.of("home", "home buffers", "favorite", "favorite ready", "day", "day tasks", "day meetings")) { put("novice_" + page.replace(' ', '_') + t, novice, page); }
            BoardTasks.locked = en ? "Daily contracts unlock at level 20. You will be notified when they unlock." : "Ежедневные поручения доступны с 20 уровня. Уведомим, когда они откроются."; put("novice_day_locked" + t, novice, "day"); BoardTasks.locked = "";
            put("novice_favorite_said" + t, novice, "favorite take 0");
            // Старожил: всё включено и всего много, имена длинные.
            PhantomBoardTown.off.clear(); PhantomBoardTown.tp = true; PhantomBoardFolk.stores = 134; PhantomBoardFolk.ready = 8; PhantomArchive.table.clear(); old.vars.set("L2HubBoardNote", en ? "buy more shots, raid on Core at 8 pm, and do not forget the coal at Plotnik's store" : "докупить соски, в 20:00 рейд на Core, и не забыть забрать уголь у Plotnik");
            BoardTasks.rows = List.of(new Row(en ? "Hunt" : "Охота", 60, 60, true, true), new Row(en ? "Place of the day: Forest of the Dead, north" : "Место дня: Forest of the Dead · северо-восток", 5, 40, false, false), new Row(en ? "With a hunter" : "Вместе с пешкой", 20, 20, true, false), new Row(en ? "Champion" : "Чемпион", 0, 1, false, false), new Row(en ? "Coal" : "Уголь", 120, 300, false, false));
            for (int i = 1; i < 5; i++) { PhantomMeetings.all.put("Longestnickname" + i, new Meeting(en ? "at the gatekeeper in Giran" : "у гейткипера в Гиране")); PhantomPact.all.put("Longestnickname" + i, i == 1 ? "pause" : i == 2 ? "slow" : "gap"); PhantomTraditions.all.add(new Tradition(i, Kind.TOURNAMENT, "Longestnickname" + i, en ? "the Coliseum" : "Колизей", now)); }
            PhantomRequests.all.put(1870, 100L);
            for (int i = 0; i < 12; i++) { PhantomArchive.table.add(new Object[] { i, i % 2 == 0 ? (en ? "Raid bosses: from level 40, p. 2" : "Рейд-боссы: с 40 уровня, стр. 2") : (en ? "Hunters: my level" : "Пешки: мой уровень"), "_bbshubraids 40 " + i }); }
            for (String page : List.of("home", "home buffers", "home buffers call Zelenka1", "favorite", "favorite ready", "day", "day tasks", "day meetings", "day meetings go 1", "day save x")) { put("old_" + page.replace(' ', '_') + t, old, page); }
            old.vars.set("L2HubBoardNote", ""); BoardTasks.contracts = false; BoardTasks.travels = true; BoardTasks.fee = 12000; put("old_day_simple" + t, old, "day"); BoardTasks.contracts = true; BoardTasks.travels = false; BoardTasks.fee = 0;
            PhantomHuntersConfig.HUNTERS_SELF_TEST = "BOARDPROBE";
            put("home" + t + "_probe", old, "home probe");
            ClanTable.clans.put(1, old.clan);
            put("home" + t + "_probe_art", old, "home probe art");
            ClanTable.clans.clear();
            PhantomHuntersConfig.HUNTERS_SELF_TEST = "";
            legacy(t, old, en);
        }
"""

FRAME = r"""
        // Своя страница помещается целиком, прежняя длинная — с прокруткой и без жёсткой высоты.
        final String home = shown("_bbspage home");
        yes(home.startsWith("<html noscrollbar>") && home.contains("height=455"), "главная без прокрутки");
        final String old = PhantomBoard.wrap(Player.me, "_bbshubraids 40 1", "Рейд-боссы", "x".repeat(9000));
        yes(old.startsWith("<html>") && !old.contains("height=455") && old.contains("День мира"), "длинная страница листается");
        whole("wrap", old);
        Player.me.gm = true;
        yes(shown("_bbspage home probe").startsWith("<html>") && CommunityBoardHandler.sent.contains("hs15"), "проба с прокруткой");
        yes(CommunityBoardHandler.sent.contains("_bbspage home probe art"), "переход к рисункам");
        ClanTable.clans.put(1, new Clan());
        final String art = shown("_bbspage home probe art");
        yes(art.startsWith("<html>") && art.contains("_bbspage home probe") && art.contains("Crest.crest_") && !art.contains("hs15"), "герб и возврат");
        ClanTable.clans.clear();
        Player.me.gm = false;
        yes(!shown("_bbspage home probe art").contains("9. Рисунки"), "проба картинок не для игрока");
        yes(!shown("_bbspage home probe").contains("hs15"), "проба не для игрока");
        // Пункт меню: самое длинное начало; прежние страницы без своего пункта лежат под соседним.
        is("_bbspage herald archive", PhantomBoard.active("_bbspage herald archive 2").bypass(), "архив");
        is("_bbspage herald", PhantomBoard.active("_bbshubpaper 20261224 1 0").bypass(), "газета");
        is("_bbstop;dropsearch/main.html", PhantomBoard.active("_bbs_search_drop 57 1 $order $level").bypass(), "дроп");
        is(PhantomBoard.Tab.CLAN, PhantomBoard.active("_bbshubwars all 1").tab(), "войны");
        yes(!PhantomBoard.items(PhantomBoard.Tab.HOME).stream().anyMatch(item -> item.bypass().equals("_bbshubbuff")), "выключенного нет в меню");
        // Страница-файл: меню и подвал свои, остальное прежнее.
        final String file = PhantomBoard.dress(Player.me, "_bbstop;dropsearch/main.html", "<html><body><table><tr><td>%navigation%</td><td>$1<font color=696969>L2HUB · ДОСКА СООБЩЕСТВА</font></td></tr></table></body></html>");
        whole("dress", file);
        yes(file.contains("_bbshubspots") == false && file.contains("Рейд-боссы") && file.contains("День мира") && file.contains("$1") && !file.contains("ДОСКА"), "меню и строка в файле");
        PhantomHuntersConfig.HUNTER_BOARD_TABS = false;
        is(null, PhantomBoard.wrap(Player.me, "_bbshubraids", "x", "y"), "без ключа рамка прежняя");
        PhantomHuntersConfig.HUNTER_BOARD_TABS = true;
        // Карма, мирная зона, упавшая страница.
        is(PhantomBoard.Gate.KARMA, PhantomBoard.gate(true, true, true, false), "карма важнее зоны");
        is(PhantomBoard.Gate.OPEN, PhantomBoard.gate(false, true, false, false), "карма разрешена");
        is(PhantomBoard.Gate.PEACE, PhantomBoard.gate(true, false, true, false), "вне города");
        is(PhantomBoard.Gate.OPEN, PhantomBoard.gate(true, false, true, true), "в городе");
        Player.me.karma = 5; CommunityBoardHandler.sent = null;
        PhantomBoard.open(Player.me, "_bbspage lands");
        is("_bbshubkarma", CommunityBoardHandler.asked, "с кармой — её снятие"); is(null, CommunityBoardHandler.sent, "и только оно");
        Player.me.karma = 0;
        PhantomBoard.open(Player.me, "_bbspage lands fall");
        yes(CommunityBoardHandler.sent.contains("Страница не открылась") && CommunityBoardHandler.sent.contains("Рейд-боссы"), "упала страница, меню живо");
"""

BOOKMARKS = r"""
        final String[][] pages = {
            { "_bbspage home", "_bbspage home" }, { "_bbspage herald archive 2", "_bbspage herald archive 2" }, { "_bbshubraids 40 1", "_bbshubraids 40 1" }, { "_bbshubpaper 20261224 1", "_bbshubpaper 20261224 1" },
            { "_bbshubspots  20 1", "_bbshubspots 20 1" }, { "_bbshubevents weekly", "_bbshubevents weekly" }, { "_bbspage home buffers", "_bbspage home buffers" },
            { "_bbshubspots land NeutralZone 0", "_bbshubspots land NeutralZone 0" },
            { "_bbshubspots land Giran 2", "_bbshubspots land Giran 2" },
            { "_bbshubspots levels", "_bbshubspots levels" }, { "_bbshubspots towns", "_bbshubspots towns" },
            { "_bbshubspots land ghost 2", "_bbshubspots" }, { "_bbshubspots land Giran go", "_bbshubspots" },
            { "_bbshubspots go 10 20 2 Giran", "_bbshubspots" },
            { "_bbshubspots gate Gludio 0 30134_NORMAL_8", "_bbshubspots" },
            { "_bbshubspots land Gludin 0", "_bbshubspots land Gludin 0" },
            { "_bbshubspots farm", "_bbshubspots farm" },
            // Действия: закладка ведёт на страницу, а не летит и не покупает.
            { "_bbshubspots go 5 20 1", "_bbshubspots" }, { "_bbshubshop ms 5 3", "_bbshubshop" }, { "_bbshubshop sell", "_bbshubshop" }, { "_bbshubevents join TvT", "_bbshubevents" }, { "_bbshubevents hunt join", "_bbshubevents" },
            { "_bbshubbuff set auto", "_bbshubbuff" }, { "_bbshubbounty add 5 1000", "_bbshubbounty" }, { "_bbshubkits take ng heavy", "_bbshubkits" }, { "_bbspage day save докупить соски", "_bbspage day" }, { "_bbspage day meetings cancel Kozodoy", "_bbspage day meetings" },
            { "_bbspage lands fly 268506102 10000 0", "_bbspage lands" }, { "_bbspage friends call 5", "_bbspage friends" }, { "_bbspage clan ask 5", "_bbspage clan" }, { "_bbspage mail wanted take 5", "_bbspage mail wanted" }, { "_bbs_npc_trace 20001", "_bbstop;dropsearch/main.html" }, { "_bbs_search_item Sword", "_bbstop;dropsearch/main.html" }, { "_bbshubfind shop " + "x".repeat(200), "_bbshubfind" } };
        for (String[] one : pages) { is(one[1], PhantomBoard.bookmark(one[0]), one[0]); yes(PhantomBoard.name(one[1]).length() <= 50 && !PhantomBoard.name(one[1]).contains("&"), one[0]); }
        yes(PhantomBoard.name("_bbspage lands castle 2").contains("Гиран") && !PhantomBoard.name("_bbspage lands castle 2").contains("стр."), "замок по имени: " + PhantomBoard.name("_bbspage lands castle 2"));
        is(null, PhantomBoard.bookmark("_bbspage favorite ready"), "закладки сами себя не помнят");
        is(null, PhantomBoard.bookmark("_bbshubkarma pay all"), "снятие кармы — не страница");
        is("Нейтральная Зона", PhantomBoard.name("_bbshubspots land NeutralZone 0"), "первая страница земли");
        is("Земли Гирана, стр. 3", PhantomBoard.name("_bbshubspots land Giran 2"), "не перепутать номер страницы с уровнем");
        is("Рейд-боссы: с 40 уровня, стр. 2", PhantomBoard.name("_bbshubraids 40 1"), "имя с уровнем");
        is("Вестник Адена: 24.12.2026", PhantomBoard.name("_bbshubpaper 20261224 1"), "имя номера");
        is("Архив: стр. 3", PhantomBoard.name("_bbspage herald archive 2"), "имя страницы");
        // «Add Fav.»: берётся последняя открытая, второй раз не плодится, убирается вместе с прежними двойниками.
        shown("_bbspage herald records");
        final String added = shown("_bbspage favorite add");
        yes(added.contains("Добавлено: Рекорды") && added.contains("bypass _bbspage herald records"), "добавлена");
        yes(shown("_bbspage favorite add").contains("Сначала открой страницу"), "второй щелчок подряд");
        shown("_bbspage herald records");
        yes(shown("_bbspage favorite add").contains("Уже в закладках"), "повтор"); is(1, PhantomArchive.table.size(), "одна строка");
        PhantomArchive.table.add(new Object[] { 50, "Records", "_bbspage herald records" });
        is(2, shown("_bbspage favorite").split("_bbspage herald records", -1).length, "двойник не показан");
        final var kept = new ArrayList<>(PhantomArchive.table); PhantomArchive.table.clear(); for (int k = 1; k <= 14; k++) { PhantomArchive.update("INSERT", 0, "Страница " + k, "_bbshubhunters all " + k); }
        yes(shown("_bbspage favorite").contains("favorite page 1") && (shown("_bbspage favorite").split("favorite drop", -1).length == 12) && (shown("_bbspage favorite page 1").split("favorite drop", -1).length == 4), "четырнадцать прежних закладок — на двух страницах"); PhantomArchive.table.clear(); PhantomArchive.table.addAll(kept);
        shown("_bbspage favorite drop 50"); is(0, PhantomArchive.table.size(), "убраны оба");
        is(null, PhantomBoardFavorite.entry("Clan Notice Enable&_bbsclan_clannotice_enable"), "действие штатной страницы");
        is("_bbsclan_clanhome;5", PhantomBoardFavorite.entry("Clan Home&_bbsclan_clanhome;5").page(), "штатная страница"); is(null, PhantomBoardFavorite.entry(null), "ничего");
        // Готовые: пустая вкладка сразу их предлагает; взятая из списка уходит; номер вне списка ничего не добавляет.
        yes(shown("_bbspage favorite").contains("Закладок пока нет") && CommunityBoardHandler.sent.contains("_bbspage favorite take 0"), "пусто — готовые");
        yes(!PhantomBoardFavorite.ready(14, false, true).get(0).startsWith("_bbshubspots") && PhantomBoardFavorite.ready(45, true, false).contains("_bbshubspots 40") && PhantomBoardFavorite.ready(45, true, false).contains("_bbshubraids 40") && PhantomBoardFavorite.ready(3, true, false).contains("_bbshubspots 1"), "под уровень");
        for (String ready : PhantomBoardFavorite.ready(85, true, true)) { is(ready, PhantomBoard.bookmark(ready), "готовая — страница"); }
        yes(!shown("_bbspage favorite take 0").contains("favorite take 0\""), "взятая ушла"); shown("_bbspage favorite take 77"); is(1, PhantomArchive.table.size(), "номер вне списка");
        for (int i = 0; i < 30; i++) { CommunityBoardHandler.last = "Пешки&_bbshubhunters near " + i; PhantomBoard.open(Player.me, "_bbspage favorite add"); }
        is(12, PhantomArchive.table.size(), "предел"); shown("_bbspage favorite");
        PhantomArchive.down = true; yes(shown("_bbspage favorite").contains("База не ответила"), "нет базы");
"""

HOME = r"""
        // Первый день: баффер, шоп и телепорт выключены — ни цены, ни их кнопок; новичку — шаги.
        final Player me = Player.me;
        String html = shown("_bbspage home");
        yes(html.contains("Mama&lt;LLIa&gt;") && html.contains("День мира 1") && html.contains("Опыт 62 %") && html.contains("Виталити 45 %: опыт x2"), "герой");
        yes(html.contains("Найти бафера") && html.contains("придут: 3") && html.contains("Куда качаться") && html.contains("мобы 11–16") && !html.contains("_bbshubspots") && html.contains("лавок пока нет") && !html.contains("_bbshubshop") && !html.contains("_bbshubbuff "), "плитки первого дня");
        yes(html.contains("С чего начать") && html.contains("1. Возьми стартовый набор") && html.contains("2. Иди на спот") && html.contains("3. Найди, с кем") && !html.contains("первая профессия") && !html.contains("Твой день"), "шаги");
        yes(html.contains("Первый номер «Вестника» пишется") && !html.contains("Записка") && !html.contains("Пока тебя не было") && !html.contains("запись"), "нет данных — нет строки");
        // Первый вход: отлучки не было, поэтому и заголовок другой.
        PhantomWelcome.notes = List.of("Berezhlivaya и Plotnik поссорились"); final Player fresh = new Player(9, "Fresh"); PhantomBoard.open(fresh, "_bbspage home");
        yes(CommunityBoardHandler.sent.contains("Чем живёт мир") && CommunityBoardHandler.sent.contains("Berezhlivaya") && !CommunityBoardHandler.sent.contains("Пока тебя не было"), "новости суток"); PhantomWelcome.notes = List.of();
        // Сделанное исчезает, веха одна новичком не держит.
        is(List.of(), PhantomBoardHome.steps(14, false, true, false), "всё сделано"); is(List.of(), PhantomBoardHome.steps(20, true, false, true), "не новичок");
        is(List.of(PhantomBoardHome.Step.SPOT, PhantomBoardHome.Step.PROFESSION), PhantomBoardHome.steps(5, false, false, false), "остался спот");
        me.vars.set("L2HubKitBox_ng", true); me.x = 9000; yes(!shown("_bbspage home").contains("Возьми стартовый набор") && !CommunityBoardHandler.sent.contains("Иди на спот") && CommunityBoardHandler.sent.contains("первая профессия"), "набор взят, на споте");
        // Через месяц: всё включено, есть друзья, встреча, собранное, ивент.
        PhantomBoardTown.off.clear(); PhantomBoardTown.tp = true; me.level = 52; me.clan = new Clan(); PhantomBoardFolk.stores = 134;
        final Player friend = new Player(2, "Kozodoy"), quiet = new Player(3, "Nikto"); World.all.put(2, friend); World.all.put(3, quiet); me.friends.addAll(List.of(2, 3, 4)); PhantomManager.secret.add("Nikto");
        PhantomMeetings.all.put("Kozodoy", new Meeting("у Гирана")); PhantomRequests.all.put(1870, 100L); BoardTasks.rows = List.of(new Row("Охота", 60, 60, true, false), new Row("Место дня", 5, 40, false, false));
        final long now = System.currentTimeMillis();
        PhantomEventBoard.events = List.of(new PhantomEventBoard.Soon("CtF", "CtF, захват флага", now + 3600000, true, false)); X10World.next = new X10World.Upcoming("farm", "Массовая охота", now + 60000, false, false);
        me.vars.set("L2HubBoardNote", "докупить <соски>, $500"); PhantomBoardHerald.head = "Гиран сменил хозяина";
        me.lastAccess = now - 172800000; PhantomWelcome.notes = List.of("Kozodoy взял 50-й уровень", "Nikto убил всех", "Гиран взяла Smashora", "ещё", "и ещё", "лишнее");
        html = shown("_bbspage home");
        yes(html.contains("_bbshubbuff set auto") && html.contains("бесплатно") && html.contains("Kozodoy в игре") && html.contains("_bbshubshop") && html.contains("клан Smashora"), "плитки зрелого мира");
        // Телепорт доски бывает не за адену: на главной та же валюта, что и на «Землях».
        CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE = 1500; PhantomBoardLands.currency = "Festival Adena"; yes(shown("_bbspage home").contains("1 500 Festival Adena"), "валюта телепорта"); CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE = 0; PhantomBoardLands.currency = "аден";
        yes(html.contains("Твой день") && html.contains("сегодня в 20:00") && html.contains("Coal x100") && !html.contains("докупить") && html.contains("Гиран сменил хозяина"), "твой день: три самых срочных");
        yes(html.contains("CtF, захват флага: ") && html.contains("запись открыта") && html.contains("bypass _bbshubevents join CtF") && !html.contains("Массовая охота\""), "запись открыта — она и ближайшая");
        yes(html.contains("Пока тебя не было") && html.contains("Kozodoy взял") && html.contains("Гиран взяла") && !html.contains("лишнее"), "летопись"); yes(!html.contains("Nikto"), "скрытый персонаж не показан");
        // Срочного нет — видны поручения и записка; закрытая запись на главной места не занимает.
        PhantomRequests.all.clear(); PhantomMeetings.all.clear(); final var open0 = PhantomEventBoard.events; PhantomEventBoard.events = List.of(new PhantomEventBoard.Soon("CtF", "CtF, захват флага", now + 3600000, false, false));
        html = shown("_bbspage home"); yes(html.contains("Поручения дня: 1 из 2") && html.contains("докупить &lt;соски&gt;, 500") && !html.contains("запись открыта"), "остальные дела"); PhantomEventBoard.events = open0;
        PhantomMeetings.all.put("Kozodoy", new Meeting("у Гирана"));
        is(me.lastAccess, PhantomWelcome.since, "с прошлого выхода"); yes(PhantomWelcome.friends.contains("Kozodoy"), "друзья важнее");
        // Герой под ИИ: только за эту отлучку.
        final Away stay = new Away(now - 9000000, now - 1000, 12, 14, List.of("Plotnik"));
        yes(PhantomBoardAway.led(stay, now - 30000) && !PhantomBoardAway.led(stay, now + 3600000) && !PhantomBoardAway.led(null, 0), "отчёт этой отлучки");
        PhantomAlts.last = stay; yes(shown("_bbspage home").contains("в мире без тебя, вёл ИИ: теперь 14-й уровень. Вместе с Plotnik"), "свой герой"); is(stay.since(), PhantomWelcome.since, "и летопись с того часа");
        is("А: в мире без тебя, вёл ИИ.", PhantomBoardAway.hero("А", 14, 14, List.of(), false), "не вырос — не врём");
        // Отлучка кончается входом: сделанное при игроке в неё не попадает. Под ИИ — когда хозяин вернулся.
        is(1000L, PhantomBoardAway.entered(6000, 5000), "вход"); yes(PhantomBoardAway.entered(1L << 40, -5) < (1L << 40) - 4000000000L, "месяц без выхода");
        final Player back = new Player(20, "Back"); back.lastAccess = now - 7200000; PhantomAlts.last = null; PhantomWelcome.notes = List.of("Back взял уровень"); PhantomBoard.open(back, "_bbspage home");
        yes(Math.abs(PhantomWelcome.until - (System.currentTimeMillis() - 5000)) < 2000, "до входа");
        final Player held = new Player(21, "Held"); held.online = 90000000; held.lastAccess = now - 90000000; PhantomAlts.last = new Away(now - 9000000, now - 600000, 12, 12, List.of()); PhantomBoard.open(held, "_bbspage home"); is(now - 600000, PhantomWelcome.until, "до возвращения хозяина");
        final Player late = new Player(22, "Late"); late.lastAccess = now - 600000; PhantomBoard.open(late, "_bbspage home"); yes(PhantomWelcome.until > now - 60000, "ИИ отпустил раньше — до входа");
        // Скрытого спутника не называем; остальных — да.
        PhantomAlts.last = new Away(now - 9000000, now, 12, 12, List.of("Nikto", "Plotnik")); final String met = shown("_bbspage home"); yes(met.contains("Вместе с Plotnik") && !met.contains("Nikto"), "скрытый спутник");
        yes(!PhantomBoardAway.hero("А", 1, 1, List.of("Nikto"), false).contains("Вместе"), "был только он");
        // Тихая отлучка: две выборки, а файл читается один раз на каждую, сколько ни щёлкай.
        final Player calm = new Player(23, "Calm"); calm.lastAccess = now - 7200000; PhantomAlts.last = null; PhantomWelcome.notes = List.of(); PhantomWelcome.read = 0;
        for (int i = 0; i < 5; i++) { PhantomBoard.open(calm, "_bbspage home"); } is(2, PhantomWelcome.read, "чтений летописи");
        // Газета выключена — ни карточки, ни обещаний.
        PhantomBoardHerald.on = false; yes(!shown("_bbspage home").contains("_bbspage herald"), "нет газеты"); PhantomBoardHerald.on = true;
        // Проба клиента: GM и все, пока она включена; тогда же и кнопка на главной.
        yes(!shown("_bbspage home").contains("home probe") && !shown("_bbspage home probe").contains("Проба клиента"), "проба закрыта"); PhantomHuntersConfig.HUNTERS_SELF_TEST = "boardprobe"; yes(shown("_bbspage home").contains("home probe") && shown("_bbspage home probe").contains("1. Цветная ссылка"), "проба открыта всем"); PhantomHuntersConfig.HUNTERS_SELF_TEST = "";
        // Спот по силам.
        yes(PhantomBoardHome.fits(12, 18, 14, 14) && !PhantomBoardHome.fits(12, 30, 14, 14) && !PhantomBoardHome.fits(1, 5, 3, 14) && !PhantomBoardHome.fits(20, 22, 21, 14), "спот по уровню");
        is(100, PhantomBoardHome.percent(5, 5, 5), "потолок"); is(99, PhantomBoardHome.percent(999, 0, 1000), "почти уровень"); is(0, PhantomBoardHome.percent(-5, 0, 10), "ниже нуля");
        is("Виталити полная: опыт x3", PhantomBoardHome.vitality(100, 3, false), "полная"); is("Виталити 20 %: опыт x1.5", PhantomBoardHome.vitality(20, 1.5, false), "дробный множитель"); yes(!PhantomBoardHome.vitality(1, 1, false).contains("x1"), "без бонуса");
        // Ивенты: записан, открыт, ближний; прошедший старт не показываем.
        final var joined = new PhantomBoardSoon.Event("a", 900, true, true, "", ""); final var open = new PhantomBoardSoon.Event("b", 0, true, false, "", ""); final var near = new PhantomBoardSoon.Event("c", 200, false, false, "", ""); final var past = new PhantomBoardSoon.Event("d", 50, false, false, "", "");
        is(joined, PhantomBoardSoon.pick(List.of(past, near, open, joined), 100), "записан"); is(open, PhantomBoardSoon.pick(List.of(past, near, open), 100), "открыт"); is(near, PhantomBoardSoon.pick(List.of(past, near), 100), "ближний"); is(null, PhantomBoardSoon.pick(List.of(past), 100), "прошёл");
        final ZonedDateTime clock = ZonedDateTime.of(2026, 12, 24, 22, 30, 0, 0, ZoneId.of("UTC"));
        is("в 23:00", PhantomBoardSoon.when(clock.plusMinutes(30).toInstant().toEpochMilli(), clock, false), "сегодня"); is("завтра в 00:30", PhantomBoardSoon.when(clock.plusHours(2).toInstant().toEpochMilli(), clock, false), "завтра"); is("27.12 at 22:30", PhantomBoardSoon.when(clock.plusDays(3).toInstant().toEpochMilli(), clock, true), "дальше");
        // Найти бафера: позвать нельзя из боя, список и пустой случай.
        PhantomBoardFolk.ready = 30; yes(shown("_bbspage home buffers call Zelenka1").contains("Спросили: Zelenka1"), "позвал");
        me.combat = true; yes(!shown("_bbspage home buffers call Zelenka1").contains("Спросили"), "из боя не зовут"); shown("_bbspage home"); me.combat = false;
        PhantomBoardFolk.ready = 0; yes(shown("_bbspage home buffers").contains("Сейчас прийти некому") && CommunityBoardHandler.sent.contains("ищу бафера"), "пусто — подсказка");
        PhantomSpeech.english = true; PhantomWelcome.notes = List.of("Kozodoy is 50"); PhantomBoardHerald.head = null; PhantomEventBoard.events = List.of(new PhantomEventBoard.Soon("CtF", "CtF", now + 60000, true, true)); final Player tourist = new Player(8, "Tourist");
        for (int level : new int[] { 14, 52 }) { tourist.level = level; for (String page : new String[] { "home", "home buffers", "favorite", "day tasks" }) { PhantomBoard.open(tourist, "_bbspage " + page); final Matcher left = Pattern.compile("[^<>]*[А-Яа-яё][^<>]*").matcher(CommunityBoardHandler.sent.replace("сегодня в 20:00", "").replace("Охота", "").replace("Место дня", "")); yes(!left.find(), page + " по-английски"); } }
"""

DAY = r"""
        final Player me = Player.me;
        String html = shown("_bbspage day");
        yes(html.contains("Например: докупить соски") && html.contains("_bbspage day save $note") && !html.contains("day clear") && html.contains("Взять поручения") && html.contains("давай завтра в восемь"), "пустой день говорит, что делать");
        yes(shown("_bbspage day save $note").contains("Сначала напиши"), "пустое поле"); is("", PhantomBoardDay.note(me), "не записано");
        yes(shown("_bbspage day save докупить соски, в 20:00 рейд").contains("Записал") && CommunityBoardHandler.sent.contains("day clear"), "записал"); is("докупить соски, в 20:00 рейд", PhantomBoardDay.note(me), "целиком");
        is("аб", PhantomBoardDay.note(new String[] { "а\u0008\nб" }), "служебные знаки"); is(100, PhantomBoardDay.note(new String[] { "я".repeat(300) }).length(), "предел");
        shown("_bbspage day save <a> \"x\" $1"); yes(CommunityBoardHandler.sent.contains("&lt;a&gt; 'x' 1"), "чужая разметка не проходит");
        shown("_bbspage day clear"); is("", PhantomBoardDay.note(me), "стёр");
        is("_bbspage day", CommunityBoardHandler.last.split("&")[1], "в закладках — страница, а не запись");
        BoardTasks.rows = List.of(new Row("Охота", 12, 30, false, false), new Row("Вместе", 2, 2, true, false), new Row("Место дня", 9, 9, true, true));
        html = shown("_bbspage day tasks");
        yes(html.contains("Поручения дня: 2 из 3") && html.contains("12 / 30") && html.contains("готово") && html.contains("получено") && html.contains("Забрать награду") && html.contains("_bbshubevents weekly"), "поручения с полосами");
        is("0 из 0", PhantomBoardDay.done(List.of(), false), "пусто");
        BoardTasks.locked = "Поручения с 20-го уровня."; yes(shown("_bbspage day tasks").contains("с 20-го уровня"), "ещё рано"); BoardTasks.locked = "";
        BoardTasks.on = false; yes(shown("_bbspage day tasks").contains("выключены") && !shown("_bbspage day").contains("Поручения дня"), "выключены"); BoardTasks.on = true;
        // Встречи, жители, уговоры.
        PhantomMeetings.all.put("Kozodoy", new Meeting("у Гирана")); PhantomTraditions.all.add(new Tradition(5, Kind.TOURNAMENT, "Vulkan", "Гиран", System.currentTimeMillis())); PhantomPact.all.put("Romantik", "gap");
        html = shown("_bbspage day meetings");
        yes(html.contains("Kozodoy") && html.contains("cancel Kozodoy") && html.contains("day meetings go 5") && html.contains("далеко вперёд без тебя") && html.contains("free Romantik"), "встречи и уговоры");
        yes(shown("_bbspage day meetings go 5").contains("Тебя ждут") && CommunityBoardHandler.sent.contains("day meetings no 5"), "приду"); yes(shown("_bbspage day meetings go 9").contains("уже нет"), "чужой номер");
        yes(shown("_bbspage day meetings cancel Kozodoy").contains("отменена") && shown("_bbspage day meetings cancel Kozodoy").contains("уже нет"), "отмена"); shown("_bbspage day meetings free Romantik"); is(0, PhantomPact.all.size(), "отпустил");
        // На место дня: из боя нельзя, улетел — доска закрыта.
        BoardTasks.contracts = false; BoardTasks.travels = true; yes(shown("_bbspage day tasks").contains("value=\"На место дня\"") && CommunityBoardHandler.sent.contains("day tasks travel"), "кнопка");
        BoardTasks.fee = 12000; yes(shown("_bbspage day").contains("На место дня, 12 000 аден"), "цена на кнопке"); is("To the place of the day, 500 adena", PhantomBoardDay.travel(500, true), "цена по-английски");
        me.combat = true; shown("_bbspage day tasks travel"); is(0, me.packets.size(), "в бою не летит"); me.combat = false;
        CommunityBoardHandler.sent = null; PhantomBoard.open(me, "_bbspage day tasks travel"); is(null, CommunityBoardHandler.sent, "страницы нет"); is(1, me.packets.size(), "доска закрыта");
"""

PLACE = r"""
class Check {
    static String tr(String s) { return s; }
    //CODE
    static class Task { boolean rewarded; } static class Day { List<Task> tasks = new ArrayList<>(List.of(new Task())); } static Day day = new Day(); Day day(Player p) { return day; } static HuntSpot spot(Task t) { return new HuntSpot(); }
    static final Logger LOGGER = Logger.getLogger("x");
    public static void main(String[] args) {
        LOGGER.setLevel(Level.OFF); final Check daily = new Check(); final Player p = new Player();
        p.level = 40; assert (fee(p) == 0) && (daily.teleport(p) == null) && (p.flights == 1) && (p.adena == 5000);
        p.level = 41; assert (fee(p) == 1000) && (daily.teleport(p) == null) && (p.adena == 4000) : "цена надписи — цена кассы";
        p.jailed = true; assert (daily.teleport(p) != null) && (p.flights == 2) && (p.adena == 4000) : "из тюрьмы"; p.jailed = false;
        p.instance = true; assert (daily.teleport(p) != null) && (p.flights == 2) && (p.adena == 4000) : "из инстанса"; p.instance = false;
        p.adena = 10; assert (daily.teleport(p) != null) && (p.flights == 2) : "без денег";
    }
}
class PlayerConfig { static int MAX_FREE_TELEPORT_LEVEL = 40; } class L2HubWorldConfig { static int WORLD_DAILY_TELEPORT_FEE = 1000; } enum ItemProcessType { FEE } enum ZoneId { SIEGE }
class Location { int x, y, z; Location(int x, int y, int z) { } int getX() { return x; } int getY() { return y; } int getZ() { return z; } } class HuntSpot { Location entry = new Location(0, 0, 0); }
class PhantomCompat { static boolean olympiadRegistered(Player p) { return false; } static boolean holdsFlag(Player p) { return false; } static boolean reduceAdena(Player p, ItemProcessType t, long fee, Object by, boolean say) { if (p.adena < fee) return false; p.adena -= fee; return true; } }
class Player { int level, flights; long adena = 5000; boolean jailed, instance; int getLevel() { return level; } String getName() { return "A"; } void teleToLocation(Location l, boolean r) { flights++; } boolean isJailed() { return jailed; } boolean isInInstance() { return instance; } boolean isAlikeDead() { return false; } boolean isInDuel() { return false; } boolean isInOlympiadMode() { return false; }
    boolean isOnEvent() { return false; } boolean isRegisteredOnEvent() { return false; } boolean isInStoreMode() { return false; } boolean isFishing() { return false; } boolean isInSiege() { return false; } boolean isInsideZone(ZoneId z) { return false; } boolean isCursedWeaponEquipped() { return false; } }
"""

ABSENCE = r"""
class PhantomBiography { static boolean hiddenText(String text) { return false; } }
class Check {
    static java.nio.file.Path CHRONICLE;
    record Note(long time, String kind, String text, int rank) { }
    //CODE
    public static void main(String[] args) throws Exception {
        CHRONICLE = java.nio.file.Files.createTempFile("chronicle", ".json");
        try {
            java.nio.file.Files.writeString(CHRONICLE, "{\"time\":50,\"kind\":\"pvp\",\"text\":\"раньше\"}\n{\"time\":150,\"kind\":\"pvp\",\"text\":\"чужое\"}\n{\"time\":120,\"kind\":\"pvp\",\"text\":\"Kozodoy победил\"}\n{\"time\":250,\"kind\":\"pvp\",\"text\":\"Hero уже в игре\"}\n");
            final List<String> lines = notes(new Player(), 100, 200, List.of("Kozodoy"), 9).stream().map(Note::text).toList();
            assert lines.equals(List.of("Kozodoy победил", "чужое")) : lines;
        } finally { java.nio.file.Files.delete(CHRONICLE); }
    }
}
class Files { static boolean isRegularFile(java.nio.file.Path p) { return true; } static List<String> readAllLines(java.nio.file.Path p, Object cs) throws java.io.IOException { return java.nio.file.Files.readAllLines(p); } } class StandardCharsets { static Object UTF_8; }
class Player { Clan getClan() { return null; } String getName() { return "Hero"; } } class Clan { String getName() { return ""; } }
class PhantomStories { static boolean enabled() { return true; } static boolean loud(String kind) { return false; } }
"""

LINE = r"""
        final var free = new PhantomBoardLine.Hold("Гиран", ""); final var one = new PhantomBoardLine.Hold("Гиран", "Smashora"); final var two = new PhantomBoardLine.Hold("Аден", "NoMercy");
        final Function<String, String> plain = html -> html.replaceAll("<[^>]+>", "");
        is("День мира 1 · замки свободны · «CtF» в 23:00", plain.apply(PhantomBoardLine.line(1, List.of(free, free), 0, "CtF", "в 23:00", false)), "первый день");
        is("Гиран держит Smashora", plain.apply(PhantomBoardLine.line(0, List.of(free, one, two), 4, "", "", false)), "по очереди"); is("Аден держит NoMercy", plain.apply(PhantomBoardLine.line(0, List.of(free, one, two), 5, "", "", false)), "следующий");
        is("L2HUB", plain.apply(PhantomBoardLine.line(0, List.of(), 0, "", "", false)), "нет данных"); is("World day 3 · castles are free", plain.apply(PhantomBoardLine.line(3, List.of(free), 0, "", "", true)), "по-английски");
        whole("line", PhantomBoardLine.line(1, List.of(one), 0, "CtF", "в 23:00", false)); is("Шутгарт", PhantomBoardLine.castle("Schuttgart", false), "имя замка");
        // Собирается раз в минуту на всех: мир изменился — строка та же; сменился язык — новая.
        final String was = PhantomBoardLine.text(Player.me); PhantomWorldTime.day = 9; is(was, PhantomBoardLine.text(Player.me), "строка из запаса");
        PhantomSpeech.english = true; yes(PhantomBoardLine.text(Player.me).contains("World day"), "другой язык");
"""


if __name__ == "__main__":
    unittest.main()
