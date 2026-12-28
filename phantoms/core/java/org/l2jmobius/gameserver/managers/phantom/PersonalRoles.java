// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompanionManager.Mode;

/**
 * L2Hub: чем занят напарник своей роли и как это назвать в окне (docs/PHANTOMS.md, «Напарники всех ролей»).<br>
 * Баффер — не только Prophet с посохом: певец, танцор и орки-бафферы ({@link #armed}) дерутся оружием, когда песни и бафы висят.
 */
final class PersonalRoles
{
	/** Ниже этого MP, % такой баффер бьёт только оружием: мана — на песни и бафы. */
	private static final int SKILLS_MIN_MP = 50;

	private PersonalRoles()
	{
	}

	/**
	 * Комплект баффера — с обычным оружием, а не с магическим.
	 */
	static boolean armedKit(PhantomTemplate template)
	{
		if ((template.getRole() != PhantomTemplate.Role.BUFFER) || (template.getProfession() != null) || template.getAllGear().isEmpty())
		{
			return false;
		}
		final ItemTemplate weapon = ItemData.getInstance().getTemplate(template.getAllGear().get(0).rhand);
		return (weapon != null) && weapon.isWeapon() && !weapon.isMagicWeapon();
	}

	/**
	 * @return баффер, который дерётся оружием, когда бафать некого
	 */
	static boolean armed(Player phantom, PhantomTemplate template)
	{
		return armedKit(template) && !PhantomHunterOutfit.caster(phantom);
	}

	/**
	 * Роль участника пати: у напарника и пешки — из шаблона, у живого — по классу. По умениям живого не судить: Heal учат все маги, Aggression — и певец с танцором.
	 */
	static PhantomTemplate.Role of(Player member)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(member.getName());
		return template != null ? template.getRole() : PhantomTemplate.Role.valueOf(PhantomPartyRoles.role(member.getPlayerClass().name()));
	}

	/**
	 * @return баффер с оружием бережёт ману на песни своей пати ({@link PhantomSupport#buffsParty}): умениями сейчас не бьёт
	 */
	static boolean savesMana(Player phantom)
	{
		if (!PhantomSupport.buffsParty(phantom) || (((phantom.getCurrentMp() * 100) / Math.max(1, phantom.getMaxMp())) >= SKILLS_MIN_MP))
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		return (template != null) && armed(phantom, template);
	}

	/**
	 * Строка окна: что напарник делает в этом режиме.
	 * @param armed баффер, который ещё и дерётся ({@link #armed})
	 * @param mana старейшина на мане ({@link PersonalMana#duty})
	 * @param profession напарник из каталога Essence: ходит за лидером пати
	 */
	static String label(PhantomTemplate.Role role, Mode mode, boolean armed, boolean mana, boolean profession)
	{
		if ((role == PhantomTemplate.Role.HEALER) || ((role == PhantomTemplate.Role.BUFFER) && !armed))
		{
			final String job = mana ? tr("льёт ману магам и хилерам, лечит, если кому-то плохо") : role == PhantomTemplate.Role.HEALER ? tr("лечит и поднимает") : tr("держит бафы на пати");
			return tr(mode == Mode.STAY ? "стоит на месте, " : profession ? "идёт за лидером пати, " : "идёт за тобой, ") + job;
		}
		return (armed ? tr("держит бафы на пати, ") : "") + label(mode, profession);
	}

	private static String label(Mode mode, boolean profession)
	{
		switch (mode)
		{
			case FOLLOW:
			{
				return tr(profession ? "идёт за лидером пати, только защищается" : "идёт за тобой, только защищается");
			}
			case STAY:
			{
				return tr("стоит на месте");
			}
			case HUNT:
			{
				return tr("качается рядом с тобой: сам бьёт всех мобов вокруг");
			}
			case LEAD:
			{
				return tr("ведёт кач: сам выбирает мобов, ты идёшь за ним");
			}
			default:
			{
				return tr(profession ? "идёт за лидером пати и бьёт его цель" : "идёт за тобой и бьёт твою цель");
			}
		}
	}

	/**
	 * Что напарник делает в пати вообще — для строки описания, в том числе ещё не призванного.
	 */
	static String job(PhantomTemplate template)
	{
		switch (template.getRole())
		{
			case HEALER:
			{
				return PersonalMana.dutyProfile(template) ? tr("Льёт ману магам и хилерам, лечит, когда кому-то плохо.") : tr("Лечит и поднимает пати, сам не дерётся.");
			}
			case BUFFER:
			{
				return armedKit(template) ? tr("Держит песни, танцы и бафы на пати, а когда всё висит — дерётся.") : tr("Держит бафы на пати и поднимает павших, сам не дерётся.");
			}
			case TANK:
			{
				return tr("Держит мобов на себе и снимает их с пати.");
			}
			default:
			{
				return tr("Бьёт твою цель или мобов вокруг.");
			}
		}
	}
}
