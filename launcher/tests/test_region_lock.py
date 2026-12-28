# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч 0795: регион мира трогает мобов, не держа свой монитор. Под ним вожак со свитой и гаснущий регион ловили друг друга насмерть (docs/PHANTOMS.md, «Дедлок регионов»).

Исходники Mobius не в репозитории, поэтому здесь сверяется сам патч: что под монитором, а что после. Прогон настоящего кода в восемь потоков — 2026-12-27:
прежний клинил через десятки операций, новый прошёл 27 миллионов."""
import re
import unittest
from pathlib import Path

PATCHES = Path(__file__).resolve().parents[2] / "patches"
CHRONICLES = ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow")


def after(chronicle):
    """Как станут выглядеть тронутые куски файла."""
    text = (PATCHES / chronicle / "0795-region-touches-mobs-outside-lock.patch").read_text(encoding="utf-8")
    return "\n".join(row[1:] for row in text.split("\n") if row[:1] in (" ", "+") and not row.startswith("+++"))


def held(code, start):
    """Что под первым synchronized (this) после start и что за ним до конца метода."""
    method = code[code.index(start):]
    method = method.split("\n\t}\n")[0]  # конец метода в кусок патча попадает не всегда
    begin = method.index("synchronized (this)")
    end = method.index("\n\t\t}\n", begin)
    return method[begin:end], method[end:]


class RegionLock(unittest.TestCase):
    def test_mobs_are_touched_without_the_monitor(self):
        for chronicle in CHRONICLES:
            with self.subTest(chronicle):
                code = after(chronicle)
                inside, outside = held(code, "public void setActive(boolean value)")
                self.assertIn("_active = value;", inside)
                for touch in ("switchAI(", "teleToLocation(", "getAI("):
                    self.assertNotIn(touch, inside)
                    self.assertIn(touch, outside)
                inside, outside = held(code, "public void addVisibleObject(WorldObject object)")
                self.assertNotIn("startActivation(", inside)
                self.assertIn("startActivation(", outside)
                self.assertNotRegex(code, r"public synchronized void (?:setActive|addVisibleObject)\(")

    def test_a_switch_back_is_noticed(self):
        """Без монитора два обхода идут навстречу: флаг виден всем потокам, обход обрывается, последний доводит мобов."""
        for chronicle in CHRONICLES:
            with self.subTest(chronicle):
                code = after(chronicle)
                self.assertIn("private volatile boolean _active", code)
                self.assertEqual(len(re.findall(r"if \(_active != isOn\)", code)), 2)
                self.assertRegex(code, r"if \(_active != value\)\s*\{[^}]*switchAI\(!value\);")


if __name__ == "__main__":
    unittest.main()
