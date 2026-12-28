# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мобы, которые нападают первыми, на Essence 542: таблица соавтора apophuy → data/L2HubMobAggression.xml в патче 0432.

    python -X utf8 tools/mob_aggression.py ТАБЛИЦА.tsv            # записать список в патч
    python -X utf8 tools/mob_aggression.py ТАБЛИЦА.tsv --dry-run  # только сводка и расхождения с датапаком

Берутся мобы, которые в таблице агрессивны (new_direct), а в датапаке хроники — нет. Всегда нападают (basis="known") те, чьё
основание (evidence) не начинается с «предварительно». Остальные — preview, по ключу MobAggressionPreview. Туда же идут мобы, у
которых таблица считает агрессию исходной (old_direct), а в нашем датапаке её нет: это прежняя правка самого автора таблицы.
Исключение — верхние этажи Башни Дерзости (TOWER): они нападают всегда.
Таблица целиком в репозиторий не кладётся."""

import argparse
import csv
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PATCH = ROOT / "patches" / "ess_crow" / "0432-mob-aggression.patch"
SOURCES = ROOT / "servers" / "ess_crow" / "L2J_Mobius_Essence_10.1_SamuraiCrow"
DATA = "dist/game/data/L2HubMobAggression.xml"
PRELIMINARY = "предварительно"
# Верхние этажи Башни Дерзости нападают всегда (решение автора 2026-12-26): на Interlude, Epilogue, High Five и Classic первой нападает вся Башня,
# а о перемене на Essence обновления молчат. Прямого замера на официальном сервере нет.
TOWER = {*range(22580, 22584), *range(22585, 22589), *range(22590, 22593), *range(22594, 22597), *range(22598, 22601), *range(22602, 22605),
         *range(22606, 22609), *range(22610, 22613)}


def datapack(sources: Path) -> dict[int, dict]:
    """{id: тип, имя, уровень, агрессия, дальность} из data/stats/npcs, без папки custom."""
    npcs = {}
    for file in sorted((sources / "dist/game/data/stats/npcs").glob("*.xml")):
        for npc in ET.parse(file).getroot().findall("npc"):
            ai = npc.find("ai")
            ai = {} if ai is None else ai.attrib
            npcs[int(npc.get("id"))] = {"type": npc.get("type"), "name": npc.get("name") or "", "level": int(npc.get("level") or 0),
                                        "aggressive": ai.get("isAggressive") == "true", "range": int(ai.get("aggroRange") or 0)}
    return npcs


def choose(rows: list[dict], npcs: dict[int, dict]) -> tuple[list[dict], list[str]]:
    """Список мобов и замечания: чего нет в датапаке, кто не монстр, где дальность другая."""
    mobs, notes = {}, []
    for row in rows:
        if row["new_direct"] != "True":
            continue
        mob_id, distance = int(row["npc_id"]), int(row["range"])
        npc = npcs.get(mob_id)
        if npc is None:
            notes.append(f"{mob_id} {row['name']}: нет в датапаке, пропущен")
        elif npc["aggressive"]:
            continue
        elif npc["type"] != "Monster":
            notes.append(f"{mob_id} {npc['name']}: {npc['type']}, а не Monster, пропущен")
        elif distance <= 0:
            notes.append(f"{mob_id} {npc['name']}: дальность {distance}, пропущен")
        elif mob_id in mobs:
            notes.append(f"{mob_id} {npc['name']}: в таблице дважды, взята первая строка")
        else:
            if npc["range"] and npc["range"] != distance:
                notes.append(f"{mob_id} {npc['name']}: дальность в датапаке {npc['range']}, в таблице {distance} — взята из таблицы")
            known = mob_id in TOWER or (row["old_direct"] == "False" and not row["evidence"].startswith(PRELIMINARY))
            mobs[mob_id] = {"id": mob_id, "range": distance, "basis": "known" if known else "preview", "name": npc["name"], "level": npc["level"]}
    return [mobs[i] for i in sorted(mobs)], notes


def render(mobs: list[dict]) -> str:
    lines = ['<?xml version="1.0" encoding="UTF-8"?>',
             "<!-- L2Hub: мобы, которые нападают первыми, хотя в датапаке они мирные. Пишет tools/mob_aggression.py по таблице соавтора apophuy,",
             "     руками не править. known — всегда, preview — только с MobAggressionPreview = True (config/Custom/L2HubAggression.ini). -->",
             '<list xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:noNamespaceSchemaLocation="xsd/L2HubMobAggression.xsd">']
    for mob in mobs:
        name = mob["name"].replace("--", "—")
        lines.append(f'\t<mob id="{mob["id"]}" range="{mob["range"]}" basis="{mob["basis"]}" /> <!-- {name}, {mob["level"]} -->')
    return "\n".join([*lines, "</list>", ""])


def section(name: str, text: str) -> str:
    """Новый файл в патче."""
    lines = text.splitlines()
    return "".join([f"diff --git a/{name} b/{name}\nnew file mode 100644\n--- /dev/null\n+++ b/{name}\n@@ -0,0 +1,{len(lines)} @@\n",
                    *(f"+{line}\n" for line in lines)])


def put(patch: str, name: str, text: str) -> str:
    """Патч, где файл name заменён целиком, остальные куски прежние."""
    parts = re.split(r"^(?=diff --git )", patch, flags=re.M)
    head = f"diff --git a/{name} "
    if not any(part.startswith(head) for part in parts):
        raise SystemExit(f"в патче нет {name}")
    return "".join(section(name, text) if part.startswith(head) else part for part in parts)


def main() -> None:
    parser = argparse.ArgumentParser(description="Агрессия мобов Essence: таблица → патч 0432")
    parser.add_argument("table", type=Path)
    parser.add_argument("--sources", type=Path, default=SOURCES, help="исходники Mobius Essence с датапаком")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    npcs = datapack(args.sources)
    if not npcs:
        sys.exit(f"нет датапака: {args.sources}")
    with args.table.open(encoding="utf-8-sig", newline="") as file:
        mobs, notes = choose(list(csv.DictReader(file, delimiter="\t")), npcs)
    print("\n".join(notes) or "расхождений с датапаком нет")
    print(f"мобов {len(mobs)}: {dict(Counter(mob['basis'] for mob in mobs))}, дальность {dict(sorted(Counter(mob['range'] for mob in mobs).items()))}")
    if not args.dry_run:
        PATCH.write_bytes(put(PATCH.read_bytes().decode("utf-8"), DATA, render(mobs)).encode("utf-8"))
        print(f"записано: {PATCH.relative_to(ROOT).as_posix()}. Поправь числа в L2HubAggression.ini, server_modes.json и docs/ESSENCE.md, если они изменились")


if __name__ == "__main__":
    main()
