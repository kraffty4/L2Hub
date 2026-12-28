# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Эмблемы кланов и союзов. В High Five над именем видны последние 12 строк DDS."""

import hashlib
import importlib.util
import struct
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("clan_crests", ROOT / "tools" / "clan_crests.py")
crests = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(crests)


class CrestLayout(unittest.TestCase):
    def test_three_bands_and_preview(self):
        # Разные цвета по краям и на каждой полосе выявляют обрезку, растяжение и сдвиг.
        for width, visible in ((16, 16), (32, 24)):
            rows = [[((y + 1) * 16, x // 4 * 32, 248) for x in range(visible)] for y in range(12)]
            data = crests.pack(rows, crests.encode_fit, width, 16)
            old = crests.pack(rows, crests.encode_fit, width, 16, legacy=True)
            original = [r[:visible] for r in crests.decode(old, width, 16)[:12]]
            decoded = crests.decode(data, width, 16)
            self.assertEqual([r[:visible] for r in decoded[4:]], original)
            self.assertTrue(all(any(r[-1]) for r in decoded))
            ally = crests.alliance(data)
            self.assertEqual(len(ally), 192)
            self.assertEqual(struct.unpack_from("<III", ally, 12), (16, 8, 64))
            self.assertEqual(crests.decode(ally, 8, 16), [r[width // 2 - 4:width // 2 + 4] for r in decoded])
            with patch.object(crests, "png") as png:
                crests.sheet(Path("preview.png"), [data], width, 16, visible, 12, columns=1, scale=1)
                self.assertEqual([r[4:-4] for r in png.call_args.args[1][4:-4]], original)

    def test_installed_pool_and_retired_hashes(self):
        for cid, (width, height, visible, _) in crests.CRESTS.items():
            folder = ROOT / "phantoms" / cid / "dist/game/data/ClanCrests"
            retired = set((folder / "retired.txt").read_text(encoding="ascii").splitlines())
            pool = {p.read_bytes() for p in folder.glob("*.dds")}
            self.assertEqual(len(pool), 256, cid)
            for data in pool:
                self.assertEqual(len(data), 384 if cid == "ess_crow" else 256)
                self.assertEqual(struct.unpack_from("<II", data, 12), (height, width))
                self.assertEqual(data[84:88], b"DXT1")
                # Обратный сдвиг трёх рядов блоков в прежнюю раскладку с нулевым низом и правым полем.
                old = bytearray(data[:128]) + bytearray(len(data) - 128)
                stride = 2 * width
                for row in range(3):
                    i = 128 + row * stride
                    old[i:i + 2 * visible] = data[i + stride:i + stride + 2 * visible]
                for blob in (bytes(old), crests.alliance(bytes(old))):
                    self.assertIn(hashlib.sha256(blob).hexdigest(), retired, cid)
                for blob in (data, crests.alliance(data)):
                    self.assertNotIn(hashlib.sha256(blob).hexdigest(), retired, cid)
