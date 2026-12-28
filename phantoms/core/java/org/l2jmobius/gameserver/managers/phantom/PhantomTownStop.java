// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Merchant;
import org.l2jmobius.gameserver.entity.actor.instance.Teleporter;
import org.l2jmobius.gameserver.entity.actor.instance.Warehouse;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.entity.zone.type.PeaceZone;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.ZoneManager;

/** Городская прогулка или поход по делу с несколькими остановками. Решения и места живут только в тике охотников. */
final class PhantomTownStop
{
	// Площадь и кузницу Гирана разделяют около 5000 единиц. Не держим охотника в городе дольше двух минут.
	private static final long ERRAND_LIMIT = 120000;
	private static final long SHOPPING_LIMIT = 180000;
	private static final int SPACING = 96;
	private static final int RANGE = 1100;
	private static final int FLOOR = 160;
	// На H5 сесть и встать — по 2500 мс. На подъём оставляем ещё один тик с запасом.
	private static final long GET_UP = 5500;
	private static final long MIN_REST = 11000;
	/** Идущие к цели ещё не видны среди соседей. Не даём им назначить друг другу одну и ту же точку. */
	private static final List<PhantomTownStop> RESERVED = new ArrayList<>();

	// Если результат COMMIT не удалось прочитать, прежняя сумка небезопасна и за пределами лавки.
	// Блокируем только текущий экземпляр пешки до загрузки из БД.
	private static final Map<Integer, WeakReference<Player>> RELOAD = new ConcurrentHashMap<>();
	/** Сорвалось сохранение, а не сделка: сумка в памяти верна, и пешку можно дописать, не выгружая. */
	private static final Map<Integer, BooleanSupplier> RECOVERY = new ConcurrentHashMap<>();

	static boolean needsReload(Player player)
	{
		final WeakReference<Player> ref = RELOAD.get(player.getObjectId());
		if (ref == null)
		{
			return false;
		}
		if (ref.get() == player)
		{
			return true;
		}
		if (ref.get() == null)
		{
			RELOAD.remove(player.getObjectId(), ref);
		}
		return false;
	}

	static void requireReload(Player player)
	{
		// Исход сделки неизвестен: дописывать такую сумку уже нельзя.
		RECOVERY.remove(player.getObjectId());
		RELOAD.put(player.getObjectId(), new WeakReference<>(player));
	}

	/** @param recovery дописывает пешку, когда база снова отвечает; {@code true} — вопрос закрыт */
	static void recoverWith(Player player, BooleanSupplier recovery)
	{
		RECOVERY.put(player.getObjectId(), recovery);
	}

	/** Пешку ещё можно дописать. До этого по частям её не сохраняем. */
	static boolean recoverable(Player player)
	{
		return needsReload(player) && RECOVERY.containsKey(player.getObjectId());
	}

	/** @return {@code true} — дописана, выгружать не надо */
	static boolean recover(Player player)
	{
		final BooleanSupplier recovery = needsReload(player) ? RECOVERY.get(player.getObjectId()) : null;
		return (recovery != null) && recovery.getAsBoolean();
	}

	static void giveUpRecovery(Player player)
	{
		RECOVERY.remove(player.getObjectId());
	}

	/** Пометки вещей сверены с базой, сумка снова в деле. */
	static void reloaded(Player player)
	{
		RECOVERY.remove(player.getObjectId());
		RELOAD.remove(player.getObjectId());
	}

	private record Candidate(Location at, int score)
	{
	}

	/** Следующая точка пути. Когда точек больше нет, дело закончено или отменено. */
	interface Errand
	{
		Location next(Player player);

		default Location next(Player player, long remaining)
		{
			return next(player);
		}

		/** До точки не дойти. Бросить только эту цель и пересчитать остальные. {@code false} — похода больше нет. */
		default boolean reroute(Player player)
		{
			return false;
		}
	}

	final long visit;
	private final long until;
	/** При прерывании сохраняем результат до конца визита, чтобы не оплатить те же вещи ещё раз. */
	record Shopping(PhantomTemplate template, Map<Integer, Integer> unsold, String buy, String sell, List<String> receipts, java.util.concurrent.atomic.AtomicBoolean reached, java.util.concurrent.atomic.AtomicBoolean stock)
	{
		Shopping(PhantomTemplate template, Map<Integer, Integer> unsold, String buy, String sell, List<String> receipts)
		{
			this(template, unsold, buy, sell, receipts, new java.util.concurrent.atomic.AtomicBoolean(), new java.util.concurrent.atomic.AtomicBoolean());
		}

		void arrived()
		{
			reached.set(true);
		}

		boolean visited()
		{
			return reached.get();
		}

		/** Дела со складом клана сделаны у кладовщика. Второй раз за визит взнос не вносим. */
		void keeper()
		{
			stock.set(true);
		}

		boolean stocked()
		{
			return stock.get();
		}

		boolean fulfilled()
		{
			for (String line : receipts)
			{
				if ((sell != null) && line.equalsIgnoreCase("sold " + sell.strip()))
				{
					return true;
				}
				if (buy != null)
				{
					for (String name : buy.split(";"))
					{
						if (line.equalsIgnoreCase("bought " + name.strip()))
						{
							return true;
						}
					}
				}
			}
			return false;
		}
	}

	private final boolean shopping;
	private Location target;
	/** Место для ожидания выбираем один раз за визит: сразу или когда поход по делам закончен. */
	private boolean looked;
	private boolean triedRest;
	private boolean seated;
	private Errand errand;
	private long lastMove;

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_TOWN_STOPS || (PhantomCompat.MARKET_GEAR && (PhantomHuntersConfig.HUNTER_AUGMENT || PhantomHuntersConfig.HUNTER_TOWN_ERRANDS));
	}

	boolean walking(long now)
	{
		return (errand != null) && (target != null) && (shopping ? PhantomHuntersConfig.HUNTER_TOWN_ERRANDS : PhantomHuntersConfig.HUNTER_AUGMENT)
			&& (now - visit < (shopping ? SHOPPING_LIMIT : ERRAND_LIMIT));
	}

	boolean waiting(long now)
	{
		return walking(now) || ((now < until) && (target == null ? enabled() : PhantomHuntersConfig.HUNTER_TOWN_STOPS));
	}

	/** Идти больше некуда: похода нет, место для ожидания не нашлось или не требуется. */
	boolean idle()
	{
		return (target == null) && (errand == null) && !looking();
	}

	/** Поход сорвался или закончился, а место для ожидания ещё не выбирали. */
	private boolean looking()
	{
		return !looked && PhantomHuntersConfig.HUNTER_TOWN_STOPS;
	}

	PhantomTownStop(Player player, long visit, long until, long now, Shopping purchases)
	{
		this.visit = visit;
		this.until = until;
		RESERVED.removeIf(stop -> !stop.waiting(now));
		shopping = purchases != null;
		if (shopping && PhantomHuntersConfig.HUNTER_TOWN_ERRANDS)
		{
			errand = PhantomCompat.townErrands(player, purchases);
		}
		else if (!shopping && PhantomHuntersConfig.HUNTER_AUGMENT)
		{
			errand = PhantomCompat.gemTrip(player);
		}
		if (errand != null)
		{
			advance(player, now);
		}
		else
		{
			look(player, now);
		}
	}

	/** Дел по городу больше нет. До оформления остального можно отойти и присесть: срок прежний, до {@link #until}. */
	private void look(Player player, long now)
	{
		if (looking())
		{
			looked = true;
			target = choose(player, until - now);
			move(player, now);
		}
	}

	private void move(Player player, long now)
	{
		if (target != null)
		{
			RESERVED.add(this);
			lastMove = now;
			player.setRunning();
			player.getAI().setIntentionMoveTo(target);
		}
	}

	private void advance(Player player, long now)
	{
		RESERVED.remove(this);
		final long remaining = (shopping ? SHOPPING_LIMIT : ERRAND_LIMIT) - (now - visit);
		final Location next = remaining > 0 ? errand.next(player, remaining) : null;
		target = needsReload(player) ? null : next;
		if (target != null)
		{
			move(player, now);
			return;
		}
		// Раньше законченный поход держал место до конца визита, и с HunterTownStops охотник стоял столбом: ни остановки, ни прогулки.
		errand = null;
		if (!needsReload(player) && safe(player))
		{
			look(player, now);
		}
	}

	/** Проверяем место возле услуги, в том числе когда сам охотник ещё на другом конце города. */
	static boolean free(Player player, Npc npc, Location at)
	{
		for (PhantomTownStop stop : RESERVED)
		{
			if ((Math.abs(stop.target.getZ() - at.getZ()) <= FLOOR) && (Math.hypot(stop.target.getX() - at.getX(), stop.target.getY() - at.getY()) < SPACING))
			{
				return false;
			}
		}
		for (Player other : World.getVisibleObjectsInRange(npc, Player.class, 320))
		{
			if ((other != player) && (Math.abs(other.getZ() - at.getZ()) <= FLOOR) && (other.calculateDistance2D(at) < SPACING))
			{
				return false;
			}
		}
		for (Npc other : World.getVisibleObjectsInRange(npc, Npc.class, 450))
		{
			if ((other != npc) && (Math.abs(other.getZ() - at.getZ()) <= FLOOR) && (other.calculateDistance2D(at) < (other instanceof Teleporter ? 300 : SPACING)))
			{
				return false;
			}
		}
		return true;
	}

	static boolean safe(Player player)
	{
		return safe(player, false);
	}

	/** Вместе с пачкой разрешён только отдельный заход к менеджеру петов до сбора у гейткипера. */
	static boolean safe(Player player, boolean withPack)
	{
		return !player.isDead() && !player.isTeleporting() && !player.isInCombat() && !player.isAttackingNow()
			&& !player.isCastingNow() && !player.isInStoreMode() && !player.isInDuel() && !player.isInOlympiadMode()
			&& (withPack || !player.isInParty()) && !player.isMounted() && (player.getInstanceId() == 0)
			&& player.isInsideZone(ZoneId.PEACE) && PhantomCompat.isInTown(player);
	}

	/** Проверка до поиска угроз. Когда место не нашли или уже сели, повторный обход мира не нужен. */
	boolean arrived(Player player, long now)
	{
		if ((target == null) && (errand == null))
		{
			return looking();
		}
		return !triedRest && (target != null) && ((errand != null) || ((until - now) >= MIN_REST))
			&& (player.calculateDistance2D(target) <= 64) && (Math.abs(player.getZ() - target.getZ()) <= 64);
	}

	/** За время пути кто-то ещё мог встать на место. */
	void arrive(Player player, long now)
	{
		if (errand != null)
		{
			if (walking(now))
			{
				advance(player, now);
			}
			return;
		}
		if (target == null)
		{
			look(player, now);
			return;
		}
		triedRest = true;
		for (Player other : World.getVisibleObjectsInRange(player, Player.class, SPACING))
		{
			if ((other != player) && (Math.abs(player.getZ() - other.getZ()) <= FLOOR))
			{
				return;
			}
		}
		player.sitDown();
		seated = player.isSitting();
	}

	/** До ранних выходов из тика. При смене занятия или ключа встаём, только если сами усадили. */
	boolean finish(Player player, boolean waiting, long now)
	{
		// При прерывании или застревании не оформляем покупку на расстоянии и не держим городскую фазу.
		if ((errand != null) && (target != null) && (!walking(now) || !safe(player)
			|| (!player.isMoving() && !arrived(player, now) && (now - lastMove >= 6000))))
		{
			RESERVED.remove(this);
			target = null;
			// Застрял на дороге — теряет эту цель, а не весь поход. Бой, смена занятия и конец срока поход закрывают.
			if (waiting && (now - visit < (shopping ? SHOPPING_LIMIT : ERRAND_LIMIT)) && safe(player) && errand.reroute(player))
			{
				advance(player, now);
			}
			else
			{
				errand = null;
			}
		}
		if (!waiting)
		{
			RESERVED.remove(this);
		}
		if (seated)
		{
			if (!player.isSitting() || player.isDead() || player.isInStoreMode())
			{
				seated = false;
			}
			else if (!waiting || ((until - now) <= GET_UP) || !safe(player))
			{
				// При прерванной посадке standUp() ещё может быть недоступен. Повторим на следующем тике.
				player.standUp();
			}
		}
		return !waiting && !seated;
	}

	private static Location choose(Player player, long left)
	{
		// Оставляем запас до дел даже при медленном беге. Без поиска пути: только прямая по геодате.
		final int range = (int) Math.min(RANGE, (left - 4000) / 20);
		if (range < 350)
		{
			return null;
		}
		final List<Candidate> options = new ArrayList<>();
		final List<Location> occupied = new ArrayList<>();
		for (Player other : World.getVisibleObjectsInRange(player, Player.class, RANGE + 300))
		{
			occupied.add(new Location(other.getX(), other.getY(), other.getZ()));
		}
		for (PhantomTownStop stop : RESERVED)
		{
			occupied.add(stop.target);
		}
		final List<Npc> npcs = World.getVisibleObjectsInRange(player, Npc.class, RANGE + 300);
		for (Npc npc : npcs)
		{
			if (!npc.isSpawned() || (npc instanceof Teleporter) || (Math.abs(npc.getZ() - player.getZ()) > FLOOR))
			{
				continue;
			}
			// Кузнец бывает и тренером, и главой гильдии. Берём должность из шаблона датапака.
			final String title = npc.getTemplate().getTitle();
			if ((npc instanceof Warehouse) || (npc instanceof Merchant) || ((title != null) && title.endsWith("Blacksmith")))
			{
				final double angle = Math.atan2(player.getY() - npc.getY(), player.getX() - npc.getX());
				add(options, player, occupied, npcs, range, npc.getX(), npc.getY(), angle, 170, 0);
			}
		}
		// Свободное место на площади, в том числе когда до входа в магазин мешает пройти стена.
		final double turn = (player.getObjectId() & 63) * Math.PI / 32;
		for (int i = 0; i < 8; i++)
		{
			add(options, player, occupied, npcs, range, player.getX(), player.getY(), turn + (i * Math.PI / 4), Math.min(range - 1, 650), 1);
		}
		// На узкой улице до дальней точки может не быть прямого прохода.
		for (int i = 0; i < 4; i++)
		{
			add(options, player, occupied, npcs, range, player.getX(), player.getY(), turn + (i * Math.PI / 2), 400, 1);
		}
		options.sort(Comparator.comparingInt(Candidate::score));
		final GeoEngine geo = GeoEngine.getInstance();
		for (Candidate option : options)
		{
			final Location at = option.at();
			final int x = at.getX();
			final int y = at.getY();
			final int z = at.getZ();
			if ((ZoneManager.getInstance().getZone(x, y, z, PeaceZone.class) != null)
				&& PhantomCompat.canMoveToTarget(geo, player.getX(), player.getY(), player.getZ(), x, y, z, player.getInstanceId())
				&& PhantomCompat.canMoveToTarget(geo, x - 32, y, z, x + 32, y, z, player.getInstanceId())
				&& PhantomCompat.canMoveToTarget(geo, x, y - 32, z, x, y + 32, z, player.getInstanceId()))
			{
				return at;
			}
		}
		return null;
	}

	private static void add(List<Candidate> options, Player player, List<Location> occupied, List<Npc> npcs, int range, int baseX, int baseY, double angle, int radius, int score)
	{
		final int x = baseX + (int) (Math.cos(angle) * radius);
		final int y = baseY + (int) (Math.sin(angle) * radius);
		final double distance = Math.hypot(x - player.getX(), y - player.getY());
		if ((distance < 350) || (distance > range))
		{
			return;
		}
		final int z = GeoEngine.getInstance().getHeight(x, y, player.getZ());
		if (Math.abs(z - player.getZ()) > FLOOR)
		{
			return;
		}
		final Location at = new Location(x, y, z);
		for (Npc npc : npcs)
		{
			if ((Math.abs(z - npc.getZ()) <= FLOOR) && (npc.calculateDistance2D(at) < (npc instanceof Teleporter ? 300 : SPACING)))
			{
				return;
			}
		}
		for (Location other : occupied)
		{
			if (Math.abs(z - other.getZ()) > FLOOR)
			{
				continue;
			}
			final double gap = Math.hypot(x - other.getX(), y - other.getY());
			if (gap < SPACING)
			{
				return;
			}
			// Свободная площадь предпочтительнее толпы у магазина. При равном числе соседей выбираем услугу.
			if (gap <= 300)
			{
				score += 2;
			}
		}
		options.add(new Candidate(at, score));
	}
}
