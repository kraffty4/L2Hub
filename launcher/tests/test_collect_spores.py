# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Обычное название задания 313 в русском клиенте помечено как завершённое."""
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from l2hub.patching import apply_file, parse_patch

PATCHES = Path(__file__).resolve().parents[2] / "patches/ct26_highfive"


class CollectSpores(unittest.TestCase):
    def test_russian_title_only(self):
        patch = PATCHES / "0814-collect-spores-title.patch"
        part, = parse_patch(patch.read_bytes())
        self.assertIsNone(part.old)
        self.assertEqual(part.new, "dist/game/data/lang/ru/NpcStringLocalisation.xml")
        raw = apply_file(None, part)
        root = ET.fromstring(raw)
        self.assertEqual(root.tag, "list")
        # 31302 (в процессе), остальные квесты и другие языки остаются у клиента.
        self.assertEqual([(node.tag, node.attrib) for node in root], [
            ("localisation", {"id": "31301", "translation": "Собирание спор"}),
        ])
        self.assertIsNone(apply_file(raw, part, reverse=True))
