// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombs.Point;

/** Что открыто у жреца и у входа в High Five. У каждого члена группы свой допуск и свой билет. */
final class PhantomCatacombFare
{
	private static final int DUSK = 1;
	private static final int DAWN = 2;
	private static final int GNOSIS = 2;
	private static final int COMPETITION = 1;
	private static final int SEALS = 3;

	private PhantomCatacombFare()
	{
	}

	record Week(int cycle, int period, int winner, int avarice, int gnosis)
	{
		boolean validation()
		{
			return period == SEALS;
		}

		boolean known()
		{
			return (cycle > 0) && (period >= 0) && (period <= SEALS) && side(winner) && side(avarice) && side(gnosis);
		}

		private static boolean side(int value)
		{
			return (value >= 0) && (value <= DAWN);
		}
	}

	/** Снимок делается заново возле NPC. Открытый вход в настройках малого мира не даёт скидку или право на перелёт. */
	record Visitor(int id, int cabal, int vote)
	{
		private boolean signed()
		{
			return (id > 0) && ((cabal == DAWN) || (cabal == DUSK));
		}

		boolean gate(Week week, String action, boolean open)
		{
			if ((id <= 0) || !week.known() || (!"necro".equals(action) && !"cata".equals(action)))
			{
				return false;
			}
			if (open)
			{
				return true;
			}
			// DungeonGatekeeper при ничьей пропускает записанных с обеих сторон.
			final int owner = "necro".equals(action) ? week.avarice() : week.gnosis();
			return signed() && (!week.validation() || (week.winner() == 0) || ((week.winner() == cabal) && (owner == cabal)));
		}

		private boolean offered(Week week)
		{
			return signed() && week.known() && ((week.period() == COMPETITION) || (week.validation() && (week.winner() == cabal)));
		}
	}

	record Line(int dawn, int dusk, long price, long reduced)
	{
		Line
		{
			if ((dawn <= 0) || (dusk <= 0) || (dawn == dusk) || (reduced <= 0) || (price < reduced))
			{
				throw new IllegalArgumentException("Проверьте список жреца");
			}
		}

		int priest(int side)
		{
			return side == DAWN ? dawn : side == DUSK ? dusk : 0;
		}
	}

	/** Тариф из hg_*.htm или low_*.htm. Скидку нельзя вычислять делением обычной цены. */
	record Ticket(Week week, Visitor visitor, int npc, Point shore, long price)
	{
		String command()
		{
			return "SevenSigns 11 " + shore.x() + " " + shore.y() + " " + shore.z() + " " + price;
		}

		boolean valid(Week now, Visitor rider, int priest, long ancient, Point destination, List<Line> lines)
		{
			return (ancient >= price) && equals(offer(now, rider, priest, destination, lines));
		}
	}

	static Ticket offer(Week week, Visitor visitor, int npc, Point shore, List<Line> lines)
	{
		if (!visitor.offered(week) || (npc <= 0))
		{
			return null;
		}
		for (Line line : lines)
		{
			if (line.priest(visitor.cabal()) == npc)
			{
				final boolean discount = week.validation() && (week.gnosis() == visitor.cabal()) && (visitor.vote() == GNOSIS);
				return new Ticket(week, visitor, npc, shore, discount ? line.reduced() : line.price());
			}
		}
		return null;
	}
}
