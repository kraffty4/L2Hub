# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка XML-компонента старых 32-разрядных клиентов. Не запускает игру и не меняет систему при проверке."""

import ctypes
import hashlib
import json
import os
from pathlib import Path
import subprocess
import threading

from . import catalog, h5client, msxml_user, paths

TITLE = "MSXML 4.0 для клиента (32 бита)"
CLIENTS = {"ct26_highfive", "interlude"}
FILES = ("msxml4.dll", "msxml4r.dll")
# Контрольные суммы библиотек из проверенных комплектов. Старые DLL поставлялись без подписи.
KNOWN = {
    "msxml4.dll": {
        "8f49c37b4e04a13d15481d9cbca1b82fe1a5a13766df394f5866fad0b6cd5ef6",
        "26bd2a7dad04a548c22d16c6769ef1bb00d2517f6fa721d05fb06d96befab215",
        "0e65b69515e566a17e218cfe1c7943d1d92736fb78b22d758e569597a8f300e9",
    },
    "msxml4r.dll": {
        "b9d07b33cae92176bd0f31a5aaf8bea5b6362fdc59e6a43b82f8b43db9f6cca9",
        "064160a9a1d1a09530e89b666d61e433b49d8918a9d1a4c8c5c8cd8d886b3a6e",
    },
}
LOCK = threading.RLock()

# Этот процесс видит ту же разрядность реестра и те же перенаправления System32, что и L2.exe.
# Проверяем путь и реальное создание объектов, включая кэш схем. В отчёт не попадают пути клиента.
_PROBE = r"""
$ErrorActionPreference = 'Stop'
if ([IntPtr]::Size -ne 4) {exit 2}
if ($ExecutionContext.SessionState.LanguageMode -ne 'FullLanguage') {exit 3}
$user = [Security.Principal.WindowsIdentity]::GetCurrent()
$admin = ([Security.Principal.WindowsPrincipal]::new($user)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
$root = [Microsoft.Win32.Registry]::ClassesRoot
$results = @()
$i = 0
foreach ($name in 'DOMDocument','FreeThreadedDOMDocument','XMLSchemaCache') {
    $id = 'Msxml2.' + $name + '.4.0'
    $guid = '{88d969c' + $i + '-f192-11d4-a65f-0040963251e5}'
    $i++
    $prog = $root.OpenSubKey($id + '\CLSID')
    $server = $root.OpenSubKey('CLSID\' + $guid + '\InprocServer32')
    if (!$prog -or !$server -or $prog.GetValue('') -ne $guid) {
        $results += 'missing'
        continue
    }
    $dll = ([string]$server.GetValue('')).Trim('"')
    if ($dll -notmatch '^[a-z]:\\.+\\msxml4\.dll$' -or ![IO.File]::Exists($dll)) {
        $results += 'path'
        continue
    }
    if ($env:L2HUB_XML_TARGET -and $dll -ne $env:L2HUB_XML_TARGET) {
        $results += 'failed'
        continue
    }
    try {
        $o = [Activator]::CreateInstance([Type]::GetTypeFromProgID($id, $true))
        if ($name -eq 'XMLSchemaCache') {
            $ok = $o.length -eq 0
        } else {
            $ok = $o.loadXML('<probe/>') -and $o.documentElement.nodeName -eq 'probe'
        }
        if ($ok) { $results += 'ok' } else { $results += 'failed' }
    } catch { $results += 'failed' }
}
if ($env:L2HUB_XML_TARGET -and !([Diagnostics.Process]::GetCurrentProcess().Modules.FileName -contains $env:L2HUB_XML_TARGET)) {
    $results = @('failed','failed','failed')
}
@{admin=$admin; results=$results} | ConvertTo-Json -Compress
"""
# Только проверка подписи. Путь передаётся как данные, в текст команды не подставляется.
_SIGNATURE = r"""
$ErrorActionPreference = 'Stop'
$f = $env:L2HUB_XML_FILE
$s = Get-AuthenticodeSignature -LiteralPath $f
$v = [Diagnostics.FileVersionInfo]::GetVersionInfo($f)
$ms = $s.SignerCertificate.Subject -match '(^|,\s*)O=Microsoft Corporation(,|$)'
if ($ms -and $s.Status -eq 'Valid' -and $v.OriginalFilename -eq [IO.Path]::GetFileName($f) -and $v.FileMajorPart -eq 4) {
    'trusted'
}
"""


def _system() -> Path:
    buf = ctypes.create_unicode_buffer(32768)
    if not 0 < ctypes.windll.kernel32.GetSystemWindowsDirectoryW(buf, len(buf)) < len(buf):
        raise OSError("Windows")
    root = Path(buf.value)
    return root / ("SysWOW64" if (root / "SysWOW64").is_dir() else "System32")


def _powershell(script: str, **env) -> str:
    system = _system()
    exe = system / "WindowsPowerShell/v1.0/powershell.exe"
    # Не подхватывать пользовательские профили, модули PowerShell 7 и DLL из папки клиента.
    environ = {k: v for k, v in os.environ.items() if k.lower() != "psmodulepath"}
    result = subprocess.run([str(exe), "-NoProfile", "-NonInteractive", "-NoLogo", "-Command", script],
                            cwd=system, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL,
                            env={**environ, **env}, timeout=10, check=True, creationflags=subprocess.CREATE_NO_WINDOW)
    return result.stdout.decode("ascii").strip()


def _elevated() -> bool:
    return bool(ctypes.windll.shell32.IsUserAnAdmin())


def _probe(expected: Path | None = None) -> tuple[bool, str]:
    result = json.loads(_powershell(_PROBE, L2HUB_XML_TARGET=str(expected or "")))
    states = result["results"]
    if (type(result["admin"]) is not bool or not isinstance(states, list) or len(states) != 3
            or any(x not in ("ok", "missing", "path", "failed") for x in states)):
        raise ValueError("MSXML")
    return result["admin"], next((x for x in ("path", "missing", "failed") if x in states), "ok")


def _root() -> Path:
    return paths.SETTINGS.parent / "msxml4"


def _source(p: dict) -> Path:
    exe = catalog.client_exe(p)
    if h5client.is_h5(p) and not h5client.is_working(exe):
        copy = h5client.copy_exe(exe)
        if copy.is_file():
            exe = copy
    if not exe.is_file() and exe.parent.name.lower() == "system_ru":
        exe = exe.parent.parent / "system" / exe.name
    return exe.parent.resolve()


def _digest(file: Path) -> str:
    if not 0 < file.stat().st_size <= 8 * 1024 * 1024:
        return ""
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def _trusted(file: Path) -> str:
    digest = _digest(file)
    if digest in KNOWN[file.name]:
        return digest
    if not digest:
        return ""
    with file.open("rb") as stream:
        header = stream.read(64)
        if len(header) != 64 or header[:2] != b"MZ":
            return ""
        stream.seek(int.from_bytes(header[60:64], "little"))
        if stream.read(6) != b"PE\0\0\x4c\x01":
            return ""
    if _powershell(_SIGNATURE, L2HUB_XML_FILE=str(file)) == "trusted" and _digest(file) == digest:
        return digest
    return ""


def _local(path: Path) -> bool:
    return bool(path.is_absolute() and len(path.drive) == 2 and path.resolve() == path)


def _pair(folder: Path) -> tuple[dict, str, str]:
    result = {}
    for name in FILES:
        file = folder / name
        if not _local(file) or not file.is_file():
            return {}, str(file), "missing"
        try:
            fingerprint = _trusted(file)
        except (OSError, ValueError, subprocess.SubprocessError):
            fingerprint = ""
        if not fingerprint:
            return {}, str(file), "unknown"
        result[name] = fingerprint
    return result, "", ""


def _copy(folder: Path, hashes: dict) -> Path:
    # Собственная папка только с двумя проверенными DLL. Никаких записей в исходный клиент,
    # путь в реестре останется рабочим и после переноса игры.
    target = _root() / hashlib.sha256("".join(hashes[n] for n in FILES).encode("ascii")).hexdigest()
    if not _local(target):
        raise ValueError("MSXML")
    target.mkdir(parents=True, exist_ok=True)
    for name in FILES:
        dst = target / name
        if not dst.exists():
            data = (folder / name).read_bytes()
            if hashlib.sha256(data).hexdigest() != hashes[name]:
                raise ValueError("MSXML")
            with dst.open("xb") as f:
                f.write(data)
    if (set(p.name for p in target.iterdir()) != set(FILES)
            or any(not _local(target / n) or _digest(target / n) != hashes[n] for n in FILES)):
        raise ValueError("MSXML")
    return target / FILES[0]


def _command(file: Path) -> str:
    # Только текст для окна. Лаунчер не запрашивает повышение и не выполняет эту команду.
    def quote(p):
        return "'" + str(p).replace("'", "''") + "'"
    return "& " + quote(_system() / "regsvr32.exe") + " " + quote(file)


def applies(p: dict) -> bool:
    return p.get("chronicle", p["id"]) in CLIENTS and os.name == "nt"


def check(p: dict) -> dict | None:
    """Снова проверяем при каждом запуске. Старая DLL может исчезнуть вместе с другим клиентом."""
    if not applies(p):
        return None
    with LOCK:
        return _check(p)


def _check(p: dict) -> dict:
    undo = (_root() / msxml_user.JOURNAL).is_file()
    row = dict(status="warn", title=TITLE, repair=False, undo=undo, hint="", file="", command="", source="", unknown=False)
    try:
        admin, reason = _probe()
        if reason == "ok":
            return dict(row, status="ok", detail="Оба XML-документа и кэш схем работают.")
        row["reason"] = reason
        row["detail"] = {
            "missing": "Windows не нашла регистрацию одного из трёх классов MSXML 4.0.",
            "path": "Путь к msxml4.dll в реестре больше не ведёт к файлу.",
            "failed": "Windows не смогла открыть XML-документ или кэш схем.",
        }[reason]
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
        return dict(row, unknown=True, detail="Не удалось выполнить 32-битную проверку MSXML 4.0.",
                    hint="Проверь доступ к Windows PowerShell и повтори проверку.")
    if admin:
        row["undo"] = False
    if not p.get("client", {}).get("path"):
        return dict(row, hint="Укажи папку клиента, чтобы проверить его библиотеки.")
    try:
        folder = _source(p)
        hashes, file, problem = _pair(folder)
        if problem == "missing":
            return dict(row, file=file, hint="Нужны msxml4.dll и msxml4r.dll из одного комплекта. Восстанови их из дистрибутива игры.")
        if problem == "unknown":
            return dict(row, file=file, hint="Не удалось подтвердить подлинность файла. Автоматическое исправление недоступно.")
        if admin:
            return dict(row, command=_command(folder / FILES[0]),
                        hint="Перезапусти L2Hub без прав администратора. Игра с повышенными правами может не видеть настройки пользователя.")
        if undo:
            return dict(row, hint="Сначала верни прежнюю регистрацию, затем повтори проверку.")
        return dict(row, repair=True, source=str(folder), target=str(_root()),
                    hint="Можно восстановить регистрацию для своей учётной записи Windows.")
    except (OSError, ValueError, RuntimeError, KeyError):
        return dict(row, hint="Не удалось проверить файлы. Проверь папку клиента и доступ к ней.")


def reminder(p: dict, reason: str) -> str:
    """Смена причины или папки возвращает предупреждение. Сам путь в настройках не нужен."""
    folder = p.get("client", {}).get("path") or ""
    folder = os.path.normcase(os.path.abspath(folder)) if folder else ""
    return hashlib.sha256((reason + "\0" + folder).encode("utf-8")).hexdigest()


def diagnostic(p: dict) -> dict | None:
    row = check(p)
    if row is None:
        return None
    # Эту строку получает также отчёт, который игрок может отправить. Пути оставляем в окне действия.
    return {"xml": True, **{k: row[k] for k in ("status", "title", "detail", "hint", "repair", "undo", "unknown")}}


def change(p: dict, action: str) -> dict:
    """Только из подтверждённого действия окна. Пути и имена классов снаружи не принимаются."""
    if not applies(p) or action not in ("repair", "undo"):
        return {"ok": False, "error": "Исправление MSXML недоступно для этого клиента."}
    with LOCK:
        root = _root()
        if action == "undo":
            try:
                if not _local(root) or _elevated():
                    return {"ok": False, "error": "Для отката запусти L2Hub без прав администратора."}
                msxml_user.restore(root)
            except (OSError, ValueError, KeyError, TypeError):
                return {"ok": False, "error": "Откат остановлен. Проверь резервную запись и изменения других программ."}
            return {"ok": True, "message": "Прежняя регистрация MSXML восстановлена.", "check": _check(p)}

        install_started = False
        try:
            admin, reason = _probe()
            if admin or _elevated() or (_root() / msxml_user.JOURNAL).exists() or reason == "ok" or not p["client"].get("path"):
                return {"ok": False, "error": "Состояние изменилось. Повтори проверку MSXML."}
            folder = _source(p)
            hashes, _, problem = _pair(folder)
            if problem:
                return {"ok": False, "error": "Не удалось проверить оба файла MSXML. Повтори проверку."}
            dll = _copy(folder, hashes)
            changes = msxml_user.prepare(root, dll)
            install_started = True
            msxml_user.install(dll, changes)
            admin, result = _probe(dll)
            if not admin and result == "ok":
                return {"ok": True, "message": "Готово. Оба XML-документа и кэш схем работают без прав администратора."}
        except (OSError, ValueError, KeyError, TypeError, RuntimeError, subprocess.SubprocessError):
            pass
        if install_started:
            try:
                msxml_user.restore(root)
            except (OSError, ValueError, KeyError, TypeError):
                return {"ok": False, "error": "Исправление прервалось. Резервная запись сохранена. Нажми «Вернуть как было»."}
            return {"ok": False, "error": "Проверка MSXML не прошла. Прежняя регистрация восстановлена."}
        return {"ok": False, "error": "Не удалось подготовить MSXML. Проверь доступ к файлам и реестру."}
