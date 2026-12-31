# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Семь Печатей в .world. Настройки, патч скрипта, снимок ядра и реальные действия охотников на заглушках."""
import re
import unittest
from unittest.mock import patch

from l2hub import builder, modes
from l2hub.patching import apply_file, parse_patch
from tests.test_party_roles import ROOT, body, method, plain, run_java

H5 = "ct26_highfive"
MODULE = ROOT / "phantoms/core/dist"
KEY = "HunterSevenSignsReport"
INI = "game/config/Custom/PhantomHunters.ini"
PAGE = ROOT / f"phantoms/{H5}/java/org/l2jmobius/gameserver/managers/phantom/PhantomSignsPage.java"
WORLD = "dist/game/data/scripts/custom/L2HubWorldInfo/L2HubWorldInfo.java"


class SevenSignsReport(unittest.TestCase):
    def test_settings(self):
        common = (MODULE / INI).read_bytes()
        self.assertIn(b"\nHunterSevenSignsReport = False", common)
        for cid in (H5, "interlude", "epilogue", "classic_tales", "ess_crow"):
            with self.subTest(cid=cid):
                ini = builder.chronicle_configs(cid, {INI: common})[INI]
                self.assertEqual(b"\nHunterSevenSignsReport = True" in ini, cid == H5)
                with patch.object(modes.catalog, "server_dir", return_value=MODULE):
                    profile = {"id": cid, "type": "mobius"}
                    switches = modes.switches(profile)
                    self.assertEqual([s["id"] for s in switches if KEY in s["keys"] and s["available"]], ["signsreport"] if cid == H5 else [])
        profile = {"id": H5, "type": "mobius"}
        places = [(p["id"], s["title"]) for p in modes.pages(profile) for s in p["subs"] if "signsreport" in s.get("ids", [])]
        self.assertEqual(places, [("town", "Доска Alt+B")])
        with patch.object(modes.catalog, "server_dir", return_value=MODULE), patch.object(modes, "_save") as save:
            for enabled in (True, False):
                modes.set_switch(profile, "signsreport", enabled)
                save.assert_called_once_with(profile, [
                    {"part": "game", "file": "PhantomHunters.ini", "key": KEY, "value": str(enabled)}
                ])
                save.reset_mock()

    def test_world_command(self):
        """Скрипт целиком из цепочки патчей. Старый путь без параметров и выгрузка мира остаются на месте."""
        script = None
        for file in sorted((ROOT / "patches" / H5).glob("*.patch")):
            data = file.read_bytes()
            if WORLD.encode() in data:
                for part in parse_patch(data):
                    if part.path == WORLD:
                        script = apply_file(script, part)
        self.assertIsNotNone(script)
        src = script.decode("utf-8").replace("\r\n", "\n")
        command = method(src, "public boolean onCommand(")
        self.assertIn('PhantomSignsPage.enabled() && (params != null) && "signs".equalsIgnoreCase(params.strip())', command)
        self.assertRegex(command, r"(?s)PhantomSignsPage\.html\(player, L2HUB_ENGLISH\).*?return true;.*?NpcHtmlMessage\(html\(player\)\)")
        self.assertNotIn("<td width=", src)
        self.assertIn("<td fixwidth=170>", src)
        self.assertIn("<td fixwidth=110 align=right>", src)
        window = method(src, "private static String html(Player player)")
        self.assertRegex(window, r"(?s)PhantomSignsPage\.link\(L2HUB_ENGLISH\).*?superChampions\(sb, player\)")
        self.assertEqual(src.count("PhantomSignsPage."), 3)

    def test_read_only(self):
        page = PAGE.read_text(encoding="utf-8")
        self.assertIn("signs.getPlayerAdenaCollect(id)", page)
        self.assertNotIn("getAncientAdenaReward", page)
        self.assertEqual(set(re.findall(r"\bsigns\.(\w+)\(", page)), {
            "getCurrentScore", "getCurrentFestivalScore", "getCurrentCycle", "getCurrentPeriod", "getMilliToPeriodChange",
            "getCabalHighestScore", "getSealOwner", "getPlayerCabal", "getPlayerSeal", "getPlayerContribScore", "getPlayerAdenaCollect",
        })
        self.assertNotRegex(page, r"(?i)\b(?:destroyItem|reduceAdena|addItem|setPlayerInfo|addPlayerStoneContrib)\w*\(")
        self.assertEqual(body("PhantomSignsBoard").count("bypass "), 1)

    def test_draw(self):
        for name in ("PhantomSevenSigns", "PhantomSpeech", "PhantomHeraldStory"):
            self.assertNotRegex(body(name), "печатей никто не сдал|печатных камней никто не сдал|nobody turned in any seal stones|Nobody owns the seals")
        self.assertIn('line("ничья, Маммон не придёт")', body("PhantomSevenSigns"))
        self.assertIn('"ничья, Маммон не придёт", "a draw, Mammon will not come"', body("PhantomSpeech"))
        self.assertIn("equal scores", body("PhantomHeraldStory"))

    def test_pages_and_visits(self):
        run_java(self, "SignsCheck", signs_source())


def signs_source():
    page = plain(PAGE.read_text(encoding="utf-8")).replace("public final class PhantomSignsPage", "final class PhantomSignsPage")
    page = re.sub(r"(?<![\w.])(Actions|Side|Cycle|Visitor)\b", r"PhantomSignsBoard.\1", page)
    hunters = body("PhantomSevenSigns")
    visits = "".join(method(hunters, s) for s in (
        "private static boolean enabled(", "PhantomSignsBoard.Actions actions(", "private void note(", "void deposited(",
        "void townVisit(", "private synchronized void join(", "private static String cabalName(", "private static String sealName(",
    ))
    constants = re.findall(r"(?m)^\tprivate static final int (?:CABAL_|SEAL_|PERIOD_)\w+ = \d+;", hunters)
    ledger = re.search(r"(?m)^\tprivate final PhantomSignsBoard.Ledger .+;", hunters)[0]
    return (CHECK + plain(body("PhantomSignsBoard")) + page +
            STUBS.replace("// VISITS", "\n".join(constants + [ledger, visits])))


CHECK = r'''
import java.util.*;

public class SignsCheck {
    static final SevenSigns s = SevenSigns.getInstance();
    static final Player me = new Player();

    static String page(boolean english) {
        String html = PhantomSignsPage.html(me, english);
        assert html.startsWith("<html>") && html.endsWith("</html>") && html.length() < 3000 : html;
        assert html.contains("action=\"bypass voice .world signs\"") && html.contains("action=\"bypass voice .world\"") : html;
        assert html.split("bypass ", -1).length == 3 && !html.contains("null");
        assert !html.contains("<td width=") : html;
        if (html.contains("<table width=258")) {
            assert html.contains("<td fixwidth=116>") && html.contains("<td fixwidth=68 align=right>") : html;
        }
        if (english) assert !html.matches("(?s).*\\p{IsCyrillic}.*") : html;
        return html;
    }

    static void expect(String ru, String en) {
        String a = page(false), b = page(true);
        assert a.contains(ru) : a;
        assert b.contains(en) : b;
    }

    public static void main(String[] args) {
        PhantomHuntersConfig.HUNTER_SEVEN_SIGNS_REPORT = false;
        assert PhantomSignsPage.link(false).isEmpty() && PhantomSignsPage.html(me, true).isEmpty();
        assert s.reads == 0;
        PhantomHuntersConfig.HUNTER_SEVEN_SIGNS_REPORT = true;
        assert PhantomSignsPage.html(null, false).isEmpty();
        assert PhantomSignsPage.link(false).contains("Семь Печатей") && PhantomSignsPage.link(true).contains("bypass voice .world signs");
        expect("До начала соревнования 15 мин.", "Competition opens in 15m");
        assert !page(true).contains("Contribution") && !page(false).contains("<table width=258");
        s.period = 1; s.left = 90000001L;
        expect("До конца соревнования 1 д. 1 ч. 1 мин.", "Competition ends in 1d 1h 1m");
        assert page(false).contains("<td fixwidth=116>") && page(true).contains("<td fixwidth=68 align=right>");
        expect("Получи первую профессию", "first class transfer");
        me.level = 1;
        assert !page(true).contains("50000") && !page(true).contains("certificate");
        me.level = 2;
        expect("50000 аден", "50000 adena");
        me.cert = 1;
        expect("есть сертификат", "you have a certificate");
        me.castle = 1;
        expect("клану с замком вход закрыт", "cannot join");
        assert !page(true).contains("certificate");
        FeatureConfig.ALT_GAME_CASTLE_DUSK = false;
        assert !page(true).contains("cannot join");
        me.castle = me.cert = 0;
        FeatureConfig.ALT_GAME_CASTLE_DAWN = false;
        assert !page(true).contains("50000");

        s.cabal = 2; s.seal = 1;
        expect("Камни падают", "Get seal stones");
        me.blue = 3; me.green = 2; me.red = 1;
        expect("ещё 29 очк.", "another 29 contribution points");
        assert page(true).contains("Stones in your bag 6");
        s.points = 86;
        expect("ещё 13 очк.", "another 13 contribution points");
        s.points = 95; me.blue = me.green = 0;
        expect("Ни один из них", "None of these stones");
        s.points = 99;
        expect("меньше, чем стоит один", "Even a single stone");
        s.points = 100;
        expect("предел достигнут", "reached the contribution limit");

        s.period = 2; s.reward = 555;
        expect("подводят итоги", "tallying the results");
        assert !page(true).contains("555") && !page(true).contains("Winner");
        s.period = 3; s.owners[1] = 2; s.owners[2] = 1;
        expect("Алчность — Рассвет", "Avarice — Dawn");
        expect("Счёт равный", "scores are tied");
        assert !page(true).contains("555") && !page(true).contains("Merchant");
        s.dawn = 310; s.dusk = 230; s.festival = 40;
        expect("К выдаче 555", "Available 555");
        String html = page(true);
        assert html.contains(">270</td>") && html.contains(">40</td>") && html.contains(">310</font>");
        assert html.contains("Merchant — in necropolises") && !html.contains("Blacksmith");
        assert s.reward == 555 && html.equals(page(true));
        s.owners[2] = 2;
        expect("Кузнец — в катакомбах", "Blacksmith — in catacombs");
        s.owners[1] = 0;
        assert !page(true).contains("Merchant");
        s.owners[2] = 0;
        expect("нет печатей", "lacks the seals");
        s.reward = 2;
        assert !page(true).contains("Available");
        s.reward = 3;
        expect("К выдаче 3", "Available 3");
        s.cabal = 1;
        expect("сторона проиграла", "Your side lost");
        assert !page(true).contains("Available");
        s.cabal = 0;
        expect("Запись закрыта", "Registration is closed");
        for (int change = 1; change <= 4; change++) {
            s.change = change;
            assert page(true).contains("period is changing");
        }
        s.left = 0;
        expect("Период меняется", "period is changing");
        s.left = 1; s.period = 1;
        expect("До конца соревнования 1 мин.", "Competition ends in 1m");
        visits();
    }

    static void visits() {
        var hunters = PhantomSevenSigns.getInstance();
        var log = new ArrayList<String>();
        var empty = new PhantomSignsBoard.Actions(0,0,0,0);
        int cycle = s.cycle;
        assert hunters.actions(cycle).equals(empty);
        PhantomCompat.blocked = 2;
        hunters.townVisit(me, null, log);
        assert log.isEmpty() && hunters.actions(cycle).equals(empty);
        PhantomCompat.blocked = 1;
        hunters.townVisit(me, null, log);
        assert hunters.actions(cycle).equals(new PhantomSignsBoard.Actions(0,1,0,0));
        PhantomCatacombHunt.on = true;
        PhantomCompat.score = 131;
        hunters.townVisit(me, null, log);
        hunters.deposited(cycle - 1, me, 131);
        hunters.deposited(cycle, me, 0);
        assert hunters.actions(cycle).equals(new PhantomSignsBoard.Actions(0,1,0,0));
        hunters.deposited(cycle, me, 3);
        assert hunters.actions(cycle).equals(new PhantomSignsBoard.Actions(0,1,0,3));
        PhantomCatacombHunt.on = false;
        for (long score : new long[]{0,-1,131}) {
            PhantomCompat.score = score;
            hunters.townVisit(me, null, log);
        }
        assert hunters.actions(cycle).equals(new PhantomSignsBoard.Actions(0,1,0,134));
        s.cabal = 0;
        hunters.townVisit(me, null, log);
        PhantomCompat.score = 378;
        hunters.townVisit(me, null, log);
        assert hunters.actions(cycle).equals(new PhantomSignsBoard.Actions(1,1,378,134));
        assert page(true).contains(">378</td>") && page(false).contains(">134</td>");
        PhantomHuntersConfig.HUNTER_SEVEN_SIGNS = false;
        assert !page(true).contains("Hunters") && !page(false).contains("Охотники");
        PhantomHuntersConfig.HUNTER_SEVEN_SIGNS = true;
        s.cycle++;
        assert hunters.actions(s.cycle).equals(empty);
        PhantomHuntersConfig.HUNTER_SEVEN_SIGNS_REPORT = false;
        hunters.townVisit(me, null, log);
        assert hunters.actions(s.cycle).equals(empty);
        PhantomHuntersConfig.HUNTER_SEVEN_SIGNS_REPORT = true;
        PhantomCompat.transition = true;
        hunters.townVisit(me, null, log);
        assert hunters.actions(s.cycle - 1).equals(empty) && hunters.actions(s.cycle).equals(empty);
        var l = new PhantomSignsBoard.Ledger();
        l.note(3, 2, 0); l.note(3, 1, 35); l.note(4, 2, 21);
        l.note(3, 2, 45); l.note(5, 0, 45); l.note(5, 1, -1);
        assert l.read(4).equals(new PhantomSignsBoard.Actions(0,0,21,0)) && l.read(3).equals(empty);
    }
}
'''

STUBS = r'''
class FeatureConfig {
    static boolean ALT_GAME_CASTLE_DAWN = true, ALT_GAME_CASTLE_DUSK = true;
    static int SSQ_JOIN_DAWN_ADENA_FEE = 50000, SSQ_MANORS_AGREEMENT_ID = 6388, ALT_MAXIMUM_PLAYER_CONTRIB = 100;
}
class PhantomHuntersConfig {
    static boolean HUNTER_SEVEN_SIGNS_REPORT = true, HUNTER_SEVEN_SIGNS = true;
    static int HUNTER_SEVEN_SIGNS_LEVEL = 40;
}
class Player {
    int level, castle, cert, blue, green, red;
    int getObjectId(){return 17;}
    int getLevel(){return 55;}
    Player getPlayerClass(){return this;}
    int level(){return level;}
    Player getClan(){return castle == 0 ? null : this;}
    int getCastleId(){return castle;}
    Player getInventory(){return this;}
    long getInventoryItemCount(int id, int enchant){
        assert enchant == -1;
        return switch(id){case 6388 -> cert; case 6360 -> blue; case 6361 -> green; case 6362 -> red; default -> throw new AssertionError(id);};
    }
}
class SevenSigns {
    static final int CABAL_DUSK = 1, CABAL_DAWN = 2, SEAL_AVARICE = 1, SEAL_GNOSIS = 2, SEAL_STRIFE = 3;
    static final int SEAL_STONE_BLUE_ID = 6360, SEAL_STONE_GREEN_ID = 6361, SEAL_STONE_RED_ID = 6362;
    static final int BLUE_CONTRIB_POINTS = 3, GREEN_CONTRIB_POINTS = 5, RED_CONTRIB_POINTS = 10;
    static final SevenSigns instance = new SevenSigns();
    static SevenSigns getInstance(){return instance;}
    static long calcContributionScore(long b, long g, long r){return b * 3 + g * 5 + r * 10;}
    int reads, change, period, cycle = 7, dawn = 250, dusk = 250, festival, cabal, seal, points, reward;
    int[] owners = new int[4];
    long left = 900000;
    int getCurrentCycle(){reads++; return cycle;}
    int getCurrentPeriod(){return period;}
    int getCurrentScore(int side){return side == 2 ? dawn : dusk;}
    int getCurrentFestivalScore(int side){return side == 2 ? festival : 0;}
    long getMilliToPeriodChange(){return left;}
    int getCabalHighestScore(){return dawn == dusk ? 0 : dawn > dusk ? 2 : 1;}
    int getSealOwner(int i){return owners[i];}
    int getPlayerCabal(int id){assert id == 17; return cabal;}
    int getPlayerSeal(int id){assert id == 17; return seal;}
    int getPlayerContribScore(int id){assert id == 17; return points;}
    int getPlayerAdenaCollect(int id){
        assert id == 17;
        switch(change){case 1 -> cycle++; case 2 -> period = 1; case 3 -> dawn++; case 4 -> festival++;}
        change = 0;
        return reward;
    }
}
class PhantomCatacombHunt {
    static boolean on;
    static boolean actual(){return on;}
}
class PhantomTemplate {}
class PhantomSpeech { static String line(String s){return s;} }
class PhantomCompat {
    static int blocked;
    static long score;
    static boolean transition;
    static boolean sevenSigns(){return true;}
    static int sevenSignsCabal(Player p){return SevenSigns.instance.cabal;}
    static int sevenSignsCycle(){return SevenSigns.instance.cycle;}
    static int sevenSignsPeriod(){return SevenSigns.instance.period;}
    static boolean sevenSignsJoin(Player p, int side, int seal){
        if (blocked > 0){blocked--; return false;}
        SevenSigns.instance.cabal = side;
        return true;
    }
    static long sevenSignsContribute(Player p){
        if (transition) SevenSigns.instance.cycle++;
        return score;
    }
}
class PhantomSevenSigns {
    static final PhantomSevenSigns instance = new PhantomSevenSigns();
    static PhantomSevenSigns getInstance(){return instance;}
    static int chooseCabal(Player p, PhantomTemplate t, StringBuilder why){return 2;}
    static int chooseSeal(int side){return 1;}
    // VISITS
}
'''


if __name__ == "__main__":
    unittest.main()
