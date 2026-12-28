# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Крик, щелчок и настоящая вывеска. Компилируем боевые обработчики без клиента, сети и сервиса мозгов."""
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


class TownTradeAndChatTest(unittest.TestCase):
    def test_hooks(self):
        for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
            with self.subTest(cid=cid):
                glue = (ROOT / "phantoms" / cid / "glue.patch").read_text(encoding="utf-8")
                self.assertIn("interact && npc.isFakePlayer() && PhantomStores.click(player, npc)", glue)
                self.assertEqual(glue.count("PhantomStores.displayType("), 2)
                self.assertIn("PhantomStores.registerGiran()", glue)
                self.assertIn("(!fake.store.isEmpty() && (!_stores || (fake.goods.length == 0)))", glue)
                self.assertIn("_reactions && !SEATED.contains(fake.role)", glue)
                self.assertEqual(glue.count("PhantomTownChat.onShout(activeChar, text)"), 2)
                self.assertIn("PhantomTownChat.register(fake.npcId, _brain)", glue)

    def test_click_and_reply(self):
        chat = (PACKAGE / "PhantomTownChat.java").read_text(encoding="utf-8")
        chat = chat[chat.index("public final class PhantomTownChat"):]
        stores = (PACKAGE / "PhantomStores.java").read_text(encoding="utf-8")
        code = "\n".join(method(stores, sig) for sig in (
            "public static int displayType(", "public static boolean click(", "public static void open(",
            "private static boolean canTradeHere(",
        ))
        run_java(self, "TownTest", WORLD.replace("// CHAT", chat).replace("// STORES", code))


WORLD = r"""
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.regex.*;
public class TownTest {
    static class PhantomRepute { static boolean onChat(Player p, String t) { return false; } }
    static class PhantomPackCall { static boolean onShout(Player p, String t, boolean near) { return false; } }
    static class PhantomRequests { static boolean onChat(Player p, String t) { return false; } }
    static class PhantomPlayerCrafter { static boolean onChat(Player p, String t) { return false; } }
    static class PhantomServices { static boolean onShout(Player p, String t) { return false; } static boolean hires(String t) { return false; } }
    static class PhantomMarketChat { static boolean hear(Player p, String t) { return false; } }
    static class Npc {
        static final int INTERACTION_DISTANCE = 100;
        int id, instance, region = 1, distance = 20;
        boolean dead, spawned = true;
        Npc(int id) { this.id = id; }
        int getId() { return id; }
        int getObjectId() { return id + 1000; }
        String getName() { return "Npc" + id; }
        int getInstanceId() { return instance; }
        boolean isFakePlayer() { return true; }
        boolean isSpawned() { return spawned; }
        boolean isDead() { return dead; }
        boolean isInCombat() { return false; }
        boolean isInsideRadius3D(Player p, int range) { return distance <= range; }
        boolean canInteract(Player p) { return p.instance == instance && distance <= INTERACTION_DISTANCE && !p.sitting; }
    }
    static class Player extends Npc {
        Npc target, walking;
        boolean sitting, offline, phantom, blocked;
        List<Object> packets = new ArrayList<>();
        Player(int id) { super(id); }
        void sendPacket(Object p) { packets.add(p); }
        void sendMessage(String text) { packets.add(text); }
        boolean isOnline() { return !offline; }
        boolean isInOfflineMode() { return false; }
        boolean isSitting() { return sitting; }
        boolean isMoving() { return false; }
        boolean isInStoreMode() { return false; }
        void setTarget(Npc n) { target = n; }
        Npc getTarget() { return target; }
        boolean isInsideRadius3D(Npc n, int d) { return n.distance <= d; }
        Player getAI() { return this; }
        void setIntentionActive() {}
        void setIntentionInteract(Npc n) { walking = n; }
    }
    static class ThreadPool {
        static List<Runnable> queue = new ArrayList<>();
        static void schedule(Runnable r, int delay) { queue.add(r); }
        static void flush() { queue.forEach(Runnable::run); queue.clear(); }
    }
    enum ChatType { SHOUT, GENERAL }
    record CreatureSay(Npc npc, ChatType type, String name, String text) {}
    static class BlockList { static boolean isBlocked(Player p, int id) { return p.blocked; } }
    static class FakePlayersConfig {
        static boolean FAKE_PLAYERS_ENABLED = true, FAKE_PLAYER_CHAT = true, FAKE_PLAYER_BRAIN = true;
    }
    static class PhantomHunterManager {
        static int recruited;
        static boolean isLfm(String line) { return line.startsWith("lfm"); }
        static PhantomHunterManager getInstance() { return new PhantomHunterManager(); }
        void onLfm(Player p, ChatType t, String line) { recruited++; }
    }
    static class MapRegionData {
        static MapRegionData getInstance() { return new MapRegionData(); }
        int getMapRegionLocId(Npc n) { return n.region; }
    }
    static class FakePlayerBrain {
        static int asks;
        static Consumer<String> respond;
        static Runnable fail;
        static FakePlayerBrain getInstance() { return new FakePlayerBrain(); }
        boolean isDown() { return false; }
        void ask(Player p, Npc n, String channel, String line, Consumer<String> ok, Runnable err) {
            asks++; respond = ok; fail = err;
        }
    }
    static class PhantomManager {
        static PhantomManager getInstance() { return new PhantomManager(); }
        boolean isPhantom(Player p) { return p.phantom; }
    }
    static class World {
        static List<Npc> npcs = new ArrayList<>();
        static List<Player> players = new ArrayList<>();
        static List<Player> getPlayers() { return players; }
        static List<Npc> getVisibleObjectsInRange(Player p, Class<Npc> type, int range) { return npcs; }
    }
    static class PhantomSpeech { static boolean en() { return false; } }
    static class Rnd { static int get(int n) { return 0; } static int get(int a, int b) { return a; } }
    static class ActionFailed { static final int STATIC_PACKET = -1; }
    record TradeList(List<Integer> getItems) {}
    static class Store {
        boolean buying;
        List<Integer> goods = new ArrayList<>();
        void refresh(long now) {}
    }
    static class PhantomStores {
        static Map<Integer, Store> STORES = new HashMap<>();
        static TradeList list(Store s) { return new TradeList(s.goods); }
        static String window(Player p, Npc npc, Store store, TradeList list) { return store.buying ? "buy" : "sell"; }
        static boolean canDeal(Player p, Npc n) { return true; }
        // STORES
    }
    static // CHAT
    public static void main(String[] args) {
        Player p = new Player(30);
        Npc shop = new Npc(1);
        assert !PhantomStores.click(p, shop);
        assert PhantomStores.displayType(shop, 1) == 0 && PhantomStores.displayType(shop, 5) == 0;
        Store s = new Store();
        PhantomStores.STORES.put(1, s);
        assert PhantomStores.displayType(shop, 1) == 0;
        s.goods.add(57);
        assert PhantomStores.displayType(shop, 1) == 1 && PhantomStores.displayType(shop, 3) == 0;
        assert PhantomStores.click(p, shop) && p.target == shop && p.packets.equals(List.of("sell"));
        p.packets.clear();
        s.buying = true;
        shop.distance = 250;
        assert PhantomStores.displayType(shop, 3) == 3;
        assert PhantomStores.click(p, shop) && p.walking == shop && p.packets.isEmpty();
        shop.distance = 30;
        assert PhantomStores.click(p, shop) && p.packets.equals(List.of("buy"));
        p.packets.clear(); p.sitting = true;
        assert PhantomStores.click(p, shop) && !p.packets.contains("buy");
        p.packets.clear(); p.sitting = false; shop.instance = 1;
        assert !PhantomStores.canTradeHere(p,shop);
        assert PhantomStores.click(p,shop) && !p.packets.contains("buy");
        p.packets.clear(); shop.instance = 0;
        Player far = new Player(31), hidden = new Player(32);
        far.region++; hidden.instance++;
        World.players.addAll(List.of(p,far,hidden));
        Npc passer = new Npc(2), other = new Npc(3);
        other.region++;
        World.npcs.addAll(List.of(passer,other,shop));
        PhantomTownChat.register(2, true);
        PhantomTownChat.register(3, true);
        PhantomTownChat.onShout(p,"lfm");
        assert PhantomHunterManager.recruited == 1 && FakePlayerBrain.asks == 0;
        assert !PhantomTownChat.onCall(p,"обычный разговор");
        p.phantom = true;
        PhantomTownChat.onShout(p,"ку");
        p.phantom = false;
        FakePlayersConfig.FAKE_PLAYER_CHAT = false;
        PhantomTownChat.onShout(p,"ку");
        FakePlayersConfig.FAKE_PLAYER_CHAT = true;
        assert FakePlayerBrain.asks == 0;
        PhantomTownChat.onShout(p,"есть кто?");
        PhantomTownChat.onShout(p,"ау");
        assert FakePlayerBrain.asks == 1;
        FakePlayerBrain.respond.accept("на месте");
        ThreadPool.flush();
        assert p.packets.equals(List.of(new CreatureSay(passer,ChatType.SHOUT,"Npc2","на месте")));
        assert far.packets.isEmpty() && hidden.packets.isEmpty();
        assert !PhantomTownChat.reserve(31,1,0,System.currentTimeMillis());
        assert PhantomTownChat.reserve(31,1,1,System.currentTimeMillis());
        for (int i=0; i<5; i++) {
            p.packets.clear(); p.id += 10; p.region += 10; passer.region = p.region;
            if (i==4) FakePlayersConfig.FAKE_PLAYER_BRAIN = false;
            if (i==1) assert PhantomTownChat.onCall(p,"живые есть?");
            else PhantomTownChat.onShout(p,"есть кто?");
            if (i==0) FakePlayerBrain.fail.run();
            if (i==2) p.offline = true;
            if (i==3) passer.dead = true;
            ThreadPool.flush();
            FakePlayerBrain.respond.accept("поздно");
            if (i==2 || i==3) assert p.packets.isEmpty();
            else {
                assert p.packets.size() == 1;
                CreatureSay cs = (CreatureSay)p.packets.get(0);
                assert cs.npc == passer && !cs.text.isEmpty() && !cs.text.equals("поздно");
                assert cs.type == (i==1 ? ChatType.GENERAL : ChatType.SHOUT);
            }
            p.offline = false; passer.dead = false;
        }
    }
}
"""
