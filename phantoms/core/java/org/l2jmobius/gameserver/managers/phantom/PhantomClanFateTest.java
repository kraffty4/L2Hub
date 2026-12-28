// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.VillageMaster;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.Merge;

/**
 * Самопроверка {@code HuntersSelfTest = CLANFATE} (только на копии базы, раздел 4.234): прошение о преемнике и его отзыв через мастера кланов; слияние двух кланов по три пешки — штраф за выход,
 * вступление после него, склад, роспуск на неделю и его отмена. Кланы распускаются.
 */
final class PhantomClanFateTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClanFateTest.class.getName());
	private static final String TAG = "SelfTest CLANFATE: ";
	private static final int ADENA = 57;

	private final List<String> _wrong = new ArrayList<>();
	private int _ok;

	private PhantomClanFateTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomClanFateTest().run(online));
	}

	private void note(boolean ok, String what)
	{
		_ok += ok ? 1 : 0;
		if (!ok)
		{
			_wrong.add(what);
		}
		LOGGER.info(TAG + (ok ? "ok: " : "WRONG: ") + what + ".");
	}

	private void run(List<Player> online)
	{
		final List<Clan> made = new ArrayList<>();
		final List<Player> team = new ArrayList<>();
		try
		{
			final long now = System.currentTimeMillis();
			final PhantomHunterClans clans = PhantomHunterClans.getInstance();
			online.stream().filter(hunter -> PhantomHunterClans.canFound(hunter, now) && !hunter.isDead() && !hunter.isInParty()).sorted(Comparator.comparingInt(Player::getLevel)).limit(6).forEach(team::add);
			if (team.size() < 6)
			{
				_wrong.add("needs six free hunters, found " + team.size());
				return;
			}
			final Clan from = clans.found(team.get(0), PhantomHunterClans.fallbackName(), "self-test");
			final Clan into = clans.found(team.get(3), PhantomHunterClans.fallbackName(), "self-test");
			made.add(from);
			made.add(into);
			for (int i : new int[] { 1, 2, 4, 5 })
			{
				note(clans.join(i < 3 ? from : into, team.get(i < 3 ? 0 : 3), team.get(i), true), team.get(i).getName() + " joins");
			}
			final Player leader = team.get(0);
			final PhantomClanFate fate = PhantomClanFate.getInstance();

			PhantomFavors.getInstance().freeze(leader);
			note(toMaster(leader), "the leader stands by a clan master in a town");
			PhantomClanFate.ask(leader, "change_clan_leader " + team.get(1).getName());
			note((from.getNewLeaderId() == team.get(1).getObjectId()) || (from.getLeaderId() == team.get(1).getObjectId()), "the clan master takes the heir");
			if (from.getLeaderId() == leader.getObjectId())
			{
				PhantomClanFate.ask(leader, "cancel_clan_leader_change");
			}
			else
			{
				// AltClanLeaderInstantActivation: отменять нечего, новый глава возвращает место сам.
				final Player heir = team.get(1);
				PhantomFavors.getInstance().freeze(heir);
				toMaster(heir);
				PhantomClanFate.ask(heir, "change_clan_leader " + leader.getName());
			}
			note((from.getNewLeaderId() == 0) && (from.getLeaderId() == leader.getObjectId()), "the leader takes it back");

			from.getWarehouse().addItem(ItemProcessType.REWARD, ADENA, 12345, leader, null);
			final Merge merge = new Merge(from.getId(), into.getId(), now);
			for (Player mate : List.of(team.get(1), team.get(2)))
			{
				PhantomFavors.getInstance().freeze(mate);
				PhantomCompat.leaveClan(mate);
				PhantomClanFate.promise(mate, into, now);
				note(mate.getClanJoinExpiryTime() > (now + (PhantomClanFateModel.DAY / 2)), mate.getName() + " has the penalty for leaving");
			}
			// Новый клан набирает людей сам: считаем от того, сколько их сейчас.
			final int members = into.getMembersCount();
			fate.promises(team, now);
			note((into.getMembersCount() == members) && !PhantomHunterClans.canFound(team.get(1), now), "nobody joins before the penalty is over, and nobody else takes them");
			team.get(1).setClanJoinExpiryTime(0);
			fate.promises(team, now);
			note((team.get(1).getClan() == into) && (team.get(2).getClan() == null), "one joins after the penalty, the other waits");

			fate.step(merge, now);
			note((from.getWarehouse().getSize() == 0) && (into.getWarehouse().getInventoryItemCount(ADENA, -1) >= 12345), "the treasury is in the other warehouse");
			fate.step(merge, now);
			if (from.getDissolvingExpiryTime() == 0)
			{
				LOGGER.info(TAG + "not dissolved: war " + from.isAtWar() + ", ally " + from.getAllyId() + ", level " + from.getLevel() + ", leader at " + leader.getX() + " " + leader.getY() + " " + leader.getZ() + ", store " + leader.isInStoreMode() + ", fights " + leader.isInCombat() + ".");
			}
			note(from.getDissolvingExpiryTime() > (System.currentTimeMillis() + (6 * PhantomClanFateModel.DAY)), "the clan master dissolves the clan in a week");
			final Player guest = team.get(2);
			guest.setClanJoinExpiryTime(0);
			// Второго клана не стало — слияние сорвалось, роспуск отменяется.
			ClanTable.getInstance().destroyClan(into.getId());
			note(fate.step(merge, now) && (from.getDissolvingExpiryTime() == 0) && (ClanTable.getInstance().getClan(from.getId()) == from), "the dissolution is called off");
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			for (Clan clan : made)
			{
				if (clan != null)
				{
					ClanTable.getInstance().destroyClan(clan.getId());
				}
			}
			for (Player hunter : team)
			{
				PhantomFavors.getInstance().unfreeze(hunter);
				hunter.getVariables().remove(PhantomClanFate.PROMISE_VARIABLE);
				hunter.setClanJoinExpiryTime(0);
				hunter.setClanCreateExpiryTime(0);
				PhantomCompat.store(hunter);
			}
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private static boolean toMaster(Player leader) throws InterruptedException
	{
		for (WorldObject object : World.getVisibleObjects())
		{
			if ((object instanceof VillageMaster master) && (master.getInstanceId() == 0) && master.isInsideZone(ZoneId.PEACE))
			{
				leader.teleToLocation(master.getX() + 60, master.getY(), master.getZ(), 0);
				Thread.sleep(3000);
				return leader.isInsideZone(ZoneId.PEACE);
			}
		}
		return false;
	}
}
