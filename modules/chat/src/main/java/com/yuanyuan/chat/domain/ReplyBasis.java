package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatClaims.Found;
import com.yuanyuan.chat.domain.ChatClaims.Kind;
import com.yuanyuan.chat.domain.ChatReplyRules.Evidence;
import com.yuanyuan.chat.domain.ChatReplyRules.Source;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 回答的依据：知识库各篇与所引商品的公开原文，判定一个断言有没有出处。
 *
 * @param refs 所引商品的参考编号（小写），与 items 一一对应
 */
record ReplyBasis(List<Source> articles, List<Source> items, List<String> refs) {

    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern NOTHING = Pattern.compile("(?!)");
    private static final Set<String> FEE_FILLER =
            Set.of("applie", "apply", "charge", "charged", "cost", "fee", "per", "each");
    private static final Map<String, Pattern> FEE_ZH = Map.of(
            "SAMPLE",
            Pattern.compile("(?:我们|的|每款|每个款式|需|需要|要|会|收取|收|为|是|,|:)*(?:样品费用?|打样费用?)(?:的|需|需要|要|会|收取|收|为|是|按)*"));
    private static final Pattern CERT_FORM_WORD = Pattern.compile(
            "certif\\w*|approv\\w*|complian\\w*|conform\\w*|compl(?:y|ie)|regist\\w*|listed|mark(?:ed|ing)?|tested|report|audit\\w*|have|ha|hold|carry|fully|and|rule|standard");

    /** 与原文的一句完全一样（只差虚词与单复数）。 */
    boolean verbatim(String sentence) {
        Set<String> c = ReplyText.content(sentence);
        return c.size() >= 2
                && (articles.stream().anyMatch(s -> s.sentences.contains(c))
                        || items.stream().anyMatch(s -> s.sentences.contains(c)));
    }

    private java.util.stream.LongStream moqs() {
        return java.util.stream.Stream.concat(articles.stream(), items.stream())
                .flatMap(s -> s.evidence.stream())
                .filter(e -> e.claim().kind() == Kind.MOQ)
                .mapToLong(e -> ChatClaims.quantity(e.claim().value()));
    }

    boolean moqIs(long n) {
        return n > 0 && moqs().anyMatch(q -> q == n);
    }

    boolean moqAtMost(long n) {
        return n > 0 && moqs().anyMatch(q -> q > 0 && q <= n);
    }

    boolean supports(Found f, String clause) {
        return switch (f.claim().kind()) {
            case TIME -> articles.stream().anyMatch(s -> s.says(f.claim())) || item(f, clause);
            // 起订量只认所引商品
            case MOQ -> articles.stream().anyMatch(s -> s.says(f.claim())) || item(f, clause);
            case MONEY -> article(f, clause, ReplyBasis::sameFee) || item(f, clause);
            case CERTIFICATION -> article(f, clause, this::sameSubject) || item(f, clause);
        };
    }

    private interface Match {
        boolean test(Evidence e, Found f, String clause);
    }

    private boolean article(Found f, String clause, Match match) {
        return articles.stream()
                .flatMap(s -> s.evidence.stream())
                .filter(e -> e.claim().equals(f.claim()))
                .anyMatch(e -> match.test(e, f, clause));
    }

    /** 所引商品的文案；引用了几件的，认证与金额要说得出是哪一件。 */
    private boolean item(Found f, String clause) {
        for (int i = 0; i < items.size(); i++) {
            Source s = items.get(i);
            if (!s.says(f.claim())) {
                continue;
            }
            boolean loose = f.claim().kind() == Kind.TIME || f.claim().kind() == Kind.MOQ;
            if (items.size() == 1 || loose || ReplyText.content(clause).stream().anyMatch(s.title::contains)) {
                return true;
            }
        }
        return false;
    }

    /** 金额：原文里金额前面的限定词（sample fee）都在，没有原文之外的词；中文只认“样品费 30 美元”这样的短句。 */
    private static boolean sameFee(Evidence e, Found f, String clause) {
        if (HAN.matcher(clause).find()) {
            String rest = (clause.substring(0, f.start()) + clause.substring(f.end())).replace(" ", "");
            return FEE_ZH.getOrDefault(f.claim().value().split(":")[0], NOTHING)
                    .matcher(rest)
                    .matches();
        }
        Set<String> words = ReplyText.contentWithout(clause, f);
        Set<String> allowed = new HashSet<>(e.clause());
        allowed.addAll(FEE_FILLER);
        Set<String> needed = e.before().isEmpty() ? e.clause() : e.before();
        return words.containsAll(needed) && allowed.containsAll(words);
    }

    /** 认证：主语与原文相同；或说的就是所引的那一件，而原文说的是它。 */
    private boolean sameSubject(Evidence e, Found f, String clause) {
        Set<String> subject = withoutForm(ReplyText.contentWithout(clause, f));
        Set<String> source = withoutForm(e.clause());
        if (source.isEmpty() || subject.equals(source)) {
            return !subject.isEmpty() && subject.equals(source);
        }
        if (items.size() != 1) {
            return false;
        }
        Set<String> title = items.getFirst().title;
        Set<String> own = new HashSet<>(subject);
        own.remove("itemref");
        own.remove("they");
        return title.containsAll(source) && title.containsAll(own);
    }

    private static Set<String> withoutForm(Set<String> words) {
        Set<String> out = new HashSet<>(words);
        out.removeIf(w -> CERT_FORM_WORD.matcher(w).matches());
        return out;
    }
}
