// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombFare.Week;
import org.l2jmobius.gameserver.managers.phantom.PhantomCatacombRooms.Group;

/**
 * Последовательность похода. На пути туда каждый сам подтверждает прибытие на сушу, проход и вход в зал.
 * При отбое ждать погибшего, вышедшего или оставшегося с другой стороны ворот нельзя.
 */
final class PhantomCatacombMarch
{
	enum Step
	{
		MEET, PAY, FLIGHT, LAND, BREATHE, SWIM, GATE, THROUGH, APPROACH, HUNT,
		TO_EXIT, LEAVE, OUT, AIR, BACK, HOME, FREE
	}

	private final Group _team;
	private final Week _week;
	private final Map<Integer, Step> _step = new HashMap<>();
	private final Set<Integer> _arrived = new HashSet<>();
	private final Set<Integer> _sent = new HashSet<>();
	private String _reason;

	PhantomCatacombMarch(Group team, Week week)
	{
		_team = team;
		_week = week;
		for (int id : team.ids())
		{
			_step.put(id, Step.MEET);
		}
	}

	Step step(int id)
	{
		return _step.getOrDefault(id, Step.FREE);
	}

	boolean waiting(int id)
	{
		return _arrived.contains(id);
	}

	String reason()
	{
		return _reason;
	}

	void cancel(String reason)
	{
		if (_reason == null)
		{
			_reason = reason;
			_arrived.clear();
		}
	}

	void validate(boolean enabled, Group current, Week now)
	{
		if (!enabled)
		{
			cancel("выключено");
		}
		else if (!_team.equals(current))
		{
			cancel("состав изменился");
		}
		else if (!_week.equals(now))
		{
			cancel("изменились условия у жреца");
		}
	}

	void release(int id)
	{
		if (_step.remove(id) != null)
		{
			_arrived.remove(id);
			_sent.remove(id);
			cancel("участник выбыл");
		}
	}

	/** Одно действие на участника и шаг. Запоздалые ответы старого шага игнорируются. */
	boolean request(int id, Step expected)
	{
		if ((expected == Step.FREE) || (step(id) != expected) || waiting(id))
		{
			return false;
		}
		if ((_reason != null) && ((expected == Step.PAY) || (expected == Step.GATE)))
		{
			return false;
		}
		return _sent.add(id);
	}

	/** Синхронный отказ на бесплатном выходе. Платный перелёт и вход повторять нельзя. */
	boolean exitRefused(int id)
	{
		return (step(id) == Step.LEAVE) && _sent.remove(id);
	}

	/** Личный ответ NPC. Через ворота идёт только тот, кому уже ответили. */
	boolean sent(int id, Step expected)
	{
		if ((step(id) != expected) || !_sent.contains(id))
		{
			return false;
		}
		final Step next = switch (expected)
		{
			case PAY -> Step.FLIGHT;
			case GATE -> Step.THROUGH;
			case LEAVE -> Step.OUT;
			default -> null;
		};
		if (next == null)
		{
			return false;
		}
		move(id, next);
		return true;
	}

	private void move(int id, Step value)
	{
		_sent.remove(id);
		_arrived.remove(id);
		_step.put(id, value);
	}

	/** Никто не начинает погружение, пока не проверены все. После начала погружения доплываем до суши. */
	boolean arrived(int id, Step expected)
	{
		if ((step(id) != expected) || waiting(id))
		{
			return false;
		}
		final Step next = switch (expected)
		{
			case MEET -> Step.PAY;
			case FLIGHT -> Step.LAND;
			case LAND -> Step.BREATHE;
			case BREATHE -> Step.SWIM;
			case SWIM -> Step.GATE;
			case THROUGH -> Step.APPROACH;
			case APPROACH -> Step.HUNT;
			case TO_EXIT -> Step.LEAVE;
			case OUT -> Step.AIR;
			case AIR -> Step.BACK;
			case BACK -> Step.HOME;
			default -> null;
		};
		if (next == null)
		{
			return false;
		}
		if (_reason != null)
		{
			if (expected == Step.SWIM)
			{
				move(id, Step.AIR);
				return true;
			}
			if ((expected == Step.TO_EXIT) || (expected == Step.OUT) || (expected == Step.AIR) || (expected == Step.BACK))
			{
				move(id, next);
				return true;
			}
			return false;
		}
		_arrived.add(id);
		if (_arrived.equals(_team.ids()))
		{
			if (!_step.values().stream().allMatch(expected::equals))
			{
				throw new IllegalStateException("Не все на одном этапе");
			}
			_step.replaceAll((ignored, old) -> next);
			_arrived.clear();
			_sent.clear();
		}
		return true;
	}

	/** Опираемся на фактическую сторону ворот. В полёте ждём окончательного положения. */
	Step recall(int id, boolean inside, boolean wet, boolean nearGate)
	{
		final Step before = step(id);
		if ((_reason == null) || (before == Step.FREE))
		{
			return before;
		}
		final Step next;
		if (inside)
		{
			next = before == Step.LEAVE ? Step.LEAVE : Step.TO_EXIT;
		}
		else if ((before == Step.SWIM) && wet)
		{
			next = Step.SWIM;
		}
		else if (before == Step.BACK)
		{
			next = Step.BACK;
		}
		else if (nearGate || (before == Step.OUT) || (before == Step.AIR))
		{
			next = Step.AIR;
		}
		else
		{
			next = Step.HOME;
		}
		if (next != before)
		{
			move(id, next);
		}
		return next;
	}

	/** Повторный вход после обрыва отправляет только на выход. Ни билет, ни вход в зал не повторяются. */
	void resume(int id, boolean inside, boolean wet, boolean returning, boolean nearGate)
	{
		if (step(id) != Step.MEET)
		{
			throw new IllegalStateException("Восстановление поверх идущего похода");
		}
		cancel("после входа");
		move(id, inside ? Step.TO_EXIT : wet ? (returning ? Step.BACK : Step.SWIM) : nearGate ? Step.AIR : Step.HOME);
	}
}
