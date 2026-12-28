// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import static org.l2jmobius.gameserver.managers.world.X10Text.text;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.managers.phantom.PhantomEventPay;
import org.l2jmobius.gameserver.managers.phantom.PhantomManager;

/**
 * Награда арены выживания и голодных игр: адена и опыт за столько-то обычных мобов своего уровня, с рейтами мира (docs/PHANTOMS.md, 4.235).
 * Начисление сперва ложится в переменную персонажа, затем адена и строка журнала x10 — одной транзакцией. Обрыв на любом шаге даёт одну выплату, а не две и не ноль.
 */
final class X10EventPay
{
	private static final Logger LOGGER = Logger.getLogger(X10EventPay.class.getName());
	private static final String PENDING = "L2HubX10PendingPay";

	private X10EventPay()
	{
	}

	/**
	 * @param mobs сколько обычных мобов стоит участие
	 * @param source причина, своя у каждого ивента: по ней вторая выплата невозможна
	 * @return что сказать игроку
	 */
	static String grant(Player player, double mobs, String source)
	{
		final Float rate = RatesConfig.RATE_DROP_AMOUNT_BY_ID == null ? null : RatesConfig.RATE_DROP_AMOUNT_BY_ID.get(57);
		final int level = player.getLevel();
		final long adena = X10EventPayRules.pay(level, X10EventPayRules.ADENA, mobs, rate != null ? rate : RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER);
		// Пешка растёт своим ходом, опыт за ивент только живым — как на PvP-ивентах.
		final boolean phantom = PhantomManager.getInstance().isPhantom(player);
		final long exp = phantom ? 0 : X10EventPayRules.pay(level, X10EventPayRules.EXP, mobs, RatesConfig.RATE_XP);
		final long sp = phantom ? 0 : X10EventPayRules.pay(level, X10EventPayRules.SP, mobs, RatesConfig.RATE_SP);
		if ((adena <= 0) && (exp <= 0))
		{
			return text("Награды нет.", "No reward.");
		}
		player.getVariables().set(PENDING, player.getVariables().getString(PENDING, "") + source + "," + adena + "," + exp + "," + sp + "|");
		player.getVariables().saveNow();
		retry(player);
		return text("Награда: ", "Reward: ") + adena + text(" адены", " adena") + (exp > 0 ? text(" и ", " and ") + exp + text(" опыта", " experience") : "") + ".";
	}

	/** Выдать отложенное: игрок вошёл, касса ожила или в сумке появилось место. */
	static void retry(Player player)
	{
		final String pending = player.getVariables().getString(PENDING, "");
		if (pending.isEmpty() || !player.isOnline())
		{
			return;
		}
		final StringBuilder left = new StringBuilder();
		for (String entry : pending.split("\\|"))
		{
			boolean done = true;
			try
			{
				final String[] fields = entry.split(",");
				done = (fields.length != 4) || settle(player, fields[0], Long.parseLong(fields[1]), Long.parseLong(fields[2]), Long.parseLong(fields[3]));
			}
			catch (NumberFormatException e)
			{
				LOGGER.warning("X10EventPay: bad entry for " + player.getObjectId() + ": " + entry);
			}
			catch (RuntimeException | SQLException e)
			{
				done = false;
				LOGGER.log(Level.WARNING, "X10EventPay: deferred for " + player.getObjectId(), e);
			}
			if (!done)
			{
				left.append(entry).append('|');
			}
		}
		if (left.length() == pending.length())
		{
			return;
		}
		if (left.length() == 0)
		{
			player.getVariables().remove(PENDING);
		}
		else
		{
			player.getVariables().set(PENDING, left.toString());
		}
		player.getVariables().storeMe();
		X10Contracts.refreshDailyCount(player);
	}

	/** @return выдано сейчас или раньше */
	private static boolean settle(Player player, String source, long adena, long exp, long sp) throws SQLException
	{
		final int id = player.getObjectId();
		if (!paid(id, source))
		{
			if ((adena > 0) && PhantomEventPay.ready(player))
			{
				if (!PhantomEventPay.adena(player, adena, con -> record(con, id, source)))
				{
					return false;
				}
			}
			else
			{
				// Без кассы сначала пишется журнал. Не помечаем долг, пока сумма не помещается целиком.
				synchronized (player)
				{
					if ((adena > 0) && (adena > (PlayerConfig.MAX_ADENA - player.getAdena())))
					{
						return false;
					}
					// Обрыв между записью и выдачей всё ещё возможен на запасном пути.
					if (X10Economy.change(id, 0, 0, source, false) != 1)
					{
						return false;
					}
					if (adena > 0)
					{
						player.addAdena(ItemProcessType.REWARD, adena, player, true);
					}
				}
			}
		}
		// Опыт отмечен отдельно: ответ о выплате мог потеряться, тогда адена уже есть, а опыта ещё нет.
		if ((exp > 0) || (sp > 0))
		{
			final int once = X10Economy.change(id, 0, 0, source + ":exp", false);
			// Ответ потерялся: строка есть — записала её эта попытка, а опыта ещё никто не давал. База молчит — исключение, повторим.
			final boolean mine = (once == 1) || ((once < 0) && paid(id, source + ":exp"));
			if (!mine && (once < 0))
			{
				return false;
			}
			if (mine)
			{
				player.addExpAndSp(exp, sp);
			}
		}
		return true;
	}

	private static boolean paid(int id, String source) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement st = con.prepareStatement("SELECT 1 FROM l2hub_x10_ledger WHERE char_id=? AND source=?"))
		{
			st.setInt(1, id);
			st.setString(2, source);
			try (ResultSet rs = st.executeQuery())
			{
				return rs.next();
			}
		}
	}

	/** Повтор той же причины нарушит первичный ключ и отменит всю транзакцию вместе с аденой. */
	private static void record(Connection con, int id, String source) throws SQLException
	{
		try (PreparedStatement st = con.prepareStatement("INSERT INTO l2hub_x10_wallet(char_id) VALUES(?) ON DUPLICATE KEY UPDATE char_id=VALUES(char_id)"))
		{
			st.setInt(1, id);
			st.executeUpdate();
		}
		try (PreparedStatement st = con.prepareStatement("INSERT INTO l2hub_x10_ledger(char_id,source,coins,style) VALUES(?,?,0,0)"))
		{
			st.setInt(1, id);
			st.setString(2, source);
			st.executeUpdate();
		}
	}
}
