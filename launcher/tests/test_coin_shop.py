# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Магазин за коины не печатает адену: купленное на коины и сданное NPC не дороже адены со стольких же обычных мобов (автор, 2026-12-26: «на первых уровнях подняться по баблу очень быстро»)."""
import json
import os
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

try:
    from .test_party_roles import run_java
except ImportError:
    from test_party_roles import run_java

ROOT = Path(__file__).resolve().parents[2]
H5 = ROOT / "phantoms/ct26_highfive"
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
RULES = (H5 / "java/org/l2jmobius/gameserver/managers/world/X10EventPayRules.java").read_text(encoding="utf-8")


class CoinShopTest(unittest.TestCase):
    def test_rule(self):
        run_java(self, "Check", re.sub(r"^package .*$", "", RULES, flags=re.M) + """
class Check { static void is(long want, long got) { if (want != got) throw new AssertionError(got + " вместо " + want); }
public static void main(String[] a) { is(25, X10EventPayRules.fairCoins(25, 0, 500)); is(25, X10EventPayRules.fairCoins(25, 12500, 500)); is(26, X10EventPayRules.fairCoins(25, 12501, 500)); is(5000, X10EventPayRules.fairCoins(25, 2500000, 500)); is(9, X10EventPayRules.fairCoins(3, 9, 0)); } }
""")

    def test_catalogue(self):
        """Ни у одного товара коин не дороже адены с обычного моба его уровня — при любых рейтах; уровень товара — его грейд, а не первый."""
        items = SERVERS / "ct26_highfive/server/game/data/stats/items"
        if not items.is_dir():
            self.skipTest("нет собранного сервера")
        price = {}
        for path in items.glob("*.xml"):
            for item in ET.parse(path).getroot().findall("item"):  # вложенные <item> наборов — без цены
                values = {s.get("name"): s.get("val") for s in item.iter("set")}
                price[item.get("id")] = int(values.get("price") or 0) // 2 if values.get("is_sellable", "true") == "true" else 0
        rows = [tuple(map(int, x.split(","))) for x in re.findall(r"\{(\d+, \d+, \d+, \d+, \d+)\}", RULES)]

        def mob(level):
            if level <= rows[0][0]:
                return rows[0][3]
            for (a, *_, x, _), (b, *_, y, _) in zip(rows, rows[1:]):
                if level <= b:
                    return x + (y - x) * (level - a) / (b - a)
            return rows[-1][3]
        dear = 0
        for item in ET.parse(H5 / "dist/game/data/L2HubX10Shop.xml").getroot().iter("item"):
            level, coins, sale = int(item.get("level")), int(item.get("coins")), price[item.get("id")]
            if sale > coins * 6328 * 3:
                self.assertGreaterEqual(level, 20, item.get("name"))
            # Уровень товара — его грейд: камень атрибута «первого уровня» стоил 500 коинов вместо 20.
            if 9546 <= int(item.get("id")) <= 9557:
                self.assertEqual(level, 76, item.get("name"))
            for rate in (1, 3, 5):
                worth = int(mob(level) * rate)
                self.assertLessEqual(sale / max(coins, -(-sale // worth)), worth + 1e-9, item.get("name"))
            dear += sale > coins * mob(level) * 3
        self.assertGreater(dear, 20, "правило ничего не меняет")

    def test_modes(self):
        """x10 — щедрый по замыслу, остальные режимы считают честно."""
        modes = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_text(encoding="utf-8"))
        text = json.dumps(modes, ensure_ascii=False)
        self.assertEqual(text.count('"CoinShopFairPrice": "False"'), 1)
        self.assertEqual(text.count('"CoinShopFairPrice": "True"'), 3)
        economy = (H5 / "java/org/l2jmobius/gameserver/managers/world/X10Economy.java").read_text(encoding="utf-8")
        self.assertIn("X10EventPayRules.fairCoins(coins, template.getReferencePrice() / 2L, X10World.mobAdena(level))", economy)


if __name__ == "__main__":
    unittest.main()
