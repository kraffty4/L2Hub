# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Карточки классов (docs/CLASSES.md, docs/PHANTOMS.md, раздел 4.251): чем бьют классы до 40-го и призыватели, когда отходят, пьют, лечатся и садятся.

Настоящие PhantomClassCardModel, PhantomClassCards и PhantomMageRetreat с настоящими файлами карточек; мир — от test_fight_tactics."""
import re
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes
try:
    from .test_class_combat import run
    from .test_fight_tactics import CORE, WORLD, body
except ImportError:
    from test_class_combat import run
    from test_fight_tactics import CORE, WORLD, body

ROOT = Path(__file__).resolve().parents[2]
FILE = "dist/game/data/L2HubClassCards.xml"
MODULE = ROOT / "phantoms"


def world(check, data):
    """Мир из test_fight_tactics, чуть шире: уровень, опыт, посадка, свои бафы и лечение."""
    text = WORLD[WORLD.index("enum Intention { ATTACK"):]
    for old, new in (
        ("record PhantomTemplate(Role role) {", "record PhantomTemplate(Role role, List<Integer> classes) { PhantomTemplate(Role role) { this(role, List.of()); } boolean plays(int id) { return classes.contains(id); }"),
        ("static boolean isBow(Player p) { return p.bow; }", "static boolean isBow(Player p) { return p.bow; } static boolean ranged(Player p) { return p.bow || p.mage; }"),
        ("enum AbnormalType { NONE,", "enum AbnormalType { NONE, PA_UP,"),
        ("class Player extends Creature\n{", "class Playable extends Creature { boolean foe; boolean isAutoAttackable(Player p) { return foe; } }\nclass Player extends Playable\n{" + PLAYER),
        ("double getCurrentMp() { return mp; } double getMaxMp() { return 100; } Player getStat() { return this; }", "double getCurrentMp() { return mp; } double maxMp = 100; double getMaxMp() { return maxMp; } Player getStat() { return this; }"),
        ("class Monster extends Creature\n{", "class Monster extends Creature\n{ boolean undead, champion; boolean isUndead() { return undead; } boolean isChampion() { return champion; } boolean isAutoAttackable(Player p) { return true; } boolean spoiled; Creature spoiler; boolean isSpoiled() { return spoiled; } int getSpoilerObjectId() { return spoiler == null ? 0 : spoiler.getObjectId(); }"),
        ("static boolean HUNTER_MAGE_RETREAT, HUNTER_AREA_SKILLS;", "static boolean HUNTER_MAGE_RETREAT, HUNTER_AREA_SKILLS, HUNTER_COMBAT_FIXES, HUNTER_CLASS_CARDS = true;"),
        ("class PhantomHunterOutfit\n{", "class PhantomHunterOutfit\n{ static long count(Player p, int id) { return Math.max(0, p.getInventoryItemCount(id, -1) - p.gift); } static int tuned, rebuilt; static String weaponKind(Player p) { return p.kind; } static void clearMana(Player p) { p.bank = 0; } static void mana(Player p, int id) { p.bank = id; } static boolean strikes(Skill s) { return !Check.OWN.contains(s.id); } static void retune(Player p) { tuned++; } static void rebuild(Player p) { rebuilt++; p.skills.clear(); p.skills.addAll(p.learned.keySet().stream().filter(id -> !Check.OWN.contains(id)).limit(3).toList()); p.actions.clear(); if (!p.mage) p.actions.add(2); PhantomClassCards.setup(p, List.copyOf(p.skills)); } static void syncMelee(Player p) { if (meleeAttacker(p) == null) p.actions.remove(2); } static boolean isCaster(Player p) { return p.mage && (!p.skills.isEmpty() || PhantomClassCards.waits(p)); } static boolean bard(Player p) { return p.bard; } static boolean manaHungry(Player p) { return p.mage || p.bard; }"),
        ("class PhantomCompat\n{", "class PhantomCompat\n{ static int formId(Player p) { return 0; } static Skill formSkill(Player p, int id) { return null; } static void dropForm(Player p) {} static Summon pet(Player p) { return p.pet; } static int autoManaItem(Player p) { return p.bank; } static double shotMana(Player p, double cost) { return p.silent ? 0 : cost; } static List<WorldObject> skillTargets(OnCreatureSkillUse e) { return List.of(e.getTarget()); } static Object buffByAbnormal(Player p, AbnormalType t) { return null; } static Object buffByAbnormal(Monster m, AbnormalType t) { return m.slowed && (t == AbnormalType.SPEED_DOWN) ? m : null; } static boolean weaponFits(Player p, Skill s) { return !p.wrong.contains(s.id); } static Summon servitor(Player p) { return p.servitor; }"),
        ("Player victim; boolean combat,", "boolean slowed; Player victim; boolean combat,"),
        (" boolean isAutoAttackable(Player p) { return false; }", ""),
        ("void resetSkillOrder() { reset++; }", "int index; void resetSkillOrder() { reset++; index = 0; }"),
        ("int getMpConsume(Skill s) { return 8; }", "int getMpConsume(Skill s) { return s.mp - 2; }"),
        ("class Skill\n{", "class Skill\n{ int mp = 10, magicLevel, hpConsume, reuse, charges, item, items; boolean toggle; int lasts = 10; int getAbnormalTime() { return lasts; } int getChargeConsumeCount() { return charges; } int getItemConsumeId() { return item; } int getMagicLevel() { return magicLevel; } int getHpConsume() { return hpConsume; } int getReuseDelay() { return reuse; }"),
        ("return p.mp < 10 ? null : p.learned.get(id);", "return (p.mp < 10) || p.disabled.contains(id) ? null : p.learned.get(id);"),
        ("static Object findObject(int id) { return mobs.stream()", "static Object findObject(int id) { for (Player p : players) { if (p.getObjectId() == id) return p; } return mobs.stream()"),
        ("class WorldObject\n{", "class WorldObject\n{ int getObjectId() { return System.identityHashCode(this); }"),
        ("class Creature extends WorldObject\n{", "class Creature extends WorldObject\n{ int level = 10; int getLevel() { return level; }"),
        ("int getItemConsumeCount() { return 0; }", "int getItemConsumeCount() { return items; }"),
        ("p.casting = p.slow; return true;", "if (s.toggle) p.affected.add(s.id); else p.casting = p.slow; if (s.id == 226) p.sitting = p.relaxed = true; return true;"),
        ("boolean isToggle() { return false; }", "boolean isToggle() { return (id == 226) || toggle; } int getMpConsume() { return 8; } int getMpInitialConsume() { return 2; }"),
    ):
        assert text.count(old) == 1, old
        text = text.replace(old, new)
    return (IMPORTS + check + text + body("PhantomMageRetreat") + body("PhantomClassCardModel") + re.sub(r"(?<![\w.])(Card|Sheet|Buff|Turn|View|Pick|Skills|Toggle)\b", r"PhantomClassCardModel.\1", body("PhantomClassCards")).replace("System.currentTimeMillis()", "Check.now") + REST).replace("/*DATA*/", data.as_posix())


class ClassCardsTest(unittest.TestCase):
    def test_switch(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
                profile = {"id": cid, "type": "mobius"}
                row = {r["id"]: r for r in modes.switches(profile)}["classcards"]
                self.assertTrue(row["available"] and row["value"])
                self.assertEqual(row["keys"], ["HunterClassCards"])
                self.assertEqual([(p["id"], s["title"]) for p in modes.pages(profile) for s in p["subs"] if "classcards" in s.get("ids", [])], [("hunters", "Охота")])

    def test_files(self):
        """Карточка орк-мага есть только у High Five: номера и пороги сверены с ней. На Essence под номером 1147 не вампирик, и карточка мага там своя."""
        for file in (MODULE / "core" / FILE, MODULE / "ess_crow" / FILE):
            text = file.read_text(encoding="utf8")
            cards = re.findall(r'<card [^>]*classes="([\d,]+)"', text)
            classes = [int(c) for card in cards for c in card.split(",")]
            self.assertEqual(len(classes), len(set(classes)), file)
            self.assertNotIn(49, classes)
            self.assertNotIn(50, classes)
            self.assertLessEqual({0, 10, 18, 25, 31, 38, 44, 53, 1, 4, 7, 11, 14, 15, 19, 22, 26, 29, 32, 35, 39, 41, 42, 45, 47, 54, 56, 125, 126}, set(classes))
        self.assertNotIn('id="1147" selfBelow=', (MODULE / "ess_crow" / FILE).read_text(encoding="utf8"))

    def test_orc_mage(self):
        """Орк-мистик и шаман дерутся оружием: садятся позже, чем пьют с моба, огонь — по разу и на лишнюю ману, маны ради отдыха карточка не просит. Кастет получше — с 15-го, дальше дубина."""
        own = (MODULE / "ct26_highfive/dist/game/data/L2HubClassCardsOwn.xml").read_text(encoding="utf8")
        for cls, fire in ((49, 1100), (50, 1107)):
            found = re.findall(rf'\t<card [^>]*classes="{cls}".*?</card>', own, re.S)
            self.assertEqual(len(found), 2, cls)
            staff, card = found
            self.assertIn('weapon="STAFF"', staff.split(">")[0])
            self.assertIn('staff="1"', staff.split(">")[0])
            self.assertNotIn('selfBelow=', staff)
            self.assertNotIn('<toggle id="1001"', staff)
            self.assertNotIn('weapon=', card.split(">")[0])
            head = dict(re.findall(r'(\w+)="([^"]*)"', card.split(">")[0]))
            self.assertEqual((head["spiritshots"], "restMp" in head, "staff" in head), ("1", False, False))
            drain, = re.findall(r'<attack id="1090"[^>]*>', card)
            self.assertGreater(int(re.search(r'selfBelow="(\d+)"', drain)[1]), int(head["restHp"]), "раненый сел бы раньше, чем выпил с моба")
            flame, = re.findall(rf'<attack id="{fire}"[^>]*>', card)
            for word in ('fresh="true"', 'tries="1"', "manaAbove="):
                self.assertIn(word, flame)
            self.assertIn('<toggle id="1001" fight="true"', card)
        text = (MODULE / "ct26_highfive/dist/game/data/L2HubPhantoms.xml").read_text(encoding="utf8")
        orcs = [h for h in re.findall(r'<phantom name="[^"]*" kind="hunter".*?</phantom>', text, re.S) if 'classes="49,' in h]
        self.assertGreater(len(orcs), 60)
        for orc in orcs:
            self.assertEqual(re.findall(r'grade="NONE" minLevel="(\d+)" rhand="(\d+)"', orc), [("1", "2368"), ("15", "255")])
            self.assertRegex(re.search(r'grade="D"[^\n]*', orc)[0], r"<!-- (Heavy Mace|Hand Axe|Scalpel|Work Hammer)\b")
        for cid in ("epilogue", "interlude", "classic_tales", "ess_crow"):
            self.assertNotIn('minLevel="15" rhand="255"', (MODULE / cid / "dist/game/data/L2HubPhantoms.xml").read_text(encoding="utf8"), cid)

    def test_orc_staff(self):
        """Для мага с полным здоровьем за огнём идёт Life Drain. Смена оружия возвращает порог лечения."""
        with tempfile.TemporaryDirectory() as tmp:
            data = Path(tmp) / "data"
            data.mkdir()
            (data / "L2HubClassCards.xml").write_bytes((MODULE / "core" / FILE).read_bytes())
            (data / "L2HubClassCardsOwn.xml").write_bytes((MODULE / "ct26_highfive/dist/game/data/L2HubClassCardsOwn.xml").read_bytes())
            run(world(ORC_STAFF, Path(tmp)))

    def test_spoil_reserve(self):
        """Гном и скавенжер берегут ману на Spoil, как утвердил автор 2026-12-27; Bounty Hunter и Fortune Seeker — нет."""
        def reserve(file):
            cards = re.findall(r'<card ([^>]*)>', (MODULE / file).read_text(encoding="utf8"))
            return {int(c): dict(re.findall(r'(spoil[A-Z]\w+)="(\d+)"', card)) for card in cards for c in re.search(r'classes="([\d,]+)"', card)[1].split(",")}
        approved = {"spoilKeep": "5", "spoilSit": "2", "spoilFull": "8", "spoilWait": "6"}
        for chronicle in ("core", "ess_crow"):
            cards = reserve(f"{chronicle}/{FILE}")
            self.assertEqual([cards[53], cards[54]], [approved, approved], chronicle)
        own = reserve("ct26_highfive/dist/game/data/L2HubClassCardsOwn.xml")
        self.assertEqual([own[55], own[117]], [{}, {}])

    def test_weapon_checked_everywhere(self):
        """Требование к оружию каждая хроника хранит по-своему, а спросить его должна уметь каждая."""
        for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
            text = (MODULE / cid / "java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java").read_text(encoding="utf8")
            self.assertEqual(text.count("static boolean weaponFits(Player player, Skill skill)"), 1, cid)

    def test_archers_start_with_a_bow(self):
        """Лучнику — лук с первого уровня: Power Shot под меч не встаёт, а меч он всё равно сменит в 20."""
        for cid in ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow"):
            text = (MODULE / cid / "dist/game/data/L2HubPhantoms.xml").read_text(encoding="utf8")
            hunters = [h for h in re.findall(r'<phantom name="[^"]*" kind="hunter".*?</phantom>', text, re.S) if re.search(r'grade="D"[^\n]*<!-- [^,\n]*\bBow\b', h)]
            self.assertGreater(len(hunters), 10, cid)
            for hunter in hunters:
                self.assertRegex(re.search(r'grade="NONE"[^\n]*', hunter)[0], r'rhand="13" chest=.*<!-- Short Bow', cid)  # и без щита: он снял бы лук

    def test_first_profession_gear(self):
        """Warrior до 40-го — с мечом, а не с дуалами; будущий профет — с посохом, и заряды у него магические."""
        text = (MODULE / "ct26_highfive/dist/game/data/L2HubPhantoms.xml").read_text(encoding="utf8")
        for classes, weapon, shot in (("0,1,2,88", "SWORD", "1463"), ("10,15,17,98", "BLUNT", "3948")):
            hunters = re.findall(rf'<phantom name="[^"]*" kind="hunter"[^>]*classes="{classes}".*?</phantom>', text, re.S)
            self.assertGreater(len(hunters), 10, classes)
            for hunter in hunters:
                line = re.search(r'<gear grade="D"[^\n]*', hunter)[0]
                self.assertIn(f'shots="{shot}"', line)
                self.assertNotIn("*", line.split("<!--")[1].split(",")[0], f"{weapon}: дуалы")

    def test_behind(self):
        """Спина — задняя четверть: по 45 градусов в каждую сторону. Заходит раньше, чем бьёт: иначе готовый Mortal Blow остановил бы его спереди."""
        attack = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomCompanionManager.java").read_text(encoding="utf8")
        attack = attack[attack.index("\tprivate static void attack(Player phantom, Creature enemy, boolean professionAssist)"):]
        attack = attack[:attack.index("\n\t}")]
        self.assertEqual(attack.count("PhantomFlank.goes("), 1)
        self.assertLess(attack.index("PhantomFlank.goes("), attack.index("castSkill(phantom, target)"))
        flank = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomFlank.java").read_text(encoding="utf8")
        parts = "".join(flank[flank.index(sig):flank.index("\n\t}", flank.index(sig)) + 3] for sig in ("\tstatic boolean behind(int heading", "\tprivate static double radians("))
        run("class Check {" + parts + """
            public static void main(String[] a) {
                assert behind(0, 0, 0, -50, 0) && behind(0, 0, 0, -50, 40) && !behind(0, 0, 0, -40, 50) && !behind(0, 0, 0, 50, 0) && !behind(0, 0, 0, 0, 50);
                assert behind(16384, 100, 100, 100, 50) && !behind(16384, 100, 100, 100, 150) && behind(32768, 0, 0, 50, -10) && behind(49152, 0, 0, 0, 50);
            }}""")

    def test_fight(self):
        run(world(FIGHT, MODULE / "core/dist/game"))

    def test_spoil(self):
        """Чем и кого спойлить, сколько раз пробовать и когда идти к трупу."""
        run(IMPORTS + "import java.util.function.BiPredicate;\n" + body("PhantomSpoil").replace("{", "{" + SPOIL_CHECK, 1).replace("Pick(", "PhantomClassCardModel.Pick(").replace("<Pick", "<PhantomClassCardModel.Pick").replace("(Pick ", "(PhantomClassCardModel.Pick ") + SPOIL)

    def test_servitor_leads(self):
        """Слуга открывает бой, а пока хозяин сидит, сам берёт свободных мобов; лечат его раньше, кристаллы считают по часам."""
        text = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomSummoner.java").read_text(encoding="utf8")
        parts = []
        for sig in ("private static int health(", "private static Skill healing(", "private static boolean pain(", "private static void unpain(", "private static void lead(", "private static Monster spare(",
                    "private static double upkeep(", "static boolean needsCrystals(", "private static boolean hasMana(", "static Map<Integer, Long> crystalNeeds(", "private static boolean support(", "static boolean inParty("):
            begin = text.index("\t" + sig)
            parts.append(text[begin:text.index("\n\t}", begin) + 3])
        parts += re.findall(r"\tprivate static final (?:int|long|double) (?:PAIN_\w+|LEAD_RANGE|UPKEEP_\w+|SERVITOR_HEAL|SERVITOR_RECHARGE|HEAL_BELOW|RECHARGE_BELOW|SUPPORT_GAP|SUPPORT_NOTE_GAP|CRYSTAL_TRIP_MIN|ASSIST_NOTE_GAP) = [^;]+;", text)
        parts += re.findall(r"\tstatic final int (?:CRYSTAL_STOCK|CUBIC_STOCK) = \d+;", text)
        outfit = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterOutfit.java").read_text(encoding="utf8")
        begin = outfit.index("\tstatic long crystalBudget(")
        run(SERVITOR.replace("/* методы */", "\n".join(parts)).replace("/* бюджет */", outfit[begin:outfit.index("\n\t}", begin) + 3]))

    def test_hunter_tick(self):
        """Кто зовёт карточки из такта охотника: после каждого такта — сверка, охота ли это была; слугу ведут и в чужой пати, раньше тактики."""
        manager = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java").read_text(encoding="utf8")
        self.assertEqual(manager.count("think(hunter, player, now);"), manager.count("think(hunter, player, now);\n\t\t\t\tPhantomClassCards.settle(player, now);") + manager.count("think(hunter, player, now);\n\t\t\tPhantomClassCards.settle(player, now);"))
        party = manager[manager.index("\t\t\tcase PARTY:\n"):]
        party = party[:party.index("\t\t\tcase RECRUIT:")]
        self.assertLess(party.index("PhantomSummoner.tick(player, now)"), party.index("PhantomTactics.tick(player, hunter.template, now)"))
        self.assertIn("if (PhantomSummoner.inParty(player) && ", party)
        olympiad = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterOutfit.java").read_text(encoding="utf8")
        olympiad = olympiad[olympiad.index("static void olympiadSetup("):]
        self.assertLess(olympiad.index("PhantomClassCards.release(player);"), olympiad.index("getAutoSkills()"))

    def test_undead_is_a_wish(self):
        """Лекарю милее нежить, но заняты все такие места — идёт на свободное обычное своего уровня, а не к толпе и не к мобам старше себя."""
        manager = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java").read_text(encoding="utf8")
        cards = (MODULE / "core/java/org/l2jmobius/gameserver/managers/phantom/PhantomClassCards.java").read_text(encoding="utf8")
        begin = manager.index("\t\t\tfinal List<HuntSpot> near = affordable(player, fitting);")
        choice = manager[begin:manager.index("return HuntSpotData.choose(player, choice);", begin) + len("return HuntSpotData.choose(player, choice);")]
        begin = cards.index("\tstatic List<HuntSpot> places(")
        run(PLACES.replace("/* выбор */", choice).replace("/* карточка */", cards[begin:cards.index("\n\t}", begin) + 3].replace("Card card", "Player card").replace("card(player)", "player")))

    def test_essence(self):
        run(world(ESSENCE, MODULE / "ess_crow/dist/game"))


PLACES = r"""
import java.util.*;
import java.util.function.*;
class HuntSpot { final int level; final double undead; final int crowd; HuntSpot(int level, double undead, int crowd) { this.level = level; this.undead = undead; this.crowd = crowd; } }
class HuntSpotData { static HuntSpot choose(Player p, List<HuntSpot> from) { PhantomScarcity.last = from; return from.get(0); } }
class Player { int undead; boolean party; boolean isInParty() { return party; } int value(String key, int usual) { return undead; } }
class PhantomHuntersConfig { static final int HUNTERS_PER_SPOT = 2; }
class PhantomSpotWeights { record Weight(double undead) {} static Weight of(HuntSpot s) { return new Weight(s.undead); } }
class PhantomScarcity { static List<HuntSpot> asked, last; static HuntSpot choose(Player p, List<HuntSpot> from, ToIntFunction<HuntSpot> crowd) { asked = from; return null; } }
class PhantomRegulars { static boolean enabled() { return true; } static HuntSpot choose(Player p, List<HuntSpot> from, ToIntFunction<HuntSpot> crowd) { return null; } }
class PhantomClassCards
{
/* карточка */
}
class Check
{
	static List<HuntSpot> affordable(Player p, List<HuntSpot> spots) { return spots; }
	static HuntSpot pick(Player player, boolean skipHomes, List<List<HuntSpot>> byTolerance)
	{
		final ToIntFunction<HuntSpot> crowd = spot -> spot.crowd;
		for (List<HuntSpot> fitting : byTolerance)
		{
/* выбор */
		}
		return null;
	}

	public static void main(String[] args)
	{
		final HuntSpot grave = new HuntSpot(25, 0.9, 0), full = new HuntSpot(25, 0.9, 2), field = new HuntSpot(25, 0, 1), far = new HuntSpot(28, 0.9, 0), packed = new HuntSpot(25, 0, 3);
		final Player healer = new Player(), warrior = new Player(); healer.undead = 50;
		assert pick(healer, true, List.of(List.of(field, grave))) == grave;
		assert pick(healer, true, List.of(List.of(full, field), List.of(far))) == field : "к толпе или к мобам старше себя, а рядом свободно";
		assert pick(healer, false, List.of(List.of(packed, full))) == full : "занято всё — тогда уж к нежити";
		assert pick(healer, true, List.of(List.of(full, packed), List.of(far))) == far;
		assert PhantomScarcity.asked.equals(List.of(far)) : PhantomScarcity.asked;
		pick(healer, true, List.of(List.of(field, grave))); assert PhantomScarcity.asked.equals(List.of(grave)) : "сырьё и привычки выбирают из тех же мест";
		assert pick(warrior, true, List.of(List.of(full, field, grave))) == field && PhantomScarcity.last.size() == 2 && PhantomScarcity.asked.size() == 3 : "прочим — как раньше";
	}
}
"""

SPOIL_CHECK = r"""
	public static void main(String[] args)
	{
		// Мастер учит Spoil первого уровня ещё гномом и дальше его не растит: беречь на него ману и садиться ради него незачем.
		final Player p = new Player(10, 1, 10); assert cost(p) == 12; p.level = 20; assert cost(p) == 12 : "мобов до двадцатого ещё берёт"; p.level = 30; assert cost(p) == 0 : "мастер";
		p.know(254, 3, 25); assert cost(p) == 12 : "скавенжер"; p.level = 84; p.know(254, 11, 72); assert cost(p) == 12 : "последний уровень умения — не первый"; PhantomHuntersConfig.HUNTER_SPOIL = false; assert cost(p) == 0; PhantomHuntersConfig.HUNTER_SPOIL = true;
		p.level = 30; p.know(254, 3, 25); final Monster m = new Monster(); assert opens(p, m); m.spoiled = true; assert !opens(p, m); m.spoiled = false; m.hp = 5; assert !opens(p, m) : "почти убит"; m.hp = 100; tried(p, m, 2); assert !opens(p, m) : "дважды не вышло"; TRIES.clear(); m.level = 36; assert !opens(p, m) : "не по зубам"; m.level = 30; p.skills.clear(); assert !opens(p, m);
		// Mobius возрождает того же моба под тем же номером: новая жизнь — новый счёт. И у каждого охотника счёт свой.
		TRIES.clear(); m.level = 30; m.hp = 100; m.spoiled = false; p.level = 30; p.know(254, 3, 25); PhantomHuntersConfig.HUNTER_SPOIL = true; final Player q = new Player(30, 3, 25); q.id = 2; p.target = q.target = m; p.casts = true;
		for (int i = 0; i < 2; i++) { assert tick(p, i); p.casting = false; } assert !tick(p, 3) && !opens(p, m) : "две попытки на жизнь"; assert opens(q, m) : "второй охотник ещё не пробовал";
		m.born = 100000; assert opens(p, m) : "моб возродился, а его уже никто не спойлит"; assert tick(p, 100000); p.casting = false;
		// Не дойти: шесть секунд на месте — бросает. Возродился или вернулся к нему позже — пробует заново.
		p.casts = false; m.born = 200000; assert tick(p, 200000) && tick(p, 204000) && !tick(p, 206000) && !opens(p, m); m.born = 300000; assert tick(p, 300000) : "прошлый неудачный подход";
		m.born = 400000; assert tick(p, 400000) && tick(p, 402000) && tick(p, 460000) : "вернулся через минуту, а счёт старый"; assert tick(p, 464000) && !tick(p, 466000);
		// Гном с карточкой: чем спойлить, решает она. Старшее умение — первым, когда рядом никого лишнего; обычному Spoil мобы старше него на одиннадцать уровней уже не по зубам.
		TRIES.clear(); final Player f = new Player(84, 11, 72); f.know(348, 1, 76); f.know(947, 1, 81).circle = 150; PhantomClassCards.card.put("spoil", "947,348,254"); PhantomClassCards.card.put("massSpoil", "302:3"); PhantomClassCards.card.put("sweep", "444:2,42"); f.know(302, 9, 74).circle = 200; f.know(42, 1, 10); f.know(444, 1, 28).circle = 200;
		final Monster a = new Monster(); a.id = 5; a.level = 85; f.target = a; f.casts = true; World.mobs = List.of(a); PhantomHuntersConfig.HUNTER_SPOIL = true; assert opens(f, a) && tick(f, 0) && (f.cast == 947) : f.cast; f.casting = false; assert cost(f) == 12;
		PhantomAreaSkills.clean = false; tick(f, 1); assert f.cast == 348 : "рядом чужой: " + f.cast; f.casting = false; TRIES.clear(); f.skills.remove(348); f.skills.remove(947); a.level = 83; assert !opens(f, a) : "обычный Spoil по мобу 83-го"; a.level = 82; assert opens(f, a);
		// Трое незаспойленных — одним умением. Свой уже заспойлен, а двое других нет — ещё не пачка.
		final Monster b = new Monster(), d = new Monster(); b.id = 6; d.id = 7; b.mine = d.mine = true; a.mine = true; World.mobs = List.of(a, b, d); PhantomAreaSkills.ours = 3; assert tick(f, 2) && (f.cast == 302) : f.cast; f.casting = false; a.spoiled = true; TRIES.clear(); assert !opens(f, a); a.spoiled = false; PhantomAreaSkills.ours = 0; tick(f, 3); assert f.cast == 254 : "в круге чужой: " + f.cast; f.casting = false;
		// Трупы: двое рядом — разом, один — обычным.
		a.dead = b.dead = true; a.spoiled = b.spoiled = true; f.target = d; assert tick(f, 4) && (f.cast == 444); f.casting = false; b.spoiled = false; assert tick(f, 5) && (f.cast == 42) && f.auto; f.casting = false; f.casts = false; assert tick(f, 6) && !f.auto : "до трупа ещё идти, а автобой увёл бы к новому мобу";
		// Свип нажат посреди замаха: сервер уже отвечает, что пешка кастует, а сам каст ждёт конца удара.
		f.auto = f.casts = f.swings = true; assert tick(f, 6) && (f.cast == 42) && !f.auto : "замах кончится, и автобой уведёт к живому мобу"; f.casts = f.casting = f.swings = false;
		// Прикован корнем, а труп дальше руки: живой бьёт, ждать труп нельзя.
		f.rooted = true; f.auto = true; f.cast = 0; f.target = d; d.spoiled = true; assert !tick(f, 7) && f.auto && (f.target == d) && (f.cast == 0) : "стоит под ударами и ждёт трупа"; a.near = true; assert tick(f, 8) && (f.cast == 42); d.spoiled = false;
		// Моба добил товарищ, а спойлер уже далеко: в пати идёт к трупу и за километр, но не когда рядом кого-то бьют. Один — только к ближнему.
		f.rooted = f.casting = false; f.target = null; f.cast = 0; a.at = 560; World.mobs = List.of(a, d); assert !tick(f, 9) && (f.cast == 0) : "один за дальним трупом не ходит"; f.party = "пати"; final Player ally = new Player(80, 1, 10); ally.party = f.party;
		d.fights = true; d.victim = ally; assert !tick(f, 9) : "бросил товарища"; d.victim = f; assert !tick(f, 9) : "ушёл из-под ударов"; d.victim = new WorldObject() { @Override Player asPlayer() { return ally; } }; assert !tick(f, 9) : "бросил слугу товарища"; d.victim = new Player(80, 1, 10); assert tick(f, 9) && (f.cast == 42) && (f.target == a) : "чужой бой не держит";
		f.cast = 0; f.casting = false; d.victim = f; d.at = 600; assert tick(f, 10) && (f.cast == 42); f.cast = 0; f.casting = false; d.at = 100; d.fights = false; assert tick(f, 10) && (f.cast == 42) : "моб помнит его и после боя";
		// Повторный выбор внутри Spoil также обязан исключить труп, до которого нельзя пройти на этом этаже.
        assert corpses(f, 1000).contains(a);
        PhantomCatacombHunt.blocked = a;
        assert !corpses(f, 1000).contains(a);
        PhantomCatacombHunt.blocked = null;
        // Труп за углом — не повод стоять, даже если он первый; а не вышел свип (мешок полон) — живому мобу в тот же такт Spoil: удары его ждут.
		f.cast = 0; f.casting = false; f.target = null; a.hidden = true; assert !tick(f, 10) && (f.cast == 0); final Monster seen = new Monster(); seen.id = 9; seen.at = 700; seen.dead = seen.spoiled = true; World.mobs = List.of(a, seen); assert tick(f, 10) && (f.target == seen); a.hidden = false;
		final Monster live = new Monster(); live.id = 10; live.level = 82; TRIES.clear(); f.cast = 0; f.casting = false; f.full = true; f.target = live; World.mobs = List.of(a, live); assert tick(f, 10) && (f.cast == 254) && (f.target == live) : "свип отказан, и Spoil не нажат: " + f.cast; f.full = false; f.target = null; World.mobs = List.of(a, d); TRIES.clear();
		f.cast = 0; f.casting = false; a.at = 1100; assert !tick(f, 11) : "слишком далеко"; a.at = 100; f.party = null;
		PhantomClassCards.card.clear();
	}"""

SPOIL = r"""
class PhantomClassCardModel { record Pick(int id, int least) {} }
class PhantomClassCards { static final Map<String, String> card = new HashMap<>(); static List<PhantomClassCardModel.Pick> picks(Player p, String list, List<PhantomClassCardModel.Pick> usual) { return !card.containsKey(list) ? usual : Arrays.stream(card.get(list).split(",")).map(x -> x.split(":")).map(x -> new PhantomClassCardModel.Pick(Integer.parseInt(x[0]), x.length > 1 ? Integer.parseInt(x[1]) : 0)).toList(); } }
class PhantomAreaSkills { static boolean clean = true; static int ours; static boolean clean(Player p, Monster m, Skill s) { return clean; } static int pack(Player p, Monster m, Skill s) { return ours; } static boolean ours(Player p, Monster m) { return m.mine; } }
class PhantomHuntersConfig { static boolean HUNTER_SPOIL = true; }
class AutoPlayTaskManager { static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); } void stopAutoPlay(Player p) { p.auto = false; } }
class PhantomCompanionManager { static boolean inReach(Player p, Monster m, int range) { return m.near; } static boolean fighting(Monster m) { return m.fights; } } class PhantomHunterOutfit { static WorldObject victimOf(Monster m) { return m.victim; } }
class GeoEngine { static GeoEngine getInstance() { return new GeoEngine(); } boolean canSeeTarget(Player p, Monster m) { return !m.hidden; } }
class Skill { final int id, level, magic; int circle; int getCastRange() { return 20; } Skill(int i, int l, int m) { id = i; level = l; magic = m; } int getId() { return id; } int getLevel() { return level; } int getMagicLevel() { return magic; } int getAffectRange() { return circle; } int getMpConsume() { return 12; } }
class PhantomCatacombHunt { static Monster blocked; static boolean sweepable(Player p, Monster m) { return m != blocked; } }
class WorldObject { Player asPlayer() { return null; } } class World { static List<Monster> mobs = List.of(); static List<Monster> getVisibleObjectsInRange(WorldObject from, Class<?> c, int r) { return mobs.stream().filter(m -> m.at <= r).toList(); } } class PhantomCompat { static boolean weaponFits(Player p, Skill s) { return true; } static boolean useMagic(Player p, Skill s, boolean a, boolean b) { if (p.full && (s.id == 42)) { return false; } p.cast = s.id; p.casting = p.casts; return true; } }
class Monster extends WorldObject { int at = 100; boolean fights, hidden; /** Кого бьёт, моб держит в ИИ, а не в getTarget(). */ WorldObject victim; WorldObject getTarget() { return null; } long born; long getSpawnTime() { return born; } String getName() { return "m"; } int id = 1, level = 30; double hp = 100; boolean spoiled, dead, mine, near; int getObjectId() { return id; } int getLevel() { return level; } boolean isDead() { return dead; } boolean isRaid() { return false; } double getCurrentHp() { return hp; } double getMaxHp() { return 100; } boolean isSpoiled() { return spoiled; } int getSpoilerObjectId() { return spoiled ? 1 : 0; } boolean isSweepActive() { return dead; } }
class Player extends WorldObject { boolean full; Player asPlayer() { return this; } Object party; Object getParty() { return party; } boolean isInParty() { return party != null; } boolean rooted; boolean isMovementDisabled() { return rooted; } boolean auto = true; boolean isAutoPlaying() { return auto; } int id = 1, cast; int getObjectId() { return id; } WorldObject target; WorldObject getTarget() { return target; } void setTarget(WorldObject o) { target = o; } boolean casts, casting, swings; boolean isAttackingNow() { return swings; } boolean isCastingNow() { return casting; } double calculateDistance2D(Monster m) { return 100; } boolean isInsideRadius2D(Monster m, int r) { return true; } String getName() { return "p"; } double getCurrentMp() { return 100; } boolean isSkillDisabled(Skill s) { return false; } int level; final Map<Integer, Skill> skills = new HashMap<>(); Skill know(int id, int skill, int magic) { skills.put(id, new Skill(id, skill, magic)); return skills.get(id); } Player(int l, int skill, int magic) { level = l; know(254, skill, magic); } int getLevel() { return level; } Skill getKnownSkill(int id) { return skills.get(id); } Player getStat() { return this; } int getMpConsume(Skill s) { return 12; } int getMpInitialConsume(Skill s) { return 0; } }
"""

SERVITOR = r"""
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
class PhantomSummoner
{
	static final Map<Integer, Long> LAST_ASSIST_NOTE = new HashMap<>(); static final Map<Long, Double> UPKEEP = new HashMap<>(); static final Map<Integer, Long> NEXT_SUPPORT = new HashMap<>(), LAST_SUPPORT_NOTE = new HashMap<>(); static final Map<Integer, Integer> SUPPORT_COUNT = new HashMap<>(); static class LOGGER { static void info(String s) {} }
	static Skill summon = new Skill(1276); static Skill summonSkill(Player p) { return summon; } static List<Skill> cubicSkills(Player p) { return List.of(); }
	/* методы */

	public static void main(String[] args)
	{
		final Player p = new Player(); final Servitor cat = p.servitor = new Servitor(); final Monster a = mob(300), b = mob(500);
		// Цель хозяина — сразу, не дожидаясь его удара; своего недобитого не бросает.
		p.target = a; lead(p, cat, 1); assert cat.target == a && cat.intention == Intention.ATTACK; p.target = b; lead(p, cat, 2); assert cat.target == a; a.dead = true; lead(p, cat, 3); assert cat.target == b;
		// Хозяин сидит: слуга берёт ближнего свободного, пока сам здоров.
		b.dead = true; p.target = null; final Monster c = mob(200), d = mob(150), e = mob(100); d.combat = true; e.level = 60; lead(p, cat, 4); assert cat.target == b : "стоит — ждёт цели"; p.sitting = true; lead(p, cat, 5); assert cat.target == c : "занятого и слишком сильного не берёт";
		c.dead = true; mob(120); cat.hp = 59; lead(p, cat, 6); assert cat.target == c : "побитый новых не берёт";
		// Лечить — ниже 60 %, если есть чем; сидячему откат не помеха.
		assert healing(p, cat) != null; cat.hp = 60; assert healing(p, cat) == null; cat.hp = 30; p.mp = 5; assert healing(p, cat) == null; p.mp = 100; p.reuse = true; assert healing(p, cat) == null; p.reuse = false; p.sitting = false;
		// Слуга дальше шестисот: хозяин идёт к нему, а не садится обратно; дошёл — лечит. В пати и без карточки не ходит.
		cat.x = 650; cat.hp = 50; p.moves = 0; p.cast = 0; assert support(p, cat, 10000) && (p.moves == 1) && (p.cast == 0) : "встал, а к слуге не пошёл"; cat.x = 600; assert support(p, cat, 10000) && (p.cast == 1127);
		cat.x = 650; p.party = true; assert !support(p, cat, 90000) && (p.moves == 1); p.party = false; PhantomClassCards.leads = 0; cat.hp = 40; assert !support(p, cat, 90000) && (p.moves == 1); PhantomClassCards.leads = 60; cat.x = 0;
		// Transfer Pain: пока слуга здоров и мана есть. Снимает и сидя, без каста: сидя он только ел бы ману.
		cat.hp = 100; assert pain(p, cat) && p.affected; assert !pain(p, cat); cat.hp = 50; assert !pain(p, cat) && p.affected : "ещё терпит"; cat.hp = 39; pain(p, cat); assert !p.affected; cat.hp = 100; p.mp = 39; assert !pain(p, cat); p.mp = 40; assert pain(p, cat); p.mp = 36; pain(p, cat); assert p.affected; p.mp = 34; pain(p, cat); assert !p.affected; p.mp = 90; pain(p, cat);
		p.sitting = true; pain(p, cat); assert !p.affected : "сел — снять"; assert !pain(p, cat) && !p.affected; p.sitting = false; pain(p, cat); p.sitting = true; unpain(p); assert !p.affected : "слуги нет — снять"; p.sitting = false;
		pain(p, cat); assert p.affected; PhantomClassCards.off = true; assert !pain(p, cat) && !p.affected : "карточки выключили на ходу"; assert !pain(p, cat) && !p.affected; PhantomClassCards.off = false;
		// В чужой пати слугу ведут маги, и не в городе; рыцарю с пантерой каст посреди боя дороже.
		assert inParty(p); p.peace = true; assert !inParty(p) : "в городе"; p.peace = false; p.caster = false; assert !inParty(p) : "рыцарь, мастер"; p.caster = true;
		// Кот ест шесть руды за четыре минуты — девяносто в час; запас на три часа, в город — когда осталось на полчаса.
		assert upkeep(p, summon) == 90 && crystalNeeds(p).get(3031) == 270; p.ore = 46; p.adena = 1000000; assert !needsCrystals(p); p.ore = 44; assert needsCrystals(p) : "слуга ещё жив, но скоро уйдёт"; p.adena = 1000; assert !needsCrystals(p) : "купить не на что";
		// Копит на профессию: идёт за рудой, только если и купит — на десятую кошелька. Иначе ходил бы каждые десять минут впустую.
		p.profession = 10_000_000; p.adena = 500_000; assert needsCrystals(p) && (PhantomHunterOutfit.crystalBudget(p) == 50_000) && (PhantomHunterOutfit.crystalBudget(p) / 100 >= 90); p.adena = 80_000; assert !needsCrystals(p); p.profession = 0; assert needsCrystals(p);
		cat.dead = true; p.ore = 200; assert !needsCrystals(p); assert upkeep(p, summon) == 90 : "помнит прежнего"; p.id = 8; PhantomClassCards.ore = 70; assert upkeep(p, summon) == 90 : "у другого хозяина тот же слуга ест столько же"; final Skill king = new Skill(1406); assert upkeep(p, king) == 70 : "такого слугу ещё никто не звал — по карточке"; cat.dead = false; assert upkeep(p, king) == 70 : "жив прежний, а расход спрашивают нового"; cat.dead = true;
		PhantomClassCards.leads = 0; p.ore = 0; p.adena = 1000000; assert upkeep(p, summon) == 0 && needsCrystals(p) && crystalNeeds(p).get(3031) == 90 : "прочим — в призывах, как раньше";
	}
	static Monster mob(int x) { final Monster m = new Monster(); m.x = x; World.mobs.add(m); return m; }
}
enum Intention { ATTACK, ACTIVE }
class Creature { int x, level = 40; double hp = 100; boolean dead; Object target; Intention intention = Intention.ACTIVE; double getCurrentHp() { return hp; } double getMaxHp() { return 100; } boolean isDead() { return dead; } boolean isAlikeDead() { return dead; } Object getTarget() { return target; } void setTarget(Object o) { target = o; } Creature getAI() { return this; } Intention getIntention() { return intention; } void setIntentionAttack(Object o) { intention = Intention.ATTACK; } void setRunning() {} String getName() { return "x"; } int getLevel() { return level; } double calculateDistance2D(Creature o) { return Math.abs(x - o.x); } int getX() { return x; } int getY() { return 0; } int getZ() { return 0; } }
class Monster extends Creature { boolean combat; boolean isInCombat() { return combat; } boolean isRaid() { return false; } boolean isAutoAttackable(Player p) { return true; } }
class Summon extends Creature { double getMaxMp() { return 0; } double getCurrentMp() { return 0; } }
class ItemHolder { int getId() { return 3031; } long getCount() { return 6; } }
class Servitor extends Summon { int getReferenceSkill() { return 1276; } ItemHolder getItemConsume() { return new ItemHolder(); } int getItemConsumeInterval() { return 240000; } }
class Skill { final int id; Skill(int id) { this.id = id; } int getLevel() { return 1; } int getId() { return id; } boolean isToggle() { return id == 1262; } int getItemConsumeId() { return 3031; } int getItemConsumeCount() { return 3; } int getReuseHashCode() { return id; } int getCastRange() { return 600; } String getName() { return "s"; } }
class Player extends Creature { boolean peace, caster = true; boolean isInsideZone(ZoneId z) { return peace; } long profession; int moves, cast; boolean party; boolean isInParty() { return party; } boolean isMoving() { return false; } boolean isAttackingNow() { return false; } void setIntentionMoveTo(Object o) { moves++; } Player getAI() { return this; } boolean isSkillDisabled(Skill s) { return reuse; } void stopSkillEffects(SkillFinishType t, int id) { affected = false; } int id = 7; Servitor servitor; boolean sitting, affected, reuse; double mp = 100; long ore, adena; int getObjectId() { return id; } boolean isSitting() { return sitting; } boolean isCastingNow() { return false; } boolean isAffectedBySkill(int id) { return affected; } double getCurrentMp() { return mp; } double getMaxMp() { return 100; } Skill getKnownSkill(int id) { return new Skill(id); } boolean hasSkillReuse(int h) { return reuse; } Player getStat() { return this; } int getMpConsume(Skill s) { return 8; } int getMpInitialConsume(Skill s) { return 2; } int getInstanceId() { return 0; } Player getInventory() { return this; } long getInventoryItemCount(int id, int e) { return ore; } }
class World { static final List<Monster> mobs = new ArrayList<>(); static List<Monster> getVisibleObjectsInRange(Player p, Class<?> c, int r) { return mobs.stream().filter(m -> Math.abs(m.x - p.x) <= r).toList(); } }
class GeoEngine { static GeoEngine getInstance() { return new GeoEngine(); } }
class PhantomCompat { static Summon servitor(Player p) { return p.servitor; } static boolean canMoveToTarget(GeoEngine g, int... a) { return true; } static int professionSkillId(Player p, int id) { return id; } static boolean useMagic(Player p, Skill s, boolean a, boolean b) { p.cast = s.id; if (s.id == 1262) p.affected = !p.affected; return true; } }
class PhantomClassCards { static int leads = 60, ore = 90; static int servitorHeal(Player p) { return leads; } static int painHp(Player p) { return leads; } static boolean off; static int servitorPain(Player p) { return off ? 0 : 1262; } static int painSkill(Player p) { return 1262; } static int servitorOre(Player p) { return ore; } }
class PhantomGuests { static long purse(Player p) { return p.adena; } }
class PhantomHunterOutfit { static long price(int id) { return 100; } static long professionReserve(Player p) { return p.profession; } static long travelReserve(Player p) { return 0; } static boolean caster(Player p) { return p.caster; }
/* бюджет */
}
class PhantomHunterClans { static long levelSaving(Player p) { return 0; } }
enum SkillFinishType { REMOVED }
enum ZoneId { PEACE }
class PhantomTemplate { Object getProfession() { return null; } }
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String s) { return null; } }
"""

IMPORTS = r"""
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
"""

PLAYER = r"""
	Object attacked; Player getAI() { return this; } Intention intention = Intention.ACTIVE; Intention getIntention() { return intention; } void setIntentionAttack(Object o) { attacked = o; intention = Intention.ATTACK; } void setIntentionActive() { intention = Intention.ACTIVE; } void abortAttack() {}
	boolean sword; Weapon weapon; boolean isMageClass() { return mage || sword; } boolean isCursedWeaponEquipped() { return false; } Weapon getActiveWeaponItem() { return weapon; }
	Summon pet; boolean silent, reckless; /** Столько вещей каждого вида в сумке — хозяйские. */ int gift; int bank = 726; String kind = ""; int charges; int getCharges() { return charges; } final List<Integer> buffs = new ArrayList<>(); List<Integer> getAutoBuffs() { return buffs; } final Map<Integer, Integer> bag = new HashMap<>(); Player getInventory() { return this; } long getInventoryItemCount(int id, int e) { return bag.getOrDefault(id, 0); } void stopSkillEffects(SkillFinishType t, int id) { affected.remove(id); } Summon servitor; final Set<Integer> wrong = new HashSet<>(); int classId = 10; long exp = 1000; boolean sitting, relaxed, attacking, bard, tank, online = true; double spoil, golem, panther;
	record Id(int getId) {} Id getPlayerClass() { return new Id(classId); } long getExp() { return exp; } boolean isOnline() { return online; }
	record Body(double getCollisionRadius) {} Body getTemplate() { return new Body(10); } boolean isSitting() { return sitting; } void sitDown() { sitting = true; } boolean isAttackingNow() { return attacking; }
"""

REST = r"""
class ServerConfig { static final File DATAPACK_ROOT = new File("/*DATA*/"); }
class ThreadPool { static Runnable beat; static void scheduleAtFixedRate(Runnable r, long a, long b) { beat = r; } static void execute(Runnable r) { r.run(); } }
enum EventType { ON_CREATURE_DEATH, ON_CREATURE_SKILL_USE } enum SkillFinishType { REMOVED } record TerminateReturn(boolean terminate, boolean over, boolean abort) {}
record OnCreatureSkillUse(Creature getCaster, Skill getSkill, WorldObject getTarget) {}
class FunctionEventListener { static Function<OnCreatureSkillUse, TerminateReturn> last; FunctionEventListener(Object o, EventType t, Function<OnCreatureSkillUse, TerminateReturn> f, Object owner) { last = f; } }
record OnCreatureDeath(Creature getAttacker, Creature getTarget) {}
class ConsumerEventListener { final Consumer<OnCreatureDeath> consumer; ConsumerEventListener(Object o, EventType t, Consumer<OnCreatureDeath> c, Object owner) { consumer = c; } }
class Containers { static ConsumerEventListener last; static Containers Global() { return new Containers(); } void addListener(ConsumerEventListener l) { last = l; } void addListener(FunctionEventListener l) {} }
record Ranged(boolean isRanged) {}
class Weapon { double mp; int getMpConsume() { return (int) mp; } Ranged getItemType() { return new Ranged(true); } }
class ExperienceData { static ExperienceData getInstance() { return new ExperienceData(); } long getExpForLevel(int level) { return level * 1000L; } }
class PhantomAreaSkills { static void split(Player p, List<Skill> attacks) {} static Integer area; static Integer queued(Player p) { return area; } static int spare; static int pack(Player p, Monster t, Skill s, int more) { spare = more; int ours = 0; for (Monster m : World.mobs) { if (m.victim == p && m.combat && Math.abs(m.x - p.x) <= 150) { ours++; } } return PhantomAreaSkills.foreign ? 0 : ours; } static boolean foreign; }
class PhantomHunterLoot { static boolean hasHumanParty(Player p) { return false; } }
class PhantomCardGear { static void restore(Player p) {} static void unstick(Player p) {} static boolean spare(Player p) { return false; } static boolean armed(Player p, PhantomClassCardModel.Card c) { return true; } static boolean prepare(Player p, PhantomClassCardModel.Card c) { return true; } }
class PhantomGuests { static boolean is(Player p) { return p.gift > 0; } }
class PhantomFarLife { static PhantomFarLife getInstance() { return new PhantomFarLife(); } boolean alone(Player p) { return false; } boolean awaits(Player p, boolean caster, long now) { return false; } }
class PhantomHunterManager { static HuntSpot spot; static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } HuntSpot spotOf(Player p) { return spot; } static boolean danger; static boolean inDanger(Player p) { return danger; } static double restHp(Player p, PhantomTemplate t) { return p.reckless ? 0.25 : PhantomClassCards.restHp(p, 0.45); } }
class PlayerConfig { static final boolean CALCULATE_MAGIC_SUCCESS_BY_SKILL_MAGIC_LEVEL = true; }
class HuntSpot { double weight = 1, undead; HuntSpot(double weight, double undead) { this.weight = weight; this.undead = undead; } }
class PhantomSpotWeights { record Weight(double total, double undead) {} static Weight of(HuntSpot s) { return new Weight(s.weight, s.undead); } static double health(Monster m) { return m.max / 100; } }
class Summon extends Creature { WorldObject target; boolean moving; WorldObject getTarget() { return target; } boolean isMoving() { return moving; } }
class PhantomSpoil { static boolean opens; static double cost(Player p) { return p.spoil; } static boolean opens(Player p, Monster m) { return opens; } }
class PhantomPartyMind { static final int HEALER_EMPTY = 25; }
class PhantomSummoner { static boolean covers(Player p, Monster m, int reach) { return false; } static double cost(Player p) { return Math.max(p.golem, p.panther); } static double golem(Player p) { return p.golem; } }
class PhantomConstaModel { enum Role { TANK, DAMAGE } }
class PhantomFlank { enum Sneak { WALKS, BEHIND, GIVES_UP } static Sneak sneak = Sneak.WALKS; static int side; static Sneak sneak(Player p, Monster m, long now) { return sneak; } static boolean behind(Player p, Creature m) { return side > 1; } static boolean front(Player p, Creature m) { return side == 0; } }
class PhantomConsta { static final Set<String> all = new HashSet<>(); static boolean enabled() { return true; } static PhantomConsta getInstance() { return new PhantomConsta(); } Object of(String name) { return all.contains(name) ? name : null; } static PhantomConstaModel.Role role(Player p) { return p.tank ? PhantomConstaModel.Role.TANK : PhantomConstaModel.Role.DAMAGE; } }
class PhantomSupport
{
	static List<Integer> buffs = new ArrayList<>(), healed; static int heals; static final Set<Integer> on = new HashSet<>();
	static boolean covered(Player p, Skill s) { return on.contains(s.id); }
	static boolean buffSelf(Player p, List<Integer> ids, long now) { buffs.addAll(ids); return true; }
	static boolean healSelf(Player p, List<Integer> ids, long now) { healed = ids; return heals-- > 0; }
}
"""

COMMON = r"""
	static long now = 1_000_000;
	/** Не удары: автобой их сам не берёт. */
	static final Set<Integer> OWN = Set.of(226, 77, 78, 76, 83, 92, 110, 4, 514, 1069, 1157, 1151, 1160, 1262, 1547, 482, 1432);
	static Player player(int classId, int... skills)
	{
		final Player p = new Player();
		p.classId = classId; p.mage = Set.of(10, 11, 12, 14, 15, 25, 26, 28, 29, 38, 39, 41, 42, 49).contains(classId); PhantomSupport.on.clear(); PhantomSupport.buffs.clear(); PhantomHunterManager.spot = null;
		World.mobs.clear(); World.players.clear(); PhantomAreaSkills.area = null; PhantomHunterManager.danger = false;
		for (int id : skills) { p.learn(id, (id == 1184) || (id == 1160) ? "SPEED_DOWN" : id == 1069 ? "SLEEP" : "NONE", id == 1172 ? 150 : p.mage ? 600 : 40); }
		p.skills.addAll(p.learned.keySet().stream().filter(id -> !OWN.contains(id)).limit(p.mage ? 3 : 2).toList());
		PhantomClassCards.setup(p, List.copyOf(p.skills));
		now += 100_000;
		assert p.reset == 0 : "до такта охотника очередь полная";
		PhantomClassCards.tick(p, now);
		return p;
	}
	static Monster mob(Player victim, int x) { final Monster m = new Monster(); m.x = x; m.victim = victim; m.combat = victim != null; World.mobs.add(m); return m; }
	static void step(Player p) { now += 500; PhantomClassCards.tick(p, now); }
	static List<Integer> queue(Player p) { step(p); return p.skills; }
"""

ORC_STAFF = r"""
class Check
{""" + COMMON + r"""
	public static void main(String[] args)
	{
		for (int cls : List.of(49, 50))
		{
			final int fire = cls == 49 ? 1100 : 1107;
			final Player p = player(cls);
			p.level = cls == 49 ? 15 : 30;
			p.kind = "STAFF"; p.mage = true;
			p.learn(fire, "NONE", 600); p.learn(1090, "NONE", 600);
			PhantomClassCards.setup(p, List.of(fire, 1090));
			final Monster m = mob(null, 500); p.target = m;
			assert queue(p).equals(List.of(fire)) : cls + " начало: " + p.skills;
			m.affected.add(fire);
			assert queue(p).equals(List.of(1090)) : cls + " полный HP: " + p.skills;
			p.mp = 15;
			assert queue(p).isEmpty() : cls + " мало маны: " + p.skills;
			p.kind = cls == 49 ? "DUALFIST" : "BLUNT"; p.mage = false; p.mp = 100;
			PhantomClassCards.setup(p, List.of(fire, 1090));
			assert !queue(p).contains(1090) : cls + " оружие: " + p.skills;
		}
	}
}
"""

ESSENCE = r"""
class Check
{""" + COMMON + r"""
	public static void main(String[] args)
	{
		// Ice Bolt открывает бой, эффект на моба вешает отдельное умение 45508.
		final Player p = player(10, 1147, 1177, 1184); final Monster m = mob(null, 500); p.target = m; assert queue(p).equals(List.of(1184)) : p.skills;
		m.affected.add(45508); assert queue(p).equals(List.of(1147, 1177)) : "замедлен; Fireball здесь обычный удар: " + p.skills;
		assert PhantomClassCards.card(player(217, 3)) != null && PhantomClassCards.card(player(49, 1100)) == null;
		// После первой профессии чем бить, решает автобой: карточка отвечает за отдых, зелье и бафы.
		final Player w = player(11, 1220, 1147, 1177); w.target = mob(w, 500); assert queue(w).equals(List.of(1220, 1147, 1177)) && PhantomClassCards.keepAway(w) == 250;
		// У Essence свой файл. Здесь по-прежнему проверяем попытки, паузу до эффекта и общий приоритет в пати.
		ice();
	}

	static void ice()
	{
		Player p = player(10, 1184, 1177);
		assert p.skills.equals(List.of(1184)) : "первым делом — одно, иначе автобой по кругу нажал бы и другое: " + p.skills;
		Monster a = mob(null, 550); p.target = a; assert queue(p).equals(List.of(1184)); p.disabled.add(1184); assert queue(p).equals(List.of(1184, 1177)) : "на откате ждать нечего"; p.disabled.clear(); p.mp = 5; assert queue(p).contains(1177); p.mp = 100;
		// Кастует Ice Bolt: пока не видно, замедлен ли, следующего не жмёт. Зашёл — дальше одна Wind Strike, хоть весь бой.
		p.casting = true; p.cast = 1184; assert queue(p).isEmpty() && p.actions.isEmpty(); a.affected.add(45508); p.casting = false; assert queue(p).equals(List.of(1177)) : p.skills;
		for (int i = 0; i < 20; i++) { p.casting = i % 2 == 0; p.cast = 1177; step(p); assert p.skills.equals(List.of(1177)); }
		// Новый моб — снова замедлить.
		a.dead = true; p.casting = false; assert queue(p).equals(List.of(1184)) && p.reset > 0;
		// Не зашёл: моб далеко — второй раз, близко — уже нет; третьего раза не бывает.
		Monster b = mob(null, 550); p.target = b; step(p); p.casting = true; p.cast = 1184; step(p); p.casting = false; b.x = 450; assert queue(p).equals(List.of(1184)) : "ещё раз";
		b.x = 300; assert queue(p).equals(List.of(1177)) : "моб уже рядом"; b.x = 450; p.casting = true; p.cast = 1177; step(p); p.cast = 1184; step(p); p.casting = false; assert queue(p).equals(List.of(1177)) : "стойкий"; assert !PhantomClassCards.mayHold(p, b, p.learned.get(1184)) : "отход жмёт третий Ice Bolt"; assert PhantomClassCards.mayHold(p, mob(null, 450), p.learned.get(1184)) : "у другого моба счёт свой";
		// В пачке моба замедляет один, прочие сразу бьют. У того же моба другим умением или у другого моба — не в счёт.
		p = player(10, 1184, 1177); final Player ally = player(10, 1184, 1177); p.target = a = mob(null, 550); ally.target = a; p.party = ally.party = new Party(List.of(p, ally)); assert queue(p).equals(List.of(1184));
		ally.casting = true; ally.cast = 1184; assert queue(p).equals(List.of(1177)) : "замедляют вдвоём: " + p.skills; ally.cast = 1177; assert queue(p).equals(List.of(1184)); ally.cast = 1184; ally.target = mob(null, 500); assert queue(p).equals(List.of(1184)); p.party = ally.party = null;
	}
}
"""

FIGHT = r"""
class Check
{""" + COMMON + r"""
	/** Что ломало карточки с 40-го (docs/PHANTOMS.md, раздел 4.251, «С 40-го»). */
	static void repaired()
	{
		// Нет карточки охоты — в очереди только то, что наносит урон: ни стана щитом, ни замедления.
		Player p = player(4, 3, 92); Monster a = mob(p, 50); p.target = a; assert queue(p).contains(92) : p.skills;
		a.raid = true; assert queue(p).equals(List.of(3)) : "по рейдовому боссу: " + p.skills; assert PhantomClassCards.full(p).equals(List.of(3));
		a.raid = false; assert queue(p).contains(92); PhantomClassCards.release(p); assert p.skills.equals(List.of(3)) : "охота кончилась: " + p.skills;
		// Массовый удар, названный в карточке, ставит она. PhantomAreaSkills поставил бы его первым мимо всех порогов.
		p = player(1, 245, 3); a = mob(p, 50); p.target = a; step(p); assert PhantomClassCards.rules(p, 245) && !PhantomClassCards.rules(p, 3);
		p.skills.add(0, 245); PhantomAreaSkills.area = 245; assert queue(p).equals(List.of(3)) : "копейный удар по одному: " + p.skills; PhantomAreaSkills.area = null;
		PhantomClassCards.release(p); assert !PhantomClassCards.rules(p, 245) : "карточка очередь отпустила: массовыми снова правят без неё";
		// Умение само взяло HP — это не удар моба: отходить не от кого.
		p = player(7, 56, 101); p.mage = false; p.bow = true; p.learn(303, "NONE", 0); p.learned.get(303).hpConsume = 9; p.hp = 100; step(p);
		p.casting = true; p.cast = 303; step(p); p.hp = 80; p.casting = false; step(p); p.casting = true; step(p); p.hp = 60; p.casting = false; step(p); assert !PhantomClassCards.beaten(p) : "HP отдал сам";
		p.hp = 50; step(p); p.hp = 40; step(p); assert PhantomClassCards.beaten(p) : "а это удары";
		// Silent Mind: выстрел бесплатный — беречь ману и садиться не для чего.
		p = player(7, 56); p.bow = true; p.weapon = new Weapon(); p.weapon.mp = 5; assert PhantomClassCards.mana(p) != null; p.silent = true; assert PhantomClassCards.mana(p) == null : "выстрел бесплатный";
		// Лечение не съедает ману на выстрелы: иначе после хила сел бы.
		p = player(22, 56); p.bow = true; p.weapon = new Weapon(); p.weapon.mp = 2; p.learn(1217, "NONE", 0); p.hp = 40; p.mp = 45; PhantomSupport.healed = null; PhantomSupport.heals = 1;
		PhantomClassCards.heals(p, true, now); assert !PhantomSupport.healed.contains(1217) : "маны только на выстрелы: " + PhantomSupport.healed; p.mp = 100; PhantomSupport.heals = 1; assert PhantomClassCards.heals(p, true, now) && PhantomSupport.healed.contains(1217);
	}

	public static void main(String[] args)
	{
		mage();
		close();
		distance();
		fighter();
		beat();
		rest();
		casts();
		wizard();
		oracle();
		first();
		gang();
		repaired();
		emergency();
		summoner();
		far();
		second();
		off();
	}

	/**
	 * Автобой Mobius: раз в 300 мс берёт из очереди следующее умение по кругу, указатель сдвигает до каста, до моба дальше дальности сперва идёт, и на подходе новое умение перебивает прежнее.
	 * @param reuse откат по умениям, мс; каст — их hitTime
	 * @param lands замедление проходит
	 * @param mark чем моб помечен после него: 0 — самим умением
	 * @return что скастовал за это время по порядку; в конце — сколько мс из боя стоял без дела
	 */
	static List<Integer> robot(Player p, Monster m, double far, Map<Integer, Integer> reuse, boolean lands, int mark, int time)
	{
		final List<Integer> done = new ArrayList<>(); final Map<Integer, Integer> until = new HashMap<>();
		p.x = 0; m.x = (int) far; m.victim = null; m.combat = false; p.target = m; p.index = 0;
		double at = 0, mob = far, idle = 0; int pending = 0, casting = 0, end = 0, first = -1;
		for (int t = 0; t < time; t += 100)
		{
			for (int id : reuse.keySet()) { if (until.getOrDefault(id, 0) > t) p.disabled.add(id); else p.disabled.remove(id); }
			if ((casting != 0) && (t >= end))
			{
				if (p.learned.get(casting).getAbnormalType() == AbnormalType.SPEED_DOWN && lands) { if (mark == 0) m.slowed = true; else m.affected.add(mark); }
				m.victim = p; m.combat = true; casting = 0; p.casting = false;
			}
			if (m.combat && (mob - at > 60)) { mob -= (m.slowed || !m.affected.isEmpty() ? 88 : 110) / 10.0; m.x = (int) mob; }
			if (t % 500 == 0) { step(p); p.x = (int) at; }
			if ((casting == 0) && (t % 300 == 0))
			{
				for (int i = 0, count = p.skills.size(); i < count; i++)
				{
					if (p.index >= p.skills.size()) p.index = 0;
					final int id = p.skills.get(p.index++);
					if (!p.disabled.contains(id)) { pending = id; break; }
				}
			}
			if ((casting == 0) && (pending != 0) && !p.disabled.contains(pending))
			{
				if (mob - at > 620) { at += 12; p.x = (int) at; }
				else { casting = pending; pending = 0; done.add(casting); if (first < 0) first = t; p.casting = true; p.cast = casting; end = t + p.learned.get(casting).hitTime; until.put(casting, t + reuse.get(casting)); }
			}
			else if ((casting == 0) && (first >= 0)) idle += 100;
		}
		done.add((int) idle);
		return done;
	}

	static Player caster(int... hits)
	{
		final Player p = player(10, 1177, 1184, 1147); p.learned.get(1177).hitTime = hits[0]; p.learned.get(1184).hitTime = hits[1]; p.learned.get(1147).hitTime = hits[2];
		return p;
	}

	/** Не состав очереди, а то, что из неё выходит. */
	static void casts()
	{
		final Map<Integer, Integer> five = Map.of(1177, 1200, 1184, 2000, 1147, 3000), interlude = Map.of(1177, 6000, 1184, 8000, 1147, 12000);
		for (int far = 560; far <= 1360; far += 40)
		{
			// Открывает Wind Strike и бьёт им, пока откат короче каста.
			final Player p = caster(4000, 3100, 4000); final List<Integer> done = robot(p, mob(null, far), far, five, true, 0, 30000);
			assert done.get(0) == 1177 : "с " + far + ": " + done; assert done.subList(0, done.size() - 1).stream().allMatch(id -> id == 1177) && (done.size() > 5) : "с " + far + ": " + done; assert done.get(done.size() - 1) < 4000 : "простой: " + done;
		}
		// И с ускоренным кастом лишнего замедления нет.
		Player p = caster(2800, 1200, 2800); List<Integer> done = robot(p, mob(null, 900), 900, Map.of(1177, 840, 1184, 1400, 1147, 2100), false, 0, 20000);
		assert done.size() > 4 && done.subList(0, done.size() - 1).stream().allMatch(id -> id == 1177) : done;
		// Interlude: откат Wind Strike вдвое длиннее каста, паузу заполняют остальные.
		p = caster(2800, 2170, 2800); done = robot(p, mob(null, 600), 600, interlude, true, 0, 60000);
		assert done.get(0) == 1177 && done.contains(1184) && done.contains(1147) && done.get(done.size() - 1) < 12000 : "из минуты стоял слишком долго: " + done;
		// Там же и визард: Blaze откатывается шесть секунд, а свежие Energy Bolt и отставший Wind Strike лучше, чем стоять.
		p = player(11, 1220, 1274, 1177); p.level = 30; for (int id : new int[] {1220, 1274, 1177}) { p.learned.get(id).hitTime = 2800; p.learned.get(id).magicLevel = id == 1177 ? 20 : 28; } final Monster far = mob(null, 700); far.level = 30;
		done = robot(p, far, 700, Map.of(1220, 6000, 1274, 3000, 1177, 6000), true, 0, 60000); assert done.get(0) == 1220 && done.contains(1274) && done.get(done.size() - 1) < 12000 : "визард: " + done;
		p = player(15, 1177, 1031); p.learned.get(1177).magicLevel = 14; p.learned.get(1031).magicLevel = 28; Monster ghoul = mob(null, 300); ghoul.level = 26; ghoul.undead = true; p.target = ghoul; assert queue(p).equals(List.of(1031)); p.disabled.add(1031); assert queue(p).equals(List.of(1031, 1177)) : "свежее на откате — сгодится и отставшее: " + p.skills;
	}

	/** 20–39: главный удар подряд, в упор — Aura Burn, отставшее от уровня не жмёт. */
	static void wizard()
	{
		Player p = player(11, 1220, 1172, 1184, 1147, 1160, 1177); p.level = 30; for (int id : new int[] {1220, 1172, 1160}) { p.learned.get(id).magicLevel = 30; } p.learned.get(1184).magicLevel = 19; p.learned.get(1147).magicLevel = 25;
		Monster a = mob(null, 550); a.level = 30; p.target = a; assert queue(p).equals(List.of(1220)) : "издалека Blaze: " + p.skills;
		a.x = 350; assert queue(p).equals(List.of(1160)) : "подошёл — замедлить"; p.casting = true; p.cast = 1160; step(p); p.casting = false; assert queue(p).equals(List.of(1220)) : "один раз на моба";
		a.x = 120; assert queue(p).equals(List.of(1172)) : "вплотную — только им"; p.disabled.add(1172); assert queue(p).equals(List.of(1172, 1220)) : "на откате — главный"; p.disabled.clear();
		a.x = 500; p.hp = 60; assert queue(p).equals(List.of(1220, 1147)) : p.skills; p.hp = 100;
		p.level = 22; final Monster low = mob(null, 550); low.level = 22; p.target = low; assert queue(p).equals(List.of(1220)) : "даже когда Ice Bolt ещё не отстал, первым основной удар: " + p.skills;
		// Solar Spark готов — первым он, на откате — главный удар.
		p = player(26, 1264, 1175); p.target = mob(null, 500); assert queue(p).equals(List.of(1264)); p.disabled.add(1264); assert queue(p).equals(List.of(1264, 1175));
		// Без карточки маг тоже не жмёт отставшее, пока есть свежее; всё отстало — посохом.
		p = player(12, 1230, 1177); p.learned.get(1230).magicLevel = 45; p.learned.get(1177).magicLevel = 14; a = mob(null, 500); a.level = 46; p.target = a; assert queue(p).equals(List.of(1230));
		p = player(15, 1177); p.learned.get(1177).magicLevel = 14; a = mob(null, 300); a.level = 26; p.target = a; assert queue(p).equals(List.of(1177)) && p.actions.isEmpty() : "срыв 23 из 100, но больше нечем";
		a.level = 34; assert queue(p).isEmpty() && p.actions.contains(2) : "дальше посохом"; assert !PhantomClassCards.waits(p); a.level = 20; assert queue(p).equals(List.of(1177)) && p.actions.isEmpty();

		// Сидеть рано: HP полно — перелить в ману; побитому — с трупа.
		p = player(11, 1220, 1157, 1151); p.learned.get(1157).hpConsume = 10; assert !PhantomClassCards.converts(p, false) && PhantomClassCards.converts(p, true) && (p.cast == 1157) && !p.auto;
		p.mp = 50; assert PhantomClassCards.converts(p, false) : "начал — до 60 %"; p.mp = 61; assert !PhantomClassCards.converts(p, false); p.mp = 10; p.hp = 70; assert !PhantomClassCards.converts(p, true) : "HP мало"; p.hp = 100; p.learned.get(1157).hpConsume = 60; assert !PhantomClassCards.converts(p, true) : "слишком дорого";
		p = player(11, 1220, 1151); p.hp = 70; a = mob(null, 200); p.target = a; step(p); assert !PhantomClassCards.act(p, now, false); a.dead = true; assert PhantomClassCards.act(p, now, false) && (p.cast == 1151) && (p.castAt == a); p.cast = 0; assert !PhantomClassCards.act(p, now, false) : "с одного трупа — раз"; p.hp = 90; mob(null, 100).dead = true; assert !PhantomClassCards.act(p, now, false);

		// Слуга с откатом в полтора часа — на толстого или в тяжёлое место.
		p = player(11, 1220); final Skill kat = new Skill(1111, "NONE", 0, 0, 0); kat.reuse = 5400000; p.target = a = mob(null, 300); assert PhantomClassCards.savesServitor(p, kat); a.max = 200; assert !PhantomClassCards.savesServitor(p, kat); a.max = 100; a.champion = true; assert !PhantomClassCards.savesServitor(p, kat);
		p.target = null; PhantomHunterManager.spot = new HuntSpot(2, 0); assert !PhantomClassCards.savesServitor(p, kat); PhantomHunterManager.spot = new HuntSpot(1, 0); assert PhantomClassCards.savesServitor(p, kat); kat.reuse = 5000; assert !PhantomClassCards.savesServitor(p, kat) : "откат короткий";
	}

	/** Лекарь один: по нежити своим ударом, и места ищет с ней. */
	static void oracle()
	{
		final Player p = player(29, 1031, 1177, 1184); final Monster a = mob(null, 300); p.target = a; assert queue(p).equals(List.of(1177)) : p.skills; a.undead = true; assert queue(p).equals(List.of(1031));
		final HuntSpot grave = new HuntSpot(1, 0.8), field = new HuntSpot(1, 0.1);
		assert PhantomClassCards.places(p, List.of(field, grave)).equals(List.of(grave)) && PhantomClassCards.places(p, List.of(field)).equals(List.of(field)); assert PhantomClassCards.places(player(11, 1220), List.of(field, grave)).size() == 2;
		p.party = new Party(List.of(p)); assert PhantomClassCards.places(p, List.of(field, grave)).size() == 2 : "в пати место общее";
	}

	static void first()
	{
		// Оглушённого не глушит и оставляет ману на Spoil, сколько велит карточка; мастер — на голема.
		Player p = player(54, 100, 254); p.learned.get(254).mp = 15; p.learned.get(100).mp = 20; p.skills.remove((Integer) 254); PhantomClassCards.setup(p, List.of(100)); Monster a = mob(p, 50); p.target = a;
		assert queue(p).equals(List.of(100)) : p.skills; a.affected.add(100); assert queue(p).isEmpty(); a.affected.clear();
		// Гном и скавенжер (автор, 2026-12-27): маны после удара — не меньше чем на пять спойлов. Садится он на двух, и удары не должны доводить его до этого.
		for (int classId : new int[] {53, 54}) { p = player(classId, 100); p.learned.get(100).mp = 20; p.spoil = 9; PhantomClassCards.setup(p, List.of(100)); p.target = mob(p, 50); p.mp = 65; assert queue(p).equals(List.of(100)) : classId; p.mp = 64; assert queue(p).isEmpty() : "на Spoil не хватит, " + classId; p.spoil = 40; p.mp = 70; assert queue(p).equals(List.of(100)) : "но не больше половины маны"; }
		// Spoil — раньше ударов; не вышел за шесть секунд — бьёт.
		p.mp = 100; PhantomSpoil.opens = true; p.target = mob(p, 50); assert queue(p).isEmpty(); now += 5000; assert queue(p).isEmpty() : "ещё ждёт"; assert queue(p).equals(List.of(100)) : "прошло шесть секунд";
		// Карточка о запасе молчит или её нет — бьёт сразу и на всю ману.
		for (int classId : new int[] {55, 56}) { p = player(classId, 100); p.learned.get(100).mp = 20; p.spoil = 9; PhantomClassCards.setup(p, List.of(100)); p.target = mob(p, 50); p.mp = 21; assert queue(p).equals(List.of(100)) : "запас, о котором карточка молчит, " + classId; }
		PhantomSpoil.opens = false;
		p = player(57, 100); p.golem = 50; PhantomClassCards.setup(p, List.of(100)); p.target = mob(p, 50); p.mp = 60; assert queue(p).equals(List.of(100)); p.mp = 59; assert queue(p).isEmpty() : "на нового голема";
		// Щитом глушит, хоть это и не удар; Drain Health — только будущему Dark Avenger, и только побитому.
		p = player(4, 3, 92, 70); p.template = new PhantomTemplate(PhantomTemplate.Role.DAMAGE, List.of(0, 4, 6, 91)); PhantomClassCards.setup(p, List.of(3)); a = mob(p, 50); p.target = a; assert queue(p).equals(List.of(92)) : p.skills; a.affected.add(92); assert queue(p).equals(List.of(3)); p.hp = 50; assert queue(p).equals(List.of(70)); a.affected.clear(); p.hp = 100; p.mp = 30; assert queue(p).equals(List.of(3)) : "на стан мана не последняя";
		assert PhantomClassCards.names(p, 70); p = player(4, 3, 70); p.template = new PhantomTemplate(PhantomTemplate.Role.DAMAGE, List.of(0, 4, 5, 90)); assert !PhantomClassCards.names(p, 70);
		p = player(4, 3, 92); p.wrong.add(92); p.skills.remove((Integer) 92); PhantomClassCards.setup(p, List.of(3)); p.target = mob(p, 50); assert queue(p).equals(List.of(3)) : "щита в руке нет";
		// Лук: Stun Shot — когда моб дошёл, и мана на него отложена.
		p = player(22, 56, 101); p.learned.get(56).mp = 20; p.learned.get(101).mp = 40; p.target = a = mob(p, 600); assert queue(p).equals(List.of(56)); a.x = 150; assert queue(p).equals(List.of(101)); a.affected.add(101); assert queue(p).equals(List.of(56)); a.affected.clear(); a.x = 600; p.mp = 59; assert queue(p).isEmpty() : "ману на стан не сливать";
		p = player(22, 56, 101); p.maxMp = 400; p.weapon = new Weapon(); p.weapon.mp = 1; p.learned.get(56).mp = 67; p.learned.get(101).mp = 49; p.target = a = mob(p, 500);
		for (double mp : new double[] { 121, 135, 136, 200 }) { p.mp = mp; a.x = 500; final boolean shoots = queue(p).contains(56); p.mp -= shoots ? 67 : 0; a.x = 100; assert queue(p).equals(List.of(101)) : "на стан не хватило: было " + mp; assert shoots == (mp >= 136) : mp; }
		p.mp = 68; assert !PhantomClassCards.mayHold(p, a, p.learned.get(101)) : "стан при отходе съел ману на выстрелы"; p.mp = 69; assert PhantomClassCards.mayHold(p, a, p.learned.get(101));
		// Арбалет: Penetrating Shot — первым выстрелом.
		p = player(126, 487); p.target = a = mob(null, 450); assert queue(p).equals(List.of(487)); p.casting = true; p.cast = 487; step(p); p.casting = false; assert queue(p).isEmpty(); p.target = mob(null, 450); assert queue(p).equals(List.of(487));
		// Stunning Fist — когда прижали: двое или HP меньше половины.
		p = player(47, 29, 120); p.target = a = mob(p, 50); assert queue(p).equals(List.of(29)); mob(p, 60); assert queue(p).equals(List.of(120)); World.mobs.remove(1); p.hp = 40; assert queue(p).equals(List.of(120)); a.affected.add(120); assert queue(p).equals(List.of(29));

		// Боевой баф — в драке, пока моб не при смерти; цели не сбивает. Тотем один и между мобами.
		p = player(1, 255, 78); p.target = a = mob(p, 50); assert PhantomClassCards.act(p, now, false) && (p.cast == 78) && (p.target == a) && PhantomSupport.buffs.isEmpty(); p.cast = 0; a.hp = 40; assert !PhantomClassCards.act(p, now, false); a.hp = 100; PhantomSupport.on.add(78); assert !PhantomClassCards.act(p, now, false); PhantomSupport.on.clear(); a.combat = false; a.victim = null; assert !PhantomClassCards.act(p, now, false) : "ещё не дерётся";
		p = player(47, 29, 83); assert PhantomClassCards.act(p, now, false) && PhantomSupport.buffs.equals(List.of(83)); p = player(47, 29, 83, 76); assert PhantomClassCards.act(p, now, false) && PhantomSupport.buffs.equals(List.of(76)); PhantomSupport.on.add(76); assert !PhantomClassCards.act(p, now, false) : "волка поверх медведя не ставит"; p.wrong.add(76); PhantomSupport.on.clear(); assert !PhantomClassCards.act(p, now, false) : "без кастета тотем не встанет";
	}

	/** Копьё: второго моба берёт сам, бьёт по двоим. */
	static void gang()
	{
		final Player p = player(1, 245); final Monster a = mob(p, 60); p.target = a; assert queue(p).isEmpty() : "один — рукой";
		final Monster b = mob(null, 250), far = mob(null, 390); step(p); assert (p.target == b) && (p.attacked == b) : "за вторым"; step(p); assert p.target == b : "не передумал"; b.victim = p; b.combat = true; b.x = 80; assert queue(p).equals(List.of(245)); assert p.target == b; PhantomAreaSkills.foreign = true; assert queue(p).isEmpty() : "зацепит чужого"; PhantomAreaSkills.foreign = false;
		p.target = a; step(p); assert p.target == a : "двоих хватит"; b.dead = true; p.hp = 70; step(p); assert p.target == a : "побит — не берёт"; p.hp = 100; a.hp = 40; step(p); assert p.target == a : "почти добил";
		final Player raider = player(45, 245); raider.target = mob(raider, 60); mob(null, 250); step(raider); assert raider.target == World.mobs.get(0) : "рейдеру хватает своих";
	}

	static void emergency()
	{
		Player p = player(19, 3, 110); final Monster a = mob(p, 50); p.target = a; p.hp = 29; assert PhantomClassCards.lastStand(p) && (p.cast == 110); p.hp = 31; assert !PhantomClassCards.lastStand(p); p.hp = 20; p.duel = true; assert !PhantomClassCards.lastStand(p); p.duel = false; p.stadium = true; assert !PhantomClassCards.lastStand(p); p.stadium = false; a.victim = null; assert !PhantomClassCards.lastStand(p) : "никто не бьёт"; a.victim = p; p.disabled.add(110); assert !PhantomClassCards.lastStand(p);
		// Ловушка — пока моб бежит.
		p = player(126, 487, 514); Monster b = mob(p, 400); p.target = b; assert PhantomClassCards.act(p, now, false) && (p.cast == 514); p.cast = 0; b.x = 100; assert !PhantomClassCards.act(p, now, false) : "уже дошёл"; b.x = 400; b.victim = null; assert !PhantomClassCards.act(p, now, false);
		// Стрелка прижали, а бежать не с чем — Dash, потом отход.
		p = player(7, 56, 4); p.bow = true; b = mob(p, 100); b.speed = 125; p.target = b; assert PhantomClassCards.keepAway(p) == 150; assert PhantomMageRetreat.act(p, now) && (p.cast == 4) && (p.moves == 0); p.affected.add(4); b.speed = 80; assert PhantomMageRetreat.act(p, now) && (p.moves == 1);
		p = player(7, 16); assert PhantomClassCards.keepAway(p) == 0 : "с кинжалом стоит вплотную";
	}

	/** Бой ведёт слуга: хозяин ждёт, пока моб ввяжется, а отставших ударов визарда у него нет. */
	static void summoner()
	{
		Player p = player(14, 1558, 1220, 1172, 1547); p.level = 48; p.learned.get(1558).magicLevel = 48; p.learned.get(1220).magicLevel = 35; p.servitor = new Summon(); final Monster a = mob(null, 500); a.level = 48; p.target = a;
		assert queue(p).isEmpty() && p.actions.isEmpty() : "ждёт слугу: " + p.skills; a.combat = true; assert queue(p).equals(List.of(1558)); a.combat = false; a.hp = 90; assert queue(p).equals(List.of(1558)); a.hp = 100; assert queue(p).isEmpty(); now += 9000; assert queue(p).equals(List.of(1558)) : "слуга не вцепился — начинает сам";
		p.mage = true; assert PhantomClassCards.keepAway(p) == 250; p.target = mob(null, 500); assert queue(p).isEmpty() && (PhantomClassCards.keepAway(p) == 250) : "и пока ждёт, вплотную не подпускает";
		p.party = new Party(List.of(p)); assert queue(p).equals(List.of(1558)) : "в пати бьёт со всеми"; p.party = null;
		p.servitor.dead = true; p.target = mob(null, 500); assert queue(p).equals(List.of(1558)) : "слуги нет"; p.servitor.dead = false;
		p.target = null; assert PhantomClassCards.act(p, now, false) && PhantomSupport.buffs.equals(List.of(1547)); PhantomSupport.buffs.clear(); p.servitor.dead = true; assert !PhantomClassCards.act(p, now, false) : "без слуги делить нечего"; p.servitor.dead = false;
		assert !PhantomClassCards.servitorFights(p); p.servitor.target = a; a.combat = true; assert PhantomClassCards.servitorFights(p); a.dead = true; assert !PhantomClassCards.servitorFights(p);
		// Своих ударов нет (Interlude): прежние — пока не отстали.
		p = player(28, 1175); p.level = 41; p.learned.get(1175).magicLevel = 35; p.servitor = new Summon(); final Monster b = mob(null, 500); b.level = 41; p.target = b; assert queue(p).isEmpty(); b.combat = true; assert queue(p).equals(List.of(1175)); b.level = 46; assert queue(p).isEmpty() && p.actions.isEmpty() : "отстал — и посохом не машет"; p.servitor.dead = true; b.level = 60; assert queue(p).isEmpty() && p.actions.contains(2) : "без слуги — хоть посохом"; p.servitor.dead = false; assert queue(p).isEmpty() && p.actions.isEmpty();
		p.mp = 34; assert tired(p) : "сидит, моба бьёт слуга"; p.mp = 36; assert !tired(p); assert (PhantomClassCards.servitorHeal(p) == 60) && (PhantomClassCards.servitorPain(p) == 1262) && (PhantomClassCards.servitorOre(p) == 90) && (PhantomClassCards.servitorHeal(player(12, 1230)) == 0);
	}

	/** Лишнего моба связывает, пока он бежит, — если каст успеет. */
	static void far()
	{
		Player p = player(29, 1177, 1201); p.learned.put(1201, new Skill(1201, "ROOT", 600, 0, 0)); p.learned.get(1201).hitTime = 2500; final Monster a = mob(p, 300), b = mob(p, 600); p.target = a; p.casting = true;
		assert PhantomMageRetreat.act(p, now) && (p.cast == 1201) && (p.castAt == b) && (p.target == a) : "связал второго, бьёт первого"; p.cast = 0; p.casting = false; PhantomMageRetreat.act(p, now + 1000); assert p.cast == 0 : "не каждый такт";
		p = player(29, 1177, 1201); p.learned.put(1201, new Skill(1201, "ROOT", 600, 0, 0)); p.learned.get(1201).hitTime = 2500; p.target = mob(p, 300); mob(p, 350); PhantomMageRetreat.act(p, now); assert p.cast != 1201 : "не успеет";
		p = player(11, 1220, 1069); p.learned.get(1069).hitTime = 10000; p.target = mob(p, 300); mob(p, 650); PhantomMageRetreat.act(p, now); assert p.cast != 1069 : "сон кастуется десять секунд"; p = player(11, 1220, 1069); p.learned.get(1069).hitTime = 4000; p.target = mob(p, 300); mob(p, 650); assert PhantomMageRetreat.act(p, now) && (p.cast == 1069);
		p = player(29, 1177, 1201); p.learned.put(1201, new Skill(1201, "ROOT", 600, 0, 0)); p.target = mob(p, 300); mob(p, 600); p.party = new Party(List.of(p)); PhantomMageRetreat.act(p, now); assert p.cast != 1201 : "в пати держит танк";
	}

	static void mage()
	{
		Player p = player(10, 1184, 1177, 1147);
		final Monster a = mob(null, 550); p.target = a;
		assert queue(p).equals(List.of(1177)) : "на свежего моба первым Wind Strike: " + p.skills;
		// Vampiric Touch — только раненому.
		p.hp = 70; assert queue(p).equals(List.of(1177)) : p.skills; p.hp = 69; assert queue(p).equals(List.of(1147, 1177)) : p.skills;
		// Главный удар на откате (Interlude): в паузу — остальные, а не простой.
		p.hp = 100; p.disabled.add(1177); assert queue(p).equals(List.of(1177, 1184, 1147)) : p.skills; p.disabled.clear(); assert queue(p).equals(List.of(1177));
		// Первый уровень: знает одну Wind Strike.
		p = player(25, 1177); assert p.skills.equals(List.of(1177)); p.target = mob(null, 500); step(p); assert p.skills.equals(List.of(1177));
		// Орк-маг и классы без карточки — как раньше.
		p = player(49, 1100, 1177); p.target = mob(null, 500); step(p); assert p.skills.equals(List.of(1100, 1177)) && (PhantomClassCards.card(p) == null);
		// Моб умер, а бьёт уже другой: берёт его, а не идёт за новым. Своего недобитого не бросает.
		p = player(10, 1177); final Monster fresh = mob(null, 100), hitting = mob(p, 300); p.target = fresh; step(p); assert p.target == hitting;
		fresh.combat = true; fresh.hp = 40; p.target = fresh; step(p); assert p.target == fresh : "сперва добить первого";
		p.target = null; p.party = new Party(List.of(p)); step(p); assert p.target == null : "в пати цель общая"; p.party = null; p.target = new Player(); step(p); assert p.target instanceof Player;
		// Автобой уже послал воина к другому: вместе с целью меняется и тот, кого рубит меч.
		Player w = player(0, 3); final Monster next = mob(null, 100), biting = mob(w, 60); w.target = next; w.intention = Intention.ATTACK; w.attacked = next; step(w); assert (w.target == biting) && (w.attacked == biting) : "меч бил бы одного, умения — другого";
		w = player(0, 3); w.target = mob(null, 100); mob(w, 60); step(w); assert w.attacked == null : "мага и того, кто не бьёт, не дёргает";
	}

	/** Удар почти в упор не гонит мага к мобу; больше бить нечем — остаётся. */
	static void close()
	{
		Player p = player(12, 1172, 1177); final Monster a = mob(null, 500); p.target = a;
		assert p.skills.equals(List.of(1172, 1177)); step(p); assert p.skills.equals(List.of(1177)) : p.skills;
		a.x = 150; step(p); assert p.skills.equals(List.of(1172, 1177)) : "моб рядом";
		p = player(12, 1172); p.target = mob(null, 500); step(p); assert p.skills.equals(List.of(1172));
		p = player(2, 1, 3); p.target = mob(null, 500); p.skills.add(9); step(p); assert p.skills.contains(9) : "воина без карточки не трогаем";
		// Массовый удар, который поставили на пачку, остаётся первым.
		p = player(12, 1172, 1177); p.target = mob(null, 500); p.skills.add(0, 1417); PhantomAreaSkills.area = 1417; step(p); assert p.skills.equals(List.of(1417, 1177)) : p.skills;
	}

	static void distance()
	{
		// Визард. Моб бежит к нему и уже ближе 250: замедленный — отойти заранее, обычный — один раз за бой, быстрый — стоять и бить.
		Player p = player(11, 1220); Monster a = mob(p, 300); a.speed = 88; p.target = a;
		assert PhantomMageRetreat.applies(p) && !PhantomMageRetreat.act(p, now) : "ещё далеко";
		a.x = 240; assert PhantomMageRetreat.act(p, now) && (p.dest.x() == -450) && !p.auto : p.dest;
		p.moving = false; p.x = -450; a.x = -210; now += 4000; assert !PhantomMageRetreat.act(p, now) && (p.target == a); now += 1000; assert PhantomMageRetreat.act(p, now) && (p.moves == 2) : "замедленный не догонит";
		p = player(11, 1220); a = mob(p, 240); a.speed = 118; assert PhantomMageRetreat.act(p, now); p.moving = false; now += 3500; PhantomMageRetreat.act(p, now); now += 6000; a.x = p.x + 240; assert !PhantomMageRetreat.act(p, now) && (p.moves == 1) : "обычного — один раз";
		p = player(11, 1220); a = mob(p, 240); a.speed = 125; assert !PhantomMageRetreat.act(p, now) && (p.moves == 0);
		p = player(11, 1220); mob(p, 240).speed = 88; p.casting = true; assert !PhantomMageRetreat.act(p, now) && p.casting : "каст докончить";
		p = player(11, 1220); mob(new Player(), 100).speed = 88; assert !PhantomMageRetreat.act(p, now) : "чужой моб";
		// Достал и бьёт: после второго удара отойти, даже если выигрыш мал, и выпить зелье.
		p = player(11, 1220); a = mob(p, 100); a.speed = 125; p.target = a; step(p); assert !PhantomMageRetreat.act(p, now) && (p.potion == 65);
		p.hp = 95; step(p); assert !PhantomClassCards.beaten(p); p.hp = 88; step(p); assert PhantomClassCards.beaten(p);
		assert PhantomMageRetreat.act(p, now) && (p.moves == 1) && (p.potion == 85) && !PhantomClassCards.beaten(p) : p.potion;
		p.moving = false; a.dead = true; now += 4000; PhantomMageRetreat.act(p, now); PhantomMageRetreat.act(p, now); assert p.potion == 40 : "порог хилки прежний";
		// Удары с большими перерывами подряд не идут.
		p = player(11, 1220); step(p); p.hp = 90; step(p); now += 20000; p.hp = 80; step(p); assert !PhantomClassCards.beaten(p);
		// Счёт отходов — на моба, а не на всю охоту: перебил того, от кого отходил, и со следующим всё заново, хоть пауза и короче двенадцати секунд.
		p = player(11, 1220); int moves = 0;
		for (int i = 0; i < 5; i++) { a = mob(p, p.x + 240); a.speed = 118; p.target = a; now += 6000; assert PhantomMageRetreat.act(p, now) && (p.moves == ++moves) : "моб " + i; p.moving = false; p.x = 0; now += 3500; PhantomMageRetreat.act(p, now); a.x = 240; now += 6000; assert !PhantomMageRetreat.act(p, now) : "от обычного — один раз"; a.dead = true; now += 1000; PhantomMageRetreat.act(p, now); }
		// Начальный маг — по тем же порогам (автор, 2026-12-27): заранее от моба ближе 250, после двух ударов отбежать и выпить зелье.
		p = player(10, 1177); a = mob(p, 260); a.speed = 118; assert (PhantomClassCards.keepAway(p) == 250) && (PhantomClassCards.edge(p) == 10) && !PhantomMageRetreat.act(p, now); a.x = 240; assert PhantomMageRetreat.act(p, now);
		p = player(10, 1177); a = mob(p, 100); a.speed = 125; p.target = a; step(p); p.hp = 95; step(p); assert !PhantomClassCards.beaten(p); p.hp = 88; step(p); assert PhantomClassCards.beaten(p) && PhantomMageRetreat.act(p, now) && (p.potion == 85) : p.potion;
		// Воин от моба не бегает.
		p = player(0, 3); mob(p, 100); assert !PhantomMageRetreat.applies(p) && (PhantomClassCards.keepAway(p) == 0) && (PhantomClassCards.potion(p, 40) == 50) && (PhantomClassCards.potion(player(10, 1177), 40) == 40);
	}

	static void fighter()
	{
		Player p = player(0, 3); final Monster a = mob(null, 100); p.target = a; step(p); assert p.skills.equals(List.of(3)) : "удар в начале боя";
		a.hp = 26; step(p); assert p.skills.equals(List.of(3)); a.hp = 25; step(p); assert p.skills.isEmpty() : "почти мёртвого — рукой";
		p.target = mob(null, 200); step(p); assert p.skills.equals(List.of(3));
		// Дерётся с игроком: ни каста бафа, даже если цели в этот миг нет, ни трупов.
		Player q = player(18, 3, 77); assert !PhantomClassCards.act(q, now, true); final Player enemy = new Player(); enemy.foe = true; q.target = enemy; assert !PhantomClassCards.act(q, now, false); enemy.foe = false; assert PhantomClassCards.act(q, now, false) : "прохожий не враг";
		// Против игрока — вся очередь: выбирают из неё там, где дерутся, и запас на Spoil там ни к чему. Товарищ по пати в цели — не враг.
		q = player(10, 1184, 1177, 1147); q.target = enemy; assert queue(q).equals(List.of(1184, 1177, 1147)) : q.skills; q.target = mob(null, 550); assert queue(q).equals(List.of(1177)); q.party = new Party(List.of(q)); q.target = enemy; assert queue(q).equals(List.of(1177)); enemy.foe = true; assert queue(q).size() == 3; enemy.foe = false;
		q = player(54, 100); q.spoil = 9; PhantomClassCards.setup(q, List.of(100)); q.mp = 20; q.target = enemy; assert queue(q).equals(List.of(100));
		// Очередь мага в паузе пуста, но он всё ещё маг; взялся за посох — уже нет.
		q = player(11, 1160, 1220); q.target = mob(null, 300); step(q); q.casting = true; q.cast = 1160; step(q); assert q.skills.isEmpty() && PhantomClassCards.waits(q); assert !PhantomClassCards.waits(new Player());
		// Общая сверка успела вписать в очередь прежние удары — сборка их не запоминает и убирает.
		q = player(2, 1, 6); q.spoil = 1; q.skills.addAll(List.of(99, 98)); PhantomClassCards.setup(q, List.of(1, 6)); assert q.skills.equals(List.of(1, 6)) : q.skills; q.target = mob(null, 100); assert queue(q).equals(List.of(1, 6)) : q.skills;
		// Дуэль, стадион и босс: очередь целиком, и порядок там ставят другие.
		p.target = a; step(p); assert p.skills.isEmpty(); p.duel = true; step(p); assert p.skills.equals(List.of(3)); p.skills.add(9); step(p); assert p.skills.contains(9); p.duel = false; step(p); assert p.skills.isEmpty();
		// Свои бафы — между мобами, когда никто не бьёт.
		p = player(18, 3, 77); assert PhantomClassCards.act(p, now, false) && PhantomSupport.buffs.equals(List.of(77)); PhantomSupport.on.add(77); assert !PhantomClassCards.act(p, now, false) : "висит"; PhantomSupport.on.clear();
		PhantomHunterManager.danger = true; assert !PhantomClassCards.act(p, now, false); PhantomHunterManager.danger = false; final Monster b = mob(p, 50); p.target = b; assert !PhantomClassCards.act(p, now, false) : "уже дерётся";
		p.target = null; p.casting = true; assert !PhantomClassCards.act(p, now, false); p.casting = false; p.peace = true; assert !PhantomClassCards.act(p, now, false); assert !PhantomClassCards.act(player(10, 1177), now, false) : "у мага таких нет";
	}

	/** Сверка раз в полсекунды ловит нового моба между тактами охотника, а когда такты кончились — отдаёт очередь целиком. */
	static void beat()
	{
		Player p = player(0, 3); final Monster a = mob(null, 100); a.hp = 10; p.target = a; step(p); assert p.skills.isEmpty();
		p.target = mob(null, 100); ThreadPool.beat.run(); assert p.skills.equals(List.of(3)) : p.skills;
		// Добил моба — сверка сразу, а не через полсекунды: автобой к тому времени уже ткнул бы в нового.
		final Player m = player(0, 3); final Monster dying = mob(m, 100); dying.hp = 10; m.target = dying; assert queue(m).isEmpty();
		dying.dead = true; Containers.last.consumer.accept(new OnCreatureDeath(m, dying)); assert m.skills.equals(List.of(3)) : m.skills;
		// Тактов нет шесть секунд: дуэль, дорога, ивент. Сидящий отдыхает на споте, его не трогает.
		p = player(0, 3); p.target = a; a.hp = 10; World.mobs.add(a); step(p); now += 6000; p.sitting = true; ThreadPool.beat.run(); assert p.skills.isEmpty(); p.sitting = false; ThreadPool.beat.run(); assert p.skills.isEmpty() && PhantomClassCards.released(p) : "дорога не отменяет порог добивания";
		p.target = null; now += 500; ThreadPool.beat.run(); assert p.skills.equals(List.of(3)) : "между мобами очередь вернулась не целиком"; p.target = a; step(p); assert p.skills.isEmpty();
		// Такт охотника прошёл мимо охоты — отдаёт сразу; был охотой — нет.
		PhantomClassCards.settle(p, now); assert p.skills.isEmpty(); now += 2000; p.target = null; PhantomClassCards.settle(p, now); assert p.skills.equals(List.of(3)); p.target = a; step(p); now += 2000; PhantomClassCards.hunts(p, now); PhantomClassCards.settle(p, now); assert p.skills.isEmpty() : "призывал или лечил слугу: охота идёт";
		// Маг с посохом и маг в паузе: отдаёт и очередь, и посох.
		Player c = player(15, 1177); c.learned.get(1177).magicLevel = 14; Monster old = mob(c, 100); old.level = 40; c.target = old; step(c); assert c.skills.isEmpty() && c.actions.contains(2) && !PhantomClassCards.waits(c); PhantomClassCards.release(c); assert c.skills.equals(List.of(1177)) && c.actions.isEmpty();
		c = player(14, 1558); c.servitor = new Summon(); c.target = mob(null, 500); step(c); assert c.skills.isEmpty() && PhantomClassCards.waits(c); PhantomClassCards.release(c); assert c.skills.isEmpty() && PhantomClassCards.waits(c) && c.actions.isEmpty() : "пошёл с посохом вместо слуги"; c.target = null; ThreadPool.beat.run(); assert c.skills.equals(List.of(1558)) && !PhantomClassCards.waits(c); c.target = mob(null, 500);
		c.actions.add(2); step(c); assert !c.actions.contains(2) : "посох остался от прошлого моба, а никто уже не бьёт";
		step(p); PhantomClassCards.forget(p); p.target = a; ThreadPool.beat.run(); assert p.skills.isEmpty() : "героя забрал хозяин";
	}

	/** Вторая независимая проверка, 2026-12-27: то, чего общий стенд (test_class_minute) не видит. */
	static void second()
	{
		// Пантера рыцаря — не голем мастера: ради маны на неё танк не садится.
		Player p = player(6, 3); p.panther = 70; p.mp = 50; assert PhantomClassCards.mana(p) == null; p.golem = 70; assert tired(p);
		// Лучник: садится, когда маны нет и на десять выстрелов, умения не трогают маны на двадцать. Арбалет её не тратит. То же и без ключа.
		p = player(9, 56); p.bow = true; p.weapon = new Weapon(); p.weapon.mp = 2; p.learned.get(56).mp = 10; PhantomClassCards.setup(p, List.of(56)); p.target = mob(null, 500); p.mp = 21; assert !tired(p) : "рано"; p.mp = 19; assert tired(p) && (PhantomClassCards.mana(p).stand() == 0.9);
		p.mp = 50; assert queue(p).equals(List.of(56)); p.mp = 49; assert queue(p).isEmpty(); PhantomHuntersConfig.HUNTER_CLASS_CARDS = false; p.mp = 19; assert tired(p) : "и без карточек"; PhantomHuntersConfig.HUNTER_CLASS_CARDS = true; p.weapon.mp = 0; assert !tired(p);
		// Все заклинания отстали: стрелять нечем, и отходить от моба незачем. В пати отходит к танку.
		p = player(15, 1177); p.learned.get(1177).magicLevel = 14; Monster a = mob(p, 100); a.level = 40; p.target = a; step(p); assert (PhantomClassCards.keepAway(p) == 0) && !PhantomMageRetreat.applies(p); PhantomHuntersConfig.HUNTER_MAGE_RETREAT = true; assert !PhantomMageRetreat.applies(p); PhantomHuntersConfig.HUNTER_MAGE_RETREAT = false; p.party = new Party(List.of(p)); assert PhantomClassCards.keepAway(p) == 250;
		// Между мобами остаётся при посохе; нежить встречает своим ударом.
		p.party = null; p.target = null; step(p); assert p.actions.contains(2);
		// Труп — только своего моба; заспойленный — лишь когда спойлера рядом нет. Каст не пошёл — цель прежняя.
		p = player(11, 1220, 1151); p.hp = 70; a = mob(null, 200); a.dead = true; assert !PhantomClassCards.act(p, now, false) : "чужой"; a.dead = false; p.target = a; step(p); a.dead = true; p.target = null; step(p); final Player spoiler = new Player(); World.players.add(spoiler); a.spoiled = true; a.spoiler = spoiler; assert !PhantomClassCards.act(p, now, false) : "спойлеру ещё собирать"; spoiler.x = 5000; assert PhantomClassCards.act(p, now, false) && (p.cast == 1151) && (p.castAt == a);
		p = player(12, 1220, 1151); p.hp = 70; a = mob(p, 200); p.target = a; step(p); a.dead = true; step(p); assert PhantomClassCards.act(p, now, false) && (p.cast == 1151) : "и после второй профессии";
		// Удары прошлого боя не в счёт; Body To Mind — не удар.
		p = player(11, 1220, 1157); step(p); p.hp = 95; step(p); p.hp = 90; step(p); assert PhantomClassCards.beaten(p); now += 9000; assert !PhantomClassCards.beaten(p);
		p.learned.get(1157).hpConsume = 9; p.casting = true; p.cast = 1157; step(p); p.hp = 80; p.casting = false; step(p); p.casting = true; step(p); p.hp = 70; p.casting = false; step(p); assert !PhantomClassCards.beaten(p) : "HP отдал сам";
		// Переливает до 60 % маны: и после каста, и пока умение на откате.
		p = player(11, 1220, 1157); p.mp = 15; assert !PhantomClassCards.heals(p, false, now) && PhantomClassCards.converts(p, true); p.mp = 25; p.disabled.add(1157); assert !PhantomClassCards.heals(p, false, now) && PhantomClassCards.converts(p, false) : "откат — ждёт, а не берёт моба"; p.disabled.clear(); p.cast = 0; assert PhantomClassCards.converts(p, false) && (p.cast == 1157); p.mp = 60; assert !PhantomClassCards.converts(p, false); p.mp = 25; assert !PhantomClassCards.converts(p, false) : "кончил — значит кончил";
		// Атаку посохом без автобоя ставят другие: спор за моба, пати. Сверка её не трогает, даже если с прошлого боя осталась автоатака. С автобоем — снимает: её вернул сервер после каста.
		for (boolean left : new boolean[] {false, true}) for (boolean auto : new boolean[] {false, true})
		{
			p = player(11, 1220); a = mob(null, 500); p.target = a; step(p); p.auto = auto; p.actions.clear(); if (left) p.actions.add(2); p.intention = Intention.ATTACK; ThreadPool.beat.run(); assert (p.intention == Intention.ATTACK) == !auto : "автобой " + auto + ", автоатака " + left; assert p.actions.contains(2) == (left && !auto);
		}
		// Слугу с откатом в полтора часа и в пати до боя не тратит.
		p = player(11, 1220); p.party = new Party(List.of(p)); final Skill kat = new Skill(1111, "NONE", 0, 0, 0); kat.reuse = 5400000; assert PhantomClassCards.savesServitor(p, kat) : "сборы, дорога"; p.combat = true; assert !PhantomClassCards.savesServitor(p, kat); p.combat = false; kat.reuse = 5000; assert !PhantomClassCards.savesServitor(p, kat);
		// Призыватель: карточка и после третьей профессии; в пати паузу заполняет прежними, а пока бой ведёт слуга — нет.
		for (int id : new int[] {14, 28, 41, 96, 104, 111}) { p = player(14, 1558); p.classId = id; assert PhantomClassCards.servitorHeal(p) == 60 : id; }
		p = player(14, 1558, 1220); p.servitor = new Summon(); a = mob(p, 500); p.target = a; p.disabled.add(1558); assert queue(p).equals(List.of(1558)) : p.skills; p.party = new Party(List.of(p)); assert queue(p).equals(List.of(1558, 1220)) : p.skills;
		// Будущий профет с мечом: карточка мага не для него, в очередь заклинаний не вернёт.
		p = player(15, 1177, 1031); p.mage = false; p.sword = true; p.skills.clear(); PhantomClassCards.setup(p, List.of()); p.target = mob(null, 100); assert queue(p).isEmpty() && (PhantomClassCards.card(p) == null) && !PhantomClassCards.names(p, 1177); p.mage = true; assert PhantomClassCards.card(p) != null;
		// Ключ выключили посреди боя: такт собирает автобой заново, сверка до него не ждёт. Включили — карточка снова есть.
		p = player(14, 1558, 1220); p.servitor = new Summon(); p.target = mob(null, 500); step(p); assert p.skills.isEmpty(); PhantomHuntersConfig.HUNTER_CLASS_CARDS = false; ThreadPool.beat.run(); assert p.skills.size() == 2 : p.skills; final int built = PhantomHunterOutfit.rebuilt; step(p); step(p); assert PhantomHunterOutfit.rebuilt == built + 1; assert (PhantomClassCards.servitorPain(p) == 0) && (PhantomClassCards.painSkill(p) == 1262) : "включённое надо чем-то снять"; PhantomHuntersConfig.HUNTER_CLASS_CARDS = true; step(p); assert p.skills.isEmpty() : "включили — снова ждёт слугу";
	}

	static boolean tired(Player p) { final PhantomClassCards.Mana mana = PhantomClassCards.mana(p); return (mana != null) && PhantomClassCards.tired(p, mana); }

	static void rest()
	{
		// Воину и танку мана не нужна, певцу — только в пати, спойлеру — на спойл, если так велит карточка, мастеру — на голема.
		Player p = player(0, 3); p.mp = 0; assert !tired(p); p.tank = true; p.party = new Party(List.of(p)); assert !tired(p) : "танк в пати";
		p = player(21, 3); p.bard = true; p.mp = 5; assert !tired(p) : "певец один"; p.party = new Party(List.of(p)); assert tired(p);
		p = player(53, 3); p.spoil = 12; p.mp = 23; assert tired(p) && (PhantomClassCards.mana(p).stand() == 0.9); p.mp = 25; assert !tired(p); p.spoil = 4; assert PhantomClassCards.mana(p).stand() == 0.32 : "полная мана ему ни к чему";
		p = player(54, 3); p.spoil = 12; p.mp = 23; assert tired(p); p = player(55, 3); p.spoil = 12; p.mp = 0; assert !tired(p) : "Bounty Hunter ради Spoil не садится";
		p = player(57, 3); p.golem = 50; p.mp = 49; assert tired(p) && (PhantomClassCards.mana(p).stand() == 0.6); p.golem = 0; assert !tired(p) : "голем стоит рядом";
		p.golem = 50; p.spoil = 12; assert PhantomClassCards.mana(p).stand() == 0.6 : "мастер копит на голема";
		p = player(12, 1177); p.mp = 29; assert tired(p) : "магу без карточки — прежний порог";
		// В пати садится до общего привала: на 25 % маны он остановил бы всю пачку.
		p = player(11, 1220); p.party = new Party(List.of(p)); p.mp = 29; assert tired(p); p.mp = 31; assert !tired(p); p.party = null; p.mp = 25; assert !tired(p) : "один — по расчёту на моба";

		// Маг: ниже 20 %, но не когда маны хватит ещё на моба или вот-вот уровень.
		p = player(11, 1220); p.mp = 25; assert !tired(p); p.mp = 19; assert tired(p);
		p = player(10, 1177); p.mp = 25; assert !tired(p); p.mp = 19; assert tired(p) : "сам ещё не знает — на четыре удара";
		Monster a = mob(null, 300); p.mp = 60; p.target = a; step(p); p.mp = 45; a.dead = true; step(p); p.mp = 16; assert !tired(p) : "на моба уходит 15"; p.mp = 14; assert tired(p);
		p.exp = 9000; step(p); p.exp = 10500; step(p); assert tired(p) == false : "до уровня один моб"; p.mp = 9; assert tired(p) : "нечем ударить и раза";
		p.level = 12; p.mp = 14; assert !tired(p); p.level = 14; assert tired(p) : "до уровня далеко";

		// Порог HP: воин с карточкой — 60 %, прежний порог выше — остаётся.
		assert (PhantomClassCards.restHp(player(0, 3), 0.45) == 0.6) && (PhantomClassCards.restHp(player(10, 1177), 0.45) == 0.45) && (PhantomClassCards.restHp(player(2, 3), 0.45) == 0.45);

		// Побит — сперва хил, и до 70 %: автобой не лезет к новому мобу между двумя хилами.
		p = player(10, 1177, 1216); PhantomSupport.heals = 9; p.hp = 38; assert PhantomClassCards.heals(p, true, now) && !p.auto && PhantomSupport.healed.contains(1216);
		p.casting = true; assert PhantomClassCards.heals(p, true, now); p.casting = false; p.hp = 60; assert PhantomClassCards.heals(p, false, now) : "начал — долечись"; p.hp = 71; assert !PhantomClassCards.heals(p, false, now);
		p.hp = 60; assert !PhantomClassCards.heals(p, false, now) : "царапина"; p.casting = true; assert !PhantomClassCards.heals(p, true, now) : "кастует не хил"; p.casting = false;
		PhantomSupport.heals = 0; assert !PhantomClassCards.heals(p, true, now) : "нечем — пусть садится";

		// Воин садится через Relax, маг просто садится.
		p = player(0, 3, 226); PhantomClassCards.sit(p, true); assert p.sitting && p.relaxed; p = player(0, 3, 226); PhantomClassCards.sit(p, false); assert p.sitting && !p.relaxed;
		p = player(10, 1177, 226); PhantomClassCards.sit(p, true); assert p.sitting && !p.relaxed; p = player(0, 3); PhantomClassCards.sit(p, true); assert p.sitting;
	}

	/** Без ключа — ни одного нового правила. */
	static void off()
	{
		PhantomHuntersConfig.HUNTER_CLASS_CARDS = false;
		Player p = player(10, 1184, 1177, 1147); assert p.skills.equals(List.of(1184, 1177, 1147)); p.target = mob(p, 200); step(p); assert p.skills.size() == 3;
		assert !PhantomMageRetreat.applies(p) && !PhantomClassCards.beaten(p) && !PhantomClassCards.act(p, now, false) && !PhantomClassCards.heals(p, true, now) && (PhantomClassCards.restHp(p, 0.45) == 0.45) && (PhantomClassCards.potion(p, 40) == 40);
		p.mp = 29; assert tired(p); p = player(21, 3); p.bard = true; p.mp = 5; assert tired(p) : "певец — всегда"; p = player(4, 3); p.tank = true; p.mp = 5; assert !tired(p); p.party = new Party(List.of(p)); assert tired(p) : "танк в пати";
		p = player(0, 3, 226); PhantomClassCards.sit(p, true); assert p.sitting && !p.relaxed;
	}
}
"""


if __name__ == "__main__":
    unittest.main()
