# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Мозги в английском мире: в промпт не идут правило алфавита и «по-русски», имена спотов — со стороной света по-английски,
а ядро получает имя из своего списка; русский мир — как был. Форум несёт язык запроса."""
import threading
import unittest
from unittest.mock import patch

from l2hub import brain, forum

RU_MARKS = ("по-русски", "кириллиц", "транслит", "го, пт", "до 40-го и сет C")
SPOT = "Dark Elf Starting · восток"


class FakeKnowledge:
    def kb(self):
        return {"spots": {SPOT: {"region": "Dark Elf Village", "min": 3, "max": 8}}}

    def text(self, *_a, **_k):
        return ""

    def choices(self, _kb, _level, _skip, _n):
        return [SPOT, "Cruma Marshlands"]


STUBS = {"voice": lambda self, f: "", "life": lambda self, f: "", "world_talk": lambda self, *a, **k: "", "spot_advice": lambda self, r: "",
         "_met_before": lambda self, *a: False, "ini_on": lambda self, *a: False, "_past_decisions": lambda self, f: [],
         "experience": lambda self, f, lv: "", "_lessons": lambda self, f: ("", 0, 0, 0.0), "translit_nick": lambda self, f: False,
         "_log": lambda self, *a: None, "_remember": lambda self, *a: None, "_strategy_rate_ok": lambda self: True, "_think": lambda self, r: False, "_rate_ok": lambda self: True}
CHAT = {"fpc": "Tink", "npc": {"level": 30, "town": "Gludio"}, "player": {"name": "Bob", "level": 20, "class": "Human_Fighter"}, "channel": "whisper", "message": "hi"}
PHANTOM = {"fpc": "Tink", "kind": "phantom", "channel": "whisper", "message": "hi", "player": {"name": "Bob", "level": 20},
           "phantom": {"hunter": True, "level": 30, "class": "Assassin", "state": f"качаешься на споте {SPOT} (мобы 3-8 ур.)"}}
STRATEGY = {"fpc": "Tink", "kind": "strategy", "goal": "до 40-го", "test": "", "hunter": {"level": 30, "spot": SPOT, "spotMin": 3, "spotMax": 8},
            "options": [{"tag": "SPOT_TO", "arg": "spot"}], "afk": [5, 30]}


class EnglishPromptCheck(unittest.TestCase):
    def setUp(self):
        self.patches = [patch.object(brain.Brain, name, value, create=True) for name, value in STUBS.items()]
        for p in self.patches:
            p.start()

    def tearDown(self):
        for p in self.patches:
            p.stop()

    def make(self, lang: str, alphabet: str = "cyrillic") -> brain.Brain:
        service = brain.Brain.__new__(brain.Brain)
        service.tl = threading.local()
        service.tl.lang = lang
        service.settings = {"voice": {"live": True, "swear": True, "world": False, "forum": True}}
        service.cfg = {"alphabet": alphabet, "maxTokens": 120}
        service.echo = False
        service.chronicle_name = "High Five"
        service.personas = {"Tink": {"race": "Dark Elf", "class": "Assassin", "level": 30}}
        service.knowledge = FakeKnowledge()
        service.stats = {"errors": 0, "llmOk": True, "lastError": "", "decisions": 0, "extended": 0, "requests": 0, "replies": 0, "silent": 0}
        service.test_tags = {}
        return service

    def prompts(self, service: brain.Brain) -> list[str]:
        return [service.system_prompt(CHAT), service.phantom_prompt(PHANTOM, False), service.strategy_prompt(STRATEGY)]

    def test_english_world_has_no_russian_language_instruction(self):
        for alphabet in brain.ALPHABET_RULES:
            for prompt in self.prompts(self.make("en", alphabet)):
                for mark in RU_MARKS:
                    self.assertNotIn(mark, prompt, f"{alphabet}: «{mark}» в английском промпте")
                self.assertFalse(any(rule.strip() in prompt for rule in brain.ALPHABET_RULES.values()))
        chat, phantom, strategy = self.prompts(self.make("en"))
        self.assertIn(brain.CHAT_SLANG_EN, chat)
        self.assertIn(brain.PARTY_SLANG_EN, phantom)
        self.assertIn("мысль от первого лица по-английски", strategy)
        self.assertIn("[[GOAL lvl 36 and a C set]]", strategy)

    def test_russian_world_keeps_its_rules(self):
        for alphabet, rule in brain.ALPHABET_RULES.items():
            chat, phantom, strategy = self.prompts(self.make("", alphabet))
            self.assertIn("по-русски — разговорно, можно игровой сленг (го, пт, фарм, дроп, сс, бсс, рб, лвл, ап, кх, пк). " + rule, chat)
            self.assertIn("говори как этот персонаж. " + rule, phantom)
            self.assertIn("[[GOAL до 36-го и сет C]] ещё покачаюсь тут.", strategy)
            self.assertNotIn(brain.CHAT_SLANG_EN, chat)
            self.assertNotIn("по-английски", strategy)

    def test_spot_sides_are_english_for_the_model_only(self):
        self.assertEqual(brain.spot_en(f"на {SPOT} (мобы 3-8 ур.); Ketra · северо-восток, Cruma · 1"), "на Dark Elf Starting · east (мобы 3-8 ур.); Ketra · northeast, Cruma · 1")
        sent = []
        english = self.make("en")
        with patch.object(english, "_request_llm", side_effect=lambda msgs, *a: sent.append(msgs) or "ok"):
            english.call_llm([{"role": "system", "content": f"Ты на споте {SPOT}."}, {"role": "user", "content": f"иди на {SPOT}"}])
        self.assertNotIn("восток", sent[0][0]["content"] + sent[0][1]["content"])
        self.assertIn("Dark Elf Starting · east", sent[0][1]["content"])
        russian = self.make("")
        with patch.object(russian, "_request_llm", side_effect=lambda msgs, *a: sent.append(msgs) or "ok"):
            russian.call_llm([{"role": "system", "content": f"Ты на споте {SPOT}."}])
        self.assertEqual(sent[1][0]["content"], f"Ты на споте {SPOT}.")

    def test_spot_from_the_english_answer_goes_to_the_core_by_its_own_name(self):
        english = self.make("en")
        with patch.object(english, "call_llm", lambda *a, **k: "[[SPOT_TO Dark Elf Starting · east]] [[GOAL lvl 40]] heading east"):
            self.assertEqual(english.decide(dict(STRATEGY)), f"[[SPOT_TO {SPOT}]] [[GOAL lvl 40]] heading east")
        for _ in range(6):
            self.assertRegex(english.decide(dict(STRATEGY, test="random")), r"^\[\[SPOT_TO (Dark Elf Starting · восток|Cruma Marshlands)\]\]")
        russian = self.make("")
        with patch.object(russian, "call_llm", lambda *a, **k: f"[[SPOT_TO {SPOT}]] иду"):
            self.assertEqual(russian.decide(dict(STRATEGY)), f"[[SPOT_TO {SPOT}]] иду")

    def test_cyrillic_clan_name_is_refused_in_an_english_world(self):
        for lang, want in (("en", ""), ("", "NochnyeVolki")):
            service = self.make(lang)
            with patch.object(service, "call_llm", lambda *a, **k: "Ночные волки"):
                self.assertEqual(service.clan_name({"fpc": "Tink"}), want)


    def test_background_notes_and_lessons_keep_the_world_language(self):
        rows = [(1, 0.0, 30, "HUNT", 1, "", 10, 1.0, 0, 100, 5, SPOT, 0)]
        for lang, word, other in (("en", "по-английски", "по-русски"), ("", "по-русски", "по-английски")):
            service = self.make(lang)
            for prompt in (service.summary_prompt("Tink", "Bob", "", [(1, "player", "hi", 0.0)]), service.lessons_prompt("Tink", 30, "", rows)):
                self.assertIn(word, prompt.lower())
                self.assertNotIn(other, prompt.lower())
            # Фоновый поток язык запроса не наследует (threading.local): его передают явно.
            service.locks_guard, service.summarizing, service.summary_retry = threading.Lock(), set(), {}
            seen = []
            with patch.object(service, "_summary", lambda *a: seen.append(service.english()) or ("", 0)), patch.object(service, "_stale_lines", lambda *a: []):
                before = set(threading.enumerate())
                service.maybe_summarize("Tink", "Bob")
                for thread in set(threading.enumerate()) - before:
                    thread.join(5)
            self.assertEqual(seen, [lang == "en"])


class ForumLanguageCheck(unittest.TestCase):
    def test_forum_brain_carries_the_request_language(self):
        with patch.object(brain.Brain, "__init__", lambda self, cid: setattr(self, "tl", threading.local())):
            self.assertTrue(forum._brain("ct26_highfive", "en").english())
            self.assertFalse(forum._brain("ct26_highfive", "ru").english())

    def test_forum_voice_is_english_in_an_english_world(self):
        service = brain.Brain.__new__(brain.Brain)
        service.tl = threading.local()
        service.tl.lang = "en"
        service.settings = {"voice": {"live": True, "swear": True}}
        service.cfg = {"alphabet": "auto"}
        service.personas = {}

        class Talk:
            @staticmethod
            def _row(_fpc):
                return {}
        service.talk = Talk()
        who = " ".join(forum._who(service, f"Nick{i}") for i in range(40))
        self.assertNotRegex(who, "бля|пиздец|хз|щас|privet|транслит")


if __name__ == "__main__":
    unittest.main()
