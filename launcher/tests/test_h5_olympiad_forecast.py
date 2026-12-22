"""Снимок трёх очередей Олимпиады High Five и отображение в обзоре мира."""
import shutil
import subprocess
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]


class OlympiadForecastTest(unittest.TestCase):
    def test_three_separate_queues(self):
        code = (ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/mechanics/olympiad/L2HubOlympiadForecast.java").read_text(encoding="utf8")
        run_java(self, MODEL + code[code.index("public final class"):].replace("public final class", "final class"))

    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node")
    def test_registration_and_freshness(self):
        js = (ROOT / "launcher/l2hub/ui/world.js").read_text(encoding="utf8")
        fn = js[js.index("  function olympiadForecast("):js.index("  function worldNowCard(")]
        result = subprocess.run(["node", "-"], input=fn + CHECK, capture_output=True, timeout=20, encoding="utf8")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("running() ? olympiadForecast(wn.h5Olympiad", js)


MODEL = r"""
import java.util.logging.Logger;
class Check {
 public static void main(String[] args) {
    assert L2HubOlympiadForecast.snapshot().equals("null");
    OlympiadConfig.OLYMPIAD_ENABLED=true;
    String json=L2HubOlympiadForecast.snapshot();
    assert json.contains("\"open\":[3,5]") && json.contains("\"classed\":[4,6]") && json.contains("\"teams\":[2,2]");
    assert json.contains("\"active\":true");
    long observed=value(json,"observed");
    assert value(json,"start")==observed-3600000;
    assert value(json,"close")==observed+3000000;
    assert value(json,"end")==observed+3600000;
    Olympiad.remain=9000000; Olympiad.active=false;
    json=L2HubOlympiadForecast.snapshot();
    assert json.contains("\"active\":false") && value(json,"start")==value(json,"observed")+1800000;
    Olympiad.cycle=1500000;
    assert L2HubOlympiadForecast.snapshot().equals("null");
    Olympiad.cycle=36000000; Olympiad.validation=true;
    assert L2HubOlympiadForecast.snapshot().equals("null");
    Olympiad.validation=false; Olympiad.remain=-1;
    assert L2HubOlympiadForecast.snapshot().equals("null");
 }
 static long value(String json,String key){
    var m=Pattern.compile("\""+key+"\":([0-9]+)").matcher(json);
    assert m.find();
    return Long.parseLong(m.group(1));
 }
}
class OlympiadConfig {
 static boolean OLYMPIAD_ENABLED;
 static long OLYMPIAD_CPERIOD=7200000;
 static int OLYMPIAD_NONCLASSED=5, OLYMPIAD_CLASSED=6, OLYMPIAD_TEAMS=2;
}
class Olympiad {
 static long remain=3600000,cycle=36000000;
 static boolean active=true,validation=false;
 static Olympiad getInstance(){assert OlympiadConfig.OLYMPIAD_ENABLED;return new Olympiad();}
 long getMillisToCompEnd(){return remain;}
 long getMillisToOlympiadEnd(){return cycle;}
 boolean isOlympiadEnd(){return validation;}
 boolean inCompPeriod(){return active;}
}
class OlympiadManager {
 static OlympiadManager getInstance(){return new OlympiadManager();}
 Map<Integer,List<Integer>> getRegisteredClassBased(){return Map.of(1,List.of(1,2,3),2,List.of(4,5,6,7));}
 List<Integer> getRegisteredNonClassBased(){return List.of(8,9,10);}
 List<List<Integer>> getRegisteredTeamsBased(){return List.of(List.of(11,12,13),List.of(14,15,16));}
}
"""

CHECK = r"""
const assert=require('node:assert/strict'), hhmmDay=String, esc=String, now=1700000000000;
const f={observed:now,active:true,start:now-3600000,close:now+60000,end:now+660000,open:[4,5],classed:[1,5],teams:[2,2]};
const html=olympiadForecast(f,now);
for(const key of ['Идёт регистрация','4 / 5','не хватает 1','не хватает 4','2 / 2','порог набран'])assert.ok(html.includes(key));
assert.ok(olympiadForecast(f,f.close+1).includes('Регистрация закрыта'));
assert.equal(olympiadForecast(f,now+100001),'');
assert.equal(olympiadForecast(f,now-10000),'');
assert.equal(olympiadForecast(null,now),'');
assert.equal(olympiadForecast({...f,end:now},now),'');
assert.ok(!olympiadForecast({...f,open:['<img>',2]},now).includes('<img>'));
const early=olympiadForecast({...f,active:false,start:now+30000},now);
assert.ok(early.includes('Ближайшая регистрация') && !early.includes('порог набран'));
assert.ok(olympiadForecast({...f,active:false},now).includes('Ждём подтверждения старта'));
// Порог ниже 2 после ручной правки ini: очереди видны, порог — 2, как подбор пар Mobius.
const low=olympiadForecast({...f,open:[1,1],classed:[0,0],teams:[3,1]},now);
for(const key of ['1 / 2','0 / 2','3 / 2','не хватает 1','не хватает 2','порог набран'])assert.ok(low.includes(key),key);
assert.ok(!olympiadForecast({...f,open:[1,-1]},now).includes('Внеклассовые бои'));
"""
