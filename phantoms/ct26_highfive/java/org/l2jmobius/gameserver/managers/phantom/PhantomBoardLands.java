// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomBoardKit.t;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanHallTable;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.itemcontainer.Inventory;
import org.l2jmobius.gameserver.entity.residences.ClanHall;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.managers.FortManager;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoard.Tab;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPeople.Stall;
import org.l2jmobius.gameserver.managers.phantom.PhantomBoardPick.Place;
import org.l2jmobius.gameserver.managers.phantom.PhantomCaravan.View;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestStore.Request;
import org.l2jmobius.gameserver.mechanics.siege.Castle;
import org.l2jmobius.gameserver.mechanics.siege.Fort;

/**
 * L2Hub: доска Alt+B, земли, споты, рынок (docs/BOARD.md).
 * <ul>
 * <li>{@code lands} — куда пойти сейчас и чьи это замки; {@code lands mark <спот>} — метка на карте, когда телепорта нет;</li>
 * <li>{@code lands castle <номер>} — один замок и кланхоллы его земли; {@code lands forts} — все форты;</li>
 * <li>{@code lands market [страница]} — лавки пешек, твои заявки, караван; {@code lands fly <id> <цена> [страница]} — телепорт к лавке за цену, что стояла на кнопке.</li>
 * </ul>
 */
final class PhantomBoardLands implements PhantomBoard.Page
{
	static final PhantomBoardLands INSTANCE = new PhantomBoardLands();

	private static final String LANDS = "_bbspage lands";
	private static final int STALLS = 7;
	/** Больше кланхоллов на экран не влезает. */
	private static final int HALLS = 8;

	private PhantomBoardLands()
	{
	}

	@Override
	public String html(Player player, String[] args)
	{
		return switch (PhantomBoardKit.word(args, 0))
		{
			case "market" -> market(player, PhantomBoardKit.number(args, 1), "");
			case "fly" -> visit(player, PhantomBoardKit.number(args, 1), PhantomBoardKit.number(args, 2), PhantomBoardKit.number(args, 3));
			case "forts" -> forts(player);
			case "castle" -> castle(player, PhantomBoardKit.number(args, 1));
			case "mark" -> mark(player, PhantomBoardKit.number(args, 1));
			default -> lands(player, "");
		};
	}

	// ---------- Куда пойти и чьи стены ----------

	private static String lands(Player player, String said)
	{
		return PhantomBoard.title(t("Земли", "Lands"), t("Куда пойти сейчас и чьи это стены", "Where to go now and whose walls these are")) + PhantomBoardKit.said(said) + hunt(player) + castles(player) + PhantomBoardSheet.buttons(PhantomBoard.button(fortLine(player), LANDS + " forts", 220));
	}

	private static String mark(Player player, int index)
	{
		final List<HuntSpot> spots = HuntSpotData.getInstance().getSpots();
		if (index >= spots.size())
		{
			return PhantomBoardKit.show(player, Tab.LANDS, "lands", lands(player, t("Такого места больше нет.", "This place is gone.")));
		}
		final HuntSpot spot = spots.get(index);
		PhantomBoardKit.mark(player, spot.entry.getX(), spot.entry.getY(), spot.entry.getZ());
		return PhantomBoardKit.show(player, Tab.LANDS, "lands", lands(player, t("Метка на карте: ", "Marked on the map: ") + PhantomBoard.clean(PhantomText.spotName(spot.name)) + "."));
	}

	/** Место по уровню игрока: выбирают так же, как пешки, поэтому занятое ими сюда не попадёт. */
	private static HuntSpot spot(Player player)
	{
		final Map<HuntSpot, Integer> taken = PhantomBoardPeople.sum().taken();
		final String role = HuntSpotData.role(player);
		final int level = player.getLevel();
		final boolean walk = (level < PhantomBoardPick.NOVICE) || !CommunityBoardConfig.COMMUNITYBOARD_ENABLE_TELEPORTS;
		final List<HuntSpot> spots = HuntSpotData.getInstance().getSpots();
		final List<Place> places = new ArrayList<>();
		for (int i = 0; i < spots.size(); i++)
		{
			final HuntSpot spot = spots.get(i);
			// Чужие уровни отсеиваем до подсчёта толпы; места, где одиночка не выживет, — тоже.
			if ((Math.abs(spot.level - level) <= (PhantomBoardPick.TOLERANCE + 3)) && !PhantomPacks.deadly(player, spot) && (player.isInParty() || !PhantomPacks.needsPack(spot)))
			{
				places.add(new Place(i, spot.level, HuntSpotData.getInstance().mobsAround(spot), PhantomBoardPeople.around(taken, spot), (int) player.calculateDistance2D(spot.entry), spot.suits(role), spot.against(role)));
			}
		}
		final int index = PhantomBoardPick.spot(places, level, PhantomHuntersConfig.HUNTERS_PER_SPOT, walk);
		return index < 0 ? null : spots.get(index);
	}

	private static String hunt(Player player)
	{
		final HuntSpot spot = spot(player);
		if (spot == null)
		{
			return PhantomBoard.box(t("Куда пойти сейчас", "Where to go now"), t("Места по твоему уровню не нашлось.", "No place for your level was found.") + " " + PhantomBoard.link(t("Все места", "All places"), "_bbshubspots"));
		}
		final int index = HuntSpotData.getInstance().getSpots().indexOf(spot);
		final int band = PhantomBoardPick.band(spot.level);
		final int there = PhantomBoardPeople.around(PhantomBoardPeople.sum().there(), spot);
		final int minutes = player.getInstanceId() == 0 ? PhantomBoardPick.minutes(player.calculateDistance2D(spot.entry), player.getRunSpeed()) : -1;
		final boolean flies = CommunityBoardConfig.COMMUNITYBOARD_ENABLE_TELEPORTS;
		final String road = minutes < 0 ? t("пешком далеко", "too far to walk") : t("бежать около ", "a run of about ") + minutes + t(" мин", " min");
		final String crowd = there == 0 ? t("пешек там сейчас нет", "no hunters there now") : t("пешек там сейчас: ", "hunters there now: ") + there;
		final String go = flies ? PhantomBoard.button(t("Телепорт", "Teleport"), "_bbshubspots go " + index + " " + band + " 0", 120) : PhantomBoard.button(t("На карте", "On the map"), LANDS + " mark " + index, 120);
		final String name = PhantomBoardSheet.gold(PhantomBoardKit.name(PhantomText.spotName(spot.name), 46)) + PhantomBoardSheet.under(t("мобы ", "monsters ") + spot.min + "–" + spot.max + ", " + road);
		final String price = flies ? CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE > 0 ? t(", телепорт ", ", teleport ") + PhantomBoardKit.money(CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE) + " " + currency() : t(", телепорт даром", ", teleport is free") : "";
		return PhantomBoard.box(t("Куда пойти сейчас", "Where to go now"), PhantomBoardSheet.deed(name, go, 120) + PhantomBoardSheet.gap(6) + PhantomBoardSheet.deed(PhantomBoard.note(crowd + price), PhantomBoardSheet.small(t("Другие места", "Other places"), "_bbshubspots " + band, 120), 120));
	}

	/** Чем платят за телепорт доски: не всегда аденой. */
	static String currency()
	{
		return CommunityBoardConfig.COMMUNITYBOARD_CURRENCY == Inventory.ADENA_ID ? t("аден", "adena") : PhantomBoard.clean(PhantomScarcity.name(CommunityBoardConfig.COMMUNITYBOARD_CURRENCY));
	}

	private static String castles(Player player)
	{
		final List<String> rows = new ArrayList<>();
		rows.add(PhantomBoardSheet.row(PhantomBoardSheet.head(110, t("Замок", "Castle")), PhantomBoardSheet.head(185, t("Хозяин", "Owner")), PhantomBoardSheet.head(60, t("Налог", "Tax")), PhantomBoardSheet.head(150, t("Осада", "Siege"))));
		final List<Castle> castles = CastleManager.getInstance().getCastles();
		for (int i = 0; i < castles.size(); i++)
		{
			final Castle castle = castles.get(i);
			rows.add(PhantomBoardSheet.row(PhantomBoardSheet.text(110, PhantomBoardSheet.name(PhantomBoardPick.town(castle.getName(), PhantomSpeech.en()), LANDS + " castle " + i)), PhantomBoardSheet.text(185, owner(player, castle.getOwner())), PhantomBoardSheet.text(60, castle.getTaxPercent() + " %"), PhantomBoardSheet.text(150, siege(castle))));
		}
		return PhantomBoard.box("", String.join(PhantomBoardSheet.thin(), rows));
	}

	private static String siege(Castle castle)
	{
		final long at = castle.getSiegeDate() == null ? 0 : castle.getSiegeDate().getTimeInMillis();
		return switch (PhantomBoardPick.siege(castle.getSiege().isInProgress(), at, System.currentTimeMillis()))
		{
			case 1 -> PhantomBoardSheet.gold(t("идёт сейчас", "under way"));
			case 0 -> PhantomBoardKit.day(at);
			default -> PhantomBoard.note(t("день не назначен", "no date yet"));
		};
	}

	/** Один замок: то, что в таблицу не влезло, и кланхоллы его земли. */
	/** Имя замка по номеру страницы: «Гиран», а не «стр. 4». */
	static String castleName(int index, boolean en)
	{
		final List<Castle> castles = CastleManager.getInstance().getCastles();
		return (index < 0) || (index >= castles.size()) ? "" : PhantomBoardPick.town(castles.get(index).getName(), en);
	}

	private static String castle(Player player, int index)
	{
		final List<Castle> castles = CastleManager.getInstance().getCastles();
		if (index >= castles.size())
		{
			return lands(player, "");
		}
		final Castle castle = castles.get(index);
		final Clan clan = castle.getOwner();
		final List<String> rows = new ArrayList<>();
		rows.add(fact(t("Хозяин", "Owner"), owner(player, clan)));
		if (clan != null)
		{
			rows.add(fact(t("Глава", "Leader"), PhantomBoardKit.name(clan.getLeaderName(), 16)));
			if (clan.getAllyId() != 0)
			{
				rows.add(fact(t("Союз", "Alliance"), PhantomBoardKit.name(clan.getAllyName(), 16)));
			}
		}
		rows.add(fact(t("Налог", "Tax"), castle.getTaxPercent() + " %"));
		rows.add(fact(t("Осада", "Siege"), siege(castle)));
		final List<String> halls = new ArrayList<>();
		ClanHallTable.getInstance().getAllAuctionableClanHalls().values().stream().filter(hall -> castle.getName().equalsIgnoreCase(hall.getLocation())).sorted(Comparator.comparingInt(ClanHall::getId)).limit(HALLS).forEach(hall -> halls.add(PhantomBoardSheet.row(PhantomBoardSheet.text(255, PhantomBoard.clean(hall.getName())), PhantomBoardSheet.text(250, owner(player, ClanTable.getInstance().getClan(hall.getOwnerId()))))));
		return PhantomBoard.title(PhantomBoardPick.town(castle.getName(), PhantomSpeech.en()), t("Замок и дома его земли", "The castle and the halls of its land")) + PhantomBoard.box(t("Замок", "Castle"), String.join(PhantomBoardSheet.thin(), rows)) + (halls.isEmpty() ? "" : PhantomBoard.box(t("Кланхоллы", "Clan halls"), String.join(PhantomBoardSheet.thin(), halls))) + PhantomBoardSheet.buttons(PhantomBoard.button(t("К землям", "To the lands"), LANDS, 130));
	}

	private static String fact(String what, String value)
	{
		return PhantomBoardSheet.row(PhantomBoardSheet.head(110, what), PhantomBoardSheet.text(395, value));
	}



	/** Хозяин стен: свой клан золотым, чужой — ссылкой на его страницу, ничьи — «свободен». */
	private static String owner(Player player, Clan clan)
	{
		if (clan == null)
		{
			return PhantomBoard.note(t("свободен", "free"));
		}
		final String name = PhantomBoardKit.name(clan.getName(), 16);
		return clan == player.getClan() ? PhantomBoardSheet.good(name + t(" (твой)", " (yours)")) : PhantomBoardSheet.name(name, "_bbspage clan of " + clan.getId());
	}

	// ---------- Форты ----------

	private static String fortLine(Player player)
	{
		final List<Fort> forts = FortManager.getInstance().getForts();
		final long taken = forts.stream().filter(fort -> fort.getOwnerClan() != null).count();
		return taken == 0 ? t("Форты: все ", "Forts: all ") + forts.size() + t(" свободны", " are free") : t("Форты: занято ", "Forts: ") + taken + t(" из ", " of ") + forts.size() + t("", " taken");
	}

	/** Занятые первыми, в два столбца: весь список на одном экране. */
	private static String forts(Player player)
	{
		final List<Fort> forts = new ArrayList<>(FortManager.getInstance().getForts());
		forts.sort(Comparator.comparing((Fort fort) -> fort.getOwnerClan() == null).thenComparing(Fort::getName));
		final int half = (forts.size() + 1) / 2;
		final List<String> rows = new ArrayList<>();
		for (int i = 0; i < half; i++)
		{
			final StringBuilder cells = new StringBuilder();
			for (int j = i; j < (2 * half); j += half)
			{
				final Fort fort = j < forts.size() ? forts.get(j) : null;
				cells.append(PhantomBoardSheet.text(100, fort == null ? "" : PhantomBoard.clean(fort.getName()))).append(PhantomBoardSheet.text(j < half ? 153 : 152, fort == null ? "" : PhantomBoardPeople.siege(fort) != null ? PhantomBoardSheet.gold(t("идёт осада", "under siege")) : owner(player, fort.getOwnerClan())));
			}
			rows.add(PhantomBoardSheet.row(cells.toString()));
		}
		return PhantomBoard.title(t("Форты", "Forts"), t("Форт берёт клан: сговорились и пришли, ждать осады замка не надо", "A clan takes a fort: agree and come, no need to wait for a castle siege")) + PhantomBoard.box("", String.join(PhantomBoardSheet.thin(), rows)) + PhantomBoardSheet.buttons(PhantomBoard.button(t("К землям", "To the lands"), LANDS, 130));
	}

	// ---------- Рынок ----------

	private static String market(Player player, int asked, String said)
	{
		return PhantomBoard.title(t("Рынок", "Market"), t("Лавки пешек и то, что несут тебе", "Hunters' stores and what is on its way to you")) + PhantomBoardKit.said(said) + orders(player) + stalls(player, asked) + doors();
	}

	/** Твои заявки и караван: по строке, подробности — на своих страницах. */
	private static String orders(Player player)
	{
		final List<String> rows = new ArrayList<>();
		if (PhantomRequests.enabled())
		{
			final List<Request> own = PhantomRequests.getInstance().own(player);
			final long waits = PhantomRequests.getInstance().waits(player).values().stream().mapToLong(Long::longValue).sum();
			final String text = waits > 0 ? PhantomBoard.color(PhantomBoard.GOOD, t("По твоим заявкам принесли, можно забрать.", "Your wanted items arrived, come and take them.")) : own.isEmpty() ? t("Не нашлось нужного? Оставь заявку, и пешки принесут сами.", "Did not find it? Leave a request and hunters will bring it.") : t("Твоих заявок открыто: ", "Your open requests: ") + own.size() + ".";
			rows.add(line(text, waits > 0 ? t("Забрать", "Take") : own.isEmpty() ? t("Заявка", "Request") : t("Посмотреть", "Look"), "_bbspage mail wanted"));
		}
		if (PhantomCaravan.enabled())
		{
			final View view = PhantomCaravan.getInstance().view(player, System.currentTimeMillis());
			final String text = view == null ? t("Каравана сейчас нет: возница объявит о сборе в торговом чате.", "No caravan now: the driver will call for it in trade chat.") : t("Караван: ", "Caravan: ") + PhantomBoard.clean(PhantomBoardPick.town(view.from(), PhantomSpeech.en())) + " – " + PhantomBoard.clean(PhantomBoardPick.town(view.to(), PhantomSpeech.en())) + ", " + (view.road() ? t("пройдено ", "") + view.percent() + t(" %", " % done") : t("выходит через ", "leaves in ") + Math.max(1, Math.round(view.left() / 60000.0)) + t(" мин", " min"));
			rows.add(line(text, view == null ? "" : t("Подробнее", "Details"), PhantomCaravanCommand.COMMAND));
		}
		return rows.isEmpty() ? "" : PhantomBoard.box("", PhantomBoardSheet.list(rows));
	}

	private static String line(String text, String label, String page)
	{
		return PhantomBoardSheet.deed(text, label.isEmpty() ? "" : PhantomBoardSheet.small(label, page, 110), 110);
	}

	private static String stalls(Player player, int asked)
	{
		final Map<Integer, Stall> all = new HashMap<>();
		final List<PhantomBoardPick.Stall> found = new ArrayList<>();
		for (Stall stall : PhantomBoardPeople.sum().stalls())
		{
			all.put(stall.id(), stall);
			found.add(new PhantomBoardPick.Stall(stall.id(), stall.buys(), (int) Math.hypot(player.getX() - stall.x(), player.getY() - stall.y())));
		}
		if (found.isEmpty())
		{
			return PhantomBoard.box(t("Лавки", "Stores"), t("Рынок только собирается: лавок пока нет. Пешки сядут торговать, когда накопят лишнего.", "The market is only gathering: no stores yet. Hunters will sit down to trade once they have something to spare.") + PhantomBoardSheet.under(t("Где искать: ", "Where to look: ") + PhantomMarketTowns.names(PhantomSpeech.en()) + "."));
		}
		final int page = PhantomBoardPick.page(asked, found.size(), STALLS);
		final List<String> rows = new ArrayList<>();
		for (PhantomBoardPick.Stall one : PhantomBoardPick.sheet(PhantomBoardPick.stalls(found), page, STALLS))
		{
			rows.add(stall(player, all.get(one.id()), page));
		}
		return PhantomBoard.box(t("Лавок сейчас: ", "Stores now: ") + found.size(), PhantomBoardSheet.list(rows) + PhantomBoardSheet.pager(page, found.size(), STALLS, LANDS + " market"));
	}

	/** Телепорт к лавке. Билет считаем заново: пешка могла уйти, а цена — вырасти; дороже, чем на кнопке, не снимаем. */
	private static String visit(Player player, int id, long shown, int page)
	{
		final Player seller = World.getPlayer(id);
		String said = PhantomBoardKit.busy(player);
		if (said == null)
		{
			final long fee = PhantomBoardPeople.trades(seller) ? PhantomHunterUi.fee(player, seller.getName()) : -1;
			if (fee < 0)
			{
				said = t("Этой лавки уже нет.", "This store is gone.");
			}
			else if (!PhantomBoardPick.agreed(shown, fee))
			{
				said = t("Билет стоит уже ", "The ticket now costs ") + PhantomBoardKit.money(fee) + t(" аден. Подходит — нажми ещё раз.", " adena. Press again if that is fine.");
			}
			else
			{
				said = PhantomHunterUi.teleport(player, seller.getName(), shown);
				if (said == null)
				{
					return null; // улетел, доска закрыта
				}
			}
		}
		return PhantomBoardKit.show(player, Tab.LANDS, "lands market" + (page > 0 ? " " + page : ""), market(player, page, said));
	}

	private static String stall(Player player, Stall stall, int page)
	{
		// Билет как у гейткипера: сколько снимут, видно до нажатия.
		final long fee = PhantomFares.ticket(player, new Location(stall.x(), stall.y(), stall.z()));
		final String go = PhantomBoardSheet.small(t("К лавке", "To store") + (fee > 0 ? " " + PhantomBoardKit.money(fee) : ""), LANDS + " fly " + stall.id() + " " + fee + " " + page, 115);
		final String title = PhantomBoardKit.name(stall.title(), stall.buys() ? 15 : 22);
		final String about = stall.buys() ? PhantomBoardSheet.good(title.isEmpty() ? t("скупает", "buying") : t("скупка: ", "buying: ") + title) : title.isEmpty() ? PhantomBoard.note(t("продаёт", "selling")) : title;
		return PhantomBoardSheet.row(PhantomBoardSheet.text(115, PhantomBoardSheet.gold(PhantomBoardKit.name(stall.name(), 16))), PhantomBoardSheet.text(150, about), PhantomBoardSheet.text(115, PhantomBoard.note(PhantomBoardKit.name(PhantomBoardPick.town(stall.town(), PhantomSpeech.en()), 12) + ", " + stall.goods() + t(" шт.", " pcs"))), PhantomBoardSheet.act(125, go));
	}

	private static String doors()
	{
		return PhantomBoardSheet.buttons(PhantomBoard.button(t("Найти вещь", "Find an item"), "_bbshubfind", 130), PhantomBoardHerald.open() ? PhantomBoard.button(t("Сделки и цены", "Deals and prices"), "_bbspage herald market", 130) : "", PhantomBoardTown.on("TownGmShop") ? PhantomBoard.button(t("GM-шоп", "GM Shop"), "_bbshubshop", 110) : "");
	}
}
