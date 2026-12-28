# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Наборы геодаты хроники: список, сборка набора в сторонку, перенос готового, смена активного и возврат (docs/RELEASE.md,
«Наборы геодаты»). Страница «Геодата» и CLI используют одни и те же папки и блокировку.

Как устроено. Mobius читает геодату из одной папки (GeoEngine.ini, GeoDataPath = ./data/geodata/), туда же смотрят
лаунчер (servers.geodata_dir, проверки) и генераторы данных из геодаты (tools/fake_players.py, town_npcs.py). Эту папку
не трогаем: в ней всегда активный набор. Неактивные наборы лежат рядом, в geodata_sets/<имя> (тот же диск), и смена
набора — два переименования папок: активная уходит в geodata_sets/<своё имя>, выбранная встаёт на её место. Ничего не
копируется и не удаляется, возврат — та же команда с прежним именем. Сервер хроники при этом должен быть остановлен.

Имя набора — id источника из geodata.json (l2jgeo_h5, …) или "client" (из карт клиента пользователя). Метка набора
(geodata.MARKER) — в его папке: имя, вид, откуда, когда собран. Папка геодаты без метки — установка до наборов: это
набор по умолчанию, и пока его не переключали, метку в неё не пишем. Журнал смен — geodata_sets/switch.log.
"""

from contextlib import ExitStack, contextmanager
import json
import logging
import os
import re
import shutil
import stat
import time
from pathlib import Path, PureWindowsPath

from . import catalog, geodata, paths, servers

LOG = "switch.log"


def declared(p: dict) -> list[str]:
    """Наборы хроники из geodata.json: умолчание первым, затем альтернативы."""
    default, alternatives = geodata.chronicle_sets(catalog.base_id(p))
    return [n for n in (default, *alternatives) if n]


def _l2j(folder: Path) -> list[Path]:
    return sorted(folder.glob("*.l2j")) if folder.is_dir() else []


def _client_regions(p: dict) -> list[str]:
    client = Path((p.get("client") or {}).get("path") or "")
    return geodata.regions(client) if client != Path(".") else []


def expected(p: dict, name: str) -> int | None:
    """Сколько регионов ждём у набора: у архива — из geodata.json, из клиента — карт Maps/*.unr в границах мира,
    у копии — сколько их в наборе-источнике другой хроники (или из её описания). Не знаем — None."""
    src = geodata.set_source(name) or {}
    if src.get("kind") in ("download", "recipe"):
        return src.get("regions")
    if src.get("kind") == "client":
        return len(_client_regions(p)) or None
    if src.get("kind") == "copy":
        other = catalog.load_profiles().get(src["chronicle"])
        n = len(_l2j(geodata.set_dir(other, src["set"]))) if other else 0
        return n or src.get("regions")
    return None


def sets(p: dict) -> list[dict]:
    """Все наборы хроники — описанные в geodata.json и найденные на диске: имя, активен ли, вид, название, папка,
    регионов, сколько ждём, размер, когда собран и откуда (из метки; у папки без метки — дата самого нового файла)."""
    from . import geofix, geowork
    warning = geowork.recover(p)
    active = geodata.active_set(p)
    root = geodata.sets_root(p)
    names = declared(p)
    names += sorted(d.name for d in root.iterdir() if d.is_dir() and d.name not in names) if root.is_dir() else []
    if active and active not in names:
        names.append(active)
    default = geodata.chronicle_sets(catalog.base_id(p))[0]
    out = []
    for name in names:
        folder = geodata.set_dir(p, name)
        files = _l2j(folder)
        mark = geodata.read_marker(folder) or {}
        src = geodata.set_source(name) if name in declared(p) else None
        newest = max((f.stat().st_mtime for f in files), default=None)
        out.append({
            "name": name, "active": name == active, "default": name == default, "declared": src is not None,
            "kind": (src or {}).get("kind") or mark.get("kind") or "other",
            "title": (src or {}).get("title") or mark.get("title") or "не описан в geodata.json",
            "dir": str(folder), "exists": folder.is_dir(), "regions": len(files), "expected": expected(p, name) if src else None,
            "size": sum(f.stat().st_size for f in files), "marked": bool(mark),
            "created": mark.get("created") or (time.strftime("%Y-%m-%d %H:%M", time.localtime(newest)) if newest else None),
            "wasActive": bool(mark.get("wasActive")), "skipped": mark.get("skipped", []), "reasons": mark.get("reasons", {}),
            "outdated": bool(files and src and src.get("kind") == "recipe" and geofix.outdated(src, mark)),
            "origin": mark.get("origin") or ("до наборов" if folder.is_dir() and not mark and files else None),
        })
        if warning:
            out[-1]["warning"] = warning
    return out


def game_running(p: dict) -> bool:
    """Гейм этой хроники или другого мира на той же сборке: геодата у них одна."""
    return any(servers.part_process(q, "game") for q in catalog.same_build(p))


def write_marker(folder: Path, name: str, **info) -> dict:
    """Метка набора: имя, вид, название, откуда; created — первая запись, updated — каждая."""
    old = geodata.read_marker(folder) or {}
    src = geodata.set_source(name) or {}
    now = time.strftime("%Y-%m-%d %H:%M")
    mark = {"set": name, "kind": src.get("kind") or old.get("kind") or "other", "title": src.get("title") or old.get("title"),
            "created": old.get("created") or now, "updated": now, "regions": len(_l2j(folder))}
    mark.update({k: v for k, v in old.items() if k not in mark})
    mark.update(info)
    folder.mkdir(parents=True, exist_ok=True)
    (folder / geodata.MARKER).write_text(json.dumps(mark, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return mark


def _mark_after_fetch(p: dict, name: str, origin: str) -> None:
    # Папку активного набора по умолчанию без метки оставляем как есть — так её видят установки до наборов.
    folder = geodata.set_dir(p, name)
    if folder != servers.geodata_dir(p) or geodata.read_marker(folder):
        write_marker(folder, name, origin=origin)


def _link_or_copy(src: Path, dest: Path) -> None:
    """Жёсткая ссылка (тот же диск — места не занимает; файлы геодаты мы не меняем на месте, только пишем заново
    через .part и переименование), иначе копия."""
    tmp = dest.with_name(dest.name + ".part")
    tmp.unlink(missing_ok=True)
    try:
        os.link(src, tmp)
    except OSError:
        shutil.copyfile(src, tmp)
    tmp.replace(dest)


def _fill(src_dir: Path, dest: Path, note, cancelled) -> int:
    """Недостающие XX_YY.l2j из src_dir в dest; что уже есть, не трогаем. Сколько добавлено."""
    files = _l2j(src_dir)
    dest.mkdir(parents=True, exist_ok=True)
    added = 0
    for i, f in enumerate(files):
        if cancelled():
            raise geodata.Cancelled("Остановлено")
        if not (dest / f.name).exists():
            _link_or_copy(f, dest / f.name)
            added += 1
        note(f"{i + 1} из {len(files)}", (i + 1) / len(files))
    return added


def fetch(p: dict, name: str | None = None, note=lambda text, frac=None: None, cancelled=lambda: False,
          maps: list[str] | None = None) -> int:
    """Скачать, построить или скопировать набор в его папку (неактивный — в geodata_sets/<имя>, активный не трогается);
    без name — активный набор (так карточка «Геодата» достаёт копию у Epilogue). Сколько регионов в наборе."""
    name = name or geodata.active_set(p) or geodata.chronicle_sets(catalog.base_id(p))[0]
    if name not in declared(p):
        raise RuntimeError(f"Набора {name} у {p['id']} нет в geodata.json: есть {', '.join(declared(p)) or 'никаких'}")
    src = geodata.set_source(name)
    if src["kind"] == "recipe":
        from . import geofix
        if maps:
            raise RuntimeError("Исправленный комплект собирается целиком по рецепту.")
        return geofix.assemble(p, src, note, cancelled)
    if src["kind"] == "download":
        n = geodata.download(p, note, cancelled, name=name)
        origin = src["url"]
    elif src["kind"] == "client":
        n = geodata.build(p, note, cancelled, name=name, maps=maps)
        origin = "l2mapconv: " + str((p.get("client") or {}).get("path") or "")
    elif src["kind"] == "copy":
        other = catalog.load_profiles().get(src["chronicle"])
        if not other:
            raise RuntimeError(f"Набор {name} берётся у хроники {src['chronicle']}, а она не установлена")
        from_dir = geodata.set_dir(other, src["set"])
        if not _l2j(from_dir):
            raise RuntimeError(f"У {src['chronicle']} нет набора {src['set']} ({from_dir}) — сначала он")
        _fill(from_dir, geodata.set_dir(p, name), note, cancelled)
        n = len(_l2j(geodata.set_dir(p, name)))
        origin = f"копия набора {src['set']} хроники {src['chronicle']}"
    else:
        raise RuntimeError(f"Неизвестный вид набора {src['kind']!r} в geodata.json")
    _mark_after_fetch(p, name, origin)
    return n


def import_dir(p: dict, name: str, folder: Path, note=lambda text, frac=None: None) -> int:
    """Готовые XX_YY.l2j из папки (например, набор, собранный tools/geodata_build.py вне лаунчера) — в набор name:
    жёсткими ссылками или копией, недостающие; что в наборе уже есть, не трогается. Сколько регионов в наборе."""
    if name not in declared(p):
        raise RuntimeError(f"Набора {name} у {p['id']} нет в geodata.json: есть {', '.join(declared(p))}")
    if (geodata.set_source(name) or {}).get("kind") == "recipe":
        raise RuntimeError("Набор по рецепту нельзя заполнять импортом.")
    dest = geodata.set_dir(p, name)
    if dest == servers.geodata_dir(p) and game_running(p):
        raise RuntimeError("Этот набор активен, а сервер хроники запущен — сначала останови его")
    if not _l2j(folder):
        raise RuntimeError(f"В {folder} нет файлов XX_YY.l2j")
    _fill(folder, dest, note, lambda: False)
    n = len(_l2j(dest))
    _mark_after_fetch(p, name, f"перенесён из {folder}")
    return n


def _log(root: Path, text: str) -> None:
    root.mkdir(parents=True, exist_ok=True)
    with (root / LOG).open("a", encoding="utf-8") as f:
        f.write(f"{time.strftime('%Y-%m-%d %H:%M:%S')} {text}\n")


def _check_name(name: str) -> None:
    """Одно имя папки Windows. Местные наборы могут быть не описаны в geodata.json."""
    if (not isinstance(name, str) or not name or name.endswith((" ", ".")) or name.lower() == LOG
            or any(c in '<>:"/\\|?*' or ord(c) < 32 or 0xD800 <= ord(c) <= 0xDFFF for c in name)
            or len(name.encode("utf-16-le")) // 2 > 255 or PureWindowsPath(name).is_reserved()):
        raise RuntimeError(f"Недопустимое имя набора геодаты: {name!r}")


def _check_entry(path: Path, *, folder: bool = False, writable: bool = False) -> bool:
    """Не ходим по ссылкам и соединениям. Жёсткие ссылки допустимы у регионов, но не у меток и журнала."""
    try:
        info = path.lstat()
    except FileNotFoundError:
        return False
    valid_type = stat.S_ISDIR if folder else stat.S_ISREG
    if (not valid_type(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
            or (writable and info.st_nlink > 1)):
        raise RuntimeError(f"Недопустимая папка или файл при смене геодаты: {path}")
    return True


def _switch_marker(folder: Path) -> dict:
    """Только отсутствие метки означает старую установку. Повреждённую не перезаписываем."""
    path = folder / geodata.MARKER
    if not _check_entry(path, writable=True):
        return {}
    mark = geodata.read_marker(folder)
    if not isinstance(mark, dict) or not isinstance(mark.get("wasActive", False), bool):
        raise RuntimeError(f"Повреждена метка набора геодаты: {path}")
    _check_name(mark.get("set"))
    return mark


def switch(p: dict, name: str, force: bool = False) -> dict:
    """Сделать набор name активным. Сервер хроники должен быть остановлен. Неполный набор (не хватает регионов) —
    только с force. Возврат — switch(p, <прежнее имя>). {"changed", "from", "to", "regions"}."""
    from . import geowork
    with geowork.guard(p):
        return _switch(p, name, force)


def _move_folder(src: Path, dest: Path) -> None:
    """На Windows после проверки файлов папку иногда ещё держит индексатор."""
    for delay in (0.1, 0.25, 0.5, None):
        try:
            src.rename(dest)
            return
        except OSError as exc:
            if delay is None or getattr(exc, "winerror", None) not in (5, 32, 33):
                raise
            time.sleep(delay)


def _switch(p: dict, name: str, force: bool, *, from_page=False) -> dict:
    if game_running(p):
        raise RuntimeError("Сначала останови сервер этой хроники: геодату гейм читает при старте, папку держит запущенный сервер")
    gd = servers.geodata_dir(p)
    root = geodata.sets_root(p)
    _check_name(name)
    _check_entry(root, folder=True)
    has_active = _check_entry(gd, folder=True)
    active = None
    if has_active:
        old = _switch_marker(gd)
        active = old.get("set") or geodata.chronicle_sets(catalog.base_id(p))[0]
        if not active:
            raise RuntimeError(f"У {p['id']} нет описания в geodata.json — не знаю, как назвать нынешний набор, ничего не тронуто")
        _check_name(active)
        if name == active:
            return {"changed": False, "from": active, "to": name, "regions": len(_l2j(gd))}
    target = root / name
    _check_entry(root / LOG, writable=True)
    if _check_entry(target, folder=True):
        # В Windows запрос CLIENT и короткий псевдоним 8.3 могут вести в ту же папку, что и client.
        name = target.resolve(strict=True).name
        _check_name(name)
    mark = _switch_marker(target)
    if mark and mark["set"] != name:
        raise RuntimeError(f"Метка набора {mark['set']} не совпадает с именем папки {target}")
    files = _l2j(target)
    for file in files:
        _check_entry(file)
    if not files:
        raise RuntimeError(f"Набора {name} нет на диске ({target}) — сначала geodata {p['id']} get {name}")
    src = geodata.set_source(name) or {}
    if src.get("kind") == "recipe":
        from . import geofix
        geofix.verify_recipe(target, src, mark)
        if game_running(p):
            raise RuntimeError("Во время проверки запустился игровой сервер. Геодата не изменена.")
    if mark.get("kind") == "custom" or (from_page and name.startswith("custom_")):
        from . import geofix
        if mark.get("kind") != "custom" or not mark.get("sha256"):
            raise RuntimeError("У своего набора нет метки проверки.")
        report = geofix.inspect_set(target)
        if not report["ok"] or report["sha256"] != mark["sha256"] or name != "custom_" + report["sha256"][:16]:
            raise RuntimeError("Файлы своего набора изменились. Проверь исходную папку и добавь её заново.")
    if from_page:
        require_stopped(p)
    # Неполный набор — только с force; набор, который уже был активным (возврат к прежнему), — всегда.
    if not force and not mark.get("wasActive"):
        if name.lower() == "client":
            missing = set(_client_regions(p)).difference(f.stem for f in files)
            if missing:
                raise RuntimeError(f"В наборе {name} нет регионов клиента: {', '.join(sorted(missing))} — достройте его или переключайте с --force")
        elif name in declared(p):
            need = expected(p, name)
            if need and len(files) < need:
                raise RuntimeError(f"В наборе {name} регионов {len(files)} из {need} — достройте его или переключайте с --force")
    if has_active:
        park = root / active
        if _check_entry(park, folder=True):
            raise RuntimeError(f"Папка {park} уже есть, а активный набор тоже {active} — разберите вручную, ничего не тронуто")
        # Имя уходит вместе с папкой; у папки до наборов метки ещё нет.
        current = _l2j(gd)
        for file in current:
            _check_entry(file)
        newest = max((f.stat().st_mtime for f in current), default=time.time())
        write_marker(gd, active, wasActive=True, parkedAt=time.time_ns(), **({} if old else {"origin": "до наборов", "created": time.strftime("%Y-%m-%d %H:%M", time.localtime(newest))}))
        root.mkdir(parents=True, exist_ok=True)
        _move_folder(gd, park)
    else:
        park = None
    try:
        _move_folder(target, gd)
    except OSError:
        if park:
            try:
                _move_folder(park, gd)
            except OSError as exc:
                raise RuntimeError("Смена прервалась. Верни прежний набор на странице геодаты.") from exc
        raise
    write_marker(gd, name, wasActive=True)
    _log(root, f"{p['id']}: {active or '(нет)'} -> {name}, регионов {len(files)}")
    return {"changed": True, "from": active, "to": name, "regions": len(files)}


def recovery_name(p: dict) -> str | None:
    """После обрыва между переименованиями нужна последняя отложенная папка."""
    if servers.geodata_dir(p).is_dir():
        return None
    root = geodata.sets_root(p)
    if not _check_entry(root, folder=True):
        return None
    candidates = []
    for folder in root.iterdir():
        if not folder.is_dir():
            continue
        try:
            _check_entry(folder, folder=True)
            mark = _switch_marker(folder)
            stamp = mark.get("parkedAt")
            if mark.get("set") == folder.name and mark.get("wasActive") and isinstance(stamp, int):
                candidates.append((stamp, folder.name))
        except (OSError, RuntimeError):
            continue
    return max(candidates)[1] if candidates else None


class RecoveryRequired(RuntimeError):
    """Обнаружен прежний набор, который не удалось вернуть после смены."""


def _start_warning(p: dict, errors: list[str]) -> None:
    message = " ".join((f"{p['id']}: запуск без замка геодаты — " + " / ".join(errors)).splitlines())
    logging.getLogger(__name__).warning("%s", message)
    try:
        log = paths.DATA / "logs" / "server-start.log"
        log.parent.mkdir(parents=True, exist_ok=True)
        with log.open("a", encoding="utf-8", errors="replace") as stream:
            stream.write(time.strftime("%Y-%m-%d %H:%M:%S ") + message + "\n")
    except OSError:
        pass


@contextmanager
def start_guard(p: dict):
    """Держим замок до открытия порта. Ошибка доступа к замку сама по себе не означает занятость."""
    from . import geowork
    errors = []
    with ExitStack() as stack:
        try:
            folder = geodata.sets_root(p).parent
            if folder.is_dir():
                stack.enter_context(geowork.exclusive(folder, starting=True))
        except geowork.Busy as exc:
            raise RuntimeError("Сейчас идёт сборка или смена геодаты. Дождись завершения и запусти сервер снова.") from exc
        except (OSError, RuntimeError) as exc:
            errors.append(str(exc))
        # Даже без замка проверяем, не осталась ли папка в geodata_sets после прерванной смены.
        try:
            require_ready(p)
        except RecoveryRequired:
            raise
        except (OSError, RuntimeError) as exc:
            errors.append(str(exc))
        if errors:
            stack.close()
            _start_warning(p, errors)
        # Ошибки самого сервера не перехватываем и повторно его не запускаем.
        yield


def require_ready(p: dict) -> None:
    if recovery_name(p):
        raise RecoveryRequired("Смена прервалась. Верни прежний набор на странице геодаты.")


def require_stopped(p: dict) -> None:
    if game_running(p) or servers.part_process(p, "login"):
        raise RuntimeError("Сначала останови сервер этой хроники. Геодата загружается при запуске.")


def _reference(p: dict) -> list[str]:
    """Сверяем имена, а не только количество. У Classic и Essence эталон может дать сам клиент."""
    default = declared(p)[0]
    if default == "client" and (maps := _client_regions(p)):
        return maps
    folder = geodata.set_dir(p, default)
    _check_entry(geodata.sets_root(p), folder=True)
    _check_entry(folder, folder=True)
    names = [f.stem for f in _l2j(folder)]
    count = expected(p, default)
    return names if count and len(names) == count else []


def _check_folder(folder: Path) -> Path:
    """У источника разрешаем перенос родителя на другой диск. Читаем по раскрытому пути."""
    if not folder.is_absolute():
        raise RuntimeError("Укажи полный путь к папке с файлами .l2j.")
    try:
        if not _check_entry(folder, folder=True):
            raise FileNotFoundError
        real = folder.resolve(strict=True)
        for parent in (*real.parents, real):
            _check_entry(parent, folder=True)
    except FileNotFoundError as exc:
        raise RuntimeError("Папка геодаты не найдена.") from exc
    except RuntimeError as exc:
        raise RuntimeError("Недопустимая ссылка на папку. Выбери саму папку геодаты, а не ссылку на неё.") from exc
    for item in real.iterdir():
        info = item.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise RuntimeError(f"В папке есть ссылка {item.name}. Замени её обычным файлом или убери из папки.")
    return real


def _reference_error() -> str:
    return "Для проверки нужен полный штатный набор. Если он строится из клиента, укажи папку клиента."


def check_folder(p: dict, folder: Path, note, cancelled) -> dict:
    from . import geofix
    folder = _check_folder(folder)
    names = _reference(p)
    result = geofix.inspect_set(folder, names or None, cancelled, note)
    if not names:
        result["errors"].append(_reference_error())
    result["ok"] = result["ok"] and bool(names) and not result["extra"]
    return result


def add_folder(p: dict, folder: Path, report: dict, note, cancelled) -> str:
    """В окно попадает собственная копия. Только после сверки с показанным отчётом публикуем её рядом."""
    from . import geofix, geowork
    from .geocells import MAX_SIZE
    if not report.get("ok") or not report.get("sha256"):
        raise RuntimeError("Сначала проверь папку геодаты.")
    name = "custom_" + report["sha256"][:16]
    root = geodata.sets_root(p)
    dest = root / name
    with geowork.guard(p):
        require_stopped(p)
        require_ready(p)
        origin = str(folder)
        folder = _check_folder(folder)
        _check_entry(root, folder=True)
        if geodata.active_set(p) == name or _check_entry(dest, folder=True):
            raise RuntimeError("Этот набор уже добавлен.")
        if shutil.disk_usage(root.parent).free < report["size"]:
            raise RuntimeError("Не хватает места для копии геодаты на диске сервера.")
        files = geofix._files(folder)
        if set(files) != set(_reference(p)):
            raise RuntimeError("Состав папки изменился. Проверь её ещё раз.")
        with geowork.staging(p, note) as work:
            # client — штатная временная папка регионов, её умеет убирать geowork.
            stage = work / "client"
            stage.mkdir()
            hashes = {}
            for i, (key, source) in enumerate(files.items(), 1):
                if cancelled():
                    raise geodata.Cancelled("Добавление остановлено. Набор не опубликован.")
                _check_entry(folder, folder=True)
                if not _check_entry(source) or source.stat().st_size > MAX_SIZE:
                    raise RuntimeError("Состав папки изменился. Проверь её ещё раз.")
                target = stage / source.name
                shutil.copyfile(source, target)
                hashes[key] = geofix._sha(target)
                note(f"Скопировано регионов {i} из {len(files)}", i / len(files))
            if geofix._manifest(hashes) != report["sha256"]:
                raise RuntimeError("Файлы изменились после проверки. Проверь папку ещё раз.")
            write_marker(stage, name, kind="custom", title=folder.name, origin=origin, sha256=report["sha256"])
            require_stopped(p)
            if cancelled():
                raise geodata.Cancelled("Добавление остановлено. Набор не опубликован.")
            _check_entry(root, folder=True)
            root.mkdir(exist_ok=True)
            if _check_entry(dest, folder=True) or geodata.active_set(p) == name:
                raise RuntimeError("Этот набор уже добавлен.")
            _move_folder(stage, dest)
    return name


def remove_custom(p: dict, name: str, title: str, size: int, cancelled, get_owner) -> None:
    """Только проверенная копия, никогда не исходная папка из origin."""
    from . import backups, geofix, geowork
    with geowork.guard(p):
        require_stopped(p)
        require_ready(p)
        if (not isinstance(name, str) or not re.fullmatch(r"custom_[0-9a-f]{16}", name)
                or name in declared(p) or name == geodata.active_set(p)):
            raise RuntimeError("Удалить можно только неактивную копию своей папки.")
        root = geodata.sets_root(p)
        dest = root / name
        _check_entry(root, folder=True)
        _check_entry(dest, folder=True)
        mark = _switch_marker(dest)
        if (mark.get("kind") != "custom" or mark.get("set") != name or mark.get("title") != title
                or name != "custom_" + str(mark.get("sha256"))[:16]):
            raise RuntimeError("Набор изменился. Обнови список геодаты.")
        files = geofix._files(dest)
        if set(dest.iterdir()) != {*files.values(), dest / geodata.MARKER} or sum(f.stat().st_size for f in files.values()) != size:
            raise RuntimeError("Набор изменился. Обнови список геодаты.")
        for file in files.values():
            _check_entry(file, writable=True)
        report = geofix.inspect_set(dest, cancelled=cancelled)
        if not report["ok"] or report["sha256"] != mark["sha256"]:
            raise RuntimeError("Набор изменился. Обнови список геодаты.")
        require_stopped(p)
        if cancelled():
            raise geodata.Cancelled("Остановлено")
        _check_entry(root, folder=True)
        _check_entry(dest, folder=True)
        owner = get_owner()
        if not owner:
            raise RuntimeError("Открой окно L2Hub и повтори удаление. Для вопроса Корзины нужно видимое окно.")
        backups.to_recycle_bin(dest, owner=owner)


def page_fetch(p: dict, name: str, note, cancelled) -> int:
    """Для окна несовместимые операции делят замок. У рецепта он уже взят в assemble."""
    from . import geowork
    require_stopped(p)
    if not name or name not in declared(p):
        raise RuntimeError("У этой хроники нет такого источника геодаты.")
    src = geodata.set_source(name)
    if src["kind"] == "recipe":
        from . import geofix
        return geofix.assemble(p, src, note, cancelled, progress=note)
    with geowork.guard(p):
        require_stopped(p)
        require_ready(p)
        _check_entry(geodata.sets_root(p), folder=True)
        active = geodata.active_set(p)
        if active is None and name == declared(p)[0]:
            if _check_entry(geodata.sets_root(p) / name, folder=True):
                raise RuntimeError("Штатный набор уже на диске. Сделай его активным.")
            servers.geodata_dir(p).mkdir(exist_ok=True)
        dest = geodata.set_dir(p, name)
        if _check_entry(dest, folder=True):
            mark = _switch_marker(dest)
            if mark and mark["set"] != name:
                raise RuntimeError("Метка набора не соответствует выбранной папке.")
            for entry in dest.iterdir():
                if entry.name.endswith((".l2j", ".part")):
                    _check_entry(entry, writable=entry.name.endswith(".part"))
        return fetch(p, name, note, cancelled)


def page_switch(p: dict, name: str, previous: str | None) -> dict:
    """Подтверждение в окне относится к конкретной паре наборов."""
    from . import geowork
    with geowork.guard(p):
        require_stopped(p)
        if (restore := recovery_name(p)) and restore != name:
            require_ready(p)
        if geodata.active_set(p) != previous:
            raise RuntimeError("Активный набор изменился. Открой страницу заново.")
        _check_name(name)
        if name not in declared(p):
            root = geodata.sets_root(p)
            _check_entry(root, folder=True)
            _check_entry(root / name, folder=True)
            mark = _switch_marker(root / name)
            if mark.get("kind") != "custom" and not mark.get("wasActive"):
                raise RuntimeError("Набор не найден. Обнови список геодаты.")
        return _switch(p, name, False, from_page=True)
