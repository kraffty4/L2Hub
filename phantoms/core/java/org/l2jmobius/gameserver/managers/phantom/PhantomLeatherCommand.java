// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftOrders.Stage;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/** Заказ кожи у открытой мастерской (ключ HunterLeatherCommand, раздел 4.162). У игрока резерв появляется только после явного подтверждения. */
final class PhantomLeatherCommand implements IVoicedCommandHandler
{
	private static final String COMMAND = "leather";
	private static final PhantomLeatherCommand INSTANCE = new PhantomLeatherCommand();

	static void register()
	{
		if (PhantomCraftOrders.enabled(true) && (VoicedCommandHandler.getInstance().getHandler(COMMAND) == null))
		{
			VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
		}
	}

	/** Раз в проход control, также при возвращении в мир. Отключение не мешает вернуть уже отложенную плату. */
	static void check(Player player, long now)
	{
		if (!player.isOnline() || !PhantomCraftOrders.pending(player))
		{
			return;
		}
		PhantomCraftOrders.tick(player, now);
		final Stage stage = PhantomCraftOrders.status(player);
		// Пока база недоступна, стадия не закрывается: не повторяем сообщение каждые 10 секунд.
		if ((stage != null) && stage.closed())
		{
			player.sendMessage(result(stage));
		}
	}

	private static String result(Stage stage)
	{
		return switch (stage)
		{
			case DONE -> tr("Кожа в сумке. Мастер получил 100 аден.");
			case EXPIRED -> tr("Срок заказа истёк. Вернулось 100 аден.");
			case CANCELLED -> tr("Заказ отменён. Резерв снят.");
			case HELD -> tr("Отложено 100 аден. Жду шесть шкур и встречу с мастером.");
			default -> tr("Расчёт по заказу прервался. Проверь адену, шкуры и кожу, подробности в логе сервера.");
		};
	}

	private static String button(String label, String arg)
	{
		return "<button value=\"" + label + "\" action=\"bypass voice .leather" + arg + "\" width=165 height=21 back=\"" + PhantomCompat.BUTTON_BACK + "\" fore=\"" + PhantomCompat.BUTTON_FORE + "\"><br>";
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if ((player == null) || !player.isOnline() || (player.getClient() == null) || player.getClient().isDetached() || PhantomManager.getInstance().isPhantom(player))
		{
			return false;
		}
		if (!PhantomCraftOrders.enabled(true))
		{
			player.sendMessage(tr("Заказы кожи выключены."));
			return true;
		}

		final String arg = params == null ? "" : params.strip();
		final Player maker = player.getTarget() instanceof Player p ? p : null;
		boolean refused = false;
		if (arg.startsWith("cancel "))
		{
			PhantomCraftOrders.cancel(player, arg.substring(7));
		}
		else if (arg.startsWith("order "))
		{
			// В старом окне мог быть другой мастер. Номер заказчика из параметров не принимается.
			refused = (maker == null) || !arg.equals("order " + maker.getObjectId()) || PhantomCraftOrders.requestWorkshop(player, maker.getObjectId()).isEmpty();
		}

		final StringBuilder html = new StringBuilder("<html><body><center><font color=\"LEVEL\">");
		html.append(tr("Заказ кожи")).append("</font><br>");
		final Stage stage = PhantomCraftOrders.status(player);
		final boolean cooling = PhantomCraftOrders.coolingDown(player, System.currentTimeMillis());
		if ((stage != null) && (cooling || !stage.closed()))
		{
			html.append(result(stage)).append("<br>");
			if (stage == Stage.HELD)
			{
				final Player smith = World.getPlayer(PhantomCraftOrders.makerId(player));
				if ((smith != null) && PhantomHunterManager.getInstance().isHunter(smith))
				{
					html.append(tr("Мастер")).append(" — ").append(smith.getName().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("<br>");
				}
				html.append(button(tr("Отменить заказ"), " cancel " + PhantomCraftOrders.orderToken(player)));
			}
			else if (cooling)
			{
				html.append(tr("Новый заказ можно сделать через час после предыдущего.")).append("<br>");
			}
		}
		else
		{
			if (refused)
			{
				html.append(tr("Заказ не подтверждён. Проверь мастерскую, расстояние, шкуры и адену.")).append("<br>");
			}
			html.append(tr("За одну кожу нужны 6 шкур и 100 аден. Можно начать с пяти шкур.")).append("<br>");
			html.append(tr("При заказе отложим 100 аден на час. Для изготовления вернись к тому же мастеру со всеми шкурами.")).append("<br>");
			if ((maker != null) && PhantomCraftOrders.offers(player, maker))
			{
				html.append(button(tr("Заказать за 100"), " order " + maker.getObjectId()));
			}
			else
			{
				html.append(tr("Подойди к открытой мастерской гнома и выбери его в цель.")).append("<br>");
			}
		}
		html.append(button(tr("Обновить заказ"), "")).append("</center></body></html>");
		player.sendPacket(new NpcHtmlMessage(html.toString()));
		return true;
	}

	@Override
	public String[] getCommandList()
	{
		return new String[] { COMMAND };
	}
}
