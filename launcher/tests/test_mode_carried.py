# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Новый ключ конфига берёт значение действующего режима, даже когда режимов два: x10 вместе с «Живым сервером» — пара,
которую программа сама предлагает. До 1.8.13 при двух режимах ключ вставал с умолчанием сборки, и магазин за коины в x10 дорожал."""
import unittest
from unittest import mock

from l2hub import catalog, modes


class ModeCarried(unittest.TestCase):
    def carried(self, *active: str) -> dict:
        p = catalog.profile("ct26_highfive")
        rows = [{"id": m["id"], "active": m["id"] in active} for m in modes.table()["modes"]]
        with mock.patch.object(modes, "supported", return_value=None), mock.patch.object(modes, "switches", return_value=[]), \
                mock.patch.object(modes, "mode_list", return_value=(rows, {})):
            return modes.carried(p)

    def test_two_modes_add_up(self):
        price, x10, live = ("L2HubX10.ini", "CoinShopFairPrice"), self.carried("x10"), self.carried("live")
        self.assertEqual(x10[price], "False")
        self.assertNotIn(price, live)
        both = self.carried("x10", "live")
        self.assertEqual(both, {**x10, **live}, "режимы ни о чём не спорят")
        self.assertEqual(self.carried(), {}, "свои настройки — решает сборка")

    def test_argument_is_left_to_the_build(self):
        hard, x10 = self.carried("hardcore"), self.carried("x10")
        both = self.carried("hardcore", "x10")
        self.assertEqual(set(both), {k for k in {**hard, **x10} if hard.get(k, x10.get(k)) == x10.get(k, hard.get(k))})
        self.assertNotIn(("L2HubX10.ini", "CoinShopFairPrice"), both)


if __name__ == "__main__":
    unittest.main()
