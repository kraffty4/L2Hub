# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сборка отдельного комплекта Mobius по рецепту из geodata.json без сетевых запросов."""
from pathlib import Path
import hashlib
import re

from . import geodata, geosets, geowork
from .geocells import Change, Region


def _manifest(files: dict[str, str]) -> str:
    table = "".join(f"{key}.l2j {value}\n" for key, value in sorted(files.items()))
    return hashlib.sha256(table.encode("ascii")).hexdigest()


def _files(folder: Path) -> dict[str, Path]:
    if not geosets._check_entry(folder, folder=True):
        raise RuntimeError(f"Нет папки исходного комплекта {folder}")
    found = {}
    for f in folder.glob("*.l2j"):
        if not re.fullmatch(r"[0-9]{2}_[0-9]{2}\.l2j", f.name) or not geosets._check_entry(f):
            raise RuntimeError(f"Недопустимое имя региона геодаты {f.name}")
        found[f.stem] = f
    return found


def _sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inspect_set(folder: Path, expected: list[str] | None = None, cancelled=lambda: False, note=None) -> dict:
    """Проверка сторонней папки без установки. expected — имена регионов без .l2j."""
    hashes = {}
    errors = []
    size = 0
    names = set()
    try:
        if not geosets._check_entry(folder, folder=True):
            raise FileNotFoundError("Папка геодаты не найдена.")
        entries = sorted(folder.iterdir())
    except RuntimeError:
        errors.append("Для проверки нужна обычная папка без ссылок и точек соединения.")
        entries = []
    except OSError as exc:
        errors.append(f"Не удалось прочитать папку геодаты — {exc}")
        entries = []
    for index, path in enumerate(entries, 1):
        if cancelled():
            raise geodata.Cancelled()
        if note:
            note(f"Проверка файлов {index} из {len(entries)}", (index - 1) / len(entries))
        if path.suffix.lower() != ".l2j":
            continue
        if not re.fullmatch(r"[0-9]{2}_[0-9]{2}\.l2j", path.name):
            errors.append(f"Неверное имя региона {path.name}")
            continue
        if int(path.stem[:2]) not in geodata.X_RANGE or int(path.stem[3:]) not in geodata.Y_RANGE:
            errors.append(f"Регион за пределами мира Mobius — {path.name}")
            continue
        names.add(path.stem)
        try:
            if not geosets._check_entry(path):
                raise RuntimeError("Файл исчез во время проверки.")
            region = Region.read(path)
            size += len(region.data)
            hashes[path.stem] = hashlib.sha256(region.data).hexdigest()
            del region
        except (ValueError, RuntimeError, OSError) as exc:
            errors.append(f"{path.name} — {exc}")
    missing = sorted(set(expected or ()) - names)
    extra = sorted(names - set(expected)) if expected is not None else []
    if not names and not errors:
        errors.append("Нет регионов с именем XX_YY.l2j.")
    return {"ok": bool(hashes) and not errors and not missing, "regions": len(names), "valid": len(hashes),
            "size": size, "expected": len(expected) if expected is not None else None,
            "missing": missing, "extra": extra, "errors": errors,
            "sha256": _manifest(hashes) if hashes and not errors else None}


def outdated(src: dict, mark: dict) -> bool:
    """У частичной сборки фактическая сумма отличается от целевой даже при актуальном рецепте."""
    wanted = src["recipe"]["result_sha256"]
    if mark.get("skipped"):
        return mark.get("recipe_sha256") != wanted
    return mark.get("sha256") != wanted


def verify_recipe(target: Path, src: dict, mark: dict) -> None:
    """Перед сменой папок сверяем также повторно включаемый набор."""
    if mark.get("kind") != "recipe" or not isinstance(mark.get("skipped"), list):
        raise RuntimeError("У набора нет метки сборки по рецепту.")
    report = inspect_set(target)
    if not report["ok"] or report["valid"] != src["regions"] or report["sha256"] != mark.get("sha256"):
        raise RuntimeError("Состав или контрольная сумма набора изменились после сборки.")
    if outdated(src, mark):
        raise RuntimeError("Комплект отличается от текущего рецепта. Соберите его заново.")


def _patched(region: Region, edits: list[dict]) -> bytes:
    changes = []
    for e in edits:
        if not e.get("reason") or not e.get("evidence"):
            raise ValueError("Не указаны причина и проверка правки геодаты.")
        changes.append(Change(e["block"], e["cell"], e["layer"], tuple(e["before"]), tuple(e["after"])))
    return region.encode(tuple(changes))


def assemble(p: dict, source: dict, note, cancelled, *, progress=None) -> int:
    """Применяем правки только к известной базе. Публикуем проверенную папку одним переименованием."""
    with geowork.guard(p), geowork.staging(p, note) as work:
        geosets.require_stopped(p)
        geosets.require_ready(p)
        return _assemble(p, source, work, note, cancelled, progress or (lambda text, frac: note(text)))


def _assemble(p: dict, source: dict, work: Path, note, cancelled, progress) -> int:
    name = source["id"]
    recipe = source["recipe"]
    base = recipe["base"]
    geosets._check_name(name)
    geosets._check_name(base)
    root = geodata.sets_root(p)
    geosets._check_entry(root, folder=True)
    if geodata.active_set(p) == name:
        raise RuntimeError("Сначала переключитесь на другой набор. Активная геодата не изменена.")
    dest = root / name
    mark = None
    if geosets._check_entry(dest, folder=True):
        mark = geosets._switch_marker(dest)
        if not mark or mark.get("set") != name or mark.get("kind") != "recipe":
            raise RuntimeError("В папке назначения находится другой набор геодаты.")
    regions = _files(geodata.set_dir(p, base))
    if len(regions) != source["regions"]:
        raise RuntimeError(f"Нужен полный набор {base}. Найдено регионов {len(regions)} из {source['regions']}.")
    replacements = recipe["client"]
    patches = recipe["cells"]
    if (replacements.keys() | patches.keys()) - regions.keys():
        raise ValueError("В рецепте указан регион за пределами базового набора.")
    if replacements.keys() & patches.keys():
        raise ValueError("Регион нельзя одновременно заменить целиком и исправить по клеткам.")
    original = {}
    for key, path in sorted(regions.items()):
        if cancelled():
            raise geodata.Cancelled()
        original[key] = _sha(path)
        if len(original) % 10 == 0:
            progress(f"Проверка основы {len(original)} из {len(regions)}", 0.3 * len(original) / len(regions))
    if _manifest(original) != recipe["base_sha256"]:
        raise RuntimeError("Контрольная сумма базовой геодаты отличается. Сборка отменена.")
    client_path = (p.get("client") or {}).get("path")
    maps = set(geodata.regions(Path(client_path))) if client_path and geodata.EXE.is_file() else set()
    selected = sorted(replacements.keys() & maps)
    skipped = sorted(replacements.keys() - maps)
    if skipped:
        note("Нет карты клиента или l2mapconv. Оставлены исходные регионы — " + ", ".join(skipped))
    reasons = {key: "нет карты клиента или l2mapconv" for key in skipped}
    stage = work / name
    stage.mkdir(parents=True)
    if selected:
        jobs = work / "jobs"
        try:
            def converter_progress(text, frac=None):
                progress(text, 0.3 + 0.3 * (frac or 0))
            geodata.build_dir(Path(client_path), work / "client", jobs, converter_progress, cancelled, selected, n_jobs=1)
        except geodata.Cancelled as exc:
            raise geodata.Cancelled("Сборка по рецепту остановлена. Набор не опубликован.") from exc
        except (OSError, RuntimeError) as exc:
            if not jobs.is_dir():
                raise
            try:
                logs = geowork.save_logs(work)
            except OSError as error:
                raise RuntimeError(f"{exc}. Не удалось сохранить журналы конвертера — {error}") from exc
            raise RuntimeError(f"{exc}. Журналы конвертера — {logs}") from exc
    hashes = {}
    for index, (key, path) in enumerate(sorted(regions.items())):
        if cancelled():
            raise geodata.Cancelled()
        target = stage / path.name
        expected = original[key]
        if key in selected:
            replacement = replacements[key]
            if not replacement.get("reason") or not replacement.get("evidence"):
                raise ValueError("Не указаны причина и проверка замены региона.")
            candidate = work / "client" / path.name
            if not geosets._check_entry(candidate):
                raise RuntimeError(f"Конвертер не выдал регион {key}.")
            if _sha(candidate) == replacement["sha256"]:
                path = candidate
                expected = replacement["sha256"]
            else:
                reasons[key] = "карта клиента отличается от ожидаемой"
                note(f"{key} — {reasons[key]}. Оставлен штатный регион.")
        if key in patches:
            patch = patches[key]
            expected = patch["sha256"]
            target.write_bytes(_patched(Region.read(path), patch["edits"]))
        else:
            geosets._link_or_copy(path, target)
        if _sha(target) != expected:
            raise RuntimeError(f"Контрольная сумма региона {key} не совпала. Набор не опубликован.")
        Region.read(target)
        hashes[key] = expected
        if index % 10 == 0:
            progress(f"Проверка геодаты — регион {index + 1} из {len(regions)}", 0.6 + 0.4 * index / len(regions))
    skipped = sorted(reasons)
    digest = _manifest(hashes)
    if not skipped and digest != recipe["result_sha256"]:
        raise RuntimeError("Контрольная сумма исправленного набора не совпала.")
    geosets.write_marker(stage, name, origin=base, skipped=skipped, reasons=reasons,
                         replaced=sorted(set(selected) - set(skipped)), patched=sorted(patches),
                         sha256=digest, recipe_sha256=recipe["result_sha256"])
    if cancelled():
        raise geodata.Cancelled()
    if geodata.active_set(p) == name:
        raise RuntimeError("Активный набор изменился во время сборки.")
    geosets.require_stopped(p)
    root.mkdir(exist_ok=True)
    previous = work / "previous"
    if geosets._check_entry(dest, folder=True):
        if not mark or geosets._switch_marker(dest) != mark:
            raise RuntimeError("Набор изменился во время сборки.")
        if skipped and not mark.get("skipped") and not outdated(source, mark):
            raise RuntimeError("Полный комплект уже собран. Неполная сборка его не заменит.")
        dest.rename(previous)
    try:
        stage.rename(dest)
    except OSError:
        if previous.exists() and not dest.exists():
            previous.rename(dest)
        raise
    return len(hashes)
