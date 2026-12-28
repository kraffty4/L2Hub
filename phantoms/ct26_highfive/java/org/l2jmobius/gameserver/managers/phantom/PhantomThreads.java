// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.network.serverpackets.ExShowScreenMessage;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillLaunched;
import org.l2jmobius.gameserver.network.serverpackets.MagicSkillUse;

/** Нити судьбы. Только пакеты зрителю, без создания навыка, цели или эффекта на сервере. */
final class PhantomThreads
{
	private static final Map<Player, PhantomThreads> ACTIVE = new ConcurrentHashMap<>();
	private static final Logger LOG = Logger.getLogger(PhantomThreads.class.getName());
	private final Player _viewer;
	private final List<Link> _tale = new ArrayList<>();
	private int _index;

	/** Идентификаторы визуальных эффектов из H5 stats/skills. */
	enum Bond
	{
		GRUDGE(1230,"не простил обиду","still holds a grudge against"),
		RESCUE(1218,"помнит помощь","remembers the help of"),
		FRIEND(1011,"доверяет","trusts"),
		FORMER(1011,"раньше дружил с","used to be friends with"),
		RAID(1235,"ходил в рейд с","raided with"),
		PEACE(1015,"помирился с","made peace with"),
		CLAN(1177,"сражается под одним знаменем с","shares a banner with"),
		PARTY(1178,"сейчас в группе с","is grouped with"),
		MET(1217,"помнит встречу с","remembers meeting");

		final int skill;
		final String ru, en;

		Bond(int id, String a, String b)
		{
			skill = id;
			ru = a;
			en = b;
		}
	}

	private record Link(Player from, Player to, Bond bond, int day)
	{
		String words()
		{
			return from.getName() + " " + (PhantomSpeech.en() ? bond.en : bond.ru) + " " + to.getName() + ((day > 0) ? (PhantomSpeech.en() ? " / day " : " / день ") + day : "");
		}
	}

	private PhantomThreads(Player viewer)
	{
		_viewer = viewer;
	}

	static void show(Player viewer, String name)
	{
		if (!HUNTER_THREADS || (name.length() > 32) || (ACTIVE.remove(viewer) != null))
		{
			return;
		}
		final PhantomThreads scene = new PhantomThreads(viewer);
		if (ACTIVE.putIfAbsent(viewer,scene) == null)
		{
			ThreadPool.execute(() -> scene.prepare(name));
		}
	}

	private boolean running()
	{
		return HUNTER_THREADS && (ACTIVE.get(_viewer) == this) && (_viewer.getClient() != null) && !_viewer.getClient().isDetached() && _viewer.isOnline() && !_viewer.isTeleporting() && (_viewer.getInstanceId() == 0);
	}

	private boolean visible(Player other)
	{
		return (other == _viewer) || (other.isOnline() && other.isSpawned() && !other.isTeleporting() && !other.isDead() && !other.isInvisible() && (other.getInstanceId() == 0) && (_viewer.calculateDistance3D(other) <= HUNTER_THREADS_RADIUS) && PhantomHunterManager.getInstance().isHunter(other) && !PhantomManager.getInstance().isSecret(other) && !PhantomBiography.hidden(other.getName()));
	}

	private void prepare(String name)
	{
		try
		{
			if (running())
			{
				final List<Player> actors = World.getVisibleObjectsInRange(_viewer,Player.class,HUNTER_THREADS_RADIUS).stream()
					.filter(this::visible).sorted(Comparator.comparingDouble(p -> _viewer.calculateDistance3D(p))).limit(24).toList();
				final List<Player> others = new ArrayList<>(actors);
				if (!PhantomWatch.hidden(_viewer))
				{
					others.add(_viewer);
				}
				final List<Link> links = new ArrayList<>();
				for (Player from : actors)
				{
					if (!running())
					{
						break;
					}
					final var history = PhantomBiography.story(from);
					for (Player to : others)
					{
						if (from != to)
						{
							final Link link = bond(from,to,history);
							if (link != null)
							{
								links.add(link);
							}
						}
					}
				}
				final Player focus = name.isBlank() ? null : actors.stream().filter(p -> p.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
				if (name.isBlank() || (focus != null))
				{
					arrange(links,focus);
				}
			}
			if (_tale.isEmpty() && running())
			{
				_viewer.sendMessage(PhantomSpeech.en() ? "No shared memories here yet. Try a busy square or a hunting party." : "Пока общих историй не видно. Попробуй на площади или рядом с группой охотников.");
			}
			play();
		}
		catch (RuntimeException e)
		{
			ACTIVE.remove(_viewer,this);
			LOG.log(Level.WARNING,"PhantomThreads",e);
		}
	}

	private static Link bond(Player from, Player to, List<PhantomBiographyModel.Row> history)
	{
		final var relations = PhantomRelations.getInstance();
		if (relations.isEnemy(from,to))
		{
			return new Link(from,to,Bond.GRUDGE,0);
		}
		Link last = null;
		long at = -1;
		for (var row : history)
		{
			if ((row.who() != to.getObjectId()) || (row.at() <= at))
			{
				continue;
			}
			final Bond kind = switch (row.kind())
			{
				case HELP -> Bond.RESCUE;
				case PEACE -> Bond.PEACE;
				case RAID_WITH -> Bond.RAID;
				case FRIEND -> relations.isFriend(from,to) ? Bond.FRIEND : Bond.FORMER;
				case MET, MEETING -> Bond.MET;
				default -> null;
			};
			if (kind != null)
			{
				last = new Link(from,to,kind,row.day());
				at = row.at();
			}
		}
		if (last != null)
		{
			return last;
		}
		if (relations.isFriend(from,to))
		{
			return new Link(from,to,Bond.FRIEND,0);
		}
		if ((from.getClanId() != 0) && (from.getClanId() == to.getClanId()))
		{
			return new Link(from,to,Bond.CLAN,0);
		}
		return from.isInParty() && (from.getParty() == to.getParty()) ? new Link(from,to,Bond.PARTY,0) : null;
	}

	private void arrange(List<Link> edges, Player focus)
	{
		edges.sort(Comparator.comparing(Link::bond));
		Player anchor = focus;
		while (!edges.isEmpty() && (_tale.size() < HUNTER_THREADS_COUNT))
		{
			final Player point = anchor;
			Link found = edges.stream().filter(e -> (point == null) || (e.from == point) || (e.to == point)).findFirst().orElse(null);
			if (found == null)
			{
				if (_tale.isEmpty() || (focus != null))
				{
					break;
				}
				found = edges.getFirst();
			}
			final Link pick = found;
			_tale.add(pick);
			anchor = (pick.to == point) ? pick.from : pick.to;
			edges.removeIf(e -> ((e.from == pick.from) && (e.to == pick.to)) || ((e.from == pick.to) && (e.to == pick.from)));
		}
	}

	private void play()
	{
		boolean scheduled = false;
		try
		{
			while (running() && (_index < _tale.size()))
			{
				final Link link = _tale.get(_index++);
				if (!visible(link.from) || !visible(link.to))
				{
					continue;
				}
				final int time = HUNTER_THREADS_DELAY;
				_viewer.sendPacket(new ExShowScreenMessage(link.words(),time - 100));
				_viewer.sendPacket(new MagicSkillUse(link.from,link.to,link.bond.skill,1,650,0));
				ThreadPool.schedule(() ->
				{
					if (running() && visible(link.from) && visible(link.to))
					{
						_viewer.sendPacket(new MagicSkillLaunched(link.from,link.bond.skill,1,link.to));
					}
				},650);
				ThreadPool.schedule(this::play,time);
				scheduled = true;
				return;
			}
		}
		finally
		{
			if (!scheduled)
			{
				ACTIVE.remove(_viewer,this);
			}
		}
	}
}
