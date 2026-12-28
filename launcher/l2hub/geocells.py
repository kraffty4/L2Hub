# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Регион Mobius .l2j. Нумерация блока и клетки с нуля, сначала X, затем Y.

Полная проверка структуры при чтении. Файл на диске не меняем, в том числе
когда у набора и оригинала общие жёсткие ссылки. Для записи выдаём новые байты.
"""
from array import array
from dataclasses import dataclass
from pathlib import Path
import struct

BLOCKS = 256 * 256
CELLS = 8 * 8
# MultilayerBlock проверяет именно 1..125 слоёв в каждой клетке.
MAX_LAYERS = 125
# У H5 самый большой штатный регион около 11 МиБ. Файл проверяем до выделения памяти.
MAX_SIZE = 64 * 1024 * 1024
SHORT = struct.Struct("<h")


@dataclass(frozen=True)
class Change:
    block: int
    cell: int
    layer: int
    before: tuple[int, int]  # высота, NSWE
    after: tuple[int, int]


def _pack(height: int, mask: int) -> bytes:
    if type(height) is not int or not -16384 <= height <= 16376 or height % 8:
        raise ValueError("Высота слоя должна быть кратна 8 и находиться в пределах −16384…16376.")
    if type(mask) is not int or not 0 <= mask <= 15:
        raise ValueError("Маска NSWE должна быть целым числом от 0 до 15.")
    return SHORT.pack((height * 2) | mask)


def _decode(data: bytes, pos: int) -> tuple[int, int]:
    value = SHORT.unpack_from(data, pos)[0]
    return (value & ~15) >> 1, value & 15


class Region:
    def __init__(self, data: bytes):
        self.data = data
        self.offsets = array("I")
        cursor = 0
        size = len(data)
        if not BLOCKS * 3 <= size <= MAX_SIZE:
            raise ValueError(f"Неверный размер региона Mobius .l2j ({size} байт).")
        for block in range(BLOCKS):
            self.offsets.append(cursor)
            if cursor >= size:
                raise ValueError(f"Нет данных блока {block}.")
            kind = data[cursor]
            cursor += 1
            if kind == 0:
                cursor += 2
            elif kind == 1:
                cursor += CELLS * 2
            elif kind == 2:
                for cell in range(CELLS):
                    if cursor >= size:
                        raise ValueError(f"Нет данных клетки {cell} блока {block}.")
                    layers = data[cursor]
                    if not 1 <= layers <= MAX_LAYERS:
                        raise ValueError(f"Блок {block}, клетка {cell}. Недопустимое число слоёв {layers}.")
                    cursor += 1 + 2 * layers
            else:
                raise ValueError(f"Неизвестный тип блока {kind} в позиции {block}. Нужен формат Mobius .l2j.")
        if cursor != size:
            raise ValueError(f"Длина данных региона не совпадает с разметкой блоков ({size} вместо {cursor}).")
        self.offsets.append(cursor)

    @classmethod
    def read(cls, path: Path) -> "Region":
        size = path.stat().st_size
        if size > MAX_SIZE:
            raise ValueError("Размер региона превышает предел чтения 64 МиБ.")
        with path.open("rb") as stream:
            data = stream.read(size + 1)
        if len(data) != size:
            raise ValueError("Размер региона изменился при чтении.")
        return cls(data)

    def _locate(self, block: int, cell: int) -> tuple[int, int, int]:
        if not (0 <= block < BLOCKS and 0 <= cell < CELLS):
            raise ValueError("Блок или клетка вне региона.")
        pos = self.offsets[block]
        kind = self.data[pos]
        if kind == 0:
            return kind, pos + 1, 1
        if kind == 1:
            return kind, pos + 1 + 2 * cell, 1
        pos += 1
        for _ in range(cell):
            pos += 1 + 2 * self.data[pos]
        return kind, pos + 1, self.data[pos]

    def cell(self, gx: int, gy: int, z: int) -> tuple[int, int]:
        """Ближайший слой по z. Координаты заданы в клетках, как у town_npcs."""
        block = (gx // 8 % 256) * 256 + gy // 8 % 256
        kind, pos, count = self._locate(block, (gx % 8) * 8 + gy % 8)
        if kind == 0:
            return SHORT.unpack_from(self.data, pos)[0], 15
        best = _decode(self.data, pos)
        for index in range(1, count):
            candidate = _decode(self.data, pos + 2 * index)
            if abs(candidate[0] - z) < abs(best[0] - z):
                best = candidate
        return best

    def encode(self, changes: tuple[Change, ...] = ()) -> bytes:
        """Правки привязаны к исходной версии слоя. Отказ при любом несовпадении."""
        edits = {}
        seen = set()
        for item in changes:
            key = item.block, item.cell, item.layer
            if any(type(n) is not int for n in key) or key in seen:
                raise ValueError("Повторная или неверная адресация слоя.")
            seen.add(key)
            kind, pos, count = self._locate(item.block, item.cell)
            if not 0 <= item.layer < count:
                raise ValueError(f"Нет слоя {item.layer} в блоке {item.block}, клетке {item.cell}.")
            pos += 2 * item.layer
            actual = (SHORT.unpack_from(self.data, pos)[0], 15) if kind == 0 else _decode(self.data, pos)
            if item.before != actual:
                raise ValueError(f"Исходный слой {key} изменился. Правка не применена.")
            if item.after == actual:
                continue
            if kind == 0 and (actual[0] % 8 or not -16384 <= actual[0] <= 16376):
                raise ValueError(f"Плоский блок {item.block}, исходная высота {actual[0]}. "
                                 "Для изменения одной клетки нужна высота, кратная 8 в диапазоне −16384…16376. "
                                 "Соседние клетки не округляем.")
            new = _pack(*item.after)
            start = self.offsets[item.block]
            if item.block not in edits:
                if kind == 0:
                    # В плоском блоке все 64 клетки общие. Меняем только одну.
                    edits[item.block] = bytearray(b"\x01" + _pack(*actual) * CELLS)
                else:
                    edits[item.block] = bytearray(self.data[start:self.offsets[item.block + 1]])
            rel = 1 + 2 * item.cell if kind == 0 else pos - start
            edits[item.block][rel:rel + 2] = new
        chunks = []
        previous = 0
        for block in sorted(edits):
            chunks.extend((self.data[previous:self.offsets[block]], edits[block]))
            previous = self.offsets[block + 1]
        chunks.append(self.data[previous:])
        return b"".join(chunks)
