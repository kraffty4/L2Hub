// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;

/**
 * Самопроверка PARTYBUFFS ({@code HuntersSelfTest}, только на копии базы): по одному саппорту каждой ветки в пати с воином и магом. Бесплатный набор на это время выключен, бафы сняты.
 * По просьбе «бафни» на всех, кому баф полезен, должны висеть первые песни и все чанты ветки, одиночные — от Prophet. Ветки в мире нет — пункт пропущен.
 */
final class PhantomPartyBuffsCheck
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPartyBuffsCheck.class.getName());
	private static final String TAG = "SelfTest PARTYBUFFS: ";
	/** Сколько песен ждать: дальше всё решает мана. */
	private static final int SONGS = 3;
	private static final long WAIT = 90000;
	/** Ветка → умение, по которому она видна. */
	private static final Map<String, Integer> BRANCHES = new LinkedHashMap<>();
	static
	{
		BRANCHES.put("Swordsinger", 269);
		BRANCHES.put("Bladedancer", 274);
		BRANCHES.put("Overlord", 1004);
		BRANCHES.put("Warcryer", 1251);
		BRANCHES.put("Prophet", 1086);
	}

	private static int _ok;
	private static int _wrong;

	private PhantomPartyBuffsCheck()
	{
	}

	static void selfTest(List<Player> world)
	{
		ThreadPool.execute(() -> run(world));
	}

	private static void run(List<Player> world)
	{
		_ok = 0;
		_wrong = 0;
		try
		{
			PhantomSupport.testFree(false);
			check("catalog is loaded", PhantomPartyBuffs.loaded(), PhantomPartyBuffs.entries().size() + " entries");
			for (Map.Entry<String, Integer> branch : BRANCHES.entrySet())
			{
				branch(branch.getKey(), branch.getValue(), world);
			}
		}
		catch (Exception e)
		{
			_wrong++;
			LOGGER.log(Level.WARNING, TAG + "failed", e);
		}
		finally
		{
			PhantomSupport.testFree(null);
			PhantomClans.getInstance().testPlayer(null);
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong + " wrong");
		}
	}

	private static void branch(String name, int marker, List<Player> world) throws InterruptedException
	{
		for (Player buffer : world)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(buffer.getName());
			if ((template == null) || (template.getRole() != PhantomTemplate.Role.BUFFER) || (buffer.getKnownSkill(marker) == null) || !free(buffer))
			{
				continue;
			}
			final Player owner = mate(world, buffer, null, false);
			if (owner != null)
			{
				party(name, buffer, template, owner, mate(world, owner, buffer, true));
				return;
			}
		}
		LOGGER.info(TAG + name + ": no free hunter of this branch with a fighter near the level, skipped.");
	}

	private static boolean free(Player player)
	{
		return !player.isInParty() && !player.isDead() && PhantomHunterManager.getInstance().isHunting(player);
	}

	/** Свободный охотник близкого уровня: воин или маг. */
	private static Player mate(List<Player> world, Player near, Player except, boolean caster)
	{
		for (Player other : world)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(other.getName());
			if ((other != near) && (other != except) && (template != null) && (template.getRole() == (caster ? PhantomTemplate.Role.HEALER : PhantomTemplate.Role.DAMAGE)) && (PhantomHunterOutfit.caster(other) == caster) && free(other) && PhantomHunterManager.getInstance().acceptsInvite(template, near))
			{
				return other;
			}
		}
		return null;
	}

	private static void party(String name, Player buffer, PhantomTemplate template, Player owner, Player mage) throws InterruptedException
	{
		final PhantomTemplate mageTemplate = mage == null ? null : PhantomData.getInstance().getTemplate(mage.getName());
		PhantomFavors.getInstance().freeze(owner);
		PhantomClans.getInstance().testPlayer(owner);
		try
		{
			PhantomCompanionManager.getInstance().onInvited(owner, buffer, null);
			if (mage != null)
			{
				PhantomCompanionManager.getInstance().onInvited(owner, mage, null);
			}
			Thread.sleep(3000);
			final List<Player> all = new ArrayList<>(List.of(buffer, owner));
			if ((mage != null) && (mage.getParty() != null) && (mage.getParty() == owner.getParty()))
			{
				all.add(mage);
			}
			check(name + ": joined the party", (buffer.getParty() != null) && (buffer.getParty() == owner.getParty()), buffer.getName() + " (" + buffer.getLevel() + "), " + owner.getName() + " (" + owner.getLevel() + "), party of " + all.size());
			if (buffer.getParty() != owner.getParty())
			{
				return;
			}
			for (Player player : all)
			{
				player.stopAllEffects();
				if (player != owner)
				{
					player.teleToLocation(new Location(owner.getX() + 60, owner.getY(), owner.getZ()), false);
				}
			}
			Thread.sleep(2000);
			buffer.setCurrentMp(buffer.getMaxMp());
			PhantomSupport.orderBuff(buffer);

			final List<Integer> wanted = PhantomPartyBuffs.expected(buffer, all, SONGS);
			final long until = System.currentTimeMillis() + WAIT;
			List<String> missing = missing(buffer, all, wanted);
			while (!missing.isEmpty() && (System.currentTimeMillis() < until))
			{
				Thread.sleep(1000);
				if (buffer.getCurrentMp() < (buffer.getMaxMp() / 2))
				{
					buffer.setCurrentMp(buffer.getMaxMp());
				}
				missing = missing(buffer, all, wanted);
			}
			final boolean mass = !wanted.isEmpty();
			missing.stream().map(line -> Integer.parseInt(line.substring(0, line.indexOf(' ')))).distinct().forEach(id -> LOGGER.info(TAG + "why " + PhantomPartyBuffs.why(buffer, id, all)));
			check(name + ": songs and chants on everyone who needs them", missing.isEmpty() && (mass || "Prophet".equals(name)), "wanted " + wanted + ", missing " + missing + ", clan " + buffer.getClanId() + "/" + owner.getClanId() + ", MP " + (int) buffer.getCurrentMp());
			if (!mass)
			{
				while ((PhantomSupport.buffsFrom(buffer, owner).size() < 3) && (System.currentTimeMillis() < until))
				{
					Thread.sleep(1000);
				}
				check(name + ": single buffs on the owner", PhantomSupport.buffsFrom(buffer, owner).size() >= 3, PhantomSupport.buffsFrom(buffer, owner).size() + " buffs");
			}
			check(name + ": answers what buffs it has", PhantomBuffTalk.onChat(owner, Map.of(template, buffer), List.of(), "какие у тебя бафы?", false), "");
			check(name + ": keeps within the slots", buffer.getDanceCount() <= org.l2jmobius.gameserver.config.PlayerConfig.DANCES_MAX_AMOUNT, buffer.getDanceCount() + " songs, " + buffer.getBuffCount() + " buffs");
		}
		finally
		{
			PhantomCompanionManager.getInstance().release(template, true);
			if (mageTemplate != null)
			{
				PhantomCompanionManager.getInstance().release(mageTemplate, true);
			}
			PhantomFavors.getInstance().unfreeze(owner);
			PhantomClans.getInstance().testPlayer(null);
			if (owner.isInParty())
			{
				owner.leaveParty();
			}
		}
	}

	private static List<String> missing(Player buffer, List<Player> all, List<Integer> wanted)
	{
		final List<String> result = new ArrayList<>();
		for (int id : wanted)
		{
			for (Player player : all)
			{
				if (PhantomBuffPlan.suits(PhantomPartyBuffs.entries().get(id).aim(), PhantomHunterOutfit.caster(player), false) && !PhantomPartyBuffs.has(buffer, player, id))
				{
					result.add(id + " " + player.getName());
				}
			}
		}
		return result;
	}

	private static void check(String what, boolean ok, String detail)
	{
		if (ok)
		{
			_ok++;
		}
		else
		{
			_wrong++;
		}
		LOGGER.info(TAG + (ok ? "OK " : "WRONG ") + what + (detail.isEmpty() ? "" : " (" + detail + ")"));
	}
}
