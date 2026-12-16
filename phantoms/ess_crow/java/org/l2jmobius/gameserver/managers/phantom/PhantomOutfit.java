package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.ExperienceData;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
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

		final int classId = template.getClassId(level);
		final boolean relearn = (player.getLevel() != level) || (player.getPlayerClass().getId() != classId) || player.getAllSkills().isEmpty();

		// Сначала снять и уничтожить старый шмот: его скиллы не должны пережить пересборку.
		player.getInventory().destroyAllItems(ItemProcessType.DESTROY, player, null);
		player.getAutoSoulShot().clear();

		setLevel(player, level);
		if (relearn || template.isReaper())
		{
			relearn(player, classId, template.getProfession() != null);
		}

		dress(player, template.getGear(level));
		refill(player, template.getGear(level));
		PersonalCompanions.configured(player, template);
		PhantomClassKits.personal(player, template);
		fullBars(player);
		LOGGER.info("PhantomOutfit: " + player.getName() + " is level " + player.getLevel() + " " + player.getPlayerClass().name() + ", " + player.getAllSkills().size() + " skills" + (relearn ? " (relearned)" : "") + ".");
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
		if (player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) == null)
		{
			dress(player, gear);
		}
		refill(player, gear);
		PersonalCompanions.configured(player, template);
		PhantomClassKits.personal(player, template);
		fullBars(player);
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

	private static void setLevel(Player player, int level)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
		if ((template != null) && (template.getProfession() != null) && (player.getLevel() >= level))
		{
			// Призыв владельцем меньшего уровня сохраняет достигнутый XP.
			return;
		}
		final long current = player.getExp();
		final long wanted = ExperienceData.getInstance().getExpForLevel(level);
		if (current > wanted)
		{
			player.getStat().setLevel((byte) level);
			player.removeExpAndSp(current - wanted, 0, false);
		}
		else if (current < wanted)
		{
			player.addExpAndSp(wanted - current, 0);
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
		player.giveAvailableSkills(true, true, true);
		if (profession)
		{
			PhantomCompat.restoreProfessionEnchants(player, previous);
		}
		// Клановые скиллы (раздел 4.41) Mobius вешает при входе и вступлении в клан, а здесь они снялись со всеми.
		if (player.getClan() != null)
		{
			player.getClan().addSkillEffects(player);
		}
	}

	/** Стрел телу с луком. */
	private static final int BODY_AMMO = 5000;

	/**
	 * Боевая форма Танатоса в 542 использует основной класс. Расу его обычного тела задаём при загрузке персонажа.
	 * @param player Танатос, в мире
	 * @param body тело
	 * @param level уровень
	 * @return удалось применить форму
	 */
	static boolean wearBody(Player player, PhantomTemplate.Body body, int level)
	{
		final int[] chain = body.classes();
		final int classId = chain[chain.length - 1];
		if (player.isSubClassActive() || player.isChangingClass() || (PlayerTemplateData.getInstance().getTemplate(classId) == null))
		{
			return false;
		}

		player.setDietMode(true);
		player.getInventory().destroyAllItems(ItemProcessType.DESTROY, player, null);
		player.getAutoSoulShot().clear();
		player.getAutoUseSettings().getAutoSkills().clear();
		player.getAutoUseSettings().getAutoBuffs().clear();
		setLevel(player, level);
		relearn(player, classId, false);

		dress(player, body.gear());
		refill(player, body.gear());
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
	 * Восстанавливает обычную профессию Танатоса перед сохранением и выходом.
	 */
	static void toBase(Player player, PhantomTemplate template, int level)
	{
		final int classId = template.getClassId(level);
		if ((player.getPlayerClass().getId() != classId) || (player.getBaseClass() != classId))
		{
			relearn(player, classId, false);
		}
	}

	static void dress(Player player, PhantomTemplate.Gear gear)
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

			final Item item = player.getInventory().addItem(ItemProcessType.REWARD, itemId, 1, player, null);
			if ((item != null) && item.isEquipable())
			{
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
		final long have = shots == null ? 0 : shots.getCount();
		if (have < PhantomsConfig.PHANTOM_SHOT_COUNT)
		{
			PhantomCompat.addItem(player, ItemProcessType.REWARD, gear.shots, PhantomsConfig.PHANTOM_SHOT_COUNT - have, null);
		}
		player.addAutoSoulShot(gear.shots);
		PhantomCompat.rechargeShots(player);
	}

	private static void fullBars(Player player)
	{
		player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
		player.setCurrentCp(player.getMaxCp());
	}
}
