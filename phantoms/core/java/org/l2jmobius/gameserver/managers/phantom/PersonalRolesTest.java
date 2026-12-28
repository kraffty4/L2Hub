// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompanionManager.Mode;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;

/**
 * Самопроверка {@code HuntersSelfTest = NEWBUDDIES} (docs/PHANTOMS.md, «Напарники всех ролей»; только на копии базы): владельца играет охотник, к нему по
 * одному приходят напарники новых ролей. У каждого: призыв и пати, класс по уровню, оружие, щит и стрелы, главное умение роли, приказы и подпись режима, уход из мира.
 */
final class PersonalRolesTest
{
	private static final Logger LOGGER = Logger.getLogger(PersonalRolesTest.class.getName());
	private static final String TAG = "SelfTest NEWBUDDIES: ";
	/** Главное умение роли: ключ профиля → id и уровень, с которого оно точно есть. */
	private static final Map<String, int[]> SKILLS = Map.of("paladin", new int[]
	{
		28,
		40
	}, "silver_ranger", new int[]
	{
		101,
		40
	}, "treasure_hunter", new int[]
	{
		30,
		44
	}, "swordsinger", new int[]
	{
		269,
		44
	}, "bladedancer", new int[]
	{
		274,
		44
	}, "warcryer", new int[]
	{
		1251,
		52
	}, "overlord", new int[]
	{
		1003,
		44
	}, "mana_elven_elder", new int[]
	{
		PhantomSupport.RECHARGE,
		40
	}, "mana_shillien_elder", new int[]
	{
		PhantomSupport.RECHARGE,
		40
	});

	private int _ok;
	private final List<String> _wrong = new ArrayList<>();

	private PersonalRolesTest()
	{
	}

	/**
	 * @param online охотники в мире
	 */
	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PersonalRolesTest().run(online));
	}

	private void run(List<Player> online)
	{
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		Player owner = null;
		for (Player player : online)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if ((template != null) && template.isHunter() && !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInOlympiadMode() && !player.isInCombat() && ((owner == null) || (player.getLevel() > owner.getLevel())))
			{
				owner = player;
			}
		}
		final List<PersonalBattleCatalog.Profile> profiles = PersonalBattleCatalog.PROFILES.stream().filter(profile -> (profile.duty() != null) && profile.present()).toList();
		if ((owner == null) || profiles.isEmpty())
		{
			LOGGER.info(TAG + "done, 0 ok, 1 wrong: " + (owner == null ? "no free hunter to play the owner" : "no new roles in the data of this chronicle") + ".");
			return;
		}

		PhantomFavors.getInstance().freeze(owner);
		owner.stopMove(null);
		owner.setTarget(null);
		LOGGER.info(TAG + "owner " + owner.getName() + ", level " + owner.getLevel() + ", companions " + profiles.size() + ".");
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			for (PersonalBattleCatalog.Profile profile : profiles)
			{
				check(owner, profile);
			}
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			for (PersonalBattleCatalog.Profile profile : profiles)
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(profile.name());
				if ((template != null) && PhantomCompanionManager.getInstance().isOwner(owner, template))
				{
					PhantomCompanionManager.getInstance().dismiss(owner, template, true);
				}
			}
			if (owner.isInParty())
			{
				owner.leaveParty();
			}
			PhantomFavors.getInstance().unfreeze(owner);
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private void check(Player owner, PersonalBattleCatalog.Profile profile) throws InterruptedException
	{
		final PhantomCompanionManager companions = PhantomCompanionManager.getInstance();
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(profile.name());
		final String who = template.getName() + " (" + profile.key() + "): ";
		if ((PhantomManager.getInstance().getPhantom(template) != null) || (PersonalSavedParty.reservation(owner, template) != null))
		{
			LOGGER.info(TAG + who + "busy or reserved by a player, skipped.");
			return;
		}

		final String error = companions.summon(owner, template);
		final boolean joined = (error == null) && waitUntil(() -> companions.isPartiedWith(owner, template), 8000);
		note(joined, who + "came and joined the party" + (error == null ? "" : ", refused: " + error));
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if (!joined || (phantom == null))
		{
			return;
		}

		final int level = phantom.getLevel();
		note((level == owner.getLevel()) && (phantom.getPlayerClass().getId() == template.getClassId(level)), who + "level " + level + ", class " + phantom.getPlayerClass().name());

		final PhantomTemplate.Gear gear = template.getGear(level);
		final Item weapon = phantom.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
		final Item shield = phantom.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND);
		note((weapon != null) && (weapon.getId() == gear.rhand) && ((gear.lhand == 0) || ((shield != null) && (shield.getId() == gear.lhand))), who + "wears " + (weapon == null ? "no weapon" : weapon.getName()) + (gear.lhand == 0 ? "" : shield == null ? ", no shield" : ", " + shield.getName()));
		final int ammo = PhantomHunterOutfit.ammoId(phantom);
		if (ammo > 0)
		{
			note(PhantomHunterOutfit.count(phantom, ammo) > 0, who + "has arrows, " + PhantomHunterOutfit.count(phantom, ammo));
		}

		final int[] skill = SKILLS.get(profile.key());
		if ((skill != null) && (level >= skill[1]))
		{
			note(phantom.getKnownSkill(skill[0]) != null, who + "knows the main skill " + skill[0]);
		}

		// Кто дерётся, у того приказы боя работают и подпись у каждого режима своя.
		final PhantomTemplate.Role role = template.getRole();
		if (role == PhantomTemplate.Role.BUFFER)
		{
			note(PersonalRoles.armed(phantom, template), who + "fights with a weapon when the buffs are up");
		}
		if (role == PhantomTemplate.Role.HEALER)
		{
			final boolean able = PersonalMana.able(phantom);
			note(!able || PersonalMana.duty(phantom), who + "is on mana from the start, knows Recharge " + able);
			if (able)
			{
				companions.order(owner, template, Order.NOMANA);
				final boolean off = !PersonalMana.duty(phantom);
				companions.order(owner, template, Order.MANA);
				note(off && PersonalMana.duty(phantom), who + "obeys the mana orders");
			}
		}
		else if ((role != PhantomTemplate.Role.BUFFER) || PersonalRoles.armed(phantom, template))
		{
			final List<String> labels = new ArrayList<>();
			for (Order order : List.of(Order.ASSIST, Order.HUNT, Order.LEAD, Order.FOLLOW, Order.STAY))
			{
				companions.order(owner, template, order);
				labels.add(companions.describe(owner, template));
			}
			companions.setMode(owner, template, Mode.ASSIST);
			note(labels.stream().distinct().count() == labels.size(), who + "says a different line in every mode: " + labels);
		}

		final String gone = companions.dismiss(owner, template, true);
		note((gone == null) && waitUntil(() -> !phantom.isInParty() && (PhantomManager.getInstance().getPhantom(template) == null), 8000), who + "left the party and the world");
	}

	private void note(boolean good, String what)
	{
		LOGGER.info(TAG + (good ? "ok " : "WRONG ") + what);
		if (good)
		{
			_ok++;
		}
		else
		{
			_wrong.add(what);
		}
	}

	private static boolean waitUntil(BooleanSupplier condition, long millis) throws InterruptedException
	{
		final long end = System.currentTimeMillis() + millis;
		while (System.currentTimeMillis() < end)
		{
			if (condition.getAsBoolean())
			{
				return true;
			}
			Thread.sleep(200);
		}
		return condition.getAsBoolean();
	}
}
