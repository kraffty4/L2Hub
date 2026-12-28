// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntUnaryOperator;
import java.util.function.ToDoubleFunction;

/**
 * Свободных мест нет (ключ {@code HunterSpotLoad}, раздел 4.218): охотники раскладываются по спотам так, чтобы мобов на каждого оставалось поровну.
 * До этого бралось первое подходящее, и на одном поле Garden of Beasts числились 142 охотника при пределе в два.
 */
final class PhantomSpotLoad
{
	/** Меньше мобов на охотника — стоят и ждут респауна. */
	static final double ENOUGH = 2;
	/** Из скольких лучших выбирать: одно лучшее собрало бы всех, кто выбирает в эту минуту. */
	static final int CHOICE = 3;

	private PhantomSpotLoad()
	{
	}

	/**
	 * @param fitting подходящие споты
	 * @param share сколько мобов досталось бы охотнику, приди он сюда
	 * @param random число от нуля до аргумента
	 * @return одно из мест, где мобов на охотника больше всего; {@code null} — выбирать не из чего
	 */
	static <T> T choose(List<T> fitting, ToDoubleFunction<T> share, IntUnaryOperator random)
	{
		record Place<S>(S spot, double share)
		{
		}
		final List<Place<T>> places = new ArrayList<>();
		for (T spot : fitting)
		{
			places.add(new Place<>(spot, share.applyAsDouble(spot)));
		}
		if (places.isEmpty())
		{
			return null;
		}
		places.sort(Comparator.comparingDouble((Place<T> place) -> place.share()).reversed());
		int count = Math.min(CHOICE, places.size());
		// Хватает не везде — в тройку идут только те места, где хватает; не хватает нигде — самое просторное.
		while ((count > 1) && (places.get(count - 1).share() < ENOUGH))
		{
			count--;
		}
		return places.get(random.applyAsInt(count)).spot();
	}
}
