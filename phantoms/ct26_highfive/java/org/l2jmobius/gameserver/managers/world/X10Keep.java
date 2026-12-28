// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.L2HubX10Config;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.player.PrivateStoreType;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.phantom.PhantomManager;
import org.l2jmobius.gameserver.mechanics.skill.AbnormalType;
import org.l2jmobius.gameserver.mechanics.skill.BuffInfo;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;

/**
 * После ивента на персонаже то же, что до него (docs/PHANTOMS.md, 4.235). Снимок ложится в базу раньше, чем ивент что-то меняет, и снимается только после возврата, поэтому обрыв связи
 * и падение сервера посреди боя ничего не теряют: вернёт ближайший проход {@code X10World.tick} после входа.
 */
final class X10Keep
{
	private static final Logger LOGGER = Logger.getLogger(X10Keep.class.getName());
	private static final String KEY = "L2HubX10Keep";
	/** Всё, что влияет на бой. Браслеты и украшения головы остаются: с браслетом держатся ячейки талисманов. */
	private static final int[] FIGHTING_SLOTS =
	{
		Inventory.PAPERDOLL_RHAND,
		Inventory.PAPERDOLL_LHAND,
		Inventory.PAPERDOLL_UNDER,
		Inventory.PAPERDOLL_HEAD,
		Inventory.PAPERDOLL_CHEST,
		Inventory.PAPERDOLL_LEGS,
		Inventory.PAPERDOLL_GLOVES,
		Inventory.PAPERDOLL_FEET,
		Inventory.PAPERDOLL_NECK,
		Inventory.PAPERDOLL_REAR,
		Inventory.PAPERDOLL_LEAR,
		Inventory.PAPERDOLL_RFINGER,
		Inventory.PAPERDOLL_LFINGER,
		Inventory.PAPERDOLL_DECO1,
		Inventory.PAPERDOLL_DECO2,
		Inventory.PAPERDOLL_DECO3,
		Inventory.PAPERDOLL_DECO4,
		Inventory.PAPERDOLL_DECO5,
		Inventory.PAPERDOLL_DECO6,
		Inventory.PAPERDOLL_CLOAK,
		Inventory.PAPERDOLL_BELT
	};

	private X10Keep()
	{
	}

	/**
	 * Живым — всегда, если не выключено. Пешке — только когда ивент её раздевает: бафы она возьмёт сама.
	 * @return снимок в базе. Нет — снимать с персонажа ничего нельзя
	 */
	static synchronized boolean take(Player player, boolean gear)
	{
		if (!gear && (!L2HubX10Config.KEEP_BUFFS || PhantomManager.getInstance().isPhantom(player)))
		{
			return false;
		}
		// Прежний снимок ещё не возвращён — он и есть настоящее «до ивента». Вещей в нём может не быть: после TvT хранятся одни бафы.
		final X10KeepState old = X10KeepState.decode(player.getVariables().getString(KEY, ""));
		if ((old != null) && (!gear || !old.gear().isEmpty()))
		{
			return true;
		}
		player.getVariables().set(KEY, new X10KeepState(gear ? worn(player) : List.of(), old == null ? buffs(player) : old.buffs()).encode());
		// Сразу: storeMe откладывает запись на минуту, а сервер может упасть раньше.
		return player.getVariables().saveNow();
	}

	static boolean kept(Player player)
	{
		return !saved(player).isEmpty();
	}

	/** @return снимок строкой, пусто — его нет */
	static String saved(Player player)
	{
		return player.getVariables().getString(KEY, "");
	}

	/** Ивент отменён, а с персонажа ничего не сняли: снимок {@link #take} не нужен, остаётся тот, что был до него. */
	static synchronized void forget(Player player, String before)
	{
		// Пока отменяли, прежний снимок уже вернули: второй раз нельзя.
		if (!kept(player) || saved(player).equals(before))
		{
			return;
		}
		if (before.isEmpty())
		{
			player.getVariables().remove(KEY);
		}
		else
		{
			player.getVariables().set(KEY, before);
		}
		player.getVariables().saveNow();
	}

	/** Снять боевое. Звать только после {@link #take} с вещами. */
	static void strip(Player player)
	{
		for (int slot : FIGHTING_SLOTS)
		{
			player.getInventory().unEquipItemInSlot(slot);
		}
		player.getEffectList().stopAllEffects();
		refresh(player);
	}

	/** Вернуть как было. Повторный вызов без снимка ничего не делает. */
	static synchronized void giveBack(Player player)
	{
		final String saved = player.getVariables().getString(KEY, "");
		// На мёртвого бафы не ложатся: снимок ждёт, пока он встанет.
		if (saved.isEmpty() || player.isDead())
		{
			return;
		}
		final X10KeepState state = X10KeepState.decode(saved);
		if (state == null)
		{
			LOGGER.warning("X10Keep: unreadable snapshot of " + player.getObjectId() + ": " + saved);
		}
		// Закрытая лавка персонажа без клиента выводит его из мира: вернёт следующий вход.
		if ((state != null) && !state.gear().isEmpty() && !closeStore(player))
		{
			return;
		}
		try
		{
			// Вещи арены узнаются по номеру: сколько бы раз сервер ни падал, в мир они не выйдут.
			purge(player);
			if (state != null)
			{
				dress(player, state.gear());
				enchant(player, state.buffs());
			}
		}
		catch (RuntimeException e)
		{
			// Снимок остаётся: следующий проход попробует ещё раз.
			LOGGER.log(Level.WARNING, "X10Keep: could not give everything back to " + player.getObjectId(), e);
			return;
		}
		// Сначала в базу ложится возвращённое, потом снимается снимок: между ними ничего не потерять.
		if (!PhantomManager.getInstance().isPhantom(player))
		{
			player.store(true);
		}
		player.getVariables().remove(KEY);
		player.getVariables().saveNow();
	}

	/** Сидя в лавке, вещь не надеть: Mobius молча отказывает. Хватает и открытого окна настройки. */
	private static boolean closeStore(Player player)
	{
		if (player.isInStoreMode())
		{
			player.setPrivateStoreType(PrivateStoreType.NONE);
			if (!player.isOnline())
			{
				return false;
			}
			player.standUp();
			player.broadcastUserInfo();
		}
		return true;
	}

	private static List<Integer> worn(Player player)
	{
		final List<Integer> worn = new ArrayList<>();
		for (int slot : FIGHTING_SLOTS)
		{
			final Item item = player.getInventory().getPaperdollItem(slot);
			// Двуручное и цельный доспех занимают две ячейки одной вещью.
			if ((item != null) && !worn.contains(item.getObjectId()))
			{
				worn.add(item.getObjectId());
			}
		}
		return worn;
	}

	private static List<X10KeepState.Buff> buffs(Player player)
	{
		final List<X10KeepState.Buff> buffs = new ArrayList<>();
		for (BuffInfo info : player.getEffectList().getEffects())
		{
			if (info == null)
			{
				continue;
			}
			final Skill skill = info.getSkill();
			// Стойка — тоже превращение, но обычный баф. Первой: надеваясь, она гасит переключаемые навыки.
			if ((skill.getAbnormalType() == AbnormalType.TRANSFORM) && player.isInStance() && (info.getTime() > 0))
			{
				buffs.add(0, new X10KeepState.Buff(skill.getId(), skill.getLevel(), info.getTime()));
				continue;
			}
			if (passing(skill))
			{
				continue;
			}
			final int seconds = skill.isToggle() ? 0 : info.getTime();
			if (skill.isToggle() || (seconds > 0))
			{
				buffs.add(new X10KeepState.Buff(skill.getId(), skill.getLevel(), seconds));
			}
		}
		return buffs;
	}

	/** Лечение со временем Mobius тоже не сохраняет, а превращение снимать и надевать нельзя. */
	private static boolean passing(Skill skill)
	{
		return (skill.getAbnormalType() == AbnormalType.LIFE_FORCE_OTHERS) || (skill.getAbnormalType() == AbnormalType.TRANSFORM);
	}

	static void purge(Player player)
	{
		boolean changed = false;
		for (Item item : new ArrayList<>(player.getInventory().getItems()))
		{
			if (!X10HungerRules.isEventItem(item.getId()))
			{
				continue;
			}
			if (item.isEquipped())
			{
				player.getInventory().unEquipItemInSlot(item.getLocationSlot());
			}
			player.getInventory().destroyItem(ItemProcessType.DESTROY, item, player, null);
			changed = true;
		}
		if (changed)
		{
			refresh(player);
		}
	}

	private static void dress(Player player, List<Integer> gear)
	{
		if (gear.isEmpty())
		{
			return;
		}
		// За секунды после входа игрок мог надеть другое, а с парадным платьем оружие не взять.
		for (int slot : FIGHTING_SLOTS)
		{
			final Item other = player.getInventory().getPaperdollItem(slot);
			if ((other != null) && !gear.contains(other.getObjectId()))
			{
				player.getInventory().unEquipItemInSlot(slot);
			}
		}
		for (int id : gear)
		{
			final Item item = player.getInventory().getItemByObjectId(id);
			if ((item != null) && !item.isEquipped())
			{
				player.getInventory().equipItem(item);
			}
		}
		refresh(player);
	}

	private static void enchant(Player player, List<X10KeepState.Buff> buffs)
	{
		final double hp = player.getCurrentHp();
		final double mp = player.getCurrentMp();
		final double cp = player.getCurrentCp();
		for (BuffInfo info : player.getEffectList().getEffects())
		{
			if ((info != null) && !info.getSkill().isToggle() && !passing(info.getSkill()))
			{
				player.getEffectList().remove(SkillFinishType.REMOVED, info);
			}
		}
		for (X10KeepState.Buff buff : buffs)
		{
			final Skill skill = SkillData.getInstance().getSkill(buff.id(), buff.level());
			if ((skill != null) && (skill.getAbnormalType() == AbnormalType.TRANSFORM) && (player.isTransformed() || player.isInStance()))
			{
				continue;
			}
			if ((skill != null) && !(skill.isToggle() && player.getEffectList().isAffectedBySkill(buff.id())))
			{
				// Так же восстанавливает бафы вход в игру: без мгновенной части, с остатком времени.
				skill.applyEffects(player, player, false, buff.seconds());
			}
		}
		player.setCurrentHpMp(Math.min(hp, player.getMaxHp()), Math.min(mp, player.getMaxMp()));
		player.setCurrentCp(Math.min(cp, player.getMaxCp()));
	}

	static void refresh(Player player)
	{
		player.refreshExpertisePenalty();
		player.sendItemList(false);
		player.broadcastUserInfo();
	}
}
