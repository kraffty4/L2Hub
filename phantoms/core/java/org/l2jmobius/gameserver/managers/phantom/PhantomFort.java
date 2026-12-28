// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;

/**
 * L2Hub: осады фортов (ключ {@code HunterForts}, раздел 4.245). Сделано только на High Five ({@code phantoms/ct26_highfive/java}); здесь заглушка: пешки фортов не касаются.
 */
public final class PhantomFort
{
	private static final PhantomFort INSTANCE = new PhantomFort();

	private PhantomFort()
	{
	}

	void start()
	{
	}

	boolean active()
	{
		return false;
	}

	PhantomSiege.Field battleOf(Player player)
	{
		return null;
	}

	boolean goes(Player player)
	{
		return false;
	}

	boolean soon(Clan clan, long now)
	{
		return false;
	}

	boolean expects(String name)
	{
		return false;
	}

	boolean holds(Clan clan)
	{
		return false;
	}

	PhantomEvents.Drive drive(Player player, PhantomTemplate template, long now)
	{
		return PhantomEvents.Drive.NONE;
	}

	/** Живой глава командует боем за форт словами в клан-чате. */
	boolean onClanChat(Player speaker, Clan clan, String text)
	{
		return false;
	}

	void restored(Player player)
	{
	}

	void selfTest(List<Player> hunters)
	{
		Logger.getLogger(PhantomFort.class.getName()).info("SelfTest FORT: done, this chronicle has no fortress sieges for pawns.");
	}

	public static PhantomFort getInstance()
	{
		return INSTANCE;
	}
}
