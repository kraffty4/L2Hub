# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Дистанция с луком и арбалетом, включая противника и хроники без арбалетов."""
import unittest

try:
    from .test_party_roles import ROOT, body, method, run_java
except ImportError:
    from test_party_roles import ROOT, body, method, run_java


class CrossbowTactics(unittest.TestCase):
    def test_both_directions(self):
        tactics = body("PhantomTactics")
        code = "".join(method(tactics, sig) for sig in ("static boolean isBow(", "static boolean ranged(",
                                                       "private static boolean kite(", "static boolean kiteFrom("))
        common = MODEL.replace("/*TACTICS*/", code).replace("/*APPLIES*/", method(body("PhantomMageRetreat"), "static boolean applies("))
        for name in ("ct26_highfive", "epilogue", "classic_tales", "ess_crow", "interlude"):
            with self.subTest(chronicle=name):
                src = ROOT / "phantoms" / name / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java"
                compat = method(src.read_text(encoding="utf8"), "public static boolean isCrossbow(")
                run_java(self, "Check", common.replace("/*TYPE*/", compat).replace("/*HAS*/", str(name != "interlude").lower()))


MODEL = r"""
class Check {
    enum WeaponType { BOW,CROSSBOW,SWORD; boolean isCrossbow(){return this==CROSSBOW;} }
    static class PhantomCompat { /*TYPE*/ }
    static class Item {
        WeaponType type;
        boolean isWeapon(){return type!=null;}
        Item getTemplate(){return this;}
        WeaponType getItemType(){return type;}
    }
    static class Creature {}
    static class Monster extends Creature {}
    static class Inventory {
        static int PAPERDOLL_RHAND=7;
        Item right;
        Item getPaperdollItem(int slot){assert slot==PAPERDOLL_RHAND;return right;}
    }
    static class Player extends Creature {
        Inventory bag=new Inventory(); int range=120;
        Player(WeaponType type){bag.right=new Item();bag.right.type=type;}
        Inventory getInventory(){return bag;}
        int calculateDistance2D(Creature other){return range;}
    }
    static class PhantomHunterOutfit {
        static boolean caster(Player p){return false;}
        static boolean isCaster(Player p){return false;}
        static Monster meleeAttacker(Player p){return new Monster();}
    }
    static class PhantomHuntersConfig {static boolean HUNTER_MAGE_RETREAT;}
    static class PhantomMageRetreat {
        static boolean act(Player p,long now){return true;}
        /*APPLIES*/
    }
    static class PhantomStyle {static boolean retreats(Player p,boolean ranged){return ranged;}}
    static class PhantomSouls {static boolean mark(Player p,Creature c,long now){return false;}}
    static class PhantomTactics {
        static final int MELEE_RANGE=150;
        static boolean away(Player p,Creature c,long now){return true;}
        /*TACTICS*/
    }
    public static void main(String[] args) {
        var bow=new Player(WeaponType.BOW);
        var bolt=new Player(WeaponType.CROSSBOW);
        var sword=new Player(WeaponType.SWORD);
        boolean has=/*HAS*/;
        assert PhantomTactics.ranged(bow)&&PhantomTactics.ranged(bolt)==has&&!PhantomTactics.ranged(sword);
        assert PhantomTactics.kite(bolt,1)==has;
        assert PhantomTactics.kiteFrom(bolt,sword,1)==has;
        assert PhantomTactics.kiteFrom(bow,bolt,2)!=has;
        assert !PhantomTactics.kiteFrom(bolt,bow,3);
        bolt.range=151;assert !PhantomTactics.kiteFrom(bolt,sword,4);
        PhantomHuntersConfig.HUNTER_MAGE_RETREAT=true;
        assert PhantomMageRetreat.applies(bolt)==has;
        assert PhantomTactics.kite(bolt,5)==has;
        assert PhantomMageRetreat.applies(bow)&&!PhantomMageRetreat.applies(sword);
        bolt.bag.right.type=null;assert !PhantomTactics.ranged(bolt);
        bolt.bag.right=null;assert !PhantomTactics.ranged(bolt);
    }
}
"""
