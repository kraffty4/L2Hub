# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мост интерфейса и Python: всё, что вызывает окно через window.pywebview.api.

Долгие действия (запуск, остановка) идут фоновой задачей; интерфейс раз в секунду спрашивает
state() и показывает этап, прогресс и состояние компонентов.
"""

import base64
import binascii
import hashlib
import ipaddress
import json
import os
import re
import shutil
import subprocess
import threading
import time
import traceback
import xml.etree.ElementTree as ET
from datetime import datetime
from itertools import count
from pathlib import Path

import psutil

from . import __version__, alts, appsettings, backups, brain, builder, catalog, clients, clientsys, configs, feedback, forum, friendpack, geodata, geosets, gmshop, h5client, health, i18n, l2ini, l2solo, live_presets, machine, modes, monitor, msxml, network, paths, pawntrouble, report, runtimes, servers, society, space, updates, wipe, worldtiles
from . import event_schedule, my_changes, population, world_changes, world_recipes, world_temper

CHAR_NAME_RE = re.compile(r"^[A-Za-z0-9_\-А-Яа-яЁё]{1,35}$")  # кириллица — для имён на La2offline
ACCESS_LEVELS = {0: "Игрок", 70: "Admin", 100: "Master"}  # Mobius; у другой сборки — "accessLevels" в профиле


def _access_levels(p: dict) -> dict[int, str]:
    return {int(k): v for k, v in p["accessLevels"].items()} if p.get("accessLevels") else ACCESS_LEVELS


# Охотники-фантомы: режим в PhantomHunters.ini (сервер перечитывает файл на ходу).
HUNTER_MODES = ("OFF", "ALWAYS", "WITH_PLAYERS")
HUNTERS_INI = "PhantomHunters.ini"
HUNTERS_STATUS = "L2HubHunters.json"
# Конфиги гейма, которые сервер перечитывает на ходу: остальные — только при старте (ConfigLoader).
LIVE_CONFIGS = {HUNTERS_INI}
# Мозги-стратег охотников (патч 0019): ключи того же PhantomHunters.ini; «выкл» — HunterStrategy = False.
STRATEGY_WHEN = ("WITH_PLAYERS", "ALWAYS")
# Числа стратега: подпись для ошибки, пределы и умолчание сервера (PhantomHuntersConfig).
STRATEGY_NUMBERS = {"HunterStrategyPerHour": ("решений в час", 1, 60, 6), "HunterStrategyPerMinute": ("запросов в минуту", 1, 60, 6),
                    "HunterStrategySayChance": ("шанс сказать вслух", 0, 100, 20)}
# Токенов на вход и выход на одно решение (docs/PHANTOMS.md, 4.3) — пока в usage.json мало запросов для своего среднего.
STRATEGY_TOKENS = (800, 30)
BRAIN_URL_RE = re.compile(r"^https?://[^\s/]+(/[^\s]*)?$")
# Авторы L2Hub — на равных, без «кто что делал» (решение автора 2026-11-04); то же в README и docs/README_PUBLIC*.md.
AUTHORS = ({"name": "Kraffty", "url": "https://github.com/kraffty4"},
           {"name": "selaquik", "url": "https://github.com/selaquik"},
           {"name": "Лев Кейвилл", "url": "https://github.com/levkeyvill"},
           {"name": "apophuy", "url": "https://github.com/Apophuy"},
           {"name": "aegames1", "url": "https://github.com/aegames1"})
L2SOLO_NO_FRIENDS = "Режим друзей для L2Solo пока не подключён: сервер слушает только этот ПК (127.0.0.1)."


def _ini_value(path, key: str, default: str = "") -> str:
    m = re.search(rf"^\s*{re.escape(key)}\s*=[ \t]*(.*?)\s*$", path.read_text(encoding="utf-8-sig"), flags=re.M)
    return m.group(1) if m else default


def _ini_values(path) -> dict:
    """Все «ключ = значение» файла; нет файла — пусто."""
    try:
        return dict(re.findall(r"^\s*([A-Za-z0-9_.]+)\s*=[ \t]*(.*?)\s*$", path.read_text(encoding="utf-8-sig"), flags=re.M))
    except OSError:
        return {}


def _tokens_per_request() -> tuple[int, int, int]:
    """Среднее токенов на вход и выход на запрос мозгов по data/brain/usage.json и число запросов; мало данных — оценка из STRATEGY_TOKENS."""
    try:
        days = json.loads(brain.USAGE_FILE.read_text(encoding="utf-8")).get("days", {})
    except (OSError, ValueError):
        days = {}
    rows = [row for day in days.values() for row in day.values()]
    requests = sum(r.get("requests", 0) for r in rows)
    if requests < 10:
        return (*STRATEGY_TOKENS, requests)
    return round(sum(r.get("in", 0) for r in rows) / requests), round(sum(r.get("out", 0) for r in rows) / requests), requests


def _strategy_info(p: dict, game, hunters: int) -> dict | None:
    """Настройки мозгов-стратега из PhantomHunters.ini и всё для оценки цены в час; сборка без патча 0019 — None."""
    custom = game / "config" / "Custom"
    v = _ini_values(custom / HUNTERS_INI)
    if "HunterStrategy" not in v:
        return None
    # Спрос считают только те, кто в мире: предел HuntersMax (docs/PHANTOMS.md, раздел 4.120).
    if (limit := v.get("HuntersMax", "")).isdigit() and int(limit) > 0:
        hunters = min(hunters, int(limit))
    brain_on = (bool(servers.brain_port(p))
                and _ini_values(custom / "FakePlayers.ini").get("FakePlayerBrain", "True").lower() == "true"
                and _ini_values(custom / "PhantomParty.ini").get("PhantomBrain", "True").lower() == "true")
    s = brain.load_settings(p.get("brain", {}))
    tokens_in, tokens_out, requests = _tokens_per_request()
    when = v.get("HunterStrategyWhen", "WITH_PLAYERS").upper()
    out = {"when": "OFF" if v["HunterStrategy"].lower() != "true" else when if when in STRATEGY_WHEN else "WITH_PLAYERS",
           "brainOn": brain_on, "hunters": hunters, "rateCap": brain.STRATEGY_RATE_PER_MINUTE,
           "tokensIn": tokens_in, "tokensOut": tokens_out, "requests": requests,
           "mode": s["mode"], "priceIn": float(s.get("priceIn") or 0), "priceOut": float(s.get("priceOut") or 0)}
    for key, (*_, default) in STRATEGY_NUMBERS.items():
        try:
            out[key] = int(v.get(key, ""))
        except ValueError:
            out[key] = default
    return out


def _class_names(p: dict) -> dict[int, str]:
    """В русских окнах старых хроник показываем те же имена, что в модуле фантомов."""
    game = catalog.server_dir(p) / "game"
    classes = ET.parse(game / "data/stats/players/classList.xml").getroot()
    labels = {}
    if i18n.lang() == "ru" and catalog.base_id(p) in ("ct26_highfive", "interlude", "epilogue"):
        try:
            labels = _ini_values(paths.PHANTOMS / "core/dist/game/data/L2HubClassNames.properties")
        except UnicodeError:
            pass  # С повреждённым справочником остаются названия сборки.
    return {int(c.get("classId")): labels.get(c.get("classId")) or c.get("name") for c in classes.iter("class")}


def _prepare_world(p: dict) -> None:
    """То же, что start_part перед логином; здесь раньше, чтобы набор населения видел новый список пешек."""
    from . import worlds
    if reason := worlds.start_blocker(p):
        raise RuntimeError(reason)
    if not servers.part_process(p, "game") and not servers.part_process(p, "login") and not worlds.working():
        worlds.prepare(p)


def _sync_world_texts(p: dict) -> None:
    """Перед стартом гейма: язык модов, «Расширенное обдумывание» и набор населения (population.py). Сбой набора запуск не
    срывает — мир стартует с прежними именами, причина ложится в data/population.log."""
    modes.sync_language(p, i18n.lang())
    modes.sync_mind(p)
    try:
        result = population.sync(p, i18n.lang())
    except Exception as e:  # noqa: BLE001 — запуск важнее имён: любая ошибка только в журнал
        result = {"error": f"{type(e).__name__}: {e}"}
    if result.get("error") or result.get("problems") or result.get("renamed"):
        try:
            with (paths.DATA / "population.log").open("a", encoding="utf-8") as log:
                log.write(f"{datetime.now():%Y-%m-%d %H:%M:%S} {p['id']}: {json.dumps(result, ensure_ascii=False)}\n")
        except OSError:
            pass


def _secret_phantoms(p: dict) -> set[str]:
    """Имена секретных фантомов (kind не hunter и не companion — Танатос, решение автора 2026-10-23): в окне их нет."""
    data = catalog.server_dir(p) / "game" / "data" / "L2HubPhantoms.xml"
    if not data.is_file():
        return set()
    return {el.get("name") for el in ET.parse(data).getroot().iter("phantom") if el.get("kind") not in (None, "hunter", "companion")}


def _hunters_status(game) -> dict | None:
    """Живое состояние охотников от сервера (game/log/L2HubHunters.json, пишется раз в 10 с, патч 0018); старше минуты — нет."""
    path = game / "log" / HUNTERS_STATUS
    try:
        if time.time() - path.stat().st_mtime > 60:
            return None
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _world_now(game) -> dict | None:
    """«Мир сейчас» от сервера (game/log/L2HubWorld.json, скрипт custom/L2HubWorldInfo, патч 0022, раз в минуту):
    живые суперчемпионы, сезонные события, ближайшие PvP-ивенты и эльпи. Старше 3 минут — нет: сервер не пишет."""
    path = game / "log" / "L2HubWorld.json"
    try:
        if time.time() - path.stat().st_mtime > 180:
            return None
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _db_refusal(p: dict) -> str | None:
    """Почему с базой хроники сейчас не поработать: выключена или порт держит чужая база; None — можно."""
    port = p["ports"]["db"]
    if not servers.db_running(port):
        return "База выключена — запусти сервер или «Только базу»."
    foreign = None if servers.own_db(p) else servers.foreign_db(port)
    return servers.foreign_db_error(foreign, port) if foreign else None


def _player_rows(p: dict) -> list[tuple] | None:
    """Персонажи живых игроков хроники: (аккаунт, имя, уровень, в игре, последний вход в мс, последний IP).
    IP — из accounts, если логин хранит аккаунты в той же базе; базы хроники ещё нет — None."""
    chars = f"SELECT c.account_name, c.char_name, c.level, c.online, c.lastAccess, {{ip}} FROM characters c {{join}} WHERE c.{servers.not_phantom_sql(p)}"
    for ip, join in (("a.lastIP", "LEFT JOIN accounts a ON a.login = c.account_name"), ("''", "")):
        try:
            rows = servers.db_query(p, chars.format(ip=ip, join=join))
        except (RuntimeError, subprocess.TimeoutExpired):
            continue
        return [(acc, name, lvl, on == "1", int(last) if last.isdigit() else 0, "" if addr == "NULL" else addr)
                for acc, name, lvl, on, last, addr in rows]
    return None


def _where_from(ip: str) -> str:
    """Откуда заходили — по адресу последнего входа: этот ПК, Radmin VPN, Tailscale, локальная сеть."""
    try:
        a = ipaddress.ip_address(ip)
    except ValueError:
        return ""
    if a.is_loopback:
        return "с этого ПК"
    if a in ipaddress.ip_network("26.0.0.0/8"):
        return "Radmin VPN"
    if a in ipaddress.ip_network("100.64.0.0/10"):
        return "Tailscale"
    return "локальная сеть или ZeroTier" if a.is_private else ip


def _ui_lang(lang: str) -> str | None:
    """Язык, который назвало окно (L2I18N.lang): ru | en, иное — None (тогда ядро берёт язык интерфейса из настроек)."""
    return lang if lang in ("ru", "en") else None


_tls = threading.local()  # задача, в потоке которой идёт шаг: job_note и job_cancelled — для долгих шагов (геодата)


def job_note(text: str, frac: float | None = None) -> None:
    """Подробность и доля внутри текущего шага задачи: «построено 37 из 233»."""
    if job := getattr(_tls, "job", None):
        job.detail = text
        if frac is not None:
            job.frac = max(0.0, min(1.0, frac))


def job_warn(text: str) -> None:
    """Предупреждение текущей задачи: шаг не главный, задача идёт дальше, а итог в окне его покажет."""
    if job := getattr(_tls, "job", None):
        job.warning = f"{job.warning} {text}".strip()


def download_note(done: int, total: int, guess: int = 0) -> None:
    """progress(done, total) скачивания → подробность шага «· скачано 12 из 25 МБ» и полоска. Архив исходников GitLab
    отдаёт без Content-Length: тогда доля — от оценки guess, не дальше 95 %."""
    size = total or guess
    text = f"· скачано {done / 2**20:.0f} из {total / 2**20:.0f} МБ" if total else f"· скачано {done / 2**20:.0f} МБ"
    job_note(text, min(done / size, 0.95 if not total else 1.0) if size else None)


def job_cancelled() -> bool:
    job = getattr(_tls, "job", None)
    return bool(job and job.cancelled)


class Job:
    _ids = count(1)

    def __init__(self, chronicle_id: str, action: str, steps: list, on_error=None):
        self.id = next(self._ids)
        self.chronicle_id = chronicle_id
        self.action = action
        self.steps = steps          # [(текст этапа, функция)]
        self.on_error = on_error    # (job, исключение) после упавшего шага: прибрать за собой — у установки так
        self.index = 0
        self.step = ""
        self.detail = ""            # job_note: подробность внутри шага
        self.frac = 0.0             # job_note: доля шага
        self.cancelled = False      # Api.cancel_job: долгий шаг сам смотрит job_cancelled()
        self.error = None
        self.warning = ""           # job_warn: задача прошла, но что-то по дороге не вышло — окно покажет в итоге
        self.geo = None
        self.client_import = None
        self.done = False

    def run(self):
        _tls.job = self
        try:
            for i, (label, fn) in enumerate(self.steps):
                self.index, self.step, self.detail, self.frac = i, label, "", 0.0
                fn()
        except Exception as e:  # noqa: BLE001 — ошибку показываем пользователю как есть
            self.error = str(e) or ("Операция остановлена." if isinstance(e, geodata.Cancelled) else e.__class__.__name__)
            if not isinstance(e, geodata.Cancelled):
                traceback.print_exc()
            if self.on_error:
                try:
                    self.on_error(self, e)
                except Exception as e2:  # noqa: BLE001 — главная ошибка — первая, эта к ней в довесок
                    self.error += f" (и не прибралось за собой: {e2})"
                    traceback.print_exc()
        finally:
            self.done = True

    def as_dict(self) -> dict:
        return {
            "id": self.id, "chronicle": self.chronicle_id, "action": self.action,
            "step": self.step + ((" · " if self.geo else " ") + self.detail if self.detail and not self.done else ""),
            "progress": (self.index + (1 if self.done else self.frac)) / max(1, len(self.steps)),
            "error": self.error, "done": self.done, "cancelled": self.cancelled, "warning": self.warning,
            "clientImport": self.client_import, **({"geo": self.geo.copy()} if self.geo else {}),
        }


class Api:
    def __init__(self):
        self._window = None  # приватное: pywebview не обходит поля с «_» при генерации JS-обвязки
        self._tray = None    # l2hub.tray.Tray, ставит __main__.py; в devserver его нет
        self._geometry = None  # последнее «обычное» место и размер окна — пишет __main__.py по событиям окна
        self._stop_requested_at = 0.0  # когда из L2Hub просили остановить: трей не принимает это за падение
        self._install_pins: dict = {}  # хроника → коммит Mobius, который показал install_plan: install ставит его же
        self._clients = None  # найденные на дисках клиенты (find_clients): обход долгий — один раз за сеанс
        self._job: Job | None = None
        self._closing = False  # окно закрываем сами: on_closing больше не спрашивает
        self._update = None  # updates.check() за сеанс: GitHub не дёргаем на каждое открытие настроек
        self._fresh: dict = {}  # mobius_freshness: хроника → (когда спросили, ответ) — GitLab не чаще раза в час
        self._lock = threading.Lock()
        self._world_plan: world_changes.Plan | None = None

    # ---------- Окно ----------

    def minimize(self):
        self._window.minimize()

    def toggle_maximize(self):
        # Состояние — у самой формы: окно разворачивают и Win+↑, и прилипание к краю, не только наша кнопка.
        if self._window_state() == "Maximized":
            self._window.restore()
        else:
            from . import winframe  # Win32 и WinForms — только в окне
            winframe.fit_maximized(self._window)  # по рабочей области, а не поверх панели задач
            self._window.maximize()

    def start_resize(self, edge: str):
        """Тянуть окно за край или угол (края .rz в index.html): у безрамочного окна нет своей рамки для этого."""
        if self._window_state() != "Normal":
            return
        from . import winframe
        winframe.start_resize(self._window, edge, self._window.min_size)

    def _window_state(self) -> str:
        """Normal, Maximized или Minimized — WindowState формы WinForms строкой (.NET-объекты в Api не держим)."""
        form = getattr(self._window, "native", None)
        return str(form.WindowState) if form is not None else "Normal"

    # Посреди этих задач окно закрывать можно: сервер и база — отдельные процессы, подложка карты докачается, обновление закрывает окно само.
    _CLOSE_SAFE = frozenset({"start", "restart", "stop", "stopdb", "maps", "update"})

    def unfinished(self) -> str | None:
        """Шаг задачи, которую закрытие окна оборвало бы посередине: сборка, база, вайп, откат, установка. None — закрывать можно."""
        job = self._job
        return None if job is None or job.done or job.action in self._CLOSE_SAFE else (job.step or "Работаю…")

    # Эти шаги идут один за другим: гейм, логин, база. Закрыть программу посреди них — бросить половину мира висеть
    # (2026-12-27: «стоп», следом «выйти» — гейм погас, логин и база остались). Окно прячется, выходим после последнего шага.
    _FINISH_FIRST = frozenset({"start", "restart", "stop", "stopdb"})
    _leaving = None  # задача, после которой программа закроется сама

    def finishing(self) -> bool:
        """Мир как раз запускается или останавливается: спрашивать «куда деть» незачем, выход подождёт сам."""
        job = self._job
        return job is not None and not job.done and job.action in self._FINISH_FIRST

    def close(self):
        if self.finishing():
            self._leaving = self._job
            self._window.hide()
            threading.Thread(target=self._leave_after, args=(self._job,), daemon=True).start()
            return
        self._leave()

    def _leave_after(self, job, pause: float = 0.3) -> None:
        while not job.done:
            time.sleep(pause)
        if self._leaving is job:  # программу за это время открыли снова — остаётся
            self._leave()

    def _leave(self) -> None:
        self._closing = True
        self._save_window()
        if self._tray:
            self._tray.dispose()
        self._window.destroy()

    def hide_to_tray(self) -> dict:
        if not self._tray:
            return {"ok": False, "error": "Трея нет: L2Hub открыт не в своём окне."}
        self._save_window()
        self._tray.hide_window()
        return {"ok": True}

    def _save_window(self) -> None:
        try:
            if appsettings.load()["rememberWindow"] and self._geometry:
                appsettings.save({"window": {**self._geometry, "maximized": self._window_state() == "Maximized"}})
        except (OSError, ValueError):
            pass  # не запомнили окно — не повод не закрываться

    # ---------- Настройки L2Hub ----------

    def app_settings(self) -> dict:
        return {k: v for k, v in appsettings.load().items() if k != "window"}

    def save_app_settings(self, patch: dict) -> dict:
        try:
            saved = appsettings.save({k: v for k, v in patch.items() if k != "window"})
        except ValueError as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, "settings": {k: v for k, v in saved.items() if k != "window"}}

    # ---------- Каталог и состояние ----------

    def version(self) -> str:
        return __version__

    def about(self, news: int = 6) -> dict:
        """«О программе»: версия, план 1.0 из таблицы docs/CHRONICLES.md (там же решается «готова») и последние
        строки CHANGELOG.md — источники те же, что для людей, своей копии в коде нет."""
        plan, items = [], []
        try:
            text = (paths.DOCS / "CHRONICLES.md").read_text(encoding="utf-8")
            table = text.split("## Популярность и список хроник для 1.0", 1)[1]
            for row in re.findall(r"^\|\s*\d+\s*\|\s*([^|]+?)\s*\|[^|]*\|\s*([^|]+?)\s*\|\s*$", table, re.MULTILINE):
                plan.append({"name": row[0], "status": row[1].replace("**", ""), "ready": "**готова**" in row[1],
                             "playable": "играбельна" in row[1] or "**готова**" in row[1]})
        except (OSError, IndexError):
            pass
        try:
            log = paths.CHANGELOG.read_text(encoding="utf-8")
            for m in re.finditer(r"^- \*\*(\d+\.\d+\.\d+)\*\* · (\S+) — (.+)$", log, re.MULTILINE):
                # В местном журнале <папка> и подобные параметры команд — часть текста, не HTML.
                notes = m.group(3).replace("**", "").replace("`", "")
                items.append({"version": m.group(1), "date": m.group(2), **updates.news_excerpt(notes)})
                if len(items) >= news:
                    break
        except OSError:
            pass
        return {"version": __version__, "plan": plan, "news": items, "authors": [dict(a) for a in AUTHORS]}

    def author_page(self, url: str) -> dict:
        """Страница автора из «О программе» — только адрес из AUTHORS."""
        if url not in {a["url"] for a in AUTHORS}:
            return {"ok": False, "error": "Такой страницы автора нет"}
        os.startfile(url)  # noqa: S606 — адрес из нашего списка AUTHORS
        return {"ok": True}

    def catalog(self) -> list[dict]:
        return catalog.load_catalog()

    def profile(self, chronicle_id: str) -> dict:
        return catalog.profile(chronicle_id)

    def running(self) -> str | None:
        """Какая хроника сейчас запущена (по логину или гейму), если какая-то запущена."""
        for p in catalog.load_profiles().values():
            if servers.part_process(p, "game") or servers.part_process(p, "login"):
                return p["id"]
        return None

    def db_alone(self) -> dict | None:
        """База работает, а хроники нет: после «Только база» или упавшей установки. running() её не видит —
        гасит её stop_db. chronicle — сборка со своей базой (La2offline), None — наша MariaDB, общая для всех."""
        if self.running():
            return None
        if servers.our_db_running():
            return {"chronicle": None, "engine": "MariaDB", "port": 3306}
        for p in catalog.load_profiles().values():
            if servers.own_db(p) and servers.db_running(p["ports"]["db"]):
                return {"chronicle": p["id"], "engine": servers.db_engine(p), "port": p["ports"]["db"]}
        return None

    def state(self, chronicle_id: str) -> dict:
        job = self._job.as_dict() if self._job else None
        p = catalog.load_profiles().get(chronicle_id)
        running = self.running()
        return {"components": health.state(p) if p else None, "job": job, "running": running,
                "dbAlone": None if running else self.db_alone(),
                "installFail": None if p else self.install_failure(chronicle_id)}

    def diagnostics(self, chronicle_id: str) -> list[dict]:
        if chronicle_id not in catalog.load_profiles():
            return self._install_checks(chronicle_id)
        return health.diagnostics(catalog.profile(chronicle_id))

    def client_xml(self, chronicle_id: str, before_launch: bool = False) -> dict | None:
        p = catalog.profile(chronicle_id)
        if before_launch and p.get("chronicle", p["id"]) != "ct26_highfive":
            return None
        row = msxml.check(p)
        if not before_launch or not row or row["status"] == "ok":
            return row
        if row["unknown"]:
            return None
        notice = msxml.reminder(p, row["reason"])
        dismissed = appsettings.load().get("xmlDismissed")
        if isinstance(dismissed, dict) and dismissed.get(chronicle_id) == notice:
            return None
        return dict(row, notice=notice)

    def change_client_xml(self, chronicle_id: str, action: str) -> dict:
        return msxml.change(catalog.profile(chronicle_id), action)

    def selftest(self, chronicle_id: str) -> dict | None:
        """Самопроверка модов L2Hub для карточки «Обзора» (health.selftest); None — у сборки её нет."""
        return health.selftest(catalog.profile(chronicle_id))

    def log_tail(self, chronicle_id: str, part: str = "game", lines: int = 80) -> list[str]:
        return health.log_tail(catalog.profile(chronicle_id), part, lines)

    # ---------- Действия ----------

    def _start_job(self, chronicle_id: str, action: str, steps: list, on_error=None, *, geo=None, only_db=False) -> dict:
        with self._lock:
            if self._job and not self._job.done:
                if self._job.action == "geodata":
                    return {"ok": False, "error": "Идёт геодата — дождись или останови её в «Обзоре» хроники."}
                return {"ok": False, "error": "Подожди: сервер ещё меняет состояние."}
            other = self.running()
            if action.startswith("start") and other and other != chronicle_id:
                return {"ok": False, "error": f"Сначала останови {other}: одновременно работает одна хроника."}
            # «Стоп» и «рестарт» не той хроники (из консоли): её шаги прошли бы впустую, а последний погасил бы общую MariaDB
            # под работающим миром (аудит 2026-11-09).
            if action in ("stop", "restart") and other and other != chronicle_id:
                return {"ok": False, "error": f"Сейчас работает {other}, а не {chronicle_id}: останавливай и перезапускай её."}
            if not only_db and action in ("start", "restart"):
                # До первого шага: отказ после мозгов оставил бы их работать, а они не дают откатить прерванный вайп.
                from . import worlds
                p = catalog.profile(chronicle_id)
                if reason := world_changes.start_blocker(p) or worlds.start_blocker(p) or wipe.start_blocker(p):
                    return {"ok": False, "error": reason}
            self._world_plan = None
            self._job = Job(chronicle_id, action, steps, on_error)
            self._job.geo = geo
            threading.Thread(target=self._job.run, daemon=True).start()
            return {"ok": True}

    def play(self, chronicle_id: str, with_client: bool = True, only_db: bool = False) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            if only_db:
                return {"ok": False, "error": "У L2Solo база встроена в сервер (SQLite): отдельно она не запускается."}
            return self._start_job(chronicle_id, "start", l2solo.play_steps(p, with_client, backups.auto))
        if not only_db and p.get("server") and geosets.declared(p) and catalog.server_dir(p).is_dir():
            try:
                with geosets.start_guard(p):
                    pass  # ранний отказ до старта базы, при самом запуске проверим ещё раз
            except (RuntimeError, OSError) as exc:
                return {"ok": False, "error": str(exc)}
        steps = [("Запускаю базу…", lambda: servers.start_db(p, note=job_note))]
        # Бэкап перед запуском: дамп MariaDB — когда она уже поднята, папку La2offline — пока его база выключена.
        steps.insert(0 if servers.own_db(p) else 1, ("Бэкап базы…", lambda: backups.auto(p)))
        # Мозги выключены в настройках (modes.brains_enabled) — сервис не поднимаем: сервер к нему и не обратится.
        if not only_db and servers.brain_port(p) and modes.brains_enabled(p) is not False:
            steps.append(("Будим мозги фейков…", lambda: servers.start_brain(p)))
        if not only_db and p.get("type") == "mobius":
            # Мир «Моих миров» сначала получает файлы новой сборки: набор населения строится по её списку пешек, а не по прежнему.
            steps.append(("Готовлю мир…", lambda: _prepare_world(p)))
            # До старта гейма: L2HubLanguage и «Расширенное обдумывание» (HunterMindExtended) — в конфиги модов.
            steps.append(("Язык модов в игре…", lambda: _sync_world_texts(p)))
        if not only_db and network.state(p).get("kind") == "internet":
            # Роутер мог забыть проброс после перезагрузки. Нет UPnP — порты проброшены вручную, молча дальше; UPnP есть,
            # а проброс не встал — запуск идёт, но итог в окне об этом скажет (аудит 2026-11-09).
            def router_ports():
                r = network.internet_ports(True)
                if not r["ok"] and r.get("upnp"):
                    job_warn(f"Порты на роутере не проброшены — друзья снаружи не зайдут: {r['error']}")
            steps.append(("Порты на роутере…", router_ports))
        if not only_db:
            steps += [
                ("Запускаю логин-сервер…", lambda: servers.start_part(p, "login", note=job_note, cancelled=job_cancelled)),
                ("Гейм-сервер грузит мир…", lambda: servers.start_part(p, "game", note=job_note, cancelled=job_cancelled)),
            ]
        if with_client and not only_db:
            steps.append(("Запускаю клиент…", lambda: servers.start_client(p)))
        if only_db:
            return self._start_job(chronicle_id, "start", steps, only_db=True)
        return self._start_job(chronicle_id, "start", steps)

    def stop(self, chronicle_id: str, stop_db: bool = True) -> dict:
        self._stop_requested_at = time.monotonic()
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return self._start_job(chronicle_id, "stop", l2solo.stop_steps(p))
        steps = [
            ("Сохраняю мир и останавливаю гейм…", lambda: servers.stop_part(p, "game")),
            ("Останавливаю логин…", lambda: servers.stop_part(p, "login")),
            ("Закрываю клиент…", lambda: servers.stop_client(p)),
        ]
        if servers.brain_port(p):
            steps.append(("Усыпляю мозги фейков…", lambda: servers.stop_brain(p)))
        if stop_db:
            steps.append(("Останавливаю базу…", lambda: servers.stop_db(p)))
        return self._start_job(chronicle_id, "stop", steps)

    def stop_db(self, chronicle_id: str) -> dict:
        """«Остановить базу», когда она работает без хроники (db_alone). chronicle_id — открытая страница: на ней этап."""
        alone = self.db_alone()
        if not alone:
            return {"ok": False, "error": "Базу гасит «Остановить сервер»." if self.running() else "База и так выключена."}
        p = catalog.profile(alone["chronicle"]) if alone["chronicle"] else None
        return self._start_job(alone["chronicle"] or chronicle_id, "stopdb", [("Останавливаю базу…", lambda: servers.stop_db(p))])

    def restart_game(self, chronicle_id: str) -> dict:
        self._stop_requested_at = time.monotonic()
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return self._start_job(chronicle_id, "restart", l2solo.restart_steps(p))
        if not servers.own_db(p) and (foreign := servers.foreign_db()):
            # До остановки гейма: поднять его снова на чужой базе не дадим (servers.start_part), и сервер остался бы лежать.
            return {"ok": False, "error": servers.foreign_db_error(foreign)}
        return self._start_job(chronicle_id, "restart", [
            ("Сохраняю мир и останавливаю гейм…", lambda: servers.stop_part(p, "game")),
            ("Язык модов в игре…", lambda: _sync_world_texts(p)),
            ("Гейм-сервер грузит мир…", lambda: servers.start_part(p, "game", note=job_note, cancelled=job_cancelled)),
        ])

    def launch_client(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        if not servers.part_process(p, "game"):
            return {"ok": False, "error": "Гейм-сервер не запущен."}
        try:
            return {"ok": True, "pid": servers.start_client(p)}
        except RuntimeError as e:
            return {"ok": False, "error": str(e)}

    def kill(self, chronicle_id: str) -> dict:
        self._stop_requested_at = time.monotonic()
        # Раньше самих процессов: запуск, который ждёт порт или перезапускает гейм, иначе поднял бы его снова.
        if self._job and not self._job.done and self._job.action in ("start", "restart"):
            self._job.cancelled = True
        return {"ok": True, "killed": servers.kill_all(catalog.profile(chronicle_id))}

    # ---------- Карта мира ----------

    def world_map(self, chronicle_id: str, offline: bool = False) -> dict:
        """Точки на карте мира: охотники, лавки, напарники, живые игроки. Координаты — из L2HubHunters.json сервера,
        когда он их пишет (x, y у охотника, массивы players и companions), иначе — из базы: позиция на последнем
        сохранении персонажа; offline — и те, кто не в игре (где вышли). Подложка — ui/maps (tools/world_map_tiles.py)."""
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return {"ok": False, "error": "У C4 своя карта — карта мира L2Solo в «Мой мир»."}
        worldtiles.sync()  # подложка из папки данных — в ui/maps, если её стёрло обновление программы
        index = worldtiles.UI_MAPS / "index.json"
        tiles = json.loads(index.read_text(encoding="utf-8")) if index.is_file() else None
        game = catalog.server_dir(p) / "game"
        status = _hunters_status(game) if not servers.bundle(p) else None
        hunters = {h["name"]: h for h in (status or {}).get("hunters", [])}
        kinds, secret = {}, set()
        data = game / "data" / "L2HubPhantoms.xml"
        if data.is_file():
            # В таблице — ключи, в базе и в мире — имена набора населения.
            pawns, companions = population.names(game), population.companion_names(game)
            # Фантомы не «hunter» и не напарники (kind="reaper" — Танатос, решение автора 2026-10-23) — секретные: на карте их нет.
            for el in ET.parse(data).getroot().iter("phantom"):
                kind = el.get("kind", "companion")
                name = (companions.get(el.get("profile")) if kind == "companion" else None) or pawns.get(el.get("name"), el.get("name"))
                if kind in ("hunter", "companion"):
                    kinds[name] = kind
                else:
                    secret.add(name)
        points, live = {}, False
        db = servers.db_ready(p)
        if db:
            account = servers.phantom_account(p)
            secret |= society._twinks(p)  # гномы-твинки пешек: аккаунт фантомов, но не напарники
            where = "" if offline else " WHERE online=1"
            for name, level, cls, x, y, acc, online in servers.db_query(p, f"SELECT char_name, level, classid, x, y, account_name, online FROM characters{where}"):
                if name in secret:
                    continue
                kind = kinds.get(name) or ("companion" if acc == account else "player")
                points[name] = {"kind": kind, "name": name, "level": int(level), "classId": int(cls), "x": int(x), "y": int(y),
                                "live": False, "online": online == "1"}
        for name, h in hunters.items():  # сервер знает охотников лучше базы: фаза, спот, лавка, а с координатами — и место
            if name in secret or h.get("secret"):
                continue
            pt = points.setdefault(name, {"kind": "hunter", "name": name, "level": h.get("level"), "classId": h.get("classId"), "live": False})
            pt.update(phase=h.get("phase"), spot=h.get("spot"), town=h.get("town"), party=h.get("party"), activity=h.get("activity"),
                      kind="store" if h.get("phase") == "STORE" else "hunter")
            if "x" in h and "y" in h:
                pt.update(x=h["x"], y=h["y"], live=True)
                live = True
        world = _world_now(game) if not servers.bundle(p) else None
        for sc in ((world or {}).get("superChampions") or {}).get("alive") or []:  # суперчемпионы — с карты «Мир сейчас»
            if sc.get("x") or sc.get("y"):
                points[f"sc:{sc.get('objectId')}"] = {"kind": "superchampion", "name": sc.get("name"), "level": sc.get("level"), "x": sc["x"], "y": sc["y"],
                                                     "town": sc.get("town"), "since": sc.get("since"), "live": True}
                live = True
        for rb in (world or {}).get("raidBosses") or []:  # живые рейд-боссы и эпики — оттуда же
            if rb.get("alive") and (rb.get("x") or rb.get("y")):
                points[f"rb:{rb.get('npcId')}"] = {"kind": "epic" if rb.get("grand") else "raidboss", "name": rb.get("name"), "level": rb.get("level"), "x": rb["x"], "y": rb["y"],
                                                  "town": rb.get("town"), "grand": bool(rb.get("grand")), "live": True}
        for key, kind in (("players", "player"), ("companions", "companion")):
            for o in (status or {}).get(key, []):
                if "x" in o and "y" in o:
                    points.setdefault(o["name"], {"kind": kind, "name": o["name"]}).update({**o, "kind": kind, "live": True})
                    live = True
        items = [pt for pt in points.values() if "x" in pt and "y" in pt and (pt["x"] or pt["y"])]
        return {"ok": True, "tiles": tiles, "points": items, "live": live, "db": db, "running": self.running() == chronicle_id,
                "note": None if tiles else "Подложки карты нет — её можно скачать: картинки карты мира из клиента Lineage II, собранные сообществом "
                                           f"({worldtiles.PAGE}, лицензии у них нет, поэтому в L2Hub она не входит). Около 170 МБ, соберётся у тебя за минуту-две.",
                "tilesSource": None if tiles else worldtiles.PAGE}

    def world_chronicle(self, chronicle_id: str) -> dict:
        """«Летопись» мира (game/log/L2HubChronicle.json, патч 0023 c4-interlude): последние ~200 заметных событий —
        убитые РБ и суперчемпионы, эпики, итоги PvP-ивентов, сезонные события, эльпи, уровни и профессии. История —
        без срока годности: файл переживает перезапуск сервера."""
        p = catalog.profile(chronicle_id)
        path = catalog.server_dir(p) / "game" / "log" / "L2HubChronicle.json"
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except FileNotFoundError:
            return {"ok": True, "entries": None, "note": "Летописи у этой сборки пока нет: её пишет сервер с модом «Летопись» (сейчас — Interlude)."}
        except (OSError, ValueError) as e:
            return {"ok": False, "error": f"Не прочитать летопись: {e}"}
        return {"ok": True, "entries": data.get("entries") or [], "time": data.get("time")}

    def world_society(self, chronicle_id: str) -> dict:
        """«Общество» (society.py): топы, кланы, войны, замки, герои, вражда и дружба. Только чтение."""
        p = catalog.profile(chronicle_id)
        try:
            classes = _class_names(p)
        except (OSError, ET.ParseError):
            classes = {}
        return society.snapshot(p, classes)

    def world_forum(self, chronicle_id: str) -> dict:
        """Форум сервера (forum.py): что уже написано, без запросов к модели."""
        return forum.state(chronicle_id)

    def world_forum_refresh(self, chronicle_id: str, lang: str = "ru") -> dict:
        """Страницу форума открыли: новая ветка, если подошло время."""
        try:
            return forum.refresh(chronicle_id, lang)
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}

    def world_forum_reply(self, chronicle_id: str, thread_id: int, player: str, text: str, lang: str = "ru") -> dict:
        """Живой написал в ветку форума."""
        try:
            return forum.reply(chronicle_id, int(thread_id), player, text, lang)
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}

    def world_tiles_get(self) -> dict:
        """«Скачать подложку» в «Мой мир»: архив npetrovski/l2-world-map → data/maps и ui/maps (worldtiles.py)."""
        return self._start_job("", "maps", [("Подложка карты:", lambda: worldtiles.install(job_note, job_cancelled))])

    # ---------- Модуль фантомов (phantoms/, phantoms/README.md) ----------

    def phantoms_status(self) -> dict:
        """Где стоит модуль фантомов и свежий ли он в сборке: хэши файлов phantoms/core и phantoms/<id> (java, dist)
        против servers/<id>/.module_manifest.json, который пишут builder.py и scripts/server_build.ps1 (SHA-256, как Get-FileHash)."""
        root = paths.PHANTOMS

        def hashes(d: Path) -> dict[str, str]:
            out = {}
            for top in ("java", "dist"):
                for f in (d / top).rglob("*") if (d / top).is_dir() else ():
                    if f.is_file():
                        out[f.relative_to(d).as_posix()] = hashlib.sha256(f.read_bytes()).hexdigest().upper()
            return out

        core = hashes(root / "core")
        items = []
        for c in catalog.load_catalog():
            if not c.get("plan") or c.get("world"):  # у миров сборка общая: строка хроники уже есть
                continue
            row = {"id": c["id"], "name": c["name"], "server": c["server"], "build": c.get("build"), "installed": c["installed"]}
            mod = root / c["id"]
            if c["server"] == "own":
                row.update(state="no", why="своя сборка без исходников — модуль под неё не поставить")
            elif c["server"] == "l2solo":
                row.update(state="no", why="чужой код, его не патчим; у L2Solo свои боты")
            elif not mod.is_dir():
                row.update(state="plan", why="Mobius — модуль можно перенести" if c["server"] == "mobius" else "сервера пока нет")
            else:
                files = {**core, **hashes(mod)}
                glue = mod / "glue.patch"
                row.update(world=True, data=len(list((mod / "dist").rglob("*.*"))) if (mod / "dist").is_dir() else 0,
                           glue=len(re.findall(r"^\+\+\+ b/", glue.read_text(encoding="utf-8", errors="replace"), re.MULTILINE)) if glue.is_file() else 0)
                manifest = paths.SERVERS / c["id"] / ".module_manifest.json"
                if not manifest.is_file():
                    row.update(state="notbuilt", why="модуль есть, в сборку сервера ещё не ставился")
                else:
                    built = json.loads(manifest.read_text(encoding="utf-8-sig"))
                    changed = [k for k, v in files.items() if built.get(k) != v]
                    removed = [k for k in built if k not in files]
                    stale_patches = self._patches_after_build(c["id"])
                    module_ok, patches_ok = not changed and not removed, not stale_patches
                    row.update(builtAt=time.strftime("%Y-%m-%d %H:%M", time.localtime(manifest.stat().st_mtime)),
                               changed=len(changed) + len(removed), changedFiles=(changed + removed)[:8],
                               patches=len(stale_patches), patchFiles=stale_patches[:8],
                               state="fresh" if module_ok and patches_ok else "stale",
                               why="совпадает с phantoms/ и patches/" if module_ok and patches_ok
                               else "в patches/ правки после сборки" if module_ok
                               else "в phantoms/ правки после сборки" if patches_ok
                               else "в phantoms/ и patches/ правки после сборки")
            items.append(row)
        return {"coreFiles": len(core), "items": items}

    @staticmethod
    def _patches_after_build(cid: str) -> list[str]:
        """Патчи хроники и врезки (glue.patch), которых нет в последней удачной сборке: новые, изменённые и снятые.
        Список сборки — servers/<id>/.patches_manifest.json (builder.record_patches). Сборка старше него — по времени:
        патч новее архива Ant (без снятых и с ложной тревогой после git checkout — она только зовёт пересобрать).
        Само дерево исходников окно не читает: его сверяет сборка (builder.lay_tree)."""
        current = builder.chronicle_patches(cid)
        record = paths.SERVERS / cid / builder.PATCH_MANIFEST
        if record.is_file():
            done = json.loads(record.read_text(encoding="utf-8-sig"))
            names = {f.name for f in current}
            return [f.name for f in current if done.get(f.name) != hashlib.sha256(f.read_bytes()).hexdigest().upper()] + \
                [f"− {n}" for n in done if n not in names]  # снят после сборки
        archives = list((paths.SERVERS / cid / "build").glob("*.zip"))
        since = max((a.stat().st_mtime for a in archives), default=0)
        return [f.name for f in current if f.stat().st_mtime > since]

    def rebuild_module(self, chronicle_id: str) -> dict:
        """Пересобрать сервер с модулем фантомов — builder.server_build (то же, что scripts/server_build.ps1 из консоли,
        но без PowerShell, 7-Zip и git). Сервер должен быть выключен: сборка меняет его jar и данные.
        Вывод — data/logs/server_build_<id>.log."""
        p = catalog.profile(chronicle_id)
        if any(servers.part_process(q, "game") or servers.part_process(q, "login") for q in catalog.same_build(p)):
            return {"ok": False, "error": "Сначала останови сервер этой хроники: сборка меняет его jar и данные."}
        log = paths.DATA / "logs" / f"server_build_{chronicle_id}.log"

        def build():
            log.parent.mkdir(parents=True, exist_ok=True)
            with log.open("w", encoding="utf-8") as f:
                def out(line: str) -> None:
                    f.write(line + "\n")
                    f.flush()
                try:
                    builder.server_build(p, out)
                except Exception as e:
                    out(f"ОШИБКА: {e}")
                    raise RuntimeError(f"сборка не прошла: {e} — лог {log}") from None
        return self._start_job(chronicle_id, "build", [("Собираю сервер с модулем фантомов…", build)])

    # ---------- Установка хроники (мастер, docs/RELEASE.md) ----------

    def install_plan(self, chronicle_id: str, own: bool = False) -> dict:
        """Что сделает «Установить»: шаги и сколько скачать. Любая хроника со сборкой Mobius: из плана 1.0 — с модами
        L2Hub по шаблону профиля (profiles/<id>.json рядом с программой) на закреплённом коммите, остальные — сервер
        Mobius как есть на последнем коммите своей папки; он закрепляется в профиле ("source"). own — «Подключить свою
        сборку» (любая хроника; у хроник без сервера в каталоге — единственный путь): сборка-комбайн из bundles.json.
        У установленной хроники own — второй сервер рядом: вариант <хроника>_<вид> (у C4 — L2Solo и L2JLisvus)."""
        if chronicle_id in catalog.load_profiles() and not own:
            return {"ok": False, "error": "Хроника уже установлена."}
        c = next((x for x in catalog.load_catalog() if x["id"] == chronicle_id), None)
        place = {"home": str(paths.HOME), "homeBad": paths.check_home(paths.HOME), "free": shutil.disk_usage(paths.HOME.anchor).free,
                 "ramGB": round(psutil.virtual_memory().total / 2**30)}
        if c and (own or c["server"] in ("own", "none")):
            # Чужие сборки не раздаём: пользователь приносит свою, лаунчер делает копию и запускает её без её лаунчера.
            kinds = [k["title"] + (f" ({k['examples']})" if k.get("examples") else "") for k in servers.bundle_kinds().values()]
            return {"ok": True, "folder": "bundle", "build": "своя сборка", "mods": False, "download": 0, "kinds": kinds,
                    "steps": ["копия папки server твоей сборки — оригинал не трогаем",
                              "локальный режим по описанию сборки: сервер слушает только этот ПК",
                              "профиль: имя базы и порты — из конфигов самой сборки"], **place}
        if c and c["server"] == "l2solo":
            # C4 — L2Solo (их код не патчим): Node, код на закреплённом коммите, npm, геодата — l2solo.install_plan.
            template = paths.APP / "profiles" / f"{chronicle_id}.json"
            if not template.is_file():
                return {"ok": False, "error": f"Нет шаблона профиля {template.name} в программе."}
            return {**l2solo.install_plan(json.loads(template.read_text(encoding="utf-8"))), **place}
        if not c or c["server"] != "mobius" or not c.get("build"):
            return {"ok": False, "error": "Для этой хроники сервера пока нет."}
        template = paths.APP / "profiles" / f"{chronicle_id}.json"
        mods = chronicle_id in builder.pins()["chronicles"] and template.is_file()
        try:
            pin = builder.source_pin(chronicle_id, c["build"])
        except Exception as e:  # noqa: BLE001 — сеть, GitLab: показать как есть
            return {"ok": False, "error": f"Не узнал свежий коммит {c['build']} на GitLab: {e}"}
        self._install_pins[chronicle_id] = pin
        missing = [r for r in runtimes.status() if not r["installed"]]
        has_src = (paths.SERVERS / chronicle_id / pin["build"]).is_dir()
        steps = [f"{r['title']} — {r['size'] / 2**20:.0f} МБ" for r in missing]
        if not has_src:
            steps.append(f"исходники {pin['build']} с GitLab — около 25 МБ, коммит {pin['commit'][:8]} от {pin['date']}")
        steps += ["сборка сервера (Ant) — несколько минут"] + ([] if paths.DB_DIR.exists() else ["своя база MariaDB, только на этом ПК"])
        steps += ["база хроники и локальный режим сервера"]
        return {"ok": True, "build": pin["build"], "mods": mods, "steps": steps,
                "download": sum(r["size"] for r in missing) + (0 if has_src else 25 * 2**20), **place}

    def install(self, chronicle_id: str, folder: str | None = None) -> dict:
        """Установить хронику по плану install_plan; folder — папка своей сборки («Подключить свою сборку»)."""
        c = next((x for x in catalog.load_catalog() if x["id"] == chronicle_id), None)
        own = bool(folder) or bool(c and c["server"] in ("own", "none"))
        plan = self.install_plan(chronicle_id, own) if own or chronicle_id not in self._install_pins else None
        if plan and not plan["ok"]:
            return plan
        if chronicle_id in catalog.load_profiles() and not own:
            return {"ok": False, "error": "Хроника уже установлена."}
        if bad := paths.check_home(paths.HOME):
            return {"ok": False, "error": bad}
        if self.running():
            return {"ok": False, "error": "Сначала останови запущенную хронику: установка поднимает базу."}
        if own and chronicle_id in catalog.load_profiles():
            # Хроника уже стоит — своя сборка встаёт рядом вариантом: свой профиль, своя база, своя строка в списке.
            found = builder.detect_bundle(folder) if folder else None
            if not found:
                return self._install_own(chronicle_id, folder)  # объяснит, чего не хватает
            base = (c or {}).get("base") or chronicle_id
            variant = f"{base}_{found[0]}"
            if variant in catalog.load_profiles():
                return {"ok": False, "error": f"Вариант {variant} уже установлен."}
            return self._install_own(variant, folder, chronicle=base)
        if own:
            return self._install_own(chronicle_id, folder)
        if c and c["server"] == "l2solo":
            template = json.loads((paths.APP / "profiles" / f"{chronicle_id}.json").read_text(encoding="utf-8"))
            return self._start_job(chronicle_id, "install", l2solo.install_steps(template), self._install_cleanup(chronicle_id))
        if foreign := servers.foreign_db():
            # Сразу, а не после скачивания и сборки: базу хроники на чужом сервере не создаём (шаг «Запускаю базу…» откажет так же).
            return {"ok": False, "error": servers.foreign_db_error(foreign)}
        pin = self._install_pins[chronicle_id]
        template = paths.APP / "profiles" / f"{chronicle_id}.json"
        mods = chronicle_id in builder.pins()["chronicles"] and template.is_file()
        base = {"id": chronicle_id, "type": "mobius"}
        prof: dict = {}
        steps = [(f"Скачиваю {r['title']}…", lambda rid=r["id"]: runtimes.install(rid, progress=download_note))
                 for r in runtimes.status() if not r["installed"]]
        if not (paths.SERVERS / chronicle_id / pin["build"]).is_dir():
            steps.append(("Скачиваю исходники Mobius…",
                          lambda: builder.fetch_sources(chronicle_id, pin=pin, progress=lambda d, t: download_note(d, t, 25 * 2**20))))
        steps.append(("Собираю сервер — несколько минут…", lambda: builder.server_build(base)))

        def make_profile():
            if mods:
                t = json.loads(template.read_text(encoding="utf-8"))
                prof.update(t, client={**t["client"], "path": ""})  # клиент — следующим шагом: «Укажи папку клиента»
            else:
                taken = {q.get("database") for q in catalog.load_profiles().values()}
                if builder.database_name(chronicle_id) in taken:
                    builder.rename_database(chronicle_id, f"l2hub_{chronicle_id}")
                prof.update(builder.generic_profile(chronicle_id, pin["build"], pin))
        steps.append(("Готовлю профиль хроники…", make_profile))
        db_was_up = servers.db_running()
        if not paths.DB_DIR.exists():
            steps.append(("Создаю базу MariaDB…", builder.db_init))
        steps += [("Запускаю базу…", lambda: servers.start_db(base, note=job_note)),
                  ("Заливаю базу хроники и настраиваю сервер…", lambda: builder.server_setup(base))]

        def save_profile():
            paths.PROFILES.mkdir(parents=True, exist_ok=True)
            (paths.PROFILES / f"{chronicle_id}.json").write_text(json.dumps(prof, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
            self._install_failure_file(chronicle_id).unlink(missing_ok=True)
            if not db_was_up:
                servers.stop_db(base)
        steps.append(("Сохраняю профиль хроники…", save_profile))
        return self._start_job(chronicle_id, "install", steps, self._install_cleanup(chronicle_id, base, db_was_up))

    def _install_own(self, chronicle_id: str, folder: str | None, chronicle: str | None = None) -> dict:
        """«Подключить свою сборку»: копия, локальный режим и профиль по описанию вида из bundles.json.
        chronicle — хроника, к которой встаёт вариант сервера (профиль chronicle_id = <хроника>_<вид>)."""
        found = builder.detect_bundle(folder) if folder else None
        if not found:
            known = "; ".join(k["title"] for k in servers.bundle_kinds().values())
            return {"ok": False, "error": f"В {folder or 'этой папке'} нет сборки, которую L2Hub знает. Знает: {known}. "
                                          "Другие семейства L2J — следующими шагами."}
        kid, src = found
        kind = servers.bundle_kinds()[kid]
        prof: dict = {}

        def save_profile():
            if chronicle:
                prof["chronicle"] = chronicle
            paths.PROFILES.mkdir(parents=True, exist_ok=True)
            (paths.PROFILES / f"{chronicle_id}.json").write_text(json.dumps(prof, ensure_ascii=False, indent=2) + "\n",
                                                                 encoding="utf-8", newline="\n")
            self._install_failure_file(chronicle_id).unlink(missing_ok=True)
        if kind.get("runtime") != "ours":
            # У сборки-комбайна своя база, но онлайн, персонажей и права GM лаунчер читает клиентом MariaDB из рантаймов.
            steps = [("Скачиваю MariaDB (её клиентом лаунчер читает базу сборки)…", lambda: runtimes.install("mariadb", progress=download_note))
                     for r in runtimes.status() if r["id"] == "mariadb" and not r["installed"]]
            steps += [("Копирую сервер сборки…", lambda: prof.update(builder.import_bundle(chronicle_id, folder))),
                      ("Сохраняю профиль хроники…", save_profile)]
            return self._start_job(chronicle_id, "install", steps, self._install_cleanup(chronicle_id))

        # Сборка на нашей Java и MariaDB: байткод должен быть не новее нашей JDK — иначе не запустится.
        need, ours = builder.jar_java(src / kind["jar"]) if kind.get("jar") else None, builder.runtime_java()
        if need and ours and need > ours:
            return {"ok": False, "error": f"Сборке нужна Java {need}, а у L2Hub — Java {ours}: такую сборку пока не запустить."}
        if foreign := servers.foreign_db():
            return {"ok": False, "error": servers.foreign_db_error(foreign)}  # как у install: базу на чужом сервере не создаём
        base = {"id": chronicle_id, "type": "mobius"}
        db_was_up = servers.db_running()
        steps = [(f"Скачиваю {r['title']}…", lambda rid=r["id"]: runtimes.install(rid, progress=download_note)) for r in runtimes.status() if not r["installed"]]
        steps.append(("Копирую сервер сборки…", lambda: prof.update(builder.import_bundle(chronicle_id, folder))))

        mobius = kind.get("setup") == "mobius"

        def own_database():
            taken = {q.get("database") for q in catalog.load_profiles().values()}
            if mobius and prof["database"] in taken:
                builder.rename_database(chronicle_id, f"l2hub_{chronicle_id}")
                prof["database"] = f"l2hub_{chronicle_id}"
        steps.append(("Проверяю имя базы…", own_database))
        if not paths.DB_DIR.exists():
            steps.append(("Создаю базу MariaDB…", builder.db_init))
        # Mobius — как свежая сборка из исходников; другие виды (Lisvus) — по правилам описания вида.
        steps += [("Запускаю базу…", lambda: servers.start_db(base, note=job_note)),
                  ("Заливаю базу хроники и настраиваю сервер…", lambda: builder.server_setup(base) if mobius else builder.setup_rules(prof))]

        def shared_geodata():
            # Вариант сервера хроники: своей геодаты у сборки нет, а у основного сервера той же хроники она есть
            # (у C4 — скачанная для L2Solo) — тот же формат XX_YY.l2j, путь прописывается в конфиг сборки.
            spec = kind.get("geodata")
            main = catalog.load_profiles().get(chronicle) if chronicle else None
            if not spec or not main or any(servers.geodata_dir(prof).glob("*.l2j")):
                return
            src_dir = servers.geodata_dir(main)
            if any(src_dir.glob("*.l2j")):
                builder.set_key(catalog.server_dir(prof) / spec[0], spec[1], src_dir.as_posix())
        steps.append(("Геодата хроники…", shared_geodata))

        def finish():
            save_profile()
            if not db_was_up:
                servers.stop_db(base)
        steps.append(("Сохраняю профиль хроники…", finish))
        return self._start_job(chronicle_id, "install", steps, self._install_cleanup(chronicle_id, base, db_was_up))

    # ---------- Упавшая установка ----------

    def _install_failure_file(self, chronicle_id: str) -> Path:
        return paths.DATA / "logs" / f"install_{chronicle_id}.json"

    def _install_cleanup(self, chronicle_id: str, base: dict | None = None, db_was_up: bool = True):
        """Job.on_error установки. Запоминает, на чём упала (data/logs/install_<id>.json, трасса — install_<id>.log):
        «Обзор» неустановленной хроники держит ошибку до следующей попытки, а не трёхсекундную всплывашку. И гасит
        базу, если её подняла сама установка, — иначе MariaDB висит без хроники, а окно её не видит."""
        def on_error(job: Job, exc: Exception) -> None:
            record = self._install_failure_file(chronicle_id)
            if job.cancelled:
                record.unlink(missing_ok=True)  # отменил сам — не ошибка
            else:
                record.parent.mkdir(parents=True, exist_ok=True)
                trace = record.with_suffix(".log")
                trace.write_text(f"{time.strftime('%Y-%m-%d %H:%M:%S')} · L2Hub {__version__} · {chronicle_id}\n"
                                 f"Этап: {job.step}\nОшибка: {job.error}\n\n" + "".join(traceback.format_exception(exc)), encoding="utf-8")
                # Лог, на который ссылается сама ошибка (сборка Ant — servers\<id>\build.log), полезнее трассы Python.
                ref = re.search(r"[A-Za-z]:\\[^\s,;«»\"']+\.(?:log|err)\b", job.error or "")
                log = ref.group(0) if ref and Path(ref.group(0)).is_file() else str(trace)
                record.write_text(json.dumps({"at": time.strftime("%Y-%m-%d %H:%M"), "step": job.step, "error": job.error, "log": log},
                                             ensure_ascii=False, indent=2), encoding="utf-8")
            if not db_was_up and base is not None:
                servers.stop_db(base)
        return on_error

    def install_failure(self, chronicle_id: str, lines: int = 0) -> dict | None:
        """Последняя упавшая установка хроники: когда, на каком этапе, ошибка и лог; lines — приложить хвост лога."""
        f = self._install_failure_file(chronicle_id)
        try:
            r = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return None
        if lines:
            try:
                raw = Path(r["log"]).read_bytes()[-200_000:]
            except OSError:
                raw = b""
            text = raw.decode("utf-8", errors="replace")
            if text.count("�") > 2:  # Ant пишет вывод javac в кодировке Windows
                text = raw.decode("cp1251", errors="replace")
            r["tail"] = text.splitlines()[-lines:]
        return r

    def install_log_open(self, chronicle_id: str) -> dict:
        r = self.install_failure(chronicle_id)
        if not r or not Path(r["log"]).is_file():
            return {"ok": False, "error": "Лога упавшей установки нет."}
        os.startfile(r["log"])  # noqa: S606 — наш лог в папке данных или сборки
        return {"ok": True}

    def _install_checks(self, chronicle_id: str) -> list[dict]:
        """«Проверить всё» у неустановленной хроники: что мешает установке (у установленной — health.diagnostics)."""
        rows: list[dict] = []

        def add(status, title, detail="", hint=""):
            rows.append({"status": status, "title": title, "detail": detail, "hint": hint})

        c = next((x for x in catalog.load_catalog() if x["id"] == chronicle_id), {})
        fail = self.install_failure(chronicle_id)
        if fail:
            add("bad", "Прошлая установка", f"{fail['at']}, этап «{fail['step']}»: {fail['error']}",
                "" if fail["log"] in fail["error"] else f"лог — {fail['log']}")
        bad = paths.check_home(paths.HOME)
        add("bad" if bad else "ok", "Папка данных", bad or str(paths.HOME))
        free = shutil.disk_usage(paths.HOME.anchor).free / 2**30
        add("ok" if free >= 10 else "warn", "Место на диске", f"свободно {free:.1f} ГБ".replace(".", ","),
            "" if free >= 10 else "серверу с базой и бэкапами нужно 3–6 ГБ, геодате — ещё до 2 ГБ")
        for r in runtimes.status("l2solo" if c.get("server") == "l2solo" else "mobius"):
            add("ok" if r["installed"] else "na", r["title"], "стоит" if r["installed"] else "скачается при установке")
        if c.get("server") == "mobius":
            alone = self.db_alone()
            if foreign := servers.foreign_db():
                add("bad", "Порт базы 3306", servers.db_holder_text(foreign),
                    "Пока порт занят, установка не начнётся: останови ту базу или службу (MySQL, XAMPP, OpenServer и т. п.)")
            if not paths.DB_DIR.exists():
                add("na", "База MariaDB", "создастся при установке")
            elif alone:
                add("warn", "База MariaDB", f"работает без сервера, порт {alone['port']}", "погасить — меню у кнопки ▾ → «Остановить базу»")
            else:
                add("ok", "База MariaDB", "работает" if servers.our_db_running() else "создана, сейчас выключена")
            build = c.get("build")
            if build:
                src = paths.SERVERS / chronicle_id / build
                add("ok" if src.is_dir() else "na", "Исходники Mobius", str(src) if src.is_dir() else "скачаются при установке")
        return rows

    def l2solo_client_open(self, what: str) -> dict:
        """Страница их раздачи клиента C4 или client mod (ссылки из l2solo_pin.json) — в браузере. Мы не раздаём."""
        src = l2solo.client_sources().get(what)
        if not src:
            return {"ok": False, "error": f"Нет такой раздачи: {what}"}
        os.startfile(src["url"])  # noqa: S606 — адрес из нашего l2solo_pin.json
        return {"ok": True}

    def pick_folder(self) -> dict:
        """Окно выбора папки Windows — для мастера (папка La2offline); в devserver нет."""
        if not self._window:
            return {"ok": False, "error": "Выбор папки — только в окне L2Hub; в дев-режиме впиши путь руками."}
        import webview  # noqa: PLC0415 — только в окне

        picked = self._window.create_file_dialog(webview.FileDialog.FOLDER)
        return {"ok": True, "path": picked[0]} if picked else {"ok": False, "cancelled": True}

    def find_clients(self, refresh: bool = False) -> dict:
        """Клиенты Lineage II на локальных дисках (clients.py) — для «указать клиент»; обход — до 25 с, кэш на сеанс окна."""
        if refresh or self._clients is None:
            self._clients = clients.find()
        return {"ok": True, **self._clients}

    def pick_client(self, chronicle_id: str) -> dict:
        """Папка клиента через окно выбора папки Windows (только в окне, не в devserver)."""
        if not self._window:
            return {"ok": False, "error": "Выбор папки — только в окне L2Hub."}
        import webview  # noqa: PLC0415 — только в окне

        picked = self._window.create_file_dialog(webview.FileDialog.FOLDER)
        if not picked:
            return {"ok": False, "cancelled": True}
        return self.set_client_path(chronicle_id, picked[0])

    def set_client_path(self, chronicle_id: str, folder: str) -> dict:
        """Записать в профиль папку клиента. Можно указать и сам клиент, и его system: ищем exe профиля
        (system\\L2.exe и т. п.), затем L2.bin — у части клиентов вместо L2.exe."""
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            # Клиент C4 — их (протокол 656) с их client mod: l2solo.client_check узнаёт его по отпечатку и предупреждает.
            r = l2solo.client_check(folder)
            if r["ok"]:
                data = json.loads((paths.PROFILES / f"{chronicle_id}.json").read_text(encoding="utf-8"))
                data["client"].update(path=r["path"], exe=r["exe"])
                (paths.PROFILES / f"{chronicle_id}.json").write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
            return r
        if clientsys.is_4game(p):
            return self._set_4game_client(chronicle_id, p, Path(folder))
        exe = p["client"]["exe"]
        here = Path(folder)
        # Указали саму папку системы с L2.exe (system, La2system, system_ru…) — она и есть система клиента, и она
        # главнее exe из профиля: рядом в клиенте может лежать другая система (у La2offline — штатная system NCSoft).
        own_system = [(here.parent, f"{here.name}\\{name}") for name in clientsys.EXES if (here / name).is_file()]
        tries = list(own_system)
        for root in (here, here.parent):
            candidates = [exe, str(Path(exe).with_name("L2.bin"))]
            if h5client.is_h5(p) and Path(exe).name.lower() == "l2.bin":
                candidates.append(str(Path(exe).with_name("L2.exe")))
            tries.extend((root, cand) for cand in dict.fromkeys(candidates))
            # В шаблоне High Five указана system_ru, у нового клиента часто есть только system.
            if other := h5client.other_system(p, root):
                tries.append((root, str(other)))
        for root, candidate in tries:
            if (root / candidate).is_file():
                fields = {"path": str(root), "exe": candidate}
                if h5client.is_h5(p) and Path(candidate).parent != Path(exe).parent:
                    fields["system"] = Path(candidate).parent.name
                self._write_client(chronicle_id, **fields)
                return {"ok": True, **fields}
        return {"ok": False, "error": f"В {folder} нет {exe}: укажи папку клиента, где лежит system."}

    def _write_client(self, chronicle_id: str, **fields) -> None:
        path = paths.PROFILES / f"{chronicle_id}.json"
        data = json.loads(path.read_text(encoding="utf-8"))
        data["client"].update(fields)
        # LF, как в репозитории: у автора профили — в git.
        path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")

    def _set_4game_client(self, chronicle_id: str, p: dict, here: Path) -> dict:
        """Клиент 4game (Classic, Essence): папка клиента или его системы. Система — та, что в профиле (system_ru
        у русского), если она есть в этом клиенте, иначе штатная system; L2Hub.ini лаунчер делает сам из её L2.ini."""
        if clientsys.ready_4game(here):
            root, system = here.parent, here.name
        else:
            root = here
            want = Path(p["client"].get("exe") or "system\\L2.exe").parent.name or "system"
            system = next((name for name in (want, "system", "system_ru") if clientsys.ready_4game(root / name)), "system")
        exe = clientsys.executable_name(root / system)
        if not exe:
            return {"ok": False, "error": f"В {here} не нашлась система 4game. Выбери папку с L2.exe или L2.bin и файлом L2.ini либо L2Hub.ini."}
        try:
            clientsys.ensure_ini(root / system)
        except (OSError, ValueError) as e:
            return {"ok": False, "error": f"Не получилось сделать {clientsys.INI}: {e}"}
        fields = {"path": str(root), "exe": f"{system}\\{exe}", "ini": f"{system}\\{clientsys.INI}"}
        if fields["exe"] != p["client"].get("exe"):
            fields["system"] = clientsys.describe(system)
        self._write_client(chronicle_id, **fields)
        return {"ok": True, "path": str(root), "exe": fields["exe"]}

    def client_language(self, chronicle_id: str) -> dict:
        """Язык 4game. У High Five можно выбрать уже установленную вторую систему без переделки клиента."""
        p = catalog.profile(chronicle_id)
        c = p.get("client") or {}
        root = Path(c.get("path") or "")
        if not clientsys.is_4game(p):
            if c.get("path") and h5client.other_system(p, root):
                return {"ok": True, "supported": True, "h5": True, "client": True,
                        "current": clientsys.language(Path(c["exe"]).parent.name), "ruReady": True}
            return {"ok": True, "supported": False}
        return {"ok": True, "supported": True, "ruTextsSupported": p.get("chronicle", chronicle_id) == "ess_crow",
                "client": bool(c.get("path")), "current": clientsys.language(Path(c["exe"]).parent.name),
                "ruReady": bool(c.get("path")) and clientsys.ready_4game(root / "system_ru")}

    def set_client_language(self, chronicle_id: str, lang: str, ru_folder: str | None = None) -> dict:
        p = catalog.profile(chronicle_id)
        if h5client.is_h5(p) and not clientsys.is_4game(p) and not ru_folder and p["client"].get("path"):
            other = h5client.other_system(p, Path(p["client"]["path"]))
            if not other or clientsys.language(other.parent.name) != lang:
                return {"ok": False, "error": "Вторая система High Five недоступна. Проверь папку клиента."}
            steps = [("Записываю профиль…", lambda: self._write_client(chronicle_id, exe=str(other), system=other.parent.name))]
            return self._start_job(chronicle_id, "client", steps)
        if lang not in ("ru", "en") or not clientsys.is_4game(p):
            return {"ok": False, "error": "Язык выбирается только у клиентов 4game (Classic, Essence): ru или en"}
        if not p["client"].get("path"):
            return {"ok": False, "error": "Сначала укажи папку клиента"}
        if ru_folder and (lang != "ru" or p.get("chronicle", chronicle_id) != "ess_crow"):
            return {"ok": False, "error": "Импорт русских DAT доступен для клиента Essence 542."}
        if ru_folder and servers.part_process(p, "client"):
            return {"ok": False, "error": "Закрой клиент перед подключением русских текстов."}
        root = Path(p["client"]["path"])
        system = "system_ru" if lang == "ru" else "system"
        target = root / system
        new_copy = lang == "ru" and not target.exists()
        if not new_copy and not clientsys.ready_4game(target):
            return {"ok": False, "error": f"Папка {system} неполная. Нужны L2.exe или L2.bin и один из файлов L2.ini или L2Hub.ini."}
        steps = []
        if ru_folder:
            backup = servers.CLIENT_BACKUPS / chronicle_id / datetime.now().strftime("ru-%Y-%m-%d_%H-%M-%S-%f") / system

            def report(result):
                if job := getattr(_tls, "job", None):
                    job.client_import = result

            steps.append(("Подключаю русские тексты клиента…",
                          lambda: clientsys.make_system_ru(root, ru_files=Path(ru_folder), base="Europe", out=job_note,
                                                           backup=backup, report=report)))
        elif new_copy:
            # Копия штатной system с языком Russia: ввод кириллицей, тексты — Europe (своих русских у EU-клиента нет).
            steps.append(("Делаю system_ru — копию системы с русским языком…", lambda: clientsys.make_system_ru(root, base="Europe", out=job_note)))

        def selected_exe():
            if exe := clientsys.executable_name(target):
                return exe
            raise ValueError(f"В папке {system} нет L2.exe или L2.bin. Профиль не изменён.")

        def prepare_ini():
            if new_copy:
                self._clients = None  # При следующем поиске показать и новую папку.
            selected_exe()
            try:
                clientsys.ensure_ini(target)
            except (OSError, ValueError) as e:
                raise ValueError(f"Не удалось подготовить L2Hub.ini в {system}. Профиль не изменён. "
                                 f"Повтори выбор языка в разделе «Клиент и сеть». {e}") from e

        steps += [(f"Готовлю {clientsys.INI}…", prepare_ini),
                  ("Записываю профиль…", lambda: self._write_client(chronicle_id, exe=f"{system}\\{selected_exe()}", ini=f"{system}\\{clientsys.INI}",
                                                                    system=clientsys.describe(system)))]
        return self._start_job(chronicle_id, "client", steps)

    # ---------- Персонажи и права GM ----------

    def characters(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return l2solo.characters(p)
        if reason := _db_refusal(p):
            return {"ok": False, "error": reason}
        rows = servers.db_query(p, f"SELECT char_name, account_name, level, accesslevel, online FROM characters WHERE {servers.not_phantom_sql(p)} ORDER BY lastAccess DESC")
        return {"ok": True, "levels": _access_levels(p), "items": [
            {"name": n, "account": a, "level": int(lvl), "access": int(acc), "online": online == "1"} for n, a, lvl, acc, online in rows]}

    def set_access(self, chronicle_id: str, char_name: str, level: int) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return {"ok": False, "error": "В L2Solo права GM не нужны: админка .admin открыта всем."}
        level = int(level)
        if not CHAR_NAME_RE.match(char_name) or level not in _access_levels(p):
            return {"ok": False, "error": "Неверное имя персонажа или уровень."}
        if reason := _db_refusal(p):
            return {"ok": False, "error": reason}  # запись при выключенном гейме идёт прямо в базу: в чужую — нельзя
        rows = servers.db_query(p, f"SELECT online FROM characters WHERE char_name='{char_name}'")
        if not rows:
            return {"ok": False, "error": f"Персонажа {char_name} нет."}
        if rows[0][0] == "1":
            return {"ok": False, "error": f"{char_name} в игре: сервер затрёт права при сохранении. Выйди персонажем и повтори."}
        if rows[0][0] != "0":
            return {"ok": False, "error": f"{char_name} стоит в мире без хозяина — под ИИ или с лавкой: сервер затрёт права при сохранении. Войди этим персонажем, выйди и повтори."}
        servers.db_query(p, f"UPDATE characters SET accesslevel={level} WHERE char_name='{char_name}'")
        return {"ok": True}

    def alts(self, chronicle_id: str) -> dict:
        """Герои под ИИ: общий режим, аккаунты и персонажи с их исключениями. Не наша хроника — supported: false."""
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p) or (on := alts.switch(p)) is None:
            return {"ok": True, "supported": False}
        if reason := _db_refusal(p):
            return {"ok": False, "error": reason}
        data = alts.read(p)
        classes = _class_names(p)
        for account in data["accounts"]:
            for ch in account["chars"]:
                ch["class"] = classes.get(ch["class"], "")
        return {"ok": True, "supported": True, "enabled": on, **data}

    def set_alts(self, chronicle_id: str, scope: str, target: str, field: str, value: bool | None) -> dict:
        """Одно поле одного уровня; None — «как выше». Сервер прочтёт при следующей команде, перезапуск не нужен."""
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p) or alts.switch(p) is None:
            return {"ok": False, "error": "В этой сборке нет героев под ИИ."}
        if reason := _db_refusal(p):
            return {"ok": False, "error": reason}
        error = alts.save(p, scope, target, field, value)
        return {"ok": False, "error": error} if error else {"ok": True}

    # ---------- Охотники-фантомы ----------

    def hunters(self, chronicle_id: str) -> dict:
        """Режим охотников и их прогресс: уровень и класс из базы (если она запущена)."""
        p = catalog.profile(chronicle_id)
        game = catalog.server_dir(p) / "game"
        ini = game / "config" / "Custom" / HUNTERS_INI
        data = game / "data" / "L2HubPhantoms.xml"
        if not ini.is_file() or not data.is_file():
            return {"ok": False, "error": "В этой сборке нет пешек-фантомов."}
        phantoms = list(ET.parse(data).getroot().iter("phantom"))
        # Набор населения: в таблице — ключи пешек, в базе и в мире — имена набора.
        world_names = population.names(game)
        names = [world_names.get(el.get("name"), el.get("name")) for el in phantoms if el.get("kind") == "hunter"]
        # Секретные (kind="reaper" — Танатос, решение автора 2026-10-23): в окне только строка-глюк последней в «Населении» (world.js,
        # secretRows) — без имени и данных, с еле видным уровнем. Есть, пока охотники не выключены: без них его нет и в мире.
        secret = [el for el in phantoms if el.get("kind") not in (None, "hunter", "companion")]
        classes = _class_names(p)
        items = {n: {"name": n, "level": None, "cls": ""} for n in names}
        db = servers.db_ready(p)
        running = self.running() == chronicle_id
        players = None
        if db and names:
            rows = servers.db_query(p, f"SELECT char_name, level, classid FROM characters WHERE account_name='{servers.phantom_account(p)}'")
            for name, level, class_id in rows:
                if name in items:
                    items[name].update(level=int(level), cls=classes.get(int(class_id), class_id))
            if running:
                players = int(servers.db_query(p, f"SELECT COUNT(*) FROM characters WHERE online=1 AND {servers.not_phantom_sql(p)}")[0][0])
        live = _hunters_status(game) if running else None
        # Когда сервер последний раз писал состояние: окно видит и свежесть, и «перестал отвечать» (файл старше минуты — live нет).
        live_at = None
        if running:
            try:
                live_at = int((game / "log" / HUNTERS_STATUS).stat().st_mtime * 1000)
            except OSError:
                pass
        for h in (live or {}).get("hunters", []):
            item = items.get(h.get("name"))
            if item is None or not h.get("online"):
                continue
            item.update(level=h.get("level", item["level"]), cls=classes.get(h.get("classId"), item["cls"]), adena=h.get("adena", 0), phase=h.get("phase", ""),
                        spot=h.get("spot", ""), town=h.get("town", ""), party=h.get("party", ""), partyMembers=h.get("partyMembers") or [], store=h.get("store"),
                        strategy=h.get("strategy"), nextThink=h.get("nextThink"), mood=h.get("mood", ""), relations=h.get("relations") or [],
                        rival=h.get("rival"), quarrels=h.get("quarrels"),
                        earnedPerHour=h.get("earnedPerHour"), quest=h.get("quest"), realQuest=h.get("realQuest", ""), professionDue=h.get("professionDue"),
                        activity=h.get("activity"),  # PvP-ивент, рейд, сезонное событие — docs/PHANTOMS.md, после 4.34
                        goal=h.get("goal", ""),  # цель от мозга-стратега, docs/MIND.md, «Шаг 3 — как сделано»
                        # клан и одиночка — docs/PHANTOMS.md, 4.50
                        clan=h.get("clan", ""), clanLevel=h.get("clanLevel"), clanLeader=bool(h.get("clanLeader")), hunterClan=bool(h.get("hunterClan")),
                        clanWar=h.get("clanWar", ""), clanWarScore=h.get("clanWarScore", ""),  # война кланов — 4.50, этапы 3 и 4
                        clanWarPlayer=bool(h.get("clanWarPlayer")),
                        loner=bool(h.get("loner")))
        mode = _ini_value(ini, "HuntersMode", "ALWAYS").upper()
        live_secret = {h.get("name"): h for h in (live or {}).get("hunters", []) if h.get("secret")}
        hidden = [] if mode == "OFF" else [
            {"name": "", "secret": True, "level": live_secret.get(el.get("name"), {}).get("level") or next(
                (int(g.get("minLevel")) for g in el.iter("gear") if (g.get("minLevel") or "").isdigit()), None)} for el in secret]
        world = _world_now(game)
        # Рейтинг Зачистки (Essence, блок purge — classic-essence): секретный фантом там охотник с именем — в окне без имени.
        secret_names = {el.get("name") for el in secret}
        for zone in ((world or {}).get("purge") or {}).get("zones", []):
            for row in (zone.get("top") or []) + (zone.get("players") or []):
                if row.get("name") in secret_names:
                    row.update(name="", secret=True)
        return {"ok": True, "mode": mode, "db": db, "running": running, "live": live is not None,
                "liveAt": live_at, "players": players, "strategy": _strategy_info(p, game, len(names)), "world": world,
                "worldTime": (live or {}).get("world"),  # день мира и темп (PhantomWorldTime): модуль старше 1.6.1 их не пишет
                "items": sorted(items.values(), key=lambda x: (-(x["level"] or 0), x["name"])) + hidden}

    def companions(self, chronicle_id: str) -> dict:
        """Напарники-фантомы, только чтение: роль, прозвища, путь класса и характер — из данных сервера, уровень и класс — из базы.
        Управляют ими в игре (.buddy, Alt+B, чат), из окна — нечем."""
        p = catalog.profile(chronicle_id)
        game = catalog.server_dir(p) / "game"
        data = game / "data" / "L2HubPhantoms.xml"
        if not data.is_file():
            return {"ok": False, "error": "В этой сборке нет напарников-фантомов."}
        classes = _class_names(p)
        try:
            personas = json.loads((game / "data" / "L2HubPhantomPersonas.json").read_text(encoding="utf-8")).get("personas", {})
        except (OSError, ValueError):
            personas = {}
        items = []
        for el in ET.parse(data).getroot().iter("phantom"):
            if el.get("kind", "companion") != "companion":  # охотники — в «Населении», секретные (Танатос) — нигде
                continue
            per = personas.get(el.get("name"), {})
            items.append({"name": el.get("name"), "role": el.get("role", ""), "profile": el.get("profile", ""), "aliases": [a for a in el.get("aliases", "").split(";") if a],
                          "classPath": [classes.get(int(i), i) for i in el.get("classes", "").split(",") if i.strip().isdigit()],
                          "race": per.get("race", ""), "traits": per.get("traits", ""), "activity": per.get("activity", ""),
                          "level": None, "cls": "", "online": False, "owner": "", "mode": "", "armed": False, "mana": False})
        # С кем ходит и в каком режиме — от работающего сервера (PhantomCompanionManager.mapStatus); модуль старше 1.7.0 режима не пишет.
        stored = population.companion_names(game)  # имя в мире: набор населения, своё в настройках или данное сервером взамен занятого
        now = {c.get("name"): c for c in ((_hunters_status(game) if self.running() == chronicle_id else None) or {}).get("companions", [])}
        for item in items:
            item["name"] = stored.get(item["profile"]) or item["name"]
            live = now.get(item["name"]) or {}
            item.update(owner=live.get("owner") or "", mode=live.get("mode") or "", armed=bool(live.get("armed")), mana=bool(live.get("mana")))
        db = servers.db_ready(p)
        if db and items:
            names = {i["name"]: i for i in items}
            for name, level, class_id, online in servers.db_query(p, f"SELECT char_name, level, classid, online FROM characters WHERE account_name='{servers.phantom_account(p)}'"):
                if name in names:
                    names[name].update(level=int(level), cls=classes.get(int(class_id), class_id), online=online == "1")
        return {"ok": True, "db": db, "items": items}

    def restart_needed(self, chronicle_id: str) -> dict:
        """Конфиги гейма, сохранённые после старта гейм-сервера: сервер прочтёт их только после перезапуска.
        PhantomHunters.ini не в счёт — его сервер перечитывает на ходу."""
        p = catalog.profile(chronicle_id)
        proc = servers.part_process(p, "game")
        try:
            started = proc.create_time() if proc else None
        except Exception:  # noqa: BLE001 — процесс успел завершиться
            started = None
        if started is None:
            return {"ok": True, "running": False, "files": []}
        server = catalog.server_dir(p)
        cfg = server / "game" / "config"
        files = [f.relative_to(cfg).as_posix() for f in configs.config_files(server, "game", configs.pattern(p))
                 if f.name not in LIVE_CONFIGS and f.stat().st_mtime > started]
        return {"ok": True, "running": True, "files": files}

    def set_hunter_strategy(self, chronicle_id: str, settings: dict) -> dict:
        """Мозги-стратег: when — OFF (выключен), WITH_PLAYERS или ALWAYS, и частоты. Сервер перечитывает PhantomHunters.ini на ходу."""
        try:
            when = str(settings.get("when", "")).upper()
            if when != "OFF" and when not in STRATEGY_WHEN:
                raise ValueError(f"неизвестный режим {when}")
            edits = [("HunterStrategy", "False" if when == "OFF" else "True")]
            if when != "OFF":
                edits.append(("HunterStrategyWhen", when))
            for key, (label, lo, hi, _) in STRATEGY_NUMBERS.items():
                value = str(settings.get(key, "")).strip()
                if not re.fullmatch(r"\d{1,3}", value) or not lo <= int(value) <= hi:
                    raise ValueError(f"{label} — целое от {lo} до {hi}")
                edits.append((key, str(int(value))))
        except (KeyError, TypeError, ValueError) as e:
            return {"ok": False, "error": f"Не сохранил: {e}"}
        return self.save_settings(chronicle_id, [{"part": "game", "file": HUNTERS_INI, "key": k, "value": val} for k, val in edits])

    def set_hunters_mode(self, chronicle_id: str, mode: str) -> dict:
        if mode not in HUNTER_MODES:
            return {"ok": False, "error": f"Неизвестный режим: {mode}"}
        return self.save_settings(chronicle_id, [{"part": "game", "file": HUNTERS_INI, "key": "HuntersMode", "value": mode}])

    def reset_hunters(self, chronicle_id: str, names: list[str]) -> dict:
        """Сброс прогресса: сервер удалит охотников из базы, и они начнут с 1 уровня. Запущен — в течение 10 с, нет — при старте."""
        if names != ["ALL"] and (not names or not all(CHAR_NAME_RE.match(n) for n in names)):
            return {"ok": False, "error": "Неверные имена пешек."}
        p = catalog.profile(chronicle_id)
        ini = catalog.server_dir(p) / "game" / "config" / "Custom" / HUNTERS_INI
        if not ini.is_file():
            return {"ok": False, "error": "В этой сборке нет пешек-фантомов."}
        def backup():
            try:
                backups.make(p, "before-reset")  # сервер удалит охотников из базы — откат будет к этому бэкапу
            except Exception as e:  # noqa: BLE001
                raise RuntimeError(f"сброс отменён: не получился бэкап базы ({e})") from e

        def write():
            next_id = int(_ini_value(ini, "HuntersResetId", "0") or 0) + 1
            r = self.save_settings(chronicle_id, [{"part": "game", "file": HUNTERS_INI, "key": "HuntersReset", "value": ",".join(names)},
                                                  {"part": "game", "file": HUNTERS_INI, "key": "HuntersResetId", "value": str(next_id)}])
            if not r["ok"]:
                raise RuntimeError(r["error"])

        # Шагами задачи, а не в потоке вызова (аудит 2026-11-09): бэкап сам поднимает и гасит базу, и «Играть» в это время
        # получил бы базу, которую дамп потом выключит из-под логина и гейма. В очереди старт получит «Подожди».
        return self._start_job(chronicle_id, "huntersreset", [("Бэкап базы…", backup), ("Записываю сброс пешек…", write)])

    # ---------- Мозги фейков ----------

    def brain_settings(self, chronicle_id: str) -> dict:
        """Какая модель отвечает за фейков и фантомов (облако или своя), есть ли ключ, расход."""
        p = catalog.profile(chronicle_id)
        if not servers.brain_port(p):
            return {"ok": False, "error": "У этой хроники нет мозгов фейков."}
        s = brain.load_settings(p.get("brain", {}))
        return {"ok": True, "settings": s, "key": bool(brain.read_key(s)), "keyPath": str(brain.BRAIN_DIR / s["api"]["keyFile"]),
                "keyEnv": bool(os.environ.get("DEEPSEEK_API_KEY")), "usage": brain.usage_summary(s), "bench": brain.read_bench(),
                "enabled": modes.brains_enabled(p)}  # главный выключатель: False — выключены, None — у сборки его нет

    def brain_bench(self, chronicle_id: str) -> dict:
        """«Потянет ли этот ПК»: замер своей модели по сохранённым настройкам (brain.bench, около полуминуты)."""
        if not servers.brain_port(catalog.profile(chronicle_id)):
            return {"ok": False, "error": "У этой хроники нет мозгов фейков."}
        try:
            return {"ok": True, "bench": brain.bench(chronicle_id)}
        except Exception as e:  # noqa: BLE001 — нет модели, не тот сервер
            return {"ok": False, "error": str(e)}

    def save_brain_key(self, chronicle_id: str, key: str) -> dict:
        """Записать ключ облака в файл ключа из сохранённых настроек (api.keyFile). Обратно ключ не отдаётся ни здесь, ни в brain_settings:
        окно знает только «есть / нет». Прежний ключ не пропадает — он в <файл>.prev, откат — переименовать обратно."""
        p = catalog.profile(chronicle_id)
        if not servers.brain_port(p):
            return {"ok": False, "error": "У этой хроники нет мозгов фейков."}
        key = str(key or "").strip()
        if not 8 <= len(key) <= 512 or not all(33 <= ord(c) <= 126 for c in key):
            return {"ok": False, "error": "Ключ — одна строка из латиницы, цифр и знаков, без пробелов, от 8 до 512 символов."}
        path = brain.BRAIN_DIR / brain.load_settings(p.get("brain", {}))["api"]["keyFile"]
        brain.BRAIN_DIR.mkdir(parents=True, exist_ok=True)
        tmp = path.with_name(path.name + ".tmp")
        tmp.write_text(key + "\n", encoding="utf-8")
        if path.exists() and path.read_text(encoding="utf-8").strip() != key:
            path.replace(path.with_name(path.name + ".prev"))
        paths.swap_in(tmp, path)
        return {"ok": True, "keyFile": path.name, "keyEnv": bool(os.environ.get("DEEPSEEK_API_KEY"))}

    def save_brain_settings(self, chronicle_id: str, settings: dict) -> dict:
        """Сохранить выбор модели: сервис мозгов подхватит его со следующей реплики, без перезапуска."""
        try:
            clean = {"mode": settings["mode"], "maxTokens": int(settings["maxTokens"]),
                     "priceIn": float(settings.get("priceIn") or 0), "priceOut": float(settings.get("priceOut") or 0)}
            if clean["mode"] not in brain.MODES:
                raise ValueError("режим — api или local")
            if not 16 <= clean["maxTokens"] <= 1024:
                raise ValueError("длина ответа — от 16 до 1024 токенов")
            if not (0 <= clean["priceIn"] <= 1000 and 0 <= clean["priceOut"] <= 1000):
                raise ValueError("цена — от 0 до 1000 $ за миллион токенов")
            for mode in brain.MODES:
                part = settings.get(mode) or {}
                url, model = str(part.get("baseUrl", "")).strip(), str(part.get("model", "")).strip()
                if not BRAIN_URL_RE.match(url):
                    raise ValueError(f"адрес {mode}: нужен http://… или https://…")
                if len(model) > 120 or any(c in model for c in "\r\n\t"):
                    raise ValueError(f"модель {mode}: слишком длинное имя")
                clean[mode] = {"baseUrl": url, "model": model}
            key_file = str((settings.get("api") or {}).get("keyFile") or brain.KEY_FILE.name)
            if not brain.KEY_NAME_RE.match(key_file):
                raise ValueError("файл ключа — имя вида deepseek.key")
            clean["api"]["keyFile"] = key_file
            ext = settings.get("extended") or {}
            clean["extended"] = {"enabled": bool(ext.get("enabled")), "dailyUsd": float(ext.get("dailyUsd", brain.EXT_DEFAULT["dailyUsd"])),
                                 "focusMax": int(ext.get("focusMax", brain.EXT_DEFAULT["focusMax"]))}
            if not 0 <= clean["extended"]["dailyUsd"] <= 100:
                raise ValueError("лимит в день — от 0 до 100 $")
            if not 1 <= clean["extended"]["focusMax"] <= 10:
                raise ValueError("умных пешек рядом — от 1 до 10")
            voice = settings.get("voice") or {}
            clean["voice"] = {k: bool(voice.get(k, on)) for k, on in brain.VOICE_DEFAULT.items()}
        except (KeyError, TypeError, ValueError) as e:
            return {"ok": False, "error": f"Не сохранил: {e}"}
        brain.BRAIN_DIR.mkdir(parents=True, exist_ok=True)
        tmp = brain.SETTINGS_FILE.with_suffix(".tmp")
        tmp.write_text(json.dumps(clean, ensure_ascii=False, indent=1), encoding="utf-8")
        tmp.replace(brain.SETTINGS_FILE)
        # Тумблер «Расширенное обдумывание» — и серверам: PhantomHunters.ini перечитывается на ходу (у работающего мира — сразу).
        for pid in catalog.load_profiles():
            modes.sync_mind(catalog.profile(pid))
        return {"ok": True}

    def brain_models(self, chronicle_id: str, mode: str, base_url: str) -> dict:
        """Модели по адресу (GET /models): что загружено в LM Studio или Ollama, что доступно по ключу в облаке."""
        if mode not in brain.MODES or not BRAIN_URL_RE.match(base_url or ""):
            return {"ok": False, "error": "Нужен адрес вида http://127.0.0.1:1234/v1"}
        p = catalog.profile(chronicle_id)
        key = ""
        if mode == "api":
            settings = brain.load_settings(p.get("brain", {}))
            # Ключ — только на сохранённый адрес: иначе ключ прежнего провайдера ушёл бы на адрес из несохранённой формы (аудит 2026-11-09).
            if base_url.strip().rstrip("/").lower() == str(settings["api"]["baseUrl"]).strip().rstrip("/").lower():
                key = brain.read_key(settings)
        try:
            return {"ok": True, "models": brain.list_models(base_url, key)}
        except Exception as e:  # noqa: BLE001 — сеть, HTTP, не тот сервер
            hint = " Запущен ли LM Studio (Developer → Start Server) или Ollama?" if mode == "local" else ""
            return {"ok": False, "error": f"Не достучался до {base_url}: {e}.{hint}"}

    def brain_test(self, chronicle_id: str) -> dict:
        """Пробный запрос к выбранной модели по сохранённым настройкам: ответ и время."""
        started = time.monotonic()
        try:
            b = brain.Brain(chronicle_id)
            reply = b.call_llm([{"role": "system", "content": "Ты — проверка связи игрового сервера. Отвечай очень коротко, по-русски."},
                                {"role": "user", "content": "Связь есть? Ответь двумя-тремя словами."}])
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}
        return {"ok": True, "reply": " ".join(reply.split())[:200] or "(пустой ответ)", "ms": int((time.monotonic() - started) * 1000),
                "mode": b.cfg["mode"], "model": b.cfg["model"] or "(загруженная)"}

    def mind_view(self, chronicle_id: str) -> dict:
        """«Разум»: лента решений стратега с итогами, опыт и выводы охотников, разговоры фантомов — из базы мозгов, и без сервера."""
        p = catalog.profile(chronicle_id)
        if not servers.brain_port(p):
            return {"ok": False, "error": "У этой хроники нет мозгов фейков."}
        try:
            v = brain.mind_view(chronicle_id)
            secret = _secret_phantoms(p)
        except Exception as e:  # noqa: BLE001 — база занята дольше таймаута, битая
            return {"ok": False, "error": f"База мозгов не читается: {e}"}
        # Секретных — ни в ленте, ни в выводах, ни в памяти (их разговоры с игроками — тоже).
        v["feed"] = [x for x in v["feed"] if x["fpc"] not in secret]
        v["extNow"] = [x for x in v["extNow"] if x not in secret]
        v["hunters"] = [x for x in v["hunters"] if x["fpc"] not in secret]
        v["talks"] = [x for x in v["talks"] if x["fpc"] not in secret and x["player"] not in secret]
        # Пешки рассказывают о секретном и другим: строки и заметки с его именем в окно не идут.
        names = [x.lower() for x in secret]
        for talk in v["talks"]:
            talk["recent"] = [x for x in talk["recent"] if not any(n in x["text"].lower() for n in names)]
            if talk["note"] and any(n in talk["note"]["text"].lower() for n in names):
                talk["note"] = None
        return {"ok": True, **v}

    def mind_forget(self, chronicle_id: str, kind: str, fpc: str, player: str = "") -> dict:
        """«Забыть» разговор фантома с игроком (talk) или опыт охотника (lessons): строки уходят в архив базы мозгов, не стираются."""
        p = catalog.profile(chronicle_id)
        if not servers.brain_port(p):
            return {"ok": False, "error": "У этой хроники нет мозгов фейков."}
        try:
            if {fpc, player} & _secret_phantoms(p):
                raise ValueError("такого в памяти нет")
            return {"ok": True, "lines": brain.mind_forget(chronicle_id, kind, fpc, player)}
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": f"Не забыл: {e}"}

    # ---------- Пульт L2Solo (C4): карта мира, рейты, LLM, вайп ----------

    def _l2solo(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        if not l2solo.is_l2solo(p):
            raise ValueError(f"{chronicle_id} — не L2Solo")
        return p

    def l2solo_panel(self, chronicle_id: str) -> dict:
        """Пульт C4: адрес их карты мира (WorldObserver), поднята ли она, рейты, LLM, мир и можно ли его вайпать."""
        try:
            return l2solo.panel(self._l2solo(chronicle_id))
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_open_map(self, chronicle_id: str) -> dict:
        """Их карту мира — в браузере по умолчанию: там ей просторнее, чем во фрейме окна."""
        try:
            p = self._l2solo(chronicle_id)
            if "map" not in p["ports"] or not servers.port_open(p["ports"]["map"]):
                return {"ok": False, "error": "Карта мира работает, пока работает сервер L2Solo."}
            os.startfile(l2solo.map_url(p))  # noqa: S606 — адрес наш: 127.0.0.1 и порт из профиля
            return {"ok": True}
        except (KeyError, ValueError, OSError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_progression(self, chronicle_id: str, rate: str) -> dict:
        """Рейты x1 / x10 / x50: применятся при следующем запуске сервера."""
        try:
            return {"ok": True, **l2solo.set_progression(self._l2solo(chronicle_id), rate)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_llm(self, chronicle_id: str, enabled: bool) -> dict:
        """LLM ботов вкл/выкл (модель и ключ — из профиля): применится при следующем запуске сервера."""
        try:
            return {"ok": True, **l2solo.set_llm(self._l2solo(chronicle_id), enabled)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_language(self, chronicle_id: str, lang: str) -> dict:
        """Язык ботов en / ru (русский оверлей l2solo_ru.js): применится при следующем запуске сервера."""
        try:
            return {"ok": True, **l2solo.set_bot_language(self._l2solo(chronicle_id), lang)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_chatter(self, chronicle_id: str, level: str) -> dict:
        """Болтовня ботов: off / quiet / normal / l2solo (пресет поверх частот профиля) — применится при следующем запуске."""
        try:
            return {"ok": True, **l2solo.set_chatter(self._l2solo(chronicle_id), level)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_world(self, chronicle_id: str, changes: dict) -> dict:
        """Ручки пульта C4: {"раздел.ключ": число или None} — квесты, заточка (l2solo.TUNING); после перезапуска."""
        try:
            return {"ok": True, **l2solo.set_world(self._l2solo(chronicle_id), changes)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_aggression(self, chronicle_id: str, level: str) -> dict:
        """Злость мира C4: peace / normal / angry (pvpAggression 0 / 0.5 / 1) — после перезапуска сервера."""
        try:
            return {"ok": True, **l2solo.set_aggression(self._l2solo(chronicle_id), level)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_set_mode(self, chronicle_id: str, mode: str) -> dict:
        """Режим сервера C4 (l2solo_modes.json): пресет рейтов, злость мира и заточка разом — после перезапуска."""
        try:
            return {"ok": True, **l2solo.set_mode(self._l2solo(chronicle_id), mode)}
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}

    def l2solo_update_check(self, chronicle_id: str) -> dict:
        """Есть ли новый код L2Solo у авторов (git fetch): behind — сколько коммитов, commits — их список."""
        try:
            p = self._l2solo(chronicle_id)
            return {"ok": True, **l2solo.update_check(p), "history": l2solo.update_history(p)}
        except Exception as e:  # noqa: BLE001 — git, сеть: показываем как есть
            return {"ok": False, "error": str(e)}

    def l2solo_update(self, chronicle_id: str) -> dict:
        """Обновить L2Solo у выключенного сервера: сохранение мира, git pull, npm install (docs/L2SOLO.md, «Обновление»)."""
        try:
            p = self._l2solo(chronicle_id)
        except (KeyError, ValueError) as e:
            return {"ok": False, "error": str(e)}
        if self.running() == chronicle_id:
            return {"ok": False, "error": "Сначала останови сервер: L2Solo обновляется только выключенным."}
        # не "update": так зовётся обновление самой программы, и окно по его концу закрывается под установщик
        return self._start_job(chronicle_id, "l2solo_update", l2solo.update_steps(p, lambda q: backups.make(q, "before-update")))

    def l2solo_llm_test(self, chronicle_id: str) -> dict:
        try:
            return {"ok": True, **l2solo.llm_test(self._l2solo(chronicle_id))}
        except Exception as e:  # noqa: BLE001 — сеть, Node, конфиг: показываем как есть
            return {"ok": False, "error": str(e)}

    def l2solo_wipe_preview(self, chronicle_id: str, scope: str) -> dict:
        try:
            return {"ok": True, **l2solo.wipe_preview(self._l2solo(chronicle_id), scope)}
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}

    def l2solo_wipe(self, chronicle_id: str, scope: str, confirm: str) -> dict:
        """Вайп мира: confirm должен повторить scope — защита от случайного вызова. Перед вайпом — сохранение мира."""
        try:
            p = self._l2solo(chronicle_id)
            if confirm != scope:
                raise ValueError("вайп не подтверждён")
            l2solo.wipe_preview(p, scope)  # те же проверки до запуска задачи: сервер выключен, мир есть, scope верный
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}
        return self._start_job(chronicle_id, "wipe", [("Сохраняю мир перед вайпом…", lambda: backups.make(p, "before-wipe")),
                                                      (f"Вайп: {l2solo.WIPE_SCOPES[scope]}…", lambda: l2solo.wipe(p, scope))])

    # ---------- Бэкапы базы ----------

    def backup_list(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        return {"ok": True, "items": backups.list_backups(p), "blocker": backups.blocker(p), "running": self.running() == chronicle_id,
                "last": backups.last_log(p), "keepAuto": backups.KEEP_AUTO}

    def make_backup(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        reason = backups.blocker(p)
        if reason:
            return {"ok": False, "error": reason}
        return self._start_job(chronicle_id, "backup", [("Делаю бэкап базы…", lambda: backups.make(p, "manual"))])

    def restore_backup(self, chronicle_id: str, name: str) -> dict:
        p = catalog.profile(chronicle_id)
        if self.running() == chronicle_id:
            return {"ok": False, "error": "Сначала останови сервер: база откатывается только у выключенной хроники."}
        if not any(b["name"] == name for b in backups.list_backups(p)):
            return {"ok": False, "error": f"Нет такого бэкапа: {name}"}

        def restore():
            if not backups.restore(p, name)["safety"]:  # базы не было — снимать «перед откатом» было нечего
                job_warn("Базы этой хроники в MariaDB L2Hub не было: она создана заново, бэкап «перед откатом» не снимался.")
        return self._start_job(chronicle_id, "restore", [("Бэкаплю текущую базу и откатываю…", restore)])

    # ---------- Вайп мира Mobius (wipe.py, docs/WIPE.md) ----------

    def wipe_state(self, chronicle_id: str) -> dict:
        """Вайп в «Бэкапах»: только у наших серверов Mobius. Прошлые вайпы — для отката."""
        p = catalog.profile(chronicle_id)
        try:
            wipe.check(p)
            return {"ok": True, "allowed": True, "blocker": wipe.blocker(p), "wipes": [{"stamp": m["stamp"], "backup": m["backup"], "state": m["state"]} for m in wipe.list_wipes(p)]}
        except Exception:  # noqa: BLE001
            return {"ok": True, "allowed": False}

    def wipe_preview(self, chronicle_id: str) -> dict:
        """Холостой прогон: мир не меняется, чистая база заливается рядом, поэтому ошибка в SQL видна до вайпа."""
        result, ready = {}, threading.Event()

        def count_up():
            try:
                result.update(wipe.preview(catalog.profile(chronicle_id)), ok=True)
            except Exception as e:  # noqa: BLE001 — ошибку покажет сам предпросмотр, а не итог задачи
                result.update(ok=False, error=str(e))
            finally:
                ready.set()

        # Задачей, как сброс пешек: предпросмотр сам поднимает и гасит базу, и «Играть» в это время осталось бы без неё (аудит 2026-12-27).
        started = self._start_job(chronicle_id, "wipepreview", [("Считаю…", count_up)])
        if not started["ok"]:
            return started
        ready.wait()
        return result

    def wipe_world(self, chronicle_id: str, confirm: str) -> dict:
        """Вайп: confirm должен повторить id хроники — защита от случайного вызова."""
        p = catalog.profile(chronicle_id)
        try:
            wipe.check(p)
            if confirm != chronicle_id:
                raise ValueError("вайп не подтверждён")
            if reason := wipe.blocker(p):
                raise ValueError(reason)
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}
        return self._start_job(chronicle_id, "wipeworld", [("Вайп: бэкап, его проверка и подмена мира…", lambda: wipe.wipe(p, confirm, out=lambda _line: None))])

    def wipe_undo(self, chronicle_id: str, stamp: str, confirm: str) -> dict:
        """Откат вайпа: confirm повторяет id хроники. Новый мир уходит в бэкап «перед откатом»."""
        p = catalog.profile(chronicle_id)
        try:
            wipe.check(p)
            if confirm != chronicle_id:
                raise ValueError("откат не подтверждён")
            if reason := wipe.blocker(p):
                raise ValueError(reason)
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}
        return self._start_job(chronicle_id, "wipeundo", [("Откат вайпа: бэкап нового мира и возврат старого…", lambda: wipe.undo(p, stamp, confirm, out=lambda _line: None))])

    # ---------- Место на диске (space.py, docs/SPACE.md) ----------

    def space_state(self, chronicle_id: str) -> dict:
        """«Бэкапы» → «Место на диске»: что занимает хроника. Только у наших серверов Mobius; сервер считается несколько секунд."""
        try:
            return {"ok": True, "allowed": True, **space.state(catalog.profile(chronicle_id))}
        except Exception as e:  # noqa: BLE001
            return {"ok": True, "allowed": False, "why": str(e)}

    def _space_job(self, chronicle_id: str, action: str, title: str, fn, confirm: str | None = None) -> dict:
        p = catalog.profile(chronicle_id)
        try:
            space.check(p)
            if confirm is not None and confirm != chronicle_id:
                raise ValueError("не подтверждено")
            if reason := space.blocker(p):
                raise ValueError(reason)
        except Exception as e:  # noqa: BLE001
            return {"ok": False, "error": str(e)}
        return self._start_job(chronicle_id, action, [(title, lambda: fn(p))])

    def space_trash(self, chronicle_id: str, part: str, names: list[str] | None = None) -> dict:
        """Часть хроники в Корзину: backups (все или names), configs, wipes, friends."""
        if part not in space.TRASHABLE:
            return {"ok": False, "error": f"Так убрать нельзя: {part}"}
        return self._space_job(chronicle_id, "trash", "Убираю в Корзину…", lambda p: space.trash(p, part, names, out=lambda _line: None))

    def space_reinstall_db(self, chronicle_id: str, confirm: str) -> dict:
        """База с нуля из SQL установщика, учётки тоже; confirm повторяет id хроники. Сначала — бэкап «перед переустановкой базы»."""
        return self._space_job(chronicle_id, "reinstalldb", "Бэкап базы, снос и чистая база из установщика…",
                               lambda p: space.reinstall_db(p, confirm, out=lambda _line: None), confirm)

    def space_remove(self, chronicle_id: str, confirm: str, with_db: bool = False, with_backups: bool = False) -> dict:
        """Удалить хронику: сервер и профиль в Корзину; with_db — и базу (сначала бэкап), with_backups — и бэкапы. Потом — «Установить»."""
        return self._space_job(chronicle_id, "remove", "Удаляю хронику: в Корзину…",
                               lambda p: space.remove(p, confirm, bool(with_db), bool(with_backups), out=lambda _line: None), confirm)

    # ---------- Друзья: сеть Radmin VPN ----------

    def network_state(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            cfg = l2solo.config(p)
            listen = {"login": cfg.get("AuthServer", {}).get("hostname", "?"), "game": cfg.get("GameServer", {}).get("hostname", "?")}
            return {"ok": True, "mode": "local" if set(listen.values()) == {"127.0.0.1"} or not l2solo.layer_path(p).is_file() else "custom",
                    "listen": listen, "radmin": network.radmin_addresses(), "address": None, "addressOk": False,
                    "running": self.running() == chronicle_id, "restartNeeded": False, "friendIni": None, "clientDir": "system",
                    "pack": None, "unsupported": L2SOLO_NO_FRIENDS}
        ini = network.FRIENDS / p["id"] / (clientsys.INI if clientsys.is_4game(p) else "L2.ini")
        pack = friendpack.pack_path(p)
        pack_info = {"path": str(pack), "size": pack.stat().st_size, "time": time.strftime("%Y-%m-%d %H:%M", time.localtime(pack.stat().st_mtime)),
                     "address": friendpack.pack_address(p)} if pack.is_file() else None
        try:
            ini_address = l2ini.server_addr(ini) if ini.is_file() else None
        except (OSError, ValueError):
            ini_address = None
        procs = [pr for pr in (servers.part_process(p, "login"), servers.part_process(p, "game")) if pr]
        try:
            restart = bool(procs) and network.config_mtime(p) > min(pr.create_time() for pr in procs)
        except Exception:  # noqa: BLE001 — процесс успел завершиться
            restart = False
        return {"ok": True, **network.state(p), "running": self.running() == chronicle_id, "restartNeeded": restart,
                "friendIni": str(ini) if ini.is_file() else None, "friendIniAddress": ini_address,
                "clientDir": network.client_system_name(p), "clientExe": network.client_program(p), "pack": pack_info}

    def set_network(self, chronicle_id: str, mode: str, address: str | None = None, kind: str | None = None) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return {"ok": False, "error": L2SOLO_NO_FRIENDS}
        try:
            r = network.apply(p, mode, address, kind)
        except (RuntimeError, ValueError, KeyError, FileNotFoundError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r, "restart": self.running() == chronicle_id}

    def network_overview(self) -> dict:
        """«Друзья»: адреса этого ПК по способам и режим каждой установленной хроники. Способ — один на все
        (решение автора 2026-10-20); common — он, если все поддерживающие хроники настроены одинаково."""
        items = []
        for c in catalog.load_catalog():
            if not c["installed"]:
                continue
            r = self.network_state(c["id"])
            items.append({"id": c["id"], "name": c["name"], "supported": not r.get("unsupported"), "why": r.get("unsupported"),
                          "mode": r["mode"], "kind": r.get("kind"), "label": r.get("label"), "address": r.get("address"),
                          "addressOk": r.get("addressOk"), "running": r["running"], "restartNeeded": r["restartNeeded"],
                          "friendIni": r.get("friendIni"), "friendIniAddress": r.get("friendIniAddress"), "pack": r.get("pack"),
                          "clientDir": r.get("clientDir"), "clientExe": r.get("clientExe")})
        mine = [x for x in items if x["supported"]]
        same = {(x["mode"], x["kind"], x["address"]) for x in mine}
        common = dict(zip(("mode", "kind", "address"), next(iter(same)))) if len(same) == 1 else None
        if common:
            common["label"] = network.label(common["kind"])
        # «Интернет»: последний ответ роутера (без похода в сеть — его делает internet_probe по запросу окна).
        return {"candidates": network.candidates(), "items": items, "common": common,
                "internet": network.internet_cached(), "lan": network.lan_sources(), "ports": network.PORTS}

    def internet_probe(self) -> dict:
        """«Интернет»: спросить роутер по UPnP — внешний адрес, серый ли он, проброшены ли порты (~2 с)."""
        return {"ok": True, **network.internet_probe(force=True)}

    def internet_ports(self, open_: bool = True) -> dict:
        """«Интернет»: открыть или закрыть порты логина и гейма на роутере по UPnP."""
        return network.internet_ports(open_)

    def internet_lookup(self) -> dict:
        """«Интернет» без UPnP: внешний адрес через ipify.org — только по кнопке, где окно называет сервис."""
        try:
            return {"ok": True, "address": network.lookup_external()}
        except (OSError, RuntimeError) as e:
            return {"ok": False, "error": f"ipify.org не ответил: {getattr(e, 'reason', e)}"}

    def set_network_all(self, mode: str, address: str | None = None, kind: str | None = None) -> dict:
        """Один способ на все установленные хроники (кроме L2Solo: у него режима друзей пока нет).
        «Интернет» заодно открывает порты на роутере по UPnP, уход с него — закрывает свои."""
        was_internet = any(self.network_state(c["id"]).get("kind") == "internet" for c in catalog.load_catalog() if c["installed"])
        done, failed = [], []
        for c in catalog.load_catalog():
            if not c["installed"]:
                continue
            p = catalog.profile(c["id"])
            if l2solo.is_l2solo(p):
                continue
            try:
                r = network.apply(p, mode, address, kind)
                done.append({"id": c["id"], "name": c["name"], "restart": self.running() == c["id"]})
            except (RuntimeError, ValueError, KeyError, FileNotFoundError) as e:
                failed.append({"id": c["id"], "name": c["name"], "error": str(e)})
        if not done:
            return {"ok": False, "error": failed[0]["error"] if failed else "Нет хроник, где можно сменить сеть."}
        ports = None
        if r["kind"] == "internet":
            ports = network.internet_ports(True)
        elif was_internet:
            ports = network.internet_ports(False)
        return {"ok": True, "mode": r["mode"], "kind": r["kind"], "label": r["label"], "address": r["address"], "done": done, "failed": failed,
                "ports": ports}

    def make_client_pack(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return {"ok": False, "error": L2SOLO_NO_FRIENDS}
        if network.state(p)["mode"] != "friends":
            return {"ok": False, "error": "Сначала выбери в «Друзьях», как друзья подключаются: в пакет пишется адрес этого ПК в той сети."}
        return self._start_job(chronicle_id, "pack", [("Собираю клиент для друзей — несколько гигабайт, пара минут…", lambda: friendpack.build(p))])

    def mobius_freshness(self, chronicle_id: str) -> dict:
        """Насколько закреплённая сборка Mobius отстала от master: дата закреплённого и свежего коммита папки сборки
        и сколько коммитов после закреплённого. Обновлять — пока через агента: патчи и врезки фантомов проверяются
        на новом коммите (mobius_pins.json, tools/phantoms_glue.py --check). Ответ GitLab кэшируется на час."""
        p = catalog.profile(chronicle_id)
        if p.get("type") != "mobius":
            return {"ok": True, "supported": False}
        pin = builder.pins()["chronicles"].get(chronicle_id) or p.get("source") or {}
        build = pin.get("build") or p.get("build")
        if not pin.get("commit") or not build:
            return {"ok": True, "supported": False}
        cached = self._fresh.get(chronicle_id)
        if cached and time.time() - cached[0] < 3600:
            return cached[1]
        try:
            latest = builder.latest_commit(build)
            behind = 0 if latest["commit"] == pin["commit"] else builder.commits_since(build, pin["date"])
        except (OSError, ValueError, RuntimeError) as e:
            return {"ok": False, "error": f"GitLab не ответил: {getattr(e, 'reason', e)}"}
        out = {"ok": True, "supported": True, "build": build, "pinned": {"commit": pin["commit"][:8], "date": pin.get("date")},
               "latest": {"commit": latest["commit"][:8], "date": latest["date"]}, "behind": behind}
        self._fresh[chronicle_id] = (time.time(), out)
        return out

    def make_friend_l2ini(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        if l2solo.is_l2solo(p):
            return {"ok": False, "error": L2SOLO_NO_FRIENDS}
        try:
            return {"ok": True, "path": str(network.friend_l2ini(p))}
        except (RuntimeError, ValueError, OSError) as e:
            return {"ok": False, "error": str(e)}

    def players(self) -> dict:
        """«Кто играет» в «Друзьях»: живые аккаунты всех хроник, чью базу сейчас видно (базы не поднимает),
        с персонажами, последним входом и откуда заходили. Фантомы и боты L2Solo не в счёт."""
        accounts, hidden = {}, []
        for c in catalog.load_catalog():
            if not c["installed"]:
                continue
            p = catalog.profile(c["id"])
            if l2solo.is_l2solo(p):
                r = l2solo.characters(p)
                rows = [(x["account"], x["name"], x["level"], x["online"], 0, "") for x in r["items"]] if r["ok"] else None
            elif servers.db_ready(p):
                rows = _player_rows(p)
            else:
                rows = None
            if rows is None:
                hidden.append(c["name"])
                continue
            for account, name, level, online, last, ip in rows:
                a = accounts.setdefault(account.lower(), {"account": account, "chars": [], "online": False, "last": 0, "ip": ""})
                a["chars"].append({"name": name, "level": int(level), "chron": c["name"], "online": bool(online)})
                a["online"] |= bool(online)
                if last >= a["last"]:
                    a["last"], a["ip"] = last, ip or a["ip"]
        items = sorted(accounts.values(), key=lambda a: (not a["online"], -a["last"]))
        for a in items:
            a["from"] = _where_from(a.pop("ip"))
            a["chars"].sort(key=lambda ch: (not ch["online"], -ch["level"]))
        return {"ok": True, "items": items, "hidden": hidden}

    def make_report(self) -> dict:
        """«Собрать отчёт»: zip в data/reports (report.py) и папка с ним в Проводнике — только в окне."""
        try:
            out = report.build(self.running())
        except Exception as e:  # noqa: BLE001 — показать, что не так, а не молча упасть
            return {"ok": False, "error": f"Отчёт не собрался: {e}"}
        if self._window:
            subprocess.Popen(["explorer", "/select,", str(out)])  # noqa: S603, S607 — путь наш
        return {"ok": True, "path": str(out), "name": out.name}

    # ---------- Геодата (geodata.py) ----------

    def geodata_status(self, chronicle_id: str) -> dict:
        """Карточка «Геодата»: файлов .l2j, сколько ждём, откуда берём (скачать или из клиента), оценка времени."""
        p = catalog.profile(chronicle_id)
        available = bool(geosets.declared(p))
        return {"ok": True, "available": available, **geodata.status(p),
                "restore": geosets.recovery_name(p) if available else None}

    def geodata_sets(self, chronicle_id: str) -> dict:
        """Варианты одной хроники. Полная проверка файлов — отдельным заданием."""
        p = catalog.profile(chronicle_id)
        if not geosets.declared(p):
            return {"ok": False, "available": False, "error": "У этой хроники нет наборов геодаты."}
        try:
            rows = geosets.sets(p)
            for row in rows:
                src = geodata.set_source(row["name"]) if row["declared"] else None
                if src and src["kind"] == "recipe":
                    recipe = src["recipe"]
                    row.update(base=recipe["base"], replacements=list(recipe["client"]), edits=list(recipe["cells"]))
                elif src:
                    row.update(download=src.get("size"))
            return {"ok": True, "sets": rows, "restore": geosets.recovery_name(p),
                    "running": bool(geosets.game_running(p) or servers.part_process(p, "login"))}
        except (RuntimeError, ValueError, OSError) as exc:
            return {"ok": False, "error": str(exc)}

    def _geo_job(self, p: dict, op: str, label: str, fn, **info) -> dict:
        if not geosets.declared(p):
            return {"ok": False, "error": "У этой хроники нет наборов геодаты."}
        if op != "check":
            try:
                geosets.require_stopped(p)
            except RuntimeError as exc:
                return {"ok": False, "error": str(exc)}

        def run():
            result = fn()
            if op == "check":
                info["report"] = result
            elif op == "add":
                info["name"] = result

        info["op"] = op
        return self._start_job(p["id"], "geodata", [(label, run)], geo=info)

    def geodata_get(self, chronicle_id: str, name: str | None = None) -> dict:
        p = catalog.profile(chronicle_id)
        active = geodata.active_set(p)
        name = name or active or geodata.chronicle_sets(chronicle_id)[0]
        if name not in geosets.declared(p):
            return {"ok": False, "error": "Откуда брать геодату для этой хроники, L2Hub не знает"}
        if name == active and geodata.set_source(name)["kind"] == "recipe":
            return {"ok": False, "error": "Для пересборки по рецепту сначала переключись на штатный набор."}
        return self._geo_job(p, "get", "Подготовка геодаты",
                             lambda: geosets.page_fetch(p, name, job_note, job_cancelled), name=name)

    def geodata_check(self, chronicle_id: str, folder: str) -> dict:
        p = catalog.profile(chronicle_id)
        return self._geo_job(p, "check", "Проверка папки",
                             lambda: geosets.check_folder(p, Path(folder), job_note, job_cancelled), folder=folder)

    def geodata_add(self, chronicle_id: str, check_id: int) -> dict:
        # Отчёт берём только из своего завершённого задания. Пути и контрольной сумме из окна не доверяем.
        job = self._job
        if (not job or job.id != check_id or job.chronicle_id != chronicle_id or not job.done or job.error
                or job.cancelled or not job.geo or job.geo.get("op") != "check" or not job.geo["report"]["ok"]):
            return {"ok": False, "error": "Сначала проверь папку геодаты."}
        p = catalog.profile(chronicle_id)
        folder = job.geo["folder"]
        return self._geo_job(p, "add", "Добавление набора",
                             lambda: geosets.add_folder(p, Path(folder), job.geo["report"], job_note, job_cancelled),
                             folder=folder)

    def _recycle_owner(self) -> int:
        """Получить HWND после проверки файлов. За время проверки окно могли свернуть или пересоздать."""
        form = getattr(self._window, "native", None)
        if not form or not form.IsHandleCreated or form.IsDisposed or not form.Visible or self._window_state() == "Minimized":
            return 0
        from . import winframe
        return winframe.hwnd(self._window)

    def geodata_remove(self, chronicle_id: str, name: str, title: str, size: int) -> dict:
        p = catalog.profile(chronicle_id)
        return self._geo_job(p, "remove", "Убираю набор в Корзину…",
                             lambda: geosets.remove_custom(p, name, title, size, job_cancelled, self._recycle_owner),
                             name=name)

    def geodata_switch(self, chronicle_id: str, name: str, previous: str | None) -> dict:
        p = catalog.profile(chronicle_id)
        return self._geo_job(p, "switch", "Смена набора геодаты",
                             lambda: geosets.page_switch(p, name, previous), name=name)

    # ---------- Обновления L2Hub (updates.py) ----------

    def update_check(self, force: bool = False) -> dict:
        """Что вышло на GitHub Releases: один запрос за сеанс, «Проверить» — заново."""
        if force or self._update is None:
            self._update = updates.check()
        return {"ok": True, **self._update}

    def release_news(self, count: int = 6, lang: str = "") -> dict:
        """Список последних версий для «О программе» в английском окне: CHANGELOG.md ведётся по-русски, поэтому там он
        берётся из английской половины заметок релизов (updates.recent). Язык называет само окно (оно знает его точнее
        ядра: ?lang= в адресе). В русском окне — items None: окно показывает CHANGELOG, как раньше."""
        if (lang or i18n.lang()) != "en":
            return {"ok": True, "items": None}
        return {"ok": True, "items": updates.recent("en", count)}

    def update_page(self, version: str = "") -> dict:
        """Без номера — последний проверенный релиз. Из списка принимаем только номер, адрес строим сами."""
        if version:
            repo = updates.repo()
            if not repo or not re.fullmatch(r"[0-9]+[.][0-9]+[.][0-9]+", version):
                return {"ok": False, "error": "Страницы релиза нет"}
            page = f"https://github.com/{repo}/releases/tag/v{version}"
        else:
            page = (self._update or {}).get("page") or ""
        if not page.startswith("https://github.com/"):
            return {"ok": False, "error": "Страницы релиза нет — сначала «Проверить»"}
        os.startfile(page)  # noqa: S606 — адрес релиза с GitHub
        return {"ok": True}

    def update_install(self) -> dict:
        if self.running():
            return {"ok": False, "error": "Сначала останови сервер: установщик заменит программу, а с ней — служебные процессы окна."}
        if not updates.can_install():
            return {"ok": False, "error": "Обновлять поверх умеет установленный L2Hub; портативный — останови сервер, закрой L2Hub и распакуй новый portable.zip туда же, где лежит папка L2Hub, с заменой файлов: данные в её подпапке home останутся."}
        got: dict = {}
        steps = [("Скачиваю новую версию L2Hub:", lambda: got.update(path=updates.download(job_note, job_cancelled))),
                 ("Запускаю установщик…", lambda: updates.launch(got["path"]))]
        return self._start_job("", "update", steps)

    def cancel_job(self, job_id: int | None = None) -> dict:
        """Остановить долгую задачу (геодату, скачивание обновления): шаг сам смотрит job_cancelled() и сохраняет сделанное."""
        job = self._job
        if (not job or job.done or job.action not in ("geodata", "update")
                or (job_id is not None and job.id != job_id) or (job.geo and job.geo["op"] == "switch")):
            return {"ok": False, "error": "Останавливать нечего"}
        job.cancelled = True
        return {"ok": True}

    # ---------- Голоса и отзывы (feedback.py) ----------

    def feedback_enabled(self) -> bool:
        """Приёмник настроен — в окне есть «Хочу эту хронику» и «Отзыв». Без сети."""
        return bool(feedback.url())

    def votes(self, refresh: bool = False) -> dict:
        """Счётчики «Хочу эту хронику» и свои голоса; enabled — приёмник настроен (feedback.json)."""
        return {"ok": True, **feedback.votes(bool(refresh))}

    def vote(self, chronicle_id: str, on: bool = True) -> dict:
        if not any(c["id"] == chronicle_id and not c.get("variant") for c in catalog.load_catalog()):
            return {"ok": False, "error": f"Нет хроники {chronicle_id}"}
        try:
            return {"ok": True, **feedback.vote(chronicle_id, bool(on))}
        except RuntimeError as e:
            return {"ok": False, "error": str(e)}

    def send_feedback(self, kind: str, text: str, contact: str = "", chronicle_id: str = "", attach: bool = False, shot: str = "", pawns: bool = False) -> dict:
        """shot — скриншот из окна в base64 (можно с префиксом data:image/…;base64,), пусто — без скрина. pawns — на вопрос о проблемах пешек ответили «Да»."""
        try:
            data = None
            if shot:
                try:
                    data = base64.b64decode(shot.split(",", 1)[1] if shot.startswith("data:") else shot, validate=True)
                except (ValueError, binascii.Error) as e:
                    raise ValueError("Скриншот не прочитался — выбери файл ещё раз") from e
            return {"ok": True, **feedback.send(kind, text, contact, chronicle_id, bool(attach), self.running(), data, pawns is True)}
        except (ValueError, RuntimeError, OSError) as e:
            return {"ok": False, "error": str(e)}

    def pawn_trouble(self) -> dict:
        """Сводка проблем пешек для вопроса перед отправкой отзыва (pawntrouble.py); places = 0 — спрашивать не о чем."""
        try:
            return {"ok": True, **pawntrouble.summary()}
        except Exception as e:  # noqa: BLE001 — отзыв важнее приложения к нему
            return {"ok": False, "error": str(e), "places": 0}

    def feedback_replies(self, refresh: bool = False) -> dict:
        """Ответы автора на отзывы этой установки (колонка «Ответ» в таблице приёмника); unseen — сколько новых."""
        return {"ok": True, **feedback.replies(bool(refresh))}

    def feedback_replies_seen(self, keys: list) -> dict:
        try:
            feedback.replies_seen(list(keys or []))
            return {"ok": True}
        except OSError as e:
            return {"ok": False, "error": str(e)}

    # ---------- Папки ----------

    def open_path(self, chronicle_id: str, what: str) -> dict:
        p = catalog.profile(chronicle_id)
        server = catalog.server_dir(p)
        solo = l2solo.is_l2solo(p)
        target = {
            "logs": l2solo.log_path(p).parent if solo else server / "game" / "log",
            "config": server / "config" if solo else server / "game" / "config",
            "client": catalog.client_exe(p).parent.parent,
            "backups": l2solo.saves_dir(p) if solo else paths.BACKUPS,
            "friends": network.FRIENDS / p["id"],
            "brain": brain.BRAIN_DIR,
        }.get(what)
        if not target:
            return {"ok": False, "error": f"Неизвестная папка: {what}"}
        target.mkdir(parents=True, exist_ok=True)
        os.startfile(target)  # noqa: S606 — открываем папку в проводнике
        return {"ok": True}

    # ---------- Настройки ----------

    def settings_schema(self, chronicle_id: str) -> dict:
        p = catalog.profile(chronicle_id)
        return configs.build(catalog.server_dir(p), configs.pattern(p))

    def server_modes(self, chronicle_id: str) -> dict:
        """Режимы сервера, выключатели модов и страницы настроек (modes.py, server_modes.json) для вкладки настроек."""
        p = catalog.profile(chronicle_id)
        state = modes.state(p)
        if state.get("ok"):
            if presets := live_presets.describe(p, state["switches"]):
                state["livePresets"] = presets
            if temper := world_temper.describe(p):
                state["worldTemper"] = temper
            try:
                if recipes := world_recipes.describe(p, state):
                    world_changes.annotate(p, recipes)
                    state["worldBuilder"] = recipes
            except (OSError, ValueError, KeyError, TypeError, ET.ParseError):
                pass  # Сценарии необязательны. Остальные настройки должны открываться.
            try:
                pop = population.state(p, i18n.lang())
                for x in pop["packs"]:
                    x["title"] = x["title"].get(i18n.lang()) or x["title"].get("en") or x["id"]
                state["population"] = pop if pop["available"] else None
            except (OSError, ValueError, KeyError, ET.ParseError):
                state["population"] = None
        return state

    def preview_world_changes(self, chronicle_id: str, revision: str, action: str, values: dict) -> dict:
        """Выдать одноразовое подтверждение. Файлы и физические ключи определяет ядро."""
        try:
            with self._lock, configs.write_lock:
                self._world_plan = None
                if self._job and not self._job.done:
                    raise ValueError("Дождись окончания текущей операции лаунчера.")
                plan = world_changes.preview(catalog.profile(chronicle_id), revision, action, values)
                self._world_plan = plan
                return {"ok": True, **plan.summary()}
        except (ValueError, KeyError, TypeError, OSError, OverflowError, ET.ParseError) as exc:
            return {"ok": False, "error": str(exc)}

    def confirm_world_changes(self, chronicle_id: str, token: str) -> dict:
        try:
            with self._lock, configs.write_lock:
                plan = self._world_plan
                if not plan or plan.profile != chronicle_id or token != plan.token:
                    raise ValueError("Это сравнение устарело. Проверь изменения заново.")
                self._world_plan = None
                if self._job and not self._job.done:
                    raise ValueError("Дождись окончания текущей операции лаунчера.")
                return {"ok": True, **world_changes.commit(catalog.profile(chronicle_id), plan)}
        except (ValueError, KeyError, TypeError, OSError, OverflowError, ET.ParseError) as exc:
            return {"ok": False, "error": str(exc)}

    def apply_live_preset(self, chronicle_id: str, preset: str, before: dict, keep: list, values: dict | None = None) -> dict:
        try:
            if not isinstance(chronicle_id, str) or not chronicle_id:
                raise ValueError("Не выбрана хроника для пресета.")
            try:
                p = catalog.profile(chronicle_id)
            except KeyError:
                return {"ok": False, "error": f"Хроника {chronicle_id} не установлена"}
            result = live_presets.apply(p, preset, before, keep, values)
        except (ValueError, TypeError, KeyError, OSError) as exc:
            return {"ok": False, "error": str(exc)}
        return {"ok": True, **result, "gameRunning": servers.part_process(p, "game") is not None}

    def apply_world_temper(self, chronicle_id: str, mode: str, before: dict, keep: list, cruel: bool = False) -> dict:
        """«Нрав мира» (world_temper.py): подтверждённая разница одной записью, с копией и общим откатом."""
        try:
            p = catalog.profile(chronicle_id)
            result = world_temper.apply(p, mode, before, keep, cruel)
        except (ValueError, TypeError, KeyError, OSError) as exc:
            return {"ok": False, "error": str(exc)}
        return {"ok": True, **result, "gameRunning": servers.part_process(p, "game") is not None}

    def set_population(self, chronicle_id: str, value: str) -> dict:
        """Набор населения у мира (population.py, docs/POPULATION.md): ключ L2HubPopulation; имена сменятся с запуска гейма."""
        try:
            population.set_choice(catalog.profile(chronicle_id), str(value))
        except (ValueError, KeyError, OSError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, "restart": self.running() == chronicle_id}

    def set_mod_switch(self, chronicle_id: str, switch_id: str, value: bool) -> dict:
        try:
            with live_presets.write_lock:
                r = modes.set_switch(catalog.profile(chronicle_id), switch_id, bool(value))
        except (ValueError, KeyError, FileNotFoundError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r, "restart": self.running() == chronicle_id}

    def machine_live(self, chronicle_id: str | None = None, top_every: int = 0) -> dict:
        """Живая нагрузка компьютера для полосок (monitor.py). chronicle_id — чьи процессы считать нашими: запущенная хроника, иначе выбранная.
        top_every — ещё и самые большие чужие процессы, раз во сколько секунд: обход всех процессов дорогой, окно просит его, только когда полоска развёрнута или памяти впритык."""
        p = catalog.load_profiles().get(chronicle_id) if chronicle_id else None
        return monitor.snapshot(monitor.ours_of(p) if p else {}, top_every)

    def set_mod_switches(self, chronicle_id: str, values: dict) -> dict:
        """«Включить все» и «Выключить все» на странице настроек: {id выключателя: вкл}, одной записью."""
        try:
            with live_presets.write_lock:
                r = modes.set_switches(catalog.profile(chronicle_id), values)
        except (ValueError, KeyError, FileNotFoundError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r, "restart": self.running() == chronicle_id}

    def machine_check(self, chronicle_id: str) -> dict:
        """Предупреждения об охотниках и месте перед стартом и в «Обзоре» (machine.py, docs/PHANTOMS.md, раздел 4.132): только советы, запуск не держат. Хроника без строки «Охотников в мире» — пусто."""
        try:
            hm = modes.hunters_max(catalog.profile(chronicle_id))
        except (ValueError, KeyError, OSError):
            hm = None
        if not hm:
            return {"ok": True, "warnings": []}
        m = hm["machine"]
        return {"ok": True, "warnings": m["warnings"], "count": hm["count"], "recommended": m["recommended"], "heapGb": m["heapGb"]}

    def machine_budget(self, chronicle_id: str, hunters=None, switches=None) -> dict:
        """Полоски ЦПУ, ОЗУ, диска и видеопамяти: что есть у машины и что берут база сервера, охотники и выключатели (machine.budget, docs/PHANTOMS.md, раздел 4.132). hunters и switches — «а что, если», ничего не пишут."""
        try:
            return machine.budget(catalog.profile(chronicle_id), hunters, switches)
        except (ValueError, KeyError, OSError) as e:
            return {"ok": False, "error": str(e)}

    def set_hunters_max(self, chronicle_id: str, value) -> dict:
        """Сколько охотников в мире (modes.py, docs/PHANTOMS.md, раздел 4.120): сервер перечитает PhantomHunters.ini на ходу."""
        try:
            return {"ok": True, **modes.set_hunters_max(catalog.profile(chronicle_id), value)}
        except (ValueError, KeyError, FileNotFoundError) as e:
            return {"ok": False, "error": str(e)}

    def apply_server_mode(self, chronicle_id: str, mode_id: str) -> dict:
        try:
            r = modes.apply_mode(catalog.profile(chronicle_id), mode_id)
        except (ValueError, KeyError, FileNotFoundError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r, "restart": self.running() == chronicle_id}

    def event_calendar(self, chronicle_id: str) -> dict:
        """Календарь сезонных событий и расписание PvP-ивентов (L2HubEvents.ini) для страницы «Ивенты» в настройках."""
        profile = catalog.profile(chronicle_id)
        result = modes.calendar(profile)
        if result.get("tvt") and result["restart"]:
            from . import tvt
            result["tvt"]["snapshot"] = tvt.snapshot(_hunters_status(catalog.server_dir(profile) / "game"))
        return result

    def save_calendar(self, chronicle_id: str, values: dict) -> dict:
        try:
            r = modes.set_calendar(catalog.profile(chronicle_id), values)
        except (ValueError, KeyError, OSError) as e:  # файл занят или нет прав — тоже ответ окну, а не исключение
            return {"ok": False, "error": str(e)}
        return {"ok": True, **r, "restart": self.running() == chronicle_id}

    def server_event_schedule(self, chronicle_id: str) -> dict:
        try:
            profile = catalog.profile(chronicle_id)
            return {"ok": True, "rows": event_schedule.state(profile), "ready": event_schedule.ready(profile)}
        except (ValueError, KeyError, OSError) as e:
            return {"ok": False, "error": str(e)}

    def save_server_event_schedule(self, chronicle_id: str, values: dict) -> dict:
        try:
            result = event_schedule.save(catalog.profile(chronicle_id), values)
            return {"ok": True, **result, "restart": self.running() == chronicle_id}
        except (ValueError, KeyError, OSError) as e:
            return {"ok": False, "error": str(e)}

    # ---------- Цены GM-шопа (gmshop.py) ----------

    def _gm_shop(self, chronicle_id: str, action) -> dict:
        try:
            return {"ok": True, **action(catalog.profile(chronicle_id)), "restart": self.running() == chronicle_id}
        except (ValueError, KeyError, RuntimeError, OSError) as e:
            return {"ok": False, "error": str(e)}

    # lang — язык окна (L2I18N.lang): названия разделов берутся со страниц NPC на нём, а не по настройке, которая
    # у окна с ?lang= может быть другой. Пусто — язык интерфейса из настроек, как раньше.
    def gm_shop(self, chronicle_id: str, lang: str = "") -> dict:
        """Разделы шопа со счётчиками; у хроники без записи в gm_shops.json — supported: False, вкладки нет."""
        if not gmshop.spec(catalog.profile(chronicle_id)):
            return {"ok": True, "supported": False}
        return self._gm_shop(chronicle_id, lambda p: {"supported": True, **gmshop.state(p, _ui_lang(lang))})

    def gm_shop_rows(self, chronicle_id: str, list_ids: list | None = None, query: str = "", only: str = "", lang: str = "") -> dict:
        return self._gm_shop(chronicle_id, lambda p: gmshop.rows(p, list_ids, query, only, _ui_lang(lang)))

    def gm_shop_set(self, chronicle_id: str, edits: list[dict]) -> dict:
        return self._gm_shop(chronicle_id, lambda p: gmshop.set_prices(p, edits))

    def gm_shop_multiply(self, chronicle_id: str, list_ids: list, factor, preview: bool = True, lang: str = "") -> dict:
        return self._gm_shop(chronicle_id, lambda p: gmshop.multiply(p, list_ids, factor, preview, _ui_lang(lang)))

    def gm_shop_reset(self, chronicle_id: str, list_ids: list | None = None) -> dict:
        return self._gm_shop(chronicle_id, lambda p: gmshop.reset(p, list_ids))

    def my_changes(self, chronicle_id: str) -> dict:
        """«Мои изменения»: чем настройки отличаются от умолчаний сборки (my_changes.py). known=False — сравнить не с чем."""
        try:
            rows = my_changes.items(catalog.profile(chronicle_id))
        except (ValueError, KeyError, OSError, RuntimeError, ET.ParseError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, "known": rows is not None, "items": rows or []}

    def revert_change(self, chronicle_id: str, change_id: str, seen: list) -> dict:
        """Вернуть одну настройку к значению сборки. seen — ключи изменения, какими их видел пользователь."""
        try:
            return {"ok": True, **my_changes.revert(catalog.profile(chronicle_id), change_id, seen), "restart": self.running() == chronicle_id}
        except (ValueError, KeyError, OSError, RuntimeError, ET.ParseError) as e:
            return {"ok": False, "error": str(e.args[0] if isinstance(e, KeyError) else e)}

    def overview_settings(self, chronicle_id: str) -> dict:
        """Карточки «Обзора»: действующий режим сервера и сколько настроек изменено. mode None — режимов у сборки нет."""
        try:
            p = catalog.profile(chronicle_id)
            mode = None
            if not modes.supported(p):
                rows, _ = modes.mode_list(p, {s["id"]: s for s in modes.switches(p)})
                # «Живой сервер» рейты не трогает и горит вместе с другим режимом: главным показываем тот, что задаёт рейты.
                active = sorted((m for m in rows if m["active"]), key=lambda m: m["keepsRates"])
                mode = {"title": active[0]["title"], "short": active[0]["short"]} if active else {"title": "", "short": ""}
            changes = my_changes.items(p)
        except (ValueError, KeyError, OSError, RuntimeError, ET.ParseError) as e:
            return {"ok": False, "error": str(e)}
        return {"ok": True, "mode": mode, "changes": None if changes is None else len(changes)}

    def save_settings(self, chronicle_id: str, edits: list[dict]) -> dict:
        p = catalog.profile(chronicle_id)
        try:
            return {"ok": True, **configs.save_edits(catalog.server_dir(p), paths.BACKUPS / "config" / chronicle_id, edits)}
        except (ValueError, KeyError, FileNotFoundError) as e:
            return {"ok": False, "error": str(e)}
