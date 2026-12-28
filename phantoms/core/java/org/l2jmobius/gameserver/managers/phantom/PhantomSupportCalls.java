// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;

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
	/** Попросился — столько стоит и ждёт ответа; сказали «го» — столько ждёт приглашения. */
	private static final long ANSWER = 60000;
	private static final long INVITE = 180000;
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

	private static final Set<String> YES = Set.of("+", "да", "ага", "угу", "го", "ок", "окей", "ладно", "хорошо", "конечно", "можно", "давай", "возьму", "беру", "кину", "кидаю", "погнали", "пошли", "yes", "yep", "yeah", "ok", "okay", "sure", "go", "lets", "da", "aga", "davai", "poshli", "pognali");
	private static final Set<String> NO = Set.of("не", "нет", "неа", "сорри", "занят", "занята", "потом", "позже", "no", "nope", "nah", "sorry", "later", "ne", "net");
	private static final Set<String> SOON = Set.of("ща", "щас", "сейчас", "минуту", "минутку", "подожди", "погоди", "wait", "sec");
	/** «Не кину», «не сейчас» — отказ; «не, ща кину» — нет. */
	private static final Pattern REFUSES = Pattern.compile("(?<!\\p{L})не +(?:кину|возьму|беру|надо|нужно|сейчас|щас|ща|го|давай|можно)(?!\\p{L})");
	private static final Set<String> FILL = Set.of("ну", "в", "пати", "тебя", "ко", "мне", "надо", "нужно", "привет", "прив", "хай", "бро", "брат", "спс", "спасибо", "hi", "party", "to", "the", "thanks", "ty");

	/**
	 * @param hold до какого времени стоит и ждёт
	 * @param agreed живой сказал «го»
	 */
	private record Offer(int player, long until, long hold, boolean agreed)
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
		giveUp(hunter, now);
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
			_offers.put(id, new Offer(player.getObjectId(), now + OFFER_TTL, now + ANSWER, false));
			PhantomInitiative.getInstance().book(hunter, player, now);
			PhantomSaid.did(hunter, player, "ты без пати и первым(ой) написал(а) " + player.getName() + ": предложил(а) свои бафы и попросил(а) взять тебя в пати");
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
					_offers.put(id, new Offer(ANYONE, now + OFFER_TTL, 0, false));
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

	/** Ждёт приглашения именно от него. */
	boolean waitsFor(Player hunter, Player player, long now)
	{
		final Offer offer = _offers.get(hunter.getObjectId());
		return (offer != null) && (offer.player() == player.getObjectId()) && waits(hunter, now);
	}

	/** Попросился к живому сам, не криком: тоже ждёт ответа. */
	void asked(Player hunter, Player player, long until)
	{
		_offers.put(hunter.getObjectId(), new Offer(player.getObjectId(), until, until, false));
		PhantomSaid.did(hunter, player, "ты первым(ой) написал(а) " + player.getName() + " и попросил(а) взять тебя в пати");
	}

	/** Попросился и ждёт ответа: не уходит, к другим не идёт. */
	boolean waits(Player hunter, long now)
	{
		final Offer offer = _offers.get(hunter.getObjectId());
		return (offer != null) && (now < offer.hold()) && !hunter.isInParty() && (World.getPlayer(offer.player()) != null);
	}

	/**
	 * Живой ответил на просьбу или на крик: «го» — ждёт приглашения, «нет» — идёт по делам, другие слова — разговор, но и он не уходит на полуслове. Спрашивают последним: «ок» услуге, мастеру или встрече — не сюда.
	 * @return ответил сам, мозги не нужны
	 */
	boolean onChat(Player speaker, Player hunter, PhantomTemplate template, String channel, String text, long now)
	{
		final int id = hunter.getObjectId();
		final Offer offer = _offers.get(id);
		if ((offer == null) || (now >= offer.until()) || ((offer.player() != ANYONE) && (offer.player() != speaker.getObjectId())) || hunter.isInParty() || busy(hunter))
		{
			return false;
		}
		final Boolean word = word(text, hunter.getName());
		if (word == null)
		{
			if (offer.player() != ANYONE)
			{
				_offers.replace(id, offer, new Offer(offer.player(), Math.max(offer.until(), now + ANSWER), Math.max(offer.hold(), now + ANSWER), offer.agreed()));
			}
			return false;
		}
		if (word)
		{
			_offers.put(id, new Offer(speaker.getObjectId(), now + OFFER_TTL, now + INVITE, true));
			// Не обещать того, в чём тут же откажет: далёкий уровень, обида, сидит лавкой.
			if (!PhantomHunterManager.getInstance().acceptsInvite(template, speaker))
			{
				_offers.remove(id);
				PhantomChat.getInstance().reply(hunter, speaker, channel, PhantomSpeech.line("сорри, уже не выйдет. в другой раз"));
				return true;
			}
			PhantomSaid.did(hunter, speaker, speaker.getName() + " согласился(ась) взять тебя в пати");
			PhantomChat.getInstance().reply(hunter, speaker, channel, PhantomSpeech.format("кидай пати: /invite %s, стою жду", hunter.getName()));
			return true;
		}
		if (offer.player() == ANYONE)
		{
			return false;
		}
		// Ждать перестал, но приглашение ещё примет: «потом» бывает и через минуту.
		_offers.put(id, new Offer(offer.player(), Math.max(offer.until(), now + OFFER_TTL), 0, false));
		PhantomSaid.did(hunter, speaker, speaker.getName() + " пока не берёт тебя в пати, и ты больше не ждёшь");
		PhantomChat.getInstance().reply(hunter, speaker, channel, PhantomSpeech.line("ок, понадоблюсь — зови"));
		return true;
	}

	/** Взяли в пати: просьба исполнена. */
	void joined(Player hunter, Player player)
	{
		if (_offers.remove(hunter.getObjectId()) != null)
		{
			PhantomSaid.did(hunter, player, player.getName() + " взял(а) тебя в свою пати");
		}
	}

	/** Обещали позвать и не позвали: предупредить и пойти по делам. */
	private void giveUp(Player hunter, long now)
	{
		final int id = hunter.getObjectId();
		final Offer offer = _offers.get(id);
		if ((offer == null) || !offer.agreed() || (now < offer.hold()) || !_offers.replace(id, offer, new Offer(offer.player(), offer.until(), 0, false)))
		{
			return;
		}
		final Player player = World.getPlayer(offer.player());
		if ((player != null) && !hunter.isInParty() && ((now - offer.hold()) < ANSWER))
		{
			PhantomSaid.did(hunter, player, player.getName() + " так и не позвал(а) тебя, и ты больше не ждёшь");
			PhantomCompanionManager.whisper(hunter, player, "ладно, побегу дальше. понадоблюсь — зови");
		}
	}

	/** @return «да», «нет» или {@code null}: сказано что-то другое или и то и другое («сорри, ща кину») */
	static Boolean word(String text, String name)
	{
		final String said = text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("(?<![\\p{L}\\d])" + Pattern.quote(name.toLowerCase(Locale.ROOT)) + "(?![\\p{L}\\d])", " ").replace('ё', 'е');
		final String line = said.replace("+", " + ").replaceAll("[^\\p{L}+]+", " ").strip();
		if (line.isEmpty() || (line.length() > 40))
		{
			return null;
		}
		boolean yes = false;
		boolean no = false;
		boolean soon = false;
		for (String token : line.split(" +"))
		{
			if (NO.contains(token))
			{
				no = true;
			}
			else if (YES.contains(token))
			{
				yes = true;
			}
			else if (SOON.contains(token))
			{
				soon = true;
			}
			else if (!FILL.contains(token))
			{
				return null;
			}
		}
		if (no)
		{
			return (!yes && !soon) || REFUSES.matcher(said).find() ? Boolean.FALSE : null;
		}
		return yes ? Boolean.TRUE : null;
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
		return (PhantomRaid.getInstance().raidOf(hunter) != null) || PhantomEvents.getInstance().isBusy(hunter) || PhantomOlympiad.getInstance().isBusy(hunter) || PhantomDuel.getInstance().isBusy(hunter) || PhantomOutcast.getInstance().plays(hunter) || PhantomTrade.getInstance().holds(hunter) || hunter.isCursedWeaponEquipped() || PhantomRed.is(hunter);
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
