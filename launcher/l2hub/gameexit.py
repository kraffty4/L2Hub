# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Последнее незапрошенное завершение гейма. Не зависит от состояния порта и окна."""

import json
import os
import re
import threading
import time
from contextlib import contextmanager
from pathlib import Path

import psutil

from . import jvmerror, paths

_LOCK = threading.RLock()
_CLEAN = re.compile(
    rb"^(?:[^\r\n]*\t(?:[\w.]+\.)?(?:Shutdown|GameServer)\t|Shutdown: )?"
    rb"(?:The server has been successfully shut down\b|GameServer: Shutdown complete\b|"
    rb"GM shutdown countdown is over\. (?:shutting down|restarting) NOW!)", re.I | re.M,
)


def _file(cid: str) -> Path:
    # Формат общего с PowerShell файла PID не меняем.
    return paths.RUN_DIR / "java" / f"{cid}.json"


def _read(cid: str) -> dict:
    try:
        data = json.loads(_file(cid).read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def _write(cid: str, data: dict) -> None:
    path = _file(cid)
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(f".{os.getpid()}.tmp")
        tmp.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        tmp.replace(path)
    except OSError:
        pass  # Отказ записи диагностики не должен мешать управлению процессами.


def _stamp(log: Path) -> tuple[int, int]:
    try:
        st = log.stat()
        return st.st_ino, st.st_size
    except OSError:
        return 0, 0


def _clean(log: Path, start: dict) -> bool:
    """Не принять за штатное завершение строку прежнего старта или остановку пула потоков."""
    try:
        with log.open("rb") as f:
            meta = os.fstat(f.fileno())
            offset = start["offset"] if meta.st_ino == start["ino"] and meta.st_size >= start["offset"] else 0
            f.seek(max(offset, meta.st_size - 65536))
            tail = f.read(65536)
    except OSError:
        return False
    return bool(_CLEAN.search(tail))


def before_launch(log: Path) -> tuple[float, int, int]:
    """Граница старого журнала до запуска. JVM может завершиться раньше первого опроса."""
    return time.time(), *_stamp(log)


def started(cid: str, pid: int, log: Path, *, proc: psutil.Process | None = None,
            before: tuple[float, int, int] | None = None) -> None:
    """Запоминаем PID и время создания, чтобы отличать повторное использование номера."""
    if not isinstance(pid, int) or pid <= 0:
        return
    try:
        born = (proc or psutil.Process(pid)).create_time()
    except psutil.NoSuchProcess:
        if before is None:
            return
        born = before[0]
    except (psutil.Error, ValueError, OverflowError):
        return
    with _LOCK:
        data = _read(cid)
        prev = data.get("run")
        if not isinstance(prev, dict) or (prev.get("pid"), prev.get("born")) != (pid, born):
            _finish(data, log)  # Новый запуск мог опередить опрос предыдущего.
            ino, offset = before[1:] if before else _stamp(log)
            data["run"] = dict(pid=pid, born=born, ino=ino, offset=offset)
            data["alert"] = False
            data.pop("normal", None)
            _write(cid, data)


@contextmanager
def stopping(cid: str, proc: psutil.Process, log: Path, *, wait: bool = False):
    """Метка до Ctrl+C или kill, даже если окно ещё не опросило ранее запущенный гейм."""
    started(cid, proc.pid, log, proc=proc)
    with _LOCK:
        data = _read(cid)
        run = data.get("run")
        marked = isinstance(run, dict) and run.get("pid") == proc.pid
        if marked:
            run["planned"] = True
            _write(cid, data)
    done = False
    try:
        yield
        # graceful_stop ждёт завершения, но может вернуть "killed" и при ошибке kill.
        # У кнопки «Аварийно» ожидания нет, процесс ещё может завершаться.
        done = not wait or not marked or _gone(run)
    finally:
        if marked and not done:
            with _LOCK:
                data = _read(cid)
                if data.get("run") == run:
                    data["run"].pop("planned", None)
                    _write(cid, data)


def _gone(run: dict) -> bool:
    try:
        proc = psutil.Process(run["pid"])
        return not proc.is_running() or proc.create_time() != run["born"]
    except psutil.NoSuchProcess:
        return True
    except (psutil.Error, ValueError, OverflowError):
        return False  # Нет прав на опрос — ещё не доказательство остановки.


def _last(data: dict) -> dict | None:
    last = data.get("last")
    if (isinstance(last, dict) and isinstance(last.get("pid"), int) and isinstance(last.get("at"), str)
            and isinstance(last.get("reason"), str)):
        return {"pid": last["pid"], "at": last["at"][:19], "reason": last["reason"][:200]}
    return None


def _finish(data: dict, log: Path) -> bool:
    run = data.get("run")
    if not (isinstance(run, dict) and isinstance(run.get("born"), (int, float))
            and all(isinstance(run.get(k), int) and run[k] >= 0 for k in ("pid", "ino", "offset"))
            and _gone(run)):
        return False
    data.pop("run")
    if not run.get("planned"):
        pid = run["pid"]
        line = jvmerror.reason(log.parent.parent, pid, run["born"])
        if not line and _clean(log, run):
            data["normal"] = pid
        else:
            data["last"] = dict(at=time.strftime("%Y-%m-%d %H:%M:%S"), pid=pid, reason=line)
            data["alert"] = True
    return True


def check(cid: str, log: Path, *, history: bool = False, notify: bool = False) -> dict | None:
    """Окно видит текущую аварию, диагностика — последнюю, трей — ещё и штатный выход вне L2Hub."""
    with _LOCK:
        data = _read(cid)
        if _finish(data, log):
            _write(cid, data)
        if notify and data.get("normal"):
            return {"pid": data["normal"], "normal": True}
        return _last(data) if history or data.get("alert") else None
