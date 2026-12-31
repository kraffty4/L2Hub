# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Из журнала аварии HotSpot берём только технические строки из начала файла."""

import os
import re
import stat
import time
from pathlib import Path

LIMIT = 200 * 1024
MAX_AGE = 7 * 86400
_NAME = re.compile(r"hs_err_pid([1-9][0-9]{0,9})\.log", re.I | re.ASCII)
_END = re.compile(r"^(?:[- [\t]*(?:Environment\b|VM Arguments\b|System Properties\b|Dynamic libraries\b)|"
                  r"[- ]+(?:P R O C E S S|S Y S T E M)\b)", re.I)
_FATAL = "A fatal error has been detected by the Java Runtime Environment"
_PROBLEM = re.compile(
    r"(?:EXCEPTION_[A-Z0-9_]+|SIG[A-Z0-9]+|STATUS_[A-Z0-9_]+|(?:Internal|Out of Memory) Error\b|"
    r"There is insufficient memory for the Java Runtime Environment|Native memory allocation\b|The paging file is too small\b|"
    r"Java heap space\b|java\.lang\.OutOfMemoryError\b|fatal error:|(?:assert|guarantee)\()"
)
# Командная строка, переменные, имена потоков, произвольный текст и участки памяти в список не входят.
_TECH = re.compile(
    r"^(?:JRE version:|Java VM:|Problematic frame:|Failed to write core dump\b|"
    r"Stack: \[|Native frames:|Java frames:|siginfo:|Current CompileTask:|"
    r"[CVvJj] +(?:\[|[A-Za-z0-9_$]+[./]|\d+ )|"
    r"(?:Heap|Metaspace|Compressed class space|GC Heap History)\b|"
    r"(?:garbage-first|Z|Shenandoah|def new generation|tenured generation) heap\b)"
)
_UNSAFE = re.compile(r"(?i)(?:[\\/@\x00-\x08\x0b-\x1f]|\bsk-[a-z0-9_-]{12,}|"
                     r"\b(?:pass(?:word)?|token|secret|key|user(?:name)?|hostname|bearer)\b|"
                     r"(?:^|\s)-[a-z]|(?<!\w)(?!(?:pid|tid|pc|sp|fp|size|id)=)[\w.-]+\s*=)")
_SESSION = re.compile(r"\bpid\s*=\s*(\d+)", re.I)


def _stamp(path: Path) -> float:
    try:
        meta = path.lstat()
        if stat.S_ISREG(meta.st_mode) and not (getattr(meta, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
            return meta.st_mtime
    except OSError:
        pass
    return 0.0


def recent(server: Path) -> list[Path]:
    """Два самых новых файла на хронику, считая гейм и логин вместе."""
    since = time.time() - MAX_AGE
    items = []
    for part in ("game", "login"):
        try:
            for path in (server / part).glob("hs_err_pid*.log"):
                if _NAME.fullmatch(path.name) and (stamp := _stamp(path)) >= since:
                    items.append((stamp, path))
        except OSError:
            continue
    return [p for _, p in sorted(items, reverse=True)[:2]]


def _safe(line: str) -> str:
    for key in ("USERNAME", "COMPUTERNAME"):
        if name := os.environ.get(key):
            line = re.sub(rf"(?i)(?<!\w){re.escape(name)}(?!\w)", "<user>" if key == "USERNAME" else "<pc>", line)
    return line


def header(path: Path) -> tuple[str, str]:
    """Читаем ограниченное начало. Возвращаем безопасную выписку и первую строку с причиной."""
    expected = _NAME.fullmatch(path.name)
    if not expected or not _stamp(path):
        return "", ""
    try:
        with path.open("rb") as f:
            data = f.read(LIMIT)
    except OSError:
        return "", ""
    if len(data) == LIMIT and not data.endswith(b"\n"):
        data = data.rpartition(b"\n")[0]
    lines, reason = [], ""
    for raw in data.decode("utf-8-sig", "replace").splitlines():
        line = raw.lstrip("# \t").strip()
        if _END.match(line):
            break
        if not line or len(line) > 1024 or line.startswith(("-", "Command Line:")):
            continue
        match = _PROBLEM.match(line)
        if not (match or line.startswith(_FATAL) or _TECH.match(line)):
            continue
        if match and (found := _SESSION.search(line)) and found[1] != expected[1]:
            return "", ""  # Взято чужое содержимое, имя не соответствует PID процесса.
        if _UNSAFE.search(line):
            if not match:
                continue
            line = match[0]
        line = _safe(line)
        if match and not reason:
            reason = line[:200]
        lines.append(("# " if raw.lstrip().startswith("#") else "") + line)
    text = "\n".join(lines).encode("utf-8")[:LIMIT].decode("utf-8", "ignore")
    return text, reason


def reason(game: Path, pid: int, started: float) -> str:
    """Файл от прежнего процесса с тем же PID или от логин-сервера ничего не доказывает."""
    path = game / f"hs_err_pid{pid}.log"
    if _stamp(path) < started:
        return ""
    return header(path)[1]
