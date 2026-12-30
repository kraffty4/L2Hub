// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.config.OlympiadConfig;
import org.l2jmobius.gameserver.config.PlayerConfig;
import org.l2jmobius.gameserver.config.PvpConfig;
import org.l2jmobius.gameserver.config.RatesConfig;
import org.l2jmobius.gameserver.config.ServerConfig;
import org.l2jmobius.gameserver.config.custom.ChampionMonstersConfig;
import org.l2jmobius.gameserver.config.custom.CommunityBoardConfig;
import org.l2jmobius.gameserver.config.custom.DualboxCheckConfig;
import org.l2jmobius.gameserver.config.custom.L2HubX10Config;
import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.DynamicExpRateData;
import org.l2jmobius.gameserver.data.xml.EnchantItemGroupsData;
import org.l2jmobius.gameserver.data.xml.ExperienceLossData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.item.enchant.EnchantItemGroup;
import org.l2jmobius.gameserver.managers.CastleManager;
import org.l2jmobius.gameserver.mechanics.olympiad.L2HubOlympiadForecast;
import org.l2jmobius.gameserver.mechanics.siege.Castle;

/**
 * «О сервере». Снимок доступных гостю правил High Five без разметки. В момент открытия берём те же значения,
 * что применяют расчёт наград, доска, часы и планировщики. В снимок не попадают ни игрок, ни произвольные строки из настроек.
 */
public final class PhantomServerFacts
{
	private static final Set<String> MODES = Set.of("hardcore", "x10", "pvpcraft", "pvp", "live", "custom");
	private static final Pattern VERSION = Pattern.compile("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,6}");
	private static final Launch LAUNCH = launch(System.getenv("L2HUB_VERSION"), System.getenv("L2HUB_MODES"));
	private static volatile Professions _professions = new Professions(false, false, false);

	private PhantomServerFacts()
	{
	}

	record Launch(String version, List<String> modes)
	{
	}

	record World(Launch launch, int day, int people, int pawns)
	{
	}

	record Pair(float xp, float sp)
	{
	}

	record Scale(int level, Pair current, boolean byLevel, int nextLevel, Pair next)
	{
	}

	record Drop(float amount, float chance)
	{
	}

	record Rates(Scale scale, Drop adena, boolean guaranteed, Drop loot, Drop spoil, Drop raid, Pair quests,
		float questAdena, float questItems, Pair party, List<Float> vitality)
	{
	}

	record Professions(boolean first, boolean second, boolean third)
	{
	}

	record Services(boolean buffer, boolean shop, boolean heal, boolean teleport, int price, int currency, boolean autoPlay,
		boolean loot, boolean raidLoot, boolean learn, boolean subclass, int maxSubclasses, Professions professions,
		int windows, int characters, boolean alts)
	{
	}

	record Loss(int chance, int limit)
	{
	}

	record Enchant(int safe, double chance)
	{
	}

	record Rules(int normalFlag, int pvpFlag, Loss plain, Loss karma, int pkLimit, double death, float karmaFactor, float karmaLost,
		int penalty, boolean champions, boolean superChampions, Enchant weapon, Enchant staff, Enchant armor, Enchant full)
	{
	}

	record Schedule(long siege, boolean siegeNow, long olympiad, boolean olympiadOn)
	{
	}

	record Life(boolean pawns, boolean horde, boolean forts, boolean pk, boolean players, boolean sorties, boolean quests,
		boolean realQuests, boolean raids, boolean twinks, boolean brain)
	{
	}

	record Snapshot(World world, Rates rates, Services services, Rules rules, Schedule schedule, Life life)
	{
	}

	/** Только опубликованные коды из server_modes.json. Без лаунчера версия и режим неизвестны. */
	static Launch launch(String version, String modes)
	{
		final List<String> known = new ArrayList<>();
		if ((modes != null) && (modes.length() <= 64))
		{
			for (String id : modes.split(","))
			{
				if (MODES.contains(id) && !known.contains(id))
				{
					known.add(id);
				}
			}
		}
		return new Launch((version != null) && VERSION.matcher(version).matches() ? version : "", List.copyOf(known));
	}

	/** ClassMaster знает, для каких переходов он действительно загрузил варианты смены профессии. */
	public static void professions(boolean first, boolean second, boolean third)
	{
		_professions = new Professions(first, second, third);
	}

	static Snapshot read(int playerLevel)
	{
		final int cap = Math.max(1, PlayerConfig.PLAYER_MAXIMUM_LEVEL - 1);
		final int level = Math.max(1, Math.min(playerLevel, cap));
		final PhantomOnline.Counts count = PhantomOnline.latest();
		final World world = new World(LAUNCH, PhantomWorldTime.today(), count == null ? -1 : count.live(), count == null ? -1 : count.hunters());
		return new Snapshot(world, rates(level, cap), services(), rules(level), schedule(), life());
	}

	private static Pair at(DynamicExpRateData data, int level)
	{
		return new Pair(data.getDynamicExpRate(level), data.getDynamicSpRate(level));
	}

	// Как у Npc.getExpReward и getSpReward. Ищем смену хотя бы одного множителя, пропуская одинаковые ступени.
	static Scale scale(int level, int cap)
	{
		final DynamicExpRateData data = DynamicExpRateData.getInstance();
		if (!data.isEnabled())
		{
			return new Scale(level, new Pair(RatesConfig.RATE_XP, RatesConfig.RATE_SP), false, 0, null);
		}
		final Pair current = at(data, level);
		for (int i = level + 1; i <= cap; i++)
		{
			final Pair next = at(data, i);
			if (!next.equals(current))
			{
				return new Scale(level, current, true, i, next);
			}
		}
		return new Scale(level, current, true, 0, null);
	}

	private static Rates rates(int level, int cap)
	{
		final Drop loot = new Drop(RatesConfig.RATE_DEATH_DROP_AMOUNT_MULTIPLIER, RatesConfig.RATE_DEATH_DROP_CHANCE_MULTIPLIER);
		// В NpcTemplate для адены, как и для других предметов, каждый из двух списков имеет свой приоритет.
		final Drop adena = new Drop(RatesConfig.RATE_DROP_AMOUNT_BY_ID.getOrDefault(57, loot.amount()), RatesConfig.RATE_DROP_CHANCE_BY_ID.getOrDefault(57, loot.chance()));
		final Drop spoil = new Drop(RatesConfig.RATE_SPOIL_DROP_AMOUNT_MULTIPLIER, RatesConfig.RATE_SPOIL_DROP_CHANCE_MULTIPLIER);
		final Drop raid = new Drop(RatesConfig.RATE_RAID_DROP_AMOUNT_MULTIPLIER, RatesConfig.RATE_RAID_DROP_CHANCE_MULTIPLIER);
		final Pair quests = new Pair(RatesConfig.RATE_QUEST_REWARD_XP, RatesConfig.RATE_QUEST_REWARD_SP);
		final Pair party = new Pair(RatesConfig.RATE_PARTY_XP, RatesConfig.RATE_PARTY_SP);
		final List<Float> vitality = PlayerConfig.ENABLE_VITALITY
			? List.of(RatesConfig.RATE_VITALITY_LEVEL_1, RatesConfig.RATE_VITALITY_LEVEL_2, RatesConfig.RATE_VITALITY_LEVEL_3, RatesConfig.RATE_VITALITY_LEVEL_4) : List.of();
		return new Rates(scale(level, cap), adena, L2HubX10Config.ADENA_ALWAYS_DROP, loot, spoil, raid, quests, RatesConfig.RATE_QUEST_REWARD_ADENA,
			RatesConfig.QUEST_ITEM_DROP_AMOUNT_MULTIPLIER, party, vitality);
	}

	private static Services services()
	{
		return new Services(PhantomBoardTown.buffs(), PhantomBoardTown.on("TownGmShop"),
			CommunityBoardConfig.COMMUNITYBOARD_ENABLE_HEAL && PhantomBoardTown.on("TownBuffer"), PhantomBoardTown.teleports(),
			CommunityBoardConfig.COMMUNITYBOARD_TELEPORT_PRICE, CommunityBoardConfig.COMMUNITYBOARD_CURRENCY,
			PhantomBoardTown.autoPlay(), PlayerConfig.AUTO_LOOT, PlayerConfig.AUTO_LOOT_RAIDS, PlayerConfig.AUTO_LEARN_SKILLS,
			PlayerConfig.ALT_GAME_SUBCLASS_WITHOUT_QUESTS, PlayerConfig.MAX_SUBCLASS, _professions,
			DualboxCheckConfig.DUALBOX_CHECK_MAX_PLAYERS_PER_IP, ServerConfig.MAX_CHARACTERS_NUMBER_PER_ACCOUNT,
			PhantomsConfig.PHANTOMS_ENABLED && PhantomAlts.enabled());
	}

	private static Rules rules(int level)
	{
		// Общий бросок и отдельный шанс у вещи. В Player счётчик проверяется после выпадения первой вещи.
		final Loss plain = loss(RatesConfig.PLAYER_RATE_DROP, RatesConfig.PLAYER_DROP_LIMIT, RatesConfig.PLAYER_RATE_DROP_ITEM,
			RatesConfig.PLAYER_RATE_DROP_EQUIP, RatesConfig.PLAYER_RATE_DROP_EQUIP_WEAPON);
		final Loss karma = loss(RatesConfig.KARMA_RATE_DROP, RatesConfig.KARMA_DROP_LIMIT, RatesConfig.KARMA_RATE_DROP_ITEM,
			RatesConfig.KARMA_RATE_DROP_EQUIP, RatesConfig.KARMA_RATE_DROP_EQUIP_WEAPON);
		final boolean champions = ChampionMonstersConfig.CHAMPION_ENABLE;
		final double boss = champions && ChampionMonstersConfig.SUPER_CHAMPION_ENABLE ? ChampionMonstersConfig.CHAMPION_SUPER.frequency() : 0;
		final boolean regular = champions && (boss < 100) && ((ChampionMonstersConfig.CHAMPION_RED.frequency() > 0) || (ChampionMonstersConfig.CHAMPION_BLUE.frequency() > 0));
		return new Rules(PvpConfig.PVP_NORMAL_TIME, PvpConfig.PVP_PVP_TIME, plain, karma, PvpConfig.KARMA_PK_LIMIT,
			ExperienceLossData.getInstance().getPercentLost(level), RatesConfig.RATE_KARMA_EXP_LOST, RatesConfig.RATE_KARMA_LOST,
			PlayerConfig.DEATH_PENALTY_CHANCE, regular, boss > 0,
			enchant(6364), enchant(6366), enchant(2398), enchant(6379));
	}

	private static Loss loss(int chance, int limit, int bag, int gear, int weapon)
	{
		final boolean any = (bag > 0) || (gear > 0) || (weapon > 0);
		return new Loss(any ? Math.clamp(chance, 0, 100) : 0, Math.max(1, limit));
	}

	// По одному образцу под обычный свиток (группа 0): меч, посох, туника и цельный доспех. Как EnchantScroll.getChance.
	private static Enchant enchant(int id)
	{
		final EnchantItemGroupsData data = EnchantItemGroupsData.getInstance();
		final var item = ItemData.getInstance().getTemplate(id);
		return ((item == null) || (data.getScrollGroup(0) == null)) ? null : firstRisk(data.getItemGroup(item, 0));
	}

	static Enchant firstRisk(EnchantItemGroup group)
	{
		if (group != null)
		{
			// В таблице стоит текущая заточка: 3 означает попытку +3 → +4. Проценты выше +255 здесь не угадываем.
			for (int current = 0; current <= 255; current++)
			{
				final double chance = group.getChance(current);
				if (!Double.isFinite(chance) || (chance < 0))
				{
					return null;
				}
				if (chance < 100)
				{
					return new Enchant(current, chance);
				}
			}
		}
		return null;
	}

	private static Schedule schedule()
	{
		final long now = System.currentTimeMillis();
		long next = 0;
		boolean active = false;
		for (Castle castle : CastleManager.getInstance().getCastles())
		{
			final var date = castle.getSiegeDate();
			if (date == null)
			{
				continue;
			}
			final long start = date.getTimeInMillis();
			if (start > now)
			{
				if ((next == 0) || (start < next))
				{
					next = start;
				}
			}
			else if (castle.getSiege().isInProgress())
			{
				active = true;
			}
		}
		return new Schedule(next, active, L2HubOlympiadForecast.competitionStart(), OlympiadConfig.OLYMPIAD_ENABLED);
	}

	private static Life life()
	{
		final boolean module = PhantomsConfig.PHANTOMS_ENABLED;
		final boolean pawns = module && !"OFF".equals(PhantomHuntersConfig.HUNTERS_MODE);
		final boolean pk = pawns && (PhantomHuntersConfig.HUNTER_PK_SHARE > 0);
		return new Life(pawns, module && PhantomHuntersConfig.HORDE_ENABLED, pawns && PhantomHuntersConfig.HUNTER_CLANS && PhantomFort.enabled(),
			pk, pk && PhantomHuntersConfig.HUNTER_PK_PLAYERS, pawns && PhantomSorties.enabled(), pawns && PhantomHuntersConfig.HUNTER_QUESTS,
			pawns && PhantomHuntersConfig.HUNTER_REAL_QUESTS, pawns && PhantomHuntersConfig.HUNTER_RAIDS,
			pawns && PhantomHuntersConfig.HUNTER_TWINKS && (PhantomHuntersConfig.HUNTER_TWINK_COUNT > 0), pawns && PhantomChat.brainEnabled());
	}
}
