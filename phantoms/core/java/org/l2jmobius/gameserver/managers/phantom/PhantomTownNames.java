// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.xml.FakePlayerData;
import org.l2jmobius.gameserver.entity.actor.Npc;

/**
 * Имена городских фейков в английском мире (data/L2HubTownNames.xml): «Kolyan» → «Colin». В High Five вызывают NpcData и скрипт L2HubTownFakes. Характер под новым именем
 * мозги берут из того же файла (launcher/l2hub/population.py). В русском мире и без файла имена прежние.
 */
public final class PhantomTownNames
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTownNames.class.getName());
	private static final File FILE = new File("data/L2HubTownNames.xml");
	private static final Map<String, String> NAMES = "en".equals(L2HubWorldConfig.LANGUAGE) ? load(FILE) : Map.of();

	private PhantomTownNames()
	{
	}

	static Map<String, String> load(File file)
	{
		final Map<String, String> names = new HashMap<>();
		if (!file.isFile())
		{
			return names;
		}
		try
		{
			final NodeList nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("fake");
			for (int i = 0; i < nodes.getLength(); i++)
			{
				final Element element = (Element) nodes.item(i);
				if (!element.getAttribute("en").isBlank())
				{
					names.put(element.getAttribute("name"), element.getAttribute("en"));
				}
			}
		}
		catch (Exception e)
		{
			LOGGER.warning("PhantomTownNames: " + file + ": " + e.getMessage());
			names.clear();
		}
		return names;
	}

	/** Имя фейка в этом мире. Занятое живым персонажем не берём: фейк остаётся под прежним. Взятое занимаем сразу: ночной житель выйдет только вечером, а создать персонажа с его именем можно и днём. */
	public static String of(String name)
	{
		final String english = NAMES.get(name);
		if ((english == null) || (CharInfoTable.getInstance().getIdByName(english) > 0))
		{
			return name;
		}
		FakePlayerData.getInstance().addFakePlayerName(english.toLowerCase(), english);
		return english;
	}

	/** Даёт вышедшему в мир фейку имя из {@link #of}: над головой, для шёпота и обращения по имени в чате. */
	public static void rename(Npc npc, String name)
	{
		if ((npc == null) || name.equals(npc.getName()))
		{
			return;
		}
		final FakePlayerData data = FakePlayerData.getInstance();
		final String lowercase = name.toLowerCase();
		data.addFakePlayerId(name, npc.getId());
		data.addFakePlayerName(lowercase, name);
		if (data.isTalkable(npc.getName()))
		{
			data.addTalkableFakePlayerName(lowercase);
		}
		npc.setName(name);
		npc.broadcastInfo();
	}
}
