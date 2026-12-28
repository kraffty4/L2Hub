# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Подмена лекаря (docs/PHANTOMS.md, 4.224)."""
import re
import unittest

if __package__:
    from .test_hunter_market_chat import method, run_java, source
else:
    from test_hunter_market_chat import method, run_java, source


class StandIn(unittest.TestCase):
    def test_who_heals(self):
        text = source("StandIn")
        code = text[text.index("final class PhantomStandIn"):].replace("final class PhantomStandIn", "static final class PhantomStandIn", 1)
        run_java(self, """import java.util.*;
public class Check{enum Kind{TANK, WARRIOR, POLEARM, DAGGER, ARCHER, MAGE, SUMMONER, HEALER, ELDER, BUFFER, SHAMAN, BARD, DWARF}
""" + code + """
static PhantomStandIn.Near one(int id,Kind k,int level,int mp){return new PhantomStandIn.Near(id,k,level,mp,false,k!=Kind.WARRIOR);}
static void is(int got,int want,String what){if(got!=want)throw new AssertionError(what+": "+got+" вместо "+want);}
static int below(PhantomStandIn.Near me,PhantomStandIn.Near... others){var pack=new ArrayList<>(List.of(others));pack.add(me);return PhantomStandIn.healsBelow(me,pack);}
public static void main(String[] a){var bish=one(1,Kind.HEALER,60,80);var dry=one(1,Kind.HEALER,60,10);var warrior=one(2,Kind.WARRIOR,60,90);var pp=one(3,Kind.BUFFER,45,80);var oldpp=one(3,Kind.BUFFER,60,80);var wc=one(4,Kind.SHAMAN,60,80);var kid=one(5,Kind.MAGE,18,80);var mage=one(6,Kind.MAGE,60,80);var teen=one(7,Kind.MAGE,28,80);
// Лекарь на месте: профет вступает, только когда кто-то совсем плох. Воин и взрослый маг не лечат никогда.
is(below(pp,bish,warrior),40,"профет при бише");is(below(kid,bish),25,"маг-новичок при бише");is(below(teen,bish),0,"маг 28 при бише");is(below(warrior,pp),0,"воин");is(below(mage,warrior),0,"маг 60 один");
// Лекаря нет или он сухой: за него лучший из подмен, остальные помогают.
is(below(pp,warrior),75,"профет за лекаря");is(below(pp,dry,warrior),75,"биш без маны");is(below(oldpp,warrior),65,"профет 60");is(below(kid,warrior),60,"маг-новичок за лекаря");is(below(teen,warrior),40,"маг 28 на худой конец");
is(below(wc,pp),50,"шаман при профете помогает");is(below(wc,oldpp),75,"шаман сильнее старого профета");is(below(oldpp,wc),40,"старый профет помогает шаману");
is(PhantomStandIn.chief(List.of(bish,pp)),0,"есть лекарь");is(PhantomStandIn.chief(List.of(warrior,mage)),0,"подменить некем");is(PhantomStandIn.chief(List.of(new PhantomStandIn.Near(1,Kind.HEALER,60,90,true,true),pp)),3,"биш лежит");
is(PhantomStandIn.chief(List.of(one(9,Kind.BUFFER,45,80),pp)),3,"двое равных — всегда один и тот же");is(PhantomStandIn.chief(List.of(pp,one(9,Kind.BUFFER,45,80))),3,"в любом порядке");
// Живой маг и орк без хила за лекаря не числятся, высохший профет уступает место, но в беде ещё лечит, а пати ждёт его ману.
var living=new PhantomStandIn.Near(1,Kind.MAGE,18,90,false,false);is(PhantomStandIn.chief(List.of(living,kid)),5,"живой не главный");is(below(living,warrior),0,"за живого не решаем");
var dryPp=one(3,Kind.BUFFER,45,10);is(PhantomStandIn.chief(List.of(dryPp,wc)),4,"высохший уступил");is(below(dryPp,warrior),40,"в беде лечит и он");is(PhantomStandIn.awaited(List.of(dryPp,warrior)),3,"пати ждёт его ману");is(PhantomStandIn.awaited(List.of(dry,pp)),0,"лекарь есть — ждут его");
if(!PhantomStandIn.replaces(pp)||PhantomStandIn.replaces(oldpp)||!PhantomStandIn.replaces(wc)||!PhantomStandIn.replaces(kid)||PhantomStandIn.replaces(teen))throw new AssertionError("кто заменяет по-настоящему");}}""")

    def test_where_it_is_asked(self):
        """Лечит раньше бафов и боя, но после своих обидчиков-тактик; лидер-пешка — тоже; ключ общей головы один."""
        act = method("Support", "static boolean act(Player phantom, Player owner")
        self.assertIn("return standIn(phantom, now) || buff(state, phantom, members, now);", act)
        self.assertIn("standInHurt(phantom, members, 50) != null", act)
        think = method("CompanionManager", "private void think(")
        self.assertLess(think.index("PhantomSupport.standIn(phantom, now)"), think.index("lead(companion, phantom, anchor);"))
        self.assertLess(think.index("PhantomSupport.standIn(phantom, now)"), think.index("chooseEnemy(companion, phantom, profession ? owner : anchor)"))
        manager = source("HunterManager")
        self.assertLess(manager.index("PhantomSupport.standInCalls(player)"), manager.index("PhantomSupport.standIn(player, now)"))
        # Каст мага идёт за кастом: спросить надо между ними, а не только на тике решений.
        pace = method("CompanionManager", "private static void paceCasts(")
        self.assertLess(pace.index("PhantomSupport.standIn(phantom, now)"), pace.index("castSkill(phantom, target);"))
        # Профет с 20-го по 39-й ходит клериком: ветку пешки берут по второй профессии.
        self.assertIn("template.getClassId(Math.max(BRANCH_LEVEL, member.getLevel()))", method("PartyRoster", "static Kind kindOf(Player member)"))
        self.assertIn("phantom.isSitting() ? 50 : 100", method("Support", "static boolean standIn("))
        hurt = method("Support", "private static Player standInHurt(")
        for guard in ("PHANTOM_PARTY_MIND", "isInOlympiadMode()", "isInDuel()", "professionTemplate(phantom) != null", "castingOn(other, member)", "canSeeTarget("):
            self.assertIn(guard, hurt)
        # У овера чант навсегда остаётся с 35-го: за лечение он не считается.
        self.assertIn("chant.getMagicLevel() >= (phantom.getLevel() - CHANT_LAG)", source("Support"))
        # Heart of Pa'agrio лечит соклановцев, а не пати.
        self.assertEqual(re.findall(r"private static final int CHANT_OF_LIFE = (\d+);", source("Support")), ["1229"])

    def test_waiting_friend_does_not_keep_the_healer_standing(self):
        needs = method("Support", "private static boolean needsHealer(")
        self.assertIn("!member.isReviveRequested()", needs)
        self.assertIn("usable(phantom, RESURRECTION) != null", needs)
        self.assertIn("needsHealer(", method("Support", "private static boolean stillHurt("))
        # Бард и шаман отдыхают возле своего хозяина, а не возле лидера пати.
        self.assertIn("commanderOf(phantom)", method("Support", "private static boolean calmBuffer("))


if __name__ == "__main__":
    unittest.main()
