# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Занять последнее место в рейде может живой игрок. Настоящие проверки рейда без мира и БД."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.guest_stub import with_guests


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def method(source, signature):
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3]


def run_java(test, name, source):
    homes = list((ROOT / "runtime").glob("jdk-*"))
    if os.getenv("JAVA_HOME"):
        homes.insert(0, Path(os.environ["JAVA_HOME"]))
    exe = "java.exe" if os.name == "nt" else "java"
    java = next((d / "bin" / exe for d in homes if (d / "bin" / exe).is_file()), None)
    if java is None:
        test.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
    with tempfile.TemporaryDirectory() as tmp:
        file = Path(tmp) / (name + ".java")
        file.write_text(with_guests(source), encoding="utf-8")
        result = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", str(file)], timeout=90,
                                capture_output=True, encoding="utf-8", errors="replace")
        test.assertEqual(result.returncode, 0, result.stdout + result.stderr)


class RaidReservationTest(unittest.TestCase):
    def test_composition_and_invites(self):
        raid = (PACKAGE / "PhantomRaid.java").read_text(encoding="utf-8")
        invites = (PACKAGE / "PhantomCompanionManager.java").read_text(encoding="utf-8")
        self.assertEqual(raid.count("members.subList(0, Math.min(members.size(), maxSize - 1))"), 2)
        self.assertIn("maxSize = hunterLimit(epic ?", raid)
        self.assertIn("maxSize = hunterLimit(PhantomHuntersConfig.HUNTER_RAID_MAX)", raid)
        self.assertIn("reservedForPlayer(requestor)", method(invites, "public synchronized void onInvited("))
        code = "\n".join(method(raid, signature) for signature in (
            "private static int hunterLimit(int configured)", "private static int hunterLimit(int configured, int seats)", "boolean reservedForPlayer(", "private Raid ledBy(",
            "private record Admission(", "private static String joinError(",
            "private static boolean inPartyOf(", "private static boolean joined(", "synchronized String teleport(",
        ))
        model = (PACKAGE / "PhantomTripModel.java").read_text(encoding="utf-8")
        code += "\nstatic class PhantomTripModel {" + method(model, "static boolean reserved(") + "}"
        run_java(self, "PhantomRaid", WORLD.replace("// METHODS", code))


WORLD = r"""
import java.util.*;
public class PhantomRaid {
    static class Party {
        List<Player> members = new ArrayList<>();
        List<Player> getMembers() { return members; }
        int getMemberCount() { return members.size(); }
        boolean containsPlayer(Player p) { return members.contains(p); }
        Player add(Player p) { members.add(p); p.party = this; return p; }
    }
    static class Player {
        Party party;
        int id, adena = 30000, moved;
        boolean human;
        Player(int n) { id = n; }
        int getObjectId() { return id; }
        int getLevel() { return 70; }
        Party getParty() { return party; }
        boolean isOnline() { return true; }
        boolean isInParty() { return party != null; }
        boolean isInOlympiadMode() { return false; }
        String getName() { return "test"; }
        void teleToLocation(int place, boolean ignored) { moved++; }
    }
    enum Stage { GATHER, FIGHT, LOOT }
    enum ItemProcessType { FEE }
    static class Watch { int leaderId = 1; String endText; }
    static class Raid {
        int leaderId = 1, bossLevel, rally, seats = 1;
        Set<Integer> players = new HashSet<>();
        String result, bossName;
        Stage stage = Stage.GATHER;
    }
    static class PhantomRaidCommand { static String teleportError(Player p) { return null; } }
    static class PhantomFares{static long ticket(Player p,Object to){return p.getLevel()>PlayerConfig.MAX_FREE_TELEPORT_LEVEL?PhantomHuntersConfig.HUNTER_TELEPORT_FEE:0;}}
    static class PlayerConfig { static int MAX_FREE_TELEPORT_LEVEL = 40; }
    static class PhantomHuntersConfig { static int HUNTER_TELEPORT_FEE = 15000; }
    static class PhantomCompat {
        static int limit;
        static int partyMax() { return limit; }
        static int availablePartySlots(Player p) { return p.party == null ? limit - 1 : Math.max(0, limit - p.party.getMemberCount()); }
        static boolean reduceAdena(Player p, ItemProcessType type, long fee, Player other, boolean notify) {
            p.adena -= fee; return true;
        }
    }
    static class World {
        static Player leader;
        static Player getPlayer(int id) { return leader; }
    }
    static class LOGGER { static void info(String line) {} }
    boolean admission;
    boolean checked(Raid r) { return admission; }
    static final int CURSE_GAP = 8;
    Admission admission(Raid r, Player p, Player visitor) { return new Admission(1,80,null); }
    int near(int where) { return where; }
    static String tr(String text) { return text; }
    static boolean live(Player player) { return player.human; }
    Raid _raid, _rival;
    Watch _watch;
    int _formingLeader, _formingSeats = 1;
    // METHODS
    public static void main(String[] args) {
        for (int n : new int[] {9, 5}) new PhantomRaid().check(n);
    }
    void check(int n) {
        PhantomCompat.limit = n;
        assert hunterLimit(9) == n - 1 && hunterLimit(99) == n - 1 && hunterLimit(3) == 3;
        Party party = new Party();
        Player leader = World.leader = party.add(new Player(1));
        _raid = new Raid();
        for (int i=2; i<=hunterLimit(9); i++) {
            assert !reservedForPlayer(leader);
            party.add(new Player(i));
        }
        assert reservedForPlayer(leader);
        _rival = _raid; _raid = null;
        assert reservedForPlayer(leader);
        _rival = null;
        assert !reservedForPlayer(leader);
        _watch = new Watch();
        assert reservedForPlayer(leader);
        _watch = null; _formingLeader = 1;
        assert reservedForPlayer(leader);
        _formingLeader = 0; _raid = new Raid();
        _raid.stage = Stage.FIGHT;
        assert !reservedForPlayer(leader);
        _raid.stage = Stage.GATHER;
        // Эпик держит несколько мест: каждый вступивший живой занимает своё, остальные ждут следующих.
        if (n == 9) {
            _raid.seats = 3;
            Party epic = new Party();
            Player boss = World.leader = epic.add(new Player(1));
            for (int i = 2; i <= hunterLimit(9, 3); i++) { assert !reservedForPlayer(boss); epic.add(new Player(i)); }
            assert epic.members.size() == 6;
            for (int i = 0; i < 2; i++) {
                assert reservedForPlayer(boss) : i;
                Player friend = new Player(20 + i);
                friend.human = true;
                epic.add(friend);
            }
            assert reservedForPlayer(boss);
            _raid.seats = 2;
            assert !reservedForPlayer(boss); // обещанные места заняты: последнее можно и пешке
            _raid.seats = 1;
            World.leader = leader;
        }
        Player member = party.members.get(1);
        member.human = true;
        assert !reservedForPlayer(leader);
        member.human = false;
        Player visitor = new Player(11);
        visitor.human = true;
        assert reservedForPlayer(leader) && joinError(visitor,leader) == null;
        party.add(visitor);
        _raid.players.add(11);
        Player late = new Player(12);
        late.human = true;
        late.party = party;
        assert !inPartyOf(late,leader);
        late.party = null;
        for (boolean checked : new boolean[] {false, true}) {
            admission = checked;
            assert joinError(late,leader).equals("Пати рейда полная.");
            assert teleport(late).equals("Пати рейда полная.");
            assert late.adena == 30000 && late.moved == 0;
            assert teleport(visitor) == null;
        }
        assert visitor.adena == 0 && visitor.moved == 2;
        _raid.stage = Stage.LOOT;
        assert teleport(visitor) != null && visitor.moved == 2 && visitor.adena == 0;
    }
}
"""
