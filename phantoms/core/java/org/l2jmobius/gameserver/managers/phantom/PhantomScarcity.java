package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.recipe.RecipeList;
import org.l2jmobius.gameserver.entity.spawns.Spawn;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomScarcityModel.Good;
import org.l2jmobius.gameserver.network.holders.TradeItem;

/**
 * L2Hub: дефицит сырья (docs/PHANTOMS.md, раздел 4.204; ключ {@code HunterScarcity}, по умолчанию выключен). Расчёт — {@link PhantomScarcityModel}.
 * <ul>
 * <li>Запас — сумки и склады пешек, их лавки в сумках и лежат. Добыча — что прибавилось в сумках за вычетом перепроданного. Спрос — недостающее по заказам ({@link PhantomCraftChain}) и лавки скупки, живые тоже.</li>
 * <li>Что продаёт торговец или GM-шоп, в дефиците не бывает: их цена — потолок.</li>
 * <li>На нехватку отвечают добытчики (спот, где это падает), торговцы (цена, скупка) и мастера (берут ли заказ, срок).</li>
 * </ul>
 * Обход — в своём потоке, по {@value #PORTION} человек за проход. Добытчики работают и по заказам с одним {@code HunterCraftChain}: спрос есть спрос, дефицит для этого не нужен.
 */
final class PhantomScarcity
{
	private static final Logger LOGGER = Logger.getLogger(PhantomScarcity.class.getName());
	private static final Path FILE = Paths.get("./log/L2HubGoods.txt");

	private static final int PORTION = 50;
	private static final long GAP = 20000;
	/** Полный круг не чаще: иначе в маленьком мире добыча считалась бы по секундам. */
	private static final long ROUND = 10 * 60000L;
	private static final long SHOPS_TTL = 60 * 60000L;
	/** Вещь со склада в дело идёт не сразу. */
	private static final double WAREHOUSE = 0.5;
	/** Меньше стольких штук с моба — не добыча. */
	private static final double MIN_YIELD = 0.005;
	/** С таким шансом вернувшийся из города бросает прежний спот ради заказа. */
	private static final int SWITCH_CHANCE = 35;
	/** Запас на случай, если лавка пропала вместе с охотником: обычно место освобождает её закрытие. */
	private static final long BUYER_TIME = 2 * 3600000L;
	private static final int SPOIL = 254;

	/** Где добывать: штук с моба без спойла и со спойлом. */
	private record Source(HuntSpot spot, double drop, double spoil)
	{
	}

	/** Кто скупает и до какого времени место его. */
	private record Buyer(int player, long until)
	{
	}

	private static final PhantomScarcityModel MODEL = new PhantomScarcityModel();
	private static final AtomicBoolean WORKING = new AtomicBoolean();
	private static volatile long _next;

	/** Сырьё: всё, что входит в рецепты. */
	private static volatile Set<Integer> _raw = Set.of();
	private static volatile Map<Integer, List<Source>> _sources = Map.of();
	private static volatile Map<HuntSpot, Double> _income = Map.of();
	/** Самая низкая цена торговца; собирается по городам, где бывают охотники. */
	private static final Map<Integer, Long> SHOPS = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> SHOPS_AT = new ConcurrentHashMap<>();
	private static volatile Map<Integer, Double> _wanted = Map.of();
	/** Кто уже скупает это сырьё: открытые лавки охотников. */
	private static final Map<Integer, Buyer> BUYERS = new ConcurrentHashMap<>();
	/** Перепродано с начала круга. */
	private static final Map<Integer, Long> TRADED = new ConcurrentHashMap<>();
	private static volatile int _world;

	// Круг подсчёта — только рабочий поток.
	private static final Deque<Player> QUEUE = new ArrayDeque<>();
	private static final Map<Integer, Long> STOCK = new HashMap<>();
	private static final Map<Integer, Long> GAINED = new HashMap<>();
	private static final Map<Integer, Map<Integer, Long>> BAGS = new HashMap<>();
	private static Set<Integer> _seen = new HashSet<>();
	private static long _roundAt;
	private static boolean _loaded;

	private PhantomScarcity()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_SCARCITY && PhantomEscrow.supported();
	}

	/** Добытчики нужны и заказам, и дефициту. */
	private static boolean active()
	{
		return enabled() || PhantomCraftChain.enabled();
	}

	/** Раз в 10 с из {@code PhantomHunterManager.control}. */
	static void control(List<Player> hunters, long now)
	{
		if (!active())
		{
			_wanted = Map.of();
			return;
		}
		_world = hunters.size();
		if ((now < _next) || !WORKING.compareAndSet(false, true))
		{
			return;
		}
		_next = now + GAP;
		final List<Player> people = List.copyOf(hunters);
		ThreadPool.execute(() ->
		{
			try
			{
				work(people, now);
			}
			catch (RuntimeException e)
			{
				LOGGER.log(Level.WARNING, PhantomScarcity.class.getSimpleName() + ": the count is skipped.", e);
			}
			finally
			{
				WORKING.set(false);
			}
		});
	}

	// ---------- Подсчёт (рабочий поток) ----------

	private static void work(List<Player> people, long now)
	{
		if (!_loaded)
		{
			prepare();
			_loaded = true;
		}
		if (enabled())
		{
			if (QUEUE.isEmpty() && (now >= (_roundAt + ROUND)))
			{
				finish(now);
				begin(people, now);
			}
			for (int i = 0; (i < PORTION) && !QUEUE.isEmpty(); i++)
			{
				count(QUEUE.poll(), now);
			}
		}
		else if (!people.isEmpty())
		{
			// Без дефицита от мира нужны только цены торговцев.
			for (int i = 0; i < 10; i++)
			{
				shops(people.get(Rnd.get(people.size())), now);
			}
		}
		want();
	}

	private static void begin(List<Player> people, long now)
	{
		_roundAt = now;
		STOCK.clear();
		GAINED.clear();
		_seen = new HashSet<>();
		final List<Player> order = new ArrayList<>(people);
		Collections.shuffle(order);
		QUEUE.addAll(order);
	}

	private static void count(Player player, long now)
	{
		if (!player.isOnline())
		{
			return;
		}
		shops(player, now);
		final Map<Integer, Long> bag = new HashMap<>();
		for (Item item : player.getInventory().getItems())
		{
			if (_raw.contains(item.getId()))
			{
				bag.merge(item.getId(), (long) item.getCount(), Long::sum);
			}
		}
		final Map<Integer, Long> before = BAGS.put(player.getObjectId(), bag);
		_seen.add(player.getObjectId());
		bag.forEach((id, count) ->
		{
			STOCK.merge(id, count, Long::sum);
			final long more = before == null ? 0 : count - before.getOrDefault(id, 0L);
			if (more > 0)
			{
				GAINED.merge(id, more, Long::sum);
			}
		});
		for (Item item : player.getWarehouse().getItems())
		{
			if (_raw.contains(item.getId()))
			{
				STOCK.merge(item.getId(), Math.round(item.getCount() * WAREHOUSE), Long::sum);
			}
		}
	}

	/** Круг закончен: пересчитать дефицит. */
	private static void finish(long now)
	{
		if (_seen.isEmpty())
		{
			return;
		}
		BAGS.keySet().retainAll(_seen);
		final double hours = Math.max(1, now - _roundAt) / 3600000.0;
		final Map<Integer, Long> demand = demand();
		final Set<Integer> items = new HashSet<>(demand.keySet());
		MODEL.goods().forEach(good -> items.add(good.item));
		final Map<Integer, Long> traded = new HashMap<>();
		for (int id : List.copyOf(TRADED.keySet()))
		{
			traded.put(id, TRADED.remove(id));
		}
		int scarce = 0;
		for (int id : items)
		{
			if (MODEL.measure(id, ceiling(id) > 0, STOCK.getOrDefault(id, 0L), GAINED.getOrDefault(id, 0L), traded.getOrDefault(id, 0L), hours, demand.getOrDefault(id, 0L), now))
			{
				final Good good = MODEL.good(id);
				LOGGER.info(PhantomScarcity.class.getSimpleName() + ": " + name(id) + (good.scarce ? " is scarce" : " is no longer scarce") + ": needed " + good.demand + ", in stock " + good.stock + ", mined " + Math.round(good.mined) + " an hour, index " + String.format(Locale.ROOT, "%.2f", good.index) + ".");
			}
			scarce += MODEL.index(id) > 0 ? 1 : 0;
		}
		MODEL.forget();
		LOGGER.info(PhantomScarcity.class.getSimpleName() + ": counted " + _seen.size() + " hunters, " + STOCK.size() + " materials, " + items.size() + " in demand, " + scarce + " scarce, " + MODEL.diggers() + " digging.");
		save();
	}

	private static Map<Integer, Long> demand()
	{
		final Map<Integer, Long> demand = new HashMap<>(PhantomCraftChain.missing());
		PhantomRequests.missing().forEach((id, count) ->
		{
			if (_raw.contains(id))
			{
				demand.merge(id, count, Long::sum);
			}
		});
		for (Player player : World.getPlayers())
		{
			if (player.getPrivateStoreType() == PrivateStoreType.BUY)
			{
				for (TradeItem line : player.getBuyList().getItems())
				{
					// Скупка под заказ уже учтена самим заказом. Чужая лавка с тем же сырьём — спрос сверх него.
					final int id = line.getItem().getId();
					final Buyer buyer = BUYERS.get(id);
					if (_raw.contains(id) && ((buyer == null) || (buyer.player != player.getObjectId())))
					{
						demand.merge(id, (long) line.getCount(), Long::sum);
					}
				}
			}
		}
		return demand;
	}

	private static void shops(Player player, long now)
	{
		final Map<Integer, Long> goods = PhantomHunterOutfit.townGoods(player);
		// Список города — один и тот же объект, пока его не пересобрали.
		if (now < SHOPS_AT.getOrDefault(System.identityHashCode(goods), 0L))
		{
			return;
		}
		if (SHOPS_AT.values().stream().allMatch(until -> until <= now))
		{
			SHOPS_AT.clear();
		}
		SHOPS_AT.put(System.identityHashCode(goods), now + SHOPS_TTL);
		goods.forEach((id, price) ->
		{
			if (_raw.contains(id) && (price > 0))
			{
				SHOPS.merge(id, price, Math::min);
			}
		});
	}

	/** Что добывать: недостающее по заказам и всё дефицитное, у чего есть спрос. */
	private static void want()
	{
		final Map<Integer, Double> wanted = new HashMap<>();
		// Мелочь по заказам — по одному добытчику: остальное подвезут из магазина.
		PhantomCraftChain.missing().forEach((id, count) -> wanted.put(id, ceiling(id) > 0 ? 0.05 : 0.3));
		if (enabled())
		{
			for (Good good : MODEL.goods())
			{
				if (good.scarce && (good.demand > 0))
				{
					wanted.merge(good.item, good.index, Math::max);
				}
			}
		}
		wanted.keySet().retainAll(_sources.keySet());
		MODEL.wanted(wanted);
		_wanted = Map.copyOf(wanted);
	}

	// ---------- Источники ----------

	private static void prepare()
	{
		final Set<Integer> raw = new HashSet<>();
		for (int recipeItem : RecipeData.getInstance().getAllItemIds())
		{
			final RecipeList recipe = RecipeData.getInstance().getRecipeByItemId(recipeItem);
			if (recipe != null)
			{
				for (var part : recipe.getRecipes())
				{
					raw.add(part.getItemId());
				}
			}
		}
		raw.remove(57);
		_raw = Set.copyOf(raw);
		read();

		// Спавны по клеткам: иначе каждый спот смотрел бы все точки мира.
		final int cell = 2000;
		final Map<Long, List<Spawn>> grid = new HashMap<>();
		SpawnTable.getInstance().getSpawnTable().values().forEach(spawns ->
		{
			for (Spawn spawn : List.copyOf(spawns))
			{
				if ((spawn.getTemplate() != null) && (spawn.getX() != 0))
				{
					grid.computeIfAbsent(cell(Math.floorDiv(spawn.getX(), cell), Math.floorDiv(spawn.getY(), cell)), key -> new ArrayList<>()).add(spawn);
				}
			}
		});
		final Map<Integer, Map<Integer, double[]>> loot = new HashMap<>();
		final Map<Integer, List<Source>> sources = new HashMap<>();
		final Map<HuntSpot, Double> income = new HashMap<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			final int radius = Math.max(600, spot.radius);
			final Map<Integer, double[]> sum = new HashMap<>();
			int mobs = 0;
			for (int cx = Math.floorDiv(spot.entry.getX() - radius, cell); cx <= Math.floorDiv(spot.entry.getX() + radius, cell); cx++)
			{
				for (int cy = Math.floorDiv(spot.entry.getY() - radius, cell); cy <= Math.floorDiv(spot.entry.getY() + radius, cell); cy++)
				{
					for (Spawn spawn : grid.getOrDefault(cell(cx, cy), List.of()))
					{
						final NpcTemplate npc = spawn.getTemplate();
						if ((Math.hypot(spawn.getX() - spot.entry.getX(), spawn.getY() - spot.entry.getY()) > radius) || (Math.abs(spawn.getZ() - spot.entry.getZ()) > 700) || (npc.getLevel() < spot.min) || (npc.getLevel() > spot.max))
						{
							continue;
						}
						mobs++;
						loot.computeIfAbsent(npc.getId(), id -> loot(npc)).forEach((id, count) ->
						{
							final double[] all = sum.computeIfAbsent(id, key -> new double[2]);
							all[0] += count[0];
							all[1] += count[1];
						});
					}
				}
			}
			double worth = 0;
			for (Map.Entry<Integer, double[]> entry : sum.entrySet())
			{
				final double drop = entry.getValue()[0] / mobs;
				final double spoil = entry.getValue()[1] / mobs;
				final ItemTemplate item = ItemData.getInstance().getTemplate(entry.getKey());
				worth += item == null ? 0 : drop * item.getReferencePrice() * (entry.getKey() == 57 ? 1 : 0.5);
				if (raw.contains(entry.getKey()) && ((drop + spoil) >= MIN_YIELD))
				{
					sources.computeIfAbsent(entry.getKey(), id -> new ArrayList<>()).add(new Source(spot, drop, spoil));
				}
			}
			income.put(spot, worth);
		}
		_income = Map.copyOf(income);
		_sources = Map.copyOf(sources);
		LOGGER.info(PhantomScarcity.class.getSimpleName() + ": " + raw.size() + " materials, " + sources.size() + " of them drop at " + income.size() + " hunting spots.");
	}

	private static long cell(int x, int y)
	{
		return ((long) x << 32) ^ (y & 0xFFFFFFFFL);
	}

	/** Сколько чего в среднем с одного моба: дроп и спойл. */
	private static Map<Integer, double[]> loot(NpcTemplate npc)
	{
		final Map<Integer, double[]> loot = new HashMap<>();
		if (npc.getDropGroups() != null)
		{
			for (var group : npc.getDropGroups())
			{
				for (var drop : group.getDropList())
				{
					loot.computeIfAbsent(drop.getItemId(), id -> new double[2])[0] += (group.getChance() / 100) * (drop.getChance() / 100) * ((drop.getMin() + drop.getMax()) / 2.0);
				}
			}
		}
		if (npc.getDropList() != null)
		{
			for (var drop : npc.getDropList())
			{
				loot.computeIfAbsent(drop.getItemId(), id -> new double[2])[0] += (drop.getChance() / 100) * ((drop.getMin() + drop.getMax()) / 2.0);
			}
		}
		if (npc.getSpoilList() != null)
		{
			for (var drop : npc.getSpoilList())
			{
				loot.computeIfAbsent(drop.getItemId(), id -> new double[2])[1] += (drop.getChance() / 100) * ((drop.getMin() + drop.getMax()) / 2.0);
			}
		}
		return loot;
	}

	// ---------- Для других ----------

	/** @return самая низкая цена торговца в мире; 0 — никто не продаёт */
	static long ceiling(int item)
	{
		return SHOPS.getOrDefault(item, 0L);
	}

	/** @return насколько не хватает, от 0 до 1; дефицита нет или ключ выключен — 0 */
	static double index(int item)
	{
		return enabled() ? MODEL.index(item) : 0;
	}

	/** Цена в лавке продажи: дефицитное дороже, но не дороже торговца. */
	static long price(int item, long price)
	{
		final double index = index(item);
		return index <= 0 ? price : PhantomScarcityModel.price(price, index, ceiling(item));
	}

	/** Настоящая сделка на рынке. */
	static void traded(int item, long count)
	{
		if (enabled() && (count > 0) && _raw.contains(item))
		{
			TRADED.merge(item, count, Long::sum);
		}
	}

	/** Торговец скупает дефицитное сырьё, чтобы сдать в заказ: на предмет один скупщик. Только спрашивает: место занимает открытая лавка ({@link #opened}). */
	static PhantomMarket.Order buyOrder(Player player, long spent)
	{
		if (!enabled())
		{
			return null;
		}
		final long now = System.currentTimeMillis();
		for (Map.Entry<Integer, Long> need : PhantomCraftChain.missing().entrySet())
		{
			final int id = need.getKey();
			final ItemTemplate item = index(id) <= 0 ? null : ItemData.getInstance().getTemplate(id);
			if ((item == null) || !item.isTradeable() || !item.isStackable() || taken(player, id, now))
			{
				continue;
			}
			final long offer = PhantomCraftChain.offer(id, now);
			final long price = Math.max((item.getReferencePrice() / 2) + 1, Math.round(offer * 0.9));
			final long count = Math.min(need.getValue(), ((PhantomHunterOutfit.spareAdena(player) - spent) / 2) / price);
			if ((price >= offer) || (count < 1))
			{
				continue;
			}
			return new PhantomMarket.Order(id, price, offer, item.getName(), count);
		}
		return null;
	}

	private static boolean taken(Player player, int item, long now)
	{
		final Buyer buyer = BUYERS.get(item);
		return (buyer != null) && (buyer.player != player.getObjectId()) && (buyer.until > now);
	}

	/** Охотник открыл лавку скупки: если это сырьё под заказ, других скупщиков на него не нужно. */
	static void opened(Player player, int item)
	{
		final long now = System.currentTimeMillis();
		if (enabled() && PhantomCraftChain.missing().containsKey(item) && !taken(player, item, now))
		{
			BUYERS.put(item, new Buyer(player.getObjectId(), now + BUYER_TIME));
		}
	}

	/** Лавка скупки закрыта: место свободно. */
	static void closed(Player player)
	{
		BUYERS.values().removeIf(buyer -> buyer.player == player.getObjectId());
	}

	// ---------- Добытчики (тик охотника) ----------

	/**
	 * Где охотнику добывать то, что нужно.
	 * @param fitting подходящие ему по уровню места
	 * @param crowd сколько там людей
	 * @return место; {@code null} — выбирать как обычно
	 */
	static HuntSpot choose(Player player, List<HuntSpot> fitting, ToIntFunction<HuntSpot> crowd)
	{
		final Map<Integer, Double> wanted = _wanted;
		if (wanted.isEmpty())
		{
			return null;
		}
		final long now = System.currentTimeMillis();
		final String name = player.getName();
		final int mine = MODEL.digging(name, now);
		final Map<HuntSpot, Double> income = _income;
		final double usual = fitting.stream().mapToDouble(spot -> income.getOrDefault(spot, 0.0)).average().orElse(0);
		final List<Integer> items = new ArrayList<>(mine != 0 ? List.of(mine) : wanted.keySet());
		if (mine == 0)
		{
			Collections.shuffle(items);
			items.sort((a, b) -> Double.compare(wanted.get(b), wanted.get(a)));
		}
		for (int item : items)
		{
			if ((mine == 0) && !MODEL.open(name, item, _world, now))
			{
				continue;
			}
			final HuntSpot spot = best(player, item, fitting, usual, crowd);
			if ((spot != null) && ((mine != 0) || MODEL.hire(name, item, _world, Rnd.nextDouble(), now)))
			{
				if (mine == 0)
				{
					LOGGER.info(PhantomScarcity.class.getSimpleName() + ": " + name + " goes to " + spot.name + " for " + name(item) + ".");
				}
				return spot;
			}
		}
		return null;
	}

	private static HuntSpot best(Player player, int item, List<HuntSpot> fitting, double usual, ToIntFunction<HuntSpot> crowd)
	{
		final List<Source> places = new ArrayList<>();
		for (Source source : _sources.getOrDefault(item, List.of()))
		{
			if (fitting.contains(source.spot) && (perMob(player, source) >= MIN_YIELD))
			{
				places.add(source);
			}
		}
		final long price = worth(item);
		final Map<HuntSpot, Double> income = _income;
		places.removeIf(source -> !PhantomScarcityModel.pays(income.getOrDefault(source.spot, 0.0), perMob(player, source) * price, usual));
		places.sort((a, b) -> Double.compare(perMob(player, b), perMob(player, a)));
		// Толпа считается обходом охотников: смотрим только несколько лучших мест.
		for (Source source : places.subList(0, Math.min(5, places.size())))
		{
			if (crowd.applyAsInt(source.spot) < PhantomHuntersConfig.HUNTERS_PER_SPOT)
			{
				return source.spot;
			}
		}
		return null;
	}

	private static double perMob(Player player, Source source)
	{
		return source.drop + (PhantomHuntersConfig.HUNTER_SPOIL && (player.getKnownSkill(SPOIL) != null) ? source.spoil : 0);
	}

	private static long worth(int item)
	{
		final long offer = PhantomCraftChain.offer(item, System.currentTimeMillis());
		final ItemTemplate template = ItemData.getInstance().getTemplate(item);
		return offer > 0 ? offer : template == null ? 0 : price(item, template.getReferencePrice());
	}

	/**
	 * Возвращается из города: бросить ли прежнее место. Своё отработал — выбрать заново; есть нужда, а здесь этого не взять — иногда.
	 */
	static boolean leaves(Player player, HuntSpot spot)
	{
		final Map<Integer, Double> wanted = _wanted;
		if (wanted.isEmpty())
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final int mine = MODEL.digging(player.getName(), now);
		if (mine != 0)
		{
			return _sources.getOrDefault(mine, List.of()).stream().noneMatch(source -> source.spot == spot);
		}
		return (Rnd.get(100) < SWITCH_CHANCE) && wanted.keySet().stream().anyMatch(item -> MODEL.open(player.getName(), item, _world, now) && _sources.getOrDefault(item, List.of()).stream().noneMatch(source -> source.spot == spot)
			&& _sources.get(item).stream().anyMatch(source -> (source.spot.level >= (player.getLevel() - 4)) && (source.spot.level <= (player.getLevel() + 1)) && (perMob(player, source) >= MIN_YIELD)));
	}

	/** Для «Мой мир»: что добывает. */
	static boolean activity(StringBuilder sb, Player player)
	{
		final int item = _wanted.isEmpty() ? 0 : MODEL.digging(player.getName(), System.currentTimeMillis());
		if (item == 0)
		{
			return false;
		}
		sb.append(",\"activity\":{\"kind\":\"materials\",");
		FakePlayerBrain.field(sb, "item", name(item)).append('}');
		return true;
	}

	/** Для окна заказов: чего в мире не хватает. */
	static List<Good> scarce()
	{
		final List<Good> list = enabled() ? MODEL.goods() : new ArrayList<>();
		list.removeIf(good -> !good.scarce);
		list.sort((a, b) -> Double.compare(b.index, a.index));
		return list;
	}

	static String name(int item)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(item);
		return template == null ? String.valueOf(item) : template.getName();
	}

	// ---------- Файл ----------

	private static void read()
	{
		try
		{
			if (Files.isRegularFile(FILE))
			{
				final int broken = MODEL.load(Files.readAllLines(FILE, StandardCharsets.UTF_8));
				if (broken > 0)
				{
					LOGGER.warning(PhantomScarcity.class.getSimpleName() + ": " + broken + " lines of " + FILE + " are damaged and skipped.");
				}
			}
		}
		catch (IOException e)
		{
			LOGGER.log(Level.WARNING, PhantomScarcity.class.getSimpleName() + ": " + FILE + " not read, counting from scratch.", e);
		}
	}

	private static void save()
	{
		try
		{
			Files.createDirectories(FILE.getParent());
			final Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
			Files.write(tmp, MODEL.save(), StandardCharsets.UTF_8);
			Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e)
		{
			LOGGER.log(Level.WARNING, PhantomScarcity.class.getSimpleName() + ": " + FILE + " not saved, will be after the next count.", e);
		}
	}

	// ---------- Самопроверка ----------

	/** {@code HuntersSelfTest = SCARCITY}: источники и цены настоящего мира, а дефицит, смена места и затухание — на отдельной модели. Мир не меняет. */
	static void selfTest(List<Player> hunters)
	{
		if (!enabled())
		{
			LOGGER.warning(PhantomScarcity.class.getSimpleName() + ": SelfTest SCARCITY: needs HunterScarcity.");
			return;
		}
		ThreadPool.execute(() ->
		{
			while (!WORKING.compareAndSet(false, true))
			{
				Thread.onSpinWait();
			}
			try
			{
				if (!_loaded)
				{
					prepare();
					_loaded = true;
				}
				final long now = System.currentTimeMillis();
				int items = 0;
				for (Player player : hunters.subList(0, Math.min(200, hunters.size())))
				{
					shops(player, now);
					items += (int) player.getInventory().getItems().stream().filter(item -> _raw.contains(item.getId())).count();
				}
				int spots = 0;
				int unsold = 0;
				Integer sample = null;
				for (Map.Entry<Integer, List<Source>> entry : _sources.entrySet())
				{
					spots += entry.getValue().size();
					if (ceiling(entry.getKey()) == 0)
					{
						unsold++;
						sample = entry.getKey();
					}
				}
				final PhantomScarcityModel model = new PhantomScarcityModel();
				final int id = sample == null ? 1 : sample;
				long at = now;
				int rounds = 0;
				while (!model.measure(id, false, 0, 0, 0, 0.17, 100, at += ROUND) && (rounds < 20))
				{
					rounds++;
				}
				final double top = model.index(id);
				model.wanted(Map.of(id, 1.0));
				// Срок у добытчика кончается, и зовут следующего: важно, сколько их разом.
				int most = 0;
				for (int i = 0; i < 500; i++)
				{
					model.hire("n" + i, id, 1000, 0.5, at += PhantomScarcityModel.HIRE_GAP / 10);
					most = Math.max(most, model.diggers());
				}
				int back = 0;
				while (!model.measure(id, false, 200, 200, 0, 0.17, 100, at += ROUND) && (back < 20))
				{
					back++;
				}
				final boolean sold = !new PhantomScarcityModel().measure(id, true, 0, 0, 0, 1, 1000, at);
				final boolean ok = !_raw.isEmpty() && (spots > 0) && !SHOPS.isEmpty() && (top >= PhantomScarcityModel.ENTER) && (most == PhantomScarcityModel.MAX_DIGGERS) && (back < 20) && (model.index(id) == 0) && sold;
				LOGGER.info(PhantomScarcity.class.getSimpleName() + ": SelfTest SCARCITY: " + (ok ? "OK" : "WRONG") + ": " + _raw.size() + " materials, " + _sources.size() + " drop at " + spots + " places, " + SHOPS.size() + " sold by merchants, " + unsold + " only drop" + (sample == null ? "" : " (e.g. " + name(sample) + ")") + ", " + items + " stacks in the first bags; the model: scarce after " + (rounds + 1) + " counts, " + most + " diggers at once of 500, over after " + (back + 1) + ".");
			}
			catch (RuntimeException e)
			{
				LOGGER.log(Level.WARNING, PhantomScarcity.class.getSimpleName() + ": SelfTest SCARCITY: WRONG.", e);
			}
			finally
			{
				WORKING.set(false);
			}
		});
	}
}
