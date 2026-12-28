// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.data.xml;

/** L2Hub: замена FenceData сервера для tools/geo_paths.py: заборов на стенде нет. */
public class FenceData
{
	private static final FenceData INSTANCE = new FenceData();

	public static FenceData getInstance()
	{
		return INSTANCE;
	}

	public boolean checkIfFenceBetween(int x, int y, int z, int tx, int ty, int tz, int instanceId)
	{
		return false;
	}
}
