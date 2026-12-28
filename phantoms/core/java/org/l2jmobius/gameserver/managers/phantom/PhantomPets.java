// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharSummonTable;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Pet;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;

/**
 * Кукабарра и буйвол по своей дудочке ({@code HunterBabyPets}) или обычные петы у части охотников ({@code HunterPets}). Волк с 15-го, хетчлинг с 35-го, страйдер с 55-го; вид (ветер, звезда, сумерки) стабилен по имени.
 * Ошейник или флейта покупается один раз за адену охотника, корм — тоже (пачкой в городе). Пет голоден — хозяин тратит корм. Страйдер ходит рядом, как другие петы:
 * верхом охотник не ездит, посадка снимает оружие. Мёртвого пета охотник поднимает и отзывает. Призыватели пета не заводят: слот занят слугой.
 */
public final class PhantomPets
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPets.class.getName());

	/** Дудочки малышей и улучшенных питомцев в High Five. */
	static final int BIRD = 6650;
	static final int BUFFALO = 6648;
	static final int ADULT_BIRD = 10313;
	static final int ADULT_BUFFALO = 10311;
	private static final int BABY_FOOD = 7582;
	private static final int ADULT_FOOD = 10425;
	private static final Set<Integer> NO_FOOD = ConcurrentHashMap.newKeySet();

	/** Wolf Collar (волк). */
	private static final int WOLF_COLLAR = 2375;
	/** Цена Wolf Collar: в датапаке High Five её нет (price), покупка без неё не прошла бы. */
	private static final long WOLF_COLLAR_PRICE = 15000;
	/** Dragonflute of Wind / Star / Twilight (хетчлинги). */
	private static final int[] HATCHLING =
	{
		3500,
		3501,
		3502
	};
	/** Dragon Bugle of Wind / Star / Twilight (страйдеры). */
	private static final int[] STRIDER =
	{
		4422,
		4423,
		4424
	};
	/** Food for Wolves. */
	private static final int WOLF_FOOD = 2515;
	/** Food for Hatchling. */
	private static final int HATCHLING_FOOD = 4038;
	/** Food for Strider. */
	private static final int STRIDER_FOOD = 5168;
	/** Тик пета — не чаще раза в столько на охотника. */
	private static final long TICK_GAP = 10000;
	/** Пачка корма, которую покупают в городе. */
	private static final long FOOD_PACK = 10;
	/** Сытость ниже этой доли — голоден, хозяин кормит. */
	private static final double HUNGRY = 0.5;
	/** Строка лога — не чаще раза в столько на охотника. */
	private static final long NOTE_GAP = 60000;

	/** objectId охотника → время прошлого тика пета. */
	private static final Map<Integer, Long> LAST = new ConcurrentHashMap<>();
	private static final Map<Integer, Long> LAST_NOTE = new ConcurrentHashMap<>();
	/** Что было в руках до посадки на страйдера: objectId оружия и щита (0 — пусто). */
	private static final Map<Integer, int[]> HANDS = new ConcurrentHashMap<>();

	private PhantomPets()
	{
	}

	/**
	 * Тик охотника: купить ошейник и корм, призвать, кормить, на страйдере в городе — верхом.
	 * @param player охотник
	 * @param inTown в городе (Phase.TOWN)
	 * @param now текущее время
	 */
	static void tick(Player player, boolean inTown, long now)
	{
		tick(player, inTown, now, false);
	}

	/** В группе обслуживаем только помощников с дудочкой. */
	static void tick(Player player, boolean inTown, long now, boolean babiesOnly)
	{
		final Summon current = pet(player);
		final boolean helper = PhantomCompat.BABY_PETS && (current instanceof Pet pet) && pet.getTemplate().isType("BabyPet");
		// После перечитывания конфига отозвать уже вызванного помощника, даже если оба ключа погашены.
		if ((!helper && !babies() && (babiesOnly || !PhantomHuntersConfig.HUNTER_PETS)) || PhantomFarLife.getInstance().isFar(player))
		{
			return;
		}
		final int id = player.getObjectId();
		final Long last = LAST.get(id);
		if ((last != null) && ((now - last) < TICK_GAP) && !(helper && !babies()))
		{
			return;
		}
		if (player.isDead() || player.isTeleporting())
		{
			return;
		}
		// Пока с магом вместо голодной птицы ходит слуга, обычный выбор пета вернул бы 0.
		if (babies() && (current == null) && NO_FOOD.contains(id) && !restock(player, inTown))
		{
			LAST.put(id, now);
			return;
		}
		final int baby = babyCollar(player);
		if ((baby != 0) || helper)
		{
			LAST.put(player.getObjectId(), now);
			care(player, current, baby, inTown, now);
			return;
		}
		if (babiesOnly || !PhantomHuntersConfig.HUNTER_PETS || player.isSitting() || player.isInStoreMode())
		{
			return;
		}
		if (!wantsPet(player))
		{
			// Пет остался с уровней до призыва (призыватель выучил слугу) или доля петов урезана: отозвать, иначе слот занят и слуга не встанет.
			if (current != null)
			{
				LAST.put(player.getObjectId(), now);
				putAway(player, current);
				note(player, "puts the pet away: no pet for this hunter", now);
			}
			return;
		}
		final int collarId = collarFor(player);
		if (collarId == 0)
		{
			return;
		}
		LAST.put(player.getObjectId(), now);

		// Мёртвый пет: Mobius держит труп до распада, и другого призвать нельзя. Охотник поднимает его и отзывает, следующий тик позовёт снова.
		if ((current != null) && current.isDead())
		{
			putAway(player, current);
			note(player, "picks up the dead pet", now);
			return;
		}

		// Переход с меньшего пета: старый ошейник ещё в сумке, а нового нет — отозвать старого пета, новый купим дальше.
		final int prevId = smallerCollar(collarId);
		if ((prevId != 0) && (player.getInventory().getItemByItemId(collarId) == null) && (player.getInventory().getItemByItemId(prevId) != null))
		{
			final Summon old = pet(player);
			if (old != null)
			{
				unsummon(player, old);
				note(player, "puts away the old pet", now);
				return;
			}
			if (player.isMounted())
			{
				dismount(player); // старый страйдер под седлом — слезть, отозвать на следующем тике
				return;
			}
		}

		// Ошейника нет: покупаем один раз, только в городе.
		if (player.getInventory().getItemByItemId(collarId) == null)
		{
			// Идёт за птичкой или бычком — копит на них, а место пета одно.
			if (!inTown || PhantomRealQuests.awaitsPet(player) || !buy(player, collarId, 1))
			{
				return;
			}
		}

		// Корм: в городе запас ниже трёх штук — взять пачку.
		final int foodId = foodFor(collarId);
		if (inTown && (countOf(player, foodId) < 3))
		{
			buy(player, foodId, FOOD_PACK);
		}

		// Верхом охотник не ездит: посадка снимает оружие, а городская закупка видит пустые руки и покупает новое (самопроверка L2HUBKITS). Сидит верхом с прежней сборки — слезть.
		if (player.isMounted())
		{
			dismount(player);
			return;
		}

		// Пета нет и другого призыва нет — позвать своим ходом (обработчик предмета).
		final Summon pet = pet(player);
		if (pet == null)
		{
			if (PhantomCompat.servitor(player) == null)
			{
				summon(player, player.getInventory().getItemByItemId(collarId));
			}
			return;
		}

		// Пет есть: голоден — хозяин кормит.
		if ((fed(pet) < HUNGRY) && (countOf(player, foodId) > 0))
		{
			feed(player, pet, foodId);
		}
	}

	static boolean babies()
	{
		return PhantomCompat.BABY_PETS && PhantomHuntersConfig.HUNTER_BABY_PETS;
	}

	/** Автобой пешки или героя под управлением ИИ не посылает помощника драться. */
	public static boolean supportOnly(Player player, Summon summon)
	{
		return babies() && (summon instanceof Pet pet) && pet.getTemplate().isType("BabyPet") && PhantomManager.getInstance().isPhantom(player);
	}

	/** Изученный до 40-го призыв кота, единорога или тени остаётся и у стихийных магов. Дудочка занимает тот же слот. */
	static boolean prefersBird(Player player, int skillId)
	{
		if (!babies())
		{
			return false;
		}
		return switch (skillId)
		{
			case 1111, 1225, 1226, 1227, 1128, 1228 -> switch (player.getPlayerClass().getId())
			{
				case 11, 26, 39, 12, 27, 40, 94, 103, 110 -> !NO_FOOD.contains(player.getObjectId()) && ((countOf(player, BIRD) > 0) || (countOf(player, ADULT_BIRD) > 0)) && PhantomRelations.isHunter(player);
				default -> false;
			};
			default -> false;
		};
	}

	/** Только настоящая дудочка. Билет или деньги сами по себе питомца не дают. */
	static int babyCollar(Player player)
	{
		final int collar = whistle(player);
		return ((collar != 0) && (PhantomSummoner.summonSkill(player) == null)) ? collar : 0;
	}

	private static int whistle(Player player)
	{
		if (!babies() || summoner(player))
		{
			return 0;
		}
		// Баферу с физическим оружием тоже нужна мана. Выбор дудочки от смены оружия не меняется.
		final boolean mage = player.isMageClass();
		final int adult = mage ? ADULT_BIRD : ADULT_BUFFALO;
		final int young = mage ? BIRD : BUFFALO;
		return (countOf(player, adult) > 0) ? adult : ((countOf(player, young) > 0) ? young : 0);
	}

	/**
	 * Только перед настоящим призывом слуги, когда в мире ни питомца, ни слуги. У пешки нет клиентского действия, которое сняло бы отметку восстановления, а с ней призыв запрещён навсегда.
	 * Отметку снимает о любом питомце; сам он и его ошейник целы.
	 */
	static void beforeServitor(Player player)
	{
		if (!PhantomCompat.BABY_PETS || (pet(player) != null) || (PhantomCompat.servitor(player) != null))
		{
			return;
		}
		final int id = player.getObjectId();
		final Map<Integer, Integer> saved = CharSummonTable.getInstance().getPets();
		final Integer objectId = saved.get(id);
		if ((objectId != null) && PhantomRelations.isHunter(player))
		{
			saved.remove(id, objectId);
		}
	}

	/** @return птичка или бычок у него уже есть, любого возраста */
	static boolean owned(Player player)
	{
		return Stream.of(BIRD, BUFFALO, ADULT_BIRD, ADULT_BUFFALO).anyMatch(id -> countOf(player, id) > 0);
	}

	/** На пути есть профессия, которая выучит слугу: Dark Avenger, Necromancer, призыватели, Artisan. Дудочка у него потом лежала бы без дела. */
	static boolean servitorAhead(PhantomTemplate template)
	{
		return (template != null) && Stream.of(6, 13, 14, 28, 41, 56).anyMatch(template::plays);
	}

	private static boolean summoner(Player player)
	{
		return switch (player.getPlayerClass().getId())
		{
			case 14, 28, 41, 96, 104, 111 -> true;
			default -> false;
		};
	}

	/** Переходить на более дорогой корм только с запасом или деньгами на него. */
	static boolean canFeedAdult(Player player)
	{
		final long price = marketPrice(ADULT_FOOD);
		return (countOf(player, ADULT_FOOD) > 0) || ((price > 0) && (PhantomHunterOutfit.freeAdena(player) >= (price * FOOD_PACK)));
	}

	/** Дудочка новая: улучшена или только что получена за билет. В городе может оставаться меньше десяти секунд, а корм нужен свой. */
	static void improved(Player player)
	{
		LAST.remove(player.getObjectId());
		NO_FOOD.remove(player.getObjectId());
	}

	private static boolean babyItem(int id)
	{
		return (id == BIRD) || (id == BUFFALO) || (id == ADULT_BIRD) || (id == ADULT_BUFFALO);
	}

	private static int control(Summon summon)
	{
		final Item item = summon instanceof Pet pet ? pet.getControlItem() : null;
		return item == null ? 0 : item.getId();
	}

	private static int helperFood(int collar)
	{
		return ((collar == ADULT_BIRD) || (collar == ADULT_BUFFALO)) ? ADULT_FOOD : BABY_FOOD;
	}

	private static boolean restock(Player player, boolean inTown)
	{
		final int collar = whistle(player);
		final int food = helperFood(collar);
		if ((collar == 0) || (countOf(player, food) > 0) || (inTown && !player.isInStoreMode() && buy(player, food, FOOD_PACK)))
		{
			NO_FOOD.remove(player.getObjectId());
			return true;
		}
		return false;
	}

	private static void care(Player player, Summon current, int collar, boolean inTown, long now)
	{
		if ((current != null) && (current.isDead() || player.isInStoreMode() || (collar == 0) || (control(current) != collar)))
		{
			putAway(player, current);
			return;
		}
		if ((collar == 0) || player.isInStoreMode() || (player.isSitting() && (current == null)) || (PhantomCompat.servitor(player) != null))
		{
			return;
		}
		if (player.isMounted())
		{
			dismount(player);
			return;
		}

		final int foodId = helperFood(collar);
		if (inTown && (countOf(player, foodId) < 3))
		{
			buy(player, foodId, FOOD_PACK);
		}
		final int id = player.getObjectId();
		final Item food = player.getInventory().getItemByItemId(foodId);
		if (food != null)
		{
			NO_FOOD.remove(id);
		}
		if (current == null)
		{
			if (!NO_FOOD.contains(id))
			{
				summon(player, player.getInventory().getItemByItemId(collar));
			}
			return;
		}

		if (!inTown)
		{
			PhantomPetNeed.observe(player, collar, now);
		}
		// Реальная порция в сумке питомца. Когда и сколько съесть, решают Pet.FeedTask и PetFood с учётом рейтов.
		final Pet pet = (Pet) current;
		if (pet.getInventory().getItemByItemId(foodId) != null)
		{
			return;
		}
		if ((food != null) && pet.getInventory().validateCapacity(food) && pet.getInventory().validateWeight(food, 1)
			&& (player.getInventory().transferItem(ItemProcessType.TRANSFER, food.getObjectId(), 1, pet.getInventory(), player, pet) != null))
		{
			return;
		}
		if (fed(pet) < 0.25)
		{
			NO_FOOD.add(id);
			putAway(player, pet);
			note(player, "puts the hungry pet away", now);
		}
	}

	/** Отзываем только малыша. У взрослого ускоренный темп охоты нельзя переносить на полный опыт без расхода корма. */
	static boolean canRecall(Player player)
	{
		return canRecall(player, pet(player));
	}

	private static boolean canRecall(Player player, Summon current)
	{
		final int collar = control(current);
		return babies() && (current != null) && !current.isDead() && ((collar == BIRD) || (collar == BUFFALO)) && PhantomRelations.isHunter(player);
	}

	static boolean recallForFar(Player player)
	{
		final Summon current = pet(player);
		if (canRecall(player, current))
		{
			unsummon(player, current);
		}
		return PhantomCompat.farPlain(player, false);
	}

	/**
	 * @return ошейник, флейта, горн или корм пета: в хлам и в лавку не идут, иначе охотник продавал бы их в каждом городе и покупал снова
	 */
	static boolean isPetItem(int itemId)
	{
		return (itemId == WOLF_COLLAR) || (itemId == WOLF_FOOD) || (itemId == HATCHLING_FOOD) || (itemId == STRIDER_FOOD) || isQuestCollar(itemId)
			|| (PhantomCompat.BABY_PETS && (babyItem(itemId) || (itemId == BABY_FOOD) || (itemId == ADULT_FOOD) || (itemId == 7583) || (itemId == 7585)));
	}

	/**
	 * Отозвать пета; мёртвого сначала поднять: Mobius не отзывает труп.
	 */
	private static void putAway(Player player, Summon pet)
	{
		if (pet.isDead())
		{
			pet.doRevive();
		}
		unsummon(player, pet);
	}

	/**
	 * Слезть со страйдера перед лавкой: торговец верхом сидеть не может. Вне ключа и не верхом — ничего.
	 */
	static void leaveSaddle(Player player)
	{
		if (PhantomHuntersConfig.HUNTER_PETS && player.isMounted())
		{
			dismount(player);
		}
	}

	/**
	 * @return завёл бы этот охотник пета: не призыватель (слуга занимает слот) и попал в долю {@code HunterPetsShare}, выбор стабилен по имени
	 */
	static boolean wantsPet(Player player)
	{
		if ((babies() && summoner(player)) || PhantomSummoner.hasServitor(player))
		{
			return false;
		}
		return (Math.abs((player.getName().toLowerCase() + "#pet").hashCode()) % 100) < PhantomHuntersConfig.HUNTER_PETS_SHARE;
	}

	/**
	 * @return id предмета призыва по уровню: 0 — рано, волк, хетчлинг или страйдер; вид стабилен по имени
	 */
	static int collarFor(Player player)
	{
		final int level = player.getLevel();
		if (level < 15)
		{
			return 0;
		}
		if (level < 35)
		{
			return WOLF_COLLAR;
		}
		final int kind = Math.abs(player.getName().toLowerCase().hashCode()) % 3;
		return level < 55 ? HATCHLING[kind] : STRIDER[kind];
	}

	/**
	 * @return ошейник пета на ступень меньше (волк при 35+, хетчлинг при 55+), 0 — у волка
	 */
	private static int smallerCollar(int collarId)
	{
		if (collarId == WOLF_COLLAR)
		{
			return 0;
		}
		for (int i = 0; i < HATCHLING.length; i++)
		{
			if (HATCHLING[i] == collarId)
			{
				return WOLF_COLLAR;
			}
			if (STRIDER[i] == collarId)
			{
				return HATCHLING[i];
			}
		}
		return 0;
	}

	private static boolean isQuestCollar(int itemId)
	{
		for (int id : HATCHLING)
		{
			if (id == itemId)
			{
				return true;
			}
		}
		return isStrider(itemId);
	}

	private static boolean isStrider(int collarId)
	{
		for (int id : STRIDER)
		{
			if (id == collarId)
			{
				return true;
			}
		}
		return false;
	}

	private static int foodFor(int collarId)
	{
		return collarId == WOLF_COLLAR ? WOLF_FOOD : isStrider(collarId) ? STRIDER_FOOD : HATCHLING_FOOD;
	}

	private static long countOf(Player player, int itemId)
	{
		final Item item = player.getInventory().getItemByItemId(itemId);
		return item == null ? 0 : item.getCount();
	}

	/**
	 * Купить предмет за адену охотника: сначала списать адену, потом выдать.
	 * @return купил
	 */
	private static boolean buy(Player player, int itemId, long count)
	{
		long price = marketPrice(itemId);
		// У Wolf Collar в датапаке High Five цены нет: своя, как у пачки банок.
		if ((price <= 0) && (itemId == WOLF_COLLAR))
		{
			price = WOLF_COLLAR_PRICE;
		}
		if (price <= 0)
		{
			return false;
		}
		// Флейта и горн — квестовые: дороже и реже. Корм — по обычной цене.
		if (isQuestCollar(itemId))
		{
			price *= 3;
		}
		final long total = price * count;
		if (PhantomHunterOutfit.freeAdena(player) < total)
		{
			return false;
		}
		if (!PhantomCompat.reduceAdena(player, ItemProcessType.BUY, total, player, false))
		{
			return false;
		}
		PhantomMarketMemory.deal(itemId, count, price, true, 1, PhantomMarketMemory.Origin.SYSTEM); // цена за штуку, не за пачку; продавца нет
		PhantomCompat.addItem(player, ItemProcessType.BUY, itemId, count, player);
		note(player, "buys pet gear (" + itemId + " x" + count + ")", System.currentTimeMillis());
		return true;
	}

	private static long marketPrice(int itemId)
	{
		final ItemTemplate item = ItemData.getInstance().getTemplate(itemId);
		return item == null ? 0 : Math.round(item.getReferencePrice() * PhantomMarketMemory.factor(itemId));
	}

	private static Summon pet(Player player)
	{
		return PhantomCompat.pet(player);
	}

	private static void summon(Player player, Item collar)
	{
		// Как обработчик ошейника: не в бою и не во время каста — иначе призыв сорвётся.
		if ((collar == null) || player.isInCombat() || player.isCastingNow() || player.isAllSkillsDisabled())
		{
			return;
		}
		if (PhantomCompat.summonPet(player, collar))
		{
			note(player, "summons a pet", System.currentTimeMillis());
		}
	}

	private static void unsummon(Player player, Summon pet)
	{
		pet.unSummon(player);
	}

	private static double fed(Summon pet)
	{
		try
		{
			return ((Pet) pet).getCurrentFed() / (double) ((Pet) pet).getMaxFed();
		}
		catch (Exception e)
		{
			return 1.0;
		}
	}

	/**
	 * Накормить: сначала забрать корм у хозяина, не забрался — не кормить.
	 */
	private static void feed(Player player, Summon pet, int foodId)
	{
		final Item food = player.getInventory().getItemByItemId(foodId);
		if ((food == null) || (player.getInventory().destroyItem(ItemProcessType.NONE, food.getObjectId(), 1, player, null) == null))
		{
			return;
		}
		fedToMax((Pet) pet);
	}

	private static void fedToMax(Pet pet)
	{
		pet.setCurrentFed(pet.getMaxFed());
	}

	/**
	 * Слезть со страйдера и взять в руки то, что сняла посадка (посадка была у прежней сборки комплекта).
	 */
	private static void dismount(Player player)
	{
		if (!player.dismount())
		{
			return;
		}
		final int[] hands = HANDS.remove(player.getObjectId());
		if (hands == null)
		{
			return;
		}
		for (int objectId : hands)
		{
			final Item item = objectId == 0 ? null : player.getInventory().getItemByObjectId(objectId);
			if ((item != null) && !item.isEquipped())
			{
				player.getInventory().equipItem(item);
			}
		}
		player.broadcastUserInfo();
	}

	private static void note(Player player, String what, long now)
	{
		final Long last = LAST_NOTE.get(player.getObjectId());
		if ((last == null) || ((now - last) >= NOTE_GAP))
		{
			LAST_NOTE.put(player.getObjectId(), now);
			LOGGER.info(PhantomPets.class.getSimpleName() + ": " + player.getName() + " " + what + ".");
		}
	}
}