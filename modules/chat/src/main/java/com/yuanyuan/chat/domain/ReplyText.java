package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatClaims.Found;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 把文字切成句子、小分句与实词，供 {@link ChatReplyRules} 各组规则共用。 */
final class ReplyText {

    private ReplyText() {}

    record Sentence(String text, boolean question) {}

    private static final Pattern SENTENCE_END = Pattern.compile("[!?。\\n]|\\.(?=\\s|$)");

    static List<Sentence> sentences(String folded) {
        List<Sentence> out = new ArrayList<>();
        Matcher m = SENTENCE_END.matcher(folded);
        int from = 0;
        while (m.find()) {
            if (m.start() > from) {
                out.add(new Sentence(
                        folded.substring(from, m.start()), m.group().equals("?")));
            }
            from = m.end();
        }
        if (from < folded.length()) {
            out.add(new Sentence(folded.substring(from), false));
        }
        return out;
    }

    private static final Pattern CLAUSE_END = Pattern.compile(
            "[,;:，、；：()\\[\\]\"/]|\\s-+\\s|\\b(?:and|so|but|however|though|although|while|because|since(?! (?:19|20)\\d\\d)|then|plus|also|yet|as well as)\\b"
                    + "|但是|但|不过|而且|并且|同时|所以|因此|然后|另外");

    /** 冒号：后面是数的不切（“MOQ: 100”要连着看）。 */
    static List<String> clauses(String sentence) {
        List<String> out = new ArrayList<>();
        Matcher m = CLAUSE_END.matcher(sentence);
        int from = 0;
        while (m.find()) {
            if (keepTogether(sentence, m)) {
                continue;
            }
            add(out, sentence.substring(from, m.start()));
            from = m.end();
        }
        add(out, sentence.substring(from));
        return out;
    }

    private static boolean keepTogether(String s, Matcher m) {
        String sep = m.group();
        if (sep.equals(":") || sep.equals("/")) {
            int next = m.end();
            while (next < s.length() && s.charAt(next) == ' ') {
                next++;
            }
            return next < s.length() && (Character.isDigit(s.charAt(next)) || "$€£¥".indexOf(s.charAt(next)) >= 0);
        }
        return false;
    }

    private static void add(List<String> out, String clause) {
        String c = clause.strip();
        if (!c.isEmpty()) {
            out.add(c);
        }
    }

    private static final Pattern WORD = Pattern.compile("[a-z0-9.%°$€£¥'-]+|\\p{IsHan}");

    static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = WORD.matcher(s);
        while (m.find()) {
            String w = m.group().replaceAll("^[.'-]+|[.'-]+$", "");
            if (!w.isEmpty()) {
                out.add(w);
            }
        }
        return out;
    }

    private static final Set<String> STOPWORDS = Set.of(
            "the", "a", "an", "our", "your", "we", "you", "it", "its", "is", "are", "was", "be", "of", "to", "for",
            "in", "on", "at", "with", "this", "that", "these", "those", "there", "please", "yes", "的", "了", "是", "我",
            "们", "您", "这", "款", "在");

    /** 实词（去掉虚词，去掉复数的 s）。 */
    static Set<String> content(String clause) {
        Set<String> out = new HashSet<>();
        for (String w : words(clause)) {
            if (!STOPWORDS.contains(w)) {
                out.add(w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w);
            }
        }
        return Set.copyOf(out);
    }

    /** 小分句去掉断言那一段与币种之后的实词。 */
    static Set<String> contentWithout(String clause, Found f) {
        return content(ChatClaims.CURRENCY_WORD
                .matcher(clause.substring(0, f.start()) + " " + clause.substring(f.end()))
                .replaceAll(" "));
    }

    /** 原文里这样的句子不产生断言：否定、条件、可能、将来。 */
    static final Pattern UNCERTAIN = Pattern.compile(
            "\\b(?:not|no|never|none|nothing|neither|nor|without|unless|if|when|whether|subject to|depend\\w*|may|might|can|could|will|would|shall|should|must|"
                    + "possibl\\w+|cannot|on request|upon request|except|excluding|approximately|more than|less than)\\b|\\b(?:up to|from|about|around|over|under) (?=[$€£¥\\d])|n't\\b"
                    + "|不|没|无|未|非|勿|莫|别|若|如|可能|也许|或许|视|取决|将|会|可以|能|约|左右|大概|起$|除");
}
