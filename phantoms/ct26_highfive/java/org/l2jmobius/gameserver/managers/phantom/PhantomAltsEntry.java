// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.clan.Clan;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.managers.ShortcutStateSync;
import org.l2jmobius.gameserver.network.serverpackets.ActionFailed;
import org.l2jmobius.gameserver.network.serverpackets.Die;
import org.l2jmobius.gameserver.network.serverpackets.EtcStatusUpdate;
import org.l2jmobius.gameserver.network.serverpackets.ExBasicActionList;
import org.l2jmobius.gameserver.network.serverpackets.ExGetBookMarkInfoPacket;
import org.l2jmobius.gameserver.network.serverpackets.ExPartyPetWindowAdd;
import org.l2jmobius.gameserver.network.serverpackets.ExRotation;
import org.l2jmobius.gameserver.network.serverpackets.ExShowContactList;
import org.l2jmobius.gameserver.network.serverpackets.ExStorageMaxCount;
import org.l2jmobius.gameserver.network.serverpackets.ExUISetting;
import org.l2jmobius.gameserver.network.serverpackets.ExVoteSystemInfo;
import org.l2jmobius.gameserver.network.serverpackets.FriendList;
import org.l2jmobius.gameserver.network.serverpackets.HennaInfo;
import org.l2jmobius.gameserver.network.serverpackets.ItemList;
import org.l2jmobius.gameserver.network.serverpackets.MyTargetSelected;
import org.l2jmobius.gameserver.network.serverpackets.PartySmallWindowAll;
import org.l2jmobius.gameserver.network.serverpackets.PledgeShowMemberListAll;
import org.l2jmobius.gameserver.network.serverpackets.PledgeSkillList;
import org.l2jmobius.gameserver.network.serverpackets.PledgeStatusChanged;
import org.l2jmobius.gameserver.network.serverpackets.QuestList;
import org.l2jmobius.gameserver.network.serverpackets.SkillCoolTime;
import org.l2jmobius.gameserver.network.serverpackets.UserInfo;
import org.l2jmobius.gameserver.network.serverpackets.ValidateLocation;

/**
 * L2Hub: показать клиенту героя, который уже стоит в мире (docs/PHANTOMS.md, раздел 4.198). Те же пакеты и в том же порядке, что шлёт {@code EnterWorld}, но без появления в мире
 * ({@code spawnMe} для стоящего — дубль), без чтения эффектов из базы и без наград за вход: герой никуда не выходил. Вокруг него всё показывается, как в {@code RequestRecordInfo}.
 */
final class PhantomAltsEntry
{
	/** Пока клиент грузил место, герой ушёл дальше этого — показать новое место обычным телепортом. */
	private static final int MOVED_AWAY = 2000;

	private PhantomAltsEntry()
	{
	}

	/**
	 * @param loaded место, которое клиент загрузил
	 */
	static void show(Player hero, Location loaded)
	{
		hero.sendPacket(new UserInfo(hero));
		final Clan clan = hero.getClan();
		if (clan != null)
		{
			hero.sendPacket(new PledgeSkillList(clan));
			hero.sendPacket(new PledgeShowMemberListAll(clan, hero));
			hero.sendPacket(new PledgeStatusChanged(clan));
		}
		if (PlayerConfig.STORE_UI_SETTINGS)
		{
			hero.sendPacket(new ExUISetting(hero));
		}
		hero.getMacros().sendUpdate();
		hero.sendPacket(new ItemList(hero, false));
		hero.sendPacket(new ExGetBookMarkInfoPacket(hero));
		ShortcutStateSync.send(hero);
		hero.sendPacket(ExBasicActionList.STATIC_PACKET);
		hero.sendPacket(new HennaInfo(hero));
		hero.sendPacket(new QuestList(hero));
		hero.sendPacket(new ExRotation(hero.getObjectId(), hero.getHeading()));
		hero.updateEffectIcons();
		hero.sendPacket(new EtcStatusUpdate(hero));
		hero.sendPacket(new ExStorageMaxCount(hero));
		hero.sendPacket(new FriendList(hero));
		hero.sendSkillList();
		hero.sendPacket(new SkillCoolTime(hero));
		if (PlayerConfig.NEVIT_ENABLED)
		{
			hero.sendPacket(new ExVoteSystemInfo(hero));
		}
		hero.sendPacket(new ExShowContactList(hero));
		party(hero);

		if (hero.isDead())
		{
			hero.sendPacket(new Die(hero));
		}
		else if ((loaded != null) && (hero.calculateDistance3D(loaded) > MOVED_AWAY))
		{
			// Клиент сам попросит всё вокруг, как после любого телепорта.
			hero.teleToLocation(hero.getLocation(), false);
			return;
		}
		around(hero);
		steer(hero);
		hero.broadcastUserInfo();
		hero.sendPacket(new ValidateLocation(hero));
		hero.sendPacket(ActionFailed.STATIC_PACKET);
	}

	private static void party(Player hero)
	{
		final Party party = hero.getParty();
		if (party == null)
		{
			return;
		}
		hero.sendPacket(new PartySmallWindowAll(hero, party));
		for (Player member : party.getMembers())
		{
			final Summon summon = member.getSummon();
			if (summon != null)
			{
				hero.sendPacket(new ExPartyPetWindowAdd(summon));
			}
		}
	}

	private static void around(Player hero)
	{
		World.forEachVisibleObject(hero, WorldObject.class, object ->
		{
			if (object.isVisibleFor(hero))
			{
				object.sendInfo(hero);
				if (object.isCreature() && object.asCreature().hasAI())
				{
					object.asCreature().getAI().describeStateToPlayer(hero);
				}
			}
		});
	}

	/** Бой продолжается тем же ударом по той же цели; просто шёл или сидел — встаёт и ждёт хозяина. */
	private static void steer(Player hero)
	{
		if (hero.isDead())
		{
			return;
		}
		final Intention intention = hero.getAI().getIntention();
		final WorldObject target = hero.getTarget();
		if ((intention == Intention.ATTACK) || (intention == Intention.CAST) || hero.isCastingNow())
		{
			if ((target != null) && target.isCreature())
			{
				final Creature creature = target.asCreature();
				hero.sendPacket(new MyTargetSelected(hero, creature));
			}
			return;
		}
		hero.stopMove(null);
		hero.setTarget(null);
		hero.getAI().setIntentionIdle();
		if (hero.isSitting())
		{
			hero.standUp();
		}
	}
}