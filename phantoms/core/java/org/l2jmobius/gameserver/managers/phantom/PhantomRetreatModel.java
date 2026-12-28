// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Отход пачкой: когда бросать бой, куда бежать и когда хватит (раздел 4.236). О мире не знает, обвязка — {@link PhantomPartyRetreat}.
 */
final class PhantomRetreatModel
{
	enum Stage
	{
		/** Дерутся как обычно. */
		NONE,
		/** Живого, который командует, спросили «отходим?». */
		ASK,
		/** Бегут туда, откуда пришли. */
		RUN,
		/** Живой побежал сам: бой бросили и идут за ним. */
		FOLLOW,
		/** Добежали: отбиваются от погони и отдыхают. */
		REST,
		/** Отдохнули: ведущая пешка ведёт пачку назад к лежачим. К живому хозяину напарники вернутся и так. */
		RETURN
	}

	/** Что живой сказал об отходе. */
	enum Word
	{
		RUN,
		STAND,
		/** Ответ на вопрос «отходим?»: без вопроса это обычные «да» и «нет». */
		YES,
		NO,
		NONE
	}

	/** Меньше мобов — не беда: добьют и вдвоём. */
	static final int FOES = 3;
	/** Беда должна продержаться: один из двоих мог лечь за миг до того, как лёг и моб. */
	static final long SURE = 2000;
	static final long RUN_LIMIT = 40000;
	static final long REST_MIN = 5000;
	static final long REST_LIMIT = 60000;
	/** Там лежат свои, и поднять их есть кому: отдыхают короче, пешка ждёт реса две минуты. */
	static final long BACK_LIMIT = 30000;
	static final long RETURN_LIMIT = 40000;
	/** Живой остался там, где дрались: ждут его недолго и возвращаются. */
	static final long APART_LIMIT = 20000;
	/** Отошли или сказано «стоим»: столько же сами не бегут, иначе пачка моталась бы туда-сюда. */
	static final long AGAIN = 120000;
	/** Не ответил — дерутся дальше, переспросят не раньше. */
	static final long ASK_AGAIN = 60000;
	/** Вопрос ещё в силе, хотя мобов на миг стало меньше. */
	static final long ASK_HOLDS = 10000;
	/** Живой отошёл на столько от места, где спросили, — побежал сам. */
	static final int FLED = 600;
	private static final int CLOSER = 200;
	/** Живой стоит столько — добежал. */
	static final long STOOD = 4000;
	/** Танк прикрывает, пока другие не отбежали на столько, но недолго и не на последнем здоровье. */
	static final int COVER = 500;
	static final long COVER_LIMIT = 6000;
	static final int COVER_HP = 35;

	/** Ближе — не отход, дальше — напарники телепортировались бы обратно к хозяину. */
	static final int NEAREST = 700;
	/** Мобы к этому расстоянию обычно отстают. */
	static final int BEST = 1500;
	static final int TRAIL_STEP = 300;
	private static final int TRAIL_SIZE = 16;
	/** Между двумя проверками столько не пробежать: телепорт. */
	private static final int JUMP = 2500;

	private static final String END = "[!.)( ]*$";
	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
	private static final Pattern STAND = Pattern.compile("^(?:(?:да|не|нет|неа|ну|ладно|ок|no|nope)[,\\s]+)?(?:не (?:отходим|отступаем|бежим|уходим|убегаем|сваливаем)|никуда не (?:бежим|уходим)|стоим(?: до конца)?|держимся|держим|добиваем|дожимаем|дер[её]мся(?: дальше)?|рано(?: ещ[её])?|(?:don'?t|dont|no) (?:run|retreat)|hold(?: on)?|we stay|keep fighting|ne (?:othodim|bezhim|uhodim)|stoim|derzhimsya|dobivaem)" + END, FLAGS);
	private static final Pattern RUN = Pattern.compile("^(?:(?:да|ага|ок|ладно|ну|yes|ok|yeah)[,\\s]+)?(?:(?:все|всем|давай(?:те)?|го|быстро)[,\\s]+)?(?:отходим|отход|отступаем|отступай(?:те)?|бежим(?: отсюда)?|убегаем|уходим(?: отсюда)?|сваливаем(?: отсюда)?|валим(?: отсюда)?|назад|ретрит|retreat|fall back|run(?: away)?|back off|othodim|otstupaem|bezhim|uhodim|valim|nazad)(?: все| всем| отсюда)?" + END, FLAGS);
	private static final Pattern YES = Pattern.compile("^(?:да|ага|угу|давай|го|ок|конечно|валите|yes|yep|yeah|y|ok|go|da|aga|davai)" + END, FLAGS);
	private static final Pattern NO = Pattern.compile("^(?:не|нет|неа|не надо|no|nope|nah|n|ne|net|nea)" + END, FLAGS);

	/**
	 * Пачка на этой секунде.
	 * @param size сколько людей рядом, лежачие тоже
	 * @param healerDown лекарь лежит, другого на ногах нет
	 * @param foes мобы, которые бьют пачку
	 * @param theirs сколько бойцов ещё надо на этих мобов: цена каждого, умноженная на остаток здоровья
	 * @param ours сколько бойцов есть: стоящие, каждый по остатку здоровья
	 * @param special рейд, инстанс, событие: там сами не бегут
	 * @param living командует живой
	 * @param down тот, кто командует, лежит
	 * @param moves он бежит
	 * @param fled на сколько он отошёл от места, где начался отход
	 * @param toward он бежит туда же, куда и пачка
	 * @param way есть куда отойти
	 * @param gathered все добежали
	 * @param rested здоровье и мана вернулись
	 * @param apart живой на ногах и далеко от точки отхода
	 * @param back ведёт пешка, на поле боя лежат свои, и есть кому их поднять
	 * @param reached она уже у лежачих
	 */
	record View(int size, int dead, boolean healerDown, int foes, double theirs, double ours, boolean special, boolean living, boolean down, boolean moves, double fled, boolean toward, boolean way, boolean gathered, boolean rested, boolean apart, boolean back, boolean reached)
	{
	}

	static final class Retreat
	{
		Stage stage = Stage.NONE;
		long since;
		long losingSince;
		long quietUntil;
		long askAfter;
		long stoodSince;
		/** Живой добежал вместе с пачкой: уйдёт — ждать у точки больше некого. */
		boolean joined;
		/** Живой велел отходить. */
		boolean ordered;
	}

	private PhantomRetreatModel()
	{
	}

	/** Бой проигран: легла половина или лекарь, бьют трое и больше, а сил добить их не хватает. */
	static boolean losing(View view)
	{
		return !view.special() && (view.size() > 1) && (view.foes() >= FOES) && (((view.dead() * 2) >= view.size()) || view.healerDown()) && (view.theirs() > view.ours());
	}

	static Stage decide(Retreat retreat, View view, long now)
	{
		if (view.dead() >= view.size())
		{
			return finish(retreat, now);
		}
		final boolean leads = view.living() && !view.down();
		if (retreat.ordered)
		{
			retreat.ordered = false;
			// Отдыхают, а отходить больше некуда: пока живой лежит, лучше места нет.
			return view.way() ? enter(retreat, Stage.RUN, now) : leads ? enter(retreat, Stage.FOLLOW, now) : retreat.stage == Stage.REST ? Stage.REST : finish(retreat, now);
		}
		final long passed = now - retreat.since;
		switch (retreat.stage)
		{
			case RUN:
			{
				if (leads && view.moves() && (view.fled() >= FLED) && !view.toward())
				{
					return enter(retreat, Stage.FOLLOW, now);
				}
				return view.gathered() ? enter(retreat, Stage.REST, now) : passed >= RUN_LIMIT ? finish(retreat, now) : Stage.RUN;
			}
			case FOLLOW:
			{
				if (!leads)
				{
					return view.way() ? enter(retreat, Stage.RUN, now) : finish(retreat, now);
				}
				retreat.stoodSince = view.moves() ? 0 : retreat.stoodSince == 0 ? now : retreat.stoodSince;
				return ((retreat.stoodSince != 0) && ((now - retreat.stoodSince) >= STOOD)) || (passed >= RUN_LIMIT) ? finish(retreat, now) : Stage.FOLLOW;
			}
			case REST:
			{
				if (leads && view.apart() && retreat.joined)
				{
					return finish(retreat, now);
				}
				retreat.joined |= leads && !view.apart();
				final boolean done = (passed >= (view.back() ? BACK_LIMIT : REST_LIMIT)) || (view.rested() && (passed >= REST_MIN)) || (view.apart() && (passed >= APART_LIMIT));
				return !done ? Stage.REST : view.back() ? enter(retreat, Stage.RETURN, now) : finish(retreat, now);
			}
			case RETURN:
			{
				return !view.back() || view.reached() || (passed >= RETURN_LIMIT) ? finish(retreat, now) : Stage.RETURN;
			}
			default:
			{
				return worries(retreat, view, leads, now);
			}
		}
	}

	private static Stage worries(Retreat retreat, View view, boolean leads, long now)
	{
		if ((now < retreat.quietUntil) || !losing(view) || (!leads && !view.way()))
		{
			retreat.losingSince = 0;
			return (retreat.stage == Stage.ASK) && ((now - retreat.since) < ASK_HOLDS) ? Stage.ASK : enter(retreat, Stage.NONE, now);
		}
		if (retreat.losingSince == 0)
		{
			retreat.losingSince = now;
		}
		if ((now - retreat.losingSince) < SURE)
		{
			return retreat.stage;
		}
		// Живой на ногах решает сам. Побежал — отвечать уже не надо.
		if (!leads)
		{
			return enter(retreat, Stage.RUN, now);
		}
		if (retreat.stage == Stage.ASK)
		{
			return !view.moves() || (view.fled() < FLED) ? Stage.ASK : enter(retreat, view.toward() && view.way() ? Stage.RUN : Stage.FOLLOW, now);
		}
		if (now < retreat.askAfter)
		{
			return Stage.NONE;
		}
		retreat.askAfter = now + ASK_AGAIN;
		return enter(retreat, Stage.ASK, now);
	}

	private static Stage enter(Retreat retreat, Stage stage, long now)
	{
		if (retreat.stage != stage)
		{
			retreat.stage = stage;
			retreat.since = now;
			retreat.stoodSince = 0;
			retreat.joined = false;
		}
		return stage;
	}

	private static Stage finish(Retreat retreat, long now)
	{
		retreat.losingSince = 0;
		if (retreat.stage != Stage.NONE)
		{
			retreat.quietUntil = now + AGAIN;
		}
		return enter(retreat, Stage.NONE, now);
	}

	/** @return об отходе вообще шла речь: иначе «бей» отменяло бы то, чего нет */
	static boolean troubled(Retreat retreat)
	{
		return (retreat.stage != Stage.NONE) || (retreat.losingSince != 0);
	}

	/** Слово живого против отхода. */
	static void refuse(Retreat retreat, long now)
	{
		if (troubled(retreat))
		{
			enter(retreat, Stage.NONE, now);
			retreat.quietUntil = now + AGAIN;
			retreat.losingSince = 0;
		}
		retreat.ordered = false;
	}

	/** Танк отходит последним. */
	static boolean covers(int hp, double nearestOther, long since)
	{
		return (hp >= COVER_HP) && (nearestOther < COVER) && (since < COVER_LIMIT);
	}

	/** Живой бежит к точке, а не от неё: стал к ней заметно ближе, чем был. */
	static boolean toward(Point to, int fromX, int fromY, int x, int y)
	{
		return (to != null) && ((to.distance(x, y) + CLOSER) <= to.distance(fromX, fromY));
	}

	/** Велено отходить и отсюда: только то, что дальше от мобов, чем нынешнее место. */
	static List<Point> beyond(List<Point> points, Point here, int fieldX, int fieldY)
	{
		return points.stream().filter(point -> point.distance(fieldX, fieldY) > here.distance(fieldX, fieldY)).toList();
	}

	static Word word(String text)
	{
		final String line = text == null ? "" : text.strip();
		if (line.isEmpty() || (line.indexOf('?') >= 0))
		{
			return Word.NONE;
		}
		return STAND.matcher(line).matches() ? Word.STAND : RUN.matcher(line).matches() ? Word.RUN : YES.matcher(line).matches() ? Word.YES : NO.matcher(line).matches() ? Word.NO : Word.NONE;
	}

	// ---------- Откуда пришли ----------

	record Point(int x, int y, int z)
	{
		double distance(int toX, int toY)
		{
			return Math.hypot(x - toX, y - toY);
		}
	}

	/** Где пачка проходила, когда её никто не бил. */
	static final class Trail
	{
		private final Deque<Point> _points = new ArrayDeque<>();
		private int _x;
		private int _y;
		private int _instance;
		private boolean _seen;

		/** Телепорт или другой инстанс: пешком туда уже не вернуться. */
		void at(int x, int y, int instance)
		{
			if (_seen && ((instance != _instance) || (Math.hypot(x - _x, y - _y) > JUMP)))
			{
				_points.clear();
			}
			_x = x;
			_y = y;
			_instance = instance;
			_seen = true;
		}

		/** @return пора ли ставить следующую точку: спрашивать о мобах вокруг дорого, и делают это только здесь */
		boolean wants(int x, int y)
		{
			return _points.isEmpty() || (_points.getLast().distance(x, y) >= TRAIL_STEP);
		}

		void add(int x, int y, int z)
		{
			_points.addLast(new Point(x, y, z));
			if (_points.size() > TRAIL_SIZE)
			{
				_points.removeFirst();
			}
		}

		List<Point> points()
		{
			return new ArrayList<>(_points);
		}
	}

	/**
	 * @param dangers сколько злых мобов у каждой точки
	 * @param farthest дальше этого не бегут
	 * @return куда отойти; {@code null} — некуда
	 */
	static Point choose(List<Point> points, List<Integer> dangers, int x, int y, int farthest)
	{
		Point best = null;
		int calm = 0;
		double fit = 0;
		for (int i = 0; i < points.size(); i++)
		{
			final double distance = points.get(i).distance(x, y);
			final double misses = Math.abs(distance - BEST);
			if ((distance >= NEAREST) && (distance <= farthest) && ((best == null) || (dangers.get(i) < calm) || ((dangers.get(i) == calm) && (misses < fit))))
			{
				best = points.get(i);
				calm = dangers.get(i);
				fit = misses;
			}
		}
		return best;
	}
}
