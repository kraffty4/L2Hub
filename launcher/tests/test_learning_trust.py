# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Вес проверенных советов в подсказке стратегу."""
import unittest

from l2hub import brain


class LearningTrustTest(unittest.TestCase):
    def test_legacy(self):
        advice = {"spot": "A", "rating": 1, "people": 2}
        self.assertEqual(brain.advice_words({"learning": {"advice": [advice]}}),
                         "Живые игроки говорили тебе о местах: A — советуют (2 чел.). Это мнение, а не факт: сверяй со своим опытом.")

    def test_weights(self):
        advice = [{"spot": "A", "rating": -1, "people": 1, "trust": 0.30},
                  {"spot": "B", "rating": 1, "people": 1, "trust": 0.10}]
        words = brain.advice_words({"learning": {"advice": advice}})
        self.assertIn("A — не советуют (один человек), вес совета 30%", words)
        self.assertIn("B — советуют (один человек), вес совета 10%", words)
