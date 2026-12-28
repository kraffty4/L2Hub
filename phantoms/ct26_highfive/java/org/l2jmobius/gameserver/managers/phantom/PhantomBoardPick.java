// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** L2Hub: что и в каком порядке показывает доска Alt+B на землях, в клане, почте и друзьях (docs/BOARD.md). Без сервера: только решения. */
final class PhantomBoardPick
{
	/** До этого уровня место ищем рядом: там и стартовые земли, и гейткипер новичку ни к чему. */
	static final int NOVICE = 20;
	/** Насколько выше или ниже своих уровней смотрим, пока не найдём место. */
	static final int TOLERANCE = 6;
	/** Дорога длиннее прямой во столько раз. */
	static final double WINDING = 1.3;
	/** Дольше этого пешком не ходят, мин. */
	static final int FAR = 30;
	/** Пешка идёт в пати при разнице не больше этой. */
	static final int LEVELS = 5;

	/**
	 * Место охоты.
	 * @param index номер в списке спотов
	 * @param mobs сколько мобов делят те, кто там охотится
	 * @param crowd сколько пешек это место уже заняли
	 * @param suits гайды зовут сюда эту роль; {@code against} — зовут только другие
	 */
	record Place(int index, int level, int mobs, int crowd, int distance, boolean suits, boolean against)
	{
		double share()
		{
			return mobs / (crowd + 1.0);
		}
	}

	/** Пешка своего уровня. {@code free} — сейчас может пойти в пати. */
	record Near(int id, int level, boolean free, int distance)
	{
	}

	/** Строка списка друзей: 0 — друг в игре, 1 — знакомый, 2 — друг не в игре. */
	record Face(int id, String name, int part)
	{
	}

	/** Лавка: продаёт или скупает, сколько до неё. */
	record Stall(int id, boolean buys, int distance)
	{
	}

	/** Клан в списке сильнейших. */
	record Rank(int id, int power, String name)
	{
	}

	/** Что доска говорит о другом персонаже. */
	enum Look
	{
		/** Незнакомый живой: ничего, как о том, кого нет в игре. */
		NONE,
		/** Живой, с которым играли: ник, позвать и написать. */
		NICK,
		/** Ещё уровень, класс, клан и где он: пешка, друг, свой в пати. */
		FULL
	}

	enum Create
	{
		READY,
		/** Мал уровень. */
		LEVEL,
		/** Штраф после прошлого клана. */
		PENALTY,
		/** Уже в клане. */
		MEMBER
	}

	private PhantomBoardPick()
	{
	}

	// ---------- Куда пойти ----------

	/**
	 * Как выбирают сами пешки: мобы на три уровня ниже и до своего, сперва свободные места. Из них вблизи — ближнее, иначе — куда зовут эту роль и где просторнее.
	 * @param perSpot столько пешек место терпит ({@code HuntersPerSpot})
	 * @param walk идти ногами
	 * @return номер места; -1 — охотиться негде
	 */
	static int spot(List<Place> places, int level, int perSpot, boolean walk)
	{
		for (int wider = 0; wider <= TOLERANCE; wider++)
		{
			final List<Place> free = new ArrayList<>();
			for (Place place : fitting(places, level, wider))
			{
				if ((place.crowd() < perSpot) && (place.share() >= PhantomSpotLoad.ENOUGH))
				{
					free.add(place);
				}
			}
			if (!free.isEmpty())
			{
				return best(free, walk).index();
			}
		}
		// Свободного нет нигде: туда, где на каждого остаётся больше мобов.
		final Place roomy = PhantomSpotLoad.choose(fitting(places, level, TOLERANCE), Place::share, count -> 0);
		return roomy == null ? -1 : roomy.index();
	}

	private static List<Place> fitting(List<Place> places, int level, int wider)
	{
		return places.stream().filter(place -> (place.level() >= (level - 3 - wider)) && (place.level() <= (level + wider))).toList();
	}

	private static Place best(List<Place> places, boolean walk)
	{
		final List<Place> fair = places.stream().filter(place -> !place.against()).toList();
		final Comparator<Place> near = Comparator.comparingInt(Place::distance);
		final Comparator<Place> roomy = Comparator.comparing((Place place) -> !place.suits()).thenComparing(Comparator.comparingDouble(Place::share).reversed()).thenComparing(near);
		return (fair.isEmpty() ? places : fair).stream().min((walk ? near : roomy).thenComparingInt(Place::index)).orElseThrow();
	}

	/** Сколько минут бежать; -1 — пешком туда не ходят. */
	static int minutes(double distance, double speed)
	{
		if (speed <= 0)
		{
			return -1;
		}
		final long minutes = Math.max(1, Math.round((distance * WINDING) / speed / 60));
		return minutes > FAR ? -1 : (int) minutes;
	}

	/** Полоса уровней страницы «Телепорт», где лежит это место. */
	static int band(int level)
	{
		return level < 10 ? 1 : Math.min(80, (level / 10) * 10);
	}

	/** @return когда осада: 1 — идёт, 0 — в назначенный день, -1 — день ещё не назначен (или прошёл) */
	static int siege(boolean fighting, long at, long now)
	{
		return fighting ? 1 : at > now ? 0 : -1;
	}

	/** Город по-русски; чего не знаем — как в игре. */
	static String town(String name, boolean en)
	{
		final String plain = name.replace(" Castle Town", "").replace("Town of ", "").strip();
		return en ? plain : switch (plain)
		{
			case "Gludio" -> "Глудио";
			case "Dion" -> "Дион";
			case "Giran" -> "Гиран";
			case "Oren" -> "Орен";
			case "Aden" -> "Аден";
			case "Innadril" -> "Иннадрил";
			case "Goddard" -> "Годдард";
			case "Rune" -> "Руна";
			case "Schuttgart" -> "Шутгарт";
			default -> plain;
		};
	}

	// ---------- Рынок ----------

	/** Сперва те, кто продаёт, ближние раньше. */
	static List<Stall> stalls(List<Stall> all)
	{
		return all.stream().sorted(Comparator.comparing(Stall::buys).thenComparingInt(Stall::distance).thenComparingInt(Stall::id)).toList();
	}

	/** Летим, только если билет не дороже цены, которая стояла на кнопке. */
	static boolean agreed(long shown, long now)
	{
		return (now >= 0) && (now <= shown);
	}

	/** Поле, которое не заполнили, клиент присылает своим именем: «$price». */
	static String typed(String text)
	{
		return text.replaceAll("\\$\\w+", "").strip();
	}

	// ---------- Клан ----------

	static Create create(boolean member, int level, long penaltyUntil, long now)
	{
		return member ? Create.MEMBER : level < 10 ? Create.LEVEL : now < penaltyUntil ? Create.PENALTY : Create.READY;
	}

	/** Сильнейший первым; поровну — по имени. */
	static List<Rank> ranks(List<Rank> all)
	{
		return all.stream().sorted(Comparator.comparingInt(Rank::power).reversed().thenComparing(Rank::name, String.CASE_INSENSITIVE_ORDER)).toList();
	}

	/** @return место с единицы; 0 — клана в списке нет */
	static int rank(List<Rank> sorted, int id)
	{
		for (int i = 0; i < sorted.size(); i++)
		{
			if (sorted.get(i).id() == id)
			{
				return i + 1;
			}
		}
		return 0;
	}

	// ---------- Друзья ----------

	/** О живом — не больше, чем игра покажет по нику, пока он не друг и не в одной пати. */
	static Look look(boolean pawn, boolean friend, boolean party, boolean met)
	{
		return pawn || friend || party ? Look.FULL : met ? Look.NICK : Look.NONE;
	}

	/** Друзья в игре, за ними новые знакомые, в конце — друзья не в игре. Знакомый, который уже в друзьях, второй раз не идёт. */
	static List<Face> faces(List<Face> all)
	{
		final List<Face> faces = new ArrayList<>();
		for (Face face : all.stream().sorted(Comparator.comparingInt((Face face) -> face.part() == 1 ? 1 : 0)).toList())
		{
			if (faces.stream().noneMatch(one -> one.id() == face.id()))
			{
				faces.add(face);
			}
		}
		// Знакомые остаются в том порядке, как пришли: свежие встречи первыми.
		faces.sort(Comparator.comparingInt(Face::part).thenComparing((a, b) -> a.part() == 1 ? 0 : a.name().compareToIgnoreCase(b.name())));
		return faces;
	}

	/** Пешки, с которыми опыт в пати пойдёт: кто может пойти сейчас — первыми, потом ближние по уровню и по дороге. */
	static List<Near> near(List<Near> all, int level, int most)
	{
		return all.stream().filter(one -> Math.abs(one.level() - level) <= LEVELS).sorted(Comparator.comparing((Near one) -> !one.free()).thenComparingInt(one -> Math.abs(one.level() - level)).thenComparingInt(Near::distance).thenComparingInt(Near::id)).limit(most).toList();
	}

	// ---------- Листы ----------

	static int pages(int count, int size)
	{
		return Math.max(1, ((count + size) - 1) / size);
	}

	/** Страница, которая есть: список за это время мог стать короче. */
	static int page(int asked, int count, int size)
	{
		return Math.max(0, Math.min(asked, pages(count, size) - 1));
	}

	static <T> List<T> sheet(List<T> all, int page, int size)
	{
		final int from = page(page, all.size(), size) * size;
		return all.subList(from, Math.min(all.size(), from + size));
	}

	/** Длинное обрезаем, чтобы строка осталась строкой. */
	static String cut(String text, int most)
	{
		final String line = text == null ? "" : text.strip();
		return line.length() <= most ? line : line.substring(0, most - 1).stripTrailing() + "…";
	}
}
