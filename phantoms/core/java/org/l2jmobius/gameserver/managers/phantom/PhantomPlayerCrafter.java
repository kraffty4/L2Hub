// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.ManufactureItem;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Need;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainStore.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Reply;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Word;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomPlayerCrafterModel.Part;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Outcome;

/**
 * L2Hub: живой — мастер (docs/PHANTOMS.md, раздел 4.228; ключ {@code HunterPlayerCrafter}, по умолчанию выключен; хроники с {@link PhantomCompat#ESCROW}).
 * <ul>
 * <li>Гном с Create Item принимает заказы: сидит мастерской, нажал «Принимать заказы» в {@code .craft} или крикнул «крафчу».</li>
 * <li>Пешка в том же городе, которой нужна вещь из его книги рецептов, подходит, называет плату и ждёт ответа. Сырьё своё, недостающее покупает у торговца.</li>
 * <li>Договорились — сырьё и плата уходят в резерв заказа ({@link PhantomCraftChainStore}) и в кассу. Мастер делает его кнопкой в {@code .craft} или словом «готово» и сразу получает плату.</li>
 * <li>Шанс ниже 100 % — платит заказчик, как в игре: сырьё сгорело, работа оплачена. Мастер отказался, пропал до срока или ключ выключили — сырьё и плата вернулись пешке.</li>
 * </ul>
 * Книга, рабочий поток и выдача — общие с производством на заказ ({@link PhantomCraftChain}); заказ с чужим сырьём от своего отличает нулевой потолок цены ({@link Order#carried}).
 */
final class PhantomPlayerCrafter
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPlayerCrafter.class.getName());

	/** Мастера ищут не дальше этого. */
	private static final int RANGE = 3500;
	private static final int REACH = 200;
	private static final long WALK_TIME = 60000;
	private static final long ANSWER_TIME = 120000;
	private static final long DEAL_TIME = 30000;
	/** Пешка думает о заказе не чаще; к одному мастеру подходят не чаще. */
	private static final long PAWN_GAP = 20 * 60000L;
	private static final long MAKER_GAP = 60000;
	/** Столько зарядов — уже запас. */
	private static final long SHOTS = 1000;

	private enum Stage
	{
		WALK,
		ASK,
		DEAL
	}

	private static final class Talk
	{
		final Player customer;
		final int maker;
		final RecipeList recipe;
		/** Больше не даст. */
		final long most;
		volatile long fee;
		volatile Stage stage = Stage.WALK;
		volatile long since;

		Talk(Player customer, int maker, RecipeList recipe, long fee, long most, long now)
		{
			this.customer = customer;
			this.maker = maker;
			this.recipe = recipe;
			this.fee = fee;
			this.most = most;
			since = now;
		}
	}

	/** Разговоры по заказчику и по мастеру: один на каждого. */
	private static final Map<Integer, Talk> TALKS = new ConcurrentHashMap<>();
	private static final Map<Integer, Talk> BUSY = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> REST = new ConcurrentHashMap<>();
	/** Кто сказал, что принимает заказы; открытая мастерская говорит сама за себя. */
	private static final Set<Integer> OPEN = ConcurrentHashMap.newKeySet();
	private static volatile List<Player> _makers = List.of();

	private PhantomPlayerCrafter()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PLAYER_CRAFTER && PhantomEscrow.supported();
	}

	// ---------- Кто принимает ----------

	/** Раз в 10 с. */
	static void control(long now)
	{
		// Заказчик вышел из мира посреди разговора: мастер снова свободен.
		for (Talk talk : TALKS.values())
		{
			if (!PhantomEscrow.present(talk.customer) || ((now - talk.since) > (ANSWER_TIME + DEAL_TIME)))
			{
				drop(talk, now);
			}
		}
		if (!enabled())
		{
			_makers = List.of();
			return;
		}
		OPEN.removeIf(id -> World.getPlayer(id) == null);
		final List<Player> makers = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if (!PhantomManager.getInstance().isPhantom(player) && accepts(player))
			{
				makers.add(player);
			}
		}
		_makers = makers;
	}

	/** Может быть мастером: гном-ремесленник с Create Item. */
	static boolean crafter(Player player)
	{
		return PhantomCraft.isCrafter(player) && (PhantomCraft.createItemLevel(player) > 0);
	}

	private static boolean accepts(Player player)
	{
		return PhantomEscrow.present(player) && crafter(player) && (OPEN.contains(player.getObjectId()) || (player.getPrivateStoreType() == PrivateStoreType.MANUFACTURE)) && !player.isDead() && player.isInsideZone(ZoneId.PEACE);
	}

	static boolean open(Player player)
	{
		return OPEN.contains(player.getObjectId());
	}

	/** Кнопка в окне: принимать или не принимать. */
	static void toggle(Player player)
	{
		if (enabled() && crafter(player) && !OPEN.remove(player.getObjectId()))
		{
			OPEN.add(player.getObjectId());
		}
	}

	/**
	 * «Крафчу, ресы ваши» в крик или торговый чат.
	 * @return мастер начал принимать заказы
	 */
	static boolean onChat(Player player, String text)
	{
		if (!enabled() || PhantomManager.getInstance().isPhantom(player) || !crafter(player) || !PhantomPlayerCrafterModel.offers(text))
		{
			return false;
		}
		if (OPEN.add(player.getObjectId()))
		{
			player.sendMessage(tr("Принимаешь заказы пешек. Они подойдут сами, если им нужно что-то из твоих рецептов. Перестать: .craft"));
		}
		return true;
	}

	// ---------- Пешка ----------

	/**
	 * Охотник в городе: подойти к живому мастеру и договориться.
	 * @return занят разговором
	 */
	static boolean visit(Player pawn, PhantomTemplate template, long now)
	{
		final int id = pawn.getObjectId();
		final Talk talk = TALKS.get(id);
		if (talk != null)
		{
			return hold(talk, now);
		}
		if (!enabled() || (template == null) || _makers.isEmpty() || (now < REST.getOrDefault(id, 0L)) || !PhantomEscrow.ready() || !pawn.isInsideZone(ZoneId.PEACE) || pawn.isInCombat() || !PhantomEscrow.present(pawn) || PhantomManager.getInstance().isSecret(pawn))
		{
			return false;
		}
		final PhantomCraftChain chain = PhantomCraftChain.getInstance();
		final List<Player> near = new ArrayList<>();
		for (Player maker : _makers)
		{
			if (accepts(maker) && !BUSY.containsKey(maker.getObjectId()) && (now >= REST.getOrDefault(maker.getObjectId(), 0L)) && (maker.getInstanceId() == pawn.getInstanceId()) && (pawn.calculateDistance2D(maker) <= RANGE)
				&& (chain.taken(maker).size() < PhantomPlayerCrafterModel.MAX_LOAD) && !PhantomQuarrels.getInstance().bars(pawn, maker))
			{
				near.add(maker);
			}
		}
		if (near.isEmpty())
		{
			return false;
		}
		REST.put(id, now + PAWN_GAP);
		if ((chain.own(pawn) != null) || (chain.waits(pawn) > 0))
		{
			return false;
		}
		for (Player maker : PhantomRepute.choose(pawn, near, Kind.CRAFT))
		{
			final Talk wish = wish(pawn, template, maker, now);
			if ((wish != null) && (BUSY.putIfAbsent(wish.maker, wish) == null))
			{
				TALKS.put(id, wish);
				LOGGER.info(PhantomPlayerCrafter.class.getSimpleName() + ": " + pawn.getName() + " walks to " + maker.getName() + " to order " + PhantomScarcity.name(wish.recipe.getItemId()) + ".");
				return hold(wish, now);
			}
		}
		return false;
	}

	/** Что пешке нужно из книги этого мастера и по карману. */
	private static Talk wish(Player pawn, PhantomTemplate template, Player maker, long now)
	{
		final List<RecipeList> book = new ArrayList<>(maker.getDwarvenRecipeBook());
		Collections.shuffle(book);
		for (RecipeList recipe : book)
		{
			final int mp = PhantomCraftChain.mp(recipe);
			if ((mp < 0) || (mp > maker.getMaxMp()) || !recipe.isDwarvenRecipe() || (recipe.getLevel() > PhantomCraft.createItemLevel(maker)) || !wants(pawn, template, recipe))
			{
				continue;
			}
			final long usual = usual(recipe);
			final long most = most(pawn, recipe, usual);
			final ManufactureItem listed = maker.getPrivateStoreType() == PrivateStoreType.MANUFACTURE ? maker.getManufactureItems().get(recipe.getId()) : null;
			final long fee = (listed != null) && (listed.getCost() > 0) ? listed.getCost() : usual;
			if ((most > 0) && (fee <= most))
			{
				return new Talk(pawn, maker.getObjectId(), recipe, fee, most, now);
			}
		}
		return null;
	}

	private static boolean wants(Player pawn, PhantomTemplate template, RecipeList recipe)
	{
		final int product = recipe.getItemId();
		return product == PhantomHunterOutfit.ordinaryShot(pawn) ? PhantomHunterOutfit.count(pawn, product) < SHOTS : PhantomCraftChain.better(pawn, template, product);
	}

	private static long usual(RecipeList recipe)
	{
		final ItemTemplate product = ItemData.getInstance().getTemplate(recipe.getItemId());
		return product == null ? 0 : Math.max(100, (product.getReferencePrice() * recipe.getCount() * PhantomHuntersConfig.HUNTER_CRAFT_FEE_PERCENT) / 100);
	}

	/** Самое большее за работу; 0 — невыгодно, не по карману или сырья здесь не купить. */
	private static long most(Player pawn, RecipeList recipe, long usual)
	{
		final List<Part> parts = parts(pawn, recipe);
		final long buy = parts == null ? -1 : PhantomPlayerCrafterModel.buy(parts);
		if (buy < 0)
		{
			return 0;
		}
		final long most = PhantomPlayerCrafterModel.highest(PhantomPlayerCrafterModel.value(parts), usual, recipe.getSuccessRate(), HunterShopPrices.buyPrice(recipe.getItemId()) * recipe.getCount(), PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_OVERPAY);
		return Math.max(0, Math.min(most, PhantomHunterOutfit.spareAdena(pawn) - buy));
	}

	private static List<Part> parts(Player pawn, RecipeList recipe)
	{
		final Map<Integer, Long> town = PhantomHunterOutfit.townGoods(pawn);
		final Map<Integer, Long> counts = new LinkedHashMap<>();
		for (var part : recipe.getRecipes())
		{
			counts.merge(part.getItemId(), (long) part.getQuantity(), Long::sum);
		}
		final List<Part> parts = new ArrayList<>();
		for (Map.Entry<Integer, Long> need : counts.entrySet())
		{
			final ItemTemplate item = ItemData.getInstance().getTemplate(need.getKey());
			if (item == null)
			{
				return null;
			}
			final Item stack = PhantomCraftChain.stack(pawn, need.getKey());
			parts.add(new Part(need.getKey(), need.getValue(), stack == null ? 0 : stack.getCount(), town.getOrDefault(need.getKey(), 0L), item.getReferencePrice()));
		}
		return parts;
	}

	/** @return разговор ещё идёт */
	private static boolean hold(Talk talk, long now)
	{
		final Player maker = World.getPlayer(talk.maker);
		if ((talk.stage != Stage.DEAL) && (!enabled() || (maker == null) || !accepts(maker) || (maker.getInstanceId() != talk.customer.getInstanceId()) || !PhantomEscrow.present(talk.customer) || talk.customer.isDead() || talk.customer.isInCombat()))
		{
			drop(talk, now);
			return false;
		}
		switch (talk.stage)
		{
			case WALK ->
			{
				if (talk.customer.calculateDistance2D(maker) <= REACH)
				{
					talk.stage = Stage.ASK;
					talk.since = now;
					offer(talk, maker);
				}
				else if ((now - talk.since) > WALK_TIME)
				{
					drop(talk, now);
					return false;
				}
				else if (!talk.customer.isMoving())
				{
					if (talk.customer.isSitting())
					{
						talk.customer.standUp();
					}
					talk.customer.setRunning();
					talk.customer.getAI().setIntentionMoveTo(new Location(maker.getX(), maker.getY(), maker.getZ()));
				}
			}
			case ASK ->
			{
				if ((now - talk.since) > ANSWER_TIME)
				{
					say(talk.customer, maker, "Ладно, поищу другого мастера.");
					drop(talk, now);
					return false;
				}
			}
			case DEAL ->
			{
				if ((now - talk.since) > DEAL_TIME)
				{
					drop(talk, now);
					return false;
				}
			}
		}
		return true;
	}

	private static void drop(Talk talk, long now)
	{
		TALKS.remove(talk.customer.getObjectId(), talk);
		BUSY.remove(talk.maker, talk);
		REST.put(talk.maker, now + MAKER_GAP);
	}

	private static void offer(Talk talk, Player maker)
	{
		final String name = PhantomScarcity.name(talk.recipe.getItemId()) + (talk.recipe.getCount() > 1 ? " x" + talk.recipe.getCount() : "");
		if (talk.recipe.getSuccessRate() < 100)
		{
			say(talk.customer, maker, "Скрафтишь %s? Ресы мои, за работу %s аден. Шанс %s%%, сгорит — я не в обиде, плачу всё равно.", name, talk.fee, talk.recipe.getSuccessRate());
		}
		else
		{
			say(talk.customer, maker, "Скрафтишь %s? Ресы мои, за работу %s аден.", name, talk.fee);
		}
	}

	private static void say(Player pawn, Player player, String line, Object... args)
	{
		PhantomCompanionManager.whisper(pawn, player, PhantomSpeech.format(line, args));
	}

	/**
	 * Шёпот пешке: ответ на её просьбу, торг, «готово» по принятому заказу.
	 * @return это было о заказе
	 */
	static boolean onWhisper(Player player, Player pawn, String text)
	{
		if (!enabled())
		{
			return false;
		}
		final Talk talk = TALKS.get(pawn.getObjectId());
		if ((talk == null) || (talk.maker != player.getObjectId()) || (talk.stage != Stage.ASK))
		{
			return ready(player, pawn, text);
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(pawn.getName());
		final Collection<String> names = template == null ? List.of() : template.getAliases();
		final Reply reply = PhantomErrandModel.reply(text, names);
		synchronized (talk)
		{
			if (talk.stage != Stage.ASK)
			{
				return true;
			}
			final long now = System.currentTimeMillis();
			final long asks = PhantomServiceModel.asks(reply, text, talk.fee);
			if (asks < 0)
			{
				say(pawn, player, "Ладно, поищу другого мастера.");
				drop(talk, now);
				return true;
			}
			if (asks > 0)
			{
				if (asks > talk.most)
				{
					talk.fee = talk.most;
					talk.since = now;
					say(pawn, player, "Дороже %s не дам. Идёт?", talk.most);
					return true;
				}
				talk.fee = asks;
			}
			else if ((reply.word() != Word.YES) && !reply.any() && !PhantomServiceModel.agrees(text, names))
			{
				return false;
			}
			talk.stage = Stage.DEAL;
			talk.since = now;
		}
		PhantomCraftChain.getInstance().carry(pawn);
		return true;
	}

	/** «Готово» тому, чей заказ у мастера в работе. */
	private static boolean ready(Player player, Player pawn, String text)
	{
		for (Order order : PhantomCraftChain.getInstance().taken(player))
		{
			if ((order.customer() == pawn.getObjectId()) && PhantomPlayerCrafterModel.makes(text))
			{
				final String refusal = PhantomCraftChain.getInstance().ask(player, "make", order.id(), 0);
				if (refusal != null)
				{
					player.sendMessage(refusal);
				}
				return true;
			}
		}
		return false;
	}

	// ---------- Рабочий поток: зовёт PhantomCraftChain под кассой ----------

	/** По рукам: плата — в кассу, сырьё — в резерв. Что-то сорвалось — всё назад сразу. */
	static void place(Player pawn, long now) throws SQLException
	{
		final Talk talk = TALKS.get(pawn.getObjectId());
		if ((talk == null) || (talk.stage != Stage.DEAL))
		{
			return;
		}
		final Player maker = World.getPlayer(talk.maker);
		try
		{
			final Order order = maker == null ? null : carry(pawn, maker, talk.recipe, talk.fee, now + (PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_HOURS * 3600000L), now);
			if (order == null)
			{
				if (maker != null)
				{
					say(pawn, maker, "Не срослось с ресами, извини. В другой раз.");
				}
				return;
			}
			LOGGER.info(PhantomPlayerCrafter.class.getSimpleName() + ": order " + order.id() + ": " + pawn.getName() + " orders " + PhantomScarcity.name(order.product()) + " from the player " + maker.getName() + ", fee " + order.fee() + ".");
			say(pawn, maker, "Договорились, %s аден и ресы в кассе. Сделаешь — напиши «готово» или жми в .craft. Жду %s ч.", order.fee(), PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_HOURS);
		}
		finally
		{
			drop(talk, now);
		}
	}

	/** @return заказ, в котором лежит всё; {@code null} — не вышло, и всё уже возвращается заказчику */
	private static Order carry(Player pawn, Player maker, RecipeList recipe, long fee, long expires, long now) throws SQLException
	{
		final List<Part> parts = parts(pawn, recipe);
		final long buy = parts == null ? -1 : PhantomPlayerCrafterModel.buy(parts);
		if ((buy < 0) || (fee <= 0) || ((buy + fee) > pawn.getAdena()) || !PhantomEscrow.present(pawn))
		{
			return null;
		}
		final Map<Integer, Need> needs = new LinkedHashMap<>();
		parts.forEach(part -> needs.put(part.item(), new Need(part.count(), 0)));
		final String name = PhantomScarcity.name(recipe.getItemId());
		final long id = PhantomCraftChainStore.create(pawn, recipe.getId(), recipe.getItemId(), recipe.getCount(), needs, fee, expires, now);
		PhantomEscrow.hold(pawn, fee, PhantomCraftChainStore.KIND, (int) id, name.length() > 45 ? name.substring(0, 45) : name, expires + PhantomCraftChainStore.DEAL_RESERVE, now);
		if (!PhantomCraftChainStore.mend(now).containsKey((int) id))
		{
			return null;
		}
		PhantomCraftChainStore.assign(id, maker, now);
		final Order order = find(id);
		boolean ok = order != null;
		for (Part part : parts)
		{
			final long own = Math.min(part.count(), part.have());
			if (ok && (own > 0))
			{
				final Item stack = PhantomCraftChain.stack(pawn, part.item());
				ok = (stack != null) && PhantomCraftChainStore.supply(pawn, order, stack, own, 0, now);
			}
			if (ok && (part.missing() > 0))
			{
				ok = PhantomCraftChainStore.buy(pawn, order, part.item(), part.missing(), part.missing() * part.shop(), 0, now);
			}
		}
		final Order full = find(id);
		if (ok && (full != null) && full.full())
		{
			return full;
		}
		if (full != null)
		{
			PhantomCraftChain.giveBack(full, now);
		}
		return null;
	}

	private static Order find(long id) throws SQLException
	{
		return PhantomCraftChainStore.open().stream().filter(order -> order.id() == id).findFirst().orElse(null);
	}

	/** Мастер делает заказ. */
	static void make(Player maker, long id, long now) throws SQLException
	{
		final Order order = find(id);
		if ((order == null) || !order.carried() || (order.maker() != maker.getObjectId()) || (now >= order.expires()))
		{
			maker.sendMessage(tr("Этого заказа уже нет."));
			return;
		}
		final RecipeList recipe = RecipeData.getInstance().getRecipeList(order.recipe());
		final int mp = recipe == null ? -1 : PhantomCraftChain.mp(recipe);
		if ((mp < 0) || !crafter(maker) || (PhantomCraft.createItemLevel(maker) < recipe.getLevel()) || !maker.hasRecipeList(recipe.getId()))
		{
			maker.sendMessage(tr("Запиши этот рецепт в книгу и изучи умение «Создать Вещь» до уровня рецепта."));
			return;
		}
		if (maker.isDead() || maker.isInCombat() || !maker.isInsideZone(ZoneId.PEACE) || (maker.getCurrentMp() < mp))
		{
			maker.sendMessage(String.format(tr("Делать заказ — в городе, не в бою, и нужно %s MP."), mp));
			return;
		}
		final Deal deal = PhantomCraftChainStore.mend(now).get((int) id);
		final boolean made = Rnd.get(100) < recipe.getSuccessRate();
		if ((deal == null) || !PhantomCraftChainStore.make(deal.id(), id, maker, made, now))
		{
			maker.sendMessage(tr("Этого заказа уже нет."));
			return;
		}
		maker.setCurrentMp(Math.max(0, maker.getCurrentMp() - mp));
		final String name = PhantomScarcity.name(order.product());
		LOGGER.info(PhantomPlayerCrafter.class.getSimpleName() + ": order " + id + ": the player " + maker.getName() + (made ? " makes " : " burns ") + name + " for " + order.name() + ", fee " + order.fee() + ".");
		maker.sendMessage(String.format(tr(made ? "Готово: %s для %s." : "Не вышло, сырьё сгорело: %s для %s. Работа всё равно оплачена."), name, order.name()));
		PhantomCraftChain.report(order, Outcome.DONE, order.fee(), usual(recipe));
		final Player pawn = World.getPlayer(order.customer());
		if (pawn != null)
		{
			say(pawn, maker, made ? "Огонь, спасибо! Буду знать, к кому идти." : "Эх, сгорело. Ну бывает, спасибо за работу.");
			if (made)
			{
				PhantomNews.post("craft", PhantomSpeech.format("Мастер %s сделал на заказ %s для %s", maker.getName(), name, order.name()), maker.getName(), maker);
			}
		}
	}

	/** Мастер передумал. */
	static void refuse(Player maker, long id, long now) throws SQLException
	{
		final Order order = find(id);
		if ((order == null) || !order.carried() || (order.maker() != maker.getObjectId()))
		{
			maker.sendMessage(tr("Этого заказа уже нет."));
			return;
		}
		PhantomCraftChain.giveBack(order, now);
		LOGGER.info(PhantomPlayerCrafter.class.getSimpleName() + ": order " + id + ": the player " + maker.getName() + " gives up, everything goes back to " + order.name() + ".");
		maker.sendMessage(tr("Заказ отдан обратно: сырьё и плата вернулись заказчику."));
		PhantomCraftChain.report(order, Outcome.RETURNED, 0, 0);
		final Player pawn = World.getPlayer(order.customer());
		if (pawn != null)
		{
			say(pawn, maker, "Ладно, поищу другого мастера.");
		}
	}

	/** Проход по открытому заказу: срок, выключенный ключ и всё, что оборвалось на полпути, — назад заказчику. */
	static void step(Order order, Deal deal, long now) throws SQLException
	{
		final boolean late = now >= order.expires();
		if (enabled() && (deal != null) && order.full() && !late)
		{
			return;
		}
		PhantomCraftChainStore.back(deal == null ? 0 : deal.id(), order.id(), now);
		LOGGER.info(PhantomPlayerCrafter.class.getSimpleName() + ": order " + order.id() + " of " + order.name() + " goes back: " + (!enabled() ? "player crafters are off" : late ? order.makerName() + " has not made it in time" : "it was interrupted") + ".");
		if (enabled() && late && order.full())
		{
			final Player maker = World.getPlayer(order.maker());
			final boolean reported = PhantomCraftChain.report(order, Outcome.FAILED, 0, 0);
			if (maker != null)
			{
				maker.sendMessage(String.format(reported ? tr("Срок вышел: %s для %s. Сырьё и плата вернулись заказчику, в твоё имя это пошло срывом.") : tr("Срок вышел: %s для %s. Сырьё и плата вернулись заказчику."), PhantomScarcity.name(order.product()), order.name()));
			}
		}
	}

	// ---------- Самопроверка ----------

	/**
	 * Часть {@code HuntersSelfTest = PLAYERMARKET}: мастера играет {@code maker}. Заказ со всем сырьём, работа, повтор; второй заказ и отказ; третий — сгорел. Звать под {@link PhantomEscrow#DESK}.
	 * Сырьё создаёт сама: только на копии базы.
	 * @return что не сошлось; пусто — всё
	 */
	static List<String> deskTest(Player pawn, Player maker, RecipeList recipe, long fee) throws SQLException
	{
		final List<String> wrong = new ArrayList<>();
		final long now = System.currentTimeMillis();
		PhantomEscrow.create(PhantomCraftChainStore.TABLES);
		final long purse = pawn.getAdena();
		final long wage = maker.getAdena();
		final long had = pawn.getInventory().getInventoryItemCount(recipe.getItemId(), -1);
		for (int round = 0; round < 3; round++)
		{
			for (var part : recipe.getRecipes())
			{
				PhantomCompat.addItem(pawn, org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.REWARD, part.getItemId(), part.getQuantity(), pawn);
			}
			final Order order = carry(pawn, maker, recipe, fee, now + 3600000, now);
			if (order == null)
			{
				wrong.add("заказ " + round + " не оформлен");
				break;
			}
			if (round == 1)
			{
				PhantomCraftChain.giveBack(order, now);
			}
			else
			{
				final long deal = PhantomCraftChainStore.mend(now).get((int) order.id()).id();
				if (!PhantomCraftChainStore.make(deal, order.id(), maker, round == 0, now) || PhantomCraftChainStore.make(deal, order.id(), maker, true, now))
				{
					wrong.add("заказ " + round + " не сделан или сделан дважды");
				}
			}
			for (PhantomCraftChainStore.Due due : PhantomCraftChainStore.waiting())
			{
				if (due.job() == order.id())
				{
					PhantomCraftChainStore.give(pawn, due, due.rest(), due.item(), null, 0, now);
				}
			}
			synchronized (PhantomEscrow.DESK)
			{
				PhantomEscrow.payOut(now);
			}
		}
		if ((pawn.getAdena() != (purse - (2 * fee))) || (maker.getAdena() != (wage + (2 * fee))))
		{
			wrong.add("заказчик " + (pawn.getAdena() - purse) + ", мастер " + (maker.getAdena() - wage) + " аден при плате " + fee);
		}
		if (pawn.getInventory().getInventoryItemCount(recipe.getItemId(), -1) != (had + recipe.getCount()))
		{
			wrong.add("вещей у заказчика +" + (pawn.getInventory().getInventoryItemCount(recipe.getItemId(), -1) - had));
		}
		return wrong;
	}
}