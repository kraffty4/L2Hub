# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сколько стоит обычный моб High Five без рейтов: медианы датапака по десяткам уровней. Таблица лежит в X10EventPayRules.MOBS,
по ней платят арена выживания и голодные игры (docs/PHANTOMS.md, 4.235).

    python -X utf8 tools/x10_mob_price.py <папка data сборки>

Берутся мобы (type=Monster) с опытом и аденой в обычном дропе. Адена — ожидаемая: шанс группы × шанс предмета × середина количества.
"""
import statistics
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

BANDS = ((1, 10, 5), (10, 20, 15), *((n, n + 10, n + 5) for n in range(20, 90, 10)))


def adena(npc):
    def one(item, chance=1.0):
        if item.get("id") != "57":
            return 0.0
        return chance * float(item.get("chance")) / 100 * (float(item.get("min")) + float(item.get("max"))) / 2

    grouped = sum(one(i, float(g.get("chance", 100)) / 100) for g in npc.findall("dropLists/drop/group") for i in g.findall("item"))
    return grouped + sum(one(i) for i in npc.findall("dropLists/drop/item"))


def table(data):
    mobs = []
    for file in (data / "stats/npcs").glob("*.xml"):
        for npc in ET.parse(file).getroot().iter("npc"):
            acquire, vitals = npc.find("acquire"), npc.find("stats/vitals")
            if npc.get("type") != "Monster" or acquire is None or vitals is None:
                continue
            row = (float(acquire.get("exp", 0)), float(acquire.get("sp", 0)), adena(npc), float(vitals.get("hp", 0)))
            if row[0] > 0 and row[2] > 0:
                mobs.append((int(npc.get("level", 0)), *row))
    return [(middle, *(round(statistics.median(m[k] for m in mobs if low <= m[0] < high)) for k in (1, 2, 3, 4))) for low, high, middle in BANDS]


if __name__ == "__main__":
    print("уровень, опыт, SP, адена, HP")
    for line in table(Path(sys.argv[1])):
        print("{" + ", ".join(map(str, line)) + "},")
