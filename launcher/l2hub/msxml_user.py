# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Обратимая регистрация трёх классов MSXML 4 для пользователя. Каталог и классы задаёт лаунчер."""

from datetime import datetime
import json
import os
from pathlib import Path
import sys

if sys.platform == "win32":
    import winreg
else:
    winreg = None

CLASSES = ("DOMDocument", "FreeThreadedDOMDocument", "XMLSchemaCache")
USER = "Software\\Classes\\"
JOURNAL = "previous-32.json"


def _keys(dll: Path):
    for i, name in enumerate(CLASSES):
        clsid = "{88d969c" + str(i) + "-f192-11d4-a65f-0040963251e5}"
        server = "CLSID\\" + clsid + "\\InprocServer32"
        yield server, "", str(dll)
        yield server, "ThreadingModel", "Both"
        yield "Msxml2." + name + ".4.0\\CLSID", "", clsid


def _read(key: str, name: str, *, effective=False):
    root = winreg.HKEY_CLASSES_ROOT if effective else winreg.HKEY_CURRENT_USER
    try:
        with winreg.OpenKey(root, key if effective else USER + key, 0, winreg.KEY_READ | winreg.KEY_WOW64_32KEY) as h:
            value, kind = winreg.QueryValueEx(h, name)
            return [value, kind]
    except FileNotFoundError:
        return None


def _exists(key: str) -> bool:
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, USER + key, 0, winreg.KEY_READ | winreg.KEY_WOW64_32KEY):
            return True
    except FileNotFoundError:
        return False


def _write(key: str, name: str, value) -> None:
    mode = winreg.KEY_SET_VALUE | winreg.KEY_WOW64_32KEY
    if value is None:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, USER + key, 0, mode) as h:
            winreg.DeleteValue(h, name)
    else:
        with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, USER + key, 0, mode) as h:
            winreg.SetValueEx(h, name, 0, value[1], value[0])


def _forget_empty(key: str) -> None:
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, USER + key, 0, winreg.KEY_READ | winreg.KEY_WOW64_32KEY) as h:
            if winreg.QueryInfoKey(h)[:2] != (0, 0):
                return
        winreg.DeleteKeyEx(winreg.HKEY_CURRENT_USER, USER + key, winreg.KEY_WOW64_32KEY)
    except FileNotFoundError:
        pass


def _parents(keys) -> list[str]:
    # Не удалять исходно пустые разделы и чужие значения. Корень Classes не трогаем.
    return sorted({path for k, _, _ in keys for path in (k, k.rsplit("\\", 1)[0])}, key=len, reverse=True)


def _valid(old, key: str, name: str, new: str) -> bool:
    if old is None:
        return True
    if not (isinstance(old, list) and len(old) == 2 and isinstance(old[0], str)
            and old[1] in (winreg.REG_SZ, winreg.REG_EXPAND_SZ) and "\0" not in old[0]):
        return False
    value = old[0].strip().strip('"').lower()
    if name:
        return value in ("", "apartment", "both", "free", "neutral")
    if key.startswith("Msxml2."):
        return value in ("", new)
    return not value or Path(value).name == "msxml4.dll"


def prepare(root: Path, dll: Path) -> list:
    """Журнал пишется до первой записи. При ошибке вызывающий восстанавливает его тем же путём, что и кнопка."""
    if dll.name != "msxml4.dll" or dll.parent.parent != root or dll.resolve() != dll:
        raise ValueError("MSXML")
    keys = list(_keys(dll))
    changes = []
    for index, (key, name, new) in enumerate(keys):
        old = _read(key, name)
        if not _valid(old, key, name, new):
            raise ValueError("MSXML")
        if key.startswith("Msxml2."):
            # У ProgID общее представление на 32 и 64 битах. Уже существующую привязку не дублируем.
            existing = _read(key, name, effective=True)
            if not _valid(existing, key, name, new):
                raise ValueError("MSXML")
            if existing and existing[0].lower() == new:
                continue
        if old != [new, winreg.REG_SZ]:
            changes.append([index, old])
    if not changes:
        raise ValueError("MSXML")
    journal = {"folder": dll.parent.name, "values": changes,
               "created": [k for k in _parents([keys[i] for i, _ in changes]) if not _exists(k)]}
    # На Windows rename в существующий файл завершится ошибкой, чужой журнал не затирается.
    tmp = root / datetime.now().strftime("pending-%Y%m%d-%H%M%S-%f.json")
    with tmp.open("x", encoding="utf8") as f:
        json.dump(journal, f, ensure_ascii=False)
        f.flush()
        os.fsync(f.fileno())
    tmp.rename(root / JOURNAL)
    return changes


def install(dll: Path, changes: list) -> None:
    keys = list(_keys(dll))
    for index, old in changes:
        key, name, new = keys[index]
        if _read(key, name) != old:
            raise ValueError("MSXML")
        _write(key, name, [new, winreg.REG_SZ])


def restore(root: Path) -> None:
    """Откат допускает частичный сбой и повтор. При чужой правке ничего не затираем."""
    file = root / JOURNAL
    record = json.loads(file.read_text(encoding="utf8"))
    folder, changes, created = record["folder"], record["values"], record["created"]
    if (not isinstance(folder, str) or len(folder) != 64 or any(x not in "0123456789abcdef" for x in folder)
            or not isinstance(changes, list) or not changes or not isinstance(created, list)):
        raise ValueError("MSXML")
    keys = list(_keys(root / folder / "msxml4.dll"))
    pending = []
    touched = []
    for index, old in changes:
        if type(index) is not int or not 0 <= index < len(keys) or keys[index] in touched:
            raise ValueError("MSXML")
        key, name, new = keys[index]
        if not _valid(old, key, name, new):
            raise ValueError("MSXML")
        touched.append(keys[index])
        current = _read(key, name)
        if current == old:
            continue
        if current != [new, winreg.REG_SZ]:
            raise ValueError("MSXML")
        pending.append((key, name, old, current))
    parents = _parents(touched)
    if any(k not in parents for k in created):
        raise ValueError("MSXML")
    for key, name, old, expected in reversed(pending):
        if _read(key, name) != expected:
            raise ValueError("MSXML")
        _write(key, name, old)
    for key in parents:
        if key in created:
            _forget_empty(key)
    file.rename(root / datetime.now().strftime("restored-%Y%m%d-%H%M%S-%f.json"))
