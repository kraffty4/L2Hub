# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Что в окнах модуля фантомов осталось без английского.

Строки окон и сообщений модуля (phantoms/core: .buddy, .hunters, //hunters, .daily, .raid, .clans) обёрнуты в tr() из PhantomText.java,
таблица EN — там же, ключ — литерал целиком, как в коде. Новая строка окна: tr("…") в коде и EN.put("…", "…") в таблице; с именем или
числом — String.format(tr("… %s …"), имя), подстановки в переводе те же. Речь ботов и подсказки их мозгам не оборачиваются. Доска Alt+B
и её окна (они в патчах хроник, а не в модуле) — tools/l2hub_lang.py.

Читаются phantoms/core/java и классы хроник phantoms/<хроника>/java (их копирует в исходники тот же сборщик). Хроника из LATER —
отдельным списком, в код возврата не идёт. Русское в сообщениях мимо tr() (sendMessage, чат, летопись) ищет tools/phantoms_speech.py.

    python -X utf8 tools/phantoms_lang.py   — строки без перевода, с другими пробелами по краям или подстановками, ключ дважды
                                              (код возврата 1); лишние ключи таблицы — справочно
"""
import re
import sys
from pathlib import Path

PHANTOMS = Path(__file__).resolve().parents[1] / "phantoms"
ROOT = PHANTOMS / "core"
TABLE = ROOT / "java/org/l2jmobius/gameserver/managers/phantom/PhantomText.java"
LITERAL = r'"((?:[^"\\\n]|\\.)*)"'
SPEC = re.compile(r"%(?:\d+\$)?[sd]")
# Здесь край уходит вместе с русским хвостом: «41-го уровня включительно» → «41 inclusive», « ур.)» → «)».
EDGE_FREE = ("-го уровня включительно", " ур.). Окно")
# Хроники, чьи классы ещё не переведены: показываются отдельно и код возврата не портят. Сейчас таких нет (Эпилог переведён в 1.1.5).
LATER: set[str] = set()


def edges(text: str) -> tuple[int, int]:
    """Сколько пробелов слева и справа: строки склеиваются с числами и именами, край терять нельзя."""
    return len(text) - len(text.lstrip(" ")), len(text) - len(text.rstrip(" "))


def specs(text: str) -> list[str]:
    """Подстановки String.format по порядку (%s, %d, %1$s): перевод обязан нести те же, иначе format упадёт или переставит имена."""
    return SPEC.findall(text.replace("%%", ""))


def sources() -> list[tuple[str, Path]]:
    """(откуда, файл): ядро модуля и классы хроник."""
    found = [("core", p) for p in sorted((ROOT / "java").rglob("*.java"))]
    for java in sorted(PHANTOMS.glob("*/java")):
        if java.parent.name != "core":
            found += [(java.parent.name, p) for p in sorted(java.rglob("*.java"))]
    return found


def main() -> None:
    text = TABLE.read_text(encoding="utf-8")
    pairs = re.findall(r"EN\.put\(" + LITERAL + ", " + LITERAL + r"\);", text)
    table = dict(pairs)
    twice = sorted({key for key, _ in pairs if sum(1 for k, _ in pairs if k == key) > 1})
    used, later = {}, {}
    for origin, path in sources():
        for key in re.findall(r"\btr\(" + LITERAL + r"\)", path.read_text(encoding="utf-8")):
            (later if origin in LATER else used).setdefault(key, f"{origin}/{path.name}" if origin != "core" else path.name)
    missing = [(key, name) for key, name in used.items() if key not in table]
    later_missing = [(key, name) for key, name in later.items() if key not in table and key not in used]
    extra = [key for key in table if key not in used and key not in later]
    uneven = [key for key, value in table.items() if edges(key) != edges(value) and not key.startswith(EDGE_FREE)]
    odd = [key for key, value in table.items() if specs(key) != specs(value)]
    print(f"строк в коде {len(used)}, в таблице {len(table)}, без перевода {len(missing)}, с другими краями {len(uneven)}, "
          f"с другими подстановками {len(odd)}, ключей дважды {len(twice)}, лишних в таблице {len(extra)}")
    for key, name in missing:
        print(f"  без перевода ({name}): {key}")
    for key in uneven:
        print(f"  другие края: «{key}» → «{table[key]}»")
    for key in odd:
        print(f"  другие подстановки: «{key}» → «{table[key]}»")
    for key in twice:
        print(f"  ключ дважды: {key}")
    for key in extra:
        print(f"  лишний ключ: {key}")
    if later_missing:
        print(f"Ещё не переведены ({', '.join(sorted(LATER))}, в код возврата не идёт): без перевода {len(later_missing)}")
        for key, name in later_missing:
            print(f"  без перевода ({name}): {key}")
    sys.exit(1 if missing or uneven or odd or twice else 0)


if __name__ == "__main__":
    main()
