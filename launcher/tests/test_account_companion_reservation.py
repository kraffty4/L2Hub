# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Резерв одного настоящего персонажа при входе, выходе и вызове напарника."""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "org/l2jmobius/gameserver"
RESERVATION = (ROOT / "phantoms/ess_crow/java" / PACKAGE /
               "managers/phantom/AccountCompanionReservation.java")


class AccountCompanionReservationTest(unittest.TestCase):
    def test_exclusive_character_lifecycle(self):
        homes = list((ROOT / "runtime").glob("jdk-*"))
        if os.getenv("JAVA_HOME"):
            homes.insert(0, Path(os.environ["JAVA_HOME"]))
        suffix = ".exe" if os.name == "nt" else ""
        home = next((p for p in homes if (p / "bin" / f"javac{suffix}").is_file()), None)
        if home is None:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sources = {
                "entity/World.java": WORLD,
                "entity/actor/Player.java": PLAYER,
                "managers/phantom/ReservationTest.java": TEST,
            }
            files = [RESERVATION]
            for name, text in sources.items():
                file = root / PACKAGE / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text(text, encoding="utf-8")
                files.append(file)
            java = home / "bin"
            result = subprocess.run([str(java / f"javac{suffix}"), "-encoding", "UTF-8", "-d", str(root),
                                     *map(str, files)], capture_output=True, timeout=90, text=True, encoding="utf-8")
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            result = subprocess.run([str(java / f"java{suffix}"), "-ea", "-cp", str(root),
                                     "org.l2jmobius.gameserver.managers.phantom.ReservationTest"],
                                    capture_output=True, timeout=90, text=True, encoding="utf-8")
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


WORLD = """
package org.l2jmobius.gameserver.entity;
import java.util.concurrent.ConcurrentHashMap;
import org.l2jmobius.gameserver.entity.actor.Player;
public class World {
    public static final ConcurrentHashMap<Integer, Player> PLAYERS = new ConcurrentHashMap<>();
    public static Player getPlayer(int id) { return PLAYERS.get(id); }
    public static Object findObject(int id) { return PLAYERS.get(id); }
}
"""

PLAYER = """
package org.l2jmobius.gameserver.entity.actor;
public class Player {
    private final int id;
    public boolean online = true;
    public Player(int id) { this.id = id; }
    public int getObjectId() { return id; }
    public boolean isOnline() { return online; }
}
"""

TEST = """
package org.l2jmobius.gameserver.managers.phantom;
import java.util.ArrayList;
import java.util.concurrent.*;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import static org.l2jmobius.gameserver.managers.phantom.AccountCompanionReservation.*;
public class ReservationTest {
    public static void main(String[] args) throws Exception {
        final int id = 100;
        assert tryLogin(0) == null && trySummon(-1) == null;
        var login = tryLogin(id);
        assert login != null && login.isFor(id) && login.canLoad();
        assert trySummon(id) == null && tryLogin(id) == null;
        // Вход под собственным резервом вытесняет штатного офлайн-торговца.
        var previous = new Player(id);
        World.PLAYERS.put(id, previous);
        var logout = tryLogout(previous);
        assert logout != null && !login.canLoad();
        World.PLAYERS.remove(id);
        // Игрок уже исчез из World, а старые записи и предметы ещё очищаются.
        assert trySummon(id) == null && tryLogin(id) == null;
        logout.close();
        assert login.canLoad();
        login.close();
        assert !login.isFor(id);
        var summon = trySummon(id);
        assert summon != null && tryLogin(id) == null;
        var actor = new Player(id);
        World.PLAYERS.put(id, actor);
        assert !summon.release() && tryLogout(actor) == null;
        World.PLAYERS.remove(id);
        assert summon.release();
        actor.online = false;
        assert tryLogout(actor) == null;
        // Освобождение прежнего резерва не может снять новый вход.
        var next = tryLogin(id);
        assert next != null && summon.release() && next.isFor(id);
        next.close();
        final int raceId = 200;
        try (var pool = Executors.newFixedThreadPool(8)) {
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<Object>>();
            for (int i = 0; i < 80; i++) {
                final boolean summonRequest = i % 2 == 0;
                futures.add(pool.submit(() -> {
                    start.await();
                    return summonRequest ? trySummon(raceId) : tryLogin(raceId);
                }));
            }
            start.countDown();
            Object winner = null;
            for (var future : futures) {
                var lease = future.get(5, TimeUnit.SECONDS);
                if (lease != null) {
                    assert winner == null;
                    winner = lease;
                }
            }
            assert winner != null;
            if (winner instanceof LoginLease l) { l.close(); }
            else { assert ((SummonLease) winner).release(); }
        }
        var newLogin = tryLogin(raceId);
        assert newLogin != null;
        newLogin.close();
    }
}
"""


if __name__ == "__main__":
    unittest.main()
