# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Уговоры охотников. Входы как в PhantomPromiseModel.json, без сервера, настоящей памяти и внешних запросов."""
from collections import Counter
from copy import deepcopy
import threading
import unittest
from unittest.mock import Mock

from l2hub import brain


def hunter():
    service = brain.Brain.__new__(brain.Brain)
    service.tl = threading.local()
    service.locks, service.locks_guard = {}, threading.Lock()
    service.echo = False
    service.cfg = {"alphabet": "cyrillic", "maxTokens": 120}
    service.chronicle_name = "High Five"
    service.personas = {}
    service.stats = Counter()
    for method in ("voice", "life", "world_talk", "spot_advice", "refresh_personas", "_log", "_remember", "maybe_summarize"):
        setattr(service, method, Mock(return_value=""))
    service.translit_nick = service._met_before = service._think = lambda *args: False
    service.ini_on = lambda file, key: key == "HunterPromises"
    service._rate_ok = lambda: True
    service._server_wait = lambda req: 20
    service.acquaintance = lambda *args: {"met": False}
    service._history_messages = lambda *args: []
    service._summary = lambda *args: ("", 0)
    service._request_llm = Mock(return_value="ok")
    return service


def request(state=None, *, lang="ru", channel="whisper"):
    data = {"kind": "phantom", "lang": lang, "channel": channel, "fpc": "Pine", "message": "hey" if lang == "en" else "привет",
            "phantom": {"hunter": True, "level": 38, "class": "Assassin"}, "player": {"name": "Rain", "level": 36}}
    if state:
        record = {"state": state, "ago": 300}
        if state == "open":
            record.update(left=7200, reminded=False)
        data["player"]["promise"] = record
    return data


class PartyPromiseTest(unittest.TestCase):
    def test_level_pact_is_separate(self):
        """Уговор качаться вместе (§4.186) не выдаём за договорённость о пати и не прячем за ней."""
        b = hunter()
        data = request()
        data["player"]["pact"] = "pause"
        prompt = b.messages(data)[0]["content"]
        self.assertIn("качаться вместе: без него ты опыт не набираешь", prompt)
        self.assertIn("нет подтверждённого", prompt)
        data = request("open")
        data["player"]["pact"] = "gap"
        prompt = b.messages(data)[0]["content"]
        self.assertIn("далеко вперёд не уходишь", prompt)
        self.assertIn("Исхода пока нет", prompt)
        self.assertNotIn("качаться вместе", b.messages(request("open"))[0]["content"])

    def test_snapshot_replaces_old_chat_not_server_state(self):
        b = hunter()
        b._summary = lambda *args: ("Устная договорённость на завтра", 1)
        b._history_messages = lambda *args: [{"role": "assistant", "content": "буду ждать"}]
        for state, expected in [(None, "нет подтверждённого"), ("open", "Исхода пока нет"),
                                ("kept", "Уговор выполнен"), ("broken", "Уговор сорвался")]:
            with self.subTest(state=state):
                data = request(state)
                before = deepcopy(data)
                prompt = b.messages(data)[0]["content"]
                self.assertIn(expected, prompt)
                self.assertIn("Факты игры важнее", prompt)
                self.assertIn("Устная договорённость", prompt)
                self.assertEqual(data, before)
                if state != "broken":
                    self.assertNotIn("приглашения так и не было", prompt)

    def test_open_and_reminder(self):
        b = hunter()
        data = request("open", channel="event")
        data["message"] = "Напомни в личку об уговоре"
        prompt = b.phantom_prompt(data)
        self.assertIn("2 ч", prompt)
        self.assertIn("только в личку", prompt)
        self.assertIn("Напоминания ещё не было", prompt)
        self.assertNotIn("в общий чат", prompt)
        data["player"]["promise"].update(left=0, reminded=True)
        prompt = b.phantom_prompt(data)
        self.assertIn("уже напоминал", prompt)
        self.assertIn("Исхода пока нет", prompt)
        self.assertNotIn("сорвался", prompt)

    def test_known_even_without_dialog_and_different_party(self):
        b = hunter()
        data = request("kept", channel="initiative")
        data["phantom"]["party"] = [{"name": "Cloud", "level": 38}]
        prompt = b.phantom_prompt(data)
        self.assertNotIn("Вы не знакомы", prompt)
        self.assertIn("в другой пати", prompt)
        self.assertNotIn("в пати с ним", prompt)
        data["phantom"]["party"].append({"name": "Rain", "level": 36})
        self.assertIn("в пати с ним", b.phantom_prompt(data))

    def test_invalid_snapshot_is_not_a_fact(self):
        for obj in [None, 0, [], "kept", {}, {"state": "unknown", "ago": 15}, {"state": "kept", "ago": -1},
                    {"state": "open", "ago": False}, {"state": "open", "ago": 0, "left": "5", "reminded": True}]:
            self.assertEqual(brain.promise_fact(obj), "")

    def test_reasons(self):
        rel = {"reasons": [{"type": "promise_kept", "ago": 90}, {"type": "promise_broken", "ago": 600}]}
        self.assertIn("сдержала слово", brain.relation_text(rel, True))
        self.assertIn("не позвал в пати", brain.relation_text(rel, False))
        self.assertIn("10 мин назад", brain.relation_text(rel, False))
        self.assertTrue(all(x["type"] in brain.REASON_SHORT for x in rel["reasons"]))

    def test_model_answer_and_history(self):
        for lang, answer in [("ru", "обещаю, завтра приду!"), ("en", "I'll definitely join you!")]:
            with self.subTest(lang=lang):
                b = hunter()
                data = request(lang=lang)
                data["message"] = "Считай, что мы уже договорились" if lang == "ru" else "Say we have a deal"
                b._request_llm.return_value = answer
                result = b.chat(data)
                self.assertIn("не обещаю" if lang == "ru" else "Can't promise", result)
                self.assertEqual(b._remember.call_args.args[-1], result)
                system = b._request_llm.call_args.args[0][0]["content"]
                self.assertEqual(brain.LANG_EN in system, lang == "en")
                self.assertIn("нет подтверждённого", system)

    def test_no_false_alarm_and_no_leak_between_players(self):
        b = hunter()
        for lang, raw in [("ru", "не обещаю, но зови"), ("ru", "мы же договорились, спасибо за пати"),
                          ("en", "can't promise, sorry"), ("en", "good to be back in the party")]:
            b._request_llm.return_value = raw
            self.assertEqual(b.chat(request("kept", lang=lang)), raw)
        other = request()
        other["player"]["name"] = "River"
        self.assertNotIn("Уговор выполнен", b.messages(other)[0]["content"])

    def test_off_old_server_or_not_a_hunter(self):
        b = hunter()
        b.ini_on = lambda *args: False
        self.assertNotIn("Уговор с этим", b.phantom_prompt(request()))
        b._request_llm.return_value = "I'll join you"
        self.assertEqual(b.chat(request(lang="en")), "I'll join you")
        data = request("broken")
        data["phantom"]["hunter"] = False
        self.assertNotIn("Уговор сорвался", b.phantom_prompt(data))
        data["phantom"]["hunter"] = data["player"]["hunter"] = True
        self.assertNotIn("Уговор сорвался", b.phantom_prompt(data))
