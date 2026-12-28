// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChain.Bill;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChain.Offer;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Need;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainStore.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomScarcityModel.Good;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/** Окно {@code .craft}: свой заказ, что собирают другие, чего в мире не хватает ({@link PhantomCraftChain}). Цены и права проверяет рабочий поток, а не окно. */
final class PhantomCraftChainCommand implements IVoicedCommandHandler
{
	private static final String COMMAND = "craft";
	private static final PhantomCraftChainCommand INSTANCE = new PhantomCraftChainCommand();
	private static final int ROWS = 5;

	static void register()
	{
		if (VoicedCommandHandler.getInstance().getHandler(COMMAND) == null)
		{
			VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
		}
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if ((player == null) || !player.isOnline() || (player.getClient() == null) || player.getClient().isDetached() || PhantomManager.getInstance().isPhantom(player))
		{
			return false;
		}
		if (!PhantomCraftChain.working())
		{
			player.sendMessage(tr("Производство на заказ выключено."));
			return true;
		}
		final String[] args = (params == null ? "" : params.strip()).split("\\s+");
		final long id = number(args, 1);
		final StringBuilder html = new StringBuilder("<html><body><center><font color=\"LEVEL\">").append(tr("Производство на заказ")).append("</font><br>");
		if (args[0].equals("accept"))
		{
			PhantomPlayerCrafter.toggle(player);
		}
		if (List.of("order", "give", "cancel", "make", "refuse").contains(args[0]))
		{
			final String refusal = PhantomCraftChain.getInstance().ask(player, args[0], id, number(args, 2));
			html.append(refusal != null ? refusal : tr("Принято, ответ придёт в чат.")).append("<br>");
		}
		final Offer offer = args[0].equals("new") ? PhantomCraftChain.getInstance().offers().get((int) id) : null;
		if (offer != null)
		{
			confirm(html, player, offer);
		}
		else
		{
			list(html, player);
		}
		player.sendPacket(new NpcHtmlMessage(html.append(button(tr("Обновить"), "")).append("</center></body></html>").toString()));
		return true;
	}

	private static void confirm(StringBuilder html, Player player, Offer offer)
	{
		final Bill bill = PhantomCraftChain.getInstance().bill(player, offer.plan().recipe());
		if (bill == null)
		{
			return;
		}
		html.append(PhantomScarcity.name(offer.product())).append("<br1>");
		bill.needs().forEach((item, need) -> html.append(PhantomScarcity.name(item)).append(" x").append(need.count()).append("<br1>"));
		html.append("<br>").append(String.format(tr("Отложим %s аден: сырьё по цене торговца и работа мастера (%s). Что сдашь сам или соберут дешевле, вернётся."), money(bill.total()), money(bill.fee()))).append("<br>");
		final long shop = PhantomCraftChain.shop(player, offer);
		if ((shop > 0) && (shop < (bill.total() + offer.plan().unseal())))
		{
			html.append("<font color=\"LEVEL\">").append(String.format(tr("Выгоднее магазин: готовая вещь там стоит %s аден."), money(shop))).append("</font><br>");
		}
		html.append(button(tr("Заказать"), " order " + offer.plan().recipe() + " " + bill.total()));
	}

	private static void list(StringBuilder html, Player player)
	{
		final PhantomCraftChain chain = PhantomCraftChain.getInstance();
		final long now = System.currentTimeMillis();
		if (PhantomPlayerCrafter.enabled() && PhantomPlayerCrafter.crafter(player))
		{
			workshop(html, player, now);
		}
		if (!PhantomCraftChain.enabled())
		{
			return;
		}
		final Order own = chain.own(player);
		if (own != null)
		{
			html.append(tr("Твой заказ: ")).append(PhantomScarcity.name(own.product())).append(", ").append(own.maker() == 0 ? tr("ищем мастера") : tr("мастер ") + own.makerName()).append("<br1>");
			html.append(tr("Осталось часов: ")).append(Math.max(0, (own.expires() - now) / 3600000)).append("<br1>");
			missing(html, own, now, false);
			html.append(button(tr("Сдать своё сырьё"), " give " + own.id())).append(button(tr("Отменить заказ"), " cancel " + own.id()));
		}
		else
		{
			for (Offer offer : chain.offers().values())
			{
				html.append(button(PhantomScarcity.name(offer.product()), " new " + offer.plan().recipe()));
			}
		}
		if (chain.waits(player) > 0)
		{
			html.append(tr("Вещи по заказу ждут тебя: освободи место и вес в сумке.")).append("<br>");
		}
		int rows = 0;
		for (Order order : chain.orders())
		{
			if ((order == own) || order.full() || (rows++ >= ROWS))
			{
				continue;
			}
			html.append("<br><font color=\"LEVEL\">").append(PhantomScarcity.name(order.product())).append("</font> — ").append(order.name()).append("<br1>");
			missing(html, order, now, true);
			html.append(button(tr("Сдать сырьё"), " give " + order.id()));
		}
		final List<Good> scarce = PhantomScarcity.scarce();
		if (!scarce.isEmpty())
		{
			html.append("<br><font color=\"LEVEL\">").append(tr("Не хватает в мире")).append("</font><br1>");
			for (Good good : scarce.subList(0, Math.min(ROWS, scarce.size())))
			{
				html.append(PhantomScarcity.name(good.item)).append("<br1>");
			}
		}
		html.append("<br>");
	}

	/** Живой — мастер: принимает ли заказы и что ему уже принесли. */
	private static void workshop(StringBuilder html, Player player, long now)
	{
		html.append(tr(PhantomPlayerCrafter.open(player) ? "Ты принимаешь заказы: пешки подойдут сами. Не уходи из города." : "Пешки могут заказывать вещи тебе: сырьё их, тебе плата за работу.")).append("<br1>");
		html.append(button(tr(PhantomPlayerCrafter.open(player) ? "Не принимать заказы" : "Принимать заказы"), " accept"));
		for (Order order : PhantomCraftChain.getInstance().taken(player))
		{
			html.append("<br><font color=\"LEVEL\">").append(PhantomScarcity.name(order.product())).append(order.amount() > 1 ? " x" + order.amount() : "").append("</font> — ").append(order.name()).append("<br1>");
			html.append(String.format(tr("Плата %s аден, осталось часов: %s"), money(order.fee()), Math.max(0, (order.expires() - now) / 3600000))).append("<br1>");
			html.append(button(tr("Сделать"), " make " + order.id())).append(button(tr("Отказаться"), " refuse " + order.id()));
		}
		html.append("<br>");
	}

	private static void missing(StringBuilder html, Order order, long now, boolean prices)
	{
		if (order.full())
		{
			html.append(tr("Сырьё собрано, дело за мастером.")).append("<br1>");
			return;
		}
		for (Map.Entry<Integer, Need> need : order.needs().entrySet())
		{
			if (order.missing(need.getKey()) > 0)
			{
				html.append(PhantomScarcity.name(need.getKey())).append(" x").append(order.missing(need.getKey()));
				if (prices)
				{
					html.append(tr(" по ")).append(money(PhantomCraftChainModel.offer(need.getValue().top(), order.created(), order.expires(), now)));
				}
				html.append("<br1>");
			}
		}
	}

	private static String button(String label, String arg)
	{
		return "<button value=\"" + label + "\" action=\"bypass voice ." + COMMAND + arg + "\" width=220 height=21 back=\"" + PhantomCompat.WIDE_BUTTON_BACK + "\" fore=\"" + PhantomCompat.WIDE_BUTTON_FORE + "\"><br1>";
	}

	private static String money(long amount)
	{
		return String.format("%,d", amount).replace('\u00a0', ' ').replace('\u202f', ' ');
	}

	private static long number(String[] args, int index)
	{
		try
		{
			return args.length > index ? Math.max(0, Long.parseLong(args[index])) : 0;
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	@Override
	public String[] getCommandList()
	{
		return new String[] { COMMAND };
	}
}
