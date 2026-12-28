# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Что из готовой речи ботов осталось без английского.

Заготовки, которые боты говорят, шепчут и кричат без мозгов, и строки летописи мира в коде модуля (phantoms/core) пишутся по-русски,
английский — в таблице PhantomSpeech.java: EN.put("…", "…") — строка целиком, built("…", "…") — склейка с именем у вызывающего под патчем
хроники. Скрипт находит речь по стокам: что передано в PhantomSpeech.line и format и в вызовы из SINKS (partySay, hunterShout, заготовка
hunterEvent, PhantomNews.post и другие). Аргумент разбирается как выражение Java: литералы, тернарники, наборы String[] и переменные этого же
файла. Окна и системные сообщения — tools/phantoms_lang.py.

Ещё два правила против русского мимо перевода: стоки к игроку, которые сами ничего не переводят (sendMessage, пакет чата CreatureSay,
ExShowScreenMessage, sendString), — русское в них должно идти через tr() из PhantomText или PhantomSpeech; заготовка «.fallback» (ответ
без мозгов у Answer, PhantomRecs.Result) уходит только через PhantomSpeech или переводящий сток (правило FALLBACK).

Читаются phantoms/core/java и классы хроник phantoms/<хроника>/java. Хроника из LATER — отдельным списком, в код возврата не идёт.

Новая реплика: строка в таблицу; с именем или числом — PhantomSpeech.format("… %s …", имя) у вызывающего; новый сток — запись в SINKS.

    python -X utf8 tools/phantoms_speech.py   — речь без перевода, склейки и String.format мимо таблицы, русское в стоке к игроку мимо
                                                tr() и PhantomSpeech, другие подстановки или края (код возврата 1); лишние ключи — справочно
"""
import re
import sys
from pathlib import Path

PHANTOMS = Path(__file__).resolve().parents[1] / "phantoms"
ROOT = PHANTOMS / "core" / "java/org/l2jmobius/gameserver/managers/phantom"
TABLE = ROOT / "PhantomSpeech.java"
# Хроники, чьи классы ещё не переведены: показываются отдельно и код возврата не портят. Сейчас таких нет (Эпилог переведён в 1.1.5).
LATER: set[str] = set()
LITERAL = r'"((?:[^"\\\n]|\\.)*)"'
CYRILLIC = re.compile("[А-Яа-яЁё]")
SPEC = re.compile(r"%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z%])")
HOLE = "\x00"
# Сток: имя вызова, сколько у него аргументов (None — сколько угодно), какой по счёту — речь, переводит ли сток готовую строку сам.
# Сам переводит — литералу хватает строки в таблице; не переводит — русское должно быть обёрнуто в PhantomSpeech у вызывающего.
SINKS = (
    ("PhantomSpeech.line", None, 0, True),
    ("PhantomSpeech.format", None, 0, True),
    ("ORDER_FALLBACK.put", 2, 1, True),  # ответ на приказ: PhantomChat.fallback
    ("partySay", 2, 1, True),
    ("whisper", 3, 2, True),
    ("hunterShout", 2, 1, True),
    ("shout", 2, 1, True),  # PhantomRaid → hunterShout
    ("dismiss", 4, 3, True),  # PhantomRaid → shout
    ("hunterSay", 3, 1, True),
    ("event", 5, 4, True),  # заготовки событий: PhantomChatBank.event и hunterEvent
    ("hunterEvent", 6, 4, True),
    ("hunterEvent", 7, 4, True),
    ("clanEvent", 7, 5, True),
    ("engage", 6, 4, True),  # PhantomHunterManager → hunterEvent
    ("say", 4, 3, True),  # PhantomClanWars → clanEvent
    ("say", 5, 4, True),  # PhantomSpotDispute → hunterEvent
    ("aloud", None, 2, True),  # PhantomRealQuests → hunterSay
    ("Answer", 4, 3, True),  # ответ на приглашение и вызов: уходит заготовкой в hunterEvent, clanEvent, hunterSay
    ("hunterAlarm", 2, 1, False),
    ("PhantomNews.post", 4, 1, False),
    ("dissolve", 3, 2, True),  # PhantomHunterClans: причину переводит сам, перед летописью
    # Стоки к игроку, которые ничего не переводят: русское — только через tr() (окна, системные сообщения) или PhantomSpeech.
    ("sendMessage", 1, 0, False),
    ("CreatureSay", 4, 3, False),  # new CreatureSay(кто, канал, имя, текст)
    ("CreatureSay", 5, 4, False),  # new CreatureSay(кто, кому, имя, канал, текст)
    ("ExShowScreenMessage", None, 0, False),
    ("sendString", 1, 0, False),  # SystemMessage.sendString
)
# Тёзки стоков, которые не переводят: (файл, вызов). PhantomChat.say(фантом, кому, канал, текст) шлёт текст как есть.
PLAIN = {("PhantomChat.java", "say")}
# Правило FALLBACK: поле заготовки «.fallback» — по-русски; брать его можно только внутри этих вызовов (переводят сами или пишут в лог).
FALLBACK_OK = {name for name, _arity, _index, translates in SINKS if translates} | {"LOGGER.info", "LOGGER.warning", "LOGGER.fine", "LOGGER.log", "expect"}
# Речь, которую по вызову не найти: файл, образец строки, номер группы с литералом.
EXTRA = (("PhantomRecs.java", r"^\s*[A-Z_]+\(" + LITERAL + ", " + LITERAL + r"\)[,;]\s*$", 2),)
SKIP = {"PhantomSpeech.java", "PhantomText.java"}
# Самопроверки, которым нужна русская речь: (файл, сток). PhantomGestures проверяет по ней распознавание приветствий.
SELF_TESTS = {("PhantomGestures.java", "hunterSay")}


def strip_comments(text: str) -> str:
    """Исходник без комментариев: литералы целы, длина строк не важна."""
    out, i, n = [], 0, len(text)
    while i < n:
        ch = text[i]
        if ch == '"' or ch == "'":
            j = i + 1
            while j < n and text[j] != ch:
                j += 2 if text[j] == "\\" else 1
            out.append(text[i:j + 1])
            i = j + 1
        elif text.startswith("//", i):
            i = text.find("\n", i) if "\n" in text[i:] else n
        elif text.startswith("/*", i):
            i = text.find("*/", i) + 2
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def top_level(expr: str, seps: str) -> tuple[list[int], int]:
    """Где в выражении стоят разделители верхнего уровня (вне скобок и литералов) и где оно кончается: на лишней закрывающей скобке или в конце."""
    found, depth, i, n = [], 0, 0, len(expr)
    while i < n:
        ch = expr[i]
        if ch == '"' or ch == "'":
            i += 1
            while i < n and expr[i] != ch:
                i += 2 if expr[i] == "\\" else 1
        elif ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
            if depth < 0:
                break
        elif depth == 0 and ch in seps and not (ch == "+" and (expr[i + 1:i + 2] in ("+", "=") or expr[i - 1:i] == "+")):
            found.append(i)
        i += 1
    return found, i


def split_top(expr: str, seps: str) -> list[str]:
    """Куски выражения между разделителями верхнего уровня."""
    found, end = top_level(expr, seps)
    return [expr[a + 1:b] for a, b in zip([-1] + found, found + [end])]


def call_args(text: str, start: int) -> list[str]:
    """Аргументы вызова, открывающая скобка которого стоит перед start."""
    return [part.strip() for part in split_top(text[start:], ",")]


def unwrap(expr: str) -> str:
    expr = expr.strip()
    while expr.startswith("(") and top_level(expr[1:], "")[1] == len(expr) - 2:
        expr = expr[1:-1].strip()
    return expr


def ternary(expr: str) -> tuple[str, str, str] | None:
    """Условие, «да» и «нет» тернарника верхнего уровня."""
    found, end = top_level(expr, "?:")
    if not found or expr[found[0]] != "?":
        return None
    depth = 0
    for pos in found[1:]:
        if expr[pos] == "?":
            depth += 1
        elif depth:
            depth -= 1
        else:
            return expr[:found[0]], expr[found[0] + 1:pos], expr[pos + 1:end]
    return None


class Source:
    """Один файл модуля: наборы String[], присваивания и методы — чтобы дойти от переменной до литералов."""

    def __init__(self, path: Path):
        self.name = path.name
        self.text = strip_comments(path.read_text(encoding="utf-8"))
        self.arrays = {m[1]: re.findall(LITERAL, m[2]) for m in re.finditer(r"String\[\]\s+(\w+)\s*=\s*\{(.*?)\};", self.text, re.S)}

    def assigned(self, name: str) -> list[str]:
        """Чему в файле присваивают переменную с таким именем."""
        found = []
        for m in re.finditer(r"(?<![\w.])(?:this\.)?" + re.escape(name) + r"\s*=(?!=)", self.text):
            found.append(split_top(self.text[m.end():], ";")[0])
        return found

    def returned(self, name: str) -> list[str]:
        """Что возвращает метод этого файла, если он возвращает строку."""
        found = []
        for m in re.finditer(r"\bString\s+" + re.escape(name) + r"\([^()]*\)\s*\{", self.text):
            body = split_top(self.text[m.end():], "")[0]
            found += [r[1] for r in re.finditer(r"\breturn\s+([^;]+);", body)]
        return found

    def values(self, expr: str, seen: frozenset = frozenset()) -> list[tuple[str, str]]:
        """Русское в выражении: ("exact", литерал) — строка целиком, ("glued", образец) — склейка с переменными,
        ("format", литерал) — образец String.format мимо PhantomSpeech. Обёрнутое в PhantomSpeech и tr() не в счёт."""
        expr = unwrap(expr)
        choice = ternary(expr)
        if choice:
            # en ? "English" : "Русский" или "ru".equals(player.getLang()) ? "Русский" : "English" — перевод уже на месте.
            if re.search(r"\b(en|english)\b|\"ru\"\.equals", choice[0]):
                return []
            return self.values(choice[1], seen) + self.values(choice[2], seen)
        operands = [part.strip() for part in split_top(expr, "+")]
        if len(operands) > 1:
            samples = [""]
            for operand in operands:
                literal = re.fullmatch(LITERAL, operand)
                inner = [v for k, v in self.values(operand, seen) if k == "exact"] if operand.startswith("(") else []
                options = [literal[1]] if literal else inner or [HOLE]
                samples = [s + o for s in samples for o in options][:32]
            return [("glued", s) for s in samples if CYRILLIC.search(s.replace(HOLE, ""))]
        literal = re.fullmatch(LITERAL, expr)
        if literal:
            return [("exact", literal[1])] if CYRILLIC.search(literal[1]) else []
        if re.match(r"(PhantomSpeech\.\w+|(PhantomText\.)?tr)\(", expr):
            return []
        if expr.startswith("String.format("):
            return [("format", v) for _, v in self.values(call_args(expr, len("String.format("))[0], seen)]
        call = re.fullmatch(r"(\w+)\(.*\)", expr, re.S)
        # Поле чужого объекта (choice.thought, answer.fallback) по файлу не найти: тёзка-переменная — другая строка.
        name = call[1] if call else (re.fullmatch(r"(\w+)(?:\[.*\])?", expr, re.S) or [None, None])[1]
        if not name or name in ("null", "true", "false") or (name, bool(call)) in seen:
            return []
        seen = seen | {(name, bool(call))}
        if call:
            return [v for r in self.returned(name) for v in self.values(r, seen)]
        if name in self.arrays:
            return [("exact", text) for text in self.arrays[name] if CYRILLIC.search(text)]
        return [v for a in self.assigned(name) for v in self.values(a, seen)]


def specs(text: str) -> tuple[dict[int, str], bool]:
    """Подстановки образца: номер аргумента → вид; заданы ли номера явно."""
    found, auto, explicit = {}, 0, False
    for m in SPEC.finditer(text):
        if m[2] == "%":
            continue
        if m[1]:
            explicit, index = True, int(m[1])
        else:
            auto += 1
            index = auto
        found[index] = m[2]
    return found, explicit


def edges(text: str) -> tuple[int, int]:
    return len(text) - len(text.lstrip(" ")), len(text) - len(text.rstrip(" "))


def sources() -> list[tuple[str, Path]]:
    """(откуда, файл): ядро модуля и классы хроник."""
    found = [("core", p) for p in sorted((PHANTOMS / "core" / "java").rglob("*.java"))]
    for java in sorted(PHANTOMS.glob("*/java")):
        if java.parent.name != "core":
            found += [(java.parent.name, p) for p in sorted(java.rglob("*.java"))]
    return found


def masked(text: str) -> str:
    """Текст без содержимого литералов (кавычки на месте, длина та же): скобки внутри строк не путают разбор вызовов."""
    return re.sub(LITERAL, lambda m: '"' + " " * (len(m[0]) - 2) + '"', text)


def enclosing_call(text: str, pos: int) -> str:
    """Имя вызова, в скобках которого стоит pos («PhantomSpeech.line», «talk»); вне вызова — пусто."""
    depth = 0
    for i in range(pos - 1, -1, -1):
        ch = text[i]
        if ch == ")":
            depth += 1
        elif ch == "(":
            if depth == 0:
                m = re.search(r"([\w.]+)\s*$", text[:i])
                return m[1] if m else ""
            depth -= 1
        elif ch in ";{}" and depth == 0:
            return ""
    return ""


def main() -> None:
    table_text = TABLE.read_text(encoding="utf-8")
    table = dict(re.findall(r"EN\.put\(" + LITERAL + ", " + LITERAL + r"\);", table_text))
    built = dict(re.findall(r"\bbuilt\(" + LITERAL + ", " + LITERAL + r"\);", table_text))
    shapes = {ru: re.compile("(.+)".join(re.escape(part) for part in ru.split("%s")), re.S) for ru in built}
    used = set()
    found = {"now": ([], [], []), "later": ([], [], [])}  # без перевода, склейки, мимо таблицы

    def check(origin: str, source: Source, sink: str, translates: bool, kind: str, text: str) -> None:
        missing, glued, unwrapped = found["later" if origin in LATER else "now"]
        name = source.name if origin == "core" else f"{origin}/{source.name}"
        shape = next((ru for ru, regex in shapes.items() if regex.fullmatch(text.replace(HOLE, "Имя"))), None)
        shown = text.replace(HOLE, "…")
        if kind == "format":
            unwrapped.append(f"String.format мимо PhantomSpeech.line ({name}, {sink}): {shown}")
        elif shape and translates:
            used.add(shape)
        elif kind == "glued" and translates:
            glued.append(f"склейка — собрать через PhantomSpeech.format ({name}, {sink}): {shown}")
        elif not translates:
            unwrapped.append(f"сток сам не переводит — обернуть в tr() или PhantomSpeech ({name}, {sink}): {shown}")
        elif text in table:
            used.add(text)
        else:
            missing.append(f"без перевода ({name}, {sink}): {shown}")

    for origin, path in sources():
        if path.name in SKIP or path.name.endswith("Test.java"):
            continue
        source = Source(path)
        for sink, arity, index, translates in SINKS:
            if (path.name, sink) in SELF_TESTS:
                continue
            translates = translates and (path.name, sink) not in PLAIN
            for m in re.finditer(r"(?<!\w)" + re.escape(sink) + r"\(", source.text):
                args = call_args(source.text, m.end())
                if (arity is None or len(args) == arity) and len(args) > index:
                    for kind, text in source.values(args[index]):
                        check(origin, source, sink, translates, kind, text)
        for name, pattern, group in EXTRA:
            if name == path.name:
                for m in re.finditer(pattern, source.text, re.M):
                    if CYRILLIC.search(m[group]):
                        check(origin, source, "набор", True, "exact", m[group])
        # FALLBACK: «x.fallback» не в присваивании — только внутри PhantomSpeech, переводящего стока или лога.
        plain = masked(source.text)
        for m in re.finditer(r"\b\w+\.fallback\b(?!\s*=[^=])", plain):
            call = enclosing_call(plain, m.start()).lstrip(".")
            ok = (call in FALLBACK_OK or call.rsplit(".", 1)[-1] in FALLBACK_OK) and (path.name, call.rsplit(".", 1)[-1]) not in PLAIN
            if not ok:
                found["later" if origin in LATER else "now"][2].append(
                    f"заготовка мимо PhantomSpeech ({path.name if origin == 'core' else origin + '/' + path.name}, {call or 'вне вызова'}): {m[0]}")
    missing, glued, unwrapped = found["now"]

    odd = []
    for ru, en in list(table.items()) + list(built.items()):
        ru_specs, _ = specs(ru)
        en_specs, explicit = specs(en)
        same = all(ru_specs.get(i) == kind for i, kind in en_specs.items()) and (explicit or len(en_specs) == len(ru_specs))
        if not same:
            odd.append(f"другие подстановки: «{ru}» → «{en}»")
        elif edges(ru) != edges(en):
            odd.append(f"другие края: «{ru}» → «{en}»")
        elif CYRILLIC.search(en):
            odd.append(f"русское в переводе: «{ru}» → «{en}»")
    extra = [key for key in list(table) + list(built) if key not in used]
    bad = sorted(set(missing)) + sorted(set(glued)) + sorted(set(unwrapped)) + odd
    print(f"строк речи в коде {len(used)}, в таблице {len(table) + len(built)}, без перевода {len(set(missing))}, склеек {len(set(glued))}, мимо таблицы {len(set(unwrapped))}, "
        f"с другими подстановками или краями {len(odd)}, лишних в таблице {len(extra)}")
    for line in bad:
        print("  " + line)
    for key in extra:
        print(f"  лишний ключ: {key}")
    later = [sorted(set(x)) for x in found["later"]]
    if any(later):
        print(f"Ещё не переведены ({', '.join(sorted(LATER))}, в код возврата не идёт): без перевода {len(later[0])}, склеек {len(later[1])}, мимо таблицы {len(later[2])}")
        for line in later[0] + later[1] + later[2]:
            print("  " + line)
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
