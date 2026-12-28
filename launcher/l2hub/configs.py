# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настройки сборки: схема из .ini (Mobius) или .properties (L2J 2.0.6 La2offline) и запись правок с бэкапом.

Схема — файл -> разделы -> ключи с описанием, значением и умолчанием. Описание ключа — блок
комментариев прямо над ним; строка «Default: ...» в нём даёт умолчание; заголовки вида
«# ----- / # Название / # -----» дают разделы. Тип выводится из значения.
"""

import json
import os
import re
import shutil
import tempfile
import threading
import time
from datetime import datetime
from decimal import Decimal, InvalidOperation
from html import escape
from pathlib import Path
from xml.etree import ElementTree

DEFAULT_RE = re.compile(r"^\s*(?:Default|По умолчанию):\s*(.*)$", re.IGNORECASE)  # второе — у La2offline
DASHES_RE = re.compile(r"^#\s*(?:-{5,}|={5,})\s*$")  # рамка заголовка раздела: «-----» у Mobius, «=====» у L2J 2.0.6
# Доступом к базе управляет лаунчер: эти файлы в схему не попадают и не правятся.
SKIP_FILES = {"Database.ini"}
# Значения таких ключей не выгружаются и не правятся через схему.
SECRET_RE = re.compile(r"password|secret|token|^StatusPW$", re.IGNORECASE)  # StatusPW — пароль телнета L2J 2.0.6
NOT_SECRET = {"AllowChangePassword"}
# Конфиги по семейству сервера (servers.config_family); формат один: «# описание», «Ключ = значение».
PATTERNS = {"l2j2": "*.properties"}  # старые L2J 2.0 — у сборок-комбайнов вроде La2offline
COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)


def _outside_comments(text: str, matches) -> list:
    """Совпадения вне <!-- … --> (в комментариях конфигов Mobius лежат примеры с теми же тегами)."""
    spans = [m.span() for m in COMMENT_RE.finditer(text)]
    return [m for m in matches if not any(a <= m.start() < b for a, b in spans)]


def xml_attr(text: str, key: str) -> str | None:
    """Значение первого атрибута key="…" в XML-конфиге (ClassMaster.xml: classChangeEnabled); нет — None."""
    found = _outside_comments(text, re.finditer(rf'\b{re.escape(key)}="([^"]*)"', text))
    return found[0].group(1) if found else None


def _set_xml_attr(text: str, key: str, value: str) -> str:
    found = _outside_comments(text, re.finditer(rf'\b{re.escape(key)}="([^"]*)"', text))
    if not found:
        raise KeyError(key)
    m = found[0]
    return text[:m.start(1)] + value.replace('"', "&quot;") + text[m.end(1):]


def _set_xml_node_attrs(text: str, tag: str, selector: dict, attributes: dict) -> str:
    """Правит только выбранную самозакрывающуюся запись, сохраняя комментарии и соседние строки.
    Подходящих записей несколько — правится последняя: у Mobius действует она."""
    match = None
    for found in _outside_comments(text, re.finditer(rf"<{re.escape(tag)}\b[^<>]*/>", text)):
        node = ElementTree.fromstring(found[0])
        if all(node.get(key) == value for key, value in selector.items()):
            match = found
    if match is None:
        raise KeyError(tag)
    updated = match[0]
    for key, value in attributes.items():
        attribute = re.compile(rf"""(?<!\S)({re.escape(key)}\s*=\s*)(["'])(.*?)\2""")
        quoted = escape(str(value), quote=True)
        if attribute.search(updated):
            updated = attribute.sub(lambda m: f'{m[1]}"{quoted}"', updated, count=1)
        else:
            updated = re.sub(r"\s*/>$", f' {key}="{quoted}" />', updated)
    return text[:match.start()] + updated + text[match.end():]


def _set_xml_block(text: str, parent: str, block: str, value: str) -> str:
    """Все <block>…</block> внутри <parent …> (вне комментариев) — заменить на value сразу после открывающего тега."""
    head = _outside_comments(text, re.finditer(rf"<{re.escape(parent)}\b[^>]*>[ \t]*\r?\n?", text))
    if not head:
        raise KeyError(parent)
    newline = "\r\n" if "\r\n" in text else "\n"
    old = _outside_comments(text, re.finditer(rf"[ \t]*<{re.escape(block)}\b.*?</{re.escape(block)}>[ \t]*\r?\n?", text, re.DOTALL))
    for m in reversed(old):
        text = text[:m.start()] + text[m.end():]
    at = head[0].end()
    return text[:at] + value.replace("\n", newline) + text[at:]


def pattern(p: dict) -> str:
    from . import servers  # noqa: PLC0415 — servers тянет catalog и l2solo; configs остаётся лёгким

    return PATTERNS.get(servers.config_family(p), "*.ini")


def is_secret(key: str) -> bool:
    return bool(SECRET_RE.search(key)) and key not in NOT_SECRET


def _continues(line: str) -> bool:
    """Строка ключа продолжается на следующей, если кончается нечётным числом «\\» (как в Java Properties: пробел после
    черты продолжение отменяет)."""
    s = line.rstrip("\r\n")
    return (len(s) - len(s.rstrip("\\"))) % 2 == 1


def _logical_value(lines: list[str], i: int, first: str) -> tuple[str, int]:
    """Значение ключа со строками-продолжениями и индекс последней строки, которую оно заняло."""
    parts = [first]
    while _continues(parts[-1]) and i + 1 < len(lines):
        parts[-1] = parts[-1].rstrip("\r\n")[:-1]
        i += 1
        parts.append(lines[i].lstrip())
    return "".join(parts), i


def infer_type(value: str) -> str:
    v = value.strip()
    if v.lower() in ("true", "false"):
        return "bool"
    if re.fullmatch(r"-?\d+", v):
        return "int"
    if re.fullmatch(r"-?\d+\.\d*", v):
        return "float"
    if ";" in v or ("," in v and " " not in v):
        return "list"
    return "string"


def parse_ini(path: Path) -> dict:
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    sections = []
    current = {"title": "", "keys": []}
    comments: list[str] = []
    i = 0
    while i < len(lines):
        line = lines[i].rstrip()
        if DASHES_RE.match(line):
            # Заголовок раздела: строка тире, строки с названием, снова тире.
            title_lines = []
            j = i + 1
            while j < len(lines) and lines[j].startswith("#") and not DASHES_RE.match(lines[j]):
                title_lines.append(lines[j].lstrip("#").strip())
                j += 1
            if j < len(lines) and DASHES_RE.match(lines[j]):
                if current["keys"] or current["title"]:
                    sections.append(current)
                current = {"title": " ".join(t for t in title_lines if t), "keys": []}
                comments = []
                i = j + 1
                continue
        if line.startswith("#"):
            comments.append(line.lstrip("#").strip())
        elif not line.strip():
            comments = []
        elif "=" in line:
            key, _, value = lines[i].partition("=")
            key = key.strip()
            value, i = _logical_value(lines, i, value)
            default = None
            desc = []
            for c in comments:
                m = DEFAULT_RE.match(c)
                if m:
                    default = m.group(1).strip()
                elif c:
                    desc.append(c)
            secret = is_secret(key)
            current["keys"].append({
                "key": key,
                "value": "" if secret else value.strip(),
                "secret": secret,
                "default": default,
                "type": infer_type(value),
                "description": " ".join(desc),
            })
            comments = []
        i += 1
    if current["keys"] or current["title"]:
        sections.append(current)
    return {"file": path.name, "sections": sections}


def config_files(server: Path, part: str, glob: str = "*.ini") -> list[Path]:
    cfg = server / part / "config"
    files = sorted(cfg.glob(glob)) + sorted((cfg / "Custom").glob(glob))
    return [f for f in files if f.name not in SKIP_FILES]


def build(server: Path, glob: str = "*.ini") -> dict:
    result = {}
    for part in ("game", "login"):
        result[part] = [
            dict(parse_ini(f), group="Custom" if f.parent.name == "Custom" else "Core")
            for f in config_files(server, part, glob)
        ]
    return result


def _locate(server: Path, part: str, file: str) -> Path:
    if part not in ("game", "login") or file in SKIP_FILES or "/" in file or "\\" in file:
        raise ValueError(f"Нельзя править {part}/{file}")
    for candidate in (server / part / "config" / file, server / part / "config" / "Custom" / file):
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(f"Нет файла {part}/{file}")


def ensure_value(server: Path, backup_root: Path, part: str, file: str, key: str, value: str, comment: str = "") -> bool:
    """Ключ в .ini равен value: есть — правится как в save_edits, нет — дописывается в конец файла (с комментарием над ним).
    Уже так или файла нет — ничего не трогается (False). Перед записью — бэкап файла, как у save_edits."""
    try:
        path = _locate(server, part, file)
    except FileNotFoundError:
        return False
    # Файл бывает не в UTF-8 (cp1251 в старых комментариях): ключи ASCII, байты комментариев сохраняем, как save_edits.
    text = path.read_bytes().decode("utf-8-sig", errors="surrogateescape")
    m = re.search(rf"^\s*{re.escape(key)}\s*=[ \t]*(.*?)\s*$", text, re.MULTILINE)
    if m:
        if m.group(1) == value:
            return False
        save_edits(server, backup_root, [{"part": part, "file": file, "key": key, "value": value}])
        return True
    raw = path.read_bytes()
    newline = "\r\n" if b"\r\n" in raw else "\n"
    target = backup_root / datetime.now().strftime("%Y-%m-%d_%H-%M-%S") / path.relative_to(server)
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(path, target)
    tail = (newline if raw and not raw.endswith(b"\n") else "") + newline
    tail += "".join(f"# {c}{newline}" for c in comment.splitlines()) + f"{key} = {value}{newline}"
    path.write_bytes(raw + tail.encode("utf-8"))
    return True


KEY_LINE_RE = re.compile(r"^(\s*([^#!=\s][^=]*?)\s*=[ \t]*)(.*)$")
BOM = b"\xef\xbb\xbf"


def _ini_keys(lines: list[str]) -> dict[str, tuple[int, int, str]]:
    """Ключи .ini по порядку в файле: первая строка, последняя (с продолжениями «\\»), значение. Повтор ключа — первый,
    как у save_edits. Строки — без переводов строк."""
    out, i = {}, 0
    while i < len(lines):
        m = KEY_LINE_RE.match(lines[i])
        if not m:
            i += 1
            continue
        value, last = _logical_value(lines, i, m.group(3))
        out.setdefault(m.group(2), (i, last, value.strip()))
        i = last + 1
    return out


def new_with(cur: bytes, new: bytes, values: dict[str, str]) -> tuple[bytes, list[str]]:
    """Файл сборки, где ключам, которых в сервере ещё нет, поставлены values (значения действующего режима)."""
    def bare(data: bytes) -> list[str]:
        return data.removeprefix(BOM).decode("utf-8", errors="surrogateescape").splitlines()

    have, lines, done = _ini_keys(bare(cur)), new.decode("utf-8", errors="surrogateescape").splitlines(keepends=True), []
    for key, (first, last, value) in _ini_keys(bare(new)).items():
        if key in values and key not in have and first == last and value.lower() != values[key].lower():
            line = lines[first]
            body = line.rstrip("\r\n")
            lines[first] = KEY_LINE_RE.match(body.removeprefix("\ufeff")).group(1) + values[key] + line[len(body):]
            done.append(key)
    return "".join(lines).encode("utf-8", errors="surrogateescape"), done


def merge_ini(cur: bytes, new: bytes, base: bytes | None) -> tuple[bytes, dict]:
    """Слить .ini новой сборки в .ini сервера, где его правили (окно, выключатели, руками). base — что выложила прошлая
    сборка (None — неизвестно). Ключа нет в сервере — дописывается с комментарием над ним из сборки, после соседнего
    ключа, который в сервере есть. Значение в сервере как в base, а сборка его поменяла — берётся из сборки. Значение
    меняли и в сервере, и в сборке (или base неизвестен) — остаётся серверное, ключ — в отчёте "kept". Ключи, которых
    в сборке больше нет, и всё прочее в файле не трогаются; кодировка, BOM и переводы строк — как были."""
    def lines_of(data: bytes) -> list[str]:
        return data.removeprefix(BOM).decode("utf-8", errors="surrogateescape").splitlines(keepends=True)

    srv, nw = lines_of(cur), lines_of(new)
    nl = "\r\n" if b"\r\n" in cur else "\n"
    s_keys = _ini_keys([x.rstrip("\r\n") for x in srv])
    n_bare = [x.rstrip("\r\n") for x in nw]
    n_keys = _ini_keys(n_bare)
    b_keys = _ini_keys([x.rstrip("\r\n") for x in lines_of(base)]) if base is not None else None
    report = {"added": [], "updated": [], "kept": []}
    ops: list[tuple[int, int, int, list[str]]] = []  # (строка, порядок, сколько заменить, новые строки)
    pending: list[str] = []
    anchor = None

    def flush():
        if pending:
            pos = s_keys[anchor][1] + 1 if anchor else len(srv)
            ops.append((pos, len(ops), 0, pending[:]))
            pending.clear()

    for key, (first, last, value) in n_keys.items():
        if key not in s_keys:
            top = first
            while top > 0 and n_bare[top - 1].lstrip().startswith("#"):
                top -= 1
            pending.extend([nl, *(x + nl for x in n_bare[top:last + 1])])  # пустая строка перед блоком, как в конфигах Mobius
            report["added"].append(key)
            continue
        flush()
        anchor = key
        s_first, s_last, s_val = s_keys[key]
        if s_val == value:
            continue
        b_val = b_keys[key][2] if b_keys is not None and key in b_keys else None
        if b_val is not None and s_val == b_val:
            prefix = KEY_LINE_RE.match(srv[s_first].rstrip("\r\n")).group(1)
            ops.append((s_first, len(ops), s_last - s_first + 1, [prefix + value + nl]))
            report["updated"].append(key)
        elif b_val is None or value != b_val:
            report["kept"].append(key)
    flush()
    if srv and not srv[-1].endswith(("\n", "\r")) and any(op[0] == len(srv) for op in ops):
        srv[-1] += nl  # дописываем после последней строки — ей нужен перевод строки
    # С конца файла. На одной строке — сначала замена значения, потом вставка перед ней; вставки — в порядке сборки.
    for pos, _, count, lines in sorted(ops, key=lambda op: (op[0], op[2] > 0, op[1]), reverse=True):
        srv[pos:pos + count] = lines
    data = "".join(srv).encode("utf-8", errors="surrogateescape")
    return (BOM if cur.startswith(BOM) else b"") + data, report


def _validated_edit(edit: dict, rules: dict) -> dict:
    """Границы явных полей страниц — те же для GUI и API. Остальные конфиги сохраняют прежнее поведение."""
    rule = rules.get(edit.get("file"), {}).get(edit.get("key")) if edit.get("part") == "game" else None
    if not rule:
        return edit
    value = str(edit["value"]).strip()
    title = rule["title"]
    if rule["type"] == "bool":
        if value.lower() not in ("true", "false"):
            raise ValueError(f"{title}: требуется True или False")
        value = value.capitalize()
    else:
        try:
            number = Decimal(value)
        except InvalidOperation:
            raise ValueError(f"{title}: требуется число") from None
        if not number.is_finite() or not Decimal(str(rule["min"])) <= number <= Decimal(str(rule["max"])):
            raise ValueError(f"{title}: допустимо от {rule['min']} до {rule['max']}")
        if rule["type"] == "int" and number != number.to_integral_value():
            raise ValueError(f"{title}: требуется целое число")
        value = str(int(number)) if rule["type"] == "int" else format(number, "f")
    return {**edit, "value": value}


def _replace_config(path: Path, data: bytes, *, create: bool = False) -> None:
    """Гейм перечитывает конфиги на ходу. До замены ему должен быть виден весь прежний файл."""
    path = path.resolve(strict=not create)
    out = tempfile.NamedTemporaryFile(dir=path.parent, prefix=path.name + ".", suffix=".tmp", delete=False)
    tmp = Path(out.name)
    try:
        with out:
            out.write(data)
            out.flush()
            os.fsync(out.fileno())
        if os.name != "nt" and path.exists():
            shutil.copymode(path, tmp)
        # Короткое чтение без FILE_SHARE_DELETE на Windows иногда мешает замене.
        for delay in (0.1, 0.25, 0.5, None):
            try:
                os.replace(tmp, path)
                return
            except OSError as exc:
                if delay is None or getattr(exc, "winerror", None) not in (5, 32, 33):
                    raise
                time.sleep(delay)
    finally:
        tmp.unlink(missing_ok=True)


def _text_lines(raw: bytes) -> list[str]:
    """Строки файла со своими переводами строк. Байты не в UTF-8 (старые комментарии) переживают запись."""
    lines = re.split(r"(?<=\n)", raw.decode("utf-8-sig", errors="surrogateescape"))
    return lines if lines[-1] else lines[:-1]


def _check_levels(part: str, file: str, text: str) -> None:
    """Связанные ключи: недельные поручения не раньше ежедневных."""
    if part == "game" and Path(file).name == "L2HubX10.ini":
        daily = re.search(r"(?m)^DailyMinLevel\s*=\s*(\d+)", text)
        weekly = re.search(r"(?m)^WeeklyMinLevel\s*=\s*(\d+)", text)
        if daily and weekly and int(weekly[1]) < int(daily[1]):
            raise ValueError("Уровень недельных поручений не может быть ниже уровня ежедневных.")


def ini_values(raw: bytes) -> dict[str, str]:
    """Все ключи .ini с их значениями: повтор ключа — первый, его же правит save_edits."""
    return {key: value for key, (_, _, value) in _ini_keys([x.rstrip("\r\n") for x in _text_lines(raw)]).items()}


def with_base_keys(raw: bytes, base: bytes, keys: list[str], part: str, file: str) -> bytes:
    """Ключи — как записаны в base, байт в байт, с пробелами и переносами «\\». Остальные строки файла не трогаются."""
    lines, source = _text_lines(raw), _text_lines(base)
    for key in keys:
        now, was = (_ini_keys([x.rstrip("\r\n") for x in rows]).get(key) for rows in (lines, source))
        if not now or not was:
            raise KeyError(f"В {part}/{file} нет ключа {key}")
        ending = lines[now[1]][len(lines[now[1]].rstrip("\r\n")):]
        rows = [x.rstrip("\r\n") for x in source[was[0]:was[1] + 1]]
        newline = ending or ("\r\n" if b"\r\n" in raw else "\n")
        lines[now[0]:now[1] + 1] = [x + newline for x in rows[:-1]] + [rows[-1] + ending]
    text = "".join(lines)
    _check_levels(part, file, text)
    return (BOM if raw.startswith(BOM) else b"") + text.encode("utf-8", errors="surrogateescape")


def plan_edits(server: Path, edits: list[dict]) -> dict[Path, tuple[bytes, bytes]]:
    """Проверить весь пакет и подготовить исходные и конечные байты без записи."""
    by_file: dict[tuple[str, str], list[dict]] = {}
    rules = json.loads(Path(__file__).with_name("server_modes.json").read_text(encoding="utf-8")).get("validation", {})
    for e in edits:
        if is_secret(e.get("key", "")):
            raise ValueError(f"Ключ {e['key']} правится только лаунчером")
        e = _validated_edit(e, rules)
        by_file.setdefault((e["part"], e["file"]), []).append(e)

    planned = {}
    for (part, file), items in by_file.items():
        path = _locate(server, part, file)
        raw = path.read_bytes()
        bom = raw.startswith(b"\xef\xbb\xbf")
        if path.suffix.lower() == ".xml":
            text = raw.decode("utf-8-sig")
            for e in items:
                value = str(e["value"])
                try:
                    if e.get("node"):
                        text = _set_xml_node_attrs(text, e["node"], e["selector"], e["attributes"])
                    elif e.get("block"):
                        text = _set_xml_block(text, e["parent"], e["block"], value)
                    else:
                        text = _set_xml_attr(text, e["key"], value.strip())
                except KeyError as err:
                    raise KeyError(f"В {part}/{file} нет {err.args[0]}") from err
            planned[path] = (raw, (BOM if bom else b"") + text.encode("utf-8"))
            continue
        # Сохраняем даже смешанные LF/CRLF и отсутствие последнего перевода строки.
        # U+2028 и другие разделители Unicode в комментариях не начинают новый ключ.
        # Как при переносе настроек, сохраняем исходные байты старых комментариев.
        lines = _text_lines(raw)
        for e in items:
            value = str(e["value"]).replace("\r", " ").replace("\n", " ").strip()
            pattern = re.compile(rf"^(\s*{re.escape(e['key'])}\s*=[ \t]*)(.*)$")
            for idx, line in enumerate(lines):
                m = pattern.match(line.rstrip("\r\n"))
                if m:
                    # Значение с продолжениями «\» заменяется одной строкой.
                    _, last = _logical_value(lines, idx, m.group(2))
                    ending = lines[last][len(lines[last].rstrip("\r\n")):]
                    lines[idx:last + 1] = [m.group(1) + value + ending]
                    break
            else:
                raise KeyError(f"В {part}/{file} нет ключа {e['key']}")
        result = "".join(lines)
        _check_levels(part, file, result)
        planned[path] = (raw, (BOM if bom else b"") + result.encode("utf-8", errors="surrogateescape"))

    return planned


# Общий порядок записи конфигов в процессе лаунчера, включая вложенные вызовы пресетов.
write_lock = threading.RLock()


def save_edits(server: Path, backup_root: Path, edits: list[dict]) -> dict:
    """Пишет правки {part, file, key, value} в .ini. Комментарии и порядок строк не трогаются,
    меняется только значение в строке ключа. Оригиналы изменённых файлов копируются в backup_root.
    В .xml-конфиге key — атрибут (первый вне комментариев); правка {part, file, parent, block, value} заменяет все блоки
    <block> внутри <parent> на value (ClassMaster.xml: цены профессий)."""
    with write_lock:
        return _save_edits(server, backup_root, edits)


def _save_edits(server: Path, backup_root: Path, edits: list[dict]) -> dict:
    return {"saved": len(edits), **write_planned(server, backup_root, plan_edits(server, edits))}


def write_planned(server: Path, backup_root: Path, planned: dict[Path, tuple[bytes, bytes]]) -> dict:
    """Записать подготовленные файлы: сначала копии всех прежних, потом замена. Замок write_lock держит вызывающий."""
    stamp_dir = backup_root / datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
    n = 2
    while stamp_dir.exists():  # две записи в одну секунду — вторая не должна затереть бэкап первой
        stamp_dir = stamp_dir.with_name(f"{stamp_dir.name.split('~')[0]}~{n}")
        n += 1
    # Проверяем и копируем весь набор до записи. Атомарная замена выполняется отдельно для каждого файла.
    for path in planned:
        rel = path.relative_to(server)
        target = stamp_dir / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, target)
    for path, (_, data) in planned.items():
        _replace_config(path, data)
    return {"files": len(planned), "backup": str(stamp_dir)}
