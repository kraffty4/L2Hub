# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Пешка под выгрузкой и вещи, которых сборка не выдаёт взамен (docs/PHANTOMS.md, 4.52 и 4.144).

Настоящий код модуля вокруг заглушек: учёт поручений живых по аккаунту и сброс сумки в PawnGearPreservation трёх хроник."""
from pathlib import Path
import re
import unittest

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java


PHANTOMS = Path(__file__).resolve().parents[2] / "phantoms"
JAVA = "java/org/l2jmobius/gameserver/managers"


def text(cid, name):
    return (PHANTOMS / cid / JAVA / f"{name}.java").read_text(encoding="utf-8")


def method(source, signature):
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3]


class UnloadingPawnTest(unittest.TestCase):
    def test_tasks_skip_a_pawn_being_unloaded(self):
        manager = text("core", "phantom/PhantomManager")
        contracts = text("ct26_highfive", "world/X10Contracts")
        despawn = method(manager, "public synchronized boolean despawn(PhantomTemplate")
        # Окно, ради которого проверка: из списка пешка вышла, а сохранение ещё впереди.
        self.assertLess(despawn.index("_phantoms.remove("), despawn.index("storeAndDelete()"))
        run_java(self, "class Check {\n"
                 "static class Player { int id; String account; Player(int id, String account) {this.id = id; this.account = account;}"
                 " int getObjectId() {return id;} String getAccountNamePlayer() {return account;} }\n"
                 "static class PhantomsConfig { static final String PHANTOM_ACCOUNT = \"l2hub_phantom\"; }\n"
                 "static class X10World { static boolean on = true; static boolean contractsEnabled() {return on;} }\n"
                 "static class PhantomManager { static final PhantomManager I = new PhantomManager(); static PhantomManager getInstance() {return I;}\n"
                 "final Map<Integer, Player> _phantoms = new HashMap<>();\n"
                 + method(manager, "public boolean isPhantom(Player") + method(manager, "public static boolean isPhantomAccount(Player") + "}\n"
                 + method(contracts, "private static boolean eligible(Player") + r"""
public static void main(String[] args) {
    Player pawn = new Player(7, "L2Hub_Phantom"), hero = new Player(50, "me");
    PhantomManager.I._phantoms.put(7, pawn);
    assert !eligible(pawn) && eligible(hero) && !eligible(null);
    PhantomManager.I._phantoms.remove(7); // despawn
    assert !PhantomManager.I.isPhantom(pawn); // прежняя проверка здесь принимала пешку за живого
    assert !eligible(pawn);
    X10World.on = false;
    assert !eligible(hero);
}}
""")

    def test_every_entry_asks(self):
        """Всё, что пишет переменные поручений, начинается с проверки; поручения дня без X10 — с той же."""
        contracts = text("ct26_highfive", "world/X10Contracts")
        for name in ("notifyUnlock", "kill", "obtained", "event", "visit", "refreshDailyCount"):
            body = method(contracts, f"static void {name}(Player player")
            self.assertLess(body.index("!eligible(player)"), body.find("state(") % len(body), name)
        self.assertIn("PhantomManager.isPhantomAccount(member)", method(text("core", "world/WorldDaily"), "private void onKill("))


class RebuildBagTest(unittest.TestCase):
    def test_bag(self):
        for cid in ("ct26_highfive", "epilogue", "interlude"):
            with self.subTest(cid):
                source = re.sub(r"^(package|import) .*$", "", text(cid, "phantom/PawnGearPreservation"), flags=re.M)
                run_java(self, BAG.replace("/* class */", source.replace("public final class", "static final class")))


BAG = r"""
class Check {
/* class */
enum ItemProcessType {DESTROY}
static class ItemTemplate {boolean pet; boolean isPetItem() {return pet;} boolean isEquipable() {return !pet;} int getDefaultEnchantLevel() {return 0;}}
static class ItemData {static ItemData getInstance() {return new ItemData();} ItemTemplate getTemplate(int id) {return new ItemTemplate();}}
static class PhantomTemplate {static class Gear {int[] items() {return new int[0];}}}
static class Element {int getValue() {return 0;}}
static class Item {
    final int objectId, id; final ItemTemplate template = new ItemTemplate(); int enchant, slot = -1;
    Item(int objectId, int id) {this.objectId = objectId; this.id = id;}
    int getObjectId() {return objectId;} int getId() {return id;} int getOwnerId() {return 7;} long getCount() {return 1;}
    ItemTemplate getTemplate() {return template;} boolean isEquipable() {return template.isEquipable();}
    int getEnchantLevel() {return enchant;} boolean isAugmented() {return false;} Element[] getElementals() {return null;}
    boolean isEquipped() {return slot >= 0;} int getLocationSlot() {return slot;}
}
static class Inventory {
    final List<Item> items = new ArrayList<>(); final Set<Integer> pets = new HashSet<>();
    List<Item> getItems() {return items;}
    Item getItemByObjectId(int id) {return items.stream().filter(x -> x.objectId == id).findFirst().orElse(null);}
    Item getPaperdollItem(int slot) {return items.stream().filter(x -> x.slot == slot).findFirst().orElse(null);}
    void unEquipItemInSlot(int slot) {getPaperdollItem(slot).slot = -1;}
    /** Как ItemManager.destroyItem: с ошейником уходит и строка таблицы pets. */
    Item destroyItem(ItemProcessType process, Item item, Player player, Object reference) {
        pets.remove(item.objectId);
        // Другой поток: подложил банки или выпил последнюю, пока сумка разбирается.
        if (gifts > 0) {gifts--; items.add(new Item(100 + gifts, 900));}
        if (drunk == item.objectId) {items.remove(item); return null;}
        return !stuck && items.remove(item) ? item : null;
    }
    int gifts, drunk; boolean stuck;
}
static class Player {final Inventory inventory = new Inventory(); int getObjectId() {return 7;} Inventory getInventory() {return inventory;}}
static class PhantomClanStock {static final Set<Integer> loans = new HashSet<>(); static boolean isLoan(Player player, Item item) {return loans.contains(item.getObjectId());}}

static boolean refused(Player player) {try {PawnGearPreservation.reset(player); return false;} catch (IllegalStateException e) {return true;}}
static List<Integer> bag(Player player) {return player.inventory.items.stream().map(Item::getObjectId).toList();}
public static void main(String[] args) {
    Player hunter = new Player(); Inventory inventory = hunter.inventory;
    Item sword = new Item(1, 100), skins = new Item(2, 200), collar = new Item(3, 300), loan = new Item(4, 400), mark = new Item(5, 500);
    sword.slot = 5; loan.slot = 6; collar.template.pet = true;
    PhantomClanStock.loans.add(4); inventory.pets.add(3);
    inventory.items.addAll(List.of(sword, skins, collar, loan, mark));
    PawnGearPreservation.Saved saved = PawnGearPreservation.reset(hunter);
    assert bag(hunter).equals(List.of(3, 4)) : bag(hunter);
    assert inventory.pets.contains(3) : "пет стёрт вместе с ошейником";
    assert !loan.isEquipped() : "взятое в клане снято: сборка надевает своё, а вещь вернётся на склад";
    // Одевает прежний путь: оставленное в сумке новой сборке не мешает.
    assert saved.isEmpty() && saved.takeMatching(inventory, 400) == null;
    // Улучшенное держится, как прежде: снято и помнит, что было надето.
    Item sharp = new Item(6, 600); sharp.enchant = 7; sharp.slot = 5; inventory.items.add(sharp);
    saved = PawnGearPreservation.reset(hunter);
    assert bag(hunter).equals(List.of(3, 4, 6)) && !sharp.isEquipped() && !saved.isEmpty();
    assert saved.takeMatching(inventory, 600) == sharp;
    // Напарника зовут, а он уже в мире и пьёт банки: переодевание доводится до конца, подложенное тоже убирается.
    inventory.items.addAll(List.of(new Item(7, 700), new Item(8, 700))); inventory.gifts = 3; inventory.drunk = 8;
    PawnGearPreservation.reset(hunter);
    assert bag(hunter).equals(List.of(3, 4, 6)) : bag(hunter);
    // Подкладывают без конца или вещь не уничтожается — отказ, а не вечный круг и не двойной комплект.
    inventory.items.add(new Item(9, 700)); inventory.gifts = 1000;
    assert refused(hunter); inventory.gifts = 0; inventory.stuck = true; inventory.items.add(new Item(10, 700)); assert refused(hunter);
}}
"""


if __name__ == "__main__":
    unittest.main()
