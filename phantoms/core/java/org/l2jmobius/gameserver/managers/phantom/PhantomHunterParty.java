// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompanionManager.Mode;

/**
 * L2Hub: пати охотников между собой по отношениям (патч 0036, docs/PHANTOMS.md, раздел 4.19).<br>
 * Решение автора: друзья собираются, остальные — бросок кости, враги — никогда.<br>
 * Охотник на каче раз в {@value #LOOK_GAP} мс смотрит, нет ли рядом (в {@value #RANGE}) свободного охотника близкого уровня (±{@value #LEVEL_GAP}).
 * Враг хоть с одной стороны — никогда; друг (благодарность от 3 и больше обиды) с любой стороны — шанс {@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE_FRIEND};
 * остальные (незнакомые и «сложные») — {@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE} × общительность. Бросок на пару — не чаще раза в {@value #PAIR_GAP} мс.<br>
 * Выпало — тот, кто смотрел, становится лидером и зовёт второго тем же механизмом, что живой игрок ({@link PhantomCompanionManager#onInvited}):
 * лидер качается дальше на своём споте родным AutoPlay, второй ходит с ним напарником — дамагер «кач тут» вокруг лидера, хилер и баффер «бей его цель» и лечат пати.
 * Пати до {@link PhantomHuntersConfig#HUNTER_PARTY_MAX} охотников; живёт {@link PhantomHuntersConfig#HUNTER_PARTY_MINUTES} минут, распускается раньше, если лидер ушёл с кача
 * (город, лавка, смерть, «лфм» живого игрока) или остался один. Отпущенные идут качаться ногами на ближайший спот, как после пати с живым.
 * «Качались вместе» засчитывается и между охотниками — так незнакомцы со временем становятся друзьями.<br>
 * Хилер нарасхват ({@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE_HEALER}, раздел 4.117): шанс выше, зовут его первым, пати он не ведёт, а один и без соседей сам вступает к свободному охотнику своего уровня, где бы тот ни качался.<br>
 * Саппорт (пп, свс, бд, шаман) там, где бесплатных бафов нет, нужен так же, как хилер; где есть — зовут его последним, и ходит он бойцом. Второго певца, танцора, шамана и профета в пати не берут ({@link PhantomRoles#seat}).
 */
public class PhantomHunterParty
{
	private static final Logger LOGGER = Logger.getLogger(PhantomHunterParty.class.getName());

	private static final long LOOK_GAP = 30000;
	private static final int RANGE = 1500;
	private static final int LEVEL_GAP = 5;
	/** Одна пара охотников бросает кость не чаще. */
	private static final long PAIR_GAP = 1200000;
	/** После пати охотник столько не собирает новую и не идёт в чужую. */
	private static final long REST_AFTER = 1200000;
	/** Хилер ({@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE_HEALER}) после пати отдыхает меньше: его ждут. */
	private static final long HEALER_REST_AFTER = 300000;
	/** Хилер ищет людей по всему миру не чаще. */
	private static final long HEALER_SEEK_GAP = 300000;
	/** Младше первой профессии через весь мир не идёт: из родной зоны рано. */
	private static final int HEALER_SEEK_LEVEL = 20;

	private static class Group
	{
		volatile long until;
		/** Вечер консты ({@link PhantomConsta}): чужих не зовёт, живёт до конца вечера. */
		final boolean consta;
		/** В пати живой, а ведёт пешка ({@link PhantomPartyLead}). */
		volatile boolean guest;
		/** Пачка патилидера ({@link PhantomPackLeader}): собрана по ролям, случайных не добирает. */
		volatile boolean pack;
		/** Поход уже засчитан вайпом ({@link PhantomPackFame}). */
		volatile boolean judged;
		/** Пачка вылазки ({@link PhantomSorties}): предела патилидеров не занимает. */
		volatile boolean war;
		final Set<Integer> members = ConcurrentHashMap.newKeySet();

		Group(long until, boolean consta)
		{
			this.until = until;
			this.consta = consta;
		}
	}

	/** Лидер (objectId) → его пати охотников. */
	private final Map<Integer, Group> _groups = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextLook = PhantomCooldowns.track(new ConcurrentHashMap<>());
	/** Охотник → не в пати до (отдых после пати). */
	private final Map<Integer, Long> _restUntil = PhantomCooldowns.track(new ConcurrentHashMap<>());
	/** Пара → не бросать до. */
	private final Map<Long, Long> _pairNext = PhantomCooldowns.track(new ConcurrentHashMap<>());
	/** Хилер → не искать людей по миру до. */
	private final Map<Integer, Long> _nextSeek = PhantomCooldowns.track(new ConcurrentHashMap<>());

	protected PhantomHunterParty()
	{
	}

	/**
	 * Каждый тик охотника (из начала {@link PhantomHunterManager#think}): лидер ушёл с кача, время вышло, остался один — распустить.
	 * @param leader охотник
	 * @param hunting он сейчас на каче (фаза HUNT)
	 * @param now текущее время
	 */
	public void check(Player leader, boolean hunting, long now)
	{
		final Group group = _groups.get(leader.getObjectId());
		if (group == null)
		{
			return;
		}

		// Кто вышел сам (умер и не дождался реса, позвал живой игрок) — из списка.
		group.members.removeIf(id ->
		{
			final Player member = World.getPlayer(id);
			return (member == null) || !member.isInParty() || (member.getParty() != leader.getParty());
		});

		// В консте бывают и живые: один на один с живым — тоже пати.
		final boolean alone = !leader.isInParty() || (group.consta || group.guest ? leader.getParty().getMemberCount() < 2 : group.members.isEmpty());
		final String reason = group.consta && !PhantomConsta.enabled() ? "консты выключены" : !group.consta && !group.guest && !PhantomHuntersConfig.HUNTER_PARTIES ? "пати пешек выключены" : leader.isDead() && !(group.guest && PhantomPartyLead.leads(leader)) ? "лидер погиб" : !hunting ? "лидер ушёл с кача" : alone ? "остался один" : now >= group.until ? "время вышло" : null;
		if (reason != null)
		{
			disband(leader, group, reason, now);
		}
	}

	/**
	 * Охотник на каче (фаза HUNT, из {@link PhantomHunterManager}): собрать пати или позвать ещё одного.
	 * @param hunter охотник
	 * @param template его шаблон
	 * @param now текущее время
	 * @return {@code true}, если хилер ушёл напарником в чужую пати и правилам на этом тике делать нечего
	 */
	public boolean tick(Player hunter, PhantomTemplate template, long now)
	{
		final int id = hunter.getObjectId();
		if (!PhantomHuntersConfig.HUNTER_PARTIES || (now < _nextLook.getOrDefault(id, 0L)))
		{
			return false;
		}
		_nextLook.put(id, now + LOOK_GAP + Rnd.get(10000));
		if (!hunter.isDead() && (now >= _restUntil.getOrDefault(id, 0L)) && (PhantomHunterManager.getInstance().mood(hunter) != PhantomMood.TIRED) && PhantomPackLeader.gather(hunter, now))
		{
			return false;
		}

		final Group group = _groups.get(id);
		if (hunter.isDead() || (now < _restUntil.getOrDefault(id, 0L)) || ((group == null) ? hunter.isInParty() || PhantomOlympiad.getInstance().isBusy(hunter) : !hasRoom(hunter)))
		{
			return false;
		}
		if (PhantomHunterManager.getInstance().mood(hunter) == PhantomMood.TIRED)
		{
			return false;
		}

		final boolean priority = PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER > 0;
		final boolean loneSupport = priority && (group == null) && support(hunter);

		// Хилер и нужный саппорт — первыми, пока своего нет; дальше соклановцы (раздел 4.50); баффер, без которого обойдутся, — последним.
		final List<Player> around = new ArrayList<>(World.getVisibleObjectsInRange(hunter, Player.class, RANGE));
		around.sort(Comparator.comparingInt(other -> (support(other) ? priority && !covered(hunter, other) ? 0 : 2 : PhantomRoles.buffSeat(other).isEmpty() ? 2 : 4) + (PhantomHunterClans.clanmates(hunter, other) ? 0 : 1)));
		for (Player other : around)
		{
			// Хилер один идёт и к лидеру пати с местом, где своего хилера нет; саппорт — так же.
			final boolean takesLeader = loneSupport && other.isInParty() && hasRoom(other) && !covered(other, hunter);
			if ((!PhantomRelations.isHunter(other) && !PhantomGuests.is(other)) || PhantomOutcast.child(other) || other.isDead() || other.isCursedWeaponEquipped() || (other.isInParty() && !takesLeader) || (loneSupport && support(other)) || (Math.abs(other.getLevel() - hunter.getLevel()) > LEVEL_GAP) || (now < _restUntil.getOrDefault(other.getObjectId(), 0L)) || !PhantomHunterManager.getInstance().isHunting(other) || PhantomEvents.getInstance().isBusy(other) || PhantomOlympiad.getInstance().isBusy(other) || (PhantomRaid.getInstance().raidOf(other) != null))
			{
				continue;
			}

			// Второй певец, танцор, шаман или профет пати ничего не даст.
			if (twins(hunter, other))
			{
				continue;
			}

			// Враг хоть с одной стороны — никогда.
			final PhantomRelations relations = PhantomRelations.getInstance();
			if (relations.isEnemy(hunter, other) || relations.isEnemy(other, hunter))
			{
				continue;
			}
			// Недавно не поделили добычу.
			if (PhantomQuarrels.getInstance().bars(hunter, other))
			{
				continue;
			}

			final long pair = pair(hunter, other);
			if (now < _pairNext.getOrDefault(pair, 0L))
			{
				continue;
			}
			_pairNext.put(pair, now + PAIR_GAP);

			final boolean friend = relations.isFriend(hunter, other) || relations.isFriend(other, hunter) || PhantomHunterClans.clanmates(hunter, other);
			final boolean deal = supportDeal(hunter, other);
			final double usual = friend ? PhantomHuntersConfig.HUNTER_PARTY_CHANCE_FRIEND : Math.min(100, PhantomHuntersConfig.HUNTER_PARTY_CHANCE * template.getSocial());
			final double chance = deal ? Math.max(usual, PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER) : usual;
			final boolean yes = Rnd.get(100.0) < chance;
			LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " -> " + other.getName() + " (" + (deal ? "саппорт" : friend ? "друг" : "бросок") + ", шанс " + String.format(Locale.ROOT, "%.0f", chance) + "%) — " + (yes ? "зовёт в пати." : "нет."));
			if (!yes)
			{
				return false;
			}

			// Хилер и саппорт пати не ведут: идут к тому, кого нашли, напарниками, лечат и бафают.
			if (loneSupport)
			{
				invite(other, hunter, _groups.get(other.getObjectId()), now);
				return hunter.isInParty();
			}
			invite(hunter, other, group, now);
			return false;
		}

		// Рядом звать некого: споты раздаются так, чтобы не толпились, и хилер сидел бы один.
		if (loneSupport && (hunter.getLevel() >= HEALER_SEEK_LEVEL) && (now >= _nextSeek.getOrDefault(id, 0L)))
		{
			_nextSeek.put(id, now + HEALER_SEEK_GAP);
			return seek(hunter, now);
		}
		return false;
	}

	/**
	 * Лидер выходит из мира сверх {@code HuntersMax} (раздел 4.120): пати распускается сразу, напарники не ждут ушедшего и идут дальше сами.
	 * @param leader охотник
	 * @param now текущее время
	 */
	void leaderLeaves(Player leader, long now)
	{
		final Group group = _groups.get(leader.getObjectId());
		if (group != null)
		{
			disband(leader, group, "лидер вышел из мира", now);
		}
	}

	/** Ведущего зовёт клан или пачка своё сделала: пати расходится, с живым он прощается. */
	void part(Player leader, String reason, long now)
	{
		final Group group = _groups.get(leader.getObjectId());
		if (group != null)
		{
			disband(leader, group, reason, now);
		}
	}

	/**
	 * @param player охотник
	 * @return он ведёт пати охотников
	 */
	public boolean isLeader(Player player)
	{
		return _groups.containsKey(player.getObjectId());
	}

	/**
	 * @param leader лидер пати охотников
	 * @return в его пати есть место ({@link PhantomHuntersConfig#HUNTER_PARTY_MAX})
	 */
	public boolean hasRoom(Player leader)
	{
		final Party party = leader.getParty();
		final Group group = _groups.get(leader.getObjectId());
		return (group != null) && !group.consta && !group.pack && (party != null) && party.isLeader(leader)
			&& (party.getMembers().stream().filter(member -> !PhantomSecondWindow.isWindow(member.getName())).count() < PhantomHuntersConfig.HUNTER_PARTY_MAX) && (PhantomCompat.availablePartySlots(leader) > 0);
	}

	/**
	 * Стратег позвал охотника по имени ({@code [[PARTY имя]]}, протокол v1): свободного — к себе, лидера пати охотников — просится к нему. Решает позванный по тем же правилам,
	 * что и бросок на каче ({@link #tick}): враг хоть с одной стороны — никогда, устал или только что из пати — нет, друг — {@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE_FRIEND},
	 * остальные — {@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE} × его общительность; одна пара — не чаще раза в {@value #PAIR_GAP} мс. Кто рядом и есть ли место, проверил менеджер.
	 * @param asker кто зовёт
	 * @param other кого
	 * @param force самопроверка MIND: согласиться без броска
	 * @param now текущее время
	 * @return {@code null} — в одной пати; иначе причина отказа по-русски
	 */
	public String ask(Player asker, Player other, boolean force, long now)
	{
		if (!PhantomHuntersConfig.HUNTER_PARTIES)
		{
			return "пати пешек выключены";
		}
		final PhantomTemplate otherTemplate = PhantomData.getInstance().getTemplate(other.getName());
		if (otherTemplate == null)
		{
			return "нет такого рядом";
		}

		final String state = stateRefusal(asker, other, now);
		if (state != null)
		{
			return state;
		}
		if (twins(asker, other))
		{
			return "отказал: такой саппорт в пати уже есть";
		}
		final PhantomRelations relations = PhantomRelations.getInstance();
		final long pair = pair(asker, other);
		if (!force && (now < _pairNext.getOrDefault(pair, 0L)))
		{
			return "отказал: уже звал его недавно";
		}
		_pairNext.put(pair, now + PAIR_GAP);

		final boolean friend = relations.isFriend(asker, other) || relations.isFriend(other, asker) || PhantomHunterClans.clanmates(asker, other);
		final boolean deal = !force && supportDeal(asker, other);
		final double usual = friend ? PhantomHuntersConfig.HUNTER_PARTY_CHANCE_FRIEND : Math.min(100, PhantomHuntersConfig.HUNTER_PARTY_CHANCE * otherTemplate.getSocial());
		final double chance = deal ? Math.max(usual, PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER) : usual;
		final boolean yes = force || (Rnd.get(100.0) < chance);
		final Group theirs = _groups.get(other.getObjectId());
		LOGGER.info(getClass().getSimpleName() + ": " + asker.getName() + " -> " + other.getName() + " по имени (" + (force ? "самопроверка" : deal ? "саппорт" : friend ? "друг" : "бросок") + ", шанс " + String.format(Locale.ROOT, "%.0f", chance) + "%) — " + (yes ? (theirs != null ? "просится к нему." : "зовёт к себе.") : "отказ."));
		if (!yes)
		{
			return "отказал";
		}

		if (theirs != null)
		{
			invite(other, asker, theirs, now);
		}
		else if (deal && support(asker) && !isLeader(asker))
		{
			invite(other, asker, null, now);
		}
		else
		{
			invite(asker, other, _groups.get(asker.getObjectId()), now);
		}
		return asker.isInParty() && (asker.getParty() == other.getParty()) ? null : "отказал";
	}

	/**
	 * Отказ {@link #ask} ещё до броска, по состоянию — его не обходит и самопроверка: враги, только что из пати, устал.
	 * @param asker кто зовёт
	 * @param other кого зовут
	 * @param now текущее время
	 * @return причина по-русски или {@code null} — решит бросок
	 */
	public String stateRefusal(Player asker, Player other, long now)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(asker, other) || relations.isEnemy(other, asker))
		{
			return "отказал: вы враги";
		}
		if (PhantomQuarrels.getInstance().bars(asker, other))
		{
			return "отказал: недавно не поделили добычу";
		}
		if (now < _restUntil.getOrDefault(other.getObjectId(), 0L))
		{
			return "отказал: только что из пати";
		}
		if (PhantomHunterManager.getInstance().mood(other) == PhantomMood.TIRED)
		{
			return "отказал: устал";
		}
		return null;
	}

	/**
	 * Хилер или нужный саппорт один, и рядом звать некого: идёт к свободному охотнику своего уровня или к лидеру пати, где такого нет, где бы тот ни качался. Сначала клан, потом друзья, потом ближние.
	 * Дальше {@code PHANTOM_CATCH_UP_RANGE} напарник телепортируется к лидеру сам.
	 * @param healer хилер или саппорт
	 * @param now текущее время
	 * @return вступил в пати
	 */
	private boolean seek(Player healer, long now)
	{
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final PhantomRelations relations = PhantomRelations.getInstance();
		final PhantomEvents events = PhantomEvents.getInstance();
		final PhantomRaid raids = PhantomRaid.getInstance();
		if (events.isBusy(healer) || PhantomOlympiad.getInstance().isBusy(healer) || (raids.raidOf(healer) != null))
		{
			return false;
		}

		Player best = null;
		double bestScore = Double.MAX_VALUE;
		for (Player other : World.getPlayers())
		{
			if ((other == healer) || (!PhantomRelations.isHunter(other) && !PhantomGuests.is(other)) || support(other) || PhantomManager.getInstance().isSecret(other) || other.isCursedWeaponEquipped() || (Math.abs(other.getLevel() - healer.getLevel()) > LEVEL_GAP) || !manager.isHunting(other) || events.isBusy(other) || PhantomOlympiad.getInstance().isBusy(other) || (raids.raidOf(other) != null) || (other.isInParty() && (!hasRoom(other) || covered(other, healer))) || PhantomCompat.atWar(healer.getClan(), other.getClan()) || (stateRefusal(healer, other, now) != null) || (now < _pairNext.getOrDefault(pair(healer, other), 0L)))
			{
				continue;
			}

			final int rank = PhantomHunterClans.clanmates(healer, other) ? 0 : relations.isFriend(healer, other) || relations.isFriend(other, healer) ? 1 : 2;
			final double score = (rank * 10000000.0) + healer.calculateDistance2D(other);
			if (score < bestScore)
			{
				best = other;
				bestScore = score;
			}
		}
		if (best == null)
		{
			return false;
		}

		_pairNext.put(pair(healer, best), now + PAIR_GAP);
		final boolean yes = Rnd.get(100.0) < PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER;
		LOGGER.info(getClass().getSimpleName() + ": " + healer.getName() + " -> " + best.getName() + " издалека (" + (int) healer.calculateDistance2D(best) + ", саппорт, шанс " + PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER + "%) — " + (yes ? "идёт к нему в пати." : "нет."));
		if (!yes)
		{
			return false;
		}
		invite(best, healer, _groups.get(best.getObjectId()), now);
		return healer.isInParty();
	}

	/**
	 * @param first один
	 * @param second другой
	 * @return один из них хилер или нужный саппорт, а в пати второго такого нет: собираются с шансом {@link PhantomHuntersConfig#HUNTER_PARTY_CHANCE_HEALER}
	 */
	private boolean supportDeal(Player first, Player second)
	{
		if (PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER <= 0)
		{
			return false;
		}
		return support(first) ? !covered(second, first) : support(second) && !covered(first, second);
	}

	/** Его ждут в любой пати: хилер всегда, баффер — когда бесплатных бафов в мире нет. */
	private static boolean support(Player player)
	{
		return isHealer(player) || (PhantomRoles.buffsNeeded() && !PhantomRoles.buffSeat(player).isEmpty());
	}

	/** Оба бафают одно и то же, или такой баффер уже ходит в пати одного из них. */
	private boolean twins(Player first, Player second)
	{
		return (!PhantomRoles.buffSeat(first).isEmpty() && covered(second, first)) || (!PhantomRoles.buffSeat(second).isEmpty() && covered(first, second));
	}

	/**
	 * @param leader охотник
	 * @param who хилер или баффер
	 * @return место саппорта ({@link PhantomRoles#seat}) занято: таким же — сам лидер или кто-то из его пати охотников
	 */
	private boolean covered(Player leader, Player who)
	{
		final String seat = PhantomRoles.seat(who);
		if (seat.equals(PhantomRoles.seat(leader)))
		{
			return true;
		}
		final Group group = _groups.get(leader.getObjectId());
		if (group != null)
		{
			for (int id : group.members)
			{
				final Player member = World.getPlayer(id);
				if ((member != null) && seat.equals(PhantomRoles.seat(member)))
				{
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isHealer(Player player)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		return (template != null) && (template.getRole() == PhantomTemplate.Role.HEALER);
	}

	private static long restAfter(Player player)
	{
		return (player != null) && (PhantomHuntersConfig.HUNTER_PARTY_CHANCE_HEALER > 0) && support(player) ? HEALER_REST_AFTER : REST_AFTER;
	}

	private void invite(Player leader, Player member, Group existing, long now)
	{
		if ((existing != null) && !hasRoom(leader))
		{
			return;
		}
		final int[] minutes = PhantomHuntersConfig.HUNTER_PARTY_MINUTES;
		final int lo = minutes.length > 0 ? minutes[0] : 20;
		final int hi = minutes.length > 1 ? Math.max(lo, minutes[1]) : lo;
		// После спора о добыче — вдвое короче.
		final int part = PhantomQuarrels.getInstance().byTurn(leader, member) ? 2 : 1;
		invite(leader, member, existing, now + ((Rnd.get(lo, hi) * 60000L) / part), false);
	}

	private void invite(Player leader, Player member, Group existing, long until, boolean consta)
	{
		final PhantomTemplate memberTemplate = PhantomData.getInstance().getTemplate(member.getName());
		if (memberTemplate == null)
		{
			return;
		}

		// После спора о добыче — только лут по кругу.
		final boolean turn = PhantomQuarrels.getInstance().byTurn(leader, member);
		PhantomCompanionManager.getInstance().onInvited(leader, member, turn ? PartyDistributionType.BY_TURN : PartyDistributionType.RANDOM);
		if (!member.isInParty() || (member.getParty() != leader.getParty()))
		{
			LOGGER.info(getClass().getSimpleName() + ": " + member.getName() + " не вступил в пати " + leader.getName() + ".");
			return;
		}

		// Хилер лечит; чистый баффер бафает, только если в городе нет баффера (с ним бафы на максимуме и так — качается рядом, раздел 4.36).
		final boolean support = (memberTemplate.getRole() == PhantomTemplate.Role.HEALER) || ((memberTemplate.getRole() == PhantomTemplate.Role.BUFFER) && !PhantomSupport.townBuffer());
		PhantomCompanionManager.getInstance().setMode(leader, memberTemplate, support ? Mode.ASSIST : Mode.HUNT);

		Group group = existing;
		if (group == null)
		{
			group = new Group(until, consta);
			_groups.put(leader.getObjectId(), group);
			PhantomHunterManager.getInstance().ledParty(leader);
		}
		group.members.add(member.getObjectId());
		LOGGER.info(getClass().getSimpleName() + ": " + leader.getName() + " собрал пати: " + names(leader, group) + " (" + (!support ? "качается рядом" : memberTemplate.getRole() == PhantomTemplate.Role.HEALER ? "хилит" : "бафает") + (turn ? ", лут по кругу: недавно не поделили добычу" : "") + ").");

		// Вслух (патч 0037): лидер зовёт словами, позванный отвечает — если рядом есть кому слышать.
		final PhantomTemplate leaderTemplate = PhantomData.getInstance().getTemplate(leader.getName());
		if ((leaderTemplate != null) && PhantomBanter.audience(leader))
		{
			PhantomChat.getInstance().banter(leader, member, leaderTemplate, "ты позвал " + PhantomHunterManager.describe(member) + " — такого же игрока, как ты, — к себе в пати качаться вместе на этом споте, и он вступил. Скажи ему это вслух, по-игровому");
		}
	}

	// ---------- Вечер консты ({@link PhantomConsta}) ----------

	/**
	 * Позвать в пати консты: до {@code until} и до полной пати, сколько бы ни стояло в {@link PhantomHuntersConfig#HUNTER_PARTY_MAX}. Кто в случайной пати пешек, сначала выходит из неё
	 * и встанет сюда следующим проходом. Дальние напарники телепортируются к лидеру сами.
	 * @return вступил
	 */
	boolean gather(Player leader, Player member, long until, long now)
	{
		if (spare(leader))
		{
			pull(leader, now);
		}
		final Group group = _groups.get(leader.getObjectId());
		if (((group == null) && leader.isInParty()) || ((group != null) && !group.consta) || (PhantomCompat.availablePartySlots(leader) == 0))
		{
			return false;
		}
		if (member.isInParty())
		{
			if (spare(member))
			{
				pull(member, now);
			}
			return false;
		}
		invite(leader, member, group, until, true);
		return member.isInParty() && (member.getParty() == leader.getParty());
	}

	/** Сколько ещё ходить пати этой ведущей пешки, мс; ведёт живой — сколько захочет. */
	long left(Player leader, long now)
	{
		final Group group = leader == null ? null : _groups.get(leader.getObjectId());
		return group == null ? Long.MAX_VALUE : Math.max(0, group.until - now);
	}

	/** Пачка в городе (раздел 4.242): срок похода стоит. Вечер консты — по часам, её не ждут. */
	void pause(Player leader, long passed)
	{
		final Group group = _groups.get(leader.getObjectId());
		if ((group != null) && !group.consta)
		{
			group.until += passed;
		}
	}

	/** Ведёт пати, которой в город ходить вместе. У вылазки клана свой порядок. */
	boolean staysTogether(Player leader)
	{
		final Group group = _groups.get(leader.getObjectId());
		return (group != null) && !group.war;
	}

	/** Сколько пачек патилидеров сейчас в мире. */
	int packs()
	{
		return (int) _groups.values().stream().filter(group -> group.pack && !group.war).count();
	}

	/** Пачка этого ведущего собрана на вылазку. */
	void war(Player leader)
	{
		final Group group = _groups.get(leader.getObjectId());
		if (group != null)
		{
			group.war = true;
		}
	}

	/** Вылазка кончилась: дальше это обычная пати пешек, и место в ней снова открыто. */
	void warOver(Player leader)
	{
		final Group group = _groups.get(leader.getObjectId());
		if ((group != null) && group.war)
		{
			group.war = false;
			group.pack = false;
		}
	}

	/** Согласится ли он пойти с этим патилидером: друг почти всегда, чужой — по общительности. Враг, уставший и только что из пати — нет. */
	boolean wouldJoin(Player leader, Player other, long now)
	{
		if ((stateRefusal(leader, other, now) != null) || other.isCursedWeaponEquipped() || PhantomThanatos.is(other))
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(other.getName());
		return (template != null) && (Rnd.get(100.0) < (warmth(leader, other) < 2 ? PhantomHuntersConfig.HUNTER_PARTY_CHANCE_FRIEND : Math.min(90, 2 * PhantomHuntersConfig.HUNTER_PARTY_CHANCE * template.getSocial())) * PhantomPackFame.pull(leader));
	}

	/** 0 — друг, 1 — соклан, 2 — остальные. */
	int warmth(Player leader, Player other)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		return relations.isFriend(leader, other) || relations.isFriend(other, leader) ? 0 : PhantomHunterClans.clanmates(leader, other) ? 1 : 2;
	}

	/** Патилидер зовёт свою пачку. @return вступил хоть кто-то, и пачка пошла */
	boolean pack(Player leader, List<Integer> crew, long now)
	{
		final int[] minutes = PhantomHuntersConfig.HUNTER_PARTY_MINUTES;
		final int hi = minutes.length > 1 ? Math.max(minutes[0], minutes[1]) : minutes.length > 0 ? minutes[0] : 40;
		final long until = now + (Rnd.get(hi / 2, hi) * 60000L);
		for (int id : crew)
		{
			final Player member = World.getPlayer(id);
			if ((member != null) && !member.isInParty())
			{
				invite(leader, member, _groups.get(leader.getObjectId()), until, false);
			}
		}
		final Group group = _groups.get(leader.getObjectId());
		if ((group == null) || !leader.isInParty())
		{
			return false;
		}
		// Позванные отказались: вдвоём это не пачка, на тяжёлое место с ней не ходят.
		if (leader.getParty().getMemberCount() < PhantomPackLeader.SMALLEST)
		{
			disband(leader, group, "пачка не собралась", now);
			return false;
		}
		group.pack = true;
		return true;
	}

	/** Живой вступил в пати к пешке, и ведёт она ({@link PhantomPartyLead}). Своих она зовёт дальше, как обычно. */
	void guest(Player leader, long now)
	{
		final int[] minutes = PhantomHuntersConfig.HUNTER_PARTY_MINUTES;
		final int hi = minutes.length > 1 ? Math.max(minutes[0], minutes[1]) : minutes.length > 0 ? minutes[0] : 40;
		final Group group = _groups.computeIfAbsent(leader.getObjectId(), id -> new Group(now + (hi * 60000L), false));
		group.guest = true;
		PhantomHunterManager.getInstance().ledParty(leader);
	}

	/** Ведущая пешка отдала управление живому: пати больше не её, но и не распущена. */
	void handedOver(Player leader)
	{
		_groups.remove(leader.getObjectId());
		PhantomPackLeader.forget(leader);
	}

	/** Живых в пати больше нет: дальше это обычная пати пешек. */
	void guestGone(Player leader)
	{
		final Group group = _groups.get(leader.getObjectId());
		if (group != null)
		{
			group.guest = false;
		}
	}

	/** Ведущий лёг, и его не подняли. */
	void fell(Player leader, long now)
	{
		final Group group = _groups.get(leader.getObjectId());
		if ((group != null) && group.pack)
		{
			fell(leader, group, now);
		}
	}

	/** Убил игрок — пачку никто не заводил на гибель. */
	private static void fell(Player leader, Group group, long now)
	{
		if (!group.judged && !PhantomHunterManager.getInstance().slainByPlayer(leader, now))
		{
			group.judged = true;
			PhantomPackFame.ended(leader, false);
		}
	}

	/** Пачка патилидера: из-за потерявшегося живого она не расходится. */
	boolean goesOn(Player leader)
	{
		final Group group = _groups.get(leader.getObjectId());
		return (group != null) && group.pack && PhantomPackCall.enabled();
	}

	/** Живой потерялся: ждали долго, дальше пешка идёт без него. */
	void lostGuest(Player leader, long now)
	{
		final Group group = _groups.get(leader.getObjectId());
		// Пачка патилидера из-за него не расходится: дальше идёт без него. Кто вступил позже, того ещё ждут.
		if (goesOn(leader))
		{
			for (Player member : List.copyOf(leader.getParty().getMembers()))
			{
				if (PhantomCompanionManager.living(member) && PhantomPartyLead.overdue(leader, member))
				{
					PhantomCompanionManager.whisper(leader, member, "не дождались тебя, идём дальше. увидишь наш крик — ставь +");
					member.leaveParty();
				}
			}
			group.guest = leader.isInParty() && leader.getParty().getMembers().stream().anyMatch(PhantomCompanionManager::living);
			return;
		}
		if (group != null)
		{
			disband(leader, group, "живой не вернулся", now);
		}
	}

	/**
	 * @return он ведёт пати консты
	 */
	boolean isConsta(Player player)
	{
		final Group group = _groups.get(player.getObjectId());
		return (group != null) && group.consta;
	}

	/**
	 * @return он в обычной пати пешек, без живых: своей консте такая уступает
	 */
	boolean spare(Player player)
	{
		if (!player.isInParty())
		{
			return false;
		}
		final Group group = _groups.get(player.getParty().getLeader().getObjectId());
		if ((group == null) || group.consta)
		{
			return false;
		}
		for (Player member : player.getParty().getMembers())
		{
			if (!PhantomManager.getInstance().isPhantom(member))
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * Вывести из пати пешек: лидера — вместе с пати, напарника — одного.
	 */
	void pull(Player player, long now)
	{
		final Group own = _groups.get(player.getObjectId());
		if (own != null)
		{
			disband(player, own, "собирается конста", now);
			return;
		}
		for (Group group : _groups.values())
		{
			group.members.remove(player.getObjectId());
		}
		_restUntil.put(player.getObjectId(), now + restAfter(player));
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		if (template != null)
		{
			PhantomCompanionManager.getInstance().release(template, true);
		}
	}

	/**
	 * Зовёт живой соклан ({@link PhantomClanInvite}): своя пати распускается, из чужой он выходит; отдых после пати — как обычно.
	 * @param player охотник
	 * @param now текущее время
	 */
	void yieldToClanInvite(Player player, long now)
	{
		final Group own = _groups.get(player.getObjectId());
		if (own != null)
		{
			disband(player, own, "позвал соклан", now);
		}
		for (Group group : _groups.values())
		{
			group.members.remove(player.getObjectId());
		}
		_restUntil.put(player.getObjectId(), now + restAfter(player));
	}

	private void disband(Player leader, Group group, String reason, long now)
	{
		_groups.remove(leader.getObjectId());
		_restUntil.put(leader.getObjectId(), now + restAfter(leader));
		PhantomPackLeader.forget(leader);
		// По имени патилидера (раздел 4.236) судят только о походе, который дошёл до конца или до его смерти: город и выход из мира ни о чём не говорят.
		if (group.pack && leader.isDead())
		{
			fell(leader, group, now);
		}
		else if (group.pack && "время вышло".equals(reason))
		{
			PhantomPackFame.ended(leader, true);
		}
		if (group.guest)
		{
			PhantomPartyLead.farewell(leader, reason);
		}

		// Расстались по-хорошему (время вышло) — лидер прощается вслух, если рядом есть кому слышать (патч 0037).
		final Player first = group.members.isEmpty() ? null : World.getPlayer(group.members.iterator().next());
		if ((first != null) && "время вышло".equals(reason) && !leader.isDead() && PhantomBanter.audience(leader))
		{
			PhantomChat.getInstance().hunterEvent(leader, first, "PARTY_END", "вы с " + first.getName() + " покачались в пати, и пора расходиться — каждый дальше сам. Скажи ему пару слов на прощание", "ладно, бывай, хорошо покачались)", 600000);
		}

		final List<String> names = new ArrayList<>();
		for (int id : group.members)
		{
			final Player member = World.getPlayer(id);
			final PhantomTemplate template = member != null ? PhantomData.getInstance().getTemplate(member.getName()) : null;
			if (template != null)
			{
				PhantomCompanionManager.getInstance().release(template, true);
				names.add(member.getName());
			}
			_restUntil.put(id, now + restAfter(member));
		}
		if (leader.isInParty())
		{
			// Уходит лидер — сервер распускает всю пати: живых в ней больше одного, пусть остаются вместе.
			PhantomPartyLead.leaveTo(leader);
			leader.leaveParty();
		}
		LOGGER.info(getClass().getSimpleName() + ": пати " + leader.getName() + (names.isEmpty() ? "" : " с " + String.join(", ", names)) + " распущена: " + reason + ".");
	}

	private static String names(Player leader, Group group)
	{
		final List<String> names = new ArrayList<>();
		names.add(leader.getName());
		for (int id : group.members)
		{
			final Player member = World.getPlayer(id);
			if (member != null)
			{
				names.add(member.getName());
			}
		}
		return String.join(", ", names);
	}

	private static long pair(Player a, Player b)
	{
		final long low = Math.min(a.getObjectId(), b.getObjectId());
		final long high = Math.max(a.getObjectId(), b.getObjectId());
		return (low << 32) | (high & 0xffffffffL);
	}

	public static PhantomHunterParty getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomHunterParty INSTANCE = new PhantomHunterParty();
	}
}
