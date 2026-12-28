// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.Comparator;
import java.util.List;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;

/**
 * L2Hub: горожане по возрасту мира (docs/PHANTOMS.md, раздел 4.247). Городские фейки прописаны раз и навсегда: уровень, доспехи и вывеска у них как на старом сервере. В новом
 * мире, где все первого уровня, в деревне сидел чародей 63-го и продавал оружие A. Теперь горожанин выходит в город, когда до его уровня и до грейда его вывески доросли сами жители.
 * <p>
 * Мерка — десяток сильнейших вместе: одиночка, ушедший далеко вперёд, лавок не откроет. Она только растёт и хранится в мире: ночью, когда сильнейшие спят, горожане не пропадают, а
 * после перезапуска не ждут, пока все войдут. Старый мир и мир со старожилами дорос сразу, и там всё по-прежнему.
 */
public final class PhantomTownStage
{
	private static final Logger LOGGER = Logger.getLogger(PhantomTownStage.class.getName());

	private static final String VARIABLE = "L2HubTownStage";
	private static final int TOP = 10;
	private static final long LOOK = 60000;
	/** Столько после старта ждём охотников. Никого — мир без них, сравнивать не с чем: горожане выходят все. */
	private static final long ALONE = 600000;
	/** Грейд с вывески: «WTS cheap A weapons», «WTS EWA EAA», «Craft BSS C». */
	private static final Pattern GRADE = Pattern.compile("\\b(?:E[WA])?(S8[04]|[SABCD])\\b");

	private static final long STARTED = System.currentTimeMillis();
	private static int _level = -1;
	private static long _lookAt;

	private PhantomTownStage()
	{
	}

	/**
	 * @param npcId шаблон горожанина
	 * @return мир дорос и до его уровня, и до товара на его вывеске
	 */
	public static boolean ripe(int npcId)
	{
		final NpcTemplate template = NpcData.getInstance().getTemplate(npcId);
		if (template == null)
		{
			return true;
		}
		final String sign = template.isFakePlayer() ? template.getFakePlayerInfo().getPrivateStoreMessage() : "";
		return grown(Math.max(template.getLevel(), trade(sign)), level(), System.currentTimeMillis() - STARTED);
	}

	/**
	 * @param need нужный уровень
	 * @param level уровень мира; 0 — охотников ещё не видели
	 * @param uptime сколько работает сервер, мс
	 */
	static boolean grown(int need, int level, long uptime)
	{
		return level <= 0 ? uptime >= ALONE : need <= level;
	}

	/** С какого уровня носят то, чем торгуют под этой вывеской; без грейда — 0. */
	static int trade(String sign)
	{
		int need = 0;
		if (sign != null)
		{
			for (Matcher grade = GRADE.matcher(sign); grade.find();)
			{
				need = Math.max(need, switch (grade.group(1))
				{
					case "D" -> 20;
					case "C" -> 40;
					case "B" -> 52;
					case "A" -> 61;
					case "S" -> 76;
					case "S80" -> 80;
					default -> 84;
				});
			}
		}
		return need;
	}

	/**
	 * Средний уровень десятка сильнейших.
	 * @param all сколько охотников в мире должно быть
	 * @return 0, пока вошли не все из десятка: после перезапуска первым входит кто попало, и мерка, которая только растёт, записала бы мир его уровнем
	 */
	static int top(List<Integer> levels, int all)
	{
		if (levels.isEmpty() || (levels.size() < Math.min(TOP, all)))
		{
			return 0;
		}
		return (int) levels.stream().sorted(Comparator.reverseOrder()).limit(TOP).mapToInt(Integer::intValue).average().orElse(0);
	}

	/** Сколько охотников населяют мир: все из таблицы или предел HuntersMax. */
	private static int all()
	{
		final int all = PhantomData.getInstance().getHunters().size();
		return PhantomHuntersConfig.HUNTERS_MAX > 0 ? Math.min(all, PhantomHuntersConfig.HUNTERS_MAX) : all;
	}

	private static synchronized int level()
	{
		if (_level < 0)
		{
			_level = Math.max(0, GlobalVariablesManager.getInstance().getInt(VARIABLE, 0));
		}
		final long now = System.currentTimeMillis();
		if (now >= _lookAt)
		{
			_lookAt = now + LOOK;
			final int top = top(World.getPlayers().stream().filter(PhantomRelations::isHunter).map(Player::getLevel).map(Number::intValue).toList(), all());
			if (top > _level)
			{
				_level = top;
				GlobalVariablesManager.getInstance().set(VARIABLE, top);
				ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE));
				LOGGER.info(PhantomTownStage.class.getSimpleName() + ": the world is level " + top + ", townspeople up to it are in the towns.");
			}
		}
		return _level;
	}
}
