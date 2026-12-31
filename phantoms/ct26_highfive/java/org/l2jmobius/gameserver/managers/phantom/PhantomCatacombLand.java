// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.data.xml.TeleporterData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportType;
import org.l2jmobius.gameserver.entity.actor.instance.Teleporter;
import org.l2jmobius.gameserver.entity.teleporter.TeleportLocation;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.Terrain;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Обычный хранитель врат и дорога от его высадки. Можно дойти до воды и без древней адены. */
final class PhantomCatacombLand
{
	private PhantomCatacombLand()
	{
	}

	/** Верхняя граница цены. Бесплатный уровень, скидку, карму, Орду и осаду проверит сам хранитель. */
	record Fare(int npc, int index, Point landing, long maximum)
	{
		boolean matches(Player hunter, Npc keeper)
		{
			if (!(keeper instanceof Teleporter) || (keeper.getId() != npc) ||
				(PhantomWallet.budget(hunter).market(true) < maximum))
			{
				return false;
			}
			final var holder = TeleporterData.getInstance().getHolder(npc, TeleportType.NORMAL.name());
			return (holder != null) && (index >= 0) && (index < holder.getLocations().size()) &&
				equals(fare(npc, holder.getLocation(index)));
		}
	}

	private static Fare fare(int npc, TeleportLocation loc)
	{
		if ((loc == null) || (loc.getFeeCount() < 0) || ((loc.getFeeId() != 57) && (loc.getFeeCount() != 0)))
		{
			return null;
		}
		return new Fare(npc, loc.getId(), new Point(loc.getX(), loc.getY(), loc.getZ()), loc.getFeeCount());
	}

	static List<Fare> choices(Npc keeper)
	{
		final List<Fare> result = new ArrayList<>();
		final var holder = TeleporterData.getInstance().getHolder(keeper.getId(), TeleportType.NORMAL.name());
		if (holder != null)
		{
			for (TeleportLocation loc : holder.getLocations())
			{
				final Fare offer = fare(keeper.getId(), loc);
				if (offer != null)
				{
					result.add(offer);
				}
			}
		}
		return result;
	}

	/** Поиск исполняется вне тика. До NPC достаточно подойти в радиус общения, до точки сбора нужно дойти. */
	static List<Point> walk(Terrain ground, Point from, Point to, int reach)
	{
		final Point start = ground.floor(from);
		final Point finish = ground.floor(to);
		if ((start == null) || (finish == null) || (Math.abs(start.z() - from.z()) > 400) ||
			(Math.abs(finish.z() - to.z()) > 400))
		{
			return null;
		}
		final List<Point> marks = new ArrayList<>();
		marks.add(start);
		if (start.distance(finish) > reach)
		{
			final var road = PhantomPath.far(start.x(), start.y(), start.z(), finish.x(), finish.y(), finish.z(),
				reach, 0, Integer.MAX_VALUE, null);
			if (road.points() == null)
			{
				return null;
			}
			for (var loc : road.points())
			{
				final Point step = new Point(loc.getX(), loc.getY(), loc.getZ());
				if (!step.equals(marks.getLast()))
				{
					marks.add(step);
				}
			}
		}
		if ((reach <= 16) && !marks.getLast().equals(finish))
		{
			marks.add(finish);
		}
		Point last = start;
		for (Point step : marks)
		{
			if (!step.equals(ground.floor(step)) || (!step.equals(last) && !ground.clear(last, step)))
			{
				return null;
			}
			last = step;
		}
		if ((last.distance(finish) > reach) || (Math.abs(last.z() - finish.z()) > 96) ||
			(!last.equals(finish) && !ground.clear(last, finish)))
		{
			return null;
		}
		return List.copyOf(marks);
	}
}
