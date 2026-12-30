// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.data.xml.NpcNameLocalisationData;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Npc;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;

/** Подписи High Five. В HTML имена подставляет клиент. У JSON, сообщений и летописи своего клиента нет. */
public final class PhantomWorldNames
{
	private PhantomWorldNames()
	{
	}

	static String raid(Creature target, String fallback)
	{
		if ((target instanceof Npc npc) && fallback.equals(npc.getTemplate().getName()))
		{
			return html(npc.getTemplate(), "en".equals(L2HubWorldConfig.LANGUAGE));
		}
		return fallback;
	}

	/** Только текст ячейки HTML. Для подменённой внешности нужен номер из NpcInfo, у именованных сервером остаётся их собственное имя. */
	public static String html(NpcTemplate template, boolean english)
	{
		final int displayId = template.getDisplayId();
		if (english || template.isUsingServerSideName() || (displayId <= 0) || (displayId > 65535))
		{
			return template.getName();
		}
		return "&@" + displayId + ";";
	}

	/** На доске языком имени уже заведовал клиент. В русской версии учитываем также копии NPC в наших модах. */
	public static String board(int npcId)
	{
		if (!"en".equals(L2HubWorldConfig.LANGUAGE))
		{
			final NpcTemplate template = NpcData.getInstance().getTemplate(npcId);
			if (template != null)
			{
				return html(template, false);
			}
		}
		return "&@" + npcId + ";";
	}

	/** Только для текста. Лаунчер хранит эту выписку рядом с данными конкретного сервера, как в Essence. */
	private static final class Local
	{
		static final Properties NAMES = load(Path.of("data/lang/ru/ClientNpcNames.properties"));
	}

	static Properties load(Path path)
	{
		final Properties names = new Properties();
		if (Files.isRegularFile(path))
		{
			try (var reader = Files.newBufferedReader(path))
			{
				names.load(reader);
			}
			catch (IOException | IllegalArgumentException e)
			{
				names.clear();
				Logger.getLogger(PhantomWorldNames.class.getName()).warning(path + ": " + e.getMessage());
			}
		}
		return names;
	}

	/** Одни и те же строки попадают в газету, сообщения и JSON. Разметка из местного файла им не нужна. */
	private static boolean usable(String name)
	{
		return (name != null) && !name.isBlank() && (name.length() <= 128) && name.chars().noneMatch(c -> (c == '<') || (c == '>') || (c == '&') || Character.isISOControl(c));
	}

	/** Вне HTML сначала смотрим перевод шаблона на сервере. При его отсутствии берём имя внешности из местной выписки. */
	public static String text(NpcTemplate template, boolean english)
	{
		if (!english)
		{
			final String[] local = NpcNameLocalisationData.getInstance().getLocalisation("ru", template.getId());
			if ((local != null) && (local.length > 0) && usable(local[0]))
			{
				return local[0].strip();
			}
			if (!template.isUsingServerSideName())
			{
				final String name = Local.NAMES.getProperty("npc." + template.getDisplayId());
				if (usable(name))
				{
					return name.strip();
				}
			}
		}
		return template.getName();
	}

	/** Имена событий в «Мир сейчас» и летописи. Технические ключи календаря и сохранённых дат не меняются. */
	public static String event(String key, boolean english)
	{
		if (english)
		{
			return key;
		}
		return switch (key)
		{
			case "SavingSanta" -> "Спасение Санты";
			case "TheValentineEvent" -> "День святого Валентина";
			case "L2Day" -> "День Lineage II";
			case "GiftOfVitality" -> "Дар Энергии";
			case "WatermelonNinja" -> "Арбузный ниндзя";
			case "HeavyMedal" -> "Охота за медалями";
			case "LoveYourGatekeeper" -> "Любимый хранитель портала";
			case "MasterOfEnchanting" -> "Мастер заточки";
			case "FreyaCelebration" -> "Праздник Фреи";
			default -> key;
		};
	}

	/** Все 37 значений town из mapregion, включая нестандартное написание в исходных XML. */
	public static String region(String town, boolean english)
	{
		if (english || (town == null))
		{
			return town;
		}

		return switch (town)
		{
			case "Aden Castle Town" -> "Город Аден";
			case "Aerial Cleft" -> "Расщелина";
			case "Border of Nightmare" -> "Граница Кошмаров";
			case "Coliseum" -> "Колизей";
			case "Darkelven Town" -> "Деревня Темных Эльфов";
			case "Dimensional Rift" -> "Разлом Между Мирами";
			case "Dion Castle Town" -> "Дион";
			case "Dwarven Town" -> "Деревня Гномов";
			case "Elven Town" -> "Эльфийская Деревня";
			case "Fantasy Island" -> "Остров Грез";
			case "Floran Town" -> "Деревня Флоран";
			case "GM Consultation Service" -> "Приёмная ГМ";
			case "Giran Castle Town" -> "Гиран";
			case "Giran Habor" -> "Гавань Гирана";
			case "Gludin Castle Town" -> "Деревня Глудин";
			case "Gludio Castle Town" -> "Глудио";
			case "Goddard Town" -> "Годдард";
			case "Heine Town" -> "Хейн";
			case "Hunters Village" -> "Деревня Охотников";
			case "Ironcastle Inner Oasis" -> "Внутренний Оазис Стальной Цитадели";
			case "Kamaloka" -> "Камалока";
			case "Neutral Zone" -> "Нейтральная Зона";
			case "Nia Kamaloka" -> "Земли Камалоки";
			case "Orc Town" -> "Деревня Орков";
			case "Oren Castle Town" -> "Орен";
			case "Primeval Island" -> "Первобытный Остров";
			case "Rim Kamaroka" -> "Окрестности Камалоки";
			case "Rune Town" -> "Руна";
			case "Seed of Annihilation" -> "Семя Уничтожения";
			case "Seed of Destruction" -> "Семя Разрушения";
			case "Seed of Infinity" -> "Семя Бессмертия";
			case "Soul Island" -> "Остров Душ";
			case "Southern Wasteland" -> "Южная Пустошь";
			case "Talking Island Town" -> "Деревня Говорящего Острова";
			case "The Royal Family's Catacomb" -> "Королевские Катакомбы";
			case "Town of Schuttgart" -> "Шутгарт";
			case "Union Base Of Kserth" -> "База Альянса Кецеруса";
			default -> town;
		};
	}
}
