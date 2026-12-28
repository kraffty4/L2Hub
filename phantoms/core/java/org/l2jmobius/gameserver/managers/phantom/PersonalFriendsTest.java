// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Самопроверка {@code HuntersSelfTest = FRIENDS} (только на копии базы, разделы 4.220 и 4.224): двух друзей играют двое охотников, их держат на месте. Пати ведёт первый, второй приводит своего напарника;
 * паузы у каждого свои; лидерство от пешки возвращается живому; делёж лута меняется; без хозяина лекарь лечит друга; профет подменяет лекаря.
 */
final class PersonalFriendsTest
{
	private static final Logger LOGGER = Logger.getLogger(PersonalFriendsTest.class.getName());
	private static final String TAG = "SelfTest FRIENDS: ";
	/** Такого игрока в мире нет: напарник решит, что хозяина выкинуло. */
	private static final int NOBODY = 1;

	private final PhantomCompanionManager _companions = PhantomCompanionManager.getInstance();
	private final List<PhantomTemplate> _called = new ArrayList<>();
	private final List<String> _wrong = new ArrayList<>();
	private int _ok;

	private PersonalFriendsTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PersonalFriendsTest().run(online));
	}

	private void run(List<Player> online)
	{
		final List<Player> free = online.stream().filter(PersonalFriendsTest::usable).sorted(Comparator.comparingInt((Player player) -> Math.abs(player.getLevel() - 45))).limit(2).toList();
		if (free.size() < 2)
		{
			LOGGER.info(TAG + "done, 0 ok, 1 wrong: no two free hunters to play the friends.");
			return;
		}
		final Player first = free.get(0);
		final Player second = free.get(1);
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		LOGGER.info(TAG + "friends " + first.getName() + " (" + first.getLevel() + ") and " + second.getName() + " (" + second.getLevel() + ").");
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			for (Player friend : free)
			{
				PhantomFavors.getInstance().freeze(friend);
				PhantomCompanionManager.playLiving(friend, true);
				friend.stopMove(null);
				friend.setTarget(null);
			}
			second.teleToLocation(first.getLocation(), false);
			Thread.sleep(2000);
			play(first, second);
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			for (PhantomTemplate template : _called)
			{
				for (Player friend : free)
				{
					if (_companions.isOwner(friend, template))
					{
						_companions.dismiss(friend, template, true);
					}
				}
			}
			for (Player friend : free)
			{
				if (friend.isInParty())
				{
					friend.leaveParty();
				}
				PhantomCompanionManager.playLiving(friend, false);
				PhantomFavors.getInstance().unfreeze(friend);
			}
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private static boolean usable(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && template.isHunter() && !template.isReaper() && !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInOlympiadMode() && !player.isInCombat() && !player.isInStoreMode();
	}

	private void play(Player first, Player second) throws Exception
	{
		final Party party = new Party(first, PartyDistributionType.RANDOM);
		first.setParty(party);
		second.joinParty(party);
		note((first.getParty() == party) && (second.getParty() == party) && party.isLeader(first), "two friends are in one party, the first leads");

		// 1. Каждый приводит своего, второй — не будучи лидером.
		final Player healer = call(first, Kind.HEALER, Kind.ELDER);
		final Player fighter = call(second, Kind.TANK, Kind.WARRIOR, Kind.ARCHER, Kind.DAGGER, Kind.POLEARM);
		note((healer != null) && (healer.getParty() == party) && (_companions.ownerId(healer) == first.getObjectId()), "the leader brings a healer");
		note((fighter != null) && (fighter.getParty() == party) && (_companions.ownerId(fighter) == second.getObjectId()), "the friend brings his own fighter into the same party");
		if ((healer == null) || (fighter == null))
		{
			return;
		}
		final PhantomTemplate healerTemplate = PhantomData.getInstance().getTemplate(healer.getName());

		final PhantomTemplate fighterTemplate = PhantomData.getInstance().getTemplate(fighter.getName());

		// 2. Тактику говорит патилидер, и чужому личному напарнику тоже; лечить и бафать просит любой.
		note(_companions.commanderOf(fighter) == first, "the leader commands the friend's companion too");
		note(_companions.order(second, fighterTemplate, Order.HUNT).startsWith("нельзя") && _companions.order(first, fighterTemplate, Order.HUNT).startsWith("сделано"), "tactics: the fighter listens to the leader, not to his owner");
		second.setCurrentHp(second.getMaxHp() * 0.6);
		note(_companions.order(second, healerTemplate, Order.HEAL).startsWith("сделано") && _companions.mayOrder(second, healerTemplate, Order.BUFF), "anybody alive may ask for a heal and buffs");
		note(!_companions.mayOrder(second, healerTemplate, Order.LEAVE) && _companions.mayOrder(second, fighterTemplate, Order.LEAVE), "only the owner lets a companion go");
		note(_companions.follows(fighter, first) && !_companions.follows(fighter, second), "the fighter follows the leader");
		_companions.order(first, fighterTemplate, Order.LEAD);
		note(!_companions.follows(fighter, first), "the one who leads is not waited for");
		_companions.order(first, fighterTemplate, Order.ASSIST);

		// До развода по карте: если здесь лечит, а после — нет, виноват перенос, а не лекарь.
		note(heals(healer, second, 20000), "the healer of the first friend heals the second side by side");

		// 3. Друзья разошлись: напарник остаётся со своим хозяином, и паузы у них раздельные.
		// Копия: getLocation отдаёт живую ссылку, и возврат «туда» оставил бы его на месте.
		final Location here = new Location(second.getX(), second.getY(), second.getZ());
		final Location there = away(first);
		second.teleToLocation(there, false);
		Thread.sleep(2500);
		note((_companions.commanderOf(fighter) == second) && _companions.mayOrder(second, fighterTemplate, Order.HUNT), "friends are apart: he obeys his owner again");
		fighter.teleToLocation(there, false);
		Thread.sleep(2500);
		boolean ownRests = false;
		boolean otherRests = false;
		for (int i = 0; (i < 30) && !ownRests; i++)
		{
			fighter.setCurrentHp(fighter.getMaxHp() * 0.2);
			ownRests = PhantomPartyMind.state(second, System.currentTimeMillis()) == PhantomPartyMind.State.PAUSE;
			otherRests |= PhantomPartyMind.state(first, System.currentTimeMillis()) == PhantomPartyMind.State.PAUSE;
			Thread.sleep(200);
		}
		note(ownRests, "the second friend's pack rests when his fighter is hurt");
		note(!otherRests, "the first friend's pack far away does not");
		second.teleToLocation(here, false);
		fighter.teleToLocation(here, false);
		Thread.sleep(3000);
		LOGGER.info(TAG + "back together: " + second.getName() + " is " + (int) second.calculateDistance2D(healer) + " from the healer, teleporting " + second.isTeleporting() + ", healer sits " + healer.isSitting() + ", casts " + healer.isCastingNow() + ", commander " + (_companions.commanderOf(healer) == first ? "the leader" : "another") + ".");

		// 4. Лекарь первого лечит второго, а когда хозяина выкинуло — тоже.
		note(heals(healer, second, 20000), "the healer of the first friend heals the second");
		_companions.setOwnerForTest(healerTemplate, NOBODY);
		note(heals(healer, second, 20000), "he still heals the friend when his owner is thrown out of the game");
		note(!healer.isDead() && (healer.getParty() == party), "and stays in the party");
		_companions.setOwnerForTest(healerTemplate, first.getObjectId());

		// 5. Лидером стала пешка — лидерство возвращается её хозяину.
		party.changePartyLeader(fighter.getName());
		note(party.isLeader(fighter) || party.isLeader(second), "a pawn got the lead");
		note(waitUntil(() -> party.isLeader(second), 8000), "and gave it to his owner, the leader is " + party.getLeader().getName());
		party.changePartyLeader(first.getName());

		// 6. Делёж меняется: за пешек отвечает сервер. На Interlude и Epilogue в готовой пати его не меняют.
		final Method request = method(party, "requestLootChange", PartyDistributionType.class);
		final Method answer = method(party, "answerLootChangeRequest", Player.class, boolean.class);
		if ((request != null) && (answer != null))
		{
			request.invoke(party, PartyDistributionType.BY_TURN);
			answer.invoke(party, second, true);
			note(waitUntil(() -> party.getDistributionType() == PartyDistributionType.BY_TURN, 8000), "the loot rule changes with pawns in the party: " + party.getDistributionType());
		}

		// 7. Без лекаря лечит профет.
		_companions.dismiss(first, healerTemplate, true);
		final Player prophet = call(first, Kind.BUFFER);
		if (prophet == null)
		{
			LOGGER.info(TAG + "no free prophet, the stand-in is not checked.");
			return;
		}
		note(waitUntil(() -> !healer.isInParty(), 8000), "the healer is gone");
		note(heals(prophet, second, 40000), "the prophet (" + prophet.getLevel() + ") stands in for the healer");
	}

	/** Твёрдая земля далеко отсюда: там стоит другой охотник. */
	private static Location away(Player from)
	{
		return World.getPlayers().stream().filter(player -> (player.getInstanceId() == 0) && !player.isDead() && (player.calculateDistance2D(from) > 6000)).min(Comparator.comparingDouble(player -> player.calculateDistance2D(from))).map(Player::getLocation).orElse(new Location(from.getX() + 6000, from.getY(), from.getZ()));
	}

	/** Позвать свободного напарника одной из ролей. */
	private Player call(Player owner, Kind... kinds) throws InterruptedException
	{
		for (Kind kind : kinds)
		{
			for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
			{
				if ((template.getProfession() != null) || _called.contains(template) || (PhantomManager.getInstance().getPhantom(template) != null) || (PersonalCompanionClans.access(owner, template) != null) || (PersonalSavedParty.reservation(owner, template) != null))
				{
					continue;
				}
				final var playerClass = org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass.getPlayerClass(template.getClassId(owner.getLevel()));
				if ((playerClass == null) || (PhantomPartyRoster.kind(playerClass.name(), playerClass.isMage()) != kind))
				{
					continue;
				}
				final String error = _companions.summon(owner, template);
				if ((error == null) && waitUntil(() -> _companions.isPartiedWith(owner, template), 8000))
				{
					_called.add(template);
					return PhantomManager.getInstance().getPhantom(template);
				}
				LOGGER.info(TAG + template.getName() + " did not come to " + owner.getName() + ": " + error + ".");
			}
		}
		return null;
	}

	/** Ранить друга и подождать, пока этот его вылечит: ждём каста именно от него. */
	private static boolean heals(Player healer, Player hurt, long millis) throws InterruptedException
	{
		// Прошлый каст в счёт не идёт: друг здоров, лекарь отпустил цель.
		hurt.setCurrentHp(hurt.getMaxHp());
		if (!waitUntil(() -> !healer.isCastingNow(), 10000))
		{
			return false;
		}
		healer.setTarget(null);
		healer.setCurrentMp(healer.getMaxMp());
		hurt.setCurrentHp(hurt.getMaxHp() * 0.3);
		return waitUntil(() ->
		{
			if ((healer.getTarget() == hurt) && healer.isCastingNow())
			{
				return true;
			}
			if ((hurt.getCurrentHp() * 100) > (hurt.getMaxHp() * 45))
			{
				hurt.setCurrentHp(hurt.getMaxHp() * 0.3);
			}
			return false;
		}, millis);
	}

	private static Method method(Party party, String name, Class<?>... types)
	{
		try
		{
			return party.getClass().getMethod(name, types);
		}
		catch (NoSuchMethodException e)
		{
			return null;
		}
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
			Thread.sleep(100);
		}
		return condition.getAsBoolean();
	}
}
