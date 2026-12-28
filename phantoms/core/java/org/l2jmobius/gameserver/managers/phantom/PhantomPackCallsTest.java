// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;
import org.l2jmobius.gameserver.managers.phantom.PhantomPartyPlan.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomRetreatModel.Stage;

/**
 * Самопроверка {@code HuntersSelfTest = PACKCALLS} (только на копии базы, раздел 4.236): пачка с мёртвым лекарем спрашивает живого, держится по его слову, по слову же отходит,
 * отдыхает и возвращается. Потом крик патилидера: отказ не по уровню, «+», окно приглашения, ведёт по-прежнему пешка. И профет вторым окном: пришёл, обкастовал, ушёл, а во второй раз — не с полной маной (4.232).
 * Живого играет охотник.
 */
final class PhantomPackCallsTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPackCallsTest.class.getName());
	private static final String TAG = "SelfTest PACKCALLS: ";
	/** Столько мобов натравить: трое пешек при 40 % здоровья столько не добьют. */
	private static final int CROWD = 5;
	private static final Set<Kind> FIGHTERS = Set.of(Kind.WARRIOR, Kind.POLEARM, Kind.DAGGER, Kind.ARCHER, Kind.MAGE);

	private final PhantomCompanionManager _companions = PhantomCompanionManager.getInstance();
	private final List<PhantomTemplate> _called = new ArrayList<>();
	private final List<String> _wrong = new ArrayList<>();
	private int _ok;

	private PhantomPackCallsTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomPackCallsTest().run(online));
	}

	private void run(List<Player> online)
	{
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		final boolean wasRetreat = PhantomPartyConfig.PHANTOM_PARTY_RETREAT;
		final boolean wasCalls = PhantomHuntersConfig.HUNTER_PACK_CALLS;
		final boolean wasLeaders = PhantomHuntersConfig.HUNTER_PACK_LEADERS;
		final boolean wasLeads = PhantomHuntersConfig.HUNTER_LEADS_PLAYERS;
		final boolean wasWindow = PhantomHuntersConfig.HUNTER_SECOND_WINDOW;
		Player guest = null;
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			PhantomPartyConfig.PHANTOM_PARTY_RETREAT = true;
			PhantomHuntersConfig.HUNTER_PACK_CALLS = true;
			PhantomHuntersConfig.HUNTER_PACK_LEADERS = true;
			PhantomHuntersConfig.HUNTER_LEADS_PLAYERS = true;
			PhantomHuntersConfig.HUNTER_SECOND_WINDOW = true;
			// Боец: второго певца, шамана и профета пачка не берёт, и на «+» такому откажут.
			guest = online.stream().filter(player -> usable(player) && FIGHTERS.contains(PhantomPartyRoster.kindOf(player)) && (player.getLevel() >= 40) && (mobs(player).size() >= CROWD) && (away(player) != null)).min(Comparator.comparingInt(player -> Math.abs(player.getLevel() - 60))).orElse(null);
			if (guest == null)
			{
				_wrong.add("no hunter with a crowd of monsters and a way out");
				return;
			}
			LOGGER.info(TAG + "the player is " + guest.getName() + " (" + guest.getLevel() + "), " + mobs(guest).size() + " monsters around.");
			PhantomFavors.getInstance().freeze(guest);
			PhantomCompanionManager.playLiving(guest, true);
			guest.stopMove(null);
			guest.setTarget(null);
			retreats(guest);
			leaveAll(guest);
			calls(guest, online);
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			if (guest != null)
			{
				leaveAll(guest);
				PhantomCompanionManager.playLiving(guest, false);
				PhantomFavors.getInstance().unfreeze(guest);
			}
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			PhantomPartyConfig.PHANTOM_PARTY_RETREAT = wasRetreat;
			PhantomHuntersConfig.HUNTER_PACK_CALLS = wasCalls;
			PhantomHuntersConfig.HUNTER_PACK_LEADERS = wasLeaders;
			PhantomHuntersConfig.HUNTER_LEADS_PLAYERS = wasLeads;
			PhantomHuntersConfig.HUNTER_SECOND_WINDOW = wasWindow;
			PhantomSupport.setTownBuffer(null);
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private void leaveAll(Player guest)
	{
		for (PhantomTemplate template : _called)
		{
			if (_companions.isOwner(guest, template))
			{
				_companions.dismiss(guest, template, true);
			}
		}
		_called.clear();
		if (guest.isInParty())
		{
			guest.leaveParty();
		}
	}

	// ---------- Отход ----------

	private void retreats(Player guest) throws InterruptedException
	{
		final List<Player> pack = new ArrayList<>();
		for (Kind[] kinds : new Kind[][]
		{
			{Kind.HEALER, Kind.ELDER},
			{Kind.TANK, Kind.WARRIOR},
			{Kind.WARRIOR, Kind.POLEARM, Kind.DAGGER, Kind.ARCHER}
		})
		{
			final Player member = call(guest, kinds);
			if (member != null)
			{
				pack.add(member);
				_companions.order(guest, PhantomData.getInstance().getTemplate(member.getName()), Order.FOLLOW);
			}
		}
		if (pack.size() < 3)
		{
			_wrong.add("no healer and two fighters to call: " + pack.size());
			return;
		}
		final Player healer = pack.get(0);
		// След: пришли издалека к мобам.
		final Location field = new Location(guest.getX(), guest.getY(), guest.getZ());
		final Location from = away(guest);
		guest.teleToLocation(from, false);
		Thread.sleep(3000);
		pack.forEach(member -> member.teleToLocation(from, false));
		Thread.sleep(3000);
		guest.setRunning();
		waitUntil(() ->
		{
			keep(guest, pack, 100);
			if (!guest.isMoving() && !PhantomHunterManager.runRoute(guest, field))
			{
				PhantomHunterManager.runTo(guest, field);
			}
			return guest.calculateDistance2D(field) <= 150;
		}, 60000);
		guest.stopMove(null);
		final double way = guest.calculateDistance2D(from);
		// Отставшему дают добежать.
		final boolean together = waitUntil(() ->
		{
			keep(guest, pack, 100);
			return pack.stream().allMatch(member -> member.calculateDistance2D(guest) <= 600);
		}, 10000);
		note((way >= PhantomRetreatModel.NEAREST) && together, "the pack walked " + (int) way + " to the monsters");

		// 1. Живой на ногах: лекарь лёг, мобов толпа — спрашивают, но без ответа не бегут.
		healer.doDie(null);
		note(waitUntil(() -> trouble(guest, pack) && (PhantomPartyRetreat.stageOf(guest) == Stage.ASK), 40000), "the healer is down, " + CROWD + " monsters: the pack asks the player");
		long end = System.currentTimeMillis() + 5000;
		boolean ran = false;
		while (System.currentTimeMillis() < end)
		{
			trouble(guest, pack);
			ran |= PhantomPartyRetreat.active(guest);
			Thread.sleep(300);
		}
		note(!ran, "and does not run without his word");

		// 2. «Держимся»: ни вопроса, ни бегства. Потом передумал.
		note(PhantomPartyRetreat.onChat(guest, "держимся") && (PhantomPartyRetreat.stageOf(guest) == Stage.NONE), "«держимся» is heard");
		end = System.currentTimeMillis() + 6000;
		boolean asked = false;
		while (System.currentTimeMillis() < end)
		{
			trouble(guest, pack);
			asked |= PhantomPartyRetreat.stageOf(guest) != Stage.NONE;
			Thread.sleep(300);
		}
		note(!asked, "and nobody asks again");
		final Player runner = pack.get(2);
		note(PhantomPartyRetreat.onChat(guest, "отходим!") && waitUntil(() -> trouble(guest, pack) && (PhantomPartyRetreat.stageOf(guest) == Stage.RUN), 4000), "«отходим»: the pack runs");
		note(waitUntil(() -> trouble(guest, pack) && (runner.calculateDistance2D(field) >= (PhantomRetreatModel.NEAREST - 250)), 40000), runner.getName() + " is " + (int) runner.calculateDistance2D(field) + " away from the fight");
		note(waitUntil(() -> calm(guest, pack) && (PhantomPartyRetreat.stageOf(guest) == Stage.REST), 45000), "everybody got there: " + pack.stream().map(member -> member.getName() + ' ' + (int) member.calculateDistance2D(from)).toList());
		note(waitUntil(() ->
		{
			keep(guest, pack, 100);
			return PhantomPartyRetreat.stageOf(guest) == Stage.NONE;
		}, 70000), "they rest and stop retreating");
		note(waitUntil(() -> runner.calculateDistance2D(guest) <= 500, 60000), "and come back to the player");
	}

	/** Толпа бьёт пачку, а все ранены: добить не выйдет. Живой и мёртвый лекарь остаются как есть. */
	private static boolean trouble(Player guest, List<Player> pack)
	{
		keep(guest, pack, 40);
		final List<Player> standing = pack.stream().filter(member -> !member.isDead()).toList();
		if (standing.isEmpty())
		{
			return true;
		}
		int angry = 0;
		for (Monster monster : World.getVisibleObjectsInRange(guest, Monster.class, 1500))
		{
			if ((angry < CROWD) && !monster.isAlikeDead() && !monster.isRaid())
			{
				final Player victim = standing.get(angry % standing.size());
				angry++;
				// Добитый моб беды не убавит: здоровье им возвращают.
				monster.setCurrentHp(monster.getMaxHp());
				if (PhantomCompat.attackTarget(monster) == null)
				{
					monster.addDamageHate(victim, 0, 5000);
					monster.setRunning();
					monster.getAI().setIntentionAttack(victim);
				}
			}
		}
		return true;
	}

	/** Погоню снять: проверяется дорога, а не то, отстанут ли мобы. */
	private static boolean calm(Player guest, List<Player> pack)
	{
		keep(guest, pack, 40);
		for (Monster monster : World.getVisibleObjectsInRange(guest, Monster.class, 2500))
		{
			if (!monster.isAlikeDead() && (PhantomCompat.attackTarget(monster) != null))
			{
				monster.clearAggroList();
				monster.getAI().setIntentionActive();
			}
		}
		return true;
	}

	private static void keep(Player guest, List<Player> pack, int percent)
	{
		final List<Player> all = new ArrayList<>(pack);
		all.add(guest);
		for (Player member : all)
		{
			if (!member.isDead())
			{
				member.setCurrentHp((member.getMaxHp() * percent) / 100.0);
				member.setCurrentMp(member.getMaxMp());
			}
		}
	}

	/** Куда отойти на тысячу с лишним по прямой. */
	private static Location away(Player player)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		for (int distance : new int[]
		{
			1500,
			1200,
			1000
		})
		{
			for (int turn = 0; turn < 16; turn++)
			{
				final int x = player.getX() + (int) (Math.cos((turn * Math.PI) / 8) * distance);
				final int y = player.getY() + (int) (Math.sin((turn * Math.PI) / 8) * distance);
				final int z = geo.getHeight(x, y, player.getZ());
				if ((Math.abs(z - player.getZ()) <= 300) && PhantomCompat.canMoveToTarget(geo, player.getX(), player.getY(), player.getZ(), x, y, z, player.getInstanceId()))
				{
					return new Location(x, y, z);
				}
			}
		}
		return null;
	}

	// ---------- Крик и «+» ----------

	private void calls(Player guest, List<Player> online) throws InterruptedException
	{
		Player found = null;
		for (Player player : online.stream().filter(player -> (player != guest) && usable(player) && (Math.abs(player.getLevel() - guest.getLevel()) <= PhantomPackCallModel.LEVEL_GAP)).toList())
		{
			if (PhantomPackLeader.gatherForTest(player, System.currentTimeMillis()))
			{
				found = player;
				break;
			}
		}
		note(found != null, "a pack leader of the player's level gathers a pack");
		if (found == null)
		{
			return;
		}
		final Player leader = found;
		final Party party = leader.getParty();
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(leader);
		final String place = spot == null ? "Aden" : spot.name;
		note(!PhantomPackCall.onShout(guest, "+", false), "nobody has shouted: «+» is just a word");
		note(PhantomPackCall.cryForTest(leader, place, System.currentTimeMillis()), leader.getName() + " (" + leader.getLevel() + ") shouts");

		final Player stranger = online.stream().filter(player -> usable(player) && (Math.abs(player.getLevel() - leader.getLevel()) > (PhantomPackCallModel.LEVEL_GAP + 3))).findFirst().orElse(null);
		if (stranger != null)
		{
			PhantomCompanionManager.playLiving(stranger, true);
			final boolean answered = PhantomPackCall.onShout(stranger, "+", false);
			PhantomCompanionManager.playLiving(stranger, false);
			note(answered && !stranger.isProcessingRequest(), "a stranger of level " + stranger.getLevel() + " is refused");
		}
		note(!PhantomPackCall.onShout(guest, "+16 продам", false), "a trade is not an answer");
		note(PhantomPackCall.onShout(guest, "+", false) && guest.isProcessingRequest() && !guest.isInParty(), "«+»: the player gets the invitation window");
		// Живой нажал «да».
		guest.joinParty(party);
		note(waitUntil(() -> PhantomPartyLead.leads(leader), 8000) && party.isLeader(leader) && PhantomHunterParty.getInstance().isLeader(leader), "he joins, the pawn still leads");
		note(PhantomPartyLead.hint(guest), "and says how to take the lead");
		asksForTown(leader, guest);
		final int size = party.getMemberCount();
		guest.leaveParty();
		Thread.sleep(6000);
		note(PhantomHunterParty.getInstance().isLeader(leader) && (party.getMemberCount() >= (size - 2)), "he leaves, the pack goes on: " + party.getMemberCount());
		visits(leader, party);
	}

	// ---------- «Заскочим в город?» (4.242) ----------

	private void asksForTown(Player leader, Player guest) throws InterruptedException
	{
		PhantomHunterManager.getInstance().emptyForTest(leader);
		final BooleanSupplier refused = () ->
		{
			if (!leader.isTeleporting() && !guest.isTeleporting() && (guest.calculateDistance2D(leader) > 1200))
			{
				guest.teleToLocation(leader.getLocation(), false);
			}
			return PhantomPackTown.onChat(guest, "нет");
		};
		if (!waitUntil(refused, 180000))
		{
			note(false, "the leader asks the player to go to town");
			return;
		}
		Thread.sleep(8000);
		note(!PhantomPackTown.travels(leader) && leader.isInParty(), "the player refuses, they stay");
		note(PhantomPackTown.onChat(guest, "ладно, го в город") && waitUntil(() -> PhantomPackTown.travels(leader), 120000), "«го в город»: they go");
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(leader);
		note(waitUntil(() -> !PhantomPackTown.travels(leader), PhantomPackTownModel.LIMIT + 60000) && (PhantomHunterManager.getInstance().spotOf(leader) == spot), "the player stayed, they come back to him");
		note(waitUntil(() -> (leader.calculateDistance2D(guest) <= 2500) && !PhantomCompat.isInTown(leader), 240000) && leader.isInParty() && (guest.getParty() == leader.getParty()), "and he is still with them");
	}

	// ---------- «Бафнуть и выйти» (4.232) ----------

	private void visits(Player leader, Party party) throws InterruptedException
	{
		PhantomSupport.setTownBuffer(false);
		final int size = party.getMemberCount();
		double before = 0;
		for (int time = 1; time <= 2; time++)
		{
			party.getMembers().forEach(Player::stopAllEffects);
			if (!PhantomSecondWindow.openForTest(leader, PhantomSecondWindow.Window.PROPHET))
			{
				note(false, "a prophet starts as a second window");
				return;
			}
			if (!waitUntil(() -> PhantomSecondWindow.twinOf(leader) != null, 90000))
			{
				note(false, "the prophet comes in");
				PhantomSecondWindow.closeForTest(leader);
				return;
			}
			final Player twin = PhantomSecondWindow.twinOf(leader);
			if (!PhantomSecondWindow.visiting(twin))
			{
				LOGGER.info(TAG + leader.getName() + " has another second window for good: " + twin.getPlayerClass().name() + ", the visit is not checked.");
				PhantomSecondWindow.closeForTest(leader);
				return;
			}
			final double mana = twin.getCurrentMp();
			if (time == 2)
			{
				note(mana < (twin.getMaxMp() * 0.98), "he comes back with the mana he had, not a full bar: " + (int) before + " then, " + (int) mana + " now of " + (int) twin.getMaxMp());
			}
			note(waitUntil(() -> !PhantomSupport.buffsFrom(twin, leader).isEmpty(), 90000), twin.getName() + " (" + twin.getLevel() + ", " + (twin.isInParty() ? "in the party" : "from outside") + ") buffs the pack");
			note(waitUntil(() -> World.getPlayer(twin.getObjectId()) == null, PhantomVisitModel.LIMIT + 30000), "and leaves");
			before = twin.getCurrentMp();
			note(before < mana, "his mana is spent: " + (int) mana + " -> " + (int) before);
			note((leader.getBuffCount() > 0) && (party.getMemberCount() >= (size - 2)) && !party.containsPlayer(twin), "the buffs stay, he does not: " + leader.getBuffCount() + " buffs, " + party.getMemberCount() + " in the party");
		}
	}

	// ---------- Общее ----------

	private static boolean usable(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && template.isHunter() && !template.isReaper() && !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInOlympiadMode() && PhantomHunterManager.getInstance().isHunting(player);
	}

	private static List<Monster> mobs(Player player)
	{
		return World.getVisibleObjectsInRange(player, Monster.class, 1000).stream().filter(monster -> !monster.isAlikeDead() && !monster.isRaid() && (Math.abs(monster.getZ() - player.getZ()) < 300)).toList();
	}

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
			Thread.sleep(200);
		}
		return condition.getAsBoolean();
	}
}
