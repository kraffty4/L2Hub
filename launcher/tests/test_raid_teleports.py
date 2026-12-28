# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Админские телепорты к рейд-боссам High Five: патч 0711 собран tools/raid_teleports.py, кнопки сходятся с боссами сервера."""
import re
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import raid_teleports as rt  # noqa: E402

from l2hub.patching import apply_patch, parse_patch  # noqa: E402

PATCH = ROOT / "patches/ct26_highfive/0711-raid-teleports.patch"
HEAD = "<html><title>Admin Teleports</title>\r\n<body>\r\n<center>\r\n"


def page(*buttons: str) -> bytes:
    return (HEAD + "".join(f"{b}\r\n" for b in buttons) + "</center>\r\n</body></html>").encode()


class RaidTeleports(unittest.TestCase):
    def world(self) -> Path:
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for sub in (rt.DIR, "dist/game/data/stats/npcs", "dist/db_installer/sql/game"):
            (root / sub).mkdir(parents=True)
        names = {1: ("Right Name", 25), 2: ("Moved &amp; Grown", 61), 3: ("Newcomer", 85), 4: ("Quest One", 50), 5: ("Gone", 30)}
        names |= {i: (name, 80 + n % 5) for name, ids in rt.SCRIPTED.items() for n, i in enumerate(ids)}
        (root / "dist/game/data/stats/npcs/all.xml").write_text("<list>" + "".join(f'<npc id="{i}" level="{lv}" type="RaidBoss" name="{n}">' for i, (n, lv) in names.items()) + "</list>", encoding="utf-8")
        (root / "dist/db_installer/sql/game/raidboss_spawnlist.sql").write_text(
            "INSERT INTO x VALUES\n(1,1000,1000,10,0),\n(2,50000,50000,20,0),\n-- (4,90000,90000,30,0), -- Quest One (Spawn by Quest)\n-- (5,70000,70000,30,0), -- Gone\n(3,30000,30000,40,0);\n", encoding="utf-8")
        old = {20: [rt.button("Wrong Name", [25], (1000, 1000, 10), rt.WIDE)], 50: [rt.button("Quest One", [50], (90000, 90000, 30), rt.WIDE), rt.button("Moved & Grown", [56], (50400, 50000, 20), rt.WIDE)],
               60: [rt.button("Moved & Grown", [65], (50400, 50000, 20), rt.WIDE)], 80: [rt.button("Kechi", [70], (7, 7, 7), rt.WIDE)]}
        for n in rt.PAGES:
            (root / rt.DIR / f"raid_{n}.htm").write_bytes(page(*old.get(n, [rt.button("Sailren", [80], (n, n, n), rt.WIDE)])))
        (root / rt.DIR / rt.SPECIAL).write_bytes((HEAD + "<table width=256>\r\n<tr>\r\n<td align=center>" + rt.button("Zaken", [60], (9, 9, 9), rt.CELL) + "\r\n</tr>\r\n</table>\r\n</center>\r\n</body></html>").encode())
        return root

    def test_build(self):
        root = self.world()
        new = rt.build(root)
        labels = {name: re.findall(r'value="([^"]*)"', text) for name, text in new.items()}
        self.assertEqual(labels["raid_20.htm"], ["Right Name (25)"])
        # Кнопка квестового босса осталась, выросший переехал на свою страницу и стоит там один раз, на точке таблицы.
        self.assertEqual(labels["raid_50.htm"], ["Quest One (50)"])
        self.assertEqual(labels["raid_60.htm"], ["Moved & Grown (61)"])
        self.assertIn("admin_move_to 50000 50000 20", new["raid_60.htm"])
        self.assertIn("Newcomer (85)", labels["raid_80.htm"])
        self.assertNotIn("Gone (30)", sum(labels.values(), []))
        self.assertEqual([re.sub(r" \(.*", "", x) for x in labels[rt.SPECIAL]], ["Zaken", "Lilith", "Anakim"])

    def test_patch_round_trip(self):
        root = self.world()
        new = rt.build(root)
        path = root / "x.patch"
        path.write_bytes(rt.patch(root, new))
        apply_patch(root, path)
        for name, text in new.items():
            self.assertEqual((root / rt.DIR / name).read_bytes(), text.encode())
        self.assertEqual(rt.build(root), {})

    def test_shipped(self):
        data = PATCH.read_bytes()
        files = parse_patch(data)
        self.assertEqual(len(files), 8)
        self.assertTrue(all(f.path.startswith(rt.DIR) for f in files))
        added = [line[1:].decode() for line in data.split(b"\n") if line.startswith(b"+") and not line.startswith(b"+++")]
        self.assertTrue(all(line.endswith("\r") for line in added if "<" in line and "</html>" not in line))
        text = "\n".join(added)
        for name in ("Beleth's Eye (35)", "Wizard of Storm Teruk (40)", "Drake Lord (85)", "Lilith (80)", "Antharas (85)", "Zaken (60, 83)"):
            self.assertIn(f'value="{name}"', text)
        # Кристальные пещеры ставят прежних Kechi, Tears и Baylor: их кнопки не тронуты.
        for name in ("Kechi", "Tears", "Baylor", "Anais"):
            self.assertNotIn(f'value="{name}', text)


if __name__ == "__main__":
    unittest.main()
