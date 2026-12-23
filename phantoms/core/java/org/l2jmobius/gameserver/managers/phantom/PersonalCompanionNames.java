package org.l2jmobius.gameserver.managers.phantom;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.*;
import org.l2jmobius.gameserver.entity.actor.Player;
import org.w3c.dom.*;

/** Names are ordinary server settings. Stable XML profile keys and persisted character IDs survive renaming. */
public final class PersonalCompanionNames {
 private static final Logger LOG=Logger.getLogger(PersonalCompanionNames.class.getName());
 static final Path CONFIG=Path.of("config/Custom/PersonalCompanionNames.ini");
 static final Path STATE=Path.of("data/L2HubPersonalCompanions.properties");
 private static final Map<String,String> SETTINGS=readSettings(CONFIG);
 private static volatile Map<String,Profile> PROFILES=Map.of();
 private static volatile Map<String,String> ALL_NAMES=Map.of();
 static final Map<String,String> RENAMES=new LinkedHashMap<>();
 private static final IdentityStore IDENTITIES=new IdentityStore(STATE);
 /** Прежнее имя носит персонаж игрока: нынешнее имя напарника (в нижнем регистре) → прежнее. */
 private static final Map<String,String> YIELDED=new ConcurrentHashMap<>();
 /** Кто уступил с последнего старта: ключ профиля (без него — имя из данных) → нынешнее имя. Перечитывание данных (//phantom reload) его не меняет: напарник под ним может быть в мире. */
 private static final Map<String,String> GIVEN=new HashMap<>();
 /** Кому об этом сказано с последнего старта: «номер игрока:имя». */
 private static final Set<String> TOLD=ConcurrentHashMap.newKeySet();
 record Profile(String key,String name,List<String> legacyNames,List<String> aliases){}
 record Resolution(int charId,boolean rename,boolean conflict){}
 private PersonalCompanionNames(){}
 static boolean validName(String name){return name!=null&&name.matches("[A-Za-z0-9]{1,16}");}
 static Map<String,String> readSettings(Path path){
  Properties values=new Properties();
  if(Files.exists(path))try(var reader=Files.newBufferedReader(path,StandardCharsets.UTF_8)){values.load(reader);}catch(IOException e){throw new IllegalStateException("Cannot read personal name settings: "+path,e);}
  Map<String,String> result=new LinkedHashMap<>();
  for(String source:values.stringPropertyNames()){
   String key=source.strip().toLowerCase(Locale.ROOT),name=values.getProperty(source).strip();
   if(!key.matches("[a-z0-9_.-]+"))throw new IllegalArgumentException("Invalid personal profile key: "+source);
   if(!name.isEmpty()&&!validName(name))throw new IllegalArgumentException("Invalid personal name for "+key+": use 1-16 Latin letters/digits");
   if(result.putIfAbsent(key,name)!=null)throw new IllegalArgumentException("Repeated personal profile key: "+key);
  }
  return Collections.unmodifiableMap(result);
 }
 /** Validate the entire document before changing anything; normal hunters and all gear remain intact. */
 /** Первым — набор населения (PhantomPopulation: имена пешек из data/L2HubPopulation.xml), затем профили личной пачки. */
 static synchronized void prepare(Document document){PhantomPopulation.prepare(document);prepare(document,giveWay(document,SETTINGS));}
 private static String lower(String name){return name.toLowerCase(Locale.ROOT);}
 /**
  * Имя напарника в этой базе у персонажа игрока (смена базы, откат): имя остаётся игроку, напарник берёт записанное за ним прежде или своё с номером.
  * Дальше это обычное переименование настройкой: персонаж и номер те же, новое имя запоминается в файле номеров. Имя освободилось — вернётся на следующем старте.
  */
 private static Map<String,String> giveWay(Document document,Map<String,String> settings){
  NodeList nodes=document.getElementsByTagName("phantom");Map<Element,String> companions=new LinkedHashMap<>();Set<String> used=new HashSet<>();
  for(int i=0;i<nodes.getLength();i++){
   Element node=(Element)nodes.item(i);String raw=node.getAttribute("name"),desired=settings.getOrDefault(key(node),raw),kind=node.getAttribute("kind");if(desired.isEmpty())desired=raw;
   used.add(lower(raw));used.add(lower(desired));
   // Описание профессии (professionRace) в мир не выходит: персонажи есть только у его копий, у них имена из пула.
   if(!"hunter".equalsIgnoreCase(kind)&&!"reaper".equalsIgnoreCase(kind)&&node.getAttribute("professionRace").isEmpty())companions.put(node,desired);
  }
  var holders=PersonalWorldCheck.holders(companions.values());
  Map<String,String> result=new LinkedHashMap<>(settings);
  for(var entry:companions.entrySet()){
   Element node=entry.getKey();String desired=entry.getValue(),key=key(node);String who=key.isEmpty()?lower(node.getAttribute("name")):key,name=GIVEN.get(who);
   if(name==null){var holder=holders==null?null:holders.get(lower(desired));if(holder==null||holder.phantom())continue;name=freeName(key,desired,used);}
   if(name==null){LOG.warning("Companion "+desired+": the name belongs to a player character and no free name was found, the companion cannot be called.");continue;}
   GIVEN.put(who,name);used.add(lower(name));String aliases=node.getAttribute("aliases");node.setAttribute("aliases",aliases.isBlank()?desired:aliases+";"+desired);
   if(key.isEmpty())node.setAttribute("name",name);else result.put(key,name);
   yielded(name,desired);
  }
  return result;
 }
 private static String key(Element node){return node.getAttribute("profile").strip().toLowerCase(Locale.ROOT);}
 private static void yielded(String name,String old){YIELDED.put(lower(name),old);LOG.info("Companion "+old+": the name belongs to a player character in this database, the companion is called "+name+".");}
 /** Имя, которого нет ни в шаблонах, ни у игроков; у фантомов — только своё: чужой персонаж под ним стал бы нашим напарником. */
 private static String freeName(String key,String desired,Set<String> used){
  String stored=key.isEmpty()?null:IDENTITIES.name(key);int id=key.isEmpty()?0:IDENTITIES.id(key);List<String> names=new ArrayList<>();
  if(validName(stored)&&!used.contains(lower(stored)))names.add(stored);
  for(int n=2;n<100;n++){String name=numbered(desired,n);if(!used.contains(lower(name)))names.add(name);}
  var holders=PersonalWorldCheck.holders(names);if(holders==null)return null;
  for(String name:names){var holder=holders.get(lower(name));if(holder==null||holder.phantom()&&(key.isEmpty()||holder.id()==id||name.equalsIgnoreCase(stored)))return name;}
  return null;
 }
 /** То же для копии класса: её имя — из пула кошачьих имён, взамен занятого даём следующее. До регистрации копии. */
 static synchronized void giveWay(String key){
  Set<String> occupied=new HashSet<>(ALL_NAMES.keySet());String old=PersonalNamePool.name(key,occupied),name=old;
  while(PersonalWorldCheck.heldByPlayer(name)){occupied.add(lower(name));PersonalNamePool.rejectUnused(key,name);name=PersonalNamePool.name(key,occupied);}
  if(!name.equals(old))yielded(name,old);
 }
 /** Что сказать игроку при призыве: напарника зовут не так, как он ждёт. Один раз на игрока за запуск сервера; {@code null} — нечего. */
 static String notice(Player owner,String name){
  String old=YIELDED.get(lower(name));if(old==null||!TOLD.add(owner.getObjectId()+":"+lower(name)))return null;
  return PhantomText.tr("Имя занято персонажем игрока: ")+old+PhantomText.tr(". Напарника теперь зовут ")+name+".";
 }
 static synchronized void prepare(Document document,Map<String,String> settings){
  NodeList nodes=document.getElementsByTagName("phantom");Map<String,Profile> profiles=new LinkedHashMap<>();Map<String,String> allNames=new HashMap<>();Map<Element,Profile> edits=new LinkedHashMap<>();
  for(int i=0;i<nodes.getLength();i++){
   Element node=(Element)nodes.item(i);String raw=node.getAttribute("name"),key=node.getAttribute("profile").strip().toLowerCase(Locale.ROOT);String desired=raw;
   if(!key.isEmpty()){
    if("hunter".equalsIgnoreCase(node.getAttribute("kind"))||"reaper".equalsIgnoreCase(node.getAttribute("kind")))throw new IllegalArgumentException("Personal profile key on non-personal template: "+key);
    if(!key.matches("[a-z0-9_.-]+"))throw new IllegalArgumentException("Invalid XML personal profile key: "+key);
    desired=settings.getOrDefault(key,raw);if(desired.isEmpty())desired=raw;
    if(!validName(desired))throw new IllegalArgumentException("Invalid personal name for "+key);
    LinkedHashSet<String> legacy=new LinkedHashSet<>();for(String old:node.getAttribute("legacyNames").split(";"))if(!old.isBlank())legacy.add(old.strip());legacy.add(raw);
    LinkedHashSet<String> aliases=new LinkedHashSet<>(legacy);for(String alias:node.getAttribute("aliases").split(";"))if(!alias.isBlank())aliases.add(alias.strip());aliases.add(desired);aliases.add(key);
    Profile p=new Profile(key,desired,List.copyOf(legacy),List.copyOf(aliases));if(profiles.putIfAbsent(key,p)!=null)throw new IllegalArgumentException("Duplicate personal profile key: "+key);edits.put(node,p);
   }
   if(allNames.putIfAbsent(desired.toLowerCase(Locale.ROOT),raw)!=null)throw new IllegalArgumentException("Duplicate phantom name: "+desired);
  }
  for(String key:settings.keySet())if(!profiles.containsKey(key))throw new IllegalArgumentException("Unknown personal profile in settings: "+key);
  for(var edit:edits.entrySet()){edit.getKey().setAttribute("name",edit.getValue().name());edit.getKey().setAttribute("aliases",String.join(";",edit.getValue().aliases()));}
  PROFILES=Collections.unmodifiableMap(profiles);Map<String,String> canonicalNames=new HashMap<>();for(int i=0;i<nodes.getLength();i++){Element node=(Element)nodes.item(i);canonicalNames.put(node.getAttribute("name").toLowerCase(Locale.ROOT),node.getAttribute("name"));}ALL_NAMES=Map.copyOf(canonicalNames);RENAMES.clear();for(Profile p:profiles.values())for(String old:p.legacyNames())if(!old.equalsIgnoreCase(p.name()))RENAMES.put(old,p.name());
 }
 static Profile profile(String name){
  if(name==null)return null;for(Profile p:PROFILES.values())if(p.key().equalsIgnoreCase(name)||p.aliases().stream().anyMatch(x->x.equalsIgnoreCase(name)))return p;return null;
 }
 static String name(String key){Profile p=PROFILES.get(key);return p==null?key:p.name();}
 static String canonical(String name){if(name==null)return null;String exact=ALL_NAMES.get(name.toLowerCase(Locale.ROOT));if(exact!=null)return exact;for(Profile p:PROFILES.values())if(name.equalsIgnoreCase(IDENTITIES.name(p.key())))return p.name();Profile p=profile(name);return p==null?name:p.name();}
 static Profile named(String name){if(name==null)return null;for(Profile p:PROFILES.values())if(p.name().equalsIgnoreCase(name))return p;return null;}
 static String previous(String name){Profile p=profile(name);return p==null?null:p.legacyNames().stream().filter(x->!x.equalsIgnoreCase(p.name())).findFirst().orElse(null);}
 static List<String> candidates(String name){
  Profile p=named(name);if(p==null)return List.of();LinkedHashSet<String> names=new LinkedHashSet<>();String stored=IDENTITIES.name(p.key());if(stored!=null)names.add(stored);names.addAll(p.legacyNames());names.add(p.name());names.removeIf(x->pawnName(x)||taken(p,x));return List.copyOf(names);
 }
 /** По этому имени напарника не искать: оно у персонажа игрока или его взял взамен занятого другой напарник (копия Bulat2 до переименований и нынешний Bulat2). */
 private static boolean taken(Profile p,String name){return name.equalsIgnoreCase(YIELDED.get(lower(p.name())))||YIELDED.containsKey(lower(name))&&!name.equalsIgnoreCase(p.name());}
 /** Имя занято шаблоном без профиля: пешкой или обычным напарником. */
 private static boolean pawnName(String name){return ALL_NAMES.containsKey(name.toLowerCase(Locale.ROOT))&&named(name)==null;}
 static int characterId(String name){Profile p=named(name);return p==null?0:IDENTITIES.id(p.key());}
 static Set<Integer> storedIds(){return IDENTITIES.ids();}
 /** Под этим номером именно наш напарник: имя совпало с записанным, нынешним или одним из прежних. */
 private static boolean own(Profile p,String name){
  if(name.equalsIgnoreCase(IDENTITIES.name(p.key())))return true;
  return !pawnName(name)&&(candidates(p.name()).stream().anyMatch(name::equalsIgnoreCase)||IDENTITIES.oldNames(p.key()).stream().anyMatch(name::equalsIgnoreCase));
 }
 /**
  * Номера в файле — от той базы, с которой его писали. После отката бэкапа, вайпа или смены базы номер бывает пуст или достаётся другому персонажу фантомов:
  * такой номер забываем, и напарник находится по имени или создаётся заново. Номер у персонажа игрока не трогаем — призыв откажет (PhantomManager.loadOrCreate).
  */
 static synchronized void reconcile(Map<Integer,PersonalWorldCheck.Row> world){
  for(Profile p:PROFILES.values()){
   int id=IDENTITIES.id(p.key());if(id<=0)continue;
   PersonalWorldCheck.Row row=world.get(id);
   if(row!=null&&!row.phantom()){LOG.warning("Companion "+p.name()+" ("+p.key()+"): stored character number "+id+" belongs to player character "+row.name()+" on another account, the companion cannot be called. Stop the server and remove the line "+p.key()+".id from "+STATE+".");continue;}
   if(row!=null&&own(p,row.name()))continue;
   try{IDENTITIES.forget(p.key());LOG.warning("Companion "+p.name()+" ("+p.key()+"): stored character number "+id+(row==null?" is not in this database":" is another phantom, "+row.name()+", in this database")+". Number forgotten: the companion will be found by name or created on the next call.");}
   catch(IOException e){LOG.log(Level.WARNING,"Companion "+p.name()+" ("+p.key()+"): could not forget stored character number "+id,e);}
  }
 }
 static boolean remember(String name,int id,String storedName){Profile p=named(name);if(p==null)return true;try{IDENTITIES.remember(p.key(),id,storedName);return true;}catch(IOException e){LOG.log(Level.WARNING,"Could not preserve companion identity; spawn cancelled",e);return false;}}
 static String numbered(String name,int serial){String suffix=Integer.toString(serial);return name.substring(0,Math.min(name.length(),16-suffix.length()))+suffix;}
 static Profile instance(String baseKey,int serial){
  Profile base=PROFILES.get(baseKey);if(base==null)throw new IllegalArgumentException("Unknown personal base profile: "+baseKey);
  String key=baseKey+"."+serial,name=PersonalNamePool.name(key,ALL_NAMES.keySet()),raw=numbered(base.legacyNames().getLast(),serial),old=numbered(base.name(),serial);
  List<String> legacy=raw.equalsIgnoreCase(old)?List.of(raw):List.of(raw,old);
  List<String> aliases=new ArrayList<>(legacy);aliases.add(name);aliases.add(key);
  return new Profile(key,name,legacy,List.copyOf(aliases));
 }
 static synchronized void registerInstance(Profile profile){
  Profile existing=PROFILES.get(profile.key());if(existing!=null&&existing.equals(profile))return;
  String occupied=ALL_NAMES.get(profile.name().toLowerCase(Locale.ROOT));if(occupied!=null)throw new IllegalArgumentException("Duplicate personal instance name: "+profile.name());
  Map<String,Profile> profiles=new LinkedHashMap<>(PROFILES);profiles.put(profile.key(),profile);PROFILES=Collections.unmodifiableMap(profiles);
  Map<String,String> names=new HashMap<>(ALL_NAMES);names.put(profile.name().toLowerCase(Locale.ROOT),profile.name());ALL_NAMES=Map.copyOf(names);
 }
 static Resolution resolve(int currentId,int previousId,boolean occupied){
  if(currentId>0&&previousId>0&&currentId!=previousId)return new Resolution(0,false,true);
  if(currentId>0)return new Resolution(currentId,false,false);
  if(previousId>0)return occupied?new Resolution(0,false,true):new Resolution(previousId,true,false);
  return new Resolution(0,false,occupied);
 }
 /** Runtime identity data, never a module configuration override. Write atomically, retain unknown profiles. */
 static final class IdentityStore {
  private final Path path;private final Properties values=new Properties();
  IdentityStore(Path path){
   this.path=path;if(Files.exists(path))try(var reader=Files.newBufferedReader(path,StandardCharsets.UTF_8)){values.load(reader);}catch(IOException e){throw new IllegalStateException("Cannot read companion identities: "+path,e);}
   for(String key:values.stringPropertyNames())if(key.endsWith(".id"))try{if(Integer.parseInt(values.getProperty(key))<=0)throw new NumberFormatException();}catch(NumberFormatException e){throw new IllegalStateException("Invalid companion identity: "+key,e);}
  }
  synchronized int id(String key){return Integer.parseInt(values.getProperty(key+".id","0"));}
  synchronized String name(String key){return values.getProperty(key+".name");}
  synchronized Set<Integer> ids(){Set<Integer> ids=new HashSet<>();for(String key:values.stringPropertyNames())if(key.endsWith(".id"))ids.add(Integer.parseInt(values.getProperty(key)));return ids;}
  /** Прежние имена: откат базы за переименование возвращает персонажа под одним из них. */
  synchronized List<String> oldNames(String key){String old=values.getProperty(key+".old","");return old.isEmpty()?List.of():List.of(old.split(";"));}
  synchronized void remember(String key,int id,String name)throws IOException{
   if(id<=0||!validName(name))throw new IllegalArgumentException("Invalid companion identity");
   if(id(key)>0&&id(key)!=id)throw new IOException("Companion profile already belongs to another character ID: "+key);
   if(id(key)==id&&Objects.equals(name(key),name))return;
   Properties next=new Properties();next.putAll(values);next.setProperty(key+".id",Integer.toString(id));next.setProperty(key+".name",name);
   LinkedHashSet<String> old=new LinkedHashSet<>(oldNames(key));if(name(key)!=null)old.add(name(key));old.removeIf(name::equalsIgnoreCase);if(!old.isEmpty())next.setProperty(key+".old",String.join(";",old));else next.remove(key+".old");
   save(next);
  }
  /** Имя остаётся: по нему напарник находится в базе. */
  synchronized void forget(String key)throws IOException{Properties next=new Properties();next.putAll(values);next.remove(key+".id");save(next);}
  private void save(Properties next)throws IOException{
   Files.createDirectories(path.toAbsolutePath().getParent());Path temporary=path.resolveSibling(path.getFileName()+".tmp");
   try(var writer=Files.newBufferedWriter(temporary,StandardCharsets.UTF_8)){next.store(writer,"Stable personal companion identities; retain across updates");}
   try{Files.move(temporary,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}catch(AtomicMoveNotSupportedException e){Files.move(temporary,path,StandardCopyOption.REPLACE_EXISTING);}
   values.clear();values.putAll(next);
  }
 }
}
