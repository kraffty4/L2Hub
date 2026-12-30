# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проверка .raid без сервера. JDK 17+ из runtime или JAVA_HOME, методы берём из рабочего дерева."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = next(CORE.rglob("PhantomRaid.java"))
CONFIG = next(CORE.rglob("PhantomHuntersConfig.java"))


def method(source, signature):
    """До закрывающей скобки метода на уровне класса включительно."""
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3] + "\n"


class RaidAdmissionTest(unittest.TestCase):
    def test_default_off(self):
        ini = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^HunterRaidAdmission = (.+)$", ini, re.M), ["False"])
        self.assertIn('config.getBoolean("HunterRaidAdmission", false)', CONFIG.read_text(encoding="utf-8"))

    def test_commands(self):
        name = "java.exe" if os.name == "nt" else "java"
        jdks = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            jdks.append(Path(os.environ["JAVA_HOME"]))
        java = next((jdk / "bin" / name for jdk in jdks if (jdk / "bin" / name).exists()), None)
        if java is None:
            self.skipTest("Требуется JDK 17+ в runtime или JAVA_HOME")
        release = java.parent.parent / "release"
        if release.exists():
            version = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8"))
            if version and int(version[1]) < 17:
                self.skipTest("Требуется JDK 17+")
        command = JAVA.with_name("PhantomRaidCommand.java").read_text(encoding="utf-8")
        policy = method(command, "static String teleportError(")
        raid = JAVA.read_text(encoding="utf-8")
        methods = "".join(method(raid, signature) for signature in (
            "private static int curseLevel(", "private record Admission(",
            "private static boolean checked(", "private static boolean inPartyOf(",
            "private static boolean joined(", "private static Admission admission(",
            "private static String joinError(", "synchronized String join(",
            "synchronized String teleport(", "synchronized String html(",
        ))
        constants = re.findall(r"private static final int (?:CURSE_GAP|PLAYER_LEVEL_GAP) = \d+;", raid)
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "RaidTest.java"
            file.write_bytes((WORLD.replace("/*policy*/", policy) + "\n".join(constants) + methods + SCENARIOS).encode())
            result = subprocess.run(
                [str(java), "-ea", "-Dfile.encoding=UTF-8", str(file)], timeout=60,
                capture_output=True, encoding="utf-8", errors="replace",
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("OK", result.stdout)


# Вместо сетевого мира и геодаты задаём состояние пати, охраны и прохода.
WORLD = """
import java.util.*;
class RaidTest {
    static class Location {
        int getX(){return 100;} int getY(){return 200;} int getZ(){return 300;}
    }
    static class Creature extends Location {
        int level=50;
        boolean dead;
        boolean isAlikeDead(){return dead;} boolean isSpawned(){return true;}
        int getLevel(){return level;} int getInstanceId(){return 0;}
    }
    static class Npc extends Creature {}
    static class Monster extends Npc {
        List<Monster> guards=new ArrayList<>();
        boolean hasMinions(){return !guards.isEmpty();}
        Monster getMinionList(){return this;}
        List<Monster> getSpawnedMinions(){return guards;}
    }
    static class GrandBoss extends Monster {}
    static class Party {
        int size=2;
        Set<Player> members=new HashSet<>();
        Player leader;
        Party(Player... players){
            if(players.length>0)leader=players[0];
            for(Player p:players){members.add(p);p.party=this;}
        }
        int getMemberCount(){return size;}
        boolean isLeader(Player p){return leader==p;}
        boolean containsPlayer(Player p){return members.contains(p);}
    }
    static class Player extends Creature {
        int id, trips, paid;
        Party party;
        boolean combat, karma, peace=true;
        boolean isInCombat(){return combat;} boolean isCastingNow(){return false;}
        boolean isInDuel(){return false;} boolean isOnEvent(){return false;}
        boolean isInsideZone(ZoneId zone){return zone==ZoneId.PEACE && peace;}
        int getPvpFlag(){return 0;} boolean isInStoreMode(){return false;}
        Player(int i){id=i;}
        int getObjectId(){return id;} String getName(){return "P"+id;}
        boolean isDead(){return dead;} boolean isOnline(){return true;}
        boolean isInParty(){return party!=null;} Party getParty(){return party;}
        boolean isInOlympiadMode(){return false;}
        void joinParty(Party p){party=p;p.members.add(this);}
        void teleToLocation(Location at, boolean b){trips++;}
    }
    static class World {
        static Player[] team={new Player(0),new Player(1),new Player(2)};
        static Player getPlayer(int id){return team[id];}
    }
    enum Stage { GATHER, FIGHT, LOOT }
    static class Raid {
        int bossLevel=50, leaderId=0;
        Creature boss=new Monster();
        boolean thanatos, epic, playersArrived;
        String result, bossName="RB", place="Hill";
        Location rally=new Location();
        Set<Integer> players=new HashSet<>(), members=Set.of(1);
        Stage stage=Stage.GATHER;
        long stageUntil;
    }
    static class PhantomHuntersConfig {
        static boolean HUNTER_RAID_ADMISSION=true, HUNTER_RAIDS=true;
        static int HUNTER_TELEPORT_FEE=99;
    }
    static class PhantomFares{static long ticket(Player p,Object to){return p.getLevel()>PlayerConfig.MAX_FREE_TELEPORT_LEVEL?PhantomHuntersConfig.HUNTER_TELEPORT_FEE:0;}}
    static class PlayerConfig { static int MAX_FREE_TELEPORT_LEVEL=30; }
    static class GeoEngine { static GeoEngine getInstance(){return new GeoEngine();} }
    static class PhantomPath { static boolean hasFloor(GeoEngine g,int... xy){return true;} }
    static class PhantomWorldNames { static String raid(Creature boss, String fallback) { return "&@27;"; } }
    static class PhantomCompat {
        static boolean open=true;
        static int karma(Player p){return p.karma?1:0;}
        static boolean holdsFlag(Player p){return false;}
        static String BUTTON_BACK="", BUTTON_FORE="";
        static boolean canMoveToTarget(GeoEngine g,int... coords){return open;}
        static int partyMax(){return 9;}
        static int availablePartySlots(Player p){return p.party==null?partyMax()-1:Math.max(0,partyMax()-p.party.getMemberCount());}
        static void newParty(Player p,int mode){new Party(p);}
        static boolean reduceAdena(Player p,int mode,long fee,Player ref,boolean log){p.paid+=fee;return true;}
    }
    enum ZoneId { PEACE, SIEGE, PVP }
    static class CommunityBoardConfig {
        static boolean COMMUNITYBOARD_KARMA_DISABLED=true, COMMUNITYBOARD_PEACE_ONLY=true;
    }
    static class PhantomRaidCommand { /*policy*/ }
    static class PhantomSpeech { static String format(String s,String name){return s;} }
    static class PhantomText { static String spotName(String s){return s;} }
    static class PhantomCompanionManager { static void partySay(Player p,String s){} }
    static class PartyDistributionType { static int RANDOM; }
    static class Rnd { static boolean nextBoolean(){return true;} }
    static class ItemProcessType { static int FEE; }
    static class LOGGER { static void info(String s){} }
    static String tr(String s){return s;}
    static boolean cleric;
    static boolean isHealer(Player p){return p.id==1||(cleric&&p.id==2);}
    static String roleLabel(Player p){return isHealer(p)?", хилер":"";}
    static String vacancies(Player leader,Player p){return "";}
    static Location near(Location at){return at;}
    static String intervalText(){return "";}
    long _nextRaid;
    Raid _raid=new Raid();
"""

SCENARIOS = """
    void denied(Player p,String reason) {
        int trips=p.trips, paid=p.paid;
        assert teleport(p).contains(reason) : reason;
        assert p.trips==trips && p.paid==paid;
        assert !html(p).contains("bypass voice .raid go");
    }
    public static void main(String[] args) {
        new RaidTest().run();
        System.out.println("OK");
    }
    void run() {
        Player leader=World.team[0], healer=World.team[1], p=World.team[2];
        new Party(leader,healer);
        leader.level=healer.level=54;
        assert admission(_raid,leader,null).problem()==null && _raid.players.isEmpty();
        p.level=39;
        assert join(p).contains("40–58");
        p.level=40;
        assert html(p).contains("bypass voice .raid join");
        assert html(p).contains("&@27;");
        denied(p,".raid join");
        p.level=58;
        leader.party.size=9;
        assert join(p).contains("полная");
        leader.party.size=2;
        assert join(p)==null;
        p.combat=true;
        denied(p,"в бою");
        p.combat=false;
        p.peace=false;
        denied(p,"мирной зоны");
        p.peace=true;
        p.karma=true;
        denied(p,"кармой");
        p.karma=false;
        assert html(p).contains("100, 200, 300") && html(p).contains("bypass voice .raid go");
        assert teleport(p)==null && p.trips==1 && p.paid==99;
        _raid.stage=Stage.LOOT;
        denied(p,"закрыт");
        _raid=new Raid();
        p.level++;
        denied(p,"слишком высок");
        p.party=null;
        assert join(p).contains("слишком высок");
        Monster guard=new Monster();
        guard.level=48;
        ((Monster)_raid.boss).guards.add(guard);
        p.level=57;
        assert join(p).contains("охрана ур. 48");
        p.level=56;
        assert join(p)==null;
        guard.level=47;
        denied(p,"40–55");
        guard.level=48;
        healer.party=null;
        denied(p,"хилер");
        healer.party=leader.party;
        healer.level=57;
        denied(p,"P1");
        healer.level=54;
        healer.dead=true;
        denied(p,"хилер");
        // Живой игрок сам лекарь: рейду есть кому лечить, и в пати его берут именно поэтому.
        cleric=true;
        assert admission(_raid,leader,null).problem()==null;
        p.party=null;
        assert admission(_raid,leader,null).problem()!=null;
        assert join(p)==null;
        p.dead=true;
        assert admission(_raid,leader,null).problem()!=null;
        p.dead=false;
        cleric=false;
        healer.dead=false;
        PhantomCompat.open=false;
        denied(p,"нет пути");
        PhantomCompat.open=true;
        p.party=new Party();
        denied(p,".raid join");
        p.party=leader.party;
        assert teleport(p)==null && p.trips==2 && p.paid==198;
        GrandBoss epic=new GrandBoss();
        epic.guards.add(guard);
        assert curseLevel(epic)==58;
        _raid.boss.dead=true;
        denied(p,"закрыт");
        p.party=null;
        p.level=70;
        PhantomHuntersConfig.HUNTER_RAID_ADMISSION=false;
        assert teleport(p)==null && p.trips==3;
    }
}
"""
