# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Одна вещь — одна пачка в окне сумки (патч 0753) и ответ квеста 419 о сроке воскрешения (0752).

Клиент на «новый предмет» добавляет ячейку, не глядя, есть ли уже такая вещь, а «удалить» стирает только первую ячейку: так написано
в его InventoryWnd (interface.u). Здесь настоящие строки патча идут через модель сервера и такого клиента."""
import re
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]
ENCHANT = ("ct26_highfive", "epilogue", "interlude", "classic_tales")
ALL = ENCHANT + ("ess_crow",)


def side(cid, java, old=False):
    """Кусок файла из патча: после правки или, с old, до неё."""
    text = (ROOT / "patches" / cid / "0753-inventory-double-stack.patch").read_text(encoding="utf-8")
    part = text[text.index(f"/{java}.java\n@@"):].split("\ndiff --git ")[0]
    skip = "+" if old else "-"
    return [line[1:] for line in part.splitlines()[2:] if line and line[0] not in ("@", skip)]


def crystals(cid, old=False):
    """Выдача кристаллов при сорванной заточке — от addItem до пакета о результате."""
    lines = side(cid, "RequestEnchantItem", old)
    if not any(".addItem(" in line for line in lines):  # У Classic выдача стоит выше куска, она не менялась.
        lines = ["crystals = player.getInventory().addItem(ItemProcessType.COMPENSATE, crystalId, count, player, item);",
                 "final SystemMessage sm = new SystemMessage(SystemMessageId.YOU_HAVE_EARNED_S2_S1_S);"] + lines
        head = "Item crystals = null;\n"
    else:
        lines = lines[next(i for i, line in enumerate(lines) if ".addItem(" in line):]
        head = ""
    end = next(i for i, line in enumerate(lines) if "iu.addNewItem(crystals)" in line) + 2 if old else next(i for i, line in enumerate(lines) if "// L2Hub" in line)
    return head + "\n".join(lines[:end])


def item_list(cid, old=False):
    """Тело отложенной задачи sendItemList."""
    lines = side(cid, "Player", old)
    start = next(i for i, line in enumerate(lines) if "_itemListTask = ThreadPool.schedule" in line)
    return "\n".join(line for line in lines[start:] if line.strip() not in ("}, 250);",) and line != "\t}") + "\n}, 250);"


def model(cid, enchant_old=False, list_old=False):
    enchant = crystals(cid, enchant_old) if cid in ENCHANT else "player.getInventory().addItem(ItemProcessType.COMPENSATE, crystalId, count, player, item);"
    return MODEL.replace("/*ENCHANT*/", enchant).replace("/*LIST*/", item_list(cid, list_old))


class InventoryDoubleStackTest(unittest.TestCase):
    def test_one_stack(self):
        for cid in ALL:
            with self.subTest(cid):
                run_java(self, model(cid))

    def test_old_enchant_is_seen(self):
        for cid in ENCHANT:
            with self.subTest(cid), self.assertRaisesRegex(AssertionError, "first crystals"):
                run_java(self, model(cid, enchant_old=True))

    def test_late_update_is_seen(self):
        for cid in ALL:
            with self.subTest(cid), self.assertRaisesRegex(AssertionError, "list before update"):
                run_java(self, model(cid, list_old=True))

    def test_event_wallet_flushes_first(self):
        """Кошелёк ивентов шлёт список сразу после выдачи: отложенное обновление должно уйти до него."""
        code = (ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/world/X10Economy.java").read_text(encoding="utf-8")
        body = code[code.index("static void syncInventory("):code.index("static int change(")]
        self.assertEqual(body.count("new org.l2jmobius.gameserver.network.serverpackets.ItemList("), 1)
        self.assertRegex(body, r"player\.flushInventoryUpdate\(\);\s+player\.sendPacket\(new org\.l2jmobius\.gameserver\.network\.serverpackets\.ItemList\(")


class PetQuestTest(unittest.TestCase):
    PATCH = ROOT / "patches/ct26_highfive/0752-pet-quest-resurrect-time.patch"

    @staticmethod
    def right(text, sign):
        """Верные ответы на стороне патча: ведут на следующий вопрос, а не на страницу провала."""
        return re.findall(rf'^{re.escape(sign)}\t\tLINKS\.put\(1110013, "<a action=\\"bypass -h Script Q00419_GetAPet QUESTIONS\\">([^<]+)</a><br>"\);', text, re.M)

    def test_answer_is_what_bella_says(self):
        text = self.PATCH.read_text(encoding="utf-8")
        self.assertEqual(self.right(text, "-"), ["It won't disappear."])
        self.assertEqual(self.right(text, "+"), ["24 hours"])
        for wrong in ("10 hours", "15 hours", "25 hours"):
            self.assertIn(f'30731-14.html\\">{wrong}</a>', text)

    def test_russian_story_agrees(self):
        pages = (ROOT / "patches/ct26_highfive/0220-ru-pages.patch").read_text(encoding="utf-8")
        story = pages[pages.index("+++ b/dist/game/data/lang/ru/data/scripts/quests/Q00419_GetAPet/30256-02.html"):].split("\ndiff --git ")[0]
        self.assertIn("24 часов", story)


MODEL = r"""
// Сообщения латиницей: java печатает их в кодировке консоли, а тест по ним узнаёт, какая проверка упала.
class Check {
    static void is(int stacks, long count, Client c, String what) {
        long all = 0; int n = 0;
        for (long[] cell : c.cells) if (cell[0] == 1458) { n++; all = cell[2]; }
        if (n != stacks || (n > 0 && all != count)) throw new AssertionError(what + ": stacks " + n + ", last " + all);
    }
    static void fail(Player player, int count) {
        final int crystalId = 1458; final Item item = null; final InventoryUpdate iu = new InventoryUpdate();
        /*ENCHANT*/
        player.flushInventoryUpdate();
        player.sendPacket(iu);
    }
    public static void main(String[] args) {
        Player p = new Player();
        fail(p, 50); ThreadPool.run(1000); is(1, 50, p.client, "first crystals");
        fail(p, 30); ThreadPool.run(1000); is(1, 80, p.client, "more crystals");
        p = new Player();
        p.getInventory().addItem(ItemProcessType.COMPENSATE, 1458, 50, p, null); ThreadPool.run(1000); is(1, 50, p.client, "crystallize");
        p = new Player();
        p.sendItemList(false); ThreadPool.run(200);
        p.getInventory().addItem(ItemProcessType.COMPENSATE, 1458, 50, p, null); ThreadPool.run(1000); is(1, 50, p.client, "list before update");
        p.sendItemList(true); ThreadPool.run(1000); is(1, 50, p.client, "reopen");
    }
}
class Client {
    final List<long[]> cells = new ArrayList<>(); // id, вещь, сколько
    void accept(Object packet) {
        if (packet instanceof ItemList list) { if (list.first) cells.clear(); cells.addAll(list.cells); return; }
        if (!(packet instanceof InventoryUpdate update)) return;
        for (Map.Entry<Item, Integer> e : update.items.entrySet()) {
            final long[] cell = {e.getKey().id, e.getKey().objectId, e.getKey().count};
            int at = -1; for (int i = 0; i < cells.size(); i++) if (cells.get(i)[1] == cell[1]) { at = i; break; }
            if (e.getValue() == 2 && at >= 0) cells.set(at, cell); else if (e.getValue() != 3) cells.add(cell); else if (at >= 0) cells.remove(at);
        }
        update.items.clear();
    }
}
class Item { static final int ADDED = 1, MODIFIED = 2; static int next; final int objectId = ++next; int id, change; long count; int getLastChange() { return change; } }
enum ItemProcessType { COMPENSATE }
enum SystemMessageId { YOU_HAVE_EARNED_S2_S1_S }
class SystemMessage { SystemMessage(SystemMessageId id) { } void addItemName(int id) { } void addItemName(Item item) { } void addLong(long n) { } void addInt(int n) { } }
class InventoryUpdate {
    final Map<Item, Integer> items = new LinkedHashMap<>();
    void addNewItem(Item item) { items.put(item, 1); } void addModifiedItem(Item item) { items.put(item, 2); } void addRemovedItem(Item item) { items.put(item, 3); }
    Collection<Item> getItems() { return items.keySet(); }
}
class ItemList {
    final List<long[]> cells = new ArrayList<>(); boolean first = true;
    ItemList(Player p, boolean open) { for (Item i : p.inventory.items) cells.add(new long[] {i.id, i.objectId, i.count}); }
    ItemList(int part, Player p) { first = part == 1; if (part == 2) for (Item i : p.inventory.items) cells.add(new long[] {i.id, i.objectId, i.count}); }
}
class ExQuestItemList { ExQuestItemList(int part, Player p) { } }
class ScheduledFuture<T> { Runnable run; long at; boolean off; void cancel(boolean now) { off = true; } }
class ThreadPool {
    static long now; static final List<ScheduledFuture<?>> tasks = new ArrayList<>();
    static ScheduledFuture<?> schedule(Runnable run, long delay) { final ScheduledFuture<Object> f = new ScheduledFuture<>(); f.run = run; f.at = now + delay; tasks.add(f); return f; }
    static void run(long time) {
        final long end = now + time;
        while (true) {
            final ScheduledFuture<?> f = tasks.stream().filter(t -> !t.off && t.at <= end).min(Comparator.comparingLong(t -> t.at)).orElse(null);
            if (f == null) { now = end; return; }
            tasks.remove(f); now = f.at; f.run.run();
        }
    }
}
class Inventory {
    final List<Item> items = new ArrayList<>();
    Item addItem(ItemProcessType process, int id, long count, Player actor, Object reference) {
        Item item = items.stream().filter(i -> i.id == id).findFirst().orElse(null);
        if (item == null) { item = new Item(); item.id = id; item.count = count; item.change = Item.ADDED; items.add(item); } else { item.count += count; item.change = Item.MODIFIED; }
        final InventoryUpdate iu = new InventoryUpdate();
        if (item.count > count) iu.addModifiedItem(item); else iu.addNewItem(item);
        actor.sendInventoryUpdate(iu);
        return item;
    }
}
class Player {
    final Client client = new Client(); final Inventory inventory = new Inventory(); final InventoryUpdate _inventoryUpdate = new InventoryUpdate();
    ScheduledFuture<?> _inventoryUpdateTask, _itemListTask;
    Inventory getInventory() { return inventory; } void sendPacket(Object packet) { client.accept(packet); } void updateAdenaAndWeight() { }
    void sendInventoryUpdate(InventoryUpdate iu) {
        if (_inventoryUpdateTask != null) _inventoryUpdateTask.cancel(false);
        _inventoryUpdate.items.putAll(iu.items);
        _inventoryUpdateTask = ThreadPool.schedule(() -> sendPacket(_inventoryUpdate), 100);
    }
    void flushInventoryUpdate() { if (_inventoryUpdateTask != null) { _inventoryUpdateTask.cancel(false); _inventoryUpdateTask = null; } sendPacket(_inventoryUpdate); }
    void sendItemList(boolean open) {
        if (_itemListTask != null) _itemListTask.cancel(false);
        /*LIST*/
    }
}
"""

if __name__ == "__main__":
    unittest.main()
