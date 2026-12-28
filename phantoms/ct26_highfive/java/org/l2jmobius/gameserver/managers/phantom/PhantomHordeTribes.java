// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.*;

/** Снимок спавнов. Численность влияет на состав колонны, но не даёт густому лагерю вытеснить соседние племена. */
final class PhantomHordeTribes
{
	record Site(int id, String name, String clan, int level, double hp, int count, int x, int y) {}

	record Tribe(String name, int level, int sector, List<Site> kinds)
	{
		int[] column(int size)
		{
			final int[] result = new int[size];
			final int ordinary = size / 2;
			final int total = kinds.stream().mapToInt(Site::count).sum();
			// Равные интервалы по накопленной численности, с серединой первого интервала вместо округления каждого вида.
			for (int i = 0, j = 0, end = kinds.getFirst().count(); i < ordinary; i++)
			{
				final long at = ((2L * i + 1) * total) / (2 * ordinary);
				while (at >= end)
				{
					end += kinds.get(++j).count();
				}
				result[i] = kinds.get(j).id();
			}
			final var strong = kinds.stream().sorted(Comparator.comparingDouble(Site::hp).reversed()).limit(2).toList();
			for (int i = ordinary; i < size - 1; i++)
			{
				result[i] = strong.get((i - ordinary) % strong.size()).id();
			}
			result[size - 1] = kinds.stream().max(Comparator.comparingInt(Site::level)
				.thenComparingInt(s -> s.name().matches(".*(Overlord|Chieftain|Leader).*") ? 1 : 0)
				.thenComparingDouble(Site::hp)).orElseThrow().id();
			return result;
		}
	}

	private static String group(Site s)
	{
		return s.clan().isBlank() ? "name:" + s.name().split(" ", 2)[0] : "clan:" + s.clan();
	}

	private static String label(List<Site> kinds)
	{
		String name = kinds.getFirst().name();
		for (Site s : kinds)
		{
			while (!s.name().equals(name) && !s.name().startsWith(name + " "))
			{
				final int space = name.lastIndexOf(' ');
				if (space < 0)
				{
					for (String word : kinds.getFirst().name().split(" "))
					{
						if (kinds.stream().allMatch(k -> Arrays.asList(k.name().split(" ")).contains(word)))
						{
							return word;
						}
					}
					return "forest creatures";
				}
				name = name.substring(0, space);
			}
		}
		return name;
	}

	/** Пропускаем неподходящих. Повтор допустим, только если больше некому выйти. */
	static int pick(List<Tribe> tribes, int turn, String last, int[] guards, int gap, int need)
	{
		int fallback = -1;
		for (int i = 0; i < tribes.size(); i++)
		{
			final int index = Math.floorMod(turn + i,tribes.size());
			final Tribe tribe = tribes.get(index);
			if (Arrays.stream(guards).filter(level -> Math.abs(level - tribe.level()) <= gap).count() >= need)
			{
				if (!tribe.name().equals(last))
				{
					return index;
				}
				fallback = index;
			}
		}
		return fallback;
	}

	private static boolean enough(List<Site> family)
	{
		return family.size() >= 3 || (family.size() == 2 && family.stream().mapToInt(Site::count).sum() >= 20);
	}

	static List<Tribe> around(List<Site> sites, int x, int y)
	{
		// Для указателя стороны света берём ближайший лагерь вида. Порядок в SpawnTable не задан.
		final Comparator<Site> nearest = Comparator.comparingDouble((Site s) -> Math.hypot(s.x() - x, s.y() - y))
			.thenComparingInt(Site::x).thenComparingInt(Site::y);
		Integer baseline = null;
		final Map<String, Tribe> nearby = new TreeMap<>();
		for (int range : new int[] {14000, 17000, 20000, 23000, 25000})
		{
			final Map<String, Map<Integer, Site>> groups = new TreeMap<>();
			for (Site s : sites)
			{
				if ((s.count() > 0) && (Math.hypot(s.x() - x, s.y() - y) <= range))
				{
					groups.computeIfAbsent(group(s), k -> new TreeMap<>()).merge(s.id(), s, (a,b) ->
					{
						final Site camp = (nearest.compare(a, b) <= 0) ? a : b;
						return new Site(a.id(), a.name(), a.clan(), a.level(), a.hp(), a.count() + b.count(), camp.x(), camp.y());
					});
				}
			}
			if (groups.isEmpty())
			{
				continue;
			}
			// Медиана по племенам. При двух лагерях нижняя середина оставляет Тимак, даже если соседей 83 уровня сотни.
			final int[] levels = groups.values().stream().mapToInt(g -> median(g.values())).sorted().toArray();
			final int local = baseline != null ? baseline : levels[(levels.length - 1) / 2];
			final List<Tribe> result = new ArrayList<>();
			for (var entries : groups.values())
			{
				final var localKinds = entries.values().stream().filter(s -> Math.abs(s.level() - local) <= 12).toList();
				// В данных Глудио и пауки Araneid, и ящеры Maille помечены LIZARDMAN.
				final Map<String,List<Site>> families = new TreeMap<>();
				for (Site s : localKinds)
				{
					families.computeIfAbsent(s.name().split(" ", 2)[0], k -> new ArrayList<>()).add(s);
				}
				final List<List<Site>> separate = new ArrayList<>();
				final List<Site> rest = new ArrayList<>();
				for (List<Site> family : families.values())
				{
					if (enough(family))
					{
						separate.add(family);
					}
					else
					{
						rest.addAll(family);
					}
				}
				separate.add(rest);
				for (var kinds : separate)
				{
					if (enough(kinds))
					{
						final Site camp = kinds.stream().max(Comparator.comparingInt(Site::count)).orElseThrow();
						final int sector = Math.floorMod((int) Math.round(Math.atan2(camp.y() - y, camp.x() - x) * 4 / Math.PI), 8);
						result.add(new Tribe(label(kinds), median(kinds), sector, List.copyOf(kinds)));
					}
				}
			}
			for (Tribe group : result)
			{
				baseline = local;
				nearby.putIfAbsent(group.name(), group);
			}
			if (nearby.size() >= 2)
			{
				break;
			}
		}
		return List.copyOf(nearby.values());
	}

	private static int median(Collection<Site> kinds)
	{
		return kinds.stream().mapToInt(Site::level).sorted().toArray()[(kinds.size() - 1) / 2];
	}
}
