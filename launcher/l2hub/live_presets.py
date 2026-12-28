# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пресеты поведения High Five. Применяются явно, отдельно от рейтов и режима «Живой сервер»."""

from . import configs, modes

# Параллельные запросы окна сверяют снимок и записывают файл по очереди.
write_lock = configs.write_lock

# В каждом следующем наборе остаются возможности предыдущего. Ссылки на выключатели server_modes.json.
VERIFIED = ("enchantstores", "clanrecruitreply", "raidadmission", "hardspots")
MARKET = VERIFIED + ("enchantstock", "enchantresale", "regularbuyers", "craftorders", "townstops", "marketchat", "hunterwallet",
                     "marketgear", "gearupgrades", "hunteraugment", "townerrands", "leathercommand")
WORLD = MARKET + ("hunterpromises", "levelpacts", "hunterpersons", "quarrels", "rivals", "hunterconsta", "learningtrust", "clanwarmap", "clanwarsurrender", "legends", "herald", "traditions", "clantrials", "clansorties", "hunterdreams", "skillenchant")
# Только ключи PhantomHunters.ini: пресет меняют и при запущенном мире, а другие файлы сервер на ходу не перечитывает.
# Здесь же то, что на живом мире ещё не измеряли: этажи спотов меняют расселение, повторный поиск пути — нагрузку.
ALL = WORLD + ("marketdeals", "repute", "services", "bounties", "townwarehouse", "hunterfishing", "questtogether", "herodream", "guildtrial", "spotfloors", "pathstates", "routememory", "townroads", "playstyle", "supportbuffs", "mageretreat", "areaskills", "packspots", "spotload")
# Эти выключатели на странице самостоятельны и никогда не попадают в снимок пресета.
PERFORMANCE = ("tickbudget", "farlife")
PRESETS = {
    "verified": ("Проверенное", "Покупки в лавках, набор в клан, рейды и осторожная охота.", VERIFIED),
    "market": ("Город и рынок", "Плюс запасы и перепродажа, заказы гномам, ответы лавок в чате, походы к торговцам и кузнецу.", MARKET),
    "world": ("Живой мир", "Плюс договорённости, мечты, ссоры и соперники, советы об охоте, испытания, войны и вылазки кланов, легенды и традиции.", WORLD),
    "all": ("Всё включено", "Плюс бронь и доброе имя в торговле, услуги за адену, награды за голову, рыбалка, квест с живым, мечта о геройстве, склад клана пешком, испытание гильдии, этажи на спотах, повторный поиск пути, память маршрутов, дорога из города ногами, обучение стилю боя, полные бафы лекарей, отход мага от мобов, удары по площади, обход стай одиночками и раскладка по спотам, чтобы не толпились.", ALL),
}
CUSTOM = "custom"  # не пресет: значение каждой функции выбрано в окне отдельно
GROUPS = (
    ("Город и торговля", ("enchantstores", "enchantstock", "enchantresale", "regularbuyers", "marketchat", "marketdeals", "repute", "services", "craftorders", "leathercommand",
                          "marketgear", "gearupgrades", "hunteraugment", "skillenchant", "townerrands", "townwarehouse", "townstops")),
    ("Общение и кланы", ("hunterwallet", "hunterpromises", "levelpacts", "hunterpersons", "quarrels", "rivals", "hunterconsta", "learningtrust", "playstyle", "clanrecruitreply", "clantrials", "clanwarmap", "clanwarsurrender", "legends", "herald", "traditions", "clansorties", "guildtrial", "bounties")),
    ("Охота и движение", ("raidadmission", "hardspots", "packspots", "spotload", "mageretreat", "areaskills", "supportbuffs", "spotfloors", "pathstates", "routememory", "townroads")),
    ("Занятия", ("hunterfishing", "questtogether", "hunterdreams", "herodream")),
)


def describe(p: dict, switches: list[dict]) -> dict | None:
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or modes.supported(p):
        return None
    available = {s["id"]: s["value"] for s in switches if s["available"] and s["id"] in ALL}
    if not available:
        return None

    # Условия (requires в server_modes.json) показываем отдельно: пресет не включает другие моды и не меняет ступени
    # профессий. Условия, которые сами входят в пресет, окно сверяет с выбранным набором.
    requirements = {}
    for sid, rows in modes.requirements(p, {s["id"]: s for s in switches}).items():
        names = [c["key"] + (f" ({c['has']})" if c["has"] else "") for c in rows if not c["met"] and c["id"] not in ALL]
        if names and sid in ALL + PERFORMANCE:
            requirements[sid] = names

    choices = []
    for key, (title, note, ids) in PRESETS.items():
        values = {sid: sid in ids for sid in available}
        choices.append({"id": key, "title": title, "note": note, "values": values})
    missing = [sid for sid in ALL if sid not in available]
    active = next((c["id"] for c in choices if not missing and c["values"] == available), None)
    return {"profile": p["id"], "current": available, "groups": GROUPS, "verified": VERIFIED, "choices": choices,
            "requirements": requirements, "missing": missing, "active": active, "performance": PERFORMANCE}


def apply(p: dict, preset: str, before: dict, keep: list, values: dict | None = None) -> dict:
    """Проверяем подтверждённую разницу заново. От окна принимаем исключения из пресета, а у «Своего» — значение каждой функции."""
    if not isinstance(preset, str) or preset not in (*PRESETS, CUSTOM) or not isinstance(before, dict) or not isinstance(keep, list):
        raise ValueError("Неизвестный пресет живого мира.")
    if (preset == CUSTOM) != isinstance(values, dict):
        raise ValueError("Выбор функций не распознан.")
    with write_lock:
        return _apply_locked(p, preset, before, keep, values)


def _apply_locked(p: dict, preset: str, before: dict, keep: list, values: dict | None) -> dict:
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or modes.supported(p):
        raise ValueError("У этой хроники нет пресетов живого мира.")
    data = describe(p, modes.switches(p))
    if not data:
        raise ValueError("В этой сборке нет настроек живого мира.")
    if data["current"] != before or any(type(x) is not bool for x in before.values()):
        raise ValueError("Настройки изменились. Обнови страницу и сравни пресет заново.")
    if any(not isinstance(sid, str) or sid not in before for sid in keep):
        raise ValueError("В списке исключений есть неизвестная настройка.")
    if preset == CUSTOM:
        if values.keys() != before.keys() or any(type(x) is not bool for x in values.values()):
            raise ValueError("Выбор функций не распознан.")
        target = values
    else:
        target = next(c["values"] for c in data["choices"] if c["id"] == preset)
    delta = {sid: on for sid, on in target.items() if sid not in keep and on != before[sid]}
    if not delta:
        return {"changed": []}
    from . import world_changes  # noqa: PLC0415 — журнал отката общий с конструктором, а он сам читает эти пресеты

    result = world_changes.apply_live(p, delta)
    return {"changed": list(delta), "backup": result["backup"]}
