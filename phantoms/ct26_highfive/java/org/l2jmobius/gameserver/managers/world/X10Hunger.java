// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import static org.l2jmobius.gameserver.managers.world.X10Text.text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.L2HubX10Config;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Race;
import org.l2jmobius.gameserver.entity.actor.enums.creature.Team;
import org.l2jmobius.gameserver.entity.item.Weapon;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.handler.IItemHandler;
import org.l2jmobius.gameserver.handler.ItemHandler;
import org.l2jmobius.gameserver.managers.InstanceManager;
import org.l2jmobius.gameserver.managers.ItemManager;
import org.l2jmobius.gameserver.managers.ItemsOnGroundManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomData;
import org.l2jmobius.gameserver.managers.phantom.PhantomManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomTemplate;
import org.l2jmobius.gameserver.managers.world.X10FarmEvent.Member;
import org.l2jmobius.gameserver.managers.world.X10FarmEvent.Room;
import org.l2jmobius.gameserver.managers.world.X10HungerRules.Slot;
import org.l2jmobius.gameserver.managers.world.X10HungerRules.Style;
import org.l2jmobius.gameserver.network.serverpackets.ExAutoSoulShot;
import org.l2jmobius.gameserver.network.serverpackets.ExShowScreenMessage;

/**
 * Голодные игры (docs/PHANTOMS.md, 4.235): все против всех в Колизее, своё снято, вещи лежат на земле, круг сжимается, последний победил.
 * Свои вещи из сумки не уходят: снимок надетого ({@link X10Keep}) лежит в базе, пользоваться можно только вещами арены, а их номера в мире не встречаются.
 * Запись, копии и возврат — общие ({@link X10FarmEvent}), все методы — под его замком.
 */
final class X10Hunger
{
	private static final Logger LOGGER = Logger.getLogger(X10Hunger.class.getName());
	/** Меньше — не игра. */
	private static final int MIN_PLAYERS = 4;
	private static final long PEACE = 15000;
	private static final long LOOT_PERIOD = 45000;
	/** Упавший лежит столько и уходит домой: ждать конца чужого боя незачем. */
	private static final long LIE = 4000;
	private static final int RADIUS = 1100;
	private static final int LAST_RADIUS = 200;
	private static final int PICK_RANGE = 70;

	private X10Hunger()
	{
	}

	static String entryError(Player player)
	{
		if (player.getLevel() < X10HungerRules.MIN_LEVEL)
		{
			return text("нужен уровень от ", "you need level ") + X10HungerRules.MIN_LEVEL;
		}
		if (player.hasSummon() || player.isMounted())
		{
			return text("сначала отзови слугу или питомца и спешься", "unsummon your servitor or pet and dismount first");
		}
		if (player.isTransformed())
		{
			return text("сначала сними превращение", "end your transformation first");
		}
		if (player.isCursedWeaponEquipped() || player.isCombatFlagEquipped())
		{
			return text("с таким оружием в руках нельзя", "not with that weapon in hand");
		}
		return player.isInventoryUnder80(false) ? "" : text("сумка заполнена больше чем на 80%", "your inventory is more than 80% full");
	}

	// ---------- Начало ----------

	static void begin(List<Player> humans) throws Exception
	{
		final List<Player> waiting = new ArrayList<>(humans);
		waiting.sort(Comparator.comparingInt(Player::getLevel));
		while (!waiting.isEmpty())
		{
			// В копии — один грейд и не больше девяти уровней разницы.
			final Player first = waiting.get(0);
			final int tier = X10HungerRules.tier(first.getLevel());
			final List<Player> group = new ArrayList<>();
			for (var iterator = waiting.iterator(); iterator.hasNext() && (group.size() < L2HubX10Config.HUNGER_ROOM);)
			{
				final Player player = iterator.next();
				if ((X10HungerRules.tier(player.getLevel()) != tier) || ((player.getLevel() - first.getLevel()) > 9))
				{
					break;
				}
				group.add(player);
				iterator.remove();
			}
			final int level = (int) Math.round(group.stream().mapToInt(Player::getLevel).average().orElse(first.getLevel()));
			if (L2HubX10Config.EVENT_HUNTERS)
			{
				World.getPlayers().stream().filter(hunter -> fits(hunter, level, tier)).sorted(Comparator.comparingInt(hunter -> Math.abs(hunter.getLevel() - level))).limit(L2HubX10Config.HUNGER_ROOM - group.size()).forEach(group::add);
			}
			// Без снимка в базе не раздеваем никого. Не набралось и так — снимков не делаем.
			final Map<Player, String> before = new HashMap<>();
			for (Player player : group.size() >= MIN_PLAYERS ? new ArrayList<>(group) : List.<Player> of())
			{
				before.put(player, X10Keep.saved(player));
				if (!X10Keep.take(player, true))
				{
					group.remove(player);
					X10Keep.forget(player, before.remove(player));
					X10FarmEvent.notice(player, text("Голодные игры: не вышло сохранить твои вещи, вход отменён.", "Hunger games: your gear could not be saved, entry cancelled."));
				}
			}
			if (group.size() < MIN_PLAYERS)
			{
				// С них ничего не сняли: возвращать нечего.
				before.forEach(X10Keep::forget);
				group.forEach(player -> X10FarmEvent.notice(player, text("Голодные игры отменены: не набралось и четверых твоего уровня.", "Hunger games cancelled: fewer than four of your level.")));
				continue;
			}
			open(group, level, tier);
		}
	}

	private static boolean fits(Player hunter, int level, int tier)
	{
		if ((Math.abs(hunter.getLevel() - level) > 5) || (X10HungerRules.tier(hunter.getLevel()) != tier) || !X10FarmEvent.availableHunter(hunter) || !entryError(hunter).isEmpty())
		{
			return false;
		}
		// Хилеру и бафферу одному на арене делать нечего.
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
		return (template != null) && (template.getRole() != PhantomTemplate.Role.HEALER) && (template.getRole() != PhantomTemplate.Role.BUFFER);
	}

	private static void open(List<Player> group, int level, int tier) throws Exception
	{
		final Room room = new Room(level);
		X10FarmEvent.ROOMS.add(room);
		// Драка без флагов и кармы, как на стадионе.
		room.instance.setPvP(true);
		room.entered = group.size();
		room.saidRadius = RADIUS;
		for (int n = 0; n < group.size(); n++)
		{
			final Player player = group.get(n);
			player.leaveParty();
			final double angle = (Math.PI * 2 * n) / group.size();
			X10FarmEvent.enter(player, room, X10FarmArenas.point(room.center, (int) (Math.cos(angle) * 800), (int) (Math.sin(angle) * 800), room.instance.getId()));
			final Member member = X10FarmEvent.MEMBERS.get(player.getObjectId());
			member.favourite = favourite(player);
			member.shots = Set.copyOf(player.getAutoSoulShot());
			X10Keep.strip(player);
			confine(player);
			player.setInvul(true);
			player.fullRestore();
			X10FarmEvent.notice(player, text("Голодные игры! Своё снято и вернётся после боя. Хватай вещи с земли, бой через ", "Hunger games! Your gear is off and comes back after the fight. Grab things from the ground, the fight starts in ") + (PEACE / 1000) + text(" сек.", " sec."));
		}
		scatter(room, tier, group.size() * 3);
		room.peaceUntil = X10FarmEvent.started + PEACE;
		room.nextLoot = room.peaceUntil + LOOT_PERIOD;
		LOGGER.info("X10Hunger: " + group.size() + " players of level " + level + ", tier " + tier + ".");
	}

	/** На арене работают только её вещи: свои не даёт ни надеть, ни выпить, ни выбросить {@link X10World#mayHandle}. */
	private static void confine(Player player)
	{
		player.disableAutoShotsAll();
		player.setTeam(Team.NONE);
		player.setOnSoloEvent(true);
	}

	/** Вернулся после обрыва: персонаж загружен заново, запреты — тоже. */
	static void rejoin(Member member)
	{
		confine(member.player);
		member.player.setInvul(System.currentTimeMillis() < member.room.peaceUntil);
	}

	private static Slot favourite(Player player)
	{
		final Weapon weapon = player.getActiveWeaponItem();
		if (weapon == null)
		{
			return null;
		}
		final boolean big = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_LHAND) == null;
		return switch (weapon.getItemType())
		{
			case SWORD, BLUNT -> big && (weapon.getBodyPart() == org.l2jmobius.gameserver.entity.item.enums.BodyPart.LR_HAND) ? Slot.BIG_SWORD : Slot.SWORD;
			case DAGGER, DUALDAGGER -> Slot.DAGGER;
			case DUALFIST, FIST -> Slot.FISTS;
			case POLE -> Slot.SPEAR;
			case DUAL -> Slot.DUALS;
			case RAPIER -> Slot.RAPIER;
			case ANCIENTSWORD -> Slot.ANCIENT_SWORD;
			default -> null;
		};
	}

	// ---------- Вещи ----------

	private static void scatter(Room room, int tier, int count)
	{
		final Player any = room.players.stream().filter(member -> !member.eliminated && member.player.isOnline()).map(member -> member.player).findFirst().orElse(null);
		if (any == null)
		{
			return;
		}
		final int radius = (int) (radius(System.currentTimeMillis()) * 0.9);
		for (int n = 0; n < count; n++)
		{
			final double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
			final double distance = radius * Math.sqrt(ThreadLocalRandom.current().nextDouble());
			drop(room, X10HungerRules.roll(tier, ThreadLocalRandom.current()), 1, X10FarmArenas.point(room.center, (int) (Math.cos(angle) * distance), (int) (Math.sin(angle) * distance), room.instance.getId()));
		}
	}

	private static void drop(Room room, int itemId, long count, Location at)
	{
		final Item item = ItemManager.createItem(ItemProcessType.NONE, itemId, count, null);
		item.setInstanceId(room.instance.getId());
		item.setDropTime(System.currentTimeMillis());
		item.spawnMe(at.getX(), at.getY(), at.getZ());
		// После перезапуска сервера арены нет, и вещам арены на земле делать нечего.
		ItemsOnGroundManager.getInstance().removeObject(item);
		room.loot.add(item);
	}

	/** Хук подбора: вещь уже поднята с земли. @return вещь арены, дальше с ней разбираемся сами */
	static boolean pickup(Player player, Item item)
	{
		if (!X10HungerRules.isEventItem(item.getId()))
		{
			return false;
		}
		final Member member = X10FarmEvent.MEMBERS.get(player.getObjectId());
		if ((member == null) || member.eliminated || (X10FarmEvent.kind != X10EventRules.Kind.HUNGER))
		{
			ItemManager.destroyItem(ItemProcessType.NONE, item, player, null);
			return true;
		}
		member.room.loot.remove(item);
		final Item got = player.getInventory().addItem(ItemProcessType.PICKUP, item, player, null);
		if (got == null)
		{
			ItemManager.destroyItem(ItemProcessType.NONE, item, player, null);
			return true;
		}
		wear(member, got);
		player.sendMessage(text("Найдено: ", "Found: ") + got.getTemplate().getName() + ".");
		X10Keep.refresh(player);
		return true;
	}

	/** Пустое место занимает сразу. Пешка ещё и меняет чужое оружие на привычное; живой решает сам. */
	private static void wear(Member member, Item item)
	{
		final Slot slot = X10HungerRules.slot(item.getId());
		final Player player = member.player;
		final int use = slot == null ? 0 : X10HungerRules.use(slot, style(player), member.favourite);
		if (use == 0)
		{
			return;
		}
		final Item worn = worn(player, slot);
		if (worn == null)
		{
			final Weapon weapon = player.getActiveWeaponItem();
			// Щит к двуручному снял бы оружие.
			if ((slot == Slot.SHIELD) && (weapon != null) && (weapon.getBodyPart() == org.l2jmobius.gameserver.entity.item.enums.BodyPart.LR_HAND))
			{
				return;
			}
			player.getInventory().equipItem(item);
		}
		else if (PhantomManager.getInstance().isPhantom(player) && (X10HungerRules.use(X10HungerRules.slot(worn.getId()), style(player), member.favourite) < use))
		{
			player.getInventory().equipItem(item);
		}
	}

	private static Item worn(Player player, Slot slot)
	{
		final int place = switch (slot)
		{
			case SHIELD -> Inventory.PAPERDOLL_LHAND;
			case HELMET -> Inventory.PAPERDOLL_HEAD;
			case GLOVES -> Inventory.PAPERDOLL_GLOVES;
			case BOOTS -> Inventory.PAPERDOLL_FEET;
			case HEAVY_CHEST, LIGHT_CHEST, ROBE_CHEST -> Inventory.PAPERDOLL_CHEST;
			case HEAVY_LEGS, LIGHT_LEGS, ROBE_LEGS -> Inventory.PAPERDOLL_LEGS;
			default -> Inventory.PAPERDOLL_RHAND;
		};
		final Item worn = player.getInventory().getPaperdollItem(place);
		return (worn != null) && (X10HungerRules.slot(worn.getId()) != null) ? worn : null;
	}

	private static Style style(Player player)
	{
		return player.getRace() == Race.KAMAEL ? Style.KAMAEL : player.isMageClass() ? Style.MAGE : Style.FIGHTER;
	}

	/** Бить чужое и пить чужое на арене нельзя: своя банка, автобанка и AutoUse проходят через этот же вопрос. */
	static boolean allowed(Item item)
	{
		return X10HungerRules.isEventItem(item.getId());
	}

	// ---------- Бой ----------

	private static int radius(long now)
	{
		return X10HungerRules.radius(now - X10FarmEvent.started, X10FarmEvent.duration(), RADIUS, LAST_RADIUS);
	}

	static boolean enemies(Member member, Member other)
	{
		return (other != null) && (other != member) && (other.room == member.room) && !other.eliminated && !other.player.isTeleporting() && (System.currentTimeMillis() >= member.room.peaceUntil);
	}

	static void tick(Room room, long now)
	{
		final int radius = radius(now);
		if ((room.saidRadius - radius) >= 200)
		{
			room.saidRadius = radius;
			alive(room).forEach(member -> X10FarmEvent.notice(member.player, text("Круг сжался. За краем горит!", "The ring has shrunk. It burns outside!")));
		}
		final double burn = X10HungerRules.burn(now - X10FarmEvent.started, X10FarmEvent.duration()) / 100.0;
		for (Member member : new ArrayList<>(room.players))
		{
			final Player player = member.player;
			if (member.eliminated)
			{
				if ((now - member.outAt) >= LIE)
				{
					leave(member, true, false);
				}
				continue;
			}
			if (!player.isOnline())
			{
				if (member.missingSince == 0)
				{
					member.missingSince = now;
				}
				else if ((now - member.missingSince) >= 30000)
				{
					out(member, null);
				}
				continue;
			}
			member.missingSince = 0;
			if (player.isDead())
			{
				out(member, null);
				continue;
			}
			if (player.isTeleporting())
			{
				continue;
			}
			if ((now >= room.peaceUntil) && player.isInvulSet())
			{
				player.setInvul(false);
				X10FarmEvent.notice(player, text("Бой!", "Fight!"));
			}
			// Сговорились — в одной пати друг друга не ударить, и бой не кончится.
			player.leaveParty();
			final int distance = (int) player.calculateDistance2D(room.center);
			if (distance > radius)
			{
				final double left = player.getCurrentHp() - (player.getMaxHp() * burn);
				if (left < 1)
				{
					player.doDie(null);
					continue;
				}
				player.setCurrentHp(left);
			}
			if (((now / 1000) % 5) == 0)
			{
				player.sendPacket(new ExShowScreenMessage(text("В живых: ", "Alive: ") + alive(room).size() + text(" · Убийств: ", " · Kills: ") + member.score.kills + text(" · Круг: ", " · Ring: ") + radius + (distance > radius ? text(" · НАЗАД К ЦЕНТРУ!", " · BACK TO THE CENTRE!") : ""), ExShowScreenMessage.TOP_CENTER, 6000, 0, false, false));
			}
		}
		if (alive(room).size() <= 1)
		{
			close(room, true);
			return;
		}
		if (now >= room.nextLoot)
		{
			room.nextLoot = now + LOOT_PERIOD;
			scatter(room, X10HungerRules.tier(room.level), alive(room).size());
		}
	}

	private static List<Member> alive(Room room)
	{
		return room.players.stream().filter(member -> !member.eliminated).toList();
	}

	static void died(Member victim, Player killer)
	{
		if ((victim == null) || victim.eliminated || (victim.player.getInstanceId() != victim.room.instance.getId()))
		{
			return;
		}
		final Member attacker = killer == null ? null : X10FarmEvent.MEMBERS.get(killer.getObjectId());
		out(victim, (attacker != victim) && (attacker != null) && (attacker.room == victim.room) ? attacker : null);
	}

	private record Found(int id, long count)
	{
	}

	/** Выбыл: вещи арены остаются лежать на его месте. */
	private static void out(Member member, Member killer)
	{
		if (member.eliminated)
		{
			return;
		}
		member.eliminated = true;
		member.outAt = System.currentTimeMillis();
		final Player player = member.player;
		player.setTarget(null);
		if (killer != null)
		{
			killer.score.kills++;
		}
		// Банки лежат стопкой: падает вся.
		final List<Found> found = player.getInventory().getItems().stream().filter(item -> X10HungerRules.isEventItem(item.getId())).map(item -> new Found(item.getId(), item.getCount())).toList();
		X10Keep.purge(player);
		for (Found item : found)
		{
			drop(member.room, item.id(), item.count(), X10FarmArenas.point(member.room.center, (player.getX() - member.room.center.getX()) + ThreadLocalRandom.current().nextInt(-60, 61), (player.getY() - member.room.center.getY()) + ThreadLocalRandom.current().nextInt(-60, 61), member.room.instance.getId()));
		}
		final String news = player.getName() + (killer == null ? text(" выбыл. В живых: ", " is out. Alive: ") : text(" убит, это ", " was killed by ") + killer.player.getName() + text(". В живых: ", ". Alive: ")) + alive(member.room).size();
		member.room.players.stream().filter(other -> other.player.isOnline()).forEach(other -> other.player.sendMessage(news));
	}

	// ---------- Поведение пешек ----------

	/** @return пешка занята делом арены: пьёт, бежит в круг или за вещью; иначе — драться */
	static boolean act(Player player)
	{
		final Member member = X10FarmEvent.MEMBERS.get(player.getObjectId());
		if ((member == null) || member.eliminated)
		{
			return true;
		}
		if (player.getCurrentHp() < (player.getMaxHp() * 0.5))
		{
			drink(player);
		}
		final Room room = member.room;
		if (player.calculateDistance2D(room.center) > (radius(System.currentTimeMillis()) * 0.9))
		{
			run(player, room.center);
			return true;
		}
		final boolean armed = player.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND) != null;
		// С оружием в руках за тряпками под чужим носом не бегает.
		final double danger = room.players.stream().filter(other -> enemies(member, other)).mapToDouble(other -> player.calculateDistance2D(other.player)).min().orElse(Double.MAX_VALUE);
		if (armed && (danger < 300))
		{
			return false;
		}
		Item nearest = null;
		double best = armed ? 600 : RADIUS * 2;
		for (Item item : room.loot)
		{
			final double distance = player.calculateDistance2D(item);
			if ((distance < best) && item.isSpawned() && wants(member, item, armed))
			{
				nearest = item;
				best = distance;
			}
		}
		if (nearest == null)
		{
			return false;
		}
		if (best > PICK_RANGE)
		{
			run(player, nearest.getLocation());
		}
		else
		{
			player.doPickupItem(nearest);
		}
		return true;
	}

	private static boolean wants(Member member, Item item, boolean armed)
	{
		final Slot slot = X10HungerRules.slot(item.getId());
		if (slot == null)
		{
			return armed;
		}
		final int use = X10HungerRules.use(slot, style(member.player), member.favourite);
		if ((use == 0) || (!armed && !slot.weapon() && (System.currentTimeMillis() >= member.room.peaceUntil)))
		{
			return false;
		}
		final Item worn = worn(member.player, slot);
		return (worn == null) || (X10HungerRules.use(X10HungerRules.slot(worn.getId()), style(member.player), member.favourite) < use);
	}

	private static void run(Player player, Location to)
	{
		if (!player.isMoving())
		{
			player.setRunning();
			player.getAI().setIntentionMoveTo(new Location(to.getX(), to.getY(), to.getZ()));
		}
	}

	private static void drink(Player player)
	{
		final Item potion = player.getInventory().getItemByItemId(X10HungerRules.POTION);
		if ((potion == null) || (player.getItemRemainingReuseTime(potion.getObjectId()) > 0))
		{
			return;
		}
		final IItemHandler handler = ItemHandler.getInstance().getHandler(potion.getEtcItem());
		if ((handler != null) && handler.onItemUse(player, potion, false) && (potion.getReuseDelay() > 0))
		{
			player.addTimeStampItem(potion, potion.getReuseDelay());
		}
	}

	// ---------- Конец ----------

	/** Копия закончилась: кто остался, получает своё и уходит. Повторный вызов ничего не делает. */
	static void close(Room room, boolean rewards)
	{
		if (room.closed)
		{
			return;
		}
		final List<Member> left = new ArrayList<>(alive(room));
		// Время вышло, а живых несколько: впереди тот, кто больше убил, при равенстве — у кого больше HP.
		left.sort(Comparator.comparingInt((Member member) -> member.score.kills).thenComparingDouble(member -> member.player.getCurrentHp() / Math.max(1, member.player.getMaxHp())).reversed());
		final Member winner = rewards && !left.isEmpty() ? left.get(0) : null;
		if (winner != null)
		{
			LOGGER.info("X10Hunger: " + winner.player.getName() + " (" + winner.player.getLevel() + ") wins with " + winner.score.kills + " kills.");
			room.players.stream().filter(member -> member.player.isOnline()).forEach(member -> member.player.sendMessage(text("Победитель голодных игр: ", "The winner of the hunger games: ") + winner.player.getName() + "."));
		}
		for (Member member : new ArrayList<>(room.players))
		{
			leave(member, rewards, member == winner);
		}
		room.closed = true;
		for (Item item : room.loot)
		{
			if (item.isSpawned())
			{
				item.decayMe();
				ItemManager.destroyItem(ItemProcessType.NONE, item, null, null);
			}
		}
		room.loot.clear();
		InstanceManager.getInstance().destroyInstance(room.instance.getId());
	}

	private static void leave(Member member, boolean rewards, boolean winner)
	{
		final Player current = World.getPlayer(member.player.getObjectId());
		if ((current != null) && current.isOnline())
		{
			member.player = current;
		}
		final Player player = member.player;
		member.room.players.remove(member);
		X10FarmEvent.MEMBERS.remove(player.getObjectId());
		try
		{
			player.abortAttack();
			player.abortCast();
			player.setTarget(null);
			player.setInvul(false);
			final long lasted = (member.outAt > 0 ? member.outAt : System.currentTimeMillis()) - X10FarmEvent.started;
			final double mobs = rewards ? X10HungerRules.mobs(lasted, L2HubX10Config.HUNGER_MOBS_PER_MINUTE, winner, L2HubX10Config.HUNGER_WINNER_FACTOR) : 0;
			final String result = (winner ? text("Голодные игры: ты победил! Убийств: ", "Hunger games: you won! Kills: ") : text("Голодные игры окончены. Убийств: ", "Hunger games are over. Kills: ")) + member.score.kills + ". "
				+ (rewards ? X10EventPay.grant(player, X10EventPayRules.capped(mobs, lasted, L2HubX10Config.EVENT_MOBS_PER_MINUTE), X10FarmEvent.source("hunger")) : text("Бой отменён без награды.", "The fight was cancelled without a reward."));
			player.getVariables().set("L2HubX10HungerResult", result);
			player.getVariables().storeMe();
			if (player.isOnline())
			{
				X10FarmEvent.notice(player, result);
			}
		}
		catch (RuntimeException e)
		{
			LOGGER.log(Level.WARNING, "X10Hunger: could not settle " + player.getObjectId(), e);
		}
		finally
		{
			// Вне игры — вернёт вход: снимок и место лежат в базе.
			if (player.isOnline())
			{
				X10FarmEvent.recover(player);
				for (int shot : member.shots)
				{
					final int available = org.l2jmobius.gameserver.managers.phantom.PhantomShotStock.restoreId(player, shot);
					if (available > 0)
					{
						player.addAutoSoulShot(available);
						player.sendPacket(new ExAutoSoulShot(available, 1));
					}
				}
			}
		}
	}

	static String number(double value)
	{
		return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
	}

	static String rules(Player player)
	{
		return X10Text.escape(player.getVariables().getString("L2HubX10HungerResult", "")) + "<br1>"
			+ text("Каждый сам за себя в отдельной копии Колизея (из пати выйдешь), до ", "Free for all in a private copy of the Coliseum (you will leave your party), up to ") + L2HubX10Config.HUNGER_ROOM + text(" участников одного грейда, места добирают пешки. Своё снаряжение снимается, бафы гаснут, банки и соски из сумки не работают: дерёшься тем, что поднял с земли. С упавшего падает всё найденное. Круг сжимается, за краем горит. Уровень от ", " participants of the same grade, pawns fill the places. Your gear comes off, buffs go out, potions and shots from your bag do not work: you fight with what you pick up. The fallen drop everything they found. The ring shrinks and it burns outside. Level from ") + X10HungerRules.MIN_LEVEL + ".<br1>"
			+ text("После боя, обрыва связи или перезапуска сервера всё как было: те же вещи надеты, те же бафы с тем же остатком времени.", "After the fight, a disconnect or a server restart everything is as it was: the same gear on, the same buffs with the same time left.") + "<br1>"
			+ text("Награда — адена и опыт за время на арене, как за ", "The reward is adena and experience for the time in the arena, as for ") + number(L2HubX10Config.HUNGER_MOBS_PER_MINUTE) + text(" обычного моба твоего уровня в минуту; победителю в ", " ordinary monsters of your level per minute; the winner gets ") + L2HubX10Config.HUNGER_WINNER_FACTOR + text(" раза больше.", " times more.") + "<br1>";
	}
}
