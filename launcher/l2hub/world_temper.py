# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""«Нрав мира» High Five: дружелюбный, реальный, чистилище — готовые значения обычных ключей ссор, войн и ПК (docs/PRESETS.md).

Режим ничего не хранит: какой он сейчас, видно по самим ключам, поменял любой руками — «свой». Ставит его только кнопка, обновление программы — никогда.
Сравнение, копии файлов и откат — общие с конструктором и пресетами (world_changes.py)."""

from . import configs, modes

HUNTERS, PLAYER, PVP, RATES = "PhantomHunters.ini", "Player.ini", "PVP.ini", "Rates.ini"
FILES = (HUNTERS, PLAYER, PVP, RATES)

# Ключ → файл, подпись, значения по режимам: дружелюбный, реальный, чистилище. None — режим этот ключ не трогает:
# что игрок включил сам (войны, вылазки, караван, награды), то и останется.
ROWS = (
    ("HunterPkShare", HUNTERS, "Пешек с ПК-нравом, %", ("0", "3", "10")),
    ("HunterPkMax", HUNTERS, "Красных пешек разом, не больше", ("3", "3", "8")),
    ("HunterPkPlayers", HUNTERS, "ПК нападают и на тебя, с угрозой за 5–10 секунд", ("False", "False", "True")),
    ("HunterRevenge", HUNTERS, "Кровь за кровь: пешка-враг сама нападает на обидчика", ("False", "True", "True")),
    ("HunterPkOutcry", HUNTERS, "Мир помнит убийц", ("True", "True", "True")),
    ("HunterBounties", HUNTERS, "Награда за голову ПК", (None, "True", "True")),
    ("HunterFriendDefence", HUNTERS, "Друзья вступаются", ("True", "True", "True")),
    ("HunterQuarrels", HUNTERS, "Ссоры с поводом и примирения", ("True", "True", "True")),
    ("HunterRivals", HUNTERS, "Соперники", (None, "True", "True")),
    ("HunterBrawls", HUNTERS, "Махачи пешек-врагов", ("True", "True", "True")),
    ("HunterBrawlChance", HUNTERS, "Шанс сорваться в махач, %", ("25", "50", "80")),
    ("HunterBrawlGrudge", HUNTERS, "С какой обиды лезут драться", ("5", "5", "3")),
    ("HunterBrawlLevelGap", HUNTERS, "Разница уровней в махаче, не больше", ("3", "3", "5")),
    ("HunterBrawlWitness", HUNTERS, "Махачи только при зрителе", ("True", "False", "False")),
    ("HunterContestRudeChance", HUNTERS, "Шанс нахамить за моба, %", ("20", "40", "70")),
    ("HunterSpotDisputes", HUNTERS, "Споры за место с тобой", ("False", "True", "True")),
    ("HunterSpotDisputeShare", HUNTERS, "Пешек, которые спорят за место, %", ("25", "25", "60")),
    ("HunterLootFights", HUNTERS, "Разборки из-за дропа", ("False", "True", "True")),
    ("HunterRaidRivals", HUNTERS, "Соперники на рейдбоссе", ("False", "True", "True")),
    ("HunterClanWars", HUNTERS, "Войны кланов", (None, "True", "True")),
    ("HunterClanWarsPlayer", HUNTERS, "Кланы пешек воюют и с твоим кланом", ("False", "True", "True")),
    ("HunterClanWarGrudge", HUNTERS, "С какой обиды кланы начинают войну", ("15", "15", "8")),
    ("HunterClanSorties", HUNTERS, "Вылазки кланов", (None, None, "True")),
    ("CaravanEnabled", HUNTERS, "Караван с грабителями", (None, None, "True")),
    ("AltKarmaPlayerCanShop", PLAYER, "Магазин открыт красному игроку", ("True", "False", "False")),
)
MODES = (
    ("friendly", "Дружелюбный", "Ворчат, но мирятся. ПК среди пешек нет, за место с тобой не спорят."),
    ("real", "Реальный", "Как на живом сервере: ссоры, соперники, войны, редкие ПК и охота на них."),
    ("purgatory", "Чистилище", "На дальних местах опасно всегда. Без друзей и клана тяжело."),
)
# Злее официального, действует и на живого. Только с галкой; снята — возвращаем официальное, если стоит наше.
CRUEL = (
    ("MinimumPKRequiredToDrop", PVP, "Со скольких убийств красный теряет вещи", "6", "3"),
    ("KarmaRateDrop", RATES, "Шанс красного потерять вещи при смерти, %", "40", "70"),
)
CRUEL_MODE = "purgatory"


def _same(a, b) -> bool:
    return a.strip().lower() == b.strip().lower()


def _now(p: dict) -> dict:
    """Ключи этой сборки. Нет ПК-нрава — сборка старая, режимов у неё нет."""
    rows = [(key, file) for key, file, *_ in ROWS] + [(key, file) for key, file, *_ in CRUEL]
    values = {key: modes._read(p, file, key) for key, file in rows}  # noqa: SLF001 — одно чтение ключей на окно
    return {key: v for key, v in values.items() if v is not None}


def _targets(current: dict, index: int, cruel: bool) -> dict:
    out = {key: values[index] for key, _, _, values in ROWS if values[index] is not None and key in current}
    angry = all(_same(current.get(key, ""), harsh) for key, _, _, _, harsh in CRUEL)
    for key, _, _, official, harsh in CRUEL:
        if key in current and (cruel or angry):
            out[key] = harsh if cruel else official
    return out


def describe(p: dict) -> dict | None:
    if (p.get("chronicle") or p["id"]) != "ct26_highfive" or modes.supported(p):
        return None
    current = _now(p)
    if "HunterPkShare" not in current:
        return None
    titles = {key: title for key, _, title, *_ in ROWS + CRUEL}
    choices = []
    for i, (mode, title, note) in enumerate(MODES):
        values = _targets(current, i, False)
        choices.append({"id": mode, "title": title, "note": note, "values": values})
    # Галка злого дропа режима не меняет: это отдельная строка.
    own = {key for key, *_ in ROWS}
    active = next((c["id"] for c in choices if all(_same(current[k], v) for k, v in c["values"].items() if k in own)), None)
    return {"profile": p["id"], "current": current, "titles": titles, "choices": choices, "active": active,
            "cruel": {"mode": CRUEL_MODE, "on": all(_same(current.get(k, ""), harsh) for k, _, _, _, harsh in CRUEL),
                      "values": {key: harsh for key, _, _, _, harsh in CRUEL if key in current}},
            "restart": [key for key, file, *_ in ROWS + CRUEL if file != HUNTERS]}


def apply(p: dict, mode: str, before: dict, keep: list, cruel: bool = False) -> dict:
    """Окно присылает то, что показывало: значения «до», исключения и галку. Разошлось с файлами — отказ."""
    if mode not in [m[0] for m in MODES] or not isinstance(before, dict) or not isinstance(keep, list) or type(cruel) is not bool:
        raise ValueError("Неизвестный нрав мира.")
    if cruel and mode != CRUEL_MODE:
        raise ValueError("Дроп злее официального есть только в «Чистилище».")
    with configs.write_lock:
        data = describe(p)
        if not data:
            raise ValueError("В этой сборке нрав мира не меняется.")
        if data["current"] != before:
            raise ValueError("Настройки изменились. Обнови страницу и сравни ещё раз.")
        if any(not isinstance(key, str) or key not in before for key in keep):
            raise ValueError("В списке исключений есть неизвестная настройка.")
        target = _targets(before, [m[0] for m in MODES].index(mode), cruel)
        delta = {key: value for key, value in target.items() if key not in keep and not _same(before[key], value)}
        if not delta:
            return {"changed": []}
        files = {key: file for key, file, *_ in ROWS + CRUEL}
        from . import world_changes  # noqa: PLC0415 — журнал отката общий, а он сам читает модули настроек

        result = world_changes.apply_temper(p, [{"part": "game", "file": files[key], "key": key, "value": value} for key, value in delta.items()])
    return {"changed": list(delta), "backup": result["backup"], "restart": any(files[key] != HUNTERS for key in delta)}