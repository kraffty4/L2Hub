# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Связки классов для охотников (docs/PHANTOMS.md, раздел 4.153): из базы знаний data/knowledge/h5_class_playbooks_*.json (вне git)
в данные модуля phantoms/ct26_highfive/dist/game/data/L2HubClassCombos.xml. В файл идут только id классов и скиллов и их порядок,
текста гайдов там нет. Берутся скиллы вида «атака» в порядке связки; пункты с "source": "вывод" — догадка модели, не знание, они
пропускаются. Пачка пилота (pilot) уступает своей второй версии (v2), остальные пачки (b1, b2, …) берутся как есть; класс из двух
пачек — из более поздней по имени. Класс без связки в файл не попадает: у него автобой как раньше.

Запуск: python -X utf8 tools/class_combos.py [--check]
"""
import glob
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "data", "knowledge")
OUT = os.path.join(ROOT, "phantoms", "ct26_highfive", "dist", "game", "data", "L2HubClassCombos.xml")
ATTACK = "атака"
# Сверено с датапаком High Five (раздел 1.8 списка работ): в базе знаний у шести веток связки, которых в игре не нажать или нажимать незачем.
#   98  — Mana Burn снимает у моба ману, а не HP: у Hierophant своих ударов нет, он бьёт оружием;
#   100, 107 — вторым номером свой удар с дебаффом: Sword Symphony, Demonic Blade Dance (под дуалы);
#   115, 116 — Hammer Crush под дубину, у Dominator ещё Onslaught of Pa'agrio: с другим оружием автобой их пропустит;
#   117 — Sweeper и Spoil Crush не удары: спойл и свип ведёт PhantomSpoil, а кинжальных ударов гном не знает (раздел 4.251);
#   132, 133 — заклинания без BSS с рапирой слабые, Soul Vortex Extinction без Soul Vortex не бьёт: удары рапирой, Checkmate — по Death Mark.
CHECKED = {98: [], 100: [986, 98], 107: [986, 408], 115: [949, 927, 260], 116: [927, 260], 117: [947, 997, 190], 132: [506, 504, 505], 133: [506, 504, 505]}
GUESS = "вывод"


def packs():
    files = sorted(glob.glob(os.path.join(SRC, "h5_class_playbooks_*.json")))
    names = {os.path.basename(f) for f in files}
    if "h5_class_playbooks_v2.json" in names:
        files = [f for f in files if not f.endswith("_pilot.json")]
    # Пилот и v2 раньше пачек b*: при совпадении класса берётся поздняя.
    return sorted(files, key=lambda f: (0 if f.endswith(("_pilot.json", "_v2.json")) else 1, os.path.basename(f)))


def build():
    classes = {}
    for f in packs():
        data = json.load(open(f, encoding="utf-8"))
        for c in data.get("classes", []):
            ids = []
            for s in c.get("skills", []):
                if (s.get("kind") == ATTACK) and (s.get("source") != GUESS) and isinstance(s.get("id"), int) and (s["id"] not in ids):
                    ids.append(s["id"])
            fixed = CHECKED.get(int(c["id"]))
            ids = ids if fixed is None else fixed
            if ids:
                classes[int(c["id"])] = (c["name"].split(" — ")[0].strip(), ids, os.path.basename(f) if fixed is None else "сверено")
    lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        "<!-- L2Hub: связки классов для автобоя охотников (docs/PHANTOMS.md, раздел 4.153). Сгенерировано tools/class_combos.py из базы знаний: только id и порядок атак. -->",
        "<list>",
    ]
    for cid in sorted(classes):
        name, ids, pack = classes[cid]
        lines.append(f'\t<class id="{cid}" attacks="{",".join(str(i) for i in ids)}" /> <!-- {name}, {pack.replace("h5_class_playbooks_", "").replace(".json", "")} -->')
    lines.append("</list>")
    return "\n".join(lines) + "\n", len(classes)


def main():
    text, count = build()
    if "--check" in sys.argv:
        same = os.path.exists(OUT) and open(OUT, "rb").read() == text.encode("utf-8")
        print("совпадает" if same else "отличается", count, "классов")
        sys.exit(0 if same else 1)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    open(OUT, "wb").write(text.encode("utf-8"))
    print(OUT, count, "классов")


if __name__ == "__main__":
    main()
