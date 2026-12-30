// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.Leg;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRoads.Trip;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Site;

/** Походы через настоящий GeoEngine и PhantomPath в отдельном процессе без запуска мира. */
public class CatacombPaths
{
	private static String point(Point p)
	{
		return p == null ? "" : p.x() + "," + p.y() + "," + p.z();
	}

	private static String length(Leg leg)
	{
		double total = 0;
		final List<Point> points = leg.points();
		for (int i = 1; i < points.size(); i++)
		{
			total += points.get(i).distance(points.get(i - 1));
		}
		return Long.toString(Math.round(total));
	}

	public static void main(String[] args) throws Exception
	{
		GeoEngineConfig.GEODATA_PATH = Path.of(args[0]);
		GeoEngineConfig.PATHFINDING = 2;
		GeoEngineConfig.AVOID_OBSTRUCTED_PATH_NODES = true;
		GeoEngineConfig.ADVANCED_DIAGONAL_STRATEGY = false;
		final int cap = Integer.parseInt(args[3]);
		final int reserve = Integer.parseInt(args[4]);
		final Path work = Path.of(args[2]);
		final PhantomCatacombGeo terrain = new PhantomCatacombGeo();
		try (var report = Files.newBufferedWriter(work.resolve("roads.tsv")))
		{
			report.write("dungeon\tarea\tsample\tlanding\tapproach\tleave\toutside\twideIn\twideOut\tthrough\treturning\tshelter\tissue\n");
			for (Site site : PhantomCatacombs.read(Path.of(args[1])))
			{
				DoorData.load(work.resolve(site.entrance().id() + ".doors"));
				for (Area area : site.areas())
				{
					int n = 0;
					for (Point goal : area.probes())
					{
						final var result = PhantomCatacombRoads.check(terrain, site, area, goal, cap, reserve);
						final Trip trip = result.trip();
						final String head = site.id() + "\t" + area.id() + "\t" + n++ + "\t";
						if (trip == null)
						{
							report.write(head + "\t".repeat(9) + result.reason() + "\n");
							continue;
						}
						report.write(head + String.join("\t", point(trip.approach().end()), length(trip.approach()), length(trip.leave()),
							length(trip.outside()), Boolean.toString(trip.approach().wide()), Boolean.toString(trip.leave().wide()),
							String.join(" ", trip.through()), String.join(" ", trip.returning()), point(trip.shelter()), "") + "\n");
					}
				}
				report.flush();
			}
		}
	}
}
