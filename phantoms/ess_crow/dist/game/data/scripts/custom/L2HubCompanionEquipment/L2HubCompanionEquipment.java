// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package custom.L2HubCompanionEquipment;

import static org.l2jmobius.gameserver.entity.itemcontainer.Inventory.*;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.BodyPart;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.handler.CommunityBoardHandler;
import org.l2jmobius.gameserver.handler.IParseBoardHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomUi;

/** Снаряжение персонажа из каталога в Alt+B для Essence 542. */
public final class L2HubCompanionEquipment implements IParseBoardHandler
{
	private static final String COMMAND = "_bbshubcompgear";

	@Override
	public String[] getCommandList()
	{
		return new String[] { COMMAND };
	}

	@Override
	public boolean onCommand(String command, Player owner)
	{
		final String[] args = command.split(" ", -1);
		if ((args.length != 3) || !COMMAND.equals(args[0]))
		{
			return false;
		}
		final Player companion = PhantomUi.activeOwnedProfession(owner, args[1]);
		final StringBuilder html = new StringBuilder("<html><body><center><br><font color=LEVEL>").append(tr("Экипировка")).append("</font><br1>");
		if (companion == null)
		{
			html.append(tr("Вызови своего напарника в пати, чтобы посмотреть его экипировку.")).append("<br>");
		}
		else
		{
			html.append(escape(companion.getName())).append("<br><br><table width=470><tr>");
			final String base = COMMAND + " " + companion.getName() + " ";
			final Inventory inv = companion.getInventory();
			final boolean artifactsEquipped = inv.getPaperdollItem(PAPERDOLL_ARTIFACT_BOOK) != null;
			tab(html, tr("Оружие и броня"), base + "combat");
			tab(html, tr("Украшения"), base + "jewelry");
			tab(html, tr("Аксессуары"), base + "accessories");
			if (artifactsEquipped)
			{
				tab(html, tr("Артефакты"), base + "artifacts");
			}
			html.append("</tr></table><br><table width=470>");
			switch (!artifactsEquipped && "artifacts".equals(args[2]) ? "accessories" : args[2])
			{
				case "combat" -> combat(html, inv);
				case "jewelry" -> jewelry(html, inv);
				case "accessories" -> accessories(html, companion, inv);
				case "artifacts" -> artifacts(html, inv);
				default -> { return false; }
			}
			html.append("</table><br>");
		}
		button(html, tr("Мои напарники"), "_bbshubbuddy profession owned.0", 135);
		CommunityBoardHandler.separateAndSend(html.append("</center></body></html>").toString(), owner);
		return true;
	}

	private static void combat(StringBuilder html, Inventory inv)
	{
		row(html, inv, PAPERDOLL_RHAND, tr("Основная рука"));
		final Item weapon = inv.getPaperdollItem(PAPERDOLL_RHAND);
		row(html, inv, PAPERDOLL_LHAND, tr("Вторая рука"), ((weapon != null) && (weapon.getTemplate().getBodyPart() == BodyPart.LR_HAND)) ? tr("Занята двуручным оружием") : "");
		row(html, inv, PAPERDOLL_HEAD, tr("Шлем"));
		row(html, inv, PAPERDOLL_CHEST, tr("Доспех"));
		final Item chest = inv.getPaperdollItem(PAPERDOLL_CHEST);
		row(html, inv, PAPERDOLL_LEGS, tr("Поножи"), ((chest != null) && (chest.getTemplate().getBodyPart() == BodyPart.FULL_ARMOR)) ? tr("Часть цельного доспеха") : "");
		row(html, inv, PAPERDOLL_GLOVES, tr("Перчатки"));
		row(html, inv, PAPERDOLL_FEET, tr("Сапоги"));
		row(html, inv, PAPERDOLL_UNDER, tr("Рубаха или подвеска"));
		row(html, inv, PAPERDOLL_CLOAK, tr("Плащ"));
		row(html, inv, PAPERDOLL_BELT, tr("Пояс"));
	}

	private static void jewelry(StringBuilder html, Inventory inv)
	{
		row(html, inv, PAPERDOLL_NECK, tr("Ожерелье"));
		rows(html, inv, PAPERDOLL_REAR, 2, tr("Серьга"));
		rows(html, inv, PAPERDOLL_RFINGER, 2, tr("Кольцо"));
		rows(html, inv, PAPERDOLL_HAIR, 2, tr("Украшение для волос"));
	}

	private static void accessories(StringBuilder html, Player companion, Inventory inv)
	{
		row(html, inv, PAPERDOLL_RBRACELET, tr("Правый браслет"));
		row(html, inv, PAPERDOLL_LBRACELET, tr("Левый браслет"));
		row(html, inv, PAPERDOLL_BROOCH, tr("Брошь"));
		rows(html, inv, PAPERDOLL_DECO1, Math.min(inv.getTalismanSlots(), 6), tr("Талисман"));
		rows(html, inv, PAPERDOLL_AGATHION1, Math.min(inv.getAgathionSlots(), 5), tr("Агатион"));
		rows(html, inv, PAPERDOLL_BROOCH_JEWEL1, Math.min(inv.getBroochJewelSlots(), 6), tr("Камень броши"));
		for (int slot = 1; slot <= companion.getAvailableHennaSlots(); slot++)
		{
			final var henna = companion.getHenna(slot);
			if (henna != null)
			{
				final var item = ItemData.getInstance().getTemplate(henna.getDyeItemId());
				if (item != null)
				{
					html.append("<tr><td>").append(tr("Краска")).append(' ').append(slot).append("</td><td></td><td>")
						.append(escape(item.getName())).append(" (Lv. ").append(henna.getPatternLevel()).append(")</td></tr>");
				}
			}
		}
	}

	private static void artifacts(StringBuilder html, Inventory inv)
	{
		row(html, inv, PAPERDOLL_ARTIFACT_BOOK, tr("Книга артефактов"));
		final int capacity = Math.min(inv.getArtifactSlots(), 3);
		rows(html, inv, PAPERDOLL_ARTIFACT1, 4 * capacity, tr("Баланс"));
		rows(html, inv, PAPERDOLL_ARTIFACT13, capacity, tr("Атака"));
		rows(html, inv, PAPERDOLL_ARTIFACT16, capacity, tr("Защита"));
		rows(html, inv, PAPERDOLL_ARTIFACT19, capacity, tr("Поддержка"));
	}

	private static void rows(StringBuilder html, Inventory inv, int first, int count, String label)
	{
		for (int index = 0; index < count; index++)
		{
			row(html, inv, first + index, label + " " + (index + 1));
		}
	}

	private static void row(StringBuilder html, Inventory inv, int slot, String label)
	{
		row(html, inv, slot, label, "");
	}

	private static void row(StringBuilder html, Inventory inv, int slot, String label, String occupied)
	{
		final Item item = inv.getPaperdollItem(slot);
		html.append("<tr><td width=155>").append(label).append("</td><td width=28>");
		if ((item != null) && (item.getTemplate().getIcon() != null))
		{
			html.append("<img src=\"").append(escape(item.getTemplate().getIcon())).append("\" width=24 height=24>");
		}
		html.append("</td><td width=287>");
		if (item == null)
		{
			html.append("<font color=808080>").append(occupied.isEmpty() ? "—" : occupied).append("</font>");
		}
		else
		{
			if (item.getEnchantLevel() > 0)
			{
				html.append('+').append(item.getEnchantLevel()).append(' ');
			}
			html.append(escape(item.getTemplate().getName()));
		}
		html.append("</td></tr>");
	}

	private static void tab(StringBuilder html, String label, String command)
	{
		html.append("<td>");
		button(html, label, command, 114);
		html.append("</td>");
	}

	private static void button(StringBuilder html, String label, String command, int width)
	{
		html.append("<button value=\"").append(label).append("\" action=\"bypass ").append(command)
			.append("\" width=").append(width).append(" height=21 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">");
	}

	private static String escape(String text)
	{
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	public static void main(String[] args)
	{
		CommunityBoardHandler.getInstance().registerHandler(new L2HubCompanionEquipment());
	}
}
