// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.gameserver.managers.phantom.PhantomHeraldModel.Note;

/**
 * L2Hub: заметка «Вестника» словами редакции (docs/BOARD.md, «Газета»), без сервера и базы. Запись мира («Ссора: A и B — отжатый моб») разбирается по виду, и из тех же имён и чисел собирается
 * заголовок, текст и строка «Коротко». Чего в записи нет, того нет и в заметке; запись не узнана — печатается как есть. Вариант выбирает сама запись, поэтому заметка читается одинаково всегда.
 */
final class PhantomHeraldStory
{
	/**
	 * @param art рисунок передовицы, он же её тема
	 * @param weight чем больше, тем ближе к передовице
	 * @param small уместна строкой в «Коротко»: заточки и уровни
	 * @param head заголовок; пусто — все слова об этом виде событий в номере уже сказаны, осталась сухая запись
	 * @param key с какими событиями сводится в одну заметку; пусто — ни с какими
	 * @param item она же одним пунктом сводки
	 * @param rank уровень или заточка: что в сводке назвать первым
	 * @param count сколько событий в заметке
	 * @param from из каких записей собрана: первая — главная
	 */
	record Story(String art, int weight, boolean small, String head, String text, String brief, int section, String key, String item, int rank, int count, List<Note> from)
	{
		/** Заголовок там, где без него нельзя: у сухой записи — её начало. */
		String title()
		{
			if (!head.isEmpty() || (text.length() <= TITLE))
			{
				return head.isEmpty() ? text.replaceFirst("\\.$", "") : head;
			}
			final int space = text.lastIndexOf(' ', TITLE);
			return text.substring(0, space > 0 ? space : TITLE).replaceFirst("[\\s,.;:(«—]+$", "") + "…";
		}

		Note note()
		{
			return from.get(0);
		}

		/** Подробности: номер легенды или 0. */
		int legend()
		{
			return from.stream().mapToInt(Note::legend).filter(id -> id > 0).findFirst().orElse(0);
		}

		/** Заметка об этом человеке: имя в записи целым словом, а не куском чужого. */
		boolean about(String name)
		{
			return (name != null) && !name.isEmpty() && from.stream().anyMatch(note -> name.equals(note.name()) || named(note.body(), name));
		}
	}

	/** Как писать о событии. В строках {@code lines} и {@code linesEn} — заголовок и текст по очереди, пар сколько угодно; {@code key}, {@code item} — см. {@link Many}. */
	private record Rule(String kind, String art, int weight, boolean small, Pattern ru, Pattern en, String brief, String briefEn, String[] lines, String[] linesEn, String key, String item, String itemEn)
	{
		Matcher match(String body)
		{
			final Matcher first = ru.matcher(body);
			if (first.matches())
			{
				return first;
			}
			final Matcher second = en.matcher(body);
			return second.matches() ? second : null;
		}
	}

	/**
	 * Сводка: события одного вида за день — одной заметкой. {@code {items}} — их пункты, {@code {count}} — сколько, {@code {times}} — «трижды», {@code {levels}} — имена по уровням.
	 * @param from со скольких событий сводить
	 */
	private record Many(int from, String head, String text, String headEn, String textEn)
	{
	}

	private static final Map<String, Many> MANY = new HashMap<>();
	/** Пунктов в сводке, остальные — числом. */
	private static final int ITEMS = 5;
	private static final int TITLE = 45;

	/** Ссора и мир — одна заметка, если между ними не больше суток номера. */
	private static final String MADE_UP = "quarrel_peace";
	/** Осада и легенда о ней ложатся в номер почти разом. */
	private static final long SAME_EVENT = 600000;
	private static final int BIG_LEVEL = 76;

	private static final List<Rule> RULES = new ArrayList<>();
	private static final String WHO = "(?:пешка|пешки|игрок|пати|pawns?|party|player) {N}(?: \\((\\d+)\\))?";

	private static String[] lines(String... lines)
	{
		return lines;
	}

	private static Pattern pattern(String text)
	{
		return Pattern.compile(text.replace("{WHO}", WHO).replace("{N}", "([^\\s«»:,()]+)").replace("{C}", "([^«»]{1,45}?)"));
	}

	private static void rule(String kind, String art, int weight, String ru, String en, String[] lines, String[] linesEn)
	{
		RULES.add(new Rule(kind, art, weight, false, pattern(ru), pattern(en), "", "", lines, linesEn, "", "", ""));
	}

	private static void small(String kind, String art, int weight, String ru, String en, String brief, String briefEn, String[] lines, String[] linesEn)
	{
		RULES.add(new Rule(kind, art, weight, true, pattern(ru), pattern(en), brief, briefEn, lines, linesEn, "", "", ""));
	}

	/** Последнее правило сводится с другими того же ключа. */
	private static void group(String key, String item, String itemEn)
	{
		final Rule rule = RULES.remove(RULES.size() - 1);
		RULES.add(new Rule(rule.kind(), rule.art(), rule.weight(), rule.small(), rule.ru(), rule.en(), rule.brief(), rule.briefEn(), rule.lines(), rule.linesEn(), key, item, itemEn));
	}

	private static void many(String key, int from, String head, String text, String headEn, String textEn)
	{
		MANY.put(key, new Many(from, head, text, headEn, textEn));
	}

	// {1} — кусок записи; {w:3} — причина словами, {h:3} — она же заголовком; {c:1} и {g:1} — город или замок («Гиран», «Гирана»), p — место записи; {at} и {At} — где было;
	// {n:3} — число с пробелами; {t:2} — команда; {s:1} — с большой буквы и с точкой; {l} — проигравший войну: из первых двух тот, кто не третий. Кусок в [ ] пропадает, если в нём пустая подстановка.
	static
	{
		// ---------- Осады ----------
		rule("legend_siege", "siege", 100, "Замок перешёл от клана (\\S+) к клану (\\S+), бой шёл (\\d+) мин\\.", "The castle went from clan (\\S+) to clan (\\S+), (\\d+) min of fighting\\.", //
			lines("[У {g:p} новый хозяин]", "Осада шла {3} мин. Клан {1} сдаёт ключи, клан {2} примеряет трон. Шторы новый хозяин обещает не трогать.", //
				"{2} забирает замок", "[{c:p}: ]{3} мин. боя, и печать у клана {2}. Прежний хозяин, клан {1}, просит считать это временным.", //
				"[{c:p} под новым флагом]", "Раньше здесь распоряжался клан {1}, теперь клан {2}. На переезд ушло {3} мин. осады."), //
			lines("[{c:p} has a new lord]", "The siege took {3} min. Clan {1} hands over the keys, clan {2} tries on the throne. The curtains are staying.", //
				"{2} takes the castle", "[{c:p}: ]{3} min of fighting, and the seal belongs to clan {2}. The former owner, clan {1}, calls it temporary.", //
				"[New banner over {c:p}]", "It used to be clan {1}, now it is clan {2}. The move took {3} min of siege."));
		group("siege", "[{c:p}: ]{2} вместо {1}", "[{c:p}: ]{2} instead of {1}");
		rule("legend_siege", "siege", 98, "Замок перешёл от стражи к клану (\\S+), бой шёл (\\d+) мин\\.", "The castle went from the guards to clan (\\S+), (\\d+) min of fighting\\.", //
			lines("[У {g:p} есть хозяин]", "Стража держалась {2} мин. Теперь в замке клан {1}, и налоги, говорят, тоже найдутся.", //
				"{1} въезжает в замок", "[{c:p} больше не ничей: ]стены взял клан {1}. На всё ушло {2} мин., стражу просят не хоронить, а нанимать."), //
			lines("[{c:p} is claimed]", "The guards held for {2} min. Now the castle belongs to clan {1}, and taxes are sure to follow.", //
				"{1} moves in", "[{c:p} is nobody's no more: ]the walls went to clan {1} in {2} min."));
		group("siege", "[{c:p}: ]{1} вместо стражи", "[{c:p}: ]{1} instead of the guards");
		rule("legend_siege", "siege", 90, "Замок перешёл от (?:клана )?(\\S+) к страже, бой шёл (\\d+) мин\\.", "The castle went from (?:clan )?(\\S+) to the guards, (\\d+) min of fighting\\.", //
			lines("[{c:p} без хозяина]", "Клан {1} теряет замок, а занять его некому: после {2} мин. боя на стенах снова стража."), //
			lines("[Nobody holds {c:p}]", "Clan {1} lost the castle and nobody claimed it: after {2} min the guards are back on the walls."));
		group("siege", "[{c:p}: ]стража вместо {1}", "[{c:p}: ]the guards instead of {1}");
		rule("legend_siege", "siege", 86, "Замок остался за кланом (\\S+), бой шёл (\\d+) мин\\.", "The castle stayed with clan (\\S+), (\\d+) min of fighting\\.", //
			lines("[{c:p} устоял перед осадой]", "Клан {1} отбился за {2} мин. и остаётся дома. Осаждавших просят забрать лестницы.", //
				"{1} не сдаёт ключи", "[{c:p}: ]{2} мин. осады, а хозяин прежний, клан {1}. Ворота, впрочем, просят починить."), //
			lines("[{c:p} holds]", "Clan {1} fought off the siege in {2} min and stays home. Attackers may collect their ladders.", //
				"{1} keeps the keys", "[{c:p}: ]{2} min of siege, same owner, clan {1}. The gates could use some work, though."));
		group("siege", "[{c:p}: ]{1}, как и раньше", "[{c:p}: ]{1}, as before");
		rule("legend_siege", "siege", 70, "Замок остался за стражей, бой шёл (\\d+) мин\\.", "The castle stayed with the guards, (\\d+) min of fighting\\.", //
			lines("[Стража {g:p} не пустила]", "Осада кончилась ничем: {1} мин. боя, и замок по-прежнему ничей. Стражникам выписали отгул."), //
			lines("[The guards of {c:p} said no]", "The siege came to nothing: {1} min of fighting and the castle is still nobody's."));
		group("siege", "[{c:p}: ]стража, как и раньше", "[{c:p}: ]the guards, as before");
		rule("siege_taken", "siege", 96, "Клан {C} взял печать замка (.+?)!", "Clan (\\S+) took the seal of (.+?) Castle!", //
			lines("У {g:2} новый хозяин", "Печать поставлена: замок взял клан {1}. Поздравления, прошения и счета за ворота просят слать туда же.", //
				"{1} берёт {c:2}", "Клан {1} дошёл до печати, и спорить с этим теперь можно только осадой."), //
			lines("{c:2} has a new lord", "The seal is set: clan {1} took the castle. Send congratulations and gate repair bills there.", //
				"{1} takes {c:2}", "Clan {1} reached the seal. Objections are accepted in the form of a siege."));
		group("siege", "{c:2}: {1}", "{c:2}: {1}");
		rule("siege_taken", "fort", 80, "Клан {C} взял форт (.+?)!", "Clan (\\S+) took (.+?) Fortress!", //
			lines("Форт {2} взят", "Флаг над фортом поднял клан {1}. Замок поменьше, зато ворота ближе.", //
				"{1} забирает форт", "Форт {2} сменил вывеску: теперь там клан {1}."), //
			lines("{2} Fortress falls", "Clan {1} raised its flag over the fortress. Smaller than a castle, but closer to the gate.", //
				"{1} takes a fortress", "{2} Fortress has a new sign on the door: clan {1}."));
		group("fort", "{2} — {1}", "{2} — {1}");
		rule("siege_end", "siege", 60, "Осада замка (.+?) кончилась: замок за кланом (.+?)\\.", "The siege of (.+?) is over: the castle stays with (.+?)\\.", //
			lines("{c:1}: осада кончилась", "Пыль осела, замок держит {2}. Лестницы сдают на дрова.", //
				"Тихо у {g:1}", "Осада позади. В замке {2}, у стен — тишина и чужие стрелы."), //
			lines("{c:1}: the siege is over", "The dust has settled, the castle stays with {2}.", //
				"Quiet at {c:1}", "The siege is behind us. The castle: {2}. The walls: full of arrows."));
		group("siege", "{c:1}: {2}", "{c:1}: {2}");
		rule("siege_end", "fort", 58, "Бой за форт (.+?) кончился: он остался у (?:клана )?(.+?)\\.", "The battle for (.+?) Fortress is over: it stays with (?:the )?(.+?)\\.", //
			lines("Форт {1} устоял", "Бой кончился, а хозяева прежние: {2}. Штурмующие уносят домой опыт."), //
			lines("{1} Fortress holds", "The battle is over and nothing changed: {2} still there. The attackers take home the experience."));
		rule("siege_start", "siege", 55, "Началась осада замка (.+?): (.+) против: (.+?)\\.", "The siege of (.+?) has begun: (.+) against (.+?)\\.", //
			lines("Осада: {c:1}", "Под стенами собрались {2}. На стенах — {3}. Торговцев просят убрать лотки.", //
				"{c:1} в осаде", "Нападают: {2}. Держит оборону: {3}. Зрителям лучше постоять подальше."), //
			lines("Siege: {c:1}", "At the walls: {2}. On the walls: {3}. Vendors, please move your stalls.", //
				"{c:1} under siege", "Attacking: {2}. Defending: {3}. Spectators should stand well back."));
		rule("siege_start", "fort", 48, "Начался бой за форт (.+?): (.+) против: (.+?)\\.", "The battle for (.+?) Fortress has begun: (.+) against (.+?)\\.", //
			lines("Бой за форт {1}", "Штурмуют {2}, обороняются {3}. Кто устанет первым, сообщим отдельно."), //
			lines("Battle for {1} Fortress", "Attacking: {2}. Defending: {3}. We will report who gets tired first."));
		rule("siege_register", "siege", 44, "Клан (\\S+) идёт на замок (.+?): осада (.+?)\\.", "Clan (\\S+) will attack (.+?) Castle on (.+?)\\.", //
			lines("{1} точит мечи на {c:2}", "Заявка подана: клан {1} идёт на замок. Осада {3}, билеты не продаются.", //
				"{c:2}: ждут гостей", "Клан {1} записался на осаду. Начало {3}. Хозяевам пора пересчитать стрелы."), //
			lines("{1} eyes {c:2}", "The claim is filed: clan {1} marches on the castle. The siege is on {3}, no tickets required.", //
				"{c:2} expects guests", "Clan {1} signed up for the siege on {3}. Time to count the arrows."));
		group("siege_plan", "{1} на {c:2}, {3}", "{1} at {c:2}, {3}");
		rule("siege_register", "siege", 42, "Клан (\\S+) идёт с союзником (\\S+) на замок (.+?): осада (.+?)\\.", "Clan (\\S+) joins its ally (\\S+) at (.+?) Castle on (.+?)\\.", //
			lines("На {c:3} вдвоём", "К осаде {4} клан {2} зовёт союзника: рядом встанет клан {1}. Вдвоём и лестницу нести легче."), //
			lines("Two against {c:3}", "For the siege on {4} clan {2} brings an ally, clan {1}. Ladders are easier to carry together."));
		rule("siege_register", "fort", 38, "Клан (\\S+) идёт на форт (.+?), бой (?:в )?(.+?)\\.", "Clan (\\S+) goes for (.+?) Fortress, the battle is at (.+?)\\.", //
			lines("{1} идёт на форт", "Цель — форт {2}, начало {3}. Повстанцам советуют доесть ужин пораньше."), //
			lines("{1} marches on a fortress", "The target is {2} Fortress, the battle is at {3}. The rebels should eat dinner early."));
		group("fort_plan", "{1} на {2}", "{1} at {2}");

		// ---------- Охота ----------
		rule("epic_killed", "epic", 95, "Эпик (.+?) \\((\\d+)\\) повержен: {WHO}\\.?", "Epic boss (.+?) \\((\\d+)\\) defeated by {WHO}\\.?", //
			lines("На {1} нашлась управа", "{At}конец эпику {2}-го уровня. Во главе охоты — {3}[, всего бойцов: {4}]. Свидетели до сих пор говорят шёпотом.", //
				"Минус {1}", "{1}, {2}-й уровень, больше никого не пугает. Спасибо говорите {3}[ и компании, их было {4}].", //
				"{3} против {1}", "Счёт в пользу {3}[: отряд в {4} бойцов справился]. Эпик {2}-го уровня просит тайм-аут до респа."), //
			lines("{1} meets its match", "{At}a level {2} epic boss is down. Leading the hunt: {3}[, fighters: {4}]. Witnesses still whisper.", //
				"No more {1}", "{1}, level {2}, scares nobody any more. Thank {3}[ and company, {4} of them].", //
				"{3} versus {1}", "The score favours {3}[: a party of {4} did it]. The level {2} epic asks for a time-out until respawn."));
		group("epic", "{1} — {3}", "{1} — {3}");
		rule("legend_epic", "epic", 72, "Рейд лёг, (.+) остался жив: (\\d+)% HP\\.", "The raid failed, (.+) survived with (\\d+)% HP\\.", //
			lines("{1} остаётся при своём", "{At}рейд лёг. У эпика осталось {2} % здоровья, у рейда — только впечатления.", //
				"Рейд лёг", "{1} отбился: {2} % HP в запасе. Павшие спорят, кто агрнул."), //
			lines("{1} stands", "{At}the raid wiped. The epic has {2}% HP left, the raid has only memories.", //
				"The raid wiped", "{1} survived with {2}% HP to spare. The fallen are arguing about aggro."));
		rule("raid_killed", "raid", 62, "Рейд-босс (.+?) \\((\\d+)\\) убит: {WHO}", "Raid boss (.+?) \\((\\d+)\\) killed by {WHO}", //
			lines("Минус рейд-босс", "{At}{1}, {2}-й уровень, больше не хозяйничает. Дело рук {3}[ и отряда, всего их {4}].", //
				"{1}: приём окончен", "Рейд-босс {2}-го уровня отправлен на респ. Отметился {3}[ с отрядом, бойцов {4}]. Очередь может расходиться.", //
				"{3} приходит за дропом", "За дропом — и за {1}. Рейд-босс {2}-го уровня повержен{at}[, хватило отряда в {4}]."), //
			lines("One raid boss fewer", "{At}{1}, level {2}, is no longer in charge. The work of {3}[ and a party of {4}].", //
				"{1}: closed", "The level {2} raid boss was sent to respawn by {3}[ and a party of {4}]. The queue may disperse.", //
				"{3} came for the drop", "For the drop, and for {1}. The level {2} raid boss is down{at}[, a party of {4} was enough]."));
		group("raid", "{1} ({2}) — {3}", "{1} ({2}) — {3}");
		rule("raid_killed", "raid", 47, "Пешки {N} и {N} не поделили РБ (.+?) \\((\\d+) ур\\.\\) у (.+)", "Pawn parties of {N} and {N} are fighting over raid boss (.+?) \\(lvl (\\d+)\\) at (.+)", //
			lines("Один босс на двоих", "Отряды {1} и {2} сошлись у рейд-босса: {3}, {4}-й уровень. Делиться не стали. Место: {5}."), //
			lines("One boss for two", "The parties of {1} and {2} met at {3}, level {4}. Sharing was not discussed. Place: {5}."));
		group("raid_share", "{1} и {2} — {3}", "{1} and {2} — {3}");
		rule("raid_killed", "raid", 52, "Пешки {N} отбили РБ (.+?) \\((\\d+) ур\\.\\) у пешек {N}", "{N}'s pawn party took raid boss (.+?) \\(lvl (\\d+)\\) from {N}'s pawns", //
			lines("Чужой босс вкуснее", "Отряд {1} уводит рейд-босса из-под носа у отряда {4}. Предмет спора: {2}, {3}-й уровень."), //
			lines("Stolen bosses taste better", "The party of {1} took {2}, level {3}, right from under the nose of {4}'s party."));
		rule("raid_killed", "raid", 34, "Пешки {N} \\((\\d+)\\) караулят респ РБ (.+?) \\((\\d+) ур\\.\\) у (.+)", "{N}'s pawn party \\((\\d+)\\) is camping the respawn of raid boss (.+?) \\(lvl (\\d+)\\) at (.+)", //
			lines("Ждут респа", "{1} и отряд, всего {2}, сторожат место, где встанет {3}, {4}-й уровень. Адрес: {5}."), //
			lines("Waiting for the respawn", "{1} and a party of {2} are guarding the spot of {3}, level {4}. The address: {5}."));
		group("raid_wait", "{1} — {3}", "{1} — {3}");
		small("super_killed", "raid", 32, "Суперчемпион (.+?) \\((\\d+)\\) убит: {WHO}", "Super champion (.+?) \\((\\d+)\\) killed by {WHO}", "{3} валит суперчемпиона {1}", "{3} downs super champion {1}", //
			lines("Чемпион среди мобов", "{1}, {2}-й уровень, считал себя особенным. {3} придерживается другого мнения.", //
				"Титул не помог", "Суперчемпион {1}, {2}-й уровень, повержен{at}. Пояс чемпиона — у {3}."), //
			lines("A champion among mobs", "{1}, level {2}, thought it was special. {3} disagreed.", //
				"The title did not help", "Super champion {1}, level {2}, is down{at}. The belt goes to {3}."));
		group("super", "{1} — {3}", "{1} — {3}");
		small("super_killed", "raid", 30, "Пешки убили суперчемпионов: (\\d+), последний — (.+?) \\((\\d+)\\)", "Pawns killed (\\d+) super champions, the last one (.+?) \\((\\d+)\\)", "суперчемпионов повержено: {1}", "super champions down: {1}", //
			lines("Чемпионов поубавилось", "Повержено суперчемпионов: {1}. Последним в списке — {2}, {3}-й уровень."), //
			lines("Fewer champions", "Super champions down: {1}. The last on the list is {2}, level {3}."));
		rule("epic_spawned", "epic", 50, "Эпик (.+?) \\((\\d+)\\) появился", "Epic boss (.+?) \\((\\d+)\\) has appeared", //
			lines("{1} снова на месте", "Эпик {2}-го уровня вернулся на рабочее место. Желающих проверить просят написать завещание.", //
				"{1} проснулся", "Эпик {2}-го уровня опять в мире. Соседям советуют не шуметь."), //
			lines("{1} is back", "The level {2} epic boss returned to work. Those willing to check should leave a will.", //
				"{1} is awake", "The level {2} epic boss is in the world again. Neighbours, keep it down."));
		rule("epic_raid", "epic", 49, "Пешки {N} \\((\\d+)\\) собирают рейд на эпика (.+?) \\((\\d+) ур\\.\\) у (.+?) и ждут живых", "{N}'s pawn party \\((\\d+)\\) is gathering an epic raid on (.+?) \\(lvl (\\d+)\\) at (.+?) and waiting for real players", //
			lines("Собирают на {3}", "{1} поднимает рейд на эпика {4}-го уровня, в отряде уже {2}. Сбор: {5}. Смелых берут, осторожных тоже."), //
			lines("A raid on {3}", "{1} is raising a raid on the level {4} epic, {2} in the party so far. Meeting point: {5}."));
		rule("epic_raid", "epic", 54, "Рейд пешек {N} на эпика (.+?) не удался: у босса (\\d+)% HP.*", "{N}'s pawn raid on epic (.+?) failed: the boss has (\\d+)% HP.*", //
			lines("{2} отбился", "Рейд под началом {1} вернулся без трофеев: у эпика осталось {3} % здоровья. Почти не считается."), //
			lines("{2} fought back", "The raid led by {1} came back without trophies: the epic has {3}% HP left. Almost does not count."));

		// ---------- Кланы ----------
		rule("clan", "clan", 48, "{N} \\(пешка, (\\d+)\\) основала? клан «{C}»", "{N} \\(pawn, (\\d+)\\) founded clan (\\S+)", //
			lines("В мире новый клан", "{1}, {2}-й уровень, поднимает знамя клана {3}. Вакансии открыты, печеньки обсуждаются.", //
				"Знакомьтесь: {3}", "Клан основан, глава — {1}, {2}-й уровень. До замка ещё далеко, но название уже есть."), //
			lines("A new clan", "{1}, level {2}, raises the banner of clan {3}. Vacancies are open.", //
				"Meet {3}", "The clan is founded, the leader is {1}, level {2}. No castle yet, but the name is there."));
		group("clan_new", "{3} (глава {1})", "{3} (leader {1})");
		rule("clan", "clan", 40, "Клан пешек «{C}» — (\\d+)-й уровень", "Pawn clan (\\S+) reached level (\\d+)", //
			lines("{1} растёт", "Клан {1} взял {2}-й уровень. Знамя то же, гонора прибавилось.", //
				"{1}: уровень {2}", "Клановый зал аплодирует: у {1} новый уровень, {2}-й."), //
			lines("{1} is growing", "Clan {1} reached level {2}. Same banner, more swagger.", //
				"{1}: level {2}", "Applause in the clan hall: {1} is now level {2}."));
		group("clan_level", "{1} — {2}-й", "{1} — {2}");
		rule("clan", "clan", 50, "Клан (?:пешек )?«{C}» (?:распался|развалился): (.+)", "(?:Pawn clan|Clan) (\\S+) fell apart: (.+)", //
			lines("Клана {1} больше нет", "Знамя спущено. Причина: {2}. Кто забрал сервиз, выясняется.", //
				"{1}: конец истории", "Клан распался. Официальная причина: {2}."), //
			lines("Clan {1} is no more", "The banner is down. The reason: {2}.", //
				"{1}: the end", "The clan fell apart. The official reason: {2}."));
		group("clan_gone", "{1}", "{1}");
		rule("clan", "clan", 46, "Клан пешек «{C}» получил кланхолл (.+)", "Pawn clan (\\S+) acquired clan hall (.+)", //
			lines("Новоселье у {1}", "Клан {1} получает кланхолл {2}. Соседей просят не жаловаться на бафы по ночам."), //
			lines("{1} moves in", "Clan {1} acquired {2}. Neighbours should get used to buffs at night."));
		rule("clan", "clan", 45, "Клан пешек «{C}» потерял кланхолл (.+?): нечем платить", "Pawn clan (\\S+) lost clan hall (.+?): could not pay the fee", //
			lines("{1} съезжает", "Кланхолл {2} освобождается: клану {1} нечем платить. Казначей в отпуске."), //
			lines("{1} moves out", "{2} is vacant again: clan {1} could not pay the fee."));
		rule("clan", "clan", 38, "Клан пешек «{C}» открыл (.+?) «(.+)»", "Pawn clan (\\S+) opened (.+) (\\S+)", //
			lines("{1} расширяется", "Клан открывает {2} «{3}». Новобранцев просят вытирать ноги у входа.", //
				"Пополнение у {1}", "Теперь в клане есть своё подразделение: «{3}». Объявлен набор тех, кто умеет держать строй."), //
			lines("{1} is expanding", "The clan opened {2} {3}. Recruits, please wipe your feet at the door.", //
				"New blood for {1}", "The clan has a new unit now: {3}. Those who can hold a line are welcome."));
		group("clan_unit", "{1}", "{1}");
		rule("clan", "clan", 57, "Переворот в клане «{C}»: {N} сместила? (\\S+)", "Coup in clan (\\S+): {N} overthrew (\\S+)", //
			lines("Переворот в {1}", "{2} теперь глава, {3} — уже нет. Клан делает вид, что так и было задумано."), //
			lines("Coup in {1}", "{2} is the leader now, {3} is not. The clan pretends this was the plan."));
		rule("clan", "clan", 56, "Раскол в клане «{C}»: {N} уш(?:ла|ёл) и основала? «{C}», за ним ушло (\\d+)", "Split in clan (\\S+): {N} left and took (\\d+) along to found (\\S+)", //
			lines("Раскол в {1}", "{2} уходит из клана и начинает своё дело. Делёж казны проходит шумно."), //
			lines("Split in {1}", "{2} leaves the clan to start a new one. Dividing the treasury is loud."));
		rule("clan", "clan", 43, "Кланы «{C}» и «{C}» заключили союз «{C}»", "Clans (\\S+) and (\\S+) formed alliance (\\S+)", //
			lines("Союз {3}", "{1} и {2} теперь заодно. Кто платит за общие соски, договорятся позже."), //
			lines("Alliance {3}", "{1} and {2} are together now. Who pays for the shots will be settled later."));
		group("clan_ally", "{3}: {1} и {2}", "{3}: {1} and {2}");
		rule("clan_war", "war", 68, "Клан «{C}» объявил войну клану(?: игрока)? «{C}»", "Clan (\\S+) declared war on (?:player )?clan (\\S+)", //
			lines("{1} против {2}", "Клан {1} объявляет войну клану {2}. Дипломаты разводят руками, кузнецы потирают свои.", //
				"Война объявлена", "{1} и {2} будут выяснять отношения мечом. Прохожим советуют смотреть на теги над головами."), //
			lines("{1} versus {2}", "Clan {1} declared war on clan {2}. Diplomats shrug, blacksmiths rejoice.", //
				"War is declared", "{1} and {2} will settle it with swords. Passers-by should watch the clan tags."));
		group("war_start", "{1} — {2}", "{1} — {2}");
		rule("clan_war", "war", 66, "Клан «{C}» принял войну клана игрока «{C}»", "Clan (\\S+) accepted the war declared by player clan (\\S+)", //
			lines("Вызов принят", "Клан {1} отвечает клану {2}: война так война. Обе стороны уверены, что правы."), //
			lines("Challenge accepted", "Clan {1} answers clan {2}: war it is. Both sides are sure they are right."));
		rule("clan_war", "war", 74, "Война клан(?:ов|а) «{C}» (?:и|с кланом игрока) «{C}» окончена: победил «{C}», (\\d+):(\\d+).*", "The war between clans? (\\S+) and (?:player clan )?(\\S+) is over: (\\S+) won, (\\d+):(\\d+).*", //
			lines("Победа за {3}", "Война {1} и {2} окончена со счётом {4}:{5}. Убитых воскресили, обиды остались.", //
				"{1} и {2}: занавес", "Счёт {4}:{5}, победитель — {3}. Проигравшие изучают статистику."), //
			lines("{3} wins the war", "The war between {1} and {2} is over, {4}:{5}. The dead were resurrected, the grudges stay.", //
				"{1} and {2}: curtain", "The score is {4}:{5}, the winner is {3}."));
		group("war_over", "{3} бьёт {l}, {4}:{5}", "{3} beat {l}, {4}:{5}");
		rule("clan_war", "war", 64, "Война клан(?:ов|а) «{C}» (?:и|с кланом игрока) «{C}» окончена: ничья, (\\d+):(\\d+).*", "The war between clans? (\\S+) and (?:player clan )?(\\S+) is over: a draw, (\\d+):(\\d+).*", //
			lines("Война без победителя", "{1} и {2} сложили оружие при счёте {3}:{4}. Каждый считает, что победил."), //
			lines("A war without a winner", "{1} and {2} laid down arms at {3}:{4}. Each believes they won."));
		group("war_over", "{1} и {2} вничью, {3}:{4}", "{1} and {2} drew, {3}:{4}");
		rule("clan_war", "war", 62, "Война кланов «{C}» и «{C}» окончена: клана «{C}» больше нет", "The war between clans (\\S+) and (\\S+) is over: clan (\\S+) is gone", //
			lines("Воевать больше не с кем", "Война {1} и {2} кончилась сама: клана {3} больше нет. Победителя объявлять не стали."), //
			lines("Nobody left to fight", "The war between {1} and {2} ended by itself: clan {3} is gone. No winner was announced."));
		group("war_over", "{1} и {2} — клана {3} больше нет", "{1} and {2}: clan {3} is gone");
		rule("clan_war", "war", 60, "Клан «{C}» вызвал клан «{C}» на дуэль: (\\d+) на \\d+, за воротами (.+)", "Clan (\\S+) challenged clan (\\S+) to a duel: (\\d+) on \\d+, outside (.+)", //
			lines("{1} бросает перчатку", "Клан {2} вызван на дуэль: {3} на {3}, за воротами {4}. Секунданты ищут место в тени."), //
			lines("{1} throws the glove", "Clan {2} is challenged to a duel, {3} on {3}, outside {4}."));
		group("clan_duel", "{1} зовёт {2}", "{1} calls {2}");
		rule("sevensigns", "seven", 38, "Семь печатей, цикл (\\d+): неделя соревнования.*", "Seven Signs, cycle (\\d+): competition week.*", //
			lines("Рассвет и Закат считают камни", "Семь печатей, цикл {1}: идёт неделя соревнования. Жрецы набирают сторонников, в городах принимают печатные камни.", //
				"Жрецы зовут к себе", "Открыта неделя соревнования, цикл {1}. Рассвет обещает победу, Закат обещает то же самое. Камни сдают в городах."), //
			lines("Dawn and Dusk count stones", "Seven Signs, cycle {1}: competition week. Priests recruit supporters, towns accept seal stones.", //
				"The priests are recruiting", "Competition week, cycle {1}. Dawn promises victory. So does Dusk. Seal stones are accepted in towns."));
		rule("sevensigns", "seven", 53, "Семь печатей, цикл (\\d+): победил (Рассвет|Закат); (.+)", "Seven Signs, cycle (\\d+): winner: (Dawn|Dusk); (.+)", //
			lines("{2} победил", "Цикл {1} окончен. {3}."), //
			lines("{2} wins", "Cycle {1} is over. {3}."));
		rule("sevensigns", "seven", 41, "Семь печатей, цикл (\\d+): ничья.*", "Seven Signs, cycle (\\d+): a draw.*", //
			lines("Печати остались ничьи", "Цикл {1} кончился ничьей: печатных камней никто не сдал. Маммон не придёт."), //
			lines("Nobody owns the seals", "Cycle {1} ended in a draw: nobody turned in any seal stones. Mammon will not come."));

		// ---------- События ----------
		rule("pvp_result", "duel", 42, "Дуэль: (?:игрок )?{N} \\((?:пешка, )?(\\d+)\\) победила? (?:игрока )?{N} \\((?:пешка, )?(\\d+)\\)", "Duel: (?:player )?{N} \\((?:pawn, )?(\\d+)\\) beat (?:player )?{N} \\((?:pawn, )?(\\d+)\\)", //
			lines("{1} побеждает на дуэли", "{At}{1}, {2}-й уровень, против {3}, {4}-й уровень. Судьи не понадобились: {3} на лопатках.", //
				"{1} против {3}", "Дуэль{at} кончилась победой {1}. Уровни бойцов: {2} и {4}. Реванш {3} пока обдумывает.", //
				"Один на один", "{At}{1} и {3} вышли на дуэль. Стоять остаётся {1}. Уровни: {2} и {4}, гордость не измеряли."), //
			lines("{1} wins the duel", "{At}{1}, level {2}, against {3}, level {4}. No judges needed: {3} is on the ground.", //
				"{1} versus {3}", "The duel{at} goes to {1}. Levels: {2} and {4}. {3} is thinking about a rematch.", //
				"One on one", "{At}{1} and {3} had a duel. The one standing is {1}. Levels: {2} and {4}, egos were not measured."));
		group("duel", "{1} бьёт {3}", "{1} beat {3}");
		rule("pvp_result", "event", 51, "(TvT|CtF): победили (синие|красные) (\\d+):(\\d+)(?:, лучший — {N} \\(убийств: (\\d+)\\))?, участников (\\d+)", "(TvT|CtF): (blue|red) won (\\d+):(\\d+)(?:, best: {N} \\(kills: (\\d+)\\))?, participants: (\\d+)", //
			lines("{t:2} празднуют победу", "{1} кончился со счётом {3}:{4}.[ Лучше всех — {5}, убийств: {6}.] Участников было {7}, оправданий больше.", //
				"{1}: {3}:{4}", "Победили {T:2}.[ Герой вечера — {5}, на счету убийств: {6}.] На арену выходило бойцов: {7}."), //
			lines("{t:2} celebrates", "{1} ended {3}:{4}.[ The best was {5} with {6} kills.] Participants: {7}, excuses: more.", //
				"{1}: {3}:{4}", "The {T:2} team won.[ The hero of the night is {5}, kills: {6}.] Fighters in the arena: {7}."));
		group("arena", "{1} — {T:2}, {3}:{4}", "{1}: {T:2}, {3}:{4}");
		rule("pvp_result", "event", 46, "(TvT|CtF): ничья (\\d+):(\\d+)(?:, лучший — {N} \\(убийств: (\\d+)\\))?, участников (\\d+)", "(TvT|CtF): draw (\\d+):(\\d+)(?:, best: {N} \\(kills: (\\d+)\\))?, participants: (\\d+)", //
			lines("{1}: ничья", "Счёт {2}:{3}, обе команды уверены в моральной победе.[ Лучше всех — {4}, убийств: {5}.] Участников: {6}."), //
			lines("{1}: a draw", "{2}:{3}, and both teams claim a moral victory.[ The best was {4} with {5} kills.] Participants: {6}."));
		group("arena", "{1} — ничья, {2}:{3}", "{1}: a draw, {2}:{3}");
		rule("pvp_result", "event", 51, "Deathmatch: победил {N} \\(убийств: (\\d+)\\), участников (\\d+)", "Deathmatch: winner {N} \\(kills: (\\d+)\\), participants: (\\d+)", //
			lines("{1}: один против всех", "Deathmatch за {1}. Убийств: {2}, участников: {3}, друзей на арене: ноль."), //
			lines("{1} against everyone", "Deathmatch goes to {1}. Kills: {2}, participants: {3}, friends in the arena: none."));
		group("arena", "Deathmatch — {1}", "Deathmatch: {1}");
		rule("pvp_result", "war", 63, "Дуэль кланов: «{C}» победил «{C}» за воротами (.+)", "Clan duel: (\\S+) beat (\\S+) outside (.+)", //
			lines("{1} бьёт {2}", "Дуэль кланов за воротами {3} кончилась. Победитель — {1}. {2} требует пересчитать упавших."), //
			lines("{1} beats {2}", "The clan duel outside {3} is over. The winner is {1}. {2} demands a recount."));
		group("clan_beat", "{1} бьёт {2}", "{1} beat {2}");
		rule("pvp_result", "war", 55, "Дуэль кланов «{C}» и «{C}» кончилась вничью", "The duel of clans (\\S+) and (\\S+) ended in a draw", //
			lines("{1} и {2}: ничья", "Кланы вышли стенка на стенку, а победителя нет. Обе стенки требуют реванша."), //
			lines("{1} and {2}: a draw", "Two clans fought wall to wall and nobody won. Both walls want a rematch."));
		rule("pk", "wanted", 58, "За голову ПК {N} назначена награда: начал (.+), (\\S+) аден", "There is a bounty on PK {N} now: started by (.+) with (\\S+) adena", //
			lines("Разыскивается: {1}", "За голову {1} назначена награда. Первый взнос — {n:3} адены от {2}. Копилка открыта."), //
			lines("Wanted: {1}", "There is a bounty on {1}. The first {n:3} adena came from {2}. The jar is open."));
		group("bounty", "{1} — {n:3}", "{1} — {n:3}");
		rule("pk", "wanted", 65, "Награда за голову ПК {N} — (\\S+) аден — достаётся: (.+)", "The bounty on PK {N}, (\\S+) adena, goes to (.+)", //
			lines("{1}: награда выплачена", "Охота окончена. {n:2} адены за голову {1} достаётся: {3}.", //
				"Справедливость: {n:2}", "Столько адены стоила голова {1}. Получает: {3}."), //
			lines("{1}: the bounty is paid", "The hunt is over. {n:2} adena for {1} goes to {3}.", //
				"Justice: {n:2}", "That is what {1} was worth in adena. Paid to: {3}."));
		rule("pk", "wanted", 56, "ПК {N} \\((\\d+)\\) получил по заслугам: (?:пешка|игрок) {N} \\((\\d+)\\)", "PK {N} \\((\\d+)\\) got what was coming: killed by (?:pawn|player) {N} \\((\\d+)\\)", //
			lines("{1}: допрыгались", "ПК {2}-го уровня получает по заслугам. Правосудие вершит {3}, {4}-й уровень.", //
				"Правосудие от {3}", "ПК {1}, {2}-й уровень, больше никого не режет{at}. По крайней мере, до следующего раза."), //
			lines("{1} had it coming", "The level {2} PK got what was coming. Justice was served by {3}, level {4}.", //
				"Justice by {3}", "PK {1}, level {2}, is not killing anyone{at}. Until next time, at least."));
		group("justice", "{3} против {1}", "{3} against {1}");
		rule("pk", "wanted", 55, "ПК: {N} \\((\\d+)\\) убивает {N} \\((\\d+)\\)", "PK: {N} \\((\\d+)\\) kills {N} \\((\\d+)\\)", //
			lines("Осторожно: {1}", "{At}ПК {1}, {2}-й уровень. Жертва — {3}, {4}-й уровень. Гуляйте парами.", //
				"Красное имя", "{3}, {4}-й уровень, — жертва ПК{at}. Приметы нападавшего: {1}, {2}-й уровень."), //
			lines("Beware of {1}", "{At}PK {1}, level {2}. The victim is {3}, level {4}. Walk in pairs.", //
				"Red name", "{3}, level {4}, fell to a PK{at}. The suspect: {1}, level {2}."));
		group("murder", "{3} от руки {1}", "{3} by {1}");
		rule("pk", "duel", 54, "Кровь за кровь: {N} \\(пешка, (\\d+)\\) отомстила? игроку {N} \\((\\d+)\\).*", "Blood for blood: {N} \\(pawn, (\\d+)\\) took revenge on player {N} \\((\\d+)\\).*", //
			lines("Кровь за кровь", "{1}, {2}-й уровень, ничего не забывает: {3}, {4}-й уровень, получает сдачу{at}."), //
			lines("Blood for blood", "{1}, level {2}, forgets nothing: {3}, level {4}, got it back{at}."));
		rule("pk", "wanted", 59, "{N} подобрал проклятое оружие", "{N} picked up a cursed weapon", //
			lines("Проклятое оружие в мире", "Теперь оно у {1}. Находку просят не хвалить и близко не подходить."), //
			lines("A cursed weapon is loose", "{1} has it now. Please do not admire it up close."));
		group("cursed", "{1}", "{1}");
		rule("elpies", "event", 36, "Нашествие эльпи", "Elpy invasion", //
			lines("Нашествие эльпи", "{At}пушистых столько, что не видно травы. Аллергиков просят переждать в таверне.", //
				"Они повсюду", "Эльпи вышли толпой{at}. Мирные, вкусные и очень медленные."), //
			lines("Elpy invasion", "{At}there are so many of them you cannot see the grass.", //
				"They are everywhere", "A crowd of elpies is out{at}. Peaceful, tasty and very slow."));
		rule("seasonal_start", "event", 47, "Началось событие (.+)", "Event started: (.+)", //
			lines("Праздник: {1}", "Событие началось. Успевайте, пока сувениры не кончились."), //
			lines("Festival: {1}", "The event has started. Hurry while the souvenirs last."));
		rule("seasonal_end", "event", 33, "Кончилось событие (.+)", "Event ended: (.+)", //
			lines("{1}: разбирают шатры", "Событие кончилось. Кто не успел, тот ждёт следующего."), //
			lines("{1}: the tents are down", "The event is over. Those who missed it wait for the next one."));
		rule("legend_hero", "record", 78, "{N} — герой Олимпиады, (\\d+)-й раз\\.", "{N} is a hero of the Olympiad, time (\\d+)\\.", //
			lines("{1} — герой Олимпиады", "Сияние видно из соседнего города. По счёту это геройство {2}-е."), //
			lines("{1} is a hero", "The glow is visible from the next town. Heroic seasons so far: {2}."));
		group("hero", "{1}", "{1}");
		rule("legend_record", "enchant", 64, "Лучшая заточка: {N}, (.+) \\+(\\d+)\\. Прежний: \\1, (\\d+)\\.", "The best enchant: {N}, (.+) \\+(\\d+)\\. The previous one: \\1, (\\d+)\\.", //
			lines("{1} против {1}", "Побит собственный рекорд заточки: {2} +{3}, а было +{4}. Соперники листают цены на свитки.", //
				"Рекорд заточки: +{3}", "{1} обходит прошлую запись, и тоже свою: +{4}. Вещь, что всё это терпит, — {2}."), //
			lines("{1} versus {1}", "Beat their own enchant record: {2} +{3}, up from +{4}. Rivals are checking scroll prices.", //
				"Enchant record: +{3}", "{1} beats the previous entry, also their own: +{4}. The item that puts up with it is {2}."));
		group("record", "{2} +{3} у {1}", "{2} +{3} of {1}");
		rule("legend_record", "enchant", 64, "Лучшая заточка: {N}, (.+) \\+(\\d+)\\. Прежний: (.+?), (\\d+)\\.", "The best enchant: {N}, (.+) \\+(\\d+)\\. The previous one: (.+?), (\\d+)\\.", //
			lines("Рекорд заточки: +{3}", "{1} и {2} +{3} вписаны в книгу рекордов. Прежняя запись: {4}, +{5}. Свитки в лавках косятся на покупателей.", //
				"+{3}, и не сломалось", "Лучшая заточка мира теперь у {1}: {2} +{3}. До сих пор первой строкой значилось: {4}, +{5}."), //
			lines("Enchant record: +{3}", "{1} and {2} +{3} are in the book of records. The previous entry: {4}, +{5}.", //
				"+{3} and still in one piece", "The best enchant in the world now belongs to {1}: {2} +{3}. It used to be {4}, +{5}."));
		group("record", "{2} +{3} у {1}", "{2} +{3} of {1}");
		rule("legend_record", "record", 63, "(.+)\\. Прежний: (.+?), (\\d+)\\.", "(.+)\\. The previous one: (.+?), (\\d+)\\.", //
			lines("Рекорд побит", "{s:1} Прежний рекорд — {2}, {n:3}. Книгу рекордов просят не вырывать друг у друга."), //
			lines("A record is broken", "{s:1} The previous record: {2}, {n:3}."));

		rule("tradition", "event", 41, "{N} зав(?:ела|ёл) еженедельную традицию: (.+?)\\. Первый раз (.+)", "{N} starts a weekly tradition, (.+?)\\. First time: (.+)", //
			lines("{1} собирает жителей", "Теперь каждую неделю {2}. Первый раз — {3}, приходить можно без приглашения.", //
				"Новая традиция", "{1} зовёт всех, и не один раз: {2}, еженедельно. Начало {3}."), //
			lines("{1} gathers the residents", "Every week from now on: {2}. First time: {3}, no invitation needed.", //
				"A new tradition", "{1} invites everyone, and not just once: {2}, weekly. It starts on {3}."));
		group("tradition_new", "{2} у {1}, {3}", "{2} by {1}, {3}");
		rule("tradition", "event", 40, "{N} зовёт на (.+?): (.+)", "{N} calls for (.+?): (.+)", //
			lines("{1} зовёт гостей", "Повод собраться: приглашают на {2}. Подробности: {3}.", //
				"Приглашение от {1}", "Всех ждут на {2}: {3}. Дресс-код — любой, лишь бы не красный ник."), //
			lines("{1} is inviting", "A reason to gather: {2}. Details: {3}.", //
				"An invitation from {1}", "Everyone is welcome to {2}: {3}. Any dress code but a red name."));
		group("tradition_call", "{2} у {1}, {3}", "{2} by {1}, {3}");
		rule("tradition", "event", 45, "(.+), собирала? {N}: победила? {N}(?:, прокачка ([\\d.]+)%)?, банк (\\d+) адены, участников (\\d+)\\. Следующая дата: (.+)", "(.+) by {N}: winner {N}(?:, level progress ([\\d.]+)%)?, bank (\\d+) adena, (\\d+) people\\. Next: (.+)", //
			lines("{3} забирает банк", "{1}: на кону было {n:5} адены, участников — {6}.[ Победная прокачка — {4} % уровня.] Кому не повезло, тем следующая дата: {7}."), //
			lines("{3} takes the bank", "{1}: {n:5} adena at stake, participants: {6}.[ The winning progress: {4}% of a level.] Better luck next time: {7}."));
		rule("tradition", "event", 41, "(.+), собирала? {N}: подарки по (\\d+) адены: (.+)\\. Следующая дата: (.+)", "(.+) by {N}: gifts of (\\d+) adena: (.+)\\. Next: (.+)", //
			lines("{2} раздаёт подарки", "По {n:3} адены получили: {4}. Остальным — улыбка хозяина и следующая дата: {5}."), //
			lines("{2} hands out gifts", "{n:3} adena each for {4}. The rest get a smile and the next date: {5}."));
		rule("tradition", "event", 39, "(.+), собирала? {N}: пришли (.+)\\. Следующая дата: (.+)", "(.+) by {N}: came: (.+)\\. Next: (.+)", //
			lines("Посидели у {2}", "{1} удалась. Пришли {3}. Снова собираются {4}."), //
			lines("An evening with {2}", "{1} went well. Guests: {3}. Next time: {4}."));
		rule("tradition", "event", 34, "(.+): народу не набралось\\. {N} попробует ещё раз (.+)", "(.+) did not happen: too few people\\. {N} will try again on (.+)", //
			lines("Никто не пришёл к {2}", "{1} не состоится: народу не набралось. Следующая попытка — {3}."), //
			lines("Nobody came to {2}", "{1} did not happen: too few people. The next try is on {3}."));

		// ---------- Жители ----------
		rule(MADE_UP, "quarrel", 46, "Ссора и мир: (\\S+) (\\S+) — (.+) = (.*)", "\\b\\B", //
			lines("{h:3}", "{At}{1} и {2} сцепились {w:3}. Помирились {4}. Редакция разочарована.", //
				"Мир вместо драки", "{1} и {2} поссорились{at} {w:3}. Свидетели только расселись, а стороны {4} пожали руки.", //
				"Погорячились", "Сначала {1} и {2} поругались{at} {w:3}. Помирились {4}. Газете нужны новости, а им, видите ли, нужен мир."), //
			lines("{h:3}", "{At}{1} and {2} clashed {w:3}. They made up {4}. The editors are disappointed.", //
				"Peace instead of a fight", "{1} and {2} fell out{at} {w:3}. The witnesses had barely sat down, and {4} it was over.", //
				"Heat of the moment", "First {1} and {2} quarrelled{at} {w:3}. They made up {4}. The paper needs news, and they, you see, need peace."));
		group("made_up", "{1} и {2}", "{1} and {2}");
		rule("quarrel", "quarrel", 44, "Ссора: {N} и {N} — (.+?)\\.?", "Quarrel: {N} and {N}, (.+?)\\.?", //
			lines("{h:3}", "{At}{1} и {2} сцепились {w:3}. О мире пока ничего не слышно.", //
				"{1} против {2}", "Не сошлись во мнениях{at}. Причина: {3}. Редакция сторон не занимает, но место в первом ряду держит.", //
				"Слово за слово", "{1} и {2} поссорились{at} {w:3}. Общих друзей просят не разливать чай."), //
			lines("{h:3}", "{At}{1} and {2} clashed {w:3}. No word of peace so far.", //
				"{1} versus {2}", "They could not agree{at}. The reason: {3}. The editors take no sides, only front-row seats.", //
				"One word led to another", "{1} and {2} fell out{at} {w:3}. Mutual friends, brace yourselves."));
		group("quarrel", "{1} и {2} {w:3}", "{1} and {2} {w:3}");
		rule("quarrel", "quarrel", 49, "Снова ссора: {N} и {N} — (.+) \\(уже (\\d+)-я\\)\\.?", "Another quarrel: {N} and {N}, (.+) \\((\\d+) so far\\)\\.?", //
			lines("{1} и {2}: раунд {4}", "{At}снова сцепились, на этот раз {w:3}. Ссора уже {4}-я, редакция завела под неё отдельную папку.", //
				"Опять эти двое", "{1} и {2} поругались{at} {w:3}. По нашему счёту, раз {4}-й. Ждём абонемент."), //
			lines("{1} and {2}: round {4}", "{At}they clashed again, this time {w:3}. Quarrel number {4}, we have a separate folder for it.", //
				"Those two again", "{1} and {2} quarrelled{at} {w:3}. By our count, time number {4}."));
		group("quarrel", "{1} и {2} {w:3}, раз {4}-й", "{1} and {2} {w:3}, time number {4}");
		rule("quarrel", "quarrel", 43, "(?:Снова махач|Махач): {N} набросил(?:ась|ся) на {N}", "(?:Another brawl|Brawl): {N} jumped {N}", //
			lines("Дошло до кулаков", "{At}{1} бросается на {2}. Слова, видимо, кончились раньше.", //
				"{1} идёт в атаку", "Мишень — {2}. Разговор{at} перешёл в драку без перерыва на рекламу."), //
			lines("It came to blows", "{At}{1} jumped {2}. Apparently they ran out of words.", //
				"{1} attacks", "The target is {2}. The conversation{at} turned into a fight."));
		group("brawl", "{1} на {2}", "{1} at {2}");
		rule("quarrel", "quarrel", 45, "Махач: {N} положила? {N}", "Brawl: {N} took down {N}", //
			lines("{1} укладывает {2}", "{At}спор решён: {1} стоит, {2} лежит. Аргументы были вескими.", //
				"Лежачего не бьют", "{2} на земле{at}, {1} отряхивает руки. Причину спора оба, кажется, уже забыли."), //
			lines("{1} floors {2}", "{At}the argument is settled: {1} is standing, {2} is not.", //
				"Down and out", "{2} is on the ground{at}, {1} is dusting off. Neither seems to remember what it was about."));
		group("brawl", "{1} кладёт {2}", "{1} floors {2}");
		rule("peace", "quarrel", 39, "Помирились: {N} и {N}", "{N} and {N} have made peace", //
			lines("{1} и {2}: мир", "Старая обида закрыта{at}. Кто первым подал руку, стороны не уточняют.", //
				"Мир, дружба", "{1} и {2} больше не враги. Редакция вычёркивает обоих из колонки происшествий."), //
			lines("{1} and {2}: peace", "The old grudge is settled{at}. Neither says who offered a hand first.", //
				"Friends again", "{1} and {2} are not enemies any more. We are striking both from the incident column."));
		group("peace", "{1} и {2}", "{1} and {2}");
		rule("drop_fight", "quarrel", 43, "{N} уш(?:ёл|ла) из пати, поругавшись с {N} из-за (.+)", "{N} left the party after a fight with {N} over (.+)", //
			lines("Не поделили дроп", "{1} хлопает дверью пати: вышла ссора с {2}. Яблоко раздора — {3}.", //
				"Минус один в пати", "{1} и {2} рассорились из-за дропа{at}. Предмет спора: {3}. Рандом передаёт привет."), //
			lines("A fight over the drop", "{1} slams the party door after a fight with {2}. The apple of discord: {3}.", //
				"One fewer in the party", "{1} and {2} fell out over the drop{at}. The item: {3}. Random sends its regards."));
		group("drop", "{1} и {2} из-за {3}", "{1} and {2} over {3}");
		rule("scam", "market", 45, "{N} кинул {N} в обмене на (\\d+) адены", "{N} scammed {N} out of (\\d+) adena in a trade", //
			lines("Обмен с подвохом", "{2} недосчитывается {n:3} адены после обмена с {1}. Пересчитывайте, пока окно открыто.", //
				"Осторожно, {1}", "После обмена у {2} стало меньше на {n:3} адены. Совет редакции: сначала считать, потом жать «ОК»."), //
			lines("A trade with a catch", "{2} is short {n:3} adena after a trade with {1}. Count it while the window is open.", //
				"Beware of {1}", "After the trade {2} is {n:3} adena poorer. Our advice: count first, click OK second."));
		group("scam", "{2} без {n:3} адены после {1}", "{2} lost {n:3} adena to {1}");
		rule("dream", "record", 47, "{N}: мечта сбылась — (.+)", "{N} fulfilled a dream: (.+)", //
			lines("Мечта сбылась", "{1} вычёркивает строку из списка желаний: {2}. Осталось придумать новую.", //
				"{1} у цели", "Мечта была одна: {2}. Теперь она сбылась, а что делать дальше, никто не предупредил."), //
			lines("A dream came true", "{1} crosses a line off the wish list: {2}. Time to think of a new one.", //
				"{1} made it", "There was one dream: {2}. Now it is done, and nobody said what comes next."));
		group("dream", "{1} — {2}", "{1} — {2}");
		rule("gone", "road", 31, "{N} \\(пешка\\) пропадает на (.+?): (.+)", "Pawn {N} will be away for (.+?): (.+)", //
			lines("{1} берёт паузу", "Отлучка на {2}. Причина: {3}. Спот просят не занимать.", //
				"Не теряйте: {1}", "В мире не будет {2}. Объяснение простое: {3}."), //
			lines("{1} takes a break", "Away for {2}. The reason: {3}. Please keep the spot.", //
				"Do not worry about {1}", "Away for {2}. The explanation is simple: {3}."));
		group("away", "{1} на {2}", "{1} for {2}");
		rule("gone", "road", 37, "{N} \\(пешка\\) пропала?: не заходит уже (\\d+)-й день", "Pawn {N} has gone missing: day (\\d+) without logging in", //
			lines("Кто видел {1}?", "{2}-й день без вестей. Встретите — передайте, что газета волнуется."), //
			lines("Has anyone seen {1}?", "Day {2} without a word. If you meet them, say the paper is worried."));
		group("missing", "{1}, {2}-й день", "{1}, day {2}");
		rule("gone", "enchant", 57, "{N} \\(пешка\\) сломала? (.+) \\+(\\d+) и бросила? игру", "Pawn {N} broke (.+) \\+(\\d+) and quit the game", //
			lines("Последняя заточка", "{1} остаётся без {2} +{3} и уходит из игры. Точильщики снимают шапки."), //
			lines("The last enchant", "{1} lost {2} +{3} and quit the game. Enchanters take off their hats."));
		rule("gone", "road", 47, "{N} \\(пешка\\) больше не играет: бросила? игру", "Pawn {N} has quit the game for good", //
			lines("Прощай, {1}", "{1} уходит из игры насовсем. Место у костра пока свободно."), //
			lines("Farewell, {1}", "{1} has left the game for good. The seat by the fire is free for now."));
		group("farewell", "{1}", "{1}");
		rule("back", "road", 35, "{N} \\(пешка\\) вернул(?:ась|ся): не было (\\d+) дн\\.", "Pawn {N} is back after (\\d+) days", //
			lines("С возвращением, {1}", "Дней без игры: {2}. Мобы за это время отдохнули, теперь их очередь волноваться."), //
			lines("Welcome back, {1}", "Days without the game: {2}. The mobs had a rest, now it is their turn to worry."));
		group("back", "{1}", "{1}");
		rule("left", "clan", 41, "{N} уш(?:ла|ёл) из клана «{C}»: поссорил(?:ась|ся) с {N}", "{N} left clan (\\S+) after a quarrel with {N}", //
			lines("{1} хлопает дверью", "Клан {2} теряет бойца. Причина — ссора с {3}."), //
			lines("{1} slams the door", "Clan {2} lost a member. The reason is a quarrel with {3}."));
		group("left", "{1} из {2}", "{1} from {2}");
		rule("world_offline", "first", 12, "Пока сервер был выключен \\((.+?)\\), пешки набрали уровней: (\\d+), дальше всех: (.+?)\\.?", "While the server was off \\((.+?)\\) pawns gained levels: (\\d+), furthest: (.+?)\\.?", //
			lines("Пока вас не было", "За {1} жители набрали уровней: {2}. Дальше всех: {3}."), //
			lines("While you were away", "In {1} the residents gained levels: {2}. The furthest: {3}."));
		small("level", "record", 30, "(?:Игрок )?{N}(?: \\(пешка\\))? достиг (\\d+)-го уровня", "(?:Player )?{N}(?: \\(pawn\\))? reached level (\\d+)", "{1} — {2}-й уровень", "{1}, level {2}", //
			lines("{1}: уровень {2}", "Ступенька взята{at}. Поздравления принимаются в любом канале чата.", //
				"Планка: {2}", "У {1} теперь {2}-й уровень. Редакция аплодирует стоя: стулья ещё не завезли.", //
				"{1} растёт", "Новый уровень — {2}-й. Старые доспехи жмут, новые кусаются ценой."), //
			lines("{1}: level {2}", "One more step is taken{at}. Congratulations are accepted in any chat channel.", //
				"The bar: {2}", "{1} is level {2} now. The editors give a standing ovation: no chairs yet.", //
				"{1} is growing", "The new level is {2}. The old armour is tight, the new one is pricey."));
		group("level", "{1}", "{1}");
		small("profession", "record", 28, "(?:Игрок )?{N}(?: \\(пешка\\))? стал (.+)", "(?:Player )?{N}(?: \\(pawn\\))? became (.+)", "{1} — теперь {2}", "{1} is {2} now", //
			lines("Новая профессия", "{1} отныне {2}. Визитки уже в печати.", //
				"{1} меняет профессию", "В трудовой книжке теперь {2}. Скиллы учатся, адена тает."), //
			lines("A new profession", "{1} is {2} from now on. The business cards are being printed.", //
				"{1} changes profession", "The new entry is {2}. Skills are being learned, adena is melting."));
		group("profession", "{1} — {2}", "{1} — {2}");
		small("enchant", "enchant", 26, "{N} заточила? (.+) на \\+(\\d+)", "{N} enchanted (.+) to \\+(\\d+)", "{1}: {2} +{3}", "{1}: {2} +{3}", //
			lines("Есть +{3}!", "{1} точит {2} до +{3}, и вещь цела. Соседи просят продать удачу.", //
				"Рука не дрогнула", "{2} у {1} теперь +{3}. Кузнец утверждает, что так и задумано."), //
			lines("It is +{3}!", "{1} enchanted {2} to +{3}, and it is still in one piece.", //
				"A steady hand", "{2} of {1} is now +{3}. The blacksmith claims it was the plan."));
		group("enchant", "{2} +{3} у {1}", "{2} +{3} of {1}");
		small("enchant", "enchant", 30, "{N} сломала? (.+) \\+(\\d+)(?: \\(уже (\\d+)-я за две недели\\))?", "{N} broke (.+) \\+(\\d+)(?: \\((\\d+) in two weeks\\))?", "{1}: прощай, {2} +{3}", "{1}: goodbye, {2} +{3}", //
			lines("Дзынь, и нет", "{2} +{3} больше не существует. Точильщик — {1}.[ Поломка за две недели уже {4}-я.] Кристаллы соболезнуют.", //
				"+{3} не покорилось", "{1} рискует ещё раз и остаётся без вещи: {2} +{3}.[ За две недели это поломка {4}-я.]"), //
			lines("Clink, and gone", "{2} +{3} is no more. The enchanter is {1}.[ Breaks in two weeks: {4}.] The crystals send condolences.", //
				"One scroll too many", "{1} took another risk and lost {2} +{3}.[ Breaks in two weeks: {4}.]"));
		group("broke", "{2} +{3} у {1}", "{2} +{3} of {1}");

		// ---------- Сводки ----------
		many("siege", 3, "Осад за день: {count}", "Кто теперь на стенах. {items}. Каменщики берут заказы на неделю вперёд.", "Sieges today: {count}", "Who holds the walls now. {items}. Masons are booked for a week.");
		many("fort", 2, "Фортов взято: {count}", "Новые вывески на воротах: {items}.", "Fortresses taken: {count}", "New signs on the gates: {items}.");
		many("siege_plan", 3, "Заявок на осаду: {count}", "Записались: {items}. Лестницы разбирают быстро.", "Siege claims: {count}", "Signed up: {items}. Ladders are going fast.");
		many("fort_plan", 2, "Заявок на форты: {count}", "Кто куда: {items}.", "Parties heading for fortresses: {count}", "Who goes where: {items}.");
		many("epic", 2, "Эпиков повержено: {count}", "Счёт за день: {items}. Чешуя подешевела.", "Epic bosses down: {count}", "The tally: {items}.");
		many("raid", 2, "Рейд-боссов меньше на {count}", "Кого не досчитались и кто приходил: {items}. На респ уже занимают очередь.", "Raid bosses down: {count}", "Who fell and who came: {items}. The respawn queue is forming.");
		many("raid_share", 2, "Боссов на всех не хватает", "Споров у рейд-боссов за день: {count}. Не поделили: {items}.", "Not enough bosses", "Disputes over raid bosses: {count}. {items}.");
		many("raid_wait", 2, "Очередь за рейд-боссами", "Ждут респа: {items}. Термос берите с собой.", "A queue for raid bosses", "Waiting for the respawn: {items}. Bring a thermos.");
		many("super", 2, "Суперчемпионов повержено: {count}", "Титул не помог: {items}.", "Super champions down: {count}", "The title did not help: {items}.");
		many("clan_new", 2, "Новых кланов: {count}", "Знамёна подняли {items}. Места под замки, впрочем, прежние.", "New clans: {count}", "Banners raised: {items}. The number of castles stays the same.");
		many("clan_level", 2, "Кланы растут: {count}", "Новые уровни: {items}. Портные расшивают знамёна.", "Clans are growing: {count}", "New levels: {items}. Banner makers are busy.");
		many("clan_gone", 2, "Кланов стало меньше на {count}", "Знамёна спустили {items}.", "Clans gone: {count}", "The banners are down: {items}.");
		many("clan_unit", 2, "Кланы набирают смену", "Свои подразделения открыли {items}. Новобранцам выдают метлу и напутствие.", "Clans train recruits", "New units opened by {items}. Recruits get a broom and good advice.");
		many("clan_ally", 2, "Новых союзов: {count}", "Руки пожали: {items}.", "New alliances: {count}", "Hands shaken: {items}.");
		many("war_start", 3, "Новых войн: {count}", "Вызов брошен: {items}. Кузнецы работают без выходных.", "New wars: {count}", "Challenges made: {items}. Blacksmiths work without days off.");
		many("war_over", 3, "Войн окончено: {count}", "{items}. Списки павших закрыты, списки обид открыты.", "Wars over: {count}", "{items}. The lists of the fallen are closed, the lists of grudges are open.");
		many("clan_duel", 2, "Кланы бросают перчатки", "Вызовов на дуэль: {count}. {items}.", "Clans throw gloves", "Challenges to a duel: {count}. {items}.");
		many("duel", 3, "Дуэлей за день: {count}", "{items}. Секунданты просят прибавки.", "Duels today: {count}", "{items}. The seconds ask for a raise.");
		many("arena", 2, "Боёв на арене: {count}", "{items}. Песок просят не выносить на сапогах.", "Arena fights: {count}", "{items}. Please do not carry the sand out on your boots.");
		many("clan_beat", 2, "Клановых дуэлей: {count}", "{items}. Проигравшие ссылаются на солнце в глаза.", "Clan duels: {count}", "{items}. The losers blame the sun.");
		many("bounty", 2, "Награды за голову: {count}", "Разыскиваются: {items} адены. Копилки открыты.", "Bounties: {count}", "Wanted: {items} adena. The jars are open.");
		many("justice", 2, "ПК получают сдачу", "Правосудие за день сработало {times}: {items}.", "PKs get it back", "Justice was served: {items}. Total: {count}.");
		many("murder", 2, "Осторожно: ПК на дорогах", "Жертв за день: {count}. {items}. По одному лучше не гулять.", "Beware: PKs on the roads", "Victims today: {count}. {items}. Better not to walk alone.");
		many("cursed", 2, "Проклятое оружие ходит по рукам", "За день его находили {times}: {items}. Хвалить находку не стоит, подходить к ней — тем более.", "Cursed weapons change hands", "Found today: {count}. {items}. Do not praise the find, and do not come near it.");
		many("hero", 2, "Героев Олимпиады: {count}", "Сияют {items}. Фонари в городах можно не зажигать.", "Heroes of the Olympiad: {count}", "Glowing: {items}. Towns may save on street lamps.");
		many("record", 2, "Рекорд заточки побит {times}", "По порядку, от лучшего: {items}. Книгу рекордов не успевают закрывать.", "The enchant record fell again", "Best first: {items}. The book of records stays open.");
		many("made_up", 2, "Поссорились и помирились", "{items}. Таких пар за день {count}, и редакция уже не знает, кому верить.", "Fell out and made up", "{items}. Such pairs today: {count}.");
		many("quarrel", 3, "Ссор за день: {count}", "{items}. Миротворцев просят не стесняться.", "Quarrels today: {count}", "{items}. Peacemakers, do not be shy.");
		many("brawl", 3, "Махачей за день: {count}", "{items}. Зелья здоровья подорожали.", "Brawls today: {count}", "{items}.");
		many("peace", 2, "Помирилось пар: {count}", "Больше не враги: {items}.", "Pairs who made peace: {count}", "Not enemies any more: {items}.");
		many("drop", 2, "Из-за дропа рассорились {times}", "{items}. Рандом от комментариев отказался.", "Fights over the drop: {count}", "{items}. Random declined to comment.");
		many("scam", 2, "Обманов при обмене: {count}", "{items}. Деньги любят счёт, особенно до кнопки «ОК».", "Trade scams: {count}", "{items}. Count before you click OK.");
		many("dream", 2, "Мечты сбываются: {count}", "Дождались своего: {items}. Списки желаний переписывают набело.", "Dreams come true: {count}", "They got what they wanted: {items}. New wish lists are being written.");
		many("away", 2, "Берут паузу: {count}", "Не теряйте: {items}. Споты просят поберечь.", "Taking a break: {count}", "Do not worry about them: {items}. Please keep their spots.");
		many("missing", 2, "Пропавших без вести: {count}", "Кого ждут: {items}. Газета волнуется.", "Missing: {count}", "We are waiting for {items}.");
		many("farewell", 2, "Ушли насовсем: {count}", "Больше не играют {items}.", "Gone for good: {count}", "They no longer play: {items}.");
		many("back", 2, "Вернулись: {count}", "Снова в мире {items}. Мобам пора волноваться.", "Back again: {count}", "In the world again: {items}. The mobs should worry.");
		many("left", 2, "Уходят из кланов: {count}", "Хлопнули дверью: {items}.", "Leaving clans: {count}", "Doors slammed: {items}.");
		many("tradition_new", 2, "Новых традиций: {count}", "Раз в неделю: {items}.", "New traditions: {count}", "Every week: {items}.");
		many("tradition_call", 2, "Куда зовут: {count}", "{items}.", "Invitations: {count}", "{items}.");
		many("level", 2, "Новые уровни", "{levels}.", "New levels", "{levels}.");
		many("profession", 2, "Новых профессий: {count}", "{items}. Учителя пьют чай с ромашкой.", "New professions: {count}", "{items}.");
		many("enchant", 2, "Удачных заточек: {count}", "Лучшие: {items}. Удачу взаймы не дают.", "Good enchants: {count}", "The best: {items}. Luck is not for rent.");
		many("broke", 2, "Сломано вещей: {count}", "Обиднее всего: {items}. Кристаллов в городе теперь много.", "Items broken: {count}", "The saddest: {items}. There are plenty of crystals in town now.");
	}

	/** Причина ссоры: как её пишет запись, «из-за чего» и заголовок. */
	private static final String[][] REASONS =
	{
		{ "убийство", "a kill", "из-за убийства", "over a kill", "Счёт открыт", "The score is open" },
		{ "нападение", "an attack", "из-за нападения", "over an attack", "Удар без объявления", "A blow without warning" },
		{ "отжатый моб", "a stolen mob", "из-за отжатого моба", "over a stolen mob", "Не поделили моба", "One mob for two" },
		{ "послал", "an insult", "из-за крепкого слова", "over a harsh word", "Слово не воробей", "Words were said" },
		{ "дроп", "a drop", "из-за дропа", "over a drop", "Не поделили дроп", "A fight over the drop" },
		{ "дуэль", "a duel", "из-за дуэли", "over a duel", "Дуэль не забыта", "The duel is not forgotten" },
		{ "обида", "a grudge", "из-за старой обиды", "over a grudge", "Старые счёты", "Old scores" },
	};

	/** Место: как его зовёт сервер, «где», «кто» и «чей» по-русски. Первые девять — замки и их города. */
	private static final String[][] PLACES =
	{
		{ "Gludio", "у Глудио", "Глудио", "Глудио" },
		{ "Dion", "у Диона", "Дион", "Диона" },
		{ "Giran", "у Гирана", "Гиран", "Гирана" },
		{ "Oren", "у Орена", "Орен", "Орена" },
		{ "Aden", "у Адена", "Аден", "Адена" },
		{ "Innadril", "у Иннадрила", "Иннадрил", "Иннадрила" },
		{ "Goddard", "у Годдарда", "Годдард", "Годдарда" },
		{ "Rune", "у Руны", "Руна", "Руны" },
		{ "Schuttgart", "у Шутгарта", "Шутгарт", "Шутгарта" },
		{ "Gludin", "у Глудина", "Глудин", "Глудина" },
		{ "Heine", "у Хейна", "Хейн", "Хейна" },
		{ "Floran", "у Флорана", "Флоран", "Флорана" },
		{ "Darkelven", "у Деревни тёмных эльфов", "Деревня тёмных эльфов", "Деревни тёмных эльфов" },
		{ "Dwarven", "у Деревни гномов", "Деревня гномов", "Деревни гномов" },
		{ "Elven", "у Деревни эльфов", "Деревня эльфов", "Деревни эльфов" },
		{ "Orc", "у Деревни орков", "Деревня орков", "Деревни орков" },
		{ "Hunters", "у Деревни охотников", "Деревня охотников", "Деревни охотников" },
		{ "Talking Island", "на Говорящем острове", "Говорящий остров", "Говорящего острова" },
		{ "Soul Island", "на Острове Душ", "Остров Душ", "Острова Душ" },
		{ "Giran Habor", "в Гавани Гирана", "Гавань Гирана", "Гавани Гирана" },
		{ "Neutral Zone", "в Нейтральной зоне", "Нейтральная зона", "Нейтральной зоны" },
		{ "Primeval Island", "на Первобытном острове", "Первобытный остров", "Первобытного острова" },
		{ "Coliseum", "у Колизея", "Колизей", "Колизея" },
	};
	private static final Map<String, String> PLACES_EN = Map.of("Giran Habor", "Giran Harbor", "Darkelven", "the Dark Elven Village", "Dwarven", "the Dwarven Village", "Elven", "the Elven Village", "Orc", "the Orc Village", "Hunters", "Hunters Village", "Neutral Zone", "the Neutral Zone", "Coliseum", "the Coliseum");

	/** Запись не узнана: печатается сухо, без заголовка, и передовицей становится последней. */
	private static final String[] PLAIN_ART = { "raid", "clan", "event", "first" };
	private static final int PLAIN_WEIGHT = 15;

	private PhantomHeraldStory()
	{
	}

	// ---------- Заметка ----------

	/** Записи номера — в заметки: ссора и примирение тех же двоих вместе, легенда вместе со своей записью. Слухи и интервью — отдельная рубрика, здесь их нет. */
	static List<Story> stories(Collection<Note> notes, boolean en)
	{
		final List<Note> rows = new ArrayList<>(notes.stream().filter(note -> !note.rumor() && (note.section() != PhantomHeraldModel.TALKS) && (note.section() != PhantomHeraldModel.RUMORS)).sorted(Comparator.comparingLong(Note::at).thenComparingInt(Note::id)).toList());
		final List<Draft> out = new ArrayList<>();
		for (Note legend : List.copyOf(rows))
		{
			if (legend.legend() > 0)
			{
				final List<Note> same = rows.stream().filter(note -> (note.legend() == 0) && (Math.abs(note.at() - legend.at()) <= SAME_EVENT) && sameEvent(note, legend)).toList();
				if (!same.isEmpty())
				{
					rows.removeAll(same);
					rows.remove(legend);
					final List<Note> from = new ArrayList<>(same);
					// Осада: итог с кланами — в легенде. Остальное легенда повторяет слово в слово, а место и вид — в записи.
					from.add(legend.kind().equals("legend_siege") ? 0 : 1, legend);
					out.add(draft(from));
				}
			}
		}
		for (Note peace : List.copyOf(rows))
		{
			final String[] pair = pair(peace, "peace");
			if (pair == null)
			{
				continue;
			}
			Note quarrel = null;
			for (Note note : rows)
			{
				final String[] other = pair(note, "quarrel");
				if ((other != null) && (note.at() <= peace.at()) && ((other[0].equals(pair[0]) && other[1].equals(pair[1])) || (other[0].equals(pair[1]) && other[1].equals(pair[0]))))
				{
					quarrel = note;
				}
			}
			if (quarrel != null)
			{
				rows.remove(quarrel);
				rows.remove(peace);
				out.add(madeUp(quarrel, peace, en));
			}
		}
		for (Note note : rows)
		{
			out.add(draft(List.of(note)));
		}
		// Слова раздаём по важности, равным — по времени: у вышедшей раньше заметки их не отнимет та, что случится потом.
		out.sort(Comparator.comparingInt(Draft::weight).reversed().thenComparingLong(draft -> draft.from().get(0).at()).thenComparingInt(draft -> draft.from().get(0).id()));
		final Map<Rule, boolean[]> said = new IdentityHashMap<>();
		final List<Story> stories = new ArrayList<>();
		for (Draft draft : out)
		{
			stories.add(told(draft, said, en));
		}
		stories.sort(NEWEST);
		return List.copyOf(stories);
	}

	private static final Comparator<Story> NEWEST = Comparator.comparingLong((Story story) -> story.note().at()).thenComparingInt(story -> story.note().id()).reversed();

	/** Разобранное событие, ещё без слов. {@code rule} — {@code null}, если запись не узнана. */
	private record Draft(Rule rule, Matcher found, List<Note> from)
	{
		int weight()
		{
			return rule == null ? PLAIN_WEIGHT + (from.get(0).grade() * 2) : PhantomHeraldStory.weight(rule, found);
		}
	}

	/** Заметки номера, где события одного вида сведены вместе: передовица, колонки и «Все новости». Сами события остаются в рубриках. */
	static List<Story> digest(List<Story> stories, boolean en)
	{
		final Map<String, List<Story>> groups = new LinkedHashMap<>();
		final List<Story> out = new ArrayList<>();
		for (Story story : stories)
		{
			groups.computeIfAbsent(story.key(), key -> new ArrayList<>()).add(story);
		}
		for (Map.Entry<String, List<Story>> group : groups.entrySet())
		{
			final Many many = MANY.get(group.getKey());
			final List<Story> last = lastWords(group.getKey(), group.getValue());
			if ((many == null) || (last.size() < many.from()))
			{
				out.addAll(group.getValue());
			}
			else
			{
				out.add(sum(group.getKey(), many, last, group.getValue(), en));
			}
		}
		out.sort(NEWEST);
		return List.copyOf(out);
	}

	/**
	 * Одна осада пишет несколько записей: печать взяли, отбили, бой кончился. В сводку идёт последнее слово о каждом замке и форте,
	 * и считаются они, а не записи. Пункты у них начинаются с места: «Гиран: Wolves», «Shanty — Wolves».
	 */
	private static List<Story> lastWords(String key, List<Story> stories)
	{
		final String mark = key.equals("siege") ? ": " : key.equals("fort") ? " — " : null;
		if (mark == null)
		{
			return stories;
		}
		final Map<String, Story> last = new LinkedHashMap<>();
		for (Story story : stories)
		{
			final int at = story.item().indexOf(mark);
			last.merge(at < 0 ? "?" + last.size() : story.item().substring(0, at), story, (old, next) -> when(next) >= when(old) ? next : old);
		}
		return List.copyOf(last.values());
	}

	private static long when(Story story)
	{
		return story.from().stream().mapToLong(Note::at).max().orElse(0);
	}

	/** @param all все заметки вида: подробности сводки показывают и те, что в неё не попали */
	private static Story sum(String key, Many many, List<Story> stories, List<Story> all, boolean en)
	{
		final int count = stories.size();
		final List<Note> from = new ArrayList<>();
		all.forEach(story -> from.addAll(story.from()));
		final Story top = stories.stream().max(Comparator.comparingInt(Story::weight)).orElseThrow();
		final String head = sum(en ? many.headEn() : many.head(), stories, en);
		final String text = sum(en ? many.textEn() : many.text(), stories, en);
		return new Story(top.art(), top.weight() + (top.small() ? 0 : Math.min(8, count)), top.small(), head, text, head, top.section(), key, "", 0, count, List.copyOf(from));
	}

	private static String sum(String line, List<Story> stories, boolean en)
	{
		return capital(line.replace("{count}", String.valueOf(stories.size())).replace("{times}", times(stories.size(), en)).replace("{levels}", line.contains("{levels}") ? levels(stories, en) : "").replace("{items}", line.contains("{items}") ? items(stories, ITEMS, en) : ""));
	}

	/** Пункты сводки без повторов: сначала с большим числом, равные — новые вперёд. */
	private static String items(List<Story> stories, int max, boolean en)
	{
		final Set<String> items = new LinkedHashSet<>();
		stories.stream().sorted(Comparator.comparingInt(Story::rank).reversed()).forEach(story -> items.add(story.item()));
		final List<String> shown = items.stream().limit(max).toList();
		final boolean names = shown.stream().noneMatch(item -> item.contains(" "));
		return String.join(names ? ", " : "; ", shown) + (items.size() > max ? (en ? " and " : " и ещё ") + (items.size() - max) + (en ? " more" : "") : "");
	}

	/** «76-й уровень: Omut, Smerch; 61-й уровень: Vesna». */
	private static String levels(List<Story> stories, boolean en)
	{
		return String.join("; ", byLevel(stories, en));
	}

	private static List<String> byLevel(List<Story> stories, boolean en)
	{
		final Map<Integer, List<Story>> levels = new TreeMap<>(Comparator.reverseOrder());
		for (Story story : stories)
		{
			levels.computeIfAbsent(story.rank(), rank -> new ArrayList<>()).add(story);
		}
		return levels.entrySet().stream().map(level -> (en ? "level " + level.getKey() : level.getKey() + "-й уровень") + ": " + items(level.getValue(), ITEMS, en)).toList();
	}

	/** Мелочи номера для строки «Коротко»: уровни — именами под числом, остальное — сколько и что заметнее всего. */
	static List<String> briefs(List<Story> small, boolean en)
	{
		final Map<String, List<Story>> groups = new LinkedHashMap<>();
		small.forEach(story -> groups.computeIfAbsent(story.key(), key -> new ArrayList<>()).add(story));
		final List<String> out = new ArrayList<>();
		final List<Story> levels = groups.remove("level");
		if (levels != null)
		{
			out.addAll(byLevel(levels, en));
		}
		for (List<Story> group : groups.values())
		{
			final Many many = MANY.get(group.get(0).key());
			if ((group.size() == 1) || (many == null))
			{
				group.forEach(story -> out.add(story.brief()));
			}
			else
			{
				out.add(sum(en ? many.headEn() : many.head(), group, en) + (en ? ", among them " : ", среди них ") + items(group, 1, en).replaceFirst(" (и ещё|and) \\d.*$", ""));
			}
		}
		return out;
	}

	private static String times(int count, boolean en)
	{
		return en ? count + " times" : switch (count)
		{
			case 1 -> "один раз";
			case 2 -> "дважды";
			case 3 -> "трижды";
			case 4 -> "четырежды";
			default -> count + " " + plural(count, "раз", "раза", "раз");
		};
	}

	private static boolean sameEvent(Note note, Note legend)
	{
		if (legend.kind().equals("legend_siege"))
		{
			return !legend.place().isEmpty() && (note.kind().equals("siege_taken") || note.kind().equals("siege_end")) && note.body().contains(legend.place()) && !note.body().contains("форт") && !note.body().contains("Fortress");
		}
		return bare(note.body()).equals(bare(legend.body()));
	}

	private static String bare(String body)
	{
		return body.endsWith(".") ? body.substring(0, body.length() - 1) : body;
	}

	/** Ссорившиеся или мирившиеся, причина третьей; {@code null} — запись о другом. */
	private static String[] pair(Note note, String kind)
	{
		if (!note.kind().isEmpty() && !note.kind().equals(kind))
		{
			return null;
		}
		for (Rule rule : RULES)
		{
			final Matcher found = rule.kind().equals(kind) ? rule.match(note.body()) : null;
			if (found != null)
			{
				// Махачи без причины тоже ссора: пусть будет обида.
				return new String[] { found.group(1), found.group(2), (found.groupCount() > 2) && (found.group(3) != null) ? found.group(3) : "обида" };
			}
		}
		return null;
	}

	private static Draft madeUp(Note quarrel, Note peace, boolean en)
	{
		final String[] pair = pair(quarrel, "quarrel");
		final String body = "Ссора и мир: " + pair[0] + " " + pair[1] + " — " + pair[2] + " = " + gap(peace.at() - quarrel.at(), en);
		final Rule rule = RULES.stream().filter(one -> one.kind().equals(MADE_UP)).findFirst().orElseThrow();
		return new Draft(rule, rule.match(body), List.of(quarrel, peace));
	}

	private static Draft draft(List<Note> from)
	{
		final Note note = from.get(0);
		for (Rule rule : RULES)
		{
			// У старых записей вида нет: узнаём по тексту.
			final Matcher found = !rule.kind().equals(MADE_UP) && (note.kind().isEmpty() || note.kind().equals(rule.kind()) || (note.kind().equals("legend_epic") && rule.kind().equals("epic_killed")) || (note.kind().equals("legend_quarrel") && rule.kind().equals("quarrel"))) ? rule.match(note.body()) : null;
			if (found != null)
			{
				return new Draft(rule, found, from);
			}
		}
		return new Draft(null, null, from);
	}

	/** Слова редакции. Вариант, который в этом номере уже прозвучал, пропускаем; прозвучали все — остаётся сухая запись. */
	private static Story told(Draft draft, Map<Rule, boolean[]> said, boolean en)
	{
		final Rule rule = draft.rule();
		final Note note = draft.from().get(0);
		final String dry = dry(draft);
		if (rule == null)
		{
			return new Story(PLAIN_ART[Math.max(0, Math.min(PLAIN_ART.length - 1, note.section() - 1))], draft.weight(), false, "", dry, dry, note.section(), "", "", 0, 1, draft.from());
		}
		final String[] lines = en ? rule.linesEn() : rule.lines();
		final int variants = lines.length / 2;
		final boolean[] used = said.computeIfAbsent(rule, key -> new boolean[variants]);
		String head = "";
		String text = dry;
		for (int i = 0, first = pick(note, variants); (i < variants) && head.isEmpty(); i++)
		{
			final int at = (first + i) % variants;
			// Заголовку может не хватить места осады — тогда следующая пара.
			head = used[at] ? "" : fill(lines[at * 2], draft.found(), note, en);
			if (!head.isEmpty())
			{
				used[at] = true;
				text = fill(lines[(at * 2) + 1], draft.found(), note, en);
			}
		}
		final String brief = fill(en ? rule.briefEn() : rule.brief(), draft.found(), note, en);
		return new Story(rule.art(), draft.weight(), rule.small(), head, text, brief.isEmpty() ? (head.isEmpty() ? dry : head) : brief, note.section(), rule.key(), item(en ? rule.itemEn() : rule.item(), draft.found(), note, en), rank(rule, draft.found()), 1, draft.from());
	}

	/** Запись как она есть, без «пешек»; ссора и мир — обе. */
	private static String dry(Draft draft)
	{
		final String first = sentence(plain(draft.from().get(0).body()));
		return (draft.rule() != null) && draft.rule().kind().equals(MADE_UP) ? first + " " + sentence(plain(draft.from().get(1).body())) : first;
	}

	private static int rank(Rule rule, Matcher found)
	{
		return switch (rule.kind())
		{
			case "enchant" -> number(found.group(3));
			case "level" -> number(found.group(2));
			case "legend_record" -> rule.key().isEmpty() ? 0 : number(found.group(3));
			default -> 0;
		};
	}

	/** Заточка и уровень тем важнее, чем больше число. */
	private static int weight(Rule rule, Matcher found)
	{
		return switch (rule.kind())
		{
			case "enchant" -> rule.weight() + Math.min(20, number(found.group(3)));
			case "level" -> number(found.group(2)) >= BIG_LEVEL ? 61 : rule.weight() + (number(found.group(2)) / 5);
			default -> rule.weight();
		};
	}

	/** Вариант постоянный для события: ни номер заметки, ни время показа на него не влияют. */
	private static int pick(Note note, int variants)
	{
		int seed = note.body().hashCode() ^ Long.hashCode(note.at());
		seed = (seed ^ (seed >>> 16)) * 0x45D9F3B;
		return Math.floorMod(seed ^ (seed >>> 16), variants);
	}

	// ---------- Подстановки ----------

	/** Предложение могло начаться с пропавшего «где»: большая буква — после подстановки. */
	private static String fill(String line, Matcher found, Note note, boolean en)
	{
		return capital(item(line, found, note, en));
	}

	private static String item(String line, Matcher found, Note note, boolean en)
	{
		final StringBuilder out = new StringBuilder();
		StringBuilder part = out;
		boolean whole = true;
		for (int i = 0; i < line.length(); i++)
		{
			final char c = line.charAt(i);
			if (c == '[')
			{
				part = new StringBuilder();
				whole = true;
			}
			else if (c == ']')
			{
				out.append(whole ? part : "");
				part = out;
			}
			else if (c == '{')
			{
				final int end = line.indexOf('}', i);
				final String value = value(line.substring(i + 1, end), found, note, en);
				whole &= !value.isEmpty();
				part.append(value);
				i = end;
			}
			else
			{
				part.append(c);
			}
		}
		return out.toString().strip();
	}

	private static String capital(String text)
	{
		return text.isEmpty() ? "" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	private static String value(String key, Matcher found, Note note, boolean en)
	{
		if (key.equalsIgnoreCase("at"))
		{
			final String at = at(note.place(), en);
			return at.isEmpty() ? "" : key.equals("at") ? " " + at : Character.toUpperCase(at.charAt(0)) + at.substring(1) + (en ? ", " : " ");
		}
		if (key.equals("l"))
		{
			return found.group(3).equals(found.group(1)) ? found.group(2) : found.group(1);
		}
		final int colon = key.indexOf(':');
		final String name = key.substring(colon + 1);
		String raw = name.equals("p") ? note.place() : found.group(Integer.parseInt(name));
		raw = raw == null ? "" : raw;
		if ((colon < 0) || raw.isEmpty())
		{
			return raw;
		}
		return switch (key.charAt(0))
		{
			case 'w' -> reason(raw, en ? 3 : 2, en);
			case 'h' -> reason(raw, en ? 5 : 4, en);
			case 'c' -> place(raw, 2, en);
			case 'g' -> place(raw, 3, en);
			case 'n' -> number(raw) > 0 ? PhantomHeraldModel.number(Long.parseLong(raw.replaceAll("\\D", ""))) : raw;
			case 't' -> raw.startsWith("син") || raw.equals("blue") ? (en ? "Blue" : "Синие") : en ? "Red" : "Красные";
			case 'T' -> raw.startsWith("син") || raw.equals("blue") ? (en ? "blue" : "синие") : en ? "red" : "красные";
			default -> sentence(plain(raw));
		};
	}

	private static String reason(String raw, int column, boolean en)
	{
		for (String[] row : REASONS)
		{
			if (row[0].equals(raw) || row[1].equals(raw))
			{
				return row[column];
			}
		}
		return column > 3 ? (en ? "A quarrel" : "Ссора") : (en ? "over " : "из-за: ") + raw;
	}

	/** «Giran Castle Town», «Town of Schuttgart» → «Giran», «Schuttgart». */
	private static String[] row(String place)
	{
		final String plain = place.replace(" Castle Town", "").replace("Town of ", "").replace(" Town", "").replace(" Village", "").strip();
		for (String[] row : PLACES)
		{
			if (row[0].equalsIgnoreCase(plain))
			{
				return row;
			}
		}
		return null;
	}

	static String place(String place, int column, boolean en)
	{
		final String[] row = row(place);
		return row == null ? place : en ? PLACES_EN.getOrDefault(row[0], row[0]) : row[column];
	}

	/** «у Гирана»; незнакомое место не называем: угадывать падеж нечем. */
	private static String at(String place, boolean en)
	{
		final String[] row = row(place);
		return row == null ? "" : en ? (row[0].endsWith("Island") ? "on " : "near ") + PLACES_EN.getOrDefault(row[0], row[0]) : row[1];
	}

	/** Замки номера одной строкой в шапку: сколько влезет в {@code max} букв, остальные числом. {@code castles} — «Giran — Wolves, Aden — Foxes», как сохранил закрытый номер. */
	static String castles(String castles, int max, boolean en)
	{
		final List<String> held = new ArrayList<>();
		for (String one : castles.split(", "))
		{
			final String[] parts = one.split(" — ", 2);
			if (parts.length == 2)
			{
				held.add(place(parts[0], 2, en) + ": " + parts[1]);
			}
		}
		if (held.isEmpty())
		{
			return en ? "All castles are free" : "Все замки свободны";
		}
		for (int shown = held.size(); shown > 0; shown--)
		{
			final String line = String.join(", ", held.subList(0, shown)) + (shown < held.size() ? (en ? " and " : " и ещё ") + (held.size() - shown) + (en ? " more" : "") : "");
			if (line.length() <= max)
			{
				return line;
			}
		}
		return (en ? "Castles held: " : "Занято замков: ") + held.size();
	}

	/** Через сколько помирились. */
	static String gap(long millis, boolean en)
	{
		if (millis < 1000)
		{
			return en ? "within a second" : "в ту же секунду";
		}
		final long minutes = millis / 60000;
		if (minutes < 1)
		{
			return en ? "within a minute" : "в ту же минуту";
		}
		final long hours = minutes / 60;
		if (hours < 1)
		{
			return en ? minutes + (minutes == 1 ? " minute" : " minutes") + " later" : "через " + (minutes == 1 ? "" : minutes + " ") + plural(minutes, "минуту", "минуты", "минут");
		}
		return en ? hours + (hours == 1 ? " hour" : " hours") + " later" : "через " + (hours == 1 ? "" : hours + " ") + plural(hours, "час", "часа", "часов");
	}

	static String plural(long number, String one, String few, String many)
	{
		final long tail = number % 100;
		return (tail > 10) && (tail < 15) ? many : (number % 10) == 1 ? one : ((number % 10) > 1) && ((number % 10) < 5) ? few : many;
	}

	/** В газете «пешек» нет: для неё они жители. */
	static String plain(String body)
	{
		return body.replace(" (пешка)", "").replace("(пешка, ", "(").replace("Клан пешек ", "Клан ").replace(" (pawn)", "").replace("(pawn, ", "(").replace("Pawn clan ", "Clan ").replaceFirst("^Pawn ", "");
	}

	private static String sentence(String text)
	{
		final String trimmed = text.strip();
		return trimmed.isEmpty() ? "" : Character.toUpperCase(trimmed.charAt(0)) + trimmed.substring(1) + (trimmed.matches("(?s).*[.!?…]»?") ? "" : ".");
	}

	private static int number(String text)
	{
		try
		{
			return Integer.parseInt(text.replaceAll("[^0-9]", ""));
		}
		catch (NumberFormatException e)
		{
			return 0;
		}
	}

	/** Имя целым словом: «Ann» в «Anna» — не она. */
	static boolean named(String text, String name)
	{
		for (int at = text.indexOf(name); at >= 0; at = text.indexOf(name, at + 1))
		{
			final int end = at + name.length();
			if (((at == 0) || !Character.isLetterOrDigit(text.charAt(at - 1))) && ((end == text.length()) || !Character.isLetterOrDigit(text.charAt(end))))
			{
				return true;
			}
		}
		return false;
	}

	// ---------- Вёрстка номера ----------

	/** Две передовицы подряд на одну тему скучны: вчерашняя тема весит меньше. */
	private static final int STALE = 8;

	/** @param yesterday тема прошлой передовицы или пусто */
	static Story lead(List<Story> stories, String yesterday)
	{
		return stories.stream().max(Comparator.comparingInt((Story story) -> story.weight() - (story.art().equals(yesterday) ? STALE : 0)).thenComparingLong(story -> story.note().at()).thenComparingInt(story -> story.note().id())).orElse(null);
	}

	/** Остальное на разворот: колонки по рубрикам и строка «Коротко». */
	record Spread(int leftSection, List<Story> left, int rightSection, List<Story> right)
	{
	}

	/** Столько заметок в колонке бывает самое большее; сколько влезло, решает место. */
	static final int COLUMN = 6;
	private static final int OWN = 1000;

	/**
	 * Две рубрики поувесистее, в каждой важное сверху; заметка о читателе важнее любой другой. Одна рубрика на весь номер делится на обе колонки.
	 * @param me имя читателя
	 */
	static Spread spread(List<Story> stories, Story lead, String me)
	{
		final List<Story> rest = new ArrayList<>(stories);
		rest.remove(lead);
		final Comparator<Story> order = Comparator.comparingInt((Story story) -> story.weight() + (own(story, me) ? OWN : 0)).reversed();
		final List<Story> big = rest.stream().filter(story -> !story.small() || own(story, me)).sorted(order).toList();
		final List<Integer> sections = new ArrayList<>();
		for (Story story : big)
		{
			if (!sections.contains(story.section()))
			{
				sections.add(story.section());
			}
		}
		List<Story> left = List.of();
		List<Story> right = List.of();
		int leftSection = 0;
		int rightSection = 0;
		if (sections.size() > 1)
		{
			leftSection = Math.min(sections.get(0), sections.get(1));
			rightSection = Math.max(sections.get(0), sections.get(1));
			left = column(big, leftSection);
			right = column(big, rightSection);
		}
		else if (!sections.isEmpty())
		{
			leftSection = rightSection = sections.get(0);
			final List<Story> one = new ArrayList<>();
			final List<Story> two = new ArrayList<>();
			for (int i = 0; i < Math.min(big.size(), COLUMN * 2); i++)
			{
				((i % 2) == 0 ? one : two).add(big.get(i));
			}
			left = one;
			right = two;
		}
		return new Spread(leftSection, left, rightSection, right);
	}

	/** Заметка о читателе; сводка — только если его имя в ней видно. */
	private static boolean own(Story story, String me)
	{
		return story.about(me) && ((story.count() == 1) || (!story.small() && named(story.text(), me)));
	}

	/** Заметки разворота глазами читателя: из сводки, где он упомянут, его собственная заметка выходит отдельно, иначе имя пропало бы за «и ещё N». */
	static List<Story> view(List<Story> front, List<Story> stories, String me)
	{
		final List<Story> out = new ArrayList<>(front);
		for (Story story : stories)
		{
			if (own(story, me) && front.stream().noneMatch(shown -> own(shown, me) && shown.from().contains(story.note())))
			{
				out.add(story);
			}
		}
		return out;
	}

	private static List<Story> column(List<Story> stories, int section)
	{
		return stories.stream().filter(story -> story.section() == section).limit(COLUMN).toList();
	}

	/** Сколько заметок номера об этом человеке. */
	static int about(List<Story> stories, String name)
	{
		return (int) stories.stream().filter(story -> story.about(name)).count();
	}
}
