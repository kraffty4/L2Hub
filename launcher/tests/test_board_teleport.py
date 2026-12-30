# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Телепорт Alt+B. Реальные места из модуля, настоящие сборщик и обе версии разметки."""
from pathlib import Path
import re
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
    return java + world.pages() + code("TeleportGates") + code("TeleportBook") + code("TeleportNames") + code("TeleportFrame") + other + code("TeleportPage", world.H5)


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
            for name in ("root", "neutral", "farm", "off", "english", "plain", "aden", "classic"):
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

    def test_places_and_territories(self):
        """Справочник доски содержит только земли с направлениями. Старые имена доступны в закладках."""
        table = source("TeleportGates")
        names = re.findall(r'Map.entry\("([^"]+)", new Name\("(\w+)", "([^"]+)", "(\w*)"\)\)', table)
        self.assertEqual(len(names), 204)
        lookup = {name: (land, title, former) for name, land, title, former in names}
        self.assertEqual(len(lookup), len(names))
        lands = re.findall(r'new Land\("(\w+)"', source("TeleportLands").split("List<Land> OLD")[0])
        self.assertEqual(lands, ["Gludio", "Dion", "Giran", "Innadril", "Oren", "Aden", "Goddard", "Rune", "Schuttgart"])
        self.assertEqual(set(lands), {r[1] for r in names})
        self.assertEqual(lookup["Neutral Zone"], ("Gludio", "Нейтральная Зона", "NeutralZone"))
        for label, home in (("The Village of Gludin", "Gludio"), ("Talking Island Village", "Gludio"),
                            ("Dark Elf Village", "Oren"), ("Elven Village", "Oren"), ("Orc Village", "Schuttgart"),
                            ("Dwarven Village", "Schuttgart"), ("Hunters Village", "Aden"), ("Kamael Village", "Aden")):
            self.assertEqual(lookup[label][0], home, label)
        self.assertEqual(lookup["Hunter's Village"], lookup["Hunters Village"])
        self.assertNotEqual(lookup["Tower of Insolence, 3rd Floor"], lookup["Tower of Insolence, 5th Floor"])
        self.assertEqual(lookup["Field of Silence"][0], "Innadril")
        self.assertEqual(lookup["Bee Hive"][1], "Пасека")
        for name, land, title, old in names:
            self.assertNotRegex(title, r'[A-Za-z<>&"]', name)
            self.assertTrue(not old or old in lands or old in source("TeleportLands"), old)

    def test_gate_payment_path(self):
        for cid in CHRONICLES:
            patches = list((ROOT / "patches" / cid).glob("0809-board-gatekeeper-places.patch"))
            self.assertEqual(len(patches), int(cid in CHRONICLES[:3]))
            if patches:
                patch = patches[0].read_text(encoding="utf-8")
                added = "\n".join(line[1:] for line in patch.splitlines() if line.startswith("+"))
                self.assertIn("spotTeleport(player, PhantomTeleportBook.gate(args, L2HUB_ENGLISH, player.isNoble()))", added)
                self.assertIn("spotTeleport(player, all.get(index).entry)", added)
                self.assertIn("args, player.isNoble());", added)
                self.assertIn("(destination == null) || !canUse(player)", added)
                self.assertEqual(added.count("player.teleToLocation("), 1)
                self.assertIn("player.teleToLocation(destination, 0)", added)
                self.assertEqual(added.count("destroyItemByItemId"), 1)
                self.assertIn("!player.destroyItemByItemId(ItemProcessType.FEE, CommunityBoardConfig.COMMUNITYBOARD_CURRENCY, price", added)
                after = "\n".join(line[1:] for line in patch.splitlines() if line.startswith(("+", " ")))
                self.assertLess(after.index("!player.destroyItemByItemId"), after.index("player.disableAllSkills()"))

    def test_status_checked_again_on_click(self):
        with tempfile.TemporaryDirectory() as tmp:
            java = stand(Path(tmp))
            old = "if (point.available(noble) && command("
            self.assertEqual(java.count(old), 1)
            with self.assertRaisesRegex(AssertionError, "changed status"):
                run_java(self, java.replace(old, "if (command("))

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
        return PhantomTeleportBook.open(rows, TOWNS, PhantomSpeech.en(), 12345, PhantomTeleportBook.Farm.ON, command.split(" "), false);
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
        Set<Integer> seen = new HashSet<>();
        var root = open(all, ROOT + " levels");
        for (var link : root.sections().getFirst().choices()) {
            String prefix = link.command();
            for (int page = 0; ; page++) {
                var result = open(all, prefix + " " + page);
                for (var stop : result.sections().getFirst().stops()) {
                    String command = stop.travel().command();
                    int id = Integer.parseInt(command.split(" ")[2]);
                    var spot = all.get(id);
                    assert seen.add(id) && command.equals(ROOT + " go " + id + " " + expected.get(id) + " " + page) : command;
                    assert stop.levels().equals(spot.min == spot.max ? "" + spot.min : spot.min + "-" + spot.max);
                    assert !stop.place().contains("№" + (id + 1)) : spot.name;
                }
                if (page + 1 == result.turn().pages()) break;
                assert page < 200;
            }
        }
        assert seen.equals(expected.keySet()) : cid;
    }
    static void checkPlaces() throws Exception {
        TeleporterData.data.load();
        var root = open(tiny, ROOT);
        var lands = root.sections().getFirst().choices();
        assert root.sections().size() == 1 && lands.size() == 3;
        assert lands.getFirst().command().equals(ROOT + " land Gludio 0");
        String start = save("root", ROOT, root);
        assert !start.contains("Нейтральная Зона") && !start.contains(NEUTRAL) && start.contains("12,345");
        assert start.contains(ROOT + " farm") && start.contains(ROOT + " levels") && start.contains(ROOT + " towns");
        var farm = open(tiny, ROOT + " farm");
        String both = save("farm", ROOT + " farm", farm);
        assert both.contains("_bbshubfarm spots recommended 0") && both.contains("_bbshubfarm spots adena 0");
        var disabled = PhantomTeleportBook.open(tiny, TOWNS, false, 0, PhantomTeleportBook.Farm.OFF, (ROOT + " farm").split(" "), false);
        String off = save("off", ROOT + " farm", disabled);
        assert !off.contains("_bbshubfarm spots") && off.replace("&nbsp;", " ").contains("Дополнительные фарм-споты");
        var neutral = open(tiny, NEUTRAL);
        assert neutral.equals(open(tiny, ROOT + " land Gludio 0"));
        assert neutral.equals(open(tiny, ROOT + " land Gludin 0"));
        assert neutral.equals(open(tiny, ROOT + " go 1 10 0 NeutralZone"));
        assert neutral.equals(open(tiny, ROOT + " land NeutralZone 999999999"));
        assert open(tiny, ROOT + " land bad 0").equals(root);
        assert open(tiny, ROOT + " land Hunters 0").equals(open(tiny, ROOT + " land Aden 0"));
        var first = neutral.sections().getFirst();
        var places = first.choices();
        assert first.stops().isEmpty() && places.size() == 4 : places;
        assert places.getFirst().command().endsWith("30006_NORMAL_0");
        assert places.get(1).name().equals("Деревня Глудин");
        assert places.get(2).name().equals("Нейтральная Зона");
        assert places.get(3).command().isEmpty() && places.get(3).name().endsWith("для дворян") : "closed button";
        String site = places.get(2).command();
        assert site.equals(ROOT + " gate Gludio 0 30134_NORMAL_0");
        var target = PhantomTeleportBook.gate(site.split(" "), false, false);
        assert target != null && target.getX() == -10612 && target.getY() == 75881 && target.getZ() == -3592;
        assert open(tiny, site).equals(neutral);
        String body = save("neutral", NEUTRAL, neutral);
        assert body.contains("Нейтральная Зона") && !body.contains("Ликантроп") && !body.contains("17-20") && !body.contains("NOBLES_ADENA");
        var noble = PhantomTeleportBook.open(tiny, TOWNS, false, 12345, PhantomTeleportBook.Farm.ON, NEUTRAL.split(" "), true);
        String restricted = noble.sections().getFirst().choices().getLast().command();
        assert restricted.endsWith("30059_NOBLES_ADENA_0");
        assert PhantomTeleportBook.gate(restricted.split(" "), false, true).getX() == -18415;
        assert PhantomTeleportBook.gate(restricted.split(" "), false, false) == null : "changed status";
        assert open(tiny, restricted).equals(neutral);
        for (String bad : List.of(site + " 99", site.replace("Gludio", "Giran"), site.replace(" gate ", " go "), site.replace(" 0 ", " 999999999 "),
                site.replace(" 0 ", " -1 "), site.replace(" 0 ", " 01 "), site.replace("30134", "99999"), site.replace("NORMAL", "OTHER"), site.replace(ROOT, "_bbshubfarm")))
            assert PhantomTeleportBook.gate(bad.split(" "), false, true) == null : bad;
        var second = open(tiny, ROOT + " land Aden 1");
        assert second.turn().page() == 1 && second.turn().pages() == 2;
        var cmd = second.sections().getFirst().choices().getFirst().command();
        assert open(tiny, cmd).equals(second);
        assert PhantomTeleportBook.gate(cmd.split(" "), false, false) != null;
        assert PhantomTeleportBook.gate(cmd.replace(" Aden 1 ", " Aden 0 ").split(" "), false, true) == null;
        save("aden", ROOT + " land Aden 1", second);
        String plain = OldPage.render(neutral, (name, action, width) -> PhantomBoardSheet.small(name, action, width), false);
        assert plain.replace("&nbsp;", " ").contains("для дворян") && !plain.contains("NOBLES_ADENA");
        java.nio.file.Files.writeString(DIR.resolve("plain"), PhantomTeleportFrame.render("", neutral.title(), plain, true));
        PhantomSpeech.english = true;
        String en = save("english", NEUTRAL, open(tiny, NEUTRAL));
        assert en.contains("Neutral Zone") && !en.contains("Lycanthrope") && !en.contains("Ликантроп") && !en.contains("NOBLES_ADENA");
        TeleporterData.data.getHolder(30134, "NORMAL").locations.clear();
        assert PhantomTeleportBook.gate(site.split(" "), false, true) == null : "stale entry";
        assert PhantomTeleportBook.gate(site.replace("30134", "30146").split(" "), false, false).getZ() == -3584;
        PhantomSpeech.english = false;
    }
    public static void main(String[] args) throws Exception {
        Stage.empty();
        var best = open(tiny, ROOT + " 10");
        assert best.sections().getFirst().stops().getFirst().travel().command().equals(ROOT + " go 1 10 0") : "chose wrong spot";
        assert open(tiny, ROOT + " go 1 10 0").equals(best);
        checkPlaces();
        PhantomSpeech.english = true;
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

class TeleporterData {
    static final TeleporterData data = new TeleporterData();
    static TeleporterData getInstance() { return data; }
    enum Kind { NORMAL, HUNTING, NOBLES_ADENA, NOBLES_TOKEN, OTHER }
    static class Stop extends Location {
        final String name;
        final int index;
        Stop(int index, String name, int x, int y, int z) {
            super(x, y, z);
            this.name = name;
            this.index = index;
        }
        String getName() { return name; }
        int getId() { return index; }
    }
    static class Holder {
        final Kind type;
        final List<Stop> locations = new ArrayList<>();
        Holder(Kind type) { this.type = type; }
        Kind getType() { return type; }
        boolean isNoblesse() { return type == Kind.NOBLES_ADENA || type == Kind.NOBLES_TOKEN; }
        List<Stop> getLocations() { return locations; }
    }
    final Map<String,Holder> lists = new HashMap<>();
    Holder getHolder(int npc, String list) { return lists.get(npc + "/" + list); }
    Stop add(int npc, Kind type, String name, int x, int y, int z) {
        Holder h = lists.computeIfAbsent(npc + "/" + type.name(), k -> new Holder(type));
        Stop stop = new Stop(h.locations.size(), name, x, y, z);
        h.locations.add(stop);
        return stop;
    }
    void load() {
        lists.clear();
        add(30006, Kind.NOBLES_ADENA, "The Town of Gludio", 0, 2, 3);
        add(30006, Kind.NORMAL, "The Town of Gludio", 1, 2, 3);
        add(30134, Kind.NORMAL, "Neutral Zone", -10612, 75881, -3592);
        add(30146, Kind.NORMAL, "Neutral Zone", -10612, 75881, -3584);
        add(30059, Kind.NOBLES_ADENA, "The Center of the Neutral Zone", -18415, 85624, -3680);
        add(30059, Kind.NOBLES_TOKEN, "The Center of the Neutral Zone", -18415, 85624, -3680);
        add(30006, Kind.NORMAL, "The Village of Gludin", 2, 3, 4);
        add(30006, Kind.NORMAL, "Hunters Village", 5, 6, 7);
        add(30006, Kind.NORMAL, "Hunter's Village", 5, 6, 8);
        add(30006, Kind.HUNTING, "The Town of Giran", 8, 9, 10);
        add(30006, Kind.OTHER, "Orc Village", 10, 20, 30);
        add(30006, Kind.NORMAL, "Unknown place", 40, 50, 60);
        add(99999, Kind.NORMAL, "Dwarven Village", 50, 60, 70);
        int floor = 1;
        for (String name : List.of("Town of Aden", "Tower of Insolence", "Plains of Glory", "Anghel Waterfall", "Blazing Swamp", "Fields of Massacre",
                "War-Torn Plains", "The Giant's Cave Lower Layer", "The Giant's Cave Upper Layer", "Enchanted Valley, Southern Region", "Seal of Shilen"))
            add(30080, Kind.NORMAL, name, 41, 52, floor++);
    }
}
"""
