// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.SpawnTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.CastleManorManager;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.mechanics.siege.manor.CropProcure;
import org.l2jmobius.gameserver.mechanics.siege.manor.Seed;
import org.l2jmobius.gameserver.mechanics.siege.manor.SeedProduction;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/** Поездка к управляющему, посев и сдача. Стоимость семян, запас, земля и награда принадлежат манору Mobius. */
final class PhantomManor extends PhantomHobbies.Trip
{
	private static final Logger LOG = Logger.getLogger(PhantomManor.class.getName());
	private static final int TOOL = 5125;
	private static final int[] MANAGERS = {35103, 35145, 35187, 35229, 35230, 35231, 35277, 35319, 35366, 35512, 35558, 35644, 35645, 36456};
	static PhantomHobbies.Buy buy;
	static PhantomHobbies.Sell sell;
	static volatile IntBinaryOperator area;
	private static volatile Set<Integer> _keep = Set.of();
	private static final String PAID = "L2HubManorPaid";
	private enum Step { BUY, TRAVEL, SOW, FIGHT, REAP, RETURN }
	private final Seed _seed;
	private final HuntSpot _spot;
	private Step _step;
	private Monster _target;
	private int _tries;
	private long _since;
	private long _wait;
	private long _fightSince;
	private int _harvest;
	private boolean _auto;

	private void fight(Monster target)
	{
		_auto = true;
		AutoUseTaskManager.getInstance().startAutoUseTask(player);
		PhantomCompanionManager.fight(player, target);
	}

	@Override
	void finish()
	{
		if (_auto)
		{
			AutoUseTaskManager.getInstance().stopAutoUseTask(player);
			_auto = false;
		}
	}
	private long _before;

	private PhantomManor(Player player, Merchant npc, Seed seed, HuntSpot spot, long now)
	{
		super(player, npc, now);
		_seed = seed;
		_spot = spot;
		set(spot == null ? Step.RETURN : Step.BUY, now);
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_MANOR && GeneralConfig.ALLOW_MANOR && (area != null);
	}

	static boolean keeps(int id)
	{
		return (id == TOOL) || _keep.contains(id);
	}

	/** Последнее утверждение планов манора (обычно 4:30) к этому времени. */
	static long approval(long now, int hour, int minute)
	{
		final Calendar at = Calendar.getInstance();
		at.setTimeInMillis(now);
		at.set(Calendar.HOUR_OF_DAY, hour);
		at.set(Calendar.MINUTE, minute);
		at.set(Calendar.SECOND, 0);
		at.set(Calendar.MILLISECOND, 0);
		if (at.getTimeInMillis() > now)
		{
			at.add(Calendar.DAY_OF_MONTH, -1);
		}
		return at.getTimeInMillis();
	}

	/** Утверждение прошло без сервера: Mobius план не оплатил, а остаток вечером вернул бы в казну деньги, которых из неё не брали. */
	static boolean owes(long settled, long approval, long started)
	{
		return (settled > 0) && (settled < approval) && (started > approval);
	}

	/** Замки людей не трогаем: их план и казна — дело хозяина. */
	private static void settle(CastleManorManager manor, long now)
	{
		if (!manor.isManorApproved())
		{
			return;
		}
		final long approval = approval(now, GeneralConfig.ALT_MANOR_APPROVE_TIME, GeneralConfig.ALT_MANOR_APPROVE_MIN);
		final GlobalVariablesManager vars = GlobalVariablesManager.getInstance();
		final long settled = vars.getLong(PAID, 0);
		if (settled >= approval)
		{
			return;
		}
		vars.set(PAID, approval);
		if (!owes(settled, approval, ManagementFactory.getRuntimeMXBean().getStartTime()))
		{
			return;
		}
		for (var castle : CastleManager.getInstance().getCastles())
		{
			final int id = castle.getResidenceId();
			final var owner = castle.getOwner();
			if ((owner == null) || !PhantomHunterClans.isHunterClan(owner) || PhantomClanPower.hasLiving(owner))
			{
				continue;
			}
			synchronized (manor)
			{
				final long cost = manor.getManorCost(id, true);
				if (cost < 1)
				{
					continue;
				}
				if (castle.getTreasury() >= cost)
				{
					castle.addToTreasuryNoTax(-cost);
				}
				else
				{
					manor.setNextSeedProduction(new ArrayList<>(), id);
					manor.setNextCropProcure(new ArrayList<>(), id);
				}
				LOG.info("PhantomManor: castle " + id + " settles the plan approved while the server was off, cost " + cost + ", treasury " + castle.getTreasury());
			}
		}
	}

	/** Нормы только пустого плана клана без людей. Казну списывает сам CastleManorManager при утверждении. */
	static void plan()
	{
		final CastleManorManager manor = CastleManorManager.getInstance();
		if (_keep.isEmpty())
		{
			final Set<Integer> keep = new HashSet<>(manor.getSeedIds());
			keep.addAll(manor.getCropIds());
			_keep = Set.copyOf(keep);
		}
		settle(manor, System.currentTimeMillis());
		if (!manor.isModifiablePeriod())
		{
			return;
		}
		ThreadPool.execute(() ->
		{
			for (var castle : CastleManager.getInstance().getCastles())
			{
				final int id = castle.getResidenceId();
				final var owner = castle.getOwner();
				if ((owner == null) || !PhantomHunterClans.isHunterClan(owner) || PhantomClanPower.hasLiving(owner) || !manor.getSeedProduction(id, true).isEmpty() || !manor.getCropProcure(id, true).isEmpty())
				{
					continue;
				}
				long left = castle.getTreasury() / 10;
				final List<SeedProduction> seeds = new ArrayList<>();
				final List<CropProcure> crops = new ArrayList<>();
				for (Seed seed : manor.getSeedsForCastle(id).stream().sorted(Comparator.comparingInt(Seed::getSeedId)).toList())
				{
					final int price = seed.getSeedReferencePrice();
					final long offer = Math.min(seed.getCropMaxPrice(), 3L * seed.getCropReferencePrice());
					final int amount = Math.min(30, Math.min(seed.getSeedLimit(), seed.getCropLimit() / 3));
					final long cost = amount * (price + (3 * offer));
					if (seed.isAlternative() || (amount < 1) || (price <= 0) || (offer <= 0) || (cost > left) || crops.stream().anyMatch(c -> c.getId() == seed.getCropId()))
					{
						continue;
					}
					left -= cost;
					seeds.add(new SeedProduction(seed.getSeedId(), amount, price, amount));
					crops.add(new CropProcure(seed.getCropId(), amount * 3, 1, amount * 3, offer));
				}
				synchronized (manor)
				{
					if (enabled() && !seeds.isEmpty() && manor.isModifiablePeriod() && (castle.getOwner() == owner) && !PhantomClanPower.hasLiving(owner) && owner.getWarehouse().validateCapacity(crops.size()) && manor.getSeedProduction(id, true).isEmpty() && manor.getCropProcure(id, true).isEmpty())
					{
						manor.setNextSeedProduction(seeds, id);
						manor.setNextCropProcure(crops, id);
						LOG.info("PhantomManor: castle " + id + " planned " + seeds.size() + " seeds, cost " + manor.getManorCost(id, true));
					}
				}
			}
		});
	}

	static PhantomManor choose(Player player, long now)
	{
		final CastleManorManager manor = CastleManorManager.getInstance();
		if (manor.isUnderMaintenance())
		{
			return null;
		}
		PhantomManor best = null;
		// Выбор вызывается под общим замком. Определяем землю подходящих спотов один раз за поездку.
		java.util.Map<Integer, List<HuntSpot>> land = null;
		for (int id : MANAGERS)
		{
			for (var spawn : SpawnTable.getInstance().getSpawns(id))
			{
				if (!(spawn.getLastSpawn() instanceof Merchant npc) || !npc.isSpawned() || (npc.getInstanceId() != 0) || (npc.getCastle() == null))
				{
					continue;
				}
				final int castle = npc.getCastle().getResidenceId();
				if ((castle <= 0) || (npc.getTemplate().getParameters().getInt("manor_id", -1) != castle))
				{
					continue;
				}
				for (CropProcure crop : manor.getCropProcure(castle, false))
				{
					final Seed seed = manor.getSeedByCrop(crop.getId(), castle);
					if ((seed == null) || (crop.getAmount() < 1) || (crop.getPrice() <= 0))
					{
						continue;
					}
					final Item held = player.getInventory().getItemByItemId(crop.getId());
					if ((held != null) && enough(crop, Math.min(held.getCount(), crop.getAmount())))
					{
						return new PhantomManor(player, npc, seed, null, now);
					}
				}
				for (SeedProduction line : manor.getSeedProduction(castle, false))
				{
					final Seed seed = manor.getSeed(line.getId());
					if ((seed == null) || (seed.getCastleId() != castle) || (Math.abs(seed.getLevel() - player.getLevel()) > 5) || (line.getPrice() <= 0) || (line.getAmount() < 1) || (line.getPrice() > PhantomHunterOutfit.freeAdena(player) / 8))
					{
						continue;
					}
					final CropProcure crop = manor.getCropProcure(castle, seed.getCropId(), false);
					if ((crop == null) || !enough(crop, crop.getAmount()) || ((best != null) && (player.calculateDistance2D(best.npc) <= player.calculateDistance2D(npc))))
					{
						continue;
					}
					if (land == null)
					{
						land = new java.util.HashMap<>();
						for (HuntSpot s : HuntSpotData.getInstance().getSpots())
						{
							if ((s.min <= player.getLevel() + 3) && (s.max >= player.getLevel() - 3))
							{
								land.computeIfAbsent(area.applyAsInt(s.entry.getX(), s.entry.getY()), k -> new ArrayList<>()).add(s);
							}
						}
					}
					final HuntSpot spot = land.getOrDefault(castle, List.of()).stream().min(Comparator.comparingInt(s -> Math.abs(s.level - seed.getLevel()))).orElse(null);
					if (spot != null)
					{
						best = new PhantomManor(player, npc, seed, spot, now);
					}
				}
			}
		}
		return best;
	}

	private static boolean enough(CropProcure crop, long count)
	{
		final Seed seed = CastleManorManager.getInstance().getSeedByCrop(crop.getId());
		if ((seed == null) || (count <= 0) || (crop.getPrice() <= 0))
		{
			return false;
		}
		final var reward = ItemData.getInstance().getTemplate(seed.getReward(crop.getReward()));
		return (reward != null) && (reward.getReferencePrice() > 0) && (count > ((reward.getReferencePrice() - 1L) / crop.getPrice()));
	}

	@Override
	String stage()
	{
		return _step.name();
	}

	private void set(Step step, long now)
	{
		_step = step;
		_since = now;
	}

	private Item item(int id)
	{
		return player.getInventory().getItemByItemId(id);
	}

	private boolean shop(long now)
	{
		final int id = _seed.getCastleId();
		final CastleManorManager manor = CastleManorManager.getInstance();
		if (manor.isUnderMaintenance())
		{
			return false;
		}
		if (!near())
		{
			return approach(now);
		}
		final Npc old = player.getLastFolkNPC();
		player.setLastFolkNPC(npc);
		try
		{
			if (_step == Step.RETURN)
			{
				final Item held = item(_seed.getCropId());
				final CropProcure crop = manor.getCropProcure(id, _seed.getCropId(), false);
				if ((held != null) && (crop != null))
				{
					final long amount = Math.min(held.getCount(), crop.getAmount());
					if (enough(crop, amount))
					{
						final long before = held.getCount();
						sell.sell(player, id, held, amount);
						final Item rest = item(_seed.getCropId());
						LOG.info("PhantomManor: " + player.getName() + " delivered " + (before - (rest == null ? 0 : rest.getCount())) + " crop " + crop.getId());
					}
				}
				return false;
			}
			final SeedProduction line = manor.getSeedProduct(id, _seed.getSeedId(), false);
			if ((line == null) || (line.getAmount() <= 0) || (line.getPrice() <= 0))
			{
				return false;
			}
			final long before = player.getAdena();
			if (item(TOOL) == null)
			{
				final var stall = new PhantomTownRetail.Stall((Merchant) npc, List.of(300000 + npc.getId()));
				if (stall.deal(player, TOOL, stall.unit(TOOL), 1, PhantomHunterOutfit.freeAdena(player) / 4) == null)
				{
					return false;
				}
			}
			if (item(_seed.getSeedId()) == null)
			{
				final long count = Math.min(8, Math.min(line.getAmount(), PhantomHunterOutfit.freeAdena(player) / 4 / line.getPrice()));
				if (count > 0)
				{
					buy.buy(player, id, _seed.getSeedId(), count);
				}
			}
			spent += before - player.getAdena();
			set(Step.TRAVEL, now);
			return item(_seed.getSeedId()) != null;
		}
		finally
		{
			player.setLastFolkNPC(old);
		}
	}

	private boolean use(int id)
	{
		final Item item = item(id);
		final var handler = item == null ? null : ItemHandler.getInstance().getHandler(item.getEtcItem());
		if ((handler == null) || (_target == null))
		{
			return false;
		}
		player.setTarget(_target);
		return handler.onItemUse(player, item, false);
	}

	@Override
	boolean step(long now)
	{
		final Monster enemy = PhantomFishing.threat(player);
		if (enemy != null)
		{
			if (_fightSince == 0)
			{
				_fightSince = now;
			}
			fight(enemy);
			return true;
		}
		if (_fightSince != 0)
		{
			_since += now - _fightSince;
			_fightSince = 0;
		}
		if (now < _wait)
		{
			return true;
		}
		if ((now - _since) > 120000)
		{
			if ((_step == Step.RETURN) || (_step == Step.BUY) || player.isInCombat())
			{
				return false;
			}
			set(Step.RETURN, now);
		}
		switch (_step)
		{
			case BUY, RETURN ->
			{
				return shop(now);
			}
			case TRAVEL ->
			{
				if (player.calculateDistance3D(_spot.entry) > 600)
				{
					return ride(_spot.entry, now);
				}
				if (MapRegionData.getInstance().getAreaCastle(player) != _seed.getCastleId())
				{
					return false;
				}
				set(Step.SOW, now);
			}
			case SOW ->
			{
				if ((_tries >= 8) || (item(_seed.getSeedId()) == null) || ((now - since) > 720000))
				{
					set(Step.RETURN, now);
					return true;
				}
				if ((_target == null) || _target.isDead() || !_target.isSpawned() || _target.isSeeded() || _target.isInCombat())
				{
					_target = World.getVisibleObjectsInRange(player, Monster.class, 1700).stream().filter(m -> !m.isDead() && !m.isRaid() && !m.isInCombat() && !m.isSeeded() && m.getTemplate().canBeSown() && (Math.abs(m.getLevel() - player.getLevel()) <= 5) && (Math.abs(m.getLevel() - _seed.getLevel()) <= 5) && (MapRegionData.getInstance().getAreaCastle(m) == _seed.getCastleId()) && GeoEngine.getInstance().canSeeTarget(player, m)).min(Comparator.comparingDouble(m -> player.calculateDistance3D(m))).orElse(null);
				}
				if (_target == null)
				{
					set(Step.RETURN, now);
				}
				else if (player.calculateDistance3D(_target) > 65)
				{
					PhantomHunterManager.runTo(player, _target.getLocation());
				}
				else
				{
					_tries++;
					if (use(_seed.getSeedId()))
					{
						set(Step.FIGHT, now);
						_wait = now + 1800;
					}
					else
					{
						_target = null;
					}
				}
			}
			case FIGHT ->
			{
				if (_target.isDead() || !_target.isSpawned())
				{
					_harvest = 0;
					final Item original = item(_seed.getCropId());
					_before = original == null ? 0 : original.getCount();
					set(Step.REAP, now);
				}
				else
				{
					fight(_target);
				}
			}
			case REAP ->
			{
				final Item crop = item(_seed.getCropId());
				if (((crop == null) || (crop.getCount() <= _before)) && (_harvest < 3) && _target.isSpawned() && _target.isDead() && _target.isSeeded() && (_target.getSeederId() == player.getObjectId()))
				{
					if (player.calculateDistance3D(_target) > 65)
					{
						PhantomHunterManager.runTo(player, _target.getLocation());
						return true;
					}
					_harvest++;
					use(TOOL);
					_wait = now + 1800;
					return true;
				}
				_target = null;
				set(Step.SOW, now);
			}
		}
		return true;
	}
}
