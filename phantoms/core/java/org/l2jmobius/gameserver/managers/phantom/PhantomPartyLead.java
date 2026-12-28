// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;

/**
 * Пешка-патилидер с живыми в пати (ключ {@code HunterLeadsPlayers}, раздел 4.231). Слово автора 2026-12-24: живой просит — пешка отдаёт управление, не просит — ведёт сама и командует словами.
 * Раньше она отдавала лидерство тут же, стоило живому согласиться, и ходила за ним хвостом.
 */
final class PhantomPartyLead
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPartyLead.class.getName());

	/** Дальше этого живой отстал: за мобами одного спота так не разойтись. */
	private static final int LOST = 2500;
	private static final int BACK = 1500;
	/** Не нашёлся за столько — пешка идёт дальше одна. Телепорт и дорога в это время укладываются. */
	static final long PATIENCE = 480000;
	/** Пришёл на крик: столько ему дают на дорогу, прежде чем спросить, где он. */
	private static final long ROAD = 180000;
	private static final long TICK_GAP = 10000;
	/** Две реплики подряд — не чаще: командир, который не замолкает, хуже молчаливого. */
	private static final long PAUSE = 12000;
	/** Об одном и том же — не чаще. */
	private static final long REPEAT = 90000;

	private static final Pattern WANTS_LEAD = Pattern.compile("(?:^| )(?:(?:дай|дайте|кинь|отдай|передай|давай|можно)(?: мне)? (?:лидер\\S*|лидерк\\S*|лд|пл|корону|управление)|(?:лидер\\S*|лд|пл) (?:мне|дай|кинь|передай|отдай)"
		+ "|(?:давай |можно |лучше )?я (?:сам[а]? )?(?:поведу|буду вести|буду лидером|порулю)|(?:give|pass)(?: me)? (?:the )?(?:lead|leader|pl)|let me lead|i(?:ll| will) lead|dai (?:lidera|lidere|ld)|ya povedu)(?= |$)");

	/** Что вокруг ведущего. Пусто — {@code null}. */
	record Look(String spot, PhantomPartyMind.State state, String fallen, String tough, String lost)
	{
	}

	/** Реплика: заготовка и что в неё подставить. */
	record Line(String text, String arg)
	{
	}

	static final class Talk
	{
		/** Сколько ждали каждого из тех, кого нет рядом, мс. */
		private final Map<Integer, Long> waited = new HashMap<>();
		private long tickAt;
		private String spot;
		private PhantomPartyMind.State state = PhantomPartyMind.State.READY;
		private boolean rested;
		private long quietUntil;
		private long lostSince;
		/** Кто из живых уже был рядом. Остальные ещё едут на место, о котором договорились. */
		private final Set<Integer> met = new HashSet<>();
		private final Map<String, Long> said = new HashMap<>();
	}

	private static final Map<Player, Talk> TALKS = Collections.synchronizedMap(new WeakHashMap<>());

	private PhantomPartyLead()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_LEADS_PLAYERS;
	}

	/** Живой просит лидерство себе. */
	static boolean wantsLead(String text)
	{
		return WANTS_LEAD.matcher(text.toLowerCase().replace('ё', 'е').replaceAll("[^a-zа-я0-9 ]", "").replaceAll("\\s+", " ").trim()).find();
	}

	/**
	 * Что сказать сейчас. Важное — раньше: лежачий, отставший, толстый моб, отдых, дорога.
	 * @return реплика или {@code null} — молчит
	 */
	static Line next(Talk talk, Look look, long now)
	{
		final boolean moved = (talk.spot != null) && (look.spot() != null) && !talk.spot.equals(look.spot());
		final PhantomPartyMind.State before = talk.state;
		if ((talk.quietUntil > now) && (look.fallen() == null))
		{
			return null;
		}
		// Запоминается только то, о чём уже можно говорить: иначе смена спота за время молчания пропала бы.
		talk.spot = look.spot() == null ? talk.spot : look.spot();
		talk.state = look.state();
		if (look.state() == PhantomPartyMind.State.READY)
		{
			final boolean rested = talk.rested;
			talk.rested = false;
			if (moved)
			{
				return say(talk, "move " + look.spot(), new Line("тут всё, двигаем на %s, держитесь рядом", look.spot()), now);
			}
			if (look.lost() != null)
			{
				return say(talk, "lost", new Line("%s, ты где? жду тебя", look.lost()), now);
			}
			if (look.tough() != null)
			{
				return say(talk, "tough", new Line("%s толстый, бьём все вместе", look.tough()), now);
			}
			return rested && (before != PhantomPartyMind.State.READY) ? say(talk, "go", new Line("погнали дальше", null), now) : null;
		}
		if ((look.state() == PhantomPartyMind.State.FALLEN) && (look.fallen() != null))
		{
			talk.rested = true;
			return before == PhantomPartyMind.State.FALLEN ? null : say(talk, "fallen", new Line("стоп, поднимаем %s, новых не берём", look.fallen()), now);
		}
		if (look.state() == PhantomPartyMind.State.PAUSE)
		{
			talk.rested = true;
			return before == PhantomPartyMind.State.PAUSE ? null : say(talk, "pause", new Line("передых, ману и хп набираем", null), now);
		}
		return null;
	}

	private static Line say(Talk talk, String what, Line line, long now)
	{
		if (now < talk.said.getOrDefault(what, 0L))
		{
			return null;
		}
		talk.said.values().removeIf(until -> now >= until);
		talk.said.put(what, now + REPEAT);
		talk.quietUntil = now + PAUSE;
		return line;
	}

	/** Живой согласился идти в пати к пешке: она остаётся ведущей. */
	static void begin(Player leader, Player guest, long now)
	{
		TALKS.put(leader, new Talk());
		PhantomHunterParty.getInstance().guest(leader, now);
		PhantomCompanionManager.partySay(leader, "я веду, качаемся тут. хочешь сам — скажи «я поведу», отдам лидера");
		LOGGER.info(PhantomPartyLead.class.getSimpleName() + ": " + leader.getName() + " leads the party with " + guest.getName() + ".");
	}

	/** Живой пришёл на крик ({@link PhantomPackCall}): пачка уже в пути, до места он добирается сам, и «ты где?» сразу не спрашивают. */
	static void welcome(Player leader, Player guest, String place, long now)
	{
		final Talk talk = TALKS.computeIfAbsent(leader, key -> new Talk());
		talk.said.put("lost", now + ROAD);
		PhantomHunterParty.getInstance().guest(leader, now);
		PhantomCompanionManager.partySayAsIs(leader, PhantomSpeech.format("%s, привет. веду я, мы в %s, подтягивайся туда. хочешь сам — скажи «я поведу»", guest.getName(), place));
		LOGGER.info(PhantomPartyLead.class.getSimpleName() + ": " + leader.getName() + " takes " + guest.getName() + " into the pack.");
	}

	/** Пачка вернулась из города (раздел 4.242): живой добирается на место сам, и ждут его заново. */
	static void backFromTown(Player leader, long now)
	{
		final Talk talk = TALKS.get(leader);
		if (talk != null)
		{
			talk.met.clear();
			talk.waited.clear();
			talk.lostSince = 0;
			talk.said.put("lost", now + ROAD);
		}
	}

	/**
	 * Тик ведущего.
	 * @param spot где он качается, {@code null} — нигде
	 * @return живой потерялся, и ждать его больше незачем: с кем прощаться, скажет {@link #overdue}
	 */
	static boolean tick(Player leader, String spot, long now)
	{
		final Party party = leader.getParty();
		if (!enabled() || (party == null) || !party.isLeader(leader))
		{
			return false;
		}
		final List<Player> guests = guests(party);
		if (guests.isEmpty())
		{
			if (TALKS.remove(leader) != null)
			{
				PhantomHunterParty.getInstance().guestGone(leader);
			}
			return false;
		}
		final Talk talk = TALKS.computeIfAbsent(leader, key -> new Talk());
		final Player near = guests.stream().filter(guest -> apart(leader, guest) <= (talk.lostSince == 0 ? LOST : BACK)).findFirst().orElse(null);
		guests.stream().filter(guest -> apart(leader, guest) <= LOST).forEach(guest -> talk.met.add(guest.getObjectId()));
		if (near != null)
		{
			talk.lostSince = 0;
		}
		else if (talk.lostSince == 0)
		{
			talk.lostSince = now;
		}
		final boolean road = PhantomHunterManager.getInstance().onTheWay(leader);
		final long overdue = patience(talk, guests, near != null, road, now);
		if ((overdue == guests.size()) || ((overdue > 0) && PhantomHunterParty.getInstance().goesOn(leader)))
		{
			return true;
		}

		// Отходят (раздел 4.236): об этом уже сказано, остальное не ко времени.
		if (PhantomPartyRetreat.active(leader))
		{
			return false;
		}
		final PhantomPartyMind.State state = PhantomPartyMind.state(leader, now);
		final Player fallen = party.getMembers().stream().filter(Player::isDead).findFirst().orElse(null);
		final Monster target = leader.getTarget() instanceof Monster monster ? monster : null;
		final Line line = next(talk, new Look(spot, state, fallen == null ? null : fallen.getName(), (target != null) && !target.isAlikeDead() && PhantomPartyHunt.tough(target, leader) ? target.getName() : null, near == null ? guests.stream().filter(guest -> !road || talk.met.contains(guest.getObjectId())).map(Player::getName).findFirst().orElse(null) : null), now);
		if (line != null)
		{
			PhantomCompanionManager.partySayAsIs(leader, line.arg() == null ? PhantomSpeech.line(line.text()) : PhantomSpeech.format(line.text(), line.arg()));
		}
		return false;
	}

	/**
	 * Срок у каждого гостя свой. Пока рядом хоть один живой, пачка стоит с ним, и остальных не торопят. Кто едет прямо на место, того ждут там: пока ведущий сам в дороге, его время не идёт.
	 * @return сколько гостей ждали достаточно
	 */
	private static long patience(Talk talk, List<Player> guests, boolean near, boolean road, long now)
	{
		// Тик идёт только на каче: город и рейд между двумя тиками ожиданием не считаются.
		final long passed = talk.tickAt == 0 ? 0 : Math.min(now - talk.tickAt, TICK_GAP);
		talk.tickAt = now;
		if (near)
		{
			talk.waited.clear();
			return 0;
		}
		talk.waited.keySet().retainAll(guests.stream().map(Player::getObjectId).toList());
		for (Player guest : guests)
		{
			final int id = guest.getObjectId();
			final Long waited = talk.waited.get(id);
			talk.waited.put(id, waited == null ? 0 : waited + (road && !talk.met.contains(id) ? 0 : passed));
		}
		return talk.waited.values().stream().filter(waited -> waited >= PATIENCE).count();
	}

	/** Этого живого ждали достаточно. */
	static boolean overdue(Player leader, Player guest)
	{
		final Talk talk = TALKS.get(leader);
		return (talk != null) && (talk.waited.getOrDefault(guest.getObjectId(), 0L) >= PATIENCE);
	}

	/** Пешка ждёт живого: он отстал, нового места без него не ищут. */
	static boolean waits(Player leader)
	{
		final Talk talk = TALKS.get(leader);
		return enabled() && (talk != null) && (talk.lostSince != 0) && leader.isInParty();
	}

	/** То же посреди дороги: ждёт того, кто шёл рядом и отстал. Кто рядом ещё не был, едет прямо на место, и встретятся они там. */
	static boolean waitsOnRoad(Player leader)
	{
		final Talk talk = TALKS.get(leader);
		final Party party = leader.getParty();
		return (party != null) && waits(leader) && guests(party).stream().anyMatch(guest -> talk.met.contains(guest.getObjectId()));
	}

	/**
	 * Слова живого в пати, которую ведёт пешка: просит лидерство — получает.
	 * @return {@code true}, если разговор окончен
	 */
	static boolean onChat(Player speaker, String text)
	{
		final Party party = speaker.getParty();
		final Player leader = party == null ? null : party.getLeader();
		if (!enabled() || (leader == null) || PhantomCompanionManager.living(leader) || !wantsLead(text))
		{
			return false;
		}
		// Конста, рейд и поход собраны под своего ведущего и без него рассыплются.
		if (!PhantomHunterParty.getInstance().isLeader(leader) || PhantomHunterParty.getInstance().isConsta(leader))
		{
			PhantomCompanionManager.partySay(leader, "не, тут веду я, всё уже расписано");
			return true;
		}
		if (PhantomCompanionManager.getInstance().yieldLead(speaker, leader))
		{
			TALKS.remove(leader);
			PhantomCompanionManager.partySay(leader, "держи лидера, командуй");
			LOGGER.info(PhantomPartyLead.class.getSimpleName() + ": " + leader.getName() + " gives the lead to " + speaker.getName() + ".");
		}
		else
		{
			PhantomCompanionManager.partySay(leader, "не, щас не могу");
		}
		return true;
	}

	/** Приказ живого пешкам, которых ведёт пешка: не молчать, а подсказать, как взять управление. */
	static boolean hint(Player speaker)
	{
		final Party party = speaker.getParty();
		final Player leader = party == null ? null : party.getLeader();
		if (!enabled() || (leader == null) || PhantomCompanionManager.living(leader) || !PhantomHunterParty.getInstance().isLeader(leader))
		{
			return false;
		}
		PhantomCompanionManager.partySay(leader, PhantomHunterParty.getInstance().isConsta(leader) ? "не, тут веду я, всё уже расписано" : "веду я. хочешь сам — скажи «я поведу»");
		return true;
	}

	/** Расходятся: с живым прощаются, а не исчезают молча. */
	static void farewell(Player leader, String reason)
	{
		final Party party = leader.getParty();
		TALKS.remove(leader);
		// Про деньги на дорогу он уже сказал сам.
		if (!enabled() || (party == null) || guests(party).isEmpty() || PhantomHunterManager.NO_FARE.equals(reason))
		{
			return;
		}
		PhantomCompanionManager.partySay(leader, "время вышло".equals(reason) ? "всё, мне пора, спасибо за кач" : "мне отойти надо, дальше без меня. спасибо за кач");
	}

	/** Ведущая пешка выходит: лидерство — первому живому, иначе сервер распустил бы пати вместе с друзьями. */
	static void leaveTo(Player leader)
	{
		final Party party = leader.getParty();
		if (party.isLeader(leader))
		{
			guests(party).stream().findFirst().ifPresent(guest -> party.changePartyLeader(guest.getName()));
		}
	}

	static boolean leads(Player leader)
	{
		final Party party = leader.getParty();
		return enabled() && (party != null) && party.isLeader(leader) && !guests(party).isEmpty();
	}

	private static List<Player> guests(Party party)
	{
		return party.getMembers().stream().filter(member -> member.isOnline() && PhantomCompanionManager.living(member)).toList();
	}

	private static double apart(Player leader, Player guest)
	{
		return leader.getInstanceId() == guest.getInstanceId() ? leader.calculateDistance2D(guest) : Double.MAX_VALUE;
	}
}
