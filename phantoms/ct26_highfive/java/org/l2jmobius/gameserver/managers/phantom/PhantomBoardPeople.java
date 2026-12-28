// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.managers.FortSiegeManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Rank;
import org.l2jmobius.gameserver.managers.phantom.PhantomHunterManager.HunterView;
import org.l2jmobius.gameserver.managers.phantom.PhantomRelations.Past;
import org.l2jmobius.gameserver.mechanics.siege.Fort;
import org.l2jmobius.gameserver.mechanics.siege.FortSiege;

/** L2Hub: сводка мира для доски Alt+B (docs/BOARD.md): пешки, занятые споты, лавки, кланы. Собирается раз в минуту, щелчок читает готовое. */
final class PhantomBoardPeople
{
	private static final long KEEP = 60000;

	/** Пешка на минуту сводки. {@code hunts} — на каче, {@code town} — ближний город, если она не на споте. */
	record Pawn(int id, String name, int level, String job, HuntSpot spot, String town, boolean hunts, boolean party, boolean store, boolean dead, int x, int y)
	{
		/** На каче и без пати: её можно позвать. */
		boolean free()
		{
			return hunts && !party && !dead;
		}
	}

	record Stall(int id, String name, boolean buys, String title, int goods, String town, int x, int y, int z)
	{
	}

	record House(int id, String name, int level, int members, int online, String leader, int reputation, String enemy)
	{
	}

	/** Кто помнит тебя добром и за что. */
	record Known(int id, String name, PhantomRelations.Kind kind, long at)
	{
	}

	/** @param taken сколько пешек считают это место своим; {@code there} — сколько стоит на нём сейчас */
	record Sum(long at, Map<Integer, Pawn> pawns, Map<HuntSpot, Integer> taken, Map<HuntSpot, Integer> there, List<Stall> stalls, Map<Integer, House> houses, List<Rank> ranks)
	{
	}

	private record Memory(long at, List<Known> known)
	{
	}

	private static volatile Sum _sum;
	private static final Object LOCK = new Object();
	private static final Map<Integer, Memory> KNOWN = new ConcurrentHashMap<>();

	private PhantomBoardPeople()
	{
	}

	/** Кого доска называет и считает. */
	static boolean shown(Player player)
	{
		return (player != null) && !PhantomManager.getInstance().isSecret(player) && !PhantomBiography.hidden(player.getName());
	}

	/** Пешка сидит с лавкой: продаёт или скупает. */
	static boolean trades(Player pawn)
	{
		final PrivateStoreType store = pawn == null ? PrivateStoreType.NONE : pawn.getPrivateStoreType();
		return shown(pawn) && PhantomRelations.isHunter(pawn) && ((store == PrivateStoreType.SELL) || (store == PrivateStoreType.PACKAGE_SELL) || (store == PrivateStoreType.BUY));
	}

	static Sum sum()
	{
		final Sum ready = _sum;
		if ((ready != null) && ((System.currentTimeMillis() - ready.at()) < KEEP))
		{
			return ready;
		}
		synchronized (LOCK)
		{
			final Sum now = _sum;
			if ((now == null) || (now == ready))
			{
				_sum = collect(System.currentTimeMillis());
			}
			return _sum;
		}
	}

	private static Sum collect(long at)
	{
		final Map<Integer, Pawn> pawns = new HashMap<>();
		final Map<HuntSpot, Integer> taken = new IdentityHashMap<>();
		final Map<HuntSpot, Integer> there = new IdentityHashMap<>();
		final List<Stall> stalls = new ArrayList<>();
		for (HunterView view : PhantomHunterManager.getInstance().views())
		{
			final Player pawn = view.player;
			if (!shown(pawn))
			{
				continue;
			}
			final PrivateStoreType store = pawn.getPrivateStoreType();
			final boolean sells = (store == PrivateStoreType.SELL) || (store == PrivateStoreType.PACKAGE_SELL);
			final boolean trades = sells || (store == PrivateStoreType.BUY);
			final boolean hunts = view.phase.equals("HUNT") && (view.spot != null) && !trades;
			// До города далеко — пешка на споте, и название даёт спот.
			final String town = hunts ? "" : MapRegionData.getInstance().getClosestTownName(pawn);
			pawns.put(pawn.getObjectId(), new Pawn(pawn.getObjectId(), pawn.getName(), pawn.getLevel(), PhantomUi.className(pawn), view.spot, town, hunts, pawn.isInParty(), trades, pawn.isDead(), pawn.getX(), pawn.getY()));
			if (view.spot != null)
			{
				taken.merge(view.spot, 1, Integer::sum);
				if (hunts && (pawn.calculateDistance2D(view.spot.entry) <= Math.max(view.spot.radius, PhantomSpotFloors.RANGE)))
				{
					there.merge(view.spot, 1, Integer::sum);
				}
			}
			if (trades && (pawn.getInstanceId() == 0))
			{
				final var list = sells ? pawn.getSellList() : pawn.getBuyList();
				stalls.add(new Stall(pawn.getObjectId(), pawn.getName(), !sells, list.getTitle(), list.getItemCount(), town, pawn.getX(), pawn.getY(), pawn.getZ()));
			}
		}
		final Map<Integer, House> houses = new HashMap<>();
		final List<Rank> ranks = new ArrayList<>();
		for (Clan clan : ClanTable.getInstance().getClans())
		{
			// Кланы самопроверки на доску не идут.
			if (clan.getName().startsWith(PhantomClans.TEST_CLAN) || PhantomBiography.hidden(clan.getLeaderName()))
			{
				continue;
			}
			final String[] war = PhantomClanWars.getInstance().war(clan);
			houses.put(clan.getId(), new House(clan.getId(), clan.getName(), clan.getLevel(), clan.getMembersCount(), clan.getOnlineMembersCount(), clan.getLeaderName(), clan.getReputationScore(), war == null ? "" : war[0]));
			ranks.add(new Rank(clan.getId(), PhantomClanPower.power(clan), clan.getName()));
		}
		return new Sum(at, pawns, taken, there, stalls, houses, PhantomBoardPick.ranks(ranks));
	}

	/** Идёт ли бой за форт. Берём только заведённые осады: {@code Fort.getSiege} завёл бы новую вместе с её таймерами. */
	static FortSiege siege(Fort fort)
	{
		for (FortSiege siege : FortSiegeManager.getInstance().getSieges())
		{
			if ((siege.getFort() == fort) && siege.isInProgress())
			{
				return siege;
			}
		}
		return null;
	}

	/** Сколько пешек на этом месте вместе с соседними: так же толпу считают они сами. */
	static int around(Map<HuntSpot, Integer> counted, HuntSpot spot)
	{
		final PhantomSpotFloors floors = PhantomHuntersConfig.HUNTER_SPOT_FLOORS ? HuntSpotData.getInstance().floors() : null;
		int count = 0;
		for (Map.Entry<HuntSpot, Integer> entry : counted.entrySet())
		{
			count += HuntSpotData.near(floors, entry.getKey(), spot) ? entry.getValue() : 0;
		}
		return count;
	}

	/** Новые знакомые: пешки, которые помнят этого игрока добром, свежие встречи первыми. */
	static List<Known> known(Player viewer)
	{
		final long now = System.currentTimeMillis();
		final Memory memory = KNOWN.get(viewer.getObjectId());
		if ((memory != null) && ((now - memory.at()) < KEEP))
		{
			return memory.known();
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		final List<Known> known = new ArrayList<>();
		for (Pawn pawn : sum().pawns().values())
		{
			final Player hunter = World.getPlayer(pawn.id());
			if ((hunter == null) || !hunter.getName().equals(pawn.name()) || (relations.gratitude(hunter, viewer) <= 0) || relations.isEnemy(hunter, viewer))
			{
				continue;
			}
			Past last = null;
			for (Past past : relations.past(hunter))
			{
				if ((past.who() == viewer.getObjectId()) && ((last == null) || (past.at() > last.at())))
				{
					last = past;
				}
			}
			if (last != null)
			{
				known.add(new Known(pawn.id(), pawn.name(), last.kind(), last.at()));
			}
		}
		known.sort(Comparator.comparingLong(Known::at).reversed());
		KNOWN.values().removeIf(old -> (now - old.at()) > (KEEP * 10));
		KNOWN.put(viewer.getObjectId(), new Memory(now, List.copyOf(known)));
		return known;
	}
}
