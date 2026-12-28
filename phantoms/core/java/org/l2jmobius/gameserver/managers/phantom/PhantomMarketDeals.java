// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketPledges.Change;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketPledges.Pledge;
import org.l2jmobius.gameserver.managers.phantom.PhantomMarketQuery.Quote;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.RadarControl;

/**
 * L2Hub: от ответа лавки до сделки (docs/PHANTOMS.md, раздел 4.200; ключ {@code HunterMarketDeals} поверх {@code HunterMarketChat}, по умолчанию выключен).
 * <ul>
 * <li>Цена: «почём уголь», «сколько стоит EWD» в торговом чате, крике и личке, «что продаёшь?» хозяину лавки. Отвечает только тот, у кого вещь сейчас в лавке.</li>
 * <li>Бронь: названное игроку пешки не раскупят, пока он идёт, и охотник ради него не свернёт лавку. Живым покупателям бронь не мешает. Сколько и когда — {@link PhantomMarketPledges}.</li>
 * <li>Вести: пока игрок идёт, раз в {@value #STEP} мс лавка сверяется с обещанным. Забрали, стало меньше, сменилась цена, лавка закрылась — хозяин пишет об этом сам, а вместо пропавшей лавки
 * ищется другая.</li>
 * </ul>
 * Сделку игрок заключает сам обычным окном лавки: ни вещей, ни адены этот класс не касается. Обещания живут в памяти, после перезапуска лавки пешек всё равно закрыты.
 */
public final class PhantomMarketDeals
{
	private static final Logger LOGGER = Logger.getLogger(PhantomMarketDeals.class.getName());

	/** Как часто сверять обещанное с лавками, мс. */
	private static final long STEP = 2000;
	/** Сколько раз искать другую лавку вместо пропавшей. */
	private static final int HOPS = 2;
	/** Вопросы в личку одного игрока — не чаще, мс. */
	private static final long WHISPER_GAP = 1500;
	/** Столько строк лавки назвать на «что продаёшь». */
	private static final int LISTED = 4;

	private static final PhantomMarketPledges PLEDGES = new PhantomMarketPledges();
	private static final Map<Integer, Long> ASKED = new HashMap<>();
	private static final AtomicBoolean WATCHING = new AtomicBoolean();
	/** Не сошлись на прошлом шаге. Говорим со второго раза: покупку самого игрока лавка могла ещё не дописать. */
	private static volatile Set<Pledge> doubted = Set.of();

	private PhantomMarketDeals()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_MARKET_CHAT && PhantomHuntersConfig.HUNTER_MARKET_DEALS;
	}

	// ---------- Что ответить ----------

	/**
	 * «Почём …» в торговом чате или крике на площади. Не нашлось ни продавцов, ни скупщиков — фраза могла быть не о товаре, дальше её разбирает обычный чат.
	 * @return лавки ответят
	 */
	static boolean price(Player player, String text)
	{
		final PhantomMarketQuery query = enabled() ? PhantomMarketQuery.price(text) : null;
		if ((query == null) || !PhantomMarketChat.listens(player) || !asked(player))
		{
			return false;
		}
		PhantomMarketQuery found = query;
		List<Quote> offers = PhantomMarketChat.offers(player, found);
		if (offers.isEmpty())
		{
			found = turned(query);
			offers = PhantomMarketChat.offers(player, found);
		}
		if (offers.isEmpty())
		{
			return false;
		}
		PhantomMarketChat.answer(player, found, offers, 0);
		return true;
	}

	/** Продавца нет, но кто-то эту вещь скупает: цена есть и у него. */
	private static PhantomMarketQuery turned(PhantomMarketQuery query)
	{
		return new PhantomMarketQuery(!query.buying(), query.name(), query.count(), 0);
	}

	/** Спросил слишком быстро: раньше он не слышал ничего. */
	static void wait(Player player)
	{
		if (enabled())
		{
			player.sendMessage(PhantomSpeech.en() ? "The stores are still answering your last question. Ask again in a few seconds." : "Лавки ещё отвечают на прошлый вопрос. Повтори через несколько секунд.");
		}
	}

	/** Лавки набрали ответ. Никто не ответил: за эти секунды всё сменилось — спросить заново. */
	static void missed(Player player, PhantomMarketQuery query, boolean answered, int hop)
	{
		if (!answered && enabled())
		{
			if (hop < HOPS)
			{
				PhantomMarketChat.search(player, query, hop + 1);
			}
			else
			{
				nobody(player, query, hop);
			}
		}
	}

	/** На площади такого нет: молчание похоже на поломку. */
	static void nobody(Player player, PhantomMarketQuery query, int hop)
	{
		if (!enabled())
		{
			return;
		}
		final boolean en = PhantomSpeech.en();
		if (PhantomMarketTowns.several())
		{
			final String towns = PhantomMarketTowns.names(en);
			player.sendMessage(hop > 0 ? (en ? "No other store has it: " + towns + "." : "Других таких лавок нет: " + towns + ".")
				: query.buying() ? (en ? "Nobody is selling this now" + (query.limit() > 0 ? " at that price: " : ": ") + towns + "." : "Сейчас этого никто не продаёт" + (query.limit() > 0 ? " за такую цену: " : ": ") + towns + ".")
				: (en ? "Nobody is buying this now" + (query.limit() > 0 ? " at that price: " : ": ") + towns + "." : "Сейчас этого никто не скупает" + (query.limit() > 0 ? " за такую цену: " : ": ") + towns + "."));
			if ((hop == 0) && query.buying())
			{
				PhantomRequests.hint(player);
			}
			return;
		}
		if (hop > 0)
		{
			player.sendMessage(en ? "No other store on the square has it." : "Других таких лавок на площади нет.");
		}
		else if (query.buying())
		{
			player.sendMessage(en ? "Nobody on the Giran square is selling this now" + (query.limit() > 0 ? " at that price." : ".") : "На площади Гирана этого сейчас никто не продаёт" + (query.limit() > 0 ? " за такую цену." : "."));
			PhantomRequests.hint(player);
		}
		else
		{
			player.sendMessage(en ? "Nobody on the Giran square is buying this now" + (query.limit() > 0 ? " at that price." : ".") : "На площади Гирана этого сейчас никто не скупает" + (query.limit() > 0 ? " за такую цену." : "."));
		}
	}

	/**
	 * Личка охотнику. Отвечает, только пока сидит с лавкой в Гиране, и только о том, что в ней лежит; остальное — обычный разговор.
	 * @return ответил
	 */
	static boolean onWhisper(Player player, Player hunter, String text)
	{
		return hunter.isInStoreMode() && whisper(player, hunter, text);
	}

	/**
	 * Личка торговцу-фейку (из {@code FakePlayerBrain.ask}).
	 * @return ответил
	 */
	public static boolean onWhisper(Player player, Npc npc, String text)
	{
		return PhantomStores.isStore(npc.getObjectId()) && whisper(player, npc, text);
	}

	private static boolean whisper(Player player, WorldObject shop, String text)
	{
		if (!enabled() || !PhantomMarketChat.listens(player))
		{
			return false;
		}
		final PhantomMarketQuery asked = PhantomMarketQuery.parse(text);
		final PhantomMarketQuery price = asked != null ? null : PhantomMarketQuery.price(text);
		if ((asked == null) && (price == null) && !PhantomMarketQuery.goods(text))
		{
			return false;
		}
		// Есть ли что показать: чужой, заблокировавший или лавка не на площади — пусть ответит обычный чат.
		final List<Quote> goods = new ArrayList<>();
		PhantomMarketQuery side = PhantomMarketQuery.all(true);
		PhantomMarketChat.rows(player, shop, side, goods);
		if (goods.isEmpty())
		{
			side = PhantomMarketQuery.all(false);
			PhantomMarketChat.rows(player, shop, side, goods);
		}
		if (goods.isEmpty() || !asked(player))
		{
			return !goods.isEmpty();
		}

		PhantomMarketQuery query = asked != null ? asked : price;
		if ((price != null) && (price.buying() != side.buying()))
		{
			query = turned(price);
		}
		if (query != null)
		{
			final List<Quote> rows = new ArrayList<>();
			PhantomMarketChat.rows(player, shop, query, rows);
			if (!rows.isEmpty())
			{
				rows.sort(query.preference());
				PhantomMarketChat.answer(player, query, rows, 0);
				return true;
			}
		}

		final boolean en = PhantomSpeech.en();
		final StringBuilder sb = new StringBuilder();
		if (query != null)
		{
			sb.append(en ? "not this one. " : "такого нет. ");
		}
		sb.append(side.buying() ? (en ? "selling: " : "продаю: ") : (en ? "buying: " : "скупаю: "));
		for (Quote row : goods.subList(0, Math.min(LISTED, goods.size())))
		{
			sb.append(row == goods.get(0) ? "" : ", ").append(PhantomMarketChat.goods(row));
		}
		if (goods.size() > LISTED)
		{
			sb.append(en ? " and more in the store" : " и ещё кое-что, глянь в лавке");
		}
		ThreadPool.schedule(() -> PhantomMarketChat.say(player, shop, sb.toString()), 900);
		return true;
	}

	private static boolean asked(Player player)
	{
		final long now = System.currentTimeMillis();
		synchronized (ASKED)
		{
			ASKED.values().removeIf(until -> until <= now);
			return ASKED.putIfAbsent(player.getObjectId(), now + WHISPER_GAP) == null;
		}
	}

	/** Строка лавки для этого игрока: без того, что придержано для других. */
	static void add(List<Quote> offers, Player player, Quote row)
	{
		final long free = row.stock() - (enabled() ? PLEDGES.reserved(row.store(), row.object(), row.item(), player.getObjectId(), System.currentTimeMillis()) : 0);
		if (free > 0)
		{
			offers.add(free == row.stock() ? row : new Quote(row.store(), row.object(), row.item(), row.name(), row.enchant(), free, row.price(), row.distance()));
		}
	}

	// ---------- Бронь ----------

	/**
	 * Лавка назвала игроку цену: запомнить и, если можно, придержать.
	 * @return хвост ответа: куда идти и сколько подождут
	 */
	static String promise(Player player, WorldObject shop, PhantomMarketQuery query, Quote row, int hop)
	{
		if (!enabled())
		{
			return "";
		}
		final long now = System.currentTimeMillis();
		final Pledge pledge = PLEDGES.promise(player.getObjectId(), query, row, hop, shop.getX(), shop.getY(), shop.getZ(), now);
		watch();
		final boolean en = PhantomSpeech.en();
		final int distance = row.distance();
		String tail = "";
		if (distance > PhantomMarket.MARKET_RANGE)
		{
			tail = !PhantomMarketTowns.several() ? (en ? ", on the square by the gatekeeper" : ", на площади у гейткипера") : en ? ", on the " + PhantomMarketTowns.name(shop).en() + " square, take the gatekeeper" : ", на площади " + PhantomMarketTowns.name(shop).of() + ", туда возит гейткипер";
		}
		else if (distance > 150)
		{
			tail = (en ? ", about " : ", от тебя шагов ") + (((distance + 25) / 50) * 50) + (en ? " to the " : ", на ") + PhantomMarketPledges.side(shop.getX() - player.getX(), shop.getY() - player.getY(), en);
		}
		if (pledge.held())
		{
			final long minutes = Math.max(1, (pledge.until() - now) / 60000);
			tail += en ? ". Holding " + pledge.count() + " for you, " + minutes + " min" : ". Придержу для тебя " + pledge.count() + " шт., " + minutes + " мин";
		}
		return tail;
	}

	/**
	 * Для покупок пешек: сколько строки можно взять, не трогая придержанное для живых.
	 * @param store хозяин лавки; 0 — фейк, у него номер строки и так один на всех
	 * @param count сколько лежит
	 */
	static long spare(int store, int object, int item, long count)
	{
		return enabled() ? Math.max(0, count - PLEDGES.reserved(store, object, item, 0, System.currentTimeMillis())) : count;
	}

	/**
	 * Пешка собирается купить (или сдать в скупку), а остаток придержан для живого.
	 * @param shop хозяин личной лавки
	 * @param list его лавка
	 * @param object вещь в лавке; у скупки не важна
	 * @param item шаблон
	 * @param count сколько пешка берёт
	 */
	static boolean taken(Player shop, TradeList list, int object, int item, long count)
	{
		final long held = enabled() ? PLEDGES.reserved(shop.getObjectId(), object, item, 0, System.currentTimeMillis()) : 0;
		if (held <= 0)
		{
			return false;
		}
		final boolean buy = shop.getPrivateStoreType() == PrivateStoreType.BUY;
		for (TradeItem row : list.getItems())
		{
			if ((row.getItem().getId() == item) && (buy || (row.getObjectId() == object)))
			{
				final long stock = buy ? Math.min(row.getCount(), shop.getAdena() / Math.max(1, row.getPrice())) : row.getCount();
				return (stock - held) < count;
			}
		}
		return true;
	}

	/** Охотник досидит в лавке до конца брони: покупатель уже идёт. */
	static boolean waits(Player shop, long now)
	{
		return enabled() && PLEDGES.waits(shop.getObjectId(), now);
	}

	/**
	 * Живой купил или продал в лавке пешки. Своё он получил: бронь снимается.
	 * @param shop хозяин лавки (objectId)
	 * @param object вещь из лавки
	 * @param item шаблон, если известен
	 * @return шаблон вещи: пакет покупки из личной лавки его не называет; не знаем — {@code item}
	 */
	static int done(Player player, int shop, int object, int item, long count, long price)
	{
		final Pledge pledge = PLEDGES.fulfil(player.getObjectId(), shop, object, item, System.currentTimeMillis());
		if (pledge == null)
		{
			return item;
		}
		LOGGER.info(PhantomMarketDeals.class.getSimpleName() + ": " + player.getName() + (pledge.buying() ? " bought " : " sold ") + pledge.name() + " x" + count + " at " + price + " as agreed in the chat (promised " + pledge.count() + " at " + pledge.price() + ").");
		return pledge.item();
	}

	// ---------- Вести ----------

	private static void watch()
	{
		if (WATCHING.compareAndSet(false, true))
		{
			ThreadPool.schedule(PhantomMarketDeals::step, STEP);
		}
	}

	private static void step()
	{
		try
		{
			check(System.currentTimeMillis());
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, PhantomMarketDeals.class.getSimpleName() + ": promises were not checked.", e);
		}
		WATCHING.set(false);
		if (!PLEDGES.live(System.currentTimeMillis()).isEmpty())
		{
			watch();
		}
	}

	/** Сверить обещанное с лавками. */
	static void check(long now)
	{
		if (!enabled())
		{
			PLEDGES.clear();
			doubted = Set.of();
			return;
		}
		final Set<Pledge> doubts = new HashSet<>();
		for (Pledge pledge : PLEDGES.live(now))
		{
			final Player player = World.getPlayer(pledge.player());
			if ((player == null) || !PhantomMarketChat.listens(player))
			{
				PLEDGES.drop(pledge);
				continue;
			}
			final WorldObject shop = World.findObject(pledge.store());
			final boolean open = open(shop, pledge.buying());
			final List<Quote> rows = new ArrayList<>();
			if (open)
			{
				PhantomMarketChat.rows(player, shop, PhantomMarketQuery.item(pledge.buying(), pledge.item()), rows);
			}
			final Quote row = PhantomMarketPledges.row(pledge, rows);
			final Change change = PhantomMarketPledges.change(pledge, row);
			if (change == Change.SAME)
			{
				continue;
			}
			if (!doubted.contains(pledge))
			{
				doubts.add(pledge);
				continue;
			}
			if (change == Change.SOLD)
			{
				if (PLEDGES.drop(pledge))
				{
					lost(player, shop, pledge, open);
				}
				continue;
			}
			if (PLEDGES.update(pledge, Math.min(row.stock(), Math.max(pledge.count(), 1)), row.price()))
			{
				PhantomMarketChat.say(player, shop, news(pledge, row, change));
			}
		}
		doubted = doubts;
	}

	private static boolean open(WorldObject shop, boolean buying)
	{
		if (shop instanceof Player hunter)
		{
			return hunter.isOnline() && (hunter.getPrivateStoreType() == (buying ? PrivateStoreType.SELL : PrivateStoreType.BUY));
		}
		return (shop instanceof Npc npc) && npc.isSpawned() && !npc.isDead();
	}

	private static String news(Pledge pledge, Quote row, Change change)
	{
		final boolean en = PhantomSpeech.en();
		if (change == Change.PRICE)
		{
			return (en ? "the price has changed: " : "цена уже другая: ") + PhantomMarketChat.goods(row);
		}
		if (pledge.buying())
		{
			return (en ? "someone was faster, only this is left: " : "часть уже забрали, осталось: ") + PhantomMarketChat.goods(row);
		}
		return (en ? "I can take less now: " : "возьму уже меньше: ") + PhantomMarketChat.goods(row);
	}

	/** Идти больше не к кому: сказать, снять метку и поискать другую лавку. */
	private static void lost(Player player, WorldObject shop, Pledge pledge, boolean open)
	{
		final boolean en = PhantomSpeech.en();
		final String line = open ? (pledge.buying() ? (en ? "sorry, " + pledge.name() + " is sold out" : "извини, " + pledge.name() + " уже забрали") : (en ? "sorry, I don't need " + pledge.name() + " anymore" : "извини, " + pledge.name() + " мне уже не нужно"))
			: (en ? "sorry, I closed the store, don't come" : "извини, лавку свернул, не ходи");
		if (shop != null)
		{
			PhantomMarketChat.say(player, shop, line);
		}
		else
		{
			player.sendMessage(en ? "The store with " + pledge.name() + " is gone." : "Лавка, где было «" + pledge.name() + "», закрылась.");
		}
		player.sendPacket(new RadarControl(1, 1, pledge.x(), pledge.y(), pledge.z()));
		LOGGER.info(PhantomMarketDeals.class.getSimpleName() + ": the promise to " + player.getName() + " is off: " + pledge.name() + " x" + pledge.count() + " at " + pledge.price() + (open ? " is gone." : ", the store closed."));
		if (pledge.hop() < HOPS)
		{
			final PhantomMarketQuery query = pledge.query();
			ThreadPool.schedule(() -> PhantomMarketChat.search(player, new PhantomMarketQuery(query.buying(), "#" + pledge.item(), query.count(), query.limit()), pledge.hop() + 1), 1200);
		}
	}
}
