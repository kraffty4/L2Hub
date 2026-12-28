# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Боевая стойка и герой под ИИ на настоящем сервере: свои Player, Transform, Inventory, мобы, автобой и такт пешки, время виртуальное.

Стойки трижды ломались там, куда не доставал стенд из заглушек. Здесь рыцарь и лекарь проходят весь круг: подход, вход и смена оружия, бои, мало HP, мало маны, выход, отдых, снова вход.
"""
import os
from pathlib import Path
import tempfile
import unittest

import live_stand as stand

HERE = Path(__file__).resolve().parent
JAVA = Path(os.environ.get("JAVA_HOME", stand.ROOT / "runtime/jdk-27")) / "bin"
PLATE = "2500,641,365,388,512,2472,563,862,862,893,893,924"
ROBE = "5598,2407,512,5767,5779,862,862,893,893,924"


@unittest.skipUnless(stand.ready(), "нет сборки High Five с исходниками")
@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class StanceCircleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.out = Path(cls.tmp.name)
        code, errors = stand.build(cls.out, [HERE / "StanceCircle.java", HERE / "HeroScenes.java"], JAVA)
        if code:
            raise AssertionError(errors[-6000:])

    def circle(self, class_id, minutes, wear, bag, *keys):
        """Проверки — в StanceCircle.java. Код 1: стойка сорвалась, вошёл без повода, меч и щит не вернулись."""
        done = stand.play(self.out, "StanceCircle", [str(class_id), "76", str(minutes), wear, bag], JAVA, keys)
        self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-7000:])
        self.assertIn("итог: ", done.stdout)

    def test_paladin(self):
        self.circle(5, 10, PLATE, "7884:1,1466:5000,1467:5000")

    def test_shillien_knight(self):
        """Второе оружие — парные мечи, а между ударами рыцарь ещё и колдует."""
        self.circle(33, 10, PLATE, "5233:1,1466:5000,1467:5000")

    def test_bishop(self):
        self.circle(16, 10, ROBE, "3951:5000,1467:3000")

    def test_bishop_waits_for_far_life(self):
        """Рядом никого, а далёкая жизнь его ещё не берёт: ждать её без стойки лекарю нечем."""
        self.circle(16, 4, ROBE, "3951:5000,1467:3000", "-Dfar=true")

    def test_hero(self):
        """Пустая рука, темп лекаря, Relax и смерть под Noblesse Blessing: что герой получает назад."""
        done = stand.play(self.out, "HeroScenes", [], JAVA)
        self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-5000:])
        self.assertIn("сцены сыграны", done.stdout)


if __name__ == "__main__":
    unittest.main()
