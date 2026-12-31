# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Запас ограничен для всей JVM. Карта принадлежит одному поиску до конца очистки."""
import unittest

from l2hub.patching import apply_file, parse_patch

if __package__:
    from .test_hunter_market_chat import ROOT, run_java
else:
    from test_hunter_market_chat import ROOT, run_java

CHRONICLES = ("ct26_highfive", "interlude", "epilogue", "classic_tales")


def parts(cid):
    files = parse_patch((ROOT / "patches" / cid / "0826-path-buffer-pool.patch").read_bytes())
    return {f.path.split("/")[-1]: f for f in files}


def pool(cid):
    return apply_file(None, parts(cid)["PathBufferPool.java"]).decode("utf-8")


class PathBufferTest(unittest.TestCase):
    def test_chronicles_use_one_bounded_pool_per_size(self):
        for cid in CHRONICLES:
            with self.subTest(cid=cid):
                self.assertEqual(pool(cid), pool(CHRONICLES[0]))
                path = parts(cid)["PathFinding.java"]
                added = b"".join(line for _, _, _, new in path.hunks for line in new)
                old = b"".join(line for _, _, before, _ in path.hunks for line in before)
                self.assertIn(b"ThreadLocal<NodeBuffer[]>", old)
                self.assertNotIn(b"ThreadLocal", added)
                self.assertIn(b"PathBufferPool.parse(GeoEngineConfig.PATHFIND_BUFFERS)", added)
                self.assertIn(b"PathBufferPool.select(_bufferPools, 64 +", added)
                self.assertIn(b"path = pool.findPath(gx, gy, gz, gtx, gty, gtz)", added)
                self.assertEqual(added.count(b"\r\n"), 0 if cid == "classic_tales" else added.count(b"\n"))

    def test_exclusive_use_no_wait_and_return_on_failure(self):
        src = pool(CHRONICLES[0])
        run_java(self, STAND + src[src.index("final class PathBufferPool"):])

    def test_essence_already_has_a_bounded_pool(self):
        data = (ROOT / "patches/ess_crow/0243-path-buffer-pool.patch").read_bytes()
        self.assertIn(b"pool.release(buffer)", data)
        self.assertIn(b"_idle.size() < _capacity", data)


STAND = r"""
import java.util.concurrent.*;

class Check {
    static int one(PathBufferPool pool, int task) {
        return pool.findPath(task, 0, 0, 0, 0, 0).get(0).id();
    }
    public static void main(String[] args) throws Exception {
        var sets = PathBufferPool.parse("500x2; 100x1 ;128x0;256");
        assert PathBufferPool.select(sets, 501) == null;
        assert PathBufferPool.select(sets, 100) == PathBufferPool.select(sets, 89);
        var large = PathBufferPool.select(sets, 499);
        var small = PathBufferPool.select(sets, 100);
        var noCache = PathBufferPool.select(sets, 101);
        assert NodeBuffer.made.get() == 0;
        int first = one(small, 0);
        assert one(small, 0) == first && NodeBuffer.lastSize == 100;
        assert one(noCache, 0) != one(noCache, 0) && NodeBuffer.lastSize == 128;
        assert one(sets[2], 0) == one(sets[2], 0) && NodeBuffer.lastSize == 256;
        assert small.findPath(-1, 0, 0, 0, 0, 0) == null;
        assert one(small, 0) == first;
        for (int task : new int[]{-2, -3}) {
            int frees = NodeBuffer.freed.get();
            try { one(small, task); throw new AssertionError("exception swallowed"); }
            catch (IllegalStateException expected) { assert expected.getMessage().equals(task == -2 ? "find" : "free"); }
            assert NodeBuffer.freed.get() == frees + 1;
            int after = one(small, 0);
            assert after != first && one(small, 0) == after;
            first = after;
        }
        for (String bad : new String[]{"0x1", "30x-1", "31x", "30x2x3"}) {
            try { PathBufferPool.parse(bad); throw new AssertionError(bad); }
            catch (IllegalArgumentException expected) {}
        }
        // Первые две карты заняты до самого конца. Остальные 198 обязаны закончить без их помощи.
        int n = 200;
        var gate = new CountDownLatch(1);
        NodeBuffer.start = new CountDownLatch(2);
        NodeBuffer.allIn = new CountDownLatch(n);
        NodeBuffer.gate = gate;
        int before = NodeBuffer.made.get();
        List<FutureTask<Integer>> all = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                final int task = i < 2 ? 1 : 2;
                var result = new FutureTask<Integer>(() -> one(large, task));
                all.add(result);
                Thread.ofPlatform().daemon().start(result);
                if (i == 1) assert NodeBuffer.start.await(10, TimeUnit.SECONDS);
            }
            for (int i = 2; i < n; i++) all.get(i).get(10, TimeUnit.SECONDS);
            assert NodeBuffer.made.get() == before + n;
        } finally { gate.countDown(); }
        Set<Integer> ids = new HashSet<>();
        for (var f : all) assert ids.add(f.get(10, TimeUnit.SECONDS));
        assert ids.size() == n && NodeBuffer.lastSize == 500;
        // Вернулась одна из первых двух. Временные экземпляры никто удерживать не должен.
        int cached = one(large, 0);
        assert cached == all.get(0).get() || cached == all.get(1).get();
        for (int i = 0; i < 1000; i++) assert one(large, 0) == cached;
        assert NodeBuffer.made.get() == before + n;
        assert NodeBuffer.calls.get() == NodeBuffer.freed.get();
    }
}

record GeoLocation(int id) {}
class NodeBuffer {
    static final AtomicInteger made = new AtomicInteger(), calls = new AtomicInteger(), freed = new AtomicInteger();
    static CountDownLatch start, gate, allIn;
    static volatile int lastSize;
    private final int id = made.incrementAndGet();
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile Thread owner;
    private boolean fail, spoiled;
    NodeBuffer(int size) { lastSize = size; }
    List<GeoLocation> findPath(int x, int y, int z, int tx, int ty, int tz) {
        assert !spoiled && busy.compareAndSet(false, true);
        owner = Thread.currentThread();
        calls.incrementAndGet();
        if (x > 0) {
            if (x == 1) start.countDown();
            allIn.countDown();
            try { if (!allIn.await(12, TimeUnit.SECONDS)) throw new AssertionError("slots blocked"); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        }
        if (x == 1) {
            try { if (!gate.await(15, TimeUnit.SECONDS)) throw new AssertionError("waited for a slot"); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        }
        if (x == -2) { spoiled = true; throw new IllegalStateException("find"); }
        fail = x == -3;
        return x == -1 ? null : List.of(new GeoLocation(id));
    }
    void free() {
        assert owner == Thread.currentThread() && busy.compareAndSet(true, false);
        freed.incrementAndGet();
        if (fail) { spoiled = true; throw new IllegalStateException("free"); }
    }
}
"""
