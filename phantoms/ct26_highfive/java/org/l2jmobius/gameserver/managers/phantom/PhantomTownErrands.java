package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterOutfit.Offer;
import org.l2jmobius.gameserver.managers.phantom.PhantomTownRetail.Stall;

/** Один поход по городу. Ни одна цена в плане не даёт права списать деньги до прихода. */
final class PhantomTownErrands implements PhantomTownStop.Errand
{
	private final PhantomTownStop.Shopping job;
	private final List<Stall> stalls;
	private final Map<Integer, Long> catalog;
	private final ArrayDeque<Location> points = new ArrayDeque<>();
	private final Map<Integer, Long> quotes = new HashMap<>();
	private Npc forge;
	private final Set<Integer> materials;
	private Stall shop;
	private boolean sold;
	private final PhantomTownPlan plan;
	private boolean forgeChecked;
	private final Set<Npc> unreachable = new HashSet<>();
	private int smithChecks;
	private long smithWindow = Long.MAX_VALUE;
	private boolean finished;
	private int visits;
	private PhantomGemTrip gems;

	PhantomTownErrands(Player player, PhantomTownStop.Shopping job)
	{
		this.job = job;
		PhantomHunterOutfit.equipBetterDrops(player);
		job.receipts().addAll(PhantomHunterOutfit.buyGear(player, job.template(), PhantomHunterOutfit.professionReserve(player), PhantomHunterOutfit.gearBehind(player), true));
		stalls = PhantomTownRetail.stalls(player);
		catalog = PhantomTownRetail.catalog(stalls);
		materials = PhantomTownForge.materials(player);
		plan = new PhantomTownPlan(player);
	}

	@Override
	public Location next(Player player)
	{
		return next(player, Long.MAX_VALUE);
	}

	@Override
	public Location next(Player player, long remaining)
	{
		try (var timeout = new DatabaseFactoryWait())
		{
			return step(player, remaining);
		}
	}

	private Location step(Player player, long remaining)
	{
		if (!PhantomHuntersConfig.HUNTER_TOWN_ERRANDS || !PhantomTownStop.safe(player) || (remaining <= 0))
		{
			return null;
		}
		if (!forgeChecked && !materials.isEmpty())
		{
			forgeChecked = true;
			for (Npc smith : PhantomGemTrip.smiths(player))
			{
				if ((PhantomTownPlan.estimate(player, player.calculateDistance2D(smith), 1) <= remaining)
					&& PhantomGemTrip.path(player, smith, false, points))
				{
					forge = smith;
					break;
				}
			}
		}
		while (!finished)
		{
			if (!points.isEmpty())
			{
				final Location point = points.removeFirst();
				return PhantomGemTrip.canReach(player, point) ? point : null;
			}
			final int receipts = job.receipts().size();
			if (forge != null)
			{
				PhantomTownForge.visit(player, forge, job);
				forge = null;
			}
			if (shop != null)
			{
				if (shop.near(player))
				{
					job.arrived();
					PhantomHunterOutfit.atCounter(PhantomTownLedger::sell, PhantomTownLedger::sellAll, () -> trade(player));
				}
				shop = null;
				quotes.clear();
			}
			// Одна запись изменённых предметов за прилавок или крафт, до пересчёта плана.
			if (job.receipts().size() != receipts)
			{
				PhantomSaveTogether.items(player);
			}
			if (gems != null)
			{
				final Location point = PhantomHuntersConfig.HUNTER_AUGMENT ? gems.next(player) : null;
				if (point != null)
				{
					return point;
				}
				if (gems.applied())
				{
					plan.smith(player, 0);
				}
				gems = null;
			}
			finished = !plan.saved() || !choose(player, remaining);
		}
		return null;
	}

	private boolean startSmith(Player player, long remaining)
	{
		smithWindow = -1;
		smithChecks++;
		final var plans = new ArrayList<>(PhantomAugment.plans(player));
		plans.sort(Comparator.comparing(p -> p.target().getObjectId() != plan.target()));
		if (plans.isEmpty())
		{
			plan.smith(player, 0);
			return false;
		}
		gems = PhantomGemTrip.start(player, plans, remaining, unreachable);
		// Повторный поиск пропускает NPC, к которым уже не удалось проложить маршрут.
		// Повторяем только поиск. Начатое дело (включая оплату) в этот визит не запускаем заново.
		if ((gems == null) && (smithChecks == 1))
		{
			smithWindow = remaining - 12000;
		}
		plan.smith(player, gems != null ? gems.targetId() : plans.get(0).target().getObjectId());
		return gems != null;
	}

	private boolean requested(Offer offer)
	{
		if (job.buy() != null)
		{
			for (String name : job.buy().split(";"))
			{
				if (name.strip().equalsIgnoreCase(offer.name()))
				{
					return true;
				}
			}
		}
		return false;
	}

	private List<Offer> gear(Player player)
	{
		final List<Offer> gear = PhantomHunterOutfit.buyOffers(player, job.template(), catalog);
		gear.sort(Comparator.comparing(o -> !requested(o)));
		return gear;
	}

	private static Map<Integer, Long> needs(Player player)
	{
		final Map<Integer, Long> needs = new LinkedHashMap<>();
		needs.put(PhantomHunterOutfit.ammoId(player), (long) PhantomHuntersConfig.HUNTER_AMMO_COUNT);
		needs.put(PhantomHunterOutfit.shotId(player), (long) PhantomHuntersConfig.HUNTER_SHOT_COUNT);
		needs.put(PhantomHunterOutfit.potionId(player), (long) PhantomHuntersConfig.HUNTER_POTION_COUNT);
		PhantomSummoner.crystalNeeds(player).forEach((id, count) -> needs.merge(id, count, Math::max));
		PhantomSupport.supplyNeeds(player).forEach((id, count) -> needs.merge(id, count, Math::max));
		if (PhantomHuntersConfig.HUNTER_ENCHANT && !PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES && !PhantomHunterOutfit.gearBehind(player))
		{
			final Item target = PhantomEnchant.next(player, PhantomEnchant.temper(player.getName()));
			if (target != null)
			{
				needs.put(PhantomEnchant.scrollId(target), 1L);
			}
		}
		final int shots = PhantomHunterOutfit.shotId(player);
		needs.entrySet().removeIf(e ->
		{
			if (e.getKey() <= 0)
			{
				return true;
			}
			final long have = PhantomHunterOutfit.count(player, e.getKey());
			// После автовключения зарядов часто недостаёт всего пары штук. Ради них не возвращаемся в лавку.
			return (have >= e.getValue()) || ((e.getKey() == shots) && (have >= 300) && (e.getValue() - have < PhantomHunterOutfit.RESTOCK_MIN));
		});
		return needs;
	}

	/** Не снимаем ценную вещь ради одного только грейда, в том числе со второго занятого слота. */
	private static boolean protectedItem(Item old)
	{
		return (old != null) && (old.isAugmented() || (old.getElementals() != null) || (old.getEnchantLevel() > 0)
			|| old.getTemplate().hasSkills() || old.getTemplate().isHeroItem());
	}

	private static long allowance(Player player, int id, PhantomWallet.Budget wallet)
	{
		final var item = ItemData.getInstance().getTemplate(id);
		if ((item == null) || (item.getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)))
		{
			return 0;
		}
		final BodyPart part = item.getBodyPart();
		final int slot = BodyPart.getPaperdollIndex(part);
		final boolean jewel = PhantomHunterOutfit.JEWELS.contains(part);
		if (!jewel && ((slot < 0) || PhantomHunterOutfit.blockedSlot(player, slot) || (player.getInventory().getItemByItemId(id) != null)))
		{
			return 0;
		}
		final long limit = wallet.market(true);
		boolean upgrade = false;
		for (int target : jewel ? PhantomHunterOutfit.jewelSlots(part) : new int[] { slot })
		{
			final Item old = player.getInventory().getPaperdollItem(target);
			if (jewel && (old == null))
			{
				return limit;
			}
			if (protectedItem(old) || ((old != null) && PhantomClanStock.isLoan(player, old)))
			{
				return 0;
			}
			upgrade |= PhantomHunterOutfit.wornGrade(old) < item.getCrystalType().getLevel();
		}
		if (!upgrade)
		{
			return 0;
		}
		if ((part == BodyPart.FULL_ARMOR) || (part == BodyPart.LR_HAND))
		{
			final Item other = player.getInventory().getPaperdollItem(part == BodyPart.FULL_ARMOR ? Inventory.PAPERDOLL_LEGS : Inventory.PAPERDOLL_LHAND);
			if (protectedItem(other) || ((other != null) && PhantomClanStock.isLoan(player, other)))
			{
				return 0;
			}
		}
		return slot == Inventory.PAPERDOLL_RHAND ? Math.max(0, limit - Math.max(0, PhantomHunterOutfit.weaponSupplies(player, item) - wallet.shots() - wallet.ammo())) : limit;
	}

	private static long funds(Player player, int id, PhantomWallet.Budget b)
	{
		final long free = Math.max(0, b.cash() - b.profession() - b.travel() - b.clan());
		if (id == PhantomHunterOutfit.ammoId(player))
		{
			return free;
		}
		if (id == PhantomHunterOutfit.shotId(player))
		{
			return Math.min(free, PhantomHunterOutfit.shotBudget(player, b.profession()));
		}
		return PhantomEnchant.isScroll(id) ? b.market(true) / 4 : free / 4;
	}

	private Stall seller(int id, long limit)
	{
		Stall best = null;
		long lowest = Long.MAX_VALUE;
		for (Stall s : stalls)
		{
			if (s.general() && (best != null))
			{
				break;
			}
			final long price = s.unit(id);
			if ((price > 0) && (price <= limit) && (price < lowest) && s.open())
			{
				lowest = price;
				best = s;
			}
		}
		return best;
	}

	private boolean choose(Player player, long remaining)
	{
		final boolean sale = !sold && !PhantomHunterOutfit.sellOffers(player).isEmpty();
		final var wallet = PhantomWallet.budget(player);
		final Map<Integer, Long> limits = new LinkedHashMap<>();
		// Новый грейд меняет расходники. Сначала ищем оружие по карману, затем пополняем
		// пустой колчан и последние заряды. Даже с начальным оружием это важнее четвёртой лавки брони.
		final List<Offer> gear = gear(player);
		for (Offer offer : gear)
		{
			final int id = offer.itemId();
			final var item = ItemData.getInstance().getTemplate(id);
			if (requested(offer) || ((item != null) && (BodyPart.getPaperdollIndex(item.getBodyPart()) == Inventory.PAPERDOLL_RHAND)))
			{
				limits.put(id, allowance(player, id, wallet));
			}
		}
		final Set<Integer> first = Set.copyOf(limits.keySet());
		final var stock = needs(player);
		for (int id : stock.keySet())
		{
			if (((id == PhantomHunterOutfit.ammoId(player)) || (id == PhantomHunterOutfit.shotId(player)))
				&& (PhantomHunterOutfit.count(player, id) < Math.min(300, stock.get(id))))
			{
				limits.put(id, funds(player, id, wallet));
			}
		}
		final Set<Integer> urgent = Set.copyOf(limits.keySet());
		for (Offer offer : gear)
		{
			limits.computeIfAbsent(offer.itemId(), id -> allowance(player, id, wallet));
		}
		for (int id : stock.keySet())
		{
			limits.putIfAbsent(id, funds(player, id, wallet));
		}
		limits.entrySet().removeIf(e -> e.getValue() <= 0);
		plan.shopping(player, limits.keySet());
		if (!plan.saved())
		{
			return false;
		}
		stalls.sort(Comparator.comparing(Stall::general).thenComparingDouble(s -> player.calculateDistance2D(s.npc())));
		for (int attempt = 0; attempt < 2; attempt++)
		{
			final Map<Stall, Integer> coverage = new LinkedHashMap<>();
			final Map<Stall, Integer> priority = new HashMap<>();
			if (visits < 4)
			{
				for (var need : limits.entrySet())
				{
					final int id = need.getKey();
					final long maxPrice = id == PhantomHunterOutfit.shotId(player) ? need.getValue() / PhantomHunterOutfit.RESTOCK_MIN : need.getValue();
					final Stall counter = seller(id, maxPrice);
					if (counter != null)
					{
						coverage.merge(counter, 1, Integer::sum);
						priority.merge(counter, first.contains(id) ? 0 : urgent.contains(id) ? 1 : plan.carried(id) ? 3 : 5, Math::min);
					}
				}
			}
			// Сначала срочное, затем прошлые дела, затем новые. При равном приоритете
			// учитываем путь от текущего места и сколько покупок объединим за один заход.
			int rank = Integer.MAX_VALUE;
			double best = Double.MAX_VALUE;
			for (var entry : coverage.entrySet())
			{
				final Stall counter = entry.getKey();
				final int tier = priority.get(counter);
				final long time = PhantomTownPlan.estimate(player, player.calculateDistance2D(counter.npc()), 1);
				final double score = (double) time / (1 + Math.min(4, entry.getValue()));
				if ((time <= remaining) && ((tier < rank) || ((tier == rank) && (score < best))))
				{
					rank = tier;
					best = score;
					shop = counter;
				}
			}
			if ((remaining <= smithWindow) && PhantomHuntersConfig.HUNTER_AUGMENT && (rank > (plan.target() != 0 ? 2 : 4)))
			{
				final boolean started = startSmith(player, remaining);
				if (started || !plan.saved())
				{
					shop = null;
					return started && plan.saved();
				}
			}
			if (shop == null)
			{
				if (!sale || stalls.isEmpty() || (visits >= 4)
					|| (PhantomTownPlan.estimate(player, player.calculateDistance2D(stalls.get(0).npc()), 1) > remaining))
				{
					return false;
				}
				shop = stalls.get(0);
			}
			stalls.remove(shop);
			if (shop.open() && !unreachable.contains(shop.npc()) && PhantomGemTrip.path(player, shop.npc(), false, points))
			{
				visits++;
				for (int id : limits.keySet())
				{
					final long price = shop.unit(id);
					if ((price > 0) && !preferOther(id, price, limits.get(id)))
					{
						quotes.put(id, price);
					}
				}
				return true;
			}
			unreachable.add(shop.npc());
			shop = null;
		}
		return false;
	}

	/** Если в общем магазине берём меч, за банками всё равно зайдём в обычную лавку. */
	private boolean preferOther(int id, long price, long limit)
	{
		final Stall other = seller(id, limit);
		return (other != null) && !other.general() && (shop.general() || (other.unit(id) < price));
	}

	private void trade(Player player)
	{
		if (!sold)
		{
			sold = true;
			if ((job.sell() != null) && (PhantomHunterOutfit.sellNamed(player, job.sell(), false, new StringBuilder(), materials) == null))
			{
				job.receipts().add("sold " + job.sell().strip());
			}
			final long proceeds = PhantomHunterOutfit.sellJunk(player, job.unsold(), materials) + PhantomHunterOutfit.sellCheapGoods(player, job.unsold(), materials);
			if (proceeds > 0)
			{
				job.receipts().add("sale " + proceeds);
			}
		}
		boolean changed = false;
		for (Offer offer : gear(player))
		{
			final int id = offer.itemId();
			final Long price = quotes.remove(id);
			if (price != null)
			{
				final Item added = shop.buy(player, id, price, 1, allowance(player, id, PhantomWallet.budget(player)));
				if (added != null)
				{
					PhantomHunterOutfit.wear(player, added);
					changed = true;
					job.receipts().add("bought " + offer.name());
				}
			}
		}
		if (changed)
		{
			PhantomCompat.refreshExpertisePenalty(player);
			player.broadcastUserInfo();
		}
		// Новое оружие могло поменять и заряды, и стрелы. Вчерашний список здесь уже неверен.
		for (var need : needs(player).entrySet())
		{
			final int id = need.getKey();
			// Для новой потребности цену спрашиваем на месте. Старую договорённость не меняем.
			final long price = quotes.containsKey(id) ? quotes.get(id) : changed ? shop.unit(id) : 0;
			final long budget = funds(player, id, PhantomWallet.budget(player));
			if ((price <= 0) || (!quotes.containsKey(id) && preferOther(id, price, budget)))
			{
				continue;
			}
			final long count = Math.min(need.getValue() - PhantomHunterOutfit.count(player, id), budget / price);
			if ((id == PhantomHunterOutfit.shotId(player)) && (budget / price < PhantomHunterOutfit.RESTOCK_MIN))
			{
				continue;
			}
			if (shop.buy(player, id, price, count, budget) != null)
			{
				job.receipts().add("stock " + id + " x" + count);
			}
		}
		PhantomHunterOutfit.syncShots(player);
	}
}
