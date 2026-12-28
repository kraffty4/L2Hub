// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.config.custom.L2HubWorldConfig;

/**
 * L2Hub, Эпилог: можно ли говорить локальным банкам реплик — {@link LocalReplyBank}, {@link HumanChatFallback}, сценам
 * {@link LocalCityDialogues}, {@link LocalPartyDialogues}, {@link LocalClanDialogues}, {@link LocalHeroDialogues}.<br>
 * Банки только по-русски и не переводятся (решение автора 2026-12-14): в английском мире ({@code L2HubLanguage = en}) они молчат,
 * а на их месте то же, что на других хрониках, — мозги, если они есть, иначе английские заготовки {@link PhantomSpeech}, иначе ничего.
 * Русский мир — как раньше. Любой новый вход в банк или сцену — только за этой проверкой.
 */
public final class LocalChatBanks
{
	/**
	 * @return язык мира не английский — русские банки и сцены могут говорить
	 */
	public static boolean maySpeak()
	{
		return !"en".equals(L2HubWorldConfig.LANGUAGE);
	}

	private LocalChatBanks()
	{
	}
}
