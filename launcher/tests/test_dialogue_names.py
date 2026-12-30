# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Имена в окнах старых хроник. Проверяем номер, род, падеж, профессию и разные версии квестов."""

import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

from l2hub.patching import apply_file, parse_patch  # noqa: E402
import ru_pages  # noqa: E402
import ru_pages_check as check  # noqa: E402
import ru_pages_cloud as cloud  # noqa: E402

TM = check.TERMS / "tm_ct26_highfive.tsv"


def command(fn, *args):
    out = io.StringIO()
    with patch.object(sys, "argv", ["ru_pages", *map(str, args)]), contextlib.redirect_stdout(out):
        status = fn()
    return status, out.getvalue()


class DialogueNames(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tm = check.load_tm(TM)

    def test_guide_and_priest(self):
        self.assertEqual(self.tm["Newbie Guide:"], "Гид Новичков:")
        self.assertEqual(self.tm["Abyssal Celebrant Undrias:"], "Служитель Бездны Андриас:")
        lines = [s for key, s in self.tm.items() if "Undrias" in key]
        self.assertTrue(any("Служителю Бездны Андриасу" in s for s in lines))
        self.assertTrue(any("Служителем Бездны Андриасом" in s for s in lines))
        self.assertFalse(any("Ундриас" in s for s in lines))

    def test_guide_directions_and_quest_alias(self):
        # Кнопка 255;37 ставит радар на NPC 32178, хотя в английской реплике он Karba.
        self.assertEqual(self.tm["Marksman Karba."], "Зверолов Карвер.")
        self.assertEqual(self.tm["Marksman Carver:"], "Зверолов Карвер:")
        self.assertEqual(self.tm["Gatekeeper Rakara."], "Хранитель Портала Рагара.")
        self.assertEqual(self.tm["Listto:"], "Лиам:")
        answer, = (v for e, v in self.tm.items() if "Ask Listto," in e)
        self.assertIn("Спросите Лиама", answer)
        self.assertIn("Эй, Лиам!", answer)
        self.assertNotIn("Листто", answer)

    def test_ambiguous_titles_and_terms(self):
        terms = check.PageTerms("ct26_highfive")
        fort = "scripts/quests/Q00511_AwlUnderFoot/FortressWarden-00.htm"
        self.assertEqual(terms.speaker(fort, "Warden:"), "Тюремный Надзиратель:")
        self.assertIsNone(terms.speaker(fort.replace("00511", "00727"), "Warden:"))
        self.assertEqual(self.tm["Warden:"], "Смотритель:")
        self.assertEqual(self.tm["Tablet of Vision:"], "Камень Познания:")
        self.assertEqual(self.tm["Summoner Basillia"], "Призыватель Базилла")
        self.assertEqual(self.tm["Summoner Basillia:"], "Призыватель Базилла:")
        self.assertEqual(self.tm["Mantarasa Egg:"], "Яйцо Мантарасы:")
        self.assertTrue(any("Mantarasa Egg" in t for a, t in self.tm.items() if "Mantarasa Egg" in a and len(a) > 25))

    def test_same_header_different_masters(self):
        key = "Master Felix:"
        for chronicle in check.DIALOGUES:
            with self.subTest(chronicle=chronicle):
                terms = check.PageTerms(chronicle)
                self.assertEqual(terms.lookup("html/trainer/31277.htm", key, True), "Мастер Феликс:")
                self.assertEqual(terms.lookup("html/trainer/32565-01.htm", key, True), "Мастер Фирикс:")
                self.assertIsNone(terms.lookup("html/trainer/32565-01.htm", key, False))
                self.assertIsNone(terms.lookup("html/trainer/32565-01.htm", "Newbie Guide:", True))
                self.assertIsNone(terms.lookup("scripts/quests/Q00070_SagaOfThePhoenixKnight/11-01.htm", key, True))
        self.assertEqual(self.tm[key], "Мастер Феликс:")
        self.assertIsNone(check.page_terms("ess_crow", TM))

    def test_context_boundaries(self):
        terms = check.PageTerms("epilogue")
        key = "Book of Silence"
        self.assertEqual(terms.lookup("html/item/15538.htm", key, False), "Книга Безмолвия")
        self.assertIsNone(terms.lookup("html/item/15540.htm", key, False))
        self.assertIsNone(check.PageTerms("ct26_highfive").lookup("html/item/15538.htm", key, False))
        self.assertEqual(self.tm[key], "Древнее Забытое Писание")
        self.assertEqual(self.tm["Gatekeeper:"], "Хранитель Портала:")
        self.assertEqual(terms.speaker("scripts/instances/Kamaloka/32496.htm", "Gatekeeper:"), "Спаситель:")

    def test_trials_and_marks(self):
        for trial, mark, form in [("Trial of the Seeker", "Mark of the Seeker", "искателя"),
                                  ("Test of the Searcher", "Mark of the Searcher", "ищущего")]:
            with self.subTest(trial=trial):
                matching = [t for a, t in self.tm.items() if trial in a and mark in a]
                self.assertTrue(matching)
                for value in matching:
                    self.assertIn("Испытание " + form, value)
                    self.assertRegex(value, r"\bЗнак(?:ом|а|у|е)? " + form.capitalize() + r"\b")
        self.assertEqual(self.tm["Warlord"], "Копейщик")
        self.assertEqual(self.tm["Soul Breaker."], "Палач.")

    def test_classes_and_kamael_marks(self):
        for en, ru in {"Duelist": "Дуэлист", "Dreadnought": "Полководец", "Warsmith": "Кузнец",
                       "Maestro": "Мастер", "Arcana Lord": "Чернокнижник", "Plainswalker": "Следопыт",
                       "Arbalester.": "Арбалетчик.", "Soul Hound": "Инквизитор"}.items():
            self.assertEqual(self.tm[en], ru)
        self.assertIn("Знак Ученика Инквизитора", self.tm["Show her your badge."])
        for en, ru in [("Badge of Inquisitor", "Знак Инквизитора Камаэль"),
                       ("Proof of the Arbalester", "Путь Арбалетчика"),
                       ("Master Lindy", "Ринди"), ("Old Castle", "Орен")]:
            matches = [translated for key, translated in self.tm.items() if en in key]
            self.assertTrue(matches, en)
            for line in matches:
                self.assertIn(ru, line)
        for job, mark in [("Берсерком", "Рекомендация Оркуруса"), ("Палачом", "Сертификат Палача"),
                          ("Арбалетчиком", "Знак Инквизитора Камаэль")]:
            self.assertTrue(any(job in v and mark in v for v in self.tm.values()), job)

    def test_first_class_and_profession_are_different(self):
        for label, name in (
            ("Human Fighter", "Воина"), ("Warrior", "Воителя"),
            ("Human Wizard", "Мага"), ("Elven Knight", "Светлого Рыцаря"),
            ("Elven Wizard", "Светлого Мага"), ("Elven Scout", "Разведчика"),
            ("Elven Oracle", "Оракула Евы"), ("Palus Knight", "Темного Рыцаря"),
            ("Orc Fighter", "Бойца"), ("Orc Mystic", "Адепта"), ("Dwarven Fighter", "Подмастерья"),
            ("Male Kamael Warrior", "Грешника"), ("Female Kamael Warrior", "Грешницы"),
        ):
            self.assertEqual(self.tm[f"[{label} Class Transfer]:"], f"[Смена профессии {name}]:", label)
        for label, name in (("Warrior", "Воитель"), ("Wizard", "Маг"), ("Oracle.", "Оракул Евы."),
                            ("Orc Monk", "Монах"), ("Orc Raider", "Налетчик"), ('"Warder."', '"Надзиратель."'),
                            ('"Trooper."', '"Солдат."'), ('"Judicator!"', '"Арбитр!"')):
            self.assertEqual(self.tm[label], name, label)
        self.assertIn("Инспектор", self.tm['"Inspector with no doubt."'])
        self.assertEqual(self.tm["Inspector Adler:"], "Исследователь Эдлер:")
        self.assertEqual(self.tm["Warrior, raise your sword!"], "Воин, поднимите меч!")
        self.assertEqual(self.tm["Warrior Class"], "Классы воинов")
        self.assertTrue(any("Оракулом Евы" in ru and "Лист Оракула" in ru
                            for en, ru in self.tm.items() if "Leaf of Oracle" in en))

    def test_kamael_trainer_and_client_controls(self):
        teachers = [ru for en, ru in self.tm.items() if "Kamael Soldiers and Troopers" in en]
        self.assertTrue(teachers)
        self.assertTrue(all("Грешников и Солдат" in ru for ru in teachers))
        self.assertIn("Грешницам", self.tm["(Only female Kamael Soldiers may embark on this quest.)"])
        self.assertEqual(self.tm["Private Store Action Icon"], "Значок «Личный Магазин – Продать» на вкладке «Действия»")
        for term, expected in (
            ("Trade</font>", ("«Торговля»", "«Чат»")),
            ("Party Matching</font>", ("«Подбор Группы»", "«Пригласить»", "«Сообщение»")),
            ("Target Loc.", ("«Цель»", "«Игрок»")),
            ("Misc. Settings", ("«Скриншоты»", "«Звук/Система»")),
            ("ALT+&", ("ALT+T", "«Статус персонажа»")),
        ):
            examples = [ru for en, ru in self.tm.items() if term in en]
            self.assertTrue(examples, term)
            for ru in examples:
                for value in expected:
                    self.assertIn(value, ru, term)

    def test_epilogue_clan_refusal(self):
        # Эпилог переносит ответ под блокировку. Старую формулировку нельзя оставить ни на одной стороне патча.
        filename = ROOT / "patches/epilogue/0512-native-legacy-gameplay.patch"
        part, = (p for p in parse_patch(filename.read_bytes()) if p.path.endswith("/PhantomClans.java"))
        original = (ROOT / "phantoms/core" / part.path).read_bytes()
        patched = apply_file(original, part)
        self.assertEqual(apply_file(patched, part, reverse=True), original)
        for src in (original, patched):
            self.assertIn("%s отказывается вступить в клан.", src.decode("utf-8"))
            self.assertEqual(src.count(b"String.format(declined(template), phantom.getName())"), 1)

    def test_skill_action_and_system_labels(self):
        self.assertEqual(self.tm["4. Reeling and Pumping"], "4. Подсечь и Тянуть")
        for term, labels in (
            ("convenient way of selling goods", ("«Личный Магазин – Продать»", "«Личный Магазин – Купить»")),
            ("chance for Power Strike or Power Shot", ("«Мощный Удар»", "«Мощный Выстрел»", "«Сверхудар!»")),
            ("A Mystic must pay close attention to both", ("«Сесть/Встать»",)),
        ):
            examples = [ru for en, ru in self.tm.items() if term in en]
            self.assertTrue(examples, term)
            for ru in examples:
                for label in labels:
                    self.assertIn(label, ru)

    def test_arcana_lord_and_elemental_master(self):
        for cid in check.DIALOGUES:
            terms = check.PageTerms(cid)
            changes = parse_patch((ROOT / "patches" / cid / "0219-arcana-lord-class.patch").read_bytes())
            self.assertEqual(len(changes), 2)
            for change in changes:
                rel = change.path.removeprefix("dist/game/data/")
                self.assertIn("Q00091_", rel)
                old, new = change.hunks[0][2:]
                before, after = b"".join(old), b"".join(new)
                self.assertIn(b"Elemental Master", before)
                self.assertEqual(after, before.replace(b"Elemental Master", b"Arcana Lord"))
                if cid == "interlude":
                    continue  # В этой хронике нет русского слоя саг.
                source, = (s for s in check.blocks_of(after.decode()) if "Arcana Lord" in s)
                key = check.norm(source)
                local = terms.lookup(rel, key, False)
                self.assertIn("Чернокнижником", local)
                other = rel.replace("Q00091_SagaOfTheArcanaLord", "Q00092_SagaOfTheElementalMaster")
                self.assertIsNone(terms.lookup(other, key, False))
                original = key.replace("Arcana Lord", "Elemental Master")
                self.assertIn("Мастером Стихий", self.tm[original])
                with tempfile.TemporaryDirectory() as tmp:
                    base = Path(tmp)
                    (base / "html").mkdir()
                    path = base / rel
                    path.parent.mkdir(parents=True)
                    path.write_text(f"<html><body>{key}</body></html>", encoding="utf-8")
                    russian = base / "lang/ru/data" / rel
                    russian.parent.mkdir(parents=True)
                    options = ("--tree", base, "--chronicle", cid, "--tm", TM, "--glossary", base / "empty")
                    russian.write_text(f"<html><body>{local}</body></html>", encoding="utf-8")
                    result, log = command(check.main, *options)
                    self.assertEqual(result, 0, log)
                    russian.write_text(f"<html><body>{self.tm[original]}</body></html>", encoding="utf-8")
                    result, log = command(check.main, *options)
                    self.assertEqual(result, 1, log)
                    self.assertIn("перевод по контексту", log)

    def test_collect_preserves_reviewed_names(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            tm = root / TM.name
            tm.write_text("Abyssal Celebrant Undrias:\tСлужитель Бездны Андриас:\n", encoding="utf-8")
            glossary = root / "glossary.md"
            glossary.write_text("# Словарь\n\n## Имена и термины облачного перевода\n\n"
                                "| English | Русский | Основа | Замечание |\n|---|---|---|---|\n"
                                "| Undrias | Андриас | андриас | |\n\n## Сверка по номеру\n\n"
                                "| Felix | Фирикс | фирикс | 32565 |\n", encoding="utf-8")
            folder = root / "parts/01"
            (folder / "answers").mkdir(parents=True)
            (folder / "index.json").write_text('{"kind":"text","chunks":[{"file":"one"}]}', encoding="utf-8")
            entries = {"1": "Abyssal Celebrant Undrias:", "2": "Good luck!"}
            (folder / "segments.json").write_text(json.dumps(entries), encoding="utf-8")
            (folder / "answers/one.tsv").write_text("1\tУндриас:\n2\tУдачи!\n", encoding="utf-8")
            (folder / "terms.tsv").write_text("Undrias\tУндриас\nFelix\tФеликс\nMelvin\tМелвин\n", encoding="utf-8")
            args = ("collect", "--pkg", root, "--tm", tm, "--glossary-in", glossary, "--glossary-out", glossary)
            with patch.object(cloud, "TERMS", root), patch.object(cloud.subprocess, "run") as validate:
                validate.return_value.returncode = 0
                result, log = command(cloud.main, *args)
                self.assertEqual(result, 0, log)
                self.assertEqual(check.load_tm(tm), {entries["1"]: "Служитель Бездны Андриас:", entries["2"]: "Удачи!"})
                snapshot = tm.read_bytes(), glossary.read_bytes()
                terms = glossary.read_text(encoding="utf-8")
                self.assertIn("| Undrias | Андриас |", terms)
                self.assertIn("| Felix | Фирикс |", terms)
                self.assertIn("| Melvin | Мелвин |", terms)
                self.assertNotIn("Ундриас", terms)
                self.assertNotIn("Феликс", terms)
                self.assertLess(terms.index("| Melvin |"), terms.index("## Сверка по номеру"))
                result, log = command(cloud.main, *args, "--add-only")
                self.assertEqual(result, 0, log)
                self.assertEqual(snapshot, (tm.read_bytes(), glossary.read_bytes()))
                (folder / "terms.tsv").write_text("Other\tОдин\nOther\tДругой\n", encoding="utf-8")
                result, log = command(cloud.main, *args)
                self.assertEqual(result, 1, log)
                self.assertIn("Other", log)
                self.assertEqual(snapshot, (tm.read_bytes(), glossary.read_bytes()))

    def test_actions_and_damage_to_speaker(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            src = base / "source"
            src.mkdir()
            batch = src / "batch.txt"
            paths = ["html/trainer/31277.htm", "html/trainer/32565-01.htm", "html/trainer/30130.htm"]
            batch.write_text("\n".join(paths), encoding="utf-8")
            for i, rel in enumerate(paths):
                path = src / rel
                path.parent.mkdir(parents=True, exist_ok=True)
                name = "Master Felix:" if i < 2 else "Abyssal Celebrant Undrias:"
                path.write_bytes(f'<html><body>{name}<br>\r\n<a action="bypass -h npc_%objectId%_Chat 0">%name%</a></body></html>'.encode())
            for cid in check.DIALOGUES:
                with self.subTest(chronicle=cid):
                    out = base / cid
                    opts = ("--tree", src, "--list", batch, "--chronicle", cid, "--tm", TM)
                    result, log = command(ru_pages.main, "build", *opts, "--out", out)
                    self.assertEqual(result, 0, log)
                    dest = out / "dist/game/data/lang/ru/data"
                    checker = ("--tree", src, "--chronicle", cid, "--tm", TM, "--names", "--glossary", src / "empty")
                    for rel, wanted in zip(paths, ("Мастер Феликс:", "Мастер Фирикс:", "Служитель Бездны Андриас:")):
                        content = (dest / rel).read_bytes()
                        self.assertIn(wanted.encode(), content)
                        self.assertEqual(content.split(b"<br>")[1], (src / rel).read_bytes().split(b"<br>")[1])
                        path = src / "lang/ru/data" / rel
                        path.parent.mkdir(parents=True, exist_ok=True)
                        path.write_bytes(content)
                    status, log = command(check.main, *checker)
                    self.assertEqual(status, 0, log)
                    self.assertIn("Имён NPC сверено с клиентом: 3", log)
                    just_names = ("--tree", src, "--chronicle", cid, "--names")
                    status, log = command(check.main, *just_names)
                    self.assertEqual(status, 0, log)
                    self.assertIn("Имён NPC сверено с клиентом: 3", log)
                    other = src / "lang/ru/data" / paths[1]
                    other.write_bytes((dest / paths[0]).read_bytes())
                    status, log = command(check.main, *checker)
                    self.assertEqual(status, 1, log)
                    self.assertIn("имя NPC", log)
                    status, log = command(check.main, *just_names)
                    self.assertEqual(status, 1, log)
                    self.assertIn("Мастер Фирикс:", log)
                    other.write_bytes((dest / paths[1]).read_bytes())
                    priest = src / "lang/ru/data" / paths[2]
                    priest.write_bytes(priest.read_bytes().replace("Андриас:".encode(), "Ундриас".encode()))
                    status, log = command(check.main, *checker)
                    self.assertEqual(status, 1, log)
                    self.assertIn("имя NPC", log)
                    (src / "lang").rename(out / "checked")


if __name__ == "__main__":
    unittest.main()
