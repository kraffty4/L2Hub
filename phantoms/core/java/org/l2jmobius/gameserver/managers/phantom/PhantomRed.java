// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.PvpConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.item.type.WeaponType;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.managers.phantom.PhantomRedModel.Foe;

/**
 * L2Hub: пешка с кармой ведёт себя, как красный игрок (docs/PHANTOMS.md, раздел 4.246). Действует всегда: карму пешке даёт и «кровь за кровь» ({@link PhantomPk}), и ПК-нрав ({@link PhantomPkNature}).
 * <ul>
 * <li>Пока карма больше нуля, в город, к торговцам и гейткиперу не ходит, в рейд, на ивент, в чужую пати, на рынок, в караван и на дуэль кланов не идёт ({@link PhantomHunterManager#isHunting}),
 * встречу переносит словами ({@link PhantomMeetings}). Запас кончился — охотится без него.</li>
 * <li>Отмывается на мобах там, где меньше людей, и ходит туда ногами. Умерла — встаёт за городом, как всякий красный, и сразу идёт на спот.</li>
 * <li>Увидела сильного или нескольких — уходит. Отбивается только от равного и одного, а с пятью убитыми новой кармы не берёт ({@link PhantomRedModel#stands}).</li>
 * </ul>
 * Карму снимает сам сервер, опытом за мобов. Решения — в {@link PhantomRedModel}.
 */
final class PhantomRed
{
	private static final Logger LOGGER = Logger.getLogger(PhantomRed.class.getName());

	/** Людей вокруг красный замечает отсюда; от нападающего ближе этого убегает сразу, а не просто меняет место. */
	private static final int LOOK = 2000;
	private static final int NEAR = 1200;
	/** Живой младше на столько уровней и больше ему не опасен. */
	private static final int WEAK = 4;
	/** Место меняет не чаще: из-за опасных и просто из-за людей. */
	private static final long LEAVE_GAP = 45000;
	private static final long CROWD_GAP = 300000;
	private static final long RUN_GAP = 5000;

	private static final String[] WHY_LINES = { "загорел на споте)", "да так, споткнулся об одного", "это не карма, это румянец", "долг один отдал. ща отмоюсь", "он первый начал! ну почти" };
	private static final String[] LEAVE_LINES = { "всё, меня тут не было", "людно стало, пойду", "не, я на такое не подписывался" };

	/** Красный → до какого времени не менять место; бежит → до какого времени не оглядываться. */
	private final Map<Integer, Long> _left = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _running = new ConcurrentHashMap<>();
	/** Лучник без стрел взял в руки что было; здесь — номер его оружия, чтобы вернуть, когда отмоется. Переживает перезапуск. */
	static final String BOW = "L2HubRedBow";

	private PhantomRed()
	{
	}

	/** @return пешка-охотник с кармой. Проклятое оружие красит на время и ведёт себя по-своему; персонажи со своей историей живут по своим правилам */
	static boolean is(Player player)
	{
		return (player != null) && (PhantomCompat.karma(player) > 0) && !player.isCursedWeaponEquipped() && PhantomRelations.isHunter(player) && !PhantomManager.getInstance().isSecret(player) && !PhantomOutcast.child(player);
	}

	/** @return сколько ей примерно отмываться, мс */
	static long wash(Player player)
	{
		return PhantomRedModel.wash(player.getLevel(), PhantomCompat.karma(player));
	}

	/** Для мозгов: что она красная и что это значит. Белой — ничего. */
	static String note(Player player)
	{
		return is(player) ? "; у тебя карма " + PhantomCompat.karma(player) + ", ник красный: в город, к торговцам и гейткиперу нельзя, стража убьёт, а убить тебя может любой. Отмываешься на мобах подальше от людей, осталось минут " + Math.max(1, wash(player) / 60000) : "";
	}

	// ---------- Ход ----------

	void turned(Player red)
	{
		LOGGER.info(getClass().getSimpleName() + ": " + red.getName() + " (" + red.getLevel() + ") is red: karma " + PhantomCompat.karma(red) + ", PK " + red.getPkKills() + ", about " + (wash(red) / 60000) + " min to wash.");
	}

	void washed(Player player, long since, long now)
	{
		_left.remove(player.getObjectId());
		_running.remove(player.getObjectId());
		rearm(player);
		LOGGER.info(getClass().getSimpleName() + ": " + player.getName() + " (" + player.getLevel() + ") is white again after " + ((now - since) / 60000) + " min.");
		if (!player.isDead() && PhantomBanter.audience(player))
		{
			PhantomChat.getInstance().hunterSay(player, "фух, отмылся. можно в город", "PK");
		}
	}

	/** Вернуть лучнику его оружие. Продал или потерял — берёт лучшее из сумки. */
	private static void rearm(Player player)
	{
		final int bow = player.getVariables().getInt(BOW, 0);
		if (bow == 0)
		{
			return;
		}
		player.getVariables().remove(BOW);
		ThreadPool.execute(() -> player.getVariables().storeMe());
		final Inventory bag = player.getInventory();
		final Item own = bag.getItemByObjectId(bow);
		bag.unEquipItemInSlot(Inventory.PAPERDOLL_RHAND);
		if (own != null)
		{
			bag.equipItem(own);
			PhantomHunterOutfit.syncShots(player);
		}
		else
		{
			PhantomHunterOutfit.rearm(player);
		}
	}

	/** Вошёл в мир уже белым ({@code PhantomHunterManager.spawn}). */
	void restored(Player player)
	{
		if (PhantomCompat.karma(player) <= 0)
		{
			rearm(player);
		}
	}

	/** Лучнику без стрел в город нельзя: берёт другое оружие из сумки по своему грейду, а нет его — бьёт руками. */
	void arm(Player red)
	{
		if (!PhantomHunterOutfit.outOfAmmo(red) || PhantomGuests.is(red))
		{
			return;
		}
		final Inventory bag = red.getInventory();
		Item best = null;
		for (Item item : bag.getItems())
		{
			if (item.isWeapon() && !item.isEquipped() && !PhantomFishing.isRod(item) && !ranged((WeaponType) item.getTemplate().getItemType()) && (item.getTemplate().getCrystalType().getLevel() <= PhantomCompat.expertiseLevel(red)) && ((best == null) || (item.getReferencePrice() > best.getReferencePrice())))
			{
				best = item;
			}
		}
		red.getVariables().set(BOW, bag.getPaperdollItem(Inventory.PAPERDOLL_RHAND).getObjectId());
		ThreadPool.execute(() -> red.getVariables().storeMe());
		bag.unEquipItemInSlot(Inventory.PAPERDOLL_RHAND);
		if (best != null)
		{
			bag.equipItem(best);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + red.getName() + " is out of arrows and red, fights with " + (best == null ? "bare hands" : best.getName()) + ".");
	}

	private static boolean ranged(WeaponType type)
	{
		return (type == WeaponType.BOW) || PhantomCompat.isCrossbow(type);
	}

	/** Раз в 10 с для каждой красной пешки ({@link PhantomPk}): сильные рядом или толпа — уходит, просто людно — тоже, но не спеша. */
	void watch(Player red, long now)
	{
		// В дороге люди вокруг — случайные: оглядится на месте.
		if ((now < _left.getOrDefault(red.getObjectId(), 0L)) || PhantomHunterManager.getInstance().onTheWay(red))
		{
			return;
		}
		int people = 0;
		Player nearest = null;
		final List<Foe> foes = new ArrayList<>();
		for (Player other : World.getVisibleObjectsInRange(red, Player.class, LOOK))
		{
			if (!counts(red, other))
			{
				continue;
			}
			people++;
			if (PhantomCompanionManager.living(other) ? other.getLevel() >= (red.getLevel() - WEAK) : PhantomPk.dares(other, red))
			{
				foes.add(new Foe(other.getLevel() - red.getLevel()));
				if ((nearest == null) || (red.calculateDistance2D(other) < red.calculateDistance2D(nearest)))
				{
					nearest = other;
				}
			}
		}
		final boolean leaves = PhantomRedModel.leaves(red.getCurrentHp() / Math.max(1, red.getMaxHp()), foes);
		if (!leaves && (people < PhantomRedModel.CROWD))
		{
			return;
		}
		_left.put(red.getObjectId(), now + (leaves ? LEAVE_GAP : CROWD_GAP));
		LOGGER.info(getClass().getSimpleName() + ": " + red.getName() + " (" + red.getLevel() + ") leaves the place: " + people + " people around, " + foes.size() + " may attack.");
		if (PhantomBanter.audience(red))
		{
			PhantomChat.getInstance().hunterSay(red, LEAVE_LINES[Rnd.get(LEAVE_LINES.length)], "PK");
		}
		PhantomHunterManager.getInstance().redLeaves(red);
		if (leaves && (nearest != null) && (red.calculateDistance2D(nearest) <= NEAR))
		{
			PhantomPk.run(red, nearest);
		}
	}

	/** Живой или пешка-охотник, который может ей помешать: не свой, не лежит и не в мирной зоне. */
	private static boolean counts(Player red, Player other)
	{
		return (other != red) && !other.isDead() && !other.isInvisible() && !other.isGM() && !other.isInsideZone(ZoneId.PEACE) && (PhantomCompanionManager.living(other) || PhantomRelations.isHunter(other)) //
			&& !((red.getClanId() != 0) && (red.getClanId() == other.getClanId())) && !(red.isInParty() && (red.getParty() == other.getParty())) && !PhantomRelations.getInstance().isFriend(red, other);
	}

	/**
	 * Живой бил мобов, а красного задело: скилл по площади и древковое бьют красных сами. Целью он его не выбирал — ни драки, ни обиды.
	 * @param attacker кто ударил: сам живой или его слуга
	 */
	static boolean splash(Player red, Player foe, Creature attacker)
	{
		return PhantomCompanionManager.living(foe) && (foe.getTarget() != red) && ((attacker == null) || (attacker.getTarget() != red));
	}

	/**
	 * Красного ударил игрок или пешка ({@code PhantomHunterManager.onDamaged}).
	 * @return убегает; иначе отбивается
	 */
	boolean runsFrom(Player red, Player foe)
	{
		final long now = System.currentTimeMillis();
		final int id = red.getObjectId();
		if (now < _running.getOrDefault(id, 0L))
		{
			return true;
		}
		final PhantomHunterManager manager = PhantomHunterManager.getInstance();
		final int pawns = manager.attackers(red);
		final int attackers = PhantomCompanionManager.living(foe) ? pawns + 1 : Math.max(1, pawns);
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(red.getName());
		// Новичку в ответ не бьёт никогда, даже если тот начал сам.
		final boolean novice = (foe.getLevel() < PhantomHuntersConfig.HUNTER_PK_VICTIM_LEVEL) || foe.isProtectionBlessingAffected();
		if (!novice && PhantomRedModel.stands(foe.getLevel() - red.getLevel(), red.getCurrentHp() / Math.max(1, red.getMaxHp()), attackers, PhantomRedModel.last(red.getPkKills(), PvpConfig.KARMA_PK_LIMIT), foe.isAutoAttackable(red), (template != null) && template.isReckless()) && !PhantomPk.barredByCursed(red, foe))
		{
			return false;
		}
		_running.put(id, now + RUN_GAP);
		_left.put(id, now + LEAVE_GAP);
		manager.redLeaves(red);
		PhantomPk.run(red, foe);
		return true;
	}

	/** «Чё красный?» — отшучивается сама, мозги не нужны. */
	static boolean onChat(Player speaker, Player hunter, String channel, String text)
	{
		if (!is(hunter) || !PhantomRedModel.asks(text))
		{
			return false;
		}
		PhantomChat.getInstance().reply(hunter, speaker, channel, PhantomSpeech.line(WHY_LINES[Rnd.get(WHY_LINES.length)]));
		return true;
	}

	static PhantomRed getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomRed INSTANCE = new PhantomRed();
	}
}