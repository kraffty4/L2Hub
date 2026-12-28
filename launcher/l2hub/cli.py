# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Команды лаунчера без окна — для проверки и для отладки.

Примеры (из папки launcher):
  .venv\\Scripts\\python -m l2hub.cli state ct26_highfive
  .venv\\Scripts\\python -m l2hub.cli world-preview ct26_highfive — настройки и сценарии конструктора без записи
  .venv\\Scripts\\python -m l2hub.cli changes ct26_highfive     — чем настройки отличаются от умолчаний сборки
  .venv\\Scripts\\python -m l2hub.cli start ct26_highfive --no-client
  .venv\\Scripts\\python -m l2hub.cli check ct26_highfive
  .venv\\Scripts\\python -m l2hub.cli stop ct26_highfive
  .venv\\Scripts\\python -m l2hub.cli backups gracia_final        — список бэкапов базы
  .venv\\Scripts\\python -m l2hub.cli backup gracia_final         — бэкап сейчас
  .venv\\Scripts\\python -m l2hub.cli restore gracia_final <файл> — откат к бэкапу
  .venv\\Scripts\\python -m l2hub.cli pack ct26_highfive          — клиент для друзей (zip в data\\friends)
  .venv\\Scripts\\python -m l2hub.cli fetch interlude             — исходники Mobius на закреплённом коммите (mobius_pins.json)
  .venv\\Scripts\\python -m l2hub.cli build interlude             — сборка из Python (builder.py; сервер остановлен)
  .venv\\Scripts\\python -m l2hub.cli setup interlude             — база и локальный режим свежей сборки
  .venv\\Scripts\\python -m l2hub.cli deploy-configs interlude [--prev <zip>] — конфиги собранного архива в сервер
                                                                  (так делает scripts\\server_build.ps1; build — сам)
  .venv\\Scripts\\python -m l2hub.cli dbinit                      — однократно: данные MariaDB и пароль root
  .venv\\Scripts\\python -m l2hub.cli db-owner                    — чья база на порту 3306: код 0 — наша, 3 — порт свободен,
                                                                  1 — чужая (спрашивают scripts\\*.ps1)
  .venv\\Scripts\\python -m l2hub.cli worlds                      — «Мои миры»: список; worlds <id> … — создать, клонировать,
                                                                  сохранить, восстановить, отдать (worlds.py, worlds <id> help)
  .venv\\Scripts\\python -m l2hub.cli wipe interlude              — вайп мира Mobius: без --confirm только предпросмотр (docs/WIPE.md)
  .venv\\Scripts\\python -m l2hub.cli wipe interlude --confirm interlude
  .venv\\Scripts\\python -m l2hub.cli wipe interlude --undo [время] [--confirm interlude] — откат вайпа
  .venv\\Scripts\\python -m l2hub.cli gmshop ct26_highfive        — разделы GM-шопа, правки и предупреждения (gmshop.py)
  .venv\\Scripts\\python -m l2hub.cli gmshop ct26_highfive show <список> | find <текст> | warn
  .venv\\Scripts\\python -m l2hub.cli gmshop ct26_highfive set <список> <ключ> <цена|-> — правка цены или её снятие
  .venv\\Scripts\\python -m l2hub.cli gmshop ct26_highfive mul <список,список> <множитель> [--apply] — без --apply только предпросмотр
  .venv\\Scripts\\python -m l2hub.cli gmshop ct26_highfive reset [<список,список>] | apply
  Наборы геодаты (geosets.py, docs/RELEASE.md, «Наборы геодаты»):
  .venv\\Scripts\\python -m l2hub.cli geodata ct26_highfive                   — наборы: активный, регионы, размер, откуда, когда
  .venv\\Scripts\\python -m l2hub.cli geodata ct26_highfive check <папка> — проверить имена, покрытие и блоки без установки
  .venv\\Scripts\\python -m l2hub.cli geodata ct26_highfive get client        — собрать набор в его папку, активный не трогается
                                                                              (--maps 22_22,23_18 — только эти регионы, проба)
  .venv\\Scripts\\python -m l2hub.cli geodata ct26_highfive import client <папка> — готовые XX_YY.l2j в набор (ссылки или копия)
  .venv\\Scripts\\python -m l2hub.cli geodata ct26_highfive use client        — сделать набор активным (сервер остановлен;
                                                                              неполный — с --force)
  .venv\\Scripts\\python -m l2hub.cli geodata ct26_highfive use l2jgeo_h5     — вернуть прежний
"""

import argparse
import json
import signal
import sys
import threading
import time
from pathlib import Path

from . import builder, catalog, geodata, geosets, gmshop, servers, wipe, worlds
from .api import Api


def wait_job(api: Api, chronicle_id: str) -> int:
    last = None
    while True:
        job = api.state(chronicle_id)["job"]
        if job and job["step"] != last:
            last = job["step"]
            print(f"  {job['step']}")
        if job and job["done"]:
            if job["error"]:
                print(f"ОШИБКА: {job['error']}")
                return 1
            return 0
        time.sleep(0.5)


def gmshop_command(p: dict, sub: str | None, words: list[str], do_apply: bool) -> int:
    def lists(text: str) -> list[int]:
        return [int(x) for x in text.split(",") if x]

    def show(rows: dict) -> None:
        for r in rows["rows"]:
            price = r["price"] if r["editable"] else f"обмен: {r['pay']}"
            print(f" {r['list']:>9} {r['key']:<16} {r['name'][:44]:<44} {price}" + (f" (сборка {r['base']})" if r["edited"] else "") + f"  [{r['section']}]")
            for w in r["warnings"]:
                print(f"     ! {w}")
        print(f"строк {rows['total']}" + (f", показано {rows['limit']}" if rows["total"] > rows["limit"] else ""))

    try:
        if not sub:
            s = gmshop.state(p)
            for e in s["tree"]:
                print(f" {e['list']:>9} {' / '.join([*e['path'], e['title']])[:60]:<60} строк {e['rows']:<4} правок {e['edited']:<4} предупреждений {e['warnings']}")
            print(f"разделов {len(s['tree'])}, правок {s['edited']}, предупреждений {s['warnings']}")
        elif sub == "show":
            show(gmshop.rows(p, lists(words[0])))
        elif sub == "find":
            show(gmshop.rows(p, None, " ".join(words)))
        elif sub == "warn":
            show(gmshop.rows(p, only="warn"))
        elif sub == "set":
            print(gmshop.set_prices(p, [{"list": words[0], "key": words[1], "price": None if words[2] == "-" else words[2]}]))
        elif sub == "mul":
            r = gmshop.multiply(p, lists(words[0]), words[1], preview=not do_apply)
            for c in r["changes"][:40]:
                print(f" {c['list']:>9} {c['key']:<16} {c['name'][:44]:<44} {c['old']} -> {c['new']}")
            for w in r["newWarnings"][:20]:
                print(f"     ! {w['name']} [{w['section']}]: {w['text']}")
            print(f"строк {r['total']}, новых предупреждений {r['newWarningsTotal']}, " + ("применено" if r["applied"] else "только предпросмотр"))
        elif sub == "reset":
            print(gmshop.reset(p, lists(words[0]) if words else None))
        elif sub == "apply":
            print(gmshop.apply(p))
        else:
            print(__doc__)
            return 1
    except (ValueError, IndexError) as e:
        print(f"ОШИБКА: {e}")
        return 1
    return 0


def geodata_command(p: dict, sub: str | None, words: list[str], force: bool, maps: str | None) -> int:
    """Наборы геодаты: список, check, get, import, use (geosets.py)."""
    def show() -> None:
        rows = geosets.sets(p)
        if rows and rows[0].get("warning"):
            print("Предупреждение:", rows[0]["warning"])
        for s in rows:
            mark = "*" if s["active"] else " "
            need = f" из {s['expected']}" if s["expected"] else ""
            tags = ", ".join(t for t in ("умолчание" if s["default"] else "", "" if s["declared"] else "не в geodata.json") if t)
            print(f" {mark} {s['name']:<12} {s['kind']:<8} регионов {s['regions']}{need}, {s['size'] / 2**20:.0f} МБ"
                  f"{', ' + tags if tags else ''}\n     {s['title']}\n     папка: {s['dir']}" + ("" if s["exists"] else " (нет)")
                  + (f"\n     собран: {s['created']}" if s["created"] else "") + (f"; откуда: {s['origin']}" if s["origin"] else ""))
            if s.get("outdated"):
                print("     Рецепт изменился. Переключитесь на штатный набор и пересоберите исправленный.")
            if s.get("skipped"):
                print("     Исправления применены частично. Сохранены штатные регионы.")
                for key in s["skipped"]:
                    print(f"     {key} — {s.get('reasons', {}).get(key, 'замена пропущена')}")
        print("* — активный: его читает сервер при старте")

    stop = threading.Event()

    def note(text: str, frac=None) -> None:
        print(f"\r  {text}" + (f" ({frac:.0%})" if frac is not None else "") + "   ", end="", flush=True)

    try:
        if not sub:
            show()
            return 0
        if sub == "check":
            from . import geofix
            default = geodata.chronicle_sets(catalog.base_id(p))[0]
            reference = geodata.set_dir(p, default) if default else None
            names = sorted(f.stem for f in reference.glob("*.l2j")) if reference and reference.is_dir() else []
            count = geosets.expected(p, default) if default else None
            result = geofix.inspect_set(Path(words[0]), names if names and len(names) == count else None)
            if result["expected"] is None:
                result["warning"] = "Нет полного штатного набора для сравнения покрытия."
            print(json.dumps(result, ensure_ascii=False, indent=2))
            return 0 if result["ok"] else 1
        if sub == "get":
            if geosets.game_running(p) and words[0] == geodata.active_set(p):
                print("Набор активен, а сервер хроники запущен — сначала останови его")
                return 1
            signal.signal(signal.SIGINT, lambda *_: stop.set())  # Ctrl+C — остановить l2mapconv, готовое останется
            n = geosets.fetch(p, words[0], note, stop.is_set, maps.split(",") if maps else None)
            print(f"\nнабор {words[0]}: регионов {n}")
        elif sub == "import":
            n = geosets.import_dir(p, words[0], Path(words[1]), note)
            print(f"\nнабор {words[0]}: регионов {n}")
        elif sub == "use":
            r = geosets.switch(p, words[0], force)
            if not r["changed"]:
                print(f"набор {words[0]} уже активен")
                return 0
            print(f"активный набор: {r['from'] or '(не было)'} -> {r['to']}, регионов {r['regions']}; вернуть: geodata {p['id']} use {r['from']}\n"
                  "Сервер возьмёт его при следующем старте. Данные из геодаты (споты охотников, точки NPC) — "
                  f"tools/geodata_regen.py {p['id']} --geodata <папка геодаты сервера> (сначала без --write).")
        else:
            print(__doc__)
            return 1
    except IndexError:
        print(__doc__)
        return 1
    except (RuntimeError, OSError, ValueError) as e:
        print(f"\nОШИБКА: {e}")
        return 1
    print()
    show()
    return 0


def db_owner() -> int:
    """Чья база на порту 3306 — тем же разбором, по которому отказывает запуск (servers.foreign_db). Код выхода читает
    Assert-OurDb в scripts/_common.ps1. Любой другой код, в том числе при сбое самой проверки, скрипты считают отказом."""
    if holder := servers.foreign_db():
        print(servers.foreign_db_error(holder))
        return 1
    if not servers.db_running():
        print("Порт базы 3306 свободен, MariaDB не запущена")
        return 3
    print("Порт базы 3306 держит MariaDB L2Hub")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(prog="l2hub.cli")
    ap.add_argument("command", choices=["catalog", "state", "check", "start", "stop", "restart", "log", "backups", "backup", "restore", "pack",
                                           "fetch", "build", "setup", "dbinit", "db-owner", "deploy-configs", "wipe", "gmshop", "geodata", "world-preview", "changes", "worlds", "population-check"])
    ap.add_argument("chronicle", nargs="?")
    ap.add_argument("name", nargs="?", help="файл бэкапа для restore, подкоманда gmshop")
    ap.add_argument("rest", nargs="*", help="слова подкоманды gmshop")
    ap.add_argument("--apply", action="store_true", help="gmshop mul: применить, а не только показать")
    ap.add_argument("--no-client", action="store_true")
    ap.add_argument("--prev", help="deploy-configs: копия архива прошлой сборки, снятая до Ant")
    ap.add_argument("--confirm", help="wipe: повтор имени хроники, без него только предпросмотр")
    ap.add_argument("--undo", nargs="?", const=wipe.LAST, help="wipe: откат; можно указать время вайпа, иначе — последний")
    ap.add_argument("--force", action="store_true", help="geodata use: включить и неполный набор; worlds: загрузить при другой сборке или картах")
    ap.add_argument("--at", help="worlds restore: последнее сохранение не позже даты, 2026-12-20 или «2026-12-20 18:30»")
    ap.add_argument("--as-new", help="worlds restore: в новый мир с этим именем")
    ap.add_argument("--keep-settings", action="store_true", help="worlds create: с настройками нынешнего мира, а не сборки")
    ap.add_argument("--maps", help="geodata get client: только эти регионы через запятую (проба)")
    args = ap.parse_args()
    if args.command == "population-check":
        from . import paths, population
        if not args.chronicle or not args.name or args.chronicle not in {p.name for p in paths.PHANTOMS.iterdir() if p.is_dir()}:
            ap.error("population-check <хроника> <путь к JSON набора>")
        nodes = population.roster(paths.PHANTOMS / args.chronicle / "dist" / "game")
        if not nodes:
            ap.error("У хроники нет таблицы охотников")
        try:
            pawns = population.load_pack(Path(args.name))["pawns"]
        except (OSError, ValueError) as exc:
            ap.error(str(exc))
        _, problems = population.plan_names(nodes, pawns)
        bodies, refused = population.plan_bodies(nodes, pawns)
        print(json.dumps({"bodies": bodies, "problems": problems + refused}, ensure_ascii=False, indent=2))
        return int(bool(problems or refused))
    if args.command == "db-owner":
        return db_owner()
    if args.command == "worlds":
        return worlds.command(args)
    api = Api()
    if args.command == "catalog":
        for c in api.catalog():
            print(f"{c['era']:<24} {c['name']:<26} {c['server']:<11} {'установлена' if c['installed'] else ''}")
        return 0
    if args.command == "dbinit":
        builder.db_init()
        return 0
    if not args.chronicle:
        ap.error("нужно имя хроники")
    if args.command == "fetch":
        builder.fetch_sources(args.chronicle)
        return 0
    if args.chronicle not in catalog.load_profiles():
        print(f"Хроника {args.chronicle} не установлена — установленные: {', '.join(sorted(catalog.load_profiles())) or 'нет'}")
        return 1
    if args.command == "world-preview":
        data = api.server_modes(args.chronicle).get("worldBuilder")
        if not data:
            print("Для этой сборки нет сценариев мира.")
            return 1
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return 0
    if args.command == "changes":
        r = api.my_changes(args.chronicle)
        if not r["ok"] or not r["known"]:
            print(r.get("error") or "Сравнить не с чем: нет записи о прошлой выкладке и архива сборки.")
            return 1
        for x in r["items"]:
            for row in x["keys"]:
                print(f" {x['part']}/{x['file']}: {row['key'] or 'файл целиком'}  {row['before']} → {row['now']}" + (f"  ({x['title']})" if x["title"] else ""))
        print(f"всего {len(r['items'])}")
        return 0
    if args.command == "deploy-configs":
        builder.deploy_built(catalog.profile(args.chronicle), Path(args.prev) if args.prev else None)
        return 0
    if args.command == "wipe":
        return wipe.command(catalog.profile(args.chronicle), args.confirm, args.undo)
    if args.command == "gmshop":
        return gmshop_command(catalog.profile(args.chronicle), args.name, args.rest, args.apply)
    if args.command == "geodata":
        return geodata_command(catalog.profile(args.chronicle), args.name, args.rest, args.force, args.maps)
    if args.command in ("build", "setup"):
        p = catalog.profile(args.chronicle)
        if api.running() in [q["id"] for q in catalog.same_build(p)]:
            print("Сначала останови сервер этой хроники: сборка меняет его jar и данные.")
            return 1
        (builder.server_build if args.command == "build" else builder.server_setup)(p)
        return 0
    if args.command == "state":
        print(json.dumps(api.state(args.chronicle), ensure_ascii=False, indent=1))
    elif args.command == "check":
        for c in api.diagnostics(args.chronicle):
            mark = {"ok": "✓", "warn": "!", "bad": "✕", "na": "–"}[c["status"]]
            print(f" {mark} {c['title']}: {c['detail']}" + (f"  → {c['hint']}" if c["hint"] else ""))
    elif args.command == "log":
        print("\n".join(api.log_tail(args.chronicle)))
    elif args.command == "backups":
        r = api.backup_list(args.chronicle)
        for b in r["items"]:
            print(f" {b['time']}  {b['labelText']:<24} {b['size'] / 2**20:7.1f} МБ  {b['name']}")
        print(f"всего {len(r['items'])}; {r['blocker'] or 'бэкап можно снять сейчас'}; журнал: {r['last'] or '—'}")
    else:
        if args.command == "restore" and not args.name:
            ap.error("нужно имя файла бэкапа")
        action = {"start": lambda: api.play(args.chronicle, with_client=not args.no_client),
                  "stop": lambda: api.stop(args.chronicle),
                  "restart": lambda: api.restart_game(args.chronicle),
                  "backup": lambda: api.make_backup(args.chronicle),
                  "restore": lambda: api.restore_backup(args.chronicle, args.name),
                  "pack": lambda: api.make_client_pack(args.chronicle)}[args.command]
        r = action()
        if not r["ok"]:
            print(r["error"])
            return 1
        return wait_job(api, args.chronicle)
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
