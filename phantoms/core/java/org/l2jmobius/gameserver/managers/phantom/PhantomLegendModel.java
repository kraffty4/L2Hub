// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * L2Hub: легенды мира без сервера и базы (docs/PHANTOMS.md, «История мира»). Легенда — что случилось, чем кончилось, кто был и откуда известно; после записи она не меняется.
 * Рассказ ({@link #tell}) зависит от того, кто говорит, и собирается заново каждый раз. Слух — отдельная запись о том, кто от кого слышал; со временем стирается.
 */
final class PhantomLegendModel
{
	/** Вес: что вспоминают первым и что убирают последним, когда полка полна. */
	enum Kind
	{
		SIEGE(5),
		EPIC(5),
		HERO(4),
		RECORD(3),
		QUARREL(1);

		final int weight;

		Kind(int weight)
		{
			this.weight = weight;
		}
	}

	enum Role
	{
		WINNER,
		LOSER,
		/** Сам видел, но не участвовал. */
		WITNESS,
		/** Не был, знает со слов. */
		HEARSAY
	}

	record Folk(int id, String name, Role role)
	{
	}

	record Legend(int id, String mark, Kind kind, long at, String place, String title, String outcome, String source, List<Folk> folk)
	{
		Role role(int who)
		{
			for (Folk one : folk)
			{
				if (one.id() == who)
				{
					return one.role();
				}
			}
			return null;
		}
	}

	record Rumor(int legend, int holder, String name, String teller, int hops, long at)
	{
	}

	/** Больше участников у одной легенды не храним. */
	static final int FOLK_MAX = 150;
	/** Слух дальше этого колена не идёт: испорченный телефон без конца уже не похож на то, что было. */
	static final int HOPS_MAX = 3;
	private static final long DAY = 86400000;

	// %1$s — что было, %2$s — итог из записи, %3$d — сколько народу по слухам, %4$s — от кого слышал.
	private static final String[][] WINNER =
	{
		{ "%1$s? я там был. тяжело шло, но мы своё взяли", "%1$s? I was there. it was rough, but we got ours" },
		{ "%1$s? я в том рейде стоял. руки тряслись, но положили", "%1$s? I was in that raid. my hands were shaking, but we did it" },
		{ "%1$s? это про меня) с арены не вылезал", "%1$s? that's me) lived in the arena" },
		{ "%1$s? мой. сам до сих пор не верю", "%1$s? it's mine. still can't believe it" },
		{ "%1$s? было дело. и прав был я", "%1$s? yeah, that happened. and I was right" },
	};
	private static final String[][] LOSER =
	{
		{ "%1$s... нас тупо числом задавили, иначе фиг бы они что взяли", "%1$s... they just outnumbered us, no way otherwise" },
		{ "%1$s? мы там легли. чуть-чуть не хватило", "%1$s? we wiped there. so close" },
		{ "%1$s? повезло, я считаю", "%1$s? pure luck if you ask me" },
		{ "%1$s? раньше рекорд был мой. ничего, отобью", "%1$s? that record used to be mine. I'll take it back" },
		{ "%1$s? не я начал, пусть не врут", "%1$s? I didn't start it, don't believe them" },
	};
	private static final String[][] WITNESS =
	{
		{ "%1$s? я рядом стоял, врать не буду. %2$s", "%1$s? I stood right there, no lies. %2$s" },
		{ "сам видел. %1$s. %2$s", "saw it myself. %1$s. %2$s" },
	};
	private static final String[][] HEARSAY =
	{
		{ "говорят, %1$s, народу было человек %3$d. я сам не видел, %4$s рассказывал", "they say, %1$s, about %3$d people there. didn't see it myself, %4$s told me" },
		{ "слух ходит: %1$s. от %4$s слышал, может и врёт. человек %3$d, говорит, было", "rumor has it: %1$s. heard it from %4$s, might be a lie. says %3$d people were there" },
		{ "%4$s рассказывал: %1$s. ну я там не был, за что купил, за то продаю", "%4$s told me: %1$s. wasn't there, just passing it on" },
	};

	private PhantomLegendModel()
	{
	}

	/**
	 * Рассказ о легенде от лица рассказчика. Запись не меняет; привирает только слух и только о том, чего в итоге нет, — о многолюдстве.
	 * @param role кем рассказчик был
	 * @param narrator имя: у одного рассказчика слова одни и те же
	 * @param rumor что он слышал; нужен только при {@link Role#HEARSAY}
	 */
	static String tell(Legend legend, Role role, String narrator, Rumor rumor, boolean en)
	{
		final String[][] pool = switch (role)
		{
			case WINNER -> new String[][] { WINNER[legend.kind().ordinal()] };
			case LOSER -> new String[][] { LOSER[legend.kind().ordinal()] };
			case WITNESS -> WITNESS;
			case HEARSAY -> HEARSAY;
		};
		final int pick = Math.floorMod((narrator + legend.mark()).hashCode(), pool.length);
		final int hops = rumor == null ? 1 : rumor.hops();
		return String.format(Locale.ROOT, pool[pick][en ? 1 : 0], legend.title(), legend.outcome(), Math.max(3, legend.folk().size()) * (1 + hops), rumor == null ? "?" : rumor.teller());
	}

	/** Чужой рассказ для бумаги: слух там сразу назван слухом. */
	static String label(Role role, Rumor rumor, boolean en)
	{
		return switch (role)
		{
			case WINNER -> en ? "Winner" : "Победитель";
			case LOSER -> en ? "Losing side" : "Проигравший";
			case WITNESS -> en ? "Eyewitness" : "Очевидец";
			case HEARSAY -> (en ? "Rumor · from " : "Слух · со слов ") + (rumor == null ? "?" : rumor.teller());
		};
	}

	static boolean faded(Rumor rumor, long now, int days)
	{
		return (now - rumor.at()) >= (days * DAY);
	}

	/** Свежую историю ещё пересказывают; старую легенду помнят только те, кто был. */
	static boolean told(Legend legend, long now, int days)
	{
		return (now >= legend.at()) && ((now - legend.at()) < (days * DAY));
	}

	/** Слушатель уже знает лучше — был сам или слышал не дальше, — новый слух ему не нужен. */
	static boolean news(Legend legend, int listener, Rumor known, int hops)
	{
		return (hops <= HOPS_MAX) && (legend.role(listener) == null) && ((known == null) || (known.hops() > hops));
	}

	/** Полка полна: сначала уходят старые мелочи, осады и эпики — последними. */
	static List<Integer> surplus(Collection<Legend> legends, int max)
	{
		if (legends.size() <= max)
		{
			return List.of();
		}
		return legends.stream().sorted(Comparator.comparingInt((Legend legend) -> legend.kind().weight).thenComparingLong(Legend::at)).limit(legends.size() - max).map(Legend::id).toList();
	}

	static String encode(List<Folk> folk)
	{
		final StringBuilder sb = new StringBuilder();
		for (Folk one : folk)
		{
			sb.append(sb.length() > 0 ? "," : "").append(one.id()).append(':').append(one.role().name()).append(':').append(one.name());
		}
		return sb.toString();
	}

	/** Кривая запись участника пропадает одна, а не вместе с легендой. */
	static List<Folk> decode(String text)
	{
		final List<Folk> folk = new ArrayList<>();
		for (String row : String.valueOf(text).split(","))
		{
			final String[] parts = row.split(":", 3);
			try
			{
				if ((parts.length == 3) && !parts[2].isBlank())
				{
					folk.add(new Folk(Integer.parseInt(parts[0]), parts[2], Role.valueOf(parts[1])));
				}
			}
			catch (IllegalArgumentException ignored)
			{
				// Чужой номер или роль: участника просто не будет в списке.
			}
		}
		return List.copyOf(folk);
	}

	/** Участники без повторов, стороны вперёд зевак, не больше {@value #FOLK_MAX}. */
	static List<Folk> crowd(Collection<Folk> folk)
	{
		final List<Folk> out = new ArrayList<>();
		for (Role role : Role.values())
		{
			for (Folk one : folk)
			{
				if ((one.role() == role) && (out.size() < FOLK_MAX) && out.stream().noneMatch(other -> other.id() == one.id()))
				{
					out.add(one);
				}
			}
		}
		return List.copyOf(out);
	}
}
