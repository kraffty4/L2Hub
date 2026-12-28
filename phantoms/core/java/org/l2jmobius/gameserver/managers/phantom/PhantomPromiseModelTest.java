// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.managers.phantom.PhantomPromiseModel.Promise;
import org.l2jmobius.gameserver.managers.phantom.PhantomPromiseModel.State;

/**
 * Автономная проверка договорённостей «ещё раз вместе в пати» (раздел 4.157) без сервера, БД и JUnit: javac двух исходников, затем java с этим классом.
 * Время идёт минутными шагами, как тик {@link PhantomPromises}.
 */
final class PhantomPromiseModelTest
{
	private static final long T0 = 1800000000L;
	private static final long STEP = 60;
	private static final int PLAYER = 268480001;

	private PhantomPromiseModelTest()
	{
	}

	public static void main(String[] args)
	{
		final List<String> failed = check();
		if (!failed.isEmpty())
		{
			throw new IllegalStateException(String.join("; ", failed));
		}
		System.out.println("PhantomPromiseModelTest: all checks passed.");
	}

	static List<String> check()
	{
		final List<String> failed = new ArrayList<>();
		keptOnce(failed);
		noOverlap(failed);
		brokenOnce(failed);
		noReminderNoBlame(failed);
		restart(failed);
		downtime(failed);
		pauseAndResume(failed);
		reminderBoundary(failed);
		storage(failed);
		limits(failed);
		return failed;
	}

	/** Две пати подряд после уговора: слово сдержано один раз, вторая пати ничего не добавляет. */
	private static void keptOnce(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		final Promise p = PhantomPromiseModel.make(map, PLAYER, T0, 0);
		long now = T0;
		int kept = 0;
		// Сразу после уговора — та же встреча: не в счёт.
		for (int i = 0; i < 30; i++)
		{
			now += STEP;
			kept += PhantomPromiseModel.partied(p, now, 0, STEP) ? 1 : 0;
		}
		expect(failed, "пати сразу после уговора не в счёт", (kept == 0) && (p.party == 0) && (p.state == State.OPEN));
		now = T0 + 7200;
		for (int i = 0; i < 25; i++)
		{
			now += STEP;
			kept += PhantomPromiseModel.partied(p, now, 0, STEP) ? 1 : 0;
		}
		expect(failed, "первая пати через 2 ч: сдержал", (kept == 1) && (p.state == State.KEPT) && (p.resolved > 0));
		now += 3600;
		for (int i = 0; i < 40; i++)
		{
			now += STEP;
			kept += PhantomPromiseModel.partied(p, now, 0, STEP) ? 1 : 0;
		}
		expect(failed, "вторая пати: благодарность не второй раз", kept == 1);
		expect(failed, "сдержанная не проверяется по сроку", !PhantomPromiseModel.overdue(p, now + PhantomPromiseModel.TERM, 0));
		expect(failed, "итог виден мозгам", PhantomPromiseModel.json(p, now, 0).startsWith("\"promise\":{\"state\":\"kept\""));
	}

	/** Вместе в мире так и не оказались: срок выходит молча, без обиды. */
	private static void noOverlap(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		final Promise p = PhantomPromiseModel.make(map, PLAYER, T0, 0);
		final long end = T0 + PhantomPromiseModel.TERM + STEP;
		expect(failed, "до срока — открыта", !PhantomPromiseModel.overdue(p, T0 + PhantomPromiseModel.TERM, 0));
		expect(failed, "срок вышел", PhantomPromiseModel.overdue(p, end, 0));
		expect(failed, "без встречи — истекла молча", PhantomPromiseModel.verdict(p) == State.EXPIRED);
		PhantomPromiseModel.resolve(p, PhantomPromiseModel.verdict(p), end);
		PhantomPromiseModel.trim(map, end);
		expect(failed, "истёкшая не хранится и мозгам не видна", map.isEmpty() && PhantomPromiseModel.json(p, end, 0).isEmpty());
	}

	/** Напомнил, оба час в мире, охотник свободен, пати не было: не пришёл — один раз. */
	private static void brokenOnce(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		final Promise p = PhantomPromiseModel.make(map, PLAYER, T0, 0);
		long now = T0 + 1800;
		expect(failed, "напоминать рано — та же встреча", !PhantomPromiseModel.mayRemind(p, now, 0));
		now = T0 + 86400;
		expect(failed, "на другой день — напомнить", PhantomPromiseModel.mayRemind(p, now, 0));
		PhantomPromiseModel.reminded(p, now);
		expect(failed, "второй раз сразу — нет", !PhantomPromiseModel.mayRemind(p, now + 600, 0));
		for (int i = 0; i < 70; i++)
		{
			now += STEP;
			PhantomPromiseModel.joint(p, now, 0, STEP);
		}
		expect(failed, "шанс копится после напоминания", p.joint == (70 * STEP));
		expect(failed, "до срока не решается", !PhantomPromiseModel.overdue(p, now, 0));
		now = T0 + PhantomPromiseModel.TERM + STEP;
		expect(failed, "срок вышел — не пришёл", PhantomPromiseModel.overdue(p, now, 0) && (PhantomPromiseModel.verdict(p) == State.BROKEN));
		PhantomPromiseModel.resolve(p, State.BROKEN, now);
		expect(failed, "решённая больше не просрочена — обида один раз", !PhantomPromiseModel.overdue(p, now + 3600, 0) && !PhantomPromiseModel.partied(p, now + 3600, 0, 3600));
		expect(failed, "итог виден мозгам", PhantomPromiseModel.json(p, now + 60, 0).equals("\"promise\":{\"state\":\"broken\",\"ago\":60},"));
	}

	/** Оба в мире часами, но охотник не напомнил: без напоминания — не на игроке. */
	private static void noReminderNoBlame(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		final Promise p = PhantomPromiseModel.make(map, PLAYER, T0, 0);
		long now = T0 + 7200;
		for (int i = 0; i < 300; i++)
		{
			now += STEP;
			PhantomPromiseModel.joint(p, now, 0, STEP);
		}
		expect(failed, "без напоминания шанс не копится", (p.joint == 0) && (PhantomPromiseModel.verdict(p) == State.EXPIRED));
		// Напомнил, но вместе потом были мало (охотник ушёл на перерыв): не на игроке.
		PhantomPromiseModel.reminded(p, now);
		for (int i = 0; i < 20; i++)
		{
			now += STEP;
			PhantomPromiseModel.joint(p, now, 0, STEP);
		}
		expect(failed, "мало времени вместе — истекает молча", PhantomPromiseModel.verdict(p) == State.EXPIRED);
	}

	/** Перезапуск посреди: запись читается той же, счёт продолжается. */
	private static void restart(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		final Promise p = PhantomPromiseModel.make(map, PLAYER, T0, 0);
		long now = T0 + 86400;
		PhantomPromiseModel.reminded(p, now);
		for (int i = 0; i < 40; i++)
		{
			now += STEP;
			PhantomPromiseModel.joint(p, now, 0, STEP);
		}
		final String stored = PhantomPromiseModel.serialize(map.values());
		final Map<Integer, Promise> back = PhantomPromiseModel.parse(stored);
		expect(failed, "запись читается той же: " + stored, back.size() == 1 && back.get(PLAYER).equals(p));
		final Promise q = back.get(PLAYER);
		for (int i = 0; i < 25; i++)
		{
			now += STEP;
			PhantomPromiseModel.joint(q, now, 0, STEP);
		}
		expect(failed, "после перезапуска шанс досчитывается", (q.joint == (65 * STEP)) && (PhantomPromiseModel.verdict(q) == State.BROKEN));
	}

	/** Включение и выключение на ходу, в том числе между двумя тиками. */
	private static void pauseAndResume(List<String> failed)
	{
		final PhantomPromiseModel.Clock clock = new PhantomPromiseModel.Clock();
		final Promise p = PhantomPromiseModel.make(new LinkedHashMap<>(), PLAYER, T0, 1000);
		expect(failed, "при старте с выключенным ключом тик молчит", !clock.running(false, 0));
		final long first = T0 + (4 * 86400);
		clock.resume(0, first, T0, 1000);
		expect(failed, "включили, прежний простой не в счёт", clock.running(true, 0) && (clock.step(first) == 0) && (PhantomPromiseModel.elapsed(p, first, clock.down) == 0));
		expect(failed, "прошла одна минута", clock.step(first + STEP) == STEP);
		expect(failed, "выключили, тик молчит", !clock.running(false, 0));
		clock.pause();
		expect(failed, "до пересчёта простоя уговор скрыт", !clock.running(true, 1));
		final long second = first + (5 * 86400);
		clock.resume(1, second, first + STEP, clock.down);
		expect(failed, "включили снова, прошла только минута", clock.running(true, 1) && (clock.step(second) == 0) && (PhantomPromiseModel.elapsed(p, second, clock.down) == STEP));
		expect(failed, "даже при быстрой смене нужен пересчёт", !clock.running(true, 2));
	}

	/** На тике напоминания ещё не было ни минуты на ответ. */
	private static void reminderBoundary(List<String> failed)
	{
		final Promise p = PhantomPromiseModel.make(new LinkedHashMap<>(), PLAYER, T0, 0);
		final long start = T0 + 7200;
		PhantomPromiseModel.reminded(p, start);
		for (long dt = 0; dt < PhantomPromiseModel.CHANCE; dt += STEP)
		{
			PhantomPromiseModel.joint(p, start + dt, 0, STEP);
		}
		expect(failed, "через 59 минут нет обиды", (p.joint == (PhantomPromiseModel.CHANCE - STEP)) && (PhantomPromiseModel.verdict(p) == State.EXPIRED));
		PhantomPromiseModel.joint(p, start + PhantomPromiseModel.CHANCE, 0, STEP);
		expect(failed, "прошёл полный час", PhantomPromiseModel.verdict(p) == State.BROKEN);
	}

	/** Сервер выключен: срок стоит. */
	private static void downtime(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		final Promise p = PhantomPromiseModel.make(map, PLAYER, T0, 1000);
		// Прошло 4 суток, из них двое сервер был выключен.
		final long now = T0 + (4 * 86400);
		final long down = 1000 + (2 * 86400);
		expect(failed, "простой не в счёт срока", !PhantomPromiseModel.overdue(p, now, down) && (PhantomPromiseModel.elapsed(p, now, down) == (2 * 86400)));
		expect(failed, "без простоя срок бы вышел", PhantomPromiseModel.overdue(p, now, 1000));
		expect(failed, "открытая видна мозгам с остатком срока", PhantomPromiseModel.json(p, now, down).equals("\"promise\":{\"state\":\"open\",\"ago\":172800,\"left\":86400,\"reminded\":false},"));
	}

	/** Старая и кривая переменная читаются. */
	private static void storage(List<String> failed)
	{
		expect(failed, "пустая переменная", PhantomPromiseModel.parse("").isEmpty() && PhantomPromiseModel.parse(null).isEmpty());
		expect(failed, "мусор пропускается", PhantomPromiseModel.parse("abc;1:o:2;3:z:1:1:1:1:1:1;x:o:1:1:1:1:1:1;;").isEmpty());
		final Map<Integer, Promise> mixed = PhantomPromiseModel.parse("5:o:100:0:0:0:0:0;junk;7:k:100:0:1200:0:0:200");
		expect(failed, "целые записи рядом с кривыми читаются", (mixed.size() == 2) && (mixed.get(5).state == State.OPEN) && (mixed.get(7).state == State.KEPT));
	}

	/** Не больше двух открытых, с тем же игроком — не чаще раза в {@link PhantomPromiseModel#PAIR_GAP}, записей не больше {@link PhantomPromiseModel#ENTRIES}. */
	private static void limits(List<String> failed)
	{
		final Map<Integer, Promise> map = new LinkedHashMap<>();
		expect(failed, "первая — можно", PhantomPromiseModel.mayMake(map, 1, T0));
		PhantomPromiseModel.make(map, 1, T0, 0);
		expect(failed, "с тем же — пока открыта, нет", !PhantomPromiseModel.mayMake(map, 1, T0 + PhantomPromiseModel.PAIR_GAP + 1));
		PhantomPromiseModel.make(map, 2, T0, 0);
		expect(failed, "третья открытая — нет", !PhantomPromiseModel.mayMake(map, 3, T0));
		PhantomPromiseModel.resolve(map.get(1), State.KEPT, T0 + 7200);
		expect(failed, "сдержал — с тем же не сразу", !PhantomPromiseModel.mayMake(map, 1, T0 + 7200));
		expect(failed, "сдержал — с тем же через сутки можно", PhantomPromiseModel.mayMake(map, 1, T0 + PhantomPromiseModel.PAIR_GAP));
		expect(failed, "место освободилось — с другим можно", PhantomPromiseModel.mayMake(map, 3, T0 + 7200));
		for (int i = 10; i < 20; i++)
		{
			final Promise p = PhantomPromiseModel.make(map, i, T0 + i, 0);
			PhantomPromiseModel.resolve(p, State.KEPT, T0 + i);
		}
		expect(failed, "записей не больше предела, открытые на месте", (map.size() == PhantomPromiseModel.ENTRIES) && map.containsKey(2));
		PhantomPromiseModel.trim(map, T0 + PhantomPromiseModel.RECENT + 100);
		expect(failed, "старые итоги забываются", (map.size() == 1) && map.containsKey(2));
	}

	private static void expect(List<String> failed, String what, boolean ok)
	{
		if (!ok)
		{
			failed.add(what);
		}
	}
}
