// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.network.clientpackets.RequestJoinAlly;

/**
 * L2Hub: игрок зовёт клан охотников в свой альянс (docs/PHANTOMS.md, раздел 4.156; {@code HunterClanAllyAccept} в PhantomHunters.ini; отзыв пользователя на 1.0.10).
 * <ul>
 * <li>заявка — штатное {@code /allyinvite} по цели: врезка в {@code RequestJoinAlly} после проверок Mobius ({@code checkAllyJoinCondition}) и {@code setRequest};
 * окна «вступить в альянс?» у фантома нет, отвечает сервер через пару секунд;</li>
 * <li>отвечает только глава клана охотников; не охотник, не глава, чужой клан или ключ выключен — приглашение отклонено без реплики;</li>
 * <li>согласен, если клан ни в каком союзе, войны между кланами нет ни с одной стороны (Mobius проверяет только объявленную игроком), глава не в обиде на игрока
 * и Mobius ещё раз пропускает {@code checkAllyJoinCondition}; вступление — как {@code RequestAnswerJoinAlly}, без своего обхода правил;</li>
 * <li>ответ — строка от имени главы в системный чат и шёпот от мозгов (без мозгов — заготовка на языке мира при согласии), принятие — в «Летопись».</li>
 * </ul>
 * Союз дальше живёт по правилам {@link PhantomClanPower}: война или ссора глав разрывают его, как у союзов охотников между собой.
 */
public final class PhantomAlly
{
	private static final Logger LOGGER = Logger.getLogger(PhantomAlly.class.getName());

	/** Через столько глава отвечает, мс; запрос Mobius живёт 15 с. */
	private static final int ANSWER_MIN = 2000;
	private static final int ANSWER_MAX = 5000;
	/** Реплика о союзе тому же игроку — не чаще. */
	private static final long SAY_GAP = 10000;

	private static final String[] YES = { "Договорились, мы с вами.", "Союз так союз. Зови, если что.", "По рукам! Клан в деле." };
	private static final String[] YES_EN = { "Deal, we are with you.", "Alliance it is. Call us if you need us.", "Shake on it! The clan is in." };

	/** Чем кончился последний ответ: для самопроверки. */
	private volatile String _last = "";

	private PhantomAlly()
	{
	}

	/**
	 * Из {@code RequestJoinAlly}: Mobius проверил условия и поставил запрос ({@code setRequest}), ответа ждём здесь.
	 * @param player кто зовёт, глава альянса
	 * @param phantom кого зовут
	 */
	public void onInvited(Player player, Player phantom)
	{
		// Глава — герой под ИИ (раздел 4.250): союз решает хозяин. Без ответа запрос истечёт сам.
		if (PhantomGuests.is(phantom))
		{
			return;
		}
		ThreadPool.schedule(() -> answer(player, phantom), Rnd.get(ANSWER_MIN, ANSWER_MAX));
	}

	private void answer(Player player, Player phantom)
	{
		synchronized (PhantomHunterClans.getInstance())
		{
			try
			{
				_last = decide(player, phantom);
			}
			catch (Exception e)
			{
				_last = "error";
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": answer of " + phantom.getName() + " to " + player.getName() + " failed.", e);
			}
			finally
			{
				// Как RequestAnswerJoinAlly: запрос снимается с обеих сторон. Истёк или сменился — не наш.
				if (phantom.getRequest().getPartner() == player)
				{
					phantom.getRequest().onRequestResponse();
				}
			}
		}
	}

	/**
	 * @return итог: accepted, declined, refused: …, gone, mobius
	 */
	private String decide(Player player, Player phantom)
	{
		if (!player.isOnline() || (World.getPlayer(phantom.getObjectId()) == null))
		{
			return "gone";
		}
		// Кто-то из двоих уже занят другим запросом. Пустой запрос — не отказ: Mobius на каждый запрос ставит таймер сброса на 15 с, и таймер
		// прошлого приглашения сносит новое, если звать чаще (у живого так же). Условия Mobius ниже проверяются заново.
		final Player partner = phantom.getRequest().getPartner();
		final Player asked = player.getRequest().getPartner();
		if (((partner != null) && (partner != player)) || ((asked != null) && (asked != phantom)) || ((asked == phantom) && !(player.getRequest().getRequestPacket() instanceof RequestJoinAlly)))
		{
			return "gone";
		}

		final Clan clan = phantom.getClan();
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		if (!PhantomHuntersConfig.HUNTER_CLAN_ALLY_ACCEPT || (template == null) || !template.isHunter() || (clan == null) || !phantom.isClanLeader() || !PhantomHunterClans.isHunterClan(clan))
		{
			player.sendMessage(tr("Приглашение в альянс отклонено."));
			return "declined";
		}

		final Clan playerClan = player.getClan();
		String refusal = null;
		String why = null;
		if (playerClan == null)
		{
			refusal = tr("Ты уже не в клане.");
			why = "у игрока больше нет клана";
		}
		else if (clan.getAllyId() != 0)
		{
			refusal = tr("Мы уже в союзе ") + "«" + clan.getAllyName() + "».";
			why = "твой клан уже в другом союзе";
		}
		else if (clan.isAtWarWith(playerClan.getId()) || playerClan.isAtWarWith(clan.getId()))
		{
			refusal = tr("Между нашими кланами война — какой уж тут союз.");
			why = "ваши кланы воюют";
		}
		else if (PhantomRelations.getInstance().isEnemy(phantom, player))
		{
			refusal = tr("С тобой в союз не пойду.");
			why = "ты на него в обиде";
		}
		if (refusal != null)
		{
			tell(player, phantom, refusal);
			LOGGER.info(getClass().getSimpleName() + ": " + phantom.getName() + " (clan " + clan.getName() + ") refuses the alliance of " + player.getName() + ": " + why + ".");
			PhantomChat.getInstance().hunterEvent(phantom, player, "ALLY", "Игрок " + player.getName() + " зовёт твой клан в свой альянс, а ты отказал: " + why + ". Ответь ему коротко.", null, SAY_GAP, true);
			return "refused: " + why;
		}

		// Как RequestAnswerJoinAlly: условия Mobius ещё раз, причину отказа он сам сообщит игроку.
		if (!playerClan.checkAllyJoinCondition(player, phantom))
		{
			LOGGER.info(getClass().getSimpleName() + ": Mobius does not let clan " + clan.getName() + " join alliance " + playerClan.getAllyName() + ".");
			return "mobius";
		}
		clan.setAllyId(playerClan.getAllyId());
		clan.setAllyName(playerClan.getAllyName());
		clan.setAllyPenaltyExpiryTime(0, 0);
		clan.changeAllyCrest(playerClan.getAllyCrestId(), true);
		clan.updateClanInDB();

		final boolean en = "en".equals(L2HubWorldConfig.LANGUAGE);
		player.sendMessage(en ? "Clan " + clan.getName() + " joined your alliance " + playerClan.getAllyName() + "." : "Клан «" + clan.getName() + "» вступил в твой альянс «" + playerClan.getAllyName() + "».");
		LOGGER.info(getClass().getSimpleName() + ": clan " + clan.getName() + " of " + phantom.getName() + " joined alliance " + playerClan.getAllyName() + " of " + player.getName() + ".");
		PhantomNews.post("clan", en ? "Clan " + clan.getName() + " joined alliance " + playerClan.getAllyName() : "Клан «" + clan.getName() + "» вошёл в союз «" + playerClan.getAllyName() + "»", phantom.getName(), phantom);
		final String[] pool = en ? YES_EN : YES;
		PhantomChat.getInstance().hunterEvent(phantom, player, "ALLY", "Игрок " + player.getName() + " позвал твой клан в свой альянс «" + playerClan.getAllyName() + "», и ты согласился. Ответь ему коротко.", pool[Rnd.get(pool.length)], SAY_GAP, true);
		return "accepted";
	}

	private static void tell(Player player, Player phantom, String text)
	{
		player.sendMessage(phantom.getName() + ": " + text);
	}

	// ---------- Самопроверка ----------

	/**
	 * {@code HuntersSelfTest = ALLYINVITE} (только на копии базы: кланы и союзы ложатся в базу). Охотник играет живого: клан 5-го уровня и альянс. Пакет
	 * {@code RequestJoinAlly} идёт от него целиком, через врезку: ключ выключен — отказ; клан охотников вступает; второй раз Mobius не пускает уже вступивший;
	 * пока глава думает, его клан ушёл в другой союз — отказ; война со стороны клана охотников — отказ; глава третьего клана в обиде — отказ; война снята — второй клан вступает;
	 * в альянсе предел кланов Mobius — запроса нет. Кланы распускаются.
	 * @param world охотники в мире
	 */
	static void selfTest(List<Player> world)
	{
		ThreadPool.execute(() -> getInstance().runSelfTest(world));
	}

	private void runSelfTest(List<Player> world)
	{
		final String tag = "SelfTest ALLYINVITE: ";
		final List<String> failed = new ArrayList<>();
		final boolean key = PhantomHuntersConfig.HUNTER_CLAN_ALLY_ACCEPT;
		final long now = System.currentTimeMillis();
		final PhantomHunterClans clans = PhantomHunterClans.getInstance();
		final List<Clan> made = new ArrayList<>();
		final List<Player> used = new ArrayList<>();
		try
		{
			final List<Player> free = new ArrayList<>();
			for (Player hunter : world)
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(hunter.getName());
				if ((template != null) && template.isHunter() && !template.isReaper() && PhantomHunterClans.canFound(hunter, now) && !clans.isLoner(hunter) && !hunter.isDead() && !hunter.isProcessingRequest())
				{
					free.add(hunter);
				}
			}
			if (free.size() < 4)
			{
				LOGGER.warning(tag + "needs four hunters who can found a clan, found " + free.size() + ".");
				LOGGER.info(tag + "done, nothing to test.");
				return;
			}
			final Player living = free.get(0);
			final Player leaderA = free.get(1);
			final Player leaderB = free.get(2);
			final Player leaderC = free.get(3);
			used.addAll(List.of(living, leaderA, leaderB, leaderC));

			final Clan playerClan;
			final Clan clanA;
			final Clan clanB;
			final Clan clanC;
			synchronized (clans)
			{
				String name = PhantomClans.TEST_CLAN;
				for (int i = 2; ClanTable.getInstance().getClanByName(name) != null; i++)
				{
					name = PhantomClans.TEST_CLAN + i;
				}
				playerClan = ClanTable.getInstance().createClan(living, name);
				if (playerClan == null)
				{
					LOGGER.warning(tag + living.getName() + " could not create clan " + name + ", stop.");
					return;
				}
				made.add(playerClan);
				playerClan.changeLevel(5);
				String ally = "L2HubAlly";
				for (int i = 2; ClanTable.getInstance().isAllyExists(ally); i++)
				{
					ally = "L2HubAlly" + i;
				}
				playerClan.createAlly(living, ally);
				clanA = clans.found(leaderA, PhantomHunterClans.fallbackName(), "self-test");
				if (clanA != null)
				{
					made.add(clanA);
				}
				clanB = clans.found(leaderB, PhantomHunterClans.fallbackName(), "self-test");
				if (clanB != null)
				{
					made.add(clanB);
				}
				clanC = clans.found(leaderC, PhantomHunterClans.fallbackName(), "self-test");
				if (clanC != null)
				{
					made.add(clanC);
				}
			}
			if ((playerClan.getAllyId() != playerClan.getId()) || (clanA == null) || (clanB == null) || (clanC == null))
			{
				LOGGER.warning(tag + "setup failed: alliance " + playerClan.getAllyId() + ", clans " + clanA + ", " + clanB + ", " + clanC + ", stop.");
				return;
			}
			PhantomClans.getInstance().testPlayer(living);
			LOGGER.info(tag + living.getName() + " plays the living player, clan " + playerClan.getName() + ", alliance " + playerClan.getAllyName() + "; hunter clans " + clanA.getName() + " (" + leaderA.getName() + "), " + clanB.getName() + " (" + leaderB.getName() + "), " + clanC.getName() + " (" + leaderC.getName() + ").");

			// 1. Ключ выключен: отказ без вступления, запрос снят.
			PhantomHuntersConfig.HUNTER_CLAN_ALLY_ACCEPT = false;
			String outcome = invite(living, leaderA);
			check(tag, failed, "1. ключ выключен: отказ", "declined".equals(outcome) && (clanA.getAllyId() == 0) && free(living, leaderA), outcome);
			PhantomHuntersConfig.HUNTER_CLAN_ALLY_ACCEPT = true;

			// 2. Согласие: клан A в альянсе игрока, запрос снят.
			outcome = invite(living, leaderA);
			check(tag, failed, "2. клан охотников вступил в альянс", "accepted".equals(outcome) && (clanA.getAllyId() == playerClan.getId()) && playerClan.getAllyName().equals(clanA.getAllyName()) && free(living, leaderA), outcome + ", ally " + clanA.getAllyId());

			// 3. Уже в союзе: Mobius отказывает до запроса, ответа не ждём.
			final boolean asked = new Probe(living, leaderA).fire();
			check(tag, failed, "3. уже в союзе: Mobius не ставит запрос", !asked && free(living, leaderA) && (clanA.getAllyId() == playerClan.getId()), "запрос " + asked);

			// 4. Пока глава думает, его клан ушёл в другой союз: отказ.
			_last = "";
			final boolean asked4 = new Probe(living, leaderB).fire();
			synchronized (clans)
			{
				clanB.changeLevel(5);
				clanB.createAlly(leaderB, "L2HubOther" + Rnd.get(1000, 10000));
			}
			outcome = await();
			check(tag, failed, "4. клан ушёл в другой союз, пока думал: отказ", asked4 && outcome.startsWith("refused") && (clanB.getAllyId() == clanB.getId()) && free(living, leaderB), outcome);
			synchronized (clans)
			{
				clanB.setAllyId(0);
				clanB.setAllyName(null);
				clanB.setAllyPenaltyExpiryTime(0, 0);
				clanB.updateClanInDB();
			}

			// 5. Война со стороны клана охотников (Mobius видит только объявленную игроком): отказ.
			PhantomCompat.declareWar(clanB, playerClan);
			outcome = invite(living, leaderB);
			check(tag, failed, "5. клан охотников воюет с кланом игрока: отказ", outcome.startsWith("refused") && (clanB.getAllyId() == 0) && free(living, leaderB), outcome);
			PhantomCompat.endWar(clanB, playerClan);

			// 6. Глава третьего клана в обиде на игрока: отказ. Три убийства — с запасом над порогом: обида остывает.
			final PhantomRelations relations = PhantomRelations.getInstance();
			for (int i = 0; i < 3; i++)
			{
				relations.record(leaderC, living, PhantomRelations.Kind.KILLED);
			}
			outcome = invite(living, leaderC);
			check(tag, failed, "6. глава в обиде: отказ", relations.isEnemy(leaderC, living) && outcome.startsWith("refused") && (clanC.getAllyId() == 0), outcome);

			// 7. Война снята: второй клан вступает, в альянсе трое — предел Mobius по умолчанию (AltMaxNumOfClansInAlly = 3).
			outcome = invite(living, leaderB);
			check(tag, failed, "7. война снята: второй клан тоже вступил", "accepted".equals(outcome) && (clanB.getAllyId() == playerClan.getId()) && (ClanTable.getInstance().getClanAllies(playerClan.getId()).size() == 3), outcome);

			// 8. Альянс полон: Mobius отказывает до запроса.
			final boolean asked8 = new Probe(living, leaderC).fire();
			check(tag, failed, "8. в альянсе предел кланов: Mobius не ставит запрос", !asked8 && (clanC.getAllyId() == 0) && free(living, leaderC), "запрос " + asked8);

			LOGGER.info(tag + "done: " + (8 - failed.size()) + " ok, " + failed.size() + " wrong" + (failed.isEmpty() ? "." : ": " + failed));
		}
		catch (Exception e)
		{
			LOGGER.log(Level.WARNING, tag + "failed", e);
			LOGGER.info(tag + "done, stopped by an exception.");
		}
		finally
		{
			PhantomHuntersConfig.HUNTER_CLAN_ALLY_ACCEPT = key;
			PhantomClans.getInstance().testPlayer(null);
			synchronized (clans)
			{
				for (Clan clan : made)
				{
					clan.setAllyId(0);
					clan.setAllyName(null);
					clan.setAllyPenaltyExpiryTime(0, 0);
					clan.updateClanInDB();
				}
				for (Clan clan : made)
				{
					ClanTable.getInstance().destroyClan(clan.getId());
				}
			}
			for (Player player : used)
			{
				player.setClanJoinExpiryTime(0);
				player.setClanCreateExpiryTime(0);
				ThreadPool.execute(() -> PhantomCompat.store(player));
			}
		}
	}

	/**
	 * @return итог ответа на {@code RequestJoinAlly} от {@code from}; запрос не поставлен — «not asked»
	 */
	private String invite(Player from, Player to) throws Exception
	{
		_last = "";
		if (!new Probe(from, to).fire())
		{
			return "not asked";
		}
		return await();
	}

	private String await() throws InterruptedException
	{
		final long deadline = System.currentTimeMillis() + ANSWER_MAX + 3000;
		while (_last.isEmpty() && (System.currentTimeMillis() < deadline))
		{
			Thread.sleep(200);
		}
		Thread.sleep(200);
		return _last.isEmpty() ? "no answer" : _last;
	}

	private static boolean free(Player a, Player b)
	{
		return !a.getRequest().isProcessingRequest() && !b.getRequest().isProcessingRequest();
	}

	private static void check(String tag, List<String> failed, String name, boolean ok, String detail)
	{
		LOGGER.info(tag + (ok ? "ok " : "WRONG ") + name + (detail.isEmpty() ? "" : " (" + detail + ")"));
		if (!ok)
		{
			failed.add(name);
		}
	}

	/** {@code RequestJoinAlly} от охотника без клиента: игрок подставлен вместо клиента, цель — как после чтения пакета. */
	private static class Probe extends RequestJoinAlly
	{
		private final Player _from;

		Probe(Player from, Player to) throws ReflectiveOperationException
		{
			_from = from;
			final Field field = RequestJoinAlly.class.getDeclaredField("_id");
			field.setAccessible(true);
			field.setInt(this, to.getObjectId());
		}

		@Override
		protected Player getPlayer()
		{
			return _from;
		}

		/**
		 * @return запрос поставлен: дальше отвечает глава
		 */
		boolean fire()
		{
			runImpl();
			return _from.getRequest().isProcessingRequest();
		}
	}

	public static PhantomAlly getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomAlly INSTANCE = new PhantomAlly();
	}
}
