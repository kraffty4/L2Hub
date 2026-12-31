# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящие герои под ИИ: кого из персонажей мира можно звать и чем ему можно заниматься (docs/PHANTOMS.md, 4.198).

Три уровня — сервер, аккаунт, персонаж. Явное «нет» аккаунта запрещает вызов даже при «да» героя.
В остальных случаях действует ближайший заданный ответ. Лежит в базе мира, таблица l2hub_alts: её же
читает сервер (PhantomAltsModel). Правила наследования здесь и там одни, их сверяет tests/test_alts.py.
"""

from . import modes, population, servers

TABLE = "l2hub_alts"
SWITCH = "hunteralts"
# Поле → общий режим, пока его не меняли. Порядок — порядок столбцов в базе и в окне.
FIELDS = {"live": True, "summon": True, "hunt": True, "party": True, "trade": False, "craft": False, "upgrade": False, "events": False}
SCOPES = {"server": "s", "account": "a", "char": "c"}
COLUMNS = ", ".join(FIELDS)
# То же, слово в слово, создаёт сервер (PhantomAlts.TABLE).
CREATE = (f"CREATE TABLE IF NOT EXISTS {TABLE} (scope CHAR(1) NOT NULL, target VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, "
          + ", ".join(f"{f} TINYINT NULL" for f in FIELDS)
          + ", PRIMARY KEY (scope, target)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci")


def switch(p: dict) -> bool | None:
    """Включён ли HunterAlts; None — в этой сборке его нет."""
    return next((s["value"] for s in modes.switches(p) if s["id"] == SWITCH and s["available"]), None)


def _rows(p: dict) -> dict[tuple[str, str], dict]:
    """{(область, цель): {"born": дата, поле: True/False/None}}; таблицы ещё нет — пусто."""
    if not servers.db_query(p, f"SHOW TABLES LIKE '{TABLE}'"):
        return {}
    out = {}
    for scope, target, born, *values in servers.db_query(p, f"SELECT scope, target, born, {COLUMNS} FROM {TABLE}"):
        out[scope, population._unescape(target).lower()] = {"born": born, **{f: None if v == "NULL" else v != "0" for f, v in zip(FIELDS, values)}}
    return out


def _own(row: dict | None) -> dict:
    """Только заданное на этом уровне."""
    return {f: row[f] for f in FIELDS if row and row[f] is not None}


def _characters(p: dict) -> list[dict]:
    rows = servers.db_query(p, "SELECT charId, char_name, account_name, level, classid, online, CAST(createDate AS CHAR) FROM characters "
                               f"WHERE {servers.not_phantom_sql(p)} ORDER BY account_name, level DESC, char_name")
    return [{"id": int(i), "name": population._unescape(n), "account": population._unescape(a), "level": int(lvl), "class": int(cls), "online": on == "1", "born": born}
            for i, n, a, lvl, cls, on, born in rows]


def read(p: dict) -> dict:
    rows = _rows(p)
    server = {**FIELDS, **_own(rows.get(("s", "")))}
    accounts: dict[str, dict] = {}
    for ch in _characters(p):
        account = accounts.setdefault(ch["account"].lower(), {"name": ch["account"], "set": _own(rows.get(("a", ch["account"].lower()))), "chars": []})
        row = rows.get(("c", str(ch["id"])))
        # Номер удалённого персонажа достаётся новому: чужую настройку выдаёт дата создания.
        account["chars"].append({"id": ch["id"], "name": ch["name"], "level": ch["level"], "class": ch["class"], "online": ch["online"],
                                 "set": _own(row) if row and row["born"] == ch["born"] else {}})
    return {"server": server, "accounts": list(accounts.values())}


def save(p: dict, scope: str, target: str, field: str, value: bool | None) -> str | None:
    """Записать одно поле; None — «как выше». Возвращает причину отказа или None."""
    if scope not in SCOPES or field not in FIELDS or value not in (True, False, None):
        return "Неизвестная настройка."
    if scope == "server" and (target or value is None):
        return "Общему режиму нужен ответ «да» или «нет»."
    target, born = str(target), ""
    if scope != "server":
        found = [c for c in _characters(p) if (str(c["id"]) == target if scope == "char" else c["account"].lower() == target.lower())]
        if not found:
            return "Такого аккаунта или персонажа в этом мире уже нет."
        target, born = (target, found[0]["born"]) if scope == "char" else (found[0]["account"].lower(), "")
    code = SCOPES[scope]
    row = _rows(p).get((code, target))
    if row and row["born"] != born:
        row = None
    values = {**{f: None for f in FIELDS}, **_own(row), field: value}
    where = f"scope='{code}' AND target={population._sql_text(target)}"
    if all(v is None for v in values.values()):
        change = f"DELETE FROM {TABLE} WHERE {where}"
    else:
        cells = ", ".join("NULL" if v is None else str(int(v)) for v in values.values())
        change = f"REPLACE INTO {TABLE} (scope, target, born, {COLUMNS}) VALUES ('{code}', {population._sql_text(target)}, '{born}', {cells})"
    servers.db_script(p, f"{CREATE};\n{change};\n")
    return None