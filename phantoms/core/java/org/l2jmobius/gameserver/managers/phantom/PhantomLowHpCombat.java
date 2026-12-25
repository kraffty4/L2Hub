package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.w3c.dom.Element;

/** Согласование лечения с боевыми селф-усилениями, для которых нужно снизить HP. */
final class PhantomLowHpCombat
{
	// Семейства атакующих усилений: пороги активации берём из датапака текущей хроники.
	private static final int[] BUFFS = {176, 420, 406}; // Frenzy, Zealot, Angelic Icon.
	private static final Map<Integer, Integer> LIMITS = new ConcurrentHashMap<>();
	private static final Logger LOGGER = Logger.getLogger(PhantomLowHpCombat.class.getName());

	enum Healing
	{
		NORMAL, WAIT, FULL
	}

	private PhantomLowHpCombat()
	{
	}

	static Healing healing(Player member)
	{
		final boolean fighting = (!PhantomManager.getInstance().isPhantom(member) || controlledCompanion(member)) && !member.isAlikeDead() && (member.isInCombat() ||
			((member.getTarget() instanceof Monster enemy) && !enemy.isAlikeDead() && (member.getAI().getIntention() == Intention.ATTACK)));
		boolean casting = false;
		boolean recovering = false;
		boolean ready = false;
		for (int original : BUFFS)
		{
			final Skill skill = member.getKnownSkill(PhantomCompat.professionSkillId(member, original));
			final int limit = limit(skill);
			if (limit == 0)
			{
				continue;
			}
			casting |= PhantomCompat.castingSkill(member, skill);
			recovering |= hasEffect(member, skill) || member.hasSkillReuse(skill.getReuseHashCode());
			ready |= fighting && affordable(member, skill) && available(member, skill) &&
				((hp(member) > limit) || skill.checkCondition(member, member, false));
		}
		return healing(casting, recovering, ready);
	}

	static boolean controlledCompanion(Player member)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
		return (template != null) && PhantomCompanionManager.getInstance().isCompanion(template);
	}

	static Healing healing(boolean casting, boolean recovering, boolean ready)
	{
		return casting ? Healing.WAIT : recovering ? Healing.FULL : ready ? Healing.WAIT : Healing.NORMAL;
	}

	static boolean needsRecovery(Healing healing, double hp, int threshold, boolean routine)
	{
		return (healing != Healing.WAIT) && (hp < ((healing == Healing.FULL) && routine ? 100 : threshold));
	}

	/** Выбранное усиление может начать только сам боец, когда выполнены его родные условия. */
	static Skill readyBuff(Player member)
	{
		for (int original : BUFFS)
		{
			final Skill skill = member.getKnownSkill(PhantomCompat.professionSkillId(member, original));
			final int limit = limit(skill);
			if ((limit > 0) && (hp(member) <= limit) && !hasEffect(member, skill) && available(member, skill) &&
				affordable(member, skill) && skill.checkCondition(member, member, false))
			{
				return skill;
			}
		}
		return null;
	}

	private static boolean affordable(Player member, Skill skill)
	{
		return (member.getCurrentMp() >= (member.getStat().getMpConsume(skill) + member.getStat().getMpInitialConsume(skill))) &&
			(member.getCurrentHp() > skill.getHpConsume()) && PhantomSupport.hasSkillSupply(member, skill);
	}

	private static boolean available(Player member, Skill skill)
	{
		return !member.isSkillDisabled(skill) && (skill.isMagic() ? !member.isMuted() : !member.isPhysicalMuted());
	}

	private static boolean hasEffect(Player member, Skill skill)
	{
		return member.getEffectList().getBuffInfoBySkillId(skill.getId()) != null;
	}

	private static double hp(Player member)
	{
		return 100 * member.getCurrentHp() / Math.max(1, member.getMaxHp());
	}

	private static int limit(Skill skill)
	{
		return (skill == null) || !PhantomCompat.isSelfTarget(skill) ? 0 : LIMITS.computeIfAbsent(skill.getId(), PhantomLowHpCombat::readLimit);
	}

	private static int readLimit(int id)
	{
		final int start = (id / 100) * 100;
		final File file = new File(ServerConfig.DATAPACK_ROOT, String.format("data/stats/skills/%05d-%05d.xml", start, start + 99));
		try
		{
			return readLimit(file, id);
		}
		catch (Exception e)
		{
			LOGGER.warning("PhantomLowHpCombat: " + file + ": " + e.getMessage());
			return 0;
		}
	}

	/** В старых XML — player hp, в новых — RemainHpPer; условия эффектов здесь не учитываются. */
	static int readLimit(File file, int id) throws Exception
	{
		if (!file.isFile())
		{
			return 0;
		}
		final var nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getDocumentElement().getElementsByTagName("skill");
		for (int i = 0; i < nodes.getLength(); i++)
		{
			final Element skill = (Element) nodes.item(i);
			if (!Integer.toString(id).equals(skill.getAttribute("id")))
			{
				continue;
			}
			final var children = skill.getChildNodes();
			for (int j = 0; j < children.getLength(); j++)
			{
				if (!(children.item(j) instanceof Element conditions) || !"conditions".equals(conditions.getTagName()))
				{
					continue;
				}
				final var players = conditions.getElementsByTagName("player");
				for (int k = 0; k < players.getLength(); k++)
				{
					final Element player = (Element) players.item(k);
					if (player.hasAttribute("hp"))
					{
						return Integer.parseInt(player.getAttribute("hp"));
					}
				}
				final var modern = conditions.getElementsByTagName("condition");
				for (int k = 0; k < modern.getLength(); k++)
				{
					final Element condition = (Element) modern.item(k);
					if ("RemainHpPer".equals(condition.getAttribute("name")) && "LESS".equals(text(condition, "percentType")) && "CASTER".equals(text(condition, "affectType")))
					{
						return Integer.parseInt(text(condition, "amount"));
					}
				}
			}
		}
		return 0;
	}

	private static String text(Element element, String tag)
	{
		final var nodes = element.getElementsByTagName(tag);
		return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().trim();
	}
}
