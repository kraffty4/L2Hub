// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.l2jmobius.gameserver.data.xml.TeleporterData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Teleporter;
import org.l2jmobius.gameserver.entity.actor.instance.Warehouse;
import org.l2jmobius.gameserver.entity.teleporter.TeleportHolder;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub: городские гейткиперы (docs/PHANTOMS.md, раздел 4.189).<br>
 * Телепортер телепортеру рознь: в Руне рядом стоят подъёмники между ярусами и зеркало Триола, из города они не отправляют. А видимость {@link World} кончается
 * соседними регионами (2048 по сторонам и по высоте), и настоящий гейткипер на другом краю Адена или под верхним ярусом Руны в неё не попадает. Поэтому
 * список — свой, по всему миру, и только из тех, кто отправляет далеко.
 */
final class PhantomGates
{
	/** Дальше по прямой гейткипера не ищем. С верхнего яруса Руны до нижнего — до 6100; соседние города не ближе 14000. */
	static final int RANGE = 7000;
	/** Место назначения дальше этого — уже не тот же город. */
	private static final int AWAY = 10000;
	/** Стоят они на месте, но после перезагрузки спавна объект новый. */
	private static final long REFRESH = 300000;
	/** Точка перед NPC: столько от него, чтобы не упираться. */
	private static final int STAND = 60;
	/** Выше или ниже этого — другой этаж: рядом по карте ещё не значит рядом. */
	private static final int FLOOR = 200;

	private static volatile List<Npc> _gates = List.of();
	private static volatile List<Npc> _keepers = List.of();
	private static volatile long _scannedAt;

	private PhantomGates()
	{
	}

	/**
	 * @return ближайший гейткипер этого города или {@code null}
	 */
	static Npc nearest(Player player)
	{
		Npc nearest = null;
		double best = RANGE;
		for (Npc npc : gates(System.currentTimeMillis()))
		{
			final double distance = player.calculateDistance2D(npc);
			if ((distance < best) && npc.isSpawned() && (npc.getInstanceId() == player.getInstanceId()))
			{
				nearest = npc;
				best = distance;
			}
		}
		return nearest;
	}

	/** @return гейткиперы всех городов: по одному и больше на город ({@code PhantomErrands}) */
	static List<Npc> towns()
	{
		return gates(System.currentTimeMillis()).stream().filter(npc -> npc.isSpawned() && (npc.getInstanceId() == 0) && npc.isInsideZone(ZoneId.PEACE)).toList();
	}

	/**
	 * @return кладовщики в {@link #RANGE}, ближний первым: их видимость {@link World} тоже режет
	 */
	static List<Npc> keepers(Player player)
	{
		gates(System.currentTimeMillis());
		final List<Npc> near = new ArrayList<>();
		for (Npc npc : _keepers)
		{
			if (npc.isSpawned() && (npc.getInstanceId() == player.getInstanceId()) && (player.calculateDistance2D(npc) < RANGE))
			{
				near.add(npc);
			}
		}
		near.sort(Comparator.comparingDouble(npc -> player.calculateDistance2D(npc)));
		return near;
	}

	private static List<Npc> gates(long now)
	{
		if ((now - _scannedAt) >= (_gates.isEmpty() ? 10000 : REFRESH))
		{
			_scannedAt = now;
			final List<Npc> gates = new ArrayList<>();
			final List<Npc> keepers = new ArrayList<>();
			for (WorldObject object : World.getVisibleObjects())
			{
				if ((object instanceof Teleporter) && leavesTown((Npc) object))
				{
					gates.add((Npc) object);
				}
				else if (object instanceof Warehouse)
				{
					keepers.add((Npc) object);
				}
			}
			_keepers = keepers;
			_gates = gates;
		}
		return _gates;
	}

	/** Обычный список или список без имени ведёт дальше {@link #AWAY}. Списков нет вовсе (Classic, Essence: карта в клиенте) — по титулу. */
	private static boolean leavesTown(Npc npc)
	{
		boolean listed = false;
		for (String type : new String[] { "NORMAL", "OTHER" })
		{
			final TeleportHolder holder = TeleporterData.getInstance().getHolder(npc.getId(), type);
			if (holder == null)
			{
				continue;
			}
			listed = true;
			for (Location to : holder.getLocations())
			{
				if (Math.hypot(to.getX() - npc.getX(), to.getY() - npc.getY()) > AWAY)
				{
					return true;
				}
			}
		}
		return !listed && (npc.getTitle() != null) && npc.getTitle().endsWith("Gatekeeper");
	}

	/**
	 * Точка перед гейткипером со стороны охотника. За спиной у него бывает стена или навес: тогда {@code getHeight} отвечает высотой крыши, и пути туда нет —
	 * берём ближайшую сторону, куда от NPC можно шагнуть.
	 */
	static Location stand(Player player, Npc npc)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		final double angle = Math.atan2(player.getY() - npc.getY(), player.getX() - npc.getX());
		for (int side = 0; side < 8; side++)
		{
			// 0, 45, -45, 90, -90 и так далее.
			final double turn = Math.toRadians(((side + 1) / 2) * 45 * ((side % 2) == 0 ? -1 : 1));
			final int x = npc.getX() + (int) (Math.cos(angle + turn) * STAND);
			final int y = npc.getY() + (int) (Math.sin(angle + turn) * STAND);
			final int z = geo.getHeight(x, y, npc.getZ());
			if (PhantomCompat.canMoveToTarget(geo, npc.getX(), npc.getY(), npc.getZ(), x, y, z, player.getInstanceId()))
			{
				return new Location(x, y, z);
			}
		}
		return new Location(npc.getX(), npc.getY(), npc.getZ());
	}

	/** На том же этаже, что и точка у гейткипера. */
	static boolean sameFloor(Player player, Location at)
	{
		return Math.abs(player.getZ() - at.getZ()) <= FLOOR;
	}
}
