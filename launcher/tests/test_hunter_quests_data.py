# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Данные настоящих квестов (tools/hunter_quests.py, раздел 4.252): что вынул генератор и какие ссылки жмёт пешка на настоящих страницах High Five.

Сценарии и html берутся из исходников Mobius на этой машине; L2HUB_H5_DATA — путь к их dist/game/data. Без них проверяется только готовый файл.
"""
import importlib.util
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

try:
    from .test_map_regions import cuts, owners, regions, tile
except ImportError:
    from test_map_regions import cuts, owners, regions, tile

ROOT = Path(__file__).resolve().parents[2]
FILE = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubHunterQuests.xml"
DATA = Path(os.environ.get("L2HUB_H5_DATA", ROOT / "servers/ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data"))
SRC = DATA.parents[2]
SPEC = importlib.util.spec_from_file_location("hunter_quests", ROOT / "tools/hunter_quests.py")
tool = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(tool)


def run(test, check, quests, module=("PhantomQuestTalk", "PhantomRealQuestModel"), more=None):
    """Собрать малый мир с классами модуля и сценариями квестов и выполнить проверку Check."""
    if not (DATA / "scripts/quests").is_dir() or not (SRC / "java").is_dir():
        test.skipTest("задайте L2HUB_H5_DATA — dist/game/data исходников High Five")
    try:
        javac = tool.tool("javac")
    except SystemExit:
        test.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
    with tempfile.TemporaryDirectory() as tmp:
        files = tool.world(tmp, SRC, module, {tool.GAME + "managers/phantom/Check.java": check, **(more or {})})
        classes = tool.build(tmp, [f for f in files if f.suffix == ".java"])
        scripts = [str(DATA / "scripts/quests" / q / (q + ".java")) for q in quests]
        built = scripts and subprocess.run([javac, "-proc:none", "-nowarn", "-encoding", "UTF-8", "-cp", str(classes), "-sourcepath", str(DATA / "scripts"), "-d", str(classes), *scripts], capture_output=True, encoding="utf-8", errors="replace")
        if scripts:
            test.assertEqual(built.returncode, 0, built.stderr)
        result = subprocess.run([tool.tool("java"), "-ea", "-Dfile.encoding=UTF-8", "-cp", str(classes), "org.l2jmobius.gameserver.managers.phantom.Check", str(DATA / "scripts/quests"), str(FILE), tmp],
                                capture_output=True, encoding="utf-8", errors="replace", timeout=60)
        test.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return result.stdout


def villagers():
    """Где стоят NPC квестов: {номер: (x, y, z)}, первая точка."""
    at = {}
    for f in sorted((DATA / "spawns").rglob("*.xml")):
        for npc in re.findall(r"<npc\s+([^>]*)>", f.read_text(encoding="utf-8", errors="replace")):
            a = dict(re.findall(r'(\w+)="([^"]*)"', npc))
            if "x" in a and a.get("id", "").isdigit() and 30000 <= int(a["id"]) < 36000:
                at.setdefault(int(a["id"]), tuple(int(a[k]) for k in "xyz"))
    return dict(sorted(at.items()))


def geography(test):
    """Споты охотников, спавны и города датапака файлами для стенда. У спавна по территории здесь взят её центр, на сервере — своя точка. Город точки — куда сервер вернёт свитком: по зоне возврата, без неё по клетке."""
    spawns = DATA / "spawns"
    if not spawns.is_dir():
        test.skipTest("задайте L2HUB_H5_DATA — dist/game/data исходников High Five")
    rows = []
    for f in sorted(spawns.rglob("*.xml")):
        for spawn in re.findall(r"<spawn\b.*?</spawn>", f.read_text(encoding="utf-8", errors="replace"), re.S):
            nodes = [tuple(map(int, n)) for n in re.findall(r'<node[^>]*x="(-?\d+)"[^>]*y="(-?\d+)"', spawn)]
            floor = re.search(r'minZ="(-?\d+)"[^>]*maxZ="(-?\d+)"', spawn)
            center = nodes and (sum(x for x, _ in nodes) // len(nodes), sum(y for _, y in nodes) // len(nodes), sum(map(int, floor.groups())) // 2 if floor else 0)
            for npc in re.findall(r"<npc\s+([^>]*)>", spawn):
                a = dict(re.findall(r'(\w+)="([^"]*)"', npc))
                at = tuple(int(a[k]) for k in "xyz") if "x" in a else center
                if at and a.get("id", "").isdigit():
                    rows += [f"{a['id']} {at[0]} {at[1]} {at[2]}"] * int(a.get("count", 1))
    found = regions(DATA, cuts("ct26_highfive"))
    towns = {t: found[name][0] for t, name in owners(found).items()}
    zones = []
    for f in (DATA / "zones").rglob("*.xml"):
        for z in ET.parse(f).getroot().iter("zone"):
            if z.get("type") == "RespawnZone":
                zones.append((int(z.get("minZ")), int(z.get("maxZ")), [(int(n.get("X")), int(n.get("Y"))) for n in z.iter("node")], {r.get("name"): r.get("point") for r in z.iter("race")}))

    def inside(nodes, x, y):
        if len(nodes) == 2:
            return min(n[0] for n in nodes) <= x <= max(n[0] for n in nodes) and min(n[1] for n in nodes) <= y <= max(n[1] for n in nodes)
        return sum((b > y) != (d > y) and x < (c - a) * (y - b) / (d - b) + a for (a, b), (c, d) in zip(nodes, nodes[-1:] + nodes[:-1])) % 2 == 1

    def town(x, y, z):
        points = next((set(races.values()) for low, high, nodes, races in zones if low <= z <= high and inside(nodes, x, y)), set())
        return towns.get(tile(*(found[min(points)][1][:2] if len(points) == 1 else (x, y))), 0)
    spots = [f"{s.get('min')} {s.get('max')} {s.get('x')} {s.get('y')} {s.get('z')} {s.get('radius')} {town(*(int(s.get(k)) for k in 'xyz'))} {s.get('name')}" for s in ET.parse(FILE.with_name("L2HubHuntSpots.xml")).getroot().iter("spot")]
    people = [f"{n} {town(*at)}" for n, at in villagers().items()]
    quote = lambda lines: "\n".join(lines) + "\n"
    tiles = [f"{x} {y} {loc}" for (x, y), loc in sorted(towns.items())]
    return {"spawns.txt": quote(rows), "spots.txt": quote(spots), "towns.txt": quote(people), "tiles.txt": quote(tiles),
            "zones.txt": quote(f"{low} {high} {','.join(f'{x}:{y}' for x, y in nodes)} {','.join(f'{r}:{p}' for r, p in races.items())}" for low, high, nodes, races in zones),
            "regions.txt": quote(f"{name} {home[0]} {home[1]} {home[2]}" for name, (_, home, _) in found.items() if home)}


class HunterQuestsDataTest(unittest.TestCase):
    def setUp(self):
        self.root = ET.parse(FILE).getroot()
        self.quests = {int(q.get("id")): q for q in self.root.iter("quest")}
        self.refused = {int(q.get("id")): q.get("why") for q in self.root.iter("refused")}

    def steps(self, number):
        return [(int(s.get("npc") or 0), s.get("mobs") or "", int(s.get("count") or 0)) for s in self.quests[number].iter("step")]

    def test_clear_talks(self):
        """clear — доказано, что решать за хозяина нечего. Где награда на выбор или те же трофеи берёт другой NPC, отметки быть не может."""
        doubts = {(q.get("id"), i) for q in ET.parse(FILE).getroot().iter("quest") for i, step in enumerate(q.iter("step")) if step.get("npc") and not step.get("clear")}
        self.assertEqual({q for q, _ in doubts}, {"2", "107", "259", "280", "281", "292", "296", "317", "325", "347", "385", "644"})
        self.assertLessEqual({("259", 2), ("280", 3), ("281", 2), ("347", 6)}, doubts)

    def test_by_hand(self):
        """Сверено с Java и html вручную."""
        self.assertEqual([npc for npc, _, _ in self.steps(1)], [30048, 30006, 30048, 30033, 30048])
        # Полная ветка с серьгой, а не «забудь Гринис».
        self.assertEqual([npc for npc, _, _ in self.steps(2)], [30223, 30146, 30150, 30223, 30157, 30223])
        self.assertEqual(self.quests[2].get("who"), "0,10,18,25")
        self.assertEqual(sorted(npc for npc, _, _ in self.steps(4)[1:-1]), [30559, 30560, 30562, 30566, 30585, 30587])
        self.assertEqual((self.steps(4)[0][0], self.steps(4)[-1][0], self.quests[4].get("who")), (30578, 30578, "44,49"))
        self.assertEqual([npc for npc, _, _ in self.steps(174)], [32173, 32170, 32173, 32167, 32173])
        self.assertEqual(self.steps(169), [(30145, "", 0), (0, "20025,20105", 0), (0, "20025,20105", 12), (30145, "", 0)])
        for number, level, exit_, pack in ((257, "6", "30039-05.html", 10), (260, "6", "30221-07.html", 10), (292, "5", "30532-06.html", 0)):
            q = self.quests[number]
            self.assertEqual((q.get("level"), q.get("once"), q.get("exits")), (level, "false", exit_), number)
            self.assertEqual(self.steps(number)[1][2], pack, number)
        # Трофеи у каждого моба свои, а надбавка за десять любых; контракт Q292 падает с любого из пяти гоблинов.
        bones = list(self.quests[325].iter("step"))[2]
        self.assertEqual((bones.get("count"), bones.get("items")), ("10", "1350,1351,1352,1354,1355,1356,1357"))
        self.assertLessEqual({"20026", "20035", "20045", "20051", "20457"}, set(bones.get("mobs").split(",")))
        self.assertEqual([(s.get("at"), s.get("mobs")) for s in self.quests[292].iter("step")][1:], [("1/0", "20322,20323,20324,20327,20528"), ("2/0 1487", None)])
        # Дальше деревни: Алтран — в Глудио, Андриас — в пятнадцати тысячах от деревни тёмных.
        for number in (101, 166):
            self.assertIn("пешком далеко", self.refused[number])
        # Ради пета: вещь у ближнего торговца, билет менеджеру петов — как в его коде.
        for number, kind, needs, shop, ticket, pet, change in ((42, "fighter", 291, 30060, 7583, 6648, 2), (44, "mage", 168, 30321, 7585, 6650, 1)):
            q = self.quests[number]
            self.assertEqual([q.get(k) for k in ("for", "needs", "shop", "ticket", "pet", "change")], [kind, str(needs), str(shop), str(ticket), str(pet), f"exchange {change}"])
            manager = SRC / "java/org/l2jmobius/gameserver/entity/actor/instance/PetManager.java"
            if manager.is_file():
                self.assertRegex(manager.read_text(encoding="utf-8"), rf"case {change}:\s*\{{\s*exchange\(player, {ticket}, {pet}\);")
        for number in (62, 118, 179, 634):
            self.assertIn(number, self.refused)

    def test_file(self):
        """Каждая раса начинает с разговоров в своей деревне; у каждого шага есть с кем говорить или кого бить; ссылки-выходы в дороге не жмут."""
        talks = [q for q in self.quests.values() if all(s.get("npc") for s in q.iter("step"))]
        self.assertGreaterEqual(len(self.quests), 60)
        for fighter in ("0", "18", "31", "44", "53", "123"):
            self.assertTrue([q for q in talks if q.get("who").split(",")[0] == fighter or fighter == "0" and q.get("id") == "1"], fighter)
        for number, q in self.quests.items():
            self.assertNotIn(number, self.refused)
            self.assertTrue(all(bool(s.get("npc")) != bool(s.get("mobs")) for s in q.iter("step")), number)
            self.assertLessEqual(int(q.get("leg")), tool.LEG)
            self.assertFalse(set((q.get("exits") or "").split(";")) & set((q.get("costly") or "").split(";")) - {""}, number)

    def test_generator(self):
        """Тот же вход — те же байты. Все сто квестов генератор проходит полминуты, здесь — часть."""
        if not (DATA / "scripts/quests").is_dir() or not (SRC / "java").is_dir():
            self.skipTest("задайте L2HUB_H5_DATA — dist/game/data исходников High Five")
        some = {1, 2, 4, 101, 107, 166, 169, 174, 257, 274, 292, 325}
        text, _ = tool.generate(SRC, some)
        file = FILE.read_bytes().decode("utf-8")
        self.assertNotIn("\r", file)
        for number in sorted(some):
            block = re.compile(r'\t<quest id="%d" .*?\n\t</quest>\n|\t<refused id="%d" [^\n]*\n' % (number, number), re.S)
            self.assertEqual(block.search(text)[0], block.search(file)[0], number)

    def test_links(self):
        run(self, LINKS, ["Q00002_WhatWomenWant", "Q00107_MercilessPunishment", "Q00167_DwarvenKinship", "Q00257_TheGuardIsBusy", "Q00265_BondsOfSlavery", "Q00273_InvadersOfTheHolyLand", "Q00292_BrigandsSweep", "Q00317_CatchTheWind", "Q00347_GoGetTheCalculator"])

    def test_places(self):
        """Споты охотников против настоящих спавнов."""
        run(self, PLACES, [], more=geography(self))

    def test_steps(self):
        run(self, STEPS, [])


HEAD = r"""
package org.l2jmobius.gameserver.managers.phantom;
import java.io.File;
import java.nio.file.Path;
import java.util.*;
import org.l2jmobius.gameserver.entity.actor.*;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.*;
import org.l2jmobius.gameserver.mechanics.script.*;
"""

LINKS = HEAD + r"""
public class Check {
    static Map<Integer, PhantomRealQuestModel.Quest> rules;
    static org.l2jmobius.gameserver.mechanics.script.Quest script; static PhantomRealQuestModel.Quest rule; static Player p;
    static void take(String name, int level, int classId) throws Exception {
        org.l2jmobius.gameserver.mechanics.script.Quest.DB.clear();
        script = (org.l2jmobius.gameserver.mechanics.script.Quest) Class.forName("quests." + name + "." + name).getConstructor().newInstance();
        ScriptManager.SCRIPTS.put(name, script);
        // Q167 в данные не попал (дорога через полмира): правил у него нет, жмёт по порядку.
        rule = rules.getOrDefault(script.getId(), new PhantomRealQuestModel.Quest(script.getId(), name, "", 1, 0, true, Set.of(classId), 0, List.of(), Map.of(), Set.of(), Set.of(), null));
        p = new Player(level, classId);
    }
    static boolean talk(int npc) { return PhantomQuestTalk.converse(script, new Npc(npc), p, new Dialog(rule, false)); }
    static boolean leave(int npc) { return PhantomQuestTalk.converse(script, new Npc(npc), p, new Dialog(rule, true)); }
    static boolean on() { final QuestState q = script.getQuestState(p, false); return q != null && q.isStarted(); }
    static long adena() { return p.getAdena(); }
    public static void main(String[] args) throws Exception {
        org.l2jmobius.gameserver.mechanics.script.Quest.pages = Path.of(args[0]); rules = PhantomRealQuestModel.read(new File(args[1]));
        final var guide = new ai.others.NewbieGuide.NewbieGuide(); ScriptManager.SCRIPTS.put(guide.getName(), guide);
        final var shots = new quests.Dummy.Q00057_NewbieShots(); ScriptManager.SCRIPTS.put(shots.getName(), shots);

        // Пустая сумка у заказчика не бросает квест, хотя «бросить» — первая ссылка на странице; набрал — сдаёт и закрывает.
        for (Object[] row : new Object[][] { { "Q00292_BrigandsSweep", 53, 30532, 1483 }, { "Q00265_BondsOfSlavery", 31, 30357, 1368 }, { "Q00273_InvadersOfTheHolyLand", 44, 30566, 1475 }, { "Q00257_TheGuardIsBusy", 0, 30039, 1085 } }) {
            final int npc = (Integer) row[2];
            take((String) row[0], 8, (Integer) row[1]);
            assert talk(npc) && on() : row[0] + " берётся";
            for (int i = 0; i < 3; i++) assert !talk(npc) && on() : row[0] + " пустая сумка";
            p.bag.put((Integer) row[3], 10L);
            assert talk(npc) && adena() >= 500 : row[0] + " надбавка " + adena();
            take((String) row[0], 8, (Integer) row[1]); talk(npc); assert leave(npc) && !on() : row[0] + " бросает, когда за этим пришёл";
        }
        // Осколков мало — рано, но и с ними не бросает.
        take("Q00317_CatchTheWind", 18, 0); assert talk(30361) && on() && !talk(30361) && on();

        // «Бросить за 200 аден» — первая ссылка дважды, а квест стоит меча.
        take("Q00107_MercilessPunishment", 10, 44); assert talk(30568) && on();
        script.getQuestState(p, false).setCond(3); p.bag.put(1557, 1L); assert talk(30568) && on() && script.getQuestState(p, false).getCond() == 4 && adena() == 0;
        script.getQuestState(p, false).setCond(5); p.bag.put(1556, 1L); assert talk(30568) && on() && script.getQuestState(p, false).getCond() == 6 && adena() == 0;

        // Первая ссылка ведёт в тупик: начинает разговор заново и берёт следующую. Без подсказки из данных — тоже.
        for (boolean hint : new boolean[] { true, false }) {
            take("Q00347_GoGetTheCalculator", 12, 53);
            if (!hint) rule = new PhantomRealQuestModel.Quest(347, rule.script(), "", 12, 0, false, rule.who(), 0, rule.steps(), Map.of(), rule.exits(), rule.costly(), null);
            assert talk(30526) && on() : "тупик, подсказка " + hint;
        }

        // Полная ветка с серьгой.
        take("Q00002_WhatWomenWant", 2, 18);
        for (int npc : new int[] { 30223, 30146, 30150, 30223, 30157, 30223 }) assert talk(npc) : npc;
        assert !on() && script.getQuestState(p, false).isCompleted() && p.bag.containsKey(113) && !talk(30223) : p.bag;
        // Выгодная ссылка — первая: 2000 и 20000 аден, а не 15000.
        take("Q00167_DwarvenKinship", 15, 31);
        for (int npc : new int[] { 30350, 30255, 30210 }) assert talk(npc) : npc;
        assert adena() == 22000 : adena();
    }
}
"""

PLACES = HEAD + r"""
import java.nio.file.Files;
public class Check {
    public static void main(String[] args) throws Exception {
        final Map<Integer, List<Point>> spawns = new HashMap<>();
        for (String row : Files.readAllLines(Path.of(args[2], "spawns.txt"))) { final String[] r = row.split(" "); spawns.computeIfAbsent(Integer.parseInt(r[0]), id -> new ArrayList<>()).add(new Point(Integer.parseInt(r[1]), Integer.parseInt(r[2]), Integer.parseInt(r[3]))); }
        final List<Place> spots = new ArrayList<>();
        for (String row : Files.readAllLines(Path.of(args[2], "spots.txt"))) { final String[] r = row.split(" ", 8); spots.add(new Place(r[7], Integer.parseInt(r[0]), Integer.parseInt(r[1]), Integer.parseInt(r[2]), Integer.parseInt(r[3]), Integer.parseInt(r[4]), Integer.parseInt(r[5]), Integer.parseInt(r[6]))); }
        final Map<Integer, Integer> towns = new HashMap<>(); for (String row : Files.readAllLines(Path.of(args[2], "towns.txt"))) { final String[] r = row.split(" "); towns.put(Integer.parseInt(r[0]), Integer.parseInt(r[1])); }
        final Map<Integer, Integer> places = new TreeMap<>(); final Set<Integer> none = new TreeSet<>();
        for (PhantomRealQuestModel.Quest q : PhantomRealQuestModel.read(new File(args[1])).values()) if (!q.talks()) { final int n = PhantomRealQuestModel.places(q, spots, id -> spawns.getOrDefault(id, List.of()), id -> towns.getOrDefault(id, -1)).stream().mapToInt(Set::size).filter(size -> size > 0).min().orElse(0); places.put(q.id(), n); if (n == 0) none.add(q.id()); }
        // Мобы на весь мир — по штуке, мимо спотов или не по уровню: такие квесты не предлагать, иначе пешка возьмёт и не встретит ни одного. 283 и 286 — на востоке острова Душ, 306 — в подземелье, откуда возвращают по зоне, 175 и 277 — чуть ниже уровня квеста.
        assert none.equals(Set.of(105, 107, 159, 291, 303, 341, 385, 644)) : none + " " + places;
        for (int id : new int[] { 154, 165, 169, 257, 260, 265, 271, 272, 273, 281 }) assert places.get(id) >= 3 : id + " " + places;
        // Один и тот же моб дважды не считается местом: радиус, уровень и этаж.
        final var orcs = PhantomRealQuestModel.read(new File(args[1])).get(260);
        final List<Point> three = List.of(new Point(0, 0, 0), new Point(100, 0, 0), new Point(0, 500, 0));
        assert PhantomRealQuestModel.places(orcs, List.of(new Place("здесь", 6, 8, 0, 0, 0, 100, 7)), id -> id == 20468 ? three : List.of(), id -> 7).get(1).size() == 1;
        for (Place bad : List.of(new Place("рано", 11, 14, 0, 0, 0, 900, 7), new Place("перерос", 1, 2, 0, 0, 0, 900, 7), new Place("далеко", 6, 8, 900, 0, 0, 600, 7), new Place("этаж", 6, 8, 0, 0, 900, 900, 7), new Place("чужой город", 6, 8, 0, 0, 0, 900, 8))) assert PhantomRealQuestModel.places(orcs, List.of(bad), id -> id == 20468 ? three : List.of(), id -> 7).isEmpty() : bad;
        // Ниже уровня квеста — только когда на его уровне места нет, и не ниже, чем пешке ещё идёт опыт.
        final Place lower = new Place("чуть ниже", 2, 3, 0, 0, 0, 900, 7), equal = new Place("по уровню", 5, 7, 0, 0, 0, 900, 7);
        assert PhantomRealQuestModel.places(orcs, List.of(lower), id -> id == 20468 ? three : List.of(), id -> 7).get(1).equals(Set.of(lower)) && PhantomRealQuestModel.places(orcs, List.of(lower, equal), id -> id == 20468 ? three : List.of(), id -> 7).get(1).equals(Set.of(equal)) : orcs.level();
        System.out.println(places + " без места " + none);
    }
}
"""

STEPS = HEAD + r"""
public class Check {
    static int step(PhantomRealQuestModel.Quest q, String at, long... bag) { return PhantomRealQuestModel.step(q, at, id -> { for (int i = 0; i < bag.length; i += 2) if (bag[i] == id) return bag[i + 1]; return 0; }); }
    public static void main(String[] args) throws Exception {
        final Map<Integer, PhantomRealQuestModel.Quest> all = PhantomRealQuestModel.read(new File(args[1]));
        // Каждое место дороги узнаётся само; по пути между местами — охота, пока не набрал.
        for (PhantomRealQuestModel.Quest q : all.values()) for (int i = 1; i < q.steps().size(); i++) {
            final Step s = q.steps().get(i);
            final int at = PhantomRealQuestModel.step(q, s.at(), id -> 1000);
            assert at >= i || s.count() == 0 && at >= 0 : q.id() + " шаг " + i + " -> " + at;
        }
        final var love = all.get(1);
        assert love.start() == 30048 && love.talks() && love.mobs().isEmpty();
        assert step(love, "1/0 687") == 1 && step(love, "2/0 688") == 2 && step(love, "4/0 1080") == 4 : "после перезапуска";
        assert step(love, "7/0") == -1 : "чужое состояние";
        // Обход в любом порядке: начал не с того — лишний предмет не мешает.
        final var lord = all.get(4);
        assert step(lord, "1/0") == 1 && step(lord, "2/0 1541 1542 1543 1544 1545 1546") == 7;
        assert step(lord, "1/0 9999") == 1;
        // Пачка: 3 из 10 — бьёт дальше, 10 — сдаёт; перезапуск счёта не сбивает.
        final var guard = all.get(257);
        assert !guard.talks() && step(guard, "1/0 1084") == 1 && step(guard, "1/0 1084 1085", 1085, 3) == 1 && step(guard, "1/0 1084 1085", 1085, 10) == 2 && step(guard, "1/0 1084 1085 1086", 1085, 6, 1086, 4) == 2 && step(guard, "1/0 1084 1086", 1086, 9) == 1;
        // Кому: уровень, старше своих дел не берёт, раса.
        assert love.suits(2, 0) && love.suits(6, 53) && !love.suits(1, 0) && !love.suits(7, 0) && !lord.suits(2, 0) && lord.suits(3, 49);
        assert PhantomRealQuestModel.at(1, 2, List.of(9, 3)).equals("1/2 3 9");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
