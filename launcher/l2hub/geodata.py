# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Геодата хроник (docs/RELEASE.md, «Ненаш контент»): скачать архив проекта L2J Geodata на закреплённом коммите или
построить из карт клиента пользователя утилитой l2mapconv (MIT, runtimes.json). Источники — geodata.json. Без геодаты
сервер работает, но мобы ходят сквозь стены. В релиз геодату не кладём: её берут у источника или строят у себя.

Сборка из клиента — то же, что tools/geodata_build.py (агентам — из консоли): регионы Maps/XX_YY.unr в границах мира
Mobius, задания --geodata-job по процессам в data/geodata_build/<id>/, готовые .l2j — в папку геодаты сервера.
Прерванный запуск продолжается с места: готовые регионы не строятся заново.

Наборы (2026-12-15, docs/RELEASE.md, «Наборы геодаты»): у хроники может быть несколько наборов геодаты — умолчание из
geodata.json и альтернативы (например, архив L2J Geodata и сборка из клиента). Активный набор всегда лежит в папке
геодаты сервера (её читает Mobius, GeoDataPath не меняется), остальные — рядом, в geodata_sets/<имя>. Имя набора —
в метке MARKER в его папке; папка без метки (установки до наборов) — набор по умолчанию. Здесь — только то, что нужно
карточке «Геодата» (активный набор); список, переключение и сборка в сторонку — geosets.py, команда cli geodata."""

import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import time
import urllib.parse
import urllib.request
import uuid
import zipfile
from contextlib import contextmanager
from pathlib import Path

import psutil

from . import catalog, paths, runtimes, servers

X_RANGE, Y_RANGE = range(11, 29), range(10, 27)
SETTINGS = {
    "actor_height": 48, "actor_radius": 16, "max_walkable_angle": 45.5,
    "min_walkable_climb": 2, "max_walkable_climb": 16, "cell_size": 16, "cell_height": 1,
}
EXE = paths.RUNTIME / "l2mapconv" / "l2mapconv.exe"
MINUTES_PER_REGION = 2      # на один процесс, замер на Classic 2026-10-21
GB_PER_JOB = 2              # памяти на процесс l2mapconv
# l2mapconv собран без поддержки длинных путей: весь путь — до 259 знаков, даже если в Windows они включены. Кроме своих файлов он
# создаёт в папке задания временные: .json-<три числа>.tmp — до 42 знаков, .l2mapconv-export-<счётчик>-<номер>\XX_YY.l2j — до 48.
# Проба 2026-12-22: папка задания в 216 знаков ещё годится, в 217 — уже через раз.
JOB_PATH_MAX = 259 - 1 - 48
L2J = re.compile(r"(?:^|/)geodata/(\d+_\d+\.l2j)$")
MARKER = "L2Hub_geodata_set.json"  # метка набора в его папке: имя, откуда, когда; Mobius читает только XX_YY.l2j
SETS_DIR = "geodata_sets"          # неактивные наборы — рядом с папкой геодаты сервера (тот же диск: смена — переименование)


class IncompleteBuild(RuntimeError):
    pass


class Cancelled(RuntimeError):
    pass


def table() -> dict:
    return json.loads((paths.PACKAGE / "geodata.json").read_text(encoding="utf-8"))


def chronicle_sets(cid: str) -> tuple[str | None, list[str]]:
    """Наборы хроники из geodata.json: (по умолчанию, [альтернативы]). Прежний вид записи — строка: только умолчание.
    Новый — {"default": "<источник>", "alternatives": ["client", …]}. Имя набора — id источника или "client"."""
    e = table()["chronicles"].get(cid)
    if isinstance(e, dict):
        return e.get("default"), [a for a in e.get("alternatives") or [] if a != e.get("default")]
    return e, []


def set_source(name: str | None) -> dict | None:
    """Источник набора по имени: {"kind": "download" | "client" | "copy" | "recipe", "id", "title", …}; None — не описан."""
    if not name:
        return None
    if name == "client":
        return {"kind": "client", "id": "client", "title": "из карт твоего клиента (l2mapconv)"}
    src = table()["sources"].get(name)
    return {"kind": "download", "id": name, **src} if src else None


def sets_root(p: dict) -> Path:
    return servers.geodata_dir(p).parent / SETS_DIR


def read_marker(folder: Path) -> dict | None:
    try:
        mark = json.loads((folder / MARKER).read_text(encoding="utf-8"))
        return mark if isinstance(mark, dict) else None
    except (OSError, ValueError):
        return None


def active_set(p: dict) -> str | None:
    """Имя активного набора: из метки в папке геодаты сервера; папка без метки — набор по умолчанию (так выглядят все
    установки до наборов). Папки нет (прерванная смена набора) — None."""
    d = servers.geodata_dir(p)
    if not d.is_dir():
        return None
    return (read_marker(d) or {}).get("set") or chronicle_sets(catalog.base_id(p))[0]


def set_dir(p: dict, name: str) -> Path:
    """Папка набора: активный — папка геодаты сервера, остальные — geodata_sets/<имя>."""
    return servers.geodata_dir(p) if name == active_set(p) else sets_root(p) / name


def source(p: dict) -> dict | None:
    """Откуда активный набор этой хроники: {"kind": "download", …источник}, {"kind": "client"} или {"kind": "copy", …};
    None — не знаем. Без смены наборов это умолчание из geodata.json, как раньше."""
    name = active_set(p) or chronicle_sets(catalog.base_id(p))[0]
    default, alternatives = chronicle_sets(catalog.base_id(p))
    return set_source(name) if name in (default, *alternatives) else None


def regions(client: Path) -> list[str]:
    """Регионы клиента в границах мира Mobius: Maps/XX_YY.unr."""
    out = []
    for f in sorted((client / "Maps").glob("*.unr")) if (client / "Maps").is_dir() else ():
        m = re.fullmatch(r"(\d+)_(\d+)", f.stem)
        if m and int(m[1]) in X_RANGE and int(m[2]) in Y_RANGE:
            out.append(f.stem)
    return out


def jobs() -> int:
    """Процессов l2mapconv по свободной памяти (около 2 ГБ на процесс) и ядрам: от 1 до 6."""
    free = psutil.virtual_memory().available / 2**30
    return max(1, min(6, int((free - 2) // GB_PER_JOB), (os.cpu_count() or 2) - 1))


def status(p: dict) -> dict:
    from . import geowork
    warning = geowork.recover(p)
    d = servers.geodata_dir(p)
    out = {"files": len(list(d.glob("*.l2j"))) if d.is_dir() else 0, "source": None, "set": active_set(p)}
    if warning:
        out["warning"] = warning
    src = source(p)
    if not src:
        return out
    # Копия набора другой хроники (Epilogue — геодата H5) для карточки — как скачивание: «Скачать» берёт её у той хроники.
    out["source"] = {"kind": "download" if src["kind"] == "copy" else src["kind"], "title": src["title"]}
    if src["kind"] == "copy":
        from . import geosets  # noqa: PLC0415 — geosets сам зовёт geodata
        out.update(expected=geosets.expected(p, src["id"]), size=None)
    elif src["kind"] == "download":
        out.update(expected=src["regions"], size=src.get("size"))
    elif src["kind"] == "recipe":
        from . import geofix
        mark = read_marker(d) or {}
        out.update(expected=src["regions"], size=None, outdated=geofix.outdated(src, mark),
                   skipped=mark.get("skipped", []), reasons=mark.get("reasons", {}))
    elif src["kind"] == "client":
        client = Path((p.get("client") or {}).get("path") or "")
        maps = regions(client) if str(client) not in ("", ".") else []
        n = jobs()
        left = len([m for m in maps if not (d / f"{m}.l2j").is_file()])
        out.update(expected=len(maps) or None, client=bool(maps), jobs=n, tool=EXE.is_file(),
                   minutes=-(-left * MINUTES_PER_REGION // n) if left else 0)
    return out


def _digest(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def download(p: dict, note=lambda text, frac=None: None, cancelled=lambda: False, name: str | None = None) -> int:
    """Скачать архив источника (если его ещё нет) и разложить geodata/*.l2j в папку геодаты сервера. Сколько файлов.
    name — набор (geosets.py): его источник и его папка; без него — активный набор."""
    src = set_source(name) if name else source(p)
    if not src or src["kind"] != "download":
        raise RuntimeError("Для этой хроники геодату не скачивают")
    dest = set_dir(p, name) if name else servers.geodata_dir(p)
    dest.mkdir(parents=True, exist_ok=True)
    name = urllib.parse.unquote(src["url"].rsplit("/", 1)[1])
    archive = paths.HOME / "downloads" / "geodata" / f"{src['id']}-{name}"
    if not archive.is_file() or (src.get("sha256") and _digest(archive) != src["sha256"]):
        archive.parent.mkdir(parents=True, exist_ok=True)
        part = archive.with_name(archive.name + ".part")
        size = src.get("size")
        req = urllib.request.Request(src["url"], headers={"User-Agent": "L2Hub"})
        with urllib.request.urlopen(req, timeout=60) as resp, part.open("wb") as f:  # noqa: S310 — адрес из geodata.json
            done = 0
            while chunk := resp.read(1 << 20):
                if cancelled():
                    raise Cancelled("Скачивание остановлено")
                f.write(chunk)
                done += len(chunk)
                note(f"скачано {done / 2**20:.0f}" + (f" из {size / 2**20:.0f} МБ" if size else " МБ"), done / size * 0.9 if size else None)
        if src.get("sha256") and _digest(part) != src["sha256"]:
            part.unlink(missing_ok=True)
            raise RuntimeError("Контрольная сумма архива не сошлась — архив битый или подменён, попробуй ещё раз")
        part.replace(archive)
    with zipfile.ZipFile(archive) as z:
        members = [(n, m[1]) for n in z.namelist() if (m := L2J.search(n))]
        if len(members) < src["regions"]:
            raise RuntimeError(f"В архиве {len(members)} регионов, ждали {src['regions']}")
        for i, (member, fname) in enumerate(members):
            if cancelled():
                raise Cancelled("Распаковка геодаты остановлена.")
            target = dest / fname
            if not target.is_file():
                tmp = target.with_name(fname + ".part")
                with z.open(member) as r, tmp.open("wb") as w:
                    shutil.copyfileobj(r, w, 1 << 20)
                tmp.replace(target)
            note(f"распаковано {i + 1} из {len(members)}", 0.9 + 0.1 * (i + 1) / len(members))
    return len(members)


def build(p: dict, note=lambda text, frac=None: None, cancelled=lambda: False, name: str | None = None,
          maps: list[str] | None = None) -> int:
    """Построить геодату из карт клиента профиля; l2mapconv ставится сам (runtimes.json). Сколько регионов готово.
    name — набор (geosets.py): строится в его папку, задания — в data/geodata_build/<id>-<набор> (у набора по умолчанию —
    прежняя data/geodata_build/<id>); без него — в папку геодаты сервера. maps — только эти регионы (проба)."""
    src = set_source(name) if name else source(p)
    if src and src["kind"] == "recipe":
        raise RuntimeError("Активный набор по рецепту нельзя дополнять картами клиента.")
    client = Path((p.get("client") or {}).get("path") or "")
    if not regions(client):
        raise RuntimeError("Нужен клиент с картами Maps/*.unr — укажи папку клиента")
    if not EXE.is_file():
        runtimes.install("l2mapconv", out=lambda s: note(s), progress=lambda d, t: note(f"l2mapconv: скачано {d / 2**20:.0f} из {t / 2**20:.0f} МБ"))
    work = paths.DATA / "geodata_build" / (p["id"] if name in (None, chronicle_sets(catalog.base_id(p))[0]) else f"{p['id']}-{name}")
    try:
        return build_dir(client, set_dir(p, name) if name else servers.geodata_dir(p), work, note, cancelled, maps)
    except IncompleteBuild as exc:
        raise RuntimeError(f"{exc} — запусти ещё раз, готовые останутся; журналы — {work}") from exc


def _kill(proc: subprocess.Popen) -> None:
    try:
        for c in psutil.Process(proc.pid).children(recursive=True):
            c.kill()
        proc.kill()
    except psutil.Error:
        pass


@contextmanager
def _short_root(work: Path, tail: int):
    """Папка work под именем, при котором l2mapconv уложится в JOB_PATH_MAX; tail — длина имени папки задания. Обычно это сама
    work. Если путь длинный, на время сборки ставим на неё короткую ссылку (junction) во временной папке: файлы ложатся сразу
    в work, поэтому журналы и продолжение прерванной сборки работают как всегда."""
    if os.name != "nt" or len(str(work)) + 1 + tail <= JOB_PATH_MAX:
        yield work
        return
    error = RuntimeError(f"Путь к папке данных слишком длинный, конвертер карт не создаст файлы в {work}. "
                         "Перенеси папку данных L2Hub ближе к корню диска")
    link = Path(tempfile.gettempdir()) / f"l2hub-geo-{uuid.uuid4().hex[:8]}"
    if len(str(link)) + 1 + tail > JOB_PATH_MAX:
        raise error
    import _winapi  # noqa: PLC0415 — только Windows
    try:
        work.mkdir(parents=True, exist_ok=True)
        _winapi.CreateJunction(str(work), str(link))
    except OSError as exc:
        raise error from exc
    try:
        yield link
    finally:
        try:
            os.rmdir(link)  # снимает только ссылку, содержимое work не трогает
        except OSError:
            pass  # лишняя ссылка во временной папке ничему не мешает


def build_dir(client: Path, dest: Path, work: Path, note=lambda text, frac=None: None, cancelled=lambda: False,
              maps: list[str] | None = None, n_jobs: int | None = None) -> int:
    dest.mkdir(parents=True, exist_ok=True)
    # Прерванный прошлый запуск: готовые регионы (l2mapconv пишет файл целиком) — в папку назначения.
    for f in sorted(work.glob("*/**/*.l2j")):
        if not (dest / f.name).exists():
            shutil.move(str(f), dest / f.name)
    todo = [m for m in (maps or regions(client)) if not (dest / f"{m}.l2j").exists()]
    if not todo:
        return len(list(dest.glob("*.l2j")))
    n = min(n_jobs or jobs(), len(todo))
    stamp = time.strftime("%Y-%m-%d_%H-%M-%S")
    with _short_root(work, len(f"{stamp}-{n}")) as root:
        stopped = _run_jobs(client, dest, root, stamp, todo, n, note, cancelled)
    missing = [m for m in todo if not (dest / f"{m}.l2j").exists()]
    done = len(todo) - len(missing)
    if stopped:
        raise Cancelled(f"Геодата остановлена: построено {done} из {len(todo)}, следующий запуск продолжит с этого места")
    if missing:
        raise IncompleteBuild(f"Не построено регионов: {len(missing)} из {len(todo)}")
    return len(list(dest.glob("*.l2j")))


def _run_jobs(client: Path, dest: Path, work: Path, stamp: str, todo: list[str], n: int, note, cancelled) -> bool:
    """Задания l2mapconv в work, готовые регионы — в dest. True — остановили по cancelled."""
    procs = []
    for i in range(n):
        chunk = todo[i::n]
        job = work / f"{stamp}-{i}"
        job.mkdir(parents=True)
        (job / "request.json").write_text(json.dumps({
            "schema_version": 2, "kind": "geodata", "job_id": job.name,
            "client_root": str(client.resolve()).replace("\\", "/"), "maps": chunk,
            "outputs": {"l2j": True, "client_dat": False, "navmesh": False}, "settings": SETTINGS,
        }, indent=1), encoding="utf-8")
        with (job / "run.log").open("w", encoding="utf-8") as log:
            procs.append((job, chunk, subprocess.Popen([str(EXE), "--geodata-job", str(job)], stdout=log, stderr=subprocess.STDOUT, cwd=job,
                                                       creationflags=subprocess.CREATE_NO_WINDOW)))
    stopped = False
    while any(proc.poll() is None for _, _, proc in procs):
        if cancelled():
            stopped = True
            for _, _, proc in procs:
                _kill(proc)
            break
        built = sum(len(list(job.rglob("*.l2j"))) for job, _, _ in procs)
        note(f"построено {built} из {len(todo)}, процессов {n}", built / len(todo))
        time.sleep(3)
    for job, _, proc in procs:
        proc.wait()
        for f in sorted(job.rglob("*.l2j")):
            if not (dest / f.name).exists():
                shutil.move(str(f), dest / f.name)
    return stopped
