// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.commons.database.DatabaseFactoryWait;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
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
	/** Сорванных дорог за визит — не больше {@value #DETOURS}: каждая стоит поиска пути, а время визита общее. */
	private static final int DETOURS = 2;
	private int detours;
	/** Не подходит, в том числе когда деньги есть. Ноль — подходит, но сейчас не по карману. */
	private static final long UNFIT = -1;
	private Npc keeper;
	private boolean keeperChecked;
	/** Материалы своего рецепта и вещи для склада клана: торговцу их не сдаём. */
	private final Set<Integer> reserved;

	PhantomTownErrands(Player player, PhantomTownStop.Shopping job)
	{
		this.job = job;
		PhantomHunterOutfit.equipBetterDrops(player);
		liftPenalty(player);
		job.receipts().addAll(PhantomHunterOutfit.buyGear(player, job.template(), PhantomHunterOutfit.professionReserve(player), PhantomHunterOutfit.gearBehind(player), true));
		stalls = PhantomTownRetail.stalls(player);
		catalog = PhantomTownRetail.catalog(stalls);
		materials = PhantomTownForge.materials(player);
		plan = new PhantomTownPlan(player);
		reserved = new HashSet<>(materials);
		if (PhantomHuntersConfig.HUNTER_TOWN_WAREHOUSE && !keepers(player).isEmpty())
		{
			reserved.addAll(PhantomClanStock.gifts(player));
		}
	}

	private void liftPenalty(Player player)
	{
		final String penalty = PhantomDeathPenalty.lift(player);
		if (penalty != null)
		{
			job.receipts().add(penalty);
		}
	}

	private static List<Npc> keepers(Player player)
	{
		final String town = MapRegionData.getInstance().getClosestTownName(player);
		return PhantomGates.keepers(player).stream().filter(npc -> PhantomGemTrip.inTown(player, npc, town)).toList();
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

	@Override
	public boolean reroute(Player player)
	{
		if (detours >= DETOURS)
		{
			return false;
		}
		detours++;
		PhantomRoutes.stuck(player);
		points.clear();
		if (shop != null)
		{
			// Из списка лавок она уже убрана. Остановка не состоялась и в счёт не идёт, товары ищем у других.
			unreachable.add(shop.npc());
			visits--;
			shop = null;
			quotes.clear();
		}
		forge = null;
		keeper = null;
		// Незаконченная аугментация остаётся в плане: купленные камни в сумке, на следующем визите сразу к мастеру.
		gems = null;
		return true;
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
				if (PhantomGemTrip.canReach(player, point))
				{
					return point;
				}
				if (!reroute(player))
				{
					return null;
				}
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
				else
				{
					// Лавка закрылась, пока шёл: место в маршруте свободно, нужное ищем у других.
					visits--;
				}
				shop = null;
				quotes.clear();
			}
			if (keeper != null)
			{
				if (keeper.isSpawned() && player.isInsideRadius3D(keeper, Npc.INTERACTION_DISTANCE) && GeoEngine.getInstance().canSeeTarget(player, keeper))
				{
					job.keeper();
					PhantomHunterOutfit.clanStock(player, job.template(), job.receipts());
				}
				keeper = null;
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
			finished = !plan.saved() || (!choose(player, remaining) && (!plan.saved() || !toKeeper(player, remaining)));
		}
		return null;
	}

	/** После покупок: деньги и надетое уже такие, с какими он уйдёт. Не успевает — дело само найдётся на следующем визите по сумке и складу. */
	private boolean toKeeper(Player player, long remaining)
	{
		if (keeperChecked || !PhantomHuntersConfig.HUNTER_TOWN_WAREHOUSE)
		{
			return false;
		}
		keeperChecked = true;
		if (!PhantomHunterOutfit.clanStockNeeded(player, job.template()))
		{
			return false;
		}
		int attempts = 0;
		for (Npc npc : keepers(player))
		{
			if (PhantomTownPlan.estimate(player, player.calculateDistance2D(npc), 1) > remaining)
			{
				break;
			}
			if (PhantomGemTrip.path(player, npc, false, points))
			{
				keeper = npc;
				return true;
			}
			if (++attempts >= 2)
			{
				break;
			}
		}
		return false;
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
		gear.addAll(PhantomEquipment.offers(player, catalog, PhantomWallet.budget(player).market(true) / 2));
		gear.sort(Comparator.comparing(o -> !requested(o)));
		return gear;
	}

	private static Map<Integer, Long> needs(Player player)
	{
		final Map<Integer, Long> needs = new LinkedHashMap<>();
		needs.put(PhantomHunterOutfit.ammoId(player), (long) PhantomHuntersConfig.HUNTER_AMMO_COUNT);
		final int shots = PhantomHunterOutfit.shotToBuy(player);
		final int second = PhantomHunterOutfit.secondShot(player);
		needs.put(shots, (long) PhantomHunterOutfit.shotStock(player));
		if (second > 0)
		{
			needs.put(second, (long) PhantomHuntersConfig.HUNTER_SHOT_COUNT);
		}
		needs.put(PhantomHunterOutfit.potionId(player), (long) PhantomHuntersConfig.HUNTER_POTION_COUNT);
		PhantomSummoner.crystalNeeds(player).forEach((id, count) -> needs.merge(id, count, Math::max));
		PhantomSupport.supplyNeeds(player).forEach((id, count) -> needs.merge(id, count, Math::max));
		PhantomClassCards.stock(player).forEach(pick -> needs.merge(pick.id(), (long) pick.least(), Math::max));
		if (PhantomHuntersConfig.HUNTER_ENCHANT && !PhantomHuntersConfig.HUNTER_ENCHANT_BUY_FROM_STORES && !PhantomHunterOutfit.gearBehind(player))
		{
			final Item target = PhantomEnchant.next(player, PhantomEnchant.temper(player.getName()));
			if (target != null)
			{
				needs.put(PhantomEnchant.scrollId(target), 1L);
			}
		}
		needs.entrySet().removeIf(e ->
		{
			if (e.getKey() <= 0)
			{
				return true;
			}
			final long have = PhantomHunterOutfit.count(player, e.getKey());
			// После автовключения зарядов часто недостаёт всего пары штук. Ради них не возвращаемся в лавку.
			return (have >= e.getValue()) || (((e.getKey() == shots) || (e.getKey() == second)) && (have >= 300) && (e.getValue() - have < PhantomHunterOutfit.RESTOCK_MIN));
		});
		return needs;
	}

	private static long allowance(Player player, int id, PhantomWallet.Budget wallet)
	{
		final var item = ItemData.getInstance().getTemplate(id);
		if ((item == null) || (item.getCrystalType().getLevel() > PhantomCompat.expertiseLevel(player)))
		{
			return UNFIT;
		}
		final BodyPart part = item.getBodyPart();
		final int slot = BodyPart.getPaperdollIndex(part);
		final boolean jewel = PhantomHunterOutfit.JEWELS.contains(part);
		if (!jewel && ((slot < 0) || PhantomHunterOutfit.blockedSlot(player, slot) || (player.getInventory().getItemByItemId(id) != null)))
		{
			return UNFIT;
		}
		final long limit = wallet.market(true);
		boolean upgrade = false;
		boolean better = false;
		for (int target : jewel ? PhantomHunterOutfit.jewelSlots(part) : new int[] { slot })
		{
			final Item old = player.getInventory().getPaperdollItem(target);
			if (jewel && (old == null))
			{
				return limit;
			}
			// Не снимаем ценную вещь ради одного только грейда, в том числе со второго занятого слота.
			if (PhantomEquipment.keeps(player, old, item))
			{
				return UNFIT;
			}
			upgrade |= PhantomHunterOutfit.outranks(player, old, item);
			better |= PhantomEquipment.better(player, old, item);
		}
		if (!upgrade && !better)
		{
			return UNFIT;
		}
		if ((part == BodyPart.FULL_ARMOR) || (part == BodyPart.LR_HAND))
		{
			final Item other = player.getInventory().getPaperdollItem(part == BodyPart.FULL_ARMOR ? Inventory.PAPERDOLL_LEGS : Inventory.PAPERDOLL_LHAND);
			if (PhantomEquipment.keeps(player, other, item))
			{
				return UNFIT;
			}
		}
		// Без старшего грейда можно и подождать: на такую вещь — не больше половины.
		if (!upgrade)
		{
			return limit / 2;
		}
		return slot == Inventory.PAPERDOLL_RHAND ? Math.max(0, limit - Math.max(0, PhantomHunterOutfit.weaponSupplies(player, item) - wallet.shots() - wallet.ammo())) : limit;
	}

	private static boolean shot(Player player, int id)
	{
		return (id > 0) && ((id == PhantomHunterOutfit.shotToBuy(player)) || (id == PhantomHunterOutfit.secondShot(player)));
	}

	private static long unitLimit(boolean shots, long budget)
	{
		return shots ? budget / PhantomHunterOutfit.RESTOCK_MIN : budget;
	}

	private static long free(PhantomWallet.Budget b)
	{
		return Math.max(0, b.cash() - b.profession() - b.travel() - b.clan());
	}

	private static long funds(Player player, int id, PhantomWallet.Budget b)
	{
		final long free = free(b);
		if (id == PhantomHunterOutfit.ammoId(player))
		{
			return free;
		}
		if (shot(player, id))
		{
			final long budget = PhantomHunterOutfit.shotBudget(player, b.profession());
			final long share = PhantomHunterOutfit.shotShare(player, budget);
			// На оба вида не хватает — всё на соулшоты.
			return (share == budget) && (id == PhantomHunterOutfit.secondShot(player)) ? 0 : Math.min(free, share);
		}
		if (PhantomSummoner.crystalNeeds(player).containsKey(id))
		{
			return PhantomHunterOutfit.crystalBudget(player);
		}
		if (PhantomClassCards.stock(player).stream().anyMatch(pick -> pick.id() == id))
		{
			return free / 10;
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
		final boolean sale = !sold && PhantomHunterOutfit.sellOffers(player).stream().anyMatch(o -> materials.contains(o.itemId()) || !reserved.contains(o.itemId()));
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
			if (((id == PhantomHunterOutfit.ammoId(player)) || shot(player, id))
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
		// Не хватило денег — расходники, оружие и поручение остаются в плане: в следующий раз они раньше новых желаний.
		final Set<Integer> later = new LinkedHashSet<>();
		limits.forEach((id, limit) ->
		{
			if (stock.containsKey(id) ? (limit <= 0) : ((limit == 0) && first.contains(id)))
			{
				later.add(id);
			}
		});
		limits.entrySet().removeIf(e -> e.getValue() <= 0);
		final Set<Integer> wanted = new LinkedHashSet<>(limits.keySet());
		wanted.addAll(later);
		plan.shopping(player, wanted);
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
					final long maxPrice = unitLimit(shot(player, id), need.getValue());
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
					if ((price > 0) && !preferOther(id, price, unitLimit(shot(player, id), limits.get(id))))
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
			final long proceeds = PhantomHunterOutfit.sellJunk(player, job.unsold(), reserved) + PhantomHunterOutfit.sellCheapGoods(player, job.unsold(), reserved);
			if (proceeds > 0)
			{
				job.receipts().add("sale " + proceeds);
			}
			// До покупок: со штрафом смерти новое оружие бьёт вполсилы (раздел 4.216).
			liftPenalty(player);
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
		final int second = PhantomHunterOutfit.secondShot(player);
		// Замеряем долю до обеих покупок. После первой в кошельке уже меньше, но на вторую её половина ещё отложена.
		final long share = second > 0 ? funds(player, PhantomHunterOutfit.shotToBuy(player), PhantomWallet.budget(player)) : 0;
		final long spirits = second > 0 ? funds(player, second, PhantomWallet.budget(player)) : 0;
		for (var need : needs(player).entrySet())
		{
			final int id = need.getKey();
			// Для новой потребности цену спрашиваем на месте. Старую договорённость не меняем.
			final long price = quotes.containsKey(id) ? quotes.get(id) : changed ? shop.unit(id) : 0;
			final var wallet = PhantomWallet.budget(player);
			final boolean shots = (id == second) || shot(player, id);
			final long budget = shots && (second > 0) ? Math.min(id == second ? spirits : share, free(wallet)) : funds(player, id, wallet);
			if ((price <= 0) || (!quotes.containsKey(id) && preferOther(id, price, unitLimit(shots, budget))))
			{
				continue;
			}
			final long count = Math.min(need.getValue() - PhantomHunterOutfit.count(player, id), budget / price);
			if (shots && (budget / price < PhantomHunterOutfit.RESTOCK_MIN))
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
