# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Последнее окно профы. Патчи проверяются и без сервера, полная сверка — по архивам и скриптам Mobius."""
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import profession_hints as hints
import ru_pages_check as checker

HOME = hints.local_home()
JAVA = hints.java_path(HOME)
COUNTS = {"ct26_highfive": (31, 28), "epilogue": (31, 28), "interlude": (29, 26)}
ORCS = {414: ("30501-03", "31978-05"), 415: ("30501-04", "31979-03"), 416: ("30502-07", "31979-03")}
READY = JAVA.is_file() and all(hints.archive(HOME, cid).is_file() for cid in COUNTS)


def patch(cid):
    path = ROOT / "patches" / cid / hints.PATCH
    return path.read_bytes() if path.exists() else b""


class HintsTest(unittest.TestCase):
    def test_both_languages(self):
        for cid, (_, count) in COUNTS.items():
            with self.subTest(chronicle=cid):
                files = hints.parse_patch(patch(cid))
                self.assertEqual(len(files), 2 * count, "не все финальные страницы получили подсказку")
                names = {x.path.removeprefix(hints.PREFIX) for x in files}
                english = {f for f in names if not f.startswith(hints.RU)}
                self.assertEqual(names, english | {hints.RU + f for f in english})
                self.assertEqual(len(english), count)
                quests = {int(Path(f).parent.name.split("_")[0][1:]) for f in english}
                expected = hints.FIRST - {408, 412}
                self.assertEqual(quests, expected - {62, 63} if cid == "interlude" else expected)
                for x in files:
                    after = b"".join(line for _, _, _, new in x.hunks for line in new)
                    self.assertEqual(after.count(b'<font color="98D8FF">'), 1, x.path)
                    self.assertIn("Смена профессии".encode() if hints.RU in x.path else b"Class transfer", after)
                    self.assertNotIn("31956-04.", x.path)

    def test_orc_endings(self):
        # У Мойры 31979-03 встречается в двух разных квестах. Обе ветки Касмана тоже нужны.
        for cid in COUNTS:
            for quest, pages in ORCS.items():
                files = [x for x in hints.parse_patch(patch(cid)) if f"/Q{quest:05}_" in x.path]
                self.assertEqual(len(files), 4, (cid, quest))
                self.assertEqual({Path(x.path).stem for x in files}, set(pages))


SECOND_PATCH = "0801-second-profession-hints.patch"


def second_patch(cid):
    path = ROOT / "patches" / cid / SECOND_PATCH
    return path.read_bytes() if path.exists() else b""


class SecondHintsTest(unittest.TestCase):
    def test_all_marks(self):
        for cid in COUNTS:
            with self.subTest(chronicle=cid):
                pages = hints.parse_patch(second_patch(cid))
                count = 25 if cid == "interlude" else 29
                self.assertEqual(len(pages), count * 2, "нет подсказок второй профессии на двух языках")
                keys = {x.path.removeprefix(hints.PREFIX) for x in pages}
                english = {key for key in keys if not key.startswith(hints.RU)}
                self.assertEqual(keys, english | {hints.RU + key for key in english})
                by_quest = {}
                for rel in english:
                    q = int(Path(rel).parent.name.split("_")[0][1:])
                    by_quest.setdefault(q, set()).add(Path(rel).stem)
                quests = set(range(211, 234))
                if cid != "interlude":
                    quests.update({60, 64, 65, 66})
                    self.assertEqual(by_quest[60], {"31092-25"})
                self.assertEqual(set(by_quest), quests)
                self.assertEqual(by_quest[216], {"30103-09a", "30103-09b"})
                self.assertEqual(by_quest[226], {"30473-06", "30473-09"})
                for page in pages:
                    added = b"".join(line for _, _, _, new in page.hunks for line in new)
                    self.assertEqual(added.count(b'<font color="98D8FF">'), 1, page.path)
                    self.assertIn(b"40", added, page.path)
                    if hints.RU not in page.path:
                        self.assertTrue(added.isascii(), page.path)


@unittest.skipUnless(READY, "нужны местные закреплённые архивы Mobius и JDK")
class DatapackTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tm = checker.load_tm(ROOT / "tools/ru_pages/tm_ct26_highfive.tsv")
        cls.glossary = checker.Glossary(checker.GLOSSARY)

    def test_all_endings(self):
        for cid, (total, changed) in COUNTS.items():
            with self.subTest(chronicle=cid):
                files = hints.sources(HOME, cid)
                routes = hints.routes(files, JAVA)
                expected, report = hints.hints(files, routes, self.tm)
                self.assertEqual(len(report), total)
                self.assertEqual(len(expected), 2 * changed)
                already = {(Path(p).parent.name.split("_")[0], Path(p).stem)
                           for p, (_, needed, _) in report.items() if not needed}
                wizard, dark = ("30414-24", "30421-16") if cid == "interlude" else ("30414-20", "30421-13")
                self.assertEqual(already, {("Q00408", wizard), ("Q00412", dark), ("Q00418", "31956-04")})
                hints.check_patch(files, expected, patch(cid))
                hints.verify_pages(expected, self.glossary)
                self.check_choices(files, routes, report, expected)

    def check_choices(self, files, routes, report, expected):
        for rel, (goal, needed, choices) in report.items():
            if not needed:
                self.assertNotIn(rel, expected)
                self.assertNotIn(hints.RU + rel, expected)
                continue
            self.assertTrue(choices, rel)
            self.assertEqual(choices, sorted(choices), rel)
            self.assertEqual(len(choices), len({npc for _, npc, *_ in choices}), rel)
            ids = [npc for _, npc, *_ in choices]
            self.assertNotIn(32160, ids)  # показывает рассказ о профессии
            self.assertNotIn(32191, ids)  # стоит вне городской зоны
            if goal in (45, 47, 50):
                self.assertEqual(set(ids), {30500, 30505, 30508, 32097})
                self.assertEqual(ids[0], 32097 if Path(rel).name.startswith("319") else 30500)
            for lang, key in (("en", rel), ("ru", hints.RU + rel)):
                before = files[key] if key in files else hints.translate(files[rel], self.tm)
                after = expected[key]
                hint, = re.findall(rb'<br><font color="98D8FF">(.*?)</font>\r?\n(?=</body>)', after)
                self.assertEqual(before, re.sub(rb'<br><font color="98D8FF">.*?</font>\r?\n(?=</body>)', b"", after))
                lines = hint.decode().split("<br1>")[1:]
                self.assertEqual(len(lines), len(ids))
                for line, (_, npc, city, title, name) in zip(lines, choices):
                    self.assertTrue(routes[lang, goal][npc], (lang, rel, npc))
                    master = f"{title} {name}"
                    if lang == "ru":
                        city, master = self.tm[city], self.tm[master + ":"].rstrip(":")
                    separator = " — " if lang == "ru" else " - "
                    self.assertEqual(line, city + separator + master)
                if lang == "en":
                    self.assertTrue(after.isascii(), key)

    def test_second_endings(self):
        # В клиенте пригодны уже существующие окна квестов High Five. Сравниваем и длину
        # сетевой строки (кодовые единицы UTF-16), и размер самих страниц с тегами.
        def units(raw):
            return len(hints.text(raw).encode("utf-16-le")) // 2

        sizes = {}
        memory = checker.load_tm(ROOT / "tools/profession_hints/interlude.tsv") | self.tm
        for cid in ("ct26_highfive", "epilogue", "interlude"):
            with self.subTest(chronicle=cid):
                files = hints.sources(HOME, cid)
                paths = hints.routes(files, JAVA, 2)
                changes, report = hints.second_hints(files, paths, self.tm)
                self.assertEqual(len(report), 25 if cid == "interlude" else 29)
                self.assertEqual(sum(len(ids) for groups in report.values() for ids in groups.values()),
                                 99 if cid == "interlude" else 134)
                hints.check_patch(files, changes, second_patch(cid))
                hints.verify_pages(changes, self.glossary)
                if cid == "ct26_highfive":
                    for prefix in ("", hints.RU):
                        pages = [v for k, v in files.items() if k.startswith(prefix + "scripts/quests/")
                                 and k.endswith((".htm", ".html"))]
                        sizes[prefix] = max(map(units, pages)), max(map(len, pages))
                for key, raw in changes.items():
                    prefix = hints.RU if key.startswith(hints.RU) else ""
                    self.assertLessEqual(units(raw), sizes[prefix][0], key)
                    self.assertLessEqual(len(raw), sizes[prefix][1], key)
                    if key in files:
                        before = files[key]
                    else:
                        self.assertEqual((cid, prefix), ("interlude", hints.RU))
                        before = hints.translate(files[key.removeprefix(prefix)], memory)
                    self.assertEqual(before, re.sub(rb'<br><font color="98D8FF">.*?</font>\r?\n(?=</body>)', b"", raw))
                self.check_second_routes(files, paths, changes, report)

    def check_second_routes(self, files, paths, changes, report):
        quests, goals = hints.requirements(files, 2)
        classes = hints.player_classes(files)
        masters = {row[0] for groups in report.values() for row in groups}
        positions = hints.positions(files, masters)
        zones = hints.towns(files)
        people = hints.people(files, masters)
        for rel, groups in report.items():
            q = int(Path(rel).parent.name.split("_")[0][1:])
            wanted = {goal for goal, nums in goals.items() if (len(nums) == 3 if q == 60 else q in nums)}
            chosen = {g: npc for (npc, *_), jobs in groups.items() for g in jobs}
            self.assertEqual(chosen.keys(), wanted, rel)
            self.assertEqual(len(chosen), sum(map(len, groups.values())), rel)
            if q == 211:
                self.assertEqual(set(chosen.values()), {31965, 32096, 31977})
            if q == 65:
                self.assertEqual(chosen, {128: 32213, 129: 32214})
            if q == 60:
                self.assertEqual({k[1] for k in groups}, {"Giran"})
                self.check_shortcut(files, quests, goals, classes, rel)
            for lang, key in (("en", rel), ("ru", hints.RU + rel)):
                hint, = re.findall(r'<font color="98D8FF">(.*?)</font>', hints.text(changes[key]))
                title, *lines = hint.split("<br1>")
                self.assertEqual(len(lines), len(groups), key)
                self.assertEqual(("три знака" if lang == "ru" else "three marks") in title, q not in (64, 65, 66))
                for line, ((npc, city, rank, name), jobs) in zip(lines, groups.items()):
                    xyz, = positions[npc]
                    actual, = [z for z in zones if hints.inside(z, *xyz)]
                    self.assertEqual(hints.short_name(actual[0]), city)
                    self.assertEqual(people[npc], (rank, name))
                    master = f"{rank} {name}"
                    if lang == "ru":
                        city, master = self.tm[city], self.tm[master + ":"].rstrip(":")
                    self.assertTrue(line.startswith(f"{city}, {master}"), line)
                    for job in jobs:
                        self.assertTrue(paths[lang, job][npc], (lang, rel, job, npc))
                        self.assertIn(hints.profession(classes[job][0], self.tm, lang == "ru"), line)

    def check_shortcut(self, files, quests, goals, classes, rel):
        page, buttons = hints.shortcut(files, quests, goals, classes)
        self.assertEqual(page, rel)
        self.assertEqual(set(buttons), {f"REPLY_{n}" for n in range(6, 37)})
        for prefix in ("", hints.RU):
            labels = {}
            for key, raw in files.items():
                if key.startswith(prefix + "scripts/quests/Q00060_") and key.endswith((".htm", ".html")):
                    for event, label in re.findall(r'Script Q00060_GoodWorksReward (REPLY_\d+)">([^<]+)</a>', hints.text(raw)):
                        labels.setdefault(event, set()).add(label.strip().rstrip("."))
            for event, goal in buttons.items():
                self.assertEqual(labels[event], {hints.profession(classes[goal][0], self.tm, bool(prefix))})

    def test_second_payment_and_buttons(self):
        files = hints.sources(HOME, "ct26_highfive")
        dialog = hints.RU + "scripts/village_master/KamaelChange2/32145-08.htm"
        files[dialog] = files[dialog].replace(b'Script KamaelChange2 128"', b'Script KamaelChange2 127"')
        # Основной класс сменится, но мастер не заберёт правильный знак.
        code = "scripts/village_master/KamaelChange2/KamaelChange2.java"
        files[code] = files[code].replace(b"takeItems(player, ORKURUS_RECOMMENDATION, -1);",
                                          b"takeItems(player, SOUL_BREAKER_CERTIFICATE, -1);")
        fighter = "scripts/village_master/ElfHumanFighterChange2/ElfHumanFighterChange2.java"
        # За Гладиатора перестали списывать третий знак. У Певца Мечей свой комплект и он доступен.
        files[fighter] = files[fighter].replace(
            b"takeItems(player, -1, MARK_OF_CHALLENGER, MARK_OF_TRUST, MARK_OF_DUELIST);",
            b"takeItems(player, -1, MARK_OF_CHALLENGER, MARK_OF_TRUST);")
        routes = hints.routes(files, JAVA, 2)
        self.assertFalse(routes["en", 2])
        self.assertIn(30109, routes["ru", 21])
        self.assertIn(32213, routes["en", 128])
        self.assertNotIn(32213, routes["ru", 128])
        self.assertIn(32214, routes["ru", 129])
        self.assertFalse(routes["en", 127])
        with self.assertRaises(ValueError):
            hints.second_hints(files, routes, self.tm)

        # Выдача в Q60 подменена комплектом Полководца, хотя результатом остаётся то же окно.
        script = "scripts/quests/Q00060_GoodWorksReward/Q00060_GoodWorksReward.java"
        files[script] = files[script].replace(b"giveItems(player, MARK_OF_DUELIST, 1)",
                                              b"giveItems(player, MARK_OF_CHAMPION, 1)", 1)
        with self.assertRaises(ValueError):
            hints.shortcut(files, *hints.requirements(files, 2), hints.player_classes(files))

    def test_missing_button(self):
        files = hints.sources(HOME, "ct26_highfive")
        key = hints.RU + "scripts/village_master/OrcChange1/32097-04.htm"
        self.assertIn(b"Script OrcChange1 47", files[key])
        files[key] = files[key].replace(b"Script OrcChange1 47", b"Script OrcChange1 45")
        paths = hints.routes(files, JAVA)
        self.assertIn(32097, paths["en", 47])
        self.assertNotIn(32097, paths["ru", 47])
        self.assertIn(32097, paths["ru", 50])
        changes, _ = hints.hints(files, paths, self.tm)
        with self.assertRaises(ValueError):
            hints.check_patch(files, changes, patch("ct26_highfive"))


if __name__ == "__main__":
    unittest.main()
