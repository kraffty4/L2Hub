// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;

/** Исходные места Семи Печатей. В отличие от обычного спота, у зоны спавна есть свой контур и этаж. */
final class PhantomCatacombs
{
	private PhantomCatacombs()
	{
	}

	record Point(int x, int y, int z)
	{
		double distance(Point other)
		{
			return Math.hypot((double) x - other.x, (double) y - other.y);
		}
	}

	/** Привратник и координаты высадки на другой стороне. */
	record Gate(int id, Point at, Point to)
	{
	}

	record Mob(int id, int level, int count, int aggro, int chase)
	{
		Mob
		{
			if ((id <= 0) || (level <= 0) || (count <= 0) || (aggro < 0) || (chase <= 0))
			{
				throw new IllegalArgumentException("Проверьте параметры спавна " + id);
			}
		}
	}

	record Area(String id, int low, int high, List<Point> corners, List<Mob> mobs)
	{
		Area
		{
			corners = List.copyOf(corners);
			mobs = List.copyOf(mobs);
			if (id.isBlank() || (low > high) || (corners.size() != 4) || mobs.isEmpty())
			{
				throw new IllegalArgumentException("Неполная зона спавна " + id);
			}
			int sign = 0;
			for (int i = 0; i < corners.size(); i++)
			{
				final Point a = corners.get(i);
				final Point b = corners.get((i + 1) % corners.size());
				final Point c = corners.get((i + 2) % corners.size());
				final int turn = side(a, b, c);
				if ((turn == 0) || ((sign != 0) && (sign != turn)))
				{
					throw new IllegalArgumentException("Неверный контур спавна " + id);
				}
				sign = turn;
			}
		}

		private static int side(Point a, Point b, Point p)
		{
			return Long.signum(((long) (b.x - a.x) * (p.y - a.y)) - ((long) (b.y - a.y) * (p.x - a.x)));
		}

		int population()
		{
			return mobs.stream().mapToInt(Mob::count).sum();
		}

		boolean onFloor(int z)
		{
			return (z >= low) && (z <= high);
		}

		/** Расстояние в плоскости этажа до ближайшего ребра, внутри контура и на границе ноль. */
		double distance(Point p)
		{
			boolean positive = false;
			boolean negative = false;
			double best = Double.POSITIVE_INFINITY;
			Point a = corners.getLast();
			for (Point b : corners)
			{
				final double dx = b.x - a.x;
				final double dy = b.y - a.y;
				final double px = p.x - a.x;
				final double py = p.y - a.y;
				final double side = (dx * py) - (dy * px);
				positive |= side > 0;
				negative |= side < 0;
				final double t = Math.clamp(((dx * px) + (dy * py)) / ((dx * dx) + (dy * dy)), 0.0, 1.0);
				best = Math.min(best, Math.hypot(px - (t * dx), py - (t * dy)));
				a = b;
			}
			return (positive && negative) ? best : 0;
		}

		boolean contains(Point p)
		{
			if (!onFloor(p.z))
			{
				return false;
			}
			int side = 0;
			Point a = corners.getLast();
			for (Point b : corners)
			{
				final int sign = side(a, b, p);
				if ((sign == 0) || ((side != 0) && (sign != side)))
				{
					return false;
				}
				side = sign;
				a = b;
			}
			return true;
		}

		/** Центр и середины отрезков от него к вершинам. В каждой пробе ещё нужно найти пол. */
		List<Point> probes()
		{
			final double x = corners.stream().mapToInt(Point::x).average().orElseThrow();
			final double y = corners.stream().mapToInt(Point::y).average().orElseThrow();
			final List<Point> result = new ArrayList<>();
			result.add(cell(x, y));
			for (Point v : corners)
			{
				result.add(cell((x + v.x) / 2, (y + v.y) / 2));
			}
			return result;
		}

		private Point cell(double x, double y)
		{
			return new Point((((int) Math.floor(x)) & ~15) + 8, (((int) Math.floor(y)) & ~15) + 8, (low + high) / 2);
		}
	}

	record Site(String id, String region, String action, Gate entrance, Gate exit, List<Area> areas)
	{
		Site
		{
			areas = List.copyOf(areas);
			if (id.isBlank() || region.isBlank() || areas.isEmpty() || (!"cata".equals(action) && !"necro".equals(action)))
			{
				throw new IllegalArgumentException("Неполное подземелье " + id);
			}
		}
	}

	/** Загружается только для походов и стенда. Не добавляет споты в HuntSpotData. */
	static List<Site> read(Path file) throws IOException
	{
		try
		{
			final Element root = document(file);
			final List<Site> sites = new ArrayList<>();
			final Set<Integer> gates = new HashSet<>();
			final Set<String> zones = new HashSet<>();
			for (Element d : children(root, "dungeon"))
			{
				final Gate entrance = gate(d, "entrance");
				final Gate exit = gate(d, "exit");
				if (!gates.add(entrance.id) || !gates.add(exit.id))
				{
					throw new IllegalArgumentException("Привратник указан дважды");
				}
				final List<Area> areas = new ArrayList<>();
				for (Element a : children(d, "area"))
				{
					final String name = a.getAttribute("id");
					if (!zones.add(name))
					{
						throw new IllegalArgumentException("Повтор зоны " + name);
					}
					final List<Point> corners = new ArrayList<>();
					for (String xy : a.getAttribute("points").split("\\s+"))
					{
						corners.add(point(xy + ",0"));
					}
					final List<Mob> mobs = new ArrayList<>();
					for (Element n : children(a, "npc"))
					{
						mobs.add(new Mob(number(n, "id"), number(n, "level"), number(n, "count"), number(n, "aggro"), number(n, "chase")));
					}
					areas.add(new Area(name, number(a, "minZ"), number(a, "maxZ"), corners, mobs));
				}
				sites.add(new Site(d.getAttribute("id"), d.getAttribute("region"), d.getAttribute("action"), entrance, exit, areas));
			}
			if (!"catacombs".equals(root.getTagName()) || sites.isEmpty())
			{
				throw new IllegalArgumentException("Нет подземелий");
			}
			return List.copyOf(sites);
		}
		catch (IllegalArgumentException e)
		{
			throw new IOException(file + ": " + e.getMessage(), e);
		}
	}

	static Element document(Path file) throws IOException
	{
		try
		{
			final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			return factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
		}
		catch (ParserConfigurationException | SAXException e)
		{
			throw new IOException(file + ": " + e.getMessage(), e);
		}
	}

	static List<Element> children(Element parent, String name)
	{
		final List<Element> list = new ArrayList<>();
		for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling())
		{
			if ((child instanceof Element element) && name.equals(element.getTagName()))
			{
				list.add(element);
			}
		}
		return list;
	}

	static int number(Element n, String name)
	{
		return Integer.parseInt(n.getAttribute(name));
	}

	static Point point(String text)
	{
		final String[] xyz = text.split(",", -1);
		if (xyz.length != 3)
		{
			throw new IllegalArgumentException("Неверные координаты " + text);
		}
		return new Point(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
	}

	private static Gate gate(Element dungeon, String tag)
	{
		final List<Element> list = children(dungeon, tag);
		if (list.size() != 1)
		{
			throw new IllegalArgumentException("Проверьте привратника " + tag);
		}
		final Element n = list.getFirst();
		return new Gate(number(n, "id"), point(n.getAttribute("at")), point(n.getAttribute("to")));
	}
}
