# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Свои места и имя патилидера (docs/PHANTOMS.md, 4.236)."""
import json
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source

ROOT = Path(__file__).resolve().parents[2]


class PackFame(unittest.TestCase):
    def test_name(self):
        """Удачи зовут, вайпы отпугивают, старое забывается; о новичке не знают ничего. Чужая запись в базе не роняет."""
        text = source("PackFame")
        start = text.index("\trecord Fame(")
        run_java(self, "public class Check{private static final int REMEMBERED = 12;" + text[start:text.index("\n\t}", start) + 3] + """
static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
public static void main(String[] a){Fame f=Fame.parse("");check(f.pull()==1,"новичок");for(int i=0;i<200;i++){Fame was=f;f=f.after(true);check(f.pull()>1&&f.pull()<=1.5&&f.good()+f.bad()<=12,"удача: "+f);}
double best=f.pull();for(int i=0;i<4;i++)f=f.after(false);check(f.pull()<best,"вайпы видны");for(int i=0;i<200;i++)f=f.after(false);check(f.pull()>=0.5&&f.pull()<0.7,"зовёт, но редко идут: "+f);for(int i=0;i<12;i++)f=f.after(true);check(f.pull()>1,"имя можно вернуть: "+f);
check(Fame.parse(f.text()).equals(f),"запись");for(String s:new String[]{null,"","1","a;b","-5;2","1;2;3"})check(Fame.parse(s).pull()>0,"чужое: "+s);}}""")

    def test_wiring(self):
        join = method("HunterParty", "boolean wouldJoin(")
        self.assertIn("* PhantomPackFame.pull(leader)", join)
        self.assertLess(join.index("stateRefusal(leader, other, now) != null"), join.index("PhantomPackFame.pull("))
        ends = method("HunterParty", "private void disband(")
        self.assertLess(ends.index("group.pack && leader.isDead()"), ends.index('group.pack && "время вышло".equals(reason)'))
        died = method("HunterManager", "private void died(")
        self.assertLess(died.index("PhantomHunterParty.getInstance().fell(player, now);"), died.index("hunter.deadSince = 0;\n\t\thunter.spot = null;"))
        place = method("HunterManager", "private HuntSpot packSpot(")
        self.assertIn("filter(places::contains)", place)
        self.assertLess(place.index("places.isEmpty()"), place.index("PhantomPackFame.enabled()"))
        for head in ("static double pull(", "static void ended("):
            self.assertIn("enabled()", method("PackFame", head), head)
        self.assertIn("own(name, fitting, FAVOURITES)", method("Regulars", "private static HuntSpot favourite("))

    def test_what_counts_as_a_wipe(self):
        """Убил игрок — не вайп; пачка с живым ждала реса и не дождалась — вайп, и ровно один."""
        run_java(self, """import java.util.*;import java.util.concurrent.*;
class Player{String name="a";int id=1;int getObjectId(){return id;}String getName(){return name;}}class PhantomPackFame{static List<Boolean> all=new ArrayList<>();static void ended(Player p,boolean won){all.add(won);}}
class PhantomHunterManager{static class Hunter{long slainAt,deadSince;}static final long SLAIN_TIME=10000;static PhantomHunterManager one=new PhantomHunterManager();static PhantomHunterManager getInstance(){return one;}Map<String,Hunter> _hunters=new HashMap<>();""" + method("HunterManager", "boolean slainByPlayer(") + """}
public class Check{static class Group{boolean pack=true,judged;}final Map<Integer,Group> _groups=new ConcurrentHashMap<>();""" + method("HunterParty", "void fell(Player leader, long now)") + method("HunterParty", "private static void fell(") + """
public static void main(String[] a){var h=new PhantomHunterManager.Hunter();PhantomHunterManager.one._hunters.put("a",h);Player p=new Player();Check c=new Check();Runnable fresh=()->{c._groups.put(1,new Group());PhantomPackFame.all.clear();};
fresh.run();h.slainAt=99000;c.fell(p,100000);if(!PhantomPackFame.all.isEmpty())throw new AssertionError("убил игрок");h.deadSince=99500;c.fell(p,220000);if(!PhantomPackFame.all.isEmpty())throw new AssertionError("и через две минуты — игрок");
fresh.run();h.slainAt=1000;h.deadSince=99500;c.fell(p,220000);c.fell(p,221000);if(!PhantomPackFame.all.equals(List.of(false)))throw new AssertionError("вайп один: "+PhantomPackFame.all);}}""")

    def test_key(self):
        self.assertIn("\nHunterPackFame = False\n", (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf-8"))
        self.assertIn('"HunterPackFame": "True"', (ROOT / "phantoms/ct26_highfive/config.json").read_text(encoding="utf-8"))
        table = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        self.assertEqual([s["key"] for s in table["switches"] if s["id"] == "packfame"], ["HunterPackFame"])
        self.assertTrue(any("packfame" in sub.get("ids", []) for page in table["pages"] for sub in page.get("subs", [])))


if __name__ == "__main__":
    unittest.main()
