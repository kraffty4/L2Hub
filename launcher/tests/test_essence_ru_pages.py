# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Русские страницы Essence: сама сверка tools/ru_pages_check.py и имена профессий в истории героев (патч 0418)."""

import contextlib
import io
import os
import re
import sys
import unittest
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import ru_pages_check as check  # noqa: E402
from l2hub.patching import parse_patch  # noqa: E402

PATCHES = ROOT / "patches" / "ess_crow"
PAGES = "dist/game/data/lang/ru/data/"
CLASS_LIST = (Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
              / "ess_crow/L2J_Mobius_Essence_10.1_SamuraiCrow/dist/game/data/stats/players/classList.xml")
# Профессии classList.xml этой сборки.
CLASSES = {*range(58), *range(88, 119), 125, 126, 127, 130, 131, 134, *range(192, 212), *range(217, 229), *range(236, 244), *range(247, 255), *range(260, 264)}


def added(name: str) -> dict[str, str]:
    """Файлы, которые патч создаёт."""
    patch = next(PATCHES.glob(f"{name}-*.patch"))
    return {file.path: b"".join(file.hunks[0][3]).decode("utf-8") for file in parse_patch(patch.read_bytes()) if file.old is None}


class RussianPagesCheck(unittest.TestCase):
    def test_check_catches_its_mutations(self):
        with contextlib.redirect_stdout(io.StringIO()) as output:
            code = check.selftest()
        self.assertEqual(code, 0, output.getvalue())

    def test_essence_glossary_and_known_list_are_readable(self):
        own, known = check.CHRONICLES["ess_crow"]
        glossary = check.Glossary(check.GLOSSARY, own)
        self.assertEqual(glossary.missing("Warehouse Keeper Rant:", "Рабочий склада Рант:"), [])
        self.assertTrue(glossary.missing("Flame Lord Kakai:", "Повелитель Пламени Какай:"))
        self.assertTrue(check.Known(known).lines)


class HeroClassNames(unittest.TestCase):
    def setUp(self):
        text = added("0418")["dist/game/data/lang/ru/HeroClassNames.properties"]
        rows = [line.split("=", 1) for line in text.splitlines()]
        self.assertEqual(len(rows), len({row[0] for row in rows}))
        self.names = {int(class_id): name for class_id, name in rows}

    def test_every_class_has_its_own_russian_name(self):
        self.assertEqual(self.names.keys(), CLASSES)
        self.assertEqual([name for name, n in Counter(self.names.values()).items() if n > 1], [])
        self.assertEqual([name for name in self.names.values() if re.search("[A-Za-z]", name) or not re.search("[А-Яа-я]", name)], [])
        self.assertEqual(self.names[263], "Самурай")

    @unittest.skipUnless(CLASS_LIST.is_file(), "нет исходников Essence")
    def test_class_ids_match_the_datapack(self):
        ids = re.findall(r'<class classId="(\d+)"', CLASS_LIST.read_text(encoding="utf-8"))
        self.assertEqual(self.names.keys(), set(map(int, ids)))

    def test_olympiad_rank_buttons_use_the_same_names(self):
        page = added("0416")[PAGES + "scripts/ai/others/OlyManager/OlyManager-rank.html"]
        buttons = {int(class_id): label for class_id, label in re.findall(r'OlyManager rank_(\d+)">([^<]*)<', page)}
        self.assertTrue(buttons)
        self.assertEqual(buttons, {class_id: self.names[class_id].replace("тёмный эльф", "т. эльф") for class_id in buttons})


if __name__ == "__main__":
    unittest.main()
