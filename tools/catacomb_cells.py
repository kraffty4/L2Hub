# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Предварительная проверка дорог Семи Печатей High Five без сервера и Java.

python -X utf8 -B tools/catacomb_cells.py <каталог геодаты> <game/data/Doors.xml> > roads.tsv

Только шаги по сторонам света на одном уровне пола. Закрытую дверь считаем
непроходимой во всём её прямоугольнике. Отрицательный ответ требует проверки
GeoEngine. Обход от ворот не разворачиваем, для выхода строим собственное дерево.
"""
import argparse
import csv
import math
import sys
import xml.etree.ElementTree as ET
from collections import deque
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "launcher"))
sys.path.insert(0, str(ROOT / "tools"))
from l2hub.geocells import Region  # noqa: E402
from geo_paths import read_doors, region  # noqa: E402

DEFAULT = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubCatacombs.xml"
WIDTH = 2048
# Смещение индекса, бит NSWE по ходу и бит в обратную сторону.
STEPS = ((1, 1, 2), (-1, 2, 1), (WIDTH, 4, 8), (-WIDTH, 8, 4))
UNKNOWN = 255


def point(value: str) -> tuple[int, int, int]:
    x, y, z = map(int, value.split(","))
    return x, y, z


def inside(x, y, polygon):
    sides = [(bx - ax) * (y - ay) - (by - ay) * (x - ax)
             for (ax, ay), (bx, by) in zip(polygon, polygon[1:] + polygon[:1])]
    return min(sides) > 0 or max(sides) < 0


def samples(polygon):
    """Центр и полпути к каждой вершине, затем округление в центр клетки."""
    x, y = (sum(axis) / len(axis) for axis in zip(*polygon))
    for a, b in [(x, y), *polygon]:
        yield math.floor((x + a) / 32) * 16 + 8, math.floor((y + b) / 32) * 16 + 8


class Floor:
    """Один квадрат карты. Координаты мира могут быть отрицательными."""

    def __init__(self, geo, origin, doors):
        x, y, z = origin
        self.x0, self.y0 = x >> 15 << 15, y >> 15 << 15
        self.geo = geo
        self.z = geo.cell(x >> 4, y >> 4, z)[0]
        self.masks = bytearray([UNKNOWN]) * (WIDTH * WIDTH)
        for door in doors:
            if door[8] < self.z < door[9]:
                left = max(0, (min(door[:4]) - self.x0) >> 4)
                right = min(WIDTH - 1, (max(door[:4]) - self.x0) >> 4)
                top = max(0, (min(door[4:8]) - self.y0) >> 4)
                bottom = min(WIDTH - 1, (max(door[4:8]) - self.y0) >> 4)
                if right >= left:
                    for row in range(top, bottom + 1):
                        self.masks[row * WIDTH + left:row * WIDTH + right + 1] = bytes(right - left + 1)

    def index(self, x, y):
        i, j = (x - self.x0) >> 4, (y - self.y0) >> 4
        return j * WIDTH + i if 0 <= i < WIDTH and 0 <= j < WIDTH else None

    def xy(self, index):
        return self.x0 + index % WIDTH * 16 + 8, self.y0 + index // WIDTH * 16 + 8

    def mask(self, i):
        if self.masks[i] == UNKNOWN:
            x, y = self.xy(i)
            z, mask = self.geo.cell(x >> 4, y >> 4, self.z)
            self.masks[i] = mask if z == self.z else 0
        return self.masks[i]

    def search(self, start, *, reverse=False, stop=None):
        """В прямом обходе смотрим маску текущей клетки, в обратном — соседа."""
        seen = bytearray(WIDTH * WIDTH)
        root = self.index(*start[:2])
        if root is None or abs(start[2] - self.z) > 64 or not self.mask(root):
            return seen
        seen[root] = len(STEPS) + 1
        queue = deque([root])
        while queue:
            i = queue.popleft()
            if i == stop:
                break
            mask = self.masks[i]
            for step, (delta, out, back) in enumerate(STEPS, 1):
                j = i + delta
                if not 0 <= j < len(seen) or seen[j] or (abs(delta) == 1 and i // WIDTH != j // WIDTH):
                    continue
                allowed = self.mask(j) & back if reverse else mask & out
                if allowed and self.mask(j):
                    seen[j] = step
                    queue.append(j)
        return seen

    @staticmethod
    def trace(seen, i):
        """От выбранной клетки до корня данного дерева."""
        while seen[i]:
            yield i
            if seen[i] > len(STEPS):
                break
            i -= STEPS[seen[i] - 1][0]


def audit_site(site, geo, doors):
    enter = site.find("entrance")
    leave = site.find("exit")
    outer, arrival = point(enter.attrib["at"]), point(enter.attrib["to"])
    inner, outside = point(leave.attrib["at"]), point(leave.attrib["to"])
    bank = Floor(geo(*outside[:2]), outside, doors)
    end = bank.index(*outer[:2])
    if end is None or abs(outer[2] - bank.z) > 64 or not bank.search(outside, stop=end)[end]:
        raise ValueError("нет пути от места высадки снаружи к привратнику")
    del bank
    floor = Floor(geo(*arrival[:2]), arrival, doors)
    forward = floor.search(arrival)
    reverse = floor.search(inner, reverse=True)
    if not any(forward) or not any(reverse):
        raise ValueError("место высадки или выходной привратник недоступны на выбранном этаже")
    for area in site.findall("area"):
        poly = [tuple(map(int, xy.split(","))) for xy in area.get("points").split()]
        for n, (x, y) in enumerate(samples(poly)):
            index = floor.index(x, y)
            reason = ""
            if not int(area.get("minZ")) <= floor.z <= int(area.get("maxZ")):
                reason = "другой этаж"
            elif index is None or not inside(x, y, poly):
                reason = "вне зоны"
            elif not forward[index]:
                reason = "нет подхода"
            elif not reverse[index]:
                reason = "нет выхода"
            there = [] if reason else list(reversed(list(floor.trace(forward, index))))
            back = [] if reason else list(floor.trace(reverse, index))
            yield area.get("id"), n, (x, y, floor.z), reason, there, back, floor


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("geo", type=Path)
    parser.add_argument("doors", type=Path)
    parser.add_argument("--catalog", type=Path, default=DEFAULT)
    args = parser.parse_args()
    doors = [list(map(int, row.split())) for row in read_doors(args.doors)]
    report = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    report.writerow(("dungeon", "area", "sample", "x", "y", "z", "there", "back", "issue"))
    failed = False
    for site in ET.parse(args.catalog).findall("dungeon"):
        name = site.attrib["id"]
        try:
            def load(x, y):
                return Region.read(args.geo / (region(x, y) + ".l2j"))

            for area, n, pt, issue, there, back, _ in audit_site(site, load, doors):
                failed |= bool(issue)
                report.writerow((name, area, n, *pt, (len(there) - 1) * 16 if there else "",
                                 (len(back) - 1) * 16 if back else "", issue))
        except (OSError, ValueError) as e:
            report.writerow((name, "", "", "", "", "", "", "", str(e)))
            failed = True
    return int(failed)


if __name__ == "__main__":
    raise SystemExit(main())
