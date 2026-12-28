// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.l2jmobius.gameserver.entity.Location;

/**
 * L2Hub: описание напарника-фантома из data/L2HubPhantoms.xml.<br>
 * Уровень у напарника не фиксирован: класс и шмот выбираются по уровню, до которого его подтягивают.
 */
public class PhantomTemplate
{
	/** Смены профессии: с какого уровня берётся следующий класс ветки. */
	private static final int[] CLASS_TIER_LEVELS =
	{
		20,
		40,
		76
	};

	public enum Role
	{
		HEALER,
		BUFFER,
		TANK,
		DAMAGE
	}

	/**
	 * Шмот одного грейда: надевается с minLevel. Ноль — слот пустой.
	 */
	public static class Gear
	{
		public record Piece(int itemId, int enchant)
		{
		}

		public final String grade;
		public final int minLevel;
		public final int rhand;
		public final int lhand;
		public final int head;
		public final int chest;
		public final int legs;
		public final int gloves;
		public final int feet;
		public final int shots;
		/** Бижутерия (Танатос, раздел 4.45): ожерелье, серьга и кольцо — серьги и кольца по две; рубаха. */
		public final int neck;
		public final int ear;
		public final int ring;
		public final int shirt;
		private final int _enchant;
		private final int _weaponEnchant;
		private final List<Piece> _extras;

		public Gear(String grade, int minLevel, int rhand, int lhand, int head, int chest, int legs, int gloves, int feet, int shots)
		{
			this(grade, minLevel, rhand, lhand, head, chest, legs, gloves, feet, shots, 0, 0, 0, 0);
		}

		public Gear(String grade, int minLevel, int rhand, int lhand, int head, int chest, int legs, int gloves, int feet, int shots, int neck, int ear, int ring, int shirt)
		{
			this(grade, minLevel, rhand, lhand, head, chest, legs, gloves, feet, shots, neck, ear, ring, shirt, 0, 0, List.of());
		}

		public Gear(String grade, int minLevel, int rhand, int lhand, int head, int chest, int legs, int gloves, int feet, int shots, int neck, int ear, int ring, int shirt, int enchant, int weaponEnchant, List<Piece> extras)
		{
			this.grade = grade;
			this.minLevel = minLevel;
			this.rhand = rhand;
			this.lhand = lhand;
			this.head = head;
			this.chest = chest;
			this.legs = legs;
			this.gloves = gloves;
			this.feet = feet;
			this.shots = shots;
			this.neck = neck;
			this.ear = ear;
			this.ring = ring;
			this.shirt = shirt;
			_enchant = enchant;
			_weaponEnchant = weaponEnchant;
			_extras = List.copyOf(extras);
		}

		/** Замена оружия того же грейда для охотника. Общий набор не меняется. */
		Gear withWeapon(int id)
		{
			return new Gear(grade, minLevel, id, lhand, head, chest, legs, gloves, feet, shots, neck, ear, ring, shirt, _enchant, _weaponEnchant, _extras);
		}

		public int[] items()
		{
			final int[] slots =
			{
				chest,
				legs,
				head,
				gloves,
				feet,
				rhand,
				lhand,
				neck,
				ear,
				ear,
				ring,
				ring,
				shirt
			};
			if (_extras.isEmpty())
			{
				return slots;
			}
			final int[] all = java.util.Arrays.copyOf(slots, slots.length + _extras.size());
			for (int i = 0; i < _extras.size(); i++)
			{
				all[slots.length + i] = _extras.get(i).itemId();
			}
			return all;
		}

		public int enchant(int itemId)
		{
			if (itemId == rhand)
			{
				return _weaponEnchant;
			}
			for (Piece extra : _extras)
			{
				if (extra.itemId() == itemId)
				{
					return extra.enchant();
				}
			}
			return _enchant;
		}
	}

	/**
	 * Тело Танатоса после смерти (раздел 4.45, «Новое тело»; решения автора 2026-10-25): тот же орк, а класс — сабкласс по своей ветке, комплект — свой.
	 * @param kit вид оружия и брони (набор генератора: dual, mage…) — в лог
	 * @param classes ветка саба: вторая профа (её даёт сабкласс), дальше — третья
	 * @param sets комплекты по возрастанию уровня: у хроник с S80 и S84 их несколько
	 */
	public record Body(String kit, int[] classes, List<Gear> sets)
	{
		Gear gear(int level)
		{
			return wearable(sets, level);
		}
	}

	private final String _name;
	private final Role _role;
	private final boolean _female;
	private final byte _face;
	private final byte _hairStyle;
	private final byte _hairColor;
	private final int[] _classes;
	private final Location _home;
	private final List<Gear> _gear;
	private final List<String> _aliases;
	private final boolean _hunter;
	private final boolean _reaper;
	private final float _social;
	private float _temper = 1;
	private float _risk = 1;
	private int _startLevel;
	private boolean _reserve;
	private List<Body> _bodies = List.of();
	private Profession _profession;
	/** Основной герой того же человека (раздел 4.188): характер берётся у него. */
	private volatile PhantomTemplate _person;

	record Profession(String key, String race, String group, String russian, String english)
	{
	}

	Profession getProfession()
	{
		return _profession;
	}

	void setPerson(PhantomTemplate person)
	{
		_person = person;
	}

	void setProfession(Profession profession)
	{
		_profession = profession;
	}

	public PhantomTemplate(String name, Role role, boolean female, byte face, byte hairStyle, byte hairColor, int[] classes, Location home, List<Gear> gear, String aliases, String kind, float social)
	{
		_name = name;
		_hunter = "hunter".equals(kind);
		_reaper = "reaper".equals(kind);
		_social = Math.max(0, social);
		final List<String> names = new ArrayList<>();
		names.add(name.toLowerCase());
		for (String alias : aliases.toLowerCase().replace('ё', 'е').split(";"))
		{
			if (!alias.isBlank())
			{
				names.add(alias.strip());
			}
		}
		_aliases = Collections.unmodifiableList(names);
		_role = role;
		_female = female;
		_face = face;
		_hairStyle = hairStyle;
		_hairColor = hairColor;
		_classes = classes;
		_home = home;
		final List<Gear> sorted = new ArrayList<>(gear);
		sorted.sort(Comparator.comparingInt(g -> g.minLevel));
		_gear = Collections.unmodifiableList(sorted);
	}

	public String getName()
	{
		return _name;
	}

	public Role getRole()
	{
		return _role;
	}

	/**
	 * @return {@code true} — охотник (этап 5): живёт сам, качается с 1 уровня ({@link PhantomHunterManager}); {@code false} — напарник, которого зовут через .buddy
	 */
	public boolean isHunter()
	{
		return _hunter;
	}

	/**
	 * @return {@code true} — Танатос (раздел 4.45, {@link PhantomThanatos}): не напарник и не охотник
	 */
	public boolean isReaper()
	{
		return _reaper;
	}

	/**
	 * @return общительность охотника — множитель шанса заговорить первым ({@link PhantomInitiative}): 1 — обычный, больше — болтун, меньше — замкнутый
	 */
	public float getSocial()
	{
		final PhantomTemplate person = _person;
		return person == null ? _social : person._social;
	}

	/**
	 * @return вспыльчивость охотника (патч 0037) — множитель шанса ответить «пнх» на предъяву за моба вместо «сорян»: 1 — обычный, больше — горячий, меньше — мягкий
	 */
	public float getTemper()
	{
		final PhantomTemplate person = _person;
		return person == null ? _temper : person._temper;
	}

	void setTemper(float temper)
	{
		_temper = Math.max(0, temper);
	}

	/**
	 * @return риск охотника («Разум 2.0», шаг 6, docs/MIND.md): меньше 1 — осторожный, больше 1 — рисковый, 1 — обычный ({@link #isCautious()}, {@link #isReckless()})
	 */
	public float getRisk()
	{
		final PhantomTemplate person = _person;
		return person == null ? _risk : person._risk;
	}

	void setRisk(float risk)
	{
		_risk = Math.max(0, risk);
	}

	/**
	 * @return стартовый уровень охотника-ветерана (раздел 4.52): новый персонаж рождается сразу этого уровня; 0 — как все, с 1-го
	 */
	public int getStartLevel()
	{
		return _startLevel;
	}

	void setStartLevel(int startLevel)
	{
		_startLevel = Math.max(0, startLevel);
	}

	/**
	 * @return запас «следующего поколения» (раздел 4.155): в мир входит только новичком жизненного цикла на место ушедшего насовсем; места в мире — таблица без запаса
	 */
	public boolean isReserve()
	{
		return _reserve;
	}

	void setReserve(boolean reserve)
	{
		_reserve = reserve;
	}

	/**
	 * @return осторожный: отдыхает и идёт в город раньше, спот берёт пониже, после двух смертей за час уходит на мобов слабее
	 */
	public boolean isCautious()
	{
		return getRisk() <= 0.75f;
	}

	/**
	 * @return рисковый: лезет на красных мобов, отдыхает и закупается поздно
	 */
	public boolean isReckless()
	{
		return getRisk() >= 1.25f;
	}

	/**
	 * @return имя и прозвища в нижнем регистре, «ё» заменена на «е»: по ним в чате понятно, к кому обращаются
	 */
	public List<String> getAliases()
	{
		return _aliases;
	}

	public boolean isFemale()
	{
		return _female;
	}

	public byte getFace()
	{
		return _face;
	}

	public byte getHairStyle()
	{
		return _hairStyle;
	}

	public byte getHairColor()
	{
		return _hairColor;
	}

	/**
	 * @return стартовый класс ветки (из него создаётся персонаж)
	 */
	public int getStartClassId()
	{
		return _classes[0];
	}

	/** Классы ветки по порядку профессий: по ним собирают второе окно ({@link PhantomSecondWindow}). */
	int[] getClasses()
	{
		return _classes.clone();
	}

	/**
	 * @param level уровень персонажа
	 * @return класс ветки, положенный на этом уровне
	 */
	public int getClassId(int level)
	{
		int tier = 0;
		while ((tier < CLASS_TIER_LEVELS.length) && (level >= CLASS_TIER_LEVELS[tier]))
		{
			tier++;
		}
		return _classes[Math.min(tier, _classes.length - 1)];
	}

	/**
	 * @param level уровень персонажа
	 * @return шмот самого высокого грейда, доступного на этом уровне, или {@code null}
	 */
	public Gear getGear(int level)
	{
		return wearable(_gear, level);
	}

	private static Gear wearable(List<Gear> sets, int level)
	{
		Gear result = null;
		for (Gear gear : sets)
		{
			if (gear.minLevel <= level)
			{
				result = gear;
			}
		}
		return result;
	}

	public List<Gear> getAllGear()
	{
		return _gear;
	}

	/**
	 * @return тела Танатоса после смерти ({@link Body}); у остальных фантомов — пусто
	 */
	public List<Body> getBodies()
	{
		return _bodies;
	}

	void setBodies(List<Body> bodies)
	{
		_bodies = List.copyOf(bodies);
	}

	boolean sameClasses(PhantomTemplate other)
	{
		return java.util.Arrays.equals(_classes, other._classes);
	}

	/** @return эта профессия — на его пути */
	boolean plays(int classId)
	{
		return java.util.Arrays.stream(_classes).anyMatch(own -> own == classId);
	}
	
	/** Он же, пока растёт ({@link PhantomOutcast}): обычный охотник, вещи — как у сверстника своего класса. */
	PhantomTemplate child(PhantomTemplate peer)
	{
		return new PhantomTemplate(_name, _role, _female, _face, _hairStyle, _hairColor, _classes, _home, peer._gear, "танатос;танат", "hunter", 1);
	}

	/** Он же, когда вырос раньше своих комплектов: до уровня {@code own} — вещи сверстника. */
	PhantomTemplate grown(PhantomTemplate peer, int own)
	{
		final List<Gear> gear = new ArrayList<>();
		peer._gear.stream().filter(one -> one.minLevel < own).forEach(gear::add);
		_gear.stream().filter(one -> one.minLevel >= own).forEach(gear::add);
		final PhantomTemplate grown = new PhantomTemplate(_name, _role, _female, _face, _hairStyle, _hairColor, _classes, _home, gear, "", "reaper", _social);
		grown.setBodies(_bodies);
		return grown;
	}

	/**
	 * @return точка у гейткипера Гирана: здесь появляется новый фантом, если его поднимают без GM рядом
	 */
	public Location getHome()
	{
		return _home;
	}
}
