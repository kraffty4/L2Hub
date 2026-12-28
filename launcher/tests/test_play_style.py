# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Обучение стилю боя (HunterPlayStyle): настоящие PhantomStyle и PhantomStyleModel, отход из PhantomTactics, каст напарника и хил саппорта. Мир, часы и урон подставные.

Главная проверка (split): два напарника одной профессии с разными наставниками в одинаковом бою ведут себя по-разному."""
import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from l2hub import modes

ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "phantoms/core"
JAVA = CORE / "java/org/l2jmobius/gameserver/managers/phantom"
PACKAGE = "org.l2jmobius.gameserver.managers.phantom"
CHRONICLES = ("ct26_highfive", "epilogue", "interlude", "classic_tales", "ess_crow")


def source(name):
    return (JAVA / f"Phantom{name}.java").read_text(encoding="utf8")


def method(name, signature):
    text = source(name)
    start = text.index("\t" + signature)
    return text[start:text.index("\n\t}", start) + 3]


def stand():
    imports, bodies = {"import java.util.*;", "import java.util.function.*;"}, []
    for name in ("Style", "StyleModel"):
        text = source(name)
        imports |= {line for line in re.findall(r"^import .+;$", text, re.M) if "org.l2jmobius" not in line or line.startswith(f"import {PACKAGE}.")}
        bodies.append(text[re.search(r"^final class ", text, re.M).start():])
    style = bodies[0]
    for a, b in (("System.currentTimeMillis()", "Check.now"), ("private PhantomStyle()", "PhantomStyle()")):
        assert a in style, a
        style = style.replace(a, b)
    tactics = "\n".join(method("Tactics", s) for s in ("private static boolean kite(", "static boolean peel(", "private static boolean away(", "static boolean onLeash(", "static void backOff(", "static boolean ranged("))
    support = "\n".join(method("Support", s) for s in ("private static boolean healNormally(", "static void paceHeal(", "private static boolean gaveUp(", "private static boolean cutOff(", "private static boolean reachable(", "private static boolean worse(", "private static void sayRes(", "static boolean singleHeal(", "private static boolean contains(",
                                                       "private static boolean someoneBelow(", "private static double hpPercent("))
    support += method("Support", "private static boolean castingOn(")
    if "boolean healedByOther(" in source("Support"):
        support += method("Support", "private static boolean healedByOther(")
    world = (WORLD.replace("/* отход */", tactics).replace("/* хил */", support.replace("private static boolean healNormally(", "static boolean healNormally("))
             .replace("/* каст */", method("CompanionManager", "private static boolean castSkill(").replace("private static", "static")))
    return f"package {PACKAGE};\n" + "\n".join(sorted(imports)) + world + style + bodies[1]


class PlayStyleTest(unittest.TestCase):
    def test_switch(self):
        with patch.object(modes.catalog, "server_dir", return_value=CORE / "dist"):
            for cid in CHRONICLES:
                profile = {"id": cid, "type": "mobius"}
                row, = [r for r in modes.switches(profile) if r["id"] == "playstyle"]
                self.assertTrue(row["available"])
                self.assertFalse(row["value"])
                self.assertFalse(row["bulk"])
                self.assertEqual((row["file"], row["keys"]), ("PhantomHunters.ini", ["HunterPlayStyle"]))
                self.assertEqual([p["id"] for p in modes.pages(profile) for sub in p["subs"] if "playstyle" in sub.get("ids", [])], ["hunters"])

    def test_target_is_chosen_after_the_owners(self):
        """Выбор цели по выученному — после своего обидчика и цели владельца, но раньше прочих."""
        body = method("CompanionManager", "private static Creature chooseEnemy(")
        places = [body.index(s) for s in ("selfAttacker(phantom)", "return (Monster) target;", "PhantomStyle.pick(", "return (Monster) current;")]
        self.assertEqual(places, sorted(places))
        self.assertIn("attacksUs(monster, companion, phantom, owner)", body[body.index("PhantomStyle.pick("):body.index("return taught;")])

    def test_fights(self):
        roots = list((ROOT / "runtime").glob("jdk-*"))
        if os.environ.get("JAVA_HOME"):
            roots.insert(0, Path(os.environ["JAVA_HOME"]))
        exe = "java.exe" if os.name == "nt" else "java"
        java = next((root / "bin" / exe for root in roots if (root / "bin" / exe).is_file()), None)
        if java is None:
            self.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp).joinpath(*PACKAGE.split("."), "Check.java")
            file.parent.mkdir(parents=True)
            file.write_bytes(stand().encode())
            run = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)], timeout=120, encoding="utf8", errors="replace", capture_output=True)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)


WORLD = r"""
class Check
{
	static long now = 1_800_000_000_000L;
	static final Random RANDOM = new Random(7);
	static int ids = 1000;
	/** Удары одной профессии: 11 — сильный, 12 и 13 подряд бьют вдвое, 14 — слабый. */
	static final int[] ATTACKS = { 11, 12, 13, 14 };

	static Player mage(String name, boolean live)
	{
		final Player player = new Player(name, live);
		player.mage = true;
		for (int id : ATTACKS) player.skills.put(id, new Skill(id, EffectType.MAGICAL_ATTACK));
		player.auto.addAll(List.of(11, 12, 13));
		return player;
	}

	static Player healer(String name, boolean live)
	{
		final Player player = new Player(name, live);
		player.mage = true;
		player.skills.put(1217, new Skill(1217, EffectType.HEAL));
		player.role = PhantomTemplate.Role.HEALER;
		return player;
	}

	static void party(Player... members)
	{
		World.players.clear();
		World.players.addAll(List.of(members));
		World.mobs.clear();
		final Party party = new Party(List.of(members));
		for (Player member : members) { member.party = party; member.hp = member.max; member.mp = member.max; member.combat = false; member.x = 0; member.target = null; }
	}

	static void second() { now += 1000; ThreadPool.tick.run(); }

	static void rest(Player... members)
	{
		for (Player member : members) { member.hp = member.max; member.mp = member.max; member.combat = false; member.x = 0; member.moving = false; member.dead = false; member.target = null; }
		World.mobs.clear();
		for (int i = 0; i < 8; i++) second();
	}

	static void cast(Player caster, int id, Creature target)
	{
		caster.target = target;
		caster.combat = true;
		Containers.Global().fire(EventType.ON_CREATURE_SKILL_USE, new OnCreatureSkillUse(caster, caster.skills.get(id), target));
	}

	static void hit(Creature attacker, Creature target, double damage)
	{
		target.hp -= damage;
		target.combat = true;
		attacker.combat = true;
		Containers.Global().fire(EventType.ON_CREATURE_DAMAGE_DEALT, new OnCreatureDamageDealt(attacker, target, damage));
		target.dead |= target.hp <= 0;
	}

	/** Сколько снимает удар: 12 и 13 друг за другом — вдвое. */
	static double power(int id, int before)
	{
		final double base = id == 11 ? 90 : id == 14 ? 20 : 80;
		final boolean pair = ((id == 12) && (before == 13)) || ((id == 13) && (before == 12));
		return (pair ? 3 * base : base) * (0.95 + (RANDOM.nextDouble() * 0.1));
	}

	/** Живой показывает: бьёт цели одним и тем же порядком. */
	static void show(Player teacher, int... order)
	{
		for (int pull = 0; pull < 10; pull++)
		{
			final Monster mob = new Monster(1000);
			World.mobs.add(mob);
			for (int id : order) { cast(teacher, id, mob); second(); }
			World.mobs.clear();
		}
		rest(teacher);
	}

	/** Одинаковый бой: моб на 1500 HP, пешка сама кастует (каст напарника). @return чем била */
	static List<Integer> fight(Player pawn, Player... others)
	{
		final Monster mob = new Monster(1500);
		World.mobs.add(mob);
		pawn.target = mob;
		// Как setupCombat: автобой берёт три первых удара уже переставленного списка.
		pawn.auto.clear();
		PhantomStyle.learned(pawn, Arrays.stream(ATTACKS).mapToObj(pawn.skills::get).filter(Objects::nonNull).toList()).stream().limit(3).forEach(skill -> pawn.auto.add(skill.id));
		final List<Integer> casts = new ArrayList<>();
		pawn.disabled.clear();
		int before = 0;
		while (!mob.dead)
		{
			assert Companions.castSkill(pawn, mob);
			final int id = PhantomCompat.cast;
			casts.add(id);
			cast(pawn, id, mob);
			hit(pawn, mob, power(id, before));
			before = id;
			// Откат: один и тот же удар дважды подряд не выходит.
			pawn.disabled.clear();
			pawn.disabled.add(id);
			second();
		}
		final List<Player> all = new ArrayList<>(List.of(others));
		all.add(pawn);
		rest(all.toArray(Player[]::new));
		return casts;
	}

	static String saved(Player pawn) { return pawn.vars.getOrDefault(PhantomStyle.VARIABLE, ""); }

	public static void main(String[] args)
	{
		Logger.getLogger("").setLevel(Level.WARNING);
		off();
		PhantomStyle.control();
		split();
		harmful();
		passedOn();
		solo();
		rotation();
		card();
		retreat();
		heal();
		target();
		model();
		selfTestActor();
	}

	/** Актёр самопроверки не открывает урок в группе одних пешек. При подключении игрока передача от товарища работает. */
	static void selfTestActor()
	{
		final Player actor = mage("Actor", false);
		actor.vars.put(PhantomStyle.VARIABLE, "ORDER|12,13,11|1|9|3.2|0.1|9|2.9|0.1");
		final Player novice = mage("New", false);
		PhantomNear.actor = actor;
		party(actor, novice);
		rest(actor, novice);
		assert saved(novice).isEmpty() : saved(novice);
		PhantomNear.actor = null;
		final Player live = mage("Player", true);
		live.hidden = true;
		party(live, actor, novice);
		rest(live, actor, novice);
		assert saved(novice).isEmpty();
		live.hidden = false;
		rest(live, actor, novice);
		assert saved(novice).startsWith("ORDER|12,13,11|0|") : saved(novice);
	}

	static void off()
	{
		PhantomStyle.control();
		assert ThreadPool.tick == null;
		final Player pawn = mage("Off", false);
		assert PhantomStyle.attacks(pawn, pawn.auto) == pawn.auto;
		assert PhantomStyle.healAt(pawn) == 0 && PhantomStyle.retreats(pawn, true) && !PhantomStyle.retreats(pawn, false) && !PhantomStyle.choosesTarget(pawn);
		PhantomHuntersConfig.HUNTER_PLAY_STYLE = true;
	}

	static Player pupil(String name, int... order)
	{
		final Player teacher = mage("Teacher" + name, true);
		final Player pawn = mage(name, false);
		party(teacher, pawn);
		show(teacher, order);
		for (int i = 0; i < 60; i++) fight(pawn, teacher);
		return pawn;
	}

	/** Критерий приёмки. */
	static void split()
	{
		final Player first = pupil("First", 12, 13, 11);
		final Player second = pupil("Second", 13, 12, 14);
		final Player third = pupil("Third");
		assert saved(first).contains("ORDER|12,13,11|1") : saved(first);
		assert saved(second).contains("ORDER|13,12,14|1") : saved(second);
		assert saved(third).isEmpty();
		final Map<Player, List<Integer>> casts = new HashMap<>();
		for (Player pawn : List.of(first, second, third))
		{
			final Player leader = mage("Leader", true);
			party(leader, pawn);
			// Каждый четвёртый бой — контрольный, без приёма: берём обычный.
			for (int i = 0; i < 2; i++) { final List<Integer> one = fight(pawn, leader); if (!casts.containsKey(pawn) || (one.get(0) != 11)) casts.put(pawn, one); }
		}
		assert casts.get(first).subList(0, 2).equals(List.of(12, 13)) : casts.get(first);
		assert casts.get(second).subList(0, 2).equals(List.of(13, 12)) : casts.get(second);
		assert casts.get(third).get(0) == 11 : casts.get(third);
		assert !casts.get(first).equals(casts.get(second));
		// И это не украшение: обученный кончает того же моба быстрее.
		assert casts.get(first).size() < casts.get(third).size();
		assert PhantomCompanionManager.said.size() == 2;
	}

	/** Учитель начинает со слабого удара: пешка попробовала, стало хуже — забыла и второй раз не берёт. */
	static void harmful()
	{
		final Player teacher = mage("Bad", true);
		final Player pawn = mage("Victim", false);
		party(teacher, pawn);
		show(teacher, 14, 11);
		int tried = 0;
		for (int i = 0; i < 40; i++)
		{
			tried += fight(pawn, teacher).get(0) == 14 ? 1 : 0;
			// В автобой проба не попадает.
			assert pawn.auto.equals(List.of(11, 12, 13));
		}
		assert (tried > 0) && (tried <= PhantomStyleModel.MAX_FIGHTS) : tried;
		assert saved(pawn).startsWith("-|ORDER 14,11|") : saved(pawn);
		final int before = tried;
		for (int i = 0; i < 20; i++) tried += fight(pawn, teacher).get(0) == 14 ? 1 : 0;
		assert tried == before;
		// Приём был хорош, а стал вреден (другие мобы): контрольные бои это заметят.
		final var learner = new PhantomStyleModel.Learner();
		learner.offer(PhantomStyleModel.Kind.ORDER, "14", now);
		for (int i = 0; (i < 40) && (learner.learned(PhantomStyleModel.Kind.ORDER) == null); i++) finish(learner, 5, 3);
		assert learner.learned(PhantomStyleModel.Kind.ORDER) != null;
		int more = 0;
		while ((learner.learned(PhantomStyleModel.Kind.ORDER) != null) && (more < 400)) { finish(learner, 2, 3); more++; }
		assert more < 200 : more;
		// Перестал помогать, хоть и не вредит, — тоже забыт.
		final var useless = PhantomStyleModel.Learner.decode("ORDER|14|1|9|3.2|0.1|9|2.9|0.1");
		for (int i = 0; i < 200; i++) finish(useless, 2.9, 3);
		assert useless.learned(PhantomStyleModel.Kind.ORDER) == null;
	}

	static PhantomStyleModel.Result finish(PhantomStyleModel.Learner learner, double with, double without)
	{
		final var fight = new PhantomStyleModel.Fight(now);
		fight.dealt((learner.active(PhantomStyleModel.Kind.ORDER) != null ? with : without) + (RANDOM.nextDouble() * 0.3), true, now + 60000);
		return learner.finish(fight, now);
	}

	/** Пешка, у которой приём прижился, показывает его пешке своей роли. */
	static void passedOn()
	{
		final Player master = pupil("Master", 12, 13, 11);
		final Player novice = mage("Novice", false);
		final Player warrior = new Player("Warrior", false);
		final Player live = new Player("Silent", true);
		party(live, master, novice, warrior);
		for (int i = 0; i < 60; i++) fight(novice, live, master, warrior);
		assert saved(novice).contains("ORDER|12,13,11|1") : saved(novice);
		assert saved(warrior).isEmpty();
	}

	/** На каче без живого — выученный порядок в автобое, а проба туда не попадает. */
	static void solo()
	{
		final Player pawn = pupil("Loner", 13, 12, 11);
		World.players.clear();
		second();
		final List<Skill> attacks = List.of(pawn.skills.get(11), pawn.skills.get(12), pawn.skills.get(13), pawn.skills.get(14));
		assert PhantomStyle.learned(pawn, attacks).stream().map(Skill::getId).toList().equals(List.of(13, 12, 11, 14));
		assert PhantomStyle.attacks(pawn, pawn.auto) == pawn.auto;
		final Player trying = mage("Trying", false);
		trying.vars.put(PhantomStyle.VARIABLE, "ORDER|13,12|0|1|5.0|0.0|0|0.0|0.0");
		assert PhantomStyle.learned(trying, attacks) == attacks;
		trying.vars.put(PhantomStyle.VARIABLE, "ORDER|x|1|1|1|1|1|1|1;HEAL|a;;TARGET|WHO|1|1|1|1|1|1|1");
		assert PhantomStyle.learned(trying, attacks) == attacks;
	}

	static int counted(Player pawn) { final String[] f = saved(pawn).split("\\|"); return Integer.parseInt(f[3]) + Integer.parseInt(f[6]); }

	/** Связка идёт по порядку и на новом мобе начинается сначала; бой — это один бой, рейд не в счёт; выключили — всё как раньше. */
	static void rotation()
	{
		final Player leader = mage("Leader", true), pawn = mage("Turner", false);
		given(pawn, "ORDER|13,12");
		party(leader, pawn);
		second();
		final Monster one = new Monster(1000), two = new Monster(1000);
		pawn.target = one;
		assert PhantomStyle.attacks(pawn, pawn.auto).equals(List.of(13, 12, 11));
		cast(pawn, 13, one);
		assert PhantomStyle.attacks(pawn, pawn.auto).equals(List.of(12, 13, 11));
		pawn.target = two;
		assert PhantomStyle.attacks(pawn, pawn.auto).get(0) == 13;
		cast(pawn, 13, two);
		cast(pawn, 12, two);
		assert PhantomStyle.attacks(pawn, pawn.auto).get(0) == 13;
		PhantomHuntersConfig.HUNTER_PLAY_STYLE = false;
		assert PhantomStyle.attacks(pawn, pawn.auto) == pawn.auto;
		PhantomHuntersConfig.HUNTER_PLAY_STYLE = true;
		rest(leader, pawn);
		final int before = counted(pawn);
		fight(pawn, leader);
		assert counted(pawn) == (before + 1) : saved(pawn);
		final Monster raid = new Monster(100000);
		raid.raid = true;
		for (int i = 0; i < 10; i++) { hit(pawn, raid, 500); second(); }
		rest(leader, pawn);
		assert counted(pawn) == (before + 1) : saved(pawn);
	}

	/** Чем можно бить, решает карточка класса; приём — только в каком порядке. */
	static void card()
	{
		final Player leader = mage("Leader", true), pawn = mage("Carded", false);
		given(pawn, "ORDER|13,12"); party(leader, pawn); second(); pawn.target = new Monster(1000); PhantomClassCards.all = List.of(11, 12, 13);
		assert PhantomStyle.attacks(pawn, List.of()).isEmpty() : "бережёт ману или ждёт, а жмёт выученное";
		assert PhantomStyle.attacks(pawn, List.of(11)).equals(List.of(11)) : PhantomStyle.attacks(pawn, List.of(11)); assert PhantomStyle.attacks(pawn, List.of(11, 12)).equals(List.of(12, 11));
		assert PhantomStyle.attacks(pawn, List.of(11, 12, 13)).equals(List.of(13, 12, 11)) : "ничего не придержала — порядок выученный";
		// Удар, которого в автобое не было вовсе, ему по-прежнему можно.
		PhantomClassCards.all = List.of(11, 12); assert PhantomStyle.attacks(pawn, List.of(11)).equals(List.of(13, 11)); assert PhantomStyle.attacks(pawn, List.of()).isEmpty() : "но не когда карточка велит ждать"; PhantomClassCards.all = null;
		// Контрольный бой, без приёма: прежний порядок, но из того же, что оставила карточка, а не «первый по силе».
		PhantomStyle.learned(pawn, List.of(pawn.getKnownSkill(11), pawn.getKnownSkill(12), pawn.getKnownSkill(13)));
		boolean control = false;
		for (int i = 0; (i < 12) && !control; i++)
		{
			fight(pawn, leader); pawn.target = new Monster(1000);
			if (PhantomStyle.attacks(pawn, pawn.auto).get(0) != 11) continue;
			control = true; PhantomClassCards.all = List.of(11, 12, 13);
			assert PhantomStyle.attacks(pawn, List.of(13)).equals(List.of(13)) : PhantomStyle.attacks(pawn, List.of(13)); assert PhantomStyle.attacks(pawn, List.of(13, 12)).equals(List.of(12, 13)); PhantomClassCards.all = null;
		}
		assert control;
	}

	static void given(Player pawn, String trick) { pawn.vars.put(PhantomStyle.VARIABLE, trick + "|1|9|5|0|9|1|0"); }

	/** Маг с двумя учителями: один отбегает при 40 %, другой не отбегает вовсе. Тот же моб, те же раны. */
	static void retreat()
	{
		final Player careful = mage("Careful", true);
		final Player brave = mage("Brave", true);
		party(careful, brave, mage("Watcher", false));
		for (Player teacher : List.of(careful, brave))
		{
			for (int i = 0; i < 18; i++)
			{
				final Monster mob = new Monster(1000);
				mob.victim = teacher; mob.combat = true; mob.x = 50;
				World.mobs.add(mob);
				teacher.x = 0; teacher.combat = true;
				for (int hp : new int[] { 80, 60, 40 }) { teacher.hp = hp * 10; second(); }
				if (teacher == careful) { teacher.x = -300; second(); }
				mob.dead = true;
				second();
				World.mobs.clear();
			}
		}
		final var habits = PhantomStyleProbe.habits(careful, brave);
		assert "40".equals(habits.get(0)) && "0".equals(habits.get(1)) : habits;

		final Player runs = mage("Runs", false), stands = mage("Stands", false), usual = mage("Usual", false);
		given(runs, "RETREAT|40");
		given(stands, "RETREAT|0");
		final List<String> steps = new ArrayList<>();
		for (Player pawn : List.of(runs, stands, usual))
		{
			party(mage("Leader", true), pawn);
			second();
			final Monster mob = new Monster(1000);
			mob.victim = pawn; mob.combat = true; mob.x = 50;
			World.mobs.add(mob);
			String step = "";
			for (int hp : new int[] { 90, 60, 35 }) { pawn.hp = hp * 10; now += 5000; step += PhantomTactics.peel(pawn, now) ? "x" : "."; }
			steps.add(step);
		}
		assert steps.equals(List.of("..x", "...", "xxx")) : steps;
	}

	/** Хилер: порог сильного хила от учителя; срочный хил ниже 50 % остаётся при любом. */
	static void heal()
	{
		final Player teacher = healer("Doctor", true), pawn = healer("Nurse", false), tank = new Player("Tank", false);
		party(teacher, pawn, tank);
		for (int i = 0; i < 12; i++) { tank.hp = 500 + (10 * (i % 3)); tank.combat = true; cast(teacher, 1217, tank); second(); }
		assert "50".equals(PhantomStyleProbe.habit(teacher, PhantomStyleModel.Kind.HEAL));
		rest(teacher, pawn, tank);
		final Player late = healer("Late", false), early = healer("Early", false), usual = healer("Plain", false);
		given(late, "HEAL|50");
		given(early, "HEAL|90");
		final List<String> heals = new ArrayList<>();
		for (Player one : List.of(late, early, usual))
		{
			party(healer("Boss", true), one, tank);
			second();
			String line = "";
			for (int hp : new int[] { 85, 70, 45, 30 }) { tank.hp = hp * 10; PhantomSupport.healed = null; PhantomSupport.paceHeal(one, now); line += PhantomSupport.healed == null ? "." : "+"; }
			heals.add(line);
			// И на тике то же: врезка в самом хиле, а не только между тиками.
			line = "";
			for (int hp : new int[] { 85, 70, 45, 30 }) { tank.hp = hp * 10; PhantomSupport.healed = null; PhantomSupport.healNormally(new PhantomSupport.State(), one, one.party.members, now); line += PhantomSupport.healed == null ? "." : "+"; }
			// Видно, но не подойти (Эпилог): сдался — лечит остальных, подошёл сам — снова его.
			final PhantomSupport.State cliff = new PhantomSupport.State(); cliff.corners.put(-tank.getObjectId(), new long[] { 11000, now, now }); tank.hp = 300;
			PhantomSupport.healed = null; PhantomSupport.healNormally(cliff, one, one.party.members, now); assert PhantomSupport.healed != tank : "недоступный не держит хилера";
			PhantomCompanionManager.near = true; PhantomSupport.healed = null; PhantomSupport.healNormally(cliff, one, one.party.members, now); assert PhantomSupport.healed == tank : "подошёл сам"; PhantomCompanionManager.near = false;
			assert line.equals(heals.get(heals.size() - 1)) : line;
		}
		assert heals.equals(List.of("..++", "++++", ".+++")) : heals;
		final Player other = new Player("Other", false);
		party(teacher, usual, tank, other);
		teacher.target = tank; teacher.casting = 1217; other.hp = 770;
		for (int hp : List.of(600, 590, 640))
		{
			tank.hp = hp;
			if (hp == 640) teacher.casting = 1085; // На танке баф, лечение свободно.
			PhantomSupport.healed = null;
			PhantomSupport.healNormally(new PhantomSupport.State(), usual, usual.party.members, now);
			assert PhantomSupport.healed == (hp == 600 ? other : tank) : "перекрыли лечение или оставили раненого на " + hp;
			PhantomRaid.priority = List.of(tank);
			PhantomSupport.healed = null;
			PhantomSupport.healNormally(new PhantomSupport.State(), usual, usual.party.members, now);
			assert PhantomSupport.healed == (hp == 600 ? other : tank) : "хил танка рейда на " + hp;
			PhantomRaid.priority = List.of();
		}
	}

	static void target()
	{
		final Player guard = new Player("Guard", false), finisher = new Player("Finisher", false);
		given(guard, "TARGET|GUARD");
		given(finisher, "TARGET|WEAK");
		final Player mate = new Player("Mate", true);
		party(mate, guard, finisher);
		second();
		final Monster onMate = new Monster(1000), wounded = new Monster(1000), near = new Monster(1000);
		onMate.victim = mate; onMate.x = 500;
		for (Player pawn : List.of(guard, finisher))
		{
			wounded.victim = near.victim = pawn;
			wounded.hp = 200; wounded.x = 400; near.x = 60;
			assert PhantomStyle.pick(pawn, List.of(near, wounded, onMate)) == (pawn == guard ? onMate : wounded);
		}
		assert PhantomStyle.pick(guard, List.of()) == null;
		wounded.victim = near.victim = guard;
		assert PhantomStyle.pick(guard, List.of(near, wounded)) == null;
		// Свою цель из-за пары процентов не бросает.
		near.hp = 250;
		finisher.target = near;
		assert PhantomStyle.pick(finisher, List.of(near, wounded)) == near;
		near.hp = 900;
		assert PhantomStyle.pick(finisher, List.of(near, wounded)) == wounded;
		// Живой раз за разом берёт того, кто бьёт товарища, хотя рядом свой.
		for (int i = 0; i < 8; i++)
		{
			final Monster his = new Monster(1000), other = new Monster(1000);
			his.victim = mate; his.x = 60; other.victim = guard; other.x = 500;
			his.combat = other.combat = mate.combat = true;
			World.mobs.addAll(List.of(his, other));
			mate.target = other;
			second();
			World.mobs.clear();
		}
		assert "GUARD".equals(PhantomStyleProbe.habit(mate, PhantomStyleModel.Kind.TARGET));
	}

	static void model()
	{
		// Нет пользы — не принят, сколько ни пробуй; шум за пользу не выдаётся.
		int accepted = 0;
		for (int run = 0; run < 200; run++)
		{
			final var learner = new PhantomStyleModel.Learner();
			learner.offer(PhantomStyleModel.Kind.ORDER, "1", now);
			for (int i = 0; i < 60; i++)
			{
				final var fight = new PhantomStyleModel.Fight(now);
				fight.dealt(3 + RANDOM.nextGaussian(), true, now + 60000);
				if (learner.finish(fight, now).verdict() == PhantomStyleModel.Verdict.ACCEPTED) { accepted++; break; }
			}
			assert (learner.learned(PhantomStyleModel.Kind.ORDER) != null) || !learner.trying();
		}
		assert accepted < 30 : accepted;
		// Одна проба за раз; отказ помнится две недели.
		final var learner = new PhantomStyleModel.Learner();
		assert learner.offer(PhantomStyleModel.Kind.ORDER, "1", now) && !learner.offer(PhantomStyleModel.Kind.HEAL, "50", now);
		while (learner.trying()) finish(learner, 1, 3);
		assert !learner.offer(PhantomStyleModel.Kind.ORDER, "1", now);
		assert learner.offer(PhantomStyleModel.Kind.ORDER, "1", now + (15 * 86400000L));
		// Начинает то одним, то другим — порядка нет; умерли — хуже.
		final var habits = new PhantomStyleModel.Habits();
		for (int i = 0; i < 30; i++) { habits.hit(i, 1 + (i % 3)); habits.hit(i, 1 + ((i + 1) % 3)); }
		assert habits.value(PhantomStyleModel.Kind.ORDER) == null;
		final var calm = new PhantomStyleModel.Fight(now);
		final var bloody = new PhantomStyleModel.Fight(now);
		for (var fight : List.of(calm, bloody)) { fight.dealt(3, true, now + 60000); fight.second(false, 0, fight == bloody ? 1 : 0); }
		for (var kind : List.of(PhantomStyleModel.Kind.HEAL, PhantomStyleModel.Kind.RETREAT, PhantomStyleModel.Kind.TARGET)) assert calm.score(kind) > bloody.score(kind);
		// Запись: что выучено и что забыто, возвращается как было.
		final String text = "ORDER|3,1|1|9|2.5|0.25|7|1.5|0.5;-|HEAL 50|" + now;
		assert PhantomStyleModel.Learner.decode(text).encode().equals(text) : PhantomStyleModel.Learner.decode(text).encode();
	}
}

class PhantomStyleProbe
{
	static String habit(Player teacher, PhantomStyleModel.Kind kind)
	{
		try
		{
			final var teachers = PhantomStyle.class.getDeclaredField("_teachers");
			teachers.setAccessible(true);
			final Object one = ((Map<?, ?>) teachers.get(PhantomStyle.getInstance())).get(teacher.getObjectId());
			final var habits = one.getClass().getDeclaredField("habits");
			habits.setAccessible(true);
			return ((PhantomStyleModel.Habits) habits.get(one)).value(kind);
		}
		catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
	}
	static List<String> habits(Player... teachers) { return Arrays.stream(teachers).map(one -> String.valueOf(habit(one, PhantomStyleModel.Kind.RETREAT))).toList(); }
}

class PhantomHuntersConfig { static boolean HUNTER_PLAY_STYLE; }
class ThreadPool { static Runnable tick; static void scheduleAtFixedRate(Runnable job, long delay, long period) { assert tick == null; tick = job; } }
enum EffectType { PHYSICAL_ATTACK, MAGICAL_ATTACK, HP_DRAIN, DEATH_LINK, PHYSICAL_ATTACK_HP_LINK, HEAL }
enum EventType { ON_CREATURE_DAMAGE_DEALT, ON_CREATURE_SKILL_USE }
record OnCreatureDamageDealt(Creature getAttacker, Creature getTarget, double getDamage) {}
record OnCreatureSkillUse(Creature getCaster, Skill getSkill, WorldObject getTarget) {}
class ConsumerEventListener
{
	final EventType type; final Consumer<Object> job;
	@SuppressWarnings("unchecked")
	<T> ConsumerEventListener(Containers where, EventType type, Consumer<T> job, Object owner) { this.type = type; this.job = (Consumer<Object>) job; }
}
class Containers
{
	static final Containers ALL = new Containers(); final List<ConsumerEventListener> listeners = new ArrayList<>();
	static Containers Global() { return ALL; }
	void addListener(ConsumerEventListener listener) { listeners.add(listener); }
	void fire(EventType type, Object event) { listeners.stream().filter(one -> one.type == type).forEach(one -> one.job.accept(event)); }
}
class Skill
{
	final int id; final EffectType effect; Skill(int id, EffectType effect) { this.id = id; this.effect = effect; }
	int getId() { return id; } String getName() { return "" + id; } boolean isActive() { return true; } boolean isToggle() { return false; } int getItemConsumeCount() { return 0; }
	int getMpInitialConsume() { return 1; } int getMpConsume() { return 4; } int getCastRange() { return 40; } boolean hasEffectType(EffectType... types) { return List.of(types).contains(effect); }
	boolean checkCondition(Creature caster, Creature target, boolean item) { return true; }
}
class WorldObject { final int oid = Check.ids++; int getObjectId() { return oid; } }
class Creature extends WorldObject
{
	double hp = 1000, max = 1000, mp = 1000; int x; boolean combat, dead, moving; WorldObject target; boolean isPlayable() { return this instanceof Player; }
	int getX() { return x; } int getY() { return 0; } int getZ() { return 0; } int getInstanceId() { return 0; } int getMaxHp() { return (int) max; } int getMaxMp() { return 1000; }
	double getCurrentHp() { return hp; } double getCurrentMp() { return mp; } boolean isDead() { return dead; } boolean isAlikeDead() { return dead; } boolean isInCombat() { return combat; } boolean isMoving() { return moving; }
	double getRunSpeed() { return 100; } String getName() { return "Mob"; } WorldObject getTarget() { return target; } void setTarget(WorldObject target) { this.target = target; } Player asPlayer() { return null; }
	double calculateDistance2D(Creature other) { return Math.abs(x - other.x); }
}
class Monster extends Creature
{
	Player victim; Monster(int hp) { this.hp = max = hp; } int getLevel() { return 40; } boolean raid; boolean isRaid() { return raid; }
}
class Player extends Creature
{
	final String name; final boolean live; boolean mage, hidden; Party party; PhantomTemplate.Role role = PhantomTemplate.Role.DD;
	final Map<Integer, Skill> skills = new TreeMap<>(); final List<Integer> auto = new ArrayList<>(), disabled = new ArrayList<>(); final Map<String, String> vars = new HashMap<>();
	Player(String name, boolean live) { this.name = name; this.live = live; }
	String getName() { return name; } Player asPlayer() { return this; } boolean isInParty() { return party != null; } Party getParty() { return party; } boolean isInOlympiadMode() { return false; } boolean isMageClass() { return mage; } boolean isFakePlayer() { return !live; }
	double getRunSpeed() { return 150; } Skill getKnownSkill(int id) { return skills.get(id); } boolean isSkillDisabled(Skill skill) { return disabled.contains(skill.id); } Player getAutoUseSettings() { return this; } List<Integer> getAutoSkills() { return auto; }
	int casting; boolean isCastingNow() { return casting != 0; } Intention getIntention() { return isCastingNow() ? Intention.CAST : Intention.IDLE; }
	boolean isSitting() { return false; } void setRunning() {} void abortAttack() {} Player getAI() { return this; } void setIntentionMoveTo(Location at) {} Player getPlayerClass() { return this; } int getId() { return mage ? 1 : 2; } String name() { return "CLASS"; }
	boolean isReviveRequested() { return false; } Player getVariables() { return this; } String getString(String key, String none) { return vars.getOrDefault(key, none); } void set(String key, String value) { vars.put(key, value); }
}
class PhantomClassCards { static boolean may(Player p, Skill s, Creature t) { return true; } static List<Integer> all; static List<Integer> full(Player p) { return all == null ? p.getAutoSkills() : all; } }
class Party { final List<Player> members; Party(List<Player> members) { this.members = members; } List<Player> getMembers() { return members; } Player getLeader() { return members.get(0); } boolean containsPlayer(Player player) { return members.contains(player); } }
record Location(int x, int y, int z) {}
class World
{
	static final List<Player> players = new ArrayList<>(); static final List<Monster> mobs = new ArrayList<>();
	static List<Player> getPlayers() { return players; }
	static List<Monster> getVisibleObjectsInRange(Creature center, Class<Monster> type, int range) { return mobs.stream().filter(mob -> center.calculateDistance2D(mob) <= range).toList(); }
}
class PhantomNear
{
	static Player actor;
	static PhantomNear getInstance() { return new PhantomNear(); }
	boolean isLive(Player player) { return (player == actor) || isVisibleHuman(player); }
	static boolean isVisibleHuman(Player player) { return player.live && !player.hidden; }
}
class PhantomManager { static PhantomManager getInstance() { return new PhantomManager(); } boolean isPhantom(Player player) { return !player.live; } }
class PhantomTemplate { enum Role { TANK, DD, HEALER, BUFFER } final Role role; PhantomTemplate(Role role) { this.role = role; } Role getRole() { return role; } Object getProfession() { return null; } }
class PhantomData { static PhantomData getInstance() { return new PhantomData(); } PhantomTemplate getTemplate(String name) { return World.players.stream().filter(one -> one.name.equals(name) && !one.live).map(one -> new PhantomTemplate(one.role)).findFirst().orElse(null); } }
class PhantomCompanionManager { static final List<String> said = new ArrayList<>(); static void partySay(Player pawn, String line) { said.add(pawn.name + ": " + line); } static PhantomCompanionManager getInstance() { return new PhantomCompanionManager(); } boolean stays(Player pawn) { return false; } Player professionAnchor(Player pawn) { return null; } static boolean near; static boolean inReach(Player pawn, Creature target, int range) { return near; } }
class PhantomMageRetreat { static boolean applies(Player player) { return false; } static boolean act(Player player, long now) { throw new AssertionError(); } }
class PhantomHunterOutfit
{
	static WorldObject victimOf(Monster monster) { return monster.victim; } static boolean isCaster(Player player) { return player.mage && !player.auto.isEmpty(); } static boolean caster(Player player) { return player.mage; }
	static Monster meleeAttacker(Player player) { return World.mobs.stream().filter(mob -> !mob.dead && (mob.victim == player) && (player.calculateDistance2D(mob) <= 150)).findFirst().orElse(null); }
}
class GeoEngine { boolean canSeeTarget(Creature from, Creature to) { return true; } static GeoEngine getInstance() { return new GeoEngine(); } int getHeight(int x, int y, int z) { return z; } }
enum Intention { IDLE, ACTIVE, CAST }
class PhantomCompat
{
	static int castingSkillId(Player p) { return p.casting; }
	static int cast;
	static boolean useMagic(Player player, Skill skill, boolean force, boolean stay) { cast = skill.id; return true; }
	static boolean canMoveToTarget(GeoEngine geo, int... way) { return true; } static boolean isAttackSkillTarget(Skill skill) { return skill.effect != EffectType.HEAL; }
	static List<WorldObject> skillTargets(OnCreatureSkillUse event) { return List.of(event.getTarget()); } static Object buffByAbnormal(Player player, AbnormalType type) { return null; }
	static PhantomSupport.PendingRecovery professionPendingRecovery(Player player) { return PhantomSupport.PendingRecovery.NONE; }
	static boolean isAccountCompanion(Player player) { return false; } static int professionSkillId(Player player, int id) { return id; } static boolean professionAttackReady(Player player, Skill skill, Creature target) { return true; }
}
class PhantomTactics
{
	static final int KITE_DISTANCE = 400, PARTY_KITE_RANGE = 600, KITE_SPEED_EDGE = 15; static final long KITE_GAP = 4000; static final Map<Integer, Long> LAST_KITE = new HashMap<>();
	static void note(Player player, String what, long now) {} static boolean isBow(Player player) { return false; }
	/* отход */
}
class ProfessionDebuffs { static void started(Player player, Skill skill, Creature target, long now) {} }
class Companions { static boolean inCastRange(Player player, Skill skill, Creature target) { return true; }
	/* каст */
}
enum AbnormalType { LIFE_FORCE_OTHERS }
class PhantomRaid { static List<Player> priority = List.of(); static PhantomRaid getInstance() { return new PhantomRaid(); } List<Player> keepAlive(Player player) { return priority; } }
class PhantomPartyNoblesse { static boolean protectParty(Player player, boolean urgent, long now) { return false; } }
class PersonalMana { static Player target(Player healer, List<Player> members) { return null; } }
class PersonalRoles { static boolean savesMana(Player player) { return false; } }
class X10World { static boolean inPveEvent(Player player) { return false; } }
class PhantomSupport
{
	static final long CAST_WATCHDOG = 10000; static class State { long castSince; final Map<Integer, long[]> corners = new HashMap<>(); } record PendingRecovery(Map<Player, Double> hpPercent, Set<Player> unavailableMp) { static final PendingRecovery NONE = new PendingRecovery(Map.of(), Set.of()); }
	static final int HEAL_REACH = 600, BUFF_REACH = 400, PACE_HEAL_HP = 85, BENEDICTION = 0, EVA_BLESSING = 0, RECHARGE = 0, GREATER_HEAL = 1217, RESTORE_LIFE = 1253; static final int[] PROFESSION_EMERGENCY_GROUP_RECOVERY = {}, PROFESSION_GROUP_RECOVERY = {}; static final int[] STRONG_HEALS = { 1401, 1217, 1011 }, FAST_HEALS = { 1218, 1015, 1011 }, GROUP_HEALS = {};
	static Player healed; static final Map<Integer, State> STATES = new HashMap<>() { public State get(Object id) { return new State(); } };
	static boolean isSupport(PhantomTemplate template) { return template.role == PhantomTemplate.Role.HEALER; } static Object professionTemplate(Player player) { return null; }
	static List<Player> partyNearby(Player player) { return player.party.members; } static List<Player> withoutClaimed(Player player, List<Player> members, long now) { return members; }
	static boolean professionGroupRecovery(State state, Player phantom, Player worst, PendingRecovery pending, int[] ids, int hp, int min, long now) { return false; }
	static Skill usable(Player player, int id) { return null; } static boolean cast(State state, Player player, Skill skill, Creature target, long now) { return false; }
	static boolean castFirst(State state, Player player, int[] ids, Integer skip, Player target, long now) { if (ids.length == 0) return false; healed = target; return true; }
	static boolean cure(State state, Player player, List<Player> members, boolean urgent, long now) { return false; } static Skill resSkill(Player player, Player dead, long now) { return null; } static void partySay(Player player, String line) {}
	static Player drained(State state, Player player, List<Player> members, long now) { return null; } static boolean refillFighterMp(State state, Player player, List<Player> members, Set<Player> none, Skill skill, long now) { return false; }
	/* хил */
}
"""


if __name__ == "__main__":
    unittest.main()
