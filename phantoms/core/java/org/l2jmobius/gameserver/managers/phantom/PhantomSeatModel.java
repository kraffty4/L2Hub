// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * L2Hub: очередь охотников на места {@code HuntersMax} (docs/PHANTOMS.md, раздел 4.120). Новые ветки классов приходят волной в конец таблицы, и без очереди мир с пределом не увидел бы
 * ни одной. Поэтому они стоят в ней вперемешку с прежними, но только на местах, которые ещё никем не заняты: созданных раньше очередь не двигает.
 * Без сервера и базы: проверяет {@code launcher/tests/test_hunter_seats.py}.
 */
final class PhantomSeatModel
{
	/**
	 * Строка таблицы.
	 * @param branch ветка классов
	 * @param veteran взрослый: приходит сразу своего уровня
	 * @param reserve запас «следующего поколения» (раздел 4.155), места не занимает
	 */
	record Row(String branch, boolean veteran, boolean reserve)
	{
	}

	/**
	 * Как разложена очередь этого мира. Хранится в базе: таблица вырастет, а прежние места останутся.
	 * @param kept сколько первых мест — по таблице, как было до новых веток
	 * @param size сколько строк было в таблице; те, что появились позже, встают за ними по порядку
	 */
	record Plan(int kept, int size)
	{
		String encode()
		{
			return kept + ":" + size;
		}
	}

	private PhantomSeatModel()
	{
	}

	/**
	 * @param text сохранённое {@link Plan#encode}
	 * @param rows строк в таблице сейчас
	 * @return план или {@code null}: нет, испорчен или таблица с тех пор стала короче
	 */
	static Plan parse(String text, int rows)
	{
		if ((text == null) || !text.matches("\\d{1,6}:\\d{1,6}"))
		{
			return null;
		}
		final String[] parts = text.split(":");
		final Plan plan = new Plan(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
		return (plan.size() == 0) || (plan.size() > rows) || (plan.kept() > plan.size()) ? null : plan;
	}

	/**
	 * Первый план мира: места до последнего уже созданного охотника не меняются. Мир новый — вперемешку стоят все.
	 * @param rows таблица
	 * @param created создан ли персонаж строки
	 * @return план
	 */
	static Plan first(List<Row> rows, boolean[] created)
	{
		int seat = 0;
		int kept = 0;
		for (int i = 0; i < rows.size(); i++)
		{
			if (!rows.get(i).reserve())
			{
				seat++;
				kept = created[i] ? seat : kept;
			}
		}
		return new Plan(kept, rows.size());
	}

	/**
	 * @param rows таблица
	 * @param plan план мира
	 * @return место каждой строки: сначала очередь, за ней запас в порядке таблицы
	 */
	static int[] order(List<Row> rows, Plan plan)
	{
		final List<Integer> regular = new ArrayList<>();
		final List<Integer> grown = new ArrayList<>();
		final List<Integer> reserve = new ArrayList<>();
		for (int i = 0; i < rows.size(); i++)
		{
			(rows.get(i).reserve() ? reserve : i < plan.size() ? regular : grown).add(i);
		}

		// Новая ветка — та, что целиком стоит во второй половине таблицы.
		final Map<String, Integer> firstSeat = new HashMap<>();
		for (int seat = 0; seat < regular.size(); seat++)
		{
			firstSeat.putIfAbsent(rows.get(regular.get(seat)).branch(), seat);
		}
		final int kept = Math.min(plan.kept(), regular.size());
		final List<Integer> queue = new ArrayList<>(regular.subList(0, kept));
		final List<Integer> old = new ArrayList<>();
		final List<Integer> fresh = new ArrayList<>();
		for (int row : regular.subList(kept, regular.size()))
		{
			((firstSeat.get(rows.get(row).branch()) * 2) >= regular.size() ? fresh : old).add(row);
		}

		// Прежние остаются в порядке таблицы, новые входят между ними поровну: и ветки, и взрослые с новичками.
		final Map<Integer, Double> at = new HashMap<>();
		spread(old, at);
		final Map<String, List<Integer>> groups = new HashMap<>();
		for (int row : fresh)
		{
			groups.computeIfAbsent(rows.get(row).branch() + rows.get(row).veteran(), key -> new ArrayList<>()).add(row);
		}
		groups.values().forEach(group -> spread(group, at));
		fresh.sort(Comparator.<Integer> comparingDouble(at::get).thenComparingInt(row -> row));
		spread(fresh, at);
		old.addAll(fresh);
		old.sort(Comparator.<Integer> comparingDouble(at::get).thenComparingInt(row -> row));
		queue.addAll(old);
		queue.addAll(grown);
		queue.addAll(reserve);

		final int[] order = new int[rows.size()];
		for (int seat = 0; seat < queue.size(); seat++)
		{
			order[queue.get(seat)] = seat;
		}
		return order;
	}

	/** Ставит строки списка на отрезок от 0 до 1 через равные промежутки. */
	private static void spread(List<Integer> list, Map<Integer, Double> at)
	{
		for (int i = 0; i < list.size(); i++)
		{
			at.put(list.get(i), (i + 0.5) / list.size());
		}
	}
}
