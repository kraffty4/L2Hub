// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.world;

import static org.l2jmobius.gameserver.managers.world.X10Text.text;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.L2HubX10Config;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.data.xml.NpcData;
import org.l2jmobius.gameserver.entity.actor.Attackable;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.actor.templates.NpcTemplate;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardRows;
import org.l2jmobius.gameserver.managers.phantom.PhantomCompat;
import org.l2jmobius.gameserver.managers.phantom.PhantomManager;
import org.l2jmobius.gameserver.mechanics.events.Containers;
import org.l2jmobius.gameserver.mechanics.events.EventType;
import org.l2jmobius.gameserver.mechanics.events.holders.actor.player.inventory.OnPlayerItemDrop;
import org.l2jmobius.gameserver.mechanics.events.listeners.ConsumerEventListener;
import org.l2jmobius.gameserver.mechanics.stats.Stat;
import org.l2jmobius.gameserver.mechanics.stats.functions.FuncMul;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/** Общие сервисы High Five при любых рейтах; x10 задаёт начальные настройки отдельных функций. */
public final class X10World
{
	private static final Logger LOGGER = Logger.getLogger(X10World.class.getName());
	private static final String CLOCK = "L2HubX10ActiveSeconds";
	private static volatile boolean enabled;
	private static long savedSeconds;
	private static long startedNanos;
	private static long lastSave;
	private static boolean clockStopped;
	private static volatile boolean hasPlayers;
	private static boolean dropsWatched;

	static synchronized void start()
	{
		L2HubX10Config.load();
		// Свои герои под ИИ (раздел 4.198): команды нужны при любых рейтах, внутри свой ключ.
		org.l2jmobius.gameserver.managers.phantom.PhantomAlts.start();
		if (!dropsWatched)
		{
			// Брошенное живым на землю — подарок герою, а не добыча ИИ (раздел 4.250).
			dropsWatched = true;
			Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_PLAYER_ITEM_DROP, (OnPlayerItemDrop event) -> org.l2jmobius.gameserver.managers.phantom.PhantomGuests.dropped(event.getPlayer(), event.getItem()), org.l2jmobius.gameserver.managers.phantom.PhantomGuests.class));
		}
		// Общие сервисы доступны при любых рейтах; события, задания и фарм имеют свои флаги.
		if (enabled || clockStopped || !X10Economy.start()) { return; }
		savedSeconds = GlobalVariablesManager.getInstance().getLong(CLOCK, 0);
		startedNanos = System.nanoTime();
		enabled = true;
		try
		{
			X10FarmEvent.start();
		}
		catch (RuntimeException e)
		{
			enabled = false;
			LOGGER.log(Level.SEVERE, "X10 startup failed; keeping the original daily system", e);
			return;
		}
		PhantomCompat.addAttackableKillListener(X10World.class, X10World::kill);
		Containers.Global().addListener(new ConsumerEventListener(Containers.Global(), EventType.ON_PLAYER_ITEM_DROP, (OnPlayerItemDrop event) -> X10Contracts.discarded(event.getItem()), X10World.class));
		X10FarmSpots.start();
		X10PlayerTools.start();
		VoicedCommandHandler.getInstance().registerHandler(new IVoicedCommandHandler()
		{
			@Override
			public String[] getCommandList()
			{
				return new String[] {"events", "boon"};
			}

			@Override
			public boolean onCommand(String command, Player player, String params)
			{
				if (command.equals("boon"))
				{
					player.sendMessage(X10FarmEvent.boon(player, params == null ? "" : params));
					return true;
				}
				show(player, params == null ? "" : params);
				return true;
			}
		});
		ThreadPool.scheduleAtFixedRate(X10World::tick, 10000, 10000);
		LOGGER.info("X10 world enabled: wallet ready; battle events=" + L2HubX10Config.EVENTS_ENABLED + ", contracts=" + L2HubX10Config.CONTRACTS_ENABLED + ", ordinary coin drop=" + L2HubX10Config.COIN_DROP_ENABLED);
	}

	public static boolean enabled()
	{
		return enabled;
	}

	public static boolean contractsEnabled() { return enabled && L2HubX10Config.CONTRACTS_ENABLED; }

	/** Окно обмена магазина коинов/стиля: покупку проводит кошелёк, а не списание предметов-валют. */
	public static boolean isShopList(int listId)
	{
		return enabled && X10Economy.isShopList(listId);
	}

	public static void shopBuy(Player player, int itemId, long amount)
	{
		player.sendMessage(X10Economy.buy(player, itemId, amount));
	}

	/** Коинов за одну «медаль» награды PvP-боя: 7-минутный бой даёт столько же, сколько ивент x10 (4 × 25 = 100). Самих медалей при x10 нет. */
	public static final int MEDAL_COINS = 25;

	/** Награда PvP-ивента (TvT, DM, CtF) при x10: коины сразу в кошелёк. */
	public static void pvpReward(Player player, int medals)
	{
		if (player == null || medals <= 0) { return; }
		final long coins = (long) medals * MEDAL_COINS;
		final String source = "pvp:" + player.getObjectId() + ":" + UUID.randomUUID();
		final int paid = X10Economy.credit(player, coins, 0, source);
		if (paid == 1)
		{
			player.sendMessage(text("Награда за PvP-бой: +", "PvP fight reward: +") + coins + text(" коинов.", " Coins."));
		}
		else if (paid < 0)
		{
			X10Economy.owe(player, coins, 0, source);
		}
	}

	/** Открыть окно обмена раздела магазина за коины/жетоны (с доски Alt+B). */
	public static void openShop(Player player, String category)
	{
		if (enabled) { X10Economy.open(player, category); }
	}

	public static boolean isAutoPlayToggle(int itemId)
	{
		return enabled && itemId == X10PlayerTools.AUTOPLAY_ITEM;
	}

	public static void autoPlay(Player player, boolean on)
	{
		X10PlayerTools.autoPlay(player, on);
	}

	/** Клиент после ShortcutInit гасит свечение ярлыков; вернуть свечение автобоя, если бой идёт. */
	public static void refreshAutoPlayGlow(Player player)
	{
		if (enabled && player != null) { X10PlayerTools.refreshGlow(player); }
	}

	/** Магазин стиля: аура героя только для вида. */
	public static boolean heroAura(Player player)
	{
		return enabled && X10Style.heroAura(player);
	}

	/** Магазин стиля: видимая заточка оружия (свечение), реальная заточка и статы не меняются. */
	public static int enchantEffect(Player player)
	{
		return enabled ? X10Style.enchantEffect(player) : player.getEnchantEffect();
	}

	static long activeSeconds()
	{
		return savedSeconds + Math.max(0, (System.nanoTime() - startedNanos) / 1000000000L);
	}

	/** Shutdown сразу после этого запишет все переменные одним вызовом storeMe до закрытия базы. */
	public static synchronized void prepareClockForShutdown()
	{
		if (enabled && !clockStopped)
		{
			GlobalVariablesManager.getInstance().set(CLOCK, activeSeconds());
		}
		clockStopped = true;
	}

	// Общая блокировка с остановкой не даёт запоздавшему тику или событию повторить запись.
	static synchronized void saveClock()
	{
		if (enabled && !clockStopped)
		{
			GlobalVariablesManager.getInstance().set(CLOCK, activeSeconds());
			GlobalVariablesManager.getInstance().storeMe();
		}
	}

	private static void tick()
	{
		try
		{
			hasPlayers = World.getPlayers().stream().anyMatch(X10World::livePlayer);
			for (Player player : World.getPlayers())
			{
				if (player.isOnline())
				{
					X10FarmEvent.recover(player);
				}
				if (player.isOnline() && !PhantomManager.getInstance().isPhantom(player))
				{
					X10Contracts.notifyUnlock(player);
					X10Economy.syncInventory(player);
					X10Contracts.visit(player);
					if (System.currentTimeMillis() - lastSave > 60000)
					{
						X10Contracts.refreshDailyCount(player);
						player.getVariables().storeMe();
					}
				}
			}
			if (System.currentTimeMillis() - lastSave > 60000)
			{
				saveClock();
				lastSave = System.currentTimeMillis();
			}
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, "X10 world tick failed", e);
		}
	}

	private static List<Player> nearby(Player player)
	{
		final List<Player> result = new ArrayList<>();
		for (Player member : player.isInParty() ? player.getParty().getMembers() : List.of(player))
		{
			if (member.isOnline() && !member.isAlikeDead() && (member.getInstanceId() == player.getInstanceId()) && (member.calculateDistance3D(player) <= 1500))
			{
				result.add(member);
			}
		}
		return result;
	}

	private static void kill(Player killer, Attackable mob)
	{
		if (!enabled || (killer == null) || (mob == null) || !mob.isMonster() || mob.getVariables().getBoolean("L2HubX10Event", false))
		{
			return;
		}
		final List<Player> party = nearby(killer);
		for (Player member : party)
		{
			if ((member.getInstanceId() == mob.getInstanceId()) && (member.calculateDistance3D(mob) <= 1500))
			{
				X10Contracts.kill(member, mob, party.size() > 1);
			}
		}
		if (!L2HubX10Config.COIN_DROP_ENABLED || (!hasPlayers && !livePlayer(killer)) || mob.isRaid() || mob.getTemplate().getExp() <= 0 || (ThreadLocalRandom.current().nextInt(10000) >= L2HubX10Config.DROP_CHANCE))
		{
			return;
		}
		party.removeIf(player -> (mob.getLevel() < player.getLevel() - 5) || (player.calculateDistance3D(mob) > 1500));
		if (!party.isEmpty())
		{
			final Player recipient = party.get(ThreadLocalRandom.current().nextInt(party.size()));
			if (X10Economy.credit(recipient, 1, 0, "loot:" + UUID.randomUUID()) == 1)
			{
				recipient.sendMessage(text("Найдена монета ивентов. Кошелёк и описание — Alt+B → Ивенты.", "You found an Event Coin. Wallet and details: Alt+B → Events."));
			}
		}
	}

	private static boolean livePlayer(Player player)
	{
		return player.isOnline() && !PhantomManager.getInstance().isPhantom(player) && (player.getClient() != null) && !player.getClient().isDetached() && !player.isInOfflineMode();
	}

	/** Врезка H5 передаёт точный прирост стека; покупки и склад поручения не продвигают. */
	public static void itemObtained(Player player, ItemProcessType process, int itemId, long count)
	{
		org.l2jmobius.gameserver.managers.phantom.PhantomGuests.received(player, process, itemId, count);
		if (player != null && itemId == 57 && count > 0 && (process == ItemProcessType.LOOT || process == ItemProcessType.SWEEP)) { X10PlayerTools.earnedAdena(player, count); }
		// Коины с земли (например, награда чемпиона): рюкзак лишь отражает кошелёк, поэтому поднятое сразу зачисляем в кошелёк.
		if (player != null && itemId == X10Economy.COIN_ITEM && count > 0 && (process == ItemProcessType.LOOT || process == ItemProcessType.PICKUP) && !PhantomManager.getInstance().isPhantom(player))
		{
			// Кошелёк молчит или мир поднялся без него: поднятое ждёт зачисления, а не срезается по кошельку.
			final String source = "pickup:" + UUID.randomUUID();
			if (!enabled || (X10Economy.change(player.getObjectId(), count, 0, source, false) < 0)) { X10Economy.owe(player, count, 0, source); }
			else { X10PlayerTools.earned(player, count, 0); } // отложенное посчитает само зачисление
		}
		if (!contractsEnabled() || (player == null))
		{
			return;
		}
		try
		{
			if (process == ItemProcessType.CRAFT)
			{
				X10Contracts.obtained(player, process, itemId, count);
			}
			// Поднятое с земли: в пати — LOOT, у одиночки — PICKUP.
			else if ((process == ItemProcessType.SWEEP) || (((process == ItemProcessType.LOOT) || (process == ItemProcessType.PICKUP)) && !X10Contracts.wasDiscarded(itemId, count)))
			{
				for (Player member : nearby(player))
				{
					X10Contracts.obtained(member, process, itemId, count);
				}
			}
		}
		catch (Exception e)
		{
			// Дополнение не должно сорвать штатное получение предмета или крафт.
			LOGGER.log(Level.WARNING, "X10 item progress failed", e);
		}
	}

	public static boolean farmHerbPickup(Player player, org.l2jmobius.gameserver.entity.item.instance.Item item) { return X10FarmEvent.pickupHerb(player,item) || X10FarmEvent.pickupLoot(player, item); }

	/** Перед PvP-ивентом и ивентом x10: запомнить бафы живого (docs/PHANTOMS.md, 4.235). */
	public static void keep(Player player)
	{
		if (enabled) { X10Keep.take(player, false); }
	}

	/** После ивента: бафы как были. Кто вышел посреди боя, получит их сам после входа. */
	public static void giveBack(Player player)
	{
		if (enabled && player.isOnline() && !player.isOnEvent()) { X10Keep.giveBack(player); }
	}

	/** Банка разрешена на PvE-площадках; на голодных играх — только найденная. */
	public static boolean eventPotion(Player player, org.l2jmobius.gameserver.entity.item.instance.Item item)
	{
		return inPveEvent(player) && (!hungry(player) || X10Hunger.allowed(item));
	}

	/** Врезка в сумку: на голодных играх свои вещи нельзя ни надеть, ни снять, ни отдать, ни уничтожить. */
	public static boolean mayHandle(Player player, int itemId)
	{
		return X10HungerRules.isEventItem(itemId) || !hungry(player);
	}

	public static void selfTest(List<Player> online)
	{
		ThreadPool.execute(() -> X10EventSelfTest.run(online));
	}

	/** Персонаж дерётся на голодных играх. */
	public static boolean hungry(Player player)
	{
		return enabled && X10FarmEvent.hungry(player);
	}

	/** Дела пешки на голодных играх, кроме драки. */
	public static boolean forage(Player player)
	{
		return X10FarmEvent.forage(player);
	}
	public static double farmDamage(org.l2jmobius.gameserver.entity.actor.Creature attacker, org.l2jmobius.gameserver.entity.actor.Creature target, double damage, boolean dot) { return X10FarmEvent.farmDamage(attacker,target,damage,dot); }

	public static boolean defenceEliminated(Player player) { return X10FarmEvent.eliminated(player); }

	public static boolean inPveEvent(Player player)
	{
		return enabled && X10FarmEvent.contains(player);
	}

	public static java.util.List<Player> pveAllies(Player player, int range)
	{
		return enabled ? X10FarmEvent.allies(player, range) : java.util.List.of();
	}

	public static boolean pveEnemy(Player player, org.l2jmobius.gameserver.entity.actor.Creature target)
	{
		return enabled && X10FarmEvent.enemy(player, target);
	}

	public static org.l2jmobius.gameserver.entity.actor.Creature pveTarget(Player player)
	{
		return X10FarmEvent.target(player);
	}

	public static void showContracts(Player player, boolean weekly, String params)
	{
		if (!contractsEnabled()) { player.sendMessage(text("Поручения выключены в настройках Хаба.", "Contracts are disabled in Hub settings.")); return; }
		org.l2jmobius.gameserver.handler.CommunityBoardHandler.getInstance().handleParseCommand("_bbshubevents " + (weekly ? "weekly" : "daily") + (params == null || params.isBlank() ? "" : " " + params), player);
	}

	/** Ближайший ивент x10: имя страницы ({@code _bbshubevents <id>}), старт, открыта ли запись, записан ли игрок. */
	public record Upcoming(String id, String title, long start, boolean open, boolean joined) { }

	public static Upcoming upcoming(Player player)
	{
		return enabled ? X10FarmEvent.upcoming(player) : null;
	}

	/** null оставляет существующему обработчику TvT, DM и CtF его команды. */
	public static String board(Player player, String[] args)
	{
		if (!enabled)
		{
			if (args.length > 1 && args[1].equals("spots")) { return text("Фарм-споты доступны при включённых дополнениях High Five x10.", "Farming areas require the High Five x10 additions to be enabled."); }
			return null;
		}
		final String action = args.length > 1 ? args[1] : "";
		if (SetHolder.LEGACY.contains(action))
		{
			return null;
		}
		return fragment(player, args.length > 1 ? java.util.Arrays.copyOfRange(args, 1, args.length) : new String[0], "bypass _bbshubevents", 520);
	}

	public static String farmSpots(Player player, String[] args)
	{
		return X10FarmSpots.html(player, args.length > 0 && args[0].startsWith("_bbs") ? java.util.Arrays.copyOfRange(args, 1, args.length) : args, "bypass _bbshubfarm", 520);
	}

	private static void show(Player player, String params)
	{
		org.l2jmobius.gameserver.handler.CommunityBoardHandler.getInstance().handleParseCommand("_bbshubevents" + (params == null || params.isBlank() ? "" : " " + params), player);
	}

	/** Доска по вкладкам ({@code HunterBoardTabs}): те же страницы, но каждое дело в своей карточке ({@link PhantomBoardRows}). */
	private static String tabbed(Player player, String[] args, String prefix)
	{
		final String action = args.length > 0 ? args[0] : "";
		final boolean weekly = action.equals("weekly");
		final StringBuilder out = new StringBuilder(PhantomBoardRows.tabs(List.of(new PhantomBoardRows.Act(text("Ивенты", "Events"), prefix), new PhantomBoardRows.Act(text("На день", "Daily"), prefix + " daily"), new PhantomBoardRows.Act(text("На неделю", "Weekly"), prefix + " weekly"),
			new PhantomBoardRows.Act(text("Валюты", "Currency"), prefix + " coins"), new PhantomBoardRows.Act(text("Магазин", "Shop"), prefix + " shop")), prefix + (java.util.Set.of("daily", "weekly", "coins", "shop").contains(action) ? " " + action : action.equals("buy") || action.equals("style") ? " shop" : "")));
		if (action.equals("daily") || weekly)
		{
			if (!contractsEnabled())
			{
				return out.append(PhantomBoardRows.article(text("Поручения выключены в настройках Хаба.", "Contracts are disabled in Hub settings."))).toString();
			}
			return out.append(PhantomBoardRows.said(X10Text.escape(X10Contracts.action(player, weekly, args, 1)))).append(X10Contracts.tabbed(player, weekly, page(args), prefix + " " + action)).toString();
		}
		if (action.equals("spots"))
		{
			return out.append(PhantomBoardRows.sheet(X10FarmSpots.html(player, args, prefix, 520))).toString();
		}
		if (action.equals("coins"))
		{
			return out.append(X10Economy.wallet(player)).append(PhantomBoardRows.article(X10Economy.help())).toString();
		}
		if (EVENT_PAGES.containsKey(action))
		{
			final X10EventRules.Kind requested = EVENT_PAGES.get(action);
			return out.append(args.length > 1 ? PhantomBoardRows.said(X10Text.escape(X10FarmEvent.action(player, args[1], requested))) : "").append(PhantomBoardRows.article(X10FarmEvent.html(player, prefix, requested))).toString();
		}
		if (action.equals("style") && X10Style.known(args))
		{
			return out.append(PhantomBoardRows.sheet(X10Style.page(player, args, prefix).replace("<td width=130>", "<td width=125>").replace("cellspacing=4", "cellspacing=2"))).toString();
		}
		if (action.equals("shop") || action.equals("buy") || action.equals("style"))
		{
			if (action.equals("shop") && args.length > 2 && args[1].equals("open"))
			{
				X10Economy.open(player, args[2]);
			}
			return out.append(X10Economy.tabbed(player, prefix)).toString();
		}
		final List<PhantomBoardRows.Act> more = new ArrayList<>();
		more.add(new PhantomBoardRows.Act(text("Арены TvT, DM и CtF", "TvT, DM and CtF arenas"), "_bbshubevents legacy"));
		if (PhantomManager.caravans())
		{
			more.add(new PhantomBoardRows.Act(text("Караван между городами", "Caravan between towns"), "_bbshubcaravan"));
		}
		final List<PhantomBoardRows.Event> events = X10FarmEvent.cards(player, prefix);
		return out.append(X10Economy.wallet(player)).append(events.isEmpty() ? PhantomBoardRows.article(text("Ивенты x10 сейчас выключены.", "The x10 events are turned off right now.")) : PhantomBoardRows.events(events)).append(PhantomBoardRows.foot(more, 200)).toString();
	}

	private static String fragment(Player player, String[] args, String prefix, int width)
	{
		if (PhantomBoardRows.on())
		{
			return tabbed(player, args, prefix);
		}
		final String action = args.length > 0 ? args[0] : "";
		final StringBuilder out = new StringBuilder("<table width=").append(width).append(" cellpadding=0 cellspacing=0><tr><td align=left>").append(navigation(prefix)).append("<br>");
		if (action.equals("daily") || action.equals("weekly"))
		{
			// L2Hub: таблицу фрагмента закрыть и здесь — открытая ломала разметку доски, клиент дорисовывал пустые части ShowBoard как «nullnull».
			if (!contractsEnabled()) { return out.append(text("Поручения выключены в настройках Хаба.", "Contracts are disabled in Hub settings.")).append("</td></tr></table>").toString(); }
			final boolean weekly = action.equals("weekly");
			final String message = X10Contracts.action(player, weekly, args, 1);
			if (!message.isEmpty())
			{
				out.append("<font color=\"LEVEL\">").append(X10Text.escape(message)).append("</font><br>");
			}
			out.append(X10Contracts.html(player, weekly, page(args), prefix + " " + action, width));
		}
		else if (action.equals("spots"))
		{
			// Карточки доски шире столбца этой страницы: свой ряд, а не ячейка.
			return navigation(prefix) + "<br>" + X10FarmSpots.html(player, args, prefix, width);
		}
		else if (action.equals("coins"))
		{
			out.append(X10Economy.balances(player)).append("<br><br>").append(X10Economy.help());
		}
		else if (EVENT_PAGES.containsKey(action))
		{
			final X10EventRules.Kind requested = EVENT_PAGES.get(action);
			if (args.length > 1)
			{
				out.append("<font color=\"LEVEL\">").append(X10Text.escape(X10FarmEvent.action(player, args[1], requested))).append("</font><br>");
			}
			out.append(X10FarmEvent.html(player, prefix, requested));
		}
		else if (action.equals("style"))
		{
			out.append(X10Style.page(player, args, prefix));
		}
		else if (action.equals("shop") || action.equals("buy"))
		{
			if (action.equals("shop") && args.length > 2 && args[1].equals("open"))
			{
				X10Economy.open(player, args[2]);
			}
			out.append(X10Economy.shop(player, prefix));
		}
		else
		{
			out.append("<font color=\"LEVEL\">").append(text("Ивенты", "Events")).append("</font><br1>")
				.append(X10Economy.balances(player)).append("<br><br>")
				.append(text("Здесь — события, поручения и магазин заработанных в игре монет.", "Events, contracts and a shop for currency earned in game.")).append("<br><br>")
				.append(text("Часы мира: ", "Active world time: ")).append(activeSeconds() / 3600).append(text(" ч. Прогресс сохраняется после перезапуска.", " hours. Progress survives server restarts.")).append("<br><br>")
				.append(X10FarmEvent.html(player, prefix)).append("<br><br>")
				.append("<font color=\"AFAFAF\">").append(text("Отдельные бои игроков против игроков:", "Separate player-versus-player formats:")).append("</font><br1>")
				.append(X10Text.button(text("PvP-арены · TvT / DM / CtF", "PvP arenas · TvT / DM / CtF"), "bypass _bbshubevents legacy", 260));
		}
		return out.append("</td></tr></table>").toString();
	}

	private static final java.util.Map<String, X10EventRules.Kind> EVENT_PAGES = java.util.Arrays.stream(X10EventRules.Kind.values()).collect(java.util.stream.Collectors.toMap(kind -> kind.name().toLowerCase(java.util.Locale.ROOT), kind -> kind));

	private static String navigation(String prefix)
	{
		return (PhantomManager.caravans() ? "<a action=\"bypass _bbshubcaravan\">" + text("Караван между городами", "Caravan between towns") + "</a><br1>" : "") + X10Text.tabs(new String[] {text("Ивенты", "Events"), text("Ежедневные", "Daily"), text("Недельные", "Weekly"), text("Валюты", "Currency"), text("Магазин", "Shop")},
			new String[] {prefix, prefix + " daily", prefix + " weekly", prefix + " coins", prefix + " shop"}, 520);
	}

	static String teleportError(Player player)
	{
		if (player.isAlikeDead() || PhantomCompat.holdsFlag(player) || player.isInCombat() || player.isCastingNow() || player.isInDuel() || player.isInOlympiadMode() || PhantomCompat.olympiadRegistered(player) || player.isOnEvent() || player.isRegisteredOnEvent() || player.isInStoreMode() || player.isFishing() || player.isInInstance() || player.isInSiege() || player.isInsideZone(ZoneId.SIEGE) || player.isInsideZone(ZoneId.PVP) || (player.getPvpFlag() > 0) || (PhantomCompat.karma(player) > 0) || player.isCursedWeaponEquipped() || player.isJailed())
		{
			return text("Телепорт сейчас закрыт: закончи бой, событие или другое занятие.", "Teleport is unavailable: finish your combat, event or other activity first.");
		}
		return "";
	}

	static String teleport(Player player, Location location, boolean fee)
	{
		final String blocked = teleportError(player);
		if (!blocked.isEmpty())
		{
			return blocked;
		}
		final int price = fee && (player.getLevel() > PlayerConfig.MAX_FREE_TELEPORT_LEVEL) ? L2HubWorldConfig.WORLD_DAILY_TELEPORT_FEE : 0;
		if ((price > 0) && !PhantomCompat.reduceAdena(player, ItemProcessType.FEE, price, player, true))
		{
			return text("На телепорт нужно адены: ", "Teleport requires adena: ") + price;
		}
		player.teleToLocation(location, true);
		return "";
	}

	private static String[] words(String params)
	{
		return params == null || params.isBlank() ? new String[0] : params.strip().split("\\s+");
	}

	private static int number(String[] args, int index)
	{
		try
		{
			return Integer.parseInt(args[index]);
		}
		catch (RuntimeException e)
		{
			return 0;
		}
	}

	private static int page(String[] args)
	{
		return args.length > 1 ? Math.max(0, number(args, args.length - 1)) : 0;
	}

	private static final class SetHolder
	{
		static final java.util.Set<String> LEGACY = java.util.Set.of("legacy", "join", "cancel", "medals");
	}

	// ---------- Засада на караван (docs/PHANTOMS.md, 4.241) ----------

	/** Мобы шаблонов Обороны: ни опыта, ни дропа. Сами ни на кого не бросаются — цель даёт {@link #sic}, поэтому прохожих не трогают. */
	public static List<Creature> ambush(int x, int y, int z, int level, int count)
	{
		final List<Creature> mobs = new ArrayList<>();
		final int rank = Math.clamp(level, 1, 85);
		for (int i = 0; i < count; i++)
		{
			final NpcTemplate template = NpcData.getInstance().getTemplate(901000 + ((i % 4) == 3 ? 100 : 0) + rank);
			if (template == null)
			{
				return mobs;
			}
			final Monster mob = new Monster(template)
			{
				@Override
				public boolean isAggressive()
				{
					return false;
				}
			};
			final double angle = (Math.PI * 2 * i) / count;
			final int toX = x + (int) (Math.cos(angle) * 200);
			final int toY = y + (int) (Math.sin(angle) * 200);
			// За стену или в обрыв не ставим.
			final Location at = org.l2jmobius.gameserver.geoengine.GeoEngine.getInstance().getValidLocation(x, y, z, toX, toY, z, 0);
			mob.getVariables().set("L2HubX10Event", true);
			mob.setName(text("Разбойник", "Bandit"));
			mob.setTitle(text("Засада", "Ambush"));
			mob.setRandomWalking(false);
			mob.addStatFunc(new FuncMul(Stat.MAX_HP, 0x70, mob, X10EventPayRules.mob(rank, X10EventPayRules.HP) / Math.max(1, mob.getMaxHp()), null));
			mob.setCurrentHpMp(mob.getMaxHp(), mob.getMaxMp());
			mob.spawnMe(at.getX(), at.getY(), at.getZ());
			mobs.add(mob);
		}
		return mobs;
	}

	/** Прежние цели остаются, но эта важнее: у кого больше ненависти, того моб и бьёт. */
	public static void sic(Creature mob, Player prey)
	{
		if (!(mob instanceof Attackable one) || one.isAlikeDead() || (prey == null) || prey.isAlikeDead())
		{
			return;
		}
		one.setRunning();
		one.addDamageHate(prey, 0, 300);
		if (!one.isInCombat() || (one.getTarget() == null))
		{
			one.setTarget(prey);
			one.getAI().setIntentionAttack(prey);
		}
	}

	public static void dismiss(Creature mob)
	{
		if ((mob instanceof Attackable one) && !one.isDead())
		{
			one.deleteMe();
		}
	}

	/** Адена с обычного моба этого уровня при рейтах мира: из неё предел награды живому. */
	public static long mobAdena(int level)
	{
		final Float rate = RatesConfig.RATE_DROP_AMOUNT_BY_ID == null ? null : RatesConfig.RATE_DROP_AMOUNT_BY_ID.get(57);
		return X10EventPayRules.pay(level, X10EventPayRules.ADENA, 1, rate != null ? rate : RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER);
	}

	private X10World()
	{
	}
}
