// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * L2Hub: набор населения — другие имена и прозвища пешек поверх таблицы {@code data/L2HubPhantoms.xml}.
 * <p>
 * Таблицу пишет {@code tools/fake_players.py}, и имя в ней — постоянный ключ пешки. Набор (docs/POPULATION.md) даёт ключу другое имя:
 * лаунчер перед стартом гейма кладёт {@code data/L2HubPopulation.xml} и в базе переименовывает уже существующих персонажей пешек
 * (launcher/l2hub/population.py), поэтому уровни, вещи, кланы и отношения остаются при пешке. Сервер только читает файл:
 * нет файла — таблица как есть. Напарникам имя из набора достаётся только до первого призыва и пока игрок не назвал их сам (решает лаунчер,
 * строки {@code companion}); дальше их имена ведёт {@link PersonalCompanionNames}.
 * <p>
 * Тело ({@code like}, {@code female}, {@code startLevel}) лаунчер пишет только тем, кого в мире ещё не было, и повторяет, пока персонаж жив:
 * класс таблицы и класс персонажа не расходятся. {@code like} берёт у другой пешки таблицы класс, роль, вещи по грейдам и дом.
 * <p>
 * Строка набора, которая сломала бы таблицу (кривое имя, занятое имя, повтор), пропускается с предупреждением: пешка остаётся
 * под своим ключом, остальной набор действует.
 */
public final class PhantomPopulation
{
	private static final Logger LOGGER = Logger.getLogger(PhantomPopulation.class.getName());
	static final String FILE = "data/L2HubPopulation.xml";
	private static volatile String _pack = "";
	private static volatile int _renamed;

	private PhantomPopulation()
	{
	}

	/** Имя, прозвища и тело пешки из набора; пустая строка — как в таблице. */
	record Entry(String name, String aliases, String like, String female, String startLevel, String gear)
	{
		Entry(String name, String aliases, String like, String female, String startLevel)
		{
			this(name, aliases, like, female, startLevel, "");
		}

		Entry(String name, String aliases)
		{
			this(name, aliases, "", "", "");
		}
	}

	/**
	 * @return имя действующего набора или пустая строка
	 */
	public static String pack()
	{
		return _pack;
	}

	/**
	 * @return сколько пешек получили имя из набора
	 */
	public static int renamed()
	{
		return _renamed;
	}

	static boolean validName(String name)
	{
		return (name != null) && name.matches("[A-Za-z][A-Za-z0-9]{2,15}");
	}

	/**
	 * Имена набора — в документ таблицы, до разбора шаблонов.
	 * @param document разобранный {@code L2HubPhantoms.xml}
	 */
	static synchronized void prepare(Document document)
	{
		_pack = "";
		_renamed = 0;
		final File file = new File(FILE);
		if (!file.isFile())
		{
			return;
		}

		final Map<String, Entry> entries = new HashMap<>();
		final Map<String, Entry> companions = new HashMap<>();
		final String pack;
		try
		{
			final Document overlay = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
			pack = overlay.getDocumentElement().getAttribute("pack");
			final NodeList rows = overlay.getDocumentElement().getElementsByTagName("pawn");
			for (int i = 0; i < rows.getLength(); i++)
			{
				final Element row = (Element) rows.item(i);
				entries.putIfAbsent(row.getAttribute("key"), new Entry(row.getAttribute("name").strip(), row.getAttribute("aliases").strip(), row.getAttribute("like").strip(), row.getAttribute("female").strip(), row.getAttribute("startLevel").strip(), row.getAttribute("gear").strip()));
			}
			final NodeList mates = overlay.getDocumentElement().getElementsByTagName("companion");
			for (int i = 0; i < mates.getLength(); i++)
			{
				final Element row = (Element) mates.item(i);
				companions.putIfAbsent(row.getAttribute("profile").strip(), new Entry(row.getAttribute("name").strip(), row.getAttribute("aliases").strip()));
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "PhantomPopulation: " + FILE + " is unreadable, the roster keeps its own names.", e);
			return;
		}

		applyCompanions(document, companions);
		final int bodies = applyBodies(document, entries); // до имён: like — ключ таблицы
		_renamed = apply(document, entries);
		_pack = pack;
		LOGGER.info("PhantomPopulation: pack " + (pack.isEmpty() ? "?" : pack) + ", renamed " + _renamed + " of " + entries.size() + " pawns" + (bodies > 0 ? ", own bodies " + bodies : "") + ".");
	}

	/**
	 * Напарники с ключом {@code profile}: имя набора вместо исходного, а исходное — в прежние ({@code legacyNames}), чтобы персонаж под ним нашёлся.
	 * Своё имя из PersonalCompanionNames.ini главнее: его ставит {@link PersonalCompanionNames} следом.
	 * @param companions ключ профиля → имя и прозвища
	 * @return сколько узлов переименовано
	 */
	static int applyCompanions(Document document, Map<String, Entry> companions)
	{
		final NodeList nodes = document.getElementsByTagName("phantom");
		final Set<String> taken = new HashSet<>();
		for (int i = 0; i < nodes.getLength(); i++)
		{
			taken.add(((Element) nodes.item(i)).getAttribute("name").toLowerCase(Locale.ROOT));
		}
		int renamed = 0;
		for (int i = 0; i < nodes.getLength(); i++)
		{
			final Element node = (Element) nodes.item(i);
			final String key = node.getAttribute("name");
			final Entry entry = node.getAttribute("profile").isEmpty() ? null : companions.get(node.getAttribute("profile"));
			if ((entry == null) || entry.name().equals(key))
			{
				continue;
			}
			if (!validName(entry.name()) || !taken.add(entry.name().toLowerCase(Locale.ROOT)))
			{
				LOGGER.warning("PhantomPopulation: companion " + key + ": name \"" + entry.name() + "\" is not valid or already taken, skipped.");
				continue;
			}
			node.setAttribute("name", entry.name());
			node.setAttribute("legacyNames", node.getAttribute("legacyNames").isBlank() ? key : node.getAttribute("legacyNames") + ";" + key);
			if (!entry.aliases().isEmpty())
			{
				node.setAttribute("aliases", node.getAttribute("aliases").isBlank() ? entry.aliases() : node.getAttribute("aliases") + ";" + entry.aliases());
			}
			renamed++;
		}
		return renamed;
	}

	private static final String[] BODY =
	{
		"role",
		"female",
		"face",
		"hairStyle",
		"hairColor",
		"classes",
		"x",
		"y",
		"z"
	};

	/**
	 * Тела набора — в узлы таблицы. Доноры снимаются заранее: пешка, с которой берут, сама может получить чужое тело.
	 * @param document таблица пешек, имена ещё исходные
	 * @param entries ключ пешки → строка набора
	 * @return сколько узлов изменено
	 */
	static int applyBodies(Document document, Map<String, Entry> entries)
	{
		final NodeList nodes = document.getElementsByTagName("phantom");
		final Map<String, Element> hunters = new HashMap<>();
		final Map<String, Element> donors = new HashMap<>();
		for (int i = 0; i < nodes.getLength(); i++)
		{
			final Element node = (Element) nodes.item(i);
			if ("hunter".equals(node.getAttribute("kind")) && node.getAttribute("profile").isEmpty())
			{
				hunters.put(node.getAttribute("name"), node);
			}
		}
		for (Entry entry : entries.values())
		{
			for (String target : entry.gear().split(";"))
			{
				final String[] pair = target.split(":", 2);
				if ((pair.length == 2) && hunters.containsKey(pair[1]))
				{
					donors.computeIfAbsent(pair[1], key -> (Element) hunters.get(key).cloneNode(true));
				}
			}
			if (hunters.containsKey(entry.like()))
			{
				donors.computeIfAbsent(entry.like(), key -> (Element) hunters.get(key).cloneNode(true));
			}
		}

		int changed = 0;
		for (Map.Entry<String, Entry> row : entries.entrySet())
		{
			final Element node = hunters.get(row.getKey());
			final Entry entry = row.getValue();
			if ((node == null) || (entry.like().isEmpty() && entry.female().isEmpty() && entry.startLevel().isEmpty() && entry.gear().isEmpty()))
			{
				continue;
			}
			if (!entry.like().isEmpty())
			{
				final Element donor = donors.get(entry.like());
				if (donor == null)
				{
					LOGGER.warning("PhantomPopulation: " + row.getKey() + ": no hunter " + entry.like() + " in the roster, the body stays as is.");
					continue;
				}
				for (String attribute : BODY)
				{
					node.setAttribute(attribute, donor.getAttribute(attribute));
				}
				while (node.getFirstChild() != null)
				{
					node.removeChild(node.getFirstChild());
				}
				final NodeList children = donor.getChildNodes();
				for (int i = 0; i < children.getLength(); i++)
				{
					node.appendChild(children.item(i).cloneNode(true));
				}
			}
			if (!entry.gear().isEmpty())
			{
				applyGear(node, entry.gear(), donors);
			}
			if (!entry.female().isEmpty() && !entry.female().equals(node.getAttribute("female")))
			{
				node.setAttribute("female", entry.female());
				// У мужчин причёсок меньше: 0–4 против 0–6.
				node.setAttribute("hairStyle", String.valueOf(Integer.parseInt(node.getAttribute("hairStyle")) % 5));
			}
			if (!entry.startLevel().isEmpty())
			{
				node.setAttribute("startLevel", entry.startLevel());
			}
			changed++;
		}
		return changed;
	}

	/** Подменяем целиком одну цель покупки. Остальные грейды и личные вещи не трогаем. */
	private static void applyGear(Element node, String goals, Map<String, Element> donors)
	{
		for (String target : goals.split(";"))
		{
			final String[] pair = target.split(":", 2);
			final Element donor = pair.length == 2 ? donors.get(pair[1]) : null;
			if ((donor == null) || !node.getAttribute("classes").equals(donor.getAttribute("classes")))
			{
				continue;
			}
			final Element source = gear(donor, pair[0]);
			final Element old = gear(node, pair[0]);
			if ((old != null) && (source != null) && old.getAttribute("minLevel").equals(source.getAttribute("minLevel")))
			{
				node.replaceChild(source.cloneNode(true), old);
			}
		}
	}

	private static Element gear(Element owner, String grade)
	{
		final NodeList list = owner.getElementsByTagName("gear");
		for (int i = 0; i < list.getLength(); i++)
		{
			final Element item = (Element) list.item(i);
			if ((item.getParentNode() == owner) && grade.equals(item.getAttribute("grade")))
			{
				return item;
			}
		}
		return null;
	}

	/**
	 * @param document таблица пешек
	 * @param entries ключ пешки → имя и прозвища
	 * @return сколько узлов переименовано
	 */
	static int apply(Document document, Map<String, Entry> entries)
	{
		// Занятые имена: все ключи таблицы (чужой ключ занят, даже если ту пешку набор переименует) и имена, уже выданные набором.
		final NodeList nodes = document.getElementsByTagName("phantom");
		final Set<String> taken = new HashSet<>();
		for (int i = 0; i < nodes.getLength(); i++)
		{
			taken.add(((Element) nodes.item(i)).getAttribute("name").toLowerCase(Locale.ROOT));
		}

		int renamed = 0;
		for (int i = 0; i < nodes.getLength(); i++)
		{
			final Element node = (Element) nodes.item(i);
			final String key = node.getAttribute("name");
			final Entry entry = entries.get(key);
			if ((entry == null) || !"hunter".equals(node.getAttribute("kind")) || !node.getAttribute("profile").isEmpty())
			{
				continue;
			}

			final String name = entry.name();
			if (name.equals(key))
			{
				// Имя прежнее, прозвища — из набора.
				if (!entry.aliases().isEmpty())
				{
					node.setAttribute("aliases", entry.aliases());
				}
				continue;
			}
			if (!validName(name))
			{
				LOGGER.warning("PhantomPopulation: " + key + ": name \"" + name + "\" is not 3-16 Latin letters and digits, skipped.");
				continue;
			}
			if (!name.equalsIgnoreCase(key) && !taken.add(name.toLowerCase(Locale.ROOT)))
			{
				LOGGER.warning("PhantomPopulation: " + key + ": name " + name + " is already taken in the roster, skipped.");
				continue;
			}

			node.setAttribute("name", name);
			node.setAttribute("aliases", entry.aliases());
			renamed++;
		}
		return renamed;
	}
}
