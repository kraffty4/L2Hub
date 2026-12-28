// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportWhereType;
import org.l2jmobius.gameserver.entity.zone.type.RespawnZone;
import org.l2jmobius.gameserver.managers.ZoneManager;

/**
 * L2Hub: в какой город отсюда вернёт свиток.<br>
 * Сервер ({@link MapRegionData#getNearestTownRespawn}) сперва смотрит свою зону возврата и только без неё — клетку карты. Одна клетка врёт: подземелье Elven Ruins по ней — гавань Гирана, а
 * возвращают оттуда на Говорящий остров, с Острова Дьявола — в сам Гиран. Где чат слышен и чья это земля, сервер решает по клетке, там зона ни при чём.
 */
final class PhantomReturnTown
{
	private PhantomReturnTown()
	{
	}

	/** @return имя города, куда его вернёт, как у {@link MapRegionData#getClosestTownName} */
	static String name(Player player)
	{
		final String point = point(player, player);
		final String town = point == null ? null : MapRegionData.getInstance().getMapRegionTown(point);
		return town == null ? MapRegionData.getInstance().getClosestTownName(player) : town;
	}

	/** @return куда вернёт его, если он встанет рядом с {@code at}: у самого NPC расы нет, и сервер вместо зоны ответил бы Говорящим островом */
	static Location landing(Player player, Creature at)
	{
		final String point = point(player, at);
		final Location town = point == null ? null : MapRegionData.getInstance().getSpawnLocByRegionName(point);
		return town == null ? MapRegionData.getInstance().getTeleToLocation(at, TeleportWhereType.TOWN) : town;
	}

	/** @return номер города для точки; зона, где каждой расе свой город, считается по клетке */
	static int locId(int x, int y, int z)
	{
		final RespawnZone zone = ZoneManager.getInstance().getZone(x, y, z, RespawnZone.class);
		final Set<String> points = zone == null ? Set.of() : Set.copyOf(zone.getAllRespawnPoints().values());
		final Location town = points.size() == 1 ? MapRegionData.getInstance().getSpawnLocByRegionName(points.iterator().next()) : null;
		return town == null ? MapRegionData.getInstance().getMapRegionLocId(x, y) : MapRegionData.getInstance().getMapRegionLocId(town.getX(), town.getY());
	}

	/** @return все точки, куда свиток ставит рядом с этим NPC, какой бы расы ни был игрок. Сервер отдаёт их по одной и вразброс, поэтому спрашивается много раз */
	static List<Location> square(Creature at)
	{
		final RespawnZone zone = ZoneManager.getInstance().getZone(at.getX(), at.getY(), at.getZ(), RespawnZone.class);
		final Map<Long, Location> square = new TreeMap<>();
		if (zone == null)
		{
			gather(square, () -> MapRegionData.getInstance().getTeleToLocation(at, TeleportWhereType.TOWN));
		}
		else
		{
			Set.copyOf(zone.getAllRespawnPoints().values()).forEach(point -> gather(square, () -> MapRegionData.getInstance().getSpawnLocByRegionName(point)));
		}
		return List.copyOf(square.values());
	}

	private static void gather(Map<Long, Location> square, Supplier<Location> next)
	{
		for (int i = 0; i < 40; i++)
		{
			final Location town = next.get();
			if (town != null)
			{
				square.put(((long) town.getX() << 32) | (town.getY() & 0xFFFFFFFFL), town);
			}
		}
	}

	private static String point(Player player, Creature at)
	{
		final RespawnZone zone = ZoneManager.getInstance().getZone(at.getX(), at.getY(), at.getZ(), RespawnZone.class);
		return zone == null ? null : zone.getRespawnPoint(player);
	}
}
