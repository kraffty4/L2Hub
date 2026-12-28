// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Need;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Plan;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainModel.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainStore.Due;
import org.l2jmobius.gameserver.managers.phantom.PhantomCraftChainStore.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Outcome;

/**
 * L2Hub: производство на заказ (docs/PHANTOMS.md, раздел 4.204; ключ {@code HunterCraftChain}, по умолчанию выключен; хроники с {@link PhantomCompat#ESCROW}).
 * <ul>
 * <li>Заказчик — пешка, которой вещь лучше надетой, или живой ({@code .craft}). Аванс на всё сырьё и работу уходит в кассу {@link PhantomEscrow}.</li>
 * <li>Сырьё сдают все, у кого оно есть: пешки в городе — сами, живые — из окна. За ним едут добытчики ({@link PhantomScarcity}); чего не принесли к четверти срока, пешки докупают у торговца.</li>
 * <li>Мастер — гном с нужным Create Item. Всё собрано, а он в городе — делает; пропал — заказ уходит другому.</li>
 * <li>Срок вышел или заказ отменили — сдатчикам платят, сырьё и остаток аванса возвращаются заказчику.</li>
 * </ul>
 * Что заказывают, задаёт {@code HunterCraftChainRecipes}: состав, мастерство и MP берутся из рецепта датапака. Рецепты с шансом ниже 100 % не принимаются.
 * В тике — только память. Вся база — в одном рабочем потоке ({@link #work}), её шаги — {@link PhantomCraftChainStore}.
 */
public final class PhantomCraftChain
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCraftChain.class.getName());

	private static final long DAY = 86400000;
	private static final long WORK_GAP = 30000;
	/** Пешка заглядывает к заказам не чаще, а ждёт приёма сырья не дольше. */
	private static final long VISIT_GAP = 10 * 60000L;
	private static final long VISIT_MAX = 20000;
	private static final int MAX_ORDERS = 8;
	private static final int PAWN_ORDERS = 3;
	/** Шанс, что пешка с деньгами закажет, а не купит, %. */
	private static final int ORDER_CHANCE = 25;

	private static final String[] ORDER_LINES = { "собираю ресы на %s, плачу по заказу", "заказал %s у гнома. у кого есть ресы — сдавайте, заплатят", "кому ресы некуда девать? идёт сборка на %s" };

	/** Что можно заказать: строка настройки и рецепт датапака. */
	record Offer(Plan plan, RecipeList recipe, int mp)
	{
		int product()
		{
			return recipe.getItemId();
		}
	}

	/** Цена заказа на сейчас. */
	record Bill(Map<Integer, Need> needs, long fee, double scarcity)
	{
		long total()
		{
			return PhantomCraftChainModel.cost(needs) + fee;
		}
	}

	private enum Task
	{
		ORDER,
		GIVE,
		CANCEL,
		/** Живому мастеру ({@link PhantomPlayerCrafter}): заказ пешки, работа, отказ. */
		CARRY,
		MAKE,
		REFUSE
	}

	/** Просьба из тика или окна, выполняет рабочий поток. {@code id} — рецепт или заказ, {@code most} — сколько человек согласился заплатить. */
	private record Job(Task task, Player player, long id, long most)
	{
	}

	private final Queue<Job> _jobs = new ConcurrentLinkedQueue<>();
	private final AtomicBoolean _working = new AtomicBoolean();
	private volatile Map<Integer, Offer> _offers = Map.of();
	private String _recipes = "";
	/** Открытые заказы и ждущие вещи по последнему чтению базы. */
	private volatile List<Order> _orders = List.of();
	private volatile List<Due> _due = List.of();
	private volatile Map<Integer, Long> _missing = Map.of();
	private volatile List<Player> _people = List.of();
	/** Кого держим в городе, пока принимают сырьё; когда пешка заглянет снова. */
	private final Map<Integer, Long> _visiting = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _rest = new ConcurrentHashMap<>();
	/** Готовое у пешки в сумке: наденет в городе. */
	private final Map<Integer, Integer> _made = new ConcurrentHashMap<>();
	/** Заказчик → что ему делают: пока заказ открыт, такое же он не покупает. */
	private final Map<Integer, Integer> _ordered = new ConcurrentHashMap<>();
	/** Кому уже сказали, что вещи не влезли. */
	private final Set<Long> _told = new HashSet<>();
	private volatile boolean _ready;
	/** Выключено, и хранить нечего. */
	private volatile boolean _absent;
	private volatile long _nextWork;
	private long _nextTidy;
	private long _warned;
	private boolean _registered;

	private PhantomCraftChain()
	{
		PhantomEscrow.voice(PhantomCraftChainStore.KIND, paid -> String.format(tr(paid.back() ? "По сделке «%s» вернулось %s аден." : "По сделке «%s» получено %s аден."), paid.subject(), paid.amount()));
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CRAFT_CHAIN && PhantomEscrow.supported();
	}

	/** Книгой заказов пользуются и пешки у живого мастера: у них свой ключ. */
	static boolean working()
	{
		return enabled() || PhantomPlayerCrafter.enabled();
	}

	// ---------- Тик ----------

	/** Раз в 10 с из {@code PhantomHunterManager.control}, и без охотников, и при выключенном ключе, пока есть что вернуть. */
	void control(List<Player> hunters, long now)
	{
		if (!PhantomEscrow.supported())
		{
			return;
		}
		PhantomPlayerCrafter.control(now);
		if (working())
		{
			_absent = false;
			if (!_registered)
			{
				_registered = true;
				PhantomCraftChainCommand.register();
			}
		}
		if (enabled())
		{
			if (!_recipes.equals(PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_RECIPES))
			{
				_recipes = PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_RECIPES;
				_offers = offers(_recipes);
			}
		}
		_people = List.copyOf(hunters);
		if (!_absent && (now >= _nextWork))
		{
			kick();
		}
	}

	private static Map<Integer, Offer> offers(String text)
	{
		final List<String> wrong = new ArrayList<>();
		final Map<Integer, Offer> offers = new LinkedHashMap<>();
		for (Plan plan : PhantomCraftChainModel.plans(text, wrong).values())
		{
			final RecipeList recipe = RecipeData.getInstance().getRecipeList(plan.recipe());
			final int mp = recipe == null ? -1 : mp(recipe);
			if ((recipe == null) || !recipe.isDwarvenRecipe() || (recipe.getSuccessRate() != 100) || (mp < 0) || (ItemData.getInstance().getTemplate(recipe.getItemId()) == null) || plan.variants().stream().anyMatch(id -> ItemData.getInstance().getTemplate(id) == null))
			{
				wrong.add(String.valueOf(plan.recipe()));
				continue;
			}
			offers.put(plan.recipe(), new Offer(plan, recipe, mp));
		}
		if (!wrong.isEmpty())
		{
			LOGGER.warning(PhantomCraftChain.class.getSimpleName() + ": HunterCraftChainRecipes: skipped " + wrong + ": needs a dwarven recipe with a 100% chance.");
		}
		LOGGER.info(PhantomCraftChain.class.getSimpleName() + ": " + offers.size() + " recipes to order: " + offers.values().stream().map(offer -> PhantomScarcity.name(offer.product())).toList() + ".");
		return offers;
	}

	/** @return сколько MP берёт рецепт; {@code -1} — просит ещё что-то */
	static int mp(RecipeList recipe)
	{
		int mp = 0;
		for (var use : recipe.getStatUse())
		{
			if (!"MP".equals(use.getType().name()))
			{
				return -1;
			}
			mp += use.getValue();
		}
		return mp;
	}

	/**
	 * Охотник в городе, до всех прилавков: сдать сырьё, сбегать за недостающим, заказать себе.
	 * @return ждёт, пока примут
	 */
	boolean visit(Player player, PhantomTemplate template, long now)
	{
		if (!working() || !_ready)
		{
			return false;
		}
		final int id = player.getObjectId();
		dress(player, template);
		if (!enabled())
		{
			return false;
		}
		final Long until = _visiting.get(id);
		if (until != null)
		{
			if (now < until)
			{
				return true;
			}
			_visiting.remove(id);
			return false;
		}
		if ((now < _rest.getOrDefault(id, 0L)) || !PhantomEscrow.ready() || !player.isInsideZone(ZoneId.PEACE) || player.isInCombat() || !PhantomEscrow.present(player))
		{
			return false;
		}
		_rest.put(id, now + VISIT_GAP);
		final Job job = useful(player, now) ? new Job(Task.GIVE, player, 0, 0) : wish(player, template);
		if (job == null)
		{
			return false;
		}
		_visiting.put(id, now + VISIT_MAX);
		_jobs.add(job);
		kick();
		return true;
	}

	/** Надеть сделанное на заказ: пустой слот сам не заполнится, подбор дропа сравнивает только с надетым. */
	private void dress(Player player, PhantomTemplate template)
	{
		final Integer item = _made.get(player.getObjectId());
		if ((item != null) && !player.isInCombat() && PhantomEscrow.present(player))
		{
			_made.remove(player.getObjectId());
			if (better(player, template, item) && PhantomHunterOutfit.equipBought(player, item))
			{
				LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " puts on the crafted " + PhantomScarcity.name(item) + ".");
			}
		}
	}

	/** @return место, для которого пешке делают вещь на заказ или уже сделали: покупать туда не нужно; {@code -1} — нет такого */
	static int promised(Player player)
	{
		if (!working())
		{
			return -1;
		}
		final PhantomCraftChain chain = getInstance();
		Integer made = chain._made.get(player.getObjectId());
		if ((made != null) && player.getInventory().getAllItemsByItemId(made).stream().allMatch(Item::isEquipped))
		{
			chain._made.remove(player.getObjectId(), made); // надел мимо dress() или вещи уже нет
			made = null;
		}
		final Integer product = made != null ? null : chain._ordered.get(player.getObjectId());
		if ((made == null) && (product == null))
		{
			return -1;
		}
		final Offer offer = made != null ? null : chain._offers.values().stream().filter(one -> one.product() == product).findFirst().orElse(null);
		final ItemTemplate item = ItemData.getInstance().getTemplate(made != null ? made : offer != null ? offer.plan.variant(armor(player), product) : product);
		return item == null ? -1 : BodyPart.getPaperdollIndex(item.getBodyPart());
	}

	/** Сделано на заказ и ещё не надето: не товар. */
	static boolean keeps(Player player, Item item)
	{
		final Integer made = working() ? getInstance()._made.get(player.getObjectId()) : null;
		return (made != null) && (made == item.getId());
	}

	/** Есть что сдать или на что сбегать. */
	private boolean useful(Player player, long now)
	{
		for (Order order : _orders)
		{
			if (order.carried())
			{
				continue;
			}
			for (int item : order.needs().keySet())
			{
				if ((order.missing(item) > 0) && ((stack(player, item) != null) || (errand(player, order, item, now) > 0)))
				{
					return true;
				}
			}
		}
		return false;
	}

	/** Сырьё в сумке, которое не жалко. */
	static Item stack(Player player, int item)
	{
		final Item stack = player.getInventory().getItemByItemId(item);
		return (stack == null) || (stack.getCount() <= 0) || stack.isEquipped() || (PhantomManager.getInstance().isPhantom(player) && !PhantomHunterOutfit.junk(player, stack)) ? null : stack;
	}

	/** @return сколько штук пешка докупит у здешнего торговца */
	private static long errand(Player player, Order order, int item, long now)
	{
		if (!PhantomManager.getInstance().isPhantom(player) || (order.customer() == player.getObjectId()) || !PhantomCraftChainModel.errands(order.created(), order.expires(), now))
		{
			return 0;
		}
		final long price = PhantomHunterOutfit.townGoods(player).getOrDefault(item, 0L);
		return (price <= 0) || (price > order.needs().get(item).top()) ? 0 : Math.min(order.missing(item), (PhantomHunterOutfit.spareAdena(player) / 2) / price);
	}

	/** Заказы у живых мастеров места на доске не занимают. */
	private static long ordinary(List<Order> orders)
	{
		return orders.stream().filter(order -> !order.carried()).count();
	}

	/** Пешке вещь лучше надетой, и заказ с распечаткой не дороже магазина больше чем на {@code HunterCraftChainOverpay}. */
	private Job wish(Player player, PhantomTemplate template)
	{
		if ((template == null) || (Rnd.get(100) >= ORDER_CHANCE) || (ordinary(_orders) >= MAX_ORDERS) || (own(player) != null) || _due.stream().anyMatch(due -> due.owner() == player.getObjectId())
			|| (_orders.stream().filter(order -> !order.carried() && (PhantomData.getInstance().getTemplate(order.name()) != null)).count() >= PAWN_ORDERS))
		{
			return null;
		}
		for (Offer offer : _offers.values())
		{
			final int variant = offer.plan.variant(armor(player), offer.product());
			final Bill bill = better(player, template, variant) ? bill(player, offer) : null;
			if (bill == null)
			{
				continue;
			}
			final long total = bill.total() + offer.plan.unseal();
			final long shop = HunterShopPrices.buyPrice(variant);
			if ((PhantomHunterOutfit.spareAdena(player) >= total) && PhantomCraftChainModel.worth(total, shop, PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_OVERPAY))
			{
				return new Job(Task.ORDER, player, offer.plan.recipe(), bill.total());
			}
		}
		return null;
	}

	/** Вид доспеха на груди: 0 тяжёлый, 1 лёгкий, 2 мантия. */
	private static int armor(Player player)
	{
		final Item chest = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_CHEST);
		return switch (chest == null ? "" : String.valueOf(chest.getItemType()).toUpperCase())
		{
			case "LIGHT" -> 1;
			case "MAGIC" -> 2;
			default -> PhantomHunterOutfit.caster(player) ? 2 : 0;
		};
	}

	/**
	 * Вещь лучше надетой, и пешка её наденет: она из набора самой пешки или того же вида, что надето. Корпус и штаны — только из своего набора: чужие разобьют комплект.
	 */
	static boolean better(Player player, PhantomTemplate template, int variant)
	{
		final ItemTemplate item = ItemData.getInstance().getTemplate(variant);
		final int slot = item == null ? -1 : BodyPart.getPaperdollIndex(item.getBodyPart());
		if ((template == null) || (slot < 0) || (item.getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)) || PhantomHunterOutfit.blockedSlot(player, slot))
		{
			return false;
		}
		final Item worn = player.getInventory().getPaperdollItem(slot);
		final boolean own = PhantomHunterOutfit.allowedGrades(player, template).stream().anyMatch(gear -> PhantomHunterOutfit.itemFor(gear, slot) == variant);
		if (worn == null)
		{
			return own || PhantomHunterOutfit.JEWELS.contains(item.getBodyPart());
		}
		final ItemTemplate old = worn.getTemplate();
		if ((worn.getEnchantLevel() > 3) || (old.getCrystalType().getLevel() > item.getCrystalType().getLevel()) || (old.getReferencePrice() >= item.getReferencePrice()))
		{
			return false;
		}
		return own || ((slot != Inventory.PAPERDOLL_CHEST) && (slot != Inventory.PAPERDOLL_LEGS) && (old.getItemType() == item.getItemType()) && (old.getBodyPart() == item.getBodyPart()) && (old.isMagicWeapon() == item.isMagicWeapon()));
	}

	/** Сколько будет стоить заказ: потолок цены — торговец, а чего он не продаёт — цена предмета с дефицитом. */
	private static Bill bill(Player player, Offer offer)
	{
		final Map<Integer, Long> town = PhantomHunterOutfit.townGoods(player);
		final Map<Integer, Need> needs = new LinkedHashMap<>();
		double scarcity = 0;
		for (var part : offer.recipe.getRecipes())
		{
			final int id = part.getItemId();
			final ItemTemplate item = ItemData.getInstance().getTemplate(id);
			if (item == null)
			{
				return null;
			}
			final long here = town.getOrDefault(id, 0L);
			final long known = PhantomScarcity.ceiling(id);
			final long shop = (here > 0) && (known > 0) ? Math.min(here, known) : Math.max(here, known);
			final double index = shop > 0 ? 0 : PhantomScarcity.index(id);
			scarcity = Math.max(scarcity, index);
			final long count = part.getQuantity();
			needs.merge(id, new Need(count, PhantomCraftChainModel.top(shop, item.getReferencePrice(), index)), (a, b) -> new Need(a.count() + b.count(), a.top()));
		}
		final long price = ItemData.getInstance().getTemplate(offer.product()).getReferencePrice();
		return new Bill(needs, Math.max(100, (price * PhantomHuntersConfig.HUNTER_CRAFT_FEE_PERCENT) / 100), scarcity);
	}

	// ---------- Окно живого ----------

	Map<Integer, Offer> offers()
	{
		return _offers;
	}

	List<Order> orders()
	{
		return _orders;
	}

	Bill bill(Player player, int recipe)
	{
		final Offer offer = _offers.get(recipe);
		return offer == null ? null : bill(player, offer);
	}

	/** @return почём такую готовую вещь, уже распечатанную под его вид доспеха, продают в этом городе; 0 — не продают */
	static long shop(Player player, Offer offer)
	{
		return PhantomHunterOutfit.townGoods(player).getOrDefault(offer.plan.variant(armor(player), offer.product()), 0L);
	}

	/** Вещей ждёт этого человека. */
	long waits(Player player)
	{
		return _due.stream().filter(due -> due.owner() == player.getObjectId()).count();
	}

	Order own(Player player)
	{
		return _orders.stream().filter(order -> order.customer() == player.getObjectId()).findFirst().orElse(null);
	}

	/** Что пешки заказали этому живому мастеру. */
	List<Order> taken(Player maker)
	{
		return _orders.stream().filter(order -> order.carried() && (order.maker() == maker.getObjectId())).toList();
	}

	/** Пешка договорилась с живым мастером: оформить ({@link PhantomPlayerCrafter#place}). */
	void carry(Player pawn)
	{
		_jobs.add(new Job(Task.CARRY, pawn, 0, 0));
		kick();
	}

	/** @return почему нельзя, или {@code null} — принято, ответ придёт в чат */
	String ask(Player player, String action, long id, long most)
	{
		final boolean mine = action.equals("make") || action.equals("refuse");
		if (!(mine ? PhantomPlayerCrafter.enabled() : enabled()) || !_ready || !PhantomEscrow.ready() || PhantomManager.getInstance().isPhantom(player) || !PhantomEscrow.present(player))
		{
			return tr("Заказы сейчас недоступны.");
		}
		if (!player.isInsideZone(ZoneId.PEACE))
		{
			return tr("Заказы принимают в городе.");
		}
		if (_jobs.stream().anyMatch(job -> job.player == player))
		{
			return tr("Прошлая просьба ещё выполняется.");
		}
		switch (action)
		{
			case "order" ->
			{
				if (own(player) != null)
				{
					return tr("У тебя уже есть заказ. Сначала дождись его или отмени.");
				}
				_jobs.add(new Job(Task.ORDER, player, id, most));
			}
			case "give" -> _jobs.add(new Job(Task.GIVE, player, id, 0));
			case "cancel" -> _jobs.add(new Job(Task.CANCEL, player, id, 0));
			case "make" -> _jobs.add(new Job(Task.MAKE, player, id, 0));
			case "refuse" -> _jobs.add(new Job(Task.REFUSE, player, id, 0));
			default ->
			{
				return null;
			}
		}
		kick();
		return null;
	}

	// ---------- Рабочий поток ----------

	/** В общей книге «ждёт» появились вещи каравана ({@link PhantomCaravan}): выдать, даже если заказы выключены. */
	void wake()
	{
		_absent = false;
		_nextWork = 0;
	}

	private void kick()
	{
		if (_working.compareAndSet(false, true))
		{
			ThreadPool.execute(() ->
			{
				try
				{
					// Касса одна на всех: проход наград, поручений и услуг в это время ждёт.
					synchronized (PhantomEscrow.DESK)
					{
						work(System.currentTimeMillis());
					}
				}
				finally
				{
					_working.set(false);
				}
				if (!_jobs.isEmpty())
				{
					kick();
				}
			});
		}
	}

	/** Один проход. База не ответила — сделанное записано, остальное доделает следующий проход: он читает базу заново. */
	void work(long now)
	{
		_nextWork = now + WORK_GAP;
		try
		{
			if (!_ready)
			{
				if (!working() && !PhantomCraftChainStore.exists())
				{
					_absent = true;
					refuse();
					return;
				}
				PhantomEscrow.create(PhantomCraftChainStore.TABLES);
				_ready = true;
			}
			PhantomCraftChainStore.mend(now);
			for (Job job = _jobs.poll(); job != null; job = _jobs.poll())
			{
				try
				{
					run(job, now);
				}
				finally
				{
					_visiting.remove(job.player.getObjectId());
				}
			}
			// После работы с заказами сделки читаем заново: появились новые.
			final Map<Integer, Deal> deals = PhantomCraftChainStore.mend(now);
			for (Order order : PhantomCraftChainStore.open())
			{
				step(order, deals.get((int) order.id()), now);
			}
			hand(now);
			PhantomEscrow.tell(PhantomEscrow.payOut(now));
			refresh();
			if (now >= _nextTidy)
			{
				_nextTidy = now + DAY;
				PhantomCraftChainStore.tidy(now);
				LOGGER.info(getClass().getSimpleName() + ": " + _orders.size() + " orders open, " + _due.size() + " items wait for their owners.");
			}
			if (!working() && _orders.isEmpty() && _due.isEmpty())
			{
				_absent = true;
			}
		}
		catch (SQLException | RuntimeException e)
		{
			if (now >= _warned)
			{
				_warned = now + 300000;
				PhantomEscrow.warn("craft orders", e);
			}
			refuse();
		}
	}

	private void refresh() throws SQLException
	{
		_orders = List.copyOf(PhantomCraftChainStore.open());
		_due = List.copyOf(PhantomCraftChainStore.waiting());
		final Map<Integer, Long> missing = new HashMap<>();
		for (Order order : _orders)
		{
			for (int item : order.needs().keySet())
			{
				if (order.missing(item) > 0)
				{
					missing.merge(item, order.missing(item), Long::sum);
				}
			}
		}
		_missing = enabled() ? Map.copyOf(missing) : Map.of();
		final Map<Integer, Integer> ordered = new HashMap<>();
		_due.stream().filter(due -> !due.back()).forEach(due -> ordered.put(due.owner(), due.item()));
		_orders.forEach(order -> ordered.put(order.customer(), order.product()));
		_ordered.keySet().retainAll(ordered.keySet());
		_ordered.putAll(ordered);
	}

	private void refuse()
	{
		for (Job job = _jobs.poll(); job != null; job = _jobs.poll())
		{
			_visiting.remove(job.player.getObjectId());
			say(job.player, tr("Не получилось: база сейчас не отвечает. Адена и вещи на месте, попробуй позже."));
		}
	}

	private void run(Job job, long now) throws SQLException
	{
		if (!(job.task.compareTo(Task.CARRY) >= 0 ? PhantomPlayerCrafter.enabled() : enabled()) || !PhantomEscrow.present(job.player))
		{
			return;
		}
		switch (job.task)
		{
			case CARRY -> PhantomPlayerCrafter.place(job.player, now);
			case MAKE -> PhantomPlayerCrafter.make(job.player, job.id, now);
			case REFUSE -> PhantomPlayerCrafter.refuse(job.player, job.id, now);
			case ORDER -> place(job.player, (int) job.id, job.most, now);
			case GIVE -> give(job.player, job.id, now);
			case CANCEL ->
			{
				for (Order order : PhantomCraftChainStore.open())
				{
					if ((order.id() == job.id) && (order.customer() == job.player.getObjectId()))
					{
						giveBack(order, now);
						say(job.player, tr("Заказ отменён. Сырьё и остаток аванса возвращаются."));
						LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + " is cancelled by " + order.name() + ".");
					}
				}
			}
		}
	}

	static void giveBack(Order order, long now) throws SQLException
	{
		final Deal deal = PhantomCraftChainStore.mend(now).get((int) order.id());
		PhantomCraftChainStore.back(deal == null ? 0 : deal.id(), order.id(), now);
	}

	// ---------- Заказ ----------

	private void place(Player player, int recipe, long most, long now) throws SQLException
	{
		final List<Order> orders = PhantomCraftChainStore.open();
		final Offer offer = _offers.get(recipe);
		final Bill bill = offer == null ? null : bill(player, offer);
		if ((bill == null) || (ordinary(orders) >= MAX_ORDERS) || orders.stream().anyMatch(order -> order.customer() == player.getObjectId()))
		{
			say(player, tr("Сейчас заказать нельзя: у мастеров хватает работы."));
			return;
		}
		final long total = bill.total();
		if (total > most)
		{
			say(player, tr("Цены сменились. Открой .craft и посмотри заново."));
			return;
		}
		if (total > player.getAdena())
		{
			say(player, tr("Столько аден у тебя нет."));
			return;
		}
		final Player maker = maker(player, offer.recipe, bill.scarcity, orders, 0);
		if (maker == null)
		{
			say(player, tr(bill.scarcity > 0 ? "Мастера не берутся: сырьё в дефиците." : "Свободного мастера сейчас нет, загляни позже."));
			LOGGER.info(getClass().getSimpleName() + ": nobody takes the order of " + player.getName() + " for " + PhantomScarcity.name(offer.product()) + ", scarcity " + Math.round(bill.scarcity * 100) + "%.");
			return;
		}
		final long expires = now + PhantomCraftChainModel.term(PhantomHuntersConfig.HUNTER_CRAFT_CHAIN_HOURS, bill.scarcity);
		final String name = PhantomScarcity.name(offer.product());
		final long id = PhantomCraftChainStore.create(player, recipe, offer.product(), offer.recipe.getCount(), bill.needs, bill.fee, expires, now);
		PhantomEscrow.hold(player, total, PhantomCraftChainStore.KIND, (int) id, name.length() > 45 ? name.substring(0, 45) : name, expires + PhantomCraftChainStore.DEAL_RESERVE, now);
		if (!PhantomCraftChainStore.mend(now).containsKey((int) id))
		{
			say(player, tr("Заказ не оформлен. Проверь адену и попробуй ещё раз."));
			return;
		}
		_ordered.put(player.getObjectId(), offer.product());
		PhantomCraftChainStore.assign(id, maker, now);
		LOGGER.info(getClass().getSimpleName() + ": order " + id + ": " + player.getName() + " orders " + name + " from " + maker.getName() + ", " + total + " adena held, " + ((expires - now) / 3600000) + " h.");
		if (PhantomManager.getInstance().isPhantom(player))
		{
			PhantomChat.getInstance().hunterShout(player, PhantomSpeech.format(ORDER_LINES[Rnd.get(ORDER_LINES.length)], name));
		}
		else
		{
			say(player, String.format(tr("Заказ принят, мастер — %s. Отложено %s аден. Сырьё можно сдать самому: .craft"), maker.getName(), total));
		}
	}

	/**
	 * Кто возьмётся: ремесленники с нужным мастерством, не заваленные работой и не испуганные дефицитом. Кому из них верят больше, тот и первый.
	 * @param besides кроме этого
	 */
	private Player maker(Player customer, RecipeList recipe, double scarcity, List<Order> orders, int besides)
	{
		final List<Player> makers = new ArrayList<>();
		for (Player hunter : _people)
		{
			final int id = hunter.getObjectId();
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
			if ((template != null) && (hunter != customer) && (id != besides) && skilled(hunter, recipe) && PhantomEscrow.present(hunter)
				&& PhantomCraftChainModel.takes((int) orders.stream().filter(order -> order.maker() == id).count(), scarcity, template.isCautious(), template.isReckless()))
			{
				makers.add(hunter);
			}
		}
		Collections.shuffle(makers);
		final List<Player> best = customer == null ? makers : PhantomRepute.choose(customer, makers, Kind.CRAFT);
		return best.isEmpty() ? null : best.get(0);
	}

	private static boolean skilled(Player player, RecipeList recipe)
	{
		return PhantomCraft.isCrafter(player) && (PhantomCraft.createItemLevel(player) >= recipe.getLevel());
	}

	// ---------- Сырьё ----------

	/** Принять сырьё, потом пешка докупает недостающее. */
	private void give(Player player, long only, long now) throws SQLException
	{
		boolean any = false;
		for (Order order : PhantomCraftChainStore.open())
		{
			if (!order.open() || order.carried() || ((only != 0) && (order.id() != only)) || (now >= order.expires()))
			{
				continue;
			}
			for (Map.Entry<Integer, Need> need : order.needs().entrySet())
			{
				final int item = need.getKey();
				final Item stack = order.missing(item) > 0 ? stack(player, item) : null;
				long left = order.missing(item);
				if (stack != null)
				{
					final long count = Math.min(left, stack.getCount());
					final long price = order.customer() == player.getObjectId() ? 0 : count * PhantomCraftChainModel.offer(need.getValue().top(), order.created(), order.expires(), now);
					if (!PhantomCraftChainStore.supply(player, order, stack, count, price, now))
					{
						break; // сумка занята или исход неизвестен: дальше не трогаем
					}
					any = true;
					left -= count;
					LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + ": " + player.getName() + " brings " + PhantomScarcity.name(item) + " x" + count + " for " + price + " adena.");
					say(player, String.format(tr("Сдано: %s x%s, %s аден."), PhantomScarcity.name(item), count, price));
				}
				final long bought = left > 0 ? Math.min(left, errand(player, order, item, now)) : 0;
				if (bought > 0)
				{
					final long cost = bought * PhantomHunterOutfit.townGoods(player).get(item);
					if (!PhantomCraftChainStore.buy(player, order, item, bought, cost, bought * need.getValue().top(), now))
					{
						break;
					}
					any = true;
					LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + ": " + player.getName() + " buys " + PhantomScarcity.name(item) + " x" + bought + " from a merchant for " + cost + " adena.");
				}
			}
		}
		if (!any)
		{
			say(player, tr("Сдавать нечего: нужного сырья в сумке нет."));
		}
	}

	// ---------- Ход заказа ----------

	private void step(Order order, Deal deal, long now) throws SQLException
	{
		if (!order.open())
		{
			return;
		}
		if (order.carried())
		{
			PhantomPlayerCrafter.step(order, deal, now);
			return;
		}
		final Player customer = World.getPlayer(order.customer());
		if (!enabled() || (deal == null))
		{
			PhantomCraftChainStore.back(deal == null ? 0 : deal.id(), order.id(), now);
			LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + " is closed, " + (deal == null ? "its deal is gone" : "orders are off") + ": everything goes back.");
			return;
		}
		if (order.unpaid() > 0)
		{
			PhantomCraftChainStore.pay(deal.id(), order.id(), now);
		}
		final RecipeList recipe = RecipeData.getInstance().getRecipeList(order.recipe());
		final boolean full = order.full();
		final Player maker = order.maker() == 0 ? null : World.getPlayer(order.maker());
		final Step step = PhantomCraftChainModel.step(full, order.expires(), now);
		if (step == Step.RETURN)
		{
			PhantomCraftChainStore.back(deal.id(), order.id(), now);
			if (full)
			{
				report(order, Outcome.FAILED, 0, 0);
			}
			LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + " of " + order.name() + " has expired, " + (full ? "the crafter never came" : "materials are missing") + ": everything goes back.");
			say(customer, tr("Срок заказа вышел. Сырьё и остаток аванса возвращаются."));
			return;
		}
		if ((step == Step.CRAFT) && (recipe != null) && able(maker, recipe))
		{
			craft(order, deal, maker, recipe, now);
			return;
		}
		if (order.maker() == 0)
		{
			hire(order, recipe, customer, now);
		}
		else if ((step == Step.CRAFT) && (now >= (Math.max(order.taken(), order.last()) + PhantomCraftChainModel.MAKER_WAIT)))
		{
			LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + ": " + order.makerName() + " does not come, looking for another crafter.");
			hire(order, recipe, customer, now);
			report(order, Outcome.FAILED, 0, 0);
		}
	}

	private void hire(Order order, RecipeList recipe, Player customer, long now) throws SQLException
	{
		double scarcity = 0;
		for (int item : order.needs().keySet())
		{
			scarcity = Math.max(scarcity, order.missing(item) > 0 ? PhantomScarcity.index(item) : 0);
		}
		final Player next = recipe == null ? null : maker(customer, recipe, scarcity, PhantomCraftChainStore.open(), order.maker());
		if ((next != null) || (order.maker() != 0))
		{
			PhantomCraftChainStore.assign(order.id(), next, now);
			LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + (next == null ? " waits for a crafter." : " goes to " + next.getName() + "."));
		}
	}

	private static boolean able(Player maker, RecipeList recipe)
	{
		return PhantomEscrow.present(maker) && skilled(maker, recipe) && !maker.isDead() && !maker.isInCombat() && maker.isInsideZone(ZoneId.PEACE) && (maker.getCurrentMp() >= mp(recipe));
	}

	private void craft(Order order, Deal deal, Player maker, RecipeList recipe, long now) throws SQLException
	{
		if (!PhantomCraftChainStore.make(deal.id(), order.id(), maker, now))
		{
			return;
		}
		maker.setCurrentMp(Math.max(0, maker.getCurrentMp() - mp(recipe)));
		final String name = PhantomScarcity.name(order.product());
		LOGGER.info(getClass().getSimpleName() + ": order " + order.id() + ": " + maker.getName() + " makes " + name + " for " + order.name() + ", fee " + order.fee() + ".");
		report(order, now <= order.expires() ? Outcome.DONE : Outcome.LATE, order.fee(), order.fee());
		PhantomNews.post("craft", PhantomSpeech.format("Мастер %s сделал на заказ %s для %s", maker.getName(), name, order.name()), maker.getName(), maker);
	}

	/** Только после расчёта или смены мастера. Присутствие в игре требуется для выдачи, но не для оценки. */
	static boolean report(Order order, Outcome outcome, long paid, long usual)
	{
		if (!PhantomRepute.enabled() || (order.maker() == 0))
		{
			return false;
		}
		try
		{
			final Map<Integer, String> accounts = PhantomCraftChainStore.accounts(order);
			return PhantomRepute.ordered(order.maker(), order.makerName(), accounts.get(order.maker()), order.name(), accounts.get(order.customer()), outcome, paid, usual);
		}
		catch (SQLException e)
		{
			PhantomEscrow.warn("craft reputation", e);
			return false;
		}
	}

	// ---------- Выдача ----------

	private void hand(long now) throws SQLException
	{
		if (!PhantomEscrow.ready())
		{
			return;
		}
		final Set<Integer> busy = new HashSet<>();
		for (Due due : PhantomCraftChainStore.waiting())
		{
			final Player player = World.getPlayer(due.owner());
			final ItemTemplate item = ItemData.getInstance().getTemplate(due.item());
			if (!PhantomEscrow.present(player) || busy.contains(due.owner()) || (item == null))
			{
				continue;
			}
			final Offer offer = due.back() || !PhantomManager.getInstance().isPhantom(player) ? null : _offers.values().stream().filter(one -> (one.product() == due.item()) && !one.plan.variants().isEmpty()).findFirst().orElse(null);
			final long unseal = offer == null ? 0 : offer.plan.unseal();
			final int gift = offer == null ? due.item() : offer.plan.variant(armor(player), due.item());
			final long count = item.isStackable() ? due.rest() : 1;
			if (PhantomCraftChainStore.give(player, due, count, gift, player.getInventory().getAdenaInstance(), unseal, now))
			{
				_told.remove(due.id());
				if (!due.back() && PhantomManager.getInstance().isPhantom(player))
				{
					_made.put(due.owner(), gift);
				}
				LOGGER.info(getClass().getSimpleName() + (due.job() < 0 ? ": caravan lot " + -due.job() : ": order " + due.job()) + ": " + player.getName() + (due.back() ? " gets back " : " gets ") + PhantomScarcity.name(gift) + (count > 1 ? " x" + count : "") + (unseal > 0 ? ", unsealed for " + unseal + " adena" : "") + ".");
				say(player, String.format(tr(due.job() < 0 ? "Груз каравана, твоя часть: %s x%s." : due.back() ? "Вернулось по заказу: %s x%s." : "Заказ готов, в сумке: %s x%s."), PhantomScarcity.name(gift), count));
			}
			else
			{
				busy.add(due.owner());
				if (_told.add(due.id()))
				{
					say(player, tr(due.job() < 0 ? "Груз каравана ждёт тебя: освободи место и вес в сумке." : "Вещи по заказу ждут тебя: освободи место и вес в сумке."));
				}
			}
		}
	}

	private static void say(Player player, String text)
	{
		if ((player != null) && !PhantomManager.getInstance().isPhantom(player))
		{
			player.sendMessage(text);
		}
	}

	// ---------- Для других ----------

	/** Чего не хватает по открытым заказам: вещь → сколько. */
	static Map<Integer, Long> missing()
	{
		return enabled() ? getInstance()._missing : Map.of();
	}

	/** @return почём сейчас берут штуку; никому не нужно — 0 */
	static long offer(int item, long now)
	{
		long best = 0;
		for (Order order : enabled() ? getInstance()._orders : List.<Order> of())
		{
			if (order.missing(item) > 0)
			{
				best = Math.max(best, PhantomCraftChainModel.offer(order.needs().get(item).top(), order.created(), order.expires(), now));
			}
		}
		return best;
	}

	/** Для мозгов: что у охотника за дела с заказами ({@code "craft":{"role":…,"item":…,"with":…},}); нет дел — ничего. */
	void json(StringBuilder sb, Player hunter)
	{
		if (!working() || (hunter == null))
		{
			return;
		}
		for (Order order : _orders)
		{
			final boolean maker = order.maker() == hunter.getObjectId();
			if (maker || (order.customer() == hunter.getObjectId()))
			{
				sb.append("\"craft\":{");
				FakePlayerBrain.field(sb, "role", maker ? "maker" : "customer").append(',');
				FakePlayerBrain.field(sb, "item", PhantomScarcity.name(order.product())).append(',');
				FakePlayerBrain.field(sb, "with", maker ? order.name() : order.makerName()).append("},");
				return;
			}
		}
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = CRAFTCHAIN}: на трёх пешках мира — заказ, поставка, изготовление, выдача, повтор, второй заказ с отменой и возвратом.
	 * Сырьё для сдачи создаёт сама, готовая вещь и адена остаются пешкам: только на копии базы.
	 */
	void selfTest(List<Player> hunters)
	{
		final Offer offer = _offers.isEmpty() ? null : _offers.values().iterator().next();
		final List<Player> team = new ArrayList<>(hunters);
		team.removeIf(player -> !PhantomEscrow.present(player) || (own(player) != null));
		final Player customer = team.stream().filter(player -> (offer != null) && (player.getAdena() > ((bill(player, offer).total() * 2) + 1000))).findFirst().orElse(null);
		final Player supplier = team.stream().filter(player -> (player != customer) && !player.isInCombat() && !player.isMoving()).findFirst().orElse(null);
		final Player maker = team.stream().filter(player -> (player != customer) && (player != supplier)).findFirst().orElse(null);
		if (!enabled() || !_ready || !PhantomEscrow.ready() || (customer == null) || (supplier == null) || (maker == null))
		{
			LOGGER.warning(getClass().getSimpleName() + ": SelfTest CRAFTCHAIN: needs HunterCraftChain, a recipe, the database and 3 hunters, one with adena for two orders.");
			return;
		}
		ThreadPool.execute(() ->
		{
			while (!_working.compareAndSet(false, true))
			{
				Thread.onSpinWait();
			}
			try
			{
				synchronized (PhantomEscrow.DESK)
				{
					deskTest(customer, supplier, maker, offer);
				}
			}
			finally
			{
				_working.set(false);
			}
		});
	}

	private void deskTest(Player customer, Player supplier, Player maker, Offer offer)
	{
		try
		{
			final long now = System.currentTimeMillis();
			final Bill bill = bill(customer, offer);
			final int item = offer.product();
			final long before = count(customer, item);
			final long purse = customer.getAdena();
			final Order first = test(customer, offer, bill, now);
			boolean supplied = first != null;
			for (Map.Entry<Integer, Need> need : supplied ? first.needs().entrySet() : Set.<Map.Entry<Integer, Need>> of())
			{
				supplied &= bring(supplier, first, need.getKey(), need.getValue().count(), need.getValue().top(), now);
			}
			final Deal deal = supplied ? PhantomCraftChainStore.mend(now).get((int) first.id()) : null;
			final boolean made = (deal != null) && PhantomCraftChainStore.make(deal.id(), first.id(), maker, now);
			final boolean again = made && PhantomCraftChainStore.make(deal.id(), first.id(), maker, now);
			boolean given = made;
			for (Due due : PhantomCraftChainStore.waiting())
			{
				given &= (due.job() != first.id()) || PhantomCraftChainStore.give(customer, due, 1, item, null, 0, now);
			}
			given &= count(customer, item) == (before + offer.recipe.getCount());
			// Второй заказ: одна поставка и отмена. Сырьё должно вернуться заказчику, адена — разойтись без остатка.
			final Order second = made ? test(customer, offer, bill, now) : null;
			boolean back = second != null;
			if (back)
			{
				final Map.Entry<Integer, Need> need = second.needs().entrySet().iterator().next();
				back = bring(supplier, second, need.getKey(), 1, need.getValue().top(), now);
				final long had = count(customer, need.getKey());
				PhantomCraftChainStore.back(PhantomCraftChainStore.mend(now).get((int) second.id()).id(), second.id(), now);
				for (Due due : PhantomCraftChainStore.waiting())
				{
					back &= (due.job() != second.id()) || PhantomCraftChainStore.give(customer, due, due.rest(), due.item(), null, 0, now);
				}
				back &= count(customer, need.getKey()) == (had + 1);
			}
			PhantomEscrow.payOut(now);
			final int open = (int) PhantomCraftChainStore.open().stream().filter(order -> ((first != null) && (order.id() == first.id())) || ((second != null) && (order.id() == second.id()))).count();
			final int wrong = PhantomEscrow.audit(now);
			final boolean ok = supplied && made && !again && given && back && (open == 0) && (wrong == 0);
			LOGGER.info(getClass().getSimpleName() + ": SelfTest CRAFTCHAIN: " + (ok ? "OK" : "WRONG") + ": supplied " + supplied + ", made " + made + ", made twice " + again + ", given " + given + ", cancelled and returned " + back + ", open " + open + ", wrong " + wrong + ", the customer paid " + (purse - customer.getAdena()) + " adena.");
		}
		catch (SQLException | RuntimeException e)
		{
			PhantomEscrow.warn("SelfTest CRAFTCHAIN: WRONG", e);
		}
	}

	private static Order test(Player customer, Offer offer, Bill bill, long now) throws SQLException
	{
		final long id = PhantomCraftChainStore.create(customer, offer.plan.recipe(), offer.product(), offer.recipe.getCount(), bill.needs, bill.fee, now + DAY, now);
		PhantomEscrow.hold(customer, bill.total(), PhantomCraftChainStore.KIND, (int) id, "self test", now + (2 * DAY), now);
		return PhantomCraftChainStore.mend(now).containsKey((int) id) ? PhantomCraftChainStore.open().stream().filter(order -> order.id() == id).findFirst().orElse(null) : null;
	}

	private static boolean bring(Player supplier, Order order, int item, long count, long price, long now)
	{
		PhantomCompat.addItem(supplier, org.l2jmobius.gameserver.entity.item.enums.ItemProcessType.REWARD, item, count, supplier);
		final Item stack = supplier.getInventory().getItemByItemId(item);
		return (stack != null) && PhantomCraftChainStore.supply(supplier, order, stack, count, count * price, now);
	}

	private static long count(Player player, int item)
	{
		return player.getInventory().getInventoryItemCount(item, -1);
	}

	public static PhantomCraftChain getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomCraftChain INSTANCE = new PhantomCraftChain();
	}
}
