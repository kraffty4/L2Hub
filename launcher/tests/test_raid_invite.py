# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Не отдавать соклану участника рейда по пути на сбор."""
import unittest

try:
    from .test_party_roles import body, method, run_java
except ImportError:
    from test_party_roles import body, method, run_java


class RaidInviteTest(unittest.TestCase):
    def test_not_just_leaders(self):
        src = body("PhantomRaid")
        heads = ("public String raidOf(", "boolean takesPart(", "private static boolean inRaid(", "private Raid ledBy(")
        code = CHECK.replace("// RAID", "\n".join(method(src, head) for head in heads))
        code = code.replace("// REFUSAL", method(body("PhantomHunterManager"), "String clanInviteRefusal("))
        run_java(self, "Check", code)


CHECK = r"""
import java.util.*;
class Check {
    static class Player {
        int id;Party party;
        Player(int id){this.id=id;}int getObjectId(){return id;}String getName(){return "p"+id;}
        boolean isDead(){return false;} boolean isInParty(){return party!=null;}Party getParty(){return party;}
        boolean isOnEvent(){return false;}boolean isInOlympiadMode(){return false;}boolean isTeleporting(){return false;}
    }
    record Party(List<Player> getMembers){}
    enum Phase { HUNT, PARTY, CURSED }
    static class Hunter {Phase phase=Phase.PARTY;int enemyId;}
    static class PhantomTemplate { String getName(){return "p2";} }
    static class PhantomManager {
        static Player pawn;static PhantomManager getInstance(){return new PhantomManager();}
        Player getPhantom(PhantomTemplate t){return pawn;}boolean isPhantom(Player p){return p.id!=3;}
        boolean isSecret(Player p){return false;}
    }
    static class PhantomCompanionManager{
        static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
        boolean ownedByOther(PhantomTemplate t,Player p){return false;}
    }
    static class PhantomText{static String tr(String s){return s;}}
    static class PhantomDuel{static PhantomDuel getInstance(){return new PhantomDuel();}boolean isBusy(Player p){return false;}}
    static class PhantomSiege{static PhantomSiege getInstance(){return new PhantomSiege();}static boolean inBattle(Player p){return false;}}
    static class PhantomCaravan{static boolean busy(Player p){return false;}}
    static class PhantomRed{static boolean is(Player p){return false;}}
    static class PhantomOutcast{static PhantomOutcast getInstance(){return new PhantomOutcast();}static boolean plays(Player p){return false;}}
    static class PhantomMeetings{static PhantomMeetings getInstance(){return new PhantomMeetings();}
        static boolean due(String name,long now){return false;}static boolean with(Player p,Player owner){return false;}}
    static class PhantomRift { static PhantomRift getInstance(){return new PhantomRift();}
        boolean leads(Player p){return false;}boolean inRun(Player p){return false;} }
    static class PhantomKamaloka { static PhantomKamaloka getInstance(){return new PhantomKamaloka();}
        boolean leads(Player p){return false;}boolean inRun(Player p){return false;} }
    static class PhantomRaid{
        static final PhantomRaid SELF=new PhantomRaid();static PhantomRaid getInstance(){return SELF;}
        static final String RIFT="rift",KAMALOKA="kama";
        static class Raid {int leaderId=1,bossLevel=50;String bossName="chief";Set<Integer> members=Set.of(2), players=Set.of();}
        static class Watch extends Raid{}
        Raid _raid=new Raid(),_rival;
        Watch _watch;
        // RAID
    }
    long now(){return 42;}
    final Map<String,Hunter> _hunters=Map.of("p2",new Hunter());
    // REFUSAL
    public static void main(String[] args){
        var m=new Check();var t=new PhantomTemplate();
        var lead=new Player(1);var bot=new Player(2);var owner=new Player(3);
        lead.party=bot.party=new Party(List.of(lead,bot));PhantomManager.pawn=bot;
        var raids=PhantomRaid.getInstance();
        assert raids.raidOf(bot)==null&&raids.takesPart(bot)&&raids.raidOf(lead)!=null;
        String reason=m.clanInviteRefusal(t,owner);
        assert reason!=null&&reason.contains("рейд"):"clan can pull a raid member";
        raids._rival=raids._raid;raids._raid=null;
        assert m.clanInviteRefusal(t,owner)!=null;
        raids._rival=null;raids._watch=new PhantomRaid.Watch();
        assert m.clanInviteRefusal(t,owner)!=null;
        raids._watch=null;assert m.clanInviteRefusal(t,owner)==null;
    }
}
"""
