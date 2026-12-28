// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;

/**
 * Обход одиночки к мобу за препятствием (раздел 4.83, {@code PhantomHunterManager.detours}): к кому идёт, какой дорогой, от кого отказался. Ведущий пачки в обход не ходит, у него отсюда только отказы.<br>
 * Забывают это только целиком ({@link #forget}): по частям терялось то одно, то другое. Решает одно место, {@link #tick}: сменился спот, пати или сам игрок, пешку перенесли, убили, увели с охоты —
 * помнить больше нечего. Отдельно забывают лишь тогда, когда на неё напали и когда она вошла в мир заново.
 */
final class PhantomDetour
{
	/** Между двумя тактами столько не пробежать: её перенесли. */
	private static final int CARRIED = 1000;
	/** Столько тактов охоты не было: её вели другие (хозяин, ивент, арена). */
	private static final long GAP = 10000;

	/** Моб, к которому прямая уже проверена: пока бежит к нему, второй раз не считать. */
	int clearMob;
	/** Моб, к которому идёт в обход; 0 — не идёт. */
	int mob;
	Location to;
	long until;
	/** К кому ходит в обход и второй раз: моб отошёл, а срок на него один. */
	int lastMob;
	/** От какого моба отказался и до каких пор второй раз дорогу к нему не искать. */
	int refusedMob;
	long refusedUntil;
	/** Тактов подряд некого бить: к кому шёл, те за препятствием. */
	int empty;
	/** Куда ведёт дорога, которую ему дали: к мобу или назад на спот. */
	private Location road;

	/** К чему всё это относится. Самих игрока и пати не держит: охотник переживает их. */
	private int _player;
	private int _party;
	private HuntSpot _spot;
	private int _x;
	private int _y;
	private long _seen;

	/**
	 * Раз в такт, до всех решений, и ещё раз перед обходом: спот меняют и посреди такта.
	 * @param hunts на споте и охотится: не в городе, не в дороге, не занят другим
	 */
	void tick(Player player, HuntSpot spot, boolean hunts, long now)
	{
		final int who = System.identityHashCode(player);
		final int party = System.identityHashCode(player.getParty());
		if (!hunts || player.isDead() || player.isTeleporting() || (who != _player) || (party != _party) || (spot != _spot) || ((now - _seen) > GAP) || (Math.hypot(player.getX() - _x, player.getY() - _y) > CARRIED))
		{
			final boolean runs = hunts && (mob != 0) && !player.isDead() && !player.isTeleporting();
			forget(player);
			if (runs)
			{
				halt(player);
			}
		}
		_player = who;
		_party = party;
		_spot = spot;
		_x = player.getX();
		_y = player.getY();
		_seen = now;
	}

	void forget(Player player)
	{
		arrived(player);
		clearMob = 0;
		until = 0;
		lastMob = 0;
		refusedMob = 0;
		refusedUntil = 0;
		empty = 0;
	}

	/** Этот забег кончен, а срок и отказы в силе. */
	void arrived(Player player)
	{
		mob = 0;
		to = null;
		if (road != null)
		{
			PhantomHunterManager.dropRoute(player, road);
			road = null;
		}
	}

	/** Остановить прежнюю дорогу перед ожиданием, не прерывая сближения для атаки или каста. */
	static void haltWalk(Player player)
	{
		if (player.isMoving() && (player.getAI().getIntention() == Intention.MOVE_TO))
		{
			halt(player);
		}
	}

	/** Дальше не бежит: автобой посылает в атаку только стоящего. */
	static void halt(Player player)
	{
		player.stopMove(null);
		player.getAI().setIntentionActive();
	}

	/** Дорогу ему дали мы: с концом забега забудется и она, иначе следующий начал бы с её израсходованными перестройками. */
	void leads(Location target)
	{
		road = target;
	}
}
