package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.geoengine.GeoEngine;

/**
 * L2Hub, HunterFarParty (раздел 4.167). Одна пати охотников вдали может через раз перепроверять
 * закрытые геодатой цели при поиске свободного моба. У защиты и ассиста всегда своя свежая проверка.
 * Живёт только в тике напарников. В памяти остаются номера и координаты, без ссылок на мобов и их добычу.
 */
final class PhantomFarParty
{
	/** При паузе длиннее полутора секунд новый поиск полный и любая пати может занять место. */
	private static final long WINDOW = 1500;
	private static final int MIN_BLOCKED = 4;
	private static WeakReference<Party> _party = new WeakReference<>(null);
	private static long _last;
	private static final Map<Integer, PhantomFarParty> SCANS = new HashMap<>();

	private record Position(int id, int x, int y, int z)
	{
		Position(Player player)
		{
			this(player.getObjectId(), player.getX(), player.getY(), player.getZ());
		}
	}

	private final long _at;
	private final List<Position> _members;
	private final Map<Integer, Position> _blocked = new HashMap<>();
	private final Map<Integer, Position> _previous;

	private PhantomFarParty(long now, List<Position> members, Map<Integer, Position> previous)
	{
		_at = now;
		_members = members;
		_previous = previous;
	}

	/** Повтор допускается только на следующем секундном тике и только для прежнего состава на том же месте. */
	static synchronized PhantomFarParty begin(Player owner, Player hunter, long now)
	{
		final Party party = owner.getParty();
		if ((party == null) || (party != hunter.getParty()) || (party.getLeader() != owner) || !PhantomHunterParty.getInstance().isLeader(owner))
		{
			return null;
		}
		if ((now < _last) || ((now - _last) > WINDOW) || (_party.get() == null))
		{
			_party = new WeakReference<>(party);
			SCANS.clear();
		}
		if (_party.get() != party)
		{
			return null;
		}
		SCANS.values().removeIf(scan -> (now - scan._at) > WINDOW);
		final PhantomFarParty last = SCANS.remove(hunter.getObjectId());
		final List<Position> members = new ArrayList<>();
		for (Player member : party.getMembers())
		{
			if ((member.getParty() != party) || !PhantomRelations.isHunter(member) || !member.isOnline() || member.isDead() ||
				member.isInCombat() || member.isAttackingNow() || member.isCastingNow() || member.isMoving() || member.isTeleporting() ||
				(member.getTarget() != null) || (member.getInstanceId() != 0) || member.isProcessingRequest() || member.isProcessingTransaction() ||
				(PhantomRaid.getInstance().raidOf(member) != null) || PhantomEvents.getInstance().isBusy(member) || PhantomTrade.getInstance().holds(member))
			{
				return null;
			}
			members.add(new Position(member));
		}
		if (!party.containsPlayer(owner) || !party.containsPlayer(hunter))
		{
			return null;
		}
		_last = now;
		// Проверять близость игроков есть смысл только после нескольких закрытых целей. Фокус может помнить игрока со старого тика.
		final boolean repeat = (last != null) && (now > last._at) &&
			(last._blocked.size() >= MIN_BLOCKED) && last._members.equals(members) && far(party);
		final PhantomFarParty scan = new PhantomFarParty(now, members, repeat ? last._blocked : Map.of());
		SCANS.put(hunter.getObjectId(), scan);
		return scan;
	}

	private static boolean far(Party party)
	{
		for (Player player : World.getPlayers())
		{
			if (PhantomManager.getInstance().isPhantom(player) && !PhantomNear.getInstance().isTestPlayer(player))
			{
				continue;
			}
			for (Player member : party.getMembers())
			{
				if (member.calculateDistance2D(player) <= PhantomFocus.NEAR_RANGE)
				{
					return false;
				}
			}
		}
		return true;
	}

	boolean visible(Player hunter, Monster monster)
	{
		final int id = monster.getObjectId();
		final Position pos = new Position(id, monster.getX(), monster.getY(), monster.getZ());
		// Пропуск не продлевает запись. Движущийся моб и начавшийся бой всегда требуют свежей проверки.
		if (!monster.isMoving() && !monster.isInCombat() && pos.equals(_previous.get(id)))
		{
			return false;
		}
		if (GeoEngine.getInstance().canSeeTarget(hunter, monster))
		{
			return true;
		}
		if (!monster.isMoving() && !monster.isInCombat())
		{
			_blocked.put(id, pos);
		}
		return false;
	}
}
