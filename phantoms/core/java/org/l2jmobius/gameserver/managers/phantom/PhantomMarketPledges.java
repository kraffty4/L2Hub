// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.managers.phantom.PhantomMarketQuery.Quote;

/**
 * L2Hub: что лавки Гирана пообещали живым в ответ на «куплю» и «продам» ({@link PhantomMarketDeals}, docs/PHANTOMS.md, раздел 4.200). Без сервера и часов: время передают снаружи.
 * <p>
 * Обещание помнит цену и количество, названные игроку, чтобы сказать ему, если они изменились. Первому спросившему строку ещё и придерживают: пешки её не заберут, живые — могут,
 * лавка для них открыта как всегда. Бронь короткая, повторным вопросом не продлевается, а после неё тот же игрок {@value #REST} мс придержать ту же строку не может.
 */
final class PhantomMarketPledges
{
	/** Столько лавка помнит обещание и держит бронь, мс. */
	static final long HOLD = 150000;
	/** Столько после брони та же строка тому же игроку не бронируется, мс. */
	static final long REST = 600000;
	/** Обещаний у одного игрока. */
	static final int LIMIT = 4;

	/**
	 * @param player кому обещано (objectId)
	 * @param buying он покупает, иначе продаёт
	 * @param store хозяин лавки (objectId)
	 * @param object вещь или строка лавки; у скупки охотника может быть 0
	 * @param item шаблон вещи
	 * @param name её название
	 * @param enchant заточка
	 * @param count сколько обещано
	 * @param price по какой цене
	 * @param until до какого времени
	 * @param held придержано для него
	 * @param hop какая это лавка по счёту для одного вопроса: прежние не дождались
	 * @param query что он спросил
	 * @param x где стоит метка на радаре
	 * @param y где стоит метка на радаре
	 * @param z где стоит метка на радаре
	 */
	record Pledge(int player, boolean buying, int store, int object, int item, String name, int enchant, long count, long price, long until, boolean held, int hop, PhantomMarketQuery query, int x, int y, int z)
	{
		/**
		 * @param otherStore 0 — лавка неизвестна: у фейков номер строки и так один на всех
		 * @param otherObject у скупки известной лавки не важен: строку находят по шаблону, вещь у продавца своя
		 */
		boolean same(int otherStore, int otherObject, int otherItem)
		{
			return (item == otherItem) && ((otherStore == 0) || (store == otherStore)) && ((object == otherObject) || (!buying && (otherStore != 0)));
		}

		Pledge now(long newCount, long newPrice)
		{
			return new Pledge(player, buying, store, object, item, name, enchant, newCount, newPrice, until, held, hop, query, x, y, z);
		}
	}

	/** Что стало с обещанной строкой. */
	enum Change
	{
		SAME,
		/** Осталось меньше обещанного. */
		LESS,
		/** Строки больше нет. */
		SOLD,
		PRICE
	}

	private final List<Pledge> _pledges = new ArrayList<>();
	/** Игрок и строка → до какого времени не бронировать снова. */
	private final Map<String, Long> _rest = new HashMap<>();

	private static String key(int player, int store, int object, int item)
	{
		return player + ":" + store + ":" + object + ":" + item;
	}

	private void expire(long now)
	{
		_pledges.removeIf(pledge -> pledge.until() <= now);
		_rest.values().removeIf(until -> until <= now);
	}

	/**
	 * Лавка ответила игроку. Спросил о той же строке ещё раз — срок прежний, цена и количество новые.
	 * @param player игрок
	 * @param query что спросил
	 * @param quote что ему назвали
	 * @param hop номер лавки для этого вопроса
	 * @param now время
	 * @return обещание
	 */
	synchronized Pledge promise(int player, PhantomMarketQuery query, Quote quote, int hop, int x, int y, int z, long now)
	{
		expire(now);
		final long count = query.count() > 0 ? Math.min(query.count(), quote.stock()) : quote.stock();
		Pledge before = null;
		for (Pledge pledge : _pledges)
		{
			if ((pledge.player() == player) && pledge.same(quote.store(), quote.object(), quote.item()))
			{
				before = pledge;
			}
		}
		final String key = key(player, quote.store(), quote.object(), quote.item());
		final boolean held = before != null ? before.held() : !_rest.containsKey(key);
		final long until = before != null ? before.until() : now + HOLD;
		if (held && (before == null))
		{
			_rest.put(key, until + REST);
		}
		final Pledge pledge = new Pledge(player, query.buying(), quote.store(), quote.object(), quote.item(), quote.name(), quote.enchant(), count, quote.price(), until, held, hop, query, x, y, z);
		if (before != null)
		{
			_pledges.set(_pledges.indexOf(before), pledge); // очередь за ним остаётся
			return pledge;
		}
		_pledges.add(pledge);
		if (_pledges.stream().filter(other -> other.player() == player).count() > LIMIT)
		{
			// Самое старое его обещание.
			for (Pledge other : _pledges)
			{
				if (other.player() == player)
				{
					_pledges.remove(other);
					break;
				}
			}
		}
		return pledge;
	}

	/**
	 * @param player для него: своя бронь не в счёт, и те, кто спросил позже него, тоже — кто раньше, тот и прав; 0 — вся бронь
	 * @return сколько этой строки придержано
	 */
	synchronized long reserved(int store, int object, int item, int player, long now)
	{
		long sum = 0;
		for (Pledge pledge : _pledges)
		{
			if (pledge.held() && (pledge.until() > now) && pledge.same(store, object, item))
			{
				if (pledge.player() == player)
				{
					break;
				}
				sum += pledge.count();
			}
		}
		return sum;
	}

	/** @return лавка кого-то ждёт */
	synchronized boolean waits(int store, long now)
	{
		for (Pledge pledge : _pledges)
		{
			if (pledge.held() && (pledge.store() == store) && (pledge.until() > now))
			{
				return true;
			}
		}
		return false;
	}

	/** @return обещания, которые ещё в силе */
	synchronized List<Pledge> live(long now)
	{
		expire(now);
		return List.copyOf(_pledges);
	}

	/** Игроку сказали новую цену или количество. Обещание тем временем сняли — не возвращать. */
	synchronized boolean update(Pledge pledge, long count, long price)
	{
		final int at = _pledges.indexOf(pledge);
		if (at < 0)
		{
			return false;
		}
		_pledges.set(at, pledge.now(count, price));
		return true;
	}

	/** @return обещание было и снято этим вызовом: сказать об этом игроку должен кто-то один */
	synchronized boolean drop(Pledge pledge)
	{
		return _pledges.remove(pledge);
	}

	/**
	 * Игрок купил или продал в этой лавке: обещание исполнено, бронь снимается целиком, даже если взял меньше.
	 * @param object вещь из лавки: по ней находится покупка
	 * @param item шаблон: по нему находится продажа, вещь у продавца своя
	 * @return исполненное обещание или {@code null}
	 */
	synchronized Pledge fulfil(int player, int store, int object, int item, long now)
	{
		expire(now);
		for (Pledge pledge : _pledges)
		{
			if ((pledge.player() == player) && (pledge.store() == store) && (pledge.buying() ? pledge.object() == object : pledge.item() == item))
			{
				_pledges.remove(pledge);
				_rest.remove(key(player, pledge.store(), pledge.object(), pledge.item()));
				return pledge;
			}
		}
		return null;
	}

	/** Ключ выключили: брони сняты, лавки торгуют как обычно. */
	synchronized void clear()
	{
		_pledges.clear();
		_rest.clear();
	}

	/**
	 * @param rows что сейчас лежит в этой лавке
	 * @return строка обещания среди них или {@code null}
	 */
	static Quote row(Pledge pledge, List<Quote> rows)
	{
		for (Quote quote : rows)
		{
			if (pledge.same(quote.store(), quote.object(), quote.item()) && (quote.enchant() == pledge.enchant()))
			{
				return quote;
			}
		}
		return null;
	}

	/** Сравнить обещанное с тем, что лежит сейчас. */
	static Change change(Pledge pledge, Quote row)
	{
		if ((row == null) || (row.stock() <= 0))
		{
			return Change.SOLD;
		}
		if (row.price() != pledge.price())
		{
			return Change.PRICE;
		}
		return row.stock() < pledge.count() ? Change.LESS : Change.SAME;
	}

	/**
	 * Куда идти: на карте Lineage II север — туда, где Y меньше.
	 * @param dx восток
	 * @param dy юг
	 * @return сторона света
	 */
	static String side(int dx, int dy, boolean en)
	{
		final String[] names = en ? new String[] { "east", "southeast", "south", "southwest", "west", "northwest", "north", "northeast" }
			: new String[] { "восток", "юго-восток", "юг", "юго-запад", "запад", "северо-запад", "север", "северо-восток" };
		return names[(int) Math.floorMod(Math.round(Math.atan2(dy, dx) / (Math.PI / 4)), 8L)];
	}
}
