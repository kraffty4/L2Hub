"""Стартовые наборы H5. Берём обе версии скрипта из патчей и даём им одинаковых игроков."""
import importlib.util
import re
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

from l2hub.patching import apply_file, parse_patch

if __package__:
    from .test_party_roles import ROOT, method, plain, run_java
    from .test_elpies_drop import SERVERS
else:
    from test_party_roles import ROOT, method, plain, run_java
    from test_elpies_drop import SERVERS


H5 = ROOT / "phantoms/ct26_highfive"
JAVA = H5 / "java/org/l2jmobius/gameserver/managers/world/StarterKitItems.java"
XML = H5 / "dist/game/data/stats/items/custom/L2HubStarterKits.xml"
PATCHES = ROOT / "patches/ct26_highfive"
PATCH = PATCHES / "0767-training-kits.patch"
DATA = SERVERS / "ct26_highfive/server/game/data"


def versions():
    """L2HubKits создан патчем. Сборка сервера для проверки выдачи не нужна."""
    data = None
    for patch in sorted(PATCHES.glob("*.patch")):
        if patch.name > PATCH.name:
            break
        raw = patch.read_bytes()
        if b"/L2HubKits.java" not in raw:
            continue
        for part in parse_patch(raw):
            if part.path.endswith("/L2HubKits.java"):
                old = data
                data = apply_file(data, part)
    return (s.decode().replace("\r\n", "\n") for s in (old, data))


def kits(src, old=False):
    fields = src[src.index("public final class"):src.index("\tprivate L2HubKits()")]
    methods = ["public static List<int[]> goods", "public static String kind", "private static boolean kamael",
               "private static int shots"]
    if not old:
        methods += ["public static String take", "public static boolean offerBox", "public static boolean openBox",
                    "public static int boxGrade", "public static int boxId", "public static String armor",
                    "public static boolean taken", "private static String variable", "private static String boxVariable",
                    "private static int gradeOfBox"]
    code = fields.replace("public final class", "final class") + "".join(method(src, sig) for sig in methods) + "}\n"
    return code.replace("class L2HubKits", "class OldKits") if old else code


def values(node):
    return {s.get("name"): s.get("val") for s in node.findall("set")}


def copies():
    return {int(node.get("id")): int(values(node)["displayId"]) for node in ET.parse(XML).getroot().findall("item")}


class StarterKitsTest(unittest.TestCase):
    def test_locked(self):
        items = ET.parse(XML).getroot().findall("item")
        self.assertEqual(len(items), 87)
        ids = copies()
        self.assertEqual(len(set(ids.values())), 87)
        self.assertEqual(list(ids), list(range(40300, 40387)))
        for item in items:
            vals = values(item)
            with self.subTest(id=item.get("id")):
                self.assertEqual(len(vals), len(item.findall("set")))
                for name in ("is_tradable", "is_dropable", "is_sellable", "is_depositable", "is_freightable",
                             "enchant_enabled", "element_enabled"):
                    self.assertEqual(vals.get(name), "false", name)
                self.assertEqual(vals["price"], "0")
                self.assertNotIn("crystal_count", vals)
                self.assertNotIn("change_weaponId", vals)
                self.assertNotIn(int(vals["displayId"]), ids)

    @staticmethod
    def generator():
        spec = importlib.util.spec_from_file_location("starter_kit_items", ROOT / "tools/starter_kit_items.py")
        gen = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(gen)
        return gen

    def test_no_id_collisions(self):
        with tempfile.TemporaryDirectory() as path:
            root = Path(path)
            custom = root / "stats/items/custom"
            custom.mkdir(parents=True)
            (custom / "taken.xml").write_text('<list><item id="40300"/></list>', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "40300.*taken.xml"):
                self.generator().build(root)

    def test_originals(self):
        if not (DATA / "stats/items").is_dir():
            self.skipTest("Нужен датапак High Five")
        self.assertEqual(self.generator().build(DATA), XML.read_text(encoding="utf-8"))
        # Сравнение всего дерева после исключения разрешённых отличий, включая условия, навыки и статы.
        def stats(node):
            for field in list(node.findall("set")):
                if field.get("name") in {"displayId", "price", "for_npc", "crystal_count", "change_weaponId",
                                         "is_tradable", "is_dropable", "is_sellable", "is_depositable", "is_freightable",
                                         "enchant_enabled", "element_enabled"}:
                    node.remove(field)
            del node.attrib["id"]
            return ET.canonicalize(ET.tostring(node), strip_text=True)

        by_id = {int(values(n)["displayId"]): stats(n) for n in ET.parse(XML).getroot().findall("item")}
        for file in (DATA / "stats/items").glob("*.xml"):
            for source in ET.parse(file).getroot().findall("item"):
                num = int(source.get("id"))
                if num in by_id:
                    self.assertEqual(stats(source), by_id.pop(num), num)
        self.assertFalse(by_id)

    def test_delivery_and_shots(self):
        before, after = versions()
        source = plain(JAVA.read_text(encoding="utf-8")).replace("public final class", "final class")
        mapping = ", ".join(f"Map.entry({new}, {old})" for new, old in copies().items())
        h5 = (JAVA.parent / "X10Hunger.java").read_text(encoding="utf-8")
        start = h5.index("for (int shot : member.shots)")
        restore = h5[start:h5.index("\n\t\t\t\t}", start) + 6]
        patch = "\n".join(line[1:] for line in PATCH.read_text(encoding="utf-8").splitlines()
                          if line.startswith((" ", "+")) and not line.startswith("+++"))

        def group(*sigs):
            return "".join(method(patch, sig) for sig in sigs)

        sets = group("public boolean containAll(int", "public boolean containShield(int")
        lookup = group("public ArmorSet getSet", "public boolean isArmorSet")
        shortcuts = group("public void deleteShortcut(", "private void deleteShortcut(", "public void deleteShortcutByObjectId(")
        shortcuts = re.sub(r"org\.l2jmobius\.gameserver\.managers\.(world\.)?", "", shortcuts)
        world = (WORLD.replace("COPIES", mapping).replace("/*SETS*/", sets).replace("/*LOOKUP*/", lookup)
                 .replace("/*SHORTCUTS*/", shortcuts).replace("/*RESTORE*/", restore))
        world += source + kits(before, True) + kits(after)
        run_java(self, "Check", world)
        for old, broken in (("StarterKitItems.copyOf(good[0])", "good[0]"),
                            ("training.getCount() >= need", "training.getCount() > need"),
                            (" || template.isTradeable()", ""),
                            ("StarterKitItems.original(legs)", "legs"),
                            ("!itemRemoved || !StarterKitItems.hasOtherShot", "true || !StarterKitItems.hasOtherShot"),
                            ("StarterKitItems.shot(player, shot)", "player.getInventory().getItemByItemId(shot)")):
            self.assertEqual(world.count(old), 1)
            with self.subTest(old=old), self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                run_java(self, "Check", world.replace(old, broken))


WORLD = r"""
import java.util.*;

class Check {
    static final Map<Integer, Integer> original = Map.ofEntries(COPIES);
    static final int[] levels = { 1, 20, 40 };
    public static void main(String[] args) {
        Set<Integer> seen = new HashSet<>();
        for (int id : new int[]{0, 1, 2, 3, 53, 7, 9, 47, 123, 124, 130, 10}) {
            for (int g = 0; g < 3; g++) {
                for (String armor : List.of("light", "heavy", "robe")) {
                    Player p = new Player(id, levels[g]);
                    var old = OldKits.goods(p, g, armor);
                    var now = L2HubKits.goods(p, g, armor);
                    if (old == null) {
                        assert now == null && L2HubKits.take(p, g, armor) != null;
                        continue;
                    }
                    assert now.size() == old.size();
                    int weapon = old.getFirst()[0];
                    p.addItem(ItemProcessType.REWARD, weapon, 1, p, true);
                    assert L2HubKits.take(p, g, armor) == null;
                    assert p.vars.flags.contains("L2HubKit_" + new String[]{"ng","d","c"}[g]);
                    for (int i = 0; i < now.size(); i++) {
                        int item = now.get(i)[0];
                        assert original.containsKey(item) && original.get(item) == old.get(i)[0];
                        assert StarterKitItems.original(item) == old.get(i)[0] && item != old.get(i)[0];
                        assert now.get(i)[1] == old.get(i)[1] && p.bag.added.get(i + 1) == item;
                        seen.add(item);
                    }
                    assert p.bag.items.get(weapon).count == 1;
                    assert L2HubKits.take(p, g, armor) != null;
                    assert p.bag.added.size() == now.size() + 1;
                }
                Player p = new Player(id, levels[g]);
                assert L2HubKits.offerBox(p) && !L2HubKits.offerBox(p);
                Item box = p.bag.items.get((p.isMageClass() ? 9130 : 8966) + g);
                p.bag.room = false;
                assert !L2HubKits.openBox(p, box) && p.bag.items.size() == 1;
                p.bag.room = true;
                assert L2HubKits.openBox(p, box) && !p.bag.items.containsKey(box.id);
                assert L2HubKits.take(p, g, "light") != null;
                assert original.keySet().containsAll(p.bag.items.keySet());
                assert p.bag.added.size() == L2HubKits.goods(p, g, L2HubKits.armor(p)).size() + 1;
            }
        }
        assert seen.equals(original.keySet());
        Player p = new Player(0, 19);
        assert L2HubKits.take(p, 1, "heavy") != null && p.vars.flags.isEmpty();
        for (int error = 1; error <= 7; error++) {
            ItemData.problem = error;
            assert L2HubKits.take(p, 0, "heavy") != null;
            assert p.vars.flags.isEmpty() && p.bag.items.isEmpty();
        }
        ItemData.problem = 0;
        assert L2HubKits.offerBox(p) && L2HubKits.take(p, 0, "heavy") == null;
        int n = p.bag.added.size();
        assert L2HubKits.openBox(p, p.bag.items.get(8966)) && p.bag.added.size() == n;
        for (int id : new int[]{1835,1463,1464,3947,3948,3949,1465,6645}) {
            p = new Player(0, 40);
            assert StarterKitItems.shot(p, id) == null;
            Item normal = new Item(id, 1000);
            p.bag.items.put(id, normal);
            assert StarterKitItems.shot(p, id) == normal;
            if (id == 1465 || id == 6645) continue;
            int copy = StarterKitItems.copyOf(id);
            assert StarterKitItems.shotId(copy) == id && StarterKitItems.shotId(id) == id;
            Item training = new Item(copy, id >= 3947 ? 3 : 2);
            p.bag.items.put(copy, training);
            assert StarterKitItems.shot(p, id) == training;
            training.count--;
            assert StarterKitItems.shot(p, id) == normal;
            Shortcuts sc = new Shortcuts(p, copy);
            p.addAutoSoulShot(id);
            sc.deleteShortcutByObjectId(copy);
            assert p.active.contains(id);
            sc = new Shortcuts(p, copy);
            sc.deleteShortcut(0, 0);
            assert p.active.isEmpty();
            p.bag.items.remove(id);
            assert StarterKitItems.shot(p, id) == training;
            p.restore(p, new Member(Set.of(id, 6646)));
            assert p.active.equals(Set.of(id));
            new Shortcuts(p, copy).deleteShortcutByObjectId(copy);
            assert p.active.isEmpty();
        }
        ArmorSetData sets = new ArmorSetData();
        var set = sets.getSet(352);
        for (int mask=0; mask<16; mask++) {
            int c = (mask & 1) == 0 ? 352 : StarterKitItems.copyOf(352);
            int l = (mask & 2) == 0 ? 2378 : StarterKitItems.copyOf(2378);
            int h = (mask & 4) == 0 ? 2411 : StarterKitItems.copyOf(2411);
            int s = (mask & 8) == 0 ? 2493 : StarterKitItems.copyOf(2493);
            assert sets.isArmorSet(c) && sets.getSet(c) == set;
            assert set.containAll(c, l, h, 0, 0) && set.containShield(s);
            assert !set.containAll(c, 0, h, 0, 0) && !set.containShield(2497);
        }
        assert StarterKitItems.shotId(40306) == 40306;
        assert StarterKitItems.original(40299) == 40299 && StarterKitItems.original(40387) == 40387;
    }
}
class ArmorSetData {
    final ArmorSet[] _armorSets = new ArmorSet[400];
    ArmorSetData() { _armorSets[352] = new ArmorSet(); }
    /*LOOKUP*/
}
class ArmorSet {
    int _chestId = 352;
    Set<Integer> _legs = Set.of(2378), _head = Set.of(2411), _gloves = Set.of(), _feet = Set.of(), _shield = Set.of(2493);
    /*SETS*/
}
enum EtcItemType { SHOT }
enum ShortcutType { ITEM }
record Shortcut(int getId) {
    int getSlot() { return 0; }
    int getPage() { return 0; }
    ShortcutType getType() { return ShortcutType.ITEM; }
}
class Shortcuts {
    Player _owner;
    int MAX_SHORTCUTS_PER_BAR = 12;
    Map<Integer, Shortcut> _shortcuts = new HashMap<>();
    Shortcuts(Player p, int id) { _owner = p; _shortcuts.put(0, new Shortcut(id)); }
    void deleteShortcutFromDb(Shortcut sc) {}
    /*SHORTCUTS*/
}
class X10World { static void refreshAutoPlayGlow(Player p) {} }
class ShortcutStateSync { static void send(Player p) {} }
record ExAutoSoulShot(int item, int type) {}
class Member {
    Set<Integer> shots;
    Member(Set<Integer> shots) { this.shots = shots; }
}
enum ActionType { SPIRITSHOT, SOULSHOT }
enum ItemProcessType { REWARD, FEE }
record ItemTemplate(int id) {
    int getDisplayId() { return ItemData.problem == 2 ? 0 : Check.original.getOrDefault(id, id); }
    boolean isSellable() { return ItemData.problem == 3; }
    boolean isTradeable() { return ItemData.problem == 4; }
    boolean isDropable() { return ItemData.problem == 5; }
    boolean isCrystallizable() { return ItemData.problem == 6; }
    boolean isEnchantable() { return ItemData.problem == 7; }
    int getWeight() { return 1; }
    ActionType getDefaultAction() { return id >= 40303 ? ActionType.SPIRITSHOT : ActionType.SOULSHOT; }
}
class ItemData {
    static int problem;
    static ItemData getInstance() { return new ItemData(); }
    ItemTemplate getTemplate(int id) { return problem == 1 ? null : new ItemTemplate(id); }
}
class Item {
    int id, count;
    Item(int id, int n) { this.id = id; count = n; }
    int getId() { return id; }
    int getObjectId() { return id; }
    long getCount() { return count; }
    EtcItemType getItemType() { return EtcItemType.SHOT; }
    ItemTemplate getTemplate() { return new ItemTemplate(id); }
}
class Bag {
    boolean room = true;
    Map<Integer, Item> items = new HashMap<>();
    List<Integer> added = new ArrayList<>();
    boolean validateCapacity(int n) { return room; }
    boolean validateWeight(long n) { return room; }
    Item getItemByObjectId(int id) { return items.get(id); }
    Item getItemByItemId(int id) { return items.get(id); }
}
class Weapon {
    int getSoulShotCount() { return 2; }
    int getSpiritShotCount() { return 3; }
}
class PlayerVariables {
    Set<String> flags = new HashSet<>();
    void set(String key, boolean value) { assert value; flags.add(key); }
    boolean getBoolean(String key, boolean fallback) { return flags.contains(key); }
    void storeMe() {}
}
class Player {
    Bag bag = new Bag();
    Set<Integer> active = new HashSet<>();
    void addAutoSoulShot(int id) { active.add(id); }
    boolean removeAutoSoulShot(int id) { return active.remove(id); }
    void sendPacket(ExAutoSoulShot p) { assert p.item() < 40300; }
    void restore(Player player, Member member) { /*RESTORE*/ }
    PlayerVariables vars = new PlayerVariables();
    int id, level;
    Player(int id, int level) { this.id = id; this.level = level; }
    int getId() { return id; }
    Player getPlayerClass() { return this; }
    boolean isMageClass() { return id == 10; }
    int getLevel() { return level; }
    Bag getInventory() { return bag; }
    Weapon getActiveWeaponItem() { return new Weapon(); }
    PlayerVariables getVariables() { return vars; }
    void sendMessage(String msg) {}
    void addItem(ItemProcessType type, int id, int n, Player p, boolean msg) {
        bag.added.add(id);
        bag.items.computeIfAbsent(id, key -> new Item(id, 0)).count += n;
    }
    boolean destroyItem(ItemProcessType type, int id, int n, Player p, boolean msg) {
        return bag.items.remove(id) != null;
    }
}
class L2HubBoard {
    static String tr(String message) { return message; }
}
"""


if __name__ == "__main__":
    unittest.main()
