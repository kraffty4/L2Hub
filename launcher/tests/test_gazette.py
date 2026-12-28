# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Газета использует реальные строки формата летописи v1, без клиента и сервера."""
import json
from pathlib import Path
import unittest

from l2hub import patching

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]
PATCH = ROOT / "patches/ct26_highfive/0424-aden-herald.patch"
PAPER = "dist/game/data/scripts/handlers/bypass/communityboard/L2HubGazette.java"


def paper_source():
    file, = [fp for fp in patching.parse_patch(PATCH.read_bytes()) if fp.new == PAPER]
    return patching.apply_file(None, file).decode("utf8")


class GazetteTest(unittest.TestCase):
    def test_switch_and_direct_command(self):
        settings = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_bytes())
        switch, = [s for s in settings["switches"] if s["id"] == "boardgazette"]
        self.assertEqual(switch["chronicles"], ["ct26_highfive"])
        self.assertFalse(switch["bulk"])
        self.assertEqual(switch["file"], "CommunityBoard.ini")
        self.assertEqual(switch["key"], "CommunityEnableGazette")
        patch = PATCH.read_text(encoding="utf8")
        self.assertIn("+CommunityEnableGazette = False", patch)
        self.assertIn('getBoolean("CommunityEnableGazette", false)', patch)
        self.assertIn("if (!CommunityBoardConfig.COMMUNITYBOARD_ENABLE_GAZETTE)", patch)
        self.assertIn("if (CommunityBoardConfig.COMMUNITYBOARD_ENABLE_GAZETTE)", patch)
        self.assertIn("List.copyOf(ENTRIES)", patch)
        self.assertNotIn("PhantomNews.drain(", paper_source())

    def test_sections_history_and_controls(self):
        source = paper_source()
        imports, body = source.split("public final class L2HubGazette", 1)
        run_java(self, imports[imports.index("import "):] + CHECK + "final class L2HubGazette" + body)


CHECK = r"""
class Check {
    static LocalDate now=LocalDate.of(2026,12,17);
    static List<String> data=new ArrayList<>();
    static void add(int d,int n,String type,String text){
        long ms=now.plusDays(d).atTime(12,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()+n;
        data.add("{\"time\":"+ms+",\"kind\":\""+type+"\",\"text\":\""+text+"\",\"who\":null,\"where\":null,\"x\":null,\"y\":null}");
    }
    static String page(boolean en,String args){
        return L2HubGazette.content(List.copyOf(data),("_bbshubpaper "+args).trim().split(" +"),en,now);
    }
    public static void main(String[] a){
        assert page(false,"").contains("пока тихо");
        assert page(true,"archive").contains("No issues");
        add(-1,0,"clan","Before");
        add(1,1,"level","Future");
        add(0,1,"siege_taken","Capture");
        add(0,2,"quarrel","Rumour");
        add(0,3,"thanatos","Hidden");
        add(0,4,"unknown","Unknown");
        for(int i=0;i<16;i++)add(0,i+5,"profession","Actor#"+i+"!");
        data.add("{\"time\":broken,\"kind\":\"level\",\"text\":\"BAD\",\"who\":null}");
        data.add("invalid");
        String front=page(false,"");
        assert front.contains("Capture") && front.contains("12:30") && front.indexOf("Capture")<front.indexOf("Actor#15!");
        assert !front.contains("Before") && !front.contains("Future") && !front.contains("Hidden");
        assert !front.contains("Unknown") && !front.contains("Rumour") && !front.contains("BAD");
        assert front.contains("_bbshubpaper 20261217 0 1") && front.contains("_bbshubraids");
        assert page(true,"20261217 5").contains("Rumour") && page(true,"20261217 5").contains("Tavern");
        assert page(false,"20261217 4 2147483647").contains("Actor#0!");
        assert page(true,"20261217 0 1").contains("Actor#11!");
        assert !page(true,"20261217 0 1").contains("Capture");
        assert page(true,"archive").contains("_bbshubpaper 20261216");
        assert page(true,"20261216").contains("Before") && !page(true,"20261216").contains("_bbshubraids");
        assert !page(true,"../bad").contains("../bad");
        for(int i=2;i<12;i++)add(-i,0,"level","Old");
        assert page(true,"archive 1").contains("10.12.2026");
        assert page(false,"archive -1").contains("17.12.2026");
        data.clear();
        add(-1,1,"level","Yesterday");
        add(-1,2,"enchant","Last enchanted Sword to +21");
        add(0,1,"scam","Rumored scam");
        add(0,2,"world_offline","While away");
        add(0,3,"siege_taken","Siege");
        for(int i=0;i<112;i++)add(0,i+4,"enchant","Guest заточил меч на +9");
        add(0,116,"enchant","Anna заточила лук на +12");
        add(0,117,"enchant","Max enchanted Sword to +11");
        add(0,118,"enchant","Julie broke Staff +19");
        for(int i=0;i<33;i++)add(0,i+119,"level","Level#"+i);
        String folded=page(false,"");
        assert folded.contains("Заточка · записей 115. Лучшая · Anna");
        assert folded.contains("Новые уровни · записей 33. Последняя · Level#32");
        assert folded.contains("While away") && !folded.contains("Rumored scam");
        assert folded.indexOf("Siege")>=0 && folded.indexOf("Siege")<folded.indexOf("Level#32");
        assert folded.equals(page(false,"20261217 99"));
        assert page(true,"20261217 5").contains("Rumored scam");
        assert page(true,"20261217 4").contains("Enchanting · reports 115. Best · Anna");
        assert page(true,"archive").contains("Reports · 5") && page(true,"archive").contains("Reports · 2");
        assert page(true,"20261216").contains("Yesterday") && !folded.contains("Yesterday");
        add(0,152,"enchant","Tom enchanted Necklace to +13");
        assert page(false,"").contains("Лучшая · Tom");
        data.clear();
        add(0,8,"enchant","Kate broke Sword +17");
        add(0,1,"enchant","Иван сломал меч +18");
        assert page(true,"").contains("Latest · Kate") && !page(true,"").contains("Best");
        data.clear();
        for(int i=0;i<200;i++)add(0,i,"epic_killed","<button action=\\\"bypass BAD\\\">\\n&"+"я".repeat(500));
        String test=page(true,"");
        assert !test.contains("<button action=") && !test.contains("action=\"bypass BAD");
        assert test.contains("…") && test.length()<5000 && data.size()==200;
    }
}
class L2HubBoard {
    static final String WORLD="_bbshubworld";
    static String button(String label,String action,int width){return "["+label+"|"+action+"]";}
}
class L2HubRaids {static final String COMMAND="_bbshubraids";}
"""
