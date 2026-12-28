# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч 0432: какие мобы Essence нападают первыми — список, ключ и применение при загрузке NPC.

Список и код берутся из самого патча, сервер не нужен. Сверка с датапаком — по исходникам из L2HUB_TEST_SERVERS или servers."""

import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "tools"), str(ROOT / "launcher")]

import mob_aggression as tool  # noqa: E402
from l2hub import modes  # noqa: E402

SOURCES = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers") / "ess_crow" / tool.SOURCES.name
INI = "dist/game/config/Custom/L2HubAggression.ini"
XSD = "dist/game/data/xsd/L2HubMobAggression.xsd"
CLASS = "java/org/l2jmobius/gameserver/data/xml/L2HubMobAggression.java"
NPC_DATA = "java/org/l2jmobius/gameserver/data/xml/NpcData.java"


def files() -> dict[str, str]:
    """Добавленные строки патча по файлам; у новых файлов это весь текст."""
    result = {}
    for part in re.split(r"^diff --git ", tool.PATCH.read_bytes().decode("utf-8"), flags=re.M)[1:]:
        name = re.search(r"^\+\+\+ b/(\S+)$", part, re.M)[1]
        body = part.split("\n@@ ", 1)[1]
        result[name] = "".join(line[1:] + "\n" for line in body.split("\n") if line.startswith("+"))
    return result


def mobs() -> list[dict]:
    return [dict(x.attrib) for x in ET.fromstring(files()[tool.DATA].encode("utf-8")).iter("mob")]


def javac_command():
    suffix = ".exe" if os.name == "nt" else ""
    jdks = [Path(os.environ["JAVA_HOME"])] if os.environ.get("JAVA_HOME") else []
    jdks += (ROOT / "runtime").glob("jdk-*")
    if javac := shutil.which("javac"):
        jdks.append(Path(javac).resolve().parents[1])
    for jdk in jdks:
        release = jdk / "release"
        if (jdk / "bin" / f"javac{suffix}").is_file() and release.is_file():
            version = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8"))
            if version and int(version[1]) >= 17:
                return jdk / "bin" / f"javac{suffix}", jdk / "bin" / f"java{suffix}"
    return None


class MobAggressionListTest(unittest.TestCase):
    def test_counts_and_no_duplicates(self):
        self.assertEqual(Counter(x["basis"] for x in mobs()), {"known": 90, "preview": 416})
        self.assertEqual([x for x, n in Counter(x["id"] for x in mobs()).items() if n > 1], [])
        self.assertTrue(all(200 <= int(x["range"]) <= 1500 for x in mobs()))

    def test_upper_floors_of_the_tower_always_attack(self):
        """Решение автора 2026-12-26: 26 видов верхних этажей Башни Дерзости — всегда, и новая таблица их обратно не переведёт."""
        basis = {int(x["id"]): x["basis"] for x in mobs()}
        self.assertEqual((len(tool.TOWER), {basis[x] for x in tool.TOWER}), (26, {"known"}))
        row = {"npc_id": "22580", "name": "x", "range": "450", "new_direct": "True", "old_direct": "True", "evidence": "предварительно"}
        npc = {"type": "Monster", "name": "x", "level": 89, "aggressive": False, "range": 0}
        chosen, _ = tool.choose([row, dict(row, npc_id="22000")], {22580: npc, 22000: npc})
        self.assertEqual([x["basis"] for x in chosen], ["preview", "known"])

    def test_texts_name_the_same_counts(self):
        switch = next(x for x in modes.table()["switches"] if x["id"] == "mobaggression")
        for text in (files()[INI], switch["note"]):
            self.assertIn("416", text)
            self.assertIn("90", text)
            self.assertIn("не сверен", text)

    def test_every_mob_is_a_passive_monster_of_the_datapack(self):
        if not SOURCES.is_dir():
            self.skipTest(f"нет исходников Essence: {SOURCES}")
        npcs = tool.datapack(SOURCES)
        for mob in mobs():
            npc = npcs.get(int(mob["id"]))
            with self.subTest(mob["id"]):
                self.assertIsNotNone(npc)
                self.assertEqual((npc["type"], npc["aggressive"]), ("Monster", False))
                self.assertIn(npc["range"], (0, int(mob["range"])))

    def test_key_is_off_by_default_and_only_essence_shows_it(self):
        self.assertEqual(re.findall(r"^(\w+)\s*=\s*(\S+)$", files()[INI], re.M), [("MobAggressionPreview", "False")])
        table = modes.table()
        switch = next(x for x in table["switches"] if x["id"] == "mobaggression")
        self.assertEqual((switch["file"], switch["key"], switch["chronicles"], switch["bulk"]),
                         (Path(INI).name, "MobAggressionPreview", ["ess_crow"], False))
        page = next(x for x in table["pages"] if x["id"] == "bosses")
        self.assertIn("mobaggression", next(x for x in page["subs"] if x["title"] == "Монстры")["ids"])


class MobAggressionToolTest(unittest.TestCase):
    @staticmethod
    def row(mob_id, old, new, evidence, distance=400):
        return {"npc_id": str(mob_id), "name": "", "old_direct": old, "new_direct": new, "range": str(distance), "evidence": evidence}

    def test_choice(self):
        npc = {"type": "Monster", "name": "Моб", "level": 80, "aggressive": False, "range": 0}
        npcs = {1: npc, 2: npc, 3: npc, 4: {**npc, "aggressive": True}, 5: {**npc, "type": "Folk"}, 6: {**npc, "range": 450}, 8: npc}
        found, notes = tool.choose([
            self.row(1, "False", "True", "classic_tales:1"), self.row(2, "False", "True", "предварительно: зона"),
            self.row(3, "True", "True", "явное значение"), self.row(4, "False", "True", "classic_tales:4"),
            self.row(5, "False", "True", "classic_tales:5"), self.row(6, "False", "True", "classic_tales:6"),
            self.row(7, "False", "True", "classic_tales:7"), self.row(8, "False", "False", ""), self.row(1, "False", "True", "")], npcs)
        self.assertEqual([(x["id"], x["basis"], x["range"]) for x in found],
                         [(1, "known", 400), (2, "preview", 400), (3, "preview", 400), (6, "known", 400)])
        self.assertEqual([x.split()[0] for x in notes], ["5", "6", "7", "1"])

    def test_new_list_replaces_only_its_file(self):
        patch = tool.PATCH.read_bytes().decode("utf-8")
        self.assertEqual(tool.put(patch, tool.DATA, files()[tool.DATA]), patch)
        shorter = tool.put(patch, tool.DATA, tool.render([{"id": 1, "range": 2, "basis": "known", "name": "a--b", "level": 3}]))
        self.assertIn('+\t<mob id="1" range="2" basis="known" /> <!-- a—b, 3 -->\n', shorter)
        self.assertEqual(shorter.count("<mob id="), 1)
        self.assertEqual(shorter.count("diff --git "), patch.count("diff --git "))


class MobAggressionCodeTest(unittest.TestCase):
    def test_hooks_in_npc_data(self):
        """Список читается до NPC, агрессия ставится до сборки шаблона (тогда работают множители), сводка — после своих NPC."""
        patch = tool.PATCH.read_bytes().decode("utf-8")
        patch = patch[patch.index(f"diff --git a/{NPC_DATA}"):]
        self.assertRegex(patch, r'\+\t\t_aggression\.load\(\);\n \t\t\n \t\tparseDatapackDirectory\("data/stats/npcs", false\);')
        self.assertRegex(patch, r'custom NPCs\."\);\n \t\t\}\n\+\t\t_aggression\.report\(\);\n \t\}')
        self.assertRegex(patch, r"\+\t+_aggression\.apply\(set\);\n \t+NpcTemplate template = _npcs\.get\(npcId\);")

    def test_apply(self):
        commands = javac_command()
        if commands is None:
            self.skipTest("Требуется JDK 17+ в runtime, JAVA_HOME или PATH")
        javac, java = commands
        text = files()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            sources = {**STUBS, "org/l2jmobius/gameserver/data/xml/L2HubMobAggression.java": text[CLASS]}
            for name, body in {**{f"src/{k}": v for k, v in sources.items()}, "data/L2HubMobAggression.xml": DATA,
                               "data/real.xml": text[tool.DATA], "data/xsd/L2HubMobAggression.xsd": text[XSD],
                               "config/Custom/L2HubAggression.ini": text[INI]}.items():
                file = root / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(body.encode("utf-8"))
            for command in ([javac, "-encoding", "UTF-8", "-d", "out", *(f"src/{x}" for x in sources)],
                            [java, "-Xmx128m", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", "out",
                             "org.l2jmobius.gameserver.data.xml.Check"]):
                result = subprocess.run([str(x) for x in command], cwd=root, timeout=120, capture_output=True, encoding="utf-8", errors="replace")
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("OK", result.stdout)


DATA = """<?xml version="1.0" encoding="UTF-8"?>
<!-- проба -->
<list xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:noNamespaceSchemaLocation="xsd/L2HubMobAggression.xsd">
	<mob id="1" range="450" basis="known" /> <!-- Моб -->
	<mob id="2" range="350" basis="preview" />
</list>
"""

STUBS = {
    "org/l2jmobius/commons/util/ConfigReader.java": """package org.l2jmobius.commons.util;
public class ConfigReader {
    private final java.util.Properties p = new java.util.Properties();
    public ConfigReader(String file) {
        try (var in = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of(file))) { p.load(in); }
        catch (java.io.IOException e) { throw new RuntimeException(e); }
    }
    public boolean getBoolean(String key, boolean other) { return p.containsKey(key) ? Boolean.parseBoolean(p.getProperty(key)) : other; }
}
""",
    "org/l2jmobius/commons/util/IXmlReader.java": """package org.l2jmobius.commons.util;
import java.io.File;
import java.util.*;
import java.util.function.Consumer;
import org.w3c.dom.*;
public interface IXmlReader {
    void load();
    void parseDocument(Document document, File file);
    default void parseDatapackFile(String path) {
        try {
            var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setValidating(true);
            factory.setAttribute("http://java.sun.com/xml/jaxp/properties/schemaLanguage", "http://www.w3.org/2001/XMLSchema");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
                @Override public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
            });
            parseDocument(builder.parse(new File(path)), new File(path));
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    default void forEach(Node node, String name, Consumer<Node> action) {
        for (Node x = node.getFirstChild(); x != null; x = x.getNextSibling()) if (name.equalsIgnoreCase(x.getNodeName())) action.accept(x);
    }
    default Map<String, Object> parseAttributes(Node node) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < node.getAttributes().getLength(); i++) map.put(node.getAttributes().item(i).getNodeName(), node.getAttributes().item(i).getNodeValue());
        return map;
    }
}
""",
    "org/l2jmobius/gameserver/util/StatSet.java": """package org.l2jmobius.gameserver.util;
import java.util.*;
public class StatSet {
    private final Map<String, Object> map;
    public StatSet(Map<String, Object> map) { this.map = map; }
    public void set(String key, boolean value) { map.put(key, value); }
    public void set(String key, int value) { map.put(key, value); }
    public void set(String key, Object value) { if (value != null) map.put(key, value); }
    public boolean contains(String key) { return map.containsKey(key); }
    public int getInt(String key) { return Integer.parseInt(String.valueOf(Objects.requireNonNull(map.get(key)))); }
    public String getString(String key) { return String.valueOf(Objects.requireNonNull(map.get(key))); }
    public String getString(String key, String other) { return map.containsKey(key) ? getString(key) : other; }
    public String toString() { return map.getOrDefault("isAggressive", "-") + " " + map.getOrDefault("aggroRange", "-"); }
}
""",
    "org/l2jmobius/gameserver/data/xml/Check.java": """package org.l2jmobius.gameserver.data.xml;
import java.nio.file.*;
import java.util.*;
import java.util.logging.*;
import org.l2jmobius.gameserver.util.StatSet;
public class Check {
    static final Path INI = Path.of("config/Custom/L2HubAggression.ini"), DATA = Path.of("data/L2HubMobAggression.xml");
    static final List<String> LOG = new ArrayList<>();
    static final L2HubMobAggression A = new L2HubMobAggression();
    static String npc(int id, String type, Object aggressive, Integer range) {
        StatSet set = new StatSet(new HashMap<>());
        set.set("id", id); set.set("type", type); set.set("isAggressive", aggressive); set.set("aggroRange", (Object) range);
        A.apply(set);
        return set.toString();
    }
    static void same(Object now, Object want) { if (!now.equals(want)) throw new AssertionError("ждали " + want + ", вышло " + now); }
    static void report(String want) { A.report(); same(LOG.remove(0).contains(want), true); }
    static void preview(boolean on) throws Exception {
        Files.writeString(INI, Files.readString(INI).replaceAll("(?m)^MobAggressionPreview = .*$", "MobAggressionPreview = " + (on ? "True" : "False")));
    }
    public static void main(String[] args) throws Exception {
        Logger logger = Logger.getLogger(L2HubMobAggression.class.getName());
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            public void publish(LogRecord r) { LOG.add(r.getMessage()); }
            public void flush() { }
            public void close() { }
        });
        // Ключ из поставки: known нападает, preview и чужие — как в датапаке.
        A.load();
        same(npc(1, "Monster", null, null), "true 450");
        same(npc(2, "Monster", null, null), "- -");
        same(npc(3, "Monster", null, 500), "- 500");
        report("1 из 1 (MobAggressionPreview = False)");
        // Ключ включён, NPC перечитаны.
        preview(true);
        A.load();
        same(npc(1, "Monster", null, 450), "true 450");
        same(npc(2, "Monster", null, null), "true 350");
        report("2 из 2 (MobAggressionPreview = True)");
        // Не монстры и явная агрессия NPC остаются как есть.
        for (String type : List.of("Folk", "Merchant", "Guard", "RaidBoss", "FriendlyMob")) same(npc(1, type, null, null), "- -");
        same(npc(1, "Monster", true, 900), "true 900");
        same(npc(1, "Monster", false, 900), "false 900");
        // Свой NPC с тем же номером читается вторым и отменяет агрессию — в счёт он не идёт.
        report("1 из 2");
        // Ключ снова выключен: счёт с нуля.
        preview(false);
        A.load();
        report("0 из 1");
        same(npc(2, "Monster", null, null), "- -");
        // Настоящий список читается по своей схеме.
        Files.copy(Path.of("data/real.xml"), DATA, StandardCopyOption.REPLACE_EXISTING);
        A.load();
        report("0 из 90");
        preview(true);
        A.load();
        report("0 из 506");
        System.out.println("OK");
    }
}
""",
}


if __name__ == "__main__":
    unittest.main()
