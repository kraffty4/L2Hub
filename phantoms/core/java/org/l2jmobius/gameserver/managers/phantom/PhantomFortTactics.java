// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.PhantomFortModel.Commander;

/**
 * Как штурмует войско (раздел 4.245): волны, строй на дороге, общая цель, порядок командиров, пачки. О мире класс ничего не знает, обвязка — {@code PhantomFortHost}.
 * <p>
 * Всё ниже — из первого живого штурма: 27 бойцов поодиночке возвращались из лагеря под стражу, легли 424 раза и не успели добить третьего командира.
 */
final class PhantomFortTactics
{
	static final int PACK = 9;
	/** Больше пяти пачек с одного клана не идёт. */
	static final int MOST = 45;
	/** Первой волной идут почти все, подмогой — от четверти войска и не меньше пачки. */
	private static final double CROWD = 0.8;
	private static final double RELIEF = 0.25;
	/** Стоит меньше такой доли — бой проигран, отходят к своим. */
	private static final double FALL = 0.35;
	/** Лекарей на ногах нет: ждать до {@link #FALL} уже нечего. */
	private static final double FALL_UNHEALED = 0.6;
	/** Добивать начинают такими силами, не меньше: с первого убитого идут десять минут. */
	private static final double STRONG = 0.7;
	/** Отдохнули: в среднем столько здоровья и маны, %. */
	private static final int RESTED = 70;
	static final long PATIENCE = 90000;
	static final long LONGEST = 180000;
	/** Дольше {@link #LONGEST} не ждут и такой долей. */
	private static final double HARD = 0.4;

	/** До стольких сбивают каждого командира, прежде чем добить первого. Сам он лечится на процент за полторы минуты. */
	static final double LOW = 0.12;
	/** Пока сбивали остальных, этот подлечился до стольких — ещё годится. */
	static final double RAISED = 0.22;

	/** Танк и ближний бой вырываются вперёд середины войска на столько. */
	private static final int LEAD_TANK = 350;
	private static final int LEAD_MELEE = 250;
	private static final int LEAD_ALONE = 200;
	/** Дальнобойные и лекари — позади второго из передовых на столько. */
	private static final int BEHIND = 100;
	/** Кто отстал дальше, того строй не ждёт: это подмога, она идёт своей кучей. */
	private static final int TAIL = 2000;

	/** Спящего стражника трогают: на дороге — только вплотную к ней, у командира и на крыше — всех вокруг. */
	static final int ON_ROAD = 450;
	static final int ON_PLACE = 900;
	/** До цели по дороге меньше — уже на месте. */
	private static final int PLACE = 1000;

	/** Стражника, который уже дерётся, бьют с такого расстояния. */
	static final int FIGHTING = 900;
	/** Стольких, кто уже дерётся с пачкой, терпят, пока добивают командиров. */
	private static final int BEARABLE = 2;
	/** Крышу у флагштока чистят не дольше: стража встаёт снова через десять минут, а до кого-то и не достать. */
	static final long ROOF = 600000;
	/** Столько до конца боя нужно на сам флаг: спуститься с крыши, вернуться с ним через двор по наружной лестнице и три минуты ставить. */
	private static final long LAST = 480000;
	/** Меньше стольких главу не провожают. */
	private static final int SUITE = 5;
	private static final long MEET = 30000;

	/** С первого убитого командира на остальных десять минут, с. */
	private static final long RESET = 600;
	/** Добивать начинают с таким запасом, с. */
	private static final long SAFE = 450;
	/** Секунд на единицу пути по прямой: крюк, стража и ворота по дороге. Между первыми двумя командирами в живых штурмах уходило около минуты. */
	private static final double ROAD = 0.04;

	enum Arm
	{
		TANK,
		MELEE,
		RANGED,
		HEALER,
		SUPPORT
	}

	/**
	 * @param out вышел с волной; иначе собирается
	 * @param camp у точки сбора
	 * @param left сколько ему до цели по дороге, −1 — неизвестно
	 * @param way к точке сбора отсюда есть дорога
	 */
	record Man(int id, Arm arm, boolean alive, boolean out, boolean camp, int left, int health, int mana, boolean way)
	{
	}

	/**
	 * @param id кого бить, 0 — некого
	 * @param finishing пошло добивание
	 * @param regroup все сбиты, но добивать некем: сперва собраться
	 */
	record Aim(int id, boolean finishing, boolean regroup)
	{
	}

	/**
	 * Стражник глазами пачки.
	 * @param soft бьёт лекаря, баффера или мага
	 * @param fights уже дерётся с нашими
	 * @param heavy командир повстанцев: стражу ради него не бросают
	 */
	record Threat(int id, boolean healer, boolean soft, boolean fights, boolean heavy, double health, double distance)
	{
	}

	private PhantomFortTactics()
	{
	}

	// ---------- Волны ----------

	/**
	 * Выходить ли собравшимся.
	 * @param men всё войско, и живые, и мёртвые
	 * @param front впереди ещё держатся свои
	 * @param waited сколько ждут, мс
	 */
	static boolean ready(Collection<Man> men, boolean front, long waited)
	{
		final List<Man> gathered = men.stream().filter(man -> man.alive() && !man.out() && man.camp()).toList();
		if (gathered.isEmpty())
		{
			return false;
		}
		final int all = men.size();
		// Впереди никого, а самих меньше порога отхода — вышли бы и тут же вернулись.
		if (!front && lost((gathered.size() + (share(men) * all)) / all, healed(men, true)))
		{
			return false;
		}
		if (waited >= LONGEST)
		{
			// К своим, кто держится впереди, идут уже любой кучкой.
			return front || (gathered.size() >= part(all, HARD));
		}
		final int need = front ? Math.max(Math.min(PACK, part(all, 0.5)), part(all, RELIEF)) : part(all, CROWD);
		if (!has(gathered, men, Arm.HEALER))
		{
			return false;
		}
		if (waited >= PATIENCE)
		{
			return gathered.size() >= Math.max(part(need, 0.6), front ? 1 : part(all, HARD));
		}
		final boolean tank = has(gathered, men, Arm.TANK) || (front && men.stream().anyMatch(man -> man.out() && man.alive() && (man.arm() == Arm.TANK)));
		final double rest = gathered.stream().mapToInt(man -> Math.min(man.health(), man.mana())).average().orElse(0);
		return tank && (gathered.size() >= need) && (rest >= RESTED);
	}

	/** Есть ли среди собравшихся такой; если в войске их нет вовсе, ждать некого. */
	private static boolean has(List<Man> gathered, Collection<Man> men, Arm arm)
	{
		return gathered.stream().anyMatch(man -> man.arm() == arm) || men.stream().noneMatch(man -> man.arm() == arm);
	}

	private static int part(int all, double share)
	{
		return Math.max(1, (int) Math.ceil(all * share));
	}

	/** Держатся ли впереди: есть кому идти на подмогу. */
	static boolean stands(Collection<Man> men)
	{
		return share(men) >= FALL;
	}

	private static double share(Collection<Man> men)
	{
		return men.isEmpty() ? 0 : men.stream().filter(man -> man.alive() && man.out()).count() / (double) men.size();
	}

	/**
	 * Отходить ли тем, кто впереди: их осталось мало, и поодиночке их добьют.
	 * @param flag флаг в руках: с ним не отходят
	 * @param last цель вот-вот упадёт
	 */
	static boolean falls(Collection<Man> men, boolean flag, boolean last)
	{
		final double share = share(men);
		if (flag || (share == 0))
		{
			return false;
		}
		return last ? share < (FALL / 2) : lost(share, healed(men, false));
	}

	/** С такой долей войска не удержаться. */
	private static boolean lost(double share, boolean healed)
	{
		return share < (healed ? FALL : FALL_UNHEALED);
	}

	/**
	 * Есть кому лечить; лекарей в войске нет вовсе — и терять нечего.
	 * @param gathered считать и тех, кто стоит у точки сбора
	 */
	private static boolean healed(Collection<Man> men, boolean gathered)
	{
		return men.stream().noneMatch(man -> man.arm() == Arm.HEALER) || men.stream().anyMatch(man -> man.alive() && (man.arm() == Arm.HEALER) && (man.out() || (gathered && man.camp())));
	}

	/** Командиры пали, а глава-пешка встал в лагере: флаг поднимет и поставит только он. */
	enum Fetch
	{
		/** Обычные правила волны. */
		NONE,
		/** Ждёт у лагеря попутчиков: малой свитой его убивают по дороге. */
		HOLD,
		/** Выходит со всеми, кто у лагеря. */
		GO,
		/** Крыша чиста, а попутчиков нет: всё войско возвращается за ним. */
		MEET
	}

	/**
	 * Во втором живом штурме он пять раз выходил с одним-четырьмя бойцами и каждый раз погибал.
	 * @param front крышу держат
	 * @param roof там ещё стража: без него пока справляются
	 * @param way войску есть дорога назад
	 * @param waited сколько он ждёт, мс
	 */
	static Fetch fetch(Collection<Man> men, int head, boolean front, int commanders, boolean roof, boolean way, long waited)
	{
		final List<Man> gathered = men.stream().filter(man -> man.alive() && !man.out() && man.camp()).toList();
		if ((commanders > 0) || !front || gathered.stream().noneMatch(man -> man.id() == head))
		{
			return Fetch.NONE;
		}
		if ((gathered.size() >= SUITE) && has(gathered, men, Arm.HEALER))
		{
			return Fetch.GO;
		}
		return roof || (waited < MEET) ? Fetch.HOLD : way ? Fetch.MEET : Fetch.GO;
	}

	/** Собирался к своим, а дороги к ним нет: дерётся дальше, иначе стоял бы у стены до конца боя. */
	static boolean stuck(Man man)
	{
		return man.alive() && !man.out() && !man.camp() && !man.way();
	}

	// ---------- Слова главы ----------

	/** Что живой глава сказал в клан-чат посреди боя. */
	enum Word
	{
		/** Все к лагерю и ждать его слова. */
		GATHER,
		/** На командира, сколько бы нас ни было. */
		STRIKE,
		BACK,
		/** За главой, пока он на ногах или не скажет другого. */
		FOLLOW,
		NONE
	}

	/** Собраться велено, а дальше он молчит: столько ждут и воюют сами. */
	static final long HOLD = 300000;
	/** Послал на командира: столько сами не отходят. */
	static final long OBEY = 180000;

	private static final String ALL = "^(?:(?:все|всем|народ|ребят[аы]?|так|ну|давай(?:те)?|го|быстро|all|everyone)[,\\s]+)*(?:";
	private static final String END = ")(?:[,\\s]+(?:все|всем|народ|быстро|у лагеря|в лагере|now|all))*[!.)( ]*$";
	private static final Pattern GATHER = words("собрались|собира(?:емся|йтесь)|сбор|в лагерь|к лагерю|жд[её]м|ждите|gather(?: up)?|regroup|group up|to the camp|sobralis|sbor");
	private static final Pattern STRIKE = words("(?:на|бей(?:те)?|бь[её]м|валим|мочи(?:те|м)?) командир(?:а|ов)|в атаку|атакуем|атака|впер[её]д|штурм(?:уем)?|пошли|погнали|attack|charge|(?:kill|on) the (?:captain|commander)s?|na komandira|vpered");
	private static final Pattern FOLLOW = words("(?:ид[её]м |идите |бегом )?за мной|ко мне|follow(?: me)?|on me|to me|za mno[yij]");

	private static Pattern words(String all)
	{
		return Pattern.compile(ALL + all + END, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	}

	static Word word(String text)
	{
		final String line = text == null ? "" : text.strip();
		return GATHER.matcher(line).matches() ? Word.GATHER : STRIKE.matcher(line).matches() ? Word.STRIKE : FOLLOW.matcher(line).matches() ? Word.FOLLOW : PhantomRetreatModel.word(line) == PhantomRetreatModel.Word.RUN ? Word.BACK : Word.NONE;
	}

	/** Ждут у лагеря его слова: волна сама не выходит. */
	static boolean holds(Word word, long age)
	{
		return ((word == Word.GATHER) || (word == Word.BACK)) && (age < HOLD);
	}

	/** Он послал вперёд или ведёт сам: без него не отходят. */
	static boolean obeys(Word word, long age)
	{
		return (word == Word.FOLLOW) || ((word == Word.STRIKE) && (age < OBEY));
	}

	/** Кого из командиров бьёт сам живой глава, того бьют и все. */
	static Aim led(Collection<Commander> alive, int total, int chosen, boolean finishing)
	{
		return alive.stream().noneMatch(one -> one.id() == chosen) ? null : new Aim(chosen, finishing || (alive.size() < total), false);
	}

	// ---------- Командиры ----------

	/**
	 * На всех командиров десять минут с первого убитого, а сами они почти не лечатся. Поэтому сперва сбивают здоровье всем по очереди, попутно выламывая ворота, и добивают, как только на остальных хватит времени.
	 * Первым — того, кто за своими воротами: пока их ломают, лечиться ещё некому.
	 * @param total сколько командиров в форте: живых меньше — время уже идёт
	 * @param current кого били
	 * @param regrouped перед добиванием уже собирались: второй раз ждать незачем
	 * @param rest сколько секунд уйдёт на остальных, когда этот падёт ({@link #rest})
	 */
	static Aim aim(Collection<Commander> alive, int total, int current, boolean finishing, boolean regrouped, Collection<Man> men, long rest)
	{
		if (alive.isEmpty())
		{
			return new Aim(0, false, false);
		}
		final Commander now = alive.stream().filter(one -> one.id() == current).findFirst().orElse(null);
		if (alive.size() < total)
		{
			return new Aim(next(alive, current).id(), true, false);
		}
		if ((now != null) && (rest <= (finishing ? RESET : SAFE)))
		{
			return new Aim(current, true, false);
		}
		// Урона мало и расчёт не сходится, но всех уже сбили: лучше не станет.
		if (alive.stream().allMatch(one -> one.health() <= RAISED) && (finishing || (now == null) || (now.health() <= LOW)))
		{
			if (!finishing && !regrouped && (share(men) < STRONG))
			{
				return new Aim(current, false, true);
			}
			return new Aim(next(alive, current).id(), true, false);
		}
		if ((now != null) && (now.health() > LOW))
		{
			return new Aim(current, false, false);
		}
		return new Aim(alive.stream().filter(one -> one.health() > RAISED).min(Comparator.comparing((Commander one) -> !one.shut()).thenComparingDouble(Commander::distance)).orElse(next(alive, current)).id(), false, false);
	}

	/** Начатого не бросают, потом ближний: десять минут уходят на дорогу не меньше, чем на бой. */
	private static Commander next(Collection<Commander> alive, int current)
	{
		return alive.stream().min(Comparator.comparing((Commander one) -> one.id() != current).thenComparingDouble(Commander::distance)).orElseThrow();
	}

	/**
	 * Сколько секунд уйдёт на остальных командиров.
	 * @param health их здоровье
	 * @param damage сколько войско снимает с командира в секунду; 0 — ещё не мерили
	 * @param tour путь через них всех по прямой ({@link #tour})
	 */
	static long rest(double health, double damage, double tour)
	{
		return damage <= 0 ? Long.MAX_VALUE : (long) ((health / damage) + (tour * ROAD));
	}

	/** Путь от одного к другим, всякий раз к ближнему. */
	static double tour(double x, double y, Collection<double[]> spots)
	{
		final List<double[]> left = new ArrayList<>(spots);
		double atX = x;
		double atY = y;
		double tour = 0;
		while (!left.isEmpty())
		{
			final double fromX = atX;
			final double fromY = atY;
			final double[] near = left.stream().min(Comparator.comparingDouble(spot -> Math.hypot(spot[0] - fromX, spot[1] - fromY))).orElseThrow();
			left.remove(near);
			tour += Math.hypot(near[0] - fromX, near[1] - fromY);
			atX = near[0];
			atY = near[1];
		}
		return tour;
	}

	/** Урон по командирам в секунду, пока их бьют: дорога и ворота не в счёт. */
	static final class Pace
	{
		private static final long PAUSE = 5000;
		private static final int SURE = 20;
		private static final double FADE = 0.05;

		private long _struckAt;
		private int _seconds;
		private double _rate;

		/** Раз в секунду. */
		void add(double damage, long now)
		{
			if (damage > 0)
			{
				_struckAt = now;
			}
			if ((_struckAt != 0) && ((now - _struckAt) <= PAUSE))
			{
				_seconds++;
				_rate += (damage - _rate) * Math.max(FADE, 1.0 / _seconds);
			}
		}

		/** @return 0 — мерили слишком мало */
		double rate()
		{
			return _seconds < SURE ? 0 : _rate;
		}
	}

	// ---------- Строй ----------

	/** Идут вместе: танк и ближний бой чуть впереди, остальные за ними. Вырвался вперёд — подожди. */
	static boolean waits(Man me, Collection<Man> men)
	{
		if (me.left() < 0)
		{
			return false;
		}
		final List<Man> line = men.stream().filter(man -> man.alive() && man.out() && (man.left() >= 0)).sorted(Comparator.comparingInt(Man::left)).toList();
		if (line.size() < 3)
		{
			return false;
		}
		final List<Man> near = line.stream().filter(man -> man.left() <= (line.get(0).left() + TAIL)).toList();
		final int middle = near.get(near.size() / 2).left();
		if (me.arm() == Arm.TANK)
		{
			return me.left() < (middle - LEAD_TANK);
		}
		if (me.arm() == Arm.MELEE)
		{
			return me.left() < (middle - LEAD_MELEE);
		}
		final List<Man> point = near.stream().filter(man -> (man.arm() == Arm.TANK) || (man.arm() == Arm.MELEE)).toList();
		return me.left() < (point.isEmpty() ? middle - LEAD_ALONE : point.get(Math.min(1, point.size() - 1)).left() + BEHIND);
	}

	/** Дошёл ли до места: до командира или до крыши, а не просто идёт к ним через форт. */
	static boolean place(int left)
	{
		return (left >= 0) && (left <= PLACE);
	}

	/**
	 * Общая цель пачки среди стражи: кого начали, того добивают; потом тот, кто бьёт лекаря или мага, потом их лекарь, потом раненый и ближний.
	 * @param reach спящего стражника трогают с этого расстояния: он стоит на пути или у командира
	 * @param finishing десять минут пошли, и цель рядом: спящих не будят, пару драчунов терпят
	 * @return 0 — стража не мешает
	 */
	static int prey(Collection<Threat> threats, int current, int reach, boolean finishing)
	{
		final List<Threat> fit = threats.stream().filter(one -> !one.heavy() && (one.distance() <= (one.fights() ? Math.max(reach, FIGHTING) : finishing ? 0 : reach))).toList();
		if (finishing && (fit.size() <= BEARABLE))
		{
			return 0;
		}
		return fit.stream().min(Comparator.comparing((Threat one) -> one.id() != current).thenComparing(one -> !one.soft()).thenComparing(one -> !one.healer()).thenComparing(one -> !one.fights()).thenComparingDouble(Threat::health).thenComparingDouble(Threat::distance)).map(Threat::id).orElse(0);
	}

	/**
	 * Чистить ли ещё крышу, прежде чем нести туда флаг: ставят его три минуты, и под ударами не поставить.
	 * @param heavy командир повстанцев жив: под его ударами флаг не поставить, поэтому его бьют, пока позволяет время
	 * @param spent сколько уже чистят, мс
	 * @param left сколько до конца боя, мс
	 */
	static boolean roof(int guards, boolean heavy, long spent, long left)
	{
		return (left > LAST) && (heavy || ((guards > BEARABLE) && (spent < ROOF)));
	}

	/** Войско впереди столько никого не бьёт — что-то не так: дорогу и цель выбирают заново. */
	static final long IDLE = 120000;
	/** А это время после того идут без строя: ждать друг друга и было ошибкой. */
	static final long LOOSE = 60000;

	static boolean idles(int ahead, boolean ordered, long quiet)
	{
		return (ahead > 0) && !ordered && (quiet >= IDLE);
	}

	// ---------- Пачки ----------

	/** Полные пачки, лекари и танки — поровну в каждой: иначе первая забрала бы двоих, а последней не осталось бы никого. Глава — в первой. */
	static List<List<Integer>> packs(Collection<Man> men, int head)
	{
		final int count = (men.size() + PACK - 1) / PACK;
		final List<List<Integer>> packs = new ArrayList<>();
		for (int i = 0; i < count; i++)
		{
			packs.add(new ArrayList<>());
		}
		final List<Man> line = new ArrayList<>(men);
		line.sort(Comparator.comparing((Man man) -> man.id() != head).thenComparing(Man::arm, Comparator.comparingInt(PhantomFortTactics::seat)).thenComparingInt(Man::id));
		int next = 0;
		for (Man man : line)
		{
			packs.get(next % count).add(man.id());
			next++;
		}
		return packs;
	}

	/**
	 * Кого добрать, чтобы вышло войско, как у живого клана: до трёх танков, по лекарю на пачку и один сверх того, по бафферу на пачку, остальные — воины и маги с лучниками поровну.
	 * @param have кто уже есть
	 */
	static Map<Arm, Integer> lacks(Map<Arm, Integer> have, int size)
	{
		final int packs = ((size + PACK) - 1) / PACK;
		final Map<Arm, Integer> want = Map.of(Arm.TANK, Math.min(3, packs), Arm.HEALER, packs + 1, Arm.SUPPORT, packs);
		final Map<Arm, Integer> now = new EnumMap<>(Arm.class);
		now.putAll(have);
		final Map<Arm, Integer> lacks = new EnumMap<>(Arm.class);
		for (int i = have.values().stream().mapToInt(Integer::intValue).sum(); i < size; i++)
		{
			final Arm arm = List.of(Arm.TANK, Arm.HEALER, Arm.SUPPORT).stream().filter(one -> now.getOrDefault(one, 0) < want.get(one)).findFirst().orElse(now.getOrDefault(Arm.MELEE, 0) <= now.getOrDefault(Arm.RANGED, 0) ? Arm.MELEE : Arm.RANGED);
			now.merge(arm, 1, Integer::sum);
			lacks.merge(arm, 1, Integer::sum);
		}
		return lacks;
	}

	private static int seat(Arm arm)
	{
		return switch (arm)
		{
			case HEALER -> 0;
			case TANK -> 1;
			case SUPPORT -> 2;
			case MELEE -> 3;
			case RANGED -> 4;
		};
	}

	// ---------- Замер ----------

	/**
	 * @param all сколько секунд уйдёт на всех командиров
	 * @param last сколько — на то, чтобы добить сбитых подряд
	 */
	record Need(long all, long last)
	{
		boolean enough()
		{
			// Часа на весь бой тогда хватит и подавно.
			return last <= RESET;
		}
	}

	/**
	 * Хватило бы стольких бойцов. Считается по замеру другого войска, поэтому приблизительно: меньше людей — больше и смертей.
	 * @param damage урон по командирам в секунду на одного бойца, пока их бьют
	 * @param health здоровье всех командиров
	 * @param road сколько секунд войско шло и чистило стражу, а командиров не било
	 */
	static Need need(int fighters, double damage, double health, long road)
	{
		if ((fighters <= 0) || (damage <= 0))
		{
			return new Need(Long.MAX_VALUE, Long.MAX_VALUE);
		}
		final double second = damage * fighters;
		return new Need((long) (health / second) + road, (long) ((health * RAISED) / second) + (road / 2));
	}
}
