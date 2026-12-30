# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Шапка с авторством и лицензией в каждом нашем файле кода (LICENSE).

    python -X utf8 tools/license_headers.py          # чего не хватает; код 1, если есть такие
    python -X utf8 tools/license_headers.py --write  # дописать

patches/ и phantoms/ — GPL-3.0, остальное — PolyForm Noncommercial. Файлы, где уже есть copyright или SPDX, и копии классов
Mobius (THEIRS) не трогает. Перевод строк, BOM и строка кодировки у файла остаются прежними. Сторож — test_license_headers.py.
"""
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
WHO = "L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub"
MARK = {".java": "//", ".js": "//", ".gs": "//", ".py": "#", ".ps1": "#"}
# Пути классов самого Mobius: авторство там не наше.
THEIRS = ("org/l2jmobius/commons/util/Rnd.java", "org/l2jmobius/gameserver/geoengine/GeoEngine.java")
SIGNED = re.compile(rb"(?i)copyright|SPDX-License-Identifier")


def ours() -> list[str]:
    # В Windows после patch.dict(os.environ) пустые значения Git остаются в Python, но исчезают у дочернего процесса.
    files = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, env=os.environ.copy(), capture_output=True, check=True)
    names = files.stdout.decode("utf-8").split("\0")
    return [n for n in names if Path(n).suffix in MARK and not n.startswith("docs/") and not n.endswith(THEIRS)]


def license_of(name: str) -> str:
    return "GPL-3.0-or-later" if name.startswith(("patches/", "phantoms/")) else "PolyForm-Noncommercial-1.0.0"


def signed(data: bytes) -> bool:
    return bool(SIGNED.search(data[:2000]))


def with_header(name: str, data: bytes) -> bytes:
    bom = b"\xef\xbb\xbf" if data.startswith(b"\xef\xbb\xbf") else b""
    body, nl = data[len(bom):], b"\r\n" if b"\r\n" in data.split(b"\n", 1)[0] + b"\n" else b"\n"
    first = b""
    # Строка запуска и кодировка Python обязаны стоять первыми.
    while re.match(rb"#!|#.*coding[:=]", body.split(b"\n", 1)[0]) and b"\n" in body:
        line, body = body.split(b"\n", 1)
        first += line + b"\n"
    mark = MARK[Path(name).suffix]
    head = "".join(f"{mark} {line}\n" for line in (WHO, f"SPDX-License-Identifier: {license_of(name)}")).encode("utf-8")
    return bom + first + head.replace(b"\n", nl) + body


def main(write: bool) -> int:
    missing = [n for n in ours() if (ROOT / n).is_file() and not signed((ROOT / n).read_bytes())]
    for name in missing:
        if write:
            path = ROOT / name
            data = with_header(name, path.read_bytes())
            path.write_bytes(data)
        else:
            print(name)
    print(f"{'дописано' if write else 'без шапки'}: {len(missing)}")
    return 1 if missing and not write else 0


if __name__ == "__main__":
    sys.exit(main("--write" in sys.argv[1:]))
