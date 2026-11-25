package com.yuanyuan.chat.domain;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 文字是什么语言的代码判定：只为“要不要翻译、能不能按中英文检查”，不追求精确。 */
public final class ChatLanguages {

    private static final Pattern CODE = Pattern.compile("[a-z]{2,3}");

    private static final Pattern WORD = Pattern.compile("[\\p{L}']+");

    private static final Set<String> ENGLISH = Set.of(
            "the", "a", "an", "and", "or", "to", "of", "for", "in", "on", "at", "with", "is", "are", "was", "be", "we",
            "you", "your", "our", "it", "this", "that", "these", "can", "will", "would", "could", "please", "yes",
            "not", "have", "has", "do", "does", "what", "which", "how", "i", "my", "if", "as", "by", "from", "they",
            "them", "there", "when", "may", "any", "more", "here", "thanks", "thank", "hello", "hi", "sure", "welcome");

    /** 常见拉丁字母语言的虚词（不与英文重合的）。 */
    private static final Set<String> FOREIGN = Set.of(
            "el",
            "la",
            "los",
            "las",
            "de",
            "del",
            "que",
            "para",
            "con",
            "una",
            "por",
            "es",
            "su",
            "sus",
            "nosotros",
            "podemos",
            "puede",
            "le",
            "les",
            "des",
            "du",
            "et",
            "pour",
            "avec",
            "est",
            "sont",
            "vous",
            "nous",
            "votre",
            "der",
            "das",
            "und",
            "für",
            "mit",
            "ist",
            "sind",
            "wir",
            "sie",
            "ihr",
            "nicht",
            "il",
            "di",
            "che",
            "sono",
            "possiamo",
            "os",
            "um",
            "uma",
            "não",
            "você",
            "bir",
            "için",
            "het",
            "een",
            "voor",
            "och",
            "på",
            "gracias",
            "merci",
            "danke",
            "bonjour",
            "hola",
            "sí",
            "olá",
            "obrigado",
            "oui");

    private ChatLanguages() {}

    /** 按文字判断：zh / ja / ko / ru / ar / th / he / hi；拉丁字母一律 en；没有字母返回 fallback。 */
    public static String detect(String text, String fallback) {
        int han = 0;
        int kana = 0;
        int hangul = 0;
        int cyrillic = 0;
        int arabic = 0;
        int thai = 0;
        int hebrew = 0;
        int devanagari = 0;
        int latin = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (!Character.isLetter(c)) {
                continue;
            }
            switch (Character.UnicodeScript.of(c)) {
                case HAN -> han++;
                case HIRAGANA, KATAKANA -> kana++;
                case HANGUL -> hangul++;
                case CYRILLIC -> cyrillic++;
                case ARABIC -> arabic++;
                case THAI -> thai++;
                case HEBREW -> hebrew++;
                case DEVANAGARI -> devanagari++;
                default -> latin++;
            }
        }
        if (kana > 0 && kana * 4 >= han) {
            return "ja";
        }
        // 一个汉字顶一个词：中文里夹英文型号仍是中文
        int words = Math.max(1, latin / 5);
        int best = Math.max(
                han,
                Math.max(hangul, Math.max(cyrillic, Math.max(arabic, Math.max(thai, Math.max(hebrew, devanagari))))));
        if (best == 0) {
            return latin == 0 ? fallback : "en";
        }
        if (latin > 0 && best * 2 < words) {
            return "en";
        }
        if (best == han) {
            return "zh";
        }
        if (best == hangul) {
            return "ko";
        }
        if (best == cyrillic) {
            return "ru";
        }
        if (best == arabic) {
            return "ar";
        }
        if (best == thai) {
            return "th";
        }
        return best == hebrew ? "he" : "hi";
    }

    /** 至少有一个字母（纯数字、符号、表情不用翻译）。 */
    public static boolean hasLetters(String text) {
        return text.codePoints().anyMatch(Character::isLetter);
    }

    /** 是不是英文（拉丁字母的其他语言不算）：虚词比一比；太短的只看有没有别的语言的虚词。 */
    public static boolean looksEnglish(String text) {
        if (!"en".equals(detect(text, "en"))) {
            return false;
        }
        int en = 0;
        int other = 0;
        int total = 0;
        var m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            total++;
            if (ENGLISH.contains(m.group())) {
                en++;
            } else if (FOREIGN.contains(m.group())) {
                other++;
            }
        }
        return total < 12 ? other == 0 || en > other : en > other;
    }

    /** 模型给的语言代码取主标签（zh-CN → zh）；不成形的返回 fallback。 */
    public static String primary(String code, String fallback) {
        if (code == null) {
            return fallback;
        }
        String c = code.strip().toLowerCase(Locale.ROOT).split("[-_]", 2)[0];
        return CODE.matcher(c).matches() ? c : fallback;
    }

    /** 提示词里写的目标语言名。 */
    public static String name(String code) {
        return switch (code) {
            case "zh" -> "Simplified Chinese";
            case "en" -> "English";
            default -> Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH);
        };
    }
}
