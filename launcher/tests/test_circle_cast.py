# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Удар вокруг себя перед самым кастом: строку карточки сверяют не по случайному мобу круга (`PhantomClassCards.mayCast`)."""
import unittest

try:
    from .test_hunter_market_chat import method, run_java
except ImportError:
    from test_hunter_market_chat import method, run_java


class CircleCastTest(unittest.TestCase):
    def test_circle(self):
        run_java(self, WORLD.replace("/* метод */", method("ClassCards", "private static boolean mayCast(")))


WORLD = r"""
class WorldObject { } class Creature extends WorldObject { } class Monster extends Creature { final int hp; Monster(int hp) { this.hp = hp; } }
class Player extends Creature { WorldObject getTarget() { return this; } }
class Skill { final int id, shape, range; Skill(int id, int shape, int range) { this.id = id; this.shape = shape; this.range = range; } int getId() { return id; } int getCastRange() { return range; } }
class OnCreatureSkillUse { final Player who; final Skill skill; final List<WorldObject> all; OnCreatureSkillUse(Player who, Skill skill, WorldObject... all) { this.who = who; this.skill = skill; this.all = List.of(all); } Creature getCaster() { return who; } Skill getSkill() { return skill; } }
record Line(int id) { boolean is(String s) { return s.equals("pack"); } } class Card { boolean names(int id) { return true; } List<Line> attacks() { return List.of(new Line(492), new Line(48)); } }
class Fight { Card card = new Card(); boolean whole = true; long escapeUntil; boolean otherStrike(int id) { return false; } }
class PhantomCompat { static List<WorldObject> skillTargets(OnCreatureSkillUse e) { return e.all; } }
class Check {
    static final Fight fight = new Fight(); static boolean formOk = true, calm; static boolean enabled() { return true; } static Fight known(Player p) { return fight; } static boolean inForm(Player p, Card c) { return false; }
    /** Строка карточки: моб здоровее половины, а мирных рядом нет. Без моба — только своё HP и стойка. */
    static boolean may(Player p, Skill s, WorldObject t) { return formOk && (!(t instanceof Monster m) || m.hp > 50 && !calm); }
/* метод */
    public static void main(String[] args) {
        final Player buddy = new Player(); final Monster weak = new Monster(30), chosen = new Monster(90);
        assert mayCast(new OnCreatureSkillUse(buddy, new Skill(492, 1, -1), weak, chosen, new Monster(80))) : "круг отменили из-за чужого моба: выбранный здоров, а первый в списке побит";
        assert mayCast(new OnCreatureSkillUse(buddy, new Skill(48, 3, -1), weak, chosen)) : "удар перед собой без дальности — тот же случай";
        // Рядом мирный: не бьёт, кого бы ни взяли из круга. Все побиты — строка не подходит никому.
        calm = true; assert !mayCast(new OnCreatureSkillUse(buddy, new Skill(492, 1, -1), weak, chosen)); calm = false; assert !mayCast(new OnCreatureSkillUse(buddy, new Skill(492, 1, -1), weak, new Monster(20)));
        // По цели — по-прежнему сверяют саму цель.
        assert !mayCast(new OnCreatureSkillUse(buddy, new Skill(5, 0, 40), weak)) && mayCast(new OnCreatureSkillUse(buddy, new Skill(5, 0, 40), chosen)); assert !mayCast(new OnCreatureSkillUse(buddy, new Skill(9, 3, 40), weak, chosen));
        // Своё HP и стойку удар вокруг себя не обходит; пустой круг не роняет.
        formOk = false; assert !mayCast(new OnCreatureSkillUse(buddy, new Skill(492, 1, -1), chosen)); formOk = true; assert mayCast(new OnCreatureSkillUse(buddy, new Skill(492, 1, -1)));
    }
}
"""


if __name__ == "__main__":
    unittest.main()
