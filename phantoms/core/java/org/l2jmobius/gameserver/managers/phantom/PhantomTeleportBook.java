// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomTeleportLands.Land;

/**
 * Каталог направлений доски. Этот класс выбирает данные и команды. Разметка в PhantomTeleportPage,
 * право на перелёт и списание денег по-прежнему у HomeBoard, L2HubBoard и X10FarmSpots.
 */
public final class PhantomTeleportBook
{
	public enum Farm { NONE, OFF, ON }

	public record Link(String name, String command) {}
	public record Stop(String place, String levels, String population, Link travel) {}
	public record Section(String heading, String note, List<Link> choices, int columns, List<Stop> stops) {}
	public record Turn(int page, int pages, String prefix) {}
	public record Page(String title, List<Section> sections, Turn turn, List<Link> bottom) {}

	private static final String SPOTS = "_bbshubspots";
	private static final String TOWN = "_bbsteleport;";
	private static final Pattern LINK = Pattern.compile("<button value=\"([^\"<>]+)\" action=\"bypass (_bbsteleport;\\w+)\"");
	private static final int[] BANDS = { 1, 10, 20, 30, 40, 50, 60, 70, 80 };
	private static final int PER_PAGE = 10;

	private record Key(int band, String name, int min, int max) {}

	/** Старый выбор по уровню. Из тёзок одной полосы и разброса оставляем самый населённый спот.
	 * Делим по землям уже отобранные номера, чтобы оба пути вели к одному и тому же входу. */
	private static final class Index
	{
		final List<HuntSpot> all;
		final Map<Integer, List<Integer>> bands = new HashMap<>();
		final Map<String, List<Integer>> lands = new HashMap<>();

		Index(List<HuntSpot> spots)
		{
			all = spots;
			final Map<Key, Integer> best = new HashMap<>();
			for (int i = 0; i < all.size(); i++)
			{
				final HuntSpot spot = all.get(i);
				if (spot.level < BANDS[0])
				{
					continue;
				}
				final Key key = new Key(band(spot.level), spot.name, spot.min, spot.max);
				final Integer old = best.get(key);
				if ((old == null) || (spot.mobs > all.get(old).mobs))
				{
					best.put(key, i);
				}
			}
			final List<Integer> ordered = new ArrayList<>(best.values());
			ordered.sort(Comparator.<Integer> comparingInt(i -> all.get(i).level).thenComparing(i -> all.get(i).name).thenComparingInt(i -> i));
			for (int i : ordered)
			{
				final HuntSpot spot = all.get(i);
				bands.computeIfAbsent(band(spot.level), k -> new ArrayList<>()).add(i);
				lands.computeIfAbsent(PhantomTeleportLands.region(spot.region).key(), k -> new ArrayList<>()).add(i);
			}
		}
	}

	// HuntSpotData.load() меняет ссылку на список целиком. После перечитывания номера считаем заново.
	private static volatile Index last;

	private static Index index(List<HuntSpot> all)
	{
		Index result = last;
		if ((result == null) || (result.all != all))
		{
			result = new Index(all);
			last = result;
		}
		return result;
	}

	private static int band(int level)
	{
		int result = BANDS[0];
		for (int start : BANDS)
		{
			if (start > level)
			{
				break;
			}
			result = start;
		}
		return result;
	}

	private static String range(int from)
	{
		for (int next : BANDS)
		{
			if (next > from)
			{
				return from + "-" + (next - 1);
			}
		}
		return from + "+";
	}

	private static int number(String[] args, int at)
	{
		return (args.length > at) && args[at].matches("[0-9]{1,9}") ? Integer.parseInt(args[at]) : 0;
	}

	private final boolean en;
	private final String cost;
	private final Map<String, Link> towns = new LinkedHashMap<>();

	private PhantomTeleportBook(String html, boolean english, int price)
	{
		en = english;
		cost = price > 0 ? t(" · цена телепорта ", " · teleport fee ") + String.format(java.util.Locale.ROOT, "%,d", price) : "";
		final Matcher link = LINK.matcher(html == null ? "" : html);
		while (link.find())
		{
			final String action = link.group(2);
			final String key = action.substring(TOWN.length());
			towns.put(key, new Link(en ? link.group(1) : PhantomTeleportLands.town(key, link.group(1)), action));
		}
	}

	private String t(String ru, String english)
	{
		return en ? english : ru;
	}

	private Link home()
	{
		return new Link(t("К телепорту", "Teleport menu"), SPOTS);
	}

	private Link levels()
	{
		return new Link(t("По уровню мобов", "By monster level"), SPOTS + " levels");
	}

	private Link cities()
	{
		return new Link(t("Все города", "All towns"), SPOTS + " towns");
	}

	private Section areas(Farm farm)
	{
		final String title = t("Фарм-споты", "Farming areas");
		if (farm == Farm.OFF)
		{
			return new Section(t("Фарм-споты выключены", "Farming areas disabled"),
				t("Настройки сервера / Фарм-споты / Дополнительные фарм-споты", "Server settings / Farming areas / Extra farming spots"), List.of(), 0, List.of());
		}
		return new Section(title, "", List.of(
			new Link(t("Увеличенные споты", "Expanded areas"), "_bbshubfarm spots recommended 0"),
			new Link(t("Усиленные: адена x2", "Stronger: adena x2"), "_bbshubfarm spots adena 0")), 2, List.of());
	}

	private Page start(Index index, Farm farm)
	{
		final List<Section> sections = new ArrayList<>();
		if (farm != Farm.NONE)
		{
			sections.add(areas(farm));
		}
		final List<Link> choices = new ArrayList<>();
		for (Land land : PhantomTeleportLands.LANDS)
		{
			if (towns.containsKey(land.town()) || index.lands.containsKey(land.key()))
			{
				choices.add(new Link(land.title(en), SPOTS + " land " + land.key() + " 0"));
			}
		}
		sections.add(new Section(t("Земли", "Territories") + cost, "", choices, 3, List.of()));
		return new Page(t("Телепорт", "Teleport"), sections, null, towns.isEmpty() ? List.of(levels()) : List.of(cities(), levels()));
	}

	private Page bands(Index index)
	{
		final List<Link> choices = new ArrayList<>();
		for (int start : BANDS)
		{
			final int count = index.bands.getOrDefault(start, List.of()).size();
			choices.add(new Link(range(start) + " (" + count + ")", SPOTS + " " + start));
		}
		return new Page(t("Телепорт", "Teleport"), List.of(new Section(levels().name() + cost, "", choices, 3, List.of())), null, List.of(home()));
	}

	/** В Classic и Essence у доски есть только прежние городские маршруты. */
	public static Page towns(String html, boolean english, int price)
	{
		return new PhantomTeleportBook(html, english, price).cityList(false);
	}

	private Page cityList(boolean withSpots)
	{
		final String title = t("Телепорт", "Teleport");
		final String empty = towns.isEmpty() ? t("Города недоступны.", "Towns are unavailable.") : "";
		if (withSpots)
		{
			final Section group = new Section(cities().name() + cost, empty, List.copyOf(towns.values()), 3, List.of());
			return new Page(title, List.of(group), null, List.of(home(), levels()));
		}
		// В mapregion обеих хроник одинаковый castle для города и окрестных поселений.
		final List<Section> sections = new ArrayList<>();
		final Map<String, Link> more = new LinkedHashMap<>(towns);
		territory(sections, more, "Gludio", "Gludin", "TalkingIsland");
		territory(sections, more, "Dion");
		territory(sections, more, "Giran");
		territory(sections, more, "Oren", "Elven", "DarkElven");
		territory(sections, more, "Aden", "Hunters");
		territory(sections, more, "Schuttgart", "Dwarven", "Orc");
		if (!more.isEmpty() || sections.isEmpty())
		{
			sections.add(new Section(PhantomTeleportLands.region("Others").title(en), empty, List.copyOf(more.values()), 3, List.of()));
		}
		return new Page(title + cost, sections, null, List.of());
	}

	private void territory(List<Section> sections, Map<String, Link> more, String capital, String... villages)
	{
		final List<Link> cities = new ArrayList<>();
		if (more.containsKey(capital))
		{
			cities.add(more.remove(capital));
		}
		for (String village : villages)
		{
			if (more.containsKey(village))
			{
				cities.add(more.remove(village));
			}
		}
		if (!cities.isEmpty())
		{
			final String name = PhantomTeleportLands.region(capital).title(en);
			sections.add(new Section(name, "", cities, cities.size(), List.of()));
		}
	}

	private Page places(Index index, Land land, int start, int requested)
	{
		final boolean byLand = land != null;
		final List<Integer> points = byLand ? index.lands.getOrDefault(land.key(), List.of()) : index.bands.getOrDefault(start, List.of());
		final int pages = Math.max(1, (points.size() + PER_PAGE - 1) / PER_PAGE);
		final int page = Math.min(requested, pages - 1);
		final String title = byLand ? land.title(en) : t("Мобы ", "Monsters ") + range(start);
		final String command = SPOTS + (byLand ? " land " + land.key() : " " + start);
		final List<Stop> rows = new ArrayList<>();
		if (byLand && towns.containsKey(land.town()))
		{
			rows.add(new Stop(t("Город или деревня", "Town or village"), "", "", towns.get(land.town())));
		}
		for (int id : points.subList(page * PER_PAGE, Math.min(points.size(), (page + 1) * PER_PAGE)))
		{
			final HuntSpot spot = index.all.get(id);
			final String name = PhantomTeleportNames.place(spot.name, PhantomTeleportLands.region(spot.region).title(en), id, en, byLand);
			final String levels = spot.min == spot.max ? Integer.toString(spot.min) : spot.min + "-" + spot.max;
			// Номер — индекс в полном файле. При отказе последним полем возвращаем ту же землю и страницу.
			final String action = SPOTS + " go " + id + " " + band(spot.level) + " " + page + (byLand ? " " + land.key() : "");
			rows.add(new Stop(name, levels, t("мобов ", "mobs ") + spot.mobs, new Link(t("Телепорт", "Teleport"), action)));
		}
		final String heading = points.isEmpty() ? t("Города", "Towns") : t("Места и уровни мобов", "Places and monster levels");
		final String empty = rows.isEmpty() ? t("Мест нет.", "No destinations.") : "";
		final Section group = new Section(heading + cost, empty, List.of(), 0, rows);
		return new Page(title, List.of(group), new Turn(page, pages, command), List.of(home(), levels()));
	}

	/** Аргументы старых ссылок с первой границей уровня и номером страницы по-прежнему разбираются. */
	public static Page open(List<HuntSpot> all, String html, boolean english, int price, Farm farm, String[] args)
	{
		final PhantomTeleportBook book = new PhantomTeleportBook(html, english, price);
		final Index index = index(all);
		final String mode = args.length > 1 ? args[1] : "";
		if (mode.equals("levels"))
		{
			return book.bands(index);
		}
		if (mode.equals("towns"))
		{
			return book.cityList(true);
		}
		final boolean go = mode.equalsIgnoreCase("go");
		final int key = go ? 5 : 2;
		if (((go && (args.length > 5)) || mode.equals("land")) && (args.length > key))
		{
			final Land land = PhantomTeleportLands.region(args[key]);
			if (land.key().equals(args[key]) && (book.towns.containsKey(land.town()) || index.lands.containsKey(land.key())))
			{
				return book.places(index, land, 0, number(args, go ? 4 : 3));
			}
			return book.start(index, farm);
		}
		final int start = number(args, go ? 3 : 1);
		if ((start > 0) && (band(start) == start))
		{
			return book.places(index, null, start, number(args, go ? 4 : 2));
		}
		return book.start(index, farm);
	}
}
