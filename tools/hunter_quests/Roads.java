// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.nio.file.Path;
import java.util.List;
import java.util.Scanner;

import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.data.xml.DoorData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub: пройти дороги к NPC квестов классами сервера и модуля на настоящей геодате, без мира (tools/hunter_quests.py --roads).<br>
 * Аргументы: папка геодаты, файл закрытых дверей. На входе — «имя кто площадь x y z tx ty tz tx ty tz …», площадь — точки возврата деревни «x:y:z,x:y:z»: пешка идёт от первой точки по всем NPC подряд, каждый раз оттуда, где встала. На выходе — на
 * каждый переход «имя;номер;итог;длина;расстояние до NPC;мс;где встал». Не дошла — свитком в город и оттуда ещё раз (SCROLL).
 */
public class Roads
{
	private static Location point(String[] p, int i)
	{
		return new Location(Integer.parseInt(p[i]), Integer.parseInt(p[i + 1]), Integer.parseInt(p[i + 2]));
	}

	public static void main(String[] args) throws Exception
	{
		GeoEngineConfig.GEODATA_PATH = Path.of(args[0]);
		GeoEngineConfig.PATHFINDING = 2;
		GeoEngineConfig.AVOID_OBSTRUCTED_PATH_NODES = true;
		DoorData.load(Path.of(args[1]));
		final GeoEngine geo = GeoEngine.getInstance();
		final Scanner in = new Scanner(System.in, "UTF-8");
		while (in.hasNextLine())
		{
			final String[] p = in.nextLine().trim().split(" ");
			if (p.length < 9)
			{
				continue;
			}
			final int who = Integer.parseInt(p[1]);
			final List<Location> square = java.util.Arrays.stream(p[2].split(",")).map(one -> point(one.split(":"), 0)).toList();
			Location at = point(p, 3);
			at = new Location(at.getX(), at.getY(), geo.getHeight(at.getX(), at.getY(), at.getZ()));
			final Location home = at;
			for (int i = 6; i < p.length; i += 3)
			{
				final Location npc = point(p, i);
				if (!geo.hasGeo(npc.getX(), npc.getY()) || !geo.hasGeo(at.getX(), at.getY()))
				{
					throw new IllegalStateException("нет геодаты: " + p[0] + " " + at + " " + npc);
				}
				final long since = System.nanoTime();
				// Как шла пешка раньше: прямо к точке NPC.
				List<Location> road = args.length > 2 ? PhantomPath.find(at.getX(), at.getY(), at.getZ(), npc.getX(), npc.getY(), npc.getZ(), 0, 0) : PhantomQuestRoad.find(geo, at, npc, who, 0, square);
				final boolean scroll = (road == null) && (args.length == 2) && (i > 6);
				if (scroll)
				{
					at = home;
					road = PhantomQuestRoad.find(geo, at, npc, who, 0, square);
				}
				final long ms = (System.nanoTime() - since) / 1000000;
				String end = road == null ? "NO_WAY" : "OK";
				double length = 0;
				for (Location next : road == null ? List.<Location> of() : road)
				{
					if (!geo.canMoveToTarget(at.getX(), at.getY(), at.getZ(), next.getX(), next.getY(), next.getZ(), 0))
					{
						end = "BLOCKED at " + at.getX() + "," + at.getY() + "," + at.getZ() + " of " + road.size();
					}
					length += Math.hypot(next.getX() - at.getX(), next.getY() - at.getY());
					at = next;
				}
				if (end.equals("OK") && !PhantomQuestRoad.talks(geo, at, npc, 0))
				{
					end = Math.hypot(Math.hypot(at.getX() - npc.getX(), at.getY() - npc.getY()), at.getZ() - npc.getZ()) <= 240 ? "BELOW" : "TOO_FAR";
				}
				if (scroll && end.equals("OK"))
				{
					end = "SCROLL";
				}
				System.out.println(p[0] + ";" + ((i - 6) / 3) + ";" + end + ";" + (int) length + ";" + (int) Math.hypot(at.getX() - npc.getX(), at.getY() - npc.getY()) + ";" + ms + ";" + at.getX() + "," + at.getY() + "," + at.getZ());
				if (road == null)
				{
					// Свитком в деревню.
					at = home;
				}
			}
		}
	}
}
