// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.DungeonGatekeeper;
import org.l2jmobius.gameserver.entity.teleporter.TeleportLocation;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.InstanceManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomAlts.Session;
import org.l2jmobius.gameserver.managers.phantom.PhantomAltsModel.Right;

/** Вызванные герои входят вместе с группой только по правилам самого подземелья. */
public final class PhantomAltsTravel
{
	private static final Logger LOGGER = Logger.getLogger(PhantomAltsTravel.class.getName());

	private PhantomAltsTravel()
	{
	}

	private static boolean together(Session session, Player leader, Player hero)
	{
		final var party = leader.getParty();
		return (session.owner == leader) && (session.hero == hero) && (session.party != null) && (party == session.party) &&
			party.isLeader(leader) && (hero.getParty() == party) && (session.ending == null) && (session.failSince == 0);
	}

	/** Вызывается под замком этого героя, до действий его ИИ. */
	static boolean admitted(Session session, Player leader, Player hero)
	{
		if (PhantomAlts.forbidden(leader) || PhantomAlts.forbidden(hero))
		{
			return false;
		}
		final int room = leader.getInstanceId();
		if (room != hero.getInstanceId())
		{
			return false;
		}
		if (room != 0)
		{
			// Список заполняет сценарий только после проверок. Совпадения номера инстанса недостаточно.
			final var world = InstanceManager.getInstance().getWorld(room);
			return !leader.isIn7sDungeon() && !hero.isIn7sDungeon() && together(session, leader, hero) &&
				(world != null) && world.isAllowed(leader) && world.isAllowed(hero);
		}
		if (leader.isIn7sDungeon() || hero.isIn7sDungeon())
		{
			return session.passedGate && leader.isIn7sDungeon() && hero.isIn7sDungeon() && together(session, leader, hero);
		}
		session.passedGate = false;
		return !leader.isInsideZone(ZoneId.NO_SUMMON_FRIEND) && !hero.isInsideZone(ZoneId.NO_SUMMON_FRIEND);
	}

	/** В этих местах нельзя догонять лидера прыжком сквозь двери, этажи и стены. */
	static boolean canCatchUp(Session session, Player hero, Player leader)
	{
		if (!PhantomAlts.unfit(hero) && !PhantomAlts.unfit(leader))
		{
			return true;
		}
		session.ending = tr("сюда ему нельзя");
		return false;
	}

	/** Свежие права нужны до входа. Проверка на тике может отставать на полминуты. */
	private static boolean ready(Session session, Player leader, Player hero)
	{
		if (!PhantomAlts.enabled() || !together(session, leader, hero) || (PhantomAlts.session(hero) != session) ||
			!hero.isOnline() || hero.isAlikeDead() || hero.isTeleporting() || hero.isInDuel() || hero.isInStoreMode() ||
			(hero.getPvpFlag() != 0) || (hero.getKarma() > 0) || hero.isCursedWeaponEquipped() ||
			PhantomAlts.forbidden(leader) || PhantomAlts.forbidden(hero) ||
			(hero.getInstanceId() != 0) || (leader.getInstanceId() != 0))
		{
			return false;
		}
		try
		{
			final var rights = PhantomAlts.rights(PhantomAlts.settings(), session.row);
			return rights.contains(Right.SUMMON) && rights.contains(Right.PARTY);
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, "Alts: could not verify admission.", e);
			return false;
		}
	}

	/** Дополнительная проверка перед созданием новой Камалоки. Уровень и срок повторного входа проверяет её сценарий. */
	public static boolean mayEnter(Player leader, Player member)
	{
		final Session session = PhantomAlts.session(member);
		if ((session == null) || (session.owner == null))
		{
			return true;
		}
		if (!session.lock.tryLock())
		{
			return false;
		}
		try
		{
			return ready(session, leader, member) && !leader.isIn7sDungeon() && !member.isIn7sDungeon() &&
				(InstanceManager.getInstance().getPlayerWorld(member) == null);
		}
		finally
		{
			session.lock.unlock();
		}
	}

	/** Сюда попадаем только если привратник действительно перенёс игрока. Герой просит тот же бесплатный переход у того же NPC. */
	public static void through(DungeonGatekeeper npc, Player leader, String command, TeleportLocation destination)
	{
		if (PhantomAlts.isCalled(leader) || (destination.getFeeCount() != 0) ||
			(!"cata 0".equals(command) && !"necro 0".equals(command) && !"exit 0".equals(command)))
		{
			return;
		}
		final boolean enter = !"exit 0".equals(command);
		for (Session session : PhantomAlts.of(leader))
		{
			if (!session.lock.tryLock())
			{
				continue;
			}
			try
			{
				final Player hero = session.hero;
				if ((hero == null) || (session.ending != null))
				{
					continue;
				}
				if (ready(session, leader, hero) && npc.canInteract(hero) && (hero.isIn7sDungeon() != enter) &&
					(enter || session.passedGate))
				{
					npc.onBypassFeedback(hero, command);
					if (hero.isIn7sDungeon() == enter)
					{
						session.passedGate = enter;
						continue;
					}
				}
				session.ending = tr("сюда ему нельзя");
			}
			finally
			{
				session.lock.unlock();
			}
		}
	}
}
