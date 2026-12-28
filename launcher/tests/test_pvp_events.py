# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Deathmatch, CtF и мирные ивенты High Five: ключи патча, сохранение по одному ивенту и прогноз окна."""
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes, my_changes, tvt

REPO = Path(__file__).parents[2]
PATCH = REPO / "patches/ct26_highfive/0685-pvp-event-rules.patch"


def ini_from_patches() -> dict:
    """Ключи L2HubEvents.ini со значениями, как их оставляет серия патчей: последний патч главнее."""
    keys = {}
    for file in sorted((REPO / "patches/ct26_highfive").glob("0*.patch")):
        text = file.read_bytes().decode("utf-8", "replace").replace("\r\n", "\n")
        for part in re.split(r"(?m)^\+\+\+ ", text)[1:]:
            if part.split("\n", 1)[0].endswith("config/Custom/L2HubEvents.ini"):
                keys.update(re.findall(r"(?m)^\+([A-Za-z]\w*) *=[ \t]*(.*?)[ \t]*$", part))
    return keys


class PvpEvents(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        custom = root / "server/game/config/Custom"
        custom.mkdir(parents=True)
        self.file = custom / "L2HubEvents.ini"
        self.profile = {"id": "ct26_highfive"}
        self.enterContext(patch.object(modes.catalog, "server_dir", return_value=root / "server"))
        self.enterContext(patch.object(modes.servers, "part_process", return_value=None))
        self.enterContext(patch.object(modes.paths, "BACKUPS", root / "backups"))
        self.shipped = ini_from_patches()
        self.file.write_bytes("".join(f"{k} = {v}\n" for k, v in self.shipped.items()).encode())
        (custom / "PhantomHunters.ini").write_bytes(b"HunterPvpEventMax = 12\n")

    def values(self):
        return {key: entry["value"] for key, entry in modes.calendar(self.profile)["pvp"].items()}

    def test_patch_ships_every_key_and_scripts_read_it(self):
        calendar = modes.calendar(self.profile)
        self.assertEqual(calendar["tvt"]["events"], list(tvt.EVENTS))
        code = PATCH.read_bytes().decode("utf-8")
        for event in ("Deathmatch", "CtF"):
            for key in tvt.RULES[event]:
                self.assertIn(key, self.shipped)
                # Свитки, множитель, медали и монстров читает общий класс по приставке, предел добора — configure.
                shared = re.search(r"Reward|HunterMax", key) and not key.endswith("WinnerAdena")
                known = f'event + "{key.removeprefix(event)}"' if shared else f'"{key}"'
                self.assertTrue(known in code or key.endswith("FightMinutes"), key)
        # Без правок игрока всё, как было у Mobius.
        self.assertEqual([self.shipped["Deathmatch" + k] for k in ("MinParticipants", "MaxParticipants", "WinnerAdena")], ["4", "24", "1000000"])
        self.assertEqual([self.shipped["CtF" + k] for k in ("MinParticipants", "MaxParticipants", "WinnerAdena")], ["4", "24", "100000"])
        self.assertEqual((self.shipped["Rabbits"], self.shipped["Race"]), ("False", "False"))
        # Ни один ключ не попал в сезонные события.
        self.assertFalse([e["key"] for e in calendar["events"] if e["key"].startswith(("TvT", "CtF", "Death", "Race", "Rabb", "Elp"))])

    def test_one_event_does_not_touch_neighbours(self):
        for event in tvt.EVENTS:
            before = self.values()
            changes = {event: "45 19 * * mon,fri", event + "MinLevel": "40", event + "MaxLevel": "60",
                       event + "MinLive": "2", event + "HunterMax": "0", event + "WinnerAdena": "0", event + "RewardScrolls": "False"}
            modes.set_calendar(self.profile, changes)
            self.assertEqual(self.values(), {**before, **changes})
        # Плохое значение соседа, попавшее в файл мимо окна, сохранить свой ивент не мешает.
        self.file.write_bytes(self.file.read_bytes().replace(b"CtFMaxParticipants = 24", b"CtFMaxParticipants = 1"))
        modes.set_calendar(self.profile, {"DeathmatchMinParticipants": "6"})
        with self.assertRaises(ValueError):
            modes.set_calendar(self.profile, {"CtFMinParticipants": "6"})

    def test_each_event_is_validated(self):
        before = self.file.read_bytes()
        for event in tvt.EVENTS:
            for bad in ({event: "70 25 * * *"}, {event + "MinParticipants": "25"}, {event + "ReservedSlots": "25"},
                        {event + "MinLevel": "80", event + "MaxLevel": "60"}, {event + "FightMinutes": "121"},
                        {event + "RewardScrolls": "on"}, {event + "WinnerAdena": ""}, {event + "HunterMax": "-1"}):
                with self.subTest(bad=bad), self.assertRaises(ValueError):
                    modes.set_calendar(self.profile, {"PvpRewardMobs": "21", **bad})
                self.assertEqual(self.file.read_bytes(), before)

    def test_town_events(self):
        for bad in ({"ElpiesSchedule": "70 25 * * *"}, {"RabbitsSchedule": "0 */0 * * *"}, {"RaceMinutes": "0"},
                    {"RabbitsMinutes": "121"}, {"RaceRegistrationMinutes": "31"}, {"ElpiesMinutes": "0"}, {"RaceOnlyWithPlayers": "yes"}):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                modes.set_calendar(self.profile, bad)
        before = self.values()
        changes = {"RabbitsSchedule": "0 20 * * sat", "RabbitsMinutes": "15", "RaceSchedule": "", "ElpiesMinutes": "12"}
        modes.set_calendar(self.profile, changes)
        self.assertEqual(self.values(), {**before, **changes})

    def test_old_build_keeps_plain_rows(self):
        old = {k: v for k, v in self.shipped.items() if not k.startswith(("Deathmatch", "CtF", "Rabbits", "Race"))}
        old |= {"Deathmatch": "0 19 * * *", "DeathmatchFightMinutes": "7", "CtF": "", "CtFFightMinutes": "7"}
        self.file.write_bytes("".join(f"{k} = {v}\n" for k, v in old.items()).encode())
        self.assertEqual(modes.calendar(self.profile)["tvt"]["events"], ["TvT"])
        modes.set_calendar(self.profile, {"Deathmatch": "0 20 * * *", "DeathmatchFightMinutes": "5"})
        with self.assertRaisesRegex(ValueError, "DeathmatchMinLive"):
            modes.set_calendar(self.profile, {"DeathmatchMinLive": "1"})

    def test_changed_keys_lead_to_their_pages(self):
        for key, page in (("RabbitsMinutes", "event-rabbits"), ("RaceSchedule", "event-race"), ("CtFMinLive", "event-pvp"), ("DeathmatchLevelGap", "event-pvp"), ("L2Day", "event-seasonal")):
            self.assertEqual(my_changes._event_page(self.profile, key), page)

    @unittest.skipUnless(shutil.which("node"), "Для расчёта прогноза нужен Node.js")
    def test_window(self):
        js = Path(modes.__file__).parent / "ui/tvt.js"
        subprocess.run(["node", "-"], input=js.read_bytes() + b"""
const assert = require('node:assert/strict');
const at = (h, m) => new Date(2026, 11, 18, h, m);
const other = {name: 'A', pattern: '0 19 * * *', minutes: 19};
assert.deepEqual(pvpOverlap(at(19, 10), [other]), ['A']);
assert.deepEqual(pvpOverlap(at(19, 0), [other]), ['A']);
assert.deepEqual(pvpOverlap(at(19, 19), [other]), ['A']);
assert.deepEqual(pvpOverlap(at(19, 20), [other]), []);
assert.deepEqual(pvpOverlap(at(18, 59), [other]), []);
assert.deepEqual(pvpOverlap(at(19, 10), [{...other, pattern: ''}, {...other, minutes: NaN}]), []);
assert.deepEqual(pvpOverlap(null, [other]), []);
assert.equal(townForecast('0 */1 * * *', true, at(19, 0), 10), '');
assert.notEqual(townForecast('*/5 * * * *', true, at(19, 0), 10), '');
assert.notEqual(townForecast('0 19 * * *', false, at(19, 0), 10), '');
assert.notEqual(townForecast('', true, null, 10), '');
globalThis.esc = String;
const names = 'MinParticipants MaxParticipants ReservedSlots FightMinutes RegistrationMinutes MinLevel MaxLevel LevelGap MinLive HunterMax WinnerAdena RewardMobs RewardWinnerFactor RewardMedals RewardScrolls'.split(' ');
for (const ev of ['TvT', 'Deathmatch', 'CtF']) {
  const keys = names.map(n => ev + n);
  const html = tvtCard({tvt: {fields: Object.fromEntries(keys.map(k => [k, [0, 200, null]]))}, pvp: Object.fromEntries([ev, ...keys].map(k => [k, {value: '5'}]))}, ev);
  assert.deepEqual([...html.matchAll(/data-cal="(\\w+)"/g)].map(m => m[1]).sort(), [ev, ...keys].sort());
  assert.ok(html.includes(`data-event="${ev}"`) && !html.includes('undefined'));
}
""", check=True, timeout=10)

    @unittest.skipUnless(shutil.which("node"), "Для проверки окна нужен Node.js")
    def test_overview_lists_town_events(self):
        js = (Path(modes.__file__).parent / "ui/world.js").read_text(encoding="utf8")
        fn = js[js.index("  function nextEvents("):js.index("  window.nextWorldEvent")]
        subprocess.run(["node", "-"], input=(fn + """
const assert = require('node:assert/strict');
assert.deepEqual(nextEvents({schedule: {pvp: {enabled: true, events: [{id: 'CtF', next: 5}]}, elpies: {}, town: [{title: 'Кролики', next: 3}, {title: 'Забег', next: null}]}}), [[3, 'Кролики'], [5, 'CtF']]);
assert.deepEqual(nextEvents({}), []);
""").encode(), check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
