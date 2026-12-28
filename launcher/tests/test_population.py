# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Наборы населения: имена набора, переименование персонажей на месте, переменные мира, характеры мозгов."""

import json
import sqlite3
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import brain, population, servers
from tests.test_clan_recruit_result import JAVA, java_command


def nodes(*rows):
    return [{"name": name, "kind": kind, "aliases": aliases, "profile": profile} for name, kind, aliases, profile in rows]


ROSTER = nodes(("Vesna", "companion", "весна;vesnushka", "healer"), ("Kuzya", "hunter", "кузя;кузьма", ""),
               ("Vovan", "hunter", "вован", ""), ("Freya", "hunter", "фрея", ""), ("Mortis", "reaper", "", ""))


class PackCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def write(self, name, body):
        path = self.root / name
        path.write_text(json.dumps(body, ensure_ascii=False), encoding="utf-8")
        return path

    def test_pack_is_read_with_short_and_full_rows(self):
        pack = population.load_pack(self.write("mine.json", {"title": "Мои", "pawns": {
            "Kuzya": "Tinkerbolt", "Vovan": {"name": "Grumbler", "aliases": "Grum; GRUM;the best;g", "traits": " ворчун ", "bio": ""}}}))
        self.assertEqual(pack["id"], "mine")
        self.assertEqual(pack["pawns"]["Kuzya"], {"name": "Tinkerbolt", "aliases": ""})
        # Прозвища — строчными, без повторов, без пробелов внутри и не короче двух знаков; пустое поле характера не попадает.
        self.assertEqual(pack["pawns"]["Vovan"], {"name": "Grumbler", "aliases": "grum", "traits": "ворчун"})

    def test_reserved_and_broken_packs_are_refused(self):
        with self.assertRaises(population.PackError):
            population.load_pack(self.write("auto.json", {"pawns": {}}))
        with self.assertRaises(population.PackError):
            population.load_pack(self.write("x.json", {"names": {}}))
        broken = self.root / "broken.json"
        broken.write_text("{", encoding="utf-8")
        with patch.object(population, "BUILTIN", self.root / "none"), patch.object(population, "USER", self.root):
            listed = {x["id"]: x for x in population.packs()}
        self.assertTrue(listed["broken"]["error"])
        self.assertIsNone(population.pack("broken"))

    def test_user_pack_cannot_take_builtin_id(self):
        builtin, user = self.root / "b", self.root / "u"
        builtin.mkdir()
        user.mkdir()
        (builtin / "western.json").write_text('{"pawns": {"Kuzya": "Tink"}}', encoding="utf-8")
        (user / "western.json").write_text('{"pawns": {"Kuzya": "Other"}}', encoding="utf-8")
        with patch.object(population, "BUILTIN", builtin), patch.object(population, "USER", user):
            listed = population.packs()
            self.assertEqual(population.pack("western")["pawns"]["Kuzya"]["name"], "Tink")
            self.assertEqual(population.resolve("auto", "en"), "western")
            self.assertEqual(population.resolve("auto", "ru"), "default")
            self.assertEqual(population.resolve("gone", "en"), "default")
        self.assertEqual([bool(x.get("error")) for x in listed], [False, True])


class NamesCheck(unittest.TestCase):
    def test_only_hunters_get_names_and_bad_rows_are_reported(self):
        pawns = {"Kuzya": {"name": "Tinkerbolt", "aliases": "tink;vesnushka"}, "Vovan": {"name": "Freya", "aliases": ""},
                 "Freya": {"name": "Freya", "aliases": "frey;tink"}, "Vesna": {"name": "Spring", "aliases": ""},
                 "Mortis": {"name": "Reaper", "aliases": ""}, "Ghost": {"name": "Nobody", "aliases": ""}}
        names, problems = population.plan_names(ROSTER, pawns)
        # Напарник с профилем и не охотник — мимо; имя чужого ключа занято; прозвище напарника и уже выданное прозвище отброшены.
        self.assertEqual(names, {"Kuzya": ("Tinkerbolt", "tink"), "Freya": ("Freya", "frey")})
        self.assertEqual(len(problems), 1)
        self.assertIn("Vovan", problems[0])

    def test_invalid_and_repeated_names_are_skipped(self):
        names, problems = population.plan_names(ROSTER, {"Kuzya": {"name": "Ti", "aliases": ""}, "Vovan": {"name": "Solo", "aliases": ""},
                                                         "Freya": {"name": "solo", "aliases": ""}})
        self.assertEqual(names, {"Vovan": ("Solo", "")})
        self.assertEqual(len(problems), 2)


class RenamesCheck(unittest.TestCase):
    HUNTERS = ["Kuzya", "Vovan", "Freya"]

    def test_existing_characters_are_renamed_in_place(self):
        chars = {1: "Kuzya", 2: "Vovan", 3: "Vesna"}
        renames, final, found = population.plan_renames(self.HUNTERS, {"Kuzya": "Tinkerbolt", "Vovan": "Grumbler"}, chars, set(), {}, [])
        self.assertEqual(renames, {1: "Tinkerbolt", 2: "Grumbler"})
        self.assertEqual(final, {"Kuzya": "Tinkerbolt", "Vovan": "Grumbler", "Freya": "Freya"})
        self.assertEqual(found, {"Kuzya": 1, "Vovan": 2})

    def test_stored_id_survives_any_number_of_pack_switches(self):
        # Пешка сейчас под именем набора, которого уже нет: её находит таблица ключ → charId.
        chars = {1: "OldPackName", 2: "Vovan"}
        renames, final, _found = population.plan_renames(self.HUNTERS, {"Kuzya": "Tinkerbolt"}, chars, set(), {"Kuzya": 1}, [])
        self.assertEqual(renames, {1: "Tinkerbolt"})
        back, final, _found = population.plan_renames(self.HUNTERS, {}, {1: "Tinkerbolt", 2: "Vovan"}, set(), {"Kuzya": 1}, [])
        self.assertEqual(back, {1: "Kuzya"})
        self.assertEqual(final["Kuzya"], "Kuzya")

    def test_without_stored_id_the_pawn_is_found_by_names_of_known_packs(self):
        renames, _final, found = population.plan_renames(self.HUNTERS, {}, {7: "Tinkerbolt"}, set(), {}, [{"Kuzya": "Tinkerbolt"}])
        self.assertEqual((renames, found), ({7: "Kuzya"}, {"Kuzya": 7}))

    def test_same_name_in_two_packs_does_not_hand_a_character_to_another_pawn(self):
        # Два набора: имя «Nocturne» в первом у Vovan, во втором у Kuzya. Мир создан под первым набором, id ещё не записаны.
        first, second = {"Kuzya": "Barnaby", "Vovan": "Nocturne", "Freya": "Freya"}, {"Kuzya": "Nocturne", "Vovan": "Walter", "Freya": "Una"}
        chars = {1: "Barnaby", 2: "Nocturne", 3: "Freya"}
        # Прошлый запуск записал, кто под каким именем шёл в мир: по нему и опознаём.
        renames, final, found = population.plan_renames(self.HUNTERS, first, chars, set(), {}, [first, second], current=first)
        self.assertEqual((renames, found), ({}, {"Kuzya": 1, "Vovan": 2, "Freya": 3}))
        # Файла прошлого запуска нет: мир опознаётся по набору, под именами которого стоит больше персонажей.
        renames, final, found = population.plan_renames(self.HUNTERS, second, chars, set(), {}, [first, second])
        self.assertEqual(found, {"Kuzya": 1, "Vovan": 2, "Freya": 3})
        self.assertEqual(renames, {1: "Nocturne", 2: "Walter", 3: "Una"})
        self.assertEqual(final, second)

    def test_builtin_packs_switch_into_each_other_without_mixing_pawns(self):
        packs = {x["id"]: {key: row["name"] for key, row in x["pawns"].items()} for x in population.packs() if x["builtin"] and not x.get("error")}
        self.assertGreaterEqual(len(packs), 2)
        hunters = sorted(set.intersection(*(set(m) for m in packs.values())))
        every = list(packs.values())
        for source_id, source in packs.items():
            chars = {i: source[key] for i, key in enumerate(hunters, 1)}
            owner = {i: key for i, key in enumerate(hunters, 1)}
            for target_id, target in packs.items():
                # Худший случай: ни таблицы id, ни файла прошлого запуска.
                renames, final, found = population.plan_renames(hunters, target, chars, set(), {}, every)
                self.assertEqual({cid: key for key, cid in found.items()}, owner, f"{source_id} -> {target_id}")
                self.assertEqual(final, {key: target[key] for key in hunters}, f"{source_id} -> {target_id}")
                self.assertEqual({cid: target[owner[cid]] for cid in renames}, renames)

    def test_name_taken_by_a_player_keeps_the_pawn_as_is(self):
        chars = {1: "Kuzya", 2: "Vovan"}
        renames, final, _found = population.plan_renames(self.HUNTERS, {"Kuzya": "Tinkerbolt", "Vovan": "Grumbler", "Freya": "Hero"},
                                                        chars, {"tinkerbolt", "hero"}, {}, [])
        self.assertEqual(renames, {2: "Grumbler"})
        # Пешки без персонажа: желаемое имя занято игроком — сервер создаст её под ключом.
        self.assertEqual(final, {"Kuzya": "Kuzya", "Vovan": "Grumbler", "Freya": "Freya"})

    def test_swap_and_chain_are_planned_and_a_blocked_link_stops_the_chain(self):
        chars = {1: "Kuzya", 2: "Vovan", 3: "Freya"}
        renames, _final, _found = population.plan_renames(self.HUNTERS, {"Kuzya": "Vovan", "Vovan": "Kuzya"}, chars, set(), {}, [])
        self.assertEqual(renames, {1: "Vovan", 2: "Kuzya"})
        # Vovan не может уйти (его имя занято игроком) — значит, и Kuzya не может занять «Vovan».
        renames, final, _found = population.plan_renames(self.HUNTERS, {"Kuzya": "Vovan", "Vovan": "Taken"}, chars, {"taken"}, {}, [])
        self.assertEqual(renames, {})
        self.assertEqual(final, {"Kuzya": "Kuzya", "Vovan": "Vovan", "Freya": "Freya"})

    def test_one_character_is_never_claimed_by_two_pawns(self):
        _renames, _final, found = population.plan_renames(self.HUNTERS, {}, {5: "Shared"}, set(), {}, [{"Kuzya": "Shared"}, {"Vovan": "Shared"}])
        self.assertEqual(len(found), 1)


class VariablesCheck(unittest.TestCase):
    def test_name_keyed_variables_and_lists_follow_the_pawn(self):
        variables = {"L2HubLife_Kuzya": "a=1", "L2HubAbsenceAway_Kuzya": "1:2:3", "L2HubLife_Vovan": "b",
                     "L2HubPhantomsActive": "Vesna;Kuzya", "L2HubTwinks": "Kuzya:KuzyaShop;Vovan:VovanMule;Freya:FreyaAlt"}
        after, twins = population.plan_variables(variables, {"Kuzya": "Tinkerbolt", "Freya": "Longestnameever1"}, {"tinkerbolt", "vovan", "vovanmule"})
        self.assertEqual(after["L2HubLife_Tinkerbolt"], "a=1")
        self.assertEqual(after["L2HubAbsenceAway_Tinkerbolt"], "1:2:3")
        self.assertEqual(after["L2HubLife_Vovan"], "b")
        self.assertNotIn("L2HubLife_Kuzya", after)
        self.assertEqual(after["L2HubPhantomsActive"], "Vesna;Tinkerbolt")
        # Твинк переезжает вслед за хозяином, имя режется под 16 знаков, как в PhantomTwinks.freeName.
        self.assertEqual(after["L2HubTwinks"], "Tinkerbolt:TinkerboltShop;Vovan:VovanMule;Longestnameever1:LongestnameevAlt")
        self.assertEqual(twins, {"KuzyaShop": "TinkerboltShop", "FreyaAlt": "LongestnameevAlt"})

    def test_two_heroes_stay_one_person(self):
        """Запись «один человек — два героя» переезжает целиком: и ключ, и второй герой внутри."""
        moved = {"Kuzya": "Tinkerbolt", "Freya": "Vovan", "Vovan": "Freya"}
        after, _twins = population.plan_variables({"L2HubPerson_Kuzya": "3:Freya:1:0:120", "L2HubPerson_Vesna": "4:Vovan:0:-1:0", "L2HubPerson_Lone": "junk",
                                                   "L2HubAbsenceTwin_Kuzya": "50"}, moved, set())
        self.assertEqual(after, {"L2HubPerson_Tinkerbolt": "3:Vovan:1:0:120", "L2HubPerson_Vesna": "4:Freya:0:-1:0", "L2HubPerson_Lone": "junk",
                                 "L2HubAbsenceTwin_Tinkerbolt": "50"})

    def test_twin_keeps_its_name_when_the_new_one_is_taken(self):
        after, twins = population.plan_variables({"L2HubTwinks": "Kuzya:KuzyaShop"}, {"Kuzya": "Tinkerbolt"}, {"tinkerboltshop"})
        self.assertEqual((after["L2HubTwinks"], twins), ("Tinkerbolt:KuzyaShop", {}))

    def test_batch_output_escapes_are_undone(self):
        self.assertEqual(population._unescape(r"a\\b\tc\n"), "a\\b\tc\n")


class FilesCheck(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.game = Path(temporary.name) / "game"
        (self.game / "data").mkdir(parents=True)

    def test_overlay_round_trip_and_removal(self):
        population._write_overlay(self.game, "western", {"Kuzya": "Tinkerbolt", "Vovan": "Vovan", "Freya": "Freya"},
                                  {"Kuzya": "tink", "Freya": "frey"}, {"Kuzya": {"traits": "chatty"}, "Freya": {"bio": "plays for raids"}})
        self.assertEqual(population.names(self.game), {"Kuzya": "Tinkerbolt", "Freya": "Freya"})
        text = (self.game / "data" / population.OVERLAY).read_text(encoding="utf-8")
        self.assertIn('<pawn key="Kuzya" name="Tinkerbolt" aliases="tink" />', text)
        self.assertNotIn("Vovan", text)
        personas = {"Kuzya": {"race": "Гном", "traits": "болтун", "style": "скобочки", "aliases": "кузя"}, "Freya": {"bio": "old"}, "Vesna": {"bio": "x"}}
        merged = population.apply_personas(personas, self.game)
        self.assertEqual(merged["Tinkerbolt"], {"race": "Гном", "traits": "chatty", "style": "скобочки"})
        self.assertEqual(merged["Freya"], {"bio": "plays for raids"})
        self.assertEqual(merged["Vesna"], {"bio": "x"})
        self.assertNotIn("Kuzya", merged)
        # Возврат к исходным именам убирает оба файла.
        population._write_overlay(self.game, "default", {"Kuzya": "Kuzya"}, {}, {})
        self.assertEqual(population.names(self.game), {})
        self.assertFalse((self.game / "data" / population.PERSONAS).exists())
        self.assertIs(population.apply_personas(personas, self.game), personas)

    def test_brain_memory_follows_the_rename(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(population.paths, "DATA", Path(temporary)):
            (Path(temporary) / "brain").mkdir()
            db_path = Path(temporary) / "brain" / "h5.sqlite"
            db = sqlite3.connect(db_path)
            brain.init_db(db)
            db.execute("INSERT INTO lines (fpc, player, role, channel, text, ts) VALUES ('Kuzya', 'P', 'fpc', 'all', 'привет', 1), ('Vovan', 'P', 'fpc', 'all', 'ку', 2)")
            db.execute("INSERT INTO summaries VALUES ('Kuzya', 'P', 'старое', 1, 1), ('Vovan', 'P', 'чужое', 1, 1)")
            db.execute("INSERT INTO lessons VALUES ('Kuzya', 'вывод', 1, 20, 1)")
            db.commit()
            db.close()
            # Обмен именами: память не перемешивается.
            population._migrate_brain({"id": "h5"}, {"Kuzya": "Vovan", "Vovan": "Kuzya"})
            db = sqlite3.connect(db_path)
            self.assertEqual(dict(db.execute("SELECT fpc, text FROM lines")), {"Vovan": "привет", "Kuzya": "ку"})
            self.assertEqual(dict(db.execute("SELECT fpc, text FROM summaries")), {"Vovan": "старое", "Kuzya": "чужое"})
            self.assertEqual(db.execute("SELECT fpc FROM lessons").fetchall(), [("Vovan",)])
            db.close()


BODIES = [dict(n, classes=c) for n, c in zip(nodes(("Vesna", "companion", "", "healer"), ("Kuzya", "hunter", "", ""), ("Vovan", "hunter", "", ""),
                                                   ("Freya", "hunter", "", ""), ("Kama", "hunter", "", "")),
                                             ("10,15,16,97", "53,56,57,118", "0,1,2,88", "25,26,27,103", "124,126,130,134"))]

JAVA_BODIES = """
package org.l2jmobius.gameserver.managers.phantom;

import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public class Probe
{
	private static String row(String name, String kind, String role, String female, String hair, String classes, String x, String gear)
	{
		return "<phantom name='" + name + "' kind='" + kind + "' role='" + role + "' female='" + female + "' face='1' hairStyle='" + hair + "' hairColor='2' classes='" + classes + "' social='" + x + "' x='" + x + "' y='0' z='0'><gear grade='" + gear + "'/><gear grade='S'/></phantom>";
	}

	public static void main(String[] args) throws Exception
	{
		final String xml = "<list>" + row("Kuzya", "hunter", "DAMAGE", "false", "0", "53,56,57,118", "1", "A1") + row("Vovan", "hunter", "TANK", "false", "3", "0,4,5,90", "2", "B1") + row("Freya", "hunter", "HEALER", "true", "6", "25,29,30,105", "3", "C1") + row("Vesna", "companion", "HEALER", "true", "6", "10,15,16,97", "4", "D1") + "</list>";
		final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
		final Map<String, PhantomPopulation.Entry> entries = new LinkedHashMap<>();
		entries.put("Kuzya", new PhantomPopulation.Entry("Tink", "", "Freya", "false", "40")); // класс Фреи, но мужчина
		entries.put("Freya", new PhantomPopulation.Entry("Freya", "", "Kuzya", "", "")); // берёт исходное тело Кузи, а не новое
		entries.put("Vovan", new PhantomPopulation.Entry("Vovan", "", "Vesna", "", "")); // напарник донором не бывает
		System.out.println(PhantomPopulation.applyBodies(document, entries) + " " + PhantomPopulation.apply(document, entries));
		final Document kit = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(("<list>"
			+ row("Aaa","hunter","TANK","true","1","0,4,5,90","1","A").replace("grade='A'", "grade='A' rhand='10'")
			+ row("Bbb","hunter","TANK","true","1","0,4,5,90","2","A").replace("grade='A'", "grade='A' rhand='20'")
			+ row("Ccc","hunter","HEALER","true","1","25,29,30,105","3","A").replace("grade='A'", "grade='A' rhand='30'")
			+ "</list>").getBytes("UTF-8")));
		final Map<String, PhantomPopulation.Entry> choices = new LinkedHashMap<>();
		choices.put("Bbb", new PhantomPopulation.Entry("Bbb","","Ccc","",""));
		choices.put("Aaa", new PhantomPopulation.Entry("Aaa","","","","","A:Bbb;A:Ccc"));
		PhantomPopulation.applyBodies(kit, choices);
		if (!"20".equals(((Element) kit.getElementsByTagName("gear").item(0)).getAttribute("rhand")))
		{
			throw new AssertionError("Нужен исходный образец той же ветки");
		}
		final NodeList nodes = document.getElementsByTagName("phantom");
		for (int i = 0; i < nodes.getLength(); i++)
		{
			final Element n = (Element) nodes.item(i);
			final StringBuilder sb = new StringBuilder();
			for (String a : new String[] {"name", "kind", "role", "female", "hairStyle", "classes", "social", "x", "startLevel"})
			{
				sb.append(n.getAttribute(a)).append('|');
			}
			System.out.println(sb + ((Element) n.getElementsByTagName("gear").item(0)).getAttribute("grade") + "|" + n.getElementsByTagName("gear").getLength());
		}
	}
}
"""


class BodiesCheck(unittest.TestCase):
    """Тело набора — только новой пешке: созданные остаются собой при любом наборе."""

    def test_plan_accepts_only_safe_rows(self):
        rows = {"Kuzya": {"body": {"like": "Freya", "female": False, "startLevel": 40}}, "Vovan": {"body": {"like": "Vesna", "female": True}},
                "Freya": {"body": {"like": "Freya", "startLevel": 81}}, "Kama": {"body": {"female": False, "startLevel": "9"}},
                "Vesna": {"body": {"like": "Kuzya"}}, "Ghost": {"body": {"like": "Kuzya"}}}
        bodies, problems = population.plan_bodies(BODIES, rows)
        self.assertEqual(bodies, {"Kuzya": {"like": "Freya", "female": False, "startLevel": 40}, "Vovan": {"female": True}})
        self.assertEqual(sorted(x.split(":")[0] for x in problems), ["Freya", "Freya", "Kama", "Kama", "Vovan"])
        # Пол донора-камаэля тоже не меняется: он задан классом.
        self.assertEqual(population.plan_bodies(BODIES, {"Kuzya": {"body": {"like": "Kama", "female": False}}})[0], {"Kuzya": {"like": "Kama"}})

    def test_builtin_packs_and_old_rows_have_no_bodies(self):
        for pack in population.packs():
            if pack["builtin"]:
                self.assertFalse([k for k, row in pack["pawns"].items() if "body" in row], pack["id"])

    def test_race_branch_and_purchases(self):
        nodes = population.roster(population.paths.PHANTOMS / "ct26_highfive/dist/game")
        rows = {n["name"]: n for n in nodes}
        bodies, bad = population.plan_bodies(nodes, {
            "Kuzya": {"body": {"race": "elf", "classId": 105, "female": True, "startLevel": 40}},
            "Vovan": {"body": {"race": "Dwarf", "classId": 118, "gear": {"A": "Kuzya", "S": {"rhand": 6365}}}},
        })
        self.assertFalse(bad)
        self.assertEqual(rows[bodies["Kuzya"]["like"]]["classes"], "25,29,30,105")
        self.assertTrue(bodies["Kuzya"]["female"])
        self.assertEqual(bodies["Kuzya"]["startLevel"], 40)
        self.assertIn("A:Kuzya", bodies["Vovan"]["gear"])
        sample = bodies["Vovan"]["gear"].split("S:")[-1]
        self.assertEqual(rows[sample]["gear"]["S"]["rhand"], "6365")
        self.assertEqual(population.settle_bodies({}, bodies, {"Vovan"}), {"Vovan": bodies["Vovan"]})

    def test_refuse_wrong_race_gear_or_branch(self):
        nodes = population.roster(population.paths.PHANTOMS / "ct26_highfive/dist/game")
        for bad in ({"race":"human","classId":118}, {"classId": True}, {"race":"ogre"}, {"gear":{"S":"Vovan"}},
                    {"gear":{"A":{"chest":True}}}, {"gear":{"B":{"chest":9999999}}}, {"gear":{"Z":"Kuzya"}}):
            bodies, errors = population.plan_bodies(nodes, {"Kuzya":{"body":bad}})
            self.assertTrue(errors, bad)
            self.assertFalse(bodies)
        old = population.roster(population.paths.PHANTOMS / "interlude/dist/game")
        self.assertTrue(population.plan_bodies(old, {"Kuzya":{"body":{"race":"kamael"}}})[1])

    def test_existing_pawn_keeps_its_body_under_any_pack(self):
        first, second = {"Kuzya": {"like": "Freya"}, "Vovan": {"female": True}}, {"Kuzya": {"like": "Vovan"}, "Freya": {"startLevel": 40}}
        settled = population.settle_bodies(first, {}, {"Vovan"})  # Vovan уже был в мире до набора
        self.assertEqual(settled, {"Kuzya": {"like": "Freya"}})
        self.assertEqual(population.settle_bodies(second, settled, {"Vovan", "Kuzya"}), {"Kuzya": {"like": "Freya"}, "Freya": {"startLevel": 40}})
        self.assertEqual(population.settle_bodies({}, settled, {"Kuzya"}), settled)  # исходные имена вернули — тело прежнее
        self.assertEqual(population.settle_bodies(second, settled, set())["Kuzya"], {"like": "Vovan"})  # мир начат заново

    def test_sync_remembers_bodies_between_starts(self):
        """Три запуска: пешка создаётся с телом набора, остаётся с ним под другим набором и без набора. База — заглушка."""
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            game = root / "server/game"
            (game / "data").mkdir(parents=True)
            (game / "data/L2HubPhantoms.xml").write_text("<list>" + "".join(
                f'<phantom name="{n["name"]}" kind="{n["kind"]}" profile="{n["profile"]}" classes="{n["classes"]}" />' for n in BODIES) + "</list>", encoding="utf-8")
            chars, tables = {7: "Vovan"}, {}

            def query(_p, sql, **_kw):
                return [["x"]] if any(t in sql.replace("LIKE '", "").replace("'", "").split() for t in tables) else []

            def script(_p, sql, ragged=False):
                if sql.startswith("SELECT charId"):
                    return [[str(i), n] for i, n in chars.items()]
                if "SELECT pop_key, body" in sql:
                    return [[k, v] for k, v in tables[population.BODY_TABLE].items()]
                if population.BODY_TABLE in sql:
                    pairs = population.re.findall(r"\('(\w+)','((?:[^'\\]|\\.)*)'\)", sql)
                    tables[population.BODY_TABLE] = {k: v.replace("\\\\", "\\") for k, v in pairs}
                return []

            def pack(rows):
                return {"id": "mine", "pawns": {k: {"name": k, "aliases": "", "body": b} for k, b in rows.items()}}

            def start(rows):
                with patch.object(population, "resolve", return_value="mine" if rows else "default"), patch.object(population, "pack", return_value=pack(rows)), \
                        patch.object(population, "packs", return_value=[]), patch.object(population, "choice", return_value="mine"), \
                        patch.object(population.catalog, "server_dir", return_value=root / "server"), patch.object(population, "_migrate_brain"), \
                        patch.object(servers, "part_process", return_value=None), patch.object(servers, "db_query", side_effect=query), \
                        patch.object(servers, "db_script", side_effect=script):
                    population.sync({"id": "h5", "type": "mobius"}, "ru")
                path = game / "data" / population.OVERLAY
                return {el.get("key"): {k: v for k, v in el.items() if k in population.BODY_FIELDS} for el in population.ET.parse(path).getroot()} if path.is_file() else {}

            self.assertEqual(start({}), {})
            self.assertEqual(tables, {})  # мир без тел лишней таблицы не получает
            self.assertEqual(start({"Kuzya": {"like": "Freya", "female": False}, "Vovan": {"like": "Freya"}}), {"Kuzya": {"like": "Freya", "female": "false"}})
            chars[8] = "Kuzya"
            self.assertEqual(start({"Kuzya": {"like": "Vovan"}}), {"Kuzya": {"like": "Freya", "female": "false"}})
            self.assertEqual(start({}), {"Kuzya": {"like": "Freya", "female": "false"}})

    def test_language_picks_a_set_once_per_world(self):
        """Решение автора 2026-12-23: набор по языку выбирается при первом запуске мира и закрепляется; пустой после вайпа мир выбирает заново."""
        with tempfile.TemporaryDirectory() as temporary:
            root, world = Path(temporary), {"id": "h5", "type": "mobius"}
            game, chars = root / "server/game", {}
            (game / "data").mkdir(parents=True)
            (game / "config/Custom").mkdir(parents=True)
            ini = game / "config/Custom/L2HubWorld.ini"
            ini.write_bytes(b"L2HubLanguage = ru\r\n")
            (game / "data/L2HubPhantoms.xml").write_text('<list><phantom name="Kuzya" kind="hunter" /></list>', encoding="utf-8")
            sets = [{"id": x, "title": {}, "builtin": True, "pawns": {"Kuzya": {"name": name, "aliases": ""}}} for x, name in (("western", "Tink"), ("western_alt", "Copper"))]

            def script(_p, sql, ragged=False):
                if sql.startswith("SELECT 1 FROM characters"):
                    return [["1"]] if chars else []
                if sql.startswith("SELECT charId"):
                    return [[str(i), n] for i, n in chars.items()]
                for cid, name in population.re.findall(r"SET char_name='(\w+)' WHERE charId=(\d+)", sql):
                    chars[int(name)] = cid
                return []

            def start(lang):
                result = population.sync(world, lang)
                chars.setdefault(7, population.names(game).get("Kuzya", "Kuzya"))  # сервер создал пешку
                return result["pack"], chars[7], population._stored(world)

            with patch.object(population, "packs", return_value=sets), patch.object(population.catalog, "server_dir", return_value=root / "server"), \
                    patch.object(population.paths, "BACKUPS", root / "backups"), patch.object(population, "_migrate_brain"), \
                    patch.object(servers, "phantom_account", return_value="ph"), patch.object(servers, "part_process", return_value=None), \
                    patch.object(servers, "db_query", return_value=[]), patch.object(servers, "db_script", side_effect=script):
                self.assertEqual(start("ru"), ("default", "Kuzya", "auto:default"))
                self.assertEqual(start("en"), ("default", "Kuzya", "auto:default"))  # сменили язык окна — знакомый остался собой
                state = population.state(world, "en")
                self.assertEqual((state["choice"], state["active"], state["auto"], state["pinned"]), ("auto", "default", "default", True))
                population.set_choice(world, "western_alt")
                self.assertEqual(start("en"), ("western_alt", "Copper", "western_alt"))
                self.assertFalse(population.state(world, "en")["pinned"])
                population.set_choice(world, "auto")  # игрок сам вернул «по языку» — выбирается заново
                self.assertEqual(start("en"), ("western", "Tink", "auto:western"))
                self.assertEqual(start("ru"), ("western", "Tink", "auto:western"))
                chars.clear()  # вайп: пешек в базе нет
                self.assertEqual(start("ru"), ("default", "Kuzya", "auto:default"))
            self.assertIn(b"L2HubLanguage = ru\r\n", ini.read_bytes())

    def test_brain_knows_the_new_body(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            (game / "data").mkdir()
            population._write_overlay(game, "mine", {"Kuzya": "Kuzya", "Vovan": "Vovan"}, {}, {}, {"Kuzya": {"like": "Freya", "female": False}})
            self.assertIn('<pawn key="Kuzya" name="Kuzya" aliases="" like="Freya" female="false" />', (game / "data" / population.OVERLAY).read_text("utf-8"))
            got = population.apply_personas({"Kuzya": {"race": "Гном", "sex": "M", "class": "Maestro", "bio": "своё"},
                                             "Freya": {"race": "Эльфийка", "sex": "F", "class": "Mystic Muse", "bio": "чужое"}}, game)
            self.assertEqual(got["Kuzya"], {"race": "Эльфийка", "sex": "M", "class": "Mystic Muse", "bio": "своё"})

    @unittest.skipUnless(java_command(), "Требуется JDK 17+")
    def test_server_applies_bodies_before_names(self):
        with tempfile.TemporaryDirectory() as temporary:
            probe = Path(temporary) / "Probe.java"
            probe.write_text(JAVA_BODIES, encoding="utf-8")
            java = java_command()
            built = subprocess.run([java.with_name(java.name.replace("java", "javac")), "-encoding", "UTF-8", "-d", temporary, JAVA / "PhantomPopulation.java", probe],
                                   capture_output=True, text=True, errors="replace", timeout=120)
            self.assertEqual(built.returncode, 0, built.stderr)
            run = subprocess.run([java, "-cp", temporary, "org.l2jmobius.gameserver.managers.phantom.Probe"], capture_output=True, text=True, errors="replace", timeout=60)
            self.assertEqual(run.returncode, 0, run.stderr)
            self.assertEqual(run.stdout.split(), ["2", "1", "Tink|hunter|HEALER|false|1|25,29,30,105|1|3|40|C1|2", "Vovan|hunter|TANK|false|3|0,4,5,90|2|2||B1|2",
                                                  "Freya|hunter|DAMAGE|false|0|53,56,57,118|3|1||A1|2", "Vesna|companion|HEALER|true|6|10,15,16,97|4|4||D1|2"])


class EnglishBrainCheck(unittest.TestCase):
    def make(self):
        service = brain.Brain.__new__(brain.Brain)
        service.tl = brain.threading.local()
        service.settings = {"voice": {"live": True, "swear": True}}
        service.cfg = {"alphabet": "cyrillic"}
        service.echo = False
        return service

    def test_english_world_gets_english_voice_and_language_rule(self):
        service = self.make()
        service.tl.lang = "en"
        self.assertTrue(service.english())
        self.assertFalse(any(service.translit_nick(f"Nick{i}") for i in range(200)))
        voices = " ".join(service.voice(f"Nick{i}") for i in range(40))
        self.assertNotRegex(voices, "бля|пиздец|хз|privet")
        sent = []
        with patch.object(service, "_request_llm", side_effect=lambda msgs, *a: sent.append(msgs) or "ok"), \
                patch.object(service, "refresh", lambda: None, create=True):
            service.stats = {"errors": 0, "llmOk": True, "lastError": ""}
            try:
                service.call_llm([{"role": "system", "content": "Ты — Tink."}, {"role": "user", "content": "hi"}])
            except Exception:  # noqa: BLE001 — учёт статистики вне проверки: важен только отправленный промпт
                pass
        self.assertTrue(sent and sent[0][0]["content"].endswith(brain.LANG_EN))

    def test_russian_world_is_unchanged(self):
        service = self.make()
        service.tl.lang = ""
        self.assertFalse(service.english())
        self.assertTrue(any(service.translit_nick(f"Nick{i}") for i in range(200)))
        sent = []
        with patch.object(service, "_request_llm", side_effect=lambda msgs, *a: sent.append(msgs) or "ok"):
            service.stats = {"errors": 0, "llmOk": True, "lastError": ""}
            try:
                service.call_llm([{"role": "system", "content": "Ты — Кузя."}, {"role": "user", "content": "привет"}])
            except Exception:  # noqa: BLE001
                pass
        self.assertEqual(sent[0][0]["content"], "Ты — Кузя.")


if __name__ == "__main__":
    unittest.main()
