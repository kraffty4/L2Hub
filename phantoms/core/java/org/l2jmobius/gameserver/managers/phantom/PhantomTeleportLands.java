// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

/** Один и тот же список земель для меню и безопасных закладок. */
final class PhantomTeleportLands
{
	record Land(String key, String town, String ru, String en)
	{
		String title(boolean english)
		{
			return english ? en : ru;
		}
	}

	// Земли из HuntingZone, в которых есть направления городских хранителей врат.
	static final List<Land> LANDS = List.of(
		new Land("Gludio", "Gludio", "Земли Глудио", "Gludio Territory"),
		new Land("Dion", "Dion", "Земли Диона", "Dion Territory"),
		new Land("Giran", "Giran", "Земли Гирана", "Giran Territory"),
		new Land("Innadril", "Heine", "Земли Иннадрила", "Innadril Territory"),
		new Land("Oren", "Oren", "Земли Орена", "Oren Territory"),
		new Land("Aden", "Aden", "Аден", "Aden Territory"),
		new Land("Goddard", "Goddard", "Земли Годдарда", "Goddard Territory"),
		new Land("Rune", "Rune", "Земли Руны", "Rune Territory"),
		new Land("Schuttgart", "Schuttgart", "Земли Шутгарта", "Schuttgart Territory"));

	// Узнаём прежние страницы и подписи спотов, в меню эти названия больше не выводим.
	private static final List<Land> OLD = List.of(
		new Land("Gludin", "Gludin", "Деревня Глудин", "Gludin Village"),
		new Land("NeutralZone", "", "Нейтральная Зона", "Neutral Zone"),
		new Land("Hunters", "Hunters", "Деревня Охотников", "Hunters Village"),
		new Land("TalkingIsland", "TalkingIsland", "Говорящий Остров", "Talking Island"),
		new Land("ElvenTerritory", "Elven", "Эльфийская Деревня", "Elven Village"),
		new Land("DarkElfTerritory", "DarkElven", "Деревня Темных Эльфов", "Dark Elf Village"),
		new Land("DwarvenTerritory", "Dwarven", "Деревня Гномов", "Dwarven Village"),
		new Land("OrcTerritory", "Orc", "Деревня Орков", "Orc Village"),
		new Land("Kamael", "Kamael", "Остров Душ", "Isle of Souls"),
		new Land("Others", "", "Другие земли", "Other lands"));

	static Land region(String key)
	{
		for (Land land : LANDS)
		{
			if (land.key().equals(key))
			{
				return land;
			}
		}
		for (Land land : OLD)
		{
			if (land.key().equals(key))
			{
				return land;
			}
		}
		return OLD.getLast();
	}

	// Для короткой кнопки оставляем название острова. У новых городов из своих сборок — их подпись.
	static String town(String key, String original)
	{
		return switch (key)
		{
			case "Aden" -> "Город Аден";
			case "Gludin" -> region("Gludin").ru();
			case "TalkingIsland" -> region("TalkingIsland").ru();
			case "Dwarven" -> region("DwarvenTerritory").ru();
			case "Orc" -> region("OrcTerritory").ru();
			case "Elven" -> region("ElvenTerritory").ru();
			case "DarkElven" -> region("DarkElfTerritory").ru();
			case "Kamael" -> "Деревня Камаэль";
			default -> original;
		};
	}

	private PhantomTeleportLands()
	{
	}

	/** Название страницы. Сохраняем только страницы, без действий с персонажем. */
	static String bookmark(String page, boolean en)
	{
		if (!page.startsWith("_bbshubspots "))
		{
			return null;
		}
		if (page.equals("_bbshubspots towns"))
		{
			return en ? "All towns" : "Все города";
		}
		if (page.equals("_bbshubspots farm"))
		{
			return en ? "Farming areas" : "Фарм-споты";
		}
		if (page.equals("_bbshubspots levels"))
		{
			return en ? "By monster level" : "По уровню мобов";
		}
		final String[] args = page.split(" ", -1);
		if ((args.length != 4) || !args[1].equals("land") || !args[3].matches("[0-9]{1,9}"))
		{
			return null;
		}
		final Land land = region(args[2]);
		if (!land.key().equals(args[2]))
		{
			return null;
		}
		final int number = Integer.parseInt(args[3]);
		return land.title(en) + (number == 0 ? "" : (en ? ", p. " : ", стр. ") + (number + 1));
	}
}
