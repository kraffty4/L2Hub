// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.zip.CRC32;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.GeoEngineConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomTroubleModel.Kind;

/**
 * L2Hub: свод бед охотников по местам (docs/PHANTOMS.md, «Проблемы пешек»; ключ {@code HunterTroubleLog}): где застряли, застыли, не нашли дорогу ногами и часто гибнут.
 * Лежит в {@code log/L2HubPawnTrouble.json} и копится за всё время мира на одном наборе геодаты. Здесь только места, мобы и счётчики: ни имён, ни разговоров, ни слова о живых игроках.
 * К автору L2Hub уходит с отзывом, только если пользователь согласился в окне лаунчера (l2hub/report.py).
 */
final class PhantomTrouble
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTrouble.class.getName());
	private static final Path FILE = Path.of("./log/L2HubPawnTrouble.json");
	/** Свод пишется не чаще раза в пять минут и только когда менялся. */
	private static final long SAVE_GAP = 300000;

	private final PhantomTroubleModel _book = new PhantomTroubleModel();
	private final AtomicBoolean _saving = new AtomicBoolean();
	private long _nextSave;
	private boolean _loaded;

	private PhantomTrouble()
	{
	}

	private static boolean on()
	{
		return PhantomHuntersConfig.HUNTER_TROUBLE_LOG;
	}

	/** Застрял по дороге на спот или назад на него. */
	static void stuck(Player player, Location to, String spot)
	{
		note(Kind.STUCK, player, to, spot, player.getTarget());
	}

	/** Ногами до спота не дойти. */
	static void noWay(Player player, Location to, String spot)
	{
		note(Kind.NO_WAY, player, to, spot, null);
	}

	/** Стоит на месте, хотя идёт или держит моба в цели. */
	static void froze(Player player, String spot, WorldObject target, PhantomTroubleModel.Freeze freeze)
	{
		note(Kind.FROZE, player, null, spot, target, freeze);
	}

	/** Погиб на своём споте от мобов. */
	static void died(Player player, String spot)
	{
		note(Kind.DIED, player, null, spot, null);
	}

	private static void note(Kind kind, Player player, Location to, String spot, WorldObject target)
	{
		note(kind, player, to, spot, target, null);
	}

	private static void note(Kind kind, Player player, Location to, String spot, WorldObject target, PhantomTroubleModel.Freeze freeze)
	{
		if (!on() || (player.getInstanceId() != 0))
		{
			return;
		}
		// Моб — номером NPC; игрок в цели остаётся безымянным.
		final int mob = (target instanceof Creature creature) && !creature.isPlayable() ? creature.getId() : 0;
		final PhantomTrouble trouble = getInstance();
		synchronized (trouble._book)
		{
			trouble._book.add(kind, player.getObjectId(), player.getLevel(), player.getX(), player.getY(), player.getZ(), to == null ? null : new int[]
			{
				to.getX(),
				to.getY(),
				to.getZ()
			}, spot, mob, player.isInCombat(), System.currentTimeMillis(), freeze);
		}
	}

	/** Из {@code PhantomHunterManager.control}, раз в 10 с. */
	void control(long now)
	{
		if (!on() || (now < _nextSave) || !_saving.compareAndSet(false, true))
		{
			return;
		}
		_nextSave = now + SAVE_GAP;
		ThreadPool.execute(() ->
		{
			try
			{
				load(now);
				final String text;
				synchronized (_book)
				{
					text = _book.changed() ? _book.toJson() : null;
				}
				if (text != null)
				{
					final Path next = FILE.resolveSibling(FILE.getFileName() + ".new");
					Files.writeString(next, text, StandardCharsets.UTF_8);
					Files.move(next, FILE, StandardCopyOption.REPLACE_EXISTING);
				}
			}
			catch (IOException e)
			{
				LOGGER.warning("PhantomTrouble: " + FILE + " is not written: " + e);
			}
			finally
			{
				_saving.set(false);
			}
		});
	}

	/** Прежний свод продолжается, пока геодата та же: после её замены старые места уже ничего не говорят. */
	private void load(long now)
	{
		if (_loaded)
		{
			return;
		}
		_loaded = true;
		final String geodata = geodata();
		String old = null;
		try
		{
			old = Files.isRegularFile(FILE) ? Files.readString(FILE, StandardCharsets.UTF_8) : null;
		}
		catch (IOException e)
		{
			LOGGER.warning("PhantomTrouble: " + FILE + " is not read: " + e);
		}
		synchronized (_book)
		{
			_book.load(old, geodata, now);
			LOGGER.info("PhantomTrouble: " + _book.size() + " places on record, geodata " + geodata + ".");
		}
	}

	/** Метка набора: имена и размеры файлов. Читается только список папки. */
	private static String geodata()
	{
		final TreeMap<String, Long> files = new TreeMap<>();
		try (DirectoryStream<Path> folder = Files.newDirectoryStream(GeoEngineConfig.GEODATA_PATH, "*.l2j"))
		{
			for (Path file : folder)
			{
				files.put(file.getFileName().toString(), Files.size(file));
			}
		}
		catch (IOException e)
		{
			return "none";
		}
		final CRC32 crc = new CRC32();
		crc.update(files.toString().getBytes(StandardCharsets.UTF_8));
		return files.isEmpty() ? "none" : files.size() + "-" + Long.toHexString(crc.getValue());
	}

	/** TROUBLE ({@code HuntersSelfTest}, для разработки): свод за это время и самые частые места — в журнал, файл пишется сразу. */
	void selfTest()
	{
		_nextSave = 0;
		control(System.currentTimeMillis());
		ThreadPool.schedule(() ->
		{
			final List<String> top;
			final int size;
			synchronized (_book)
			{
				top = _book.top(8);
				size = _book.size();
			}
			for (String line : top)
			{
				LOGGER.info("PhantomTrouble: SelfTest TROUBLE: " + line);
			}
			LOGGER.info("PhantomTrouble: SelfTest TROUBLE: done, " + ((size > 0) && Files.isRegularFile(FILE) ? "OK" : "WRONG") + ": " + size + " places, file " + Files.isRegularFile(FILE) + ".");
		}, 5000);
	}

	static PhantomTrouble getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		static final PhantomTrouble INSTANCE = new PhantomTrouble();
	}
}
