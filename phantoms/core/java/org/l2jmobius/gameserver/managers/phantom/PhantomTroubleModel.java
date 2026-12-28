// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * L2Hub: свод бед по местам — без мира, для {@link PhantomTrouble} и тестов. Место — вид беды и квадрат {@value #CELL}×{@value #CELL} со слоем высоты {@value #LAYER}.
 * Файл — свой JSON, одна запись в строке: так он читается без разборщика и глазами.
 */
final class PhantomTroubleModel
{
	enum Kind
	{
		/** Застрял по дороге. */
		STUCK,
		/** Застыл на месте. */
		FROZE,
		/** Ногами не дойти. */
		NO_WAY,
		/** Погиб от мобов на своём споте. */
		DIED
	}

	static final int CELL = 128;
	static final int LAYER = 256;
	/** Смерти сводятся по району: на соседних клетках они об одном и том же. */
	static final int DEATH_CELL = 1024;
	static final int PLACES = 600;
	/** Разных пешек у места считается до стольких: дальше уже не важно. */
	static final int PAWNS = 12;
	/** 2 — без смертей от игроков и отказов из города (раздел 4.217): старый свод начинается заново. */
	private static final int VERSION = 2;
	private static final Pattern ROW = Pattern.compile("\\{\"kind\":\"(\\w+)\",\"x\":(-?\\d+),\"y\":(-?\\d+),\"z\":(-?\\d+),\"count\":(\\d+),\"fight\":(\\d+),\"pawns\":\\[([\\d,]*)\\],\"to\":(null|\\[-?\\d+,-?\\d+,-?\\d+\\]),\"spot\":\"((?:[^\"\\\\]|\\\\.)*)\",\"mob\":(\\d+),\"minLevel\":(\\d+),\"maxLevel\":(\\d+),\"first\":(\\d+),\"last\":(\\d+)(?:,\"intention\":\"([A-Z_]+)\",\"skillRange\":(-?\\d+),\"targetDistance\":(-?\\d+),\"visible\":(true|false|null))?\\}");
	private static final Pattern HEAD = Pattern.compile("^\\{\"version\":(\\d+),\"geodata\":\"([^\"]*)\",\"since\":(\\d+),\"dropped\":(\\d+),");

	/** Последнее замирание в клетке. Дистанции -1 и видимость null означают, что измерять было нечего. */
	record Freeze(String intention, int skillRange, int targetDistance, Boolean visible)
	{
	}

	private static final class Place
	{
		final Kind kind;
		/** Последний случай — точная точка, а не угол квадрата: по ней место и проверяют. */
		int x;
		int y;
		int z;
		int count;
		int fight;
		final List<Integer> pawns = new ArrayList<>();
		int[] to;
		String spot = "";
		int mob;
		Freeze freeze;
		int minLevel = Integer.MAX_VALUE;
		int maxLevel;
		long first;
		long last;

		Place(Kind kind)
		{
			this.kind = kind;
		}
	}

	private final Map<String, Place> _places = new LinkedHashMap<>();
	private String _geodata = "none";
	private long _since;
	private int _dropped;
	private boolean _changed;

	private static String key(Kind kind, int x, int y, int z)
	{
		final int cell = kind == Kind.DIED ? DEATH_CELL : CELL;
		return kind + ":" + Math.floorDiv(x, cell) + ":" + Math.floorDiv(y, cell) + ":" + Math.floorDiv(z, LAYER);
	}

	/** Номер пешки в файл не идёт: только короткий отпечаток, чтобы отличить разных. */
	private static int print(int objectId)
	{
		return ((objectId * 0x9E3779B1) >>> 16) & 0xFFFF;
	}

	void add(Kind kind, int objectId, int level, int x, int y, int z, int[] to, String spot, int mob, boolean fight, long now)
	{
		add(kind, objectId, level, x, y, z, to, spot, mob, fight, now, null);
	}

	void add(Kind kind, int objectId, int level, int x, int y, int z, int[] to, String spot, int mob, boolean fight, long now, Freeze freeze)
	{
		final String key = key(kind, x, y, z);
		Place place = _places.get(key);
		if (place == null)
		{
			if (_places.size() >= PLACES)
			{
				forget();
			}
			place = new Place(kind);
			place.first = now;
			_places.put(key, place);
		}
		place.x = x;
		place.y = y;
		place.z = z;
		place.count++;
		place.fight += fight ? 1 : 0;
		final int print = print(objectId);
		if (!place.pawns.contains(print) && (place.pawns.size() < PAWNS))
		{
			place.pawns.add(print);
		}
		place.to = to == null ? place.to : to.clone();
		place.spot = spot == null ? place.spot : spot;
		place.mob = (mob > 0) || (freeze != null) ? mob : place.mob;
		place.freeze = freeze;
		place.minLevel = Math.min(place.minLevel, level);
		place.maxLevel = Math.max(place.maxLevel, level);
		place.last = now;
		_changed = true;
	}

	/** Места кончились: уходит самое редкое, из равных — самое старое. */
	private void forget()
	{
		String worst = null;
		Place least = null;
		for (Map.Entry<String, Place> entry : _places.entrySet())
		{
			final Place place = entry.getValue();
			if ((least == null) || (place.count < least.count) || ((place.count == least.count) && (place.last < least.last)))
			{
				worst = entry.getKey();
				least = place;
			}
		}
		_places.remove(worst);
		_dropped++;
	}

	int size()
	{
		return _places.size();
	}

	boolean changed()
	{
		return _changed;
	}

	List<String> top(int limit)
	{
		return _places.values().stream().sorted(Comparator.comparingInt((Place place) -> -place.count)).limit(limit).map(place -> place.kind + " " + place.x + ", " + place.y + ", " + place.z + " x" + place.count + ", pawns " + place.pawns.size() + ", in fight " + place.fight + (place.spot.isEmpty() ? "" : ", " + place.spot)).toList();
	}

	/** Прочитать прежний свод; накопленное до чтения остаётся. Другая геодата, другая версия или порченый файл — начать заново. */
	void load(String text, String geodata, long now)
	{
		_geodata = geodata;
		_since = now;
		final Matcher head = text == null ? null : HEAD.matcher(text);
		if ((head == null) || !head.find() || (Integer.parseInt(head.group(1)) != VERSION) || !head.group(2).equals(geodata))
		{
			return;
		}
		_since = Long.parseLong(head.group(3));
		_dropped += Integer.parseInt(head.group(4));
		final Matcher row = ROW.matcher(text);
		while (row.find() && (_places.size() < PLACES))
		{
			final Kind kind;
			try
			{
				kind = Kind.valueOf(row.group(1));
			}
			catch (IllegalArgumentException e)
			{
				continue;
			}
			final int x = Integer.parseInt(row.group(2));
			final int y = Integer.parseInt(row.group(3));
			final int z = Integer.parseInt(row.group(4));
			final Place fresh = _places.get(key(kind, x, y, z));
			final Place place = fresh == null ? new Place(kind) : fresh;
			if (fresh == null)
			{
				place.x = x;
				place.y = y;
				place.z = z;
				place.last = Long.parseLong(row.group(14));
				place.mob = Integer.parseInt(row.group(10));
				// Прежние файлы версии 2 не содержали снимка намерения. Остальные сведения не теряем.
				if ((kind == Kind.FROZE) && (row.group(15) != null))
				{
					place.freeze = new Freeze(row.group(15), Integer.parseInt(row.group(16)), Integer.parseInt(row.group(17)), "null".equals(row.group(18)) ? null : Boolean.valueOf(row.group(18)));
				}
				place.spot = row.group(9).replaceAll("\\\\(.)", "$1");
				place.to = "null".equals(row.group(8)) ? null : numbers(row.group(8).substring(1, row.group(8).length() - 1));
				_places.put(key(kind, x, y, z), place);
			}
			place.count += Integer.parseInt(row.group(5));
			place.fight += Integer.parseInt(row.group(6));
			for (int pawn : numbers(row.group(7)))
			{
				if (!place.pawns.contains(pawn) && (place.pawns.size() < PAWNS))
				{
					place.pawns.add(pawn);
				}
			}
			place.minLevel = Math.min(place.minLevel, Integer.parseInt(row.group(11)));
			place.maxLevel = Math.max(place.maxLevel, Integer.parseInt(row.group(12)));
			place.first = Long.parseLong(row.group(13));
		}
	}

	private static int[] numbers(String text)
	{
		return text.isEmpty() ? new int[0] : Pattern.compile(",").splitAsStream(text).mapToInt(Integer::parseInt).toArray();
	}

	String toJson()
	{
		_changed = false;
		final StringBuilder sb = new StringBuilder(4096);
		sb.append("{\"version\":").append(VERSION).append(",\"geodata\":\"").append(_geodata).append("\",\"since\":").append(_since).append(",\"dropped\":").append(_dropped).append(",\"places\":[");
		String comma = "\n";
		for (Place place : _places.values())
		{
			sb.append(comma).append("{\"kind\":\"").append(place.kind).append("\",\"x\":").append(place.x).append(",\"y\":").append(place.y).append(",\"z\":").append(place.z);
			sb.append(",\"count\":").append(place.count).append(",\"fight\":").append(place.fight).append(",\"pawns\":[");
			for (int i = 0; i < place.pawns.size(); i++)
			{
				sb.append(i == 0 ? "" : ",").append(place.pawns.get(i));
			}
			sb.append("],\"to\":").append(place.to == null ? "null" : "[" + place.to[0] + "," + place.to[1] + "," + place.to[2] + "]");
			sb.append(",\"spot\":\"").append(place.spot.replace("\\", "\\\\").replace("\"", "\\\"")).append("\",\"mob\":").append(place.mob);
			sb.append(",\"minLevel\":").append(place.minLevel).append(",\"maxLevel\":").append(place.maxLevel).append(",\"first\":").append(place.first).append(",\"last\":").append(place.last);
			if (place.freeze != null)
			{
				sb.append(",\"intention\":\"").append(place.freeze.intention()).append("\",\"skillRange\":").append(place.freeze.skillRange());
				sb.append(",\"targetDistance\":").append(place.freeze.targetDistance()).append(",\"visible\":").append(place.freeze.visible());
			}
			sb.append('}');
			comma = ",\n";
		}
		return sb.append("\n]}\n").toString();
	}
}
