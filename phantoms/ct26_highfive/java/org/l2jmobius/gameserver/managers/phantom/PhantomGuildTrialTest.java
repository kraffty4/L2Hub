// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.managers.phantom.PhantomGuildTrial.Goal;
import org.l2jmobius.gameserver.managers.phantom.PhantomGuildTrial.Pause;
import org.l2jmobius.gameserver.managers.phantom.PhantomGuildTrial.Step;

/** Автономная проверка Q216 без сервера, БД и стратега. Каждое решение читает шаг из сохранённой строки. */
final class PhantomGuildTrialTest
{
	private PhantomGuildTrialTest()
	{
	}

	private static void check(boolean ok, String name)
	{
		if (!ok)
		{
			throw new IllegalStateException(name);
		}
	}

	private static Goal tick(Goal goal, boolean started, boolean letter, boolean berry, boolean instructions, long adena)
	{
		return PhantomGuildTrial.next(PhantomGuildTrial.read(goal.encode()), 100, false, true, started, false, letter, berry, instructions, adena);
	}

	public static void main(String[] args)
	{
		final Goal start = PhantomGuildTrial.read("");
		final Goal poor = tick(start, false, false, false, false, 1999);
		check(poor.pause() == Pause.MONEY, "не хватает одной адены");
		final Goal party = PhantomGuildTrial.next(poor, 100, true, true, false, false, false, false, false, 2000);
		check(party.pause() == Pause.BUSY, "партия важнее взноса");
		check(tick(party, false, false, false, false, 0).pause() == Pause.MONEY, "деньги потрачены за время паузы");
		check(tick(party, false, false, false, false, 2000).equals(start), "можно платить");
		final Goal noScript = PhantomGuildTrial.next(start, 100, false, false, false, false, false, false, false, 2000);
		check(noScript.pause() == Pause.SCRIPT, "нет скрипта");
		check(tick(noScript, false, false, false, false, 2000).equals(noScript), "задержка сохранена");
		check(PhantomGuildTrial.next(noScript, noScript.retry(), false, true, false, false, false, false, false, 2000).equals(start), "скрипт вернулся");

		final Goal charged = new Goal(Step.PAYING, Pause.NONE, 0);
		check(tick(charged, false, false, false, false, 9999).pause() == Pause.CHECK, "исключение при оплате, повтор запрещён");
		check(tick(charged, true, false, false, false, 9999).pause() == Pause.CHECK, "потеря рекомендации");
		final Goal hunt = tick(charged, true, true, false, false, 0);
		check(hunt.step() == Step.HUNT && hunt.pause() == Pause.NONE, "после оплаты сразу на охоту");
		check(tick(start, true, true, false, false, 0).equals(hunt), "загрузка уже оплаченного квеста из старого мира");
		final Goal blocked = hunt.waitFor(Pause.PATH, 100);
		check(tick(blocked, true, true, false, false, 2000).equals(blocked), "путь закрыт");
		final Goal deliver = PhantomGuildTrial.next(PhantomGuildTrial.read(blocked.encode()), blocked.retry(), false, true, true, false, true, true, false, 0);
		check(deliver.step() == Step.DELIVERY, "ягода найдена за время паузы");
		check(tick(deliver, true, true, false, false, 2000).equals(hunt), "утрата ягоды не требует новой оплаты");
		final Goal exchange = new Goal(Step.EXCHANGING, Pause.NONE, 0);
		check(tick(exchange, true, true, true, false, 0).pause() == Pause.CHECK, "нельзя повторить обмен с неизвестным итогом");
		final Goal done = tick(exchange, true, false, false, true, 0);
		check(done.step() == Step.DONE && done.pause() == Pause.NONE, "поручение принято");
		check(tick(done, true, false, false, true, 8000).equals(done), "повтор не выдаёт награду");
		check(tick(done, false, false, false, false, 8000).pause() == Pause.CHECK, "после потери состояния не начинать заново");
		check(tick(PhantomGuildTrial.read("broken"), false, false, false, false, 2000).pause() == Pause.CHECK, "повреждённый шаг");
		System.out.println("PhantomGuildTrialTest: OK");
	}
}
