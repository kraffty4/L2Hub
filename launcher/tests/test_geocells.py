# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Граничные случаи формата Mobius. Искусственные карты, без клиента."""
import struct
import unittest
from l2hub.geocells import BLOCKS, Change, Region

FLAT = b"\0" + struct.pack("<h", -800)
EMPTY = FLAT * BLOCKS


def layer(h, mask):
    return struct.pack("<h", h * 2 + mask)


class TestCells(unittest.TestCase):
    def test_roundtrip_and_mixed(self):
        multi = b"\2" + b"\2" + layer(48, 2) + layer(-48, 15) + (b"\1" + layer(8, 12)) * 63
        complete = b"\1" + layer(8, 15) * 63 + layer(-16384, 9)
        raw = multi + complete + EMPTY[6:]
        region = Region(raw)
        self.assertEqual(region.encode(), raw)
        self.assertEqual(region.cell(0, 0, 0), (48, 2))
        self.assertEqual(region.cell(0, 0, -49), (-48, 15))
        self.assertEqual(region.cell(7, 15, 0), (-16384, 9))
        changed = Region(region.encode((
            Change(1, 63, 0, (-16384, 9), (16376, 0)),
            Change(0, 0, 1, (-48, 15), (-56, 7)),
        )))
        self.assertEqual(changed.cell(0, 0, -49), (-56, 7))
        self.assertEqual(changed.cell(0, 0, 48), (48, 2))
        self.assertEqual(changed.cell(7, 15, 0), (16376, 0))
        self.assertEqual(changed.cell(7, 14, 0), (8, 15))
        self.assertEqual(region.data, raw)

    def test_flat_promoted_once(self):
        data = Region(EMPTY).encode((
            Change(0, 0, 0, (-800, 15), (-792, 8)),
            Change(0, 1, 0, (-800, 15), (-800, 0)),
            Change(BLOCKS - 1, 63, 0, (-800, 15), (0, 1)),
        ))
        self.assertEqual(len(data), len(EMPTY) + 2 * 126)
        r = Region(data)
        self.assertEqual(r.cell(0, 0, 0), (-792, 8))
        self.assertEqual(r.cell(0, 1, 0), (-800, 0))
        self.assertEqual(r.cell(1, 0, 0), (-800, 15))
        self.assertEqual(r.cell(2047, 2047, 0), (0, 1))

    def test_unaligned_flat_keeps_neighbours(self):
        raw = b"\0" + struct.pack("<h", -803) + EMPTY[3:]
        r = Region(raw)
        self.assertEqual(r.encode(), raw)
        with self.assertRaisesRegex(ValueError, "Плоский блок 0, исходная высота -803"):
            r.encode((Change(0, 1, 0, (-803, 15), (-803, 0)),))
        self.assertEqual(r.cell(0, 2, -803), (-803, 15))

    def test_invalid_files(self):
        for raw in (b"", EMPTY[:-1], EMPTY+b"\0", b"\3"+EMPTY, b"\2\0"+EMPTY,
                    b"\2\x7e"+EMPTY, EMPTY[:-3]+b"\1\0\0", EMPTY[:-3]+b"\2\1\0"):
            with self.assertRaises(ValueError):
                Region(raw)

    def test_reject_bad_recipe(self):
        r = Region(EMPTY)
        a = Change(0, 1, 0, (-800, 15), (-792, 0))
        for changes in ((a,a), (Change(0,1,0,(0,15),(0,0)),),
                        (Change(-1,1,0,(-800,15),(0,0)),), (Change(0,64,0,(-800,15),(0,0)),),
                        (Change(0,1,1,(-800,15),(0,0)),), (Change(0,1,0,(-800,15),(0,16)),),
                        (Change(0,1,0,(-800,15),(1,0)),)):
            with self.assertRaises(ValueError):
                r.encode(changes)
        self.assertEqual(r.encode(),EMPTY)
