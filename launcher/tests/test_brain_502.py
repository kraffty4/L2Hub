# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отказ модели, ответ /chat и запасные реплики. Без сети, портов и файлов памяти."""

import io
import json
import os
import subprocess
import tempfile
import threading
import unittest
import urllib.error
from collections import Counter, deque
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import Mock, patch

from l2hub import brain, patching

ROOT = Path(__file__).resolve().parents[2]
MANAGERS = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers"


def gateway():
    return urllib.error.HTTPError("https://example.invalid", 502, "Bad Gateway", {}, io.BytesIO(b"bad gateway"))


def success(text):
    return io.BytesIO(json.dumps({"choices": [{"message": {"content": text}}]}).encode())


class ProviderFailure(unittest.TestCase):
    def setUp(self):
        b = self.service = brain.Brain.__new__(brain.Brain)
        b._server_wait = lambda req: 20
        b.tl, b.locks, b.locks_guard = threading.local(), {}, threading.Lock()
        b.stats, b.calls = Counter(), deque()
        b.echo = False
        b.cfg = {"mode": "api", "model": "stub", "baseUrl": "https://example.invalid", "maxTokens": 80, "alphabet": "cyrillic"}
        for name in ("refresh_personas", "refresh", "_log", "_remember", "maybe_summarize"):
            setattr(b, name, Mock())
        b.key = lambda: "stub"
        b.messages = lambda req, ext: [{"role": "user", "content": req["message"]}]
        self.enterContext(patch.object(brain, "record_usage"))
        self.http = self.enterContext(patch.object(brain.urllib.request, "urlopen"))

    def post(self, player="A"):
        request = {"kind": "phantom", "channel": "whisper", "message": "hey", "player": {"name": player}, "fpc": "Test"}
        data = json.dumps(request).encode()
        handler = brain.make_handler(self.service)
        h = handler.__new__(handler)
        h.path, h.rfile, h.headers = "/chat", io.BytesIO(data), {"Content-Length": len(data)}
        h._send = Mock()
        h.do_POST()
        h._send.assert_called_once()
        return h._send.call_args.args

    def test_a_page_in_a_browser_is_refused(self):
        """Мозги слушают только этот ПК, но страница в браузере — тоже этот ПК: её выдаёт Origin или чужой Host."""
        def ask(verb, path, **headers):
            handler = brain.make_handler(self.service)
            h = handler.__new__(handler)
            data = json.dumps({"kind": "phantom", "message": "hey", "player": {"name": "A"}, "fpc": "Test"}).encode()
            h.path, h.rfile, h.headers = path, io.BytesIO(data), {"Content-Length": len(data), **headers}
            h._send = Mock()
            getattr(h, "do_" + verb)()
            return h._send.call_args.args[0]
        self.http.side_effect = lambda *a, **k: success("ok")
        for headers in ({"Origin": "https://evil.example"}, {"Origin": "null"}, {"Host": "evil.example:8771"}, {"Host": "127.0.0.1.evil.example"}):
            self.assertEqual(ask("POST", "/chat", **headers), 403, headers)
            self.assertEqual(ask("GET", "/health", **headers), 403, headers)
        self.http.assert_not_called()
        for host in ("127.0.0.1:8771", "localhost:8771", "[::1]:8771", "127.0.0.1"):
            self.assertEqual(ask("POST", "/chat", Host=host), 200, host)

    def test_failure_and_recovery_in_same_dialog(self):
        self.http.side_effect = [gateway(), success("ok")]
        self.assertEqual(self.post()[0], 502)
        self.http.assert_called_once()
        self.service._remember.assert_not_called()
        self.assertFalse(self.service.stats["llmOk"])
        self.assertEqual(self.service.stats["errors"], 1)
        self.assertEqual(self.post(), (200, "ok"))
        self.assertTrue(self.service.stats["llmOk"])
        self.assertEqual(self.service.stats["replies"], 1)

    def test_limit_also_produces_502_without_provider_error(self):
        self.service._rate_ok = lambda: False
        self.assertEqual(self.post()[0], 502)
        self.assertEqual(self.service.stats["limited"], 1)
        self.assertEqual(self.service.stats["errors"], 0)
        self.http.assert_not_called()

    def test_other_dialog_replies_before_failed_request_finishes(self):
        waiting, release = threading.Event(), threading.Event()

        def provider(*args, **kwargs):
            if not waiting.is_set():
                waiting.set()
                release.wait(10)
                raise gateway()
            return success("ok")

        self.http.side_effect = provider
        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(self.post, "A")
            try:
                self.assertTrue(waiting.wait(3))
                self.assertEqual(pool.submit(self.post, "B").result(3), (200, "ok"))
                self.assertFalse(first.done())
            finally:
                release.set()
            self.assertEqual(first.result(3)[0], 502)


def method(source, signature):
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3] + "\n"


class FallbackTest(unittest.TestCase):
    def test_call_sites(self):
        for cid in ("ct26_highfive", "interlude", "epilogue", "ess_crow", "classic_tales"):
            with self.subTest(cid=cid):
                path = ROOT / "phantoms" / cid / "glue.patch"
                if cid == "epilogue":
                    path = ROOT / "patches/epilogue/0512-native-legacy-gameplay.patch"
                    fp = next(p for p in patching.parse_patch(path.read_bytes()) if p.path.endswith("/FakePlayerBrain.java"))
                    patching.apply_file((MANAGERS / "FakePlayerBrain.java").read_bytes(), fp)
                text = path.read_text(encoding="utf8")
                self.assertEqual(text.count('ask(player, npc, "say", message, reply -> say(npc, reply)'), 1)
                self.assertIn("!isAddressed(text, npc)", text)
                self.assertIn('ask(player, npc, "whisper", message', text)

    def test_async_http_and_fallback(self):
        homes = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            homes.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((d / "bin" / exe for d in homes if (d / "bin" / exe).is_file()), None)
        if not java:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        bridge = (MANAGERS / "FakePlayerBrain.java").read_text(encoding="utf8")
        town = (MANAGERS / "phantom/PhantomTownChat.java").read_text(encoding="utf8")
        chat = (MANAGERS / "phantom/PhantomChat.java").read_text(encoding="utf8")
        self.assertIn("() -> fallback(speaker, phantom, channel, orders, note, line, text)", chat)
        self.assertIn('shout ? "shout" : "call"', town)
        code = STUBS + method(bridge, "public void ask(")
        for args in ("boolean replyEmpty)", "boolean replyEmpty, int timeoutSeconds)"):
            code += method(bridge, "private void post(String json, Consumer<String> onReply, Runnable onFail, " + args)
        code += method(chat, "private static void fallback(") + method(chat, "private static void tell(") + method(chat, "private static boolean legend(")
        code += "static class PhantomTownChat {\n"
        code += town[town.index("\tprivate static final int SAY_RANGE"):town.index("\tprivate static final Map")]
        for sig in ("public static Runnable namedFallback(", "private static int region(", "private static boolean available(",
                    "private static String reply("):
            code += method(town, sig)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Check.java"
            path.write_text(code + "}\n" + CHECKS, encoding="utf8")
            result = subprocess.run([java, "-ea", "-Dfile.encoding=UTF-8", path], capture_output=True, timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr.decode("utf8", "replace"))


STUBS = r"""
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.regex.Pattern;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
class Check {
    static class FakePlayersConfig {
        static String FAKE_PLAYER_BRAIN_URL = "http://example.invalid";
        static int FAKE_PLAYER_BRAIN_TIMEOUT = 20;
    }
    static class PhantomHuntersConfig { static boolean HUNTER_SLANG = false; }
    static class PhantomPersons { static String enrich(String s){return s;} }
    static class PhantomRussianSpeech { static String enrichRequest(String s){return s;} }
    static class Npc {
        int id=1, instance, distance;
        int getObjectId(){return id;}
        int getInstanceId(){return instance;}
        boolean isFakePlayer(){return true;}
        boolean isSpawned(){return true;}
        boolean isDead(){return false;}
        boolean isInCombat(){return false;}
        boolean isInsideRadius3D(Player p,int range){return distance<=range;}
    }
    static class Player extends Npc {
        boolean online=true;
        boolean isOnline(){return online;}
        boolean isInOfflineMode(){return false;}
    }
    static class BlockList { static boolean isBlocked(Player p,int id){return false;} }
    static class MapRegionData {
        static MapRegionData getInstance(){return new MapRegionData();}
        int getMapRegionLocId(Npc n){return 1;}
    }
    static class PhantomLegends { static PhantomLegends getInstance(){return new PhantomLegends();} String answer(Object p,String t){return "про осаду".equals(t)?"legend":null;} }
    static class PhantomNewYear { static String answer(String t){return "с новым годом!".equals(t)?"и тебя":null;} }
static class PhantomMarketDeals { static boolean onWhisper(Player p, Npc n, String t) { return false; } }
    static class PhantomSpeech {
        static boolean english;
        static boolean en(){return english;}
        static String line(String text){return text;}
    }
    static class ThreadPool {
        static List<Runnable> tasks = new ArrayList<>();
        static void schedule(Runnable task,long delay){assert delay>=0; tasks.add(task);}
        static void flush(){tasks.forEach(Runnable::run); tasks.clear();}
    }
    record Response(int statusCode,String body){}
    static class Client {
        CompletableFuture<Response> answer;
        CompletableFuture<Response> sendAsync(HttpRequest req,HttpResponse.BodyHandler<String> handler){
            return answer = new CompletableFuture<>();
        }
    }
    static final Client CLIENT = new Client();
    long _lastFailure;
    void logFailure(String message){_lastFailure=1;}
    String withLanguage(String body){return body;}
    String sent;
    String buildRequest(Player p,Npc n,String channel,String message){return sent=channel;}
    static List<String> lines = new ArrayList<>();
    enum Order { FOLLOW }
    static final Map<Order,String> ORDER_FALLBACK=Map.of(Order.FOLLOW,"иду");
    static final String[] CHAT_FALLBACK={"ага"};
    static class Rnd {static int get(int n){return 0;}}
    static class PhantomChatBank {
        static PhantomChatBank getInstance(){return new PhantomChatBank();}
        String reply(Player p,String channel,String text){return null;}
    }
    static void say(Player p, Player speaker, String channel,String text){lines.add(channel+":"+text);}
    /** Каждый запасной ответ запоминается: мозги его не писали. */
    static class PhantomSaid{static int said;static void said(Player p,Player to,String text){said++;assert lines.get(lines.size()-1).endsWith(":"+text);}}
"""

CHECKS = r"""
    public static void main(String[] args){
        var b = new Check();
        var player = new Player();
        var npc = new Npc();
        Runnable spare = ()->lines.add("spare");
        for(int i=0;i<8;i++){
            npc.id=1; npc.distance=0; player.instance=0; player.online=true;
            PhantomSpeech.english = i==1;
            b.ask(player,npc,"say","Test?",lines::add,()->{});
            assert b.sent.equals("say") && !CLIENT.answer.isDone();
            CLIENT.answer.complete(i<6?new Response(502,""):new Response(200,i==6?"ok":""));
            assert lines.isEmpty();
            if(i==2) player.online=false;
            if(i==3) player.instance++;
            if(i==4) npc.distance=2000;
            if(i==5) npc.id++;
            ThreadPool.flush();
            if(i==0) assert lines.equals(List.of("слышу, но тут не подскажу"));
            else if(i==1) assert lines.equals(List.of("heard you, dunno though"));
            else if(i==6) assert lines.equals(List.of("ok"));
            else assert lines.isEmpty();
            lines.clear();
        }
        for(String channel:List.of("whisper","shout","call")){
            b.ask(player,npc,channel,"hey",lines::add,spare);
            assert b.sent.equals(channel.equals("call")?"say":channel);
            CLIENT.answer.complete(new Response(502,""));
            ThreadPool.flush();
            assert lines.equals(List.of("spare"));
            lines.clear();
        }
        // Два адресата, ответы в обратном порядке. Заготовка должна дойти только первому.
        var other = new Player();
        b.ask(player,npc,"say","привет",s->lines.add("A:"+s),()->{});
        var pending = CLIENT.answer;
        b.ask(other,new Npc(),"say","hey",s->lines.add("B:"+s),()->{});
        CLIENT.answer.complete(new Response(200,"ok"));
        pending.complete(new Response(502,""));
        ThreadPool.flush();
        assert lines.equals(List.of("B:ok","A:ку :)"));
        lines.clear();
        fallback(player,other,"whisper",List.of(),null,null,"?");
        fallback(player,other,"party",List.of(Order.FOLLOW),null,null,"?");
        fallback(player,other,"overheard",List.of(),null,null,"?");
        assert lines.equals(List.of("whisper:ага","party:иду"));
        lines.clear();
        // Приказ не вышел: согласия без дела нет.
        fallback(player,other,"party",List.of(Order.FOLLOW),"нельзя: тактикой командует другой",null,"?");
        assert !lines.equals(List.of("party:иду")) && lines.size()==1:lines;
        lines.clear();
        // Рассказ о событии мира: один раз, не в ответ на подслушанное и не вместо приказа.
        fallback(player,other,"whisper",List.of(),null,null,"про осаду");
        fallback(player,other,"overheard",List.of(),null,null,"про осаду");
        fallback(player,other,"party",List.of(Order.FOLLOW),null,null,"про осаду");
        assert lines.equals(List.of("whisper:legend","party:иду")):lines;
        lines.clear();
        // Новогоднее поздравление: ответ заготовкой, но не вместо готовой строки и не вместо приказа.
        fallback(player,other,"whisper",List.of(),null,null,"с новым годом!");
        fallback(player,other,"whisper",List.of(),null,"готово","с новым годом!");
        fallback(player,other,"party",List.of(Order.FOLLOW),null,null,"с новым годом!");
        assert lines.equals(List.of("whisper:и тебя","whisper:готово","party:иду")):lines;
    }
}
"""
