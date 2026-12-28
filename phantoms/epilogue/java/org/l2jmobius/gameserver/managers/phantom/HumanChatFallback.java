// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: GPL-3.0-or-later
package org.l2jmobius.gameserver.managers.phantom;

import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

/** Small intent-matched fallback for when the conversational service is down. */
final class HumanChatFallback {
 record Intent(Pattern pattern,List<String> answers){}
 private static Intent intent(String expression,String... answers){return new Intent(Pattern.compile(expression),List.of(answers));}
 private static final List<Intent> INTENTS=List.of(
  intent("(?:привет|прив|здорово|здоров|здарова|здаров|дарова|даров|ку|салют)(?: как дела| как у тебя дела| как жизнь| как оно| как сам| как сама| как ты)",
   "привет) нормально, ты как?","о, привет! да потихоньку, ты как?","здоров, всё нормально) а у тебя?","привет, да нормально вроде. ты как?"),
  intent("(?:(?:привет|прив|здравствуй|здравствуйте|здорово|здоров|здарова|здаров|дарова|даров|ку|салют|салам)(?: всем)?|всем (?:привет|ку|здорово|дарова))",
   "привет","ку)","здорово","привет)","о, привет"),
  intent("(?:спасибо|спс|спасиб|благодарю)(?: большое| тебе| за помощь| бро| брат| дружище)?",
   "да не за что","не за что)","да пожалуйста","да без проблем","да ладно, не за что"),
  intent("(?:спокойной ночи|спок ночи|спокойной|споки)",
   "спокойной)","давай, спокойной ночи","споки","спокойной, высыпайся"),
  intent("(?:пока|до встречи|до завтра|бывай|всем пока)",
   "давай, до связи","пока)","давай, увидимся","до встречи","давай, бывай"),
  intent("(?:ты тут|ты здесь|ау|ты на месте|есть кто|кто тут)",
   "да, тут","ага, я здесь","тут я","да, слушаю","угу, на месте"),
  intent("доброе утро",
   "доброе)","привет)","о, доброе утро","и тебе доброго","ку)"),
  intent("(?:добрый вечер|добрый день)",
   "добрый)","привет)","о, привет","и тебе доброго","ку)"),
  intent("(?:хорошего дня|хорошего вечера|удачного дня|удачного вечера)",
   "взаимно)","и тебе!","спасибо, тебе тоже","и тебе хорошего","спасибо)"),
  intent("(?:(?:все )?я |все )?(?:пойду|пошел|пошла|пора) спать|(?:я )?спать пошел|(?:я )?спать пошла|я спать",
   "давай, спокойной","спокойной ночи)","давай, высыпайся","споки","давай, до завтра"),
  intent("(?:я )?(?:пойду|пошел|пошла) (?:поем|есть|кушать|жрать|ужинать|обедать)",
   "давай, приятного","приятного)","давай, приятного аппетита","о, приятного","иди поешь)"),
  intent("(?:как дела|как у тебя дела|как делишки|как жизнь|как оно|как сам|как сама)",
   "нормально, ты как?","да потихоньку, у тебя как?","вроде норм, ты как?","живём потихоньку)","да нормально вроде, у тебя как?"),
  intent("(?:что делаешь|чего делаешь|че делаешь|чем занимаешься|чем занят|чем занята)",
   "да так, тут пока. ты как?","пока ничего особенного","да вот, сижу пока","да ничем особо, ты что делаешь?","тут пока, ты как?"),
  intent("(?:я )?(?:устал|устала|заебался|заебалась|вымотался|вымоталась)",
   "передохни немного","понимаю, отдохни хоть","бывает, сделай перерыв","давай выдохни немного","отдохни, игра никуда не денется"),
  intent("(?:я )?(?:вернулся|вернулась|снова тут|опять тут)",
   "о, с возвращением","о, ты тут)","ну привет)","а, вот ты где","с возвращением)"),
  intent("(?:я тут|я здесь|я на месте)",
   "ага","окей)","о, ты тут)","угу","понял"),
  intent("(?:я )?(?:отойду|отошел|отошла|афк|на минутку отойду)",
   "ага","окей","давай","ок)","понял"),
  intent("(?:что нового|че нового|чего нового)",
   "да ничего особенного, у тебя как?","да так, потихоньку всё","пока вроде без новостей)","да вроде всё как обычно","ничего нового, а у тебя?"),
  intent("(?:(?:у меня|что то) )?(?:лагает|лаги|пинг скачет|все лагает)",
   "сильно?","давно так?","а сейчас тоже?","блин, неприятно","пинг сильно скачет?"),
  intent("(?:извини|извините|прости|простите|сорян|сори|сорри)",
   "да ничё","да ладно)","всё нормально","не парься","да забей")
 );
 static String choose(String input,String previous,Random random){return choose(input,null,previous,random);}
 static String choose(String input,String previousNpc,String previous,Random random){
  if(input==null||!LocalChatBanks.maySpeak())return null;
  String text=input.toLowerCase(Locale.ROOT).replace('ё','е').replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
  String prior=previousNpc==null?"":previousNpc.toLowerCase(Locale.ROOT).replace('ё','е');
  String priorWords=prior.replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
  if(priorWords.matches("(?s).*(?:как(?: у тебя)? дела|как жизнь|как оно|как сам|как сама|у тебя как|ты как|как ты)$")){
   if(text.matches("(?:(?:да|ну|вроде|да вроде) )?(?:норм|нормально|нормас|хорошо|потихоньку|помаленьку|все норм|все нормально|все ок|все окей)(?: (?:а )?(?:ты|ты как|у тебя|у тебя как|сам|сам как|сама|сама как))?")){
    List<String> answers=text.matches(".* (?:ты|ты как|у тебя|у тебя как|сам|сам как|сама|сама как)")?List.of("у меня тоже нормально)","да я тоже потихоньку","тоже всё норм"):
     List.of("ну и хорошо)","отлично","ну и отлично");
    return different(answers,previous,random);
   }
   if(text.matches("(?:не очень|так себе|плохо|не особо)"))return different(List.of("чё такое?","что случилось?","что-то произошло?"),previous,random);
  }
  String question=prior.replaceAll("[^\\p{L}\\p{N}]+"," ").strip().replaceAll("(?U)\\bкто нибудь\\b","ктонибудь");
  if(prior.contains("?")&&!Pattern.compile("(?U)\\b(?:где|когда|почему|как|кто|чей|сколько|какой|какая|какие|что|куда|откуда|зачем)\\b").matcher(question).find()){
   if(text.matches("(?:да|ага|угу|нет|неа)"))return different(List.of("ага","а, ясно","окей","понял"),previous,random);
   if(text.matches("(?:не знаю|хз|без понятия)"))return different(List.of("а, понятно","ясно, спасибо","ладно, спасибо"),previous,random);
  }
  for(Intent intent:INTENTS)if(intent.pattern().matcher(text).matches()){
   return different(intent.answers(),previous,random);
  }
  return null;
 }
 private static String different(List<String> answers,String previous,Random random){int start=random.nextInt(answers.size());for(int i=0;i<answers.size();i++){String answer=answers.get((start+i)%answers.size());if(!answer.equals(previous))return answer;}return null;}
 static String unknown(String previous,Random random){if(!LocalChatBanks.maySpeak())return null;return different(List.of("не понял, повтори?","чё имеешь в виду?","погоди, я не понял","о чём речь?","не совсем понял тебя"),previous,random);}
 private HumanChatFallback(){}
}
