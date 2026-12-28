// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestModel.Named;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestStore.Request;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/** Окно {@code .wtb}: свои заявки «куплю», что принесли, новая заявка ({@link PhantomRequests}). Цены и права проверяет рабочий поток, а не окно. */
final class PhantomRequestCommand implements IVoicedCommandHandler
{
	private static final String COMMAND = "wtb";
	private static final PhantomRequestCommand INSTANCE = new PhantomRequestCommand();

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
		if (!PhantomRequests.enabled())
		{
			player.sendMessage(tr("Заявки «куплю» выключены."));
			return true;
		}
		final String text = params == null ? "" : params.strip();
		final String[] args = text.split("\\s+");
		switch (args[0])
		{
			case "place", "cancel", "take" ->
			{
				final String refusal = PhantomRequests.getInstance().ask(player, args[0], number(args, 1), number(args, 2), number(args, 3));
				send(player, list(player, refusal != null ? refusal : tr("Принято, ответ придёт в чат.")));
			}
			// «item 1870 500 300» — вещь выбрана из похожих, цена последней: её пишут и «1 000».
			case "item" -> send(player, confirm((int) number(args, 1), number(args, 2), args.length > 3 ? PhantomRequestModel.amount(String.join("", List.of(args).subList(3, args.length))) : 0));
			default ->
			{
				// «new 500 ; 300 ; уголь» — поля окна.
				final PhantomMarketQuery fields = args[0].equals("new") ? PhantomRequestModel.fields(text.substring(3)) : null;
				final PhantomMarketQuery query = fields != null ? fields : PhantomRequestModel.wanted(text);
				if ((query != null) && (query.count() < 0))
				{
					send(player, list(player, tr("Проверь количество и цену.")));
				}
				else if (query == null)
				{
					send(player, list(player, null));
				}
				else
				{
					show(player, query);
				}
			}
		}
		return true;
	}

	/** Что названо: одна вещь — подтверждение, несколько похожих — выбор. */
	static void show(Player player, PhantomMarketQuery query)
	{
		final List<Named> found = query.name().isBlank() ? List.of() : PhantomRequests.getInstance().find(query.name());
		final long count = Math.max(1, query.count());
		if (found.isEmpty())
		{
			send(player, list(player, tr("Не знаю такой вещи. Напиши имя, как в игре.")));
		}
		else if (found.size() == 1)
		{
			send(player, confirm(found.get(0).id(), count, query.limit()));
		}
		else
		{
			final StringBuilder html = new StringBuilder(tr("Что из этого?")).append("<br>");
			for (Named item : found)
			{
				html.append(button(item.name(), " item " + item.id() + " " + count + " " + query.limit()));
			}
			send(player, html.toString());
		}
	}

	private static String confirm(int item, long count, long price)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(item);
		if (template == null)
		{
			return tr("Не знаю такой вещи. Напиши имя, как в игре.") + "<br>" + form();
		}
		final long lowest = PhantomRequestModel.lowest(template.getReferencePrice());
		final StringBuilder html = new StringBuilder("<font color=\"LEVEL\">").append(template.getName()).append("</font> x").append(count).append("<br>");
		if (price < 0)
		{
			return html.append(tr("Проверь количество и цену.")).append("<br>").append(form()).toString();
		}
		if (price == 0)
		{
			return html.append(String.format(tr("Сколько дашь за штуку? Торговец даёт за неё %s."), money(lowest))).append("<br1><edit var=\"price\" width=120 height=15><br>").append(button(tr("Дальше"), " item " + item + " " + count + " $price")).toString();
		}
		final long total = PhantomRequestModel.total(count, price, Inventory.MAX_ADENA);
		if (total < 0)
		{
			return html.append(tr("Проверь количество и цену.")).append("<br>").append(form()).toString();
		}
		html.append(String.format(tr("По %s за штуку. Отложим %s аден, за непринесённое вернём."), money(price), money(total))).append("<br>");
		if (price < lowest)
		{
			html.append("<font color=\"LEVEL\">").append(String.format(tr("Дешевле %s за штуку никто не отдаст: столько даёт торговец."), money(lowest))).append("</font><br>");
		}
		return html.append(button(tr("Оставить заявку"), " place " + item + " " + count + " " + price)).toString();
	}

	private static String list(Player player, String answer)
	{
		final StringBuilder html = new StringBuilder();
		if (answer != null)
		{
			html.append("<font color=\"LEVEL\">").append(answer).append("</font><br>");
		}
		final Map<Integer, Long> waits = PhantomRequests.getInstance().waits(player);
		if (!waits.isEmpty())
		{
			html.append(tr("Ждёт тебя:")).append("<br1>");
			waits.entrySet().stream().limit(12).forEach(one -> html.append(PhantomScarcity.name(one.getKey())).append(" x").append(one.getValue()).append("<br1>"));
			html.append(button(tr("Забрать"), " take")).append("<br>");
		}
		final long now = System.currentTimeMillis();
		for (Request request : PhantomRequests.getInstance().own(player))
		{
			html.append("<font color=\"LEVEL\">").append(PhantomScarcity.name(request.item())).append("</font> ").append(request.got()).append(" / ").append(request.amount()).append(tr(" по ")).append(money(request.price())).append("<br1>");
			html.append(tr("Осталось часов: ")).append(Math.max(0, (request.expires() - now) / 3600000)).append("<br1>").append(button(tr("Снять заявку"), " cancel " + request.id()));
		}
		return html.append("<br>").append(form()).append(button(tr("Обновить"), "")).toString();
	}

	private static String form()
	{
		return tr("Новая заявка: вещь, сколько, почём за штуку") + "<br1><edit var=\"name\" width=200 height=15><br1><edit var=\"count\" width=80 height=15><br1><edit var=\"price\" width=120 height=15><br>" + button(tr("Дальше"), " new $count ; $price ; $name");
	}

	private static void send(Player player, String content)
	{
		player.sendPacket(new NpcHtmlMessage("<html><body><center><font color=\"LEVEL\">" + tr("Заявки «куплю»") + "</font><br>" + content + "</center></body></html>"));
	}

	private static String button(String label, String arg)
	{
		return "<button value=\"" + label.replace("\"", "") + "\" action=\"bypass voice ." + COMMAND + arg + "\" width=220 height=21 back=\"" + PhantomCompat.WIDE_BUTTON_BACK + "\" fore=\"" + PhantomCompat.WIDE_BUTTON_FORE + "\"><br1>";
	}

	private static String money(long amount)
	{
		return String.format("%,d", amount).replace('\u00a0', ' ').replace('\u202f', ' ');
	}

	private static long number(String[] args, int index)
	{
		return args.length > index ? Math.max(0, PhantomRequestModel.amount(args[index])) : 0;
	}

	@Override
	public String[] getCommandList()
	{
		return new String[] { COMMAND };
	}
}