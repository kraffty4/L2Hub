// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.DawnPriest;
import org.l2jmobius.gameserver.entity.actor.instance.DuskPriest;
import org.l2jmobius.gameserver.entity.actor.instance.SignsPriest;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Action;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Balance;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealAccount.Visit;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.Snapshot;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.Totals;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Диалог одного охотника с конкретным жрецом. За одно нажатие либо выплата, либо один цвет. */
final class PhantomSealDesk implements PhantomSealCounter.Desk
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSealDesk.class.getName());
	private static final int ANCIENT = 5575;
	private final Player _player;
	private final SignsPriest _priest;
	private final BooleanSupplier _owned;

	PhantomSealDesk(Player player, SignsPriest priest, BooleanSupplier owned)
	{
		_player = player;
		_owned = owned;
		_priest = priest;
	}

	static int side(SignsPriest priest)
	{
		return priest instanceof DawnPriest ? SevenSigns.CABAL_DAWN :
			priest instanceof DuskPriest ? SevenSigns.CABAL_DUSK : SevenSigns.CABAL_NULL;
	}

	private boolean present()
	{
		return _owned.getAsBoolean() && PhantomHuntersConfig.HUNTER_CATACOMBS && PhantomHuntersConfig.HUNTER_SEVEN_SIGNS &&
			(World.getPlayer(_player.getObjectId()) == _player) && PhantomCatacombRun.controlled(_player) &&
			!_player.isTeleporting() && !_player.isInCombat() && !_player.isInStoreMode() && !_player.isIn7sDungeon() &&
			_player.isInsideZone(ZoneId.TOWN) && !PhantomTownStop.needsReload(_player) && (_priest != null) &&
			_priest.isSpawned() && !_priest.isDead() && (_priest.getInstanceId() == 0) && _priest.canInteract(_player);
	}

	static PhantomSealStones carried(Player player)
	{
		return new PhantomSealStones(PhantomHunterOutfit.count(player, SevenSigns.SEAL_STONE_BLUE_ID),
			PhantomHunterOutfit.count(player, SevenSigns.SEAL_STONE_GREEN_ID),
			PhantomHunterOutfit.count(player, SevenSigns.SEAL_STONE_RED_ID));
	}

	@Override
	public Snapshot read()
	{
		if (!present())
		{
			return null;
		}
		final int id = _player.getObjectId();
		final var signs = SevenSigns.getInstance();
		synchronized (signs)
		{
			final int cabal = signs.getPlayerCabal(id);
			final var paid = signs.getStoneDeposit(id);
			if ((paid == null) || (cabal == SevenSigns.CABAL_NULL) || (cabal != side(_priest)))
			{
				return null;
			}
			final double score = signs.getCurrentStoneScore(cabal);
			if ((score < 0) || (score >= (1L << 53)) || (score != (long) score))
			{
				return null;
			}
			final var visit = new Visit(id, _priest.getObjectId(), side(_priest), signs.getCurrentCycle(), signs.getCurrentPeriod(),
				signs.getCabalHighestScore(), cabal, signs.getPlayerSeal(id), true);
			final var wallet = new Balance(carried(_player), _player.getAncientAdena(), signs.getPlayerAdenaCollect(id), signs.getPlayerContribScore(id));
			final var deposit = new PhantomSealStones(paid.blue(), paid.green(), paid.red());
			return new Snapshot(visit, new Totals(wallet, deposit, (long) score), FeatureConfig.ALT_MAXIMUM_PLAYER_CONTRIB);
		}
	}

	Step preview()
	{
		final Snapshot snapshot = read();
		if (snapshot == null)
		{
			return null;
		}
		// Старое вознаграждение отдельно. Если сумка полна, оставляем всё на счёте.
		if (snapshot.visit().period() == SevenSigns.PERIOD_COMPETITION)
		{
			return snapshot.preview(Action.CONTRIBUTE);
		}
		return snapshot.preview(snapshot.totals().wallet().owed() >= 3 ? Action.RECEIVE : Action.EXCHANGE);
	}

	@Override
	public boolean fits(Step step)
	{
		final long plus = step.after().purse() - step.before().purse();
		final var inv = _player.getInventory();
		return (plus == 0) || (inv.validateCapacityByItemId(ANCIENT, plus) && inv.validateWeightByItemId(ANCIENT, plus));
	}

	private static int item(PhantomSealStones stones)
	{
		if (stones.red() > 0)
		{
			return SevenSigns.SEAL_STONE_RED_ID;
		}
		return stones.green() > 0 ? SevenSigns.SEAL_STONE_GREEN_ID : SevenSigns.SEAL_STONE_BLUE_ID;
	}

	@Override
	public boolean post(Snapshot before, Step step, Totals expected) throws SQLException
	{
		final var signs = SevenSigns.getInstance();
		synchronized (_player)
		{
			synchronized (signs)
			{
				if (!PhantomSealBook.ready(signs, 0) || !before.equals(read()) || !step.equals(before.preview(step.action())) || !fits(step))
				{
					return false;
				}
				final var stones = step.give();
				final long take = stones.blue() + stones.green() + stones.red();
				final Item stack = stones.empty() ? null : _player.getInventory().getItemByItemId(item(stones));
				if ((take > 0) && ((stack == null) || (stack.getCount() < take)))
				{
					return false;
				}
				final long plus = step.after().purse() - step.before().purse();
				if ((step.action() != Action.RECEIVE) && ((SevenSigns.calcContributionScore(stones.blue(), stones.green(), stones.red()) != stones.score()) ||
					(SevenSigns.calcAncientAdenaReward(stones.blue(), stones.green(), stones.red()) != stones.score())))
				{
					return false;
				}
				final var book = new PhantomSealBook(this, before, step, expected);
				final boolean paid;
				try
				{
					paid = PhantomTownLedger.goods(_player, stack, take, plus == 0 ? 0 : ANCIENT, plus, book);
				}
				catch (RuntimeException e)
				{
					book.finish(false, true);
					throw e;
				}
				final boolean blocked = PhantomTownStop.needsReload(_player);
				final boolean done = book.finish(paid, blocked);
				if (!paid && !blocked)
				{
					return false;
				}
				final Snapshot actual = read();
				if (!done || (actual == null) || !expected.equals(actual.totals()))
				{
					throw new SQLException("Не сходится расчёт с жрецом " + _priest.getId());
				}
				if (step.action() == Action.CONTRIBUTE)
				{
					PhantomSevenSigns.getInstance().deposited(step.visit().cycle(), _player, step.give().score());
				}
				return true;
			}
		}
	}

	@Override
	public void uncertain(Step step, Exception reason)
	{
		LOGGER.log(Level.SEVERE, "PhantomSealDesk: reload owner=" + step.visit().player() + ", action=" + step.action(), reason);
		if (!PhantomTownStop.needsReload(_player))
		{
			PhantomStoreSafety.freeze(_player);
		}
	}
}
