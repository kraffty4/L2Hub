# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Напарники в наборах населения (docs/POPULATION.md): имя набора — только пока напарник не создан и игрок не назвал его сам.
Заодно вкладка «Напарники» (имя в мире и режим) и теги приказов у мозгов."""
import json
import re
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api, brain, population, servers
from tests.test_clan_recruit_result import JAVA, java_command

ROOT = Path(__file__).resolve().parents[2]
ROSTER = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubPhantoms.xml"
WANTED = {"healer": {"name": "Lily", "aliases": "lil;vova", "bio": "heals"}, "paladin": {"name": "Bulwark", "aliases": ""}}
NODES = [{"name": n, "kind": k, "aliases": a, "profile": p, "classes": ""} for n, k, a, p in (
    ("Vesna", "companion", "весна", "healer"), ("Oplot", "companion", "", "paladin"), ("Bezklyucha", "companion", "", ""), ("Vova", "hunter", "", ""))]

PROBE = """
package org.l2jmobius.gameserver.managers.phantom;
import java.io.ByteArrayInputStream;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;
public class Probe {
	public static void main(String[] args) throws Exception {
		final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(args[0].getBytes("UTF-8")));
		final Map<String, PhantomPopulation.Entry> rows = new LinkedHashMap<>();
		for (int i = 1; i < args.length; i++) { final String[] v = args[i].split(":", -1); rows.put(v[0], new PhantomPopulation.Entry(v[1], v[2])); }
		System.out.println(PhantomPopulation.applyCompanions(document, rows));
		final NodeList nodes = document.getElementsByTagName("phantom");
		for (int i = 0; i < nodes.getLength(); i++) { final Element n = (Element) nodes.item(i); System.out.println(n.getAttribute("name") + "|" + n.getAttribute("legacyNames") + "|" + n.getAttribute("aliases")); }
	}
}
"""


def plan(named=None, stored=None, made=(), wanted=WANTED, known=(WANTED,), taken=("vova", "vesna", "oplot")):
    got = population.plan_companions(NODES, wanted, list(known), named or {}, stored or {}, set(made), set(taken))
    return {k: v["name"] for k, v in got.items()}


class PlanTest(unittest.TestCase):
    def test_new_companions_get_pack_names(self):
        self.assertEqual(plan(), {"healer": "Lily", "paladin": "Bulwark"})
        row = population.plan_companions(NODES, WANTED, [], {}, {}, set(), {"vova"})["healer"]
        self.assertEqual((row["key"], row["aliases"]), ("Vesna", "lil"))  # прозвище-тёзка пешки ушло бы не тому

    def test_player_choice_wins(self):
        self.assertEqual(plan(named={"healer": "MyHealer", "paladin": ""}), {"paladin": "Bulwark"})

    def test_created_companion_keeps_its_name(self):
        # Создан под исходным именем — набор его не трогает; без файла номеров узнаём по персонажу в базе.
        self.assertEqual(plan(stored={"healer.id": "7", "healer.name": "Vesna"}), {"paladin": "Bulwark"})
        self.assertEqual(plan(made={"vesna"}), {"paladin": "Bulwark"})
        # Создан под именем набора — остаётся при нём и под другим набором, и без набора.
        self.assertEqual(plan(stored={"healer.id": "7", "healer.name": "Lily"}, wanted={}), {"healer": "Lily"})
        self.assertEqual(plan(stored={"healer.id": "7", "healer.name": "Lily"}, wanted={"healer": {"name": "Rose", "aliases": ""}}), {"healer": "Lily"})

    def test_taken_name_is_left(self):
        self.assertEqual(plan(taken=("lily",)), {"paladin": "Bulwark"})


    def test_character_that_may_be_a_pawn_is_not_taken(self):
        # Под именем набора в базе уже кто-то есть, и так зовут пешку одного из наборов: это может быть она.
        got = population.plan_companions(NODES, WANTED, [], {}, {}, {"lily", "bulwark"}, set(), {"lily"})
        self.assertEqual({k: v["name"] for k, v in got.items()}, {"paladin": "Bulwark"})
        # Созданный под ним сам — остаётся при своём.
        got = population.plan_companions(NODES, WANTED, [], {}, {"healer.id": "7", "healer.name": "Lily"}, {"lily"}, set(), {"lily"})
        self.assertEqual(got["healer"]["name"], "Lily")


class ThiefTest(unittest.TestCase):
    """Персонаж напарника не достаётся пешке, как бы его ни звали (находка 27 ревью 1.7.0)."""

    def aside(self, chars, stored=None, copies=None, named=None, ids=None, current=None):
        return population.companion_characters(NODES, chars, ids or {}, current or {}, named or {}, stored or {}, copies or {})

    def test_whose_character_it_is(self):
        self.assertEqual(self.aside({7: "Lily"}, {"healer.id": "7", "healer.name": "Lily"}), {7})
        self.assertEqual(self.aside({7: "Older"}, {"healer.id": "7", "healer.name": "Lily", "healer.old": "Oldest;Older"}), {7})
        self.assertEqual(self.aside({7: "Pawny"}, {"healer.id": "7", "healer.name": "Lily"}), set())  # номер от другой базы
        self.assertEqual(self.aside({7: "Purrfect", 8: "Vesna", 9: "Mine"}, copies={"healer.2": "Purrfect"}, named={"healer": "Mine"}), {7, 8, 9})
        # Записан за пешкой или ходил ею в прошлый запуск — пешка.
        self.assertEqual(self.aside({7: "Purrfect"}, copies={"healer.2": "Purrfect"}, ids={"Vova": 7}), set())
        self.assertEqual(self.aside({7: "Purrfect"}, copies={"healer.2": "Purrfect"}, current={"Vova": "Purrfect"}), set())

    def test_rename_skips_it_and_the_pawn_gets_another_name(self):
        for wanted, legacy in (({"Vova": "Lily"}, []), ({}, [{"Vova": "Lily"}])):
            stolen = population.plan_renames(["Vova"], wanted, {7: "Lily"}, set(), {}, legacy)
            self.assertEqual(stolen[2], {"Vova": 7})  # так было бы без защиты
            renames, final, found = population.plan_renames(["Vova"], wanted, {7: "Lily"}, set(), {}, legacy, None, {7})
            self.assertEqual((renames, final, found), ({}, {"Vova": "Vova"}, {}))

    def test_whole_start_leaves_the_companion_alone(self):
        """sync целиком: пешка Vova в другом наборе — Lily, а под этим именем в базе напарник."""
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary) / "game"
            for folder in ("data", "config/Custom"):
                (game / folder).mkdir(parents=True)
            (game / "data/L2HubPhantoms.xml").write_text("<list>" + "".join(f'<phantom name="{n["name"]}" kind="{n["kind"]}" profile="{n["profile"]}" classes="0" />' for n in NODES) + "</list>", encoding="utf-8")
            (game / "data/L2HubPersonalCompanions.properties").write_text("healer.id=7\nhealer.name=Lily\n", encoding="utf-8")
            sent = []

            def script(_p, sql, ragged=False):
                sent.append(sql)
                return [["7", "Lily"]] if sql.startswith("SELECT charId") else [["Lily"]] if sql.startswith("SELECT char_name") and "<>" not in sql else []

            mine = {"id": "mine", "pawns": {"Vova": {"name": "Vic", "aliases": ""}}, "companions": WANTED}
            other = {"id": "other", "pawns": {"Vova": {"name": "Lily", "aliases": ""}}, "companions": {}}
            with patch.object(population, "resolve", return_value="mine"), patch.object(population, "pack", return_value=mine), patch.object(population, "packs", return_value=[mine, other]), \
                    patch.object(population.catalog, "server_dir", return_value=Path(temporary)), patch.object(population, "_migrate_brain"), \
                    patch.object(servers, "part_process", return_value=None), patch.object(servers, "db_query", return_value=[]), patch.object(servers, "db_script", side_effect=script):
                population.sync({"id": "h5", "type": "mobius"}, "en")
            self.assertFalse([s for s in sent if "UPDATE characters" in s or "REPLACE INTO" in s])
            self.assertEqual(population.names(game), {"Vova": "Vic", "Vesna": "Lily", "Oplot": "Bulwark"})


class PacksTest(unittest.TestCase):
    def test_companions_and_pawns_never_share_a_name(self):
        """Имена и прозвища напарников всех наборов и имена копий — ни у одной пешки ни в одном наборе и ни в одной таблице."""
        source = (JAVA / "PersonalNamePool.java").read_text(encoding="utf-8")
        ready, first, last = (re.search(rf'"{k}","([^"]+)"', source).group(1).lower().split(";") for k in ("PreferredNames", "Prefixes", "Suffixes"))
        copies = {*ready, *(a + b for a in first for b in last)}
        packs = [population.load_pack(population.BUILTIN / f"{x}.json") for x in ("western", "western_alt")]

        def words(rows):
            return {w for r in rows for w in (r["name"].lower(), *r["aliases"].split(";")) if w}
        mates = copies.union(*(words(p["companions"].values()) for p in packs))
        table = [n for f in (ROOT / "phantoms").glob("*/dist/game/data/L2HubPhantoms.xml") for n in population.roster(f.parents[1])]
        self.assertFalse(mates & words(dict(n, aliases=population._aliases(n["aliases"])) for n in table))
        for p in packs:
            self.assertFalse(mates & words(p["pawns"].values()), p["id"])
            self.assertEqual(len(words(p["companions"].values())), sum(1 + len([a for a in r["aliases"].split(";") if a]) for r in p["companions"].values()), p["id"])

    def test_builtin_packs_name_every_companion_once(self):
        nodes = population.roster(ROSTER.parents[1])
        profiles = {n["profile"] for n in nodes if n["profile"]}
        self.assertEqual(len(profiles), 23)
        for pack_id in ("western", "western_alt"):
            pack = population.load_pack(population.BUILTIN / f"{pack_id}.json")
            self.assertEqual(set(pack["companions"]), profiles, pack_id)
            pawns = {row["name"].lower() for row in pack["pawns"].values()}
            got = population.plan_companions(nodes, pack["companions"], [], {}, {}, set(), {n["name"].lower() for n in nodes} | pawns)
            self.assertEqual(set(got), profiles, pack_id)
            for row in pack["companions"].values():
                self.assertFalse(re.search("[а-яё]", json.dumps(row, ensure_ascii=False)), row["name"])
                self.assertTrue(row["traits"] and row["style"] and row["bio"])


class FilesTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.server = Path(temporary.name)
        self.game = self.server / "game"
        for folder in ("data", "log", "config/Custom"):
            (self.game / folder).mkdir(parents=True)

    def test_overlay_and_personas(self):
        rows = population.plan_companions(NODES, WANTED, [], {}, {}, set(), set())
        population._write_overlay(self.game, "mine", {"Vova": "Vova"}, {}, {}, {}, rows)
        self.assertEqual(population.names(self.game), {"Vesna": "Lily", "Oplot": "Bulwark"})
        self.assertEqual(population.companion_names(self.game), {"healer": "Lily", "paladin": "Bulwark"})
        personas = population.apply_personas({"Vesna": {"race": "Человек", "bio": "лечит", "aliases": "весна"}}, self.game)
        # Под обоими именами: сервер мог назвать напарника иначе.
        self.assertEqual(personas["Lily"], {"race": "Человек", "bio": "heals"})
        self.assertEqual(personas["Vesna"]["bio"], "лечит")

    def test_name_in_the_world(self):
        (self.game / "config/Custom/PersonalCompanionNames.ini").write_text("# healer = No\nhealer = Mine\nbuffer =\n", encoding="utf-8")
        (self.game / "data/L2HubPersonalCompanions.properties").write_text("#x\npaladin.id=9\npaladin.name=Bastion2\nbuffer.name=Gone\n", encoding="utf-8")
        self.assertEqual(population.companion_names(self.game), {"healer": "Mine", "paladin": "Bastion2"})

    def test_window_shows_name_and_mode(self):
        (self.game / "data/L2HubPhantoms.xml").write_text("<list>" + "".join(
            f'<phantom name="{n["name"]}" kind="{n["kind"]}" profile="{n["profile"]}" role="TANK" classes="" />' for n in NODES) + "</list>", encoding="utf-8")
        (self.game / "data/L2HubPersonalCompanions.properties").write_text("paladin.id=9\npaladin.name=Bastion2\n", encoding="utf-8")
        (self.game / "log" / api.HUNTERS_STATUS).write_text(json.dumps({"companions": [{"name": "Bastion2", "owner": "Hero", "mode": "HUNT", "armed": False, "mana": False}]}), encoding="utf-8")
        window = api.Api.__new__(api.Api)
        with patch.object(api.catalog, "profile", return_value={"id": "h5"}), patch.object(api.catalog, "server_dir", return_value=self.server), \
                patch.object(api, "_class_names", return_value={}), patch.object(servers, "db_ready", return_value=False), patch.object(api.Api, "running", return_value="h5"):
            items = {i["profile"]: i for i in window.companions("h5")["items"]}
        self.assertEqual((items["paladin"]["name"], items["paladin"]["owner"], items["paladin"]["mode"]), ("Bastion2", "Hero", "HUNT"))
        self.assertEqual((items["healer"]["name"], items["healer"]["mode"]), ("Vesna", ""))

    @unittest.skipUnless(java_command(), "Требуется JDK 17+")
    def test_server_keeps_the_old_name_for_search(self):
        probe = self.server / "Probe.java"
        probe.write_text(PROBE, encoding="utf-8")
        java = java_command()
        built = subprocess.run([java.with_name(java.name.replace("java", "javac")), "-encoding", "UTF-8", "-d", self.server, JAVA / "PhantomPopulation.java", probe],
                               capture_output=True, text=True, errors="replace", timeout=120)
        self.assertEqual(built.returncode, 0, built.stderr)
        xml = "<list><phantom name='Vesna' profile='healer' aliases='ves'/><phantom name='Oplot' profile='paladin'/><phantom name='Vova' kind='hunter'/></list>"
        run = subprocess.run([java, "-cp", self.server, "org.l2jmobius.gameserver.managers.phantom.Probe", xml, "healer:Lily:lil", "paladin:Vova:"],
                             capture_output=True, text=True, errors="replace", timeout=60)
        self.assertEqual(run.returncode, 0, run.stderr)
        # Имя, занятое пешкой, не выдаётся; исходное имя остаётся в прежних: персонаж под ним найдётся.
        self.assertEqual(run.stdout.split(), ["1", "Lily|Vesna|ves;lil", "Oplot||", "Vova||"])


class BrainTagsTest(unittest.TestCase):
    def tags(self, role, cls):
        return brain.phantom_tags({"channel": "party", "player": {"owner": True}, "phantom": {"role": role, "class": cls}})

    def test_server_knows_who_is_armed(self):
        def tags(cls, armed):
            return brain.phantom_tags({"channel": "party", "player": {"owner": True}, "phantom": {"role": "BUFFER", "class": cls, "armed": armed}})
        # Певец до 40-го и охотник-Prophet с дубиной дерутся; Overlord, взявший посох, — нет. Список классов — только для старого модуля.
        for cls, armed in (("ELVEN_KNIGHT", True), ("ORC_SHAMAN", True), ("PROPHET", True), ("OVERLORD", False)):
            self.assertEqual("HUNT" in tags(cls, armed), armed, cls)
        self.assertNotIn("HUNT", brain.phantom_tags({"channel": "party", "player": {"owner": True}, "phantom": {"role": "HEALER", "class": "ELDER", "armed": True}}))
        chat = (JAVA / "PhantomChat.java").read_text(encoding="utf-8")
        self.assertIn('"\\"armed\\":").append(PersonalRoles.armed(phantom, template))', chat)

    def test_orders_offered_to_the_model(self):
        self.assertIn("MANA", self.tags("HEALER", "SHILLIEN_ELDER"))
        self.assertNotIn("MANA", self.tags("HEALER", "BISHOP"))
        self.assertIn("HUNT", self.tags("BUFFER", "BLADEDANCER"))
        self.assertNotIn("HUNT", self.tags("BUFFER", "PROPHET"))
        for tag in self.tags("HEALER", "ELDER") + self.tags("BUFFER", "WARCRYER"):
            self.assertIn(tag, brain.TAG_HELP)


if __name__ == "__main__":
    unittest.main()
