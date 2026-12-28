// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.VillageMaster;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.clan.ClanAccess;
import org.l2jmobius.gameserver.entity.clan.ClanMember;
import org.l2jmobius.gameserver.entity.clan.ClanPrivileges;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.ItemContainer;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.SiegeManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.Heir;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.HeirStep;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.Look;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.Merge;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.MergeStep;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanFateModel.Side;
import org.l2jmobius.gameserver.mechanics.siege.Castle;

/**
 * Судьба клана пешек (раздел 4.234). Всё идёт по правилам живых, через мастера кланов Mobius ({@link VillageMaster}): его проверки и сроки действуют сами.
 * <ul>
 * <li>Преемник ({@code HunterClanHeir}): глава, который уходит надолго или насовсем, подаёт прошение о передаче клана; вступает оно в силу в ближайшую профилактику, вернулся раньше — отзывает.
 * Пока главы нет, людей принимает зам: право на это ему дал глава.</li>
 * <li>Слияние ({@code HunterClanMerge}): угасающий клан уговаривается с другим. Люди выходят сами и сутки ждут штраф, казна и склад переходят из рук в руки, глава распускает клан, и неделю
 * спустя тоже вступает в новый.</li>
 * </ul>
 * Клан, где есть живой, хоть и вне игры, не сливается и не распускается: появился он посреди слияния — роспуск отменяется.<br>
 * Уговор ложится в базу раньше, чем из клана выйдет первый человек: иначе после падения сервера роспуск шёл бы без присмотра.
 */
final class PhantomClanFate
{
	private static final Logger LOGGER = Logger.getLogger(PhantomClanFate.class.getName());

	private static final long GAP = 60000;
	/** Новое слияние во всём мире — не чаще. */
	private static final long MERGE_GAP = 6 * 3600000L;
	/** Разом сливается не больше одного клана из стольких. */
	private static final int MERGES_PER = 10;
	/** За проход выходит и вступает не больше стольких: уходят пачками, а не строем. */
	private static final int BATCH = 3;
	/** Последняя сессия перед перерывом: глава уже знает, что пропадёт. */
	private static final long LAST_SESSION = 18 * 3600000L;
	private static final long PROMISE_KEPT = 21 * PhantomClanFateModel.DAY;
	/** Ранг зама. */
	private static final int DEPUTY_RANK = 2;

	/** Прошение нашего главы: «кому;когда». */
	private static final String HEIR_VARIABLE = "L2HubClanHeir_";
	private static final String MERGES_VARIABLE = "L2HubClanMerges";
	private static final String MERGE_AT_VARIABLE = "L2HubClanMergeAt";
	/** С какого времени клан мал. */
	private static final String FADING_VARIABLE = "L2HubClanFading_";
	/** У пешки: «клан;до какого времени ждём». */
	static final String PROMISE_VARIABLE = "L2HubClanPromise";

	/** Кланы, которые расходятся: их не трогают ни набор, ни войны, ни осады. */
	private final Set<Integer> _closing = ConcurrentHashMap.newKeySet();
	/** Клан → сколько людей обещали в него прийти и ещё не пришли. */
	private volatile Map<Integer, Integer> _expected = Map.of();
	private final AtomicBoolean _busy = new AtomicBoolean();
	private volatile long _next;
	private boolean _loaded;

	private PhantomClanFate()
	{
	}

	static boolean heirs()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_HEIR;
	}

	static boolean merges()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_MERGE;
	}

	/** @return клан расходится: ни новичков, ни войн, ни осад */
	static boolean closing(Clan clan)
	{
		return (clan != null) && getInstance()._closing.contains(clan.getId());
	}

	/** @return куда нести вещи этого клана: со склада расходящегося они ушли бы вместе с ним, поэтому — сразу во второй клан */
	static Clan home(Clan clan)
	{
		if (closing(clan))
		{
			for (Merge merge : load())
			{
				final Clan into = merge.from() == clan.getId() ? ClanTable.getInstance().getClan(merge.into()) : null;
				if (into != null)
				{
					return into;
				}
			}
		}
		return clan;
	}

	/** @return сколько мест в клане ждёт обещавших прийти */
	static int expected(Clan clan)
	{
		return merges() ? getInstance()._expected.getOrDefault(clan.getId(), 0) : 0;
	}

	/** @return пешка обещала прийти в другой клан и ждёт, пока пройдёт штраф */
	static boolean promised(Player hunter)
	{
		return merges() && !hunter.getVariables().getString(PROMISE_VARIABLE, "").isEmpty();
	}

	/** Обещание прийти в этот клан, когда пройдёт штраф за выход. */
	static void promise(Player hunter, Clan into, long now)
	{
		hunter.getVariables().set(PROMISE_VARIABLE, into.getId() + ";" + (now + PROMISE_KEPT));
	}

	// ---------- Ход ----------

	/** Раз в 10 с из {@link PhantomHunterClans#control}. Дела кланов пишут в базу, поэтому идут вне общего тика, по одному проходу за раз. */
	void control(List<Player> hunters, long now)
	{
		if (!_loaded)
		{
			_loaded = true;
			load().forEach(merge -> _closing.add(merge.from()));
		}
		if ((now < _next) || !PhantomHuntersConfig.HUNTERS_SELF_TEST.isEmpty())
		{
			return;
		}
		_next = now + GAP;
		if ((!heirs() && !merges() && _closing.isEmpty()) || !_busy.compareAndSet(false, true))
		{
			return;
		}
		final List<Player> online = new ArrayList<>(hunters);
		ThreadPool.execute(() ->
		{
			try
			{
				pass(online, now);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + e.getMessage(), e);
			}
			finally
			{
				_busy.set(false);
			}
		});
	}

	private void pass(List<Player> hunters, long now)
	{
		if (heirs())
		{
			for (Clan clan : clans())
			{
				if (!closing(clan))
				{
					heir(clan, now);
					deputies(clan);
				}
			}
		}
		final List<Merge> merges = load();
		for (Merge merge : List.copyOf(merges))
		{
			if (step(merge, now))
			{
				merges.remove(merge);
				save(merges);
			}
		}
		if (merges())
		{
			promises(hunters, now);
			agree(merges, now);
		}
	}

	private static List<Clan> clans()
	{
		final int test = PhantomHunterClans.getInstance().testClanId();
		final List<Clan> clans = new ArrayList<>();
		for (Clan clan : ClanTable.getInstance().getClans())
		{
			if (PhantomHunterClans.isHunterClan(clan) && (clan.getId() != test))
			{
				clans.add(clan);
			}
		}
		return clans;
	}

	private static Player leader(Clan clan)
	{
		final ClanMember head = clan.getLeader();
		final Player leader = head == null ? null : head.getPlayer();
		return (leader != null) && leader.isOnline() && PhantomHunterClans.isHunter(leader) ? leader : null;
	}

	/** Пешки клана в игре, кроме главы и новичков академии. */
	private static List<Player> mates(Clan clan)
	{
		final List<Player> mates = new ArrayList<>();
		for (ClanMember member : clan.getMembers())
		{
			final Player player = member.getPlayer();
			if ((player != null) && player.isOnline() && (member.getObjectId() != clan.getLeaderId()) && (member.getPledgeType() != Clan.SUBUNIT_ACADEMY) && PhantomHunterClans.isHunter(player))
			{
				mates.add(player);
			}
		}
		return mates;
	}

	/** Стоит в городе без дела: до мастера кланов рукой подать. */
	private static boolean inTown(Player player)
	{
		return player.isInsideZone(ZoneId.PEACE) && !player.isDead() && !player.isInCombat() && !player.isTeleporting() && !player.isInOlympiadMode() && !player.isOnEvent();
	}

	/** Просьба мастеру кланов, как нажатием в его окне: права, проверки и сроки — его. */
	static boolean ask(Player leader, String command)
	{
		VillageMaster master = null;
		double best = Double.MAX_VALUE;
		for (WorldObject object : World.getVisibleObjects())
		{
			if ((object instanceof VillageMaster other) && (other.getInstanceId() == leader.getInstanceId()) && (leader.calculateDistance2D(other) < best))
			{
				best = leader.calculateDistance2D(other);
				master = other;
			}
		}
		if (master == null)
		{
			return false;
		}
		master.onBypassFeedback(leader, command);
		return true;
	}

	// ---------- Преемник ----------

	private void heir(Clan clan, long now)
	{
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		final String key = HEIR_VARIABLE + clan.getId();
		final String[] saved = variables.getString(key, "").split(";");
		final int ours = saved.length == 2 ? Integer.parseInt(saved[0]) : 0;
		final long filed = saved.length == 2 ? Long.parseLong(saved[1]) : 0;
		final int pending = clan.getNewLeaderId();
		if ((ours != 0) && (pending != ours))
		{
			// Mobius уже сменил главу или прошение отозвали.
			variables.remove(key);
		}

		final String name = clan.getLeaderName();
		final boolean parted = parted(clan, now);
		if (!parted && (pending == 0))
		{
			return;
		}
		final Player leader = leader(clan);
		final Player heir = parted ? successor(clan, now) : null;
		switch (PhantomClanFateModel.heir(new Heir(parted, pending, ours, filed, leader != null, heir != null), now, java.time.ZoneId.systemDefault()))
		{
			case FILE ->
			{
				if (leader == null)
				{
					// Уже пропал: заходит на минуту, только чтобы подать прошение. Срок тот же.
					clan.setNewLeaderId(heir.getObjectId(), true);
				}
				else if (inTown(leader))
				{
					ask(leader, "change_clan_leader " + heir.getName());
				}
				if (clan.getLeaderId() == heir.getObjectId())
				{
					// На этом сервере передача мгновенная (AltClanLeaderInstantActivation).
					LOGGER.info(getClass().getSimpleName() + ": " + name + " hands clan " + clan.getName() + " over to " + heir.getName() + " at once.");
				}
				else if (clan.getNewLeaderId() == heir.getObjectId())
				{
					variables.set(key, heir.getObjectId() + ";" + now);
					LOGGER.info(getClass().getSimpleName() + ": " + name + " leaves for long and files clan " + clan.getName() + " over to " + heir.getName() + ", at the next maintenance.");
				}
				else
				{
					return;
				}
				PhantomNews.post("clan", PhantomSpeech.format("%s уходит надолго и передаёт клан «%s»: следующий глава — %s", name, clan.getName(), heir.getName()), name, leader);
				say(clan, heir, "глава твоего клана «" + clan.getName() + "», " + name + ", уходит надолго и передаёт клан тебе: с ближайшей профилактики главный — ты. Скажи своим коротко", PhantomSpeech.format("%s уходит надолго, клан теперь на мне. ничего не меняем, качаемся", name));
			}
			case CANCEL ->
			{
				clan.setNewLeaderId(0, true);
				variables.remove(key);
				LOGGER.info(getClass().getSimpleName() + ": " + name + " is back and keeps clan " + clan.getName() + ".");
			}
			case APPLY ->
			{
				final ClanMember member = clan.getClanMember(ours);
				variables.remove(key);
				if (member == null)
				{
					clan.setNewLeaderId(0, true);
					return;
				}
				clan.setNewLeader(member);
				LOGGER.info(getClass().getSimpleName() + ": the maintenance has passed while the server was off: " + member.getName() + " leads clan " + clan.getName() + " after " + name + ".");
			}
			default ->
			{
			}
		}
	}

	/** Глава ушёл или вот-вот уйдёт: надолго или насовсем. */
	private static boolean parted(Clan clan, long now)
	{
		final String name = clan.getLeaderName();
		final long left = PhantomAbsence.enabled() ? Math.max(PhantomAbsence.daysLeft(name, now), PhantomAbsence.daysLeft(name, now + LAST_SESSION)) : 0;
		return PhantomClanFateModel.parted(PhantomLifecycle.getInstance().retired(name), left);
	}

	/** Кому передать: в игре, никуда не собирается, старший по уровню, при равных — кто больше похож на вожака. Живому клан пешек не передают: его об этом никто не спрашивал. */
	private static Player successor(Clan clan, long now)
	{
		return mates(clan).stream().filter(mate -> !PhantomLifecycle.getInstance().retired(mate.getName()) && (!PhantomAbsence.enabled() || (PhantomAbsence.daysLeft(mate.getName(), now + LAST_SESSION) == 0)))
			.max(Comparator.comparingInt(Player::getLevel).thenComparingDouble(mate -> PhantomHunterClans.getInstance().traits(mate).leadership())).orElse(null);
	}

	/** Глава в игре раздаёт замам старший ранг с правом приёма. Ранг живого не трогает. */
	private static void deputies(Clan clan)
	{
		if ((leader(clan) == null) || (clan.getMembersCount() < PhantomClanPower.DEPUTY_MEMBERS))
		{
			return;
		}
		final List<Player> mates = mates(clan);
		if (mates.stream().filter(PhantomClanFate::recruits).count() >= PhantomClanPower.DEPUTIES)
		{
			return;
		}
		final Player deputy = mates.stream().filter(mate -> !recruits(mate)).max(Comparator.comparingInt(Player::getLevel).thenComparingInt(Player::getObjectId)).orElse(null);
		if (deputy == null)
		{
			return;
		}
		if ((clan.getRankPrivs(DEPUTY_RANK).getMask() & ClanAccess.INVITE_MEMBER.getMask()) == 0)
		{
			if (clan.getRankPrivs(DEPUTY_RANK).getMask() != 0)
			{
				// Ранг настроили по-своему: не перекраиваем.
				return;
			}
			clan.setRankPrivs(DEPUTY_RANK, PhantomClanPower.RANKS_OFFICER);
			// Mobius раздаёт маску ранга всем его людям, и главе с тем же рангом тоже: главе — снова все права.
			leader(clan).getClanPrivileges().enableAll();
		}
		clan.getClanMember(deputy.getObjectId()).setPowerGrade(DEPUTY_RANK);
		deputy.setClanPrivileges(new ClanPrivileges(clan.getRankPrivs(DEPUTY_RANK).getMask()));
		PhantomCompat.store(deputy);
		LOGGER.info(PhantomClanFate.class.getSimpleName() + ": " + deputy.getName() + " is a deputy in clan " + clan.getName() + " now.");
	}

	private static boolean recruits(Player player)
	{
		return (player.getPowerGrade() <= PhantomClanPower.OFFICER_RANKS) && player.hasAccess(ClanAccess.INVITE_MEMBER);
	}

	/** @return зам в игре, который принимает людей без главы, или {@code null} */
	static Player acting(Clan clan)
	{
		return !heirs() ? null : mates(clan).stream().filter(mate -> !mate.isDead() && recruits(mate)).max(Comparator.comparingInt(Player::getLevel)).orElse(null);
	}

	/** Принимает людей глава, а без него — зам. */
	static boolean mayRecruit(Player player)
	{
		return player.isClanLeader() || (heirs() && recruits(player));
	}

	// ---------- Слияние ----------

	private static List<Merge> load()
	{
		return PhantomClanFateModel.decode(GlobalVariablesManager.getInstance().getString(MERGES_VARIABLE, ""));
	}

	/** @return уговоры легли в базу: сам Mobius пишет переменные мира раз в полчаса, и падение сервера их бы съело */
	private static boolean save(List<Merge> merges)
	{
		if (merges.isEmpty())
		{
			GlobalVariablesManager.getInstance().remove(MERGES_VARIABLE);
		}
		else
		{
			GlobalVariablesManager.getInstance().set(MERGES_VARIABLE, PhantomClanFateModel.encode(merges));
		}
		return PhantomGlobals.save(MERGES_VARIABLE);
	}

	/** Отмечает угасающие кланы и, если пора, сводит двоих. */
	private void agree(List<Merge> merges, long now)
	{
		final GlobalVariablesManager variables = GlobalVariablesManager.getInstance();
		final List<Clan> clans = clans();
		final List<Clan> fading = new ArrayList<>();
		for (Clan clan : clans)
		{
			final String key = FADING_VARIABLE + clan.getId();
			if (!PhantomClanFateModel.small(clan.getMembersCount(), PhantomHunterClans.getInstance().appetite(clan)))
			{
				if (variables.hasVariable(key))
				{
					variables.remove(key);
				}
			}
			else if (!variables.hasVariable(key))
			{
				variables.set(key, now);
			}
			else if ((now - variables.getLong(key, now)) >= PhantomClanFateModel.FADING)
			{
				fading.add(clan);
			}
		}
		if (fading.isEmpty() || (merges.size() >= Math.max(1, clans.size() / MERGES_PER)) || (now < (variables.getLong(MERGE_AT_VARIABLE, 0) + MERGE_GAP)))
		{
			return;
		}
		Collections.shuffle(fading);
		for (Clan from : fading)
		{
			// К нему уже идут люди: разойдись он сам, они остались бы без клана.
			if (awaited(merges, from))
			{
				continue;
			}
			Clan best = null;
			for (Clan into : clans)
			{
				if ((into != from) && !awaited(merges, into) && PhantomClanFateModel.fits(side(from, now), side(into, now), enemies(from, into), from.isAtWarWith(into.getId()) || into.isAtWarWith(from.getId())) && ((best == null) || (warmth(from, into) > warmth(from, best))))
				{
					best = into;
				}
			}
			if (best != null)
			{
				final Merge merge = new Merge(from.getId(), best.getId(), now);
				merges.add(merge);
				if (!save(merges))
				{
					// База не записала — уговора нет, никто никуда не идёт.
					merges.remove(merge);
					save(merges);
					return;
				}
				variables.set(MERGE_AT_VARIABLE, now);
				_closing.add(from.getId());
				LOGGER.info(getClass().getSimpleName() + ": clan " + from.getName() + " (" + from.getMembersCount() + ") agrees to merge into " + best.getName() + " (" + best.getMembersCount() + ").");
				PhantomNews.post("clan", PhantomSpeech.format("Кланы «%s» и «%s» договорились: люди первого переходят во второй", from.getName(), best.getName()), from.getLeaderName(), leader(from));
				PhantomChat.getInstance().hunterShout(leader(from), PhantomSpeech.format("мы с %s объединяемся, дальше играем под их флагом. спасибо всем", best.getName()));
				return;
			}
		}
	}

	private static boolean awaited(List<Merge> merges, Clan clan)
	{
		return merges.stream().anyMatch(merge -> merge.into() == clan.getId());
	}

	private static Side side(Clan clan, long now)
	{
		final long since = GlobalVariablesManager.getInstance().getLong(FADING_VARIABLE + clan.getId(), now);
		return new Side(clan.getMembersCount(), clan.getMaxNrOfMembers(0), PhantomHunterClans.getInstance().appetite(clan), clan.getLevel(), PhantomClanTrialModel.style(clan.getId()), PhantomClanPower.hasLiving(clan), bound(clan), closing(clan) || (clan.getDissolvingExpiryTime() != 0), (leader(clan) != null) && !parted(clan, now), now - since);
	}

	/** Что не даст распустить клан у мастера: союз, война, замок, форт, холл, запись на осаду. Ставка на холл сгорела бы вместе с кланом. */
	private static boolean bound(Clan clan)
	{
		return (clan.getAllyId() != 0) || clan.isAtWar() || holds(clan);
	}

	/** За кланом замок, форт, холл, ставка на холл или запись на осаду. Такой клан не распускаем никаким путём: владение осталось бы за кланом, которого нет, а ставка сгорела бы вместе со складом. */
	static boolean holds(Clan clan)
	{
		if ((clan.getCastleId() != 0) || (clan.getHideoutId() != 0) || (clan.getAuctionBiddedAt() != 0) || PhantomFort.getInstance().holds(clan))
		{
			return true;
		}
		for (Castle castle : CastleManager.getInstance().getCastles())
		{
			if (SiegeManager.getInstance().checkIsRegistered(clan, castle.getResidenceId()))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean enemies(Clan from, Clan into)
	{
		final Player a = leader(from);
		final Player b = leader(into);
		return (a != null) && (b != null) && (PhantomRelations.getInstance().isEnemy(a, b) || PhantomRelations.getInstance().isEnemy(b, a));
	}

	/** К друзьям идут охотнее, потом к таким же по нраву. */
	private static int warmth(Clan from, Clan into)
	{
		final Player a = leader(from);
		final Player b = leader(into);
		final boolean friends = (a != null) && (b != null) && (PhantomRelations.getInstance().isFriend(a, b) || PhantomRelations.getInstance().isFriend(b, a));
		return (friends ? 1000 : 0) + (PhantomClanTrialModel.style(from.getId()) == PhantomClanTrialModel.style(into.getId()) ? 100 : 0) + into.getMembersCount();
	}

	/** @return со слиянием покончено */
	boolean step(Merge merge, long now)
	{
		final Clan from = ClanTable.getInstance().getClan(merge.from());
		final Clan into = ClanTable.getInstance().getClan(merge.into());
		final boolean good = merges() && (from != null) && (into != null) && PhantomHunterClans.isHunterClan(from) && PhantomHunterClans.isHunterClan(into) && !PhantomClanPower.hasLiving(from) && !PhantomClanPower.hasLiving(into) && (into.getDissolvingExpiryTime() == 0);
		final Player leader = from == null ? null : leader(from);
		final Player host = into == null ? null : leader(into);
		final List<Player> ready = from == null ? List.of() : mates(from).stream().filter(PhantomClanFate::mayLeave).toList();
		// Срок мог выйти, пока сервер был выключен: сносит клан не он, а задача Mobius, минут через пять после старта. До неё роспуск ещё идёт, и отменить его можно.
		final boolean dissolving = (from != null) && (from.getDissolvingExpiryTime() != 0);
		// Ушедший надолго глава «заходит на минуту» отдать склад, как и подать прошение: иначе вещи сгорели бы вместе с опустевшим кланом.
		final boolean leaders = (from != null) && (host != null) && ((leader != null) || parted(from, now));
		final boolean war = good && (from.isAtWarWith(into.getId()) || into.isAtWarWith(from.getId()));
		final MergeStep step = PhantomClanFateModel.next(new Look(from != null, good, war, from == null ? 0 : from.getMembersCount() - 1, ready.size(), (from != null) && (from.getWarehouse().getSize() > 0), leader != null, leaders, dissolving, now - merge.start()));
		switch (step)
		{
			case LEAVE ->
			{
				for (Player mate : ready.subList(0, Math.min(BATCH, ready.size())))
				{
					// Штраф на вступление остаётся: в новый клан — через сутки, как у всех.
					PhantomCompat.leaveClan(mate);
					promise(mate, into, now);
					mate.getVariables().storeMe();
					PhantomCompat.store(mate);
					LOGGER.info(getClass().getSimpleName() + ": " + mate.getName() + " leaves " + from.getName() + " for " + into.getName() + ", joins when the penalty is over.");
				}
			}
			case GOODS -> handOver(from, into, leader != null ? leader : host);
			case DISSOLVE ->
			{
				if (inTown(leader) && !leader.isInStoreMode())
				{
					ask(leader, "dissolve_clan");
					if (from.getDissolvingExpiryTime() > now)
					{
						promise(leader, into, now);
						leader.getVariables().storeMe();
						PhantomCompat.store(leader);
						LOGGER.info(getClass().getSimpleName() + ": " + leader.getName() + " dissolves clan " + from.getName() + ", " + ((from.getDissolvingExpiryTime() - now) / PhantomClanFateModel.DAY) + " days left.");
					}
				}
			}
			case CANCEL ->
			{
				if (dissolving)
				{
					from.setDissolvingExpiryTime(0);
					from.updateClanInDB();
				}
				if (leader != null)
				{
					leader.getVariables().remove(PROMISE_VARIABLE);
				}
				_closing.remove(merge.from());
				LOGGER.info(getClass().getSimpleName() + ": clan " + from.getName() + " does not merge after all" + (dissolving ? ", the dissolution is called off" : "") + ".");
				PhantomNews.post("clan", PhantomSpeech.format("Клан «%s» передумал сливаться и остаётся сам по себе", from.getName()), from.getLeaderName(), leader);
				return true;
			}
			case DONE ->
			{
				// Взносы казны за голову ещё могут вернуться: теперь — преемнику. База не ответила — слияние подождёт следующего прохода.
				if ((into != null) && !PhantomEscrow.inherit(merge.from(), into.getId(), into.getName()))
				{
					return false;
				}
				_closing.remove(merge.from());
				GlobalVariablesManager.getInstance().remove(FADING_VARIABLE + merge.from());
				GlobalVariablesManager.getInstance().remove(HEIR_VARIABLE + merge.from());
				LOGGER.info(getClass().getSimpleName() + ": clan " + merge.from() + " is gone, its people are in " + (into == null ? "no clan" : into.getName()) + ".");
				return true;
			}
			default ->
			{
			}
		}
		return false;
	}

	/** Из клана не выходят в бою и из пати с живым, на рейде и на ивенте тоже. */
	private static boolean mayLeave(Player mate)
	{
		return !mate.isDead() && !mate.isInCombat() && !mate.isTeleporting() && !mate.isInStoreMode() && !mate.isInParty() && !PhantomRed.is(mate) && !PhantomHunterManager.engaged(mate) && !PhantomSiege.getInstance().inBattle(mate);
	}

	/** Главы встретились: казна и вещи сразу ложатся на склад второго клана. Вещь всегда на одном из двух складов; не влезло — ждёт там, где лежит. */
	private void handOver(Clan from, Clan into, Player leader)
	{
		final ItemContainer stock = from.getWarehouse();
		final ItemContainer target = into.getWarehouse();
		int moved = 0;
		for (Item item : new ArrayList<>(stock.getItems()))
		{
			if ((target.validateCapacity(1) || (item.isStackable() && (target.getItemByItemId(item.getId()) != null))) && (stock.transferItem(ItemProcessType.TRANSFER, item.getObjectId(), item.getCount(), target, leader, null) != null))
			{
				moved++;
			}
		}
		LOGGER.info(getClass().getSimpleName() + ": " + moved + " items of clan " + from.getName() + " go to the warehouse of " + into.getName() + ", " + stock.getSize() + " left.");
	}

	/** Штраф прошёл — вступают, как обещали. */
	void promises(List<Player> hunters, long now)
	{
		int joined = 0;
		final Map<Integer, Integer> expected = new HashMap<>();
		for (Player hunter : hunters)
		{
			final String[] saved = hunter.getVariables().getString(PROMISE_VARIABLE, "").split(";");
			if (saved.length != 2)
			{
				continue;
			}
			final Clan into = ClanTable.getInstance().getClan(Integer.parseInt(saved[0]));
			final boolean waits = (hunter.getClan() != null) && closing(hunter.getClan());
			if ((into == null) || (now > Long.parseLong(saved[1])) || !PhantomHunterClans.isHunterClan(into) || PhantomClanPower.hasLiving(into) || closing(into) || ((hunter.getClan() != null) && !waits))
			{
				hunter.getVariables().remove(PROMISE_VARIABLE);
				continue;
			}
			expected.merge(into.getId(), 1, Integer::sum);
			final Player host = leader(into) != null ? leader(into) : acting(into);
			if (waits || (host == null) || (joined >= BATCH) || (hunter.getClanJoinExpiryTime() > now))
			{
				continue;
			}
			if ((PhantomSubUnits.unitFor(into, hunter) == 0) && (into.getSubPledgeMembersCount(0) >= into.getMaxNrOfMembers(0)))
			{
				// Место всё-таки заняли: ждать нечего, пусть ищет другой клан.
				hunter.getVariables().remove(PROMISE_VARIABLE);
				expected.merge(into.getId(), -1, Integer::sum);
				LOGGER.info(getClass().getSimpleName() + ": " + hunter.getName() + " finds no place in " + into.getName() + " and is free.");
				continue;
			}
			// Замки в том же порядке, что у набора: сперва кланы пешек, потом вступление. Наоборот — взаимная блокировка на Эпилоге, где join под замком.
			synchronized (PhantomHunterClans.getInstance())
			{
				synchronized (PhantomClans.getInstance())
				{
					if ((hunter.getClan() == null) && PhantomHunterClans.getInstance().join(into, host, hunter, true))
					{
						hunter.getVariables().remove(PROMISE_VARIABLE);
						expected.merge(into.getId(), -1, Integer::sum);
						joined++;
					}
				}
			}
		}
		_expected = expected;
	}

	/** В клан-чат, если его читает живой. */
	private static void say(Clan clan, Player hunter, String what, String fallback)
	{
		for (ClanMember member : clan.getMembers())
		{
			if (PhantomClans.getInstance().living(member.getPlayer()))
			{
				PhantomChat.getInstance().clanEvent(hunter, member.getPlayer(), clan, "CLAN_HEIR", what, fallback, GAP);
				return;
			}
		}
	}

	static PhantomClanFate getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomClanFate INSTANCE = new PhantomClanFate();
	}
}
