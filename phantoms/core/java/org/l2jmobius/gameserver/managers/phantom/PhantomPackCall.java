// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.holders.player.BlockList;
import org.l2jmobius.gameserver.managers.phantom.PhantomPackCallModel.Answer;
import org.l2jmobius.gameserver.managers.phantom.PhantomPackCallModel.Guest;
import org.l2jmobius.gameserver.managers.phantom.PhantomPackCallModel.Pack;

/**
 * Патилидер кричит, куда ведёт пачку и кого в ней не хватает; живой отвечает «+» и получает приглашение (ключ {@code HunterPackCalls}, раздел 4.236).
 * Никого не ждёт: пачка уже идёт. Дальше живого ведёт {@link PhantomPartyLead}.
 */
final class PhantomPackCall
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPackCall.class.getName());

	/** Белый чат слышно на столько. */
	private static final int SAY_RANGE = 1250;
	/** Окно «вступить в пати?» у клиента живёт меньше; потом «+» можно сказать снова. */
	private static final long INVITE = 30000;

	private static final String[] LINES =
	{
		"идём пачкой в %s, %s-%s лвл, нас %s%s. кто с нами — +",
		"пачка в %s, %s-%s лвл, нас %s%s. ставь +, возьму",
		"собрались в %s, %s-%s лвл, нас %s%s. есть желающие? +"
	};

	private static final class Call
	{
		final int leaderId;
		final String place;
		final long since;
		boolean repeated;
		/** Кому показали окно: objectId → до какого времени ждать ответа. */
		final Map<Integer, Long> invited = new ConcurrentHashMap<>();

		Call(int leaderId, String place, long since)
		{
			this.leaderId = leaderId;
			this.place = place;
			this.since = since;
		}
	}

	private static final Map<Integer, Call> CALLS = new ConcurrentHashMap<>();
	private static volatile long _lastShout;

	private PhantomPackCall()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_PACK_CALLS && PhantomPackLeader.enabled() && PhantomPartyLead.enabled();
	}

	/** Пачка собралась и пошла: сказать всем, куда. Живых в игре нет или только что кричала другая — промолчит. */
	static void open(Player leader, String place, long now)
	{
		if (enabled() && (place != null) && PhantomPackCallModel.mayShout(living().size(), fits(leader), now - _lastShout, PhantomHunterParty.getInstance().left(leader, now)))
		{
			cry(leader, place, now);
		}
	}

	private static void cry(Player leader, String place, long now)
	{
		_lastShout = now;
		CALLS.put(leader.getObjectId(), new Call(leader.getObjectId(), place, now));
		shout(leader, place);
	}

	private static void shout(Player leader, String place)
	{
		final Set<String> roles = new HashSet<>();
		final List<Player> pack = pack(leader);
		pack.forEach(member -> roles.add(PhantomRoles.role(member)));
		final List<String> lacks = PhantomPartyRoles.lacks(roles, PhantomRoles.buffsNeeded());
		final String wanted = lacks.isEmpty() ? "" : PhantomSpeech.format(lacks.size() == 1 ? ", нужен %s" : ", нужны %s", PhantomPartyRoles.list(lacks.stream().map(role -> PhantomSpeech.line(PhantomPartyRoles.word(role, ""))).toList(), PhantomSpeech.line("и")));
		final String text = PhantomSpeech.format(LINES[Rnd.get(LINES.length)], place, Math.max(1, leader.getLevel() - PhantomPackCallModel.LEVEL_GAP), leader.getLevel() + PhantomPackCallModel.LEVEL_GAP, pack.size(), wanted);
		LOGGER.info(PhantomPackCall.class.getSimpleName() + ": " + leader.getName() + " (" + PhantomChat.getInstance().hunterShout(leader, text) + "): «" + text + "»");
	}

	/** Из тика ведущей пешки: кто согласился — принять, никто не отозвался — крикнуть ещё раз, вышел срок — забыть. */
	static void tick(Player leader, long now)
	{
		final Call call = CALLS.get(leader.getObjectId());
		if (call == null)
		{
			return;
		}
		for (Map.Entry<Integer, Long> asked : call.invited.entrySet())
		{
			final Player guest = World.getPlayer(asked.getKey());
			if ((guest != null) && leader.isInParty() && (guest.getParty() == leader.getParty()))
			{
				call.invited.remove(asked.getKey());
				PhantomPartyLead.welcome(leader, guest, call.place, now);
			}
			else if ((guest == null) || (now >= asked.getValue()))
			{
				call.invited.remove(asked.getKey());
			}
		}
		if (!enabled() || !leads(leader) || (((now - call.since) >= PhantomPackCallModel.LIFE) && call.invited.isEmpty()))
		{
			close(leader);
			return;
		}
		if (!call.repeated && ((now - call.since) >= PhantomPackCallModel.AGAIN) && ((now - call.since) < PhantomPackCallModel.LIFE))
		{
			call.repeated = true;
			if (call.invited.isEmpty() && !PhantomPartyLead.leads(leader) && fits(leader))
			{
				_lastShout = now;
				shout(leader, call.place);
			}
		}
	}

	/** Пачки больше нет или её ведёт другой. */
	static void close(Player leader)
	{
		final Call call = CALLS.remove(leader.getObjectId());
		if (call == null)
		{
			return;
		}
		// Окно у живого ещё открыто: согласись он сейчас, вышла бы пати с пешкой, которую никто не ведёт.
		for (int id : call.invited.keySet())
		{
			final Player guest = World.getPlayer(id);
			if ((guest != null) && (!guest.isInParty() || (guest.getParty() != leader.getParty())))
			{
				PhantomCompat.cancelJoinParty(leader, guest);
				say(leader, guest, "сорри, не успели, мы уже разошлись");
			}
		}
	}

	/** Он сейчас ждёт ответов на свой крик. */
	static boolean calls(Player leader)
	{
		return (leader != null) && CALLS.containsKey(leader.getObjectId());
	}

	/** «бд», «хил», «дд»: сокращение словарь узнаёт только в просьбе. */
	private static boolean role(String word)
	{
		return !PhantomPartyRoles.wants("нужен " + word).isEmpty();
	}

	// ---------- Ответ живого ----------

	/**
	 * «+» в крике, торговом или белом чате.
	 * @param near белый чат: слышат только те, кто рядом
	 * @return ответили ему, другим это уже не нужно
	 */
	static boolean onShout(Player speaker, String text, boolean near)
	{
		if (CALLS.isEmpty() || !enabled() || !PhantomCompanionManager.living(speaker) || !PhantomPackCallModel.plus(text, PhantomPackCall::role))
		{
			return false;
		}
		Player refuses = null;
		Player takes = null;
		long latest = 0;
		long newest = 0;
		for (Call call : CALLS.values())
		{
			final Player leader = World.getPlayer(call.leaderId);
			if ((leader == null) || !leads(leader) || stale(call) || (near && (leader.calculateDistance2D(speaker) > SAY_RANGE)))
			{
				continue;
			}
			// Подходящих несколько — тот, кто кричал последним: ему и отвечают.
			if ((judge(leader, speaker) == Answer.TAKE) && (call.since > newest))
			{
				newest = call.since;
				takes = leader;
			}
			if (call.since > latest)
			{
				latest = call.since;
				refuses = leader;
			}
		}
		final Player leader = takes != null ? takes : refuses;
		return (leader != null) && reply(leader, speaker);
	}

	/** Шёпот тому, кто кричал. */
	static boolean onWhisper(Player speaker, Player leader, String text)
	{
		final Call call = CALLS.get(leader.getObjectId());
		return (call != null) && enabled() && !stale(call) && leads(leader) && PhantomCompanionManager.living(speaker) && PhantomPackCallModel.asks(text, PhantomPackCall::role) && reply(leader, speaker);
	}

	private static boolean stale(Call call)
	{
		return (System.currentTimeMillis() - call.since) >= PhantomPackCallModel.LIFE;
	}

	private static boolean reply(Player leader, Player guest)
	{
		final Call call = CALLS.get(leader.getObjectId());
		if ((call == null) || (guest.isInParty() && (guest.getParty() == leader.getParty())))
		{
			return false;
		}
		final Answer answer = judge(leader, guest);
		LOGGER.info(PhantomPackCall.class.getSimpleName() + ": " + guest.getName() + " (" + guest.getLevel() + ") answers " + leader.getName() + ": " + answer + ".");
		switch (answer)
		{
			case TAKE ->
			{
				if (call.invited.containsKey(guest.getObjectId()))
				{
					return true;
				}
				if (!allowed(leader, guest) || !PhantomCompat.askJoinParty(leader, guest))
				{
					say(leader, guest, "не могу тебе щас пати кинуть. освободишься — ставь + ещё раз");
					return true;
				}
				call.invited.put(guest.getObjectId(), System.currentTimeMillis() + INVITE);
				PhantomSaid.invited(leader, guest);
				say(leader, guest, "лови пати");
			}
			case LEVEL -> PhantomCompanionManager.whisper(leader, guest, PhantomSpeech.format("сорри, у нас %s-%s лвл, опыт с тобой не пойдёт", Math.max(1, leader.getLevel() - PhantomPackCallModel.LEVEL_GAP), leader.getLevel() + PhantomPackCallModel.LEVEL_GAP));
			case ROLE -> PhantomCompanionManager.whisper(leader, guest, PhantomSpeech.format("%s у нас уже есть, сорри", PhantomSpeech.line(PhantomPartyRoles.word(PhantomRoles.role(guest), PhantomRoles.playerClass(guest)))));
			case FULL -> say(leader, guest, "всё, пати полная, сорри");
			case PARTY -> say(leader, guest, "ты уже в пати. выйдешь — ставь + ещё раз");
			case ENEMY -> say(leader, guest, "после того что было? не");
		}
		return true;
	}

	/** Запреты самой игры на приглашение, как в RequestJoinParty: ответ «да» она заново не проверяет. */
	private static boolean allowed(Player leader, Player guest)
	{
		for (Player player : List.of(leader, guest))
		{
			if (player.isDead() || (player.getInstanceId() != 0) || player.isInOlympiadMode() || player.isJailed() || player.isRegisteredOnEvent() || player.isCursedWeaponEquipped() || player.isPartyBanned())
			{
				return false;
			}
		}
		return !BlockList.isBlocked(guest, leader);
	}

	private static void say(Player leader, Player guest, String line)
	{
		PhantomCompanionManager.whisper(leader, guest, line);
	}

	// ---------- Мир ----------

	private static Answer judge(Player leader, Player guest)
	{
		final Set<String> seats = new HashSet<>();
		pack(leader).forEach(member -> seats.add(PhantomRoles.buffSeat(member)));
		final boolean enemy = PhantomRelations.getInstance().isEnemy(leader, guest) || PhantomQuarrels.getInstance().bars(leader, guest);
		return PhantomPackCallModel.answer(new Guest(guest.getLevel(), PhantomRoles.buffSeat(guest), guest.isInParty(), enemy), new Pack(leader.getLevel(), seats, PhantomCompat.availablePartySlots(leader)));
	}

	/** Кто в пачке надолго: твинк, который забежал бафнуть, ничьего места не занимает. */
	private static List<Player> pack(Player leader)
	{
		return leader.getParty().getMembers().stream().filter(member -> !PhantomSecondWindow.visiting(member)).toList();
	}

	/** Пачка цела, и ведёт её он сам. */
	private static boolean leads(Player leader)
	{
		return leader.isInParty() && leader.getParty().isLeader(leader) && !leader.isDead() && PhantomHunterParty.getInstance().isLeader(leader);
	}

	/** Кто-то из живых в игре подошёл бы этой пачке. */
	private static boolean fits(Player leader)
	{
		return living().stream().anyMatch(player -> judge(leader, player) == Answer.TAKE);
	}

	private static List<Player> living()
	{
		final List<Player> living = new ArrayList<>();
		for (Player player : World.getPlayers())
		{
			if (PhantomCompanionManager.living(player) && player.isOnline() && !player.isInOfflineMode())
			{
				living.add(player);
			}
		}
		return living;
	}

	/** Самопроверка PACKCALLS: крикнуть сейчас, сколько бы ни прошло с прошлого раза. */
	static boolean cryForTest(Player leader, String place, long now)
	{
		if (!enabled() || !leads(leader))
		{
			return false;
		}
		cry(leader, place, now);
		return true;
	}
}
