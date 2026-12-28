# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запас расходников призывных помощников (PersonalCompanion*Stock): ключи — в общем ini модуля, а не в патчах хроник; настройка игрока после пересборки на месте."""
import re
import unittest
from pathlib import Path

from l2hub import configs

ROOT = Path(__file__).resolve().parents[2]
PARTY = ROOT / "phantoms/core/dist/game/config/Custom/PhantomParty.ini"
KEYS = {"PersonalCompanionPotionStock": "10", "PersonalCompanionSpiritOreStock": "100", "PersonalCompanionHolyWaterStock": "10"}


def values(data: bytes) -> dict[str, list[str]]:
    text = data.decode("utf-8")
    return {key: re.findall(rf"^{key} = (.*)$", text, re.M) for key in KEYS}


class CompanionStockTest(unittest.TestCase):
    def test_one_place(self):
        self.assertEqual(values(PARTY.read_bytes()), {key: [value] for key, value in KEYS.items()})
        java = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PersonalCompanions.java").read_text(encoding="utf-8")
        for key, value in KEYS.items():
            self.assertIn(f'C.getInt("{key}",{value})', java)
            self.assertEqual([f.name for f in (ROOT / "patches").glob("*/*.patch") if key.encode() in f.read_bytes()], [], "второй раз ключ добавил бы патч")

    def test_player_values_survive_the_update(self):
        new = PARTY.read_bytes()
        head = new[:new.index("\n# Запас расходников призывных".encode())]
        # High Five и Interlude получали те же строки патчем, Эпилог — под английским заголовком, Classic и Essence — не получали.
        epilogue = head + b"\n# Epilogue native gameplay options.\n" + b"".join(f"{k} = {v}\n".encode() for k, v in KEYS.items())
        for name, base in (("High Five", new), ("Epilogue", epilogue)):
            cur = base.replace(b"PotionStock = 10", b"PotionStock = 55").replace(b"SpiritOreStock = 100", b"SpiritOreStock = 7")
            for known in (base, None):
                merged, _ = configs.merge_ini(cur, new, known)
                self.assertEqual(values(merged), {"PersonalCompanionPotionStock": ["55"], "PersonalCompanionSpiritOreStock": ["7"], "PersonalCompanionHolyWaterStock": ["10"]}, name)
        cur = head.replace(b"PhantomOverhearChance = 25", b"PhantomOverhearChance = 5")
        merged, _ = configs.merge_ini(cur, new, head)
        self.assertEqual(values(merged), {key: [value] for key, value in KEYS.items()})
        self.assertIn(b"PhantomOverhearChance = 5\n", merged)


if __name__ == "__main__":
    unittest.main()