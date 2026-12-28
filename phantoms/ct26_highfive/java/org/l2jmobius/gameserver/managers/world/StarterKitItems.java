// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ActionType;

/** Учебные вещи H5. В базе хранится копия. Комплект и грейд считаются по оригиналу, клиенту показываем отдельное имя. */
public final class StarterKitItems
{
	// Только дописывать в конец. Перестановка изменит уже выданные вещи. XML собирает tools/starter_kit_items.py.
	private static final int FIRST = 40300;
	private static final int SHOT_PAIRS = 6;
	private static final int[] ORIGINALS =
	{
		1835, 1463, 1464, 3947, 3948, 3949,
		17, 1341, 1342, 9633, 9634,
		68, 2499, 135, 5284, 70, 5286, 2529, 2572,
		87, 159, 2503, 16, 297, 299, 219, 225, 228,
		273, 280, 286, 257, 262, 266, 177, 188, 206,
		9226, 9296, 9225, 9292, 9227, 9300,
		625, 2493, 2497, 909, 846, 878, 914, 851, 882, 919, 857, 888,
		26, 34, 1148, 51, 39, 352, 2378, 2411, 2449, 2425, 356, 2414, 2462, 2438,
		27, 33, 395, 417, 2424, 2448, 401, 2437, 2461,
		1102, 1105, 437, 470, 2450, 442, 473, 2463, 603
	};

	// Только для показа в сумке. У Common Item и Mysterious свои правила, вес и навыки, их не наследуем.
	// Нумерация здесь та же, что у ORIGINALS. Три части Divine не переименованы, у сапог нет пары.
	private static final int[] DISPLAY =
	{
		21845, 21846, 21847, 21851, 21852, 21853,
		17, 1341, 1342, 9633, 9634,
		68, 11733, 11853, 5284, 11736, 11843, 11719, 11846,
		87, 11727, 11856, 16, 11725, 11858, 219, 11726, 11863,
		273, 11728, 11857, 257, 11730, 11839, 177, 11737, 11855,
		11734, 11849, 11724, 11854, 11735, 11844,
		625, 12063, 12143, 909, 846, 878, 12324, 12325, 12323, 919, 857, 888,
		26, 34, 1148, 51, 39, 12059, 12060, 12064, 12061, 12062, 12144, 12145, 12141, 12142,
		27, 33, 12054, 12052, 12053, 12055, 12135, 12136, 12134,
		1102, 1105, 12057, 12058, 12065, 442, 473, 2463, 603
	};

	private StarterKitItems()
	{
	}

	public static int copyOf(int id)
	{
		for (int i = 0; i < ORIGINALS.length; i++)
		{
			if (ORIGINALS[i] == id)
			{
				return FIRST + i;
			}
		}
		throw new IllegalArgumentException("Unknown starter item " + id);
	}

	public static int original(int id)
	{
		return ((id >= FIRST) && (id < FIRST + ORIGINALS.length)) ? ORIGINALS[id - FIRST] : id;
	}

	public static int display(int id)
	{
		return ((id >= FIRST) && (id < FIRST + DISPLAY.length)) ? DISPLAY[id - FIRST] : id;
	}

	/** Парная стопка того же типа и грейда в сумке. Чужой номер, включая настоящие Mysterious, не переадресуем. */
	public static int otherShot(int id)
	{
		if ((id >= FIRST) && (id < FIRST + SHOT_PAIRS))
		{
			return original(id);
		}
		for (int i = 0; i < SHOT_PAIRS; i++)
		{
			if (ORIGINALS[i] == id)
			{
				return FIRST + i;
			}
		}
		return 0;
	}

	/** Клиент шлёт видимый номер, но у настоящих Mysterious в сумке такой же. Решает наличие предмета. */
	public static int shownShot(int id)
	{
		for (int i = 0; i < SHOT_PAIRS; i++)
		{
			if (DISPLAY[i] == id)
			{
				return FIRST + i;
			}
		}
		return 0;
	}

	/** Двенадцать бит — две стопки каждого из первых шести номеров. */
	public static int shotBit(int id)
	{
		for (int i = 0; i < SHOT_PAIRS; i++)
		{
			if (id == ORIGINALS[i])
			{
				return 1 << i;
			}
			if (id == FIRST + i)
			{
				return 1 << (SHOT_PAIRS + i);
			}
		}
		return 0;
	}

	public static java.util.List<Integer> savedShots(int mask)
	{
		final java.util.List<Integer> ids = new java.util.ArrayList<>();
		for (int i = 0; i < SHOT_PAIRS; i++)
		{
			if ((mask & shotBit(ORIGINALS[i])) != 0)
			{
				ids.add(ORIGINALS[i]);
			}
			if ((mask & shotBit(FIRST + i)) != 0)
			{
				ids.add(FIRST + i);
			}
		}
		return ids;
	}
}
