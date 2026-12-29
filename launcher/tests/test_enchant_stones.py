# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Камень помогает заточить на +4…+9, у цельной брони на +5…+9. Правила свитков не меняются."""
import os
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

from l2hub.patching import parse_patch
from tests.test_party_roles import ROOT, run_java

CHRONICLES = ("ct26_highfive", "epilogue")
PATCH = "0808-enchant-support-level.patch"
JAVA = Path("java/org/l2jmobius/gameserver")
SUPPORT = JAVA / "entity/item/enchant/EnchantSupportItem.java"
STONES = set(range(12362, 12372)) | set(range(14702, 14712))


def changes(cid):
    return (ROOT / "patches" / cid / PATCH).read_bytes()


def source():
    additions = [s[1:] for s in changes(CHRONICLES[0]).decode().splitlines()
                 if s.startswith("+") and not s.startswith(("+++", "+import "))]
    return MODEL.replace("// VALID", "\n".join(additions))


class EnchantStones(unittest.TestCase):
    def test_only_support(self):
        self.assertEqual(*map(changes, CHRONICLES))
        part, = parse_patch(changes(CHRONICLES[0]))
        self.assertEqual((part.old, part.new), (SUPPORT.as_posix(), SUPPORT.as_posix()))
        self.assertIn("super.isValid(itemToEnchant, supportItem)", source())
        self.assertNotIn("getMaxEnchantLevel", source())
        self.assertFalse((ROOT / "patches/interlude" / PATCH).exists())

    def test_current_levels(self):
        run_java(self, "StoneCheck", source())

    def test_datapack_and_packets(self):
        """Обе проверки до расхода вещей. В исходниках хроники граница 9 и общий запрет благословенных."""
        servers = Path(os.environ.get("L2HUB_TEST_SERVERS") or ROOT / "servers")
        checked = 0
        for cid in CHRONICLES:
            for tree in (servers / cid).glob("L2J_Mobius*"):
                if not (tree / SUPPORT).is_file():
                    continue
                with self.subTest(cid=cid):
                    rows = ET.parse(tree / "dist/game/data/EnchantItemData.xml").findall("support")
                    self.assertEqual({int(row.get("id")): int(row.get("maxEnchant")) for row in rows if int(row.get("id")) in STONES},
                                     dict.fromkeys(STONES, 9))
                    classes = tree / SUPPORT.parent
                    base = (classes / "AbstractEnchantItem.java").read_text(encoding="utf-8")
                    self.assertIn("itemToEnchant.getEnchantLevel() >= _maxEnchantLevel", base)
                    scroll = (classes / "EnchantScroll.java").read_text(encoding="utf-8")
                    self.assertRegex(scroll, r"if \(supportItem != null\)\s*\{\s*if \(_isBlessed\)\s*\{\s*return false;")
                    self.assertIn("!supportItem.isValid(itemToEnchant, supportItem)", scroll)
                    self.assertIn("!isValid(enchantItem, supportItem)", scroll)
                    packets = tree / JAVA / "network/clientpackets"
                    for name, action in (("RequestExTryToPutEnchantSupportItem", "setActiveEnchantSupportItemId(support.getObjectId())"),
                                         ("RequestEnchantItem", "getInventory().destroyItem(")):
                        code = (packets / (name + ".java")).read_text(encoding="utf-8")
                        self.assertLess(code.index("!scrollTemplate.isValid(item, supportTemplate)"), code.index(action))
                    checked += 1
        if not checked:
            self.skipTest("Нужны исходники High Five или Epilogue в L2HUB_TEST_SERVERS")


MODEL = """
class StoneCheck {
    public static void main(String[] args) {
        var stone = new EnchantSupportItem();
        var scroll = new AbstractEnchantItem(16);
        assert !stone.isValid(null, stone);
        for (BodyPart part : BodyPart.values()) {
            for (int current : new int[]{0, 2, 3, 4, 5, 8, 9, 10, 15, 16}) {
                var item = new Item(part, current, true);
                boolean fits = current >= (part == BodyPart.FULL_ARMOR ? 4 : 3) && current <= 8;
                assert stone.isValid(item, stone) == fits : part + " +" + current;
                assert scroll.isValid(item, stone) == (current < 16);
                assert !stone.isValid(new Item(part, current, false), stone);
            }
        }
    }
}
enum BodyPart { RHAND, CHEST, FULL_ARMOR, NECK }
record Item(BodyPart part, int level, boolean valid) {
    Item getTemplate() { return this; }
    BodyPart getBodyPart() { return part; }
    int getEnchantLevel() { return level; }
}
class AbstractEnchantItem {
    final int limit;
    AbstractEnchantItem(int max) { limit = max; }
    public boolean isValid(Item item, EnchantSupportItem stone) {
        return item != null && item.valid() && item.level() < limit;
    }
}
class EnchantSupportItem extends AbstractEnchantItem {
    EnchantSupportItem() { super(9); }
    // VALID
}
"""


if __name__ == "__main__":
    unittest.main()
