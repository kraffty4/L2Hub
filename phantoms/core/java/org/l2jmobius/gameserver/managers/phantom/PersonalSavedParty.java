package org.l2jmobius.gameserver.managers.phantom;
import java.nio.file.*;import java.nio.charset.StandardCharsets;import java.util.*;import java.io.*;import java.util.concurrent.ConcurrentHashMap;import java.util.logging.*;
import org.l2jmobius.gameserver.entity.actor.Player;import org.l2jmobius.gameserver.data.sql.CharInfoTable;
/** Persistent selected character profiles, not class requests: group recall never creates replacements. */
public final class PersonalSavedParty {
 static final Logger LOG=Logger.getLogger(PersonalSavedParty.class.getName());static final Store STORE=new Store(Path.of("data/L2HubSavedPersonalParties.properties"));static final Map<Integer,String> VIEWS=new ConcurrentHashMap<>();
 static{STORE.park(PersonalWorldCheck.absentPlayers(STORE.owners()));}
 private PersonalSavedParty(){}
 static String key(PhantomTemplate t){var p=t==null?null:PersonalCompanionNames.named(t.getName());return p==null?null:p.key();}
 static PhantomTemplate template(String key){return PhantomData.getInstance().getTemplate(PersonalCompanionNames.name(key));}
 static String reservation(Player p,PhantomTemplate t){String key=key(t);int owner=key==null?0:STORE.owner(key);return owner>0&&owner!=p.getObjectId()?PhantomText.tr("Этот помощник закреплён за сохранённой пачкой другого игрока."):null;}
 static boolean open(Player p){return VIEWS.containsKey(p.getObjectId());}static void close(Player p){VIEWS.remove(p.getObjectId());}
 static int seats(){return Math.min(8, PhantomCompat.partyMax() - 1);}
 static String afterSummon(Player p,PhantomTemplate t){String key=key(t);if(key==null||!PersonalCompanions.personal(t))return null;try{List<String> list=STORE.get(p.getObjectId());if(list.contains(key)||list.size()>=seats())return null;List<String> next=new ArrayList<>(list);next.add(key);STORE.set(p.getObjectId(),next);return null;}catch(IOException e){LOG.log(Level.WARNING,"Helper summoned but saved party could not be updated",e);return PhantomText.tr("Помощник призван, но состав не сохранился; подробности в журнале.");}}
 static String add(Player p,String base){if(PersonalBattleCatalog.PROFILES.stream().noneMatch(x->x.key().equals(base)&&x.present())&&!base.equals("buffer"))return PhantomText.tr("Нет такого класса.");
  synchronized(PersonalCompanionPool.class){List<String> members=STORE.get(p.getObjectId());if(members.size()>=seats())return PhantomText.tr("В сохранённой пачке нет свободных мест.");var cm=PhantomCompanionManager.getInstance();try{var t=PersonalCompanionPool.acquire(p,base,x->{String k=key(x);return k!=null&&!members.contains(k)&&reservation(p,x)==null&&(cm.isOwner(p,x)||PersonalCompanionPool.eligible(p,x));},name->PhantomData.getInstance().getTemplate(name)==null&&!CharInfoTable.getInstance().doesCharNameExist(name));List<String> next=new ArrayList<>(members);next.add(key(t));STORE.set(p.getObjectId(),next);return null;}catch(IOException|IllegalArgumentException e){LOG.log(Level.WARNING,"Saved party selection failed",e);return PhantomText.tr("Не удалось сохранить выбранного помощника; подробности в журнале.");}}
 }
 static String handle(Player p,String action){PersonalBattleCatalog.back(p);if(action==null)action="edit";try{
  if(action.equals("back")){close(p);return null;}
  if(Set.of("edit","mage","warrior","support").contains(action)){VIEWS.put(p.getObjectId(),action);return null;}
  if(action.startsWith("add_")){String result=add(p,action.substring(4));VIEWS.put(p.getObjectId(),"edit");return result;}
  if(action.startsWith("del_")){int index=Integer.parseInt(action.substring(4));List<String> list=new ArrayList<>(STORE.get(p.getObjectId()));if(index<0||index>=list.size())return PhantomText.tr("Нет такого участника.");list.remove(index);STORE.set(p.getObjectId(),list);return null;}
  if(action.equals("save")){if(!p.isInParty())return PhantomText.tr("Сейчас ты не в пати.");List<String> list=new ArrayList<>();var cm=PhantomCompanionManager.getInstance();for(Player member:p.getParty().getMembers()){var t=PhantomData.getInstance().getTemplate(member.getName());if(t!=null&&PersonalCompanions.personal(t)&&cm.isOwner(p,t)&&key(t)!=null)list.add(key(t));}if(list.isEmpty())return PhantomText.tr("В пати нет твоих персональных помощников.");STORE.set(p.getObjectId(),list);VIEWS.put(p.getObjectId(),"edit");return PhantomText.tr("Текущая пачка сохранена.");}
  if(Set.of("summon","dismiss","clan").contains(action))return batch(p,action);
  return PhantomText.tr("Неизвестное действие пачки.");
 }catch(IOException|IllegalArgumentException e){LOG.log(Level.WARNING,"Saved party action failed",e);return PhantomText.tr("Не удалось изменить сохранённый состав; подробности в журнале.");}}
 static String batch(Player p,String action){List<String> list=STORE.get(p.getObjectId());if(list.isEmpty())return PhantomText.tr("Сначала выбери состав или сохрани текущую пати.");var cm=PhantomCompanionManager.getInstance();if(action.equals("summon")&&p.isInParty()&&!p.getParty().isLeader(p))return PhantomText.tr("Призвать пачку может лидер пати.");int ok=0,already=0;List<String> errors=new ArrayList<>();
  List<String> waitingForSeats = new ArrayList<>();
  synchronized(cm){for(String key:list){PhantomTemplate t=template(key);if(t==null){errors.add(PhantomText.tr("Профиль ")+key+PhantomText.tr(" недоступен"));continue;}String error=null;
   if(action.equals("summon")){if(cm.isPartiedWith(p,t)){already++;continue;}if(PhantomCompat.availablePartySlots(p)==0){waitingForSeats.add(t.getName());continue;}error=PersonalBattleCatalog.summon(p,t);}
   else if(action.equals("dismiss")){if(!cm.isOwner(p,t)||PhantomManager.getInstance().getPhantom(t)==null){already++;continue;}error=cm.dismiss(p,t,true);}
   else {Player actor=PhantomManager.getInstance().getPhantom(t);if(actor==null||!cm.isOwner(p,t))error=PhantomText.tr("Сначала призови ")+t.getName();else error=PersonalCompanionClans.enroll(p,actor);}
   if(error==null)ok++;else errors.add(t.getName()+": "+error);
  }}
  VIEWS.put(p.getObjectId(),"edit");String text=(action.equals("summon")?PhantomText.tr("Призвано: "):action.equals("dismiss")?PhantomText.tr("Отозвано: "):PhantomText.tr("Принято в клан: "))+ok+PhantomText.tr("; уже в нужном состоянии: ")+already+".";
  if (!waitingForSeats.isEmpty())
  {
   text += " " + PhantomText.tr("В пати не хватило мест для ") + String.join(", ", waitingForSeats) + ".";
  }
  if(!errors.isEmpty())text+=" "+errors.getFirst()+(errors.size()>1?PhantomText.tr(" (ещё ")+(errors.size()-1)+")":"");return text;
 }
 static String button(String title,String bypass,String action,int width){return PersonalBattleCatalog.button(title,bypass,"squad",action,width);}
 static String summary(Player p,String bypass){return PhantomText.tr("<font color=LEVEL>Моя пачка (")+STORE.get(p.getObjectId()).size()+"/"+seats()+")</font><br>"+button(PhantomText.tr("Вызвать пачку"),bypass,"summon",180)+"<br>"+button(PhantomText.tr("Отозвать пачку"),bypass,"dismiss",180)+"<br>"+button(PhantomText.tr("Состав пачки"),bypass,"edit",180)+"<br><br>";}
 static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
 static String board(Player p,String bypass){PhantomData.getInstance();String mode=VIEWS.getOrDefault(p.getObjectId(),"edit");StringBuilder b=new StringBuilder(PhantomText.tr("<font color=LEVEL>Моя сохранённая пачка</font><br><br>"));
  if(Set.of("mage","warrior","support").contains(mode)){for(var profile:PersonalBattleCatalog.PROFILES)if(profile.family().equals(mode)&&profile.present())b.append(button(profile.title(),bypass,"add_"+profile.key(),200)).append("<br>");if(mode.equals("support"))b.append(button(PhantomText.tr("Баффер"),bypass,"add_buffer",180)).append("<br>");return b.append(PhantomText.tr("<font color=808080>Выбор добавляет отдельного персонажа в состав.<br>Призовёшь всех одной кнопкой.</font><br>")).append(button(PhantomText.tr("К составу"),bypass,"edit",180)).toString();}
  List<String> list=STORE.get(p.getObjectId());if(list.isEmpty())b.append(PhantomText.tr("Состав пока пуст.<br><br>"));for(int i=0;i<list.size();i++){var t=template(list.get(i));String label=t==null?list.get(i):t.getName()+" — "+Optional.ofNullable(PersonalBattleCatalog.caption(t)).orElse(t.getRole()==PhantomTemplate.Role.HEALER?PhantomText.tr("хилер"):PhantomText.tr("баффер"));b.append("<table width=280><tr><td width=205>").append(esc(label)).append("</td><td>").append(button(PhantomText.tr("Убрать"),bypass,"del_"+i,65)).append("</td></tr></table>");}
  b.append("<br>").append(button(PhantomText.tr("Добавить воина"),bypass,"warrior",180)).append("<br>").append(button(PhantomText.tr("Добавить мага"),bypass,"mage",180)).append("<br>").append(button(PhantomText.tr("Добавить поддержку"),bypass,"support",180)).append("<br>").append(button(PhantomText.tr("Сохранить текущую пати"),bypass,"save",200)).append("<br><br>").append(button(PhantomText.tr("Вызвать пачку"),bypass,"summon",180)).append("<br>").append(button(PhantomText.tr("Отозвать пачку"),bypass,"dismiss",180)).append("<br>").append(button(PhantomText.tr("Принять пачку в клан"),bypass,"clan",200)).append(PhantomText.tr("<br><font color=808080>Те же персонажи: клан, имена и прогресс сохраняются.<br>Всего мест в пати, включая игроков: ")).append(PhantomCompat.partyMax()).append(PhantomText.tr(".<br>Удаление из состава не удаляет персонажа.</font><br>")).append(button(PhantomText.tr("Назад"),bypass,"back",120));return b.toString();
 }
 static final class Store {
  final Path path;final Map<Integer,List<String>> rows=new LinkedHashMap<>();Store(Path p){path=p;if(!Files.exists(p))return;Properties props=new Properties();try(var reader=Files.newBufferedReader(p,StandardCharsets.UTF_8)){props.load(reader);}catch(IOException e){throw new IllegalStateException(e);}Set<String> all=new HashSet<>();for(String key:props.stringPropertyNames()){int id=Integer.parseInt(key);List<String> members=props.getProperty(key).isBlank()?List.of():List.of(props.getProperty(key).split(";"));validate(members);if(id<=0||members.stream().anyMatch(x->!all.add(x)))throw new IllegalStateException("Invalid/repeated saved-party reservation");rows.put(id,members);}}
  /** Составы хозяев, которых нет в этой базе: лежат в файле до её возврата, но никого не держат. */
  final Map<Integer,List<String>> parked=new LinkedHashMap<>();
  synchronized Set<Integer> owners(){return Set.copyOf(rows.keySet());}
  synchronized void park(Set<Integer> owners){for(int owner:owners){List<String> members=rows.remove(owner);if(members==null)continue;parked.put(owner,members);LOG.info("Saved personal party of character number "+owner+" is not used: no such player in this database.");}}
  static void validate(List<String> members){if(members.size()>8||new HashSet<>(members).size()!=members.size()||members.stream().anyMatch(x->!x.matches("[a-z0-9_.-]+")))throw new IllegalArgumentException("Invalid personal party members");}
  synchronized List<String> get(int owner){return rows.getOrDefault(owner,List.of());}synchronized int owner(String key){return rows.entrySet().stream().filter(x->x.getValue().contains(key)).mapToInt(Map.Entry::getKey).findFirst().orElse(0);}
  synchronized void set(int owner,List<String> members)throws IOException {validate(members);for(String key:members)if(owner(key)>0&&owner(key)!=owner)throw new IOException("Helper already belongs to another saved party");Map<Integer,List<String>> next=new LinkedHashMap<>(rows);next.put(owner,List.copyOf(members));
   // Помощник бывает только в одном составе: взятый здесь уходит из отложенных.
   Map<Integer,List<String>> kept=new LinkedHashMap<>(parked);kept.remove(owner);kept.replaceAll((id,old)->old.stream().filter(x->!members.contains(x)).toList());
   Properties props=new Properties();for(var part:List.of(kept,next))for(var entry:part.entrySet())props.setProperty(Integer.toString(entry.getKey()),String.join(";",entry.getValue()));Files.createDirectories(path.toAbsolutePath().getParent());Path temp=path.resolveSibling(path.getFileName()+".tmp");try(var out=Files.newBufferedWriter(temp,StandardCharsets.UTF_8)){props.store(out,"Persistent personal party composition; character IDs/clans are stored separately");}try{Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING);}rows.clear();rows.putAll(next);parked.clear();parked.putAll(kept);}
 }
}
