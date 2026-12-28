# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Настоящий High Five одним процессом: классы и данные готовой сборки, модуль из дерева, база — пустышка, время виртуальное.

Мира, портов и клиента нет. Десять минут охоты проходят за секунды: ход времени задаёт сама проверка через ThreadPool.live().
"""
import os
from pathlib import Path
import re
import shutil
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]
TREE = Path(os.environ.get("L2HUB_STAND_ROOT", ROOT))
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS", ROOT / "servers"))
HOME = SERVERS / "ct26_highfive"
SERVER = HOME / "server"
SOURCES = next(HOME.glob("L2J_Mobius*"), None) if HOME.is_dir() else None
CLOCK = "org.l2jmobius.commons.Clock"

SHADOW = {
    "org/l2jmobius/commons/Clock.java": """package org.l2jmobius.commons;
public final class Clock
{
	public static volatile long now = 1_800_000_000_000L;
	/** Случайность одна на всех и с зерном: два запуска подряд играют одно и то же. */
	public static final java.util.Random LUCK = new java.util.Random(Long.getLong("seed", 7L));

	public static long nano()
	{
		return now * 1_000_000L;
	}
}
""",
    "org/l2jmobius/commons/threads/ThreadPool.java": """package org.l2jmobius.commons.threads;
import java.util.*;
import java.util.concurrent.*;
import org.l2jmobius.commons.Clock;
/** Один поток и виртуальное время: задача идёт, когда до неё дошли часы. */
public class ThreadPool
{
	private static final class Task implements ScheduledFuture<Object>
	{
		final Runnable run;
		final long period;
		final long order = ++count;
		long at;
		boolean done;
		boolean cancelled;

		Task(Runnable run, long at, long period)
		{
			this.run = run;
			this.at = at;
			this.period = period;
		}

		public long getDelay(TimeUnit unit) { return unit.convert(at - Clock.now, TimeUnit.MILLISECONDS); }
		public int compareTo(Delayed other) { final Task task = (Task) other; return at != task.at ? Long.compare(at, task.at) : Long.compare(order, task.order); }
		public boolean cancel(boolean now) { if (done || cancelled) return false; cancelled = true; TASKS.remove(this); return true; }
		public boolean isCancelled() { return cancelled; }
		public boolean isDone() { return done || cancelled; }
		public Object get() { return null; }
		public Object get(long time, TimeUnit unit) { return null; }
	}

	private static long count;
	private static final PriorityQueue<Task> TASKS = new PriorityQueue<>();
	public static final List<Throwable> ERRORS = new ArrayList<>();

	private static synchronized ScheduledFuture<?> add(Runnable run, long delay, long period) { final Task task = new Task(run, Clock.now + Math.max(0, delay), period); TASKS.add(task); return task; }
	public static void init() {}
	public static void purge() {}
	public static void shutdown() {}
	public static ScheduledFuture<?> schedule(Runnable run, long delay) { return add(run, delay, 0); }
	public static ScheduledFuture<?> scheduleAtFixedRate(Runnable run, long first, long period) { return add(run, first, Math.max(1, period)); }
	public static ScheduledFuture<?> schedulePriorityTaskAtFixedRate(Runnable run, long first, long period) { return add(run, first, Math.max(1, period)); }
	public static void execute(Runnable run) { add(run, 0, 0); }

	/** Прожить столько миллисекунд. */
	public static void live(long time)
	{
		final long end = Clock.now + time;
		while (!TASKS.isEmpty() && (TASKS.peek().at <= end))
		{
			final Task task = TASKS.poll();
			Clock.now = Math.max(Clock.now, task.at);
			try
			{
				task.run.run();
			}
			catch (Throwable e)
			{
				ERRORS.add(e);
			}
			task.done = task.period == 0;
			if (!task.done && !task.cancelled)
			{
				task.at += task.period;
				TASKS.add(task);
			}
		}
		Clock.now = end;
	}
}
""",
    "org/l2jmobius/commons/database/DatabaseFactory.java": """package org.l2jmobius.commons.database;
import java.lang.reflect.Proxy;
import java.sql.Connection;
/** База, в которой ничего нет и которая со всем согласна. */
public class DatabaseFactory
{
	public static void init() {}
	public static void close() {}
	public static Connection getConnection() { return fake(Connection.class); }

	@SuppressWarnings("unchecked")
	private static <T> T fake(Class<T> type)
	{
		return (T) Proxy.newProxyInstance(DatabaseFactory.class.getClassLoader(), new Class<?>[] {type}, (self, method, args) ->
		{
			final Class<?> result = method.getReturnType();
			if (method.getName().equals("executeUpdate")) return 1;
			if (method.getName().equals("executeBatch")) return new int[0];
			if (result == boolean.class) return false;
			if (result == int.class) return 0;
			if (result == long.class) return 0L;
			if (result == double.class) return 0d;
			if (result == float.class) return 0f;
			if (result == byte.class) return (byte) 0;
			if (result == short.class) return (short) 0;
			return result.isInterface() && result.getName().startsWith("java.sql") ? fake(result) : null;
		});
	}
}
""",
}


# Порядок в HashMap по объектам без своего hashCode тоже должен повторяться.
SAME = ("-XX:+UnlockExperimentalVMOptions", "-XX:hashCode=3")


def ready():
    """Есть ли на этой машине готовая сборка High Five вместе с исходниками."""
    return SOURCES is not None and (SERVER / "libs" / "GameServer.jar").is_file() and (SERVER / "game" / "data" / "stats").is_dir()


def _starter_shots(java):
    """Пока установленная сборка старая, взять врезки парных зарядов только в копию стенда."""
    player = java / "org/l2jmobius/gameserver/entity/actor/Player.java"
    patch = TREE / "patches/ct26_highfive/0804-starter-displays.patch"
    if not patch.is_file() or b"StarterKitItems.shot(this, itemId)" not in player.read_bytes():
        return {}
    from l2hub.patching import apply_file, parse_patch

    result = {}
    for part in parse_patch(patch.read_bytes()):
        path = SOURCES / part.path
        result[path] = apply_file(path.read_bytes(), part).decode("utf-8").replace("\r\n", "\n")
    return result


def _sources(src):
    files = {}
    java = SOURCES / "java"
    for path in java.rglob("*.java"):
        files[path.relative_to(java).as_posix()] = path
    phantom = "org/l2jmobius/gameserver/managers/phantom/"
    files = {rel: path for rel, path in files.items() if not rel.startswith(phantom)}
    module = {}
    for root in (TREE / "phantoms/core/java", TREE / "phantoms/ct26_highfive/java"):
        for path in root.rglob("*.java"):
            module[path.relative_to(root).as_posix()] = path
    files.update(module)
    scripts = SOURCES / "dist/game/data/scripts"
    handlers = {"handlers/EffectMasterHandler.java": scripts / "handlers/EffectMasterHandler.java"}
    for part in ("skill", "items"):
        for path in (scripts / "handlers" / part).rglob("*.java"):
            if path.name != "L2HubKitBox.java":
                handlers[path.relative_to(scripts).as_posix()] = path
    files.update(handlers)
    overlays = _starter_shots(java)
    for rel, path in files.items():
        if rel in SHADOW or "/loginserver/" in rel or rel.startswith("org/l2jmobius/tools/"):
            continue
        old = path.read_text(encoding="utf-8", errors="replace")
        new = overlays.get(path, old).replace("System.currentTimeMillis()", CLOCK + ".now").replace("System.nanoTime()", CLOCK + ".nano()").replace("ThreadLocalRandom.current()", CLOCK + ".LUCK")
        new = re.sub(r"\bThreadLocalRandom (?=\w+\s*[=,)])", "java.util.Random ", new)
        if rel.endswith("/GameTimeTaskManager.java"):
            new = new.replace("super.start();", "").replace("return _gameTicks;", f"return (int) (({CLOCK}.now - _referenceTime) / 100);")
        # Нетронутое берётся из GameServer.jar: собирать весь сервер незачем.
        if new == old and rel not in module and rel not in handlers:
            continue
        target = src / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(new, encoding="utf-8")
    for rel, text in SHADOW.items():
        target = src / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")


def _home(run):
    """Папка сервера: настройки сборки и модуля дерева, без паролей и геодаты. Стенд пишет только сюда."""
    game = SERVER / "game"
    shutil.copytree(game / "config", run / "config", ignore=shutil.ignore_patterns("Database.ini", "hexid.txt", "ipconfig.xml", "*.bak*"))
    skip = {"geodata", "html", "scripts", "lang", "multisell", "buylists", "L2HubBoardArt", "ClanCrests"}
    (run / "data").mkdir()
    for path in (game / "data").iterdir():
        if path.is_dir() and path.name not in skip:
            shutil.copytree(path, run / "data" / path.name)
        elif path.is_file():
            shutil.copy2(path, run / "data" / path.name)
    for name in ("geodata", "scripts", "html"):
        (run / "data" / name).mkdir(exist_ok=True)
    for root in (TREE / "phantoms/core/dist/game", TREE / "phantoms/ct26_highfive/dist/game"):
        for path in root.rglob("*"):
            if path.is_file() and path.suffix in (".xml", ".ini"):
                target = run / path.relative_to(root)
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, target)


def build(out, mains, jdk):
    """Собрать стенд с проверками mains (пути к .java в пакете phantom). Возвращает (код, ошибки)."""
    src, cls, run = out / "src", out / "cls", out / "run"
    # Своя копия: сборку сервера могут обновить, пока стенд идёт.
    (out / "libs").mkdir()
    for path in (SERVER / "libs").glob("*.jar"):
        if path.name != "LoginServer.jar":
            shutil.copy2(path, out / "libs" / path.name)
    _sources(src)
    for main in mains:
        shutil.copy2(main, src / "org/l2jmobius/gameserver/managers/phantom" / Path(main).name)
    cls.mkdir()
    listing = out / "files.txt"
    listing.write_text("\n".join(f'"{path.as_posix()}"' for path in src.rglob("*.java")), encoding="utf-8")
    done = subprocess.run([str(jdk / "javac"), "-J-Xmx1200m", "-J-XX:+UseSerialGC", "-proc:none", "-nowarn", "-Xmaxerrs", "20", "-encoding", "UTF-8", "-cp", str(out / "libs" / "*"), "-d", str(cls), "@" + str(listing)],
                          capture_output=True, encoding="utf-8", errors="replace")
    if done.returncode == 0:
        run.mkdir()
        _home(run)
    return done.returncode, done.stderr


def play(out, name, args, jdk, keys=(), timeout=300):
    return subprocess.run([str(jdk / "java"), "-Xmx2g", "-XX:+UseSerialGC", *SAME, *keys, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Djava.awt.headless=true",
                           "-cp", str(out / "cls") + os.pathsep + str(out / "libs" / "*"), "org.l2jmobius.gameserver.managers.phantom." + name, *args],
                          cwd=out / "run", capture_output=True, encoding="utf-8", errors="replace", timeout=timeout)


if __name__ == "__main__":
    # Разведка руками: python live_stand.py <папка> <Main.java> [аргументы]; BUILD=0 — без сборки, KEYS — ключи java
    import sys
    where, source, *rest = sys.argv[1:]
    where = Path(where)
    java = Path(os.environ.get("JAVA_HOME", ROOT / "runtime/jdk-27")) / "bin"
    began = time.time()
    if os.environ.get("BUILD", "1") == "1":
        shutil.rmtree(where, ignore_errors=True)
        where.mkdir(parents=True)
        code, errors = build(where, sorted(Path(source).parent.glob("*.java")), java)
        print("сборка", code, f"{time.time() - began:.0f} с", errors[-3000:] if code else "")
        if code:
            sys.exit(1)
    began = time.time()
    result = play(where, Path(source).stem, rest, java, os.environ.get("KEYS", "").split())
    print(result.stdout[-14000:])
    print(result.stderr[-6000:])
    print("код", result.returncode, f"{time.time() - began:.0f} с")
