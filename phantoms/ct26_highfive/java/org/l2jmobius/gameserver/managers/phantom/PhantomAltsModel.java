// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * L2Hub: что можно настоящему герою под ИИ (docs/PHANTOMS.md, раздел 4.198). Три уровня — сервер, аккаунт, персонаж; действует ближайший заданный ответ.<br>
 * Для вызова явный запрет аккаунта или героя окончательный.
 * Правила те же, что в лаунчере ({@code l2hub/alts.py}); одинаковость держит {@code tests/test_alts.py}. Без сервера и базы.
 */
final class PhantomAltsModel
{
	/** Порядок — порядок столбцов таблицы {@code l2hub_alts}. */
	enum Right
	{
		LIVE(true),
		SUMMON(true),
		HUNT(true),
		PARTY(true),
		TRADE(false),
		CRAFT(false),
		UPGRADE(false),
		EVENTS(false);

		final boolean common;

		Right(boolean common)
		{
			this.common = common;
		}

		String column()
		{
			return name().toLowerCase();
		}
	}

	/**
	 * Строка таблицы.
	 * @param scope {@code s} — сервер, {@code a} — аккаунт, {@code c} — персонаж
	 * @param target пусто, аккаунт или номер персонажа
	 * @param born дата создания персонажа: номер удалённого Mobius выдаёт снова
	 * @param answers по {@link Right}; {@code null} — «как выше»
	 */
	record Row(String scope, String target, String born, Boolean[] answers)
	{
	}

	static final int ADENA = 57;

	/**
	 * Что у героя было и стало.
	 * @param items номер вещи — сколько всего
	 */
	record Totals(int level, long exp, Map<Integer, Long> items)
	{
	}

	private PhantomAltsModel()
	{
	}

	static Set<Right> rights(Collection<Row> rows, String account, int id, String born)
	{
		final Row server = find(rows, "s", "");
		final Row owner = find(rows, "a", account);
		final Row found = find(rows, "c", String.valueOf(id));
		final Row own = (found != null) && found.born().equals(born) ? found : null;
		final Set<Right> result = EnumSet.noneOf(Right.class);
		for (Right right : Right.values())
		{
			boolean yes = right.common;
			for (Row row : new Row[]
			{
				server,
				owner,
				own
			})
			{
				if ((row != null) && (row.answers()[right.ordinal()] != null))
				{
					yes = row.answers()[right.ordinal()];
				}
			}
			if ((right == Right.SUMMON) && (owner != null) && Boolean.FALSE.equals(owner.answers()[right.ordinal()]))
			{
				// Даже если герой разрешал вызов раньше, запрет на весь аккаунт действует сразу для всех.
				continue;
			}
			if (yes)
			{
				result.add(right);
			}
		}
		return result;
	}

	/**
	 * @return прибыло и убыло по видам вещей, самое заметное первым; без изменений — нет
	 */
	static Map<Integer, Long> changes(Totals before, Totals after)
	{
		final Set<Integer> ids = new TreeSet<>(before.items().keySet());
		ids.addAll(after.items().keySet());
		final Map<Integer, Long> all = new HashMap<>();
		for (int id : ids)
		{
			final long change = after.items().getOrDefault(id, 0L) - before.items().getOrDefault(id, 0L);
			if (change != 0)
			{
				all.put(id, change);
			}
		}
		final Map<Integer, Long> sorted = new LinkedHashMap<>();
		all.entrySet().stream().sorted(Comparator.comparingLong((Map.Entry<Integer, Long> entry) -> -Math.abs(entry.getValue())).thenComparing(Map.Entry::getKey)).forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
		return sorted;
	}

	/**
	 * Отдых между боями: сел на исходе сил — встаёт, когда набрался.
	 */
	static boolean rests(boolean resting, int hp, int mp, boolean caster)
	{
		// Воину ради маны сидеть незачем: бьёт и без неё.
		return resting ? (hp < 85) || (caster && (mp < 80)) : (hp < 50) || (caster && (mp < 30));
	}

	/**
	 * @return моб по силам одному и ещё даёт опыт
	 */
	static boolean fair(int hero, int monster)
	{
		return (monster >= (hero - 8)) && (monster <= (hero + 2));
	}

	private static Row find(Collection<Row> rows, String scope, String target)
	{
		for (Row row : rows)
		{
			if (row.scope().equals(scope) && row.target().equalsIgnoreCase(target))
			{
				return row;
			}
		}
		return null;
	}
}