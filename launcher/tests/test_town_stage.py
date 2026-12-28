# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Горожане по возрасту мира (docs/PHANTOMS.md, 4.247): фейк и его лавка появляются, когда до них доросли жители."""
import re
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]
CHRONICLES = ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow")


class TownStageTest(unittest.TestCase):
    def test_rule(self):
        src = source("TownStage")
        code = "".join(method("TownStage", name) + "\n" for name in ("static boolean grown(", "static int trade(", "static int top("))
        fields = "\n".join(line for line in src.splitlines() if re.search(r"static final (int TOP|long ALONE|Pattern GRADE)", line))
        run_java(self, "import java.util.regex.*;\n" + MODEL.replace("/*code*/", fields + "\n" + code))

    def test_signs(self):
        """Каждая вывеска с грейдом читается: новая формулировка без грейда открыла бы лавку в первый день."""
        signs = set()
        for cid in CHRONICLES:
            text = (ROOT / "patches" / cid / "0031-town-fakes.patch").read_text(encoding="utf-8")
            signs |= set(re.findall(r' store="([^"]+)"', text))
        self.assertGreater(len(signs), 30)
        pattern = re.compile(re.search(r'Pattern\.compile\("(.+)"\)', source("TownStage")).group(1).replace("\\\\", "\\"))
        plain = {s for s in signs if not pattern.search(s)}
        self.assertEqual({s for s in plain if not re.fullmatch(r"(WTB [A-Z][a-z]+( [A-Z][a-z]+)*|Craft Cokes/Asofe|Craft mats 100%|WTS dyes|WTS recipes 60%)", s)}, set())

    def test_every_chronicle_asks(self):
        for cid in CHRONICLES:
            glue = (ROOT / "phantoms" / cid / "glue.patch").read_text(encoding="utf-8")
            self.assertEqual(glue.count("PhantomTownStage.ripe(fake.npcId) ? fake.spots.get(phase(time - fake.shift)) : null;"), 1, cid)

    def test_store_is_empty_until_then(self):
        refresh = method("Stores", "synchronized void refresh(")
        self.assertLess(refresh.index("PhantomTownStage.ripe(npcId)"), refresh.index("create(itemId)"))


MODEL = r"""
class Check {
    /*code*/
    public static void main(String[] args) {
        // Вывеска: грейд носят с этого уровня.
        assert trade("WTS cheap A weapons")==61 && trade("WTS EWA EAA")==61 && trade("WTS S mats")==76 && trade("Craft BSS C")==40;
        assert trade("WTS SS D / BSS D")==20 && trade("WTS S84 armor")==84 && trade("WTS EWB, S80")==80;
        assert trade("WTB Stem")==0 && trade("WTS recipes 60%")==0 && trade("Craft Cokes/Asofe")==0 && trade("")==0 && trade(null)==0;
        // Десяток сильнейших: одиночка 80-го среди новичков ничего не открывает.
        var levels = new ArrayList<Integer>();
        for (int i=0;i<200;i++) levels.add(1+i%3);
        assert top(levels,1200)==3;
        levels.add(80);
        assert top(levels,1200)==10;
        for (int i=0;i<9;i++) levels.add(62);
        assert top(levels,1200)==63;
        // Перезапуск: первым вошёл одиночка 60-го, остальные ещё грузятся. Маленький мир из двух пешек меряем по двум.
        assert top(List.of(60),1200)==0 && top(List.of(60,20,20),50)==0 && top(List.of(5,7),2)==6 && top(List.of(),0)==0;
        // Первый день: чародей 63-го с оружием A ждёт, новичок выходит.
        long hour=3600000;
        assert !grown(63,3,hour) && grown(3,3,hour) && !grown(4,3,hour) && grown(63,63,0);
        // Охотников ещё не видели: ждём десять минут, потом мир считается безлюдным и показывает всех.
        assert !grown(1,0,60000) && !grown(1,0,599999) && grown(85,0,600000);
    }
}
"""

if __name__ == "__main__":
    unittest.main()
