// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Area;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Site;

/** Короткая бронь между выбором зала и подходом. Поиск пути и просмотр мира всегда до обращения сюда. */
final class PhantomCatacombRooms
{
	record Group(int leader, Set<Integer> ids)
	{
		Group
		{
			ids = Set.copyOf(ids);
			if (!ids.contains(leader) || (ids.size() > 9) || ids.stream().anyMatch(id -> id <= 0))
			{
				throw new IllegalArgumentException("Нужен состав с одним из участников во главе");
			}
		}
	}

	record Room(int entrance, String area)
	{
		static Room of(Site site, Area area)
		{
			if (!site.areas().contains(area))
			{
				throw new IllegalArgumentException("Зона не относится к этому входу");
			}
			return new Room(site.entrance().id(), area.id());
		}
	}

	record Presence(int id, Point at, boolean active)
	{
	}

	/** Фактическая позиция живого игрока приоритетнее брони, в том числе после его прихода. */
	static boolean occupied(Area area, Group team, List<Presence> players)
	{
		for (Presence other : players)
		{
			if (other.active() && !team.ids().contains(other.id()) && area.contains(other.at()))
			{
				return true;
			}
		}
		return false;
	}

	/** Равенство по ссылке. Старый отбой не может отозвать новую бронь того же состава. */
	static final class Claim
	{
		final Room room;
		final Group team;
		private long _seen;

		private Claim(Room room, Group team, long now)
		{
			this.room = room;
			this.team = team;
			_seen = now;
		}
	}

	private final Map<Room, Claim> _rooms = new HashMap<>();
	private final Map<Integer, Claim> _members = new HashMap<>();
	private final Map<Integer, Claim> _passing = new HashMap<>();
	private final Map<Integer, Long> _outbound = new HashMap<>();
	private final long _timeout;

	PhantomCatacombRooms(long timeout)
	{
		if (timeout <= 0)
		{
			throw new IllegalArgumentException("Нужен срок брони");
		}
		_timeout = timeout;
	}

	private boolean live(Claim held, long now)
	{
		if (held == null)
		{
			return false;
		}
		if ((now >= held._seen) && ((now - held._seen) >= _timeout))
		{
			release(held);
			return false;
		}
		return true;
	}

	synchronized Claim take(Room room, Group team, boolean occupied, long now)
	{
		if (occupied || live(_rooms.get(room), now))
		{
			return null;
		}
		for (int id : team.ids())
		{
			if (live(_members.get(id), now))
			{
				return null;
			}
		}
		final Claim claim = new Claim(room, team, now);
		_rooms.put(room, claim);
		for (int id : team.ids())
		{
			_members.put(id, claim);
		}
		return claim;
	}

	/** Обе дороги проверены от одних ворот. При одновременной заявке пробуем второй зал до покупки. */
	synchronized Claim choose(Room first, Room other, Group team, long now)
	{
		final Claim main = take(first, team, false, now);
		if ((main != null) || (other == null) || (other.entrance() != first.entrance()) || other.equals(first))
		{
			return main;
		}
		return take(other, team, false, now);
	}

	synchronized boolean renew(Claim own, Group current, boolean occupied, long now)
	{
		if ((own == null) || (_rooms.get(own.room) != own) || !live(own, now))
		{
			return false;
		}
		if (occupied || !own.team.equals(current))
		{
			release(own);
			return false;
		}
		own._seen = Math.max(own._seen, now);
		return true;
	}

	/** Запасной зал проверен от той же площадки. Передаём бронь и очередь у ворот одним действием. */
	synchronized Claim change(Claim own, Room next, boolean occupied, long now)
	{
		if ((own == null) || occupied || (next.entrance() != own.room.entrance()) || (_rooms.get(own.room) != own) ||
			!live(own, now) || live(_rooms.get(next), now))
		{
			return null;
		}
		final Claim replacement = new Claim(next, own.team, now);
		_rooms.remove(own.room, own);
		_rooms.put(next, replacement);
		for (int id : own.team.ids())
		{
			_members.put(id, replacement);
		}
		_passing.replace(next.entrance(), own, replacement);
		return replacement;
	}

	/** Встречных у тех же ворот придерживаем. Выход свободен даже после потери брони. */
	synchronized void returning(int gate, long until)
	{
		_outbound.merge(gate, until, Math::max);
	}

	/** Один состав в узком проходе. После выхода из коридора бронь зала остаётся. */
	synchronized boolean pass(Claim own, long now)
	{
		if ((own == null) || (_rooms.get(own.room) != own) || !live(own, now))
		{
			return false;
		}
		final int gate = own.room.entrance();
		final Claim other = _passing.get(gate);
		// Если первый участник уже проходит, остальных не отрезаем от него.
		if ((other != own) && (live(other, now) || (now < _outbound.getOrDefault(gate, 0L))))
		{
			return false;
		}
		_passing.put(gate, own);
		return true;
	}

	synchronized void clearPassage(Claim own)
	{
		if (own != null)
		{
			_passing.remove(own.room.entrance(), own);
		}
	}

	synchronized void release(Claim own)
	{
		if ((own != null) && _rooms.remove(own.room, own))
		{
			clearPassage(own);
			for (int id : own.team.ids())
			{
				_members.remove(id, own);
			}
		}
	}
}
