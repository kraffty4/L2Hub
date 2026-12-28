# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Рейд проверяет смерть босса при сборе, состав двух пачек и урон в споре за РБ."""
import unittest

try:
    from .test_party_roles import body, method, run_java
except ImportError:
    from test_party_roles import body, method, run_java


class RaidResultTest(unittest.TestCase):
    def test_result(self):
        src = body("PhantomRaid")
        heads = ("private record RaceResult(", "Drive drive(", "private Raid ledBy(", "private boolean lostTheRace(",
                 "private static boolean inPartyOf(", "private static boolean joined(", "private static boolean checked(",
                 "private static void onBossDamaged(", "private static boolean playersAtRally(",
                 "private static boolean livePlayersFighting(", "private static List<String> names(")
        run_java(self, "Check", CHECK.replace("// RAID", "\n".join(method(src, head) for head in heads)))


CHECK = r"""
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;
class Check {
    enum Drive { NONE, DONE, LEADS }
    enum Stage { GATHER, FIGHT, LOOT }
    static class Watch { int leaderId; String endText; Object rally; }
    static class Raid {
        Stage stage=Stage.GATHER; String result; String place="field",bossName="chief";
        boolean rival,epic,superChampion,thanatos,playersArrived;
        long started=0,stageUntil=10,busySince,lastCall,lastReport;
        int leaderId=1,bossLevel=50,dutyId,rerallies;
        Creature boss=new Npc(); Object rally=new Object(); ConsumerEventListener damage;
        final Set<Integer> members=new CopyOnWriteArraySet<>(),players=new LinkedHashSet<>();
        volatile double damageDone; RaceResult race;
    }
    record Admission(String problem){}
    static class PhantomHuntersConfig{
        static boolean HUNTER_RAID_TAKE_BUSY=true,HUNTER_SUPER_BOOST=true,HUNTER_RAID_RIVALS=true,HUNTER_RAID_ADMISSION=false;
        static int HUNTER_RAID_DAMAGE=1;
    }
    static class WorldObject{
        String getName(){return "actor";}
        int calculateDistance2D(Object target){return 10;}
    }
    static class Creature extends WorldObject{
        int id=90; boolean dead,spawned=true;
        boolean isPlayer(){return this instanceof Player;} int getObjectId(){return id;}
        boolean isDead(){return dead;} boolean isAlikeDead(){return dead;}boolean isSpawned(){return spawned;}
        boolean isInCombat(){return false;} void addListener(Object o){}
        void reduceCurrentHp(double amount,Creature who,Object skill){added+=amount;}
    }
    static class Npc extends Creature{}
    static class Party { boolean containsPlayer(Player p){return p.party==this;} }
    static class Player extends Creature{
        Party party;boolean online=true;
        Player(int i){id=i;World.all.put(id,this);}
        boolean isSitting(){return false;}void standUp(){} boolean isCastingNow(){return false;}
        WorldObject getTarget(){return null;}int getLevel(){return 50;}String getName(){return "p"+id;}
        double getCurrentHp(){return 100;}double getMaxHp(){return 100;}
        boolean isOnline(){return online;} Party getParty(){return party;}void sendMessage(String s){}
    }
    static class World { static Map<Integer,Player> all=new HashMap<>();static Player getPlayer(int id){return all.get(id);} }
    enum EventType{ON_CREATURE_DAMAGE_RECEIVED}
    record OnCreatureDamageReceived(Creature getAttacker,double getDamage,boolean isDamageOverTime){}
    record ConsumerEventListener(Creature target,EventType type,java.util.function.Consumer<OnCreatureDamageReceived> handle,Object owner){}
    static class SuperChampion{static boolean isSuper(Object boss){return true;}}
    static class PhantomCompanionManager{static void partySay(Object... x){}static void fight(Object... x){}static void pickUpNear(Object p){}}
    static class Rnd{static int get(int x){return 0;}static boolean nextBoolean(){return false;}}
    static class PhantomSpeech{static String line(String s){return s;}static String format(String s,Object... x){return s;}}
    static class PhantomText{static String spotName(String s){return s;}}
    static class PhantomThanatos{static PhantomThanatos getInstance(){return new PhantomThanatos();}void onHunt(Object... x){}}
    static class PhantomClans{
        static PhantomClans getInstance(){return new PhantomClans();}
        void raidKilled(Creature target,String name,int level,boolean epic,boolean champ,Collection<Integer> hunters,Collection<Integer> players){
            wins.add(List.copyOf(hunters));visitors.add(List.copyOf(players));
        }
    }
    static class PhantomGestures{static PhantomGestures getInstance(){return new PhantomGestures();}void onRaidKilled(Object o){}}
    static List<Integer> story=List.of();
    static class PhantomBiography{static PhantomBiography getInstance(){return new PhantomBiography();}void raid(List<Integer> bots,List<Integer> players,String n,boolean epic){story=List.copyOf(players);}}
    static class PhantomRelations{enum Kind{CONTESTED}static PhantomRelations getInstance(){return new PhantomRelations();}void record(Object... x){}}
    static class PhantomQuarrels{static PhantomQuarrels getInstance(){return new PhantomQuarrels();}void about(Object... x){}}
    static class PhantomRivalModel{enum Contest{RAID}}
    static class PhantomRivals{static PhantomRivals getInstance(){return new PhantomRivals();}void contest(Object... x){}}
    static class PhantomNews{static void post(Object... x){}}
    static final Logger LOGGER=Logger.getLogger("mock");
    static final int BUSY_GRACE=100,EPIC_READY=100,EPIC_CALL_GAP=500,EPIC_NO_SHOW=1000,HUNT_TIME=2000,FIGHT_TIME=2000,
        LOOT_TIME=500,FIGHT_REPORT=600,REGROUP_RANGE=600,BOSS_LEASH=500,HUNT_RERALLIES=4,EPIC_RERALLIES=2,
        PARTICIPATION_RANGE=900,PLAYER_LEVEL_GAP=8,CURSE_GAP=8;
    static String[] EPIC_CALL_SHOUTS={"g"},WIN_SHOUTS={"w"},RIVAL_LOST_SHOUTS={"l"};
    Raid _raid=new Raid(),_rival;Watch _watch;long _nextEpic;int _testRivals;
    static List<List<Integer>> wins=new ArrayList<>(),visitors=new ArrayList<>();
    static double added;
    void endWatch(Object... x){}void waitAtRally(Object... x){}
    void finish(Raid r,Player p){if(r==_raid)_raid=_rival;_rival=null;}
    boolean rivalGather(Raid r,Player p,long now){return false;}
    boolean fightsRaid(Raid r){return false;}void fail(Raid r,Player p,String why){r.result="fail";}
    void dismiss(Raid r,Player p,String why,String what){r.result="dismissed";finish(r,p);}
    void shout(Object... x){}String vacancies(Object o){return "";}void callPlayers(Object... x){}
    String tr(String s){return s;}void topUp(Object... x){}
    Admission admission(Raid r,Player leader,Player visitor){return new Admission(r.boss.dead?"dead":null);}
    int armorOf(Raid r){return 0;}void armor(Object... x){}
    String participants(Raid r){return "";}int bossHp(Raid r){return 50;}String alive(Raid r){return "";}
    int minions(Raid r){return 0;}String nameOf(int i){return "";}String state(Player p){return "";}String membersState(Raid r){return "";}
    boolean reRally(Object... x){return false;}void regroup(Object... x){}void assignDuty(Object... x){}
    Object epicTarget(Object... x){return null;}
    // RAID
    public static void main(String[] args) throws Exception{
        LOGGER.setLevel(Level.OFF);
        var p=new Player(1);p.party=new Party();
        var q=new Player(2);q.party=new Party();
        var guest=new Player(3);guest.party=p.party;
        // До конца сбора босс умер или исчез. Из этого нет ни победы, ни фазы добычи.
        for(boolean admission:List.of(false,true))for(boolean died:List.of(true,false)){
            PhantomHuntersConfig.HUNTER_RAID_ADMISSION=admission;
            Check a=new Check();var raid=a._raid;raid.boss.dead=died;raid.boss.spawned=died;
            assert a.drive(p,11)==Drive.DONE;
            assert !"win".equals(raid.result)&&raid.stage!=Stage.LOOT&&wins.isEmpty();
        }
        PhantomHuntersConfig.HUNTER_RAID_ADMISSION=false;
        var gone=new Check();gone._raid.stage=Stage.FIGHT;gone._raid.boss.spawned=false;
        assert gone.drive(p,11)==Drive.DONE&&wins.isEmpty();
        // Соперник мог первым получить тик. Выигравшая группа может уже уйти к тику проигравшей.
        for(var score:new int[][]{{400,400,1},{400,401,2},{401,400,1},{0,0,0}}){
            for(boolean mainFirst : List.of(false,true)){
                var c=new Check();
                Raid a=c._raid,b=c._rival=new Raid();
                b.leaderId=2;b.boss=a.boss;
                a.stage=b.stage=Stage.FIGHT;
                a.damageDone=score[0];b.damageDone=score[1];a.boss.dead=true;
                var x=mainFirst?p:q;var y=mainFirst?q:p;
                c.drive(x,100);
                onBossDamaged(mainFirst?b:a,new OnCreatureDamageReceived(y,700,false));
                c.drive(x,701);c.drive(y,702);
                assert a.damageDone==score[0]&&b.damageDone==score[1];
                assert score[2]==0?wins.isEmpty():wins.equals(List.of(List.of(score[2]))):wins;
                wins.clear();visitors.clear();
            }
        }
        // Выход из рейда до смерти РБ исключает из награды. Находящегося в этой пати учитываем один раз.
        var present=new Player(4);present.party=p.party;guest.party=q.party;
        Check d=new Check();var battle=d._raid;battle.stage=Stage.FIGHT;
        battle.players.addAll(List.of(3,4,5));
        PhantomHuntersConfig.HUNTER_RAID_DAMAGE=4;
        onBossDamaged(battle,new OnCreatureDamageReceived(p,10,false));
        assert added==30&&battle.damageDone==10;
        battle.boss.dead=true;
        onBossDamaged(battle,new OnCreatureDamageReceived(p,170,false));
        assert battle.damageDone==180&&added==30:"последний удар";
        d.drive(p,12);
        assert visitors.equals(List.of(List.of(4)))&&story.equals(List.of(4)):visitors;
        // События урона приходят из пула. Не считаем DOT, постороннего и повторную добавку.
        var v=new Raid();v.members.add(2);v.stage=Stage.FIGHT;v.boss.dead=true;
        onBossDamaged(v,new OnCreatureDamageReceived(guest,700,false));
        onBossDamaged(v,new OnCreatureDamageReceived(q,70,true));
        var gate=new CountDownLatch(1);List<Thread> workers=new ArrayList<>();
        for(int i=0;i<8;i++){
            var e=new OnCreatureDamageReceived(i%2==0?p:q,i%2==0?1:2,false);
            var worker=new Thread(()->{
                try{gate.await();}catch(InterruptedException ex){throw new AssertionError(ex);}
                for(int n=0;n<10000;n++)onBossDamaged(v,e);
            });
            workers.add(worker);worker.start();
        }
        gate.countDown();for(var worker:workers)worker.join();
        assert v.damageDone==120000&&added==30:v.damageDone;
    }
}
"""
