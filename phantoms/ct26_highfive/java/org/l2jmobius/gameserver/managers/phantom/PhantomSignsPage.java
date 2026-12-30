// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.config.FeatureConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomSignsBoard.Actions;
import org.l2jmobius.gameserver.managers.phantom.PhantomSignsBoard.Cycle;
import org.l2jmobius.gameserver.managers.phantom.PhantomSignsBoard.Side;
import org.l2jmobius.gameserver.managers.phantom.PhantomSignsBoard.Visitor;
import org.l2jmobius.gameserver.mechanics.sevensigns.SevenSigns;

/** High Five. Снимок при открытии .world signs, без вызова обработчиков жреца. */
public final class PhantomSignsPage
{
	private PhantomSignsPage()
	{
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_SEVEN_SIGNS_REPORT;
	}

	public static String link(boolean english)
	{
		return enabled() ? new PhantomSignsBoard(english).link() : "";
	}

	private static Side side(SevenSigns signs, int side)
	{
		return new Side(signs.getCurrentScore(side), signs.getCurrentFestivalScore(side));
	}

	private static Cycle world(SevenSigns signs)
	{
		final int n = signs.getCurrentCycle();
		final int period = signs.getCurrentPeriod();
		final Side dawn = side(signs, SevenSigns.CABAL_DAWN);
		final Side dusk = side(signs, SevenSigns.CABAL_DUSK);
		return new Cycle(n, period, signs.getMilliToPeriodChange(), dawn, dusk, signs.getCabalHighestScore(),
			signs.getSealOwner(SevenSigns.SEAL_AVARICE), signs.getSealOwner(SevenSigns.SEAL_GNOSIS), signs.getSealOwner(SevenSigns.SEAL_STRIFE));
	}

	/** Сдать все камни у жреца. Как в SignsPriest, сначала красные, затем зелёные и синие. */
	private static long accepted(long room, long blue, long green, long red)
	{
		final long r = Math.min(red, room / SevenSigns.RED_CONTRIB_POINTS);
		room -= r * SevenSigns.RED_CONTRIB_POINTS;
		final long g = Math.min(green, room / SevenSigns.GREEN_CONTRIB_POINTS);
		room -= g * SevenSigns.GREEN_CONTRIB_POINTS;
		return SevenSigns.calcContributionScore(Math.min(blue, room / SevenSigns.BLUE_CONTRIB_POINTS), g, r);
	}

	private static Visitor visitor(SevenSigns signs, Player player)
	{
		final int id = player.getObjectId();
		final int profession = player.getPlayerClass().level();
		final var clan = player.getClan();
		final boolean castle = (clan != null) && (clan.getCastleId() > 0);
		final boolean pays = !castle && (profession >= 2) && FeatureConfig.ALT_GAME_CASTLE_DAWN;
		final int fee = pays ? FeatureConfig.SSQ_JOIN_DAWN_ADENA_FEE : 0;
		final var inventory = player.getInventory();
		final boolean certificate = pays && (inventory.getInventoryItemCount(FeatureConfig.SSQ_MANORS_AGREEMENT_ID, -1) > 0);
		final long blue = inventory.getInventoryItemCount(SevenSigns.SEAL_STONE_BLUE_ID, -1);
		final long green = inventory.getInventoryItemCount(SevenSigns.SEAL_STONE_GREEN_ID, -1);
		final long red = inventory.getInventoryItemCount(SevenSigns.SEAL_STONE_RED_ID, -1);
		final int contribution = signs.getPlayerContribScore(id);
		final int limit = FeatureConfig.ALT_MAXIMUM_PLAYER_CONTRIB;
		final long room = Math.max(0L, (long) limit - contribution);
		// Только getPlayerAdenaCollect. Получение награды у жреца очищает поля даже при removeReward == false.
		return new Visitor(signs.getPlayerCabal(id), signs.getPlayerSeal(id), contribution, limit, signs.getPlayerAdenaCollect(id),
			blue + green + red, accepted(room, blue, green, red), room >= SevenSigns.BLUE_CONTRIB_POINTS,
			profession > 0, castle && FeatureConfig.ALT_GAME_CASTLE_DUSK, fee, certificate);
	}

	public static String html(Player player, boolean english)
	{
		if (!enabled() || (player == null))
		{
			return "";
		}
		final SevenSigns signs = SevenSigns.getInstance();
		final PhantomSignsBoard page = new PhantomSignsBoard(english);
		final Cycle c = world(signs);
		final Visitor hero = visitor(signs, player);
		final Actions actions = PhantomHuntersConfig.HUNTER_SEVEN_SIGNS ? PhantomSevenSigns.getInstance().actions(c.number()) : null;
		// В коротком окне пересчёта не смешиваем разные недели или счёт до и после перехода.
		if ((c.number() != signs.getCurrentCycle()) || (c.period() != signs.getCurrentPeriod()) ||
			!c.dawn().equals(side(signs, SevenSigns.CABAL_DAWN)) || !c.dusk().equals(side(signs, SevenSigns.CABAL_DUSK)))
		{
			return page.html(null, null, null);
		}
		return page.html(c, hero, actions);
	}
}
