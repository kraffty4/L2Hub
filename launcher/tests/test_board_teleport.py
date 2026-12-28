# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Телепорт Alt+B. Реальные места из модуля, настоящие сборщик и обе версии разметки."""
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

if __package__:
    from . import board_lands_world as world
    from .board_client import Page, check
    from .test_hunter_market_chat import ROOT, run_java, source
else:
    import board_lands_world as world
    from board_client import Page, check
    from test_hunter_market_chat import ROOT, run_java, source

CHRONICLES = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def code(name, cid="core"):
    return world.nested(source(name, cid)).replace("public final class", "final class")


def destinations(cid):
    """Имена, ID и старый выбор самого населённого места из тёзок, начиная с первого."""
    path = ROOT / "phantoms" / cid / "dist/game/data/L2HubHuntSpots.xml"
    rows = list(ET.parse(path).iter("spot"))
    best = {}
    for i, spot in enumerate(rows):
        level = int(spot.get("level"))
        band = min(80, max(1, level // 10 * 10))
        key = band, spot.get("name"), spot.get("min"), spot.get("max")
        if key not in best or int(spot.get("mobs")) > int(rows[best[key]].get("mobs")):
            best[key] = i
    expected = {index: key[0] for key, index in best.items()}
    for i, spot in enumerate(rows):
        yield "\t".join([spot.get(k) for k in ("name", "region", "min", "max", "level", "mobs")] + [str(expected.get(i, 0))])


def stand(folder):
    other = code("TeleportPage").replace("PhantomTeleportPage", "OldPage")
    java = world.IMPORTS + MAIN.replace("FOLDER", folder.as_posix()) + world.MAIN[world.MAIN.index("class Stage {"):]
    return java + world.pages() + code("TeleportBook") + code("TeleportNames") + code("TeleportFrame") + other + code("TeleportPage", world.H5)


def screen(test, html):
    test.assertLess(len(html.encode("utf-16le")) // 2, 16250)
    test.assertEqual(check(html, tall=True), [])
    controls = [op for op in Page(html).ops if op[0] == "button"]
    for i, (_, x, y, w, h, label, _) in enumerate(controls):
        if label in ("Увеличенные споты", "Усиленные: адена x2", "Нейтральная Зона"):
            test.assertLessEqual(y + h, 455, label)
        for _, x1, y1, w1, h1, label1, _ in controls[:i]:
            test.assertTrue(x + w <= x1 or x1 + w1 <= x or y + h <= y1 or y1 + h1 <= y, (label, label1))


class BoardTeleportTest(unittest.TestCase):
    def test_destinations_and_pages(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            for cid in CHRONICLES[:3]:
                (folder / cid).write_text("\n".join(destinations(cid)), encoding="utf-8")
            run_java(self, stand(folder))
            for name in ("root", "neutral", "off", "english", "classic"):
                screen(self, (folder / name).read_text(encoding="utf-8"))

    def test_smaller_twin_changes_the_destination(self):
        """Поломка в сравнении населённости меняет номер точки, хотя кнопка выглядит так же."""
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            java = stand(folder)
            old = "spot.mobs > all.get(old).mobs"
            self.assertEqual(java.count(old), 1)
            with self.assertRaisesRegex(AssertionError, "chose wrong spot"):
                run_java(self, java.replace(old, old.replace(">", "<")))

    def test_handlers_and_switches(self):
        for cid in CHRONICLES:
            patch = (ROOT / "patches" / cid / "0805-teleport-lands.patch").read_text(encoding="utf-8")
            added = "\n".join(line[1:] for line in patch.splitlines() if line.startswith("+"))
            self.assertIn('command.equals("_bbstop;gatekeeper/main.html")', added)
            self.assertNotIn("destroyItem", added)
            self.assertEqual("PhantomTeleportBook.open(" in added, cid in CHRONICLES[:3])
            self.assertEqual("PhantomTeleportBook.towns(" in added, cid in CHRONICLES[3:])
            self.assertEqual("L2HubX10Config.FARM_SPOTS" in added, cid == world.H5)
            if cid == "epilogue":
                for flag, cmd in (("Enabled", "COLORS"), ("InventoryExpansionEnabled", "INVENTORY"),
                                  ("CarryWeightExpansionEnabled", "WEIGHT")):
                    self.assertRegex(added, rf'getBoolean\("{flag}", true\)\)\s*\{{\s*worldRow\(sb, [^\n]+, {cmd},')


MAIN = r"""
class Check {
    static final java.nio.file.Path DIR = java.nio.file.Path.of("FOLDER");
    static final String TOWNS = "<button value=\"Giran\" action=\"bypass _bbsteleport;Giran\">" +
        "<button value=\"Gludio\" action=\"bypass _bbsteleport;Gludio\">" +
        "<button value=\"Gludin\" action=\"bypass _bbsteleport;Gludin\">";
    static final String ROOT = "_bbshubspots";
    static final String NEUTRAL = ROOT + " land NeutralZone 0";
    static final List<HuntSpotData.HuntSpot> tiny = List.of(
        new HuntSpotData.HuntSpot("Lycanthrope", "NeutralZone", 17, 20, 18, 6),
        new HuntSpotData.HuntSpot("Lycanthrope", "NeutralZone", 17, 20, 18, 9),
        new HuntSpotData.HuntSpot("Lycanthrope", "NeutralZone", 17, 20, 18, 9));
    static PhantomTeleportBook.Page open(List<HuntSpotData.HuntSpot> rows, String command) {
        return PhantomTeleportBook.open(rows, TOWNS, PhantomSpeech.en(), 12345, PhantomTeleportBook.Farm.ON, command.split(" "));
    }
    static String save(String file, String command, PhantomTeleportBook.Page page) throws Exception {
        String html = PhantomBoard.wrap(Player.me, command, page.title(), PhantomTeleportPage.render(page));
        java.nio.file.Files.writeString(DIR.resolve(file), html);
        return html;
    }
    static void walk(String cid) throws Exception {
        List<HuntSpotData.HuntSpot> all = new ArrayList<>();
        Map<Integer,Integer> expected = new HashMap<>();
        for (String line : java.nio.file.Files.readAllLines(DIR.resolve(cid))) {
            String[] a = line.split("\t");
            int band = Integer.parseInt(a[6]);
            if (band > 0) expected.put(all.size(), band);
            all.add(new HuntSpotData.HuntSpot(a[0], a[1], Integer.parseInt(a[2]), Integer.parseInt(a[3]),
                Integer.parseInt(a[4]), Integer.parseInt(a[5])));
        }
        for (boolean land : List.of(true, false)) {
            Set<Integer> seen = new HashSet<>();
            var root = open(all, land ? ROOT : ROOT + " levels");
            var links = root.sections().getLast().choices();
            if (land) assert links.stream().anyMatch(link -> link.command().equals(NEUTRAL));
            for (var link : links) {
                String prefix = land ? link.command().replaceFirst(" 0$", "") : link.command();
                for (int page = 0; ; page++) {
                    var result = open(all, prefix + " " + page);
                    for (var stop : result.sections().getFirst().stops()) {
                        if (stop.levels().isEmpty()) continue;
                        String command = stop.travel().command();
                        int id = Integer.parseInt(command.split(" ")[2]);
                        var spot = all.get(id);
                        assert seen.add(id) && command.equals(ROOT + " go " + id + " " + expected.get(id) + " " + page
                            + (land ? " " + spot.region : "")) : command;
                        assert !land || prefix.equals(ROOT + " land " + spot.region);
                        assert stop.levels().equals(spot.min == spot.max ? "" + spot.min : spot.min + "-" + spot.max);
                        assert !stop.place().contains("№" + (id + 1)) : spot.name;
                    }
                    if (page + 1 == result.turn().pages()) break;
                    assert page < 200;
                }
            }
            assert seen.equals(expected.keySet()) : cid;
        }
    }
    public static void main(String[] args) throws Exception {
        Stage.empty();
        var neutral = open(tiny, NEUTRAL);
        var stops = neutral.sections().getFirst().stops();
        String go = ROOT + " go 1 10 0 NeutralZone";
        assert stops.size() == 1 && stops.getFirst().travel().command().equals(go) : "chose wrong spot";
        assert open(tiny, go).equals(neutral);
        assert open(tiny, ROOT + " land NeutralZone 999999999").equals(neutral);
        assert open(tiny, ROOT + " land bad 0").equals(open(tiny, ROOT));
        assert open(tiny, ROOT + " 10").sections().getFirst().stops().getFirst().travel().command().equals(ROOT + " go 1 10 0");
        String root = save("root", ROOT, open(tiny, ROOT));
        assert root.contains("Нейтральная Зона") && root.contains(NEUTRAL) && root.contains("12,345");
        assert root.indexOf("Увеличенные споты") < root.indexOf(NEUTRAL);
        assert root.contains("_bbshubfarm spots recommended 0") && root.contains("_bbshubfarm spots adena 0");
        String body = save("neutral", NEUTRAL, neutral);
        assert body.contains("Ликантроп") && body.contains("17-20") && body.contains(go);
        var disabled = PhantomTeleportBook.open(tiny, TOWNS, false, 0, PhantomTeleportBook.Farm.OFF, ROOT.split(" "));
        String off = save("off", ROOT, disabled);
        assert !off.contains("_bbshubfarm spots") && off.replace("&nbsp;", " ").contains("Дополнительные фарм-споты");
        PhantomSpeech.english = true;
        String en = save("english", NEUTRAL, open(tiny, NEUTRAL));
        assert en.contains("Neutral Zone") && en.contains("Lycanthrope") && !en.contains("Ликантроп");
        var towns = PhantomTeleportBook.towns(TOWNS, true, 0);
        assert towns.sections().size() == 2 && towns.sections().getFirst().choices().size() == 2;
        String old = OldPage.render(towns, (name, cmd, w) -> PhantomBoardSheet.small(name, cmd, w), true);
        String classic = PhantomTeleportFrame.render("", towns.title(), old, false);
        assert classic.contains("_bbsteleport;Gludio") && classic.contains("_bbsteleport;Gludin") &&
            classic.contains("_bbsteleport;Giran") && !classic.contains("_bbshubspots") && !classic.contains("_bbshubfarm");
        java.nio.file.Files.writeString(DIR.resolve("classic"), classic);
        PhantomSpeech.english = false;
        assert PhantomTeleportFrame.place("Жук Шахт · Мифриловый Рудник, восточный вход").replace("&nbsp;", " ").equals("Жук Шахт<br1>Мифриловый Рудник, восточный вход");
        assert PhantomTeleportFrame.place("Глаз · Заброшенный Угольный Рудник · северо-запад").replace("&nbsp;", " ").equals("Глаз · Заброшенный Угольный Рудник<br1>северо-запад");
        assert PhantomTeleportFrame.place("Страж · Языческий Храм").replace("&nbsp;", " ").equals("Страж · Языческий Храм");
        assert PhantomTeleportNames.place("Bee Hive", "", 0, false, true).equals("Пасека");
        assert PhantomTeleportNames.place("Arachnid Tracker · Neutral Zone", "Нейтральная Зона", 1, false, true).equals("Арахнид Охотник");
        assert PhantomTeleportNames.place("Lycanthrope · восток", "", 0, true, false).endsWith("east");
        assert PhantomTeleportNames.place("Chapel Guard · Pagan Temple · север", "", 0, false, true).equals("Страж Часовни · Языческий Храм · север");
        assert PhantomTeleportNames.place("Maluk · Dragon Valley · запад", "", 0, true, false).equals("Maluk · Dragon Valley · west");
        for (String cid : List.of("ct26_highfive", "interlude", "epilogue")) walk(cid);
    }
}
"""
