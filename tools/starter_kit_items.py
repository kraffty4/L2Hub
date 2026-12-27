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


def numbers():
    text = RULES.read_text(encoding="utf-8")
    first = int(re.search(r"int FIRST = (\d+);", text)[1])
    ids = list(map(int, re.findall(r"\d+", re.search(r"ORIGINALS =\s*\{([\d,\s]+)};", text)[1])))
    if not ids or len(ids) != len(set(ids)):
        raise ValueError("Пустой или повторяющийся номер в StarterKitItems")
    return dict(enumerate(ids, first))


def build(data):
    copies = numbers()
    wanted = set(copies.values())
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
        new = ET.SubElement(root, "item", {**old.attrib, "id": str(number)})
        for entry in old.findall("set"):
            if entry.get("name") not in REMOVE:
                new.append(entry)
        for name, value in (("displayId", source), ("price", 0), *((key, "false") for key in OFF)):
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

