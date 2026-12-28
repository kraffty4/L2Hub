# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Смена хозяина у помощника. Старые боевые приказы не действуют в новой группе."""
import unittest

try:
    from .test_party_roles import body, method, run_java
except ImportError:
    from test_party_roles import body, method, run_java


class CompanionOrdersTest(unittest.TestCase):
    def test_fresh_commands(self):
        support = body("PhantomSupport")
        methods = ["private static State state(", "static String orderSit(", "static void clearSit(",
                   "static boolean isSitOrdered(", "private static boolean rest("]
        methods.append("static void resetOrders(")
        buffs = body("PhantomPartyBuffs")
        run_java(self, "Check", CHECK.replace("// SUPPORT", "".join(method(support, head) for head in methods))
                 .replace("// BUFFS", method(buffs, "static void resetOrders(") + method(buffs, "private static void clearOrders("))
                 .replace("// REGISTER", method(body("PhantomCompanionManager"), "private void register(")
                          .replace("Event.JOINED", "PhantomChat.Event.JOINED")
                          + method(body("PhantomCompanionManager"), "synchronized void handOver(int oldOwnerId,")
                          + method(body("PhantomCompanionManager"), "private static void resetOwnerOrders(")))


CHECK = r"""
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.logging.*;
class Check {
    final Map<String,Companion> _companions=new HashMap<>();
    static final Logger LOGGER=Logger.getLogger("test");
    enum Mode { ASSIST, STAY }
    static class Companion {
        final String name; Companion(String name){this.name=name;}
        Mode mode;
        long ownerAwaySince,nextAutoBuff,nextSupply,huntEmptySince;
        int ownerId,ownerLevel;
        boolean hunter,waitingForZone;
        Object stayAt,lastDestination;
        AtomicReference<Object> leaderTeleport=new AtomicReference<>();
    }
    static void stopProfessionAssist(Companion c,Player member){}
    static String key(String name){return name;}
    static void startTicking(){}
    static void registerProfessionTeleports(PhantomTemplate t){}
    static class World {
        static final Map<String,Player> players=new HashMap<>();
        static Player getPlayer(String name){return players.get(name);}
    }
    // REGISTER
    public static void main(String[] args){
        var m=new Check();
        var a=new Player(1);var b=new Player(2);
        var t=new PhantomTemplate();
        var old=new Player(3);var other=new Player(4);
        m.register(a,old,t,null,"");
        PhantomSupport.orderSit(old,true);PhantomSupport.orderSit(other,true);
        assert PhantomSupport.atRest(old,a)&&old.sitting;
        var s=PhantomSupport.STATES.get(3);s.healTarget=1;s.resTarget=7;
        s.refreshUntil=5000;s.refreshed.add(15L);s.castSince=33;
        PhantomSupport.RES_APPROACH.put(7,new PhantomSupport.ResApproach(3));
        PhantomSupport.RES_APPROACH.put(8,new PhantomSupport.ResApproach(4));
        var buff=new PhantomPartyBuffs.Mood();
        PhantomPartyBuffs.MOODS.put(3,buff);buff.wishes.put(33,80L);
        var friend=new PhantomPartyBuffs.Mood();PhantomPartyBuffs.MOODS.put(4,friend);
        // Другой объект Player у того же персонажа. Маны достаточно, в новом отряде никто не отдавал команд.
        var fresh=new Player(3);
        m.register(b,fresh,t,null,"");
        assert !PhantomSupport.atRest(fresh,b)&&!fresh.sitting:"sits under the previous owner's order";
        assert !PhantomSupport.isSitOrdered(fresh)&&PhantomSupport.isSitOrdered(other);
        var next=PhantomSupport.STATES.get(3);
        assert next.healTarget==0 && next.resTarget==0:"old targets";
        assert next.refreshUntil==0 && next.refreshed.isEmpty() && next.castSince==33;
        assert PhantomSupport.RES_APPROACH.keySet().equals(Set.of(8));
        assert buff.refreshUntil==0 && buff.wishes.isEmpty() && !buff.silent;
        assert friend.refreshUntil==777 && friend.silent;
        long at=System.currentTimeMillis();
        PhantomSupport.orderSit(fresh,false);
        assert !PhantomSupport.atRest(fresh,b);
        assert PhantomSupport.STATES.get(3).noRestUntil>at;
        PhantomSupport.orderSit(fresh,true);
        assert PhantomSupport.atRest(fresh,b)&&fresh.sitting:"sit refused after stand";
        // Передача лидерства без перезахода. В соседней группе приказы должны сохраниться.
        var healer=m._companions.get("healer");
        World.players.put("healer",fresh);
        healer.mode=Mode.STAY;healer.stayAt=b;healer.leaderTeleport.set(b);
        var promoted=new Companion(a.getName());promoted.ownerId=2;
        m._companions.put(promoted.name,promoted);
        PhantomSupport.orderSit(a,true);
        var outside=new Companion(other.getName());outside.ownerId=11;outside.mode=Mode.STAY;
        World.players.put(outside.name,other);m._companions.put(outside.name,outside);
        m.handOver(2,a);
        assert !m._companions.containsKey(a.getName())&&!PhantomSupport.isSitOrdered(a);
        assert healer.ownerId==1&&healer.mode==Mode.ASSIST&&healer.stayAt==null&&healer.leaderTeleport.get()==null;
        assert !PhantomSupport.isSitOrdered(fresh)&&PhantomSupport.isSitOrdered(other);
        assert outside.mode==Mode.STAY&&outside.ownerId==11;
    }
}
class Player {
    final int id;boolean sitting;
    Player(int id){this.id=id;} int getObjectId(){return id;} String getName(){return "p"+id;}
    boolean isInCombat(){return false;} boolean isMoving(){return false;}
    int calculateDistance2D(Player p){return 50;}
    boolean isSitting(){return sitting;} void sitDown(){sitting=true;} void standUp(){sitting=false;}
}
class PhantomSupport {
    static final long NO_REST_TIME=60000,REST_LEASH=600,REST_OWNER_RANGE=400,REST_UNTIL_MP=90,REST_BELOW_MP=20;
    static final Map<Integer,State> STATES=new HashMap<>();
    static final Map<Integer,ResApproach> RES_APPROACH=new HashMap<>();
    record ResApproach(int casterId){}
    static class State {
        int healTarget,resTarget;boolean sitOrdered,restInPause,restAnnounced;
        long noRestUntil,refreshUntil,resUntil,healUntil,castSince;
        Set<Long> refreshed=new HashSet<>();
    }
    static boolean attacked(Player p){return false;} static int mpPercent(Player p){return 100;}
    static boolean atRest(Player p,Player owner){return rest(state(p),p,owner,false,false,false,System.currentTimeMillis());}
    // SUPPORT
}
class PhantomPartyBuffs {
    enum Aim { ALL, MAGE }
    static final Map<Integer,Mood> MOODS=new HashMap<>();
    static class Mood {
        long refreshUntil=777;
        boolean silent=true;
        Aim only=Aim.MAGE;
        Map<Integer,Long> wishes=new HashMap<>();
        Set<Integer> refreshed=new HashSet<>();
    }
    // BUFFS
}
class PhantomPartyMind {
    static final int HEALER_READY=70;
    enum State { OK, PAUSE }
    static State state(Player p,long now){return State.OK;}
}
class PhantomTemplate {
    enum Role { HEALER,BUFFER }
    String getName(){return "healer";} boolean isHunter(){return false;} Role getRole(){return Role.HEALER;}
}
class PhantomChat {
    enum Event { JOINED,REST }
    static PhantomChat getInstance(){return new PhantomChat();}
    void event(Player p,Player owner,Event event,String line,String text){}
}
class PersonalMana {static void reset(Player p){}}
class PhantomHunterManager {
    static PhantomHunterManager getInstance(){return new PhantomHunterManager();}
    void joinedParty(PhantomTemplate t){}
}
"""
