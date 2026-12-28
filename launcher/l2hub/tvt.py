# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Правила PvP-ивентов High Five: TvT, Deathmatch, CtF. Пустые поля следуют за общими ключами при каждом запуске."""
from __future__ import annotations

import re

EVENTS = ("TvT", "Deathmatch", "CtF")
# Нижняя и верхняя границы скрипта, ключ для наследования. У трёх ивентов правила одни, приставка ключа — имя скрипта.
FIELDS = {
    "TvTMinParticipants": (2, 200, None),
    "TvTMaxParticipants": (2, 200, None),
    "TvTReservedSlots": (0, 200, None),
    "TvTFightMinutes": (1, 120, None),
    "TvTRegistrationMinutes": (1, 30, "PvpRegistrationMinutes"),
    "TvTMinLevel": (1, 200, "PvpMinLevel"),
    "TvTMaxLevel": (1, 200, None),
    "TvTLevelGap": (0, 200, "PvpLevelGap"),
    "TvTMinLive": (0, 200, None),
    "TvTHunterMax": (0, 200, "HunterPvpEventMax"),
    "TvTWinnerAdena": (0, 2_147_483_647, None),
    "TvTRewardMobs": (0, 1000, "PvpRewardMobs"),
    "TvTRewardWinnerFactor": (1, 10, "PvpRewardWinnerFactor"),
    "TvTRewardMedals": (0, 1000, "PvpRewardMedals"),
    "TvTRewardScrolls": (0, 1, "PvpRewardScrolls"),
}
RULES = {event: {event + key.removeprefix("TvT"): rule for key, rule in FIELDS.items()} for event in EVENTS}
KEYS = {key: "bool" if key.endswith("RewardScrolls") else "int" for rules in RULES.values() for key in rules}
_ERRORS = {
    "TvT": ("Проверьте время и дни недели командного боя.", "Выберите, выдавать ли свитки за командный бой."),
    "Deathmatch": ("Проверьте время и дни недели боя «каждый за себя».", "Выберите, выдавать ли свитки за бой «каждый за себя»."),
    "CtF": ("Проверьте время и дни недели захвата флага.", "Выберите, выдавать ли свитки за захват флага."),
}


def ready(profile: dict, pvp: dict) -> list[str]:
    """Ивенты, у которых в конфиге есть все свои ключи: старая сборка их не понимает."""
    if (profile.get("chronicle") or profile["id"]) != "ct26_highfive":
        return []
    return [event for event in EVENTS if RULES[event].keys() | {event} <= pvp.keys()]


def settings(profile: dict, pvp: dict) -> dict | None:
    from . import modes

    events = ready(profile, pvp)
    if not events:
        return None
    hunters = {key: modes._read(profile, "PhantomHunters.ini", key) or default for key, default in
               (("HunterPvpEvents", "True"), ("HunterPvpEventMax", "12"), ("HunterPvpEventChance", "30"))}
    return {"events": events, "fields": {key: rule for event in events for key, rule in RULES[event].items()}, "hunters": hunters}


def cron_ok(value: str) -> bool:
    """Расписание ивента. Кроме обычного cron сервер (SchedulingPattern Mobius) понимает «L» — последний день месяца,
    сдвиг «~N:» или «+N:» перед полем и шестое поле «+N» — сдвиг в неделях; такие выражения не отклоняем."""
    from .event_schedule import _cron_ok

    plain = []
    for expression in value.split("|"):
        fields = expression.split()
        if len(fields) == 6 and re.fullmatch(r"\+[0-9]{1,3}", fields[5]):
            fields.pop()
        fields = [re.sub(r"^[~+][0-9]{1,4}:", "", field) for field in fields]
        if len(fields) == 5:
            fields[2] = re.sub(r"(?i)(?<![a-z0-9])l(?![a-z0-9])", "31", fields[2])
        plain.append(" ".join(fields))
    return _cron_ok("|".join(plain))


def validate(pvp: dict, edits: dict, event: str = "TvT") -> None:
    """Правки одного ивента вместе с общими ключами, от которых он зависит. Соседние ивенты проверяются своими вызовами."""
    fields, (bad_time, bad_scrolls) = RULES[event], _ERRORS[event]
    if event in edits and not cron_ok(str(edits[event]).strip()):
        raise ValueError(bad_time)
    values = {key: entry["value"] for key, entry in pvp.items()}
    values.update({key: str(value).strip() for key, value in edits.items()})
    for key, (low, high, parent) in fields.items():
        # При наследовании общий ключ проверяет календарь. Сервер сам ограничивает его значение.
        if key not in edits or (parent and not values[key]):
            continue
        value = values[key]
        if KEYS[key] == "bool":
            if value not in ("True", "False"):
                raise ValueError(bad_scrolls)
        elif not re.fullmatch(r"[0-9]{1,10}", value) or not low <= int(value) <= high:
            raise ValueError(f"{key} — укажите число от {low} до {high}.")

    def number(key):
        source = key if values[key] or not fields[key][2] else fields[key][2]
        value = values.get(source, "")
        if not re.fullmatch(r"[0-9]{1,10}", value):
            raise ValueError(f"{source} — укажите целое число.")
        # В minLevel Mobius общая нижняя граница округляется вверх до единицы.
        return max(1, int(value)) if source == "PvpMinLevel" else int(value)

    low, high, seats = event + "MinLevel", event + "MaxLevel", event + "MaxParticipants"
    levels = (high, low) if values[low] else (high, low, "PvpMinLevel")
    changed = next((key for key in levels if key in edits), None)
    if changed and number(low) > number(high):
        raise ValueError(f"{changed} — минимальный уровень выше максимального.")
    crowd = [event + key for key in ("MinParticipants", "MinLive", "ReservedSlots")]
    if edits.keys() & {seats, *crowd}:
        if max(map(number, crowd)) > number(seats):
            raise ValueError("Для такого состава или резерва нужно больше мест.")


def snapshot(status: dict | None) -> dict | None:
    """Передаём окну только время и уровни свободных кандидатов из штатного отчёта охотников."""
    if not isinstance(status, dict) or not isinstance(status.get("time"), int) or not isinstance(status.get("hunters"), list):
        return None
    online = [h for h in status["hunters"] if isinstance(h, dict) and h.get("online")]
    if not online or any(not isinstance(h.get("pvpFree"), bool) for h in online):
        return None
    return {"at": status["time"], "levels": [h["level"] for h in online if h["pvpFree"] and isinstance(h.get("level"), int)]}
