"""Саппорт просится в пати сам: к живому рядом, криком — только если слышно, и не чаще промежутка. Настоящий PhantomSupportCalls."""
import unittest

try:
    from .test_party_roles import body, plain, run_java
except ImportError:
    from test_party_roles import body, plain, run_java

IMPORTS = "import java.util.*;\nimport java.util.concurrent.*;\nimport java.util.logging.*;\n"

WORLD = r"""
class CallsTest {
    static final PhantomTemplate SWS = new PhantomTemplate(PhantomTemplate.Role.BUFFER), DD = new PhantomTemplate(PhantomTemplate.Role.DAMAGE);
    static Player pawn, live;
    static long now = 1000000;
    static List<String> said() { final List<String> out = new ArrayList<>(Said.lines); Said.lines.clear(); return out; }
    static void world() {
        PhantomHuntersConfig.HUNTER_SUPPORT_CALLS = true; World.near.clear(); World.all.clear(); Said.lines.clear(); PhantomRoles.bare = true; PhantomSupport.can = true; PhantomHunterManager.slots = 5; PhantomHunterManager.quiet = false; PhantomInitiative.allowed = true; PhantomRelations.enemy = false;
        now += 100000000; pawn = new Player(1, 52, true); live = new Player(2, 50, false); World.near.add(live); World.all.add(live); World.all.add(pawn);
    }
    static void tick(PhantomTemplate t) { PhantomSupportCalls.getInstance().tick(pawn, t, true, now); }
    static void ok(boolean good, Object why) { if (!good) throw new AssertionError(why); }
    public static void main(String[] args) {
        Logger.getLogger("").setLevel(Level.OFF);
        world(); tick(SWS); List<String> s = said(); ok(s.size() == 1 && s.get(0).startsWith("шёпот P2") && s.get(0).contains("свс 52"), s);
        ok(PhantomSupportCalls.getInstance().offered(pawn, live) && !PhantomSupportCalls.getInstance().offered(pawn, new Player(3, 50, false)), "помнит, к кому попросился");
        // Не чаще раза в двадцать минут, а где бафы даром — в час.
        now += 1100000; tick(SWS); ok(said().isEmpty(), "рано"); now += 200000; tick(SWS); ok(said().size() == 1, "пора");
        world(); PhantomRoles.bare = false; tick(SWS); said(); now += 3000000; tick(SWS); ok(said().isEmpty(), "бафы бесплатные — втрое реже"); now += 700000; tick(SWS); ok(said().size() == 1, "и всё же просится");
        // Некому, незачем, нельзя.
        for (Runnable no : new Runnable[] {() -> PhantomHuntersConfig.HUNTER_SUPPORT_CALLS = false, () -> live.level = 60, () -> PhantomHunterManager.slots = 0, () -> live.seats = Set.of("SINGER"), () -> PhantomRelations.enemy = true, () -> live.pawn = true, () -> pawn.party = true, () -> pawn.dead = true, () -> PhantomSupport.can = false}) {
            world(); World.near.clear(); World.near.add(live); no.run(); tick(SWS); s = said(); ok(s.isEmpty(), s);
        }
        world(); tick(DD); ok(said().isEmpty(), "боец не просится");
        world(); live.seats = Set.of("DANCER"); tick(SWS); ok(said().size() == 1, "танцор в пати певцу не помеха");
        // Рядом никого: крик, только если живой его услышит и общий промежуток «лфп» прошёл.
        world(); World.near.clear(); tick(SWS); s = said(); ok(s.size() == 1 && s.get(0).startsWith("крик") && s.get(0).contains("свс"), s);
        // Кричал всем — и пойдёт к любому, кто позовёт, даже из города; через пять минут уже нет.
        ok(PhantomSupportCalls.getInstance().offered(pawn, live) && PhantomSupportCalls.getInstance().offered(pawn, new Player(3, 50, false)), "сам кричал"); now += 300001; ok(!PhantomSupportCalls.getInstance().offered(pawn, live), "давно было"); PhantomRoles.bond = true; ok(PhantomSupportCalls.getInstance().offered(pawn, live), "к другу — и из города"); PhantomRoles.bond = false;
        world(); World.near.clear(); live.region = 9; tick(SWS); ok(said().isEmpty(), "в другом регионе не слышно");
        world(); World.near.clear(); PhantomHunterManager.quiet = true; tick(SWS); ok(said().isEmpty(), "только что кричали");
        world(); World.near.clear(); World.all.clear(); tick(SWS); ok(said().isEmpty(), "живых нет");
        world(); PhantomInitiative.allowed = false; World.all.clear(); tick(SWS); ok(said().isEmpty(), "к этому живому сейчас нельзя");
        world(); PhantomOutcast.on = PhantomRoles.bond = true; tick(SWS); ok(said().isEmpty() && !PhantomSupportCalls.getInstance().offered(pawn, live), "занят в сцене"); PhantomOutcast.on = PhantomRoles.bond = false;
    }
}
class Said { static final List<String> lines = new ArrayList<>(); }
class Player {
    final int id; int level, region = 1; boolean pawn, party, dead; Set<String> seats = Set.of();
    Player(int id, int level, boolean pawn) { this.id = id; this.level = level; this.pawn = pawn; }
    int getObjectId() { return id; } String getName() { return "P" + id; } int getLevel() { return level; } boolean isInParty() { return party; } boolean isDead() { return dead; } boolean isTeleporting() { return false; } boolean isInStoreMode() { return false; }
    Player getClient() { return this; } boolean isDetached() { return false; } boolean isInOfflineMode() { return false; } int getInstanceId() { return 0; } boolean isCursedWeaponEquipped() { return false; } double calculateDistance2D(Player p) { return 5000; }
}
class PhantomTemplate { enum Role { HEALER, BUFFER, TANK, DAMAGE } final Role role; PhantomTemplate(Role r) { role = r; } Role getRole() { return role; } }
class World { static final List<Player> near = new ArrayList<>(), all = new ArrayList<>(); static List<Player> getVisibleObjectsInRange(Player p, Class<Player> c, int r) { return near; } static List<Player> getPlayers() { return all; } }
class Rnd { static int get(int n) { return 0; } }
enum PhantomMood { TIRED }
enum ChatBroadcastType { ON, OFF, GLOBAL }
class GeneralConfig { static ChatBroadcastType DEFAULT_TRADE_CHAT = ChatBroadcastType.ON; }
class MapRegionData { static MapRegionData getInstance() { return new MapRegionData(); } int getMapRegionLocId(Player p) { return p.region; } }
class PhantomHuntersConfig { static boolean HUNTER_SUPPORT_CALLS; }
class PhantomSupport { static boolean can = true; static boolean canBuff(Player p) { return can; } }
class PhantomRoles { static boolean bond; static boolean bonded(Player a, Player b) { return bond; } static boolean bare; static boolean buffsNeeded() { return bare; } static int inviteGap(Player a, Player b, int usual) { return usual; } static Set<String> seats(Player p) { return p.seats; } static String buffSeat(Player p) { return "SINGER"; } static String word(PhantomTemplate t, Player p) { return "свс"; } }
class PhantomManager { static PhantomManager getInstance() { return new PhantomManager(); } boolean isPhantom(Player p) { return p.pawn; } }
class PhantomHunterManager { static int slots; static boolean quiet; static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } PhantomMood mood(Player p) { return null; } int slots(Player p) { return slots; } String lfpShout(Player p, long now) { return quiet ? null : "свс"; } }
class PhantomInitiative { static boolean allowed; static PhantomInitiative getInstance() { return new PhantomInitiative(); } boolean mayAddress(Player a, Player b, long now) { return allowed; } Runnable book(Player a, Player b, long now) { return () -> {}; } }
class PhantomRelations { static boolean enemy; static PhantomRelations getInstance() { return new PhantomRelations(); } boolean isEnemy(Player a, Player b) { return enemy; } }
class PhantomQuarrels { static PhantomQuarrels getInstance() { return new PhantomQuarrels(); } boolean bars(Player a, Player b) { return false; } }
class PhantomRaid { static PhantomRaid getInstance() { return new PhantomRaid(); } String raidOf(Player p) { return null; } }
class PhantomEvents { static PhantomEvents getInstance() { return new PhantomEvents(); } boolean isBusy(Player p) { return false; } }
class PhantomOlympiad extends PhantomEvents { static PhantomOlympiad getInstance() { return new PhantomOlympiad(); } }
class PhantomDuel extends PhantomEvents { static PhantomDuel getInstance() { return new PhantomDuel(); } }
class PhantomOutcast { static boolean on; static PhantomOutcast getInstance() { return new PhantomOutcast(); } boolean plays(Player p) { return on; } }
class PhantomTrade { static PhantomTrade getInstance() { return new PhantomTrade(); } boolean holds(Player p) { return false; } }
class PhantomSpeech { static String line(String s) { return s; } static String format(String s, Object... a) { return String.format(s, a); } }
class PhantomCompanionManager { static void whisper(Player from, Player to, String text) { Said.lines.add("шёпот " + to.getName() + ": " + text); } }
class PhantomChat { static PhantomChat getInstance() { return new PhantomChat(); } void hunterShout(Player p, String text) { Said.lines.add("крик: " + text); } }
"""


class SupportCallsTest(unittest.TestCase):
    def test_calls(self):
        run_java(self, "CallsTest", IMPORTS + WORLD + plain(body("PhantomSupportCalls")).replace("System.currentTimeMillis()", "CallsTest.now"))

    def test_tick_place(self):
        """Из тика на каче и в городе, не в лавке и не в драке; крик — с общими промежутками «лфп»."""
        manager = body("PhantomHunterManager")
        self.assertEqual(manager.count("PhantomSupportCalls.getInstance().tick("), 1)
        before = manager[:manager.index("PhantomSupportCalls.getInstance().tick(")]
        self.assertIn("(hunter.phase != Phase.STORE) && (hunter.enemyId == 0)", before[-200:])


if __name__ == "__main__":
    unittest.main()
