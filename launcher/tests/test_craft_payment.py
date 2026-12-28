# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч 0661: плата живому мастеру и символ ценой во всю адену. Код «было» и «стало» — из самих патчей, вокруг заглушки.

Чужой поток изображён вызовом: адена и материалы заказчика меняются за время изготовления, до расчёта. Прежний код
обязан на этих сценах ошибиться, иначе проверка ничего не ловит."""
from pathlib import Path
import re
import unittest

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java


ROOT = Path(__file__).resolve().parents[2]
NAME = "0661-craft-payment.patch"
SYMBOL = {"ct26_highfive": True, "interlude": True, "epilogue": True, "classic_tales": True, "ess_crow": False}


def images(cid):
    """Куски патча по файлам: {класс: [(было, стало), …]}."""
    text = (ROOT / "patches" / cid / NAME).read_bytes().decode("utf-8").replace("\r\n", "\n")
    result = {}
    for part in re.split(r"^--- a/", text, flags=re.M)[1:]:
        hunks = []
        for hunk in re.split(r"^@@ .*\n", part, flags=re.M)[1:]:
            lines = hunk.splitlines()
            hunks.append(tuple("\n".join(x[1:] for x in lines if not x.startswith(skip)) for skip in "+-"))
        result[Path(part.splitlines()[0]).stem] = hunks
    return result


def maker(name, code):
    """payMaker и начало finishCrafting до конца расчёта."""
    at = code.find("/**")
    code = code[at if at >= 0 else code.index("private void finishCrafting"):]
    return f"static class {name} extends Craft {{\n{code}\n_items = listItems(true);\nif (_items != null) {{made = true;}}\nfree();\n}}\nvoid run() {{finishCrafting();}}\n}}\n"


def symbol(name, code):
    """Кусок обрывается до или после скобки, закрывающей условие: дописываем, сколько осталось."""
    code = f"static class {name} extends Symbol {{\nvoid run(Player player)\n{{\n" + code[code.index("player.destroyItemByItemId("):]
    return code + "\n" + "}\n" * (code.count("{") - code.count("}"))


class CraftPaymentTest(unittest.TestCase):
    def test_same_core(self):
        """Файлы и число кусков те же, символа в Essence нет."""
        for cid, has in SYMBOL.items():
            parts = images(cid)
            self.assertEqual(set(parts), {"RecipeManager"} | ({"RequestHennaEquip"} if has else set()), cid)
            self.assertEqual(len(parts["RecipeManager"]), 1, cid)

    def test_payment(self):
        for cid, has in SYMBOL.items():
            with self.subTest(cid):
                parts = images(cid)
                (before, after), = parts["RecipeManager"]
                code = maker("Before", before) + maker("After", after)
                if has:
                    _, (old, new) = parts["RequestHennaEquip"]
                    code += symbol("SymbolBefore", old) + symbol("SymbolAfter", new)
                run = CHECK.replace("/*code*/", code).replace("/*symbols*/", "symbols();" if has else "")
                run_java(self, run.replace("/*symbol*/", SYMBOLS if has else ""))


SYMBOLS = """
    static void symbols() {
        for (long cash : new long[] {500, 300}) {
            Player player = new Player(cash, 5);
            new SymbolAfter().run(player);
            same(player.count(57), cash - 300);
            same(player.update.rows, List.of(cash == 300 ? "убрана 57" : "57 = 200"));
        }
        Player player = new Player(300, 5);
        boolean fell = false;
        try {new SymbolBefore().run(player);} catch (NullPointerException e) {fell = true;}
        assert fell && (player.update == null);
    }
"""

CHECK = r"""
class Check {
    enum ItemProcessType {TRANSFER, FEE}
    enum SystemMessageId {YOU_DO_NOT_HAVE_ENOUGH_ADENA, NOT_ENOUGH_ADENA, THE_SYMBOL_HAS_BEEN_ADDED}
    static class PlayerConfig {static final boolean ALT_GAME_CREATION = true;}
    static class HennaEquipList {HennaEquipList(Player player) {}}
    static class Item {
        final int id;
        long count;
        Item(int id, long count) {this.id = id; this.count = count;}
        int getObjectId() {return id;}
        long getCount() {return count;}
    }
    static class InventoryUpdate {
        final List<String> rows = new ArrayList<>();
        void addModifiedItem(Item item) {rows.add(item.id + " = " + item.count);}
        void addRemovedItem(Item item) {rows.add("убрана " + item.id);}
    }
    static class Bag {
        final Map<Integer, Item> items = new HashMap<>();
        Item getAdenaInstance() {return items.get(57);}
        /** Как в Mobius: больше остатка не отдаёт и молчит об этом. */
        long take(int id, long count) {
            Item item = items.get(id);
            long taken = Math.min(count, item.count);
            item.count -= taken;
            if (item.count == 0) {items.remove(id);}
            return taken;
        }
        void add(int id, long count) {items.computeIfAbsent(id, x -> new Item(id, 0)).count += count;}
        void reduceAdena(ItemProcessType type, long count, Player player, Object npc) {take(57, count);}
    }
    static class Player {
        final Bag bag = new Bag();
        InventoryUpdate update;
        boolean paidUnderMonitor = true;
        Player(long adena, long ore) {
            if (adena > 0) {bag.add(57, adena);}
            if (ore > 0) {bag.add(1865, ore);}
        }
        long count(int id) {return bag.items.containsKey(id) ? bag.items.get(id).count : 0;}
        Bag getInventory() {return bag;}
        void sendPacket(Object packet) {}
        void sendInventoryUpdate(InventoryUpdate update) {this.update = update;}
        Object getLastFolkNPC() {return null;}
        void destroyItemByItemId(ItemProcessType type, int id, long count, Object npc, boolean message) {bag.take(id, count);}
        Item transferItem(ItemProcessType type, int objectId, long count, Bag target, Object reference) {
            Item item = bag.items.get(objectId);
            if (item == null) {return null;}
            paidUnderMonitor &= Thread.holdsLock(item);
            target.add(objectId, bag.take(objectId, count));
            return target.items.get(objectId);
        }
    }
    static abstract class Craft {
        Player _player, _target;
        long _price = 300;
        boolean made, busy = true;
        List<Integer> _items;
        void calculateStatUse(boolean wait, boolean reduce) {}
        void free() {busy = false;}
        void abort() {free();}
        List<Integer> listItems(boolean remove) {
            if (_target.count(1865) < 5) {abort(); return null;}
            if (remove) {_target.bag.take(1865, 5);}
            return List.of(1865);
        }
        abstract void run();
    }
    static class Henna {
        int getDyeItemId() {return 1865;}
        int getWearCount() {return 5;}
        long getWearFee() {return 300;}
    }
    static abstract class Symbol {final Henna henna = new Henna(); abstract void run(Player player);}
/*code*/
    /** Адена и руда заказчика к расчёту; сделано ли, сколько получил мастер, что осталось у заказчика, свободен ли мастер. */
    record Result(boolean made, long paid, long adena, long ore, boolean free) {}
    static Result craft(Craft craft, long adena, long ore, boolean self) {
        craft._target = new Player(adena, ore);
        craft._player = self ? craft._target : new Player(0, 0);
        boolean fell = false;
        try {craft.run();} catch (NullPointerException e) {fell = true;}
        assert !(craft instanceof After) || (!fell && craft._target.paidUnderMonitor);
        return new Result(craft.made, self ? 0 : craft._player.count(57), craft._target.count(57), craft._target.count(1865), !craft.busy);
    }
    static void same(Object got, Object want) {assert got.equals(want) : got + " != " + want;}

    public static void main(String[] args) {
        // Без чужого потока оба кода одинаковы. Себе мастер не платит, в том числе без адены.
        for (Craft craft : List.of(new Before(), new After())) {same(craft(craft, 1000, 7, false), new Result(true, 300, 700, 2, true));}
        for (Craft craft : List.of(new Before(), new After())) {same(craft(craft, 300, 5, false), new Result(true, 300, 0, 0, true));}
        for (Craft craft : List.of(new Before(), new After())) {same(craft(craft, 0, 5, true), new Result(true, 0, 0, 0, true));}
        // Адены не осталось: падение, мастер занят навсегда.
        same(craft(new Before(), 0, 5, false), new Result(false, 0, 0, 5, false));
        same(craft(new After(), 0, 5, false), new Result(false, 0, 0, 5, true));
        // Осталась часть: мастер работал за остаток.
        same(craft(new Before(), 100, 5, false), new Result(true, 100, 0, 0, true));
        same(craft(new After(), 100, 5, false), new Result(false, 0, 100, 5, true));
        // Ушли материалы: заказчик платил ни за что.
        same(craft(new Before(), 1000, 4, false), new Result(false, 300, 700, 4, true));
        same(craft(new After(), 1000, 4, false), new Result(false, 0, 1000, 4, true));
        /*symbols*/
    }
/*symbol*/
}
"""


if __name__ == "__main__":
    unittest.main()
