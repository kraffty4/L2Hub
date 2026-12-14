package org.l2jmobius.gameserver.managers.phantom;
import java.util.*;import java.util.concurrent.ConcurrentHashMap;
import org.l2jmobius.gameserver.entity.actor.Player;

/** Selectable personal profiles; multiple classes can form a party. */
public final class PersonalBattleCatalog {
 public record Profile(String key,String family,String label,int classId){public String name(){return PersonalCompanionNames.name(key);}}
 static final List<Profile> PROFILES=List.of(new Profile("gladiator","warrior",PhantomText.tr("Гладиатор"),88),new Profile("destroyer","warrior",PhantomText.tr("Дестро"),113),new Profile("tyrant","warrior",PhantomText.tr("Тирант"),114),new Profile("warlord","warrior",PhantomText.tr("Варлорд"),89),new Profile("spellhowler","mage",PhantomText.tr("СХ"),110),new Profile("spellsinger","mage",PhantomText.tr("СС"),103),new Profile("sorcerer","mage",PhantomText.tr("Сорсерер"),94),new Profile("necromancer","mage",PhantomText.tr("Некромант"),95),new Profile("healer","mage",PhantomText.tr("Биш"),97),new Profile("elven_elder","mage",PhantomText.tr("Эльфийский старейшина"),105),new Profile("shillien_elder","mage",PhantomText.tr("Старейшина Шилен"),112),new Profile("buffer_savelich","mage",PhantomText.tr("Баффер (Савельич)"),98),new Profile("buffer_agafya","mage",PhantomText.tr("Баффер (Агафья)"),98));
 private static final Map<Integer,String> VIEWS=new ConcurrentHashMap<>();
 private static final Map<Integer,Integer> PAGES=new ConcurrentHashMap<>();
 static final int PAGE_SIZE=2;
 private PersonalBattleCatalog(){}
 /** L2Hub: in the data there is at least one class blueprint (profile in L2HubPhantoms.xml); otherwise the .buddy window stays as before. */
 static boolean available(){return PROFILES.stream().anyMatch(x->PersonalCompanionNames.named(x.name())!=null);}
 static Profile profile(PhantomTemplate t){return t==null?null:PROFILES.stream().filter(x->x.key().equals(PersonalCompanionPool.baseKey(t))).findFirst().orElse(null);}
 static boolean visible(Player viewer,PhantomTemplate t){return (!PersonalCompanionPool.dynamic(t)&&(profile(t)==null||t.getRole()==PhantomTemplate.Role.HEALER||t.getRole()==PhantomTemplate.Role.BUFFER))||PersonalCompanionPool.ownerId(t)==viewer.getObjectId()||PhantomCompanionManager.getInstance().isOwner(viewer,t)||PersonalCompanionClans.sameClan(viewer,t);}
 static String caption(PhantomTemplate t){Profile p=profile(t);return p==null?null:(t.getRole()==PhantomTemplate.Role.BUFFER?PhantomText.tr("Баффер")+" — ":t.getRole()==PhantomTemplate.Role.HEALER?PhantomText.tr("хилер — "):p.family().equals("mage")?PhantomText.tr("маг — "):PhantomText.tr("воин — "))+p.label();}
 static String view(Player p){return VIEWS.get(p.getObjectId());}
 static String open(Player p,String family){if(!Set.of("warrior","mage").contains(family))return PhantomText.tr("Нет такой группы классов.");VIEWS.put(p.getObjectId(),family);return null;}
 static void back(Player p){VIEWS.remove(p.getObjectId());}
 static String button(String label,String bypass,String action,String key,int width){return "<button value=\""+label+"\" action=\""+bypass+" "+action+" "+key+"\" width="+width+" height=21 back=\""+PhantomCompat.BUTTON_BACK+"\" fore=\""+PhantomCompat.BUTTON_FORE+"\">";}
 static String chooser(Player p,String bypass,String family){
  PhantomData.getInstance();
  StringBuilder h=new StringBuilder(PhantomText.tr("<font color=LEVEL>Выбери класс ")+(family.equals("mage")?PhantomText.tr("мага"):PhantomText.tr("воина"))+"</font><br><br>");
  for(Profile x:PROFILES)if(x.family().equals(family))h.append(button(x.label(),bypass,"add",x.key(),180)).append("<br>");
  return h.append(PhantomText.tr("<font color=808080>Уровень и экипировка — под твой уровень.<br>Каждое нажатие добавляет ещё одного помощника.<br>Всего мест в пати, включая игроков: ")).append(PhantomCompat.partyMax()).append(PhantomText.tr(".<br>Расходники входят в комплект. Quick HP нет.</font><br><br>")).append(button(PhantomText.tr("Назад"),bypass,"back","menu",110)).toString();
 }
 static String menu(String bypass){return PhantomText.tr("<font color=LEVEL>Боевые помощники</font><br>")+button(PhantomText.tr("Выбрать воина"),bypass,"classes","warrior",180)+"<br>"+button(PhantomText.tr("Выбрать мага"),bypass,"classes","mage",180)+"<br><br>";}
 static String setPage(Player p,String key){
  try { int page=Integer.parseInt(key);if(page<0||page>100)return PhantomText.tr("Нет такой страницы.");PAGES.put(p.getObjectId(),page);back(p);return null; }
  catch(RuntimeException e){return PhantomText.tr("Нет такой страницы.");}
 }
 static int page(Player p,int count){int last=Math.max(0,(count-1)/PAGE_SIZE);int page=Math.min(PAGES.getOrDefault(p.getObjectId(),0),last);PAGES.put(p.getObjectId(),page);return page;}
 static String pages(Player p,String bypass,int count){
  int current=page(p,count),total=Math.max(1,(count+PAGE_SIZE-1)/PAGE_SIZE);
  if(total==1)return "";
  StringBuilder h=new StringBuilder("<table width=280><tr>");
  h.append("<td>").append(current>0?button(PhantomText.tr("Назад"),bypass,"page",Integer.toString(current-1),85):"").append("</td>");
  h.append("<td>").append(current+1).append(" / ").append(total).append("</td><td>");
  if(current+1<total)h.append(button(PhantomText.tr("Дальше"),bypass,"page",Integer.toString(current+1),85));
  return h.append("</td></tr></table><br>").toString();
 }
 static String add(Player owner,String key){
  var companions=PhantomCompanionManager.getInstance();
  synchronized(companions){
   if(owner.isInParty()){
    if(!owner.getParty().isLeader(owner))return PhantomText.tr("Призвать помощника в пати может её лидер.");
    if(owner.getParty().getMemberCount()>=PhantomCompat.partyMax())return PhantomText.tr("В пати нет места для помощника.");
   }
   if(PROFILES.stream().noneMatch(p->p.key().equals(key)))return PhantomText.tr("Нет такого класса помощника.");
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
   if(owner.getParty().getMemberCount()>=PhantomCompat.partyMax())return PhantomText.tr("В пати нет места для помощника.");
  }
  error=companions.summon(owner,t);if(error!=null)return error;
  if(!companions.isPartiedWith(owner,t)){error=companions.invite(owner,t);if(error!=null)return error;}
  String saved=PersonalSavedParty.afterSummon(owner,t);if(saved!=null)return saved;back(owner);var roster=PhantomData.getInstance().getCompanions().stream().filter(x->visible(owner,x)).toList();int index=roster.indexOf(t);if(index>=0)PAGES.put(owner.getObjectId(),index/PAGE_SIZE);return null;
 }
}
