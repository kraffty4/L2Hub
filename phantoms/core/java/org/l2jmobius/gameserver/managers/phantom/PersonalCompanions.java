// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;
import org.l2jmobius.gameserver.managers.world.X10World;
import java.util.*;import java.util.concurrent.ConcurrentHashMap;
import org.l2jmobius.commons.util.ConfigReader;
import org.l2jmobius.gameserver.config.custom.PhantomsConfig;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.l2jmobius.gameserver.entity.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.mechanics.skill.Skill;
import org.l2jmobius.gameserver.taskmanagers.AutoUseTaskManager;

/** Personal helpers receive the same kind of kit as their existing equipment/shots. No owner adena is charged. */
public final class PersonalCompanions {
 // Моментальная банка HP только в Essence.
 private static final boolean ESSENCE_STOCK = PhantomCompat.usesEnhancedPersonalStock();
 public static final int HP = ESSENCE_STOCK ? 91912 : 1539;
 public static final int MP = 728, QUICK_HP = 1540;
 private static final int SPIRIT_ORE = 3031;
 private record StockState(int learnedLevel, long nextRefill, long nextLowRefill, Map<Integer, Long> reserves) {}
 private static final Map<Integer, Long> NEXT_STOCK = new ConcurrentHashMap<>();
 private static final Map<Integer, StockState> ESSENCE_STOCK_STATE = new ConcurrentHashMap<>();
 private static final class Settings {
  static final ConfigReader C=new ConfigReader("config/Custom/PhantomParty.ini");
  static final int POTIONS=Math.max(ESSENCE_STOCK ? 10 : 0,Math.min(100,C.getInt("PersonalCompanionPotionStock",10)));
  static final int ORE=Math.max(ESSENCE_STOCK ? 100 : 0,Math.min(1000,C.getInt("PersonalCompanionSpiritOreStock",100)));
  static final int WATER=Math.max(0,Math.min(100,C.getInt("PersonalCompanionHolyWaterStock",10)));
 }
 private static final java.util.Set<Integer> PREPARING=java.util.concurrent.ConcurrentHashMap.newKeySet();
 public static void afterRevive(Player p){
  if(p==null||p.isDead()||!owned(p))return;
  PhantomDeathPenalty.clear(p);
  p.abortAttack();p.abortCast();if(p.hasAI())p.getAI().setIntentionActive();p.setTarget(null);
  PREPARING.add(p.getObjectId());PhantomCompat.personalRequest(p);PhantomCompat.personalClear(p);
 }
 /** Hold personal fighters until their actual preset effects are active; no command required. */
 public static boolean readyForAction(Player p,long now){
  if(!owned(p))return true;
  if(p.isDead()||p.isTeleporting()||(p.isOnEvent()&&!X10World.inPveEvent(p))||p.isInOlympiadMode()||p.isInDuel())return false;
  if(PhantomCompat.personalReady(p)){if(PREPARING.remove(p.getObjectId()))p.getEffectList().updateEffectIcons(true);return true;}
  if(!PREPARING.contains(p.getObjectId())&&p.isInCombat())return true; // Preserve combat restrictions for ordinary dispels/expiry.
  if(PREPARING.contains(p.getObjectId())){p.abortAttack();if(p.isCastingNow())p.abortCast();if(p.hasAI())p.getAI().setIntentionActive();p.setTarget(null);}
  PhantomCompat.personalRequest(p);PhantomCompat.personalPrepare(p,now);
  if(!PhantomCompat.personalReady(p))return false;
  PREPARING.remove(p.getObjectId());p.getEffectList().updateEffectIcons(true);return true;
 }
 private PersonalCompanions(){}
 static boolean personal(PhantomTemplate template){return template!=null&&!template.isHunter()&&!template.isReaper();}
 public static boolean owned(Player p){
  if(p==null||!PhantomManager.getInstance().isPhantom(p))return false;
  PhantomTemplate t=PhantomData.getInstance().getTemplate(p.getName());
  return personal(t)&&!PhantomSecondWindow.isWindow(t.getName())&&PhantomCompanionManager.getInstance().isCompanion(t);
 }
 static boolean allowedItem(int id){return id>0&&id!=QUICK_HP&&id!=57&&id!=4037&&id!=5575;}
 static Map<Integer,Long> stockFor(Collection<Skill> known,Collection<Integer> selected,Skill summon,int shot,int shotCount){
  Map<Integer,Skill> skills=new HashMap<>();for(Skill skill:known)skills.put(skill.getId(),skill);
  Map<Integer,Long> result=new LinkedHashMap<>();result.put(HP,(long)Settings.POTIONS);result.put(MP,(long)Settings.POTIONS);
  if(shot>0&&allowedItem(shot))result.put(shot,(long)Math.max(0,shotCount));
  if (ESSENCE_STOCK) result.put(SPIRIT_ORE, (long) Settings.ORE);
  else for(int id:new int[]{1401,1402,1323})if(skills.containsKey(id))result.merge(SPIRIT_ORE,(long)Settings.ORE,Math::max);
  if(skills.containsKey(1409))result.merge(8874,(long)Settings.WATER,Math::max);
  List<Skill> costs=new ArrayList<>();for(int id:selected){Skill skill=skills.get(id);if(skill!=null)costs.add(skill);}
  if(summon!=null)costs.add(summon);
  for(Skill skill:costs)if(allowedItem(skill.getItemConsumeId())&&skill.getItemConsumeCount()>0)result.merge(skill.getItemConsumeId(),Math.min(2000L,(long)skill.getItemConsumeCount()*40),Math::max);
  result.entrySet().removeIf(e->e.getValue()<=0||!allowedItem(e.getKey()));return result;
 }
 static void configureCombat(Player p,PhantomTemplate t){
  var use=p.getAutoUseSettings();use.getAutoBuffs().clear();use.getAutoSupplyItems().remove(QUICK_HP);use.setAutoPotionItem(HP);p.getAutoPlaySettings().setAutoPotionPercent(50);
  if(t.getProfession()!=null)PhantomHunterOutfit.setupProfessionCombat(p);
  else if(PhantomSupport.isSupport(t)&&!PersonalRoles.armed(p,t)){use.getAutoSkills().clear();use.getAutoActions().clear();use.resetSkillOrder();}
  else PhantomHunterOutfit.setupCompanionCombat(p);
 }
 /** Called on native build/refresh, after class learning and equipment. Hunters/reaper are untouched. */
 public static void configured(Player p,PhantomTemplate t){
  if(!personal(t))return;
  PhantomDeathPenalty.clear(p);
  PREPARING.add(p.getObjectId());PhantomCompat.personalRequest(p);
  if (ESSENCE_STOCK) {
   synchronized (p) {
    ESSENCE_STOCK_STATE.put(p.getObjectId(), refillEssence(p,t,System.currentTimeMillis(),true));
   }
  } else {
   configureCombat(p,t);refill(p,t);NEXT_STOCK.remove(p.getObjectId());
  }
  PhantomCompat.personalClear(p);
 }
 static void refill(Player p,PhantomTemplate t){
  var gear=t.getGear(p.getLevel());int shot=gear==null?0:gear.shots;
  for(var e:stockFor(p.getAllSkills(),p.getAutoUseSettings().getAutoSkills(),PhantomSummoner.summonSkill(p),shot,PhantomsConfig.PHANTOM_SHOT_COUNT).entrySet()){
   long have=PhantomHunterOutfit.count(p,e.getKey()),missing=e.getValue()-have;
   if(missing>0)PhantomCompat.addItem(p,ItemProcessType.REWARD,e.getKey(),missing,null);
  }
  // Лучнику — стрелы под его лук: без них он стоял бы с пустыми руками.
  int ammo=PhantomHunterOutfit.ammoId(p);long arrows=ammo>0?PhantomsConfig.PHANTOM_SHOT_COUNT-PhantomHunterOutfit.count(p,ammo):0;
  if(arrows>0)PhantomCompat.addItem(p,ItemProcessType.REWARD,ammo,arrows,null);
  p.getAutoUseSettings().getAutoSupplyItems().remove(QUICK_HP);p.getAutoUseSettings().setAutoPotionItem(HP);
  if(shot>0){p.addAutoSoulShot(PhantomShotStock.prefer(p,shot));PhantomCompat.rechargeShots(p);}
 }
 private static StockState refillEssence(Player p,PhantomTemplate t,long now,boolean configure){
  final StockState previous = ESSENCE_STOCK_STATE.get(p.getObjectId());
  if ((t.getProfession() != null) && (configure || (previous == null) || (previous.learnedLevel() != p.getLevel()))) {
   PhantomCompat.completeProfessionSkills(p);
   configure = true;
  }
  // Сначала изучить новые и восстановить книжные умения, затем собрать очередь боевых действий.
  if (configure) configureCombat(p,t);
  var gear=t.getGear(p.getLevel());int shot=gear==null?0:gear.shots;
  var selected = new ArrayList<>(p.getAutoUseSettings().getAutoSkills());
  if (t.getProfession() != null) {
   for (Skill skill : p.getAllSkills()) {
    if (PhantomCompat.professionBuffTarget(p, skill) != PhantomSupport.BuffTarget.NONE) selected.add(skill.getId());
   }
   if ("BARD".equals(t.getProfession().group())) {
    for (var aura : PhantomCompat.professionBardAuras(p)) selected.add(aura.source().getId());
   }
   if (t.getRole() == PhantomTemplate.Role.BUFFER) {
    selected.add(PhantomSupport.CHANT_OF_HEALING);
    selected.add(PhantomSupport.PAAGRIO_TOUCH);
   } else if (t.getRole() == PhantomTemplate.Role.HEALER) {
    selected.add(PhantomSupport.RAPID_RECHARGE);
   }
   selected.addAll(PhantomCompat.professionCombatBuffs(p));
   selected.addAll(PhantomSupport.professionRecoverySkills(p));
  }
  final int shotStock = shotStock();
  final int soulshot = PhantomHunterOutfit.shotId(p, false);
  final int spiritshot = PhantomHunterOutfit.shotId(p, true);
  final Map<Integer, Long> supplies = stockFor(p.getAllSkills(), selected, PhantomSummoner.summonSkill(p), shot, shotStock);
  supplies.merge(soulshot, (long) shotStock, Math::max);
  supplies.merge(spiritshot, (long) shotStock, Math::max);
  supplies.entrySet().removeIf(entry -> !allowedItem(entry.getKey()) || ItemData.getInstance().getTemplate(entry.getKey()) == null);
  boolean failed = false;
  for (var entry : supplies.entrySet()) {
   final int itemId = entry.getKey();
   final long missing = entry.getValue() - p.getInventory().getInventoryItemCount(itemId, -1);
   if (missing > 0 && PhantomCompat.addItem(p, ItemProcessType.REWARD, itemId, missing, null) == null) failed = true;
  }
  p.getAutoUseSettings().getAutoSupplyItems().remove(QUICK_HP);
  p.getAutoUseSettings().setAutoPotionItem(HP);
  if (soulshot > 0) p.addAutoSoulShot(soulshot);
  if (spiritshot > 0) p.addAutoSoulShot(spiritshot);
  if (shot > 0) p.addAutoSoulShot(shot);
  PhantomCompat.rechargeShots(p);
  AutoUseTaskManager.getInstance().startAutoUseTask(p);
  return new StockState(p.getLevel(), now + 60000, now + (failed ? 60000 : 10000), Map.copyOf(supplies));
 }

 private static int shotStock() {
  return Math.max(100, PhantomsConfig.PHANTOM_SHOT_COUNT);
 }

 private static boolean lowStock(Player player, StockState state) {
  return state.reserves().entrySet().stream().anyMatch(entry ->
   player.getInventory().getInventoryItemCount(entry.getKey(), -1) <= Math.max(1, entry.getValue() / 2));
 }

 public static void tick(Player p,long now){
  if(!owned(p)||p.isDead()||p.isTeleporting()||p.isInOlympiadMode()||(p.isOnEvent()&&!X10World.inPveEvent(p))||p.isInDuel())return;
  PhantomTemplate t=PhantomData.getInstance().getTemplate(p.getName());
  if (ESSENCE_STOCK) {
   synchronized (p) {
    final StockState state = ESSENCE_STOCK_STATE.get(p.getObjectId());
    if (state == null || ((t.getProfession() != null) && (state.learnedLevel() != p.getLevel())) || now >= state.nextRefill() || (now >= state.nextLowRefill() && lowStock(p,state))) {
     ESSENCE_STOCK_STATE.put(p.getObjectId(), refillEssence(p,t,now,false));
    }
   }
   if(t.getProfession()!=null)PhantomCompat.refreshProfessionRelics(p);
   AutoUseTaskManager.getInstance().startAutoUseTask(p);
  } else {
   if(now>=NEXT_STOCK.getOrDefault(p.getObjectId(),0L)||(Settings.ORE>=5&&p.getKnownSkill(1323)!=null&&p.getInventory().getInventoryItemCount(3031,-1)<5)){
    NEXT_STOCK.put(p.getObjectId(),now+60000);refill(p,t);
   }
  }
  p.getAutoUseSettings().getAutoSupplyItems().remove(QUICK_HP);p.getAutoUseSettings().setAutoPotionItem(HP);
  PhantomCompat.personalMana(p);
 }
 public static String prepareNow(Player owner,PhantomTemplate t){
  var companions=PhantomCompanionManager.getInstance();if(!personal(t)||!companions.isOwner(owner,t)||!companions.isPartiedWith(owner,t))return PhantomText.tr("Это не твой призванный помощник в пати.");
  Player p=PhantomManager.getInstance().getPhantom(t);if(p==null||p.isDead()||p.isInCombat()||p.isCastingNow()||p.isTeleporting()||p.isInOlympiadMode()||p.isOnEvent()||p.isInDuel())return PhantomText.tr("Подготовиться можно вне боя, каста и телепорта.");
  if (PhantomCompat.usesManualCompanionBuffsInPeace() && (t.getProfession() == null) && PhantomSupport.townBuffer()) {
   PhantomSupport.selfBuff(p,true);
   return null;
  }
  PhantomCompat.personalRequest(p);PhantomCompat.personalPrepare(p,System.currentTimeMillis());PhantomCompat.personalClear(p);return null;
 }
}
