# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Рыночные площади High Five кроме Гирана: места для лавок охотников (раздел 4.240, PhantomMarketTowns).

python -X utf8 tools/market_towns.py <каталог data сервера> <геодата> <выходной xml>
python -X utf8 tools/market_towns.py <каталог data сервера> <геодата> <выходной xml> --check

Без сервера и без случайности: одни и те же данные дают тот же файл. Проверка мест — та же, что у tools/giran_seats.py и tools/town_npcs.py:
прямой путь от середины площади, ровно и без стен вокруг, вне зон «лавок нет», внутри мирной зоны, дальше радиуса сервера от NPC и городских фейков.
Сверх того — не у гейткипера, не там, куда прилетают, и не поперёк дорог: кратчайшие пути по геодате от площади ко всем NPC города и к месту прилёта.
"""
import argparse
import heapq
import math
from pathlib import Path
import sys
from xml.etree import ElementTree as ET

import town_npcs as tn

# id, гейткипер, точка «Town Square» в его списке, уровни жителей (как у tools/l2hub_town_fakes.py, верх — до предела хроники),
# имя, «в …», «на площади …», по-английски.
TOWNS = [
    ("gludio", 30256, "Gludio Town Square", 15, 40, "Глудио", "Глудио", "Глудио", "Gludio"),
    ("dion", 30059, "Dion Town Square", 20, 45, "Дион", "Дионе", "Диона", "Dion"),
    ("aden", 30848, "Aden Town Square", 55, 85, "Аден", "Адене", "Адена", "Aden"),
    ("goddard", 31275, "Goddard Town Square", 60, 85, "Годдард", "Годдарде", "Годдарда", "Goddard"),
    ("rune", 31320, "Rune Town Square", 60, 85, "Руна", "Руне", "Руны", "Rune"),
]
RADIUS = 1000        # площадь: места не дальше этого от её середины
WAYS = 2200          # до NPC не дальше этого прокладываем дороги
GATEKEEPER = 300     # до гейткипера
ARRIVAL = 180        # до точек прилёта
WAY = 56             # до дороги
NPC_RANGE = 100      # ShopMinRangeFromNpc из PrivateStoreRange.ini
SELLER = 11          # наибольший радиус столкновения персонажа, у орка
SPACING = 100        # между лавками: STORE_SPACING — 80, с запасом
SEATS = 24
MIN_SEATS = 10


def polygons(data, *types):
    """Зоны нужных видов: (имя, вид фигуры, точки, радиус, z1, z2)."""
    out = []
    for path in sorted((data / "zones").rglob("*.xml")):
        root = ET.parse(path).getroot()
        if root.get("enabled") == "false":
            continue
        for zone in root.iter("zone"):
            closed = zone.find("*[@name='allowStore'][@val='false']") is not None
            if zone.get("type") not in types and not (closed and "NoStoreZone" in types):
                continue
            points = [(int(n.get("X")), int(n.get("Y"))) for n in zone.findall("node")]
            if points:
                z1, z2 = sorted((int(zone.get("minZ")), int(zone.get("maxZ"))))
                out.append((zone.get("name"), zone.get("shape"), points, int(zone.get("rad") or 0), z1, z2))
    return out


def inside(zone, x, y, z):
    _, shape, points, radius, z1, z2 = zone
    if not z1 <= z <= z2:
        return False
    if shape == "Cylinder":
        return math.dist(points[0], (x, y)) <= radius
    if shape == "Cuboid":
        xs, ys = zip(*points)
        return min(xs) <= x <= max(xs) and min(ys) <= y <= max(ys)
    odd = False
    for (x1, y1), (x2, y2) in zip(points, points[1:] + points[:1]):
        if (y1 > y) != (y2 > y) and x < (x2 - x1) * (y - y1) / (y2 - y1) + x1:
            odd = not odd
    return odd


def arrivals(data):
    """Все точки, куда возят гейткиперы: имя → координаты."""
    out = {}
    for path in sorted((data / "teleporters").rglob("*.xml")):
        for place in ET.parse(path).getroot().iter("location"):
            out.setdefault(place.get("name") or "", set()).add(tuple(int(place.get(k)) for k in "xyz"))
    return out


def ways(geo, center):
    """Кратчайшие пути от середины площади по клеткам геодаты: клетка → (откуда, z)."""
    start = (center[0] // 16, center[1] // 16)
    height = {start: geo.cell(*center)[0]}
    cost, came, queue = {start: 0.0}, {start: None}, [(0.0, start)]
    while queue:
        spent, cell = heapq.heappop(queue)
        if spent > cost[cell]:
            continue
        x, y = cell[0] * 16 + 8, cell[1] * 16 + 8
        here = geo.cell(x, y, height[cell])
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                if not dx and not dy:
                    continue
                nxt = cell[0] + dx, cell[1] + dy
                nx, ny = nxt[0] * 16 + 8, nxt[1] * 16 + 8
                if math.dist((nx, ny), center[:2]) > WAYS:
                    continue
                need = tn._dir(dx, dy)
                there = geo.cell(nx, ny, here[0])
                if there is None or (here[1] & need) != need or abs(there[0] - here[0]) > tn.MAX_STEP_DZ * 2:
                    continue
                price = spent + math.hypot(dx, dy)
                if price < cost.get(nxt, math.inf):
                    cost[nxt], came[nxt], height[nxt] = price, cell, there[0]
                    heapq.heappush(queue, (price, nxt))
    return cost, came


def roads(geo, center, goals):
    """Клетки дорог от площади к каждому месту, до которого можно дойти."""
    cost, came = ways(geo, center)
    cells = set()
    for x, y in goals:
        near = [(math.dist((cx, cy), (x / 16, y / 16)), cost[cx, cy], (cx, cy)) for cx in range(x // 16 - 6, x // 16 + 7) for cy in range(y // 16 - 6, y // 16 + 7) if (cx, cy) in cost]
        cell = min(near)[2] if near else None
        while cell is not None and cell not in cells:
            cells.add(cell)
            cell = came[cell]
    return cells


def neighbours(data, center):
    """NPC и городские фейки площади: (x, y, z)."""
    out, closed = [], {}
    for s in tn.load_spawns(data):
        if math.dist((s["x"], s["y"]), center[:2]) > WAYS:
            continue
        if s["file"] not in closed:
            closed[s["file"]] = ET.parse(s["file"]).getroot().get("enabled") == "false"
        if not closed[s["file"]]:
            out.append((s["x"], s["y"], s["z"]))
    fakes = data / "L2HubTownFakes.xml"
    people = []
    if fakes.is_file():
        for fake in ET.parse(fakes).getroot().iter("fake"):
            for spot in fake:
                if "x" in spot.attrib:
                    at = tuple(int(spot.get(k)) for k in "xyz")
                    if math.dist(at[:2], center[:2]) <= WAYS:
                        people.append(at)
    return sorted(set(out)), sorted(set(people))


def seats(data, geo, center, gatekeeper, zones, peace, places):
    npcs, people = neighbours(data, center)
    landing = sorted({p for group in places.values() for p in group if math.dist(p[:2], center[:2]) <= WAYS})
    road = roads(geo, center, [p[:2] for p in npcs] + [p[:2] for p in landing])
    gap = NPC_RANGE + SELLER + 16
    found, why = [], {}
    cx, cy, cz = center
    reach = math.ceil(WAY / 16) + 1
    for x in range((cx - RADIUS) // 16 * 16 + 8, cx + RADIUS + 1, 16):
        for y in range((cy - RADIUS) // 16 * 16 + 8, cy + RADIUS + 1, 16):
            if math.dist((x, y), (cx, cy)) > RADIUS:
                continue
            z = tn.check_point(geo, cx, cy, cz, x, y)
            if z is None:
                reason = "geo"
            elif any(inside(zone, x, y, z) for zone in zones) or not any(inside(zone, x, y, z) for zone in peace):
                reason = "zone"
            elif math.dist((x, y), gatekeeper[:2]) < GATEKEEPER:
                reason = "gatekeeper"
            elif any(math.dist((x, y), p[:2]) < ARRIVAL for p in landing):
                reason = "arrival"
            elif any(math.dist((x, y), p[:2]) < gap for p in npcs + people):
                reason = "npc"
            elif any((x // 16 + dx, y // 16 + dy) in road and math.hypot(dx, dy) * 16 < WAY for dx in range(-reach, reach + 1) for dy in range(-reach, reach + 1)):
                reason = "road"
            else:
                reason = "free"
                found.append((round(math.dist((x, y), (cx, cy)), 1), x, y, z))
            why[reason] = why.get(reason, 0) + 1
    chosen = []
    for _, x, y, z in sorted(found):
        if len(chosen) < SEATS and all(math.dist((x, y), other[:2]) >= SPACING for other in chosen):
            chosen.append((x, y, z))
    return chosen, why


def heading(x, y, cx, cy):
    return int(math.degrees(math.atan2(cy - y, cx - x)) % 360 * 65536 / 360)


def build(data, geodata):
    geo = tn.Geo(geodata)
    places = arrivals(data)
    keepers = {s["id"]: (s["x"], s["y"], s["z"]) for s in tn.load_spawns(data)}
    zones, peace = polygons(data, "NoStoreZone"), polygons(data, "PeaceZone", "TownZone")
    lines = ['<?xml version="1.0" encoding="UTF-8"?>',
             "<!-- L2Hub: рыночные площади кроме Гирана (PhantomMarketTowns, docs/PHANTOMS.md, раздел 4.240). Собирает tools/market_towns.py, руками не править. -->", "<list>"]
    report = []
    for tid, keeper, square, low, high, ru, ru_in, ru_of, en in TOWNS:
        center = min(places[square])
        center = (*center[:2], geo.cell(*center)[0])
        found, why = seats(data, geo, center, keepers[keeper], zones, peace, places)
        report.append(f"{tid}: мест {len(found)}, {dict(sorted(why.items()))}")
        if len(found) < MIN_SEATS:
            raise ValueError(f"{tid}: мало мест для лавок, {len(found)}")
        lines.append(f'\t<town id="{tid}" ru="{ru}" ruIn="{ru_in}" ruOf="{ru_of}" en="{en}" min="{low}" max="{high}" x="{center[0]}" y="{center[1]}" z="{center[2]}">')
        lines += [f'\t\t<seat x="{x}" y="{y}" z="{z}" heading="{heading(x, y, *center[:2])}" />' for x, y, z in found]
        lines.append("\t</town>")
    return "\n".join(lines + ["</list>", ""]).encode("utf8"), report


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("data", type=Path)
    parser.add_argument("geodata", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    made, report = build(args.data, args.geodata)
    print("\n".join(report))
    if args.check:
        same = args.out.is_file() and args.out.read_bytes() == made
        print("совпадает" if same else "файл устарел")
        sys.exit(not same)
    args.out.write_bytes(made)


if __name__ == "__main__":
    main()