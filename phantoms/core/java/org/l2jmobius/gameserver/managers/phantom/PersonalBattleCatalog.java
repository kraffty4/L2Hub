// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;
import java.util.*;import java.util.concurrent.ConcurrentHashMap;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Selectable personal profiles; multiple classes can form a party. */
public final class PersonalBattleCatalog {
 /** duty — роль словом перед классом («танк — Паладин»); у прежних классов её нет. */
 public record Profile(String key,String family,String label,int classId,String duty){
  Profile(String key,String family,String label,int classId){this(key,family,label,classId,null);}
  public String name(){return PersonalCompanionNames.name(key);}
  String title(){return duty==null?label:duty+" — "+label;}
  /** Класс есть в данных этой хроники: новые роли — пока только High Five. */
  boolean present(){return PersonalCompanionNames.named(name())!=null;}
 }
 static final List<Profile> PROFILES=List.of(new Profile("gladiator","warrior",PhantomText.tr("Гладиатор"),88),new Profile("destroyer","warrior",PhantomText.tr("Дестро"),113),new Profile("tyrant","warrior",PhantomText.tr("Тирант"),114),new Profile("warlord","warrior",PhantomText.tr("Варлорд"),89),new Profile("spellhowler","mage",PhantomText.tr("СХ"),110),new Profile("spellsinger","mage",PhantomText.tr("СС"),103),new Profile("sorcerer","mage",PhantomText.tr("Сорсерер"),94),new Profile("necromancer","mage",PhantomText.tr("Некромант"),95),new Profile("healer","support",PhantomText.tr("Биш"),97),new Profile("elven_elder","support",PhantomText.tr("Эльфийский старейшина"),105),new Profile("shillien_elder","support",PhantomText.tr("Старейшина Шилен"),112),new Profile("buffer_savelich","support",PhantomText.tr("Баффер (Савельич)"),98),new Profile("buffer_agafya","support",PhantomText.tr("Баффер (Агафья)"),98),
  new Profile("paladin","warrior",PhantomText.tr("Паладин"),90,PhantomText.tr("танк")),new Profile("silver_ranger","warrior",PhantomText.tr("Сильвер Рейнджер"),102,PhantomText.tr("лучник")),new Profile("treasure_hunter","warrior",PhantomText.tr("Трежер Хантер"),93,PhantomText.tr("кинжал")),
  new Profile("swordsinger","support",PhantomText.tr("Свордсингер"),100,PhantomText.tr("песни")),new Profile("bladedancer","support",PhantomText.tr("Бладдансер"),107,PhantomText.tr("танцы")),new Profile("warcryer","support",PhantomText.tr("Варкраер"),116,PhantomText.tr("чанты")),new Profile("overlord","support",PhantomText.tr("Оверлорд"),115,PhantomText.tr("бафы орка")),
  new Profile("mana_elven_elder","support",PhantomText.tr("Эльфийский старейшина"),105,PhantomText.tr("мана")),new Profile("mana_shillien_elder","support",PhantomText.tr("Старейшина Шилен"),112,PhantomText.tr("мана")));
 private static final Map<Integer,String> VIEWS=new ConcurrentHashMap<>();
 private static final Map<Integer,Integer> PAGES=new ConcurrentHashMap<>();
 /** Страница списка свободных и занятых помощников в окне (PhantomUi.render); помощников клана бывает и тридцать, а сервер режет окно на 17200 знаках. */
 private static final Map<Integer,Integer> LIST_PAGES=new ConcurrentHashMap<>();
 static final int PAGE_SIZE=2,LIST_SIZE=10;
 private PersonalBattleCatalog(){}
 /** L2Hub: in the data there is at least one class blueprint (profile in L2HubPhantoms.xml); otherwise the .buddy window stays as before. */
 static boolean available(){return PROFILES.stream().anyMatch(Profile::present);}
 static Profile profile(PhantomTemplate t){return t==null?null:PROFILES.stream().filter(x->x.key().equals(PersonalCompanionPool.baseKey(t))).findFirst().orElse(null);}
 static boolean visible(Player viewer,PhantomTemplate t){return (!PersonalCompanionPool.dynamic(t)&&listed(t))||PersonalCompanionPool.ownerId(t)==viewer.getObjectId()||PhantomCompanionManager.getInstance().isOwner(viewer,t)||PersonalCompanionClans.sameClan(viewer,t);}
 /** Свободным строкой в окне — только первые шестеро лекарей и бафферов; остальные классы зовутся кнопками «Выбрать…», иначе окно длиннее предела клиента. */
 private static boolean listed(PhantomTemplate t){Profile p=profile(t);return p==null||p.duty()==null&&(t.getRole()==PhantomTemplate.Role.HEALER||t.getRole()==PhantomTemplate.Role.BUFFER);}
 static String caption(PhantomTemplate t){Profile p=profile(t);return p==null?null:p.duty()!=null?p.title():t.getRole()==PhantomTemplate.Role.BUFFER?p.label():(t.getRole()==PhantomTemplate.Role.HEALER?PhantomText.tr("хилер — "):p.family().equals("mage")?PhantomText.tr("маг — "):PhantomText.tr("воин — "))+p.label();}
 static String view(Player p){return VIEWS.get(p.getObjectId());}
 static String open(Player p,String family){if(!Set.of("warrior","mage","support").contains(family))return PhantomText.tr("Нет такой группы классов.");VIEWS.put(p.getObjectId(),family);return null;}
 static void back(Player p){VIEWS.remove(p.getObjectId());}
 static String button(String label,String bypass,String action,String key,int width){return "<button value=\""+label+"\" action=\""+bypass+" "+action+" "+key+"\" width="+width+" height=21 back=\""+PhantomCompat.BUTTON_BACK+"\" fore=\""+PhantomCompat.BUTTON_FORE+"\">";}
 static String chooser(Player p,String bypass,String family){
  PhantomData.getInstance();
  StringBuilder h=new StringBuilder(PhantomText.tr("<font color=LEVEL>Выбери класс ")+(family.equals("mage")?PhantomText.tr("мага"):family.equals("support")?PhantomText.tr("поддержки"):PhantomText.tr("воина"))+"</font><br><br>");
  for(Profile x:PROFILES)if(x.family().equals(family)&&x.present())h.append(button(x.title(),bypass,"add",x.key(),200)).append("<br>");
  return h.append(PhantomText.tr("<font color=808080>Уровень и экипировка — под твой уровень.<br>Каждое нажатие добавляет ещё одного помощника.<br>Всего мест в пати, включая игроков: ")).append(PhantomCompat.partyMax()).append(PhantomText.tr(".<br>Расходники входят в комплект. Quick HP нет.</font><br><br>")).append(button(PhantomText.tr("Назад"),bypass,"back","menu",110)).toString();
 }
 static String menu(String bypass){return PhantomText.tr("<font color=LEVEL>Боевые помощники</font><br>")+button(PhantomText.tr("Выбрать воина"),bypass,"classes","warrior",180)+"<br>"+button(PhantomText.tr("Выбрать мага"),bypass,"classes","mage",180)+"<br>"+button(PhantomText.tr("Выбрать поддержку"),bypass,"classes","support",180)+"<br><br>";}
 static String setPage(Player p,String key){
  try { boolean list=key.startsWith("l");int page=Integer.parseInt(list?key.substring(1):key);if(page<0||page>100)return PhantomText.tr("Нет такой страницы.");(list?LIST_PAGES:PAGES).put(p.getObjectId(),page);back(p);return null; }
  catch(RuntimeException e){return PhantomText.tr("Нет такой страницы.");}
 }
 static int page(Player p,int count){int last=Math.max(0,(count-1)/PAGE_SIZE);int page=Math.min(PAGES.getOrDefault(p.getObjectId(),0),last);PAGES.put(p.getObjectId(),page);return page;}
 /** @return помощники на открытой странице списка */
 static <T> List<T> listed(Player p,List<T> all){int from=listPage(p,all.size())*LIST_SIZE;return all.subList(from,Math.min(all.size(),from+LIST_SIZE));}
 private static int listPage(Player p,int count){return Math.min(LIST_PAGES.getOrDefault(p.getObjectId(),0),Math.max(0,(count-1)/LIST_SIZE));}
 static String listPages(Player p,String bypass,int count){return pages(bypass,"l",listPage(p,count),Math.max(1,(count+LIST_SIZE-1)/LIST_SIZE));}
 static String pages(Player p,String bypass,int count){return pages(bypass,"",page(p,count),Math.max(1,(count+PAGE_SIZE-1)/PAGE_SIZE));}
 private static String pages(String bypass,String list,int current,int total){
  if(total==1)return "";
  StringBuilder h=new StringBuilder("<table width=280><tr>");
  h.append("<td>").append(current>0?button(PhantomText.tr("Назад"),bypass,"page",list+(current-1),85):"").append("</td>");
  h.append("<td>").append(current+1).append(" / ").append(total).append("</td><td>");
  if(current+1<total)h.append(button(PhantomText.tr("Дальше"),bypass,"page",list+(current+1),85));
  return h.append("</td></tr></table><br>").toString();
 }
 static String add(Player owner,String key){
  var companions=PhantomCompanionManager.getInstance();
  synchronized(companions){
   if(owner.isInParty()){
    if(!owner.getParty().isLeader(owner))return PhantomText.tr("Призвать помощника в пати может её лидер.");
   }
   if(PhantomCompat.availablePartySlots(owner)==0)return PhantomText.tr("В пати нет места для помощника.");
   if(PROFILES.stream().noneMatch(p->p.key().equals(key)&&p.present()))return PhantomText.tr("Нет такого класса помощника.");
   if(!org.l2jmobius.gameserver.config.custom.PhantomsConfig.PHANTOMS_ENABLED)return PhantomText.tr("Напарники выключены.");
   if(owner.isDead()||owner.isInOlympiadMode()||owner.isJailed()||owner.getInstanceId()!=0)return PhantomText.tr("Сейчас позвать помощника нельзя.");
   try{return summon(owner,PersonalCompanionPool.acquire(owner,key));}
   catch(java.io.IOException|IllegalArgumentException e){java.util.logging.Logger.getLogger(PersonalBattleCatalog.class.getName()).log(java.util.logging.Level.WARNING,"Personal summon failed",e);return PhantomText.tr("Не удалось призвать помощника; причина в журнале сервера.");}
  }
 }
 static String summon(Player owner,PhantomTemplate t){
  String error=PersonalCompanionClans.access(owner,t);if(error!=null)return error;
  var companions=PhantomCompanionManager.getInstance();
  if(PersonalCompanions.personal(t)&&owner.isInParty()&&!companions.isPartiedWith(owner,t)){
   if(!owner.getParty().isLeader(owner))return PhantomText.tr("Призвать помощника в пати может её лидер.");
  }
  if(!companions.isPartiedWith(owner,t)&&PhantomCompat.availablePartySlots(owner)==0)return PhantomText.tr("В пати нет места для помощника.");
  error=companions.summon(owner,t);if(error!=null)return error;
  if(!companions.isPartiedWith(owner,t)){error=companions.invite(owner,t);if(error!=null)return error;}
  String saved=PersonalSavedParty.afterSummon(owner,t);if(saved!=null)return saved;back(owner);var roster=PhantomData.getInstance().getCompanions().stream().filter(x->visible(owner,x)).toList();int index=roster.indexOf(t);if(index>=0)PAGES.put(owner.getObjectId(),index/PAGE_SIZE);return null;
 }
}
