# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Вещи «Голодных игр» High Five (docs/PHANTOMS.md, 4.235): копии обычных вещей каждого грейда под своими номерами.

Номер вещи — метка арены: всё, что с этими номерами осталось в сумке после ивента, обрыва или перезапуска, сервер убирает, поэтому
со своими вещами их не спутать. Клиент видит displayId, то есть обычную вещь. Копии нельзя передать, продать, выбросить, сдать на склад,
разбить на кристаллы и точить; цены и веса у них нет.

    python -X utf8 tools/x10_hunger_items.py <папка data сборки> [<файл>]   — пересобрать (без файла — в модуль High Five)
"""
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

TARGET = Path(__file__).resolve().parents[1] / "phantoms/ct26_highfive/dist/game/data/stats/items/custom/L2HubX10Hunger.xml"
FIRST, STEP, POTION = 40100, 20, 40200  # те же числа — в X10HungerRules
TIERS = ("D", "C", "B", "A", "S")
# Порядок мест общий с X10HungerRules.Slot.
SLOTS = (
    ("SWORD", "Weapon", {"weapon_type": "SWORD", "bodypart": "rhand"}, "pAtk"),
    ("BIG_SWORD", "Weapon", {"weapon_type": "SWORD", "bodypart": "lrhand"}, "pAtk"),
    ("DAGGER", "Weapon", {"weapon_type": "DAGGER", "bodypart": "rhand"}, "pAtk"),
    ("STAFF", "Weapon", {"weapon_type": "BLUNT", "bodypart": "rhand", "is_magic_weapon": "true"}, "mAtk"),
    ("FISTS", "Weapon", {"weapon_type": "DUALFIST", "bodypart": "lrhand"}, "pAtk"),
    ("SPEAR", "Weapon", {"weapon_type": "POLE", "bodypart": "lrhand"}, "pAtk"),
    ("DUALS", "Weapon", {"weapon_type": "DUAL", "bodypart": "lrhand"}, "pAtk"),
    ("RAPIER", "Weapon", {"weapon_type": "RAPIER"}, "pAtk"),
    ("ANCIENT_SWORD", "Weapon", {"weapon_type": "ANCIENTSWORD"}, "pAtk"),
    ("SHIELD", "Armor", {"bodypart": "lhand", "armor_type": None}, "sDef"),
    ("HELMET", "Armor", {"bodypart": "head"}, "pDef"),
    ("GLOVES", "Armor", {"bodypart": "gloves"}, "pDef"),
    ("BOOTS", "Armor", {"bodypart": "feet"}, "pDef"),
    ("HEAVY_CHEST", "Armor", {"bodypart": "chest", "armor_type": "HEAVY"}, "pDef"),
    ("HEAVY_LEGS", "Armor", {"bodypart": "legs", "armor_type": "HEAVY"}, "pDef"),
    ("LIGHT_CHEST", "Armor", {"bodypart": "chest", "armor_type": "LIGHT"}, "pDef"),
    ("LIGHT_LEGS", "Armor", {"bodypart": "legs", "armor_type": "LIGHT"}, "pDef"),
    ("ROBE_CHEST", "Armor", {"bodypart": "chest", "armor_type": "MAGIC"}, "pDef"),
    ("ROBE_LEGS", "Armor", {"bodypart": "legs", "armor_type": "MAGIC"}, "pDef"),
)
DROP = {"crystal_count", "price", "weight", "enchant_enabled", "element_enabled", "change_weaponId", "is_tradable", "is_dropable",
        "is_sellable", "is_depositable", "is_destroyable", "is_freightable", "time", "duration", "displayId", "for_npc"}
OFF = ("is_tradable", "is_dropable", "is_sellable", "is_depositable", "is_freightable", "enchant_enabled", "element_enabled")


def sets(node):
    return {s.get("name"): s.get("val") for s in node.findall("set")}


def stat(node, name):
    return next((float(s.text) for s in node.findall("stats/stat") if s.get("type") == name), 0.0)


def ordinary(node, own):
    """Обычная вещь из лавки или дропа: с ценой, передаётся, без особого свойства и срока."""
    return (int(own.get("price", 0)) > 0 and own.get("is_tradable", "true") == "true" and "time" not in own and "duration" not in own
            and (node.find("skills") is None or " - " not in node.get("name")) and own.get("enchant_enabled") == "true" and not node.get("name").startswith("Sealed"))


def copy(node, number, source):
    out = ET.Element("item", {"id": str(number), "type": node.get("type"), "name": node.get("name")})
    for s in node.findall("set"):
        if s.get("name") not in DROP:
            ET.SubElement(out, "set", {"name": s.get("name"), "val": s.get("val")})
    for name, value in [("displayId", str(source)), ("weight", "0"), ("price", "0"), *((n, "false") for n in OFF)]:
        ET.SubElement(out, "set", {"name": name, "val": value})
    # Навыки оставлены только родные: удар по площади у копья, пробой рапиры, лечение у банки.
    native = sets(node).get("weapon_type") in ("POLE", "RAPIER") or node.get("type") == "EtcItem"
    for child in node:
        if child.tag not in ("set", "capsuled_items") and (native or child.tag != "skills"):
            out.append(child)
    return out


def build(data):
    items = [n for f in sorted((data / "stats/items").glob("*.xml")) for n in ET.parse(f).getroot().iter("item")]
    root = ET.Element("list", {"xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance", "xsi:noNamespaceSchemaLocation": "../../../xsd/items.xsd"})
    root.append(ET.Comment(" L2Hub: вещи «Голодных игр», собраны tools/x10_hunger_items.py, руками не править. "))
    for tier, grade in enumerate(TIERS):
        for index, (slot, kind, want, best) in enumerate(SLOTS):
            found = []
            for node in items:
                own = sets(node)
                if node.get("type") == kind and own.get("crystal_type") == grade and all(own.get(k) == v for k, v in want.items()) and ordinary(node, own):
                    found.append((stat(node, best), -int(node.get("id")), node))
            if not found:
                raise SystemExit(f"{grade}/{slot}: в датапаке нет обычной вещи")
            node = max(found, key=lambda x: x[:2])[2]
            root.append(copy(node, FIRST + tier * STEP + index, int(node.get("id"))))
    potion = next(n for n in items if n.get("id") == "1539")
    root.append(copy(potion, POTION, 1539))
    ET.indent(root, "\t")
    return '<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n"


if __name__ == "__main__":
    target = Path(sys.argv[2]) if len(sys.argv) > 2 else TARGET
    target.write_bytes(build(Path(sys.argv[1])).encode("utf-8"))
    print(target, "собран")
