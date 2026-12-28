# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Карточка класса не должна быть медленнее прежнего поведения: сколько обычных мобов в минуту пешка убивает с ней и без неё на настоящем сервере.

2026-12-28 живой мир показал, что Bounty Hunter, Warlord и лучники с карточками проигрывают себе прежним, а стенд из заглушек этого не видел: там не было ни цены спойла, ни маны, которая простаивает.
"""
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import tempfile
import unittest

import live_stand as stand

HERE = Path(__file__).resolve().parent
JAVA = Path(os.environ.get("JAVA_HOME", stand.ROOT / "runtime/jdk-27")) / "bin"
# Кинжалы, стрелки, копейщик, рыцари, маги и охотник за наградами: у кого карточка хоть раз проигрывала.
CLASSES = "3,5,6,8,9,12,20,23,24,27,33,36,55,130"


@unittest.skipUnless(stand.ready(), "нет сборки High Five с исходниками")
@unittest.skipUnless((JAVA / "javac.exe").exists() or (JAVA / "javac").exists(), "нет JDK")
class CardPaceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        cls.addClassCleanup(tmp.cleanup)
        cls.out = Path(tmp.name)
        code, errors = stand.build(cls.out, [HERE / "StanceCircle.java", HERE / "CardPace.java", HERE / "OrcMage.java"], JAVA)
        if code:
            raise AssertionError(errors[-6000:])

    def test_corpses_are_swept(self):
        """Свип, нажатый посреди замаха, ждёт его конца, а автобой за это время уводил гнома к живому мобу: каждый двадцатый труп так и исчезал со спойлом внутри."""
        done = stand.play(self.out, "CardPace", ["54", "30", "20", "14", "solo", "-"], JAVA)
        found = re.search(r"пропало (\d+) → (\d+)", done.stdout)
        self.assertTrue(found, (done.stdout + done.stderr)[-6000:])
        self.assertLessEqual(int(found[1]) + int(found[2]), 3, done.stdout)

    def test_orc_mage(self):
        """Орк-мистик и шаман: заклинания в очереди у того, кто бьёт рукой, Soul Cry, оба вида зарядов, лечение с моба, мана с ударов."""
        for args in (("49", "10", "2368,425,461", "-"), ("49", "17", "255,425,461", "-"), ("50", "25", "166,47,58,59", "stun"), ("50", "32", "5285,47,58,59", "-")):
            with self.subTest(args):
                done = stand.play(self.out, "OrcMage", args, JAVA)
                self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-6000:])

    def test_orc_mage_pace(self):
        """Без карточки он до 20-го почти не жил: на 15-м минута смерти на полминуты боя. Смерти за один бой гуляют (19–35 против 56–73), поэтому считаем три боя вместе."""
        with ThreadPoolExecutor(3) as pool:
            runs = [run.result() for run in [pool.submit(stand.play, self.out, "CardPace", ["49", "15", "12", "14", "solo", "-"], JAVA) for _ in range(3)]]
        bare = carded = 0
        for done in runs:
            found = re.search(r"без карточки (\d+[.,]\d+), с карточкой (\d+[.,]\d+).*смертей (\d+) → (\d+)", done.stdout)
            self.assertTrue(found, (done.stdout + done.stderr)[-6000:])
            before, after = (float(found[i].replace(",", ".")) for i in (1, 2))
            self.assertGreater(after, before * 2, done.stdout)
            bare, carded = bare + int(found[3]), carded + int(found[4])
        self.assertLess(carded * 1.5, bare, "\n".join(done.stdout for done in runs))

    def test_no_slower_than_without_a_card(self):
        """Один и вдвоём в пати. Замер гуляет на четыре процента, поэтому граница — минус двенадцать."""
        with ThreadPoolExecutor(2) as pool:
            runs = {mode: pool.submit(stand.play, self.out, "CardPace", [CLASSES, "69", "12", "14", mode, "-"], JAVA) for mode in ("solo", "pair")}
        for mode, run in runs.items():
            done = run.result()
            with self.subTest(mode):
                self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-9000:])
                self.assertEqual(done.stdout.count("класс "), len(CLASSES.split(",")))


if __name__ == "__main__":
    unittest.main()
