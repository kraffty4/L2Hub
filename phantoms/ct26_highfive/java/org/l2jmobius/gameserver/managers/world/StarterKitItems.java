package org.l2jmobius.gameserver.managers.world;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.ActionType;

/** Учебные вещи H5. Номер копии хранится в БД, номер оригинала нужен клиенту, комплекту брони и автозаряду. */
public final class StarterKitItems
{
	// Только дописывать в конец. Перестановка изменит уже выданные вещи. XML собирает tools/starter_kit_items.py.
	private static final int FIRST = 40300;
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

	/** В набор активных зарядов попадает номер, который видит клиент. */
	public static int shotId(int id)
	{
		return ((id >= FIRST) && (id < FIRST + 6)) ? original(id) : id;
	}

	private static int trainingShot(int id)
	{
		return switch (id)
		{
			case 1835, 1463, 1464, 3947, 3948, 3949 -> copyOf(id);
			default -> 0;
		};
	}

	/** При списании последнего заряда ярлык исчезает. Сохраняем автозаряд, если есть другая стопка. */
	public static boolean hasOtherShot(Player player, int itemId)
	{
		final int id = shotId(itemId);
		final int copy = trainingShot(id);
		return (copy != 0) && (player.getInventory().getItemByItemId(itemId == id ? copy : id) != null);
	}

	/** Сначала расходуем учебные. Если остатка уже мало на удар, используем обычную стопку. */
	public static Item shot(Player player, int id)
	{
		final var bag = player.getInventory();
		final int copy = trainingShot(id);
		final Item training = copy == 0 ? null : bag.getItemByItemId(copy);
		if (training == null)
		{
			return bag.getItemByItemId(id);
		}

		final Weapon weapon = player.getActiveWeaponItem();
		final int need = weapon == null ? 1 : (training.getTemplate().getDefaultAction() == ActionType.SPIRITSHOT) ? weapon.getSpiritShotCount() : weapon.getSoulShotCount();
		if (training.getCount() >= need)
		{
			return training;
		}
		final Item normal = bag.getItemByItemId(id);
		return normal != null ? normal : training;
	}
}
