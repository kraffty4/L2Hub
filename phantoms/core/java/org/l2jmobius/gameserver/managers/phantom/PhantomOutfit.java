// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.function.IntFunction;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub: сборка фантома под уровень — опыт, профессия ветки, скиллы, шмот своего грейда и BSS.<br>
 * Вызывается до входа в мир (тогда первый CharInfo уже показывает шмот) или для фантома в мире.
 */
final class PhantomOutfit
{
	private static final Logger LOGGER = Logger.getLogger(PhantomOutfit.class.getName());

	private PhantomOutfit()
	{
	}

	/**
	 * Полная сборка: уровень, класс и скиллы (если уровень или класс меняются), шмот заново, BSS, полные бары.
	 * @param player фантом
	 * @param template напарник
	 * @param level уровень, до которого его подтянуть
	 */
	static void build(Player player, PhantomTemplate template, int level)
	{
		// Стопка BSS даёт перегруз, а с перегрузом 4-й степени фантом не может сдвинуться с места.
		player.setDietMode(true);
		revive(player);
		final boolean profession = template.getProfession() != null;
		if (profession)
		{
			level = Math.max(level, player.getLevel());
		}

		final int classId = template.getClassId(level);
		final boolean relearn = (player.getLevel() != level) || (player.getPlayerClass().getId() != classId) || player.getAllSkills().isEmpty();

		// Сначала снять и уничтожить старый шмот: его скиллы не должны пережить пересборку.
		final PhantomTemplate.Gear gear = template.getGear(level);
		final IntFunction<Item> saved = profession ? PhantomCompat.resetProfessionGear(player, template, gear) : null;
		if (saved == null)
		{
			player.getInventory().destroyAllItems(ItemProcessType.DESTROY, player, null);
		}
		player.getAutoSoulShot().clear();

		// Напарник по профессии сохраняет накопленный внутри уровня опыт.
		if (!profession || (player.getLevel() < level))
		{
			setLevel(player, level, profession);
		}
		if (relearn || (template.isReaper() && PhantomCompat.singleClassBodies()))
		{
			relearn(player, classId, profession);
		}

		dress(player, gear, saved);
		refill(player, gear);
		PersonalCompanions.configured(player, template);
		personalKit(player, template);
		fullBars(player);
		LOGGER.info("PhantomOutfit: " + player.getName() + " is level " + player.getLevel() + " " + player.getPlayerClass().name() + ", " + player.getAllSkills().size() + " skills" + (relearn ? " (relearned)" : "") + ".");
	}

	/**
	 * Живой игрок на самопроверке ({@code HuntersSelfTest = FORTLIVE}): уровень, профессия и вещи — как у бойца. Своё у него остаётся в сумке; выше уровня не опускается.
	 * @param template чьи вещи и ветку взять: его класс в ней есть
	 */
	static void guest(Player player, PhantomTemplate template, int level)
	{
		// Соски и банки весят, а с перегрузом он не побежит.
		player.setDietMode(true);
		revive(player);
		if (player.getLevel() < level)
		{
			setLevel(player, level, false);
		}
		final int classId = template.getClassId(level);
		if (player.getPlayerClass().getId() != classId)
		{
			player.setPlayerClass(classId);
			if (!player.isSubClassActive())
			{
				player.setBaseClass(classId);
			}
		}
		player.giveAvailableSkills(true, true, true);
		final PhantomTemplate.Gear gear = template.getGear(player.getLevel());
		dress(player, gear);
		refill(player, gear);
		fullBars(player);
	}

	/**
	 * Лёгкое обновление после рестарта: шмот и скиллы уже в базе, а регистрация BSS и вес — только в памяти.
	 * @param player фантом
	 * @param template напарник
	 */
	static void refresh(Player player, PhantomTemplate template)
	{
		player.setDietMode(true);
		revive(player);
		final PhantomTemplate.Gear gear = template.getGear(player.getLevel());
		if ((template.getProfession() != null) && (gear != null) && !PhantomCompat.professionGearMatches(player, gear))
		{
			build(player, template, player.getLevel());
			return;
		}
		if (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) == null)
		{
			dress(player, gear);
		}
		refill(player, gear);
		PersonalCompanions.configured(player, template);
		personalKit(player, template);
		fullBars(player);
	}

	private static void personalKit(Player player, PhantomTemplate template)
	{
		if (template.getProfession() != null)
		{
			PhantomCompat.professionDyes(player, template);
		}
		else
		{
			PhantomClassKits.personal(player, template);
		}
	}

	/**
	 * Мёртвому HP и MP не выставляются ({@code CreatureStatus} молча пропускает), а {@link Player#load} считает мёртвым любого с curHp &lt; 0.5 в базе. Поэтому перед сборкой фантома поднимаем: в мире — честным ресом с пакетом,
	 * до входа в мир — просто снимаем флаг.
	 */
	private static void revive(Player player)
	{
		if (!player.isDead())
		{
			return;
		}

		if (player.isSpawned())
		{
			player.doRevive();
		}
		else
		{
			player.setDead(false);
		}
	}

	private static void setLevel(Player player, int level, boolean profession)
	{
		final long current = player.getExp();
		final long wanted = ExperienceData.getInstance().getExpForLevel(level);
		if (profession)
		{
			// Профессия подтягивается к точному уровню, без бонусов опыта и потери точности double на 99-м.
			player.getStat().addExp(Math.max(0, wanted - current));
		}
		else if (current > wanted)
		{
			player.getStat().setLevel((byte) level);
			player.removeExpAndSp(current - wanted, 0, false);
		}
		else if (current < wanted)
		{
			player.addExpAndSp(wanted - current, 0);
			// Слуга и питомец забирают свою долю, и призыватель не дорастал до уровня одного-двух. Остаток — напрямую.
			if (player.getExp() < wanted)
			{
				player.getStat().addExp(wanted - player.getExp());
			}
		}

		if (player.getLevel() != level)
		{
			LOGGER.warning("PhantomOutfit: " + player.getName() + " stopped at level " + player.getLevel() + " instead of " + level + ".");
		}
	}

	/**
	 * Скиллы заново: всё старое снять, выставить класс ветки, выучить всё доступное классу на этом уровне.
	 */
	private static void relearn(Player player, int classId, boolean profession)
	{
		final var previous = new ArrayList<>(player.getAllSkills());
		for (Skill skill : previous)
		{
			player.removeSkill(skill, true, true);
		}

		if (player.getPlayerClass().getId() != classId)
		{
			player.setPlayerClass(classId);
		}
		player.setBaseClass(classId);
		if (profession)
		{
			PhantomCompat.completeProfessionSkills(player);
			PhantomCompat.restoreProfessionEnchants(player, previous);
		}
		else
		{
			player.giveAvailableSkills(true, true, true);
		}
		// Клановые скиллы (раздел 4.41) Mobius вешает при входе и вступлении в клан, а здесь они снялись со всеми.
		if (player.getClan() != null)
		{
			player.getClan().addSkillEffects(player);
		}
	}

	/** Тело Танатоса — в этом сабклассе. */
	private static final int BODY_INDEX = 1;
	/** Стрел телу с луком. */
	private static final int BODY_AMMO = 5000;

	/**
	 * Тело Танатоса (раздел 4.45, «Новое тело»; решения автора 2026-10-25): сабкласс {@value #BODY_INDEX} — класс тела (нет — добавить, другой — сменить),
	 * он активный; уровень, последняя профа ветки, скиллы класса заново, комплект тела вместо прежнего, заряды, стрелы — по луку. Раса и вид — от базового класса:
	 * при активном сабе Mobius берёт расу базы ({@code Player.getRace}) — с виду тот же орк.
	 * @param player Танатос, в мире
	 * @param body тело
	 * @param level уровень
	 * @return надето; {@code false} — сабкласс не дался (он остаётся в базовом классе)
	 */
	static boolean wearBody(Player player, PhantomTemplate.Body body, int level)
	{
		if (PhantomCompat.singleClassBodies())
		{
			return wearSingleClassBody(player, body, level);
		}
		final int[] chain = body.classes();
		toBase(player);
		final var sub = player.getSubClasses().get(BODY_INDEX);
		boolean ok = true;
		if (sub == null)
		{
			ok = PhantomCompat.addSubClass(player, chain[0], BODY_INDEX);
		}
		else if (java.util.Arrays.stream(chain).noneMatch(id -> id == sub.getId()))
		{
			ok = PhantomCompat.modifySubClass(player, BODY_INDEX, chain[0]);
		}
		if (!ok || !player.getSubClasses().containsKey(BODY_INDEX))
		{
			LOGGER.warning("PhantomOutfit: " + player.getName() + " got no sub class " + chain[0] + " for body " + body.kit() + ".");
			return false;
		}
		player.setActiveClass(BODY_INDEX);
		if (!player.isSubClassActive())
		{
			LOGGER.warning("PhantomOutfit: " + player.getName() + " could not switch to sub class " + chain[0] + " for body " + body.kit() + ".");
			return false;
		}

		player.setDietMode(true);
		player.getInventory().destroyAllItems(ItemProcessType.DESTROY, player, null);
		player.getAutoSoulShot().clear();
		setLevel(player, Math.min(level, PlayerConfig.MAX_SUBCLASS_LEVEL), false);
		if (level > PlayerConfig.MAX_SUBCLASS_LEVEL)
		{
			// Предел сабкласса у живых — 80, а он растёт вместе с миром.
			PhantomCompat.raiseSubClass(player, BODY_INDEX, level);
		}
		// Скиллы заново, как в relearn, но базовый класс не трогать: сменился бы сам персонаж (раса), а не сабкласс.
		for (Skill skill : new ArrayList<>(player.getAllSkills()))
		{
			player.removeSkill(skill, true, true);
		}
		final int classId = chain[chain.length - 1];
		if (player.getPlayerClass().getId() != classId)
		{
			player.setPlayerClass(classId);
		}
		player.giveAvailableSkills(true, true, true);
		if (player.getClan() != null)
		{
			player.getClan().addSkillEffects(player);
		}

		dress(player, body.gear(level));
		refill(player, body.gear(level));
		final int ammo = PhantomHunterOutfit.ammoId(player);
		if (ammo > 0)
		{
			final Item arrows = PhantomCompat.addItem(player, ItemProcessType.REWARD, ammo, BODY_AMMO, null);
			if ((arrows != null) && arrows.isEquipable())
			{
				player.getInventory().equipItem(arrows);
			}
		}
		fullBars(player);
		LOGGER.info("PhantomOutfit: " + player.getName() + " wears body " + body.kit() + ": level " + player.getLevel() + " " + player.getPlayerClass().name() + " (sub class, race " + player.getRace() + "), " + player.getAllSkills().size() + " skills.");
		return true;
	}

	/** В Essence 542 форма меняет основной класс, внешность сохраняется при загрузке. */
	private static boolean wearSingleClassBody(Player player, PhantomTemplate.Body body, int level)
	{
		final int[] chain = body.classes();
		final int classId = chain[chain.length - 1];
		if (!PhantomCompat.prepareSingleClassBody(player, classId))
		{
			return false;
		}

		player.setDietMode(true);
		player.getInventory().destroyAllItems(ItemProcessType.DESTROY, player, null);
		player.getAutoSoulShot().clear();
		setLevel(player, level, false);
		relearn(player, classId, false);
		dress(player, body.gear(level));
		refill(player, body.gear(level));
		final int ammo = PhantomHunterOutfit.ammoId(player);
		if (ammo > 0)
		{
			// В 542 подходящие боеприпасы берутся из сумки во время выстрела.
			PhantomCompat.addItem(player, ItemProcessType.REWARD, ammo, BODY_AMMO, null);
		}
		fullBars(player);
		LOGGER.info("PhantomOutfit: " + player.getName() + " wears body " + body.kit() + ": level " + player.getLevel() + " " + player.getPlayerClass().name() + " (race " + player.getRace() + "), " + player.getAllSkills().size() + " skills.");
		return true;
	}

	/**
	 * Из тела — назад в базовый класс (Танатос перед уходом: в базе он и поднимается, и собирается заново).
	 */
	private static void toBase(Player player)
	{
		if (player.isSubClassActive())
		{
			player.setActiveClass(0);
		}
	}

	static void toBase(Player player, PhantomTemplate template, int level)
	{
		if (PhantomCompat.singleClassBodies())
		{
			final int classId = template.getClassId(level);
			if ((player.getPlayerClass().getId() != classId) || (player.getBaseClass() != classId))
			{
				relearn(player, classId, false);
			}
		}
		else
		{
			toBase(player);
		}
	}

	static void dress(Player player, PhantomTemplate.Gear gear)
	{
		dress(player, gear, null);
	}

	private static void dress(Player player, PhantomTemplate.Gear gear, IntFunction<Item> saved)
	{
		if (gear == null)
		{
			return;
		}

		for (int itemId : gear.items())
		{
			if (itemId <= 0)
			{
				continue;
			}

			Item item = saved == null ? null : saved.apply(itemId);
			if (item == null)
			{
				item = player.getInventory().addItem(ItemProcessType.REWARD, itemId, 1, player, null);
			}
			if ((item != null) && item.isEquipable())
			{
				final int standardEnchant = gear.enchant(itemId);
				if (item.getEnchantLevel() < standardEnchant)
				{
					item.setEnchantLevel(standardEnchant);
					item.updateDatabase(true);
				}
				player.getInventory().equipItem(item);
			}
			else
			{
				LOGGER.warning("PhantomOutfit: " + player.getName() + " could not equip item " + itemId + ".");
			}
		}
		PhantomCompat.refreshOverloaded(player);
		PhantomCompat.refreshExpertisePenalty(player);
	}

	private static void refill(Player player, PhantomTemplate.Gear gear)
	{
		if ((gear == null) || (gear.shots <= 0))
		{
			return;
		}

		final Item shots = player.getInventory().getItemByItemId(gear.shots);
		final long have = (shots == null ? 0 : shots.getCount()) + PhantomShotStock.extra(player, gear.shots);
		if (have < PhantomsConfig.PHANTOM_SHOT_COUNT)
		{
			PhantomCompat.addItem(player, ItemProcessType.REWARD, gear.shots, PhantomsConfig.PHANTOM_SHOT_COUNT - have, null);
		}
		player.addAutoSoulShot(PhantomShotStock.prefer(player, gear.shots));
		PhantomCompat.rechargeShots(player);
	}

	private static void fullBars(Player player)
	{
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		player.setCurrentCp(player.getMaxCp());
	}
}
