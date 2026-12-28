// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;
/** Human clan invitations override ordinary autonomous activity; they do not override another human or a running match. */
public final class ClanPartyInvitePolicy {
 public enum Reason {
  ACCEPT,MISSING,DEAD,OFFLINE,HUMAN_PARTY,ALREADY_YOURS,EVENT,EVENT_REGISTERED,OLYMPIAD,DUEL,RAID,TELEPORT,LEVEL,ENEMY,PVP,OTHER_RECRUITER,BOT_PARTY,TOWN,STORE,PHASE;
  /** Причина отказа на языке мира (PhantomText): уходит и системным сообщением, и шёпотом бота. */
  public String message(){
   return switch(this){
    case ACCEPT -> null;
    case MISSING -> PhantomText.tr("Не могу сейчас ответить на приглашение.");
    case DEAD -> PhantomText.tr("Я погиб, сначала нужно воскреснуть.");
    case OFFLINE -> PhantomText.tr("Меня сейчас нет в мире.");
    case HUMAN_PARTY -> PhantomText.tr("Я уже в группе другого игрока.");
    case ALREADY_YOURS -> PhantomText.tr("Я уже в твоей пати.");
    case EVENT -> PhantomText.tr("Я участвую в ивенте.");
    case EVENT_REGISTERED -> PhantomText.tr("Я записан на ивент.");
    case OLYMPIAD -> PhantomText.tr("Я занят Олимпиадой.");
    case DUEL -> PhantomText.tr("Я в дуэли.");
    case RAID -> PhantomText.tr("Я в рейде; нужно сначала закончить участие.");
    case TELEPORT -> PhantomText.tr("Я телепортируюсь, позови через несколько секунд.");
    case LEVEL -> PhantomText.tr("Для обычного приглашения разница уровней больше пяти.");
    case ENEMY -> PhantomText.tr("Я не хочу идти в пати после нашей ссоры.");
    case PVP -> PhantomText.tr("Я сейчас дерусь с другим персонажем.");
    case OTHER_RECRUITER -> PhantomText.tr("Я уже собирался в другую группу.");
    case BOT_PARTY -> PhantomText.tr("Я сейчас в другой пати.");
    case TOWN -> PhantomText.tr("Я сейчас занимаюсь делами в городе.");
    case STORE -> PhantomText.tr("Я торгую.");
    case PHASE -> PhantomText.tr("Сейчас не могу присоединиться.");
   };
  }
 }
 public record State(boolean priority,boolean alive,boolean online,boolean humanParty,boolean alreadyYours,boolean onEvent,boolean registeredEvent,boolean olympiad,boolean duel,boolean raid,boolean teleport,boolean inParty,String phase,int gap,boolean enemy,boolean pvp,boolean recruiterMatch){}
 private ClanPartyInvitePolicy(){}
 public static Reason decide(State s){
  if(!s.online())return Reason.OFFLINE;if(!s.alive())return Reason.DEAD;if(s.alreadyYours())return Reason.ALREADY_YOURS;if(s.humanParty())return Reason.HUMAN_PARTY;
  if(s.onEvent())return Reason.EVENT;if(s.registeredEvent())return Reason.EVENT_REGISTERED;if(s.olympiad())return Reason.OLYMPIAD;if(s.duel())return Reason.DUEL;if(s.raid())return Reason.RAID;if(s.teleport())return Reason.TELEPORT;
  if(s.priority())return switch(s.phase()){case "HUNT","TOWN","STORE","PARTY","RECRUIT"->Reason.ACCEPT;default->Reason.PHASE;};
  if(s.inParty())return Reason.BOT_PARTY;
  if(s.phase().equals("RECRUIT"))return s.recruiterMatch()?Reason.ACCEPT:Reason.OTHER_RECRUITER;
  if(s.gap()>5)return Reason.LEVEL;if(s.enemy())return Reason.ENEMY;if(s.pvp())return Reason.PVP;
  return switch(s.phase()){case "HUNT"->Reason.ACCEPT;case "TOWN"->Reason.TOWN;case "STORE"->Reason.STORE;default->Reason.PHASE;};
 }
}
