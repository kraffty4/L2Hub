// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.SignsPriest;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomSealCounter.Result;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** По делам у жреца пешка идёт одна. Другой визит в это же время её занять не может. */
final class PhantomSealVisit
{
	private static final Logger LOG = Logger.getLogger(PhantomSealVisit.class.getName());
	private final Player _player;
	private final SignsPriest _priest;
	private final PhantomSealDesk _desk;
	private final PhantomCatacombFare.Week _week;
	private final PhantomCatacombWalk _walk = new PhantomCatacombWalk();
	private final CompletableFuture<List<Point>> _path = new CompletableFuture<>();
	private final long _until;
	private CompletableFuture<Result> _result;
	private int _served;
	private volatile boolean _cancelled;

	private PhantomSealVisit(Player player, SignsPriest priest, PhantomCatacombFare.Week week, long now)
	{
		_player = player;
		_priest = priest;
		_week = week;
		_desk = new PhantomSealDesk(player, priest, this::valid);
		_until = now + 180000;
		if (priest.canInteract(player))
		{
			_path.complete(List.of());
			return;
		}
		final Point from = PhantomCatacombWalk.position(player);
		final Point to = PhantomCatacombSurvey.point(priest);
		ThreadPool.execute(() ->
		{
			try
			{
				_path.complete(PhantomCatacombLand.walk(new PhantomCatacombGeo(), from, to, 70));
			}
			catch (RuntimeException e)
			{
				LOG.log(Level.WARNING, "Catacombs: priest route", e);
				_path.complete(null);
			}
		});
	}

	static PhantomSealVisit ask(Player player, List<Route> routes, long now)
	{
		final var signs = SevenSigns.getInstance();
		final int id = player.getObjectId();
		final int side = signs.getPlayerCabal(id);
		if ((side == SevenSigns.CABAL_NULL) || !PhantomTownSchema.enabled() || PhantomTownStop.needsReload(player))
		{
			return null;
		}
		final var week = PhantomDungeonPass.week();
		final var stones = PhantomSealDesk.carried(player);
		final int owed = signs.getPlayerAdenaCollect(id);
		if (week.period() == SevenSigns.PERIOD_COMPETITION)
		{
			if (stones.contribution(FeatureConfig.ALT_MAXIMUM_PLAYER_CONTRIB, signs.getPlayerContribScore(id), owed).empty())
			{
				return null;
			}
		}
		else if (!week.validation() || (week.winner() != side) || ((owed < 3) && stones.empty()))
		{
			return null;
		}
		final var priests = PhantomCatacombSurvey.priests(player, routes, side);
		return priests.isEmpty() ? null : new PhantomSealVisit(player, priests.getFirst(), week, now);
	}

	private boolean valid()
	{
		return !_cancelled && !_player.isInParty() && _week.equals(PhantomDungeonPass.week());
	}

	void cancel()
	{
		_cancelled = true;
	}

	/** true, пока нужно оставить пешку в покое. Поиск пути и запись не задерживают общий тик. */
	boolean drive(long now, boolean enabled)
	{
		if (!enabled || (now >= _until) || !PhantomCatacombRun.controlled(_player) ||
			!_priest.isSpawned() || _priest.isDead() || !valid())
		{
			cancel();
		}
		if (_result != null)
		{
			if (!_result.isDone())
			{
				return true;
			}
			final Result last = _result.getNow(null);
			_result = null;
			if (last != Result.PAID)
			{
				return false;
			}
			_served++;
		}
		// Выплата и три цвета. После отказа следующий цвет не запрашиваем.
		if (_cancelled || (_served >= 4) || PhantomTownStop.needsReload(_player))
		{
			return false;
		}
		if (!_path.isDone())
		{
			return true;
		}
		if (!_priest.canInteract(_player))
		{
			final List<Point> points = _path.getNow(null);
			return (_served == 0) && (points != null) && !_player.isInCombat() &&
				(_walk.go(_player, points, false, now) == PhantomCatacombWalk.Move.MOVING);
		}
		if (_player.isMoving() || _player.isCastingNow())
		{
			return true;
		}
		final var result = new CompletableFuture<Result>();
		_result = result;
		ThreadPool.execute(() ->
		{
			try
			{
				final var step = _desk.preview();
				if (step == null)
				{
					result.complete(Result.REFUSED);
					return;
				}
				final Result status = PhantomSealCounter.serve(_desk, step);
				LOG.info("Catacombs: priest=" + _priest.getId() + ", actor=" + step.visit().player() + ", " + step.action() +
					", " + step.give() + ", wallet=" + step.before().purse() + ", deferred=" + step.before().owed() + ", " + status);
				result.complete(status);
			}
			catch (RuntimeException e)
			{
				LOG.log(Level.WARNING, "Catacombs: priest visit", e);
				result.complete(Result.REFUSED);
			}
		});
		return true;
	}
}
