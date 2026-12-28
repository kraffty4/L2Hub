// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package org.l2jmobius.gameserver.managers.phantom;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import org.l2jmobius.commons.Clock;
import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.mechanics.skill.Skill;

/**
 * С карточкой класса и без неё: сколько обычных мобов пешка убивает в минуту на настоящем сервере.<br>
 * Аргументы: профессии через запятую, уровень (0 — у каждой свой), минут, пешек на профессию, solo или pair (по двое в пати одной профессии), файл «имя|профессия|уровень|надето|сумка» или «-».
 */
public class CardPace
{
	private static final long STEP = 50;
	private static final long TICK = 2000;
	private static final int MOBS = Integer.getInteger("mobs", 8);
	private static final long RESPAWN = Integer.getInteger("respawn", 15) * 1000L;
	/** Только места этого куска карты: его геодата должна лежать в папке стенда. */
	private static final String TILE = System.getProperty("tile");
	private static final int WIDE = Integer.getInteger("wide", 900);
	/** Серию без карточки пропустить: сравнивают карточки между собой. */
	private static final boolean ONLY = Boolean.getBoolean("only");
	/** Бычок и птичка — с этого уровня. */
	private static final int PET_LEVEL = 24;
	private static final int ICE_BOLT = 1184;
	private static final long DEATH = 60000;
	/** Во столько раз карточка ещё может отстать: меньше — уже не случайность. */
	private static final double LIMIT = 0.88;
	private static final int[] SLOTS = {Inventory.PAPERDOLL_RHAND, Inventory.PAPERDOLL_LHAND, Inventory.PAPERDOLL_HEAD, Inventory.PAPERDOLL_CHEST, Inventory.PAPERDOLL_LEGS, Inventory.PAPERDOLL_GLOVES, Inventory.PAPERDOLL_FEET};
	private static final PhantomHunterManager MANAGER = PhantomHunterManager.getInstance();
	private static Class<?> _type;
	private static Method _think;
	private static final Map<Integer, List<NpcTemplate>> KINDS = new TreeMap<>();

	/** Итог одного режима по всем пешкам профессии. */
	private static final class Total
	{
		final Map<String, Integer> casts = new TreeMap<>();
		final Map<String, Integer> time = new TreeMap<>();
		int kills;
		/** Трупы, с которых сняли спойл, и те, что с ним и исчезли. */
		int swept;
		int lost;
		int deaths;
		int samples;
		int busy;
		int frozen;
		long shots;
		long sips;
		double hp;
		double mp;
		long potions;

		double pace(int pawns, int minutes)
		{
			return kills / (double) (pawns * minutes);
		}
	}

	/** Кого играть: вещи — свои, из файла, или по грейду, как в лавке. */
	private record Person(PhantomTemplate template, int classId, int level, String wear, String bag)
	{
	}

	/** Пешка на своём месте, вокруг десяток обычных мобов. */
	private static final class Pawn
	{
		final Player player;
		final Object hunter;
		final HuntSpot spot;
		final Total total;
		final Random random;
		final Monster[] mobs = new Monster[MOBS];
		final long[] next = new long[MOBS];
		/** Мёртвые мобы со спойлом внутри: стал пуст — сняли. */
		final List<Monster> loot = new ArrayList<>();
		final long had;
		/** Хилок в сумке на прошлом шаге: выпитые считаем по одной, а выпавшие и купленные — нет. */
		long flasks;
		/** Ice Bolt стоял в очереди автобоя, а не нажат ради отхода. */
		boolean queued;
		final int level;
		/** Мобы на месте считает только ведущий. */
		final boolean field;
		int cast;
		long back;
		int stuck;
		int lastX;
		int lastY;
		long heal;
		int gone;

		Pawn(Person who, HuntSpot spot, Total total, int seed, boolean field) throws Exception
		{
			this.spot = spot;
			this.total = total;
			random = new Random(seed);
			final PhantomTemplate person = who.template;
			final int level = who.level;
			final String name = person.getName();
			player = StanceCircle.create(name, who.classId, level, spot.entry);
			if (who.wear == null)
			{
				dress(player, person);
			}
			else
			{
				for (String item : who.wear.split(","))
				{
					final String[] pair = item.split("\\+");
					wear(player, Integer.parseInt(pair[0]), Integer.parseInt(pair[1]));
				}
				for (String item : who.bag.split(","))
				{
					final String[] pair = item.split(":");
					player.addItem(ItemProcessType.REWARD, Integer.parseInt(pair[0]), Long.parseLong(pair[1]), null, false);
				}
			}
			// В пати ману пьют из банок на свои: с пустым кошельком замер решало бы, кому раньше выпала адена.
			player.addItem(ItemProcessType.REWARD, 57, 5000000, null, false);
			PhantomHunterOutfit.giveSupplies(player);
			player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
			final Constructor<?> constructor = _type.getDeclaredConstructor(PhantomTemplate.class, int.class);
			constructor.setAccessible(true);
			hunter = constructor.newInstance(person, 0);
			set("guest", true);
			set("spot", spot);
			set("level", level);
			set("spotSince", Clock.now);
			set("nextThink", Long.MAX_VALUE);
			StanceCircle.table(MANAGER, "_hunters").put(name.toLowerCase(), hunter);
			StanceCircle.table(PhantomManager.getInstance(), "_phantoms").put(player.getObjectId(), person);
			PhantomHunterOutfit.tune(player);
			had = shots();
			flasks = sips();
			this.level = level;
			this.field = field;
			for (int i = 0; field && (i < MOBS); i++)
			{
				spawn(i);
			}
		}

		void set(String field, Object value) throws Exception
		{
			final Field f = _type.getDeclaredField(field);
			f.setAccessible(true);
			f.set(hunter, value);
		}

		void spawn(int i)
		{
			final double angle = random.nextDouble() * Math.PI * 2;
			final double far = 300 + (random.nextDouble() * (WIDE - 300));
			final List<NpcTemplate> kinds = kinds(level);
			final Monster mob = new Monster(kinds.get(random.nextInt(kinds.size())));
			mob.setCurrentHpMp(mob.getMaxHp(), mob.getMaxMp());
			mob.setHeading(random.nextInt(65536));
			final int x = spot.entry.getX() + (int) (far * Math.cos(angle));
			final int y = spot.entry.getY() + (int) (far * Math.sin(angle));
			mob.spawnMe(x, y, GeoEngine.getInstance().getHeight(x, y, spot.entry.getZ()));
			mobs[i] = mob;
			next[i] = 0;
		}

		void tick() throws Exception
		{
			for (int i = 0; field && (i < MOBS); i++)
			{
				if ((mobs[i] != null) && mobs[i].isDead())
				{
					total.kills++;
					mobs[i] = null;
					next[i] = Clock.now + RESPAWN;
				}
				else if ((mobs[i] == null) && (Clock.now >= next[i]))
				{
					spawn(i);
				}
			}
			if (player.isDead())
			{
				// Погиб — минута на дорогу из города: иначе смерть лечила бы даром.
				if (back == 0)
				{
					total.deaths++;
					back = Clock.now + DEATH;
				}
				if (Clock.now < back)
				{
					return;
				}
				back = 0;
				player.doRevive();
				player.setCurrentHpMp(player.getMaxHp(), player.getMaxMp());
				PhantomHunterOutfit.tune(player);
			}
			// Бычок или птичка: у живых пешек они есть почти у всех, поэтому между боями те не сидят.
			if ((level >= PET_LEVEL) && (Clock.now >= heal) && (player.getCurrentHp() < (player.getMaxHp() * 0.7)))
			{
				heal = Clock.now + 6000;
				player.setCurrentHp(Math.min(player.getMaxHp(), player.getCurrentHp() + (player.getMaxHp() * 0.1)));
			}
			if (player.calculateDistance2D(spot.entry) > 3000)
			{
				gone++;
				player.teleToLocation(spot.entry, false);
				player.onTeleported();
				set("spot", spot);
			}
			// Город и сумка — не про бой.
			set("lastTown", Clock.now);
			final long now = Clock.now;
			_think.invoke(MANAGER, hunter, player, now);
			PhantomClassCards.settle(player, now);
		}

		void look()
		{
			for (int i = 0; field && (i < MOBS); i++)
			{
				if ((mobs[i] != null) && mobs[i].isDead() && mobs[i].isSweepActive() && !loot.contains(mobs[i]))
				{
					loot.add(mobs[i]);
				}
			}
			total.swept += loot.size();
			loot.removeIf(mob -> !mob.isSweepActive());
			total.swept -= loot.size();
			total.lost += loot.size();
			loot.removeIf(mob -> !mob.isSpawned());
			total.lost -= loot.size();
			final long left = sips();
			total.sips += Math.max(0, flasks - left);
			flasks = left;
			final int id = player.isCastingNow() ? PhantomCompat.castingSkillId(player) : 0;
			if ((id != cast) && (id != 0))
			{
				final Skill own = player.getKnownSkill(id);
				final Skill skill = own == null ? PhantomCompat.formSkill(player, id) : own;
				total.casts.merge(skill == null ? "#" + id : id != ICE_BOLT ? skill.getName() : skill.getName() + (queued ? " из очереди" : " на отход"), 1, Integer::sum);
			}
			cast = id;
			queued = player.getAutoUseSettings().getAutoSkills().contains(ICE_BOLT);
		}

		void sample()
		{
			total.samples++;
			total.busy += player.isInCombat() ? 1 : 0;
			total.hp += player.getCurrentHp() / player.getMaxHp();
			total.mp += player.getCurrentMp() / player.getMaxMp();
			final Monster target = (player.getTarget() instanceof Monster mob) && !mob.isDead() ? mob : null;
			final String what;
			if (player.isDead())
			{
				what = "мёртв";
			}
			else if (player.isSitting())
			{
				what = "сидит";
			}
			else if (player.isCastingNow())
			{
				what = target == null ? "баф" : "умение";
			}
			else if (player.isAttackingNow())
			{
				what = "удар";
			}
			else if (player.isMoving())
			{
				what = target == null ? "бег без цели" : player.calculateDistance2D(target) > 150 ? "подход" : "обход";
			}
			else
			{
				what = target == null ? "стоит без цели" : "стоит при цели";
			}
			total.time.merge(what, 1, Integer::sum);
			// Стоит, а моб далеко: дорога сорвалась. Секунда — ещё не беда, десять — застыл.
			stuck = (target != null) && !player.isSitting() && !player.isCastingNow() && !player.isAttackingNow() && (player.calculateDistance2D(target) > 150) && (Math.hypot(player.getX() - lastX, player.getY() - lastY) < 60) ? stuck + 1 : 0;
			if (stuck == 0)
			{
				lastX = player.getX();
				lastY = player.getY();
			}
			total.frozen += stuck >= 40 ? 1 : 0;
		}

		private long sips()
		{
			return List.of(1060, 1061, 1539, 1540).stream().mapToLong(id -> player.getInventory().getInventoryItemCount(id, -1)).sum();
		}

		private long shots()
		{
			return player.getAutoSoulShot().stream().mapToLong(id -> player.getInventory().getInventoryItemCount(id, -1)).sum();
		}

		void leave()
		{
			total.shots += had - shots();
			for (Monster mob : mobs)
			{
				if (mob != null)
				{
					mob.deleteMe();
				}
			}
			try
			{
				StanceCircle.table(MANAGER, "_hunters").remove(player.getName().toLowerCase());
				StanceCircle.table(PhantomManager.getInstance(), "_phantoms").remove(player.getObjectId());
			}
			catch (Exception e)
			{
				throw new IllegalStateException(e);
			}
			player.deleteMe();
			// Во второй серии зайдёт тёзка: по имени сервер нашёл бы этого, уже ушедшего, и в пати его не взяли бы.
			CharInfoTable.getInstance().removeName(player.getObjectId());
		}
	}

	private static void dress(Player player, PhantomTemplate person)
	{
		final PhantomTemplate.Gear gear = PhantomHunterOutfit.allowedGrades(player, person).getFirst();
		for (int slot : SLOTS)
		{
			final int id = PhantomHunterOutfit.itemFor(gear, slot);
			if (id > 0)
			{
				wear(player, id, 0);
			}
		}
		for (int id : player.getLevel() >= 61 ? new int[] {862, 862, 893, 893, 924} : new int[] {855, 855, 886, 886, 917})
		{
			wear(player, id, 0);
		}
	}

	private static void wear(Player player, int id, int enchant)
	{
		final Item item = player.addItem(ItemProcessType.REWARD, id, 1, enchant, null, false);
		if ((item != null) && item.isEquipable())
		{
			player.getInventory().equipItem(item);
		}
	}

	private static List<NpcTemplate> kinds(int level)
	{
		return KINDS.computeIfAbsent(level, key -> StanceCircle.usual(level - 3, level, true));
	}

	private static List<HuntSpot> spots(int level)
	{
		final List<HuntSpot> spots = new ArrayList<>();
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((spot.min >= (level - 5)) && (spot.min <= (level + 1)) && (spot.max >= (level - 1)) && !StanceCircle.water(spot) && ((TILE == null) || TILE.equals(((spot.entry.getX() >> 15) + 20) + "_" + ((spot.entry.getY() >> 15) + 18))))
			{
				spots.add(spot);
			}
		}
		return spots;
	}

	private static Total play(List<Person> people, int minutes, boolean pairs, boolean cards) throws Exception
	{
		PhantomHuntersConfig.HUNTER_CLASS_CARDS = cards;
		final Total total = new Total();
		final List<Pawn> pawns = new ArrayList<>();
		final List<HuntSpot> taken = new ArrayList<>();
		for (int i = 0; i < people.size(); i++)
		{
			final Person who = people.get(i);
			final boolean second = pairs && ((i % 2) == 1);
			if (!second)
			{
				taken.add(spots(who.level).stream().filter(spot -> taken.stream().allMatch(other -> Math.hypot(other.entry.getX() - spot.entry.getX(), other.entry.getY() - spot.entry.getY()) > ((TILE == null) ? 6000 : 2600))).findFirst().orElseThrow());
			}
			pawns.add(new Pawn(who, taken.getLast(), total, i, !second));
			if (second)
			{
				final Method invite = Arrays.stream(PhantomHunterParty.class.getDeclaredMethods()).filter(method -> method.getName().equals("invite") && (method.getParameterCount() == 5)).findFirst().orElseThrow();
				invite.setAccessible(true);
				invite.invoke(PhantomHunterParty.getInstance(), pawns.get(i - 1).player, pawns.get(i).player, null, Long.MAX_VALUE, false);
				if (!pawns.get(i).player.isInParty())
				{
					throw new IllegalStateException("в пати не вступил " + who.template.getName() + ": " + MANAGER.inviteRefusal(who.template, pawns.get(i - 1).player));
				}
			}
		}
		for (long t = 0; t < (minutes * 60000L); t += STEP)
		{
			for (int i = 0; i < pawns.size(); i++)
			{
				// Такты охотников разнесены, как на сервере: иначе все моменты боя попадали бы на одно и то же место такта.
				if ((t % TICK) == (((i * 250L) % TICK)))
				{
					pawns.get(i).tick();
				}
			}
			ThreadPool.live(STEP);
			for (Pawn pawn : pawns)
			{
				pawn.look();
				if ((t % 250) == 0)
				{
					pawn.sample();
				}
			}
		}
		pawns.forEach(Pawn::leave);
		ThreadPool.live(1000);
		return total;
	}

	private static String show(Map<String, Integer> all, double by, int limit)
	{
		return all.entrySet().stream().sorted(Map.Entry.<String, Integer> comparingByValue().reversed()).limit(limit).map(e -> String.format("%s %.1f", e.getKey(), e.getValue() / by)).collect(Collectors.joining(", "));
	}

	/** Середина списка по уровню: соседи близки, а к чужому по уровню пешка в пати не идёт. */
	private static List<Person> people(int classId, int level, int count, List<String> file)
	{
		final List<Person> all = new ArrayList<>();
		if (file == null)
		{
			PhantomData.getInstance().getHunters().stream().filter(person -> person.getClassId(level) == classId).limit(count).forEach(person -> all.add(new Person(person, classId, level, null, null)));
			return all;
		}
		for (String line : file)
		{
			final String[] parts = line.split("\\|", -1);
			final PhantomTemplate person = PhantomData.getInstance().getTemplate(parts[0]);
			if (parts[1].equals(String.valueOf(classId)) && (person != null) && person.isHunter())
			{
				all.add(new Person(person, classId, Integer.parseInt(parts[2]), parts[3], parts[4]));
			}
		}
		all.sort(Comparator.comparingInt(Person::level));
		final int skip = Math.max(0, all.size() - count) / 2;
		return all.subList(skip, Math.min(all.size(), skip + count));
	}

	public static void main(String[] args) throws Exception
	{
		Logger.getLogger("").setLevel(Level.SEVERE);
		StanceCircle.boot();
		_type = Class.forName(PhantomHunterManager.class.getName() + "$Hunter");
		_think = PhantomHunterManager.class.getDeclaredMethod("think", _type, Player.class, long.class);
		_think.setAccessible(true);
		final int level = Integer.parseInt(args[1]);
		final int minutes = Integer.parseInt(args[2]);
		final int count = Integer.parseInt(args[3]);
		final boolean pairs = args[4].equals("pair");
		final List<String> file = args[5].equals("-") ? null : Files.readAllLines(Path.of(args[5]));
		int worse = 0;
		for (String id : args[0].split(","))
		{
			// «2+30» — пати, где ведёт первый, а второй при нём.
			final String[] mix = id.split("\\+");
			final List<List<Person>> sides = new ArrayList<>();
			for (String side : mix)
			{
				sides.add(people(Integer.parseInt(side), level, count / mix.length, file));
			}
			final List<Person> people = new ArrayList<>();
			for (int i = 0; i < sides.getFirst().size(); i++)
			{
				for (List<Person> side : sides)
				{
					people.add(side.get(Math.min(i, side.size() - 1)));
				}
			}
			final Total off = ONLY ? new Total() : play(people, minutes, pairs, false);
			final Total on = play(people, minutes, pairs, true);
			final double before = off.pace(people.size(), minutes);
			final double after = on.pace(people.size(), minutes);
			worse += after < (before * LIMIT) ? 1 : 0;
			System.out.printf("класс %s, %s, пешек %d: мобов в минуту без карточки %.2f, с карточкой %.2f, разница %+.0f %%; собрано трупов в минуту %.2f → %.2f, пропало %d → %d; смертей %d → %d%n", id, pairs ? "по двое" : "один", people.size(), before, after, ((after / Math.max(0.01, before)) - 1) * 100, off.swept / (double) (people.size() * minutes), on.swept / (double) (people.size() * minutes), off.lost, on.lost, off.deaths, on.deaths);
			for (Total total : ONLY ? List.of(on) : List.of(off, on))
			{
				System.out.printf("   %s: застыл %.1f%%, сосок/мин %.0f, зелий %.2f, в бою %.0f%%, HP %.0f%% MP %.0f%%; время, %%: %s; каст/мин: %s%n", total == off ? "без" : " с ", (total.frozen * 100.0) / total.samples, total.shots / (double) (people.size() * minutes), total.sips / (double) (people.size() * minutes), (total.busy * 100.0) / total.samples, (total.hp * 100) / total.samples, (total.mp * 100) / total.samples, show(total.time, total.samples / 100.0, 9), show(total.casts, people.size() * minutes, 14));
			}
		}
		ThreadPool.ERRORS.stream().filter(e -> java.util.Arrays.stream(e.getStackTrace()).noneMatch(line -> line.getClassName().contains("SevenSigns"))).limit(2).forEach(Throwable::printStackTrace);
		System.exit(worse == 0 ? 0 : 1);
	}
}
