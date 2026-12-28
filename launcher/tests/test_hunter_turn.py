# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Поворот на маршруте к споту. Реальный walkStep и подставные геодата и игрок."""
from pathlib import Path
import subprocess
import tempfile
import unittest

if __package__:
    from .test_clan_recruit_result import java_command
    from .test_hunter_path_states import stand
else:
    from test_clan_recruit_result import java_command
    from test_hunter_path_states import stand


def program():
    source = stand()
    start = source.index("    public static void main(")
    end = source.index("\n}", start)
    return ((source[:start] + CASES + source[end:])
            .replace("void setIntentionMoveTo(Location l){moves++;}", "Location goal; void setIntentionMoveTo(Location l){goal=l;}")
            .replace("return !GeoEngine.wall", "Check.checks++; Check.line=points; return !GeoEngine.wall"))


CASES = """
    static int checks;
    static int[] line;

    public static void main(String[] args) {
        var h = new Hunter();
        var p = new Player();
        var bend = new Location(150,0,0);
        var next = new Location(700,100,32);
        h.walkRoute = List.of(bend,next);
        h.walkLastDistance = 500;
        p.moving = true;
        GeoEngine.wallX = 400;
        PhantomHuntersConfig.HUNTER_PATH_STATES = true;

        // До радиуса поворота геодату не спрашиваем.
        p.x = -1;
        walkStep(h,p,h.spot,2001);
        assert h.walkRouteIndex==0 && p.goal==null && checks==0;
        // На границе радиуса закрытая прямая. Не прерываем бег к повороту.
        p.x = 0;
        walkStep(h,p,h.spot,2000);
        assert checks==1 && Arrays.equals(line,new int[]{0,0,0,700,100,32,0});
        assert h.walkRouteIndex==0 && p.goal==null && h.walkLastDistance==500 && h.walkRetryAt==0;
        // Остановился раньше, но продвинулся. Повторяем старую цель.
        p.moving = false;
        p.x = 30;
        walkStep(h,p,h.spot,1970);
        assert p.goal==bend && h.walkLastDistance==120 && h.walkRouteIndex==0;
        // Снова встал, прогресса нет. Штатное ожидание перед пересчётом.
        p.goal = null;
        walkStep(h,p,h.spot,1970);
        assert h.walkRetryAt>0 && h.walkRouteIndex==0 && p.goal==null;
        // С другой позиции прямая открылась, переходим сразу.
        h.walkRetryAt = 0;
        p.x = 130;
        GeoEngine.wallX = Integer.MAX_VALUE;
        walkStep(h,p,h.spot,1870);
        assert line[0]==130 && p.goal==next && h.walkRouteIndex==1 && h.walkLastDistance==570;
        // Последняя точка завершает маршрут без лишней проверки.
        int before = checks;
        p.x = 700;
        walkStep(h,p,h.spot,1300);
        assert h.walkRoute==null && checks==before;

        // С выключенным ключом срезаем даже при закрытой прямой, как раньше.
        PhantomHuntersConfig.HUNTER_PATH_STATES = false;
        GeoEngine.wallX = 400;
        h.walkRoute = List.of(bend,next);
        h.walkRouteIndex = 0;
        p.goal = null;
        p.x = 0;
        walkStep(h,p,h.spot,2000);
        assert p.goal==next && h.walkRouteIndex==1 && checks==before;
    }
"""


class HunterTurnTest(unittest.TestCase):
    def test_corner(self):
        java = java_command()
        if not java:
            self.skipTest("Нужен JDK 17+")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_bytes(program().encode())
            result = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
        self.assertEqual(result.returncode, 0, (result.stdout + result.stderr).decode("utf8", "replace"))
