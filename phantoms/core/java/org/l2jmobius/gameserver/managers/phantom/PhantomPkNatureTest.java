// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomPkModel.Reason;
import org.l2jmobius.gameserver.managers.phantom.PhantomRelations.Kind;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/**
 * Самопроверка {@code HuntersSelfTest = PKNATURE} (только на копии базы, раздел 4.246): отказы по новичку, живому, мирной зоне, пати и пределу; нападающего без запаса после угрозы город
 * не забирает; вылазка и карма; красный без запаса не идёт в город и в пати, встаёт за городом, доходит до места, отмывается на мобах до нуля и только белым идёт в город; друзья убитого
 * помнят; взнос казны уходит и возвращается до адены.
 */
final class PhantomPkNatureTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPkNatureTest.class.getName());
	private static final String TAG = "SelfTest PKNATURE: ";
	/** Кармы оставляем столько: отмыть первые 720 — это час на низких уровнях. */
	private static final int LITTLE = 250;
	/** Живой мир мог помешать удару или убийству: столько попыток, каждая с новыми людьми. */
	private static final int TRIES = 3;

	/** Чем кончилась строка проверки. */
	record Note(boolean ok, String what)
	{
	}

	private final PhantomHunterManager _manager = PhantomHunterManager.getInstance();
	private final PhantomRelations _relations = PhantomRelations.getInstance();
	private final PhantomPkNature _nature = PhantomPkNature.getInstance();
	private final List<String> _wrong = new ArrayList<>();
	/** Где он охотился белым. */
	private HuntSpotData.HuntSpot _ground;
	private Player _killer;
	private Player _victim;
	private Player _friend;
	/** Строки текущей попытки: неудачная не последняя в счёт не идёт. */
	private List<Note> _draft;
	private int _ok;

	private PhantomPkNatureTest()
	{
	}

	static void start(List<Player> online)
	{
		ThreadPool.execute(() -> new PhantomPkNatureTest().run(online));
	}

	private void note(boolean ok, String what)
	{
		if (_draft != null)
		{
			_draft.add(new Note(ok, what));
			return;
		}
		_ok += ok ? 1 : 0;
		if (!ok)
		{
			_wrong.add(what);
		}
		LOGGER.info(TAG + (ok ? "ok: " : "WRONG: ") + what + ".");
	}

	private void run(List<Player> online)
	{
		final int share = PhantomHuntersConfig.HUNTER_PK_SHARE;
		final int max = PhantomHuntersConfig.HUNTER_PK_MAX;
		final int least = PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL;
		final boolean players = PhantomHuntersConfig.HUNTER_PK_PLAYERS;
		final boolean outcry = PhantomHuntersConfig.HUNTER_PK_OUTCRY;
		try
		{
			for (int percent : new int[] { 3, 10 })
			{
				PhantomHuntersConfig.HUNTER_PK_SHARE = percent;
				final List<Player> born = online.stream().filter(PhantomPkNature::born).toList();
				note(born.size() <= (online.size() * percent * 2) / 100, percent + "% gives " + born.size() + " of " + online.size() + ": " + born.stream().limit(5).map(Player::getName).toList());
			}
			PhantomHuntersConfig.HUNTER_PK_SHARE = 1;
			PhantomHuntersConfig.HUNTER_PK_MAX = 50;
			PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL = 20;
			PhantomHuntersConfig.HUNTER_PK_PLAYERS = false;
			PhantomHuntersConfig.HUNTER_PK_OUTCRY = true;
			final List<Player> cast = cast(online);
			if (cast.isEmpty())
			{
				_wrong.add("needs three free hunters of 25+ within " + PhantomPkModel.OLDER + " levels, clanless or of different clans");
				return;
			}
			take(cast);
			refusals(_killer, _victim, online);
			if (kills(cast, online))
			{
				splash(_killer, _friend);
				red(_killer);
			}
			treasury();
		}
		catch (Exception e)
		{
			_wrong.add("exception: " + e);
			LOGGER.log(Level.WARNING, TAG + "failed.", e);
		}
		finally
		{
			PhantomHuntersConfig.HUNTER_PK_SHARE = share;
			PhantomHuntersConfig.HUNTER_PK_MAX = max;
			PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL = least;
			PhantomHuntersConfig.HUNTER_PK_PLAYERS = players;
			PhantomHuntersConfig.HUNTER_PK_OUTCRY = outcry;
			release();
			LOGGER.info(TAG + "done, " + _ok + " ok, " + _wrong.size() + " wrong" + (_wrong.isEmpty() ? "." : ": " + _wrong));
		}
	}

	private void take(List<Player> cast)
	{
		_killer = cast.get(0);
		_victim = cast.get(1);
		_friend = cast.get(2);
		// Друг не вступается и не мстит: иначе красного добьют раньше, чем он отмоется.
		PhantomFavors.getInstance().freeze(_friend);
		PhantomFavors.getInstance().freeze(_victim);
		PhantomPkOutcry.getInstance().forget(_killer.getObjectId());
		LOGGER.info(TAG + _killer.getName() + " (" + _killer.getLevel() + ") hunts " + _victim.getName() + " (" + _victim.getLevel() + "), " + _friend.getName() + " is the friend.");
	}

	private void release()
	{
		if (_killer == null)
		{
			return;
		}
		_victim.setImmobilized(false);
		PhantomFavors.getInstance().unfreeze(_victim);
		PhantomFavors.getInstance().unfreeze(_friend);
		PhantomCompat.setKarma(_killer, 0);
		PhantomCompat.store(_killer);
		_killer = null;
	}

	/** Вылазка до кармы. Сорвалась на любом шаге — ещё раз, с другими людьми; в итог идёт последняя попытка. */
	private boolean kills(List<Player> first, List<Player> online) throws Exception
	{
		final List<Player> used = new ArrayList<>(first);
		List<Note> notes = List.of();
		boolean red = false;
		for (int attempt = 1; (attempt <= TRIES) && !red; attempt++)
		{
			if (attempt > 1)
			{
				final List<Player> next = cast(online.stream().filter(player -> !used.contains(player)).toList());
				if (next.isEmpty())
				{
					break;
				}
				LOGGER.info(TAG + "attempt " + (attempt - 1) + " ended without karma: " + notes.stream().filter(note -> !note.ok).map(Note::what).toList() + ".");
				release();
				used.addAll(next);
				take(next);
			}
			_draft = new ArrayList<>();
			try
			{
				red = hunt(_killer, _victim, _friend);
			}
			finally
			{
				notes = _draft;
				_draft = null;
			}
		}
		notes.forEach(note -> note(note.ok, note.what));
		return red;
	}

	/** Убийца, жертва и её друг: свободные, соседи по уровню, никто никому не свой. Без слуг: слуга ответил бы за жертву, и вышло бы ПвП. */
	private List<Player> cast(List<Player> online)
	{
		final long now = System.currentTimeMillis();
		final List<Player> free = online.stream().filter(player -> (player.getLevel() >= 25) && _manager.sortieFree(player, now) && !player.isInCombat() && (player.getInstanceId() == 0) && (player.getPkKills() == 0) && (player.getPvpFlag() == 0) && (PhantomCompat.servitor(player) == null) && !PhantomHunterManager.homeland(_manager.spotOf(player)) && !PhantomHunterOutfit.outOfAmmo(player) //
			&& (PhantomData.getInstance().getTemplate(player.getName()).getRole() == PhantomTemplate.Role.DAMAGE)).sorted(Comparator.comparingInt(Player::getLevel).reversed()).toList();
		for (int i = 0; (i + 3) <= free.size(); i++)
		{
			final List<Player> some = free.subList(i, i + 3);
			if (((some.get(0).getLevel() - some.get(2).getLevel()) <= PhantomPkModel.OLDER) && some.stream().allMatch(a -> some.stream().allMatch(b -> (a == b) || ((_relations.grudge(a, b) < 0.5) && !_relations.isFriend(a, b) && !PhantomClanWars.getInstance().atWar(a, b) && ((a.getClan() == null) || ((a.getClan() != b.getClan()) && ((a.getAllyId() == 0) || (a.getAllyId() != b.getAllyId()))))))))
			{
				return List.copyOf(some);
			}
		}
		return List.of();
	}

	private void refusals(Player killer, Player victim, List<Player> online) throws Exception
	{
		victim.setCurrentHp(victim.getMaxHp());
		killer.setCurrentHp(killer.getMaxHp());
		place(killer, victim);
		note(_nature.refusal(killer, victim) == null, "an equal on a spot is a prey" + why(_nature.refusal(killer, victim)));
		PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL = victim.getLevel() + 1;
		note("a newbie".equals(_nature.refusal(killer, victim)), "not below the level" + why(_nature.refusal(killer, victim)));
		PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL = 20;
		PhantomCompanionManager.playLiving(victim, true);
		note("a player".equals(_nature.refusal(killer, victim)), "a player is left alone" + why(_nature.refusal(killer, victim)));
		PhantomCompanionManager.playLiving(victim, false);
		victim.setCurrentHp(victim.getMaxHp() * 0.5);
		note("hurt".equals(_nature.refusal(killer, victim)), "does not finish the wounded" + why(_nature.refusal(killer, victim)));
		victim.setCurrentHp(victim.getMaxHp());
		final Location field = victim.getLocation();
		final Location town = MapRegionData.getInstance().getSpawnLocByRegionName("giran_castle_town");
		if (town != null)
		{
			victim.teleToLocation(town, false);
			until(() -> !victim.isTeleporting() && victim.isInsideZone(ZoneId.PEACE), 10000);
			note("peace zone or siege".equals(_nature.refusal(killer, victim)), "not in a peace zone" + why(_nature.refusal(killer, victim)));
			victim.teleToLocation(field, false);
			until(() -> !victim.isTeleporting() && !victim.isInsideZone(ZoneId.PEACE), 10000);
		}
		final Player leader = online.stream().filter(player -> player.isInParty() && player.getParty().isLeader(player) && (player.getParty().getMemberCount() >= PhantomPkModel.PARTY) && _manager.isHunting(player) && (player.getLevel() >= 20) && !PhantomHunterManager.engaged(player) && !PhantomHunterManager.homeland(_manager.spotOf(player))).findFirst().orElse(null);
		if (leader != null)
		{
			// Сам он на миг бывает занят мобом: это отказ не про пати.
			until(() -> !busy(_nature.refusal(killer, leader)), 30000);
			final String no = _nature.refusal(killer, leader);
			if (busy(no) || !leader.isInParty())
			{
				LOGGER.info(TAG + "no fair look at a party" + why(no) + ", that refusal is left to the unit test.");
			}
			else
			{
				note(no != null, "not a party of " + leader.getParty().getMemberCount() + why(no));
			}
		}
		else
		{
			LOGGER.info(TAG + "no party of three around, that refusal is left to the unit test.");
		}
		note(!PhantomPkModel.room(List.of(killer.getLevel()), killer.getLevel(), 50) && !PhantomPkModel.room(List.of(1), killer.getLevel(), 1), "the limit holds: one for ten levels and no more than the key says");
	}

	private static boolean busy(String no)
	{
		return (no != null) && no.startsWith("attacker");
	}

	private boolean hunt(Player killer, Player victim, Player friend) throws Exception
	{
		_relations.record(friend, victim, Kind.REVIVED);
		_relations.record(friend, victim, Kind.GIFTED);
		_relations.record(killer, victim, Kind.LOOT_FIGHT);
		_ground = _manager.spotOf(killer);
		final boolean[] shops = { false };
		place(killer, victim);
		PhantomFavors.clear(victim);
		victim.setImmobilized(true);
		victim.setCurrentHp(victim.getMaxHp());
		killer.setCurrentHp(killer.getMaxHp());
		// Сосок нет, в городе не был никогда: без придержки город забрал бы его на первом же тике, как в прогоне 2026-12-24.
		_manager.emptyForTest(killer);
		final long started = System.currentTimeMillis();
		_nature.threaten(killer, victim, Reason.SCORE, started);
		note(_nature.stalks(killer, victim) && !_manager.fights(killer, victim), "a threat first");
		note(!_manager.isHunting(killer) && !_manager.isHunting(victim) && _manager.hunts(killer), "until the blow nobody calls either of them away");
		final boolean strikes = until(() ->
		{
			shops[0] |= _manager.shops(killer);
			return _manager.fights(killer, victim) || !_nature.stalks(killer, victim);
		}, 15000) && _manager.fights(killer, victim);
		final long waited = System.currentTimeMillis() - started;
		note(!shops[0], "without supplies he does not leave for the town between the threat and the blow");
		note(strikes && (waited >= (PhantomPkModel.WARN_MIN - 500)) && (waited <= (PhantomPkModel.WARN_MAX + 2500)), "the blow comes after " + (waited / 1000) + " s");
		// Жертва замерла: бить в ответ значило бы ПвП, а проверяется карма. Валит её первый же удар: сосок у него нет, и на равного полутора минут может не хватить,
		// как в прогоне 2026-12-24.
		AutoUseTaskManager.getInstance().stopAutoUseTask(victim);
		final boolean killed = strikes && until(() ->
		{
			if (!victim.isDead())
			{
				victim.setCurrentCp(0);
				victim.setCurrentMp(0);
				victim.setCurrentHp(1);
			}
			return victim.isDead() || !_manager.fights(killer, victim);
		}, PhantomPk.CHASE + 20000) && victim.isDead();
		final boolean red = killed && until(() -> PhantomCompat.karma(killer) > 0, 5000);
		note(red && (killer.getPkKills() == 1), "a white one is killed: karma " + PhantomCompat.karma(killer) + ", PK " + killer.getPkKills());
		note(!PhantomPkNature.past(killer).rested(_manager.playedHours(killer), PhantomHuntersConfig.HUNTER_PK_GAP_HOURS) && PhantomPkNature.past(killer).knows(victim.getObjectId(), System.currentTimeMillis()), "he remembers it: " + PhantomPkNature.past(killer).encode());
		if (red)
		{
			until(() -> _relations.grudge(friend, killer) >= 0.9, 5000);
			note(_relations.grudge(friend, killer) >= 0.9, "the friend of the victim holds a grudge: " + _relations.grudge(friend, killer));
			note(PhantomPkOutcry.getInstance().trace(killer.getObjectId(), System.currentTimeMillis()) != null, "people know where he was seen");
		}
		return red;
	}

	/** Живой бьёт по площади и задевает красного: ни драки, ни погони. */
	private void splash(Player killer, Player live) throws Exception
	{
		PhantomCompanionManager.playLiving(live, true);
		try
		{
			live.setTarget(null);
			for (int i = 0; i < 3; i++)
			{
				killer.reduceCurrentHp(1, live, null);
				Thread.sleep(1000);
			}
			note(!_manager.fights(killer, live) && (killer.getTarget() != live), "a player's splash is not an attack");
		}
		finally
		{
			PhantomCompanionManager.playLiving(live, false);
		}
	}

	private void red(Player killer) throws Exception
	{
		note(PhantomRed.is(killer) && !_manager.isHunting(killer) && !_manager.freeForRaid(killer, System.currentTimeMillis()) && !_manager.festive(killer, System.currentTimeMillis()) && PhantomHunterManager.leavesSoon(killer, System.currentTimeMillis()), "a red one is not called to raids, events, parties and duels");
		final boolean[] town = { false };
		final BooleanSupplier white = () ->
		{
			town[0] |= (PhantomCompat.karma(killer) > 0) && _manager.shops(killer);
			return PhantomCompat.karma(killer) <= 0;
		};
		// Запаса нет, в городе давно не был: белый ушёл бы сейчас же.
		until(white, 40000);
		note(!town[0], "red and without supplies, he stays out of town at " + where(killer));
		final int karma = PhantomCompat.karma(killer);
		killer.reduceCurrentHp(killer.getMaxHp() * 10, killer, null);
		note(until(killer::isDead, 5000), "he is killed");
		final boolean up = until(() -> !killer.isDead() && !killer.isTeleporting(), 240000);
		note(up && (PhantomCompat.karma(killer) <= karma) && !until(() -> _manager.shops(killer), 5000), "gets up at the outlaws' point and does not go shopping, karma " + karma + " -> " + PhantomCompat.karma(killer));
		town[0] = false;
		// Полная карма до конца дороги: белым он ушёл бы в город раньше.
		final long set = System.currentTimeMillis();
		final boolean came = until(() -> white.getAsBoolean() || _manager.settled(killer), 720000);
		note(came && !town[0], "gets to a place on his own in " + ((System.currentTimeMillis() - set) / 60000) + " min: " + where(killer));
		if (!came && (_ground != null) && !killer.isDead())
		{
			// Не дошёл — это уже записано; отмывание всё равно проверить.
			_manager.redToForTest(killer, _ground);
			until(() -> !killer.isTeleporting(), 10000);
		}
		if (PhantomCompat.karma(killer) > LITTLE)
		{
			PhantomCompat.setKarma(killer, LITTLE);
		}
		final long started = System.currentTimeMillis();
		final boolean washed = until(white, 1500000);
		note(washed && !town[0], "washes " + LITTLE + " karma on mobs in " + ((System.currentTimeMillis() - started) / 60000) + " min at " + where(killer) + ", never in town");
		if (washed)
		{
			note(until(() -> _manager.shops(killer), 300000), "white, he goes to town");
		}
	}

	/** Взнос казны и возврат: сумма та же до адены. */
	private void treasury() throws Exception
	{
		final Clan clan = !PhantomEscrow.ready() ? null : ClanTable.getInstance().getClans().stream().filter(one -> PhantomHunterClans.isHunterClan(one) && (one.getWarehouse().getAdena() >= 20000)).findFirst().orElse(null);
		if (clan == null)
		{
			LOGGER.info(TAG + "no clan with a treasury, the money part is left to the unit test.");
			return;
		}
		synchronized (PhantomEscrow.DESK)
		{
			PhantomEscrow.create();
			final long now = System.currentTimeMillis();
			final long before = clan.getWarehouse().getAdena();
			final boolean held = PhantomEscrow.holdClan(clan.getId(), clan.getName(), 1000, "selftest", clan.getId(), "PKNATURE", now + 1, now);
			final long after = clan.getWarehouse().getAdena();
			PhantomEscrow.sweep(now + 1);
			note(held && (after == (before - 1000)) && (clan.getWarehouse().getAdena() == before) && (PhantomEscrow.audit(now) == 0), "the treasury of " + clan.getName() + ": " + before + " -> " + after + " -> " + clan.getWarehouse().getAdena());
		}
	}

	private void place(Player killer, Player victim) throws InterruptedException
	{
		_manager.sameSpot(victim, killer);
		victim.teleToLocation(new Location(killer.getX() + 60, killer.getY(), killer.getZ()), false);
		until(() -> !victim.isTeleporting(), 10000);
	}

	private String where(Player player)
	{
		final HuntSpotData.HuntSpot spot = _manager.spotOf(player);
		return spot == null ? "no spot" : spot.name;
	}

	private static String why(String no)
	{
		return no == null ? "" : " (" + no + ")";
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
}