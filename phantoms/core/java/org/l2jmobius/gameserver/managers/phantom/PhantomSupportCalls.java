package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.GeneralConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.ChatBroadcastType;

/**
 * L2Hub: саппорт без пати просится сам (ключ {@code HunterSupportCalls}, по умолчанию выключен; docs/PHANTOMS.md, «Роли в пати»).
 * <ul>
 * <li>Пешка-баффер на споте или в городе видит живого своего уровня без такого же саппорта в пати — пишет ему в личку «я пп 52, возьмёшь?». Инвайт примет и посреди городских дел.</li>
 * <li>Рядом никого, а в его регионе есть живой, которому он пригодится, — кричит «пп 52 ищет пати» с теми же промежутками, что и остальные «лфп».</li>
 * <li>Один охотник пробует не чаще раза в {@value #HUNTER_GAP} мс, а там, где бафы раздают даром, — втрое реже. К живому — по общим правилам первой реплики ({@link PhantomInitiative}).</li>
 * </ul>
 */
final class PhantomSupportCalls
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSupportCalls.class.getName());

	private static final long LOOK_GAP = 30000;
	private static final long HUNTER_GAP = 1200000;
	/** Есть бесплатные бафы — саппорт не нарасхват. */
	private static final int FREE_FACTOR = 3;
	/** Столько он помнит, что сам напросился. */
	private static final long OFFER_TTL = 300000;
	private static final int RANGE = 1500;
	private static final int LEVEL_GAP = 5;
	/** Общий чат слышно отсюда. */
	private static final int SAY_RANGE = 1250;
	private static final int ANYONE = 0;

	private static final String[] ASKS =
	{
		"я %s %s, возьмёшь в пати?",
		"бафы нужны? %s %s, кинь пати",
		"го вместе? я %s %s, бафать буду"
	};
	private static final String[] SHOUTS =
	{
		"%s %s ищет пати",
		"%s %s лфп, бафы свои",
		"кому %s? %s ур, свободен"
	};

	private final Map<Integer, Long> _next = new ConcurrentHashMap<>();
	private volatile long _nextShout;
	/** Охотник → к кому попросился ({@link #ANYONE} — криком, к любому) и до какого времени ждёт. */
	private final Map<Integer, Offer> _offers = new ConcurrentHashMap<>();

	private record Offer(int player, long until)
	{
	}

	private PhantomSupportCalls()
	{
	}

	/**
	 * Из тика охотника на каче и в городе.
	 * @param heard в мире есть живые игроки
	 */
	void tick(Player hunter, PhantomTemplate template, boolean heard, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_SUPPORT_CALLS || !heard || (template.getRole() != PhantomTemplate.Role.BUFFER))
		{
			return;
		}
		final int id = hunter.getObjectId();
		if (now < _next.getOrDefault(id, 0L))
		{
			return;
		}
		_next.put(id, now + LOOK_GAP + Rnd.get(10000));
		if (hunter.isInParty() || hunter.isDead() || hunter.isTeleporting() || hunter.isInStoreMode() || !PhantomSupport.canBuff(hunter) || busy(hunter) || (PhantomHunterManager.getInstance().mood(hunter) == PhantomMood.TIRED))
		{
			return;
		}

		final long rest = HUNTER_GAP * (PhantomRoles.buffsNeeded() ? 1 : FREE_FACTOR);
		for (Player player : World.getVisibleObjectsInRange(hunter, Player.class, RANGE))
		{
			if (!useful(hunter, player) || !PhantomInitiative.getInstance().mayAddress(hunter, player, now))
			{
				continue;
			}
			_next.put(id, now + rest);
			_offers.put(id, new Offer(player.getObjectId(), now + OFFER_TTL));
			PhantomInitiative.getInstance().book(hunter, player, now);
			PhantomCompanionManager.whisper(hunter, player, PhantomSpeech.format(ASKS[Rnd.get(ASKS.length)], PhantomSpeech.line(PhantomRoles.word(template, hunter)), hunter.getLevel()));
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " asks " + player.getName() + " for a party.");
			return;
		}

		if (now < _nextShout)
		{
			return;
		}
		_nextShout = now + LOOK_GAP;
		for (Player player : World.getPlayers())
		{
			if (!PhantomManager.getInstance().isPhantom(player) && useful(hunter, player) && hears(hunter, player))
			{
				// Промежутки между «лфп» общие со стратегом и директором чата.
				final String word = PhantomHunterManager.getInstance().lfpShout(hunter, now);
				if (word != null)
				{
					_next.put(id, now + rest);
					_offers.put(id, new Offer(ANYONE, now + OFFER_TTL));
					PhantomChat.getInstance().hunterShout(hunter, PhantomSpeech.format(SHOUTS[Rnd.get(SHOUTS.length)], word, hunter.getLevel()));
					LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " shouts that he is free.");
				}
				return;
			}
		}
	}

	/**
	 * @return инвайт примет и из города: сам недавно попросился к этому живому или кричал, что ищет пати, либо зовёт друг и тот, с кем договорились ({@link PhantomRoles#bonded})
	 */
	boolean offered(Player hunter, Player player)
	{
		if (PhantomRoles.bonded(hunter, player))
		{
			return !busy(hunter);
		}
		final Offer offer = _offers.get(hunter.getObjectId());
		return PhantomHuntersConfig.HUNTER_SUPPORT_CALLS && (offer != null) && ((offer.player() == player.getObjectId()) || (offer.player() == ANYONE)) && (System.currentTimeMillis() < offer.until()) && !busy(hunter);
	}

	/** Живому он пригодится: близкий уровень, есть место, такого саппорта в пати ещё нет, зла друг на друга не держат. */
	private static boolean useful(Player hunter, Player player)
	{
		return !PhantomManager.getInstance().isPhantom(player) && (player.getClient() != null) && !player.getClient().isDetached() && !player.isInOfflineMode() && (player.getInstanceId() == hunter.getInstanceId())
			&& (Math.abs(player.getLevel() - hunter.getLevel()) <= PhantomRoles.inviteGap(hunter, player, LEVEL_GAP)) && (PhantomHunterManager.getInstance().slots(player) > 0)
			&& !PhantomRelations.getInstance().isEnemy(hunter, player) && !PhantomQuarrels.getInstance().bars(hunter, player) && !PhantomRoles.seats(player).contains(PhantomRoles.buffSeat(hunter));
	}

	private static boolean busy(Player hunter)
	{
		return (PhantomRaid.getInstance().raidOf(hunter) != null) || PhantomEvents.getInstance().isBusy(hunter) || PhantomOlympiad.getInstance().isBusy(hunter) || PhantomDuel.getInstance().isBusy(hunter) || PhantomOutcast.getInstance().plays(hunter) || PhantomTrade.getInstance().holds(hunter) || hunter.isCursedWeaponEquipped();
	}

	/** Крик уйдёт туда же, куда {@link PhantomChat#hunterShout}. */
	private static boolean hears(Player hunter, Player player)
	{
		final ChatBroadcastType trade = GeneralConfig.DEFAULT_TRADE_CHAT;
		if ((hunter.getLevel() < 20) || ((trade != ChatBroadcastType.ON) && (trade != ChatBroadcastType.GLOBAL)))
		{
			return hunter.calculateDistance2D(player) <= SAY_RANGE;
		}
		return (trade == ChatBroadcastType.GLOBAL) || (MapRegionData.getInstance().getMapRegionLocId(hunter) == MapRegionData.getInstance().getMapRegionLocId(player));
	}

	static PhantomSupportCalls getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		private static final PhantomSupportCalls INSTANCE = new PhantomSupportCalls();
	}
}
