# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""High Five. Цены переходов у жрецов, колодец и мокрый коридор под землёй.

Вода задаётся зонами, высота дна и сами маршруты определяются на сервере.
Координаты высадки взяты из команд, которые действительно предлагает свой жрец.
"""
from collections import defaultdict
from math import dist
from pathlib import Path
import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass

Point = tuple[int, int, int]


@dataclass(frozen=True)
class Water:
    left: int
    bottom: int
    right: int
    top: int
    low: int
    high: int

    @property
    def center(self):
        return (self.left + self.right) // 2, (self.bottom + self.top) // 2

    def includes(self, x, y):
        return self.left <= x <= self.right and self.bottom <= y <= self.top

    def adjacent(self, other):
        if max(self.low, other.low) >= min(self.high, other.high):
            return False
        # Совпадения углов мало. У рукава с шахтой общая стенка и общий диапазон высот.
        x, y = self.center
        if other.left == self.right or other.right == self.left:
            return other.bottom < y < other.top
        if other.bottom == self.top or other.top == self.bottom:
            return other.left < x < other.right
        return False

    def xml(self):
        return dict(min=f"{self.left},{self.bottom},{self.low}", max=f"{self.right},{self.top},{self.high}")


def _water(path):
    zones = ET.parse(path).getroot()
    if zones.get("enabled") == "false":
        raise ValueError("Выключены водные зоны")
    for zone in zones.findall("zone[@type='WaterZone']"):
        if zone.get("shape") != "Cuboid":
            continue
        x, y = zip(*[(int(p.get("X")), int(p.get("Y"))) for p in zone.findall("node")])
        yield Water(min(x), min(y), max(x), max(y), int(zone.get("minZ")), int(zone.get("maxZ")))


def _fares(file: Path) -> dict[Point, int]:
    raw = file.read_text(encoding="utf-8-sig")
    tags = re.findall(r'<a\s+action="bypass -h npc_%objectId%_SevenSigns 11 (-?\d+) (-?\d+) (-?\d+) (\d+)">([^<]+)', raw)
    if not tags or len(tags) != raw.count("_SevenSigns 11 "):
        raise ValueError(f"Проверьте переходы у жреца в {file.name}")
    costs = {}
    for x, y, z, price, name in tags:
        target = (int(x), int(y), int(z))
        if target in costs or int(price) <= 0 or not re.search(rf"(?<!\d){price}(?!\d)", name):
            raise ValueError(f"Повтор точки или неверная цена в {file.name}, {target}")
        costs[target] = int(price)
    return costs


def _cities(data: Path, npcs):
    directory = data / "scripts/ai/others/HuntingGroundsTeleport"
    source = (directory / "HuntingGroundsTeleport.java").read_text(encoding="utf-8-sig")
    entries = re.findall(r'case (\d+):\s+case (\d+):\s+\{\s+htmltext = check \? "low_(\w+).htm" : "hg_(\w+).htm"', source)
    if not entries or len(entries) != source.count('htmltext = check ?'):
        raise ValueError("Не получилось сопоставить жрецов и страницы цен")
    seen = set()
    for a, b, name, other in entries:
        ids = (int(a), int(b))
        pair = {npcs[n].get("type"): n for n in ids}
        if other != name or set(pair) != {"DawnPriest", "DuskPriest"} or seen.intersection(ids):
            raise ValueError(f"Неоднозначная пара жрецов в {name}")
        seen.update(ids)
        regular = _fares(directory / f"hg_{name}.htm")
        discount = _fares(directory / f"low_{name}.htm")
        if regular.keys() != discount.keys():
            raise ValueError(f"Разные направления у жрецов в {name}")
        for point, full in sorted(regular.items()):
            if discount[point] > full:
                raise ValueError(f"Льготный билет дороже обычного в {name}")
            yield point, (pair["DawnPriest"], pair["DuskPriest"], full, discount[point])


def _passage(volumes, start: Point, gates: dict[int, Point]):
    # Для этого датапака берег в пределах 1000 от центра. Вторая шахта рядом требует ручной сверки.
    candidates = [v for v in volumes if dist(v.center, start[:2]) < 1000 and v.low < start[2] and abs(v.high - start[2]) < 256]
    if len(candidates) != 1:
        raise ValueError(f"Неоднозначный спуск от {start}")
    shaft = candidates[0]
    connected = [v for v in volumes if shaft.adjacent(v)]
    if len(connected) != 1:
        raise ValueError(f"Нужен один подводный коридор у {start}")
    tunnel = connected[0]
    x, y = shaft.center
    u, v = tunnel.center
    if (x == u) == (y == v):
        raise ValueError(f"Проверьте ось коридора у {start}")
    end = (tunnel.right if u > x else tunnel.left if u < x else u,
           tunnel.top if v > y else tunnel.bottom if v < y else v)
    # Проверяем высоту от дна. У Worship мокрый объём тянется до поверхности.
    # На 14 входах High Five перепад 664–669. Запас до 1024 — граница поиска для этого набора.
    matching = [key for key, (gx, gy, gz) in gates.items()
                if 0 < (gx - end[0]) * (u - x) + (gy - end[1]) * (v - y)
                and dist(end, (gx, gy)) < 1400 and 0 <= gz - tunnel.low < 1024]
    if len(matching) != 1:
        raise ValueError(f"Не удалось сверить коридор от {start} с привратником")
    return matching[0], shaft, tunnel


def journeys(data: Path, npcs, catalog: bytes) -> bytes:
    gates = {}
    for dungeon in ET.fromstring(catalog).findall("dungeon"):
        door = dungeon.find("entrance")
        number = int(door.get("id"))
        if number in gates:
            raise ValueError(f"Повтор входа {number}")
        gates[number] = tuple(map(int, door.get("at").split(",")))
    trips = defaultdict(list)
    for point, terms in _cities(data, npcs):
        trips[point].append(terms)
    volumes = list(_water(data / "zones/water.xml"))
    root = ET.Element("travel")
    root.append(ET.Comment(" L2Hub. Вычислено по данным High Five в tools/catacomb_journeys.py. "))
    used = set()
    for point, terms in sorted(trips.items()):
        gate, shaft, tunnel = _passage(volumes, point, gates)
        if gate in used:
            raise ValueError(f"У входа {gate} несколько берегов")
        used.add(gate)
        route = ET.SubElement(root, "route", gate=str(gate), shore=",".join(map(str, point)))
        ET.SubElement(route, "shaft", **shaft.xml())
        ET.SubElement(route, "tunnel", **tunnel.xml())
        for dawn, dusk, price, reduced in sorted(terms):
            ET.SubElement(route, "priest", dawn=str(dawn), dusk=str(dusk), price=str(price), gnosis=str(reduced))
    if used != gates.keys() or not used:
        raise ValueError(f"Нет маршрута к входам {sorted(gates.keys() - used)}")
    ET.indent(root, space="\t")
    return ET.tostring(root, encoding="utf-8", xml_declaration=True) + b"\n"
