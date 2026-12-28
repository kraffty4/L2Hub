# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сборка и настройка серверов Mobius на Python (шаг 2 релиза, docs/RELEASE.md) — то же, что scripts/db_init.ps1,
server_setup.ps1 и server_build.ps1, но без PowerShell, 7-Zip и git. Пишет в paths.HOME, патчи и модуль фантомов
берёт из paths.APP.

Патчи накладываются байт в байт, без преобразования переводов строк (как git apply с core.autocrlf=false вне
репозитория): патчи к CRLF-файлам Mobius и так хранятся в CRLF (AGENTS.md). Патч с LF-строками к CRLF-файлу здесь
не наложится, а не перепишет файл в LF, как git apply внутри репозитория.
"""

import hashlib
import json
import os
import re
import secrets
import shutil
import subprocess
import time
import uuid
import zipfile
import zlib
from collections.abc import Callable, Iterator
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from pathlib import Path

from . import catalog, configs, machine, paths, servers

Out = Callable[[str], None]


# ---------- Патчи ----------

# Движок — в patching.py (без зависимостей, его берут и инструменты); имена остаются доступны как builder.*.
from .patching import HUNK_RE, FilePatch, PatchError, apply_file, apply_patch, parse_patch, patch_files  # noqa: E402,F401


# ---------- Модуль фантомов ----------

MODULE_MANIFEST = ".module_manifest.json"


def _digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest().upper()  # как Get-FileHash: манифест общий со scripts/


def _sha(path: Path) -> str:
    return _digest(path.read_bytes())


def module_files(cid: str) -> dict[str, Path]:
    """Файлы модуля хроники: путь в дереве Mobius → файл в phantoms/core или phantoms/<id> (java/, dist/). Перекрытие
    хроники идёт вместо общего файла. У хроники без phantoms/<id> модуля нет."""
    core, own = paths.PHANTOMS / "core", paths.PHANTOMS / cid
    if not own.is_dir():
        return {}
    found = [(f.relative_to(root).as_posix(), f) for root in (core, own) for top in ("java", "dist") if (root / top).is_dir()
             for f in sorted((root / top).rglob("*")) if f.is_file()]
    return dict({rel.lower(): (rel, f) for rel, f in found}.values())  # регистр букв Windows не различает: файл один


def _edited(base: Path, stamp: str, rel: str, data: bytes, out: Out, module: bool, broken: bool = False) -> None:
    """Непонятное содержимое файла, который сборка сейчас перезапишет, — копией в .module_overwritten/<время>: это правка
    человека, а после оборванной сборки (broken) — может быть, и наш недописанный файл."""
    keep = base / ".module_overwritten" / stamp / rel
    keep.parent.mkdir(parents=True, exist_ok=True)
    keep.write_bytes(data)
    if broken or not data.strip(b"\0"):
        out(f"Прошлая сборка оборвалась: {rel} недописан или правлен — записан заново, копия: {keep}")
    elif module:
        out(f"ВНИМАНИЕ: {rel} правили в исходниках, а не в phantoms\\ — правка перезаписана модулем, копия: {keep}")
    else:
        out(f"ВНИМАНИЕ: {rel} правили в исходниках, а не в патчах — правка перезаписана сборкой, копия: {keep}")


def copy_module(cid: str, src: Path, base: Path, out: Out, fresh: bool = False) -> list[str]:
    """Только модуль, без патчей, — в исходники, байт в байт: для проверочных сборок (сама сборка — lay_tree). Файл
    в исходниках правили мимо модуля (не совпадает ни с модулем, ни с прошлой копией из .module_manifest.json) — его
    копия уходит в .module_overwritten. fresh — дерево только что из архива: сверять не с чем."""
    module = module_files(cid)
    if not module:
        return []
    manifest_path = base / MODULE_MANIFEST
    manifest = json.loads(manifest_path.read_text(encoding="utf-8-sig")) if manifest_path.is_file() else {}
    stamp = datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
    digests = {}
    for key, f in module.items():
        to = src / key
        digests[key] = _sha(f)
        if to.is_file() and not fresh:
            tree = _sha(to)
            if tree != digests[key] and key in manifest and tree != manifest[key]:
                _edited(base, stamp, key, to.read_bytes(), out, module=True)
        to.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(f, to)
    manifest_path.write_text(json.dumps(digests, indent=4), encoding="utf-8")
    out(f"Модуль фантомов в исходниках: файлов {len(module)}")
    return list(module)


# ---------- Исходники Mobius на закреплённом коммите ----------

GITLAB_COMMITS = "https://gitlab.com/api/v4/projects/MobiusDevelopment%2FL2J_Mobius/repository/commits"


def pins() -> dict:
    return json.loads((paths.PACKAGE / "mobius_pins.json").read_text(encoding="utf-8"))


def latest_commit(build: str) -> dict:
    """Последний коммит master, задевший папку сборки, — для хроник вне плана: у них закреплённого нет, этот
    закрепляется в их профиле при установке ("source")."""
    import urllib.parse  # noqa: PLC0415 — сеть нужна только мастеру
    import urllib.request  # noqa: PLC0415

    url = f"{GITLAB_COMMITS}?ref_name=master&path={urllib.parse.quote(build)}&per_page=1"
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "L2Hub"}), timeout=30) as r:
        data = json.loads(r.read().decode("utf-8"))
    if not data:
        raise RuntimeError(f"В L2J Mobius нет папки {build}")
    return {"build": build, "commit": data[0]["id"], "date": data[0]["committed_date"][:10]}


def commits_since(build: str, date: str) -> int:
    """Сколько коммитов master задело папку сборки после даты закреплённого (до 100: дальше — «100+»)."""
    import urllib.parse  # noqa: PLC0415
    import urllib.request  # noqa: PLC0415

    url = f"{GITLAB_COMMITS}?ref_name=master&path={urllib.parse.quote(build)}&since={date}T23:59:59Z&per_page=100"
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "L2Hub"}), timeout=30) as r:
        return len(json.loads(r.read().decode("utf-8")))


def source_pin(cid: str, build: str | None = None) -> dict:
    """Чем собирать хронику: закреплённый коммит из mobius_pins.json, иначе — последний коммит её папки в master."""
    return pins()["chronicles"].get(cid) or latest_commit(build)


def source_archive(pin: dict) -> tuple[str, Path]:
    """Адрес архива GitLab с одной папкой хроники на коммите и куда его класть (downloads/)."""
    url = f"{pins()['repo']}/-/archive/{pin['commit']}/L2J_Mobius-{pin['commit']}.zip?path={pin['build']}"
    return url, paths.HOME / "downloads" / f"{pin['build']}_{pin['commit'][:8]}.zip"


BAD_ZIP = (zipfile.BadZipFile, zlib.error, EOFError)


def _archive_fault(archive: Path, pin: dict, whole: bool = False) -> str:
    """Чем архив исходников негоден, или пусто. whole — прочитать и сверить каждый файл в нём (секунды)."""
    try:
        with zipfile.ZipFile(archive) as z:
            commit = z.comment.decode("ascii", "replace").strip()
            if commit != pin["commit"]:
                return f"коммит {commit or '(нет)'}, а нужен {pin['commit']}"
            return f"битый файл {name}" if whole and (name := z.testzip()) else ""
    except BAD_ZIP as e:
        return str(e)


def _set_aside(archive: Path, fault: str, out: Out) -> None:
    bad = archive.with_suffix(".bad")
    os.replace(archive, bad)
    out(f"Архив исходников негоден ({fault}), отложен как {bad} — скачиваю заново")


def _source_zip(pin: dict, out: Out, progress=None) -> Path:
    """Архив исходников на коммите: скачать, если его ещё нет или готовый негоден. Под готовым именем он появляется
    только проверенным и дописанным на диск."""
    import http.client  # noqa: PLC0415
    import urllib.request  # noqa: PLC0415 — сеть нужна только мастеру

    url, archive = source_archive(pin)
    if archive.is_file():
        fault = _archive_fault(archive, pin)
        if not fault:
            return archive
        _set_aside(archive, fault, out)
    archive.parent.mkdir(parents=True, exist_ok=True)
    part = archive.with_suffix(".part")
    out(f"Скачиваю исходники {pin['build']} ({pin['commit'][:8]}, {pin['date']})…")
    req = urllib.request.Request(url, headers={"User-Agent": "L2Hub"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r, part.open("wb") as f:
            total, done = int(r.headers.get("Content-Length") or 0), 0
            while chunk := r.read(1 << 20):
                f.write(chunk)
                done += len(chunk)
                if progress:
                    progress(done, total)
            f.flush()
            os.fsync(f.fileno())
        fault = _archive_fault(part, pin, whole=True)
    except (OSError, http.client.HTTPException) as e:  # URLError и TimeoutError — тоже OSError, обрыв посреди ответа — нет
        fault = str(e) or type(e).__name__
    if fault:
        raise RuntimeError(f"Исходники {pin['build']} не скачались ({fault}), а без них сборку не обновить. "
                           f"Проверь интернет или положи архив сам: {archive}")
    part.replace(archive)
    return archive


def _with_source(pin: dict, out: Out, work: Callable[[], "object"]):
    """Работа с архивом исходников. Он битый внутри (оглавление цело, а файл не читается) — архив в сторону и всё
    ещё раз со скачанным заново."""
    try:
        return work()
    except BAD_ZIP as e:
        _set_aside(source_archive(pin)[1], str(e), out)
        return work()


def _source_members(z: zipfile.ZipFile, archive: Path, pin: dict) -> dict[str, str]:
    """Файлы сборки в архиве: путь в дереве → имя в zip. SHA в комментарии zip (его пишет git archive) сверяется
    с ожидаемым: не тот коммит — ошибка, ничего не распаковано."""
    commit = z.comment.decode("ascii", "replace").strip()
    if commit != pin["commit"]:
        raise RuntimeError(f"В {archive.name} коммит {commit or '(нет)'}, а ждали {pin['commit']}")
    prefix = next((n[: -len("build.xml")] for n in z.namelist() if n.endswith(f"{pin['build']}/build.xml")), None)
    if prefix is None:
        raise RuntimeError(f"В {archive.name} нет {pin['build']}/build.xml")
    return {n[len(prefix):]: n for n in z.namelist() if n.startswith(prefix) and not n.endswith("/")}


def fetch_sources(cid: str, out: Out = print, progress=None, pin: dict | None = None) -> Path:
    """Скачать исходники хроники (если ещё нет) и разложить в servers/<id>/<сборка>."""
    pin = pin or pins()["chronicles"][cid]
    dst = paths.SERVERS / cid / pin["build"]
    if dst.exists():
        raise RuntimeError(f"Исходники уже разложены: {dst}")

    def unpack() -> Path:
        archive = _source_zip(pin, out, progress)
        tmp = _staging(dst)
        with zipfile.ZipFile(archive) as z:
            for rel, name in _source_members(z, archive, pin).items():
                _put(tmp / rel, z.read(name))
        return tmp

    tmp = _with_source(pin, out, unpack)
    (dst.parent / TREE_RECORD).unlink(missing_ok=True)  # запись о прежнем дереве к этому не относится
    _publish(tmp, dst)
    # Файлы могут быть ещё в кэше, а запись ляжет на диск сразу, поэтому checked — нет: сборка прочитает дерево целиком.
    _write_record(dst.parent, pin["commit"], {})
    out(f"Исходники на месте: {dst}")
    return dst


def _staging(final: Path) -> Path:
    """Куда раскладывать папку final, чтобы оборванная распаковка не выглядела готовой (аудит 2026-11-09): рядом,
    уровнем ниже — servers/<id>/.unpack/<имя> (source_dir и server_build.ps1 ищут build.xml только на верхнем уровне).
    Остаток прошлой оборванной попытки — наш же недоразложенный — убирается, как у runtimes.install."""
    tmp = final.parent / ".unpack" / final.name
    shutil.rmtree(tmp, ignore_errors=True)
    if tmp.exists():
        raise RuntimeError(f"Не убирается остаток прошлой распаковки: {tmp} — закрой то, что держит файлы, и повтори")
    tmp.parent.mkdir(parents=True, exist_ok=True)
    return tmp


def _publish(tmp: Path, final: Path) -> None:
    tmp.replace(final)
    try:
        tmp.parent.rmdir()
    except OSError:
        pass


def _tree_pin(p: dict, src: Path) -> dict:
    """На каком коммите разложено дерево исходников."""
    pin = pins()["chronicles"].get(p["id"]) or p.get("source") or {}
    if not pin.get("commit"):
        raise RuntimeError(f"Неизвестно, на каком коммите собран {p['id']}: заново разложить исходники неоткуда")
    pin = {"build": src.name, **pin}
    if pin["build"] != src.name:
        raise RuntimeError(f"Сборка в профиле — {pin['build']}, а на диске — {src.name}")
    return pin


def reset_sources(p: dict, src: Path, base: Path, out: Out = print) -> None:
    """Дерево исходников целиком снова как в архиве на закреплённом коммите — запасной путь lay_tree: когда неизвестно,
    что в дереве наше (нет записи TREE_RECORD). Читает все файлы дерева, это минуты. Своего в дереве быть не должно
    (AGENTS.md: правки — в patches/ и phantoms/), но всё, что отличается от архива, сначала уходит копией в
    .module_overwritten/<время>_before_reset. Файл, которого в архиве нет, — наш прошлый, он убирается."""
    pin = _tree_pin(p, src)
    archive = _source_zip(pin, out)
    (base / TREE_RECORD).unlink(missing_ok=True)  # оборвётся посреди — следующая сборка начнёт сброс заново
    keep = base / ".module_overwritten" / f"{datetime.now():%Y-%m-%d_%H-%M-%S}_before_reset"
    saved, files = 0, {}
    with zipfile.ZipFile(archive) as z:
        members = _source_members(z, archive, pin)
        tree = [x for x in src.rglob("*") if x.is_file()]
        for f, data in zip(tree, _read_all(tree)):
            rel = f.relative_to(src).as_posix()
            clean = z.read(members[rel]) if rel in members else None
            if data == clean:
                continue
            (keep / rel).parent.mkdir(parents=True, exist_ok=True)
            (keep / rel).write_bytes(data)
            saved += 1
            _put(f, clean)
            files[rel] = _state(clean)
        for rel, name in members.items():
            if not (src / rel).is_file():
                clean = z.read(name)
                _put(src / rel, clean)
                files[rel] = _state(clean)
    _write_record(base, pin["commit"], files, checked=True)
    out(f"Исходники заново из {archive.name}; файлов, отличавшихся от архива, — {saved}, их копии: {keep}")


# ---------- Сборка ----------

def source_dir(cid: str) -> Path:
    base = paths.SERVERS / cid
    for d in sorted(base.iterdir()) if base.is_dir() else ():
        if d.is_dir() and (d / "build.xml").is_file():
            return d
    raise RuntimeError(f"Нет исходников с build.xml в {base}")


PATCH_MANIFEST = ".patches_manifest.json"


def record_patches(base: Path, patches: list[Path]) -> None:
    """После удачной сборки — какие патчи и врезки (glue.patch) в ней стоят, с SHA-256 как у Get-FileHash. По этому списку
    «Мой мир» → модуль (Api.phantoms_status) видит патч, добавленный или изменённый после сборки. Пишет и server_build.ps1."""
    record = _read_record(base)
    (base / PATCH_MANIFEST).write_text(json.dumps({p.name: _sha(p) for p in patches}, indent=4), encoding="utf-8")
    if record:  # запись о дереве сверяется с этим списком — обновить и её
        _write_record(base, record["commit"], record["files"], record["stack"], checked=True)


def stale_patches(base: Path, patches: list[Path]) -> list[str]:
    """Патчи прошлой сборки (.patches_manifest.json), которых в стопке больше нет или которые с тех пор изменились."""
    f = base / PATCH_MANIFEST
    if not f.is_file():
        return []
    old = json.loads(f.read_text(encoding="utf-8-sig"))
    now = {p.name: _sha(p) for p in patches}
    return sorted(n for n, sha in old.items() if str(sha).upper() != now.get(n))


def gone_module_files(cid: str, base: Path) -> list[str]:
    """Файлы прошлой копии модуля (.module_manifest.json), которых в phantoms/core и phantoms/<id> больше нет."""
    f = base / MODULE_MANIFEST
    if not f.is_file() or not (paths.PHANTOMS / cid).is_dir():
        return []
    return sorted(set(json.loads(f.read_text(encoding="utf-8-sig"))) - set(module_files(cid)))


def chronicle_patches(cid: str) -> list[Path]:
    """Порядок как в server_build.ps1: моды хроники из patches/<id> по имени, затем врезки модуля фантомов."""
    d = paths.PATCHES / cid
    patches = sorted(d.glob("*.patch"), key=lambda f: f.name) if d.is_dir() else []
    glue = paths.PHANTOMS / cid / "glue.patch"
    return patches + ([glue] if glue.is_file() else [])


def ant(src: Path, log: Path) -> None:
    env = {**os.environ, "JAVA_HOME": str(paths.JAVA.parents[1])}
    with log.open("wb") as f:
        r = subprocess.run([str(paths.RUNTIME / "ant" / "bin" / "ant.bat"), "-f", str(src / "build.xml")], cwd=src, env=env,
                           stdout=f, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
    if r.returncode:
        raise RuntimeError(f"Сборка упала (код {r.returncode}), смотри {log}")


# ---------- Конфиги в развёрнутый сервер ----------

CONFIG_RE = re.compile(r"^(game|login)/config/")
CONFIG_SKIP = {"hexid.txt"}  # не настройка, а состояние: гейм пишет его сам при регистрации на логине
INI_SUFFIXES = (".ini", ".properties")
LIST_MAX = 8


def zip_configs(archive: Path) -> dict[str, bytes]:
    """Конфиги частей из архива сборки: путь в сервере (game/config/…, login/config/…) → содержимое."""
    if not zipfile.is_zipfile(archive):  # нет или недописан: Ant прервали на упаковке
        return {}
    with zipfile.ZipFile(archive) as z:
        return {n: z.read(n) for n in z.namelist()
                if CONFIG_RE.match(n) and not n.endswith("/") and Path(n).name not in CONFIG_SKIP}


def chronicle_configs(cid: str, data: dict[str, bytes]) -> dict[str, bytes]:
    """Конфиги сборки со значениями хроники поверх: phantoms/<id>/config.json — ключи конфигов модуля, которые у хроники
    свои (у Essence профы даром — HunterProfessionPrices). Строка ключа меняется на месте, переводы строк — как были."""
    spec = paths.PHANTOMS / cid / "config.json"
    if not spec.is_file():
        return data
    out = dict(data)
    for rel, keys in json.loads(spec.read_text(encoding="utf-8"))["configs"].items():
        if rel not in out:
            continue
        for key, value in keys.items():
            out[rel], n = re.subn(rb"^([ \t]*" + re.escape(key.encode()) + rb"[ \t]*=)[^\r\n]*",
                                  lambda m, v=value: m[1] + b" " + v.encode("utf-8"), out[rel], count=1, flags=re.M)
            if not n:
                raise RuntimeError(f"{spec}: в {rel} нет ключа {key}")
    return out


def _names(keys: list[str]) -> str:
    return ", ".join(keys[:LIST_MAX]) + (f" и ещё {len(keys) - LIST_MAX}" if len(keys) > LIST_MAX else "")


def _build_states(rel: str, data: bytes, parsed: list[list[FilePatch]]) -> list[bytes]:
    """Каким конфиг был после каждого из ранних патчей стопки: патчи снимаются с конца."""
    states = []
    for fps in reversed(parsed):
        for fp in fps:
            if fp.path != f"dist/{rel}":
                continue
            try:
                data = apply_file(data, fp, reverse=True)
            except PatchError:
                return states
            if data is None:  # файл создал этот патч — раньше его не было
                return states
            states.append(data)
    return states


def _mode_values(pid: str) -> dict[tuple[str, str], str]:
    from . import modes
    try:
        return modes.carried(catalog.profile(pid))
    except (OSError, ValueError, KeyError, StopIteration):
        return {}  # профиля или конфигов ещё нет — у новых ключей останется умолчание сборки


def deploy_configs(cid: str, archive: Path, srv: Path, patches: list[Path], prev: dict[str, bytes] | None = None,
                   out: Out = print, world: str | None = None) -> None:
    """Конфиги новой сборки — в развёрнутый сервер, не затирая правок пользователя (окно «Настройки сервера»,
    выключатели, руками). Что выложила прошлая сборка, помнит servers/<id>/.config_base/ — по нему правка пользователя
    отличается от значения сборки. Записи ещё нет (сервер собран до 0.4.237) — вместо неё конфиги прошлого архива
    сборки (prev), которые Ant перезаписал. Устройство — docs/RELEASE.md, «Что мешает сейчас».

    Файла в сервере нет — копируется. Файл как в прошлой сборке — его не правили, заменяется целиком. Записи нет — «не
    правили» и файл как в архиве без значений хроники (phantoms/<id>/config.json) или как после любого из ранних патчей
    стопки. С записью это не признак: так файл выглядит и тогда, когда пользователь вернул одно наше значение к исходному
    (PvpEvents = False на High Five), и до 2026-12-22 каждая пересборка включала выключенное обратно.
    .ini, который правили, — сливается (configs.merge_ini): недостающие ключи
    дописываются, значения, не тронутые в сервере, берутся из сборки, тронутые — остаются. Прочие (.xml, .txt), которые
    правили, а сборка тоже поменяла, — остаются как есть, версия сборки ложится в servers/<id>/.config_new/ для ручного
    переноса. Перед любой записью — копия файла в data/backups/config/<id>/<время>/.

    Только что распакованный сервер (все конфиги до одного — как в архиве; у настроенного это не так: server_setup пишет
    адрес и пароль базы) — новый: запись, оставшаяся от прежнего сервера, к нему не относится и убирается.

    world — id мира на этой сборке (worlds.py): srv, запись о выкладке и копии — его, патчи и архив — хроники."""
    raw = zip_configs(archive)
    new = chronicle_configs(cid, raw)
    home = paths.SERVERS / (world or cid)
    record, pending = home / ".config_base", home / ".config_new"
    backup = paths.BACKUPS / "config" / (world or cid) / datetime.now().strftime("%Y-%m-%d_%H-%M-%S_build")
    n = 2
    while backup.exists():
        backup = backup.with_name(f"{backup.name.split('~')[0]}~{n}")
        n += 1
    fresh = bool(raw) and all((srv / rel).is_file() and (srv / rel).read_bytes() == data for rel, data in raw.items())
    if fresh:
        shutil.rmtree(record, ignore_errors=True)  # до первой замены: оборвётся выкладка — повтор пойдёт как без записи
    parsed = [parse_patch(patch.read_bytes()) for patch in patches]
    ours = {fp.path[5:] for fps in parsed for fp in fps if fp.path.startswith("dist/")}
    for root in (paths.PHANTOMS / "core", paths.PHANTOMS / cid):
        ours |= {f.relative_to(root / "dist").as_posix() for f in (root / "dist").rglob("*") if f.is_file()} if (root / "dist").is_dir() else set()

    # У действующего режима для нового ключа может быть своё значение, не то, что у сборки (modes.carried).
    ours_mode = {} if fresh else _mode_values(world or cid)

    def save(rel: str, data: bytes, cur: bytes | None) -> None:
        to = srv / rel
        if cur is not None:
            (backup / rel).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(to, backup / rel)
        to.parent.mkdir(parents=True, exist_ok=True)
        to.write_bytes(data)

    for rel, data in sorted(new.items()):
        to = srv / rel
        cur = to.read_bytes() if to.is_file() else None
        recorded = (record / rel).read_bytes() if not fresh and (record / rel).is_file() else None
        base = recorded if recorded is not None else (prev or {}).get(rel)
        if cur == data:
            (pending / rel).unlink(missing_ok=True)  # версию сборки перенесли руками — подсказка больше не нужна
            continue
        if cur is not None and rel.endswith(INI_SUFFIXES) and (values := {k: v for (f, k), v in ours_mode.items() if f == rel.rsplit("/", 1)[-1]}):
            data, taken = configs.new_with(cur, data, values)
            if taken:
                out(f"{rel}: новые ключи — со значением твоего режима: {_names(taken)}")
        if cur is None:
            save(rel, data, None)
            out(f"Новый конфиг в сервере: {rel}")
        elif cur == base or (recorded is None and (cur == raw.get(rel) or cur in _build_states(rel, data, parsed))):
            save(rel, data, cur)
            out(f"Конфиг из сборки (в сервере его не меняли): {rel}")
        elif rel.endswith(INI_SUFFIXES):
            merged, rep = configs.merge_ini(cur, data, base)
            if merged != cur:
                save(rel, merged, cur)
            if rep["added"]:
                out(f"{rel}: дописаны ключи сборки — {_names(rep['added'])}")
            if rep["updated"]:
                out(f"{rel}: значения из сборки (в сервере их не меняли) — {_names(rep['updated'])}")
            # Без записи о прошлой выкладке о расхождениях говорим только в наших файлах: в остальных конфигах Mobius
            # отличия от архива — заведомо правки сервера (пароль базы, адреса, выключатели окна).
            if rep["kept"] and (recorded is not None or rel in ours):
                out(f"{rel}: оставлены значения сервера (их меняли, а сборка — тоже) — {_names(rep['kept'])}")
        elif base != data:
            (pending / rel).parent.mkdir(parents=True, exist_ok=True)
            (pending / rel).write_bytes(data)
            out(f"{rel}: в сервере свои правки, а сборка его поменяла — оставлен как есть, версия сборки: {pending / rel}")
    for rel, data in new.items():
        (record / rel).parent.mkdir(parents=True, exist_ok=True)
        (record / rel).write_bytes(data)
    if backup.is_dir():
        out(f"Копии конфигов до выкладки: {backup}")
    custom_dirs(srv, out)


# Папки, которые Mobius читает при включённом ключе General.ini, а в сборку CT-хроник не кладёт: пустой папки в
# git-исходниках нет. Без неё — «Directory not found» на каждом старте.
CUSTOM_DIRS = {"CustomBuyListLoad": "game/data/buylists/custom"}


def custom_dirs(srv: Path, out: Out = print) -> None:
    ini = srv / "game" / "config" / "General.ini"
    if not ini.is_file():
        return
    for key, rel in CUSTOM_DIRS.items():
        if (_prop(ini, key) or "").lower() == "true" and not (srv / rel).is_dir():
            (srv / rel).mkdir(parents=True)
            out(f"Пустая папка для {key}: {rel}")


def deploy_built(p: dict, prev_archive: Path | None = None, out: Out = print) -> None:
    """deploy_configs по уже собранному архиву — для scripts/server_build.ps1 (cli deploy-configs): скрипт передаёт
    копию прошлого архива, снятую до Ant."""
    cid = p["id"]
    archive = paths.SERVERS / cid / "build" / f"{source_dir(cid).name}.zip"
    deploy_configs(cid, archive, catalog.server_dir(p), chronicle_patches(cid), zip_configs(prev_archive) if prev_archive else None, out)


# Что в дереве исходников трогали мы (servers/<id>/.tree_manifest.json): commit — на каком коммите дерево; files — все
# файлы, которые сборки меняли или возвращали к чистым: путь → SHA-256, каким файл оставлен (пусто — убран). Их сборка
# каждый раз сверяет по содержимому. Остальное дерево — как в архиве: каждый раз сверяется, на месте ли файл и того ли
# он размера, а если checked — нет, то и содержимое. checked ставится после удачного Ant, снимается раскладкой: упал
# Ant, убили программу, выключили свет — следующая сборка перечитает дерево целиком. stack — из чего разложено
# (_stack_id); пусто — раскладка не закончена, и у файла может быть несколько наших состояний. manifests — отпечатки
# списков модуля и патчей. Списки пишут и server_build.ps1, и прежние версии программы, а эту запись — нет: списки
# другие — значит, дерево после нас меняли, и записи верить нельзя.
TREE_RECORD = ".tree_manifest.json"


def _manifests(base: Path) -> list[str]:
    return [_sha(base / name) if (base / name).is_file() else "" for name in (MODULE_MANIFEST, PATCH_MANIFEST)]


def _write_record(base: Path, commit: str, files: dict[str, list[str]], stack: str = "", checked: bool = False) -> None:
    data = {"commit": commit, "stack": stack, "checked": checked, "manifests": _manifests(base), "files": files}
    tmp = base / (TREE_RECORD + ".tmp")
    with tmp.open("w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False)
        f.flush()
        os.fsync(f.fileno())  # запись ложится на диск раньше файлов дерева: выключат свет — она уже знает, что тронуто
    os.replace(tmp, base / TREE_RECORD)


def _read_record(base: Path) -> dict | None:
    """Запись о дереве или None: её нет, она битая или дерево после неё меняла не эта программа."""
    try:
        record = json.loads((base / TREE_RECORD).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    whole = isinstance(record, dict) and {"commit", "stack", "checked", "files", "manifests"} <= record.keys()
    return record if whole and record["manifests"] == _manifests(base) else None


def _stack_id(commit: str, module: dict[str, bytes], stack: list[tuple[str, bytes]]) -> str:
    parts = [commit, *(f"{name} {_digest(data)}" for name, data in stack), "", *(f"{rel} {_digest(data)}" for rel, data in module.items())]
    return _digest("\n".join(parts).encode("utf-8"))


def _stack_result(module: dict[str, bytes], stack: list[tuple[str, bytes]], clean: Callable[[str], bytes | None], title: dict[str, str]) -> dict[str, bytes | None]:
    """Каким должен быть каждый файл модуля и патчей: чистый файл архива (clean) или файл модуля, на него — вся стопка
    по порядку. Дерево не читается: у снятия патчей назад кусок, подходящий к двум местам файла, снимался не там.
    Ключи — пути строчными буквами, как и везде в раскладке: Windows регистр не различает; title — настоящие имена."""
    result: dict[str, bytes | None] = {rel.lower(): data for rel, data in module.items()}
    for name, data in stack:
        try:
            for fp in parse_patch(data):
                key = fp.path.lower()
                title.setdefault(key, fp.path)
                result[key] = apply_file(result[key] if key in result else clean(key), fp)
        except PatchError as e:
            raise RuntimeError(f"Патч не наложился на чистые исходники: {name} — {e}") from None
    return result


def _bytes(path: Path) -> bytes | None:
    try:
        return path.read_bytes()
    except FileNotFoundError:
        return None


def _read_all(files: list[Path]) -> Iterator[bytes | None]:
    """Содержимое файлов по порядку. В несколько потоков: файл, который давно не читали, антивирус проверяет миллисекунды,
    а файлов — десятки тысяч (22 тысячи High Five: 65 с в один поток, 13 с в восемь)."""
    with ThreadPoolExecutor(8) as pool:
        for i in range(0, len(files), 512):  # порциями, чтобы не держать в памяти всё дерево
            yield from pool.map(_bytes, files[i:i + 512])


def _state(data: bytes | None) -> list[str]:
    return [] if data is None else [_digest(data)]


def _walk(root: Path) -> dict[str, tuple[str, int]]:
    """Файлы папки без чтения: путь строчными буквами → (путь, как он на диске, размер). Размер — из самой папки."""
    found, stack = {}, [""]
    while stack:
        top = stack.pop()
        with os.scandir(root / top) as it:
            for e in it:
                rel = f"{top}{e.name}"
                if e.is_dir(follow_symlinks=False):
                    stack.append(rel + "/")
                else:
                    found[rel.lower()] = (rel, e.stat(follow_symlinks=False).st_size)
    return found


def _recase(root: Path, was: str, rel: str) -> None:
    """Имя на диске, которое отличается только регистром букв, — как в источнике: javac сверяет его с именем класса."""
    old, new = was.split("/"), rel.split("/")
    for i in range(1, len(new) + 1):
        if old[i - 1] != new[i - 1]:
            os.rename(root.joinpath(*new[: i - 1], old[i - 1]), root.joinpath(*new[:i]))


def _put(path: Path, data: bytes | None) -> None:
    if data is None:
        path.unlink(missing_ok=True)
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def lay_tree(p: dict, src: Path, base: Path, patches: list[Path], out: Out) -> list[str]:
    """Модуль фантомов и стопка патчей в дереве исходников; на выходе — пути файлов модуля. Итог считается вперёд от
    архива, на диск идёт только то, что отличается, а файл, который трогала прошлая сборка, но не эта, возвращается
    к чистому. Что было нашим, помнит TREE_RECORD; записи нет — сначала reset_sources. Файлы, которых сборка не касается,
    сверяются с архивом (TREE_RECORD, checked), разошедшийся берётся из архива. Правка человека перед перезаписью уходит
    копией в .module_overwritten."""
    module = {rel: f.read_bytes() for rel, f in module_files(p["id"]).items()}
    stack = [(f.name, f.read_bytes()) for f in patches]
    if module or stack or stale_patches(base, patches) or gone_module_files(p["id"], base):
        pin = _tree_pin(p, src)
        _with_source(pin, out, lambda: _lay(p, pin, src, base, module, stack, out))
    return list(module)


def _lay(p: dict, pin: dict, src: Path, base: Path, module: dict[str, bytes], stack: list[tuple[str, bytes]], out: Out) -> None:
    commit = pin["commit"]
    record = _read_record(base)
    if not record or record["commit"] != commit:
        out("Не записано, что в исходниках поменяла прошлая сборка, — исходники заново с закреплённого коммита")
        reset_sources(p, src, base, out)
        record = _read_record(base)
    files, stack_id = record["files"], _stack_id(commit, module, stack)
    known: dict[str, set[str]] = {}
    for rel, states in files.items():
        known.setdefault(rel.lower(), set()).update(states)
    disk = _walk(src)

    def states(keys: list[str]) -> dict[str, set[str]]:
        return {key: set(_state(data)) for key, data in zip(keys, _read_all([src / disk[key][0] if key in disk else src / key for key in keys]))}

    now = states(list(known))
    same = stack_id == record["stack"] and now == known
    changed: list[str] = []
    try:
        archive = _source_zip(pin, out)
    except RuntimeError as e:
        if not same:
            raise
        out(f"Остальные файлы исходников не сверены с архивом: {e}")
    else:
        with zipfile.ZipFile(archive) as z:
            members = _source_members(z, archive, pin)
            canon = {rel.lower(): rel for rel in members}
            info = {key: z.getinfo(members[rel]) for key, rel in canon.items()}

            def clean(key: str) -> bytes | None:
                return z.read(info[key]) if key in info else None

            own = {rel.lower(): rel for rel in module}
            spoiled = _spoiled(src, disk, {key: i for key, i in info.items() if key not in known}, not record["checked"])
            if not record["checked"]:  # лишний файл: убранный у нас раньше архив не вернёт, а Ant скомпилирует
                spoiled += [key for key in disk if key not in info and key not in known and key not in own]
            title = {**canon, **own}
            if same and not spoiled:
                title = {rel.lower(): rel for rel in files} | title
            else:
                result = _stack_result(module, stack, clean, title)
                spoiled = [key for key in spoiled if key not in result]
                result |= {key: clean(key) for key in [*known, *spoiled] if key not in result}
                title = {rel.lower(): rel for rel in files} | {key: disk[key][0] for key in spoiled if key in disk} | title
                files = {title[key]: _state(data) for key, data in result.items()}
                now |= states([key for key in result if key not in now])
                changed = [key for key, data in result.items() if now[key] != set(_state(data))]
                _keep_edits(base, src, changed, {key: title[key] for key in spoiled}, now, known, title, module, clean, not record["stack"], out)
            for key, (rel, _size) in disk.items():
                if title.get(key, rel) != rel:
                    _recase(src, rel, title[key])
            if changed:
                _write_record(base, commit, {title[key]: sorted(known.get(key, set()) | set(_state(data))) for key, data in result.items()})
                for key in changed:
                    _put(src / title[key], result[key])
    if module:
        (base / MODULE_MANIFEST).write_text(json.dumps({rel: _digest(data) for rel, data in module.items()}, indent=4), encoding="utf-8")
        out(f"Модуль фантомов в исходниках: файлов {len(module)}")
    _write_record(base, commit, files, stack_id)
    out(f"Патчей в исходниках: {len(stack)}, файлов переписано: {len(changed)}")


def _spoiled(src: Path, disk: dict[str, tuple[str, int]], info: dict[str, zipfile.ZipInfo], whole: bool) -> list[str]:
    """Файлы архива, которых в дереве нет или у которых другой размер; whole — и другое содержимое (CRC из оглавления)."""
    bad = [key for key, i in info.items() if key not in disk or disk[key][1] != i.file_size]
    if whole:
        rest = sorted(info.keys() - set(bad))
        bad += [key for key, data in zip(rest, _read_all([src / disk[key][0] for key in rest])) if data is None or zlib.crc32(data) != info[key].CRC]
    return bad


def _keep_edits(base: Path, src: Path, changed: list[str], spoiled: dict[str, str], now: dict[str, set[str]], known: dict[str, set[str]],
                title: dict[str, str], module: dict[str, bytes], clean: Callable[[str], bytes | None], broken: bool, out: Out) -> None:
    """Перед записью: содержимое, которого ни одна наша сборка не оставляла, — копией в .module_overwritten."""
    stamp = datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
    for key in changed:
        rel = title[key]
        if now[key] <= known.get(key, set()):
            continue  # файла нет или он такой, каким его оставила прошлая сборка
        cur = _bytes(src / rel)
        if key in spoiled:
            _put(base / ".module_overwritten" / stamp / rel, cur)
        elif cur != module.get(rel) and cur != clean(key):
            _edited(base, stamp, rel, cur, out, rel in module, broken)
    if spoiled:
        gone, bad = [sorted(rel for key, rel in spoiled.items() if bool(now[key]) == there) for there in (False, True)]
        if gone:
            out(f"Пропавшие файлы исходников взяты из архива: {_names(gone)}")
        if bad:
            out(f"Файлы исходников не как в архиве (испорчены или правлены): {_names(bad)} — возвращены к архиву, копии прежних: {base / '.module_overwritten' / stamp}")


def prev_data_shas(archive: Path, touched: set[str]) -> dict[str, str]:
    """SHA-256 файлов данных в прошлом архиве сборки (до Ant): с чем сервер был выложен в прошлый раз. Нужны
    deploy_data_files на первой пересборке, пока у хроники нет индекса .data_base: файл, равный прошлой сборке,
    пользователь не правил — его можно обновить; иначе новая версия уходит в .data_new."""
    if not zipfile.is_zipfile(archive):
        return {}
    shas = {}
    with zipfile.ZipFile(archive) as z:
        names = set(z.namelist())
        for rel in touched:
            if rel in names and re.match(r"^(game|login)/data/", rel):
                shas[rel] = hashlib.sha256(z.read(rel)).hexdigest()
    return shas


def deploy_data_files(cid: str, src: Path, srv: Path, touched: set[str], out: Out = print, prev: dict[str, str] | None = None,
                      was: dict[str, list[int]] | None = None) -> None:
    """Preserve edited server data across native rebuilds.

    The last distributed bytes are a baseline, not the current user choices. A
    conflicting new version is kept for review instead of replacing local prices,
    buff sets, the pawn roster or edited scripts. Fresh installations still receive
    every new file. Unknown existing data is treated conservatively on the first
    deployment; an explicit migration can record its known source baseline.

    Для всех хроник. Базу ищем так: индекс .data_base, иначе байты прошлого архива сборки (prev, prev_data_shas);
    без того и другого — бережно, как у сопровождающего Эпилога: отличающийся файл не трогаем, новая версия — в .data_new.
    was — чем сервер выложен на самом деле (_deployed_data). После обрыва между Ant и выкладкой архив уже новый, и prev
    описывает его, а не файл в сервере: без was первый патч к старому файлу пропадал бы молча (проверка 2026-12-26).
    """
    prev, was = prev or {}, was or {}
    home = paths.SERVERS / cid
    record, pending = home / ".data_base", home / ".data_new"
    index_file = record / "index.json"
    index = json.loads(index_file.read_text(encoding="utf-8")) if index_file.is_file() else {}
    next_index = dict(index)
    backup = paths.BACKUPS / "data" / cid / datetime.now().strftime("%Y-%m-%d_%H-%M-%S_%f_build")
    for rel in sorted(touched):
        frm, to = src / "dist" / rel, srv / rel
        if not frm.is_file() or not re.match(r"^(game|login)/data/", rel):
            continue
        data = frm.read_bytes()
        cur = to.read_bytes() if to.is_file() else None
        before_sha = _sha(record / rel) if (record / rel).is_file() else index.get(rel, prev.get(rel))
        new_sha = hashlib.sha256(data).hexdigest()
        if cur == data:
            (pending / rel).unlink(missing_ok=True)
        elif cur is None or (before_sha is not None and hashlib.sha256(cur).hexdigest() == before_sha) or [zlib.crc32(cur), len(cur)] == was.get(rel):
            if cur is not None:
                saved = backup / rel
                saved.parent.mkdir(parents=True, exist_ok=True)
                saved.write_bytes(cur)
            to.parent.mkdir(parents=True, exist_ok=True)
            to.write_bytes(data)
            (pending / rel).unlink(missing_ok=True)
            out(f"Данные обновлены: {rel}")
        elif before_sha != new_sha:
            version = pending / rel
            version.parent.mkdir(parents=True, exist_ok=True)
            version.write_bytes(data)
            out(f"{rel}: свои правки сохранены, новая версия сборки — {version}")
        next_index[rel] = new_sha
    # One atomic digest index avoids copying tens of thousands of unchanged
    # datapack files solely to remember which version they came from.
    record.mkdir(parents=True, exist_ok=True)
    temp = record / ("index-" + uuid.uuid4().hex + ".tmp")
    try:
        temp.write_text(json.dumps(next_index, ensure_ascii=False, sort_keys=True, indent=2) + "\n", encoding="utf-8")
        os.replace(temp, index_file)
    finally:
        temp.unlink(missing_ok=True)


def restore_dropped_data(cid: str, archive: Path, srv: Path, touched: set[str], out: Out = print) -> None:
    """Файлы данных, которые прошлые сборки выкладывали из патча или модуля (индекс .data_base), а нынешняя стопка
    уже не трогает — патч снят (аудит 2026-11-09, build.md 3). Не правленый пользователем файл возвращается к версии
    из архива сборки, а которого в архиве нет — уходит в бэкап данных; правленый остаётся как есть, с предупреждением."""
    home = paths.SERVERS / cid
    index_file = home / ".data_base" / "index.json"
    if not index_file.is_file():
        return
    index = json.loads(index_file.read_text(encoding="utf-8"))
    live = {rel.lower() for rel in touched}
    renamed = [rel for rel in index if rel not in touched and rel.lower() in live]  # тот же файл, другой регистр букв
    for rel in renamed:
        del index[rel]
    dropped = sorted(set(index) - touched)
    if not dropped and not renamed:
        return
    backup = paths.BACKUPS / "data" / cid / datetime.now().strftime("%Y-%m-%d_%H-%M-%S_%f_dropped")
    with zipfile.ZipFile(archive) as z:
        names = set(z.namelist())
        for rel in dropped:
            to = srv / rel
            cur = to.read_bytes() if to.is_file() else None
            if cur is not None and hashlib.sha256(cur).hexdigest() != str(index[rel]).lower():
                out(f"{rel}: патч, который его выкладывал, снят, но файл правили — оставлен как есть")
            elif cur is not None:
                (backup / rel).parent.mkdir(parents=True, exist_ok=True)
                (backup / rel).write_bytes(cur)
                if rel in names:
                    to.write_bytes(z.read(rel))
                    out(f"Данные снятого патча — снова как в сборке: {rel}")
                else:
                    to.unlink()
                    out(f"Файл снятого патча убран из сервера (копия — {backup / rel})")
            (home / ".data_new" / rel).unlink(missing_ok=True)
            del index[rel]
    temp = index_file.with_name("index-" + uuid.uuid4().hex + ".tmp")
    try:
        temp.write_text(json.dumps(index, ensure_ascii=False, sort_keys=True, indent=2) + "\n", encoding="utf-8")
        os.replace(temp, index_file)
    finally:
        temp.unlink(missing_ok=True)


FOLLOW_RE = re.compile(r"^((game|login)/data|db_installer/sql)/")


def _archive_data(archive: Path) -> dict[str, list[int]]:
    """Данные в архиве сборки: путь → CRC и размер, из оглавления."""
    if not zipfile.is_zipfile(archive):
        return {}
    with zipfile.ZipFile(archive) as z:
        return {i.filename: [i.CRC, i.file_size] for i in z.infolist() if FOLLOW_RE.match(i.filename) and not i.is_dir()}


def _deployed_data(base: Path, archive: Path) -> dict[str, list[int]]:
    """Из какого архива выложены данные сервера. Архив Ant сейчас перезапишет, поэтому список ложится рядом и живёт до
    конца выкладки: оборвётся между Ant и ней — повтор сравнит с тем, что в сервере на самом деле."""
    f = base / DEPLOYED
    try:
        return json.loads(f.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        data = _archive_data(archive)
    f.parent.mkdir(parents=True, exist_ok=True)
    tmp = f.with_suffix(".tmp")
    tmp.write_text(json.dumps(data), encoding="utf-8")
    os.replace(tmp, f)
    return data


DEPLOYED = ".data_base/deployed.json"


def follow_sources(cid: str, archive: Path, srv: Path, was: dict[str, list[int]], handled: set[str], out: Out = print) -> None:
    """Данные, которых не касаются ни патчи, ни модуль (handled — их выкладывают deploy_data_files и restore_dropped_data),
    но которые в новом архиве сборки другие, чем в прошлом (was): сменился закреплённый коммит Mobius, вернулся пропавший
    файл. Иначе скрипты старого коммита компилировались бы против нового ядра. Не правленое — обновляется, убранное
    в новом коммите — убирается, копии — в бэкап данных; правленое остаётся, новая версия — в .data_new."""
    if not was:  # прошлого архива не было: что в сервере правили, неизвестно
        return
    now = _archive_data(archive)
    before = {rel.lower(): rel for rel in was}
    skip = {rel.lower() for rel in handled}
    pending = paths.SERVERS / cid / ".data_new"
    backup = paths.BACKUPS / "data" / cid / datetime.now().strftime("%Y-%m-%d_%H-%M-%S_%f_sources")
    with zipfile.ZipFile(archive) as z:
        for rel in sorted(now):
            old = before.pop(rel.lower(), None)
            if old and old != rel and (srv / old).is_file():
                _recase(srv, old, rel)
            if rel.lower() in skip or (old and was[old] == now[rel]):
                continue
            cur, data = _bytes(srv / rel), z.read(rel)
            if cur == data:
                continue
            if cur is not None and [zlib.crc32(cur), len(cur)] != was.get(old):
                _put(pending / rel, data)
                out(f"{rel}: свои правки сохранены, новая версия сборки — {pending / rel}")
                continue
            if cur is not None:
                _put(backup / rel, cur)
            _put(srv / rel, data)
            out(f"Данные обновлены: {rel}")
    for key, rel in sorted(before.items()):
        cur = _bytes(srv / rel)
        if key in skip or cur is None:
            continue
        if [zlib.crc32(cur), len(cur)] != was[rel]:
            out(f"{rel}: в новых исходниках такого файла нет, но в сервере его правили — оставлен как есть")
            continue
        _put(backup / rel, cur)
        _put(srv / rel, None)
        out(f"Файла больше нет в исходниках, убран из сервера (копия — {backup / rel})")


def server_build(p: dict, out: Out = print) -> None:
    """Исходники + модуль фантомов + патчи → Ant → jar-ы, данные и конфиги в развёрнутый сервер (или распаковка целиком)."""
    p = catalog.base_profile(p)  # миры (worlds.py) своей сборки не имеют: собирается общая, миры догоняют её при запуске
    if busy := [q["id"] for q in catalog.same_build(p) if q["id"] != p["id"] and (servers.part_process(q, "game") or servers.part_process(q, "login"))]:
        raise RuntimeError(f"На этой сборке работает мир {busy[0]}. Сначала останови его.")
    cid = p["id"]
    base = paths.SERVERS / cid
    src = source_dir(cid)
    patches = chronicle_patches(cid)
    module = lay_tree(p, src, base, patches, out)

    archive = base / "build" / f"{src.name}.zip"
    prev = zip_configs(archive)  # прошлый архив Ant перезапишет — его конфиги нужны выкладке
    # Данные из патчей и модуля; их байты в прошлом архиве — база для deploy_data_files, пока нет индекса .data_base.
    touched = {rel[5:] for patch in patches for rel in patch_files(patch) if rel.startswith("dist/")}
    touched |= {key[5:] for key in module if key.startswith("dist/")}
    prev_data = prev_data_shas(archive, touched)
    srv = base / "server"
    index = base / ".data_base" / "index.json"
    handled = {rel for rel in touched if rel.startswith(("game/data/", "login/data/"))} | (set(json.loads(index.read_text(encoding="utf-8"))) if index.is_file() else set())
    was = _deployed_data(base, archive) if srv.is_dir() else {}
    if was:
        # Прошлая выкладка оборвалась после Ant: архив уже новый и о том, что лежит в сервере, не говорит.
        built = _archive_data(archive)
        prev_data = {rel: sha for rel, sha in prev_data.items() if built.get(rel) == was.get(rel)}
    ant(src, base / "build.log")
    if not srv.is_dir():
        (base / DEPLOYED).unlink(missing_ok=True)
        tmp = _staging(srv)
        with zipfile.ZipFile(archive) as z:
            z.extractall(tmp)
        _publish(tmp, srv)
        deploy_configs(cid, archive, srv, patches, out=out)  # всё уже как в архиве — только запись о выкладке
        record_patches(base, patches)
        out(f"Сборка готова и распакована в {srv}; дальше — настройка (server_setup)")
        return

    with zipfile.ZipFile(archive) as z:
        jars = [n for n in z.namelist() if n.startswith("libs/") and n.endswith(".jar")]
        for name in jars:
            (srv / "libs" / Path(name).name).write_bytes(z.read(name))
    out(f"Сборка готова, jar-ы обновлены в {srv / 'libs'} ({len(jars)})")

    # Данные из патчей и модуля Ant кладёт только в архив — копируем в развёрнутый сервер; конфиги — deploy_configs.
    deploy_data_files(cid, src, srv, touched, out, prev_data, was)
    restore_dropped_data(cid, archive, srv, touched, out)
    follow_sources(cid, archive, srv, was, handled, out)
    (base / DEPLOYED).unlink(missing_ok=True)
    deploy_configs(cid, archive, srv, patches, prev, out)
    record_patches(base, patches)


# ---------- База ----------

PASSWORD_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"


def _edit_lines(path: Path, pattern: str, repl) -> None:
    """Регуляркой по строкам, с сохранением кодировки байтов и переводов строк файла."""
    data = path.read_bytes().decode("utf-8", errors="surrogateescape")
    path.write_bytes(re.sub(pattern, repl, data, flags=re.MULTILINE).encode("utf-8", errors="surrogateescape"))


def db_init(out: Out = print) -> None:
    """Однократно: данные MariaDB в data/mariadb, пароль root — случайный, в data/client.cnf; слушает только 127.0.0.1."""
    if paths.DB_DIR.exists():
        raise RuntimeError(f"Уже инициализировано: {paths.DB_DIR}")
    paths.DATA.mkdir(parents=True, exist_ok=True)
    password = "".join(secrets.choice(PASSWORD_CHARS) for _ in range(24))
    # Пароль не в командной строке (аудит 2026-11-09): её видит любой процесс, а файла опций mariadb-install-db
    # не читает («unknown variable 'defaults-file'») — ставим без пароля и задаём его SQL-ом через stdin (_root_password).
    r = subprocess.run([str(paths.MARIA_BIN / "mariadb-install-db.exe"), f"--datadir={paths.DB_DIR}", "--port=3306"],
                       capture_output=True, creationflags=subprocess.CREATE_NO_WINDOW)
    if r.returncode:
        raise RuntimeError(f"mariadb-install-db завершился с кодом {r.returncode}: {r.stderr.decode('utf-8', 'replace')[-500:]}")
    _edit_lines(paths.DB_DIR / "my.ini", r"^\[mysqld\][ \t]*(\r?\n)",
                r"[mysqld]\1bind-address=127.0.0.1\1character-set-server=utf8mb4\1collation-server=utf8mb4_unicode_ci\1")
    try:
        _root_password(password)
    except Exception:
        shutil.rmtree(paths.DB_DIR, ignore_errors=True)  # создана этим же вызовом; root без пароля оставлять нельзя
        raise
    paths.CLIENT_CNF.write_text(f"[client]\nhost=127.0.0.1\nport=3306\nuser=root\npassword={password}\n", encoding="utf-8")
    out(f"Готово: {paths.DB_DIR}")


def _root_password(password: str) -> None:
    """Пароль всем root-учёткам свежей базы (localhost, 127.0.0.1, ::1, имя ПК — как делает mariadb-install-db --password).
    Сервер поднимается без сети, только на именованном канале со случайным именем; пароль идёт в stdin клиента."""
    pipe = f"l2hub_init_{uuid.uuid4().hex[:12]}"
    nw = subprocess.CREATE_NO_WINDOW
    srv = subprocess.Popen([str(paths.MARIA_BIN / "mariadbd.exe"), f"--defaults-file={paths.DB_DIR / 'my.ini'}", "--skip-networking",
                            "--enable-named-pipe", f"--socket={pipe}"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=nw)
    client = [str(paths.MARIA_BIN / "mariadb.exe"), "--no-defaults", "--protocol=pipe", f"--socket={pipe}", "-u", "root", "-N", "-B"]
    try:
        hosts, deadline = None, time.monotonic() + 180  # первый старт из свежей папки бывает около минуты (проверка 2026-11-09)
        while time.monotonic() < deadline:
            r = subprocess.run([*client, "-e", "SELECT host FROM mysql.global_priv WHERE user = 'root'"], capture_output=True, creationflags=nw)
            if r.returncode == 0:
                hosts = [h for h in r.stdout.decode("utf-8", "replace").split("\n") if h.strip()]
                break
            if srv.poll() is not None:
                break
            time.sleep(0.5)
        if not hosts:
            raise RuntimeError("Свежая MariaDB не ответила: пароль root не задан")
        sql = "".join(f"ALTER USER 'root'@'{h.strip().replace(chr(39), chr(39) * 2)}' IDENTIFIED BY '{password}';\n" for h in hosts)
        r = subprocess.run(client, input=(sql + "FLUSH PRIVILEGES;\nSHUTDOWN;\n").encode("utf-8"), capture_output=True, creationflags=nw)
        if r.returncode:
            raise RuntimeError(f"Не удалось задать пароль root: код {r.returncode}")  # stderr не печатаем: в нём может быть SQL с паролем
        srv.wait(60)
    finally:
        if srv.poll() is None:
            srv.kill()
            srv.wait(30)


def db_password() -> str:
    for line in paths.CLIENT_CNF.read_text(encoding="utf-8-sig").splitlines():
        if line.startswith("password="):
            return line[len("password="):]
    raise RuntimeError(f"Нет пароля в {paths.CLIENT_CNF}")


def _mysql(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run([str(paths.MARIA_BIN / "mariadb.exe"), f"--defaults-extra-file={paths.CLIENT_CNF}", *args],
                          capture_output=True, creationflags=subprocess.CREATE_NO_WINDOW)


# Таблица-отметка «база ещё заливается» (аудит 2026-11-09): живёт от CREATE DATABASE до последнего SQL установщика.
# Оборвалась заливка — отметка осталась, и повтор установки льёт базу заново, а не принимает недолитую за готовую.
# Существующая база без отметки — мир (например, оставленный при удалении хроники): её по-прежнему не трогаем.
FILLING = "_l2hub_filling"
# Без него клиент MariaDB на ошибке внутри `source файл` пишет её в stderr, идёт дальше и выходит с кодом 0 (по умолчанию
# abort-source-on-error FALSE): битый SQL установщика давал базу без части таблиц, а заливка считалась удачной (аудит 2026-11-09).
SOURCE_ABORT = ("--abort-source-on-error",)
# Кодировка и сортировка новой базы хроники: установка (_create_filling) и откат в базу, которой в нашей MariaDB нет (backups.restore).
DB_CHARSET = "DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"


def _query(sql: str) -> list[str]:
    r = _mysql("-N", "-B", "-e", sql)
    if r.returncode:
        raise RuntimeError(f"MariaDB: {r.stderr.decode('utf-8', 'replace')[-300:]}")
    return [x for x in r.stdout.decode("utf-8", "replace").split("\n") if x.strip()]


def database_exists(db: str) -> bool:
    """База db есть на сервере, куда смотрит data\\client.cnf (наша MariaDB, 127.0.0.1:3306)."""
    name = db.replace("'", "''")
    return bool(_query(f"SELECT SCHEMA_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = '{name}'"))


def create_database(db: str) -> None:
    """Пустая база db с кодировкой и сортировкой новой базы хроники (как у заливки установщика, _create_filling)."""
    r = _mysql("-e", f"CREATE DATABASE IF NOT EXISTS `{db}` {DB_CHARSET}")
    if r.returncode:
        raise RuntimeError(f"Не удалось создать базу {db}: {r.stderr.decode('utf-8', 'replace')}")


def _db_state(db: str) -> str:
    """none — базы нет; partial — недолита (отметка заливки или ни одной таблицы); ready — готова."""
    name = db.replace("'", "''")
    if not database_exists(db):
        return "none"
    tables = {t.strip() for t in _query(f"SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = '{name}'")}
    return "partial" if not tables or FILLING in tables else "ready"


def _alive(db: str, files: list[Path], out: Out) -> bool:
    """Отметка заливки могла попасть в бэкап живого мира и вернуться с ним (до 1.8.6). Персонажей в недолитой базе не бывает: есть они и все
    таблицы установщика — мир цел, отметка снимается, базу не сносим."""
    from . import wipe  # wipe импортирует builder
    tables = {t.strip().lower() for t in _query(f"SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = '{db}'")}
    if "characters" not in tables or not _query(f"SELECT 1 FROM `{db}`.`characters` LIMIT 1"):
        return False
    lost = {m[1].lower() for f in files for m in wipe.CREATE_RE.finditer(f.read_text(encoding="utf-8", errors="replace"))} - tables
    if lost:
        raise RuntimeError(f"База {db} помечена как недолитая, но в ней есть персонажи: не трогаю. Не хватает таблиц: {', '.join(sorted(lost)[:10])}.")
    _filled(db)
    out(f"База {db}: мир на месте, старая отметка заливки снята")
    return True


def _drop_partial(db: str, out: Out) -> None:
    out(f"База {db} залита не до конца (прошлая заливка оборвалась) — заливаю заново")
    r = _mysql("-e", f"DROP DATABASE `{db}`")
    if r.returncode:
        raise RuntimeError(f"Не удалось убрать недолитую базу {db}: {r.stderr.decode('utf-8', 'replace')}")


def _create_filling(db: str) -> None:
    r = _mysql("-e", f"CREATE DATABASE `{db}` {DB_CHARSET}; "
                     f"CREATE TABLE `{db}`.`{FILLING}` (started DATETIME NOT NULL); INSERT INTO `{db}`.`{FILLING}` VALUES (NOW())")
    if r.returncode:
        raise RuntimeError(f"Не удалось создать базу {db}: {r.stderr.decode('utf-8', 'replace')}")


def _filled(db: str) -> None:
    r = _mysql("-e", f"DROP TABLE `{db}`.`{FILLING}`")
    if r.returncode:
        raise RuntimeError(f"База {db} залита, но отметка заливки не снялась: {r.stderr.decode('utf-8', 'replace')}")


IPCONFIG_LOCAL = """<?xml version="1.0" encoding="UTF-8"?>
<!-- L2Hub, локальный режим: клиентам отдаётся только 127.0.0.1. Вторая подсеть — тоже на 127.0.0.1: гейм C1 (Mobius
     C1_HarbingersOfWar, AuthRequest) берёт третий адрес списка и без неё падает при регистрации на логине. -->
<gameserver address="127.0.0.1" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:noNamespaceSchemaLocation="../data/xsd/ipconfig.xsd">
\t<define subnet="127.0.0.0/8" address="127.0.0.1" />
\t<define subnet="169.254.0.0/16" address="127.0.0.1" />
</gameserver>
"""


# ---------- Своя сборка-комбайн (bundles.json) ----------

def detect_bundle(folder: str | Path) -> tuple[str, Path] | None:
    """Вид сборки-комбайна и её папка server. Указать можно саму сборку, её server или папку раздачи на уровень выше
    (у La2offline — «La2offline 4\\server» рядом с архивами и La2system): ищем файлы detect каждого вида."""
    base = Path(folder)
    subs = [x for d in sorted(base.iterdir()) if d.is_dir() for x in (d, d / "server")] if base.is_dir() else []
    for root in (base, base / "server", *subs):
        for kid, k in servers.bundle_kinds().items():
            if all((root / f).is_file() for f in k["detect"]):
                return kid, root
    return None


def jar_java(jar: Path) -> int | None:
    """Какая Java нужна jar-у: версия байткода первого класса (major 52 — Java 8, 65 — Java 21, 71 — Java 27)."""
    try:
        with zipfile.ZipFile(jar) as z:
            name = next((n for n in z.namelist() if n.endswith(".class")), None)
            if not name:
                return None
            head = z.read(name)[:8]
    except (OSError, zipfile.BadZipFile):
        return None
    return int.from_bytes(head[6:8], "big") - 44 if head[:4] == b"\xca\xfe\xba\xbe" else None


def runtime_java() -> int | None:
    """Major-версия нашей JDK из runtime/jdk-*/release (JAVA_VERSION="27")."""
    release = paths.JAVA.parents[1] / "release"
    m = re.search(r'^JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8", errors="replace"), re.MULTILINE) if release.is_file() else None
    m = m or re.search(r"(\d+)$", paths.JAVA.parents[1].name)  # ещё не скачана — та, что поставит мастер (jdk-27)
    return int(m[1]) if m else None


def _prop(path: Path, key: str) -> str | None:
    m = re.search(rf"^\s*{re.escape(key)}\s*=[ \t]*(.*?)\s*$", path.read_text(encoding="utf-8", errors="replace"), re.MULTILINE)
    return m[1] if m else None


def import_bundle(cid: str, folder: str | Path, out: Out = print) -> dict:
    """Копия server сборки в servers/<id>/server (оригинал не трогаем), локальный режим по описанию вида (у La2offline —
    логин и гейм только на 127.0.0.1, телнет выключен, как у автора 2026-10-18) и профиль: имя базы и порты — из
    конфигов самой сборки (ключи read вида), остальное — из вида."""
    found = detect_bundle(folder)
    if not found:
        raise RuntimeError(f"В {folder} нет сборки, которую L2Hub знает (bundles.json)")
    kid, src = found
    kind = servers.bundle_kinds()[kid]
    dst = paths.SERVERS / cid / "server"
    if dst.exists():
        raise RuntimeError(f"Сервер уже есть: {dst}")
    out(f"Копирую сервер сборки ({kind['title']}): файлов {sum(1 for f in src.rglob('*') if f.is_file())}…")
    tmp = _staging(dst)
    shutil.copytree(src, tmp, dirs_exist_ok=True)
    for old, new in kind.get("rename", {}).items():
        # Части у L2Hub — папки game и login (у Lisvus гейм — gameserver): пути внутри части относительные, rename их не ломает.
        if (tmp / old).is_dir() and not (tmp / new).exists():
            (tmp / old).rename(tmp / new)
    _publish(tmp, dst)
    if kind.get("runtime") == "ours" and kind.get("setup") != "mobius":
        # Вид на нашей Java и MariaDB по правилам (Lisvus): своя база l2hub_<id>, настройка — setup_rules.
        proto = _prop(dst / kind["protocol"][0], kind["protocol"][1]) if kind.get("protocol") else None
        out(f"Сборка скопирована: {dst}")
        return {"id": cid, "type": "bundle", "bundle": kid, "build": kind["title"].split(" — ")[0], "server": f"servers/{cid}/server",
                "database": f"l2hub_{cid}", "ports": {"db": 3306, **kind["ports"]},
                "client": {"path": "", "exe": kind.get("client", {}).get("exe", "system\\L2.exe"), "system": "",
                           "protocol": int(proto) if proto and proto.isdigit() else None},
                "source": {"imported": str(src), "kind": kid, "java": jar_java(src / kind["jar"]) if kind.get("jar") else None}}
    if kind.get("runtime") == "ours":
        # Сборка на нашей Java и MariaDB (семейство Mobius): дальше — как свежая сборка из исходников (server_setup).
        m = re.search(r"^\s*AllowedProtocolRevisions\s*=\s*(\d+)", (dst / "game" / "config" / "Server.ini").read_text(encoding="utf-8", errors="replace"), re.MULTILINE)
        out(f"Сборка скопирована: {dst}")
        return {"id": cid, "type": "mobius", "build": src.parent.name if src.name.lower() == "server" else src.name,
                "server": f"servers/{cid}/server", "database": database_name(cid), "ports": {"db": 3306, "login": 2106, "game": 7777},
                "client": {"path": "", "exe": "system\\L2.exe", "system": "", "protocol": int(m[1]) if m else None},
                "source": {"imported": str(src), "kind": kid, "java": jar_java(src / kind["jar"]) if kind.get("jar") else None}}
    for rel, key, value in kind.get("local", []):
        if (dst / rel).is_file():
            _edit_lines(dst / rel, rf"^(\s*{key}\s*=)[^\r\n]*", rf"\g<1> {value}")
    read = {k: _prop(dst / f, key) for k, (f, key) in kind.get("read", {}).items() if (dst / f).is_file()}
    url = re.search(r"//[^/:]+(?::(\d+))?/([^?\s]+)", read.get("url") or "")
    ports = {"db": int(url[1]) if url and url[1] else kind["db"]["port"],
             "login": int(read["login"]) if (read.get("login") or "").isdigit() else kind["ports"]["login"],
             "game": int(read["game"]) if (read.get("game") or "").isdigit() else kind["ports"]["game"]}
    out(f"Сборка подключена: {dst}")
    return {"id": cid, "type": "bundle", "bundle": kid, "build": kind["title"].split(" — ")[0], "server": f"servers/{cid}/server",
            "database": url[2] if url else cid, "ports": ports, "accessLevels": kind.get("accessLevels", {}),
            "client": {"path": "", "exe": kind.get("client", {}).get("exe", "system\\L2.exe"), "system": ""},
            "source": {"imported": str(src), "kind": kid}}


def set_key(path: Path, key: str, value: str) -> None:
    """Значение ключа «Ключ = значение» в конфиге — с сохранением кодировки и переводов строк файла."""
    _edit_lines(path, rf"^(\s*{re.escape(key)}\s*=)[^\r\n]*", lambda m: f"{m[1]} {value}")


def setup_rules(p: dict, out: Out = print) -> None:
    """Настройка сборки на нашей MariaDB по описанию вида (bundles.json, ключ database): база (только если её ещё
    нет — часть SQL сборок делает DROP TABLE), все *.sql из папки sql по имени, адрес базы, логин и пароль в конфигах
    частей, ключи локального режима (local)."""
    kind = servers.bundle(p)
    spec = kind["database"]
    srv = catalog.server_dir(p)
    db = p["database"]
    if not servers.port_open(3306):
        raise RuntimeError("MariaDB не запущена")
    servers.require_our_db()  # как в server_setup: в чужую базу не заливаем и конфиги сборки на неё не настраиваем
    state = _db_state(db)
    files = sorted((srv / spec["sql"]).glob("*.sql"), key=lambda f: f.name)
    if state == "ready" or (state == "partial" and _alive(db, files, out)):
        out(f"База {db} уже есть — заливку пропускаю")
    else:
        if state == "partial":
            _drop_partial(db, out)
        _create_filling(db)
        for sql in files:
            r = _mysql(*SOURCE_ABORT, db, "-e", f"source {sql.as_posix()}")
            if r.returncode:
                raise RuntimeError(f"Ошибка в {spec['sql']}/{sql.name}: {r.stderr.decode('utf-8', 'replace')[-500:]}")
        _filled(db)
        out(f"База {db}: залито файлов — {len(files)}")
    keys = spec["keys"]
    url, password = spec["url"].replace("{db}", db), db_password()
    for rel in spec["files"]:
        cfg = srv / rel
        _edit_lines(cfg, rf"^(\s*{keys['url']}\s*=)[^\r\n]*", lambda _m: f"{_m[1]} {url}")
        _edit_lines(cfg, rf"^(\s*{keys['user']}\s*=)[^\r\n]*", r"\g<1> root")
        _edit_lines(cfg, rf"^(\s*{keys['password']}\s*=)[^\r\n]*", lambda _m: f"{_m[1]} {password}")
    for rel, key, value in kind.get("local", []):
        if (srv / rel).is_file():
            _edit_lines(srv / rel, rf"^(\s*{key}\s*=)[^\r\n]*", rf"\g<1> {value}")
    out(f"Сборка {p['id']} настроена: база {db}, локальный режим")


def database_name(cid: str) -> str:
    """Имя базы из Database.ini логина развёрнутого сервера."""
    ini = paths.SERVERS / cid / "server" / "login" / "config" / "Database.ini"
    m = re.search(r"^\s*URL\s*=\s*jdbc:mysql://[^/]+/([^?\s]+)", ini.read_text(encoding="utf-8", errors="replace"), re.MULTILINE)
    if not m:
        raise RuntimeError(f"Не нашёл имя базы в {ini}")
    return m[1]


def rename_database(cid: str, new: str, out: Out = print) -> None:
    """Своё имя базы в Database.ini логина и гейма: у разных сборок Mobius оно бывает одинаковым (Classic, Essence),
    а заливать SQL в чужую базу нельзя — server_setup её пропустит как «уже есть»."""
    old = database_name(cid)
    for part in ("login", "game"):
        _edit_lines(paths.SERVERS / cid / "server" / part / "config" / "Database.ini",
                    rf"^(\s*URL\s*=\s*jdbc:mysql://[^/]+/){re.escape(old)}(?=[?\s]|$)", rf"\g<1>{new}")
    out(f"База {old} уже занята другой хроникой — у этой своя: {new}")


def generic_profile(cid: str, build: str, pin: dict) -> dict:
    """Профиль хроники Mobius вне плана — без шаблона: из развёрнутого сервера. Клиент указывается после установки;
    протокол — первый из AllowedProtocolRevisions гейма (его ждёт сервер)."""
    srv = paths.SERVERS / cid / "server"
    text = (srv / "game" / "config" / "Server.ini").read_text(encoding="utf-8", errors="replace")
    m = re.search(r"^\s*AllowedProtocolRevisions\s*=\s*(\d+)", text, re.MULTILINE)
    return {"id": cid, "type": "mobius", "build": build, "server": f"servers/{cid}/server", "database": database_name(cid),
            "ports": {"db": 3306, "login": 2106, "game": 7777},
            "client": {"path": "", "exe": "system\\L2.exe", "system": "", "protocol": int(m[1]) if m else None},
            "source": {"commit": pin["commit"], "date": pin["date"], "mods": False}}


def fill_database(p: dict, srv: Path, db: str, out: Out = print) -> None:
    """Новая база хроники: CREATE DATABASE и SQL установщика сборки (логин, потом гейм), умолчания нового мира под машину.
    Базы db быть не должно: её создаёт установка (server_setup) и переустановка базы (space.reinstall_db)."""
    _create_filling(db)
    count = 0
    for part in ("login", "game"):
        for sql in sorted((srv / "db_installer" / "sql" / part).glob("*.sql"), key=lambda f: f.name):
            r = _mysql(*SOURCE_ABORT, db, "-e", f"source {sql.as_posix()}")
            if r.returncode:
                raise RuntimeError(f"Ошибка в {part}\\{sql.name}: {r.stderr.decode('utf-8', 'replace')[-500:]}")
            count += 1
    _filled(db)
    out(f"База {db}: залито файлов — {count}")
    # Установка из окна зовёт server_setup с профилем без "server" (профиль пишется последним шагом) — папка сервера здесь srv.
    machine.fresh_default({**p, "server": p.get("server") or str(srv)}, out)


def kept_world_files(cid: str) -> Path:
    """Файлы мира из папки сервера, отложенные при удалении хроники без базы (space.remove): мир ждёт новой установки."""
    return paths.BACKUPS / "world_files" / cid


def _return_world_files(cid: str, srv: Path, alive: bool, out: Out) -> None:
    """База на месте — мир прежний, его файлы возвращаются. Базы нет — мир новый: старые файлы ему не нужны. Папка уходит в Корзину сразу,
    иначе повторная настройка вернула бы летопись прежнего мира в уже вайпнутый."""
    from . import backups  # backups импортирует builder
    kept = kept_world_files(cid)
    if not kept.is_dir():
        return
    count = 0
    for f in sorted(x for x in kept.rglob("*") if x.is_file()) if alive else ():
        to = srv / f.relative_to(kept)
        if not to.exists():
            to.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(f, to)
            count += 1
    if count:
        out(f"Файлы прежнего мира возвращены: {count}")
    backups.to_recycle_bin(kept)


def server_setup(p: dict, out: Out = print) -> None:
    """База и SQL установщика (только если базы ещё нет), доступ к базе, локальный режим и запуск без GUI.
    Повторно — безопасно: существующая база не трогается, конфиги перезаписываются."""
    srv = paths.SERVERS / p["id"] / "server"
    if not srv.is_dir():
        raise RuntimeError(f"Нет распакованной сборки: {srv}")
    if not servers.port_open(3306):
        raise RuntimeError("MariaDB не запущена")
    servers.require_our_db()  # чужая база на порту 3306 — не заливаем в неё базу хроники и не прописываем её серверу
    db_configs = [srv / "login" / "config" / "Database.ini", srv / "game" / "config" / "Database.ini"]
    m = re.search(r"^\s*URL\s*=\s*jdbc:mysql://[^/]+/([^?\s]+)", db_configs[0].read_text(encoding="utf-8", errors="replace"), re.MULTILINE)
    if not m:
        raise RuntimeError(f"Не нашёл имя базы в {db_configs[0]}")
    db = m[1]
    state = _db_state(db)
    if state == "ready" or (state == "partial" and _alive(db, sorted((srv / "db_installer" / "sql").glob("*/*.sql")), out)):
        out(f"База {db} уже есть — заливку пропускаю")  # часть SQL установщика делает DROP TABLE
        _return_world_files(p["id"], srv, True, out)
    else:
        if state == "partial":
            _drop_partial(db, out)
        _return_world_files(p["id"], srv, False, out)
        fill_database(p, srv, db, out)

    # Доступ к базе: 127.0.0.1 вместо localhost (MariaDB слушает только IPv4) и пароль из data/client.cnf.
    password = db_password()
    for cfg in db_configs:
        _edit_lines(cfg, r"^(\s*URL\s*=\s*jdbc:mysql://)localhost/", r"\g<1>127.0.0.1/")
        _edit_lines(cfg, r"^(\s*Password\s*=)[^\r\n]*", lambda _m: _m[1] + " " + password)
    # Локальный режим и запуск без GUI.
    for part, file, key, value in (("login", "Server.ini", "LoginserverHostname", "127.0.0.1"),
                                   ("game", "Server.ini", "GameserverHostname", "127.0.0.1"),
                                   ("login", "Interface.ini", "EnableGUI", "False"),
                                   ("game", "Interface.ini", "EnableGUI", "False")):
        _edit_lines(srv / part / "config" / file, rf"^(\s*{key}\s*=)[^\r\n]*", rf"\g<1> {value}")
    # Адреса для клиентов: с ipconfig.xml сервер не ходит за внешним IP на checkip.amazonaws.com.
    (srv / "game" / "config" / "ipconfig.xml").write_text(IPCONFIG_LOCAL, encoding="utf-8")
    out(f"Сборка {p['id']} настроена")
