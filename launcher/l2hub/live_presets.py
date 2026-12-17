"""Пресеты поведения High Five. Применяются явно, отдельно от рейтов и режима «Живой сервер»."""

from . import configs, modes

# Параллельные запросы окна сверяют снимок и записывают файл по очереди.
write_lock = configs.write_lock

# В каждом следующем наборе остаются возможности предыдущего. Ссылки на выключатели server_modes.json.
VERIFIED = ("enchantstores", "clanrecruitreply", "raidadmission", "hardspots")
MARKET = VERIFIED + ("enchantstock", "enchantresale", "regularbuyers", "craftorders", "townstops")
WORLD = MARKET + ("hunterpromises", "learningtrust", "clanwarmap", "clanwarsurrender")
ALL = WORLD + ("guildtrial", "pathstates")
# Эти выключатели на странице самостоятельны и никогда не попадают в снимок пресета.
PERFORMANCE = ("tickbudget", "farparty")
PRESETS = {
    "verified": ("Проверенное", "Покупки в лавках, набор в клан, рейды и осторожная охота.", VERIFIED),
    "market": ("Город и рынок", "Плюс запасы, перепродажа, заказы гномам и остановки в городе.", MARKET),
    "world": ("Живой мир", "Плюс договорённости, советы об охоте и войны кланов.", WORLD),
    "all": ("Всё включено", "Плюс испытание гильдии и повторный поиск пути.", ALL),
}
GROUPS = (
    ("Город и торговля", ("enchantstores", "enchantstock", "enchantresale", "regularbuyers", "craftorders", "townstops")),
    ("Общение и кланы", ("hunterpromises", "learningtrust", "clanrecruitreply", "clanwarmap", "clanwarsurrender", "guildtrial")),
    ("Охота и движение", ("raidadmission", "hardspots", "pathstates")),
)


def describe(p: dict, switches: list[dict]) -> dict | None:
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or modes.supported(p):
        return None
    available = {s["id"]: s["value"] for s in switches if s["available"] and s["id"] in ALL}
    if not available:
        return None

    # Если строка отсутствует, используем умолчания PhantomHuntersConfig.load().
    def read(key, default=""):
        value = modes._read(p, "PhantomHunters.ini", key)
        return default if value is None else value.strip()

    # Условия показываем отдельно. Пресет не включает другие моды и не меняет ступени профессий.
    requirements = {}

    def require(key, *ids, default="true"):
        if read(key, default).lower() != "true":
            for sid in ids:
                requirements.setdefault(sid, []).append(key)

    require("HunterEnchant", "enchantstores", "enchantstock", "enchantresale", "regularbuyers")
    require("HunterLearning", "learningtrust", default="false")
    require("HunterRaids", "raidadmission")
    require("HunterClans", "clanrecruitreply", "clanwarmap", "clanwarsurrender")
    require("HunterClanWars", "clanwarmap", "clanwarsurrender")
    require("HunterParties", "farparty")
    require("HunterProfessionQuests", "guildtrial", default="false")
    if "2" not in read("HunterProfessionQuestTiers", "1").replace(" ", "").split(","):
        requirements.setdefault("guildtrial", []).append("HunterProfessionQuestTiers (2)")

    choices = []
    for key, (title, note, ids) in PRESETS.items():
        values = {sid: sid in ids for sid in available}
        choices.append({"id": key, "title": title, "note": note, "values": values})
    missing = [sid for sid in ALL if sid not in available]
    active = next((c["id"] for c in choices if not missing and c["values"] == available), None)
    return {"profile": p["id"], "current": available, "groups": GROUPS, "verified": VERIFIED, "choices": choices,
            "requirements": requirements, "missing": missing, "active": active, "performance": PERFORMANCE}


def apply(p: dict, preset: str, before: dict, keep: list) -> dict:
    """Проверяем подтверждённую разницу заново. От окна принимаем только исключения из пресета."""
    if not isinstance(preset, str) or preset not in PRESETS or not isinstance(before, dict) or not isinstance(keep, list):
        raise ValueError("Неизвестный пресет живого мира.")
    with write_lock:
        return _apply_locked(p, preset, before, keep)


def _apply_locked(p: dict, preset: str, before: dict, keep: list) -> dict:
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or modes.supported(p):
        raise ValueError("У этой хроники нет пресетов живого мира.")
    data = describe(p, modes.switches(p))
    if not data:
        raise ValueError("В этой сборке нет настроек живого мира.")
    if data["current"] != before or any(type(x) is not bool for x in before.values()):
        raise ValueError("Настройки изменились. Обнови страницу и сравни пресет заново.")
    if any(not isinstance(sid, str) or sid not in before for sid in keep):
        raise ValueError("В списке исключений есть неизвестная настройка.")
    target = next(c["values"] for c in data["choices"] if c["id"] == preset)
    delta = {sid: on for sid, on in target.items() if sid not in keep and on != before[sid]}
    return modes.set_switches(p, delta)
