// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.PvpConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomPkModel.Killer;
import org.l2jmobius.gameserver.managers.phantom.PhantomPkModel.Motive;
import org.l2jmobius.gameserver.managers.phantom.PhantomPkModel.Past;
import org.l2jmobius.gameserver.managers.phantom.PhantomPkModel.Reason;
import org.l2jmobius.gameserver.managers.phantom.PhantomPkModel.Victim;

/**
 * L2Hub: пешки с ПК-нравом (docs/PHANTOMS.md, раздел 4.246; ключ {@code HunterPkShare}, доля пешек, по умолчанию 0).
 * <ul>
 * <li>Кто: постоянный отбор по имени и характеру ({@link PhantomPkModel#born}). Лекари, баферы, осторожные и персонажи со своей историей — никогда.</li>
 * <li>Из-за чего: личный враг, отжатый моб или дроп, обиженный соклановец; пустой карман на хлебном месте — реже. Случайного прохожего не трогает.</li>
 * <li>Как: угроза вслух, через 5–10 секунд удар; дальше — та же драка, что у «крови за кровь» ({@link PhantomHunterManager#startPk}). Жертва отбивается или бежит. Убил белого — карма,
 * и дальше он ведёт себя как всякий красный ({@link PhantomRed}).</li>
 * <li>Сколько: красных и нападающих разом не больше {@code HunterPkMax} и один на десять уровней; одна пешка — раз в {@code HunterPkGapHours} часов своей игры, на одну жертву — раз в трое суток.</li>
 * <li>Живого не трогает, пока не включён {@code HunterPkPlayers}; и тогда — один нападающий, раз в шесть часов, и не того, кто сидит, торгует, ранен, отошёл или только вошёл.</li>
 * </ul>
 * Решения — в {@link PhantomPkModel}. Доля 0 — ни одной лишней проверки в тике.
 */
final class PhantomPkNature
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPkNature.class.getName());

	static final String VARIABLE = "L2HubPk";
	/** Живой: когда на него нападали последний раз, мс. */
	static final String HIT = "L2HubPkHitAt";
	private static final long LOOK_GAP = 60000;
	/** Помешали до удара: снова угрожает не раньше. */
	private static final long AGAIN = 600000;
	/** Удар ставит поток сервера, тик пешки может прийти чуть раньше. */
	private static final long LATE = 2000;
	private static final int LOOK = 1200;
	private static final int REACH = 2500;
	/** Просто занять хлебное место хочет не каждый раз. */
	private static final int PLACE_CHANCE = 25;

	private static final String[] ENEMY_LINES = { "%s, вот ты где. молись", "%s, помнишь меня? щас вспомнишь", "ну всё, %s, добегался" };
	private static final String[] SCORE_LINES = { "%s, за моба ответишь", "%s, ты мне должен. щас заберу", "%s, зря ты это сделал" };
	private static final String[] PLACE_LINES = { "%s, это моё место. вали или ляжешь", "%s, сам уйдёшь или помочь?" };
	private static final String[] STAND_LINES = { "ну попробуй", "рискни здоровьем)" };
	private static final String[] RUN_LINES = { "э, ты чего", "не надо, я ухожу!" };
	private static final String[] KILL_LINES = { "я предупреждал", "готов. следующий" };
	private static final String[] MISS_LINES = { "беги-беги", "ладно, живи" };

	/** Вылазка: на кого, из-за чего, когда удар, до какого времени её помнить, что нападающий помнил до неё. */
	record Sortie(int victim, Reason reason, long strike, long until, Past before)
	{
	}

	/** Живой в игре: с какого времени, где стоит и с каких пор. */
	/** @param who вышел и зашёл снова — это уже другой {@link Player}, и защита вошедшего считается заново */
	private record Seen(Player who, long entered, int x, int y, long moved)
	{
	}

	/** Нападающий (objectId) → вылазка. */
	private final Map<Integer, Sortie> _sorties = new ConcurrentHashMap<>();
	/** Нападающий, которому помешали → когда снова можно. */
	private final Map<Integer, Long> _again = new ConcurrentHashMap<>();
	private final Map<Integer, Seen> _living = new ConcurrentHashMap<>();
	private volatile List<Player> _reds = List.of();
	private long _nextLook;
	private int _shareLogged;

	private PhantomPkNature()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PK_SHARE > 0;
	}

	/** @return у этой пешки такой характер при нынешней доле */
	static boolean born(Player hunter)
	{
		final PhantomTemplate template = enabled() ? PhantomData.getInstance().getTemplate(hunter.getName()) : null;
		return (template != null) && PhantomPkModel.born(template.getName(), weight(template), PhantomHuntersConfig.HUNTER_PK_SHARE) && !PhantomManager.getInstance().isSecret(hunter) && !PhantomOutcast.child(hunter);
	}

	private static double weight(PhantomTemplate template)
	{
		return PhantomPkModel.weight(template.getTemper(), template.getRisk(), !template.isHunter() || template.isReaper() || template.isCautious() || (template.getRole() == PhantomTemplate.Role.HEALER) || (template.getRole() == PhantomTemplate.Role.BUFFER));
	}

	/** Красные пешки сейчас. */
	List<Player> reds()
	{
		return _reds;
	}

	/** Эта жертва уже слышала угрозу от этого нападающего. */
	boolean stalks(Player killer, Player victim)
	{
		final Sortie sortie = _sorties.isEmpty() ? null : _sorties.get(killer.getObjectId());
		return (sortie != null) && (sortie.victim == victim.getObjectId());
	}

	/** Нападение объявлено, удара ещё не было: ни нападающий, ни жертва своих дел не начинают, и другие их не зовут. */
	boolean holds(Player player, long now)
	{
		if (_sorties.isEmpty())
		{
			return false;
		}
		final Sortie own = _sorties.get(player.getObjectId());
		if ((own != null) && (now < (own.strike + LATE)))
		{
			return true;
		}
		for (Sortie sortie : _sorties.values())
		{
			if ((sortie.victim == player.getObjectId()) && (now < (sortie.strike + LATE)))
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Поиск ----------

	/**
	 * Из {@link PhantomPk#control}, раз в 10 с. Новых ищет раз в минуту и только при свободном месте, перебирая одних пешек с таким нравом.
	 * @param onSpots охотники на каче, не в пати
	 * @param reds красные пешки в мире
	 */
	void control(List<Player> onSpots, List<Player> reds, long now)
	{
		_reds = reds;
		if (!_sorties.isEmpty())
		{
			_sorties.values().removeIf(sortie -> now > sortie.until);
		}
		if (!_again.isEmpty())
		{
			_again.values().removeIf(at -> now >= at);
		}
		if (!enabled())
		{
			_shareLogged = 0;
			return;
		}
		if (PhantomHuntersConfig.HUNTER_PK_PLAYERS)
		{
			look(now);
		}
		if (now < _nextLook)
		{
			return;
		}
		_nextLook = now + LOOK_GAP;
		if (_shareLogged != PhantomHuntersConfig.HUNTER_PK_SHARE)
		{
			_shareLogged = PhantomHuntersConfig.HUNTER_PK_SHARE;
			LOGGER.info(getClass().getSimpleName() + ": share " + _shareLogged + "%, " + onSpots.stream().filter(PhantomPkNature::born).count() + " of " + onSpots.size() + " hunters on spots have it, at most " + PhantomHuntersConfig.HUNTER_PK_MAX + " red at once.");
		}
		final List<Integer> levels = levels();
		if (levels.size() >= PhantomHuntersConfig.HUNTER_PK_MAX)
		{
			return;
		}
		final List<Player> hot = new ArrayList<>();
		for (Player hunter : onSpots)
		{
			if (born(hunter))
			{
				hot.add(hunter);
			}
		}
		Collections.shuffle(hot);
		for (Player hunter : hot)
		{
			if (PhantomPkModel.room(levels, hunter.getLevel(), PhantomHuntersConfig.HUNTER_PK_MAX) && hunt(hunter, now))
			{
				return;
			}
		}
	}

	/** Уровни красных и тех, кто уже вышел на вылазку. */
	private List<Integer> levels()
	{
		final List<Integer> levels = new ArrayList<>();
		for (Player red : _reds)
		{
			if (!_sorties.containsKey(red.getObjectId()))
			{
				levels.add(red.getLevel());
			}
		}
		for (int id : _sorties.keySet())
		{
			final Player killer = World.getPlayer(id);
			if (killer != null)
			{
				levels.add(killer.getLevel());
			}
		}
		return levels;
	}

	/** Живые: кто только вошёл и кто стоит без движения. */
	private void look(long now)
	{
		_living.keySet().removeIf(id -> World.getPlayer(id) == null);
		for (Player player : World.getPlayers())
		{
			if (PhantomCompanionManager.living(player))
			{
				_living.compute(player.getObjectId(), (id, old) -> (old == null) || (old.who != player) ? new Seen(player, now, player.getX(), player.getY(), now) : (old.x != player.getX()) || (old.y != player.getY()) || player.isInCombat() ? new Seen(player, old.entered, player.getX(), player.getY(), now) : old);
			}
		}
	}

	private boolean hunt(Player hunter, long now)
	{
		final Killer me = killer(hunter, false);
		final Past past = past(hunter);
		if ((PhantomPkModel.refusal(me) != null) || _again.containsKey(hunter.getObjectId()) || !past.rested(PhantomHunterManager.getInstance().playedHours(hunter), PhantomHuntersConfig.HUNTER_PK_GAP_HOURS))
		{
			return false;
		}
		Player prey = null;
		Reason why = null;
		for (Player other : World.getVisibleObjectsInRange(hunter, Player.class, LOOK))
		{
			if (past.knows(other.getObjectId(), now) || (refusal(me, hunter, other, now, false) != null))
			{
				continue;
			}
			final Reason reason = reason(hunter, other);
			if ((reason != null) && ((why == null) || (reason.compareTo(why) < 0)) && PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), hunter.getX(), hunter.getY(), hunter.getZ(), other.getX(), other.getY(), other.getZ(), hunter.getInstanceId()))
			{
				prey = other;
				why = reason;
			}
		}
		if ((prey == null) || ((why == Reason.PLACE) && (Rnd.get(100) >= PLACE_CHANCE)))
		{
			return false;
		}
		threaten(hunter, prey, why, now);
		return true;
	}

	private static Reason reason(Player hunter, Player other)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(hunter);
		return PhantomPkModel.reason(relations.isEnemy(hunter, other), relations.grudge(hunter, other), relations.gratitude(hunter, other), (spot != null) && (other.calculateDistance2D(spot.entry) <= (spot.radius * 1.3)), hunter.getAdena() < (500L * hunter.getLevel()));
	}

	// ---------- Кого нельзя ----------

	/** @param warned угроза уже прозвучала: моб, что вцепился за эти секунды, удару не помеха, а придерживает его сама вылазка */
	private static Killer killer(Player hunter, boolean warned)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		return new Killer(hunter.getLevel(), hunter.getCurrentHp() / Math.max(1, hunter.getMaxHp()), PhantomRedModel.last(hunter.getPkKills(), PvpConfig.KARMA_PK_LIMIT), (template != null) && template.isReckless(), //
			!(warned ? manager.hunts(hunter) : manager.isHunting(hunter)) || hunter.isInParty() || hunter.isCursedWeaponEquipped() || hunter.isSitting() || PhantomHunterManager.awaited(hunter, System.currentTimeMillis()) || PhantomHunterManager.engaged(hunter) || (!warned && PhantomHunterManager.inDanger(hunter)) || (manager.mood(hunter) == PhantomMood.TIRED), bad(hunter));
	}

	/** Город, осада, арена, инстанс и стартовые земли. */
	private static boolean bad(Player player)
	{
		final HuntSpot spot = PhantomHunterManager.getInstance().spotOf(player);
		return player.isInsideZone(ZoneId.PEACE) || player.isInsideZone(ZoneId.SIEGE) || player.isInsideZone(ZoneId.PVP) || player.isInsideZone(ZoneId.NO_PVP) || PhantomCompat.isInTown(player) || (player.getInstanceId() != 0) || PhantomHunterManager.homeland(spot != null ? spot : PhantomHunterManager.spotAt(player));
	}

	/** @param warned угроза уже прозвучала: пауза на живого началась с неё */
	private String refusal(Killer me, Player hunter, Player other, long now, boolean warned)
	{
		final boolean living = PhantomCompanionManager.living(other);
		if ((other == hunter) || (!living && !PhantomRelations.isHunter(other)) || PhantomManager.getInstance().isSecret(other) || PhantomOutcast.child(other) || PhantomPk.barredByCursed(hunter, other))
		{
			return "not a prey";
		}
		if (living && !PhantomHuntersConfig.HUNTER_PK_PLAYERS)
		{
			return "a player"; // остальное о живом даже не смотрим
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final boolean busy = other.isDead() || other.isInvisible() || other.isGM() || other.isOnEvent() || other.isInOlympiadMode() || other.isInDuel() || other.isInStoreMode() || other.isCursedWeaponEquipped() || other.isSpawnProtected() //
			|| (living ? (other.getActiveTradeList() != null) || other.isProcessingRequest() || (manager.attackers(other) > 0) : !(warned ? manager.hunts(other) : manager.isHunting(other)) || PhantomHunterManager.engaged(other));
		final boolean own = relations.isFriend(hunter, other) || relations.isFriend(other, hunter) || ((hunter.getClanId() != 0) && (hunter.getClanId() == other.getClanId())) || ((hunter.getAllyId() != 0) && (hunter.getAllyId() == other.getAllyId())) //
			|| (hunter.isInParty() && (hunter.getParty() == other.getParty())) || PhantomClanWars.getInstance().atWar(hunter, other);
		final Seen seen = living ? _living.get(other.getObjectId()) : null;
		return PhantomPkModel.refusal(me, new Victim(other.getLevel(), other.getCurrentHp() / Math.max(1, other.getMaxHp()), living, other.isInParty() ? other.getParty().getMemberCount() : 1, other.isProtectionBlessingAffected(), own, busy, bad(other), PhantomCompat.karma(other) > 0, other.isSitting(), //
			seen == null ? 0 : now - seen.entered, seen == null ? 0 : now - seen.moved, warned || !living ? Long.MAX_VALUE : now - other.getVariables().getLong(HIT, 0)), PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL, PhantomHuntersConfig.HUNTER_PK_PLAYERS);
	}

	/** Самопроверка PKNATURE: что модель и мир говорят об этой паре. */
	String refusal(Player hunter, Player other)
	{
		final Killer me = killer(hunter, false);
		final String own = PhantomPkModel.refusal(me);
		return own != null ? "attacker: " + own : refusal(me, hunter, other, System.currentTimeMillis(), false);
	}

	// ---------- Вылазка ----------

	/** Угроза вслух; удар — через 5–10 секунд. Вылазка на этом потрачена, если только до удара кого-то из них не забрало другое дело. */
	void threaten(Player hunter, Player prey, Reason why, long now)
	{
		final long wait = Rnd.get(PhantomPkModel.WARN_MIN, PhantomPkModel.WARN_MAX);
		final Past before = past(hunter);
		final Sortie sortie = new Sortie(prey.getObjectId(), why, now + wait, now + wait + PhantomPk.CHASE + 20000, before);
		_sorties.put(hunter.getObjectId(), sortie);
		remember(hunter, before.after(PhantomHunterManager.getInstance().playedHours(hunter), prey.getObjectId(), now));
		final boolean living = PhantomCompanionManager.living(prey);
		if (living)
		{
			prey.getVariables().set(HIT, now);
			ThreadPool.execute(() -> prey.getVariables().storeMe());
		}
		PhantomFarLife.getInstance().wake(hunter, "pk");
		PhantomFarLife.getInstance().wake(prey, "pk");
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " (" + hunter.getLevel() + ") threatens " + (living ? "the player " : "") + prey.getName() + " (" + prey.getLevel() + "): " + why + ", strikes in " + (wait / 1000) + " s.");
		if (PhantomBanter.audience(hunter) || living)
		{
			PhantomChat.getInstance().hunterSay(hunter, String.format(pick(why == Reason.ENEMY ? ENEMY_LINES : why == Reason.SCORE ? SCORE_LINES : PLACE_LINES), prey.getName()), "PK");
		}
		if (!living)
		{
			ThreadPool.schedule(() -> answer(prey, hunter), Rnd.get(1000, 2500));
		}
		ThreadPool.schedule(() -> strike(hunter, prey, sortie, now + wait), wait);
	}

	/** Пешка услышала угрозу: смелая ждёт, остальные бегут сразу. */
	private static void answer(Player prey, Player hunter)
	{
		if (prey.isDead() || !prey.isOnline() || !PhantomHunterManager.getInstance().hunts(prey))
		{
			return;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(prey.getName());
		final boolean stands = PhantomPkModel.stands(template == null ? 1 : template.getTemper(), hunter.getLevel() - prey.getLevel(), prey.getCurrentHp() / Math.max(1, prey.getMaxHp()));
		if (PhantomBanter.audience(prey))
		{
			PhantomChat.getInstance().hunterSay(prey, pick(stands ? STAND_LINES : RUN_LINES), "PK");
		}
		if (!stands)
		{
			PhantomPk.run(prey, hunter);
		}
	}

	private void strike(Player hunter, Player prey, Sortie sortie, long now)
	{
		if (_sorties.get(hunter.getObjectId()) != sortie)
		{
			return;
		}
		// Тот, кого уже бьёт жертва, всё равно занят дракой: его ход — обычная сдача.
		final Killer me = killer(hunter, true);
		String mine = !enabled() || !hunter.isOnline() ? "gone" : PhantomPkModel.refusal(me);
		String theirs = null;
		if (mine == null)
		{
			theirs = !prey.isOnline() ? "gone" : refusal(me, hunter, prey, now, true);
			// Ушла в город свитком — не убежала: сперва куда делась, потом далеко ли.
			if (!PhantomPkModel.taken(null, theirs, false) && (hunter.calculateDistance2D(prey) > REACH))
			{
				theirs = "ran away";
			}
			if ((theirs == null) && !PhantomHunterManager.getInstance().startPk(hunter, prey))
			{
				mine = "busy";
			}
		}
		if ((mine != null) || (theirs != null))
		{
			_sorties.remove(hunter.getObjectId(), sortie);
			// Жертва ударила первой — драка уже идёт, вылазка состоялась.
			final boolean back = PhantomPkModel.taken(mine, theirs, PhantomCompanionManager.living(prey)) && !PhantomHunterManager.getInstance().fights(hunter, prey);
			if (back)
			{
				_again.put(hunter.getObjectId(), now + AGAIN);
				remember(hunter, sortie.before);
			}
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " leaves " + prey.getName() + " alone: " + (mine != null ? mine : theirs + " (the prey)") + (back ? ", the sortie is not spent." : "."));
			return;
		}
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " attacks " + prey.getName() + ".");
	}

	/**
	 * Драка кончилась ({@code PhantomHunterManager.fight}).
	 * @param enemy {@code null} — вышел из игры
	 */
	void ended(Player hunter, Player enemy, Motive motive, boolean killed)
	{
		_sorties.remove(hunter.getObjectId());
		final int karma = PhantomCompat.karma(hunter);
		final String name = enemy == null ? "nobody" : enemy.getName();
		if (motive == Motive.DEFENCE)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " (red) " + (killed ? "fought off and killed " : "is done with ") + name + ", karma " + karma + ".");
			return;
		}
		// Жертва ответила и флагнулась — это ПвП, кармы нет: считать такие отдельно.
		LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + (killed ? " killed " : " lost ") + name + ", karma " + karma + ", PK " + hunter.getPkKills() + (killed ? karma > 0 ? ": red." : ": a fair fight." : "."));
		if (killed)
		{
			if (karma > 0)
			{
				PhantomNews.post("pk", PhantomSpeech.format("ПК: %s (%s) убивает %s (%s)", hunter.getName(), hunter.getLevel(), enemy.getName(), enemy.getLevel()), hunter.getName(), hunter);
			}
			PhantomGestures.getInstance().onVictory(hunter);
		}
		if (PhantomBanter.audience(hunter))
		{
			PhantomChat.getInstance().hunterSay(hunter, pick(killed ? KILL_LINES : MISS_LINES), "PK");
		}
	}

	// ---------- Память ----------

	static Past past(Player hunter)
	{
		return Past.decode(hunter.getVariables().getString(VARIABLE, ""));
	}

	static void remember(Player hunter, Past past)
	{
		hunter.getVariables().set(VARIABLE, past.encode());
		ThreadPool.execute(() -> hunter.getVariables().storeMe());
	}

	private static String pick(String[] lines)
	{
		return PhantomSpeech.line(lines[Rnd.get(lines.length)]);
	}

	static PhantomPkNature getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomPkNature INSTANCE = new PhantomPkNature();
	}
}