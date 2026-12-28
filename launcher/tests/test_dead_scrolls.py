# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Магазины High Five не продают свитки, которые в этой хронике ничего не точат: кристальные отключены самой игрой, а GM-шоп, медали и коины их продавали (замечание соавтора, 2026-12-27)."""
import os
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DATA = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers") / "ct26_highfive/server/game/data"
PATCH = ROOT / "patches/ct26_highfive/0796-enchant-stones-for-dead-scrolls.patch"
COINS = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubX10Shop.xml"
CRYSTAL = {957, 958, 953, 954, 949, 950, 731, 732, 961, 962}
STONES = set(range(12362, 12372))
SOLD = re.compile(r'<(?:production|item) id="(\d+)"')


class DeadScrolls(unittest.TestCase):
    def test_stones_instead_of_crystal_scrolls(self):
        added = "\n".join(row[1:] for row in PATCH.read_text(encoding="utf-8").splitlines() if row.startswith("+") and not row.startswith("+++"))
        removed = {int(x) for x in SOLD.findall("\n".join(row[1:] for row in PATCH.read_text(encoding="utf-8").splitlines() if row.startswith("-") and not row.startswith("---")))}
        self.assertEqual(removed, CRYSTAL)
        self.assertEqual({int(x) for x in SOLD.findall(added)}, STONES | set(range(6569, 6579)))
        # Купленные раньше меняются один к одному на благословенные того же грейда и вида.
        swap = re.findall(r'<item>\n\s*<ingredient id="(\d+)" count="1" />[^\n]*\n\s*<production id="(\d+)" count="1" />[^\n]*\n\s*</item>', added)
        self.assertEqual({int(a): int(b) for a, b in swap if a != "6393"}, {957: 6575, 958: 6576, 953: 6573, 954: 6574, 949: 6571, 950: 6572, 731: 6569, 732: 6570, 961: 6577, 962: 6578})
        self.assertEqual(added.count("<item>"), added.count("</item>"))
        coins = {int(x) for x in SOLD.findall(COINS.read_text(encoding="utf-8"))}
        self.assertEqual((coins & CRYSTAL, STONES - coins), (set(), set()))

    def test_every_sold_scroll_enchants(self):
        """Любой свиток в лавках — из таблицы заточки: закомментированная строка в ней — это «не точит»."""
        if not (DATA / "stats/items").is_dir():
            self.skipTest("нет собранного сервера")
        bare = lambda path: re.sub(r"<!--.*?-->", "", path.read_text(encoding="utf-8", errors="replace"), flags=re.S)
        works = {int(x) for x in re.findall(r'<enchant id="(\d+)"', bare(next(DATA.rglob("EnchantItemData.xml"))))}
        scrolls = set()
        for path in (DATA / "stats/items").glob("*.xml"):
            for item in re.split(r"(?=<item id=)", bare(path)):
                if 'val="EnchantScrolls"' in item:
                    scrolls.add(int(re.match(r'<item id="(\d+)"', item)[1]))
        self.assertGreater(len(scrolls & works), 40)
        self.assertLessEqual(CRYSTAL, scrolls - works)
        shops = [COINS]
        gm = DATA / "multisell/custom/50039931.xml"
        if gm.is_file() and "12362" in gm.read_text(encoding="utf-8"):  # стоит уже новая сборка
            shops += [*(DATA / "multisell").rglob("*.xml"), *(DATA / "buylists").rglob("*.xml")]
        dead = {path.name: sorted({int(x) for x in SOLD.findall(bare(path))} & (scrolls - works)) for path in shops}
        self.assertEqual({name: ids for name, ids in dead.items() if ids}, {})


if __name__ == "__main__":
    unittest.main()
