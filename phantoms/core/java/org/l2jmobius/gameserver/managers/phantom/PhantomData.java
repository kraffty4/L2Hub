// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.w3c.dom.Document;

import org.l2jmobius.commons.util.IXmlReader;
import org.l2jmobius.gameserver.data.xml.PlayerTemplateData;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.util.StatSet;

/**
 * L2Hub: напарники-фантомы из data/L2HubPhantoms.xml (пишет tools/fake_players.py).
 */
public class PhantomData implements IXmlReader
{
	private static final Logger LOGGER = Logger.getLogger(PhantomData.class.getName());

	private volatile Map<String, PhantomTemplate> _templates = Collections.emptyMap();
	private Map<String, PhantomTemplate> _loading;
	/** Танатос в мире с историей ({@link PhantomOutcast}): в списке под его именем бывает и охотник. */
	private volatile PhantomTemplate _reaper;
	/** Твинки вторым окном ({@link PhantomSecondWindow}): находятся только по имени, в списки и подсчёты не идут. */
	private final Map<String, PhantomTemplate> _windows = new java.util.concurrent.ConcurrentHashMap<>();

	protected PhantomData()
	{
		load();
	}

	@Override
	public synchronized void load()
	{
		_loading = new LinkedHashMap<>();
		parseDatapackFile("data/L2HubPhantoms.xml");
		_templates = Collections.unmodifiableMap(_loading);
		_loading = null;
		PersonalCompanionPool.restore(this); // личная пачка: свои экземпляры помощников, data/L2HubPersonalInstances.properties
		LOGGER.info(getClass().getSimpleName() + ": Loaded " + getCompanions().size() + " phantom companions and " + getHunters().size() + " hunters.");
	}

	@Override
	public void parseDocument(Document document, File file)
	{
		ProfessionCompanionCatalog.appendTemplates(document);
		PersonalCompanionNames.prepare(document); // профили личной пачки (атрибут profile) и их имена из PersonalCompanionNames.ini
		forEach(document, "list", listNode -> forEach(listNode, "phantom", phantomNode ->
		{
			final StatSet set = new StatSet(parseAttributes(phantomNode));
			final String name = set.getString("name");
			try
			{
				final String[] classIds = set.getString("classes").split(",");
				final int[] classes = new int[classIds.length];
				for (int i = 0; i < classIds.length; i++)
				{
					classes[i] = Integer.parseInt(classIds[i].strip());
					if (PlayerTemplateData.getInstance().getTemplate(classes[i]) == null)
					{
						throw new IllegalArgumentException("нет шаблона класса " + classes[i]);
					}
				}

				final List<PhantomTemplate.Gear> gear = new ArrayList<>();
				forEach(phantomNode, "gear", gearNode ->
				{
					final StatSet g = new StatSet(parseAttributes(gearNode));
					final List<PhantomTemplate.Gear.Piece> extras = new ArrayList<>();
					forEach(gearNode, "item", node ->
					{
						final StatSet item = new StatSet(parseAttributes(node));
						extras.add(new PhantomTemplate.Gear.Piece(item.getInt("id"), item.getInt("enchant", 0)));
					});
					final int enchant = g.getInt("enchant", 0);
					gear.add(new PhantomTemplate.Gear(g.getString("grade"), g.getInt("minLevel"), g.getInt("rhand", 0), g.getInt("lhand", 0), g.getInt("head", 0), g.getInt("chest", 0), g.getInt("legs", 0), g.getInt("gloves", 0), g.getInt("feet", 0), g.getInt("shots", 0), g.getInt("neck", 0), g.getInt("ear", 0), g.getInt("ring", 0), g.getInt("shirt", 0), enchant, g.getInt("weaponEnchant", enchant), extras));
				});

				final PhantomTemplate template = new PhantomTemplate(name, PhantomTemplate.Role.valueOf(set.getString("role")), set.getBoolean("female"), (byte) set.getInt("face"), (byte) set.getInt("hairStyle"), (byte) set.getInt("hairColor"), classes, new Location(set.getInt("x"), set.getInt("y"), set.getInt("z")), gear, set.getString("aliases", ""), set.getString("kind", "companion"), set.getFloat("social", 1));
				final String professionRace = set.getString("professionRace", "");
				if (!professionRace.isEmpty())
				{
					template.setProfession(new PhantomTemplate.Profession(set.getString("profile"), professionRace, set.getString("professionGroup"), set.getString("professionRu"), set.getString("professionEn")));
				}
				// Вспыльчивость (патч 0037): «сорян» или «пнх» в ответ на предъяву за моба.
				template.setTemper(set.getFloat("temper", 1));
				// Риск («Разум 2.0», шаг 6): осторожный или рисковый — ошибки по характеру.
				template.setRisk(set.getFloat("risk", 1));
				// Ветеран (раздел 4.52): новый охотник рождается сразу этого уровня.
				template.setStartLevel(set.getInt("startLevel", 0));
				// Запас «следующего поколения» (раздел 4.155): только новичком жизненного цикла.
				template.setReserve(set.getBoolean("reserve", false));
				// Тела Танатоса после смерти (раздел 4.45): тело с классом без шаблона у хроники — мимо, остальные — в силе.
				final List<PhantomTemplate.Body> bodies = new ArrayList<>();
				forEach(phantomNode, "body", bodyNode ->
				{
					final StatSet b = new StatSet(parseAttributes(bodyNode));
					final String[] ids = b.getString("classes").split(",");
					final int[] chain = new int[ids.length];
					for (int i = 0; i < ids.length; i++)
					{
						chain[i] = Integer.parseInt(ids[i].strip());
						if (PlayerTemplateData.getInstance().getTemplate(chain[i]) == null)
						{
							LOGGER.warning(getClass().getSimpleName() + ": " + name + ": skipped body " + b.getString("kit") + " — no class template " + chain[i] + ".");
							return;
						}
					}
					// То же тело ещё раз — комплект для старших уровней (S80, S84): номер тела от этого не меняется.
					final PhantomTemplate.Body same = bodies.stream().filter(body -> body.kit().equals(b.getString("kit"))).findFirst().orElse(null);
					final PhantomTemplate.Body target = same != null ? same : new PhantomTemplate.Body(b.getString("kit"), chain, new ArrayList<>());
					target.sets().add(new PhantomTemplate.Gear("body", b.getInt("minLevel", 1), b.getInt("rhand", 0), b.getInt("lhand", 0), b.getInt("head", 0), b.getInt("chest", 0), b.getInt("legs", 0), b.getInt("gloves", 0), b.getInt("feet", 0), b.getInt("shots", 0), b.getInt("neck", 0), b.getInt("ear", 0), b.getInt("ring", 0), b.getInt("shirt", 0)));
					if (same == null)
					{
						bodies.add(target);
					}
				});
				bodies.forEach(body -> body.sets().sort(Comparator.comparingInt(one -> one.minLevel)));
				template.setBodies(bodies);
				_loading.put(name.toLowerCase(), template);
			}
			catch (Exception e)
			{
				LOGGER.warning(getClass().getSimpleName() + ": Skipped phantom " + name + ": " + e.getMessage());
			}
		}));
	}

	/**
	 * Личная пачка: экземпляр помощника (PersonalCompanionPool) — в общий список шаблонов, после загрузки XML.
	 */
	synchronized void registerPersonal(PhantomTemplate template)
	{
		if (template.isHunter() || template.isReaper())
		{
			throw new IllegalArgumentException("Only personal companions can be registered");
		}
		final String key = template.getName().toLowerCase(java.util.Locale.ROOT);
		if (_templates.containsKey(key))
		{
			throw new IllegalArgumentException("Personal name already registered: " + template.getName());
		}
		final Map<String, PhantomTemplate> next = new LinkedHashMap<>(_templates);
		next.put(key, template);
		_templates = Collections.unmodifiableMap(next);
	}

	/**
	 * @param name имя напарника (без учёта регистра)
	 * @return напарник или {@code null}
	 */
	public PhantomTemplate getTemplate(String name)
	{
		if (name == null)
		{
			return null;
		}
		final String key = name.toLowerCase();
		final PhantomTemplate template = _templates.get(key);
		if (template != null)
		{
			return template;
		}
		final PhantomTemplate guest = PhantomGuests.template(key);
		return guest != null ? guest : _windows.get(key);
	}

	void addWindow(PhantomTemplate template)
	{
		_windows.put(template.getName().toLowerCase(), template);
	}

	/**
	 * @return все фантомы: напарники и охотники
	 */
	public Collection<PhantomTemplate> getTemplates()
	{
		return _templates.values();
	}

	/**
	 * @return напарники (их зовут через .buddy)
	 */
	public List<PhantomTemplate> getCompanions()
	{
		return filter(false);
	}

	/**
	 * @return охотники (живут сами, этап 5)
	 */
	public List<PhantomTemplate> getHunters()
	{
		return filter(true);
	}

	/**
	 * @return Танатос (раздел 4.45) или {@code null}, если его нет в L2HubPhantoms.xml
	 */
	public PhantomTemplate getReaper()
	{
		final PhantomTemplate reaper = _reaper;
		if (reaper != null)
		{
			return reaper;
		}
		for (PhantomTemplate template : _templates.values())
		{
			if (template.isReaper())
			{
				return template;
			}
		}
		return null;
	}

	/**
	 * История {@link PhantomOutcast}: под его именем в списке — тот, кем он стал к этому акту. В {@link #getHunters} он не попадает и ребёнком.
	 */
	synchronized void setReaper(PhantomTemplate reaper, PhantomTemplate shown)
	{
		final Map<String, PhantomTemplate> next = new LinkedHashMap<>(_templates);
		next.put(shown.getName().toLowerCase(), shown);
		_reaper = reaper;
		_templates = Collections.unmodifiableMap(next);
	}

	private List<PhantomTemplate> filter(boolean hunters)
	{
		final List<PhantomTemplate> result = new ArrayList<>();
		for (PhantomTemplate template : _templates.values())
		{
			if ((template.isHunter() == hunters) && !template.isReaper() && ((_reaper == null) || !template.getName().equals(_reaper.getName())) && !ProfessionCompanionCatalog.blueprint(template))
			{
				result.add(template);
			}
		}
		return result;
	}

	public static PhantomData getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomData INSTANCE = new PhantomData();
	}
}
