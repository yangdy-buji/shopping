package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.api.ComplianceRulesApi.CategoryWarning;
import com.yuanyuan.product.api.ComplianceRulesApi.RuleSetContent;
import com.yuanyuan.product.api.ComplianceRulesApi.ShipDefault;
import com.yuanyuan.product.api.ComplianceRulesApi.WordRule;
import com.yuanyuan.product.api.ShipRestriction;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 编译后的合规规则（管理后台 #5，变更 iteration-5 #368）：发品校验与巡检共用。纯函数、不可变。
 * 引擎结构不变（逐规则找全部命中；功效宣称 = 固定短语，或同一句里动词 + 疾病词），词表来自规则库已发布版本；
 * 内置种子见 {@link ContentRules#builtinContent()}，迁移把同一份内容写入第 1 版。
 */
public final class RuleBook {

    public static final String PROHIBITED = "PROHIBITED";
    public static final String PRICE = "PRICE";
    public static final String HEALTH_PHRASE = "HEALTH_PHRASE";
    public static final String HEALTH_VERB = "HEALTH_VERB";
    public static final String DISEASE = "DISEASE";

    /**
     * 内容红线（平台 SPI 计划 G1，platform-spi #700）：只给 agent 的内容红线检查器用（引流帖子、上架文案）；发品校验与巡检不读这一类，
     * 现有发品与巡检结果不变。规则号 {@code redline.<类别>.<名>} 的类别决定违规码（见 agent {@code ContentRedLines}）。
     */
    public static final String CONTENT_REDLINE = "CONTENT_REDLINE";

    public static final Set<String> KINDS =
            Set.of(PROHIBITED, PRICE, HEALTH_PHRASE, HEALTH_VERB, DISEASE, CONTENT_REDLINE);
    public static final Set<String> WARNING_FLAGS = Set.of("PROP65", "HAZMAT", "CHILDREN", "BATTERIES");
    private static final int MAX_PATTERN = 4000;

    /** 规则内容不合法（入库前校验）。 */
    public static final class InvalidRules extends RuntimeException {
        private final String variant;
        private final String detail;

        public InvalidRules(String variant, String detail) {
            super(variant + ": " + detail);
            this.variant = variant;
            this.detail = detail;
        }

        public String variant() {
            return variant;
        }

        public String detail() {
            return detail;
        }
    }

    /** 一条命中（巡检用）。 */
    public record RuleHit(String ruleCode, String kind, String matched) {}

    /** 带位置的命中（任意文本扫描，G1）：[start, end) 为在输入文本里的下标。 */
    public record SpanHit(String ruleCode, String kind, String matched, int start, int end) {}

    private record Compiled(WordRule rule, Pattern pattern) {}

    /** 与 {@link #healthClaim} 的分句符一致（. ! ? 换行 ;）。 */
    private static final Pattern SENTENCE = Pattern.compile("[^.!?\\n;]+");

    private static final Pattern ALL_CAPS_WORD = Pattern.compile("\\b[A-Z]{4,}\\b");

    private final List<Compiled> rules;
    private final Set<String> capsAllowed;
    private final List<CategoryWarning> warnings;
    private final List<ShipDefault> shipDefaults;

    private RuleBook(
            List<Compiled> rules,
            Set<String> capsAllowed,
            List<CategoryWarning> warnings,
            List<ShipDefault> shipDefaults) {
        this.rules = rules;
        this.capsAllowed = capsAllowed;
        this.warnings = warnings;
        this.shipDefaults = shipDefaults;
    }

    /** 校验并编译；不合法抛 {@link InvalidRules}。 */
    public static RuleBook of(RuleSetContent c) {
        if (c == null || c.rules() == null || c.rules().isEmpty()) {
            throw new InvalidRules("empty", "");
        }
        List<Compiled> compiled = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (WordRule r : c.rules()) {
            if (r.code() == null || r.code().isBlank() || r.code().length() > 64 || !codes.add(r.code())) {
                throw new InvalidRules("code", String.valueOf(r.code()));
            }
            if (!KINDS.contains(r.kind())) {
                throw new InvalidRules("kind", r.code());
            }
            compiled.add(new Compiled(r, compile(r)));
        }
        for (CategoryWarning w : c.categoryWarnings() == null ? List.<CategoryWarning>of() : c.categoryWarnings()) {
            if (w.flags() == null || w.flags().isEmpty() || !WARNING_FLAGS.containsAll(w.flags())) {
                throw new InvalidRules("warningFlags", String.valueOf(w.categoryId()));
            }
        }
        for (ShipDefault s : c.shipDefaults() == null ? List.<ShipDefault>of() : c.shipDefaults()) {
            if (s.restriction() == null) {
                throw new InvalidRules("shipDefault", String.valueOf(s.categoryId()));
            }
        }
        return new RuleBook(
                List.copyOf(compiled),
                c.capsAllowed() == null ? Set.of() : Set.copyOf(c.capsAllowed()),
                c.categoryWarnings() == null ? List.of() : List.copyOf(c.categoryWarnings()),
                c.shipDefaults() == null ? List.of() : List.copyOf(c.shipDefaults()));
    }

    private static Pattern compile(WordRule r) {
        String text = r.pattern();
        if (text == null || text.isBlank() || text.length() > MAX_PATTERN) {
            throw new InvalidRules("pattern", r.code());
        }
        Pattern p;
        try {
            p = "WORD".equals(r.matchType())
                    ? Pattern.compile("\\b" + Pattern.quote(text) + "\\b", Pattern.CASE_INSENSITIVE)
                    : Pattern.compile(text, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            throw new InvalidRules("pattern", r.code());
        }
        if (p.matcher("").matches()) {
            throw new InvalidRules("patternMatchesEmpty", r.code());
        }
        return p;
    }

    public List<ContentRules.Hit> priceOrPromo(String text) {
        return hits(PRICE, text, IssueCode.CONTENT_PRICE_OR_PROMO);
    }

    public List<ContentRules.Hit> prohibited(String text) {
        return hits(PROHIBITED, text, IssueCode.CONTENT_PROHIBITED_WORD);
    }

    public List<ContentRules.Hit> healthClaim(String text) {
        List<ContentRules.Hit> out = new ArrayList<>(hits(HEALTH_PHRASE, text, IssueCode.CONTENT_HEALTH_CLAIM));
        if (text == null) {
            return out;
        }
        for (String sentence : text.split("[.!?\\n;]")) {
            Optional<String> verb = firstIn(HEALTH_VERB, sentence);
            Optional<String> disease = firstIn(DISEASE, sentence);
            if (verb.isPresent() && disease.isPresent()) {
                out.add(new ContentRules.Hit(IssueCode.CONTENT_HEALTH_CLAIM, verb.get() + " … " + disease.get()));
            }
        }
        return out;
    }

    /** 全大写单词（WARNING）；exempt 中出现的单词（如品牌名 ASUS）不算。大小写敏感，不走不区分大小写的规则。 */
    public List<ContentRules.Hit> allCaps(String text, String exempt) {
        List<ContentRules.Hit> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String brandWords = exempt == null ? "" : " " + exempt.toUpperCase(Locale.ROOT) + " ";
        Matcher m = ALL_CAPS_WORD.matcher(text);
        while (m.find()) {
            String w = m.group();
            if (!capsAllowed.contains(w) && !brandWords.matches("(?s).*\\b" + Pattern.quote(w) + "\\b.*")) {
                out.add(new ContentRules.Hit(IssueCode.CONTENT_PROHIBITED_WORD, w));
            }
        }
        return out;
    }

    /** 巡检：逐规则的全部命中，功效宣称的动词 + 疾病词组合记在动词规则号上。 */
    public List<RuleHit> scan(String text) {
        List<RuleHit> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        for (Compiled c : rules) {
            String kind = c.rule().kind();
            if (HEALTH_VERB.equals(kind) || DISEASE.equals(kind) || CONTENT_REDLINE.equals(kind)) {
                continue;
            }
            Matcher m = c.pattern().matcher(text);
            while (m.find()) {
                out.add(new RuleHit(c.rule().code(), kind, m.group().trim()));
            }
        }
        for (String sentence : text.split("[.!?\\n;]")) {
            Optional<RuleHit> verb = firstHit(HEALTH_VERB, sentence);
            Optional<String> disease = firstIn(DISEASE, sentence);
            if (verb.isPresent() && disease.isPresent()) {
                out.add(new RuleHit(
                        verb.get().ruleCode(), HEALTH_VERB, verb.get().matched() + " … " + disease.get()));
            }
        }
        return out;
    }

    /**
     * 任意文本按指定类别扫描并带位置（agent 内容红线检查，G1）：kinds 里的每条规则的全部命中；kinds 含 HEALTH_VERB 时，
     * 同一句里动词 + 疾病词同时命中才记一条（位置为动词，matched 为「动词 … 疾病词」），单独的 DISEASE 不记。不改变 {@link #scan} 与发品校验。
     */
    public List<SpanHit> scanSpans(String text, Set<String> kinds) {
        List<SpanHit> out = new ArrayList<>();
        if (text == null || text.isEmpty() || kinds == null || kinds.isEmpty()) {
            return out;
        }
        for (Compiled c : rules) {
            String kind = c.rule().kind();
            if (!kinds.contains(kind) || HEALTH_VERB.equals(kind) || DISEASE.equals(kind)) {
                continue;
            }
            Matcher m = c.pattern().matcher(text);
            while (m.find()) {
                if (m.end() > m.start()) {
                    out.add(new SpanHit(c.rule().code(), kind, m.group(), m.start(), m.end()));
                }
            }
        }
        if (kinds.contains(HEALTH_VERB)) {
            Matcher sentences = SENTENCE.matcher(text);
            while (sentences.find()) {
                String sentence = sentences.group();
                Optional<SpanHit> verb = firstSpan(HEALTH_VERB, sentence, sentences.start());
                Optional<String> disease = firstIn(DISEASE, sentence);
                if (verb.isPresent() && disease.isPresent()) {
                    SpanHit v = verb.get();
                    out.add(new SpanHit(
                            v.ruleCode(), HEALTH_VERB, v.matched() + " … " + disease.get(), v.start(), v.end()));
                }
            }
        }
        return out;
    }

    /** 当前规则里有没有这一类（agent 据此决定内容红线用规则库还是内置兜底，G1）。 */
    public boolean defines(String kind) {
        return rules.stream().anyMatch(c -> c.rule().kind().equals(kind));
    }

    private Optional<SpanHit> firstSpan(String kind, String sentence, int offset) {
        for (Compiled c : rules) {
            if (kind.equals(c.rule().kind())) {
                Matcher m = c.pattern().matcher(sentence);
                if (m.find()) {
                    return Optional.of(
                            new SpanHit(c.rule().code(), kind, m.group(), offset + m.start(), offset + m.end()));
                }
            }
        }
        return Optional.empty();
    }

    /** 该类目（path 形如 /1/5/，含子类目）规则库要求的合规标记。 */
    public Set<String> requiredFlags(String categoryPath) {
        Set<String> out = new HashSet<>();
        for (CategoryWarning w : warnings) {
            if (under(categoryPath, w.categoryId())) {
                out.addAll(w.flags());
            }
        }
        return out;
    }

    /** 该类目的配送限制默认值：取路径上最深的一条。 */
    public Optional<ShipRestriction> shipDefault(String categoryPath) {
        ShipRestriction best = null;
        int depth = -1;
        for (ShipDefault s : shipDefaults) {
            int at = categoryPath == null ? -1 : categoryPath.indexOf("/" + s.categoryId() + "/");
            if (at > depth) {
                depth = at;
                best = s.restriction();
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean under(String path, long categoryId) {
        return path != null && path.contains("/" + categoryId + "/");
    }

    private List<ContentRules.Hit> hits(String kind, String text, IssueCode code) {
        List<ContentRules.Hit> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        for (Compiled c : rules) {
            if (kind.equals(c.rule().kind())) {
                Matcher m = c.pattern().matcher(text);
                while (m.find()) {
                    out.add(new ContentRules.Hit(code, m.group().trim()));
                }
            }
        }
        return out;
    }

    private Optional<String> firstIn(String kind, String text) {
        return firstHit(kind, text).map(RuleHit::matched);
    }

    private Optional<RuleHit> firstHit(String kind, String text) {
        for (Compiled c : rules) {
            if (kind.equals(c.rule().kind())) {
                Matcher m = c.pattern().matcher(text);
                if (m.find()) {
                    return Optional.of(new RuleHit(c.rule().code(), kind, m.group()));
                }
            }
        }
        return Optional.empty();
    }
}
