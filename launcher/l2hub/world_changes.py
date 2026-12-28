# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запись подтверждённого черновика High Five и восстановление оригиналов.

Конструктор и страница «Пресеты» пишут в один журнал last.json: сверху последнее применение, под ним в previous — прежние.
Откат снимает их по одному, пока файлы те же, что записал лаунчер.

Пути задаёт только каталог. От окна приходят значения полей и номер сравнения.
Подготовка и подтверждение идут под общим замком конфигов и запуска (Api).
"""

import hashlib
import json
import math
import os
import re
import secrets
from dataclasses import dataclass
from datetime import datetime
from xml.etree import ElementTree

from . import catalog, configs, live_presets, modes, paths, servers, world_recipes, world_temper

STALE = "Файлы или состав настроек изменились. Обнови сравнение."
KEEP = 20  # столько последних применений можно откатить по очереди, копии файлов остаются все
LIVE_FILE = "PhantomHunters.ini"  # сервер перечитывает его на ходу: пресеты поведения меняются и при запущенном мире
DAMAGED = "Не удалось проверить журнал или резервную копию конструктора. Запись отменена."


def _hash(raw: bytes) -> str:
    return hashlib.sha256(raw).hexdigest()


def _encode(data) -> bytes:
    return json.dumps(data, sort_keys=True, ensure_ascii=False, allow_nan=False).encode("utf-8")


def _root(p):
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", p["id"]):
        raise ValueError(DAMAGED)
    return paths.BACKUPS / "config" / p["id"] / "world"


def _files(p, data):
    server = catalog.server_dir(p)
    allowed = {}
    for name in {f["file"] for f in data["fields"].values()} | {modes.DYNAMIC_EXP_FILE, *world_temper.FILES}:
        try:
            path = configs._locate(server, "game", name)
        except FileNotFoundError:
            continue
        rel = path.relative_to(server)
        if path.resolve() != server.resolve() / rel:
            raise ValueError(DAMAGED)
        allowed[rel.as_posix()] = path
    return allowed


def _validate(p, j):
    if (not isinstance(j, dict) or j.get("profile") != p["id"]
            or j.get("phase") not in ("ready", "pending", "restored", "forgotten")
            or not isinstance(j.get("id"), str) or not re.fullmatch(r"[0-9]{8}-[0-9]{6}-[0-9a-f]{16}", j["id"])
            or not isinstance(j.get("files"), dict) or not j["files"]):
        raise ValueError(DAMAGED)
    try:
        datetime.strptime(j["id"][:15], "%Y%m%d-%H%M%S")
    except ValueError as exc:
        raise ValueError(DAMAGED) from exc
    if j.get("server") != _hash(os.fsencode(catalog.server_dir(p).resolve())):
        raise ValueError("Журнал относится к другой папке сервера.")
    return j


def _journal(p):
    path = _root(p) / "last.json"
    if path.is_symlink():
        raise ValueError(DAMAGED)
    try:
        raw = path.read_bytes()
    except FileNotFoundError:
        return None
    try:
        j = json.loads(raw)
        _encode(j)  # Отсекаем NaN и повреждённые Unicode-строки до расчёта ревизии.
    except (ValueError, RecursionError) as exc:
        raise ValueError(DAMAGED) from exc
    return _validate(p, j)


def _record(p, journal, phase):
    path = _root(p) / "last.json"
    if path.is_symlink():
        raise ValueError(DAMAGED)
    record = dict(journal, phase=phase)
    if phase in ("restored", "forgotten"):
        record.pop("previous", None)
    configs._replace_config(path, _encode(record), create=True)


def _finish_recovery(p, journal, allowed, *, forget=False):
    # После прерванного применения остаётся прежняя точка отката.
    previous = journal.get("previous")
    if isinstance(previous, dict) and previous.get("phase") == "ready":
        try:
            _validate(p, previous)
            # После «Забыть» файлы могли остаться в смешанном состоянии.
            # Возвращаем только точку с целыми копиями и совпадающими файлами.
            _originals(p, previous, allowed)
        except (ValueError, OSError):
            pass
        else:
            _record(p, previous, "ready")
            return
    _record(p, journal, "forgotten" if forget else "restored")


def start_blocker(p):
    if (p.get("chronicle") or p.get("id")) != "ct26_highfive" or modes.supported(p):
        return None
    try:
        journal = _journal(p)
    except (ValueError, OSError, KeyError):
        return None  # Для чужой или повреждённой записи недоступен только откат.
    if journal and journal["phase"] == "pending":
        return "Запись настроек мира прервалась. Открой «Настройки сервера» → «Конструктор мира» и заверши восстановление или забудь применение."
    return None


def _rollback_info(p, data, allowed, files):
    root = _root(p)
    path = root / "last.json"
    if root.is_dir():
        data["backupRoot"] = str(root)
    try:
        journal = _journal(p)
    except (ValueError, OSError) as exc:
        data["rollbackError"] = (str(exc) if isinstance(exc, ValueError) and str(exc) != DAMAGED
                                 else "Не удалось прочитать журнал конструктора.")
        data["journalPath"] = str(path)
        data["backupPath"] = str(root)
        try:
            return _hash(path.read_bytes()) if not path.is_symlink() else None
        except OSError:
            return None
    if not journal or journal["phase"] in ("restored", "forgotten"):
        return journal
    when = datetime.strptime(journal["id"][:15], "%Y%m%d-%H%M%S")
    data["journalPath"] = str(path)
    data["backupPath"] = str(root / journal["id"])
    pending = journal["phase"] == "pending"
    info = {"id": journal["id"], "when": when.strftime("%d.%m.%Y %H:%M:%S"), "pending": pending,
            "source": journal["source"] if journal.get("source") in ("live", "temper") else "builder", "steps": _steps(journal, files)}
    if pending:
        states = {}
        for rel, checks in journal["files"].items():
            current = files.get(rel)
            checks = checks if isinstance(checks, dict) else {}
            states[rel] = ("missing" if not current else "original" if current == checks.get("before")
                           else "applied" if current == checks.get("after") else "changed")
        info["states"] = states
    try:
        _originals(p, journal, allowed)
    except (ValueError, OSError) as exc:
        data["rollbackError"] = str(exc) if isinstance(exc, ValueError) else "Не удалось прочитать файлы для отката."
    data["rollback"] = info
    return journal


def _steps(journal, files):
    """Сколько применений подряд можно откатить: файлы после отката каждого должны совпасть с записью предыдущего."""
    state, count = dict(files), 0
    while isinstance(journal, dict) and isinstance(journal.get("files"), dict):
        checks = journal["files"]
        if not all(isinstance(c, dict) and rel in state and state[rel] == c.get("after") for rel, c in checks.items()):
            break
        state.update({rel: c.get("before") for rel, c in checks.items()})
        count += 1
        journal = journal.get("previous")
    return count


def annotate(p, data):
    """Проверяем откат отдельно. Проблемы старой копии не мешают новому применению."""
    try:
        allowed = _files(p, data)
        files = {rel: _hash(path.read_bytes()) for rel, path in allowed.items()}
        journal = _rollback_info(p, data, allowed, files)
        stamp = [str(catalog.server_dir(p).resolve()), files, journal, data.get("rollbackError"), data["fields"],
                 data["scenarios"], data["customPrices"], data["dynamicExp"]]
        data["revision"] = _hash(_encode(stamp))
    except (ValueError, OSError):
        data["blocked"] = DAMAGED


def _check_stopped(p):
    if servers.part_process(p, "game"):
        raise ValueError("Сначала останови игровой сервер. Черновик можно сохранить отдельно.")


def _is_live(journal):
    """Применение пресета поведения: только файл, который работающий сервер перечитает сам. «Нрав мира» пишет и другие, но они ждут запуска и работающему не мешают."""
    if journal.get("source") == "temper":
        return True
    return (journal.get("source") == "live" and isinstance(journal.get("files"), dict)
            and all(rel.rsplit("/", 1)[-1] == LIVE_FILE for rel in journal["files"]))


def _snapshot(p, revision, live=False):
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or modes.supported(p):
        raise ValueError("Конструктор доступен только для High Five.")
    if not live:
        _check_stopped(p)
    switches = modes.switches(p)
    state = {"ok": True, "switches": switches, "rates": modes.rates_now(p),
             "livePresets": live_presets.describe(p, switches)}
    data = world_recipes.describe(p, state)
    if not data:
        raise ValueError(STALE)
    annotate(p, data)
    if data.get("blocked"):
        raise ValueError(DAMAGED)
    if revision is not None and revision != data["revision"]:
        raise ValueError(STALE)
    return data, {s["id"]: s for s in switches}


def _number(field, v):
    """Число поля: рейт — 0,1–1000 с точностью до сотых, у поля со своими границами (темп мира) — они."""
    low, high, step = field.get("min", 0.1), field.get("max", 1000), field.get("step", 0.01)
    return low <= v <= high and abs(v / step - round(v / step)) <= 1e-5


def _delta(data, values):
    current = data["current"]
    if not isinstance(values, dict) or not current.keys() <= values.keys() <= current.keys() | set(data["mixed"]):
        raise ValueError(STALE)
    changes = []
    for k, v in values.items():
        # Рейт с разными значениями в группе: прежние — по ключам, новое — одно на всю группу.
        old = current[k] if k in current else data["fields"][k]["parts"]
        if isinstance(old, bool):
            if type(v) is not bool:
                raise ValueError("Недопустимое значение переключателя.")
        elif type(v) not in (int, float) or not math.isfinite(v) or (v != old and not _number(data["fields"][k], v)):
            f = data["fields"][k]
            raise ValueError(f"Введи целое число от {f['min']} до {f['max']}." if "min" in f
                             else "Введи число от 0,1 до 1000 с точностью до сотых.")
        if v != old:
            changes.append({"id": k, "before": old, "after": v})
    return changes


def _prepare(p, data, switches, changes):
    edits = []
    for change in changes:
        k, value = change["id"], change["after"]
        field = data["fields"][k]
        if k in switches:
            # У обычного режима есть побочный эффект — замена цен профессий.
            # В конструкторе подтверждаются только переключатели, расценки оставляем как есть.
            s = switches[k]
            edits.extend(modes._edits(p, {**s, "classPrices": None}, s["keys"], value))
            continue
        for key in field["parts"]:
            raw = str(value) if isinstance(value, bool) else f"{value:.2f}".rstrip("0").rstrip(".")
            if key == "DropAmountMultiplierByItemId (57)":
                was = field["parts"][key]
                key = "DropAmountMultiplierByItemId"
                old = world_recipes.item_rates(p, field["file"])
                if old is None or world_recipes._multiplier(old, True) != was:
                    raise ValueError(STALE)
                raw = modes._adena(old, raw)
            edits.append({"part": "game", "file": field["file"], "key": key, "value": raw})
    server = catalog.server_dir(p)
    planned = configs.plan_edits(server, edits)
    # Дубли строк в Java Properties и применение к первой из них расходятся.
    for path, (old, new) in planned.items():
        if path.suffix.lower() == ".xml":
            ElementTree.fromstring(new)
            continue
        for edit in edits:
            if edit["file"] != path.name:
                continue
            key = edit["key"]
            rows = re.findall(rf"(?m)^[ \t]*{re.escape(key)}[ \t]*=", old.decode("utf-8-sig", errors="replace"))
            if len(rows) != 1:
                raise ValueError(f"Неоднозначный ключ {key} в файле {path.name}.")
    return {path.relative_to(server).as_posix(): pair for path, pair in planned.items()}


@dataclass
class Plan:
    profile: str
    revision: str
    action: str
    changes: list
    files: dict[str, tuple[bytes, bytes]]
    token: str
    live: bool = False  # пресет поведения или его откат: останавливать игровой сервер не нужно
    edits: list | None = None  # «Нрав мира»: правки ключей напрямую, а не полей конструктора

    def summary(self):
        return {"token": self.token, "changes": self.changes, "files": list(self.files), "action": self.action}


def _originals(p, journal, allowed):
    """Сначала проверить все оригиналы и текущие файлы. Чужие правки не затирать."""
    folder = _root(p) / journal["id"]
    plan = {}
    for rel, checks in journal["files"].items():
        if (rel not in allowed or allowed[rel].name == modes.DYNAMIC_EXP_FILE
                or not isinstance(checks, dict) or (folder / rel).resolve() != _root(p).resolve() / journal["id"] / rel):
            raise ValueError(f"Нельзя восстановить файл {rel} из этого набора.")
        try:
            original = (folder / rel).read_bytes()
        except OSError as exc:
            raise ValueError(f"Копия файла {rel} отсутствует или недоступна.") from exc
        if _hash(original) != checks.get("before"):
            raise ValueError(f"Повреждена копия файла {rel}.")
        now = allowed[rel].read_bytes()
        if now == original and journal["phase"] == "pending":
            continue
        if _hash(now) != checks.get("after"):
            raise ValueError(f"Файл {rel} изменился после применения. Чужие правки сохранены.")
        plan[rel] = (now, original)
    return plan


def preview(p, revision, action, values):
    live = action == "restore" and _is_live(_journal(p) or {})
    data, switches = _snapshot(p, revision, live)
    rollback = data.get("rollback")
    if action == "forget" and rollback and rollback["pending"]:
        files, changes = {}, []
    elif action == "restore" and rollback:
        if data.get("rollbackError"):
            raise ValueError(data["rollbackError"])
        journal = _journal(p)
        files = _originals(p, journal, _files(p, data))
        changes = []
    elif action == "apply":
        if rollback and rollback["pending"]:
            raise ValueError("Сначала заверши восстановление после прерванной записи.")
        changes = _delta(data, values)
        if not changes:
            raise ValueError("Изменений нет.")
        files = _prepare(p, data, switches, changes)
    else:
        raise ValueError(STALE)
    return Plan(p["id"], revision, action, changes, files, secrets.token_hex(16), live)


def apply_live(p, delta):
    """Пресет страницы «Пресеты»: разницу уже подтвердили, запись и откат — те же, что у конструктора."""
    data, switches = _snapshot(p, None, live=True)
    if data.get("rollback", {}).get("pending"):
        raise ValueError("Сначала заверши восстановление после прерванной записи.")
    changes = [{"id": k, "before": data["current"][k], "after": on} for k, on in delta.items()]
    plan = Plan(p["id"], data["revision"], "apply", changes, _prepare(p, data, switches, changes), "", True)
    return commit(p, plan)


def _planned(p, edits):
    server = catalog.server_dir(p)
    return {path.relative_to(server).as_posix(): pair for path, pair in configs.plan_edits(server, edits).items()}


def apply_temper(p, edits):
    """«Нрав мира»: разницу подтвердили, ключи и значения берёт ядро (world_temper.py). Запись и откат — общие."""
    data, _ = _snapshot(p, None, live=True)
    if data.get("rollback", {}).get("pending"):
        raise ValueError("Сначала заверши восстановление после прерванной записи.")
    return commit(p, Plan(p["id"], data["revision"], "apply", [], _planned(p, edits), "", True, edits))


def _backup(p, plan):
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S-") + secrets.token_hex(8)
    folder = _root(p) / stamp
    folder.mkdir(parents=True)
    journal = {"profile": p["id"], "id": stamp, "source": "temper" if plan.edits else "live" if plan.live else "builder", "files": {},
               "server": _hash(os.fsencode(catalog.server_dir(p).resolve()))}
    for rel, (old, new) in plan.files.items():
        copy = folder / rel
        copy.parent.mkdir(parents=True, exist_ok=True)
        with copy.open("xb") as f:
            f.write(old)
            f.flush()
            os.fsync(f.fileno())
        if copy.read_bytes() != old:
            raise ValueError(DAMAGED)
        journal["files"][rel] = {"before": _hash(old), "after": _hash(new)}
    return journal


def _previous(journal):
    """Прежние применения под новым, самые старые сверх KEEP отбрасываются."""
    node = journal
    for _ in range(KEEP - 2):
        if not isinstance(node.get("previous"), dict):
            return journal
        node = node["previous"]
    node.pop("previous", None)
    return journal


def _write(files, allowed, attempted=None):
    for rel, (expected, target) in files.items():
        path = allowed[rel]
        if path.read_bytes() != expected:
            raise ValueError(STALE)
        if attempted is not None:
            attempted.add(rel)
        configs._replace_config(path, target)
    for rel, (_, target) in files.items():
        if allowed[rel].read_bytes() != target:
            raise OSError(f"Не удалось проверить запись {rel}.")


def _compensate(plan, allowed, attempted):
    """Вернуть свои замены по одной. Конфликт в одном файле не должен помешать остальным."""
    failed = []
    for rel, (old, new) in reversed(plan.files.items()):
        try:
            now = allowed[rel].read_bytes()
            if now != old:
                if rel not in attempted:
                    failed.append(rel)
                    continue
                _write({rel: (new, old)}, allowed)
        except (OSError, ValueError):
            failed.append(rel)
    return failed


def commit(p, plan):
    """Повторное чтение перед записью. last.json меняется атомарно, pending переживает перезапуск."""
    data, switches = _snapshot(p, plan.revision, plan.live)
    check_stopped = (lambda _p: None) if plan.live else _check_stopped
    allowed = _files(p, data)
    if plan.profile != p["id"] or not plan.files.keys() <= allowed.keys():
        raise ValueError(STALE)
    if plan.action == "forget":
        journal = _journal(p)
        if not journal or journal["phase"] != "pending":
            raise ValueError(STALE)
        _check_stopped(p)
        _finish_recovery(p, journal, allowed, forget=True)
    elif plan.action == "restore":
        journal = _journal(p)
        if not journal or journal["phase"] not in ("ready", "pending") or _originals(p, journal, allowed) != plan.files:
            raise ValueError(STALE)
        check_stopped(p)
        _record(p, journal, "pending")
        _write(plan.files, allowed)
        _finish_recovery(p, journal, allowed)
    else:
        if (_planned(p, plan.edits) if plan.edits else _prepare(p, data, switches, plan.changes)) != plan.files:
            raise ValueError(STALE)
        if data.get("rollback", {}).get("pending"):
            raise ValueError(STALE)
        journal = _backup(p, plan)
        if data.get("rollback"):
            journal["previous"] = _previous(_journal(p))
        check_stopped(p)
        _record(p, journal, "pending")
        attempted = set()
        try:
            _write(plan.files, allowed, attempted)
            _record(p, journal, "ready")
        except (OSError, ValueError) as exc:
            failed = _compensate(plan, allowed, attempted)
            if failed:
                names = ", ".join(failed)
                raise ValueError(f"Нужно проверить файлы {names}. Копия {journal['id']}.") from exc
            try:
                _finish_recovery(p, journal, allowed)
            except (OSError, ValueError) as recovery:
                raise ValueError(f"Запись прервана. Проверь восстановление из копии {journal['id']}.") from recovery
            raise ValueError("Запись прервана. Исходные настройки восстановлены.") from exc
    return {"backup": str(_root(p) / journal["id"]), "files": len(plan.files), "action": plan.action}
