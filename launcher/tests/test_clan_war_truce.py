# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Alt+B при перемирии и сдаче. Два запуска JVM, без сервера и базы."""
from pathlib import Path
import subprocess
import tempfile
import unittest

if __package__:
    from . import test_clan_war_map as board
    from .test_clan_recruit_result import java_command, methods
else:
    import test_clan_war_map as board
    from test_clan_recruit_result import java_command, methods


def program():
    war = methods(
        "ClanWars", "static final class War", "void restore(", "static War load(", "void save(",
        "void onKill(", "void endings(", "boolean canSurrender(", "boolean detach(", "void end(",
        "void finishEnd(", "void drop(", "long truceUntil(", "long key(", "String variable(",
    )
    # Берём мир, рендеринг обеих локалей и слушателя урона из проверки карты.
    world = board.program().split("public static void main(", 1)[0]
    return ("""import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.regex.*;
""" + world.replace("static class PhantomHuntersConfig {", """static final long SAME_DEATH=0;static void store(String... names){}static class PhantomRelations{static boolean isHunter(Player p){return true;}}
    static class PhantomSorties {static PhantomSorties getInstance(){return new PhantomSorties();}void onKill(Player victim,Player killer,long war){}}
    static class PhantomHuntersConfig {
        static int HUNTER_CLAN_WAR_HOURS=6, HUNTER_CLAN_WAR_KILLS=10, HUNTER_CLAN_WAR_TRUCE_HOURS=0;
        static boolean HUNTER_CLAN_WAR_SURRENDER=true;""")
            .replace("static class PhantomCompat {", """static class PhantomCompat {
        static void endWar(Clan a,Clan b){a.wars.remove(b); b.wars.remove(a);}""")
            .replace("return c.id==1;", "return c.id!=playerClan;")
            .replace("static class Player {", 'static class Player { String getName(){return "P"+id;}')
            + board.nested("PhantomSpeech") + war + SCENARIOS)


class ClanWarTruceTest(unittest.TestCase):
    def test_truce_and_surrender(self):
        java = java_command()
        if java is None:
            self.skipTest("Требуется JDK 17+")
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "WarTest.java"
            source.write_bytes(program().encode())
            args = [java, "-ea", "-Xmx128m", "-Dfile.encoding=UTF-8", source]
            saved = ""
            for stage in ("save", "restore"):
                result = subprocess.run([*args, stage, saved], capture_output=True, encoding="utf-8",
                                        errors="replace", timeout=60)
                self.assertEqual(result.returncode, 0, result.stderr)
                saved = result.stdout.strip()
            self.assertEqual(saved, "OK")


SCENARIOS = """
    static class System {
        static long currentTimeMillis(){return 1000;}
        static final java.io.PrintStream out=java.lang.System.out;
    }
    static final Logger LOGGER=Logger.getAnonymousLogger();
    static final String WAR_VARIABLE="W", TRUCE_VARIABLE="T", PLAYER_TRUCE_VARIABLE="P", LOST_VARIABLE="L";
    static final Map<Long,War> _wars=new HashMap<>();
    static int playerClan=2;
    static List<Clan> hunterClans(){
        return ClanTable.table.clans.stream().filter(PhantomHunterClans::isHunterClan).toList();
    }
    static Player hunterLeader(Clan c){return c.team.get(0);}
    static Player voice(Clan c){return null;}
    static void say(Object... args){}
    static class PhantomNews {
        static List<String> log=new ArrayList<>();
        static void post(String a,String b,Object c,Object d){log.add(b);}
    }
    static class GlobalVariablesManager {
        static GlobalVariablesManager vars=new GlobalVariablesManager();
        static GlobalVariablesManager getInstance(){return vars;}
        Map<String,Object> data=new HashMap<>();
        void set(String key,Object o){data.put(key,o);}
        void remove(String key){data.remove(key);}
        long getLong(String key,long d){return (long)data.getOrDefault(key,d);}
        String getString(String key,String d){return (String)data.getOrDefault(key,d);}
    }
    public static void main(String[] args){
        LOGGER.setLevel(java.util.logging.Level.OFF);
        var manager=new WarTest();
        var a=new Clan(1); var b=new Clan(2);
        var p=new Player(22,a); var q=new Player(11,b);
        a.wars.add(b); b.wars.add(a);
        var vars=GlobalVariablesManager.vars;
        if(args[0].equals("save")){
            var war=new War(a,b,100,1);
            _wars.put(key(1,2),war);
            for(int i=0;i<5;i++) manager.onKill(q,p);
            manager.endings(200);
            assert _wars.size()==1 && PhantomNews.log.isEmpty();
            System.out.println(vars.getString("W1_2",""));
            return;
        }
        // Прежний клан игрока после смены главы и перезапуска защищён от сдачи.
        playerClan=0;
        vars.set("W1_2",args[1]);
        manager.restore(300);
        manager.endings(301);
        var restored=_wars.get(key(1,2));
        assert restored.initialPlayerClan==2 && restored.playerClan==0 && restored.kills(1)==5;
        assert PhantomNews.log.isEmpty();
        PhantomHuntersConfig.HUNTER_CLAN_WAR_MAP=true;
        PhantomWarContacts.start();
        var hit=new OnCreatureDamageReceived(p,q,50,false);
        // Две пары персонажей. При сортировке по ID порядок кланов у них противоположный.
        var partner=new Player(7,a);
        Containers.listener.call.accept(new OnCreatureDamageReceived(q,partner,20,false));
        Containers.listener.call.accept(hit);
        pages("Идёт бой","Fighting");

        // Закрытие по лимиту и немедленная новая война, без открытия доски в промежутке.
        for(int i=0;i<5;i++) manager.onKill(q,p);
        manager.endings(1000);
        assert !PhantomCompat.atWar(a,b) && truceUntil(a,b)==1000 && _wars.isEmpty();
        a.wars.add(b); b.wars.add(a);
        pages("Рядом","Nearby");

        // В новой войне оба главы — охотники. Пятый проигрыш даёт сдачу.
        manager.restore(1000);
        Containers.listener.call.accept(hit);
        for(int i=0;i<4;i++) manager.onKill(q,p);
        manager.endings(1000);
        pages("Идёт бой","Fighting");
        var c=new Clan(3); var r=new Player(33,c);
        c.wars.add(a); a.wars.add(c);
        Containers.listener.call.accept(new OnCreatureDamageReceived(r,p,20,false));
        manager.onKill(q,p);
        manager.endings(1000);
        assert PhantomNews.log.size()==2 && PhantomNews.log.get(1).contains("C<2>» сдался");
        assert _wars.isEmpty() && status(b,1000).isEmpty();
        assert status(c,1000).startsWith("Идёт бой");
        PhantomCompat.endWar(c,a);
        a.wars.add(b); b.wars.add(a);
        pages("Рядом","Nearby");
        Containers.listener.call.accept(hit);
        pages("Идёт бой","Fighting");

        // Mobius снял войну. Проверяем проход охотников и отдельный случай с доской до прохода.
        manager.restore(1000);
        b.wars.remove(a);
        manager.endings(1000);
        assert _wars.isEmpty();
        b.wars.add(a);
        pages("Рядом","Nearby");
        Containers.listener.call.accept(hit);
        b.wars.remove(a);
        assert status(a,1000).isEmpty();
        b.wars.add(a);
        pages("Рядом","Nearby");
        System.out.println("OK");
    }
}
"""
