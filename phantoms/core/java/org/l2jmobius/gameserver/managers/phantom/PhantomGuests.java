// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;

/**
 * Настоящий герой, который живёт как пешка: {@code .pilot} и «оставить с ИИ» на выходе (docs/PHANTOMS.md, раздел 4.250). Думает за него {@link PhantomHunterManager}, поэтому для модуля он фантом
 * ({@link PhantomManager#isPhantom}), но гость: в списках охотников его нет, и всё, что решают за всех сразу, — кланы, ПК, осады, Олимпиада, расписание суток, выход из мира — его не касается.
 * Здесь же сторож: что лежало в сумке до ИИ, пешка не продаёт и не отдаёт, а тратит не больше доли кошелька ({@code HunterPilotSpend}).
 */
public final class PhantomGuests
{
	private static final class Guest
	{
		final Player player;
		final PhantomTemplate template;
		/** Замок сеанса: под ним герой думает, под ним же его забирает хозяин. */
		final ReentrantLock lock;
		/** Вещи хозяина. Стопка — целиком: добытое сверху от неё не отличить. */
		final Set<Integer> bag = ConcurrentHashMap.newKeySet();
		/** Сколько соск, банок и стрел ему дали под ИИ: их не жечь. */
		final Map<Integer, Long> gifts = new ConcurrentHashMap<>();
		/** Ниже этого кошелёк не опускается. Заработанное под ИИ на охоте и продаже тратится свободно, награда — нет. */
		final AtomicLong floor = new AtomicLong();
		final int percent = Math.clamp(PhantomHuntersConfig.HUNTER_PILOT_SPEND, 0, 100);
		
		Guest(Player player, PhantomTemplate template, ReentrantLock lock)
		{
			this.player = player;
			this.template = template;
			this.lock = lock;
			for (Item item : player.getInventory().getItems())
			{
				bag.add(item.getObjectId());
			}
			final long adena = player.getAdena();
			floor.set(adena - ((adena / 100) * percent));
		}

		/** Хозяин забирал героя и включил снова: доля — та же самая, а не новая половина от остатка. Нажитое им самим за перерыв делится, как при первом включении; подаренное не жгут по-прежнему. */
		void resume(Past past)
		{
			if ((past == null) || (past.percent != percent) || ((System.currentTimeMillis() - past.at) > MEMORY))
			{
				return;
			}
			final long adena = player.getAdena();
			final long more = adena - past.adena;
			floor.set(more > 0 ? (past.floor + more) - ((more / 100) * percent) : Math.min(past.floor, adena));
			past.gifts.forEach((itemId, count) ->
			{
				final Item item = player.getInventory().getItemByItemId(itemId);
				if (item != null)
				{
					gifts.put(itemId, Math.min(count, item.getCount()));
				}
			});
		}
	}
	
	/** С чем кончился прошлый сеанс. Помнится, пока сервер не перезапущен, и не дольше {@link #MEMORY}. */
	private record Past(long floor, long adena, int percent, Map<Integer, Long> gifts, long at)
	{
	}

	private static final long MEMORY = 12 * 3600000L;
	private static final Map<Integer, Past> PAST = new ConcurrentHashMap<>();

	/** Что лежит на земле, потому что это бросил живой: подобрал герой — подарок, а не добыча. */
	private static final Map<Integer, Thrown> THROWN = new ConcurrentHashMap<>();
	private static final int THROWN_MAX = 2000;

	private record Thrown(Item item, int itemId, long count)
	{
	}

	private static final Map<Integer, Guest> GUESTS = new ConcurrentHashMap<>();
	private static final Map<String, Guest> NAMES = new ConcurrentHashMap<>();
	
	private PhantomGuests()
	{
	}
	
	private static Guest of(Player player)
	{
		if ((player == null) || GUESTS.isEmpty())
		{
			return null;
		}
		// Номер после перезахода тот же, а персонаж в памяти уже другой: им играет хозяин.
		final Guest guest = GUESTS.get(player.getObjectId());
		return (guest != null) && (guest.player == player) ? guest : null;
	}
	
	/**
	 * @return это герой живого хозяина, и сейчас его ведёт мозг пешки
	 */
	public static boolean is(Player player)
	{
		return of(player) != null;
	}
	
	/** То же, где под рукой только имя (глава клана, член клана). */
	public static boolean named(String name)
	{
		return (name != null) && !NAMES.isEmpty() && NAMES.containsKey(name.toLowerCase());
	}
	
	/** За героем смотрит хозяин: клиент подключён, хотя управляет ИИ. */
	public static boolean watched(Player player)
	{
		return is(player) && (player.getClient() != null) && !player.getClient().isDetached();
	}
	
	static PhantomTemplate template(String name)
	{
		final Guest guest = NAMES.isEmpty() ? null : NAMES.get(name);
		return guest == null ? null : guest.template;
	}
	
	/** @return герой в мире по своему шаблону; {@code null} — шаблон не гостя или героя уже нет */
	static Player player(PhantomTemplate template)
	{
		final Guest guest = NAMES.isEmpty() ? null : NAMES.get(template.getName().toLowerCase());
		return (guest != null) && (guest.template == template) && (World.getPlayer(guest.player.getObjectId()) == guest.player) ? guest.player : null;
	}
	
	static ReentrantLock lock(String name)
	{
		final Guest guest = (name == null) || NAMES.isEmpty() ? null : NAMES.get(name.toLowerCase());
		return guest == null ? null : guest.lock;
	}
	
	static ReentrantLock lock(Player player)
	{
		final Guest guest = of(player);
		return guest == null ? null : guest.lock;
	}
	
	/**
	 * @return вещь лежала у героя до ИИ: не продавать, не разбивать, не отдавать
	 */
	static boolean keeps(Player player, Item item)
	{
		final Guest guest = of(player);
		return (guest != null) && (item != null) && guest.bag.contains(item.getObjectId());
	}
	
	/**
	 * Герою что-то дали. Его, ИИ-шное, — только то, что он сам выбил, поднял, выручил и купил. Всё прочее — награда за квест, подарок, письмо, коробка — вещь хозяина с этой же минуты: не продавать, не тратить и
	 * не надевать вместо его вещей. Зовёт врезка в сумке High Five ({@code X10World.itemObtained}) сразу после выдачи.
	 */
	public static void received(Player player, ItemProcessType process, int itemId, long count)
	{
		// Подобрал кто угодно — на земле этого больше нет.
		final boolean thrown = !THROWN.isEmpty() && ((process == ItemProcessType.PICKUP) || (process == ItemProcessType.LOOT)) && thrown(itemId, count);
		final Guest guest = of(player);
		if ((guest == null) || (count <= 0) || (!thrown && ((process == ItemProcessType.LOOT) || (process == ItemProcessType.PICKUP) || (process == ItemProcessType.SWEEP) || (process == ItemProcessType.BUY) || (process == ItemProcessType.SELL))))
		{
			return;
		}
		if (itemId == Inventory.ADENA_ID)
		{
			guest.floor.addAndGet(count);
			return;
		}
		guest.gifts.merge(itemId, count, Long::sum);
		for (Item item : player.getInventory().getAllItemsByItemId(itemId))
		{
			guest.bag.add(item.getObjectId());
		}
	}

	/** Товарищ по пати добавил ему на билет ({@code PhantomFares}): деньги пришли как подарок, но на билет и даны. */
	static void lent(Player player, long amount)
	{
		final Guest guest = of(player);
		if (guest != null)
		{
			guest.floor.addAndGet(-amount);
		}
	}

	/** Вещь выбросили из сумки. Брошенное живым (и самим героем) — не добыча. Зовёт слушатель High Five ({@code X10World.start}). */
	public static void dropped(Player player, Item item)
	{
		if ((player == null) || (item == null) || (PhantomManager.getInstance().isPhantom(player) && !is(player)))
		{
			return;
		}
		if (THROWN.size() >= THROWN_MAX)
		{
			THROWN.values().removeIf(old -> !old.item.isSpawned());
		}
		THROWN.put(item.getObjectId(), new Thrown(item, item.getId(), item.getCount()));
	}

	/** Врезка у сумки знает только номер и число: это та стопка, что лежала на земле и больше не лежит. */
	private static boolean thrown(int itemId, long count)
	{
		return THROWN.values().stream().filter(one -> (one.itemId == itemId) && (one.count == count) && !one.item.isSpawned()).findFirst().filter(one -> THROWN.remove(one.item.getObjectId(), one)).isPresent();
	}

	// ---------- Что на нём надето ----------

	/** Своё того же грейда лучше хозяйского заметно, если дороже хотя бы на четверть. */
	private static final int NOTABLE = 125;

	/** @return эту вещь из сумки ему можно надеть. Хозяйскую — только в пустое место: снять с героя надетое и надеть её решает хозяин. */
	static boolean mayWear(Player player, Item item)
	{
		return !is(player) || takesOff(player, item.getTemplate()).stream().allMatch(worn -> mayReplace(player, worn, item));
	}

	/** @return такую вещь ему есть смысл купить: и надеть её можно, и у хозяина такой же в сумке не лежит */
	static boolean mayBuy(Player player, ItemTemplate item)
	{
		return !is(player) || (!spare(player, item.getId()) && takesOff(player, item).stream().allMatch(worn -> mayReplace(player, worn, item)));
	}

	/** То же для бижутерии: место выбирает прилавок. */
	static boolean mayBuy(Player player, int slot, int itemId)
	{
		final ItemTemplate item = is(player) && (itemId > 0) ? ItemData.getInstance().getTemplate(itemId) : null;
		return (item == null) || (!spare(player, itemId) && mayReplace(player, player.getInventory().getPaperdollItem(slot), item));
	}

	/** @return у хозяина такая же лежит ненадетой: надеть её или нет, решит он, а вторая ни к чему */
	static boolean spare(Player player, int itemId)
	{
		return is(player) && player.getInventory().getAllItemsByItemId(itemId).stream().anyMatch(item -> !item.isEquipped() && keeps(player, item));
	}

	static boolean mayReplace(Player player, Item worn, Item next)
	{
		return (worn == null) || !is(player) || (!keeps(player, next) && mayReplace(player, worn, next.getTemplate()));
	}

	/**
	 * Надетое хозяином герой меняет только на заметно лучшее своё — купленное или добытое: старший грейд или тот же, но дороже на четверть. Точёное, с аугментом или атрибутом, геройское и собранный комплект не снимает
	 * никогда. То, что надел сам, меняет, как пешка.
	 * @param next вещь не хозяйская
	 */
	static boolean mayReplace(Player player, Item worn, ItemTemplate next)
	{
		if ((worn == null) || !keeps(player, worn))
		{
			return true;
		}
		if ((worn.getEnchantLevel() > 0) || worn.isAugmented() || worn.getTemplate().isHeroItem() || PhantomCompat.treasured(player, worn))
		{
			return false;
		}
		final int grade = next.getCrystalType().getLevel() - worn.getTemplate().getCrystalType().getLevel();
		return (grade > 0) || ((grade == 0) && ((next.getReferencePrice() * 100) >= (worn.getTemplate().getReferencePrice() * NOTABLE)));
	}

	/** Что придётся снять. Бижутерии на два места хватит одного: пустого или с тем, что снять можно. Стрелы и наживка не в счёт. */
	private static List<Item> takesOff(Player player, ItemTemplate item)
	{
		final Inventory bag = player.getInventory();
		final BodyPart part = item.getBodyPart();
		if (PhantomHunterOutfit.JEWELS.contains(part))
		{
			Item last = null;
			for (int slot : PhantomHunterOutfit.jewelSlots(part))
			{
				last = bag.getPaperdollItem(slot);
				if ((last == null) || mayReplace(player, last, item))
				{
					break;
				}
			}
			return last == null ? List.of() : List.of(last);
		}
		final List<Item> off = new ArrayList<>();
		final int slot = BodyPart.getPaperdollIndex(part);
		off.add(slot < 0 ? null : bag.getPaperdollItem(slot));
		if (part == BodyPart.LR_HAND)
		{
			off.add(bag.getPaperdollItem(Inventory.PAPERDOLL_LHAND));
		}
		else if ((part == BodyPart.L_HAND) && (PhantomHunterOutfit.wornBodyPart(player, Inventory.PAPERDOLL_RHAND) == BodyPart.LR_HAND))
		{
			off.add(bag.getPaperdollItem(Inventory.PAPERDOLL_RHAND));
		}
		else if (part == BodyPart.FULL_ARMOR)
		{
			off.add(bag.getPaperdollItem(Inventory.PAPERDOLL_LEGS));
		}
		else if ((part == BodyPart.LEGS) && (PhantomHunterOutfit.wornBodyPart(player, Inventory.PAPERDOLL_CHEST) == BodyPart.FULL_ARMOR))
		{
			off.add(bag.getPaperdollItem(Inventory.PAPERDOLL_CHEST));
		}
		off.removeIf(worn -> (worn == null) || worn.isEtcItem());
		return off;
	}

	/** Такт ИИ — секунда-две: столько штук автобой успеет сжечь, пока заметит. */
	private static final int GUARD = 20;

	/**
	 * @param have сколько лежит в сумке
	 * @return сколько из них можно сжечь: подаренное под ИИ не в счёт
	 */
	static long free(Player player, int itemId, long have)
	{
		final Guest guest = have > 0 ? of(player) : null;
		final long gift = guest == null ? 0 : guest.gifts.getOrDefault(itemId, 0L);
		return gift == 0 ? have : (have - gift) > GUARD ? have - gift : 0;
	}

	/** @return ему дарили что-нибудь за этот сеанс */
	static boolean gifted(Player player)
	{
		final Guest guest = of(player);
		return (guest != null) && !guest.gifts.isEmpty();
	}

	/**
	 * @return сколько адены можно тратить: у пешки — всё, у героя — сверх нетронутой доли хозяина
	 */
	static long purse(Player player)
	{
		final Guest guest = of(player);
		return guest == null ? player.getAdena() : Math.max(0, player.getAdena() - guest.floor.get());
	}
	
	/** Героя берёт мозг пешки. Зовёт только {@link PhantomHunterManager#adoptGuest}. */
	static PhantomTemplate open(Player player, ReentrantLock lock)
	{
		final PhantomTemplate template = describe(player);
		final Guest guest = new Guest(player, template, lock);
		guest.resume(PAST.remove(player.getObjectId()));
		GUESTS.put(player.getObjectId(), guest);
		NAMES.put(player.getName().toLowerCase(), guest);
		return template;
	}
	
	static void close(Player player)
	{
		PhantomClassCards.forget(player);
		final Guest guest = of(player);
		if (guest != null)
		{
			remember(guest);
			GUESTS.remove(player.getObjectId(), guest);
			NAMES.values().remove(guest);
		}
	}
	
	private static void remember(Guest guest)
	{
		PAST.put(guest.player.getObjectId(), new Past(guest.floor.get(), guest.player.getAdena(), guest.percent, Map.copyOf(guest.gifts), System.currentTimeMillis()));
	}

	/** Героя в мире уже нет: снять запись по шаблону. */
	static void drop(PhantomTemplate template)
	{
		final Guest guest = NAMES.get(template.getName().toLowerCase());
		if ((guest != null) && (guest.template == template))
		{
			remember(guest);
			GUESTS.remove(guest.player.getObjectId(), guest);
			NAMES.values().remove(guest);
		}
	}
	
	/** Шаблон под него: профессии заканчиваются нынешней, поэтому новой пешка ему не выберет; вещи присматривает, как пешка той же ветки. */
	private static PhantomTemplate describe(Player player)
	{
		final LinkedList<Integer> line = new LinkedList<>();
		for (PlayerClass step = player.getPlayerClass(); step != null; step = step.getParent())
		{
			line.addFirst(step.getId());
		}
		final int[] classes = line.stream().mapToInt(Integer::intValue).toArray();
		final PhantomTemplate peer = PhantomData.getInstance().getHunters().stream().filter(other -> other.plays(player.getPlayerClass().getId())).findFirst().orElse(null);
		final PhantomTemplate.Role role = PhantomTemplate.Role.valueOf(PhantomConsta.role(player).name());
		final List<PhantomTemplate.Gear> gear = peer == null ? Collections.emptyList() : peer.getAllGear();
		return new PhantomTemplate(player.getName(), role, player.getAppearance().isFemale(), player.getAppearance().getFace(), player.getAppearance().getHairStyle(), player.getAppearance().getHairColor(), classes, new Location(player.getX(), player.getY(), player.getZ(), player.getHeading()), gear, "", "hunter", 1);
	}
}
