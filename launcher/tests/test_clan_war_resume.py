# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Исходная сторона игрока в войне кланов после перезапуска. Настоящие Java-методы на переменных в памяти."""
from pathlib import Path
import subprocess
import tempfile
import unittest

if __package__:
    from .test_clan_recruit_result import java_command, methods
else:
    from test_clan_recruit_result import java_command, methods


class ClanWarResumeTest(unittest.TestCase):
    def test_original_player_side(self):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 17+")
        code = methods("ClanWars", "static final class War", "static War load(", "void save(",
                       "boolean canSurrender(", "String variable(")
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "WarResume.java"
            source.write_bytes(WORLD.replace("/* методы */", code).encode())
            result = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", source],
                                    capture_output=True, encoding="utf-8", errors="replace", timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("OK", result.stdout)


WORLD = """
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

class WarResume {
    static final String WAR_VARIABLE="L2HubClanWar_";
    static void store(String... names){}
    static class PhantomHuntersConfig {static int HUNTER_CLAN_WAR_KILLS=10;}
    static class Clan {
        final int id;
        boolean hunter=true,online=true;
        Clan(int id){this.id=id;}
        int getId(){return id;}
        String getName(){return "C"+id;}
    }
    static class PhantomHunterClans {static boolean isHunterClan(Clan c){return c.hunter;}}
    static Clan hunterLeader(Clan c){return c.online && c.hunter ? c : null;}
    static class GlobalVariablesManager {
        static String row;
        static GlobalVariablesManager getInstance(){return new GlobalVariablesManager();}
        String getString(String key,String fallback){assert key.equals("L2HubClanWar_11_22");return row;}
        void set(String key,String value){assert key.equals("L2HubClanWar_11_22");row=value;}
    }
    /* методы */
    static void verify(int id){
        Clan loser=new Clan(id), winner=new Clan(id==11 ? 22 : 11);
        loser.hunter=false;
        War war=new War(winner,loser,111,winner.id);
        (id==11 ? war.killsHigh : war.killsLow).set(5);
        save(war);
        loser.hunter=true;
        assert !canSurrender(war,loser);
        War restored=load(loser,winner,500);
        assert !canSurrender(restored,loser) : "player side surrendered after restart";
        assert restored.kills(winner.id)==5 && restored.start==111 && restored.declarer==winner.id;
        save(restored);
        assert !canSurrender(load(winner,loser,700),loser);

        // У четырёх старых полей стороны нет. Запоминаем её по главе при первом чтении.
        String old="111;"+winner.id+(id==11 ? ";0;5" : ";5;0");
        GlobalVariablesManager.row=old;
        loser.hunter=false;
        War legacy=load(winner,loser,900);
        assert legacy.start==111 && legacy.kills(winner.id)==5 && legacy.declarer==winner.id;
        loser.hunter=true;
        assert !canSurrender(load(loser,winner,901),loser);
        GlobalVariablesManager.row=old;
        assert canSurrender(load(loser,winner,902),loser);

        // У клана охотников глава сменился на живого или вышел. Сдачи нет.
        loser.hunter=false;
        assert !canSurrender(load(loser,winner,903),loser);
        loser.hunter=true;
        loser.online=false;
        assert !canSurrender(load(loser,winner,904),loser);
        loser.online=true;

        // Повреждение нового поля не обнуляет действительный счёт, не разрешает сдачу.
        for(String bad:new String[]{"","-1","33","bad","0;11","999999999999"}){
            GlobalVariablesManager.row=old+";"+bad;
            War invalid=load(winner,loser,1000);
            assert invalid.start==111 && invalid.kills(winner.id)==5 && !canSurrender(invalid,loser);
            save(invalid);
            assert !canSurrender(load(loser,winner,1001),loser);
        }
        // При корректном пятом поле защиту получает только нужный клан.
        GlobalVariablesManager.row=old+";"+winner.id;
        assert canSurrender(load(loser,winner,1200),loser);
    }
    public static void main(String[] args){verify(11);verify(22);System.out.println("OK");}
}
"""
