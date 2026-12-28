// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.Meeting;
import org.l2jmobius.gameserver.managers.phantom.PhantomMeetingModel.State;
import org.l2jmobius.gameserver.managers.phantom.PhantomRelations.Kind;

/**
 * Самопроверка {@code HuntersSelfTest = BONDS} (только на копии базы, раздел 4.229), минут десять. Живого играет охотник, он стоит на месте.
 * Уговор словами с переспросом, запись в базе, отмена; встреча через минуту; пешка не смогла прийти; друг не пришёл; друга бьют — вступается друг. Ключи возвращаются.
 */
final class PhantomBondsTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBondsTest.class.getName());
	private static final String TAG = "SelfTest BONDS: ";
	private static final int LEVELS = 4;
	/** Сколько на проверке ждёт опоздавшего, мс. */
	private static final long WAIT = 60000;

	private final PhantomMeetings _meetings = PhantomMeetings.getInstance();
	private final PhantomRelations _relations = PhantomRelations.getInstance();
	private final PhantomHunterManager _manager = PhantomHunterManager.getInstance();
	private final List<String> _wrong = new ArrayList<>();
	private int _ok;

	private PhantomBondsTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomBondsTest().run(online));
	}

	private void run(List<Player> online)
	{
		final List<Player> cast = cast(online);
		if (cast.isEmpty())
		{
			LOGGER.info(TAG + "done, 0 ok, 1 wrong: no four free hunters of close levels.");
			return;
		}
		final Player live = cast.get(0);
		final boolean meetings = PhantomHuntersConfig.HUNTER_MEETINGS;
		final boolean defence = PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE;
		final boolean biography = PhantomHuntersConfig.HUNTER_BIOGRAPHY;
		LOGGER.info(TAG + live.getName() + " (" + live.getLevel() + ") plays the live one, friends " + cast.get(1).getName() + " (" + cast.get(1).getLevel() + ") and " + cast.get(2).getName() + " (" + cast.get(2).getLevel() + "), the foe " + cast.get(3).getName() + " (" + cast.get(3).getLevel() + ").");
		try
		{
			PhantomHuntersConfig.HUNTER_MEETINGS = true;
			PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE = true;
			PhantomHuntersConfig.HUNTER_BIOGRAPHY = true;
			_meetings._testWait = WAIT;
			PhantomFavors.getInstance().freeze(live);
			PhantomCompanionManager.playLiving(live, true);
			live.stopMove(null);
			live.setTarget(null);
			meet(live, cast.get(1));
			story(live, cast.get(1));
			defend(live, cast.get(2), cast.get(3));
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			_meetings._testBusy = 0;
			_meetings._testWait = 0;
			PhantomFriendDefence.getInstance()._sure = false;
			_meetings.forget(cast);
			for (Player player : cast)
			{
				_manager.calm(player);
			}
			PhantomCompanionManager.playLiving(live, false);
			PhantomFavors.getInstance().unfreeze(live);
			PhantomHuntersConfig.HUNTER_MEETINGS = meetings;
			PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE = defence;
			PhantomHuntersConfig.HUNTER_BIOGRAPHY = biography;
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	/** Живой, два друга и обидчик: свободные, близких уровней, никто никому не враг. */
	private List<Player> cast(List<Player> online)
	{
		final List<Player> free = online.stream().filter(player -> _manager.sortieFree(player, System.currentTimeMillis()) && !player.isInCombat() && (player.getInstanceId() == 0) && (_meetings.of(player) == null)).sorted(Comparator.comparingInt(Player::getLevel).reversed()).toList();
		for (int i = 0; (i + 4) <= free.size(); i++)
		{
			final List<Player> four = free.subList(i, i + 4);
			if (((four.get(0).getLevel() - four.get(3).getLevel()) <= LEVELS) && four.stream().allMatch(a -> four.stream().allMatch(b -> (a == b) || ((_relations.grudge(a, b) < 0.5) && !_relations.isFriend(a, b) && !PhantomClanWars.getInstance().atWar(a, b) && ((a.getClan() == null) || (a.getClan() != b.getClan()))))))
			{
				return List.copyOf(four);
			}
		}
		return List.of();
	}

	private void meet(Player live, Player friend) throws Exception
	{
		befriend(friend, live);

		// 1. Договариваются по кусочкам: день, час, место.
		say(live, friend, "давай завтра встретимся");
		final boolean hour = _meetings.of(friend) == null;
		say(live, friend, "в восемь");
		final boolean place = _meetings.of(friend) == null;
		say(live, friend, "у Гирана");
		final Meeting evening = _meetings.of(friend);
		final ZonedDateTime at = evening == null ? null : Instant.ofEpochMilli(evening.at).atZone(ZoneId.systemDefault());
		note(hour && place && (at != null) && (at.getHour() == 20) && (at.getMinute() == 0) && at.toLocalDate().equals(ZonedDateTime.now().toLocalDate().plusDays(1)), "tomorrow at 20:00 in three phrases: " + (evening == null ? "no meeting" : at + ", " + evening.place));
		if (evening == null)
		{
			return;
		}

		// 2. Лежит в базе и переживает перезапуск; перенос и отмена словами.
		final String saved = PhantomMeetingModel.encode(evening);
		note(until(() -> saved.equals(stored(friend)), 10000) && _meetings.reload(friend, System.currentTimeMillis()) && (_meetings.of(friend) != evening) && (_meetings.of(friend).at == evening.at), "the meeting is in the database and is read back");
		say(live, friend, "давай лучше в девять");
		note((_meetings.of(friend) != null) && (Instant.ofEpochMilli(_meetings.of(friend).at).atZone(ZoneId.systemDefault()).getHour() == 21) && (_meetings.of(friend).x == evening.x), "moved to 21:00, same place");
		say(live, friend, "не смогу завтра");
		note((_meetings.of(friend) == null) && until(() -> stored(friend).isEmpty(), 10000) && (_relations.grudge(friend, live) < 0.5), "cancelled in words, no hard feelings");

		// 3. Встреча через минуту: пришла, поздоровалась, запомнила.
		final double warm = _relations.gratitude(friend, live);
		say(live, friend, "давай встретимся через минуту тут");
		final Meeting soon = _meetings.of(friend);
		note(soon != null, "a meeting in a minute, right here");
		note((soon != null) && until(() -> soon.state == State.TOGETHER, 180000) && (friend.calculateDistance3D(live) <= 700) && (_relations.gratitude(friend, live) > (warm + 1.5)), "she came and is glad: " + (soon == null ? "-" : soon.state + ", distance " + (int) friend.calculateDistance3D(live)));
		say(live, friend, "отмена");
		note((_meetings.of(friend) == null) && until(() -> !_meetings.attends(friend), 20000), "goes back to hunting");

		// 4. Пешку держат дела: предупредила, не пришла, извинилась; обид нет.
		_meetings._testBusy = friend.getObjectId();
		say(live, friend, "встретимся через минуту тут");
		final Meeting busy = _meetings.of(friend);
		final boolean sorry = (busy != null) && until(() -> busy.state == State.SORRY, 200000);
		_meetings._testBusy = 0;
		note(sorry && busy.late && until(() -> _meetings.of(friend) == null, 40000) && (_relations.grudge(friend, live) < 0.5), "could not come: warned and apologized");

		// 5. Друг не пришёл: ждёт, обижается один раз.
		say(live, friend, PhantomGates.nearest(live) == null ? "встретимся через минуту в гиране" : "встретимся через минуту в адене");
		final Meeting far = _meetings.of(friend);
		final boolean came = (far != null) && until(() -> far.state == State.HERE, 120000);
		note(came && until(() -> _meetings.of(friend) == null, 180000) && (_relations.grudge(friend, live) >= 0.9) && (_relations.grudge(friend, live) < 1.5), "waited alone and took offence once: " + (far == null ? "no meeting" : far.state + ", grudge " + _relations.grudge(friend, live)));
	}

	/** Биография (раздел 4.243): то, что сейчас было у этих двоих, в ней есть, лежит в базе и рассказывается. */
	private void story(Player live, Player friend) throws Exception
	{
		final PhantomBiography biography = PhantomBiography.getInstance();
		final List<PhantomBiographyModel.Kind> with = PhantomBiography.kinds(friend, live);
		note(with.containsAll(List.of(PhantomBiographyModel.Kind.MET, PhantomBiographyModel.Kind.HELP, PhantomBiographyModel.Kind.FRIEND, PhantomBiographyModel.Kind.MEETING)), "the story remembers the friend: " + with);
		final String met = biography.answer(live, friend, PhantomData.getInstance().getTemplate(friend.getName()), "как мы познакомились?", false);
		final String about = biography.answer(live, friend, PhantomData.getInstance().getTemplate(friend.getName()), "расскажи о себе", false);
		note((met != null) && (about != null) && !about.contains(live.getName()), "she tells it: «" + met + "» «" + about + "»");
		final String page = PhantomBiography.page(live, friend);
		note(page.contains(friend.getName()) && (page.length() < 8000), "the page is " + page.length() + " chars");
		final PhantomTemplate reaper = PhantomData.getInstance().getReaper();
		note((reaper == null) || PhantomBiography.hidden(reaper.getName()), "the secret one has no story");
		PhantomCompat.store(friend);
		note(until(() -> variable(friend).contains("MEETING|"), 90000), "saved together with the character");
	}

	private static String variable(Player hunter)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT val FROM character_variables WHERE charId=? AND var=?"))
		{
			ps.setInt(1, hunter.getObjectId());
			ps.setString(2, PhantomBiography.VARIABLE);
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getString(1) : "";
			}
		}
		catch (Exception e)
		{
			return "error " + e;
		}
	}

	private void defend(Player live, Player friend, Player foe) throws Exception
	{
		befriend(friend, live);
		note(until(() -> _manager.isHunting(friend) && !friend.isTeleporting() && !friend.isInParty(), 60000), "the friend hunts on " + _manager.huntSpot(friend));
		_manager.sameSpot(foe, friend);
		live.teleToLocation(new Location(friend.getX() + 60, friend.getY(), friend.getZ()), false);
		foe.teleToLocation(new Location(friend.getX() - 60, friend.getY(), friend.getZ()), false);
		until(() -> !live.isTeleporting() && !foe.isTeleporting(), 10000);
		PhantomFavors.clear(live);
		friend.setCurrentHp(friend.getMaxHp());
		PhantomFriendDefence.getInstance()._sure = true;
		// Слушатель ставит проход раз в 10 с.
		PhantomFriendDefence.getInstance().control(System.currentTimeMillis());
		_manager.startRevenge(foe, live);
		final int[] most = { 0 };
		final boolean helps = until(() ->
		{
			live.setCurrentHp(live.getMaxHp());
			return _manager.fights(friend, foe);
		}, 60000);
		note(helps && PhantomFriendDefence.getInstance().deserved(foe, friend), "the friend stands up for the victim, flag " + foe.getPvpFlag());
		until(() ->
		{
			live.setCurrentHp(live.getMaxHp());
			most[0] = Math.max(most[0], _manager.attackers(foe));
			return foe.isDead() || friend.isDead();
		}, 25000);
		// Живого самого обидчик бьёт, а он не отвечает: считаются только заступники.
		note(most[0] <= (PhantomFriendDefenceModel.crowd(PhantomCompat.karma(foe) > 0) + 1), "not a war of everybody: at most " + most[0] + " against one");
		note(_relations.grudge(foe, friend) < 3.5, "the foe holds no extra grudge: " + _relations.grudge(foe, friend));
	}

	private void befriend(Player hunter, Player live)
	{
		_relations.record(hunter, live, Kind.REVIVED);
		_relations.record(hunter, live, Kind.GIFTED);
	}

	private static void say(Player live, Player hunter, String text) throws InterruptedException
	{
		LOGGER.info(TAG + live.getName() + " -> " + hunter.getName() + ": «" + text + "»");
		PhantomChat.getInstance().onWhisper(live, hunter, text);
		Thread.sleep(500);
	}

	private static String stored(Player hunter)
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT value FROM global_variables WHERE var=?"))
		{
			ps.setString(1, PhantomMeetings.VARIABLE + hunter.getName());
			try (ResultSet rs = ps.executeQuery())
			{
				return rs.next() ? rs.getString(1) : "";
			}
		}
		catch (Exception e)
		{
			return "error " + e;
		}
	}

	private static boolean until(BooleanSupplier done, long limit) throws InterruptedException
	{
		final long end = System.currentTimeMillis() + limit;
		while (System.currentTimeMillis() < end)
		{
			if (done.getAsBoolean())
			{
				return true;
			}
			Thread.sleep(500);
		}
		return done.getAsBoolean();
	}

	private void note(boolean right, String what)
	{
		LOGGER.info(TAG + (right ? "OK " : "WRONG ") + what);
		if (right)
		{
			_ok++;
		}
		else
		{
			_wrong.add(what);
		}
	}
}
