# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Кто бьёт умениями, а кто оружием (PhantomHunterOutfit.caster), и сборка автобоя новых веток (раздел 1.8 списка работ).

Главная проверка (table): у прежних 28 веток на каждой ступени класса заряд, запас маны, автоатака и очередь ударов те же, что были при isMageClass()."""
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

from tests.guest_stub import with_guests

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
COMBOS = ROOT / "phantoms/ct26_highfive/dist/game/data/L2HubClassCombos.xml"
OUTFIT = (JAVA / "PhantomHunterOutfit.java").read_text(encoding="utf8")

# Ступени 28 веток охотников и вид оружия из их наборов (L2HubPhantoms.xml): второе число — магическое ли оно.
OLD = {
    "0,1,2,88": ("DUAL", "SWORD"), "0,1,3,89": ("POLE", "SWORD"), "0,4,5,90": ("SWORD",), "0,4,6,91": ("SWORD",), "0,7,8,93": ("DAGGER", "SWORD"),
    "0,7,9,92": ("BOW", "SWORD"), "18,19,20,99": ("SWORD",), "18,22,23,101": ("DAGGER", "SWORD"), "18,22,24,102": ("BOW", "SWORD"), "31,32,33,106": ("SWORD",),
    "31,35,36,108": ("DAGGER", "SWORD"), "31,35,37,109": ("BOW", "SWORD"), "44,45,46,113": ("SWORD", "DUALFIST"), "44,47,48,114": ("DUALFIST",),
    "53,54,55,117": ("BLUNT",), "53,56,57,118": ("BLUNT",), "123,125,127,131": ("ANCIENTSWORD", "SWORD"), "124,126,130,134": ("CROSSBOW", "SWORD"),
    "10,11,12,94": ("*BLUNT", "*SWORD"), "10,11,13,95": ("*BLUNT", "*SWORD"), "10,11,14,96": ("*BLUNT", "*SWORD"), "10,15,16,97": ("*BLUNT",),
    "25,26,27,103": ("*BLUNT", "*SWORD"), "25,26,28,104": ("*BLUNT", "*SWORD"), "25,29,30,105": ("*BLUNT",), "38,39,40,110": ("*BLUNT", "*SWORD"),
    "38,39,41,111": ("*BLUNT", "*SWORD"), "38,42,43,112": ("*BLUNT",),
}
# Новые ветки: класс, оружие → кастер, запас маны, очередь ветерана на 85-м (одиночные и массовые вместе, ключ HunterAreaSkills выключен).
NEW = [
    ("15", "BLUNT", False, 5, ""), ("50", "BLUNT", False, 5, "260,927"), ("15", "*BLUNT", True, 20, "1031"),
    ("17", "BLUNT", False, 20, ""), ("98", "BLUNT", False, 20, ""), ("98", "*BLUNT", True, 20, "1031"), ("98", "", False, 20, ""),
    ("51", "BLUNT", False, 20, "260,927"), ("51", "DUAL", False, 20, "927"), ("115", "BLUNT", False, 20, "260,927"), ("116", "SWORD", False, 20, "927"), ("116", "*SWORD", True, 20, "260,927,1245"),
    ("21", "SWORD", False, 20, "986,98"), ("100", "SWORD", False, 20, "986,98"), ("34", "DUAL", False, 20, "986,408"), ("107", "DUAL", False, 20, "986,408"),
    ("128", "RAPIER", False, 5, "505,506,504"), ("133", "RAPIER", False, 5, "505,506,504"), ("132", "SWORD", False, 5, "1436"), ("126", "RAPIER", False, 5, "505,506,504"),
]


def block(start, end):
    a = OUTFIT.index(start)
    return OUTFIT[a:OUTFIT.index(end, a)]


def method(signature):
    a = OUTFIT.index("\t" + signature)
    return OUTFIT[a:OUTFIT.index("\n\t}", a) + 3]


def run(source):
    roots = list((ROOT / "runtime").glob("jdk-*"))
    if os.environ.get("JAVA_HOME"):
        roots.insert(0, Path(os.environ["JAVA_HOME"]))
    exe = "java.exe" if os.name == "nt" else "java"
    java = next((root / "bin" / exe for root in roots if (root / "bin" / exe).is_file()), None)
    if java is None:
        raise unittest.SkipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
    with tempfile.TemporaryDirectory() as tmp:
        file = Path(tmp) / "Check.java"
        file.write_bytes(with_guests(source).encode())
        done = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)], timeout=120, encoding="utf8", errors="replace", capture_output=True)
    if done.returncode:
        raise AssertionError((done.stdout + done.stderr)[-4000:])


def stand():
    body = "\n".join([
        block("\t/** Prophet, Overlord, Warcryer и их третьи ступени", "\tstatic int shotId(Player player, boolean mage)"),
        *(method(s) for s in ("static int shotId(Player player, boolean mage)", "private static int shotId(boolean mage", "private static int weaponId(", "private static int weaponGrade(",
                              "static void syncShots(", "static void retune(", "private static void swapShots(", "private static int perCast(", "private static boolean isRanged(", "private static ItemTemplate spareWeapon(", "static long weaponSupplies(Player player, ItemTemplate weapon)", "private static long ammoReserve(ItemTemplate weapon,", "static void partySupplies(", "static void giveSupplies(", "private static boolean profession(", "private static void setupCombat(Player player)", "private static void setupCombat(Player player, boolean profession)", "private static List<Skill> attackList(",
                              "private static List<Skill> autoAttacks(", "static boolean isCaster(", "static void keepOwn(", "static void rearm(", "private static boolean kit(", "private static boolean preferred(", "static int wornGrade(", "static boolean npcOnly(")),
        "\n".join(re.findall(r"\tprivate static final java\.util\.\S+ (?:NPC_WEAPON_NAMES|MON_ICON) = .*", OUTFIT)),
        "\n".join(re.findall(r"\tprivate static final int (?:MANA_STOCK_CASTER|MANA_STOCK_OTHER|LONG_REUSE|CHARGED_SLOTS|SHOT_RESERVE|AMMO_RESERVE) = \d+;", OUTFIT)),
    ])
    old = "".join(f'old("{chain}", "{weapon}");' for chain, weapons in OLD.items() for weapon in weapons)
    new = "".join(f'fresh({cid}, "{weapon}", {str(caster).lower()}, {mana}, "{queue}");' for cid, weapon, caster, mana, queue in NEW)
    return WORLD.replace("/* таблица */", old).replace("/* новые */", new).replace("/* снаряжение */", body)


class ClassCombatTest(unittest.TestCase):
    def test_own_weapon_is_remembered(self):
        """Проклятое в руку, своё в сумку: номер своего берётся до подбора, а пишется только после удачного."""
        manager = (Path(__file__).resolve().parents[2] / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom/PhantomHunterManager.java").read_text(encoding="utf-8")
        cursed = manager[manager.index("\tprivate void cursed(Hunter hunter, Player player, long now)"):]
        cursed = cursed[:cursed.index("\n\t}\n")]
        order = [cursed.index(part) for part in ("final Item own = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);", "player.doPickupItem(weapon);\n\t\t\tif (player.isCursedWeaponEquipped())\n\t\t\t{\n\t\t\t\tPhantomHunterOutfit.keepOwn(player, own);")]
        self.assertEqual(order, sorted(order))

    def test_branches(self):
        self.assertEqual(len(OLD), 28)
        run(stand())

    def test_weapon_in_hand(self):
        """С карточками классов (раздел 4.251) удары не под то, что в руках, и заклинания воину в очередь не встают — у любой ветки; сменил оружие — очередь новая."""
        run(stand().replace("public static void main(", "public static void before(").replace("static void fresh(", CARDS + "\n\tstatic void fresh(", 1)
            .replace("static boolean on;", "static boolean on = true;"))

    def test_dyes(self):
        """Саппорту с оружием — тату воина: набор поддержки снимает 8 STR. С посохом — прежний."""
        kits = (JAVA / "PhantomClassKits.java").read_text(encoding="utf8")
        start = kits.index("\tstatic int[] dyePlan(")
        run(DYES.replace("/* план */", kits[start:kits.index("\n\t}", start) + 3]))

    def test_npc_weapons_same_as_generator(self):
        """Список оружия NPC у ядра и генератора один, и в нём Elrokian Trap: носящий её меняет первой покупкой."""
        def names(text):
            return set(re.findall(r'"([^"]+)"', text))
        tool = (ROOT / "tools/fake_players.py").read_text(encoding="utf8")
        core = names(re.search(r"NPC_WEAPON_NAMES = java\.util\.Set\.of\((.*)\);", OUTFIT)[1])
        self.assertEqual(core, names(re.search(r"^NPC_WEAPON_NAMES = frozenset\(\{(.*)\}\)", tool, re.M)[1]))
        self.assertIn("Elrokian Trap", core)

    def test_no_mage_class_in_combat(self):
        """isMageClass() остаётся только там, где речь о теле или бафах, а не о способе боя."""
        allowed = {"PhantomBufferSets.java", "PhantomSupport.java", "PhantomNear.java", "PhantomThanatos.java", "PhantomHunterOutfit.java"}
        found = {p.name for p in JAVA.glob("*.java") if "isMageClass()" in p.read_text(encoding="utf8")}
        # Для дудочки важна профессия. Бафер с молотком зовёт ту же птицу, что и с посохом.
        pets = (JAVA / "PhantomPets.java").read_text(encoding="utf8")
        self.assertEqual(pets.count("isMageClass()"), 1)
        self.assertIn("isMageClass()", pets[pets.index("static int babyCollar("):pets.index("private static boolean summoner(")])
        self.assertLessEqual(found, allowed | {"PhantomPets.java"})
        code = [line.strip() for line in OUTFIT.splitlines() if "isMageClass()" in line and "*" not in line.split("isMageClass")[0]]
        self.assertEqual(len(code), 3, code)  # сам caster, «саппорт с оружием» и «заклинание ему не удар»

    def test_combos(self):
        """Связки шести новых веток: только то, что в игре можно нажать; генератор и файл согласованы."""
        combos = dict(re.findall(r'<class id="(\d+)" attacks="([\d,]+)"', COMBOS.read_text(encoding="utf8")))
        tool = (ROOT / "tools/class_combos.py").read_text(encoding="utf8")
        fixed = eval(re.search(r"^CHECKED = (\{.*\})$", tool, re.M)[1])
        self.assertEqual(set(fixed), {98, 100, 107, 115, 116, 117, 132, 133})
        for cid, ids in fixed.items():
            self.assertEqual(combos.get(str(cid)), ",".join(map(str, ids)) or None)
        self.assertEqual(len(combos), 35)


DYES = r"""
import java.util.*;
class Check
{
	/* план */
	public static void main(String[] args)
	{
		for (int id : new int[] {17, 98, 51, 115, 52, 116})
		{
			assert Arrays.equals(dyePlan(new Player(id, true)), new int[] {1}) : id;
			assert Arrays.equals(dyePlan(new Player(id, false)), new int[] {4}) : id;
		}
		assert dyePlan(new Player(97, false))[0] == 4 && dyePlan(new Player(90, false))[0] == 2 && dyePlan(new Player(94, false))[0] == 3 && dyePlan(new Player(88, false))[0] == 1;
	}
}
class Settings { static final int[] FIGHTER = {1}, TANK = {2}, MAGE = {3}, SUPPORT = {4}; }
record PlayerClass(int id) { int level() { return 2; } int getId() { return id; } boolean isMage() { return id == 94; } }
record Player(int id, boolean armed) { PlayerClass getPlayerClass() { return new PlayerClass(id); } }
class PhantomHunterOutfit { static boolean armedSupport(Player p) { return p.armed(); } }
class PhantomCompat { static boolean hennaAllowed(Player p, int id) { return true; } }
"""


CARDS = r"""
	static List<Integer> queue(int classId, String weapon, int... more)
	{
		final Player p = player(classId, weapon);
		p.learn(70, 5000, null, true); p.learn(29, 60, "DUALFIST", false);
		setupCombat(p);
		return p.use.skills;
	}

	public static void main(String[] args)
	{
		assert queue(0, "SWORD").equals(List.of(3)) && queue(0, "BOW").equals(List.of(56)) && queue(0, "DAGGER").equals(List.of(16)) : queue(0, "SWORD");
		assert queue(44, "DUALFIST").equals(List.of(29)) && queue(1, "POLE").isEmpty() : "нечем — бьёт рукой";
		assert queue(31, "SWORD").equals(List.of(3)) : "Drain Health воину ни к чему";
		assert queue(11, "*BLUNT").contains(1031) && queue(11, "*BLUNT").contains(70) : "магу заклинания остаются";
		Player p = player(128, "RAPIER"); setupCombat(p); assert p.use.skills.equals(List.of(505, 506, 504)) : "у веток со своим оружием всё по-прежнему";
		p = player(34, "DUAL"); setupCombat(p); assert p.use.skills.equals(List.of(986, 408)) : p.use.skills;
		p = player(7, "SWORD"); setupCombat(p); p.weapon = new Item("BOW", 1, 90); retune(p); assert p.use.skills.equals(List.of(56)) : p.use.skills;
		p.use.skills.add(9); retune(p); assert p.use.skills.contains(9) : "то же оружие";
		p = player(98, "BLUNT"); p.learn(1230, 50, "BOW", true); p.learn(16, 40, "DAGGER", false); p.profession = "bishop"; setupCombat(p); retune(p); assert p.use.skills.equals(List.of(1031, 1230, 16)) : "напарник по профессии";

		// Благословенные не по карману — обычные; что лежит в сумке, то и бьёт.
		p = player(10, "*BLUNT"); bag = new HashMap<>(); budget = 100000; assert shotId(p) == SPIRITSHOTS[3];
		budget = 50; assert shotId(p) == PLAIN_SPIRITSHOTS[3]; bag.put(SPIRITSHOTS[3], 7L); assert shotId(p) == SPIRITSHOTS[3] : "сперва своё";
		bag.clear(); budget = 100000; bag.put(PLAIN_SPIRITSHOTS[3], 300L); assert shotId(p) == PLAIN_SPIRITSHOTS[3] : "добивает то, что есть"; assert shotToBuy(p) == SPIRITSHOTS[3] : "но докупает уже благословенные"; bag.put(PLAIN_SPIRITSHOTS[3], 20L); assert shotId(p) == SPIRITSHOTS[3];
		budget = 50; assert shotToBuy(p) == PLAIN_SPIRITSHOTS[3]; assert ownShot(p, SPIRITSHOTS[3]) && ownShot(p, PLAIN_SPIRITSHOTS[3]) && !ownShot(p, SPIRITSHOTS[2]) && !ownShot(p, SOULSHOTS[3]) : "второй вид своего грейда — не хлам";
		// Посох тратит по два: одного благословенного на заряд не хватит, и держаться за него незачем.
		p.perShot = 2; bag.clear(); bag.put(SPIRITSHOTS[3], 1L); assert shotId(p) == PLAIN_SPIRITSHOTS[3]; bag.put(SPIRITSHOTS[3], 2L); assert shotId(p) == SPIRITSHOTS[3]; p.perShot = 1; bag.put(SPIRITSHOTS[3], 1L); assert shotId(p) == SPIRITSHOTS[3];
		// Благословенные кончились посреди спота: дальше бьёт обычными, если их хватает на заряд, и туда-сюда не щёлкает.
		p.perShot = 2; bag.clear(); bag.put(PLAIN_SPIRITSHOTS[3], 200L); p.shots.clear(); p.shots.add(SPIRITSHOTS[3]); bag.put(SPIRITSHOTS[3], 2L); retune(p); assert p.shots.equals(Set.of(SPIRITSHOTS[3])); bag.put(SPIRITSHOTS[3], 1L); p.shots.clear(); retune(p); assert p.shots.equals(Set.of(PLAIN_SPIRITSHOTS[3])) : p.shots;
		bag.put(PLAIN_SPIRITSHOTS[3], 1L); p.shots.clear(); retune(p); assert p.shots.isEmpty() : "на заряд не хватит — и включать незачем"; p.perShot = 1;
		assert shotToBuy(player(0, "SWORD")) == SOULSHOTS[3] && !ownShot(player(0, "SWORD"), SPIRITSHOTS[3]);
		assert shotId(player(0, "SWORD")) == SOULSHOTS[3];
		final Map<Integer, Long> kept = bag; final long purse = budget;
		// Соски новичка: в оружие без грейда — первыми, свои не хлам и докупаются только на недостачу; с грейдом их не зарядить.
		for (boolean mage : new boolean[] { false, true }) {
			final int novice = mage ? NOVICE_SPIRITSHOT : NOVICE_SOULSHOT, own = (mage ? SPIRITSHOTS : SOULSHOTS)[0];
			final Player rookie = player(mage ? 10 : 0, ""); budget = 100000; bag = new HashMap<>(); bag.put(own, 300L); assert shotId(rookie) == own && shotStock(rookie) == PhantomHuntersConfig.HUNTER_SHOT_COUNT;
			bag.put(novice, 6000L); assert shotId(rookie) == novice && ordinaryShot(rookie) == own && shotToBuy(rookie) == own && ownShot(rookie, own) && shotStock(rookie) == 0 && shotsHeld(rookie) == 6300;
			rookie.shots.clear(); rookie.shots.add(own); retune(rookie); assert rookie.shots.equals(Set.of(novice)) : "награду заметил сам: " + rookie.shots;
			bag.put(novice, 500L); assert shotStock(rookie) == PhantomHuntersConfig.HUNTER_SHOT_COUNT - 500; bag.put(novice, (long) PhantomHuntersConfig.HUNTER_SHOT_COUNT - 50); assert shotStock(rookie) == 0 : "ради полусотни в лавку не идёт";
			// Кончились посреди спота: сервер снял автозаряд, дальше — свои.
			bag.remove(novice); rookie.shots.clear(); retune(rookie); assert rookie.shots.equals(Set.of(own)) : rookie.shots;
			final Player armed = player(mage ? 10 : 0, mage ? "*BLUNT" : "SWORD"); bag.put(novice, 6000L); assert shotId(armed) != novice && shotStock(armed) == PhantomHuntersConfig.HUNTER_SHOT_COUNT;
		}
		bag = kept; budget = purse;

		// Soul Breaker с посохом — чистый маг: заклинания, спиритшоты, без автоатаки. С рапирой — воин, и к соулшотам ему нужны спиритшоты.
		budget = 100000; bag.clear(); bag.put(SPIRITSHOTS[3], 500L); bag.put(SOULSHOTS[3], 500L); p = player(128, "*BLUNT"); setupCombat(p); syncShots(p);
		assert caster(p) && weaponKind(p).equals("STAFF") && p.use.skills.equals(List.of(1436)) && p.use.actions.isEmpty() && p.shots.equals(Set.of(SPIRITSHOTS[3])) : p.use.skills + " " + p.use.actions + " " + p.shots;
		p = player(128, "RAPIER"); PhantomClassCards.both = true; syncShots(p); assert !caster(p) && weaponKind(p).equals("RAPIER") && usesSouls(p) && p.shots.equals(Set.of(SOULSHOTS[3], SPIRITSHOTS[3])) : p.shots; assert ownShot(p, SPIRITSHOTS[3]) && ownShot(p, PLAIN_SPIRITSHOTS[3]) && ownShot(p, SOULSHOTS[3]) : "второй вид — не хлам";
		bag.clear(); giveSupplies(p);
		assert count(p, SPIRITSHOTS[3]) == PhantomHuntersConfig.HUNTER_SHOT_COUNT && count(p, SOULSHOTS[3]) == PhantomHuntersConfig.HUNTER_SHOT_COUNT : "вторые заряды при подъёме";
		bag.clear(); budget = 150; giveSupplies(p);
		assert count(p, PLAIN_SPIRITSHOTS[3]) == PhantomHuntersConfig.HUNTER_SHOT_COUNT && count(p, SPIRITSHOTS[3]) == 0 : "половины на благословенные не хватает";
		bag.clear(); budget = 100000; giveSupplies(p);
		bag.remove(SPIRITSHOTS[3]); p.shots.clear(); syncShots(p); assert p.shots.equals(Set.of(SOULSHOTS[3])); bag.put(PLAIN_SPIRITSHOTS[3], 300L); p.shots.clear(); syncShots(p); assert p.shots.contains(PLAIN_SPIRITSHOTS[3]) : "какие есть"; PhantomClassCards.both = false; p.shots.clear(); syncShots(p); assert p.shots.equals(Set.of(SOULSHOTS[3])) && !ownShot(p, SPIRITSHOTS[3]);
		// Проклятое истекло. Кинжальщик берёт своё, а не добычу того же грейда или старше, как бы она ни лежала в сумке; не знает, какое было, — вид из набора.
		for (int turn = 0; turn < 4; turn++) for (boolean known : new boolean[] {true, false})
		{
			p = player(8, ""); final Item mine = new Item("DAGGER", 4, 1); p.bag.addAll(List.of(mine, new Item("SWORD", 4, 2), new Item("BOW", 5, 3), new Item("*BLUNT", 4, 4))); Collections.rotate(p.bag, turn);
			final PhantomTemplate.Gear gear = new PhantomTemplate.Gear(); gear.rhand = 9001; ItemData.items.put(9001, new ItemTemplate("DAGGER", 3, 9001)); p.kit = List.of(gear);
			if (known) { p.kit = List.of(); keepOwn(p, mine); assert p.vars.saved == 1 : "перезапуск забудет"; }
			rearm(p); assert (p.weapon == mine) && p.vars.isEmpty() : known + " " + turn + ": взял " + (p.weapon == null ? null : p.weapon.template.kind);
		}
		// Своё выпало или стало не по грейду — вид из набора; взятое в клане, с которым и ходил, — своё.
		p = player(8, ""); final Item lent = new Item("DAGGER", 4, 1).loan(); p.bag.addAll(List.of(new Item("SWORD", 5, 2), lent)); keepOwn(p, lent); rearm(p); assert p.weapon == lent : "клановое, но носил его";
		p = player(8, ""); keepOwn(p, new Item("DAGGER", 4, 1)); p.bag.add(new Item("SWORD", 5, 2)); rearm(p); assert (p.weapon.getId() == 2) && p.vars.isEmpty() : "своего больше нет";
		// Номер живёт, пока проклятое в руках, и не всплывает потом; удочка — не оружие.
		p = player(8, ""); p.bag.add(lent); keepOwn(p, lent); p.cursed = true; rearm(p); assert (p.weapon == null) && !p.vars.isEmpty(); p.cursed = false; p.weapon = new Item("SWORD", 4, 2); rearm(p); assert (p.weapon.getId() == 2) && p.vars.isEmpty(); final Item rod = new Item("SWORD", 1, 9); rod.rod = true; keepOwn(p, rod); keepOwn(p, null); assert p.vars.isEmpty();
		assert weaponKind(player(128, "")).isEmpty() && !caster(player(0, "*BLUNT")) : "воину с посохом заклинания ни к чему"; PhantomClassCards.on = false; p = player(128, "*BLUNT"); setupCombat(p); assert caster(p) && p.use.actions.isEmpty() && (shotId(p) == SPIRITSHOTS[3]) && (fightProblem(p) == null) : "посох ему даёт набор, и с выключенными карточками он маг: " + fightProblem(p); p = player(128, ""); p.bag.addAll(List.of(new Item("*BLUNT", 5, 1), new Item("RAPIER", 2, 2))); rearm(p); assert p.weapon.template.kind.equals("RAPIER") : "а из сумки без карточек — рапиру"; PhantomClassCards.on = true;
		// Безоружный Soul Breaker берёт своё, а кастетчику вместо кастета меч не предлагают: без него у него нет ударов.
		p = player(129, ""); p.bag.addAll(List.of(new Item("SWORD", 5, 1), new Item("*BLUNT", 2, 2))); rearm(p); assert p.weapon.template.magic;
		// Не по грейду, взятое в клане и то, что надеть нельзя, — не замена.
		p = player(2, ""); p.bag.addAll(List.of(new Item("DUAL", 6, 1), new Item("DUAL", 5, 2).loan(), new Item("DUAL", 5, 3).broken(), new Item("SWORD", 3, 4))); rearm(p); assert (p.weapon != null) && (p.weapon.getId() == 4) : "взял " + (p.weapon == null ? null : p.weapon.getId());
		goods.clear(); bag = null; final ItemTemplate sword = new ItemTemplate("SWORD", 4, 7001), fist = new ItemTemplate("DUALFIST", 3, 7002), wanted = new ItemTemplate("DUALFIST", 5, 7003); fist.part = wanted.part = BodyPart.LR_HAND; ItemData.items.put(7001, sword); ItemData.items.put(7002, fist); goods.put(7001, 10L); assert spareWeapon(player(48, "DUALFIST"), wanted, 2) == null; goods.put(7002, 10L); assert spareWeapon(player(48, "DUALFIST"), wanted, 2) == fist;
	}
"""


WORLD = r"""
import java.util.*;
import java.util.stream.*;

class Check
{
	static final String OWN_WEAPON = "L2HubOwnWeapon"; static List<PhantomTemplate.Gear> allowedGrades(Player p, PhantomTemplate t) { return p.kit; }
/* снаряжение */
	static final int[] SOULSHOTS = {1835,1463,1464,1465,1466,1467,1467,1467}, SPIRITSHOTS = {3947,3948,3949,3950,3951,3952,3952,3952}, ARROWS = new int[8], BOLTS = {9632,9633,9634,9635,9636,9637,9637,9637};
	static final Integer AUTO_ATTACK_ACTION = 2;
	static final java.util.regex.Pattern JEWEL_SKIP = java.util.regex.Pattern.compile("Event");
	static int mana;
	static void restock(Player p, int id, int stock, boolean free) { if (id == 726) mana = stock; }
	static int ammoId(Player p) { return 0; }
	static void topUp(Player p, int id, int stock) { if (id > 0) bag.merge(id, (long) stock, Math::max); }
	static int potionId(Player p) { return 1060; }
	static int manaId(Player p) { return 726; }
	static void syncPotion(Player p) {}
	static void syncMana(Player p) {}
	static Map<Integer, Long> bag;
	static long budget, RESTOCK_MIN = 100;
	static final int[] PLAIN_SPIRITSHOTS = {2509,2510,2511,2512,2513,2514,2514,2514};
	static long shotBudget(Player p) { return budget; }
	static final int NOVICE_SOULSHOT = 5789, NOVICE_SPIRITSHOT = 5790;
	static long count(Player p, int id) { return bag == null ? (id <= 0) || (id == NOVICE_SOULSHOT) || (id == NOVICE_SPIRITSHOT) ? 0 : 100 : bag.getOrDefault(id, 0L); }
	static long price(int id) { return id == 9634 ? 20 : 1; }
	static long travelReserve(Player p) { return 0; }
	static Skill focusSkill(Player p) { return null; }
	static Map<Integer, Long> goods = new LinkedHashMap<>();
	static Map<Integer, Long> townGoods(Player p) { return goods; }

	static Player player(int classId, String weapon)
	{
		final Player p = new Player(classId);
		p.weapon = weapon.isEmpty() ? null : new Item(weapon, 3, 1000 + weapon.hashCode() % 900);
		// Удары всех новых веток и пара прежних: слоты прежним классам считаем по тем же правилам.
		p.learn(3, 84, "SWORD,BLUNT", false); p.learn(16, 977, "DAGGER", false); p.learn(56, 100, "BOW", false);
		if (p.mage()) { p.learn(1031, 36, null, true); }
		switch (classId)
		{
			case 50, 51, 115, 52, 116 -> { p.skills.remove(1031); p.skills.remove(3); p.learn(1245, 108, null, true); p.learn(260, 2411, "BLUNT", false); p.learn(927, 731, "SWORD,BLUNT,DUAL", false); }
			case 21, 100 -> { p.learn(986, 4640, "SWORD,DUAL", false); p.learn(98, 1554, null, false); }
			case 34, 107 -> { p.learn(986, 4640, "SWORD,DUAL", false); p.learn(408, 1644, "DUAL", false); p.learn(70, 108, null, true); }
			case 126, 128, 132, 133 -> { p.learn(504, 3069, "RAPIER", false); p.learn(505, 5479, "RAPIER", false); p.learn(506, 5180, "RAPIER,DEATH_MARK", false); p.learn(1435, 0, null, true); p.learn(1436, 108, null, true); }
			default -> { }
		}
		if (p.mage()) { p.skills.remove(3); p.skills.remove(16); p.skills.remove(56); }
		if (Set.of(126, 128, 132, 133).contains(classId)) { p.skills.remove(3); p.skills.remove(16); p.skills.remove(56); }
		return p;
	}

	/** Прежняя ветка: каждая ступень со своим оружием и с голыми руками ведёт себя, как при isMageClass(). */
	static void old(String chain, String weapon)
	{
		for (String step : chain.split(","))
		{
			final int classId = Integer.parseInt(step);
			for (String held : List.of(weapon, ""))
			{
				final Player p = player(classId, held);
				final boolean mage = p.mage();
				final int grade = held.isEmpty() ? 0 : 3;
				assert caster(p) == mage : step + held;
				assert shotId(p) == (mage ? SPIRITSHOTS : SOULSHOTS)[grade] : step + held;
				partySupplies(p, true);
				assert mana == (mage ? 20 : 5) : step + held;
				setupCombat(p);
				final List<Skill> attacks = attackList(p, null, false);
				assert p.use.actions.contains(2) == !(mage && !attacks.isEmpty()) : step + held;
				assert p.use.skills.equals(autoAttacks(attacks, mage ? 3 : 2).stream().map(Skill::getId).toList()) : step + held + p.use.skills;
				assert isCaster(p) == (mage && !attacks.isEmpty());
			}
		}
	}

	static void fresh(int classId, String weapon, boolean caster, int stock, String queue)
	{
		final Player p = player(classId, weapon);
		assert caster(p) == caster : classId + weapon;
		assert shotId(p) == (caster ? SPIRITSHOTS : SOULSHOTS)[weapon.isEmpty() ? 0 : 3] : classId + weapon;
		partySupplies(p, true);
		assert mana == stock : classId + weapon + mana;
		setupCombat(p);
		assert p.use.actions.contains(2) == !isCaster(p) && isCaster(p) == (caster && !queue.isEmpty()) : classId + weapon;
		assert p.use.skills.stream().map(String::valueOf).collect(Collectors.joining(",")).equals(queue) : classId + weapon + p.use.skills;
	}

	static ItemTemplate shop(int id, String kind, int grade) { final ItemTemplate i = new ItemTemplate(kind, grade, id); ItemData.items.put(id, i); goods.put(id, 100L + id); return i; }

	public static void main(String[] args)
	{
		/* таблица */
		/* новые */
		// С мечом прежняя ветка камаэля осталась при своём: рапиры в руках нет.
		assert !isRapier(player(125, "SWORD"));
		// Проклятое оружие и удочка о классе не говорят.
		Player p = player(98, "*BLUNT"); p.cursed = true; assert !caster(p);
		p = player(15, "BLUNT"); p.cursed = true; assert caster(p);
		p = player(17, "*BLUNT"); p.weapon.rod = true; assert !caster(p);

		// Купил рапиру или дуалы: автобой собран заново под них. Напарника с пустым автобоем не трогает.
		p = player(132, "SWORD"); setupCombat(p); assert p.use.skills.equals(List.of(1436));
		p.weapon = new Item("RAPIER", 4, 77); syncShots(p); assert p.use.skills.equals(List.of(505, 506, 504)) : p.use.skills;
		p.use.skills.add(9); syncShots(p); assert p.use.skills.contains(9) : "то же оружие — не пересобирать";
		p = player(132, "RAPIER"); syncShots(p); assert p.use.skills.isEmpty() && p.use.actions.isEmpty();
		p = player(17, "*BLUNT"); setupCombat(p); assert !p.use.actions.contains(2); p.weapon = new Item("SWORD", 4, 78); syncShots(p); assert p.use.actions.contains(2);
		p.weapon = new Item("*BLUNT", 4, 79); syncShots(p); assert !p.use.actions.contains(2); p.use.skills.add(9); syncShots(p); assert p.use.skills.contains(9);
		p = player(12, "*BLUNT"); setupCombat(p); p.use.skills.add(9); p.weapon = new Item("*SWORD", 4, 80); syncShots(p); assert p.use.skills.contains(9) : "прежнему классу автобой не пересобирает";

		// Напарник по профессии: в очереди все его удары, дебафы первыми. Смена оружия и общая пересборка её не обрезают.
		p = player(98, "BLUNT"); p.learn(1230, 50, "BOW", true); p.learn(16, 40, "DAGGER", false); p.profession = "bishop"; setupCombat(p); assert p.use.skills.equals(List.of(1031, 1230, 16)) : p.use.skills;
		p.weapon = new Item("SWORD", 4, 81); syncShots(p); setupCombat(p); assert p.use.skills.equals(List.of(1031, 1230, 16)) : p.use.skills;
		p.use.skills.add(9); syncShots(p); assert p.use.skills.contains(9) : "профессии автобой не пересобирает";
		p.profession = null; setupCombat(p); assert p.use.skills.isEmpty() : "обычному — по-прежнему";

		// Самопроверка мира видит чужое оружие, чужой удар в очереди и невключённые заряды.
		p = player(132, "RAPIER"); setupCombat(p); syncShots(p); assert newBranch(p) && (fightProblem(p) == null) : fightProblem(p);
		p.use.skills.add(1436); assert fightProblem(p) == null : "заклинание рапире не помеха"; p.use.actions.clear(); assert fightProblem(p) != null;
		p = player(132, "SWORD"); setupCombat(p); syncShots(p); assert fightProblem(p) != null : "меч вместо рапиры";
		p = player(98, "BLUNT"); setupCombat(p); syncShots(p); assert fightProblem(p) == null; p.use.skills.add(1031); assert fightProblem(p) != null : "заклинание у саппорта с оружием";
		p = player(98, "BLUNT"); setupCombat(p); assert fightProblem(p) != null : "заряды не включены"; p.weapon = null; assert fightProblem(p) != null;
		p = player(12, "*BLUNT"); setupCombat(p); syncShots(p); assert !newBranch(p) && (fightProblem(p) == null);

		// Запасное оружие отставшего: рапиру и дуалы мечом не заменяет, певцу — только одной рукой.
		shop(1, "SWORD", 2); shop(2, "RAPIER", 2); shop(3, "DUAL", 2); final ItemTemplate two = shop(4, "BLUNT", 3); two.part = BodyPart.LR_HAND;
		assert spareWeapon(player(132, "SWORD"), new ItemTemplate("RAPIER", 5, 90), 0).id == 2;
		goods.remove(2); assert spareWeapon(player(132, "SWORD"), new ItemTemplate("RAPIER", 5, 90), 0) == null;
		assert spareWeapon(player(107, "SWORD"), new ItemTemplate("DUAL", 5, 90), 0).id == 3;
		goods.remove(3); assert spareWeapon(player(107, "SWORD"), new ItemTemplate("DUAL", 5, 90), 0) == null;
		assert spareWeapon(player(2, "SWORD"), new ItemTemplate("DUAL", 5, 90), 0).id == 4 : "гладиатору — как раньше";
		assert spareWeapon(player(100, "SWORD"), new ItemTemplate("SWORD", 5, 90), 0).id == 1;
		assert spareWeapon(player(20, "SWORD"), new ItemTemplate("SWORD", 5, 90), 0).id == 4 : "прежнему танку — как раньше";
		// Заряды и болты к запасному арбалету обойдутся в 10 300. Стрелы в этой лавке дешевле.
		shop(5, "CROSSBOW", 2);
		ItemData.items.put(90, new ItemTemplate("CROSSBOW", 5, 90));
		goods.put(5, 990000L);
		assert spareWeapon(player(134, "CROSSBOW"), new ItemTemplate("CROSSBOW", 5, 90), 0) == null;
		goods.put(5, 989700L);
		assert spareWeapon(player(134, "CROSSBOW"), new ItemTemplate("CROSSBOW", 5, 90), 0).id == 5;

		// Ловушка Первобытного Острова хуже любой покупки, хоть и грейда A; обычная булава — своего грейда.
		final Item trap = new Item("BLUNT", 4, 8763); trap.template.name = "Elrokian Trap"; assert wornGrade(trap) == -1; assert wornGrade(new Item("BLUNT", 4, 170)) == 4; assert wornGrade(null) == -1;
		assert armedSupport(player(98, "BLUNT")) && !armedSupport(player(98, "*BLUNT")) && !armedSupport(player(15, "BLUNT")) && !armedSupport(player(88, "DUAL"));

		// Руки пусты: свой вид важнее грейда, у прежних — грейд.
		for (Object[] row : new Object[][] {{132, "RAPIER"}, {107, "DUAL"}, {98, "BLUNT"}, {12, "*BLUNT"}, {88, "*BLUNT"}})
		{
			p = player((Integer) row[0], "");
			p.bag.addAll(List.of(new Item((String) row[1], (Integer) row[0] == 12 || (Integer) row[0] == 88 ? 5 : 2, 1), new Item("*SWORD", 4, 2)));
			rearm(p);
			assert p.weapon.template.kind.equals(((String) row[1]).replace("*", "")) : row[0];
		}
	}
}
enum WeaponType { SWORD, BLUNT, DAGGER, BOW, POLE, DUAL, DUALFIST, ANCIENTSWORD, CROSSBOW, RAPIER }
enum BodyPart { R_HAND, LR_HAND }
enum EffectType { PHYSICAL_ATTACK, MAGICAL_ATTACK, HP_DRAIN, DEATH_LINK, PHYSICAL_ATTACK_HP_LINK }
class Grade { final int level; Grade(int l) { level = l; } int getLevel() { return level; } }
class ItemTemplate
{
	final int grade, id; final String kind; final boolean magic; BodyPart part;
	ItemTemplate(String kind, int grade, int id) { magic = kind.startsWith("*"); this.kind = kind.replace("*", ""); this.grade = grade; this.id = id; part = this.kind.equals("DUAL") ? BodyPart.LR_HAND : BodyPart.R_HAND; }
	boolean isWeapon() { return true; } boolean isMagicWeapon() { return magic; } Object getItemType() { return WeaponType.valueOf(kind); } Grade getCrystalType() { return new Grade(grade); }
	BodyPart getBodyPart() { return part; } boolean isHeroItem() { return false; } boolean isPvpItem() { return false; } String name; String getName() { return name != null ? name : kind; } boolean isForNpc() { return false; } String getIcon() { return null; } int getId() { return id; }
}
class Item
{
	final ItemTemplate template; boolean rod, loan, broken; Item loan() { loan = true; return this; } Item broken() { broken = true; return this; } boolean isEquipable() { return !broken; }
	Item(String kind, int grade, int id) { template = new ItemTemplate(kind, grade, id); }
	ItemTemplate getTemplate() { return template; } boolean isEtcItem() { return false; } boolean isWeapon() { return true; } boolean isEquipped() { return false; } int getId() { return template.id; } int getObjectId() { return System.identityHashCode(this); }
}
class Skill
{
	final int id; final double power; final String need; final boolean magic;
	Skill(int id, double power, String need, boolean magic) { this.id = id; this.power = power; this.need = need; this.magic = magic; }
	int getId() { return id; } boolean isDebuff() { return id == 1031; } boolean isMagic() { return magic; } int getChargeConsumeCount() { return 0; } boolean isActive() { return true; } boolean isToggle() { return false; } int getItemConsumeCount() { return 0; } String getName() { return "" + id; } int getReuseDelay() { return 3000; }
	boolean hasEffectType(EffectType... t) { return power > 0; }
	boolean checkCondition(Player a, Object b, boolean c) { return (need == null) || ((a.weapon != null) && List.of(need.split(",")).contains(a.weapon.template.kind) && !need.contains("DEATH_MARK")); }
}
class Use { final List<Integer> skills = new ArrayList<>(); final Set<Integer> actions = new HashSet<>(), buffs = new HashSet<>(); List<Integer> getAutoSkills() { return skills; } Set<Integer> getAutoActions() { return actions; } Set<Integer> getAutoBuffs() { return buffs; } void resetSkillOrder() {} }
class AutoUseSettingsHolder extends Use {}
class AutoPlaySettingsHolder { void setNextTargetMode(int i) {} void setShortRange(boolean b) {} void setRespectfulHunting(boolean b) {} void setPickup(boolean b) {} }
class Vars extends HashMap<String, Integer> { int saved; void set(String k, int v) { put(k, v); } int getInt(String k, int d) { return getOrDefault(k, d); } void storeMe() { saved++; } }
class ThreadPool { static void execute(Runnable r) { r.run(); } }
class Inventory
{
	static final int PAPERDOLL_RHAND = 5;
	final Player p; Inventory(Player p) { this.p = p; } Item getPaperdollItem(int s) { return p.weapon; } List<Item> getItems() { return p.bag; } Item getItemByObjectId(int id) { return p.bag.stream().filter(i -> i.getObjectId() == id).findFirst().orElse(null); } void equipItem(Item i) { p.weapon = i; }
}
class Player
{
	static final Set<Integer> MAGES = Set.of(10,11,12,13,14,15,16,17,25,26,27,28,29,30,38,39,40,41,42,43,49,50,51,52,94,95,96,97,98,103,104,105,110,111,112,115,116);
	final Vars vars = new Vars(); Vars getVariables() { return vars; } List<PhantomTemplate.Gear> kit = List.of(); static Player asked; Object profession; String getName() { asked = this; return "P"; } final int classId; Item weapon; boolean cursed; final List<Item> bag = new ArrayList<>(); final Map<Integer, Skill> skills = new LinkedHashMap<>(); final AutoUseSettingsHolder use = new AutoUseSettingsHolder();
	int perShot = 1; /** Как у сервера: в пустой руке кулаки. */ Weapon getActiveWeaponItem() { return new Weapon(weapon == null ? 1 : perShot); }
	Player(int id) { classId = id; }
	void learn(int id, double power, String need, boolean magic) { skills.put(id, new Skill(id, power, need, magic)); }
	boolean mage() { return MAGES.contains(classId); } boolean isMageClass() { return mage(); } Player getPlayerClass() { return this; } int getId() { return classId; } int getObjectId() { return System.identityHashCode(this); }
	Inventory getInventory() { return new Inventory(this); } boolean isCursedWeaponEquipped() { return cursed; } Collection<Skill> getAllSkills() { return new ArrayList<>(skills.values()); } Skill getKnownSkill(int id) { return skills.get(id); }
	AutoUseSettingsHolder getAutoUseSettings() { return use; } AutoPlaySettingsHolder getAutoPlaySettings() { return new AutoPlaySettingsHolder(); } final Set<Integer> shots = new HashSet<>(); Set<Integer> getAutoSoulShot() { return shots; } void addAutoSoulShot(int id) { shots.add(id); } int getLevel() { return 85; } long getAdena() { return 1_000_000; }
}
record Weapon(int getSpiritShotCount) { int getSoulShotCount() { return getSpiritShotCount; } }
class ItemData { static final Map<Integer, ItemTemplate> items = new HashMap<>(); static ItemData getInstance() { return new ItemData(); } ItemTemplate getTemplate(int id) { return items.get(id); } }
class PlayerConfig { static final int MAX_FREE_TELEPORT_LEVEL = 40; }
class PhantomHuntersConfig { static int HUNTER_SHOT_COUNT = 2000; static final boolean HUNTER_COMBAT_FIXES = true; static final int HUNTER_TELEPORT_FEE = 0, HUNTER_POTION_COUNT = 1, HUNTER_AMMO_COUNT = 30; }
class PhantomTemplate { static class Gear { int rhand; } Object profession; Object getProfession() { return profession; } }
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String name) { final PhantomTemplate t = new PhantomTemplate(); t.profession = Player.asked.profession; return t; } }
class PhantomClassCards { static boolean on; static boolean enabled() { return on; } static boolean names(Player p, int id) { return id == 1245; } static boolean both; static boolean spiritshots(Player p) { return both; } static void setup(Player p, List<Integer> slots) {} static boolean waits(Player p) { return waiting; } static boolean waiting; static void release(Player p) { released++; } static int released; }
class PhantomFishing { static boolean isRod(Item i) { return i.rod; } }
class PhantomClanStock { static boolean isLoan(Player p, Item i) { return i.loan; } }
class PhantomCardGear { static boolean knight(Player p) { return false; } static void rearmShield(Player p, Item i) {} }
class PhantomAreaSkills { static void split(Player p, List<Skill> attacks) {} }
class PhantomClassCombos { static List<Skill> order(Player p, List<Skill> attacks) { return Check.trim(p, attacks); } }
class Jewel { }
class PhantomCompat { static boolean weaponFits(Player p, Skill s) { return (s.need == null) || ((p.weapon != null) && List.of(s.need.split(",")).contains(p.weapon.template.kind)); } static boolean isCrossbow(Object t) { return t == WeaponType.CROSSBOW; } static int gradelessShot(boolean m) { return 0; } static void rechargeShots(Player p) {} static boolean isAttackSkillTarget(Skill s) { return true; } static double skillPower(Skill s) { return s.power; } static boolean professionAttackSkill(Player p, Skill s) { return true; } static int expertiseLevel(Player p) { return 5; } }
"""


if __name__ == "__main__":
    unittest.main()
