# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Система клиентов 4game (Classic, Essence) без чужих бинарников: открытый L2Hub.ini и копия system_ru с языком Russia.

Открытый ini. У клиентов 4game L2.ini зашифрован ключом NCSoft: прочитать его можно, а перешифровать со своим
адресом — нечем. Зато L2.exe (как всякий Unreal) берёт главный ini из командной строки: `L2.exe -INI=.\\L2Hub.ini`,
и такой ini может быть открытым текстом. Бинарники остаются официальными, с подписью NCSoft. plain_ini расшифровывает
штатный L2.ini и пишет открытый, в котором ServerAddr — адрес сервера, ExternalLogin и CmdLineLogin выключены (окно
логина в клиенте вместо входа от лаунчера 4game), FrostModule выключен, автологин выключен, L2ID и L2Passwd пустые.
Остальные строки, кодировка и переводы строк — как в штатном файле.

Русский язык. EU-клиент знает язык 8=Russia (localization.ini), но русских файлов (*-ru.dat) в нём нет. make_system_ru
копирует system в system_ru (оригинал не меняется), в копии ставит Language=8, а раздел [Russia] направляет на тексты,
шрифты и текстуры базового языка: меню остаются английскими, а ввод — кириллицей. С ru_files — папкой настоящих
*-ru.dat той же сборки (например, тексты Иннова) — тексты становятся русскими. Клиенты 4game EU работают на языке
Europe (коды -eu), а не English: для них base="Europe". У новых клиентов (Essence 542) данные языка лежат
в подпапке system\\<код>: тогда русские тексты кладутся в system_ru\\ru.

Ловушка локали. L2.exe у High Five, Epilogue и Gracia Final при Language=8 работает только на локалях RU_LOCALES, на
остальных падает на заставке (docs/RU_CHAT.md, «Капкан»). needs_ru_locale узнаёт такую систему, latin_localization
даёт её localization.ini с Language=1: так клиент работает на любой локали, но чат набирается только латиницей.

Вставка в чат. Ctrl+V клиент не принимает, его заменяет chat_paste.ps1 рядом с этим модулем (docs/RU_CHAT.md, «Вставка в чат»):
один скрипт и для лаунчера (start_chat_paste), и для пакета друзей. У клиентов 4game вставка не проверена, скрипт там не запускается.

Lineage2Ver111: 28 байт заголовка, тело XOR 0xAC, хвост 20 байт, в нём по смещению 12 — CRC32 заголовка и тела.
У клиентов 4game хвоста нет: заголовок и тело. Из консоли — tools/l2ini_plain.py и tools/client_system_ru.py."""

import ctypes
import os
import re
import shutil
import subprocess
import zlib
from contextlib import contextmanager
from pathlib import Path
from uuid import uuid4

from . import paths
from .essence_names import (encode_name_pool, equivalent_zone_rules, npc_names, read_name_pool, translate_action_names, translate_instance_zone_names,
                            translate_item_names, translate_map_zone_names, translate_npc_names, translate_zone_texts)
from .essence_skill_names import SKILL_NAME_FILES, equivalent_skill_names, translate_skill_names
from .l2ini import dat_key, decode, encode

EXES = ("L2.exe", "L2.bin")
INI = "L2Hub.ini"
CHAT_PASTE = "ChatPaste.ps1"  # имя скрипта вставки в пакете друзей, в корне клиента рядом с Play.bat
EDITS = {
    "ServerAddr": None,  # подставляется адрес
    "ExternalLogin": "false",
    "CmdLineLogin": "false",
    "FrostModule": "false",
    "IsL2AutoLogOn": "False",
    "L2ID": "",
    "L2Passwd": "",
}
OPTIONAL = {"FrostModule"}  # у штатной системы High Five (NCSoft) Frost нет — и строки нет
HEADER = "Lineage2Ver111".encode("utf-16-le")
FOOTER = 20
RU_LOCALES = (0x419, 0x412)  # русская и корейская: на них L2.exe с проверкой локали пускает Language=8
REFUSAL = "cannot run in this locale".encode("utf-16-le")  # текст отказа, по нему в L2.exe узнаётся проверка


def plain_ini(raw: bytes, addr: str) -> bytes:
    _, data = decode(raw)
    bom = data[:2] == b"\xff\xfe"
    # Однобайтный текст бывает с байтами cp1251: latin-1 сохраняет каждый байт как есть.
    text = data[2:].decode("utf-16-le") if bom else data.decode("latin-1")
    for key, value in EDITS.items():
        value = addr if value is None else value
        text, count = re.subn(rf"(?m)^(\s*{key}\s*=)[^\r\n]*", lambda m: m.group(1) + value, text)
        if count != 1 and not (count == 0 and key in OPTIONAL):
            raise ValueError(f"в L2.ini строк {key}: {count}, ожидалась одна")
    return b"\xff\xfe" + text.encode("utf-16-le") if bom else text.encode("latin-1")


def is_4game(p: dict) -> bool:
    """Клиент запускается с открытым ini (-INI=.\\L2Hub.ini) — Classic, Essence."""
    return any(str(a).upper().startswith("-INI=") for a in (p.get("client") or {}).get("args", []))


def chat_paste_on(p: dict) -> bool:
    """Ctrl+V в чате через chat_paste.ps1: у клиентов 4game не проверено, там скрипт мог бы перехватить чужую вставку."""
    return not is_4game(p)


def chat_paste_script() -> Path:
    return paths.PACKAGE / "chat_paste.ps1"


def start_chat_paste(client: Path) -> None:
    """Запустить вставку для клиента в этой папке; скрипт закончится вместе с клиентом. Без вставки клиент работает: ошибка не важна."""
    powershell = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "WindowsPowerShell" / "v1.0" / "powershell.exe"
    try:
        subprocess.Popen([str(powershell), "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", str(chat_paste_script()), "-ClientDir", str(client)],
                         creationflags=subprocess.CREATE_NO_WINDOW, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except OSError:
        pass


def executable_name(system: Path) -> str | None:
    """Имя файла в выбранной системе. У некоторых раздач 4game есть только L2.bin."""
    return next((name for name in EXES if (system / name).is_file()), None)


def ready_4game(system: Path) -> bool:
    """Для запуска нужны сам клиент и готовый L2Hub.ini либо исходный L2.ini для его создания."""
    return executable_name(system) is not None and ((system / INI).is_file() or (system / "L2.ini").is_file())


def ensure_ini(system: Path, addr: str = "127.0.0.1", force: bool = False) -> Path:
    """L2Hub.ini в папке системы из её L2.ini. Уже есть — не трогаем (клиент дописывает в него свои настройки),
    force — пересобрать (другой адрес сервера)."""
    out = system / INI
    if out.is_file() and not force:
        return out
    src = system / "L2.ini"
    if not src.is_file():
        raise FileNotFoundError(f"В {system} нет L2.ini — это не система клиента 4game")
    out.write_bytes(plain_ini(src.read_bytes(), addr))
    return out


def ver111_decode(raw: bytes) -> tuple[bytes, bytes]:
    """Тело и хвост; у клиентов 4game хвоста нет (тогда хвост — b""): узнаём по CRC32 на его месте."""
    if not raw.startswith(HEADER):
        raise ValueError("нет заголовка Lineage2Ver111")
    tail = raw[-FOOTER:]
    if len(raw) >= len(HEADER) + FOOTER and tail[12:16] == zlib.crc32(raw[:-FOOTER]).to_bytes(4, "little"):
        return bytes(b ^ 0xAC for b in raw[len(HEADER):-FOOTER]), tail
    return bytes(b ^ 0xAC for b in raw[len(HEADER):]), b""


def ver111_encode(plain: bytes, footer: bytes) -> bytes:
    data = bytes(b ^ 0xAC for b in plain)
    if not footer:
        return HEADER + data
    crc = zlib.crc32(HEADER + data).to_bytes(4, "little")
    return HEADER + data + footer[:12] + crc + footer[16:]


def section(text: str, name: str) -> tuple[int, int]:
    m = re.search(rf"^\[{name}\]\r?\n(.*?)(?=^\[|\Z)", text, flags=re.M | re.S)
    if not m:
        raise ValueError(f"в localization.ini нет раздела [{name}]")
    return m.start(1), m.end(1)


def base_code(text: str, base: str) -> str:
    """Код текстов базового языка: e у English, eu у Europe (клиенты 4game EU)."""
    s, e = section(text, base)
    m = re.search(rf"^{base}_Code=(\w+)", text[s:e], flags=re.M)
    if not m:
        raise ValueError(f"в [{base}] нет {base}_Code")
    return m.group(1)


def set_language(text: str, number: int) -> str:
    """Строка Language= в разделе [LanguageSet] — на номер языка: 8 — Russia, 1 — English."""
    s, e = section(text, "LanguageSet")
    body, n = re.subn(r"^Language=\d+", f"Language={number}", text[s:e], flags=re.M)
    if n != 1:
        raise ValueError("в [LanguageSet] нет строки Language=")
    return text[:s] + body + text[e:]


def needs_ru_locale(system: Path) -> bool:
    """Клиент этой системы работает только на локалях RU_LOCALES: в её localization.ini Language=8, а в exe есть проверка."""
    loc = system / "localization.ini"
    if not loc.is_file() or not (name := executable_name(system)):
        return False
    exe = system / name
    try:
        text = ver111_decode(loc.read_bytes())[0].decode("latin-1")
        s, e = section(text, "LanguageSet")
    except ValueError:
        return False
    return re.search(r"^Language=8\b", text[s:e], flags=re.M) is not None and REFUSAL in exe.read_bytes()


def latin_localization(system: Path) -> bytes:
    """localization.ini системы с Language=1 (English): с ним L2.exe работает на любой локали, чат — только латиницей."""
    plain, footer = ver111_decode((system / "localization.ini").read_bytes())
    return ver111_encode(set_language(plain.decode("latin-1"), 1).encode("latin-1"), footer)


def system_lcid() -> int:
    """Системная локаль Windows, её и смотрит L2.exe. Свой WinDLL: общий ctypes.windll с чужими argtypes ломает окно."""
    return ctypes.WinDLL("kernel32").GetSystemDefaultLCID()


def russian_localization(text: str, real_texts: bool, base: str = "English") -> str:
    """Language=8; раздел [Russia] — значения из [base], код текстов — ru (настоящие тексты) или код base."""
    text = set_language(text, 8)

    s, e = section(text, base)
    values = dict(re.findall(rf"^{base}_(\w+)=(.*?)\r?$", text[s:e], flags=re.M))
    s, e = section(text, "Russia")
    lines = []
    for line in text[s:e].splitlines(keepends=True):
        m = re.match(r"^Russia_(\w+)=(.*?)(\r?\n?)$", line)
        if m and m.group(1) == "Code":
            line = f"Russia_Code={'ru' if real_texts else values['Code']}{m.group(3)}"
        elif m and m.group(1) in values:
            line = f"Russia_{m.group(1)}={values[m.group(1)]}{m.group(3)}"
        lines.append(line)
    return text[:s] + "".join(lines) + text[e:]


def _copy_localization_file(source: Path | bytes, target: Path) -> None:
    if isinstance(source, bytes):
        target.write_bytes(source)
    else:
        shutil.copy2(source, target)


def _essence_text_table(baseline: Path) -> bool:
    # Таблицы игрового режима могут различаться между клиентами одного протокола.
    name = baseline.name.lower()
    label = name.removesuffix("-eu.dat").split("_classic", 1)[0]
    return name in _ESSENCE_ZONE_NAMES or name in SKILL_NAME_FILES or label in {
        "actionname", "commandname", "credit", "eula", "gametip", "itemname", "npcname", "obscene", "servername",
        "sysstring", "systemmsg",
    }


def _named_table(path: Path, label: str) -> bool:
    return path.name.lower().partition("-")[0] in (label, f"{label}_classic", f"{label}_classicaden")


def _essence_dat(source: Path, baseline: Path) -> Path | bytes:
    """Клиент 542 открывает DAT с тем же ключом, что у соответствующего файла EU."""
    expected = dat_key(baseline)
    actual, plain = decode(source.read_bytes())
    if baseline.name.lower() in _ESSENCE_ZONE_NAMES:
        table = _ESSENCE_ZONE_NAMES[baseline.name.lower()]
        native = decode(baseline.read_bytes())[1]
        # Подлинный русский DAT того же формата можно использовать целиком, если совпадают все параметры зон.
        if expected == "ncsoft":
            if actual == expected and equivalent_zone_rules(native, plain, table):
                return source
            raise ValueError("для особых зон нужен готовый DAT NCSoft с совпадающими параметрами зон")
        translate = _ESSENCE_ZONE_TABLES[table]
        if table == _ESSENCE_ZONES_EU:
            translated = translate(native, plain)
        elif equivalent_zone_rules(native, plain, table):
            translated = translate(plain)
        else:
            translated = translate(native)
        if translated == native:
            return baseline
        if actual == expected and translated == plain:
            return source
        return encode(translated)
    skill_names = baseline.name.lower() in SKILL_NAME_FILES
    action_names = baseline.name.lower() == _ESSENCE_ACTIONS_EU.lower()
    if skill_names or action_names or _named_table(baseline, "npcname"):
        native = decode(baseline.read_bytes())[1]
        merge = translate_skill_names if skill_names else translate_action_names if action_names else translate_npc_names
        translated = merge(native, plain)
        if translated == native:
            return baseline
        if actual == expected and (translated == plain or (skill_names and expected == "ncsoft"
                                                           and equivalent_skill_names(translated, plain))):
            return source
        # Свести подписи со штатными иконками на ключе NCSoft нельзя: берём подлинный русский файл целиком, с его номерами иконок.
        if action_names and actual == expected == "ncsoft":
            return source
        if expected != "community":
            raise ValueError("для этого клиента нужен совместимый DAT на ключе NCSoft")
        return encode(translated)
    if expected == actual:
        return source
    if expected != "community":
        raise ValueError("этот клиент ожидает DAT на ключе NCSoft")
    if decode(baseline.read_bytes())[1] == plain:
        return baseline
    return encode(plain)


@contextmanager
def _localization_stage(parent: Path):
    # При перемещении Windows сохраняет ACL. Создаём обычную папку, чтобы она унаследовала права клиента.
    stage = parent / f"l2hub-ru-{uuid4().hex}"
    stage.mkdir()
    try:
        yield stage
    finally:
        shutil.rmtree(stage, ignore_errors=True)


def _update_localization(dst: Path, files: dict[Path, Path | bytes], loc: Path, data: bytes, backup: Path) -> None:
    """Готовим все файлы до записи, сохраняем прежние и восстанавливаем их при сбое выкладки."""
    with _localization_stage(dst) as stage:
        staged = {}
        for target, source in files.items():
            if target.is_file():
                content = source if isinstance(source, bytes) else source.read_bytes()
                if content == target.read_bytes():
                    continue
            ready = stage / target.relative_to(dst)
            ready.parent.mkdir(parents=True, exist_ok=True)
            _copy_localization_file(source, ready)
            staged[target] = ready
        if not loc.is_file() or loc.read_bytes() != data:
            ready = stage / loc.name
            ready.write_bytes(data)
            staged[loc] = ready

        saved = {}
        for target in staged:
            if target.is_file():
                original = backup / target.relative_to(dst)
                original.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(target, original)
                saved[target] = original

        written = []
        try:
            for target, ready in staged.items():
                target.parent.mkdir(parents=True, exist_ok=True)
                ready.replace(target)
                written.append(target)
        except OSError:
            for target in reversed(written):
                ready = staged[target]
                if target in saved:
                    shutil.copy2(saved[target], ready)
                    ready.replace(target)
                else:
                    target.replace(ready)
            raise


_NAME_POOL = "L2GameDataName.dat"
_ESSENCE_ACTIONS_EU = "ActionName_ClassicAden-eu.dat"
_ESSENCE_ZONES_EU = "TimeZoneData_ClassicAden-eu.dat"
_ESSENCE_ZONE_TABLES = {
    _ESSENCE_ZONES_EU: translate_zone_texts,
    "ZoneName_ClassicAden-eu.dat": translate_map_zone_names,
    "InstantZoneData_ClassicAden-eu.dat": translate_instance_zone_names,
}
_ESSENCE_ZONE_NAMES = {name.lower(): name for name in _ESSENCE_ZONE_TABLES}


def ensure_essence_zone_texts(client: Path, backup: Path, out=print) -> bool:
    """Готовит русские тексты особых зон, названия на карте и подписи действий в системе Essence 542.

    Пишет только в system_ru. Вернёт True, если файлы изменились."""
    dst = client / "system_ru"
    original_system = client / "system"
    if dst.resolve() == original_system.resolve():
        raise ValueError("Укажи отдельную папку для русской системы клиента.")
    loc = dst / "localization.ini"
    original_loc = loc.read_bytes()
    plain, _ = ver111_decode(original_loc)
    text = plain.decode("latin-1")
    # Русский ввод с текстами EU — самостоятельный выбор пользователя.
    if base_code(text, "Russia") != "ru":
        return False

    ru_dir = dst / "ru"
    eu_dir = original_system / "eu"
    files = {}
    action_baseline = eu_dir / _ESSENCE_ACTIONS_EU
    action_target = ru_dir / "ActionName_ClassicAden-ru.dat"
    if action_baseline.is_file() and action_target.is_file():
        try:
            corrected = _essence_dat(action_target, action_baseline)
            content = corrected if isinstance(corrected, bytes) else corrected.read_bytes()
            if content != action_target.read_bytes():
                files[action_target] = content
        except (OSError, ValueError) as exc:
            out(f"{action_target.name}: {exc}")
    for name, translate in _ESSENCE_ZONE_TABLES.items():
        target = ru_dir / (name.removesuffix("-eu.dat") + "-ru.dat")
        baseline = eu_dir / name
        source = target if target.is_file() else baseline
        if not source.is_file():
            continue
        try:
            original = source.read_bytes()
            key, ready = decode(original)
            if baseline.is_file() and dat_key(baseline) != key:
                raise ValueError("несовместимый ключ DAT")
            translated = translate(ready)
            if translated != ready and key != "community":
                raise ValueError("DAT на ключе NCSoft: нужен готовый совместимый русский файл")
            if translated != ready or not target.is_file():
                files[target] = encode(translated) if translated != ready else original
        except (OSError, ValueError) as exc:
            out(f"{target.name}: {exc}")
    if not files:
        return False
    _update_localization(dst, files, loc, original_loc, backup)
    return True


class _ItemNames:
    """В ru добавляем строки в конец штатного пула, сохраняя все его существующие индексы."""

    def __init__(self, base: Path, dst: Path):
        self.base = base
        self.dst = dst
        self.key = None
        self.pool = []
        self.original_size = 0
        self.donor_pools = {}

    def merge(self, donor: Path, baseline: Path) -> Path | bytes:
        if self.key is None:
            if not self.base.is_file():
                raise ValueError("нет штатного файла L2GameDataName.dat")
            key, raw = decode(self.base.read_bytes())
            self.pool = read_name_pool(raw)
            if self.dst.is_file():
                try:
                    old_key, old_raw = decode(self.dst.read_bytes())
                    old_pool = read_name_pool(old_raw)
                    if key == old_key and old_pool[:len(self.pool)] == self.pool:
                        self.pool = old_pool
                except ValueError:
                    pass
            self.key = key
            self.original_size = len(self.pool)

        pool = next((p for p in (donor.parent / _NAME_POOL, donor.parent.parent / _NAME_POOL) if p.is_file()), None)
        if pool is None:
            raise ValueError("рядом с переводом нет L2GameDataName.dat")
        if pool not in self.donor_pools:
            self.donor_pools[pool] = read_name_pool(decode(pool.read_bytes())[1])
        key, raw = decode(baseline.read_bytes())
        donor_key, donor_raw = decode(donor.read_bytes())
        if key == donor_key and raw == donor_raw and self.pool == self.donor_pools[pool]:
            return baseline
        work_pool = self.pool.copy()
        merged = translate_item_names(raw, donor_raw, work_pool, self.donor_pools[pool])
        if merged == raw:
            return baseline
        if key == donor_key and merged == donor_raw and work_pool == self.pool:
            return donor
        if key != "community" or (len(work_pool) != len(self.pool) and self.key != "community"):
            raise ValueError("для этого клиента нужен совместимый DAT на ключе NCSoft")
        encoded = encode(merged)
        self.pool = work_pool
        return encoded

    def stage(self, files: dict[Path, Path | bytes]) -> None:
        if len(self.pool) > self.original_size:
            files[self.dst] = encode(encode_name_pool(self.pool))


def make_system_ru(client: Path, src: str = "system", dst: str = "system_ru", ru_files: Path | None = None,
                   base: str = "English", out=print, *, backup: Path | None = None, report=None) -> Path:
    """Копия системы с языком Russia. Повторный запуск обновляет localization.ini (собирается из src каждый раз)."""
    src_dir, dst_dir = client / src, client / dst
    if src_dir.resolve() == dst_dir.resolve():
        raise ValueError("Укажи отдельную папку для русской системы клиента.")
    loc_src = src_dir / "localization.ini"
    raw = loc_src.read_bytes()
    plain, footer = ver111_decode(raw)
    if ver111_encode(plain, footer) != raw:
        raise ValueError("пересборка localization.ini не совпала с оригиналом — формат не тот, ничего не меняю")

    text = plain.decode("latin-1")  # байты как есть: в файле корейские комментарии в ANSI
    code = base_code(text, base)
    lang_src = src_dir / code if (src_dir / code).is_dir() else src_dir  # Essence 542: system\eu
    target = dst_dir / "ru" if lang_src != src_dir else dst_dir
    base_texts = {f.name[:-len(f"-{code}.dat")].lower() + "-ru.dat": f for f in lang_src.glob(f"*-{code}.dat")}
    real = {f.name.lower(): f for f in sorted(ru_files.glob("*-ru.dat")) if f.is_file()} if ru_files else {}
    summary = {"imported": 0, "skipped": []}
    if backup is not None and not any(name in real and _essence_text_table(f) for name, f in base_texts.items()):
        raise ValueError("В папке нет поддерживаемых русских DAT Essence 542.")

    files: dict[Path, Path | bytes] = {}
    if ru_files:
        if lang_src != src_dir:
            for f in lang_src.iterdir():
                if f.is_file() and not f.name.lower().endswith(f"-{code}.dat"):
                    to = target / f.name
                    if backup is None or not to.exists():
                        files[to] = f
        if backup is None:
            for f in real.values():
                files[target / f.name] = f
        preserved = 0
        pool = lang_src / _NAME_POOL
        if not pool.is_file():
            pool = src_dir / _NAME_POOL
        item_names = _ItemNames(pool, target / _NAME_POOL)
        for name in sorted(real.keys() - base_texts.keys()):
            summary["skipped"].append([name, "Нет соответствующей таблицы установленного клиента."])
        for f in sorted(base_texts.values()):
            name = f.name[:-len(f"-{code}.dat")] + "-ru.dat"
            to = target / name
            if backup is None:
                if name.lower() not in real:
                    files[to] = f
                    out(f"нет русского {name} — положен {f.name}")
                continue

            user_file = real.get(name.lower())
            if not _essence_text_table(f):
                files[to] = f
                preserved += int(user_file is not None)
                if user_file:
                    summary["skipped"].append([user_file.name, "Используется штатная таблица игрового режима."])
                continue
            merge = item_names.merge if _named_table(f, "itemname") else _essence_dat
            if user_file:
                try:
                    out(f"Проверяю {name}")
                    files[to] = merge(user_file, f)
                    summary["imported"] += 1
                    if f.name.lower() == _ESSENCE_ACTIONS_EU.lower() and files[to] == user_file and dat_key(f) == "ncsoft":
                        out(f"{name}: подключён целиком, иконки действий могут отличаться от штатных")
                    continue
                except (OSError, ValueError) as exc:
                    out(f"Пропущен {name}: {exc}")
                    summary["skipped"].append([user_file.name, str(exc)])
            if to.is_file():
                try:
                    files[to] = merge(to, f)
                    continue
                except (OSError, ValueError) as exc:
                    out(f"Файл {name} в system_ru не подходит: {exc}")
            if f.name.lower() in _ESSENCE_ZONE_NAMES:
                try:
                    files[to] = merge(f, f)
                    continue
                except (OSError, ValueError) as exc:
                    out(f"Пропущен {name}: {exc}")
            files[to] = f
            out(f"нет русского {name} — положен {f.name}")
        if backup is not None and not summary["imported"]:
            if report:
                report(summary)
            if any("ни один известный ключ не подошёл" in reason.lower() for _, reason in summary["skipped"]):
                raise ValueError("Русские тексты зашифрованы другим ключом. Этот комплект не подходит. Выбери другие DAT для Essence 542.")
            raise ValueError("В папке нет читаемых русских DAT, подходящих установленному клиенту Essence 542.")
        item_names.stage(files)
        if preserved:
            out(f"Штатные таблицы игрового режима сохранены: {preserved}")
        out(f"русских текстов: {summary['imported'] if backup is not None else len(real)} -> {target}")

    patched = russian_localization(text, bool(real), base).encode("latin-1")
    localized = dst_dir / loc_src.name
    data = ver111_encode(patched, footer)
    if not dst_dir.exists():
        # При обычном выборе языка тоже публикуем копию целиком. Иначе после сбоя копирования
        # следующий запуск может принять уже скопированный L2.exe или L2.bin за готовую русскую систему.
        with _localization_stage(client) as temp:
            stage = temp / "system"
            shutil.copytree(src_dir, stage)
            prepared = {stage / to.relative_to(dst_dir): source for to, source in files.items()}
            for to, source in prepared.items():
                to.parent.mkdir(exist_ok=True)
                _copy_localization_file(source, to)
            (stage / loc_src.name).write_bytes(data)
            stage.rename(dst_dir)
        out(f"скопировано: {src_dir} -> {dst_dir}")
    elif backup is not None:
        _update_localization(dst_dir, files, localized, data, backup)
    else:
        for to, source in files.items():
            to.parent.mkdir(exist_ok=True)
            shutil.copy2(source, to)
        localized.write_bytes(data)
    out(f"{dst_dir / loc_src.name}: Language=8 (Russia), тексты {'ru' if real else code}, шрифты и текстуры — {base}")
    if report:
        report(summary)
    return dst_dir


def sync_essence_npc_names(client: Path | None, game: Path) -> None:
    """Русские имена для текстовых объявлений сервера. DAT и выписка остаются на машине пользователя."""
    target = game / "data" / "lang" / "ru" / "ClientNpcNames.properties"
    if not client or not client.is_dir():
        return  # клиент не указан или диск с ним отключён: прежняя выписка остаётся, имена не обнуляем
    names = {}
    if client:
        for system in ("system_ru", "system"):
            root = client / system
            for folder, suffix in ((root / "ru", "ru"), (root, "ru"), (root / "eu", "eu"), (root, "eu")):
                for mode in ("_ClassicAden", "_Classic", ""):
                    source = folder / f"NpcName{mode}-{suffix}.dat"
                    if source.is_file():
                        try:
                            for npc_id, name in npc_names(decode(source.read_bytes())[1]).items():
                                names.setdefault(npc_id, name)
                        except ValueError as exc:
                            print(f"Пропущен {source.name}: {exc}")
    if names or target.is_file():
        target.parent.mkdir(parents=True, exist_ok=True)
        lines = []
        for npc_id, name in sorted(names.items()):
            name = name.strip().replace("\\", "\\\\")
            if "\n" not in name and "\r" not in name:
                lines.append(f"npc.{npc_id}={name}\n")
        content = "".join(lines)
        if not target.is_file() or target.read_text(encoding="utf-8") != content:
            with _localization_stage(target.parent) as stage:
                ready = stage / target.name
                ready.write_text(content, encoding="utf-8", newline="\n")
                ready.replace(target)


def describe(system: str) -> str:
    """Подпись «Система» в профиле после выбора языка в окне."""
    lang = "язык Russia — копия штатной системы" if language(system) == "ru" else "штатная, EU (английский)"
    return f"клиент 4game, система {system}: {lang}; открытый {INI} на 127.0.0.1"


def language(system: str) -> str:
    """Язык по папке системы профиля: system_ru — русский, иначе — английский (EU)."""
    return "ru" if system.lower().endswith("_ru") else "en"
