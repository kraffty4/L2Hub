# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Отчёт пользователя на 1.0.15 (2026-12-09), две вещи.

1. «Разум» со своей моделью в Ollama (qwen3.5:4b, deepseek-r1:8b): «Проверить» — «пустой ответ», замер — «пустые ответы».
   Модели думающие: размышление съедает лимит ответа, content пустой. Мозги теперь шлют своей модели
   reasoning_effort = "none"; серверу, который поля не знает (HTTP 400/422), запрос повторяется без него;
   <think>…</think> из ответа вырезается. 1.0.19, после проверки на настоящей Ollama 0.40.21: deepseek-r1 думает,
   чем ни проси, — пустой ответ с мыслями повторяется с запасом токенов под них, модель запоминается (LOCAL_THINKS).
2. Геодата C4: загрузчик 1.0.15 сдавался после трёх обрывов на весь файл, хотя каждый раз докачивал. Теперь считаются
   только попытки подряд без единого нового байта.

Без сети и без моделей: серверы — локальные http."""
import hashlib
import http.server
import json
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import brain, l2solo

DATA = bytes(range(256)) * 4000
SHA = hashlib.sha256(DATA).hexdigest()


def serve(handler):
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


class ModelServer:
    """OpenAI-совместимый сервер своей модели. kind: ollama — пусто, пока размышление не выключено полем; strict — HTTP 400
    на незнакомое поле; tags — мысли внутри content; r1 — как deepseek-r1 в Ollama 0.40.21: думает всегда, 300 токенов,
    мысли в message.reasoning, ответ — только если лимит больше; cut — мысль в content обрывается при любом лимите."""

    def __init__(self, kind):
        self.bodies = []
        me = self

        class H(http.server.BaseHTTPRequestHandler):
            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                me.bodies.append(body)
                msg = {"role": "assistant", "content": "связь есть"}
                if kind == "ollama" and body.get("reasoning_effort") != "none":
                    msg = {"role": "assistant", "content": "", "reasoning": "Пользователь спрашивает про связь. Надо подумать…"}
                if kind == "strict" and "reasoning_effort" in body:
                    self.send_response(400)
                    self.end_headers()
                    self.wfile.write(b'{"error": "Unrecognized request argument supplied: reasoning_effort"}')
                    return
                if kind == "r1":
                    msg = {"role": "assistant", "content": "связь есть" if body["max_tokens"] > 300 else "",
                           "reasoning": "Okay, the user is asking about checking the connection…"}
                if kind == "tags":
                    msg["content"] = "<think>\nТак, что ответить…\n</think>\n\nсвязь есть"
                if kind == "cut":
                    msg["content"] = "<think>\nТак, что отве"
                out = json.dumps({"choices": [{"message": msg}], "usage": {}}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(out)))
                self.end_headers()
                self.wfile.write(out)

            def log_message(self, *a):
                pass

        self.srv = serve(H)
        self.url = f"http://127.0.0.1:{self.srv.server_address[1]}/v1"

    def close(self):
        self.srv.shutdown()
        self.srv.server_close()


def make_brain(url, mode="local", model="deepseek-r1:8b"):
    b = object.__new__(brain.Brain)
    b.cfg = {"mode": mode, "model": model, "baseUrl": url, "maxTokens": 16}
    b.settings = {"api": {"keyFile": "x.key"}}
    b.refresh = lambda: None
    b.key = lambda: "k"
    return b


MSGS = [{"role": "user", "content": "Связь есть?"}]


class LocalThinkingModel(unittest.TestCase):
    def setUp(self):
        brain.LOCAL_PLAIN.clear()
        brain.LOCAL_THINKS.clear()
        p = patch.object(brain, "record_usage", lambda *a, **k: None)
        p.start()
        self.addCleanup(p.stop)
        self.addCleanup(brain.LOCAL_PLAIN.clear)
        self.addCleanup(brain.LOCAL_THINKS.clear)

    def ask(self, kind, **kw):
        srv = ModelServer(kind)
        self.addCleanup(srv.close)
        b = make_brain(srv.url, **kw)
        return srv, b, b._request_llm(MSGS, None, 1.0, False, False)

    def test_ollama_gets_thinking_switched_off(self):
        srv, _b, text = self.ask("ollama")
        self.assertEqual(text, "связь есть")
        self.assertEqual(srv.bodies[0]["reasoning_effort"], "none")
        self.assertEqual(len(srv.bodies), 1)

    def test_strict_server_falls_back_and_remembers(self):
        srv, b, text = self.ask("strict")
        self.assertEqual(text, "связь есть")
        self.assertEqual(["reasoning_effort" in x for x in srv.bodies], [True, False])
        self.assertEqual(b._request_llm(MSGS, None, 1.0, False, False), "связь есть")
        self.assertEqual(len(srv.bodies), 3)  # третий запрос — сразу без поля
        self.assertNotIn("reasoning_effort", srv.bodies[2])

    def test_model_that_cannot_stop_thinking_gets_a_reserve(self):
        srv, b, text = self.ask("r1")
        self.assertEqual(text, "связь есть")
        self.assertEqual([x["max_tokens"] for x in srv.bodies], [16, 16 + brain.LOCAL_THINK_TOKENS])
        self.assertEqual(b._request_llm(MSGS, None, 1.0, False, False), "связь есть")
        self.assertEqual(len(srv.bodies), 3)  # дальше — сразу с запасом, без пустого первого запроса
        self.assertEqual(srv.bodies[2]["max_tokens"], 16 + brain.LOCAL_THINK_TOKENS)

    def test_model_that_obeys_gets_no_reserve(self):
        srv, _b, _text = self.ask("ollama")
        self.assertEqual(srv.bodies[0]["max_tokens"], 16)
        self.assertFalse(brain.LOCAL_THINKS)

    def test_think_tags_are_stripped(self):
        srv, _b, text = self.ask("tags")
        self.assertEqual(text, "связь есть")
        self.assertEqual(len(srv.bodies), 1)
        srv, _b, text = self.ask("cut")
        self.assertEqual(text, "")  # мысль обрывается и с запасом — в чат не идёт ничего
        self.assertEqual(len(srv.bodies), 2)  # одна попытка с запасом, не бесконечный цикл

    def test_cloud_is_untouched(self):
        srv, _b, text = self.ask("tags", mode="api", model="some-model")
        self.assertNotIn("reasoning_effort", srv.bodies[0])
        self.assertIn("<think>", text)  # облачный ответ не трогаем


class Site:
    """«l2solo.com»: первые cut ответов отдают только cut_bytes и рвут соединение; Range понимает; целому файлу — 416."""

    def __init__(self, cut=0, cut_bytes=100_000):
        self.requests = []
        me = self

        class H(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                rng = self.headers.get("Range")
                me.requests.append(rng)
                start = int(rng.split("=")[1].split("-")[0]) if rng else 0
                if start >= len(DATA):
                    self.send_response(416)
                    self.end_headers()
                    return
                body = DATA[start:]
                self.send_response(206 if rng else 200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                if len(me.requests) <= cut:
                    self.wfile.write(body[:cut_bytes])
                    self.wfile.flush()
                    self.connection.shutdown(2)
                    return
                self.wfile.write(body)

            def log_message(self, *a):
                pass

        self.srv = serve(H)
        self.url = f"http://127.0.0.1:{self.srv.server_address[1]}/geodata-test.zip"

    def close(self):
        self.srv.shutdown()
        self.srv.server_close()


class GeodataManyBreaks(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.archive = Path(self.tmp.name) / "downloads" / "geodata-test.zip"
        p = patch.object(l2solo.time, "sleep", lambda s: None)
        p.start()
        self.addCleanup(p.stop)
        self.addCleanup(self.tmp.cleanup)

    def test_eight_breaks_with_progress_still_finish(self):
        site = Site(cut=8)
        log = []
        try:
            l2solo._download_geodata(site.url, SHA, self.archive, out=log.append)
        finally:
            site.close()
        self.assertEqual(self.archive.read_bytes(), DATA)
        self.assertEqual(len(site.requests), 9)
        self.assertTrue(all(r and r.startswith("bytes=") for r in site.requests[1:]), site.requests)
        self.assertEqual(sum("докачиваю" in s for s in log), 8)

    def test_gives_up_after_three_tries_without_a_byte(self):
        site = Site(cut=99, cut_bytes=0)
        try:
            with self.assertRaises(RuntimeError) as cm:
                l2solo._download_geodata(site.url, SHA, self.archive, out=lambda s: None)
        finally:
            site.close()
        self.assertEqual(len(site.requests), l2solo.GEODATA_TRIES)
        self.assertIn("ещё раз", str(cm.exception))
        self.assertIn(site.url, str(cm.exception))

    def test_complete_part_is_accepted(self):
        self.archive.parent.mkdir(parents=True)
        self.archive.with_name(self.archive.name + ".part").write_bytes(DATA)
        site = Site()
        try:
            l2solo._download_geodata(site.url, SHA, self.archive, out=lambda s: None)
        finally:
            site.close()
        self.assertEqual(self.archive.read_bytes(), DATA)


if __name__ == "__main__":
    unittest.main()
