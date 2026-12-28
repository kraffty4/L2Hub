// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomBoardKit.t;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.MailManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChain.Bill;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChain.Offer;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Need;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainStore.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestModel.Named;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestStore.Request;
import org.l2jmobius.gameserver.network.serverpackets.ExShowReceivedPostList;

/**
 * L2Hub: доска Alt+B, почта и то, что собрали тебе (docs/BOARD.md).
 * <ul>
 * <li>{@code mail} — вход в письма и что ждёт; {@code mail letters} — открыть штатное окно писем;</li>
 * <li>{@code mail wanted} — заявки «куплю»: {@code new <сколько> ; <почём> ; <что>}, {@code item}, {@code place}, {@code take}, {@code cancel} ({@link PhantomRequests});</li>
 * <li>{@code mail orders} — заказы ремесленникам: {@code new}, {@code order}, {@code give}, {@code cancel}, {@code make}, {@code refuse}, {@code accept} ({@link PhantomCraftChain}).</li>
 * </ul>
 * Цены, права и адену проверяют сами заявки и заказы, здесь только показ.
 */
final class PhantomBoardMail implements PhantomBoard.Page
{
	static final PhantomBoardMail INSTANCE = new PhantomBoardMail();

	private static final String MAIL = "_bbspage mail";
	private static final String WANTED = MAIL + " wanted";
	private static final String ORDERS = MAIL + " orders";
	private static final int NAME = 34;
	private static final int GOODS = 4;
	private static final int OFFERS = 8;
	private static final int OTHERS = 3;

	private PhantomBoardMail()
	{
	}

	@Override
	public String html(Player player, String[] args)
	{
		return switch (PhantomBoardKit.word(args, 0))
		{
			case "letters" -> letters(player);
			case "wanted" -> wanted(player, args);
			case "orders" -> orders(player, args);
			default -> mail(player, "");
		};
	}

	// ---------- Письма ----------

	private static String mail(Player player, String said)
	{
		final StringBuilder sb = new StringBuilder(4096);
		sb.append(PhantomBoard.title(t("Почта", "Mail"), t("Письма, покупки и заказы", "Letters, purchases and orders"))).append(PhantomBoardKit.said(said));
		if (GeneralConfig.ALLOW_MAIL)
		{
			final int letters = MailManager.getInstance().getInboxSize(player.getObjectId());
			final boolean fresh = MailManager.getInstance().hasUnreadPost(player);
			final String text = fresh ? PhantomBoardSheet.gold(t("Есть непрочитанные. Всего писем: ", "You have unread mail. Letters: ") + letters) : PhantomBoard.note(letters == 0 ? t("Почтовый ящик пуст.", "Your mailbox is empty.") : t("Новых нет. Всего писем: ", "Nothing new. Letters: ") + letters);
			sb.append(PhantomBoard.box(t("Письма", "Letters"), PhantomBoardSheet.deed(text, PhantomBoard.button(t("Открыть письма", "Open letters"), MAIL + " letters", 150), 150)));
		}
		if (PhantomRequests.enabled())
		{
			final boolean none = PhantomRequests.getInstance().own(player).isEmpty();
			sb.append(PhantomBoard.box(t("Тебя ждёт", "Waiting for you"), waits(player, 2)));
			sb.append(none ? PhantomBoard.box(t("Куплю", "I will buy"), PhantomBoard.note(t("Оставь заявку, и пешки принесут, пока тебя нет.", "Leave a request and hunters will bring it while you are away.")) + PhantomBoardSheet.gap(6) + form()) : PhantomBoard.box(t("Твои заявки", "Your requests"), own(player, 2) + PhantomBoardSheet.rule() + PhantomBoardSheet.deed(PhantomBoard.note(t("Открыто заявок: ", "Open requests: ") + PhantomRequests.getInstance().own(player).size()), PhantomBoardSheet.small(t("Все и новая", "All and new"), WANTED, 100), 100)));
		}
		if (PhantomCraftChain.working())
		{
			sb.append(PhantomBoard.box(t("Заказы ремесленникам", "Craft orders"), brief(player)));
		}
		if (!GeneralConfig.ALLOW_MAIL && !PhantomRequests.enabled() && !PhantomCraftChain.working())
		{
			sb.append(PhantomBoard.box("", t("Почта и заказы выключены в настройках этого мира.", "Mail and orders are off in this world's settings.")));
		}
		return sb.toString();
	}

	/** Окно писем открывается рядом, а доска тут же получает страницу: без неё она перестаёт отвечать на свои кнопки. */
	private static String letters(Player player)
	{
		if (!GeneralConfig.ALLOW_MAIL)
		{
			return PhantomBoardKit.show(player, Tab.MAIL, "mail", mail(player, t("Почта выключена в настройках этого мира.", "Mail is off in this world's settings.")));
		}
		player.sendPacket(new ExShowReceivedPostList(player.getObjectId()));
		return PhantomBoardKit.show(player, Tab.MAIL, "mail", mail(player, t("Письма открыты в окне почты.", "Your letters are open in the mail window.")));
	}

	// ---------- Заявки «куплю» ----------

	private static String wanted(Player player, String[] args)
	{
		if (!PhantomRequests.enabled())
		{
			return PhantomBoard.title(t("Мне собрали", "Wanted items"), "") + PhantomBoard.box("", t("Заявки «куплю» выключены в настройках этого мира.", "Buy requests are off in this world's settings."));
		}
		return switch (PhantomBoardKit.word(args, 1))
		{
			case "place", "take", "cancel" ->
			{
				final String busy = PhantomBoardKit.busy(player);
				final String refusal = busy != null ? busy : PhantomRequests.getInstance().ask(player, PhantomBoardKit.word(args, 1), amount(args, 2), amount(args, 3), amount(args, 4));
				yield PhantomBoardKit.show(player, Tab.MAIL, "mail wanted", list(player, refusal != null ? refusal : t("Принято, ответ придёт в чат.", "Accepted, the answer will come in chat.")));
			}
			// Цена в поле последняя: её пишут и «1 000».
			case "item" -> PhantomBoardKit.show(player, Tab.MAIL, "mail wanted", confirm((int) amount(args, 2), amount(args, 3), args.length > 4 ? PhantomRequestModel.amount(PhantomBoardPick.typed(tail(args, 4)).replace(" ", "")) : 0));
			case "new" -> PhantomBoardKit.show(player, Tab.MAIL, "mail wanted", asked(player, PhantomBoardPick.typed(tail(args, 2))));
			default -> list(player, "");
		};
	}

	private static String tail(String[] args, int from)
	{
		return args.length <= from ? "" : String.join(" ", List.of(args).subList(from, args.length));
	}

	private static long amount(String[] args, int index)
	{
		return args.length > index ? Math.max(0, PhantomRequestModel.amount(args[index])) : 0;
	}

	private static String list(Player player, String said)
	{
		return PhantomBoard.title(t("Мне собрали", "Wanted items"), t("Заявка ждёт и без тебя: пешки продают то, что ты ищешь", "A request waits without you: hunters sell what you look for")) + PhantomBoardKit.said(said) + PhantomBoard.box(t("Принесли", "Delivered"), waits(player, GOODS)) + PhantomBoard.box(t("Твои заявки", "Your requests"), PhantomRequests.getInstance().own(player).isEmpty() ? PhantomBoard.note(t("Открытых заявок нет.", "No open requests.")) : own(player, PhantomRequestModel.MAX_OPEN)) + PhantomBoard.box(t("Новая заявка", "New request"), form());
	}

	/** Что уже принесли, и кнопка «Забрать». */
	private static String waits(Player player, int most)
	{
		final Map<Integer, Long> waits = PhantomRequests.getInstance().waits(player);
		if (waits.isEmpty())
		{
			return PhantomBoard.note(t("Пока ничего.", "Nothing yet."));
		}
		final String goods = waits.entrySet().stream().sorted(Map.Entry.comparingByKey()).limit(most).map(one -> PhantomBoardKit.name(PhantomScarcity.name(one.getKey()), NAME) + " " + PhantomBoardSheet.gold("x" + PhantomBoardKit.money(one.getValue()))).collect(Collectors.joining("<br1>")) + (waits.size() > most ? PhantomBoardSheet.under(t("и ещё ", "and ") + (waits.size() - most) + t("", " more")) : "");
		return PhantomBoardSheet.deed(goods, PhantomBoardSheet.small(t("Забрать", "Take"), WANTED + " take", 100), 100);
	}

	private static String own(Player player, int most)
	{
		final long now = System.currentTimeMillis();
		final List<String> rows = new ArrayList<>();
		for (Request request : PhantomRequests.getInstance().own(player).stream().limit(most).toList())
		{
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(150, PhantomBoardKit.name(PhantomScarcity.name(request.item()), 24)), PhantomBoardSheet.text(205, PhantomBoardKit.money(request.got()) + t(" из ", " of ") + PhantomBoardKit.money(request.amount()) + t(" по ", " at ") + PhantomBoardKit.money(request.price())), PhantomBoardSheet.text(40, PhantomBoard.note(hours(request.expires(), now))), PhantomBoardSheet.act(110, PhantomBoardSheet.small(t("Снять", "Cancel"), WANTED + " cancel " + request.id(), 100))));
		}
		return PhantomBoardSheet.list(rows);
	}

	private static String hours(long until, long now)
	{
		return Math.max(0, (until - now) / 3600000) + t(" ч", " h");
	}

	private static String form()
	{
		return PhantomBoardSheet.row(PhantomBoardSheet.head(205, t("Вещь, как в игре", "Item, as in the game")), PhantomBoardSheet.head(90, t("Сколько", "How many")), PhantomBoardSheet.head(100, t("Почём за штуку", "Price each")), PhantomBoardSheet.head(110, "")) + PhantomBoardSheet.gap(3) + PhantomBoardSheet.row(field("what", 205), field("count", 90), field("price", 100), PhantomBoardSheet.act(110, PhantomBoardSheet.small(t("Куплю", "Buy"), WANTED + " new $count ; $price ; $what", 100)));
	}

	private static String field(String name, int width)
	{
		return "<td width=" + width + "><edit var=\"" + name + "\" width=" + (width - 12) + " height=15></td>";
	}

	/** Что названо: одна вещь — подтверждение, несколько похожих — выбор. */
	private static String asked(Player player, String text)
	{
		final PhantomMarketQuery query = PhantomRequestModel.fields(text);
		if ((query == null) || query.name().isBlank())
		{
			return list(player, t("Напиши, что ищешь: имя вещи, как в игре.", "Write what you look for: the item name as in the game."));
		}
		if (query.count() < 0)
		{
			return list(player, t("Проверь количество и цену: нужны числа.", "Check the amount and the price: numbers, please."));
		}
		final List<Named> found = PhantomRequests.getInstance().find(query.name());
		final long count = Math.max(1, query.count());
		if (found.isEmpty())
		{
			return list(player, t("Не знаю такой вещи: ", "No such item: ") + PhantomBoardKit.name(query.name(), NAME) + ".");
		}
		if (found.size() == 1)
		{
			return confirm(found.get(0).id(), count, query.limit());
		}
		final List<String> rows = new ArrayList<>();
		for (Named item : found)
		{
			rows.add(PhantomBoardSheet.deed(PhantomBoardKit.name(item.name(), 60), PhantomBoardSheet.small(t("Это", "This one"), WANTED + " item " + item.id() + " " + count + " " + query.limit(), 100), 100));
		}
		return PhantomBoard.title(t("Что из этого?", "Which one?"), t("Похожих вещей несколько", "Several items look alike")) + PhantomBoard.box("", PhantomBoardSheet.list(rows)) + back(WANTED);
	}

	/** Адену откладывают сразу, поэтому сумма — до нажатия. */
	private static String confirm(int item, long count, long price)
	{
		final String title = PhantomBoard.title(t("Новая заявка", "New request"), "");
		final ItemTemplate template = ItemData.getInstance().getTemplate(item);
		if (template == null)
		{
			return title + PhantomBoard.box("", t("Не знаю такой вещи.", "No such item.")) + back(WANTED);
		}
		final long lowest = PhantomRequestModel.lowest(template.getReferencePrice());
		final String what = PhantomBoard.color(PhantomBoard.HOT, PhantomBoardKit.name(template.getName(), 60) + " x" + PhantomBoardKit.money(count));
		final String again = " item " + item + " " + count + " $price";
		final String field = PhantomBoardSheet.row(PhantomBoardSheet.head(130, t("Цена за штуку", "Price each")), field("price", 140), "<td width=235>" + PhantomBoardSheet.small(t("Дальше", "Next"), WANTED + again, 100) + "</td>");
		final String lower = t("Торговец даёт за штуку ", "A merchant pays ") + PhantomBoardKit.money(lowest) + t(": дешевле никто не отдаст.", " each: nobody will sell for less.");
		final long total = PhantomRequestModel.total(count, price, Inventory.MAX_ADENA);
		if ((total < 0) || (price < lowest))
		{
			return title + PhantomBoard.box("", what + "<br1>" + (price == 0 ? t("Сколько дашь за штуку?", "How much will you pay for one?") : t("Проверь цену и количество.", "Check the price and the amount.")) + PhantomBoardSheet.under(lower) + PhantomBoardSheet.gap(8) + field) + back(WANTED);
		}
		return title + PhantomBoard.box("", what + "<br1>" + t("По ", "At ") + PhantomBoardKit.money(price) + t(" за штуку. Отложим ", " each. We set aside ") + PhantomBoard.color(PhantomBoard.HOT, PhantomBoardKit.money(total)) + t(" аден; чего не принесут, то вернём деньгами.", " adena; what is not delivered comes back as money.")) + PhantomBoardSheet.buttons(PhantomBoard.button(t("Оставить заявку", "Place the request"), WANTED + " place " + item + " " + count + " " + price, 160), PhantomBoard.button(t("Назад", "Back"), WANTED, 100));
	}

	private static String back(String page)
	{
		return PhantomBoardSheet.buttons(PhantomBoard.button(t("Назад", "Back"), page, 100));
	}

	// ---------- Заказы ремесленникам ----------

	/** Первый экран почты: что делают тебе и сколько заказали у тебя. */
	private static String brief(Player player)
	{
		final PhantomCraftChain chain = PhantomCraftChain.getInstance();
		final List<String> lines = new ArrayList<>();
		final Order own = PhantomCraftChain.enabled() ? chain.own(player) : null;
		if (chain.waits(player) > 0)
		{
			lines.add(PhantomBoard.color(PhantomBoard.GOOD, t("Готово, но не влезло: освободи место и вес в сумке.", "Ready, but it did not fit: free some space and weight.")));
		}
		if (own != null)
		{
			lines.add(PhantomBoardKit.name(PhantomScarcity.name(own.product()), NAME) + ": " + stage(own));
		}
		final int taken = PhantomPlayerCrafter.enabled() && PhantomPlayerCrafter.crafter(player) ? chain.taken(player).size() : 0;
		if (taken > 0)
		{
			lines.add(PhantomBoard.color(PhantomBoard.HOT, t("У тебя заказали вещей: ", "Orders for you to craft: ") + taken));
		}
		if (lines.isEmpty())
		{
			lines.add(PhantomBoard.note(t("Заказов нет. Сырьё соберут пешки, вещь сделает гном.", "No orders. Hunters gather materials, a dwarf crafts the item.")));
		}
		return PhantomBoardSheet.deed(String.join("<br1>", lines), PhantomBoardSheet.small(t("Все заказы", "All orders"), ORDERS, 100), 100);
	}

	/** Сколько сырья уже собрано и у кого работа. */
	private static String stage(Order order)
	{
		if (order.full())
		{
			return t("сырьё собрано, дело за мастером", "materials are in, now it is up to the crafter") + (order.maker() == 0 ? "" : " " + PhantomBoardKit.name(order.makerName(), 16));
		}
		long need = 0;
		long rest = 0;
		for (Map.Entry<Integer, Need> one : order.needs().entrySet())
		{
			need += one.getValue().count();
			rest += Math.max(0, order.missing(one.getKey()));
		}
		return t("сырья собрано ", "materials gathered ") + (need == 0 ? 0 : ((need - rest) * 100) / need) + " %, " + (order.maker() == 0 ? t("ищем мастера", "looking for a crafter") : t("мастер ", "crafter ") + PhantomBoardKit.name(order.makerName(), 16));
	}

	private static String orders(Player player, String[] args)
	{
		if (!PhantomCraftChain.working())
		{
			return PhantomBoard.title(t("Заказы", "Craft orders"), "") + PhantomBoard.box("", t("Заказы ремесленникам выключены в настройках этого мира.", "Craft orders are off in this world's settings."));
		}
		final String action = PhantomBoardKit.word(args, 1);
		switch (action)
		{
			case "order", "give", "cancel", "make", "refuse":
			{
				final String busy = PhantomBoardKit.busy(player);
				final String refusal = busy != null ? busy : PhantomCraftChain.getInstance().ask(player, action, amount(args, 2), amount(args, 3));
				return PhantomBoardKit.show(player, Tab.MAIL, "mail orders", board(player, 0, refusal != null ? refusal : t("Принято, ответ придёт в чат.", "Accepted, the answer will come in chat.")));
			}
			case "accept":
			{
				final String busy = PhantomBoardKit.busy(player);
				if (busy == null)
				{
					PhantomPlayerCrafter.toggle(player);
				}
				return PhantomBoardKit.show(player, Tab.MAIL, "mail orders", board(player, 0, busy != null ? busy : ""));
			}
			case "new":
			{
				return PhantomBoardKit.show(player, Tab.MAIL, "mail orders", bill(player, (int) amount(args, 2)));
			}
			default:
			{
				return board(player, PhantomBoardKit.number(args, 1), "");
			}
		}
	}

	private static String board(Player player, int page, String said)
	{
		final StringBuilder sb = new StringBuilder(8192);
		sb.append(PhantomBoard.title(t("Заказы ремесленникам", "Craft orders"), t("Пешки несут сырьё, гном делает вещь, платишь один раз", "Hunters bring materials, a dwarf crafts the item, you pay once"))).append(PhantomBoardKit.said(said));
		final boolean crafter = PhantomPlayerCrafter.enabled() && PhantomPlayerCrafter.crafter(player);
		if (crafter)
		{
			sb.append(PhantomBoard.box(t("Твоя мастерская", "Your workshop"), workshop(player)));
		}
		if (PhantomCraftChain.enabled())
		{
			final Order own = PhantomCraftChain.getInstance().own(player);
			sb.append(own != null ? PhantomBoard.box(t("Твой заказ", "Your order"), order(own)) : PhantomBoard.box(t("Что заказать", "What to order"), offers(page)));
			sb.append(others(player, own, crafter ? 1 : OTHERS));
		}
		return sb.toString();
	}

	private static String order(Order own)
	{
		final List<Integer> lacks = own.needs().keySet().stream().filter(item -> own.missing(item) > 0).toList();
		final String rest = lacks.stream().limit(GOODS).map(item -> PhantomBoardKit.name(PhantomScarcity.name(item), NAME) + " x" + PhantomBoardKit.money(own.missing(item))).collect(Collectors.joining(", ")) + (lacks.size() > GOODS ? t(" и ещё ", " and ") + (lacks.size() - GOODS) + t("", " more") : "");
		return PhantomBoardSheet.gold(PhantomBoardKit.name(PhantomScarcity.name(own.product()), 60)) + "<br1>" + stage(own) + ", " + t("ещё ", "") + hours(own.expires(), System.currentTimeMillis()) + t("", " left") + (lacks.isEmpty() ? "" : PhantomBoardSheet.under(t("Не хватает: ", "Missing: ") + rest)) + PhantomBoardSheet.gap(8) + PhantomBoardSheet.side(PhantomBoardSheet.small(t("Сдать своё сырьё", "Give my materials"), ORDERS + " give " + own.id(), 150), PhantomBoardSheet.small(t("Отменить", "Cancel"), ORDERS + " cancel " + own.id(), 100));
	}

	private static String offers(int asked)
	{
		final List<Offer> offers = new ArrayList<>(PhantomCraftChain.getInstance().offers().values());
		if (offers.isEmpty())
		{
			return PhantomBoard.note(t("Заказать пока нечего: ремесленники ещё не обзавелись рецептами.", "Nothing to order yet: crafters have no recipes."));
		}
		offers.sort((a, b) -> PhantomScarcity.name(a.product()).compareToIgnoreCase(PhantomScarcity.name(b.product())));
		final int page = PhantomBoardPick.page(asked, offers.size(), OFFERS);
		final List<Offer> shown = PhantomBoardPick.sheet(offers, page, OFFERS);
		final List<String> rows = new ArrayList<>();
		for (int i = 0; i < shown.size(); i += 2)
		{
			rows.add(PhantomBoardSheet.row(offer(shown, i, 253), offer(shown, i + 1, 252)));
		}
		return String.join(PhantomBoardSheet.thin(), rows) + PhantomBoardSheet.pager(page, offers.size(), OFFERS, ORDERS);
	}

	private static String offer(List<Offer> shown, int index, int width)
	{
		return PhantomBoardSheet.text(width, index >= shown.size() ? "" : PhantomBoardSheet.name(PhantomBoardKit.name(PhantomScarcity.name(shown.get(index).product()), NAME), ORDERS + " new " + shown.get(index).plan().recipe()));
	}

	/** Чужие заказы: недостающее сырьё можно сдать за деньги. */
	private static String others(Player player, Order own, int most)
	{
		final long now = System.currentTimeMillis();
		final List<String> rows = new ArrayList<>();
		for (Order order : PhantomCraftChain.getInstance().orders())
		{
			if ((order == own) || order.full() || (order.customer() == player.getObjectId()) || PhantomBiography.hidden(order.name()) || (rows.size() >= most))
			{
				continue;
			}
			final String lacks = order.needs().entrySet().stream().filter(need -> order.missing(need.getKey()) > 0).limit(2).map(need -> PhantomBoardKit.name(PhantomScarcity.name(need.getKey()), 24) + " x" + PhantomBoardKit.money(order.missing(need.getKey())) + t(" по ", " at ") + PhantomBoardKit.money(PhantomCraftChainModel.offer(need.getValue().top(), order.created(), order.expires(), now))).collect(Collectors.joining(", "));
			rows.add(PhantomBoardSheet.deed(PhantomBoardSheet.gold(PhantomBoardKit.name(PhantomScarcity.name(order.product()), NAME)) + ", " + PhantomBoardKit.name(order.name(), 16) + PhantomBoardSheet.under(lacks), PhantomBoardSheet.small(t("Сдать сырьё", "Sell materials"), ORDERS + " give " + order.id(), 110), 110));
		}
		return rows.isEmpty() ? "" : PhantomBoard.box(t("Собирают другие, платят за сырьё", "Others are gathering and pay for materials"), PhantomBoardSheet.list(rows));
	}

	/** Живой мастер: принимает ли заказы и что ему принесли. */
	private static String workshop(Player player)
	{
		final boolean open = PhantomPlayerCrafter.open(player);
		final long now = System.currentTimeMillis();
		final List<String> rows = new ArrayList<>();
		rows.add(PhantomBoardSheet.deed(PhantomBoard.note(open ? t("Заказы принимаешь: пешки подойдут сами, не уходи из города.", "You take orders: hunters will come to you, stay in town.") : t("Пешки могут заказывать вещи тебе: сырьё их, плата твоя.", "Hunters can order from you: their materials, your fee.")), PhantomBoardSheet.small(open ? t("Не принимать", "Stop") : t("Принимать", "Take orders"), ORDERS + " accept", 110), 110));
		for (Order order : PhantomCraftChain.getInstance().taken(player).stream().limit(2).toList())
		{
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(295, PhantomBoardSheet.gold(PhantomBoardKit.name(PhantomScarcity.name(order.product()), NAME) + (order.amount() > 1 ? " x" + order.amount() : "")) + PhantomBoardSheet.under(PhantomBoardKit.name(order.name(), 16) + t(", плата ", ", fee ") + PhantomBoardKit.money(order.fee()) + ", " + hours(order.expires(), now))), PhantomBoardSheet.act(105, PhantomBoardSheet.small(t("Сделать", "Craft"), ORDERS + " make " + order.id(), 95)), PhantomBoardSheet.act(105, PhantomBoardSheet.small(t("Отказаться", "Refuse"), ORDERS + " refuse " + order.id(), 95))));
		}
		return PhantomBoardSheet.list(rows);
	}

	/** Счёт до заказа: сколько отложим и не дешевле ли готовое в лавке. */
	private static String bill(Player player, int recipe)
	{
		final PhantomCraftChain chain = PhantomCraftChain.getInstance();
		final Offer offer = chain.offers().get(recipe);
		final Bill bill = offer == null ? null : chain.bill(player, recipe);
		if (bill == null)
		{
			return board(player, 0, t("Такого заказа сейчас не берут.", "This order is not taken now."));
		}
		final String needs = bill.needs().entrySet().stream().map(one -> PhantomBoardKit.name(PhantomScarcity.name(one.getKey()), NAME) + " x" + PhantomBoardKit.money(one.getValue().count())).collect(Collectors.joining(", "));
		final long shop = PhantomCraftChain.shop(player, offer);
		final String cheaper = (shop > 0) && (shop < (bill.total() + offer.plan().unseal())) ? "<br1>" + PhantomBoard.color(PhantomBoard.HOT, t("Выгоднее магазин: готовая вещь там стоит ", "The shop is cheaper: it sells the item for ") + PhantomBoardKit.money(shop) + ".") : "";
		return PhantomBoard.title(PhantomBoardKit.name(PhantomScarcity.name(offer.product()), 60), t("Новый заказ", "New order")) + PhantomBoard.box("", t("Отложим ", "We set aside ") + PhantomBoard.color(PhantomBoard.HOT, PhantomBoardKit.money(bill.total())) + t(" аден: сырьё и работа мастера (", " adena: materials and the crafter's work (") + PhantomBoardKit.money(bill.fee()) + t("). Что сдашь сам или соберут дешевле, вернётся.", "). Whatever you give yourself or comes cheaper is returned.") + cheaper + PhantomBoardSheet.under(t("Сырьё: ", "Materials: ") + needs)) + PhantomBoardSheet.buttons(PhantomBoard.button(t("Заказать", "Order"), ORDERS + " order " + recipe + " " + bill.total(), 130), PhantomBoard.button(t("Назад", "Back"), ORDERS, 100));
	}
}
