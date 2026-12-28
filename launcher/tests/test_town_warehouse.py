# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Дела со складом клана у кладовщика (HunterTownWarehouse, §4.189). Настоящие PhantomClanStock и townChores, мир — заглушки."""
import re
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import method, run_java, source
except ImportError:
    from test_hunter_market_chat import method, run_java, source

CORE = Path(__file__).resolve().parents[2] / "phantoms/core"


class TownWarehouseTest(unittest.TestCase):
    def test_key(self):
        settings = next(CORE.rglob("PhantomHunters.ini")).read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"^HunterTownWarehouse = (.*)$", settings, re.M), ["False"])
        config = next(CORE.rglob("PhantomHuntersConfig.java")).read_text(encoding="utf-8")
        self.assertIn('HUNTER_TOWN_WAREHOUSE = config.getBoolean("HunterTownWarehouse", false);', config)

    def test_stock(self):
        stock = source("ClanStock")
        stock = stock[stock.index("final class PhantomClanStock"):stock.index("\t/**\n\t * Самопроверка CLANSTOCK")] + "}\n"
        chores = "\n".join(method("HunterOutfit", head) for head in (
            "static List<String> townChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, boolean walked,",
            "static List<String> townChores(Player player, PhantomTemplate template, Map<Integer, Integer> unsold, boolean walked)",
            "static boolean clanStockNeeded(", "static void clanStock("))
        run_java(self, "import java.util.logging.*;\nimport java.util.concurrent.ConcurrentHashMap;\nimport java.util.function.Supplier;\n" + WORLD.replace("/* дела */", chores) + stock)


WORLD = r"""
class Check {
    static Player hunter(Clan clan, long adena) {
        final Player p = new Player(); p.clan = clan; p.money = adena; return p;
    }
    static List<String> chores(Player p, boolean walked, boolean stock) {
        return PhantomHunterOutfit.townChores(p, new PhantomTemplate(), new HashMap<>(), walked, stock);
    }
    static List<String> keeper(Player p) {
        final List<String> done = new ArrayList<>();
        PhantomHunterOutfit.clanStock(p, new PhantomTemplate(), done);
        return done;
    }
    public static void main(String[] args) {
        final PhantomTemplate t = new PhantomTemplate();
        final Clan clan = new Clan(7); ClanTable.clans.put(7, clan);
        // Нечего нести и брать — идти к кладовщику незачем.
        Player p = hunter(clan, 1000);
        assert !PhantomHunterOutfit.clanStockNeeded(p, t) && PhantomClanStock.gifts(p).isEmpty();
        // Перерос вещь: ждёт склада. Две копии — предел, третью продаст.
        p.bag.add(new Item(1, 10, 1)); p.bag.add(new Item(2, 11, 2));
        assert PhantomClanStock.gifts(p).equals(Set.of(10)) && PhantomHunterOutfit.clanStockNeeded(p, t);
        // Проверка ничего не двигает.
        assert p.bag.size() == 2 && clan.items.isEmpty() && p.variables.isEmpty();
        // С ключом заход без кладовщика к складу не прикасается, вещь остаётся до следующего раза.
        final Map<Integer, Integer> unsold = new HashMap<>(Map.of(1, 1, 777, 2));
        PhantomHunterOutfit.townChores(p, t, unsold, true, false);
        assert PhantomCardGear.calls == 1 : "после похода к прилавку рыцарь тоже выбирает второе оружие";
        assert unsold.equals(Map.of(1, 1)) : unsold;
        assert p.bag.size() == 2 && clan.items.isEmpty() && PhantomClanHallLogic.gifts == 0 && !PhantomClanStock.closed(p);
        final Player poor = hunter(clan, 5); poor.expertise = 1; clan.items.add(new Item(9, 10, 1));
        chores(poor, true, false);
        assert poor.worn == null && clan.items.size() == 1;
        clan.items.clear();
        assert keeper(p).toString().contains("сдал") && clan.items.size() == 1 && p.bag.size() == 1;
        assert PhantomClanHallLogic.gifts == 1;
        // Дела у кладовщика сделаны: остальной заход взнос второй раз не вносит.
        chores(p, false, false);
        assert PhantomClanHallLogic.gifts == 1;
        // Без ключа — по-прежнему на расстоянии.
        chores(p, true, true);
        assert PhantomClanHallLogic.gifts == 2;
        clan.items.add(new Item(3, 10, 1)); p.bag.add(new Item(4, 10, 1));
        assert PhantomClanStock.gifts(p).isEmpty();

        // Младшему своя вещь не по карману: берёт, носит, возвращать надетое не зовут.
        final Player novice = hunter(clan, 5); novice.expertise = 1;
        assert PhantomHunterOutfit.clanStockNeeded(novice, t) && novice.bag.isEmpty();
        assert keeper(novice).toString().contains("взял") && novice.worn != null && clan.items.size() == 1;
        final Item loan = novice.worn;
        assert PhantomClanStock.isLoan(novice, loan) && !PhantomHunterOutfit.clanStockNeeded(novice, t);
        // Снял — вернуть. Ушёл из клана — вернуть и надетое, прежнему клану.
        novice.worn = null;
        assert PhantomHunterOutfit.clanStockNeeded(novice, t);
        novice.worn = loan; novice.clan = null;
        assert PhantomHunterOutfit.clanStockNeeded(novice, t);
        keeper(novice);
        assert clan.items.contains(loan) && !novice.bag.contains(loan) && !PhantomClanStock.isLoan(novice, loan);

        // Одной казны достаточно, чтобы дойти. Видов вещей в сумке для склада — не больше шести.
        PhantomClanHallLogic.owes = true;
        assert !PhantomClanStock.needed(hunter(clan, 1000), t) && PhantomHunterOutfit.clanStockNeeded(hunter(clan, 1000), t);
        PhantomClanHallLogic.owes = false;
        p = hunter(clan, 1000);
        for (int i = 0; i < 20; i++) p.bag.add(new Item(100 + i, 100 + i, 1));
        assert PhantomClanStock.gifts(p).size() == 6;
        PhantomHuntersConfig.HUNTER_CLAN_STOCK = false;
        assert PhantomClanStock.gifts(p).isEmpty() && !PhantomHunterOutfit.clanStockNeeded(p, t);
    }
}
class PhantomHuntersConfig {static boolean HUNTER_CLAN_STOCK = true;}
class PhantomTemplate {
    static class Gear {}
    List<Gear> getAllGear() {return List.of(new Gear());}
}
class Bag implements ItemContainer {
    final List<Item> list; final Player owner;
    Bag(List<Item> list, Player owner) {this.list = list; this.owner = owner;}
    public List<Item> getItems() {return list;}
}
interface ItemContainer {
    List<Item> getItems();
    default int getSize() {return getItems().size();}
    default boolean validateCapacity(int n) {return true;}
    default List<Item> getAllItemsByItemId(int id) {return getItems().stream().filter(i -> i.id == id).toList();}
    default Item getItemByObjectId(int id) {return getItems().stream().filter(i -> i.objectId == id).findFirst().orElse(null);}
    default Item transferItem(ItemProcessType why, int objectId, long count, ItemContainer to, Player p, Object ref) {
        final Item item = getItemByObjectId(objectId);
        if (item != null) {getItems().remove(item); to.getItems().add(item); item.wearer = null;}
        return item;
    }
    default void addItem(ItemProcessType why, int id, long count, Player p, Object ref) {}
    default Item getPaperdollItem(int slot) {return ((Bag) this).owner.worn;}
    default void unEquipItemInSlot(int slot) {((Bag) this).owner.worn = null;}
}
class PhantomClanPower {static boolean hasLiving(Clan clan) {return false;}}
class Clan implements ItemContainer {
    final int id; final List<Item> items = new ArrayList<>();
    Clan(int id) {this.id = id;}
    int getId() {return id;}
    int getLevel() {return 3;}
    String getName() {return "Clan";}
    Clan getWarehouse() {return this;}
    public List<Item> getItems() {return items;}
}
class ClanTable {
    static final Map<Integer, Clan> clans = new HashMap<>();
    static ClanTable getInstance() {return new ClanTable();}
    Clan getClan(int id) {return clans.get(id);}
}
class Player {
    static int next;
    final int objectId = ++next;
    final List<Item> bag = new ArrayList<>();
    final Map<String, String> variables = new HashMap<>();
    Clan clan; long money; int expertise = 3; Item worn;
    int getObjectId() {return objectId;}
    int getLevel() {return 40;}
    String getName() {return "Hunter";}
    Clan getClan() {return clan;}
    int getClanId() {return clan == null ? 0 : clan.id;}
    long getAdena() {return money;}
    Bag getInventory() {bag.forEach(i -> i.wearer = this); return new Bag(bag, this);}
    PrivateStoreType getPrivateStoreType() {return PrivateStoreType.NONE;}
    void broadcastUserInfo() {}
    Player getVariables() {return this;}
    String getString(String k, String d) {return variables.getOrDefault(k, d);}
    void set(String k, String v) {variables.put(k, v);}
    void remove(String k) {variables.remove(k);}
    void storeMe() {}
    boolean saveNow() {return true;}
}
enum PrivateStoreType {NONE}
enum ItemProcessType {TRANSFER, REWARD}
enum BodyPart {RHAND, FULL_ARMOR, LR_HAND; static int getPaperdollIndex(BodyPart b) {return 1;}}
class Inventory {static final int PAPERDOLL_RHAND = 1, PAPERDOLL_LEGS = 2, PAPERDOLL_CHEST = 3, PAPERDOLL_LHAND = 4;}
class ItemTemplate {
    final int grade;
    ItemTemplate(int grade) {this.grade = grade;}
    ItemTemplate getCrystalType() {return this;}
    int getLevel() {return grade;}
    BodyPart getBodyPart() {return BodyPart.RHAND;}
    int getReferencePrice() {return 100;}
    int getTime() {return 0;}
    Object getItemType() {return "SWORD";}
    boolean isMagicWeapon() {return false;}
}
class ItemData {
    static ItemData getInstance() {return new ItemData();}
    ItemTemplate getTemplate(int id) {return new ItemTemplate(1);}
}
class Item { int getEnchantLevel() {return 0;}
    final int objectId, id, grade; Player wearer;
    Item(int objectId, int id, int grade) {this.objectId = objectId; this.id = id; this.grade = grade;}
    int getObjectId() {return objectId;}
    int getId() {return id;}
    String getName() {return "Item" + id;}
    ItemTemplate getTemplate() {return new ItemTemplate(grade);}
    boolean isEquipable() {return id != 11;}
    boolean isEquipped() {return (wearer != null) && (wearer.worn == this);}
    boolean isWeapon() {return true;}
    boolean isArmor() {return false;}
    boolean isTradeable() {return true;}
    boolean isHeroItem() {return false;}
    int getLocationSlot() {return 1;}
}
class PhantomCompat {
    static int expertiseLevel(Player p) {return p.expertise;}
    static void refreshExpertisePenalty(Player p) {}
    static List<String> skillEnchant(Player p, PhantomTemplate t) {return List.of();}
}
class PhantomClanFate {static Clan home(Clan c){return c;}static boolean closing(Clan c){return false;}}
class PhantomHunterClans {
    static boolean isHunterClan(Clan c) {return c != null;}
    static boolean isHunter(Player p) {return true;}
    static long levelSaving(Player p) {return 0;}
}
class PhantomHunterManager {static String money(long n) {return "" + n;}}
class PhantomClanHallLogic {
    static final PhantomClanHallLogic INSTANCE = new PhantomClanHallLogic();
    static int gifts; static boolean owes;
    void town(Player p, PhantomTemplate t, List<String> done) {gifts++;}
    boolean owes(Player p, PhantomTemplate t) {return owes;}
}
class PhantomSevenSigns {
    static PhantomSevenSigns getInstance() {return new PhantomSevenSigns();}
    void townVisit(Player p, PhantomTemplate t, List<String> done) {}
}
class PhantomCardGear { static int calls; static void restore(Player p) {} static void buy(Player p, List<String> done) {calls++;} }
class PhantomClassKits {static List<String> applyDyes(Player p, boolean b, long n) {return List.of();}}
class PhantomDeathPenalty {static String lift(Player p) {return null;}}
class PhantomEnchant {
    enum Mode {WALK}
    static List<String> chore(Player p, PhantomTemplate t) {return List.of();}
    static List<String> chore(Player p, PhantomTemplate t, Mode m, int n) {return List.of();}
}
class PhantomCraftChain { static int promised(Player player) { return -1; } }
class PhantomHunterOutfit {
    static final int[] SLOTS = {1};
    static final int AMMO_LOAN = 1;
    static boolean junk(Player p, Item i) {return !i.isEquipped() && !PhantomClanStock.isLoan(p, i);}
    static BodyPart wornBodyPart(Player p, int slot) {return null;}
    static int itemFor(PhantomTemplate.Gear g, int slot) {return 10;}
    static int wornGrade(Item i) {return i == null ? -1 : i.grade;}
    static void wear(Player p, Item i) {p.worn = i;}
    static void update(Player p, PhantomTemplate t) {}
    static int equipBetterDrops(Player p) {return 0;}
    static long sellJunk(Player p, Map<Integer, Integer> u) {return 0;}
    static long sellCheapGoods(Player p, Map<Integer, Integer> u) {return 0;}
    static boolean gearBehind(Player p) {return false;}
    static String buyProfession(Player p, PhantomTemplate t) {return null;}
    static long professionDue(Player p) {return 0;}
    static List<String> buyGear(Player p, PhantomTemplate t, long r, boolean b, boolean w) {return List.of();}
    static long buyBudget(Player p) {return 0;}
    static boolean outOfAmmo(Player p) {return false;}
    static long price(int id) {return 1;}
    static int ammoId(Player p) {return 0;}
    static void restockInTown(Player p, long r, List<String> done) {}
    static void syncShots(Player p) {}
/* дела */
}
"""
