# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Перенос подписей умений в таблицу SkillName установленного Essence 542."""

import re
from dataclasses import dataclass
from itertools import zip_longest
from struct import Struct


SKILL_NAME_FILES = {"skillname-eu.dat", "skillname_classic-eu.dat", "skillname_classicaden-eu.dat"}
_UINT = Struct("<I")
_ROW = Struct("<II7i")
_REFERENCE = Struct("<i")
_FOOTER = b"\x0cSafePackage\0"
_TEXT_FIELDS = (2, 3, 5, 7)
_CYRILLIC = re.compile(r"[А-Яа-яЁё]")
_PLACEHOLDER = re.compile(r"\$s\d+", re.IGNORECASE)


@dataclass
class _SkillNames:
    strings: list[tuple[str, bytes]]
    string_bytes: bytes
    rows: bytes


def _read_compact(data: bytes, offset: int) -> tuple[int, int]:
    first = data[offset]
    offset += 1
    value = first & 0x3F
    continued = first & 0x40
    for shift in range(6, 28, 7):
        if not continued:
            break
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift
        continued = byte & 0x80
    if continued or value > 0x7FFFFFFF:
        raise ValueError("неверный индекс SkillName")
    return (-value if first & 0x80 else value), offset


def _string_count(count: int) -> bytes:
    encoded = bytearray([(count & 0x3F) | (0x40 if count >= 64 else 0)])
    count >>= 6
    while count:
        encoded.append((count & 0x7F) | (0x80 if count >= 128 else 0))
        count >>= 7
    return bytes(encoded)


def _parse(data: bytes) -> _SkillNames:
    try:
        count, start = _read_compact(data, 0)
        if not 0 < count <= (len(data) - start) // 5:
            raise ValueError("неверное число строк SkillName")
        strings = []
        offset = start
        for index in range(count):
            beginning = offset
            length, offset = _read_compact(data, offset)
            end = offset + (length if length >= 0 else -2 * length)
            if end + _UINT.size > len(data) or _UINT.unpack_from(data, end)[0] != index:
                raise ValueError("повреждена таблица строк SkillName")
            encoding = "utf-16-le" if length < 0 else "cp1252"
            strings.append((data[offset:end].decode(encoding, errors="replace"), data[beginning:end]))
            offset = end + _UINT.size
        if offset + _UINT.size > len(data):
            raise ValueError("в SkillName нет таблицы умений")
        rows = _UINT.unpack_from(data, offset)[0]
        end = offset + _UINT.size + rows * _ROW.size
        if data[end:] != _FOOTER:
            raise ValueError("неподдерживаемая структура SkillName")
        return _SkillNames(strings, data[start:offset], data[offset:end])
    except IndexError as exc:
        raise ValueError("файл SkillName обрезан") from exc


def _placeholders(text: str) -> set[str]:
    return {match.lower() for match in _PLACEHOLDER.findall(text)}


def translate_skill_names(baseline: bytes, russian: bytes) -> bytes:
    """Сохраняет ID, порядок, индексную таблицу и служебные поля штатного файла."""
    base = _parse(baseline)
    donor = _parse(russian)
    donor_rows = {}
    for row in _ROW.iter_unpack(donor.rows[_UINT.size:]):
        key = row[:2]
        if key in donor_rows or any(not -1 <= ref < len(donor.strings) for ref in row[2:]):
            raise ValueError("повреждена таблица умений в переводе SkillName")
        donor_rows[key] = row

    by_text = {}
    for index, (text, _) in enumerate(base.strings):
        by_text.setdefault(text, index)
    base_count = len(base.strings)
    new_strings = bytearray()
    rows = bytearray(base.rows)
    for number, row in enumerate(_ROW.iter_unpack(base.rows[_UINT.size:])):
        if any(not -1 <= ref < base_count for ref in row[2:]):
            raise ValueError("повреждена штатная таблица умений SkillName")
        translated = donor_rows.get(row[:2])
        if translated is None:
            continue
        for field in _TEXT_FIELDS:
            if row[field] < 0 or translated[field] < 0:
                continue
            original = base.strings[row[field]][0]
            text, encoded = donor.strings[translated[field]]
            if (not original.strip("\0") or original == text or not _CYRILLIC.search(text)
                    or _placeholders(original) != _placeholders(text)):
                continue
            index = by_text.get(text)
            if index is None:
                index = len(base.strings)
                by_text[text] = index
                base.strings.append((text, encoded))
                new_strings.extend(encoded)
                new_strings.extend(_UINT.pack(index))
            _REFERENCE.pack_into(rows, _UINT.size + number * _ROW.size + field * _REFERENCE.size, index)
    if rows == base.rows:
        return baseline
    return b"".join((_string_count(len(base.strings)), base.string_bytes, new_strings, rows, _FOOTER))


def equivalent_skill_names(expected: bytes, donor: bytes) -> bool:
    """Может ли подписанный DAT заменить результат слияния без изменений для клиента."""
    def rows(data: bytes):
        table = _parse(data)
        for row in _ROW.iter_unpack(table.rows[_UINT.size:]):
            if any(not -1 <= ref < len(table.strings) for ref in row[2:]):
                raise ValueError("повреждена таблица умений SkillName")
            yield (row[:2], tuple(table.strings[ref][0] if ref >= 0 else None for ref in row[2:]))

    return all(left == right for left, right in zip_longest(rows(expected), rows(donor)))
