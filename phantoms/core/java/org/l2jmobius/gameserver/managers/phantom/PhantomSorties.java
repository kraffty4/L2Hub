// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.End;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.Purpose;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.Report;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.Step;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.Verdict;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.View;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: клановые вылазки (ключ {@code HunterClanSorties}, по умолчанию выключен). На войне ({@link PhantomClanWars}) соклановец сообщает, где его убили, бьют или где стоит враг;
 * свободные пешки того же клана собирают обычную пати охотников ({@link PhantomHunterParty}), идут на то место и ищут врага. Что дальше, раз в 10 с решает
 * {@link PhantomSortieModel#review}: враг ушёл, усилился, наступило перемирие — расходятся. Бой — только через {@link PhantomBrawl}: ни карму, ни разницу уровней вылазка не отменяет.<br>
 * Живой член клана зовёт сам, в клан-чате: свободные приходят к нему и вступают в его пати. С ключом {@code HunterClanCall} (раздел 4.234) так же зовут на РБ, вылазок для этого не нужно,
 * а если все заняты, соклановцы бросают ради него свои пати пешек.<br>
 * Ключ {@code HunterClanWarPacks}: на войну идёт полная пачка по ролям ({@link PhantomClanPack}), а не двое-трое, кто подвернулся. На споре за спот без войны ({@link PhantomSpotDispute}) соклановцы приходят качаться рядом, не нападая.<br>
 * Сообщения и вылазки — только в памяти: после рестарта нападать не по чему. Кончилась вылазка — пати остаётся обычной пати охотников; живого, который её забрал, никто не бросает.
 */
final class PhantomSorties
{
	private static final Logger LOGGER = Logger.getLogger(PhantomSorties.class.getName());

	/** После старта охотники ещё расходятся по спотам. */
	private static final long WARM_UP = 10 * 60000L;
	private static final int REPORTS = 8;
	/** То же самое о том же враге — не чаще. */
	private static final long REPEAT = 5 * 60000L;
	/** Решили не идти — снова думают не раньше. */
	private static final long PASSED = 10 * 60000L;
	private static final int CHANCE = 60;
	/** Вступить к ведущему можно с такой разницей: {@code LFM_LEVEL_GAP} менеджера. */
	private static final int SQUAD_LEVELS = 5;
	private static final int CALL_LEVELS = 9;
	private static final int SIGHT = 2500;
	/** Соклановец видит врага отсюда — отряд идёт к нему ногами. */
	private static final int TRACK = 9000;
	/** Дальше от входа на спот след не ведёт: за 6000 поводок вернул бы ведущего назад телепортом. */
	private static final int ROAM = 5000;
	/** Мобы на месте старше бойца не больше чем на столько: иначе отряд ляжет от них, а не от врага. */
	private static final int OVER = 3;
	/** Сколько времени, потраченного на мобов по дороге, не засчитать в поиск, мс. */
	private static final long FENDED = 5 * 60000L;
	private static final long CALL_GAP = 5 * 60000L;
	/** Зов ждёт свободных: отряд клана ещё расходится. */
	private static final long CALL_WAIT = 40000;
	private static final int DISPUTE_HELP = 2;
	private static final long SAY_GAP = 60000;

	/** Свободных меньше — зовут и занятых. */
	private static final int WANTED = 2;
	/** Столько соклановцев бросит свою пати пешек. */
	private static final int PULL = 3;
	private static final int FULL_PARTY = 9;

	private static final String[] COMING_RAID = { "иду, на рб я всегда", "я в деле, лечу", "щас буду, без меня не начинай" };
	private static final String[] COMING = { "иду", "лечу, держись", "ща буду" };

	private static final class Sortie
	{
		final int clan;
		final Report report;
		/** По чьему слову ищут сейчас. */
		Report lead;
		final Player leader;
		final HuntSpot home;
		HuntSpot spot;
		long seenAt;
		Step step = Step.GO;
		volatile long since;
		int moves;
		/** Когда ведущего последний раз держали мобы и сколько на них ушло. */
		long fendAt;
		long fended;
		/** Насколько близко за всю вылазку подошли к врагу: для журнала. */
		int nearest = Integer.MAX_VALUE;
		/** Куда ведущий идёт искать и до какого времени. */
		volatile Location trail;
		/** Куда он уже бежит: след сменился — поворачивает на ходу. */
		volatile Location headed;
		volatile long trailUntil;
		int sweeps;

		Sortie(Report report, Player leader, HuntSpot home, HuntSpot spot, long now)
		{
			this.clan = report.clan();
			this.report = report;
			lead = report;
			this.leader = leader;
			this.home = home;
			this.spot = spot;
			seenAt = report.at();
			since = now;
		}
	}

	/**
	 * @param raid зовёт на РБ
	 * @param pulled занятых соклановцев уже отозвали из пати пешек
	 */
	private record Call(int caller, int clan, long until, boolean raid, boolean pulled)
	{
	}

	/** Клан → последние сообщения его людей. */
	private final Map<Integer, Deque<Report>> _reports = new ConcurrentHashMap<>();
	private final Map<Integer, Sortie> _sorties = new ConcurrentHashMap<>();
	/** Клан → сам собирается не раньше. */
	private final Map<Integer, Long> _next = new ConcurrentHashMap<>();
	/** Живой (objectId) → его зов; отвечает на него {@link #control}. */
	private final Map<Integer, Call> _calls = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextCall = new ConcurrentHashMap<>();
	/** Живой → кто пришёл по его зову. */
	private final Map<Integer, Set<String>> _called = new ConcurrentHashMap<>();
	private volatile long _start;

	private PhantomSorties()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_SORTIES;
	}

	/** Соклановцы первыми откликаются живому ({@code HunterClanCall}). */
	static boolean calls()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_CALL;
	}

	// ---------- Сообщения ----------

	/** Враги по войне стоят рядом ({@link PhantomClanWars}): каждый говорит о другом своим. */
	void onContact(Player a, Player b, long war)
	{
		if (enabled())
		{
			report(Purpose.SPOT, a, b, war);
			report(Purpose.SPOT, b, a, war);
		}
	}

	/** Враг по войне напал на соклановца. */
	void onAttack(Player victim, Player attacker, long war)
	{
		if (enabled())
		{
			report(Purpose.HELP, victim, attacker, war);
		}
	}

	/** Враг по войне убил соклановца. */
	void onKill(Player victim, Player killer, long war)
	{
		if (enabled())
		{
			report(Purpose.REVENGE, victim, killer, war);
		}
	}

	private void report(Purpose purpose, Player from, Player enemy, long war)
	{
		final HuntSpot spot = PhantomHunterManager.spotAt(enemy);
		if ((spot == null) || (from.getClanId() == 0) || (enemy.getClanId() == 0) || (war == 0))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		final Report report = new Report(purpose, from.getClanId(), enemy.getClanId(), war, from.getName(), enemy.getName(), enemy.getLevel(), spot.name, now, enemy.getX(), enemy.getY(), enemy.getZ());
		final Deque<Report> reports = _reports.computeIfAbsent(report.clan(), id -> new ArrayDeque<>());
		synchronized (reports)
		{
			for (Report last : reports)
			{
				if ((last.purpose() == purpose) && last.enemy().equals(report.enemy()) && last.place().equals(report.place()) && (last.war() == war) && ((now - last.at()) < REPEAT))
				{
					return;
				}
			}
			reports.addFirst(report);
			while (reports.size() > REPORTS)
			{
				reports.removeLast();
			}
		}
		if ((purpose != Purpose.SPOT) && PhantomRelations.isHunter(from))
		{
			final String place = PhantomText.spotName(spot.name);
			say(from, enemy, "SORTIE_REPORT", purpose == Purpose.REVENGE ? "тебя убил " + enemy.getName() + " из клана, с которым вы воюете, место — " + place + ". Сообщи своим" : "на тебя напал " + enemy.getName() + " из клана, с которым вы воюете, место — " + place + ". Позови своих", PhantomSpeech.format(purpose == Purpose.REVENGE ? "меня %s убил, это на %s" : "на меня %s напал! я на %s", enemy.getName(), place));
		}
	}

	private List<Report> reports(int clan)
	{
		final Deque<Report> reports = _reports.get(clan);
		if (reports == null)
		{
			return List.of();
		}
		synchronized (reports)
		{
			return new ArrayList<>(reports);
		}
	}

	/** Там ли ещё враги: тот самый или другие из его клана, живые, не в мирной зоне и в пределах поиска от этого места. */
	private static boolean stays(Report report)
	{
		final HuntSpot spot = PhantomHunterManager.spotNamed(report.place(), report.x(), report.y());
		final Clan clan = ClanTable.getInstance().getClan(report.enemyClan());
		if ((spot == null) || (clan == null))
		{
			return false;
		}
		for (ClanMember member : clan.getMembers())
		{
			final Player enemy = member.getPlayer();
			if (open(enemy) && (enemy.getInstanceId() == 0) && (enemy.calculateDistance2D(spot.entry) <= ROAM))
			{
				return true;
			}
		}
		return false;
	}

	/** Враг, с которым можно встретиться: в игре, жив, виден и не под защитой города. */
	private static boolean open(Player enemy)
	{
		return (enemy != null) && enemy.isOnline() && !enemy.isDead() && !enemy.isInvisible() && !PhantomManager.ownerAway(enemy) && !enemy.isInsideZone(ZoneId.PEACE);
	}

	private void forget(int clan, Report report)
	{
		final Deque<Report> reports = _reports.get(clan);
		if (reports != null)
		{
			synchronized (reports)
			{
				reports.remove(report);
			}
		}
	}

	/** Самое важное из свежего: у клана может идти несколько войн, у каждой своё начало. */
	private Report best(int clan, long now)
	{
		return PhantomSortieModel.pick(reports(clan), report -> PhantomClanWars.getInstance().warStart(clan, report.enemyClan()), now);
	}

	// ---------- Ход ----------

	/** Раз в 10 с из {@link PhantomHunterClans#control}. */
	void control(long now)
	{
		if (!enabled())
		{
			for (Sortie sortie : new ArrayList<>(_sorties.values()))
			{
				finish(sortie, End.OFF);
			}
			_reports.clear();
			_start = 0;
			if (calls())
			{
				answers(now);
			}
			else
			{
				_calls.clear();
				_called.clear();
			}
			return;
		}
		if (_start == 0)
		{
			_start = now;
		}
		_reports.values().forEach(reports ->
		{
			synchronized (reports)
			{
				reports.removeIf(report -> (now - report.at()) > PhantomSortieModel.FRESH);
			}
		});
		for (Sortie sortie : new ArrayList<>(_sorties.values()))
		{
			step(sortie, now);
		}
		answers(now);
		if (!PhantomHuntersConfig.HUNTER_PARTIES || ((now - _start) < WARM_UP))
		{
			return;
		}
		for (int clanId : new ArrayList<>(_reports.keySet()))
		{
			if (_sorties.size() >= PhantomHuntersConfig.HUNTER_CLAN_SORTIES_MAX)
			{
				return;
			}
			final Clan clan = ClanTable.getInstance().getClan(clanId);
			// Клан живого игрока ведёт он сам: его пешки идут только по зову.
			if (_sorties.containsKey(clanId) || (now < _next.getOrDefault(clanId, 0L)) || !PhantomHunterClans.isHunterClan(clan))
			{
				continue;
			}
			final Report report = best(clanId, now);
			if (report == null)
			{
				continue;
			}
			// Враг пробегал мимо, погиб или ушёл в город: собирать отряд незачем, пусть ждут следующего сообщения.
			if (!stays(report))
			{
				forget(clanId, report);
				continue;
			}
			final int usual = PhantomClanTrialModel.style(clanId) == PhantomClanTrialModel.Style.WAR ? 100 : CHANCE;
			if ((Rnd.get(100) >= PhantomClanTemper.sortie(PhantomClanTemper.of(clan), report.purpose(), usual)) || !gather(clan, report, now))
			{
				_next.put(clanId, now + PASSED);
			}
		}
	}

	private void answers(long now)
	{
		for (Call call : new ArrayList<>(_calls.values()))
		{
			answer(call, now);
		}
		_called.entrySet().removeIf(entry -> gone(entry.getKey(), entry.getValue()));
	}

	private boolean gather(Clan clan, Report report, long now)
	{
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final HuntSpot spot = PhantomHunterManager.spotNamed(report.place(), report.x(), report.y());
		if (spot == null)
		{
			return false;
		}
		final List<Player> free = new ArrayList<>();
		for (Player mate : hunters(clan))
		{
			if (manager.sortieFree(mate, now) && !mate.isInParty())
			{
				free.add(mate);
			}
		}
		// Ведёт тот, кому противник по уровню: драку начинает он. С этим врагом он только что «разошёлся» — на месте отряд простоял бы зря.
		final Player enemy = World.getPlayer(report.enemy());
		final boolean pack = PhantomHuntersConfig.HUNTER_CLAN_WAR_PACKS;
		Player leader = null;
		for (Player mate : free)
		{
			if ((pack ? PhantomClanPack.leads(PhantomPartyRoster.kindOf(mate)) : !healer(mate)) && ((enemy == null) || (PhantomBrawl.getInstance().pairWait(mate, enemy, now) == 0)) && (Math.abs(mate.getLevel() - report.enemyLevel()) <= PhantomHuntersConfig.HUNTER_BRAWL_LEVEL_GAP) && manager.fits(mate, spot) && bearable(mate, spot) && ((leader == null) || (mate.getLevel() > leader.getLevel())))
			{
				leader = mate;
			}
		}
		if (leader == null)
		{
			LOGGER.info(getClass().getSimpleName() + ": clan " + clan.getName() + " has nobody to lead a sortie to " + spot.name + ".");
			return false;
		}
		final Player head = leader;
		free.remove(head);
		// Без денег на билет не полетит никто: гейткипер ждал бы всю пачку, и ведущий вместо вылазки уходил в город.
		free.removeIf(mate -> (Math.abs(mate.getLevel() - head.getLevel()) > SQUAD_LEVELS) || !bearable(mate, spot) || !PhantomFares.affords(mate, spot.entry));
		free.sort(Comparator.comparingInt((Player mate) -> healer(mate) ? 0 : 1).thenComparingInt(mate -> -mate.getLevel()));
		final boolean players = !PhantomHunterClans.isHunterClan(ClanTable.getInstance().getClan(report.enemyClan()));
		int size = Math.min(PhantomHuntersConfig.HUNTER_CLAN_SORTIE_SIZE, PhantomHuntersConfig.HUNTER_PARTY_MAX);
		if (players)
		{
			size = Math.min(size, PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS);
		}
		final List<String> names = new ArrayList<>(List.of(head.getName()));
		// Полная пачка по ролям. Не набрать — идут вдвоём-втроём, как раньше.
		if (pack && packUp(head, free, players ? PhantomClanPack.against(PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS, companions(enemy)) : FULL_PARTY, now))
		{
			for (Player mate : head.getParty().getMembers())
			{
				if (mate != head)
				{
					names.add(mate.getName() + " " + PhantomPartyRoster.kindOf(mate));
				}
			}
			free.clear();
		}
		boolean healed = false;
		for (Player mate : free)
		{
			if ((names.size() >= size) || (healed && healer(mate)))
			{
				continue;
			}
			if (PhantomHunterParty.getInstance().ask(head, mate, true, now) == null)
			{
				names.add(mate.getName());
				healed |= healer(mate);
			}
		}
		if (names.size() < 2)
		{
			LOGGER.info(getClass().getSimpleName() + ": " + head.getName() + " found nobody for a sortie of clan " + clan.getName() + ".");
			return false;
		}
		final Sortie sortie = new Sortie(report, head, manager.spotOf(head), spot, now);
		_sorties.put(clan.getId(), sortie);
		_next.put(clan.getId(), now + (PhantomHuntersConfig.HUNTER_CLAN_SORTIE_GAP * 60000L));
		if (sortie.home != spot)
		{
			manager.sendTo(head, spot);
		}
		LOGGER.info(getClass().getSimpleName() + ": clan " + clan.getName() + " starts a sortie (" + report.purpose() + ", " + report.from() + " reported " + report.enemy() + " " + ((now - report.at()) / 1000) + " s ago) to " + spot.name + ": " + String.join(", ", names) + ".");
		final String place = PhantomText.spotName(spot.name);
		say(head, null, "SORTIE_START", "ты собрал своих на вылазку: " + report.from() + " сообщил про " + report.enemy() + " на споте " + place + ". Скажи клану, куда идёте", PhantomSpeech.format(report.purpose() == Purpose.HELP ? "%s в беде, идём на %s" : report.purpose() == Purpose.REVENGE ? "за %s ответят. идём на %s" : "по словам %s, враги на %s. идём туда", report.from(), place));
		return true;
	}

	private static boolean bearable(Player mate, HuntSpot spot)
	{
		return spot.level <= (mate.getLevel() + OVER);
	}

	private static boolean packUp(Player head, List<Player> free, int size, long now)
	{
		final List<PhantomPackLeader.Candidate> candidates = new ArrayList<>();
		for (Player mate : free)
		{
			// На войну зовёт клан, а не бросок по дружбе: не идут только враг ведущего, уставший и едва из пати.
			if (PhantomHunterParty.getInstance().stateRefusal(head, mate, now) == null)
			{
				candidates.add(new PhantomPackLeader.Candidate(mate.getObjectId(), PhantomPartyRoster.kindOf(mate), PhantomHunterParty.getInstance().warmth(head, mate), -mate.getLevel()));
			}
		}
		final List<Integer> crew = PhantomClanPack.crew(PhantomPartyRoster.kindOf(head), candidates, Math.min(size, FULL_PARTY), PhantomSupport.townBuffer());
		if (crew.isEmpty() || !PhantomHunterParty.getInstance().pack(head, crew, now))
		{
			return false;
		}
		PhantomHunterParty.getInstance().war(head);
		return true;
	}

	/** Сколько живых бойцов в пати с этим врагом рядом с ним, он сам в том числе. */
	private static int companions(Player enemy)
	{
		final Party party = enemy == null ? null : enemy.getParty();
		return party == null ? 1 : (int) party.getMembers().stream().filter(mate -> !mate.isDead() && (mate.getInstanceId() == enemy.getInstanceId()) && (mate.calculateDistance2D(enemy) <= SIGHT)).count();
	}

	private void step(Sortie sortie, long now)
	{
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final Player leader = sortie.leader;
		final List<Player> squad = new ArrayList<>();
		boolean living = false;
		if (leader.isInParty())
		{
			for (Player member : leader.getParty().getMembers())
			{
				living |= PhantomClans.getInstance().living(member);
				if (!member.isDead())
				{
					squad.add(member);
				}
			}
		}
		final boolean alive = leader.isOnline() && !leader.isDead() && (leader.getClanId() == sortie.clan);
		final List<Player> enemies = alive ? enemies(leader, sortie.report.enemyClan()) : List.of();
		final Report fresher = fresher(sortie, now);
		final HuntSpot next = fresher == null ? null : PhantomHunterManager.spotNamed(fresher.place(), fresher.x(), fresher.y());
		final boolean fighting = alive && enemies.stream().anyMatch(enemy -> manager.fights(leader, enemy));
		final View view = new View(true, living, PhantomClanWars.getInstance().warStart(sortie.clan, sortie.report.enemyClan()) == sortie.report.war(), alive, PhantomHunterParty.getInstance().isLeader(leader) ? squad.size() : 0, !leader.isTeleporting() && (leader.calculateDistance2D(sortie.spot.entry) <= (sortie.spot.radius + 1000)), enemies.size(), PhantomSortieModel.strong(levels(squad), levels(enemies)), fighting, (next != null) && manager.fits(leader, next) && squad.stream().allMatch(mate -> bearable(mate, next)), sortie.moves, now - sortie.since);
		final Verdict verdict = PhantomSortieModel.review(sortie.step, view);
		// Мерить с порога города нельзя: на старте враг мог стоять у того же гейткипера.
		if (alive && (sortie.step != Step.GO))
		{
			sortie.nearest = Math.min(sortie.nearest, nearest(leader, sortie.report.enemyClan()));
		}
		if (verdict.end() != null)
		{
			finish(sortie, verdict.end());
			return;
		}
		if (verdict.move())
		{
			sortie.moves++;
			sortie.spot = next;
			sortie.lead = fresher;
			sortie.sweeps = 0;
			sortie.trail = null;
			sortie.seenAt = fresher.at();
			sortie.step = Step.GO;
			sortie.since = now;
			manager.sendTo(leader, next);
			LOGGER.info(getClass().getSimpleName() + ": the sortie of " + leader.getName() + " goes to " + next.name + " now: " + fresher.from() + " saw " + fresher.enemy() + " there.");
			return;
		}
		if (verdict.step() != sortie.step)
		{
			LOGGER.info(getClass().getSimpleName() + ": the sortie of " + leader.getName() + " at " + sortie.spot.name + ": " + sortie.step + " -> " + verdict.step() + ", enemies seen " + enemies.size() + ", " + whereabouts(sortie) + ".");
			sortie.step = verdict.step();
			sortie.since = now;
		}
		if ((sortie.step != Step.GO) && !fighting)
		{
			attack(sortie, enemies, now);
		}
		track(sortie, !enemies.isEmpty() || fighting, now);
	}

	/** На месте никого не видно: идут туда, где врага видит соклановец или где видели в последний раз, и обходят это место. */
	private static void track(Sortie sortie, boolean found, long now)
	{
		if ((sortie.step != Step.SEARCH) || found)
		{
			sortie.trail = null;
			return;
		}
		final Player seen = sighted(sortie);
		if (seen != null)
		{
			sortie.trail = new Location(seen.getX(), seen.getY(), seen.getZ());
			sortie.trailUntil = now + PhantomSortieModel.LEG;
			return;
		}
		if ((sortie.trail != null) && (now < sortie.trailUntil))
		{
			return;
		}
		int[] point = PhantomSortieModel.sweep(sortie.lead, sortie.sweeps++);
		while ((point != null) && (Math.hypot(point[0] - sortie.spot.entry.getX(), point[1] - sortie.spot.entry.getY()) > ROAM))
		{
			point = PhantomSortieModel.sweep(sortie.lead, sortie.sweeps++);
		}
		sortie.trail = point == null ? null : new Location(point[0], point[1], GeoEngine.getInstance().getHeight(point[0], point[1], point[2]));
		sortie.trailUntil = now + PhantomSortieModel.LEG;
	}

	/** Враг, которого сейчас видит кто-то из своих, не дальше перехода ногами от ведущего. */
	private static Player sighted(Sortie sortie)
	{
		final Clan clan = ClanTable.getInstance().getClan(sortie.clan);
		Player best = null;
		for (Player mate : clan == null ? List.<Player> of() : hunters(clan))
		{
			if ((mate.getInstanceId() != sortie.leader.getInstanceId()) || (mate.calculateDistance2D(sortie.leader) > (TRACK + SIGHT)))
			{
				continue;
			}
			for (Player enemy : enemies(mate, sortie.report.enemyClan()))
			{
				if ((enemy.calculateDistance2D(sortie.leader) <= TRACK) && (enemy.calculateDistance2D(sortie.spot.entry) <= ROAM) && ((best == null) || (enemy.calculateDistance2D(sortie.leader) < best.calculateDistance2D(sortie.leader))))
				{
					best = enemy;
				}
			}
		}
		return best;
	}

	/**
	 * Ведущий идёт по следу. Свой автобой не помеха, а вцепился моб — сперва моб. Сел отдохнуть или пачка отходит — ждут.
	 * @param danger его сейчас бьют
	 * @return ведёт вылазка, правила кача этого тика не трогают
	 */
	boolean scouts(Player player, boolean danger, long now)
	{
		if (_sorties.isEmpty())
		{
			return false;
		}
		final Sortie sortie = _sorties.get(player.getClanId());
		if (danger && (sortie != null) && (sortie.leader == player) && (sortie.step == Step.SEARCH))
		{
			fends(sortie, now);
		}
		if ((sortie == null) || (sortie.leader != player) || (sortie.trail == null) || danger || player.isCastingNow() || player.isTeleporting() || player.isSitting() //
			|| PhantomPartyRetreat.active(player) || PhantomPartyMind.holds(player, now))
		{
			return false;
		}
		if ((now >= sortie.trailUntil) || (player.calculateDistance2D(sortie.trail) <= 300))
		{
			// Здесь пусто: следующая точка сразу, иначе автобой успел бы завязнуть в мобах.
			sortie.trailUntil = 0;
			track(sortie, false, now);
		}
		final Location trail = sortie.trail;
		if (trail == null)
		{
			return false;
		}
		if (player.isAutoPlaying() || (player.getTarget() != null))
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(player);
			player.abortAttack();
			player.setTarget(null);
			player.getAI().setIntentionActive();
		}
		if (!player.isMoving() || (sortie.headed != trail))
		{
			sortie.headed = trail;
			PhantomHunterManager.runTo(player, trail);
		}
		return true;
	}

	/** Отбивается от мобов: поиск в это время стоит. Место, где отбиваются без конца, всё равно бросят. */
	private static void fends(Sortie sortie, long now)
	{
		final long spent = now - sortie.fendAt;
		sortie.fendAt = now;
		if ((spent > 0) && (spent <= 5000) && (sortie.fended < FENDED))
		{
			sortie.fended += spent;
			sortie.since += spent;
			sortie.trailUntil += spent;
		}
	}

	/** Где сейчас тот, о ком сообщили: для журнала. */
	private static String whereabouts(Sortie sortie)
	{
		final Player enemy = World.getPlayer(sortie.lead.enemy());
		final String state = (enemy == null) || !enemy.isOnline() ? "left the world" : enemy.isDead() ? "is dead" : enemy.isInsideZone(ZoneId.PEACE) ? "is in a town" : "is " + (int) enemy.calculateDistance2D(sortie.leader) + " away";
		return sortie.lead.enemy() + " " + state;
	}

	/** Насколько далеко ближайший враг, виден он или нет. */
	private static int nearest(Player leader, int enemyClan)
	{
		double best = Integer.MAX_VALUE;
		final Clan clan = ClanTable.getInstance().getClan(enemyClan);
		for (ClanMember member : clan == null ? List.<ClanMember> of() : clan.getMembers())
		{
			final Player enemy = member.getPlayer();
			if (open(enemy) && (enemy.getInstanceId() == leader.getInstanceId()))
			{
				best = Math.min(best, enemy.calculateDistance2D(leader));
			}
		}
		return (int) best;
	}

	private void attack(Sortie sortie, List<Player> enemies, long now)
	{
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		// За ведущим бьёт весь отряд: на живого идут, только если отряд не больше разрешённого (в его клане пешек набирали без этого предела). Лежачие не в счёт, а отставшие в счёт: они догонят посреди боя.
		final int squad = sortie.leader.isInParty() ? (int) sortie.leader.getParty().getMembers().stream().filter(mate -> !mate.isDead()).count() : 1;
		for (Player enemy : enemies)
		{
			// С ключом HunterClanWarPacks на пачку выходит пачка: предел — для одиночки.
			final int limit = PhantomHuntersConfig.HUNTER_CLAN_WAR_PACKS ? PhantomClanPack.against(PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS, companions(enemy)) : PhantomHuntersConfig.HUNTER_CLAN_WAR_PLAYER_ATTACKERS;
			final boolean living = PhantomHuntersConfig.HUNTER_CLAN_WARS_PLAYER && (squad <= limit);
			final Clan clan = enemy.getClan();
			// Живого не бьют толпой: считаются и те, кто уже дерётся с ним.
			if ((clan == null) || (PhantomClans.getInstance().living(enemy) && (!living || (manager.attackers(enemy) > 0))))
			{
				continue;
			}
			if (PhantomBrawl.getInstance().sortie(sortie.leader, enemy, clan.getName(), now))
			{
				return;
			}
		}
	}

	/** Враг замечен позже и не там, куда идут. */
	private Report fresher(Sortie sortie, long now)
	{
		Report best = null;
		for (Report report : reports(sortie.clan))
		{
			if ((report.enemyClan() == sortie.report.enemyClan()) && (report.at() > sortie.seenAt) && (PhantomHunterManager.spotNamed(report.place(), report.x(), report.y()) != sortie.spot) && PhantomSortieModel.usable(report, sortie.report.war(), now) && ((best == null) || (report.at() > best.at())) && stays(report))
			{
				best = report;
			}
		}
		return best;
	}

	private void finish(Sortie sortie, End end)
	{
		_sorties.remove(sortie.clan, sortie);
		PhantomHunterParty.getInstance().warOver(sortie.leader);
		// Повод отработан: по нему второй раз не идут.
		final Deque<Report> reports = _reports.get(sortie.clan);
		if (reports != null)
		{
			synchronized (reports)
			{
				reports.removeIf(report -> (report.enemyClan() == sortie.report.enemyClan()) && ((report.at() <= sortie.seenAt) || (end == End.TRUCE)));
			}
		}
		final Player leader = sortie.leader;
		LOGGER.info(getClass().getSimpleName() + ": the sortie of " + leader.getName() + " to " + sortie.spot.name + " is over: " + end + ", " + whereabouts(sortie) + ", nearest enemy " + (sortie.nearest == Integer.MAX_VALUE ? "not in the world" : sortie.nearest) + ", " + sortie.sweeps + " places searched, " + (sortie.fended / 1000) + " s on mobs.");
		if ((end == End.STRONG) || ((end == End.LEADER) && leader.isDead()))
		{
			// Не вышло силой — позовут на честный бой.
			PhantomClanDuels.getInstance().grievance(sortie.clan, sortie.report.enemyClan(), System.currentTimeMillis());
		}
		if ((end == End.LIVING) || (end == End.LEADER))
		{
			return;
		}
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		if ((end == End.TRUCE) || (end == End.STRONG) || (end == End.OFF))
		{
			manager.calm(leader);
		}
		if ((sortie.home != null) && (sortie.home != sortie.spot) && (manager.spotOf(leader) == sortie.spot) && manager.fits(leader, sortie.home))
		{
			manager.sendTo(leader, sortie.home);
		}
		// Девятерым на одном споте тесно: сделали дело — каждый к себе.
		if (PhantomHuntersConfig.HUNTER_CLAN_WAR_PACKS && leader.isInParty() && (leader.getParty().getMemberCount() > PhantomHuntersConfig.HUNTER_PARTY_MAX))
		{
			PhantomHunterParty.getInstance().part(leader, "вылазка кончилась", System.currentTimeMillis());
		}
		final String line = end == End.GONE ? "никого не нашли, расходимся" : end == End.STRONG ? "их больше, отходим" : end == End.TRUCE ? "перемирие, отбой" : end == End.OVER ? "всё, хватит с них. возвращаемся" : null;
		if (line != null)
		{
			say(leader, null, "SORTIE_END", "вылазка твоего клана кончилась: " + (end == End.GONE ? "врага на месте уже нет" : end == End.STRONG ? "врагов слишком много, вы отходите" : end == End.TRUCE ? "с тем кланом перемирие" : "подрались, пора назад") + ". Скажи своим коротко", line);
		}
	}

	// ---------- Живой ----------

	/**
	 * Живой член клана пишет в клан-чат (из {@link PhantomChat#onClanChat}).
	 * @return это зов на вылазку или отбой: обычный ответ не нужен
	 */
	boolean onClanCall(Player caller, Clan clan, String text)
	{
		if (!enabled() && !calls())
		{
			return false;
		}
		if (PhantomSortieModel.isStop(text))
		{
			return dismiss(caller);
		}
		final boolean raid = calls() && PhantomHunterManager.raidCall(text);
		if ((!raid && !PhantomSortieModel.isCall(text)) || hunters(clan).isEmpty())
		{
			return false;
		}
		final long now = System.currentTimeMillis();
		if (now < _nextCall.getOrDefault(caller.getObjectId(), 0L))
		{
			return false;
		}
		// Ответит control: собирать отряд можно только в потоке охотников.
		_calls.put(caller.getObjectId(), new Call(caller.getObjectId(), clan.getId(), now + CALL_WAIT, raid, false));
		return true;
	}

	private void answer(Call call, long now)
	{
		final Player caller = World.getPlayer(call.caller());
		final Clan clan = caller == null ? null : caller.getClan();
		if ((clan == null) || (clan.getId() != call.clan()))
		{
			_calls.remove(call.caller());
			return;
		}
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final Sortie sortie = _sorties.get(clan.getId());
		if ((sortie != null) && (manager.slots(caller) > 0) && (Math.abs(sortie.leader.getLevel() - caller.getLevel()) <= CALL_LEVELS))
		{
			// Отряд уже в поле — живой важнее: расходится и по одному вступает к нему.
			finish(sortie, End.LIVING);
			PhantomHunterParty.getInstance().yieldToClanInvite(sortie.leader, now);
			return;
		}
		final List<Player> online = hunters(clan);
		final List<Player> free = new ArrayList<>();
		for (Player mate : online)
		{
			if (manager.canAnswer(mate, caller) && (Math.abs(mate.getLevel() - caller.getLevel()) <= CALL_LEVELS))
			{
				free.add(mate);
			}
		}
		// Отзывают ровно столько, сколько придёт: лишний бросил бы свою пати зря.
		final int wanted = Math.min(PULL, Math.min(PhantomHuntersConfig.HUNTER_CLAN_SORTIE_SIZE - 1, manager.slots(caller)) - free.size());
		if ((free.size() < WANTED) && (wanted > 0) && calls() && !call.pulled() && pull(online, caller, wanted, free.stream().anyMatch(PhantomSorties::healer), now))
		{
			// Свободны станут своим тиком: ответят на следующем проходе.
			_calls.put(call.caller(), new Call(call.caller(), call.clan(), now + CALL_WAIT, call.raid(), true));
			return;
		}
		if (free.isEmpty() && (now < call.until()))
		{
			return;
		}
		_calls.remove(call.caller());
		if (online.isEmpty())
		{
			return;
		}
		free.sort(Comparator.comparingInt((Player mate) -> healer(mate) ? 0 : 1).thenComparingInt(mate -> Math.abs(mate.getLevel() - caller.getLevel())));
		final Set<String> came = ConcurrentHashMap.newKeySet();
		boolean healed = false;
		for (Player mate : free)
		{
			if ((came.size() < (PhantomHuntersConfig.HUNTER_CLAN_SORTIE_SIZE - 1)) && !(healed && healer(mate)) && manager.answerCall(mate, caller, now))
			{
				healed |= healer(mate);
				came.add(mate.getName());
				if (came.size() <= 2)
				{
					final String[] pool = call.raid() ? COMING_RAID : COMING;
					say(mate, caller, "SORTIE_COMING", caller.getName() + (call.raid() ? " собирает клан на РБ" : " зовёт клан на вылазку") + ", ты свободен и идёшь к нему. Ответь в клан-чат коротко", pool[Rnd.get(pool.length)]);
				}
			}
		}
		LOGGER.info(getClass().getSimpleName() + ": " + caller.getName() + " calls clan " + clan.getName() + (call.raid() ? " to a raid: " : " to a sortie: ") + (came.isEmpty() ? "nobody is free" : String.join(", ", came)) + ".");
		if (came.isEmpty())
		{
			final Player voice = online.get(0);
			final boolean level = online.stream().noneMatch(mate -> Math.abs(mate.getLevel() - caller.getLevel()) <= CALL_LEVELS);
			final boolean full = manager.slots(caller) == 0;
			say(voice, caller, "SORTIE_NOBODY", caller.getName() + (call.raid() ? " собирает клан на РБ, но " : " зовёт клан на вылазку, но ") + (full ? "в его пати нет места или ведёт её не он" : level ? "никого близкого ему уровня в игре нет" : "все заняты") + ". Скажи ему это в клан-чат", full ? "у тебя в пати места нет или лидер не ты" : level ? "наши все не твоего уровня, толку не будет" : "сейчас все заняты, попробуй чуть позже");
			return;
		}
		_nextCall.put(caller.getObjectId(), now + CALL_GAP);
		_called.put(caller.getObjectId(), came);
		final Report report = call.raid() ? null : best(clan.getId(), now);
		if (report != null)
		{
			final Player scout = World.getPlayer(came.iterator().next());
			if (scout != null)
			{
				final String place = PhantomText.spotName(report.place());
				say(scout, caller, "SORTIE_WHERE", report.from() + " недавно видел врага " + report.enemy() + ", место — " + place + ". Подскажи " + caller.getName() + ", куда идти", PhantomSpeech.format("%s видели на %s, можно туда", report.enemy(), place));
			}
		}
	}

	/**
	 * Все заняты — кто качается в пати пешек, бросает её ради живого соклана. Консту, рейд и чужого живого не бросают.
	 * @param healed лекарь уже есть: второго {@link #answer} не возьмёт, и отзывать его незачем
	 */
	private static boolean pull(List<Player> online, Player caller, int wanted, boolean healed, long now)
	{
		// Рядовые раньше ведущих: без ведущего расходится вся его пати.
		final List<Player> mates = new ArrayList<>(online);
		mates.sort(Comparator.comparing(mate -> PhantomHunterParty.getInstance().isLeader(mate)));
		int pulled = 0;
		boolean healer = healed;
		for (Player mate : mates)
		{
			if ((pulled < wanted) && !(healer && healer(mate)) && mate.isInParty() && (Math.abs(mate.getLevel() - caller.getLevel()) <= CALL_LEVELS) && PhantomHunterParty.getInstance().spare(mate) && !PhantomHunterManager.engaged(mate) && !PhantomRelations.getInstance().isEnemy(mate, caller))
			{
				PhantomHunterParty.getInstance().pull(mate, now);
				healer |= healer(mate);
				pulled++;
			}
		}
		return pulled > 0;
	}

	/** Ушедших забываем: позже живой мог взять ту же пешку в пати сам, и «отбой» её не касается. */
	private static boolean gone(int callerId, Set<String> called)
	{
		final Player caller = World.getPlayer(callerId);
		called.removeIf(name ->
		{
			final Player mate = World.getPlayer(name);
			return (caller == null) || (mate == null) || (!PhantomHunterManager.getInstance().coming(mate, caller) && (!caller.isInParty() || (mate.getParty() != caller.getParty())));
		});
		return called.isEmpty();
	}

	/** «Отбой»: уходят только те, кого он позвал, и только из его пати. */
	private boolean dismiss(Player caller)
	{
		final Set<String> called = _called.remove(caller.getObjectId());
		_calls.remove(caller.getObjectId());
		if (called == null)
		{
			return false;
		}
		int released = 0;
		for (String name : called)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
			if (template != null)
			{
				if (PhantomCompanionManager.getInstance().isOwner(caller, template))
				{
					PhantomCompanionManager.getInstance().release(template, false);
					released++;
				}
				else
				{
					PhantomHunterManager.getInstance().dismissCall(template, caller);
				}
			}
		}
		LOGGER.info(getClass().getSimpleName() + ": " + caller.getName() + " calls the sortie off, " + released + " of " + called.size() + " leave the party.");
		return true;
	}

	/**
	 * Спор за спот с живым, без войны ({@link PhantomSpotDispute}): до двух соклановцев приходят качаться на этот спот. Не нападают.
	 * @return кто пришёл первым или {@code null} — некому
	 */
	Player onDispute(Player hunter, Player living)
	{
		final long now = System.currentTimeMillis();
		final Clan clan = hunter.getClan();
		if (!enabled() || !PhantomHunterClans.isHunterClan(clan) || (clan == living.getClan()) || (now < _next.getOrDefault(clan.getId(), 0L)) || (_sorties.size() >= PhantomHuntersConfig.HUNTER_CLAN_SORTIES_MAX))
		{
			return null;
		}
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final HuntSpot spot = manager.spotOf(hunter);
		final List<Player> came = new ArrayList<>();
		for (Player mate : spot == null ? List.<Player> of() : hunters(clan))
		{
			if ((came.size() < DISPUTE_HELP) && (mate != hunter) && !mate.isInParty() && (Math.abs(mate.getLevel() - hunter.getLevel()) <= SQUAD_LEVELS) && (manager.spotOf(mate) != spot) && !PhantomRelations.getInstance().isFriend(mate, living) && manager.sortieFree(mate, now) && manager.fits(mate, spot))
			{
				manager.sendTo(mate, spot);
				came.add(mate);
			}
		}
		if (came.isEmpty())
		{
			return null;
		}
		_next.put(clan.getId(), now + (PhantomHuntersConfig.HUNTER_CLAN_SORTIE_GAP * 60000L));
		LOGGER.info(getClass().getSimpleName() + ": " + came.size() + " of clan " + clan.getName() + " come to " + spot.name + " for the dispute of " + hunter.getName() + " with " + living.getName() + ".");
		return came.get(0);
	}

	// ---------- Остальное ----------

	/** Ведёт вылазку: в город по мелочи не уходит (отряд бы разошёлся), а кого бить, решает вылазка. */
	boolean leads(Player hunter)
	{
		final Sortie sortie = _sorties.get(hunter.getClanId());
		return (sortie != null) && (sortie.leader == hunter);
	}

	/** Клан сейчас на вылазке. */
	boolean out(Clan clan)
	{
		return _sorties.containsKey(clan.getId());
	}

	/** Для {@code L2HubHunters.json}: вылазка, которую ведёт этот охотник. */
	void status(StringBuilder sb, Player hunter)
	{
		final Sortie sortie = _sorties.get(hunter.getClanId());
		if ((sortie != null) && (sortie.leader == hunter))
		{
			sb.append(',');
			FakePlayerBrain.field(sb, "sortie", sortie.report.purpose() + " " + sortie.step + ": " + sortie.report.enemy() + ", " + sortie.spot.name);
		}
	}

	private static List<Player> enemies(Player leader, int enemyClan)
	{
		final List<Player> enemies = new ArrayList<>();
		for (Player other : World.getVisibleObjectsInRange(leader, Player.class, SIGHT))
		{
			if ((other.getClanId() == enemyClan) && open(other) && (other.getInstanceId() == leader.getInstanceId()))
			{
				enemies.add(other);
			}
		}
		enemies.sort(Comparator.comparingDouble(leader::calculateDistance2D));
		return enemies;
	}

	private static List<Player> hunters(Clan clan)
	{
		final List<Player> hunters = new ArrayList<>();
		for (ClanMember member : clan.getMembers())
		{
			final Player player = member.getPlayer();
			if ((player != null) && player.isOnline() && !player.isDead() && PhantomRelations.isHunter(player) && !PhantomClans.getInstance().isTestPlayer(player))
			{
				hunters.add(player);
			}
		}
		return hunters;
	}

	private static Collection<Integer> levels(List<Player> players)
	{
		return players.stream().map(Player::getLevel).toList();
	}

	private static boolean healer(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && (template.getRole() == PhantomTemplate.Role.HEALER);
	}

	/**
	 * В клан-чат, и только если его читает живой.
	 * @param other о ком речь; {@code null} — говорит самому живому
	 */
	private static void say(Player hunter, Player other, String kind, String what, String fallback)
	{
		final Clan clan = hunter.getClan();
		if (clan == null)
		{
			return;
		}
		for (ClanMember member : clan.getMembers())
		{
			if (PhantomClans.getInstance().living(member.getPlayer()))
			{
				PhantomChat.getInstance().clanEvent(hunter, other == null ? member.getPlayer() : other, clan, kind, what, fallback, SAY_GAP);
				return;
			}
		}
	}

	static PhantomSorties getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomSorties INSTANCE = new PhantomSorties();
	}
}
