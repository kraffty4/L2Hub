# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Бафный херб автоподбор берёт, когда портить нечего (патч 0751): настоящий код BuffHerbs на модели списка бафов."""
import re
import unittest
from pathlib import Path

try:
    from .test_hunter_market_chat import run_java
except ImportError:
    from test_hunter_market_chat import run_java

ROOT = Path(__file__).resolve().parents[2]
CHRONICLES = ("ct26_highfive", "epilogue", "interlude")


def patch(cid):
    return (ROOT / "patches" / cid / "0751-buff-herbs-when-harmless.patch").read_text(encoding="utf-8")


def herbs(cid):
    """Класс целиком из патча: новый файл — одни добавленные строки."""
    text = patch(cid)
    part = text[text.index("+++ b/java/org/l2jmobius/gameserver/entity/actor/BuffHerbs.java"):]
    lines = [line[1:] for line in part.split("\ndiff --git ")[0].splitlines()[2:] if line.startswith("+")]
    return "\n".join(line for line in lines if not line.startswith(("package ", "import ")))


class BuffHerbsTest(unittest.TestCase):
    def test_rule(self):
        for cid in CHRONICLES:
            with self.subTest(cid):
                run_java(self, MODEL + herbs(cid))

    def test_broken_rule_is_seen(self):
        code = herbs("ct26_highfive")
        for old, new in (("return true;", "place = 0;"), ("place = 0; //", "place = 1; //"), ("places) >", "places) >="), ("!type.isNone() && ", ""), ("if (!info.getSkill().isAbnormalInstant())", "if (info.getSkill().isAbnormalInstant())")):
            self.assertEqual(code.count(old), 1, old)
            with self.subTest(old), self.assertRaises(AssertionError):
                run_java(self, MODEL + code.replace(old, new))

    def test_both_doors_ask(self):
        """Спрашивают и автоподбор с моба, и автобой; проклятое оружие автобой не берёт по-прежнему."""
        for cid in CHRONICLES:
            text = patch(cid)
            self.assertIn("PlayerConfig.AUTO_LOOT_HERBS && !BuffHerbs.leave(player, item.getId())", text, cid)
            self.assertIn("(AutoPlayConfig.IGNORED_AUTO_PICK_ITEMS.contains(item.getId()) && (!PlayerConfig.AUTO_LOOT_HERB_EXCLUDED_IDS.contains(item.getId()) || BuffHerbs.leave(player, item.getId())))", text, cid)
            self.assertFalse(re.search(r"^\+AutoLootHerbExcludedIds", text, re.M), cid)


MODEL = r"""
class Check {
    static final int POWER = 8606, WARRIOR = 8612, OWN = 8156, LIFE = 8600;
    static void is(boolean leave, Player player, int herb, String what) { if (BuffHerbs.leave(player, herb) != leave) throw new AssertionError(what); }
    public static void main(String[] args) {
        PlayerConfig.AUTO_LOOT_HERB_EXCLUDED_IDS.addAll(List.of(POWER, WARRIOR, OWN));
        ItemData.put(POWER, AbnormalType.PA_UP); ItemData.put(WARRIOR, AbnormalType.PA_UP, AbnormalType.ATTACK_TIME_DOWN, AbnormalType.CRITICAL_PROB_UP); ItemData.put(OWN, AbnormalType.NONE); ItemData.put(LIFE, AbnormalType.NONE);
        Player p = new Player();
        is(false, p, POWER, "новичок без бафов берёт"); is(false, p, WARRIOR, "и тройной херб"); is(false, p, LIFE, "жизнь берётся всегда"); is(true, p, 9999, "неизвестное не трогаем") ;
        p.buff(AbnormalType.PA_UP, false);
        is(true, p, POWER, "настоящий Might не прячем"); is(true, p, WARRIOR, "тройной прячет его же"); is(false, p, OWN, "без рода ни с кем не спорит");
        p = new Player(); p.buff(AbnormalType.PA_UP, true);
        is(false, p, POWER, "прежний херб обновляется");
        p.buff(AbnormalType.PA_UP, false);
        is(true, p, POWER, "под хербом спрятан настоящий баф");
        p = new Player(); for (int i = 0; i < 19; i++) p.buff(AbnormalType.NONE, false);
        is(false, p, POWER, "последнее место свободно"); is(false, p, OWN, "бафы без рода не считаются одинаковыми"); is(true, p, WARRIOR, "троим места не хватит");
        p.buff(AbnormalType.NONE, false);
        is(true, p, POWER, "список полон: снял бы самый старый");
        p = new Player(); for (int i = 0; i < 19; i++) p.buff(AbnormalType.NONE, false); p.buff(AbnormalType.PA_UP, true);
        is(false, p, POWER, "полон, но херб сменит такой же");
    }
}
class PlayerConfig { static final Set<Integer> AUTO_LOOT_HERB_EXCLUDED_IDS = new HashSet<>(Set.of(9999)); }
enum AbnormalType { NONE, PA_UP, ATTACK_TIME_DOWN, CRITICAL_PROB_UP; boolean isNone() { return this == NONE; } }
record Skill(AbnormalType type, boolean instant) { AbnormalType getAbnormalType() { return type; } boolean isAbnormalInstant() { return instant; } }
record SkillHolder(Skill skill) { Skill getSkill() { return skill; } }
record BuffInfo(Skill skill) { Skill getSkill() { return skill; } }
record ItemTemplate(SkillHolder[] skills) { SkillHolder[] getSkills() { return skills; } boolean hasExImmediateEffect() { return true; } }
class ItemData {
    static final Map<Integer, ItemTemplate> ALL = new HashMap<>();
    static void put(int id, AbnormalType... types) { ALL.put(id, new ItemTemplate(Arrays.stream(types).map(type -> new SkillHolder(new Skill(type, true))).toArray(SkillHolder[]::new))); }
    static ItemData getInstance() { return new ItemData(); } ItemTemplate getTemplate(int id) { return ALL.get(id); }
}
class EffectList { final List<BuffInfo> all = new ArrayList<>(); List<BuffInfo> getEffects() { return all; } int getBuffCount() { return all.size(); } }
class Stat { int getMaxBuffCount() { return 20; } }
class Player { final EffectList effects = new EffectList(); EffectList getEffectList() { return effects; } Stat getStat() { return new Stat(); } void buff(AbnormalType type, boolean instant) { effects.all.add(new BuffInfo(new Skill(type, instant))); } }
"""

if __name__ == "__main__":
    unittest.main()
