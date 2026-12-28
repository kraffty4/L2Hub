# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Роли в пати словами: кого просит крик, кто подходит, чего не слышать. Настоящий PhantomPartyRoles без сервера."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

from tests.guest_stub import with_guests


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = ROOT / "phantoms/core/java/org/l2jmobius/gameserver/managers/phantom"


def body(name):
    return (PACKAGE / (name + ".java")).read_text(encoding="utf-8")


def plain(source):
    """Класс без package и импортов: всё лежит в одном файле."""
    return re.sub(r"(?m)^(?:package|import) .*$", "", source)


def method(source, signature):
    start = source.index("\t" + signature)
    return source[start:source.index("\n\t}", start) + 3] + "\n"


def run_java(test, name, source):
    homes = [Path(os.environ["JAVA_HOME"])] if os.getenv("JAVA_HOME") else []
    homes += (ROOT / "runtime").glob("jdk-*")
    exe = "java.exe" if os.name == "nt" else "java"
    java = next((d / "bin" / exe for d in homes if (d / "bin" / exe).is_file()), None)
    if java is None:
        test.skipTest("Нужен JDK 21+ в runtime или JAVA_HOME")
    with tempfile.TemporaryDirectory() as tmp:
        file = Path(tmp) / (name + ".java")
        file.write_text(with_guests(source), encoding="utf-8")
        result = subprocess.run([str(java), "-ea", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", str(file)],
                                timeout=90, capture_output=True, encoding="utf-8", errors="replace")
        test.assertEqual(result.returncode, 0, result.stdout + result.stderr)


# крик → кого просят, по порядку
WANTS = {
    "нужен хил": "HEALER", "лфм нужен дд": "DAMAGE", "ищем танка": "TANK", "need healer": "HEALER", "нужны хилы и танки": "HEALER,TANK",
    "лфм ее": "ELDER", "нужен бп": "BISHOP", "ищу паладина": "PALADIN", "нужен лук": "ARCHER", "нужен мага": "MAGE", "лфм 2дд": "DAMAGE",
    # саппорты полным словом — где угодно
    "нужен бафер": "BUFFER", "ищем баффера в крумы": "BUFFER", "need buffer": "BUFFER", "нужен профет": "PROPHET", "ищу профета 52+": "PROPHET",
    "нужен свс": "SINGER", "лфм sws": "SINGER", "ищу певца": "SINGER", "нужен сонгер": "SINGER", "need swordsinger": "SINGER", "нужен sword singer": "SINGER",
    "ищем танцора": "DANCER", "нужен дэнсер": "DANCER", "need bladedancer": "DANCER", "нужен варкраер": "WARCRYER", "нужен варкрай": "WARCRYER",
    "нужен оверлорд": "OVERLORD", "need overlord": "OVERLORD", "нужен шаман": "SHAMAN", "нужен соулбрейкер": "SOUL_BREAKER", "нужен саппорт": "SUPPORT",
    # сокращения — там, где просят людей
    "нужен пп": "PROPHET", "need pp": "PROPHET", "нужен бд": "DANCER", "ищу бд 40+": "DANCER", "нужен вк": "WARCRYER", "нужен ол": "OVERLORD", "need ol": "OVERLORD",
    "need wc": "WARCRYER", "нужен сб": "SOUL_BREAKER", "нужен танк и бд": "TANK,DANCER", "лфм пп бд свс": "PROPHET,DANCER,SINGER",
    "лфм на кач 40+, бд и ол": "DANCER,OVERLORD", "нужен срочно пп": "PROPHET", "нужны 2 дд, пп": "DAMAGE,PROPHET", "нужен хороший вк": "WARCRYER",
    "бд нужен": "DANCER", "пп, бд нужны": "PROPHET,DANCER", "lfm sb 40+": "SOUL_BREAKER", "lfm pp and sb": "PROPHET,SOUL_BREAKER", "НУЖЕН ПП": "PROPHET", "нужен ВК/ОЛ": "WARCRYER,OVERLORD",
    "нужен шилен найт": "SHILLIEN_KNIGHT", "нужен шилен": "SHILLIEN_ELDER", "нужен скс": "", "нужен ск": "SHILLIEN_KNIGHT",
    # по имени
    "нужен некр": "NECROMANCER", "ищу глада": "GLADIATOR", "нужен суммонер": "SUMMONER", "нужен тиран": "TYRANT", "нужен дестр": "DESTROYER", "need warlord": "WARLORD",
    # отрицания
    "нужен дд, хил не нужен": "DAMAGE", "лфм, хилов не надо": "", "лфм без бд": "", "лфм без бд и свс, нужен пп": "PROPHET", "не нужен хил, нужен танк": "TANK",
    "нужен дд, баффер есть": "DAMAGE", "лфм бд, пп не нужен": "DANCER", "lfm dd, no healer": "DAMAGE", "lfm, don't need pp, need tank": "TANK",
    "не нужны пп и ол, нужен хил": "HEALER", "нужен дд, у нас есть вк": "DAMAGE", "бафера не берём, нужен танк": "TANK", "без хила никуда, нужен срочно": "HEALER",
    "нужен хил есть место": "HEALER", "без бд, свс нужен": "SINGER", "не нужен хил, дд нужен": "DAMAGE", "lfm we have pp need bd": "DANCER",
    # новые слова — тоже через просьбу, но место и прилагательное ей не мешают
    "в крумы нужен бафер": "BUFFER", "нужен в крумы бафер": "BUFFER", "нужны люди: хил, танк, бд": "HEALER,TANK,DANCER", "нужен норм пп": "PROPHET", "нужен адекватный и быстрый танк": "TANK",
    "собираю пати на рб, бд пп": "DANCER,PROPHET", "лфм да": "DARK_AVENGER", "нужен да 40+": "DARK_AVENGER", "нужен хил и да": "HEALER,DARK_AVENGER", "лфм тк": "TEMPLE_KNIGHT", "нужен тк с ресом": "TEMPLE_KNIGHT",
    "лфм, пп не хватает": "PROPHET", "лфм не хватает хила": "HEALER", "без хила тяжело, лфм": "HEALER", "лфм нет хила": "HEALER", "нужен пп уже час": "PROPHET", "нужен пп забафать": "PROPHET",
    # вычеркнутая роль рядом с названной
    "нужен баффер, не пп": "BUFFER", "нужен баффер, но без бд": "BUFFER", "нужен дд, без луков": "DAMAGE",
    # с числами и временем
    "need healer for 80+ party": "HEALER", "нужен хил на рб через 30 минут": "HEALER", "need pp for 40 lvl spot": "PROPHET", "нужен свс, пп есть, кач 2 часа": "SINGER",
    # сам о себе
    "свс 40 нужна пати": "", "нужна пати бд 45": "", "need party, sws 52": "", "need pt, healer 40": "", "нужна пати, я бд 45": "", "нужна пати, нужен хил": "HEALER",
    "мы пп и свс, нужен дд": "DAMAGE", "я хил, нужен дд": "DAMAGE", "я хил ищу дд": "DAMAGE", "пп и свс ищут танка": "TANK", "ищу клан, я хил 76": "", "ищу клан, свс 60": "",
    "пп 52 ищу пати": "", "ищу пати, свс 40": "", "хил ищу пати": "", "ищу пати, нужен хил": "HEALER", "лфп бд 45": "",
}
# обычный разговор: ни одной роли
SILENT = (
    "нужен совет", "ищу группу вк", "нужен админ вк", "скинь вк, ищу тебя", "пишите в вк, нужен человек", "ищем людей в вк", "нужна ссылка на вк", "нужен мой вк",
    "нужен пол дома", "нужно больше золота", "ищу волка", "нужна обложка", "need help with my bd", "need sb to help", "need a bold plan", "нужен апп", "ищу кооп",
    "нужен бэкап бд", "нужна бд сервера", "ищу пати на сб", "нужен баф", "нужны бафы на рб", "ищу бафф", "need buffs", "нужен некр сет", "ищу глад свитки",
    "нужен опыт", "ищу соседа", "нужен вк.com", "приходи на бд ко мне, нужен торт", "кто на бд?", "оверпрайс, нужен скид", "нужна колбаса", "нужен вкус", "нужен болт",
    "певучий голос",
    # «лфм» с обычными словами: роли нет, идут двое любых
    "лфм, да хоть кто", "лфм в крумы, да побыстрее", "лфм тк скучно", "лфм ск нас уже", "лфм ск мест", "лфм на сб", "лфм бд не важен", "lfm sb come", "need sb for party", "need sb plz", "lfm all, need sb", "lfm da best party",
    # не человек, а вещь, дело или «её»
    "ищу ее уже час", "нужна ее помощь", "мне нужно ее найти", "нужно ее убить, дам 100к", "need help to kill Timak Orc Overlord", "ищу помощь убить 20 Timak Orc Shaman", "нужны хилки", "нужен хилый моб для кача", "need healing potions",
    "нужен совет хилу 40", "нужен совет как качать хила", "как качать свс нужен гайд", "нужна помощь бишопу с квестом", "нужен квест на профу бишопа", "нужна профа певца, где квест", "need info about bladedancer", "ищу учителя для профета",
    "ищу тирана который меня убил", "нужен маг совет", "нужно в маг лавку", "нужен лук ц грейда", "нужен сет на хила 500к", "нужна пушка для певца 1кк", "нужны бафы свс", "нужен бафф от пп", "нужны танцы",
)

CHECK = r"""
public class RolesTest {
    static String names(java.util.List<PhantomPartyRoles.Part> parts) {
        final StringBuilder sb = new StringBuilder();
        for (PhantomPartyRoles.Part p : parts) sb.append(sb.isEmpty() ? "" : ",").append(p.name());
        return sb.toString();
    }
    static void wants(String text, String want) {
        final String got = names(PhantomPartyRoles.wants(text));
        if (!got.equals(want)) { bad++; System.out.println("«" + text + "»: ждали [" + want + "], вышло [" + got + "]"); }
    }
    static void fits(boolean want, String text, String role, String cls) {
        if (PhantomPartyRoles.fits(false, PhantomPartyRoles.wants(text), PhantomPartyRoles.rejected(text), role, cls) != want) { bad++; System.out.println("fits «" + text + "» " + cls + ": ждали " + want); }
    }
    static void same(Object want, Object got) { if (!want.equals(got)) { bad++; System.out.println("ждали " + want + ", вышло " + got); } }
    static int bad;
    public static void main(String[] args) {
        // Перечисление первым: порядок загрузки классов не ломает разбор.
        same("BUFFER", PhantomPartyRoles.Part.BUFFER.name());
//CASES
        same("DANCER,SINGER", names(PhantomPartyRoles.rejected("лфм без бд и свс, нужен пп")));
        same("", names(PhantomPartyRoles.rejected("нужен пп")));

        // Кто подходит: названная ветка саппорта — только она, танк и маг — на худой конец любой.
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SINGER, "BUFFER", "SWORD_MUSE"));
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SINGER, "BUFFER", "SWORDSINGER"));
        same(-1, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SINGER, "BUFFER", "HIEROPHANT"));
        same(-1, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SOUL_BREAKER, "DAMAGE", "SAGITTARIUS"));
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SOUL_BREAKER, "DAMAGE", "FEMALE_SOUL_HOUND"));
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SOUL_BREAKER, "DAMAGE", "SOUL_BREAKER"));
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SHAMAN, "BUFFER", "DOOMCRYER"));
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.BUFFER, "BUFFER", "DOMINATOR"));
        same(-1, PhantomPartyRoles.rank(PhantomPartyRoles.Part.BUFFER, "HEALER", "CARDINAL"));
        same(1, PhantomPartyRoles.rank(PhantomPartyRoles.Part.PALADIN, "TANK", "SHILLIEN_TEMPLAR"));
        same(1, PhantomPartyRoles.rank(PhantomPartyRoles.Part.ARCHER, "DAMAGE", "TITAN"));
        same(0, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SUPPORT, "HEALER", "CARDINAL"));
        same(1, PhantomPartyRoles.rank(PhantomPartyRoles.Part.SUPPORT, "BUFFER", "HIEROPHANT"));

        if (!PhantomPartyRoles.bars(PhantomPartyRoles.Part.SUPPORT, "BUFFER", "HIEROPHANT") || !PhantomPartyRoles.bars(PhantomPartyRoles.Part.DANCER, "BUFFER", "SPECTRAL_DANCER") || PhantomPartyRoles.bars(PhantomPartyRoles.Part.DANCER, "BUFFER", "HIEROPHANT")
            || PhantomPartyRoles.bars(PhantomPartyRoles.Part.PALADIN, "TANK", "HELL_KNIGHT") || PhantomPartyRoles.bars(PhantomPartyRoles.Part.HEALER, "BUFFER", "HIEROPHANT")) { bad++; System.out.println("bars"); }
        // Своё слово роли крик и отказ понимают — на этом стоит самопроверка PARTYROLES.
        for (PhantomPartyRoles.Part p : PhantomPartyRoles.Part.values()) {
            if (p == PhantomPartyRoles.Part.SHILLIEN_KNIGHT || p == PhantomPartyRoles.Part.SHILLIEN_ELDER) continue;
            wants("лфм нужен " + p.ru(), p.name()); wants("lfm need " + p.en(), p.name());
            same(p.name(), names(PhantomPartyRoles.rejected("лфм, " + p.ru() + " не нужен")));
        }

        // Вычеркнутый не идёт и тогда, когда назван кто-то ещё; прямо названная ветка сильнее.
        fits(false, "нужен баффер, пп не нужен", "BUFFER", "HIEROPHANT"); fits(true, "нужен баффер, пп не нужен", "BUFFER", "SWORD_MUSE");
        fits(false, "нужен баффер, но без бд", "BUFFER", "SPECTRAL_DANCER"); fits(false, "нужен дд, магов не берем", "DAMAGE", "ARCHMAGE"); fits(true, "нужен дд, магов не берем", "DAMAGE", "TITAN");
        fits(false, "нужен саппорт, хил не нужен", "HEALER", "CARDINAL"); fits(true, "нужен саппорт, хил не нужен", "BUFFER", "HIEROPHANT");
        fits(true, "хилов не надо, бп нужен", "HEALER", "CARDINAL"); fits(false, "хилов не надо, бп нужен", "HEALER", "EVA_SAINT");
        fits(false, "лфм без бд", "BUFFER", "SPECTRAL_DANCER"); fits(true, "лфм без бд", "TANK", "PALADIN"); fits(false, "нужен хил", "TANK", "PALADIN");

        // Роль живого — по классу: профет не маг, оверлорд не хилер, свс не танк.
        for (String c : "PROPHET HIEROPHANT OVERLORD DOMINATOR WARCRYER DOOMCRYER SWORDSINGER SWORD_MUSE BLADEDANCER SPECTRAL_DANCER ORC_SHAMAN".split(" ")) same("BUFFER", PhantomPartyRoles.role(c));
        for (String c : "BISHOP CARDINAL ELDER EVA_SAINT SHILLIEN_ELDER SHILLIEN_SAINT CLERIC ORACLE SHILLIEN_ORACLE".split(" ")) same("HEALER", PhantomPartyRoles.role(c));
        for (String c : "PALADIN PHOENIX_KNIGHT HELL_KNIGHT DARK_AVENGER EVA_TEMPLAR SHILLIEN_TEMPLAR KNIGHT ELVEN_KNIGHT PALUS_KNIGHT TEMPLE_KNIGHT".split(" ")) same("TANK", PhantomPartyRoles.role(c));
        for (String c : "MALE_SOUL_HOUND TITAN SAGITTARIUS ARCHMAGE DUELIST TRICKSTER".split(" ")) same("DAMAGE", PhantomPartyRoles.role(c));

        same("SINGER", PhantomPartyRoles.seat("BUFFER", "SWORD_MUSE"));
        same("SHAMAN", PhantomPartyRoles.seat("BUFFER", "DOMINATOR"));
        same("SHAMAN", PhantomPartyRoles.seat("BUFFER", "WARCRYER"));
        same("PROPHET", PhantomPartyRoles.seat("BUFFER", "HIEROPHANT"));
        same("HEALER", PhantomPartyRoles.seat("HEALER", "CARDINAL"));
        same("", PhantomPartyRoles.seat("DAMAGE", "TITAN"));
        same("свс", PhantomPartyRoles.word("BUFFER", "SWORD_MUSE"));
        same("ол", PhantomPartyRoles.word("BUFFER", "DOMINATOR"));
        same("баффер", PhantomPartyRoles.word("BUFFER", "ORC_SHAMAN"));
        same("соулбрейкер", PhantomPartyRoles.word("DAMAGE", "MALE_SOUL_HOUND"));
        same("хил", PhantomPartyRoles.word("HEALER", "CARDINAL"));
        same("танк", PhantomPartyRoles.word("TANK", "PALADIN"));
        same("профет, пп: бафер", PhantomPartyRoles.note("HIEROPHANT"));
        same("", PhantomPartyRoles.note("TITAN"));
        same("танк, хил и баффер", PhantomPartyRoles.list(java.util.List.of("танк", "хил", "баффер"), "и"));
        same("танк", PhantomPartyRoles.list(java.util.List.of("танк"), "и"));

        // Длинная строка цифр и слов разбирается сразу.
        final long at = System.nanoTime();
        PhantomPartyRoles.wants("нужен " + "1".repeat(120) + " " + "хороший ".repeat(30) + "вкк");
        if (((System.nanoTime() - at) / 1000000) > 500) { bad++; System.out.println("разбор долгий"); }
        assert bad == 0 : bad;
    }
}
"""

LFM = r"""
class LfmTest {
//CODE
    static void is(boolean want, String text) { if (isLfm(text) != want) { bad++; System.out.println("isLfm «" + text + "»: ждали " + want); } }
    static int bad;
    public static void main(String[] args) {
        for (String s : new String[] {"лфм", "нужен хил", "ищу пати", "go lfm", "лфм без бд", "лфм, хил не нужен", "не нужен хил, нужен дд", "нужен свс", "собираю пати на рб", "го на рб без бд"}) is(true, s);
        for (String s : new String[] {"хил не нужен", "хил не нужен, нужен совет", "не нужны бд", "без пп", "кому нужен пп", "кому нужны свс", "кому нужен вк", "кому нужен хил", "ищу книгу", "привет", "вк"}) is(false, s);
        assert bad == 0 : bad;
    }
}
"""


class PartyRolesTest(unittest.TestCase):
    def test_words(self):
        cases = "".join('        wants("%s", "%s");\n' % (text, want) for text, want in [*WANTS.items(), *((text, "") for text in SILENT)])
        run_java(self, "RolesTest", "import java.util.*;import java.util.function.*;import java.util.regex.*;\n" + CHECK.replace("//CASES", cases) + plain(body("PhantomPartyRoles")))

    def test_call_for_people(self):
        source = body("PhantomHunterManager")
        fields = "\n".join(re.findall(r"(?m)^\tprivate static final (?:String (?:START|END|ROLE_WORD)|Pattern (?:LFM|WANT_PARTY|RAID_WORD|RAID_GATHER|OFFERING_OWN_ROLE|SEEKING_ITEM_OR_ADVICE)) = .*$", source))
        code = fields + "".join(method(source, s) for s in ("static boolean isLfm(", "static boolean raidCall(", "static String recruitmentText(", "private static boolean gathering("))
        run_java(self, "LfmTest", "import java.util.*;import java.util.function.*;import java.util.regex.*;\n" + LFM.replace("//CODE", code) + plain(body("PhantomPartyRoles")))


if __name__ == "__main__":
    unittest.main()
