// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomFriendDefenceModel.Incident;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDamageReceived;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;

/**
 * L2Hub: друзья вступаются в драке (docs/PHANTOMS.md, раздел 4.229; ключ {@code HunterFriendDefence}, по умолчанию выключен).<br>
 * Друга — живого или пешку — ударил другой персонаж. Пешки рядом, которым он друг ({@link PhantomRelations#isFriend}), решают, бросать ли кач: по силам, характеру и тому, сколько ему должны
 * ({@link PhantomFriendDefenceModel}). Бьют только зачинщика и только с флагом или кармой: белых не убивают и кармы не берут. Дальше — обычная драка охотника ({@code PhantomHunterManager.fight}).
 * Дуэли, Олимпиада, ивенты, осады, войны кланов, Танатос и личные напарники — не сюда: там свои правила.
 */
final class PhantomFriendDefence
{
	private static final Logger LOGGER = Logger.getLogger(PhantomFriendDefence.class.getName());

	/** Друг видит драку в этом радиусе. */
	private static final int RANGE = 1500;
	/** Бросается не в ту же миг, мс. */
	private static final int REACT_MIN = 600;
	private static final int REACT_MAX = 2000;
	/** Через столько после начала жертва-пешка благодарит тех, кто вступился, мс. */
	private static final long THANKS = 45000;
	private static final long SAY_COOLDOWN = 60000;

	private static final String[] DEFEND_LINES = { "э, руки убрал от %s", "%s, держись, иду!", "своих не трогай" };
	private static final String[] BOTH_LINES = { "эй, вы чего, хватит", "народ, ну не надо, я вас обоих знаю" };

	private final PhantomFriendDefenceModel _model = new PhantomFriendDefenceModel();
	private volatile ConsumerEventListener _listener;
	/** Самопроверка BONDS: бросается каждый, у кого есть силы. */
	volatile boolean _sure;

	private PhantomFriendDefence()
	{
	}

	/** Из {@code PhantomHunterManager.control}, раз в 10 с: слушатель — только пока ключ включён. */
	synchronized void control(long now)
	{
		if (PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE && (_listener == null))
		{
			_listener = new ConsumerEventListener(Containers.Players(), EventType.ON_CREATURE_DAMAGE_RECEIVED, (OnCreatureDamageReceived event) -> onDamage(event), this);
			Containers.Players().addListener(_listener);
		}
		else if (!PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE && (_listener != null))
		{
			Containers.Players().removeListener(_listener);
			_listener = null;
			_model.clear();
		}
		_model.prune(now);
	}

	/** На каждый удар по персонажу: почти всегда это моб, поэтому сначала дешёвый отсев. */
	private void onDamage(OnCreatureDamageReceived event)
	{
		final Player attacker = event.getAttacker() instanceof Player player ? player : event.getAttacker() instanceof Summon summon ? summon.getOwner() : null;
		if ((attacker == null) || !PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE || (PhantomManager.getInstance().isPhantom(attacker) && !PhantomRelations.isHunter(attacker)) || !(event.getTarget() instanceof Player victim) || (attacker == victim) || (event.getDamage() <= 0) || event.isDamageOverTime() || !fair(attacker, victim))
		{
			return;
		}
		final Incident incident = _model.hit(attacker.getObjectId(), victim.getObjectId(), PhantomCompat.karma(victim) > 0, System.currentTimeMillis());
		if (incident != null)
		{
			ThreadPool.schedule(() -> rally(incident, attacker, victim), Rnd.get(REACT_MIN, REACT_MAX));
		}
	}

	/** Обычная драка в мире, а не поединок по правилам, осада, война или своя пати. */
	static boolean fair(Player attacker, Player victim)
	{
		return !CombatEventPolicy.sanctioned(attacker, victim) && !PhantomThanatos.is(attacker) && !PhantomThanatos.is(victim) && !PhantomManager.getInstance().isSecret(attacker) && !PhantomManager.getInstance().isSecret(victim)
			&& (victim.getInstanceId() == 0) && (attacker.getInstanceId() == 0) && !victim.isInsideZone(ZoneId.SIEGE) && !victim.isInsideZone(ZoneId.PVP)
			&& !(attacker.isInParty() && (attacker.getParty() == victim.getParty())) && ((victim.getClan() == null) || (victim.getClan() != attacker.getClan())) && !PhantomClanWars.getInstance().atWar(attacker, victim);
	}

	private void rally(Incident incident, Player foe, Player victim)
	{
		if (!PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE || foe.isDead() || !foe.isOnline() || victim.isDead() || !victim.isOnline())
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final boolean pk = PhantomCompat.karma(foe) > 0;
		final PhantomRelations relations = PhantomRelations.getInstance();
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final List<Player> friends = new ArrayList<>();
		for (Player hunter : World.getVisibleObjectsInRange(victim, Player.class, RANGE))
		{
			if ((hunter != foe) && !hunter.isDead() && PhantomRelations.isHunter(hunter) && !PhantomManager.getInstance().isSecret(hunter) && relations.isFriend(hunter, victim) && manager.isHunting(hunter))
			{
				friends.add(hunter);
			}
		}
		if (friends.isEmpty())
		{
			why(victim, "no friend on the hunt in sight of", foe);
		}
		// Первым — тот, кому жертва дороже.
		friends.sort(Comparator.comparingDouble((Player hunter) -> relations.gratitude(hunter, victim)).reversed());
		for (Player hunter : friends)
		{
			// Рейд и живых гостей не бросает; за ведущим пати бьёт и она вся — предел считает всех.
			if (PhantomPartyLead.leads(hunter) || (PhantomRaid.getInstance().raidOf(hunter) != null) || !_model.ask(incident, hunter.getObjectId(), hunter.isInParty() ? hunter.getParty().getMemberCount() : 1, pk, now))
			{
				why(hunter, "leads guests, is in a raid, was asked already or the crowd is full for", foe);
				continue;
			}
			if (relations.isFriend(hunter, foe) || ((hunter.getClan() != null) && (hunter.getClan() == foe.getClan())))
			{
				// Оба свои: ни на чью сторону.
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " takes no side, " + foe.getName() + " and " + victim.getName() + " are both friends.");
				if (PhantomBanter.audience(hunter))
				{
					PhantomChat.getInstance().hunterEvent(hunter, victim, "BOTH_FRIENDS", "рядом дерутся " + foe.getName() + " и " + victim.getName() + ", оба твои знакомые. Ты не встаёшь ни на чью сторону, скажи им одну короткую реплику, чтобы прекратили", BOTH_LINES[Rnd.get(BOTH_LINES.length)], SAY_COOLDOWN);
				}
				continue;
			}
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
			final float temper = template == null ? 1 : template.getTemper();
			if (!PhantomFriendDefenceModel.able(hunter.getLevel(), foe.getLevel(), hunter.getCurrentHp() / Math.max(1, hunter.getMaxHp()), incident.helpers.size(), pk) || PhantomPk.barredByCursed(hunter, foe) || (manager.mood(hunter) == PhantomMood.TIRED))
			{
				why(hunter, "is weaker, hurt, tired or barred against", foe);
				continue;
			}
			if (!_sure && (Rnd.get(100) >= PhantomFriendDefenceModel.chance(relations.gratitude(hunter, victim), temper)))
			{
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " sees " + foe.getName() + " hit " + victim.getName() + " and stays out.");
				continue;
			}
			// Белого не бьёт: флаг зачинщика гаснет или ещё не зажёгся — посмотрит при следующем ударе.
			if ((!pk && !foe.isAutoAttackable(hunter)) || hunter.isInsideZone(ZoneId.PEACE) || foe.isInsideZone(ZoneId.PEACE) || !manager.engagePk(hunter, foe))
			{
				_model.later(incident, hunter.getObjectId());
				why(hunter, foe.isAutoAttackable(hunter) || pk ? "is in a peace zone or busy fighting, later against" : "will not hit a white", foe);
				continue;
			}
			for (Player one : hunter.isInParty() ? hunter.getParty().getMembers() : List.of(hunter))
			{
				_model.joined(incident, one.getObjectId(), now);
			}
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " (" + hunter.getLevel() + ") stands up for " + victim.getName() + " (" + victim.getLevel() + ") against " + foe.getName() + " (" + foe.getLevel() + (pk ? ", PK" : "") + ").");
			if (PhantomBanter.audience(hunter))
			{
				final String line = PhantomSpeech.line(DEFEND_LINES[Rnd.get(DEFEND_LINES.length)]);
				PhantomChat.getInstance().hunterEvent(hunter, foe, "DEFEND", foe.getName() + " напал на твоего друга " + victim.getName() + ", и ты вступаешься. Скажи это одной короткой репликой", String.format(line, victim.getName()), SAY_COOLDOWN);
			}
			if (PhantomRelations.isHunter(victim))
			{
				ThreadPool.schedule(() -> thank(victim, hunter), THANKS);
			}
		}
	}

	/** Самопроверка BONDS: почему этот не вступился. В обычном мире молчит. */
	private void why(Player hunter, String reason, Player foe)
	{
		if (_sure)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " " + reason + " " + foe.getName() + ".");
		}
	}

	private static void thank(Player victim, Player helper)
	{
		if (victim.isOnline() && !victim.isDead() && helper.isOnline())
		{
			PhantomRelations.getInstance().record(victim, helper, PhantomRelations.Kind.DEFENDED);
		}
	}

	/** @return {@code helper} бьёт {@code foe} за друга: тот начал сам */
	boolean deserved(Player foe, Player helper)
	{
		return PhantomHuntersConfig.HUNTER_FRIEND_DEFENCE && _model.deserved(foe.getObjectId(), helper.getObjectId());
	}

	static PhantomFriendDefence getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomFriendDefence INSTANCE = new PhantomFriendDefence();
	}
}
