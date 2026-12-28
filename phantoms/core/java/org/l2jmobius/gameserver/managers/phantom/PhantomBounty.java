// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomBountyModel.Tie;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Paid;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;

/**
 * L2Hub: награда за голову ПК (ключ {@code HunterBounties}, по умолчанию выключен; хроники с {@link PhantomCompat#ESCROW}).
 * <ul>
 * <li>Розыск: в него попадает только тот, чьё убийство сервер сам засчитал как ПК (счётчик ПК вырос и карма появилась после смерти белого). Слова игроков ничего не значат.</li>
 * <li>Взносы: убитая пешка через 1–5 минут решает по характеру, обиде и кошельку ({@link PhantomBountyModel#stake}); живой игрок вносит с доски ({@link PhantomBountyBoard}).
 * Деньги лежат в резерве ({@link PhantomEscrow}). Срок считается от первого взноса и не продлевается.</li>
 * <li>Выплата: цель погибла с кармой от руки игрока или пешки. Получает тот, чей удар последний; был в пати — поровну все её члены в {@value #PARTY_RANGE} от цели.
 * Награда одна: закрытая сделка второму претенденту не платит.</li>
 * <li>Не платят за себя, своего (аккаунт, адрес, пати, клан, альянс, друзья) и дважды за одну голову одному человеку за {@value #PAIR_DAYS} дней; арена, осада, дуэль, олимпиада и ивент не считаются.</li>
 * <li>Срок вышел или ключ выключили — каждый взнос возвращается своему плательщику.</li>
 * <li>Охотники за головами: крупная награда делает смелым охотника рядом ({@link PhantomPk}), а раз в несколько минут двое-трое сами едут за целью.</li>
 * </ul>
 * В тике — только память. Вся база — в одном рабочем потоке ({@link #work}); не ответила — дело ждёт следующего прохода.
 */
public final class PhantomBounty
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBounty.class.getName());

	private static final String KIND = "bounty";
	private static final String KILLS = "CREATE TABLE IF NOT EXISTS l2hub_bounty_kill (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, killer INT NOT NULL, killer_name VARCHAR(45) NOT NULL, victim INT NOT NULL, victim_name VARCHAR(45) NOT NULL, at BIGINT NOT NULL, KEY by_time (at)) ENGINE=InnoDB";

	private static final long DAY = 86400000;
	/** Столько после последнего ПК на голову ещё можно назначить награду. */
	private static final long WANTED_TIME = 7 * DAY;
	private static final int PAIR_DAYS = 7;
	private static final int PARTY_RANGE = 1500;
	/** Проход рабочего потока; сверка кассы. */
	private static final long WORK_GAP = 30000;
	/** Смерть и карма приходят после события: столько ждём, прежде чем верить. */
	private static final long KILL_DELAY = 1000;
	private static final long CLAIM_DELAY = 300;
	/** Возврат по сроку позже самого срока на столько: смерть цели в последнюю секунду ещё идёт к расчёту. */
	private static final long GRACE = 15000;
	/** Убитая пешка решает не сразу: сначала встать. Не вернулась в мир — не скинулась. */
	private static final long VOTE_MIN = 60000;
	private static final long VOTE_MAX = 300000;
	private static final long VOTE_LOST = 900000;
	/** Отряд за головой: проверка, пауза на одну цель, сколько человек, на сколько уровней выше цели, кто-то должен был её видеть не дальше этого. */
	private static final long POSSE_GAP = 60000;
	private static final long POSSE_REST = 900000;
	private static final int POSSE_MAX = 3;
	private static final int POSSE_LEVEL_UP = 8;
	private static final int POSSE_SEEN = 3000;

	private static final String[] STAKE_LINES = { "скидываюсь на голову %s, кто ещё с ним сталкивался?", "%s меня положил. скинулся на награду, присоединяйтесь", "за голову %s теперь платят, я добавил" };
	private static final String[] POSSE_LINES = { "за %s дают награду. поехали заберём", "голова %s сама себя не принесёт, выдвигаемся", "видели %s? за него платят, я пошёл" };

	/** За кем подтверждённые убийства. */
	record Wanted(int id, String name, long at, int kills)
	{
	}

	private record Kill(int killer, String killerName, int victim, String victimName, long at)
	{
	}

	/** Подтверждённая смерть цели и те, кому можно платить; первый — чей удар последний. */
	private record Claim(int target, String name, List<Share> hunters, long at)
	{
	}

	/** Просьба внести деньги: из тика и с доски, выполняет рабочий поток. {@code clan} — не из своего кошелька, а из казны этого клана. */
	private record Job(Player payer, Clan clan, int target, String name, long amount)
	{
	}

	private record Vote(int victim, int killer, long due)
	{
	}

	/** Последнее засчитанное значение счётчика ПК. */
	private record Counted(int number, long at)
	{
	}

	private final Map<Integer, Wanted> _wanted = new ConcurrentHashMap<>();
	private final Map<Integer, Counted> _counted = new ConcurrentHashMap<>();
	private final Queue<Kill> _kills = new ConcurrentLinkedQueue<>();
	private final Queue<Claim> _claims = new ConcurrentLinkedQueue<>();
	private final Queue<Vote> _votes = new ConcurrentLinkedQueue<>();
	private final Queue<Job> _jobs = new ConcurrentLinkedQueue<>();
	/** Цель → когда по ней уже собирали отряд. */
	private final Map<Integer, Long> _posses = new ConcurrentHashMap<>();
	private final AtomicBoolean _working = new AtomicBoolean();
	/** Открытые награды по последнему чтению базы. */
	private volatile Map<Integer, Deal> _open = Map.of();
	private volatile boolean _ready;
	/** Выключено, и таблиц никогда не было: делать нечего. */
	private volatile boolean _absent;
	private volatile long _nextWork;
	private long _nextAudit;
	private long _nextPosse;
	private long _warned;
	private boolean _listening;

	private PhantomBounty()
	{
		PhantomEscrow.voice(KIND, PhantomBounty::line);
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_BOUNTIES && PhantomEscrow.supported();
	}

	// ---------- Тик ----------

	/** Раз в 10 с из {@code PhantomHunterManager.control}, есть охотники в мире или нет: расчёт идёт и при выключенном ключе, пока в кассе что-то лежит. */
	void control(long now)
	{
		if (!PhantomEscrow.supported())
		{
			return;
		}
		if (enabled())
		{
			_absent = false;
			if (!_listening)
			{
				_listening = true;
				Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_CREATURE_DEATH, (OnCreatureDeath event) -> onDeath(event), this));
				PhantomBountyBoard.register();
			}
			votes(now);
		}
		else
		{
			_votes.clear();
		}
		if (!_absent && (now >= _nextWork))
		{
			kick();
		}
	}

	// ---------- Убийства ----------

	/** Событие сервера о смерти. Приходит до самой смерти и до кармы, может повториться — поэтому здесь только снимок, проверка позже. */
	private void onDeath(OnCreatureDeath event)
	{
		if (!enabled() || !(event.getTarget() instanceof Player victim))
		{
			return;
		}
		// Как ядро: удар слуги и ловушки — удар хозяина.
		final Player killer = event.getAttacker() == null ? null : event.getAttacker().asPlayer();
		if ((killer == null) || (killer == victim) || !counts(victim, killer))
		{
			return;
		}
		final long now = System.currentTimeMillis();
		if (PhantomCompat.karma(victim) > 0)
		{
			if (_open.containsKey(victim.getObjectId()))
			{
				final Claim claim = claim(victim, killer, now);
				if (claim != null)
				{
					ThreadPool.schedule(() ->
					{
						if (victim.isDead())
						{
							_claims.add(claim);
							// Рабочий поток мог уже пройти выплаты: тогда — следующим же проверочным шагом.
							_nextWork = 0;
							kick();
						}
					}, CLAIM_DELAY);
				}
			}
			return;
		}
		// С проклятым оружием сервер ПК не засчитывает, а счётчик и карма у носителя временные.
		if ((victim.getPvpFlag() == 0) && !hidden(killer) && !killer.isCursedWeaponEquipped())
		{
			final int before = killer.getPkKills();
			ThreadPool.schedule(() -> murder(killer, victim, before, now), KILL_DELAY);
		}
	}

	/** Бой по правилам мира, а не на арене, осаде, дуэли, олимпиаде или ивенте. */
	private static boolean counts(Player victim, Player killer)
	{
		return !CombatEventPolicy.sanctioned(victim, killer) && !victim.isInsideZone(ZoneId.PVP) && !killer.isInsideZone(ZoneId.PVP) && !victim.isInsideZone(ZoneId.SIEGE) && (victim.getInstanceId() == 0);
	}

	private static boolean hidden(Player player)
	{
		return PhantomThanatos.is(player) || PhantomManager.getInstance().isSecret(player);
	}

	private synchronized void murder(Player killer, Player victim, int before, long at)
	{
		// Событие об одной смерти бывает дважды: каждое убийство сверяем со своей единицей счётчика.
		final Counted last = _counted.get(killer.getObjectId());
		final int number = ((last != null) && ((at - last.at) < 10000) ? Math.max(last.number, before) : before) + 1;
		if ((killer.getPkKills() < number) || (PhantomCompat.karma(killer) <= 0))
		{
			return;
		}
		final int id = killer.getObjectId();
		_counted.put(id, new Counted(number, at));
		_kills.add(new Kill(id, killer.getName(), victim.getObjectId(), victim.getName(), at));
		_wanted.merge(id, new Wanted(id, killer.getName(), at, 1), (old, fresh) -> new Wanted(id, fresh.name, Math.max(old.at, fresh.at), old.kills + 1));
		LOGGER.info(getClass().getSimpleName() + ": " + killer.getName() + " is wanted for the murder of " + victim.getName() + ".");
		kick();
		if (PhantomRelations.isHunter(victim))
		{
			_votes.add(new Vote(victim.getObjectId(), id, at + Rnd.get(VOTE_MIN, VOTE_MAX)));
		}
		else if (!PhantomManager.getInstance().isPhantom(victim))
		{
			victim.sendMessage(String.format(tr("%s теперь в розыске. Назначить награду за голову: .bounty"), killer.getName()));
		}
	}

	/** Кто претендует на награду за эту смерть; связанным с целью — отказ, награда остаётся открытой. */
	private static Claim claim(Player target, Player killer, long now)
	{
		Player hitter = killer;
		if (companion(killer))
		{
			// Удар напарника — удар того, кто его ведёт.
			hitter = killer.getParty() == null ? null : killer.getParty().getLeader();
		}
		if ((hitter == null) || companion(hitter) || hidden(hitter))
		{
			return null;
		}
		final String refusal = PhantomBountyModel.refusal(tie(hitter, target));
		if (refusal != null)
		{
			LOGGER.info(PhantomBounty.class.getSimpleName() + ": no reward for " + hitter.getName() + ", tied with " + target.getName() + ".");
			hitter.sendMessage(String.format(tr(refusal), target.getName()));
			return null;
		}
		final List<Share> hunters = new ArrayList<>();
		hunters.add(new Share(hitter.getObjectId(), hitter.getName(), 0));
		if (hitter.getParty() != null)
		{
			for (Player member : hitter.getParty().getMembers())
			{
				if ((member != hitter) && !companion(member) && !hidden(member) && (member.calculateDistance2D(target) <= PARTY_RANGE) && (PhantomBountyModel.refusal(tie(member, target)) == null))
				{
					hunters.add(new Share(member.getObjectId(), member.getName(), 0));
				}
			}
		}
		return new Claim(target.getObjectId(), target.getName(), hunters, now);
	}

	/** Напарник из {@code .buddy}: своего кошелька у него нет. */
	private static boolean companion(Player player)
	{
		return PhantomManager.getInstance().isPhantom(player) && !PhantomRelations.isHunter(player);
	}

	private static Tie tie(Player player, Player target)
	{
		final boolean living = !PhantomManager.getInstance().isPhantom(player) && !PhantomManager.getInstance().isPhantom(target);
		return new Tie(player.getObjectId() == target.getObjectId(), //
			living && player.getAccountName().equalsIgnoreCase(target.getAccountName()), //
			living && (player.getIPAddress() != null) && player.getIPAddress().equals(target.getIPAddress()), //
			(player.getParty() != null) && (player.getParty() == target.getParty()), //
			((player.getClanId() != 0) && (player.getClanId() == target.getClanId())) || ((player.getAllyId() != 0) && (player.getAllyId() == target.getAllyId())), //
			player.getFriendList().contains(target.getObjectId()) || target.getFriendList().contains(player.getObjectId()) || friend(player, target) || friend(target, player));
	}

	private static boolean friend(Player hunter, Player other)
	{
		return PhantomRelations.isHunter(hunter) && PhantomRelations.getInstance().isFriend(hunter, other);
	}

	// ---------- Взносы ----------

	/** Убитые пешки решают, скидываться ли. */
	private void votes(long now)
	{
		for (Vote vote : _votes)
		{
			if (now < vote.due)
			{
				continue;
			}
			if (now > (vote.due + VOTE_LOST))
			{
				_votes.remove(vote);
				continue;
			}
			final Player victim = World.getPlayer(vote.victim);
			if (!PhantomEscrow.ready() || (victim == null) || victim.isDead() || !PhantomEscrow.present(victim))
			{
				continue;
			}
			_votes.remove(vote);
			final Wanted wanted = _wanted.get(vote.killer);
			final Deal deal = _open.get(vote.killer);
			treasury(victim, vote.killer, wanted, deal);
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(victim.getName());
			// Одна награда — один взнос пешки: добитая дважды не разоряется.
			if ((wanted == null) || (template == null) || ((deal != null) && deal.payers().contains(vote.victim)))
			{
				continue;
			}
			final Player killer = World.getPlayer(vote.killer);
			final PhantomRelations relations = PhantomRelations.getInstance();
			if ((killer != null) && (PhantomBountyModel.refusal(tie(victim, killer)) != null))
			{
				continue;
			}
			final long amount = PhantomBountyModel.stake(PhantomHunterOutfit.spareAdena(victim), victim.getLevel(), template.getTemper(), killer == null ? 1 : relations.kills(victim, killer), killer == null ? 0 : relations.grudge(victim, killer), //
				template.isCautious(), template.isReckless(), PhantomHuntersConfig.HUNTER_BOUNTY_SHARE, Rnd.nextDouble(), Rnd.nextDouble());
			if (amount > 0)
			{
				_jobs.add(new Job(victim, null, vote.killer, wanted.name, amount));
				kick();
			}
		}
	}

	/** Клан убитой пешки добавляет из казны, не больше десятой части и один раз за награду ({@code HunterPkOutcry}). */
	private void treasury(Player victim, int killerId, Wanted wanted, Deal deal)
	{
		final Clan clan = victim.getClan();
		if (!PhantomPkOutcry.enabled() || (wanted == null) || (clan == null) || !PhantomHunterClans.isHunterClan(clan) || PhantomClanFate.closing(clan) || ((deal != null) && deal.payers().contains(clan.getId())))
		{
			return;
		}
		final Player killer = World.getPlayer(killerId);
		if ((killer != null) && ((killer.getClanId() == clan.getId()) || ((killer.getAllyId() != 0) && (killer.getAllyId() == clan.getAllyId()))))
		{
			return;
		}
		for (Job job : _jobs)
		{
			if ((job.clan == clan) && (job.target == killerId))
			{
				return;
			}
		}
		final long amount = PhantomBountyModel.clanStake(clan.getWarehouse().getAdena(), victim.getLevel(), PhantomClanTemper.share(PhantomClanTemper.of(clan), 50, PhantomClanTemper.Cause.BLOOD), Rnd.nextDouble());
		if (amount > 0)
		{
			_jobs.add(new Job(victim, clan, killerId, wanted.name, amount));
			kick();
		}
	}

	/**
	 * Взнос живого игрока с доски. Ответ придёт сообщением: деньги снимает рабочий поток.
	 * @return почему нельзя, или {@code null} — принято в работу
	 */
	String offer(Player player, int target, long amount)
	{
		final Wanted wanted = _wanted.get(target);
		if (!enabled() || !_ready || !PhantomEscrow.ready() || PhantomManager.getInstance().isPhantom(player) || !PhantomEscrow.present(player))
		{
			return tr("Награды сейчас недоступны.");
		}
		if (wanted == null)
		{
			return tr("Этот персонаж не в розыске: сервер не засчитывал ему убийств.");
		}
		if (target == player.getObjectId())
		{
			return tr("За свою голову награду не назначают.");
		}
		if (amount < PhantomBountyModel.MIN_STAKE)
		{
			return String.format(tr("Меньше %s аден не принимаем."), PhantomBountyModel.MIN_STAKE);
		}
		if (amount > player.getAdena())
		{
			return tr("Столько аден у тебя нет.");
		}
		for (Job job : _jobs)
		{
			if ((job.payer == player) && (job.clan == null))
			{
				return tr("Прошлый взнос ещё оформляется.");
			}
		}
		_jobs.add(new Job(player, null, target, wanted.name, amount));
		kick();
		return null;
	}

	// ---------- Рабочий поток ----------

	private void kick()
	{
		if (_working.compareAndSet(false, true))
		{
			ThreadPool.execute(() ->
			{
				try
				{
					work(System.currentTimeMillis());
				}
				finally
				{
					_working.set(false);
				}
				if (!_jobs.isEmpty())
				{
					kick();
				}
			});
		}
	}

	/** Один проход. База не ответила — всё несделанное остаётся в очередях и в таблицах до следующего. */
	void work(long now)
	{
		synchronized (PhantomEscrow.DESK)
		{
			pass(now);
		}
	}

	private void pass(long now)
	{
		_nextWork = now + WORK_GAP;
		try
		{
			if (!_ready)
			{
				if (!enabled() && !PhantomEscrow.exists())
				{
					_absent = true;
					refuse();
					return;
				}
				PhantomEscrow.create(KILLS);
				_open = open();
				load(now);
				_ready = true;
			}
			murders();
			// Подтверждённые выплаты раньше взносов и сроков: смерть цели до срока важнее срока.
			claims(now);
			if (!enabled())
			{
				for (Deal deal : open().values())
				{
					PhantomEscrow.settle(deal.id(), null, true, now);
					LOGGER.info(getClass().getSimpleName() + ": rewards are off, the money for " + deal.name() + " goes back.");
				}
			}
			jobs(now);
			PhantomEscrow.tell(PhantomEscrow.sweep(now - GRACE));
			_open = open();
			_wanted.values().removeIf(wanted -> (wanted.at < (now - WANTED_TIME)) && !_open.containsKey(wanted.id));
			if (now >= _nextAudit)
			{
				_nextAudit = now + DAY;
				PhantomEscrow.run(con -> PhantomEscrow.update(con, "DELETE FROM l2hub_bounty_kill WHERE at<?", now - WANTED_TIME));
				final int wrong = PhantomEscrow.audit(now);
				LOGGER.info(getClass().getSimpleName() + ": " + _open.size() + " rewards open, " + _wanted.size() + " wanted, " + (wrong == 0 ? "the escrow adds up." : wrong + " deals do not add up."));
			}
		}
		catch (SQLException | RuntimeException e)
		{
			if (now >= _warned)
			{
				_warned = now + 300000;
				PhantomEscrow.warn("rewards", e);
			}
			refuse();
		}
	}

	/** До снятия адены не дошло: деньги на месте, человеку надо сказать. */
	private void refuse()
	{
		for (Job job = _jobs.poll(); job != null; job = _jobs.poll())
		{
			answer(job, false);
		}
	}

	private void load(long now) throws SQLException
	{
		PhantomEscrow.run(con ->
		{
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT killer,killer_name,at FROM l2hub_bounty_kill WHERE at>? ORDER BY id", now - WANTED_TIME);
				ResultSet rs = ps.executeQuery())
			{
				final Map<Integer, Wanted> read = new java.util.HashMap<>();
				while (rs.next())
				{
					read.merge(rs.getInt(1), new Wanted(rs.getInt(1), rs.getString(2), rs.getLong(3), 1), (old, fresh) -> new Wanted(old.id, fresh.name, fresh.at, old.kills + 1));
				}
				read.forEach((id, wanted) -> _wanted.merge(id, wanted, (fresh, old) -> new Wanted(id, fresh.name, fresh.at, fresh.kills + old.kills)));
				// Награда бывает дольше розыска: пока она открыта, к ней можно добавить.
				_open.values().forEach(deal -> _wanted.putIfAbsent(deal.subject(), new Wanted(deal.subject(), deal.name(), deal.created(), 1)));
			}
		});
	}

	private static Map<Integer, Deal> open() throws SQLException
	{
		final Map<Integer, Deal> map = new java.util.LinkedHashMap<>();
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			map.put(deal.subject(), deal);
		}
		return map;
	}

	private void murders() throws SQLException
	{
		for (Kill kill = _kills.peek(); kill != null; kill = _kills.peek())
		{
			final Kill row = kill;
			PhantomEscrow.run(con -> PhantomEscrow.update(con, "INSERT INTO l2hub_bounty_kill (killer,killer_name,victim,victim_name,at) VALUES (?,?,?,?,?)", row.killer, row.killerName, row.victim, row.victimName, row.at));
			_kills.poll();
		}
	}

	private void claims(long now) throws SQLException
	{
		for (Claim claim = _claims.peek(); claim != null; claim = _claims.peek())
		{
			final Claim dead = claim;
			final Deal deal = open().get(dead.target);
			// Сделки нет — награду уже забрали (второй претендент) или это повтор после обрыва; открыта позже смерти — это награда за следующую; смерть после срока не считается.
			if ((deal != null) && (deal.created() <= dead.at) && (dead.at < deal.expires()))
			{
				final List<Share> paid = new ArrayList<>();
				final long total = PhantomEscrow.settle(deal.id(), (con, sum) ->
				{
					paid.clear();
					final List<Share> fit = new ArrayList<>();
					for (Share hunter : dead.hunters)
					{
						if ((PhantomEscrow.born(con, hunter.owner()) != null) && !PhantomEscrow.paidBefore(con, KIND, dead.target, hunter.owner(), now - (PAIR_DAYS * DAY)))
						{
							fit.add(hunter);
						}
					}
					final long[] shares = PhantomEscrowModel.split(sum, fit.size());
					for (int i = 0; i < shares.length; i++)
					{
						paid.add(new Share(fit.get(i).owner(), fit.get(i).name(), shares[i]));
					}
					return paid;
				}, true, now);
				if (total > 0)
				{
					claimed(dead, paid, total);
				}
				else if (total == 0)
				{
					LOGGER.info(getClass().getSimpleName() + ": no reward for " + dead.name + ": " + dead.hunters.get(0).name() + " has already been paid for them.");
					final Player hitter = World.getPlayer(dead.hunters.get(0).owner());
					if (hitter != null)
					{
						hitter.sendMessage(String.format(tr("За %s тебе уже платили на этой неделе: награда ждёт другого."), dead.name));
					}
				}
			}
			_claims.poll();
		}
	}

	private static void claimed(Claim claim, List<Share> paid, long total)
	{
		final StringBuilder names = new StringBuilder();
		for (Share share : paid)
		{
			names.append(names.length() > 0 ? ", " : "").append(share.name());
		}
		LOGGER.info(PhantomBounty.class.getSimpleName() + ": the reward for " + claim.name + ", " + total + " adena, goes to " + names + ".");
		PhantomNews.post("pk", PhantomSpeech.format("Награда за голову ПК %s — %s аден — достаётся: %s", claim.name, total, names), paid.get(0).name(), World.getPlayer(claim.target));
		if (!PhantomEscrow.ready())
		{
			for (Share share : paid)
			{
				final Player winner = World.getPlayer(share.owner());
				if ((winner != null) && !PhantomManager.getInstance().isPhantom(winner))
				{
					winner.sendMessage(String.format(tr("Награда за голову %s записана за тобой: %s аден. Она придёт после перезапуска сервера."), claim.name, share.amount()));
				}
			}
		}
	}

	private void jobs(long now) throws SQLException
	{
		for (Job job = _jobs.poll(); job != null; job = _jobs.poll())
		{
			final long until = now + (PhantomHuntersConfig.HUNTER_BOUNTY_DAYS * DAY);
			final boolean done = enabled() && (job.clan != null ? PhantomEscrow.holdClan(job.clan.getId(), job.clan.getName(), job.amount, KIND, job.target, job.name, until, now) : PhantomEscrow.hold(job.payer, job.amount, KIND, job.target, job.name, until, now));
			answer(job, done);
			if (done)
			{
				_open = open();
			}
		}
	}

	private void answer(Job job, boolean done)
	{
		final boolean pawn = PhantomManager.getInstance().isPhantom(job.payer);
		if (!done)
		{
			if (!pawn)
			{
				job.payer.sendMessage(tr("Взнос не оформлен. Проверь адену и попробуй ещё раз."));
			}
			return;
		}
		final String payer = job.clan != null ? job.clan.getName() : job.payer.getName();
		LOGGER.info(getClass().getSimpleName() + ": " + (job.clan != null ? "clan " : "") + payer + " puts " + job.amount + " adena on the head of " + job.name + ".");
		final Player target = World.getPlayer(job.target);
		if (!_open.containsKey(job.target))
		{
			PhantomNews.post("pk", PhantomSpeech.format("За голову ПК %s назначена награда: начал %s, %s аден", job.name, payer, job.amount), job.payer.getName(), job.payer);
			if ((target != null) && !PhantomManager.getInstance().isPhantom(target))
			{
				target.sendMessage(tr("За твою голову назначена награда. Пока ты с кармой, её может забрать любой."));
			}
		}
		if (pawn)
		{
			PhantomChat.getInstance().hunterShout(job.payer, job.clan != null ? PhantomSpeech.format("клан %s добавил на голову %s: %s аден", payer, job.name, job.amount) : PhantomSpeech.format(STAKE_LINES[Rnd.get(STAKE_LINES.length)], job.name));
		}
		else
		{
			job.payer.sendMessage(String.format(tr("Внесено %s аден за голову %s. Не заберут в срок — вернутся тебе."), job.amount, job.name));
		}
	}

	private static String line(Paid paid)
	{
		return String.format(tr(paid.back() ? "Вернулся взнос за голову %s: %s аден." : "Награда за голову %s: %s аден."), paid.subject(), paid.amount());
	}

	// ---------- Охотники за головами ----------

	/** Рядом ПК, за которого платят: награда делает смелым и не самого вспыльчивого ({@link PhantomPk}). */
	boolean tempts(Player hunter, Player pk)
	{
		final Deal deal = enabled() ? _open.get(pk.getObjectId()) : null;
		final PhantomTemplate template = deal == null ? null : PhantomData.getInstance().getTemplate(hunter.getName());
		return (template != null) && PhantomBountyModel.tempts(deal.total(), hunter.getLevel(), template.getTemper(), template.isCautious()) && (PhantomBountyModel.refusal(tie(hunter, pk)) == null);
	}

	/**
	 * Двое-трое охотников едут за целью, которую кто-то из пешек видел. Дальше их ведёт обычная драка с ПК.
	 * @param onSpots охотники на каче, не в пати, живы
	 */
	void posse(List<Player> onSpots, long now)
	{
		if (!enabled() || (now < _nextPosse))
		{
			return;
		}
		_nextPosse = now + POSSE_GAP;
		_posses.values().removeIf(until -> now >= until);
		for (Deal deal : _open.values())
		{
			final Player target = World.getPlayer(deal.subject());
			if ((target == null) || _posses.containsKey(deal.subject()) || !prey(target))
			{
				continue;
			}
			final List<Player> team = new ArrayList<>();
			for (Player hunter : onSpots)
			{
				if ((hunter != target) && (hunter.getLevel() >= (target.getLevel() - 2)) && (hunter.getLevel() <= (target.getLevel() + POSSE_LEVEL_UP)) && ((hunter.getCurrentHp() * 100) >= (hunter.getMaxHp() * 70)) //
					&& PhantomHunterManager.getInstance().isHunting(hunter) && !PhantomPk.barredByCursed(hunter, target) && tempts(hunter, target))
				{
					team.add(hunter);
				}
			}
			final Location rally = team.size() < 2 ? null : PhantomRaid.rally(target);
			// Едут те, кому хватает на гейткипера (раздел 4.244).
			team.removeIf(hunter -> (rally != null) && !PhantomFares.covers(hunter, rally));
			if ((rally == null) || (team.size() < 2))
			{
				continue;
			}
			_posses.put(deal.subject(), now + POSSE_REST);
			team.sort(Comparator.comparingDouble(hunter -> hunter.calculateDistance2D(target)));
			final Set<String> names = new HashSet<>();
			for (Player hunter : team.subList(0, Math.min(POSSE_MAX, team.size())))
			{
				if (PhantomFares.covers(hunter, rally) && PhantomHunterManager.getInstance().engagePk(hunter, target))
				{
					PhantomHunterManager.getInstance().raidStarts(hunter);
					PhantomHunterManager.payTrip(hunter, rally);
					hunter.teleToLocation(rally, true);
					names.add(hunter.getName());
				}
			}
			if (!names.isEmpty())
			{
				LOGGER.info(getClass().getSimpleName() + ": " + String.join(", ", names) + " go for the head of " + target.getName() + " (" + deal.total() + " adena).");
				final PhantomPkOutcry.Trace trace = PhantomPkOutcry.getInstance().trace(deal.subject(), now);
				PhantomChat.getInstance().hunterShout(team.get(0), trace == null ? PhantomSpeech.format(POSSE_LINES[Rnd.get(POSSE_LINES.length)], target.getName()) : PhantomSpeech.format("%s видели у %s, за него платят. мы поехали", target.getName(), PhantomText.spotName(trace.spot())));
			}
			return;
		}
	}

	private static boolean prey(Player target)
	{
		if (target.isDead() || (PhantomCompat.karma(target) <= 0) || !counts(target, target) || target.isInsideZone(ZoneId.PEACE) || target.isInvisible() || PhantomManager.ownerAway(target))
		{
			return false;
		}
		for (Player witness : World.getVisibleObjectsInRange(target, Player.class, POSSE_SEEN))
		{
			if ((witness != target) && PhantomRelations.isHunter(witness))
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Чтение ----------

	/** Для мозгов, в блок игрока ({@link PhantomRelations#json}): {@code "bounty":50000,}; награды нет — ничего. */
	void json(StringBuilder sb, Player player)
	{
		final Deal deal = enabled() && (player != null) ? _open.get(player.getObjectId()) : null;
		if (deal != null)
		{
			sb.append("\"bounty\":").append(deal.total()).append(',');
		}
	}

	/** Открытые награды, крупные первыми. */
	List<Deal> rewards()
	{
		final List<Deal> list = new ArrayList<>(_open.values());
		list.sort(Comparator.comparingLong(Deal::total).reversed());
		return list;
	}

	/** Розыск без назначенной награды, свежие первыми. */
	List<Wanted> wanted()
	{
		final List<Wanted> list = new ArrayList<>(_wanted.values());
		list.removeIf(wanted -> _open.containsKey(wanted.id));
		list.sort(Comparator.comparingLong(Wanted::at).reversed());
		return list;
	}

	/** За что цель в розыске; {@code null} — убийств нет. */
	Wanted wanted(int id)
	{
		return _wanted.get(id);
	}

	/**
	 * Самопроверка BOUNTY ({@code HuntersSelfTest}): настоящая касса без боя. Двое скидываются по 1000 на третьего, четвёртый «убил» дважды — платят раз; потом взнос с истёкшим сроком — назад.
	 */
	void selfTest(List<Player> hunters)
	{
		final List<Player> team = new ArrayList<>(hunters);
		team.removeIf(player -> (player.getAdena() < 5000) || !PhantomEscrow.present(player));
		if (!enabled() || !_ready || !PhantomEscrow.ready() || (team.size() < 4))
		{
			LOGGER.warning(getClass().getSimpleName() + ": SelfTest BOUNTY: needs HunterBounties, the database and 4 hunters with 5000 adena.");
			return;
		}
		ThreadPool.execute(() ->
		{
			while (!_working.compareAndSet(false, true))
			{
				Thread.onSpinWait();
			}
			try
			{
				final long now = System.currentTimeMillis();
				final Player target = team.get(2);
				final Player killer = team.get(3);
				final int id = target.getObjectId();
				final boolean first = PhantomEscrow.hold(team.get(0), 1000, "selftest", id, target.getName(), now + 60000, now);
				final boolean second = PhantomEscrow.hold(team.get(1), 1000, "selftest", id, target.getName(), now + 60000, now);
				final Deal deal = PhantomEscrow.open("selftest").stream().filter(open -> open.subject() == id).findFirst().orElseThrow();
				final PhantomEscrow.Split all = (con, sum) -> List.of(new Share(killer.getObjectId(), killer.getName(), sum));
				final long paid = PhantomEscrow.settle(deal.id(), all, true, now);
				final long again = PhantomEscrow.settle(deal.id(), all, true, now);
				final boolean third = PhantomEscrow.hold(team.get(0), 1000, "selftest", id, target.getName(), now + 1, now);
				PhantomEscrow.sweep(now + 1);
				final int open = PhantomEscrow.open("selftest").size();
				final int wrong = PhantomEscrow.audit(now);
				final boolean ok = first && second && third && (paid == 2000) && (again == -1) && (open == 0) && (wrong == 0);
				LOGGER.info(getClass().getSimpleName() + ": SelfTest BOUNTY: " + (ok ? "OK" : "WRONG") + ": holds " + first + "/" + second + "/" + third + ", paid " + paid + ", again " + again + ", open " + open + ", wrong " + wrong + ".");
			}
			catch (SQLException | RuntimeException e)
			{
				PhantomEscrow.warn("SelfTest BOUNTY: WRONG", e);
			}
			finally
			{
				_working.set(false);
			}
		});
	}

	public static PhantomBounty getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomBounty INSTANCE = new PhantomBounty();
	}
}
