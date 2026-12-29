# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Все точки продажи Mobius, включая старые списки администратора и скрытые страницы."""

import os
import sys
import tempfile
import unittest
from pathlib import Path

from l2hub.patching import parse_patch

ROOT = Path(__file__).resolve().parents[2]
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
CHRONICLES = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")
sys.path.insert(0, str(ROOT / "tools"))
import shop_guard as guard  # noqa: E402


def weapon(name="Sword", attack=12, grade="D", kind="SWORD"):
    return guard.Template(name, "Weapon", {"weapon_type": kind, "crystal_type": grade}, {"pAtk": attack})


class ShopGuard(unittest.TestCase):
    def test_labels(self):
        for text in ("Monster Only(A)", "For Monsters Only", "For Monster only", "Exclusive to Monsters (X)",
                     "For NPC (Dusk)", "NPC Only", "(Not used) Leather", "Lizardspear", "Draconic Peltast Weapon"):
            with self.subTest(name=text):
                self.assertTrue(guard.forbidden(123, weapon(text)))
        for text in ("Lance", "Knife", "Chrono Campana", "Warrior's Temporary Healing Potion", "Elrokian Trap"):
            self.assertFalse(guard.forbidden(123, weapon(text)))
        for number in (1303, 1305):
            self.assertTrue(guard.forbidden(number, weapon()))
            self.assertTrue(guard.forbidden(number, None))

    def test_npc_equipment(self):
        for icon in ("icon.weapon_monster_i00", "icon.weapon_mon_gracia_soldier_sword_i00", "icon.shield_mon_gracia_soldier_shield_i00"):
            self.assertTrue(guard.forbidden(1222, guard.Template("A", "Weapon", {"icon": icon}, {})))
        npc = guard.Template("A", "Weapon", {"for_npc": "True"}, {})
        self.assertTrue(guard.forbidden(5791, npc))
        self.assertFalse(guard.forbidden(3911, npc))
        self.assertFalse(guard.forbidden(12749, guard.Template("Pendant", "Armor", {"for_npc": "true"}, {})))
        self.assertTrue(guard.forbidden(3911, weapon("For NPC")))

    def test_outlier_by_grade_and_type(self):
        for stat in guard.STATS:
            with self.subTest(stat=stat):
                items = {i: weapon(attack=1, grade="S") for i in range(10)}
                items.update({i: weapon(kind="DAGGER") for i in range(10, 20)})
                items.update({i: weapon() for i in range(20, 25)})
                for i, item in items.items():
                    item.stats = {stat: 250 if i < 20 else 5}
                items[23].stats = {stat: 20}
                items[24].stats = {stat: 21}
                issues = list(guard.violations(items, [(23, "ok.xml"), (24, "high.xml")]))
                self.assertEqual(len(issues), 1)
                self.assertIn("high.xml", issues[0])
                self.assertIn(stat, issues[0])

    def test_exceptions_do_not_allow_a_neighbour(self):
        items = {i: weapon() for i in range(50)}
        for number in guard.FANGS:
            items[number] = weapon("Fang", 537)
            items[number].settings["for_npc"] = "true"
        for number in guard.HERO:
            items[number] = weapon("Infinity Sword", 301)
        items[80000] = weapon("Infinity Sword", 301)
        self.assertEqual([row.split()[1] for row in guard.violations(items, [(i, "shop.xml") for i in items])], ["80000"])

    def test_low_median_and_exact_exceptions(self):
        items = {i: weapon(attack=1, grade="NONE") for i in range(100, 120)}
        items[2] = weapon("Long Sword", 24, "NONE")
        items[2].stats["mAtk"] = 17
        items[44] = weapon(attack=5, grade="NONE")
        self.assertEqual(guard.medians(items)[("pAtk", "NONE", "SWORD")], 1)
        self.assertEqual(list(guard.violations(items, [(2, "ok.xml")])), [])
        items[2].stats["pAtk"] = 25
        self.assertEqual(len(list(guard.violations(items, [(2, "new.xml"), (44, "extra.xml")]))), 2)
        for number, name, key, value in ((93295, "Queen Ant's Stone Breaker", "pAtk", 271), (99504, "Heavenly Cloak", "pDef", 30)):
            item = guard.Template(name, "Armor" if key == "pDef" else "Weapon", {}, {key: value})
            self.assertTrue(guard.allowed(number, item, key, value))
            self.assertFalse(guard.allowed(number, item, key, value + 1))

    def test_production_not_cost(self):
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp)
            for folder in ("stats/items", "buylists/custom", "multisell/custom"):
                (data / folder).mkdir(parents=True)
            (data / "stats/items/1.xml").write_text(
                '<list><item id="1" name="For NPC" type="Weapon"><stats><stat type="pAtk">300</stat></stats></item>'
                '<item id="2" name="Pack"><capsuled_items><item id="1"/></capsuled_items></item></list>', encoding="utf-8")
            (data / "multisell/custom/test.xml").write_text(
                '<list><item><ingredient id="1303"/><production id="2"/><production id="1"/></item></list>', encoding="utf-8")
            (data / "buylists/custom/buy.xml").write_text('<list><item id="1305"/></list>', encoding="utf-8")
            items = guard.templates(data)
            self.assertEqual(items[1].stats, {"pAtk": 300})
            errors = list(guard.violations(items, guard.offers(data)))
            self.assertEqual(len(errors), 2)
            self.assertIn("multisell/custom/test.xml", errors[0])
            self.assertIn("buylists/custom/buy.xml", errors[1])

    def test_patch_changes_only_offers(self):
        for cid in CHRONICLES:
            parts = parse_patch((ROOT / "patches" / cid / "0811-remove-npc-shop-items.patch").read_bytes())
            self.assertTrue(parts)
            for part in parts:
                self.assertTrue(part.path.startswith(("dist/game/data/multisell/", "dist/game/data/buylists/")), part.path)
            paths = {int(Path(part.path).stem) for part in parts}
            self.assertIn(9925, paths)
            if cid in CHRONICLES[:3]:
                self.assertTrue({9003, 9006, 50039003, 50039006, 50039925} <= paths)
            if cid == "interlude":
                self.assertTrue({30050, 50060050} <= paths)

    def test_all_sales_after_patches(self):
        for cid in CHRONICLES:
            with self.subTest(chronicle=cid):
                data = next((SERVERS / cid).glob("L2J_Mobius*/dist/game/data"), None)
                if data is None:
                    self.skipTest(f"Нужны исходники {cid} с патчами, см. L2HUB_TEST_SERVERS")
                items = guard.templates(data)
                sales = list(guard.offers(data))
                self.assertTrue({1303, 1305, 6719} <= items.keys(), "Шаблоны вещей остаются в данных")
                self.assertEqual(list(guard.violations(items, sales)), [])
                lists = {path for _, path in sales}
                for part in parse_patch((ROOT / "patches" / cid / "0811-remove-npc-shop-items.patch").read_bytes()):
                    self.assertIn(part.path.removeprefix("dist/game/data/"), lists, "Пустая страница магазина")
                self.assertIn(5817, {i for i, path in sales if path.endswith("/0009925.xml")})


if __name__ == "__main__":
    unittest.main()
