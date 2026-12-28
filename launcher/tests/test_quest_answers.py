# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пять квестов High Five и Epilogue. Исполняем сценарии целиком, без клиента и базы."""
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

from l2hub.patching import parse_patch

if __package__:
    from .test_deliver_supplies import ROOT, SERVERS, SRC, patched, tool
else:
    from test_deliver_supplies import ROOT, SERVERS, SRC, patched, tool

PATCH = "0803-quest-answers.patch"
QUESTS = (
    "Q00184_ArtOfPersuasion", "Q00234_FatesWhisper", "Q00275_DarkWingedSpies",
    "Q00309_ForAGoodCause", "Q10279_MutatedKaneusOren",
)
CHRONICLES = ("ct26_highfive", "epilogue")
WEAPONS = (80, 288, 98, 150, 212, 235, 269, 2504, 5233, 7884, 7894, 7899)
SCRIPT = "dist/game/data/scripts/quests/"
RU = "dist/game/data/lang/ru/data/scripts/quests/"


def changes(cid):
    return {p.path: p for p in parse_patch((ROOT / "patches" / cid / PATCH).read_bytes())}


def item_name(src, number):
    low = number // 100 * 100
    path = src / f"dist/game/data/stats/items/{low:05d}-{low + 99:05d}.xml"
    return ET.parse(path).find(f".//item[@id='{number}']").get("name")


def world(tmp):
    # Для этих заданий нужен ещё тип пати и обработчики спавна. Мир остаётся одиночным.
    more = {"Answers.java": CHECK}
    for name in ("Q00183_RelicExploration", "Q00185_NikolasCooperation", "Q00239_WontYouJoinUs", "Q00308_ReedFieldMaintenance"):
        # Смежные квесты спрашивают только по имени класса.
        more[f"quests/{name}/{name}.java"] = f"package quests.{name}; public class {name} {{}}"
    more[tool.GAME + "network/serverpackets/RadarControl.java"] = (
        "package org.l2jmobius.gameserver.network.serverpackets; public record RadarControl(int a,int b,int x,int y,int z) {}")
    more[tool.GAME + "util/ArrayUtil.java"] = (
        "package org.l2jmobius.gameserver.util; public class ArrayUtil {"
        "public static boolean contains(int[] a,int n){return java.util.Arrays.stream(a).anyMatch(i->i==n);}}")
    files = tool.world(tmp, SRC, (), more)

    def adapt(part, before, after):
        path = tmp / tool.GAME / (part + ".java")
        text = path.read_text(encoding="utf8")
        assert text.count(before) == 1, part
        path.write_bytes(text.replace(before, after).encode())

    adapt("mechanics/script/Quest", "public Quest(int id)", """
    public void addSpawnId(int... ids) {}
    public void addAttackId(int... ids) {}
    public void onSpawn(Npc n) {}
    public void onCreatureSee(Npc npc, org.l2jmobius.gameserver.entity.actor.Creature c) {}
    public void onAttack(Npc n,Player p,int damage,boolean summon) {}
    public void startQuestTimer(String name,long time,Npc n,Player p) {}
    public Npc addSpawn(int id,Object... args) { return new Npc(id); }
    public <T> T getRandomEntry(java.util.List<T> group) { return group.isEmpty()?null:group.get(0); }
    public Quest(int id, String... name)""")
    adapt("entity/actor/Player", "public Object getParty()", """
    public void broadcastSocialAction(int action) {}
    public record Weapon(int getId) {}
    public Weapon getActiveWeaponItem() { return null; }
    public record Party(List<Player> getMembers) {}
    public Party getParty()""")
    adapt("entity/actor/Npc", "public Npc(int id)", """
    public void decayMe() {}
    public void setRunning() {}
    public Npc getAI() { return this; }
    public Npc asAttackable() { return this; }
    public void addDamageHate(Creature c,int damage,int hate) {}
    public void setIntentionAttack(Creature c) {}
    private final java.util.Map<String,Object> vars=new java.util.HashMap<>();
    public Npc getVariables() { return this; }
    public void set(String key, Object value) { vars.put(key,value); }
    public int getInt(String key) { return (Integer)vars.getOrDefault(key,0); }
    public boolean getBoolean(String key, boolean fallback) { return (Boolean)vars.getOrDefault(key,fallback); }
    public Npc(int id)""")
    adapt("network/serverpackets/NpcSay", "Object text)", "Object... text)")
    return [f for f in files if f.suffix == ".java"]


class QuestAnswersTest(unittest.TestCase):
    def test_scripts(self):
        for cid in CHRONICLES:
            with self.subTest(cid=cid):
                parts = changes(cid)
                self.assertEqual({s for s in parts if s.endswith(".java")}, {f"{SCRIPT}{q}/{q}.java" for q in QUESTS})
                for lang in (SCRIPT, RU):
                    self.assertIn(lang + "Q00234_FatesWhisper/31002-55.html", parts)

    def test_answers(self):
        if not (SRC / "java").is_dir():
            self.skipTest("Нужны исходники High Five, см. L2HUB_H5_DATA")
        try:
            java = tool.tool("java")
            tool.tool("javac")
        except SystemExit:
            self.skipTest("Нужен JDK в runtime или JAVA_HOME")

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            files = world(root)
            sources = {}
            for cid in CHRONICLES:
                with self.subTest(cid=cid):
                    src = SRC if cid == "ct26_highfive" else next((SERVERS / cid).glob("L2J_Mobius_*"), None)
                    if not src or not (src / SCRIPT).is_dir():
                        self.skipTest(f"Нужны исходники {cid}, см. L2HUB_TEST_SERVERS")
                    parts = changes(cid)
                    for quest in QUESTS:
                        key = f"{SCRIPT}{quest}/{quest}.java"
                        script = patched((src / key).read_bytes(), parts[key])
                        # Только пакет другой, чтобы совместить обе хроники в одном javac.
                        old = f"package quests.{quest};".encode()
                        self.assertEqual(script.count(old), 1)
                        dest = root / cid / (quest + ".java")
                        dest.parent.mkdir(exist_ok=True)
                        dest.write_bytes(script.replace(old, f"package quests.{cid};".encode()))
                        files.append(dest)
                    sources[cid] = src, parts

            classes = tool.build(tmp, files)
            for cid, (src, parts) in sources.items():
                for quest in QUESTS:
                    with self.subTest(cid=cid, quest=quest):
                        run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", "-cp", str(classes),
                                              "Answers", f"quests.{cid}.{quest}", *map(str, WEAPONS)],
                                             capture_output=True, encoding="utf8", errors="replace", timeout=45)
                        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
                        self.pages(src, parts, quest, run.stdout.splitlines())

    def pages(self, src, parts, quest, rows):
        self.assertTrue(rows)
        for prefix in (SCRIPT, RU):
            def page(name):
                path = f"{prefix}{quest}/{name}"
                data = (src / path).read_bytes()
                body = (patched(data, parts[path]) if path in parts else data).decode("utf-8-sig")
                self.assertIn("<html", body.lower())
                if prefix == RU:
                    self.assertRegex(body, "[А-Яа-я]")
                return body

            if quest != "Q00234_FatesWhisper":
                for name in set(rows):
                    page(name)
                continue
            self.assertEqual(len(rows), 49 * 12)  # Варианты с особыми свойствами оружия B
            self.assertEqual(len(set(rows)), 13 * 12)  # У каждого из 13 меню доступны все 12 ответов.
            names = {number: item_name(src, number) for number in WEAPONS}
            menus, answers = set(), set()
            for row in set(rows):
                menu, button, answer, got = row.split()
                item = names[int(got)]
                choice = rf'Q00234_FatesWhisper {button}">([^<]+)</a>'
                self.assertEqual(re.findall(choice, page(menu)), [item], row)
                reply = page(answer)
                self.assertEqual(re.search(r"(?i)<font[^>]*>([^<]+)</font>", reply)[1], item, row)
                self.assertEqual(reply.count("Маэстро Реорин:" if prefix == RU else "Maestro Reorin:"), 1)
                menus.add(menu)
                answers.add((button, answer, got))
            self.assertEqual(len(menus), 13)
            self.assertEqual(len(answers), 12)


CHECK = r"""
import java.util.*;
import org.l2jmobius.gameserver.entity.actor.*;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.mechanics.script.*;

public class Answers {
    static Quest q;
    static Player p;
    static QuestState state;

    static void reset(int level) {
        Quest.DB.clear();
        p = new Player(level, 44);
        state = q.getQuestState(p, true);
    }

    static void page(String expected, String actual) {
        assert expected.equals(actual) : q.getName() + " " + expected + " != " + actual;
        System.out.println(actual);
    }

    // Вмешательство тревоги за пределами разговора задаём тем же состоянием устройства.
    static void lorain() {
        Npc nikola = new Npc(30621), lorain = new Npc(30673), device = new Npc(32366);
        for (int level : new int[]{40, 46}) {
            for (boolean intact : new boolean[]{false, true}) {
                reset(level);
                q.onEvent("30621-06.htm", nikola, p);
                assert state.isStarted() && p.bag.containsKey(10361);
                q.onEvent("30673-03.html", lorain, p);
                q.onEvent("30673-05.html", lorain, p);
                assert state.isMemoState(3) && !p.bag.containsKey(10361);
                state.setMemoState(intact ? 4 : 5);
                q.onEvent(intact ? "32366-06.html" : "32366-08.html", device, p);
                assert p.bag.containsKey(intact ? 10359 : 10360) && state.isMemoState(6);
                page("30673-07.html", q.onTalk(lorain, p));
                q.onEvent("30673-08.html", lorain, p);
                String result = q.onEvent("30673-09.html", lorain, p);
                assert state.isCompleted() && p.getAdena() == 72527;
                assert p.bag.containsKey(10362) == intact && !p.bag.containsKey(10359) && !p.bag.containsKey(10360);
                assert p.exp == (level < 46 ? 203717 : 0) && p.sp == (level < 46 ? 14032 : 0);
                page(intact ? "30673-09.html" : "30673-10.html", result);
            }
        }
    }

    static void tantus() {
        reset(11);
        Npc chief = new Npc(30567), bat = new Npc(20316);
        page("30567-02.htm", q.onTalk(chief, p));
        q.onEvent("30567-03.htm", chief, p);
        page("30567-04.html", q.onTalk(chief, p));
        for (int i = 0; i < 69; i++) q.onKill(bat, p, false);
        assert state.isCond(1) && p.bag.get(1478) == 69;
        page("30567-04.html", q.onTalk(chief, p));
        assert p.getAdena() == 0 && p.bag.get(1478) == 69;
        q.onKill(bat, p, false);
        assert state.isCond(2) && p.bag.get(1478) == 70;
        page("30567-05.html", q.onTalk(chief, p));
        assert p.getAdena() == 4200 && !p.bag.containsKey(1478) && !p.bag.containsKey(1479);
        q.onTalk(chief, p);
        assert p.getAdena() == 4200;
    }

    static void atra() {
        Npc atra = new Npc(32647);
        for (int[] prices : new int[][]{{100,120,0}, {192,230,9985}, {256,308,9986},
                                        {128,154,9987}, {206,246,10115}, {180,216,0}}) {
            for (int cost : new int[]{prices[0], prices[1]}) {
                for (int doubleHides : new int[]{0, 3, cost/2}) {
                    reset(82);
                    q.onEvent("32647-05.html", atra, p);
                    String event = Integer.toString(cost);
                    p.bag.put(14873, cost - 1L);
                    page("32647-15.html", q.onEvent(event, atra, p));
                    assert p.bag.equals(Map.of(14873, cost - 1L));
                    p.bag.clear();
                    if (doubleHides > 0) p.bag.put(14874, (long)doubleHides);
                    if (cost > doubleHides * 2) p.bag.put(14873, cost - 2L * doubleHides);
                    page("32647-16.html", q.onEvent(event, atra, p));
                    assert state.isStarted() && p.bag.size() == 1 && !p.bag.containsKey(14873) && !p.bag.containsKey(14874);
                    if (prices[2] != 0) assert p.bag.get(prices[2]) == 1;
                    else {
                        long count = p.bag.values().iterator().next();
                        assert count >= 1 && count <= (cost <= 120 ? 4 : 1);
                    }
                }
            }
        }
    }

    static void mouen() {
        Npc captain = new Npc(30196), rovia = new Npc(30189);
        for (int first : new int[]{18566, 18568}) {
            reset(48);
            page("30196-01.htm", q.onTalk(captain, p));
            q.onEvent("30196-03.htm", captain, p);
            q.onKill(new Npc(first), p, false);
            page("30196-04.htm", q.onTalk(captain, p));
            q.onKill(new Npc(first == 18566 ? 18568 : 18566), p, false);
            page("30196-05.htm", q.onTalk(captain, p));
            page("30189-02.htm", q.onTalk(rovia, p));
            q.onEvent("30189-03.htm", rovia, p);
            assert state.isCompleted() && p.getAdena() == 100000;
            page("30196-06.htm", q.onTalk(captain, p));
            assert p.getAdena() == 100000 && !p.bag.containsKey(13836) && !p.bag.containsKey(13837);
        }
    }

    // Первая колонка — кнопка выбора оружия B. У пары самурайских мечей нет варианта со свойством.
    static final int[][] INPUT = {
        {10,79,4717,4718,4719}, {11,2626}, {12,287,4828,4829,4830},
        {13,97,4858,4859,4860}, {14,175,4753,4754,4755}, {15,210,4900,4901,4902},
        {16,234,4780,4781,4782}, {17,268,4804,4805,4806}, {18,171,4750,4751,4752},
        {41,7883,8105,8106,8107}, {42,7889,8117,8118,8119}, {43,7901,8132,8133,8134}, {44,7893,8144,8145,8146},
    };

    static void reorin(String[] args) {
        Npc smith = new Npc(31002);
        for (int[] row : INPUT) {
            for (int i = 1; i < row.length; i++) {
                for (int reward = 0; reward < 12; reward++) {
                    reset(75);
                    state.startQuest();
                    state.setMemoState(10);
                    state.setCond(11);
                    String source = Integer.toString(row[0]);
                    String button = Integer.toString(21 + reward);
                    p.bag.put(1460, 983L);
                    assert "31002-34.html".equals(q.onEvent(source, smith, p));
                    assert state.isMemoState(10) && p.bag.get(1460) == 983;
                    p.bag.put(1460, 984L);
                    q.onEvent(source, smith, p);
                    assert state.isCond(12) && p.bag.isEmpty();
                    assert q.onEvent(button, smith, p) == null && !state.isCompleted() && p.bag.isEmpty();
                    p.bag.put(row[i], 1L);
                    String menu = q.onTalk(smith, p);
                    String answer = q.onEvent(button, smith, p);
                    assert state.isCompleted() && p.bag.size() == 2 && !p.bag.containsKey(row[i]) : p.bag;
                    assert p.bag.remove(5011) == 1; // Звезда судьбы
                    int got = p.bag.keySet().iterator().next();
                    assert got == Integer.parseInt(args[reward + 1]) && p.bag.get(got) == 1;
                    assert ("31002-" + (44 + reward) + ".html").equals(answer) : button + " => " + got + " " + answer;
                    System.out.println(menu + " " + button + " " + answer + " " + got);
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        q = (Quest) Class.forName(args[0]).getConstructor().newInstance();
        ScriptManager.SCRIPTS.put(q.getName(), q);
        switch (q.getId()) {
            case 184 -> lorain();
            case 234 -> reorin(args);
            case 275 -> tantus();
            case 309 -> atra();
            case 10279 -> mouen();
            default -> throw new AssertionError(q.getName());
        }
    }
}
"""


if __name__ == "__main__":
    unittest.main()
