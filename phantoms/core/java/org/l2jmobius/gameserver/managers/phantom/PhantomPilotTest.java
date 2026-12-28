// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.logging.Logger;

/** Самопроверка {@code HuntersSelfTest = PILOT}: свои герои под ИИ есть только на High Five, там этот файл свой. */
final class PhantomPilotTest
{
	private PhantomPilotTest()
	{
	}
	
	static void start(String test)
	{
		Logger.getLogger(PhantomPilotTest.class.getName()).info("SelfTest PILOT: done, no heroes under the AI on this chronicle.");
	}
}
