// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.logging.Logger;

import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombProvision.Dive;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombProvision.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Breath;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombSwim.Passage;
import org.l2jmobius.gameserver.mechanics.stats.Stat;

/** Снаряжение охотника перед подходом к воде. В пути флакон можно потратить только на суше. */
final class PhantomCatacombKit
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCatacombKit.class.getName());
	private static final int BOTTLE = PhantomCatacombProvision.BLESS_OF_EVA;
	private static final int EFFECT = 2076;
	// High Five, 02000-02099.xml, эффект Buff умения Bless of Eva.
	private static final int FACTOR = 5;

	private PhantomCatacombKit()
	{
	}

	static long bottles(Player hunter)
	{
		return PhantomHunterOutfit.count(hunter, BOTTLE);
	}

	static boolean ready(Player hunter)
	{
		return ready(hunter, false);
	}

	// Снаружи у привратника ещё могут бить. Ожидание конца боя там не даёт начать обратный заплыв.
	private static boolean ready(Player hunter, boolean returning)
	{
		return hunter.isOnline() && !hunter.isAlikeDead() && !hunter.isTeleporting() && (returning || !hunter.isInCombat()) &&
			(hunter.getInstanceId() == 0) && !hunter.isInWater() && !hunter.isInsideZone(ZoneId.WATER) &&
			PhantomHunterManager.getInstance().isHunter(hunter) && !PhantomGuests.is(hunter) &&
			!PhantomCompanionManager.living(hunter) && !PhantomHunterLoot.hasHumanParty(hunter);
	}

	/** Дыхание в мс как в Player.startWaterTask. Положительный эффект считаем только пока он действует. */
	static Breath breath(Player hunter)
	{
		final long basic = (int) (60000 * (hunter.getBaseTemplate().getBaseBreath() / 100d));
		final long now = (int) (60000 * (hunter.calcStat(Stat.BREATH, hunter.getBaseTemplate().getBaseBreath()) / 100d));
		final var buff = hunter.getEffectList().getBuffInfoBySkillId(EFFECT);
		// getTime() округляет прошедшие секунды вниз.
		final long left = (buff == null) || !buff.isInUse() || buff.isRemoved() ? 0 : Math.max(0, buff.getTime() - 1) * 1000L;
		final double speed = hunter.isRunning() ? hunter.getSwimRunSpeed() : hunter.getSwimWalkSpeed();
		return new Breath(speed, Math.min(basic, now), now, left);
	}

	private static long duration()
	{
		final var skill = SkillData.getInstance().getSkill(EFFECT, 1);
		return skill == null ? 0 : skill.getAbnormalTime() * 1000L;
	}

	static Order plan(Player hunter, Passage passage, long tick)
	{
		final Breath air = breath(hunter);
		return PhantomCatacombProvision.outward(air, passage, tick, bottles(hunter), air.normal() * FACTOR, duration());
	}

	record Purchase(int hunterId, long previous, int count, long unit, long fare)
	{
		/** Повторный вызов со старым снимком уже не подходит. Сверка под замком охотника перед списанием. */
		boolean pay(Player hunter, Passage passage, long tick)
		{
			if (!equals(quote(hunter, passage, tick, fare)) || (count <= 0))
			{
				return false;
			}
			final long balance = hunter.getAdena();
			final long price = Math.multiplyExact(unit, count);
			if (!PhantomCompat.reduceAdena(hunter, ItemProcessType.BUY, price, hunter, false))
			{
				return false;
			}
			try
			{
				PhantomCompat.addItem(hunter, ItemProcessType.BUY, BOTTLE, count, hunter);
			}
			finally
			{
				final long actual = bottles(hunter);
				if ((actual == previous) && (hunter.getAdena() == (balance - price)))
				{
					PhantomCompat.addAdena(hunter, ItemProcessType.BUY, price, hunter, false);
				}
				if ((actual != (previous + count)) || (hunter.getAdena() != (balance - price)))
				{
					LOGGER.warning("Catacombs: bottle purchase mismatch for " + hunterId + ", adena " + balance + " -> " +
						hunter.getAdena() + ", bottles " + previous + " -> " + actual);
				}
			}
			return (bottles(hunter) == (previous + count)) && (hunter.getAdena() == (balance - price));
		}
	}

	/** Сохраняем запас на профессию, дорогу, клан, соски и боеприпасы, отдельно плату за выбранный перелёт. */
	static Purchase quote(Player hunter, Passage passage, long tick, long fare)
	{
		if (!ready(hunter) || !hunter.isInsideZone(ZoneId.TOWN) || hunter.isIn7sDungeon() || (fare < 0))
		{
			return null;
		}
		final Order order = plan(hunter, passage, tick);
		final var item = ItemData.getInstance().getTemplate(BOTTLE);
		if ((order == null) || (item == null) || !item.isStackable())
		{
			return null;
		}
		final long stock = bottles(hunter);
		final long unit = PhantomHunterOutfit.price(BOTTLE);
		final long free = PhantomWallet.budget(hunter).market(true);
		if (!order.affordable(free, fare, unit))
		{
			return null;
		}
		if ((order.buy() > 0) && (((stock == 0) && !hunter.getInventory().validateCapacity(1)) ||
			!hunter.getInventory().validateWeight((long) item.getWeight() * order.buy())))
		{
			return null;
		}
		return new Purchase(hunter.getObjectId(), stock, order.buy(), unit, fare);
	}

	/** Вызывается на суше. После USE обязательно дождаться появления эффекта и проверить новый запас дыхания. */
	static Dive prepare(Player hunter, Passage passage, long tick, boolean returning)
	{
		if (!ready(hunter, returning) || hunter.isCastingNow() || hunter.isMoving())
		{
			return Dive.STOP;
		}
		if (returning)
		{
			final Breath air = breath(hunter);
			return PhantomCatacombProvision.home(air, passage.back(), tick, bottles(hunter), air.normal() * FACTOR, duration());
		}
		final Order order = plan(hunter, passage, tick);
		if ((order != null) && order.ready())
		{
			return Dive.READY;
		}
		return PhantomCatacombProvision.canUse(order, bottles(hunter)) ? Dive.USE : Dive.STOP;
	}

	static boolean drink(Player hunter, Passage passage, long tick, boolean returning)
	{
		if (prepare(hunter, passage, tick, returning) != Dive.USE)
		{
			return false;
		}
		final var potion = hunter.getInventory().getItemByItemId(BOTTLE);
		if ((potion == null) || !potion.isEtcItem())
		{
			return false;
		}
		final var handler = ItemHandler.getInstance().getHandler(potion.getEtcItem());
		return (handler != null) && handler.onItemUse(hunter, potion, false);
	}
}
