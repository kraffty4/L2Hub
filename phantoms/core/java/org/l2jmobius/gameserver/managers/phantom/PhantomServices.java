package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: рынок услуг (ключ {@code HunterServices}). Пока сделано только на High Five ({@code phantoms/ct26_highfive/java}): нужен кошелёк с одной транзакцией. Здесь заглушка.
 */
public final class PhantomServices
{
	private PhantomServices()
	{
	}

	static boolean onWhisper(Player player, Player hunter, String text)
	{
		return false;
	}

	static boolean onChat(Player player, Map<PhantomTemplate, Player> phantoms, Collection<PhantomTemplate> addressed, String text)
	{
		return false;
	}

	static boolean onShout(Player player, String text)
	{
		return false;
	}

	static boolean leads(Player worker)
	{
		return false;
	}

	static void tick(Player worker, Player customer, long now)
	{
	}

	static boolean lead(Player worker, Player customer, long now)
	{
		return false;
	}

	static void control(long now)
	{
	}

	static String activity(Player worker)
	{
		return null;
	}

	static void selfTest(List<Player> online)
	{
	}
}