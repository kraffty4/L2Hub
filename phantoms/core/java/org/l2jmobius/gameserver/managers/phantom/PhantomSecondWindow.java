// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Твинк вторым окном (ключ {@code HunterSecondWindow}, раздел 4.232; слово автора 2026-12-24): в пачке нет барда, баффера или лекаря, а у пешки такой есть на втором персонаже.
 * «Ща погодь, второе окно запущу» — через минуту-две прибегает её твинк, встаёт в пати и ходит хвостом. Человек жмёт в одном окне: пока твинк кастует, основной замирает.<br>
 * Профет и варкраер хвостом не ходят: обкастовали пачку и ушли, а кончаются бафы — приходят снова ({@link PhantomVisitModel}). Мест нет — профет бафает, не вступая.<br>
 * Твинк — настоящий персонаж аккаунта фантомов, один навсегда у своего хозяина. В {@link PhantomData} он виден только по имени: в численность, крики и поиск людей не идёт.
 */
final class PhantomSecondWindow
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSecondWindow.class.getName());

	/** Кого держат вторым окном; номер — вторая профессия. */
	enum Window
	{
		DANCER(34, "бд"),
		SINGER(21, "свс"),
		WARCRYER(52, "вк"),
		PROPHET(17, "пп"),
		ELDER(30, "ее"),
		BISHOP(16, "биш");

		final int classId;
		final String word;

		Window(int classId, String word)
		{
			this.classId = classId;
			this.word = word;
		}

		/** Забегает только обкастовать. */
		boolean visits()
		{
			return (this == WARCRYER) || (this == PROPHET);
		}

		/** Бафает по одному и достаёт до чужих: в пати ему не обязательно. Чанты ложатся только на свою пати. */
		boolean buffsStrangers()
		{
			return this == PROPHET;
		}
	}

	/** Чей твинк: переменная мира с именем хозяина, в ней «твинк:окно». По ней же окно лаунчера не показывает твинков людьми. */
	private static final String WORLD_VARIABLE = "L2HubWindow_";
	private static final String[] NAME_SUFFIXES =
	{
		"2",
		"II",
		"x",
		"Two",
		"xx",
		"22"
	};
	private static final int NAME_MAX = 16;
	private static final int SALT_HAS = 8301;
	private static final int SALT_KIND = 8302;
	private static final int SALT_DELAY = 8303;
	/** У скольких пешек из ста есть второе окно. */
	private static final int HAS = 35;
	private static final int MIN_LEVEL = 40;
	/** Разом в мире — не больше: иначе твинки заменят живущих бардов. */
	private static final int IN_WORLD = 24;
	/** В пати всегда остаётся место: людей твинки не вытесняют. */
	private static final int KEEP_FREE = 2;
	/** Поиск раз в столько; пати должна сойтись и постоять, а не дёргать окна на бегу. */
	private static final long STEP = 10000;
	private static final long SETTLED = 60000;
	/** Пати скоро разойдётся — второго окна не запускают: в мире половина твинков уходила через пять минут. */
	private static final long WORTH = 1200000;
	private static final int LAUNCH_MIN = 60000;
	private static final int LAUNCH_MAX = 120000;
	/** Дольше часа второе окно не держат. */
	private static final long STAY = 3600000;
	private static final long AGAIN = 1800000;
	/** Мёртвого без ресера закрывают через столько. */
	private static final long LIES = 90000;
	private static final long COVER_SAY = 300000;
	/** Дальше этого от хозяина окна сперва подбегает, а бафает тех, кто ближе. */
	private static final int VISIT_NEAR = 400;
	private static final int VISIT_RANGE = 900;
	/** Хозяин дальше — улетел: догонять его твинку незачем. */
	private static final int VISIT_LOST = 2000;
	/** Идёт кастовать: столько ждут, пока дойдёт. */
	private static final long VISIT_CAST = 8000;
	private static final int SPIRIT_ORE = 3031;

	private record Known(String name, Window window)
	{
	}

	private static final class Open
	{
		final Known known;
		final String owner;
		final long joinsAt;
		long since;
		/** Поиск по имени перебирает весь мир, а спрашивают несколько раз в секунду. */
		volatile int twinId;
		long deadSince;
		long coverSaid;
		/** Последний каст, и кастовал ли вообще. */
		long castAt;
		boolean buffed;
		/** Визит оборвала сама пачка: улетела или отходит. */
		boolean cut;
		/** Дело сделано, закроется на ближайшем проходе. */
		boolean leaves;

		Open(Known known, String owner, long joinsAt)
		{
			this.known = known;
			this.owner = owner;
			this.joinsAt = joinsAt;
		}
	}

	/** Хозяин (нижний регистр) → открытое второе окно. */
	private static final Map<String, Open> OPEN = new ConcurrentHashMap<>();
	private static final Map<String, Long> NOT_BEFORE = new ConcurrentHashMap<>();
	/** С какой маной ушёл твинк и когда: придёт не с полной. */
	private record Left(double mp, long at)
	{
	}

	private static final Map<String, Left> MANA = new ConcurrentHashMap<>();
	private static final Map<Party, Long> SEEN = Collections.synchronizedMap(new WeakHashMap<>());
	private static long _nextAt;

	private PhantomSecondWindow()
	{
	}

	// ---------- Решения без мира ----------

	/** Какой твинк у человека, который сам играет этой ролью. Один и навсегда: по имени. {@code null} — второго окна нет. */
	static Window of(Kind main, int has, int roll)
	{
		if (has >= HAS)
		{
			return null;
		}
		final List<Window> list = switch (main)
		{
			case TANK -> List.of(Window.DANCER, Window.SINGER, Window.ELDER);
			case WARRIOR, POLEARM -> List.of(Window.WARCRYER, Window.PROPHET, Window.DANCER);
			case DAGGER -> List.of(Window.DANCER, Window.SINGER);
			case ARCHER -> List.of(Window.SINGER, Window.DANCER, Window.WARCRYER);
			case MAGE -> List.of(Window.ELDER, Window.DANCER);
			case SUMMONER -> List.of(Window.ELDER, Window.BISHOP);
			case DWARF -> List.of(Window.WARCRYER, Window.PROPHET, Window.ELDER);
			default -> List.<Window> of();
		};
		return list.isEmpty() ? null : list.get(roll < 50 ? 0 : roll < 80 ? 1 : Math.min(2, list.size() - 1));
	}

	/**
	 * Чего пачке не хватает.
	 * @param kinds роли тех, кто уже в пати
	 * @param windows барды и бафферы из них же, по второй профессии
	 * @param freeBuffs в городе бесплатный баффер: профет и варкраер ни к чему
	 */
	static Set<Window> lacks(Collection<Kind> kinds, Set<Window> windows, boolean freeBuffs)
	{
		final Set<Window> lacks = EnumSet.noneOf(Window.class);
		final long fighters = kinds.stream().filter(kind -> switch (kind)
		{
			case HEALER, ELDER, BUFFER, SHAMAN, BARD -> false;
			default -> true;
		}).count();
		final boolean healer = kinds.contains(Kind.HEALER) || kinds.contains(Kind.ELDER);
		// Ради одного бойца танцора не водят.
		if (fighters >= 2)
		{
			if (!windows.contains(Window.DANCER))
			{
				lacks.add(Window.DANCER);
			}
			if (!windows.contains(Window.SINGER))
			{
				lacks.add(Window.SINGER);
			}
		}
		// Профет и шаман дополняют друг друга: своего нет — твинк нужен.
		if (!freeBuffs && !kinds.contains(Kind.SHAMAN))
		{
			lacks.add(Window.WARCRYER);
		}
		if (!freeBuffs && !kinds.contains(Kind.BUFFER))
		{
			lacks.add(Window.PROPHET);
		}
		if (!healer)
		{
			lacks.add(Window.ELDER);
			lacks.add(Window.BISHOP);
		}
		return lacks;
	}

	// ---------- Ход ----------

	/** Раз в секунду из {@link PhantomCompanionManager}; само смотрит раз в десять. */
	static void control(long now)
	{
		for (Open open : OPEN.values())
		{
			if (open.known.window().visits() && (open.since != 0) && !open.leaves)
			{
				try
				{
					visit(open, now);
				}
				catch (Exception e)
				{
					LOGGER.log(Level.WARNING, PhantomSecondWindow.class.getSimpleName() + ": " + open.known.name() + " failed to buff.", e);
					open.leaves = true;
				}
			}
		}
		if (now < _nextAt)
		{
			return;
		}
		_nextAt = now + STEP;
		for (Open open : OPEN.values())
		{
			try
			{
				// Вход и выход твинка — это база: не больше одного за проход, остальные подождут десять секунд.
				if (tick(open, now))
				{
					return;
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, PhantomSecondWindow.class.getSimpleName() + ": " + open.known.name() + " failed.", e);
				close(open, null, now);
			}
		}
		if (PhantomHuntersConfig.HUNTER_SECOND_WINDOW && (OPEN.size() < IN_WORLD))
		{
			for (Player main : PhantomCompanionManager.getInstance().huntersInParty())
			{
				if (launch(main, now))
				{
					// По одному за раз: двое разом завели бы двух одинаковых.
					return;
				}
			}
		}
	}

	private static boolean launch(Player main, long now)
	{
		final String key = main.getName().toLowerCase();
		final Party party = main.getParty();
		if ((party == null) || OPEN.containsKey(key) || (now < NOT_BEFORE.getOrDefault(key, 0L)) || !fits(main) || (now < (SEEN.computeIfAbsent(party, p -> now) + SETTLED)) || (PhantomHunterParty.getInstance().left(party.getLeader(), now) < WORTH))
		{
			return false;
		}
		final Known known = known(main.getName());
		final Window window = known != null ? known.window() : of(PhantomPartyRoster.kindOf(main), PhantomDayCycle.mix(main.getName(), 0, SALT_HAS, 100), PhantomDayCycle.mix(main.getName(), 0, SALT_KIND, 100));
		if ((window == null) || !missing(party, now).contains(window) || !(window.visits() ? wanted(main, party, window, now) : room(party)))
		{
			return false;
		}
		final Known twin = known != null ? known : enlist(main, window);
		if (twin == null)
		{
			NOT_BEFORE.put(key, now + STAY);
			return false;
		}
		OPEN.put(key, new Open(twin, main.getName(), now + LAUNCH_MIN + PhantomDayCycle.mix(main.getName(), now / STEP, SALT_DELAY, LAUNCH_MAX - LAUNCH_MIN)));
		PhantomCompanionManager.partySayAsIs(main, PhantomSpeech.format("ща погодь, второе окно запущу. у меня %s есть", PhantomSpeech.line(window.word)));
		LOGGER.info(PhantomSecondWindow.class.getSimpleName() + ": " + main.getName() + " starts a second window: " + twin.name() + " (" + window + ").");
		return true;
	}

	/** Обычный кач в открытом мире: на РБ, в Камалоку и на осаду окно не ходит. */
	private static boolean fits(Player main)
	{
		return !main.isDead() && (main.getLevel() >= MIN_LEVEL) && (main.getInstanceId() == 0) && !main.isInOlympiadMode() && !main.isInDuel() && !main.isOnEvent() && (PhantomRaid.getInstance().raidOf(main) == null);
	}

	private static boolean room(Party party)
	{
		return (party.getMemberCount() >= 2) && ((9 - party.getMemberCount()) > KEEP_FREE);
	}

	/** Звать ли баффера: бафов нет или кончаются, и есть куда встать или можно бафать со стороны. Двоих разом не зовут. */
	private static boolean wanted(Player main, Party party, Window window, long now)
	{
		if ((party.getMemberCount() < 2) || (!room(party) && !window.buffsStrangers()))
		{
			return false;
		}
		final List<Player> people = people(main, party);
		return people.stream().map(member -> OPEN.get(member.getName().toLowerCase())).noneMatch(open -> (open != null) && open.known.window().visits())
			&& PhantomVisitModel.needed(people.size(), (int) people.stream().filter(member -> PhantomSupport.buffFades(member, PhantomVisitModel.FADES)).count());
	}

	/** Кого обкастовать: живые на ногах рядом с хозяином окна, он сам в том числе. Твинков не считают. */
	private static List<Player> people(Player main, Party party)
	{
		return party.getMembers().stream().filter(member -> !member.isDead() && !isWindow(member.getName()) && (member.getInstanceId() == main.getInstanceId()) && (member.calculateDistance2D(main) <= VISIT_RANGE)).toList();
	}

	/** Чего нет в пати, с учётом окон, которые уже запускаются. */
	private static Set<Window> missing(Party party, long now)
	{
		final List<Kind> kinds = new ArrayList<>();
		final Set<Window> windows = EnumSet.noneOf(Window.class);
		for (Player member : party.getMembers())
		{
			final Kind kind = PhantomPartyRoster.kindOf(member);
			kinds.add(kind);
			if (kind == Kind.BARD)
			{
				windows.add(member.getPlayerClass().name().contains("DANCER") ? Window.DANCER : Window.SINGER);
			}
			final Open open = OPEN.get(member.getName().toLowerCase());
			if (open != null)
			{
				windows.add(open.known.window());
				kinds.add(switch (open.known.window())
				{
					case DANCER, SINGER -> Kind.BARD;
					case WARCRYER -> Kind.SHAMAN;
					case PROPHET -> Kind.BUFFER;
					case ELDER -> Kind.ELDER;
					case BISHOP -> Kind.HEALER;
				});
			}
		}
		return lacks(kinds, windows, PhantomSupport.townBuffer());
	}

	/** @return твинк вошёл в мир или вышел */
	private static boolean tick(Open open, long now)
	{
		final Player main = World.getPlayer(open.owner);
		final Player twin = PhantomManager.getInstance().getPhantom(template(open.known));
		final Party party = main == null ? null : main.getParty();
		if (open.since == 0)
		{
			if (!PhantomHuntersConfig.HUNTER_SECOND_WINDOW || (party == null) || main.isDead() || !fits(main) || (!room(party) && !open.known.window().buffsStrangers()))
			{
				close(open, "не, не до второго окна щас", now);
				return false;
			}
			// Когда бьют самого или пачка отходит, в другое окно не лезут. Боевой флаг тут не годится: между мобами он не гаснет, и окно не открылось бы никогда.
			if ((now >= open.joinsAt) && !PhantomHunterManager.inDanger(main) && !PhantomPartyRetreat.busy(main) && !main.isTeleporting())
			{
				join(open, main, now);
				return true;
			}
			return false;
		}
		if (open.known.window().visits())
		{
			if (open.leaves || (twin == null) || (party == null) || !PhantomHuntersConfig.HUNTER_SECOND_WINDOW)
			{
				close(open, null, now);
				return true;
			}
			return false;
		}
		if ((twin == null) || (party == null) || (twin.getParty() != party) || !PhantomHuntersConfig.HUNTER_SECOND_WINDOW)
		{
			close(open, null, now);
			return true;
		}
		// Все разошлись, остался он сам с собой.
		if (party.getMembers().stream().allMatch(member -> (member == main) || isWindow(member.getName())))
		{
			close(open, null, now);
			return true;
		}
		if (main.getInstanceId() != 0)
		{
			close(open, "сюда со вторым окном никак, закрываю", now);
			return true;
		}
		open.deadSince = !twin.isDead() ? 0 : open.deadSince == 0 ? now : open.deadSince;
		if ((open.deadSince != 0) && ((now - open.deadSince) >= LIES))
		{
			close(open, "твинк лёг, закрываю второе окно", now);
			return true;
		}
		// Пришли люди — место им.
		if ((9 - party.getMemberCount()) <= 0)
		{
			close(open, "второе окно закрываю, место людям", now);
			return true;
		}
		if (((now - open.since) >= STAY) && !twin.isInCombat())
		{
			close(open, "второе окно закрываю, комп не тянет", now);
			return true;
		}
		return false;
	}

	private static void join(Open open, Player main, long now)
	{
		final PhantomTemplate template = template(open.known);
		final Player twin = PhantomManager.getInstance().spawnWindow(template, new Location(main.getX() + 60, main.getY() + 60, main.getZ(), main.getHeading()), main.getLevel());
		// Мест нет, а профету и не надо: бафает со стороны.
		final boolean aside = open.known.window().buffsStrangers() && !room(main.getParty());
		if ((twin == null) || (!aside && !PhantomCompanionManager.getInstance().joinsAsWindow(main, twin, template)))
		{
			LOGGER.warning(PhantomSecondWindow.class.getSimpleName() + ": " + open.known.name() + " could not join the party of " + main.getName() + ".");
			close(open, "не запускается второе окно, ну и ладно", now);
			return;
		}
		open.twinId = twin.getObjectId();
		open.since = now;
		open.castAt = now;
		final Left left = open.known.window().visits() ? MANA.get(open.known.name()) : null;
		if (left != null)
		{
			twin.setCurrentMp(PhantomVisitModel.mana(left.mp(), twin.getMaxMp(), PhantomCompat.mpRegen(twin), now - left.at()));
		}
		if (aside)
		{
			PhantomCompanionManager.partySay(main, "мест нет, мой пп бафнет так. стойте рядом");
		}
		else
		{
			PhantomCompanionManager.partySay(twin, "это я, со второго окна");
		}
		LOGGER.info(PhantomSecondWindow.class.getSimpleName() + ": " + twin.getName() + " (" + twin.getLevel() + ") joins the party of " + main.getName() + ".");
	}

	private static void close(Open open, String line, long now)
	{
		OPEN.remove(open.owner.toLowerCase(), open);
		final Player main = World.getPlayer(open.owner);
		final boolean soon = open.known.window().visits() && (open.since != 0) && (main != null) && PhantomVisitModel.soon(open.cut, PhantomSupport.buffFades(main, 0));
		NOT_BEFORE.put(open.owner.toLowerCase(), now + (soon ? PhantomVisitModel.GAP : AGAIN));
		settle(open, main, now);
		if ((line != null) && (main != null) && main.isInParty())
		{
			PhantomCompanionManager.partySay(main, line);
		}
		final PhantomTemplate template = template(open.known);
		if (PhantomManager.getInstance().getPhantom(template) != null)
		{
			PhantomCompanionManager.getInstance().release(template, true);
			PhantomManager.getInstance().despawnHunter(template);
			LOGGER.info(PhantomSecondWindow.class.getSimpleName() + ": " + open.known.name() + " leaves.");
		}
	}

	// ---------- Бафнуть и выйти ----------

	/** Твинк забежал обкастовать пачку: ведёт его это окно, а не тик напарника. */
	static boolean visiting(Player twin)
	{
		return !OPEN.isEmpty() && OPEN.values().stream().anyMatch(open -> open.known.window().visits() && open.known.name().equalsIgnoreCase(twin.getName()));
	}

	/** Раз в секунду, пока он с пачкой. */
	private static void visit(Open open, long now)
	{
		final Player main = World.getPlayer(open.owner);
		final Player twin = World.getPlayer(open.twinId);
		final Party party = main == null ? null : main.getParty();
		// Пачка разошлась, хозяин лёг, улетел или убегает: твинку здесь делать нечего.
		if ((twin == null) || twin.isDead() || (party == null) || main.isDead() || !fits(main) || PhantomPartyRetreat.busy(main))
		{
			open.leaves = true;
			open.cut = (twin != null) && !twin.isDead();
			return;
		}
		final double away = twin.calculateDistance2D(main);
		// Срок — и для того, кто не может дойти: иначе бежал бы за хозяином, пока пати не разойдётся.
		if ((away > VISIT_LOST) || ((away > VISIT_NEAR) && ((now - open.since) >= PhantomVisitModel.LIMIT)))
		{
			open.leaves = true;
			open.cut = away > VISIT_LOST;
			PhantomCompanionManager.partySay(main, "твинк отстал, закрываю второе окно");
			return;
		}
		if (twin.isCastingNow() || ((twin.getAI().getIntention() == Intention.CAST) && ((now - open.castAt) < VISIT_CAST)))
		{
			return;
		}
		if (away > VISIT_NEAR)
		{
			if (twin.isSitting())
			{
				twin.standUp();
			}
			else if (!twin.isMoving())
			{
				twin.setRunning();
				twin.getAI().setIntentionMoveTo(main);
			}
			return;
		}
		final List<Player> people = people(main, party);
		buyOre(main, twin);
		if (PhantomSupport.visit(twin, people, now))
		{
			open.castAt = now;
			open.buffed = true;
			return;
		}
		final int mp = (int) ((twin.getCurrentMp() * 100) / Math.max(1, twin.getMaxMp()));
		final PhantomVisitModel.Step step = PhantomVisitModel.step(now - open.since, now - open.castAt, people.stream().anyMatch(member -> PhantomSupport.owes(twin, member)), mp);
		if (step != PhantomVisitModel.Step.STAY)
		{
			open.leaves = true;
			PhantomCompanionManager.partySay(twin.isInParty() ? twin : main, !open.buffed ? "бафать нечего, закрываю второе окно" : step == PhantomVisitModel.Step.DONE ? "всё, обкастовал, пошёл. спадёт — вернусь" : "мана всё, пошёл. кому не хватило — в другой раз");
			LOGGER.info(PhantomSecondWindow.class.getSimpleName() + ": " + twin.getName() + " " + (open.buffed ? "buffed" : "had nothing to buff for") + " " + people.size() + " with " + main.getName() + (twin.isInParty() ? "" : " from outside") + " in " + ((now - open.since) / 1000) + " s, " + mp + "% MP left.");
			return;
		}
		if ((mp < PhantomVisitModel.DRY) && !twin.isSitting() && !twin.isMoving() && !PhantomSupport.attacked(twin))
		{
			twin.sitDown();
		}
	}

	/** Руду на бафы твинку покупает хозяин окна: кошелёк у человека один. Ровно на один каст, денег нет — такой баф не ляжет. */
	private static void buyOre(Player main, Player twin)
	{
		final long lacks = PhantomPartyBuffs.orePerCast(twin) - twin.getInventory().getInventoryItemCount(SPIRIT_ORE, -1);
		final long cost = lacks <= 0 ? 0 : lacks * HunterShopPrices.buyPrice(SPIRIT_ORE);
		if ((cost > 0) && (main.getAdena() >= cost) && PhantomCompat.reduceAdena(main, ItemProcessType.BUY, cost, main, false))
		{
			PhantomCompat.addItem(twin, ItemProcessType.BUY, SPIRIT_ORE, lacks, main);
		}
	}

	/** Уходя: мана запоминается, оставшаяся руда — хозяину, она куплена на его деньги. */
	private static void settle(Open open, Player main, long now)
	{
		final Player twin = open.known.window().visits() && (open.twinId != 0) ? World.getPlayer(open.twinId) : null;
		if (twin == null)
		{
			return;
		}
		MANA.put(open.known.name(), new Left(twin.getCurrentMp(), now));
		final long ore = twin.getInventory().getInventoryItemCount(SPIRIT_ORE, -1);
		if ((ore > 0) && (main != null))
		{
			PhantomHandover.pass(twin, main, SPIRIT_ORE, ore);
		}
	}

	/** Самопроверка PACKS: сразу, без жребия и ожидания. */
	static boolean openForTest(Player main, Window window)
	{
		final Known known = known(main.getName());
		final Known twin = known != null ? known : enlist(main, window);
		if (twin == null)
		{
			return false;
		}
		OPEN.put(main.getName().toLowerCase(), new Open(twin, main.getName(), 0));
		return true;
	}

	/** Самопроверка PACKCALLS: твинк, который сейчас в мире. */
	static Player twinOf(Player main)
	{
		final Open open = OPEN.get(main.getName().toLowerCase());
		return (open == null) || (open.twinId == 0) ? null : World.getPlayer(open.twinId);
	}

	static void closeForTest(Player main)
	{
		final Open open = OPEN.get(main.getName().toLowerCase());
		if (open != null)
		{
			close(open, "второе окно закрываю, комп не тянет", System.currentTimeMillis());
		}
	}

	// ---------- Один человек, два окна ----------

	/** Твинк сейчас кастует: человек в том окне, и основной нового не начинает. */
	static boolean busyElsewhere(Player main, long now)
	{
		final Open open = OPEN.isEmpty() ? null : OPEN.get(main.getName().toLowerCase());
		if ((open == null) || (open.twinId == 0))
		{
			return false;
		}
		final Player twin = World.getPlayer(open.twinId);
		if ((twin == null) || !twin.isCastingNow())
		{
			return false;
		}
		final Window window = open.known.window();
		if (((window == Window.DANCER) || (window == Window.SINGER)) && main.isInCombat() && (now >= open.coverSaid))
		{
			open.coverSaid = now + COVER_SAY;
			PhantomCompanionManager.partySay(main, window == Window.DANCER ? "прикрой, станцую" : "прикрой, спою");
		}
		return true;
	}

	static boolean isWindow(String name)
	{
		return !OPEN.isEmpty() && OPEN.values().stream().anyMatch(open -> open.known.name().equalsIgnoreCase(name));
	}

	/** За твинка отвечает его хозяин: разговор и память у них одни на двоих. */
	static Player mainOf(Player twin)
	{
		return OPEN.values().stream().filter(open -> open.known.name().equalsIgnoreCase(twin.getName())).map(open -> World.getPlayer(open.owner)).filter(Objects::nonNull).findFirst().orElse(null);
	}

	/** Охотника сбросили: второго персонажа тоже. */
	static void onReset(String owner)
	{
		final Known known = known(owner);
		final Open open = OPEN.remove(owner.toLowerCase());
		if (open != null)
		{
			PhantomCompanionManager.getInstance().release(template(open.known), true);
		}
		if (known != null)
		{
			PhantomManager.getInstance().resetHunter(template(known));
			GlobalVariablesManager.getInstance().remove(WORLD_VARIABLE + owner);
		}
	}

	// ---------- Кто чей ----------

	private static Known enlist(Player main, Window window)
	{
		String name = null;
		for (String suffix : NAME_SUFFIXES)
		{
			final String free = main.getName().substring(0, Math.min(main.getName().length(), NAME_MAX - suffix.length())) + suffix;
			if (!CharInfoTable.getInstance().doesCharNameExist(free) && (PhantomData.getInstance().getTemplate(free) == null))
			{
				name = free;
				break;
			}
		}
		final Known known = name == null ? null : new Known(name, window);
		if ((known == null) || (template(known) == null))
		{
			return null;
		}
		GlobalVariablesManager.getInstance().set(WORLD_VARIABLE + main.getName(), known.name() + ':' + known.window());
		GlobalVariablesManager.getInstance().storeMe();
		return known;
	}

	/** Описание — с такого же напарника или охотника: класс, шмот по уровням и роль те же. */
	private static PhantomTemplate template(Known known)
	{
		final PhantomTemplate ready = PhantomData.getInstance().getTemplate(known.name());
		if (ready != null)
		{
			return ready;
		}
		PhantomTemplate like = null;
		for (PhantomTemplate template : PhantomData.getInstance().getTemplates())
		{
			if ((template.getClassId(MIN_LEVEL) == known.window().classId) && !template.isReaper() && (template.getProfession() == null) && ((like == null) || (like.isHunter() && !template.isHunter())))
			{
				like = template;
			}
		}
		if (like == null)
		{
			return null;
		}
		final PhantomTemplate made = new PhantomTemplate(known.name(), like.getRole(), like.isFemale(), like.getFace(), like.getHairStyle(), like.getHairColor(), like.getClasses(), like.getHome(), like.getAllGear(), "", "window", 0);
		PhantomData.getInstance().addWindow(made);
		return made;
	}

	private static Known known(String owner)
	{
		final String[] parts = GlobalVariablesManager.getInstance().getString(WORLD_VARIABLE + owner, "").split(":");
		if (parts.length != 2)
		{
			return null;
		}
		try
		{
			return new Known(parts[0], Window.valueOf(parts[1]));
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
	}
}
