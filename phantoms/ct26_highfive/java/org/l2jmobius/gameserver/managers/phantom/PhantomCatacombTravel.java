// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.children;
import static org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.number;
import static org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.point;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Line;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Site;
import org.w3c.dom.Element;

/** Для одного входа известны берег, две водные зоны и предложения жрецов. Высоты шагов зависят от геодаты мира. */
final class PhantomCatacombTravel
{
	private PhantomCatacombTravel()
	{
	}

	record Water(Point low, Point high)
	{
		Water
		{
			if ((low.x() >= high.x()) || (low.y() >= high.y()) || (low.z() >= high.z()))
			{
				throw new IllegalArgumentException("Пустая водная зона");
			}
		}

		boolean covers(Point p)
		{
			return (low.x() <= p.x()) && (p.x() <= high.x()) && (low.y() <= p.y()) && (p.y() <= high.y());
		}

		boolean contains(Point p)
		{
			return covers(p) && (low.z() <= p.z()) && (p.z() <= high.z());
		}

		Point center(int z)
		{
			return new Point(Math.floorDiv(low.x() + high.x(), 2), Math.floorDiv(low.y() + high.y(), 2), z);
		}

		boolean connects(Water other)
		{
			final boolean acrossX = (other.low.x() == high.x()) || (other.high.x() == low.x());
			final boolean acrossY = (other.low.y() == high.y()) || (other.high.y() == low.y());
			final Point middle = center(0);
			final Point end = other.center(0);
			return (Math.max(low.z(), other.low.z()) < Math.min(high.z(), other.high.z())) &&
				((acrossX && (middle.y() == end.y())) || (acrossY && (middle.x() == end.x())));
		}
	}

	record Route(Site site, Point shore, Water shaft, Water tunnel, List<Line> fares)
	{
		Route
		{
			fares = List.copyOf(fares);
			final Point top = shaft.center(shaft.high.z());
			if (fares.isEmpty() || !shaft.connects(tunnel) || (top.distance(shore) >= 1000) || (Math.abs(top.z() - shore.z()) >= 256))
			{
				throw new IllegalArgumentException("Проверьте берег и колодец " + site.id());
			}
			final Set<Integer> ids = new HashSet<>();
			for (Line fare : fares)
			{
				if (!ids.add(fare.dawn()) || !ids.add(fare.dusk()))
				{
					throw new IllegalArgumentException("У жреца несколько цен для " + site.id());
				}
			}
		}
	}

	private static Water volume(Element route, String name)
	{
		final List<Element> nodes = children(route, name);
		if (nodes.size() != 1)
		{
			throw new IllegalArgumentException("Неоднозначный объём воды " + name);
		}
		final Element box = nodes.getFirst();
		return new Water(point(box.getAttribute("min")), point(box.getAttribute("max")));
	}

	static List<Route> read(Path file, List<Site> sites) throws IOException
	{
		try
		{
			final Element root = PhantomCatacombs.document(file);
			final List<Route> routes = new ArrayList<>();
			final Map<Integer, Site> pending = new HashMap<>();
			for (Site site : sites)
			{
				if (pending.put(site.entrance().id(), site) != null)
				{
					throw new IllegalArgumentException("Повтор входа " + site.id());
				}
			}
			for (Element e : children(root, "route"))
			{
				final Site site = pending.remove(number(e, "gate"));
				if (site == null)
				{
					throw new IllegalArgumentException("Неизвестный или повторённый вход " + e.getAttribute("gate"));
				}
				final List<Line> fares = new ArrayList<>();
				for (Element offer : children(e, "priest"))
				{
					fares.add(new Line(number(offer, "dawn"), number(offer, "dusk"), number(offer, "price"), number(offer, "gnosis")));
				}
				routes.add(new Route(site, point(e.getAttribute("shore")), volume(e, "shaft"), volume(e, "tunnel"), fares));
			}
			if (!"travel".equals(root.getTagName()) || !pending.isEmpty() || routes.isEmpty())
			{
				throw new IllegalArgumentException("Не все входы имеют путь через воду");
			}
			return List.copyOf(routes);
		}
		catch (IllegalArgumentException e)
		{
			throw new IOException(file + ": " + e.getMessage(), e);
		}
	}
}
