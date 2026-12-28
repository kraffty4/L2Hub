// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.FakePlayersConfig;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;

/** Один прохожий отвечает на крик в городе. Лавки, ушедшие от клавиатуры и другие области молчат. */
public final class PhantomTownChat
{
	private static final int SHOUT_RANGE = 3500;
	private static final int SAY_RANGE = 1250;
	private static final int FALLBACK_DELAY = 1100;
	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS;
	private static final Pattern PUBLIC_CALL = Pattern.compile("^(?:ау+|ал+о+|есть кто|кто (?:тут|здесь|жив)|кто[- ]нибудь|живые есть|народ|всем (?:ку|привет)|привет всем|anyone (?:here|around|alive)|anybody here|hello (?:all|everyone))\\b", FLAGS);
	private static final Pattern GREETING = Pattern.compile("^(?:всем )?(?:ку+|привет\\p{L}*|здаров\\p{L}*|хай|hello|hi|hey)\\b", FLAGS);
	private static final Pattern TRADE = Pattern.compile("\\b(?:куплю|продам|скупаю|продаю|wts|wtb|buying|selling)\\b", FLAGS);
	private static final Map<Integer, Boolean> PASSERS = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> SPEAKERS = new HashMap<>();
	private static final Map<Long, Long> PLACES = new HashMap<>();

	private PhantomTownChat()
	{
	}

	/** Регистрирует только гуляющих горожан из включённого L2HubTownFakes. */
	public static void register(int npcId, boolean brain)
	{
		PASSERS.put(npcId, brain);
	}

	/** Из ChatShout после проверки канала, запрета чата и защиты от флуда. */
	public static void onShout(Player player, String text)
	{
		// Наём, который начинается, как сбор пати («ищу проводника»), onLfm отдаёт услугам сам.
		if (PhantomPackCall.onShout(player, text, false))
		{
			return;
		}
		if (PhantomHunterManager.isLfm(text))
		{
			PhantomHunterManager.getInstance().onLfm(player, ChatType.SHOUT, text);
			return;
		}
		if (!PhantomRequests.onChat(player, text) && !PhantomPlayerCrafter.onChat(player, text) && !PhantomServices.onShout(player, text) && !PhantomMarketChat.hear(player, text) && !PhantomRepute.onChat(player, text))
		{
			hear(player, text, true);
		}
	}

	/** В белом чате реагируем только на явное обращение ко всем после проверки имён и приказов. */
	static boolean onCall(Player player, String text)
	{
		return (text != null) && PUBLIC_CALL.matcher(text.strip()).find() && hear(player, text, false);
	}

	private static boolean hear(Player player, String text, boolean shout)
	{
		if (PASSERS.isEmpty() || !FakePlayersConfig.FAKE_PLAYERS_ENABLED || !FakePlayersConfig.FAKE_PLAYER_CHAT || (text == null) || text.isBlank() ||
			!player.isOnline() || player.isInOfflineMode() || PhantomManager.getInstance().isPhantom(player))
		{
			return false;
		}

		final int range = shout ? SHOUT_RANGE : SAY_RANGE;
		final int region = region(player);
		final int instance = player.getInstanceId();
		final String first = text.strip().split("[\\s,!:?]+", 2)[0];
		Npc chosen = null;
		int count = 0;
		for (Npc npc : World.getVisibleObjectsInRange(player, Npc.class, range))
		{
			if (PASSERS.containsKey(npc.getId()) && available(npc, player, region, instance, range))
			{
				if (npc.getName().equalsIgnoreCase(first))
				{
					chosen = npc;
					break;
				}
				if (Rnd.get(++count) == 0)
				{
					chosen = npc;
				}
			}
		}
		if ((chosen == null) || !reserve(player.getObjectId(), region, instance, System.currentTimeMillis()))
		{
			return false;
		}

		final Npc npc = chosen;
		final ChatType type = shout ? ChatType.SHOUT : ChatType.GENERAL;
		final AtomicBoolean done = new AtomicBoolean();
		final Consumer<String> answer = line ->
		{
			if (!line.isBlank() && done.compareAndSet(false, true) && player.isOnline() && !player.isInOfflineMode() &&
				(player.getInstanceId() == instance) && (region(player) == region) && available(npc, player, region, instance, range))
			{
				final CreatureSay packet = new CreatureSay(npc, type, npc.getName(), line);
				for (Player listener : World.getPlayers())
				{
					if (listener.isOnline() && !listener.isInOfflineMode() && (listener.getInstanceId() == instance) && (region(listener) == region) &&
						(shout || listener.isInsideRadius3D(npc, range)) && !BlockList.isBlocked(listener, npc.getObjectId()))
					{
						listener.sendPacket(packet);
					}
				}
			}
		};
		final Runnable fallback = () -> answer.accept(reply(text.strip()));
		if (Boolean.TRUE.equals(PASSERS.get(npc.getId())) && FakePlayersConfig.FAKE_PLAYER_BRAIN && !FakePlayerBrain.getInstance().isDown())
		{
			// На пустой ответ сервис не вызывает ни одного обработчика. Опоздавшая реплика не дублирует запасную.
			ThreadPool.schedule(fallback, 6500);
			FakePlayerBrain.getInstance().ask(player, npc, shout ? "shout" : "call", text, answer, () -> ThreadPool.schedule(fallback, FALLBACK_DELAY));
		}
		else
		{
			ThreadPool.schedule(fallback, Rnd.get(1100, 2200));
		}
		return true;
	}

	/** При отказе мозгов отвечает тот же фейк, к которому обратились по имени, если игрок ещё рядом. */
	public static Runnable namedFallback(Player player, Npc npc, String text, Consumer<String> answer)
	{
		final int instance = player.getInstanceId();
		final int id = npc.getObjectId();
		return () -> ThreadPool.schedule(() ->
		{
			if ((npc.getObjectId() == id) && player.isOnline() && !player.isInOfflineMode() && (player.getInstanceId() == instance) &&
				available(npc, player, region(player), instance, SAY_RANGE))
			{
				answer.accept(reply(text.strip()));
			}
		}, FALLBACK_DELAY);
	}

	private static int region(Player player)
	{
		return MapRegionData.getInstance().getMapRegionLocId(player);
	}

	private static boolean available(Npc npc, Player player, int region, int instance, int range)
	{
		return npc.isFakePlayer() && npc.isSpawned() && !npc.isDead() && !npc.isInCombat() && (npc.getInstanceId() == instance) &&
			(npc.isInsideRadius3D(player, range)) && (MapRegionData.getInstance().getMapRegionLocId(npc) == region) && !BlockList.isBlocked(player, npc.getObjectId());
	}

	private static synchronized boolean reserve(int player, int region, int instance, long now)
	{
		final long place = ((long) instance << 32) | (region & 0xffffffffL);
		if ((SPEAKERS.getOrDefault(player, 0L) > now) || (PLACES.getOrDefault(place, 0L) > now))
		{
			return false;
		}
		SPEAKERS.values().removeIf(until -> until <= now);
		PLACES.values().removeIf(until -> until <= now);
		SPEAKERS.put(player, now + 20000);
		PLACES.put(place, now + 8000);
		return true;
	}

	private static String reply(String text)
	{
		if (GREETING.matcher(text).find())
		{
			return PhantomSpeech.en() ? "hey :)" : "ку :)";
		}
		if (TRADE.matcher(text).find())
		{
			return PhantomSpeech.en() ? "try the trade channel" : "в торг напиши";
		}
		if (PUBLIC_CALL.matcher(text).find())
		{
			return PhantomSpeech.en() ? "yeah, I'm here" : "тут я, что такое?";
		}
		return PhantomSpeech.en() ? "heard you, dunno though" : "слышу, но тут не подскажу";
	}
}
