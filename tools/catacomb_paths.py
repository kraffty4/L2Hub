# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пути к местам охоты Семи Печатей через GeoEngine High Five. Мир не нужен.

python -X utf8 -B tools/catacomb_paths.py <геодата> > routes.tsv

Для каждой зоны — пять независимых проб. У несостоявшегося похода указан
отказ. Ненулевой код, если хотя бы для одной зоны не подтверждено двух
различных мест с выходом. Проверка не записывает разрешения на будущие походы.
"""
import argparse
import csv
import os
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "tools"
sys.path.insert(0, str(TOOLS))
from catacomb_cells import DEFAULT, point  # noqa: E402
from geo_paths import read_doors  # noqa: E402

PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
SOURCE = Path("java", *PACKAGE.split("."))
JAVA = TOOLS / "catacomb_paths/CatacombPaths.java"


def prepare(catalog: Path, doors: Path, work: Path) -> set[tuple[str, str]]:
    """Стенд проверяет двери обоих квадратов и окрестностей, в том числе путь после выхода."""
    rows = read_doors(doors)
    expected = set()
    for site in ET.parse(catalog).findall("dungeon"):
        gate = site.find("entrance")
        origins = [point(node.attrib[attr]) for node in (gate, site.find("exit")) for attr in ("at", "to")]
        selected = []
        for row in rows:
            v = row.split()
            x, y = int(v[0]), int(v[4])
            # У DoorData радиус проверки 4096 от начала отрезка, широкий поиск допускает обход на 9000.
            margin = 4096 + 9000
            if any((a >> 15 << 15) - margin <= x <= (a >> 15 << 15) + 32768 + margin and
                   (b >> 15 << 15) - margin <= y <= (b >> 15 << 15) + 32768 + margin for a, b, _ in origins):
                selected.append(row)
        (work / f"{int(gate.attrib['id'])}.doors").write_text("\n".join(selected), encoding="ascii")
        expected.update((site.attrib["id"], area.attrib["id"]) for area in site.findall("area"))
    if not expected:
        raise ValueError("Нет зон Семи Печатей.")
    return expected


def check(report: Path, expected: set[tuple[str, str]]) -> int:
    landings = {key: set() for key in expected}
    samples = set()
    with report.open(encoding="utf-8", newline="") as src:
        for row in csv.DictReader(src, delimiter="\t"):
            key = row["dungeon"], row["area"]
            sample = key, int(row["sample"])
            if key not in expected or sample in samples or not 0 <= sample[1] < 5:
                raise ValueError(f"Лишняя или повторная проба {sample}")
            samples.add(sample)
            if not row["issue"]:
                landings[key].add(point(row["landing"]))
    if len(samples) != 5 * len(expected):
        raise ValueError("Проверены не все точки входа и возврата.")
    failed = [key for key in sorted(expected) if len(landings[key]) < 2]
    for site, area in failed:
        print(f"{site} {area} — меньше двух разных мест с выходом", file=sys.stderr)
    print(f"Зон {len(landings)}, проб {len(samples)}, нет двух путей туда и обратно у {len(failed)} зон", file=sys.stderr)
    return int(bool(failed))


def run(args, work):
    expected = prepare(args.catalog, args.server / "game/data/Doors.xml", work)
    classes = work / "classes"
    classes.mkdir()
    libs = str(args.server.resolve() / "libs/*")
    sources = [JAVA, TOOLS / "geo_paths/DoorData.java", TOOLS / "geo_paths/FenceData.java",
               ROOT / "phantoms/core" / SOURCE / "PhantomPath.java"]
    sources.extend(sorted((ROOT / "phantoms/ct26_highfive" / SOURCE).glob("PhantomCatacomb*.java")))
    java = args.jdk.resolve() / "bin"
    subprocess.run([java / "javac", "-J-XX:ActiveProcessorCount=1", "-proc:none", "-encoding", "UTF-8",
                    "-cp", libs, "-d", classes, *sources], check=True, stdout=sys.stderr, cwd=work)
    subprocess.run([java / "java", "-XX:ActiveProcessorCount=1", "-Xmx3g", "-Dfile.encoding=UTF-8", "-cp",
                    f"{classes}{os.pathsep}{libs}", PACKAGE + ".CatacombPaths", args.geo.resolve(), args.catalog.resolve(), work,
                    str(args.aggro), str(args.reserve)], check=True, stdout=sys.stderr, cwd=work)
    report = work / "roads.tsv"
    code = check(report, expected)
    sys.stdout.write(report.read_text(encoding="utf-8"))
    return code


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("geo", type=Path)
    parser.add_argument("--server", type=Path, default=ROOT / "servers/ct26_highfive/server")
    parser.add_argument("--catalog", type=Path, default=DEFAULT)
    parser.add_argument("--jdk", type=Path, default=ROOT / "runtime/jdk-27")
    parser.add_argument("--aggro", type=int, default=450, help="предел агрессии из NPC.ini с учётом множителя")
    parser.add_argument("--reserve", type=int, default=300, help="запас для смещения мобов и группы")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as name:
        return run(args, Path(name))


if __name__ == "__main__":
    raise SystemExit(main())
