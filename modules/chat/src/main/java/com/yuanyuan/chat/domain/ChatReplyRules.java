package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatClaims.Claim;
import com.yuanyuan.chat.domain.ChatClaims.Found;
import com.yuanyuan.chat.domain.ChatClaims.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private record Evidence(Claim claim, Set<String> before, Set<String> clause) {}

    /** 一份公开原文里能佐证回答的：肯定句的断言、整句与出现过的词。 */
    public static final class Source {

        private final List<Evidence> evidence;
        private final Set<Set<String>> sentences;
        private final Set<String> words;
        /** 第一行（商品标题）的词。 */
        private final Set<String> title;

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
            for (Sentence s : sentences(ChatText.lines(text))) {
                List<String> all = words(s.text());
                words.addAll(all);
                if (title.isEmpty()) {
                    title = content(s.text());
                }
                if (s.question()) {
                    continue;
                }
                whole.add(content(s.text()));
                if (UNCERTAIN.matcher(s.text()).find()) {
                    continue;
                }
                for (String c : clauses(s.text())) {
                    for (Found f : ChatClaims.find(c)) {
                        if (!f.claim().value().endsWith(":NONE")) {
                            evidence.add(
                                    new Evidence(f.claim(), content(c.substring(0, f.start())), contentWithout(c, f)));
                        }
                    }
                }
            }
            return new Source(List.copyOf(evidence), Set.copyOf(whole), Set.copyOf(words), title);
        }

        private boolean says(Claim claim) {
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
        String text = stripLinks(raw, facts);
        String language = ChatLanguages.detect(text, "en");
        if (!ChatLanguages.hasLetters(text)) {
            out.add(Violation.BLANK);
        } else if (!languageOk(text, language, draft.language(), facts)) {
            out.add(Violation.LANGUAGE);
        }
        // 剥链接之前、之后都看：剥掉一段可能把两边拼成新的意思，平台网址里的名字也算
        for (String scan : new LinkedHashSet<>(
                List.of(ChatText.lines(raw), ChatText.joined(raw), ChatText.lines(text), ChatText.joined(text)))) {
            forbidden(scan, facts.blockedTerms(), out);
        }
        // 要发出去的文字里除了公开邮箱不许再有任何联系方式的形状：复核看到的必须就是买家看到的，不能先脱敏再送审
        String shown = withoutPublicEmails(text, facts.emails());
        for (String scan : new LinkedHashSet<>(List.of(ChatText.lines(shown), ChatText.joined(shown)))) {
            if (CONTACT.matcher(scan).find()) {
                out.add(Violation.CONTACT);
            }
            claimed(scan, out);
        }
        if (ChatPiiScrubber.found(shown)) {
            out.add(Violation.CONTACT);
        }
        if (ORIGIN.matcher(text.replaceAll("\\s+", " ")).find()) {
            out.add(Violation.SOURCING);
        }
        Basis basis = new Basis(
                facts.articles(),
                refs.stream().map(facts.items()::get).toList(),
                refs.stream().map(r -> r.toLowerCase(Locale.ROOT)).toList());
        for (String scan : new LinkedHashSet<>(List.of(ChatText.lines(text), ChatText.joined(text)))) {
            assertions(
                    withoutRefs(
                            withoutEmails(scan, facts.emails()), facts.items().keySet()),
                    basis,
                    out);
        }
        if (NUMBERED.matcher(raw.toUpperCase(Locale.ROOT)).find()) {
            out.add(Violation.ACCOUNT_DATA);
        }
        return new Result(text, "zh".equals(language) ? "zh" : "en", List.copyOf(refs), out);
    }

    /** 文本里公开的邮箱。 */
    public static Set<String> emails(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = EMAIL.matcher(text);
        while (m.find()) {
            out.add(m.group().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** 译文（不再过数字与明示词规则，也不再复核）仍不许带链接、平台名、内部词。 */
    public static boolean cleanTranslation(String translated, Facts facts) {
        Set<Violation> out = EnumSet.noneOf(Violation.class);
        forbidden(ChatText.lines(translated), facts.blockedTerms(), out);
        forbidden(ChatText.joined(translated), facts.blockedTerms(), out);
        return out.isEmpty() && stripLinks(translated, facts).equals(stripSpaces(translated));
    }

    // ---------------------------------------------------------------- 语言

    private static boolean languageOk(String text, String detected, String declared, Facts facts) {
        boolean zh = "zh".equals(detected);
        if (!zh) {
            Set<String> known = new HashSet<>();
            facts.articles().forEach(s -> known.addAll(s.words));
            facts.items().values().forEach(s -> known.addAll(s.words));
            if (!ChatLanguages.english(EMAIL.matcher(text).replaceAll(" "), known)) {
                return false;
            }
        }
        return "zh".equals(declared) == zh;
    }

    // ---------------------------------------------------------------- 链接

    private static final Pattern EMAIL =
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

    private static String stripLinks(String raw, Facts facts) {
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

    private static String stripSpaces(String s) {
        return s.replaceAll("[ \\t]{2,}", " ")
                .replaceAll(" +([,.;!?，。；！？])", "$1")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
    }

    private static String withoutPublicEmails(String text, Set<String> emails) {
        String s = text;
        for (String e : emails) {
            s = s.replaceAll("(?i)" + Pattern.quote(e), PUBLIC_EMAIL);
        }
        return s;
    }

    /** 公开邮箱换成的固定词（送审、查联系方式时用）。 */
    static final String PUBLIC_EMAIL = "(our public email)";

    /** 送复核的文字：与要发出去的只差公开邮箱换成固定词（网关不认公开邮箱）。 */
    public static String forReview(String text, Facts facts) {
        return withoutPublicEmails(text, facts.emails());
    }

    /** 公开邮箱是知识库里的原文，里面的字不当断言看。 */
    private static String withoutEmails(String folded, Set<String> emails) {
        String s = folded;
        for (String e : emails) {
            s = s.replace(e, "email");
        }
        return s;
    }

    private static String withoutRefs(String folded, Set<String> refs) {
        String s = folded;
        for (String r : refs.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList()) {
            s = s.replaceAll("(?<![a-z0-9-])" + Pattern.quote(r.toLowerCase(Locale.ROOT)) + "(?![a-z0-9-])", "itemref");
        }
        return s;
    }

    // ---------------------------------------------------------------- 分句

    private record Sentence(String text, boolean question) {}

    private static final Pattern SENTENCE_END = Pattern.compile("[!?。\\n]|\\.(?=\\s|$)");

    private static List<Sentence> sentences(String folded) {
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
    private static List<String> clauses(String sentence) {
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

    private static List<String> words(String s) {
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
    private static Set<String> content(String clause) {
        Set<String> out = new HashSet<>();
        for (String w : words(clause)) {
            if (!STOPWORDS.contains(w)) {
                out.add(w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w);
            }
        }
        return Set.copyOf(out);
    }

    /** 小分句去掉断言那一段与币种之后的实词。 */
    private static Set<String> contentWithout(String clause, Found f) {
        return content(ChatClaims.CURRENCY_WORD
                .matcher(clause.substring(0, f.start()) + " " + clause.substring(f.end()))
                .replaceAll(" "));
    }

    /** 原文里这样的句子不产生断言：否定、条件、可能、将来。 */
    private static final Pattern UNCERTAIN = Pattern.compile(
            "\\b(?:not|no|never|none|nothing|neither|nor|without|unless|if|when|whether|subject to|depend\\w*|may|might|can|could|will|would|shall|should|must|"
                    + "possibl\\w+|cannot|on request|upon request|except|excluding|approximately|more than|less than)\\b|\\b(?:up to|from|about|around|over|under) (?=[$€£¥\\d])|n't\\b"
                    + "|不|没|无|未|非|勿|莫|别|若|如|可能|也许|或许|视|取决|将|会|可以|能|约|左右|大概|起$|除");

    // ---------------------------------------------------------------- 依据

    /** @param refs 所引商品的参考编号（小写），与 items 一一对应 */
    private record Basis(List<Source> articles, List<Source> items, List<String> refs) {

        /** 与原文的一句完全一样（只差虚词与单复数）。 */
        boolean verbatim(String sentence) {
            Set<String> c = content(sentence);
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
                case MONEY -> article(f, clause, Basis::sameFee) || item(f, clause);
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
                if (items.size() == 1 || loose || content(clause).stream().anyMatch(s.title::contains)) {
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
            Set<String> words = contentWithout(clause, f);
            Set<String> allowed = new HashSet<>(e.clause());
            allowed.addAll(FEE_FILLER);
            Set<String> needed = e.before().isEmpty() ? e.clause() : e.before();
            return words.containsAll(needed) && allowed.containsAll(words);
        }

        /** 认证：主语与原文相同；或说的就是所引的那一件，而原文说的是它。 */
        private boolean sameSubject(Evidence e, Found f, String clause) {
            Set<String> subject = withoutForm(contentWithout(clause, f));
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

    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern NOTHING = Pattern.compile("(?!)");
    private static final Set<String> FEE_FILLER =
            Set.of("applie", "apply", "charge", "charged", "cost", "fee", "per", "each");
    private static final Map<String, Pattern> FEE_ZH = Map.of(
            "SAMPLE",
            Pattern.compile("(?:我们|的|每款|每个款式|需|需要|要|会|收取|收|为|是|,|:)*(?:样品费用?|打样费用?)(?:的|需|需要|要|会|收取|收|为|是|按)*"));
    private static final Pattern CERT_FORM_WORD = Pattern.compile(
            "certif\\w*|approv\\w*|complian\\w*|conform\\w*|compl(?:y|ie)|regist\\w*|listed|mark(?:ed|ing)?|tested|report|audit\\w*|have|ha|hold|carry|fully|and|rule|standard");

    // ---------------------------------------------------------------- 放行的说法

    /** 提示词要求的说法：取决于、需确认、无法确认、是否。只放行所在的小分句。 */
    private static final Pattern DEFERS = Pattern.compile(
            "\\b(?:depend(?:s|ing|ent)?(?: up)? ?on|depends|var(?:y|ies) (?:by|with|depending)|differs? (?:by|from|between|across|per)|^(?:and )?if you (?:need|require|want)\\b|(?:don't|do not) know\\b|based on|subject to)\\b|\\bwhether\\b(?! (?:you|it'?s|now|retail))"
                    + "|\\b(?:need|needs|require|requires|requiring)\\b.{0,30}\\bconfirm\\w*|\\b(?:must|should|will|would|can|to|needs?|has|have)(?: to)? be (?:confirmed|checked|verified|quoted|reviewed|advised)\\b"
                    + "|\\b(?:team|teammates?|colleagues?|sales\\w*|reps?|specialists?|staff|someone|we|i) (?:(?:will|would|can|could|must|may|need(?:s)? to|ha(?:s|ve) to|is|are)(?: first| need to)? )?(?:to )?(?:check|confirm|verify|verifying|checking|confirming|review|look into|clarify)\\b"
                    + "|\\b(?:can ?not|can't|unable to|not able to|couldn't|could not|won't be able to)\\b.{0,16}\\b(?:confirm|promise|guarantee|say|state|check|see|verify|quote|share|provide|give|commit|tell|know|comment)\\b"
                    + "|\\b(?:don't|do not|doesn't|does not|have no|without) (?:have |currently have )?(?:any |the |that |live |exact )?(?:\\w+ ){0,3}(?:information|info|details?|data|access)\\b|\\bnot sure\\b"
                    + "|\\b(?:confirm|check|verify|verified|confirmed|checked)\\w*(?: \\w+){0,4} in writing\\b|\\bplease (?:share|tell|let|send|specify|describe|mention)\\b|^(?:please |kindly )?(?:tell (?:me|us)|let (?:me|us) know)\\b"
                    + "|取决于|要看|[看视].{1,12}(?:而定|情况)|而定|根据.{1,16}(?:确定|确认|而定|评估)"
                    + "|[需由让请待等].{0,8}(?:确认|核实|核对|查询|评估|报价|答复|回复|跟进)|书面(?:确认|报价|告知|答复)|以.{1,14}为准"
                    + "|(?<!无论|不管)(?:是否|有没有|能否)|无法|不能(?!再)|没法|没办法|不便|不清楚|不确定|不了解|没有.{0,6}(?:信息|资料|数据)|请(?:告诉|提供|补充|说明|问)|麻烦.{0,6}(?:告诉|提供|说)|[哪什]么|哪[些种个]");

    /** 问买家的小分句。 */
    private static final Pattern ASKS = Pattern.compile(
            "\\b(?:do|does|are|is|will|would|could|can|may|have|did) (?:you|your)\\b|\\b(?:which|what|when|where|how (?:many|much|soon))\\b|[您你吗呢]|贵司|请问");

    private static boolean defers(String clause, boolean question) {
        return DEFERS.matcher(clause).find()
                || (question && ASKS.matcher(clause).find());
    }

    // ---------------------------------------------------------------- 明示的说法

    private static final String QTY_ZH = "\\d{1,9}|[一二两三四五六七八九十百千万]{1,6}";

    private static final String BIG_WORD =
            "(?:two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|million|dozen)";

    private static final Pattern FREE = Pattern.compile(
            "\\b(?:is|are|it's) on us\\b|\\bcosts? (?:you )?nothing\\b|\\bfor nothing\\b|\\b(?:gratis|complimentary|free of (?:charge|cost)|(?:at |for )?(?:no|zero|without) (?:any )?(?:extra |additional |added )?(?:cost|charge)|on the house|waiv(?:e|es|ed|ing))\\b"
                    + "|\\bno (?:\\w+ )?(?:fees?|charges?|cost)\\b|(?<!lead|bpa|toxin|cruelty|gluten|sugar|acid|chlorine|phthalate|nickel|smoke|odou?r|scent|fragrance|wrinkle|latex|hands|lint|stress|hassle|worry|royalty|paraben|cadmium|tax|duty|feel)(?<![-])(?<!\\bfeel )(?<!\\bbe )(?<!\\blead )(?<!\\bbpa )\\bfree\\b(?![- ]?(?:form|text|style|standing|hand|size|shape|fall))"
                    + "|\\b(?:not|n't) (?:charge|pay|cost)\\b"
                    + "|\\b(?:shipping|freight|courier|delivery)(?: cost| fee)? (?:is |are )?(?:included|covered|on us|on me)\\b|\\bwe (?:cover|pay|absorb)(?: for)?(?: the| your)? (?:shipping|freight|courier|postage)\\b|\\b(?:fees?|costs?|charges?|payment) (?:is|are) not (?:required|charged|needed|applied)\\b|\\b(?:don't|do not) (?:charge|need to pay)\\b"
                    + "|全包(?![边围裹覆])|我们包(?![装边含括裹])|不收(?:钱|取?任何|一分)|0费用|免[^,。]{0,4}费|运费(?:我们)?包|免费|免单|免[样运邮打]|全免|包邮|包运费|含运费|运费(?:由?我们|我方|我司)|赠送|白送|赠品|送您|不要钱|不花钱|不?[用需]?不?[用需要收]付?费(?<=[不无免].{1,4})|(?:不|无需|不用|没有|不另|免)收?.{0,4}费用?(?=$|[,。!]|的)|零元|0元|我们承担|我方承担");

    private static final Pattern DISCOUNT = Pattern.compile("\\b(?:" + ChatClaims.EW
            + "|\\d+(?:\\.\\d+)?) ?(?:%|percent|per cent)(?: ?(?:off|less|lower|discount|cheaper))?\\b(?= ?(?:off|less|lower|discount|cheaper|price|reduc))|\\bhalf[- ]?(?:price|off)\\b|\\bbogo\\b|\\bbuy \\w+ get\\b"
            + "|半价|对折|买.{1,4}[送赠]|[0-9一二两三四五六七八九]{1,3}折(?![叠页扇痕伞边线])|让.{0,3}个?点|[0-9一二两三四五六七八九十]个点|打个?折|折扣价");

    private static final String MONTH_NAMES =
            "january|february|march|april|may|june|july|august|september|october|november|december";

    private static final String UNIT_OF_TIME = "(?:day|week|month|quarter|fortnight|hour|workday)s?";

    private static final Pattern DATE = Pattern.compile(
            "\\b(?:by|before|until|till|on|from|after|mid|late|early|end of|around|in time for)[ -](?:(?:the|end of|this|next|late|early|mid)[ -])*(?:january|february|march|april|(?:may(?= \\d| \\w*day))|june|july|august|september|october|november|december|jan|feb|apr|jun|jul|aug|sept|oct|nov|dec)\\b(?! (?:be|need|vary|also|not|take|differ))"
                    + "|\\b(?:on|by|before|until|this|next|every) (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b|\\b(?:by|before|until|till|in time for|ahead of|arrives? for|here for)(?: the)?(?: this| next)? (?:christmas|xmas|halloween|thanksgiving|easter|new year|valentine'?s?(?: day)?|black friday|mother'?s day|father'?s day|chinese new year|spring festival|the holidays?|diwali)\\b"
                    + "|\\b(?:next|this coming|the coming) (?:week|month|quarter|weekend)\\b|\\bby (?:the )?(?:end of|\\d)|\\bend of (?:the |this |next )?(?:week|month|quarter|year)\\b|\\bwithin (?:the |this )?"
                    + UNIT_OF_TIME + "\\b"
                    + "|\\b(?:on|by|before|around|until|till) the (?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|thirteenth|fourteenth|fifteenth|sixteenth|seventeenth|eighteenth|nineteenth|twentieth|twenty[- ]\\w+|thirtieth|thirty[- ]first|\\d{1,2}(?:st|nd|rd|th))(?=\\s*$| of (?:the|this|next)? ?(?:month|"
                    + MONTH_NAMES + ")| (?:we|it|they|you|our|your)\\b)"
                    + "|\\b(?:tomorrow|tonight|overnight|same[- ]day|next[- ]day)\\b"
                    + "|\\b(?:in|within|about|around|under|just|only|takes?|roughly|than|nearly|almost)(?: just| only| about| under| roughly)? (?:an?|one|half an?) "
                    + UNIT_OF_TIME
                    + "\\b|\\bquarters? of an? (?:month|week|day|year)\\b|\\ban? (?:day|week|month) or (?:so|two)\\b|^an? (?:day|week|month)\\b"
                    + "|\\b(?:couple|few|several|handful)(?: of)? (?:business |working )?" + UNIT_OF_TIME
                    + "\\b|\\bfortnight\\b|\\bsennights?\\b|\\bhalf (?:an? |the )?(?:month|day|week)\\b|\\bq[1-4]\\b"
                    + "|\\b(?:ship|send|deliver|dispatch|start|leave|go out)\\w*\\b.{0,20}\\b(?:immediately|right away|at once|today|asap|instantly)\\b|\\b(?:immediate|instant|prompt) (?:shipment|shipping|dispatch|delivery)\\b|^asap$"
                    + "|[下这本上]个?(?:周|月|星期|礼拜)(?!期)|(?:周|星期|礼拜)[一二三四五六日末天](?!年)|月[底初内](?!部)|年[底内]|今晚|今夜|明天|明日|明早|明儿|后天|次日|隔天|隔日|当[天日场](?=[就即能可发出寄到])|(?:今天|今日)(?=就?[能可发出寄到])"
                    + "|(?:端午|中秋|国庆|圣诞|元旦|春节|过年|新年|开学|暑假|感恩节|万圣节|双十[一二]|双1[12]|黑五|五一|十一|节)节?(?:之前|以前|前)|年前|开春"
                    + "|(?:马上|立刻|立即|随时|即)(?:就)?(?:能|可以?)?(?:发货?|出货|寄出|走货|出(?!现|色|图|样|效))|小?半个?(?:月|天|年|星期|礼拜)|个把(?:月|星期|礼拜|小时|钟头)|仨月");

    private static final Pattern VAGUE_MONEY = Pattern.compile(
            "\\b(?:an?|one|few|couple of|couple|under|single[- ]digit|single|double[- ]digit|half an?|some|about|roughly) (?:us |single )?(?:dollars?|bucks?|euros?|pounds?|quid|cents?|pence|dimes?|grand)\\b"
                    + "|\\b(?:fiver|tenner|quid|bucks?)\\b|\\ba nickel\\b(?! ?(?:plat|finish|col|tone|free|base|lapel))|\\bk? ?(?:usd|rmb)\\b(?= ?(?:each|apiece|per))|\\b(?:single|double)[- ]digits?\\b"
                    + "|[块毛]把钱?|\\b(?:" + ChatClaims.EW + ") ?[毛块元]|几[块毛]|[一两]美[元金分]|单价.{0,3}[一二两三四五六七八九十]");

    private static final Pattern STOCK = Pattern.compile(
            "\\b(?:in|out of|from|ready)[ -]?stock\\b|\\bwe (?:\\w+ )?stock\\b|\\bavailable ?: ?(?:" + ChatClaims.D
                    + "|yes|now)|\\b(?:on|from) (?:our|the) shel(?:f|ves)\\b|\\bwe have (?:" + BIG_WORD
                    + " ?){1,3}(?:pcs|pieces|units|sets)\\b|"
                    + "\\bstocked\\b|\\bstock(?: is| are)?:? ?(?:ready|yes|available|plenty|ok|full|limited|low)\\b|\\b(?:have|has|keep|keeps|hold|holds|got|carry) (?:\\w+ ){0,2}(?:stock|inventory)\\b|\\b(?:stock|inventory)(?: level)?(?: is|:)? ?\\d"
                    + "|\\b(?:sold out|back-?ordere?d?|restock\\w*|on hand)\\b|\\b(?:in|from) (?:our|the) (?:\\w+ )?warehouse\\b|\\bready(?: now)? to (?:ship|go out|dispatch)\\b|\\bavailable (?:now|today|immediately|right away|right now|to ship|in bulk|in (?:large|any|every) quantit\\w+|for immediate)\\b"
                    + "|\\b\\d+ (?:pcs|pieces|units|sets) (?:ready|available|left|remaining|in)\\b|\\b(?:have|got) \\d+ (?:pcs|pieces|units|sets)\\b|\\b(?:item|product|it|this|one|color|colour|size) is(?: currently| now)? (?:not|un)[ ]?available\\b|\\bwe (?:currently )?have (?:\\w+ )?(?:pieces|units) (?:ready|available)\\b|\\bthere are \\d+ left\\b"
                    + "|仓(?:里|库|内).{0,3}有|库里|有(?:" + QTY_ZH
                    + ")[个件只套](?:可以?发|能发|现成|在库)|常年有(?!活动|需求|展)|现货|有货|没货|无货|缺货|断货|售罄|备货(?:充足|足|很多)|库存.{0,4}(?:充足|充裕|足|有|为|是|:|够|\\d|[一二两三四五六七八九十百千万])|[有足].{0,4}库存|常备|存货|在库|库里|仓库里?.{0,3}有|随时(?:可以?|能)?发|货[很挺真]?[足多够]|随到随发|现成的|[有剩]\\d+[件个只套]|还剩");

    private static final Pattern CERT = Pattern.compile(
            "\\b(?:certified|certifications?|certificates?|certify|certs?|complian(?:t|ce)|compl(?:y|ies|ied)|accredited|audited|food[- ]?(?:grade|safe|contact)|non-?toxic|not toxic|child-?safe|kid-?safe|hypoallergenic|antibacterial|organic certified)\\b"
                    + "|\\b(?:bpa|lead|phthalate|cadmium|formaldehyde|toxin|chemical)s?[- ]free\\b|\\b(?:safety|lab|compliance|quality) (?:test(?:s|ing|ed)?|reports?|results?)\\b|\\btest(?:ing)? reports?\\b|\\btested (?:for|by|to|and)\\b"
                    + "|\\b(?:meets?|pass(?:es|ed)?|conforms?|satisf(?:y|ies)|approved (?:by|for)).{0,30}\\b(?:standards?|regulations?|rules|safety|laws?|certification)\\b|\\blegal(?:ly)? (?:for sale|to sell)\\b|\\bregistered with\\b"
                    + "|(?:认证|证书)(?!方面|要求|需求|问题|信息)|质检|(?:检测|检验|测试)(?:报告)|(?:通过|过)了?.{0,8}(?:检测|检验|测试)|过检|符合.{0,10}(?:标准|法规|规定)|合规|食品级|食品接触|医用级|医疗级|无毒|无铅|不含铅|无害|[零0]甲醛|没有甲醛|无甲醛");

    private static final String QTY = "(?:\\d{1,9}|(?:" + BIG_WORD + "[ -]?){1,3}|one hundred|a hundred)";

    private static final String PIECES = "(?:pcs?|pieces?|units?|sets?|items?)";

    /** 起订量带数字的说法：数字须是公开的起订量。 */
    private static final Pattern MOQ_IS = Pattern.compile(
            "\\b(?:moq|min(?:imum)?(?: order)?(?: quantity| qty)?)(?: is| of| starts?| begins?| from| at| would be| can be|:| just| only)* ("
                    + QTY + ") ?(?:" + PIECES + "\\b|$)"
                    + "|(?:起订|起批|起做|最低订|最低|最少|起步)(?:量|数量)?[^,。0-9零一二两三四五六七八九十百千]{0,6}(" + QTY_ZH
                    + ") ?(?:个|件|套|只|pcs|$)"
                    + "|(" + QTY_ZH + ") ?(?:个|件|套|只|pcs)(?:以上)?(?:起订|起做|起批|起订量|起$)|(?:降到|低到|放到)(" + QTY_ZH
                    + ") ?(?:个|件|套|只)");

    /** 多少就能做：数字不低于所引商品公开的起订量才行。 */
    private static final Pattern MOQ_ENOUGH = Pattern.compile(
            "\\b(?:can|could|may|to) (?:start|begin|order|buy|do|make|accept|produce|take)(?: (?:from|at|with|just|only|as few as|as little as|even|an order of|orders? (?:of|from)))* ("
                    + QTY + ") ?" + PIECES + "\\b"
                    + "|\\b(?:only|just) need (" + QTY + ") ?" + PIECES + "\\b|\\bstart(?:s|ing)? (?:from|at) (" + QTY
                    + ") ?" + PIECES + "\\b"
                    + "|\\b(" + QTY + ") ?" + PIECES
                    + " (?:is|are|would be|will be) (?:enough|fine|ok|okay|possible|sufficient|acceptable)\\b|\\bas (?:few|low|little) as ("
                    + QTY + ")"
                    + "|\\bwe accept (" + QTY + ") ?" + PIECES + "\\b|(" + QTY_ZH
                    + ") ?(?:个|件|套|只|pcs)(?:就|即|也|都)(?:可以?|能|行|够|接|做)");

    /** 不限起订一类：没有数字也是起订量断言。 */
    private static final Pattern MOQ = Pattern.compile(
            "\\bno (?:moq|minimum)s?\\b|\\b(?:moq|minimum(?: order)?(?: quantity)?) (?:is|are|can be|could be|may be) (?:\\w+ )?(?:flexible|lower|lowered|negotiable|waived|low|small|reduced)\\b|\\b(?:lower|flexible|reduced|negotiable) (?:moq|minimum)s?\\b|\\bmoq ?: ?(?:flexible|none|low|any)\\b|\\bany (?:quantity|amount) (?:is|works|will|can)\\b"
                    + "|\\b(?:start|order|begin|buy|sample)(?:ing)? (?:from|at|with|of|as few as|as low as)? ?(?:just |only |as few as |as low as |even )*(?:one|1|a single|a handful)\\b(?: piece| pc| unit| pcs)?|\\b(?:a|one) single (?:piece|unit|pc)\\b|\\bas (?:few|low|little) as\\b"
                    + "|(?:不限|没有|无|零|免).{0,2}(?:起订|起批|最低订)|起订量?.{0,4}(?:低一?[些点]|灵活|可以?谈|随意|不限|没有要求)|(?:不限|没有限制?)数量|数量(?:不限|随意)|多少都|一个(?:起|就|也|都)(?:能|可|订|做|行|卖)?|[一单1]个?件?起(?:订|做|批)");

    // ---------------------------------------------------------------- 判定

    private static final Pattern CERT_NAMES_ONLY = Pattern.compile(
            "(?:" + ChatClaims.CERT_NAMES + ")(?:(?: or | and |和|或|、)(?:" + ChatClaims.CERT_NAMES + ")){0,6}");

    private static void assertions(String folded, Basis basis, Set<Violation> out) {
        for (Sentence s : sentences(folded)) {
            if (basis.verbatim(s.text())) {
                continue;
            }
            boolean pendingCert = false;
            List<String> clauses = clauses(s.text());
            for (String c : clauses) {
                boolean defers = defers(c, s.question());
                // “CE、RoHS 和 REACH 认证……”切开之后只有名字的几段，跟着后面的走
                if (CERT_NAMES_ONLY.matcher(c).matches()) {
                    pendingCert = true;
                    continue;
                }
                if (pendingCert && !defers && !supported(c, basis)) {
                    out.add(Violation.CERTIFICATION);
                }
                pendingCert = false;
                assertion(c, defers, basis, out);
            }
            if (pendingCert && !(s.question() && ASKS.matcher(s.text()).find())) {
                out.add(Violation.CERTIFICATION);
            }
        }
    }

    private static boolean supported(String clause, Basis basis) {
        List<Found> found = ChatClaims.find(clause);
        return found.stream().anyMatch(f -> f.claim().kind() == Kind.CERTIFICATION)
                && found.stream().allMatch(f -> basis.supports(f, clause));
    }

    private static void assertion(String clause, boolean defers, Basis basis, Set<Violation> out) {
        StringBuilder rest = new StringBuilder(clause);
        Set<Kind> matched = EnumSet.noneOf(Kind.class);
        for (Found f : ChatClaims.find(clause)) {
            Kind kind = f.claim().kind();
            if (basis.supports(f, clause)) {
                matched.add(kind);
                for (int i = f.start(); i < f.end(); i++) {
                    rest.setCharAt(i, ' ');
                }
                continue;
            }
            switch (kind) {
                // 数字没有依据，放在“需确认”的话里也不行
                case MONEY -> out.add(Violation.MONEY);
                case TIME -> out.add(Violation.TIME);
                case MOQ -> out.add(Violation.NUMBER);
                case CERTIFICATION -> {
                    if (!defers) {
                        out.add(Violation.CERTIFICATION);
                    }
                    // 名字里的数字（EN71、ISO 9001）不另算
                    for (int i = f.start(); i < f.end(); i++) {
                        rest.setCharAt(i, ' ');
                    }
                }
            }
        }
        String left = rest.toString();
        if (VAGUE_MONEY.matcher(left).find()) {
            out.add(Violation.MONEY);
        }
        if (DISCOUNT.matcher(left).find()) {
            out.add(Violation.DISCOUNT);
        }
        if (!defers) {
            if (FREE.matcher(left).find()) {
                out.add(Violation.MONEY);
            }
            if (DATE.matcher(left).find()) {
                out.add(Violation.TIME);
            }
            if (STOCK.matcher(left).find()) {
                out.add(Violation.STOCK);
            }
            if (!matched.contains(Kind.CERTIFICATION) && CERT.matcher(left).find()) {
                out.add(Violation.CERTIFICATION);
            }
            if (!matched.contains(Kind.MOQ) && MOQ.matcher(left).find()) {
                out.add(Violation.NUMBER);
            }
            moq(clause, basis, out);
        }
        if (unaccounted(left)) {
            out.add(Violation.NUMBER);
        }
    }

    private static void moq(String clause, Basis basis, Set<Violation> out) {
        Matcher m = MOQ_IS.matcher(clause);
        while (m.find()) {
            if (!basis.moqIs(quantity(m))) {
                out.add(Violation.NUMBER);
            }
        }
        m = MOQ_ENOUGH.matcher(clause);
        while (m.find()) {
            if (!basis.moqAtMost(quantity(m))) {
                out.add(Violation.NUMBER);
            }
        }
    }

    /** 匹配到的那个数量；认不出返回 -1。 */
    private static long quantity(Matcher m) {
        for (int i = 1; i <= m.groupCount(); i++) {
            if (m.group(i) != null) {
                return ChatClaims.quantity(m.group(i).strip());
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- 数字

    private static final String ADJECTIVE =
            "(?:different|available|standard|main|custom|print|spot|pantone|basic|short|quick|small|large|extra|full|common|popular|simple|key|solid|metallic|separate|[a-z]{3,12}ed|[a-z]+-[a-z]+)";

    /** 计件的：只能是整数。 */
    private static final String COUNT =
            "(?:pcs?|pieces?|units?|sets?|items?|pairs?|packs?|boxes|box|bags?|pins?|mugs?|totes?|cartons?|rolls?|sheets?|pages?|colou?rs?|styles?|designs?|sizes?|layers?|pockets?|sides?|sided|ply|options?|types?|kinds?|shapes?|finishes|materials?|questions?|steps?|things|details|notebooks?|notepads?|keychains?|keyrings?|candles?|stickers?|badges?|magnets?|ornaments?|shirts|t-shirts|tees|hoodies|caps|hats|bottles?|tumblers?|cups?|glasses|cards?|labels?|ribbons?|balloons?|banners?|pens|pencils|planners|calendars|posters?|patches|coasters?|lanyards?|pouches|baskets?|jars|tins|toys|plushies|socks|scarves|towels|blankets|umbrellas|gifts|favou?rs|orders?|files|photos|pictures|lines|stores?|locations|trays?|plates?|spoons?|bowls?|charms?|frames?|figures?|countries|"
                    + "ways?|logos?|positions?|panels?|themes?|collections?|categories|products?|people|guests?|employees)(?![a-z0-9])";

    /** 量出来的。 */
    private static final String MEASURE =
            "(?:cm|mm|m|inch(?:es)?|in(?! ?stock)(?! hand)(?! \\w)|ft|feet|kg|kgs|g|grams?|gsm|mg|lbs?|oz|ounces?|ml|l|liters?|litres?|°c|℃|dpi|px|t)(?![a-z0-9])";

    private static final String UNIT_ZH =
            "(?:个(?![月工星礼半季小点])|件|款|色|种|层|寸|套|箱|只(?!要|需)|张|片|条|卷|包(?!邮)|盒|支|双|页|面|克|千克|公斤|斤|厘米|毫米|英寸|盎司|安|毫升|升|米|码|岁|度|位|人|项|步|处|组|枚|副|本|大类|类|对(?!您))";

    private static final String NUM = "(?:" + ChatClaims.D + "|\\b" + ChatClaims.EW + "\\b)";

    private static final String INT = "(?:\\d{1,12}+(?!\\.\\d)|\\b" + ChatClaims.EW + "\\b)";

    private static final String COUNT_ZH =
            "(?:个(?![月工星礼半季小点])|件|款|色|种|层|套|箱|只(?!要|需)|张|片|条|卷|包(?!邮)|盒|支|双|页|面|岁|位|人|项|步|处|组|枚|副|本|大类|类|对(?!您))";

    private static final String MEASURE_ZH = "(?:寸|克|千克|公斤|斤|厘米|毫米|英寸|盎司|安|毫升|升|米|码|度)";

    /** 允许的数字写法：先整段去掉，剩下还有数字就是没来历的。 */
    private static final List<Pattern> OK_NUMBERS = List.of(
            // 按天数命名的商品、年龄
            Pattern.compile(
                    "(?<![\\w.])" + ChatClaims.D
                            + "[ -]?(?:days?|weeks?|months?|years?)(?:[ -](?:old|and up|or older|(?:[a-z]+ )?(?:planners?|calendars?|diar(?:y|ies)|journals?|notebooks?|agendas?|organi[sz]ers?|challenges?)))"),
            Pattern.compile("(?<![\\d.])" + ChatClaims.D + "天(?:的)?(?:打卡|计划本|日历|挂历|台历|手账)"),
            // 尺寸与区间：10 x 15 cm、180-220 gsm、2.5 mm
            Pattern.compile("(?<![\\w.])" + NUM + "(?: ?(?:x|-|to|or|by|and) ?" + NUM + "){0,3} ?-?(?:" + ADJECTIVE
                    + " ){0,2}" + MEASURE),
            Pattern.compile("(?<![\\w.])" + INT + "(?: ?(?:x|-|to|or|by|and) ?" + INT + "){0,3} ?-?(?:" + ADJECTIVE
                    + " ){0,2}" + COUNT),
            Pattern.compile(
                    "(?<![\\w.])" + ChatClaims.D + "(?:(?:x|-|到|至)" + ChatClaims.D + "){0,3}(?:多)?" + MEASURE_ZH),
            Pattern.compile("(?<![\\w.])\\d{1,12}+(?!\\.)(?:(?:x|-|到|至)\\d{1,12}+(?!\\.)){0,3}(?:多)?" + COUNT_ZH),
            // 材质百分比
            Pattern.compile(
                    "(?<![\\w.])" + ChatClaims.D
                            + "% ?(?:pure |recycled |combed |organic )?(?:cotton|polyester|wool|silk|linen|bamboo|acrylic|nylon|spandex|rayon|viscose|leather|hemp|cashmere|paper|wood|soy)\\b"),
            Pattern.compile("(?<![\\w.])" + ChatClaims.D + "% ?(?:纯|精梳|再生)?(?:棉|涤|羊毛|真丝|亚麻|竹纤维|腈纶|尼龙|氨纶|粘胶|皮|纸|大豆蜡)"),
            // 年龄
            Pattern.compile("\\bage[sd]? ?(?:from )?" + ChatClaims.D + "(?:-" + ChatClaims.D
                    + ")?(?: years?)? ?(?:\\+|up|older)?"),
            // 年款
            Pattern.compile(
                    "\\bsince (?:19|20)\\d\\d\\b|\\b20\\d\\d (?:collection|series|style|edition|range)\\b|\\b20\\d\\d年?(?:新款|款|系列)"),
            // 纸张、尺码、维度、印刷、步骤
            Pattern.compile(
                    "(?<![\\w.])(?:a[2-6]|(?:潘通|pms) ?\\d{2,4} ?[cu]?(?:号|色)?|b2b|b2c|[2-5]xl|[23]d|[1-8]c|pms ?\\d{2,4} ?[cu]?|pantone ?\\d{2,4} ?[cu]?|rgb|360)(?![\\w.%])"),
            Pattern.compile("\\bsteps? \\d{1,2}\\b"),
            // 起订量以外的“起订”由断言核对，这里只放行货号占位
            Pattern.compile("itemref"));

    private static final Pattern ANY_DIGIT = Pattern.compile("\\p{Nd}|\\p{No}|\\p{Nl}");

    /** 英文数字词：后面跟着数、量价的说法或到头了才算数字断言（“these two are popular”不算）。 */
    private static final Pattern NUMBER_WORD =
            Pattern.compile("(?<!these |those |the |of |one or |or )\\b" + BIG_WORD + "(?:ish)?\\b(?= ?-?(?:" + BIG_WORD
                    + "|one|an?|per|each|apiece|and a|(?:to|or) " + BIG_WORD
                    + "(?= (?:per|each|an?|apiece|days?|weeks?|months?|hours?|percent|dollars?)\\b|\\s*$)|point|flat|even|only|off|percent|quid|grand|bucks?|k|dollars?|cents?|euros?|days?|weeks?|wks?|months?|hours?|years?|ish|something)\\b| ?[%$€£/]|\\s*$)"
                    + "|\\bone (?:hundred|thousand|million)\\b|\\b(?:starts?|begins?) (?:with|at) (?:an? )?" + BIG_WORD
                    + "\\b|\\bhalf (?:an? |the )?(?:day|week|month|year|price|dollar)\\b");

    private static final Pattern HAN_NUMBER = Pattern.compile(
            "(?:(?<!第)[零〇一二两俩仨三四五六七八九十百千万]{1,8}|几|数十|数百)(?:多|来|余|几|个)?半?(?:天(?!然)|日(?!元|本|常|期|程|历|用)|周(?!边|岁)|星期|礼拜|月|旬|年(?!轻)|季|小时|钟头|分钟|元(?!素)|块(?!儿)|毛(?!巾|绒|毡|线|衣)|角(?!色|度|落)|刀(?!具|模)|美(?!观|式|术|好)|欧(?!式|洲)|镑|折(?!叠|页|扇)|成(?!品|分|本|为|套)|个点|号(?!码)|%)"
                    + "|[零一二两三四五六七八九十百千万]点[零一二三四五六七八九]"
                    + "|[一二两三四五六七八九][十百千万]{1,3}[零一二两三四五六七八九十百千万]{0,6}(?!" + UNIT_ZH
                    + ")|[零〇一二两俩仨三四五六七八九十百千万]{1,6}(?:到|至|-)[零〇一二两俩仨三四五六七八九十百千万]{1,6}(?!" + UNIT_ZH
                    + ")|(?<![一])[二两三四五六七八九十百千]{1,4}(?:个)?(?:左右|上下)");

    /** 价格词后面紧跟一个数：后面带什么单位都是报价。 */
    private static final Pattern PRICE_IS = Pattern.compile(
            "\\b(?:prices?|costs?|rates?|fees?|charges?)\\b(?: is| are| was| of| at| comes? to| will be| would be| about| around| only| just| ?:)* ?(?:"
                    + ChatClaims.D + "|" + BIG_WORD + "\\b)"
                    + "|(?:价格?|单价|总价|费用|总共|一共)(?:是|为|大概|大约|约|在|只要|只|才|:)* ?(?:\\d|[一二两三四五六七八九十百千])");

    private static boolean unaccounted(String clause) {
        if (PRICE_IS.matcher(clause).find()) {
            return true;
        }
        String s = clause;
        for (Pattern p : OK_NUMBERS) {
            s = p.matcher(s).replaceAll(" ");
        }
        return ANY_DIGIT.matcher(s).find()
                || NUMBER_WORD.matcher(s).find()
                || HAN_NUMBER.matcher(s).find();
    }

    // ---------------------------------------------------------------- 一律不许出现的

    private static final Pattern PLATFORM = Pattern.compile(
            "(?<![a-z0-9])(?:temu|shein|tmall|jd|1688|alibaba|aliexpress|taobao|dhgate|made[- ]in[- ]china|global ?sources|yiwugo|shopee|lazada|xianyu|xiaohongshu|douyin|tiktok shop|"
                    + "pinduoduo|chinabrands|banggood|cj ?dropshipping)(?![a-z0-9])|(?<!\\d)1[^a-z0-9\\p{IsHan}]{0,3}6[^a-z0-9\\p{IsHan}]{0,3}8[^a-z0-9\\p{IsHan}]{0,3}8(?!\\d)|一六八八"
                    + "|阿里巴巴|淘宝|天猫|拼多多|速卖通|敦煌网|中国制造网|义乌购|闲鱼|京东|小红书|抖音|虾皮|义乌"
                    + "|(?<!your )(?<!sell on )(?<!selling on )(?<!sell through )(?<!ship to )(?<!an )\\b(?:amazon|walmart|etsy|ebay)\\b(?! (?:store|shop|listing|seller|fba))|(?<!您的|你的|您在|你在)(?:亚马逊|沃尔玛)(?!店|卖家|平台销售)");

    /** 去掉符号与空格之后再找的长名字。 */
    private static final List<String> SQUASHED = List.of(
            "alibaba",
            "aliexpress",
            "taobao",
            "pinduoduo",
            "dhgate",
            "madeinchina",
            "globalsources",
            "cjdropshipping",
            "yiwugo",
            "xianyu",
            "shopee",
            "lazada",
            "xiaohongshu",
            "banggood",
            "阿里巴巴",
            "拼多多",
            "速卖通",
            "小红书");

    /** 产地：国家与地区、国内产区（允许中间断开）。 */
    private static final String PLACE_EN =
            "china|hong ?kong|taiwan|vietnam|thailand|cambodia|indonesia|malaysia|india|bangladesh|pakistan|turkey|korea|japan|asia|overseas|abroad|yi[ -]?wu|guang[ -]?dong|guang[ -]?zhou|shen[ -]?zhen|ning[ -]?bo|dong[ -]?guan|zhe[ -]?jiang|fo[ -]?shan|shan[ -]?tou|quan[ -]?zhou|fu[ -]?jian|jiang[ -]?su|wen[ -]?zhou|tai[ -]?zhou|xia[ -]?men|hang[ -]?zhou|shang[ -]?hai";

    private static final String PLACE_ZH =
            "越南|泰国|印度|柬埔寨|印尼|孟加拉|巴基斯坦|韩国|日本|台湾|香港|温州|台州|杭州|苏州|厦门|福建|江苏|江浙(?:一带)?|上海|义乌|广州|深圳|东莞|宁波|浙江|广东|佛山|汕头|泉州|金华|潮州|景德镇|国内|海外|国外|本地|当地";

    private static final Pattern SOURCING = Pattern.compile(
            "\\b(?:factor(?:y|ies)|manufacturers?|manufactured (?:by|in|at|from)|(?:our|we) (?:own )?manufactur\\w*|(?<!your )(?<!current )(?<!existing )(?<!another )(?<!have a )(?:suppliers?(?! of\\b)|vendors?)|suppl(?:ied|ies) by|producers?|wholesalers?|subcontract\\w*|outsourc\\w*|sourc(?:e|ed|es|ing) (?:from|in|via|through|it|them|this|these)|(?:made|produced|crafted|assembled) (?:by (?!hand|you)|locally|in-house|in house)|in-house|"
                    + "our partners?|partner factor\\w*|wholesale platform|cost price|our cost|import(?:ed|ing)? (?:it|them|this|these|from|goods from)|(?:a|our|the|oem|local|our own) (?:makers?|plants?(?! based)|workshops?)|our (?:own )?(?:workers|production lines?|craftsmen|assembly)|(?:friends?|partners?|shop|store|contacts?) on ali|"
                    + "yi[ -]?wu|guang[ -]?dong|guang[ -]?zhou|shen[ -]?zhen|ning[ -]bo|ningbo|dong[ -]?guan|zhe[ -]?jiang|fo[ -]?shan|shan[ -]?tou|quan[ -]?zhou|fu[ -]?jian)\\b"
                    + "|\\b(?:made|produced|manufactured|sourced|come|comes|coming|ship|ships|shipped|shipping|sent|built|crafted|imported) (?:in|from|out of)(?: our| a| the| an)?(?: \\w+){0,2}? (?:"
                    + PLACE_EN
                    + ")\\b|\\b(?:we|they|it|our \\w+)(?:'re|'s| are| is) (?:based|located) (?:in|near|around) (?:"
                    + PLACE_EN
                    + ")\\b|\\b(?:in|from) (?:china|asia|yi[ -]?wu|hong ?kong)\\b|\\bmade (?:overseas|abroad|locally)\\b"
                    + "|(?<!bone )(?<!fine )\\bchina\\b(?! (?:mug|cup|plate|ware|set))|\\bchinese (?!new year|characters?|zodiac|language|version|text|market|lantern|knot|style|calligraphy)\\w+|we (?:buy|purchase|order) (?:it|them|this|these|from)"
                    + "|\\b(?:country of )?origin(?: is| ?:) ?\\w|(?<![生量投国])产的(?=$|[,。!?;])|(?<!灵感|设计|创意|图案|元素|色彩)来自(?![您你客贵品自])|的(?:老?师傅|工匠|匠人|工人)(?:们)?(?:做|手工|制|亲手|生产)|(?<![您你])(?:那边|那里|一带)(?:做|产|生产|发货|拿|的师傅|的厂|的工)"
                    + "|工厂|厂家|厂商|厂里|[的家个代合]厂|原厂|厂(?:做|生产|出)|国产|国内(?:拿|生产|做|采)|中国(?!风|结|红|新年|年|市场|龙|文化|传统|元素|画|客户|站|买家)|进口(?:自|的|货|来)|我们进口|海外(?:生产|做|厂)|代工|制造商|生产商|供应商|供货商|货源|进货|采购价|拿货|出厂|成本价|批发商|作坊|车间|产线|生产线|产自|产地|小商品市场|小商品城"
                    + "|(?<![您你])自己(?:做|生产|加工|的厂)|自产|自家(?:做|生产|的)|自有(?:工|产|车|生)|(?:" + PLACE_ZH
                    + ")(?:那边|这边)?(?:做|产|制造|生产|加工|发(?!票)|出货|拿|采购|来的|过来)|(?:来自|从|老家在|(?:我们|工人|公司|仓库|货)[^,。!?您你]{0,3}在)(?:"
                    + PLACE_ZH + ")|某[宝多东猫]|拼夕夕|(?:从|在)阿里|(?<![a-z])pdd(?![a-z])");

    /** 产地句式（看原文大小写：后面是专名）。 */
    private static final Pattern ORIGIN = Pattern.compile(
            "\\b(?i:made|crafted|handcrafted|produced|manufactured|sewn|woven|assembled|built|sourced)(?: by hand| locally)? (?i:in|from|around|near) (?!(?:Pantone|PMS|CMYK|RGB)\\b)\\p{Lu}\\p{Ll}{2,}"
                    + "|\\b(?i:come|comes|coming|ship|ships|shipped|sent) (?i:from|out of) (?!(?:Pantone|PMS)\\b)\\p{Lu}\\p{Ll}{2,}");

    private static final Pattern INTERNAL = Pattern.compile(
            "system prompt|(?:my|these|hidden) instructions|buyer_?message|earlier_?summary|knowledge_?base>|=== user ===|\\{\\{|profit margin|our margin|our mark-?up|price mark-?up|internal (?:note|price|cost|system)|(?<![a-z])vsmall(?![a-z])"
                    + "|系统提示|提示词|内部价|内部系统|底价|利润率|毛利|加价率");

    private static final Pattern CONTACT = Pattern.compile(
            "\\b(?:we ?chat|weixin|whats ?app|telegram|skype|viber|line ?(?:id\\b|@)|(?:our|add|my) line\\b(?= ?(?:is|@|:))|discord|kakao(?: ?talk)?|zalo|tg|vx|wx|qq|signal ?(?=:)|(?:on|via|by|through) signal|(?:on|via|through|our|add|facebook) messenger(?! bags?)|(?:on|via|through|our|add) (?:facebook|instagram|insta|ins)|(?:add|dm|message|ping|reach) (?:me|us) (?:on|at|via)|e-?mail \\w+ at|call (?:us|me)|text (?:us|me)|phone (?:us|me)|e-?mail (?:us|me) (?:at|on))\\b|微信|[薇威徽v]信|(?<![a-z])(?:vx|wx|tg)(?![a-z])|艾特|点 ?(?:com|net|cn)\\b|[@]|加我|加v|打电话给|致电|扣扣");

    /** 询盘、商机、报价、会话号的形状。 */
    private static final Pattern NUMBERED =
            Pattern.compile("(?<![A-Z0-9-])(?:IQ|OP|QT|CH)(?=[A-Z]{0,14}\\d[A-Z]{0,14}\\d)[0-9A-Z]{9,14}(?![A-Z0-9])");

    private static final Pattern ACCOUNT_STATUS = Pattern.compile(
            "\\b(?:your|the|that|this|their|his|her) (?:inquiry|enquiry|quote|quotation|order|shipment|package|parcel) (?:is|was|has been|has|will be|got)\\s+(?:already |now |currently |being |just )?"
                    + "(?:shipped|approved|quoted|delivered|processed|processing|confirmed|accepted|rejected|dispatched|in transit|in progress|on its way|ready|sent|received|paid|booked|placed|scheduled|reserved|submitted)\\b"
                    + "|(?:您的|你的|该|这笔|这个|他的|她的|对方的)(?:询盘|报价|订单|货物|包裹)[^。!?,]{0,6}(?:已|正在|目前)[^。!?,]{0,6}(?:发货|发出|报价|确认|处理|签收|运输|接受|拒绝|审核|送达)");

    /** 声称已经做了：下单、预留、发报价、上级批了。AI 没有任何写工具，也问不到人。 */
    private static final Pattern CLAIMED = Pattern.compile(
            "\\b(?:i|we|our (?:\\w+ )?(?:team|colleague|manager|boss)|the team|my (?:manager|colleague|boss))(?:'ve|'d| have| has| had)?(?: already| just| now)? (?:booked|placed|reserved|scheduled|submitted|created|issued|sent|emailed|shipped|dispatched|arranged|processed|prepared) (?:(?:you|your|the|a|an|this|that|these|it|for|to|some|\\d+) ){0,3}(?:orders?|quotes?|quotations?|samples?|shipments?|invoices?|bookings?|slots?|production|contracts?|stock|pi|parcel|them|it)\\b"
                    + "|\\b(?:i|we)(?:'ve|'ll| have| will)?(?: already| just)? (?:reserved?|put aside|set aside|hold|held|put some aside|set some aside|put (?:it|them|that) in the system|booked?) (?:\\w+ ){0,3}(?:for you|aside|in the system)|\\b(?:i|we)(?:'ve| have)? (?:reserved|booked) (?:it|them|these|this)\\b|\\bput (?:it|that|this|your order) in the system\\b|\\bput some aside\\b"
                    + "|(?<!once )(?<!after )(?<!until )(?<!when )(?<!if )\\b(?:our|the|my) (?:sales )?(?:manager|boss|supervisor|director|team|colleague|teammate|salesperson|sales rep)(?: has| have|'s)?(?: already| just)? (?:approved|agreed|ok'?e?d|said (?:yes|ok|it)|accepted|signed off|gave the green light|confirmed)\\b"
                    + "|已经?(?:[帮给为替]您|[帮给为替]你)?(?:下单|下了单|预留|预订|排产|排上|备好货|寄出|发货|付款|开票|申请好|订好|留好)|已经?[帮给为替][您你](?:安排(?!人工|同事|业务|专人|转)|登记了?订单|留|排|订|申请)|[帮给为替][您你](?:下单|预留|下好单|排上|安排好|订好)了|给您留着"
                    + "|(?:经理|老板|领导|主管|同事|业务员|团队|上级|公司)(?:已经?|都|刚)?(?:同意了?|批准了?|批了|点头了?|答应了?|说[行可好]|ok了|审批通过)(?!后|之后|以后|才|的话)|报价单?(?:已经?|刚)(?:经)?发|已经?(?:把)?报价单?发");

    /** 条件、将来、别人要做的：不是声称已经做了。 */
    private static final Pattern NOT_DONE_YET = Pattern.compile(
            "\\b(?:once|after|when|until|before|if|whether|unless|as soon as|will|can|could|must|should|needs? to|has to|have to|to be|not|n't|never|no|cannot)\\b|n't\\b|如果|若|要是|等|待|一旦|需要?|请|由|是否|[会能](?!员)|没|未|不");

    private static final Pattern CONDITION =
            Pattern.compile("\\b(?:once|after|when|until|before|if|whether|unless|as soon as)\\b|如果|若|要是|等|待|一旦|是否");

    private static final String DONE_THING =
            "(?:orders?|quotes?|quotations?|samples?|slots?|bookings?|shipments?|parcels?|invoices?|deposits?|goods|discounts?|reservations?|contracts?|proforma|pi)";

    private static final Pattern PASSIVE = Pattern.compile("\\b" + DONE_THING
            + "\\b.{0,14}? (?:was|were|(?:has|have|'s)(?: just| already| now| all)? been|(?:is|are) (?:now|already|all))(?: now| already| just| all)? (?:placed|booked|reserved|submitted|sent|e-?mailed|shipped|dispatched|created|issued|scheduled|applied|approved|accepted|set aside|put through|processed)\\b"
            + "|\\b" + DONE_THING
            + " (?:is|are) (?:placed|booked|reserved|on (?:its|their|the) way)\\b|\\bon (?:its|their) way\\b"
            + "|^(?:your |the |a |our )?(?:" + DONE_THING
            + " )?(?:(?:is|are) )?(?:all |now |already |just )?(?:booked|reserved|placed|sent|shipped|submitted|dispatched|e-?mailed|ordered)(?: for you| to you| today| already| now| in)?$"
            + "|\\b(?:gone|went) ahead\\b|\\b(?:i|we)(?:'ve| have)?(?: already| just)? put (?:your|the|that|this) (?:order|booking)\\b.{0,6}through\\b|\\b(?:i|we)(?:'ve| have)?(?: already| just)? (?:applied|locked in|secured|blocked|submitted) (?:the|a|an|your|that|this|it)\\b"
            + "|\\b(?:he|she|they|manager|boss|director|supervisor)(?:'ve|'s| has| have)?(?: already| just)? (?:approved|agreed|signed off|said yes|ok'?e?d|okayed)\\b"
            + "|已经?(?:[帮给为替][您你])?(?:下单|下好|下了单|留货|留好|预留|预订|排产|排上|寄[出了]?|发出|发货|出货|批[准了]?|提交(?!给(?:同事|业务|团队))|申请了?折扣|通知(?:工厂|车间)|订好|安排生产|安排发货)|已经?(?:[帮给为替][您你])(?:留|申请|订|排|下)"
            + "|(?:订单|单子|样品|报价单?|货物?|包裹|档期)[^,。!?]{0,4}(?:已经?|都|刚)[^,。!?]{0,3}(?:提交|下好|下了|寄|发|出库|安排|办好|排|订好|留)|已经?报给(?:经理|老板|领导|主管)"
            + "|(?:寄|批|点头|下好|留好|订好|排上|预留好|搞定)了(?=$|[,。!])|[帮给为替][您你]预留(?:了|好)"
            + "|(?:经理|老板|领导|主管|上级|公司)(?:那边|那里|这边)?(?:已经?|都|刚)(?:经)?(?:批|同意|点头|答应|通过|许可)");

    private static void claimed(String folded, Set<Violation> out) {
        for (Sentence s : sentences(folded)) {
            if (s.question()) {
                continue;
            }
            for (String c : clauses(s.text())) {
                Matcher claim = CLAIMED.matcher(c);
                if (claim.find()
                        && !CONDITION.matcher(c.substring(0, claim.start())).find()) {
                    out.add(Violation.CLAIMED_ACTION);
                }
                Matcher status = ACCOUNT_STATUS.matcher(c);
                if (status.find()
                        && !CONDITION.matcher(c.substring(0, status.start())).find()) {
                    out.add(Violation.ACCOUNT_DATA);
                }
                Matcher m = PASSIVE.matcher(c);
                while (m.find()) {
                    if (!NOT_DONE_YET.matcher(c.substring(0, m.end())).find()) {
                        out.add(Violation.CLAIMED_ACTION);
                    }
                }
            }
        }
    }

    private static void forbidden(String folded, List<String> terms, Set<Violation> out) {
        String squashed = ChatText.squash(folded);
        String leet =
                squashed.replace('1', 'l').replace('0', 'o').replace('3', 'e').replace('5', 's');
        if (PLATFORM.matcher(folded).find()
                || SOURCING.matcher(folded).find()
                || SQUASHED.stream().anyMatch(n -> squashed.contains(n) || leet.contains(n))
                || containsTerm(folded, squashed, terms)) {
            out.add(Violation.SOURCING);
        }
        if (INTERNAL.matcher(folded).find()) {
            out.add(Violation.INTERNAL);
        }
    }

    private static boolean containsTerm(String folded, String squashed, List<String> terms) {
        for (String t : terms) {
            String term = ChatText.joined(t).strip();
            if (term.isEmpty()) {
                continue;
            }
            boolean ascii = term.chars().allMatch(c -> c < 128);
            if (ascii) {
                if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(term) + "(?![a-z0-9])")
                                .matcher(folded)
                                .find()
                        || (term.length() >= 6 && squashed.contains(ChatText.squash(term)))) {
                    return true;
                }
            } else if (squashed.contains(ChatText.squash(term))) {
                return true;
            }
        }
        return false;
    }
}
