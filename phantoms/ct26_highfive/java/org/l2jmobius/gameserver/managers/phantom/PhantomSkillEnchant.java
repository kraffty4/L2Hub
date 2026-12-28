// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.EnchantSkillGroupsData;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * L2Hub, High Five: заточка умений за SP и адену ({@code HunterSkillEnchant}, docs/PHANTOMS.md, раздел 4.201). Правила, шансы и цена — сервера, как у живого в окне заточки:
 * третья профа, 76-й уровень, книга на первый уровень ветки, при неудаче умение возвращается к обычному. Точит то, чем охотится.
 */
final class PhantomSkillEnchant
{
	private static final int LEVEL = 76;
	private static final int BOOK = EnchantSkillGroupsData.NORMAL_ENCHANT_BOOK;
	private static final int TRIES = 3;
	/** Не больше такой доли свободных денег за заход. */
	private static final int BUDGET_DIVIDER = 4;

	/** @param level до какого уровня умения этот шаг */
	record Step(Skill skill, int level, int chance, long sp, long adena, boolean book)
	{
	}

	private PhantomSkillEnchant()
	{
	}

	private static boolean ready(Player player)
	{
		return PhantomHuntersConfig.HUNTER_SKILL_ENCHANT && (player.getPlayerClass().level() >= 3) && (player.getLevel() >= LEVEL);
	}

	/** Книга в сумке того, кто может точить: не на продажу. */
	static boolean keeps(Player player, Item item)
	{
		return (item.getId() == BOOK) && ready(player);
	}

	/** До какого плюса: как у вещей, по характеру ({@link PhantomEnchant#temper}) — осторожные, упорные, рисковые. */
	static int goal(int temper)
	{
		return temper < 60 ? 3 : temper < 90 ? 6 : 10;
	}

	/** Осторожный не жмёт кнопку при малом шансе: неудача сбрасывает всё. */
	static int floor(int temper)
	{
		return temper < 60 ? 80 : temper < 90 ? 65 : 50;
	}

	private static Step step(Player player, Skill skill, int temper)
	{
		final var learn = EnchantSkillGroupsData.getInstance().getSkillEnchantmentBySkillId(skill.getId());
		if (learn == null)
		{
			return null;
		}
		final int now = player.getSkillLevel(skill.getId());
		final int next = now > 100 ? now + 1 : (learn.getAllRoutes().iterator().next() * 100) + 1;
		if ((SkillData.getInstance().getSkill(skill.getId(), next) == null) || (learn.getMinSkillLevel(next) != now) || ((now > 100) && learn.isMaxEnchant(now)) || ((next % 100) > goal(temper)))
		{
			return null;
		}
		final var cost = learn.getEnchantSkillHolder(next);
		final int chance = cost == null ? 0 : cost.getRate(player);
		return chance < floor(temper) ? null : new Step(skill, next, chance, (long) cost.getSpCost() * EnchantSkillGroupsData.NORMAL_ENCHANT_COST_MULTIPLIER, (long) cost.getAdenaCost() * EnchantSkillGroupsData.NORMAL_ENCHANT_COST_MULTIPLIER, PlayerConfig.ES_SP_BOOK_NEEDED && ((next % 100) == 1));
	}

	/** @return что точить дальше: сперва начатое, затем боевое из того, чем он охотится; {@code null} — нечего или рано */
	static Step next(Player player, int temper)
	{
		if (!ready(player))
		{
			return null;
		}
		final Set<Integer> used = Set.copyOf(PhantomClassCards.full(player));
		return player.getAllSkills().stream().filter(skill -> used.contains(skill.getId()))
			.sorted(Comparator.comparing((Skill skill) -> player.getSkillLevel(skill.getId()) <= 100).thenComparing(skill -> !skill.isDamage()).thenComparing(skill -> -skill.getLevel()).thenComparing(Skill::getId))
			.map(skill -> step(player, skill, temper)).filter(step -> step != null).findFirst().orElse(null);
	}

	/** Книгу NPC не продаёт, поэтому без своей он берёт её по цене рынка, как свитки ({@link PhantomEnchant#marketPrice}). */
	private static long bookPrice(Player player, Step step)
	{
		return !step.book() || (player.getInventory().getItemByItemId(BOOK) != null) ? 0 : PhantomEnchant.marketPrice(BOOK);
	}

	static List<String> chore(Player player, PhantomTemplate template)
	{
		final List<String> done = new ArrayList<>();
		if (!ready(player) || !player.isAllowedToEnchantSkills())
		{
			return done;
		}
		final int temper = PhantomEnchant.temper(template.getName());
		long budget = PhantomHunterOutfit.spareAdena(player) / BUDGET_DIVIDER;
		for (int i = 0; i < TRIES; i++)
		{
			final Step step = next(player, temper);
			final long book = step == null ? 0 : bookPrice(player, step);
			final boolean own = (step != null) && step.book() && (player.getInventory().getItemByItemId(BOOK) != null);
			if ((step == null) || (step.book() && !own && (book <= 0)) || ((step.adena() + book) > budget) || (player.getSp() < step.sp()))
			{
				break;
			}
			if (!PhantomCompat.reduceAdena(player, ItemProcessType.FEE, step.adena() + book, player, false))
			{
				break;
			}
			if (own)
			{
				player.destroyItemByItemId(ItemProcessType.FEE, BOOK, 1, player, false);
			}
			player.getStat().removeExpAndSp(0, step.sp(), false);
			budget -= step.adena() + book;
			final var learn = EnchantSkillGroupsData.getInstance().getSkillEnchantmentBySkillId(step.skill().getId());
			final boolean success = Rnd.get(100) <= step.chance();
			final Skill result = SkillData.getInstance().getSkill(step.skill().getId(), success ? step.level() : learn.getBaseLevel());
			player.addSkill(result, true);
			done.add((success ? "заточил умение " : "сорвал заточку умения ") + step.skill().getName() + " +" + (step.level() % 100));
			if (!success)
			{
				break;
			}
		}
		if (!done.isEmpty())
		{
			player.sendSkillList();
		}
		return done;
	}

	/** Одной фразой для «на что копишь»: чего не хватает до следующего плюса; пусто — точить нечего. */
	static String plan(Player player, PhantomTemplate template, boolean en)
	{
		final Step step = next(player, PhantomEnchant.temper(template.getName()));
		if (step == null)
		{
			return "";
		}
		final long price = (step.adena() + bookPrice(player, step)) * BUDGET_DIVIDER;
		final String name = step.skill().getName() + " +" + (step.level() % 100);
		if (player.getSp() < step.sp())
		{
			return (en ? "Skill enchanting next: " : "Дальше точу умение ") + name + (en ? ", need SP: " : ", не хватает SP: ") + (step.sp() - player.getSp()) + ".";
		}
		return (en ? "Skill enchanting next: " : "Дальше точу умение ") + name + (en ? ", chance " : ", шанс ") + step.chance() + "%" + (PhantomHunterOutfit.spareAdena(player) < price ? (en ? ", when I have spare " : ", когда свободных будет ") + price : "") + ".";
	}
}
