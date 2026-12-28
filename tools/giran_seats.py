# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка мест для лавки продажи в центре Гирана High Five, без сервера.

python -X utf8 tools/giran_seats.py <каталог замера> --capture <каталог game>
python -X utf8 tools/giran_seats.py <каталог замера>

Снимок содержит только геодату региона, геометрию и параметры проверки, без имён.
Хранить локально в data/. Предлагаемые варианты применяются только в памяти.
"""
import argparse
from collections import Counter
from datetime import datetime
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
from xml.etree import ElementTree as ET

import town_npcs as tn


# PhantomMarket.GIRAN_SQUARE и радиус торговых рядов tools/l2hub_town_fakes.py.
CENTER = 82698, 148638, -3470
RADIUS = 700
REGION = "22_22.l2j"


def settings(path):
    return dict(re.findall(r"^(\w+)\s*=\s*(\S+)", path.read_text("utf-8-sig"), re.M))


def zones(data):
    """Внутри круга H5 запреты прямоугольные. Не пропускать новые пересекающиеся многоугольники."""
    x, y, _ = CENTER
    for path in sorted((data / "zones").glob("*.xml")):
        root = ET.parse(path).getroot()
        if root.get("enabled") == "false":
            continue
        for zone in root.iter("zone"):
            if zone.get("type") != "NoStoreZone" and zone.find("*[@name='allowStore'][@val='false']") is None:
                continue
            points = [(int(n.get("X")), int(n.get("Y"))) for n in zone.findall("node")]
            xs, ys = zip(*points)
            if min(xs) > x + RADIUS or max(xs) < x - RADIUS or min(ys) > y + RADIUS or max(ys) < y - RADIUS:
                continue
            if zone.get("shape") != "Cuboid":
                raise ValueError(f"Проверьте границы зоны {zone.get('name')}")
            z1, z2 = sorted((int(zone.get("minZ")), int(zone.get("maxZ"))))
            yield min(xs), min(ys), z1, max(xs), max(ys), z2


def collision_radius(table, key, kind):
    # Нельзя считать место свободным, выбросив из снимка неизвестного соседа.
    radius = table.get(key)
    if radius is None:
        raise ValueError(f"Нет радиуса столкновения для {kind} {key}. Проверьте шаблоны в data/stats.")
    return radius


def capture(game, folder):
    data = game / "data"
    config = game / "config/Custom"
    ranges = settings(config / "PrivateStoreRange.ini")
    fakes = settings(config / "L2HubTownFakes.ini")
    clock = settings(config / "PhantomHunters.ini")
    if clock["DailyRhythm"].lower() != "true" or clock["DailyRhythmShift"] != "0":
        raise ValueError("Сценарий рассчитан на реальные сутки без сдвига")
    status = json.loads((game / "log/L2HubHunters.json").read_text("utf8"))
    stamp = datetime.fromtimestamp(status["time"] / 1000)
    players = {}
    for path in (data / "stats/players/templates").rglob("*.xml"):
        root = ET.parse(path)
        # PlayerTemplateData кладёт collisionMale в общее поле CreatureTemplate.
        radius = root.findtext(".//collisionMale/radius")
        if radius:
            players[int(root.findtext("classId"))] = int(float(radius))
    seats = [[h["x"], h["y"], h["z"], collision_radius(players, h.get("classId"), "класса")] for h in status["hunters"]
             if h.get("phase") == "STORE" and math.dist((h["x"], h["y"]), CENTER[:2]) <= RADIUS + 200]
    positions = []
    for npc in ET.parse(data / "L2HubTownFakes.xml").find("town[@id='30080']").findall("fake"):
        row = "row" in npc.attrib
        if int(npc.get("rank")) >= int(fakes["TownFakesDensity"]) or (row and fakes["TownFakesStores"].lower() != "true"):
            continue
        minute = (stamp.hour * 60 + stamp.minute - int(npc.get("shift"))) % 1440
        spot = npc.find("night" if minute < 360 else "day" if minute < 1080 else "evening")
        if spot is not None and "x" in spot.attrib:
            positions.append((int(npc.get("npcId")), "row" if row else "npc", spot.attrib))
    for spawn in tn.load_spawns(data):
        if math.dist((spawn["x"], spawn["y"]), CENTER[:2]) <= RADIUS + 200:
            if ET.parse(spawn["file"]).getroot().get("enabled") != "false":
                positions.append((spawn["id"], "npc", spawn))
    ids = {i for i, _, _ in positions}
    radii = {}
    for path in (data / "stats/npcs").rglob("*.xml"):
        for npc in ET.parse(path).iter("npc"):
            if int(npc.get("id", "-1")) in ids:
                radius = npc.find("collision/radius")
                if radius is not None and radius.get("normal"):
                    radii[int(npc.get("id"))] = int(float(radius.get("normal")))
    actors = []
    for i, kind, pos in positions:
        xyz = [int(pos[key]) for key in ("x", "y", "z")]
        if math.dist(xyz[:2], CENTER[:2]) <= RADIUS + 200:
            actors.append([*xyz, collision_radius(radii, i, "NPC"), kind, i])

    folder.mkdir(parents=True, exist_ok=True)
    if (folder / "market.json").exists() or (folder / REGION).exists():
        raise ValueError("Для нового снимка укажите отдельный каталог")
    shutil.copyfile(data / "geodata" / REGION, folder / REGION)
    snap = dict(time=stamp.isoformat(), region_sha256=hashlib.sha256((folder / REGION).read_bytes()).hexdigest(),
                zones=list(zones(data)), npc=int(ranges["ShopMinRangeFromNpc"]), player=int(ranges["ShopMinRangeFromPlayer"]),
                seats=seats, actors=sorted(actors), seller_radii=sorted(set(players.values())))
    (folder / "market.json").write_text(json.dumps(snap, indent=2), encoding="utf8")


def no_store(point, boxes):
    # ZoneCuboid использует Rectangle.contains с открытой верхней границей по XY.
    x, y, z = point
    return any(x1 <= x < x2 and y1 <= y < y2 and z1 <= z <= z2 for x1, y1, z1, x2, y2, z2 in boxes)


def too_close(point, other, minimum, radius):
    # LocationUtil.checkIfInRange(..., true) и CreatureTemplate.getCollisionRadius().
    return minimum > 0 and math.dist(point, other[:3]) <= minimum + radius + other[3]


def reason(point, snap, radius):
    if point[2] is None:
        return "geo"
    if no_store(point, snap["zones"]):
        return "zone"
    for kind in ("npc", "row"):
        if any(a[4] == kind and too_close(point, a, snap["npc"], radius) for a in snap["actors"]):
            return kind
    if any(too_close(point, s, snap["player"], radius) for s in snap["seats"]):
        return "seated"
    return "free"


def grid(geo):
    # Центр каждой клетки 16×16. Проверяем прямой путь покупателя с площади и запас вокруг точки.
    cx, cy, _ = CENTER
    for x in range((cx - RADIUS) // 16 * 16 + 8, cx + RADIUS + 1, 16):
        for y in range((cy - RADIUS) // 16 * 16 + 8, cy + RADIUS + 1, 16):
            if math.hypot(x - cx, y - cy) <= RADIUS:
                yield (x, y, tn.check_point(geo, *CENTER, x, y))


def clearance(point, snap, radius):
    """Запас по XY до запрета или соседа. Разницу высот консервативно игнорируем."""
    x, y, _ = point
    gaps = [math.hypot(max(x1 - x, 0, x - x2), max(y1 - y, 0, y - y2))
            for x1, y1, _, x2, y2, _ in snap["zones"]]
    for minimum, group in ((snap["npc"], snap["actors"]), (snap["player"], snap["seats"])):
        if minimum > 0:
            gaps.extend(math.dist(point[:2], a[:2]) - radius - a[3] - minimum for a in group)
    return min(gaps, default=RADIUS)


def approaches(geo, point):
    """360 направлений прилёта на кольцо r=150 из PhantomHunterManager.goShopping."""
    count = 0
    for degree in range(360):
        angle = math.radians(degree)
        x = CENTER[0] + int(math.cos(angle) * 150)
        y = CENTER[1] + int(math.sin(angle) * 150)
        cell = geo.cell(x, y, CENTER[2])
        if cell is not None and tn.check_point(geo, x, y, cell[0], *point[:2]) is not None:
            count += 1
    return count


def variants(snap, geo):
    yield "base", snap
    yield "npc60", dict(snap, npc=60)
    # Только для снимка H5 с исходной позицией 80491.
    row = next((a for a in snap["actors"] if a[5] == 80491), None)
    if row is None or row[:3] != [82652, 148716, -3464]:
        return
    dest = 82541, 148888
    z = tn.check_point(geo, *CENTER, *dest)
    if z is None or no_store((*dest, z), snap["zones"]):
        raise ValueError("Пробное место недоступно")
    moved = [[*dest, z, *a[3:]] if a[5] == 80491 else a for a in snap["actors"]]
    yield "move80491", dict(snap, actors=moved)


def measure(folder, radius):
    snap = json.loads((folder / "market.json").read_text("utf8"))
    if hashlib.sha256((folder / REGION).read_bytes()).hexdigest() != snap["region_sha256"]:
        raise ValueError("Геодата не совпадает со снимком")
    geo = tn.Geo(folder)
    points = list(grid(geo))
    cx, cy, _ = CENTER
    center = (cx, cy, tn.check_point(geo, *CENTER, cx, cy))
    result = {"time": snap["time"], "seller_radius": radius, "rows": sum(a[4] == "row" for a in snap["actors"]),
              "stores": len(snap["seats"]), "samples": len(points)}
    for label, variant in variants(snap, geo):
        cells = {p: reason(p, variant, radius) for p in points}
        near = [p for p in points if math.dist(p[:2], CENTER[:2]) <= 250]
        gaps = {p: clearance(p, variant, radius) for p in near if cells[p] == "free"}
        best = max(gaps, key=gaps.get, default=None)
        result[label] = {
            "center": reason(center, variant, radius),
            "r700": dict(Counter(cells.values())),
            "r250": dict(Counter(cells[p] for p in near)),
            "margin16_r250": sum(gap >= 16 for gap in gaps.values()),
            "margin32_r250": sum(gap >= 32 for gap in gaps.values()),
            "best_r250": best,
            "clearance_xy": round(gaps[best], 2) if best else None,
            "approaches_of_360": approaches(geo, best) if best else None,
        }
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--capture", type=Path, metavar="GAME")
    parser.add_argument("--seller-radius", type=int, default=9)
    args = parser.parse_args()
    if args.capture:
        capture(args.capture, args.folder)
    print(json.dumps(measure(args.folder, args.seller_radius), indent=2))


if __name__ == "__main__":
    main()
