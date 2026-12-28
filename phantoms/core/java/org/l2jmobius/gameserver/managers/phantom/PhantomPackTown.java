// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.managers.phantom.PhantomPackTownModel.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomPackTownModel.Talk;
import org.l2jmobius.gameserver.managers.phantom.PhantomPackTownModel.Word;

/**
 * Пачка идёт в город вместе (docs/PHANTOMS.md, раздел 4.242): ведущему или двоим пора за запасом — свиток жмут все, каждый делает свои дела, у гейткипера ждут друг друга и вместе летят назад.
 * Кто что делает в городе, решает {@link PhantomHunterManager}; когда пора и сколько ждать — {@link PhantomPackTownModel}.
 */
final class PhantomPackTown
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPackTown.class.getName());

	/** Живой дальше этого — ещё едет или отстал: без него с места не уходят. */
	private static final int NEAR = 2500;
	/** Живой у гейткипера: стоит к нему не дальше. */
	private static final int GATE = 1000;
	/** Живой согласился, а в город не пошёл: столько его ещё ждут там, дальше считают, что он остался на споте. */
	private static final long FOLLOWS = 60000;
	private static final long TICK_GAP = 10000;
	/** Ведущего забрала осада, ивент или матч: столько его ждут, потом каждый сам по себе. Дуэль короче. */
	static final long LEADER_BUSY = 180000;

	enum Stage
	{
		/** Ни в каком походе. */
		NONE,
		/** Делает дела и ждёт остальных. */
		TOWN,
		/** Пора назад. */
		BACK
	}

	private static final class Trip
	{
		final long start;
		/** Пешки, которые ещё в городе: вернулся — вычеркнут. */
		final Set<Integer> out = ConcurrentHashMap.newKeySet();
		final Set<Integer> ready = ConcurrentHashMap.newKeySet();
		volatile long firstReady;
		volatile boolean back;
		volatile long tickAt;

		Trip(long start)
		{
			this.start = start;
			tickAt = start;
		}
	}

	/** Ведущий → поход. */
	private static final Map<Integer, Trip> TRIPS = new ConcurrentHashMap<>();
	private static final Map<Integer, Talk> TALKS = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> REST = new ConcurrentHashMap<>();

	private PhantomPackTown()
	{
	}

	/** Он ведёт пати, которая ходит в город вся. Без этого ведущий уходит один, и пати распадается. */
	static boolean handles(Player leader)
	{
		return PhantomHuntersConfig.HUNTER_PACK_TOWN && leader.isInParty() && leader.getParty().isLeader(leader) && PhantomHunterParty.getInstance().staysTogether(leader);
	}

	// ---------- Когда идти ----------

	/**
	 * @param reason повод: свой у ведущего или общий у двоих; {@code null} — незачем
	 * @param own повод у самого ведущего
	 * @param calm пати сейчас никто не бьёт
	 * @return все вместе уходят сейчас
	 */
	static boolean leaves(Player leader, String reason, boolean own, boolean calm, long now)
	{
		final Talk talk = TALKS.computeIfAbsent(leader.getObjectId(), id -> new Talk());
		synchronized (talk)
		{
			if ((reason != null) && (now < REST.getOrDefault(leader.getObjectId(), 0L)))
			{
				return false;
			}
			final Party party = leader.getParty();
			final List<Player> guests = inField(party);
			// Лежачего не бросают, отставшего живого — тоже.
			if ((reason != null) && (party.getMembers().stream().anyMatch(Player::isDead) || guests.stream().anyMatch(guest -> !near(leader, guest, NEAR))))
			{
				talk.leaveAt = 0;
				return false;
			}
			final Step step = PhantomPackTownModel.step(talk, reason != null, ids(guests), now);
			if (step != Step.GO)
			{
				talk.leaveAt = 0;
				if (step == Step.ASK)
				{
					PhantomCompanionManager.partySayAsIs(leader, PhantomSpeech.format(talk.asked == 1 ? "%s, заскочим в город?" : "%s, совсем уже край. давай в город?", what(reason, own)));
					LOGGER.info(PhantomPackTown.class.getSimpleName() + ": " + leader.getName() + " asks to go to town: " + reason + ", time " + talk.asked + ".");
				}
				return false;
			}
			if (talk.leaveAt == 0)
			{
				talk.leaveAt = now;
			}
			return calm;
		}
	}

	/** Собрались в город, но ещё отбиваются: новых мобов не берут. */
	static boolean leaving(Player leader, long now)
	{
		final Talk talk = TALKS.get(leader.getObjectId());
		return (talk != null) && PhantomPackTownModel.holdsFire(talk, now) && handles(leader);
	}

	private static String what(String reason, boolean own)
	{
		final String what = switch (reason)
		{
			case "out of ammo" -> own ? "у меня стрелы кончились" : "у наших стрелы кончились";
			case "low supplies" -> own ? "у меня сосы кончаются" : "у наших сосы кончаются";
			case "summon crystals" -> own ? "у меня кристаллы на призыв кончились" : "у наших кристаллы на призыв кончились";
			case "inventory pressure" -> own ? "у меня сумка битком" : "у наших сумки битком";
			default -> own ? "у меня дела в городе" : "у наших дела в городе";
		};
		return PhantomSpeech.line(what);
	}

	/**
	 * Слово живого в чате пати в ответ на «заскочим в город?».
	 * @return {@code true}, если разговор окончен
	 */
	static boolean onChat(Player speaker, String text)
	{
		final Party party = speaker.getParty();
		final Player leader = party == null ? null : party.getLeader();
		if ((leader == null) || (leader == speaker) || !PhantomCompanionManager.living(speaker))
		{
			return false;
		}
		final Talk talk = TALKS.get(leader.getObjectId());
		final Word word = talk == null ? Word.NONE : PhantomPackTownModel.word(text);
		if ((word == Word.NONE) || TRIPS.containsKey(leader.getObjectId()) || !handles(leader) || PhantomCompat.isInTown(speaker))
		{
			return false;
		}
		// Его спросили ещё и «отходим?»: просто «да» и «нет» — об этом, в город — только прямым словом.
		if ((word != Word.TOWN) && PhantomPartyRetreat.asks(speaker))
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		final boolean agreed;
		synchronized (talk)
		{
			if (!PhantomPackTownModel.answer(talk, speaker.getObjectId(), word, now))
			{
				return false;
			}
			agreed = PhantomPackTownModel.agreed(talk, ids(inField(party)), now);
		}
		PhantomCompanionManager.partySay(leader, word == Word.NO ? "ок, терплю. но надолго меня не хватит" : agreed ? "погнали. закупаемся и встречаемся у гейта" : "понял. но решаем все вместе");
		return true;
	}

	// ---------- Поход ----------

	static void begin(Player leader, List<Player> pawns, String reason, boolean own, long now)
	{
		final Trip trip = new Trip(now);
		pawns.forEach(pawn -> trip.out.add(pawn.getObjectId()));
		TRIPS.put(leader.getObjectId(), trip);
		TALKS.remove(leader.getObjectId());
		PhantomCompanionManager.partySayAsIs(leader, PhantomSpeech.format("%s, идём в город все вместе. закупились — и к гейту", what(reason, own)));
		LOGGER.info(PhantomPackTown.class.getSimpleName() + ": " + leader.getName() + " takes the pack to town: " + reason + (own ? "" : " (members)") + ", " + pawns.size() + " of " + leader.getParty().getMemberCount() + " go.");
	}

	/** Где он в общем походе. */
	static Stage stage(Player player)
	{
		final Party party = player.getParty();
		final Trip trip = party == null ? null : TRIPS.get(party.getLeader().getObjectId());
		return (trip == null) || !trip.out.contains(player.getObjectId()) ? Stage.NONE : trip.back ? Stage.BACK : Stage.TOWN;
	}

	/** Он в городе со своей пачкой: ни фаза «на каче», ни дорога следом за ведущим ему сейчас не нужны. */
	static boolean travels(Player player)
	{
		return !TRIPS.isEmpty() && (stage(player) != Stage.NONE);
	}

	/**
	 * Тик охотника, раньше проверки его пати: у ведущего срок похода в городе стоит.
	 * @param inTown он сейчас занят городскими делами
	 */
	static void tick(Player leader, boolean inTown, long now)
	{
		if (TRIPS.isEmpty())
		{
			return;
		}
		// Из города его увели дуэль, ивент или матч: заканчивать там нечего.
		if (!inTown && travels(leader))
		{
			returned(leader);
		}
		final Trip trip = TRIPS.get(leader.getObjectId());
		if (trip == null)
		{
			return;
		}
		if (!handles(leader))
		{
			forget(leader);
			return;
		}
		if (trip.out.contains(leader.getObjectId()))
		{
			final long passed = Math.min(now - trip.tickAt, TICK_GAP);
			PhantomHunterParty.getInstance().pause(leader, passed);
			PhantomPackLeader.pause(leader, passed);
		}
		trip.tickAt = now;
		final Party party = leader.getParty();
		if (trip.back)
		{
			// Отставшие вернутся сами. Вышел из пати или из игры — ждать некого.
			final Set<Integer> here = new HashSet<>();
			party.getMembers().forEach(member -> here.add(member.getObjectId()));
			trip.out.retainAll(here);
			if (trip.out.isEmpty())
			{
				TRIPS.remove(leader.getObjectId(), trip);
			}
			return;
		}
		final long waited = party.getMembers().stream().filter(member -> waits(trip, party, member, now)).count();
		if (PhantomPackTownModel.leaves((int) waited, trip.firstReady, trip.start, now))
		{
			trip.back = true;
			REST.put(leader.getObjectId(), now + PhantomPackTownModel.REST);
			LOGGER.info(PhantomPackTown.class.getSimpleName() + ": " + leader.getName() + " leads the pack back after " + ((now - trip.start) / 1000) + " s in town" + (waited == 0 ? "" : ", " + waited + " are late") + ".");
		}
	}

	/** Тик рядового в городе. Своего тика у ведущего нет — значит, он на осаде, ивенте или матче, и стоять у гейткипера до их конца незачем. */
	static void checkLeader(Player player, long now)
	{
		final Party party = player.getParty();
		final Player leader = party == null ? null : party.getLeader();
		final Trip trip = leader == null ? null : TRIPS.get(leader.getObjectId());
		if ((trip != null) && (leader != player) && ((now - trip.tickAt) >= LEADER_BUSY))
		{
			LOGGER.info(PhantomPackTown.class.getSimpleName() + ": " + leader.getName() + " is busy elsewhere, the pack does not wait for him.");
			forget(leader);
			PhantomHunterParty.getInstance().part(leader, "ведущий занят другим", now);
		}
	}

	private static boolean waits(Trip trip, Party party, Player member, long now)
	{
		if (member.isDead() || !member.isOnline())
		{
			return false;
		}
		if (!PhantomCompanionManager.living(member))
		{
			return trip.out.contains(member.getObjectId()) && !trip.ready.contains(member.getObjectId());
		}
		if (!PhantomCompat.isInTown(member))
		{
			return (now - trip.start) < FOLLOWS;
		}
		return party.getMembers().stream().noneMatch(pawn -> trip.ready.contains(pawn.getObjectId()) && near(pawn, member, GATE));
	}

	/** Дела сделаны, стоит у гейткипера. */
	static void ready(Player player, long now)
	{
		final Party party = player.getParty();
		final Trip trip = party == null ? null : TRIPS.get(party.getLeader().getObjectId());
		if ((trip == null) || !trip.ready.add(player.getObjectId()) || (trip.firstReady != 0))
		{
			return;
		}
		trip.firstReady = now;
		if (trip.out.size() > trip.ready.size())
		{
			PhantomCompanionManager.partySay(player, "я у гейта, жду остальных");
		}
	}

	/** Вернулся к охоте: ведущий вышел из города, остальные — за ним. */
	static void returned(Player player)
	{
		final Party party = player.getParty();
		final Trip trip = party == null ? null : TRIPS.get(party.getLeader().getObjectId());
		if (trip != null)
		{
			trip.out.remove(player.getObjectId());
			// Без ведущего в городе делать нечего, даже если собрались не все.
			trip.back |= party.isLeader(player);
		}
	}

	/** Живой остался на споте, хоть бы и лежит там: возвращаются только к нему. */
	static boolean guestStays(Player leader)
	{
		return leader.isInParty() && !inField(leader.getParty()).isEmpty();
	}

	/** Он всё ещё там один: пачка до него не дошла. */
	static boolean guestAlone(Player leader)
	{
		return leader.isInParty() && inField(leader.getParty()).stream().anyMatch(guest -> !near(leader, guest, NEAR));
	}

	/** Пачки больше нет или её ведёт другой. */
	static void forget(Player leader)
	{
		TRIPS.remove(leader.getObjectId());
		TALKS.remove(leader.getObjectId());
	}

	/** Живые, которые не в городе. */
	private static List<Player> inField(Party party)
	{
		return party.getMembers().stream().filter(member -> member.isOnline() && PhantomCompanionManager.living(member) && !PhantomCompat.isInTown(member)).toList();
	}

	private static Set<Integer> ids(List<Player> players)
	{
		final Set<Integer> ids = new HashSet<>();
		players.forEach(player -> ids.add(player.getObjectId()));
		return ids;
	}

	private static boolean near(Player first, Player second, int range)
	{
		return (first.getInstanceId() == second.getInstanceId()) && (first.calculateDistance2D(second) <= range);
	}
}
