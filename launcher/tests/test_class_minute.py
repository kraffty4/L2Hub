# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Минута боя целиком (docs/PHANTOMS.md, раздел 4.251): все часы сервера сразу, и смотрим не на очередь, а на то, что из неё вышло.

Очередь автобоя пишет карточка класса, а читают её четверо, каждый по своим часам: AutoUse (300 мс), AutoPlay (700 мс), общая сверка карточек (500 мс) и такт охотника (2 с).
Проверки по отдельным методам дважды пропустили ошибки, которые живут между ними. Поэтому здесь настоящие PhantomClassCards, PhantomClassCardModel, PhantomMageRetreat, PhantomSpoil,
бой слуги из PhantomSummoner, тактика из PhantomTactics, syncMelee и outOfMana из PhantomHunterOutfit, отдых из PhantomHunterManager; часы Mobius и ИИ игрока повторены по его исходникам
(test_clocks_match_server сверяет повторённое с сервером, если он рядом). Каждый бой идёт при разных сдвигах часов.

L2HUB_STAND_ROOT — взять исходники из другого дерева: так видно, что прежний код стенд не проходит.
"""

import hashlib
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
ROOT = Path(os.environ.get("L2HUB_STAND_ROOT") or REPO)
CORE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"
SERVERS = Path(os.environ.get("L2HUB_TEST_SERVERS") or REPO / "servers")
JAVA = Path(os.environ.get("JAVA_HOME") or REPO / "runtime/jdk-27") / "bin"
# Ответы сервера о стойке берёт отсюда же, откуда и пешка: заглушка однажды видела форму, которой настоящий метод не видел.
COMPAT = ROOT / "phantoms/ct26_highfive/java/org/l2jmobius/gameserver/managers/phantom/PhantomCompat.java"
CLOCK = SERVERS / "ct26_highfive/L2J_Mobius_CT_2.6_HighFive/java/org/l2jmobius/gameserver/taskmanagers"


def source(name):
    return (CORE / f"{name}.java").read_text(encoding="utf-8").replace("System.currentTimeMillis()", "Clock.now")


def whole(name):
    """Класс целиком, без пакета и импортов."""
    text = source(name)
    return re.sub(r"^public ", "", text[re.search(r"^(?:public )?final class ", text, re.M).start():], flags=re.M)


def method(text, sig):
    begin = text.index("\t" + sig)
    return text[begin:text.index("\n\t}", begin) + 3]


def part(name, sigs, extra=""):
    """Класс из названных методов, с теми его постоянными, которые им нужны."""
    text = source(name)
    known = {m[1]: m[0] for m in re.finditer(r"^\t(?:private )?static (?:final |volatile )+[\w<>,\[\] ]+ ([A-Z][A-Z_0-9]*)\s*=[^;]*;", text, re.M)}
    body = "\n".join(method(text, s) for s in sigs) + "\n" + extra
    needed, more = {}, True
    while more:
        more = {n: c for n, c in known.items() if n not in needed and n != "LOGGER" and re.search(rf"\b{n}\b", body + "\n".join(needed.values()))}
        needed.update(more)
    constants = [known[n] for n in known if n in needed]
    return f"class {name}\n{{\n\tstatic final Log LOGGER = new Log();\n" + "\n".join(constants) + "\n" + body + "\n}\n"


def data():
    """Общие карточки вместе с дополнением High Five: так их видит сервер."""
    folder = Path(tempfile.gettempdir()) / "l2hub_minute" / hashlib.md5(str(ROOT).encode()).hexdigest()[:8] / "data"
    folder.mkdir(parents=True, exist_ok=True)
    for name, chronicle in (("L2HubClassCards.xml", "core"), ("L2HubClassCardsOwn.xml", "ct26_highfive")):
        file = ROOT / "phantoms" / chronicle / "dist/game/data" / name
        (folder / name).write_bytes(file.read_bytes() if file.exists() else b"<list/>")
    return folder.parent.as_posix()


def world():
    cards = whole("PhantomClassCards")
    cards = re.sub(r"(?<![\w.])(Card|Sheet|Buff|Turn|View|Pick|Skills|Toggle)\b", r"PhantomClassCardModel.\1", cards)
    cards = re.sub(r"Logger LOGGER = [^;]+;", "Log LOGGER = new Log();", cards).replace("private static void beat()", "static void beat()")
    spoil = re.sub(r"Logger LOGGER = [^;]+;", "Log LOGGER = new Log();", re.sub(r"(?<![\w.])Pick\b", "PhantomClassCardModel.Pick", whole("PhantomSpoil")))
    retreat = re.sub(r"Logger LOGGER = [^;]+;", "Log LOGGER = new Log();", whole("PhantomMageRetreat"))
    summoner = part("PhantomSummoner", ["static double golem(", "static double cost(", "static Skill summonSkill(", "static boolean tick(", "private static boolean support(", "private static int health(", "private static Skill healing(",
                                        "private static boolean pain(", "private static void unpain(", "private static void lead(", "private static Monster spare(", "private static boolean hasMana(", "private static boolean guard(", *(s for s in ("static boolean covers(",) if s in source("PhantomSummoner")),
                                        "private static void assist(", "private static boolean underAttack("],
                    "\tstatic boolean selfTestTick(Player p, Summon s, boolean a, long n) { return false; } static void testWait(Player p, long n, String s) {} static boolean cubic(Player p, long n) { return false; } static boolean buff(Player p, Summon s, long n) { return false; }")
    tactics = part("PhantomTactics", ["static boolean tick(Player player, PhantomTemplate template, long now, boolean brawl)", "private static boolean kite(", "private static boolean away(", "static Skill usable(", "static boolean ranged(", "static boolean kiting(", "static void backOff("],
                   "\tstatic boolean isBow(Player p) { return p.weapon.type.equals(\"BOW\"); } static boolean taunt(Player p, long n) { return false; } static boolean onLeash(Player p, int x, int y, int z) { return true; } static void note(Player p, String s, long n) {}")
    outfit = part("PhantomHunterOutfit", ["static boolean isCaster(", "static Monster meleeAttacker(", "static WorldObject victimOf(", "static boolean outOfMana(", "static void syncMelee("], OUTFIT).replace("AutoUseSettingsHolder use", "Player use")
    manager = part("PhantomHunterManager", ["private static boolean rest(", *(s for s in ("static double restHp(",) if s in source("PhantomHunterManager")), "static boolean inDanger("], MANAGER).replace("private static boolean rest(", "static boolean rest(")
    # Удар в пати, в дуэли и на рейде жмёт такт напарника, а не автобой.
    companion = part("PhantomCompanionManager", ["private static boolean castSkill(", "static boolean inReach(", "static boolean inCastRange("], "\tstatic boolean fighting(Monster m) { return m.victim != null; }").replace("private static boolean castSkill(", "static boolean castSkill(")
    souls = whole("PhantomSouls")
    text = source("PhantomClassCards")
    busy = "if (PhantomClassCards.busy(p, Clock.now)) return;" if "static boolean busy(" in text else ""
    hooks = ("PhantomClassCards.settle(p, Clock.now);" if "static void settle(" in text else "", "PhantomClassCards.hunts(p, Clock.now);" if "static void hunts(" in text else "")
    compat = COMPAT.read_text(encoding="utf-8")
    form = "\n".join(method(compat, s) for s in ("static int formId(", "static void dropForm(", "static Skill formSkill(") if "\t" + s in compat)
    return (WORLD.replace("/*FORM*/", form).replace("/*SETTLE*/", hooks[0]).replace("/*HUNTS*/", hooks[1]).replace("/*BUSY*/", busy).replace("/*DATA*/", data())
            + whole("PhantomClassCardModel") + whole("PhantomFlank") + cards + spoil + retreat + summoner + tactics + outfit + manager + companion + souls)


OUTFIT = r"""
	static boolean caster(Player p) { return p.mage && p.weapon.type.equals("STAFF"); } static boolean bard(Player p) { return false; } static boolean manaHungry(Player p) { return caster(p); } static int potionInDanger(Player p) { return 0; }
	static void retune(Player p) {} static void rebuild(Player p) { p.build(); } static long price(int id) { return 1; } static boolean strikes(Skill s) { return s.power > 0; } static long count(Player p, int id) { return p.getInventoryItemCount(id, -1); } static String weaponKind(Player p) { return p.weapon.type; } static boolean isRapier(Player p) { return p.weapon.type.equals("RAPIER"); } static boolean usesSouls(Player p) { return isRapier(p); } static int markFor(int id) { return id == 506 ? 1435 : 0; } static void clearMana(Player p) { p.bank = false; } static void mana(Player p, int id) { p.bank = id != 0; }
"""

MANAGER = r"""
	static PhantomHunterManager getInstance() { return new PhantomHunterManager(); } HuntSpot spotOf(Player p) { return p.formSpot ? new HuntSpot() : null; }
"""

WORLD = r"""
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

class Clock { static long now = 1_000_000; }
class Log { void info(String s) {} void fine(String s) {} void warning(String s) { throw new AssertionError(s); } }

class Check
{
	static final int[][] SHIFTS = {{0, 0, 0, 0}, {100, 200, 150, 500}, {200, 400, 300, 1000}, {0, 600, 450, 1500}, {100, 0, 300, 1500}, {200, 200, 450, 0}, {0, 400, 0, 500}, {100, 600, 150, 1000}, {200, 0, 150, 1250}, {0, 200, 300, 250}, {100, 400, 450, 750}, {200, 600, 0, 1750}};
	static final List<String> wrong = new ArrayList<>();
	static String now = "";

	static void check(boolean good, String what) { if (!good) wrong.add(now + ": " + what); }

	public static void main(String[] args)
	{
		for (int i = 0; i < SHIFTS.length; i++)
		{
			now = "сдвиг " + i + ", "; final String at = now;
			now = at + "некромант"; necromancer();
			now = at + "стойка"; vanguard(5, 810, false); vanguard(5, 810, true); vanguard(6, 811, true); vanguard(20, 812, true); vanguard(33, 813, true);
			now = at + "икона"; icon(90, 785); icon(106, 789);
			now = at + "цель лечения"; healSelf();
			now = at + "огневик"; fire();
			now = at + "вспышка"; flare();
			now = at + "заклинатель ветра"; wind(42, false); wind(48, false); wind(48, true);
			now = at + "вампирик"; leech();
			now = at + "лечение перед отдыхом"; blessing(5, 262); blessing(20, 58); blessing(21, 58);
			now = at + "боевая форма"; underFire(); sustain(); stride(); renew(); stopForm();
			now = at + "инквизитор"; inquisitor(16, 1520, 316); inquisitor(30, 1521, 317); inquisitor(43, 1522, 318);
			now = at + "стойка и город"; stanceToTown();
			now = at + "стойка и хозяин"; stanceToOwner(); ownStance();
			now = at + "варк"; support40(52);
			now = at + "паладин"; support40(5);
			now = at + "менестрель"; support40(21);
			now = at + "маг"; mage();
			now = at + "визард"; wizards();
			now = at + "лекарь"; healer();
			now = at + "лучник"; archer();
			now = at + "спойлер"; spoiler();
			now = at + "призыватель"; summoner();
			PhantomHuntersConfig.HUNTER_MAGE_RETREAT = true;
			PhantomHuntersConfig.HUNTER_COMBAT_FIXES = true;
			now = at + "защита слуги"; guardLimits(); petAndServitor(); wakeToHeal();
			for (int id : new int[] {14, 28, 41})
			{
				for (int level : new int[] {40, 44, 52})
				{
					now = at + "слуга защищает, класс " + id + ", уровень " + level;
					guarded(id, level);
				}
			}
			PhantomHuntersConfig.HUNTER_MAGE_RETREAT = false;
			PhantomHuntersConfig.HUNTER_COMBAT_FIXES = false;
			now = at + "призыватель без слуги"; alone();
			now = at + "воин"; warrior();
			now = at + "не дойти"; wall();
			now = at + "без маны в пати"; dry();
			now = at + "спор за моба"; dispute();
			now = at + "глад"; gladiator();
			now = at + "тирант"; tyrant();
			now = at + "дестр"; destroyer(); frenzy();
			now = at + "варлорд"; warlord();
			now = at + "берсерк"; berserker();
			now = at + "кинжал"; dagger();
			now = at + "лучник 58-го"; sagittarius();
			now = at + "арбалет"; arbalester();
			now = at + "баунти"; bounty();
			now = at + "рапира"; soulbreaker(false);
			now = at + "камаэль с посохом"; soulbreaker(true);
			now = at + "под неуязвимостью"; barrier(false);
			now = at + "под неуязвимостью в пати"; barrier(true);
			now = at + "кинжал и босс"; boss(8);
			now = at + "дестр и босс"; boss(46);
			now = at + "рапира и босс"; boss(129);
			now = at + "дуэль"; duel();
			for (int id : new int[] {8, 23, 36, 7}) { now = at + "дорога, класс " + id; road(id, false); road(id, true); }
			now = at + "варлорд в пати"; roar();
			now = at + "отпущенная очередь"; released(); releasedArea();
			now = at + "охота кончилась"; leaves();
			now = at + "ключ выключен"; off();
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
			_shift++;
		}
		final Map<String, Integer> count = new LinkedHashMap<>();
		wrong.forEach(line -> count.merge(line.substring(line.indexOf(", ") + 2).replaceAll("[0-9]+", "#"), 1, Integer::sum));
		count.forEach((what, times) -> System.out.println(times + " раз за " + SHIFTS.length + " сдвигов: " + what));
		if (!wrong.isEmpty()) { System.out.println("--- первые"); wrong.stream().limit(12).forEach(System.out::println); System.exit(1); }
		System.out.println("PASS");
	}

	static int _shift;
	/** За кем охотятся злые мобы. */
	static Player prey;
	/** Какие мобы на поле: толстые, злые, гуще. */
	static Consumer<Monster> shape = m -> {};
	static final List<Runnable> later = new ArrayList<>();

	/** Поле с мобами и часы сервера: каждые идут со своим сдвигом. */
	static void run(Player p, int seconds, int level, boolean undead)
	{
		World.mobs.clear();
		final Random random = new Random(7);
		for (int i = 0; i < 10; i++) spawn(random, level, undead);
		live(p, seconds, () -> { while (World.mobs.stream().filter(m -> !m.dead).count() < 10) spawn(random, level, undead); });
	}

	/** Один моб в этой стороне и больше никого. */
	static Monster only(int x)
	{
		World.mobs.clear();
		final Monster m = new Monster(); m.px = x; m.level = 32; World.mobs.add(m);
		return m;
	}

	static void live(Player p, int seconds, Runnable respawn)
	{
		final int[] s = SHIFTS[_shift];
		hunter(p); // пришёл на спот
		for (int t = 0; t < seconds * 1000; t += 50)
		{
			Clock.now += 50;
			for (Monster m : List.copyOf(World.mobs)) m.step();
			World.mobs.removeIf(m -> { final boolean gone = m.dead && (Clock.now - m.diedAt > 8500); if (gone) { WorldObject.FREE.add(m.objectId); } return gone; }); // Mobius возрождает моба под тем же номером
			respawn.run();
			if (p.servitor != null) p.servitor.step();
			p.step();
			// Пул потоков сервера: через миг после события.
			for (Runnable r : List.copyOf(ThreadPool.soon)) { ThreadPool.soon.remove(r); r.run(); }
			if ((t + s[0]) % 300 == 0) autoUse(p);
			if ((t + s[1]) % 700 == 0) autoPlay(p);
			if ((t + s[2]) % 500 == 0) PhantomClassCards.beat();
			if ((t + s[3]) % 2000 == 0) hunter(p);
			if ((p.party || p.duel) && ((t + s[1]) % 1000 == 0)) companion(p);
		}
	}

	static void spawn(Random random, int level, boolean undead)
	{
		final Monster m = new Monster(); final double a = random.nextDouble() * Math.PI * 2, r = 250 + random.nextInt(650);
		m.px = Math.cos(a) * r; m.py = Math.sin(a) * r; m.level = level; m.undead = undead; shape.accept(m); World.mobs.add(m);
	}

	/** Такт охотника на споте, в том же порядке, что в PhantomHunterManager.think: слуга, тактика, отдых, автобой, посох. */
	static void hunter(Player p)
	{
		hunt(p);
		/*SETTLE*/
	}

	static void hunt(Player p)
	{
		if (!p.hunting) return;
		if (p.party || p.disputes) { PhantomTactics.tick(p, p.template, Clock.now, false); return; }
		if (PhantomSummoner.tick(p, Clock.now)) { /*HUNTS*/ return; }
		if (PhantomTactics.tick(p, p.template, Clock.now, false)) return;
		if (PhantomHunterManager.rest(p, p.template)) return;
		p.auto = true;
		PhantomHunterOutfit.syncMelee(p);
		if ((p.target == null) && !p.casting && (Math.hypot(p.px, p.py) > 600)) p.ai.setIntentionMoveTo(new Location(0, 0, 0)); // поводок спота
	}

	/** Такт напарника, раз в секунду (PhantomCompanionManager.attack), в пати, в дуэли и на рейде: сперва первый готовый удар очереди, и только без него — автоатака. */
	static void companion(Player p)
	{
		if (p.sitting || p.casting || !(p.target instanceof Creature m) || m.dead) return;
		/*BUSY*/
		if (PhantomTactics.kiting(p, Clock.now)) return;
		if (!(PhantomHunterOutfit.isCaster(p) && PhantomHunterOutfit.outOfMana(p)) && PhantomCompanionManager.castSkill(p, m)) return;
		if (PhantomHunterOutfit.isCaster(p) && !PhantomHunterOutfit.outOfMana(p)) return;
		if ((p.ai.intention != Intention.ATTACK) || (!p.attacking() && !p.moving)) p.ai.setIntentionAttack(m);
	}


	/** AutoUseTaskManager.run: следующее по кругу; указатель сдвигает раньше, чем спросит про ману и откат. */
	static void autoUse(Player p)
	{
		if (!p.auto || p.sitting) return;
		// Заряд из списка бафов идёт и посреди ударов (наша правка AutoUseTaskManager).
		for (int id : p.buffs) { final Skill charge = p.getKnownSkill(id); if ((charge != null) && !p.casting && (p.charges < charge.rank) && p.useMagic(charge)) return; }
		for (int i = 0, count = p.skills.size(); i < count; i++)
		{
			if (p.casting) break;
			if (p.index >= p.skills.size()) p.index = 0;
			final Skill skill = p.getKnownSkill(p.skills.get(p.index));
			if (!(p.target instanceof Monster m) || m.dead) break;
			p.index++;
			if ((p.mp < skill.mp) || p.isSkillDisabled(skill) || (p.charges < Math.max(skill.charges, skill.need)) || (p.bag.getOrDefault(skill.item, 0) < skill.items) || (p.calculateDistance2D(m) < skill.min) || (skill.aura && (p.calculateDistance2D(m) > (skill.area + 10))) || !skill.checkCondition(p, m, false)) continue;
			p.useMagic(skill);
			break;
		}
	}

	/** AutoPlayTaskManager.run: кто без автоатаки — маг, того только подводит на 900; остальным ставит атаку. */
	static void autoPlay(Player p)
	{
		if (!p.auto || p.sitting || p.casting) return;
		final boolean mage = !p.actions.contains(2);
		if (p.target instanceof Creature c)
		{
			if (c.isAlikeDead()) p.target = null;
			else
			{
				if ((p.servitor != null) && !p.servitor.dead && !p.servitor.moving && (p.servitor.ai.intention != Intention.ATTACK) && c.isAutoAttackable(p)) p.servitor.ai.setIntentionAttack(c);
				if (mage) { if ((p.calculateDistance2D(c) > 900) && !p.moving) p.ai.setIntentionMoveTo(c); return; }
				if (!p.attacking() && !p.moving && c.isAutoAttackable(p)) p.ai.setIntentionAttack(c);
				return;
			}
		}
		final Monster next = World.mobs.stream().filter(m -> !m.dead && ((m.victim == null) || (m.victim == p) || (m.victim == p.servitor)) && (p.calculateDistance2D(m) < 1400)).min(Comparator.comparingDouble(m -> p.calculateDistance2D(m))).orElse(null);
		if (next == null) return;
		p.target = next;
		if (mage) { if ((p.calculateDistance2D(next) > 900) && !p.moving) p.ai.setIntentionMoveTo(next); return; }
		p.ai.setIntentionAttack(next);
	}

	// ---------- Кто дерётся ----------

	static Player player(int classId, int level, Weapon weapon, double mp, Skill... skills)
	{
		final Player p = new Player(); p.classId = classId; p.level = level; p.weapon = weapon; p.mage = Set.of(10, 11, 12, 13, 14, 15, 16, 25, 26, 27, 28, 29, 30, 38, 39, 40, 41, 42, 43, 94, 95, 96, 97, 103, 105, 110, 112).contains(classId) || (Set.of(128, 129).contains(classId) && weapon.type.equals("STAFF")); p.maxMp = mp; p.mp = mp;
		for (Skill skill : skills) p.learned.put(skill.id, skill);
		p.build();
		return p;
	}

	static final Weapon STAFF = new Weapon("STAFF", 0), SWORD = new Weapon("SWORD", 0), CLUB = new Weapon("CLUB", 0), BOW = new Weapon("BOW", 9), CROSSBOW = new Weapon("BOW", 0);

	static Skill spell(int id, int hit, int reuse, int mp, int power, int level) { return new Skill(id, true, id == 1172 ? 150 : id == 1558 || id == 1530 ? 900 : id > 1200 ? 750 : 600, hit, reuse, mp, power, level); }
	static Skill blow(int id, int reuse, int mp, int power) { return new Skill(id, false, id == 56 || id == 101 ? 700 : 40, 1000, reuse, mp, power, 0); }

	/** На обычных мобах не тратит время на уязвимость и не пробует разрядить чужой или несработавший вихрь. */
	static void wind(int level, boolean undead)
	{
		final Player p = player(40, level, STAFF, 1500, spell(1074, 1500, 2000, 35, 0, level).effect(AbnormalType.OTHER, 30),
			spell(1239, 4000, 1200, 45, 400, level), spell(1267, 5000, 1800, 55, 460, level));
		if (level >= 44) { p.learned.put(1148, spell(1148, 4000, 1200, 45, 400, level)); p.build(); }
		final Monster m = only(500); m.max = m.hp = 5000; m.level = level; m.undead = undead; p.target = m;
		PhantomClassCards.tick(p, Clock.now);
		final int first = undead || (level < 44) ? 1074 : 1267;
		check(!p.skills.isEmpty() && (p.skills.get(0) == first), "начало " + level + ", нежить " + undead + " " + p.skills);
		m.until.put(1074, Clock.now + 30000);
		PhantomClassCards.tick(p, Clock.now);
		check(!undead || (!p.skills.isEmpty() && (p.skills.get(0) == 1239)), "после ослабления нежити " + p.skills);
	}

	static void leech()
	{
		final Skill leech = spell(289, 3000, 4000, 50, 280, 56);
		final Player p = player(33, 56, SWORD, 900, leech, blow(984, 6000, 45, 280), self(110, 1000, 30000, 20, 20));
		final Monster m = only(60); m.raid = true; p.target = m;
		PhantomClassCards.tick(p, Clock.now);
		check(!p.skills.contains(289) && !PhantomClassCards.may(p, leech, m) && !PhantomClassCards.may(p, leech, new Player()), "при полном HP лечит себя с босса или игрока");
		p.hp = 500;
		PhantomClassCards.tick(p, Clock.now);
		check(p.skills.contains(289) && PhantomClassCards.may(p, leech, m), "раненый потерял 289");
		p.mp = 200;
		check(!PhantomClassCards.may(p, leech, m), "вампирик проел запас маны");
		for (int id : List.of(6, 34))
		{
			final Player q = player(id, 56, SWORD, 900, spell(70, 3000, 4000, 50, 220, 56));
			check(!PhantomClassCards.names(q, 70), "у класса " + id + " остался Drain Health");
		}
	}

	static void blessing(int id, int heal)
	{
		final Player p = player(id, 56, SWORD, 900, self(heal, 5000, 5000, 70, 0).heals(40));
		final Monster m = only(50); m.hurt(1, p, "бой"); p.target = m; p.hp = 400;
		PhantomClassCards.tick(p, Clock.now);
		PhantomClassCards.act(p, Clock.now, false);
		check(p.casts(heal) == 0, "долгий каст под ударами " + heal);
		final Player q = player(id, 56, SWORD, 900, self(heal, 5000, 5000, 70, 0).heals(40));
		World.mobs.clear(); q.hp = 400;
		PhantomClassCards.tick(q, Clock.now);
		check(PhantomHunterManager.rest(q, q.template) && (q.casts(heal) == 1) && !q.sitting, "не лечится перед посадкой " + heal);
	}

	/** Один вблизи бьёт вспышкой. В пати, на расстоянии и на откате сохраняет обычный порядок. */
	static void flare()
	{
		final Player p = player(27, 70, STAFF, 1500, new Skill(1231, true, 150, 1500, 1000, 40, 220, 70),
			new Skill(1235, true, 900, 4000, 1200, 55, 400, 70), new Skill(1265, true, 900, 5000, 8000, 70, 490, 70));
		// Радиус каждого тела в проверке равен 10. При расстоянии между центрами 171 до края цели остаётся 151.
		final Monster m = only(171); m.level = 70; p.target = m; m.turnOn(p);
		PhantomClassCards.tick(p, Clock.now);
		check(p.skills.equals(List.of(1265)), "слишком далёкая вспышка " + p.skills);
		m.px = 170; PhantomClassCards.beat();
		check(p.skills.equals(List.of(1231)), "медленный удар вблизи " + p.skills);
		p.party = true; PhantomClassCards.beat();
		check(p.skills.equals(List.of(1265)), "в группе потерян приоритет Solar Flare " + p.skills);
		p.party = false;
		p.ready.put(1231, Clock.now + 1000); PhantomClassCards.beat();
		check(p.skills.equals(List.of(1265)), "простаивает после вспышки " + p.skills);
		p.ready.put(1265, Clock.now + 8000); PhantomClassCards.beat();
		check(p.skills.contains(1235), "нет основного удара " + p.skills);
		p.party = true; p.ready.remove(1231); p.ready.put(1235, Clock.now + 1200); PhantomClassCards.beat();
		check(p.skills.contains(1231), "в группе пропала вспышка на откате обоих дальних " + p.skills);
		PhantomClassCards.forget(p);
	}

	static void fire()
	{
		final Player p = player(94, 80, STAFF, 1800, new Skill(1230, true, 900, 4000, 1200, 65, 520, 74),
			spell(1083, 1500, 2000, 35, 0, 74).effect(AbnormalType.OTHER, 30), spell(1339, 4000, 15000, 100, 560, 77).effect(AbnormalType.OTHER, 30),
			spell(1451, 4000, 15000, 110, 800, 79).under(1339));
		run(p, 60, 78, false);
		p.caster(1230);
		check((p.kills >= 3) && (p.casts(1083) + p.casts(1339) + p.casts(1451) == 0), "лишняя подготовка " + p.names());
	}

	/** Обычная книга и список умения формы выдаются отдельно. Пять секунд на каждое превращение, 300 мс на список. */
	/** В форме уже выданы временные умения. Базовые остаются в getKnownSkill, но сервер не даёт их применять. */
	static Player inForm()
	{
		final Player p = player(16, 64, STAFF, 1800, self(1520, 5000, 30000, 39, 21600), spell(1177, 2800, 1200, 9, 200, 14));
		p.formSpot = true; p.form = 316;
		p.extra.put(1523, spell(1523, 1180, 1000, 50, 260, 64));
		p.extra.put(838, self(838, 5000, 15000, 0, 0));
		return p;
	}

	static void underFire()
	{
		for (int mana : List.of(1800, 360, 20))
		{
			final Player p = inForm(); p.hp = 580; p.mp = mana;
			final Monster m = only(460); m.level = 64; m.turnOn(p); p.target = m;
			PhantomTactics.tick(p, p.template, Clock.now, false);
			check((mana >= 50) ? (p.casts(1523) == 1 && p.casts(838) == 0) : (p.casts(838) == 1), "под огнём, MP " + mana + " " + p.names());
		}
		final Player tank = player(5, 64, SWORD, 720, self(810, 5000, 30000, 31, 21600));
		tank.formSpot = true; tank.form = 312; tank.hp = 580; tank.extra.put(838, self(838, 5000, 15000, 0, 0));
		tank.extra.put(816, blow(816, 4000, 40, 300));
		final Monster m = only(40); m.turnOn(tank); tank.target = m;
		PhantomTactics.tick(tank, tank.template, Clock.now, false);
		check(tank.casts(838) == 1, "раненый рыцарь не вернулся к щиту");
	}

	static void sustain()
	{
		World.mobs.clear();
		for (int mode : List.of(0, 1, 2, 3, 4, 5, 6))
		{
			final Player p = inForm();
			if ((mode == 1) || (mode == 2) || (mode == 6)) p.form = 0;
			p.template.cautious = mode == 5; p.template.reckless = mode == 6;
			p.mp = (mode == 0) || (mode == 4) ? 480 : mode == 1 ? 670 : 1650;
			if (mode == 4) p.target = only(500); // Автобой уже выбрал следующего, бой ещё не начат.
			p.hp = (mode == 2) || (mode >= 5) ? 720 : 1000;
			if (mode >= 5) p.target = only(500);
			hunter(p);
			check(p.sitting == (mode != 3), "посадка " + mode + " MP " + p.mp + " HP " + p.hp);
		}
	}

	static void stride()
	{
		final Player p = inForm();
		final Monster m = only(470); m.hp = m.max = 100000; m.level = 64; m.blow = 0; m.pace = 135; m.turnOn(p); p.target = m;
		live(p, 18, () -> {});
		check((p.casts(1523) >= 12) && (p.vetoed == 0), "за 18 с всего " + p.casts(1523) + " ударов");
		final Player q = inForm(); q.learned.put(1201, spell(1201, 800, 2000, 20, 0, 64)); q.run = 155;
		final Monster near = only(40); near.level = 64; near.pace = 90; near.turnOn(q); q.target = near;
		PhantomTactics.tick(q, q.template, Clock.now, false);
		check((q.ai.intention == Intention.MOVE_TO) && (q.vetoed == 0) && (q.casts(1523) == 0), "не отошёл от медленного моба или пробовал корни в форме");
	}

	/** Сверка не начинает новый бой, не перебивает отход и не возвращает удары после смены режима. */
	static void stopForm()
	{
		for (int mode = 0; mode < 8; mode++)
		{
			final Player p = inForm(); final Monster m = only(400); m.level = 64; m.hp = m.max = 4000; p.target = m;
			PhantomTactics.tick(p, p.template, Clock.now, false);
			check((p.casts(1523) == 1) && p.casting, "контроль начала каста");
			if (mode == 0) PhantomTactics.tick(p, p.template, Clock.now, true);
			if (mode == 1) PhantomClassCards.hunts(p, Clock.now);
			if (mode == 2) PhantomClassCards.release(p);
			Clock.now += 1500; p.step();
			if (mode == 3) p.target = only(400);
			if (mode == 4) p.party = true;
			if (mode == 5) m.raid = true;
			if (mode == 6) Clock.now += 1600;
			if (mode == 7) p.moving = true;
			PhantomClassCards.beat();
			check(p.casts(1523) == 1, "лишний удар на сверке " + mode);
			PhantomClassCards.forget(p);
		}
	}

	static void renew()
	{
		World.mobs.clear();
		for (boolean active : List.of(false, true))
		{
			final Player p = inForm();
			if (!active) p.form = 0;
			p.learned.put(1085, self(1085, 1200, 1000, 35, 1200));
			PhantomTactics.tick(p, p.template, Clock.now, false);
			check(p.casts(active ? 838 : 1085) == 1, "не обновил Acumen, форма " + active + " " + p.names());
			if (!active)
			{
				for (int n = 0; n < 5; n++)
				{
					Clock.now += 2000; p.step(); p.up.remove(1085);
					PhantomTactics.tick(p, p.template, Clock.now, false);
				}
				check((p.casts(1520) == 1) && (p.casts(1085) <= 3), "из-за полных слотов не вошёл в стойку " + p.names());
			}
		}
	}

	static void inquisitor(int id, int enter, int form)
	{
		final Player p = player(id, 64, STAFF, 1800, spell(1177, 2800, 1200, 9, 200, 14), self(enter, 5000, 30000, 39, 21600));
		p.formSpot = true;
		p.extra.put(1523, spell(1523, 4000, 1000, 50, 560, 64));
		p.extra.put(1524, spell(1524, 1500, 2000, 20, 0, 64).effect(AbnormalType.OTHER, 30));
		p.extra.put(838, self(838, 5000, 15000, 0, 0));
		run(p, 60, 64, false);
		check((p.form == form) && (p.casts(enter) == 1) && (p.casts(1523) >= 6) && (p.casts(1177) == 0) && (p.kills >= 2), "форма и удары " + p.names());
		check((p.swings == 0) && (p.chase == 0) && (p.vetoed == 0), "в форме побежал с посохом или жал недоступное");
		check(p.log.stream().noneMatch(e -> (e.id == 1523) && (e.at < p.granted)), "удар до выдачи умений");
		p.party = true;
		live(p, 12, () -> {});
		check((p.form == 0) && (p.casts(838) == 1) && (p.casts(enter) == 1), "не вернулся к лечению " + p.names());
	}

	/** Оружием бьёт даже на откате и с малым остатком маны. Танк бережёт на агро, бард на обе песни. */
	static void support40(int id)
	{
		final Player p = switch (id)
		{
			case 52 -> player(52, 66, CLUB, 750, strike(927, 40, 1080, 3000, 45, 240).effect(AbnormalType.OTHER, 12),
				strike(260, 40, 1080, 3000, 35, 220).effect(AbnormalType.STUN, 4), self(1229, 4000, 10000, 65, 15), self(1001, 0, 0, 0, 0).switched(0));
			case 5 -> player(5, 66, SWORD, 620, strike(984, 40, 1080, 6000, 45, 280), strike(400, 40, 1080, 4000, 35, 220).effect(AbnormalType.OTHER, 12),
				new Skill(28, false, 400, 1000, 3000, 15, 0, 66), self(262, 2000, 5000, 70, 0));
			default -> player(21, 66, SWORD, 600, strike(986, 40, 1500, 5000, 45, 300), self(269, 2500, 10000, 60, 120), self(264, 2500, 10000, 60, 120));
		};
		run(p, 60, 66, false);
		lively(p, 60, 2);
		final int hit = id == 52 ? 927 : id == 5 ? 984 : 986;
		check((p.casts(hit) > 0) && (p.swings > 0) && (p.vetoed == 0), "потерял удар или оружие " + p.names());
		final double keep = id == 52 ? 65 : id == 5 ? 85 : 120;
		check(p.log.stream().noneMatch(e -> (e.id == hit) && (e.mp < keep)), "потратил запас маны");
	}

	/** Нет подходящего оружия — остаётся со щитом. С запасным в одиночку бьёт только умением стойки. */
	static void vanguard(int id, int enter, boolean spare)
	{
		final int hit = (enter % 2 == 0) ? 816 : 817;
		final Player p = player(id, 66, SWORD, 1250, self(enter, 5000, 30000, 31, 21600), strike(984, 40, 1080, 6000, 45, 280));
		p.formSpot = true; p.spare = spare;
		p.extra.put(hit, strike(hit, 40, 1080, 4000, 40, 300));
		p.extra.put(838, self(838, 5000, 15000, 0, 0));
		run(p, 60, 66, false);
		lively(p, 60, 2);
		check((p.casts(enter) == (spare ? 1 : 0)) && (p.casts(spare ? hit : 984) > 0) && (p.casts(spare ? 984 : hit) == 0) && (p.vetoed == 0), "удары не своей стойки " + p.names());
		if (spare)
		{
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = false;
			live(p, 10, () -> {});
			// Щит уже в руках, и до Switch Stance он бьёт обычными: сервер в этих стойках их разрешает (StanceCircle).
			check((p.form == 0) && !p.armed && (p.casts(838) == 1), "выключили карточки в стойке " + p.names());
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
		}
	}

	/** Охота кончилась посреди стойки: щит с мечом возвращаются сразу, закупка в городе не должна увидеть пустую руку. Из самой стойки выходит кастом. */
	static void stanceToTown()
	{
		final Player p = player(5, 66, SWORD, 1250, self(810, 5000, 30000, 31, 21600), strike(984, 40, 1080, 6000, 45, 280));
		p.formSpot = true; p.spare = true; p.extra.put(816, strike(816, 40, 1080, 4000, 40, 300)); p.extra.put(838, self(838, 5000, 15000, 0, 0));
		run(p, 30, 66, false); check((p.form != 0) && p.armed, "не в стойке " + p.names()); p.casting = false;
		final long left = Clock.now + 1; PhantomClassCards.settle(p, left); check(!p.armed && (p.form != 0), "щит вернётся только через пять секунд");
		// Вернулся к охоте раньше, чем вышел: без двуручника в стойке не дерётся.
		live(p, 12, () -> {}); check((p.form == 0) && (p.casts(838) == 1) && p.log.stream().noneMatch(e -> (e.id == 816) && (e.at >= left)), "бьёт стойкой с мечом и щитом " + p.names());
	}

	/** Хозяин забирает героя: из стойки ИИ — сразу, а начатый в неё каст обрывается. */
	static void stanceToOwner()
	{
		for (boolean entering : new boolean[] {false, true})
		{
			final Player p = player(16, 64, STAFF, 1800, spell(1177, 2800, 1200, 9, 200, 14), self(1520, 5000, 30000, 39, 21600)); p.guest = true; p.formSpot = true;
			p.extra.put(1523, spell(1523, 4000, 1000, 50, 560, 64)); p.extra.put(838, self(838, 5000, 15000, 0, 0));
			World.mobs.clear(); live(p, 1, () -> {}); for (int i = 0; (i < 60) && (entering ? !p.casting : p.form == 0); i++) live(p, 1, () -> {});
			check(entering ? p.casting && (p.form == 0) : p.form == 316, "не дошёл до стойки " + p.names());
			PhantomClassCards.forget(p); p.hunting = false; check(p.form == 0, "вернул хозяину героя в стойке"); live(p, 8, () -> {}); check((p.form == 0) && (p.casts(838) == 0), "в стойку вошёл уже хозяин");
		}
	}

	/** В Vanguard герой вошёл сам, ещё до ИИ: возвращая его, стойку не трогает. */
	static void ownStance()
	{
		final Player p = player(5, 66, SWORD, 1250, strike(984, 40, 1080, 6000, 45, 280)); p.guest = true; p.form = 312; PhantomClassCards.forget(p); check(p.form == 312, "снял стойку, в которую вошёл сам хозяин");
	}

	/** Экономит опыт до зомби. Слуга — помощник, хозяин не сидит всю охоту за ним. */
	static void necromancer()
	{
		final Player young = player(13, 43, STAFF, 1200, self(1154, 15000, 5000, 50, 0), spell(1234, 4000, 3000, 47, 520, 43));
		check(PhantomSummoner.summonSkill(young) == null, "40–43 тратит опыт на слугу");
		young.level = 44; young.learned.put(1129, self(1129, 15000, 5000, 80, 0));
		check(PhantomSummoner.summonSkill(young) == young.getKnownSkill(1129), "не выбрал зомби");
		final Player p = player(13, 64, STAFF, 1600, self(1334, 15000, 5000, 90, 0), self(1129, 15000, 5000, 80, 0),
			spell(1148, 4000, 1200, 41, 480, 64), spell(1234, 4000, 3000, 58, 420, 64), self(1262, 0, 0, 0, 0).switched(0));
		check(PhantomSummoner.summonSkill(p) == p.getKnownSkill(1334), "не выбрал проклятого");
		p.servitor = new Servitor(p);
		run(p, 60, 64, false);
		check((p.casts(1148) >= 3) && (p.kills >= 2) && (p.satFor == 0), "отдал бой слуге " + p.names());
	}

	/** Эффект иконы ослабляет лечение всей группы. Отдельно проверяет состав и условие самого умения. */
	/** Лечение с целью ONE. Каст идёт на себя, а для следующего удара выбран тот же моб. */
	static void healSelf()
	{
		final Skill repair = new Skill(1487, true, 600, 2500, 3000, 55, 0, 76).effect(AbnormalType.OTHER, 15);
		final Skill impact = new Skill(1488, true, 600, 1000, 15000, 64, 0, 76).under(1487);
		final Player p = player(135, 76, new Weapon("RAPIER", 0), 1000, repair, impact);
		final Monster mob = only(75); p.target = mob; p.hp = 500;
		mob.until.put(1487, Clock.now + 15000);
		p.attackUntil = Clock.now + 100;
		check(!PhantomClassCards.act(p, Clock.now, false) && (p.target == mob), "смена цели посреди замаха");
		Clock.now += 100;
		check(PhantomClassCards.act(p, Clock.now, false) && (p.target == mob) && (p.casts(1487) == 1) && (p.ai.castAt == p), "перепутал адресата Restoration");
		Clock.now += 2500; p.step();
		check(PhantomClassCards.act(p, Clock.now, false) && (p.target == mob) && (p.casts(1488) == 1) && (p.ai.castAt == p), "не дождался своего Restoration");
		final Player knight = player(5, 66, SWORD, 900, new Skill(262, true, 600, 5000, 3000, 70, 0, 66));
		knight.target = mob; knight.hp = 510; knight.party = true;
		check(!PhantomClassCards.act(knight, Clock.now, false), "одиночный хил в группе");
		knight.party = false;
		check(!PhantomClassCards.act(knight, Clock.now, false), "в бою долгому хилу не место");
		check(PhantomClassCards.heals(knight, true, Clock.now) && (knight.casts(262) == 1) && (knight.ai.castAt == knight), "не вылечил себя перед отдыхом");
	}

	static void icon(int id, int icon)
	{
		final Skill action = self(icon, 1800, 150000, 0, 60).effect(AbnormalType.OTHER, 60);
		action.stack = icon == 785 ? 5562 : 5564;
		final Player p = player(id, 84, SWORD, 1600, action);
		final Player a = player(2, 70, SWORD, 500), b = player(46, 70, SWORD, 500);
		final Monster mob = only(75); mob.max = 4000; mob.hp = 3900; p.target = mob;
		p.party = true; p.group = List.of(p,a,b); p.stacks.put(action.stack, 3);
		PhantomConsta.team.addAll(List.of(p.getName(), a.getName()));
		check(!PhantomClassCards.act(p, Clock.now, false), "чужой в пати");
		PhantomConsta.team.add(b.getName()); p.human = true;
		check(!PhantomClassCards.act(p, Clock.now, false), "пати с игроком");
		p.human = false; b.hp = 840;
		check(!PhantomClassCards.act(p, Clock.now, false), "побитый товарищ");
		b.hp = 1000; b.mage = true; b.weapon = STAFF;
		check(!PhantomClassCards.act(p, Clock.now, false), "лишний маг вместо бойца");
		b.mage = false; b.weapon = SWORD; p.stacks.put(action.stack, 2); p.charges = 7;
		check(!PhantomClassCards.act(p, Clock.now, false), "условие иконы ещё не выполнено");
		p.stacks.put(action.stack, 3); p.charges = 0;
		check(PhantomClassCards.act(p, Clock.now, false) && (p.casts(icon) == 1), "не дождался иконы");
		PhantomConsta.team.clear();
	}

	static void mage()
	{
		for (int id : new int[] {10, 25, 38})
		{
			final Player p = player(id, 15, STAFF, 1500, spell(1177, 2800, 1200, 15, 300, 14), spell(1184, 2100, 2000, 15, 150, 14));
			if (id != 25)
			{
				p.learned.put(1147, spell(1147, 2800, 3000, 28, 200, 14));
				p.build();
			}
			run(p, 60, 15, false);
			p.caster(1177);
			check((p.iceStarts == 0) && (p.kills >= 2), "маг " + id + " с коротким откатом Wind Strike: " + p.names());
		}
	}

	/** Урон условный, умения и запас MP на удар — по деревьям High Five. С 25-го у эльфов появляется Spark. */
	static Player wizard(int id, int level)
	{
		final int main = id == 11 ? 1220 : id == 26 ? 1175 : 1178;
		final int cost = level == 20 ? 20 : level == 30 ? 27 : 30;
		final Player p = player(id, level, STAFF, 1500, spell(main, 2800, 1200, cost, 300, level), spell(1184, 2100, 2000, 20, 120, 20),
			spell(1172, 1000, 1000, cost, 250, level), spell(1177, 2800, 1200, 15, 150, 14));
		if ((id != 11) && (level >= 25))
		{
			final int spark = id == 26 ? 1264 : 1266;
			p.learned.put(spark, spell(spark, 3500, 8000, level == 30 ? 33 : 38, 350, level));
		}
		if ((id != 26) && (level >= 35)) p.learned.put(1160, spell(1160, 2800, 2000, 30, 0, 35));
		p.build();
		return p;
	}

	static void wizards()
	{
		for (int id : new int[] {11, 26, 39})
		{
			for (int level : new int[] {20, 30, 35})
			{
				final Player p = wizard(id, level);
				// Первый противник дальше 400, чтобы не спутать открытие с ближним Slow. Остальные появляются как обычно.
				shape = m -> {
					if (p.log.isEmpty())
					{
						final double scale = 540 / Math.hypot(m.px, m.py);
						m.px *= scale;
						m.py *= scale;
					}
				};
				run(p, 60, level, false);
				shape = m -> {};
				final int main = id == 11 ? 1220 : id == 26 ? 1175 : 1178;
				final int first = (id == 11) || (level == 20) ? main : id == 26 ? 1264 : 1266;
				final String who = "класс " + id + ", уровень " + level + ": ";
				check(!p.log.isEmpty() && (p.log.get(0).id == first), who + "не тот первый удар " + p.names());
				check((p.iceStarts == 0) && (p.casts(1177) == 0), who + "начинал льдом или бил Wind Strike " + p.names());
				check((p.kills >= 2) && (p.casts(main) > 0), who + "убил всего " + p.kills + ", бил " + p.names());
				p.caster(main, first, 1172, 1160);
			}
		}
	}

	static void healer()
	{
		// Живой моб, все заклинания отстали: бьёт посохом и не бегает от того, кого сам должен бить вплотную.
		Player p = player(15, 32, STAFF, 1000, spell(1177, 2800, 1200, 9, 150, 14), spell(1184, 2100, 2000, 9, 80, 14), spell(1031, 1800, 1000, 15, 250, 31), spell(1201, 2500, 5000, 20, 0, 30));
		run(p, 60, 32, false);
		check(p.log.stream().noneMatch(e -> e.kind.equals("cast")), "тратит ману на то, что срывается или незачем: " + p.names());
		check(p.backs == 0, "отходит от моба, которого бьёт посохом: " + p.backs);
		check(p.swings >= 25, "посохом ударил всего " + p.swings);
		// Нежить: своим ударом, посоха не касаясь.
		for (int id : new int[] {15, 29, 42})
		{
			p = player(id, 32, STAFF, 1500, spell(1177, 2800, 1200, 9, 150, 14), spell(1184, 2100, 2000, 15, 80, 14), spell(1031, 1800, 1000, 15, 300, 31)); p.run = 100;
			run(p, 60, 32, true);
			p.caster(1031);
			check((p.iceStarts == 0) && (p.casts(1031) >= 15), "лекарь " + id + " по нежити: " + p.names());
		}
	}

	static void archer()
	{
		// Маны на полминуты: дальше сесть, а не пускать стрелу раз в семь секунд. Умения запаса на выстрелы не трогают. С карточкой (Rogue) и без неё (Hawkeye).
		for (int classId : new int[] {7, 9})
		{
			final Player p = player(classId, 35, BOW, 500, blow(56, 6000, 30, 250), blow(19, 6000, 25, 250)); p.mp = classId == 7 ? 210 : 92;
			run(p, 200, 35, false);
			check(p.denied == 0, "класс " + classId + ": хотел выстрелить без маны, раз: " + p.denied);
			check(!p.sits.isEmpty(), "класс " + classId + ": не сел ни разу, маны " + (int) p.mp);
			check(p.sits.stream().allMatch(mp -> mp <= 95), "класс " + classId + ": сел рано, маны: " + p.sits);
			check(p.log.stream().filter(e -> e.kind.equals("cast")).allMatch(e -> e.mp >= 165), "класс " + classId + ": умение съело ману на выстрелы: " + p.log.stream().filter(e -> e.kind.equals("cast")).map(e -> (int) e.mp).toList());
		}
		// Выстрел из арбалета маны не тратит: ради неё не сидит.
		final Player q = player(130, 45, CROSSBOW, 500, blow(56, 6000, 30, 250)); q.mp = 40;
		run(q, 60, 45, false);
		check(q.sits.isEmpty(), "арбалетчик сидит ради маны: " + q.sits);
		check(q.swings >= 8, "арбалетчик выстрелил всего " + q.swings);
	}

	static void spoiler()
	{
		PhantomHuntersConfig.HUNTER_SPOIL = true;
		final Skill spoil = new Skill(254, false, 40, 1000, 3000, 25, 0, 40);
		final Player p = player(54, 32, CLUB, 320, blow(100, 3000, 26, 120), spoil, new Skill(42, false, 40, 500, 0, 0, 0, 1));
		run(p, 120, 32, false);
		PhantomHuntersConfig.HUNTER_SPOIL = false;
		check(p.kills >= 5, "убил всего " + p.kills);
		check(p.spoiled >= (p.kills * 0.7), "заспойлил " + p.spoiled + " из " + p.kills);
		check(p.log.stream().filter(e -> e.kind.equals("cast") && (e.id == 100)).allMatch(e -> e.mp >= 125), "Stun Attack съел ману на Spoil");
		check(p.sitting(120) < 45, "сидит " + p.sitting(120) + " % времени");
	}

	/** Смотрим на цель атаки обоих ИИ. Прежняя выделенная цель может остаться и у слуги, и у моба. */
	static void guardLimits()
	{
		for (String scene : List.of("рядом", "подбегает", "цель слуги", "ранен", "слуга ранен", "слуга оглушён", "слуга погиб",
			"нет слуги", "слуга далеко", "подбегает без слуги", "другая атака", "только цель", "двое", "рейд", "сильный", "группа", "без карточек"))
		{
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = !scene.equals("без карточек");
			final Player p = player(41, 44, STAFF, 1000, spell(1558, 1500, 15000, 43, 400, 44));
			final Monster m = only(scene.startsWith("подбегает") ? 210 : 95);
			m.level = 44; m.turnOn(p); p.target = m;
			final Servitor s = p.servitor = new Servitor(p);
			s.px = m.px - 40; s.target = m; s.ai.setIntentionAttack(m);
			switch (scene)
			{
				case "цель слуги" -> { m.turnOn(s); m.target = p; p.hp = 400; }
				case "ранен" -> p.hp = 700;
				case "слуга ранен" -> s.hp = 590;
				case "слуга оглушён" -> s.stunned = true;
				case "слуга погиб" -> s.dead = true;
				case "нет слуги", "подбегает без слуги" -> p.servitor = null;
				case "слуга далеко" -> s.px = 550;
				case "другая атака" -> s.ai.setIntentionAttack(new Monster());
				case "только цель" -> s.ai.setIntentionActive();
				case "двое" -> { final Monster second = new Monster(); second.px = 200; second.turnOn(p); World.mobs.add(second); }
				case "рейд" -> m.raid = true;
				case "сильный" -> m.level++;
				case "группа" -> p.party = true;
			}
			final boolean stay = Set.of("рядом", "подбегает", "цель слуги").contains(scene);
			final boolean moved = PhantomMageRetreat.act(p, Clock.now);
			check((moved == !stay) && (p.backs == (stay ? 0 : 1)), "отход под защитой, " + scene + ", шагов " + p.backs);
			if (scene.equals("ранен"))
			{
				check(s.ai.intention == Intention.FOLLOW, "при отходе слуга не отозван");
				PhantomSummoner.tick(p, Clock.now + 2000);
				check((s.ai.intention == Intention.ATTACK) && (s.ai.attack == m), "слуга не вернулся защищать хозяина");
			}
			PhantomMageRetreat.forget(p); PhantomClassCards.forget(p); p.hunting = false;
		}
		PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
	}

	/**
	 * Слуга дерётся сам, бычок и птичка — нет. От моба, который бьёт хозяина, питомец не заслоняет: отход прежний. А моб на питомце — опасность, даже когда рядом слуга: сидеть хозяин не будет.
	 * На High Five призван кто-то один, на Classic и Essence бывают и оба.
	 */
	static void petAndServitor()
	{
		for (String scene : List.of("бычок бьёт того же", "моб на бычке", "моб на слуге", "слуга держит, второй на птичке"))
		{
			final Player p = player(41, 44, STAFF, 1000, spell(1558, 1500, 15000, 43, 400, 44));
			final Monster m = only(95);
			m.level = 44; p.target = m;
			final Servitor own = new Servitor(p);
			own.px = m.px - 40; own.target = m; own.ai.setIntentionAttack(m);
			final boolean both = scene.startsWith("слуга держит");
			if (scene.endsWith("на слуге") || both) { p.servitor = own; } else { p.pet = own; }
			Monster other = null;
			if (both)
			{
				p.pet = new Servitor(p); p.pet.px = 60;
				other = new Monster(); other.level = 44; other.px = 90; other.turnOn(p.pet); World.mobs.add(other);
			}
			m.turnOn(scene.startsWith("моб на") ? own : p);
			check(PhantomHunterManager.inDanger(p) == !scene.equals("моб на слуге"), "опасность, " + scene);
			final boolean moved = PhantomMageRetreat.act(p, Clock.now), runs = scene.startsWith("бычок");
			check((moved == runs) && (p.backs == (runs ? 1 : 0)), "отход с питомцем, " + scene + ", шагов " + p.backs);
			if (both)
			{
				m.dead = true;
				check(PhantomHunterManager.inDanger(p), "своего моба слуга добил, а птичку бьют");
			}
			PhantomMageRetreat.forget(p); PhantomClassCards.forget(p); p.hunting = false;
		}
	}

	/** Между подъёмом и следующим тактом слуга может сам восстановить один процент. */
	static void wakeToHeal()
	{
		World.mobs.clear();
		final Player p = player(41, 44, STAFF, 1000, spell(1558, 1500, 15000, 43, 400, 44), spell(1127, 2000, 3000, 68, 0, 44));
		p.servitor = new Servitor(p); p.auto = false; p.sitting = true; p.mp = 300;
		p.servitor.hp = 599; hunter(p);
		check(p.sitting, "встал ради доли процента");
		p.servitor.hp = 580; hunter(p);
		check(!p.sitting, "не встал лечить раненого слугу");
		p.servitor.hp = 590; hunter(p);
		check((p.casts(1127) == 1) && (p.mp == 232), "стоя не вылечил при 59 % HP");
		PhantomClassCards.forget(p); p.hunting = false;
	}

	/** Один обычный моб переключился на хозяина. Слуга между ними, а отход на 450 уводит моба из-под его удара. */
	static void guarded(int id, int level)
	{
		final Skill heal = spell(1127, 2000, 3000, level == 40 ? 62 : level == 44 ? 68 : 83, 0, level);
		final Skill spiral = spell(1558, 1500, 15000, level == 40 ? 38 : level == 44 ? 43 : 50, 400, level);
		final Player p = player(id, level, STAFF, 1050, heal, spiral);
		final boolean spike = (id == 41) && (level >= 44);
		if (spike)
		{
			p.learned.put(1530, spell(1530, 2000, 1200, level == 44 ? 23 : 30, 350, level));
			p.build();
		}
		p.servitor = new Servitor(p); p.servitor.px = 55;
		final Monster first = only(95); first.level = level; first.blow = 15; first.turnOn(p); p.target = first;
		live(p, 60, () -> {
			if (World.mobs.stream().noneMatch(m -> !m.dead))
			{
				final Monster next = new Monster(); next.level = level; next.blow = 15; next.px = 95; next.turnOn(p); World.mobs.add(next);
			}
		});
		check(!p.dead && !p.servitor.dead && (p.kills >= (spike ? 8 : 6)), "вместе убили всего " + p.kills);
		check((p.backs == 0) && (Math.hypot(p.px, p.py) <= 60) && (p.chase == 0), "увёл моба от слуги, отходов " + p.backs + ", смещение " + (int) Math.hypot(p.px, p.py));
		check((p.casts(1558) >= 2) && (!spike || (p.casts(1530) >= 5)), "хозяин почти не бил " + p.names());
		check((p.satFor == 0) && (p.casts(1127) == 0), "под ударами сел или лечит здорового слугу");
		PhantomMageRetreat.forget(p); PhantomClassCards.forget(p); p.hunting = false;
	}

	static void summoner()
	{
		final Skill heal = spell(1127, 2000, 3000, 30, 0, 40), pain = new Skill(1262, true, 0, 0, 0, 0, 0, 40); pain.toggle = true;
		final Player p = player(14, 45, STAFF, 700, spell(1558, 2000, 15000, 40, 400, 45), spell(1220, 2800, 1200, 25, 250, 35), spell(1172, 1000, 1000, 20, 200, 35), heal, pain);
		p.servitor = new Servitor(p); p.mp = 400;
		run(p, 150, 45, false);
		// Первым бьёт слуга; хозяин стоит в стороне, с посохом не бегает и визардовых ударов не вспоминает.
		check(p.openedBy("servitor") >= (p.opened.size() * 0.8), "первым бил не слуга: " + p.opened.values());
		check(p.chase < 60, "с посохом пробежал к мобам " + (int) p.chase);
		check(p.loose == 0, "махал посохом, когда его не били: " + p.loose);
		check((p.casts(1220) == 0) && (p.casts(1172) == 0), "отставшие удары визарда: " + p.names());
		check(p.servitor.deaths == 0, "слуга погиб, хилов " + p.casts(1127));
		check(p.painSitting < 3000, "сидит с Transfer Pain " + p.painSitting + " мс");
		check(p.restless == 0, "встал и сел, ничего не сделав, раз: " + p.restless);
		check(p.kills >= 5, "убили всего " + p.kills);
	}

	static void alone()
	{
		// Слуги нет и позвать не на что: между редкими Dimension Spiral бьёт прежними, пока они проходят, а не ждёт пятнадцать секунд.
		final Player p = player(14, 41, STAFF, 1500, spell(1558, 2000, 15000, 40, 400, 41), spell(1220, 2800, 1200, 25, 250, 35));
		run(p, 60, 41, false);
		check(p.idle < 12000, "простоял " + p.idle + " мс из минуты");
		check(p.casts(1220) >= 6, "в паузах бил всего " + p.casts(1220));
		check(p.chase < 60, "с посохом пробежал к мобам " + (int) p.chase);
	}

	static void warrior()
	{
		final Player p = player(0, 15, SWORD, 120, blow(3, 3000, 12, 150));
		run(p, 60, 15, false);
		check(p.kills >= 3, "убил всего " + p.kills);
		check(p.split == 0, "меч бил одного, умение — другого: " + p.split);
		check(p.sits.isEmpty() || (p.hp < p.max * 0.95), "сел ради маны");
		check(p.idle < 6000, "простоял " + p.idle + " мс");
	}

	// ---------- С 40-го: карточки High Five ----------

	static Skill self(int id, int hit, int reuse, int mp, int sec) { return new Skill(id, false, 0, hit, reuse, mp, 0, 40).own(sec); }
	static Skill strike(int id, int range, int hit, int reuse, int mp, int power) { return new Skill(id, false, range, hit, reuse, mp, power, 40); }

	/** Вокруг него уже дерутся столько мобов. */
	static void gang(Player p, int count, int level, int blow)
	{
		World.mobs.clear();
		for (int i = 0; i < count; i++) { final Monster m = new Monster(); m.px = 55; m.py = (i * 40) - 40; m.level = level; m.blow = blow; World.mobs.add(m); m.hurt(1, p, "gang"); }
	}

	/** Воин с 40-го жмёт своё, а не стоит: первое дело, на которое не хватает заряда, камня или дистанции, очередь не запирает. */
	static void lively(Player p, int seconds, int kills)
	{
		check(p.kills >= kills, "убил всего " + p.kills + ", жал " + p.names());
		check(p.idle < seconds * 100L, "простоял " + p.idle + " мс");
		check(p.split <= 2, "меч бил одного, умение — другого: " + p.split);
		check(p.casts(3) == 0, "жмёт удар первой профессии");
	}

	static long opened(Player p, int id) { return p.opened.values().stream().filter(("cast " + id)::equals).count(); }

	static Player gladiator(int stones)
	{
		final Player p = player(2, 58, new Weapon("DUAL", 0), 700, strike(3, 40, 1080, 3000, 17, 400), self(8, 900, 0, 5, 0).gives(1).rank(4).blood(4), strike(6, 600, 1900, 3000, 40, 300).charges(2), strike(5, 40, 1730, 3000, 80, 380).charges(3), strike(261, 40, 1670, 5000, 110, 500).charges(4), strike(9, 40, 720, 2000, 60, 300).circle(200).stones(3, 2),
			self(121, 1500, 150000, 27, 600).heals(25), self(78, 1500, 45000, 19, 60));
		p.bag.put(5589, stones);
		return p;
	}

	static void gladiator()
	{
		Player p = gladiator(0);
		run(p, 90, 58, false);
		lively(p, 90, 6);
		check(opened(p, 6) >= p.opened.size() * 0.7, "бой открывает не Sonic Blaster: " + p.opened.values());
		check((p.casts(261) == 0) && (p.casts(5) == 0), "тяжёлые удары по обычным: " + p.names());
		check((p.casts(8) > 0) && (p.casts(9) == 0), "зарядился раз: " + p.casts(8));
		check(p.hpAtSit.stream().allMatch(hp -> hp < 60), "сел ради маны: " + p.hpAtSit);
		// Толстые: ради них и копит.
		shape = m -> m.hp = m.max = 2000; p = gladiator(0); run(p, 60, 58, false); shape = m -> {};
		check(p.casts(261) + p.casts(5) >= 1, "толстого бьёт как обычного: " + p.names());
		lively(p, 60, 2);
		// Набежала пачка: камни есть — бьёт всех, нет — дерётся дальше, а не ждёт их.
		for (int stones : new int[] {0, 9})
		{
			p = gladiator(stones); p.charges = 4; gang(p, 4, 58, 22);
			live(p, 20, () -> {});
			check(stones == 0 ? p.casts(9) == 0 : p.casts(9) >= 2, "камней " + stones + ", массовых " + p.casts(9)); check(p.kills >= (stones == 0 ? 1 : 3), "камней " + stones + ", убил " + p.kills);
		}
	}

	static void tyrant()
	{
		final Skill fists = self(222, 0, 0, 8, 0).switched(0.15);
		final Player p = player(48, 60, new Weapon("DUALFIST", 0), 700, strike(3, 40, 1080, 3000, 17, 400), self(50, 900, 0, 5, 0).gives(1).rank(5).blood(4), strike(54, 600, 1900, 4000, 35, 250).charges(1), strike(284, 40, 1360, 4000, 70, 380).charges(2), strike(280, 40, 1900, 4000, 60, 260), strike(281, 40, 1360, 3000, 50, 200).effect(AbnormalType.STUN, 9), strike(17, 40, 780, 3000, 70, 300).circle(200).stones(2, 1),
			strike(81, 40, 1360, 300000, 0, 600).blood(100), self(109, 2000, 30000, 41, 300), fists);
		shape = m -> m.blow = 40; run(p, 120, 60, false); shape = m -> {};
		lively(p, 120, 7);
		check(opened(p, 54) >= p.opened.size() * 0.6, "на подходе не бьёт Force Blaster: " + p.opened.values());
		check((p.casts(284) > 0) && (p.casts(54) > 0) && (p.casts(81) == 0), "удары: " + p.names());
		check(p.broke == 0, "сидел с Fury Fists: " + p.broke);
		check(p.isAffectedBySkill(109), "без тотема");
	}

	static void destroyer()
	{
		final Player p = player(46, 62, SWORD, 500, strike(3, 40, 1080, 3000, 17, 400), strike(190, 40, 1080, 3000, 60, 260), strike(315, 40, 1620, 7000, 0, 420).blood(50), self(121, 1500, 150000, 30, 600).heals(25), self(94, 1500, 75000, 25, 90), self(176, 1500, 300000, 25, 90).effect(AbnormalType.PINCH, 90), self(139, 1500, 600000, 24, 90).effect(AbnormalType.PINCH, 90));
		shape = m -> m.blow = 38; run(p, 150, 62, false); shape = m -> {};
		lively(p, 150, 9);
		check(p.casts(315) >= 4, "Crush of Doom жал всего " + p.casts(315));
		check(p.casts(176) <= 1, "Frenzy: " + p.casts(176));
		check(p.fury == 0, "сел под Frenzy: " + p.hpAtSit);
		check(!p.dead, "умер, HP на отдыхе " + p.hpAtSit);
		check(p.hpAtStart.stream().allMatch(hp -> hp >= 54), "пошёл к новому мобу побитым: " + p.hpAtStart);
	}

	/** Толстый моб и половина HP: Frenzy — и бить дальше, а не садиться. */
	static void frenzy()
	{
		final Player p = player(46, 62, SWORD, 500, strike(190, 40, 1080, 3000, 60, 260), strike(315, 40, 1620, 7000, 0, 420).blood(50), self(121, 1500, 150000, 30, 600).heals(25), self(176, 1500, 300000, 25, 90).effect(AbnormalType.PINCH, 90), self(139, 1500, 600000, 24, 90).effect(AbnormalType.PINCH, 90));
		p.up.put(121, Clock.now + 600000); p.hp = 620; gang(p, 1, 62, 30); World.mobs.get(0).hp = World.mobs.get(0).max = 3000;
		live(p, 30, () -> {});
		check((p.casts(176) == 1) && (p.casts(139) == 0), "Frenzy " + p.casts(176) + ", Guts " + p.casts(139));
		check((p.fury == 0) && (p.kills == 1), "сел: " + p.hpAtSit + ", убил " + p.kills);
	}

	static void warlord()
	{
		final Player p = player(3, 56, new Weapon("POLE", 0), 900, strike(3, 40, 1080, 3000, 17, 400), strike(36, 0, 1070, 4000, 55, 220).circle(150), strike(48, 0, 1080, 5000, 80, 180).circle(150).effect(AbnormalType.STUN, 9), strike(452, 0, 500, 5000, 52, 0).circle(150).effect(AbnormalType.STUN, 9), strike(920, 80, 1080, 3000, 60, 260), self(121, 1500, 150000, 27, 600).heals(25), self(78, 1500, 45000, 19, 60), self(181, 1500, 900000, 25, 0).heals(100));
		shape = m -> { m.px *= 0.7; m.py *= 0.7; }; run(p, 120, 56, false); shape = m -> {};
		lively(p, 120, 7);
		check((p.casts(36) >= 2) && (p.packs.stream().filter(n -> n >= 2).count() >= p.packs.size() * 0.8), "пачки: " + p.packs + " " + p.names());
		check(p.crowd <= 3, "набрал лишних: " + p.crowd);
		check(p.hpAtSit.stream().allMatch(hp -> hp < 60) && !p.dead, "отдыхал при HP " + p.hpAtSit);
		check(p.casts(920) > 0, "по одному не бьёт, а мана стоит");
	}

	static void berserker()
	{
		final Player p = player(127, 62, new Weapon("ANCIENTSWORD", 0), 700, strike(3, 40, 1080, 3000, 17, 400), strike(494, 600, 800, 4000, 40, 220).leap(200).effect(AbnormalType.STUN, 9), strike(477, 40, 1500, 3000, 45, 260), strike(497, 40, 2200, 7000, 65, 420), strike(496, 0, 1500, 4000, 60, 220).circle(150), self(833, 1500, 900000, 94, 0).heals(100), self(483, 1000, 900000, 20, 30), self(1432, 2000, 2000, 20, 1200), self(482, 2000, 75000, 25, 90),
			self(481, 0, 0, 0, 0).switched(0), self(480, 0, 0, 0, 0).switched(0));
		shape = m -> { m.px *= 1.6; m.py *= 1.6; }; run(p, 90, 62, false); shape = m -> {};
		lively(p, 90, 6);
		check(opened(p, 494) >= 2, "не влетает плечом: " + p.opened.values());
		check(p.glow.containsAll(Set.of(480, 481)) && p.isAffectedBySkill(1432), "без своих бафов: " + p.glow);
		check((p.casts(497) >= 3) && (p.casts(477) >= 2), "удары: " + p.names());
	}

	static void dagger()
	{
		final Player p = player(8, 45, new Weapon("DAGGER", 0), 700, strike(3, 40, 1080, 3000, 17, 400), strike(30, 40, 1080, 3000, 60, 600).flank(), strike(263, 40, 1080, 3000, 36, 260), self(111, 1000, 900000, 20, 30));
		run(p, 90, 45, false);
		lively(p, 90, 6);
		check(opened(p, 30) >= p.opened.size() * 0.7, "бой открывает не ударом в спину: " + p.opened.values());
		check(p.faced == 0, "бил в лицо: " + p.faced);
		check(p.actions.contains(2) || (p.target == null) || (((Monster) p.target).victim == null), "дерётся без автоатаки");
	}

	static void sagittarius()
	{
		final Player p = player(9, 58, BOW, 700, strike(56, 700, 3000, 6000, 30, 400), strike(19, 900, 3000, 3000, 75, 380), strike(101, 900, 3000, 3000, 60, 220).effect(AbnormalType.STUN, 9), self(99, 1500, 3000, 20, 1200), self(303, 2000, 4000, 0, 1200).blood(40), self(415, 2000, 4000, 27, 1200), self(416, 2000, 4000, 27, 1200), self(417, 2000, 8000, 0, 0).blood(80).restores(160), self(111, 1000, 900000, 20, 30)); p.mp = 330;
		run(p, 200, 58, false);
		check(p.kills >= 6, "убил всего " + p.kills + ", жал " + p.names());
		check(p.denied == 0, "хотел выстрелить без маны, раз: " + p.denied);
		check((p.casts(417) >= 2) && (p.sitting(200) < 20), "обменов " + p.casts(417) + ", сидит " + p.sitting(200) + " % времени: " + p.sits);
		check(p.casts(56) == 0, "жмёт Power Shot");
		check(p.up.keySet().containsAll(Set.of(99, 303, 415, 416)), "бафы: " + p.up.keySet());
	}

	static void arbalester()
	{
		final Player p = player(130, 58, CROSSBOW, 700, strike(56, 700, 3000, 6000, 30, 400), strike(507, 900, 3000, 3000, 70, 380), strike(522, 900, 1500, 3000, 15, 0).effect(AbnormalType.PD_DOWN, 30), strike(627, 200, 1500, 15000, 60, 220).effect(AbnormalType.OTHER, 3), self(518, 1500, 45000, 40, 0), self(490, 2500, 3000, 20, 1200), self(469, 2000, 2000, 11, 1200), self(482, 2000, 75000, 25, 90), self(622, 1500, 900000, 40, 20));
		run(p, 120, 58, false);
		check(p.kills >= 5, "убил всего " + p.kills + ", жал " + p.names());
		check(p.hpAtSit.stream().allMatch(hp -> hp < 60), "сел ради маны: " + p.sits);
		check((p.casts(522) >= 4) && (p.casts(507) >= 2), "удары: " + p.names());
		check(p.log.stream().filter(e -> e.kind.equals("cast") && (e.id == 507)).allMatch(e -> e.mp >= 155), "Twin Shot съел ману на спасение");
	}

	static void bounty()
	{
		PhantomHuntersConfig.HUNTER_SPOIL = true;
		final Player p = player(55, 60, CLUB, 700, strike(3, 40, 1080, 3000, 17, 400), new Skill(254, false, 40, 1800, 3000, 50, 0, 60), new Skill(302, false, 40, 1800, 3000, 110, 0, 60).area(200), new Skill(42, false, 40, 500, 0, 3, 0, 1), new Skill(444, false, 0, 500, 3000, 12, 0, 28).circle(200), strike(997, 40, 800, 5000, 50, 260), strike(190, 40, 1080, 3000, 55, 260), strike(260, 40, 1080, 3000, 50, 180).effect(AbnormalType.STUN, 9));
		run(p, 150, 60, false);
		PhantomHuntersConfig.HUNTER_SPOIL = false;
		lively(p, 150, 7);
		check(p.casts(42) + p.casts(444) >= p.spoiled * 0.6, "свипнул всего " + p.casts(42) + " из " + p.spoiled);
	}

	/** С рапирой — магия на подходе, дошёл — уколы; с посохом — чистый маг. */
	static void soulbreaker(boolean staff)
	{
		final Skill pain = spell(1436, 1200, 3000, 25, 240, 60), circle = spell(1438, 1800, 5000, 45, 220, 60).area(150), mark = spell(1435, 1200, 11000, 20, 0, 60).effect(AbnormalType.OTHER, 30);
		final Player p = player(129, 62, new Weapon(staff ? "STAFF" : "RAPIER", 0), 900, pain, circle, mark, strike(504, 40, 1500, 3000, 45, 260), strike(506, 40, 1500, 3000, 45, 450), strike(505, 40, 1500, 3000, 45, 500), self(1441, 2000, 2000, 40, 1200), self(622, 1500, 900000, 40, 20), self(837, 1000, 300000, 53, 8).effect(AbnormalType.INVINCIBILITY, 8), self(469, 2000, 2000, 11, 1200));
		if (staff) { p.learned.keySet().removeAll(List.of(504, 505, 506)); p.build(); }
		run(p, 90, 62, false);
		check(p.kills >= (staff ? 4 : 6), "убил всего " + p.kills + ", жал " + p.names());
		check(opened(p, 1436) + opened(p, 1438) >= p.opened.size() * 0.7, "бой открывает не магией издалека: " + p.opened.values());
		check((p.casts(1435) == 0) && (p.casts(506) == 0) && (p.casts(505) == 0), "метка на обычном мобе или Shining Edge: " + p.names());
		if (staff) { check((p.chase < 60) && (p.loose == 0), "с посохом пробежал к мобам " + (int) p.chase); check(p.idle < 20000, "простоял " + p.idle); return; }
		check(p.casts(504) >= 5, "вплотную не колет: " + p.names());
		check(p.idle < 9000, "простоял " + p.idle + " мс");
		// Толстый: метка, под ней Checkmate.
		final Player q = player(129, 62, new Weapon("RAPIER", 0), 900, pain, mark, strike(504, 40, 1500, 3000, 45, 260), strike(506, 40, 1500, 3000, 45, 450)); gang(q, 1, 62, 22); World.mobs.get(0).hp = World.mobs.get(0).max = 3000;
		live(q, 25, () -> {});
		check((q.casts(1435) >= 1) && (q.casts(506) >= 3), "метка и Checkmate: " + q.names());
	}

	/** Sonic Barrier: пока неуязвим, только отходит, а потом садится или дерётся дальше. */
	static void barrier(boolean party)
	{
		final Player p = player(88, 80, new Weapon("DUAL", 0), 700, self(8, 900, 0, 5, 0).gives(1).rank(8).blood(4), strike(6, 600, 1900, 3000, 40, 300).charges(2), strike(345, 600, 1500, 0, 5, 220).gives(1).blood(8), self(442, 2000, 900000, 65, 10).charges(5).effect(AbnormalType.INVINCIBILITY, 10)); p.charges = 8; p.hp = 290;
		gang(p, 3, 80, 45); if (party) { p.party = true; p.auto = false; p.target = World.mobs.get(0); }
		live(p, 12, () -> {});
		check(p.casts(442) == 1, "Sonic Barrier нажал раз: " + p.casts(442) + ", HP " + (int) p.hp);
		check(p.broke == 0, "сбил неуязвимость ударом");
	}

	/** Босс смотрит на него и HP немного: запрещённый удар пропускает и бьёт остальным, а не жмёт его без конца. Ведёт такт напарника. */
	static void boss(int classId)
	{
		final Player p = classId == 8 ? player(8, 76, new Weapon("DAGGER", 0), 900, strike(30, 40, 1080, 3000, 60, 600).flank(), strike(263, 40, 1080, 3000, 36, 260), self(111, 1000, 900000, 20, 30))
			: classId == 46 ? player(46, 66, SWORD, 900, strike(315, 40, 1620, 7000, 0, 420).blood(50), strike(190, 40, 1080, 3000, 60, 260))
			: player(129, 62, new Weapon("RAPIER", 0), 900, spell(1436, 1200, 3000, 25, 240, 60), spell(1435, 1200, 11000, 20, 0, 60).effect(AbnormalType.OTHER, 30), strike(504, 40, 1500, 3000, 45, 260), strike(506, 40, 1500, 3000, 45, 450).under(1435));
		final Monster m = only(60); m.raid = true; m.level = 60; m.hp = m.max = 90000; m.blow = 0; m.hurt(1, p, "gang"); p.target = m; p.party = true; p.auto = false; p.hp = classId == 46 ? 300 : 1000;
		live(p, 30, () -> { if (p.classId == 46) p.hp = 300; });
		check(p.swings + p.log.size() >= 12, "ударил всего " + p.swings + ", жал " + p.names());
		check(p.vetoed == 0, "нажал запрещённое, раз: " + p.vetoed);
		check(p.casts(classId == 8 ? 263 : classId == 46 ? 190 : 506) >= (classId == 129 ? 3 : 5), "жал: " + p.names());
		check(classId != 129 || (p.casts(1435) >= 1), "метки на боссе нет, и Checkmate мёртв: " + p.names());
	}

	/**
	 * Дорога: такта охоты нет, очередь отпущена, и жмёт её один автобой. Моб лицом к нему: удар в спину не жмёт, остальными и рукой бьёт, а дошёл и ударил не позже, чем с выключенными карточками.
	 * Rogue до 40-го условия на спину не знает: у него ничего не меняется.
	 */
	static void road(int classId, boolean attacked)
	{
		final long[] first = new long[2]; final int[] done = new int[2];
		for (int on = 1; on >= 0; on--)
		{
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = on == 1;
			final Player p = classId == 7 ? player(7, 35, new Weapon("DAGGER", 0), 700, strike(16, 40, 1080, 3000, 25, 260))
				: player(classId, 45, new Weapon("DAGGER", 0), 700, strike(30, 40, 1080, 3000, 60, 600).flank(), strike(263, 40, 1080, 3000, 36, 260), strike(409, 40, 1080, 5000, 40, 200));
			final Monster m = only(700); m.level = p.level; m.hp = m.max = 90000; m.blow = 0; m.heading = 32768; if (attacked) m.hurt(1, p, "gang"); final double whole = m.hp; p.hunting = false; PhantomClassCards.beat(); /* в дороге сверка идёт и без цели */ p.target = m;
			final long from = Clock.now; final int at = on; live(p, 25, () -> { if ((first[at] == 0) && (m.hp < whole)) first[at] = Clock.now - from; });
			done[on] = p.swings + p.log.size();
			if (on == 1)
			{
				check((p.vetoed == 0) && (p.faced == 0) && (p.casts(30) == 0), "жмёт в спину мобу, который смотрит на него: запретов " + p.vetoed + ", " + p.names());
				check((p.swings >= 8) && p.actions.contains(2), "стоит: ударов рукой " + p.swings);
				check((classId != 7) || (p.casts(16) >= 4), "потерял свой удар " + p.names());
				// Сошёл с места за спину — удар возвращается на своё место в очереди.
				if (classId != 7) { m.heading = 0; m.victim = null; m.px = 5000; p.px = 4900; PhantomClassCards.beat(); check(p.skills.contains(30) && (p.skills.indexOf(30) == 0), "за спиной удара в спину нет: " + p.skills); }
			}
		}
		PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
		check((first[1] > 0) && (first[1] <= first[0] + 700), "подходил дольше: " + first[1] + " мс вместо " + first[0]);
		check(done[1] * 4 >= done[0] * 3, "ударов стало меньше: " + done[1] + " вместо " + done[0]);
	}

	/** Дуэль: соперник смотрит на него. Порядок ударов — весь список, запрещённый сейчас пропускается. */
	static void duel()
	{
		final Player p = player(8, 76, new Weapon("DAGGER", 0), 900, strike(30, 40, 1080, 3000, 60, 600).flank(), strike(263, 40, 1080, 3000, 36, 260)), rival = new Player(); World.mobs.clear();
		rival.weapon = SWORD; rival.px = 60; rival.facing = 32768; rival.hp = rival.max = 90000; p.duel = true; p.auto = false; p.hunting = false; p.target = rival;
		live(p, 30, () -> {});
		check((p.swings >= 8) && (p.casts(263) >= 5) && (p.vetoed == 0), "мечом " + p.swings + ", запретов " + p.vetoed + ", жал " + p.names());
	}

	/** Battle Roar в пати: его жмёт такт, а удары он не запирает. */
	static void roar()
	{
		final Player p = player(3, 56, new Weapon("POLE", 0), 900, strike(36, 0, 1070, 4000, 55, 220).circle(150), strike(48, 0, 1080, 5000, 80, 180).circle(150).effect(AbnormalType.STUN, 9), self(121, 1500, 150000, 27, 600).heals(25), self(78, 1500, 45000, 19, 60)); p.up.put(121, Clock.now + 600000L); p.hp = 550;
		gang(p, 3, 56, 30); for (Monster m : World.mobs) m.hp = m.max = 4000; p.party = true; p.auto = false; p.target = World.mobs.get(0);
		live(p, 25, () -> {});
		check((p.casts(36) >= 3) && (p.casts(48) >= 1), "ниже 60 % HP не жмёт ударов: " + p.names());
		check(p.casts(121) == 1, "Battle Roar не вылечил: " + p.names());
	}

	/** Моб за оградой: видно, а не дойти. Spoil не может гнать к нему без конца, иначе такт не доходит ни до отдыха, ни до сброса застывшей цели. */
	static void wall()
	{
		PhantomHuntersConfig.HUNTER_SPOIL = true;
		final Player p = player(54, 32, CLUB, 320, blow(100, 3000, 26, 120), new Skill(254, false, 40, 1000, 3000, 25, 0, 40));
		p.target = only(700); ((Monster) p.target).fence = 300; p.hp = 300;
		live(p, 20, () -> {});
		check(!p.sits.isEmpty(), "побитый так и бежит к мобу, до которого не дойти");
		// А долгий, но идущий подход — не повод бросать Spoil.
		final Player q = player(54, 32, CLUB, 320, blow(100, 3000, 26, 120), new Skill(254, false, 40, 1000, 3000, 25, 0, 40)); q.run = 90;
		q.target = only(1300);
		live(q, 24, () -> {});
		check(q.spoiled == 1, "до далёкого моба дошёл, а Spoil уже бросил");
		PhantomHuntersConfig.HUNTER_SPOIL = false;
	}

	/** Маны нет ни на один удар: такт напарника посылает мага с посохом, и сверка ему не мешает. */
	static void dry()
	{
		final Player p = player(11, 32, STAFF, 500, spell(1220, 2800, 1200, 120, 300, 31), spell(1184, 2100, 2000, 110, 120, 20)); p.mp = 0; p.party = true; p.auto = false;
		p.target = only(700);
		live(p, 8, () -> {});
		check(p.swings > 0, "за восемь секунд не дошёл до моба в семистах, осталось " + (int) p.calculateDistance2D(p.target));
		live(p, 20, () -> {});
		check(p.swings >= 10, "посохом ударил всего " + p.swings);
	}

	/** Спор за моба (PhantomSpotDispute): автобой выключен, атака поставлена один раз на двенадцать секунд. Действие «автоатака» могло остаться с прошлого боя. */
	static void dispute()
	{
		for (boolean left : new boolean[] {false, true})
		{
			final Player p = player(11, 32, STAFF, 1500, spell(1220, 2800, 1200, 20, 300, 31), spell(1184, 2100, 2000, 12, 120, 20)); p.disputes = true; p.auto = false;
			final Monster m = only(500); p.target = m; PhantomClassCards.tick(p, Clock.now); if (left) p.actions.add(2);
			p.ai.setIntentionAttack(m);
			live(p, 12, () -> {});
			check(p.swings > 0, "заявил права на моба и стоит" + (left ? ", автоатака была" : ""));
		}
	}

	/** Дорога, возврат из далёкой жизни и помощь в пати. Порядок задают другие, условия удара по мобу остаются. */
	static void released()
	{
		// У мастера Armor Crush (362) остаётся только на толстых, у Fatal Strike (190) ниже порог добивания.
		final int mark = 362;
		final Skill hit = strike(190, 40, 1080, 6000, 45, 280);
		final Skill strike = strike(mark, 40, 1300, 4000, 35, 220).effect(AbnormalType.OTHER, 12);
		for (boolean party : new boolean[] {false, true})
		{
			final Player p = player(118, 78, CLUB, 1200, hit, strike);
			final Monster m = only(35); m.level = 78; m.blow = 4; p.target = m;
			PhantomClassCards.tick(p, Clock.now);
			p.hunting = false; p.party = party; p.auto = !party;
			PhantomClassCards.settle(p, Clock.now + 1);
			check(!p.auto || p.skills.equals(List.of(190)), "в дороге осталась метка " + p.skills);
			check(!PhantomClassCards.may(p, strike, m) && PhantomClassCards.may(p, hit, m), "условия удара отпущены с очередью");
			live(p, 18, () -> m.hp = m.max);
			check((p.casts(mark) == 0) && (p.casts(190) >= 2) && (p.swings > 0) && (p.vetoed == 0), "обычный моб, пати " + party + ", отмен " + p.vetoed + ", " + p.names());
			PhantomClassCards.forget(p);
		}
		final Player p = player(118, 78, CLUB, 1200, hit, strike);
		final Monster m = only(35); m.level = 78;
		p.auto = false; p.hunting = false; p.target = null;
		PhantomClassCards.beat();
		check(p.skills.equals(List.of(190, mark)), "пока спит, испорчена полная очередь");
		p.auto = true; p.target = m; PhantomClassCards.beat();
		check(p.skills.equals(List.of(190)), "после пробуждения " + p.skills);
		p.build();
		check(p.skills.equals(List.of(190)), "после пересборки " + p.skills);
		p.target = new Player(); PhantomClassCards.release(p);
		check(p.skills.equals(List.of(190, mark)), "начал PvP с урезанной очередью");
		p.target = m; PhantomClassCards.release(p);
		check(p.skills.equals(List.of(190)), "после игрока вернулся к мобу с меткой");
		m.max = m.hp = 1800; PhantomClassCards.beat();
		check(p.skills.equals(List.of(190, mark)), "толстому метка не вернулась " + p.skills);
		m.until.put(mark, Clock.now + 4000); PhantomClassCards.beat();
		check(p.skills.equals(List.of(190)) && !PhantomClassCards.may(p, strike, m), "метка поверх действующей");
		m.until.clear(); m.hp = m.max * 0.2; PhantomClassCards.beat();
		check(p.skills.isEmpty(), "добивает за ману " + p.skills);
		m.hp = m.max * 0.5; PhantomClassCards.beat();
		check(p.skills.equals(List.of(190)), "обычный удар не вернулся отдельно " + p.skills);
		m.hp = m.max; PhantomClassCards.beat();
		check(p.skills.equals(List.of(190, mark)), "потерял порядок после двух запретов " + p.skills);
		m.hp = m.max = 1000; m.raid = true; PhantomClassCards.beat();
		check(PhantomClassCards.may(p, strike, m) && p.skills.contains(mark), "запрет перешёл на рейд");
		m.raid = false; m.champion = true; PhantomClassCards.beat();
		check(PhantomClassCards.may(p, strike, m) && p.skills.contains(mark), "запрет перешёл на чемпиона");
		m.champion = false;
		check(Containers.stops(p, strike, m) && PhantomClassCards.may(p, strike, new Player()), "смена цели до сверки или запрет в PvP");
		PhantomClassCards.forget(p);
	}

	static void releasedArea()
	{
		final Player p = player(12, 68, STAFF, 1500, spell(1171, 4000, 1200, 60, 420, 68).circle(200), spell(1230, 4000, 1200, 55, 400, 68));
		final Monster m = only(50); p.target = m; m.turnOn(p);
		PhantomClassCards.beat();
		check(p.skills.equals(List.of(1230)), "массовый удар по одному в дороге " + p.skills);
		for (int i = 0; i < 2; i++) { final Monster add = new Monster(); add.turnOn(p); World.mobs.add(add); }
		PhantomClassCards.beat();
		check(p.skills.equals(List.of(1171, 1230)), "троим не вернулся удар " + p.skills);
		World.mobs.get(1).victim = null;
		check(Containers.stops(p, p.getKnownSkill(1171), p), "массовый удар по себе зацепил мирного");
		PhantomClassCards.forget(p);

		final Player elder = player(30, 68, STAFF, 1500, spell(1028, 2500, 1000, 50, 400, 68));
		final Monster living = only(45); elder.target = living; elder.hunting = false;
		PhantomClassCards.beat();
		check(elder.skills.isEmpty() && elder.actions.contains(2), "лекарь в дороге остался без удара по живому");
		living.undead = true; PhantomClassCards.beat();
		check(elder.skills.equals(List.of(1028)) && !elder.actions.contains(2), "не вернулся удар по нежити");
		PhantomClassCards.forget(elder);

		final Player tank = player(20, 68, SWORD, 1200, strike(984, 40, 1080, 6000, 45, 280), self(110, 1000, 900000, 40, 30));
		final Monster mob = only(35); tank.target = mob; mob.turnOn(tank);
		PhantomClassCards.tick(tank, Clock.now); PhantomClassCards.release(tank);
		check(!tank.skills.contains(110) && !PhantomClassCards.lastStand(tank), "защита попала в обычные удары");
		tank.hp = 390;
		check(PhantomClassCards.lastStand(tank) && (tank.casts(110) == 1), "потерял защиту при малом HP");
		PhantomClassCards.forget(tank);
	}

	/** Дуэль, дорога, ивент: такты охоты кончились, а бой ведут другие — им нужна вся очередь, и скоро. */
	static void leaves()
	{
		for (int classId : new int[] {11, 14})
		{
			final Player p = player(classId, 45, STAFF, 1500, spell(classId == 14 ? 1558 : 1264, 2000, 8000, 40, 400, 45), spell(1220, 2800, 1200, 25, 250, 40), spell(1184, 2100, 2000, 12, 100, 20));
			if (classId == 14) p.servitor = new Servitor(p);
			run(p, 11, 45, false);
			p.hunting = false; p.auto = false; p.target = null;
			run(p, 3, 45, false);
			check(new HashSet<>(p.skills).equals(p.learned.keySet()), "класс " + classId + ": через три секунды в очереди " + p.skills);
			check(!p.actions.contains(2), "класс " + classId + ": остался с автоатакой");
			run(p, 4, 45, false);
			check(new HashSet<>(p.skills).equals(p.learned.keySet()), "класс " + classId + ": очередь снова урезана " + p.skills);
			p.hunting = true;
			run(p, 20, 45, false);
			check(p.log.stream().anyMatch(e -> e.kind.equals("cast")) && (p.kills > 0), "класс " + classId + ": вернулся на охоту и не бьёт");
		}
	}

	/** Хозяин мира снял галочку посреди боя: никто не остаётся с тем, что было в очереди в эту секунду. */
	static void off()
	{
		for (int classId : new int[] {10, 14})
		{
			final Player p = player(classId, 45, STAFF, 1500, spell(classId == 14 ? 1558 : 1177, 2000, 1200, 20, 300, 45), spell(1184, 2100, 2000, 12, 100, 40));
			if (classId == 14) p.servitor = new Servitor(p);
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
			run(p, 9, 45, false);
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = false;
			run(p, 3, 45, false);
			check(p.skills.size() == 2, "класс " + classId + ": осталась урезанная очередь " + p.skills);
			p.idle = 0; p.log.clear();
			run(p, 30, 45, false);
			check((p.idle < 6000) && (p.log.size() > 4), "класс " + classId + ": простоял " + p.idle + " мс из тридцати секунд");
			PhantomHuntersConfig.HUNTER_CLASS_CARDS = true;
			run(p, 20, 45, false);
			check(PhantomClassCards.full(p) != p.skills, "класс " + classId + ": ключ включили, а карточки нет");
		}
	}
}

// ---------- Мир ----------

enum Intention { IDLE, ACTIVE, REST, ATTACK, CAST, MOVE_TO, FOLLOW }
enum AbnormalType { NONE, SPEED_DOWN, ROOT_MAGICALLY, ROOT_PHYSICALLY, SLEEP, STUN, MIGHT, TURN_STONE, PARALYZE, SILENCE, ATTACK_SPEED_DOWN, REDUCE_ABNORMAL, INVINCIBILITY, PD_DOWN, PINCH, OTHER }
enum ZoneId { PEACE }
enum SkillFinishType { REMOVED }
enum TargetType { ONE, SELF }
enum WeaponType { DAGGER }
class Inventory { static final int PAPERDOLL_RHAND = 5; }
class Item { boolean isWeapon() { return true; } Item getTemplate() { return this; } Object getItemType() { return WeaponType.DAGGER; } }
record Location(int x, int y, int z) { int getX() { return x; } int getY() { return y; } int getZ() { return z; } }
class Event { final long at; final String kind; final int id, target; final double mp; Event(long at, String kind, int id, int target, double mp) { this.at = at; this.kind = kind; this.id = id; this.target = target; this.mp = mp; } }
record Ranged(boolean isRanged) {}
class Weapon { final String type; final int mp; Weapon(String type, int mp) { this.type = type; this.mp = mp; } int getMpConsume() { return mp; } Ranged getItemType() { return new Ranged(type.equals("BOW")); } }
class Skill
{
	final int id, castRange, hit, reuse, mp, power, level; final boolean magic; boolean toggle;
	// Условия и цена из датапака: заряды (тратит и только требует), камни, своё HP, круг удара, рывок не ближе, удар в спину, эффект на мобе, свой баф и лечение им, сколько зарядов даёт.
	int charges, need, item, items, hpCost, area, min, rank = 10, heal, gain, mana; int under, stack; boolean aura, flank, self; Skill under(int mark) { under = mark; return this; } AbnormalType type; long time; double drain;
	Skill charges(int n) { charges = n; need = n; return this; } Skill stones(int n, int charge) { item = 5589; items = n; need = charge; return this; } Skill blood(int n) { hpCost = n; return this; } Skill circle(int r) { area = r; aura = true; return this; } Skill area(int r) { area = r; return this; } Skill leap(int from) { min = from; return this; } Skill flank() { flank = true; return this; }
	Skill effect(AbnormalType t, int sec) { type = t; time = sec * 1000L; return this; } Skill own(int sec) { self = true; time = sec * 1000L; return this; } Skill heals(int percent) { heal = percent; return this; } Skill gives(int n) { gain = n; return this; } Skill rank(int n) { rank = n; return this; } Skill restores(int n) { mana = n; return this; } Skill switched(double hp) { toggle = true; drain = hp; return this; }
	Skill(int id, boolean magic, int castRange, int hit, int reuse, int mp, int power, int level) { this.id = id; this.magic = magic; this.castRange = castRange; this.hit = hit; this.reuse = reuse; this.mp = mp; this.power = power; this.level = level; }
	int getId() { return id; } String getName() { return "s" + id; } boolean isMagic() { return magic; } boolean isActive() { return !toggle; } boolean isToggle() { return toggle; } int getCastRange() { return castRange; } int getHitTime() { return hit; } int getReuseDelay() { return reuse; } int getMagicLevel() { return level; } int getLevel() { return id == 254 ? 3 : rank; } int getHpConsume() { return hpCost; } int getAffectRange() { return area; } int getChargeConsumeCount() { return charges; } int getAbnormalTime() { return (int) (time / 1000); }
	int getMpConsume() { return mp; } int getMpInitialConsume() { return 0; } int getItemConsumeId() { return item; } int getItemConsumeCount() { return items; } int getReuseHashCode() { return id; } TargetType getTargetType() { return TargetType.ONE; } boolean checkCondition(Player a, Object b, boolean c) { return ((under == 0) || ((b instanceof Creature m) && m.isAffectedBySkill(under))) && ((stack == 0) || (a.stacks.getOrDefault(stack, 0) >= 3)) && (a.charges >= need) && (a.bag.getOrDefault(item, 0) >= items); }
	AbnormalType getAbnormalType() { return type != null ? type : (id == 1184) || (id == 1160) ? AbnormalType.SPEED_DOWN : id == 1201 ? AbnormalType.ROOT_MAGICALLY : id == 100 ? AbnormalType.STUN : AbnormalType.NONE; }
}
class WorldObject { static int ids = 100; static final Deque<Integer> FREE = new ArrayDeque<>(); final int objectId = (this instanceof Monster) && !FREE.isEmpty() ? FREE.poll() : ++ids; double px, py; int getObjectId() { return objectId; } int getX() { return (int) px; } int getY() { return (int) py; } int getZ() { return 0; } int getHeading() { return 0; } double calculateDistance2D(WorldObject o) { return Math.hypot(px - o.px, py - o.py); } boolean isPlayable() { return false; } Player asPlayer() { return null; } boolean isMonster() { return false; } }
class Creature extends WorldObject
{
	double hp = 1000, max = 1000, run = 126; int level = 15; boolean dead, moving, stunned; long combatUntil, attackUntil; Double toX, toY; WorldObject target; final AI ai = new AI(this);
	record Body(double getCollisionRadius, Set<Integer> getClans, int getClanHelpRange) { boolean isClan(Set<Integer> other) { return getClans.stream().anyMatch(other::contains); } } Body getTemplate() { return new Body(10, Set.of(), 0); }
	double getCurrentHp() { return hp; } double getMaxHp() { return max; } boolean isDead() { return dead; } boolean isAlikeDead() { return dead; } int getLevel() { return level; } boolean isMoving() { return moving; } double getRunSpeed() { return run; } WorldObject getTarget() { return target; } void setTarget(WorldObject o) { target = o; } AI getAI() { return ai; } boolean isInCombat() { return Clock.now < combatUntil; }
	/** Ограда вокруг моба: ближе не подойти. */
	boolean fenced(Creature m) { return (m instanceof Monster one) && (calculateDistance2D(m) <= one.fence); }
	boolean attacking() { return Clock.now < attackUntil; } boolean isAttackingNow() { return attacking(); } void setRunning() {} String getName() { return "c" + objectId; } int getInstanceId() { return 0; } boolean isAutoAttackable(Player p) { return false; } boolean isInsideZone(ZoneId z) { return false; } boolean isAffectedBySkill(int id) { return false; } boolean isRaid() { return false; } boolean isInsideRadius3D(Creature c, int r) { return calculateDistance2D(c) <= r; } boolean isInsideRadius2D(WorldObject o, double r) { return calculateDistance2D(o) <= r; }
	void walk(double x, double y) { final double left = Math.hypot(x - px, y - py), step = run * 0.05; moving = left > step; if (moving) { px += (x - px) / left * step; py += (y - py) / left * step; } else { px = x; py = y; } }
	void hurt(double by, Creature from, String how) { hp -= by; combatUntil = Clock.now + 15000; from.combatUntil = combatUntil; if (hp <= 0) { hp = 0; dead = true; } }
}
/** Намерения игрока, как в PlayerAI: перед кастом нынешнее запоминается, после каста возвращается; посреди каста атаку поставить нельзя. */
class AI
{
	final Creature me; Intention intention = Intention.IDLE, saved; Creature attack, savedAttack, castAt; Skill skill;
	AI(Creature me) { this.me = me; }
	Intention getIntention() { return intention; } Creature getAttackTarget() { return attack; }
	void setIntentionActive() { intention = Intention.IDLE; attack = null; saved = null; me.toX = null; me.moving = false; } void setIntentionIdle() { setIntentionActive(); }
	void setIntentionAttack(WorldObject o) { if ((me instanceof Player p) && p.casting) return; intention = Intention.ATTACK; attack = (Creature) o; saved = null; me.toX = null; }
	void setIntentionMoveTo(WorldObject o) { move(o.px, o.py); } void setIntentionMoveTo(Location at) { move(at.x(), at.y()); }
	private void move(double x, double y) { if ((me instanceof Player p) && p.casting) return; intention = Intention.MOVE_TO; attack = null; saved = null; me.toX = x; me.toY = y; me.moving = true; if ((me instanceof Player p) && PhantomTactics.kiting(p, Clock.now)) p.backs++; }
	void cast(Skill s, Creature at) { if (intention != Intention.CAST) { saved = intention; savedAttack = attack; } intention = Intention.CAST; skill = s; castAt = at; me.toX = null; }
	void finish() { final Intention back = saved; saved = null; intention = Intention.IDLE; if ((back == Intention.ATTACK) && (savedAttack != null) && !savedAttack.dead) setIntentionAttack(savedAttack); }
}
class Playable extends Creature { boolean isPlayable() { return true; } }
class Summon extends Playable { int getMaxMp() { return 0; } double getCurrentMp() { return 0; } }
class Servitor extends Summon
{
	final Player owner; int deaths; long next; Player asPlayer() { return owner; } Servitor(Player p) { owner = p; run = 150; }
	void step()
	{
		if (dead) return;
		hp = Math.min(max, hp + 0.25);
		if (ai.intention == Intention.ATTACK)
		{
			final Creature m = ai.attack;
			if ((m == null) || m.dead) { ai.setIntentionActive(); return; }
			if (calculateDistance2D(m) > 60) { walk(m.px, m.py); return; }
			moving = false;
			if (Clock.now >= next) { next = Clock.now + 1500; m.hurt(110, this, "servitor"); }
		}
		else if (calculateDistance2D(owner) > 150) walk(owner.px, owner.py); else moving = false;
	}
}
class Monster extends Creature
{
	final long born = Clock.now; long getSpawnTime() { return born; } boolean undead, spoiled; int fence; Creature victim; long diedAt, slowUntil, holdUntil, next; int spoiler; final Set<Integer> on = new HashSet<>(); final Map<Integer, Long> until = new HashMap<>(); int heading = (objectId * 7919) & 0xFFFF, blow = 22; int getHeading() { return heading; }
	Monster() { run = 110; }
	boolean isMonster() { return true; } boolean isUndead() { return undead; } boolean raid; boolean isRaid() { return raid; } boolean champion; boolean isChampion() { return champion; } boolean isAutoAttackable(Player p) { return true; } boolean isMovementDisabled() { return Clock.now < holdUntil; } double getRunSpeed() { return Clock.now < slowUntil ? pace * 0.8 : pace; } boolean aggressive; int clan; double pace = 110; Body getTemplate() { return new Body(10, clan == 0 ? Set.of() : Set.of(clan), clan == 0 ? 0 : 300); } boolean isAggressive() { return aggressive; } int getAggroRange() { return aggressive ? 450 : 0; } boolean isFakePlayer() { return false; }
	boolean isAffectedBySkill(int id) { return until.containsKey(id) ? Clock.now < until.get(id) : id == 1184 || id == 1160 ? Clock.now < slowUntil : on.contains(id) && (Clock.now < holdUntil); } boolean isSpoiled() { return spoiled; } int getSpoilerObjectId() { return spoiler; } boolean isSweepActive() { return spoiled; }
	void turnOn(Creature by) { victim = by; ai.intention = Intention.ATTACK; ai.attack = by; target = by; combatUntil = Clock.now + 15000; }
	void hurt(double by, Creature from, String how)
	{
		final Player owner = from instanceof Servitor s ? s.owner : (Player) from;
		if ((owner.opened.putIfAbsent(objectId, how) == null) && (owner.up.getOrDefault(176, 0L) < Clock.now)) owner.hpAtStart.add((int) (owner.hp * 100 / owner.max));
		if (victim == null) turnOn(from);
		// Зовёт сородичей вокруг себя, а не вокруг себя прежнего, и так на каждый удар (AttackableAI.onActionAttacked).
		if (clan != 0) for (Monster kin : World.mobs) if (!kin.dead && (kin.victim == null) && (kin.clan == clan) && (Clock.now - kin.born > 7000) && (calculateDistance2D(kin) <= 310)) { kin.turnOn(from); owner.called++; }
		super.hurt(by, from, how);
		if (dead && (diedAt == 0)) { diedAt = Clock.now; owner.kills++; owner.exp += 100; Containers.fire(from, this); }
	}
	void step()
	{
		if (!dead && (victim == null) && aggressive && (Check.prey != null) && !Check.prey.dead && (Clock.now % 1000 == 0) && (calculateDistance2D(Check.prey) <= 450)) { turnOn(Check.prey); Check.prey.noticed++; }
		if (dead || (victim == null)) return;
		if (victim.dead) { victim = null; ai.setIntentionActive(); return; }
		if (Clock.now < holdUntil) return;
		heading = (int) (Math.atan2(victim.py - py, victim.px - px) * 65536 / (2 * Math.PI)) & 0xFFFF;
		if (calculateDistance2D(victim) > 60) { run = getRunSpeed(); walk(victim.px, victim.py); return; }
		if (Clock.now >= next) { next = Clock.now + 2000; victim.hurt(victim instanceof Servitor ? 60 : blow, this, "mob"); }
	}
}
class Player extends Playable
{
	Summon pet; boolean formSpot, spare, armed, pair, guest, human; List<Player> group = List.of(this); int form; long granted; final Map<Integer, Skill> extra = new HashMap<>();
	/** Как у Player: стойка (MODE_CHANGE) — не превращение, и номер по getTransformationId у неё 0. Умения формы приходят позже её самой. */
	record Transform(int getId) { boolean isStance() { return true; } }
	Transform getTransformation() { return form == 0 ? null : new Transform(form); } boolean isTransformed() { return (getTransformation() != null) && !getTransformation().isStance(); } boolean isInStance() { return (getTransformation() != null) && getTransformation().isStance(); } int getTransformationId() { return isTransformed() ? form : 0; }
	Skill getTransformSkill(int id) { return (form != 0) && (Clock.now >= granted) ? extra.get(id) : null; } void stopTransformation(boolean effects) { form = 0; }
	int classId; Weapon weapon; boolean mage, auto = true, casting, sitting, hunting = true, pain, party, disputes, duel, bank = true; double mp, maxMp; long exp = 1000; Servitor servitor; final PhantomTemplate template = new PhantomTemplate();
	final Map<Integer, Skill> learned = new LinkedHashMap<>(); final List<Integer> skills = new ArrayList<>(); final Set<Integer> actions = new HashSet<>(); int index; final Map<Integer, Long> ready = new HashMap<>(); long castEnd, deniedAt, stoodAt;
	int charges; final Map<Integer, Integer> bag = new HashMap<>(), stacks = new HashMap<>(); final List<Integer> buffs = new ArrayList<>(); final Set<Integer> glow = new HashSet<>(); final Map<Integer, Long> up = new HashMap<>(); long safeUntil;
	int getMagicalAttackRange(Skill s) { return s.aura || s.self ? -1 : s.castRange + 20; } int facing; int getHeading() { return facing; } boolean isMovementDisabled() { return false; } int getCharges() { return charges; } List<Integer> getAutoBuffs() { return buffs; } Item getPaperdollItem(int slot) { return weapon.type.equals("DAGGER") ? new Item() : null; }
	// Что из этого вышло.
	final List<Event> log = new ArrayList<>(); final Map<Integer, String> opened = new LinkedHashMap<>(); final List<Integer> sits = new ArrayList<>(); int broke, faced, vetoed, taken, woke, fury, crowd, called, noticed, deaths, drunk; double hpUp = 0.35, hpSit = 1.5, mpUp = 0.045, mpSit = 0.2; int sip, sipUsual; long sipAt, sipUntil, diedAt; double sipHp; final List<Integer> hpAtSit = new ArrayList<>(), hpAtStart = new ArrayList<>(), packs = new ArrayList<>(); double low = 1000; int kills, swings, loose, denied, iceStarts, backs, spoiled, split, restless; double chase; long idle, satFor, painSitting;

	/** Как setupCombat: удары в очередь, воину автоатаку, дальше карточка. */
	void build()
	{
		skills.clear(); actions.clear(); index = 0;
		final boolean caster = PhantomHunterOutfit.caster(this);
		if (!caster) actions.add(2);
		skills.addAll(learned.values().stream().filter(s -> (s.power > 0)).sorted(Comparator.comparingInt((Skill s) -> -s.power)).limit(caster ? 3 : 2).map(s -> s.id).toList());
		PhantomClassCards.setup(this, List.copyOf(skills));
	}

	void step()
	{
		if ((sipHp > 0) && (hp * 100 < max * sip) && (Clock.now >= sipAt)) { sipAt = Clock.now + 15000; sipUntil = sipAt; drunk++; }
		mp = Math.min(maxMp, mp + (sitting ? mpSit : mpUp) - (pain ? 0.055 : 0)); hp = Math.min(max, hp + (sitting ? hpSit : hpUp) + (Clock.now < sipUntil ? sipHp : 0));
		for (int id : glow) { hp -= learned.get(id).drain; if (sitting && (learned.get(id).drain > 0)) broke++; } low = Math.min(low, hp);
		if (sitting) { satFor += 50; painSitting += pain ? 50 : 0; return; }
		if (casting) { if (Clock.now >= castEnd) land(); return; }
		if (attacking()) return;
		final double x = px, y = py;
		if (toX != null) { walk(toX, toY); if (!moving) { toX = null; if (ai.intention == Intention.MOVE_TO) ai.intention = Intention.IDLE; } return; }
		if (ai.intention == Intention.CAST)
		{
			if (ai.castAt.dead && (ai.castAt != this) && (ai.skill.id != 42)) { ai.finish(); return; }
			if (calculateDistance2D(ai.castAt) > (ai.skill.castRange + 20)) { if (fenced(ai.castAt)) { moving = false; return; } walk(ai.castAt.px, ai.castAt.py); return; }
			start();
			return;
		}
		if (ai.intention == Intention.ATTACK)
		{
			final Creature m = ai.attack;
			if ((m == null) || m.dead) { ai.setIntentionActive(); return; }
			final boolean bow = weapon.type.equals("BOW");
			if (calculateDistance2D(m) > (bow ? 520 : 60)) { if (fenced(m)) { moving = false; return; } walk(m.px, m.py); if (mage && (((Monster) m).victim != this)) chase += Math.hypot(px - x, py - y); return; }
			moving = false;
			if (mp < weapon.mp) { if (Clock.now >= deniedAt) { denied++; deniedAt = Clock.now + 1000; } return; }
			if (Clock.now < safeUntil) { broke++; safeUntil = 0; }
			mp -= weapon.mp; swings++; attackUntil = Clock.now + (bow ? 2500 : 1300);
			if (mage && World.mobs.stream().noneMatch(o -> !o.dead && (o.victim == this) && (calculateDistance2D(o) < 160))) loose++;
			if ((target instanceof Monster t) && (t != m) && !t.dead && !mage) split++;
			m.hurt(mage ? 60 : bow ? 150 : 110, this, bow ? "bow" : mage ? "staff" : "sword");
			return;
		}
		moving = false;
		if ((target instanceof Monster t) && !t.dead) idle += 50;
	}

	private void start()
	{
		moving = false;
		if (Containers.stops(this, ai.skill, ai.castAt)) { vetoed++; ai.setIntentionActive(); return; }
		casting = true; castEnd = Clock.now + ai.skill.hit; mp -= ai.skill.mp; charges -= ai.skill.charges; if (ai.skill.items > 0) bag.merge(ai.skill.item, -ai.skill.items, Integer::sum); ready.put(ai.skill.id, Clock.now + ai.skill.reuse);
		// Замедлить уже напавшего моба вправе тактика отхода, даже если Ice Bolt не открывает бой.
		if ((ai.skill.id == 1184) && (ai.castAt instanceof Monster mob) && (mob.victim == null)) iceStarts++;
		log.add(new Event(Clock.now, "cast", ai.skill.id, ai.castAt.objectId, mp));
	}

	int rankOfCharge() { return learned.values().stream().filter(k -> k.self && (k.gain > 0)).mapToInt(k -> k.rank).max().orElse(0); }
	private void mark(Skill s, Monster m) { if (s.type == AbnormalType.STUN) m.holdUntil = Clock.now + s.time; if (s.type != null) { m.on.add(s.id); m.until.put(s.id, Clock.now + s.time); } }

	private void land()
	{
		casting = false; final Skill s = ai.skill; final Creature at = ai.castAt; hp -= s.hpCost; mp = Math.min(maxMp, mp + s.mana); charges = Math.min(rankOfCharge(), charges + s.gain);
		if (s.self || ((at == this) && ((s.id == 1487) || (s.id == 1488) || (s.id == 262))))
		{
			if ((s.id >= 810) && (s.id <= 813)) { form = 312 + s.id - 810; granted = Clock.now + 300; }
			if ((s.id >= 1520) && (s.id <= 1522)) { form = 316 + s.id - 1520; granted = Clock.now + 300; }
			if (s.id == 838) form = 0;
			up.put(s.id, Clock.now + s.time); hp = Math.min(max, hp + (max * s.heal / 100)); if (s.type == AbnormalType.INVINCIBILITY) safeUntil = Clock.now + s.time;
			ai.finish();
			return;
		}
		if ((Clock.now < safeUntil) && (s.power > 0)) { broke++; safeUntil = 0; }
		if (s.area > 0)
		{
			final Creature centre = s.aura ? this : at; int hit = 0;
			for (Monster m : List.copyOf(World.mobs)) { if (!m.dead && (m.calculateDistance2D(centre) <= s.area)) { if (m.victim == null) woke++; mark(s, m); if (s.power > 0) m.hurt(s.power, this, "cast " + s.id); hit++; } }
			packs.add(hit);
			ai.finish();
			return;
		}
		if (s.id == 1127) servitor.hp = Math.min(servitor.max, servitor.hp + 250);
		else if (s.id == 42) { ((Monster) at).spoiled = false; }
		else if (at instanceof Player rival) { if (s.flank && PhantomFlank.front(this, rival)) faced++; else rival.hurt(s.power, this, "cast " + s.id); }
		else if (at instanceof Monster m && !m.dead)
		{
			if (s.id == 254) { m.spoiled = true; m.spoiler = objectId; spoiled++; }
			mark(s, m);
			if (s.getAbnormalType() == AbnormalType.SPEED_DOWN) m.slowUntil = Clock.now + 30000;
			if ((s.id == 1201) || (s.id == 100)) { m.holdUntil = Clock.now + (s.id == 100 ? 4000 : 15000); m.on.add(s.id); }
			if (s.flank && PhantomFlank.front(this, m)) { faced++; ai.finish(); return; }
			m.hurt(s.magic ? s.power * (1 - PhantomClassCardModel.failure(s.level, m.level) / 100.0) : s.power, this, "cast " + s.id);
		}
		ai.finish();
	}

	boolean useMagic(Skill s)
	{
		if (sitting || casting || (mp < s.mp) || isSkillDisabled(s)) return false;
		if ((form != 0) && ((Clock.now < granted) || !extra.containsKey(s.id))) { vetoed++; return false; }
		if (s.toggle) { if (s.id == 1262) pain = !pain; else if (!glow.remove(s.id)) glow.add(s.id); return true; }
		ai.cast(s, s.id == 1127 ? servitor : s.self || s.aura ? this : (Creature) target);
		if (!attacking() && (calculateDistance2D(ai.castAt) <= (s.castRange + 20))) start(); // дотянулся — каст идёт с этой же секунды
		return true;
	}

	/** Маг дерётся как маг: открывает тем, чем велено, с посохом к мобу не бегает и не стоит. */
	void caster(int... openers)
	{
		final long right = opened.values().stream().filter(how -> Arrays.stream(openers).anyMatch(id -> how.equals("cast " + id))).count();
		Check.check(right >= opened.size() * 0.8, "открывал бой не тем: " + opened.values());
		Check.check(chase < 60, "с посохом пробежал к мобам " + (int) chase);
		Check.check(loose == 0, "махал посохом, когда его не били: " + loose);
		Check.check(idle < 12000, "простоял " + idle + " мс из минуты");
	}

	int casts(int id) { return (int) log.stream().filter(e -> e.kind.equals("cast") && (e.id == id)).count(); }
	Map<Integer, Integer> names() { final Map<Integer, Integer> all = new TreeMap<>(); log.forEach(e -> all.merge(e.id, 1, Integer::sum)); return all; }
	int openedBy(String how) { return (int) opened.values().stream().filter(how::equals).count(); }
	int sitting(int seconds) { return (int) (satFor / (seconds * 10)); }

	record Id(int getId) {} Id getPlayerClass() { return new Id(classId); } boolean isMageClass() { return mage; } Player asPlayer() { return this; } Weapon getActiveWeaponItem() { return weapon; } long getExp() { return exp; } boolean isOnline() { return true; } boolean isTeleporting() { return false; }
	boolean isCastingNow() { return casting; } void abortCast() { if (casting) { casting = false; ai.finish(); } } void abortAttack() {} boolean isSitting() { return sitting; } boolean isCursedWeaponEquipped() { return false; } boolean isInDuel() { return duel; } boolean isInOlympiadMode() { return false; } boolean isInParty() { return party; } Party getParty() { return party ? new Party(group) : null; }
	void sitDown() { if (sitting) return; sitting = true; sits.add((int) mp); hpAtSit.add((int) (hp * 100 / max)); if ((up.getOrDefault(176, 0L) > Clock.now) && (hp >= max * 0.3)) fury++; if ((Clock.now - stoodAt < 5000) && log.stream().noneMatch(e -> e.at >= stoodAt)) restless++; ai.setIntentionIdle(); } void standUp() { if (!sitting) return; sitting = false; stoodAt = Clock.now; }
	Skill getKnownSkill(int id) { return learned.get(id); } Collection<Skill> getAllSkills() { return learned.values(); } boolean isSkillDisabled(Skill s) { return ready.getOrDefault(s.id, 0L) > Clock.now; } boolean hasSkillReuse(int id) { return ready.getOrDefault(id, 0L) > Clock.now; } boolean isAffectedBySkill(int id) { return id == 1262 ? pain : glow.contains(id) || (up.getOrDefault(id, 0L) > Clock.now); } void stopSkillEffects(SkillFinishType t, int id) { if (id == 1262) pain = false; else glow.remove(id); }
	@Override void hurt(double by, Creature from, String how) { taken++; crowd = Math.max(crowd, (int) World.mobs.stream().filter(o -> !o.dead && (o.victim == this)).count()); super.hurt(Clock.now < safeUntil ? 0 : by, from, how); }
	double getCurrentMp() { return mp; } double getMaxMp() { return maxMp; } Player getStat() { return this; } int getMpConsume(Skill s) { return s.mp; } int getMpInitialConsume(Skill s) { return 0; } int getMAtkSpd() { return 333; } double getPAtkSpd() { return 333; } int getPvpFlag() { return 0; }
	Player getAutoUseSettings() { return this; } Player getAutoPlaySettings() { return this; } List<Integer> getAutoSkills() { return skills; } Set<Integer> getAutoActions() { return actions; } void resetSkillOrder() { index = 0; } boolean isAutoPlaying() { return auto; } int getAutoPotionPercent() { return sip; } void setAutoPotionPercent(int p) { sip = p; }
	Player getInventory() { return this; } long getInventoryItemCount(int id, int e) { return bag.getOrDefault(id, 0); }
}
record Party(List<Player> getMembers) {}
// В этом стенде бои идут на поверхности. Запрет спойла вне своего зала проверяет test_class_cards.
class PhantomCatacombHunt { static boolean sweepable(Player p, Monster m) { return true; } }
class PhantomHunterLoot { static boolean hasHumanParty(Player p) { return p.human; } }
/** Как на сервере: смена оружия пересобирает автобой (changed → syncShots → setupCombat), у героя хозяина оружие не трогают. */
class PhantomCardGear
{
	static void restore(Player p) { if (p.pair && !p.guest) { p.pair = p.armed = false; p.build(); } }
	static void unstick(Player p) {}
	static boolean spare(Player p) { return p.pair; }
	static boolean armed(Player p, PhantomClassCardModel.Card c) { return c.list("second").isEmpty() || p.armed; }
	static boolean prepare(Player p, PhantomClassCardModel.Card c) { if (c.list("second").isEmpty()) return true; if (!p.spare || p.pair || p.guest) return false; p.pair = p.armed = true; p.build(); return true; }
}
class PhantomGuests { static boolean is(Player p) { return p.guest; } }
class PhantomPartyMind { static final int HEALER_EMPTY = 25; }
class PhantomTemplate { enum Role { TANK, HEALER, DAMAGE } Role getRole() { return Role.DAMAGE; } boolean cautious, reckless; boolean isCautious() { return cautious; } boolean isReckless() { return reckless; } boolean plays(int id) { return false; } Object getProfession() { return null; } }
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String n) { return new PhantomTemplate(); } }
class World
{
	static final List<Monster> mobs = new ArrayList<>();
	static WorldObject findObject(int id) { return mobs.stream().filter(m -> m.objectId == id).findFirst().orElse(null); }
	@SuppressWarnings("unchecked") static <T extends WorldObject> List<T> getVisibleObjectsInRange(WorldObject from, Class<T> type, int range) { return type == Monster.class ? (List<T>) (List<?>) mobs.stream().filter(m -> m.calculateDistance2D(from) <= range).toList() : List.of(); }
}
class ServerConfig { static final File DATAPACK_ROOT = new File("/*DATA*/"); }
class PlayerConfig { static final boolean CALCULATE_MAGIC_SUCCESS_BY_SKILL_MAGIC_LEVEL = true; }
class PhantomPets { static boolean prefersBird(Player p, int id) { return false; } static void beforeServitor(Player p) {} }
class PhantomHuntersConfig { static boolean HUNTER_CLASS_CARDS = true, HUNTER_MAGE_RETREAT, HUNTER_AREA_SKILLS, HUNTER_SPOIL, HUNTER_COMBAT_FIXES; }
class ThreadPool { static final List<Runnable> soon = new ArrayList<>(); static void scheduleAtFixedRate(Runnable r, long a, long b) {} static void execute(Runnable r) { soon.add(r); } }
enum EventType { ON_CREATURE_DEATH, ON_CREATURE_SKILL_USE }
record TerminateReturn(boolean terminate, boolean over, boolean abort) {}
record OnCreatureSkillUse(Creature getCaster, Skill getSkill, Creature getTarget) {}
class FunctionEventListener { final Function<OnCreatureSkillUse, TerminateReturn> function; FunctionEventListener(Object o, EventType t, Function<OnCreatureSkillUse, TerminateReturn> f, Object owner) { function = f; } }
record OnCreatureDeath(Creature getAttacker, Creature getTarget) {}
class ConsumerEventListener { final Consumer<OnCreatureDeath> consumer; ConsumerEventListener(Object o, EventType t, Consumer<OnCreatureDeath> c, Object owner) { consumer = c; } }
class Containers { static final List<ConsumerEventListener> all = new ArrayList<>(); static Containers Global() { return new Containers(); } void addListener(ConsumerEventListener l) { all.add(l); } static final List<FunctionEventListener> casts = new ArrayList<>(); void addListener(FunctionEventListener l) { casts.add(l); } static boolean stops(Player by, Skill s, Creature at) { return casts.stream().map(l -> l.function.apply(new OnCreatureSkillUse(by, s, at))).anyMatch(r -> (r != null) && r.terminate()); } static void fire(Creature by, Creature dead) { all.forEach(l -> l.consumer.accept(new OnCreatureDeath(by, dead))); } }
class ExperienceData { static ExperienceData getInstance() { return new ExperienceData(); } long getExpForLevel(int level) { return 1_000_000_000L; } }
class GeoEngine { boolean canSeeTarget(Creature a, Creature b) { return true; } static GeoEngine getInstance() { return new GeoEngine(); } int getHeight(int x, int y, int z) { return 0; } }
class ZoneManager { static ZoneManager getInstance() { return new ZoneManager(); } Object getZone(int x, int y, int z, Class<?> c) { return null; } }
class WaterZone {}
class AutoPlayTaskManager
{
	static AutoPlayTaskManager getInstance() { return new AutoPlayTaskManager(); }
	void stopAutoPlay(Player p)
	{
		if (!p.auto) return;
		p.auto = false;
		// На открытом месте followOwner меняет у слуги ATTACK на FOLLOW. Выделенная цель может остаться.
		if ((p.servitor != null) && !p.servitor.dead && !p.servitor.stunned) p.servitor.ai.intention = Intention.FOLLOW;
	}
}
class CharSummonTable { static CharSummonTable getInstance() { return new CharSummonTable(); } Map<Integer, Integer> getServitors() { return Map.of(); } void restoreServitor(Player p) {} }
class HuntSpot {}
class PhantomSpotWeights { record Weight(double total, double undead) {} static Weight of(HuntSpot s) { return new Weight(1, 0); } static double health(Monster m) { return m.max / 1000; } }
class PhantomAreaSkills { static void tick(Player p) {} static Integer queued(Player p) { return null; } static int pack(Player p, Monster t, Skill s) { return pack(p, t, s, 0); }
	static int pack(Player p, Monster t, Skill s, int spare)
	{
		if ((s.area == 0) || (s.aura && (p.calculateDistance2D(t) > s.area))) return 0;
		final Creature centre = s.aura ? p : t; int ours = 0;
		for (Monster m : World.mobs) { if (!m.dead && (m.calculateDistance2D(centre) <= s.area)) { if ((m.victim != p) && ((m.victim != null) || (spare-- <= 0))) return 0; ours++; } }
		return ours;
	}
	static boolean clean(Player p, Monster t, Skill s) { return World.mobs.stream().allMatch(m -> (m == t) || m.dead || (m.victim == p) || (m.calculateDistance2D(t) > s.area)); }
	static boolean ours(Player p, Monster m) { return m.victim == p; }
}
class PhantomStyle { static boolean retreats(Player p, boolean ranged) { return ranged; } static List<Integer> attacks(Player p, List<Integer> own) { return List.copyOf(own); } }
class PhantomBufferSets { static String classRole(Player p) { return p.mage ? "MAGE" : "FIGHTER"; } }
class PersonalRoles { static boolean savesMana(Player p) { return false; } }
class ProfessionDebuffs { static void started(Player p, Skill s, Creature t, long now) {} }
class PhantomConstaModel { enum Role { TANK, DAMAGE } }
class PhantomConsta { static final Set<String> team = new HashSet<>(); static boolean enabled() { return !team.isEmpty(); } static PhantomConsta getInstance() { return new PhantomConsta(); } Object of(String name) { return team.contains(name) ? team : null; } static PhantomConstaModel.Role role(Player p) { return PhantomConstaModel.Role.DAMAGE; } }
class PhantomSupport { static boolean covered(Player p, Skill s) { return !s.self || (p.up.getOrDefault(s.id, 0L) > Clock.now); } static boolean mayBuff(Player p, long now) { return false; } static boolean buffSelf(Player p, List<Integer> ids, long now) { return !p.moving && p.useMagic(p.getKnownSkill(ids.get(0))); } static boolean healSelf(Player p, List<Integer> ids, long now) { WorldObject previous = p.target; p.target = p; try { return ids.stream().map(p::getKnownSkill).anyMatch(s -> (s != null) && p.useMagic(s)); } finally { p.target = previous; } } }
class PhantomFarLife { static boolean alone, ready = true; static PhantomFarLife getInstance() { return new PhantomFarLife(); } boolean alone(Player p) { return alone; } boolean awaits(Player p, boolean caster, long now) { return alone && (!caster || ready); } }
class PhantomCompat
{
	static Summon pet(Player p) { return p.pet; }
/*FORM*/
	static int professionSkillId(Player p, int id) { return id; } static boolean professionAttackReady(Player p, Skill s, Creature t) { return true; } static int souls(Player p) { return 10; } static int autoManaItem(Player p) { return p.bank ? 726 : 0; } static double shotMana(Player p, double cost) { return cost; } static List<WorldObject> skillTargets(OnCreatureSkillUse e) { return List.of(e.getTarget()); } static boolean weaponFits(Player p, Skill s) { return true; } static Summon servitor(Player p) { return p.servitor; } static Creature attackTarget(Creature m) { return m.ai.attack; } static int castingSkillId(Player p) { return p.casting ? p.ai.skill.id : -1; }
	static Object buffByAbnormal(Player p, AbnormalType t) { return p.learned.values().stream().anyMatch(s -> (s.type == t) && p.isAffectedBySkill(s.id)) ? p : null; }
	static Object buffByAbnormal(Monster m, AbnormalType t) { return (t == AbnormalType.SPEED_DOWN) && (Clock.now < m.slowUntil) || (t == AbnormalType.STUN) && m.isAffectedBySkill(100) || (t == AbnormalType.ROOT_MAGICALLY) && m.isAffectedBySkill(1201) ? m : null; }
	static boolean helpless(Creature m) { return m.stunned; } static boolean asleep(Monster m) { return false; } static boolean isAttackSkillTarget(Skill s) { return true; } static boolean canMoveToTarget(GeoEngine g, int... at) { return true; }
	static boolean useMagic(Player p, Skill s, boolean force, boolean still) { return p.useMagic(s); }
}
"""


@unittest.skipUnless((JAVA / "java.exe").exists() or (JAVA / "java").exists(), "нет JDK")
class ClassMinuteTest(unittest.TestCase):
    def test_minute(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Check.java"
            file.write_text(world(), encoding="utf-8")
            done = subprocess.run([str(JAVA / "java"), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)], capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-6000:])

    @unittest.skipUnless(CLOCK.is_dir(), "нет исходников High Five (servers/ не в git)")
    def test_clocks_match_server(self):
        """Часы Mobius в стенде повторены. Изменились на сервере — поправить и здесь."""
        play, use = ((CLOCK / f"{n}.java").read_text(encoding="utf-8") for n in ("AutoPlayTaskManager", "AutoUseTaskManager"))
        self.assertIn("TASK_DELAY = AutoPlayConfig.AUTO_PLAY_PHANTOM_DELAY;", play)
        self.assertIn("player.getSummon().followOwner();", play[play.index("public void stopAutoPlay("):])
        summon = (CLOCK.parent / "entity/actor/Summon.java").read_text(encoding="utf-8")
        self.assertRegex(summon, r"void followOwner\(\)\s*\{\s*setFollowStatus\(true\);")
        self.assertIn("getAI().setIntentionFollow(_owner);", summon)
        config = next((CLOCK.parent / "config").rglob("AutoPlayConfig.java")).read_text(encoding="utf-8")
        self.assertIn('getInt("AutoPlayPhantomDelay", 700)', config)
        self.assertRegex(use, r"TASK_DELAY = 300\b")
        self.assertIn("return !player.getAutoUseSettings().getAutoActions().contains(AUTO_ATTACK_ACTION);", play)
        self.assertRegex(play, r"if \(isMageCaster\(player\)\)\s*\{[^}]*?if \(\(player\.calculateDistance2D\(creature\) > 900\)")
        self.assertRegex(play, r"player\.setTarget\(creature\);[\s\S]{0,700}?player\.getAI\(\)\.setIntentionAttack\(creature\);")
        self.assertLess(use.index("incrementSkillOrder();"), use.index("if (!canUseMagic(caster, target, skill))"))
        ai = next(CLOCK.parent.glob("ai/PlayerAI.java")).read_text(encoding="utf-8")
        self.assertRegex(ai, r"if \(_intention != Intention\.CAST\)\s*\{\s*saveCurrentIntentionForCast\(\);")
        self.assertRegex(ai, r"notifyActionFinishCasting\(\)[\s\S]{0,300}?replaySavedIntention\(\);")


if __name__ == "__main__":
    unittest.main()
