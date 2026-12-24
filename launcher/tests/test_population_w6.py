"""Шестая волна пешек High Five: шесть недостающих веток (docs/POPULATION.md, «Шестая волна»), их вещи, роли и английские наборы."""
import collections
import hashlib
import json
import os
import re
import shutil
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import fake_players as fp  # noqa: E402

from l2hub import modes  # noqa: E402

MODULE = ROOT / "phantoms/ct26_highfive/dist/game/data"
XSD = ROOT / "phantoms/core/dist/game/data/xsd/L2HubPhantoms.xsd"
OTHERS = ("interlude", "epilogue", "classic_tales", "ess_crow")
WAVE = fp.HUNTERS_H5_W6
NEW = {p["name"] for p in WAVE}
# Датапак сборки не в git: из другого дерева его папку servers можно назвать переменной.
DATAPACK = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers") / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive/dist/game/data"

# Ветка → роль, оружие и броня. Броня профета на D — лёгкая: на тяжёлую у него пассивка только с 40-го.
BRANCHES = {
    (10, 15, 17, 98): ("BUFFER", "SWORD", "lrhand", "HEAVY", False),
    (18, 19, 21, 100): ("BUFFER", "SWORD", "rhand", "HEAVY", True),
    (31, 32, 34, 107): ("BUFFER", "DUAL", "lrhand", "HEAVY", False),
    (49, 50, 51, 115): ("BUFFER", "BLUNT", "rhand", "HEAVY", True),
    (49, 50, 52, 116): ("BUFFER", "SWORD", "lrhand", "HEAVY", False),
    (123, 125, 128, 132): ("DAMAGE", "RAPIER", "rhand", "LIGHT", False),
    (124, 126, 129, 133): ("DAMAGE", "RAPIER", "rhand", "LIGHT", False),
}
# Записи первых 1100 охотников (дом, внешность, вещи, черты): живые миры созданы по ним. Меняешь их намеренно — обнови сумму (2026-12-23: Elrokian Trap у булавочников заменена настоящей булавой).
BEFORE = 1100
BEFORE_SHA = "ea946ea8fe26517353ceb6e93304e185156b367d0e450bfe17d0a65d198068cd"


def table(chronicle):
    path = ROOT / "phantoms" / chronicle / "dist/game/data/L2HubPhantoms.xml"
    return [p for p in ET.parse(path).getroot().iter("phantom") if p.get("kind") == "hunter"]


def chain(node):
    return tuple(int(c) for c in node.get("classes").split(","))


HUNTERS = table("ct26_highfive")


class Roster(unittest.TestCase):
    def test_wave_is_the_tail_and_earlier_pawns_did_not_move(self):
        names = [p.get("name") for p in HUNTERS]
        self.assertEqual(names[BEFORE:], [p["name"] for p in WAVE])
        before = b"".join(ET.tostring(p) for p in HUNTERS[:BEFORE])
        self.assertEqual(hashlib.sha256(re.sub(rb"\s+", b" ", before)).hexdigest(), BEFORE_SHA)

    def test_other_chronicles_have_no_wave(self):
        for chronicle in OTHERS:
            self.assertFalse(NEW & {p.get("name") for p in table(chronicle)}, chronicle)

    def test_shares(self):
        by = collections.defaultdict(list)
        for p in HUNTERS[BEFORE:]:
            by[branch_of(p)].append(p)
        self.assertEqual(len(by), 6)
        for branch, group in by.items():
            world = [p for p in group if p.get("reserve") != "true"]
            adults = [int(p.get("startLevel")) for p in world if p.get("startLevel")]
            self.assertIn(len(world), range(35, 39), branch)
            self.assertEqual(len(group) - len(world), 4, branch)
            self.assertEqual(len(adults), 12, branch)
            self.assertEqual(len(set(adults)), 12, f"{branch}: взрослые разных уровней")
            self.assertTrue(min(adults) < 40 and max(adults) >= 76, branch)
            self.assertFalse([p.get("name") for p in group if p.get("reserve") == "true" and p.get("startLevel")], branch)
            women = sum(p.get("female") == "true" for p in world)
            if branch[0] == "KAMAEL":
                self.assertEqual(women * 2, len(world))
            else:
                self.assertGreater(women, len(world) / 4, branch)

    def test_roles_pass_the_schema(self):
        text = XSD.read_text(encoding="utf-8")
        allowed = set(re.findall(r'enumeration value="([A-Z]+)"', text))
        for p in HUNTERS[BEFORE:]:
            self.assertEqual(p.get("role"), BRANCHES[chain(p)][0], p.get("name"))
            self.assertIn(p.get("role"), allowed)
            if chain(p)[0] in (123, 124):  # у камаэлей пол задан классом
                self.assertEqual(p.get("female"), "true" if chain(p)[0] == 124 else "false", p.get("name"))
        # У прежних веток роли те же: танк, хилер, остальные — дамагеры.
        self.assertEqual({p.get("role") for p in HUNTERS[:BEFORE]}, {"TANK", "HEALER", "DAMAGE"})

    def test_names_and_nicks_are_free(self):
        everyone = [p for p in ET.parse(MODULE / "L2HubPhantoms.xml").getroot().iter("phantom")]
        fakes = json.loads((MODULE / "L2HubFakePersonas.json").read_text(encoding="utf-8"))["personas"]
        names = collections.Counter([p.get("name").lower() for p in everyone] + [n.lower() for n in fakes])
        self.assertEqual([n for n, c in names.items() if c > 1], [])
        old = {a for p in everyone if p.get("name") not in NEW for a in (p.get("aliases") or "").lower().split(";")}
        old |= {a for v in fakes.values() for a in (v.get("aliases") or "").lower().split(";")}
        mine = collections.Counter(a for p in WAVE for a in p["aliases"].split(";"))
        self.assertEqual([a for a, c in mine.items() if c > 1 or a in old], [])
        for p in WAVE:
            self.assertRegex(p["name"], r"^[A-Za-z][A-Za-z0-9]{2,15}$")
            self.assertTrue(p["aliases"], p["name"])

    def test_characters_are_different_people(self):
        for field in ("traits", "style", "bio"):
            values = [p[field] for p in WAVE]
            self.assertEqual(len(set(values)), len(values), field)
            # Не под копирку: одинаковое начало фразы — не больше чем у трёх.
            starts = collections.Counter(" ".join(v.lower().split()[:3]) for v in values)
            self.assertLessEqual(starts.most_common(1)[0][1], 3, (field, starts.most_common(3)))
        personas = json.loads((MODULE / "L2HubPhantomPersonas.json").read_text(encoding="utf-8"))["personas"]
        for p in WAVE:
            self.assertEqual(personas[p["name"]]["traits"], p["traits"])
            self.assertNotRegex(" ".join((p["traits"], p["style"], p["bio"])), r"(?i)танатос|thanatos")
            for key in ("social", "temper", "risk"):
                node = HUNTERS[BEFORE + WAVE.index(p)]
                self.assertEqual(float(node.get(key)), p.get(key, 1), (p["name"], key))


def branch_of(node):
    """Ветка для счёта: у Soul Breaker две цепочки классов — мужская и женская."""
    c = chain(node)
    return ("KAMAEL",) if c[0] in (123, 124) else c


class Packs(unittest.TestCase):
    """Встроенные наборы населения: каждая пешка High Five названа, и имя ни с кем не спорит."""

    def test_builtin_packs_cover_everyone(self):
        hunters = {p.get("name") for p in HUNTERS}
        for pack in ("western", "western_alt"):
            pawns = json.loads((ROOT / f"phantoms/core/populations/{pack}.json").read_text(encoding="utf-8"))["pawns"]
            self.assertEqual(sorted(hunters - pawns.keys()), [], pack)
            names = collections.Counter(r["name"].lower() for r in pawns.values())
            self.assertEqual([n for n, c in names.items() if c > 1], [], pack)
            keys = {k.lower(): k for k in pawns}
            nicks = collections.Counter(a for r in pawns.values() for a in (r.get("aliases") or "").split(";") if a)
            self.assertEqual([a for a, c in nicks.items() if c > 1], [], pack)
            # Имя прежней пешки в наборе не должно совпасть с ключом новой: персонажи опознаются и по нему (population.plan_renames).
            fresh = {k.lower() for k in NEW}
            self.assertEqual([k for k, r in pawns.items() if k not in NEW and fresh & {r["name"].lower(), *(r.get("aliases") or "").split(";")}], [], pack)
            for key in NEW:
                row = pawns[key]
                self.assertRegex(row["name"], r"^[A-Za-z][A-Za-z0-9]{2,15}$", pack)
                self.assertIn(keys.get(row["name"].lower(), key), (key,), f"{pack}: {key} назван именем другой пешки")
                for field in ("traits", "style", "bio"):
                    self.assertTrue(row[field], (pack, key, field))
                    self.assertNotRegex(row[field], r"[А-Яа-яЁё]", (pack, key, field))
                for nick in filter(None, row["aliases"].split(";")):
                    self.assertRegex(nick, r"^[a-z]{2,}$", (pack, key))


class Kits(unittest.TestCase):
    def test_prophet_wears_light_until_his_heavy_mastery(self):
        kit = fp.KITS["prophet"]
        self.assertEqual([fp.kit_at(kit, g)["armor"] for g in ("D", "C", "S84")], ["LIGHT", "HEAVY", "HEAVY"])
        self.assertEqual(fp.kit_at(fp.KITS["tank"], "D"), fp.KITS["tank"])

    def test_blanks_without_a_name_are_nobodys_weapon(self):
        """У Interlude есть булавы с именем «_» (163, 170): не берёт никто, а выбор тех, кому выпала настоящая, не сдвигается."""
        data = fp.Data.__new__(fp.Data)
        data.items = {i: {"name": n, "price": 100} for i, n in ((1, "_"), (2, "Heavy War Axe"), (3, "Art of Battle Axe"), (4, None), (5, "0"))}
        data.item_conds = {}
        for i in range(40):
            name = f"Pawn{i}"
            was, got = fp.pick([1, 2, 3, 4, 5], name, "weapon"), data.pick_weapon([1, 2, 3, 4, 5], name, None, True)
            self.assertEqual(got, was) if was in (2, 3) else self.assertIn(got, (2, 3))
        self.assertIsNone(data.pick_weapon([1, 4], "Pawn", None, True))
        for chronicle in ("ct26_highfive", *OTHERS):  # имена вещей комплекта — в комментарии строки
            text = (ROOT / "phantoms" / chronicle / "dist/game/data/L2HubPhantoms.xml").read_text(encoding="utf-8")
            kits = [k.split(", ") for k in re.findall(r"<gear [^\n]*<!-- (.*?) -->", text)]
            self.assertTrue(kits)
            self.assertEqual([k for k in kits if any(not n.strip(" _0") or n == "None" for n in k)], [], chronicle)

    @unittest.skipUnless(DATAPACK.is_dir(), "нет датапака High Five (servers/ не в git)")
    def test_every_piece_exists_and_fits(self):
        data = fp.Data(DATAPACK)
        races = {p["name"]: p for p in WAVE}
        for node in HUNTERS[BEFORE:]:
            name, classes = node.get("name"), chain(node)
            _role, weapon, hand, armor, shield = BRANCHES[classes]
            gears = node.findall("gear")
            self.assertEqual([g.get("grade") for g in gears], [g for g, _ in fp.GRADE_LEVELS], name)
            for gear in gears:
                grade, level = gear.get("grade"), int(gear.get("minLevel"))
                where = f"{name} {grade}"
                who = dict(race=races[name]["race"], sex=races[name]["sex"], level=level, cls=classes[fp.tier_index(level)])
                pieces = {slot: int(gear.get(slot)) for slot in ("rhand", "lhand", "head", "chest", "legs", "gloves", "feet") if gear.get(slot)}
                for slot, item in pieces.items():
                    self.assertIn(item, data.items, where)
                    self.assertFalse(data.npc_only(data.items[item]), f"{where}: {data.items[item]['name']}")
                    self.assertTrue(data.wearable(item, who), f"{where}: {data.items[item]['name']} не для класса {who['cls']}")
                if grade == "NONE":
                    continue  # новичок одет как только что созданный персонаж
                got = data.items[pieces["rhand"]]
                self.assertEqual((got["weapon_type"], got["bodypart"], got["crystal_type"]), (weapon, hand, grade), where)
                self.assertNotEqual(got.get("is_magic_weapon"), "true", where)
                self.assertGreater(data.stat(pieces["rhand"], "pAtk"), 0, f"{where}: {got['name']}")
                chest = data.items[pieces["chest"]]
                self.assertIn(chest["crystal_type"], (grade, "S") if grade == "S80" else (grade,), where)  # Dynasty — кристаллы S
                self.assertEqual(chest["armor_type"], "LIGHT" if (classes[2], grade) == (17, "D") else armor, where)
                self.assertEqual("lhand" in pieces, shield, where)
                self.assertEqual(int(gear.get("shots")), data.soulshot(grade), where)

    def test_window_counts_living(self):
        """Окно показывает, сколько пешек живёт в мире: запас следующего поколения — не живущие и не напарники."""
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp) / "game/data"
            data.mkdir(parents=True)
            shutil.copy(MODULE / "L2HubPhantoms.xml", data)
            with patch("l2hub.catalog.server_dir", return_value=Path(tmp)):
                got = modes.hunter_roster({"id": "x"})
        rows = table("ct26_highfive")
        living = sum(p.get("reserve") != "true" for p in rows)
        self.assertEqual((len(rows), got["hunters"]), (1345, living))
        self.assertEqual(living, 1221)
        self.assertLess(got["companions"], 100)

    def test_no_trap(self):
        """Elrokian Trap числится булавой, но бить ею нельзя: генератор её не берёт ни одному набору."""
        self.assertIn("Elrokian Trap", fp.SKIP_WEAPON_WORDS)

if __name__ == "__main__":
    unittest.main()
