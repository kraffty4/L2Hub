# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Словарь английского интерфейса L2Hub: выгрузка русских строк окна и ядра, слияние переводов.

Исходные строки — русские, прямо в коде (app.js, world.js, index.html, сообщения l2hub/*.py, подписи из *.json).
Переводчик окна (launcher/l2hub/ui/i18n.js) меняет их в DOM по словарю launcher/l2hub/ui/i18n/en.js:
ключ — русская строка без лишних пробелов, {0}, {1} — подстановки (из ${…} шаблонов JS и {…} f-строк Python).
Разметка внутри строк режется по тегам: каждый текстовый кусок — свой ключ, как текстовый узел в DOM.

    python -X utf8 tools/i18n_extract.py              # обновить ключи словаря (переводы сохраняются), сводка
    python -X utf8 tools/i18n_extract.py --todo F     # непереведённые ключи — в JSON-список F
    python -X utf8 tools/i18n_extract.py --merge F    # переводы из JSON-объекта F {ru: en} — в словарь, с проверкой
    python -X utf8 tools/i18n_extract.py --prune      # заодно убрать ключи, которых в коде больше нет
    python -X utf8 tools/i18n_extract.py --seen F     # строки из JSON-списка F — в ui/i18n/seen.json (см. ниже)
    python -X utf8 tools/i18n_extract.py --lint       # ключи, которые i18n.js не сопоставит надёжно (см. «Проверка ключей»)
    python -X utf8 tools/i18n_extract.py --keys <папка game/config сборки>…  [--todo F | --merge F]

--keys — подсказки страницы «Все ключи»: это комментарии наших ini, абзацами до тысячи знаков, поэтому они не в общем словаре, а в
ui/i18n/keys_en.js: «Файл.ini:Ключ» (у заголовка раздела — «Файл.ini#Заголовок») → [хеш русского текста, перевод]. --todo пишет без
перевода и с устаревшим хешем, --merge берёт {адрес: перевод}. Подсказки самого Mobius и так английские.

Текст confirm()/alert() i18n.js переводит построчно — и ключи у него по строкам (js_keys). Из wipe.py и brain.py берутся
только сообщения для окна (PY_NARROW), из профилей хроник — описание системы клиента и уровни доступа.

Строки, которых нет в коде, но окно их показывает (комментарии конфигов сервера в календаре событий, тексты
из L2HubWorld.json и т. п.), видно в дев-режиме: L2I18N.missing в консоли окна с ?lang=en. Их список — в seen.json,
выгрузка берёт их ключами наравне с кодом.
"""

import argparse
import ast
import hashlib
import html
import json
import re
import sys
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PKG = ROOT / "launcher" / "l2hub"
UI = PKG / "ui"
DICT = UI / "i18n" / "en.js"
SEEN = UI / "i18n" / "seen.json"
KEYS = UI / "i18n" / "keys_en.js"
# Словари переписываются целиком, поэтому шапка с лицензией (tools/license_headers.py) — часть их начала.
SIGN = ("// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub\n"
        "// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0\n")
KEYS_HEAD = SIGN + "// Английские подсказки страницы «Все ключи»: адрес ключа → [хеш русского комментария, перевод]. Ведёт tools/i18n_extract.py --keys.\nwindow.L2_KEYS_EN = "
PROFILES = ROOT / "profiles"
HEAD = SIGN + "// Английский словарь окна L2Hub: ключ — русская строка, {0}, {1} — подстановки. Ключи — tools/i18n_extract.py.\nwindow.L2_EN = "
JS = ["app.js", "tvt.js", "settings.js", "world_builder.js", "monitor.js", "world.js", "worldmap.js", "l2solo.js", "gmshop.js", "geodata.js"]
# Ядро, чьи сообщения видны в окне. cli.py и пока wipe.py — консоль агентов, brain.py, worldtalk.py и knowledge.py — промпты моделей: не интерфейс.
# geosets.py — в карточке геодаты видны ошибки проверки папок и меток при восстановлении.
# essence_names.py и essence_zone_texts.py — данные DAT клиента. В словарь окна идут сообщения об ошибках чтения.
PY_SKIP = {"cli.py", "wipe.py", "brain.py", "worldtalk.py", "forum.py", "knowledge.py", "devserver.py", "monitor.py", "__init__.py", "l2ini.py",
           "geosets.py", "essence_names.py", "essence_zone_texts.py"}
# Из пропущенных файлов окно всё же показывает отдельные сообщения: ошибки вайпа и его blocker() («Бэкапы» → вайп),
# ошибки запроса к модели («Проверить», замер, «LLM недоступна») и «Забыть» из «Разума». Берём только их: текст raise
# в названных функциях («*» — во всех) и значения return. Промпты моделей так в словарь не попадают.
PY_NARROW = {"wipe.py": {"raise": "*", "return": {"blocker"}},
             "geosets.py": {"raise": {"_check_entry", "_check_name", "_switch_marker", "require_stopped", "_check_folder", "add_folder",
                                      "page_fetch", "page_switch", "_switch", "remove_custom", "require_ready", "start_guard"}, "return": {"_reference_error"}},
             "brain.py": {"raise": {"_request_llm", "mind_forget"}},
             "essence_names.py": {"raise": "*"},
             "l2ini.py": {"raise": {"with_server_addr"}}}  # «Файл для друга» и починка адреса перед запуском
# l2solo_ru.json — перевод речи ботов L2Solo, а не окно.
JSON_SKIP = {"mobius_pins.json", "runtimes.json", "l2solo_pin.json", "updates.json", "feedback.json", "l2solo_ru.json", "gm_shops.json", "settings_words.json"}
CYR = re.compile(r"[А-Яа-яЁё]")
PH = re.compile(r"\{\d+\}")
TAG = re.compile(r"<(?:[^>\"'{]|\"[^\"]*\"|'[^']*'|\{\d+\})*>")
ATTR = re.compile(r"\b(?:title|placeholder|aria-label|alt)=\"([^\"]*)\"")


def norm(s: str) -> str:
    return re.sub(r"\s+", " ", s).strip()


def clean(s: str) -> str:
    """Без точки-разделителя и тире по краям: «· {0} ч {1} мин» и «{0} ч {1} мин» — один ключ (i18n.js срезает так же)."""
    return re.sub(r"^[·—–]\s+|\s+[·—–]$", "", norm(s))


def renumber(s: str) -> str:
    n = iter(range(1000))
    return PH.sub(lambda _: "{%d}" % next(n), s)


def pieces(text: str, markup: bool = True) -> list[str]:
    """Строка (возможно, с разметкой) → ключи: текстовые куски между тегами и подсказки в атрибутах тегов."""
    out = []
    if markup:
        for tag in TAG.findall(text):
            out += ATTR.findall(tag)
        out += TAG.split(text)
    else:  # текст страницы, уже без тегов: «<номер коммита>» в нём — не тег
        out = [text]
    keys = []
    for p in out:
        p = clean(html.unescape(p))
        if not CYR.search(p):
            continue
        # Подстановки по краям — это соседние узлы или числа: «{0} ботов» оставляем, а «{0}» в начале и конце
        # куска не обрезаем — иначе «{0} с» и «с» станут одним ключом и потеряют смысл.
        keys.append(renumber(p))
    return keys


# ---------- JS ----------

REGEX_BEFORE = set("(,=:[!&|?{};+-*%<>~^")
ESC = {"n": "\n", "t": "\t", "r": "\r", "b": "", "f": "", "v": "", "0": ""}


def unescape(raw: str) -> str:
    def one(m: re.Match) -> str:
        e = m.group(1)
        if e[0] == "u":
            return chr(int(e[2:-1] if e[1] == "{" else e[1:], 16))
        if e[0] == "x":
            return chr(int(e[1:], 16))
        return ESC.get(e, e)

    return re.sub(r"\\(u\{[0-9a-fA-F]+\}|u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|[\s\S])", one, raw)


DIALOG = re.compile(r"(?<![\w.$])(?:window\.)?(?:confirm|alert)\(\s*$")


def js_strings(src: str, meta: list | None = None) -> list[str]:
    """Строки и шаблоны JS со вложенными ${…}: шаблон → текст с {n}, строки внутри ${…} — отдельно.
    meta (если дан) получает на каждую строку {"text", "exprs" — исходники ${…} по номерам {n}, "dialog" — аргумент
    confirm()/alert(), "line"}: это для --lint и для ключей диалогов по строкам."""
    found = []

    def push(val: str, at: int, ex: list[str]) -> None:
        found.append(val)
        if meta is not None:
            meta.append({"text": val, "exprs": ex, "dialog": bool(DIALOG.search(src[max(0, at - 40):at])),
                         "line": src.count("\n", 0, at) + 1})

    def read_quote(i: int, q: str) -> tuple[str, int]:
        buf = []
        i += 1
        while i < len(src) and src[i] != q:
            if src[i] == "\\":
                buf.append(src[i:i + 2])
                i += 2
                continue
            buf.append(src[i])
            i += 1
        return unescape("".join(buf)), i + 1

    def read_template(i: int) -> tuple[str, int, list[str]]:
        buf, n, ex = [], 0, []
        i += 1
        while i < len(src) and src[i] != "`":
            if src[i] == "\\":
                m = re.compile(r"\\(u\{[0-9a-fA-F]+\}|u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|[\s\S])").match(src, i)
                buf.append(unescape(m.group(0)))
                i = m.end()
            elif src.startswith("${", i):
                start = i + 2
                i = scan(start, "}")
                if re.search(r"</?[a-z][^<>]*>", src[start:i - 1]):
                    buf.append("<x>")  # подстановка с разметкой — граница текстовых узлов, как тег
                else:
                    buf.append("{%d}" % n)
                    ex.append(src[start:i - 1])
                    n += 1
            else:
                buf.append(src[i])
                i += 1
        return "".join(buf), i + 1, ex

    def scan(i: int, until: str | None) -> int:
        depth, prev = 0, "("
        while i < len(src):
            c = src[i]
            if until and c == until and depth == 0:
                return i + 1
            if src.startswith("//", i):
                i = src.find("\n", i)
                i = len(src) if i < 0 else i
                continue
            if src.startswith("/*", i):
                i = src.index("*/", i) + 2
                continue
            if c in "'\"":
                at = i
                val, i = read_quote(i, c)
                push(val, at, [])
                prev = "a"
                continue
            if c == "`":
                at = i
                val, i, ex = read_template(i)
                push(val, at, ex)
                prev = "a"
                continue
            if c == "/" and prev in REGEX_BEFORE:
                i += 1
                cls = False
                while i < len(src) and (src[i] != "/" or cls):
                    if src[i] == "\\":
                        i += 1
                    elif src[i] == "[":
                        cls = True
                    elif src[i] == "]":
                        cls = False
                    i += 1
                i += 1
                prev = "a"
                continue
            if c in "{([":
                depth += 1
            elif c in "})]":
                depth -= 1
            if not c.isspace():
                prev = c
                if c.isalnum() or c in "_$":
                    # return /re/ и typeof /re/ — редкость; слово — как операнд
                    j = i
                    while j < len(src) and (src[j].isalnum() or src[j] in "_$"):
                        j += 1
                    word = src[i:j]
                    prev = "(" if word in ("return", "typeof", "case") else "a"
                    i = j
                    continue
            i += 1
        return i

    scan(0, None)
    return found


# ---------- HTML ----------

class Page(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.texts, self.scripts, self._script = [], [], False

    def handle_starttag(self, tag, attrs):
        self._script = tag in ("script", "style")
        for k, v in attrs:
            if k in ("title", "placeholder", "aria-label", "alt") and v:
                self.texts.append(v)

    def handle_endtag(self, tag):
        self._script = False

    def handle_data(self, data):
        (self.scripts if self._script else self.texts).append(data)


# ---------- Python ----------

def _docstrings(tree: ast.AST) -> set[int]:
    docs = set()
    for node in ast.walk(tree):
        if isinstance(node, (ast.Module, ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)) and node.body:
            first = node.body[0]
            if isinstance(first, ast.Expr) and isinstance(first.value, ast.Constant) and isinstance(first.value.value, str):
                docs.add(id(first.value))
    return docs


def _narrow_roots(tree: ast.AST, rule: dict) -> list[ast.AST]:
    """Поддеревья файла из PY_NARROW: текст исключений в raise и значения return в названных функциях."""
    roots, seen = [], set()
    for fn in ast.walk(tree):
        if not isinstance(fn, (ast.FunctionDef, ast.AsyncFunctionDef)):
            continue
        for kind, cls in (("raise", ast.Raise), ("return", ast.Return)):
            want = rule.get(kind, ())
            if want != "*" and fn.name not in want:
                continue
            for node in ast.walk(fn):
                value = node.exc if isinstance(node, ast.Raise) else node.value if isinstance(node, ast.Return) else None
                if isinstance(node, cls) and value is not None and id(value) not in seen:
                    seen.add(id(value))
                    roots.append(value)
    return roots


def py_records(src: str, rule: dict | None = None) -> list[dict]:
    """Строки Python: f-строка → текст с {n} и исходниками подстановок. rule — узкое правило из PY_NARROW."""
    tree = ast.parse(src)
    docs = _docstrings(tree)
    roots = [tree] if rule is None else _narrow_roots(tree, rule)
    nodes = [n for r in roots for n in ast.walk(r)]
    out = []
    inner = set()
    for node in nodes:
        if isinstance(node, ast.JoinedStr):
            buf, ex = [], []
            for v in node.values:
                if isinstance(v, ast.Constant):
                    buf.append(str(v.value))
                    inner.add(id(v))
                else:
                    buf.append("{%d}" % len(ex))
                    ex.append(ast.get_source_segment(src, v.value) or "")
            out.append({"text": "".join(buf), "exprs": ex, "line": node.lineno, "dialog": False})
    for node in nodes:
        if isinstance(node, ast.Constant) and isinstance(node.value, str) and id(node) not in docs and id(node) not in inner:
            out.append({"text": node.value, "exprs": [], "line": node.lineno, "dialog": False})
    return out


def py_strings(src: str, rule: dict | None = None) -> list[str]:
    return [r["text"] for r in py_records(src, rule)]


def json_strings(v) -> list[str]:
    if isinstance(v, str):
        return [v]
    if isinstance(v, list):
        return [s for x in v for s in json_strings(x)]
    if isinstance(v, dict):
        return [s for k, x in v.items() if not k.startswith("_") for s in json_strings(x)]  # "_comment" — для людей
    return []


def js_keys(src: str) -> list[str]:
    """Ключи из исходника JS. Текст confirm()/alert() i18n.js переводит построчно (окно браузера — не DOM, абзацы
    держатся переводами строк), поэтому и ключ у такого текста — на каждую строку, а не одна склеенная строка."""
    meta: list[dict] = []
    js_strings(src, meta)
    return [k for m in meta for line in (m["text"].split("\n") if m["dialog"] else [m["text"]]) for k in pieces(line)]


# ---------- Подсказки «Все ключи» ----------

def key_hints(folder: Path) -> dict[str, str]:
    """Русские комментарии ключей и заголовки разделов ini сборки: адрес → текст, как его показывает окно (configs.parse_ini)."""
    sys.path.insert(0, str(PKG.parent))
    from l2hub import configs  # noqa: PLC0415 — разбор ini тот же, что у окна

    out = {}
    for file in sorted(folder.rglob("*.ini")):
        if file.name in configs.SKIP_FILES:
            continue
        for section in configs.parse_ini(file)["sections"]:
            if CYR.search(section["title"]):
                out[f"{file.name}#{section['title']}"] = section["title"]
            for key in section["keys"]:
                if CYR.search(key["description"]):
                    out[f"{file.name}:{key['key']}"] = key["description"]
    return out


def hint_hash(text: str) -> str:
    return hashlib.sha1(norm(text).encode("utf-8")).hexdigest()[:8]


def load_hints() -> dict[str, list]:
    if not KEYS.is_file():
        return {}
    text = KEYS.read_text(encoding="utf-8")
    return json.loads(text[text.index("{"):text.rindex("}") + 1])


def stale_hints(wanted: dict[str, str], have: dict[str, list]) -> dict[str, str]:
    """Чего нет или что переведено с прежнего текста."""
    return {ref: text for ref, text in wanted.items() if have.get(ref, [None])[0] != hint_hash(text)}


def update_hints(folders: list[str], todo: str | None, merge: str | None) -> None:
    wanted = {}
    for folder in folders:
        for ref, text in key_hints(Path(folder)).items():
            wanted.setdefault(ref, text)  # у хроник тексты бывают разные: главная — первая папка
    have = load_hints()
    if merge:
        for ref, en in json.loads(Path(merge).read_text(encoding="utf-8")).items():
            if ref not in wanted or not en.strip() or CYR.search(en):
                print(f"  ✕ {'нет такого ключа' if ref not in wanted else 'пусто или кириллица'}: {ref}")
                continue
            have[ref] = [hint_hash(wanted[ref]), norm(en)]
        body = ",\n".join(f"{json.dumps(ref, ensure_ascii=False)}: {json.dumps(have[ref], ensure_ascii=False)}" for ref in sorted(have))
        KEYS.write_bytes((KEYS_HEAD + "{\n" + body + "\n};\n").encode("utf-8"))
    left = stale_hints(wanted, have)
    print(f"подсказок {len(wanted)}, без свежего перевода {len(left)}")
    if todo:
        Path(todo).write_text(json.dumps(left, ensure_ascii=False, indent=0), encoding="utf-8")


def collect() -> list[str]:
    keys = []
    for name in JS:
        keys += js_keys((UI / name).read_text(encoding="utf-8"))
    page = Page()
    page.feed((UI / "index.html").read_text(encoding="utf-8"))
    keys += [k for s in page.texts for k in pieces(s, markup=False)]
    keys += [k for src in page.scripts for k in js_keys(src)]
    for f in sorted(PKG.glob("*.py")):
        if f.name not in PY_SKIP or f.name in PY_NARROW:
            keys += [k for s in py_strings(f.read_text(encoding="utf-8"), PY_NARROW.get(f.name)) for k in pieces(s)]
    for f in sorted(PKG.glob("*.json")):
        if f.name not in JSON_SKIP:
            keys += [k for s in json_strings(json.loads(f.read_text(encoding="utf-8"))) for k in pieces(s)]
    # Профили хроник: окно показывает описание системы клиента («Клиент и сеть», проверки) и имена уровней доступа.
    for f in sorted(PROFILES.glob("*.json")):
        prof = json.loads(f.read_text(encoding="utf-8"))
        keys += [k for s in [prof.get("client", {}).get("system") or "", *(prof.get("accessLevels") or {}).values()] for k in pieces(s)]
    if SEEN.exists():
        keys += [k for s in json.loads(SEEN.read_text(encoding="utf-8")) for k in pieces(s, markup=False)]
    seen = {}
    for k in keys:
        if PH.sub("", k).strip(" .,:;—·()«»!?-") and len(k) < 600 and "А-Я" not in k and not k.startswith("^"):  # регулярки — не текст
            seen.setdefault(k, None)
    return list(seen)


# ---------- Проверка ключей (--lint) ----------
# Ключи, которые переводчик окна (ui/i18n.js) не сопоставит надёжно, — по его правилам:
#   вплотную   подстановки встык «{0}{1}»: ленивый разбор отдаёт всё одной, текст остаётся русским или выходит кашей;
#   коротко    шаблон короче 5 постоянных знаков («~{0}/ч», «{0} ур.») не берёт значение с кириллицей («12к»), а значение
#              здесь может быть русским: в подстановке русская строка или помощник/таблица с русскими строками;
#   кусок      подстановка — условный русский кусок фразы с краевым знаком («, глава», « — после перезапуска»): фраза
#              собирается из обрывков, и ключ годится, только пока все обрывки отдельно есть в словаре;
#   диалог     текст confirm()/alert() с переводом строки: ключи у него по строкам (js_keys) — здесь видно, все ли переведены.
# Правило для кода окна: каждый вариант фразы — целым шаблоном (см. raidText в world.js), единицы — в шаблоне или по языку.

# Русская строка в подстановке, которая начинается с пробела или знака («, глава», « — идёт») или кончается пробелом («куплю »).
FRAGMENT = re.compile(r"""(['"`])(?:[\s,;:—–·.]+[^'"`\n]*[А-Яа-яЁё][^'"`\n]*|[^'"`\n]*[А-Яа-яЁё][^'"`\n]*\s)\1""")
REPLACE_ARGS = re.compile(r"""\.replace(?:All)?\((?:[^()'"`]|'[^']*'|"[^"]*"|`[^`]*`)*\)""")  # аргументы .replace() — не текст фразы
SAFE = "i18n-safe"  # метка у определения JS: значение в английском окне без кириллицы (money в world.js) — «коротко» не нужен


def _cyr_names_js(src: str) -> set[str]:
    """Имена функций и таблиц JS, в определении которых есть русская строка: их значение в подстановке может быть русским."""
    names, lines = set(), src.split("\n")
    for i, line in enumerate(lines):
        m = re.match(r"(\s*)(?:const|let|var|function)\s+(\w+)", line)
        if not m:
            continue
        ind, body = len(m.group(1)), [line]
        for nxt in lines[i + 1:]:
            if nxt.strip() and len(nxt) - len(nxt.lstrip()) <= ind and not re.match(r"\s*[})\]]", nxt):
                break
            body.append(nxt)
        if SAFE in (lines[i - 1] if i else "") + line:
            continue
        code = re.sub(r"//[^\n'\"`]*$", "", "\n".join(body), flags=re.MULTILINE)
        if re.search(r"""['"`][^'"`\n]*[А-Яа-яЁё]""", code):
            names.add(m.group(2))
    return names


def _cyr_names_py(src: str) -> set[str]:
    tree = ast.parse(src)
    docs = _docstrings(tree)
    names = set()
    for node in tree.body:
        targets = [node.name] if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)) else \
            [t.id for t in node.targets if isinstance(t, ast.Name)] if isinstance(node, ast.Assign) else []
        if targets and any(isinstance(c, ast.Constant) and isinstance(c.value, str) and CYR.search(c.value) and id(c) not in docs
                           for c in ast.walk(node)):
            names.update(targets)
    return names


def lint_records() -> list[dict]:
    """Все строки кода окна с местом и исходниками подстановок: {file, line, text, exprs, dialog, names}."""
    out = []
    srcs = [(n, (UI / n).read_text(encoding="utf-8")) for n in JS]
    page = Page()
    page.feed((UI / "index.html").read_text(encoding="utf-8"))
    srcs += [("index.html", s) for s in page.scripts]
    js_names = set().union(*(_cyr_names_js(s) for _, s in srcs))
    for name, src in srcs:
        meta: list[dict] = []
        js_strings(src, meta)
        out += [{**m, "file": name, "names": js_names} for m in meta]
    for f in sorted(PKG.glob("*.py")):
        if f.name not in PY_SKIP or f.name in PY_NARROW:
            src = f.read_text(encoding="utf-8")
            names = _cyr_names_py(src)
            out += [{**r, "file": f.name, "names": names} for r in py_records(src, PY_NARROW.get(f.name))]
    return out


def _cyr_expr(e: str, names: set[str]) -> bool:
    return bool(CYR.search(e)) or any(n in names for n in re.findall(r"(?<![\w.$'\"])([A-Za-z_$][\w$]*)\s*[\[(]", e))


def lint(d: dict) -> list[str]:
    """Отчёт --lint: строки «правило  файл:строка  ключ», пустой — всё сопоставимо."""
    rep = []
    for r in lint_records():
        where = f"{r['file']}:{r['line']}"
        if r["dialog"] and "\n" in r["text"]:
            lines = [k for line in r["text"].split("\n") for k in pieces(line)]
            todo = [k for k in lines if not d.get(k)]
            if todo:
                rep.append(f"диалог    {where}  без перевода строки: {todo!r}")
        for p in TAG.split(r["text"]):
            c = clean(html.unescape(p))
            key = renumber(c)
            ex = [r["exprs"][int(i)] for i in re.findall(r"\{(\d+)\}", c) if int(i) < len(r["exprs"])]
            if not CYR.search(c):
                # Ключа у такого куска нет («{0} — {1}{2}»), но русские значения встык переводчик всё равно не разделит.
                if "}{" in key and PH.sub("", key).strip() and any(_cyr_expr(e, r["names"]) for e in ex):
                    rep.append(f"вплотную  {where}  {key!r}  (без ключа)")
                continue
            if "}{" in key:
                rep.append(f"вплотную  {where}  {key!r}")
            elif PH.search(key) and len(PH.sub("", key)) < 5 and any(_cyr_expr(e, r["names"]) for e in ex):
                rep.append(f"коротко   {where}  {key!r}  ← {' | '.join(e for e in ex if _cyr_expr(e, r['names']))}")
            elif frag := [e for e in ex if FRAGMENT.search(REPLACE_ARGS.sub("", e))]:
                rep.append(f"кусок     {where}  {key!r}  ← {' | '.join(frag)}")
    return rep


def load() -> dict:
    if not DICT.exists():
        return {}
    text = DICT.read_text(encoding="utf-8")
    return json.loads(text[text.index("= ") + 2:].rstrip().rstrip(";"))


def save(d: dict) -> None:
    DICT.parent.mkdir(parents=True, exist_ok=True)
    DICT.write_bytes((HEAD + json.dumps(d, ensure_ascii=False, indent=0) + ";\n").encode("utf-8"))


def check(ru: str, en: str) -> str | None:
    if sorted(PH.findall(ru)) != sorted(PH.findall(en)):
        return "подстановки не совпадают"
    if CYR.search(en):
        return "кириллица в переводе"
    return None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--todo")
    ap.add_argument("--merge")
    ap.add_argument("--prune", action="store_true")
    ap.add_argument("--seen")
    ap.add_argument("--lint", action="store_true", help="ключи, которые переводчик окна не сопоставит надёжно (код 1, если есть)")
    ap.add_argument("--keys", nargs="+", metavar="ПАПКА", help="подсказки «Все ключи» по ini этих папок")
    a = ap.parse_args()
    if a.keys:
        update_hints(a.keys, a.todo, a.merge)
        return
    if a.lint:
        rep = lint(load())
        print("\n".join(rep))
        print(f"--lint: замечаний {len(rep)}")
        sys.exit(1 if rep else 0)
    if a.seen:
        old = json.loads(SEEN.read_text(encoding="utf-8")) if SEEN.exists() else []
        add = [norm(x) for x in json.loads(Path(a.seen).read_text(encoding="utf-8")) if norm(x) not in old]
        SEEN.write_bytes((json.dumps(old + add, ensure_ascii=False, indent=0) + "\n").encode("utf-8"))
        print(f"seen.json: +{len(add)}")
    d = load()
    keys = collect()
    if a.merge:
        bad = 0
        for ru, en in json.loads(Path(a.merge).read_text(encoding="utf-8")).items():
            ru, en = clean(ru), clean(en or "")
            why = check(ru, en) if en else "пусто"
            if why:
                bad += 1
                print(f"  ✕ {why}: {ru!r} → {en!r}")
            elif ru in d or ru in keys:
                d[ru] = en
        print(f"слияние: отклонено {bad}")
    new = {k: d.get(k, "") for k in keys}
    if not a.prune:
        new.update({k: v for k, v in d.items() if k not in new})
    save(new)
    todo = [k for k, v in new.items() if not v]
    print(f"ключей {len(new)}, из них в коде {len(keys)}, без перевода {len(todo)}, шаблонов {sum(1 for k in new if PH.search(k))}")
    if a.todo:
        Path(a.todo).write_text(json.dumps(todo, ensure_ascii=False, indent=0), encoding="utf-8")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
