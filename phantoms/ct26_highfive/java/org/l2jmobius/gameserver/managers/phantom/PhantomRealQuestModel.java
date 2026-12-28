// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntFunction;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Правила настоящих квестов без сервера (docs/PHANTOMS.md, раздел 4.252): данные из {@code data/L2HubHunterQuests.xml}, какую ссылку жать, какой сейчас шаг, когда отложить.
 * Этим же классом генератор {@code tools/hunter_quests.py} проверяет каждый квест до награды.
 */
final class PhantomRealQuestModel
{
	/** Квест берёт пешка не старше его уровня на столько: дальше у неё свои дела. */
	static final int LEVELS = 4;
	private static final int GIFT_LEVELS = 8;
	/** Меньше стольких мобов вокруг — не место для охоты. */
	private static final int MOBS = 3;
	/** Места по уровню квеста нет — годится и ниже на столько: пешка этого уровня его ещё не переросла, опыт идёт. */
	private static final int BELOW = 3;
	private static final int MIN_RADIUS = 600;
	/** Другой этаж. */
	private static final int FLOOR = 700;

	/**
	 * Шаг квеста: поговорить с {@code npc} или, когда его нет, бить {@code mobs}.
	 * @param at состояние перед шагом ({@link #at})
	 * @param items у разговора — вся добыча, с которой доказан {@code clear}; у охоты — что собирает, {@code count} — сколько всего нужно; 0 — шаг кончится сам, когда квест сдвинется
	 * @param clear доказано генератором: на этом шаге у этих предметов один исход, у кого из людей квеста ни спроси. Не доказано — за хозяина героя не решает никто
	 * @param pays сколько аден попросят, {@code gives} — какую вещь не из квестовых заберут; 0 — ничего
	 */
	record Step(String at, int npc, List<Integer> mobs, List<Integer> items, int count, boolean clear, int pays, int gives)
	{
		Step(String at, int npc, List<Integer> mobs, List<Integer> items, int count)
		{
			this(at, npc, mobs, items, count, false, 0, 0);
		}

	}

	/**
	 * Квест ради пета.
	 * @param needs что он заберёт, {@code shop} — кто это продаёт рядом
	 * @param ticket билет за квест, {@code pet} — кого за него дают, {@code change} — строка обмена у менеджера петов
	 * @param mage магам и лекарям; иначе тем, кто бьёт оружием
	 */
	record Gift(int needs, int shop, int ticket, int pet, String change, boolean mage)
	{
	}

	/**
	 * @param name название, как в журнале заданий
	 * @param top старше этого уровня скрипт квест не даёт; 0 — даёт любому
	 * @param once сдаётся один раз
	 * @param who базовые классы, которым он доступен
	 * @param leg самый длинный переход между NPC по прямой
	 * @param picks страница → что на ней жать, когда первая ссылка не та
	 * @param exits события, которые бросают квест
	 * @param costly события, которые забирают вещи или адену: из тупика их не пробуют
	 * @param gift {@code null} — обычный квест
	 */
	record Quest(int id, String script, String name, int level, int top, boolean once, Set<Integer> who, int leg, List<Step> steps, Map<String, String> picks, Set<String> exits, Set<String> costly, Gift gift)
	{
		int start()
		{
			return steps.get(0).npc();
		}

		/** @return одни разговоры, бить никого не надо */
		boolean talks()
		{
			return steps.stream().allMatch(step -> step.npc() > 0);
		}

		Set<Integer> mobs()
		{
			final Set<Integer> mobs = new TreeSet<>();
			steps.forEach(step -> mobs.addAll(step.mobs()));
			return mobs;
		}

		/** До какого уровня за него браться: ради пета не поздно и позже. */
		int until()
		{
			return level + (gift == null ? LEVELS : GIFT_LEVELS);
		}

		boolean suits(int level, int baseClass)
		{
			return (level >= this.level) && (level <= until()) && ((top == 0) || (level <= top)) && who.contains(baseClass);
		}
	}

	private PhantomRealQuestModel()
	{
	}

	// ---------- Данные ----------

	/** @return квесты по номеру */
	static Map<Integer, Quest> read(File file) throws Exception
	{
		final Map<Integer, Quest> quests = new TreeMap<>();
		final NodeList nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("quest");
		for (int i = 0; i < nodes.getLength(); i++)
		{
			final Element e = (Element) nodes.item(i);
			final List<Step> steps = new ArrayList<>();
			final NodeList rows = e.getElementsByTagName("step");
			for (int j = 0; j < rows.getLength(); j++)
			{
				final Element row = (Element) rows.item(j);
				steps.add(new Step(row.getAttribute("at"), number(row, "npc"), List.copyOf(ids(row.getAttribute("mobs"))), List.copyOf(ids(row.getAttribute("items"))), number(row, "count"), number(row, "clear") > 0, number(row, "pays"), number(row, "gives")));
			}
			final Map<String, String> picks = new HashMap<>();
			final NodeList pages = e.getElementsByTagName("pick");
			for (int j = 0; j < pages.getLength(); j++)
			{
				final Element page = (Element) pages.item(j);
				picks.put(page.getAttribute("page"), page.getAttribute("event"));
			}
			final Quest quest = new Quest(number(e, "id"), e.getAttribute("script"), e.getAttribute("name"), number(e, "level"), number(e, "top"), "true".equals(e.getAttribute("once")), Set.copyOf(ids(e.getAttribute("who"))), number(e, "leg"), List.copyOf(steps), Map.copyOf(picks), words(e.getAttribute("exits")), words(e.getAttribute("costly")),
				!e.hasAttribute("ticket") ? null : new Gift(number(e, "needs"), number(e, "shop"), number(e, "ticket"), number(e, "pet"), e.getAttribute("change"), "mage".equals(e.getAttribute("for"))));
			if (steps.isEmpty() || (steps.get(0).npc() == 0) || quest.who().isEmpty())
			{
				throw new IllegalArgumentException("quest " + quest.id() + " has no start");
			}
			quests.put(quest.id(), quest);
		}
		return Collections.unmodifiableMap(quests);
	}

	private static int number(Element element, String name)
	{
		final String value = element.getAttribute(name);
		return value.isEmpty() ? 0 : Integer.parseInt(value);
	}

	private static Collection<Integer> ids(String list)
	{
		return list.isBlank() ? List.of() : Arrays.stream(list.split(",")).map(String::strip).map(Integer::valueOf).toList();
	}

	private static Set<String> words(String list)
	{
		return list.isBlank() ? Set.of() : Set.of(list.strip().split("\\s*;\\s*"));
	}

	// ---------- Где охотиться ----------

	/**
	 * Место охоты: уровни мобов, вход и радиус.
	 * @param town чей это город: туда отсюда возвращает свиток
	 */
	record Place(String name, int min, int max, int x, int y, int z, int radius, int town)
	{
	}

	/** Точка, где стоит моб. */
	record Point(int x, int y, int z)
	{
	}

	/**
	 * Где квест можно сделать, не бросая обычной охоты и не уезжая через полмира: у каждого шага с мобами есть место по силам пешке (нет — чуть ниже уровня квеста, на {@value #BELOW}), в нём — хотя бы {@value #MOBS} моба шага, а свиток возвращает
	 * оттуда в город того NPC, к которому потом идти.
	 * @param spawns где стоит моб этого номера
	 * @param towns в каком городе живёт NPC
	 * @return места по шагам, у разговора — пусто; пустой список — хоть один шаг негде сделать, такой квест не предлагать
	 */
	static List<Set<Place>> places(Quest quest, List<Place> spots, IntFunction<List<Point>> spawns, IntUnaryOperator towns)
	{
		final List<Set<Place>> all = new ArrayList<>();
		for (int i = 0; i < quest.steps().size(); i++)
		{
			final Step step = quest.steps().get(i);
			final Set<Place> places = new LinkedHashSet<>();
			all.add(places);
			if (step.npc() > 0)
			{
				continue;
			}
			final int town = towns.applyAsInt(turnIn(quest, i));
			final List<Point> points = new ArrayList<>();
			step.mobs().forEach(mob -> points.addAll(spawns.apply(mob)));
			for (int below = 0; places.isEmpty() && (below <= BELOW); below += BELOW)
			{
				for (Place spot : spots)
				{
					if ((spot.town() != town) || (spot.min() > quest.until()) || (spot.max() < (quest.level() - below)))
					{
						continue;
					}
					final int radius = Math.max(MIN_RADIUS, spot.radius());
					if (points.stream().filter(point -> (Math.hypot(point.x() - spot.x(), point.y() - spot.y()) <= radius) && (Math.abs(point.z() - spot.z()) <= FLOOR)).count() >= MOBS)
					{
						places.add(spot);
					}
				}
			}
			if (places.isEmpty())
			{
				return List.of();
			}
		}
		return all;
	}

	/** @return к кому после этой охоты */
	static int turnIn(Quest quest, int hunt)
	{
		return quest.steps().get(turnStep(quest, hunt)).npc();
	}

	/** @return каким разговором кончается эта охота */
	static int turnStep(Quest quest, int hunt)
	{
		for (int i = hunt; i < quest.steps().size(); i++)
		{
			if (quest.steps().get(i).npc() > 0)
			{
				return i;
			}
		}
		return 0;
	}

	// ---------- Какой шаг ----------

	/** Состояние квеста словом: шаг, память и какие его предметы в сумке (без числа). */
	static String at(int cond, int memo, Collection<Integer> items)
	{
		final StringBuilder sb = new StringBuilder().append(cond).append('/').append(memo);
		new TreeSet<>(items).forEach(id -> sb.append(' ').append(id));
		return sb.toString();
	}

	/**
	 * Шаг по настоящему состоянию, а не по памяти пешки: перезапуск и обрыв его не сбивают.
	 * @param at {@link #at} сейчас
	 * @param counts сколько чего в сумке
	 * @return номер шага; -1 — такого состояния на своей дороге не знает
	 */
	static int step(Quest quest, String at, IntToLongFunction counts)
	{
		final String[] now = at.split(" ");
		final Set<String> held = new HashSet<>(Arrays.asList(now).subList(1, now.length));
		int best = -1;
		int most = -1;
		// Первый шаг — взять: сюда попадает только начатый квест.
		for (int i = 1; i < quest.steps().size(); i++)
		{
			final String[] step = quest.steps().get(i).at().split(" ");
			final List<String> items = Arrays.asList(step).subList(1, step.length);
			// Порядок обхода у пешки свой, поэтому лишний предмет не мешает: берём шаг, где совпало больше.
			if (step[0].equals(now[0]) && held.containsAll(items) && (items.size() > most))
			{
				best = i;
				most = items.size();
			}
		}
		// Сдавать рано, пока не набрал всё, что по дороге идёт раньше.
		int index = best;
		for (int i = best - 1; (i > 0) && quest.steps().get(i).at().split(" ")[0].equals(now[0]); i--)
		{
			index = (quest.steps().get(i).count() == 0) || enough(quest.steps().get(i), counts) ? index : i;
		}
		// Набрал с запасом, пока бил другое: эту охоту пропустить.
		while ((index > 0) && (index < (quest.steps().size() - 1)) && (quest.steps().get(index).count() > 0) && enough(quest.steps().get(index), counts))
		{
			index++;
		}
		return index;
	}

	/**
	 * Можно ли говорить за хозяина героя: исход доказан, а сумка расходится с проверенной только добычей, с которой его доказывали в любом наборе ({@link Step#items}): редкий трофей мог и не выпасть. С другими предметами он пришёл не той дорогой, что проверена.
	 * @param at {@link #at} сейчас
	 */
	static boolean proven(Quest quest, int index, String at)
	{
		final Step step = quest.steps().get(index);
		final List<String> now = Arrays.asList(at.split(" "));
		final List<String> known = Arrays.asList(step.at().split(" "));
		final Set<String> differ = new HashSet<>(now);
		differ.removeAll(known);
		known.stream().filter(item -> !now.contains(item)).forEach(differ::add);
		step.items().stream().map(String::valueOf).forEach(differ::remove);
		return step.clear() && ((index == 0) || differ.isEmpty());
	}

	private static boolean enough(Step hunt, IntToLongFunction counts)
	{
		return hunt.items().stream().mapToLong(counts::applyAsLong).sum() >= hunt.count();
	}

	// ---------- Кому и когда ----------

	/** Каждый пятый квестов не любит. По имени, а не броском: сегодня он такой же, как вчера. */
	static boolean likes(String name)
	{
		return Math.floorMod(name.toLowerCase().hashCode() * 31, 5) != 0;
	}

	/**
	 * Квесты-симуляция платят по ступеням уровней. Сдал настоящий — ступень оплачена: второй раз за неё не платить.
	 * @param level на каком уровне сдал
	 * @param steps ступени по возрастанию
	 * @return оплаченная ступень; 0 — с 20-го условные остаются как были
	 */
	static int paidStep(int level, int[] steps)
	{
		for (int step : steps)
		{
			if (step >= level)
			{
				return step < 20 ? step : 0;
			}
		}
		return 0;
	}

	/** Отложенные квесты пешки: до какого времени и сколько раз не нашлось дороги. В базе — строкой «номер:время:раз;…». */
	static final class Later
	{
		static final long DAY = 24 * 3600000L;
		private static final int TIMES = 2;
		private final Map<Integer, long[]> _quests = new TreeMap<>();

		Later(String saved)
		{
			for (String row : saved.split(";"))
			{
				final String[] parts = row.split(":");
				if (parts.length == 3)
				{
					try
					{
						_quests.put(Integer.valueOf(parts[0]), new long[]
						{
							Long.parseLong(parts[1]),
							Long.parseLong(parts[2])
						});
					}
					catch (NumberFormatException e)
					{
						// Чужая запись: квест просто попробует ещё раз.
					}
				}
			}
		}

		boolean waits(int quest, long now)
		{
			final long[] row = _quests.get(quest);
			return (row != null) && ((row[1] >= TIMES) || ((now < row[0]) && (row[0] <= (now + DAY))));
		}

		/**
		 * @param hopeless дороги к NPC нет. Остальное — застрял, не нашёл мобов, помешали — завтра может и выйти
		 * @return дороги нет второй раз: больше не браться
		 */
		boolean put(int quest, boolean hopeless, long now)
		{
			final long[] row = _quests.computeIfAbsent(quest, id -> new long[2]);
			row[0] = now + DAY;
			row[1] += hopeless ? 1 : 0;
			return row[1] >= TIMES;
		}

		@Override
		public String toString()
		{
			final StringBuilder sb = new StringBuilder();
			_quests.forEach((quest, row) -> sb.append(sb.isEmpty() ? "" : ";").append(quest).append(':').append(row[0]).append(':').append(row[1]));
			return sb.toString();
		}
	}

	/**
	 * Настоящий застой: столько занимается квестом, а тот не сдвинулся и добычи не прибавилось. Город, бой с игроком, пати и сон не в счёт — часы стоят.
	 */
	static final class Stall
	{
		/** Охота на нужном месте. */
		static final long HUNT = 30 * 60000L;
		/** Обход NPC: дольше любой дороги по деревне. */
		static final long TALK = 10 * 60000L;
		/** Между двумя взглядами прошло больше — он занимался другим. */
		private static final long GAP = 30000;
		private String _seen = "";
		private long _spent;
		private long _at;

		/** Отложил: следующая попытка — с чистыми часами. */
		void reset()
		{
			_seen = "";
			_spent = 0;
		}

		/**
		 * @param state состояние и предметы квеста
		 * @param limit сколько терпеть
		 */
		boolean over(String state, long limit, long now)
		{
			if (!state.equals(_seen))
			{
				_seen = state;
				_spent = 0;
			}
			else if ((now > _at) && ((now - _at) <= GAP))
			{
				_spent += now - _at;
			}
			_at = now;
			return _spent >= limit;
		}
	}

	// ---------- Разговор ----------

	/**
	 * Какую ссылку жать, пока идёт один разговор. По порядку: что сказано в данных; бросить квест — только если за этим и пришёл; первая, которой ещё не жал.
	 * Страница никуда не привела, а квест не сдвинулся — разговор начинают заново и берут следующую ветку.<br>
	 * За героя хозяина ссылку «бросить квест» не жмут никогда, даже после награды.
	 */
	static final class Dialog
	{
		private final Map<String, String> _picks;
		private final Set<String> _exits;
		private final Set<String> _costly;
		private final boolean _leaves;
		private final boolean _keeps;
		private final Set<String> _dead = new HashSet<>();
		private final Set<String> _seen = new HashSet<>();
		private String _last;
		private boolean _again;

		/** @param leaves пришёл бросить квест */
		Dialog(Quest quest, boolean leaves)
		{
			this(quest, leaves, false);
		}

		/** @param keeps журнал чужой: из него ничего не бросать */
		Dialog(Quest quest, boolean leaves, boolean keeps)
		{
			_keeps = keeps;
			_picks = quest.picks();
			_exits = quest.exits();
			_costly = quest.costly();
			_leaves = leaves;
		}

		/** Разговор сначала. */
		void start()
		{
			_seen.clear();
			_last = null;
		}

		/**
		 * @param page имя страницы; у текста без файла — пусто
		 * @param links события этого квеста по порядку в html
		 * @return что нажать; {@code null} — больше нечего
		 */
		String next(String page, List<String> links)
		{
			String next = null;
			if (_leaves)
			{
				next = links.stream().filter(_exits::contains).findFirst().orElse(null);
			}
			final String pick = _picks.get(page);
			if ((next == null) && (pick != null) && links.contains(pick) && fresh(pick) && !(_keeps && _exits.contains(pick)))
			{
				next = pick;
			}
			for (int i = 0; (i < links.size()) && (next == null); i++)
			{
				final String link = links.get(i);
				if (fresh(link) && !_exits.contains(link) && !(_again && _costly.contains(link)))
				{
					next = link;
				}
			}
			if (next != null)
			{
				_seen.add(next);
				_last = next;
			}
			return next;
		}

		private boolean fresh(String link)
		{
			return !_seen.contains(link) && !_dead.contains(link);
		}

		/**
		 * @param moved квест сдвинулся
		 * @return начать заново другой веткой
		 */
		boolean again(boolean moved)
		{
			if (moved || (_last == null))
			{
				return false;
			}
			_dead.add(_last);
			_again = true;
			return true;
		}
	}
}
