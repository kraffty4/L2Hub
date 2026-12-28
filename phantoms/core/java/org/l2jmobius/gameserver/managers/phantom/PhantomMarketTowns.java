// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Person;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Seat;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.State;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketTownModel.Town;

/**
 * L2Hub: рынок не только в Гиране (docs/PHANTOMS.md, раздел 4.240; ключ {@code HunterMarketTowns}, по умолчанию выключен).
 * <ul>
 * <li>Главный рынок — всегда Гиран. Второй открывается в городе, у которого живёт больше всего охотников его уровня ({@link PhantomMarketTownModel}); решение хранится в переменной мира и держится не меньше 12 часов.</li>
 * <li>Общее число лавок прежнее, второму рынку — часть по населению, не больше 40 %. Места — из {@code data/L2HubMarketTowns.xml}, их считает {@code tools/market_towns.py}.</li>
 * <li>Ключ выключен или файла нет — рынок один, и всё как раньше.</li>
 * </ul>
 */
final class PhantomMarketTowns
{
	private static final Logger LOGGER = Logger.getLogger(PhantomMarketTowns.class.getName());
	private static final File FILE = new File("data/L2HubMarketTowns.xml");
	private static final String VARIABLE = "L2HubMarketTown";
	private static final long REVIEW_GAP = 300000;
	/** Рынок переехал: в прежнем городе ещё досиживают лавки, их видят столько. */
	private static final long DRAIN = 2 * 3600000L;
	private static final int Z_RANGE = 250;

	/** Города из файла; {@code null} — ещё не прочитан. */
	private static volatile List<Town> _towns;
	private static volatile boolean _loading;
	private static volatile State _state = State.NONE;
	/** Где сейчас торгуют: Гиран, второй рынок и прежний второй, пока он пустеет. */
	private static volatile List<Town> _open = List.of(PhantomMarketTownModel.GIRAN);
	private static volatile Town _second;
	private static volatile Town _old;
	private static volatile long _oldUntil;
	private static volatile int _here;
	private static volatile int _people;
	private static long _nextReview;

	private PhantomMarketTowns()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_MARKET_TOWNS;
	}

	// ---------- Какой город ----------

	/** Раз в 10 с из {@code PhantomHunterManager.control}. Считает раз в 5 минут, файл и база — не здесь. */
	static void control(Collection<Player> hunters, long now)
	{
		if (!enabled())
		{
			if (_second != null)
			{
				open(null, null, 0);
			}
			return;
		}
		final List<Town> towns = _towns;
		if (towns == null)
		{
			if (!_loading)
			{
				_loading = true;
				ThreadPool.execute(PhantomMarketTowns::load);
			}
			return;
		}
		if ((_old != null) && (now >= _oldUntil))
		{
			open(_second, null, 0);
		}
		if (now < _nextReview)
		{
			return;
		}
		_nextReview = now + REVIEW_GAP;
		final List<Person> people = people(hunters);
		if (hunters.stream().filter(PhantomHunterManager::booked).count() > (hunters.size() / 3))
		{
			// Полмира на празднике: где живёт народ, сейчас не видно ни по гостям, ни по оставшимся.
			return;
		}
		final Map<String, Integer> count = PhantomMarketTownModel.count(towns, people);
		final State before = _state;
		final State after = PhantomMarketTownModel.review(before, count, people.size(), now);
		_state = after;
		if (!after.town().equals(before.town()))
		{
			final Town second = town(towns, after.town());
			open(second, _second, now + DRAIN);
			LOGGER.info(PhantomMarketTowns.class.getSimpleName() + ": the second market is " + (second == null ? "closed" : "in " + second.en()) + ", hunters near towns: " + count + " of " + people.size() + ".");
			ThreadPool.execute(() -> save(after));
		}
		else if ((_second == null) && !after.town().isEmpty())
		{
			open(town(towns, after.town()), null, 0); // ключ включили снова или мир только что поднялся
		}
		_people = people.size();
		_here = count.getOrDefault(after.town(), 0);
	}

	/** Кто на каче: стоящие в городах, в лавках и на празднике о том, где живёт народ, не говорят. */
	private static List<Person> people(Collection<Player> hunters)
	{
		final List<Person> people = new ArrayList<>(hunters.size());
		for (Player player : hunters)
		{
			if ((player.getInstanceId() == 0) && !player.isInStoreMode() && !player.isInsideZone(ZoneId.PEACE) && !PhantomHunterManager.booked(player))
			{
				people.add(new Person(player.getLevel(), player.getX(), player.getY()));
			}
		}
		return people;
	}

	private static Town town(List<Town> towns, String id)
	{
		return towns.stream().filter(town -> town.id().equals(id)).findFirst().orElse(null);
	}

	private static synchronized void open(Town second, Town old, long until)
	{
		_second = second;
		_old = old;
		_oldUntil = until;
		final List<Town> open = new ArrayList<>();
		open.add(PhantomMarketTownModel.GIRAN);
		if (second != null)
		{
			open.add(second);
		}
		if ((old != null) && (old != second))
		{
			open.add(old);
		}
		_open = List.copyOf(open);
	}

	private static void save(State state)
	{
		GlobalVariablesManager.getInstance().set(VARIABLE, PhantomMarketTownModel.save(state));
		PhantomGlobals.save(VARIABLE);
	}

	private static void load()
	{
		final List<Town> towns = new ArrayList<>();
		try
		{
			if (FILE.isFile())
			{
				final NodeList list = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(FILE).getElementsByTagName("town");
				for (int i = 0; i < list.getLength(); i++)
				{
					final Element town = (Element) list.item(i);
					final NodeList seats = town.getElementsByTagName("seat");
					final List<Seat> places = new ArrayList<>();
					for (int j = 0; j < seats.getLength(); j++)
					{
						final Element seat = (Element) seats.item(j);
						places.add(new Seat(number(seat, "x"), number(seat, "y"), number(seat, "z"), number(seat, "heading")));
					}
					if (!places.isEmpty())
					{
						towns.add(new Town(town.getAttribute("id"), town.getAttribute("ru"), town.getAttribute("ruIn"), town.getAttribute("ruOf"), town.getAttribute("en"), number(town, "min"), number(town, "max"), number(town, "x"), number(town, "y"), number(town, "z"), List.copyOf(places)));
					}
				}
			}
			LOGGER.info(PhantomMarketTowns.class.getSimpleName() + ": " + towns.size() + " towns can have a market besides Giran.");
		}
		catch (Exception e)
		{
			towns.clear();
			LOGGER.log(Level.WARNING, PhantomMarketTowns.class.getSimpleName() + ": " + FILE + " is not read, the only market is Giran.", e);
		}
		_state = PhantomMarketTownModel.load(GlobalVariablesManager.getInstance().getString(VARIABLE, ""), towns);
		_towns = List.copyOf(towns);
	}

	private static int number(Element element, String name)
	{
		return Integer.parseInt(element.getAttribute(name));
	}

	// ---------- Для лавок и покупателей ----------

	// Во время похода зарезервированную площадь не предлагаем, даже если это основной рынок.
	static volatile String closed = "";
	static volatile Location refuge;
	static boolean blocked(Town town)
	{
		return town != null && town.id().equals(closed);
	}

	private static List<Town> open()
	{
		final List<Town> towns = enabled() ? _open : List.of(PhantomMarketTownModel.GIRAN);
		return closed.isEmpty() ? towns : towns.stream().filter(t -> !blocked(t)).toList();
	}

	/** @return на каком рынке стоит; {@code null} — ни на каком */
	static Town of(WorldObject actor)
	{
		for (Town town : open())
		{
			if (Math.hypot(actor.getX() - town.x(), actor.getY() - town.y()) <= PhantomMarket.MARKET_RANGE)
			{
				return town;
			}
		}
		return null;
	}

	/** Стоит на самой площади, а не под ней и не в копии мира. */
	static boolean square(WorldObject actor)
	{
		final Town town = actor.isSpawned() && (actor.getInstanceId() == 0) ? of(actor) : null;
		return (town != null) && (Math.abs(actor.getZ() - town.z()) < Z_RANGE);
	}

	/** Город рынка вслух; не на рынке — Гиран, как было. */
	static Town name(WorldObject actor)
	{
		final Town town = of(actor);
		return town == null ? PhantomMarketTownModel.GIRAN : town;
	}

	/** «Гиран» или «Гиран, Дион». */
	static String names(boolean en)
	{
		return open().stream().map(town -> en ? town.en() : town.ru()).collect(Collectors.joining(", "));
	}

	/** Рынков больше одного. */
	static boolean several()
	{
		return open().size() > 1;
	}

	/** Во что охотнику обойдётся дорога к этой лавке. Рынок один и билет — не по цене гейткипера ({@link PhantomFares}): 0, выбор прежний. */
	static long fare(Player buyer, WorldObject shop)
	{
		return enabled() || PhantomFares.enabled() ? ticket(buyer, shop) : 0;
	}

	/** Билет к этой лавке; дойдёт ногами или возят даром — 0. Цена — у гейткипера ({@link PhantomMarketFares}), с выключенным ключом — {@code HunterTeleportFee}. */
	static long ticket(Player player, WorldObject shop)
	{
		return ticket(player, player.calculateDistance2D(shop), name(shop));
	}

	static long ticket(Player player, Town town)
	{
		return ticket(player, gap(player, town), town);
	}

	private static long ticket(Player player, double distance, Town town)
	{
		if ((distance <= PhantomHunterManager.MARKET_WALK) || PhantomHunterManager.teleportFree(player))
		{
			return 0;
		}
		return enabled() || PhantomFares.enabled() ? PhantomMarketFares.price(player, town) : PhantomHuntersConfig.HUNTER_TELEPORT_FEE;
	}

	/** Дорога туда и обратно: билет и перелёт с рынка на свой спот ({@link PhantomFares#back}). Билета не нужно — не стоит ничего. */
	static long road(Player player, Town town, long ticket)
	{
		return ticket <= 0 ? 0 : ticket + PhantomFares.back(player, town.x(), town.y());
	}

	/** На сколько с этого рынка до своего спота дороже, чем отсюда: на столько там вырастет запас на дорогу ({@link PhantomFares#reserve}), и свободных денег станет меньше. Оттуда ближе — число отрицательное. */
	static long grows(Player player, Town town, long ticket)
	{
		return ticket <= 0 ? 0 : road(player, town, ticket) - ticket - PhantomFares.reserve(player);
	}

	/** Куда прилетает покупатель этой лавки: кольцо у середины площади, как и раньше в Гиране. */
	static Location arrival(WorldObject shop)
	{
		final Town town = name(shop);
		final double angle = Rnd.nextDouble() * 2 * Math.PI;
		final int range = town == PhantomMarketTownModel.GIRAN ? 150 : 50;
		final int x = town.x() + (int) (Math.cos(angle) * range);
		final int y = town.y() + (int) (Math.sin(angle) * range);
		return new Location(x, y, GeoEngine.getInstance().getHeight(x, y, town.z()));
	}

	/**
	 * Где охотнику сесть с лавкой.
	 * @param stores город → сколько лавок охотников там уже
	 * @param was где он только что не смог сесть; {@code null} — первая попытка
	 */
	static Town choose(Player player, Map<String, Integer> stores, String was)
	{
		final Town second = enabled() ? _second : null;
		if (blocked(PhantomMarketTownModel.GIRAN))
		{
			return second;
		}
		if ((second == null) || blocked(second))
		{
			return PhantomMarketTownModel.GIRAN;
		}
		final int here = stores.getOrDefault(second.id(), 0);
		final int limit = PhantomHuntersConfig.HUNTER_MAX_STORES;
		final int quota = PhantomMarketTownModel.quota(limit, _here, _people);
		if (was != null)
		{
			return was.equals(second.id()) && (here < quota) ? second : PhantomMarketTownModel.GIRAN;
		}
		final Town at = player.calculateDistance2D(new Location(second.x(), second.y(), second.z())) <= PhantomHunterManager.MARKET_WALK ? second : of(player);
		return PhantomMarketTownModel.second(at, second, player.getLevel(), gap(player, second), gap(player, PhantomMarketTownModel.GIRAN), here, stores.getOrDefault(PhantomMarketTownModel.GIRAN.id(), 0), quota, limit) ? second : PhantomMarketTownModel.GIRAN;
	}

	private static double gap(Player player, Town town)
	{
		return Math.hypot(player.getX() - town.x(), player.getY() - town.y());
	}

	/** Свободное место на площади: поодаль от сидящих, со второй попытки — любое, дальше решит сама лавка. */
	static Location seat(Town town)
	{
		final List<Location> free = new ArrayList<>();
		final List<Player> seated = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if (player.isInStoreMode() && (Math.hypot(player.getX() - town.x(), player.getY() - town.y()) <= PhantomMarket.MARKET_RANGE))
			{
				seated.add(player);
			}
		}
		for (Seat seat : town.seats())
		{
			if (seated.stream().noneMatch(player -> Math.hypot(player.getX() - seat.x(), player.getY() - seat.y()) < PhantomHunterManager.STORE_SPACING))
			{
				free.add(new Location(seat.x(), seat.y(), seat.z(), seat.heading()));
			}
		}
		if (free.isEmpty())
		{
			final Seat any = town.seats().get(Rnd.get(town.seats().size()));
			return new Location(any.x(), any.y(), any.z(), any.heading());
		}
		return free.get(Rnd.get(free.size()));
	}

	// ---------- Самопроверка ----------

	static List<Town> towns()
	{
		final List<Town> towns = _towns;
		return towns == null ? List.of() : towns;
	}

	static Town second()
	{
		return _second;
	}

	/** Рынок в этом городе до {@link #restore}, мимо подсчёта населения. */
	static void force(Town town, int here, int people)
	{
		_nextReview = Long.MAX_VALUE;
		_here = here;
		_people = people;
		open(town, null, 0);
	}

	static void restore()
	{
		open(town(towns(), _state.town()), null, 0);
		_nextReview = 0;
	}
}