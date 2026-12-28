// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.ScriptManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Dialog;
import org.l2jmobius.gameserver.managers.phantom.PhantomRealQuestModel.Step;
import org.l2jmobius.gameserver.mechanics.script.Quest;
import org.l2jmobius.gameserver.mechanics.script.QuestState;
import org.l2jmobius.gameserver.mechanics.script.State;

/**
 * Проходит настоящий сценарий квеста Mobius от старта до награды и пишет дорогу: кому он доступен, к кому идти, кого бить, какую ссылку жать. Зовёт tools/hunter_quests.py.
 * Аргументы: папка классов, папка scripts датапака, цены вещей («id цена»), места NPC («id x y»), имена квестов. На каждый квест — строка «имя, табуляция, поле=значение…».
 * Случай здесь ненастоящий, поэтому тот же вход всегда даёт тот же вывод.
 */
public final class Explore
{
	/** Базовые классы: у каждой расы воин и маг. */
	private static final int[] CLASSES = { 0, 10, 18, 25, 31, 38, 44, 49, 53, 123, 124 };
	private static final int TOP_LEVEL = 85;
	private static final int ADENA = 57;
	/** С чем приходит: кое-где за вход в квест берут мелочь. */
	private static final long PURSE = 1000;
	/** Столько убийств на одну попытку: реже — квест не для пешки. */
	private static final int KILLS = 600;
	/** Столько разговоров и охот на одну дорогу: больше — сценарий слишком ветвистый. */
	private static final int TRIES = 60000;
	private static final int PAGES = 8;
	private static final Pattern LINK = Pattern.compile("bypass (?:-h )?(?:npc_%objectId%_)?(?:Script|Quest) (\\S+) ([^\"]+)\"");
	private static final Map<Integer, Long> PRICES = new HashMap<>();
	private static final Map<Integer, int[]> PLACES = new HashMap<>();
	/** Столько дороги стоят одного разговора. */
	private static final double WALK = 2000;

	private record Press(String page, String event)
	{
	}

	/** Персонаж на этом месте квеста: таблица квестов, сумка, опыт. */
	private record Mark(Map<String, Map<String, String>> db, Map<Integer, Long> bag, long exp, long sp)
	{
		String key()
		{
			return db + "|" + bag;
		}
	}

	private static Mark EMPTY = new Mark(Map.of(), new TreeMap<>(Map.of(ADENA, PURSE)), 0, 0);

	private record Move(int npc, List<Press> presses, int mob, int item, int count, int kills, Mark from, Mark to)
	{
	}

	/** @param npc у кого стоит */
	private record Node(Mark mark, Node before, Move move, int npc, double cost)
	{
	}

	private static double walk(int from, int to)
	{
		final int[] a = PLACES.get(from);
		final int[] b = PLACES.get(to);
		return (a == null) || (b == null) ? 0 : Math.hypot(a[0] - b[0], a[1] - b[1]);
	}

	private final Quest _quest;
	private final String _source;
	private final int _level;
	private final int _class;
	private final Set<Integer> _own = new TreeSet<>();
	private final Map<String, List<String>> _links = new HashMap<>();
	private Player _player;
	private int _tries;
	final Map<String, Long> exits = new TreeMap<>();
	final Set<String> costly = new TreeSet<>();

	private Explore(Quest quest, String source, int level, int classId)
	{
		_quest = quest;
		_source = source;
		_level = level;
		_class = classId;
		if (quest.getRegisteredItemIds() != null)
		{
			for (int id : quest.getRegisteredItemIds())
			{
				_own.add(id);
			}
		}
		put(EMPTY);
	}

	// ---------- Место в квесте ----------

	private Mark take()
	{
		final Map<String, Map<String, String>> db = new TreeMap<>();
		Quest.DB.forEach((name, vars) -> db.put(name, new TreeMap<>(vars)));
		return new Mark(db, new TreeMap<>(_player.bag), _player.exp, _player.sp);
	}

	private void put(Mark mark)
	{
		Quest.DB.clear();
		mark.db().forEach((name, vars) -> Quest.DB.put(name, new TreeMap<>(vars)));
		_player = new Player(_level, _class);
		_player.bag.putAll(mark.bag());
		_player.exp = mark.exp();
		_player.sp = mark.sp();
		mark.db().forEach((name, vars) ->
		{
			final Quest quest = ScriptManager.getInstance().getScript(name);
			final QuestState state = new QuestState(quest, _player, State.getStateId(vars.getOrDefault("<state>", "Start")));
			vars.forEach((var, value) ->
			{
				if (!var.equals("<state>"))
				{
					state.setInternal(var, value);
				}
			});
		});
	}

	private boolean started(Mark mark)
	{
		return "Started".equals(mark.db().getOrDefault(_quest.getName(), Map.of()).get("<state>"));
	}

	private boolean completed(Mark mark)
	{
		return "Completed".equals(mark.db().getOrDefault(_quest.getName(), Map.of()).get("<state>"));
	}

	/** Состояние словом, как его видит пешка. */
	private String at(Mark mark)
	{
		final Map<String, String> vars = mark.db().getOrDefault(_quest.getName(), Map.of());
		final List<Integer> items = new ArrayList<>(mark.bag().keySet());
		items.retainAll(_own);
		return PhantomRealQuestModel.at(number(vars.get("cond")), number(vars.get("memoState")), items);
	}

	private static int number(String text)
	{
		return (text == null) || text.isEmpty() ? 0 : Integer.parseInt(text);
	}

	/** Чего стоит нажитое с прошлого места: адена, опыт, вещи (цену уже поделили: снаряжение — целиком, остальное — вполовину). Предметы квеста не в счёт. */
	private long worth(Mark from, Mark to)
	{
		long worth = (to.exp() - from.exp()) / 3;
		final Set<Integer> ids = new TreeSet<>(from.bag().keySet());
		ids.addAll(to.bag().keySet());
		for (int id : ids)
		{
			final long count = to.bag().getOrDefault(id, 0L) - from.bag().getOrDefault(id, 0L);
			if (!_own.contains(id))
			{
				// Цены у вещи нет — всё равно подарок.
				final long price = PRICES.getOrDefault(id, 0L);
				worth += id == ADENA ? count : price == 0 ? Long.signum(count) : count * price;
			}
		}
		return worth;
	}

	// ---------- Разговоры ----------

	private List<String> links(String page)
	{
		return _links.computeIfAbsent(page, key ->
		{
			final List<String> links = new ArrayList<>();
			final String html = key.endsWith(".htm") || key.endsWith(".html") ? _quest.getHtm(_player, key) : key;
			final Matcher m = LINK.matcher(html == null ? "" : html);
			while (m.find())
			{
				if (m.group(1).equals(_quest.getName()))
				{
					links.add(m.group(2).strip());
				}
			}
			return links;
		});
	}

	/** Все разговоры с этим NPC отсюда: каждая ветка до последней страницы. */
	private List<Move> talks(Mark from, int npc)
	{
		final List<Move> moves = new ArrayList<>();
		final List<List<String>> open = new ArrayList<>();
		open.add(List.of());
		for (int runs = 0; (runs < 400) && !open.isEmpty(); runs++)
		{
			final List<String> events = open.remove(0);
			_tries++;
			put(from);
			seed(npc);
			final List<Press> presses = new ArrayList<>();
			String page = _quest.onTalk(new Npc(npc), _player);
			for (String event : events)
			{
				final Mark before = take();
				presses.add(new Press(page.endsWith(".htm") || page.endsWith(".html") ? page : "", event));
				page = _quest.onEvent(event, new Npc(npc), _player);
				judge(before, take(), event);
				if (page == null)
				{
					break;
				}
			}
			final List<String> next = (page == null) || (events.size() >= PAGES) ? new ArrayList<>() : new ArrayList<>(links(page));
			next.removeAll(events);
			if (next.isEmpty())
			{
				moves.add(new Move(npc, presses, 0, 0, 0, 0, from, take()));
			}
			new LinkedHashSet<>(next).forEach(event ->
			{
				final List<String> more = new ArrayList<>(events);
				more.add(event);
				open.add(more);
			});
		}
		return moves;
	}

	/** Что делает событие: бросает ли квест и за сколько, забирает ли вещи. */
	private void judge(Mark before, Mark after, String event)
	{
		if (started(before) && !started(after) && !completed(after))
		{
			exits.merge(event, worth(before, after), Math::max);
		}
		if (before.bag().entrySet().stream().anyMatch(item -> after.bag().getOrDefault(item.getKey(), 0L) < item.getValue()))
		{
			costly.add(event);
		}
	}

	private static void seed(long number)
	{
		Quest.RND.setSeed(number * 1000003);
	}

	// ---------- Охота ----------

	/** Бить этого моба: до сдвига квеста, а не сдвинулся — до каждого из порогов по добыче. */
	private List<Move> hunts(Mark from, int mob, Collection<Integer> thresholds)
	{
		final List<Move> moves = new ArrayList<>();
		put(from);
		seed(mob);
		final TreeSet<Integer> left = new TreeSet<>(thresholds);
		_tries += 5;
		for (int i = 1; i <= KILLS; i++)
		{
			_quest.onKill(new Npc(mob), _player, false);
			int item = 0;
			long most = 0;
			for (Map.Entry<Integer, Long> entry : _player.bag.entrySet())
			{
				final long gained = entry.getValue() - from.bag().getOrDefault(entry.getKey(), 0L);
				if (gained > most)
				{
					most = gained;
					item = entry.getKey();
				}
			}
			if (!Quest.DB.equals(from.db()))
			{
				moves.add(new Move(0, List.of(), mob, item, 0, i, from, take()));
				return moves;
			}
			while (!left.isEmpty() && (most >= left.first()))
			{
				moves.add(new Move(0, List.of(), mob, item, (int) (left.first() + from.bag().getOrDefault(item, 0L)), i, from, take()));
				left.remove(left.first());
			}
		}
		return moves;
	}

	/** Числа, с которыми сценарий сравнивает: сколько нужно набрать. */
	private Set<Integer> numbers()
	{
		final Set<Integer> numbers = new TreeSet<>(Set.of(1, 10));
		final Matcher m = Pattern.compile("(?:>=|==|<|>|\\bCOUNT\\w*\\s*=|\\bREQUIRED\\w*\\s*=|\\bNEED\\w*\\s*=)\\s*(\\d{1,3})\\b").matcher(_source);
		while (m.find())
		{
			final int number = Integer.parseInt(m.group(1));
			if ((number > 1) && (number <= 200))
			{
				numbers.add(number);
			}
		}
		return numbers;
	}

	// ---------- Дорога ----------

	/** Дороги от старта до награды, каждая следующая выгоднее. */
	private List<Node> paths(Set<Integer> thresholds, boolean single)
	{
		final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::cost));
		final Set<String> seen = new HashSet<>();
		put(EMPTY);
		open.add(new Node(EMPTY, null, null, 0, 0));
		final List<Node> found = new ArrayList<>();
		Node best = null;
		long value = 0;
		_tries = 0;
		while (!open.isEmpty() && (_tries < TRIES))
		{
			final Node node = open.poll();
			// Обход деревни в любом порядке: важно, у кого стоит. С мобами мест и так много, там порядок один.
			if (!seen.add(node.mark().key() + (_quest.kills.isEmpty() ? node.npc() : "")))
			{
				continue;
			}
			final boolean running = started(node.mark());
			if ((node.move() != null) && !running)
			{
				final long worth = worth(EMPTY, node.mark());
				// Втрое дальше — уже не дорога, а фарм. У повторяемого и каждый лишний шаг должен окупаться хотя бы вполовину против прежних.
				if ((worth > 0) && steady(node) && ((best == null) || ((worth > value) && (node.cost() <= (best.cost() * 3)) && (completed(node.mark()) || (((worth - value) / (node.cost() - best.cost())) >= ((value / best.cost()) / 2))))))
				{
					best = node;
					value = worth;
					found.add(node);
				}
				continue;
			}
			if ((best != null) && (node.cost() > (best.cost() * 3)))
			{
				break;
			}
			final List<Move> moves = new ArrayList<>();
			for (int npc : running ? _quest.talks : _quest.starts)
			{
				moves.addAll(talks(node.mark(), npc));
			}
			// Награду уже дали, а квест открыт: повторяемый. Дальше только закрыть, второй круг — другое дело.
			if (running && (!single || (worth(EMPTY, node.mark()) <= 0)))
			{
				// Каждый предмет набирает один раз, пока квест не сдвинется: иначе повторяемый копил бы без конца.
				final Set<Integer> packs = new HashSet<>();
				for (Node last = node; (last.move() != null) && (last.move().count() > 0); last = last.before())
				{
					packs.add(last.move().item());
				}
				for (int mob : _quest.kills)
				{
					hunts(node.mark(), mob, thresholds).stream().filter(move -> (move.count() == 0) || !packs.contains(move.item())).forEach(moves::add);
				}
			}
			for (Move move : moves)
			{
				if (!move.to().key().equals(node.mark().key()) && (running || started(move.to())))
				{
					final int npc = move.npc() == 0 ? node.npc() : move.npc();
					open.add(new Node(move.to(), node, move, npc, node.cost() + 1 + (walk(node.npc(), npc) / WALK) + (move.kills() / 10.0) + (move.presses().size() / 100.0)));
				}
			}
		}
		return found;
	}

	/** На одной странице — всегда один ответ: иначе пешке не объяснить, что жать. */
	private boolean steady(Node end)
	{
		final Map<String, String> answers = new HashMap<>();
		return moves(end).stream().flatMap(move -> move.presses().stream()).allMatch(press -> press.event().equals(answers.computeIfAbsent(press.page(), page -> press.event())));
	}

	private List<Move> moves(Node end)
	{
		final List<Move> moves = new ArrayList<>();
		for (Node node = end; node.move() != null; node = node.before())
		{
			moves.add(0, node.move());
		}
		return moves;
	}

	/** Кого ещё можно бить вместо этого моба: итог тот же. */
	private Set<Integer> mobs(Move move)
	{
		final Set<Integer> mobs = new TreeSet<>();
		for (int mob : _quest.kills)
		{
			for (Move other : hunts(move.from(), mob, move.count() == 0 ? Set.of() : Set.of((int) (move.count() - move.from().bag().getOrDefault(move.item(), 0L)))))
			{
				if (other.to().db().equals(move.to().db()) && other.to().bag().keySet().equals(move.to().bag().keySet()) && (other.item() == move.item()))
				{
					mobs.add(mob);
				}
			}
		}
		mobs.add(move.mob());
		return mobs;
	}

	/** Где первая ссылка не та, что нужна. */
	private Map<String, String> picks(List<Move> moves, Set<String> leaves)
	{
		final Map<String, String> picks = new TreeMap<>();
		final Map<String, String> plain = new TreeMap<>();
		for (Move move : moves)
		{
			final Set<String> seen = new HashSet<>();
			for (Press press : move.presses())
			{
				put(move.from());
				String first = null;
				for (String link : links(press.page()))
				{
					if ((first == null) && !seen.contains(link) && !leaves.contains(link))
					{
						first = link;
					}
				}
				seen.add(press.event());
				final boolean same = press.event().equals(first);
				if (press.page().isEmpty())
				{
					if (!same)
					{
						throw new IllegalStateException("выбор на странице без имени");
					}
					continue;
				}
				final String was = same ? picks.get(press.page()) : plain.containsKey(press.page()) ? plain.get(press.page()) : picks.get(press.page());
				if ((was != null) && !was.equals(press.event()))
				{
					throw new IllegalStateException("на странице " + press.page() + " в разное время нужны разные ответы");
				}
				(same ? plain : picks).put(press.page(), press.event());
			}
		}
		return picks;
	}

	// ---------- Проверка теми же правилами, что в игре ----------

	/**
	 * @param only бить только этого моба; 0 — любых из шага
	 * @return чем кончилось: награда или на чём встал
	 */
	private static String replay(Quest quest, String source, PhantomRealQuestModel.Quest rules, int level, int classId, int only, long[] worth)
	{
		final Explore run = new Explore(quest, source, level, classId);
		final Mark empty = run.take();
		if (!run.meets(quest, rules, rules.start()) || !run.started(run.take()))
		{
			return "не берётся";
		}
		for (int turn = 0; turn < (rules.steps().size() * 3); turn++)
		{
			final Player player = run._player;
			final int index = PhantomRealQuestModel.step(rules, run.at(run.take()), id -> player.bag.getOrDefault(id, 0L));
			if (index < 0)
			{
				return "незнакомое состояние " + run.at(run.take());
			}
			final Step step = rules.steps().get(index);
			if (step.npc() > 0)
			{
				if (!run.meets(quest, rules, step.npc()))
				{
					return "шаг " + index + " у " + step.npc() + " не сдвинулся";
				}
			}
			else
			{
				final Mark from = run.take();
				seed(step.mobs().get(0));
				for (int i = 0; (i < KILLS) && Quest.DB.equals(from.db()) && ((step.count() == 0) || (step.items().stream().mapToLong(id -> run._player.bag.getOrDefault(id, 0L)).sum() < step.count())); i++)
				{
					quest.onKill(new Npc(step.mobs().contains(only) ? only : step.mobs().get(i % step.mobs().size())), run._player, false);
					worth[1]++;
				}
				if (run.take().key().equals(from.key()))
				{
					return "шаг " + index + ": добычи нет";
				}
			}
			final Mark now = run.take();
			if (!run.started(now))
			{
				worth[0] = run.worth(empty, now);
				return worth[0] > 0 ? "награда" : "брошен";
			}
		}
		return "кружит";
	}

	private boolean meets(Quest quest, PhantomRealQuestModel.Quest rules, int npc)
	{
		seed(npc);
		return PhantomQuestTalk.converse(quest, new Npc(npc), _player, new Dialog(rules, false));
	}

	// ---------- Квест целиком ----------

	private static boolean starts(Quest quest, String source, int level, int classId)
	{
		final Explore run = new Explore(quest, source, level, classId);
		final Mark empty = run.take();
		return quest.starts.stream().anyMatch(npc -> run.talks(empty, npc).stream().anyMatch(move -> run.started(move.to())));
	}

	private static Map<String, String> explore(Quest quest, String source) throws Exception
	{
		int level = 0;
		// Вещь на руках — квест назван поимённо, до какого он уровня, решено.
		for (int i = 1; (i <= (EMPTY.bag().size() > 1 ? 30 : 21)) && (level == 0); i++)
		{
			for (int classId : CLASSES)
			{
				if ((level == 0) && starts(quest, source, i, classId))
				{
					level = i;
				}
			}
		}
		if (level == 0)
		{
			throw new IllegalStateException("не начать ни одной расой до 21-го" + (source.contains("getQuestState(Q") || Pattern.compile("getQuestState\\(\"?Q\\d").matcher(source).find() ? ": нужен другой квест" : ""));
		}
		final Set<Integer> who = new TreeSet<>();
		for (int classId : CLASSES)
		{
			if (starts(quest, source, level, classId))
			{
				who.add(classId);
			}
		}
		int top = 0;
		final int first = who.iterator().next();
		if (!starts(quest, source, TOP_LEVEL, first))
		{
			top = level;
			while (starts(quest, source, top + 1, first))
			{
				top++;
			}
		}

		final Explore run = new Explore(quest, source, level, first);
		List<Node> found = List.of();
		for (int i = 0; (i < 4) && found.isEmpty() && ((i == 0) || !quest.kills.isEmpty()); i++)
		{
			found = run.paths((i % 2) == 0 ? Set.of(1, 10) : run.numbers(), i < 2);
		}
		if (found.isEmpty())
		{
			throw new IllegalStateException(run._tries >= TRIES ? "сценарий слишком ветвистый" : "до награды дороги не нашлось");
		}

		// Выгоднее всех — последняя. Не ведёт по ней правило пешки — берём прежнюю.
		String why = "";
		for (int i = found.size() - 1; i >= 0; i--)
		{
			final Node end = found.get(i);
			final List<Move> moves = run.moves(end);
			final long best = run.worth(EMPTY, end.mark());
			final Set<String> leaves = new TreeSet<>();
			run.exits.forEach((event, worth) ->
			{
				if (worth < (best / 2))
				{
					leaves.add(event);
				}
			});
			final Set<String> costly = new TreeSet<>(run.costly);
			costly.removeAll(leaves);
			final PhantomRealQuestModel.Quest rules;
			try
			{
				rules = new PhantomRealQuestModel.Quest(quest.getId(), quest.getName(), "", level, top, run.completed(end.mark()), Set.copyOf(who), 0, run.steps(moves, who), run.picks(moves, leaves), leaves, costly, null);
			}
			catch (IllegalStateException e)
			{
				why = why.isEmpty() ? e.getMessage() : why;
				continue;
			}
			final Set<Integer> passed = new TreeSet<>();
			String lost = "";
			final long[] worth = new long[2];
			for (int classId : who)
			{
				final String result = replay(quest, source, rules, level, classId, 0, worth);
				if (result.equals("награда") && (worth[0] >= (best / 2)))
				{
					passed.add(classId);
				}
				else if (lost.isEmpty())
				{
					lost = "класс " + classId + ": " + result;
				}
			}
			if (passed.isEmpty())
			{
				why = why.isEmpty() ? "правила не довели до награды: " + lost : why;
				continue;
			}
			return run.row(rules.once() ? rules : widen(quest, source, rules, passed.iterator().next(), moves), passed, lost, moves, end.mark());
		}
		throw new IllegalStateException(why);
	}

	/**
	 * Сдают вперемешку: кто приносит другой трофей за те же деньги или быстрее, тоже годится, а счёт общий. Не пачка, а одна вещь, которая сдвинет квест, — годится каждый, с кого она падает.
	 */
	private static PhantomRealQuestModel.Quest widen(Quest quest, String source, PhantomRealQuestModel.Quest rules, int classId, List<Move> moves)
	{
		final long[] base = new long[2];
		replay(quest, source, rules, rules.level(), classId, 0, base);
		PhantomRealQuestModel.Quest wide = rules;
		for (int i = 1; i < rules.steps().size(); i++)
		{
			final String at = rules.steps().get(i).at();
			final Explore run = new Explore(quest, source, rules.level(), classId);
			final Move hunt = rules.steps().get(i).npc() > 0 ? null : moves.stream().filter(move -> (move.mob() > 0) && run.at(move.from()).equals(at)).findFirst().orElse(null);
			for (int mob : hunt == null ? List.<Integer> of() : new TreeSet<>(quest.kills))
			{
				final Step step = wide.steps().get(i);
				final Set<Integer> items = new TreeSet<>(step.items());
				if (step.count() > 0)
				{
					// Чем этот моб делится на том же месте квеста: до второго разговора добычи может и не быть.
					run.hunts(hunt.from(), mob, Set.of(1)).stream().map(Move::item).filter(run._own::contains).forEach(items::add);
				}
				final Set<Integer> mobs = new TreeSet<>(step.mobs());
				if (!mobs.add(mob) && (items.size() == step.items().size()))
				{
					continue;
				}
				final List<Step> steps = new ArrayList<>(wide.steps());
				steps.set(i, new Step(step.at(), 0, List.copyOf(mobs), List.copyOf(items), step.count()));
				if ((step.count() == 0) && ((i + 1) < steps.size()))
				{
					// Квест сдвинулся, а попутные трофеи у каждого моба свои: в состоянии следующего шага остаётся общее.
					final Step next = steps.get(i + 1);
					run.put(hunt.from());
					seed(mob);
					for (int kill = 0; (kill < KILLS) && Quest.DB.equals(hunt.from().db()); kill++)
					{
						quest.onKill(new Npc(mob), run._player, false);
					}
					final List<String> now = List.of(run.at(run.take()).split(" "));
					final List<String> then = new ArrayList<>(List.of(next.at().split(" ")));
					if (now.get(0).equals(then.get(0)))
					{
						then.retainAll(now);
						steps.set(i + 1, new Step(String.join(" ", then), next.npc(), next.mobs(), next.items(), next.count(), next.clear(), next.pays(), next.gives()));
					}
				}
				final PhantomRealQuestModel.Quest more = new PhantomRealQuestModel.Quest(rules.id(), rules.script(), "", rules.level(), rules.top(), false, rules.who(), 0, steps, rules.picks(), rules.exits(), rules.costly(), null);
				final long[] worth = new long[2];
				final boolean pays = replay(quest, source, more, rules.level(), classId, mob, worth).equals("награда");
				if (pays && replay(quest, source, more, rules.level(), classId, 0, new long[2]).equals("награда") && ((worth[0] >= ((base[0] * 4) / 5)) || ((worth[0] >= (base[0] / 3)) && ((worth[0] * base[1]) >= (base[0] * worth[1])))))
				{
					wide = more;
				}
			}
		}
		return wide;
	}

	// ---------- Один ли исход: для героя, у которого есть хозяин ----------

	/** Чем может кончиться разговор: только места, где что-то изменилось. {@code null} — всех веток не обойти или на странице есть чужая ссылка. */
	private List<Mark> ends(Mark from, int npc, Set<String> quits)
	{
		final Map<String, Mark> ends = new LinkedHashMap<>();
		final Set<String> seen = new HashSet<>();
		final List<List<String>> open = new ArrayList<>();
		open.add(List.of());
		for (int runs = 0; !open.isEmpty(); runs++)
		{
			if (runs > 400)
			{
				return null;
			}
			final List<String> events = open.remove(0);
			put(from);
			seed(npc);
			String page = _quest.onTalk(new Npc(npc), _player);
			for (String event : events)
			{
				page = page == null ? null : _quest.onEvent(event, new Npc(npc), _player);
			}
			final Mark now = take();
			if (!seen.add(now.key() + now.exp() + "|" + now.sp() + "|" + page))
			{
				continue;
			}
			if (!now.key().equals(from.key()) || (now.exp() != from.exp()) || (now.sp() != from.sp()))
			{
				ends.put(now.key() + now.exp() + "|" + now.sp(), now);
			}
			if (page == null)
			{
				continue;
			}
			final boolean file = page.endsWith(".htm") || page.endsWith(".html");
			final String html = file ? _quest.getHtm(_player, page) : page;
			if ((html == null) || ((html.length() - html.replace("bypass", "").length()) != (links(page).size() * "bypass".length())))
			{
				return null;
			}
			for (String event : new LinkedHashSet<>(links(page)))
			{
				if (!quits.contains(event))
				{
					final List<String> more = new ArrayList<>(events);
					more.add(event);
					open.add(more);
				}
			}
		}
		return List.copyOf(ends.values());
	}

	private boolean lost(Mark from, Mark to, int item)
	{
		return to.bag().getOrDefault(item, 0L) < from.bag().getOrDefault(item, 0L);
	}

	/** Что-то дали: опыт, адену или вещь не из квестовых. */
	private boolean gains(Mark from, Mark to)
	{
		return (to.exp() > from.exp()) || (to.sp() > from.sp()) || to.bag().entrySet().stream().anyMatch(item -> !_own.contains(item.getKey()) && (item.getValue() > from.bag().getOrDefault(item.getKey(), 0L)));
	}

	/** Сколько чего могло накопиться у хозяина: все числа сценария, одна штука и столько, что хватит на всё. */
	private Set<Integer> piles()
	{
		final Set<Integer> piles = new TreeSet<>(numbers());
		final Matcher m = Pattern.compile("\\bint \\w+ = (\\d{1,3});").matcher(_source);
		while (m.find())
		{
			piles.add(Math.max(1, Integer.parseInt(m.group(1))));
		}
		piles.add(100000);
		return piles;
	}

	/**
	 * Разговор за хозяина ничего не решает: сколько бы трофеев он ни скопил, у этого NPC исход один, а другие люди квеста этих же предметов не берут и ничего за них не дают. От обратного: любое сомнение — «нет».
	 * Бросить квест и не получить ничего — не исход: этого герой не делает никогда.
	 */
	private boolean clear(Move move, Set<Integer> who, Set<Integer> loot)
	{
		final Set<String> quits = new TreeSet<>();
		exits.forEach((event, worth) ->
		{
			if (worth <= 0)
			{
				quits.add(event);
			}
		});
		for (int mob : started(move.from()) ? _quest.kills : List.<Integer> of())
		{
			// Всё, что с него падает, и редкое тоже: бьём, пока квест не сдвинулся.
			put(move.from());
			seed(mob);
			for (int kill = 0; (kill < KILLS) && Quest.DB.equals(move.from().db()); kill++)
			{
				_quest.onKill(new Npc(mob), _player, false);
			}
			_player.bag.forEach((item, count) ->
			{
				if ((item != ADENA) && (count > move.from().bag().getOrDefault(item, 0L)))
				{
					loot.add(item);
				}
			});
		}
		// Не все сценарии называют свои трофеи: смотрим, что падает и что принёс, а не список.
		move.from().bag().entrySet().stream().filter(item -> (item.getKey() != ADENA) && (item.getValue() > 1)).map(Map.Entry::getKey).forEach(loot::add);
		final Set<Integer> people = new TreeSet<>(_quest.talks);
		people.addAll(_quest.starts);
		for (int classId : who)
		{
			for (int level : new int[] { _level, 85 })
			{
				final Explore run = new Explore(_quest, _source, level, classId);
				for (int pile : loot.isEmpty() ? Set.of(0) : piles())
				{
					// Та добыча, с которой пришли (0), вся, что падает на этом месте (1), и каждая поодиночке.
					for (int kind = 0; kind < (loot.isEmpty() ? 1 : loot.size() + 2); kind++)
					{
						final Map<Integer, Long> bag = new TreeMap<>(move.from().bag());
						final int only = kind < 2 ? 0 : List.copyOf(loot).get(kind - 2);
						final boolean all = kind == 1;
						loot.stream().filter(item -> (item == only) || all || ((only == 0) && bag.containsKey(item))).forEach(item -> bag.put(item, (long) pile));
						if (only != 0)
						{
							bag.keySet().removeIf(item -> loot.contains(item) && (item != only));
						}
						final Mark from = new Mark(move.from().db(), bag, move.from().exp(), move.from().sp());
						final List<Mark> here = run.ends(from, move.npc(), quits);
						if ((here == null) || (here.size() > 1))
						{
							return false;
						}
						if (here.isEmpty() && (kind > 0))
						{
							continue; // с такой сумкой здесь ничего не возьмут и не дадут: разговор ничего и не решает
						}
						for (int npc : people)
						{
							final List<Mark> there = npc == move.npc() ? List.of() : run.ends(from, npc, quits);
							if ((there == null) || there.stream().anyMatch(end -> here.isEmpty() || run.gains(from, end) || !run.started(end) || bag.keySet().stream().anyMatch(item -> (item != ADENA) && run.lost(from, end, item) && run.lost(from, here.get(0), item))))
							{
								return false;
							}
						}
					}
				}
			}
		}
		return true;
	}

	/** Чего не из квестовых вещей стало меньше после разговора. */
	private int taken(Move move)
	{
		return move.from().bag().entrySet().stream().filter(item -> (item.getKey() != ADENA) && !_own.contains(item.getKey()) && (move.to().bag().getOrDefault(item.getKey(), 0L) < item.getValue())).mapToInt(Map.Entry::getKey).findFirst().orElse(0);
	}

	private List<Step> steps(List<Move> moves, Set<Integer> who)
	{
		final List<Step> steps = new ArrayList<>();
		for (Move move : moves)
		{
			// С чем доказано: добыча этого места, в любом наборе. Редкий трофей мог и не выпасть.
			final Set<Integer> loot = new TreeSet<>();
			final boolean clear = (move.npc() > 0) && clear(move, who, loot);
			loot.retainAll(_own);
			final Step step = new Step(at(move.from()), move.npc(), move.mob() == 0 ? List.of() : List.copyOf(mobs(move)), clear ? List.copyOf(loot) : move.count() == 0 ? List.of() : List.of(move.item()), move.count(), clear, move.npc() == 0 ? 0 : (int) Math.max(0, move.from().bag().getOrDefault(ADENA, 0L) - move.to().bag().getOrDefault(ADENA, 0L)), move.npc() == 0 ? 0 : taken(move));
			final Step before = steps.isEmpty() ? null : steps.get(steps.size() - 1);
			// Набирал в два приёма — охота одна.
			final boolean same = (before != null) && (before.npc() == 0) && (step.npc() == 0) && before.items().equals(step.items()) && (before.count() > 0) && before.mobs().containsAll(step.mobs());
			if (same)
			{
				steps.remove(before);
			}
			steps.add(!same ? step : new Step(before.at(), 0, before.mobs(), step.items(), step.count()));
		}
		return steps;
	}

	private Map<String, String> row(PhantomRealQuestModel.Quest rules, Set<Integer> passed, String lost, List<Move> moves, Mark last)
	{
		final Map<String, String> out = new LinkedHashMap<>();
		out.put("id", String.valueOf(rules.id()));
		out.put("level", String.valueOf(rules.level()));
		out.put("top", String.valueOf(rules.top()));
		out.put("once", String.valueOf(rules.once()));
		out.put("who", join(passed, ","));
		out.put("lost", lost);
		out.put("exits", join(new TreeSet<>(rules.exits()), ";"));
		out.put("costly", join(new TreeSet<>(rules.costly()), ";"));
		out.put("picks", join(new TreeMap<>(rules.picks()).entrySet().stream().map(pick -> pick.getKey() + ">" + pick.getValue()).toList(), ";"));
		out.put("steps", join(rules.steps().stream().map(step -> step.at() + ":" + step.npc() + ":" + join(step.mobs(), ",") + ":" + join(step.items(), ",") + ":" + step.count() + ":" + (step.clear() ? 1 : 0) + ":" + step.pays() + ":" + step.gives()).toList(), ";"));
		out.put("kills", String.valueOf(moves.stream().mapToInt(Move::kills).sum()));
		out.put("exp", String.valueOf(last.exp()));
		final Map<Integer, Long> bag = new TreeMap<>(last.bag());
		out.put("adena", String.valueOf(bag.getOrDefault(ADENA, 0L) - PURSE));
		bag.remove(ADENA);
		bag.keySet().removeAll(_own);
		out.put("items", join(bag.entrySet().stream().map(item -> item.getKey() + "x" + item.getValue()).toList(), ","));
		return out;
	}

	private static String join(Collection<?> all, String by)
	{
		return String.join(by, all.stream().map(String::valueOf).toList());
	}

	public static void main(String[] args) throws Exception
	{
		final Path classes = Path.of(args[0]);
		final Path scripts = Path.of(args[1]);
		Quest.pages = scripts.resolve("quests");
		for (String line : Files.readAllLines(Path.of(args[2])))
		{
			final String[] row = line.split(" ");
			PRICES.put(Integer.parseInt(row[0]), Long.parseLong(row[1]));
		}
		for (String line : Files.readAllLines(Path.of(args[3])))
		{
			final String[] row = line.split(" ");
			PLACES.put(Integer.parseInt(row[0]), new int[] { Integer.parseInt(row[1]), Integer.parseInt(row[2]) });
		}
		for (Quest quest : List.of((Quest) Class.forName("ai.others.NewbieGuide.NewbieGuide").getConstructor().newInstance(), (Quest) Class.forName("quests.Dummy.Q00057_NewbieShots").getConstructor().newInstance()))
		{
			ScriptManager.SCRIPTS.put(quest.getName(), quest);
		}
		final JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		final StringBuilder out = new StringBuilder();
		for (int i = 4; i < args.length; i++)
		{
			// «Имя+291» — вещь, которую квест заберёт: в стенде она уже в сумке.
			final String[] named = args[i].split("\\+");
			final String name = named[0];
			EMPTY.bag().keySet().retainAll(Set.of(ADENA));
			for (int j = 1; j < named.length; j++)
			{
				EMPTY.bag().put(Integer.parseInt(named[j]), 1L);
			}
			final Path file = scripts.resolve("quests").resolve(name).resolve(name + ".java");
			Map<String, String> result = new LinkedHashMap<>();
			try
			{
				final DiagnosticCollector<JavaFileObject> errors = new DiagnosticCollector<>();
				try (StandardJavaFileManager files = javac.getStandardFileManager(errors, null, java.nio.charset.StandardCharsets.UTF_8))
				{
					if (!javac.getTask(new StringWriter(), files, errors, List.of("-proc:none", "-nowarn", "-encoding", "UTF-8", "-cp", classes.toString(), "-sourcepath", scripts.toString(), "-d", classes.toString()), null, files.getJavaFileObjects(file)).call())
					{
						throw new IllegalStateException("сценарий зовёт то, чего в проверке нет: " + errors.getDiagnostics().get(0).getMessage(null).replaceAll("\\s+", " "));
					}
				}
				final Quest quest = (Quest) Class.forName("quests." + name + "." + name).getConstructor().newInstance();
				ScriptManager.SCRIPTS.put(quest.getName(), quest);
				result = explore(quest, Files.readString(file));
			}
			catch (Throwable e)
			{
				result.clear();
				result.put("refused", e instanceof IllegalStateException ? e.getMessage() : e.toString());
			}
			out.append(name);
			result.forEach((key, value) -> out.append('\t').append(key).append('=').append(value));
			out.append('\n');
		}
		System.out.write(out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
		System.out.flush();
	}
}
