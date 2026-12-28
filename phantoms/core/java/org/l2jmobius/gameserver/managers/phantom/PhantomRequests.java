// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestModel.Named;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestStore.Due;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestStore.Request;

/**
 * L2Hub: заявка «куплю» ждёт без игрока (docs/PHANTOMS.md, раздел 4.228; ключ {@code HunterBuyRequests}, по умолчанию выключен; хроники с {@link PhantomCompat#ESCROW}).
 * <ul>
 * <li>Живой оставляет заявку ({@code .wtb} или «заявка: куплю 500 угля по 300»), вся сумма уходит в кассу {@link PhantomEscrow}.</li>
 * <li>Пешка в городе отдаёт то, что иначе ушло бы торговцу, если платят не хуже него. Деньги получает сразу, вещь ждёт хозяина в книге {@link PhantomRequestStore}.</li>
 * <li>Хозяин забирает принесённое в городе, когда удобно, хоть после перезапуска. Собрали всё, вышел срок или отмена — остаток денег вернулся.</li>
 * </ul>
 * В тике — только память. Вся база — в одном рабочем потоке ({@link #work}) под {@link PhantomEscrow#DESK}.
 */
public final class PhantomRequests
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRequests.class.getName());

	private static final long DAY = 86400000;
	private static final long WORK_GAP = 30000;
	/** Пешка заглядывает к заявкам не чаще, а ждёт приёма не дольше. */
	private static final long VISIT_GAP = 10 * 60000L;
	private static final long VISIT_MAX = 20000;

	private enum Task
	{
		PLACE,
		BRING,
		TAKE,
		CANCEL
	}

	/** Просьба из тика или окна. {@code id} — вещь или заявка. */
	private record Job(Task task, Player player, long id, long count, long price)
	{
	}

	private final Queue<Job> _jobs = new ConcurrentLinkedQueue<>();
	private final AtomicBoolean _working = new AtomicBoolean();
	/** Открытые заявки и ждущие вещи по последнему чтению базы. */
	private volatile List<Request> _requests = List.of();
	private volatile List<Due> _due = List.of();
	private volatile List<Named> _items;
	/** Кого держим в городе, пока принимают; когда пешка заглянет снова. */
	private final Map<Integer, Long> _visiting = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _rest = new ConcurrentHashMap<>();
	/** Кому в этот вход уже сказали, что его ждёт товар. */
	private final Set<Integer> _told = new HashSet<>();
	private volatile boolean _ready;
	/** Выключено, и хранить нечего. */
	private volatile boolean _absent;
	private volatile long _nextWork;
	private long _nextTidy;
	private long _warned;

	PhantomRequests()
	{
		PhantomEscrow.voice(PhantomRequestStore.KIND, paid -> String.format(tr(paid.back() ? "Заявка на «%s»: вернулось %s аден." : "Заявка на «%s»: тебе заплатили %s аден."), paid.subject(), paid.amount()));
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_BUY_REQUESTS && PhantomEscrow.supported();
	}

	// ---------- Тик ----------

	/** Раз в 10 с, и без охотников в мире, и при выключенном ключе, пока есть что вернуть. */
	void control(long now)
	{
		if (!PhantomEscrow.supported())
		{
			return;
		}
		if (enabled())
		{
			_absent = false;
			PhantomRequestCommand.register();
		}
		if (!_absent && (now >= _nextWork))
		{
			kick();
		}
	}

	/**
	 * Охотник в городе, до прилавков: отдать то, что просят в заявках.
	 * @return ждёт, пока примут
	 */
	boolean visit(Player player, long now)
	{
		if (!enabled() || !_ready)
		{
			return false;
		}
		final int id = player.getObjectId();
		final Long until = _visiting.get(id);
		if (until != null)
		{
			if (now < until)
			{
				return true;
			}
			_visiting.remove(id);
			return false;
		}
		if ((now < _rest.getOrDefault(id, 0L)) || _requests.isEmpty() || !PhantomEscrow.ready() || !player.isInsideZone(ZoneId.PEACE) || player.isInCombat() || !PhantomEscrow.present(player) || PhantomManager.getInstance().isSecret(player))
		{
			return false;
		}
		_rest.put(id, now + VISIT_GAP);
		if (_requests.stream().noneMatch(request -> !goods(player, request, now).isEmpty()))
		{
			return false;
		}
		_visiting.put(id, now + VISIT_MAX);
		_jobs.add(new Job(Task.BRING, player, 0, 0, 0));
		kick();
		return true;
	}

	/** Что пешка отдаст в эту заявку: лишнее ей самой, без заточки и камня жизни, если платят не хуже торговца и она не в ссоре с хозяином. */
	private static List<Item> goods(Player player, Request request, long now)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(request.item());
		if ((template == null) || !request.open() || (request.missing() <= 0) || (now >= request.expires()) || (request.owner() == player.getObjectId()) || (request.price() < PhantomRequestModel.lowest(template.getReferencePrice())))
		{
			return List.of();
		}
		final Player owner = World.getPlayer(request.owner());
		if ((owner != null) && PhantomQuarrels.getInstance().bars(player, owner))
		{
			return List.of();
		}
		final List<Item> goods = new ArrayList<>();
		for (Item item : player.getInventory().getAllItemsByItemId(request.item()))
		{
			if ((item.getCount() > 0) && !item.isEquipped() && (item.getEnchantLevel() == 0) && !item.isAugmented() && template.isTradeable() && PhantomHunterOutfit.junk(player, item))
			{
				goods.add(item);
			}
		}
		return goods;
	}

	// ---------- Окно ----------

	/** Вещи, которые можно передать другому. Список датапака за жизнь сервера не меняется. */
	private List<Named> items()
	{
		List<Named> items = _items;
		if (items == null)
		{
			items = new ArrayList<>();
			for (ItemTemplate item : ItemData.getInstance().getAllItems())
			{
				if ((item != null) && item.isTradeable() && !item.isQuestItem() && (item.getId() != Inventory.ADENA_ID) && (item.getTime() == -1) && (item.getDuration() == -1) && (item.getReferencePrice() > 0) && (item.getName() != null) && !item.getName().isBlank())
				{
					items.add(new Named(item.getId(), item.getName()));
				}
			}
			_items = items;
		}
		return items;
	}

	List<Named> find(String name)
	{
		return PhantomRequestModel.find(name, items());
	}

	List<Request> own(Player player)
	{
		return _requests.stream().filter(request -> request.owner() == player.getObjectId()).toList();
	}

	/** Заявки мира, по которым ещё ждут вещь, свежие первыми. */
	List<Request> wanted()
	{
		return !enabled() ? List.of() : _requests.stream().filter(request -> request.missing() > 0).sorted(Comparator.comparingLong(Request::created).reversed()).toList();
	}

	/** @return вещь → сколько её ждёт этого человека */
	Map<Integer, Long> waits(Player player)
	{
		final Map<Integer, Long> waits = new HashMap<>();
		for (Due due : _due)
		{
			if (due.owner() == player.getObjectId())
			{
				waits.merge(due.item(), due.rest(), Long::sum);
			}
		}
		return waits;
	}

	/** @return почему нельзя, или {@code null} — принято, ответ придёт в чат */
	String ask(Player player, String action, long id, long count, long price)
	{
		if (!enabled() || !_ready || !PhantomEscrow.ready() || PhantomManager.getInstance().isPhantom(player) || !PhantomEscrow.present(player))
		{
			return tr("Заявки сейчас недоступны.");
		}
		if (_jobs.stream().anyMatch(job -> job.player == player))
		{
			return tr("Прошлая просьба ещё выполняется.");
		}
		switch (action)
		{
			case "place" ->
			{
				final String wrong = wrong(player, (int) id, count, price);
				if (wrong != null)
				{
					return wrong;
				}
				_jobs.add(new Job(Task.PLACE, player, id, count, price));
			}
			case "take" ->
			{
				if (!player.isInsideZone(ZoneId.PEACE))
				{
					return tr("Товар по заявкам отдают в городе.");
				}
				_jobs.add(new Job(Task.TAKE, player, 0, 0, 0));
			}
			case "cancel" -> _jobs.add(new Job(Task.CANCEL, player, id, 0, 0));
			default ->
			{
				return null;
			}
		}
		kick();
		return null;
	}

	/** @return что не так с такой заявкой, или {@code null} */
	private String wrong(Player player, int item, long count, long price)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(item);
		if ((template == null) || items().stream().noneMatch(named -> named.id() == item))
		{
			return tr("Такую вещь передать нельзя.");
		}
		final long total = PhantomRequestModel.total(count, price, Inventory.MAX_ADENA);
		if (total < 0)
		{
			return tr("Проверь количество и цену.");
		}
		if (price < PhantomRequestModel.lowest(template.getReferencePrice()))
		{
			return String.format(tr("Дешевле %s за штуку никто не отдаст: столько даёт торговец."), PhantomRequestModel.lowest(template.getReferencePrice()));
		}
		if (total > player.getAdena())
		{
			return tr("Столько аден у тебя нет.");
		}
		return own(player).size() >= PhantomRequestModel.MAX_OPEN ? String.format(tr("Больше %s заявок сразу не держим. Отмени лишнюю."), PhantomRequestModel.MAX_OPEN) : null;
	}

	/** Чего ждут по заявкам, для добытчиков дефицита: вещь → сколько. */
	static Map<Integer, Long> missing()
	{
		if (!enabled())
		{
			return Map.of();
		}
		final Map<Integer, Long> missing = new HashMap<>();
		for (Request request : getInstance()._requests)
		{
			if (request.missing() > 0)
			{
				missing.merge(request.item(), request.missing(), Long::sum);
			}
		}
		return missing;
	}

	/**
	 * Крик или торговый чат: «заявка: куплю 500 угля по 300» — открыть окно с этой заявкой.
	 * @return это было о заявке
	 */
	static boolean onChat(Player player, String text)
	{
		final PhantomMarketQuery query = !enabled() || PhantomManager.getInstance().isPhantom(player) ? null : PhantomRequestModel.said(text);
		if (query == null)
		{
			return false;
		}
		PhantomRequestCommand.show(player, query);
		return true;
	}

	/** На «куплю» никто не ответил: подсказать, что заявка подождёт сама. */
	static void hint(Player player)
	{
		if (enabled())
		{
			player.sendMessage(tr("Можно оставить заявку, она подождёт и без тебя: .wtb 100 угля по 300"));
		}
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
					synchronized (PhantomEscrow.DESK)
					{
						work(System.currentTimeMillis());
					}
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

	/** Один проход. База не ответила — сделанное записано, остальное доделает следующий проход: он читает базу заново. */
	void work(long now)
	{
		_nextWork = now + WORK_GAP;
		try
		{
			if (!_ready)
			{
				if (!enabled() && !PhantomRequestStore.exists())
				{
					_absent = true;
					refuse();
					return;
				}
				PhantomEscrow.create(PhantomRequestStore.TABLES);
				_ready = true;
			}
			PhantomRequestStore.mend(now);
			for (Job job = _jobs.poll(); job != null; job = _jobs.poll())
			{
				try
				{
					run(job, now);
				}
				finally
				{
					_visiting.remove(job.player.getObjectId());
				}
			}
			// После просьб сделки читаем заново: появились новые.
			final Map<Integer, Deal> deals = PhantomRequestStore.mend(now);
			for (Request request : PhantomRequestStore.open())
			{
				step(request, deals.get((int) request.id()), now);
			}
			back(now);
			PhantomEscrow.tell(PhantomEscrow.payOut(now));
			_requests = List.copyOf(PhantomRequestStore.open());
			_due = List.copyOf(PhantomRequestStore.waiting());
			remind();
			if (now >= _nextTidy)
			{
				_nextTidy = now + DAY;
				PhantomRequestStore.tidy(now);
				LOGGER.info(getClass().getSimpleName() + ": " + _requests.size() + " requests open, " + _due.size() + " lots wait for their owners.");
			}
			if (!enabled() && _requests.isEmpty() && _due.isEmpty())
			{
				_absent = true;
			}
		}
		catch (SQLException | RuntimeException e)
		{
			if (now >= _warned)
			{
				_warned = now + 300000;
				PhantomEscrow.warn("buy requests", e);
			}
			refuse();
		}
	}

	private void refuse()
	{
		for (Job job = _jobs.poll(); job != null; job = _jobs.poll())
		{
			_visiting.remove(job.player.getObjectId());
			say(job.player, tr("Не получилось: база сейчас не отвечает. Адена и вещи на месте, попробуй позже."));
		}
	}

	private void run(Job job, long now) throws SQLException
	{
		// Забрать своё и отменить можно и при выключенном ключе: просьба могла прийти за миг до этого.
		if (!PhantomEscrow.present(job.player) || (!enabled() && ((job.task == Task.PLACE) || (job.task == Task.BRING))))
		{
			return;
		}
		switch (job.task)
		{
			case PLACE -> place(job.player, (int) job.id, job.count, job.price, now);
			case BRING -> bring(job.player, now);
			case TAKE -> take(job.player, now);
			case CANCEL ->
			{
				for (Request request : PhantomRequestStore.open())
				{
					if ((request.id() == job.id) && (request.owner() == job.player.getObjectId()))
					{
						final Deal deal = PhantomRequestStore.mend(now).get((int) request.id());
						PhantomRequestStore.close(deal == null ? 0 : deal.id(), request.id(), now);
						LOGGER.info(getClass().getSimpleName() + ": request " + request.id() + " is cancelled by " + request.name() + ", " + request.got() + " of " + request.amount() + " brought.");
						say(job.player, tr("Заявка снята. Остаток денег возвращается, принесённое ждёт тебя."));
					}
				}
			}
		}
	}

	private void place(Player player, int item, long count, long price, long now) throws SQLException
	{
		String wrong = wrong(player, item, count, price);
		if ((wrong == null) && (PhantomRequestStore.open().stream().filter(request -> request.owner() == player.getObjectId()).count() >= PhantomRequestModel.MAX_OPEN))
		{
			wrong = String.format(tr("Больше %s заявок сразу не держим. Отмени лишнюю."), PhantomRequestModel.MAX_OPEN);
		}
		if (wrong != null)
		{
			say(player, wrong);
			return;
		}
		final long expires = now + (PhantomHuntersConfig.HUNTER_BUY_REQUEST_HOURS * 3600000L);
		final String name = PhantomScarcity.name(item);
		final long id = PhantomRequestStore.create(player, item, count, price, expires, now);
		PhantomEscrow.hold(player, count * price, PhantomRequestStore.KIND, (int) id, name.length() > 45 ? name.substring(0, 45) : name, expires + PhantomRequestStore.DEAL_RESERVE, now);
		if (!PhantomRequestStore.mend(now).containsKey((int) id))
		{
			say(player, tr("Заявка не оформлена. Проверь адену и попробуй ещё раз."));
			return;
		}
		LOGGER.info(getClass().getSimpleName() + ": request " + id + ": " + player.getName() + " wants " + name + " x" + count + " at " + price + ", " + PhantomHuntersConfig.HUNTER_BUY_REQUEST_HOURS + " h.");
		say(player, String.format(tr("Заявка принята: %s, %s шт. по %s. Отложено %s аден. Можешь выходить из игры."), name, count, price, count * price));
	}

	/** Пешка отдаёт своё: кто платит больше, тому раньше. */
	private void bring(Player player, long now) throws SQLException
	{
		final List<Request> requests = new ArrayList<>(PhantomRequestStore.open());
		requests.sort(Comparator.comparingLong(Request::price).reversed());
		for (Request request : requests)
		{
			long left = request.missing();
			long brought = 0;
			for (Item item : goods(player, request, now))
			{
				final long count = Math.min(left, item.getCount());
				if (count <= 0)
				{
					break;
				}
				if (!PhantomRequestStore.bring(player, request, item, count, now))
				{
					return; // сумка занята или исход неизвестен: дальше не трогаем
				}
				left -= count;
				brought += count;
			}
			if (brought > 0)
			{
				final String name = PhantomScarcity.name(request.item());
				LOGGER.info(getClass().getSimpleName() + ": request " + request.id() + ": " + player.getName() + " brings " + name + " x" + brought + " for " + (brought * request.price()) + " adena to " + request.name() + ".");
				final Player owner = World.getPlayer(request.owner());
				if (PhantomEscrow.present(owner))
				{
					PhantomRepute.dealt(owner, player, request.item(), brought, request.price(), true);
					say(owner, String.format(tr("%s принёс по заявке: %s, %s шт. Забрать в городе: .wtb"), player.getName(), name, brought));
					_told.add(request.owner());
				}
			}
		}
	}

	private void step(Request request, Deal deal, long now) throws SQLException
	{
		if (!request.open())
		{
			return;
		}
		final boolean full = request.missing() <= 0;
		if (enabled() && (deal != null) && !full && (now < request.expires()))
		{
			if (request.unpaid() > 0)
			{
				PhantomRequestStore.pay(deal.id(), request.id(), now);
			}
			return;
		}
		PhantomRequestStore.close(deal == null ? 0 : deal.id(), request.id(), now);
		LOGGER.info(getClass().getSimpleName() + ": request " + request.id() + " of " + request.name() + " is over: " + (full ? "everything is here" : deal == null ? "its deal is gone" : !enabled() ? "requests are off" : "the term is up") + ", " + request.got() + " of " + request.amount() + " brought.");
		final String name = PhantomScarcity.name(request.item());
		say(World.getPlayer(request.owner()), full ? String.format(tr("Заявка собрана: %s, %s шт."), name, request.amount()) : String.format(tr("Заявка на «%s» закрыта: принесли %s из %s. Остаток денег возвращается."), name, request.got(), request.amount()));
	}

	/** Хозяин забирает принесённое: сколько влезет по месту и весу, остальное ждёт дальше. */
	private void take(Player player, long now) throws SQLException
	{
		final Map<Integer, Long> given = new HashMap<>();
		boolean left = false;
		for (Due due : PhantomRequestStore.waiting())
		{
			if (due.owner() == player.getObjectId())
			{
				final long count = give(player, due, now);
				given.merge(due.item(), count, Long::sum);
				left |= count < due.rest();
			}
		}
		given.forEach((item, count) ->
		{
			if (count > 0)
			{
				say(player, String.format(tr("Забрал по заявке: %s, %s шт."), PhantomScarcity.name(item), count));
			}
		});
		if (left)
		{
			say(player, tr("Остальное не влезло: освободи место и вес в сумке и забери позже."));
		}
		else if (given.isEmpty())
		{
			say(player, tr("По заявкам тебя пока ничего не ждёт."));
		}
	}

	/** @return сколько отдано */
	private long give(Player player, Due due, long now)
	{
		final ItemTemplate template = ItemData.getInstance().getTemplate(due.item());
		if (template == null)
		{
			return 0;
		}
		final Inventory bag = player.getInventory();
		long given = 0;
		if (template.isStackable())
		{
			final long count = bag.validateCapacityByItemId(due.item(), due.rest()) ? PhantomRequestModel.fits(due.rest(), some -> bag.validateWeightByItemId(due.item(), some)) : 0;
			given = (count > 0) && PhantomRequestStore.give(player, due, count, now) ? count : 0;
		}
		else if (PhantomRequestStore.give(player, due, 1, now))
		{
			given = 1;
		}
		if (given > 0)
		{
			LOGGER.info(getClass().getSimpleName() + ": request " + due.job() + ": " + player.getName() + (due.back() ? " gets back " : " takes ") + template.getName() + " x" + given + ".");
		}
		return given;
	}

	/** Без окна: вернувшееся пешке из-за пропавшей сделки, а при выключенном ключе — и принесённое живому, когда он в городе. */
	private void back(long now) throws SQLException
	{
		if (!PhantomEscrow.ready())
		{
			return;
		}
		for (Due due : PhantomRequestStore.waiting())
		{
			final Player player = World.getPlayer(due.owner());
			if (!PhantomEscrow.present(player) || !(PhantomManager.getInstance().isPhantom(player) || (!enabled() && player.isInsideZone(ZoneId.PEACE))))
			{
				continue;
			}
			final long count = give(player, due, now);
			if (count > 0)
			{
				say(player, String.format(tr("Забрал по заявке: %s, %s шт."), PhantomScarcity.name(due.item()), count));
			}
		}
	}

	/** Вошёл в игру, а его ждёт товар: сказать один раз за вход. */
	private void remind()
	{
		_told.removeIf(id -> World.getPlayer(id) == null);
		for (Due due : _due)
		{
			final Player player = World.getPlayer(due.owner());
			if (PhantomEscrow.present(player) && _told.add(due.owner()))
			{
				say(player, tr("Тебя ждёт товар по заявкам. Забрать в городе: .wtb"));
			}
		}
	}

	private static void say(Player player, String text)
	{
		if ((player != null) && !PhantomManager.getInstance().isPhantom(player))
		{
			player.sendMessage(text);
		}
	}

	// ---------- Самопроверка ----------

	/**
	 * Часть {@code HuntersSelfTest = PLAYERMARKET}: живого играет {@code owner}. Заявка на три штуки, пешка приносит две, хозяин забирает одну; «перезапуск» — всё читается из базы заново; отмена,
	 * вторая вещь и остаток денег. Звать под {@link PhantomEscrow#DESK}. Вещи создаёт сама: только на копии базы.
	 * @return что не сошлось; пусто — всё
	 */
	static List<String> deskTest(Player owner, Player seller, int item, long price) throws SQLException
	{
		final List<String> wrong = new ArrayList<>();
		final long now = System.currentTimeMillis();
		PhantomEscrow.create(PhantomRequestStore.TABLES);
		final PhantomRequests book = new PhantomRequests();
		final long had = owner.getInventory().getInventoryItemCount(item, -1);
		final long purse = owner.getAdena();
		final long wage = seller.getAdena();
		PhantomCompat.addItem(seller, ItemProcessType.REWARD, item, 2, seller);
		final long id = PhantomRequestStore.create(owner, item, 3, price, now + DAY, now);
		PhantomEscrow.hold(owner, 3 * price, PhantomRequestStore.KIND, (int) id, "self test", now + (2 * DAY), now);
		final Deal deal = PhantomRequestStore.mend(now).get((int) id);
		final Request request = PhantomRequestStore.open().stream().filter(one -> one.id() == id).findFirst().orElse(null);
		if ((deal == null) || (request == null) || (owner.getAdena() != (purse - (3 * price))))
		{
			PhantomRequestStore.mend(now);
			PhantomEscrow.payOut(now);
			return List.of("заявка не оформлена");
		}
		final Item stack = seller.getInventory().getItemByItemId(item);
		if (!PhantomRequestStore.bring(seller, request, stack, 2, now) || PhantomRequestStore.bring(owner, request, stack, 1, now))
		{
			wrong.add("пешка не принесла или хозяин продал сам себе");
		}
		if (PhantomRequestStore.waiting().stream().anyMatch(due -> due.job() == id))
		{
			wrong.add("неоплаченное уже отдают");
		}
		PhantomRequestStore.pay(deal.id(), id, now);
		PhantomRequestStore.pay(deal.id(), id, now);
		PhantomEscrow.payOut(now);
		if (seller.getAdena() != (wage + (2 * price)))
		{
			wrong.add("пешке заплачено " + (seller.getAdena() - wage) + " вместо " + (2 * price));
		}
		for (Due due : PhantomRequestStore.waiting())
		{
			if ((due.job() == id) && !PhantomRequestStore.give(owner, due, 1, now))
			{
				wrong.add("первая вещь не выдана");
			}
		}
		// Память книги пуста, как после перезапуска: остальное известно только базе.
		PhantomRequestStore.close(PhantomRequestStore.mend(now).get((int) id).id(), id, now);
		for (Due due : PhantomRequestStore.waiting())
		{
			if ((due.job() == id) && (book.give(owner, due, now) != 1))
			{
				wrong.add("вторая вещь не выдана");
			}
		}
		PhantomEscrow.payOut(now);
		if ((owner.getInventory().getInventoryItemCount(item, -1) != (had + 2)) || (owner.getAdena() != (purse - (2 * price))))
		{
			wrong.add("у хозяина вещей +" + (owner.getInventory().getInventoryItemCount(item, -1) - had) + ", аден " + (owner.getAdena() - purse));
		}
		if (PhantomRequestStore.open().stream().anyMatch(one -> one.id() == id) || PhantomRequestStore.waiting().stream().anyMatch(due -> due.job() == id))
		{
			wrong.add("заявка не закрыта");
		}
		return wrong;
	}

	public static PhantomRequests getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomRequests INSTANCE = new PhantomRequests();
	}
}