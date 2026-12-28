// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.data.xml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * L2Hub: замена DoorData сервера для tools/geo_paths.py. Мира на стенде нет, поэтому двери — из файла (x1..x4 y1..y4 zMin zMax в строке) и все закрыты,
 * как при старте мира. Проверка пересечения — та же, что у Mobius.
 */
public class DoorData
{
	private static final DoorData INSTANCE = new DoorData();
	private static final int NEAR = 4096;
	private static int[][] _doors = {};

	public static DoorData getInstance()
	{
		return INSTANCE;
	}

	public static void load(Path file) throws IOException
	{
		_doors = Files.readAllLines(file).stream().filter(line -> !line.isBlank()).map(line -> Arrays.stream(line.trim().split("\\s+")).mapToInt(Integer::parseInt).toArray()).toArray(int[][]::new);
	}

	public boolean checkIfDoorsBetween(int x, int y, int z, int tx, int ty, int tz, int instanceId)
	{
		return checkIfDoorsBetween(x, y, z, tx, ty, tz, instanceId, false);
	}

	public boolean checkIfDoorsBetween(int x, int y, int z, int tx, int ty, int tz, int instanceId, boolean doubleFaceCheck)
	{
		for (int[] door : _doors)
		{
			if ((instanceId > 0) || (Math.abs(door[0] - x) > NEAR) || (Math.abs(door[4] - y) > NEAR))
			{
				continue;
			}
			boolean face = false;
			for (int i = 0; i < 4; i++)
			{
				final int j = (i + 1) % 4;
				final int denominator = ((ty - y) * (door[i] - door[j])) - ((tx - x) * (door[4 + i] - door[4 + j]));
				if (denominator == 0)
				{
					continue;
				}
				final float a = (float) (((door[j] - door[i]) * (y - door[4 + i])) - ((door[4 + j] - door[4 + i]) * (x - door[i]))) / denominator;
				final float b = (float) (((tx - x) * (y - door[4 + i])) - ((ty - y) * (x - door[i]))) / denominator;
				if ((a < 0) || (a > 1) || (b < 0) || (b > 1))
				{
					continue;
				}
				final int height = Math.round(z + (a * (tz - z)));
				if ((height > door[8]) && (height < door[9]))
				{
					if (!doubleFaceCheck || face)
					{
						return true;
					}
					face = true;
				}
			}
		}
		return false;
	}
}
