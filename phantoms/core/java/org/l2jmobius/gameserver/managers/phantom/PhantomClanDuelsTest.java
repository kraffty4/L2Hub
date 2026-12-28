// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;

/**
 * Самопроверка {@code HuntersSelfTest = CLANDUEL} (только на копии базы, раздел 4.239): два клана по пять, вызов, сбор за воротами, равные стороны, штатная дуэль без арены, посторонний удар,
 * исход, счёт кланов; никто не умер, не покраснел и не потерял опыта. Кланы распускаются.
 */
final class PhantomClanDuelsTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClanDuelsTest.class.getName());
	private static final String TAG = "SelfTest CLANDUEL: ";
	private static final int SIDE = 5;
	private static final int SPREAD = 4;

	private final List<String> _wrong = new ArrayList<>();
	private int _ok;

	private PhantomClanDuelsTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomClanDuelsTest().run(online));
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
		final boolean was = PhantomHuntersConfig.HUNTER_CLAN_DUELS;
		final PhantomClanDuels duels = PhantomClanDuels.getInstance();
		final List<Player> team = new ArrayList<>();
		final List<Clan> made = new ArrayList<>();
		try
		{
			PhantomHuntersConfig.HUNTER_CLAN_DUELS = true;
			note(PhantomClanDuels.enabled(), "the chronicle has duels in the open");
			final long now = System.currentTimeMillis();
			final List<Player> free = online.stream().filter(hunter -> PhantomHunterClans.canFound(hunter, now) && (hunter.getLevel() >= 20) && PhantomHunterManager.getInstance().festive(hunter, now)).sorted(Comparator.comparingInt(Player::getLevel)).toList();
			// Десять соседей по уровню, где разброс меньше всего.
			for (int i = 0; ((i + (2 * SIDE)) <= free.size()); i++)
			{
				final List<Player> some = free.subList(i, i + (2 * SIDE));
				if (team.isEmpty() || (spread(some) < spread(team)))
				{
					team.clear();
					team.addAll(some);
				}
			}
			if (team.isEmpty() || (spread(team) > SPREAD))
			{
				_wrong.add("needs " + (2 * SIDE) + " free hunters within " + SPREAD + " levels, found " + free.size() + " free");
				return;
			}
			final PhantomHunterClans clans = PhantomHunterClans.getInstance();
			for (int side = 0; side < 2; side++)
			{
				final Clan clan = clans.found(team.get(side), PhantomHunterClans.fallbackName(), "self-test");
				made.add(clan);
				for (int i = side + 2; i < team.size(); i += 2)
				{
					clans.join(clan, team.get(side), team.get(i), true);
				}
			}
			note(made.stream().allMatch(clan -> (clan != null) && (clan.getMembersCount() == SIDE)), "two clans of " + SIDE);
			final Map<Player, Long> exp = new HashMap<>();
			team.forEach(player -> exp.put(player, player.getExp()));
			final String no = duels.testCall(made.get(0), made.get(1), side(team, 0), side(team, 1), System.currentTimeMillis());
			note(no == null, "the challenge is accepted" + (no == null ? "" : ": " + no));
			if (no != null)
			{
				return;
			}
			note(wait("fights", 260), "both sides came and the duel is launched");
			final int crowd = duels.testCrowd();
			Thread.sleep(12000);
			final List<Player> fighters = team.stream().filter(Player::isInDuel).toList();
			note((fighters.size() >= (2 * PhantomClanDuelModel.MIN)) && (fighters.stream().map(Player::getDuelId).distinct().count() == 1), fighters.size() + " hunters are in one duel");
			note(fighters.stream().filter(player -> player.getClan() == made.get(0)).count() * 2 == fighters.size(), "the sides are equal");
			note(fighters.stream().noneMatch(player -> player.isInsideZone(ZoneId.PEACE) || (player.getInstanceId() != 0) || (player.getPvpFlag() != 0)), "it goes in the open, no flags");
			final Player stranger = online.stream().filter(player -> !team.contains(player) && !player.isInDuel() && !player.isDead()).findFirst().orElse(null);
			final Player hit = fighters.isEmpty() ? null : fighters.get(0);
			if ((stranger != null) && (hit != null))
			{
				final int state = hit.getDuelState();
				hit.reduceCurrentHp(hit.getMaxHp() * 3, stranger, null);
				note(!hit.isDead() && (hit.getDuelState() == state) && (hit.getCurrentHp() > 1), "a stranger's blow does nothing");
				final double health = stranger.getCurrentHp();
				stranger.reduceCurrentHp(stranger.getMaxHp() * 3, hit, null);
				note(!stranger.isDead() && (stranger.getCurrentHp() >= (health - 1)), "nor does a fighter's blow at a stranger");
			}
			note(crowd > 0, "the crowd came: " + crowd);
			note(wait("", 420), "the duel is over");
			Thread.sleep(5000);
			note(team.stream().noneMatch(player -> player.isDead() || (PhantomCompat.karma(player) > 0)), "nobody died or went red");
			note(fighters.stream().allMatch(player -> player.getExp() >= exp.get(player)), "nobody lost experience");
			note(fighters.stream().noneMatch(player -> player.isInDuel() || (player.isInParty() && fighters.stream().anyMatch(other -> (other != player) && (other.getParty() == player.getParty())))), "the parties are gone");
			note(fighters.stream().allMatch(player -> "NONE".equals(String.valueOf(player.getTeam())) && !player.isAllSkillsDisabled() && (player.getCurrentHp() > 1)), "no team circle, skills and health are back");
			final PhantomClanDuelModel.Score score = PhantomClanDuels.score(made.get(0).getId(), made.get(1).getId());
			note(score.at() > now, "the score is kept: " + PhantomClanDuelModel.encode(score));
			note((score.winner() == 0) || (score.rematch() == (score.winner() == made.get(0).getId() ? made.get(1) : made.get(0)).getId()), "the loser may ask for a rematch");
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			duels.testOver();
			PhantomHuntersConfig.HUNTER_CLAN_DUELS = was;
			if ((made.size() == 2) && (made.get(0) != null) && (made.get(1) != null))
			{
				GlobalVariablesManager.getInstance().remove(PhantomClanDuels.variable(made.get(0).getId(), made.get(1).getId()));
			}
			for (Clan clan : made)
			{
				if (clan != null)
				{
					ClanTable.getInstance().destroyClan(clan.getId());
				}
			}
			for (Player hunter : team)
			{
				hunter.setClanJoinExpiryTime(0);
				hunter.setClanCreateExpiryTime(0);
				PhantomCompat.store(hunter);
			}
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private static int spread(List<Player> some)
	{
		return some.get(some.size() - 1).getLevel() - some.get(0).getLevel();
	}

	private static List<Player> side(List<Player> team, int side)
	{
		final List<Player> some = new ArrayList<>();
		for (int i = side; i < team.size(); i += 2)
		{
			some.add(team.get(i));
		}
		return some;
	}

	private static boolean wait(String state, int seconds) throws InterruptedException
	{
		for (int i = 0; i < seconds; i++)
		{
			if (PhantomClanDuels.getInstance().testState().equals(state))
			{
				return true;
			}
			Thread.sleep(1000);
		}
		return false;
	}
}
