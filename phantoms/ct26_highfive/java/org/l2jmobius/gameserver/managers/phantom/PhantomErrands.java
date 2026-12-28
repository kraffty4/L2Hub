// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.MapRegionData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Ask;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Reply;
import org.l2jmobius.gameserver.managers.phantom.PhantomErrandModel.Word;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Share;
import org.l2jmobius.gameserver.managers.phantom.PhantomTownRetail.Stall;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;

/**
 * L2Hub: поручения напарнику в чате (ключ {@code PhantomCompanionErrands}, High Five). «Сгоняй в Гиран за 5000 сосок B, дороже 30 за штуку не бери»:
 * берёт деньги, едет в город, идёт к торговцу, сверяет цену, покупает и возвращается с товаром и сдачей. Дороже предела — спрашивает и ждёт. «Отмена» — в любой момент, с отчётом.
 * <ul>
 * <li>Деньги и товар в пути лежат не в сумке напарника, а в базе: деньги — сделкой {@link PhantomEscrow}, товар — строкой {@code l2hub_errand}, которая появляется в одной фиксации с оплатой.
 * Поэтому обрыв на любом шаге ничего не теряет и не удваивает: после старта хозяин получает либо деньги, либо товар и сдачу.</li>
 * <li>В тике и в чате — только память. База — в рабочем потоке под {@link PhantomEscrow#DESK}.</li>
 * </ul>
 */
public final class PhantomErrands
{
	private static final Logger LOGGER = Logger.getLogger(PhantomErrands.class.getName());

	private static final String KIND = "errand";
	private static final String TABLE = "CREATE TABLE IF NOT EXISTS l2hub_errand (deal BIGINT NOT NULL PRIMARY KEY, owner INT NOT NULL, owner_name VARCHAR(45) NOT NULL, born VARCHAR(10) NOT NULL, companion VARCHAR(45) NOT NULL, item INT NOT NULL, goods BIGINT NOT NULL, spent BIGINT NOT NULL, created BIGINT NOT NULL, KEY by_owner (owner)) ENGINE=InnoDB";
	/** Сколько ждёт ответа на вопрос. */
	private static final long ANSWER_TIME = 180000;
	/** Дольше этого поручение не длится: деньги и купленное возвращаются. */
	private static final long LONGEST = 1200000;
	/** Запас для кассы: сделка закроется сама, если её забыли. */
	private static final long TERM = 7200000;
	private static final long PLAN_TIME = 15000;
	private static final long WALK_TIME = 120000;
	private static final long STUCK_TIME = 8000;
	private static final long CALM_TIME = 60000;
	private static final long RETRY = 10000;
	private static final long WORK_GAP = 30000;
	/** Рядом с хозяином: можно отдавать. */
	private static final int HAND_RANGE = 800;
	private static final int COUNTER = 70;

	private enum Stage
	{
		COUNT,
		LIMIT,
		PAY,
		GO,
		WALK,
		ASK,
		BUY,
		BACK,
		HAND
	}

	/** Где это продают. */
	private record Place(Npc gate, String town, ItemTemplate item, long price)
	{
	}

	/** Купленное и ещё не отданное, строка базы. */
	private record Goods(long deal, int owner, String born, String companion, int item, long count, long spent)
	{
	}

	/** Поля меняются под замком поручения; {@code busy} — им занят рабочий поток. */
	private static final class Errand
	{
		final int owner;
		final int companion;
		final Place place;
		final long started = System.currentTimeMillis();
		long count;
		long limit;
		final long total;
		Stage stage;
		long since = started;
		boolean busy;
		boolean cancelled;
		long deal;
		long held;
		long price;
		long goods;
		long spent;
		long retryAt;
		// Дорога к прилавку.
		boolean planned;
		boolean ready;
		boolean jumped;
		Stall stall;
		ArrayDeque<Location> route;
		long stepSince;

		Errand(Player owner, Player companion, Place place, Ask ask)
		{
			this.owner = owner.getObjectId();
			this.companion = companion.getObjectId();
			this.place = place;
			count = ask.count();
			limit = ask.limit();
			total = ask.total();
		}

		void go(Stage next)
		{
			stage = next;
			since = System.currentTimeMillis();
		}
	}

	private static final Map<Integer, Errand> ERRANDS = new ConcurrentHashMap<>();
	private static final AtomicBoolean WORKING = new AtomicBoolean();
	private static volatile boolean _ready;
	private static volatile boolean _absent;
	private static volatile long _nextWork;
	private static long _warned;
	static
	{
		PhantomEscrow.voice(KIND, paid -> String.format(PhantomText.tr("Вернулось с поручения: %s аден."), paid.amount()));
	}

	private PhantomErrands()
	{
	}

	static boolean enabled()
	{
		return PhantomPartyConfig.PHANTOM_COMPANION_ERRANDS && PhantomEscrow.supported();
	}

	// ---------- Разговор ----------

	/**
	 * Фраза хозяина в шёпоте, в пати или рядом.
	 * @param phantoms кто её слышит
	 * @param addressed кто назван по имени
	 * @return разобрались сами; иначе — обычный разговор
	 */
	static boolean onChat(Player speaker, Map<PhantomTemplate, Player> phantoms, Collection<PhantomTemplate> addressed, String text)
	{
		if (!enabled())
		{
			return false;
		}
		final List<Player> mine = new ArrayList<>();
		final Set<String> names = new LinkedHashSet<>();
		for (PhantomTemplate template : addressed.isEmpty() ? phantoms.keySet() : addressed)
		{
			final Player phantom = phantoms.get(template);
			if ((phantom != null) && !template.isHunter() && (template.getProfession() == null) && PhantomCompanionManager.getInstance().isOwner(speaker, template))
			{
				mine.add(phantom);
				names.addAll(template.getAliases());
			}
		}
		if (mine.isEmpty())
		{
			return false;
		}
		for (Player phantom : mine)
		{
			final Errand errand = ERRANDS.get(phantom.getObjectId());
			if ((errand != null) && (errand.owner == speaker.getObjectId()) && answer(errand, speaker, phantom, PhantomErrandModel.reply(text, names)))
			{
				return true;
			}
		}
		final Ask ask = PhantomErrandModel.parse(text, names);
		if (ask == null)
		{
			return false;
		}
		final Place place = find(ask, speaker);
		if (place == null)
		{
			if (!ask.sure())
			{
				return false;
			}
			say(mine.get(0), speaker, "Не знаю, у кого такое купить. Расходники и материалы у торговцев возьму, а остальное лучше сам.");
			return true;
		}
		// Без пати напарник стоит и ждёт приглашения: деньги отдать некому.
		final Player listener = mine.get(0);
		mine.removeIf(phantom -> !PhantomCompanionManager.getInstance().isPartiedWith(speaker, PhantomData.getInstance().getTemplate(phantom.getName())));
		if (mine.isEmpty())
		{
			say(listener, speaker, "Сначала возьми меня в пати.");
			return true;
		}
		// Лекарь нужнее рядом: без имени едет тот, кто бьёт.
		final Player courier = mine.stream().filter(phantom -> !ERRANDS.containsKey(phantom.getObjectId()) && !phantom.isDead()).min(Comparator.comparing((Player phantom) -> role(phantom) != PhantomTemplate.Role.DAMAGE).thenComparing(phantom -> role(phantom) == PhantomTemplate.Role.HEALER)).orElse(null);
		if (courier == null)
		{
			say(mine.get(0), speaker, "Я с прошлым поручением ещё не закончил. «Отмена» — и вернусь.");
			return true;
		}
		if (away(speaker))
		{
			say(courier, speaker, "Отсюда не уйти. Выйдем — сгоняю.");
			return true;
		}
		final Errand errand = new Errand(speaker, courier, place, ask);
		synchronized (errand)
		{
			if (ERRANDS.putIfAbsent(errand.companion, errand) != null)
			{
				return true;
			}
			proceed(errand, speaker, courier);
		}
		return true;
	}

	private static PhantomTemplate.Role role(Player phantom)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		return template == null ? null : template.getRole();
	}

	/** Из инстанса, с олимпиады, ивента и осады напарника не отпустить, и обратно он туда не попадёт. */
	private static boolean away(Player owner)
	{
		return (owner.getInstanceId() != 0) || owner.isInOlympiadMode() || owner.isOnEvent() || owner.isInSiege() || owner.isInDuel();
	}

	private static void say(Player phantom, Player owner, String line, Object... args)
	{
		PhantomCompanionManager.whisper(phantom, owner, PhantomSpeech.format(line, args));
	}

	private static String goods(Errand errand)
	{
		return errand.place.item.getName();
	}

	/** Сколько штук хозяин ещё поднимет по весу. */
	private static long carries(Player owner, ItemTemplate item)
	{
		return item.getWeight() <= 0 ? Long.MAX_VALUE : Math.max(0, owner.getMaxLoad() - owner.getCurrentLoad()) / item.getWeight();
	}

	private static String town(Errand errand)
	{
		return PhantomSpeech.en() ? errand.place.town : PhantomErrandModel.spoken(errand.place.town);
	}

	/** Чего не хватает — спросить; всё ясно — взять деньги. */
	private static void proceed(Errand errand, Player owner, Player phantom)
	{
		if ((errand.count == 0) && (errand.total == 0))
		{
			errand.go(Stage.COUNT);
			say(phantom, owner, "%s — сколько штук брать?", goods(errand));
			return;
		}
		if ((errand.limit == 0) && (errand.total == 0))
		{
			errand.go(Stage.LIMIT);
			say(phantom, owner, "%s сейчас по %s. Дороже скольки за штуку не брать?", goods(errand), errand.place.price);
			return;
		}
		if (errand.count > carries(owner, errand.place.item))
		{
			ERRANDS.remove(errand.companion, errand);
			say(phantom, owner, "%s шт. ты не унесёшь: места по весу на %s.", errand.count, carries(owner, errand.place.item));
			return;
		}
		final long amount = PhantomErrandModel.advance(errand.count, errand.limit, errand.total);
		if ((amount <= 0) || (amount > owner.getAdena()))
		{
			ERRANDS.remove(errand.companion, errand);
			say(phantom, owner, amount < 0 ? "Столько аден ни у кого нет." : "На это нужно %s аден, а у тебя столько нет.", amount);
			return;
		}
		errand.go(Stage.PAY);
		job(errand, () -> pay(errand, owner, phantom, amount));
	}

	/** @return это было про поручение */
	private static boolean answer(Errand errand, Player owner, Player phantom, Reply reply)
	{
		synchronized (errand)
		{
			if (ERRANDS.get(errand.companion) != errand)
			{
				return false;
			}
			if (reply.word() == Word.CANCEL)
			{
				cancel(errand, owner, phantom);
				return true;
			}
			if (reply.word() == Word.STATUS)
			{
				status(errand, owner, phantom);
				return true;
			}
			if (errand.busy)
			{
				return false;
			}
			final boolean yes = (reply.word() == Word.YES) || reply.any();
			switch (errand.stage)
			{
				case COUNT:
				{
					if ((reply.number() > 0) && (reply.number() <= PhantomErrandModel.MAX_COUNT))
					{
						errand.count = reply.number();
						proceed(errand, owner, phantom);
						return true;
					}
					break;
				}
				case LIMIT:
				{
					if ((reply.number() > 0) || yes)
					{
						errand.limit = reply.number() > 0 ? reply.number() : errand.place.price;
						proceed(errand, owner, phantom);
						return true;
					}
					break;
				}
				case ASK:
				{
					if (reply.refuses(errand.price))
					{
						cancel(errand, owner, phantom);
						return true;
					}
					if ((reply.number() > 0) && (reply.number() < errand.price))
					{
						say(phantom, owner, "По %s не отдают, тут %s. Брать?", reply.number(), errand.price);
						return true;
					}
					if ((reply.number() > 0) || yes)
					{
						errand.limit = errand.price;
						errand.go(Stage.BUY);
						final long need = errand.total > 0 ? 0 : (errand.count * errand.price) - errand.held;
						if (need > 0)
						{
							job(errand, () -> add(errand, owner, phantom, need));
						}
						return true;
					}
					break;
				}
				default:
				{
					return false;
				}
			}
			if (reply.word() == Word.NO)
			{
				cancel(errand, owner, phantom);
				return true;
			}
			return false;
		}
	}

	private static void cancel(Errand errand, Player owner, Player phantom)
	{
		if ((errand.stage == Stage.COUNT) || (errand.stage == Stage.LIMIT))
		{
			ERRANDS.remove(errand.companion, errand);
			say(phantom, owner, "Ладно, никуда не еду.");
		}
		else if (errand.goods > 0)
		{
			say(phantom, owner, "Поздно, уже купил: %s, %s шт. за %s. Несу, сдачи %s.", goods(errand), errand.goods, errand.spent, errand.held);
		}
		else if (errand.busy)
		{
			errand.cancelled = true;
			say(phantom, owner, "Понял, сворачиваюсь.");
		}
		else
		{
			errand.cancelled = true;
			errand.go(Stage.BACK);
			say(phantom, owner, "Понял, отбой. Ничего не потратил, возвращаю все %s.", errand.held);
		}
	}

	private static void status(Errand errand, Player owner, Player phantom)
	{
		switch (errand.stage)
		{
			case COUNT -> say(phantom, owner, "%s — сколько штук брать?", goods(errand));
			case LIMIT -> say(phantom, owner, "%s сейчас по %s. Дороже скольки за штуку не брать?", goods(errand), errand.place.price);
			case ASK -> say(phantom, owner, "Стою у прилавка: %s тут по %s, а ты говорил до %s. Брать?", goods(errand), errand.price, errand.limit);
			case BACK, HAND ->
			{
				if (errand.goods > 0)
				{
					say(phantom, owner, "Купил: %s, %s шт. за %s. Сдачи %s, возвращаюсь.", goods(errand), errand.goods, errand.spent, errand.held);
				}
				else
				{
					say(phantom, owner, "Ничего не купил, возвращаюсь с деньгами: %s.", errand.held);
				}
			}
			default -> say(phantom, owner, "Ещё не купил, я в пути: %s. При мне %s аден.", goods(errand), errand.held);
		}
	}

	// ---------- Что и где ----------

	private static Place find(Ask ask, Player owner)
	{
		final List<Npc> gates = new ArrayList<>(PhantomGates.towns());
		gates.sort(Comparator.comparingDouble(owner::calculateDistance2D));
		final Set<String> seen = new LinkedHashSet<>();
		for (Npc gate : gates)
		{
			final String town = MapRegionData.getInstance().getClosestTownName(gate);
			if (((ask.town() != null) && !town.toLowerCase().contains(ask.town())) || !seen.add(town))
			{
				continue;
			}
			final Map<Integer, Long> shelf = PhantomTownRetail.catalog(PhantomTownRetail.stalls(gate));
			final int id = pick(ask, owner, shelf);
			if (id != 0)
			{
				return new Place(gate, town, ItemData.getInstance().getTemplate(id), shelf.get(id));
			}
			// «Возьми …» без «купи»: искать непонятное слово по всему миру незачем.
			if (!ask.sure())
			{
				break;
			}
		}
		return null;
	}

	/** Первое из подходящего, что в этом городе есть на прилавках. */
	private static int pick(Ask ask, Player owner, Map<Integer, Long> shelf)
	{
		final var weapon = owner.getActiveWeaponItem();
		final int grade = ask.grade() >= 0 ? ask.grade() : weapon == null ? 0 : weapon.getCrystalType().getLevel();
		final int[] ids = switch (ask.goods())
		{
			case HEALING -> new int[] { PhantomHunterOutfit.potionId(owner), 1539, 1061, 1060 };
			case MANA -> new int[] { 728, 10153, 726 };
			case CP -> new int[] { 5591, 5592 };
			case HASTE -> new int[] { 734, 1374 };
			case ALACRITY -> new int[] { 735, 1375 };
			case ESCAPE -> new int[] { 736, 1538 };
			case RESURRECTION -> new int[] { 737, 3936 };
			case NAMED -> new int[0];
			default -> new int[] { ask.goods().id(grade) };
		};
		for (int id : ids)
		{
			if (suits(id, shelf))
			{
				return id;
			}
		}
		if (ask.goods() == PhantomErrandModel.Goods.NAMED)
		{
			final PhantomMarketQuery query = new PhantomMarketQuery(true, ask.name(), 0, 0);
			for (int id : shelf.keySet())
			{
				final ItemTemplate item = ItemData.getInstance().getTemplate(id);
				if ((item != null) && query.matches(id, item.getName(), 1) && suits(id, shelf))
				{
					return id;
				}
			}
		}
		return 0;
	}

	private static boolean suits(int id, Map<Integer, Long> shelf)
	{
		final ItemTemplate item = shelf.getOrDefault(id, 0L) > 0 ? ItemData.getInstance().getTemplate(id) : null;
		return (item != null) && item.isStackable() && (id != 57);
	}

	// ---------- Дорога ----------

	/**
	 * Тик напарника: он жив, в пати с хозяином и не в телепорте.
	 * @return занят поручением: за хозяином не идёт и не дерётся
	 */
	static boolean drive(Player phantom, Player owner, long now)
	{
		final Errand errand = ERRANDS.get(phantom.getObjectId());
		if ((errand == null) || (errand.owner != owner.getObjectId()))
		{
			return false;
		}
		synchronized (errand)
		{
			if ((errand.stage == Stage.COUNT) || (errand.stage == Stage.LIMIT))
			{
				if ((now - errand.since) > ANSWER_TIME)
				{
					ERRANDS.remove(errand.companion, errand);
				}
				return false;
			}
			if (errand.busy)
			{
				return (errand.stage != Stage.PAY) && (errand.stage != Stage.HAND);
			}
			switch (errand.stage)
			{
				case GO:
				{
					return leave(errand, phantom, owner, now);
				}
				case WALK:
				{
					walk(errand, phantom, owner, now);
					return true;
				}
				case ASK:
				{
					if ((now - errand.since) > ANSWER_TIME)
					{
						say(phantom, owner, "Не дождался ответа — не беру. Везу деньги обратно.");
						errand.go(Stage.BACK);
					}
					return true;
				}
				case BUY:
				{
					if (now >= errand.retryAt)
					{
						job(errand, () -> buy(errand, owner, phantom));
					}
					return true;
				}
				case BACK:
				{
					if (phantom.calculateDistance2D(owner) > HAND_RANGE)
					{
						if (away(owner) || owner.isDead())
						{
							return true;
						}
						phantom.abortCast();
						phantom.stopMove(null);
						phantom.teleToLocation(new Location(owner.getX(), owner.getY(), owner.getZ(), owner.getHeading()), true);
					}
					errand.go(Stage.HAND);
					return true;
				}
				case HAND:
				{
					if (phantom.calculateDistance2D(owner) > HAND_RANGE)
					{
						errand.go(Stage.BACK);
						return true;
					}
					if (now >= errand.retryAt)
					{
						job(errand, () -> hand(errand, owner, phantom));
					}
					return false;
				}
				default:
				{
					return false;
				}
			}
		}
	}

	private static boolean leave(Errand errand, Player phantom, Player owner, long now)
	{
		if (phantom.isInCombat() || phantom.isCastingNow() || owner.isInCombat())
		{
			// Посреди драки не бросает.
			if ((now - errand.since) > CALM_TIME)
			{
				say(phantom, owner, "Пока дерёмся, никуда не уеду. Позови потом.");
				errand.go(Stage.HAND);
			}
			return false;
		}
		if (phantom.isSitting())
		{
			phantom.standUp();
			return true;
		}
		if (phantom.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(phantom);
		}
		phantom.abortAttack();
		phantom.setTarget(null);
		errand.planned = errand.ready = errand.jumped = false;
		phantom.teleToLocation(PhantomGates.stand(phantom, errand.place.gate), false);
		errand.go(Stage.WALK);
		return true;
	}

	private static void walk(Errand errand, Player phantom, Player owner, long now)
	{
		if (!errand.planned)
		{
			errand.planned = true;
			ThreadPool.execute(() -> plan(errand, phantom));
			return;
		}
		if (!errand.ready)
		{
			if ((now - errand.since) > PLAN_TIME)
			{
				giveUp(errand, phantom, owner);
			}
			return;
		}
		if (errand.stall == null)
		{
			giveUp(errand, phantom, owner);
			return;
		}
		final Npc npc = errand.stall.npc();
		final boolean here = (errand.route == null) || errand.route.isEmpty();
		if (here && phantom.isInsideRadius3D(npc, Npc.INTERACTION_DISTANCE))
		{
			phantom.stopMove(null);
			arrive(errand, phantom, owner);
			return;
		}
		if (here || ((now - errand.stepSince) > STUCK_TIME) || ((now - errand.since) > WALK_TIME))
		{
			// Дороги нет или застрял: как живой — через телепорт к прилавку, один раз.
			if (errand.jumped)
			{
				giveUp(errand, phantom, owner);
				return;
			}
			errand.jumped = true;
			errand.route = null;
			phantom.teleToLocation(counter(phantom, npc), false);
			return;
		}
		while (!errand.route.isEmpty() && (phantom.calculateDistance2D(errand.route.peekFirst()) <= 24))
		{
			errand.route.removeFirst();
			errand.stepSince = now;
		}
		final Location next = errand.route.peekFirst();
		if ((next != null) && !phantom.isMoving())
		{
			phantom.setRunning();
			phantom.getAI().setIntentionMoveTo(next);
		}
	}

	private static Location counter(Player phantom, Npc npc)
	{
		final double angle = Math.atan2(phantom.getY() - npc.getY(), phantom.getX() - npc.getX());
		final int x = npc.getX() + (int) (Math.cos(angle) * COUNTER);
		final int y = npc.getY() + (int) (Math.sin(angle) * COUNTER);
		return new Location(x, y, GeoEngine.getInstance().getHeight(x, y, npc.getZ()));
	}

	/** Самый дешёвый прилавок города и дорога к нему. Поиск дороги долгий, поэтому не в тике. */
	private static void plan(Errand errand, Player phantom)
	{
		Stall best = null;
		ArrayDeque<Location> route = new ArrayDeque<>();
		try
		{
			long price = Long.MAX_VALUE;
			for (Stall stall : PhantomTownRetail.stalls(errand.place.gate))
			{
				final long unit = stall.unit(errand.place.item.getId());
				if ((unit > 0) && (unit < price))
				{
					best = stall;
					price = unit;
				}
			}
			if ((best != null) && !PhantomGemTrip.path(phantom, best.npc(), true, route))
			{
				route = null;
			}
		}
		catch (RuntimeException e)
		{
			LOGGER.warning("PhantomErrands: no way for " + phantom.getName() + ". " + e);
			route = null;
		}
		synchronized (errand)
		{
			errand.stall = best;
			errand.route = route;
			errand.stepSince = System.currentTimeMillis();
			errand.ready = true;
		}
	}

	private static void giveUp(Errand errand, Player phantom, Player owner)
	{
		say(phantom, owner, "Не нашёл, у кого тут купить %s. Возвращаюсь с деньгами.", goods(errand));
		errand.go(Stage.BACK);
	}

	/** У прилавка: цена могла измениться, пока шёл. */
	private static void arrive(Errand errand, Player phantom, Player owner)
	{
		errand.price = errand.stall.open() ? errand.stall.unit(errand.place.item.getId()) : 0;
		if (errand.price <= 0)
		{
			giveUp(errand, phantom, owner);
		}
		else if ((errand.limit > 0) && (errand.price > errand.limit))
		{
			errand.go(Stage.ASK);
			say(phantom, owner, "Стою у прилавка: %s тут по %s, а ты говорил до %s. Брать?", goods(errand), errand.price, errand.limit);
		}
		else
		{
			errand.go(Stage.BUY);
		}
	}

	// ---------- Деньги и товар: рабочий поток ----------

	@FunctionalInterface
	private interface Step
	{
		void run() throws SQLException;
	}

	/** Один шаг с базой. Не ответила — повтор на следующем тике: каждый шаг сначала смотрит, что уже записано. */
	private static void job(Errand errand, Step step)
	{
		errand.busy = true;
		ThreadPool.execute(() ->
		{
			synchronized (PhantomEscrow.DESK)
			{
				try
				{
					open();
					step.run();
				}
				catch (SQLException | RuntimeException e)
				{
					warn(e);
					synchronized (errand)
					{
						errand.retryAt = System.currentTimeMillis() + RETRY;
						if (errand.stage == Stage.PAY)
						{
							// Взял ли деньги — неизвестно: проход разберётся и вернёт.
							ERRANDS.remove(errand.companion, errand);
							_nextWork = 0;
						}
					}
				}
				finally
				{
					synchronized (errand)
					{
						errand.busy = false;
					}
				}
			}
		});
	}

	private static void warn(Exception e)
	{
		final long now = System.currentTimeMillis();
		if (now >= _warned)
		{
			_warned = now + 300000;
			PhantomEscrow.warn("errands", e);
		}
	}

	private static void open() throws SQLException
	{
		if (!_ready)
		{
			PhantomEscrow.create(TABLE);
			_absent = false;
			_ready = true;
		}
	}

	private static Deal deal(int companion) throws SQLException
	{
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			if (deal.subject() == companion)
			{
				return deal;
			}
		}
		return null;
	}

	private static void pay(Errand errand, Player owner, Player phantom, long amount) throws SQLException
	{
		final long now = System.currentTimeMillis();
		// Сделка этого напарника с прошлого раза: её деньги — прежнему хозяину, а не в новую покупку.
		final Deal old = deal(errand.companion);
		if (old != null)
		{
			PhantomEscrow.settle(old.id(), null, true, now);
		}
		final boolean held = PhantomEscrow.hold(owner, amount, KIND, errand.companion, phantom.getName(), now + TERM, now);
		final Deal deal = deal(errand.companion);
		if (!held || (deal == null))
		{
			ERRANDS.remove(errand.companion, errand);
			if (deal != null)
			{
				PhantomEscrow.settle(deal.id(), null, true, now);
			}
			say(phantom, owner, "Не вышло взять деньги. Закрой обмен или лавку и повтори.");
			return;
		}
		synchronized (errand)
		{
			errand.deal = deal.id();
			errand.held = deal.total();
			errand.go(errand.cancelled ? Stage.HAND : Stage.GO);
			if (!errand.cancelled)
			{
				say(phantom, owner, "Взял %s аден. Куплю в %s: %s.", errand.held, town(errand), goods(errand));
			}
		}
		LOGGER.info("PhantomErrands: " + phantom.getName() + " takes " + deal.total() + " adena of " + owner.getName() + " to buy " + (errand.count > 0 ? errand.count + " " : "") + goods(errand) + " in " + errand.place.town + (errand.limit > 0 ? ", up to " + errand.limit + " each." : "."));
	}

	/** Хозяин согласился на цену выше: добрать недостающее. Не хватило — купит, на сколько хватит. */
	private static void add(Errand errand, Player owner, Player phantom, long need) throws SQLException
	{
		final long now = System.currentTimeMillis();
		final boolean added = (need <= owner.getAdena()) && PhantomEscrow.hold(owner, need, KIND, errand.companion, phantom.getName(), now + TERM, now);
		final Deal deal = deal(errand.companion);
		synchronized (errand)
		{
			errand.held = (deal == null) || (deal.id() != errand.deal) ? 0 : deal.total();
			if (!added)
			{
				say(phantom, owner, "Добавить не вышло, возьму на сколько хватит: %s.", errand.held);
			}
		}
	}

	private static void buy(Errand errand, Player owner, Player phantom) throws SQLException
	{
		final long now = System.currentTimeMillis();
		final int id = errand.place.item.getId();
		// Прошлая попытка могла записаться, а ответ — потеряться.
		Goods bought = bought(errand.deal);
		if (bought == null)
		{
			final long price = errand.stall.open() ? errand.stall.unit(id) : 0;
			final long count = Math.min(carries(owner, errand.place.item), PhantomErrandModel.affordable(errand.count, price, errand.held));
			if (errand.cancelled || (price != errand.price) || (count <= 0))
			{
				synchronized (errand)
				{
					if (!errand.cancelled && (price > 0) && (count > 0))
					{
						// Цена сменилась у самого прилавка: сверить с пределом заново.
						errand.go(Stage.WALK);
						return;
					}
					if (!errand.cancelled)
					{
						say(phantom, owner, "Ничего не взял: цена %s, при мне %s аден, а унесёшь ты %s шт. Возвращаюсь.", price, errand.held, carries(owner, errand.place.item));
					}
					errand.go(Stage.BACK);
				}
				return;
			}
			final long cost = price * count;
			final Npc npc = errand.stall.npc();
			final String companion = phantom.getName();
			final long paid = PhantomEscrow.settle(errand.deal, (con, total) -> cost <= total ? List.of(new Share(PhantomEscrow.SHOP, npc.getName(), cost)) : List.of(), false, now, con ->
			{
				final String born = PhantomEscrow.born(con, errand.owner);
				PhantomEscrow.check(born != null, "no such owner");
				PhantomEscrow.check(PhantomEscrow.update(con, "INSERT INTO l2hub_errand (deal,owner,owner_name,born,companion,item,goods,spent,created) VALUES (?,?,?,?,?,?,?,?,?)", errand.deal, errand.owner, owner.getName(), born, companion, id, count, cost, now) == 1, "the goods are not recorded");
			});
			if (paid == cost)
			{
				errand.stall.tax(cost);
				bought = bought(errand.deal);
				LOGGER.info("PhantomErrands: " + companion + " buys " + count + " " + goods(errand) + " from " + npc.getName() + " for " + cost + " adena of " + owner.getName() + ".");
			}
		}
		final Deal deal = deal(errand.companion);
		synchronized (errand)
		{
			if (bought != null)
			{
				errand.goods = bought.count;
				errand.spent = bought.spent;
			}
			errand.held = (deal == null) || (deal.id() != errand.deal) ? 0 : deal.total();
			errand.go(Stage.BACK);
		}
	}

	/** Рядом с хозяином: товар ему в сумку, остаток денег — следом. */
	private static void hand(Errand errand, Player owner, Player phantom) throws SQLException
	{
		final Goods goods = bought(errand.deal);
		if ((goods != null) && !give(owner, goods))
		{
			synchronized (errand)
			{
				if (errand.retryAt == 0)
				{
					say(phantom, owner, "Не могу отдать: освободи сумку, у меня %s, %s шт.", goods(errand), goods.count);
				}
				errand.retryAt = System.currentTimeMillis() + RETRY;
			}
			return;
		}
		PhantomEscrow.settle(errand.deal, null, true, System.currentTimeMillis());
		ERRANDS.remove(errand.companion, errand);
		if (goods != null)
		{
			say(phantom, owner, "Держи: %s, %s шт. по %s. Потратил %s, сдачи %s.", goods(errand), goods.count, goods.spent / goods.count, goods.spent, errand.held);
		}
		PhantomEscrow.tell(PhantomEscrow.payOut(System.currentTimeMillis()));
	}

	private static Goods bought(long deal) throws SQLException
	{
		for (Goods goods : goods())
		{
			if (goods.deal == deal)
			{
				return goods;
			}
		}
		return null;
	}

	private static List<Goods> goods() throws SQLException
	{
		final List<Goods> list = new ArrayList<>();
		PhantomEscrow.run(con ->
		{
			list.clear();
			try (PreparedStatement ps = PhantomEscrow.prepare(con, "SELECT deal,owner,born,companion,item,goods,spent FROM l2hub_errand ORDER BY deal");
				ResultSet rs = ps.executeQuery())
			{
				while (rs.next())
				{
					list.add(new Goods(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getLong(6), rs.getLong(7)));
				}
			}
		});
		return list;
	}

	/** Товар и строка о нём — одной фиксацией, поэтому дважды не отдать. */
	private static boolean give(Player owner, Goods goods)
	{
		final var bag = owner.getInventory();
		if (!PhantomEscrow.ready() || !PhantomEscrow.present(owner) || !bag.validateWeightByItemId(goods.item, goods.count) || ((bag.getItemByItemId(goods.item) == null) && !bag.validateCapacityByItemId(goods.item, goods.count)))
		{
			return false;
		}
		final boolean given = PhantomTownLedger.goods(owner, goods.item, goods.count, con ->
		{
			PhantomEscrow.check(goods.born.equals(PhantomEscrow.born(con, goods.owner)), "another character");
			PhantomEscrow.check(PhantomEscrow.update(con, "DELETE FROM l2hub_errand WHERE deal=? AND owner=? AND goods=?", goods.deal, goods.owner, goods.count) == 1, "already given");
		});
		if (given)
		{
			LOGGER.info("PhantomErrands: " + goods.companion + " gives " + owner.getName() + " " + goods.count + " of item " + goods.item + ".");
		}
		return given;
	}

	// ---------- Обрывы ----------

	/** Раз в 10 с: брошенные поручения и проход кассы. Работает и при выключенном ключе, пока в базе что-то лежит. */
	static void control(long now)
	{
		if (!PhantomEscrow.supported() || (_absent && !enabled()))
		{
			return;
		}
		for (Errand errand : ERRANDS.values())
		{
			synchronized (errand)
			{
				final Player phantom = World.getPlayer(errand.companion);
				final Player owner = World.getPlayer(errand.owner);
				final PhantomTemplate template = phantom == null ? null : PhantomData.getInstance().getTemplate(phantom.getName());
				if (!errand.busy && (!enabled() || (template == null) || (owner == null) || !PhantomCompanionManager.getInstance().isOwner(owner, template) || !PhantomCompanionManager.getInstance().isPartiedWith(owner, template) || ((now - errand.started) > LONGEST)))
				{
					// Напарника отпустили или выгнали из пати, хозяин вышел или всё затянулось: деньги и купленное отдаст проход.
					ERRANDS.remove(errand.companion, errand);
					_nextWork = 0;
				}
			}
		}
		if ((now >= _nextWork) && WORKING.compareAndSet(false, true))
		{
			_nextWork = now + WORK_GAP;
			ThreadPool.execute(() ->
			{
				synchronized (PhantomEscrow.DESK)
				{
					try
					{
						pass(now);
					}
					catch (SQLException | RuntimeException e)
					{
						warn(e);
					}
					finally
					{
						WORKING.set(false);
					}
				}
			});
		}
	}

	private static void pass(long now) throws SQLException
	{
		if (!_ready)
		{
			if (!enabled() && !PhantomEscrow.exists())
			{
				_absent = true;
				return;
			}
			open();
			// Персонажа удалили — отдавать некому.
			for (Goods goods : goods())
			{
				PhantomEscrow.run(con ->
				{
					if (!goods.born.equals(PhantomEscrow.born(con, goods.owner)))
					{
						PhantomEscrow.update(con, "DELETE FROM l2hub_errand WHERE deal=?", goods.deal);
						LOGGER.info("PhantomErrands: the owner of " + goods.count + " of item " + goods.item + " no longer exists.");
					}
				});
			}
		}
		for (Deal deal : PhantomEscrow.open(KIND))
		{
			final Errand errand = ERRANDS.get(deal.subject());
			if (((errand == null) || (errand.deal != deal.id())) && (PhantomEscrow.settle(deal.id(), null, true, now) >= 0))
			{
				LOGGER.info("PhantomErrands: the errand of " + deal.name() + " is over, " + deal.total() + " adena go back.");
			}
		}
		for (Goods goods : goods())
		{
			final Player owner = ERRANDS.values().stream().anyMatch(errand -> errand.deal == goods.deal) ? null : World.getPlayer(goods.owner);
			if ((owner != null) && give(owner, goods) && !PhantomManager.getInstance().isPhantom(owner))
			{
				owner.sendMessage(String.format(PhantomText.tr("%s передал покупку: %s, %s шт."), goods.companion, ItemData.getInstance().getTemplate(goods.item).getName(), goods.count));
			}
		}
		PhantomEscrow.tell(PhantomEscrow.payOut(now));
	}

	// ---------- Мозгам ----------

	/** @return чем занят, для мозгов; {@code null} — поручения нет */
	static String activity(Player phantom)
	{
		final Errand errand = ERRANDS.get(phantom.getObjectId());
		if ((errand == null) || (errand.stage == Stage.COUNT) || (errand.stage == Stage.LIMIT) || (errand.stage == Stage.PAY))
		{
			return null;
		}
		return (errand.goods > 0 ? "купил по поручению хозяина и несёт ему: " : "по поручению хозяина едет купить: ") + goods(errand) + ", город " + errand.place.town;
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = ERRAND}, только на копии базы. Хозяина играет охотник с деньгами: покупка по цене, отказ и согласие на цене выше предела, отмена в пути, отпущенный напарник. Адены и товар сверяются до штуки.
	 */
	static void selfTest(List<Player> online)
	{
		ThreadPool.execute(() -> runSelfTest(online));
	}

	private static void runSelfTest(List<Player> online)
	{
		final String tag = "SelfTest ERRAND: ";
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		final List<String> failed = new ArrayList<>();
		int ok = 0;
		final Player boss = online.stream().filter(player -> !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInCombat() && !player.isInStoreMode() && (player.getAdena() > 300000) && PhantomEscrow.present(player)).findFirst().orElse(null);
		if (boss == null)
		{
			LOGGER.info(tag + "done: 0 ok, 1 wrong. [нет свободного охотника с деньгами]");
			return;
		}
		PhantomFavors.getInstance().freeze(boss);
		boss.stopMove(null);
		boss.setTarget(null);
		PhantomTemplate template = null;
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			for (PhantomTemplate candidate : PhantomData.getInstance().getCompanions())
			{
				if ((PhantomManager.getInstance().getPhantom(candidate) == null) && (PhantomUi.handle(boss, "summon", candidate.getName()) == null))
				{
					template = candidate;
					break;
				}
			}
			final PhantomTemplate mate = template;
			if ((mate == null) || !until(() -> (PhantomManager.getInstance().getPhantom(mate) != null) && PhantomManager.getInstance().getPhantom(mate).isInParty(), 20000))
			{
				failed.add("не позвать напарника");
				return;
			}
			final Player phantom = PhantomManager.getInstance().getPhantom(mate);
			final int id = 1463;
			final long price = find(PhantomErrandModel.parse("купи 100 сосок d", List.of()), boss).price;

			long purse = boss.getAdena();
			long bag = boss.getInventory().getInventoryItemCount(id, -1);
			boolean heard = onChat(boss, Map.of(mate, phantom), List.of(), "сгоняй в гиран за 500 сосок d, дороже " + (price * 2) + " не бери");
			boolean over = heard && until(() -> ERRANDS.isEmpty(), 240000);
			final long spent = purse - boss.getAdena();
			ok += check(failed, over && (boss.getInventory().getInventoryItemCount(id, -1) == (bag + 500)) && (spent > 0) && ((spent % 500) == 0) && (spent <= (price * 1000)), "1. купил 500: потрачено " + spent + ", сосок " + (boss.getInventory().getInventoryItemCount(id, -1) - bag) + ", расстояние до хозяина " + (int) phantom.calculateDistance2D(boss));

			purse = boss.getAdena();
			bag = boss.getInventory().getInventoryItemCount(id, -1);
			onChat(boss, Map.of(mate, phantom), List.of(), "купи 100 сосок d по 1");
			boolean asks = until(() -> stage(phantom) == Stage.ASK, 180000);
			onChat(boss, Map.of(mate, phantom), List.of(), "нет");
			over = until(() -> ERRANDS.isEmpty(), 60000);
			ok += check(failed, asks && over && (boss.getAdena() == purse) && (boss.getInventory().getInventoryItemCount(id, -1) == bag), "2. дороже предела — спросил, «нет»: адены " + (boss.getAdena() - purse));

			onChat(boss, Map.of(mate, phantom), List.of(), "купи 100 сосок d по 1");
			asks = until(() -> stage(phantom) == Stage.ASK, 180000);
			onChat(boss, Map.of(mate, phantom), List.of(), "да");
			over = until(() -> ERRANDS.isEmpty(), 60000);
			ok += check(failed, asks && over && (boss.getInventory().getInventoryItemCount(id, -1) == (bag + 100)) && (boss.getAdena() < purse), "3. «да» — доплатил и привёз 100: потрачено " + (purse - boss.getAdena()));

			purse = boss.getAdena();
			bag = boss.getInventory().getInventoryItemCount(id, -1);
			onChat(boss, Map.of(mate, phantom), List.of(), "купи 100 сосок d, не дороже " + (price * 2));
			final boolean left = until(() -> stage(phantom) == Stage.WALK, 60000);
			final long inEscrow = purse - boss.getAdena();
			onChat(boss, Map.of(mate, phantom), List.of(), "отмена");
			over = until(() -> ERRANDS.isEmpty(), 60000);
			ok += check(failed, left && (inEscrow == (price * 200)) && over && (boss.getAdena() == purse) && (boss.getInventory().getInventoryItemCount(id, -1) == bag), "4. отмена в пути: в кассе было " + inEscrow + ", вернулось всё " + (boss.getAdena() == purse));

			onChat(boss, Map.of(mate, phantom), List.of(), "купи 100 сосок d, не дороже " + (price * 2));
			until(() -> stage(phantom) == Stage.WALK, 60000);
			PhantomUi.handle(boss, "dismiss", mate.getName());
			final long before = purse;
			over = until(() -> ERRANDS.isEmpty() && (boss.getAdena() == before), 90000);
			ok += check(failed, over, "5. напарника отпустили в пути — деньги вернулись: " + (boss.getAdena() - purse));
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
		}
		catch (RuntimeException e)
		{
			failed.add("ошибка " + e);
			LOGGER.warning(tag + e);
		}
		finally
		{
			PhantomUi.handle(boss, "dismiss", template == null ? "" : template.getName());
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			PhantomFavors.getInstance().unfreeze(boss);
			LOGGER.info(tag + "done: " + ok + " ok, " + failed.size() + " wrong." + (failed.isEmpty() ? "" : " " + failed));
		}
	}

	private static Stage stage(Player phantom)
	{
		final Errand errand = ERRANDS.get(phantom.getObjectId());
		return errand == null ? null : errand.stage;
	}

	private static int check(List<String> failed, boolean good, String what)
	{
		LOGGER.info("SelfTest ERRAND: " + (good ? "OK " : "WRONG ") + what);
		if (!good)
		{
			failed.add(what);
		}
		return good ? 1 : 0;
	}

	private static boolean until(BooleanSupplier condition, long time) throws InterruptedException
	{
		final long end = System.currentTimeMillis() + time;
		while (!condition.getAsBoolean())
		{
			if (System.currentTimeMillis() > end)
			{
				return false;
			}
			Thread.sleep(250);
		}
		return true;
	}
}