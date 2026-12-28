# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Временные каталоги рецептов. Сборка, восстановление и смена набора не пересекаются."""
from contextlib import contextmanager
import os
from pathlib import Path
import re
import shutil
import uuid

from . import geodata, geosets


def _cache(p: dict) -> Path:
    return geodata.sets_root(p).parent / "geodata_build"


class CleanupError(RuntimeError):
    pass


class Busy(RuntimeError):
    pass


@contextmanager
def _directory_lock(folder: Path):
    """Замок на уже существующую папку данных. Не создаёт ни папок, ни файлов при старте."""
    geosets._check_entry(folder, folder=True)
    if os.name == "nt":
        import ctypes
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.CreateMutexW.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_wchar_p]
        kernel.CreateMutexW.restype = ctypes.c_void_p
        kernel.CloseHandle.argtypes = [ctypes.c_void_p]
        info = folder.stat()
        # Имя по тому и номеру каталога одинаково для разных путей через junction.
        name = f"Global\\L2Hub.Geodata.{info.st_dev}.{info.st_ino}"
        ctypes.set_last_error(0)
        handle = kernel.CreateMutexW(None, False, name)
        if not handle:
            raise ctypes.WinError(ctypes.get_last_error())
        try:
            if ctypes.get_last_error() == 183:  # ERROR_ALREADY_EXISTS
                raise Busy("Сборка или смена геодаты уже выполняется.")
            yield
        finally:
            kernel.CloseHandle(handle)
    else:
        import fcntl
        fd = os.open(folder, os.O_RDONLY)
        try:
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError as exc:
                raise Busy("Сборка или смена геодаты уже выполняется.") from exc
            yield
        finally:
            os.close(fd)


@contextmanager
def exclusive(folder: Path, *, starting=False):
    """Старые CLI держат файловый замок. При старте учитываем существующий, но не создаём новый."""
    with _directory_lock(folder):
        path = folder / ".l2hub-geodata.lock"
        if not geosets._check_entry(path, writable=True) and starting:
            yield
            return
        with path.open("r+b" if starting else "a+b") as stream:
            stream.seek(0)
            try:
                if os.name == "nt":
                    import msvcrt
                    msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
                else:
                    import fcntl
                    fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError as exc:
                raise Busy("Сборка или смена геодаты уже выполняется.") from exc
            yield


@contextmanager
def guard(p: dict):
    """Уборка нужна перед работой с наборами. Старт сервера берёт только замок."""
    folder = _cache(p).parent
    folder.mkdir(parents=True, exist_ok=True)
    with exclusive(folder):
        try:
            _recover(p)
        except CleanupError:
            raise
        except (OSError, RuntimeError) as exc:
            raise CleanupError(_warning(_cache(p), exc)) from exc
        yield


def _warning(folder: Path, error: Exception) -> str:
    return f"Не удалось убрать временные файлы геодаты в {folder}. Причина — {error}"


def _pending(cache: Path, recipes: set[str]) -> bool:
    """Без блокировки только отсеиваем чужое. Перед уборкой всё проверяем заново под замком."""
    if not recipes or not geosets._check_entry(cache, folder=True):
        return False
    for work in cache.iterdir():
        if not re.fullmatch("[0-9a-f]{32}", work.name) or not geosets._check_entry(work, folder=True):
            continue
        entries = {d.name for d in work.iterdir()}
        if "previous" in entries or entries <= recipes | {"jobs", "client"}:
            return True
    return False


def recover(p: dict) -> str | None:
    """При открытии списка после сбоя восстанавливаем прежнюю папку до подсчёта регионов."""
    cache = _cache(p)
    try:
        if _pending(cache, _recipes(p)):
            with guard(p):
                pass
    except (Busy, FileNotFoundError):
        # Действующая сборка сама освободит место. Папка могла исчезнуть при просмотре.
        return None
    except (OSError, RuntimeError) as exc:
        return str(exc) if isinstance(exc, CleanupError) else _warning(cache, exc)
    return None


def _plain_tree(folder: Path, *, jobs=False) -> bool:
    """Не переходим через ссылки. Сохраняем неожиданные файлы внутри прежнего набора."""
    for entry in folder.iterdir():
        if entry.is_dir():
            if not jobs or not geosets._check_entry(entry, folder=True) or not _plain_tree(entry, jobs=True):
                return False
        elif not geosets._check_entry(entry):
            return False
        elif not jobs and entry.name != geodata.MARKER and not re.fullmatch(r"\d\d_\d\d\.l2j(?:\.part)?", entry.name):
            return False
    return True


def _finish(p: dict, work: Path, recipes: set[str]) -> None:
    # Только служебные папки в geodata_build. У старых сборок не было отдельной метки задания.
    cache = _cache(p)
    if work.parent != cache or not re.fullmatch("[0-9a-f]{32}", work.name):
        return
    if not geosets._check_entry(cache, folder=True) or not geosets._check_entry(work, folder=True):
        return
    if work.resolve(strict=True).parent != cache.resolve(strict=True):
        return
    previous = work / "previous"
    if geosets._check_entry(previous, folder=True):
        old = geosets._switch_marker(previous)
        name = old.get("set")
        if name not in recipes or old.get("kind") != "recipe":
            raise RuntimeError(f"Не удалось определить прежний набор геодаты в {previous}.")
        root = geodata.sets_root(p)
        geosets._check_entry(root, folder=True)
        dest = geodata.set_dir(p, name)
        if not geosets._check_entry(dest, folder=True):
            root.mkdir(exist_ok=True)
            previous.rename(dest)
        else:
            # При повреждённой или посторонней папке не уничтожаем последнюю рабочую копию.
            new = geosets._switch_marker(dest)
            if new.get("kind") != "recipe" or new.get("set") != name or not new.get("sha256"):
                raise RuntimeError(f"Не удалось проверить новый набор геодаты в {dest}.")
    for entry in work.iterdir():
        if entry.name not in recipes | {"jobs", "client", "previous"}:
            return
        if not geosets._check_entry(entry, folder=True) or not _plain_tree(entry, jobs=entry.name == "jobs"):
            return
    # Только временные результаты конвертера и резерв прежней публикации после успеха.
    shutil.rmtree(work)


def _recipes(p: dict) -> set[str]:
    return {s for s in geosets.declared(p) if (geodata.set_source(s) or {}).get("kind") == "recipe"}


def _recover(p: dict) -> None:
    cache = _cache(p)
    if not geosets._check_entry(cache, folder=True):
        return
    recipes = _recipes(p)
    if recipes:
        candidates = (d for d in cache.iterdir() if re.fullmatch("[0-9a-f]{32}", d.name))
        for work in sorted(candidates, key=lambda d: d.stat(follow_symlinks=False).st_mtime_ns, reverse=True):
            try:
                _finish(p, work, recipes)
            except (OSError, RuntimeError) as exc:
                raise CleanupError(_warning(work, exc)) from exc


def save_logs(work: Path) -> Path:
    """Сохраняем задания вместе с run.log вне временной папки, даже если game/log недоступен."""
    jobs = work / "jobs"
    log = work.parents[2] / "log"
    try:
        geosets._check_entry(log, folder=True)
        log.mkdir(exist_ok=True)
        return jobs.rename(log / f"geodata-{work.name}")
    except (OSError, RuntimeError):
        # Имя с префиксом не попадает в список незавершённых сборок.
        try:
            return jobs.rename(work.parent / f"failed-{work.name}")
        except OSError:
            # Если каталог занят, оставляем его на месте. _finish пропускает папки с посторонними файлами.
            (work / "keep-logs.txt").touch(exist_ok=False)
            return jobs


@contextmanager
def staging(p: dict, note=None):
    """Вызов под guard. При ошибке между переименованиями _finish вернёт previous."""
    cache = _cache(p)
    work = cache / uuid.uuid4().hex
    work.mkdir(parents=True)
    failure = None
    try:
        yield work
    except BaseException as exc:
        failure = exc
        raise
    finally:
        try:
            _finish(p, work, _recipes(p))
        except (OSError, RuntimeError) as exc:
            warning = _warning(work, exc)
            if failure is not None:
                failure.add_note(warning)
            if note:
                note(warning)
            elif failure is None:
                raise CleanupError(warning) from exc
