// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;

/**
 * L2Hub: правила клановых вылазок ({@link PhantomSorties}). Без сервера: проверяется отдельно.
 * Сообщение соклановца живёт {@value #FRESH} мс и только в той войне, в которой пришло: после перемирия и в новой войне той же пары оно никуда не ведёт.
 */
final class PhantomSortieModel
{
	/** Сообщение старше — не повод. */
	static final long FRESH = 15 * 60000L;
	/** Не дошли до места за столько — поздно. */
	static final long GO_MAX = 8 * 60000L;
	/** Ищут на месте столько. */
	static final long SEARCH_MAX = 4 * 60000L;
	/** Дерутся не дольше: вылазка, а не осада. */
	static final long FIGHT_MAX = 3 * 60000L;
	/** Врага рядом нет столько — бой кончился. */
	static final long CALM = 30000;
	/** Обходя место, отходят от него настолько: враг бьёт мобов рядом, а не там же. */
	static final int SWEEP = 1800;
	/** На одну точку обхода — не дольше: не дошли, идут к следующей. */
	static final long LEG = 40000;
	/** Сколько раз за вылазку можно сменить место. */
	static final int MOVES = 1;
	/** Враги сильнее отряда больше чем во столько раз — отходят. */
	private static final double POWER = 1.3;

	private static final Pattern CALL = Pattern.compile("(вылазк|подмог|помогите|помоги мне|помощь нужна|нужна помощь|на помощь|отомст|бьют нас|нас бьют|меня бьют|\\bsortie|\\bbackup\\b|help me|need help|\\brevenge\\b)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern NOT_CALL = Pattern.compile("(совет|квест|подскаж|объясн|\\bкак\\b|\\bгде\\b|не надо|не нужн|advice|quest|\\bhow\\b|\\bwhere\\b|no need)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
	private static final Pattern STOP = Pattern.compile("(\\bотбой\\b|вылазка окончена|call it off|stand down)", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

	enum Purpose
	{
		/** Соклановца бьют. */
		HELP,
		/** Соклановца убили. */
		REVENGE,
		/** Враг стоит рядом с соклановцем на споте. */
		SPOT
	}

	enum Step
	{
		GO,
		SEARCH,
		FIGHT
	}

	/** Чем кончилось. */
	enum End
	{
		/** Ключ выключили. */
		OFF,
		/** Отряд забрал живой игрок: дальше они с ним. */
		LIVING,
		/** Той войны больше нет. */
		TRUCE,
		/** Ведущий погиб или вышел. */
		LEADER,
		/** Ведущий остался один. */
		ALONE,
		/** Не дошли. */
		LATE,
		/** На месте никого. */
		GONE,
		/** Враг слишком силён. */
		STRONG,
		/** Подрались и хватит. */
		OVER
	}

	/**
	 * Сообщение соклановца.
	 * @param clan чей соклановец
	 * @param war начало войны — по нему и узнаётся та самая
	 * @param from кто сообщил
	 * @param enemy о ком
	 * @param place где: имя спота
	 * @param at когда, мс
	 * @param x где именно стоял враг; все нули — неизвестно
	 */
	record Report(Purpose purpose, int clan, int enemyClan, long war, String from, String enemy, int enemyLevel, String place, long at, int x, int y, int z)
	{
		Report(Purpose purpose, int clan, int enemyClan, long war, String from, String enemy, int enemyLevel, String place, long at)
		{
			this(purpose, clan, enemyClan, war, from, enemy, enemyLevel, place, at, 0, 0, 0);
		}
	}

	/** Куда идти искать дальше: сперва место, где врага видели, потом четыре стороны вокруг него. {@code null} — обошли. */
	static int[] sweep(Report report, int turn)
	{
		if (((report.x() == 0) && (report.y() == 0)) || (turn > 4))
		{
			return null;
		}
		final double angle = Math.PI * turn / 2;
		final int far = turn == 0 ? 0 : SWEEP;
		return new int[] { report.x() + (int) Math.round(Math.cos(angle) * far), report.y() + (int) Math.round(Math.sin(angle) * far), report.z() };
	}

	/**
	 * Что ведущий видит сейчас.
	 * @param on ключ включён
	 * @param living в пати с ведущим живой игрок
	 * @param war та же война ещё идёт
	 * @param leader ведущий жив, в игре и в клане
	 * @param squad сколько бойцов живы, с ведущим
	 * @param arrived ведущий на месте
	 * @param seen сколько врагов видно
	 * @param strong они отряду не по силам
	 * @param fighting ведущий дерётся
	 * @param elsewhere есть сообщение свежее, и враг в нём на другом месте
	 * @param moves сколько раз место уже меняли
	 * @param inStep сколько длится этот шаг, мс
	 */
	record View(boolean on, boolean living, boolean war, boolean leader, int squad, boolean arrived, int seen, boolean strong, boolean fighting, boolean elsewhere, int moves, long inStep)
	{
	}

	/** Решение: следующий шаг, конец или новое место. */
	record Verdict(Step step, End end, boolean move)
	{
		static Verdict of(Step step)
		{
			return new Verdict(step, null, false);
		}

		static Verdict end(End end)
		{
			return new Verdict(null, end, false);
		}
	}

	private PhantomSortieModel()
	{
	}

	/**
	 * @param war начало войны, которая идёт сейчас, или 0
	 */
	static boolean usable(Report report, long war, long now)
	{
		return (war != 0) && (report.war() == war) && ((now - report.at()) <= FRESH) && (report.at() <= now);
	}

	/**
	 * Из годных — важнее (помочь, отомстить, спот), при равных — свежее.
	 * @param war начало войны, которая сейчас идёт у сторон сообщения
	 */
	static Report pick(Collection<Report> reports, ToLongFunction<Report> war, long now)
	{
		Report best = null;
		for (Report report : reports)
		{
			if (usable(report, war.applyAsLong(report), now) && ((best == null) || (report.purpose().compareTo(best.purpose()) < 0) || ((report.purpose() == best.purpose()) && (report.at() > best.at()))))
			{
				best = report;
			}
		}
		return best;
	}

	/** Враги не по силам: их больше на двоих или они заметно сильнее уровнями. */
	static boolean strong(Collection<Integer> ours, Collection<Integer> enemies)
	{
		return (enemies.size() > (ours.size() + 1)) || (power(enemies) > (power(ours) * POWER));
	}

	/** Восемь процентов за уровень: пятеро 40-х против троих 46-х — примерно ровня. */
	private static double power(Collection<Integer> levels)
	{
		return levels.stream().mapToDouble(level -> Math.pow(1.08, level)).sum();
	}

	static Verdict review(Step step, View view)
	{
		if (!view.on())
		{
			return Verdict.end(End.OFF);
		}
		if (view.living())
		{
			return Verdict.end(End.LIVING);
		}
		if (!view.war())
		{
			return Verdict.end(End.TRUCE);
		}
		if (!view.leader())
		{
			return Verdict.end(End.LEADER);
		}
		if (view.squad() < 2)
		{
			return Verdict.end(End.ALONE);
		}
		if ((view.seen() > 0) && view.strong())
		{
			return Verdict.end(End.STRONG);
		}
		final boolean move = view.elsewhere() && (view.moves() < MOVES);
		switch (step)
		{
			case GO:
			{
				return move ? new Verdict(Step.GO, null, true) : view.arrived() ? Verdict.of(Step.SEARCH) : view.inStep() > GO_MAX ? Verdict.end(End.LATE) : Verdict.of(Step.GO);
			}
			case SEARCH:
			{
				return view.fighting() ? Verdict.of(Step.FIGHT) : (view.seen() == 0) && move ? new Verdict(Step.GO, null, true) : view.inStep() > SEARCH_MAX ? Verdict.end(End.GONE) : Verdict.of(Step.SEARCH);
			}
			default:
			{
				return (view.inStep() > FIGHT_MAX) || (!view.fighting() && (view.seen() == 0) && (view.inStep() > CALM)) ? Verdict.end(End.OVER) : Verdict.of(Step.FIGHT);
			}
		}
	}

	/** Живой в клан-чате зовёт на вылазку. */
	static boolean isCall(String text)
	{
		return (text != null) && CALL.matcher(text).find() && !NOT_CALL.matcher(text).find();
	}

	/** Живой отпускает тех, кого позвал. */
	static boolean isStop(String text)
	{
		return (text != null) && STOP.matcher(text).find();
	}
}
