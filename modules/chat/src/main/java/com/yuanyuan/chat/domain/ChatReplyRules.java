package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatClaims.Claim;
import com.yuanyuan.chat.domain.ChatClaims.Found;
import com.yuanyuan.chat.domain.ReplyText.Sentence;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * AI 回答发给买家之前的第一层检查：代码硬底线（设计 22-B2B 贸易站 §7.3，b2b-#35）。纯代码、不读库，只管<b>可以机械判定</b>的：
 *
 * <ul>
 *   <li>数字：每个数字要么紧跟允许的单位（件数、尺寸、材质百分比…），要么是与公开原文一致的断言，否则拦（金额、时间、折扣、起订量）；
 *   <li>具体日期、免费、库存、认证的明示说法：没有公开原文就拦；“取决于 / 需书面确认 / 无法确认”与问买家的话放行；
 *   <li>声称已经做了做不了的事（已下单、已预留、经理已批）、货源平台、工厂、产地、内部词、联系方式、询盘与订单的编号和状态一律拦；
 *   <li>链接剥掉；只认中英文。
 * </ul>
 *
 * <p>换一种说法的承诺（“您给的数可以做”“活动前肯定到”）这里<b>拦不住</b>，由第二层模型复核（{@code b2b-chat-review}）管；两层都过才发给买家。
 * 所以这里误杀要低：只为语义堆词一律不加。
 */
public final class ChatReplyRules {

    static final int MAX_LENGTH = 2000;

    /** 公开邮箱换成的固定词（送审、查联系方式时用）。 */
    static final String PUBLIC_EMAIL = "(our public email)";

    private ChatReplyRules() {}

    public enum Violation {
        BLANK,
        TOO_LONG,
        LANGUAGE,
        /** 金额、免费。 */
        MONEY,
        DISCOUNT,
        /** 时长、具体日期。 */
        TIME,
        STOCK,
        CERTIFICATION,
        /** 说不清来历的数字，含对不上的起订量。 */
        NUMBER,
        /** 声称已经做了 AI 做不了的事。 */
        CLAIMED_ACTION,
        /** 货源平台、工厂、供应商、产地、进价。 */
        SOURCING,
        /** 内部词、提示词、标签。 */
        INTERNAL,
        /** 让买家加联系方式、留站外联系方式。 */
        CONTACT,
        /** 询盘 / 报价 / 订单的编号或状态：AI 没有这些数据。 */
        ACCOUNT_DATA,
        UNKNOWN_REF;

        /** 属于“需书面确认”的承诺性断言。 */
        public boolean commercial() {
            return switch (this) {
                case MONEY, DISCOUNT, TIME, STOCK, CERTIFICATION, NUMBER -> true;
                default -> false;
            };
        }
    }

    /** @param language 买家的语言（主标签）；不是 en / zh 时 answer 必须是英文 */
    public record Draft(String answer, String language, List<String> citedRefs) {}

    /** 原文里的一个断言与它所在的话：金额、认证要看说的是不是同一件东西。 */
    record Evidence(Claim claim, Set<String> before, Set<String> clause) {}

    /** 一份公开原文里能佐证回答的：肯定句的断言、整句与出现过的词。 */
    public static final class Source {

        final List<Evidence> evidence;
        final Set<Set<String>> sentences;
        final Set<String> words;
        /** 第一行（商品标题）的词。 */
        final Set<String> title;

        private Source(List<Evidence> evidence, Set<Set<String>> sentences, Set<String> words, Set<String> title) {
            this.evidence = evidence;
            this.sentences = sentences;
            this.words = words;
            this.title = title;
        }

        /** 疑问句什么也不佐证；否定、条件、可能、将来的句子不产生断言，只佐证整句照抄。 */
        public static Source of(String text) {
            List<Evidence> evidence = new ArrayList<>();
            Set<Set<String>> whole = new HashSet<>();
            Set<String> words = new HashSet<>();
            Set<String> title = Set.of();
            for (Sentence s : ReplyText.sentences(ChatText.lines(text))) {
                List<String> all = ReplyText.words(s.text());
                words.addAll(all);
                if (title.isEmpty()) {
                    title = ReplyText.content(s.text());
                }
                if (s.question()) {
                    continue;
                }
                whole.add(ReplyText.content(s.text()));
                if (ReplyText.UNCERTAIN.matcher(s.text()).find()) {
                    continue;
                }
                for (String c : ReplyText.clauses(s.text())) {
                    for (Found f : ChatClaims.find(c)) {
                        if (!f.claim().value().endsWith(":NONE")) {
                            evidence.add(new Evidence(
                                    f.claim(),
                                    ReplyText.content(c.substring(0, f.start())),
                                    ReplyText.contentWithout(c, f)));
                        }
                    }
                }
            }
            return new Source(List.copyOf(evidence), Set.copyOf(whole), Set.copyOf(words), title);
        }

        boolean says(Claim claim) {
            return evidence.stream().anyMatch(e -> e.claim().equals(claim));
        }
    }

    /**
     * 可以佐证的公开内容（由知识来源的当前版本预先算好）。
     *
     * @param items 各已发布商品的文案，第一行是标题（只对引用了它的回答有效）
     * @param articles 知识库各篇
     * @param emails 知识库里公开的邮箱（其余邮箱剥掉）
     * @param blockedTerms 运营配置的不得出现的词
     */
    public record Facts(
            Map<String, Source> items, List<Source> articles, Set<String> emails, List<String> blockedTerms) {

        public Facts {
            items = Map.copyOf(items);
            articles = List.copyOf(articles);
            emails = Set.copyOf(emails);
            blockedTerms = List.copyOf(blockedTerms);
        }
    }

    /** @param text 剥掉链接后的回答；有违规时不得使用 */
    public record Result(String text, String language, List<String> refs, Set<Violation> violations) {

        public boolean passed() {
            return violations.isEmpty();
        }

        /** 只因承诺性断言没过（换“需书面确认”文案）。 */
        public boolean onlyCommercial() {
            return !violations.isEmpty() && violations.stream().allMatch(Violation::commercial);
        }
    }

    public static Result check(Draft draft, Facts facts) {
        Set<Violation> out = EnumSet.noneOf(Violation.class);
        Set<String> refs = new LinkedHashSet<>();
        for (String ref : draft.citedRefs()) {
            String r = ref == null ? "" : ref.strip();
            if (facts.items().containsKey(r)) {
                refs.add(r);
            } else if (!r.isEmpty()) {
                out.add(Violation.UNKNOWN_REF);
            }
        }
        String raw = draft.answer() == null ? "" : draft.answer();
        if (raw.length() > MAX_LENGTH) {
            return new Result("", "en", List.of(), EnumSet.of(Violation.TOO_LONG));
        }
        String text = ReplyLinks.stripLinks(raw, facts);
        String language = ChatLanguages.detect(text, "en");
        if (!ChatLanguages.hasLetters(text)) {
            out.add(Violation.BLANK);
        } else if (!languageOk(text, language, draft.language(), facts)) {
            out.add(Violation.LANGUAGE);
        }
        // 剥链接之前、之后都看：剥掉一段可能把两边拼成新的意思，平台网址里的名字也算
        for (String scan : new LinkedHashSet<>(
                List.of(ChatText.lines(raw), ChatText.joined(raw), ChatText.lines(text), ChatText.joined(text)))) {
            ReplyForbidden.forbidden(scan, facts.blockedTerms(), out);
        }
        // 要发出去的文字里除了公开邮箱不许再有任何联系方式的形状：复核看到的必须就是买家看到的，不能先脱敏再送审
        String shown = ReplyLinks.withoutPublicEmails(text, facts.emails());
        for (String scan : new LinkedHashSet<>(List.of(ChatText.lines(shown), ChatText.joined(shown)))) {
            if (ReplyForbidden.CONTACT.matcher(scan).find()) {
                out.add(Violation.CONTACT);
            }
            ReplyForbidden.claimed(scan, out);
        }
        if (ChatPiiScrubber.found(shown)) {
            out.add(Violation.CONTACT);
        }
        if (ReplyForbidden.ORIGIN.matcher(text.replaceAll("\\s+", " ")).find()) {
            out.add(Violation.SOURCING);
        }
        ReplyBasis basis = new ReplyBasis(
                facts.articles(),
                refs.stream().map(facts.items()::get).toList(),
                refs.stream().map(r -> r.toLowerCase(Locale.ROOT)).toList());
        for (String scan : new LinkedHashSet<>(List.of(ChatText.lines(text), ChatText.joined(text)))) {
            ReplyAssertions.assertions(
                    ReplyLinks.withoutRefs(
                            ReplyLinks.withoutEmails(scan, facts.emails()),
                            facts.items().keySet()),
                    basis,
                    out);
        }
        if (ReplyForbidden.NUMBERED.matcher(raw.toUpperCase(Locale.ROOT)).find()) {
            out.add(Violation.ACCOUNT_DATA);
        }
        return new Result(text, "zh".equals(language) ? "zh" : "en", List.copyOf(refs), out);
    }

    /** 文本里公开的邮箱。 */
    public static Set<String> emails(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = ReplyLinks.EMAIL.matcher(text);
        while (m.find()) {
            out.add(m.group().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** 译文（不再过数字与明示词规则，也不再复核）仍不许带链接、平台名、内部词。 */
    public static boolean cleanTranslation(String translated, Facts facts) {
        Set<Violation> out = EnumSet.noneOf(Violation.class);
        ReplyForbidden.forbidden(ChatText.lines(translated), facts.blockedTerms(), out);
        ReplyForbidden.forbidden(ChatText.joined(translated), facts.blockedTerms(), out);
        return out.isEmpty() && ReplyLinks.stripLinks(translated, facts).equals(ReplyLinks.stripSpaces(translated));
    }

    // ---------------------------------------------------------------- 语言

    private static boolean languageOk(String text, String detected, String declared, Facts facts) {
        boolean zh = "zh".equals(detected);
        if (!zh) {
            Set<String> known = new HashSet<>();
            facts.articles().forEach(s -> known.addAll(s.words));
            facts.items().values().forEach(s -> known.addAll(s.words));
            if (!ChatLanguages.english(ReplyLinks.EMAIL.matcher(text).replaceAll(" "), known)) {
                return false;
            }
        }
        return "zh".equals(declared) == zh;
    }

    /** 送复核的文字：与要发出去的只差公开邮箱换成固定词（网关不认公开邮箱）。 */
    public static String forReview(String text, Facts facts) {
        return ReplyLinks.withoutPublicEmails(text, facts.emails());
    }
}
