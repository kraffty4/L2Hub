"""Система клиентов 4game (Classic, Essence) без чужих бинарников: открытый L2Hub.ini и копия system_ru с языком Russia.

Открытый ini. У клиентов 4game L2.ini зашифрован ключом NCSoft: прочитать его можно, а перешифровать со своим
адресом — нечем. Зато L2.exe (как всякий Unreal) берёт главный ini из командной строки: `L2.exe -INI=.\\L2Hub.ini`,
и такой ini может быть открытым текстом. Бинарники остаются официальными, с подписью NCSoft. plain_ini расшифровывает
штатный L2.ini и пишет открытый, в котором ServerAddr — адрес сервера, ExternalLogin и CmdLineLogin выключены (окно
логина в клиенте вместо входа от лаунчера 4game), FrostModule выключен, автологин выключен, L2ID и L2Passwd пустые.
Остальные строки, кодировка и переводы строк — как в штатном файле.

Русский язык. EU-клиент знает язык 8=Russia (localization.ini), но русских файлов (*-ru.dat) в нём нет. make_system_ru
копирует system в system_ru (оригинал не меняется), в копии ставит Language=8, а раздел [Russia] направляет на тексты,
шрифты и текстуры базового языка: меню остаются английскими, а ввод — кириллицей. С ru_files — папкой настоящих
*-ru.dat той же сборки (например, тексты Иннова) — тексты становятся русскими. Клиенты 4game EU работают на языке
Europe (коды -eu), а не English: для них base="Europe". У новых клиентов (Essence 542) данные языка лежат
в подпапке system\\<код>: тогда русские тексты кладутся в system_ru\\ru.

Ловушка локали. L2.exe у High Five, Epilogue и Gracia Final при Language=8 работает только на локалях RU_LOCALES, на
остальных падает на заставке (docs/RU_CHAT.md, «Капкан»). needs_ru_locale узнаёт такую систему, latin_localization
даёт её localization.ini с Language=1: так клиент работает на любой локали, но чат набирается только латиницей.

Вставка в чат. Ctrl+V клиент не принимает, его заменяет chat_paste.ps1 рядом с этим модулем (docs/RU_CHAT.md, «Вставка в чат»):
один скрипт и для лаунчера (start_chat_paste), и для пакета друзей. У клиентов 4game вставка не проверена, скрипт там не запускается.

Lineage2Ver111: 28 байт заголовка, тело XOR 0xAC, хвост 20 байт, в нём по смещению 12 — CRC32 заголовка и тела.
У клиентов 4game хвоста нет: заголовок и тело. Из консоли — tools/l2ini_plain.py и tools/client_system_ru.py."""

import ctypes
import os
import re
import shutil
import subprocess
import zlib
from pathlib import Path
from tempfile import TemporaryDirectory

from . import paths
from .essence_skill_names import SKILL_NAME_FILES, translate_skill_names
from .l2ini import dat_key, decode, encode

INI = "L2Hub.ini"
CHAT_PASTE = "ChatPaste.ps1"  # имя скрипта вставки в пакете друзей, в корне клиента рядом с Play.bat
EDITS = {
    "ServerAddr": None,  # подставляется адрес
    "ExternalLogin": "false",
    "CmdLineLogin": "false",
    "FrostModule": "false",
    "IsL2AutoLogOn": "False",
    "L2ID": "",
    "L2Passwd": "",
}
OPTIONAL = {"FrostModule"}  # у штатной системы High Five (NCSoft) Frost нет — и строки нет
HEADER = "Lineage2Ver111".encode("utf-16-le")
FOOTER = 20
RU_LOCALES = (0x419, 0x412)  # русская и корейская: на них L2.exe с проверкой локали пускает Language=8
REFUSAL = "cannot run in this locale".encode("utf-16-le")  # текст отказа, по нему в L2.exe узнаётся проверка


def plain_ini(raw: bytes, addr: str) -> bytes:
    _, data = decode(raw)
    bom = data[:2] == b"\xff\xfe"
    # Однобайтный текст бывает с байтами cp1251: latin-1 сохраняет каждый байт как есть.
    text = data[2:].decode("utf-16-le") if bom else data.decode("latin-1")
    for key, value in EDITS.items():
        value = addr if value is None else value
        text, count = re.subn(rf"(?m)^(\s*{key}\s*=)[^\r\n]*", lambda m: m.group(1) + value, text)
        if count != 1 and not (count == 0 and key in OPTIONAL):
            raise ValueError(f"в L2.ini строк {key}: {count}, ожидалась одна")
    return b"\xff\xfe" + text.encode("utf-16-le") if bom else text.encode("latin-1")


def is_4game(p: dict) -> bool:
    """Клиент запускается с открытым ini (-INI=.\\L2Hub.ini) — Classic, Essence."""
    return any(str(a).upper().startswith("-INI=") for a in (p.get("client") or {}).get("args", []))


def chat_paste_on(p: dict) -> bool:
    """Ctrl+V в чате через chat_paste.ps1: у клиентов 4game не проверено, там скрипт мог бы перехватить чужую вставку."""
    return not is_4game(p)


def chat_paste_script() -> Path:
    return paths.PACKAGE / "chat_paste.ps1"


def start_chat_paste(client: Path) -> None:
    """Запустить вставку для клиента в этой папке; скрипт закончится вместе с клиентом. Без вставки клиент работает: ошибка не важна."""
    powershell = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "WindowsPowerShell" / "v1.0" / "powershell.exe"
    try:
        subprocess.Popen([str(powershell), "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", str(chat_paste_script()), "-ClientDir", str(client)],
                         creationflags=subprocess.CREATE_NO_WINDOW, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except OSError:
        pass


def ensure_ini(system: Path, addr: str = "127.0.0.1", force: bool = False) -> Path:
    """L2Hub.ini в папке системы из её L2.ini. Уже есть — не трогаем (клиент дописывает в него свои настройки),
    force — пересобрать (другой адрес сервера)."""
    out = system / INI
    if out.is_file() and not force:
        return out
    src = system / "L2.ini"
    if not src.is_file():
        raise FileNotFoundError(f"В {system} нет L2.ini — это не система клиента 4game")
    out.write_bytes(plain_ini(src.read_bytes(), addr))
    return out


def ver111_decode(raw: bytes) -> tuple[bytes, bytes]:
    """Тело и хвост; у клиентов 4game хвоста нет (тогда хвост — b""): узнаём по CRC32 на его месте."""
    if not raw.startswith(HEADER):
        raise ValueError("нет заголовка Lineage2Ver111")
    tail = raw[-FOOTER:]
    if len(raw) >= len(HEADER) + FOOTER and tail[12:16] == zlib.crc32(raw[:-FOOTER]).to_bytes(4, "little"):
        return bytes(b ^ 0xAC for b in raw[len(HEADER):-FOOTER]), tail
    return bytes(b ^ 0xAC for b in raw[len(HEADER):]), b""


def ver111_encode(plain: bytes, footer: bytes) -> bytes:
    data = bytes(b ^ 0xAC for b in plain)
    if not footer:
        return HEADER + data
    crc = zlib.crc32(HEADER + data).to_bytes(4, "little")
    return HEADER + data + footer[:12] + crc + footer[16:]


def section(text: str, name: str) -> tuple[int, int]:
    m = re.search(rf"^\[{name}\]\r?\n(.*?)(?=^\[|\Z)", text, flags=re.M | re.S)
    if not m:
        raise ValueError(f"в localization.ini нет раздела [{name}]")
    return m.start(1), m.end(1)


def base_code(text: str, base: str) -> str:
    """Код текстов базового языка: e у English, eu у Europe (клиенты 4game EU)."""
    s, e = section(text, base)
    m = re.search(rf"^{base}_Code=(\w+)", text[s:e], flags=re.M)
    if not m:
        raise ValueError(f"в [{base}] нет {base}_Code")
    return m.group(1)


def set_language(text: str, number: int) -> str:
    """Строка Language= в разделе [LanguageSet] — на номер языка: 8 — Russia, 1 — English."""
    s, e = section(text, "LanguageSet")
    body, n = re.subn(r"^Language=\d+", f"Language={number}", text[s:e], flags=re.M)
    if n != 1:
        raise ValueError("в [LanguageSet] нет строки Language=")
    return text[:s] + body + text[e:]


def needs_ru_locale(system: Path) -> bool:
    """L2.exe этой системы работает только на локалях RU_LOCALES: в её localization.ini Language=8, а в exe есть проверка."""
    loc, exe = system / "localization.ini", system / "L2.exe"
    if not (loc.is_file() and exe.is_file()):
        return False
    try:
        text = ver111_decode(loc.read_bytes())[0].decode("latin-1")
        s, e = section(text, "LanguageSet")
    except ValueError:
        return False
    return re.search(r"^Language=8\b", text[s:e], flags=re.M) is not None and REFUSAL in exe.read_bytes()


def latin_localization(system: Path) -> bytes:
    """localization.ini системы с Language=1 (English): с ним L2.exe работает на любой локали, чат — только латиницей."""
    plain, footer = ver111_decode((system / "localization.ini").read_bytes())
    return ver111_encode(set_language(plain.decode("latin-1"), 1).encode("latin-1"), footer)


def system_lcid() -> int:
    """Системная локаль Windows, её и смотрит L2.exe. Свой WinDLL: общий ctypes.windll с чужими argtypes ломает окно."""
    return ctypes.WinDLL("kernel32").GetSystemDefaultLCID()


def russian_localization(text: str, real_texts: bool, base: str = "English") -> str:
    """Language=8; раздел [Russia] — значения из [base], код текстов — ru (настоящие тексты) или код base."""
    text = set_language(text, 8)

    s, e = section(text, base)
    values = dict(re.findall(rf"^{base}_(\w+)=(.*?)\r?$", text[s:e], flags=re.M))
    s, e = section(text, "Russia")
    lines = []
    for line in text[s:e].splitlines(keepends=True):
        m = re.match(r"^Russia_(\w+)=(.*?)(\r?\n?)$", line)
        if m and m.group(1) == "Code":
            line = f"Russia_Code={'ru' if real_texts else values['Code']}{m.group(3)}"
        elif m and m.group(1) in values:
            line = f"Russia_{m.group(1)}={values[m.group(1)]}{m.group(3)}"
        lines.append(line)
    return text[:s] + "".join(lines) + text[e:]


def _copy_localization_file(source: Path | bytes, target: Path) -> None:
    if isinstance(source, bytes):
        target.write_bytes(source)
    else:
        shutil.copy2(source, target)


def _essence_text_table(baseline: Path) -> bool:
    # Таблицы игрового режима могут различаться между клиентами одного протокола.
    name = baseline.name.lower()
    label = name.removesuffix("-eu.dat").split("_classic", 1)[0]
    return name in SKILL_NAME_FILES or label in {
        "actionname", "commandname", "credit", "eula", "gametip", "obscene", "servername", "sysstring", "systemmsg",
    }


def _essence_dat(source: Path, baseline: Path) -> Path | bytes:
    """Клиент 542 открывает DAT с тем же ключом, что у соответствующего файла EU."""
    expected = dat_key(baseline)
    actual, plain = decode(source.read_bytes())
    if baseline.name.lower() in SKILL_NAME_FILES:
        native = decode(baseline.read_bytes())[1]
        translated = translate_skill_names(native, plain)
        if translated == native:
            return baseline
        if actual == expected and translated == plain:
            return source
        if expected != "community":
            raise ValueError("этот клиент ожидает DAT на ключе NCSoft")
        return encode(translated)
    if expected == actual:
        return source
    if expected != "community":
        raise ValueError("этот клиент ожидает DAT на ключе NCSoft")
    if decode(baseline.read_bytes())[1] == plain:
        return baseline
    return encode(plain)


def _update_localization(dst: Path, files: dict[Path, Path | bytes], loc: Path, data: bytes, backup: Path) -> None:
    """Готовим все файлы до записи, сохраняем прежние и восстанавливаем их при сбое выкладки."""
    with TemporaryDirectory(prefix="l2hub-ru-", dir=dst) as temp:
        stage = Path(temp)
        staged = {}
        for target, source in files.items():
            if target.is_file():
                content = source if isinstance(source, bytes) else source.read_bytes()
                if content == target.read_bytes():
                    continue
            ready = stage / target.relative_to(dst)
            ready.parent.mkdir(parents=True, exist_ok=True)
            _copy_localization_file(source, ready)
            staged[target] = ready
        if not loc.is_file() or loc.read_bytes() != data:
            ready = stage / loc.name
            ready.write_bytes(data)
            staged[loc] = ready

        saved = {}
        for target in staged:
            if target.is_file():
                original = backup / target.relative_to(dst)
                original.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(target, original)
                saved[target] = original

        written = []
        try:
            for target, ready in staged.items():
                target.parent.mkdir(parents=True, exist_ok=True)
                ready.replace(target)
                written.append(target)
        except OSError:
            for target in reversed(written):
                ready = staged[target]
                if target in saved:
                    shutil.copy2(saved[target], ready)
                    ready.replace(target)
                else:
                    target.replace(ready)
            raise


def make_system_ru(client: Path, src: str = "system", dst: str = "system_ru", ru_files: Path | None = None,
                   base: str = "English", out=print, *, backup: Path | None = None) -> Path:
    """Копия системы с языком Russia. Повторный запуск обновляет localization.ini (собирается из src каждый раз)."""
    src_dir, dst_dir = client / src, client / dst
    if src_dir.resolve() == dst_dir.resolve():
        raise ValueError("Укажи отдельную папку для русской системы клиента.")
    loc_src = src_dir / "localization.ini"
    raw = loc_src.read_bytes()
    plain, footer = ver111_decode(raw)
    if ver111_encode(plain, footer) != raw:
        raise ValueError("пересборка localization.ini не совпала с оригиналом — формат не тот, ничего не меняю")

    text = plain.decode("latin-1")  # байты как есть: в файле корейские комментарии в ANSI
    code = base_code(text, base)
    lang_src = src_dir / code if (src_dir / code).is_dir() else src_dir  # Essence 542: system\eu
    target = dst_dir / "ru" if lang_src != src_dir else dst_dir
    base_texts = {f.name[:-len(f"-{code}.dat")].lower() + "-ru.dat": f for f in lang_src.glob(f"*-{code}.dat")}
    real = {f.name.lower(): f for f in sorted(ru_files.glob("*-ru.dat")) if f.is_file()} if ru_files else {}
    if backup is not None and not any(name in real and _essence_text_table(f) for name, f in base_texts.items()):
        raise ValueError("В папке нет поддерживаемых файлов интерфейса или названий умений Essence 542.")

    files: dict[Path, Path | bytes] = {}
    if ru_files:
        if lang_src != src_dir:
            for f in lang_src.iterdir():
                if f.is_file() and not f.name.lower().endswith(f"-{code}.dat"):
                    to = target / f.name
                    if backup is None or not to.exists():
                        files[to] = f
        if backup is None:
            for f in real.values():
                files[target / f.name] = f
        imported = 0
        preserved = 0
        for f in sorted(base_texts.values()):
            name = f.name[:-len(f"-{code}.dat")] + "-ru.dat"
            to = target / name
            if backup is None:
                if name.lower() not in real:
                    files[to] = f
                    out(f"нет русского {name} — положен {f.name}")
                continue

            user_file = real.get(name.lower())
            if not _essence_text_table(f):
                files[to] = f
                preserved += int(user_file is not None)
                continue
            if user_file:
                try:
                    out(f"Проверяю {name}")
                    files[to] = _essence_dat(user_file, f)
                    imported += 1
                    continue
                except ValueError as exc:
                    out(f"Пропущен {name}: {exc}")
            if to.is_file():
                try:
                    files[to] = _essence_dat(to, f)
                    continue
                except ValueError as exc:
                    out(f"Файл {name} в system_ru не подходит: {exc}")
            files[to] = f
            out(f"нет русского {name} — положен {f.name}")
        if backup is not None and not imported:
            raise ValueError("В папке нет читаемых русских DAT, подходящих установленному клиенту Essence 542.")
        if preserved:
            out(f"Штатные таблицы игрового режима сохранены: {preserved}")
        out(f"русских текстов: {imported if backup is not None else len(real)} -> {target}")

    patched = russian_localization(text, bool(real), base).encode("latin-1")
    localized = dst_dir / loc_src.name
    data = ver111_encode(patched, footer)
    if not dst_dir.exists() and backup is not None:
        with TemporaryDirectory(prefix="l2hub-system-", dir=client) as temp:
            stage = Path(temp) / "system"
            shutil.copytree(src_dir, stage)
            prepared = {stage / to.relative_to(dst_dir): source for to, source in files.items()}
            for to, source in prepared.items():
                to.parent.mkdir(exist_ok=True)
                _copy_localization_file(source, to)
            (stage / loc_src.name).write_bytes(data)
            stage.rename(dst_dir)
        out(f"скопировано: {src_dir} -> {dst_dir}")
    elif backup is not None:
        _update_localization(dst_dir, files, localized, data, backup)
    else:
        if not dst_dir.exists():
            shutil.copytree(src_dir, dst_dir)
            out(f"скопировано: {src_dir} -> {dst_dir}")
        for to, source in files.items():
            to.parent.mkdir(exist_ok=True)
            shutil.copy2(source, to)
        localized.write_bytes(data)
    out(f"{dst_dir / loc_src.name}: Language=8 (Russia), тексты {'ru' if real else code}, шрифты и текстуры — {base}")
    return dst_dir


def describe(system: str) -> str:
    """Подпись «Система» в профиле после выбора языка в окне."""
    lang = "язык Russia — копия штатной системы" if language(system) == "ru" else "штатная, EU (английский)"
    return f"клиент 4game, система {system}: {lang}; открытый {INI} на 127.0.0.1"


def language(system: str) -> str:
    """Язык по папке системы профиля: system_ru — русский, иначе — английский (EU)."""
    return "ru" if system.lower().endswith("_ru") else "en"
