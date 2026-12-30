# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Входы и зоны спавна Семи Печатей для High Five.

Вызывается из fake_players.py. Сопоставление не опирается на перевод, комментарии
к координатам или порядок номеров NPC. Проходимость проверяется отдельно на месте.
"""
import math
import re
import xml.etree.ElementTree as ET
from collections.abc import Callable
from pathlib import Path

Point = tuple[int, int, int]


def _xyz(element: ET.Element) -> Point:
    return int(element.attrib["x"]), int(element.attrib["y"]), int(element.attrib["z"])


def _actions(data: Path) -> dict[int, tuple[str, Point]]:
    actions = {}
    for path in sorted((data / "teleporters/dungeon").glob("*.xml")):
        for npc in ET.parse(path).iter("npc"):
            number = int(npc.attrib["id"])
            page = data / "html/teleporter" / f"{number}.htm"
            buttons = re.findall(r"\bnpc_%objectId%_(cata|necro|exit)\s+(\d+)\b", page.read_text(encoding="utf-8-sig"))
            if not buttons:
                continue
            places = npc.findall("teleport[@type='OTHER']/location")
            command, index = buttons[0]
            if len(set(buttons)) != 1 or number in actions or int(index) >= len(places):
                raise ValueError(f"Неоднозначный переход у привратника {number}")
            actions[number] = command, _xyz(places[int(index)])
    return actions


def _gates(data: Path) -> list[tuple[str, int, Point, Point, int, Point, Point]]:
    actions = _actions(data)
    positions = {}
    for path in sorted((data / "spawns/Others").glob("*.xml")):
        root = ET.parse(path).getroot()
        if root.get("enabled") == "false":
            continue
        for npc in root.iter("npc"):
            number = int(npc.attrib["id"])
            if number in actions:
                if number in positions:
                    raise ValueError(f"Повторный спавн привратника {number}")
                positions[number] = _xyz(npc)
    if positions.keys() != actions.keys():
        raise ValueError(f"Нет спавна привратников {sorted(actions.keys() - positions.keys())}")

    # Проверяем оба перехода. У ворот 31118 и 31124 обе стороны в одном квадрате.
    def opposite(number: int) -> int:
        command, target = actions[number]
        candidates = [i for i, (name, _) in actions.items()
                      if (command == "exit") != (name == "exit") and math.dist(target, positions[i]) <= 1250]
        if len(candidates) != 1:
            raise ValueError(f"Нет однозначной пары у привратника {number}, кандидаты {candidates}")
        return candidates[0]

    pairs = []
    for number, (command, inside) in sorted(actions.items()):
        other = opposite(number)
        if opposite(other) != number:
            raise ValueError(f"Переходы {number} и {other} не взаимны")
        if command != "exit":
            pairs.append((command, number, positions[number], inside, other, positions[other], actions[other][1]))
    return pairs


def _area(parent: ET.Element, spawn: ET.Element, npcs: dict[int, ET.Element]) -> set[tuple[int, int]]:
    name = spawn.attrib["zone"]
    areas = spawn.findall("territory")
    if len(areas) != 1:
        raise ValueError(f"У зоны {name} должна быть одна территория")
    area = areas[0]
    points = [(int(p.attrib["x"]), int(p.attrib["y"])) for p in area.findall("node")]
    # Пробы центра и отдельных частей берутся внутри выпуклого многоугольника.
    turns = [(b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0])
             for a, b, c in zip(points, points[1:] + points[:1], points[2:] + points[:2])]
    if len(points) != 4 or not (min(turns) > 0 or max(turns) < 0) or int(area.attrib["minZ"]) > int(area.attrib["maxZ"]):
        raise ValueError(f"Проверьте контур и высоту зоны {name}")
    item = ET.SubElement(parent, "area", id=name, minZ=area.attrib["minZ"], maxZ=area.attrib["maxZ"],
                         points=" ".join(f"{x},{y}" for x, y in points))
    for node in spawn.findall("npc"):
        number = int(node.attrib["id"])
        npc = npcs[number]
        ai = npc.find("ai")
        if ai is None or npc.get("type") != "Monster":
            raise ValueError(f"Нет поведения монстра {number} в зоне {name}")
        aggro = ai.get("aggroRange", "0") if ai.get("isAggressive", "true") != "false" else "0"
        ET.SubElement(item, "npc", id=str(number), level=npc.attrib["level"], count=node.get("count", "1"),
                      aggro=aggro, chase=node.attrib["chaseRange"])
    if not len(item):
        raise ValueError(f"Пустая зона спавна {name}")
    return {(x >> 15, y >> 15) for x, y in points}


def catalog(data: Path, npcs: dict[int, ET.Element], region: Callable[[int, int], str]) -> bytes:
    """Отдельная карта подземелий, без кругов обычной охоты и заранее проложенных маршрутов."""
    gates = _gates(data)
    result = ET.Element("catacombs")
    result.append(ET.Comment(" L2Hub. Входы, выходы и зоны появления. Генерирует tools/fake_players.py. "))
    names = set()
    for path in sorted((data / "spawns/Catacombs").glob("*.xml")):
        root = ET.parse(path).getroot()
        if root.get("enabled") == "false":
            continue
        dungeon = ET.SubElement(result, "dungeon", id=path.stem)
        tiles = set()
        for spawn in root.findall("spawn"):
            zone = spawn.attrib["zone"]
            if zone in names:
                raise ValueError(f"Повтор зоны {zone}")
            names.add(zone)
            tiles.update(_area(dungeon, spawn, npcs))
        # В H5 каждая группа подземных спавнов занимает один квадрат. Сверяем его с местом высадки.
        matches = [g for g in gates if tiles == {(g[3][0] >> 15, g[3][1] >> 15)}]
        if len(matches) != 1:
            raise ValueError(f"Проверьте вход в {path.stem} для квадратов {sorted(tiles)}")
        gate = matches[0]
        gates.remove(gate)
        command, entrance, outer, arrival, exit_id, inner, outside = gate
        land = region(outer[0], outer[1])
        if not land or land == "Others":
            raise ValueError(f"Не определена земля у входа {entrance}")
        dungeon.set("region", land)
        dungeon.set("action", command)
        for index, (tag, number, pos, dest) in enumerate((
            ("entrance", entrance, outer, arrival), ("exit", exit_id, inner, outside),
        )):
            dungeon.insert(index, ET.Element(tag, id=str(number), at=",".join(map(str, pos)), to=",".join(map(str, dest))))
    if gates or not names:
        raise ValueError(f"Проверьте зоны Семи Печатей, остались входы {[g[1] for g in gates]}")
    ET.indent(result, space="\t")
    return b'<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(result, encoding="utf-8") + b"\n"
