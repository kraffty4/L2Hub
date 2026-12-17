"""Смена условия в одном и том же мире. Геодата, перемещение, игроки и кланы — тестовые."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from l2hub import builder, modes

if __package__:
    from . import test_clan_war_truce as truce, test_far_party as far, test_hunter_tick_budget as budget
    from .hunter_scenarios import SCENARIOS
    from .test_clan_recruit_result import java_command
else:
    import test_clan_war_truce as truce
    import test_far_party as far
    import test_hunter_tick_budget as budget
    from hunter_scenarios import SCENARIOS
    from test_clan_recruit_result import java_command


class WorldScenarios(unittest.TestCase):
    def test_defaults(self):
        cid = "ct26_highfive"
        rel = "game/config/Custom/PhantomHunters.ini"
        raw = (budget.CORE / "dist" / rel).read_bytes()
        with tempfile.TemporaryDirectory() as tmp:
            server = Path(tmp)
            (server / rel).parent.mkdir(parents=True)
            (server / rel).write_bytes(builder.chronicle_configs(cid, {rel: raw})[rel])
            with patch.object(modes.catalog, "server_dir", return_value=server):
                rows = modes.switches({"id": cid, "type": "mobius"})
        self.assertEqual(len(SCENARIOS), 11)
        for key in SCENARIOS:
            with self.subTest(key=key):
                row, = [r for r in rows if key in r["keys"]]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])

    def check_java(self, name, source):
        java = java_command()
        if not java:
            self.skipTest("Нужен JDK 17+")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / (name + ".java")
            path.write_text(source, encoding="utf8")
            proc = subprocess.run([java, "-Dfile.encoding=UTF-8", "-ea", path], capture_output=True, timeout=60)
        self.assertEqual(proc.returncode, 0, (proc.stdout + proc.stderr).decode("utf8", "replace"))

    def test_gate_wave(self):
        queue = (budget.P / "PhantomGateQueue.java").read_text(encoding="utf8")
        code = budget.STUBS
        for signature in ("static boolean runRoute(", "private static boolean waitForGate(",
                          "private static boolean runRoute("):
            code += budget.method("PhantomHunterManager", signature)
        self.check_java("Trial", "import java.util.*;\n" + code + WAVE + queue[queue.index("final class PhantomGateQueue"):])

    def test_open_door(self):
        policy = far.FAR.read_text(encoding="utf8")
        self.check_java("FarTest", far.WORLD + DOOR + "static " + policy[policy.index("final class PhantomFarParty"):] + "}")

    def test_surrender_switch(self):
        prefix = truce.program().split("public static void main(", 1)[0]
        self.check_java("WarTest", prefix + WAR)


WAVE = """
    static void wave(boolean enabled) {
        ROUTES.clear();
        PhantomPath.calls=0;
        PhantomHuntersConfig.HUNTER_TICK_BUDGET=enabled;
        final int size=1000;
        Player[] players=new Player[size];
        Hunter[] hunters=new Hunter[size];
        for(int i=0;i<size;i++){
            hunters[i]=new Hunter();
            players[i]=new Player(i+1);
        }
        Location gate=new Location(4000,0,0);
        int limit=enabled?16:size;
        for(int tick=0;tick<(size+limit-1)/limit;tick++){
            GATE_QUEUE.begin(PhantomHuntersConfig.HUNTER_TICK_BUDGET);
            int before=PhantomPath.calls;
            for(int j=0;j<size;j++){
                int i=tick%2==0?j:size-1-j;
                if(players[i].moves>0) continue;
                assert runRoute(players[i],gate,hunters[i]);
                assert hunters[i].gatekeeperUntil==90000L+TICK*(tick+(players[i].moves==0?1:0));
            }
            GATE_QUEUE.end();
            assert PhantomPath.calls-before==Math.min(limit,size-before);
            assert ROUTES.size()==PhantomPath.calls;
        }
        assert PhantomPath.calls==size;
        for(Player p:players) assert p.moves==1;
    }
    public static void main(String[] args) {
        wave(true);
        wave(false);
    }
}
"""

DOOR = """
    static void door(Player visitor, int gap, boolean moved, boolean delayed){
        Player owner=new Player(1,0), hunter=new Player(2,200);
        new Party(owner,hunter);
        World.players.clear();
        World.players.addAll(List.of(owner,hunter,visitor));
        now+=2000;
        var first=PhantomFarParty.begin(owner,hunter,now);
        var mob=new Monster(20,600);
        assert !first.visible(hunter,mob);
        for(int i=1;i<4;i++) assert !first.visible(hunter,new Monster(20+i,600+i));
        // Дверь открылась между тиками. Меняем только условие повторной проверки.
        mob.visible=true;
        if(moved) mob.x++;
        int previous=geo;
        var second=PhantomFarParty.begin(owner,hunter,now+=gap);
        assert second.visible(hunter,mob)==!delayed;
        assert geo-previous==(delayed?0:1);
        var third=PhantomFarParty.begin(owner,hunter,now+=1000);
        assert third.visible(hunter,mob);
    }
    public static void main(String[] args){
        PhantomHuntersConfig.HUNTER_FAR_PARTY=true;
        door(new Player(101,9000),1000,false,true);
        door(new Player(101,2700),1000,false,false);
        door(new Player(101,9000),1501,false,false);
        door(new Player(101,9000),1000,true,false);
    }
"""

WAR = """
    public static void main(String[] args){
        playerClan=0;
        var manager=new WarTest();
        var a=new Clan(1); var b=new Clan(2);
        var p=new Player(22,a); var q=new Player(11,b);
        a.wars.add(b); b.wars.add(a);
        manager.restore(100);
        PhantomHuntersConfig.HUNTER_CLAN_WAR_SURRENDER=false;
        for(int i=0;i<5;i++) manager.onKill(q,p);
        manager.endings(200);
        assert PhantomCompat.atWar(a,b) && _wars.get(key(1,2)).kills(1)==5;
        assert PhantomNews.log.isEmpty();
        PhantomHuntersConfig.HUNTER_CLAN_WAR_SURRENDER=true;
        manager.endings(201);
        manager.endings(202);
        assert !PhantomCompat.atWar(a,b) && _wars.isEmpty();
        assert PhantomNews.log.size()==1 && PhantomNews.log.get(0).contains("C<2>» сдался");
    }
}
"""
