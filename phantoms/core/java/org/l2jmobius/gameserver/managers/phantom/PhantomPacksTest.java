// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;

/**
 * Самопроверка {@code HuntersSelfTest = PACKS} (только на копии базы, разделы 4.230–4.233): пачка делит мобов и слетается на чемпиона; пешка ведёт живого и отдаёт лидера по просьбе;
 * приходит и уходит твинк вторым окном; патилидер собирает пачку и ведёт её на место. Живого играет охотник, его держат на месте.
 */
final class PhantomPacksTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPacksTest.class.getName());
	private static final String TAG = "SelfTest PACKS: ";

	private final PhantomCompanionManager _companions = PhantomCompanionManager.getInstance();
	private final List<PhantomTemplate> _called = new ArrayList<>();
	private final List<String> _wrong = new ArrayList<>();
	private int _ok;

	private PhantomPacksTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomPacksTest().run(online));
	}

	private void run(List<Player> online)
	{
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			// Там, где есть кого бить: рядом хотя бы четыре свободных моба.
			final Player guest = online.stream().filter(player -> usable(player) && (player.getLevel() >= 40)).filter(player -> mobs(player).size() >= 4).min(Comparator.comparingInt(player -> Math.abs(player.getLevel() - 60))).orElse(null);
			if (guest == null)
			{
				_wrong.add("no hunter with free monsters around");
				return;
			}
			LOGGER.info(TAG + "the player is " + guest.getName() + " (" + guest.getLevel() + "), " + mobs(guest).size() + " free monsters around.");
			PhantomFavors.getInstance().freeze(guest);
			PhantomCompanionManager.playLiving(guest, true);
			try
			{
				guest.stopMove(null);
				guest.setTarget(null);
				shares(guest);
				leads(guest, online);
			}
			finally
			{
				for (PhantomTemplate template : _called)
				{
					if (_companions.isOwner(guest, template))
					{
						_companions.dismiss(guest, template, true);
					}
				}
				if (guest.isInParty())
				{
					guest.leaveParty();
				}
				PhantomCompanionManager.playLiving(guest, false);
				PhantomFavors.getInstance().unfreeze(guest);
			}
			gathers(online);
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private static boolean usable(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && template.isHunter() && !template.isReaper() && !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInOlympiadMode() && PhantomHunterManager.getInstance().isHunting(player);
	}

	private static List<Monster> mobs(Player player)
	{
		return World.getVisibleObjectsInRange(player, Monster.class, 1200).stream().filter(monster -> PhantomCompanionManager.freeFor(player, monster, player.getLevel() + 5) && (PhantomHunterOutfit.victimOf(monster) == null)).toList();
	}

	// ---------- Делёж мобов (4.230) ----------

	private void shares(Player guest) throws InterruptedException
	{
		final List<Player> pack = new ArrayList<>();
		for (Kind[] kinds : new Kind[][]
		{
			{Kind.WARRIOR, Kind.POLEARM},
			{Kind.ARCHER, Kind.DAGGER},
			{Kind.MAGE}
		})
		{
			final Player member = call(guest, kinds);
			if (member != null)
			{
				pack.add(member);
				_companions.order(guest, PhantomData.getInstance().getTemplate(member.getName()), Order.HUNT);
			}
		}
		note(pack.size() == 3, "three fighters came: " + pack.stream().map(member -> member.getName() + ' ' + PhantomPartyRoster.kindOf(member)).toList());
		if (pack.size() < 2)
		{
			return;
		}

		int most = 0;
		int samples = 0;
		int crowded = 0;
		for (long end = System.currentTimeMillis() + 60000; System.currentTimeMillis() < end; Thread.sleep(500))
		{
			keepAlive(guest, pack);
			final Map<Monster, Integer> hitters = hitters(pack);
			most = Math.max(most, hitters.size());
			for (Map.Entry<Monster, Integer> entry : hitters.entrySet())
			{
				samples++;
				if ((entry.getValue() > 1) && !entry.getKey().isChampion() && (PhantomPartyTargets.need(PhantomSpotWeights.health(entry.getKey()), entry.getKey().getLevel() - guest.getLevel(), false, false, 0) == 1) && ((entry.getKey().getCurrentHp() * 100) < (entry.getKey().getMaxHp() * 95)))
				{
					crowded++;
				}
			}
		}
		note(most >= 2, "everyone takes a monster of his own: " + most + " at a time");
		note((samples > 0) && ((crowded * 5) <= samples), "nobody crowds around an ordinary monster: " + crowded + " of " + samples + " glances");

		// Чемпион: слетаются все. Берём такого, на которого трое и должны пойти: по силам, без толпы родни, в пределах поводка.
		final List<Monster> around = World.getVisibleObjectsInRange(guest, Monster.class, 2500);
		final Monster champion = mobs(guest).stream().filter(monster -> (guest.calculateDistance2D(monster) <= PhantomCompanionManager.HUNT_LEASH) && (PhantomPartyHunt.relatives(monster, around) <= 1)
			&& (PhantomPartyTargets.need(PhantomSpotWeights.health(monster), monster.getLevel() - guest.getLevel(), true, false, 0) <= pack.size())).min(Comparator.comparingDouble(guest::calculateDistance2D)).orElse(null);
		if ((champion == null) || !crown(champion))
		{
			LOGGER.info(TAG + "no champion to check.");
			return;
		}
		final int[] together = new int[1];
		final boolean came = waitUntil(() ->
		{
			keepAlive(guest, pack);
			together[0] = Math.max(together[0], hitters(pack).getOrDefault(champion, 0));
			return together[0] == pack.size();
		}, 40000);
		// Третий мог отбиваться от своего моба: свой обидчик важнее помощи.
		note(came || (together[0] >= 2), "on a champion all together: " + together[0] + " of " + pack.size() + (champion.isDead() ? ", it is dead" : ""));
	}

	private static Map<Monster, Integer> hitters(List<Player> pack)
	{
		final Map<Monster, Integer> hitters = new HashMap<>();
		for (Player member : pack)
		{
			if ((member.getTarget() instanceof Monster monster) && !monster.isAlikeDead())
			{
				hitters.merge(monster, 1, Integer::sum);
			}
		}
		return hitters;
	}

	private static void keepAlive(Player guest, List<Player> pack)
	{
		guest.setCurrentHp(guest.getMaxHp());
		for (Player member : pack)
		{
			if (!member.isDead())
			{
				member.setCurrentHp(member.getMaxHp());
				member.setCurrentMp(member.getMaxMp());
			}
		}
	}

	/** Чемпионы в каждой хронике свои: сделать моба чемпионом можно только через её настройки. */
	private static boolean crown(Monster monster)
	{
		try
		{
			final Object kind = Class.forName("org.l2jmobius.gameserver.config.custom.ChampionMonstersConfig").getField("CHAMPION_BLUE").get(null);
			for (Method method : monster.getClass().getMethods())
			{
				if (method.getName().equals("setChampion") && (method.getParameterCount() == 1) && (kind != null))
				{
					method.invoke(monster, kind);
					return monster.isChampion();
				}
			}
		}
		catch (ReflectiveOperationException e)
		{
			LOGGER.info(TAG + "no champions here: " + e + ".");
		}
		return false;
	}

	// ---------- Пешка-патилидер (4.231) и второе окно (4.232) ----------

	private void leads(Player guest, List<Player> online) throws InterruptedException
	{
		for (PhantomTemplate template : List.copyOf(_called))
		{
			_companions.dismiss(guest, template, true);
		}
		if (guest.isInParty())
		{
			guest.leaveParty();
		}
		final Player leader = online.stream().filter(player -> (player != guest) && usable(player) && (player.getLevel() >= 40) && (mobs(player).size() >= 4)).min(Comparator.comparingInt(player -> Math.abs(player.getLevel() - guest.getLevel()))).orElse(null);
		if (leader == null)
		{
			_wrong.add("no hunter to lead");
			return;
		}
		guest.teleToLocation(leader.getLocation(), false);
		Thread.sleep(2500);
		final Party party = new Party(leader, PartyDistributionType.BY_TURN);
		leader.setParty(party);
		guest.joinParty(party);
		PhantomPartyLead.begin(leader, guest, System.currentTimeMillis());
		Thread.sleep(6000);
		note(party.isLeader(leader) && PhantomHunterParty.getInstance().isLeader(leader), leader.getName() + " (" + leader.getLevel() + ") keeps the lead after the player joins");
		note(PhantomPartyLead.hint(guest), "an order to a pawn that leads gets a hint");
		note(!PhantomPartyLead.onChat(guest, "ты веди"), "«ты веди» is not a request for the lead");
		note(PhantomPartyLead.onChat(guest, "давай я поведу") && (guest.getParty() == party) && party.isLeader(guest), "«давай я поведу»: the player leads");
		note((_companions.commanderOf(leader) == guest) && !PhantomHunterParty.getInstance().isLeader(leader), "and the pawn obeys him");

		// Без боя барду петь незачем.
		_companions.order(guest, PhantomData.getInstance().getTemplate(leader.getName()), Order.HUNT);
		final PhantomSecondWindow.Window window = PhantomSecondWindow.Window.DANCER;
		if (!PhantomSecondWindow.openForTest(leader, window))
		{
			note(false, "the second window starts");
			return;
		}
		final Set<Player> before = new HashSet<>(party.getMembers());
		note(waitUntil(() -> party.getMembers().stream().anyMatch(member -> !before.contains(member)), 300000), "the second window comes in");
		final Player twin = party.getMembers().stream().filter(member -> !before.contains(member)).findFirst().orElse(null);
		if (twin == null)
		{
			PhantomSecondWindow.closeForTest(leader);
			return;
		}
		note((PhantomPartyRoster.kindOf(twin) == Kind.BARD) && (Math.abs(twin.getLevel() - leader.getLevel()) <= 1), twin.getName() + " (" + twin.getLevel() + " " + twin.getPlayerClass().name() + ") is a bard of the same level");
		note((_companions.ownerId(twin) == guest.getObjectId()) && (_companions.commanderOf(twin) == guest) && PhantomManager.getInstance().isPhantom(twin), "he obeys the same player");
		note(PhantomSecondWindow.mainOf(twin) == leader, "his owner answers for him");
		note(waitUntil(twin::isCastingNow, 60000), "he sings or dances");
		note(waitUntil(() -> PhantomSecondWindow.busyElsewhere(leader, System.currentTimeMillis()), 60000), "and his owner waits meanwhile");
		PhantomSecondWindow.closeForTest(leader);
		note(waitUntil(() -> World.getPlayer(twin.getObjectId()) == null, 10000) && !party.containsPlayer(twin), "the second window is closed, the twin is gone");
		_companions.release(PhantomData.getInstance().getTemplate(leader.getName()), true);
	}

	// ---------- Патилидер пешек (4.233) ----------

	private void gathers(List<Player> online) throws InterruptedException
	{
		Player leader = null;
		for (Player player : online)
		{
			if (usable(player) && (player.getLevel() >= 45) && PhantomPackLeader.gatherForTest(player, System.currentTimeMillis()))
			{
				leader = player;
				break;
			}
		}
		note(leader != null, "a pack leader gathers a pack");
		if (leader == null)
		{
			return;
		}
		final Player chief = leader;
		final Party party = chief.getParty();
		final HuntSpot from = PhantomHunterManager.getInstance().spotOf(chief);
		LOGGER.info(TAG + chief.getName() + " (" + chief.getLevel() + ") leads " + party.getMembers().stream().map(member -> member.getName() + ' ' + PhantomPartyRoster.kindOf(member) + ' ' + member.getLevel()).toList() + " from " + (from == null ? "nowhere" : from.name) + ".");
		note((party.getMemberCount() >= 3) && (party.getMemberCount() <= 6), "of three to six: " + party.getMemberCount());
		note(waitUntil(() -> party.getMembers().stream().allMatch(member -> member.calculateDistance2D(chief) <= 2500), 90000), "they come together");
		note(waitUntil(() -> PhantomHunterManager.getInstance().spotOf(chief) != from, 300000), "he leads them to another place");
		final HuntSpot to = PhantomHunterManager.getInstance().spotOf(chief);
		if ((to != null) && (to != from))
		{
			LOGGER.info(TAG + "the place is " + to.name + " (" + to.min + "-" + to.max + "): " + PhantomPacks.why(chief, to) + ".");
			note(PhantomPacks.needsPack(to), "one has nothing to do there");
			note(waitUntil(() -> (chief.calculateDistance2D(to.entry) <= (to.radius * 1.5)) || !chief.isInParty(), 180000) && chief.isInParty(), "they get there alive");
			if (chief.isInParty())
			{
				town(chief, party);
			}
		}
	}

	// ---------- В город всей пачкой (4.242) ----------

	private void town(Player chief, Party party) throws InterruptedException
	{
		PhantomHunterManager.getInstance().emptyForTest(chief);
		if (!waitUntil(() -> PhantomPackTown.travels(chief) || !chief.isInParty(), 180000) || !chief.isInParty())
		{
			note(false, "the leader is out of shots: the pack goes to town");
			return;
		}
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(chief);
		final List<Player> pack = List.copyOf(party.getMembers());
		final long left = PhantomHunterParty.getInstance().left(chief, System.currentTimeMillis());
		note(waitUntil(() -> pack.stream().allMatch(PhantomCompat::isInTown), 30000), "all " + pack.size() + " are in town");
		note(waitUntil(() -> !PhantomPackTown.travels(chief), PhantomPackTownModel.LIMIT + 60000), "they come back");
		note(PhantomHunterParty.getInstance().left(chief, System.currentTimeMillis()) >= (left - 60000), "the time in town does not count");
		note(waitUntil(() -> pack.stream().noneMatch(PhantomCompat::isInTown) && pack.stream().allMatch(member -> member.calculateDistance2D(chief) <= 2500), 240000), "together again: " + party.getMemberCount() + " of " + pack.size());
		final HuntSpot now = PhantomHunterManager.getInstance().spotOf(chief);
		LOGGER.info(TAG + "from " + (spot == null ? "nowhere" : spot.name) + " back to " + (now == null ? "nowhere" : now.name) + ".");
		note(chief.isInParty() && (party.getMemberCount() >= (pack.size() - 1)), "the party is the same");
	}

	// ---------- Общее ----------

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
				if ((_companions.summon(owner, template) == null) && waitUntil(() -> _companions.isPartiedWith(owner, template), 8000))
				{
					_called.add(template);
					return PhantomManager.getInstance().getPhantom(template);
				}
			}
		}
		return null;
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
