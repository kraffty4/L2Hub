// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.managers.FakePlayerBrain;
import org.l2jmobius.gameserver.managers.GlobalVariablesManager;
import org.l2jmobius.gameserver.managers.SiegeManager;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Dream;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Event;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Facts;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Nature;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Note;
import org.l2jmobius.gameserver.managers.phantom.PhantomDreamModel.Turn;
import org.l2jmobius.gameserver.managers.phantom.PhantomRivalModel.Rivalry;

/**
 * L2Hub: мечта охотника ({@code HunterDreams}, docs/PHANTOMS.md, раздел 4.201). Одна большая цель на недели: выбирает по характеру и положению, помнит, зачем, что уже вышло и где сорвалось,
 * и подстраивает под неё деньги и дела. Ничего не выдаёт: исполняется тем же, чем у живого. Правила — {@link PhantomDreamModel}; геройство ведёт {@link PhantomHeroDream}.
 */
public final class PhantomDreams
{
	private static final Logger LOGGER = Logger.getLogger(PhantomDreams.class.getName());

	private static final String VARIABLE = "L2HubDream_";
	/** За один ход тика — не больше стольких охотников: тысяча обходится минут за десять. */
	private static final int SLICE = 8;
	private static final long GAP = 5000;
	private static final long REVIEW = 1_200_000;
	private static final Set<Integer> EPIC_JEWELS = Set.of(6656, 6657, 6658, 6659, 6660, 6661, 6662, 8191, 10170, 10314, 16025, 16026);

	private static final String[] JOKES = { "мечтаю, чтобы мобы сами в сумку прыгали)", "много будешь знать — скоро состаришься)", "мы ещё не так знакомы)" };
	private static final String[] JOKES_EN = { "I dream of mobs jumping into my bag by themselves)", "curiosity killed the cat)", "we don't know each other that well yet)" };

	private final Map<String, Dream> _dreams = new ConcurrentHashMap<>();
	private final Map<String, Long> _next = new ConcurrentHashMap<>();
	/** Сколько держит на мечту: считается при осмотре, чтобы не примерять покупки на каждую трату. */
	private final Map<String, Long> _saving = new ConcurrentHashMap<>();
	private long _last;

	private PhantomDreams()
	{
		for (Map.Entry<String, Object> entry : GlobalVariablesManager.getInstance().getSet().entrySet())
		{
			if (entry.getKey().startsWith(VARIABLE))
			{
				final Dream dream = PhantomDreamModel.decode(String.valueOf(entry.getValue()));
				if (dream != null)
				{
					_dreams.put(entry.getKey().substring(VARIABLE.length()), dream);
				}
			}
		}
	}

	public static boolean enabled()
	{
		return PhantomHuntersConfig.HUNTER_DREAMS;
	}

	private static Dream of(Player hunter)
	{
		final Dream dream = enabled() && (hunter != null) ? getInstance()._dreams.get(hunter.getName()) : null;
		return (dream == null) || (dream.kind() == null) ? null : dream;
	}

	/** @return охотник мечтает сейчас именно об этом */
	static boolean wants(Player hunter, Kind kind)
	{
		final Dream dream = of(hunter);
		return (dream != null) && (dream.kind() == kind);
	}

	/** Адена, отложенная на мечту: необязательные траты ({@link PhantomHunterOutfit#spareAdena}) её не трогают. */
	static long saving(Player hunter)
	{
		return of(hunter) == null ? 0 : getInstance()._saving.getOrDefault(hunter.getName(), 0L);
	}

	/** Докуда точить оружие: мечтающий о большой заточке не останавливается там, где остальные. */
	static int enchantGoal(Player hunter, int goal)
	{
		final Dream dream = of(hunter);
		return (dream != null) && (dream.kind() == Kind.ENCHANT) ? Math.max(goal, (int) dream.goal()) : goal;
	}

	// ---------- Осмотр ----------

	/** Из общего тика охотников. Сам осмотр — вне тика. */
	void control(List<Player> residents, long now)
	{
		if (!enabled() || ((now - _last) < GAP))
		{
			return;
		}
		_last = now;
		final List<Player> due = new ArrayList<>(SLICE);
		for (Player hunter : residents)
		{
			if ((_next.getOrDefault(hunter.getName(), 0L) <= now) && PhantomRelations.isHunter(hunter) && !PhantomManager.getInstance().isSecret(hunter) && !borrowed(hunter))
			{
				_next.put(hunter.getName(), now + REVIEW + Rnd.get(300000));
				due.add(hunter);
				if (due.size() >= SLICE)
				{
					break;
				}
			}
		}
		if (!due.isEmpty())
		{
			ThreadPool.execute(() -> review(due));
		}
	}

	private void review(List<Player> hunters)
	{
		final List<String> changed = new ArrayList<>();
		for (Player hunter : hunters)
		{
			try
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
				if ((template != null) && !borrowed(hunter) && review(hunter, template))
				{
					changed.add(VARIABLE + hunter.getName());
				}
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + hunter.getName() + ": " + e, e);
			}
		}
		if (!changed.isEmpty())
		{
			PhantomGlobals.save(changed.toArray(new String[0]));
		}
	}

	private static int day()
	{
		return (int) PhantomDayCycle.day(PhantomWorldTime.now());
	}

	private static long seed(String name)
	{
		return name.toLowerCase(Locale.ROOT).hashCode();
	}

	private static Nature nature(PhantomTemplate template)
	{
		return new Nature(template.getSocial(), template.getTemper(), template.getRisk());
	}

	private synchronized boolean review(Player hunter, PhantomTemplate template)
	{
		final String name = hunter.getName();
		final Dream before = _dreams.get(name);
		final Turn turn = PhantomDreamModel.review(before, facts(hunter, template, before), nature(template), seed(name), day());
		final Dream dream = turn.dream();
		if (dream != null)
		{
			_saving.put(name, saving(hunter, template, dream));
		}
		if (turn.event() == null)
		{
			return false;
		}
		put(name, dream);
		happened(hunter, template, before, turn);
		return true;
	}

	private void put(String name, Dream dream)
	{
		_dreams.put(name, dream);
		GlobalVariablesManager.getInstance().set(VARIABLE + name, PhantomDreamModel.encode(dream));
	}

	/** Рейд на эпика или другое общее дело сорвалось. */
	void failed(Collection<Integer> hunters, Kind kind)
	{
		if (!enabled())
		{
			return;
		}
		for (int id : hunters)
		{
			final Player hunter = World.getPlayer(id);
			final PhantomTemplate template = wants(hunter, kind) ? PhantomData.getInstance().getTemplate(hunter.getName()) : null;
			if (template == null)
			{
				continue;
			}
			synchronized (this)
			{
				final Dream before = _dreams.get(hunter.getName());
				final Turn turn = PhantomDreamModel.failed(before, kind, nature(template), day());
				if (turn.event() != null)
				{
					put(hunter.getName(), turn.dream());
					happened(hunter, template, before, turn);
					ThreadPool.execute(() -> PhantomGlobals.save(VARIABLE + hunter.getName()));
				}
			}
		}
	}

	/** Охотников сбросили: персонаж новый, мечта прежнего к нему не относится. */
	synchronized void onReset(Collection<String> names)
	{
		// Имена сброса — в нижнем регистре.
		final List<String> gone = _dreams.keySet().stream().filter(name -> (names == null) || names.stream().anyMatch(name::equalsIgnoreCase)).toList();
		for (String name : gone)
		{
			_dreams.remove(name);
			_next.remove(name);
			_saving.remove(name);
			GlobalVariablesManager.getInstance().remove(VARIABLE + name);
		}
		if (!gone.isEmpty())
		{
			PhantomGlobals.save(gone.stream().map(name -> VARIABLE + name).toArray(String[]::new));
		}
	}

	/** В руках не своё оружие: удочка, запасное красного лучника или проклятое. О грейде и заточке по нему не судят — осмотр подождёт. */
	private static boolean borrowed(Player hunter)
	{
		return PhantomFishing.busy(hunter) || PhantomFishing.isRod(weapon(hunter)) || hunter.isCursedWeaponEquipped() || (hunter.getVariables().getInt(PhantomRed.BOW, 0) != 0);
	}

	private static Item weapon(Player hunter)
	{
		return hunter.getInventory().getPaperdollItem(Inventory.PAPERDOLL_RHAND);
	}

	private static int grade(int itemId)
	{
		final ItemTemplate item = itemId > 0 ? ItemData.getInstance().getTemplate(itemId) : null;
		return item == null ? 0 : item.getCrystalType().getLevel();
	}

	private static Facts facts(Player hunter, PhantomTemplate template, Dream dream)
	{
		final Clan clan = hunter.getClan();
		final boolean leader = hunter.isClanLeader();
		final Item weapon = weapon(hunter);
		final PhantomConstaModel.Consta consta = PhantomConsta.enabled() ? PhantomConsta.getInstance().of(hunter.getName()) : null;
		final PhantomConstaModel.Seat seat = consta == null ? null : consta.seat(hunter.getName());
		final Rivalry rivalry = PhantomRivals.getInstance().of(hunter);
		final int rival = rivalry == null ? 0 : rivalry.other(hunter.getObjectId());
		final int score = rivalry == null ? 0 : rivalry.wins(hunter.getObjectId()) - rivalry.wins(rival);
		int best = 0;
		for (PhantomTemplate.Gear gear : template.getAllGear())
		{
			best = Math.max(best, grade(gear.rhand));
		}
		boolean epic = false;
		for (Item item : hunter.getInventory().getItems())
		{
			epic |= EPIC_JEWELS.contains(item.getId());
		}

		final Set<Kind> open = EnumSet.of(Kind.WEAPON, Kind.RICH);
		final boolean clans = PhantomHuntersConfig.HUNTER_CLANS;
		add(open, Kind.HERO, PhantomHeroDream.enabled());
		add(open, Kind.ENCHANT, PhantomHuntersConfig.HUNTER_ENCHANT);
		add(open, Kind.NOBLE, PhantomHuntersConfig.HUNTER_OLYMPIAD);
		add(open, Kind.CLAN, clans && (leader || ((clan == null) && !PhantomHunterClans.getInstance().isLoner(hunter))));
		add(open, Kind.CASTLE, clans && PhantomHuntersConfig.HUNTER_SIEGES && (clan != null) && PhantomHunterClans.isHunterClan(clan));
		add(open, Kind.EPIC, PhantomHuntersConfig.HUNTER_RAIDS && PhantomHuntersConfig.HUNTER_EPIC_RAIDS);
		add(open, Kind.CONSTA, PhantomConsta.enabled());
		// Реванш — с тем же соперником: ушёл или помирились — мечта закрыта.
		final boolean revenge = (dream != null) && (dream.kind() == Kind.REVENGE);
		add(open, Kind.REVENGE, revenge ? dream.goal() == rival : (rival != 0) && (score < 0));
		return new Facts(open, PhantomHeroDream.dreams(hunter), hunter.getLevel(), hunter.getAdena(), weapon == null ? 0 : Math.max(0, PhantomHunterOutfit.wornGrade(weapon)), best, weapon == null ? 0 : weapon.getEnchantLevel(),
			hunter.isNoble(), hunter.isHero(), leader, clan == null ? 0 : clan.getLevel(), (clan != null) && (clan.getCastleId() > 0), epic, seat == null ? -1 : seat.evenings, score < 0 ? rival : 0, score);
	}

	private static void add(Set<Kind> open, Kind kind, boolean may)
	{
		if (may)
		{
			open.add(kind);
		}
	}

	private static long saving(Player hunter, PhantomTemplate template, Dream dream)
	{
		if (dream.kind() == Kind.RICH)
		{
			return dream.goal();
		}
		if (dream.kind() == Kind.WEAPON)
		{
			final PhantomHunterOutfit.Want want = wantedWeapon(hunter, template);
			return want == null ? 0 : want.price();
		}
		// Дальше первых двух уровней копит глава клана (HunterClanLevelSaving): второй раз ту же адену не держать.
		return (dream.kind() == Kind.CLAN) && !hunter.isClanLeader() ? PhantomCompat.clanLevelAdena(1) + PhantomCompat.clanLevelAdena(2) : 0;
	}

	private static PhantomHunterOutfit.Want wantedWeapon(Player hunter, PhantomTemplate template)
	{
		final PhantomHunterOutfit.Want want = PhantomHunterOutfit.want(hunter, template);
		final ItemTemplate item = want == null ? null : ItemData.getInstance().getTemplate(want.itemId());
		return (item == null) || !item.isWeapon() ? null : want;
	}

	// ---------- Рассказ ----------

	private static void happened(Player hunter, PhantomTemplate template, Dream before, Turn turn)
	{
		final PhantomBiographyModel.Kind page = page(turn.event());
		if (PhantomBiography.enabled() && (page != null) && (before != null) && (before.kind() != null))
		{
			PhantomBiography.getInstance().dream(hunter, page, title(before, hunter, template, PhantomSpeech.en()), before.kind() == Kind.HERO);
		}
		final Kind kind = (before != null) && (before.kind() != null) ? before.kind() : turn.dream().kind();
		LOGGER.info(PhantomDreams.class.getSimpleName() + ": " + hunter.getName() + " (" + hunter.getLevel() + "): " + kind + " " + turn.event().name().toLowerCase(Locale.ROOT) + ".");
		final boolean en = PhantomSpeech.en();
		if (turn.event() == Event.DONE)
		{
			// О геройстве расскажет PhantomHeroDream.
			if (kind != Kind.HERO)
			{
				PhantomNews.post("dream", hunter.getName() + (en ? " fulfilled a dream: " : ": мечта сбылась — ") + title(before, hunter, template, en), hunter.getName(), hunter);
				PhantomChat.getInstance().hunterShout(hunter, en ? "finally! dreamed of this for so long: " + title(before, hunter, template, true) : "ну наконец-то! столько мечтал: " + title(before, hunter, template, false));
			}
		}
		else if ((turn.event() == Event.TIRED) && (Rnd.get(100) < 30))
		{
			PhantomChat.getInstance().hunterShout(hunter, en ? "that's it, I give up on it: " + title(before, hunter, template, true) : "всё, забил я на это: " + title(before, hunter, template, false));
		}
	}

	private static PhantomBiographyModel.Kind page(Event event)
	{
		return event == null ? null : switch (event)
		{
			case DONE -> PhantomBiographyModel.Kind.DREAM;
			case TIRED -> PhantomBiographyModel.Kind.DREAM_LOST;
			case SETBACK -> PhantomBiographyModel.Kind.DREAM_FAIL;
			default -> null;
		};
	}

	/** Что охотник помнит о мечтах до того, как завели его биографию. */
	List<PhantomBiographyModel.Row> past(Player hunter)
	{
		final Dream dream = _dreams.get(hunter.getName());
		// Темп, пауза или простой увели часы мира от календаря: настоящего дня уже не узнать.
		final boolean same = day() == PhantomDayCycle.day(System.currentTimeMillis());
		final List<PhantomBiographyModel.Row> out = new ArrayList<>();
		for (Note note : dream == null ? List.<Note> of() : dream.notes())
		{
			final PhantomBiographyModel.Kind page = page(note.event());
			if (page != null)
			{
				out.add(new PhantomBiographyModel.Row(page, !same ? 0 : java.time.LocalDate.ofEpochDay(note.day()).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), 0, 0, "", false, 0, pageName(note.kind(), PhantomSpeech.en())));
			}
		}
		return out;
	}

	/** «Мечта сбылась: …» — в отличие от {@link #kindName}, именительный падеж. */
	private static String pageName(Kind kind, boolean en)
	{
		return en ? kindName(kind, true) : switch (kind)
		{
			case ENCHANT -> "большая заточка";
			case EPIC -> "эпическая бижа";
			case CONSTA -> "своя конста";
			default -> kindName(kind, false);
		};
	}

	private static String gradeName(PhantomTemplate template, long level)
	{
		for (PhantomTemplate.Gear gear : template.getAllGear())
		{
			if (grade(gear.rhand) == level)
			{
				return ItemData.getInstance().getTemplate(gear.rhand).getCrystalType().name();
			}
		}
		return "?";
	}

	/** «Мечтаю: …» */
	private static String title(Dream dream, Player hunter, PhantomTemplate template, boolean en)
	{
		return switch (dream.kind())
		{
			case HERO -> en ? "to become a hero" : "стать героем";
			case WEAPON -> (en ? "a weapon of grade " : "оружие грейда ") + gradeName(template, dream.goal());
			case ENCHANT -> (en ? "a weapon enchanted to +" : "оружие, заточенное на +") + dream.goal();
			case NOBLE -> en ? "to become a noble" : "стать дворянином";
			case CLAN -> (en ? "my own clan of level " : "свой клан ") + PhantomDreamModel.CLAN_LEVEL + (en ? "" : "-го уровня");
			case CASTLE -> en ? "a castle for our clan" : "замок для нашего клана";
			case EPIC -> en ? "epic jewelry" : "эпическая бижутерия";
			case RICH -> (en ? "to save up " : "накопить ") + adena(dream.goal(), en);
			case CONSTA -> en ? "a steady party" : "своя конста";
			case REVENGE -> (en ? "to get ahead of " : "обойти ") + rivalName(hunter, en);
		};
	}

	private static String adena(long value, boolean en)
	{
		return value >= 1_000_000 ? (value / 1_000_000) + (en ? "kk" : "кк") : (value / 1000) + (en ? "k" : "к");
	}

	private static String rivalName(Player hunter, boolean en)
	{
		final Rivalry rivalry = PhantomRivals.getInstance().of(hunter);
		return rivalry == null ? (en ? "my rival" : "соперника") : rivalry.otherName(hunter.getObjectId());
	}

	/** Почему именно это: от положения и характера, а не выдумано на ходу. */
	private static String why(Kind kind, Player hunter, PhantomTemplate template, boolean en)
	{
		final boolean hot = template.getTemper() >= 1.2;
		return switch (kind)
		{
			case HERO -> "";
			case WEAPON -> en ? "Mine is too weak for what I hunt." : "С моим на хороших мобов не пойдёшь.";
			case ENCHANT -> en ? "I like the risk." : "Люблю рискнуть.";
			case NOBLE -> en ? "I want to fight on the Olympiad." : "Хочу на Олимпиаду.";
			case CLAN -> en ? "I'm tired of being on my own, I want my own people." : "Надоело самому по себе, хочу собрать своих.";
			case CASTLE -> en ? "So that everyone knows our clan." : "Чтобы про нас знал весь сервер.";
			case EPIC -> en ? "Very few people here have it." : "Такая на сервере у единиц.";
			case RICH -> en ? "It's calmer with money in the bag." : "С деньгами спокойнее.";
			case CONSTA -> en ? "Hunting with strangers gets old." : "Надоело качаться с кем попало.";
			case REVENGE -> hot ? (en ? "I can't leave it like that." : "Не могу я это так оставить.") : en ? "It's a matter of principle." : "Дело принципа.";
		};
	}

	/** Ближайший шаг по настоящему положению дел. */
	private static String step(Dream dream, Player hunter, PhantomTemplate template, boolean en)
	{
		switch (dream.kind())
		{
			case HERO:
			{
				return "";
			}
			case WEAPON:
			{
				final PhantomHunterOutfit.Want want = wantedWeapon(hunter, template);
				if (want != null)
				{
					return (en ? "Saving for " : "Коплю на ") + ItemData.getInstance().getTemplate(want.itemId()).getName() + (en ? ", still need " : ", не хватает ") + adena(Math.max(1000, want.missing()), en) + ".";
				}
				final int worn = weapon(hunter) == null ? 0 : grade(weapon(hunter).getId());
				PhantomTemplate.Gear next = null;
				for (PhantomTemplate.Gear gear : template.getAllGear())
				{
					if ((grade(gear.rhand) > worn) && ((next == null) || (gear.minLevel < next.minLevel)))
					{
						next = gear;
					}
				}
				return (next != null) && (next.minLevel > hunter.getLevel()) ? (en ? "First I need level " : "Сначала расту до ") + next.minLevel + (en ? " for grade " : "-го, там грейд ") + gradeName(template, grade(next.rhand)) + "."
					: en ? "I'll look for one in town." : "Присмотрю в городе.";
			}
			case ENCHANT:
			{
				final Item weapon = weapon(hunter);
				return weapon == null ? (en ? "Broke the last one, need a new weapon." : "Прошлое сломал, сперва нужно новое.") : (en ? "Now it's +" : "Сейчас +") + weapon.getEnchantLevel() + (en ? ", saving for scrolls." : ", коплю на свитки.");
			}
			case NOBLE:
			{
				return hunter.getLevel() < PhantomHuntersConfig.HUNTER_OLYMPIAD_LEVEL ? (en ? "First I need level " : "Расту до ") + PhantomHuntersConfig.HUNTER_OLYMPIAD_LEVEL + (en ? "." : "-го.") : en ? "Almost there." : "Уже почти.";
			}
			case CLAN:
			{
				return !hunter.isClanLeader() ? (en ? "Looking for those who will join me." : "Ищу, кто пойдёт со мной.") : (en ? "The clan is level " : "Клан пока ") + hunter.getClan().getLevel() + (en ? "." : "-го уровня.");
			}
			case CASTLE:
			{
				final Clan clan = hunter.getClan();
				final int need = SiegeManager.getInstance().getSiegeClanMinLevel();
				return (clan != null) && (clan.getLevel() < need) ? (en ? "The clan is level " : "Клан ") + clan.getLevel() + (en ? ", sieges need " : "-го уровня, на осаду берут с ") + need + (en ? "." : "-го.") : en ? "Waiting for the next siege." : "Ждём ближайшую осаду.";
			}
			case EPIC:
			{
				return en ? "I go wherever they gather against an epic boss." : "Иду, как только собирают на эпика.";
			}
			case RICH:
			{
				return (en ? "I have " : "Накопил ") + adena(hunter.getAdena(), en) + ".";
			}
			case CONSTA:
			{
				final PhantomConstaModel.Consta consta = PhantomConsta.getInstance().of(hunter.getName());
				final PhantomConstaModel.Seat seat = consta == null ? null : consta.seat(hunter.getName());
				return seat == null ? (en ? "Looking for steady people." : "Ищу постоянных людей.") : (en ? "Evenings together: " : "Вечеров вместе: ") + seat.evenings + ".";
			}
			default:
			{
				final Rivalry rivalry = PhantomRivals.getInstance().of(hunter);
				return rivalry == null ? "" : (en ? "The score is " : "Счёт ") + rivalry.wins(hunter.getObjectId()) + ":" + rivalry.wins(rivalry.other(hunter.getObjectId())) + ".";
			}
		}
	}

	private static String kindName(Kind kind, boolean en)
	{
		return switch (kind)
		{
			case HERO -> en ? "heroism" : "геройство";
			case WEAPON -> en ? "a new weapon" : "новое оружие";
			case ENCHANT -> en ? "a big enchant" : "большую заточку";
			case NOBLE -> en ? "noblesse" : "дворянство";
			case CLAN -> en ? "my own clan" : "свой клан";
			case CASTLE -> en ? "a castle" : "замок";
			case EPIC -> en ? "epic jewelry" : "эпическую бижу";
			case RICH -> en ? "wealth" : "богатство";
			case CONSTA -> en ? "a steady party" : "свою консту";
			case REVENGE -> en ? "revenge" : "реванш";
		};
	}

	/** Что было до этого: срыв на нынешнем пути или прошлая мечта. */
	private static String past(Dream dream, boolean en)
	{
		if ((dream.kind() != null) && (dream.setbacks() > 0))
		{
			return en ? "It fell through already, times: " + dream.setbacks() + ", but I'm not giving up." : "Уже срывалось, раз: " + dream.setbacks() + ", но я не бросаю.";
		}
		for (int i = dream.notes().size() - 1; i >= 0; i--)
		{
			final Note note = dream.notes().get(i);
			final String what = kindName(note.kind(), en);
			switch (note.event())
			{
				case DONE:
				{
					return en ? "Before that it was " + what + ", and it came true." : "До этого хотел " + what + " — сбылось.";
				}
				case TIRED:
				{
					return en ? "Before that it was " + what + ", but it kept falling through and I gave up." : "До этого хотел " + what + ", но всё срывалось, бросил.";
				}
				case CLOSED:
				{
					return en ? "Before that it was " + what + ", but it wasn't meant to be." : "До этого хотел " + what + ", но не сложилось.";
				}
				default:
				{
					break;
				}
			}
		}
		return "";
	}

	/** Мечта одной фразой для кошелька; пусто — ни о чём или ни на что не откладывает. */
	static String brief(Player hunter, PhantomTemplate template, boolean en)
	{
		final Dream dream = saving(hunter) > 0 ? of(hunter) : null;
		return dream == null ? "" : (en ? "The rest I keep for my dream: " : "Остальное держу на мечту: ") + title(dream, hunter, template, en) + ".";
	}

	/** Мечту рассказывает знакомому: другу, тому, кто помогал, своим по пати, клану и консте. Чужому и врагу — отшучивается. */
	static boolean confides(Player hunter, Player player)
	{
		final PhantomRelations relations = PhantomRelations.getInstance();
		if (relations.isEnemy(hunter, player))
		{
			return false;
		}
		if (relations.isFriend(hunter, player) || (relations.gratitude(hunter, player) >= 1) || (hunter.isInParty() && (hunter.getParty() == player.getParty())) || PhantomHunterClans.clanmates(hunter, player))
		{
			return true;
		}
		final PhantomConstaModel.Consta consta = PhantomConsta.enabled() ? PhantomConsta.getInstance().of(hunter.getName()) : null;
		return (consta != null) && (consta.seat(player.getName(), player.getObjectId()) != null);
	}

	private static boolean confides(Dream dream, Player hunter, Player player)
	{
		return dream.kind() == Kind.HERO ? PhantomHeroDream.confides(hunter, player) : confides(hunter, player);
	}

	/** Чужому вместо мечты. */
	static String joke()
	{
		return (PhantomSpeech.en() ? JOKES_EN : JOKES)[Rnd.get(JOKES.length)];
	}

	/** «О чём мечтаешь?» — ответ без мозгов. */
	static boolean onWhisper(Player player, Player hunter, PhantomTemplate template, String text)
	{
		final Dream dream = enabled() && PhantomHeroDream.asks(text) ? getInstance()._dreams.get(hunter.getName()) : null;
		if (dream == null)
		{
			return false;
		}
		if (PhantomWallet.mayAnswer(player, hunter))
		{
			PhantomCompanionManager.whisper(hunter, player, confides(dream, hunter, player) ? answer(hunter, template, player) : joke());
		}
		return true;
	}

	/** Мечта, почему она, ближайший шаг и что было раньше. */
	static String answer(Player hunter, PhantomTemplate template, Player player)
	{
		final boolean en = PhantomSpeech.en();
		final Dream dream = getInstance()._dreams.get(hunter.getName());
		if (dream.kind() == null)
		{
			return (en ? "Nothing big right now. " : "Пока ни о чём большом. ") + past(dream, en);
		}
		if (dream.kind() == Kind.HERO)
		{
			return (PhantomHeroDream.answer(hunter, player) + " " + past(dream, en)).strip();
		}
		return ((en ? "I dream of this: " : "Мечта — ") + title(dream, hunter, template, en) + ". " + why(dream.kind(), hunter, template, en) + " " + step(dream, hunter, template, en) + " " + past(dream, en)).strip().replaceAll(" {2,}", " ");
	}

	/** Для мозгов — в блок игрока ({@link PhantomRelations#json}): готовый рассказ, чужому — только {@code "dreamSecret":true}. О геройстве пишет {@link PhantomHeroDream}. */
	void json(StringBuilder sb, Player hunter, Player player)
	{
		final Dream dream = (hunter == null) || (player == null) ? null : of(hunter);
		final PhantomTemplate template = (dream == null) || (dream.kind() == Kind.HERO) ? null : PhantomData.getInstance().getTemplate(hunter.getName());
		if ((template != null) && !confides(hunter, player))
		{
			sb.append("\"dreamSecret\":true,");
		}
		else if (template != null)
		{
			FakePlayerBrain.field(sb, "dream", answer(hunter, template, player)).append(',');
		}
	}

	/** Сколько охотников в мире уже с мечтой: самопроверка ждёт, пока осмотр обойдёт хотя бы часть. */
	static long chosen(List<Player> world)
	{
		return world.stream().filter(hunter -> of(hunter) != null).count();
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = DREAMS}: ответ на «о чём мечтаешь?» по одному охотнику на каждую цель и самые богатые из тех, чьё оружие слабее положенного. Ничего не меняет, кроме одного срыва у мечтающего об эпике:
	 * после перезапуска та же проверка должна назвать тех же и вспомнить срыв.
	 */
	static void selfTest(List<Player> world)
	{
		final List<Player> hunters = new ArrayList<>(world);
		hunters.sort(java.util.Comparator.comparing(Player::getName));
		final Set<Kind> seen = EnumSet.noneOf(Kind.class);
		for (Player hunter : hunters)
		{
			final Dream dream = of(hunter);
			final PhantomTemplate template = dream == null ? null : PhantomData.getInstance().getTemplate(hunter.getName());
			if ((template != null) && seen.add(dream.kind()))
			{
				if ((dream.kind() == Kind.EPIC) && (dream.setbacks() == 0))
				{
					getInstance().failed(List.of(hunter.getObjectId()), Kind.EPIC);
				}
				LOGGER.info("PhantomDreams: SelfTest DREAMS: " + dream.kind() + " " + hunter.getName() + ", holds " + saving(hunter) + ": " + answer(hunter, template, hunter));
			}
		}
		hunters.sort(java.util.Comparator.comparingLong(Player::getAdena).reversed());
		int shown = 0;
		for (Player hunter : hunters)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
			if ((template == null) || !PhantomHunterOutfit.gearBehind(hunter))
			{
				continue;
			}
			LOGGER.info("PhantomDreams: SelfTest DREAMS: rich " + hunter.getName() + " (" + hunter.getLevel() + ") " + hunter.getAdena() + ", weapon " + (weapon(hunter) == null ? "none" : weapon(hunter).getName() + " +" + weapon(hunter).getEnchantLevel()) + ": " + PhantomWallet.plan(hunter, template, PhantomSpeech.en()));
			if (++shown >= 5)
			{
				break;
			}
		}
		LOGGER.info("PhantomDreams: SelfTest DREAMS: done, " + chosen(world) + " of " + world.size() + " dream, kinds " + seen + ".");
	}

	/** Строка для {@code /status} охотников: сколько кого о чём мечтает. */
	void status(StringBuilder sb)
	{
		if (!enabled())
		{
			return;
		}
		final Map<Kind, Integer> count = new java.util.EnumMap<>(Kind.class);
		int done = 0;
		for (Dream dream : _dreams.values())
		{
			done += dream.done();
			if (dream.kind() != null)
			{
				count.merge(dream.kind(), 1, Integer::sum);
			}
		}
		sb.append(",\"dreams\":{\"fulfilled\":").append(done);
		count.forEach((kind, n) -> sb.append(",\"").append(kind.name().toLowerCase(Locale.ROOT)).append("\":").append(n));
		sb.append('}');
	}

	public static PhantomDreams getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomDreams INSTANCE = new PhantomDreams();
	}
}