# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сверка русских страниц диалогов с английскими: падает при любом расхождении. Без сервера, дерево только читает.

  python -X utf8 tools/ru_pages_check.py --tree <дерево> [--chronicle <id>] [--lang ru] [--list <файл партии>] [--tm <файл>]
                                         [--glossary <файл>] [--known <файл>] [--names [<файл>]] [--shared] [-v]
  python -X utf8 tools/ru_pages_check.py --selftest

Дерево — папка, в которой лежит dist/game/data или game/data (servers/<id>/<сборка>, servers/<id>/server), либо сама data.
Русская страница data/lang/ru/data/<путь> сверяется с английской data/<путь>. Код возврата 1 — есть ошибка, 0 — чисто.
С --list проверяются только страницы партии, и каждой из них обязана быть русская пара; без него — все страницы data/lang/ru/data.

На странице:
  нет английской пары: сервер такую страницу не покажет (getHtmlPath ищет английскую);
  кодировка, BOM, битые символы; переводы строк те же, что у английской (CRLF, LF, конец файла);
  теги и команды те же и в том же порядке: action, bypass, ширина, картинки. Меняться может только подпись кнопки (value);
  длина после чистки HtmCache не больше 17200: длиннее сервер обрежет (AbstractHtmlPacket.setHtml);
в каждом куске текста (между блочными тегами и переводами строк; font, b, i, u внутри куска не режут):
  те же %подстановки%, сущности (&$123;, &nbsp;) и числа: 10,000 и 10 000 — одно число, небольшое можно словом (1st — первая);
  нет кириллицы там, где в английском есть слова, или есть латиница не из глоссария: кусок не переведён;
  термин глоссария в английском куске требует основу этого термина в русском;
по всем страницам:
  разделённые тексты: один английский кусок переведён по-разному, страница-близнец с тем же английским текстом осталась без перевода;
  --tm: кусок не совпадает с памятью переводов: значит, английская страница изменилась после перевода (или страницу правили руками).

У хроники бывают свои имена и свои отступления, их подключает --chronicle ess_crow:
  docs/RU_GLOSSARY_ESSENCE.md — поверх общего глоссария: строка с тем же английским термином заменяет общую;
  tools/ru_pages/known_ess_crow.txt — страницы и куски, где расхождение намеренное (строка: страница | вид | причина). Вид «свой текст» —
  страница пересказана: с английской сверяются только кнопки, подстановки, кодировка и длина. Строка, которой ничего не соответствует, — ошибка.
--names с --chronicle ct26_highfive, interlude или epilogue отдельно сверяет заголовки NPC. С --tm включает и обычные проверки.
--names <ClientNpcNames.properties> — имя NPC на странице <id>.htm то же, что в клиенте (файл пишет лаунчер при запуске гейм-сервера Essence).

--shared печатает, что общего у переведённых страниц с остальными, куда кнопки ведут на английские страницы и фразы, разрезанные между страницами.
Это не ошибки, а швы перевода: в код возврата не входят.
"""
import argparse
import re
import sys
import tempfile
from collections import Counter, defaultdict
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
PAGE_LIMIT = 17200  # AbstractHtmlPacket.setHtml: длиннее — сервер обрежет
PAGE_ROOTS = ("html", "scripts")

TOKEN = re.compile(r"<[^<>]*>|\r\n|\n|\r|\t")
TAG_NAME = re.compile(r"<\s*/?\s*([a-zA-Z0-9]+)")
BUTTON_VALUE = re.compile(r'(<button\b[^<>]*?\bvalue=")([^"]*)(")', re.I)
PLACEHOLDER = re.compile(r"%[A-Za-z0-9_]+%")
ENTITY = re.compile(r"&[$#@]?[A-Za-z0-9]+;")
NUMBER = re.compile(r"\d+(?:[.,]\d+)*")
GROUPED = re.compile(r"(?<![\d.,])\d{1,3}(?:([,\u00a0 ])\d{3})(?:\1\d{3})*(?![\d]|[.,]\d)")  # 10,000 и 10 000
# Небольшие числа в русском тексте бывают словами: 1st — первая, 2-handed — двуручное.
NUMBER_WORDS = {
    "1": r"перв|один\b|одн(?:а|о|у|ой|ого|ому|им|ом)\b|одноруч|раз\b", "2": r"втор|два\b|две\b|двух|двум|двое|двуруч|дважды", "3": r"трет|три\b|трех|трем|трое|трижды",
    "4": r"четверт|четыре|четырех", "5": r"пять|пяти\b|пят(?:ый|ая|ое|ого|ой)\b", "10": r"десят", "100": r"сто\b|сотн",
}
LATIN = re.compile(r"[A-Za-z][A-Za-z'\-]*")
CYRILLIC = re.compile(r"[А-Яа-яЁё]")
COMMENT = re.compile(r"(?s)<!--.*?-->")  # клиенту не уходит: HtmCache вырезает
EVENING = re.compile(r"\b(\d{1,2})(:\d\d)\s*p\.?m\b", re.I)  # 8:00 p.m. — 20:00
INLINE = {"font", "b", "i", "u"}
# Что клиент точно получит символами, которые мы готовы ставить; остальное — чаще всего битая кодировка.
ALLOWED = set(map(chr, range(32, 127))) | set("\r\n\t") | {chr(c) for c in range(0x410, 0x450)} | set("Ёё«»—–·…№")
# Служебные сокращения и буквы грейдов: латиницей в любом тексте.
ALWAYS_LATIN = {"SP", "XP", "HP", "MP", "CP", "PvP", "PK", "NPC", "A", "B", "C", "D", "S"}
GLOSSARY = REPO / "docs" / "RU_GLOSSARY.md"
# Свои имена и отступления хроники: (глоссарий поверх общего, намеренные расхождения).
CHRONICLES = {"ess_crow": (REPO / "docs" / "RU_GLOSSARY_ESSENCE.md", REPO / "tools" / "ru_pages" / "known_ess_crow.txt")}
SHARED_PAGE = "(разделённый текст)"
OWN_TEXT = "свой текст"
ACTION = re.compile(r'\baction\s*=\s*"([^"]*)"', re.I)


# ---------- Разбор страницы ----------

def data_root(tree: Path) -> Path:
    for sub in ("dist/game/data", "game/data", "."):
        if (tree / sub / "html").is_dir():
            return (tree / sub).resolve()
    raise SystemExit(f"{tree}: не вижу data/html")


def read(path: Path) -> str:
    return path.read_bytes().decode("utf-8", "surrogateescape")


def tags_of(page: str) -> list[str]:
    """Скелет: все теги подряд, у кнопки подпись заменена меткой."""
    return [BUTTON_VALUE.sub(r"\1\3", m[0]) for m in re.finditer(r"<[^<>]*>", page)]


def eols_of(page: str) -> list[str]:
    return re.findall(r"\r\n|\n|\r", page)


def blocks_of(page: str) -> list[str]:
    """Куски текста по порядку: граница — блочный тег, перевод строки, табуляция; font, b, i, u остаются внутри куска. Подпись кнопки — свой кусок."""
    out, cur, pos = [], [], 0
    for m in TOKEN.finditer(page):
        cur.append(page[pos:m.start()])
        pos = m.end()
        name = TAG_NAME.match(m[0])
        if name and name[1].lower() in INLINE:
            cur.append(m[0])
            continue
        out.append("".join(cur))
        cur = []
        if m[0].startswith("<"):
            value = BUTTON_VALUE.search(m[0])
            if value:
                out.append(value[2])
    cur.append(page[pos:])
    out.append("".join(cur))
    return out


def strip_markup(block: str) -> str:
    return ENTITY.sub(" ", PLACEHOLDER.sub(" ", re.sub(r"<[^<>]*>", " ", block)))


def has_words(block: str) -> bool:
    return bool(re.search(r"[A-Za-zА-Яа-яЁё]", strip_markup(block)))


def norm(block: str) -> str:
    return " ".join(block.split())


def numbers_of(text: str) -> Counter:
    return Counter(NUMBER.findall(GROUPED.sub(lambda m: re.sub(r"[,\u00a0 ]", "", m[0]), text)))


def number_diff(en: str, ru: str) -> tuple[list[str], list[str]]:
    """Числа, которых нет в русском куске, и лишние. Число словом — на месте."""
    a, b = numbers_of(EVENING.sub(lambda m: str(int(m[1]) % 12 + 12) + m[2], en)), numbers_of(ru)
    plain = ru.lower().replace("ё", "е")
    lost = [n for n in (a - b).elements() if n not in NUMBER_WORDS or not re.search(r"\b(?:" + NUMBER_WORDS[n] + ")", plain)]
    return sorted(lost), sorted((b - a).elements())


def cleaned(page: str) -> str:
    """То, что HtmCache держит в памяти и отдаёт клиенту."""
    return re.sub(r"[\t\n]", "", COMMENT.sub("", page))


# ---------- Глоссарий ----------

def term_pattern(term: str) -> re.Pattern:
    """Термин с окончаниями -s, -es; записанный строчными ищется без учёта регистра. Сокращение вроде Aren't — не термин Aren."""
    return re.compile(rf"(?<![A-Za-z]){re.escape(term)}(?:s|es)?(?![A-Za-z])(?!['’](?:t|ll|re|ve|d|m)\b)", re.I if term.islower() else 0)


# Общая память High Five, Interlude и Epilogue. Название по номеру относится только к первой реплике.
DIALOGUES = ("ct26_highfive", "interlude", "epilogue")
TERMS = REPO / "tools" / "ru_pages"


class PageTerms:
    """Только известные сочетания номера и заголовка или страницы и английского текста."""

    def __init__(self, chronicle: str, directory: Path = TERMS):
        self.speakers: dict[tuple[str, str], str] = {}
        self.pages: dict[tuple[str, str], str] = {}
        for line in read(directory / "speakers.tsv").splitlines():
            if not line or line.startswith("#"):
                continue
            numbers, en, ru = line.split("\t")
            for number in numbers.split(","):
                key = (number, en)
                if not number.isdecimal() or key in self.speakers:
                    raise ValueError(f"Неверный или повторный заголовок NPC {key}")
                self.speakers[key] = ru
        for line in read(directory / "page_terms.tsv").splitlines():
            if not line or line.startswith("#"):
                continue
            cid, rel, en, ru = line.split("\t")
            if cid not in DIALOGUES:
                raise ValueError(f"Неизвестная хроника {cid}")
            if cid == chronicle:
                if (rel, en) in self.pages:
                    raise ValueError(f"Повторный перевод для {rel} и {en!r}")
                self.pages[rel, en] = ru

    def speaker(self, rel: str, key: str) -> str | None:
        npc = re.match(r"(\d{4,7})(?=\b|_)", rel.rsplit("/", 1)[-1])
        if npc:
            return self.speakers.get((npc[1], key))
        # У части квестовых страниц вместо номера имя сценария, например FortressWarden.
        return self.pages.get((rel, key)) if key.endswith(":") else None

    def lookup(self, rel: str, key: str, first: bool) -> str | None:
        if first:
            header = self.speaker(rel, key)
            if header is not None:
                return header
        return self.pages.get((rel, key))


def page_terms(chronicle: str | None, tm: Path | None) -> PageTerms | None:
    if chronicle is None and tm and tm.name == "tm_ct26_highfive.tsv":
        chronicle = "ct26_highfive"
    return PageTerms(chronicle) if chronicle in DIALOGUES else None


class Glossary:
    """Таблицы docs/RU_GLOSSARY.md: | English | Русский | Основа | ... |. Русский «=» — термин остаётся латиницей, с основой «-» — латиница только разрешена. Основа — через запятую, без неё термин не проверяется."""

    def __init__(self, path: Path | None, own: Path | None = None):
        self.terms: list[tuple[str, re.Pattern, list[str] | None]] = []
        self.latin = set(ALWAYS_LATIN)
        self._load(path)
        if own is not None:
            common, self.terms = self.terms, []
            replaced = self._load(own)
            self.terms += [t for t in common if t[0] not in replaced]
        self.terms.sort(key=lambda t: -len(t[0]))  # длинный термин закрывает вложенный: Talking Island Village раньше Talking Island

    def _load(self, path: Path | None) -> set[str]:
        """Дописать термины файла; вернуть все его английские термины, и без основы тоже."""
        seen = set()
        if path is None or not path.is_file():
            return seen
        for line in path.read_text(encoding="utf-8").splitlines():
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if not line.lstrip().startswith("|") or len(cells) < 3 or cells[0] in ("English", "") or set(cells[0]) <= {"-", " ", ":"}:
                continue
            en, ru, stem = cells[0].strip("`"), cells[1], cells[2]
            seen.add(en)
            if ru == "=":
                self.latin.update(LATIN.findall(en))
            stems = [s.strip().lower().replace("ё", "е") for s in stem.split(",") if s.strip()]
            if ru == "=" and stem.strip() == "-":
                self.terms.append((en, term_pattern(en), None))  # латиница разрешена, перевод не запрещён; вложенный термин закрывает
                continue
            if ru == "=":
                stems = [en.lower()]
            if stems:
                self.terms.append((en, term_pattern(en), stems))
        return seen

    def missing(self, en: str, ru: str) -> list[str]:
        text = strip_markup(en)
        plain = strip_markup(ru)
        target = plain.lower().replace("ё", "е")
        out = []
        for term, pattern, stems in self.terms:
            if pattern.search(text):
                text = pattern.sub(" ", text)
                # термин, перенесённый латиницей как в английском (имя монстра в списке), не ошибка глоссария
                if stems is not None and not any(s in target for s in stems) and not pattern.search(plain):
                    out.append(f"{term} -> {'/'.join(stems)}")
        return out


# ---------- Сверка ----------

class Report:
    def __init__(self):
        self.errors: list[tuple[str, str]] = []
        self.kinds = Counter()

    def add(self, page: str, kind: str, what: str) -> None:
        self.errors.append((page, f"{kind}: {what}"))
        self.kinds[kind] += 1


class Known:
    """Намеренные отступления хроники: страница | вид | причина. Страница «*» — любая. У разделённого текста на месте вида — английский кусок."""

    def __init__(self, path: Path | None = None):
        self.lines: dict[tuple[str, str], str] = {}
        self.used: set[tuple[str, str]] = set()
        for line in path.read_text(encoding="utf-8").splitlines() if path is not None else ():
            if not line.strip() or line.startswith("#"):
                continue
            cells = [c.strip() for c in line.split(" | ")]
            if len(cells) != 3 or not all(cells):
                raise SystemExit(f"{path}: нужно «страница | вид | причина»: {line}")
            self.lines[cells[0], cells[1]] = cells[2]

    def has(self, page: str, kind: str) -> bool:
        key = next((k for k in ((page, kind), ("*", kind)) if k in self.lines), None)
        self.used.update({key} - {None})
        return key is not None

    def filter(self, rep: Report, scope: set[str] | None) -> int:
        """Убрать из отчёта намеренное, строки без пары — ошибка. scope — страницы партии: про остальные судить нечего."""
        kept = []
        for page, what in rep.errors:
            kind, _, text = what.partition(": ")
            if self.has(page, kind) or (page == SHARED_PAGE and any(self.has(p, en) for p, en in self.lines if p == page and text.startswith(repr(en[:70])))):
                continue
            kept.append((page, what))
        dropped = len(rep.errors) - len(kept)
        rep.errors = kept
        for page, kind in sorted(self.lines.keys() - self.used):
            if scope is None or page in scope:
                rep.errors.append((page, f"лишняя строка: в списке отступлений «{kind}», а расхождения нет"))
        rep.kinds = Counter(what.partition(": ")[0] for _page, what in rep.errors)
        return dropped


def check_own_text(rel: str, en: str, ru: str, rep: Report) -> None:
    """Пересказанная страница: игрок не должен потерять кнопку или значение."""
    for kind, pattern in (("теги", ACTION), ("подстановки", PLACEHOLDER)):
        x, y = pattern.findall(en), pattern.findall(ru)
        if Counter(x) != Counter(y):
            rep.add(rel, kind, multiset_diff(x, y))
    if not CYRILLIC.search(strip_markup(ru)):
        rep.add(rel, "без перевода", "в пересказе нет русского текста")


def multiset_diff(a: list[str], b: list[str]) -> str:
    x, y = Counter(a), Counter(b)
    return f"нет {sorted((x - y).elements())}, лишнее {sorted((y - x).elements())}"


def check_page(rel: str, en_raw: bytes, ru_raw: bytes, glossary: Glossary, rep: Report, pairs: dict,
               own_text: bool = False, terms: PageTerms | None = None,
               tm: dict[str, str] | None = None) -> None:
    if ru_raw.startswith(b"\xef\xbb\xbf"):
        rep.add(rel, "кодировка", "BOM в начале файла: HtmCache отдаст его клиенту")
    try:
        ru = ru_raw.decode("utf-8")
    except UnicodeDecodeError as e:
        rep.add(rel, "кодировка", f"не UTF-8: {e}")
        return
    en = en_raw.decode("utf-8", "surrogateescape")
    bad = sorted({c for c in ru if c not in ALLOWED and c not in en})
    if bad:
        rep.add(rel, "символы", f"вне набора: {bad[:10]}")
    if len(cleaned(ru)) > PAGE_LIMIT:
        rep.add(rel, "длина", f"{len(cleaned(ru))} знаков, сервер обрежет на {PAGE_LIMIT}")
    if own_text:
        check_own_text(rel, en, ru, rep)
        return
    if eols_of(en) != eols_of(ru):
        c_en, c_ru = Counter(eols_of(en)), Counter(eols_of(ru))
        rep.add(rel, "переводы строк", f"английская {dict(c_en)}, русская {dict(c_ru)}")
    if bool(re.search(r"[\r\n]$", en)) != bool(re.search(r"[\r\n]$", ru)):
        rep.add(rel, "переводы строк", "разный конец файла")
    en, ru = COMMENT.sub("", en), COMMENT.sub("", ru)
    t_en, t_ru = tags_of(en), tags_of(ru)
    if t_en != t_ru:
        i = next((i for i, (a, b) in enumerate(zip(t_en, t_ru)) if a != b), min(len(t_en), len(t_ru)))
        rep.add(rel, "теги", f"тег {i + 1} из {len(t_en)}/{len(t_ru)}: {t_en[i] if i < len(t_en) else '(конец)'} <> {t_ru[i] if i < len(t_ru) else '(конец)'}")
        return  # куски уже не выровнять
    b_en, b_ru = blocks_of(en), blocks_of(ru)
    if len(b_en) != len(b_ru):
        rep.add(rel, "куски", f"{len(b_en)} и {len(b_ru)}: не совпала разбивка переводами строк")
        return
    first = True
    for a, b in zip(b_en, b_ru):
        na, nb = norm(a), norm(b)
        expected = terms.lookup(rel, na, first) if terms else None
        first = first and not has_words(a)
        if not na and not nb:
            continue
        if bool(na) != bool(nb):
            rep.add(rel, "куски", f"пустой с одной стороны: {na[:60]!r} | {nb[:60]!r}")
            continue
        for kind, pattern in (("подстановки", PLACEHOLDER), ("сущности", ENTITY)):
            x, y = pattern.findall(a), pattern.findall(b)
            if Counter(x) != Counter(y):
                rep.add(rel, kind, f"{multiset_diff(x, y)} в {nb[:60]!r}")
        lost, extra = number_diff(strip_markup(a), strip_markup(b))
        if lost or extra:
            rep.add(rel, "числа", f"нет {lost}, лишнее {extra} в {nb[:60]!r}")
        words_en = LATIN.findall(strip_markup(a))
        words_ru = LATIN.findall(strip_markup(b))
        if words_en and not CYRILLIC.search(strip_markup(b)) and not all(w in glossary.latin for w in words_ru):
            rep.add(rel, "без перевода", repr(nb[:80]))
        else:
            alien = [w for w in words_ru if w not in glossary.latin]
            if alien:
                rep.add(rel, "латиница", f"{sorted(set(alien))[:6]} в {nb[:60]!r}")
        # Другой Феликс или одноимённый предмет в другой хронике. Разрешён ровно записанный текст.
        if expected is not None and (tm is None or expected != tm.get(na)):
            if expected == nb:
                continue
            rep.add(rel, "перевод по контексту", f"{nb[:70]!r}, ожидается {expected[:70]!r}")
        for miss in glossary.missing(a, b):
            rep.add(rel, "глоссарий", f"{miss} в {nb[:70]!r}")
        if has_words(a):
            pairs[na].add(nb)


def scan_english(data: Path) -> dict[str, Path]:
    """Все английские страницы."""
    out = {}
    for sub in PAGE_ROOTS:
        for f in (data / sub).rglob("*"):
            if f.is_file() and f.suffix.lower() in (".htm", ".html"):
                out[f.relative_to(data).as_posix()] = f
    return out


def page_key(page: str) -> str:
    return norm(cleaned(page).replace("\r", " "))


def russian_pages(data: Path, lang: str, listed: list[str] | None, rep: Report) -> dict[str, Path]:
    ru_root = data / "lang" / lang / "data"
    russian = {}
    if ru_root.is_dir():
        for f in ru_root.rglob("*"):
            if f.is_file() and f.suffix.lower() in (".htm", ".html"):
                russian[f.relative_to(ru_root).as_posix()] = f
    if listed is not None:
        for rel in listed:
            if rel not in russian:
                rep.add(rel, "нет страницы", "в партии есть, в lang нет")
        russian = {r: russian[r] for r in listed if r in russian}
    return russian


def check_tree(data: Path, lang: str, listed: list[str] | None, glossary: Glossary, tm: dict[str, str] | None, rep: Report,
               known: Known | None = None, terms: PageTerms | None = None) -> tuple[dict, dict, dict]:
    """Вернёт (английские страницы, русские страницы, куски): для отчёта о швах."""
    russian = russian_pages(data, lang, listed, rep)
    english = scan_english(data)
    pairs: dict[str, set[str]] = defaultdict(set)
    for rel, f in sorted(russian.items()):
        en = data / rel
        if not en.is_file():
            rep.add(rel, "нет пары", "английской страницы нет: сервер такую страницу не покажет")
            continue
        check_page(rel, en.read_bytes(), f.read_bytes(), glossary, rep, pairs, known is not None and known.has(rel, OWN_TEXT), terms, tm)
    # Разделённые тексты: один английский кусок переведён по-разному
    for en_text, ru_set in sorted(pairs.items()):
        if len(ru_set) > 1:
            rep.add(SHARED_PAGE, "разный перевод", f"{en_text[:70]!r} -> " + " | ".join(repr(s[:60]) for s in sorted(ru_set)))
    # Страница-близнец: тот же английский текст на другой странице, а там перевода нет
    twins = defaultdict(list)
    for rel, f in english.items():
        twins[page_key(read(f))].append(rel)
    done = set(russian)
    for rel in sorted(done):
        if rel in english:
            for other in twins[page_key(read(english[rel]))]:
                if other not in done and (listed is None or other not in listed):
                    rep.add(other, "близнец без перевода", f"тот же английский текст, что у {rel}")
    if tm is not None:
        for rel, f in sorted(russian.items()):
            en = data / rel
            if not en.is_file():
                continue
            first = True
            for a, b in zip(blocks_of(read(en)), blocks_of(read(f))):
                na, nb = norm(a), norm(b)
                local = terms.lookup(rel, na, first) if terms else None
                first = first and not has_words(a)
                if has_words(a) and strip_markup(a).strip() and re.search(r"[A-Za-z]", strip_markup(a)):
                    if local == nb:
                        continue
                    if na not in tm:
                        rep.add(rel, "нет в памяти", f"{na[:70]!r}: английская страница изменилась после перевода?")
                    elif tm[na] != nb:
                        rep.add(rel, "разошлось с памятью", f"{nb[:70]!r}, в памяти {tm[na][:70]!r}")
    return english, russian, pairs


# ---------- Имена NPC: как над головой в клиенте ----------

def check_speakers(english: dict[str, Path], russian: dict[str, Path], terms: PageTerms, rep: Report) -> int:
    """Номер страницы сам по себе не гарантирует, что говорит этот NPC. Сверяем и оригинал."""
    def opening(path: Path) -> str:
        return next((norm(s) for s in blocks_of(read(path)) if has_words(s)), "")

    checked = 0
    for rel, path in sorted(russian.items()):
        if rel not in english:
            continue
        expected = terms.speaker(rel, opening(english[rel]))
        if expected is None:
            continue
        checked += 1
        actual = opening(path)
        if actual != expected:
            rep.add(rel, "имя NPC", f"заголовок {actual[:80]!r}, нужен {expected!r}")
    return checked


def load_names(path: Path) -> dict[str, str]:
    """ClientNpcNames.properties: npc.<id>=<имя>."""
    return dict(re.findall(r"(?m)^npc\.(\d+)=(.+?)\r?$", path.read_text(encoding="utf-8")))


def check_names(data: Path, english: dict[str, Path], russian: dict[str, Path], names: dict[str, str], rep: Report) -> int:
    """Строка «Титул Имя:» в начале окна обязана содержать имя этого NPC из клиента. Окна, где имени нет и в английской строке, пропускаются."""
    server = {}
    for f in (data / "stats" / "npcs").rglob("*.xml"):
        server.update(re.findall(r'<npc id="(\d+)"[^>]*? name="([^"]+)"', read(f)))

    def header_of(path: Path) -> str:
        return next((norm(strip_markup(b)) for b in blocks_of(read(path)) if has_words(b)), "")

    checked = 0
    for rel, f in sorted(russian.items()):
        npc = re.match(r"(\d+)", rel.rsplit("/", 1)[1])
        if not npc or npc[1] not in names or rel not in english:
            continue
        header, original = header_of(f), header_of(english[rel])
        if not header.endswith(":") or not original.endswith(":") or server.get(npc[1], "").lower() not in original.lower():
            continue
        checked += 1
        if names[npc[1]].lower().replace("ё", "е") not in header.lower().replace("ё", "е"):
            rep.add(rel, "имя NPC", f"на странице {header!r}, в клиенте {names[npc[1]]!r}")
    return checked


# ---------- Швы: что общего с непереведённым ----------

LINK = re.compile(r'npc_%objectId%_Link ([^"\s]+)')
CHAT = re.compile(r'npc_%objectId%_Chat (\d+)')
QUEST_PAGE = re.compile(r'(?:Quest|Script) (Q\d+_[A-Za-z0-9_]+) ([^"\s]+\.html?)')
SCRIPT = re.compile(r'bypass(?: -h)? (?:npc_%objectId%_)?Script ([A-Za-z0-9_]+)\b(?! [^"\s]+\.html?)')
FULL_STOP = re.compile(r"""[.!?:;)\]"'*>]\s*$""")  # конец фразы; многоточие проверяется отдельно: на нём фразы чаще всего и обрываются


def seams(data: Path, english: dict, russian: dict, pairs: dict) -> None:
    shared = Counter()
    untranslated_pages = [f for r, f in english.items() if r not in russian]
    for f in untranslated_pages:
        for block in set(norm(b) for b in blocks_of(read(f))):
            if block in pairs:
                shared[block] += 1
    print(f"\nШвы. Кусков партии, которые есть и на непереведённых страницах: {len(shared)} из {len(pairs)}. Самые частые:")
    for block, n in shared.most_common(15):
        print(f"  {n:6d}  {block[:90]}")
    outgoing = defaultdict(set)
    for rel, f in russian.items():
        page = read(f)
        folder = rel.rsplit("/", 1)[0]
        base = re.match(r"(\d+)", rel.rsplit("/", 1)[1])
        for m in LINK.finditer(page):
            outgoing[f"html/{m[1]}"].add(rel)
        if base:
            for m in CHAT.finditer(page):
                outgoing[f"{folder}/{base[1]}-{m[1]}.htm" if m[1] != "0" else f"{folder}/{base[1]}.htm"].add(rel)
        for m in QUEST_PAGE.finditer(page):
            outgoing[f"scripts/quests/{m[1]}/{m[2]}"].add(rel)
    left = sorted(t for t in outgoing if t in english and t not in russian)
    print(f"\nКнопки переведённых страниц ведут на английские: {len(left)}")
    for t in left:
        print(f"  {t}  <- {sorted(outgoing[t])[0]}" + (f" и ещё {len(outgoing[t]) - 1}" if len(outgoing[t]) > 1 else ""))
    scripts = defaultdict(set)
    for rel, f in russian.items():
        for m in SCRIPT.finditer(read(f)):
            scripts[m[1]].add(rel)
    print(f"\nКнопки запускают скрипты, их страницы и тексты этот обход не видит: {len(scripts)}")
    for name in sorted(scripts):
        print(f"  {name}  <- {sorted(scripts[name])[0]}" + (f" и ещё {len(scripts[name]) - 1}" if len(scripts[name]) > 1 else ""))
    # Фраза, разрезанная между страницами: страница с одной кнопкой обрывается, следующая начинается со строчной или с многоточия
    cut = []
    for rel, f in english.items():
        page = read(f)
        folder = rel.rsplit("/", 1)[0]
        base = re.match(r"(\d+)", rel.rsplit("/", 1)[1])
        targets = [f"scripts/quests/{m[0]}/{m[1]}" for m in QUEST_PAGE.findall(page)]
        targets += [f"html/{m}" for m in LINK.findall(page)]
        if base:
            targets += [f"{folder}/{base[1]}-{m}.htm" for m in CHAT.findall(page) if m != "0"]
        if len(targets) != 1 or targets[0] not in english:
            continue
        text = [strip_markup(b).strip() for b in blocks_of(page.split("<a ", 1)[0]) if has_words(b)]
        follow = [strip_markup(b).strip() for b in blocks_of(read(english[targets[0]])) if has_words(b)]
        follow = [b for b in follow if not re.fullmatch(r"[^.!?]*:", b)]  # без строки с именем NPC
        if text and follow and (not FULL_STOP.search(text[-1]) or text[-1].endswith("...")) and re.match(r"[a-z]|\.\.\.", follow[0]):
            cut.append((rel, targets[0]))
    print(f"\nФразы, разрезанные между страницами, по всей игре: {len(cut)}")
    for a, b in cut[:20]:
        print(f"  {a} -> {b}")
    print("Разметка клиента в английских страницах, текста которой нет на сервере: <fstring> "
          + str(sum(1 for f in english.values() if "<fstring" in read(f).lower())) + " страниц")


# ---------- Самопроверка самого скрипта ----------

EN_PAGE = (
    '<html><body>Darin:<br>\r\n'
    'Give this to <font color="LEVEL">Roxxy</font> in Talking Island Village, %name%. It costs 30 Adena &$57;.<br>\r\n'
    '<a action="bypass -h Quest Q00001_LettersOfLove 30048-02.html">I will do it.</a><br>\r\n'
    '<button action="bypass -h npc_%objectId%_Chat 1" value="Back" width=70 height=21>\r\n'
    '</body></html>\r\n'
)
RU_PAGE = (
    '<html><body>Дарин:<br>\r\n'
    'Отнесите это <font color="LEVEL">Рокси</font> в деревню Говорящего Острова, %name%. Цена 30 аден &$57;.<br>\r\n'
    '<a action="bypass -h Quest Q00001_LettersOfLove 30048-02.html">Я сделаю это.</a><br>\r\n'
    '<button action="bypass -h npc_%objectId%_Chat 1" value="Назад" width=70 height=21>\r\n'
    '</body></html>\r\n'
)
MUTATIONS = {
    "теги: убран br": lambda s: s.replace("Дарин:<br>", "Дарин:"),
    "теги: новый font": lambda s: s.replace("Цена", '<font color="LEVEL">Цена</font>'),
    "теги: изменён bypass": lambda s: s.replace("30048-02.html", "30048-03.html"),
    "теги: изменена ширина кнопки": lambda s: s.replace("width=70", "width=90"),
    "подстановки: потеряна": lambda s: s.replace(", %name%", ""),
    "подстановки: опечатка": lambda s: s.replace("%name%", "%имя%"),
    "сущности: потеряна": lambda s: s.replace(" &$57;", ""),
    "числа: изменено": lambda s: s.replace("30 аден", "31 аден"),
    "переводы строк: LF вместо CRLF": lambda s: s.replace("\r\n", "\n"),
    "переводы строк: конец файла": lambda s: s[:-2],
    "кодировка: BOM": lambda s: "﻿" + s,
    "символы: битая кодировка": lambda s: s.replace("Дарин", "Ð”Ð°Ñ€Ð¸Ð½"),
    "без перевода: кусок остался английским": lambda s: s.replace("Я сделаю это.", "I will do it."),
    "латиница: кусок переведён наполовину": lambda s: s.replace("Я сделаю это.", "Я do это."),
    "без перевода: подпись кнопки": lambda s: s.replace('value="Назад"', 'value="Back"'),
    "глоссарий: другой перевод термина": lambda s: s.replace("Говорящего Острова", "Острова Разговоров"),
    "глоссарий: имя выпало": lambda s: s.replace("Рокси", "ей"),
    "длина: страница длиннее лимита": lambda s: s.replace("Я сделаю это.", "Я сделаю это." + "я" * PAGE_LIMIT),
}


def selftest() -> int:
    bad = 0

    def run(tree: Path, listed=None, tm=None) -> Report:
        gl = Glossary(None)
        for en, stem in (("Talking Island Village", "говорящ"), ("Roxxy", "рокси"), ("Adena", "аден")):
            gl.terms.append((en, term_pattern(en), [stem]))
        rep = Report()
        check_tree(tree, "ru", listed, gl, tm, rep)
        return rep

    def tree(pages: dict[str, str]) -> Path:
        root = Path(tempfile.mkdtemp(prefix="ru_pages_check_"))
        (root / "html").mkdir()
        (root / "scripts").mkdir()
        for rel, text in pages.items():
            p = root / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(text.encode("utf-8"))
        return root

    def expect(name: str, rep: Report, must_fail: bool, kind: str | None = None) -> None:
        nonlocal bad
        good = bool(rep.errors) == must_fail and (kind is None or kind in rep.kinds)
        print(("ok    " if good else "WRONG ") + name + ("" if good else f": {rep.errors[:3]}"))
        bad += 0 if good else 1

    en_rel, ru_rel = "html/default/30048.htm", "lang/ru/data/html/default/30048.htm"
    expect("чистая пара проходит", run(tree({en_rel: EN_PAGE, ru_rel: RU_PAGE})), False)
    for name, mutate in MUTATIONS.items():
        changed = mutate(RU_PAGE)
        assert changed != RU_PAGE, name
        expect(name, run(tree({en_rel: EN_PAGE, ru_rel: changed})), True, name.split(":")[0])
    expect("нет пары: русская страница без английской", run(tree({"html/default/1.htm": EN_PAGE, ru_rel: RU_PAGE})), True, "нет пары")
    expect("нет страницы: партия требует перевод", run(tree({en_rel: EN_PAGE}), listed=[en_rel]), True, "нет страницы")
    other = "html/guard/30049.htm"
    other_en = EN_PAGE.replace("Darin", "Bonnie")
    other_ru = RU_PAGE.replace("Дарин", "Бонни")
    expect("разделённый кусок переведён одинаково", run(tree({en_rel: EN_PAGE, ru_rel: RU_PAGE, other: other_en, "lang/ru/data/" + other: other_ru})), False)
    expect("разный перевод: разделённый кусок", run(tree({en_rel: EN_PAGE, ru_rel: RU_PAGE, other: other_en, "lang/ru/data/" + other: other_ru.replace("Я сделаю это.", "Сделаю.")})), True, "разный перевод")
    expect("близнец без перевода: страница с тем же текстом", run(tree({en_rel: EN_PAGE, ru_rel: RU_PAGE, other: EN_PAGE})), True, "близнец без перевода")
    aren = term_pattern("Aren")
    good = not aren.search("Aren't you afraid?") and bool(aren.search("Go to Aren's house.")) and bool(aren.search("Aren"))
    print(("ok    " if good else "WRONG ") + "глоссарий: Aren't - не термин Aren, Aren's - термин")
    bad += 0 if good else 1
    g = Glossary(None)
    g.terms = [("Teleport Device", term_pattern("Teleport Device"), None), ("Teleport", term_pattern("Teleport"), ["телепорт"]), ("orc", term_pattern("orc"), ["орк"])]
    g.terms.sort(key=lambda t: -len(t[0]))
    good = (not g.missing("Teleport Device:", "Teleport Device:") and not g.missing("Hunt Balor Orc Fighters.", "Охотьтесь на Balor Orc Fighters.")
            and g.missing("Use the Teleport.", "Используйте устройство.") == ["Teleport -> телепорт"] and g.missing("An orc came.", "Пришел гоблин.") == ["orc -> орк"])
    print(("ok    " if good else "WRONG ") + "глоссарий: латиница как в английском и строка «= -» не ошибка, пропуск перевода - ошибка")
    bad += 0 if good else 1
    expect("близнец с переводом проходит", run(tree({en_rel: EN_PAGE, ru_rel: RU_PAGE, other: EN_PAGE, "lang/ru/data/" + other: RU_PAGE})), False)
    expect("нет в памяти: английская страница изменилась", run(tree({en_rel: EN_PAGE, ru_rel: RU_PAGE}), tm={}), True, "нет в памяти")
    # Числа: разряды запятой и пробелом, небольшое число словом, вечернее время
    cases = {("10,000,000 Adena", "10 000 000 аден"): True, ("5000", "5 000"): True, ("1st class", "первая профессия"): True, ("2-handed", "двуручный"): True,
             ("from 8:00 p.m. till 11:40 p.m.", "с 20:00 до 23:40"): True, ("30 Adena", "31 адена"): False, ("10,000", "1 000"): False, ("2 guards", "стражи"): False,
             ("Lv. 85", "высокий уровень"): False, ("Go", "Ждите 5 минут"): False}
    good = all((number_diff(a, b) == ([], [])) == ok for (a, b), ok in cases.items())
    print(("ok    " if good else "WRONG ") + "числа: 10,000 = 10 000, 1st = первая, 8 p.m. = 20:00; другое число - ошибка")
    bad += 0 if good else 1
    comment = "<!-- Old menu <br> --></body>"
    expect("закомментированное меню не сверяется", run(tree({en_rel: EN_PAGE.replace("</body>", comment), ru_rel: RU_PAGE.replace("</body>", comment)})), False)

    # Глоссарий и отступления хроники
    folder = Path(tempfile.mkdtemp(prefix="ru_pages_check_"))
    (folder / "common.md").write_text("| Roxxy | Рокси | рокси | |\n| Darin | Дарин | дарин | |\n", encoding="utf-8")
    (folder / "own.md").write_text("| Roxxy | Роксана | роксан | |\n", encoding="utf-8")
    g = Glossary(folder / "common.md", folder / "own.md")
    good = not g.missing("Roxxy", "Роксана") and g.missing("Roxxy", "Рокси") == ["Roxxy -> роксан"] and bool(g.missing("Darin", "Бонни"))
    print(("ok    " if good else "WRONG ") + "глоссарий хроники заменяет строку общего, остальные остаются")
    bad += 0 if good else 1

    def with_known(lines: str, pages: dict[str, str]) -> Report:
        (folder / "known.txt").write_text(lines, encoding="utf-8")
        rep, known = Report(), Known(folder / "known.txt")
        check_tree(tree(pages), "ru", None, Glossary(None), None, rep, known)
        known.filter(rep, None)
        return rep

    retold = RU_PAGE.replace("Отнесите это <font color=\"LEVEL\">Рокси</font> в деревню Говорящего Острова, %name%. Цена 30 аден &$57;.<br>\r\n", "Дело к Рокси, %name%.<br>")
    own_line = f"{en_rel} | {OWN_TEXT} | пересказ\n"
    expect("пересказ без строки в списке - ошибка", with_known("", {en_rel: EN_PAGE, ru_rel: retold}), True, "переводы строк")
    expect("пересказ по списку проходит", with_known(own_line, {en_rel: EN_PAGE, ru_rel: retold}), False)
    expect("теги: в пересказе потеряна кнопка", with_known(own_line, {en_rel: EN_PAGE, ru_rel: retold.replace("30048-02.html", "30048-03.html")}), True, "теги")
    expect("подстановки: в пересказе потеряно имя", with_known(own_line, {en_rel: EN_PAGE, ru_rel: retold.replace("%name%", "друг")}), True, "подстановки")
    expect("намеренное расхождение по списку проходит", with_known(f"{en_rel} | числа | цена другая\n", {en_rel: EN_PAGE, ru_rel: RU_PAGE.replace("30 аден", "31 аден")}), False)
    expect("лишняя строка списка: расхождения нет", with_known(f"{en_rel} | числа | цена другая\n", {en_rel: EN_PAGE, ru_rel: RU_PAGE}), True, "лишняя строка")
    root = tree({en_rel: EN_PAGE, ru_rel: RU_PAGE, "stats/npcs/1.xml": '<npc id="30048" level="70" type="Folk" name="Darin">'})
    pages = {en_rel: root / en_rel}, {en_rel: root / ru_rel}
    for name, must_fail in (("Дарин", False), ("Дэрин", True)):
        rep = Report()
        check_names(root, *pages, {"30048": name}, rep)
        expect(f"имя NPC: в клиенте {name}", rep, must_fail)
    print(f"Самопроверка: {'ошибок ' + str(bad) if bad else 'все случаи сработали'}")
    return 1 if bad else 0


def load_tm(path: Path) -> dict[str, str]:
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip() and "\t" in line:
            en, ru = line.split("\t", 1)
            out[norm(en)] = norm(ru)
    return out


def load_list(path: Path) -> list[str]:
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if line:
            out.append(line)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--tree", type=Path)
    ap.add_argument("--lang", default="ru")
    ap.add_argument("--list", type=Path, help="файл партии: страницы относительно data/")
    ap.add_argument("--tm", type=Path, help="память переводов: сверить, что страницы совпадают с ней")
    ap.add_argument("--chronicle", choices=sorted((*CHRONICLES, *DIALOGUES)), help="свои имена и намеренные отступления хроники")
    ap.add_argument("--glossary", type=Path)
    ap.add_argument("--known", type=Path, help="список намеренных отступлений (по умолчанию — от --chronicle)")
    ap.add_argument("--names", type=Path, nargs="?", const=True, help="отдельно сверить заголовки NPC (с --tm также все проверки), для Essence указать ClientNpcNames.properties")
    ap.add_argument("--shared", action="store_true", help="показать швы с непереведённым")
    ap.add_argument("-v", action="store_true", help="все ошибки, а не первые 60")
    ap.add_argument("--selftest", action="store_true")
    args = ap.parse_args()
    if args.selftest:
        return selftest()
    if not args.tree:
        ap.error("нужен --tree или --selftest")
    data = data_root(args.tree)
    rep = Report()
    own_glossary, own_known = CHRONICLES.get(args.chronicle, (None, None))
    known = Known(args.known or own_known)
    listed = load_list(args.list) if args.list else None
    terms = page_terms(args.chronicle, args.tm)
    if args.names is True and terms is None:
        ap.error("для --names укажите --chronicle или файл ClientNpcNames.properties")
    if args.names is True and not (args.tm or args.glossary or args.known or args.shared):
        russian = russian_pages(data, args.lang, listed, rep)
        named = check_speakers(scan_english(data), russian, terms, rep)
        if not russian and not rep.errors:
            rep.add("-", "нет страниц", "не найдены страницы для проверки")
        print(f"Имён NPC сверено с клиентом: {named}, ошибок: {len(rep.errors)}")
        for page, what in rep.errors if args.v else rep.errors[:60]:
            print(f"{page}: {what}")
        return 1 if rep.errors else 0
    glossary = Glossary(args.glossary or GLOSSARY, own_glossary)
    english, russian, pairs = check_tree(data, args.lang, listed, glossary, load_tm(args.tm) if args.tm else None, rep, known, terms)
    named = None
    if args.names is True:
        named = check_speakers(english, russian, terms, rep)
    elif args.names:
        named = check_names(data, english, russian, load_names(args.names), rep)
    dropped = known.filter(rep, set(listed) if listed is not None else None)
    print(f"Страниц сверено: {len(russian)}, кусков текста: {len(pairs)}, терминов глоссария: {len(glossary.terms)}, ошибок: {len(rep.errors)}")
    if known.lines:
        print(f"Намеренных отступлений по списку: {dropped}, страниц со своим текстом: {sum(kind == OWN_TEXT for _page, kind in known.used)}")
    if named is not None:
        print(f"Имён NPC сверено с клиентом: {named}")
    for kind, n in rep.kinds.most_common():
        print(f"  {kind}: {n}")
    for page, what in rep.errors if args.v else rep.errors[:60]:
        print(f"{page}: {what}")
    if args.shared:
        seams(data, english, russian, pairs)
    return 1 if rep.errors else 0


if __name__ == "__main__":
    sys.exit(main())
