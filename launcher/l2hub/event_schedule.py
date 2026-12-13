"""Расписания Samurai Crow в штатных файлах сервера."""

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


def _check_profile(profile: dict) -> None:
    if (profile.get("chronicle") or profile["id"]) != "ess_crow" or modes.supported(profile):
        raise ValueError("Расписание доступно только для Samurai Crow.")


def state(profile: dict) -> list[dict]:
    _check_profile(profile)
    rows = []
    try:
        file = configs._locate(catalog.server_dir(profile), "game", SIEGE_FILE)
        for node in ET.parse(file).getroot().findall("schedule"):
            castle = node.get("castleId")
            day = node.get("day", "SUNDAY")
            if castle in CASTLES and node.get("siegeEnabled", "false").lower() in ("true", "1"):
                if len(day) == 1 and day in "1234567":
                    day = DAYS[int(day) - 1]
                rows.append(dict(id=f"siege:{castle}", title=CASTLES[castle], kind="siege", days=[day],
                                 time=f"{int(node.get('hour', 16)):02}:{int(node.get('minute', 0)):02}"))
    except FileNotFoundError:
        pass
    except ET.ParseError as error:
        raise ValueError(f"{SIEGE_FILE} — {error}") from error
    olympiad_hour = modes._read(profile, OLYMPIAD_FILE, "OlympiadStartTime")
    olympiad_minute = modes._read(profile, OLYMPIAD_FILE, "OlympiadMin")
    olympiad_days = modes._read(profile, OLYMPIAD_FILE, "OlympiadCompetitionDays")
    if olympiad_hour is not None and olympiad_minute is not None and olympiad_days is not None:
        rows.append(dict(id="olympiad", title="Олимпиада", kind="olympiad",
                         time=f"{int(olympiad_hour):02}:{int(olympiad_minute):02}",
                         days=[DAYS[int(day) - 1] for day in olympiad_days.split(",")]))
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
                if match[2]:
                    bounds = [int(token) if token.isdecimal() else names.index(token) + low for token in match.groups()[:2]]
                    if bounds[0] > bounds[1]:
                        return False
    return True


def save(profile: dict, values: dict) -> dict:
    known = {row["id"]: row for row in state(profile)}
    edits = []
    for event, value in values.items():
        row = known[event]
        kind = row["kind"]
        if kind in ("siege", "olympiad"):
            hour, minute = _clock(value["time"])
            days = value["days"]
            if (not isinstance(days, list) or not days or any(day not in DAYS for day in days)
                    or (kind == "siege" and len(days) != 1)):
                raise ValueError("Выберите дни проведения события.")
            if kind == "siege":
                edits.append(dict(part="game", file=SIEGE_FILE, key="schedule", value="", node="schedule",
                                  selector={"castleId": event.split(":")[1]},
                                  attributes={"day": days[0], "hour": str(int(hour)), "minute": str(int(minute))}))
            else:
                edits.extend(dict(part="game", file=OLYMPIAD_FILE, key=key, value=val)
                             for key, val in (("OlympiadStartTime", str(int(hour))), ("OlympiadMin", minute),
                                              ("OlympiadCompetitionDays", ",".join(str(i) for i, d in enumerate(DAYS, 1) if d in days))))
        else:
            value = str(value).strip()
            if kind == "cron" and not _cron_ok(value):
                raise ValueError(f"{row['title']} — укажите пять корректных полей cron или оставьте поле пустым.")
            if kind == "season" and not modes._timed_window_ok(value):
                raise ValueError(f"{row['title']} — укажите действительные даты и время начала и окончания.")
            edits.append(dict(part="game", file=modes.CAL_FILE, key=event, value=value))
    result = configs.save_edits(catalog.server_dir(profile), paths.BACKUPS / "config" / profile["id"], edits)
    return {**result, "rows": state(profile)}
