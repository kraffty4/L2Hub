// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Arrays;
import java.util.Random;

/**
 * L2Hub: правила испытаний клана ({@link PhantomClanTrials}). Без сервера: проверяется отдельно.
 * Стиль клана привязан к самому клану, а не к главе. Срок считается по времени кандидата в игре: выключенный сервер и ночь без игрока его не съедают.
 */
final class PhantomClanTrialModel
{
	/** Моб слабее кандидата больше чем на столько уровней — не в счёт охоты. */
	static final int HUNT_GAP = 4;
	/** То же для охоты вместе. */
	static final int TOGETHER_GAP = 9;
	/** Босс слабее кандидата больше чем на столько уровней — не в счёт. */
	static final int RAID_GAP = 12;
	/** Рейд предлагают с этого уровня. */
	static final int RAID_LEVEL = 20;
	/** Доля в общем уроне по боссу, %, с которой кандидат в рейде не зритель. */
	static final int RAID_SHARE = 3;
	/** Сделок в торговом испытании — не меньше: одна засчитывается не больше чем на такую долю. */
	static final int DEALS = 3;
	/** Прошёл — место держат столько времени его игры, мс. */
	static final long PLACE_KEPT = 24 * 3600000L;
	private static final long HOUR = 3600000L;
	private static final int FIELDS = 14;
	/** Длина списка засчитанных товаров: с остальными полями запись обязана влезть в 255 знаков. */
	private static final int USED_MAX = 110;

	enum Style
	{
		WAR,
		TRADE,
		RAID,
		FRIENDS
	}

	enum Role
	{
		DAMAGE,
		TANK,
		HEALER,
		BUFFER
	}

	enum Kind
	{
		/** Мобы своего уровня своими руками. */
		HUNT,
		/** Лечить и поднимать других в бою. */
		SUPPORT,
		/** Рейд-босс, со своим вкладом. */
		RAID,
		/** Охота в пати с соклановцами. */
		TOGETHER,
		/** Сделки с пешками. */
		DEAL
	}

	enum State
	{
		RUN,
		/** Выполнил, вступление ещё не состоялось. */
		PASSED,
		ACCEPTED,
		REFUSED,
		CANCELLED
	}

	/** Почему отказ, а у выполненного — чего ждём. */
	enum Reason
	{
		NONE,
		/** Не уложился в срок. */
		TIME,
		/** Стал врагом соклановца. */
		ENEMY,
		/** Вступил в другой клан. */
		OTHER_CLAN,
		/** Клана больше нет. */
		CLAN_GONE,
		/** Прошёл, но приглашение так и не принял. */
		NO_ANSWER,
		/** Нет места. */
		FULL,
		/** Штраф Mobius на вступление. */
		PENALTY,
		/** Главы нет в игре. */
		LEADER_AWAY
	}

	/**
	 * Что кандидату сейчас по силам.
	 * @param phantom кандидат — пешка: торговать и ходить на рейд по своей воле она не умеет
	 * @param mates в игре есть соклановец близкого уровня, и пати пешек включены
	 * @param boss в мире есть рейд-босс по уровню
	 * @param stores в мире есть лавки пешек
	 */
	record Means(boolean phantom, boolean mates, boolean boss, boolean stores)
	{
	}

	record Task(Kind kind, long goal)
	{
	}

	/**
	 * @param clan клан, который испытывает
	 * @param clanName его имя: объяснить отказ надо и после роспуска
	 * @param name имя кандидата
	 * @param level его уровень в начале
	 * @param left сколько его игры осталось, мс
	 * @param attempt какая это попытка
	 * @param reason почему отказ или чего ждём
	 * @param at когда сменилось состояние, мс
	 * @param used товары, уже засчитанные в сделках, через запятую
	 */
	record Trial(int clan, String clanName, String name, Style style, Kind kind, int level, long goal, long done, long left, int attempt, State state, Reason reason, long at, String used)
	{
		boolean open()
		{
			return (state == State.RUN) || (state == State.PASSED);
		}

		Trial to(State next, Reason why, long now)
		{
			return new Trial(clan, clanName, name, style, kind, level, goal, done, next == State.PASSED ? PLACE_KEPT : left, attempt, next, why, now, used);
		}

		/** Выполненному: чего ждём. Срок не меняется. */
		Trial waits(Reason why)
		{
			return why == reason ? this : new Trial(clan, clanName, name, style, kind, level, goal, done, left, attempt, state, why, at, used);
		}
	}

	private PhantomClanTrialModel()
	{
	}

	/** Стиль клана: один на всю его жизнь, глава на него не влияет. */
	static Style style(int clanId)
	{
		final Style[] all = Style.values();
		return all[new Random(0x5472_69616CL ^ (clanId * 0x9E3779B97F4A7C15L)).nextInt(all.length)];
	}

	/**
	 * Испытание по стилю клана, посильное кандидату. Чего он сейчас не может, заменяется охотой: лекарю — лечением.
	 * @param rate во сколько раз цены на рынке выше обычных
	 */
	static Task choose(Style style, Role role, int level, Means means, double rate)
	{
		if ((style == Style.RAID) && !means.phantom() && means.boss() && (level >= RAID_LEVEL))
		{
			return new Task(Kind.RAID, 1);
		}
		if ((style == Style.TRADE) && !means.phantom() && means.stores())
		{
			return new Task(Kind.DEAL, Math.round(turnover(level) * Math.max(1, rate)));
		}
		// Баферу в одиночку мобов не набить: ему охота вместе по любому стилю.
		if (means.mates() && ((style == Style.FRIENDS) || (role == Role.BUFFER)))
		{
			return new Task(Kind.TOGETHER, 30 + (level / 4));
		}
		// Лечить есть кого, только когда свои рядом.
		if ((role == Role.HEALER) && means.mates())
		{
			return new Task(Kind.SUPPORT, 20);
		}
		final int mobs = Math.min(60, 25 + (level / 2));
		return new Task(Kind.HUNT, role == Role.DAMAGE ? mobs : (mobs * 2) / 3);
	}

	/** Оборот торгового испытания в адене, по уровню кандидата. */
	static long turnover(int level)
	{
		return level < 20 ? 6000 : level < 40 ? 90000 : level < 52 ? 450000 : level < 61 ? 1200000 : 3000000;
	}

	/** Моб набит своими руками: не меньше половины всего урона. */
	static boolean own(long damage, long total)
	{
		return (damage > 0) && ((damage * 2) >= total);
	}

	/** В рейде не зритель. */
	static boolean raider(long damage, long total)
	{
		return (damage > 0) && ((damage * 100) >= (total * RAID_SHARE));
	}

	static Trial add(Trial trial, long amount, long now)
	{
		if ((trial.state() != State.RUN) || (amount <= 0))
		{
			return trial;
		}
		final long done = Math.min(trial.goal(), trial.done() + amount);
		final Trial next = new Trial(trial.clan(), trial.clanName(), trial.name(), trial.style(), trial.kind(), trial.level(), trial.goal(), done, trial.left(), trial.attempt(), trial.state(), trial.reason(), trial.at(), trial.used());
		return done < trial.goal() ? next : next.to(State.PASSED, Reason.NONE, now);
	}

	/**
	 * Сделка. Один товар засчитывается один раз и не больше чем на {@code 1/DEALS} цели: гонять одну вещь туда-обратно бесполезно.
	 */
	static Trial deal(Trial trial, int itemId, long adena, long now)
	{
		final String item = Integer.toString(itemId);
		if ((trial.state() != State.RUN) || (trial.kind() != Kind.DEAL) || (adena <= 0) || Arrays.asList(trial.used().split(",")).contains(item))
		{
			return trial;
		}
		final Trial next = add(trial, Math.min(adena, (trial.goal() + DEALS - 1) / DEALS), now);
		return new Trial(next.clan(), next.clanName(), next.name(), next.style(), next.kind(), next.level(), next.goal(), next.done(), next.left(), next.attempt(), next.state(), next.reason(), next.at(), recent(trial.used().isEmpty() ? item : trial.used() + "," + item));
	}

	/** Вся запись ложится в столбец на 255 знаков, постоянная часть — до 135: самые старые товары забываются. */
	static String recent(String used)
	{
		String kept = used;
		while (kept.length() > USED_MAX)
		{
			kept = kept.substring(kept.indexOf(',') + 1);
		}
		return kept;
	}

	/** Кандидат пробыл в игре ещё {@code ms}: у открытого испытания {@code at} — когда его видели последний раз. Срок вышел — отказ с причиной. */
	static Trial tick(Trial trial, long ms, long now)
	{
		if (!trial.open() || (ms <= 0))
		{
			return trial;
		}
		final long left = Math.max(0, trial.left() - ms);
		final Trial next = new Trial(trial.clan(), trial.clanName(), trial.name(), trial.style(), trial.kind(), trial.level(), trial.goal(), trial.done(), left, trial.attempt(), trial.state(), trial.reason(), now, trial.used());
		return left > 0 ? next : next.to(State.REFUSED, trial.state() == State.RUN ? Reason.TIME : trial.reason() == Reason.NONE ? Reason.NO_ANSWER : trial.reason(), now);
	}

	/** С какого времени тот же клан даст новое испытание: после отмены — через час, после срока — через 6 ч и дольше с каждой попыткой. */
	static long retryAt(Trial trial)
	{
		if (trial.open())
		{
			return Long.MAX_VALUE;
		}
		if (trial.state() == State.CANCELLED)
		{
			return trial.at() + HOUR;
		}
		return (trial.state() == State.REFUSED) && (trial.reason() == Reason.TIME) ? trial.at() + (Math.min(4, trial.attempt()) * 6 * HOUR) : trial.at();
	}

	static String encode(Trial trial)
	{
		return String.join(";", Integer.toString(trial.clan()), trial.clanName(), trial.name(), trial.style().name(), trial.kind().name(), Integer.toString(trial.level()), Long.toString(trial.goal()), Long.toString(trial.done()), Long.toString(trial.left()), Integer.toString(trial.attempt()), trial.state().name(), trial.reason().name(), Long.toString(trial.at()), recent(trial.used()));
	}

	/**
	 * @return испытание или {@code null}, если запись кривая
	 */
	static Trial decode(String text)
	{
		final String[] row = text == null ? new String[0] : text.split(";", -1);
		if (row.length != FIELDS)
		{
			return null;
		}
		try
		{
			final Trial trial = new Trial(Integer.parseInt(row[0]), row[1], row[2], Style.valueOf(row[3]), Kind.valueOf(row[4]), Integer.parseInt(row[5]), Long.parseLong(row[6]), Long.parseLong(row[7]), Long.parseLong(row[8]), Integer.parseInt(row[9]), State.valueOf(row[10]), Reason.valueOf(row[11]), Long.parseLong(row[12]), row[13]);
			return (trial.clan() > 0) && !trial.clanName().isBlank() && !trial.name().isBlank() && (trial.level() > 0) && (trial.goal() > 0) && (trial.done() >= 0) && (trial.left() >= 0) && (trial.attempt() > 0) && (trial.at() > 0) ? trial : null;
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
	}
}
