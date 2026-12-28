// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Folk;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Kind;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Legend;
import org.l2jmobius.gameserver.managers.phantom.PhantomLegendModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomPot.Stake;
import org.l2jmobius.gameserver.managers.phantom.PhantomTraditionModel.Tradition;

/**
 * L2Hub: самопроверка истории мира в живом мире ({@code HuntersSelfTest = HISTORY}). Пишет настоящую легенду и собирает настоящие взносы — только на копии базы.
 */
final class PhantomHistoryTest
{
	private static final Logger LOGGER = Logger.getLogger(PhantomHistoryTest.class.getName());

	private PhantomHistoryTest()
	{
	}

	private static void say(boolean ok, String text)
	{
		LOGGER.info("SelfTest HISTORY: " + (ok ? "ok: " : "WRONG: ") + text);
	}

	static void start(List<Player> world)
	{
		if (!PhantomLegends.enabled() || !PhantomHerald.enabled() || !PhantomTraditions.enabled())
		{
			say(false, "turn on HunterLegends, HunterHerald and HunterTraditions first");
			return;
		}
		final long now = System.currentTimeMillis();
		final List<Player> people = new ArrayList<>(world);
		people.removeIf(player -> PhantomManager.getInstance().isSecret(player));
		// Рассказать может только тот, кто в городе: участники — оттуда.
		people.sort(Comparator.comparingInt((Player player) -> PhantomCompat.isInTown(player) ? 0 : 1));
		if (people.size() < 2)
		{
			say(false, "no phantoms in the world");
			return;
		}
		final boolean en = PhantomLegends.en();
		final Player first = people.get(0);
		final Player second = people.get(1);
		final String mark = "selftest:" + now;
		final String outcome = en ? first.getName() + " won the test bout." : first.getName() + " победил в проверочном бою.";
		PhantomLegends.getInstance().add(mark, Kind.QUARREL, now, "", en ? "the test bout" : "проверочный бой", outcome, en ? "self test" : "самопроверка", List.of(new Folk(first.getObjectId(), first.getName(), Role.WINNER), new Folk(second.getObjectId(), second.getName(), Role.LOSER)));
		// Вторая запись той же отметки итог не меняет.
		PhantomLegends.getInstance().add(mark, Kind.QUARREL, now, "", "?", "?", "?", List.of());
		PhantomArchive.run("history test", 1, () -> legend(mark, outcome, first, second));
		people.stream().filter(player -> PhantomTownStop.safe(player) && !player.isInStoreMode()).max(Comparator.comparingLong(Player::getAdena)).ifPresentOrElse(rich ->
		{
			PhantomTraditions.getInstance().test(rich, now);
			LOGGER.info("SelfTest HISTORY: " + rich.getName() + " calls people, wait about 21 min.");
		}, () -> say(false, "nobody is free to organize"));
	}

	private static void legend(String mark, String outcome, Player winner, Player loser) throws SQLException
	{
		final int id = PhantomArchive.select("SELECT id FROM l2hub_legends WHERE mark = ?", rs -> rs.getInt(1), mark).stream().findFirst().orElse(0);
		final Legend legend = PhantomLegends.getInstance().legend(id);
		say((legend != null) && outcome.equals(legend.outcome()), "the legend is stored once, outcome: " + (legend == null ? "none" : legend.outcome()));
		final String ask = PhantomLegends.en() ? "heard about the quarrel?" : "слышал про ссору?";
		final String his = PhantomLegends.getInstance().answer(winner, ask);
		final String other = PhantomLegends.getInstance().answer(loser, ask);
		say((his != null) && (other != null) && !his.equals(other), "winner: " + his + " | loser: " + other);
		PhantomLegends.getInstance().hurry();
		for (String page : new String[] { "", "archive", "records", "market", "legend " + id, "who " + winner.getObjectId() })
		{
			final String html = PhantomHerald.page(winner, ("_bbshubpaper " + page).strip().split(" "));
			say((html != null) && (html.length() < 14000), "herald page \"" + page + "\": " + (html == null ? "none" : html.length() + " chars"));
		}
	}

	/** Собрание самопроверки кончилось: у каждой суммы один исход, и сходится итог. */
	static void finished(Tradition tradition, boolean done, List<String> purposes) throws SQLException
	{
		long sum = 0;
		int open = 0;
		int stakes = 0;
		for (String purpose : purposes)
		{
			for (Stake stake : PhantomPot.stakes(purpose))
			{
				sum += stake.amount();
				stakes++;
				open += "HELD".equals(stake.state()) ? 1 : 0;
			}
		}
		say((open == 0) && ((stakes > 0) || !tradition.kind().money()), tradition.kind() + " by " + tradition.name() + (done ? " is held" : " fell apart") + ", stakes " + stakes + ", adena " + sum + ", undecided " + open + ", budget " + PhantomHuntersConfig.HUNTER_TRADITION_BUDGET + "%");
	}
}