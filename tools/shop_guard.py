# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Оружие NPC и аномалии в продаже. Запускать на dist/game/data после применения патчей.

python -X utf8 tools/shop_guard.py <каталог данных хроники>
Учитываются и обычные торговцы, и GM-магазин, в том числе списки без кнопок.
"""

import argparse
import math
import re
import statistics
import xml.etree.ElementTree as ET
from collections import defaultdict
from dataclasses import dataclass
from pathlib import Path

STATS = {"pAtk", "mAtk", "pDef", "mDef", "sDef"}
TEMPORARY = {1303, 1305}  # Lance, Knife для Kamex с физической атакой 30 000
SERVICE = re.compile(r"\b(?:monsters? only|exclusive to monsters?|for monsters?|for npcs?|npc only)\b|\(not used\)", re.I)
MON_ICON = re.compile(r"weapon_monster|(?:^|[._])mon_", re.I)
# На снаряжении питомцев тоже есть for_npc. Не путать его с оружием монстров.
PET_WEAPONS = {2505, 3439, *range(3902, 3912), *range(3920, 3926), *range(5176, 5182), *range(5187, 5192), *range(9656, 9662)}
FANGS = {3910, 3911, *range(9656, 9662)}
HERO = {*range(6611, 6622), 9388, 9389, 9390}
# У мечей без ранга в High Five 89 сувениров с физической атакой 1. Даже обычный Long Sword выходит за 4 медианы.
# Не убираем сувениры из подсчёта. Проверенные исключения действуют только при той же паре значений (pAtk, mAtk).
SWORDS = {
    (17, 21): {3925, 5176},
    (18, 21): {1142},
    (19, 24): {5177, 5187},
    (21, 12): {1333},
    (21, 27): {5178, 5188},
    (22, 6): {1295, 1296, 1297, 1298},
    (23, 18): {3904},
    (23, 30): {5179, 5189},
    (24, 17): {2, 120, 121, 2915, 7821, 10479},
    (25, 34): {5180, 5190},
    (27, 37): {5181, 5191},
    (29, 17): {3027},
    (31, 21): {68, 4219, 6354, 13154},
    (31, 24): {3905},
    (38, 21): {5284},
    (40, 30): {3906},
    (41, 51): {14629},
    (49, 36): {3907},
    (51, 38): {14621},
    (58, 42): {3908},
    (62, 38): {14622},
    (69, 50): {3909},
}


@dataclass
class Template:
    name: str
    kind: str
    settings: dict[str, str]
    stats: dict[str, float]

    def group(self, stat):
        return stat, self.settings.get("crystal_type", "NONE"), self.settings.get("weapon_type") or self.settings.get("bodypart")


def templates(data):
    items = {}
    for path in sorted((data / "stats/items").rglob("*.xml")):
        # Не итерируем вложенные item: например, содержимое капсулы ссылается на чужой шаблон.
        for item in ET.parse(path).findall("item"):
            values = {}
            for node in item.findall("stats/*"):
                key = node.get("stat") or node.get("type")
                if key in STATS:
                    value = float(node.get("val") or node.text)
                    if not math.isfinite(value):
                        raise ValueError(f"{path.name}, {item.attrib['id']}, {key}")
                    values[key] = value
            settings = {e.get("name"): e.get("val") for e in item.findall("set")}
            items[int(item.attrib["id"])] = Template(item.get("name", ""), item.get("type", ""), settings, values)
    return items


def offers(data):
    for directory, tag in (("multisell", "production"), ("buylists", "item")):
        for path in sorted((data / directory).rglob("*.xml")):
            for row in ET.parse(path).iter(tag):
                if row.get("id"):
                    yield int(row.attrib["id"]), path.relative_to(data).as_posix()


def forbidden(number, item):
    if number in TEMPORARY:
        return True
    if item is None:
        return False
    if SERVICE.search(item.name):
        return True
    if item.kind not in ("Weapon", "Armor"):
        return False
    if MON_ICON.search(item.settings.get("icon", "")) or item.name in {"Lizardspear", "Draconic Peltast Weapon"}:
        return True
    return item.kind == "Weapon" and item.settings.get("for_npc", "").lower() == "true" and number not in PET_WEAPONS


def medians(items):
    groups = defaultdict(list)
    for item in items.values():
        for stat, value in item.stats.items():
            groups[item.group(stat)].append(value)
    return {key: statistics.median(values) for key, values in groups.items()}


def allowed(number, item, stat, value):
    if stat in ("pAtk", "mAtk") and item.kind == "Weapon":
        if number in FANGS and item.settings.get("for_npc") == "true":
            return True
        if number in HERO and item.name.startswith("Infinity "):
            return True
        if item.group(stat)[1:] == ("NONE", "SWORD"):
            return number in SWORDS.get((item.stats.get("pAtk"), item.stats.get("mAtk")), ())
    if item.settings.get("crystal_type", "NONE") != "NONE":
        return False
    # Отдельные штатные предметы без грейда. Для них важны номер, имя, конкретный стат и его значение.
    return (number, item.name, stat, value) in {
        (14674, "Santa Claus' Tallum Blade*Damascus", "mAtk", 51),
        (93295, "Queen Ant's Stone Breaker", "pAtk", 271),
        (93295, "Queen Ant's Stone Breaker", "mAtk", 182),
        (97452, "Heavenly Cloak", "pDef", 30),
        (99504, "Heavenly Cloak", "pDef", 30),
    }


def violations(items, sales):
    typical = medians(items)
    for number, path in sales:
        item = items.get(number)
        if forbidden(number, item):
            yield f"{path}  {number}  {item.name if item else '?'}  служебный предмет"
        if item is None:
            continue
        for stat, value in item.stats.items():
            key = item.group(stat)
            middle = typical.get(key)
            if middle is not None and value > 4 * middle and not allowed(number, item, stat, value):
                yield f"{path}  {number}  {item.name}  {key[1]}/{key[2]}  {stat} {value:g}, медиана {middle:g}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path, help="каталог dist/game/data")
    args = parser.parse_args()
    for part in ("stats/items", "buylists", "multisell"):
        if not (args.data / part).is_dir():
            parser.error(f"Нет {part}")
    items = templates(args.data)
    sales = list(offers(args.data))
    if not items or not sales:
        parser.error("Нет шаблонов или товаров")
    issues = list(violations(items, sales))
    for line in issues:
        print(line)
    print(f"Шаблонов {len(items)}, предложений {len(sales)}, замечаний {len(issues)}")
    return 1 if issues else 0


if __name__ == "__main__":
    raise SystemExit(main())
