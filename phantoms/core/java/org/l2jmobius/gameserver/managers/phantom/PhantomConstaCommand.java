// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import static org.l2jmobius.gameserver.managers.phantom.PhantomText.tr;

import org.l2jmobius.gameserver.config.custom.PhantomHuntersConfig;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.handler.VoicedCommandHandler;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Consta;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Goal;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Role;
import org.l2jmobius.gameserver.managers.phantom.PhantomConstaModel.Seat;
import org.l2jmobius.gameserver.network.serverpackets.NpcHtmlMessage;

/**
 * L2Hub: окно конст, {@code .consta} и кнопка «Консты» в разделе «Пешки» доски Alt+B (ключ {@code HunterConsta}).<br>
 * {@code .consta} — своя, а нет своей — список; {@code list}, {@code show <номер>}, {@code join <номер>}, {@code come}, {@code skip}, {@code leave}, {@code leave yes}.
 */
final class PhantomConstaCommand implements IVoicedCommandHandler
{
	private static final String COMMAND = "consta";
	private static final PhantomConstaCommand INSTANCE = new PhantomConstaCommand();
	/** В окне NpcHtml больше не помещается. */
	private static final int LIST = 20;

	static void register()
	{
		if (VoicedCommandHandler.getInstance().getHandler(COMMAND) == null)
		{
			VoicedCommandHandler.getInstance().registerHandler(INSTANCE);
		}
	}

	@Override
	public boolean onCommand(String command, Player player, String params)
	{
		if ((player == null) || !player.isOnline() || !PhantomNear.getInstance().isLive(player))
		{
			return false;
		}
		if (!PhantomConsta.enabled())
		{
			player.sendMessage(tr("Консты выключены."));
			return true;
		}

		final PhantomConsta constas = PhantomConsta.getInstance();
		final String[] arg = (params == null ? "" : params.strip()).split("\\s+");
		String note = "";
		int show = 0;
		switch (arg[0])
		{
			case "list":
			{
				show = -1;
				break;
			}
			case "show":
			{
				show = number(arg);
				break;
			}
			case "join":
			{
				show = number(arg);
				note = answer(constas.apply(player, show));
				break;
			}
			case "come":
			{
				note = switch (constas.come(player))
				{
					case ASKED -> tr("Лидер кинул тебе приглашение в пати.");
					case ENEMY -> tr("Кто-то из собравшихся с тобой враждует, поэтому не позовут. Место пока твоё.");
					default -> tr("Сейчас позвать некуда: конста не собрана или ты уже в пати.");
				};
				break;
			}
			case "skip":
			{
				note = constas.skip(player) ? tr("Сегодня тебя больше не зовут. Место твоё, вечер — пропуск.") : tr("Сегодня тебя и так не ждут.");
				break;
			}
			case "leave":
			{
				if ((arg.length > 1) && "yes".equals(arg[1]))
				{
					note = constas.leave(player) ? tr("Ты вышел из консты.") : tr("Ты не в консте.");
				}
				else if (constas.of(player) != null)
				{
					send(player, tr("Выйти из консты насовсем? Место отдадут.") + "<br>" + button(tr("Выйти"), "leave yes") + button(tr("Остаться"), ""));
					return true;
				}
				break;
			}
			default:
			{
				break;
			}
		}

		final Consta own = constas.of(player);
		final int wanted = show;
		final Consta one = wanted > 0 ? constas.all().stream().filter(consta -> consta.id == wanted).findFirst().orElse(null) : wanted == 0 ? own : null;
		send(player, (note.isEmpty() ? "" : "<font color=\"LEVEL\">" + note + "</font><br>") + (one != null ? page(constas, one, own, player) : list(constas, own)));
		return true;
	}

	private static String answer(PhantomConsta.Answer answer)
	{
		return switch (answer)
		{
			case TAKEN -> tr("Тебя взяли, место твоё.");
			case TRIAL -> tr("Тебя взяли на пробу: сходи с ними один вечер, и место твоё.");
			case ALREADY -> tr("Ты уже в консте.");
			case FULL -> tr("Свободных мест для игроков нет.");
			case LEVEL -> tr("Твой уровень слишком далёк от их уровня.");
			case REFUSED -> tr("Отказали: у кого-то из них на тебя обида.");
			case TWIN -> tr("В этой консте уже есть твой персонаж.");
			default -> tr("Консты выключены.");
		};
	}

	private static String list(PhantomConsta constas, Consta own)
	{
		final StringBuilder html = new StringBuilder();
		html.append(tr("Конста — постоянная пати: одни и те же люди три вечера в неделю.")).append("<br>");
		int shown = 0;
		for (Consta consta : constas.all())
		{
			if (++shown > LIST)
			{
				break;
			}
			html.append("<font color=\"LEVEL\">").append(consta.leader).append("</font>").append(consta == own ? tr(" (твоя)") : "").append("<br1>");
			html.append(PhantomConsta.week(consta, System.currentTimeMillis())).append(tr(", мест для игроков: ")).append(PhantomConsta.freeLive(consta)).append("<br1>");
			html.append("<a action=\"bypass voice .consta show ").append(consta.id).append("\">").append(tr("Подробнее")).append("</a><br>");
		}
		if (shown == 0)
		{
			html.append(tr("Пока ни одной: они складываются сами из тех, кто часто играет вместе.")).append("<br>");
		}
		return html.toString();
	}

	private static String page(PhantomConsta constas, Consta consta, Consta own, Player player)
	{
		final long now = System.currentTimeMillis();
		final StringBuilder html = new StringBuilder();
		html.append(tr("Лидер: ")).append(consta.leader).append("<br1>");
		html.append(tr("Сборы: ")).append(PhantomConsta.week(consta, now)).append("<br1>");
		html.append(consta.open != 0 ? tr("Сейчас играют.") : tr("Ближайший: ") + PhantomConsta.nextTime(consta, now, true)).append("<br1>");
		html.append(tr("Цель: "));
		if (consta.goal == Goal.LEVEL)
		{
			html.append(tr("всем дорасти до уровня ")).append(consta.target).append(" (").append(PhantomConstaModel.progress(consta)).append('/').append(consta.seats.stream().filter(seat -> !seat.trial).count()).append(')');
		}
		else
		{
			html.append(tr("собраться вечеров: ")).append(consta.target).append(" (").append(consta.evenings).append(')');
		}
		html.append("<br><table width=270>");
		for (Seat seat : consta.seats)
		{
			html.append("<tr><td width=110>").append(seat.live ? "<font color=\"00FF99\">" + seat.name + "</font>" : seat.name).append("</td><td width=70>").append(role(seat.role)).append("</td><td width=30>").append(seat.level).append("</td><td width=60>");
			html.append(seat.trial ? tr("на пробу") : seat.missed > 0 ? tr("пропуск ") + seat.missed : PhantomConsta.player(seat) != null ? tr("в игре") : "").append("</td></tr>");
		}
		html.append("</table><br>");
		if ((own != null) && (own.id == consta.id))
		{
			html.append(tr("Место держат, пока пропусков подряд не больше ")).append(PhantomHuntersConfig.HUNTER_CONSTA_HOLD).append(".<br>");
			if ((consta.open != 0) && !player.isInParty())
			{
				html.append(button(tr("Позвать меня в пати"), "come")).append(button(tr("Сегодня без меня"), "skip"));
			}
			html.append(button(tr("Уйти из консты"), "leave"));
		}
		else if ((own == null) && (PhantomConsta.freeLive(consta) > 0))
		{
			html.append(button(tr("Попроситься"), "join " + consta.id));
		}
		html.append(button(tr("Все консты"), "list"));
		return html.toString();
	}

	private static String role(Role role)
	{
		return switch (role)
		{
			case TANK -> tr("танк");
			case HEALER -> tr("лекарь");
			case BUFFER -> tr("баффер");
			default -> tr("урон");
		};
	}

	private static int number(String[] arg)
	{
		try
		{
			return arg.length > 1 ? Math.max(-1, Integer.parseInt(arg[1])) : -1;
		}
		catch (NumberFormatException e)
		{
			return -1;
		}
	}

	private static String button(String label, String arg)
	{
		return "<button value=\"" + label + "\" action=\"bypass voice .consta" + (arg.isEmpty() ? "" : " " + arg) + "\" width=165 height=21 back=\"" + PhantomCompat.WIDE_BUTTON_BACK + "\" fore=\"" + PhantomCompat.WIDE_BUTTON_FORE + "\"><br1>";
	}

	private static void send(Player player, String body)
	{
		player.sendPacket(new NpcHtmlMessage("<html><body><center><font color=\"LEVEL\">" + tr("Консты") + "</font></center><br>" + body + "</body></html>"));
	}

	@Override
	public String[] getCommandList()
	{
		return new String[]
		{
			COMMAND
		};
	}
}
