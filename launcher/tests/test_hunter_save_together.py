# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Сохранение пешки одной фиксацией (HunterSaveTogether), продажа хлама одной сделкой (HunterSellTogether), выбор бижи без лишних регулярок.

Настоящие классы модуля на модели базы: транзакции, взаимная блокировка, отказ и потерянный ответ COMMIT."""
import re
import unittest

try:
    from .test_hunter_market_chat import ROOT, method, run_java, source
except ImportError:
    from test_hunter_market_chat import ROOT, method, run_java, source

SHARE = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/commons/database/DatabaseFactoryShare.java"
WAIT = SHARE.with_name("DatabaseFactoryWait.java")


def body(text):
    """Без package и импортов проекта; импорты JDK — отдельным набором."""
    imports = {line for line in text.splitlines() if line.startswith("import java")}
    code = "\n".join(line for line in text.splitlines() if not line.startswith(("package ", "import ")))
    return imports, code.replace("public final class", "final class")


class SaveTogetherTest(unittest.TestCase):
    def test_wiring(self):
        ini = (ROOT / "phantoms/core/dist/game/config/Custom/PhantomHunters.ini").read_text(encoding="utf8")
        config = (ROOT / "phantoms/core/java/org/l2jmobius/gameserver/config/custom/PhantomHuntersConfig.java").read_text(encoding="utf8")
        for key in ("HunterSaveTogether", "HunterSellTogether", "HunterSaveCommitLater"):
            self.assertEqual(re.findall(rf"^{key} = (.+)$", ini, re.M), ["False"])
            self.assertIn(f'config.getBoolean("{key}", false)', config)
        # На High Five — общая транзакция, на остальных хрониках — прежнее сохранение.
        for cid in ("ct26_highfive", "interlude", "epilogue", "classic_tales", "ess_crow"):
            call = "PhantomSaveTogether.store(player)" if cid == "ct26_highfive" else "player.storeMe()"
            self.assertIn(call, method("Compat", "static void store(Player player)", cid))
            planned = "PhantomSaveTogether.storePlanned(player)" if cid == "ct26_highfive" else "store(player)"
            self.assertIn(planned, method("Compat", "static void storePlanned(Player player)", cid))
        queue = source("SaveQueue")
        self.assertNotIn(".storeMe()", queue)
        # Отложить можно только плановое сохранение: после города и сделок строки в базе нужны сразу.
        self.assertIn("PhantomCompat.store(player)", method("SaveQueue", "void saveNow(Player player)"))
        self.assertIn("PhantomCompat.storePlanned(player)", method("SaveQueue", "private boolean savePending(Player player)"))
        # Общее соединение отдаётся раньше обычного.
        wait = WAIT.read_text(encoding="utf8")
        self.assertLess(wait.index("DatabaseFactoryShare.current()"), wait.index("source.getConnection()"))

    def test_one_commit_and_recovery(self):
        imports, code = set(), ""
        for text in (SHARE.read_text(encoding="utf8"), source("SaveTogether", "ct26_highfive")):
            more, part = body(text)
            imports |= more
            code += part
        run_java(self, "\n".join(sorted(imports)) + "\nimport java.util.concurrent.*;\nimport java.util.concurrent.locks.*;\nimport java.sql.*;\n" + MODEL
                 # Повтор идёт в потоке фиксации: отмечаем его, чтобы сцена дождалась конца.
                 + code.replace("private static final", "static final").replace("SLOTS.release();\n\t\t\t\tif (failure != null)\n\t\t\t\t{\n\t\t\t\t\trepeat(player, save, marks, removed, failure, bags);",
                                "Db.busy.incrementAndGet(); SLOTS.release();\n\t\t\t\ttry {if (failure != null)\n\t\t\t\t{\n\t\t\t\t\trepeat(player, save, marks, removed, failure, bags);}} finally {Db.busy.decrementAndGet();} if (false) {"))

    def test_sell_batch(self):
        code = "".join(method("HunterOutfit", signature) + "\n" for signature in (
            "static long sellJunk(Player player, Map<Integer, Integer> unsold, Set<Integer> reserved)",
            "private static long sellBatch("))
        run_java(self, SELL.replace("//CODE", code))

    def test_jewels_same_choice(self):
        code = "".join(method("HunterOutfit", signature) + "\n" for signature in (
            "private static int jewelKind(", "private static ItemTemplate[] soldJewels("))
        skip = re.search(r"private static final Pattern JEWEL_SKIP = .+;", source("HunterOutfit")).group()
        run_java(self, JEWELS.replace("//CODE", skip + "\n" + code))


MODEL = r"""
class Check {
    static Player player(int items) {
        var p = new Player();
        for (int i = 0; i < items; i++) {
            var item = new Item(100 + i, 10 + i);
            if (i % 2 == 0) item.old();   // половина уже лежит в базе
            p.bag.items.add(item);
        }
        for (Item item : p.bag.items) if (item.exists()) item._count += 5;
        p.vars.put("a", "1"); p.vars.remove("gone");
        return p;
    }
    static void same(Player p, String why) {
        for (Item item : p.bag.items) assert Objects.equals(Db.items.get(item.id), item._count) && item.exists() && item.stored() : why + " " + item.id;
        assert Db.vars.equals(Map.of("a", "1")) && !p.vars.hasChanges() : why + Db.vars;
        assert Db.level == p.level : why;
        assert !p.vars.locked();
    }
    public static void main(String[] args) throws Exception {
        Logger.getLogger("PhantomSaveTogether").setUseParentHandlers(false);
        Db.reset("ok");
        var p = player(8);
        PhantomSaveTogether.store(p);
        same(p, "off"); assert Db.commits == 11 : Db.commits;
        PhantomHuntersConfig.HUNTER_SAVE_TOGETHER = true;
        for (String fault : List.of("ok", "statement", "deadlock", "reject", "noAck", "close")) {
            Db.reset(fault);
            p = player(8);
            PhantomSaveTogether.store(p);
            same(p, fault);
            if (fault.equals("ok")) assert Db.commits == 1 && p.stores == 1 : Db.commits;
            else assert p.stores == (fault.equals("close") ? 1 : 2) : fault + p.stores;
            assert Db.open == 0 && DatabaseFactoryShare.current() == null && !PhantomStoreSafety.frozen : fault;
        }
        // Соединения не дали: ни одной строки, пешка ждёт и дописывается целиком.
        for (boolean planned : new boolean[]{false, true}) {
            Db.reset("connect"); p = player(8);
            if (planned) PhantomSaveTogether.storePlanned(p); else PhantomSaveTogether.store(p);
            assert p.stores == 0 && Db.commits == 0 && Db.level == 0 && PhantomStoreSafety.frozen && PhantomTownStop.recoverable(p) : "half without a connection " + p.stores;
            assert PhantomTownStop.recover(p) && !PhantomStoreSafety.frozen && p.stores == 1 && Db.commits == 1; same(p, "connection is back");
        }
        // Живой игрок — как раньше.
        Db.reset("ok"); p = player(8); p.bot = false;
        PhantomSaveTogether.store(p);
        same(p, "live"); assert Db.commits == 11;
        // Базы больше нет, исход COMMIT неизвестен: «dead» — лёг, «lost» — откатился. Пешка ждёт базу, половины не пишем.
        for (String fault : List.of("dead", "lost")) for (boolean planned : new boolean[]{false, true}) {
            Db.reset(fault); p = player(8);
            PhantomSaveTogether.store(p);
            assert PhantomStoreSafety.frozen && p.stores == 1 && PhantomTownStop.recoverable(p) : fault;
            assert !PhantomTownStop.recover(p) && PhantomTownStop.recoverable(p); // база ещё лежит
            Db.fault = "ok"; int level = Db.level; p.level = 41;
            if (planned) PhantomSaveTogether.storePlanned(p); else PhantomSaveTogether.store(p);
            assert p.stores == 1 && Db.level == level : "half " + Db.level;
            assert PhantomTownStop.recover(p) && !PhantomStoreSafety.frozen && p.stores == 2;
            same(p, "back " + fault); assert Db.level == 41;
        }
        // Дописывали, а база упала снова: ждём ещё раз и дописываем.
        Db.reset("lost"); p = player(8); PhantomSaveTogether.store(p);
        Db.fault = "lost"; assert PhantomTownStop.recover(p) && PhantomTownStop.recoverable(p) && p.stores == 2;
        Db.fault = "ok"; assert PhantomTownStop.recover(p); same(p, "twice");
        // База отвечает, а сверить не даёт: после пяти попыток — обычная перезагрузка.
        Db.reset("lost"); p = player(8); PhantomSaveTogether.store(p);
        for (int i = 0; i < 5; i++) {assert PhantomTownStop.recoverable(p) : i; assert !PhantomTownStop.recover(p);}
        assert PhantomStoreSafety.frozen && !PhantomTownStop.recoverable(p) && p.stores == 1;
        // Сумка уже заморожена сделкой: её исход важнее, дописывать нельзя.
        PhantomStoreSafety.freeze(p); Db.reset("lost"); PhantomSaveTogether.store(p);
        assert PhantomStoreSafety.frozen && !PhantomTownStop.recoverable(p);
        PhantomStoreSafety.release(p);
        // Добыча пришла между чтением количества и пометкой «сохранено».
        Db.reset("ok"); p = player(4);
        var hit = p.bag.items.get(1); var bag = p;
        Db.during = id -> {if (id == hit.id) {hit._count += 7; hit.dirty();}};
        PhantomSaveTogether.store(p);
        assert !hit.stored() && Db.items.get(hit.id) == hit._count - 7;
        Db.during = id -> {};
        PhantomSaveTogether.store(p);
        same(p, "race");
        // Сумка: одну вещь пишем без транзакции, несколько — одной фиксацией.
        Db.reset("ok"); p = player(6);
        PhantomSaveTogether.items(p); assert Db.commits == 1 && Db.items.size() == 7 : Db.items;
        p.bag.items.get(0)._count++; p.bag.items.get(0).dirty();
        PhantomSaveTogether.items(p); assert Db.commits == 2 && Db.shares == 1;
        PhantomSaveTogether.items(p); assert Db.commits == 2;
        for (String fault : List.of("deadlock", "reject", "noAck")) {
            Db.reset(fault); p = player(6);
            PhantomSaveTogether.items(p);
            for (Item item : p.bag.items) assert Db.items.get(item.id) == item._count && item.stored();
        }
        later();
    }
    static void quiet() throws Exception {
        long limit = System.nanoTime() + 10_000_000_000L;
        while (Db.open > 0 || PhantomSaveTogether.SLOTS.availablePermits() < PhantomSaveTogether.LATER || Db.busy.get() > 0) {assert System.nanoTime() < limit; Thread.sleep(1);}
    }
    /** Фиксация вне тика. */
    static void later() throws Exception {
        PhantomHuntersConfig.HUNTER_SAVE_COMMIT_LATER = true;
        // Диск стоит: сохранение вернулось, а фиксации ещё нет. Немедленное сохранение ждёт её, как раньше.
        Db.reset("ok"); var p = player(8);
        var hold = Db.hold = new CountDownLatch(1);
        PhantomSaveTogether.storePlanned(p);
        assert Db.commits == 0 && Db.open == 1 && DatabaseFactoryShare.current() == null && p.stores == 1;
        // Добыча во время фиксации остаётся помеченной и уходит следующим сохранением.
        var hit = p.bag.items.get(1); hit._count += 7; hit.dirty();
        while (Db.waiting.get() < 1) Thread.sleep(1);
        hold.countDown(); Db.hold = null; quiet();
        assert Db.commits == 1 && !hit.stored() && Db.items.get(hit.id) == hit._count - 7;
        PhantomSaveTogether.storePlanned(p); quiet();
        same(p, "later");
        // Отказ запроса виден ещё в тике и чинится там же. Отказ и потерянный ответ COMMIT — в потоке фиксации.
        for (String fault : List.of("statement", "deadlock", "reject", "noAck", "close")) {
            Db.reset(fault); p = player(8);
            PhantomSaveTogether.storePlanned(p); quiet();
            same(p, "later " + fault);
            assert p.stores == (fault.equals("close") ? 1 : 2) && !PhantomStoreSafety.frozen : fault + p.stores;
        }
        // Сорвалась, а пешку уже выгрузили: прежний экземпляр поверх нового не пишем.
        Db.reset("reject"); p = player(8); World.gone = p;
        PhantomSaveTogether.storePlanned(p); quiet();
        assert p.stores == 1 && Db.level == 0 && !PhantomStoreSafety.frozen; World.gone = null;
        // База пропала после фиксации: пешка перезагрузится, переменные остаются к записи.
        Db.reset("dead"); p = player(8);
        PhantomSaveTogether.storePlanned(p); quiet();
        assert PhantomStoreSafety.frozen && p.stores == 1 && p.vars.hasChanges();
        Db.fault = "ok"; assert PhantomTownStop.recover(p); same(p, "later back");
        // Все места заняты — фиксируем сами, без очереди и без потери.
        Db.reset("ok"); hold = Db.hold = new CountDownLatch(1);
        for (int i = 0; i < PhantomSaveTogether.LATER; i++) PhantomSaveTogether.storePlanned(player(1));
        assert PhantomSaveTogether.SLOTS.availablePermits() == 0 && Db.commits == 0;
        while (Db.waiting.get() < PhantomSaveTogether.LATER) Thread.sleep(1); // все дошли до заслонки
        Db.hold = null; p = player(1);
        PhantomSaveTogether.storePlanned(p);
        assert Db.commits == 1; hold.countDown(); quiet();
        assert Db.commits == PhantomSaveTogether.LATER + 1;
        // Немедленное сохранение и живой игрок отсрочки не получают.
        for (boolean bot : new boolean[]{true, false}) {
            Db.reset("ok"); p = player(8); p.bot = bot;
            if (bot) PhantomSaveTogether.store(p); else PhantomSaveTogether.storePlanned(p);
            assert Db.commits == (bot ? 1 : 11) : Db.commits; same(p, "now");
        }
        PhantomHuntersConfig.HUNTER_SAVE_COMMIT_LATER = false;
        Db.reset("ok"); p = player(8);
        PhantomSaveTogether.storePlanned(p); assert Db.commits == 1; same(p, "key off");
    }
}
class World {static volatile Player gone; static Player getPlayer(int id) {return gone == null || gone.id != id ? Player.all.get(id) : null;}}
class Db {
    static Map<Integer, Long> items = new HashMap<>(), wasItems;
    static Map<String, String> vars = new HashMap<>(), wasVars;
    static volatile int level, wasLevel, commits, open, shares, writes;
    /** Пока не отпустят, COMMIT стоит, как на занятом диске. */
    static volatile CountDownLatch hold;
    static final java.util.concurrent.atomic.AtomicInteger waiting = new java.util.concurrent.atomic.AtomicInteger();
    static final java.util.concurrent.atomic.AtomicInteger busy = new java.util.concurrent.atomic.AtomicInteger();
    static String fault;
    static java.util.function.IntConsumer during = id -> {};
    static void reset(String f) {
        items.clear(); vars.clear(); vars.put("gone", "x"); level = 0; commits = open = shares = writes = 0; fault = f;
        for (int i = 0; i < 8; i += 2) items.put(100 + i, 10L + i);
    }
    static boolean once(String f) {if (fault.equals(f)) {fault = "ok"; return true;} return false;}
}
class DatabaseFactory {
    static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler h) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, h));
    }
    static Connection getConnection() {
        Connection shared = DatabaseFactoryShare.current();
        if (shared != null) return shared;
        if (Db.fault.equals("gone")) throw new RuntimeException("no database");
        synchronized (Db.class) {Db.open++;}
        var auto = new boolean[]{true}; var dirty = new boolean[1];
        return proxy(Connection.class, (c, m, a) -> {
            switch (m.getName()) {
                case "setAutoCommit" -> {
                    if (Db.once("connect")) {throw new SQLException("connect");}
                    auto[0] = false; save();
                }
                case "commit" -> {
                    var hold = Db.hold;
                    if (hold != null) {Db.waiting.incrementAndGet(); hold.await(); Db.waiting.decrementAndGet();}
                    synchronized (Db.class) {
                        if (Db.once("reject")) {throw new SQLException("reject");}
                        if (Db.fault.equals("lost")) {load(); Db.fault = "gone"; throw new SQLException("lost");}
                        if (dirty[0]) Db.commits++;
                        dirty[0] = false; save(); Db.shares++;
                        if (Db.once("noAck")) throw new SQLException("noAck");
                        if (Db.fault.equals("dead")) {Db.fault = "gone"; throw new SQLException("dead");}
                    }
                }
                case "rollback" -> {if (!auto[0]) load();}
                case "close" -> {synchronized (Db.class) {Db.open--;} if (Db.once("close")) throw new SQLException("close");}
                case "createStatement" -> {return proxy(Statement.class, (s, n, b) -> n.getName().equals("execute") ? false : null);}
                case "prepareStatement" -> {
                    final String sql = (String) a[0];
                    final var args = new ArrayList<Object>();
                    return proxy(PreparedStatement.class, (s, n, b) -> {
                        if (n.getName().startsWith("set") && b.length == 2) {args.add(b[1]);}
                        if (n.getName().equals("executeQuery")) {
                            var found = new ArrayList<Integer>();
                            for (Object id : args) if (Db.items.containsKey(id)) found.add((Integer) id);
                            var it = found.iterator();
                            return proxy(ResultSet.class, (r, k, d) -> switch (k.getName()) {case "next" -> it.hasNext(); case "getInt" -> it.next(); default -> null;});
                        }
                        if (n.getName().equals("executeUpdate")) {
                            Db.writes++;
                            if ((Db.writes == 5) && Db.once("statement")) throw new SQLException("statement");
                            if ((Db.writes == 5) && Db.once("deadlock")) {load(); throw new SQLException("deadlock");}
                            if (sql.equals("var")) Db.vars.put((String) args.get(0), (String) args.get(1));
                            else if (sql.equals("unvar")) Db.vars.remove(args.get(0));
                            else if (sql.equals("level")) Db.level = (Integer) args.get(0);
                            else {
                                int id = (Integer) args.get(0);
                                if (sql.equals("insert") && Db.items.containsKey(id)) throw new SQLException("duplicate " + id);
                                if (sql.equals("insert") || Db.items.containsKey(id)) Db.items.put(id, (Long) args.get(1));
                                Db.during.accept(id);
                            }
                            if (auto[0]) Db.commits++; else dirty[0] = true;
                            args.clear();
                            return 1;
                        }
                        return null;
                    });
                }
            }
            return null;
        });
    }
    static void save() {Db.wasItems = new HashMap<>(Db.items); Db.wasVars = new HashMap<>(Db.vars); Db.wasLevel = Db.level;}
    static void load() {Db.items = new HashMap<>(Db.wasItems); Db.vars = new HashMap<>(Db.wasVars); Db.level = Db.wasLevel;}
    static void write(String sql, Object... args) throws SQLException {
        try (Connection con = getConnection(); PreparedStatement ps = con.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }
}
enum ItemLocation {INVENTORY}
class Item {
    final int id; long _count;
    private boolean _existsInDb, _storedInDb;
    private final ReentrantLock _dbLock = new ReentrantLock();
    Item(int id, long count) {this.id = id; _count = count;}
    void old() {_existsInDb = true;}
    void dirty() {_storedInDb = false;}
    boolean exists() {return _existsInDb;} boolean stored() {return _storedInDb;}
    int getObjectId() {return id;} int getOwnerId() {return 1;} long getCount() {return _count;}
    ItemLocation getItemLocation() {return ItemLocation.INVENTORY;}
    int getLocationSlot() {return 0;} int getEnchantLevel() {return 0;} int getMana() {return -1;}
    void updateDatabase() {
        _dbLock.lock();
        try {
            if (_storedInDb || PhantomStoreSafety.frozen) return;
            DatabaseFactory.write(_existsInDb ? "update" : "insert", id, _count);
            _existsInDb = _storedInDb = true;
        } catch (SQLException e) {/* Mobius только пишет в лог */} finally {_dbLock.unlock();}
    }
}
class ItemContainer {
    List<Item> items = new ArrayList<>();
    Collection<Item> getItems() {return items;}
    void updateDatabase() {items.forEach(Item::updateDatabase);}
}
abstract class AbstractVariables {
    protected final Set<String> _added = new HashSet<>(), _modified = new HashSet<>(), _deleted = new HashSet<>();
    protected final Lock _saveLock = new ReentrantLock();
    final Map<String, Object> set = new java.util.concurrent.ConcurrentHashMap<>();
    boolean changed;
    Map<String, Object> getSet() {return set;}
    boolean hasVariable(String n) {return set.containsKey(n);}
    boolean hasChanges() {return changed;}
    boolean compareAndSetChanges(boolean a, boolean b) {if (changed != a) return false; changed = b; return true;}
    boolean locked() {return ((ReentrantLock) _saveLock).isLocked();}
    void put(String n, String v) {_added.add(n); set.put(n, v); changed = true;}
    void remove(String n) {_deleted.add(n); changed = true;}
    void save() {
        if (!changed) return;
        try {
            for (String n : _deleted) DatabaseFactory.write("unvar", n);
            var all = new TreeSet<>(_added); all.addAll(_modified);
            for (String n : all) DatabaseFactory.write("var", n, set.get(n));
            _added.clear(); _modified.clear(); _deleted.clear(); changed = false;
        } catch (SQLException e) {/* в лог */}
    }
}
class PlayerVariables extends AbstractVariables {}
class AccountVariables extends AbstractVariables {}
class Player {
    final ItemContainer bag = new ItemContainer(), empty = new ItemContainer();
    final PlayerVariables vars = new PlayerVariables();
    static final Map<Integer, Player> all = new ConcurrentHashMap<>();
    final int id = all.size() + 1; {all.put(id, this);}
    int getObjectId() {return id;}
    boolean bot = true; volatile int stores; int level = 40;
    ItemContainer getInventory() {return bag;} ItemContainer getWarehouse() {return empty;} ItemContainer getFreight() {return empty;}
    String getName() {return "Bot";}
    <T> T getScript(Class<T> type) {return type == PlayerVariables.class ? type.cast(vars) : null;}
    synchronized void storeMe() {
        stores++;
        try {DatabaseFactory.write("level", level);} catch (SQLException e) {/* в лог */}
        bag.updateDatabase();
        vars.save();
    }
}
class PhantomManager {static PhantomManager getInstance() {return new PhantomManager();} boolean isPhantom(Player p) {return p.bot;}}
class PhantomHuntersConfig {static boolean HUNTER_SAVE_TOGETHER, HUNTER_SAVE_COMMIT_LATER;}
class PhantomStoreSafety {static volatile boolean frozen; static void freeze(Player p) {frozen = true; PhantomTownStop.recovery = null;} static void release(Player p) {frozen = false; PhantomTownStop.recovery = null;}}
class PhantomTownStop {
    static volatile java.util.function.BooleanSupplier recovery;
    static boolean needsReload(Player p) {return PhantomStoreSafety.frozen;}
    static boolean recoverable(Player p) {return needsReload(p) && recovery != null;}
    static void recoverWith(Player p, java.util.function.BooleanSupplier r) {recovery = r;}
    static boolean recover(Player p) {return recoverable(p) && recovery.getAsBoolean();}
    static void giveUpRecovery(Player p) {recovery = null;}
}
class DatabaseFactoryWait implements AutoCloseable {DatabaseFactoryWait(boolean fresh) {} public void close() {}}
"""

SELL = r"""
class Check {
    static final int BULK_LIMIT = 20;
    interface Sale {long execute(Player p, Item i, long price);}
    interface BulkSale {boolean execute(Player p, List<Item> items, long[] counts, long price);}
    static final ThreadLocal<Sale> COUNTER = new ThreadLocal<>();
    static final ThreadLocal<BulkSale> BULK = new ThreadLocal<>();
    //CODE
    static boolean junk(Player p, Item i) {return !i.keep;}
    static boolean isStoreGood(Player p, Item i) {return i.price >= 1000;}
    static boolean isUpgrade(Player p, Item i) {return i.upgrade;}
    static long sell(Player p, Item i) {
        if (i.price / 2 <= 0 || p.stuck.contains(i.id) || !p.items.remove(i)) return 0;
        p.deals++; p.cash += i.price / 2 * i.n; return i.price / 2 * i.n;
    }
    static boolean all(Player p, List<Item> items, long[] counts, long price) {
        assert items.size() == counts.length && items.size() > 1 && items.size() <= BULK_LIMIT;
        long sum = 0;
        for (int i = 0; i < counts.length; i++) {assert counts[i] == items.get(i).n; sum += items.get(i).price / 2 * counts[i];}
        assert sum == price;
        if (items.stream().anyMatch(i -> p.stuck.contains(i.id))) return false;
        p.items.removeAll(items); p.deals++; p.cash += price; return true;
    }
    static Player world(long seed) {
        var r = new Random(seed); var p = new Player();
        for (int i = 0; i < 20 + r.nextInt(50); i++) {
            var item = new Item(i, 1 + r.nextInt(r.nextInt(4) == 0 ? 5000 : 900), 1 + r.nextInt(9));
            item.keep = r.nextInt(8) == 0; item.upgrade = r.nextInt(3) == 0;
            if (seed % 4 == 0 && r.nextInt(12) == 0) p.stuck.add(i);
            if (r.nextInt(6) == 0) p.unsold.put(i, r.nextInt(4));
            p.items.add(item);
        }
        p.limit = 30 + r.nextInt(60);
        return p;
    }
    public static void main(String[] args) {
        COUNTER.set((p, i, price) -> 0);
        int before = 0, after = 0;
        for (long seed = 0; seed < 3000; seed++) {
            Player one = world(seed), two = world(seed);
            BULK.set(null); PhantomHuntersConfig.HUNTER_SELL_TOGETHER = seed % 2 == 0;
            long a = sellJunk(one, one.unsold, Set.of(3));
            BULK.set(Check::all); PhantomHuntersConfig.HUNTER_SELL_TOGETHER = true;
            long b = sellJunk(two, two.unsold, Set.of(3));
            assert a == b && a == one.cash && one.cash == two.cash && one.unsold.equals(two.unsold) : seed;
            assert one.items.stream().map(i -> i.id).toList().equals(two.items.stream().map(i -> i.id).toList()) : seed;
            before += one.deals; after += two.deals;
        }
        assert after < before / 2 : before + " " + after;
        PhantomHuntersConfig.HUNTER_SELL_TOGETHER = false;
        var p = world(1); BULK.set((q, i, c, m) -> {throw new AssertionError();}); sellJunk(p, p.unsold, Set.of());
    }
}
class Item {
    final int id; final long price, n; boolean keep, upgrade;
    Item(int id, long price, long n) {this.id = id; this.price = price; this.n = n;}
    int getId() {return id;} int getObjectId() {return id;} long getCount() {return n;} boolean isAugmented() {return false;}
    Item getTemplate() {return this;} long getReferencePrice() {return price;}
}
class Player {List<Item> items = new ArrayList<>(); Set<Integer> stuck = new HashSet<>(); Map<Integer, Integer> unsold = new HashMap<>(); int deals, limit; long cash;}
class PhantomCompat {static boolean catacombStock(int id){return false;}}
class PhantomHuntersConfig {static boolean HUNTER_SELL_TOGETHER, HUNTER_AUGMENT = true;}
class PhantomClanStock {static boolean isLoan(Player p, Item i) {return false;}}
class PhantomHunterLoot {
    static boolean pressured(Player p) {return p.items.size() * 100 >= p.limit * 70;}
    static boolean reliefNeeded(Player p) {return p.items.size() * 100 > p.limit * 55;}
    static boolean keep(Item i) {return false;}
    static List<Item> saleOrder(Player p) {var l = new ArrayList<>(p.items); l.sort(Comparator.comparingLong((Item i) -> i.price * i.n).thenComparingInt(i -> i.id)); return l;}
}
"""

JEWELS = r"""
class Check {
    //CODE
    // Прежний выбор, слово в слово.
    static ItemTemplate before(Map<Integer, Long> goods, int slot, int grade) {
        final int kind = slot == Inventory.PAPERDOLL_NECK ? 0 : (slot == Inventory.PAPERDOLL_REAR) || (slot == Inventory.PAPERDOLL_LEAR) ? 1 : 2;
        ItemTemplate best = null; long bestPrice = 0;
        for (Map.Entry<Integer, Long> entry : goods.entrySet()) {
            final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
            if ((item == null) || !item.isArmor() || item.isHeroItem() || item.isPvpItem() || (item.getName() == null) || JEWEL_SKIP.matcher(item.getName()).find() || (item.getCrystalType().getLevel() > grade)) continue;
            final BodyPart part = item.getBodyPart();
            final int itemKind = part == BodyPart.NECK ? 0 : (part == BodyPart.LR_EAR) || (part == BodyPart.R_EAR) || (part == BodyPart.L_EAR) ? 1 : (part == BodyPart.LR_FINGER) || (part == BodyPart.R_FINGER) || (part == BodyPart.L_FINGER) ? 2 : -1;
            if (itemKind != kind) continue;
            final int level = item.getCrystalType().getLevel();
            final int bestLevel = best == null ? -1 : best.getCrystalType().getLevel();
            if ((level > bestLevel) || ((level == bestLevel) && (entry.getValue() < bestPrice))) {best = item; bestPrice = entry.getValue();}
        }
        return best;
    }
    public static void main(String[] args) {
        String[] names = {"Ring of Seal", "Sealed Ring", "Necklace - Event", "Earring", null, "Baium's Ring", "Coral Earring"};
        for (int seed = 0; seed < 4000; seed++) {
            var r = new Random(seed); ItemData.all.clear();
            Map<Integer, Long> goods = new HashMap<>();
            for (int i = 0; i < r.nextInt(60); i++) {
                if (r.nextInt(20) > 0) ItemData.all.put(i, new ItemTemplate(names[r.nextInt(names.length)], BodyPart.values()[r.nextInt(BodyPart.values().length)], r.nextInt(8), r.nextInt(6) > 0, r.nextInt(9) == 0, r.nextInt(9) == 0));
                goods.put(i, (long) r.nextInt(12));
            }
            int grade = r.nextInt(8);
            var now = soldJewels(goods, grade);
            for (int slot = 1; slot <= 5; slot++) assert now[jewelKind(slot)] == before(goods, slot, grade) : seed;
        }
    }
}
class Inventory {static final int PAPERDOLL_NECK = 1, PAPERDOLL_REAR = 2, PAPERDOLL_LEAR = 3, PAPERDOLL_RFINGER = 4, PAPERDOLL_LFINGER = 5;}
enum BodyPart {NECK, LR_EAR, R_EAR, L_EAR, LR_FINGER, R_FINGER, L_FINGER, CHEST, HEAD}
record Crystal(int getLevel) {}
class ItemTemplate {
    final String name; final BodyPart part; final int level; final boolean armor, hero, pvp;
    ItemTemplate(String n, BodyPart p, int l, boolean a, boolean h, boolean v) {name = n; part = p; level = l; armor = a; hero = h; pvp = v;}
    String getName() {return name;} BodyPart getBodyPart() {return part;} Crystal getCrystalType() {return new Crystal(level);}
    boolean isArmor() {return armor;} boolean isHeroItem() {return hero;} boolean isPvpItem() {return pvp;}
}
class ItemData {
    static final Map<Integer, ItemTemplate> all = new HashMap<>();
    static ItemData getInstance() {return new ItemData();} ItemTemplate getTemplate(int id) {return all.get(id);}
}
"""

if __name__ == "__main__":
    unittest.main()
