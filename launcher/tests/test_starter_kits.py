# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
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
UPDATE = PATCHES / "0804-starter-displays.patch"
STOCK = JAVA.parent.parent / "phantom/PhantomShotStock.java"
DATA = SERVERS / "ct26_highfive/server/game/data"


def versions():
    """L2HubKits создан патчем. Сборка сервера для проверки выдачи не нужна."""
    data = None
    for patch in sorted(PATCHES.glob("*.patch")):
        if patch.name > UPDATE.name:
            break
        raw = patch.read_bytes()
        if b"/L2HubKits.java" not in raw:
            continue
        for part in parse_patch(raw):
            if part.path.endswith("/L2HubKits.java"):
                if patch == PATCH:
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

        originals = self.generator().numbers()
        by_id = {originals[int(n.get("id"))]: stats(n) for n in ET.parse(XML).getroot().findall("item")}
        for file in (DATA / "stats/items").glob("*.xml"):
            for source in ET.parse(file).getroot().findall("item"):
                num = int(source.get("id"))
                if num in by_id:
                    self.assertEqual(stats(source), by_id.pop(num), num)
        self.assertFalse(by_id)

    def test_displays(self):
        # Сверенные с обеими системами клиента пары. Без пары у одной части не меняем весь комплект.
        chosen = (
            21845, 21846, 21847, 21851, 21852, 21853, 17, 1341, 1342, 9633, 9634,
            68, 11733, 11853, 5284, 11736, 11843, 11719, 11846,
            87, 11727, 11856, 16, 11725, 11858, 219, 11726, 11863,
            273, 11728, 11857, 257, 11730, 11839, 177, 11737, 11855,
            11734, 11849, 11724, 11854, 11735, 11844,
            625, 12063, 12143, 909, 846, 878, 12324, 12325, 12323, 919, 857, 888,
            26, 34, 1148, 51, 39, 12059, 12060, 12064, 12061, 12062, 12144, 12145, 12141, 12142,
            27, 33, 12054, 12052, 12053, 12055, 12135, 12136, 12134,
            1102, 1105, 12057, 12058, 12065, 442, 473, 2463, 603,
        )
        self.assertEqual(copies(), dict(enumerate(chosen, 40300)))
        self.assertEqual(self.generator().numbers("DISPLAY"), copies())
        self.assertEqual(sum(v != copies()[k] for k, v in self.generator().numbers().items()), 54)
        first = ET.fromstring('<item id="1" type="Armor"><set name="icon" val="a"/><stats><stat type="pDef">40</stat></stats></item>')
        second = ET.fromstring('<item id="2" name="Common Item - A" type="Armor"><set name="icon" val="a"/>'
                               '<stats><stat type="pDef">41</stat></stats></item>')
        with self.assertRaisesRegex(ValueError, "1 .*2"):
            self.generator().check_pair(first, second)

    def test_delivery_and_shots(self):
        before, after = versions()
        source = plain(JAVA.read_text(encoding="utf-8")).replace("public final class", "final class")
        source += plain(STOCK.read_text(encoding="utf-8")).replace("public final class", "final class")

        def mapping(table):
            return ", ".join(f"Map.entry({new}, {old})" for new, old in table.items())

        h5 = (JAVA.parent / "X10Hunger.java").read_text(encoding="utf-8")
        start = h5.index("for (int shot : member.shots)")
        restore = h5[start:h5.index("\n\t\t\t\t}", start) + 6]
        patch = "\n".join(line[1:] for line in PATCH.read_text(encoding="utf-8").splitlines()
                          if line.startswith((" ", "+")) and not line.startswith("+++"))

        def group(*sigs):
            return "".join(method(patch, sig) for sig in sigs)

        sets = group("public boolean containAll(int", "public boolean containShield(int")
        lookup = group("public ArmorSet getSet", "public boolean isArmorSet")
        patch = "\n".join(line[1:] for line in UPDATE.read_text(encoding="utf-8").splitlines()
                          if line.startswith((" ", "+")) and not line.startswith("+++"))
        shortcuts = group("public void deleteShortcut(", "public void deleteShortcutByObjectId(")
        restore = restore.replace("org.l2jmobius.gameserver.managers.phantom.", "")
        shortcuts = re.sub(r"org\.l2jmobius\.gameserver\.managers\.(world\.)?", "", shortcuts)
        world = (WORLD.replace("COPIES", mapping(self.generator().numbers())).replace("SHOWN", mapping(copies()))
                 .replace("/*SETS*/", sets).replace("/*LOOKUP*/", lookup)
                 .replace("/*SHORTCUTS*/", shortcuts).replace("/*RESTORE*/", restore))
        world += source + kits(before, True) + kits(after)
        run_java(self, "Check", world)
        for old, broken in (("StarterKitItems.copyOf(good[0])", "good[0]"),
                            ("free(player, training) >= need", "free(player, training) > need"),
                            ("template.getDisplayId() != StarterKitItems.display", "template.getDisplayId() != StarterKitItems.original"),
                            (" || template.isTradeable()", ""),
                            ("StarterKitItems.original(legs)", "legs"),
                            ("next.getObjectId(), shortcut.getLevel()", "objectId, shortcut.getLevel()"),
                            ("PhantomShotStock.restoreId(player, shot)", "shot"),
                            ("player.sendPacket(new ExAutoSoulShot(old, 0))", "player.sendPacket(new ExAutoSoulShot(old, 1))")):
            self.assertEqual(world.count(old), 1)
            with self.subTest(old=old), self.assertRaisesRegex(AssertionError, "java.lang.AssertionError"):
                run_java(self, "Check", world.replace(old, broken))


WORLD = r"""
import java.util.*;

class Check {
    static final Map<Integer, Integer> original = Map.ofEntries(COPIES);
    static final Map<Integer, Integer> display = Map.ofEntries(SHOWN);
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
        int[] visible = {21845,21846,21847,21851,21852,21853};
        int allBits = 0;
        for (int id : new int[]{1835,1463,1464,3947,3948,3949}) {
            int copy = StarterKitItems.copyOf(id), shown = visible[copy - 40300];
            assert StarterKitItems.otherShot(copy) == id && StarterKitItems.otherShot(id) == copy;
            assert StarterKitItems.display(copy) == shown && StarterKitItems.otherShot(shown) == 0;
            int need = id >= 3947 ? 3 : 2;
            allBits |= StarterKitItems.shotBit(id) | StarterKitItems.shotBit(copy);
            p = new Player(0, 40);
            Item normal = new Item(id, 1000), training = new Item(copy, need);
            p.bag.items.put(id, normal);
            assert PhantomShotStock.extra(p, id) == 0 && PhantomShotStock.prefer(p, id) == id;
            assert PhantomShotStock.request(p, shown, true) == shown;
            p.bag.items.put(copy, training);
            assert PhantomShotStock.request(p, shown, true) == copy;
            assert PhantomShotStock.request(p, id, true) == id && PhantomShotStock.request(p, copy, false) == copy;
            assert PhantomShotStock.extra(p, id) == need && PhantomShotStock.extra(p, copy) == 0;
            assert PhantomShotStock.prefer(p, id) == copy;
            p.addAutoSoulShot(id);
            assert PhantomShotStock.active(p, id) == normal;
            p.addAutoSoulShot(copy);
            assert PhantomShotStock.active(p, id) == training && PhantomShotStock.active(p, copy) == training;
            PhantomShotStock.remember(p, copy);
            assert p.vars.mask == (StarterKitItems.shotBit(id) | StarterKitItems.shotBit(copy));
            p.active.clear();
            PhantomShotStock.restore(p);
            assert p.active.equals(Set.of(id, copy));
            p.driven = true;
            p.removeAutoSoulShot(copy);
            PhantomShotStock.remember(p, id);
            p.driven = false;
            p.pilot = true;
            PhantomShotStock.remember(p, id);
            p.pilot = false;
            PhantomShotStock.restore(p);
            assert p.active.equals(Set.of(id, copy));
            p.protectedId = copy;
            assert PhantomShotStock.extra(p, id) == 0 && PhantomShotStock.prefer(p, id) == id;
            assert PhantomShotStock.active(p, id) == normal;
            p.protectedId = 0;
            training.count--;
            p.weapon.grade = 1;
            assert PhantomShotStock.active(p, copy) == training && p.packets.isEmpty();
            p.weapon.grade = 0;
            assert PhantomShotStock.active(p, copy) == normal;
            assert p.active.equals(Set.of(id)) && p.packets.equals(List.of(shown + ":0", id + ":1"));
            assert p.vars.mask == StarterKitItems.shotBit(id);
            p.packets.clear();
            training.count = 50;
            Shortcuts sc = new Shortcuts(p, id);
            sc._shortcuts.put(13, new Shortcut(1, 1, ShortcutType.ITEM, id, 4, 2));
            sc.deleteShortcutByObjectId(id);
            assert sc._shortcuts.get(0).getId() == copy && sc._shortcuts.get(13).getId() == copy;
            assert sc._shortcuts.get(13).getCharacterType() == 2 && sc._shortcuts.get(13).getLevel() == 4;
            assert p.active.equals(Set.of(copy)) && p.packets.equals(List.of(id + ":0", shown + ":1"));
            p.bag.items.remove(id);
            p.active.clear();
            PhantomShotStock.restore(p);
            assert p.active.equals(Set.of(copy));
            sc.deleteShortcut(0, 0);
            assert p.active.isEmpty() && p.vars.mask == 0;
            p.restore(p, new Member(Set.of(id, 6646)));
            assert p.active.equals(Set.of(copy));
            p.bag.items.put(id, normal);
            p.packets.clear();
            sc._shortcuts.clear();
            sc.deleteShortcutByObjectId(copy);
            assert p.active.equals(Set.of(id)) && p.packets.equals(List.of(shown + ":0", id + ":1"));
            p.bag.items.remove(copy);
            p.bag.items.put(shown, new Item(shown, 1));
            assert PhantomShotStock.request(p, shown, true) == shown && PhantomShotStock.restoreId(p, copy) == id;
            assert PhantomShotStock.prefer(p, id) == id && PhantomShotStock.active(p, id) == normal;
            sc.deleteShortcutByObjectId(id);
            assert p.active.isEmpty() && p.vars.mask == 0;
        }
        assert Integer.bitCount(allBits) == 12 && new HashSet<>(StarterKitItems.savedShots(allBits)).size() == 12;
        for (int other : new int[]{1465, 6645, 0, 40306, 21846, 2509, 5790}) {
            assert StarterKitItems.otherShot(other) == 0;
            assert StarterKitItems.shotBit(other) == 0;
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
        assert StarterKitItems.display(40306) == 17;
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
record Shortcut(int getSlot, int getPage, ShortcutType getType, int getId, int getLevel, int getCharacterType) {
    Shortcut(int id) { this(0, 0, ShortcutType.ITEM, id, 0, 1); }
}
class Shortcuts {
    Player _owner;
    int MAX_SHORTCUTS_PER_BAR = 12;
    Map<Integer, Shortcut> _shortcuts = new HashMap<>();
    Shortcuts(Player p, int id) { _owner = p; _shortcuts.put(0, new Shortcut(id)); }
    void deleteShortcutFromDb(Shortcut sc) {}
    void registerShortcut(Shortcut sc) { _shortcuts.put(sc.getSlot() + sc.getPage() * 12, sc); }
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
    int getDisplayId() { return ItemData.problem == 2 ? 0 : Check.display.getOrDefault(id, id); }
    boolean isSellable() { return ItemData.problem == 3; }
    boolean isTradeable() { return ItemData.problem == 4; }
    boolean isDropable() { return ItemData.problem == 5; }
    boolean isCrystallizable() { return ItemData.problem == 6; }
    boolean isEnchantable() { return ItemData.problem == 7; }
    int getWeight() { return 1; }
    int getCrystalType() { return 0; }
    ActionType getDefaultAction() { return StarterKitItems.original(id) >= 3947 ? ActionType.SPIRITSHOT : ActionType.SOULSHOT; }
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
    boolean canManipulateWithItemId(int id) { return true; }
    Map<Integer, Item> items = new HashMap<>();
    List<Integer> added = new ArrayList<>();
    boolean validateCapacity(int n) { return room; }
    boolean validateWeight(long n) { return room; }
    Item getItemByObjectId(int id) { return items.get(id); }
    Item getItemByItemId(int id) { return items.get(id); }
}
class PhantomPilot { static boolean active(Player p) { return p.pilot; } }
class PhantomAlts { static boolean isDriven(Player p) { return p.driven; } }
class PhantomManager {
    static PhantomManager getInstance() { return new PhantomManager(); }
    boolean isPhantom(Player p) { return false; }
}
class PhantomGuests { static long free(Player p, int id, long n) { return id == p.protectedId ? 0 : n; } }
class Weapon {
    int grade;
    int getCrystalTypePlus() { return grade; }
    int getSoulShotCount() { return 2; }
    int getSpiritShotCount() { return 3; }
}
class PlayerVariables {
    int mask;
    void set(String key, int n) { mask = n; }
    int getInt(String key, int fallback) { return mask; }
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
    List<String> packets = new ArrayList<>();
    boolean driven, pilot;
    int protectedId;
    Set<Integer> getAutoSoulShot() { return active; }
    boolean isOfflinePlay() { return false; }
    void sendPacket(ExAutoSoulShot p) { packets.add(StarterKitItems.display(p.item()) + ":" + p.type()); }
    void restore(Player player, Member member) { /*RESTORE*/ }
    PlayerVariables vars = new PlayerVariables();
    int id, level;
    Player(int id, int level) { this.id = id; this.level = level; }
    int getId() { return id; }
    Player getPlayerClass() { return this; }
    boolean isMageClass() { return id == 10; }
    int getLevel() { return level; }
    Bag getInventory() { return bag; }
    Weapon weapon = new Weapon();
    Weapon getActiveWeaponItem() { return weapon; }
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
