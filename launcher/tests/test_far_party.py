"""F2. Настоящий поиск цели и таймер ухода, подставной мир и часы, без клиента и БД."""

import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
FAR = next(CORE.rglob("PhantomFarParty.java"))


def method(source, signature):
    start = source.index("\tprivate static " + signature)
    return source[start:source.index("\n\t}", start) + 3]


class FarPartyTest(unittest.TestCase):
    def test_default_off(self):
        ini = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^HunterFarParty = (.+)$", ini, re.M), ["False"])
        config = next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf-8")
        self.assertIn('HUNTER_FAR_PARTY = config.getBoolean("HunterFarParty", false)', config)

    def test_search_and_accounting(self):
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.append(Path(os.environ["JAVA_HOME"]))
        binaries = [path / "bin" / ("java.exe" if os.name == "nt" else "java") for path in jdks]
        java = next((path for path in binaries if path.exists()), None)
        if not java:
            self.skipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
        release = java.parent.parent / "release"
        if release.exists():
            version = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8"))
            if version and int(version[1]) < 17:
                self.skipTest("Требуется JDK 17+")
        source = FAR.with_name("PhantomCompanionManager.java").read_text(encoding="utf-8")
        constants = re.findall(r"private static final (?:int|long) (?:CHASE_LEASH|TICK_INTERVAL|HUNT_\w+) = \d+;", source)
        policy = FAR.read_text(encoding="utf-8").split("final class PhantomFarParty", 1)[1]
        methods = [method(source, signature) for signature in (
            "Creature chooseEnemy(", "boolean huntEmpty(", "boolean targetedByParty(",
            "boolean takenByOthers(", "boolean isEnemy(Player phantom, Monster monster)",
            "boolean isEnemy(Player phantom, Monster monster,", "boolean attacksUs(",
            "boolean isPartiedWith(Player viewer, Player phantom)",
        )]
        code = WORLD + "\n".join(constants + methods) + CASES + "\nstatic final class PhantomFarParty" + policy + "\n}"
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "FarTest.java"
            file.write_bytes(code.encode())
            for scenario in ("baseline", "far", "guards", "return", "restart", "normal", "rare", "normal-resume", "rare-resume"):
                with self.subTest(scenario=scenario):
                    run = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", file, scenario],
                                         cwd=folder, timeout=60, capture_output=True, encoding="utf-8", errors="replace")
                    self.assertEqual(run.returncode, 0, run.stderr)
                    self.assertIn("OK", run.stdout)


WORLD = """
import java.util.*;
import java.lang.ref.WeakReference;
class FarTest {
    static class System { static long currentTimeMillis(){return now;} }
    static long now=100000;
    static int geo, checks;
    static class WorldObject {
        int id, x;
        int getX(){return x;} int getY(){return 0;} int getZ(){return 0;} int getObjectId(){return id;}
    }
    static class Creature extends WorldObject {
        boolean dead, moving, combat;
        int getLevel(){return 50;} boolean isMoving(){return moving;} boolean isInCombat(){return combat;}
        boolean isDead(){return dead;} int calculateDistance2D(WorldObject b){return Math.abs(b.x-x);}
    }
    static class Player extends Creature {
        Party party;
        boolean request, casting, trade, raid;
        int xp, loot, cost, seconds;
        Player(int i, int pos){id=i; x=pos;}
        Party getParty(){return party;} boolean isInParty(){return party!=null;}
        boolean isOnline(){return true;} boolean isAttackingNow(){return false;}
        boolean isCastingNow(){return casting;} boolean isTeleporting(){return false;}
        WorldObject getTarget(){return null;} int getInstanceId(){return 0;}
        boolean isProcessingRequest(){return request;} boolean isProcessingTransaction(){return trade;}
    }
    static class Party {
        List<Player> members;
        Party(Player... values){members=List.of(values);for(Player p:members)p.party=this;}
        List<Player> getMembers(){return members;} Player getLeader(){return members.get(0);}
        boolean containsPlayer(Player p){return members.contains(p);}
    }
    enum Intention { ATTACK }
    enum ZoneId { PEACE }
    static class Monster extends Creature {
        boolean visible;
        Player victim;
        Monster(int i,int pos){id=i;x=pos;}
        boolean isAlikeDead(){return dead;} boolean isRaid(){return false;}
        boolean isFakePlayer(){return false;} boolean isAutoAttackable(Player p){return true;}
        boolean isInsideZone(ZoneId z){return false;} Monster getAI(){return this;}
        Intention getIntention(){return null;}
    }
    static class World {
        static List<Player> players=new ArrayList<>();
        static List<Monster> mobs=new ArrayList<>();
        static List<Player> getPlayers(){checks++;return players;}
        static List<Monster> getVisibleObjectsInRange(Player p,Class<Monster> c,int r){
            return mobs.stream().filter(m->p.calculateDistance2D(m)<=r).toList();
        }
    }
    static class Services {
        static Services getInstance(){return new Services();}
        boolean isPhantom(Player p){return p.id<100;} boolean isTestPlayer(Player p){return false;}
        boolean isBusy(Player p){return false;} boolean holds(Player p){return p.trade;}
        boolean isLeader(Player p){return p.id<100;}
        Object raidOf(Player p){return p.raid ? p:null;} Creature companionTarget(Player p){return null;}
        boolean canSeeTarget(Player p,Monster m){geo++;return m.visible;}
    }
    static class PhantomManager extends Services {}
    static class PhantomNear extends Services {}
    static class PhantomTrade extends Services {}
    static class PhantomHunterParty extends Services {}
    static class PhantomEvents extends Services {}
    static class PhantomRaid extends Services {}
    static class GeoEngine extends Services {}
    static class PhantomRelations {static boolean isHunter(Player p){return p.id<100;}}
    static class PhantomFocus {static int NEAR_RANGE=2500;}
    static class PhantomHunterOutfit {static Player victimOf(Monster m){return m.victim;}}
    static class PhantomHuntersConfig {static boolean HUNTER_COMBAT_FIXES, HUNTER_FAR_PARTY;}
    static class PhantomPartyConfig {static int PHANTOM_ASSIST_RANGE=1000, PHANTOM_DEFEND_RANGE=900;}
    enum Mode { HUNT, ASSIST, STAY }
    static class Companion {boolean hunter=true; Mode mode=Mode.HUNT;long huntEmptySince;}
    static Creature pvpEnemy(boolean a,boolean b,Player p,Player o){return null;}
    static Monster selfAttacker(Player p){return null;}
    static boolean ownerTargetIsMine(Player p,Player o,Monster m){return true;}
"""

CASES = """
    static Player leader=new Player(1,0), hunter=new Player(2,200), first=new Player(101,9000), second=new Player(102,9000);
    static Companion companion=new Companion();
    static Creature step(int expected){
        now+=1000;
        int before=geo;
        Creature result=chooseEnemy(companion,hunter,leader);
        assert geo-before==expected : (geo-before)+" != "+expected+" at "+now;
        return result;
    }
    public static void main(String[] args) throws Exception {
        String scenario=args[0];
        boolean far=!scenario.equals("baseline") && !scenario.startsWith("normal");
        PhantomHuntersConfig.HUNTER_FAR_PARTY=far;
        new Party(leader,hunter);
        World.players.addAll(List.of(leader,hunter,first,second));
        for(int i=0;i<8;i++)World.mobs.add(new Monster(i+20,600+i));
        Monster mob=World.mobs.get(0);
        switch(scenario){
            case "baseline", "far" -> {
                // Восемь закрытых целей одновременно в радиусе защиты и поиска. Считаем обе проверки.
                for(int t=0;t<=15;t++){
                    assert step(far && t<13 && t%2==1 ? 8:16)==null;
                    assert huntEmpty(companion,leader,now)==(t==15);
                }
                assert geo==(far?208:256);
                assert checks==(far?6:0);
            }
            case "guards" -> {
                step(16);step(8);
                for(int i=0;i<7;i++){
                    step(16);
                    hunter.combat=i==0;leader.casting=i==1;hunter.request=i==2;leader.trade=i==3;
                    leader.dead=i==4;hunter.raid=i==5;leader.moving=i==6;
                    step(i==6?8:16);
                    hunter.combat=leader.casting=hunter.request=leader.trade=leader.dead=hunter.raid=leader.moving=false;
                }
                step(16);new Party(leader,hunter);step(16);
                step(16);leader.x++;step(16);
                mob.visible=true;mob.x++;assert step(9)==mob;
                mob.combat=true;mob.victim=leader;assert step(8)==mob;
            }
            case "return" -> {
                step(16);second.x=2700;mob.visible=true;assert step(16)==mob;
                second.x=9000;mob.visible=false;step(9);first.x=-2500;assert step(16)==null;
                first.x=9000;step(8);
                Player l=new Player(5,0), h=new Player(6,100);new Party(l,h);
                int before=geo;
                for(int i=0;i<2;i++)chooseEnemy(new Companion(),h,l);
                assert geo-before==32;
                step(16);
                Player recruit=new Player(7,300);
                recruit.party=hunter.party;
                hunter.party.members=List.of(leader,hunter,recruit);
                step(16);
            }
            case "normal", "rare", "normal-resume", "rare-resume" -> {
                // Упрощённая ведомость мира, привязанная к настоящему выбору цели.
                // Один предмет и расход за убийство. Файл переносит игрока в следующую JVM.
                var path=java.nio.file.Path.of(far?"rare.txt":"normal.txt");
                boolean resume=scenario.endsWith("-resume");
                if(resume){
                    now+=86400000;
                    try(Scanner in=new Scanner(path)){
                        hunter.xp=in.nextInt();hunter.loot=in.nextInt();hunter.cost=in.nextInt();hunter.seconds=in.nextInt();
                        mob.dead=in.nextBoolean();
                    }
                    assert mob.dead && hunter.xp==100 && hunter.loot==1 && hunter.cost==3 && hunter.seconds==6;
                }
                var party=hunter.party;
                for(int t=0;t<6;t++){
                    now+=1000;
                    hunter.seconds++;
                    first.x=t==2?0:9000;
                    second.x=t==5?2700:9000;
                    if(t==5)mob.visible=true;
                    Creature target=chooseEnemy(companion,hunter,leader);
                    assert (target!=null)==(!resume && t==5);
                    if(target!=null){
                        assert target==mob && !target.dead;
                        target.dead=true;
                        hunter.xp+=100;hunter.loot++;hunter.cost+=3;
                    }
                    assert hunter.party==party && party.getMembers().equals(List.of(leader,hunter));
                    assert World.mobs.size()==8;
                }
                assert hunter.xp==100 && hunter.loot==1 && hunter.cost==3 && hunter.seconds==(resume?12:6);
                if(!resume)java.nio.file.Files.writeString(path,hunter.xp+" "+hunter.loot+" "+hunter.cost+" "+hunter.seconds+" "+mob.dead);
            }
            case "restart" -> {
                step(16);now+=86400000;step(16);
                PhantomHuntersConfig.HUNTER_FAR_PARTY=false;step(16);step(16);
            }
        }
        java.lang.System.out.println("OK "+scenario+" geo="+geo+" proximity="+checks);
    }
"""
