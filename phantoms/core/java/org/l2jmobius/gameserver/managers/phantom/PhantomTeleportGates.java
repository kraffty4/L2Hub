// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.data.xml.TeleporterData;
import org.l2jmobius.gameserver.entity.Location;

/** Маршруты городских хранителей врат. Земля и подпись общие, точки и права берём из загруженных таблиц хроники. */
final class PhantomTeleportGates
{
	private static final int[] TOWNS = { 30006, 30059, 30080, 30134, 30146, 30177, 30233, 30256, 30320, 30540, 30576, 30836, 30848, 30878, 30899, 31275, 31320, 31698, 31699, 31964, 32163, 32189 };
	private static final List<String> LISTS = List.of("NORMAL", "HUNTING", "NOBLES_ADENA", "NOBLES_TOKEN");

	private record Name(String land, String ru, String former) {}
	private record Position(int x, int y, int z) {}

	record Point(String title, String key, String former, boolean nobles, Location entry)
	{
		// И для кнопки, и при самом перелёте. Отдельного разрешения у доски нет.
		boolean available(boolean noble)
		{
			return !nobles || noble;
		}

		int order(String land)
		{
			if (nobles)
			{
				return 4;
			}
			if (former.equals(land))
			{
				return 0;
			}
			if (former.equals("NeutralZone"))
			{
				return 2;
			}
			return former.isEmpty() ? 3 : 1;
		}
	}

	private PhantomTeleportGates()
	{
	}

	/** У одного места бывают разные написания, а одна точка встречается у нескольких NPC.
	 * Сначала обычные списки. Номер в команде только для сверки с заново построенным списком. */
	static Map<String, List<Point>> read(boolean en)
	{
		final TeleporterData data = TeleporterData.getInstance();
		final Map<String, List<Point>> result = new HashMap<>();
		final Set<Name> names = new HashSet<>();
		final Set<Position> used = new HashSet<>();
		for (String type : LISTS)
		{
			for (int npc : TOWNS)
			{
				final var holder = data.getHolder(npc, type);
				if ((holder == null) || !type.equals(holder.getType().name()))
				{
					continue;
				}
				for (var location : holder.getLocations())
				{
					final String english = location.getName();
					final Name name = english == null ? null : PLACES.get(english);
					if ((name == null) || names.contains(name) || !used.add(new Position(location.getX(), location.getY(), location.getZ())))
					{
						continue;
					}
					names.add(name);
					final String key = npc + "_" + type + "_" + location.getId();
					result.computeIfAbsent(name.land(), k -> new ArrayList<>()).add(new Point(en ? english : name.ru(), key, name.former(), holder.isNoblesse(), location));
				}
			}
		}
		result.forEach((land, points) -> points.sort(Comparator.comparingInt((Point p) -> p.order(land)).thenComparing(Point::title, String.CASE_INSENSITIVE_ORDER).thenComparing(Point::key)));
		return result;
	}

	// Направление → земля по принадлежности HuntingZone High Five. У отдельных входов без своего имени
	// взята ближайшая точка таблицы. Русское название по ZoneName, для ярусов и входов добавлено уточнение.
	// Последнее поле связывает город или Нейтральную Зону с прежней командой перехода.
	private static final Map<String, Name> PLACES = Map.ofEntries(
		Map.entry("Abandoned Camp", new Name("Gludio", "Заброшенный Лагерь", "")),
		Map.entry("Center of the Elven Ruins", new Name("Gludio", "Центр Эльфийских Руин", "")),
		Map.entry("Center of the Forgotten Temple", new Name("Gludio", "Центр Забытого Храма", "")),
		Map.entry("Elven Ruins", new Name("Gludio", "Эльфийские Руины", "")),
		Map.entry("Evil Hunting Grounds", new Name("Gludio", "Охотничьи Угодья Зла", "")),
		Map.entry("Fellmere Harvesting Grounds", new Name("Gludio", "Охотничьи Угодья Фельмер", "")),
		Map.entry("Forgotten Temple", new Name("Gludio", "Забытый Храм", "")),
		Map.entry("Gludin Arena", new Name("Gludio", "Арена Глудина", "")),
		Map.entry("Langk Lizardman Dwelling", new Name("Gludio", "Поселение Ящеров Лангк", "")),
		Map.entry("Langk Lizardman Dwellings", new Name("Gludio", "Поселение Ящеров Лангк", "")),
		Map.entry("Neutral Zone", new Name("Gludio", "Нейтральная Зона", "NeutralZone")),
		Map.entry("Obelisk of Victory", new Name("Gludio", "Обелиск Победы", "")),
		Map.entry("Orc Barracks", new Name("Gludio", "Лагерь Орков", "")),
		Map.entry("Red Rock Ridge", new Name("Gludio", "Подножье Горы", "")),
		Map.entry("Ruins of Agony", new Name("Gludio", "Руины Страданий", "")),
		Map.entry("Ruins of Despair", new Name("Gludio", "Руины Отчаяния", "")),
		Map.entry("Singing Waterfall", new Name("Gludio", "Поющий Водопад", "")),
		Map.entry("Talking Island Village", new Name("Gludio", "Деревня Говорящего Острова", "TalkingIsland")),
		Map.entry("Talking Island, Northern Territory", new Name("Gludio", "Говорящий Остров (север)", "")),
		Map.entry("Talking Island, Western Territory (Northern Area)", new Name("Gludio", "Говорящий Остров (северо-запад)", "")),
		Map.entry("The Ant Nest", new Name("Gludio", "Муравейник", "")),
		Map.entry("The Center of the Neutral Zone", new Name("Gludio", "Центр Нейтральной Зоны", "")),
		Map.entry("The Town of Gludio", new Name("Gludio", "Глудио", "Gludio")),
		Map.entry("The Village of Gludin", new Name("Gludio", "Деревня Глудин", "Gludin")),
		Map.entry("Wastelands", new Name("Gludio", "Пустошь", "")),
		Map.entry("Wastelands, Western Region", new Name("Gludio", "Пустошь (запад)", "")),
		Map.entry("Windawood Manor", new Name("Gludio", "Поместье Виндавуд", "")),
		Map.entry("Windmill Hill", new Name("Gludio", "Холм Ветряных Мельниц", "")),
		Map.entry("Windy Hill", new Name("Gludio", "Холм Ветров", "")),
		Map.entry("Bee Hive", new Name("Dion", "Пасека", "")),
		Map.entry("Cruma Marshlands", new Name("Dion", "Топи Крумы", "")),
		Map.entry("Cruma Tower", new Name("Dion", "Башня Крумы", "")),
		Map.entry("Cruma Tower - First Floor", new Name("Dion", "Башня Крумы, 1-й этаж", "")),
		Map.entry("Cruma Tower - Second Floor", new Name("Dion", "Башня Крумы, 2-й этаж", "")),
		Map.entry("Execution Ground", new Name("Dion", "Земля Казненных", "")),
		Map.entry("Execution Grounds", new Name("Dion", "Земля Казненных", "")),
		Map.entry("Floran Agricultural Area", new Name("Dion", "Угодья Флорана", "")),
		Map.entry("Fortress of Resistance", new Name("Dion", "Укрепление Партизан", "")),
		Map.entry("Plains of Dion", new Name("Dion", "Равнины Диона", "")),
		Map.entry("Tanor Canyon", new Name("Dion", "Каньон Танор", "")),
		Map.entry("The Center of the Cruma Marshlands", new Name("Dion", "Центр Топей Крумы", "")),
		Map.entry("The Town of Dion", new Name("Dion", "Дион", "Dion")),
		Map.entry("Antharas Lair", new Name("Giran", "Логово Антараса", "")),
		Map.entry("Antharas Lair, Heart of Warding", new Name("Giran", "Логово Антараса, Сердце Заключенного", "")),
		Map.entry("Antharas' Lair", new Name("Giran", "Логово Антараса", "")),
		Map.entry("Antharas' Lair - 1st Level", new Name("Giran", "Логово Антараса, 1-й уровень", "")),
		Map.entry("Antharas' Lair - 2nd Level", new Name("Giran", "Логово Антараса, 2-й уровень", "")),
		Map.entry("Antharas' Lair - Magic Force Field Bridge", new Name("Giran", "Логово Антараса, мост силового поля", "")),
		Map.entry("Antharas's Lair", new Name("Giran", "Логово Антараса", "")),
		Map.entry("Breka's Stronghold", new Name("Giran", "Укрепление Бреки", "")),
		Map.entry("Death Pass", new Name("Giran", "Долина Смерти", "")),
		Map.entry("Devil's Isle", new Name("Giran", "Остров Дьявола", "")),
		Map.entry("Dragon Valley", new Name("Giran", "Долина Драконов", "")),
		Map.entry("Dragon Valley, Traders Post", new Name("Giran", "Долина Драконов, торговый пост", "")),
		Map.entry("Giran Arena", new Name("Giran", "Арена Гирана", "")),
		Map.entry("Giran Harbor", new Name("Giran", "Гавань Гирана", "")),
		Map.entry("Giran Territory", new Name("Giran", "Земли Гирана", "")),
		Map.entry("Gorgon Flower Garden", new Name("Giran", "Сад Горгон", "")),
		Map.entry("Gorgon's Flower Garden", new Name("Giran", "Сад Горгон", "")),
		Map.entry("Hardin's Private Academy", new Name("Giran", "Академия Хардина", "")),
		Map.entry("Hardins Private Academy", new Name("Giran", "Академия Хардина", "")),
		Map.entry("The Center of Dragon Valley", new Name("Giran", "Центр Долины Драконов", "")),
		Map.entry("The Heart of Antharas' Lair", new Name("Giran", "Сердце Логова Антараса", "")),
		Map.entry("The Heart of Antharas's Lair", new Name("Giran", "Сердце Логова Антараса", "")),
		Map.entry("The Town of Giran", new Name("Giran", "Гиран", "Giran")),
		Map.entry("Alligator Island", new Name("Innadril", "Остров Аллигаторов", "")),
		Map.entry("Field of Silence", new Name("Innadril", "Поля Безмолвия", "")),
		Map.entry("Field of Silence (Western Section)", new Name("Innadril", "Поля Безмолвия (запад)", "")),
		Map.entry("Field of Silence Center", new Name("Innadril", "Центр Полей Безмолвия", "")),
		Map.entry("Field of Whispers", new Name("Innadril", "Шепчущие Поля", "")),
		Map.entry("Field of Whispers (Eastern Section)", new Name("Innadril", "Шепчущие Поля (восток)", "")),
		Map.entry("Field of Whispers Center", new Name("Innadril", "Центр Шепчущих Полей", "")),
		Map.entry("Garden of Eva", new Name("Innadril", "Сады Богини Евы", "")),
		Map.entry("Garden of Eva - 2nd Level", new Name("Innadril", "Сады Богини Евы, 2-й ярус", "")),
		Map.entry("Garden of Eva - 2nd level", new Name("Innadril", "Сады Богини Евы, 2-й ярус", "")),
		Map.entry("Garden of Eva - 3rd Level", new Name("Innadril", "Сады Богини Евы, 3-й ярус", "")),
		Map.entry("Garden of Eva - 4th Level", new Name("Innadril", "Сады Богини Евы, 4-й ярус", "")),
		Map.entry("Garden of Eva - 5th Level", new Name("Innadril", "Сады Богини Евы, 5-й ярус", "")),
		Map.entry("Garden of Eva - 5th level", new Name("Innadril", "Сады Богини Евы, 5-й ярус", "")),
		Map.entry("Heine", new Name("Innadril", "Хейн", "Innadril")),
		Map.entry("Inside the Garden of Eva", new Name("Innadril", "Внутри Садов Богини Евы", "")),
		Map.entry("Isle of Prayer", new Name("Innadril", "Кристальный Остров", "")),
		Map.entry("The Center of Alligator Island", new Name("Innadril", "Центр Острова Аллигаторов", "")),
		Map.entry("Altar of Rites", new Name("Oren", "Церемониальный алтарь", "")),
		Map.entry("Center of the School of Dark Arts", new Name("Oren", "Центр Школы Темной Магии", "")),
		Map.entry("Dark Elf Village", new Name("Oren", "Деревня Темных Эльфов", "DarkElfTerritory")),
		Map.entry("Dark Elven Village", new Name("Oren", "Деревня Темных Эльфов", "DarkElfTerritory")),
		Map.entry("Dark Forest", new Name("Oren", "Темный Лес", "")),
		Map.entry("Elven Forest", new Name("Oren", "Эльфийский Лес", "")),
		Map.entry("Elven Fortress", new Name("Oren", "Эльфийская Крепость", "")),
		Map.entry("Elven Village", new Name("Oren", "Эльфийская Деревня", "ElvenTerritory")),
		Map.entry("Enchanted Valley, Northern Region", new Name("Oren", "Волшебная Долина (север)", "")),
		Map.entry("Forest of Evil", new Name("Oren", "Лес Зла", "")),
		Map.entry("Ivory Tower", new Name("Oren", "Башня Слоновой Кости", "")),
		Map.entry("Oren Castle Town", new Name("Oren", "Орен", "Oren")),
		Map.entry("Outlaw Forest", new Name("Oren", "Лес Разбойников", "")),
		Map.entry("Plains of the Lizardmen", new Name("Oren", "Долина Ящеров", "")),
		Map.entry("Sea of Spores", new Name("Oren", "Море Спор", "")),
		Map.entry("Sel Mahum Training Grounds (Center)", new Name("Oren", "Школа Полномочий (центр)", "")),
		Map.entry("Sel Mahum Training Grounds (South Gate)", new Name("Oren", "Школа Полномочий (южные ворота)", "")),
		Map.entry("Sel Mahum Training Grounds (West Gate)", new Name("Oren", "Школа Полномочий (западные ворота)", "")),
		Map.entry("Skyshadow Meadow", new Name("Oren", "Луг Небесной Тени", "")),
		Map.entry("Spider Nest", new Name("Oren", "Гнездо Пауков", "")),
		Map.entry("Swampland", new Name("Oren", "Топи", "")),
		Map.entry("The Center of the Dark Forest", new Name("Oren", "Центр Темного Леса", "")),
		Map.entry("Timak Outpost", new Name("Oren", "Застава Тимак", "")),
		Map.entry("Town of Oren", new Name("Oren", "Орен", "Oren")),
		Map.entry("Ancient Battleground", new Name("Aden", "Древнее Поле Битвы", "")),
		Map.entry("Anghel Waterfall", new Name("Aden", "Ангельский Водопад", "")),
		Map.entry("Blazing Swamp", new Name("Aden", "Раскаленные Топи", "")),
		Map.entry("Coliseum", new Name("Aden", "Колизей", "")),
		Map.entry("Enchanted Valley, Southern Region", new Name("Aden", "Волшебная Долина (юг)", "")),
		Map.entry("Entrance to The Giant's Cave", new Name("Aden", "Вход в Пещеру Гигантов", "")),
		Map.entry("Fields of Massacre", new Name("Aden", "Поле Брани", "")),
		Map.entry("Forest of Mirrors", new Name("Aden", "Лес Зеркал", "")),
		Map.entry("Forsaken Plains", new Name("Aden", "Забытые Равнины", "")),
		Map.entry("Hunter's Village", new Name("Aden", "Деревня Охотников", "Hunters")),
		Map.entry("Hunters Valley", new Name("Aden", "Долина Охотников", "")),
		Map.entry("Hunters Village", new Name("Aden", "Деревня Охотников", "Hunters")),
		Map.entry("Isle of Souls Harbor", new Name("Aden", "Гавань Острова Душ", "")),
		Map.entry("Kamael Village", new Name("Aden", "Деревня Камаэль", "Kamael")),
		Map.entry("Plains of Glory", new Name("Aden", "Равнины Славы", "")),
		Map.entry("Seal of Shilen", new Name("Aden", "Печать Шилен", "")),
		Map.entry("Silent Valley", new Name("Aden", "Долина Безмолвия", "")),
		Map.entry("Stronghold I", new Name("Aden", "Алтарь Золота", "")),
		Map.entry("Stronghold II", new Name("Aden", "Алтарь Мимира", "")),
		Map.entry("Stronghold III", new Name("Aden", "Алтарь Норнил", "")),
		Map.entry("The Center of the Enchanted Valley", new Name("Aden", "Центр Волшебной Долины", "")),
		Map.entry("The Center of the Forest of Mirrors", new Name("Aden", "Центр Леса Зеркал", "")),
		Map.entry("The Giant's Cave Lower Layer", new Name("Aden", "Пещера Гигантов, Нижний Ярус", "")),
		Map.entry("The Giant's Cave Upper Layer", new Name("Aden", "Пещера Гигантов, Верхний Ярус", "")),
		Map.entry("Tower of Insolence", new Name("Aden", "Башня Дерзости", "")),
		Map.entry("Tower of Insolence, 10th Floor", new Name("Aden", "Башня Дерзости: 10-й этаж", "")),
		Map.entry("Tower of Insolence, 13th Floor", new Name("Aden", "Башня Дерзости: 13-й этаж", "")),
		Map.entry("Tower of Insolence, 3rd Floor", new Name("Aden", "Башня Дерзости: 3-й этаж", "")),
		Map.entry("Tower of Insolence, 5th Floor", new Name("Aden", "Башня Дерзости: 5-й этаж", "")),
		Map.entry("Tower of Insolence, 7th Floor", new Name("Aden", "Башня Дерзости: 7-й этаж", "")),
		Map.entry("Town of Aden", new Name("Aden", "Город Аден", "Aden")),
		Map.entry("War-Torn Plains", new Name("Aden", "Равнины Неистовства", "")),
		Map.entry("Devil's Pass", new Name("Goddard", "Ущелье Дьявола", "")),
		Map.entry("Entrance to the Forge of the Gods", new Name("Goddard", "Вход в Кузницу Богов", "")),
		Map.entry("Forge of the Gods - Lower Level", new Name("Goddard", "Кузница Богов, Нижний Уровень", "")),
		Map.entry("Forge of the Gods - Top Level", new Name("Goddard", "Кузница Богов, Верхний Уровень", "")),
		Map.entry("Forge of the Gods, Lower Level", new Name("Goddard", "Кузница Богов, Нижний Уровень", "")),
		Map.entry("Forge of the Gods, Top Level", new Name("Goddard", "Кузница Богов, Верхний Уровень", "")),
		Map.entry("Four Sepulchers", new Name("Goddard", "Четыре Гробницы", "")),
		Map.entry("Garden of Wild Beasts", new Name("Goddard", "Сад Чудовищ", "")),
		Map.entry("Hot Springs", new Name("Goddard", "Горячие Источники", "")),
		Map.entry("Imperial Tomb", new Name("Goddard", "Гробница Императоров", "")),
		Map.entry("Ketra Orc Outpost", new Name("Goddard", "Застава Орков Кетра", "")),
		Map.entry("Ketra Orc Village", new Name("Goddard", "Деревня Орков Кетра", "")),
		Map.entry("Shrine of Loyalty", new Name("Goddard", "Усыпальница Верности", "")),
		Map.entry("The Center of the Hot Springs", new Name("Goddard", "Центр Горячих Источников", "")),
		Map.entry("The Center of the Wall of Argos", new Name("Goddard", "Центр Стены Аргоса", "")),
		Map.entry("The Town of Goddard", new Name("Goddard", "Годдард", "Goddard")),
		Map.entry("Town of Goddard", new Name("Goddard", "Годдард", "Goddard")),
		Map.entry("Varka Silenos Stronghold", new Name("Goddard", "Лагерь Фавнов Варка", "")),
		Map.entry("Varka Silenos Village", new Name("Goddard", "Деревня Фавнов Варка", "")),
		Map.entry("Wall of Argos", new Name("Goddard", "Стена Аргоса", "")),
		Map.entry("Cursed Village", new Name("Rune", "Проклятая Деревня", "")),
		Map.entry("Forest of the Dead", new Name("Rune", "Лес Неупокоенных", "")),
		Map.entry("Monastery of Silence", new Name("Rune", "Монастырь Безмолвия", "")),
		Map.entry("Primeval Isle Wharf", new Name("Rune", "Пристань Первобытного Острова", "")),
		Map.entry("Rune Castle Town Guild", new Name("Rune", "Руна, гильдия", "")),
		Map.entry("Rune Castle Town Store", new Name("Rune", "Руна, лавка", "")),
		Map.entry("Rune Township", new Name("Rune", "Руна", "Rune")),
		Map.entry("Rune Township Guild", new Name("Rune", "Руна, гильдия", "")),
		Map.entry("Rune Township Temple", new Name("Rune", "Руна, храм", "")),
		Map.entry("Shyeed's Cavern", new Name("Rune", "Пещера Шиид", "")),
		Map.entry("Stakato Nest", new Name("Rune", "Гнездо Стакато", "")),
		Map.entry("Swamp of Screams", new Name("Rune", "Болото Криков", "")),
		Map.entry("The Center of the Forest of the Dead", new Name("Rune", "Центр Леса Неупокоенных", "")),
		Map.entry("The Center of the Valley of Saints", new Name("Rune", "Центр Долины Святых", "")),
		Map.entry("Valley of Saints", new Name("Rune", "Долина Святых", "")),
		Map.entry("Wild Beast Pastures", new Name("Rune", "Загон Диких Зверей", "")),
		Map.entry("Abandoned Coal Mines", new Name("Schuttgart", "Заброшенный Угольный Рудник", "")),
		Map.entry("Cave of Trials", new Name("Schuttgart", "Пещера Испытаний", "")),
		Map.entry("Crypts of Disgrace", new Name("Schuttgart", "Склепы Позора", "")),
		Map.entry("Den of Evil", new Name("Schuttgart", "Логово Зла", "")),
		Map.entry("Dwarven Village", new Name("Schuttgart", "Деревня Гномов", "DwarvenTerritory")),
		Map.entry("Eastern Mining Zone (Northeastern Shore)", new Name("Schuttgart", "Восточные Рудники (северо-восточный берег)", "")),
		Map.entry("Frost Lake", new Name("Schuttgart", "Замерзшее Озеро", "")),
		Map.entry("Frozen Labyrinth", new Name("Schuttgart", "Ледяной Лабиринт", "")),
		Map.entry("Frozen Waterfall", new Name("Schuttgart", "Замерзший Водопад", "")),
		Map.entry("Grave Robber Hideout", new Name("Schuttgart", "Укрытие Грабителей Могил", "")),
		Map.entry("Iceman's Hut", new Name("Schuttgart", "Хижина Ледяного Человека", "")),
		Map.entry("Immortal Plateau, Northern Region", new Name("Schuttgart", "Плато Бессмертия (север)", "")),
		Map.entry("Immortal Plateau, Southern Region", new Name("Schuttgart", "Плато Бессмертия (юг)", "")),
		Map.entry("Mithril Mines", new Name("Schuttgart", "Мифриловый Рудник", "")),
		Map.entry("Mithril Mines Eastern Entrance", new Name("Schuttgart", "Мифриловый Рудник, восточный вход", "")),
		Map.entry("Mithril Mines Western Entrance", new Name("Schuttgart", "Мифриловый Рудник, западный вход", "")),
		Map.entry("Orc Village", new Name("Schuttgart", "Деревня Орков", "OrcTerritory")),
		Map.entry("Pavel Ruins", new Name("Schuttgart", "Заброшенная Мастерская", "")),
		Map.entry("Plunderous Plains", new Name("Schuttgart", "Разграбленные Равнины", "")),
		Map.entry("Sky Wagon Relic", new Name("Schuttgart", "Руины Воздушной Дороги", "")),
		Map.entry("The Center of the Abandoned Coal Mines", new Name("Schuttgart", "Центр Заброшенного Угольного Рудника", "")),
		Map.entry("The Center of the Mithril Mines", new Name("Schuttgart", "Центр Мифрилового Рудника", "")),
		Map.entry("The Dwarven Village", new Name("Schuttgart", "Деревня Гномов", "DwarvenTerritory")),
		Map.entry("The Immortal Plateau", new Name("Schuttgart", "Плато Бессмертия", "")),
		Map.entry("The Immortal Plateau, Southern Region", new Name("Schuttgart", "Плато Бессмертия (юг)", "")),
		Map.entry("The Orc Village", new Name("Schuttgart", "Деревня Орков", "OrcTerritory")),
		Map.entry("The Town of Schuttgart", new Name("Schuttgart", "Шутгарт", "Schuttgart")),
		Map.entry("Town of Schuttgart", new Name("Schuttgart", "Шутгарт", "Schuttgart")),
		Map.entry("Western Mining Zone (Central Shore)", new Name("Schuttgart", "Западные Рудники (центральный берег)", "")));
}
