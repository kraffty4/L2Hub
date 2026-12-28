// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.item.ItemTemplate;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
import org.l2jmobius.gameserver.managers.phantom.PhantomEscrow.Deal;
import org.l2jmobius.gameserver.managers.phantom.PhantomHerald.Issue;
import org.l2jmobius.gameserver.managers.phantom.PhantomHerald.Paper;
import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldPaper.Ad;
import org.l2jmobius.gameserver.managers.phantom.PhantomRequestStore.Request;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Tradition;

/**
 * L2Hub: доска Alt+B, «Вестник Адена» (docs/BOARD.md, «Газета»). Свежий номер — последний закрытый день, сегодняшнее — полосой «Последний час»; в первый день мира выходит пробный номер.
 * Номера держит {@link PhantomHerald}, вёрстка — {@link PhantomHeraldPaper}, здесь только команды и объявления: у каждого есть живой источник, и нет его — нет и строки.
 */
final class PhantomBoardHerald implements PhantomBoard.Page
{
	private static final Logger LOGGER = Logger.getLogger(PhantomBoardHerald.class.getName());
	static final PhantomBoardHerald INSTANCE = new PhantomBoardHerald();
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
	/** Набор в кланы меняется медленно, а спрашивать его на каждый щелчок — обход всех кланов. */
	private static final long CLANS_GAP = 60000;
	private static final int CLANS = 3;
	private static final Set<String> TALL = Set.of("ads", "market", "how", "legend", "who", "clan");

	private volatile List<Ad> _clans = List.of();
	private volatile long _clansUntil;

	private PhantomBoardHerald()
	{
	}

	/** Газета выходит и её есть где открыть. */
	static boolean open()
	{
		return PhantomBoard.on() && enabled();
	}

	private static boolean enabled()
	{
		return PhantomHerald.enabled() && CommunityBoardConfig.COMMUNITYBOARD_ENABLE_GAZETTE;
	}

	/** Свежий номер, а пока ни одного нет — пробный из сегодняшнего. {@code null} — архив ещё читается. */
	private static Issue current()
	{
		final Issue fresh = PhantomHerald.getInstance().fresh();
		return fresh != null ? fresh : PhantomHerald.getInstance().now();
	}

	/**
	 * Строка для главной страницы доски: заголовок свежего номера, золотой, пока его не открыли, и сколько в номере о читателе.
	 * @return разметка для тёмного фона; {@code null} — газета выключена
	 */
	static String headline(Player player)
	{
		if (!enabled())
		{
			return null;
		}
		final boolean en = PhantomSpeech.en();
		final Issue issue = current();
		if ((issue == null) || (issue.lead() == null))
		{
			return PhantomBoard.note(en ? "The first issue is still being written." : "Первый номер ещё пишется.");
		}
		final int about = PhantomHeraldStory.about(issue.stories(), player.getName());
		return PhantomBoard.color(PhantomHerald.read(player, issue) ? PhantomBoard.GRAY : PhantomBoard.HOT, PhantomHeraldPaper.number(issue, en) + ". " + PhantomBoard.clean(PhantomHeraldModel.clean(issue.lead().title()))) //
			+ (about > 0 ? " " + PhantomBoard.color(PhantomBoard.GOOD, (en ? "In this issue about you: " : "В номере о тебе: ") + about) : "");
	}

	/** Подробности и списки объявлений бывают длиннее окна. Номер, новости, слухи, архив и рекорды сами считают место и помещаются всегда. */
	@Override
	public boolean tall(String[] args)
	{
		return (args.length > 0) && TALL.contains(args[0]);
	}

	@Override
	public String html(Player player, String[] args)
	{
		final boolean en = PhantomSpeech.en();
		if (!enabled())
		{
			return off(en);
		}
		if (PhantomHerald.getInstance().now() == null)
		{
			return PhantomHeraldPaper.message(PhantomBoard.Tab.HERALD.title(), en ? "The issue is at the printing house. Look in again in half a minute." : "Номер ещё в типографии. Загляни через полминуты.");
		}
		try
		{
			return content(player, args, ZoneId.systemDefault(), en);
		}
		catch (SQLException e)
		{
			LOGGER.log(Level.WARNING, PhantomBoardHerald.class.getSimpleName() + ": " + String.join(" ", args), e);
			return PhantomHeraldPaper.message(PhantomBoard.Tab.HERALD.title(), en ? "The archive does not answer. Try again in a minute." : "Архив не отвечает. Попробуй ещё раз через минуту.");
		}
	}

	/** Выключенная газета говорит, где её включить. */
	private static String off(boolean en)
	{
		final String where = !CommunityBoardConfig.COMMUNITYBOARD_ENABLE_GAZETTE ? (en ? "Turn it on in the launcher: Server settings, Town, Alt+B board, Aden Herald. The key is CommunityEnableGazette in CommunityBoard.ini, the game server needs a restart." : "Включить: лаунчер, «Настройки сервера», «Город», «Доска Alt+B», «Газета „Вестник Адена“». Это ключ CommunityEnableGazette в CommunityBoard.ini, после него нужен перезапуск игрового сервера.") //
			: en ? "Turn it on in the launcher: Server settings, Pawn behaviour, Aden Herald with an archive. The key is HunterHerald in PhantomHunters.ini, no restart needed." : "Включить: лаунчер, «Настройки сервера», «Поведение пешек», «„Вестник Адена“ с архивом». Это ключ HunterHerald в PhantomHunters.ini, перезапуск не нужен.";
		return PhantomHeraldPaper.message(en ? "The paper is not published now" : "Газета сейчас не выходит", where);
	}

	private String content(Player player, String[] args, ZoneId zone, boolean en) throws SQLException
	{
		final PhantomHerald herald = PhantomHerald.getInstance();
		final String me = player.getName();
		final Issue now = herald.now();
		final Issue fresh = herald.fresh();
		final int number = PhantomHeraldModel.number(args, 1);
		final int second = PhantomHeraldModel.number(args, 2);
		final int page = PhantomHeraldModel.number(args, 3);
		// День не назван: сегодняшний, если там уже есть что читать, иначе свежий номер.
		final boolean today = !now.notes().isEmpty() || (fresh == null);
		final Issue asked = number > 0 ? herald.issue(number) : null;
		final Issue shown = asked != null ? asked : today ? now : fresh;
		switch (args.length == 0 ? "" : args[0])
		{
			case "news":
			{
				return PhantomHeraldPaper.news(shown, now, fresh, Math.min(second, PhantomHeraldModel.PEOPLE), page, me, zone, en);
			}
			case "rumours":
			{
				return PhantomHeraldPaper.rumours(shown, now, fresh, second == PhantomHeraldModel.TALKS ? PhantomHeraldModel.TALKS : PhantomHeraldModel.RUMORS, page, zone, en);
			}
			case "ads":
			{
				final String said = visit(player, args, en);
				return PhantomHeraldPaper.ads(ads(player, zone, en), said, en);
			}
			case "archive":
			{
				if (asked != null)
				{
					return front(player, asked, null, List.of(), zone, en);
				}
				final List<Paper> papers = herald.closedPapers();
				final int at = Math.max(0, Math.min(number, Math.max(0, (papers.size() - 1) / PhantomHeraldModel.DAYS)));
				final List<Issue> issues = new ArrayList<>();
				for (Paper paper : papers.subList(at * PhantomHeraldModel.DAYS, Math.min(papers.size(), (at + 1) * PhantomHeraldModel.DAYS)))
				{
					final Issue issue = herald.issue(paper.day());
					if (issue != null)
					{
						issues.add(issue);
					}
				}
				return PhantomHeraldPaper.archive(issues, at, papers.size(), me, en);
			}
			case "how":
			{
				return PhantomHeraldPaper.how(shown, second, page == 1, zone, en);
			}
			case "market":
			{
				return PhantomHeraldPaper.market(herald.markets(number), Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate(), en);
			}
			case "records":
			{
				return PhantomHeraldPaper.records(PhantomLegends.getInstance().records(), zone, en);
			}
			case "legend":
			{
				return PhantomHeraldPaper.legend(PhantomLegends.getInstance().legend(number), PhantomLegends.getInstance().rumors(number, 2), zone, en);
			}
			case "who":
			{
				return PhantomHeraldPaper.file(PhantomHerald.person(number), false, zone, en);
			}
			case "clan":
			{
				return PhantomHeraldPaper.file(PhantomHerald.clan(number), true, zone, en);
			}
			default:
			{
				final Issue issue = fresh != null ? fresh : now;
				PhantomHerald.reading(player, issue);
				return front(player, issue, fresh != null ? now : null, ads(player, zone, en), zone, en);
			}
		}
	}

	private static String front(Player player, Issue issue, Issue last, List<Ad> ads, ZoneId zone, boolean en)
	{
		return PhantomHeraldPaper.front(issue, last, ads, player.getName(), PhantomBoardArt.show(player, PhantomHeraldPaper.art(issue)), zone, en).html();
	}

	// ---------- Объявления ----------

	/** «Приду» и «Не приду» на встречу жителей. @return что ответить; пусто — кнопку не нажимали */
	private static String visit(Player player, String[] args, boolean en)
	{
		if ((args.length < 3) || !(args[1].equals("go") || args[1].equals("no")))
		{
			return "";
		}
		final boolean comes = args[1].equals("go");
		if (!PhantomTraditions.getInstance().visit(PhantomHeraldModel.number(args, 2), player, comes, System.currentTimeMillis()))
		{
			return en ? "It is over for today." : "Сегодня этого уже нет.";
		}
		return comes ? (en ? "They are waiting for you. The host will call when it starts." : "Тебя ждут. Организатор позовёт, когда начнут.") : en ? "All right, another time." : "Хорошо, в другой раз.";
	}

	private static String clock(long at, ZoneId zone)
	{
		return Instant.ofEpochMilli(at).atZone(zone).format(CLOCK);
	}

	private static String money(long adena)
	{
		return PhantomHeraldModel.number(adena);
	}

	/** Что в мире есть прямо сейчас, важное первым. */
	private List<Ad> ads(Player player, ZoneId zone, boolean en)
	{
		final long now = System.currentTimeMillis();
		final List<Ad> ads = new ArrayList<>();
		if (PhantomBounty.enabled())
		{
			for (Deal deal : PhantomBounty.getInstance().rewards())
			{
				final boolean me = deal.subject() == player.getObjectId();
				ads.add(new Ad("bounty", (en ? "WANTED: " : "РАЗЫСКИВАЕТСЯ ") + deal.name() + (me ? (en ? " (that is you)" : " (это ты)") : "") + (en ? ", reward " : ", награда ") + money(deal.total()), en ? "Details" : "Подробнее", PhantomBountyBoard.COMMAND));
			}
		}
		final PhantomEventBoard.Near event = PhantomEventBoard.near(player);
		if (event != null)
		{
			ads.add(new Ad("event", event.title() + (event.open() ? (en ? ", sign-up is open" : ", запись открыта") + (event.at() > now ? (en ? " until " : " до ") + clock(event.at(), zone) : "") : (en ? ", starts " : ", начало ") + PhantomBoardSoon.when(event.at(), Instant.ofEpochMilli(now).atZone(zone), en)), event.open() ? (en ? "Sign up" : "Записаться") : en ? "Events" : "Ивенты", "_bbshubevents" + (event.open() ? " join " + event.name() : "")));
		}
		for (Tradition tradition : PhantomTraditions.getInstance().today(now))
		{
			final boolean comes = PhantomTraditions.getInstance().visits(tradition.id(), player);
			ads.add(new Ad("tradition", clock(tradition.next(), zone) + (en ? ", " : ", ") + PhantomTraditionModel.title(tradition.kind(), en) + ", " + PhantomHeraldStory.place(tradition.place(), 2, en) + (en ? ". Host: " : ". Собирает ") + tradition.name(), comes ? (en ? "Not coming" : "Не приду") : en ? "I'm in" : "Приду", "_bbspage herald ads " + (comes ? "no " : "go ") + tradition.id()));
		}
		final PhantomCaravan.View caravan = PhantomCaravan.getInstance().view(player, now);
		if (caravan != null)
		{
			ads.add(new Ad("caravan", (en ? "Caravan from " : "Караван из ") + caravan.from() + (en ? " to " : " в ") + caravan.to() + ", " + (caravan.road() ? (en ? "on the road" : "в пути") : (en ? "leaves in " : "выходит через ") + Math.max(1, Math.round(caravan.left() / 60000.0)) + (en ? " min" : " мин.")) + (en ? ", driver " : ", возница ") + caravan.driver(), en ? "Caravan" : "Караван", PhantomCaravanCommand.COMMAND));
		}
		if (PhantomConsta.enabled() && (PhantomConsta.getInstance().of(player) == null))
		{
			for (Consta consta : PhantomConsta.getInstance().all())
			{
				final int free = PhantomConsta.freeLive(consta);
				if (free > 0)
				{
					ads.add(new Ad("consta", (en ? "Static party of " : "Конста, лидер ") + consta.leader + (en ? ", free seats: " : ", свободных мест: ") + free + (en ? ". Meets: " : ". Сбор: ") + PhantomConsta.week(consta, now), en ? "Look" : "Посмотреть", "_bbspage friends consta"));
				}
			}
		}
		if (player.getClan() == null)
		{
			ads.addAll(clans(now, en));
		}
		if (PhantomRequests.enabled())
		{
			boolean own = false;
			for (Request request : PhantomRequests.getInstance().wanted())
			{
				final ItemTemplate item = ItemData.getInstance().getTemplate(request.item());
				final boolean mine = request.owner() == player.getObjectId();
				own |= mine;
				ads.add(new Ad("request", (mine ? (en ? "Your notice. BUYING " : "Твоё объявление. КУПЛЮ ") : (en ? "BUYING " : "КУПЛЮ ")) + (item == null ? "#" + request.item() : item.getName()) + ", " + money(request.missing()) + (en ? " pcs, " : " шт. по ") + money(request.price()) + (mine ? "" : (en ? " each, ask " : ", спросить ") + request.name()), mine ? (en ? "My wants" : "Мне собрали") : en ? "Post mine" : "Своё", "_bbspage mail wanted"));
			}
			if (!own)
			{
				ads.add(new Ad("request", en ? "Your notice could be here: BUYING, and residents bring it" : "Место для твоего «куплю»: жители принесут, пока тебя нет", en ? "Post" : "Подать", "_bbspage mail wanted"));
			}
		}
		// Тайны редакция не печатает и в объявлениях.
		ads.removeIf(ad -> PhantomOutcast.named(null, ad.text()));
		return ads;
	}

	private List<Ad> clans(long now, boolean en)
	{
		if (now >= _clansUntil)
		{
			_clansUntil = now + CLANS_GAP;
			final List<Ad> clans = new ArrayList<>();
			for (Clan clan : PhantomHunterClans.getInstance().recruiting())
			{
				if (clans.size() < CLANS)
				{
					clans.add(new Ad("clan", (en ? "Clan " : "Клан ") + clan.getName() + (clan.getLevel() == 0 ? "" : en ? ", level " + clan.getLevel() : ", " + clan.getLevel() + "-й уровень") + (en ? ", is recruiting. Leader: " : ", берёт людей. Глава ") + clan.getLeaderName(), en ? "Clans" : "К кланам", "_bbspage clan"));
				}
			}
			_clans = List.copyOf(clans);
		}
		return _clans;
	}

}
