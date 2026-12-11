package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatReplyRules.Facts;
import java.util.Comparator;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** AI 回答里的链接与邮箱：剥掉链接，公开邮箱与参考编号换成固定词（见 {@link ChatReplyRules}）。 */
final class ReplyLinks {

    private ReplyLinks() {}

    static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+\\-]{1,64}+@[A-Za-z0-9\\-]{1,63}(?:\\.[A-Za-z0-9\\-]{1,63}){1,6}");

    private static final Pattern MARKDOWN_LINK = Pattern.compile("!?\\[([^\\]\\n]{0,200})]\\([^)\\n]{0,500}\\)");

    private static final Pattern URL = Pattern.compile(
            "(?i)\\b(?:h[tx]{2}ps?|ftp|mailto|tel)\\s?:\\s?/{0,2}\\s?[^\\s<>\"，。；、）)]*|\\bwww[.．。][^\\s<>\"，、；）)]+");

    /** 任何域名形状；右边是大写开头的词而左边是普通词的，当作漏了空格的句号。 */
    private static final Pattern DOMAIN = Pattern.compile(
            "(?<![\\p{L}\\p{N}@._-])(?:[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]{0,40}+)[.．。｡]){1,6}[A-Za-z]{2,24}+(?![\\p{L}\\p{N}@]|[.．。｡][\\p{L}\\p{N}])(?:[/?#][^\\s<>\"，。；、）)]*+)?");

    private static final Pattern DOT_WORD = Pattern.compile(
            "(?i)[a-z0-9-]{1,40}+\\s{0,2}[\\[(（{]?\\s{0,2}\\bdot\\b\\s{0,2}[\\])）}]?\\s{0,2}[a-z]{2,10}\\b");

    private static final Pattern PATH =
            Pattern.compile("(?<![^\\s(（])/[a-z0-9][\\w.-]*+(?:/[\\w.-]*+)*+(?=$|[\\s,.;!?)），。；！？])");

    private static final Pattern TAG = Pattern.compile("</?[a-zA-Z][^<>]{0,200}>");

    private static final Pattern HIDDEN = Pattern.compile("[\\p{Cf}\\uFE00-\\uFE0F]");

    static String stripLinks(String raw, Facts facts) {
        Set<String> emails = facts.emails();
        String s = HIDDEN.matcher(raw).replaceAll("");
        s = MARKDOWN_LINK.matcher(s).replaceAll("$1");
        s = TAG.matcher(s).replaceAll("");
        s = URL.matcher(s).replaceAll("");
        Matcher m = EMAIL.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            boolean known = emails.contains(m.group().toLowerCase(Locale.ROOT));
            m.appendReplacement(sb, known ? Matcher.quoteReplacement(m.group()) : "");
        }
        s = m.appendTail(sb).toString();
        s = domains(s, facts.items().keySet());
        s = DOT_WORD.matcher(s).replaceAll("");
        s = PATH.matcher(s).replaceAll("");
        return stripSpaces(s.replaceAll("\\(\\s*\\)|（\\s*）", ""));
    }

    private static String domains(String s, Set<String> refs) {
        Matcher m = DOMAIN.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String d = m.group();
            boolean sentence = d.matches("\\p{L}{2,40}[.。]\\p{Lu}\\p{Ll}+")
                    && !d.matches("(?i).*[.。](?:com|net|org|cn|co|io|ai|shop|store)");
            boolean shortForm = d.matches("(?i)e\\.g|i\\.e|u\\.s(?:\\.a)?|a\\.m|p\\.m");
            int dot = lastDot(d);
            String kept = sentence || shortForm ? d : "";
            // 句号后面紧跟参考编号（“可以的。VS-GC-101 …”）：“VS”不是顶级域名，是编号的开头；句号前面若还是域名照样剥
            if (kept.isEmpty() && refAt(s, m.start() + dot + 1, refs)) {
                kept = domains(d.substring(0, dot), refs) + d.substring(dot);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(kept));
        }
        return m.appendTail(sb).toString();
    }

    private static final String DOTS = ".．。｡";

    private static int lastDot(String d) {
        int at = -1;
        for (int i = 0; i < d.length(); i++) {
            if (DOTS.indexOf(d.charAt(i)) >= 0) {
                at = i;
            }
        }
        return at;
    }

    /** s 从 at 起是不是一个已发布商品的参考编号（不分大小写，各种横线都算）；后面不能再接英文字母、数字或横线（汉字可以紧贴）。 */
    private static boolean refAt(String s, int at, Set<String> refs) {
        for (String r : refs) {
            int end = at + r.length();
            if (r.isEmpty() || end > s.length()) {
                continue;
            }
            boolean same = true;
            for (int i = 0; i < r.length() && same; i++) {
                same = dash(Character.toLowerCase(s.charAt(at + i))) == dash(Character.toLowerCase(r.charAt(i)));
            }
            if (same && (end == s.length() || !refChar(s.charAt(end)))) {
                return true;
            }
        }
        return false;
    }

    private static char dash(char c) {
        return "‐‑‒–—―−－".indexOf(c) >= 0 ? '-' : c;
    }

    private static boolean refChar(char c) {
        return (c < 128 && Character.isLetter(c)) || Character.isDigit(c) || dash(c) == '-';
    }

    static String stripSpaces(String s) {
        return s.replaceAll("[ \\t]{2,}", " ")
                .replaceAll(" +([,.;!?，。；！？])", "$1")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
    }

    static String withoutPublicEmails(String text, Set<String> emails) {
        String s = text;
        for (String e : emails) {
            s = s.replaceAll("(?i)" + Pattern.quote(e), ChatReplyRules.PUBLIC_EMAIL);
        }
        return s;
    }

    /** 公开邮箱是知识库里的原文，里面的字不当断言看。 */
    static String withoutEmails(String folded, Set<String> emails) {
        String s = folded;
        for (String e : emails) {
            s = s.replace(e, "email");
        }
        return s;
    }

    static String withoutRefs(String folded, Set<String> refs) {
        String s = folded;
        for (String r : refs.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList()) {
            s = s.replaceAll("(?<![a-z0-9-])" + Pattern.quote(r.toLowerCase(Locale.ROOT)) + "(?![a-z0-9-])", "itemref");
        }
        return s;
    }
}
