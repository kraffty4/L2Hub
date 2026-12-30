// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

/** Сводка одного цикла для окна «Мир сейчас». Храним только числа, без игроков, инвентарей и списков онлайна. */
final class PhantomSignsBoard
{
	private static final int DUSK = 1;
	private static final int DAWN = 2;
	private static final int COMPETITION = 1;
	private static final int RESULTS = 2;
	private static final int VALIDATION = 3;
	private static final String GOLD = "E4C77F";
	private static final String BLUE = "91C4E6";
	private static final String GREY = "B7B3AB";
	private static final String BUTTON = " width=118 height=24 back=\"L2UI_CT1.Button_DF_Down\" fore=\"L2UI_CT1.Button_DF\">";

	record Side(int points, int festival)
	{
	}

	record Cycle(int number, int period, long left, Side dawn, Side dusk, int winner, int avarice, int gnosis, int strife)
	{
	}

	record Visitor(int side, int seal, int contribution, int limit, int reward, long stones, long accepted, boolean roomForStone, boolean profession, boolean barred, int fee, boolean certificate)
	{
	}

	record Actions(long dawnJoins, long duskJoins, long dawnPoints, long duskPoints)
	{
	}

	/** Действия охотников за текущий запуск. С чтения доски новый цикл не начинается. */
	static final class Ledger
	{
		private int _cycle = -1;
		private long _dawnJoins;
		private long _duskJoins;
		private long _dawnPoints;
		private long _duskPoints;

		synchronized void note(int cycle, int side, long points)
		{
			if ((cycle < _cycle) || ((side != DAWN) && (side != DUSK)) || (points < 0))
			{
				return;
			}
			if (cycle != _cycle)
			{
				_cycle = cycle;
				_dawnJoins = _duskJoins = _dawnPoints = _duskPoints = 0;
			}
			if (side == DAWN)
			{
				_dawnJoins += points == 0 ? 1 : 0;
				_dawnPoints += points;
			}
			else
			{
				_duskJoins += points == 0 ? 1 : 0;
				_duskPoints += points;
			}
		}

		synchronized Actions read(int cycle)
		{
			return cycle == _cycle ? new Actions(_dawnJoins, _duskJoins, _dawnPoints, _duskPoints) : new Actions(0, 0, 0, 0);
		}
	}

	private final boolean _en;

	PhantomSignsBoard(boolean english)
	{
		_en = english;
	}

	private String t(String ru, String en)
	{
		return _en ? en : ru;
	}

	private String side(int value)
	{
		return switch (value)
		{
			case DAWN -> t("Рассвет", "Dawn");
			case DUSK -> t("Закат", "Dusk");
			default -> t("нет", "none");
		};
	}

	private String seal(int value)
	{
		return switch (value)
		{
			case 1 -> t("Алчность", "Avarice");
			case 2 -> t("Гнозис", "Gnosis");
			case 3 -> t("Раздор", "Strife");
			default -> t("нет", "none");
		};
	}

	private static String ink(String color, String text)
	{
		return "<font color=\"" + color + "\">" + text + "</font>";
	}

	private static String button(String title, String suffix)
	{
		return "<button value=\"" + title + "\" action=\"bypass voice .world" + suffix + "\"" + BUTTON;
	}

	String link()
	{
		return "<center>" + button(t("Семь Печатей", "Seven Signs"), " signs") + "</center><br>";
	}

	private String period(int phase)
	{
		return switch (phase)
		{
			case 0 -> t("До начала соревнования", "Competition opens in");
			case COMPETITION -> t("До конца соревнования", "Competition ends in");
			case RESULTS -> t("До действия печатей", "Seal validation starts in");
			case VALIDATION -> t("До конца действия печатей", "Seal validation ends in");
			default -> "";
		};
	}

	private String left(long ms)
	{
		final long min = 1 + ((ms - 1) / 60000);
		return (min >= 1440 ? (min / 1440) + t(" д. ", "d ") : "") +
			(min >= 60 ? ((min / 60) % 24) + t(" ч. ", "h ") : "") + (min % 60) + t(" мин.", "m");
	}

	private String row(String title, String first, String second)
	{
		return "<tr><td fixwidth=116>" + title + "</td><td fixwidth=68 align=right>" + first + "</td><td fixwidth=68 align=right>" + second + "</td></tr>";
	}

	private String scores(Cycle c)
	{
		final Side a = c.dawn();
		final Side b = c.dusk();
		return "<table width=258 cellpadding=2 bgcolor=171B21>" +
			row(t("Очки", "Points"), ink(GOLD, side(DAWN)), ink(BLUE, side(DUSK))) +
			row(t("Камни (из 500)", "Stones (of 500)"), "" + (a.points() - a.festival()), "" + (b.points() - b.festival())) +
			row(t("Фестиваль", "Festival"), "" + a.festival(), "" + b.festival()) +
			row(ink("LEVEL", t("Всего", "Total")), ink(GOLD, "" + a.points()), ink(BLUE, "" + b.points())) +
			"</table><br>";
	}

	private String registration(Visitor v)
	{
		if (!v.profession())
		{
			return t("Получи первую профессию. Потом выбери сторону и печать у жреца в городе.",
				"Complete your first class transfer. Then choose a side and a seal at a priest in town.");
		}
		final StringBuilder line = new StringBuilder(t("Выбери печать у жреца в городе.", "Choose a seal at a priest in town."));
		line.append("<br1>").append(ink(GOLD, side(DAWN))).append(" — ");
		if (!v.certificate() && (v.fee() <= 0))
		{
			line.append(t("бесплатно.", "free."));
		}
		else if (v.certificate())
		{
			line.append(t("у тебя есть сертификат. Жрец заберёт его вместо адены.", "you have a certificate. The priest will take it instead of adena."));
		}
		else
		{
			line.append(v.fee()).append(t(" аден или сертификат.", " adena or a certificate."));
		}
		line.append("<br1>").append(ink(BLUE, side(DUSK))).append(" — ");
		line.append(v.barred() ? t("твоему клану с замком вход закрыт.", "your clan owns a castle and cannot join.") : t("бесплатно.", "free."));
		line.append(t("<br1>Алчность открывает путь купцу Маммона, Гнозис — кузнецу. Раздор влияет на осады.",
			"<br1>Avarice brings the Merchant of Mammon, Gnosis the Blacksmith. Strife affects sieges."));
		return line.toString();
	}

	private String compete(Visitor v)
	{
		if (v.side() == 0)
		{
			return registration(v);
		}
		final StringBuilder line = new StringBuilder(t("Твой вклад за камни ", "Your stone contribution "));
		line.append(v.contribution()).append(" / ").append(v.limit()).append(".<br1>");
		if (v.contribution() >= v.limit())
		{
			return line.append(t("Личный предел достигнут.", "You have reached the contribution limit.")).toString();
		}
		if (!v.roomForStone())
		{
			return line.append(t("До предела осталось меньше, чем стоит один камень.", "Even a single stone would exceed your limit.")).toString();
		}
		if (v.stones() == 0)
		{
			return line.append(t("Камни падают в катакомбах и некрополях. Сдавай их жрецу своей стороны.",
				"Get seal stones in catacombs and necropolises. Take them to your side's priest.")).toString();
		}
		line.append(t("Камней при себе ", "Stones in your bag ")).append(v.stones());
		if (v.accepted() == 0)
		{
			return line.append(t(". Ни один из них не укладывается в остаток лимита.", ". None of these stones fit under your limit.")).toString();
		}
		return line.append(t(".<br1>Выбери у своего жреца сдачу всех камней. Он зачтёт ещё ", ".<br1>Turn in all stones at your priest for another "))
			.append(v.accepted()).append(t(" очк. вклада.", " contribution points.")).toString();
	}

	private String result(Cycle c, Visitor v)
	{
		if (c.winner() == 0)
		{
			return t("Счёт равный. Победителя нет.", "The scores are tied. There is no winner.");
		}
		if (v.side() == 0)
		{
			return t("Запись закрыта до следующего соревнования.", "Registration is closed until the next competition.");
		}
		if (v.side() != c.winner())
		{
			return t("Твоя сторона проиграла. Награды за этот цикл нет.", "Your side lost. No reward is available this cycle.");
		}
		return v.reward() >= 3 ? t("Забери у своего жреца древнюю адену за камни. К выдаче ", "Collect your Ancient Adena from your priest. Available ") + v.reward() + "." :
			t("Твоя сторона победила. У жреца нет награды к выдаче.", "Your side won. There is no reward to collect from the priest.");
	}

	private String mammon(Cycle c)
	{
		if (c.winner() == 0)
		{
			return t("При ничьей Маммон не приходит.", "Mammon does not visit on a draw.");
		}
		final boolean merchant = c.avarice() == c.winner();
		final boolean smith = c.gnosis() == c.winner();
		if (!merchant && !smith)
		{
			return t("У победителя нет печатей для прихода Маммона.", "The winner lacks the seals needed for Mammon.");
		}
		return t("Где искать Маммона", "Where to look for Mammon") +
			(merchant ? t("<br1>Купец — в некрополях.", "<br1>Merchant — in necropolises.") : "") +
			(smith ? t("<br1>Кузнец — в катакомбах.", "<br1>Blacksmith — in catacombs.") : "");
	}

	String html(Cycle c, Visitor v, Actions actions)
	{
		final String title = t("Семь Печатей", "Seven Signs");
		final StringBuilder out = new StringBuilder("<html><title>").append(title).append("</title><body><center>").append(ink("LEVEL", title));
		if ((c == null) || (v == null) || (c.left() <= 0) || period(c.period()).isEmpty())
		{
			out.append("</center><br>").append(t("Период меняется. Обнови сводку через минуту.", "The period is changing. Refresh the report in a minute."));
		}
		else
		{
			out.append(ink(GREY, t(" · цикл ", " · cycle ") + c.number())).append("</center><br>");
			out.append(period(c.period())).append(" ").append(left(c.left())).append("<br>");
			if (c.period() == 0)
			{
				out.append(t("Идёт подготовка. Жрецы пока не записывают.", "The priests are preparing. Registration has not opened yet."));
			}
			else
			{
				out.append(scores(c));
				if (c.period() == RESULTS)
				{
					out.append(t("Жрецы подводят итоги. Сдача камней закрыта.", "The priests are tallying the results. Stone contributions are closed."));
				}
				else if (c.period() == VALIDATION)
				{
					if (c.winner() != 0)
					{
						out.append(ink("LEVEL", t("Победитель — ", "Winner — ") + side(c.winner()))).append("<br1>");
					}
					for (int i = 1; i <= 3; i++)
					{
						out.append(seal(i)).append(" — ").append(side(i == 1 ? c.avarice() : i == 2 ? c.gnosis() : c.strife())).append("<br1>");
					}
					out.append("<br>").append(mammon(c));
				}
				if ((c.period() == COMPETITION) || (c.period() == VALIDATION))
				{
					out.append("<br>").append(ink("LEVEL", t("Твоя сторона", "Your side"))).append(" — ").append(side(v.side()));
					if (v.side() != 0)
					{
						out.append(t(", печать — ", ", seal — ")).append(seal(v.seal()));
					}
					out.append(".<br1>").append(c.period() == COMPETITION ? compete(v) : result(c, v));
				}
				if (actions != null)
				{
					out.append("<br>").append(ink(GREY, t("Охотники за цикл с запуска сервера", "Hunters since startup this cycle"))).append("<br1>");
					out.append("<table width=258 cellpadding=2>").append(row(t("Сторона", "Side"), side(DAWN), side(DUSK)));
					out.append(row(t("Вступили", "Signed up"), "" + actions.dawnJoins(), "" + actions.duskJoins()));
					out.append(row(t("Очки вклада", "Contribution"), "" + actions.dawnPoints(), "" + actions.duskPoints())).append("</table>");
				}
			}
		}
		out.append("<br><center><table width=256><tr><td>").append(button(t("Обновить", "Refresh"), " signs"));
		out.append("</td><td>").append(button(t("Мир сейчас", "World now"), "")).append("</td></tr></table></center></body></html>");
		return out.toString();
	}
}
