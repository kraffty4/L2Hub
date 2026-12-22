"""Подписи NPC, предметов и особых зон Essence 542 по ID клиента."""

from hashlib import sha256
from struct import Struct

from .essence_skill_names import _CYRILLIC, _FOOTER, _read_compact, _string_count
from .essence_zone_texts import ZONE_TEXTS


_UINT = Struct("<I")
_ITEM = Struct("<II")
_ZONE_TITLES = {
    4: ("Forgotten Garden", "Забытый Сад"),
    11: ("Alligator Island", "Остров Аллигаторов"),
    26: ("Tower of Insolence", "Башня Дерзости"),
    27: ("Kelbim's Fortress", "Крепость Кельбима"),
    28: ("Pagan Temple", "Языческий Храм"),
    29: ("Celestial Tower", "Небесная Башня"),
    30: ("Aztacan's Temple", "Храм Азтакана"),
    32: ("Ancient Ruins", "Древние Руины"),
    34: ("Water Dragon's Canyon", "Каньон Дракона Воды"),
    35: ("Ironheart Fortress", "Крепость Железного Сердца"),
    37: ("Whispering Woods", "Лес Ветров"),
    38: ("Mother Tree's Orphanage", "Приют Древа Жизни"),
    108: ("Training Zone", "Тренировочное Подземелье"),
    110: ("Transcendent Instance Zone", "Невероятная временная зона"),
    111: ("Iron Supply Depot", "Железная База Снабжения"),
    114: ("Dwelling of Spirits", "Обитель Духов"),
    115: ("Wolfmen Checkpoint", "Застава Волколаков"),
    118: ("Giran Harbor", "Гавань Гирана"),
    119: ("Mafia's Secret Hideout", "Тайное Убежище Мафии"),
    120: ("Antharas' Nest", "Гнездо Антараса"),
    121: ("Contest Forest", "Лес Состязаний"),
    122: ("Camille's Gate", "Врата Камиль"),
    9999999: ("Alligator Island", "Остров Аллигаторов"),
}
_MAP_ZONE_TITLES = {
    1639087: _ZONE_TITLES[35],
    1639089: ("Ironheart Fortress' Supply Depot", "База Снабжения Крепости Железного Сердца"),
    1180295: _ZONE_TITLES[26],
    1180298: _ZONE_TITLES[26],
    1507412: ("Tower of Insolence (1st Floor)", "Башня Дерзости (1-й этаж)"),
    1507413: ("Tower of Insolence (2nd Floor)", "Башня Дерзости (2-й этаж)"),
    1507414: ("Tower of Insolence (3rd Floor)", "Башня Дерзости (3-й этаж)"),
    1507415: ("Tower of Insolence (4th Floor)", "Башня Дерзости (4-й этаж)"),
    1507416: ("Tower of Insolence (5th Floor)", "Башня Дерзости (5-й этаж)"),
    1507417: ("Tower of Insolence (6th Floor)", "Башня Дерзости (6-й этаж)"),
    1507418: ("Tower of Insolence (7th Floor)", "Башня Дерзости (7-й этаж)"),
    1507419: ("Tower of Insolence (8th Floor)", "Башня Дерзости (8-й этаж)"),
    1507420: ("Tower of Insolence (9th Floor)", "Башня Дерзости (9-й этаж)"),
    1507407: ("Tower of Insolence (10th Floor)", "Башня Дерзости (10-й этаж)"),
    1507408: ("Tower of Insolence (11th Floor)", "Башня Дерзости (11-й этаж)"),
    1507409: ("Tower of Insolence (12th Floor)", "Башня Дерзости (12-й этаж)"),
    1507410: ("Tower of Insolence (13th Floor)", "Башня Дерзости (13-й этаж)"),
    1507411: ("Tower of Insolence (14th Floor)", "Башня Дерзости (14-й этаж)"),
}
_INSTANCE_ZONE_TITLES = {
    1032: _ZONE_TITLES[35],
    2020: ("Ironheart Fortress - Supply Depot", "Крепость Железного Сердца - База Снабжения"),
    2021: ("Ironheart Fortress - Engineer Base", "Крепость Железного Сердца - Инженерная База"),
}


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


def _action_rows(data: bytes):
    reader = _Reader(data)
    rows = {}
    try:
        for _ in range(reader.count(26)):
            start = reader.offset
            action_id = _UINT.unpack(reader.read(4))[0]
            if action_id in rows:
                raise ValueError("повторный ID в ActionName")
            reader.read(5)
            reader.read(reader.count(4, compact=True) * 4)
            header = data[start:reader.offset]
            name = reader.string()
            resource = reader.read(8)
            description = reader.string()
            start = reader.offset
            reader.read(2)
            reader.read(reader.count(4, compact=True) * 4)
            reader.read(4)
            rows[action_id] = (header, name, resource, description, data[start:reader.offset])
    except IndexError as exc:
        raise ValueError("файл ActionName обрезан") from exc
    reader.finish()
    return rows


def translate_action_names(baseline: bytes, russian: bytes) -> bytes:
    """Русские подписи действий с исходными индексами иконок и служебными полями клиента 542."""
    base = _action_rows(baseline)
    donor = _action_rows(russian)
    result = bytearray(baseline[:4])
    for action_id, (header, name, resource, description, tail) in base.items():
        translated = donor.get(action_id)
        result.extend(header)
        result.extend(translated[1][1] if translated and _CYRILLIC.search(translated[1][0]) else name[1])
        result.extend(resource)
        result.extend(translated[3][1] if translated and _CYRILLIC.search(translated[3][0]) else description[1])
        result.extend(tail)
    return bytes(result) + _FOOTER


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


def _zone_text_ranges(data: bytes, group_fields=None) -> dict[int, tuple[tuple[str, int, int], ...]]:
    reader = _Reader(data)
    rows = {}
    groups = set()

    def field() -> tuple[str, int, int]:
        start = reader.offset
        value, _ = reader.string()
        return value, start, reader.offset

    for _ in range(reader.count(5)):
        header = reader.read(5)
        groups.add(header[0])
        zone_id = _UINT.unpack_from(header, 1)[0]
        if zone_id in rows:
            raise ValueError("повторный ID в TimeZoneData")
        title = field()
        description = field()
        reader.read(reader.count(4, compact=True) * 4)
        reader.read(7)  # ресурс и параметры отображения
        schedule = field()
        reader.read(2)
        reader.read(reader.count(4, compact=True) * 4)
        rows[zone_id] = (title, description, schedule)
    group_count = reader.count(1, compact=True)
    if any(group >= group_count for group in groups):
        raise ValueError("неизвестная группа в TimeZoneData")
    for _ in range(group_count):
        value = field()
        if group_fields is not None:
            group_fields.append(value)
    reader.finish()
    return rows


def _encode_zone_text(text: str) -> bytes:
    wide = (text + "\0").encode("utf-16-le")
    length = _string_count(len(wide) // 2)
    return bytes([length[0] | 0x80]) + length[1:] + wide


def translate_zone_texts(baseline: bytes, russian: bytes | None = None) -> bytes:
    """Заменяет известные подписи, сохраняя структуру, настройки и порядок строк таблицы 542."""
    try:
        base = _zone_text_ranges(baseline)
        donor = _zone_text_ranges(russian) if russian is not None else {}
    except IndexError as exc:
        raise ValueError("файл TimeZoneData обрезан") from exc

    result = bytearray()
    copied = 0
    for zone_id, (title_field, description, schedule) in base.items():
        title, start, end = title_field
        english, translation = _ZONE_TITLES.get(zone_id, (None, None))
        if title == english:
            if zone_id in donor and _CYRILLIC.search(donor[zone_id][0][0]):
                _, ru_start, ru_end = donor[zone_id][0]
                encoded = russian[ru_start:ru_end]
            else:
                encoded = _encode_zone_text(translation)
            result.extend(baseline[copied:start])
            result.extend(encoded)
            copied = end

        for value, start, end in (description, schedule):
            translated = ZONE_TEXTS.get(sha256(value.encode("utf-8")).hexdigest()[:16])
            if translated is not None:
                result.extend(baseline[copied:start])
                result.extend(_encode_zone_text(translated))
                copied = end
    return bytes(result) + baseline[copied:]


def _location_rows(data: bytes, header_size: int, tail_size: int):
    reader = _Reader(data)
    ids = set()
    try:
        for _ in range(reader.count(header_size + 1 + tail_size)):
            header = reader.read(header_size)
            zone_id = _UINT.unpack_from(header)[0]
            if zone_id in ids:
                raise ValueError("неподдерживаемая структура DAT")
            ids.add(zone_id)
            title, raw = reader.string()
            yield header, zone_id, title, raw, reader.read(tail_size)
    except IndexError as exc:
        raise ValueError("файл DAT обрезан") from exc
    reader.finish()


def _translate_location_names(data: bytes, titles: dict[int, tuple[str, str]], header_size: int, tail_size: int) -> bytes:
    result = bytearray(data[:4])
    for header, zone_id, title, raw, tail in _location_rows(data, header_size, tail_size):
        english, russian = titles.get(zone_id, (None, None))
        result.extend(header)
        result.extend(_encode_zone_text(russian) if title == english else raw)
        result.extend(tail)
    return bytes(result) + _FOOTER


def equivalent_zone_rules(baseline: bytes, russian: bytes, table: str) -> bool:
    """Подписанный DAT можно взять целиком, если меняются только текстовые поля."""
    def rules(data: bytes) -> bytes:
        if table == "TimeZoneData_ClassicAden-eu.dat":
            groups = []
            try:
                rows = _zone_text_ranges(data, groups)
            except IndexError as exc:
                raise ValueError("файл TimeZoneData обрезан") from exc
            fields = [field for row in rows.values() for field in row] + groups
            result = bytearray()
            copied = 0
            for _, start, end in fields:
                result.extend(data[copied:start])
                copied = end
            return bytes(result) + data[copied:]
        header, tail = (14, 41) if table == "ZoneName_ClassicAden-eu.dat" else (4, 0)
        return data[:4] + b"".join(h + t for h, _, _, _, t in _location_rows(data, header, tail)) + _FOOTER

    return rules(baseline) == rules(russian)


def translate_map_zone_names(data: bytes) -> bytes:
    """Подписи карты из ZoneName. Координаты, высоты и параметры отображения остаются в записи."""
    return _translate_location_names(data, _MAP_ZONE_TITLES, header_size=14, tail_size=41)


def translate_instance_zone_names(data: bytes) -> bytes:
    """Названия инстансов из InstantZoneData по их ID."""
    return _translate_location_names(data, _INSTANCE_ZONE_TITLES, header_size=4, tail_size=0)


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
