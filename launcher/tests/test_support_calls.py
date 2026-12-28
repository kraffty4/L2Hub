# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Саппорт просится в пати сам: к живому рядом, криком — только если слышно, и не чаще промежутка. Настоящий PhantomSupportCalls."""
import unittest

try:
    from .test_party_roles import body, plain, run_java
except ImportError:
    from test_party_roles import body, plain, run_java

IMPORTS = "import java.util.*;\nimport java.util.concurrent.*;\nimport java.util.logging.*;\nimport java.util.regex.*;\n"

WORLD = r"""
class CallsTest {
    static final PhantomTemplate SWS = new PhantomTemplate(PhantomTemplate.Role.BUFFER), DD = new PhantomTemplate(PhantomTemplate.Role.DAMAGE);
    static Player pawn, live;
    static long now = 1000000;
    static List<String> said() { final List<String> out = new ArrayList<>(Said.lines); Said.lines.clear(); return out; }
    static void world() {
        PhantomHuntersConfig.HUNTER_SUPPORT_CALLS = true; World.near.clear(); World.all.clear(); Said.lines.clear(); Said.did.clear(); PhantomRoles.bare = true; PhantomSupport.can = true; PhantomHunterManager.slots = 5; PhantomHunterManager.quiet = false; PhantomInitiative.allowed = true; PhantomRelations.enemy = false;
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
        // Попросился — стоит минуту и ждёт; живому сказали «го» — ждёт приглашения, «нет» — свободен.
        final PhantomSupportCalls calls = PhantomSupportCalls.getInstance();
        world(); tick(SWS); s = said(); ok(Said.did.size() == 1 && Said.did.get(0).contains("написал(а) P2"), "мозги узнают, что просился: " + Said.did);
        ok(calls.waits(pawn, now + 59000) && !calls.waits(pawn, now + 60001), "ждёт минуту");
        ok(calls.onChat(live, pawn, SWS, "whisper", "го", now) && said().get(0).contains("/invite P1") && calls.waits(pawn, now + 179000), "«го» — ждёт приглашения");
        now += 180001; tick(SWS); s = said(); ok(s.size() == 1 && s.get(0).contains("побегу") && !calls.waits(pawn, now), "не позвали: " + s); tick(SWS); ok(said().isEmpty(), "прощается один раз");
        world(); tick(SWS); said(); ok(!calls.onChat(live, pawn, SWS, "whisper", "я у гк в глудио", now + 50000) && calls.waits(pawn, now + 100000) && calls.offered(pawn, live), "разговор — не уходит на полуслове");
        ok(calls.onChat(live, pawn, SWS, "whisper", "не, спс", now) && said().size() == 1 && !calls.waits(pawn, now) && calls.offered(pawn, live), "отказали — не ждёт, но приглашение ещё примет");
        // «Го» и через две минуты: снова стоит и ждёт. Взяли — просьба снята, и распад пати её не вернёт. Не подходит — отказ сразу, а не «кидай пати».
        world(); tick(SWS); said(); now += 120000; ok(!calls.waits(pawn, now) && calls.onChat(live, pawn, SWS, "say", "го", now) && calls.waits(pawn, now) && calls.waitsFor(pawn, live, now), "позднее «го»"); said();
        Said.did.clear(); calls.joined(pawn, live); ok(!calls.waits(pawn, now) && Said.did.size() == 1 && Said.did.get(0).contains("взял(а) тебя"), "взяли: " + Said.did); now += 180001; tick(SWS); ok(said().stream().noneMatch(x -> x.contains("побегу")), "уже звали — не прощается");
        world(); tick(SWS); said(); PhantomHunterManager.refuses = true; ok(calls.onChat(live, pawn, SWS, "whisper", "го", now) && said().get(0).contains("в другой раз") && !calls.waits(pawn, now), "отказ сразу"); PhantomHunterManager.refuses = false;
        world(); tick(SWS); said(); World.gone = true; ok(!calls.waits(pawn, now), "живой вышел — не ждёт"); World.gone = false;
        world(); tick(SWS); said(); ok(!calls.onChat(new Player(3, 50, false), pawn, SWS, "whisper", "го", now), "чужое «го» не ему"); pawn.party = true; ok(!calls.waits(pawn, now) && !calls.onChat(live, pawn, SWS, "whisper", "го", now), "уже в пати");
        world(); World.near.clear(); tick(SWS); said(); ok(!calls.waits(pawn, now) && !calls.onChat(live, pawn, SWS, "whisper", "нет", now) && calls.onChat(live, pawn, SWS, "whisper", "+", now) && calls.waits(pawn, now), "на крик ответили плюсом");
        for (String yes : new String[] {"го", "Го!", "да, кидаю", "+", "ну давай", "ок ща", "P1 го", "sure"}) ok(PhantomSupportCalls.word(yes, "P1") == Boolean.TRUE, yes);
        for (String no : new String[] {"нет", "не надо", "сорри, занят", "nope", "не кину", "не сейчас", "потом"}) ok(PhantomSupportCalls.word(no, "P1") == Boolean.FALSE, no);
        for (String other : new String[] {"", "сорри, ща кину", "занят, ща кину", "не, ща кину", "нет, давай", "подожди", "а нахуй ты меня в пати зовёшь?", "ты кто", "го на рб", "в пати"}) ok(PhantomSupportCalls.word(other, "P1") == null, other);
        world(); PhantomOutcast.on = PhantomRoles.bond = true; tick(SWS); ok(said().isEmpty() && !PhantomSupportCalls.getInstance().offered(pawn, live), "занят в сцене"); PhantomOutcast.on = PhantomRoles.bond = false;
    }
}
class Said { static final List<String> lines = new ArrayList<>(), did = new ArrayList<>(); }
class PhantomSaid { static void did(Player a, Player b, String text) { Said.did.add(text); } }
class Player {
    final int id; int level, region = 1; boolean pawn, party, dead; Set<String> seats = Set.of();
    Player(int id, int level, boolean pawn) { this.id = id; this.level = level; this.pawn = pawn; }
    int getObjectId() { return id; } String getName() { return "P" + id; } int getLevel() { return level; } boolean isInParty() { return party; } boolean isDead() { return dead; } boolean isTeleporting() { return false; } boolean isInStoreMode() { return false; }
    Player getClient() { return this; } boolean isDetached() { return false; } boolean isInOfflineMode() { return false; } int getInstanceId() { return 0; } boolean isCursedWeaponEquipped() { return false; } double calculateDistance2D(Player p) { return 5000; }
}
class PhantomTemplate { enum Role { HEALER, BUFFER, TANK, DAMAGE } final Role role; PhantomTemplate(Role r) { role = r; } Role getRole() { return role; } }
class World { static final List<Player> near = new ArrayList<>(), all = new ArrayList<>(); static List<Player> getVisibleObjectsInRange(Player p, Class<Player> c, int r) { return near; } static List<Player> getPlayers() { return all; } static boolean gone; static Player getPlayer(int id) { return !gone && id == CallsTest.live.id ? CallsTest.live : null; } }
class Rnd { static int get(int n) { return 0; } }
enum PhantomMood { TIRED }
enum ChatBroadcastType { ON, OFF, GLOBAL }
class GeneralConfig { static ChatBroadcastType DEFAULT_TRADE_CHAT = ChatBroadcastType.ON; }
class MapRegionData { static MapRegionData getInstance() { return new MapRegionData(); } int getMapRegionLocId(Player p) { return p.region; } }
class PhantomHuntersConfig { static boolean HUNTER_SUPPORT_CALLS; }
class PhantomSupport { static boolean can = true; static boolean canBuff(Player p) { return can; } }
class PhantomRoles { static boolean bond; static boolean bonded(Player a, Player b) { return bond; } static boolean bare; static boolean buffsNeeded() { return bare; } static int inviteGap(Player a, Player b, int usual) { return usual; } static Set<String> seats(Player p) { return p.seats; } static String buffSeat(Player p) { return "SINGER"; } static String word(PhantomTemplate t, Player p) { return "свс"; } }
class PhantomManager { static PhantomManager getInstance() { return new PhantomManager(); } boolean isPhantom(Player p) { return p.pawn; } }
class PhantomHunterManager { static boolean refuses; boolean acceptsInvite(PhantomTemplate t, Player p) { return !refuses; } static int slots; static boolean quiet; static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } PhantomMood mood(Player p) { return null; } int slots(Player p) { return slots; } String lfpShout(Player p, long now) { return quiet ? null : "свс"; } }
class PhantomInitiative { static boolean allowed; static PhantomInitiative getInstance() { return new PhantomInitiative(); } boolean mayAddress(Player a, Player b, long now) { return allowed; } Runnable book(Player a, Player b, long now) { return () -> {}; } }
class PhantomRelations { static boolean enemy; static PhantomRelations getInstance() { return new PhantomRelations(); } boolean isEnemy(Player a, Player b) { return enemy; } }
class PhantomQuarrels { static PhantomQuarrels getInstance() { return new PhantomQuarrels(); } boolean bars(Player a, Player b) { return false; } }
class PhantomRaid { static PhantomRaid getInstance() { return new PhantomRaid(); } String raidOf(Player p) { return null; } }
class PhantomEvents { static PhantomEvents getInstance() { return new PhantomEvents(); } boolean isBusy(Player p) { return false; } }
class PhantomOlympiad extends PhantomEvents { static PhantomOlympiad getInstance() { return new PhantomOlympiad(); } }
class PhantomDuel extends PhantomEvents { static PhantomDuel getInstance() { return new PhantomDuel(); } }
class PhantomOutcast { static boolean on; static PhantomOutcast getInstance() { return new PhantomOutcast(); } boolean plays(Player p) { return on; } }
class PhantomRed{static boolean is(Object p){return false;}}
class PhantomTrade { static PhantomTrade getInstance() { return new PhantomTrade(); } boolean holds(Player p) { return false; } }
class PhantomSpeech { static String line(String s) { return s; } static String format(String s, Object... a) { return String.format(s, a); } }
class PhantomCompanionManager { static void whisper(Player from, Player to, String text) { Said.lines.add("шёпот " + to.getName() + ": " + text); } }
class PhantomChat { static PhantomChat getInstance() { return new PhantomChat(); } void hunterShout(Player p, String text) { Said.lines.add("крик: " + text); } void reply(Player p, Player to, String channel, String text) { Said.lines.add("ответ " + to.getName() + ": " + text); } }
"""


class SupportCallsTest(unittest.TestCase):
    def test_calls(self):
        run_java(self, "CallsTest", IMPORTS + WORLD + plain(body("PhantomSupportCalls")).replace("System.currentTimeMillis()", "CallsTest.now"))

    def test_tick_place(self):
        """Из тика на каче и в городе, не в лавке и не в драке; крик — с общими промежутками «лфп»."""
        manager = body("PhantomHunterManager")
        self.assertEqual(manager.count("PhantomSupportCalls.getInstance().tick("), 1)
        before = manager[:manager.index("PhantomSupportCalls.getInstance().tick(")]
        self.assertIn("(hunter.phase != Phase.STORE) && (hunter.enemyId == 0) && (hunter.gatekeeperSpot == null) && (hunter.walkBackUntil == 0) && (hunter.shop == null)", before[-300:])

    def test_waits_for_the_answer(self):
        """Пока ждёт ответа: из города не убегает, в чужую пати не идёт, стратег его не уводит, другие его не берут."""
        manager = body("PhantomHunterManager")
        town = manager[manager.index("private void town(Hunter hunter, Player player, long now)"):]
        self.assertLess(town.index("if (standsBy(hunter, player, now))"), town.index("if (hunter.shop != null)"))
        # Без спота, на бегу к гейткиперу и в дороге — тоже стоит; под ударами — нет.
        road = manager[:manager.index("gatekeeper(hunter, player, now);")]
        self.assertIn("((hunter.spot == null) || (hunter.gatekeeperSpot != null) || (hunter.walkBackUntil != 0)) && standsBy(hunter, player, now)", road[-700:])
        stands = manager[manager.index("private static boolean standsBy("):]
        self.assertIn("(hunter.enemyId != 0) || player.isInCombat() || inDanger(player)", stands[:stands.index("return false;")])
        self.assertIn("red || PhantomSupportCalls.getInstance().waits(player, now) || PhantomPackTown.handles(player) ? null : townReason(", manager)
        for name in ("static boolean leavesSoon(", "private boolean freeForGroup("):
            method = manager[manager.index(name):]
            self.assertIn("PhantomSupportCalls.getInstance().waits(player, now)", method[:method.index("\n	}")], name)

    def test_last_to_answer(self):
        """«Ок» услуге, мастеру, встрече, квесту и поручению — не ответ на просьбу о пати: она спрашивается последней."""
        chat = body("PhantomChat")
        whisper = chat[chat.index("public void onWhisper("):chat.index("public void onPartyChat(")]
        mine = whisper.index("PhantomSupportCalls.getInstance().onChat(")
        for other in ("PhantomPackCall", "PhantomPlayerCrafter", "PhantomMeetings", "PhantomLearning", "PhantomQuestTogether", "PhantomServices", "PhantomHunterClans", "PhantomPersons", "PhantomErrands", "PhantomBuffTalk"):
            self.assertLess(whisper.index(other + "."), mine, other)
        self.assertLess(mine, whisper.index("PhantomOrders.parse(text)"))
        manager = body("PhantomCompanionManager")
        self.assertLess(manager.index("PhantomCompat.acceptPartyJoin(inviter, member"), manager.index("PhantomSupportCalls.getInstance().joined(member, requestor)"))


if __name__ == "__main__":
    unittest.main()
