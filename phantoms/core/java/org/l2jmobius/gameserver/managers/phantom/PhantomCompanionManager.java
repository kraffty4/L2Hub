// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomPartyConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.entity.Location;
import org.l2jmobius.gameserver.entity.World;
import org.l2jmobius.gameserver.entity.WorldObject;
import org.l2jmobius.gameserver.entity.actor.Creature;
import org.l2jmobius.gameserver.entity.actor.Playable;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.actor.Summon;
import org.l2jmobius.gameserver.entity.actor.instance.Monster;
import org.l2jmobius.gameserver.entity.groups.Party;
import org.l2jmobius.gameserver.entity.groups.PartyDistributionType;
import org.l2jmobius.gameserver.entity.item.instance.Item;
import org.l2jmobius.gameserver.entity.zone.ZoneId;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.managers.phantom.HuntSpotData.HuntSpot;
import org.l2jmobius.gameserver.managers.phantom.PhantomChat.Event;
import org.l2jmobius.gameserver.managers.phantom.PhantomOrders.Order;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.mechanics.skill.enums.SkillFinishType;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.taskmanagers.AutoPlayTaskManager;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;
import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

/**
 * L2Hub: напарники — фантомы в пати с живым игроком (этап 2: пати, follow, assist, защита, догоняющий телепорт).<br>
 * Владелец зовёт напарника через .buddy — тот сразу вступает в пати (или по /invite: приглашение принимает сервер, {@code RequestJoinParty}). В пати напарник держится сзади-сбоку от владельца, бьёт цель владельца, когда тот в бою, защищает себя и пати,
 * а отставшего или застрявшего телепортирует к владельцу. Владелец вышел из игры — через {@link PhantomPartyConfig#PHANTOM_OWNER_LOGOUT_GRACE} секунд напарник уходит из мира.<br>
 * Бой — родным AI игрока (намерения ATTACK и MOVE_TO), без AutoPlay: он для живых игроков выключен ({@code EnableAutoPlay = False}).<br>
 * Охотник в пати (патч 0027) бьёт и своими скиллами из AutoUse, маг — только ими; AutoUse в пати работает ради банок. Подбирает вещи на земле рядом.
 */
public class PhantomCompanionManager
{
	private static final Logger LOGGER = Logger.getLogger(PhantomCompanionManager.class.getName());

	private static final long TICK_INTERVAL = 1000;
	/** Быстрый проход между тиками: следующий каст мага и хилера, раздел 4.130. */
	private static final long PACE_INTERVAL = 200;
	/** Сколько бой держится без нового приказа и без каста: тик охотника — 2 с. */
	private static final long PACE_HOLD = 2400;
	/** Автобафф проверяет набор не чаще этого. Танцы живут 120 секунд: дырка в них не длиннее интервала. */
	private static final long AUTO_BUFF_CHECK = 15000;
	/** Самопроверка: столько ждать, чтобы тик заведомо прошёл; столько дать бафферу на владельца. */
	private static final long AUTO_BUFF_SETTLE = 2500;
	private static final long AUTO_BUFF_OWNER_WAIT = 20000;
	/** Боец дальше своей дальности на этот запас считается не дошедшим до цели: цель могла шагнуть, а обход ей не нужен. */
	private static final int REACH_SLACK = 50;
	/** Напарник держится сзади-сбоку от владельца на этом расстоянии. */
	private static final int SLOT_DISTANCE = 90;
	/** Ближе этого к своему месту — стоит. */
	private static final int SETTLED_RANGE = 120;
	/** Новый путь — только если место уехало дальше этого (владелец убежал), чтобы не дёргаться каждый тик. */
	private static final int REPATH_DELTA = 100;
	/** Столько тиков подряд почти не сдвинулся, хотя должен бежать, — застрял: телепорт на место. */
	private static final int STUCK_TICKS = 4;
	/** В режиме «стой» дальше этого от своей точки (догонял обидчика) — возвращается. */
	private static final int STAY_LEASH = 250;
	/** Противник дальше этого от владельца — бросить и вернуться к владельцу. */
	private static final int CHASE_LEASH = 1800;
	/** Отпустили словами («пока») — уходит через столько миллисекунд, успев попрощаться. */
	private static final long LEAVE_DELAY = 8000;
	/** Дальше этого окно NPC в Interlude обрезается (AbstractHtmlPacket), а клиент может упасть: самопроверка следит за окном .buddy. */
	private static final int WINDOW_LIMIT = 8192;
	private static final int PACK_WINDOW_LIMIT = 17200;
	/** У владельца в бою меньше этого HP (%) — хилер говорит «держись». */
	private static final int OWNER_LOW_HP = 30;
	/** Охотник в пати подбирает, что лежит ближе этого (адену, брошенную игроком, и вещи на земле). */
	private static final int PICKUP_RANGE = 300;
	// «Кач тут» (патч 0028). Опыт пати делится в AltPartyRange (1500) от моба — держаться ближе.
	/** Владелец стоит или сидит («сижу, качай»): бить свободных мобов в этом радиусе вокруг него — почти на всю дистанцию опыта (патч 0029, было 900). */
	private static final int HUNT_RADIUS = 1300;
	/** Владелец бежит: только тех, кто у него под ногами. */
	private static final int HUNT_RUN_RADIUS = 450;
	/** Дальше этого от владельца — бросить цель и догнать; владелец бежит — короче. */
	static final int HUNT_LEASH = 1450;
	static final int HUNT_RUN_LEASH = 700;
	/** «Кач тут»: моб, которого уже бьёт кто-то из пати, считается дальше на столько — напарники расходятся по разным мобам. */
	private static final int HUNT_SPREAD = 400;
	/** Сказали качать, а вокруг столько времени ни одного свободного моба и владелец стоит, мс: дальше ведёт на спот сам, как по «веди». */
	private static final long HUNT_EMPTY_WAIT = 15000;
	/** Как часто в пати проверяет банки, мс. */
	private static final long SUPPLY_INTERVAL = 30000;
	/** Охотник в пати живого: городские дела, когда пати пришла в город, — не чаще раза в столько, мс (как {@code PhantomHunterManager.TOWN_COOLDOWN}). */
	private static final long CHORES_GAP = 60000;
	/** Пати стоит в городе: городские дела снова — раз в столько, мс (как {@code PhantomHunterManager.TOWN_SOFT_COOLDOWN}). */
	private static final long CHORES_INTERVAL = 600000;
	/** Мобы сильнее владельца больше чем на столько уровней — не трогать самим (на них — только по его цели). */
	private static final int HUNT_LEVEL_UP = 6;
	// «Паровозик»: владелец идёт следом с задержкой Follow — пороги с запасом (патч 0030; было: ждать с 900, цель до 1400, телепорт с 2000).
	/** Владелец отстал дальше этого — ждать: новых мобов не брать. */
	private static final int LEAD_WAIT = 1600;
	/** Ждёт, пока владелец не подойдёт ближе этого, — потом снова качается. */
	private static final int LEAD_RESUME = 1000;
	/** Новое место по «веди» ищут не дальше этого. */
	private static final int LEAD_SPOT_RANGE = 12000;
	/** Отдыхают рядом с хозяином. */
	private static final int REST_NEAR = 400;
	/** Владелец дальше этого — идти к нему. */
	private static final int LEAD_RETURN = 2500;
	/** Владелец дальше этого — телепорт к нему. */
	private static final int LEAD_TELEPORT = 4000;
	/** Цель дальше этого от владельца — бросить и взять ближе (владелец идёт следом — с запасом). */
	private static final int LEAD_TARGET_RANGE = 3000;
	/**
	 * Свободных мобов искать в этом радиусе вокруг охотника (патч 0031, решение автора: «паровоз ищет мобов в большом радиусе, сижу-качай — вокруг игрока»).
	 */
	private static final int LEAD_RADIUS = 2500;
	/** Мобы сильнее охотника больше чем на столько уровней — самому не брать. */
	private static final int LEAD_LEVEL_UP = 5;

	public enum Mode
	{
		/** Идёт за владельцем, бьёт его цель, защищает пати. */
		ASSIST,
		/** Идёт за владельцем, только защищается и защищает пати. */
		FOLLOW,
		/** Стоит на месте, защищает только себя. */
		STAY,
		/** «Кач тут» (патч 0028): сам бьёт и добивает мобов вокруг владельца, держась рядом с ним; владелец бежит — догоняет и бьёт только тех, кто рядом с ним. */
		HUNT,
		/** «Паровозик» (патч 0029): охотник качается сам, родным AutoPlay, как на своём споте; владелец идёт следом. */
		LEAD
	}

	private static class Companion
	{
		final String name;
		volatile int ownerId;
		/** Идёт под патилидером, а не под хозяином ({@link #commander}). */
		volatile boolean led;
		volatile Mode mode = Mode.ASSIST;
		final AtomicReference<Monster> assistEnemy = new AtomicReference<>();
		final AtomicReference<Player> leaderTeleport = new AtomicReference<>();
		boolean waitingForZone;
		/** «Паровозик»: владелец отстал — ждёт его (до {@link #LEAD_RESUME}), новых мобов не берёт. */
		boolean leadWaiting;
		volatile long ownerAwaySince;
		/** С какого времени лежит мёртвым без реса; 0 — жив. */
		long deadSince;
		volatile Location stayAt;
		Location lastDestination;
		/** Где под лидером последний раз был пол геодаты ({@link #follow}). */
		Location leaderFloor;
		int lastX;
		int lastY;
		int lastZ;
		int stuckTicks;
		// События для реплик (этап 4): что было в прошлый тик.
		int ownerLevel;
		boolean ownerDead;
		boolean selfDead;
		/** Владелец получил уровень — подтянуться до него, когда бой кончится. */
		int relevelTo;
		/** Охотник, пришедший по крику (или принявший инвайт на споте): уровень свой, отпустили — назад на кач, а не из мира. */
		boolean hunter;
		/** Автобафф: следующая проверка набора; 0 — в ближайший тик (призыв, рес, новый уровень). */
		long nextAutoBuff;
		/** Банки в пати: следующая проверка; 0 — в ближайший тик. */
		long nextSupply;
		/** С какого времени в HUNT вокруг пусто, а владелец стоит; 0 — есть кого бить. */
		long huntEmptySince;
		/** Охотник в пати живого (раздел 4.146): прошлые городские дела, был ли в городе в прошлый тик и ждут ли дела после прихода в город. */
		long lastChores;
		boolean inTown;
		boolean choresDue;
		/** Что не продалось в лавке: после двух раз — NPC, как у охотника на кач ({@link PhantomHunterOutfit#townChores}). */
		final Map<Integer, Integer> unsold = new ConcurrentHashMap<>();

		Companion(String name)
		{
			this.name = name;
		}
	}

	/** Кого бьёт маг между тиками; {@code target == null} — хилер, цели выбирает сам. */
	private static class Pace
	{
		final Player phantom;
		final Creature target;
		volatile long until;

		Pace(Player phantom, Creature target, long until)
		{
			this.phantom = phantom;
			this.target = target;
			this.until = until;
		}
	}

	private static final Map<Integer, Pace> PACES = new ConcurrentHashMap<>();

	private final Map<String, Companion> _companions = new ConcurrentHashMap<>();
	private ScheduledFuture<?> _task;
	private int _pass;

	protected PhantomCompanionManager()
	{
	}

	/**
	 * Позвать напарника: появляется рядом с владельцем, подтянутый до его уровня (профа, скиллы, шмот), и ждёт приглашения в пати.
	 * @param owner кто зовёт
	 * @param template напарник
	 * @return текст ошибки для игрока или {@code null}
	 */
	public synchronized String summon(Player owner, PhantomTemplate template)
	{
		// Личная пачка (PersonalCompanions): помощник чужого клана или чужой сохранённой пачки не зовётся; в чужую пати зовёт только лидер.
		final String accessError = PersonalCompanionClans.access(owner, template);
		if (accessError != null)
		{
			return accessError;
		}
		if (template.getProfession() != null)
		{
			final String unavailable = checkProfessionAdmission(owner, template);
			if (unavailable != null)
			{
				return unavailable;
			}
		}
		final Party currentParty = owner.getParty();
		if (PersonalCompanions.personal(template) && (currentParty != null) && !isPartiedWith(owner, template) && (inviter(owner) == null))
		{
			return tr("Призвать помощника в пати может её лидер.");
		}
		if (!isPartiedWith(owner, template) && (PhantomCompat.availablePartySlots(owner) == 0))
		{
			return tr("В пати нет места для помощника.");
		}
		if (!PhantomsConfig.PHANTOMS_ENABLED)
		{
			return tr("Напарники выключены (EnablePhantoms в Phantoms.ini).");
		}

		if (template.isHunter())
		{
			return template.getName() + tr(" — не напарник, качается сам.");
		}

		if (owner.isDead() || owner.isInOlympiadMode() || owner.isJailed() || ((template.getProfession() == null) && (owner.getInstanceId() != 0)))
		{
			return tr("Сейчас позвать нельзя: ты мёртв, на олимпиаде, в тюрьме или в инстансе.");
		}

		final Companion existing = _companions.get(key(template.getName()));
		final Player other = existing == null ? null : World.getPlayer(existing.ownerId);
		final Player current = PhantomManager.getInstance().getPhantom(template);
		if ((other != null) && (other != owner) && other.isOnline() && (current != null) && isPartiedWith(other, current))
		{
			return template.getName() + tr(" сейчас в пати с ") + other.getName() + ".";
		}

		final String overLimit = overLimit(owner, template);
		if (overLimit != null)
		{
			return overLimit;
		}

		final Companion companion = existing != null ? existing : new Companion(template.getName());
		if (current != null)
		{
			stopProfessionAssist(companion, current);
		}
		companion.leaderTeleport.set(null);
		companion.waitingForZone = false;
		companion.ownerId = owner.getObjectId();
		companion.mode = Mode.ASSIST;
		companion.ownerAwaySince = 0;
		companion.stayAt = null;
		companion.lastDestination = null;
		companion.stuckTicks = 0;
		companion.ownerLevel = 0;
		companion.nextAutoBuff = 0;
		companion.nextSupply = 0;
		companion.huntEmptySince = 0;
		_companions.put(key(template.getName()), companion);

		final Location summonSlot = slot(owner, slotIndex(companion));
		final Location summonLocation = template.getProfession() != null ? PhantomCompat.professionSummonLocation(owner, summonSlot) : summonSlot;
		final Player phantom = PhantomManager.getInstance().spawn(template, summonLocation, owner.getLevel(), template.getProfession() != null ? owner : null);
		if (phantom == null)
		{
			_companions.remove(key(template.getName()));
			if (PersonalWorldCheck.heldByPlayer(template.getName()))
			{
				// Имя заняли уже после старта сервера: на следующем старте напарник возьмёт свободное (PersonalCompanionNames.giveWay).
				return tr("Имя занято персонажем игрока: ") + template.getName() + tr(". После перезапуска сервера напарник придёт под другим.");
			}
			return tr("Не вышло позвать ") + template.getName() + tr(", подробности — в логе сервера.");
		}
		final String renamed = PersonalCompanionNames.notice(owner, template.getName());
		if (renamed != null)
		{
			owner.sendMessage(renamed);
		}
		PersonalMana.reset(phantom);
		PhantomSupport.resetOrders(phantom);

		if ((phantom.getParty() != null) && !isPartiedWith(owner, phantom))
		{
			phantom.leaveParty();
		}

		if (!template.isHunter())
		{
			PersonalCompanions.tick(phantom, System.currentTimeMillis());
		}
		startTicking();
		final Party ownerParty = owner.getParty();
		if (isPartiedWith(owner, phantom))
		{
			partySay(phantom, "тут, иду за тобой");
		}
		else if ((ownerParty == null) || ((template.getProfession() == null ? inviter(owner) != null : ownerParty.isLeader(owner)) && (PhantomCompat.availablePartySlots(owner) > 0)))
		{
			// Одним кликом: позвал — сразу в пати.
			onInvited(owner, phantom, null);
		}
		else
		{
			whisper(phantom, owner, PhantomSpeech.format("я тут, кидай пати: /invite %s", phantom.getName()));
		}
		if ((template.getProfession() != null) && !isPartiedWith(owner, template))
		{
			dismiss(owner, template, true);
			return tr("В пати нет места для помощника.");
		}
		registerProfessionTeleports(template);
		LOGGER.info(getClass().getSimpleName() + ": " + owner.getName() + " summoned " + template.getName() + ".");
		return null;
	}

	String checkProfessionAdmission(Player owner, PhantomTemplate template)
	{
		if (!PhantomsConfig.PHANTOMS_ENABLED)
		{
			return tr("Напарники выключены (EnablePhantoms в Phantoms.ini).");
		}
		if (owner.isDead() || owner.isInOlympiadMode() || owner.isJailed() || !PhantomCompat.canSummonProfessionHere(owner))
		{
			return tr("Сейчас позвать нельзя: ты мёртв, на олимпиаде, в тюрьме или в инстансе.");
		}
		final Party party = owner.getParty();
		if (!isPartiedWith(owner, template))
		{
			if ((party != null) && !party.isLeader(owner))
			{
				return tr("Призвать помощника в пати может её лидер.");
			}
			if (PhantomCompat.availablePartySlots(owner) == 0)
			{
				return tr("В пати нет места для помощника.");
			}
		}
		return overLimit(owner, template);
	}

	static int companionLimit()
	{
		if (!PhantomCompat.usesPersonalCompanionLimit())
		{
			return 0;
		}
		final int configured = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		final int seats = PhantomCompat.partyMax() - 1;
		return configured > 0 ? Math.min(configured, seats) : seats;
	}

	/**
	 * Лимит напарников в одни руки ({@link PhantomPartyConfig#PHANTOM_COMPANIONS_PER_PLAYER}): их на весь мир шесть. Охотники в пати по крику не считаются, позвать заново своего можно всегда.
	 * @param owner кто зовёт
	 * @param template кого зовёт
	 * @return текст отказа или {@code null}
	 */
	private String overLimit(Player owner, PhantomTemplate template)
	{
		final int limit = companionLimit();
		if (limit == 0)
		{
			return null;
		}
		final List<String> names = ownedBy(owner);
		names.remove(template.getName());
		return names.size() < limit ? null : tr("Больше напарников нельзя: с тобой уже ") + String.join(", ", names) + tr(" (лимит ") + limit + tr("). Отпусти одного и зови другого.");
	}

	/**
	 * @param owner игрок
	 * @return имена напарников из .buddy, которых он позвал; охотники в пати по крику сюда не входят
	 */
	private List<String> ownedBy(Player owner)
	{
		final List<String> names = new ArrayList<>();
		for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
		{
			if (isOwner(owner, template))
			{
				names.add(template.getName());
			}
		}
		return names;
	}

	/** В особую зону охоты игрок входит один: прежние личные помощники освобождают его квоту сразу. */
	public synchronized void leaveForSpecialZone(Player owner)
	{
		owner.leaveParty();
		if (PhantomsConfig.PHANTOMS_ENABLED)
		{
			for (String name : ownedBy(owner))
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
				if (template != null)
				{
					dismiss(owner, template, true);
				}
			}
		}
	}

	/**
	 * Отпустить напарника: выходит из пати и уходит из мира (персонаж остаётся в базе).
	 * @param owner кто отпускает
	 * @param template напарник
	 * @return текст ошибки для игрока или {@code null}
	 */
	public String dismiss(Player owner, PhantomTemplate template)
	{
		return dismiss(owner, template, false);
	}

	/**
	 * @param owner кто отпускает
	 * @param template напарник
	 * @param quiet без заготовки «ушёл» в чат пати (попрощался сам, через мозги)
	 * @return текст ошибки для игрока или {@code null}
	 */
	public synchronized String dismiss(Player owner, PhantomTemplate template, boolean quiet)
	{
		final String accessError = PersonalCompanionClans.access(owner, template);
		if (accessError != null)
		{
			return accessError;
		}
		final Companion companion = _companions.get(key(template.getName()));
		final Player other = companion == null ? null : World.getPlayer(companion.ownerId);
		if ((other != null) && (other != owner) && other.isOnline())
		{
			return template.getName() + tr(" ходит с ") + other.getName() + tr(", отпустить его может только он.");
		}

		if ((companion != null) && companion.hunter)
		{
			PhantomServices.dropped(PhantomManager.getInstance().getPhantom(template));
			release(template, quiet);
			LOGGER.info(getClass().getSimpleName() + ": " + owner.getName() + " released the hunter " + template.getName() + ".");
			return null;
		}

		_companions.remove(key(template.getName()));
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if (phantom == null)
		{
			return template.getName() + tr(" и так не в мире.");
		}

		if (companion != null)
		{
			stopProfessionAssist(companion, phantom);
		}
		if (phantom.isInParty())
		{
			if (!quiet)
			{
				partySay(phantom, "ушёл, зови если что");
			}
			phantom.leaveParty();
		}
		PhantomManager.getInstance().despawn(template);
		LOGGER.info(getClass().getSimpleName() + ": " + owner.getName() + " dismissed " + template.getName() + ".");
		return null;
	}

	/**
	 * Охотник уходит из пати и из напарников: дальше его ведёт {@link PhantomHunterManager} (назад на кач). Из мира не уходит.
	 * @param template охотник
	 * @param quiet без «ушёл» в чат пати
	 */
	/** Героя забрал хозяин (раздел 4.250): напарником он больше не числится, а из пати не выходит. */
	synchronized void forget(PhantomTemplate template, Player hero)
	{
		_companions.remove(key(template.getName()));
		PACES.remove(hero.getObjectId());
	}
	
	public synchronized void release(PhantomTemplate template, boolean quiet)
	{
		_companions.remove(key(template.getName()));
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if ((phantom != null) && phantom.isInParty())
		{
			if (!quiet)
			{
				partySay(phantom, "ладно, я дальше качаться, удачи");
			}
			phantom.leaveParty();
		}
	}

	/**
	 * Рейд на эпика или охота на Танатоса (разделы 4.43, 4.45): лидер лёг — ведёт другой. Напарники старого лидера — теперь его, сам новый лидер больше
	 * не напарник (ведёт рейд сам), старый — его напарник (лежит, ждёт реса, как участник).
	 */
	synchronized void handOver(Player oldOwner, Player newOwner)
	{
		handOver(oldOwner.getObjectId(), newOwner);
		final PhantomTemplate old = PhantomData.getInstance().getTemplate(oldOwner.getName());
		if ((old != null) && old.isHunter())
		{
			final Companion companion = new Companion(old.getName());
			PhantomSupport.resetOrders(oldOwner);
			companion.ownerId = newOwner.getObjectId();
			companion.mode = Mode.ASSIST;
			companion.hunter = true;
			companion.selfDead = oldOwner.isDead();
			_companions.put(key(old.getName()), companion);
			PhantomHunterManager.getInstance().joinedParty(old);
		}
	}

	/** То же, когда прежнего лидера в мире или в пати уже нет: в напарники он не идёт. */
	synchronized void handOver(int oldOwnerId, Player newOwner)
	{
		final Companion promoted = _companions.remove(key(newOwner.getName()));
		if ((promoted != null) && (promoted.ownerId == oldOwnerId))
		{
			PhantomSupport.resetOrders(newOwner);
		}
		for (Companion companion : _companions.values())
		{
			if (companion.ownerId == oldOwnerId)
			{
				companion.ownerId = newOwner.getObjectId();
				resetOwnerOrders(companion, World.getPlayer(companion.name));
			}
		}
	}

	/**
	 * @param template фантом
	 * @return ходит ли он сейчас напарником (для охотника — в пати по крику)
	 */
	public boolean isCompanion(PhantomTemplate template)
	{
		return _companions.containsKey(key(template.getName()));
	}

	/**
	 * Для карты мира в лаунчере ({@code L2HubHunters.json}, {@link PhantomHunterManager}): напарники из .buddy в мире — JSON-массив
	 * {@code [{"name","owner","x","y","z","mode","armed","mana"}]} (последние три — кто уже в пати). Охотников в пати по крику нет: их координаты — в списке охотников. Имена — латиница и цифры, экранировать нечего.
	 */
	public void mapStatus(StringBuilder sb)
	{
		sb.append('[');
		boolean first = true;
		for (Companion companion : _companions.values())
		{
			final PhantomTemplate template = companion.hunter ? null : PhantomData.getInstance().getTemplate(companion.name);
			final Player phantom = template == null ? null : PhantomManager.getInstance().getPhantom(template);
			if (phantom == null)
			{
				continue;
			}
			final Player owner = World.getPlayer(companion.ownerId);
			sb.append(first ? "" : ",").append("{\"name\":\"").append(phantom.getName()).append("\",\"owner\":\"").append(owner == null ? "" : owner.getName());
			sb.append("\",\"x\":").append(phantom.getX()).append(",\"y\":").append(phantom.getY()).append(",\"z\":").append(phantom.getZ());
			// Чем занят, если уже в пати: лаунчер подписывает режим своими словами.
			if ((owner != null) && isPartiedWith(owner, phantom))
			{
				sb.append(",\"mode\":\"").append(companion.mode.name()).append("\",\"armed\":").append(PersonalRoles.armed(phantom, template)).append(",\"mana\":").append(PersonalMana.duty(phantom));
			}
			sb.append('}');
			first = false;
		}
		sb.append(']');
	}

	/**
	 * Взять в пати позванного напарника (кнопка «В пати» в .buddy) — то же, что /invite.
	 * @param owner владелец
	 * @param template напарник
	 * @return текст ошибки для игрока или {@code null}
	 */
	public String invite(Player owner, PhantomTemplate template)
	{
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if ((phantom == null) || !isOwner(owner, template))
		{
			return template.getName() + tr(" не с тобой — сначала позови его.");
		}

		if (isPartiedWith(owner, phantom))
		{
			return template.getName() + tr(" уже в пати с тобой.");
		}

		onInvited(owner, phantom, null);
		return null;
	}

	/**
	 * @param owner владелец
	 * @param template напарник
	 * @param mode новый режим
	 * @return текст ошибки для игрока или {@code null}
	 */
	public String setMode(Player owner, PhantomTemplate template, Mode mode)
	{
		final Companion companion = _companions.get(key(template.getName()));
		if ((companion == null) || (companion.ownerId != owner.getObjectId()))
		{
			return template.getName() + tr(" не с тобой — сначала позови его.");
		}
		changeMode(companion, template, mode);
		return null;
	}

	private void changeMode(Companion companion, PhantomTemplate template, Mode mode)
	{
		final Mode previous = companion.mode;
		companion.mode = mode;
		companion.huntEmptySince = 0;
		companion.leadWaiting = false;
		companion.lastDestination = null;
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		// Из «паровозика» — AutoPlay выключить: дальше снова ведёт этот менеджер.
		if ((previous == Mode.LEAD) && (mode != Mode.LEAD) && (phantom != null))
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(phantom);
		}
		companion.stayAt = (mode == Mode.STAY) && (phantom != null) ? new Location(phantom.getX(), phantom.getY(), phantom.getZ()) : null;
		if ((phantom != null) && (mode != Mode.ASSIST))
		{
			stopProfessionAssist(companion, phantom);
		}
		if ((phantom != null) && (mode != Mode.ASSIST) && (mode != Mode.HUNT) && (mode != Mode.LEAD) && (phantom.getAI().getIntention() == Intention.ATTACK))
		{
			calmDown(phantom);
		}
	}

	/**
	 * Приглашение в пати фантому (вызывается из {@code RequestJoinParty}): у него нет клиента и окна «вступить в пати?», отвечает сервер. Пригласивший становится владельцем, уровень напарника подтягивается до его уровня.
	 * @param requestor кто приглашает
	 * @param phantom фантом
	 * @param type распределение лута из пакета приглашения
	 */
	public synchronized void onInvited(Player requestor, Player phantom, PartyDistributionType type)
	{
		final String apart = PhantomOutcast.getInstance().refusesParty(phantom);
		if (apart != null)
		{
			whisper(phantom, requestor, apart);
			return;
		}
		if (PhantomRed.is(phantom))
		{
			whisper(phantom, requestor, "я красный, тебе со мной только проблемы. отмоюсь — зови");
			return;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		if (template == null)
		{
			PhantomCompat.sendWrongInviteTarget(requestor);
			return;
		}

		final String accessError = PersonalCompanionClans.access(requestor, template);
		if (accessError != null)
		{
			requestor.sendMessage(accessError);
			return;
		}

		// Охотник идёт, если звал криком именно этот игрок или если он свободен, уровень близкий и не обидчик; уровень остаётся свой.
		final boolean hunter = template.isHunter();
		// Зовёт живой соклан (раздел 4.123): отказ сказан сразу, а переход — на тике самого охотника.
		if (hunter && PhantomClanInvite.getInstance().defer(requestor, phantom, template, type))
		{
			return;
		}
		if (hunter && !PhantomClanInvite.getInstance().dispatching(template) && !PhantomHunterManager.getInstance().acceptsInvite(template, requestor))
		{
			final String refusal = PhantomHunterManager.getInstance().inviteRefusal(template, requestor);
			whisper(phantom, requestor, refusal != null ? refusal : "сорри, я соло качаюсь)");
			return;
		}

		if (phantom.isInParty())
		{
			PhantomCompat.sendMemberOfAnotherParty(requestor, phantom);
			return;
		}

		// С этим живым не поделил добычу: пока не идёт или просит лут по очереди.
		final String terms = hunter && PhantomNear.getInstance().isLive(requestor) ? PhantomQuarrels.getInstance().inviteTerms(requestor, phantom, type) : null;
		if (terms != null)
		{
			whisper(phantom, requestor, terms);
			return;
		}
		// Ждёт другого живого на месте или вот-вот пойдёт к нему (HunterMeetings).
		if (hunter && PhantomMeetings.due(phantom.getName(), System.currentTimeMillis()) && !PhantomMeetings.with(phantom, requestor))
		{
			whisper(phantom, requestor, "у меня уже одна встреча назначена, давай после неё");
			return;
		}

		final Companion existing = _companions.get(key(template.getName()));
		final Player other = existing == null ? null : World.getPlayer(existing.ownerId);
		if ((other != null) && (other != requestor) && other.isOnline())
		{
			requestor.sendMessage(phantom.getName() + tr(" ходит с ") + other.getName() + ".");
			return;
		}

		final String overLimit = hunter ? null : template.getProfession() != null ? checkProfessionAdmission(requestor, template) : overLimit(requestor, template);
		if (overLimit != null)
		{
			requestor.sendMessage(overLimit);
			return;
		}

		if (requestor.isInOlympiadMode())
		{
			PhantomCompat.sendOlympiadNoInvite(requestor);
			return;
		}

		// Своего напарника приводит и не лидер: пати ведёт друг, а зовёт от его имени сервер. Пешек мира по-прежнему зовёт лидер, как в игре.
		final Player inviter = PersonalCompanions.personal(template) && (template.getProfession() == null) ? inviter(requestor) : (requestor.getParty() == null) || requestor.getParty().isLeader(requestor) ? requestor : null;
		if (inviter == null)
		{
			requestor.sendPacket(SystemMessageId.ONLY_THE_LEADER_CAN_GIVE_OUT_INVITATIONS);
			return;
		}
		if ((PhantomCompat.availablePartySlots(requestor) == 0) || PhantomRaid.getInstance().reservedForPlayer(requestor))
		{
			requestor.sendPacket(SystemMessageId.THE_PARTY_IS_FULL);
			return;
		}

		if (phantom.isDead())
		{
			requestor.sendMessage(phantom.getName() + tr(" лежит без сознания: подними его или позови заново через .buddy."));
			return;
		}

		// Записан на Олимпиаду: ради живого из очереди выходит. Пара уже подобрана — матч выдернул бы его из пати посреди боя.
		if (hunter && PhantomOlympiad.getInstance().isBusy(phantom) && !PhantomOlympiad.getInstance().leaveQueue(phantom))
		{
			whisper(phantom, requestor, "у меня бой на олимпиаде, позови после");
			return;
		}
		// Записан на TvT, Deathmatch или CtF: до боя запись снимает, иначе ивент выдернул бы его из пати. С арены не уходит.
		if (hunter && !PhantomEvents.getInstance().cancelForClanInvite(phantom))
		{
			whisper(phantom, requestor, "я на ивенте, позови после");
			return;
		}

		PhantomFarLife.getInstance().wake(phantom, "invite");
		// Уровень подтягивается до уровня пригласившего (профа, скиллы и шмот собираются заново на месте).
		Player member = phantom;
		final int requestedLevel = template.getProfession() == null ? requestor.getLevel() : Math.max(phantom.getLevel(), requestor.getLevel());
		if (!hunter && (phantom.getLevel() != requestedLevel))
		{
			member = PhantomManager.getInstance().spawn(template, new Location(phantom.getX(), phantom.getY(), phantom.getZ(), phantom.getHeading()), requestedLevel);
			if (member == null)
			{
				requestor.sendMessage(tr("Не вышло пригласить ") + template.getName() + tr(", подробности — в логе сервера."));
				return;
			}
		}

		// По очереди — поровну между живыми и пешками мира (слово автора 2026-12-24). Личный напарник доли не берёт: она пропала бы при следующем призыве.
		final PartyDistributionType distribution = type != null ? type : PartyDistributionType.BY_TURN;
		if (!PhantomCompat.acceptPartyJoin(inviter, member, distribution) || !isPartiedWith(requestor, member))
		{
			requestor.sendPacket(SystemMessageId.THE_PARTY_IS_FULL);
			return;
		}
		PhantomSupportCalls.getInstance().joined(member, requestor);
		register(requestor, member, template, existing, "тебя только что приняли в пати к " + requestor.getName() + ": поздоровайся и коротко скажи, что будешь делать");
	}

	/** От чьего имени напарник вступит в пати: сам хозяин, если он лидер или без пати, иначе живой лидер; {@code null} — пати ведёт пешка. */
	private static Player inviter(Player owner)
	{
		final Party party = owner.getParty();
		if ((party == null) || party.isLeader(owner))
		{
			return owner;
		}
		final Player leader = party.getLeader();
		return (leader != null) && leader.isOnline() && living(leader) ? leader : null;
	}

	/** Самопроверка FRIENDS: эти охотники играют живых. */
	private static final Set<Integer> PLAYED = ConcurrentHashMap.newKeySet();

	static void playLiving(Player player, boolean on)
	{
		if (on)
		{
			PLAYED.add(player.getObjectId());
		}
		else
		{
			PLAYED.remove(player.getObjectId());
		}
	}

	/** Самопроверка: этот охотник играет живого. Клиента у него нет, и для сервера он всегда «отошёл». */
	static boolean played(Player player)
	{
		return PLAYED.contains(player.getObjectId());
	}

	/** @return живой игрок, а не пешка */
	static boolean living(Player player)
	{
		return !PhantomManager.getInstance().isPhantom(player) || PLAYED.contains(player.getObjectId());
	}

	/** Самопроверка FRIENDS: хозяина «выкинуло», потом он вернулся. */
	void setOwnerForTest(PhantomTemplate template, int ownerId)
	{
		final Companion companion = _companions.get(key(template.getName()));
		if (companion != null)
		{
			companion.ownerId = ownerId;
		}
	}

	/**
	 * Охотник позвал живого игрока в пати (стратег, {@code [[PARTY имя]]}) окном «вступить в пати?», и тот согласился: пати по правилам Mobius — у охотника.
	 * Лидерство — игроку, охотник — его напарник, как если бы игрок позвал его сам ({@link #onInvited}).
	 * @param owner живой игрок
	 * @param phantom охотник
	 * @return стал напарником
	 */
	public synchronized boolean adopt(Player owner, Player phantom)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		final Party party = phantom.getParty();
		if ((template == null) || (party == null) || (owner.getParty() != party))
		{
			return false;
		}

		if (PersonalCompanionClans.access(owner, template) != null)
		{
			return false;
		}

		if (party.isLeader(phantom))
		{
			party.changePartyLeader(owner.getName());
		}
		register(owner, phantom, template, _companions.get(key(template.getName())), "ты позвал " + owner.getName() + " в пати, он согласился, и ты отдал ему лидерство: скажи коротко, что будешь делать");
		return true;
	}

	private static void resetOwnerOrders(Companion companion, Player member)
	{
		companion.leaderTeleport.set(null);
		companion.waitingForZone = false;
		companion.mode = Mode.ASSIST;
		companion.ownerAwaySince = 0;
		companion.stayAt = null;
		companion.lastDestination = null;
		if (member != null)
		{
			PhantomSupport.resetOrders(member);
			stopProfessionAssist(companion, member);
		}
	}

	/** Пешка-патилидер отдаёт управление живому ({@link PhantomPartyLead}): и она сама, и все, кто шёл за ней, теперь слушают его. */
	synchronized boolean yieldLead(Player human, Player leader)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(leader.getName());
		final Party party = leader.getParty();
		if ((template == null) || (party == null) || !party.isLeader(leader) || (human.getParty() != party) || (PersonalCompanionClans.access(human, template) != null))
		{
			return false;
		}
		for (Player member : party.getMembers())
		{
			final Companion companion = _companions.get(key(member.getName()));
			if ((companion != null) && (companion.ownerId == leader.getObjectId()))
			{
				companion.ownerId = human.getObjectId();
				resetOwnerOrders(companion, member);
			}
		}
		PhantomHunterParty.getInstance().handedOver(leader);
		return adopt(human, leader);
	}

	/**
	 * Фантом вступил в пати живого игрока: он — напарник владельца, охотник выходит из своих дел ({@link PhantomHunterManager#joinedParty}); приветствие — от мозгов.
	 */
	private void register(Player owner, Player member, PhantomTemplate template, Companion existing, String prompt)
	{
		final boolean hunter = template.isHunter();
		final Companion companion = existing != null ? existing : new Companion(template.getName());
		PersonalMana.reset(member);
		companion.ownerId = owner.getObjectId();
		resetOwnerOrders(companion, member);
		companion.ownerLevel = 0;
		companion.hunter = hunter;
		companion.nextAutoBuff = 0;
		companion.nextSupply = 0;
		companion.huntEmptySince = 0;
		_companions.put(key(template.getName()), companion);
		if (hunter)
		{
			PhantomHunterManager.getInstance().joinedParty(template);
		}
		startTicking();
		registerProfessionTeleports(template);
		final String greeting = template.getRole() == PhantomTemplate.Role.HEALER ? "в пати, хилю" : template.getRole() == PhantomTemplate.Role.BUFFER ? "в пати, ща бафну" : "в пати, иду за тобой и бью твою цель";
		// Твинка вторым окном представляет он сам, одной строкой.
		if (!prompt.isEmpty())
		{
			PhantomChat.getInstance().event(member, owner, Event.JOINED, prompt, greeting);
		}
		LOGGER.info(getClass().getSimpleName() + ": " + template.getName() + " joined the party of " + owner.getName() + ".");
	}

	/**
	 * @param viewer кто смотрит (.buddy)
	 * @param template напарник
	 * @return состояние напарника словами
	 */
	public String describe(Player viewer, PhantomTemplate template)
	{
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if (phantom == null)
		{
			return tr("свободен");
		}

		if (phantom.isDead())
		{
			return tr("лежит без сознания — позови заново");
		}

		final Companion companion = _companions.get(key(template.getName()));
		final Player owner = companion == null ? null : World.getPlayer(companion.ownerId);
		if ((owner != null) && (owner != viewer) && owner.isOnline())
		{
			return tr("ходит с ") + owner.getName();
		}

		if ((owner == viewer) && (companion != null))
		{
			if (isPartiedWith(viewer, phantom))
			{
				return tr("в пати с тобой: ") + PersonalRoles.label(template.getRole(), companion.mode, PersonalRoles.armed(phantom, template), PersonalMana.duty(phantom), template.getProfession() != null);
			}
			return tr("рядом, ждёт пати: «В пати» или /invite ") + template.getName();
		}
		return tr("свободен");
	}

	/**
	 * @param viewer кто смотрит
	 * @param template напарник
	 * @return другой живой игрок, с которым ходит напарник, или {@code null}
	 */
	public Player busyWith(Player viewer, PhantomTemplate template)
	{
		final Companion companion = _companions.get(key(template.getName()));
		final Player owner = companion == null ? null : World.getPlayer(companion.ownerId);
		return (owner != null) && (owner != viewer) && owner.isOnline() ? owner : null;
	}

	/**
	 * @param viewer игрок
	 * @param template напарник
	 * @return {@code true}, если напарник в пати с этим игроком
	 */
	public boolean isPartiedWith(Player viewer, PhantomTemplate template)
	{
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		return (phantom != null) && isPartiedWith(viewer, phantom);
	}

	private static boolean isPartiedWith(Player viewer, Player phantom)
	{
		final Party party = phantom.getParty();
		return (party != null) && (viewer.getParty() == party) && party.containsPlayer(phantom) && party.containsPlayer(viewer);
	}

	/**
	 * Помощник уже ходит с другим живым игроком (личная пачка: такого не выдаёт пул).
	 */
	public boolean hasHumanOwnerOtherThan(Player requestor, PhantomTemplate template)
	{
		final Companion existing = _companions.get(key(template.getName()));
		final Player other = existing == null ? null : World.getPlayer(existing.ownerId);
		return (other != null) && (other != requestor) && other.isOnline() && !PhantomManager.getInstance().isPhantom(other);
	}

	/**
	 * @param player игрок
	 * @param template напарник
	 * @return {@code true}, если игрок позвал этого напарника: только его приказы напарник выполняет
	 */
	public boolean isOwner(Player player, PhantomTemplate template)
	{
		final Companion companion = _companions.get(key(template.getName()));
		return (companion != null) && (companion.ownerId == player.getObjectId());
	}

	/**
	 * @param template охотник
	 * @param requestor кто зовёт
	 * @return охотник ходит с другим живым игроком в сети
	 */
	boolean ownedByOther(PhantomTemplate template, Player requestor)
	{
		final Companion companion = _companions.get(key(template.getName()));
		final Player other = companion == null ? null : World.getPlayer(companion.ownerId);
		return (other != null) && (other != requestor) && other.isOnline() && !PhantomManager.getInstance().isPhantom(other);
	}

	/**
	 * Приказ словами (из {@link PhantomChat}). Хил, рес, баф и отдых здесь только отмечаются — выполняет их тик.
	 * @param owner владелец
	 * @param template напарник
	 * @param order приказ
	 * @return что сделано — для мозгов: «сделано: …» или «нельзя: …»
	 */
	public String order(Player owner, PhantomTemplate template, Order order)
	{
		final Companion companion = _companions.get(key(template.getName()));
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if ((companion == null) || (phantom == null) || ((companion.ownerId != owner.getObjectId()) && !isPartiedWith(owner, phantom)))
		{
			return "нельзя: ты сейчас не ходишь с " + owner.getName();
		}
		if (!mayOrder(owner, template, order) && isPartiedWith(owner, phantom))
		{
			final Player boss = commanderOf(phantom);
			return order == Order.LEAVE ? "нельзя: отпустить тебя может только тот, кто позвал" : "нельзя: в пати несколько живых, тактикой командует " + (boss == null ? "патилидер" : boss.getName()) + ", а не " + owner.getName();
		}

		if (order == Order.LEAVE)
		{
			// Прощается сам (ответ мозгов или заготовка), потом уходит.
			ThreadPool.schedule(() -> dismiss(owner, template, true), LEAVE_DELAY);
			return "сделано: он тебя отпустил, ты прощаешься и через пару секунд уходишь из пати";
		}

		if (!isPartiedWith(owner, phantom))
		{
			return "нельзя: ты ещё не в пати с ним — пусть пригласит: /invite " + template.getName();
		}

		// Певец, танцор и орки-бафферы дерутся: приказы боя — как воину, а песни и бафы держат сами.
		final boolean armed = PersonalRoles.armed(phantom, template);
		final boolean support = PhantomSupport.isSupport(template) && !armed;
		final String job = PersonalMana.duty(phantom) ? "льёшь ману" : template.getRole() == PhantomTemplate.Role.HEALER ? "лечишь" : "бафаешь";
		final String keep = armed ? ", а песни и бафы на пати держишь сам" : "";
		// Саппорт по профессии помогает бить цель лидера ({@link PhantomSupport#canAssistAttack}).
		final boolean helps = support && (template.getProfession() != null);
		final String noFight = helps ? "сделано: идёшь следом и " + job + ", а когда лечить некого и маны больше половины — помогаешь бить цель лидера пати" : PhantomSupport.smitesUndead(phantom) ? "сделано: идёшь следом и " + job + ", из мобов бьёшь только нежить, которая дерётся с пати" : "нельзя: ты саппорт и в драку не лезешь — идёшь следом и " + job;
		switch (order)
		{
			case FOLLOW:
			{
				PhantomSupport.clearSit(phantom);
				PhantomPartyRetreat.refuse(owner);
				changeMode(companion, template, support ? Mode.ASSIST : Mode.FOLLOW);
				final String guide = template.getProfession() != null ? "лидером пати" : "ним";
				return "сделано: идёшь за " + guide + (support ? " следом и " + job : " следом, только защищаешься" + keep);
			}
			case STAY:
			{
				PhantomSupport.clearSit(phantom);
				PhantomPartyRetreat.refuse(owner);
				changeMode(companion, template, Mode.STAY);
				return support ? "сделано: стоишь на месте и " + job + " тех, до кого достаёшь" : "сделано: стоишь на месте" + keep;
			}
			case ASSIST:
			{
				PhantomSupport.clearSit(phantom);
				PhantomPartyMind.go(owner);
				changeMode(companion, template, Mode.ASSIST);
				return support ? noFight : template.getProfession() != null ? "сделано: бьёшь цель лидера пати" : "сделано: бьёшь его цель" + keep;
			}
			case HUNT:
			{
				PhantomSupport.clearSit(phantom);
				PhantomPartyMind.go(owner);
				changeMode(companion, template, support ? Mode.ASSIST : Mode.HUNT);
				return support ? noFight : "сделано: качаешься рядом с ним — сам бьёшь и добиваешь всех мобов вокруг, держишься недалеко" + keep;
			}
			case LEAD:
			{
				PhantomSupport.clearSit(phantom);
				PhantomPartyMind.go(owner);
				changeMode(companion, template, support ? Mode.ASSIST : Mode.LEAD);
				return helps ? "нельзя: ты саппорт и кач не ведёшь — идёшь следом, " + job + " и помогаешь бить цель лидера пати" : support ? "нельзя: ты саппорт и в драку не лезешь — идёшь следом и " + job : "сделано: ведёшь кач сам — качаешься как на своём споте, он идёт за тобой; отстанет — подождёшь" + keep;
			}
			case MANA:
			{
				PhantomSupport.clearSit(phantom);
				return PersonalMana.order(phantom, owner, true);
			}
			case NOMANA:
			{
				return PersonalMana.order(phantom, owner, false);
			}
			case CUBICS:
			{
				return PhantomSummoner.orderCubics(phantom);
			}
			default:
			{
				if ((order == Order.BUFF) && (template.getProfession() != null))
				{
					return PhantomSupport.orderBuff(phantom);
				}
				if (!PhantomSupport.isSupport(template))
				{
					return "нельзя: ты так не умеешь";
				}

				switch (order)
				{
					case BUFF:
					{
						return PhantomSupport.orderBuff(phantom);
					}
					case HEAL:
					{
						return PhantomSupport.orderHeal(phantom, owner);
					}
					case RES:
					{
						return PhantomSupport.orderRes(phantom, owner);
					}
					case SIT:
					{
						return PhantomSupport.orderSit(phantom, true);
					}
					default:
					{
						return PhantomSupport.orderSit(phantom, false);
					}
				}
			}
		}
	}

	/**
	 * @param template напарник
	 * @return чем напарник сейчас занят — для мозгов, от его лица
	 */
	public String stateForBrain(PhantomTemplate template)
	{
		if (template.isHunter() && !isCompanion(template))
		{
			return PhantomHunterManager.getInstance().stateForBrain(template);
		}

		final Companion companion = _companions.get(key(template.getName()));
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		final Player owner = companion == null ? null : World.getPlayer(companion.ownerId);
		if ((phantom == null) || (owner == null) || !owner.isOnline())
		{
			return "свободен, ни с кем не ходишь";
		}

		if (!isPartiedWith(owner, phantom))
		{
			return "тебя позвал " + owner.getName() + ", ждёшь, когда он пригласит в пати";
		}

		final String errand = PhantomErrands.activity(phantom);
		if (errand != null)
		{
			return "в пати с " + owner.getName() + ", но сейчас не рядом: " + errand;
		}

		// Нанят за адену (HunterServices).
		final String hired = companion.hunter ? PhantomServices.activity(phantom) : null;
		if (hired != null)
		{
			return "в пати с " + owner.getName() + ": " + hired;
		}

		final String where = companion.mode == Mode.STAY ? "по его приказу стоишь на месте" : companion.mode == Mode.LEAD ? "ты впереди, он идёт за тобой"
			: template.getProfession() != null ? "идёшь за лидером пати" : "идёшь за ним следом";
		final String doing;
		final boolean armed = PersonalRoles.armed(phantom, template);
		if ((template.getProfession() != null) && PhantomSupport.isSupport(template))
		{
			doing = (template.getRole() == PhantomTemplate.Role.HEALER ? "лечишь и поднимаешь пати" : "держишь бафы на пати") + (companion.mode == Mode.ASSIST ? ", а когда лечить некого и маны больше половины — бьёшь цель лидера" : "");
		}
		else if (template.getRole() == PhantomTemplate.Role.HEALER)
		{
			doing = PersonalMana.duty(phantom) ? "льёшь ману магам и хилерам, лечишь, если кому-то плохо, в драку не лезешь" : "лечишь и поднимаешь пати, в драку не лезешь";
		}
		else if ((template.getRole() == PhantomTemplate.Role.BUFFER) && !armed)
		{
			doing = "держишь бафы на пати, в драку не лезешь";
		}
		else
		{
			doing = (armed ? "держишь песни и бафы на пати, " : "") + (companion.mode == Mode.LEAD ? "ведёшь кач: сам выбираешь мобов и бьёшь, нет рядом — ведёшь его к споту" : companion.mode == Mode.HUNT ? "качаешься рядом с ним: сам бьёшь всех мобов вокруг"
				: companion.mode == Mode.ASSIST ? (template.getProfession() != null ? "бьёшь цель лидера пати" : "бьёшь его цель") : "только защищаешься");
		}
		final Player boss = template.getProfession() != null ? owner : commander(phantom, owner);
		return "в пати с " + owner.getName() + (boss == owner ? "" : ", командует патилидер " + boss.getName() + ", за ним и ходишь") + ": " + where + ", " + doing + (PhantomSupport.isSitOrdered(phantom) ? ", по его просьбе сидишь отдыхаешь" : "");
	}

	// ---------- Поведение ----------

	private boolean _professionTeleportsRegistered;

	private void registerProfessionTeleports(PhantomTemplate template)
	{
		if ((template.getProfession() != null) && !_professionTeleportsRegistered)
		{
			PhantomCompat.registerProfessionTeleports(this, this::onProfessionTeleport);
			_professionTeleportsRegistered = true;
		}
	}

	private synchronized void startTicking()
	{
		if ((_task == null) || _task.isDone())
		{
			_task = ThreadPool.scheduleAtFixedRate(this::tick, PACE_INTERVAL, PACE_INTERVAL);
		}
	}

	private void tick()
	{
		final long now = System.currentTimeMillis();
		paceCasts(now);
		if (++_pass < (TICK_INTERVAL / PACE_INTERVAL))
		{
			return;
		}
		_pass = 0;

		for (Companion companion : _companions.values())
		{
			// Героя хозяина (раздел 4.250) ведут под его замком: забирает хозяин — начатое уже закончено, новое не начнётся.
			final java.util.concurrent.locks.ReentrantLock guest = PhantomGuests.lock(companion.name);
			if ((guest != null) && !guest.tryLock())
			{
				continue;
			}
			try
			{
				think(companion, now);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, getClass().getSimpleName() + ": " + companion.name + " tick failed.", e);
			}
			finally
			{
				if (guest != null)
				{
					guest.unlock();
				}
			}
		}
		PhantomSecondWindow.control(now);
	}

	/** Охотники в пати, и ведомые, и ведущие: у кого из них есть второе окно, решает {@link PhantomSecondWindow}. */
	List<Player> huntersInParty()
	{
		final Set<Player> hunters = new java.util.LinkedHashSet<>();
		for (Companion companion : _companions.values())
		{
			final Player phantom = companion.hunter ? PhantomManager.getInstance().getPhantom(PhantomData.getInstance().getTemplate(companion.name)) : null;
			if ((phantom == null) || !phantom.isInParty())
			{
				continue;
			}
			hunters.add(phantom);
			final Player leader = phantom.getParty().getLeader();
			if ((leader != null) && PhantomHunterParty.getInstance().isLeader(leader))
			{
				hunters.add(leader);
			}
		}
		return new ArrayList<>(hunters);
	}

	/** Твинк встаёт в пати к своему хозяину и слушает того же, кого он. */
	synchronized boolean joinsAsWindow(Player main, Player twin, PhantomTemplate template)
	{
		final Party party = main.getParty();
		final Companion own = _companions.get(key(main.getName()));
		final Player owner = own == null ? main : World.getPlayer(own.ownerId);
		final Player leader = party == null ? null : party.getLeader();
		if ((owner == null) || (leader == null) || !party.containsPlayer(owner) || !PhantomCompat.acceptPartyJoin(leader, twin, PartyDistributionType.BY_TURN))
		{
			return false;
		}
		register(owner, twin, template, null, "");
		return true;
	}

	/**
	 * Следующий каст сразу после прошлого, а не на тике (раздел 4.130): тик напарника — 1 с, охотника — 2 с, и маг с быстрым кастом большую часть боя стоял.
	 * Только то, что тик уже приказал: идёт, сидит, сменил цель — проход не вмешивается, белого игрока не бьёт.
	 */
	private static void paceCasts(long now)
	{
		OlympiadActionPace.tick(now);
		for (Pace pace : PACES.values())
		{
			final Player phantom = pace.phantom;
			try
			{
				final Creature target = pace.target;
				if (!PhantomHuntersConfig.HUNTER_COMBAT_FIXES
					|| (PACES.get(phantom.getObjectId()) != pace) || (now >= pace.until) || phantom.isDead() || (World.getPlayer(phantom.getObjectId()) != phantom) || phantom.isAutoPlaying() || ((target != null) && (target.isDead() || (phantom.getTarget() != target))))
				{
					PACES.remove(phantom.getObjectId(), pace);
					continue;
				}

				if (PhantomSecondWindow.busyElsewhere(phantom, now))
				{
					continue;
				}
				final Companion companion = target == null ? null : getInstance()._companions.get(key(phantom.getName()));
				final Monster assistTarget = (target instanceof Monster enemy) && (companion != null) && (companion.assistEnemy.get() == enemy) ? enemy : null;
				if ((assistTarget != null) && !professionAssistCurrent(companion, phantom, assistTarget))
				{
					finishProfessionAssist(companion, phantom, assistTarget);
					continue;
				}

				// У зарегистрированного боя один полный проход решений; повторный cast-only проход пропускается.
				if (OlympiadActionPace.owns(phantom)) continue;
				if (phantom.isCastingNow())
				{
					pace.until = now + PACE_HOLD;
					continue;
				}

				// Моб бьёт вплотную — сперва отойти, а не следующий каст под ударами.
				if (PACES.get(phantom.getObjectId()) != pace)
				{
					// Героя за это время забрал хозяин ({@link #forgetPace}).
					continue;
				}
				if (PhantomClassCards.busy(phantom, now) || PhantomTactics.peel(phantom, now))
				{
					continue;
				}

				if (phantom.isMoving() || phantom.isSitting() || phantom.isTeleporting() || (phantom.getAI().getIntention() == Intention.CAST))
				{
					continue;
				}

				if (target == null)
				{
					if (PACES.get(phantom.getObjectId()) == pace)
					{
						PhantomSupport.paceHeal(phantom, now);
					}
				}
				else if ((PACES.get(phantom.getObjectId()) == pace) && target.isAutoAttackable(phantom) && (!org.l2jmobius.gameserver.managers.world.X10World.inPveEvent(phantom)
					|| org.l2jmobius.gameserver.managers.world.X10World.pveEnemy(phantom, target)))
				{
					// Каст идёт за кастом: до тика решений очередь лечить у мага не дошла бы никогда.
					if ((assistTarget != null) || !PhantomSupport.standIn(phantom, now))
					{
						castSkill(phantom, target);
					}
					if (assistTarget != null)
					{
						finishProfessionAssist(companion, phantom, assistTarget);
					}
				}
			}
			catch (Exception e)
			{
				PACES.remove(phantom.getObjectId(), pace);
				LOGGER.log(Level.WARNING, "PhantomCompanionManager: " + phantom.getName() + " cast pace failed.", e);
			}
		}
	}

	/**
	 * Приказ тика: держать темп каста по цели до {@link #PACE_HOLD} (AutoPlay кастует сам, через AutoUse).
	 */
	private static void keepPace(Player phantom, Creature target)
	{
		if (!PhantomHuntersConfig.HUNTER_COMBAT_FIXES || phantom.isAutoPlaying())
		{
			return;
		}

		final long until = System.currentTimeMillis() + PACE_HOLD;
		final Pace pace = PACES.get(phantom.getObjectId());
		if ((pace != null) && (pace.target == target))
		{
			pace.until = until;
			return;
		}
		PACES.put(phantom.getObjectId(), new Pace(phantom, target, until));
		getInstance().startTicking();
	}

	static long combatPaceInterval() { return PACE_INTERVAL; }
	static void ensureOlympiadPace() { getInstance().startTicking(); }

	/**
	 * Хилер: {@link PhantomSupport#paceHeal} между тиками.
	 */
	static void keepHealPace(Player phantom)
	{
		keepPace(phantom, null);
	}
	/** Героя забрал хозяин: темп кастов снимается сразу. У лекаря он без цели и сам не снялся бы, пока хозяин кастует. */
	static void forgetPace(Player hero)
	{
		PACES.remove(hero.getObjectId());
	}


	/**
	 * Автобафф (docs/PHANTOMS.md, раздел 4.94): напарник, особенно хилер без баффера рядом, сам держит на себе набор городского баффера. Охотник в пати по крику бафается по-своему, а нет баффера в мире — нет и бесплатных бафов.
	 */
	private static void autoBuff(Companion companion, Player phantom, long now)
	{
		if (companion.hunter || (now < companion.nextAutoBuff) || !PhantomSupport.canAutoBuff(phantom))
		{
			return;
		}

		companion.nextAutoBuff = now + AUTO_BUFF_CHECK;
		if (PhantomPartyConfig.PHANTOM_COMPANION_AUTO_BUFF && PhantomSupport.townBuffer())
		{
			PhantomSupport.selfBuff(phantom, true);
		}
	}

	private void think(Companion companion, long now)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(companion.name);
		final Player phantom = template == null ? null : PhantomManager.getInstance().getPhantom(template);
		if (phantom == null)
		{
			removeMissingCompanion(companion, template);
			return;
		}

		final int ownerId = companion.ownerId;
		final Player owner = World.getPlayer(ownerId);
		giveLeadBack(phantom, owner);
		PhantomCompat.agreeLootChange(phantom);
		if ((owner == null) || !owner.isOnline())
		{
			stopProfessionAssist(companion, phantom);
			if (companion.ownerAwaySince == 0)
			{
				companion.ownerAwaySince = now;
			}
			else if ((now - companion.ownerAwaySince) > (PhantomPartyConfig.PHANTOM_OWNER_LOGOUT_GRACE * 1000L))
			{
				cleanupOfflineCompanion(companion, template, phantom, ownerId, now);
				return;
			}
			carryOn(template, phantom, now);
			return;
		}
		if (PersonalCompanionClans.access(owner, template) != null)
		{
			cleanupInaccessibleCompanion(companion, template, phantom, owner);
			return;
		}
		companion.ownerAwaySince = 0;
		if ((template.getProfession() != null) && !isPartiedWith(owner, template))
		{
			dismissSeparatedProfession(companion, owner, template);
			return;
		}
		observe(companion, template, phantom, owner);
		final boolean profession = template.getProfession() != null;
		final Player gatheringLeader = CompanionRegroup.leader(phantom);
		final Player anchor = gatheringLeader != null ? gatheringLeader : profession ? professionTravelLeader(phantom, owner) : commander(phantom, owner);

		// Мёртвому фантому рес предлагают окном «воскресить?», ответить некому — соглашаемся за него.
		if (phantom.isDead())
		{
			companion.nextAutoBuff = 0;
			if (phantom.isReviveRequested() && !PhantomInstanceDeath.handles(phantom))
			{
				phantom.reviveAnswer(1);
				companion.deadSince = 0;
				return;
			}
			if (companion.deadSince == 0)
			{
				companion.deadSince = now;
			}
			if (!profession || PhantomCompat.canFollowProfessionTravel(phantom, anchor))
			{
				recallDead(companion, phantom, anchor, profession, now);
			}
			return;
		}

		if (phantom.isTeleporting() || anchor.isTeleporting())
		{
			stopProfessionAssist(companion, phantom);
			return;
		}

		companion.deadSince = 0;

		// Твинк забежал только обкастовать (раздел 4.232): его ведёт второе окно, даром здесь ни банок, ни руды.
		if (PhantomSecondWindow.visiting(phantom))
		{
			return;
		}

		// В городе со всей пачкой (раздел 4.242): делает свои дела, вернётся сам.
		if (PhantomPackTown.travels(phantom))
		{
			return;
		}

		if (PhantomEvents.getInstance().drivePve(phantom, template, owner, now))
		{
			return;
		}

		if (template.getProfession() == null)
		{
			autoBuff(companion, phantom, now);
		}

		// Не в пати с владельцем (выгнал, распустил пати или ещё не пригласил) — ждёт на месте.
		final Party party = phantom.getParty();
		if ((party == null) || !party.containsPlayer(owner))
		{
			// Охотника выгнали или пати распалась — назад на кач.
			if (companion.hunter)
			{
				releaseSeparatedHunter(companion, template, phantom, owner);
				return;
			}

			if (party != null)
			{
				leaveSeparatedParty(companion, template, phantom, owner);
			}
			return;
		}

		// Пати охотников вдали от всех охотится без боя (HunterFarLife, раздел 4.202).
		if (companion.hunter && PhantomFarLife.getInstance().member(phantom, now))
		{
			return;
		}

		// В пати садиться некогда: банки, как у живого, и AutoUse, который их пьёт (напарнику по призыву его больше никто не включает). Только там, где есть слот маны.
		if (PhantomCompat.hasAutoMana() && (now >= companion.nextSupply) && !PhantomClassCards.escaping(phantom))
		{
			companion.nextSupply = now + SUPPLY_INTERVAL;
			// Красному торговцы не продают и издалека: пьёт, что осталось (раздел 4.246).
			if (!PhantomRed.is(phantom))
			{
				PhantomHunterOutfit.partySupplies(phantom, !companion.hunter);
			}
			AutoUseTaskManager.getInstance().startAutoUseTask(phantom);
		}

		final int slotIndex = slotIndex(companion);
		if (profession)
		{
			if (syncProfessionTravel(companion, phantom, owner, anchor, slotIndex))
			{
				return;
			}
		}
		else if (owner.getInstanceId() != phantom.getInstanceId())
		{
			stopProfessionAssist(companion, phantom);
			return;
		}

		// Владелец получил уровень — подтянуться до него, но не посреди драки: шмот и скиллы собираются заново.
		final var currentGear = profession ? template.getGear(phantom.getLevel()) : null;
		final boolean refreshProfession = profession && ((phantom.getPlayerClass().getId() != template.getClassId(phantom.getLevel()))
			|| ((currentGear != null) && !PhantomCompat.professionGearMatches(phantom, currentGear)));
		if (!companion.hunter && ((companion.relevelTo > phantom.getLevel()) || refreshProfession))
		{
			if (!owner.isInCombat() && !phantom.isCastingNow() && !phantom.isInCombat())
			{
				final int level = Math.max(phantom.getLevel(), companion.relevelTo);
				companion.relevelTo = 0;
				if (PhantomManager.getInstance().relevel(template, level))
				{
					// Скиллы выучены заново, вместе со старыми могли слететь их бафы.
					companion.nextAutoBuff = 0;
					LOGGER.info(getClass().getSimpleName() + ": " + companion.name + " leveled up to " + phantom.getLevel() + " after " + owner.getName() + ".");
				}
				return;
			}
		}
		else
		{
			companion.relevelTo = 0;
		}

		// Бой проигран (раздел 4.236): вся пачка назад, танк последним.
		if ((!profession || CompanionRegroup.active(phantom)) && retreats(companion, template, phantom, anchor, slotIndex, now))
		{
			return;
		}

		// Человек сейчас во втором окне: основной нового не начинает, только дотыкивает начатое.
		if (companion.hunter && PhantomSecondWindow.busyElsewhere(phantom, now))
		{
			return;
		}

		// Общий квест с живым (HunterQuestTogether): разговор у NPC, пропущенный этап, уступить добивание.
		if (companion.hunter && PhantomQuestTogether.drive(phantom, owner, now))
		{
			return;
		}

		// Нанят за деньги (HunterServices): счёт сделанного.
		if (companion.hunter)
		{
			PhantomServices.tick(phantom, owner, now);
		}

		// Поручение хозяина (PhantomCompanionErrands): едет за покупкой, пока не вернётся — не дерётся и не догоняет.
		if (!companion.hunter && !profession && PhantomErrands.drive(phantom, owner, now))
		{
			PACES.remove(phantom.getObjectId());
			resetFollowPosition(companion, phantom.getX(), phantom.getY(), phantom.getZ());
			return;
		}

		// В «паровозике» впереди идёт охотник, а владелец догоняет с задержкой Follow — телепорт к владельцу только совсем издалека.
		final int catchUp = (companion.mode == Mode.LEAD) || (companion.hunter && PhantomServices.leads(phantom)) ? LEAD_TELEPORT : PhantomPartyConfig.PHANTOM_CATCH_UP_RANGE;
		final boolean catchUpByTeleport = !profession || (anchor.getInstanceId() == 0);
		if (catchUpByTeleport && (companion.mode != Mode.STAY) && (phantom.calculateDistance2D(anchor) > catchUp))
		{
			if (profession)
			{
				teleportToPartyLeader(companion, phantom, anchor, slotIndex);
			}
			else
			{
				teleport(companion, phantom, slot(anchor, slotIndex));
			}
			return;
		}

		// Лидер ушёл дальше поводка: старый бой бросить и догонять. Обрывается только атака по врагу (цели ниже нет — stopProfessionAssist), хил, рес и баф доводятся до конца.
		final boolean leftBehind = profession && (companion.mode == Mode.ASSIST) && professionLeftBehind(phantom, anchor);

		// Охотник в пати живого пришёл с ней в город — свои городские дела, как после захода с кача (раздел 4.146).
		if (companion.hunter && PhantomHuntersConfig.HUNTER_PARTY_LIFE)
		{
			townChores(companion, template, phantom, owner, now);
		}

		// Ноблесс в пати живого дворянина и фон банка реплик (разделы 4.124, 4.122).
		PhantomPartyNoblesse.synchronize(owner, phantom, template, now);
		PhantomChatBank.getInstance().partyTick(phantom, template, now);
		PersonalCompanions.tick(phantom, now);
		if (!PersonalCompanions.readyForAction(phantom, now))
		{
			return;
		}
		if (PersonalCompanions.owned(phantom) && PhantomSummoner.tick(phantom, now))
		{
			return;
		}

		final boolean professionAssist = (template.getProfession() != null) && (companion.mode == Mode.ASSIST)
			&& !org.l2jmobius.gameserver.managers.world.X10World.inPveEvent(phantom);
		final Monster assistEnemy = professionAssist ? chooseProfessionEnemy(phantom, partyLeader(phantom, companion)) : null;
		final Monster previousAssist = companion.assistEnemy.get();
		if ((previousAssist != null) && (previousAssist != assistEnemy))
		{
			stopProfessionAssist(companion, phantom);
		}

		// Певец, танцор и шаман поют между ударами (PhantomSupport.combatBuff); баффер с оружием без каталога песен — сперва бафы и отдых, а когда всё висит, дерётся ниже, как воин.
		final boolean fights = PhantomSupport.fights(phantom, template);
		final boolean armed = !fights && PersonalRoles.armed(phantom, template);
		if (armed && PhantomSupport.act(phantom, profession ? owner : anchor, template.getRole(), now))
		{
			return;
		}
		if (PhantomSupport.isSupport(template) && !fights && !armed)
		{
			// Саппорты не дерутся (этап 3): лечат, бафают, отдыхают по MP, бьют только нежить, в остальное время идут следом.
			if (phantom.getAI().getIntention() == Intention.ATTACK)
			{
				calmDown(phantom);
			}

			// Моб бьёт саппорта вплотную — отойти от него и лечить с расстояния; отход не сбивать.
			if (PhantomTactics.kiting(phantom, now) || PhantomTactics.peel(phantom, now))
			{
				return;
			}

			if (PhantomSupport.act(phantom, profession ? owner : anchor, template.getRole(), now))
			{
				return;
			}
			if (professionAssist)
			{
				if ((assistEnemy != null) && beginProfessionAssist(companion, phantom, assistEnemy))
				{
					final boolean acting = supportStigma(phantom, assistEnemy, now) || PhantomSupport.smiteUndead(phantom, true, assistEnemy, now)
						|| PhantomSupport.combatBuff(phantom, template, assistEnemy, now)
						|| (PhantomSupport.canAssistAttack(phantom) && castSkill(phantom, assistEnemy));
					finishProfessionAssist(companion, phantom, assistEnemy);
					if (acting)
					{
						return;
					}
				}
			}
			else if (PhantomSupport.smiteUndead(phantom, companion.mode != Mode.STAY, null, now))
			{
				return;
			}
		}
		else
		{
			if ((template.getProfession() == null) && PhantomPartyNoblesse.maintain(phantom, now))
			{
				return;
			}

			// Маг или лучник отбегает от моба: каст по цели сбил бы отход. Моб бьёт вплотную — отойти сейчас, а не ждать тика охотника.
			// Под неуязвимостью — только отход, сразу, а не с тика охотника: первый же удар её снял бы.
			if (PhantomClassCards.busy(phantom, now) || PhantomTactics.kiting(phantom, now) || PhantomTactics.peel(phantom, now))
			{
				return;
			}

			// Напарник-танк: моб бьёт кого-то из пати — перетянуть на себя.
			if ((companion.mode != Mode.STAY) && PersonalTank.tick(phantom, template, now))
			{
				return;
			}

			if (PhantomSummoner.partyCubics(phantom, now))
			{
				return;
			}
			// Лекаря нет: лечат профет, шаман, маг новичков.
			if (!phantom.isCastingNow() && PhantomSupport.standIn(phantom, now))
			{
				return;
			}

			// «Паровозик»: качается сам родным AutoPlay, владелец идёт следом.
			if (companion.mode == Mode.LEAD)
			{
				if (!PhantomSupport.routineBuffs(phantom, template, now))
				{
					lead(companion, phantom, anchor);
				}
				return;
			}

			if (phantom.isCastingNow())
			{
				return;
			}

			if ((companion.mode != Mode.STAY) && !leftBehind && PhantomTactics.tauntForProfession(phantom, template, now))
			{
				return;
			}

			// Охотник в пати живого — тактика, как на споте: спойл и свип у гнома, агро танка на мобов, что бьют пати, отход мага и лучника (раздел 4.146).
			if (companion.hunter && PhantomHuntersConfig.HUNTER_PARTY_LIFE && PhantomTactics.tick(phantom, template, now))
			{
				return;
			}

			final Creature enemy = professionAssist ? assistEnemy : chooseEnemy(companion, phantom, profession ? owner : anchor);
			if (enemy != null)
			{
				companion.huntEmptySince = 0;
				if (professionAssist)
				{
					if (beginProfessionAssist(companion, phantom, assistEnemy))
					{
						if (!rejoinForCombat(companion, phantom, anchor, enemy, catchUpByTeleport)
							&& !PhantomSupport.combatBuff(phantom, template, enemy, now))
						{
							attack(phantom, enemy, true);
						}
						finishProfessionAssist(companion, phantom, assistEnemy);
					}
				}
				else if (!PhantomSupport.combatBuff(phantom, template, enemy, now))
				{
					attack(phantom, enemy, false);
				}
				return;
			}
			if (PhantomSupport.routineBuffs(phantom, template, now))
			{
				return;
			}

			PACES.remove(phantom.getObjectId());
			if (phantom.getAI().getIntention() == Intention.ATTACK)
			{
				calmDown(phantom);
			}

			// «Покачай меня», а бить некого: стоял бы рядом, пока кто-нибудь не реснётся. Ведёт на спот сам.
			if (huntEmpty(companion, phantom, profession ? owner : anchor, now))
			{
				setMode(owner, template, Mode.LEAD);
				PhantomChat.getInstance().event(phantom, owner, Event.HUNT_EMPTY, "вокруг не осталось свободных мобов — ты говоришь ему, что тут пусто, и ведёшь его за собой на другой спот", "тут пусто, пошли за мной");
				return;
			}
		}

		// Охотник подбирает, что лежит рядом: адену и вещи, брошенные игроком (лут с мобов по автолуту и так делит пати).
		if (companion.hunter && pickUp(phantom))
		{
			return;
		}

		// Нанятый проводник идёт впереди заказчика.
		if (companion.hunter && (companion.mode != Mode.STAY) && PhantomServices.lead(phantom, owner, now))
		{
			resetFollowPosition(companion, phantom.getX(), phantom.getY(), phantom.getZ());
			return;
		}

		if (companion.mode == Mode.STAY)
		{
			hold(companion, phantom);
		}
		else if (!PhantomSupport.isSupport(template) && PhantomPartyMind.sits(phantom, profession ? owner : anchor, REST_NEAR, now))
		{
			if (!phantom.isSitting())
			{
				phantom.sitDown();
			}
		}
		else
		{
			follow(companion, phantom, anchor, slotIndex, profession, catchUpByTeleport);
		}
	}

	/** На бегу лечат тех, у кого здоровья меньше стольких процентов. */
	private static final int AWAY_HEAL = 50;

	/** @return напарник отходит вместе с пачкой или отдыхает там, куда отошли ({@link PhantomPartyRetreat}) */
	private static boolean retreats(Companion companion, PhantomTemplate template, Player phantom, Player boss, int slotIndex, long now)
	{
		final PhantomPartyRetreat.Step step = PhantomPartyRetreat.step(phantom, boss, now);
		if (step == PhantomPartyRetreat.Step.NONE)
		{
			return false;
		}
		PACES.remove(phantom.getObjectId());
		companion.huntEmptySince = 0;
		// Приказы «хил» и «рес» слышны и на бегу, а за живым лекарь бежит и лечит: иначе его добили бы в спину.
		final boolean support = PhantomSupport.isSupport(template);
		if (step == PhantomPartyRetreat.Step.FOLLOW)
		{
			if (!support || !PhantomSupport.healAway(phantom, template.getRole(), AWAY_HEAL, now))
			{
				final boolean profession = template.getProfession() != null;
				follow(companion, phantom, boss, slotIndex, profession, !profession || (boss.getInstanceId() == 0));
			}
			return true;
		}
		resetFollowPosition(companion, phantom.getX(), phantom.getY(), phantom.getZ());
		if (step == PhantomPartyRetreat.Step.RUN)
		{
			if (support)
			{
				PhantomSupport.healAway(phantom, template.getRole(), 0, now);
			}
			return true;
		}

		// Добежали: лекарь лечит, боец отбивается от погони, никого нет — сидят.
		if (support && PhantomSupport.healAway(phantom, template.getRole(), 100, now))
		{
			return true;
		}
		final Monster attacker = attackerOf(companion, phantom, boss);
		if ((attacker != null) && (!support || PhantomSupport.fights(phantom, template)))
		{
			if (!phantom.isCastingNow())
			{
				attack(phantom, attacker);
			}
			return true;
		}
		if (attacker == null)
		{
			PhantomPartyRetreat.settle(phantom, boss);
		}
		return true;
	}

	/** Стоял по приказу, велено отходить: с места снимается и дальше ходит следом. */
	void leavePost(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		if ((companion != null) && (companion.mode == Mode.STAY))
		{
			changeMode(companion, PhantomData.getInstance().getTemplate(companion.name), Mode.FOLLOW);
		}
	}

	/**
	 * Охотник в пати живого (раздел 4.146): своя жизнь, как на кач, — в городе надеть удачный дроп, сдать хлам, купить шмот, профу, заточку, стрелы, банки и сосы
	 * ({@link PhantomHunterOutfit#townChores}: за свою адену, автососки снова на сосы грейда). Сам в город не ходит, водит пати живой: дела — когда оба в мирной зоне
	 * и не в бою. Пришли в город — сразу (не чаще {@value #CHORES_GAP} мс), стоят в городе — раз в {@value #CHORES_INTERVAL} мс.
	 */
	private static void townChores(Companion companion, PhantomTemplate template, Player phantom, Player owner, long now)
	{
		final boolean inTown = phantom.isInsideZone(ZoneId.PEACE) && owner.isInsideZone(ZoneId.PEACE);
		if (inTown && !companion.inTown)
		{
			companion.choresDue = true;
		}
		companion.inTown = inTown;
		if (!inTown || phantom.isInCombat() || owner.isInCombat() || phantom.isCastingNow() || phantom.isAttackingNow())
		{
			return;
		}

		final long since = now - companion.lastChores;
		if ((since < CHORES_GAP) || (!companion.choresDue && (since < CHORES_INTERVAL)))
		{
			return;
		}

		companion.choresDue = false;
		companion.lastChores = now;
		final List<String> done = PhantomHunterOutfit.townChores(phantom, template, companion.unsold);
		LOGGER.info(PhantomCompanionManager.class.getSimpleName() + ": " + companion.name + " (" + phantom.getLevel() + ") in town with the party of " + owner.getName() + ": " + (done.isEmpty() ? "nothing to do" : String.join(", ", done)) + ".");
	}

	/**
	 * @return режим HUNT, вокруг пусто и владелец стоит уже {@value #HUNT_EMPTY_WAIT} мс
	 */
	private static boolean huntEmpty(Companion companion, Player phantom, Player owner, long now)
	{
		// Мёртвый хозяин «стоит», а в паузе пусто нарочно: от тела и от хилера не уводить. Танк уже идёт к мобу — не пусто. В пачке пешки место выбирает ведущая.
		if ((companion.mode != Mode.HUNT) || owner.isMoving() || owner.isDead() || !living(owner) || PhantomPartyMind.holds(owner, now) || PhantomPartyHunt.waits(phantom, owner, now))
		{
			companion.huntEmptySince = 0;
			return false;
		}

		if (companion.huntEmptySince == 0)
		{
			companion.huntEmptySince = now;
		}
		return (now - companion.huntEmptySince) >= HUNT_EMPTY_WAIT;
	}

	/**
	 * События для реплик (этап 4): новый уровень и смерть владельца, своя смерть и рес, мало HP у владельца (говорит хилер).
	 */
	private static void observe(Companion companion, PhantomTemplate template, Player phantom, Player owner)
	{
		if (!isPartiedWith(owner, phantom))
		{
			companion.ownerLevel = owner.getLevel();
			companion.ownerDead = owner.isDead();
			companion.selfDead = phantom.isDead();
			return;
		}

		final PhantomChat chat = PhantomChat.getInstance();
		final boolean healer = template.getRole() == PhantomTemplate.Role.HEALER;
		if ((companion.ownerLevel > 0) && (owner.getLevel() > companion.ownerLevel))
		{
			companion.relevelTo = owner.getLevel();
			chat.event(phantom, owner, Event.OWNER_LEVEL_UP, owner.getName() + " только что получил " + owner.getLevel() + " уровень", PhantomSpeech.format("грац с %s!", owner.getLevel()));
		}
		companion.ownerLevel = owner.getLevel();

		// О смерти владельца говорит хилер (он и поднимет), без хилера в пати — любой.
		if (owner.isDead() && !companion.ownerDead && (healer || !partyHasHealer(phantom)))
		{
			chat.event(phantom, owner, Event.OWNER_DIED, owner.getName() + " погиб" + (healer ? ", ты сейчас его поднимешь" : ""), healer ? "ща подниму" : null);
		}
		companion.ownerDead = owner.isDead();

		if (phantom.isDead() && !companion.selfDead)
		{
			chat.event(phantom, owner, Event.DIED, "тебя убили, лежишь и ждёшь реса", null);
		}
		else if (!phantom.isDead() && companion.selfDead)
		{
			PersonalCompanions.afterRevive(phantom);
			chat.event(phantom, owner, Event.REVIVED, "тебя подняли, ты снова на ногах", "спс за рес");
		}
		companion.selfDead = phantom.isDead();

		if (healer && !owner.isDead() && owner.isInCombat() && ((owner.getCurrentHp() * 100) < (owner.getMaxHp() * OWNER_LOW_HP)))
		{
			chat.event(phantom, owner, Event.OWNER_LOW_HP, "у " + owner.getName() + " в бою осталось " + (int) ((owner.getCurrentHp() * 100) / Math.max(1, owner.getMaxHp())) + "% HP, ты его лечишь", "держись!");
		}
	}

	private static boolean partyHasHealer(Player phantom)
	{
		final Party party = phantom.getParty();
		if (party == null)
		{
			return false;
		}
		for (Player member : party.getMembers())
		{
			final PhantomTemplate template = PhantomManager.getInstance().isPhantom(member) ? PhantomData.getInstance().getTemplate(member.getName()) : null;
			if ((template != null) && (template.getRole() == PhantomTemplate.Role.HEALER))
			{
				return true;
			}
		}
		return false;
	}

	private static boolean supportStigma(Player phantom, Monster enemy, long now)
	{
		final Skill stigma = PhantomSupport.usable(phantom, PhantomSupport.SHILLIEN_STIGMA);
		return (stigma != null) && PhantomSupport.applyStigma(phantom, stigma, enemy, now);
	}

	private synchronized void removeMissingCompanion(Companion companion, PhantomTemplate template)
	{
		if ((template == null) || (PhantomManager.getInstance().getPhantom(template) == null))
		{
			_companions.remove(key(companion.name), companion);
		}
	}

	/** Лидер вышел из игры, и пати досталась первому в списке, то есть пешке. Ведомая пешка вести не должна: лидерство — хозяину, а нет его — любому живому. */
	private static void giveLeadBack(Player phantom, Player owner)
	{
		final Party party = phantom.getParty();
		if ((party == null) || !party.isLeader(phantom))
		{
			return;
		}
		final Player next = (owner != null) && owner.isOnline() && party.containsPlayer(owner) ? owner : party.getMembers().stream().filter(member -> (member != phantom) && member.isOnline() && living(member)).findFirst().orElse(null);
		if (next != null)
		{
			party.changePartyLeader(next.getName());
			LOGGER.info(PhantomCompanionManager.class.getSimpleName() + ": " + phantom.getName() + " gives the lead of the party back to " + next.getName() + ".");
		}
	}

	/** Хозяина выкинуло, а рядом друг: до его возвращения лекарь лечит и поднимает, боец отбивается. Новых мобов не берут. */
	private static void carryOn(PhantomTemplate template, Player phantom, long now)
	{
		final Party party = phantom.getParty();
		final Player friend = (party == null) || (template.getProfession() != null) ? null : party.getMembers().stream()
			.filter(member -> member.isOnline() && living(member) && (member.getInstanceId() == phantom.getInstanceId()) && (member.calculateDistance2D(phantom) <= PhantomSupport.SUPPORT_RANGE)).findFirst().orElse(null);
		if (friend == null)
		{
			return;
		}
		if (phantom.isDead())
		{
			if (phantom.isReviveRequested() && !PhantomInstanceDeath.handles(phantom))
			{
				phantom.reviveAnswer(1);
			}
			return;
		}
		if (PhantomSupport.isSupport(template) && PhantomSupport.act(phantom, friend, template.getRole(), now))
		{
			return;
		}
		final Monster attacker = selfAttacker(phantom);
		if (attacker != null)
		{
			attack(phantom, attacker);
		}
	}

	private boolean currentCompanion(Companion companion, PhantomTemplate template, Player phantom, int ownerId)
	{
		return (_companions.get(key(companion.name)) == companion) && (companion.ownerId == ownerId)
			&& (PhantomManager.getInstance().getPhantom(template) == phantom);
	}

	private synchronized void cleanupOfflineCompanion(Companion companion, PhantomTemplate template, Player phantom, int ownerId, long now)
	{
		final Player owner = World.getPlayer(ownerId);
		if (!currentCompanion(companion, template, phantom, ownerId) || ((owner != null) && owner.isOnline())
			|| (companion.ownerAwaySince == 0) || ((now - companion.ownerAwaySince) <= (PhantomPartyConfig.PHANTOM_OWNER_LOGOUT_GRACE * 1000L)))
		{
			return;
		}
		if (companion.hunter)
		{
			PhantomServices.dropped(phantom);
			release(template, true);
			LOGGER.info(getClass().getSimpleName() + ": " + companion.name + " goes back to hunting, the party leader is offline.");
			return;
		}
		removeInactiveCompanion(companion, template, phantom);
		LOGGER.info(getClass().getSimpleName() + ": " + companion.name + " left the world, the owner is offline.");
	}

	private synchronized void cleanupInaccessibleCompanion(Companion companion, PhantomTemplate template, Player phantom, Player owner)
	{
		if (currentCompanion(companion, template, phantom, owner.getObjectId()) && (PersonalCompanionClans.access(owner, template) != null))
		{
			removeInactiveCompanion(companion, template, phantom);
		}
	}

	private void removeInactiveCompanion(Companion companion, PhantomTemplate template, Player phantom)
	{
		_companions.remove(key(companion.name), companion);
		stopProfessionAssist(companion, phantom);
		if (phantom.getParty() != null)
		{
			phantom.leaveParty();
		}
		PhantomManager.getInstance().despawn(template);
	}

	private synchronized void releaseSeparatedHunter(Companion companion, PhantomTemplate template, Player phantom, Player owner)
	{
		if (currentCompanion(companion, template, phantom, owner.getObjectId()) && !isPartiedWith(owner, phantom))
		{
			PhantomServices.dropped(phantom);
			release(template, true);
		}
	}

	private synchronized void leaveSeparatedParty(Companion companion, PhantomTemplate template, Player phantom, Player owner)
	{
		if (currentCompanion(companion, template, phantom, owner.getObjectId()) && !isPartiedWith(owner, phantom) && (phantom.getParty() != null))
		{
			phantom.leaveParty();
		}
	}

	private synchronized void dismissSeparatedProfession(Companion companion, Player owner, PhantomTemplate template)
	{
		if ((_companions.get(key(companion.name)) == companion) && (companion.ownerId == owner.getObjectId()) && !isPartiedWith(owner, template))
		{
			dismiss(owner, template, true);
		}
	}

	private static Player professionTravelLeader(Player phantom, Player owner)
	{
		final Party party = phantom.getParty();
		final Player leader = party == null ? null : party.getLeader();
		if (PhantomCompat.professionUsesOwnerAnchor(phantom, owner, leader))
		{
			return owner;
		}
		return ((leader != null) && leader.isOnline() && !leader.isFakePlayer()) ? leader : owner;
	}

	private void onProfessionTeleport(Player player)
	{
		if (player.isFakePlayer())
		{
			final Companion companion = _companions.get(key(player.getName()));
			final PhantomTemplate template = companion == null ? null : PhantomData.getInstance().getTemplate(companion.name);
			if ((template != null) && (template.getProfession() != null) && (companion.mode == Mode.STAY))
			{
				companion.stayAt = new Location(player.getX(), player.getY(), player.getZ());
			}
			return;
		}

		final Party party = player.getParty();
		if (party == null)
		{
			return;
		}
		for (Player member : party.getMembers())
		{
			final Companion companion = _companions.get(key(member.getName()));
			final PhantomTemplate template = companion == null ? null : PhantomData.getInstance().getTemplate(companion.name);
			if ((template != null) && (template.getProfession() != null)
				&& ((party.getLeader() == player) || ((companion.ownerId == player.getObjectId()) && PhantomCompat.professionUsesOwnerAnchor(member, player, party.getLeader()))))
			{
				companion.leaderTeleport.set(player);
				PACES.remove(member.getObjectId());
			}
		}
	}

	/** Возвращает true, пока напарник перемещается или ждёт допуска в зону лидера. */
	private static boolean syncProfessionTravel(Companion companion, Player phantom, Player owner, Player leader, int slotIndex)
	{
		final boolean differentInstance = phantom.getInstanceId() != leader.getInstanceId();
		final Player justTeleported = companion.leaderTeleport.getAndSet(null);
		final boolean stay = companion.mode == Mode.STAY;
		final boolean timedZoneTransition = PhantomCompat.professionTimedZoneTransition(phantom, leader);
		if (stay && !timedZoneTransition && (!differentInstance || (leader.getInstanceId() != 0)))
		{
			return differentInstance;
		}

		if (!PhantomCompat.canFollowProfessionTravel(phantom, leader))
		{
			if (!companion.waitingForZone)
			{
				companion.waitingForZone = true;
				stopProfessionAssist(companion, phantom);
				PACES.remove(phantom.getObjectId());
				phantom.abortCast();
				phantom.stopMove(null);
				calmDown(phantom);
				if ((companion.mode == Mode.LEAD) && phantom.isAutoPlaying())
				{
					AutoPlayTaskManager.getInstance().stopAutoPlay(phantom);
				}
				owner.sendMessage(phantom.getName() + tr(" ждёт снаружи: вход в зону лидера недоступен."));
			}
			return true;
		}
		companion.waitingForZone = false;

		if (differentInstance || timedZoneTransition || ((justTeleported == leader) && !phantom.isInsideRadius3D(leader, SLOT_DISTANCE + SETTLED_RANGE)))
		{
			teleportToPartyLeader(companion, phantom, leader, slotIndex);
			return true;
		}
		return false;
	}

	private static void teleportToPartyLeader(Companion companion, Player phantom, Player leader, int slotIndex)
	{
		final Location destination = slot(leader, slotIndex);
		stopProfessionAssist(companion, phantom);
		PACES.remove(phantom.getObjectId());
		prepareTeleport(phantom);
		PhantomCompat.teleportProfessionCompanion(phantom, leader, destination);
		resetFollowPosition(companion, phantom.getX(), phantom.getY(), phantom.getZ());
		if (companion.mode == Mode.STAY)
		{
			companion.stayAt = new Location(phantom.getX(), phantom.getY(), phantom.getZ());
		}
	}

	private static Player partyLeader(Player phantom, Companion companion)
	{
		final Party party = phantom.getParty();
		final Player owner = World.getPlayer(companion.ownerId);
		if ((party == null) || (owner == null) || !owner.isOnline() || !party.containsPlayer(owner))
		{
			return null;
		}
		final Player partyLead = party.getLeader();
		final Player leader = PhantomCompat.professionUsesOwnerAnchor(phantom, owner, partyLead) ? owner : partyLead;
		return ((leader != null) && leader.isOnline() && !leader.isFakePlayer() && !leader.isAlikeDead()
			&& !leader.isTeleporting() && (leader.getInstanceId() == phantom.getInstanceId()) && !leader.isInsideZone(ZoneId.PEACE)) ? leader : null;
	}

	/** По расстоянию, а не по каждому шагу лидера: он бегает за добычей и отходит от моба почти всё время. */
	private static boolean professionLeftBehind(Player phantom, Player leader)
	{
		return (leader != null) && !phantom.isInsideRadius3D(leader, PhantomPartyConfig.PHANTOM_DEFEND_RANGE);
	}

	/** Напарник по профессии идёт за лидером и отстал: новых дел на месте не начинает. */
	boolean leftBehind(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		return (companion != null) && ((companion.mode == Mode.ASSIST) || (companion.mode == Mode.FOLLOW)) && professionLeftBehind(phantom, professionAnchor(phantom));
	}

	/** @return за кем ходит напарник по профессии; {@code null} — это не он или хозяина нет */
	Player professionAnchor(Player phantom)
	{
		final Player owner = professionOwner(phantom);
		return owner == null ? null : professionTravelLeader(phantom, owner);
	}

	private static boolean canAssistProfessionTarget(Player phantom, Player leader, Monster enemy)
	{
		final Party party = phantom.getParty();
		if ((leader == null) || (party == null) || (leader.getParty() != party) || (enemy.getInstanceId() != phantom.getInstanceId())
			|| phantom.isInsideZone(ZoneId.PEACE) || professionLeftBehind(phantom, leader) || !validEnemy(phantom, enemy))
		{
			return false;
		}
		final WorldObject selected = leader.getTarget();
		// Приказ лидера остаётся действительным, пока он видит цель, даже если напарнику нужно обойти препятствие.
		final GeoEngine geo = GeoEngine.getInstance();
		if (!geo.canSeeTarget(phantom, enemy) && ((selected != enemy) || !geo.canSeeTarget(leader, enemy)))
		{
			return false;
		}
		final WorldObject victim = PhantomHunterOutfit.victimOf(enemy);
		final boolean attackingParty = (victim instanceof Player ally) && party.containsPlayer(ally)
			&& ((enemy.getAI().getIntention() == Intention.ATTACK) || enemy.isInCombat());
		if (attackingParty && (phantom.calculateDistance2D(enemy) <= PhantomPartyConfig.PHANTOM_DEFEND_RANGE) &&
			(leader.calculateDistance3D(enemy) <= PhantomPartyConfig.PHANTOM_DEFEND_RANGE))
		{
			return true;
		}
		// Боевой режим сохраняется после последнего удара. Выделение новой цели само по себе не является приказом атаковать.
		final boolean leaderAttacks = ((leader.getAI().getIntention() == Intention.ATTACK) && (PhantomCompat.attackTarget(leader) == enemy))
			|| ((leader.getAI().getIntention() == Intention.CAST) && (leader.getAI().getCastTarget() == enemy));
		return (selected == enemy) && (leader.calculateDistance2D(enemy) <= PhantomPartyConfig.PHANTOM_ASSIST_RANGE)
			&& leaderAttacks && !takenByOthers(enemy, phantom);
	}

	private static Monster chooseProfessionEnemy(Player phantom, Player leader)
	{
		if (leader == null)
		{
			return null;
		}
		final WorldObject selected = leader.getTarget();
		// Танк сохраняет главную цель рейда, ДД перехватывают тех, кто атакует саппорт.
		if ((PersonalRoles.of(phantom) == PhantomTemplate.Role.TANK) && (selected instanceof Monster boss) && boss.isRaid() && !boss.isRaidMinion() && canAssistProfessionTarget(phantom, leader, boss))
		{
			return boss;
		}
		final Monster danger = PersonalTank.professionEnemy(phantom);
		if ((danger != null) && canAssistProfessionTarget(phantom, leader, danger))
		{
			return danger;
		}
		if ((selected instanceof Monster enemy) && canAssistProfessionTarget(phantom, leader, enemy))
		{
			return enemy;
		}
		if ((phantom.getTarget() instanceof Monster enemy) && canAssistProfessionTarget(phantom, leader, enemy))
		{
			return enemy;
		}
		// Если лидер не отдаёт приказ атаковать, продолжаем защиту пати от уже напавших мобов.
		return World.getVisibleObjectsInRange(phantom, Monster.class, PhantomPartyConfig.PHANTOM_DEFEND_RANGE).stream()
			.filter(enemy -> canAssistProfessionTarget(phantom, leader, enemy))
			.min(Comparator.comparingDouble(phantom::calculateDistance2D)).orElse(null);
	}

	private static boolean professionAssistCurrent(Companion companion, Player phantom, Monster enemy)
	{
		return (companion.assistEnemy.get() == enemy) && (companion.mode == Mode.ASSIST)
			&& (getInstance()._companions.get(key(companion.name)) == companion)
			&& canAssistProfessionTarget(phantom, partyLeader(phantom, companion), enemy);
	}

	private static boolean beginProfessionAssist(Companion companion, Player phantom, Monster enemy)
	{
		companion.assistEnemy.set(enemy);
		if (professionAssistCurrent(companion, phantom, enemy))
		{
			return true;
		}
		finishProfessionAssist(companion, phantom, enemy);
		return false;
	}

	// Приказ или смена цели лидера могли прийти во время запуска каста: отменяем только устаревшие действия по этой цели.
	private static void finishProfessionAssist(Companion companion, Player phantom, Monster enemy)
	{
		if (!professionAssistCurrent(companion, phantom, enemy))
		{
			companion.assistEnemy.compareAndSet(enemy, null);
			cancelProfessionAttack(phantom, enemy);
		}
	}

	private static void stopProfessionAssist(Companion companion, Player phantom)
	{
		final Monster previous = companion.assistEnemy.getAndSet(null);
		if (previous != null)
		{
			cancelProfessionAttack(phantom, previous);
		}
	}

	private static void cancelProfessionAttack(Player phantom, Monster enemy)
	{
		PACES.computeIfPresent(phantom.getObjectId(), (id, pace) -> pace.target == enemy ? null : pace);
		if (phantom.getTarget() == enemy)
		{
			phantom.abortCast();
			phantom.stopMove(null);
			calmDown(phantom);
		}
	}

	/**
	 * Кого бить: моба, который бьёт самого напарника ({@link #selfAttacker}), затем цель владельца (режимы ASSIST и HUNT, владелец в бою), затем текущего противника, затем ближайшего моба, который бьёт нас;
	 * в режиме HUNT — ещё и свободного моба вокруг владельца. Владелец убежал дальше поводка «кач тут» — никого: догнать.
	 * В HUNT цель владельца достаётся одному ({@link #ownerTargetIsMine}), остальные берут её, только когда свободных мобов нет (2026-11-06).
	 */
	private static Creature chooseEnemy(Companion companion, Player phantom, Player owner)
	{
		// Рейд (разделы 4.43, 4.45): своё дело (личинка Королевы) и охота на Танатоса — цель-игрок, которую ниже не берут.
		final Creature raidTarget = PhantomRaid.getInstance().companionTarget(phantom);
		if (raidTarget != null)
		{
			return raidTarget;
		}

		// PvP (раздел 4.119): цель владельца и те, кто бьёт пати. Раньше напарник видел только монстров и стоял, пока владельца убивали.
		if (PhantomHuntersConfig.HUNTER_COMBAT_FIXES)
		{
			final Creature foe = pvpEnemy((companion.mode == Mode.ASSIST) || (companion.mode == Mode.HUNT), companion.mode != Mode.STAY, phantom, owner);
			if (foe != null)
			{
				return foe;
			}
		}

		// Танк идёт к мобу, который бьёт лекаря или мага, даже если агро ещё в откате.
		final Monster threat = companion.mode == Mode.STAY ? null : PersonalTank.enemy(phantom);
		if (threat != null)
		{
			return threat;
		}

		final boolean hunt = companion.mode == Mode.HUNT;
		final int leash = hunt ? (owner.isMoving() ? HUNT_RUN_LEASH : HUNT_LEASH) : CHASE_LEASH;
		if (hunt && (phantom.calculateDistance2D(owner) > leash))
		{
			return null;
		}

		// Сначала свой обидчик (2026-11-04): моб бьёт самого напарника — сперва он, потом снова цель владельца. Раньше цель владельца шла первой,
		// и Arhimag в пати автора бил её, пока сзади его бил другой моб; отбивался только маг и только от того, кто вплотную (attack, meleeAttacker).
		if ((companion.mode == Mode.ASSIST) || hunt)
		{
			final Monster own = selfAttacker(phantom);
			if (own != null)
			{
				return own;
			}
		}

		// «Бей мою цель»: танка рядом нет — моба с лекаря или бафера снимает один ДД, ближайший из свободных. «Кач тут» делит мобов сам (ниже).
		if (companion.mode == Mode.ASSIST)
		{
			final Monster danger = PersonalTank.rescue(phantom, owner);
			if ((danger != null) && rescueIsMine(phantom, owner, danger))
			{
				return danger;
			}
		}

		// Пачка делит мобов одним решением (раздел 4.230): каждому своего, на толстого вместе, товарищу помогают раньше, чем берут нового. Никого не досталось — ниже цель того, кто командует.
		if (hunt && PhantomPartyHunt.enabled())
		{
			final Monster shared = PhantomPartyHunt.target(phantom, owner, System.currentTimeMillis());
			if ((shared != null) && worthGoing(phantom, shared))
			{
				return shared;
			}
		}

		// «Кач тут» (решение автора 2026-11-06, жалоба пользователя «по факту я их качаю, а не они меня»): цель владельца берёт один напарник,
		// остальные бьют свободных мобов вокруг; свободных нет — тоже на неё (в конце). Раньше на неё бежали все, и вокруг стояли нетронутые мобы.
		Monster ownerTarget = null;
		if (((companion.mode == Mode.ASSIST) || hunt) && !owner.isDead())
		{
			final WorldObject target = owner.getTarget();
			if ((target instanceof Monster) && isEnemy(phantom, (Monster) target) && (owner.calculateDistance2D(target) <= PhantomPartyConfig.PHANTOM_ASSIST_RANGE) && (owner.isInCombat() || (PhantomHunterOutfit.victimOf((Monster) target) == owner)))
			{
				if (!hunt || ownerTargetIsMine(phantom, owner, (Monster) target))
				{
					return (Monster) target;
				}
				ownerTarget = (Monster) target;
			}
		}

		// Кого бить первым, перенял у живого (HunterPlayStyle): только из тех, кто уже дерётся с пати, и после цели владельца.
		if (PhantomStyle.choosesTarget(phantom))
		{
			final Monster taught = PhantomStyle.pick(phantom, World.getVisibleObjectsInRange(phantom, Monster.class, PhantomPartyConfig.PHANTOM_DEFEND_RANGE).stream()
				.filter(monster -> isEnemy(phantom, monster) && attacksUs(monster, companion, phantom, owner)).toList());
			if (taught != null)
			{
				return taught;
			}
		}

		// Своего противника держит; в «кач тут» — добивает, даже если моб бьёт не его. Цель владельца — только тот, кому она досталась.
		final WorldObject current = phantom.getTarget();
		if ((current instanceof Monster) && (current != ownerTarget) && isEnemy(phantom, (Monster) current) && (hunt && !PhantomPartyHunt.enabled() ? !takenByOthers((Monster) current, phantom) : attacksUs((Monster) current, companion, phantom, owner)) && (owner.calculateDistance2D(current) <= leash))
		{
			return (Monster) current;
		}

		Monster nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, PhantomPartyConfig.PHANTOM_DEFEND_RANGE))
		{
			if ((monster == ownerTarget) || !isEnemy(phantom, monster) || !attacksUs(monster, companion, phantom, owner))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(monster);
			if (distance < nearestDistance)
			{
				nearest = monster;
				nearestDistance = distance;
			}
		}
		if ((nearest != null) || !hunt)
		{
			return nearest;
		}
		// Кто-то лежит или хилер без маны (раздел 4.220): новых не берём, цель игрока — всегда.
		if (PhantomPartyHunt.enabled() || PhantomPartyMind.holds(owner, System.currentTimeMillis()))
		{
			return ownerTarget;
		}

		// «Кач тут»: свободный моб вокруг владельца — стоит: HUNT_RADIUS, бежит: HUNT_RUN_RADIUS (только тех, кто у него под ногами).
		// Не РБ, не сильнее владельца больше чем на HUNT_LEVEL_UP, не чужой (бьёт не нашу пати).
		final int radius = owner.isMoving() ? HUNT_RUN_RADIUS : HUNT_RADIUS;
		for (Monster monster : World.getVisibleObjectsInRange(owner, Monster.class, radius))
		{
			if ((monster == ownerTarget) || !isEnemy(phantom, monster) || monster.isRaid() || (monster.getLevel() > (owner.getLevel() + HUNT_LEVEL_UP)) || takenByOthers(monster, phantom))
			{
				continue;
			}

			// Моб, которого уже бьёт кто-то из пати, — как будто дальше: разойтись по разным, а не толпой на ближайшего.
			final double distance = phantom.calculateDistance2D(monster) + (targetedByParty(monster, phantom) ? HUNT_SPREAD : 0);
			if (distance < nearestDistance)
			{
				nearest = monster;
				nearestDistance = distance;
			}
		}
		return nearest != null ? nearest : ownerTarget;
	}

	/**
	 * «Кач тут»: кому из напарников владельца в этом режиме достаётся его цель. Сначала тем, кто уже её бьёт (чтобы цель не прыгала
	 * между ними каждый тик), из них — ближайшему; никто не бьёт — ближайшему к ней. Равные — по меньшему objectId.
	 */
	private static boolean ownerTargetIsMine(Player phantom, Player owner, Monster target)
	{
		final Party party = owner.getParty();
		if (party == null)
		{
			return true;
		}
		Player best = null;
		boolean bestHolds = false;
		double bestDistance = Double.MAX_VALUE;
		for (Player member : party.getMembers())
		{
			if ((member == owner) || member.isDead())
			{
				continue;
			}
			final Companion other = getInstance()._companions.get(key(member.getName()));
			if ((other == null) || (getInstance().commanderOf(member) != owner) || (other.mode != Mode.HUNT))
			{
				continue;
			}
			final boolean holds = member.getTarget() == target;
			final double distance = member.calculateDistance2D(target);
			if ((best == null) || (holds && !bestHolds) || ((holds == bestHolds) && ((distance < bestDistance) || ((distance == bestDistance) && (member.getObjectId() < best.getObjectId())))))
			{
				best = member;
				bestHolds = holds;
				bestDistance = distance;
			}
		}
		return (best == null) || (best == phantom);
	}

	/** Кому идти выручать лекаря: ближайшему к мобу ДД в «бей мою цель», на котором самом никто не висит и который сам пошёл бы за этим мобом (видит его, танка рядом нет). Равные — по меньшему objectId. */
	private static boolean rescueIsMine(Player phantom, Player owner, Monster danger)
	{
		final double distance = phantom.calculateDistance2D(danger);
		for (Player member : phantom.getParty().getMembers())
		{
			if ((member == phantom) || (member == owner) || member.isAlikeDead() || (member.getInstanceId() != phantom.getInstanceId()) || (PersonalRoles.of(member) != PhantomTemplate.Role.DAMAGE))
			{
				continue;
			}
			final Companion other = getInstance()._companions.get(key(member.getName()));
			if ((other == null) || (other.mode != Mode.ASSIST) || (getInstance().commanderOf(member) != owner))
			{
				continue;
			}
			final double his = member.calculateDistance2D(danger);
			if (((his < distance) || ((his == distance) && (member.getObjectId() < phantom.getObjectId()))) && (selfAttacker(member) == null) && (PersonalTank.rescue(member, owner) == danger))
			{
				return false;
			}
		}
		return true;
	}

	/**
	 * @return моба уже держит целью кто-то ещё из пати
	 */
	private static boolean targetedByParty(Monster monster, Player phantom)
	{
		final Party party = phantom.getParty();
		if (party == null)
		{
			return false;
		}
		for (Player member : party.getMembers())
		{
			if ((member != phantom) && (member.getTarget() == monster))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * Противник в PvP: цель владельца, пока он в бою, или ближайший, кто бьёт самого напарника, а кроме режима «стой» — владельца и его пати. Драк сам не начинает: война или флаг рядом — не повод.
	 * @param assist бить цель владельца
	 * @param protect защищать владельца и пати, а не только себя
	 * @return цель или {@code null}
	 */
	private static Creature pvpEnemy(boolean assist, boolean protect, Player phantom, Player owner)
	{
		if (assist && !owner.isDead() && owner.isInCombat() && (owner.getTarget() instanceof Creature))
		{
			final Creature target = (Creature) owner.getTarget();
			if ((owner.calculateDistance2D(target) <= PhantomPartyConfig.PHANTOM_ASSIST_RANGE) && isPvpEnemy(phantom, owner, target))
			{
				return target;
			}
		}

		Creature nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Playable other : World.getVisibleObjectsInRange(phantom, Playable.class, PhantomPartyConfig.PHANTOM_DEFEND_RANGE))
		{
			final WorldObject victim = other.getTarget();
			final boolean onUs = (victim == phantom) || (protect && ((victim == owner) || ((victim instanceof Player ally) && isPartiedWith(ally, owner))));
			if (!onUs || (!other.isAttackingNow() && !PhantomCompat.castsHarm(other) && (other.getAI().getIntention() != Intention.ATTACK)) || (owner.calculateDistance2D(other) > CHASE_LEASH) || !isPvpEnemy(phantom, owner, other))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(other);
			if (distance < nearestDistance)
			{
				nearest = other;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * @return игрока или его слугу можно бить, не становясь ПК: чужой, вне мирной зоны, на него законно нападать и напарнику, и владельцу. Белого не тронет, даже если он в цели у владельца.
	 */
	private static boolean isPvpEnemy(Player phantom, Player owner, Creature target)
	{
		final Player enemy = target instanceof Player ? (Player) target : target instanceof Summon ? ((Summon) target).getOwner() : null;
		// Из списка друзей — только если хозяин сам его бьёт.
		if ((enemy != null) && owner.getFriendList().contains(enemy.getObjectId())
			&& !((owner.getTarget() == target) && (owner.isAttackingNow() || (owner.getAI().getIntention() == Intention.ATTACK) || PhantomCompat.castsHarm(owner))))
		{
			return false;
		}
		if ((enemy == null) || (enemy == owner) || (enemy == phantom) || target.isAlikeDead() || target.isInvul() || enemy.isInOlympiadMode() || enemy.isInDuel() || enemy.isOnEvent() || enemy.isSpawnProtected())
		{
			return false;
		}
		if (isPartiedWith(enemy, owner) || isPartiedWith(enemy, phantom) || ((owner.getClanId() != 0) && (owner.getClanId() == enemy.getClanId())) || ((owner.getAllyId() != 0) && (owner.getAllyId() == enemy.getAllyId())))
		{
			return false;
		}
		if ((target.getInstanceId() != phantom.getInstanceId()) || phantom.isInsideZone(ZoneId.PEACE) || owner.isInsideZone(ZoneId.PEACE) || target.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		return target.isAutoAttackable(phantom) && target.isAutoAttackable(owner) && GeoEngine.getInstance().canSeeTarget(phantom, target);
	}

	/**
	 * @return моб дерётся с кем-то не из нашей пати — чужой, не трогать
	 */
	private static boolean takenByOthers(Monster monster, Player phantom)
	{
		// Моб на слуге или питомце дерётся с их хозяином.
		final WorldObject target = PhantomHunterOutfit.victimOf(monster);
		final Player player = target == null ? null : target.asPlayer();
		return (player != null) && (player != phantom) && !isPartiedWith(player, phantom);
	}

	private static boolean isEnemy(Player phantom, Monster monster)
	{
		return validEnemy(phantom, monster) && GeoEngine.getInstance().canSeeTarget(phantom, monster);
	}

	/** Моб из общего решения пачки: свободного надо видеть, а на помощь идут и за угол. */
	private static boolean worthGoing(Player phantom, Monster monster)
	{
		return validEnemy(phantom, monster) && ((fighting(monster) && (PhantomHunterOutfit.victimOf(monster) != null)) || GeoEngine.getInstance().canSeeTarget(phantom, monster));
	}

	/** Моб сейчас дерётся: {@code getTarget()} он помнит и после боя. */
	static boolean fighting(Monster monster)
	{
		return monster.isInCombat() || (monster.getAI().getIntention() == Intention.ATTACK);
	}

	private static boolean validEnemy(Player phantom, Monster monster)
	{
		return !monster.isAlikeDead() && !monster.isFakePlayer() && monster.isAutoAttackable(phantom) && !monster.isInsideZone(ZoneId.PEACE);
	}

	/**
	 * Моб бьёт нас: самого фантома — всегда, владельца и пати — кроме режима «стой». Кого бьёт — из ИИ моба ({@link PhantomHunterOutfit#victimOf}, патч 0034).
	 */
	private static boolean attacksUs(Monster monster, Companion companion, Player phantom, Player owner)
	{
		if (!monster.isInCombat() && (monster.getAI().getIntention() != Intention.ATTACK))
		{
			return false;
		}

		final WorldObject target = PhantomHunterOutfit.victimOf(monster);
		final Player victim = target == null ? null : target.asPlayer();
		if (victim == phantom)
		{
			return true;
		}

		if ((companion.mode == Mode.STAY) || (victim == null))
		{
			return false;
		}

		return (victim == owner) || isPartiedWith(victim, phantom);
	}

	private static void attack(Player phantom, Creature enemy)
	{
		attack(phantom, enemy, false);
	}

	private static void attack(Player phantom, Creature enemy, boolean professionAssist)
	{
		if (phantom.isSitting())
		{
			phantom.standUp();
			return;
		}
		if (PhantomClassCards.busy(phantom, System.currentTimeMillis()))
		{
			return;
		}
		PhantomAreaSkills.against(phantom, enemy);

		// Маг и вплотную кастует, цель — тот, кто его бьёт. Оружием отмахивается только без маны (до 2026-11-01, патч 0028, — и под ударами: в пати это выглядело как «бьёт рукой вместо скиллов»).
		Creature target = enemy;
		final boolean caster = PhantomHunterOutfit.isCaster(phantom);
		// Против игрока от моба не отвлекается: иначе маг бросал цель в PvP ради любого, кто его ткнул.
		final Monster attacker = !professionAssist && caster && !(PhantomHuntersConfig.HUNTER_COMBAT_FIXES && enemy.isPlayable()) ? PhantomHunterOutfit.meleeAttacker(phantom) : null;
		final boolean melee = caster && PhantomHunterOutfit.outOfMana(phantom);
		if ((attacker != null) && (!org.l2jmobius.gameserver.managers.world.X10World.inPveEvent(phantom)
			|| org.l2jmobius.gameserver.managers.world.X10World.pveEnemy(phantom, attacker)))
		{
			target = attacker;
		}

		if (phantom.getTarget() != target)
		{
			phantom.setTarget(target);
		}
		// При закрытой видимости штатная атака отменяет намерение. Нужен обычный путь к цели.
		if ((professionAssist || (PhantomPartyHunt.enabled() && target.isMonster() && !caster)) && !GeoEngine.getInstance().canSeeTarget(phantom, target))
		{
			if (!phantom.isMoving())
			{
				phantom.setRunning();
				phantom.getAI().setIntentionMoveTo(target);
			}
			return;
		}

		if (caster && !melee)
		{
			keepPace(phantom, target);
		}

		// Кинжал заходит за спину: раньше ударов, иначе готовый Mortal Blow остановил бы его на полпути, спереди.
		if (!caster && PhantomFlank.goes(phantom, target, System.currentTimeMillis()))
		{
			return;
		}

		// Охотник бьёт своими скиллами, как на споте: AutoUse без AutoPlay атакующие скиллы не кастует, поэтому — отсюда.
		if (!melee && castSkill(phantom, target))
		{
			return;
		}

		// Маг оружием не машет, пока может кастовать: цель держит, ждёт отката.
		if (caster && !melee)
		{
			if (phantom.getAI().getIntention() == Intention.ATTACK)
			{
				phantom.abortAttack();
				phantom.getAI().setIntentionActive();
			}
			// Цель за геодатой: скиллы не берутся (Cannot see target), а сам к цели он не пойдёт. Vedma простояла так две минуты боя с РБ, пока босс не пришёл к ней сам.
			// То же, если цель дальше всех его скиллов.
			if (!phantom.isMoving() && (!GeoEngine.getInstance().canSeeTarget(phantom, target) || beyondSkills(phantom, target)))
			{
				phantom.setRunning();
				phantom.getAI().setIntentionMoveTo(target);
			}
			return;
		}

		// Намерение ATTACK ведёт к цели по прямой, без поиска пути: упёрся в препятствие и стоит, повтор намерения не поможет. Обходим обычным ходом.
		// Bastion простоял так весь бой с Lilim Knight Commander на дистанции 779.
		if (target.isMonster() && !inReach(phantom, target, phantom.getPhysicalAttackRange() + REACH_SLACK))
		{
			final Intention intention = phantom.getAI().getIntention();
			if (phantom.isMoving() && (intention == Intention.MOVE_TO))
			{
				return;
			}
			if (!phantom.isMoving() && (intention == Intention.ATTACK) && !phantom.isAttackingNow())
			{
				phantom.setRunning();
				phantom.getAI().setIntentionMoveTo(target);
				return;
			}
		}

		// Повтор намерения раз в тик оживляет застрявшую атаку (так же делает AutoPlay Mobius).
		if ((phantom.getAI().getIntention() != Intention.ATTACK) || (!phantom.isAttackingNow() && !phantom.isMoving()))
		{
			phantom.setRunning();
			phantom.getAI().setIntentionAttack(target);
		}
	}

	/**
	 * «Паровозик»: охотник ведёт кач сам, своими целями (патч 0031: родной AutoPlay в пати брал только мобов, до которых путь по прямой, —
	 * на холмах и в толчее охотников не находил никого и стоял). Бьёт и добивает свободных мобов в {@link #LEAD_RADIUS} вокруг себя, защищается, подбирает;
	 * мобов рядом нет — ведёт к ближайшему споту по силам и бьёт всех по дороге. Бой — тот же {@link #attack}: скиллы, маг без маны отмахивается оружием.
	 * Владелец догоняет с задержкой Follow — пороги с запасом и с гистерезисом (патч 0030), иначе охотник метался бы туда-сюда:
	 * отстал дальше {@link #LEAD_WAIT} — ждёт (новых мобов не берёт, того, кто бьёт его, добивает) до {@link #LEAD_RESUME};
	 * дальше {@link #LEAD_RETURN} — идёт к нему; дальше {@link #LEAD_TELEPORT} — телепорт к нему (в {@link #think}).
	 */
	private static void lead(Companion companion, Player phantom, Player owner)
	{
		if (phantom.isAutoPlaying())
		{
			AutoPlayTaskManager.getInstance().stopAutoPlay(phantom);
		}
		if (phantom.isCastingNow())
		{
			return;
		}
		// Сидел в паузе, она кончилась или пора идти: сидя он с места не сдвинется.
		final long now = System.currentTimeMillis();
		final boolean rests = PhantomPartyMind.sits(phantom, owner, LEAD_RESUME, now);
		if (phantom.isSitting() && !rests)
		{
			phantom.standUp();
			return;
		}

		final double distance = phantom.calculateDistance2D(owner);
		if (companion.leadWaiting ? (distance > LEAD_RESUME) : (distance > LEAD_WAIT))
		{
			companion.leadWaiting = true;
			final Monster attacker = attackerOf(companion, phantom, owner);
			if (attacker != null)
			{
				attack(phantom, attacker);
				return;
			}
			if ((distance > LEAD_RETURN) && !phantom.isAttackingNow() && !phantom.isMoving())
			{
				phantom.setRunning();
				final Location at = new Location(owner.getX(), owner.getY(), owner.getZ());
				if (!PhantomHunterManager.runRoute(phantom, at))
				{
					PhantomHunterManager.runTo(phantom, at);
				}
			}
			return;
		}
		companion.leadWaiting = false;
		// Отстал не хозяин, а кто-то из своих: добить тех, кто бьёт пати, и подождать.
		if (PhantomPartyMind.waitsForPack(phantom, owner, now))
		{
			final Monster attacker = attackerOf(companion, phantom, owner);
			if (attacker != null)
			{
				attack(phantom, attacker);
			}
			else if (phantom.getAI().getIntention() == Intention.ATTACK)
			{
				calmDown(phantom);
			}
			return;
		}

		final Creature enemy = leadEnemy(companion, phantom, owner);
		if (enemy != null)
		{
			attack(phantom, enemy);
			return;
		}
		if (phantom.getAI().getIntention() == Intention.ATTACK)
		{
			calmDown(phantom);
		}
		if (pickUp(phantom))
		{
			return;
		}
		// Новых не берёт — и вперёд не уходит.
		if (PhantomPartyMind.holds(owner, now))
		{
			if (rests && !phantom.isSitting())
			{
				phantom.sitDown();
			}
			return;
		}

		// Мобов рядом нет — к ближайшему споту по силам: там они есть, по дороге — бьёт встречных.
		final HuntSpot spot = nearestLeadSpot(phantom, owner);
		if ((spot != null) && (phantom.calculateDistance2D(spot.entry) > (spot.radius / 2)) && !phantom.isMoving())
		{
			// К споту — по маршруту (раздел 4.30): игрок идёт следом, застрять у скалы на виду у него хуже, чем у охотника в одиночку.
			phantom.setRunning();
			if (!PhantomHunterManager.runRoute(phantom, spot.entry))
			{
				PhantomHunterManager.runTo(phantom, spot.entry);
			}
		}
	}

	/**
	 * Кого бить в «паровозике»: свою цель (жива, не чужая, не дальше {@link #LEAD_TARGET_RANGE} от владельца), того, кто бьёт нас или пати,
	 * иначе ближайшего свободного моба в {@link #LEAD_RADIUS} вокруг себя: не РБ, не сильнее охотника больше чем на {@link #LEAD_LEVEL_UP}, не далеко от владельца.
	 */
	private static Creature leadEnemy(Companion companion, Player phantom, Player owner)
	{
		// Свой обидчик — раньше своей цели, как и в chooseEnemy.
		final Monster own = selfAttacker(phantom);
		if (own != null)
		{
			return own;
		}

		// Моба ведущему выбирает та же голова, что и пачке (раздел 4.230): за товарища вступится, на чемпиона один не полезет.
		if (PhantomPartyHunt.enabled())
		{
			final Monster shared = PhantomPartyHunt.target(phantom, owner, System.currentTimeMillis());
			return (shared != null) && worthGoing(phantom, shared) ? shared : attackerOf(companion, phantom, owner);
		}

		final WorldObject current = phantom.getTarget();
		if ((current instanceof Monster) && isEnemy(phantom, (Monster) current) && !takenByOthers((Monster) current, phantom) && (owner.calculateDistance2D(current) <= LEAD_TARGET_RANGE))
		{
			return (Monster) current;
		}

		final Monster attacker = attackerOf(companion, phantom, owner);
		if (attacker != null)
		{
			return attacker;
		}

		if (PhantomPartyMind.holds(owner, System.currentTimeMillis()))
		{
			return null;
		}

		Monster nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, LEAD_RADIUS))
		{
			if (!isEnemy(phantom, monster) || monster.isRaid() || (monster.getLevel() > (phantom.getLevel() + LEAD_LEVEL_UP)) || takenByOthers(monster, phantom) || (owner.calculateDistance2D(monster) > LEAD_TARGET_RANGE))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(monster);
			if (distance < nearestDistance)
			{
				nearest = monster;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Моб, который бьёт самого напарника, в {@code PhantomDefendRange}. Кого бьёт моб — из его ИИ ({@link #hitsMe}): в драке {@code getTarget()} моба врёт.
	 * Своя цель, если бьёт его, — первой: двое на одном не перекидывают его с моба на моба на каждом тике.
	 * @return обидчик или {@code null}
	 */
	private static Monster selfAttacker(Player phantom)
	{
		final WorldObject current = phantom.getTarget();
		if ((current instanceof Monster) && hitsMe((Monster) current, phantom))
		{
			return (Monster) current;
		}

		Monster nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, PhantomPartyConfig.PHANTOM_DEFEND_RANGE))
		{
			if (!hitsMe(monster, phantom))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(monster);
			if (distance < nearestDistance)
			{
				nearest = monster;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Только намерение ATTACK и цель атаки из ИИ: запасной {@code getTarget()} у {@link PhantomHunterOutfit#victimOf} после драки остаётся старым,
	 * и моб, ушедший домой, считался бы обидчиком.
	 * @return моб бьёт самого напарника, и его можно бить ({@link #isEnemy})
	 */
	private static boolean hitsMe(Monster monster, Player phantom)
	{
		return (monster.getAI().getIntention() == Intention.ATTACK) && (PhantomCompat.attackTarget(monster) == phantom) && isEnemy(phantom, monster);
	}

	/**
	 * @return ближайший моб, который бьёт охотника или пати ({@link #attacksUs}), в {@code PhantomDefendRange}, или {@code null}
	 */
	private static Monster attackerOf(Companion companion, Player phantom, Player owner)
	{
		Monster nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Monster monster : World.getVisibleObjectsInRange(phantom, Monster.class, PhantomPartyConfig.PHANTOM_DEFEND_RANGE))
		{
			if (!isEnemy(phantom, monster) || !attacksUs(monster, companion, phantom, owner))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(monster);
			if (distance < nearestDistance)
			{
				nearest = monster;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Ближайший спот по силам охотника: не перерос (как в {@code PhantomHunterManager}: уровень не выше max + 3), мобы не сильнее {@link #LEAD_LEVEL_UP} уровней.
	 */
	private static HuntSpot nearestLeadSpot(Player phantom, Player owner)
	{
		final HuntSpot safe = nearestLeadSpot(phantom, owner, true);
		return safe != null ? safe : nearestLeadSpot(phantom, owner, false);
	}

	/** @param fitting только те, что по силам пачке ({@link PhantomPacks#avoid}), и не через полмира. Место, где хозяин уже стоит, — его выбор: с него не уводим */
	private static HuntSpot nearestLeadSpot(Player phantom, Player owner, boolean fitting)
	{
		final int level = phantom.getLevel();
		HuntSpot nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (HuntSpot spot : HuntSpotData.getInstance().getSpots())
		{
			if ((level > (spot.max + 3)) || (spot.level > (level + LEAD_LEVEL_UP)))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(spot.entry);
			if ((distance < nearestDistance) && (!fitting || (owner.calculateDistance2D(spot.entry) <= spot.radius) || ((distance <= LEAD_SPOT_RANGE) && !PhantomPacks.avoid(phantom, spot))))
			{
				nearest = spot;
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	/**
	 * Атакующий скилл охотника из его AutoUse (сильные первыми), если он готов сейчас: хватает MP, не на откате, условия выполнены, цель в дальности.
	 * Дальнюю цель каст не берёт: AI игрока подвёл бы к ней только задачей следования, и при её смерти охотник стоял бы с намерением CAST весь бой (раздел 4.98).
	 * К цели подводит {@link #attack}. У напарников из .buddy таких скиллов нет — они бьют оружием, как раньше.
	 * @return начал каст
	 */
	private static boolean castSkill(Player phantom, Creature enemy)
	{
		// Певец, танцор и орк-баффер берегут ману на песни и бафы: мало — бьют только оружием.
		if (PersonalRoles.savesMana(phantom))
		{
			return false;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(phantom.getName());
		final boolean profession = (template != null) && (template.getProfession() != null);
		if (profession && !GeoEngine.getInstance().canSeeTarget(phantom, enemy))
		{
			return false;
		}
		// Карточка класса — про мобов: против игрока выбирает из всей очереди.
		for (Integer skillId : PhantomStyle.attacks(phantom, enemy.isPlayable() ? PhantomClassCards.full(phantom) : phantom.getAutoUseSettings().getAutoSkills()))
		{
			final Skill skill = phantom.getKnownSkill(PhantomCompat.professionSkillId(phantom, skillId));
			if ((skill == null) || (profession ? !PhantomCompat.professionAttackReady(phantom, skill, enemy) :
				(phantom.isSkillDisabled(skill) || (phantom.getCurrentMp() < (skill.getMpInitialConsume() + skill.getMpConsume())) || !inCastRange(phantom, skill, enemy) || !PhantomClassCards.may(phantom, skill, enemy) || !skill.checkCondition(phantom, enemy, false))))
			{
				continue;
			}

			phantom.setRunning();
			if (profession && (phantom.getTarget() != enemy))
			{
				phantom.setTarget(enemy);
			}
			if (PhantomCompat.useMagic(phantom, skill, !profession, profession))
			{
				// Удар вокруг себя идёт с места: каст либо уже начался, либо его отменил слушатель. Сервер тогда ставит намерение IDLE (у игрока setIntentionActive ставит его) без отката, а useMagic всё равно отвечает «да».
				// Сверяют такой удар по первому мобу круга, а не по выбранной цели, и напарник жал его впустую каждый такт (раздел 4.98). Теперь — следующий удар или оружие.
				if ((skill.getCastRange() <= 0) && !phantom.isCastingNow() && !phantom.isSkillDisabled(skill) && (phantom.getAI().getIntention() == Intention.IDLE))
				{
					continue;
				}
				if (profession)
				{
					ProfessionDebuffs.started(phantom, skill, enemy, System.currentTimeMillis());
				}
				return true;
			}
		}
		return false;
	}

	/**
	 * @return цель в пределах range с поправкой на радиусы обоих, как считает CreatureAI.maybeMoveToPawn
	 */
	static boolean inReach(Player phantom, Creature target, int range)
	{
		return phantom.isInsideRadius2D(target, range + phantom.getTemplate().getCollisionRadius() + target.getTemplate().getCollisionRadius());
	}

	/**
	 * Отрицательная дальность у скиллов вокруг себя (Blazing Circle, Aura Flash): к цели ради них не подходят (как и в CreatureAI.maybeMoveToPawn), и бьют они, только
	 * когда цель в радиусе удара — так Mobius собирает их цели (обработчик Aura, {@code getAffectRange}). До 2026-11-04 такой скилл считался достающим любую цель:
	 * маг в пати с игроком крутил массуху в пустоту за 800 от моба, а к цели дальше остальных скиллов не шёл ({@link #beyondSkills} отвечал «достаёт»).
	 * @return скилл достаёт цель с места
	 */
	static boolean inCastRange(Player phantom, Skill skill, Creature target)
	{
		final int range = phantom.getMagicalAttackRange(skill);
		if (range < 0)
		{
			return phantom.isInsideRadius3D(target, skill.getAffectRange());
		}
		return inReach(phantom, target, range);
	}

	/**
	 * @return у охотника есть скиллы автобоя, и ни один из них не достаёт цель с места
	 */
	private static boolean beyondSkills(Player phantom, Creature target)
	{
		boolean any = false;
		for (Integer skillId : phantom.getAutoUseSettings().getAutoSkills())
		{
			final Skill skill = phantom.getKnownSkill(skillId);
			if (skill != null)
			{
				if (inCastRange(phantom, skill, target))
				{
					return false;
				}
				any = true;
			}
		}
		return any;
	}

	/**
	 * Вещь на земле в {@link #PICKUP_RANGE}: далеко — подбежать, рядом — подобрать. Подобранное делится по правилам лута пати, как у живого игрока.
	 * Чужой защищённый дроп (не наш и не нашей пати) не трогает: иначе стоял бы над ним, пока не снимется защита.
	 * @return занят подбором
	 */
	private static boolean pickUp(Player phantom)
	{
		if (phantom.isCastingNow() || phantom.isAttackingNow() || !phantom.isInventoryUnder90(false))
		{
			return false;
		}

		Item nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		for (Item item : World.getVisibleObjectsInRange(phantom, Item.class, PICKUP_RANGE))
		{
			if (!item.isSpawned() || PhantomCompat.ignoredAutoPickItems().contains(item.getId()) || !item.getDropProtection().tryPickUp(phantom) || !PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), phantom.getX(), phantom.getY(), phantom.getZ(), item.getX(), item.getY(), item.getZ(), phantom.getInstanceId()))
			{
				continue;
			}

			final double distance = phantom.calculateDistance2D(item);
			if (distance < nearestDistance)
			{
				nearest = item;
				nearestDistance = distance;
			}
		}
		if (nearest == null)
		{
			return false;
		}

		if (nearestDistance > 70)
		{
			if (!phantom.isMoving())
			{
				phantom.setRunning();
				phantom.getAI().setIntentionMoveTo(nearest);
			}
			return true;
		}

		phantom.doPickupItem(nearest);
		return true;
	}

	static void calmDown(Player phantom)
	{
		phantom.abortAttack();
		phantom.setTarget(null);
		phantom.getAI().setIntentionActive();
	}

	private static void follow(Companion companion, Player phantom, Player owner, int slotIndex, boolean profession, boolean catchUpByTeleport)
	{
		// Сидя не ходят: сначала встать (иначе счётчик «застрял» телепортировал бы его каждые 4 секунды).
		if (phantom.isSitting())
		{
			phantom.standUp();
			return;
		}

		final boolean swimming = profession && PhantomCompat.professionSwims(phantom);
		final Location groundSlot = slot(owner, slotIndex);
		if (profession && !swimming && !PhantomCompat.professionSwims(owner))
		{
			final GeoEngine geo = GeoEngine.getInstance();
			if (!PhantomPath.hasFloor(geo, owner.getX(), owner.getY(), owner.getZ()))
			{
				// Под лидером нет пола геодаты: идти туда, где он был последний раз, а оттуда — прямо к нему, как обычный напарник. Телепорт — только на пол.
				if ((companion.leaderFloor != null) && (phantom.calculateDistance2D(companion.leaderFloor) <= SETTLED_RANGE))
				{
					companion.leaderFloor = null;
				}
				final Location floored = companion.leaderFloor;
				moveToPosition(companion, phantom, floored != null ? floored : groundSlot, false, SETTLED_RANGE, catchUpByTeleport && (floored != null));
				return;
			}
			final int floor = geo.getHeight(owner.getX(), owner.getY(), owner.getZ());
			final boolean validHeight = Math.abs(floor - owner.getZ()) <= 150;
			companion.leaderFloor = validHeight ? new Location(owner.getX(), owner.getY(), floor, owner.getHeading()) : null;
			// На обрыве клиент иногда сообщает высоту далеко от геодаты. Идём по доступному слою без телепорта к такой высоте.
			final Location position = validHeight && (Math.abs(groundSlot.getZ() - floor) <= 150) ? groundSlot : new Location(owner.getX(), owner.getY(), floor, owner.getHeading());
			moveToPosition(companion, phantom, position, true, SETTLED_RANGE, catchUpByTeleport && validHeight);
			return;
		}
		final Location slot = swimming && PhantomCompat.professionSwims(owner) ? PhantomCompat.professionSwimmingSlot(phantom, owner, groundSlot) : groundSlot;
		moveToPosition(companion, phantom, slot, swimming, SETTLED_RANGE, catchUpByTeleport);
	}

	/** Если цель скрыта от напарника рельефом, вернуться туда, откуда лидер видит цель. */
	private static boolean rejoinForCombat(Companion companion, Player phantom, Player leader, Creature enemy, boolean catchUpByTeleport)
	{
		final GeoEngine geo = GeoEngine.getInstance();
		if (geo.canSeeTarget(phantom, enemy) || !geo.canSeeTarget(leader, enemy))
		{
			return false;
		}
		final boolean swimming = PhantomCompat.professionSwims(leader);
		if (!swimming && !PhantomPath.hasFloor(geo, leader.getX(), leader.getY(), leader.getZ()))
		{
			return false;
		}
		final int z = swimming ? leader.getZ() : geo.getHeight(leader.getX(), leader.getY(), leader.getZ());
		final Location position = new Location(leader.getX(), leader.getY(), z, leader.getHeading());
		if (Math.hypot(phantom.calculateDistance2D(position), phantom.getZ() - z) <= 16)
		{
			return false;
		}
		if (phantom.isSitting())
		{
			phantom.standUp();
			return true;
		}
		PACES.remove(phantom.getObjectId());
		// При несовпадении высоты клиента с полом геодаты допускается движение, но не телепорт на другой слой.
		moveToPosition(companion, phantom, position, true, 16, catchUpByTeleport && !swimming && (Math.abs(z - leader.getZ()) <= 150));
		return true;
	}

	private static void moveToPosition(Companion companion, Player phantom, Location slot, boolean vertical, int settledRange, boolean catchUpByTeleport)
	{
		final double distance = phantom.calculateDistance2D(slot);
		if ((vertical ? Math.hypot(distance, phantom.getZ() - slot.getZ()) : distance) <= settledRange)
		{
			companion.stuckTicks = 0;
			companion.lastDestination = null;
		}
		else
		{
			final int movement = Math.abs(phantom.getX() - companion.lastX) + Math.abs(phantom.getY() - companion.lastY);
			final boolean barelyMoved = (movement + (vertical ? Math.abs(phantom.getZ() - companion.lastZ) : 0)) < 20;
			companion.stuckTicks = barelyMoved ? companion.stuckTicks + 1 : 0;
			if (companion.stuckTicks >= STUCK_TICKS)
			{
				if (catchUpByTeleport)
				{
					teleport(companion, phantom, slot);
					return;
				}
				companion.stuckTicks = 0;
				companion.lastDestination = null;
			}

			final Location previous = companion.lastDestination;
			final double horizontalChange = previous == null ? 0 : Math.hypot(previous.getX() - slot.getX(), previous.getY() - slot.getY());
			final double destinationChange = vertical && (previous != null) ? Math.hypot(horizontalChange, previous.getZ() - slot.getZ()) : horizontalChange;
			if (!phantom.isMoving() || (previous == null) || (destinationChange > REPATH_DELTA))
			{
				phantom.setRunning();
				phantom.getAI().setIntentionMoveTo(slot);
				companion.lastDestination = slot;
			}
		}
		companion.lastX = phantom.getX();
		companion.lastY = phantom.getY();
		companion.lastZ = phantom.getZ();
	}

	/** @return слушается ли он этого человека сейчас: по этому мозги решают, приказ это или болтовня */
	boolean obeys(Player speaker, PhantomTemplate template)
	{
		final Player phantom = template.getProfession() != null ? null : PhantomManager.getInstance().getPhantom(template);
		final Player boss = phantom == null ? null : commanderOf(phantom);
		return boss == null ? isOwner(speaker, template) : boss == speaker;
	}

	/** Тактический приказ не от того: командует другой живой, ему и скажи. */
	boolean obeysAnother(Player speaker, PhantomTemplate template, Order order)
	{
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		final Player boss = phantom == null ? null : commanderOf(phantom);
		return (order != Order.LEAVE) && (boss != null) && (boss != speaker) && living(boss) && isPartiedWith(speaker, phantom) && boss.getParty().isLeader(boss) && !mayOrder(speaker, template, order);
	}

	/** Сам выбирает мобов вокруг того, кто командует: режим «кач тут» или «веди», дерётся, никуда не послан. Пешка, которая ведёт свою пачку, выбирает и себе. */
	boolean hunts(Player phantom, Player boss)
	{
		if (phantom == boss)
		{
			return !living(phantom) && phantom.isAutoPlaying();
		}
		final Companion companion = _companions.get(key(phantom.getName()));
		return (companion != null) && ((companion.mode == Mode.HUNT) || (companion.mode == Mode.LEAD)) && (commanderOf(phantom) == boss) && (PhantomErrands.activity(phantom) == null);
	}

	/** «Веди»: впереди он. */
	boolean leads(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		return (companion != null) && (companion.mode == Mode.LEAD);
	}

	/** Моб, которого пачка может взять: жив, доступен, не занят чужими и не выше уровня. */
	static boolean freeFor(Player boss, Monster monster, int maxLevel)
	{
		if (monster.isRaid() || (monster.getLevel() > maxLevel) || !validEnemy(boss, monster) || takenByOthers(monster, boss))
		{
			return false;
		}
		// Кого уже бьём, тот наш и за углом.
		return worthGoing(boss, monster);
	}

	/** @return чей это напарник (objectId); 0 — ничей */
	int ownerId(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		return companion == null ? 0 : companion.ownerId;
	}

	/** Ближе этого друзья вместе, и напарники дойдут до патилидера пешком; дальше {@link #APART} — разошлись. Между ними — как было: иначе на границе пачка прыгала бы от одного к другому. */
	private static final int TOGETHER = 1500;
	private static final int APART = 3000;
	/** Лекарь и баффер достают на 900: чужой лекарь дальше уже не поможет, и свой остаётся с хозяином. */
	private static final int CARE_TOGETHER = 600;
	private static final int CARE_APART = PhantomSupport.SUPPORT_RANGE;
	/** Этаж башни над головой — не «рядом». */
	private static final int FLOOR = 700;

	/** @param was уже под патилидером; @param cares лекарь или баффер */
	static boolean together(boolean was, double distance, int height, boolean cares)
	{
		return (height <= FLOOR) && (distance <= (was ? (cares ? CARE_APART : APART) : (cares ? CARE_TOGETHER : TOGETHER)));
	}

	/**
	 * Кто командует напарником (слово автора 2026-12-24): живых в пати двое и больше — патилидер, и чужими личными напарниками тоже. Живой один, патилидер лежит или друзья разошлись — хозяин.
	 * Нанятый за адену слушает того, кто платит. Лекарь от тела патилидера не уходит, пока может его поднять.
	 */
	static Player commander(Player phantom, Player owner)
	{
		final Party party = phantom.getParty();
		final Player leader = party == null ? null : party.getLeader();
		final Companion companion = getInstance()._companions.get(key(phantom.getName()));
		if ((companion == null) || (leader == null) || (leader == owner) || (leader == phantom) || !leader.isOnline() || !living(leader) || !living(owner) || !party.containsPlayer(owner) || PhantomServices.hired(phantom))
		{
			return owner;
		}
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(companion.name);
		final boolean cares = (template != null) && PhantomSupport.isSupport(template);
		if (leader.isDead() && !owner.isDead())
		{
			return cares && companion.led && (phantom.calculateDistance2D(leader) <= PhantomSupport.SUPPORT_RANGE) && PhantomSupport.raises(phantom) ? leader : owner;
		}
		companion.led = (leader.getInstanceId() == owner.getInstanceId()) && together(companion.led, leader.calculateDistance2D(owner), Math.abs(leader.getZ() - owner.getZ()), cares);
		return companion.led ? leader : owner;
	}

	/** @return кто командует этим напарником, если хозяин в игре и в одной с ним пати, иначе {@code null} */
	Player commanderOf(Player phantom)
	{
		final Player owner = World.getPlayer(ownerId(phantom));
		return (owner != null) && owner.isOnline() && isPartiedWith(owner, phantom) ? commander(phantom, owner) : null;
	}

	/**
	 * Может ли он отдать этот приказ. Тактика — слово того, кто командует; лечить, поднимать, бафать, лить ману и ставить кубики просит любой живой из пати; отпускает только хозяин.
	 */
	boolean mayOrder(Player speaker, PhantomTemplate template, Order order)
	{
		final Companion companion = _companions.get(key(template.getName()));
		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		if ((companion == null) || (phantom == null))
		{
			return false;
		}
		final boolean own = companion.ownerId == speaker.getObjectId();
		// По профессии (Essence) — прежнее правило: слушает хозяина.
		if ((order == Order.LEAVE) || (template.getProfession() != null) || !isPartiedWith(speaker, phantom))
		{
			return own;
		}
		return switch (order)
		{
			case BUFF, HEAL, RES, MANA, NOMANA, CUBICS -> own || living(speaker);
			default -> commanderOf(phantom) == speaker;
		};
	}

	/** Хозяина выкинуло из игры, напарник ждёт его на месте. */
	boolean abandoned(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		return (companion != null) && (companion.ownerAwaySince != 0);
	}

	/** Идёт следом за этим хозяином: не стоит по приказу, не ведёт сам и никуда не послан. */
	boolean follows(Player phantom, Player owner)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		return (companion != null) && (commanderOf(phantom) == owner) && (companion.mode != Mode.STAY) && (companion.mode != Mode.LEAD) && (PhantomErrands.activity(phantom) == null);
	}

	/** Напарнику велено стоять на месте. */
	boolean stays(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		return (companion != null) && (companion.mode == Mode.STAY);
	}

	private static void hold(Companion companion, Player phantom)
	{
		if (companion.stayAt == null)
		{
			companion.stayAt = new Location(phantom.getX(), phantom.getY(), phantom.getZ());
		}

		// Приказ застал на ходу за кем-то: дальше не бежит.
		final boolean following = phantom.getAI().getIntention() == Intention.FOLLOW;
		if (following || ((phantom.calculateDistance2D(companion.stayAt) > STAY_LEASH) && !phantom.isMoving()))
		{
			phantom.setRunning();
			phantom.getAI().setIntentionMoveTo(companion.stayAt);
		}
	}

	/**
	 * Мёртвый напарник, которого никто не ресает: владелец ушёл далеко (другой инстанс, дальше {@code PhantomDeadRecallRange})
	 * или прошло {@code PhantomDeadRecallSeconds} — встаёт и становится к владельцу, как после отзыва и призыва.
	 * Пока владелец рядом и срок не вышел — лежит и ждёт рес. Владелец мёртв, в бою, в инстансе или на олимпиаде — ждём.
	 */
	private void recallDead(Companion companion, Player phantom, Player owner, boolean profession, long now)
	{
		// Охотник в пати живёт по своим правилам: ждёт реса 120 с, потом уходит из пати в город (PhantomHunterManager.died).
		if (companion.hunter)
		{
			return;
		}
		final boolean away = (owner.getInstanceId() != phantom.getInstanceId()) || ((PhantomPartyConfig.PHANTOM_DEAD_RECALL_RANGE > 0) && (phantom.calculateDistance2D(owner) > PhantomPartyConfig.PHANTOM_DEAD_RECALL_RANGE));
		final boolean expired = (PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS > 0) && ((now - companion.deadSince) > (PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS * 1000L));
		if (!away && !expired)
		{
			return;
		}
		if (owner.isDead() || owner.isInCombat() || owner.isTeleporting() || (owner.getInstanceId() != 0) || owner.isInOlympiadMode())
		{
			return;
		}

		companion.deadSince = 0;
		companion.nextAutoBuff = 0;
		companion.stayAt = null;
		phantom.doRevive();
		phantom.setCurrentHp(phantom.getMaxHp());
		phantom.setCurrentMp(phantom.getMaxMp());
		phantom.setCurrentCp(phantom.getMaxCp());
		if (profession)
		{
			teleportToPartyLeader(companion, phantom, owner, slotIndex(companion));
		}
		else
		{
			teleport(companion, phantom, slot(owner, slotIndex(companion)));
		}
		LOGGER.info(getClass().getSimpleName() + ": " + companion.name + " was not revived (" + (away ? "owner away" : "time out") + "), gets up next to " + owner.getName() + ".");
	}

	/**
	 * Телепорт без клиента: {@code onTeleported()} вызывает правка {@code Creature.teleToLocation} из патча 0007.
	 */
	private static void teleport(Companion companion, Player phantom, Location location)
	{
		prepareTeleport(phantom);
		phantom.teleToLocation(location, false);
		resetFollowPosition(companion, location.getX(), location.getY(), location.getZ());
	}

	private static void prepareTeleport(Player phantom)
	{
		phantom.abortAttack();
		phantom.abortCast();
		phantom.setTarget(null);
	}

	private static void resetFollowPosition(Companion companion, int x, int y, int z)
	{
		companion.stuckTicks = 0;
		companion.lastDestination = null;
		companion.leaderFloor = null;
		companion.lastX = x;
		companion.lastY = y;
		companion.lastZ = z;
	}

	/**
	 * Место напарника: сзади-сбоку от владельца, чётные слева, нечётные справа, по геодате; недоступно — точка владельца.
	 */
	private static Location slot(Player owner, int index)
	{
		final double behind = ((owner.getHeading() * 2 * Math.PI) / 65536) + Math.PI;
		final int side = (index % 2) == 0 ? 1 : -1;
		final double angle = behind + (side * Math.toRadians(35 + ((index / 2) * 30)));
		final int x = owner.getX() + (int) (Math.cos(angle) * SLOT_DISTANCE);
		final int y = owner.getY() + (int) (Math.sin(angle) * SLOT_DISTANCE);
		final int z = GeoEngine.getInstance().getHeight(x, y, owner.getZ());
		if (PhantomPath.hasFloor(GeoEngine.getInstance(), x, y, owner.getZ()) && PhantomCompat.canMoveToTarget(GeoEngine.getInstance(), owner.getX(), owner.getY(), owner.getZ(), x, y, z, owner.getInstanceId()))
		{
			return new Location(x, y, z, owner.getHeading());
		}
		return new Location(owner.getX(), owner.getY(), owner.getZ(), owner.getHeading());
	}

	/** @return objectId того, за кем идёт напарник: у друзей под одним патилидером места в строю общие */
	private static int boss(Companion companion)
	{
		final PhantomTemplate template = PhantomData.getInstance().getTemplate(companion.name);
		final Player phantom = template == null ? null : PhantomManager.getInstance().getPhantom(template);
		final Player owner = World.getPlayer(companion.ownerId);
		return (phantom == null) || (owner == null) || (template.getProfession() != null) ? companion.ownerId : commander(phantom, owner).getObjectId();
	}

	private int slotIndex(Companion companion)
	{
		final int boss = boss(companion);
		int index = 0;
		for (Companion other : _companions.values())
		{
			if ((other != companion) && (boss(other) == boss) && (other.name.compareTo(companion.name) < 0))
			{
				index++;
			}
		}
		return index;
	}

	// ---------- Служебные реплики-заготовки (кидай пати, ушёл); болтовня и события — PhantomChat ----------

	static void whisper(Player phantom, Player owner, String text)
	{
		if (PhantomChat.ignores(owner, phantom))
		{
			return;
		}
		final String line = PhantomSpeech.line(text);
		owner.sendPacket(new CreatureSay(phantom, ChatType.WHISPER, phantom.getName(), line));
		PhantomSaid.said(phantom, owner, line);
	}

	/**
	 * Бой с целью, как у напарника ({@link #attack}: скиллы, маг отмахивается под ударами) — для лидера рейда охотников ({@link PhantomRaid}).
	 */
	static void fight(Player phantom, Creature enemy)
	{
		if (org.l2jmobius.gameserver.managers.world.X10World.inPveEvent(phantom)
			&& !org.l2jmobius.gameserver.managers.world.X10World.pveEnemy(phantom, enemy)) { return; }
		if (!PhantomLowHpCombat.controlledCompanion(phantom) || !PhantomSupport.lowHpCombatBuff(phantom, enemy, System.currentTimeMillis()))
		{
			attack(phantom, enemy);
		}
	}

	/**
	 * Подобрать лежащее рядом, как охотник-напарник ({@link #pickUp}) — лидер рейда после боя.
	 * @return пошёл подбирать
	 */
	static boolean pickUpNear(Player phantom)
	{
		return pickUp(phantom);
	}

	static void partySay(Player phantom, String line)
	{
		partySayAsIs(phantom, PhantomSpeech.line(line));
	}

	/** Реплика в чат пати как есть; заготовку на язык мира переводит {@link #partySay}. */
	static void partySayAsIs(Player phantom, String text)
	{
		if (phantom.isInParty())
		{
			phantom.getParty().broadcastCreatureSay(new CreatureSay(phantom, ChatType.PARTY, phantom.getName(), text), phantom);
		}
	}

	/** Был в городе со всей пачкой (раздел 4.242), закупился и продал сам: пока он ещё там, второй раз это не делает. */
	void townDone(PhantomTemplate template, long now)
	{
		final Companion companion = _companions.get(key(template.getName()));
		if (companion != null)
		{
			companion.inTown = true;
			companion.choresDue = false;
			companion.lastChores = now;
		}
	}

	private static String key(String name)
	{
		return name.toLowerCase();
	}

	// ---------- Самопроверка ----------

	/**
	 * Самопроверка {@code HuntersSelfTest = BUDDIES} (docs/PHANTOMS.md, раздел 4.93, только на копии базы): живых играют трое охотников. Роль берёт свободного, лимит отказывает и не мешает позвать своего заново,
	 * занятого в чужой пати не позвать и не отпустить, на свободных кончается понятным отказом, окно не длиннее {@value #WINDOW_LIMIT} знаков. Автобафф (раздел 4.94) — {@link #autoBuffTest}. Напарники уходят из мира, лимит и автобафф возвращаются.
	 * @param online охотники в мире
	 */
	void selfTest(List<Player> online)
	{
		ThreadPool.execute(() -> runSelfTest(online));
	}

	private void runSelfTest(List<Player> online)
	{
		final String tag = "SelfTest BUDDIES: ";
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		final boolean wasAutoBuff = PhantomPartyConfig.PHANTOM_COMPANION_AUTO_BUFF;
		final List<PhantomTemplate> all = PhantomData.getInstance().getCompanions();
		// Личные помощники настоящих игроков охотнику не достанутся: в счёт идут только свободные.
		final List<PhantomTemplate> open = online.isEmpty() ? List.of() : all.stream().filter(template -> (template.getProfession() == null) && (PersonalCompanionClans.access(online.get(0), template) == null)).toList();
		final long healers = open.stream().filter(template -> template.getRole() == PhantomTemplate.Role.HEALER).count();
		final long buffers = open.stream().filter(template -> template.getRole() == PhantomTemplate.Role.BUFFER).count();
		final List<Player> free = new ArrayList<>();
		for (Player player : online)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if ((template != null) && !template.isReaper() && !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInOlympiadMode())
			{
				free.add(player);
			}
		}
		if ((healers < 3) || (buffers < 3) || (free.size() < 3))
		{
			LOGGER.info(tag + "needs at least three healers, three buffers and three free hunters, has " + healers + ", " + buffers + ", " + free.size() + ".");
			return;
		}

		final Player first = free.get(0);
		final Player second = free.get(1);
		final Player third = free.get(2);
		final List<String> failed = new ArrayList<>();
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 2;

			// Роль берёт свободного: второй хилер — другой.
			final String healerA = PhantomUi.handle(first, "summon", "healer");
			final String healerB = PhantomUi.handle(first, "summon", "healer");
			final List<String> firstOwns = ownedBy(first);
			if ((healerA != null) || (healerB != null) || (firstOwns.size() != 2))
			{
				failed.add("два хилера одному: " + healerA + ", " + healerB + ", с ним " + firstOwns);
			}

			// Лимит: третьего нельзя, своего позвать заново можно.
			final String refused = PhantomUi.handle(first, "summon", "buffer");
			if ((refused == null) || !refused.startsWith(tr("Больше напарников нельзя: с тобой уже ")) || (ownedBy(first).size() != 2))
			{
				failed.add("лимит: " + refused + ", с ним " + ownedBy(first));
			}
			final String mineName = firstOwns.get(0);
			final String again = PhantomUi.handle(first, "summon", mineName);
			if ((again != null) || (ownedBy(first).size() != 2))
			{
				failed.add("своего заново: " + again + ", с ним " + ownedBy(first));
			}

			// Остальные хилеры — другому, третьему игроку хилеров уже нет.
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			String last = null;
			for (long left = healers - 2; (left > 0) && (last == null); left--)
			{
				last = PhantomUi.handle(second, "summon", "healer");
			}
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 2;
			final List<String> secondOwns = ownedBy(second);
			if ((last != null) || (secondOwns.size() != (healers - 2)) || secondOwns.stream().anyMatch(firstOwns::contains))
			{
				failed.add("третий хилер: " + last + ", у второго " + secondOwns + ", у первого " + firstOwns);
			}
			final String none = PhantomUi.handle(third, "summon", "healer");
			if (!tr("Свободных напарников такой роли нет: все заняты. Кто с кем — в .buddy").equals(none) || !ownedBy(third).isEmpty())
			{
				failed.add("хилеры кончились: " + none + ", у третьего " + ownedBy(third));
			}

			// Занятого по имени не позвать и не отпустить.
			final PhantomTemplate taken = PhantomData.getInstance().getTemplate(mineName);
			final String stolen = PhantomUi.handle(third, "summon", mineName);
			final String released = PhantomUi.handle(third, "dismiss", mineName);
			if ((stolen == null) || (released == null) || !isOwner(first, taken))
			{
				failed.add("занятый " + mineName + ": зовут — " + stolen + ", отпускают — " + released);
			}

			// Свободный баффер — третьему, и окно показывает, кто с кем.
			final String buffer = PhantomUi.handle(third, "summon", "buffer");
			final String window = PhantomUi.render(third, "bypass voice .buddy");
			if ((buffer != null) || (ownedBy(third).size() != 1) || !window.contains(tr("ходит с ") + first.getName()) || !window.contains(tr("свободен")) || !window.contains(tr("Напарников с тобой: ") + 1 + tr(" из ") + 2))
			{
				failed.add("баффер и окно третьего: " + buffer + ", с ним " + ownedBy(third) + ", окно " + window.length());
			}

			// Без лимита — сколько угодно, окно не длиннее предела: блок с приказами только у двух своих.
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			final String more = PhantomUi.handle(first, "summon", "buffer");
			final String most = PhantomUi.handle(first, "summon", "buffer");
			if ((more != null) || (most != null) || (ownedBy(first).size() != 4))
			{
				failed.add("без лимита: " + more + ", " + most + ", с ним " + ownedBy(first));
			}
			for (Player player : new Player[] { first, second, third })
			{
				final int length = PhantomUi.render(player, "bypass voice .buddy").length();
				LOGGER.info(tag + player.getName() + " has " + ownedBy(player) + ", window " + length + " chars.");
				// Где есть личная пачка (High Five), предел длиннее, а окно больше: свои кнопки пачки и боя.
				if (length > (PersonalBattleCatalog.available() ? PACK_WINDOW_LIMIT : WINDOW_LIMIT))
				{
					failed.add("окно " + player.getName() + ": " + length + " знаков");
				}
			}

			// Отпустить по роли — своего, чужой той же роли остаётся.
			final String dismissed = PhantomUi.handle(first, "dismiss", "healer");
			if ((dismissed != null) || (ownedBy(first).size() != 3) || (ownedBy(second).size() != (healers - 2)))
			{
				failed.add("отпустить по роли: " + dismissed + ", у первого " + ownedBy(first) + ", у второго " + ownedBy(second));
			}

			// Автобафф: у первого остались хилер и два баффера. Выключен в настройках — проверять нечего.
			if (PhantomPartyConfig.PHANTOM_COMPANION_AUTO_BUFF && PhantomSupport.townBuffer())
			{
				autoBuffTest(first, PhantomTemplate.Role.HEALER, failed);
				final Player partyBuffer = autoBuffTest(first, PhantomTemplate.Role.BUFFER, failed);

				// Баффер сам, без «бафни», бафает владельца после вступления в пати. Только в журнал: сколько успеет, зависит от уровня и маны.
				first.stopAllEffects();
				onInvited(first, partyBuffer, PartyDistributionType.FINDERS_KEEPERS);
				Thread.sleep(AUTO_BUFF_OWNER_WAIT);
				LOGGER.info(tag + partyBuffer.getName() + ", level " + partyBuffer.getLevel() + ", in party " + partyBuffer.isInParty() + ", put " + PhantomSupport.buffsFrom(partyBuffer, first).size() + " buffs on " + first.getName() + " by itself.");
			}
			else
			{
				LOGGER.info(tag + "auto buff is off, not checked.");
			}
		}
		catch (Exception e)
		{
			failed.add("исключение: " + e);
			LOGGER.log(Level.WARNING, tag + "failed.", e);
		}
		finally
		{
			for (PhantomTemplate template : all)
			{
				final Companion companion = _companions.get(key(template.getName()));
				final Player owner = companion == null ? null : World.getPlayer(companion.ownerId);
				if (owner != null)
				{
					dismiss(owner, template, true);
				}
			}
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			PhantomPartyConfig.PHANTOM_COMPANION_AUTO_BUFF = wasAutoBuff;
			PhantomSupport.setTownBuffer(null);
		}

		final long left = all.stream().filter(template -> PhantomManager.getInstance().getPhantom(template) != null).count();
		if (left != 0)
		{
			failed.add("остались в мире: " + left);
		}
		LOGGER.info(tag + (failed.isEmpty() ? "passed." : "FAILED: " + failed));
	}

	/**
	 * Самопроверка {@code HuntersSelfTest = BUDDYRES} (только на копии базы): владельца играет охотник, его держат на месте.
	 * Мёртвый напарник: владелец рядом — лежит; владелец ушёл дальше {@code PhantomDeadRecallRange} — встаёт у него; реса нет {@code PhantomDeadRecallSeconds} — встаёт.
	 * Рес в пати (ресеры и трупы — охотники по инвайту, их держат на месте): два трупа и двое с Resurrection — каждый берёт свой, на один труп двое разом не кастуют;
	 * один труп — первым кастует хилер; приказ «рес» — тот, кому приказали.
	 * @param online охотники в мире
	 */
	void resSelfTest(List<Player> online)
	{
		ThreadPool.execute(() -> runResSelfTest(online));
	}

	private void runResSelfTest(List<Player> online)
	{
		final String tag = "SelfTest BUDDYRES: ";
		final int wasLimit = PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER;
		final int wasRange = PhantomPartyConfig.PHANTOM_DEAD_RECALL_RANGE;
		final int wasSeconds = PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS;
		final List<String> failed = new ArrayList<>();
		int ok = 0;
		Player owner = null;
		for (Player player : online)
		{
			final PhantomTemplate template = PhantomData.getInstance().getTemplate(player.getName());
			if ((template != null) && !template.isReaper() && !player.isDead() && !player.isInParty() && (player.getInstanceId() == 0) && !player.isInOlympiadMode() && !player.isInCombat() && ((owner == null) || (player.getLevel() > owner.getLevel())))
			{
				owner = player;
			}
		}
		if (owner == null)
		{
			LOGGER.info(tag + "done: 0 ok, 1 wrong. [нет свободного охотника на роль владельца]");
			return;
		}

		final Player boss = owner;
		final List<Player> frozenHunters = new ArrayList<>();
		PhantomFavors.getInstance().freeze(boss);
		boss.stopMove(null);
		boss.setTarget(null);
		LOGGER.info(tag + "owner " + boss.getName() + ", level " + boss.getLevel() + ".");
		try
		{
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = 0;
			PhantomPartyConfig.PHANTOM_DEAD_RECALL_RANGE = 3000;
			PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS = 0;

			// 1. Мёртвый напарник без пати: ресать его некому, проверяется только подъём у владельца.
			final Player healer = summonForTest(boss, "healer");
			if (healer == null)
			{
				failed.add("не позвать хилера");
				return;
			}
			final int ownerX = boss.getX();
			final int ownerY = boss.getY();
			healer.doDie(null);
			Thread.sleep(4000);
			// Замороженного владельца может забрать сбор Rift или Камалоки (они берут свободных по isHunting, прогон 2026-11-08): тогда пункт не про напарника.
			if ((boss.getInstanceId() != 0) || (Math.hypot(boss.getX() - ownerX, boss.getY() - ownerY) > 500))
			{
				failed.add("1. владельца увели посреди пункта (Rift, Камалока?) — не засчитан");
				return;
			}
			ok += resCheck(tag, failed, healer.isDead(), "1. владелец рядом — лежит и ждёт рес");

			boss.teleToLocation(new Location(boss.getX() + 4000, boss.getY(), boss.getZ(), boss.getHeading()), false);
			ok += resCheck(tag, failed, waitUntil(() -> !healer.isDead() && (healer.calculateDistance2D(boss) < 400), 10000), "2. владелец ушёл дальше " + PhantomPartyConfig.PHANTOM_DEAD_RECALL_RANGE + " — встал у владельца (до него " + (int) healer.calculateDistance2D(boss) + ")");

			PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS = 4;
			healer.doDie(null);
			Thread.sleep(2000);
			ok += resCheck(tag, failed, healer.isDead(), "3. срок 4 с не вышел — лежит");
			ok += resCheck(tag, failed, waitUntil(() -> !healer.isDead(), 8000), "4. реса нет 4 с — встал");
			PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS = 0;

			// 2. Рес в пати: хилер и баффер с Resurrection и двое без него — трупы. Все — напарники владельца на его уровне
			// (охотников подходящего уровня с ресом в тестовом мире мало), пати собирает владелец, как игрок.
			final Player healerRes = PhantomSupport.resurrection(healer) != null ? healer : summonPick(boss, List.of(PhantomTemplate.Role.HEALER), true);
			final Player bufferRes = summonPick(boss, List.of(PhantomTemplate.Role.BUFFER), true);
			final Player body = summonPick(boss, List.of(PhantomTemplate.Role.TANK, PhantomTemplate.Role.DAMAGE), false);
			final Player body2 = summonPick(boss, List.of(PhantomTemplate.Role.TANK, PhantomTemplate.Role.DAMAGE), false);
			if ((healerRes == null) || (bufferRes == null) || (body == null) || (body2 == null))
			{
				failed.add("не позвать напарников: хилер с ресом " + (healerRes != null) + ", баффер с ресом " + (bufferRes != null) + ", трупы " + (body != null) + " " + (body2 != null));
				return;
			}
			final List<Player> members = List.of(healerRes, bufferRes, body, body2);
			int place = 0;
			for (Player member : members)
			{
				if (!boss.isInParty() || !boss.getParty().containsPlayer(member))
				{
					if (member.isInParty())
					{
						member.leaveParty();
					}
					onInvited(boss, member, PartyDistributionType.FINDERS_KEEPERS);
				}
				member.teleToLocation(slot(boss, place++), false);
			}
			final boolean joined = waitUntil(() -> boss.isInParty() && members.stream().allMatch(member -> boss.getParty().containsPlayer(member)), 5000);
			LOGGER.info(tag + "healer " + healerRes.getName() + " (" + healerRes.getLevel() + "), buffer " + bufferRes.getName() + " (" + bufferRes.getLevel() + "), bodies " + body.getName() + ", " + body2.getName() + "; party " + (boss.isInParty() ? boss.getParty().getMembers().size() : 0) + ".");
			if (!joined)
			{
				failed.add("не собрать пати из напарников");
				return;
			}

			// Два трупа, два ресера: каждый берёт свой.
			readyToRes(healerRes, bufferRes, body, body2);
			body.doDie(null);
			body2.doDie(null);
			final Map<Player, Player> two = watchRes(tag, List.of(healerRes, bufferRes), List.of(body, body2), 30000, failed, "два трупа");
			ok += resCheck(tag, failed, (two.size() == 2) && (two.get(body) != two.get(body2)), "5. два трупа — каждый ресер взял свой: " + names(two));
			ok += resCheck(tag, failed, waitUntil(() -> !body.isDead() && !body2.isDead(), 10000), "6. оба трупа встали");

			// Один труп: первым кастует хилер, баффер ждёт.
			readyToRes(healerRes, bufferRes, body, body2);
			body.doDie(null);
			final Map<Player, Player> one = watchRes(tag, List.of(healerRes, bufferRes), List.of(body), 30000, failed, "один труп");
			ok += resCheck(tag, failed, one.get(body) == healerRes, "7. один труп — первым ресает хилер: " + names(one));
			ok += resCheck(tag, failed, waitUntil(() -> !body.isDead(), 10000), "8. труп встал");

			// Приказ «рес» баферу главнее заявок и очереди «хилер раньше».
			readyToRes(healerRes, bufferRes, body, body2);
			body.doDie(null);
			final String answer = PhantomSupport.orderRes(bufferRes, boss);
			final Map<Player, Player> ordered = watchRes(tag, List.of(healerRes, bufferRes), List.of(body), 30000, failed, "приказ");
			ok += resCheck(tag, failed, ordered.get(body) == bufferRes, "9. приказ «рес» баферу — ресает он (" + answer + "): " + names(ordered));
			ok += resCheck(tag, failed, waitUntil(() -> !body.isDead(), 10000), "10. труп встал");
		}
		catch (Exception e)
		{
			failed.add("исключение: " + e);
			LOGGER.log(Level.WARNING, tag + "failed.", e);
		}
		finally
		{
			for (String name : ownedBy(boss))
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
				if (template != null)
				{
					dismiss(boss, template, true);
				}
			}
			if (boss.isInParty())
			{
				boss.leaveParty();
			}
			PhantomFavors.getInstance().unfreeze(boss);
			for (Player hunter : frozenHunters)
			{
				if (hunter.isInParty())
				{
					hunter.leaveParty();
				}
				PhantomFavors.getInstance().unfreeze(hunter);
			}
			PhantomPartyConfig.PHANTOM_COMPANIONS_PER_PLAYER = wasLimit;
			PhantomPartyConfig.PHANTOM_DEAD_RECALL_RANGE = wasRange;
			PhantomPartyConfig.PHANTOM_DEAD_RECALL_SECONDS = wasSeconds;
			LOGGER.info(tag + "done: " + ok + " ok, " + failed.size() + " wrong." + (failed.isEmpty() ? "" : " " + failed));
		}
	}

	/**
	 * Самопроверка BUDDYRES: позвать владельцу свободного напарника одной из ролей — с Resurrection или без, как нужно пункту.
	 * Не подошёл — отпустить и взять следующего.
	 */
	private Player summonPick(Player owner, List<PhantomTemplate.Role> roles, boolean withRes) throws InterruptedException
	{
		for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
		{
			if (!roles.contains(template.getRole()) || (PersonalSavedParty.reservation(owner, template) != null) || (PhantomManager.getInstance().getPhantom(template) != null))
			{
				continue;
			}
			final Player phantom = summonedForTest(owner, ownedBy(owner), PhantomUi.handle(owner, "summon", template.getName()), template.getRole().name().toLowerCase());
			if (phantom == null)
			{
				continue;
			}
			if ((PhantomSupport.resurrection(phantom) != null) == withRes)
			{
				return phantom;
			}
			dismiss(owner, template, true);
		}
		return null;
	}

	private Player summonForTest(Player owner, String role) throws InterruptedException
	{
		Player phantom = summonedForTest(owner, ownedBy(owner), PhantomUi.handle(owner, "summon", role), role);
		// По роли мир мог дать напарника, закреплённого за чужой сохранённой пачкой: тогда — любой свободный этой роли по имени.
		for (PhantomTemplate template : PhantomData.getInstance().getCompanions())
		{
			if (phantom != null)
			{
				break;
			}
			if (template.getRole().name().equalsIgnoreCase(role) && (PersonalSavedParty.reservation(owner, template) == null) && (PhantomManager.getInstance().getPhantom(template) == null))
			{
				final List<String> before = ownedBy(owner);
				phantom = summonedForTest(owner, before, PhantomUi.handle(owner, "summon", template.getName()), role);
			}
		}
		return phantom;
	}

	private Player summonedForTest(Player owner, List<String> before, String refused, String role) throws InterruptedException
	{
		for (String name : ownedBy(owner))
		{
			if (!before.contains(name))
			{
				final PhantomTemplate template = PhantomData.getInstance().getTemplate(name);
				for (int attempt = 0; attempt < 20; attempt++)
				{
					final Player phantom = PhantomManager.getInstance().getPhantom(template);
					if ((phantom != null) && phantom.isSpawned())
					{
						return phantom;
					}
					Thread.sleep(250);
				}
			}
		}
		LOGGER.info("SelfTest BUDDYRES: summon " + role + " refused: " + refused);
		return null;
	}

	/** Перед пунктом реса: все живы, никто не кастует, мана полная, откат Resurrection снят. */
	private static void readyToRes(Player... phantoms) throws InterruptedException
	{
		waitUntil(() ->
		{
			for (Player phantom : phantoms)
			{
				if (phantom.isDead() || phantom.isCastingNow())
				{
					return false;
				}
			}
			return true;
		}, 15000);
		for (Player phantom : phantoms)
		{
			phantom.setCurrentHp(phantom.getMaxHp());
			phantom.setCurrentMp(phantom.getMaxMp());
			PhantomSupport.resetResurrection(phantom);
		}
	}

	/**
	 * Следит за ресом до {@code millis}: кто первым начал каст по каждому трупу; двое разом по одному трупу — ошибка.
	 * @return труп → кто первым по нему кастовал
	 */
	private static Map<Player, Player> watchRes(String tag, List<Player> ressers, List<Player> corpses, long millis, List<String> failed, String what) throws InterruptedException
	{
		final Map<Player, Player> first = new java.util.LinkedHashMap<>();
		final long end = System.currentTimeMillis() + millis;
		boolean doubled = false;
		while (System.currentTimeMillis() < end)
		{
			for (Player corpse : corpses)
			{
				int casting = 0;
				for (Player resser : ressers)
				{
					if (!resser.isDead() && resser.isCastingNow() && (resser.getTarget() == corpse))
					{
						casting++;
						first.putIfAbsent(corpse, resser);
					}
				}
				if ((casting > 1) && !doubled)
				{
					doubled = true;
					failed.add(what + ": двое разом кастуют по " + corpse.getName());
					LOGGER.info(tag + "WRONG " + what + ": two ressers cast on " + corpse.getName() + " at once.");
				}
			}
			if (corpses.stream().noneMatch(Player::isDead))
			{
				break;
			}
			Thread.sleep(100);
		}
		return first;
	}

	private static String names(Map<Player, Player> first)
	{
		final StringBuilder sb = new StringBuilder();
		for (Map.Entry<Player, Player> entry : first.entrySet())
		{
			sb.append(entry.getKey().getName()).append(" ← ").append(entry.getValue() == null ? "никто" : entry.getValue().getName()).append("; ");
		}
		return sb.length() == 0 ? "никто не ресал" : sb.toString();
	}

	private static int resCheck(String tag, List<String> failed, boolean condition, String what)
	{
		LOGGER.info(tag + (condition ? "ok " : "WRONG ") + what);
		if (!condition)
		{
			failed.add(what);
		}
		return condition ? 1 : 0;
	}

	private static boolean waitUntil(java.util.function.BooleanSupplier condition, long millis) throws InterruptedException
	{
		final long end = System.currentTimeMillis() + millis;
		while (System.currentTimeMillis() < end)
		{
			if (condition.getAsBoolean())
			{
				return true;
			}
			Thread.sleep(200);
		}
		return condition.getAsBoolean();
	}

	/**
	 * Автобафф одного напарника этой роли: набор встал сам при призыве и не перебрал слотов, висящее заново не накладывается; снятое не возвращается до конца интервала, без ключа и без баффера в мире, а потом возвращается; после смерти и реса набор встаёт снова.
	 * @param owner владелец
	 * @param role роль
	 * @param failed сюда — что не сошлось
	 * @return проверенный напарник
	 * @throws InterruptedException сервер останавливается
	 */
	private Player autoBuffTest(Player owner, PhantomTemplate.Role role, List<String> failed) throws InterruptedException
	{
		PhantomTemplate template = null;
		for (String name : ownedBy(owner))
		{
			final PhantomTemplate candidate = PhantomData.getInstance().getTemplate(name);
			if ((template == null) && (candidate.getRole() == role))
			{
				template = candidate;
			}
		}

		final Player phantom = PhantomManager.getInstance().getPhantom(template);
		final Companion companion = _companions.get(key(template.getName()));
		final String who = template.getName() + ": ";
		if (!autoBuffed(phantom))
		{
			failed.add(who + "набор не встал при призыве, не хватает " + PhantomSupport.selfBuff(phantom, false));
			return phantom;
		}

		LOGGER.info("SelfTest BUDDIES: " + template.getName() + " holds " + phantom.getBuffCount() + " of " + phantom.getStat().getMaxBuffCount() + " buffs and " + phantom.getDanceCount() + " of " + PlayerConfig.DANCES_MAX_AMOUNT + " dances, set of " + PhantomSupport.selfBuffSet(phantom).size() + ".");

		// Без последнего бафа и без последнего танца слот под него должен быть: иначе он кого-то вытеснил.
		if (!PhantomCompat.buffSlotFree(phantom, false, phantom.getBuffCount() - 1, phantom.getDanceCount()) || !PhantomCompat.buffSlotFree(phantom, true, phantom.getBuffCount(), phantom.getDanceCount() - 1))
		{
			failed.add(who + "перебор слотов: " + phantom.getBuffCount() + " и " + phantom.getDanceCount());
		}
		if (PhantomSupport.selfBuff(phantom, true) != 0)
		{
			failed.add(who + "висящее накладывается заново");
		}

		// Личного помощника готовит к бою ещё и его собственный набор (PersonalCompanions.readyForAction): снятое он возвращает сам, не дожидаясь интервала и ключа.
		if (PersonalBattleCatalog.available() && PersonalCompanions.personal(template))
		{
			return phantom;
		}

		// Снятое не возвращается до конца интервала.
		companion.nextAutoBuff = System.currentTimeMillis() + AUTO_BUFF_CHECK;
		phantom.stopSkillEffects(SkillFinishType.REMOVED, PhantomSupport.selfBuffSet(phantom).get(0).getId());
		Thread.sleep(AUTO_BUFF_SETTLE);
		if (PhantomSupport.selfBuff(phantom, false) == 0)
		{
			failed.add(who + "снятое вернулось раньше интервала");
		}

		PhantomPartyConfig.PHANTOM_COMPANION_AUTO_BUFF = false;
		companion.nextAutoBuff = 0;
		Thread.sleep(AUTO_BUFF_SETTLE);
		if (PhantomSupport.selfBuff(phantom, false) == 0)
		{
			failed.add(who + "наложено без ключа");
		}
		PhantomPartyConfig.PHANTOM_COMPANION_AUTO_BUFF = true;

		PhantomSupport.setTownBuffer(false);
		companion.nextAutoBuff = 0;
		Thread.sleep(AUTO_BUFF_SETTLE);
		if (PhantomSupport.selfBuff(phantom, false) == 0)
		{
			failed.add(who + "наложено без баффера в мире");
		}
		PhantomSupport.setTownBuffer(null);

		companion.nextAutoBuff = 0;
		if (!autoBuffed(phantom))
		{
			failed.add(who + "снятое не вернулось, не хватает " + PhantomSupport.selfBuff(phantom, false));
		}

		// Смерть снимает бафы, а тик, пока лежит, сбрасывает интервал.
		phantom.doDie(null);
		Thread.sleep(AUTO_BUFF_SETTLE);
		if (PhantomSupport.selfBuff(phantom, false) == 0)
		{
			failed.add(who + "смерть не сняла бафы, проверять рес не на чем");
		}
		phantom.doRevive();
		if (!autoBuffed(phantom))
		{
			failed.add(who + "после реса набор не встал, не хватает " + PhantomSupport.selfBuff(phantom, false));
		}
		return phantom;
	}

	/**
	 * Ждёт, пока тик наложит набор: пока охотник, который играет владельца, в телепорте, тика нет.
	 */
	private static boolean autoBuffed(Player phantom) throws InterruptedException
	{
		for (int attempt = 0; attempt < 12; attempt++)
		{
			if (PhantomSupport.selfBuff(phantom, false) == 0)
			{
				return true;
			}
			Thread.sleep(500);
		}
		return false;
	}

	/** В уже допущенную владельцу общую зону переносим только нанятых им профессиональных напарников. */
	public synchronized void enterSharedSpecialZone(Player owner)
	{
		final Party party = owner.getParty();
		if (party == null)
		{
			return;
		}
		for (Player member : party.getMembers())
		{
			final Companion companion = _companions.get(key(member.getName()));
			final PhantomTemplate template = companion == null ? null : PhantomData.getInstance().getTemplate(companion.name);
			if ((template == null) || (template.getProfession() == null) || (companion.ownerId != owner.getObjectId()) || !member.isOnline() || !PhantomManager.getInstance().isPhantom(member))
			{
				continue;
			}
			PhantomCompat.prepareProfessionSummon(member, owner);
			if (PhantomCompat.canFollowProfessionTravel(member, owner))
			{
				companion.leaderTeleport.set(null);
				companion.waitingForZone = false;
				teleportToPartyLeader(companion, member, owner, slotIndex(companion));
			}
		}
	}

	/** Владелец зарегистрированного личного напарника (в том числе во время его появления в мире). */
	public Player professionOwner(Player phantom)
	{
		final Companion companion = _companions.get(key(phantom.getName()));
		final PhantomTemplate template = companion == null ? null : PhantomData.getInstance().getTemplate(companion.name);
		return (template != null) && (template.getProfession() != null) ? World.getPlayer(companion.ownerId) : null;
	}

	public static PhantomCompanionManager getInstance()
	{
		return SingletonHolder.INSTANCE;
	}

	private static class SingletonHolder
	{
		protected static final PhantomCompanionManager INSTANCE = new PhantomCompanionManager();
	}
}
