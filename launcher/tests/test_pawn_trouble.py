# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Проблемы пешек: свод по местам (PhantomTroubleModel), очищенная копия и согласие. Без «Да» файла в отчёте нет."""
import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from l2hub import api, feedback, paths, pawntrouble, report

if __package__:
    from .test_clan_recruit_result import JAVA, java_command
else:
    from test_clan_recruit_result import JAVA, java_command

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import pawn_trouble as tool  # noqa: E402

CHECK = """package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.managers.phantom.PhantomTroubleModel.Kind;

public class Check
{
	static void add(PhantomTroubleModel book, Kind kind, int pawn, int x, int y, int z, boolean fight, long now)
	{
		book.add(kind, pawn, 40 + pawn, x, y, z, new int[] {1, -2, 3}, "Spot \\"A\\" \\\\ north", 20101, fight, now);
	}

	static void same(Object want, Object got, String what)
	{
		if (!want.equals(got))
		{
			throw new AssertionError(what + ": " + got + " вместо " + want);
		}
	}

	public static void main(String[] args)
	{
		final PhantomTroubleModel book = new PhantomTroubleModel();
		book.load(null, "139-abc", 1000);
		for (int i = 0; i < 5; i++)
		{
			add(book, Kind.STUCK, i % 3, 1000 + i, -1000, -3000, i == 0, 2000 + i);
		}
		add(book, Kind.STUCK, 1, 1000 + PhantomTroubleModel.CELL, -1000, -3000, false, 2100);
		add(book, Kind.STUCK, 1, 1000, -1000, -3000 + PhantomTroubleModel.LAYER, false, 2100);
		add(book, Kind.DIED, 1, 1000, -1000, -3000, false, 2100);
		add(book, Kind.DIED, 2, 1000 - 900, -1000, -3000, false, 2200);
		same(4, book.size(), "застревания — клетками и слоями, смерти — районом");
		final String json = book.toJson();
		same(false, book.changed(), "записано");
		System.out.println(json);
		// Перезапуск: то, что накопилось до чтения, складывается с прежним.
		final PhantomTroubleModel next = new PhantomTroubleModel();
		add(next, Kind.STUCK, 7, 1002, -1000, -3000, false, 5000);
		next.load(json, "139-abc", 5000);
		same(4, next.size(), "после перезапуска");
		same("STUCK 1002, -1000, -3000 x6, pawns 4, in fight 1, Spot \\"A\\" \\\\ north", next.top(1).get(0), "сложилось");
		same(json.split("places")[0], next.toJson().split("places")[0], "шапка прежняя");
		// Другая геодата или мусор — заново.
		for (String[] bad : new String[][] {{json, "140-abc"}, {"{", "139-abc"}, {json.replace("\\"version\\":2", "\\"version\\":1"), "139-abc"}})
		{
			final PhantomTroubleModel fresh = new PhantomTroubleModel();
			fresh.load(bad[0], bad[1], 9000);
			same(0, fresh.size(), "заново");
		}
		// Старые строки без снимка и новый снимок в одном файле. При потере цели старый моб не должен оставаться.
		final PhantomTroubleModel history = new PhantomTroubleModel();
		history.load(json, "139-abc", 5000);
		history.add(Kind.FROZE, 1, 42, 100, 0, 0, null, "spot", 123, false, 6000, new PhantomTroubleModel.Freeze("CAST", 640, 750, false));
		final PhantomTroubleModel loaded = new PhantomTroubleModel();
		loaded.load(history.toJson(), "139-abc", 7000);
		same(5, loaded.size(), "сохранён старый свод");
		same(true, loaded.toJson().contains("\\"intention\\":\\"CAST\\",\\"skillRange\\":640,\\"targetDistance\\":750,\\"visible\\":false"), "снимок застывшего");
		loaded.add(Kind.FROZE, 1, 42, 100, 0, 0, null, "spot", 0, false, 8000, new PhantomTroubleModel.Freeze("MOVE_TO", -1, -1, null));
		same(false, loaded.toJson().contains("\\"mob\\":123"), "старый моб");
		same(true, loaded.toJson().contains("\\"visible\\":null"), "нет цели");
		// Предел: уходит самое редкое, частое остаётся.
		for (int i = 0; i < (PhantomTroubleModel.PLACES * 2); i++)
		{
			add(next, Kind.FROZE, 1, i * 1000, 0, 0, false, 10000 + i);
		}
		same(PhantomTroubleModel.PLACES, next.size(), "предел");
		same(true, next.top(1).get(0).startsWith("STUCK 1002"), "частое осталось");
	}
}
"""


def run_model(test) -> str:
    java = java_command()
    if not java:
        test.skipTest("Нужен JDK 17+")
    root = Path(test.enterContext(tempfile.TemporaryDirectory()))
    (root / "PhantomTroubleModel.java").write_text((JAVA / "PhantomTroubleModel.java").read_text(encoding="utf8"), encoding="utf8")
    (root / "Check.java").write_text(CHECK, encoding="utf8")
    javac = java.with_name("javac" + java.suffix)
    r = subprocess.run([javac, "-encoding", "UTF-8", "-d", ".", "PhantomTroubleModel.java", "Check.java"], cwd=root, capture_output=True, timeout=60)
    test.assertEqual(r.returncode, 0, (r.stdout + r.stderr).decode("utf8", "replace"))
    r = subprocess.run([java, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-cp", ".", "org.l2jmobius.gameserver.managers.phantom.Check"], cwd=root, capture_output=True, timeout=40)
    test.assertEqual(r.returncode, 0, (r.stdout + r.stderr).decode("utf8", "replace"))
    return r.stdout.decode("utf8")


class PawnTrouble(unittest.TestCase):
    def world(self, text: str) -> tuple[Path, dict]:
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (root / "server/game/log").mkdir(parents=True)
        (root / "server/game/log" / pawntrouble.FILE).write_text(text, encoding="utf-8")
        for target in (patch.object(paths, "DATA", root / "data"), patch.object(paths, "DB_DIR", root / "db"), patch("l2hub.catalog.load_profiles", return_value={"x1": {"id": "x1"}}),
                       patch("l2hub.catalog.server_dir", return_value=root / "server"), patch("l2hub.l2solo.is_l2solo", return_value=False), patch("l2hub.geodata.active_set", return_value="l2j"),
                       patch("l2hub.report._logs", return_value={}), patch("l2hub.health.diagnostics", return_value=[])):
            self.enterContext(target)
        return root, {"id": "x1"}

    def test_server_file_reads_back(self):
        _, p = self.world(run_model(self))
        d = pawntrouble.read(p)
        self.assertEqual((d["geodata"], d["geodataSet"], d["since"], len(d["places"])), ("139-abc", "l2j", 1000, 4))
        first = d["places"][0]
        self.assertEqual((first["kind"], first["count"], first["pawns"], first["fight"], first["to"], first["spot"]), ("STUCK", 5, 3, 1, [1, -2, 3], 'Spot "A" \\ north'))
        s = pawntrouble.summary()
        self.assertEqual((s["places"], s["worlds"]), (4, ["x1"]))
        self.assertEqual({k["title"]: k["count"] for k in s["kinds"]}, {"застряли в дороге": 7, "погибли на споте": 2})

    def test_only_known_fields_leave(self):
        good = {"kind": "FROZE", "x": 1, "y": 2, "z": 3, "count": 4, "pawns": [1, 2], "spot": "S" * 200, "name": "Vasya", "chat": "привет", "to": [1, "x", 3], "mob": "Petya"}
        _, p = self.world(json.dumps({"version": 1, "geodata": "g", "since": 5, "player": "Vasya", "places": [good, {"kind": "CHAT", "count": 9}, {"kind": "STUCK", "count": 0}, "мусор", None]}))
        d = pawntrouble.read(p)
        text = json.dumps(d, ensure_ascii=False)
        self.assertEqual(len(d["places"]), 1)
        for secret in ("Vasya", "привет", "Petya", "CHAT"):
            self.assertNotIn(secret, text)
        self.assertEqual((d["places"][0]["pawns"], len(d["places"][0]["spot"]), d["places"][0]["to"], d["places"][0]["mob"]), (2, 80, [1, 0, 3], 0))

    def test_freeze_snapshot(self):
        row = {"kind": "FROZE", "count": 1, "intention": "CAST", "skillRange": 640, "targetDistance": 750, "visible": False}
        clean = pawntrouble._place(row)
        self.assertEqual({k: clean[k] for k in row}, row)
        for bad in ("Имя", ["CAST"], "CAST комментарий"):
            self.assertNotIn("intention", pawntrouble._place(dict(row, intention=bad)))
        self.assertNotIn("visible", pawntrouble._place(dict(row, kind="STUCK")))
        bad = pawntrouble._place(dict(row, visible="Имя", skillRange=True, targetDistance=10**30))
        self.assertEqual((bad["visible"], bad["skillRange"], bad["targetDistance"]), (None, -1, -1))

    def test_broken_or_empty(self):
        for text in ("", "{", "[]", '{"places":5}', '{"places":[]}'):
            with self.subTest(text=text):
                _, p = self.world(text)
                self.assertIsNone(pawntrouble.read(p))
                self.assertEqual(pawntrouble.summary()["places"], 0)

    def test_report_needs_consent(self):
        self.world(json.dumps({"version": 1, "geodata": "g", "since": 5, "places": [{"kind": "STUCK", "x": 1, "y": 2, "z": 3, "count": 4, "pawns": [1]}]}))

        def names(**kw):
            with zipfile.ZipFile(report.build(**kw)) as z:
                return set(z.namelist()), json.loads(z.read("summary.json"))
        inside = f"x1/{pawntrouble.FILE}"
        self.assertNotIn(inside, names()[0])
        full, _ = names(pawns=True)
        self.assertTrue({inside, "x1/profile.json", "x1/check.txt"} <= full)
        only, summary = names(pawns=True, logs=False)
        self.assertEqual(only, {"summary.json", inside})
        self.assertEqual(set(summary), {"l2hub", "time", "pawnsOnly"})

    def test_send(self):
        sent = []
        with patch.object(feedback, "install_id", return_value="0" * 32), patch.object(feedback, "_call", side_effect=lambda d: sent.append(d) or {}), patch.object(report, "build") as build:
            build.return_value = Path(self.enterContext(tempfile.TemporaryDirectory())) / "r.zip"
            build.return_value.write_bytes(b"zip")
            feedback.send("idea", "text")
            build.assert_not_called()
            feedback.send("idea", "text", pawns=True)
            build.assert_called_with(None, pawns=True, logs=False)
            feedback.send("bug", "text", attach=True)
            build.assert_called_with(None, pawns=False, logs=True)
        self.assertEqual(["report" in d for d in sent], [False, True, True])

    def test_only_true_is_consent(self):
        got = []
        with patch.object(feedback, "send", side_effect=lambda *a: got.append(a[-1]) or {}), patch.object(api.Api, "running", return_value=None):
            a = api.Api.__new__(api.Api)
            for value in (True, False, None, "yes", 1):
                a.send_feedback("idea", "text", "", "", False, "", value)
        self.assertEqual(got, [True, False, False, False, False])

    def test_tool(self):
        """В работу — место с разными пешками хотя бы в двух мирах; два отчёта одного мира — один мир, другая геодата — отдельно."""
        def world(since, last, *rows, geodata="g"):
            return {"chronicle": "x1", "geodata": geodata, "since": since, "places": [
                {"kind": k, "x": x, "y": 10, "z": 20, "count": n, "fight": 0, "pawns": p, "to": None, "spot": "", "mob": 0, "minLevel": 5, "maxLevel": 6, "first": 1, "last": last} for k, x, n, p in rows]}
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for i, data in enumerate([world(1, 100, ("STUCK", 5, 3, 2)), world(1, 200, ("STUCK", 5, 4, 2), ("FROZE", 900, 50, 9)), world(2, 100, ("STUCK", 60, 2, 2)), world(3, 100, ("STUCK", 5, 9, 9), geodata="h")]):
            if i == 1:
                data["places"][1].update(intention="ATTACK", skillRange=-1, targetDistance=141, visible=False)
            with zipfile.ZipFile(root / f"{i}.zip", "w") as z:
                z.writestr(f"x1/{pawntrouble.FILE}", json.dumps(data))
        rows = tool.merge(tool.worlds(tool.sources([root])))
        self.assertEqual([(r["kind"], r["geodata"], r["worlds"], r["count"], r["pawns"]) for r in rows if r["work"]], [("STUCK", "g", 2, 6, 4)])
        self.assertEqual(len(rows), 3)
        freeze, = [r for r in rows if r["kind"] == "FROZE"]
        self.assertEqual((freeze["intention"], freeze["skillRange"], freeze["targetDistance"], freeze["visible"]), ("ATTACK", -1, 141, False))


if __name__ == "__main__":
    unittest.main()
