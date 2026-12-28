// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/**
 * L2Hub: кланы охотников для живого игрока ({@link PhantomHunterClans}, раздел 4.50).
 * <ul>
 * <li>.clans — кланы охотников: уровень, члены, сколько в игре, глава, репутация, кто набирает</li>
 * <li>.clans reset — распустить все кланы охотников (только GM)</li>
 * <li>.clans top [страница] — все кланы сервера по силе ({@link PhantomClanPower#topPage})</li>
 * <li>.clans trial — моё испытание клана: счёт, срок, решение и его причина; .clans trial cancel — отказаться ({@link PhantomClanTrials})</li>
 * </ul>
 * Регистрирует {@link PhantomHunterClans#control} при первом вызове — без врезки в {@code MasterHandler}.
 */
public class PhantomClansCommand implements IVoicedCommandHandler
{
	private static final String[] VOICED_COMMANDS =
	{
		"clans"
	};

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		final String arg = params == null ? "" : params.strip().toLowerCase();
		if (arg.equals("reset"))
		{
			if (!player.isGM())
			{
				player.sendMessage(tr("Распустить кланы пешек может только GM."));
				return true;
			}
			final List<String> kept = new ArrayList<>();
			player.sendMessage(tr("Распущено кланов пешек: ") + PhantomHunterClans.getInstance().reset(kept) + ".");
			if (!kept.isEmpty())
			{
				player.sendMessage(tr("Остались, за ними замок, форт, холл, ставка или осада: ") + String.join(", ", kept) + ".");
			}
			return true;
		}
		if (arg.equals("trial") || arg.equals("trial cancel"))
		{
			final String answer = PhantomClanTrials.getInstance().command(player, arg.endsWith("cancel"));
			if (answer != null)
			{
				player.sendMessage(answer);
			}
			return true;
		}
		if (arg.equals("top") || arg.startsWith("top "))
		{
			if (!PhantomHuntersConfig.HUNTER_CLAN_TOP)
			{
				player.sendMessage(tr("Топ кланов выключен в настройках сервера (HunterClanTop в PhantomHunters.ini)."));
				return true;
			}
			int page = 0;
			try
			{
				page = arg.length() > 4 ? Integer.parseInt(arg.substring(4).strip()) : 0;
			}
			catch (NumberFormatException e)
			{
				page = 0;
			}
			player.sendPacket(new NpcHtmlMessage(PhantomClanPower.getInstance().topPage(player, page)));
			return true;
		}
		for (String line : PhantomHunterClans.getInstance().describe(player))
		{
			player.sendMessage(line);
		}
		return true;
	}

	@Override
	public String[] getCommandList()
	{
		return VOICED_COMMANDS;
	}
}
