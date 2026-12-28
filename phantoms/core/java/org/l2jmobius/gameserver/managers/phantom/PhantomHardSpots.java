// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/** Осторожность одиночек на групповых спотах. Общая память только на время работы сервера. */
final class PhantomHardSpots
{
	private static final long MEMORY = 300000;
	private static final int PARTY_MARGIN = 3;
	private static final int STEP = 500;
	private static final double[] TURNS = {0, Math.PI / 4, -Math.PI / 4};
	// Ключ — конкретная точка из HuntSpotData: одинаковые названия бывают даже на разных этажах.
	private static final Map<HuntSpot, Long> DANGER = new ConcurrentHashMap<>();

	private PhantomHardSpots()
	{
	}

	/** Из события смерти знаем настоящего убийцу. В дороге не приписываем смерть далёкой цели маршрута. */
	static void killed(Player player, HuntSpot spot, Monster killer, long now)
	{
		if ((spot == null) || killer.isRaid() || (player.getInstanceId() != 0) || (Math.abs(player.getZ() - spot.entry.getZ()) > 400)
			|| (player.calculateDistance2D(spot.entry) > (spot.radius * 1.3)))
		{
			return;
		}
		DANGER.entrySet().removeIf(entry -> entry.getValue() <= now);
		DANGER.merge(spot, now + MEMORY, Math::max);
	}

	/** Куда сейчас не идти: стая у входа ({@link PhantomPacks}) или групповой и опасный спот. Метка party — рекомендация гайда: соло нужен запас над верхом диапазона, в группе выбор прежний. */
	static boolean avoid(Player player, HuntSpot spot, long now)
	{
		return PhantomPacks.avoid(player, spot) || (PhantomHuntersConfig.HUNTER_HARD_SPOTS && !player.isInParty()
			&& ((spot.suits("party") && (player.getLevel() < (spot.max + PARTY_MARGIN))) || (DANGER.getOrDefault(spot, 0L) > now)));
	}

	/** Двое вровень, трое чуть слабее, большая пачка или чемпион с подмогой. */
	static boolean tooMany(int level, int count, int highest, boolean champion)
	{
		return (count >= 2) && (champion || (highest >= level) || ((count >= 3) && (highest >= (level - 3))) || (count >= 5));
	}

	/** На одного охотника. После двух отходов остаёмся в бою, даже если пачка догнала. */
	static final class Retreat
	{
		private static final int LIMIT = 2;
		private static final long CHECK_INTERVAL = 4000;
		private static final long STEP_INTERVAL = 8000;
		private static final long QUIET = 12000;
		/** На 500 единиц хватает и медленному; застрял — дальше обычный бой. */
		private static final long HOLD = 5000;
		private long _nextCheck;
		private long _quietSince;
		private long _holdUntil;
		private int _steps;

		void reset()
		{
			_holdUntil = 0;
			_nextCheck = 0;
			_quietSince = 0;
			_steps = 0;
		}

		/** Ещё отходит: автобой пока не включать. Дошёл, остановлен или вышло время — бой как обычно. */
		boolean holds(boolean moving, long now)
		{
			if (!moving || (now >= _holdUntil))
			{
				_holdUntil = 0;
				return false;
			}
			return true;
		}

		Location step(Player player, boolean inCombat, long now)
		{
			if (!inCombat)
			{
				// Остановка автобоя при отходе сама может снять боевой флаг на несколько тиков.
				if (_quietSince == 0)
				{
					_quietSince = now;
				}
				else if ((now - _quietSince) >= QUIET)
				{
					_steps = 0;
				}
				return null;
			}
			_quietSince = 0;
			if ((_steps >= LIMIT) || (now < _nextCheck))
			{
				return null;
			}
			final Location away = escape(player);
			_nextCheck = now + (away == null ? CHECK_INTERVAL : STEP_INTERVAL);
			if (away != null)
			{
				_steps++;
				_holdUntil = now + HOLD;
			}
			return away;
		}
	}

	/** Только реальная цель атакующих мобов. Если отход невозможен, автобой продолжает отбиваться. */
	static Location escape(Player player)
	{
		final var target = player.getTarget();
		if (player.isInParty() || player.isSitting() || player.isCastingNow() || player.isInDuel() || player.isInOlympiadMode()
			|| player.isOnEvent() || (player.getInstanceId() != 0) || ((target != null) && target.isPlayable()))
		{
			return null;
		}

		int count = 0;
		int highest = 0;
		boolean champion = false;
		double dx = 0;
		double dy = 0;
		final int px = player.getX();
		final int py = player.getY();
		final int pz = player.getZ();
		for (Monster mob : World.getVisibleObjectsInRange(player, Monster.class, 900))
		{
			if (mob.isAlikeDead() || mob.isRaid() || (PhantomHunterOutfit.victimOf(mob) != player)
				|| (!mob.isInCombat() && (mob.getAI().getIntention() != Intention.ATTACK)))
			{
				continue;
			}
			count++;
			highest = Math.max(highest, mob.getLevel());
			champion |= mob.isChampion();
			// Единичные векторы: один дальний стрелок не должен перевесить всю пачку рядом.
			final double distance = Math.max(1, player.calculateDistance2D(mob));
			dx += (px - mob.getX()) / distance;
			dy += (py - mob.getY()) / distance;
		}
		if (!tooMany(player.getLevel(), count, highest, champion))
		{
			return null;
		}
		final double direction = Math.atan2(dy, dx);
		final GeoEngine geo = GeoEngine.getInstance();
		for (double turn : TURNS)
		{
			final int x = px + (int) (Math.cos(direction + turn) * STEP);
			final int y = py + (int) (Math.sin(direction + turn) * STEP);
			final int z = geo.getHeight(x, y, pz);
			if ((Math.abs(z - pz) <= 150) && PhantomCompat.canMoveToTarget(geo, px, py, pz, x, y, z, player.getInstanceId()))
			{
				return new Location(x, y, z);
			}
		}
		return null;
	}
}
