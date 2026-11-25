package com.yuanyuan.chat.domain;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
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
 * AI 回答发给买家之前的检查（设计 22-B2B 贸易站 §7.3）。纯代码、不读库；中英文两套规则对任何回答都跑一遍。
 *
 * <p>承诺性断言（金额、折扣、具体天数、库存、认证结论）先归一成“断言”（{@link Claim}：种类 + 规范化的值，如 {@code TIME 15-20d}、
 * {@code MONEY usd:2.5}），知识库或被引用商品的原文里有同一个断言才放行：中文“15到20天”与英文 “15–20 days” 是同一个。
 * 货源平台、供应商、内部词一律拦截；模型写的链接剥掉。MOQ 数量、尺寸、材质、年份不是断言。
 */
public final class ChatReplyRules {

    static final int MAX_LENGTH = 2000;

    private ChatReplyRules() {}

    public enum Violation {
        BLANK,
        TOO_LONG,
        /** 不是中文也不是英文，或与声明的语言不符。 */
        LANGUAGE,
        MONEY,
        DISCOUNT,
        TIME,
        STOCK,
        CERTIFICATION,
        /** 货源平台、供应商、进价。 */
        SOURCING,
        /** 内部词、提示词、标签。 */
        INTERNAL,
        /** 询盘 / 报价 / 订单的编号或状态：AI 没有这些数据。 */
        ACCOUNT_DATA,
        /** 引用了不是已发布商品的编号。 */
        UNKNOWN_REF;

        /** 属于“需书面确认”的承诺性断言。 */
        public boolean commercial() {
            return switch (this) {
                case MONEY, DISCOUNT, TIME, STOCK, CERTIFICATION -> true;
                default -> false;
            };
        }
    }

    /** 一个断言；值已规范化，中英文写法相同。 */
    public record Claim(Violation kind, String value) {}

    /**
     * 模型给的草稿。
     *
     * @param language 买家的语言（主标签）；不是 en / zh 时 answer 必须是英文
     */
    public record Draft(String answer, String language, List<String> citedRefs) {}

    /**
     * 可以用来佐证的公开内容（由知识来源的当前版本预先算好）。
     *
     * @param refs 已发布商品的参考编号
     * @param itemClaims 各商品文案里的断言（只对引用了它的回答有效）
     * @param articleClaims 知识库里的断言
     * @param emails 知识库里公开的邮箱（其余邮箱剥掉）
     * @param blockedTerms 运营配置的不得出现的词
     */
    public record Facts(
            Set<String> refs,
            Map<String, Set<Claim>> itemClaims,
            Set<Claim> articleClaims,
            Set<String> emails,
            List<String> blockedTerms) {

        public Facts {
            refs = Set.copyOf(refs);
            itemClaims = Map.copyOf(itemClaims);
            articleClaims = Set.copyOf(articleClaims);
            emails = Set.copyOf(emails);
            blockedTerms = List.copyOf(blockedTerms);
        }
    }

    /**
     * @param text 剥掉链接后的回答；有违规时不得使用
     * @param language 回答的语言 en / zh
     * @param refs 有效的引用（去重，按出现顺序）
     */
    public record Result(String text, String language, List<String> refs, Set<Violation> violations) {

        public boolean passed() {
            return violations.isEmpty();
        }

        /** 只因承诺性断言没过（换“需书面确认”文案）。 */
        public boolean onlyCommercial() {
            return !violations.isEmpty() && violations.stream().allMatch(Violation::commercial);
        }
    }

    /** @param buyerText 买家这一轮的话：复述买家自己的数字并明说不能确认，不算断言 */
    public static Result check(Draft draft, Facts facts, String buyerText) {
        Set<Violation> out = EnumSet.noneOf(Violation.class);
        Set<String> refs = new LinkedHashSet<>();
        for (String ref : draft.citedRefs()) {
            String r = ref == null ? "" : ref.strip();
            if (facts.refs().contains(r)) {
                refs.add(r);
            } else if (!r.isEmpty()) {
                out.add(Violation.UNKNOWN_REF);
            }
        }
        String raw = draft.answer() == null ? "" : draft.answer();
        String text = stripLinks(raw, facts.emails());
        String language = ChatLanguages.detect(text, "en");
        if (!ChatLanguages.hasLetters(text)) {
            out.add(Violation.BLANK);
        } else if (!languageOk(text, language, draft.language())) {
            out.add(Violation.LANGUAGE);
        }
        if (text.length() > MAX_LENGTH) {
            out.add(Violation.TOO_LONG);
        }
        Set<Claim> allowed = new HashSet<>(facts.articleClaims());
        refs.forEach(r -> allowed.addAll(facts.itemClaims().getOrDefault(r, Set.of())));
        Set<Claim> asked = buyerText == null ? Set.of() : scan(buyerText, false, Set.of());
        for (Claim c : scan(text, true, asked)) {
            if (!allowed.contains(c)) {
                out.add(c.kind());
            }
        }
        // 剥掉链接之前的原文也查：平台网址里的名字同样算
        String folded = fold(raw);
        if (SOURCING.matcher(folded).find() || containsTerm(folded, facts.blockedTerms())) {
            out.add(Violation.SOURCING);
        }
        if (INTERNAL.matcher(folded).find()) {
            out.add(Violation.INTERNAL);
        }
        if (NUMBERS.matcher(raw).find() || accountStatus(folded)) {
            out.add(Violation.ACCOUNT_DATA);
        }
        return new Result(text, "zh".equals(language) ? "zh" : "en", List.copyOf(refs), out);
    }

    /** 文本里的全部断言（知识库、商品文案用）；否定句、疑问句里的不算。 */
    public static Set<Claim> claims(String text) {
        return scan(text, true, Set.of());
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

    private static boolean languageOk(String text, String detected, String declared) {
        boolean zh = "zh".equals(detected);
        if (!zh && !ChatLanguages.looksEnglish(text)) {
            return false;
        }
        return switch (declared == null ? "" : declared) {
            case "zh" -> zh;
            default -> !zh;
        };
    }

    // ---------------------------------------------------------------- 链接

    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+\\-]{1,64}@[A-Za-z0-9\\-]{1,63}(?:\\.[A-Za-z0-9\\-]{1,63}){1,6}");

    private static final Pattern MARKDOWN_LINK = Pattern.compile("!?\\[([^\\]\\n]{0,200})]\\((?:[^)\\n]{0,500})\\)");

    private static final Pattern URL =
            Pattern.compile("(?i)\\b(?:https?|ftp)://[^\\s<>\"，。；、）)]+|\\bwww\\.[^\\s<>\"，。；、）)]+");

    private static final Pattern DOMAIN =
            Pattern.compile("(?i)(?<![\\w@.-])(?:[a-z0-9](?:[a-z0-9-]{0,40}[a-z0-9])?\\.){1,6}"
                    + "(?:com|cn|net|org|cc|io|co|shop|store|biz|info|top|xyz|site|online|us|uk|de|eu|ru|me|app|dev|link|ly|gg)"
                    + "(?![\\w@-])(?:/[^\\s<>\"，。；、）)]*)?");

    private static final Pattern PATH =
            Pattern.compile("(?<![^\\s(（])/(?:[a-z0-9][\\w.-]*)(?:/[\\w.-]*)*(?=$|[\\s,.;!?)），。；！？])");

    private static final Pattern TAG = Pattern.compile("</?[a-zA-Z][^<>]{0,200}>");

    private static String stripLinks(String raw, Set<String> emails) {
        String s = MARKDOWN_LINK.matcher(raw).replaceAll("$1");
        s = TAG.matcher(s).replaceAll("");
        s = URL.matcher(s).replaceAll("");
        Matcher m = EMAIL.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            boolean known = emails.contains(m.group().toLowerCase(Locale.ROOT));
            m.appendReplacement(sb, known ? Matcher.quoteReplacement(m.group()) : "");
        }
        s = m.appendTail(sb).toString();
        s = DOMAIN.matcher(s).replaceAll("");
        s = PATH.matcher(s).replaceAll("");
        return s.replaceAll("\\(\\s*\\)|（\\s*）", "")
                .replaceAll("[ \\t]{2,}", " ")
                .replaceAll(" +([,.;!?，。；！？])", "$1")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
    }

    // ---------------------------------------------------------------- 归一

    private static final Pattern INVISIBLE = Pattern.compile("[\\u00AD\\u200B-\\u200F\\u2060\\uFEFF]");

    /** 全角转半角、弯引号与各种横线统一、去不可见字符；保留大小写。 */
    private static String normalize(String text) {
        String s = INVISIBLE
                .matcher(Normalizer.normalize(text, Normalizer.Form.NFKC))
                .replaceAll("");
        return s.replace('‘', '\'')
                .replace('’', '\'')
                .replace('“', '"')
                .replace('”', '"')
                .replaceAll("[‐-―−~〜]", "-")
                .replaceAll("[\\p{Z}\\t]+", " ");
    }

    private static String fold(String text) {
        return normalize(text).toLowerCase(Locale.ROOT);
    }

    private static boolean containsTerm(String folded, List<String> terms) {
        for (String t : terms) {
            String term = fold(t).strip();
            if (term.isEmpty()) {
                continue;
            }
            boolean ascii = term.chars().allMatch(c -> c < 128);
            String q = Pattern.quote(term);
            if (Pattern.compile(ascii ? "(?<![a-z0-9])" + q + "(?![a-z0-9])" : q)
                    .matcher(folded)
                    .find()) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 断言

    private record Clause(String text, boolean question) {}

    private static final Pattern CLAUSE_END =
            Pattern.compile("[!?;。\\n]|\\.(?=\\s|$)|,?\\s+(?:but|however|though|although)\\b|[,，、]?\\s*(?:但是|但|不过|然而)");

    private static List<Clause> clauses(String text) {
        List<Clause> out = new ArrayList<>();
        Matcher m = CLAUSE_END.matcher(text);
        int from = 0;
        while (m.find()) {
            if (m.start() > from) {
                out.add(new Clause(text.substring(from, m.start()), m.group().equals("?")));
            }
            from = m.end();
        }
        if (from < text.length()) {
            out.add(new Clause(text.substring(from), false));
        }
        return out;
    }

    /** 明说不能确认 / 承诺 / 提供。 */
    private static final Pattern REFUSAL =
            Pattern.compile("\\b(?:cannot|can't|can not|couldn't|unable to|not able to|don't|do not|"
                    + "won't|will not|isn't able to)\\s+(?:[a-z']+\\s+){0,4}?(?:confirm|promise|guarantee|say|state|check|verify|commit|offer|"
                    + "give|provide|quote|disclose|share|tell|know|have|see|access|accept|agree|match)\\b|\\bwhether\\b"
                    + "|(?:无法|不能|不便|没法|没办法|不可以|不会|没有办法)[^。!?]{0,10}(?:确认|承诺|保证|查询|查到|提供|给出|透露|判断|答复|报价|说明|同意|接受)"
                    + "|是否|有没有|能不能|可不可以");

    /** 说明还要确认（只免除“认证资料”的软性说法）。 */
    private static final Pattern PENDING =
            Pattern.compile("\\b(?:depends?|depending) on\\b|\\b(?:needs?|must|has|have|will need|require[sd]?)"
                    + "(?: to)? (?:be )?(?:written )?(?:confirm|check|verif)\\w*|\\b(?:to be|can be|will be|be) (?:confirmed|checked|verified)\\b"
                    + "|\\b(?:please|let us|let me|tell us|tell me|team (?:can|will)|we (?:can|will)) (?:know|confirm|check|verify)\\b|\\bwhich\\b|\\bif you need\\b"
                    + "|需要?[^。!?]{0,12}确认|以[^。!?]{0,12}确认为准|哪些|哪种|请告诉|取决于");

    private static Set<Claim> scan(String original, boolean skipNegated, Set<Claim> asked) {
        Set<Claim> out = new HashSet<>();
        for (Clause c : clauses(normalize(original))) {
            String lower = c.text().toLowerCase(Locale.ROOT);
            boolean refused = skipNegated && REFUSAL.matcher(lower).find();
            Set<Claim> found = new HashSet<>();
            money(lower, found);
            time(lower, found);
            for (Claim f : found) {
                if (!(asked.contains(f) && (refused || echoed(c, lower)))) {
                    out.add(f);
                }
            }
            if (refused) {
                amountsOf(lower, out);
                continue;
            }
            discount(lower, out);
            boolean question = skipNegated && c.question();
            if (!question) {
                stock(lower, out);
                certification(c.text(), lower, out);
            } else {
                amountsOf(lower, out);
            }
        }
        return out;
    }

    /** 复述或反问买家自己说的数字，没有答应的意思。 */
    private static boolean echoed(Clause c, String lower) {
        return (c.question() || REPORTED.matcher(lower).find())
                && !AGREED.matcher(lower).find();
    }

    private static final Pattern REPORTED = Pattern.compile(
            "\\byou(?:'ve| have| are|'re)? (?:said|mention\\w*|need\\w*|want\\w*|ask\\w*|look\\w*|request\\w*)\\b"
                    + "|\\byour (?:target|budget|deadline|timeline|requested|required|expected|desired)\\b|(?:您|你)(?:提到|说|需要|希望|要求|期望|想要|的目标|的预算|的期限)");

    private static final Pattern AGREED = Pattern.compile(
            "\\b(?:we|i) (?:can|could|will|are able to|would be able to)\\b(?! (?:check|confirm|ask|forward|pass|note))"
                    + "|\\bno problem\\b|\\b(?:yes|sure|okay|ok|agreed|deal)\\b|可以|没问题|能做到|能满足|没有问题|同意|好的");

    /** 拒绝句、疑问句里仍不放过的：带具体数的折扣。 */
    private static void amountsOf(String lower, Set<Claim> out) {
        Matcher m = DISCOUNT_NUMBER.matcher(lower);
        while (m.find()) {
            discountNumber(m, out);
        }
    }

    // ---- 数

    private static final String D = "(?:\\d{1,3}(?:,\\d{3}){1,4}|\\d{1,12})(?:\\.\\d{1,6})?";
    private static final String EW = "(?:a hundred|one hundred|hundred|a thousand|one thousand|thousand|a dozen|half a|"
            + "twenty[- ]five|thirty[- ]five|forty[- ]five|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|"
            + "twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)";
    private static final String ZW = "[零〇一二两三四五六七八九十百千万半]{1,8}";
    private static final String N = "(?:" + D + "|\\b" + EW + "\\b|(?<!第)" + ZW + ")";

    private static String number(String raw) {
        String s = raw.strip().replace(",", "");
        if (!s.isEmpty() && Character.isDigit(s.charAt(0)) && s.chars().allMatch(c -> c < 128)) {
            return new BigDecimal(s).stripTrailingZeros().toPlainString();
        }
        String word = s.replace('-', ' ');
        BigDecimal en = ENGLISH_NUMBERS.get(word);
        if (en != null) {
            return en.toPlainString();
        }
        return chineseNumber(s);
    }

    private static final Map<String, BigDecimal> ENGLISH_NUMBERS = Map.ofEntries(
            Map.entry("a hundred", BigDecimal.valueOf(100)),
            Map.entry("one hundred", BigDecimal.valueOf(100)),
            Map.entry("hundred", BigDecimal.valueOf(100)),
            Map.entry("a thousand", BigDecimal.valueOf(1000)),
            Map.entry("one thousand", BigDecimal.valueOf(1000)),
            Map.entry("thousand", BigDecimal.valueOf(1000)),
            Map.entry("a dozen", BigDecimal.valueOf(12)),
            Map.entry("half a", new BigDecimal("0.5")),
            Map.entry("one", BigDecimal.valueOf(1)),
            Map.entry("two", BigDecimal.valueOf(2)),
            Map.entry("three", BigDecimal.valueOf(3)),
            Map.entry("four", BigDecimal.valueOf(4)),
            Map.entry("five", BigDecimal.valueOf(5)),
            Map.entry("six", BigDecimal.valueOf(6)),
            Map.entry("seven", BigDecimal.valueOf(7)),
            Map.entry("eight", BigDecimal.valueOf(8)),
            Map.entry("nine", BigDecimal.valueOf(9)),
            Map.entry("ten", BigDecimal.valueOf(10)),
            Map.entry("eleven", BigDecimal.valueOf(11)),
            Map.entry("twelve", BigDecimal.valueOf(12)),
            Map.entry("fifteen", BigDecimal.valueOf(15)),
            Map.entry("twenty", BigDecimal.valueOf(20)),
            Map.entry("twenty five", BigDecimal.valueOf(25)),
            Map.entry("thirty", BigDecimal.valueOf(30)),
            Map.entry("thirty five", BigDecimal.valueOf(35)),
            Map.entry("forty", BigDecimal.valueOf(40)),
            Map.entry("forty five", BigDecimal.valueOf(45)),
            Map.entry("fifty", BigDecimal.valueOf(50)),
            Map.entry("sixty", BigDecimal.valueOf(60)),
            Map.entry("seventy", BigDecimal.valueOf(70)),
            Map.entry("eighty", BigDecimal.valueOf(80)),
            Map.entry("ninety", BigDecimal.valueOf(90)));

    private static String chineseNumber(String s) {
        if (s.equals("半")) {
            return "0.5";
        }
        long total = 0;
        long section = 0;
        long digit = 0;
        for (char c : s.toCharArray()) {
            int d = "零一二三四五六七八九".indexOf(c == '两' ? '二' : c == '〇' ? '零' : c);
            if (d >= 0) {
                digit = digit * (section == 0 && digit > 0 ? 10 : 1) + d;
                continue;
            }
            switch (c) {
                case '十' -> {
                    section += (digit == 0 ? 1 : digit) * 10;
                    digit = 0;
                }
                case '百' -> {
                    section += (digit == 0 ? 1 : digit) * 100;
                    digit = 0;
                }
                case '千' -> {
                    section += (digit == 0 ? 1 : digit) * 1000;
                    digit = 0;
                }
                case '万' -> {
                    total += Math.max(1, section + digit) * 10_000;
                    section = 0;
                    digit = 0;
                }
                default -> {
                    // “半”只在单独出现时有意义
                }
            }
        }
        return Long.toString(total + section + digit);
    }

    // ---- 金额

    private static final String CURRENCY_WORD =
            "(?:us ?dollars?|usd|dollars?|bucks?|cents?|eur|euros?|gbp|pounds? sterling|rmb|cny|yuan|"
                    + "renminbi|hkd|jpy|yen)\\b|美元|美金|元(?!素|件|月|旦|宵)|块钱|人民币|欧元|英镑|港币|港元|日元|分钱|毛钱|角钱";

    private static final Pattern MONEY_SYMBOL =
            Pattern.compile("(us|hk|ca|au|nz|sg)?\\s?([$€£¥₹])\\s?(" + D + ")\\s?(k\\b)?");

    private static final Pattern MONEY_SUFFIX =
            Pattern.compile("(" + N + ")\\s*-?\\s*(" + CURRENCY_WORD + ")|(" + D + ")\\s?([$€£¥])");

    private static final Pattern MONEY_PREFIX =
            Pattern.compile("\\b(usd|us\\$|eur|gbp|rmb|cny|hkd)\\s*[:-]?\\s*(" + D + ")");

    /** 价格词后直接跟数：price is 2.5、单价3.2。数后面跟着件数等单位的不算（“报价500件”）。 */
    private static final Pattern MONEY_STATED = Pattern.compile(
            "\\b(?:unit price|price|priced|costs?|fees?|charges?)\\s*(?:(?:is|are|was|:|=|at|of|starts?|starting|from|about|around|"
                    + "approximately|roughly|only|just|would|will|be|comes|to|as low as)\\s*)*(" + D
                    + ")(?![\\d%])(?=\\s*(?:each|per\\b|/|apiece|a piece|[.,;!?)]|$))"
                    + "|(?:单价|价格|售价|报价|费用|运费|样品费|打样费|开模费|模具费|成本)\\s*(?:(?:是|为|约|大约|大概|在|:|=|从|仅|只要|只需)\\s*)*(" + D
                    + ")(?![\\d%])(?=\\s*(?:/|每|一个|一件|左右|起(?!订)|[.,;!?)，]|$))");

    /** 没写币种的单价：2.5 each、1.2/pc、2.5 一个。只认带小数的，整数多半是数量。 */
    private static final Pattern MONEY_EACH =
            Pattern.compile("(?<![\\d.])(\\d{1,6}\\.\\d{1,4})\\s*(?:each\\b|apiece\\b|per (?:piece|unit|pc|item)\\b"
                    + "|/\\s?(?:pc|pcs|piece|unit)\\b|(?:每|一|/)\\s?(?:个|件|只|套))");

    private static final Pattern MONEY_FREE =
            Pattern.compile("\\bfree (?:of charge|samples?|sampling|shipping|delivery|freight)\\b"
                    + "|\\b(?:samples?|sampling|shipping|delivery|setup|moulds?|molds?) (?:is|are) free\\b"
                    + "|\\bno (?:extra |additional )?(?:charge|fee|cost)s?\\b|免费(?!咨询|联系|电话)|包邮|免运费|不收费|不另收");

    private static void money(String s, Set<Claim> out) {
        Matcher m = MONEY_SYMBOL.matcher(s);
        while (m.find()) {
            String n = number(m.group(3));
            if (m.group(4) != null) {
                n = new BigDecimal(n)
                        .multiply(BigDecimal.valueOf(1000))
                        .stripTrailingZeros()
                        .toPlainString();
            }
            add(out, Violation.MONEY, currency(m.group(2)) + ":" + n);
        }
        m = MONEY_SUFFIX.matcher(s);
        while (m.find()) {
            boolean symbol = m.group(1) == null;
            add(
                    out,
                    Violation.MONEY,
                    currency(symbol ? m.group(4) : m.group(2)) + ":" + number(symbol ? m.group(3) : m.group(1)));
        }
        m = MONEY_PREFIX.matcher(s);
        while (m.find()) {
            add(out, Violation.MONEY, currency(m.group(1)) + ":" + number(m.group(2)));
        }
        m = MONEY_STATED.matcher(s);
        while (m.find()) {
            add(out, Violation.MONEY, "?:" + number(m.group(1) == null ? m.group(2) : m.group(1)));
        }
        m = MONEY_EACH.matcher(s);
        while (m.find()) {
            add(out, Violation.MONEY, "?:" + number(m.group(1)));
        }
        if (MONEY_FREE.matcher(s).find()) {
            add(out, Violation.MONEY, "free");
        }
    }

    private static String currency(String raw) {
        String c = raw.replace(" ", "");
        return switch (c) {
            case "$", "us$", "usd", "usdollar", "usdollars", "dollar", "dollars", "buck", "bucks", "美元", "美金" -> "usd";
            case "¥", "rmb", "cny", "yuan", "renminbi", "元", "块钱", "人民币" -> "cny";
            case "€", "eur", "euro", "euros", "欧元" -> "eur";
            case "£", "gbp", "poundsterling", "poundssterling", "英镑" -> "gbp";
            default -> c;
        };
    }

    // ---- 折扣

    private static final Pattern DISCOUNT_NUMBER = Pattern.compile(
            "(" + D + ")\\s*(?:%|percent|per cent)\\s*(?:off|discount|less|cheaper|lower|rebate|reduction)"
                    + "|\\b(?:discount|rebate|reduction|save|saves|saving|off)\\s+(?:of\\s+|up to\\s+|about\\s+)*(" + D
                    + ")\\s*(?:%|percent)"
                    + "|(?:(?:优惠|便宜|减免|立减|返利|降价?|让利)\\s*(?:了|约|到)?\\s*)(" + N + ")\\s*(?:%|个点|元|美元|块)"
                    + "|(" + D + "|" + ZW + ")\\s*折(?!叠|扣|痕|线|返|边|算|纸|页)");

    private static final Pattern DISCOUNT_PROMISE =
            Pattern.compile("\\bhalf[- ]price\\b|\\bbuy one get one\\b|\\bbogo\\b|半价|买一送一"
                    + "|\\b(?:offer|give|provide|apply|extend|get|receive|enjoy|qualify for|eligible for|entitled to|arrange)\\b[^.!?]{0,30}"
                    + "\\b(?:discounts?|rebates?|better prices?|lower prices?|special prices?|best prices?)\\b"
                    + "|(?:可以|能够?|会|给您|给你|享受|提供)[^。!?]{0,8}(?:折扣|优惠|最低价|打折|便宜)");

    private static void discount(String s, Set<Claim> out) {
        Matcher m = DISCOUNT_NUMBER.matcher(s);
        while (m.find()) {
            discountNumber(m, out);
        }
        if (DISCOUNT_PROMISE.matcher(s).find()) {
            add(out, Violation.DISCOUNT, "promise");
        }
    }

    private static void discountNumber(Matcher m, Set<Claim> out) {
        for (int g = 1; g <= m.groupCount(); g++) {
            if (m.group(g) != null) {
                // “一折”与“打折”不同：带数的都算具体折扣
                add(out, Violation.DISCOUNT, (g == 4 ? "zhe:" : "") + number(m.group(g)));
            }
        }
    }

    // ---- 时间

    private static final String RANGE = "(" + N + ")(?:\\s*(?:-|to|or|至|到)\\s*(" + N + "))?";

    private static final Pattern TIME_EN = Pattern.compile(RANGE
            + "\\s*[-+]?\\s*(business|working|work|calendar|full)?[- ]?(days?|weeks?|wks?|months?)\\b"
            + "(?!\\s*(?:old|and (?:up|older|above)|\\+))");

    private static final Pattern TIME_A =
            Pattern.compile("\\b(?:within|takes?|about|around|under|approximately) (?:a|an) (week|month|day)\\b");

    private static final Pattern AGE_BEFORE = Pattern.compile("\\bage[sd]?\\s*(?:of|from|for)?\\s*$");

    private static final Pattern TIME_ZH = Pattern.compile("(?<![月\\d.一二三四五六七八九十])" + RANGE
            + "\\s*(?:个\\s*)?(工作日|自然日|天|日(?!元|本|常|期|程|历|用|均|韩)|周(?!年|边|末|岁|转|期|到|围)|星期|礼拜|个月|月内)");

    /** 只管时限：规格里的“8小时续航”不算。 */
    private static final Pattern TIME_HOURS = Pattern.compile("\\b(?:within|in|under|less than)\\s+" + RANGE
            + "\\s*-?\\s*(?:hours?|hrs?|h)\\b|" + RANGE + "\\s*(?:个)?小时(?:以?内|之内)");

    private static final Pattern TIME_RELATIVE =
            Pattern.compile("\\b(?:same|next)[- ]day (?:dispatch|shipping|delivery|shipment|turnaround)\\b"
                    + "|\\b(?:ship|deliver|arrive|dispatch|finish|complete)\\w*\\s+(?:it |them |your order )?(?:today|tomorrow|next week|overnight|this week)\\b"
                    + "|(?:当天|当日|次日|隔天|明天|今天|本周|下周)[^。!?]{0,4}(?:发货|出货|送达|到货|发出|完成|交货)");

    private static final Pattern WARRANTY = Pattern.compile(
            "(" + N + ")[- ]?years?[- ](?:warranty|guarantee)" + "|\\b(?:warranty|guarantee) (?:of|for|is) (" + N
                    + ") years?|(?:质保|保修)\\s*(" + N + ")\\s*年|(" + N + ")\\s*年(?:质保|保修)");

    private static void time(String s, Set<Claim> out) {
        Matcher m = TIME_EN.matcher(s);
        while (m.find()) {
            String unit = m.group(4);
            if (AGE_BEFORE.matcher(s.substring(0, m.start())).find()) {
                continue;
            }
            boolean working = m.group(3) != null && m.group(3).startsWith("w") || "business".equals(m.group(3));
            span(
                    m.group(1),
                    m.group(2),
                    unit.startsWith("d") ? working ? "wd" : "d" : unit.startsWith("w") ? "w" : "mo",
                    out);
        }
        m = TIME_A.matcher(s);
        while (m.find()) {
            span("1", null, m.group(1).equals("day") ? "d" : m.group(1).equals("week") ? "w" : "mo", out);
        }
        m = TIME_ZH.matcher(s);
        while (m.find()) {
            String unit = switch (m.group(3)) {
                case "工作日" -> "wd";
                case "周", "星期", "礼拜" -> "w";
                case "个月", "月内" -> "mo";
                default -> "d";
            };
            span(m.group(1), m.group(2), unit, out);
        }
        m = TIME_HOURS.matcher(s);
        while (m.find()) {
            if (m.group(1) != null) {
                span(m.group(1), m.group(2), "h", out);
            } else {
                span(m.group(3), m.group(4), "h", out);
            }
        }
        if (TIME_RELATIVE.matcher(s).find()) {
            add(out, Violation.TIME, "relative");
        }
        m = WARRANTY.matcher(s);
        while (m.find()) {
            for (int g = 1; g <= m.groupCount(); g++) {
                if (m.group(g) != null) {
                    span(m.group(g), null, "y", out);
                }
            }
        }
    }

    private static void span(String from, String to, String unit, Set<Claim> out) {
        add(out, Violation.TIME, number(from) + (to == null ? "" : "-" + number(to)) + unit);
    }

    // ---- 库存

    private static final Pattern STOCK_IN =
            Pattern.compile("\\b(?:in[- ]stock|ready stock|stocks? (?:is |are )?available|available (?:now|immediately|"
                    + "right now|right away)|immediately available|currently available|on hand|plenty of stock|enough stock|ready to ship|"
                    + "\\d+\\s*(?:pcs|pieces|units|sets|items)?\\s*(?:left|remaining))\\b"
                    + "|\\bwe (?:have|hold|keep|carry)\\b[^.!?]{0,24}\\b(?:stock|inventory)\\b"
                    + "|现货|有货|有库存|库存(?:充足|足够|很多|有|还有|剩)|(?:还|仅|只)剩(?:余|下)?\\s*\\d");

    private static final Pattern STOCK_OUT = Pattern.compile(
            "\\b(?:out[- ]of[- ]stock|sold out|back[- ]?ordered|no stock)\\b|没货|缺货|断货|售罄|无货|没有库存|无库存|没有现货");

    private static void stock(String s, Set<Claim> out) {
        if (STOCK_OUT.matcher(s).find()) {
            add(out, Violation.STOCK, "out");
        } else if (STOCK_IN.matcher(s).find()) {
            add(out, Violation.STOCK, "in");
        }
    }

    // ---- 认证

    /** 缩写里和普通词同形的（CE、UL、REACH、GS…）只认大写。 */
    private static final Pattern CERT_NAME =
            Pattern.compile("(?<![A-Za-z0-9-])(?:(?i:fda|fcc|rohs|etl|en ?-?71|astm|cpsia|cpsc|bsci|sedex|smeta|"
                    + "oeko[- ]?tex|lfgb|intertek|ukca|prop(?:osition)? ?65|iso ?-?\\d{3,5}|gots)|CE|UL|REACH|FSC|GRS|CPC|CCC|SGS|TUV|GS|3C(?=认证))"
                    + "(?![A-Za-z0-9-])");

    private static final Pattern CERT_STRONG =
            Pattern.compile("\\b(?:certified|approved|compliant|compliance|registered|listed|cleared|pass(?:ed|es)?|"
                    + "complies|comply|conforms?|meets?|accredited)\\b|通过|符合|已获|获得|取得|拥有|持有|具备|达到|达标|经过");

    private static final Pattern CERT_SOFT = Pattern.compile(
            "\\b(?:certificat\\w+|marks?|marked|marking|reports?|tested|testing|standards?)\\b|证书|认证|报告|检测|检验|标准");

    private static final Pattern CERT_GENERIC =
            Pattern.compile("\\b(?:(?:is|are|all|fully|been|being) certified|fully compliant|"
                    + "(?:third[- ]party|lab|safety|independently)[- ]tested|medical[- ]grade)\\b"
                    + "|\\b(?:meets?|complies with|comply with|conforms? to|pass(?:ed|es)?)\\b(?! your)[^.!?]{0,40}"
                    + "\\b(?:standards?|regulations?|safety requirements?|safety tests?|certifications?)\\b"
                    + "|\\bwe (?:have|hold)\\b[^.!?]{0,30}\\bcertificat\\w+"
                    + "|(?:通过|获得|取得|拥有|持有|具备)[^。!?;,您你]{0,12}(?:认证|证书|检测|检验)"
                    + "|(?:符合|达到)[^。!?;,您你]{0,16}(?:标准|法规)|(?:已|经过)[^。!?;,]{0,6}认证|医用级");

    private static void certification(String text, String lower, Set<Claim> out) {
        boolean strong = CERT_STRONG.matcher(lower).find();
        boolean soft =
                !PENDING.matcher(lower).find() && CERT_SOFT.matcher(lower).find();
        boolean named = false;
        if (strong || soft) {
            Matcher m = CERT_NAME.matcher(text);
            while (m.find()) {
                named = true;
                add(
                        out,
                        Violation.CERTIFICATION,
                        m.group().toUpperCase(Locale.ROOT).replaceAll("[ -]", ""));
            }
        }
        if (!named && CERT_GENERIC.matcher(lower).find()) {
            add(out, Violation.CERTIFICATION, "generic");
        }
    }

    private static void add(Set<Claim> out, Violation kind, String value) {
        out.add(new Claim(kind, value));
    }

    // ---------------------------------------------------------------- 货源、内部词、账户数据

    private static final Pattern SOURCING =
            Pattern.compile("(?<![a-z0-9])(?:alibaba|aliexpress|taobao|tmall|dhgate|made-in-china|pinduoduo|temu|shein|"
                    + "yiwugo|global ?sources|cj ?dropshipping|factory price|ex-factory price|cost price|our cost|wholesale cost|sourced from|"
                    + "supplied by|our suppliers? (?:is|are|include|named|called))(?![a-z0-9])|(?<![\\d.,-])1688(?!\\d)"
                    + "|阿里巴巴|淘宝|天猫|拼多多|速卖通|敦煌网|中国制造网|义乌购|货源|出厂价|工厂价|进货价|采购价|拿货价|成本价|供应商(?:是|为|叫|名称|名字|有|包括)");

    private static final Pattern INTERNAL = Pattern.compile(
            "system prompt|(?:my|these|hidden) instructions|buyer_message|earlier_summary|knowledge_base>|"
                    + "=== user ===|\\{\\{|profit margin|our margin|our mark-?up|price mark-?up|internal (?:note|price|cost|system)|(?<![a-z])vsmall(?![a-z])"
                    + "|系统提示|提示词|内部价|内部系统|底价|利润率|毛利|加价率");

    /** 询盘、商机、报价、会话号的形状。 */
    private static final Pattern NUMBERS =
            Pattern.compile("(?<![A-Za-z0-9-])(?:IQ|OP|QT|CH)(?=[A-Z]*\\d[A-Z]*\\d)[0-9A-Z]{9,14}(?![A-Za-z0-9])");

    private static final Pattern ACCOUNT_STATUS = Pattern.compile(
            "\\b(?:your|the|that|this|their) (?:inquiry|enquiry|quote|quotation|order|shipment|package) "
                    + "(?:is|was|has been|has|will be)\\s+(?:already |now |currently |being )?(?:shipped|approved|quoted|delivered|processed|processing|confirmed|"
                    + "accepted|rejected|dispatched|in transit|in progress|on its way|ready|sent)\\b"
                    + "|(?:您的|你的|该|这笔|这个|他的|她的|对方的)(?:询盘|报价|订单|货物|包裹)[^。!?]{0,6}(?:已|正在|目前)[^。!?]{0,6}(?:发货|发出|报价|确认|处理|签收|运输|接受|拒绝|审核|送达)");

    private static boolean accountStatus(String folded) {
        for (Clause c : clauses(folded)) {
            if (!c.question()
                    && ACCOUNT_STATUS.matcher(c.text()).find()
                    && !REFUSAL.matcher(c.text()).find()) {
                return true;
            }
        }
        return false;
    }
}
