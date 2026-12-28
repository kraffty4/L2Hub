# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Расписания Samurai Crow и Олимпиады High Five в штатных файлах сервера."""

import re
import xml.etree.ElementTree as ET

from . import catalog, configs, modes, paths

SIEGE_FILE = "SiegeSchedule.xml"
OLYMPIAD_FILE = "Olympiad.ini"
CASTLES = {"3": "Осада Гирана", "7": "Осада Годдарда"}
DAYS = ("SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY")
RECURRING = {"TvT": "Командный бой", "Deathmatch": "Все против всех", "CtF": "Захват флага", "ElpiesSchedule": "Нашествие эльпи"}
SEASON_NAMES = {"LetterCollector": "Сбор букв", "LegendOfTheWaterTemple": "Легенда Храма Воды",
                "LeonasDungeonEvent": "Подземелье Леоны", "ChefMonkeyEvent": "Шеф-обезьяна"}


# High Five. В OlympiadManager список 3×3 хранит целые команды, в двух других очередях — игроков.
# OlympiadCPeriod хранится в мс, рекомендован шаг 10 минут. За последние 10 минут заявки уже не принимаются.
JAVA_INT_MAX = 2_147_483_647
H5_FIELDS = {
    # ключ: раздел, подпись, минимум, максимум
    "OlympiadCPeriod": ("duration", "Продолжительность соревнований, мин", 20, 1440),
    "OlympiadClassedParticipants": ("queue", "Классовые бои, игроков одного класса", 2, JAVA_INT_MAX),
    "OlympiadNonClassedParticipants": ("queue", "Внеклассовые бои, игроков", 2, JAVA_INT_MAX),
    "OlympiadTeamsParticipants": ("queue", "Бои 3×3, команд", 2, JAVA_INT_MAX),
    "OlympiadMinMatchesForPoints": ("ranking", "Минимум боёв за период", 1, JAVA_INT_MAX),
    "HunterOlympiadLevel": ("hunters", "Уровень получения дворянства", 1, 85),
    "HunterOlympiadMax": ("hunters", "Охотников в очереди и на арене, максимум", 0, JAVA_INT_MAX),
    "HunterOlympiadChance": ("hunters", "Базовый шанс записи в минуту, %", 0, 100),
}


def ready(profile: dict) -> bool:
    """Сервер собран с патчем расписания (ess_crow 0284): в схеме осад есть атрибут minute. Без него минуты осады,
    время в окнах событий и предупреждения сервер не понимает, хотя файлы сохраняются."""
    if (profile.get("chronicle") or profile["id"]) == "ct26_highfive":
        return True  # расписание Олимпиады не зависит от патча осад Samurai Crow
    try:
        return b'name="minute"' in (catalog.server_dir(profile) / "game" / "data" / "xsd" / "SiegeSchedule.xsd").read_bytes()
    except OSError:
        return False


def _olympiad(profile: dict, high_five: bool) -> dict | None:
    hour = modes._read(profile, OLYMPIAD_FILE, "OlympiadStartTime")
    minute = modes._read(profile, OLYMPIAD_FILE, "OlympiadMin")
    days = modes._read(profile, OLYMPIAD_FILE, "OlympiadCompetitionDays")
    if hour is None or minute is None or days is None:
        return None
    # В High Five при штатном месячном цикле сервер игнорирует список дней.
    daily = high_five and (modes._read(profile, OLYMPIAD_FILE, "OlympiadUseCustomPeriodSettings") or "").lower() != "true"
    selected = None
    if not daily:
        numbers = [int(day) for day in days.split(",") if day.strip()]
        if any(not 1 <= day <= len(DAYS) for day in numbers):
            raise ValueError("В OlympiadCompetitionDays укажите дни недели от 1 до 7.")
        selected = list(dict.fromkeys(DAYS[day - 1] for day in numbers))
    return dict(id="olympiad", title="Начало" if high_five else "Олимпиада", kind="olympiad",
                time=f"{int(hour):02}:{int(minute):02}", days=selected)


def _high_five(profile: dict) -> list[dict]:
    clock = _olympiad(profile, True)
    rows = []
    for key, (kind, title, low, high) in H5_FIELDS.items():
        file = "PhantomHunters.ini" if kind == "hunters" else OLYMPIAD_FILE
        value = modes._read(profile, file, key)
        if kind == "duration":
            if not clock or value is None:
                raise ValueError("В Olympiad.ini нет расписания Олимпиады High Five.")
            value = f"{int(value) / 60000:g}"
        if value is not None:
            rows.append(dict(id=key, title=title, kind=kind, file=file, value=value, min=low, max=high,
                             step=10 if kind == "duration" else 1))
    return [clock, *rows]


def state(profile: dict) -> list[dict]:
    chronicle = profile.get("chronicle") or profile["id"]
    if chronicle not in ("ess_crow", "ct26_highfive") or modes.supported(profile):
        raise ValueError("Расписание доступно только для Samurai Crow и High Five.")
    if chronicle == "ct26_highfive":
        return _high_five(profile)
    rows = []
    try:
        file = configs._locate(catalog.server_dir(profile), "game", SIEGE_FILE)
        # У Mobius действует последняя запись замка (SiegeScheduleData кладёт их в карту по castleId) — её и показываем.
        last = {node.get("castleId"): node for node in ET.parse(file).getroot().findall("schedule")}
        for castle, node in last.items():
            day = node.get("day", "SUNDAY")
            if castle in CASTLES and node.get("siegeEnabled", "false").lower() in ("true", "1"):
                if day.isdigit() and 1 <= int(day) <= 7:  # Mobius принимает и «1», и «01»
                    day = DAYS[int(day) - 1]
                rows.append(dict(id=f"siege:{castle}", title=CASTLES[castle], kind="siege", days=[day],
                                 time=f"{int(node.get('hour', 16)):02}:{int(node.get('minute', 0)):02}"))
    except FileNotFoundError:
        pass
    except ET.ParseError as error:
        raise ValueError(f"{SIEGE_FILE} — {error}") from error
    if olympiad := _olympiad(profile, False):
        rows.append(olympiad)
    calendar = modes.calendar(profile)
    for key, title in RECURRING.items():
        if key in calendar.get("pvp", {}):
            rows.append(dict(id=key, title=title, kind="cron", value=calendar["pvp"][key]["value"]))
    for event in calendar.get("events", []):
        label, separator, _ = event["note"].partition(":")
        title = SEASON_NAMES.get(event["key"], label.strip() if separator and 0 < len(label) < 40 else event["key"])
        rows.append(dict(id=event["key"], title=title, kind="season", value=event["value"]))
    return rows


def _clock(value: str) -> tuple[str, str]:
    if not re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", value):
        raise ValueError("Время начала должно быть в формате ЧЧ:ММ.")
    hour, minute = value.split(":")
    return hour, minute


def _cron_ok(value: str) -> bool:
    if not value:
        return True
    for expression in value.split("|"):
        fields = expression.split()
        if len(fields) != 5:
            return False
        limits = ((0, 59, ()), (0, 23, ()), (1, 31, ()),
                  (1, 12, ("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")),
                  (0, 6, ("sun", "mon", "tue", "wed", "thu", "fri", "sat")))
        for field, (low, high, names) in zip(fields, limits):
            for part in field.lower().split(","):
                match = re.fullmatch(r"(\*|[0-9]+|[a-z]{3})(?:-([0-9]+|[a-z]{3}))?(?:/(\d{1,2}))?", part)
                if not match or (match[3] and not 1 <= int(match[3]) <= high - low + 1):
                    return False
                if any(not (low <= int(token) <= high if token.isdecimal() else token in names)
                       for token in match.groups()[:2] if token and token != "*"):
                    return False
                if match[2] and match[1] == "*":
                    return False
    return True  # диапазон через край («fri-mon», «22-2») разборщик Mobius понимает — не запрещаем


def save(profile: dict, values: dict) -> dict:
    known = {row["id"]: row for row in state(profile)}
    edits = []
    for event, value in values.items():
        row = known[event]
        kind = row["kind"]
        if kind in ("siege", "olympiad"):
            hour, minute = _clock(str(value.get("time", "")) if isinstance(value, dict) else "")
            days = value.get("days")
            if row["days"] is None:
                if days is not None:
                    raise ValueError("При стандартном цикле Олимпиада проходит каждый день.")
            elif (not isinstance(days, list) or not days or any(day not in DAYS for day in days)
                  or (kind == "siege" and len(days) != 1)):
                raise ValueError("Выберите дни проведения события.")
            if kind == "siege":
                edits.append(dict(part="game", file=SIEGE_FILE, key="schedule", value="", node="schedule",
                                  selector={"castleId": event.split(":")[1]},
                                  attributes={"day": days[0], "hour": str(int(hour)), "minute": str(int(minute))}))
            else:
                clock = {"OlympiadStartTime": str(int(hour)), "OlympiadMin": minute}
                if days:
                    clock["OlympiadCompetitionDays"] = ",".join(str(i) for i, d in enumerate(DAYS, 1) if d in days)
                edits.extend(dict(part="game", file=OLYMPIAD_FILE, key=key, value=val) for key, val in clock.items())
        elif "min" in row:
            if not re.fullmatch(r"[0-9]{1,10}", str(value)) or not row["min"] <= int(value) <= row["max"]:
                raise ValueError(f"{row['title']} — укажите целое число от {row['min']} до {row['max']}.")
            number = int(value)
            if kind == "duration":
                if number % row["step"]:
                    raise ValueError("Продолжительность соревнований задаётся с шагом 10 минут.")
                number *= 60000
            edits.append(dict(part="game", file=row["file"], key=event, value=str(number)))
        else:
            value = str(value).strip()
            if kind == "cron" and not _cron_ok(value):
                raise ValueError(f"{row['title']} — укажите пять корректных полей cron или оставьте поле пустым.")
            if kind == "season" and not modes._timed_window_ok(value):
                raise ValueError(f"{row['title']} — укажите действительные даты и время начала и окончания.")
            edits.append(dict(part="game", file=modes.CAL_FILE, key=event, value=value))
    result = configs.save_edits(catalog.server_dir(profile), paths.BACKUPS / "config" / profile["id"], edits)
    return {**result, "rows": state(profile)}
