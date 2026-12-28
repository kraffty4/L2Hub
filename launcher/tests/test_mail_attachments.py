# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Почта High Five. Ошибка БД, повторный проход и операции с одним письмом."""
import unittest

if __package__:
    from .test_party_roles import ROOT, method, run_java
else:
    from test_party_roles import ROOT, method, run_java


PATCH = ROOT / "patches/ct26_highfive/0774-mail-attachments.patch"


def source(name):
    part = PATCH.read_text(encoding="utf8").split("/" + name + ".java\n@@", 1)[1].split("\ndiff --git ", 1)[0]
    return "\n".join(line[1:] for line in part.splitlines() if line.startswith(("+", " ")))


def block(text, first, end="\n\t}"):
    start = text.index(first)
    return text[start:text.index(end, start)]


def probe():
    send = source("RequestSendPost")
    parts = {
        "Mail": ("public boolean loadAttachments(", "public boolean returnToWh("),
        "MailMessage": ("public synchronized Mail getAttachments(", "public synchronized boolean returnToWarehouse(",
                        "public void acceptReturn("),
        "MailManager": ("public boolean trySendMessage(", "private boolean store(", "private void publish(",
                        "public boolean returnMessage(", "public boolean deleteMessageInDb("),
        "MessageDeletionTaskManager": ("public synchronized void run(", "private boolean expire("),
    }
    code = MODEL + CASES
    for name, methods in parts.items():
        code = code.replace("/*" + name + "*/", "".join(method(source(name), m) for m in methods))
    for name, marker in (("RequestPostAttachment", "GET"), ("RequestCancelPostAttachment", "RECALL")):
        code = code.replace("/*" + marker + "*/", block(source(name), "synchronized (msg)"))
    code = code.replace("/*SEND*/", block(send, "boolean sent = false;"))
    code = code.replace("/*TRANSFER*/", block(send, "final Item existing =", "newItem.setItemLocation("))
    return code.replace("/*REFUND*/", method(send, "private void refund("))


class MailAttachmentTest(unittest.TestCase):
    def test_attachments(self):
        run_java(self, "Letters", probe())


MODEL = """
import java.util.*;
import java.util.Map.Entry;
import java.util.logging.*;
import java.sql.SQLException;
import java.util.concurrent.ConcurrentHashMap;

class Letters {
    static final Logger LOGGER = Logger.getAnonymousLogger();
    static boolean failRead, failSave, failDelete, lostAnswer;
    static class DatabaseFactory { static Connection getConnection() { return new Connection(); } }
    static class Connection implements AutoCloseable {
        PreparedStatement prepareStatement(String sql) { return new PreparedStatement(sql); }
        public void close() {}
    }
    record PreparedStatement(String sql) implements AutoCloseable {
        void setInt(int i, int n) {}
        void setLong(int i, long n) {}
        void setString(int i, String s) {}
        ResultSet executeQuery() { return new ResultSet(sql.contains("FROM items")); }
        int executeUpdate() throws SQLException {
            if (sql.startsWith("INSERT") && (failSave || lostAnswer)) throw new SQLException();
            if (sql.startsWith("DELETE") && failDelete) throw new SQLException();
            return 1;
        }
        public void close() {}
    }
    static class ResultSet implements AutoCloseable {
        int row; boolean items;
        ResultSet(boolean items) { this.items = items; }
        boolean next() throws SQLException {
            if (items && row == 1 && failRead) throw new SQLException("сбой на второй строке");
            return ++row <= (items ? 2 : (lostAnswer ? 1 : 0));
        }
        public void close() {}
    }
    static class IdManager {
        static Set<Integer> free = new HashSet<>();
        static IdManager getInstance() { return new IdManager(); }
        void releaseId(int id) { assert free.add(id); }
    }
    enum ItemProcessType { REFUND, TRANSFER, RESTORE }
    enum ItemLocation { MAIL, WAREHOUSE }
    enum SystemMessageId { PLEASE_TRY_AGAIN_LATER, THE_MAIL_WAS_RETURNED_DUE_TO_THE_EXCEEDED_WAITING_TIME }
    record SystemMessage(Object id) {}
    static class PacketLogger { static void warning(String s) {} }
    static class ExNoticePostArrived { static Object valueOf(boolean b) { return b; } }
    static class Rnd { static int get(int n) { return 0; } }
    record AttachmentsUnloadTask(MailMessage msg) {}
    static final int UNLOAD_ATTACHMENTS_INTERVAL = 10;
    static class ThreadPool { static Object schedule(Object task, int delay) { return task; } }
    static class World {
        static List<Item> added = new ArrayList<>();
        static void addObject(Item i) { added.add(i); }
        static Player getPlayer(int id) { return id == 1 ? player : null; }
    }
    static class Item {
        int id, owner; ItemLocation location = ItemLocation.MAIL;
        Item(int id) { this.id = id; }
        int getId() { return id; }
        int getObjectId() { return id; }
        long getCount() { return 1; }
        boolean isStackable() { return false; }
        static Item restoreFromDb(int owner, ResultSet rs) { return new Item(rs.row); }
        void updateDatabase(boolean force) { assert force; }
        void setOwnerId(int id) { owner = id; }
        void setItemLocation(ItemLocation loc) { location = loc; }
    }
    static class ItemContainer {
        Set<Item> _items = ConcurrentHashMap.newKeySet();
        int failAt;
        Set<Item> getItems() { return _items; }
        int getSize() { return _items.size(); }
        Item getItemByItemId(int id) { return _items.stream().filter(x -> x.id == id).findFirst().orElse(null); }
        Item transferItem(ItemProcessType kind, int id, long count, ItemContainer to, Player actor, Object ref) {
            if (id == failAt) return null;
            var item = getItemByItemId(id);
            assert item != null && _items.remove(item) && to._items.add(item);
            return item;
        }
    }
    static class Player {
        ItemContainer bag = new ItemContainer(), wh = new ItemContainer(); long balance;
        int getObjectId() { return 1; }
        ItemContainer getInventory() { return bag; }
        ItemContainer getWarehouse() { return wh; }
        void addAdena(ItemProcessType kind, long fee, Object ref, boolean send) { balance += fee; }
        void sendItemList(boolean all) {}
        void sendPacket(Object o) {}
    }
    static class Mail extends ItemContainer {
        int _ownerId, _messageId;
        Mail(int owner, int id) { _ownerId = owner; _messageId = id; }
        ItemLocation getBaseLocation() { return ItemLocation.MAIL; }
        void addItem(Item i) { _items.add(i); }
        void addItem(ItemProcessType type, Item item, Object actor, Object ref) { addItem(item); }
        void setNewMessageId(int id) { _messageId = id; }
        void deleteMe() { _items.clear(); }
        /*Mail*/
    }
    static class MailMessage {
        int _senderId, _receiverId, _messageId;
        boolean _hasAttachments = true, trouble;
        Mail _attachments; Object _unloadTask;
        MailMessage(int id, int sender) { _messageId = id; _senderId = sender; _receiverId = 2; }
        MailMessage(MailMessage msg) { this(msg.getId()+100, msg._senderId); _receiverId = _senderId; }
        int getId() { return _messageId; }
        int getReceiverId() { return _receiverId; }
        int getSenderId() { return _senderId; }
        long getExpiration() { return 1; }
        int getSendBySystem() { return 0; }
        boolean hasAttachments() { if (trouble) throw new IllegalStateException(); return _hasAttachments; }
        void removeAttachments() { _attachments = null; _hasAttachments = false; }
        static PreparedStatement getStatement(MailMessage msg, Connection con) { return new PreparedStatement("INSERT"); }
        /*MailMessage*/
    }
    static class MailManager {
        Map<Integer, MailMessage> _messages = new ConcurrentHashMap<>();
        static MailManager getInstance() { return manager; }
        MailMessage getMessage(int id) { return _messages.get(id); }
        /*MailManager*/
    }
    static class MessageDeletionTaskManager {
        boolean _working;
        Map<Integer, Long> PENDING_MESSAGES = new ConcurrentHashMap<>();
        static MessageDeletionTaskManager getInstance() { return timer; }
        void add(int id, long time) { PENDING_MESSAGES.put(id, time); }
        /*MessageDeletionTaskManager*/
    }
"""

CASES = """
    static MailManager manager;
    static MessageDeletionTaskManager timer;
    static Player player;
    int _msgId = 1, paid, recalled;
    int[] _items = {1, 2};
    static void reset() {
        failRead = failSave = failDelete = lostAnswer = false;
        manager = new MailManager();
        timer = new MessageDeletionTaskManager();
        player = new Player();
        IdManager.free.clear();
        World.added.clear();
    }
    boolean attachAll(Player player, MailMessage msg) {
        Mail attachments = msg._attachments = new Mail(1, msg.getId());
        String receiver = "target";
        for (int id : _items) {
            Item oldItem = player.bag.getItemByItemId(id);
            Item i = oldItem;
            /*TRANSFER*/
        }
        return true;
    }
    boolean send(Player player, MailMessage msg) {
        long fee = 2100;
        player.balance -= fee;
        /*SEND*/
    }
    /*REFUND*/
    void get(Player player, MailMessage msg, Mail attachments) {
        /*GET*/
    }
    void cancel(Player player, MailMessage msg) {
        /*RECALL*/
    }
    void receive(Player p, MailMessage msg, Mail a) {
        assert Thread.holdsLock(msg);
        paid++;
        msg.removeAttachments();
    }
    void recall(Player p, MailMessage msg) {
        assert Thread.holdsLock(msg);
        recalled++;
        msg.removeAttachments();
    }
    void sending() {
        for (int fail : new int[]{1, 2, 0, -1}) {
            reset();
            player.bag._items.add(new Item(1));
            player.bag._items.add(new Item(2));
            player.bag.failAt = fail;
            failSave = fail == 0;
            lostAnswer = fail == -1;
            var m = new MailMessage(1, 1);
            boolean ok = send(player, m);
            assert ok == lostAnswer;
            assert player.balance == (ok ? -2100 : 0);
            assert player.bag.getSize() == (ok ? 0 : 2);
            assert manager._messages.size() == (ok ? 1 : 0);
            assert timer.PENDING_MESSAGES.size() == (ok ? 1 : 0);
        }
    }
    void expiration() {
        reset();
        var m = new MailMessage(1, -1);
        var other = new MailMessage(2, 1);
        assert manager.trySendMessage(m) && manager.trySendMessage(other);
        failRead = true;
        timer.run();
        assert World.added.isEmpty() && m._attachments == null && m.hasAttachments();
        assert manager._messages.size() == 2 && IdManager.free.isEmpty();
        failRead = false;
        m.trouble = true;
        timer.run();
        assert !timer._working && IdManager.free.equals(Set.of(2));
        assert player.wh.getSize() == 2 && timer.PENDING_MESSAGES.size() == 1;
        m.trouble = false;
        failDelete = true;
        timer.run();
        assert !m.hasAttachments() && manager.getMessage(1) == m && !IdManager.free.contains(1);
        assert World.added.size() == 4;
        for (Item item : World.added.subList(2, 4)) {
            assert item.owner == 2 && item.location == ItemLocation.WAREHOUSE;
        }
        failDelete = false;
        timer.run(); timer.run();
        assert IdManager.free.equals(Set.of(1, 2)) && manager._messages.isEmpty();
        assert timer.PENDING_MESSAGES.isEmpty() && !timer._working && World.added.size() == 4;
    }
    void collisions() {
        reset();
        var m = new MailMessage(1, 1);
        assert manager.trySendMessage(m);
        var old = m.getAttachments();
        old.deleteMe();
        m._attachments = null;
        get(player, m, old);
        assert paid == 0;
        var loaded = m.getAttachments();
        cancel(player, m);
        get(player, m, loaded);
        assert paid == 0 && recalled == 1;
        reset();
        m = new MailMessage(1, 1);
        assert manager.trySendMessage(m);
        loaded = m.getAttachments();
        failSave = true;
        assert !manager.returnMessage(m) && m.getAttachments() == loaded && loaded.getSize() == 2;
        failSave = false;
        IdManager.free.clear();
        assert manager.returnMessage(m);
        assert manager.getMessage(101).getAttachments() == loaded && loaded._messageId == 101;
        get(player, m, loaded);
        assert !manager.returnMessage(m) && paid == 0 && !m.hasAttachments();
        reset();
        m = new MailMessage(1, 1);
        assert manager.trySendMessage(m);
        loaded = m.getAttachments();
        get(player, m, loaded);
        get(player, m, loaded);
        assert paid == 1;
    }
    public static void main(String[] args) {
        LOGGER.setLevel(Level.OFF);
        Letters test = new Letters();
        test.sending(); test.expiration(); test.collisions();
    }
}
"""
