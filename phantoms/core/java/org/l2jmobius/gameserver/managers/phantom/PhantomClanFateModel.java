// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Style;

/**
 * Преемник главы и слияние угасающих кланов (раздел 4.234): правила без мира, обвязка — {@link PhantomClanFate}. Сроки и запреты здесь те же, что у живых: передача главы вступает в силу
 * в ближайшую профилактику, ушедший из клана сутки не вступает в другой, роспуск идёт неделю.
 */
final class PhantomClanFateModel
{
	/** Глава, который пропадёт на столько дней, передаёт клан. */
	static final int LONG_BREAK = 7;
	static final long DAY = 86400000L;
	/** Профилактика официального сервера; в этот же час её отмечает Mobius ({@code DailyResetManager}). */
	private static final DayOfWeek MAINTENANCE_DAY = DayOfWeek.WEDNESDAY;
	private static final LocalTime MAINTENANCE_TIME = LocalTime.of(6, 30);
	/** Столько ждут, что смену проведёт сам Mobius. */
	private static final long MAINTENANCE_SLACK = 3600000L;

	/** Клан мал столько — угасает. */
	static final long FADING = 3 * DAY;
	/** Кто за столько не вышел из клана сам, выйдет вместе с роспуском. */
	static final long STRAGGLERS = 3 * DAY;
	/** Не сложилось за столько — не сложится. */
	static final long GIVE_UP = 14 * DAY;

	enum HeirStep
	{
		NONE,
		/** Глава подаёт прошение о передаче. */
		FILE,
		/** Глава вернулся и отзывает его. */
		CANCEL,
		/** Профилактика прошла, пока сервер был выключен. */
		APPLY
	}

	/**
	 * @param parted глава ушёл надолго или насовсем
	 * @param pending кому клан передают по прошению, поданному у мастера; 0 — прошения нет
	 * @param ours кому его подала пешка; 0 — никому
	 * @param filed когда подала, мс
	 * @param leaderHere глава в игре
	 * @param heirHere есть кому передать, и он в игре: у мастера кланов иначе не примут
	 */
	record Heir(boolean parted, int pending, int ours, long filed, boolean leaderHere, boolean heirHere)
	{
	}

	/** Клан глазами слияния. */
	record Side(int members, int limit, int appetite, int level, Style style, boolean living, boolean bound, boolean closing, boolean leaderHere, long fading)
	{
	}

	/**
	 * @param from клан, который расходится
	 * @param into куда идут его люди
	 * @param start когда договорились, мс
	 */
	record Merge(int from, int into, long start)
	{
	}

	enum MergeStep
	{
		WAIT,
		/** Выйти из клана ещё нескольким. */
		LEAVE,
		/** Передать склад и казну. */
		GOODS,
		/** Главе — к мастеру кланов, распускать. */
		DISSOLVE,
		/** Сорвалось. */
		CANCEL,
		/** Клана больше нет. */
		DONE
	}

	/**
	 * @param from расходящийся клан ещё есть
	 * @param into второй клан есть, не распускается, и живых нет ни в одном
	 * @param war они воюют
	 * @param others сколько в нём людей, кроме главы
	 * @param ready сколько из них могут выйти сейчас
	 * @param goods на складе что-то есть
	 * @param leader глава в игре
	 * @param leaders оба главы в игре
	 * @param dissolving роспуск уже идёт
	 * @param age сколько прошло с уговора, мс
	 */
	record Look(boolean from, boolean into, boolean war, int others, int ready, boolean goods, boolean leader, boolean leaders, boolean dissolving, long age)
	{
	}

	private PhantomClanFateModel()
	{
	}

	// ---------- Преемник ----------

	static boolean parted(boolean retired, long daysLeft)
	{
		return retired || (daysLeft >= LONG_BREAK);
	}

	static HeirStep heir(Heir view, long now, ZoneId zone)
	{
		if (view.pending() == 0)
		{
			return view.parted() && view.heirHere() ? HeirStep.FILE : HeirStep.NONE;
		}
		// Прошение подал не наш: не вмешиваемся.
		if (view.pending() != view.ours())
		{
			return HeirStep.NONE;
		}
		if (view.leaderHere() && !view.parted())
		{
			return HeirStep.CANCEL;
		}
		return now >= (maintenance(view.filed(), zone) + MAINTENANCE_SLACK) ? HeirStep.APPLY : HeirStep.NONE;
	}

	/** Первая профилактика после этого времени. */
	static long maintenance(long after, ZoneId zone)
	{
		final ZonedDateTime from = Instant.ofEpochMilli(after).atZone(zone);
		ZonedDateTime next = from.with(TemporalAdjusters.nextOrSame(MAINTENANCE_DAY)).with(MAINTENANCE_TIME);
		if (!next.isAfter(from))
		{
			next = next.plusWeeks(1);
		}
		return next.toInstant().toEpochMilli();
	}

	// ---------- Слияние ----------

	/** Людей меньше сорока процентов от того, сколько глава хотел набрать. Один глава — не клан: его распустят и так. */
	static boolean small(int members, int appetite)
	{
		return (members >= 2) && ((members * 5) <= (appetite * 2));
	}

	/**
	 * Пойдут ли люди первого клана ко второму.
	 * @param enemies главы или их люди враждуют
	 * @param war кланы воюют
	 */
	static boolean fits(Side from, Side into, boolean enemies, boolean war)
	{
		if (from.living() || into.living() || from.bound() || from.closing() || into.closing() || enemies || war || !from.leaderHere() || !into.leaderHere())
		{
			return false;
		}
		return (from.fading() >= FADING) && (into.level() >= from.level()) && ((into.level() > from.level()) || (into.members() >= from.members())) && (into.members() < into.appetite()) && ((into.members() + from.members()) <= into.limit()) && akin(from.style(), into.style());
	}

	/** Военным с торговыми не ужиться, остальные договорятся. */
	static boolean akin(Style first, Style second)
	{
		return !(((first == Style.WAR) && (second == Style.TRADE)) || ((first == Style.TRADE) && (second == Style.WAR)));
	}

	static MergeStep next(Look look)
	{
		if (!look.from())
		{
			return MergeStep.DONE;
		}
		if (!look.into() || look.war() || (!look.dissolving() && (look.age() > GIVE_UP)))
		{
			return MergeStep.CANCEL;
		}
		if (look.ready() > 0)
		{
			return MergeStep.LEAVE;
		}
		if ((look.others() > 0) && (look.age() < STRAGGLERS))
		{
			return MergeStep.WAIT;
		}
		// Роспуск уничтожил бы всё, что осталось на складе: сперва он должен опустеть. И за неделю роспуска туда могут вернуть взятое.
		if (look.goods())
		{
			return look.leaders() ? MergeStep.GOODS : MergeStep.WAIT;
		}
		return look.leader() && !look.dissolving() ? MergeStep.DISSOLVE : MergeStep.WAIT;
	}

	static String encode(Collection<Merge> merges)
	{
		final List<String> rows = new ArrayList<>();
		for (Merge merge : merges)
		{
			rows.add(merge.from() + "," + merge.into() + "," + merge.start());
		}
		return String.join(";", rows);
	}

	static List<Merge> decode(String text)
	{
		final List<Merge> merges = new ArrayList<>();
		for (String row : (text == null ? "" : text).split(";"))
		{
			final String[] parts = row.split(",");
			if (parts.length == 3)
			{
				try
				{
					merges.add(new Merge(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Long.parseLong(parts[2])));
				}
				catch (NumberFormatException e)
				{
					// Кривая запись — слияния нет: клан остаётся как был.
				}
			}
		}
		return merges;
	}
}
