// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;
import java.util.function.Predicate;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.NodeList;

/**
 * Карточки классов (docs/CLASSES.md, раздел 4.251 docs/PHANTOMS.md): таблица «умение — условие» и правила вокруг неё. Классов сервера здесь нет, поэтому проверяется сама по себе.
 * Бой читает {@link PhantomClassCards}.
 */
final class PhantomClassCardModel
{
	/** В файле {@code "*"}: любой удар автобоя, не названный в карточке. */
	static final int ANY = 0;
	/** Настолько быстрее моба — от него можно уходить хоть весь бой; меньше — отход выигрывает шаг-другой, хватит одного. */
	private static final int CLEAR_EDGE = 25;
	/** Заклинание срывается чаще, чем в стольких случаях из ста, — есть свежее, так это не жмёт. */
	private static final int NOTICEABLE = 10;
	/** А с таким срывом не жмёт, даже если свежего нет: посох надёжнее. */
	private static final int HOPELESS = 50;
	/** Просел за пачку ниже — в следующий раз берёт меньше; не ниже второго порога — далась легко, и столько раз подряд. */
	private static final double PACK_HARD = 0.35;
	private static final double PACK_EASY = 0.6;
	private static final int PACKS_EASY = 2;
	/** Заряд стоит своего HP: побитый не заряжается. И не тратит на него бой, если моб почти готов. */
	private static final int CHARGE_HP = 30;
	private static final int CHARGE_TARGET = 50;
	/** Начал лечиться — лечится до этой доли HP. */
	private static final double HEALED = 0.7;

	/** Условия с числом: проценты, расстояния, штуки. */
	private static final Set<String> NUMBERS = Set.of("selfBelow", "selfAbove", "manaAbove", "targetAbove", "closer", "beyond", "farther", "tries", "pack", "charges", "chargesBelow", "marked", "lone");
	/** Условия «да или нет»: верны, пока слово есть в {@link View#now}. */
	private static final Set<String> STATES = Set.of("undead", "engaged", "pressed", "few", "tough", "begun", "calm", "held", "hitsMe", "party", "solo", "healer", "form");
	/** Где он стоит относительно моба: атрибут {@code position}, в условиях — само слово. Верно, только когда уже подошёл. */
	private static final Set<String> POSITIONS = Set.of("notFront", "back");
	/** Не условия, а место строки в очереди. */
	private static final Set<String> PLACES = Set.of("branch", "fresh", "alone", "otherwise", "filler", "mark");
	private static final Set<String> BUFF = Set.of("fight", "servitor", "unless", "selfBelow", "selfAbove", "manaAbove", "targetAbove", "closer", "tough", "held", "party", "solo", "healer");
	private static final Set<String> ACT = Set.of("selfBelow", "selfAbove", "manaAbove", "targetAbove", "closer", "charges", "chargesBelow", "tough", "begun", "party", "solo", "physical", "aimSelf", "under", "missing");
	private static final Set<String> TOGGLE = Set.of("fight", "on", "off", "selfOn", "selfOff", "tough", "party", "solo");
	/** Вместо числа зарядов: половина тех, что умеет набрать, и все. */
	private static final Map<String, Integer> SHARES = Map.of("half", -1, "full", -2);
	/** Числа карточки. */
	private static final Set<String> CARD = Set.of("minLevel", "maxLevel", "staff", "restHp", "restMp", "potion", "hits", "potionHit", "near", "edge", "hitEdge", "hold", "sprint", "lastBelow", "trap", "pull", "undead", "saveServitor", "servitor", "pain", "ore", "charge", "sneak", "stockParty", "fury", "furyHp", "convert", "convertHp", "pullWeak", "spiritshots", "painHp", "stance", "form", "cancel", "formHp", "formMp", "formSpot", "buySecond", "dual", "songs", "thirdMp", "fighters", "teamHp", "spoilKeep", "spoilSit", "spoilFull", "spoilWait");
	/** Списки карточки: «номер» или «номер:сколько» через запятую, лучшее первым. */
	private static final Set<String> LISTS = Set.of("last", "escape", "stock", "spoil", "massSpoil", "sweep", "summon", "swap", "second");

	private static final Set<String> WORDS = Set.of("name", "classes", "weapon");
	/** Оружие карточки: посох и любое другое магическое. */
	static final String STAFF = "STAFF";

	/** Номер и сколько; сколько не сказано — 0. */
	record Pick(int id, int least)
	{
	}

	/**
	 * Строка удара.
	 * @param terms её атрибуты, кроме номера и {@code saves}: условия ({@link #NUMBERS}, {@link #STATES}) и место в очереди ({@link #PLACES}). Чего в карточке нет, того нет и здесь
	 * @param saves умения, на которые после удара должна остаться мана; дважды — на два
	 * @param item расходник, которого в сумке должно быть не меньше; {@code null} — не нужен
	 */
	record Attack(int id, Map<String, Integer> terms, List<Integer> saves, Pick item)
	{
		int term(String name)
		{
			return terms.getOrDefault(name, 0);
		}

		boolean is(String name)
		{
			return terms.containsKey(name);
		}

		/** Только по цели без эффекта этого умения. */
		boolean fresh()
		{
			return is("fresh");
		}

		/** Эффект на цели ставит не само умение, а это; 0 — само. */
		int mark()
		{
			return term("mark");
		}

		/** Пока можно это — других не жмёт. */
		boolean alone()
		{
			return is("alone");
		}

		/** Только если ни одного умения, названного в карточке, не знает. */
		boolean otherwise()
		{
			return is("otherwise");
		}

		/** Пока главные удары на откате: хроника с длинным откатом не должна оставлять мага без дела. */
		boolean filler()
		{
			return is("filler");
		}

		/** Только тому, кто растёт в этот класс; 0 — всем. */
		int branch()
		{
			return term("branch");
		}
	}

	/** Ограничения умения на себя. У Restoration Impact метка должна быть на том же персонаже. */
	static boolean effects(Buff act, IntPredicate has)
	{
		return (!act.terms().containsKey("under") || has.test(act.terms().get("under"))) && (!act.terms().containsKey("missing") || !has.test(act.terms().get("missing")));
	}

	/** Свой баф. */
	record Buff(int id, Map<String, Integer> terms)
	{
		/** В бою, а не между мобами. */
		boolean fight()
		{
			return terms.containsKey("fight");
		}

		/** Только пока жив слуга. */
		boolean servitor()
		{
			return terms.containsKey("servitor");
		}

		/** Умение, которое его заменяет: знает то — это не жмёт. */
		int unless()
		{
			return terms.getOrDefault("unless", 0);
		}
	}

	/** Переключатель: включён, пока верны условия. */
	record Toggle(int id, Map<String, Integer> terms)
	{
		int term(String name)
		{
			return terms.getOrDefault(name, 0);
		}

		/** Только в бою. */
		boolean fight()
		{
			return terms.containsKey("fight");
		}

		/** Включённый, берёт своё HP или ману: перед отдыхом его гасят. */
		boolean costly()
		{
			return fight() || (term("on") > 0) || (term("off") > 0) || (term("selfOn") > 0) || (term("selfOff") > 0);
		}
	}

	/**
	 * Что пешка видит в бою. Цели нет — {@code targetHp} 100, {@code distance} меньше нуля.
	 * @param hp своё HP, %
	 * @param mp своя мана, %
	 * @param mana своя мана без той, которую удары не трогают
	 * @param charges сколько у него зарядов
	 * @param full сколько их бывает; 0 — не набирает
	 * @param now что сейчас верно, словами карточки ({@link #STATES}, {@link #POSITIONS})
	 */
	record View(double hp, double mp, double mana, double targetHp, double distance, int charges, int full, Set<String> now)
	{
	}

	/** Что известно об умениях в этом бою. */
	interface Skills
	{
		/** На цели уже есть эффект этого умения. */
		boolean marked(int skillId);

		/** Товарищ по пати уже кастует его по этой же цели: вешать эффект вдвоём незачем. */
		default boolean taken(int skillId)
		{
			return false;
		}

		/** Не на откате, и зарядов с расходником на него хватает. */
		boolean ready(int skillId);

		/** Других живых мобов ближе этого к цели нет. */
		boolean lone(int range);

		/** Сколько этого расходника в сумке. */
		long count(int itemId);

		/** Сколько раз кастовал его по этой цели. */
		int tries(int skillId);

		/** Сколько маны стоит; не знает — 0. */
		double cost(int skillId);

		/** В скольких случаях из ста сорвётся по этой цели. */
		double failure(int skillId);

		/** Скольких своих мобов заденет разом; 0 — заденет и чужого, спящего или мирного. */
		int pack(int skillId);
	}

	/**
	 * @param acts умения на себя посреди боя (рёв, лечение): их жмёт такт, а не очередь ударов, поэтому одинаково и в одиночку, и в пати
	 * @param weapon только с этим оружием в руках: вид из датапака или {@link #STAFF}; пусто — с любым
	 * @param values числа карточки ({@link #CARD})
	 * @param lists её списки ({@link #LISTS})
	 */
	record Card(String name, Set<Integer> classes, String weapon, int minLevel, int maxLevel, List<Attack> attacks, List<Buff> acts, List<Buff> buffs, List<Toggle> toggles, Map<String, Integer> values, Map<String, List<Pick>> lists)
	{
		int value(String key, int usual)
		{
			return values.getOrDefault(key, usual);
		}

		List<Pick> list(String key)
		{
			return lists.getOrDefault(key, List.of());
		}

		/** Если перечислены призывы, до первого из них не тратит опыт и руду на другого слугу. */
		int summon(int level, IntPredicate learned)
		{
			for (Pick pick : list("summon"))
			{
				if ((level >= pick.least()) && learned.test(pick.id()))
				{
					return pick.id();
				}
			}
			return 0;
		}

		/** При входе нужен запас. Лекарь может закончить начатый бой, пока хватает маны на удар. */
		boolean form(boolean active, boolean finish, View view, double weight)
		{
			final int reserve = active ? 0 : 15;
			return (value("stance", 0) > 0) && (value("form", 0) > 0) && (value("cancel", 0) > 0)
				&& view.now().contains("solo") && (weight * 100 <= value("formSpot", 120))
				&& ((active && finish) || ((view.hp() >= (value("formHp", 65) + reserve)) && (view.mp() >= (value("formMp", 20) + reserve))));
		}

		/** Что покупать вместо оружия набора. Сама карточка не меняет ни грейда, ни цены в лавке. */
		int weapon(int id)
		{
			for (Pick pair : list("swap"))
			{
				if (pair.id() == id)
				{
					return pair.least();
				}
			}
			return id;
		}

		/** На второе оружие — только оговорённая доля свободных денег, после обязательных покупок. */
		boolean spare(long free, long price)
		{
			final int percent = value("buySecond", 0);
			return (percent > 0) && (percent <= 100) && (price > 0) && (free > 0) && (price <= (((free / 100) * percent) + (((free % 100) * percent) / 100)));
		}

		/** Третья песня — на тяжёлом бое, если позволяет мана. Команду лидера карточка не ограничивает. */
		int songs(boolean asked, boolean danger, double mp)
		{
			final int limit = value("songs", 0);
			return asked || (limit <= 0) ? Integer.MAX_VALUE : limit + ((danger && (mp >= value("thirdMp", 101))) ? 1 : 0);
		}

		/** Икона отнимает часть лечения у всех. Достаточно ли здоров весь отряд и хватает ли бойцов, которым она поможет? */
		boolean physical(int fighters, double weakest)
		{
			return (fighters >= value("fighters", 2)) && (weakest >= value("teamHp", 85));
		}

		boolean names(int skillId)
		{
			return attacks.stream().anyMatch(line -> line.id() == skillId);
		}

		/** Хоть одна строка удара смотрит на это. */
		boolean asks(String term)
		{
			return attacks.stream().anyMatch(line -> line.is(term));
		}

		/** @param grows растёт ли он в этот класс */
		Card branch(IntPredicate grows)
		{
			return only(line -> (line.branch() == 0) || grows.test(line.branch()));
		}

		/** Та же карточка, но только с этими ударами. */
		Card only(Predicate<Attack> lines)
		{
			final List<Attack> own = attacks.stream().filter(lines).toList();
			return own.size() == attacks.size() ? this : new Card(name, classes, weapon, minLevel, maxLevel, own, acts, buffs, toggles, values, lists);
		}
	}

	/** Умение и порог HP, %; нет такого — {@code null}. */
	record Turn(int id, int hp)
	{
	}

	/**
	 * @param heals чем лечит себя перед отдыхом
	 * @param convert переливает HP в ману, пока HP не ниже
	 * @param corpse лечится с трупа, пока HP ниже
	 */
	record Sheet(List<Card> cards, List<Integer> heals, Turn convert, Turn corpse)
	{
		/** @return карточка класса на этом уровне, с каким бы оружием он ни был; {@code null} — нет, дерётся по общим правилам */
		Card card(int classId, int level)
		{
			return card(classId, level, null);
		}

		/** @param weapon что у него в руках; {@code null} — всё равно */
		Card card(int classId, int level, String weapon)
		{
			for (Card card : cards)
			{
				if (card.classes().contains(classId) && (level >= card.minLevel()) && (level <= card.maxLevel()) && ((weapon == null) || card.weapon().isEmpty() || card.weapon().equals(weapon)))
				{
					return card;
				}
			}
			return null;
		}


		/** @param own дополнение хроники: её карточки раньше общих, поэтому класс, который есть и там и там, дерётся по своей */
		Sheet with(Sheet own)
		{
			final List<Card> all = new ArrayList<>(own.cards());
			all.addAll(cards);
			final List<Integer> healing = new ArrayList<>(own.heals());
			heals.stream().filter(id -> !healing.contains(id)).forEach(healing::add);
			return new Sheet(List.copyOf(all), List.copyOf(healing), own.convert() == null ? convert : own.convert(), own.corpse() == null ? corpse : own.corpse());
		}
	}

	private PhantomClassCardModel()
	{
	}

	/**
	 * Карточку с незнакомым словом или числом, которое не читается, пропускает и говорит об этом: опечатка в одной не должна оставить без карточек всех, а молча пропущенное условие — заставить бить мимо него.
	 * @param warn куда сказать
	 */
	static Sheet read(File file, Consumer<String> warn) throws Exception
	{
		final Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
		final List<Integer> heals = new ArrayList<>();
		final List<Card> cards = new ArrayList<>();
		final Map<String, Turn> turns = new HashMap<>();
		for (Element element : children(document.getDocumentElement()))
		{
			final String tag = element.getTagName();
			try
			{
				switch (tag)
				{
					case "card" -> cards.add(card(element));
					case "heals" -> heals.addAll(ids(element.getAttribute("ids")));
					case "convert", "corpse" -> turns.put(tag, new Turn(number(element, "id"), number(element, "hp")));
					default -> throw new IllegalArgumentException("unknown tag");
				}
			}
			catch (IllegalArgumentException e)
			{
				warn.accept(tag + " " + element.getAttribute("name") + " is skipped: " + e.getMessage());
			}
		}
		return new Sheet(List.copyOf(cards), List.copyOf(heals), turns.get("convert"), turns.get("corpse"));
	}

	private static List<Element> children(Element parent)
	{
		final List<Element> children = new ArrayList<>();
		final NodeList nodes = parent.getChildNodes();
		for (int i = 0; i < nodes.getLength(); i++)
		{
			if (nodes.item(i) instanceof Element element)
			{
				children.add(element);
			}
		}
		return children;
	}

	private static Card card(Element element)
	{
		final Map<String, Integer> values = new HashMap<>();
		final Map<String, List<Pick>> lists = new HashMap<>();
		final NamedNodeMap attributes = element.getAttributes();
		for (int i = 0; i < attributes.getLength(); i++)
		{
			final String name = attributes.item(i).getNodeName();
			if (LISTS.contains(name))
			{
				lists.put(name, picks(element.getAttribute(name)));
			}
			else if (CARD.contains(name))
			{
				values.put(name, number(element, name));
			}
			else if (!WORDS.contains(name))
			{
				throw new IllegalArgumentException("unknown " + name);
			}
		}
		final List<Attack> attacks = new ArrayList<>();
		final List<Buff> acts = new ArrayList<>();
		final List<Buff> buffs = new ArrayList<>();
		final List<Toggle> toggles = new ArrayList<>();
		for (Element line : children(element))
		{
			final String id = line.getAttribute("id").strip();
			switch (line.getTagName())
			{
				case "attack" -> attacks.add(new Attack("*".equals(id) ? ANY : Integer.parseInt(id), terms(line, Set.of("saves", "item"), NUMBERS, STATES, PLACES), List.copyOf(ids(line.getAttribute("saves"))), line.hasAttribute("item") ? picks(line.getAttribute("item")).get(0) : null));
				case "self" -> acts.add(new Buff(Integer.parseInt(id), terms(line, Set.of(), ACT)));
				case "buff" -> buffs.add(new Buff(Integer.parseInt(id), terms(line, Set.of(), BUFF)));
				case "toggle" -> toggles.add(new Toggle(Integer.parseInt(id), terms(line, Set.of(), TOGGLE)));
				default -> throw new IllegalArgumentException("unknown " + line.getTagName());
			}
		}
		return new Card(element.getAttribute("name"), Set.copyOf(ids(element.getAttribute("classes"))), element.getAttribute("weapon").strip(), values.getOrDefault("minLevel", 1), values.getOrDefault("maxLevel", Integer.MAX_VALUE), List.copyOf(attacks), List.copyOf(acts), List.copyOf(buffs), List.copyOf(toggles), Map.copyOf(values), Map.copyOf(lists));
	}

	/** @param elsewhere эти атрибуты читают отдельно */
	@SafeVarargs
	private static Map<String, Integer> terms(Element line, Set<String> elsewhere, Set<String>... known)
	{
		// По алфавиту: порядок проверок не должен меняться от запуска к запуску.
		final Map<String, Integer> terms = new TreeMap<>();
		final NamedNodeMap attributes = line.getAttributes();
		for (int i = 0; i < attributes.getLength(); i++)
		{
			final String name = attributes.item(i).getNodeName();
			if ("id".equals(name) || elsewhere.contains(name))
			{
				continue;
			}
			if ("position".equals(name))
			{
				final String position = line.getAttribute(name).strip();
				if (!POSITIONS.contains(position))
				{
					throw new IllegalArgumentException("unknown position " + position + " of " + line.getAttribute("id"));
				}
				terms.put(position, 1);
				continue;
			}
			if (Arrays.stream(known).noneMatch(names -> names.contains(name)))
			{
				throw new IllegalArgumentException("unknown " + name + " of " + line.getAttribute("id"));
			}
			final int value = number(line, name);
			if (value != 0)
			{
				terms.put(name, value);
			}
		}
		return Collections.unmodifiableMap(terms);
	}

	/** {@code true} — 1, {@code false} и пусто — 0; число зарядов бывает и словом ({@link #SHARES}). */
	private static int number(Element element, String name)
	{
		final String value = element.getAttribute(name).strip();
		if (name.startsWith("charges") && SHARES.containsKey(value))
		{
			return SHARES.get(value);
		}
		return value.isEmpty() || "false".equals(value) ? 0 : "true".equals(value) ? 1 : Integer.parseInt(value);
	}

	private static List<Pick> picks(String text)
	{
		final List<Pick> picks = new ArrayList<>();
		for (String pick : text.split(","))
		{
			final String[] parts = pick.strip().split(":");
			picks.add(new Pick(Integer.parseInt(parts[0]), parts.length > 1 ? Integer.parseInt(parts[1]) : 0));
		}
		return List.copyOf(picks);
	}

	private static List<Integer> ids(String text)
	{
		final List<Integer> ids = new ArrayList<>();
		for (String id : text.split(","))
		{
			if (!id.isBlank())
			{
				ids.add(Integer.parseInt(id.strip()));
			}
		}
		return ids;
	}

	/**
	 * Что жать сейчас, важное первым. Автобой жмёт очередь по кругу, а не по важности, и на подходе к мобу каждое следующее умение перебивает прошлое, поэтому то, что должно быть первым
	 * ({@code alone}), пока готово, остаётся в ней одно.
	 * @param known удары, которые умеет и которые годятся под оружие
	 * @return у воина бывает и пусто: добивает рукой, у призывателя — ждёт слугу. Ни одного умения из карточки не знает — {@code known} как есть
	 */
	static List<Integer> queue(Card card, List<Integer> known, View view, Skills skills)
	{
		final Set<Integer> named = new HashSet<>();
		card.attacks().forEach(line -> named.add(line.id()));
		final boolean strange = known.stream().noneMatch(named::contains);
		if (strange && !named.contains(ANY))
		{
			return known;
		}
		final List<Integer> queue = new ArrayList<>();
		for (Attack line : card.attacks())
		{
			if (line.filler() || (line.otherwise() && !strange))
			{
				continue;
			}
			final List<Integer> now = fit(line, known, named, queue, view, skills);
			// Эффект (fresh) со срывом урона не связан.
			if (line.alone() && possible(now, view, skills) && (line.fresh() || now.stream().allMatch(id -> skills.failure(id) < NOTICEABLE)))
			{
				return now;
			}
			queue.addAll(now);
		}
		if (!possible(queue, view, skills))
		{
			for (Attack line : card.attacks())
			{
				if (line.filler())
				{
					queue.addAll(fit(line, known, named, queue, view, skills));
				}
			}
		}
		return queue;
	}

	/** @return в очереди одно умение, и оно открывает бой эффектом */
	static boolean opens(Card card, List<Integer> queue)
	{
		return (queue.size() == 1) && card.attacks().stream().anyMatch(line -> line.fresh() && line.alone() && (line.id() == queue.get(0)));
	}

	private static List<Integer> fit(Attack line, List<Integer> known, Set<Integer> named, List<Integer> queue, View view, Skills skills)
	{
		return known.stream().filter(id -> (line.id() == ANY ? !named.contains(id) : line.id() == id) && !queue.contains(id) && allowed(line, id, view, skills)).toList();
	}

	private static boolean possible(List<Integer> ids, View view, Skills skills)
	{
		return ids.stream().anyMatch(id -> skills.ready(id) && (skills.cost(id) <= view.mana()));
	}

	/** Отпущенная очередь сохраняет порядок. Для удара достаточно одной разрешающей строки, в том числе для нескольких применений одного умения. */
	static boolean permits(Card card, int name, int id, View view, Skills skills)
	{
		return card.attacks().stream().anyMatch(line -> (line.id() == name) && allowed(line, id, view, skills));
	}

	private static boolean allowed(Attack line, int id, View view, Skills skills)
	{
		if ((view.targetHp() <= 0) || (line.fresh() && (skills.marked(line.mark() > 0 ? line.mark() : id) || skills.taken(id))))
		{
			return false;
		}
		for (Map.Entry<String, Integer> term : line.terms().entrySet())
		{
			if (!holds(term.getKey(), term.getValue(), id, view, skills))
			{
				return false;
			}
		}
		if ((line.item() != null) && (skills.count(line.item().id()) < line.item().least()))
		{
			return false;
		}
		return line.saves().isEmpty() || ((view.mana() - skills.cost(id)) >= line.saves().stream().mapToDouble(skills::cost).sum());
	}

	private static boolean holds(String term, int value, int id, View view, Skills skills)
	{
		return switch (term)
		{
			case "selfBelow" -> view.hp() < value;
			case "selfAbove" -> view.hp() > value;
			case "manaAbove" -> view.mp() > value;
			case "targetAbove" -> view.targetHp() > value;
			case "closer" -> (view.distance() >= 0) && (view.distance() <= value);
			case "beyond" -> view.distance() >= value;
			case "charges" -> view.charges() >= need(value, view.full());
			case "chargesBelow" -> view.charges() < need(value, view.full());
			// Первый раз — с любого места, второй — только издалека.
			case "farther" -> (skills.tries(id) == 0) || (view.distance() >= value);
			case "tries" -> skills.tries(id) < value;
			case "marked" -> skills.marked(value);
			case "lone" -> skills.lone(value);
			case "pack" -> skills.pack(id) >= value;
			default -> !(STATES.contains(term) || POSITIONS.contains(term)) || view.now().contains(term);
		};
	}

	/** @param charges число или доля ({@link #SHARES}) */
	private static int need(int charges, int full)
	{
		return charges > 0 ? charges : Math.max(1, charges == SHARES.get("half") ? (full + 1) / 2 : full);
	}

	/**
	 * Сколько мобов брать разом в следующий раз. Две пачки подряд дались легко — на одного больше, едва выжил — на одного меньше.
	 * @param most больше карточка не разрешает
	 * @param easy сколько пачек подряд дались легко, с этой
	 * @param low до какой доли HP просел за эту пачку
	 */
	static int pulls(int size, int most, int easy, double low)
	{
		return low < PACK_HARD ? Math.max(1, size - 1) : easy >= PACKS_EASY ? Math.min(most, size + 1) : size;
	}

	static boolean easy(double low)
	{
		return low >= PACK_EASY;
	}

	/** Условия своего бафа выполнены. */
	static boolean fits(Buff buff, View view)
	{
		return buff.terms().entrySet().stream().allMatch(term -> holds(term.getKey(), term.getValue(), buff.id(), view, null));
	}

	/**
	 * Что проверяют второй раз, прямо перед кастом: пока он шёл к мобу, тот мог обернуться, а своего HP — убыть.
	 * @return этим умением сейчас ещё можно; карточка о нём молчит — можно
	 */
	static boolean still(Card card, int skillId, View view)
	{
		final List<Attack> lines = card.attacks().stream().filter(line -> line.id() == skillId).toList();
		return lines.isEmpty() || lines.stream().anyMatch(line -> line.terms().entrySet().stream().filter(term -> "selfAbove".equals(term.getKey()) || POSITIONS.contains(term.getKey())).allMatch(term -> holds(term.getKey(), term.getValue(), skillId, view, null)));
	}

	/** Удары, ради которых мирного моба стоит обойти: первым делом и только со спины или сбоку. */
	static List<Integer> openers(Card card, List<Integer> known, View view, Skills skills)
	{
		return card.attacks().stream().filter(line -> line.alone() && line.terms().keySet().stream().anyMatch(POSITIONS::contains) && known.contains(line.id()) && allowed(line, line.id(), view, skills)).map(Attack::id).filter(id -> skills.ready(id) && (skills.cost(id) <= view.mana())).distinct().toList();
	}

	/**
	 * Заряжаться: между мобами — до полного, а посреди боя заряд стоит удара, поэтому только по здоровому мобу и когда на удар зарядами их не хватает.
	 * @param fighting моб уже дерётся с ним
	 */
	static boolean charges(Card card, List<Integer> known, View view, boolean fighting)
	{
		if ((view.charges() >= view.full()) || (view.hp() < CHARGE_HP))
		{
			return false;
		}
		if (!fighting && (view.hp() < card.value("restHp", 0)))
		{
			// Пора садиться, а заряд идёт почти сплошным кастом: такт охотника застал бы его и повёл побитого в новый бой.
			return false;
		}
		return !fighting || ((view.targetHp() >= CHARGE_TARGET) && (view.charges() < card.attacks().stream().filter(line -> line.is("charges") && known.contains(line.id())).mapToInt(line -> need(line.term("charges"), view.full())).min().orElse(0)));
	}

	/**
	 * @param on сейчас включён
	 * @param fighting идёт бой: между мобами подряд — тоже
	 * @return больше нуля — включить, меньше — погасить, 0 — оставить как есть
	 */
	static int turn(Toggle toggle, boolean on, boolean fighting, View view)
	{
		final boolean place = (!toggle.fight() || fighting) && toggle.terms().keySet().stream().filter(STATES::contains).allMatch(view.now()::contains);
		if (on)
		{
			// Где стоит, важно только в начале: иначе он щёлкал бы им на каждом повороте моба.
			return place && (view.mp() >= toggle.term("off")) && (view.hp() >= toggle.term("selfOff")) ? 0 : -1;
		}
		return place && toggle.terms().keySet().stream().filter(POSITIONS::contains).allMatch(view.now()::contains) && (view.mp() >= toggle.term("on")) && (view.hp() >= toggle.term("selfOn")) ? 1 : 0;
	}

	/** @return в скольких случаях из ста заклинание по этому мобу сорвётся: так считает Mobius по уровню самого умения. Нет у умения уровня — 0 */
	static double failure(int magicLevel, int mobLevel)
	{
		return magicLevel <= 0 ? 0 : Math.min(100, Math.pow(1.3, mobLevel - magicLevel));
	}

	/**
	 * Удары, которые не отстали от уровня.
	 * @param failure срыв умения, из ста
	 * @param strict отставшие убрать, даже если свежих нет: ударит слуга
	 */
	static List<Integer> current(List<Integer> queue, IntToDoubleFunction failure, IntPredicate ready, boolean strict)
	{
		final boolean good = strict || queue.stream().anyMatch(id -> ready.test(id) && (failure.applyAsDouble(id) < NOTICEABLE));
		return queue.stream().filter(id -> failure.applyAsDouble(id) < (good ? NOTICEABLE : HOPELESS)).toList();
	}

	/**
	 * Моб уже близко, но ещё не бьёт: есть ли смысл отойти.
	 * @param fastest скорость самого быстрого из тех, кто бежит на него
	 * @param steps сколько раз за этот бой уже отходил
	 * @param edge наименьший выигрыш в скорости
	 */
	static boolean stepsBack(double speed, double fastest, int steps, int edge)
	{
		final double gain = speed - fastest;
		return (gain >= CLEAR_EDGE) || ((steps == 0) && (gain >= edge));
	}

	/**
	 * @param share доля маны
	 * @param below порог карточки, %
	 * @param fight сколько маны уходит на одного моба
	 * @param strike сколько стоит один удар
	 * @param levelNear до уровня один-два моба: с уровнем мана восполнится сама
	 */
	static boolean sitsForMana(double share, int below, double mp, double fight, double strike, boolean levelNear)
	{
		return ((share * 100) < below) && (mp < fight) && !(levelNear && (mp >= strike));
	}

	/** До уровня осталось не больше двух таких мобов. */
	static boolean levelNear(long left, long gain)
	{
		return (gain > 0) && (left <= (gain * 2));
	}

	/**
	 * @param healing уже лечится
	 * @param hurt HP ниже порога отдыха
	 */
	static boolean heals(boolean healing, boolean hurt, double hp)
	{
		return hurt || (healing && (hp < HEALED));
	}
}
