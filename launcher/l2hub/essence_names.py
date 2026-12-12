"""Подписи NPC и предметов Essence 542, по ID установленного клиента."""

from struct import Struct

from .essence_skill_names import _CYRILLIC, _FOOTER, _read_compact


_UINT = Struct("<I")
_ITEM = Struct("<II")


class _Reader:
    def __init__(self, data: bytes):
        if not data.endswith(_FOOTER):
            raise ValueError("неподдерживаемая структура DAT")
        self.data = data
        self.end = len(data) - len(_FOOTER)
        self.offset = 0

    def read(self, size: int) -> bytes:
        start = self.offset
        self.offset += size
        if self.offset > self.end:
            raise ValueError("файл DAT обрезан")
        return self.data[start:self.offset]

    def count(self, size: int, compact: bool = False) -> int:
        count = self.compact() if compact else _UINT.unpack(self.read(4))[0]
        if not 0 <= count <= (self.end - self.offset) // size:
            raise ValueError("неверное число записей DAT")
        return count

    def compact(self) -> int:
        value, end = _read_compact(self.data, self.offset)
        self.read(end - self.offset)
        return value

    def string(self) -> tuple[str, bytes]:
        start = self.offset
        length = self.compact()
        text = self.read(-2 * length if length < 0 else length).decode("utf-16-le" if length < 0 else "cp1252")
        if length and (not text.endswith("\0") or "\0" in text[:-1]):
            raise ValueError("повреждена строка DAT")
        return text.removesuffix("\0"), self.data[start:self.offset]

    def finish(self) -> None:
        if self.offset != self.end:
            raise ValueError("неподдерживаемая структура DAT")


def _npc_rows(data: bytes) -> dict:
    reader = _Reader(data)
    rows = {}
    for _ in range(reader.count(10)):
        npc_id = _UINT.unpack(reader.read(4))[0]
        if npc_id in rows:
            raise ValueError("повторный ID в NpcName")
        rows[npc_id] = (reader.string(), reader.string(), reader.read(4))
    reader.finish()
    return rows


def npc_names(data: bytes) -> dict[int, str]:
    return {npc_id: name for npc_id, ((name, _), _, _) in _npc_rows(data).items() if _CYRILLIC.search(name)}


def translate_npc_names(baseline: bytes, russian: bytes) -> bytes:
    base = _npc_rows(baseline)
    donor = _npc_rows(russian)
    result = bytearray(baseline[:4])
    for npc_id, (name, title, color) in base.items():
        result.extend(_UINT.pack(npc_id))
        translated = donor.get(npc_id)
        for index, (text, raw) in enumerate((name, title)):
            if translated and _CYRILLIC.search(translated[index][0]) and translated[index][0] != text:
                raw = translated[index][1]
            result.extend(raw)
        result.extend(color)
    return bytes(result) + _FOOTER


def read_name_pool(data: bytes) -> list[bytes]:
    reader = _Reader(data)
    pool = [reader.read(_UINT.unpack(reader.read(4))[0]) for _ in range(reader.count(4))]
    reader.finish()
    if any(len(name) % 2 for name in pool):
        raise ValueError("повреждена таблица L2GameDataName")
    return pool


def encode_name_pool(pool: list[bytes]) -> bytes:
    return b"".join((_UINT.pack(len(pool)), *(_UINT.pack(len(name)) + name for name in pool), _FOOTER))


def _item_rows(data: bytes) -> tuple[dict, bytes]:
    reader = _Reader(data)
    count = reader.count(56)
    rows = {}
    for _ in range(count):
        item_id, name = _ITEM.unpack(reader.read(_ITEM.size))
        if item_id in rows:
            raise ValueError("повторный ID в ItemName")
        rows[item_id] = (name, reader.string(), reader.string(), reader.read(46))
    extra = reader.offset
    reader.read(reader.count(5, compact=True) * 5)
    if reader.count(11) != count:
        raise ValueError("неподдерживаемая структура ItemName")
    reader.read(count * 11)
    reader.finish()
    return rows, data[extra:]


def translate_item_names(baseline: bytes, russian: bytes, pool: list[bytes], russian_pool: list[bytes]) -> bytes:
    base, tail = _item_rows(baseline)
    donor, _ = _item_rows(russian)
    if any(row[0] >= len(russian_pool) for row in donor.values()) or any(row[0] >= len(pool) for row in base.values()):
        raise ValueError("индексы ItemName не совпадают с таблицей L2GameDataName")
    by_name = {value: index for index, value in reversed(list(enumerate(pool)))}
    result = bytearray(baseline[:4])
    for item_id, (index, label, description, fields) in base.items():
        translated = donor.get(item_id)
        if translated:
            name, ru_label, _, _ = translated
            value = russian_pool[name]
            if value != pool[index] and _CYRILLIC.search(value.decode("utf-16-le")):
                index = by_name.setdefault(value, len(pool))
                if index == len(pool):
                    pool.append(value)
            if label[0] != ru_label[0] and _CYRILLIC.search(ru_label[0]):
                label = ru_label
        result.extend(_ITEM.pack(item_id, index))
        result.extend(label[1])
        result.extend(description[1])
        result.extend(fields)
    return bytes(result) + tail
