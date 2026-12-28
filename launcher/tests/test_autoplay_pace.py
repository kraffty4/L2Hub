# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч 0754: автобой живого игрока выбирает следующего моба каждые 350 мс, пешки — прежние 700 (docs/PHANTOMS.md, 4.249).
Патч 0794: обе паузы — настройки, границы и умолчания в сервере, в ini и в окне одни.

Очереди и счётчик простоя — настоящие, из патча каждой хроники, на заглушках Mobius."""
import json
import re
import unittest
from pathlib import Path

if __package__:
    from .test_hunter_market_chat import run_java
else:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]
PATCHES = ROOT / "patches"
CHRONICLES = ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow")


KEYS = {"AutoPlayDelay": ("LIVE_DELAY", "AUTO_PLAY_DELAY", 350, 50), "AutoPlayPhantomDelay": ("TASK_DELAY", "AUTO_PLAY_PHANTOM_DELAY", 700, 100)}


def patch(chronicle, name="0754-autoplay-live-pace"):
    return (PATCHES / chronicle / f"{name}.patch").read_text(encoding="utf-8")


def after(chronicle):
    """Куски патча, какими они станут в файле: очереди, запуск, остановка."""
    text = patch(chronicle)
    hunks = [[row[1:] for row in h.split("\n")[1:] if row[:1] in (" ", "+")] for h in re.split(r"^@@ ", text, flags=re.M)[1:]]
    joined = ["\n".join(h) for h in hunks]
    helpers = next(h for h in joined if "private static boolean isLive(" in h)
    start = next(h for h in joined if "final boolean live = isLive(player);" in h)
    pool = next(h for h in joined if "new AutoPlay(pool)" in h)
    return joined[0], helpers, start, pool


class AutoplayPace(unittest.TestCase):
    def test_own_queues_and_the_same_patience(self):
        for chronicle in CHRONICLES:
            with self.subTest(chronicle):
                self.queues(chronicle, 350, 700)

    def test_paces_from_the_settings(self):
        """Числа соавтора: 50 мс себе, 500 пешкам."""
        for chronicle in CHRONICLES:
            with self.subTest(chronicle):
                self.queues(chronicle, 50, 500, settings=True)

    def test_server_ini_and_window_agree(self):
        rules = json.loads((ROOT / "launcher/l2hub/server_modes.json").read_text(encoding="utf-8"))["validation"]
        for chronicle in CHRONICLES:
            text = patch(chronicle, "0794-autoplay-pace-settings")
            ini = re.search(r"^\+\+\+ b/dist/game/config/(?:Custom/)?(\w+\.ini)$", text, re.M)[1]
            for key, (_, _, default, low) in KEYS.items():
                with self.subTest(f"{chronicle}: {key}"):
                    self.assertIn(f'Math.clamp(config.getInt("{key}", {default}), {low}, 5000)', text)
                    self.assertIn(f"\n+# Default: {default}\n+{key} = {default}\n", text)
                    self.assertEqual((rules[ini][key]["min"], rules[ini][key]["max"]), (low, 5000))

    def queues(self, chronicle, live, pawn, settings=False):
        fields, helpers, start, pool = after(chronicle)
        constants = "\n".join(row for row in fields.split("\n") if re.search(r"int (POOL_SIZE|TASK_DELAY|LIVE_DELAY|IDLE_REPATH_TIME) =|> LIVE_POOLS =", row))
        stub = ""
        if settings:
            text = patch(chronicle, "0794-autoplay-pace-settings")
            for (name, field, default, _), value in zip(KEYS.values(), (live, pawn)):
                old, new = f"private static final int {name} = {default};", re.search(rf"^\+\t(private static final int {name} = (\w+)\.{field};)$", text, re.M)
                self.assertEqual(constants.count(old), 1)
                constants, stub = constants.replace(old, new[1]), stub + f"static final int {field}={value};"
            stub = f"static class {new[2]}{{{stub}}}\n"
        code = helpers[helpers.index("\tprivate static boolean isLive("):helpers.index("\tpublic synchronized void startAutoPlay(")].replace("org.l2jmobius.gameserver.managers.phantom.PhantomManager", "PhantomManager")
        begin = ("\tstatic void start(Player player)\n\t{\n\t\tfor (Set<Player> pool : allPools())\n\t\t{\n\t\t\tif (pool.contains(player))\n\t\t\t{\n\t\t\t\treturn;\n\t\t\t}\n\t\t}\n"
                 + start[start.index("\t\tplayer.setAutoPlaying(true);"):start.index("\t\t\tif (pool.size() < POOL_SIZE)")]
                 + "\t\t\tif (pool.size() < POOL_SIZE)\n\t\t\t{\n\t\t\t\tpool.add(player);\n\t\t\t\treturn;\n\t\t\t}\n\t\t}\n"
                 + pool[pool.index("\t\tfinal Set<Player> pool = "):pool.index("\t}\n")] + "\t}\n")
        run_java(self, """import java.util.*;import java.util.concurrent.*;
public class Check{static class Player{final boolean pawn;boolean on;Player(boolean p){pawn=p;}void setAutoPlaying(boolean b){on=b;}void onActionRequest(){}}
static class PhantomManager{static PhantomManager getInstance(){return new PhantomManager();}boolean isPhantom(Player p){return p.pawn;}}
static class AutoPlay implements Runnable{final Set<Player> pool;AutoPlay(Set<Player> p){pool=p;}public void run(){}}
static final Map<Set<Player>,Integer> PACE=new IdentityHashMap<>();static class ThreadPool{static void schedulePriorityTaskAtFixedRate(Runnable r,int first,int every){if(first!=every)throw new AssertionError();PACE.put(((AutoPlay)r).pool,every);}}
private static final Set<Set<Player>> POOLS = ConcurrentHashMap.newKeySet();
""" + stub + constants + "\n" + code + begin + """
static int pace(Player p){int found=0;for(var e:PACE.entrySet())if(e.getKey().contains(p)){if(found!=0)throw new AssertionError("в двух очередях");found=e.getValue();}return found;}
static void is(int got,int want,String what){if(got!=want)throw new AssertionError(what+": "+got+" вместо "+want);}
static final int LIVE="""+str(live)+",PAWN="+str(pawn)+""";
public static void main(String[] a){Player live=new Player(false),pawn=new Player(true);for(Player p:List.of(pawn,live,live,pawn))start(p);is(pace(live),LIVE,"живой");is(pace(pawn),PAWN,"пешка");is(PACE.size(),2,"очередей");
// Пешек много — у них свои очереди, живой остаётся со своими.
for(int i=0;i<450;i++)start(new Player(true));start(new Player(false));is((int)PACE.values().stream().filter(v->v==LIVE).count(),1,"очередь живых одна");is((int)PACE.values().stream().filter(v->v==PAWN).count(),3,"очередей пешек");
is(idleTicks(live)*LIVE,7000,"терпение живого");is(idleTicks(pawn)*PAWN,7000,"терпение пешки");is(allPools().size(),4,"все очереди");}}""")

    def test_no_place_keeps_the_old_count(self):
        for chronicle in CHRONICLES:
            text = patch(chronicle)
            removed = [row for row in text.split("\n") if row.startswith("-") and not row.startswith("---")]
            self.assertEqual(sum("POOLS)" in row for row in removed), 3, chronicle)
            self.assertEqual(sum("idleCount" in row for row in removed), 3 if chronicle == "ess_crow" else 1, chronicle)
            self.assertIn("+\t\tfor (Set<Player> pool : allPools())", text.split("public void stopAutoPlay(")[1], chronicle)


if __name__ == "__main__":
    unittest.main()
