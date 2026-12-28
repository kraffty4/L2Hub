// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.data.sql.CrestTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Crest;
import org.l2jmobius.gameserver.entity.clan.enums.CrestType;
import org.l2jmobius.gameserver.network.GameClient;
import org.l2jmobius.gameserver.network.serverpackets.PledgeCrest;

/**
 * L2Hub: свои рисунки на доске Alt+B (docs/BOARD.md, «Рисунки»). Клиент умеет показать картинку, присланную пакетом эмблемы: {@code Crest.crest_<сервер>_<номер>}. Файлы и номера готовит
 * {@code tools/board_art.py}; изменился рисунок — у него новый номер, иначе клиент достанет старый из своего кэша. Рисунок сложен из полос 256×64: крупнее в пакете эмблемы на High Five
 * никто не слал (капча Mobius).
 */
public final class PhantomBoardArt
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBoardArt.class.getName());
	private static final Path FOLDER = Path.of("data/L2HubBoardArt");
	private static final Path INDEX = FOLDER.resolve("index.txt");

	/** Полоса рисунка. */
	record Strip(int id, int width, int height, byte[] data)
	{
	}

	private static final Map<String, List<Strip>> ART = load();
	/** Что послано этому входу в игру. */
	private record Sent(WeakReference<Player> player, Set<String> names)
	{
	}

	/** Ключ — клиент, а не персонаж: герой, оставленный в мире под ИИ, тот же самый, а хозяин вернулся к нему с новым клиентом, где рисунков нет. */
	private static final Map<GameClient, Sent> SENT = new WeakHashMap<>();

	private PhantomBoardArt()
	{
	}

	private static Map<String, List<Strip>> load()
	{
		final Map<String, List<Strip>> art = new HashMap<>();
		try
		{
			for (String line : Files.isRegularFile(INDEX) ? Files.readAllLines(INDEX) : List.<String> of())
			{
				final String[] row = line.split(" ");
				if (!line.startsWith("#") && (row.length >= 4))
				{
					art.computeIfAbsent(row[0], name -> new ArrayList<>()).add(new Strip(Integer.parseInt(row[1]), Integer.parseInt(row[2]), Integer.parseInt(row[3]), Files.readAllBytes(FOLDER.resolve(row[1] + ".dds"))));
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, PhantomBoardArt.class.getSimpleName() + ": " + INDEX + ": " + e, e);
			art.clear();
		}
		LOGGER.info(PhantomBoardArt.class.getSimpleName() + ": " + art.size() + " pictures.");
		return art;
	}

	/**
	 * Показать рисунок: байты уходят один раз за вход в игру, дальше клиент помнит их сам.
	 * @param name имя рисунка из {@code tools/board_art.py}
	 * @return картинка для страницы; пусто — такого рисунка нет
	 */
	static String show(Player player, String name)
	{
		final List<Strip> strips = ART.get(name);
		if (strips == null)
		{
			return "";
		}
		final GameClient client = player.getClient();
		if (client == null)
		{
			return "";
		}
		final boolean first;
		synchronized (SENT)
		{
			Sent sent = SENT.get(client);
			// Тот же клиент после выбора персонажа: помнит ли он картинки, неизвестно, пошлём ещё раз.
			if ((sent == null) || (sent.player().get() != player))
			{
				sent = new Sent(new WeakReference<>(player), new HashSet<>());
				SENT.put(client, sent);
			}
			first = sent.names().add(name);
		}
		if (first)
		{
			for (Strip strip : strips)
			{
				keep(strip);
				player.sendPacket(new PledgeCrest(strip.id(), strip.data()));
			}
		}
		return html(strips, ServerConfig.SERVER_ID);
	}

	/** Одна полоса — просто картинка, несколько — таблица без зазоров. */
	static String html(List<Strip> strips, int server)
	{
		final StringBuilder rows = new StringBuilder();
		for (Strip strip : strips)
		{
			final String image = "<img src=\"Crest.crest_" + server + "_" + strip.id() + "\" width=" + strip.width() + " height=" + strip.height() + ">";
			if (strips.size() == 1)
			{
				return image;
			}
			rows.append("<tr><td width=").append(strip.width()).append(" height=").append(strip.height()).append(">").append(image).append("</td></tr>");
		}
		return "<table width=" + strips.get(0).width() + " border=0 cellpadding=0 cellspacing=0>" + rows + "</table>";
	}

	/**
	 * Клиент может спросить рисунок сам ({@code RequestPledgeCrest}), и сервер ищет его в {@link CrestTable}. Кладём его туда в память, мимо базы: в обработчике ничего врезать не надо.
	 * Счётчик новых эмблем это не двигает: он идёт от номеров базы. Команда GM о перезагрузке эмблем чистит таблицу, поэтому кладём при каждой отправке.
	 */
	@SuppressWarnings("unchecked")
	private static void keep(Strip strip)
	{
		if (CrestTable.getInstance().getCrest(strip.id()) != null)
		{
			return;
		}
		try
		{
			final Field field = CrestTable.class.getDeclaredField("_crests");
			field.setAccessible(true);
			((Map<Integer, Crest>) field.get(CrestTable.getInstance())).put(strip.id(), new Crest(strip.id(), strip.data(), CrestType.PLEDGE));
		}
		catch (ReflectiveOperationException | RuntimeException e)
		{
			LOGGER.warning(PhantomBoardArt.class.getSimpleName() + ": crest " + strip.id() + ": " + e);
		}
	}
}
