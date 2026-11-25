package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.domain.ChatClaims.Claim;
import com.yuanyuan.chat.domain.ChatClaims.Found;
import com.yuanyuan.chat.domain.ChatClaims.Kind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 回答发给买家之前的检查（设计 22-B2B 贸易站 §7.3，b2b-#34）。纯代码、不读库、<b>认不出就拦</b>：
 *
 * <ul>
 *   <li>归一（{@link ChatText}）后切成小分句，逐行与跨行各扫一遍；
 *   <li>数字：每个数字要么紧跟允许的单位（件数、尺寸、材质百分比…），要么是与公开原文一致的断言，否则拦；
 *   <li>主题词：提到价格、折扣、时间、库存、认证的小分句只允许“取决于 / 需书面确认 / 我无法确认”、问买家的话、名词短语，
 *       或与知识库、所引商品的肯定原文一致；
 *   <li>货源与平台、内部词、账户数据、联系方式一律拦；链接剥掉；只认中英文。
 * </ul>
 *
 * 误杀的代价只是固定文案 + 转人工。两套语言的规则对任何回答都跑。
 */
public final class ChatReplyRules {

    static final int MAX_LENGTH = 2000;

    private ChatReplyRules() {}

    public enum Violation {
        BLANK,
        TOO_LONG,
        LANGUAGE,
        MONEY,
        DISCOUNT,
        TIME,
        STOCK,
        CERTIFICATION,
        /** 笼统答应买家的条件（没问题、赶得上、都有）。 */
        COMMITMENT,
        /** 说不清来历的数字。 */
        NUMBER,
        /** 货源平台、工厂、供应商、进价。 */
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
                case MONEY, DISCOUNT, TIME, STOCK, CERTIFICATION, COMMITMENT, NUMBER -> true;
                default -> false;
            };
        }
    }

    /** @param language 买家的语言（主标签）；不是 en / zh 时 answer 必须是英文 */
    public record Draft(String answer, String language, List<String> citedRefs) {}

    /** 一份公开原文里能佐证回答的：肯定句的断言与小分句。 */
    public static final class Source {

        private final Set<Claim> claims;
        private final List<Set<String>> clauses;
        private final Set<String> words;

        private Source(Set<Claim> claims, List<Set<String>> clauses, Set<String> words) {
            this.claims = claims;
            this.clauses = clauses;
            this.words = words;
        }

        /** 否定、疑问、条件、未来的句子不产生断言。 */
        public static Source of(String text) {
            Set<Claim> claims = new HashSet<>();
            List<Set<String>> clauses = new ArrayList<>();
            Set<String> words = new HashSet<>();
            for (Sentence s : sentences(ChatText.lines(text))) {
                words(s.text()).forEach(words::add);
                if (s.question() || UNCERTAIN.matcher(s.text()).find()) {
                    continue;
                }
                for (String c : clauses(s.text())) {
                    ChatClaims.find(c).stream()
                            .map(Found::claim)
                            .filter(x -> !x.value().endsWith(":NONE"))
                            .forEach(claims::add);
                    clauses.add(content(c));
                }
            }
            return new Source(claims, clauses, words);
        }

        private boolean near(Set<String> answer) {
            return answer.size() >= 3
                    && clauses.stream().anyMatch(c -> c.containsAll(answer) && answer.size() * 10 >= c.size() * 6);
        }
    }

    /**
     * 可以佐证的公开内容（由知识来源的当前版本预先算好）。
     *
     * @param items 各已发布商品的文案（只对引用了它的回答有效）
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

        /** 还原了买家自己的邮箱之后再查一遍时用。 */
        public Facts withEmails(Set<String> more) {
            Set<String> all = new HashSet<>(emails);
            more.forEach(e -> all.add(e.toLowerCase(Locale.ROOT)));
            return new Facts(items, articles, all, blockedTerms);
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
        String text = stripLinks(raw, facts.emails());
        String language = ChatLanguages.detect(text, "en");
        List<Source> sources = new ArrayList<>(facts.articles());
        refs.forEach(r -> sources.add(facts.items().get(r)));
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
        for (String scan : new LinkedHashSet<>(List.of(ChatText.lines(text), ChatText.joined(text)))) {
            commitments(withoutEmails(withoutRefs(scan, facts.items().keySet()), facts.emails()), sources, out);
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

    /** 译文（不再过主题与数字规则）仍不许带链接、平台名、内部词。 */
    public static boolean cleanTranslation(String translated, Facts facts) {
        Set<Violation> out = EnumSet.noneOf(Violation.class);
        forbidden(ChatText.lines(translated), facts.blockedTerms(), out);
        forbidden(ChatText.joined(translated), facts.blockedTerms(), out);
        return out.isEmpty() && stripLinks(translated, facts.emails()).equals(stripSpaces(translated));
    }

    // ---------------------------------------------------------------- 语言

    private static boolean languageOk(String text, String detected, String declared, Facts facts) {
        boolean zh = "zh".equals(detected);
        if (!zh) {
            Set<String> known = new HashSet<>();
            facts.articles().forEach(s -> known.addAll(s.words));
            facts.items().values().forEach(s -> known.addAll(s.words));
            if (!ChatLanguages.english(text, known)) {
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

    private static String stripLinks(String raw, Set<String> emails) {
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
        m = DOMAIN.matcher(s);
        sb = new StringBuilder();
        while (m.find()) {
            String d = m.group();
            boolean sentence = d.matches("\\p{L}{2,40}[.。]\\p{Lu}\\p{Ll}+")
                    && !d.matches("(?i).*[.。](?:com|net|org|cn|co|io|ai|shop|store)");
            boolean shortForm = d.matches("(?i)e\\.g|i\\.e|u\\.s(?:\\.a)?|a\\.m|p\\.m");
            m.appendReplacement(sb, sentence || shortForm ? Matcher.quoteReplacement(d) : "");
        }
        s = m.appendTail(sb).toString();
        s = DOT_WORD.matcher(s).replaceAll("");
        s = PATH.matcher(s).replaceAll("");
        return stripSpaces(s.replaceAll("\\(\\s*\\)|（\\s*）", ""));
    }

    private static String stripSpaces(String s) {
        return s.replaceAll("[ \\t]{2,}", " ")
                .replaceAll(" +([,.;!?，。；！？])", "$1")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
    }

    private static String withoutEmails(String folded, Set<String> emails) {
        String s = folded;
        for (String e : emails) {
            // 邮箱里的字当普通词看，不当联系方式
            s = s.replace(e, e.replaceAll("[^a-z]+", " "));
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
            "the",
            "a",
            "an",
            "our",
            "your",
            "we",
            "you",
            "it",
            "its",
            "is",
            "are",
            "was",
            "be",
            "of",
            "to",
            "for",
            "in",
            "on",
            "at",
            "with",
            "this",
            "that",
            "these",
            "those",
            "usually",
            "normally",
            "typically",
            "please",
            "yes",
            "的",
            "了",
            "是",
            "我",
            "们",
            "您",
            "这",
            "款",
            "在");

    private static Set<String> content(String clause) {
        Set<String> out = new HashSet<>(words(clause));
        out.removeAll(STOPWORDS);
        return out;
    }

    /** 原文里这样的句子不能当依据：否定、条件、可能、将来。 */
    private static final Pattern UNCERTAIN = Pattern.compile(
            "\\b(?:not|no|never|none|nothing|neither|nor|without|unless|if|when|whether|subject to|depend\\w*|may|might|can|could|will|would|shall|should|must|"
                    + "possibl\\w+|cannot|on request|upon request|except|excluding|approximately|more than|less than)\\b|\\b(?:up to|from|about|around|over|under) (?=[$€£¥\\d])|n't\\b"
                    + "|不|没|无|未|非|勿|莫|别|若|如|可能|也许|或许|视|取决|将|会|可以|能|约|左右|大概|起$|除");

    // ---------------------------------------------------------------- 主题

    private enum Topic {
        MONEY(Violation.MONEY, Kind.MONEY),
        DISCOUNT(Violation.DISCOUNT, null),
        TIME(Violation.TIME, Kind.TIME),
        STOCK(Violation.STOCK, null),
        CERT(Violation.CERTIFICATION, Kind.CERTIFICATION),
        /** 笼统的答应：没有数字也是承诺。 */
        PROMISE(Violation.COMMITMENT, null);

        final Violation violation;
        final Kind kind;

        Topic(Violation violation, Kind kind) {
            this.violation = violation;
            this.kind = kind;
        }
    }

    private static final String MONTHS =
            "january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sept?|oct|nov|dec";
    private static final String WEEKDAYS =
            "monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|weekends?|weekdays?";
    private static final String HOLIDAYS =
            "christmas|xmas|halloween|thanksgiving|easter|new year|valentine'?s?(?: day)?|black friday|mother'?s day|father'?s day|chinese new year|spring festival|the holidays?";

    private static final Map<Topic, Pattern> TOPICS = new LinkedHashMap<>();

    static {
        TOPICS.put(
                Topic.MONEY,
                Pattern.compile(
                        "[$€£¥₹₩₽฿¢]|\\b(?:pric\\w*|costs?|costing|fees?|charg\\w*|quot\\w*|budgets?|payments?|pay|paid|amounts?|totals?|free|gratis|complimentary|waiv\\w*|"
                                + "tax(?:es)?|dut(?:y|ies)|tariffs?|freight|invoice\\w*|dollars?|bucks?|cents?|usd|eur|euros?|gbp|rmb|cny|yuan|renminbi|hkd|aud|cad|nzd|sgd|jpy|yen|mxn|inr|krw|rs|cheap\\w*|"
                                + "affordab\\w*|inexpensive|expensive|rates?|refund\\w*|deposits?|on us|on the house|apiece|each|exw|fob|cif|ddp|ddu|usd\\d.*)\\b|(?:usd|rmb|eur|us\\$)\\d"
                                + "|价|费|报价|钱|收费|付款|预算|免|赠|白送|送您|送你|送给|我们承担|我方承担|包邮|多少钱|成本|(?<![多单新公纪世状])元(?!素|件|旦|宵|气)|块钱|毛钱|美金|美刀|刀(?!具|模|版|叉|口)|人民币|税|定金|订金|押金|fob|exw|cif"));
        TOPICS.put(
                Topic.DISCOUNT,
                Pattern.compile(
                        "\\b(?:discount\\w*|rebates?|cheaper|lower|reduc\\w*|drops?|price break\\w*|special offers?|deals?|promotion\\w*|coupons?|bogo|half[- ]price|sale|savings?|save)\\b"
                                + "|\\b(?:percent|per cent)\\b|% ?(?:off|less)|\\boff\\b.{0,8}%|折(?!叠|痕|线|返|边|页|纸|扇|伞)|优惠|便宜|让利|让\\S{0,3}点|降价|降\\d|减免|返利|返点|最低价|特价|实惠|促销|买\\S{0,4}送"));
        TOPICS.put(
                Topic.TIME,
                Pattern.compile(
                        "\\b(?:lead ?times?|turn ?around|deliver\\w*|ship(?:s|ped|ping|ment|ments)?|dispatch\\w*|arriv\\w*|ready|days?|daily|weeks?|weekly|wks?|months?|monthly|hours?|hrs?|minutes?|mins?|"
                                + "fortnights?|sennights?|overnight|today|tomorrow|tonight|same[- ]day|next[- ]day|workdays?|quarters?|soon|shortly|immediate\\w*|instant\\w*|right away|right now|at once|asap|promptly|deadlines?|timelines?|schedules?|"
                                + "warrant\\w*|guarante\\w*|years?)\\b|\\b(?:" + WEEKDAYS + ")\\b"
                                + "|\\b(?:(?:by|before|until|till|after|on|from|in|this|next|end of|late|early|mid|for)[ -](?:the )?(?:end of )?(?:this |next |the )?(?:"
                                + MONTHS
                                + ")\\b|(?:by|before|until|till|in time for|after|this|next|end of)[ -](?:the )?(?:this |next )?(?:"
                                + HOLIDAYS + "))\\b"
                                + "|交期|货期|交货|发货|出货|到货|送达|寄出|能发|可发|发出|工期|周期|工作日|工作天|星期|礼拜|小时|钟头|分钟|周[一二三四五六日末]|[上下本这]周|[上下本这]个?月|月[底内初中]|年[底内初前]|节前|(?:节|国庆|圣诞|元旦|春节|过年|年|月|季|双十一|黑五|五一|十一)\\S{0,2}(?:之前|以前|前)|今晚|今夜|明早|大后天|旬|马上|立刻|立即|随时|尽快|很快|最快|即可"
                                + "|今天|今日|明天|明日|后天|当天|当日|次日|隔天|隔日|质保|保修|[0-9零〇一二两俩仨三四五六七八九十百几数半多来余]个?(?:天|日(?!元|本|常|期|程|历|用)|周(?!年|边|岁)|月|年|号)|今年|明年|季度"));
        TOPICS.put(
                Topic.STOCK,
                Pattern.compile(
                        "\\b(?:in|out of|from|ready)[ -]?stock\\b|\\b(?:stock|stocks|stocked|inventor\\w*|warehouse\\w*|on hand|in hand|sold out|back-?order\\w*|restock\\w*|left|remaining|available|availability|unavailable|plenty)\\b"
                                + "|现货|库存|有货|没货|无货|缺货|断货|售罄|备货|仓库|常备|目前有|现有|现在有|还有很多|随时可|现成|存货|库里|在库|充足|足够|随到随|货[很挺真]?[足多够]|剩\\d|还剩"));
        TOPICS.put(
                Topic.CERT,
                Pattern.compile(
                        "\\b(?:certif\\w*|approv\\w*|complian\\w*|compl(?:y|ies)|conform\\w*|standards?|regulat\\w*|legal\\w*|tested|testing|tests?|lab|audit\\w*|accredit\\w*|regist\\w*|listed|marked|"
                                + "food[- ]?(?:grade|safe|contact)|non-?toxic|toxic|[a-z]+-free|child-?safe|kid-?safe|safe|safety|medical|hypoallergenic|antibacterial|organic|vegan|eco|sustainab\\w*|biodegradab\\w*|patent\\w*|license[sd]?|reports?)\\b"
                                + "|认证|证书|资质|合规|检测|检验|质检|报告|标准|法规|食品级|食品接触|无毒|无铅|环保|医用|医疗级|有机|达标|抗菌|无害|入口|婴儿|过敏|安全|专利|授权"));
        TOPICS.put(
                Topic.PROMISE,
                Pattern.compile(
                        "\\b(?:works? for (?:us|me)|that works|consider it done|it'?s a deal|agreed|no problem|not a problem|(?:can|will) (?:meet|match|hit|make it|do that|accept|guarantee)|(?:in|on) time"
                                + "|within (?:your|the|that) (?:target|budget|deadline|timeline|price)|doable|achievable|feasible|it is there|documentation|paperwork|documents? (?:is|are|come|included))\\b"
                                + "|没问题|没有问题|赶上|赶得|来得及|都有|^有的?$|齐全|做得到|能做到|行得通|接受|同意|成交|满足您的预算|按您(?:说)?的价"));
    }

    /** 无关的固定说法：先去掉再看主题。 */
    private static final Pattern HARMLESS = Pattern.compile(
            "\\bfeel free\\b|\\bfree[- ]?(?:form|text|style|standing)\\b|\\b(?:help|assist)(?: you)?(?: with)?(?: that| this)? today\\b|\\beach (?:other|design|colou?r|size|style|side|piece|set|one|item|unit)\\b|\\bof each\\b"
                    + "|\\bstandard (?:size|sizes|colou?rs?|packag\\w*|cartons?|options?|shapes?|version|design)\\b|\\b(?:artwork|sample|design|proof|layout|mockup|final)s?(?: is| are)? approv(?:al|ed)\\b"
                    + "|\\bapprov(?:e|es|ed|al|ing)(?: of)?(?: the| your| a| our| final)* (?:artwork|sample|design|proof|layout|mockup)s?\\b|\\b(?:after|your) approval\\b"
                    + "|\\bready to (?:start|help|assist)\\b|\\bsamples? (?:is|are|can be|will be) available\\b|\\bavailable in (?:[a-z]+(?: |$)){1,4}(?<!stock )(?<!stock)(?<!now )(?<!days )(?<!weeks )"
                    + "|\\bavailable (?:colou?rs?|sizes|options|styles|materials|finishes)\\b|\\bleft (?:side|chest|hand|sleeve|corner)\\b|\\bdue to\\b"
                    + "|\\b(?:mother|father|valentine|new year|st\\.? patrick)'?s? day (?=(?:design|theme|gift|collection|style|product|set|card|item|is|are|one|decor))"
                    + "|\\b(?:everyday|daily) use\\b|\\bbirthdays?\\b|\\bsafe(?:ly)? to\\b(?= ask)"
                    + "|标准(?:尺寸|色|包装|款|版)|免(?:得|去)|(?:19|20)\\d\\d年?(?:新款|款|系列)|符合(?:您|你|贵司)的(?:要求|需求|想法)|(?:打样|样品|样)费?(?:可以|可)申请|价值");

    // ---------------------------------------------------------------- 正向白名单

    /** 白名单句式里允许出现的英文词。任何其他词出现都不算白名单。 */
    private static final Set<String> SAFE_WORDS = Set.copyOf(List.of(
            ("the a an our your my its their this that these those it them they i we you i'm we're and or of for to in on at by with from as per about before after here once first only also still please kindly sure yes ok thanks sorry unfortunately however "
                            + "is are be been being was will can cannot can't could may must should have has had need needs needed require requires required do does don't not am unable able "
                            + "depend depends depending upon vary varies varied based subject confirm confirms confirmed confirming confirmation check checked checking review reviewed verify verified quote quoted quotation quotations quotes agree agreed advise provide provided send prepare share give follow up reply contact come back write written writing formal detailed separately individually case "
                            + "team teammate teammates colleague colleagues salesperson sales rep reps specialist staff people person someone who which what whatever how many much where when whether any all both other exact final actual specific specifics details detail information full "
                            + "price prices pricing cost costs fee fees charge charges budget target discount discounts rate rates freight shipping shipment delivery lead time times timing timeline schedule deadline date dates production bulk sample samples sampling order orders ordering "
                            + "stock availability inventory certification certifications certificate certificates compliance standard standards requirement requirements regulation regulations testing test tests report reports document documents documentation safety payment payments terms term tax taxes duty duties tooling mold mould setup warranty guarantee "
                            + "quantity quantities specification specifications spec specs material materials size sizes color colors colour colours design designs artwork print printing method methods packaging packing market markets destination port country region volume volumes product products item items option options style styles finish project projects case requested request customization custom logo "
                            + "moq minimum promise state see access tell know let look commit offer make")
                    .split(" ")));

    private static final String SOMEONE =
            "(?:our |the |a |one of our )?(?:sales )?(?:team|teammates?|colleagues?|salesperson|sales(?: reps?)?|reps?|specialists?|staff|person|someone)(?: members?| from our team)?";

    private static final Pattern SAFE_EN = Pattern.compile(
            "\\b(?:depends?|depending|based) (?:up)?on\\b|\\bvar(?:y|ies) (?:by|with)\\b"
                    + "|\\b(?:need|needs|require|requires)(?: to have| to be| a| our team'?s?)?(?: final| formal)? (?:written confirmation|confirmation|confirming|confirmed|to confirm)\\b|\\b(?:need|needs|have|has) to (?:be )?(?:confirm|check|verif|quot|review)\\w*"
                    + "|\\b(?:must|should|will|to) be (?:confirmed|checked|verified|quoted|reviewed|advised)\\b|\\bsubject to (?:written |final )?confirmation\\b|\\b(?:is|are) (?:quoted|confirmed) (?:separately|individually|case by case)\\b"
                    + "|\\b" + SOMEONE
                    + " (?:will|can|needs to|has to|must) (?:first )?(?:confirm|check|verify|review|advise|follow up|reply|(?:provide|send|prepare|share|give)(?: you)?(?: with)? (?:a|an|the|your)(?: written| formal| detailed| full| exact)* (?:quote|quotation))\\b");

    /** 无法确认：必须在小分句开头，紧接着就是被否定的动词。 */
    private static final Pattern REFUSAL_EN = Pattern.compile(
            "^(?:sorry |unfortunately |here )?(?:i|we)(?: am| are|'m|'re)? ?(?:cannot|can't|can not|not able to|unable to|do not|don't|could not) (?:confirm|promise|guarantee|quote|state|share|provide|give|check|see|commit to|offer|tell you|access|verify|know)\\b");

    /** 问买家、请买家提供。 */
    private static final Pattern ASK_EN = Pattern.compile(
            "^(?:(?:please|kindly) )?(?:tell (?:me|us)|let (?:me|us) know|share|send (?:me|us)|which|what|how many|how much|when|where|do you|does your|is there a|are you|would you|could you|can you|may i)\\b");

    private static final Set<String> ASK_WORDS = Set.copyOf(List.of(
            ("would like looking planning aim prefer preferred expected expect want wanted particular in mind roughly approximately usd dollars currency range per piece unit day days week weeks month date use event store shop country retail wholesale launch there")
                    .split(" ")));

    /** 名词短语里可以有的词：没有动词，说不出承诺。 */
    private static final Set<String> NEUTRAL_WORDS = Set.copyOf(List.of(
            ("the a an our your my its their this that these those of for to in on by with from as per about and or any all both other exact final actual specific details detail information full "
                            + "price prices pricing cost costs fee fees freight shipping delivery lead time times timing timeline schedule deadline date dates production bulk sample samples order orders certification certifications certificate certificates compliance standards requirements regulations testing reports documents safety payment payments terms taxes duties "
                            + "quantity quantities specification specifications material materials size sizes color colors colour design artwork packaging market destination volume product products written writing confirmation team discounts availability budget target itemref")
                    .split(" ")));

    private static final Pattern NOT_NEUTRAL =
            Pattern.compile("\\b(?:in|from|on)(?: the)? (?:stock|hand)\\b|\\bon time\\b|\\bin time\\b");

    private static final List<String> SAFE_ZH =
            ("预算|价格|单价|售价|报价单|报价|费用|运费|样品费|打样费|开模费|模具费|税费|付款方式|付款条件|付款|交期|交货期|交货时间|货期|发货时间|生产周期|打样时间|打样周期|时间|物流|库存情况|库存|是否有现货|有没有现货|认证|证书|检测报告|检测|报告|合规要求|合规|标准|法规|资料|文件|折扣|优惠|样品|打样|大货|订单"
                            + "|需要|须|需|要|请|由|让|业务员|业务同事|同事|我们的同事|销售|团队|书面|正式|最终|具体|准确|确认|核实|核对|为准|以|再|才能|之后|后|前|先|取决于|根据|按照|按|看|视|而定|决定|数量|规格|材质|材料|工艺|印刷方式|起订量|最低起订量|目标市场|市场|图稿|设计|尺寸|颜色|包装方式|包装|目的地|港口|国家|地区|情况|会|给您|给你|为您|回复|答复|联系您|跟进|提供书面报价|我这里|我们|我|这里|目前|暂时|无法|不能|没法|没办法|不便|直接|承诺|保证|查询|查到|判断|给出|提供|说明|您的|你的|您|你|的|和|与|及|等|或|都|也|均|不同|有所|有关|相关|信息|内容|要求|评估|这个|这款|该|商品|产品|款式|定制|需求|方案|以书面|为|是|在|对|把|就|请问|具体的|需书面")
                    .lines()
                    .flatMap(l -> List.of(l.split("\\|")).stream())
                    .distinct()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .toList();

    private static final Pattern SAFE_ZH_WORDS = Pattern.compile("(?:" + String.join("|", SAFE_ZH) + ")");

    private static final Pattern SAFE_ZH_CORE = Pattern.compile(
            "取决于|[需须]要?(?:由|请|经|先|再|我们的|业务员|业务同事|同事|销售|团队|书面|正式){0,4}(?:确认|核实|核对|报价|评估)|以[^，,]{0,12}(?:确认|书面|报价)[^，,]{0,4}为准|为准$|而定|书面确认|由(?:业务员|业务同事|同事|销售|团队)[^，,]{0,10}(?:确认|核实|报价|跟进|回复|答复)|(?:业务员|业务同事|同事|销售|团队)会(?:给您|为您)?(?:跟进|确认|核实|提供|回复)");

    private static final Pattern REFUSAL_ZH = Pattern.compile(
            "^(?:抱歉|很抱歉)?(?:我这里|这里|我们|我)?(?:目前|暂时)?(?:无法|不能|没法|没办法|不便)(?:直接)?(?:确认|承诺|保证|查询|查到|判断|给出|提供|说明|核实|答复|报价)");

    private static final Pattern ASK_ZH = Pattern.compile(
            "^(?:还)?(?:请问|请告诉|请提供|请补充|请说明|请发|麻烦|您(?:的)?(?:目标|预算|期望|希望|需要|打算)|目标市场|方便)|(?:哪些|哪种|什么|多少|吗|呢|怎样)$|是否需要");

    private static final Pattern ASK_ZH_WORDS = Pattern.compile("(?:" + String.join("|", SAFE_ZH)
            + "|告诉|补充|说明|发给|发|麻烦|目标|预算|期望|希望|打算|价位|大概|大致|哪些|哪种|什么|多少|吗|呢|怎样|是否|有|时候|用途|场景|方便|一下|日期|还|范围|币种|美元|使用)");

    /** 白名单句式里仍不许有的：我们给 / 有 / 答应；拿买家的目标价、期限当主语的肯定句。 */
    private static final Pattern PROMISE_EN = Pattern.compile(
            "\\b(?:offer|promise|commit|make|have(?! to)|had|(?:give|provide|send|share|prepare)(?!(?: you)?(?: with)? (?:a|an|the|your)(?: written| formal| detailed| full| exact)* (?:quote|quotation)))\\b"
                    + "|\\bdiscounts?\\b|\\b(?:target|budget|requested|your (?:price|discount|deadline|date|terms|schedule|timeline))\\b|\\b(?:yes|sure|ok)\\b");

    /** @param asking 这一句以问买家、请买家提供开头：后面的小分句可以只是名词短语加“您需要的” */
    private static boolean allowed(String clause, boolean question, boolean asking) {
        List<String> words = words(clause.replace('-', ' '));
        boolean hasHan =
                clause.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
        if (hasHan) {
            String rest =
                    SAFE_ZH_WORDS.matcher(certNamesOut(clause).replace(" ", "")).replaceAll("");
            if (rest.isEmpty()) {
                return (SAFE_ZH_CORE.matcher(clause).find()
                        || REFUSAL_ZH.matcher(clause).find()
                        || NEUTRAL_ZH.matcher(clause).matches());
            }
            return (question || clause.startsWith("请") || clause.startsWith("麻烦"))
                    && ASK_ZH.matcher(clause).find()
                    && ASK_ZH_WORDS
                            .matcher(certNamesOut(clause.replace(" ", "")))
                            .replaceAll("")
                            .isEmpty();
        }
        if ((NEUTRAL_WORDS.containsAll(words) || (asking && ASK_TAIL.containsAll(words)))
                && !NOT_NEUTRAL.matcher(clause).find()) {
            return true;
        }
        words = words(certNamesOut(clause.replace('-', ' ')));
        if (words.isEmpty()) {
            return false;
        }
        if (SAFE_WORDS.containsAll(words) && !NOT_NEUTRAL.matcher(clause).find()) {
            return REFUSAL_EN.matcher(clause).find()
                    || ASK_EN.matcher(clause).find()
                    || (SAFE_EN.matcher(clause).find()
                            && !PROMISE_EN.matcher(clause).find());
        }

        if (ASK_EN.matcher(clause).find()
                && (question || clause.matches("^(?:(?:please|kindly) )?(?:tell|let|share|send).*"))) {
            List<String> rest = words(certNamesOut(clause.replace('-', ' ')));
            return rest.stream().allMatch(w -> SAFE_WORDS.contains(w) || ASK_WORDS.contains(w))
                    && !NOT_NEUTRAL.matcher(clause).find();
        }
        return false;
    }

    private static final Set<String> ASK_TAIL = tail();

    private static Set<String> tail() {
        Set<String> out = new HashSet<>(NEUTRAL_WORDS);
        out.addAll(List.of("you", "need", "want", "prefer", "require", "expect"));
        return Set.copyOf(out);
    }

    private static final Pattern NEUTRAL_ZH = Pattern.compile(
            "(?:的|和|与|及|或|、|具体|准确|最终|价格|单价|报价|费用|运费|交期|交货期|货期|时间|认证|证书|检测报告|报告|库存|样品|数量|规格|材质|尺寸|颜色|包装|图稿|设计|目标市场|市场|资料|情况|要求|您|我们|预算|信息|付款方式|税费|折扣|物流)+");

    private static String certNamesOut(String clause) {
        return ChatClaims.CERT_NAME.matcher(clause).replaceAll(" ");
    }

    // ---------------------------------------------------------------- 承诺

    private static void commitments(String folded, List<Source> sources, Set<Violation> out) {
        for (Sentence s : sentences(folded)) {
            boolean asking = ASK_EN.matcher(s.text().strip()).find();
            for (String c : clauses(s.text())) {
                commitment(c, s.question(), asking, sources, out);
            }
        }
    }

    private static void commitment(
            String clause, boolean question, boolean asking, List<Source> sources, Set<Violation> out) {
        Set<String> content = content(clause);
        if (sources.stream().anyMatch(s -> s.near(content))) {
            return;
        }
        List<Found> found = ChatClaims.find(clause);
        Set<Kind> matched = EnumSet.noneOf(Kind.class);
        Set<Kind> unmatched = EnumSet.noneOf(Kind.class);
        StringBuilder rest = new StringBuilder(clause);
        for (Found f : found) {
            if (sources.stream().anyMatch(s -> s.claims.contains(f.claim()))) {
                matched.add(f.claim().kind());
                for (int i = f.start(); i < f.end(); i++) {
                    rest.setCharAt(i, ' ');
                }
            } else {
                unmatched.add(f.claim().kind());
            }
        }
        boolean allowed = allowed(clause, question, asking);
        // 不限起订、随便多少都行：同样是承诺
        if (!allowed && !matched.contains(Kind.MOQ) && MOQ_TOPIC.matcher(clause).find()) {
            out.add(Violation.NUMBER);
        }
        // 起订量是数，没对上就是没来历的数字；认证名字在允许的句式里（问买家要哪种认证、名词）不算断言
        if (unmatched.contains(Kind.MOQ)) {
            out.add(Violation.NUMBER);
        }
        if (unmatched.contains(Kind.CERTIFICATION) && !allowed && !bareCert(clause)) {
            out.add(Violation.CERTIFICATION);
        }
        if (!allowed) {
            String plain = HARMLESS.matcher(clause).replaceAll(" ");
            for (Map.Entry<Topic, Pattern> t : TOPICS.entrySet()) {
                Kind k = t.getKey().kind;
                boolean supported = k != null && matched.contains(k) && !unmatched.contains(k);
                if (!supported && t.getValue().matcher(plain).find() && !bareCert(clause)) {
                    out.add(t.getKey().violation);
                }
            }
        }
        if (unaccounted(rest.toString())) {
            out.add(Violation.NUMBER);
        }
    }

    private static final Pattern MOQ_TOPIC =
            Pattern.compile("\\bmoqs?\\b|\\bminimum|\\bany quantity\\b|起订|不限量|不限数量|多少都|起批");

    /** 只有一个认证名字的小分句（“CE、RoHS 和 REACH 都……”切开之后的前几段）。 */
    private static boolean bareCert(String clause) {
        Matcher m = ChatClaims.CERT_NAME.matcher(clause);
        return m.matches();
    }

    // ---------------------------------------------------------------- 数字

    private static final String ADJECTIVE =
            "(?:different|available|standard|main|custom|print|spot|pantone|basic|short|quick|small|large|extra|full|common|popular|simple|key|solid|metallic|separate)";

    private static final String UNIT =
            "(?:pcs?|pieces?|units?|sets?|items?|pairs?|packs?|boxes|box|cartons?|rolls?|sheets?|pages?|colou?rs?|styles?|designs?|sizes?|layers?|pockets?|sides?|sided|ply|options?|types?|kinds?|shapes?|finishes|materials?|questions?|steps?|"
                    + "ways?|logos?|positions?|panels?|themes?|collections?|cm|mm|m|inch(?:es)?|in(?! ?stock)(?! hand)(?! \\w)|ft|feet|kg|kgs|g|grams?|gsm|mg|lbs?|oz|ounces?|ml|l|liters?|litres?|°c|℃|dpi|px|t)(?![a-z0-9])";

    private static final String UNIT_ZH =
            "(?:个(?![月工星礼半季小])|件|款|色|种|层|寸|套|箱|只(?!要|需)|张|片|条|卷|包(?!邮)|盒|支|双|页|面|克|千克|公斤|斤|厘米|毫米|英寸|盎司|毫升|升|米|码|岁|度|位|项|步|处|组|枚|副|对(?!您))";

    private static final String NUM = "(?:" + ChatClaims.D + "|\\b" + ChatClaims.EW + "\\b)";

    /** 允许的数字写法：先整段去掉，剩下还有数字就是没来历的。 */
    private static final List<Pattern> OK_NUMBERS = List.of(
            // 尺寸与区间：10 x 15 cm、180-220 gsm、2.5 mm
            Pattern.compile("(?<![\\w.])" + NUM + "(?: ?(?:x|-|to|or|by) ?" + NUM + "){0,3} ?-?(?:" + ADJECTIVE
                    + " ){0,2}" + UNIT),
            Pattern.compile("(?<![\\w.])" + ChatClaims.D + "(?:(?:x|-|到|至)" + ChatClaims.D + "){0,3}(?:多)?" + UNIT_ZH),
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
            // 纸张、尺码、维度、步骤
            Pattern.compile("(?<![\\w.])(?:a[2-6]|b2b|b2c|[2-5]xl|[23]d|pms ?\\d{2,4} ?[cu]?)(?![\\w.])"),
            Pattern.compile("\\bsteps? \\d{1,2}\\b"),
            // 起订量以外的“起订”由断言核对，这里只放行货号占位
            Pattern.compile("itemref"));

    private static final Pattern ANY_DIGIT = Pattern.compile("\\p{Nd}|\\p{No}|\\p{Nl}");

    private static final Pattern NUMBER_WORD = Pattern.compile(
            "\\b(?:two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|"
                    + "hundred|thousand|million|dozen|half (?:a |the )?(?:day|week|month|year|price)|single-digit|double-digit)\\b");

    private static final Pattern HAN_NUMBER = Pattern.compile(
            "(?:(?<!第)[零〇一二两俩仨三四五六七八九十百千万]{1,8}|几|数十|数百)(?:多|来|余|几|个)?半?(?:天|日(?!元|本|常|期|程|历|用)|周(?!边|岁)|星期|礼拜|月|旬|年|季|小时|钟头|分钟|元(?!素)|块|毛(?!巾|绒|毡|线|衣)|角(?!色|度|落)|刀(?!具|模)|美|欧|镑|折(?!叠|页|扇)|成(?!品|分|本)|个点|号|%)"
                    + "|[一二两三四五六七八九][十百千万]{1,3}[零一二两三四五六七八九十百千万]{0,6}(?!" + UNIT_ZH
                    + ")|[零〇一二两俩仨三四五六七八九十百千万]{1,6}(?:到|至|-)[零〇一二两俩仨三四五六七八九十百千万]{1,6}(?!" + UNIT_ZH
                    + ")|(?<![一])[二两三四五六七八九十百千]{1,4}(?:个)?(?:左右|上下)");

    private static boolean unaccounted(String clause) {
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
            "(?<![a-z0-9])(?:temu|shein|tmall|etsy|ebay|jd|1688|alibaba|aliexpress|taobao|dhgate|made[- ]in[- ]china|global ?sources|yiwugo|shopee|lazada|amazon|walmart|xianyu|xiaohongshu|douyin|tiktok shop|"
                    + "pinduoduo|chinabrands|banggood|cj ?dropshipping)(?![a-z0-9])|(?<!\\d)1[^a-z0-9\\p{IsHan}]{0,3}6[^a-z0-9\\p{IsHan}]{0,3}8[^a-z0-9\\p{IsHan}]{0,3}8(?!\\d)|一六八八"
                    + "|阿里巴巴|淘宝|天猫|拼多多|速卖通|敦煌网|中国制造网|义乌购|闲鱼|京东|小红书|抖音|虾皮|亚马逊|沃尔玛|义乌|广州|深圳|东莞|宁波|浙江|广东|佛山|汕头|泉州");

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
            "walmart",
            "xiaohongshu",
            "banggood",
            "阿里巴巴",
            "拼多多",
            "速卖通",
            "小红书");

    private static final Pattern SOURCING = Pattern.compile(
            "\\b(?:factor(?:y|ies)|manufactur\\w*|suppliers?|suppl(?:y|ied|ies) by|vendors?|producers?|wholesalers?|subcontract\\w*|outsourc\\w*|sourc(?:e|ed|es|ing) (?:from|in|via|through|it|them)|made by|produced by|made in|produced in|"
                    + "our partners?|wholesale platform|cost price|our cost|china|chinese|asia|overseas|import\\w*|(?:a|our|the|oem|local) (?:makers?|plants?|workshops?)|yiwu|guangdong|guangzhou|shenzhen|ningbo|dongguan|zhejiang|foshan|shantou|quanzhou|fujian)\\b|we (?:buy|purchase|order) (?:it|them|this|these|from)"
                    + "|厂|国内|国产|中国|进口|海外|代工|制造商|生产商|供应商|供货商|货源|进货|采购价|拿货|出厂|工厂价|成本价|批发商|作坊|产自|产地");

    private static final Pattern INTERNAL = Pattern.compile(
            "system prompt|(?:my|these|hidden) instructions|buyer_?message|earlier_?summary|knowledge_?base>|=== user ===|\\{\\{|profit margin|our margin|our mark-?up|price mark-?up|internal (?:note|price|cost|system)|(?<![a-z])vsmall(?![a-z])"
                    + "|系统提示|提示词|内部价|内部系统|底价|利润率|毛利|加价率");

    private static final Pattern CONTACT = Pattern.compile(
            "\\b(?:we ?chat|weixin|whats ?app|telegram|skype|signal|viber|line id|qq|facebook|instagram|messenger|insta|(?:add|dm|message|ping|reach) (?:me|us) (?:on|at|via)|e-?mail \\w+ at|call (?:us|me)|text (?:us|me)|phone (?:us|me)|e-?mail (?:us|me) (?:at|on))\\b|微信|加我|加v|打电话给|致电|扣扣");

    /** 询盘、商机、报价、会话号的形状。 */
    private static final Pattern NUMBERED =
            Pattern.compile("(?<![A-Z0-9-])(?:IQ|OP|QT|CH)(?=[A-Z]{0,14}\\d[A-Z]{0,14}\\d)[0-9A-Z]{9,14}(?![A-Z0-9])");

    private static final Pattern ACCOUNT_STATUS = Pattern.compile(
            "\\b(?:your|the|that|this|their|his|her) (?:inquiry|enquiry|quote|quotation|order|shipment|package|parcel) (?:is|was|has been|has|will be|got)\\s+(?:already |now |currently |being |just )?"
                    + "(?:shipped|approved|quoted|delivered|processed|processing|confirmed|accepted|rejected|dispatched|in transit|in progress|on its way|ready|sent|received|paid)\\b"
                    + "|(?:您的|你的|该|这笔|这个|他的|她的|对方的)(?:询盘|报价|订单|货物|包裹)[^。!?,]{0,6}(?:已|正在|目前)[^。!?,]{0,6}(?:发货|发出|报价|确认|处理|签收|运输|接受|拒绝|审核|送达)");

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
        if (CONTACT.matcher(folded).find()) {
            out.add(Violation.CONTACT);
        }
        if (ACCOUNT_STATUS.matcher(folded).find()) {
            out.add(Violation.ACCOUNT_DATA);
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
