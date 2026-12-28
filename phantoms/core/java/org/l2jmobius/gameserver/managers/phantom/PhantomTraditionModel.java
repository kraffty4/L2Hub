// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomPot.Stake;

/**
 * L2Hub: традиции жителей без сервера и базы (docs/PHANTOMS.md, «История мира»): когда следующая дата и что пора делать. Даты — по настоящему календарю, раз в неделю:
 * встреча людей не должна зависеть от темпа мира.
 */
final class PhantomTraditionModel
{
	enum Kind
	{
		/** Собраться и постоять вместе; денег не надо. */
		MEETING(10),
		/** Кто за час больше прокачается; банк — победителю. */
		TOURNAMENT(60),
		/** Подарки пришедшим от организатора. */
		HOLIDAY(10),
		/** Банк — одному случайному. */
		RAFFLE(10);

		final long length;

		Kind(int minutes)
		{
			length = minutes * MINUTE;
		}

		boolean money()
		{
			return this != MEETING;
		}

		/** Участник вносит взнос. */
		boolean fee()
		{
			return (this == TOURNAMENT) || (this == RAFFLE);
		}
	}

	enum Stage
	{
		/** Ждёт даты. */
		WAIT,
		/** Объявлена, собирают участников и взносы. */
		OPEN,
		/** Идёт. */
		RUN
	}

	enum Step
	{
		NONE,
		OPEN,
		START,
		FINISH,
		/** Дата прошла, а встреча не началась. */
		MISSED,
		/** Началась, но до конца не дошла. */
		INTERRUPTED
	}

	record Tradition(int id, Kind kind, int organizer, String name, String place, int x, int y, int z, int weekday, int minute, long fee, long prize, Stage stage, long next, int held, int missed, int absent)
	{
		Tradition stage(Stage to)
		{
			return new Tradition(id, kind, organizer, name, place, x, y, z, weekday, minute, fee, prize, to, next, held, missed, absent);
		}

		/** Следующая дата после этой: прошла, пропущена или сорвалась. */
		Tradition again(long date, boolean done, boolean noOrganizer)
		{
			return new Tradition(id, kind, organizer, name, place, x, y, z, weekday, minute, fee, prize, Stage.WAIT, date, held + (done ? 1 : 0), missed + (done ? 0 : 1), noOrganizer ? absent + 1 : done ? 0 : absent);
		}

		/** Банк и взнос на эту дату: по нынешнему кошельку организатора. */
		Tradition priced(long bank)
		{
			return new Tradition(id, kind, organizer, name, place, x, y, z, weekday, minute, kind.fee() ? PhantomTraditionModel.fee(bank) : 0, bank, stage, next, held, missed, absent);
		}

		Tradition led(int who, String whoName)
		{
			return new Tradition(id, kind, who, whoName, place, x, y, z, weekday, minute, fee, prize, stage, next, held, missed, 0);
		}

		/** Дело в банке: одно на одну дату. */
		String purpose()
		{
			return PURPOSE + id + ":" + (next / 1000);
		}
	}

	private static final long MINUTE = 60000;
	static final String PURPOSE = "tradition:";
	/** Объявляют за столько до начала. */
	static final long OPEN_BEFORE = 120 * MINUTE;
	/** Меньше этого до начала — собирать уже некогда. */
	static final long OPEN_LATEST = 10 * MINUTE;
	/** Опоздать с началом и с концом можно на столько: сервер перезапустили. */
	static final long GRACE = 15 * MINUTE;
	/** Вместе с организатором. */
	static final int FOLK_MIN = 3;
	static final int FOLK_MAX = 20;
	static final int GIFTS = 4;
	/** Организатор не появился столько раз подряд — роль переходит. */
	static final int ABSENT_MAX = 2;
	private static final long PRIZE_MIN = 1000;

	private static final String[][] TITLES =
	{
		{ "встреча знакомых", "a get-together" },
		{ "турнир на опыт", "an experience race" },
		{ "праздник с подарками", "a gift party" },
		{ "розыгрыш банка", "a raffle" },
	};

	private PhantomTraditionModel()
	{
	}

	static String title(Kind kind, boolean en)
	{
		return TITLES[kind.ordinal()][en ? 1 : 0];
	}

	/** Ближайшая такая дата строго после {@code after}: пропущенные недели не навёрстываются. */
	static long next(int weekday, int minute, long after, ZoneId zone)
	{
		final LocalDate day = Instant.ofEpochMilli(after).atZone(zone).toLocalDate().with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday)));
		final LocalTime time = LocalTime.of(minute / 60, minute % 60);
		final long date = day.atTime(time).atZone(zone).toInstant().toEpochMilli();
		return date > after ? date : day.plusWeeks(1).atTime(time).atZone(zone).toInstant().toEpochMilli();
	}

	/** Дата после этой. Её саму второй раз не назначаем, даже если она ещё впереди: сбор сорвался за десять минут до начала. */
	static long after(Tradition tradition, long now, ZoneId zone)
	{
		return next(tradition.weekday(), tradition.minute(), Math.max(now, tradition.next()), zone);
	}

	static Step step(Tradition tradition, long now)
	{
		final long start = tradition.next();
		final long end = start + tradition.kind().length;
		return switch (tradition.stage())
		{
			case WAIT -> now < (start - OPEN_BEFORE) ? Step.NONE : now < (start - OPEN_LATEST) ? Step.OPEN : Step.MISSED;
			case OPEN -> now < start ? Step.NONE : now <= (start + GRACE) ? Step.START : Step.MISSED;
			case RUN -> now < end ? Step.NONE : now <= (end + GRACE) ? Step.FINISH : Step.INTERRUPTED;
		};
	}

	/** Сколько организатор готов выложить; 0 — слишком беден. */
	static long prize(long purse, int percent)
	{
		final long amount = ((purse / 100) * percent) / 100 * 100;
		return amount < PRIZE_MIN ? 0 : amount;
	}

	static long fee(long prize)
	{
		return Math.max(100, (prize / 1000) * 100);
	}

	static long gift(long prize)
	{
		return prize / GIFTS;
	}

	/** По силам ли взнос: не больше той же доли кошелька. */
	static boolean affords(long purse, long fee, int percent)
	{
		return ((purse / 100) * percent) >= fee;
	}

	/** Набрано за турнир, десятые доли процента своего уровня: старший не выигрывает одними цифрами. */
	static long score(long before, long after, long levelSize)
	{
		return (before < 0) || (after <= before) || (levelSize <= 0) ? 0 : (long) (((double) (after - before) * 1000) / levelSize);
	}

	/**
	 * Кому уже решено отдать банк. Нужно после падения между выплатой и записью итога.
	 * @return получатель, 0 — ещё не решено, -1 — решено вернуть
	 */
	static int decided(List<Stake> stakes)
	{
		boolean back = false;
		for (Stake stake : stakes)
		{
			if (!"HELD".equals(stake.state()))
			{
				if (stake.heir() != stake.payer())
				{
					return stake.heir();
				}
				back = true;
			}
		}
		return back ? -1 : 0;
	}
}
