# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""L2Hub — личный лаунчер локальных серверов Lineage II.

Версия: 1.<растёт с новой возможностью>.<номер коммита внутри этой цифры>. История — CHANGELOG.md.
Это единственное место версии: окно берёт её через Api.version().
"""

__version__ = "1.11.2"


def _system_certs() -> None:
    """Сертификаты https проверяет сама Windows (truststore), а не OpenSSL по локальному хранилищу.

    Windows держит корневые сертификаты не все сразу, а докачивает нужный, когда он впервые понадобится. OpenSSL
    видит только уже скачанные: на чистой машине gitlab.com (корень USERTrust RSA) и github.com (USERTrust ECC)
    падали с CERTIFICATE_VERIFY_FAILED «unable to get issuer certificate», пока пользователь не открывал сайт
    в браузере (отчёт пользователя на 1.0.0: не скачивались исходники Essence). Без truststore — как раньше."""
    try:
        import truststore  # noqa: PLC0415
    except ImportError:
        return
    truststore.inject_into_ssl()


def _utf8_stdio() -> None:
    """Вывод в stdout и stderr — UTF-8, непечатаемое заменяется: строка прогресса не должна ронять работу.

    Прогресс установки (out=print в runtimes.install, builder.fetch_sources) и трассы ошибок пишутся по-русски.
    Поток в файл или канал Python кодирует кодировкой системы, и на Windows без кириллицы в ней (CP1250 и другие)
    первая же русская строка падала с UnicodeEncodeError — вся установка вставала (отчёт пользователя на 1.0.12:
    High Five не ставился ни на скачивании Java, ни на скачивании исходников). Консоль Windows и так в UTF-8.

    У оконного exe потоков нет вовсе (None), и pywebview при импорте (webview/http.py) ставит на их место
    open(os.devnull, "w") — в кодировке системы и со строгими ошибками: ровно то же падение, и 1.0.13 его в окне
    не чинила (отчёт пользователя на 1.0.15, CP1252: Interlude не ставился на скачивании Java). Поэтому пустой
    поток ставим сами и раньше — этот пакет импортируется до webview."""
    import os  # noqa: PLC0415
    import sys  # noqa: PLC0415

    for name in ("stdout", "stderr"):
        stream = getattr(sys, name)
        try:
            if stream is None:
                setattr(sys, name, open(os.devnull, "w", encoding="utf-8", errors="replace"))  # noqa: SIM115 — живёт весь процесс
            else:
                stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError, OSError):
            pass  # поток не перенастраивается — оставляем как есть


_system_certs()
_utf8_stdio()
