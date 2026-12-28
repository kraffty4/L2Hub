// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.managers.phantom.PhantomClanTrialModel.Style;
import org.l2jmobius.gameserver.managers.phantom.PhantomSortieModel.Purpose;

/**
 * Нрав клана пешек (ключ {@code HunterClanTemper}, раздел 4.234): военный, рейдовый, торговый или дружеский. Это тот же стиль, по которому клан испытывает новичков
 * ({@link PhantomClanTrialModel#style}): один на всю жизнь клана. От него зависит, как легко клан объявляет войну, на какую обиду поднимается весь, ходит ли мстить и чем занят.
 * Правил войны Mobius нрав не касается: меняется только то, захочет ли глава воевать.
 */
final class PhantomClanTemper
{
	/** Из-за чего обида или благодарность расходится по клану. */
	enum Cause
	{
		/** Убил или напал. */
		BLOOD,
		/** Послал. */
		WORD,
		/** Помог. */
		HELP
	}

	private PhantomClanTemper()
	{
	}

	static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_CLANS && PhantomHuntersConfig.HUNTER_CLAN_TEMPER;
	}

	/** @return нрав клана пешек; {@code null} — ключ выключен или клан живого: он решает сам */
	static Style of(Clan clan)
	{
		return enabled() && PhantomHunterClans.isHunterClan(clan) ? PhantomClanTrialModel.style(clan.getId()) : null;
	}

	/**
	 * Сколько обид терпит клан до войны.
	 * @param base {@code HunterClanWarGrudge}
	 * @param lost прошлую войну с этим кланом он проиграл
	 */
	static double patience(Style style, int base, boolean lost)
	{
		if (style == null)
		{
			return base;
		}
		return base * switch (style)
		{
			// Проигранная война: военный ждёт реванша, торговый больше не лезет.
			case WAR -> lost ? 0.45 : 0.6;
			case RAID -> lost ? 0.9 : 1;
			case FRIENDS -> lost ? 1.2 : 1.3;
			case TRADE -> lost ? 2.4 : 1.8;
		};
	}

	/** Какую долю обиды или благодарности соклановца помнит весь клан, % (от {@code HunterClanShare}). */
	static double share(Style style, int base, Cause cause)
	{
		if (style == null)
		{
			return base;
		}
		final double part = switch (style)
		{
			case WAR -> cause == Cause.HELP ? 1 : 1.5;
			case RAID -> cause == Cause.WORD ? 0.5 : 1;
			case TRADE -> cause == Cause.HELP ? 1 : cause == Cause.BLOOD ? 0.75 : 0.25;
			case FRIENDS -> cause == Cause.HELP ? 1.5 : cause == Cause.BLOOD ? 1.25 : 0.75;
		};
		return Math.min(100, base * part);
	}

	/**
	 * Шанс собраться на вылазку, %.
	 * @param usual сколько было бы без нрава
	 */
	static int sortie(Style style, Purpose purpose, int usual)
	{
		if (style == null)
		{
			return usual;
		}
		final boolean spot = purpose == Purpose.SPOT;
		return switch (style)
		{
			case WAR -> 100;
			case RAID -> spot ? 30 : 60;
			case FRIENDS -> spot ? 20 : 90;
			case TRADE -> spot ? 10 : 40;
		};
	}

	/** Кто первым записывается на осаду: меньше — раньше. */
	static int siegeRank(Style style)
	{
		return style == null ? 0 : switch (style)
		{
			case WAR -> 0;
			case RAID -> 1;
			case FRIENDS -> 2;
			case TRADE -> 3;
		};
	}

	/** Торговому клану замок ни к чему, если глава о нём не мечтает. */
	static boolean besieges(Style style, boolean dream)
	{
		return dream || (style != Style.TRADE);
	}

	/** Чей глава охотнее собирает на РБ. */
	static int raidRank(Style style)
	{
		return style == Style.RAID ? 0 : 1;
	}

	/** Одним словом — для {@code .clans} и мозгов. */
	static String word(Style style)
	{
		return switch (style)
		{
			case WAR -> "военный";
			case RAID -> "рейдовый";
			case TRADE -> "торговый";
			case FRIENDS -> "дружеский";
		};
	}

	/** Крик о наборе, {@code %s} — клан. */
	static String recruiting(Style style)
	{
		return switch (style)
		{
			case WAR -> "%s набирает бойцов. кто любит пвп — в пм, скучно не будет";
			case RAID -> "%s ищет людей на рб. хил, танк, дд — все нужны, пишите в пм";
			case TRADE -> "%s набирает народ: крафт, рынок, спойл. войны не ищем. в пм";
			case FRIENDS -> "%s: у нас уютно, качаемся вместе, новичкам рады. пишите в пм";
		};
	}
}
