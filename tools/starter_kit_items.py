# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Учебные наборы Alt+B в High Five, docs/PHANTOMS.md 4.104.

    python -X utf8 tools/starter_kit_items.py <папка data сборки> [<файл>]

Таблица постоянных номеров в StarterKitItems.java. В stats/items берём оригиналы без custom.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

H5 = Path(__file__).resolve().parents[1] / "phantoms/ct26_highfive"
RULES = H5 / "java/org/l2jmobius/gameserver/managers/world/StarterKitItems.java"
TARGET = H5 / "dist/game/data/stats/items/custom/L2HubStarterKits.xml"
OFF = ("is_tradable", "is_dropable", "is_sellable", "is_depositable", "is_freightable", "enchant_enabled", "element_enabled")
# Обмен камаэльского оружия не должен возвращать обычную продаваемую вещь.
REMOVE = {*OFF, "displayId", "price", "crystal_count", "change_weaponId", "for_npc"}


def numbers(field="ORIGINALS"):
    text = RULES.read_text(encoding="utf-8")
    first = int(re.search(r"int FIRST = (\d+);", text)[1])
    ids = list(map(int, re.findall(r"\d+", re.search(field + r" =\s*\{([\d,\s]+)};", text)[1])))
    if not ids or len(ids) != len(set(ids)):
        raise ValueError("Пустой или повторяющийся номер в StarterKitItems")
    return dict(enumerate(ids, first))


def check_pair(old, shown):
    """Модель проверяется отдельно в обеих системах клиента. Здесь ловим подмену пары в датапаке."""
    def signature(node):
        sets = {s.get("name"): s.get("val") for s in node.findall("set")}
        keys = ("icon", "bodypart", "crystal_type", "armor_type", "weapon_type", "default_action",
                "etcitem_type", "soulshots", "spiritshots", "damage_range", "magic_weapon", "handler")
        stats = tuple(ET.canonicalize(ET.tostring(child), strip_text=True) for child in node.findall("stats"))
        return node.get("type"), [sets.get(k) for k in keys], stats

    prefix = "Mysterious " if old.get("type") == "EtcItem" else "Common Item - "
    if (not shown.get("name", "").startswith(prefix) or signature(old) != signature(shown)
            or any(shown.find(f"set[@name='{k}']") is not None for k in ("duration", "time", "mana", "life_time", "displayId"))):
        raise ValueError(f"Не совпали свойства {old.get('id')} и {shown.get('id')} для показа в клиенте")


def build(data):
    copies = numbers()
    display = numbers("DISPLAY")
    if display.keys() != copies.keys():
        raise ValueError("Разная длина ORIGINALS и DISPLAY")
    wanted = set(copies.values()) | set(display.values())
    sources = {}
    for path in sorted((data / "stats/items").glob("*.xml")):
        for node in ET.parse(path).getroot().findall("item"):
            source = int(node.get("id"))
            if source in copies:
                raise ValueError(f"Номер {source} уже занят в {path.name}")
            if source in wanted:
                if source in sources:
                    raise ValueError(f"Два оригинала {source}")
                sources[source] = node
    for path in sorted((data / "stats/items/custom").rglob("*.xml")):
        if path.name.lower() == TARGET.name.lower():
            continue
        for node in ET.parse(path).getroot().findall("item"):
            if int(node.get("id")) in copies:
                raise ValueError(f"Учебный номер {node.get('id')} уже занят в custom/{path.name}")
    if missing := wanted - sources.keys():
        raise ValueError(f"Нет оригиналов для учебных вещей: {sorted(missing)}")

    root = ET.Element("list", {"xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance", "xsi:noNamespaceSchemaLocation": "../../../xsd/items.xsd"})
    root.append(ET.Comment(" Учебные вещи Alt+B. Собраны tools/starter_kit_items.py, руками не править. "))
    for number, source in copies.items():
        old = sources[source]
        shown = sources[display[number]]
        if shown is not old:
            check_pair(old, shown)
        new = ET.SubElement(root, "item", {**old.attrib, "id": str(number)})
        for entry in old.findall("set"):
            if entry.get("name") not in REMOVE:
                new.append(entry)
        for name, value in (("displayId", display[number]), ("price", 0), *((key, "false") for key in OFF)):
            ET.SubElement(new, "set", {"name": name, "val": str(value)})
        for child in old:
            if child.tag != "set":
                new.append(child)
    ET.indent(root, "\t")
    return '<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n"


if __name__ == "__main__":
    target = Path(sys.argv[2]) if len(sys.argv) > 2 else TARGET
    target.write_bytes(build(Path(sys.argv[1])).encode("utf-8"))
    print(target, "собран")

