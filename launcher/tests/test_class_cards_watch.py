# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Самопроверка CLASSCARDS судит пешек, а здесь судят её: шесть опросов подряд — это подряд и об одном, а не шесть за десять минут.

Мир — от test_class_minute, сама PhantomClassCardsTest настоящая, опросы подаются по одному.
"""
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

import test_class_minute as minute


def world():
    watch = re.sub(r"(?<![\w.])(Card|Attack)\b", r"PhantomClassCardModel.\1", minute.whole("PhantomClassCardsTest"))
    watch = re.sub(r"Logger LOGGER = [^;]+;", "Log LOGGER = new Log();", watch)
    java = minute.world()
    for old, new in (
        ("class Log { void info(String s) {}", "class Log { static final List<String> LINES = new ArrayList<>(); void info(String s) { LINES.add(s); } void log(Object level, String s, Exception e) { throw new AssertionError(s, e); }"),
        ("class ThreadPool {", "class Level { static final Object WARNING = null; }\nclass ThreadPool { static Runnable later; static void schedule(Runnable r, long delay) { later = r; }"),
        ("class PhantomFarLife {", "class PhantomFarLife { static boolean far; boolean isFar(Player p) { return far; }"),
        ("record Id(int getId) {}", 'record Id(int getId) { String name() { return "C" + getId; } }'),
        ('String getName() { return "c" + objectId; }', 'String getName() { return this instanceof Monster ? "Orc" : "c" + objectId; }'),
        ("static boolean weaponFits(Player p, Skill s) { return true; }", "static boolean weaponFits(Player p, Skill s) { return !Check.unfit.contains(s.id); }"),
    ):
        assert java.count(old) == 1, old
        java = java.replace(old, new)
    begin = java.index("	public static void main(String[] args)")
    return java[:begin] + CHECK + java[java.index("\n\t}\n", begin) + 3:] + watch


CHECK = r"""
	static final Set<Integer> unfit = new HashSet<>();

	public static void main(String[] args)
	{
		dying(); weapon(); spell(); servitor(); charges(); unseen(); healerRests(); stance(); fights();
		wrong.forEach(System.out::println); if (!wrong.isEmpty()) System.exit(1);
	}

	static void watch(Player p) { Log.LINES.clear(); unfit.clear(); PhantomFarLife.far = false; PhantomClassCardsTest.start(() -> List.of(p)); }
	static void look() { Clock.now += 500; final Runnable next = ThreadPool.later; ThreadPool.later = null; next.run(); }
	static void look(int times) { for (int i = 0; i < times; i++) look(); }
	static long told(String what) { return Log.LINES.stream().filter(line -> line.contains("WRONG") && line.contains(what)).count(); }
	static void told(String what, int times, String when) { check(told(what) == times, when + ": «" + what + "» " + told(what) + " раз вместо " + times); }

	static Player ready(Player p, int... queue) { p.skills.clear(); for (int id : queue) p.skills.add(id); p.auto = true; p.combatUntil = Long.MAX_VALUE; World.mobs.clear(); return p; }
	static Player titan() { return ready(player(46, 45, SWORD, 900, strike(190, 40, 1080, 3000, 60, 260)), 190); }
	static Monster mob(double hp) { final Monster m = new Monster(); m.level = 45; m.px = 50; m.max = 1000; m.hp = hp; World.mobs.add(m); return m; }

	/** Удар по почти мёртвому: между добитым мобом и сверкой очереди один такой взгляд бывает у всех. */
	static void dying()
	{
		final String what = "wastes mana on a dying mob"; now = "почти мёртвый";
		Player p = titan(); watch(p); p.target = mob(100); look(6); told(what, 1, "шесть подряд на одном"); look(20); told(what, 1, "и дальше на нём же");
		p = titan(); watch(p); p.target = mob(100); look(5); told(what, 0, "пять подряд");
		p = titan(); watch(p); for (int i = 0; i < 9; i++) { p.target = mob(100); look(); } told(what, 0, "девять разных мобов подряд");
		p = titan(); watch(p); for (int i = 0; i < 9; i++) { p.target = mob(100); look(); p.target = null; look(8); } told(what, 0, "между мобами цели нет");
		p = titan(); watch(p); Monster m = mob(100); for (int i = 0; i < 9; i++) { p.target = m; look(3); p.target = null; look(); } told(what, 0, "терял цель и брал снова того же");
		p = titan(); watch(p); p.target = mob(100); for (int i = 0; i < 9; i++) { p.auto = true; look(3); p.auto = false; look(); } told(what, 0, "автобой выключался");
		p = titan(); watch(p); p.target = mob(100); for (int i = 0; i < 9; i++) { p.combatUntil = Long.MAX_VALUE; look(3); p.combatUntil = 0; look(); } told(what, 0, "выходил из боя");
		p = titan(); watch(p); p.target = mob(100); look(3); p.target = null; look(); p.target = mob(100); look(6); told(what, 1, "после смены моба — снова шесть подряд");
	}

	/** Оружие и очередь — не про моба: менялись цели, а удар всё не под то, что в руках, — ошибка по-прежнему. */
	static void weapon()
	{
		final String what = "that the weapon in hand cannot use"; now = "удар не под оружие";
		Player p = titan(); watch(p); unfit.add(190); for (int i = 0; i < 6; i++) { p.target = mob(900); look(); } told(what, 1, "шесть подряд на разных мобах");
		p = titan(); watch(p); unfit.add(190); p.target = mob(900); for (int i = 0; i < 9; i++) { p.skills.clear(); p.skills.add(190); look(3); p.skills.clear(); look(); } told(what, 0, "удар выпадал из очереди");
	}

	/** У мобов одно имя, а мобы разные. */
	static void spell()
	{
		final String what = "that mostly fails on"; now = "отставшее заклинание";
		Player p = ready(player(11, 32, STAFF, 900, spell(1177, 2800, 1200, 9, 150, 14)), 1177); watch(p); Monster m = mob(900); m.level = 60; p.target = m; look(6); told(what, 1, "шесть подряд на одном");
		p = ready(player(11, 32, STAFF, 900, spell(1177, 2800, 1200, 9, 150, 14)), 1177); watch(p); for (int i = 0; i < 9; i++) { m = mob(900); m.level = 60; p.target = m; look(); p.target = null; look(3); } told(what, 0, "девять мобов с одним именем");
	}

	static void servitor()
	{
		final String what = "sits while his servitor is dying"; now = "слуга";
		Player p = ready(player(14, 45, STAFF, 1500, spell(1558, 2000, 8000, 40, 400, 45)), 1558); watch(p); p.sitting = true; p.servitor = new Servitor(p); p.servitor.hp = p.servitor.max * 0.2; look(6); told(what, 1, "шесть подряд");
		p = ready(player(14, 45, STAFF, 1500, spell(1558, 2000, 8000, 40, 400, 45)), 1558); watch(p); p.sitting = true; for (int i = 0; i < 9; i++) { p.servitor = new Servitor(p); p.servitor.hp = p.servitor.max * 0.2; look(2); p.servitor = null; look(); } told(what, 0, "слуги сменялись");
	}

	/** Мёртвого не смотрят вовсе: пять взглядов до смерти и один после — не шесть подряд. */
	static void charges()
	{
		final String what = "holds a queue his charges are not enough for"; now = "заряды";
		Player p = ready(player(2, 45, new Weapon("DUAL", 0), 900, strike(6, 600, 1900, 3000, 40, 300).charges(2)), 6); watch(p); p.target = mob(900); look(6); told(what, 1, "шесть подряд");
		p = ready(player(2, 45, new Weapon("DUAL", 0), 900, strike(6, 600, 1900, 3000, 40, 300).charges(2)), 6); watch(p); p.target = mob(900); look(5); p.dead = true; look(4); p.dead = false; look(3); told(what, 0, "умирал посередине");
		p = ready(player(2, 45, new Weapon("DUAL", 0), 900, strike(6, 600, 1900, 3000, 40, 300).charges(2)), 6); watch(p); p.target = mob(900); for (int i = 0; i < 9; i++) { look(3); PhantomFarLife.far = true; look(2); PhantomFarLife.far = false; } told(what, 0, "уходил в далёкую жизнь");
	}

	/** Сел или начал каст, пока на него не смотрели: судить нечего. На глазах — ошибка, как и была. */
	static void unseen()
	{
		now = "без присмотра"; String what = "sits down for nothing";
		Player p = titan(); watch(p); look(2); p.sitting = true; look(); told(what, 1, "сел при целом HP на глазах");
		p = titan(); watch(p); look(2); PhantomFarLife.far = true; look(2); p.sitting = true; look(5); PhantomFarLife.far = false; look(3); told(what, 0, "сел вдали");
		what = "on a mob that is already under it"; final Skill slow = spell(1160, 2000, 6000, 12, 0, 30);
		p = ready(player(11, 32, STAFF, 900, slow), 1160); watch(p); Monster m = mob(900); m.slowUntil = Long.MAX_VALUE; p.target = m; look(2); p.casting = true; p.ai.skill = slow; look(); told(what, 1, "замедляет замедленного на глазах");
		p = ready(player(11, 32, STAFF, 900, slow), 1160); watch(p); m = mob(900); p.target = m; look(2); PhantomFarLife.far = true; look(); p.casting = true; p.ai.skill = slow; look(); m.slowUntil = Long.MAX_VALUE; PhantomFarLife.far = false; look(); told(what, 0, "каст начат вдали, и он же и замедлил");
	}

	/** Лекарю на вход в стойку нужны 80 % HP и запас маны, он садится и при трёх четвертях. Почти целым — ошибка. */
	static void healerRests()
	{
		now = "лекарь сел"; final String what = "sits down for nothing";
		for (int hp : new int[] {75, 95})
		{
			final Player p = inForm(); p.form = 0; p.skills.add(1177); World.mobs.clear(); watch(p); p.hp = p.max * hp / 100.0; p.mp = p.maxMp * 0.6; look(2); p.sitting = true; look(); told(what, hp == 75 ? 0 : 1, "при " + hp + " % HP");
		}
	}

	/** Удары формы у сервера отдельным списком: самопроверка видит и их, и то, что он в форме не бьёт. */
	static void stance()
	{
		now = "в стойке"; Player p = stancer(); final String name = p.extra.get(1523).getName(); final Monster m = mob(900); m.level = 64; p.target = m; look(2); p.casting = true; p.ai.skill = p.extra.get(1523); look();
		p.casting = false; p.target = mob(900); look(); check(Log.LINES.stream().anyMatch(line -> line.contains("fought with") && line.contains(name)), "удара формы не заметила: " + Log.LINES);
		p = stancer(); p.extra.put(1524, spell(1524, 1500, 2000, 20, 0, 64).effect(AbnormalType.OTHER, 30)); final Monster weak = mob(900); weak.level = 64; weak.on.add(1524); weak.holdUntil = Long.MAX_VALUE; p.target = weak; look(2); p.casting = true; p.ai.skill = p.extra.get(1524); look(); told("on a mob that is already under it", 1, "ослабляет ослабленного");
		final String what = "stands in his form and does not strike";
		p = stancer(); p.target = mob(900); look(6); told(what, 1, "шесть взглядов стоит"); p = stancer(); p.target = mob(900); for (int i = 0; i < 9; i++) { look(3); p.casting = true; p.ai.skill = p.extra.get(1523); look(); p.casting = false; } told(what, 0, "бьёт с перерывами");
		p = stancer(); p.combatUntil = 0; look(9); told(what, 0, "боя нет");
		// Удар для толстых по обычному — ошибка, пока ведёт карточка. В дороге очередь отпущена целиком: там это не её выбор.
		for (boolean road : new boolean[] {true, false}) { p = stancer(); final Skill deep = spell(1524, 1500, 2000, 20, 0, 64).effect(AbnormalType.OTHER, 30); p.extra.put(1524, deep); final Monster m2 = mob(900); m2.level = 64; p.target = m2; if (!road) PhantomClassCards.tick(p, Clock.now); look(2); p.casting = true; p.ai.skill = deep; look(); told("meant for a tough mob", 1, road ? "в дороге" : "по карточке"); }
	}

	static Player stancer() { final Player p = inForm(); World.mobs.clear(); watch(p); p.combatUntil = Long.MAX_VALUE; p.auto = true; return p; }

	/** Обычный бой по карточке самопроверка ошибкой не считает. */
	static void fights()
	{
		for (int s = 0; s < SHIFTS.length; s++)
		{
			_shift = s;
			for (Player p : List.of(warriorOf(46), warriorOf(8), player(11, 32, STAFF, 1500, spell(1220, 2800, 1200, 20, 300, 31), spell(1160, 2000, 6000, 12, 0, 30))))
			{
				now = "минута боя, класс " + p.classId + ", сдвиг " + s; watch(p); World.mobs.clear(); final Random random = new Random(7); for (int i = 0; i < 10; i++) spawn(random, p.level, false);
				live(p, 60, () -> { while (World.mobs.stream().filter(m -> !m.dead).count() < 10) spawn(random, p.level, false); if (Clock.now % 500 == 0) { Clock.now -= 500; look(); } });
				check(p.kills > 0, "никого не убил"); Log.LINES.stream().filter(line -> line.contains("WRONG")).findFirst().ifPresent(line -> check(false, line));
			}
		}
	}

	static Player warriorOf(int classId)
	{
		return classId == 46 ? player(46, 45, SWORD, 900, strike(190, 40, 1080, 3000, 60, 260), strike(260, 40, 1080, 3000, 35, 220))
			: player(8, 45, new Weapon("DAGGER", 0), 900, strike(30, 40, 1080, 3000, 60, 600).flank(), strike(263, 40, 1080, 3000, 36, 260), self(111, 1000, 900000, 20, 30));
	}
"""


@unittest.skipUnless((minute.JAVA / "java.exe").exists() or (minute.JAVA / "java").exists(), "нет JDK")
class CardsWatchTest(unittest.TestCase):
    def test_in_a_row_means_in_a_row(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "Check.java"
            file.write_text(world(), encoding="utf-8")
            done = subprocess.run([str(minute.JAVA / "java"), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)], capture_output=True, encoding="utf-8", errors="replace")
        self.assertEqual(done.returncode, 0, (done.stdout + done.stderr)[-6000:])


if __name__ == "__main__":
    unittest.main()
