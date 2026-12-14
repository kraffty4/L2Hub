"""Наборы населения: имена набора, переименование персонажей на месте, переменные мира, характеры мозгов."""

import json
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import brain, population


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
