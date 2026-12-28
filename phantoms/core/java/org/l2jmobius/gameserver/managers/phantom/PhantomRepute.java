// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Outcome;
import org.l2jmobius.gameserver.managers.phantom.PhantomReputeModel.Standing;
import org.l2jmobius.gameserver.network.serverpackets.RadarControl;

/**
 * L2Hub: доброе имя мастеров и торговцев из настоящих сделок (docs/PHANTOMS.md, раздел 4.200; ключ {@code HunterRepute}, по умолчанию выключен). Расчёт — {@link PhantomReputeModel}.
 * <p>
 * Что нужно другим механикам (производство на заказ, поручения, рынок услуг):
 * <ul>
 * <li>{@link #report} — дело закончено: кто, для кого, чем кончилось и за сколько. Исход дела со сроком подскажет {@link PhantomReputeModel#judge};</li>
 * <li>{@link #choose} — к кому из исполнителей идти этому заказчику;</li>
 * <li>{@link #shuns} — заказчик уже обжёгся и больше не пойдёт;</li>
 * <li>{@link #standing} — оценка и счёт сделок для окна или реплики.</li>
 * </ul>
 * Имя есть и у охотников, и у живых: пешка помнит лавку игрока так же, как лавку охотника. Денег и вещей этот класс не касается. Ключ выключен — ничего не пишется и не читается,
 * выбор прежний.
 * <p>
 * Хранится в {@code log/L2HubRepute.txt} самого сервера: у каждого мира файл свой ({@code worlds.py}). Живой заказчик записан ключом от учётной записи, без имени.
 */
final class PhantomRepute
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRepute.class.getName());
	private static final Path FILE = Paths.get("./log/L2HubRepute.txt");
	/** Через столько после первого изменения файл пишется, мс. */
	private static final long SAVE_DELAY = 60000;
	/** Так часто заказчик идёт к новичку, хотя рядом есть мастер с именем, %. */
	private static final int NEWCOMER_CHANCE = 20;
	/** Насколько имя меняет цену в глазах покупателя: от −20 % до +30 %. */
	private static final double PRICE_SPAN = 0.5;
	private static final long ADVICE_GAP = 3000;
	/** Стольких охотников рядом хватит, чтобы найти советчика. */
	private static final int ADVISERS = 20;

	private static final Pattern CRAFTER = Pattern.compile("^(?:а\\s+)?(?:(?:у кого|где|кому|кто)\\s+(?:можно\\s+|лучше\\s+|тут\\s+)*(?:заказать|скрафтить|крафтит|крафтить|скрафтит|сделает кожу)(?:\\s.{1,40})?|(?:посоветуй(?:те)?|подскажи(?:те)?|порекомендуй(?:те)?|нужен)\\s+(?:хорошего\\s+|нормального\\s+|хороший\\s+)?(?:мастера?|крафтера?|гнома|кузнеца?)|who (?:crafts|can craft)(?:\\s.{1,40})?|(?:recommend|need|know)\\s+(?:a\\s+|any\\s+)?(?:good\\s+)?crafter)$");
	private static final Pattern TRADER = Pattern.compile("^(?:а\\s+)?(?:у кого\\s+(?:тут\\s+|лучше\\s+)*(?:покупать|закупаться|брать)|(?:посоветуй(?:те)?|подскажи(?:те)?|порекомендуй(?:те)?)\\s+(?:хорошего\\s+|нормального\\s+|хорошую\\s+|нормальную\\s+)?(?:торговца|продавца|лавку)|(?:recommend|know)\\s+(?:a\\s+|any\\s+)?(?:good\\s+)?(?:seller|store|shop|merchant)|which (?:store|shop) is good)$");

	private static final PhantomReputeModel MODEL = new PhantomReputeModel();
	private static final AtomicBoolean SAVING = new AtomicBoolean();
	private static volatile boolean loaded;
	/** Файл есть, но не прочитан: до перезапуска не пишем, чтобы не стереть его пустой памятью. */
	private static volatile boolean unread;
	private static final Map<Integer, Long> ASKED = new HashMap<>();
	/** Заказ → сколько раз на него смотрели, сколько раз мастер был на месте, сколько раз заказчик ждал зря, встретились ли. */
	private static final Map<UUID, int[]> WATCHED = new HashMap<>();

	private PhantomRepute()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_REPUTE;
	}

	private static PhantomReputeModel model()
	{
		if (!loaded)
		{
			load();
		}
		return MODEL;
	}

	private static long now()
	{
		return PhantomWorldTime.now();
	}

	/** Человек, а не герой: два героя одного охотника и все герои одной учётной записи — один заказчик. */
	private static long human(Player player)
	{
		return PhantomManager.getInstance().isPhantom(player) ? phantom(player.getName()) : key("a:" + player.getAccountName());
	}

	private static long phantom(String name)
	{
		return key("p:" + PhantomPersons.person(name));
	}

	private static long key(String text)
	{
		return UUID.nameUUIDFromBytes(text.toLowerCase().getBytes(StandardCharsets.UTF_8)).getMostSignificantBits();
	}

	// ---------- Дело закончено ----------

	/**
	 * @param worker исполнитель, в мире
	 * @param customer заказчик
	 * @param outcome чем кончилось
	 * @param paid сколько заплачено
	 * @param usual сколько это стоит обычно; 0 — неизвестно
	 */
	static void report(Kind kind, Player worker, Player customer, Outcome outcome, long paid, long usual)
	{
		if (enabled())
		{
			report(kind, worker.getObjectId(), worker.getName(), human(worker), customer, outcome, PhantomReputeModel.value(paid, usual));
		}
	}

	/** Имя героя у пешки и учётная запись у живого дают тот же голос, что и при личной встрече. */
	private static long human(String name, String account)
	{
		return PhantomsConfig.PHANTOM_ACCOUNT.equalsIgnoreCase(account) ? phantom(name) : key("a:" + account);
	}

	static boolean ordered(int worker, String name, String account, String customer, String buyerAccount, Outcome outcome, long paid, long usual)
	{
		return enabled() && (account != null) && (buyerAccount != null) &&
			report(Kind.CRAFT, worker, name, human(name, account), customer, human(customer, buyerAccount), outcome, PhantomReputeModel.value(paid, usual));
	}

	private static void report(Kind kind, int worker, String name, long self, Player customer, Outcome outcome, double quality)
	{
		report(kind, worker, name, self, customer.getName(), human(customer), outcome, quality);
	}

	private static boolean report(Kind kind, int worker, String name, long self, String customer, long voter, Outcome outcome, double quality)
	{
		final long now = now();
		if (!model().report(kind, worker, name, self, voter, outcome, quality, now))
		{
			return false;
		}
		if ((outcome != Outcome.DONE) || (kind != Kind.TRADE))
		{
			final Standing s = MODEL.standing(kind, worker, now);
			LOGGER.info(PhantomRepute.class.getSimpleName() + ": " + kind + " " + name + " for " + customer + ": " + outcome + ", standing " + Math.round(s.score() * 100) + " from " + s.people() + ".");
		}
		dirty();
		return true;
	}

	/**
	 * Сделка в личной лавке. Имя получает хозяин лавки; возврат той же вещи и повтор той же сделки не считаются.
	 * @param keeper хозяин лавки
	 * @param visitor кто пришёл
	 * @param price цена за штуку
	 * @param keeperBuys лавка скупает
	 */
	static void dealt(Player keeper, Player visitor, int itemId, long count, long price, boolean keeperBuys)
	{
		if (!enabled() || (count <= 0) || (price <= 0))
		{
			return;
		}
		final long owner = human(keeper);
		final long guest = human(visitor);
		if (!model().flow(keeperBuys ? owner : guest, keeperBuys ? guest : owner, count * price, now()))
		{
			return;
		}
		final ItemTemplate item = ItemData.getInstance().getTemplate(itemId);
		final double reference = item == null ? 0 : item.getReferencePrice();
		// Скупка хороша, когда даёт больше NPC (полцены магазина). Наценку за рейты фантом берёт не от жадности.
		final double quality = keeperBuys ? PhantomReputeModel.value(Math.round(reference / 2), price)
			: PhantomReputeModel.value(price, Math.round(reference * (PhantomManager.getInstance().isPhantom(keeper) ? PhantomMarket.rateFactor() : 1)));
		report(Kind.TRADE, keeper.getObjectId(), keeper.getName(), owner, visitor, Outcome.DONE, quality);
	}

	// ---------- Заказ кожи (PhantomCraftOrders) ----------

	/**
	 * Открытый заказ ждёт встречи. По этим взглядам видно, кто кого не дождался.
	 * @param customerReady заказчик в городе со всеми материалами
	 * @param makerHere мастер в мире и в городе
	 */
	static void watch(UUID order, boolean customerReady, boolean makerHere)
	{
		if (!enabled())
		{
			return;
		}
		synchronized (WATCHED)
		{
			if (WATCHED.size() > 1000)
			{
				WATCHED.clear(); // брошенные заказы вышедших из мира: без записи виноватым мастер не станет
			}
			final int[] seen = WATCHED.computeIfAbsent(order, k -> new int[4]);
			seen[0]++;
			seen[1] += makerHere ? 1 : 0;
			seen[2] += customerReady && !makerHere ? 1 : 0;
			seen[3] += customerReady && makerHere ? 1 : 0;
		}
	}

	/** Живой исполнитель сорвал дело, и в игре его сейчас может не быть. */
	static void failed(Kind kind, int worker, String name, Player customer)
	{
		failed(kind, worker, name, customer, Outcome.FAILED);
	}

	static void failed(Kind kind, int worker, String name, Player customer, Outcome outcome)
	{
		if (enabled() && (customer != null))
		{
			report(kind, worker, name, key("c:" + worker), customer, outcome, 0);
		}
	}

	/** Заказ исполнен в срок. */
	static void crafted(UUID order, Player maker, Player customer, long paid, long usual)
	{
		forget(order);
		report(Kind.CRAFT, maker, customer, Outcome.DONE, paid, usual);
	}

	/**
	 * Срок вышел, плата вернулась. Мастер виноват, только если заказчик ждал в городе со всеми материалами и ни разу его не застал, а сам мастер пропадал больше половины срока.
	 */
	static void expired(UUID order, int maker, Player customer)
	{
		final int[] seen = forget(order);
		if (!enabled() || (seen == null))
		{
			return;
		}
		final boolean met = (seen[2] > 0) && (seen[3] == 0) && ((seen[1] * 2) < seen[0]);
		final String name = CharInfoTable.getInstance().getNameById(maker);
		if ((name != null) && !name.isEmpty())
		{
			report(Kind.CRAFT, maker, name, phantom(name), customer, PhantomReputeModel.judge(0, 0, met), 0);
		}
	}

	static int[] forget(UUID order)
	{
		synchronized (WATCHED)
		{
			return WATCHED.remove(order);
		}
	}

	// ---------- К кому идти ----------

	static Standing standing(Kind kind, Player worker)
	{
		return model().standing(kind, worker.getObjectId(), now());
	}

	/** Заказчик у него обжёгся и помнит об этом. */
	static boolean shuns(Player customer, Player worker, Kind kind)
	{
		if (!enabled())
		{
			return false;
		}
		final Double own = model().own(kind, worker.getObjectId(), human(customer), now());
		return (own != null) && (own < PhantomReputeModel.BAD);
	}

	/**
	 * @param workers кто может взяться
	 * @return они же, лучшие первыми, без тех, у кого заказчик обжёгся. Изредка первым стоит новичок: иначе имени ему не заработать. Ключ выключен — список прежний
	 */
	static List<Player> choose(Player customer, Collection<Player> workers, Kind kind)
	{
		final List<Player> list = new ArrayList<>(workers);
		if (!enabled())
		{
			return list;
		}
		final long now = now();
		final long human = human(customer);
		final Map<Player, Double> trust = new HashMap<>();
		final List<Player> fresh = new ArrayList<>();
		list.removeIf(worker -> shuns(customer, worker, kind));
		for (Player worker : list)
		{
			trust.put(worker, model().trust(kind, worker.getObjectId(), human, now));
			if (MODEL.standing(kind, worker.getObjectId(), now).fresh())
			{
				fresh.add(worker);
			}
		}
		list.sort(Comparator.comparingDouble(worker -> -trust.get(worker)));
		if (!fresh.isEmpty() && (fresh.size() < list.size()) && (Rnd.get(100) < NEWCOMER_CHANCE))
		{
			final Player lucky = fresh.get(Rnd.get(fresh.size()));
			list.remove(lucky);
			list.add(0, lucky);
		}
		return list;
	}

	/**
	 * Цена, с которой пешка сравнивает лавки: у продавца с добрым именем она кажется ниже. Платит всё равно по настоящей.
	 */
	static long asking(Player customer, Player seller, long price)
	{
		if (!enabled())
		{
			return price;
		}
		final double trust = model().trust(Kind.TRADE, seller.getObjectId(), human(customer), now());
		return Math.max(1, Math.round(price * (1 + ((PhantomReputeModel.NEUTRAL - trust) * PRICE_SPAN))));
	}

	// ---------- Совет живому ----------

	/** @return о чём спросили: у кого заказать или у кого покупать; {@code null} — не об этом */
	static Kind question(String text)
	{
		if ((text == null) || (text.length() > 90))
		{
			return null;
		}
		final String line = text.strip().toLowerCase().replace('ё', 'е').replaceFirst("^[!+]\\s*", "").replaceFirst("[!?.,)]+$", "").replaceAll("\\s+", " ");
		return CRAFTER.matcher(line).matches() ? Kind.CRAFT : TRADER.matcher(line).matches() ? Kind.TRADE : null;
	}

	/**
	 * Вопрос в торговом чате или крике: отвечает в личку охотник рядом, лучше тот, у кого есть свой опыт.
	 * @return ответит
	 */
	static boolean onChat(Player player, String text)
	{
		final Kind kind = enabled() ? question(text) : null;
		if ((kind == null) || !PhantomMarketChat.listens(player))
		{
			return false;
		}
		if (!asked(player))
		{
			return true;
		}
		final List<Player> open = open(player, kind);
		Player adviser = null;
		int seen = 0;
		for (Player hunter : World.getVisibleObjectsInRange(player, Player.class, PhantomMarket.MARKET_RANGE))
		{
			if (!PhantomHunterManager.getInstance().isHunter(hunter) || PhantomManager.getInstance().isSecret(hunter) || hunter.isInCombat() || hunter.isDead() || player.isSilenceMode(hunter.getObjectId()))
			{
				continue;
			}
			final Player best = best(hunter, open, kind);
			final boolean knows = (best != null) && (model().own(kind, best.getObjectId(), human(hunter), now()) != null);
			if ((adviser == null) || knows)
			{
				adviser = hunter;
			}
			if (knows || (++seen >= ADVISERS))
			{
				break;
			}
		}
		if (adviser == null)
		{
			return false;
		}
		advise(player, adviser, kind);
		return true;
	}

	/** Вопрос охотнику в личку. */
	static boolean onWhisper(Player player, Player hunter, String text)
	{
		final Kind kind = enabled() ? question(text) : null;
		if ((kind == null) || !PhantomMarketChat.listens(player))
		{
			return false;
		}
		if (asked(player))
		{
			advise(player, hunter, kind);
		}
		return true;
	}

	/** @return спрашивает не слишком часто */
	private static boolean asked(Player player)
	{
		final long now = System.currentTimeMillis();
		synchronized (ASKED)
		{
			ASKED.values().removeIf(until -> until <= now);
			return ASKED.putIfAbsent(player.getObjectId(), now + ADVICE_GAP) == null;
		}
	}

	private static void advise(Player player, Player hunter, Kind kind)
	{
		ThreadPool.schedule(() ->
		{
			final Player best = best(hunter, open(player, kind), kind);
			PhantomCompanionManager.whisper(hunter, player, advice(hunter, best, kind));
			if ((best != null) && (best != hunter) && (standing(kind, best).score() >= PhantomReputeModel.NEUTRAL))
			{
				player.sendPacket(new RadarControl(0, 1, best.getX(), best.getY(), best.getZ()));
			}
		}, 1200);
	}

	/** Кто сейчас работает на рынке: сначала в городе спросившего, там пусто — на остальных. */
	private static List<Player> open(Player asker, Kind kind)
	{
		final PrivateStoreType type = kind == Kind.CRAFT ? PrivateStoreType.MANUFACTURE : PrivateStoreType.SELL;
		final List<Player> open = new ArrayList<>();
		for (Player worker : World.getPlayers())
		{
			if ((worker != asker) && (worker.getPrivateStoreType() == type) && !PhantomManager.getInstance().isSecret(worker) && (PhantomMarketTowns.of(worker) != null))
			{
				open.add(worker);
			}
		}
		if (PhantomMarketTowns.several())
		{
			final PhantomMarketTownModel.Town here = PhantomMarketTowns.of(asker);
			final List<Player> near = open.stream().filter(worker -> PhantomMarketTowns.of(worker) == here).toList();
			return near.isEmpty() ? open : near;
		}
		return open;
	}

	/** Кому из открытых охотник доверяет больше всех. */
	private static Player best(Player hunter, List<Player> open, Kind kind)
	{
		final long human = human(hunter);
		final long now = now();
		Player best = null;
		double bestTrust = 0;
		boolean bestFresh = false;
		for (Player worker : open)
		{
			final double trust = model().trust(kind, worker.getObjectId(), human, now);
			final boolean fresh = MODEL.standing(kind, worker.getObjectId(), now).fresh();
			// При равном доверии — тот, кого уже знают.
			if ((best == null) || (trust > bestTrust) || ((trust == bestTrust) && bestFresh && !fresh))
			{
				best = worker;
				bestTrust = trust;
				bestFresh = fresh;
			}
		}
		return best;
	}

	private static String advice(Player hunter, Player best, Kind kind)
	{
		final boolean en = PhantomSpeech.en();
		if (best == null)
		{
			return kind == Kind.CRAFT ? (PhantomMarketTowns.several() ? (en ? "nobody has a workshop open right now, look in later: " + PhantomMarketTowns.names(true) : "сейчас никто мастерскую не держит, загляни позже: " + PhantomMarketTowns.names(false)) : en ? "nobody has a workshop open in Giran right now, look in later" : "сейчас в Гиране никто мастерскую не держит, загляни позже") : (en ? "no stores open on the square right now" : "сейчас на площади никто не торгует");
		}
		final PhantomMarketTownModel.Town town = PhantomMarketTowns.name(best);
		if (best == hunter)
		{
			return kind == Kind.CRAFT ? (en ? "order from me, I'm sitting on the " + town.en() + " square" : "да у меня заказывай, сижу на площади " + town.of()) : (en ? "have a look at my store on the " + town.en() + " square" : "да у меня глянь, сижу на площади " + town.of());
		}
		final Standing s = standing(kind, best);
		if (s.fresh())
		{
			return en ? "nobody with a name is open now. " + best.getName() + " is new, no complaints so far, give it a try" : "проверенных сейчас нет. Есть " + best.getName() + ", имени пока нет, но и жалоб тоже. Попробуй";
		}
		final Double own = model().own(kind, best.getObjectId(), human(hunter), now());
		final String deals = en ? "customers: " + s.people() + ", deals done: " + s.done() + ", failed: " + s.broken() : "заказчиков " + s.people() + ", удачных сделок " + s.done() + ", сорванных " + s.broken();
		if (s.score() < (PhantomReputeModel.NEUTRAL - 0.05))
		{
			return en ? "nobody worth recommending now. " + best.getName() + " is open, but " + deals : "сейчас никого не посоветую. Открыто у " + best.getName() + ", но " + deals;
		}
		final String mine = (own == null) || (own < 0.7) ? "" : en ? " I dealt there myself, it was fine." : " Сам там бывал, всё нормально.";
		return en ? best.getName() + ", on the " + town.en() + " square: " + deals + "." + mine : best.getName() + ", на площади " + town.of() + ": " + deals + "." + mine;
	}

	// ---------- Файл ----------

	private static void dirty()
	{
		if (!unread && SAVING.compareAndSet(false, true))
		{
			ThreadPool.schedule(PhantomRepute::save, SAVE_DELAY);
		}
	}

	private static void save()
	{
		SAVING.set(false);
		try
		{
			MODEL.forget(now());
			PhantomFiles.replace(FILE, MODEL.save());
		}
		catch (IOException | RuntimeException e)
		{
			LOGGER.log(Level.WARNING, PhantomRepute.class.getSimpleName() + ": " + FILE + " not saved, will be after the next deal.", e);
		}
	}

	private static synchronized void load()
	{
		if (loaded)
		{
			return;
		}
		try
		{
			if (Files.isRegularFile(FILE))
			{
				final int broken = MODEL.load(Files.readAllLines(FILE, StandardCharsets.UTF_8));
				if (broken > 0)
				{
					Files.copy(FILE, FILE.resolveSibling(FILE.getFileName() + ".bad"), StandardCopyOption.REPLACE_EXISTING);
					LOGGER.warning(PhantomRepute.class.getSimpleName() + ": " + broken + " lines of " + FILE + " are damaged and skipped, a copy is in .bad.");
				}
			}
		}
		catch (IOException | RuntimeException e)
		{
			LOGGER.log(Level.WARNING, PhantomRepute.class.getSimpleName() + ": " + FILE + " not read, nothing will be written over it until the restart.", e);
			unread = true;
		}
		loaded = true;
	}
}
