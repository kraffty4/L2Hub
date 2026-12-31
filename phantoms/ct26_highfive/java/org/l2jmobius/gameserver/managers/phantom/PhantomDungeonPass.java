// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.data.xml.TeleporterData;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.TeleportType;
import org.l2jmobius.gameserver.entity.actor.instance.DungeonGatekeeper;
import org.l2jmobius.gameserver.entity.actor.instance.SignsPriest;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Ticket;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Visitor;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Week;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombTravel.Route;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Site;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** Вход через штатных NPC. Отдельный экземпляр шага на каждого участника и каждый переход. */
final class PhantomDungeonPass
{
	enum Result
	{
		REFUSED, REQUESTED, MISMATCH, REPEATED
	}

	private final Player _actor;
	private final Npc _npc;
	private boolean _used;

	PhantomDungeonPass(Player actor, Npc npc)
	{
		_actor = actor;
		_npc = npc;
	}

	static Week week()
	{
		final SevenSigns signs = SevenSigns.getInstance();
		// В неделю соревнования перевес меняется после каждого взноса. Победитель
		// влияет на пропуск и льготу лишь после соревнования, при действии печатей.
		final int period = signs.getCurrentPeriod();
		final int winner = period == SevenSigns.PERIOD_SEAL_VALIDATION ? signs.getCabalHighestScore() : SevenSigns.CABAL_NULL;
		return new Week(signs.getCurrentCycle(), period, winner,
			signs.getSealOwner(SevenSigns.SEAL_AVARICE), signs.getSealOwner(SevenSigns.SEAL_GNOSIS));
	}

	static Visitor visitor(Player hunter)
	{
		final int objectId = hunter.getObjectId();
		final SevenSigns signs = SevenSigns.getInstance();
		return new Visitor(objectId, signs.getPlayerCabal(objectId), signs.getPlayerSeal(objectId));
	}

	static boolean admitted(Player hunter, Site site, Week period)
	{
		return visitor(hunter).gate(period, site.action(), "necro".equals(site.action()) ?
			FeatureConfig.ALT_SEVENSIGNS_OPEN_NECROPOLIS : FeatureConfig.ALT_SEVENSIGNS_OPEN_CATACUMBS);
	}

	private boolean present()
	{
		return _actor.isOnline() && !_actor.isAlikeDead() && !_actor.isTeleporting() &&
			(_actor.getInstanceId() == 0) && (_npc.getInstanceId() == 0) && _npc.isSpawned() && !_npc.isDead() &&
			_npc.canInteract(_actor) && PhantomHunterManager.getInstance().isHunter(_actor) &&
			!PhantomCompanionManager.living(_actor);
	}

	/** Обработчик жреца требует последнего собеседника. Не оставляем диалог открытым вместо прежнего. */
	private void request(String command)
	{
		_used = true;
		final Npc previous = _actor.getLastFolkNPC();
		_actor.setLastFolkNPC(_npc);
		try
		{
			_npc.onBypassFeedback(_actor, command);
		}
		finally
		{
			if (_actor.getLastFolkNPC() == _npc)
			{
				_actor.setLastFolkNPC(previous);
			}
		}
	}

	/** За отказ до передачи команды плата не взимается. Повторной платной попытки на этом шаге нет. */
	synchronized Result toShore(Route route, Ticket ticket)
	{
		if (_used)
		{
			return Result.REPEATED;
		}
		if (!(_npc instanceof SignsPriest) || (ticket == null) || !present() || _actor.isInCombat() || _actor.isIn7sDungeon())
		{
			return Result.REFUSED;
		}
		final long before = _actor.getAncientAdena();
		final Week now = week();
		if (!admitted(_actor, route.site(), now) || !ticket.valid(now, visitor(_actor), _npc.getId(), before, route.shore(), route.fares()))
		{
			return Result.REFUSED;
		}
		request(ticket.command());
		final long spent = before - _actor.getAncientAdena();
		if (spent == 0)
		{
			return Result.REFUSED;
		}
		// Успех перемещения проверяется по позиции после завершения телепорта.
		return spent == ticket.price() ? Result.REQUESTED : Result.MISMATCH;
	}

	/** Один запрос и контроль расхода. Даже бесплатную высадку потом сверяем по положению самого путника. */
	synchronized Result toLand(PhantomCatacombLand.Fare fare)
	{
		if (_used)
		{
			return Result.REPEATED;
		}
		if (!present() || _actor.isInCombat() || _actor.isIn7sDungeon() || (fare == null) || !fare.matches(_actor, _npc))
		{
			return Result.REFUSED;
		}
		final long before = _actor.getAdena();
		request("teleport " + TeleportType.NORMAL.name() + " " + fare.index());
		final long spent = before - _actor.getAdena();
		if ((spent < 0) || (spent > fare.maximum()))
		{
			return Result.MISMATCH;
		}
		final var point = fare.landing();
		if (!_actor.isTeleporting() && ((Math.hypot(point.x() - _actor.getX(), point.y() - _actor.getY()) > 256) ||
			(Math.abs(point.z() - _actor.getZ()) > 400)))
		{
			return spent == 0 ? Result.REFUSED : Result.MISMATCH;
		}
		return Result.REQUESTED;
	}

	/** На выходе другая неделя или смена победителя не должны запереть охотника внутри. */
	synchronized Result through(Site site, boolean enter, Week planned)
	{
		if (_used)
		{
			return Result.REPEATED;
		}
		final var gate = enter ? site.entrance() : site.exit();
		if (!(_npc instanceof DungeonGatekeeper) || (_npc.getId() != gate.id()) || !present() ||
			(_actor.isIn7sDungeon() == enter) || (enter && (_actor.isInCombat() || !week().equals(planned) || !admitted(_actor, site, planned))))
		{
			return Result.REFUSED;
		}
		final var holder = TeleporterData.getInstance().getHolder(_npc.getId(), TeleportType.OTHER.name());
		final var destination = ((holder == null) || holder.getLocations().isEmpty()) ? null : holder.getLocation(0);
		if ((destination == null) || (destination.getFeeCount() != 0) || (destination.getX() != gate.to().x()) ||
			(destination.getY() != gate.to().y()) || (destination.getZ() != gate.to().z()))
		{
			return Result.REFUSED;
		}
		request(enter ? site.action() + " 0" : "exit 0");
		return _actor.isIn7sDungeon() == enter ? Result.REQUESTED : Result.REFUSED;
	}
}
