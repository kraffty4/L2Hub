package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * L2Hub: совместный квест с живым игроком (ключ {@code HunterQuestTogether}). Пока сделано только на High Five ({@code phantoms/ct26_highfive/java}); здесь заглушка: пешки на квест не ходят.
 */
public final class PhantomQuestTogether
{
	/** Что делает охотник на этом тике. */
	enum Drive
	{
		NONE,
		LEADS,
		DONE
	}

	static final String DEAL = "L2HubQuestTogether";

	private PhantomQuestTogether()
	{
	}

	static boolean waitsOnline(Player hero, String saved, int except, long now)
	{
		return false;
	}

	static void control(long now)
	{
	}

	static void restored(Player hunter, long now)
	{
	}

	static boolean onWhisper(Player player, Player hunter, String text)
	{
		return false;
	}

	static boolean drive(Player hunter, Player owner, long now)
	{
		return false;
	}

	static Drive alone(Player hunter, long now)
	{
		return Drive.NONE;
	}

	static void json(StringBuilder sb, Player hunter, Player player)
	{
	}

	static void selfTest(List<Player> world)
	{
	}
}
