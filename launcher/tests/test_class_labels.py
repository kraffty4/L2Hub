# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Окна фантомов и лаунчер пользуются одним справочником профессий."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import api

TABLE = "core/dist/game/data/L2HubClassNames.properties"
OLD = ("ct26_highfive", "interlude", "epilogue")


class ClassLabelsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.classes = {0: "Fighter", 1: "Warrior", 11: "Wizard", 240: "Custom"}
        xml = self.root / "game/data/stats/players/classList.xml"
        xml.parent.mkdir(parents=True)
        xml.write_text("<list>" + "".join(
            f'<class classId="{i}" name="{name}"/>' for i, name in self.classes.items()
        ) + "</list>", encoding="utf-8")

    def labels(self, cid, lang, world=False):
        p = {"id": "test" if world else cid, "chronicle": cid, "world": world, "server": str(self.root)}
        with patch.object(api.i18n, "lang", return_value=lang):
            return api._class_names(p)

    def test_class_numbers(self):
        path = api.paths.PHANTOMS / TABLE
        entries = [line for line in path.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
        labels = api._ini_values(path)
        self.assertEqual(len(entries), 103)
        self.assertEqual(set(map(int, labels)), {*range(58), *range(88, 119), *range(123, 137)})
        self.assertTrue(all(name and name == name.strip() for name in labels.values()))
        for i, name in {10: "Мистик", 20: "Рыцарь Евы", 44: "Боец", 123: "Грешник", 124: "Грешница",
                        125: "Солдат", 126: "Надзиратель", 135: "Инспектор", 136: "Арбитр"}.items():
            self.assertEqual(labels[str(i)], name)

    def test_only_classes_in_this_build(self):
        for cid in OLD:
            for world in (False, True):
                with self.subTest(chronicle=cid, world=world):
                    self.assertEqual(self.labels(cid, "ru", world), {0: "Воин", 1: "Воитель", 11: "Маг", 240: "Custom"})
                    self.assertEqual(self.labels(cid, "en", world), self.classes)

    def test_other_chronicles_keep_their_names(self):
        for cid in ("classic_tales", "ess_crow", "custom"):
            for lang in ("ru", "en"):
                for world in (False, True):
                    with self.subTest(chronicle=cid, lang=lang, world=world):
                        self.assertEqual(self.labels(cid, lang, world), self.classes)

    def test_unavailable_or_incomplete_table(self):
        with patch.object(api.paths, "PHANTOMS", self.root):
            self.assertEqual(self.labels("ct26_highfive", "ru"), self.classes)
            path = self.root / TABLE
            path.parent.mkdir(parents=True)
            path.write_bytes(b"0=\xff")
            self.assertEqual(self.labels("ct26_highfive", "ru"), self.classes)
            path.write_text("0=Воин\n1=  \n", encoding="utf-8")
            self.assertEqual(self.labels("ct26_highfive", "ru"), {**self.classes, 0: "Воин"})
