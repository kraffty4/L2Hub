# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Имена городских фейков в английском мире: файл имён, характеры для мозгов и имя у самого NPC."""

import json
import re
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from l2hub import population
from tests.test_clan_recruit_result import JAVA, java_command

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import l2hub_town_fakes  # noqa: E402

DATA = ROOT / "phantoms/core/dist/game/data"
STUBS = {
    "org/l2jmobius/commons/util/ConfigReader.java": """
        package org.l2jmobius.commons.util;
        import java.nio.file.*;
        public class ConfigReader {
            private final java.util.Properties props = new java.util.Properties();
            public ConfigReader(String path) {
                if (Files.isRegularFile(Path.of(path))) {
                    try (var r = Files.newBufferedReader(Path.of(path))) { props.load(r); }
                    catch (java.io.IOException e) { throw new AssertionError(e); }
                }
            }
            public String getString(String k,String d) {return props.getProperty(k,d);}
            public int getInt(String k,int d) {return d;}
            public double getDouble(String k,double d) {return d;}
            public boolean getBoolean(String k,boolean d) {return d;}
        }""",
    "org/l2jmobius/gameserver/data/sql/CharInfoTable.java": "package org.l2jmobius.gameserver.data.sql; public class CharInfoTable { public static CharInfoTable getInstance() { return new CharInfoTable(); }"
                                                            " public int getIdByName(String n) { return n.equals(\"Serge\") ? 7 : -1; } }",
    "org/l2jmobius/gameserver/data/xml/FakePlayerData.java": "package org.l2jmobius.gameserver.data.xml; import java.util.*; public class FakePlayerData { static FakePlayerData I = new FakePlayerData();"
                                                             " public Map<String, Object> m = new TreeMap<>(); public static FakePlayerData getInstance() { return I; }"
                                                             " public void addFakePlayerId(String n, int id) { m.put(n, id); } public void addFakePlayerName(String l, String n) { m.put(l, n); }"
                                                             " public void addTalkableFakePlayerName(String l) { m.put(\"talk \" + l, true); } public boolean isTalkable(String n) { return n.equals(\"Kolyan\"); } }",
    "org/l2jmobius/gameserver/entity/actor/Npc.java": "package org.l2jmobius.gameserver.entity.actor; public class Npc { public String name; public int shown; public Npc(String n) { name = n; }"
                                                      " public String getName() { return name; } public void setName(String n) { name = n; } public int getId() { return 80301; } public void broadcastInfo() { shown++; } }",
}
PROBE = """
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.data.xml.FakePlayerData;
import org.l2jmobius.gameserver.entity.actor.Npc;

public class Probe
{
	static class Attributes
	{
		String name;
		boolean fake;
		boolean getBoolean(String key, boolean fallback) { return "fakePlayer".equals(key) ? fake : fallback; }
		String getString(String key, String fallback) { return "name".equals(key) ? name : fallback; }
		void set(String key, String value) { if ("name".equals(key)) name=value; }
	}
	static String template(String filename, String name, boolean fake)
	{
		final var file = new java.io.File(filename);
		final var set = new Attributes();
		set.name = name;
		set.fake = fake;
		/* врезка NpcData */
		return set.name;
	}

	public static void main(String[] args)
	{
		// На настоящем старте сначала загружают шаблоны, потом скрипт горожан и лишь после обоих — WorldDaily.
		assert args[0].equals(L2HubWorldConfig.LANGUAGE) && L2HubWorldConfig.WORLD_DAILY_RESET_HOUR == 0;
		boolean en = args[0].equals("en");
		assert template("l2hub_fpc.xml", "Baryga", true).equals(en ? "Huckster" : "Baryga");
		assert template("l2hub_fpc.xml", "Skupshik", true).equals(en ? "BulkBuyer" : "Skupshik");
		assert template("l2hub_town_fakes.xml", "Kolyan", true).equals(en ? "Colin" : "Kolyan");
		assert template("other.xml", "Kolyan", true).equals("Kolyan");
		assert template("l2hub_fpc.xml", "Baryga", false).equals("Baryga");
		assert args[0].equals(L2HubWorldConfig.LANGUAGE) && L2HubWorldConfig.WORLD_DAILY_RESET_HOUR == 0;
		FakePlayerData.getInstance().m.clear();
		final Npc npc = new Npc("Kolyan");
		PhantomTownNames.rename(npc, PhantomTownNames.of("Kolyan"));
		PhantomTownNames.rename(npc, PhantomTownNames.of("Kolyan"));
		PhantomTownNames.of("Kostyan");
		L2HubWorldConfig.load();
		assert L2HubWorldConfig.LANGUAGE.equals(args[0]);
		assert PhantomTownNames.of("Kolyan").equals(npc.getName());
		System.out.println(npc.name + " " + npc.shown + " " + PhantomTownNames.of("Serega") + " " + PhantomTownNames.of("Rexar") + " " + FakePlayerData.getInstance().m);
	}
}
"""


def names() -> dict[str, str]:
    return {el.get("name"): el.get("en") for el in ET.parse(DATA / population.TOWN_NAMES).getroot().iter("fake")}


class TownNames(unittest.TestCase):
    def test_names_are_known_unique_and_free(self):
        """Имя из таблицы жителей, годное для ника, и не занятое другим жителем, пешкой любой хроники или набором."""
        town = [name for group in l2hub_town_fakes.NAMES.values() for name, _ in group]
        static = ET.parse(ROOT / "phantoms/ct26_highfive/dist/game/data/stats/npcs/custom/l2hub_fpc.xml")
        town.extend(n.get("name") for n in static.iter("npc"))
        given = names()
        self.assertEqual(len(given), len(list(ET.parse(DATA / population.TOWN_NAMES).iter("fake"))))
        self.assertGreater(len(given), 100)
        self.assertEqual(set(given) - set(town), set())
        used = {name.lower() for name in town}
        for table in (ROOT / "phantoms").rglob("L2HubPhantoms.xml"):
            used |= {el.get("name", "").lower() for el in ET.parse(table).getroot().iter("phantom")}
        for pack in population.packs():
            if pack["builtin"]:
                used |= {row["name"].lower() for row in pack["pawns"].values()}
        self.assertEqual([en for en in given.values() if en.lower() in used or not re.fullmatch(r"[A-Za-z0-9]{1,16}", en)], [])
        self.assertEqual(len({en.lower() for en in given.values()}), len(given))

    def test_brain_knows_the_character_under_both_names(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            people = {"Kolyan": {"traits": "торгаш", "aliases": "колян", "townFake": True}, "Olya": {"traits": "охотница"}}
            people["Baryga"] = {"traits": "городская лавка", "aliases": "барыга"}
            self.assertIs(population.apply_personas(people, game), people)  # файла нет — словарь как есть
            (game / "data").mkdir()
            (game / "data" / population.TOWN_NAMES).write_bytes((DATA / population.TOWN_NAMES).read_bytes())
            got = population.apply_personas(people, game)
            self.assertEqual(got["Colin"], {"traits": "торгаш", "aliases": "colin", "townFake": True})
            self.assertEqual(got["Kolyan"], people["Kolyan"])
            self.assertEqual(got["Huckster"], {"traits": "городская лавка", "aliases": "huckster"})
            self.assertEqual(len(got), 5)  # охотница Olya — не горожанка, второго имени у неё нет

    def test_script_patch_uses_the_new_name(self):
        text = (ROOT / "patches/ct26_highfive/0687-town-names-en.patch").read_text("utf-8")
        self.assertIn('+\t\t\tname = PhantomTownNames.of(el.getAttribute("name"));', text)
        self.assertIn("+\t\t\tPhantomTownNames.rename(fake.npc, fake.name);", text)

    @unittest.skipUnless(java_command(), "Требуется JDK 17+")
    def test_server_renames_only_in_the_english_world(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            patch = (ROOT / "patches/ct26_highfive/0771-town-template-names.patch").read_text("utf-8")
            body = "\n".join(line[1:] for line in patch.splitlines() if line.startswith("+\t"))
            self.assertTrue(body)
            for path, text in {**STUBS, "Probe.java": PROBE.replace("/* врезка NpcData */", body)}.items():
                (root / path).parent.mkdir(parents=True, exist_ok=True)
                (root / path).write_text(text, encoding="utf-8")
            (root / "data").mkdir()
            (root / "data" / population.TOWN_NAMES).write_bytes((DATA / population.TOWN_NAMES).read_bytes())
            java = java_command()
            built = subprocess.run([java.with_name(java.name.replace("java", "javac")), "-encoding", "UTF-8", "-d", temporary, JAVA / "PhantomTownNames.java",
                                    JAVA.parents[1] / "config/custom/L2HubWorldConfig.java", *(root / p for p in STUBS), root / "Probe.java"],
                                   capture_output=True, text=True, errors="replace", timeout=120)
            self.assertEqual(built.returncode, 0, built.stderr)
            out = {}
            ini = root / "config/Custom/L2HubWorld.ini"
            ini.parent.mkdir(parents=True)
            for lang in ("missing", "en", "ru"):
                if lang != "missing":
                    ini.write_text(f"L2HubLanguage = {lang.upper()}  \n", encoding="utf-8")
                expected = "en" if lang == "en" else "ru"
                run = subprocess.run([java, "-ea", "-cp", temporary, "org.l2jmobius.gameserver.managers.phantom.Probe", expected], cwd=root, capture_output=True, text=True, errors="replace", timeout=60)
                self.assertEqual(run.returncode, 0, run.stderr)
                out[lang] = run.stdout.strip()
            # Kostyan ещё не вышел в город, а имя уже занято: персонажа с ним не создать. Serge занят живым персонажем — фейк остаётся Serega; Rexar и так читается.
            self.assertEqual(out.pop("missing"), out["ru"])
            self.assertEqual(out, {"en": "Colin 1 Serega Rexar {Colin=80301, colin=Colin, costa=Costa, talk colin=true}", "ru": "Kolyan 0 Serega Rexar {}"})


if __name__ == "__main__":
    unittest.main()
