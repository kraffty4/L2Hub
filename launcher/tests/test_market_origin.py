# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Память рынка с продавцами (docs/PHANTOMS.md, раздел 4.158): сервер пишет в log/L2HubMarket.json у каждой вещи поле origin
(сделки живых, фантомов и выдачи из воздуха) после прежних полей. Слухи мира (worldtalk.py) читают файл как раньше:
и новый, и старый без origin."""
import json
import tempfile
import unittest
from pathlib import Path

from l2hub.worldtalk import WorldTalk

OLD = {"id": 955, "name": "Scroll: Enchant Weapon (D-Grade)", "percent": 4, "average": 48000.0, "last": 47000, "deals": 7,
       "units": 7, "pressure": 0.2100, "at": 1765800000000, "shortageUntil": 0}


def write(folder: Path, items: list[dict]) -> None:
    # Как PhantomMarketMemory.save: одна вещь — одна строка.
    rows = ",\n".join(json.dumps(item, separators=(",", ":"), ensure_ascii=False) for item in items)
    (folder / "L2HubMarket.json").write_text('{"updated":1765800000000,"items":[\n' + rows + "\n]}\n", encoding="utf-8")


class MarketOrigin(unittest.TestCase):
    def ask(self, items: list[dict]) -> str:
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            write(folder, items)
            return WorldTalk(folder, {}).asked("почём scroll enchant?", 30)

    def test_new_file_with_origin(self):
        item = {**OLD, "origin": {"player": 2, "phantom": 1, "system": 4}}
        self.assertIn("Scroll: Enchant Weapon (D-Grade) около 48000 адены (+4 % к обычной)", self.ask([item]))

    def test_old_file_without_origin(self):
        self.assertIn("Scroll: Enchant Weapon (D-Grade) около 48000 адены (+4 % к обычной)", self.ask([OLD]))


if __name__ == "__main__":
    unittest.main()
