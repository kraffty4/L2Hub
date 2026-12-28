# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Вестник» на вкладке доски Alt+B (docs/BOARD.md, «Газета»): заметки, передовица, номер, разворот, объявления и рисунки. Настоящий код модуля на базе в памяти."""
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import json
import os
from pathlib import Path
import re
import struct
import tempfile
import unittest
from unittest.mock import patch

try:
    from . import board_client
    from .history_world import ROOT, real, run_world
except ImportError:
    import board_client
    from history_world import ROOT, real, run_world

H5 = "ct26_highfive"
OWN = ("HeraldPaper", "BoardHerald", "Board", "BoardClient")
ART = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubBoardArt"


def pages():
    """Остальные вкладки и мелочи каркаса: сама рамка с меню — настоящая."""
    head = "package org.l2jmobius.gameserver.managers.phantom;\nimport org.l2jmobius.gameserver.entity.actor.Player;\n"
    out = [f'//// org/l2jmobius/gameserver/managers/phantom/PhantomTeleportLands.java\n{real("TeleportLands")}\n']
    for tab in ("Home", "Favorite", "Lands", "Clan", "Day", "Mail", "Friends"):
        out.append(f"//// org/l2jmobius/gameserver/managers/phantom/PhantomBoard{tab}.java\n{head}class PhantomBoard{tab} implements PhantomBoard.Page {{static final PhantomBoard{tab} INSTANCE=new PhantomBoard{tab}();static boolean probing(){{return false;}}static String castleName(int i,boolean en){{return \"\";}}public String html(Player p,String[] a){{return \"\";}}}}\n")
    ids = {}
    for line in (ART / "index.txt").read_text(encoding="utf-8").splitlines():
        if not line.startswith("#"):
            ids.setdefault(line.split()[0], []).append(line.split()[1])
    art = "".join(f'case "{name}"->"{"+".join(row)}";' for name, row in ids.items())
    out.append(f"//// org/l2jmobius/gameserver/managers/phantom/PhantomBoardArt.java\n{head}" + """class PhantomBoardArt {static String last="";static String show(Player p,String n){last=n;final String ids=switch(n){""" + art + """default->throw new AssertionError(n);};final StringBuilder sb=new StringBuilder("<table width=256 border=0 cellpadding=0 cellspacing=0>");
    for(String id:ids.split("[+]"))sb.append("<tr><td width=256 height=64><img src=\\"Crest.crest_1_").append(id).append("\\" width=256 height=64></td></tr>");return sb.append("</table>").toString();}}
""")
    return "".join(out)


def soon():
    """Настоящее «завтра в 14:00» без расписаний ивентов."""
    code = re.search(r"(?ms)^\tstatic String when\(long start, ZonedDateTime now.*?^\t}\n", real("BoardSoon", H5))[0]
    return "\n".join(["//// org/l2jmobius/gameserver/managers/phantom/PhantomBoardSoon.java", "package org.l2jmobius.gameserver.managers.phantom;",
                      "import java.time.*;", "import java.time.format.DateTimeFormatter;", "class PhantomBoardSoon {", code, "}", ""])


class BoardHeraldTest(unittest.TestCase):
    def check(self, check, *breakage, own=OWN, stubs=None, helpers=None):
        """Проверка проходит, а с каждой поломкой падает на assert."""
        stubs = stubs or STUBS + soon() + pages()
        helpers = HELP if helpers is None else helpers
        result = run_world(self, helpers + check, own=own, stubs=stubs)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(lambda broken: run_world(self, helpers + check, [broken], own=own, stubs=stubs), breakage))
        for broken, result in zip(breakage, results):
            with self.subTest(broken=broken[1]):
                self.assertNotEqual(result.returncode, 0, "поломка не замечена")
                self.assertIn("AssertionError", result.stderr, result.stderr[-3000:])

    def test_stories(self):
        """Имена и числа — из записи, вариант постоянный, ссора и мир — одна заметка, осада — одна с легендой."""
        self.check(STORIES, ("HeraldStory", "rows.remove(peace);", ""), ("HeraldStory", "note.body().hashCode() ^ Long.hashCode(note.at())", "(int) System.nanoTime()"),
                   ("HeraldStory", "if (!same.isEmpty())", "if (false)"), ("HeraldStory", "(note.at() <= peace.at()) && ", ""),
                   ("HeraldStory", "Character.isLetterOrDigit(text.charAt(end))", "false"), ("HeraldStory", "out.append(whole ? part : \"\");", "out.append(part);"),
                   ("HeraldStory", "story.weight() - (story.art().equals(yesterday) ? STALE : 0)", "story.weight()"))

    def test_digest(self):
        """Одинаковые события дня — одной заметкой с именами и числом, и ни одной фразы редакции дважды за номер."""
        self.check(DIGEST, ("HeraldStory", "(last.size() < many.from())", "true"), ("HeraldStory", "if (mark == null)", "if (true)"), ("HeraldStory", "when(next) >= when(old) ? next : old", "next"), ("HeraldStory", "head = used[at] ? \"\" : fill(", "head = fill("),
                   ("HeraldStory", "Comparator.comparingInt(Draft::weight).reversed().thenComparingLong(draft -> draft.from().get(0).at())", "Comparator.comparingInt(Draft::weight).reversed().thenComparingLong(draft -> -draft.from().get(0).at())"),
                   ("HeraldStory", "if (own(story, me) && front.stream()", "if (false && front.stream()"), ("HeraldPaper", "whole ? issue.front() : issue.stories()", "issue.stories()"))

    def test_issue(self):
        """Номер присваивается при закрытии, хранится и не сбивается; закрытое не меняется, старые таблицы дорастают."""
        self.check(ISSUE, ("Herald", "Math.min(oldest, closed())", "oldest"), ("Herald", "note -> note.id() == paper.lead()", "note -> false"),
                   ("Herald", "_papers.get(0).number()) + 1", "_papers.size()) + 1"), ("Archive", "ADD COLUMN IF NOT EXISTS place", "ADD COLUMN IF NOT EXISTS spot"),
                   ("Herald", "player.isInCombat() || (player.getPvpFlag() > 0) || ", ""), ("Herald", "(player.getVariables().getInt(TOLD, 0) == issue.number())", "false"),
                   ("Herald", "PhantomOutcast.named(who, text) || ", ""), ("Herald", "\t\tnumber();\n", ""), ("Herald", "PhantomCompat.heraldPage() ? Phantom", "PhantomHuntersConfig.HUNTER_BOARD_TABS ? Phantom"))

    def test_pages(self):
        """Разворот влезает в карточку, чужой текст не ломает разметку, выключенная газета говорит, где её включить."""
        self.check(PAGES, ("HeraldPaper", "if (page.height() <= room)", "if (true)"),
                   ("HeraldPaper", "out.stream().noneMatch(other -> other.kind().equals(ad.kind()))", "true"),
                   ("BoardHerald", "PhantomHerald.read(player, issue) ? PhantomBoard.GRAY : PhantomBoard.HOT", "PhantomBoard.HOT"),
                   ("BoardHerald", "ads.removeIf(ad -> PhantomOutcast.named(null, ad.text()));", ""),
                   ("BoardHerald", "return front(player, asked, null, List.of(), zone, en);", "return front(player, asked, now, ads(player, zone, en), zone, en);"),
                   ("BoardHerald", "PhantomBoardSoon.when(event.at(), Instant.ofEpochMilli(now).atZone(zone), en)", "(en ? \"at \" : \"в \") + clock(event.at(), zone)"),
                   ("HeraldStory", "+ (own(story, me) ? OWN : 0)", ""), ("HeraldPaper", ".and(lead(issue, me, art, en))", ".and(lead(issue, me, issue.stories().size() > 7 ? \"\" : art, en))"), ("HeraldPaper", "return PhantomBoard.clean(PhantomHeraldModel.clean(text));", "return text;"))

    def looked(self, folder, *broken):
        """Готовые страницы на диске и что с ними не так в клиенте: {страница: беды}."""
        with patch.dict(os.environ, {"BOARD_DUMP": str(folder)}):
            result = run_world(self, HELP + LOOK, list(broken), own=OWN, stubs=STUBS + soon() + pages())
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        bad = {}
        for name in result.stdout.split():
            html = (folder / f"{name}.html").read_text(encoding="utf-8")
            bad[name] = board_client.check(html)
            # Без прокрутки — ровно окно: 8 сверху, 455 страница, 6 просвет, 26 живая строка.
            if "noscrollbar" in html and board_client.Page(html).height > 495:
                bad[name].append("выше окна")
            # Ссылка — своя строка или своя ячейка: внутри абзаца клиент кладёт её поверх текста.
            bad[name] += re.findall(r"[^>]</a>|</a></font>[^<]|</font>\s*(?:<font[^>]*>)?<a ", re.sub(r"(<a [^>]*>)[^<]*</a>", r"\1</a>", html))
            if name.startswith("en") and re.search("[а-яА-Я]", html.replace("День мира 54", "")):
                bad[name].append("русский текст")
        return bad

    def test_every_page_in_the_client(self):
        """Каждая страница газеты в пустой, обычный и плотный день, на двух языках: клиент разложит её без бед. BOARD_DUMP=<папка> — оставить готовые страницы."""
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(os.environ.get("BOARD_DUMP") or tmp)
            folder.mkdir(parents=True, exist_ok=True)
            bad = self.looked(folder)
            self.assertGreater(len(bad), 100)
            self.assertEqual({name: what for name, what in bad.items() if what}, {})
        for broken in (("HeraldPaper", "if (page.height() <= room)", "if (true)"), ("HeraldPaper", "(left < (row.height() + AIR)) || ", ""), ("HeraldPaper", 'clean(shown)) + "</td></tr>"), lines(shown, width) * LINE);', 'clean(shown)) + link(HEAD, "?", "news") + "</td></tr>"), lines(shown, width) * LINE);'),
                       ("BoardHerald", '"market", "how", ', '')):
            with self.subTest(broken=broken[1]), tempfile.TemporaryDirectory() as tmp:
                self.assertTrue(any(self.looked(Path(tmp), broken).values()), "поломка не замечена")

    def test_art_is_sent_to_every_client(self):
        """Герой остался в мире под ИИ, хозяин вернулся с новым клиентом: рисунок нужен снова, а второй щелчок его не шлёт."""
        self.check(CLIENTS, ("BoardArt", "SENT.get(client);", "SENT.values().stream().findFirst().orElse(null);"), ("BoardArt", "sent.player().get() != player", "false"),
                   ("BoardArt", "first = sent.names().add(name);", "first = true;"), own=("BoardArt",), stubs=ART_STUBS, helpers="")

    def test_every_kind_has_words(self):
        """Каждый вид, который берёт газета, умеет говорить своими словами; у каждой темы есть рисунок."""
        story = real("HeraldStory")
        kinds = set(re.findall(r'"([a-z_]+)"', real("HeraldModel").split("static int section(String kind)")[1].split("default ->")[0]))
        told = set(re.findall(r'(?:rule|small)\("([a-z_]+)"', story))
        self.assertEqual(kinds - told, set())
        arts = set(re.findall(r'(?:rule|small)\((?:"[a-z_]+"|MADE_UP), "([a-z]+)"', story)) | set(re.search(r"PLAIN_ART = \{ (.*?) \}", story)[1].replace('"', "").split(", ")) | {"market", "first"}
        drawn = {line.split()[0] for line in (ART / "index.txt").read_text(encoding="utf-8").splitlines() if not line.startswith("#")}
        self.assertEqual(arts, drawn)

    def test_art(self):
        """Файлы — DXT1 нужного размера, номера далеко от эмблем и капчи; генератор даёт те же байты и новый номер новому рисунку."""
        spec = importlib.util.spec_from_file_location("board_art", ROOT / "tools/board_art.py")
        tool = importlib.util.module_from_spec(spec)
        try:
            spec.loader.exec_module(tool)
        except ImportError:
            self.skipTest("Нужен Pillow")
        ids = set()
        for line in (ART / "index.txt").read_text(encoding="utf-8").splitlines():
            if line.startswith("#"):
                continue
            _, number, width, height, _ = line.split()
            data = (ART / f"{number}.dds").read_bytes()
            self.assertEqual(struct.unpack_from("<4sI4xII", data), (b"DDS ", 124, int(height), int(width)))
            self.assertEqual((data[84:88], len(data)), (b"DXT1", 128 + int(width) * int(height) // 2))
            self.assertGreater(int(number), 1_000_000)
            ids.add(int(number))
        self.assertEqual(ids, {int(f.stem) for f in ART.glob("*.dds")})
        old = {"duel": [(5_000_001, "aa"), (5_000_002, "bb")]}
        self.assertEqual(tool.numbers(old, {"duel": ["aa", "cc"], "new": ["dd"]}, 5_000_009), {"duel": [5_000_001, 5_000_010], "new": [5_000_011]})

    def test_wiring(self):
        config = json.loads((ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))["configs"]
        self.assertEqual(config["game/config/Custom/PhantomHunters.ini"]["HunterHerald"], "True")
        self.assertEqual(config["game/config/Custom/CommunityBoard.ini"]["CommunityEnableGazette"], "True")
        for cid in ("interlude", "epilogue", "classic_tales", "ess_crow"):
            self.assertRegex(real("Compat", cid), r"static boolean heraldPage\(\)\s*\{\s*return false;")
        self.assertRegex(real("Compat", H5), r"static boolean heraldPage\(\)\s*\{\s*return PhantomBoardHerald\.open\(\);")
        art = real("BoardArt", H5)
        self.assertIn("new PledgeCrest(strip.id(), strip.data())", art)
        self.assertIn("WeakHashMap", art)


HELP = r"""
    static Note note(int id,String kind,long at,String body,String who,String place){return new Note(id,20261207,Math.max(1,PhantomHeraldModel.section(kind)),PhantomHeraldModel.grade(kind),at,body,false,0,who,0,"",0,kind,place,3);}
    static List<Story> told(Note... notes){return PhantomHeraldStory.stories(List.of(notes),PhantomLegends.en());}
    static void turn(){PhantomHerald.getInstance().control(Clock.now);sync();}
    static void restart(){sync();PhantomLegends.SingletonHolder.INSTANCE=new PhantomLegends();PhantomHerald.SingletonHolder.INSTANCE=new PhantomHerald();PhantomLegends.getInstance().control(World.list(),Clock.now);turn();}
    static void midnight(){Clock.now=ZonedDateTime.ofInstant(Instant.ofEpochMilli(Clock.now),ZoneId.systemDefault()).plusDays(1).withHour(0).withMinute(1).toInstant().toEpochMilli();turn();}
    static PhantomHerald.Issue fresh(){return PhantomHerald.getInstance().fresh();}
    static PhantomHerald.Issue now(){return PhantomHerald.getInstance().now();}
    static int count(String text,String part){return text.split(java.util.regex.Pattern.quote(part),-1).length-1;}
    static String page(Player p,String args){final String html=PhantomBoardHerald.INSTANCE.html(p,args.isEmpty()?new String[0]:args.split(" "));assert html!=null&&html.length()<14000:args+" "+html;
        for(String tag:List.of("table","tr","td","font","a"))assert count(html,"<"+tag+" ")+count(html,"<"+tag+">")==count(html,"</"+tag+">"):args+": "+tag+": "+html;return html;}
"""

STORIES = r"""
    public static void main(String[] a){
        quiet();final long t=Clock.now;
        // Настоящие записи первого вечера мира.
        final Note quarrel=note(1,"quarrel",t,"Ссора: Berezhlivaya и Plotnik — отжатый моб","Berezhlivaya","Dwarven Town"),peace=note(2,"peace",t+6,"Помирились: Berezhlivaya и Plotnik","Berezhlivaya","Dwarven Town");
        final Note duel=note(3,"pvp_result",t+960000,"Дуэль: Chasovshik (пешка, 6) победила Dyadka (пешка, 5)","Chasovshik","Orc Town"),signs=note(4,"sevensigns",t-9,"Семь печатей, цикл 1: неделя соревнования — жрецы Рассвета и Заката набирают сторонников, в городах сдают печатные камни","","");
        List<Story> all=told(quarrel,peace,duel,signs);
        assert all.size()==3:all;
        final Story lead=PhantomHeraldStory.lead(all,"");
        assert lead.art().equals("quarrel") && lead.from().size()==2 && lead.text().contains("Berezhlivaya") && lead.text().contains("Plotnik") && lead.text().contains("в ту же секунду") && lead.text().contains("из-за отжатого моба") && lead.text().contains("Деревни гномов"):lead;
        // Вчера была ссора — сегодня передовицей идёт дуэль.
        assert PhantomHeraldStory.lead(all,"quarrel").art().equals("duel");
        for(int i=0;i<20;i++)assert told(quarrel,peace,duel,signs).equals(all);
        // Мир раньше ссоры её не закрывает; чужой мир — тоже.
        assert told(note(1,"peace",t,"Помирились: A и B","A",""),note(2,"quarrel",t+5,"Ссора: A и B — дроп","A","")).size()==2;
        assert told(note(1,"quarrel",t,"Ссора: A и B — дроп","A",""),note(2,"peace",t+5,"Помирились: A и C","A","")).size()==2;
        // Имя целым словом.
        assert told(duel).get(0).about("Dyadka") && !told(duel).get(0).about("Dyad") && !told(duel).get(0).about("");
        // Осада: запись, легенда — одна заметка с кланами, минутами и ссылкой.
        final Note seal=note(5,"siege_taken",t,"Клан Wolves взял печать замка Giran!","Wolves",""),end=note(6,"siege_end",t+9,"Осада замка Giran кончилась: замок за кланом Wolves.","Wolves","");
        final Note legend=new Note(7,20261207,2,3,t+20,"Замок перешёл от клана Foxes к клану Wolves, бой шёл 30 мин.",false,0,"",0,"",9,"legend_siege","Giran",3),other=note(8,"siege_end",t,"Осада замка Aden кончилась: замок за кланом Dogs.","","");
        all=told(seal,end,legend,other);assert all.size()==2:all;
        final Story siege=all.stream().filter(s->s.legend()==9).findFirst().get();
        assert siege.text().contains("Foxes") && siege.text().contains("Wolves") && siege.text().contains("30") && siege.from().size()==3 && siege.art().equals("siege"):siege;
        // Все записи, которые пишет мир: разобраны, имена и числа на месте, скобок и следов подстановки нет.
        final String[][] real={
            {"siege_taken","Клан Wolves взял печать замка Giran!","Wolves"},{"siege_taken","Клан Wolves взял форт Shanty!","Shanty"},{"siege_end","Бой за форт Shanty кончился: он остался у клана Wolves.","Shanty"},{"siege_start","Началась осада замка Giran: Foxes, Dogs против: Wolves.","Foxes, Dogs"},
            {"siege_start","Начался бой за форт Shanty: Foxes против: стража.","Foxes"},{"siege_register","Клан Foxes идёт на замок Giran: осада 03.01 20:00.","03.01 20:00"},
            {"epic_killed","Эпик Core (50) повержен: пешки Vulkan (9)","Vulkan"},{"epic_killed","Эпик Core (50) повержен: пешка Vulkan","Vulkan"},{"raid_killed","Рейд-босс Madness Beast (20) убит: пати Vulkan (5)","Madness Beast"},{"raid_killed","Пешки Ann и Bob не поделили РБ Madness Beast (20 ур.) у Dion Hills","Bob"},
            {"raid_killed","Пешки Ann отбили РБ Madness Beast (20 ур.) у пешек Bob","Bob"},{"raid_killed","Пешки Ann (5) караулят респ РБ Madness Beast (20 ур.) у Dion Hills","Dion Hills"},{"super_killed","Суперчемпион Wolf (12) убит: пешка Ann","Ann"},{"super_killed","Пешки убили суперчемпионов: 4, последний — Wolf (12)","4"},
            {"epic_spawned","Эпик Core (50) появился","Core"},{"epic_raid","Пешки Ann (9) собирают рейд на эпика Core (50 ур.) у Cruma Tower и ждут живых","Cruma Tower"},{"epic_raid","Рейд пешек Ann на эпика Core не удался: у босса 34% HP, он измотан и 30 мин не восстановится","34"},
            {"clan","Ann (пешка, 20) основала клан «Wolves»","Wolves"},{"clan","Клан пешек «Wolves» — 3-й уровень","3"},{"clan","Клан пешек «Wolves» распался: ушёл глава","ушёл глава"},{"clan","Переворот в клане «Wolves»: Ann сместила Bob","Bob"},{"clan","Раскол в клане «Wolves»: Bob ушёл и основал «Dogs», за ним ушло 4","Bob"},
            {"clan","Кланы «Wolves» и «Dogs» заключили союз «Pack»","Pack"},{"clan","Клан пешек «Morsmire» открыл академию «MorsmireCadets»","MorsmireCadets"},{"clan_war","Война клана «Wolves» с кланом игрока «Dogs» окончена: ничья, 0:0","0:0"},{"clan_war","Война кланов «Wolves» и «Dogs» окончена: клана «Dogs» больше нет","Dogs"},{"clan_war","Клан «Wolves» объявил войну клану игрока «Dogs»","Dogs"},{"clan_war","Война кланов «Wolves» и «Dogs» окончена: победил «Dogs», 41:38 (срок вышел)","41"},{"clan_war","Клан «Wolves» вызвал клан «Dogs» на дуэль: 5 на 5, за воротами Гирана","Гирана"},
            {"sevensigns","Семь печатей, цикл 3: победил Рассвет; Печать Алчности — Рассвет, Гнозиса — Закат, Раздора — ничья. Маммон: купец придёт, кузнец не придёт","кузнец не придёт"},{"pvp_result","TvT: победили синие 10:5, лучший — Ann (убийств: 5), участников 20","10:5"},{"pvp_result","CtF: победили красные 3:1, участников 20","3:1"},{"pvp_result","TvT: ничья 5:5, участников 20","5:5"},{"pvp_result","Deathmatch: победил Ann (убийств: 7), участников 12","12"},
            {"pvp_result","Дуэль кланов: «Wolves» победил «Dogs» за воротами Гирана","Wolves"},{"pvp_result","Дуэль: игрок Ann (30) победил Bob (пешка, 31)","31"},{"pk","За голову ПК Ann назначена награда: начал Bob, 250000 аден","250 000"},{"pk","Награда за голову ПК Ann — 250000 аден — достаётся: Bob, Eve","250 000"},{"pk","ПК Ann (30) получил по заслугам: пешка Bob (31)","30"},{"pk","ПК: Ann (30) убивает Bob (31)","31"},{"pk","Кровь за кровь: Ann (пешка, 30) отомстила игроку Bob (31) — и стала ПК","Bob"},{"pk","Ann подобрал проклятое оружие","Ann"},
            {"tradition","Ann завела еженедельную традицию: праздник с подарками. Первый раз 30.12 22:00","30.12 22:00"},{"tradition","Ann зовёт на розыгрыш банка: 23.12 00:23, Rune Town, взнос 100","Rune Town"},{"tradition","Розыгрыш банка, собирал Ann: победил Bob, банк 70000 адены, участников 5. Следующая дата: 30.12 00:23","70 000"},{"tradition","Турнир на опыт, собирала Ann: победила Eve, прокачка 12.5%, банк 70000 адены, участников 5. Следующая дата: 30.12 00:23","12.5"},{"tradition","Праздник с подарками, собирал Ann: подарки по 5000 адены: Bob, Eve. Следующая дата: 30.12 00:23","Bob, Eve"},{"tradition","Встреча знакомых, собирал Ann: пришли Bob, Eve. Следующая дата: 30.12 00:23","Bob, Eve"},{"tradition","Розыгрыш банка: народу не набралось. Ann попробует ещё раз 30.12 00:23","30.12 00:23"},{"legend_record","Лучшая заточка: Ann, Stick of Faith +9. Прежний: Ann, 8.","+8"},{"legend_record","Лучшая заточка: Ann, Stick of Faith +9. Прежний: Bob, 8.","+9"},{"elpies","Нашествие эльпи",""},{"seasonal_start","Началось событие Freya","Freya"},{"seasonal_end","Кончилось событие Freya","Freya"},{"quarrel","Снова ссора: Ann и Bob — дроп (уже 3-я)","3"},{"quarrel","Махач: Ann набросилась на Bob","Bob"},{"quarrel","Махач: Ann положила Bob","Bob"},{"peace","Помирились: Ann и Bob","Ann"},
            {"drop_fight","Ann ушёл из пати, поругавшись с Bob из-за Ring of Core","Ring of Core"},{"scam","Ann кинул Bob в обмене на 50000 адены","50 000"},{"dream","Ann: мечта сбылась — накопить 5кк","накопить 5кк"},{"gone","Ann (пешка) пропадает на 3 дня: сессия","3 дня"},{"gone","Ann (пешка) пропала: не заходит уже 4-й день","4"},{"gone","Ann (пешка) сломала Homunkulus's Sword +17 и бросила игру","17"},{"gone","Ann (пешка) больше не играет: бросила игру","Ann"},
            {"back","Ann (пешка) вернулась: не было 5 дн.","5"},{"left","Ann ушла из клана «Wolves»: поссорилась с Bob","Bob"},{"world_offline","Пока сервер был выключен (3 ч), пешки набрали уровней: 41, дальше всех: Ann (30), Bob (29).","41"},{"level","Ann (пешка) достиг 40-го уровня","40"},{"level","Игрок Rain достиг 76-го уровня","76"},{"profession","Ann (пешка) стал Dark Avenger","Dark Avenger"},{"enchant","Ann заточила Homunkulus's Sword на +9","9"},{"enchant","Ann сломала Homunkulus's Sword +17 (уже 2-я за две недели)","2"}};
        for(String[] row:real)for(int i=0;i<12;i++)for(String place:new String[]{"","Giran Castle Town"}){
            final Story s=told(note(1,row[0],t+i*7919L,row[1],"",place)).get(0);final String both=s.head()+" | "+s.text();
            assert both.contains(row[2]) && !both.contains("персонаж") && !s.head().isEmpty() && s.key().isEmpty()==s.item().isEmpty() && !s.item().matches("(?s).*[\\[\\]{}].*"):both+" "+s.item();
            assert !both.matches("(?s).*[\\[\\]{}].*") && !both.contains("null") && !both.contains("пешк") && !both.contains("  ") && !both.contains("..") && !both.contains(" .") && s.head().length()<60 && s.text().length()<260 && Character.isUpperCase(s.text().codePointAt(0)) | !Character.isLetter(s.text().codePointAt(0)):both;
        }
        // Старая запись без вида узнаётся по тексту, незнакомая печатается как есть.
        assert told(new Note(1,20261207,4,1,t,"Ссора: A и B — дроп",false,0,"",0,"",0,"","",0)).get(0).art().equals("quarrel");
        final Story odd=told(note(1,"clan","x".length()+t,"Кланы «Wolves» и «Dogs» договорились: люди первого переходят во второй","","")).get(0);assert odd.text().equals("Кланы «Wolves» и «Dogs» договорились: люди первого переходят во второй.") && odd.section()==2 && odd.head().isEmpty() && odd.title().equals("Кланы «Wolves» и «Dogs» договорились: люди…"):odd+" "+odd.title();
        // Английский мир: те же события, ни одной русской буквы.
        L2HubWorldConfig.LANGUAGE="en";
        for(String[] row:new String[][]{{"quarrel","Quarrel: Ann and Bob, a stolen mob","Ann"},{"peace","Ann and Bob have made peace","Bob"},{"pvp_result","Duel: Ann (pawn, 6) beat Bob (pawn, 5)","Bob"},{"siege_taken","Clan Wolves took the seal of Giran Castle!","Wolves"},{"epic_killed","Epic boss Core (50) defeated by pawns Ann (9)","Core"},{"raid_killed","Ann's pawn party took raid boss Wolf (lvl 20) from Bob's pawns","Bob"},
            {"clan_war","The war between clans Wolves and Dogs is over: Dogs won, 41:38","41"},{"pvp_result","TvT: blue won 10:5, best: Ann (kills: 5), participants: 20","10:5"},{"level","Ann (pawn) reached level 40","40"},{"enchant","Ann broke Sword +17 (2 in two weeks)","2"},{"sevensigns","Seven Signs, cycle 1: competition week. The Priests of Dawn and Dusk are gathering supporters, seal stones are being turned in at the towns","1"},{"pk","PK Ann (30) got what was coming: killed by pawn Bob (31)","Bob"},{"gone","Pawn Ann will be away for 3 days: exams","exams"},{"clan","Ann (pawn, 20) founded clan Wolves","Wolves"}})
            for(int i=0;i<12;i++){final Story s=told(note(1,row[0],t+i*7919L,row[1],"","Dwarven Town")).get(0);assert (s.head()+s.text()).contains(row[2]) && !(s.head()+s.text()+s.brief()).matches("(?s).*[а-яА-Я{\\[].*") && !s.text().replace("respawn","").contains("pawn"):s;}
        assert told(note(1,"quarrel",t,"Quarrel: Ann and Bob, a drop","",""),note(2,"peace",t+90000,"Ann and Bob have made peace","","")).get(0).text().contains("1 minute later");
    }
"""

DIGEST = r"""
    static List<Note> notes(String kind,int from,String... bodies){final List<Note> out=new ArrayList<>();for(int i=0;i<bodies.length;i++)out.add(note(from+i,kind,1000L*(from+i),bodies[i],"",""));return out;}
    static PhantomHerald.Issue issue(List<Note> notes){final var stories=PhantomHeraldStory.stories(notes,PhantomLegends.en());final var front=PhantomHeraldStory.digest(stories,PhantomLegends.en());final LocalDate d=LocalDate.of(2026,12,7);
        return new PhantomHerald.Issue(3,20261207,54,"Gludio — Wolves, Giran — Dogs, Aden — Foxes",notes,stories,front,PhantomHeraldStory.lead(front,""),new PhantomHeraldModel.Market(d,d,0,0,List.of()));}
    public static void main(String[] a){
        quiet();final List<Note> day=new ArrayList<>();
        day.addAll(notes("pk",1,"Ann подобрал проклятое оружие","Bob подобрал проклятое оружие","Eve подобрал проклятое оружие"));
        day.addAll(notes("clan_war",10,"Война кланов «Aa» и «Bb» окончена: победил «Bb», 6:4","Война кланов «Cc» и «Dd» окончена: победил «Cc», 7:2","Война кланов «Ee» и «Ff» окончена: ничья, 5:5"));
        for(int i=0;i<30;i++)day.addAll(notes("enchant",100+i,"Smith"+i+" сломал Leather Boots +"+(3+i%3)));
        day.addAll(notes("level",200,"Uno (пешка) достиг 76-го уровня","Dos (пешка) достиг 76-го уровня","Tres (пешка) достиг 61-го уровня","Dos (пешка) достиг 76-го уровня"));
        final var issue=issue(day);
        final Story cursed=issue.front().stream().filter(s->s.about("Bob")).findFirst().get(),wars=issue.front().stream().filter(s->s.about("Cc")).findFirst().get();
        assert cursed.count()==3 && cursed.text().contains("трижды") && cursed.text().contains("Eve, Bob, Ann") && cursed.from().size()==3:cursed;
        assert wars.count()==3 && wars.head().contains("3") && wars.text().contains("Bb бьёт Aa, 6:4") && wars.text().contains("Cc бьёт Dd, 7:2") && wars.text().contains("Ee и Ff вничью, 5:5") && issue.lead()==wars:wars;
        assert issue.front().size()==4 && issue.stories().size()==40:issue.front();
        // Две войны остаются каждая при своих словах.
        assert issue(notes("clan_war",10,"Война кланов «Aa» и «Bb» окончена: победил «Bb», 6:4","Война кланов «Cc» и «Dd» окончена: победил «Cc», 7:2")).front().size()==2;
        // Одна осада — одна осада, сколько бы раз печать ни переходила; в сводке — последний хозяин, в подробностях — все записи.
        for(int legend:new int[]{0,9}){final List<Note> siege=new ArrayList<>(List.of(note(1,"siege_taken",1200000,"Клан Wolves взял печать замка Giran!","Wolves",""),note(2,"siege_taken",3000000,"Клан Dogs взял печать замка Giran!","Dogs",""),
                note(3,"siege_end",7200000,"Осада замка Giran кончилась: замок за кланом Dogs.","Dogs","")));
            if(legend>0)siege.add(new Note(4,20261207,2,3,7200020,"Замок перешёл от клана Foxes к клану Dogs, бой шёл 120 мин.",false,0,"",0,"",legend,"legend_siege","Giran",3));
            for(Story s:issue(siege).front())assert s.count()<=1 && !s.head().contains("Осад за день"):s;
            siege.addAll(List.of(note(5,"siege_taken",1300000,"Клан Cats взял печать замка Aden!","Cats",""),note(6,"siege_end",7200000,"Осада замка Aden кончилась: замок за кланом Cats.","Cats",""),note(7,"siege_end",7200000,"Осада замка Dion кончилась: замок за кланом Owls.","Owls","")));
            final Story three=issue(siege).front().get(0);assert issue(siege).front().size()==1 && three.count()==3 && three.head().contains("3") && three.text().contains("Dogs") && !three.text().contains("Wolves") && three.from().size()==siege.size():three;}
        // Больше пяти пунктов — числом; в «Коротко» уровни именами, повтор имени не печатается.
        final Story broke=issue.front().stream().filter(s->s.key().equals("broke")).findFirst().get();assert broke.count()==30 && broke.small() && broke.text().contains("и ещё 25") && broke.text().contains("+5"):broke;
        final List<String> briefs=PhantomHeraldStory.briefs(issue.stories().stream().filter(Story::small).toList(),false);
        assert briefs.get(0).equals("76-й уровень: Dos, Uno") && briefs.get(1).equals("61-й уровень: Tres") && briefs.get(2).startsWith("Сломано вещей: 30, среди них Leather Boots +5 у Smith"):briefs;
        // Ни одна фраза не звучит дважды: слова кончились — остаётся сухая запись без заголовка.
        for(boolean en:new boolean[]{false,true}){L2HubWorldConfig.LANGUAGE=en?"en":"ru";final var one=issue(day);final Set<String> said=new HashSet<>();int dry=0;
            for(Story s:one.stories()){if(s.head().isEmpty()){dry++;assert s.text().equals(PhantomHeraldStory.plain(s.note().body())+"."):s;continue;}
                assert said.add((s.head()+"|"+s.text()).replaceAll("(Smith\\d+|Uno|Dos|Tres|Ann|Bob|Eve|Aa|Bb|Cc|Dd|Ee|Ff)","X").replaceAll("\\d+","#")):s;}
            assert dry>=28 && one.stories().equals(issue(day).stories()):dry;}
        L2HubWorldConfig.LANGUAGE="ru";
        // День идёт: новая запись не отнимает слов у тех, что уже напечатаны.
        final List<Note> more=new ArrayList<>(day);more.addAll(notes("pk",900,"Zed подобрал проклятое оружие"));more.addAll(notes("clan_war",910,"Война кланов «Gg» и «Hh» окончена: победил «Gg», 9:1"));
        final var later=issue(more);for(Story s:issue.stories())assert later.stories().contains(s):s;
        // Читатель внутри сводки получает и свою заметку, а подробности сводки — все её записи.
        final String front=PhantomHeraldPaper.front(issue,null,List.of(),"Bob","",ZoneId.systemDefault(),false).html();
        assert front.contains("трижды") && count(front,"color=\"FFD47A\"")==2 && count(front,"Bob")==1 && front.contains("how 20261207 "+cursed.note().id()+" 1\"") && front.contains("Глудио: Wolves, Гиран: Dogs и ещё 1") && front.contains("76-й уровень: Dos, Uno"):front;
        // Имя осталось за «и ещё N» — своя заметка выходит отдельно, у постороннего её нет.
        final var crowd=issue(notes("pk",1,"Bob подобрал проклятое оружие","N1 подобрал проклятое оружие","N2 подобрал проклятое оружие","N3 подобрал проклятое оружие","N4 подобрал проклятое оружие","N5 подобрал проклятое оружие","N6 подобрал проклятое оружие"));
        assert crowd.front().size()==1 && !crowd.front().get(0).text().contains("Bob") && PhantomHeraldStory.view(crowd.front(),crowd.stories(),"Bob").size()==2 && PhantomHeraldStory.view(crowd.front(),crowd.stories(),"N6").size()==1 && PhantomHeraldStory.view(crowd.front(),crowd.stories(),"Zed").size()==1;
        assert PhantomHeraldPaper.front(crowd,null,List.of(),"Bob","",ZoneId.systemDefault(),false).html().contains("Bob");
        final String how=PhantomHeraldPaper.how(issue,cursed.note().id(),true,ZoneId.systemDefault(),false);assert count(how,"подобрал проклятое оружие")==3:how;
        assert PhantomHeraldPaper.how(issue,broke.note().id(),true,ZoneId.systemDefault(),false).contains("\"Все 30: ");
        // «Все» — сводка, рубрика — каждое событие.
        final String all=PhantomHeraldPaper.news(issue,null,issue,0,0,"Rain",ZoneId.systemDefault(),false),people=PhantomHeraldPaper.news(issue,null,issue,4,0,"Rain",ZoneId.systemDefault(),false);
        assert all.contains("×30") && !all.contains("1 / ") && people.contains("1 / 7") && !people.contains("×"):all+people;
    }
"""

ISSUE = r"""
    public static void main(String[] a)throws Exception{
        quiet();final var all=world(3,10);final Player rain=new Player(50,"Rain",10),snow=new Player(51,"Snow",10);PhantomManager.live.add("Rain");PhantomManager.live.add("Snow");World.put(rain);World.put(snow);PhantomCompat.paper=true;
        // Мир, где газета уже выходила: таблицы старые, номеров и видов в них нет.
        PhantomArchive.update("CREATE TABLE IF NOT EXISTS l2hub_herald (id INT NOT NULL AUTO_INCREMENT PRIMARY KEY, day INT NOT NULL, section INT NOT NULL, grade INT NOT NULL, at BIGINT NOT NULL, body VARCHAR(300) NOT NULL, rumor INT NOT NULL, who INT NOT NULL, name VARCHAR(35) NOT NULL, clan INT NOT NULL, clan_name VARCHAR(45) NOT NULL, rival INT NOT NULL, legend INT NOT NULL, KEY day (day))");
        PhantomArchive.update("CREATE TABLE IF NOT EXISTS l2hub_herald_days (day INT NOT NULL PRIMARY KEY, closed BIGINT NOT NULL, castles VARCHAR(1000) NOT NULL)");
        for(int day:new int[]{20261203,20261205}){
            PhantomArchive.update("INSERT INTO l2hub_herald (day, section, grade, at, body, rumor, who, name, clan, clan_name, rival, legend) VALUES (?, 4, 1, 5, 'Ссора: BotA и BotB — дроп', 0, 0, '', 0, '', 0, 0)",day);
            PhantomArchive.update("INSERT INTO l2hub_herald_days (day, closed, castles) VALUES (?, 1, 'Giran — Wolves')",day);
        }
        restart();
        assert fresh()!=null && fresh().number()==2 && fresh().day()==20261205 && fresh().lead().art().equals("quarrel") && PhantomHerald.getInstance().closedPapers().size()==2:fresh();
        final var old=PhantomHerald.getInstance().issue(20261203);assert old.number()==1 && old.lead().text().contains("BotA"):old;
        assert DatabaseFactory.rows("l2hub_herald").size()==2 && DatabaseFactory.rows("l2hub_herald").get(0).get("kind").equals("");
        // День мира и место запоминает заметка; тайного нет.
        PhantomWorldTime.today=7;PhantomNews.places.put("Дуэль: BotA (пешка, 6) победила BotB (пешка, 5)","Orc Town");
        PhantomHerald.note("pvp_result","Дуэль: BotA (пешка, 6) победила BotB (пешка, 5)","BotA");PhantomHerald.note("level","BotC (пешка) достиг 20-го уровня","BotC");PhantomHerald.note("quarrel","Ссора: Kid и BotB — дроп","BotB");PhantomHerald.note("rival","x",null);sync();
        assert now().world()==7 && now().notes().size()==2 && now().notes().get(0).place().equals("Orc Town") && now().notes().get(1).place().equals("Giran") && now().number()==0:now();
        assert fresh().number()==2;
        // Закрылся: номер следующий, передовица выбрана и записана. Живым одна строка в чат, бойцу — после боя, второй раз — никогда.
        turn();rain.got.clear();snow.got.clear();rain.combat=true;midnight();
        assert fresh().number()==3 && fresh().lead().art().equals("duel") && fresh().world()==7 && now().notes().isEmpty():fresh();
        turn();turn();assert rain.got.isEmpty() && snow.got.size()==1 && snow.got.get(0).contains("№ 3") && snow.got.get(0).contains(fresh().lead().head()):snow.got;
        rain.combat=false;turn();turn();assert rain.got.size()==1 && all.stream().allMatch(p->p.got.isEmpty()):rain.got;
        // Кто номер уже открыл, тому о нём не говорят.
        PhantomHerald.note("epic_killed","Эпик Core (50) повержен: пешка BotA","пешка BotA");sync();midnight();turn();assert fresh().number()==4;final String front=page(snow,"");
        assert front.contains("№ 4") && PhantomHerald.read(snow,fresh()) && !PhantomHerald.read(rain,fresh());
        // Поздно вышедшая тяжёлая заметка в закрытый номер не лезет, а передовицу держит запись, а не пересчёт.
        final int lead=PhantomHerald.getInstance().closedPapers().get(0).lead();assert lead==fresh().lead().note().id();
        PhantomHerald.note("level","BotA (пешка) достиг 20-го уровня","BotA");PhantomHerald.note("quarrel","Ссора: BotC и BotB — дроп","BotB");sync();midnight();assert fresh().lead().art().equals("quarrel");
        final int small=now().day();final long first=(Long)DatabaseFactory.rows("l2hub_herald").stream().filter(r->((String)r.get("body")).startsWith("BotA (пешка) достиг")).findFirst().get().get("id");
        PhantomArchive.update("UPDATE l2hub_herald_days SET lead_note = ? WHERE day = ?",first,fresh().day());restart();assert fresh().lead().note().id()==first:fresh().lead();
        // Пустой день номера не получает.
        final int five=fresh().number();midnight();midnight();assert fresh().number()==five;
        // Сервер простоял дольше срока хранения: старое ушло, а счёт номеров продолжается.
        PhantomHuntersConfig.HUNTER_HERALD_DAYS=7;Clock.now+=40*DAY;restart();
        assert DatabaseFactory.rows("l2hub_herald").isEmpty() && fresh().number()==five:fresh();
        PhantomHerald.note("elpies","Нашествие эльпи",null);sync();midnight();assert fresh().number()==five+1:fresh();
        assert DatabaseFactory.rows("l2hub_herald_days").size()==1;
        // Ни щелчок по развороту, ни главная страница базу не трогают.
        DatabaseFactory.down=true;page(rain,"");page(rain,"news");page(rain,"rumours");page(rain,"ads");assert PhantomBoardHerald.headline(rain)!=null;
        assert page(rain,"market 20261207").contains("Архив не отвечает");DatabaseFactory.down=false;
        // Ключ доски включён руками, а вкладки у хроники нет: ссылка остаётся на прежней команде.
        PhantomHuntersConfig.HUNTER_BOARD_TABS=true;assert PhantomHerald.command().equals("_bbspage herald");PhantomCompat.paper=false;assert PhantomHerald.command().equals("_bbshubpaper"):PhantomHerald.command();
        // Газету негде открыть — и звать некуда.
        PhantomHerald.note("elpies","Нашествие эльпи",null);sync();rain.got.clear();midnight();turn();assert rain.got.isEmpty();
    }
"""

PAGES = r"""
    public static void main(String[] a)throws Exception{
        quiet();world(3,10);final Player rain=new Player(50,"Rain",10);PhantomManager.live.add("Rain");World.put(rain);
        assert page(rain,"").contains("в типографии");
        restart();
        // Первый день: пробный номер из ничего не выдумывает, потом — из того, что случилось.
        String front=page(rain,"");
        assert front.contains("Пробный номер") && front.contains("Мир открывает глаза") && front.contains("Все замки свободны") && !front.contains("Последний час") && PhantomBoardArt.last.equals("first"):front;
        assert PhantomBoardHerald.headline(rain).contains("ещё пишется") && page(rain,"archive").contains("в полночь") && page(rain,"news").contains("ещё ничего не случилось");
        PhantomHerald.note("quarrel","Ссора: BotA и BotB — отжатый моб","BotA");PhantomHerald.note("peace","Помирились: BotA и BotB","BotA");PhantomHerald.note("level","Игрок Rain достиг 20-го уровня","Rain");PhantomHerald.note("enchant","BotC заточил <a action=\"bypass _x\">Меч</a> & $x на +9","BotC");sync();
        front=page(rain,"");
        assert PhantomBoardArt.last.equals("quarrel") && front.contains("BotA") && front.contains("Коротко") && front.contains("<font color=\"FFD47A\">") && front.contains("herald how ") && !front.contains("<a action=\"bypass _x") && !front.contains("$x"):front;
        // На главной: золотом, пока не открыл, потом серым; о себе — числом.
        final Player fan=new Player(52,"Fan",1);
        assert PhantomBoardHerald.headline(fan).contains("FFD47A") && !PhantomBoardHerald.headline(fan).contains("о тебе") && PhantomBoardHerald.headline(rain).contains("808080") && PhantomBoardHerald.headline(rain).contains("В номере о тебе: 1"):PhantomBoardHerald.headline(rain);
        assert page(rain,"how "+now().day()+" "+now().lead().note().id()).contains("Помирились: BotA и BotB") && page(rain,"news").contains("herald how ") && page(rain,"news "+now().day()+" 1").contains("пусто") && page(rain,"market").contains("Сделок пока не было");
        PhantomHerald.trade(57,4,1000);midnight();
        // Объявления: только живое, по одному от каждого вида, тайное вычеркнуто; в номере из архива их нет.
        final long now=Clock.now;
        PhantomBounty.on=true;PhantomBounty.open.add(new PhantomEscrow.Deal(1,50,"Rain",250000,Set.of(1),0,now+DAY));PhantomBounty.open.add(new PhantomEscrow.Deal(2,51,"Taran",90000,Set.of(1),0,now+DAY));PhantomBounty.open.add(new PhantomEscrow.Deal(3,52,"Kid",90000,Set.of(1),0,now+DAY));
        PhantomEventBoard.near=new PhantomEventBoard.Near("CtF","CtF, захват флага",true,now+5*MIN);PhantomRequests.on=true;PhantomRequests.all.add(new PhantomRequestStore.Request(1,57,100,300,50,"Rain",true,0,0,0,0));
        PhantomHunterClans.all.add(new Clan(1,"Wolves"));PhantomHunterClans.all.add(new Clan(2,"Dogs"));
        front=page(rain,"");
        assert front.contains("РАЗЫСКИВАЕТСЯ Rain (это ты), награда 250 000") && front.contains("_bbshubevents join CtF") && !front.contains("Wolves") && !front.contains("Taran") && count(front,"<button")==2:front;
        final var today=PhantomEventBoard.near;final LocalDate date0=Clock.today();
        for(var start:Map.of(date0.atTime(23,0),"начало в 23:00",date0.plusDays(1).atTime(14,0),"начало завтра в 14:00",date0.plusDays(3).atTime(14,0),"начало "+date0.plusDays(3).format(java.time.format.DateTimeFormatter.ofPattern("dd.MM"))+" в 14:00").entrySet()){
            PhantomEventBoard.near=new PhantomEventBoard.Near("TvT","TvT",false,start.getKey().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());assert page(rain,"ads").contains("TvT, "+start.getValue()):page(rain,"ads");}
        PhantomEventBoard.near=today;
        String ads=page(rain,"ads");
        assert ads.contains("Taran") && ads.contains("Твоё объявление. КУПЛЮ Adena, 100 шт. по 300") && ads.contains("Dogs") && ads.contains("Wolves") && !ads.contains("Kid") && ads.contains("_bbspage mail wanted"):ads;
        assert !page(rain,"archive "+fresh().day()).contains("<button") && !page(rain,"archive "+fresh().day()).contains("Последний час");
        rain.clan=new Clan(3,"Own");assert !page(rain,"ads").contains("Wolves");rain.clan=null;
        assert page(rain,"ads go 77").contains("уже нет");
        PhantomBounty.on=false;PhantomRequests.on=false;PhantomEventBoard.near=null;PhantomHunterClans.all.clear();Clock.now+=2*MIN;assert !page(fan,"").contains("Объявления") && page(fan,"ads").contains("Пока никто");PhantomHunterClans.all.add(new Clan(1,"Wolves"));
        // Архив: номер, дата, передовица и сколько о тебе; номер открывается, мусор в команде — не ошибка.
        final String archive=page(rain,"archive");assert archive.contains(">№ 1<") && archive.contains(">07.12<") && archive.contains(">"+fresh().lead().head()+"</a></font>") && archive.contains("о тебе: 1"):archive;
        assert page(rain,"archive "+fresh().day()).contains("№ 1") && page(rain,"market").contains("Сделок") && page(rain,"market "+fresh().day()).contains("4 000") && page(rain,"records").contains("Самая крупная сделка");
        for(String junk:List.of("archive 500","archive -1","news 99999999 9 9","rumours x 6","how 1 2","legend 77","who x","clan 0","market 1","nonsense","ads go","ads go x"))page(rain,junk);

        // Тесный день: длинные имена, четыре рубрики, полосы и объявления разом — в карточку влезает всегда, на обоих языках, с рисунком и без.
        final Random random=new Random(5);final List<PhantomHeraldPaper.Ad> many=new ArrayList<>();for(int i=0;i<9;i++)many.add(new PhantomHeraldPaper.Ad("k"+i%4,"Объявление очень длинное ".repeat(9)+i,"Подробнее","_x"));
        final String[] kinds={"quarrel","clan_war","raid_killed","pvp_result","level","enchant","tradition","clan","sevensigns"};
        for(int round=0;round<400;round++){
            final List<Note> notes=new ArrayList<>();for(int i=0,n=random.nextInt(40);i<n;i++){final String kind=kinds[random.nextInt(kinds.length)];final String x="Oooooooooooooo"+random.nextInt(9),y="Mmmmmmmmmmmmmm"+random.nextInt(9);
                notes.add(note(i+1,kind,1_000_000L*i+round,switch(kind){case "quarrel"->"Ссора: "+x+" и "+y+" — отжатый моб";case "clan_war"->"Клан «"+x+"» объявил войну клану «"+y+"»";case "raid_killed"->"Рейд-босс Ghost of the Well Lidia (45) убит: пешки "+x+" (9)";case "pvp_result"->"Дуэль: "+x+" (пешка, 6) победила "+y+" (пешка, 5)";case "level"->x+" (пешка) достиг 40-го уровня";case "enchant"->x+" сломал Homunkulus's Sword of Ages +17";default->"Очень длинная запись о жизни мира ".repeat(1+random.nextInt(8));},"","Darkelven Town"));}
            final boolean en=round%2==1;final List<Story> stories=PhantomHeraldStory.stories(notes,en);final var goods=round%3==0?List.<PhantomHeraldModel.Good>of():List.of(new PhantomHeraldModel.Good(5,"Homunkulus's Sword",5,9,900000));
            final LocalDate date=LocalDate.of(2026,9,27);final var trade=new PhantomHeraldModel.Market(date,date,goods.size()*5,goods.size()*900000L,goods);
            final var issue=new PhantomHerald.Issue(round%5==0?0:round,20260927,4321,"Giran — Oooooooooooooo, Aden — Mmmmmmmmmmmmmm, Rune — Wwwwwwwwwwwwww",notes,stories,PhantomHeraldStory.digest(stories,en),PhantomHeraldStory.lead(PhantomHeraldStory.digest(stories,en),""),trade);
            for(String art:new String[]{"","<img src=art>"})for(var some:List.of(many,List.<PhantomHeraldPaper.Ad>of())){
                final var block=PhantomHeraldPaper.front(issue,round%5==0?null:issue,some,"Rain",art,ZoneId.systemDefault(),en);final int height=block.height();assert height<=PhantomHeraldPaper.HEIGHT:round+": "+height+" "+notes.size();
                // Тесно — уходят заметки, а рисунок передовицы остаётся.
                assert block.html().contains(art):round+": без рисунка";
                // И место не пропадает: есть о чём писать — колонки не пустуют.
                if(issue.front().stream().filter(s->!s.small()).count()>5&&some.isEmpty()&&!art.isEmpty())assert height>260:round+": "+height;
            }
        }
        // Одно объявление от вида, потом остальные.
        assert PhantomHeraldPaper.pick(many,3).stream().map(PhantomHeraldPaper.Ad::kind).distinct().count()==3 && PhantomHeraldPaper.pick(many,12).size()==9;
        assert PhantomHeraldPaper.fit("раз, два, три четыре",60,1).equals("раз, два…") && PhantomHeraldPaper.lines("слово",400)==1 && PhantomHeraldPaper.lines("ы".repeat(100),63)==10:PhantomHeraldPaper.fit("раз, два, три четыре",60,1);
        // Своя заметка — первой в колонке, даже если есть новости погромче.
        final List<Note> loud=new ArrayList<>();for(int i=1;i<9;i++)loud.add(note(i,"clan_war",i,"Клан «A"+i+"» объявил войну клану «B»","",""));for(int i=1;i<9;i++)loud.add(note(20+i,"raid_killed",i,"Рейд-босс Wolf (20) убит: пешка Bob"+i,"",""));loud.add(note(99,"back",5,"Rain (пешка) вернулся: не было 5 дн.","Rain",""));
        final List<Story> stories=PhantomHeraldStory.stories(loud,false);final var spread=PhantomHeraldStory.spread(stories,PhantomHeraldStory.lead(stories,""),"Rain");
        assert spread.right().get(0).about("Rain") && !PhantomHeraldStory.spread(stories,PhantomHeraldStory.lead(stories,""),"Snow").right().get(0).about("Rain"):spread;

        // Выключено: где включить; главной сказать нечего.
        org.l2jmobius.gameserver.config.custom.CommunityBoardConfig.COMMUNITYBOARD_ENABLE_GAZETTE=false;assert page(rain,"").contains("CommunityEnableGazette") && PhantomBoardHerald.headline(rain)==null && !PhantomBoardHerald.open();
        org.l2jmobius.gameserver.config.custom.CommunityBoardConfig.COMMUNITYBOARD_ENABLE_GAZETTE=true;PhantomHuntersConfig.HUNTER_HERALD=false;assert page(rain,"news").contains("HunterHerald") && PhantomBoardHerald.headline(rain)==null;
        PhantomHuntersConfig.HUNTER_HERALD=true;L2HubWorldConfig.LANGUAGE="en";restart();for(String args:List.of("","news","rumours","ads","market","records","archive"))assert !page(fan,args).replaceAll("Самая крупная[^<]*|[^>]*(Bot[ABC]|Rain)[^<]*","").matches("(?s).*[а-яА-Я].*"):args+": "+page(fan,args);
    }
"""

LOOK = r"""
    static Player me;
    static void dump(String day,String page,String args)throws Exception{
        final String html=PhantomBoard.render(me,("_bbspage herald "+args).strip());assert html!=null&&html.length()<16250&&!html.contains("null")&&!html.contains("could not")&&!html.contains("не открылась"):args+" "+html;
        final String name=(PhantomLegends.en()?"en":"ru")+"_"+day+"_"+page;java.nio.file.Files.writeString(java.nio.file.Path.of(System.getenv("BOARD_DUMP"),name+".html"),html);System.out.println(name);
    }
    static void all(String day)throws Exception{
        final int shown=fresh()!=null?fresh().day():now().day();
        dump(day,"front","");dump(day,"news","news "+shown+" 0");dump(day,"today","news "+now().day()+" 0");dump(day,"clans","news "+shown+" 2");dump(day,"people","news "+shown+" 4 1");dump(day,"rumours","rumours "+shown+" 5");dump(day,"talks","rumours "+shown+" 6");
        dump(day,"ads","ads");dump(day,"ads_said","ads go 77");dump(day,"market","market "+shown);dump(day,"records","records");dump(day,"archive","archive");dump(day,"old","archive "+shown);dump(day,"legend","legend 1");dump(day,"who","who 1");dump(day,"clan","clan 1");
        final var issue=fresh()!=null?fresh():now();
        final var lead=issue.lead();dump(day,"how","how "+shown+" "+(lead==null?1:lead.note().id()+" 1"));
        // Самая большая сводка дня: её записи выше окна, без прокрутки хвост не увидеть.
        issue.front().stream().max(Comparator.comparingInt((Story s)->s.from().size())).filter(s->s.count()>1).ifPresent(s->{try{dump(day,"how_many","how "+shown+" "+s.note().id()+" 1");}catch(Exception e){throw new RuntimeException(e);}});
        for(Story s:issue.stories())if(!s.head().isEmpty()&&s.legend()==0){dump(day,"how_one","how "+shown+" "+s.note().id());break;}
    }
    static void add(String kind,String ru,String en,String who,String place){final String body=PhantomLegends.en()?en:ru;PhantomNews.places.put(body,place);PhantomHerald.note(kind,body,who);}
    public static void main(String[] a)throws Exception{
        quiet();me=new Player(50,"MamaLLIa",10);PhantomManager.live.add("MamaLLIa");
        for(String language:new String[]{"ru","en"}){
            L2HubWorldConfig.LANGUAGE=language;world(8,10);World.put(me);final boolean en=PhantomLegends.en();ClanTable.CLANS.clear();org.l2jmobius.gameserver.managers.CastleManager.CASTLES.clear();
            PhantomBounty.on=false;PhantomBounty.open.clear();PhantomEventBoard.near=null;PhantomRequests.on=false;PhantomHunterClans.all.clear();PhantomWorldTime.today=1;Clock.now+=10*MIN;
            // Доска открылась раньше, чем прочитан архив, и газета выключена.
            PhantomHerald.SingletonHolder.INSTANCE=new PhantomHerald();dump("off","loading","");PhantomHuntersConfig.HUNTER_HERALD=false;dump("off","off","");PhantomHuntersConfig.HUNTER_HERALD=true;
            restart();all("empty");
            // Обычный первый вечер, как в мире автора.
            add("sevensigns","Семь печатей, цикл 1: неделя соревнования — жрецы Рассвета и Заката набирают сторонников, в городах сдают печатные камни","Seven Signs, cycle 1: competition week. The Priests of Dawn and Dusk are gathering supporters, seal stones are being turned in at the towns",null,null);
            add("quarrel","Ссора: Berezhlivaya и Plotnik — отжатый моб","Quarrel: Berezhlivaya and Plotnik, a stolen mob","Berezhlivaya","Dwarven Town");add("peace","Помирились: Berezhlivaya и Plotnik","Berezhlivaya and Plotnik have made peace","Berezhlivaya","Dwarven Town");Clock.now+=16*MIN;
            add("pvp_result","Дуэль: Chasovshik (пешка, 6) победила Dyadka (пешка, 5)","Duel: Chasovshik (pawn, 6) beat Dyadka (pawn, 5)","Chasovshik","Orc Town");add("drop_fight","Petrushka ушёл из пати, поругавшись с Mavka из-за Leather Tunic","Petrushka left the party after a fight with Mavka over Leather Tunic","Petrushka","Darkelven Town");Clock.now+=7*MIN;
            add("level","Bulava (пешка) достиг 20-го уровня","Bulava (pawn) reached level 20","Bulava","Orc Town");add("level","Игрок MamaLLIa достиг 20-го уровня","Player MamaLLIa reached level 20","MamaLLIa","Elven Town");add("profession","Bulava (пешка) стал Orc Raider","Bulava (pawn) became Orc Raider","Bulava","Orc Town");sync();
            PhantomEventBoard.near=new PhantomEventBoard.Near("CtF",en?"CtF, capture the flag":"CtF, захват флага",false,Clock.now+26*60*MIN);PhantomRequests.on=true;PhantomHerald.trade(57,3,90000);Clock.now+=6*MIN;turn();
            all("first");midnight();
            // Плотный день: войны, осада, рейды, полсотни заточек, слухи; наутро вышел номер, а днём случилось ещё.
            PhantomWorldTime.today=54;ClanTable.CLANS.put(1,new Clan(1,"Smashora"));ClanTable.CLANS.put(2,new Clan(2,"Silenthunt"));for(String c:new String[]{"Gludio","Giran","Aden","Rune"})org.l2jmobius.gameserver.managers.CastleManager.CASTLES.add(new Castle(c,1));
            Clock.now+=9*60*MIN;final List<Folk> folk=new ArrayList<>(List.of(new Folk(50,"MamaLLIa",Role.WINNER),new Folk(2,"BotB",Role.LOSER),new Folk(3,"BotC",Role.WITNESS)));for(int i=0;i<14;i++)folk.add(new Folk(100+i,"Fighter"+i,i%2==0?Role.WINNER:Role.LOSER));folk.add(new Folk(1,"BotA",Role.WINNER));
            PhantomLegends.getInstance().siege(3,"Giran",Clock.now-120*MIN,Clock.now,"Silenthunt","Smashora",false,folk);sync();
            final Legend legend=PhantomLegends.getInstance().legend(1);if(legend!=null)for(int i=0;i<9;i++)PhantomHerald.getInstance().rumor(legend,new Rumor(1,4+i%4,"BotD","BotA",2,Clock.now-i*MIN));
            final String[] clans={"Gildrun","Verbaelven","Fugapet","Spiritycorn","Dolorspit","Moonstumble","Vespera","Aetherwind","Lexumbra","Gasforge"};
            for(int i=0;i<9;i++){Clock.now+=3*MIN;final String x=clans[i],y=clans[i+1];add("clan_war","Война кланов «"+x+"» и «"+y+"» окончена: победил «"+y+"», 6:"+i%5,"The war between clans "+x+" and "+y+" is over: "+y+" won, 6:"+i%5,null,null);add("clan_war","Клан «"+y+"» объявил войну клану «"+x+"»","Clan "+y+" declared war on clan "+x,null,null);}
            add("clan","Kostyor (пешка, 63) основал клан «Bellunwolf»","Kostyor (pawn, 63) founded clan Bellunwolf","Kostyor","Giran Castle Town");
            for(String n:new String[]{"Valenok","Horistka","Artemida"})add("pk",n+" подобрал проклятое оружие",n+" picked up a cursed weapon",n,"Rune Town");
            add("tradition","Vedma завела еженедельную традицию: праздник с подарками. Первый раз 30.12 22:00","Vedma starts a weekly tradition, a gift party. First time: 30.12 22:00","Vedma","Aden Castle Town");
            add("epic_killed","Эпик Core (50) повержен: пешки Vulkan (9)","Epic boss Core (50) defeated by pawns Vulkan (9)","пешки Vulkan (9)","Dion Castle Town");add("raid_killed","Рейд-босс Madness Beast (20) убит: пати MamaLLIa (5)","Raid boss Madness Beast (20) killed by party MamaLLIa (5)","пати MamaLLIa (5)","Dion Castle Town");
            for(int i=0;i<40;i++){Clock.now+=MIN;add("enchant","BotE сломал Majestic Boots - Heavy Armor +"+(3+i%5)+" (уже "+(2+i)+"-я за две недели)","BotE broke Majestic Boots - Heavy Armor +"+(3+i%5)+" ("+(2+i)+" in two weeks)","BotE","Giran Castle Town");}
            for(int i=0;i<9;i++)add("level","Hero"+i+" (пешка) достиг "+(i%3==0?76:61)+"-го уровня","Hero"+i+" (pawn) reached level "+(i%3==0?76:61),"Hero"+i,"Rune Town");
            add("quarrel","Ссора: BotA и MamaLLIa — дроп","Quarrel: BotA and MamaLLIa, a drop","BotA","Goddard Town");add("scam","BotA кинул BotB в обмене на 5000000 адены","BotA scammed BotB out of 5000000 adena in a trade","BotB","Giran Castle Town");
            for(int i=0;i<8;i++)PhantomHerald.trade(100+i,1+i*37,900_000L*(9-i));sync();Clock.now+=6*MIN;turn();midnight();Clock.now+=19*60*MIN;
            add("raid_killed","Пешки Vulkan отбили РБ Eva's Guardian Millenu (65 ур.) у пешек Taran","Vulkan's pawn party took raid boss Eva's Guardian Millenu (lvl 65) from Taran's pawns","Vulkan","Heine Town");Clock.now+=20*MIN;add("dream","Romantik: мечта сбылась — свой клан 5-го уровня","Romantik fulfilled a dream: my own clan of level 5","Romantik","Aden Castle Town");sync();
            PhantomBounty.on=true;for(int i=0;i<3;i++)PhantomBounty.open.add(new PhantomEscrow.Deal(1+i,60+i,"Taran"+i,250000*(i+1),Set.of(1),0,Clock.now+DAY));for(int i=0;i<4;i++)PhantomHunterClans.all.add(new Clan(9+i,"Misericordia"+i));PhantomRequests.all.clear();PhantomRequests.all.add(new PhantomRequestStore.Request(1,57,100,300,50,"MamaLLIa",true,0,0,0,0));Clock.now+=2*MIN;
            all("dense");dump("dense","ads_go","ads go 1");dump("dense","people2","news "+fresh().day()+" 4 2");dump("dense","who_me","who 50");dump("dense","rumours2","rumours "+fresh().day()+" 5 1");
        }
    }
"""

CLIENTS = r"""
    static int sent(Player p){final int before=p.packets;final String html=PhantomBoardArt.show(p,"duel");assert html.contains("Crest.crest_1_7\"") && html.contains("Crest.crest_1_8\""):html;return p.packets-before;}
    public static void main(String[] a){
        quiet();final Player hero=new Player(1,"Hero"),other=new Player(2,"Other");
        // Без клиента слать некуда, и о таком показе не помним.
        assert PhantomBoardArt.show(hero,"duel").isEmpty() && hero.packets==0;
        final Object old=new org.l2jmobius.gameserver.network.GameClient();hero.client=old;
        assert sent(hero)==2 && sent(hero)==0 && PhantomBoardArt.show(hero,"nothing").isEmpty();
        hero.client=new org.l2jmobius.gameserver.network.GameClient();assert sent(hero)==2 && sent(hero)==0;
        // Тот же клиент, другой персонаж.
        other.client=hero.client;assert sent(other)==2 && sent(other)==0;
        // Клиент спросит картинку сам — сервер её знает.
        assert org.l2jmobius.gameserver.data.sql.CrestTable.getInstance().getCrest(7)!=null;
    }
"""

ART_STUBS = r"""
//// data/L2HubBoardArt/index.txt
# last 8
duel 7 256 64 aa
duel 8 256 64 bb
//// data/L2HubBoardArt/7.dds
x
//// data/L2HubBoardArt/8.dds
y
//// org/l2jmobius/gameserver/config/ServerConfig.java
package org.l2jmobius.gameserver.config;
public class ServerConfig {public static int SERVER_ID=1;}
//// org/l2jmobius/gameserver/entity/clan/enums/CrestType.java
package org.l2jmobius.gameserver.entity.clan.enums;
public enum CrestType {PLEDGE}
//// org/l2jmobius/gameserver/entity/clan/Crest.java
package org.l2jmobius.gameserver.entity.clan;
public class Crest {public Crest(int id,byte[] data,org.l2jmobius.gameserver.entity.clan.enums.CrestType type){}}
//// org/l2jmobius/gameserver/data/sql/CrestTable.java
package org.l2jmobius.gameserver.data.sql;
public class CrestTable {private final java.util.Map<Integer,org.l2jmobius.gameserver.entity.clan.Crest> _crests=new java.util.HashMap<>();static final CrestTable ONE=new CrestTable();public static CrestTable getInstance(){return ONE;}public org.l2jmobius.gameserver.entity.clan.Crest getCrest(int id){return _crests.get(id);}}
//// org/l2jmobius/gameserver/network/serverpackets/PledgeCrest.java
package org.l2jmobius.gameserver.network.serverpackets;
public class PledgeCrest {public PledgeCrest(int id,byte[] data){assert data.length>0;}}
"""

STUBS = r"""
//// org/l2jmobius/gameserver/config/custom/CommunityBoardConfig.java
package org.l2jmobius.gameserver.config.custom;
public class CommunityBoardConfig {public static boolean COMMUNITYBOARD_ENABLE_GAZETTE=true,COMMUNITYBOARD_KARMA_DISABLED,COMMUNITYBOARD_PEACE_ONLY,COMMUNITYBOARD_COMBAT_DISABLED;}
//// org/l2jmobius/gameserver/handler/CommunityBoardHandler.java
package org.l2jmobius.gameserver.handler;
import org.l2jmobius.gameserver.entity.actor.Player;
public class CommunityBoardHandler {public static CommunityBoardHandler getInstance(){return new CommunityBoardHandler();}public void addBypass(Player p,String t,String b){}public void handleParseCommand(String c,Player p){}public static void separateAndSend(String h,Player p){}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBiography.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBiography {static boolean hidden(String n){return false;}static boolean hiddenText(String n){return false;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBoardPeople.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBoardPeople {static boolean shown(org.l2jmobius.gameserver.entity.actor.Player p){return p!=null;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBoardTown.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBoardTown {static boolean on(String k){return true;}static boolean buffer(){return true;}static boolean recent(){return true;}static boolean teleports(){return true;}static boolean autoPlay(){return true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomCraftChain.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomCraftChain {static boolean working(){return true;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBoardTest.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBoardTest {static void start(Object o){}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBoardLine.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBoardLine {static String text(Object p){return PhantomBoard.note("День мира 54");}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomEscrow.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomEscrow {record Deal(long id,int subject,String name,long total,java.util.Set<Integer> payers,long created,long expires){}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBounty.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBounty {static boolean on;static final java.util.List<PhantomEscrow.Deal> open=new java.util.ArrayList<>();static boolean enabled(){return on;}static PhantomBounty getInstance(){return new PhantomBounty();}java.util.List<PhantomEscrow.Deal> rewards(){return open;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomBountyBoard.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomBountyBoard {static final String COMMAND="_bbshubbounty";}
//// org/l2jmobius/gameserver/managers/phantom/PhantomEventBoard.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomEventBoard {record Near(String name,String title,boolean open,long at){}static Near near;static Near near(Object p){return near;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomCaravan.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomCaravan {record View(String from,String to,boolean road,long left,String driver){}static PhantomCaravan getInstance(){return new PhantomCaravan();}View view(Object p,long now){return null;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomCaravanCommand.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomCaravanCommand {static final String COMMAND="_bbshubcaravan";}
//// org/l2jmobius/gameserver/managers/phantom/PhantomConstaModel.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomConstaModel {static class Consta {int id;String leader;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomConsta.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
class PhantomConsta {static boolean enabled(){return false;}static PhantomConsta getInstance(){return new PhantomConsta();}Consta of(org.l2jmobius.gameserver.entity.actor.Player p){return null;}java.util.List<Consta> all(){return java.util.List.of();}static int freeLive(Consta c){return 0;}static String week(Consta c,long n){return "";}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomHunterClans.java
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.entity.clan.Clan;
class PhantomHunterClans {static final java.util.List<Clan> all=new java.util.ArrayList<>();static PhantomHunterClans getInstance(){return new PhantomHunterClans();}java.util.List<Clan> recruiting(){return all;}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomRequestStore.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomRequestStore {record Request(long id,int item,long amount,long price,int owner,String name,boolean open,long created,long expires,long got,int unpaid){long missing(){return amount-got;}}}
//// org/l2jmobius/gameserver/managers/phantom/PhantomRequests.java
package org.l2jmobius.gameserver.managers.phantom;
class PhantomRequests {static boolean on;static final java.util.List<PhantomRequestStore.Request> all=new java.util.ArrayList<>();static boolean enabled(){return on;}static PhantomRequests getInstance(){return new PhantomRequests();}java.util.List<PhantomRequestStore.Request> wanted(){return all;}}
"""


if __name__ == "__main__":
    unittest.main()
