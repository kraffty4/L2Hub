# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Торги и аренда в High Five. Методы из патча, часы и склад управляются тестом."""
import unittest

if __package__:
    from .test_party_roles import ROOT, method, run_java
else:
    from test_party_roles import ROOT, method, run_java


PATCH = ROOT / "patches/ct26_highfive/0773-clan-hall-auction.patch"


def source(name):
    part = PATCH.read_text(encoding="utf8").split("/" + name + ".java\n@@", 1)[1].split("\ndiff --git ", 1)[0]
    return "\n".join(line[1:] for line in part.splitlines() if line.startswith(("+", " ")))


def probe():
    lot = source("ClanHallAuction")
    rent = source("AuctionableHall")
    halls = source("ClanHallTable")
    clans = source("ClanTable")
    parts = {
        "LOT": "".join(method(lot, signature) for signature in (
            "public void startAutoTask(", "private void scheduleEnd(", "private boolean active(",
            "public void setBid(", "private void returnItem(", "private boolean takeItem(",
            "private void removeBids(", "private boolean closeAuction(", "public void endAuction(",
            "public boolean cancelBid(", "public boolean cancelAuction(", "public boolean confirmAuction(",
        )),
        "RENT": rent[rent.index("\tpublic void free()"):rent.index("\n\t}", rent.index("private void checkFee(")) + 3],
        "HALLS": "".join(method(halls, "public synchronized " + sig) for sig in (
            "boolean revokeAuctionableHall(", "void setFree(", "void setOwner(",
        )),
        "DISSOLVE": clans[clans.index("final int hallId ="):clans.index("clan.broadcastToOnlineMembers(")],
    }
    code = WORLD + CASES
    for key, part in parts.items():
        code = code.replace("/*" + key + "*/", part.replace("System.currentTimeMillis()", "clock"))
    return code


class HallAuctionTest(unittest.TestCase):
    def test_clan_hall(self):
        run_java(self, "Hall", probe())


WORLD = """
import java.util.*;
import java.util.Map.Entry;
import java.util.logging.*;

class Hall {
    static final Logger LOGGER = Logger.getAnonymousLogger();
    static final long DAY = 86400000L, CH_RATE = 7 * DAY, MAX_ADENA = Long.MAX_VALUE;
    static final int ADENA_ID = 57, ID = 29;
    static long clock = 100 * DAY;
    static class Inventory { static int ADENA_ID = 57; }
    enum ItemProcessType { BUY, FEE, REFUND }
    enum SystemMessageId {
        THERE_IS_NOT_ENOUGH_ADENA_IN_THE_CLAN_HALL_WAREHOUSE,
        YOUR_BID_PRICE_MUST_BE_HIGHER_THAN_THE_MINIMUM_PRICE_CURRENTLY_BEING_BID,
        THE_CLAN_HALL_FEE_IS_ONE_WEEK_OVERDUE_THEREFORE_THE_CLAN_HALL_OWNERSHIP_HAS_BEEN_REVOKED,
        PAYMENT_FOR_YOUR_CLAN_HALL_HAS_NOT_BEEN_MADE_PLEASE_MAKE_PAYMENT_TO_YOUR_CLAN_WAREHOUSE_BY_S1_TOMORROW
    }
    record SystemMessage(SystemMessageId id) { void addInt(int amount) {} }
    record PledgeShowInfoUpdate(Clan clan) {}
    static class ItemContainer {
        long money = 1000; boolean refuse;
        long getAdena() { return money; }
        Object destroyItemByItemId(ItemProcessType kind, int id, long amount, Player p, Object ref) {
            assert id == ADENA_ID && amount > 0;
            if (refuse || money < amount) return null;
            money -= amount;
            return this;
        }
        void addItem(ItemProcessType kind, int id, long amount, Player p, Object ref) {
            assert id == ADENA_ID && amount > 0;
            money += amount;
        }
    }
    static class Clan {
        final int id;
        int hall, bid, notices;
        ItemContainer wh = new ItemContainer();
        Clan(int id) { this.id = id; clans.put(id, this); }
        int getId() { return id; }
        int getLeaderId() { return id * 10; }
        int getHideoutId() { return hall; }
        void setHideoutId(int id) { hall = id; }
        int getAuctionBiddedAt() { return bid; }
        void setAuctionBiddedAt(int id, boolean save) { bid = id; }
        ItemContainer getWarehouse() { return wh; }
        void broadcastToOnlineMembers(Object msg) { if (msg instanceof PledgeShowInfoUpdate) notices++; }
    }
    record Player(Clan getClan) { void sendPacket(Object message) {} }
    record Bidder(String getName, long getBid) {}
    static Map<Integer, Clan> clans = new HashMap<>();
    static class ClanTable {
        static ClanTable getInstance() { return new ClanTable(); }
        Clan getClan(int id) { return clans.get(id); }
        void scheduleRemoveClan(int id) {}
        void destroyClan(int clanId) {
            Clan clan = getClan(clanId);
            /*DISSOLVE*/
            clans.remove(clanId);
        }
    }
    static class ScheduledFuture<T> {
        Runnable task; long delay; boolean canceled;
        void cancel(boolean interrupt) { canceled = true; }
        void fire() { canceled = true; task.run(); }
    }
    static class ThreadPool {
        static List<ScheduledFuture<?>> jobs = new ArrayList<>();
        static ScheduledFuture<?> schedule(Runnable task, long delay) {
            assert delay >= 0;
            var f = new ScheduledFuture<>();
            f.task = task; f.delay = delay; jobs.add(f);
            return f;
        }
        static long active() { return jobs.stream().filter(f -> !f.canceled).count(); }
    }

    static boolean failInsert, failWrite, failDelete, failClose;
    static int commits, rollbacks;
    static class DatabaseFactory { static Connection getConnection() { return new Connection(); } }
    static class Connection implements AutoCloseable {
        void setAutoCommit(boolean on) { assert !on; }
        PreparedStatement prepareStatement(String sql) { return new PreparedStatement(sql); }
        void rollback() { rollbacks++; }
        void commit() { commits++; }
        public void close() {}
    }
    record PreparedStatement(String sql) implements AutoCloseable {
        void setInt(int index, int value) {}
        int executeUpdate() {
            if (failClose && sql.contains("auction_bid")) throw new IllegalStateException();
            if (failDelete) return 0;
            return 1;
        }
        public void close() {}
    }

    static class ClanHall {
        int owner;
        int getId() { return ID; }
        int getOwnerId() { return owner; }
        boolean isFree() { return owner == 0; }
        public void free() { owner = 0; }
        public void setOwner(Clan clan) { owner = clan.getId(); clan.setHideoutId(ID); }
    }
    static class AuctionableHall extends ClanHall {
        int _lease = 50;
        long _paidUntil; boolean _paid;
        FeeTask _pendingFee;
        int getLease() { return _lease; }
        void updateDb() {}
        /*RENT*/
    }
    static class ClanHallTable {
        Map<Integer, AuctionableHall> _clanHall = new HashMap<>(), _freeClanHall = new HashMap<>();
        static ClanHallTable getInstance() { return halls; }
        boolean loaded() { return true; }
        AuctionableHall getAuctionableHallById(int id) { return id == ID ? hall : null; }
        /*HALLS*/
    }
    static class ClanHallAuctionManager {
        List<ClanHallAuction> lots = new ArrayList<>();
        static ClanHallAuctionManager getInstance() { return manager; }
        List<ClanHallAuction> getAuctions() { return lots; }
        ClanHallAuction getAuction(int id) { return id != ID || lots.isEmpty() ? null : lots.get(0); }
        void initNPC(int id) {
            assert id == ID && lots.isEmpty() && hall.isFree();
            npc++;
        }
    }
    static class ClanHallAuction {
        int _id = ID, _itemId = ID, _sellerId = seller.getLeaderId(), _highestBidderId;
        long _startingBid = 100, _highestBidderMaxBid, _currentBid, _endDate = clock + DAY;
        String _highestBidderName = "";
        boolean _ready, _closed;
        ScheduledFuture<?> _endTask;
        Map<Integer, Bidder> _bidders = new HashMap<>();
        Map<Integer, Bidder> getBidders() { return _bidders; }
        class AutoEndTask implements Runnable { public void run() { endAuction(); } }
        void saveAuctionDate() {}
        boolean load() { return true; }
        boolean insertAuction() { return !failInsert; }
        long bidInDb(int id) { return _bidders.get(id).getBid(); }
        boolean updateInDB(Clan clan, Player player, long bid) {
            if (failWrite) return false;
            _highestBidderId = clan.getId();
            _highestBidderName = "leader" + _highestBidderId;
            _highestBidderMaxBid = bid;
            _bidders.put(_highestBidderId, new Bidder(_highestBidderName, bid));
            return true;
        }
        /*LOT*/
    }
"""

CASES = """
    static Clan a, b, seller;
    static ClanHallTable halls;
    static ClanHallAuctionManager manager;
    static AuctionableHall hall;
    static ClanHallAuction lot;
    static int npc;
    static void reset() {
        clans.clear();
        ThreadPool.jobs.clear();
        failInsert = failWrite = failDelete = failClose = false;
        npc = commits = rollbacks = 0;
        seller = new Clan(1); a = new Clan(2); b = new Clan(3);
        halls = new ClanHallTable();
        manager = new ClanHallAuctionManager();
        hall = new AuctionableHall();
        hall.owner = seller.id;
        seller.hall = ID;
        halls._clanHall.put(ID, hall);
        lot = new ClanHallAuction();
    }
    static void offer() {
        assert lot.confirmAuction(new Player(seller));
        assert !lot.confirmAuction(new Player(seller));
        assert seller.wh.money == 950 && lot._currentBid == 50 && lot._endTask.delay == DAY;
        assert ThreadPool.active() == 1 && manager.lots.size() == 1;
    }
    static void raise() {
        reset(); offer();
        lot.setBid(new Player(a), 100);
        lot.setBid(new Player(b), 200);
        failWrite = true;
        lot.setBid(new Player(a), 300);
        assert a.wh.money == 900 && lot._highestBidderId == b.id;
        failWrite = false;
        lot.setBid(new Player(a), 300);
        assert a.wh.money == 700 && b.wh.money == 800 : "перебитый клан заплатил дважды";
        lot.setBid(new Player(a), 300);
        lot.setBid(new Player(a), 299);
        lot.setBid(new Player(a), Long.MIN_VALUE);
        assert a.wh.money == 700;
        b.wh.refuse = true;
        lot.setBid(new Player(b), 400);
        assert lot._highestBidderId == a.id && lot._highestBidderMaxBid == 300;
        failDelete = true;
        assert !lot.cancelBid(a.id) && lot._bidders.size() == 2 && a.wh.money == 700;
        failDelete = false;
        assert lot.cancelBid(a.id) && a.wh.money == 970 && lot._highestBidderId == b.id;
        assert !lot.cancelBid(a.id) && lot._bidders.size() == 1;
        assert lot._highestBidderMaxBid == 200 && lot._highestBidderName.equals("leader3");
    }
    static void sell() {
        reset();
        seller.wh.money = 49;
        assert !lot.confirmAuction(new Player(seller));
        seller.wh.money = 1000; failInsert = true;
        assert !lot.confirmAuction(new Player(seller));
        assert seller.wh.money == 1000 && manager.lots.isEmpty() && ThreadPool.active() == 0;
        failInsert = false;
        offer();
        lot.setBid(new Player(a), 100);
        lot.setBid(new Player(b), 200);
        failClose = true;
        lot._endTask.fire();
        assert commits == 0 && rollbacks == 1 && seller.wh.money == 950;
        assert lot._bidders.size() == 2 && manager.lots.size() == 1;
        failClose = false;
        lot._endTask.fire();
        assert commits == 1 && seller.wh.money == 1180 && a.wh.money == 990 && b.wh.money == 800;
        assert seller.hall == 0 && seller.notices == 1 && b.hall == ID && a.bid == 0 && b.bid == 0;
        lot.endAuction();
        assert !lot.cancelAuction(true) && !lot.cancelBid(b.id) && commits == 1;
        assert seller.wh.money == 1180 && ThreadPool.active() == 1;
    }
    static void cancel() {
        reset(); offer();
        lot.setBid(new Player(a), 100);
        var old = lot;
        var stale = old._endTask;
        assert old.cancelAuction(true);
        assert seller.wh.money == 950 && a.wh.money == 990 && a.bid == 0;
        lot = new ClanHallAuction();
        assert lot.confirmAuction(new Player(seller));
        stale.fire();
        old.setBid(new Player(b), 200);
        assert manager.getAuction(ID) == lot && b.wh.money == 1000;
        lot._endTask.fire();
        assert seller.wh.money == 900 && manager.lots.isEmpty() && commits == 2;
        reset();
        lot._ready = true; lot._endDate = clock - 1;
        manager.lots.add(lot);
        lot.updateInDB(a, new Player(a), 100);
        lot.startAutoTask();
        assert lot._endTask.delay == 0 && lot._endDate < clock;
        lot._endTask.fire();
        assert seller.wh.money == 1090 : "старому лоту вернулся невнесённый залог";
        reset();
        lot._sellerId = 0; lot._ready = true; lot._endDate = clock - 1;
        manager.lots.add(lot); lot.startAutoTask();
        assert lot._endTask.delay == CH_RATE;
    }
    static void rent() {
        reset();
        hall._paidUntil = clock - 1;
        seller.wh.refuse = true;
        hall.feeNow();
        assert !hall._paid && hall._paidUntil < clock;
        assert hall._pendingFee.handle.delay == 3000;
        seller.wh.money = 0;
        hall.feeNow();
        assert hall._pendingFee.handle.delay == DAY;
        seller.wh.money = 1000;
        var stale = hall._pendingFee.handle;
        seller.wh.refuse = false;
        for (int i = 0; i < 40; i++) hall.feeNow();
        stale.fire();
        assert hall._paid && seller.wh.money == 950 && ThreadPool.active() == 1;
        assert hall._paidUntil == clock + CH_RATE - 1;
        clock = hall._paidUntil;
        hall._pendingFee.handle.fire();
        assert seller.wh.money == 900 && ThreadPool.active() == 1;
    }
    static void revoke(boolean dissolve) {
        reset(); offer();
        lot.setBid(new Player(a), 100);
        lot.setBid(new Player(b), 200);
        var stale = lot._endTask;
        if (dissolve) {
            ClanTable.getInstance().destroyClan(seller.id);
            assert !clans.containsKey(seller.id);
        } else {
            seller.wh.money = 0;
            hall._paidUntil = clock - CH_RATE + 1000;
            hall.feeNow();
            var last = hall._pendingFee.handle;
            assert last.delay == 1000;
            clock += 1000;
            failDelete = true;
            last.fire();
            assert !hall.isFree() && npc == 0 && a.wh.money == 900 && seller.hall == ID;
            failDelete = false;
            hall._pendingFee.handle.fire();
        }
        stale.fire();
        assert hall.isFree() && seller.hall == 0 && npc == 1;
        assert a.wh.money == 1000 && b.wh.money == 1000 && a.bid == 0 && b.bid == 0;
        assert manager.lots.isEmpty() && ThreadPool.active() == 0;
    }
    static void race() throws Exception {
        for (int i = 0; i < 32; i++) {
            reset(); offer();
            lot.setBid(new Player(a), 100);
            var gate = new java.util.concurrent.CyclicBarrier(2);
            var close = new java.util.concurrent.FutureTask<Void>(() -> {
                gate.await(); lot.endAuction(); return null;
            });
            Thread.ofPlatform().start(close);
            gate.await();
            boolean refunded = lot.cancelBid(a.id);
            close.get();
            assert commits == 1;
            assert a.wh.money == (refunded ? 990 : 900);
            assert seller.wh.money == (refunded ? 950 : 1090);
            assert hall.getOwnerId() == (refunded ? seller.id : a.id);
        }
    }
    public static void main(String[] args) throws Exception {
        LOGGER.setLevel(Level.OFF);
        raise(); sell(); cancel(); rent(); revoke(false); revoke(true); race();
    }
}
"""
