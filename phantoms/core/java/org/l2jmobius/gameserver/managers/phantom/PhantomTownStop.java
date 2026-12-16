package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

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

/** Одна прогулка за время обычного ожидания городских дел. Решения и места живут только в тике охотников. */
final class PhantomTownStop
{
	private static final int SPACING = 96;
	private static final int RANGE = 1100;
	private static final int FLOOR = 160;
	// На H5 сесть и встать — по 2500 мс. На подъём оставляем ещё один тик с запасом.
	private static final long GET_UP = 5500;
	private static final long MIN_REST = 11000;
	/** Идущие к цели ещё не видны среди соседей. Не даём им назначить друг другу одну и ту же точку. */
	private static final List<PhantomTownStop> RESERVED = new ArrayList<>();

	private record Candidate(Location at, int score)
	{
	}

	final long visit;
	private final long until;
	private final Location target;
	private boolean triedRest;
	private boolean seated;

	PhantomTownStop(Player player, long visit, long until, long now)
	{
		this.visit = visit;
		this.until = until;
		RESERVED.removeIf(stop -> stop.until <= now);
		target = choose(player, until - now);
		if (target != null)
		{
			RESERVED.add(this);
			player.setRunning();
			player.getAI().setIntentionMoveTo(target);
		}
	}

	static boolean safe(Player player)
	{
		return !player.isDead() && !player.isTeleporting() && !player.isInCombat() && !player.isAttackingNow()
			&& !player.isCastingNow() && !player.isInStoreMode() && !player.isInDuel() && !player.isInOlympiadMode()
			&& !player.isInParty() && !player.isMounted() && (player.getInstanceId() == 0)
			&& player.isInsideZone(ZoneId.PEACE) && PhantomCompat.isInTown(player);
	}

	/** Проверка до поиска угроз. Когда место не нашли или уже сели, повторный обход мира не нужен. */
	boolean arrived(Player player, long now)
	{
		return !triedRest && (target != null) && ((until - now) >= MIN_REST)
			&& (player.calculateDistance2D(target) <= 64) && (Math.abs(player.getZ() - target.getZ()) <= 64);
	}

	/** За время пути кто-то ещё мог встать на место. */
	void rest(Player player)
	{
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
