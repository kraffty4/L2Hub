# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сроки приглашений и общие таблицы таймеров охотников."""
import unittest

from tests.test_party_roles import body, method, plain, run_java


class HunterCooldownTest(unittest.TestCase):
    def test_pairs(self):
        src = body("PhantomHunterParty")
        field = next(line for line in src.splitlines() if " _pairNext = " in line)
        for name in ("Banter", "Brawl", "Duel", "Quarrels"):
            pair = next(line for line in body("Phantom" + name).splitlines() if " _pair" in line and "Map<" in line)
            self.assertIn("PhantomCooldowns.track(", pair)
        self.assertIn("PhantomCooldowns.expire(now)", method(body("PhantomHunterManager"), "private void control("))
        self.assertIn("1200000", next(line for line in src.splitlines() if "long PAIR_GAP =" in line))
        methods = method(src, "public String ask(") + method(src, "private static long pair(")
        run_java(self, "Check", CHECK.replace("// METHODS", field + "\n" + methods) + plain(body("PhantomCooldowns")))


CHECK = r"""
import java.util.*;
import java.util.concurrent.*;
class Check{
    static java.util.logging.Logger LOGGER=java.util.logging.Logger.getLogger("test");
    static {LOGGER.setLevel(java.util.logging.Level.OFF);}
    final Map<Integer,Group> _groups=new ConcurrentHashMap<>();
    static final long PAIR_GAP=1200000;
    static class Group{}
    static String stateRefusal(Player a,Player b,long now){return null;}
    static boolean twins(Player a,Player b){return false;}
    static boolean supportDeal(Player a,Player b){return false;}
    static boolean support(Player p){return false;}
    static boolean isLeader(Player p){return false;}
    static void invite(Player p,Player q,Group g,long now){}
    // METHODS
    public static void main(String[] args) {
        Check c=new Check();
        Map<String,Long> names=PhantomCooldowns.track(new ConcurrentHashMap<>());
        names.put("old",100L);names.put("keep",101L);
        PhantomCooldowns.expire(100);
        assert names.equals(Map.of("keep",101L));
        PhantomCooldowns.expire(101);
        assert names.containsKey("keep"):"scanned twice in the same minute";
        names.put("keep",PAIR_GAP*4);
        for(int i=0;i<100;i++)for(int j=0;j<i;j++) c.ask(new Player(i),new Player(j),false,100);
        assert c._pairNext.size()==4950;
        var a=new Player(100);var b=new Player(101);
        c.ask(a,b,false,101+PAIR_GAP*3);
        assert c.ask(b,a,false,102+PAIR_GAP*3).contains("недавно");
        PhantomCooldowns.expire(103+PAIR_GAP*3);
        assert names.get("keep")==PAIR_GAP*4;
        assert c._pairNext.size()==1:"retained="+c._pairNext.size()+", current=1";
    }
}
record Player(int id) {int getObjectId(){return id;}String getName(){return "p"+id;}boolean isInParty(){return false;}Object getParty(){return null;}}
class PhantomHuntersConfig {static boolean HUNTER_PARTIES=true;static int HUNTER_PARTY_CHANCE_FRIEND=0,HUNTER_PARTY_CHANCE=0,HUNTER_PARTY_CHANCE_HEALER=0;}
class PhantomTemplate {int getSocial(){return 1;}}
class PhantomData {static PhantomData getInstance(){return new PhantomData();} PhantomTemplate getTemplate(String n){return new PhantomTemplate();}}
class PhantomRelations {static PhantomRelations getInstance(){return new PhantomRelations();}boolean isFriend(Player a,Player b){return false;}}
class PhantomHunterClans {static boolean clanmates(Player a,Player b){return false;}}
class Rnd {static double get(double n){return 1;}}
"""
