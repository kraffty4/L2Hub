# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Смерть охотника в инстансе. Настоящий обработчик, вместо мира заглушки."""
from pathlib import Path
import unittest

from l2hub.patching import apply_file, parse_patch

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source


def fixture():
    methods = (
        "private static HuntSpot deathSpot(", "private static String deathPlace(", "private static void leaveRoom(",
        "private static String statusSpot(", "private void died(", "private static boolean waitForRevive(", "private void track(",
    )
    code = "\n".join(method("HunterManager", head) for head in methods)
    think = method("HunterManager", "private void think(Hunter hunter,")
    start = think.index("\t\tif ((hunter.lastFall != null)")
    end = think.index("\n", think.index("track(hunter, player, now);", start))
    room = source("InstanceDeath")
    code += "\n" + room[room.index("record PhantomInstanceDeath"):]
    return WORLD.replace("// CODE", code).replace("// TICK", think[start:end])


class InstanceDeaths(unittest.TestCase):
    def test_death_and_return(self):
        """Два тика одной смерти, два разных падения, ведомый, живой лидер, поле и разрыв серии."""
        run_java(self, fixture())

    def test_companion_and_epilogue_defer_to_hunter(self):
        text = source("CompanionManager")
        self.assertEqual(text.count("phantom.reviveAnswer(1);"), 2)
        for signature in ("private void think(Companion ", "private static void carryOn("):
            body = method("CompanionManager", signature)
            guard = "if (phantom.isReviveRequested() && !PhantomInstanceDeath.handles(phantom))"
            self.assertLess(body.index(guard), body.index("phantom.reviveAnswer(1);"))
        epilogue = source("Resurrection", "epilogue")
        self.assertLess(epilogue.index("if(PhantomInstanceDeath.handles(player))return;"), epilogue.index("player.reviveAnswer(1);"))

    def test_epilogue_party_priority_and_room_change(self):
        """В Эпилоге над общим think стоит проверка приглашения в клановую группу."""
        root = Path(__file__).resolve().parents[2]
        name = "java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java"
        data = (root / "phantoms/core" / name).read_bytes()
        for patch in sorted((root / "patches/epilogue").glob("*.patch")):
            raw = patch.read_bytes()
            if name.encode() in raw:
                for change in parse_patch(raw):
                    if change.path == name:
                        data = apply_file(data, change)
        code = data.decode().split("private void think(Hunter hunter,", 1)[1].split("\n\t}", 1)[0]
        self.assertLess(code.index("ClanPartyPriority.process("), code.index("played(hunter, player, now)"))
        self.assertLess(code.index("played(hunter, player, now)"), code.index("hunter.lastFall.room()"))
        self.assertLess(code.index("hunter.lastFall.room()"), code.index("track(hunter, player, now)"))

    def test_template_names(self):
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            body = method("Compat", "static String instanceName(", cid)
            name = "getInstanceName" if cid in ("classic_tales", "ess_crow") else "getInstanceIdName"
            self.assertIn(f"InstanceManager.getInstance().{name}(templateId)", body, cid)


WORLD = r"""
class Check {
    static class Log {String line; void info(String s){line=s;}}
    static final Log LOGGER = new Log();
    static final long SLAIN_TIME=10000, SHY_TIME=60000, PARTY_DEATH_WAIT=120000;
    static final int RANGE=900;
    enum Phase {HUNT, PARTY, TOWN}
    enum TeleportWhereType {TOWN}
    record Location(int z){int getZ(){return z;}}
    record Instance(int id){int getTemplateId(){return id;}}
    static class InstanceManager {
        static InstanceManager getInstance(){return new InstanceManager();}
        Instance getInstance(int id){return id==999?null:new Instance(id==31?69:134);}
    }
    static class HuntSpot {
        int min=77,max=78,radius=900;String name="Ketra";Location entry=new Location(-10900);
    }
    static class Choice {
        int deaths; boolean started=true, away;
        void result(boolean ok,String why){}
        void track(long now,String where,boolean party){}
    }
    static class Hunter {
        int enemyId,shy;long lastDeath,deadSince,leapSince,slainAt,awayAt,shyUntil,walkBackUntil,landedAt;
        boolean leftTown,leftPack,landedPack,redOut,redMove,needBuff,leapPays;
        boolean guest;
        Object template,redAvoid;
        HuntSpot spot=new HuntSpot(),landedSpot=spot;
        PhantomInstanceDeath lastFall;
        Choice lastChoice=new Choice(),choice;
        Phase phase=Phase.HUNT;
        Deque<Long> deaths=new ArrayDeque<>();
        PhantomRetreat retreat=new PhantomRetreat();
    }
    static class PhantomRetreat {void reset(){}}
    static class Party {
        Player leader;
        List<Player> members=new ArrayList<>();
        Party(Player... people){leader=people[0];for(Player p:people){members.add(p);p.party=this;}}
        boolean isLeader(Player p){return leader==p;}
        int getMemberCount(){return members.size();}
        List<Player> getMembers(){return members;}
        void changePartyLeader(String s){leader=members.stream().filter(p->p.name.equals(s)).findFirst().orElseThrow();}
    }
    static class Player {
        String name; Party party;
        int room=32,x=21584,y=-174878,z=-10899,accepted,refused,towns;
        boolean dead=true,offered,pet,pending,rift,lobby,live,event,stadium,personal;
        double distance; HuntSpot near;
        Player(String name){this.name=name;}
        int getInstanceId(){return room;} int getX(){return x;} int getY(){return y;} int getZ(){return z;}
        int getLevel(){return 78;} String getName(){return name;}
        boolean isDead(){return dead;}
        boolean isInParty(){return party!=null;} Party getParty(){return party;}
        boolean isOnEvent(){return event;} boolean isInOlympiadMode(){return stadium;}
        boolean isRevivingPet(){return pet;} boolean isReviveRequested(){return offered;}
        double calculateDistance2D(Location at){return distance;}
        void reviveAnswer(int answer){
            assert offered && dead;
            offered=false;
            if(pet){pet=false;return;}
            if(answer==1){accepted++;dead=false;}else refused++;
        }
        void setIsPendingRevive(boolean p){pending=p;}
        void teleToLocation(Location loc,boolean offset){
            assert room==0 && pending && dead && !offered;
            pending=false;dead=false;towns++;
        }
    }
    // CODE

    void tick(Hunter hunter,Player player,long now){
        // TICK
        if(player.dead)died(hunter,player,now);
    }

    static class PhantomCompat {
        static boolean inRift(Player p){return p.rift;}
        static boolean inRiftWaitingRoom(Player p){return p.lobby;}
        static String instanceName(int template){return template==134?"Kamaloka (Labyrinth)":"Kamaloka (Hall)";}
        static void setInstanceId(Player p,int id){p.room=id;}
        static int deathPenalty(Player p){return 0;}
    }
    static class PhantomText {static String spotName(String s){return s;}}
    static class PhantomSupport {static final int SUPPORT_RANGE=RANGE;}
    static class PhantomPartyLead {
        static boolean leads(Player p){return p.party!=null && p.party.leader==p;}
        static void leaveTo(Player p){for(Player member:p.party.members)if(member.live){p.party.leader=member;return;}}
    }
    static class PhantomFavors {
        enum Favor {REVIVE}
        static int asked;
        static PhantomFavors getInstance(){return new PhantomFavors();}
        void onDead(Player p,Object t,long now){asked++;}
        boolean holds(Player p,Favor f,long now){return false;}
    }
    static class PhantomRelations {
        static int thanks; static long cast;
        static boolean isHunter(Player p){return !p.live && !p.personal;}
        static PhantomRelations getInstance(){return new PhantomRelations();}
        void revived(Player p){assert !p.dead;thanks++;}
        void clearRevive(Player p){cast=0;}
        long reviveCastUntil(Player p){return cast;}
    }
    static class PhantomRaid {
        static PhantomRaid getInstance(){return new PhantomRaid();}
        Object raidOf(Player p){return null;} boolean justLeft(Player p,long now){return false;}
    }
    static class PhantomEvents {
        static PhantomEvents getInstance(){return new PhantomEvents();}
        boolean isBusy(Player p){return false;}
    }
    static class PhantomNewYear {
        static PhantomNewYear getInstance(){return new PhantomNewYear();}
        boolean isGuest(Player p){return false;}
    }
    static class PhantomHunterParty {
        static PhantomHunterParty getInstance(){return new PhantomHunterParty();}
        void fell(Player p,long now){}
    }
    static class PhantomCompanionManager {
        static int releases;
        static PhantomCompanionManager getInstance(){return new PhantomCompanionManager();}
        void release(Object t,boolean quiet){assert quiet;releases++;}
    }
    static class PhantomNear {
        static PhantomNear getInstance(){return new PhantomNear();}
        void drop(Player p){}
        static HuntSpot spotOf(Player p,HuntSpot s){assert p.room==0 && !p.rift;return p.distance>1500?p.near:s;}
    }
    static class MapRegionData {
        static MapRegionData getInstance(){return new MapRegionData();}
        Location getTeleToLocation(Player p,TeleportWhereType type){return new Location(0);}
    }
    static class PhantomHunterOutfit {static int behindLevels(Player p){return 0;}}
    static class PhantomTownRoads {static void died(int x,int y,int z,int level,boolean pack){throw new AssertionError();}}
    static class PhantomTrouble {static int calls;static void died(Player p,String name){calls++;}}
    static class PhantomLandings {
        static final int SOON=60000;
        static void died(HuntSpot s,boolean pack,long now){}
    }
    static class PhantomPacks {static double pack(HuntSpot s){return 2;}}
    static class PhantomHuntersConfig {static final int HUNTER_REVIVE_WAIT=0,HUNTER_RESPAWN_DELAY=10;}
    static class PhantomRed {static boolean is(Player p){return false;}}
    static int nextShy(int shy,int behind){return shy+1;}
    static int shy(Hunter h,long now){return h.shy;}
    static boolean onSpot(Hunter h){return true;}
    static void deathsHour(Hunter h,long now){}
    static String attackersText(Player p){return "nobody in sight";}
    static void endFight(Hunter h,Player p){}
    static void stop(Player p){}
    static boolean reviverNear(Player p){return false;}
    static void prepareClanInvite(Object t,Player p){}
    static void forgetRoad(Hunter h){}
    static void enterTown(Hunter h,Player p,long now,String reason){h.phase=Phase.TOWN;}

    void first(Hunter h,Player p){
        tick(h,p,48503);
        assert h.deaths.size()==1 && h.lastFall!=null;
        assert !LOGGER.line.contains("Ketra") && !LOGGER.line.contains("landed") && !LOGGER.line.contains("pack ");
        tick(h,p,49000);
        assert h.deaths.size()==1 && p.towns==0 && p.dead;
        p.pet=p.offered=true;tick(h,p,50000);
        assert p.dead && h.deadSince==48503 && h.deaths.size()==1;
        p.offered=true;tick(h,p,63011);
        assert !p.dead && p.accepted==1 && h.deadSince==0;
        assert h.shy==0 && h.lastChoice.away && h.lastChoice.deaths==0;
    }
    void repeat(boolean member,boolean human,boolean rift){
        Player p=new Player("mage"),mate=new Player("mate"),last=new Player("last");
        last.live=human;
        Party team=member?new Party(mate,p,last):new Party(p,mate,last);
        Hunter h=new Hunter();
        if(member)h.phase=Phase.PARTY;
        if(rift){p.room=0;p.rift=true;}
        h.landedAt=1;
        int before=PhantomRelations.thanks, releases=PhantomCompanionManager.releases;
        first(h,p);
        assert statusSpot(h,p).equals(rift?"Dimensional Rift":"Kamaloka (Labyrinth)");
        if(rift)assert LOGGER.line.contains("Dimensional Rift");
        else assert LOGGER.line.contains("Kamaloka (Labyrinth) (instance 32, template 134)");
        int calls=PhantomFavors.asked;
        p.x=21505;p.dead=true;p.offered=!member;
        PhantomRelations.cast=150000;
        tick(h,p,72009);
        assert p.towns==1 && !p.dead && p.accepted==1 && p.refused==(member?0:1);
        assert h.deaths.size()==2 && h.lastFall==null && h.phase==Phase.TOWN && h.spot==null;
        assert h.shy==0 && PhantomFavors.asked==calls && PhantomRelations.cast==0;
        assert PhantomRelations.thanks==before+1 && PhantomCompanionManager.releases==releases+1;
        assert team.leader==(member||!human?mate:last);
        assert LOGGER.line.contains("second death here");
    }
    void different(){
        for(int i=0;i<5;i++){
            Player p=new Player("mage");Hunter h=new Hunter();
            first(h,p);
            switch(i){
                case 0 -> p.room=31;
                case 1 -> p.room=33; // Тот же шаблон, другой экземпляр.
                case 2 -> p.x+=RANGE+1;
                case 3 -> p.z-=401;
                case 4 -> {p.room=0;tick(h,p,64500);p.room=32;}
            }
            p.dead=p.offered=true;tick(h,p,72009);tick(h,p,75008);
            assert p.accepted==2 && p.towns==0 && h.deaths.size()==2;
        }
    }
    void field(){
        Player p=new Player("member");p.room=0;p.distance=145039;
        Hunter h=new Hunter();h.phase=Phase.PARTY;
        p.near=new HuntSpot();p.near.name="Pagan Temple";
        for(int i=0;i<3;i++){
            p.dead=p.offered=true;assert statusSpot(h,p).equals("Pagan Temple");tick(h,p,40000+10000*i);tick(h,p,42000+10000*i);
            assert LOGGER.line.contains("Pagan Temple") && !LOGGER.line.contains("Ketra");
        }
        assert p.accepted==3 && p.towns==0 && h.lastFall==null;
        assert h.lastChoice.away && h.lastChoice.deaths==0;
        p.near.entry=new Location(200);
        p.dead=true;assert deathSpot(p,h.spot)==null && statusSpot(h,p).isEmpty();
        p.distance=0;h.phase=Phase.HUNT;p.dead=true;h.lastChoice=new Choice();
        tick(h,p,85000);
        assert LOGGER.line.contains("Ketra") && h.shy==1 && PhantomTrouble.calls==1;
        assert !h.lastChoice.away && h.lastChoice.deaths==1;
        tick(h,p,96000);assert p.towns==1;
    }
    public static void main(String[] args){
        Check c=new Check();
        c.repeat(false,false,false);c.repeat(false,true,false);c.repeat(true,true,false);c.repeat(true,false,true);
        c.different();c.field();
        Player p=new Player("mage");
        assert PhantomInstanceDeath.handles(p);
        p.live=true;assert !PhantomInstanceDeath.handles(p);
        p.live=false;p.personal=true;assert !PhantomInstanceDeath.handles(p);
        p.personal=false;p.stadium=true;assert !PhantomInstanceDeath.handles(p);
        p.stadium=false;p.event=true;assert !PhantomInstanceDeath.handles(p);
        p.event=false;p.room=999;assert PhantomInstanceDeath.at(p).location(true).contains("999");
        p.room=0;assert !PhantomInstanceDeath.handles(p);
        p.rift=true;assert PhantomInstanceDeath.handles(p);
        p.lobby=true;assert !PhantomInstanceDeath.handles(p);
        var a=new PhantomInstanceDeath(32,0,0,0);
        assert new PhantomInstanceDeath(32,540,720,-400).repeats(a);
        assert !new PhantomInstanceDeath(32,640,640,0).repeats(a);
        assert !a.repeats(null);
    }
}
"""
