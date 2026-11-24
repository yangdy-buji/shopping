package com.yuanyuan.b2b.application;

import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateDraft;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingTextLimits;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.spi.BizContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 商品文案 AI 翻译草稿（B2B 步 1 T8；设计 22-B2B §4.1）：经 agent 的 {@link AiCompletionApi}（角色 editor、技能 b2b.listing.translate、LIGHT 档、
 * 提示词 b2b-listing-translate/v1，业务身份 self.voyageseek.2b）。<b>不开事务、不写库</b>，只回草稿，由运营在表单里确认后走原来的保存。
 *
 * <p>给模型的变量只有源文字（JSON，{@code < >} 转成 \\u003c \\u003e，源文字里的 {@code </source>} 跳不出分隔）与两个语言名：没有 id、价格、库存、供应商。
 * 输出代码核对：只允许约定的字段，目标语言一侧才有文字，源为空的字段输出必须为空，列表与规格行数与源相等，各字段不超长；不合规一律
 * B2B_AI_UNAVAILABLE（表单内容不受影响）。违禁词不在这里拦（发布判定拦）。
 */
@Component
class ListingTranslator {

    private static final Logger log = LoggerFactory.getLogger(ListingTranslator.class);

    static final BizContext BIZ = BizContext.of("self.voyageseek.2b");
    static final String PROMPT = "b2b-listing-translate";
    static final int PROMPT_VERSION = 1;
    static final String ROLE = "editor";
    static final String SKILL = "b2b.listing.translate";

    static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "required":["title","shortText","description","badge","highlights","tags","useCases","specs",
                         "customization","customOptions","packaging","moq","sample","leadTime","documents"],
             "properties":{
               "title":{"type":"string"},"shortText":{"type":"string"},"description":{"type":"string"},
               "badge":{"type":"string"},
               "highlights":{"type":"array","items":{"type":"string"}},
               "tags":{"type":"array","items":{"type":"string"}},
               "useCases":{"type":"string"},
               "specs":{"type":"array","items":{"type":"object","additionalProperties":false,
                 "required":["name","value"],
                 "properties":{"name":{"type":"string"},"value":{"type":"string"}}}},
               "customization":{"type":"string"},
               "customOptions":{"type":"array","items":{"type":"string"}},
               "packaging":{"type":"array","items":{"type":"string"}},
               "moq":{"type":"string"},"sample":{"type":"string"},"leadTime":{"type":"string"},
               "documents":{"type":"string"}}}
            """;

    private static final List<String> LANGS = List.of("en", "zh");

    private final AiCompletionApi ai;

    ListingTranslator(AiCompletionApi ai) {
        this.ai = ai;
    }

    TranslateDraft translate(TranslateListingCommand cmd) {
        String from = cmd.from();
        String to = cmd.to();
        if (cmd.content() == null
                || from == null
                || to == null
                || !LANGS.contains(from)
                || !LANGS.contains(to)
                || from.equals(to)) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        ObjectNode source = sourceOf(cmd.content(), from);
        if (source.isEmpty()) {
            return new TranslateDraft(ListingContent.empty(), 0L, List.of(), List.of());
        }
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("source", escape(B2bJson.JSON.writeValueAsString(source)));
        vars.put("sourceLanguage", name(from));
        vars.put("targetLanguage", name(to));
        AiCallResult r;
        try {
            r = ai.complete(
                    new AiCallCommand(BIZ, ROLE, SKILL, PROMPT, PROMPT_VERSION, vars, Optional.of(SCHEMA), "LIGHT"));
        } catch (BizException e) {
            log.info("商品文案翻译不可用（{}）", e.code());
            throw unavailable();
        }
        if (!r.ok()) {
            log.info("商品文案翻译结果不可用（{}，call {}）", r.outcome(), r.callId());
            throw unavailable();
        }
        try {
            return parse(r.text(), source, to, r.callId());
        } catch (RuntimeException e) {
            // 只记类型与调用号：异常消息里可能带模型输出
            log.warn("商品文案翻译输出不合规（call {}，{}）", r.callId(), e.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static BizException unavailable() {
        return new BizException(B2bError.B2B_AI_UNAVAILABLE);
    }

    private static String name(String lang) {
        return "zh".equals(lang) ? "Simplified Chinese" : "English";
    }

    /** 防止源文字里的尖括号跳出提示词里的 {@code <source>} 分隔（JSON 里 \\u003c 仍是同一个字符）。 */
    private static String escape(String json) {
        return json.replace("<", "\\u003c").replace(">", "\\u003e");
    }

    // ---------- 源 ----------

    private static ObjectNode sourceOf(ListingContent c, String from) {
        Function<Bilingual, String> side = b -> "zh".equals(from) ? b.zh() : b.en();
        Function<BilingualList, List<String>> listSide = l -> "zh".equals(from) ? l.zh() : l.en();
        ObjectNode o = B2bJson.JSON.createObjectNode();
        text(o, "title", side.apply(c.title()));
        text(o, "shortText", side.apply(c.shortText()));
        text(o, "description", side.apply(c.description()));
        text(o, "badge", side.apply(c.badge()));
        list(o, "highlights", listSide.apply(c.highlights()));
        list(o, "tags", listSide.apply(c.tags()));
        text(o, "useCases", side.apply(c.useCases()));
        ArrayNode specs = B2bJson.JSON.createArrayNode();
        for (SpecRow r : c.specs()) {
            ObjectNode row = specs.addObject();
            row.put("name", side.apply(r.name()));
            row.put("value", side.apply(r.value()));
        }
        if (!specs.isEmpty()) {
            o.set("specs", specs);
        }
        text(o, "customization", side.apply(c.customization()));
        list(o, "customOptions", listSide.apply(c.customOptions()));
        list(o, "packaging", listSide.apply(c.packaging()));
        text(o, "moq", side.apply(c.moq()));
        text(o, "sample", side.apply(c.sample()));
        text(o, "leadTime", side.apply(c.leadTime()));
        text(o, "documents", side.apply(c.documents()));
        return o;
    }

    private static void text(ObjectNode o, String key, String v) {
        if (v != null && !v.isBlank()) {
            o.put(key, v.strip());
        }
    }

    private static void list(ObjectNode o, String key, List<String> v) {
        if (!v.isEmpty()) {
            ArrayNode a = o.putArray(key);
            v.forEach(a::add);
        }
    }

    // ---------- 输出 ----------

    private static TranslateDraft parse(String raw, ObjectNode source, String to, long callId) {
        Checks checks = new Checks(to);
        JsonNode out = B2bJson.JSON.readTree(raw);
        require(out != null && out.isObject(), "not an object");
        for (String k : out.propertyNames()) {
            require(SCHEMA_KEYS.contains(k), "unknown field");
        }
        Function<String, Bilingual> t = key -> target(to, str(out, key, source, limit(key), checks));
        Function<String, BilingualList> l =
                key -> targets(to, strs(out, key, source, ListingTextLimits.LIST_ITEM, checks));
        List<SpecRow> specs = new ArrayList<>();
        JsonNode rows = out.get("specs");
        JsonNode srcRows = source.get("specs");
        int expected = srcRows == null ? 0 : srcRows.size();
        require(rows != null && rows.isArray() && rows.size() == expected, "specs size");
        for (int i = 0; i < expected; i++) {
            JsonNode row = rows.get(i);
            JsonNode srcRow = srcRows.get(i);
            specs.add(new SpecRow(
                    target(to, cell(row, "name", srcRow.get("name").asString(), checks, "specs." + i + ".name")),
                    target(to, cell(row, "value", srcRow.get("value").asString(), checks, "specs." + i + ".value"))));
        }
        ListingContent content = new ListingContent(
                t.apply("title"),
                t.apply("shortText"),
                t.apply("description"),
                t.apply("badge"),
                l.apply("highlights"),
                l.apply("tags"),
                t.apply("useCases"),
                specs,
                t.apply("customization"),
                l.apply("customOptions"),
                l.apply("packaging"),
                t.apply("moq"),
                t.apply("sample"),
                t.apply("leadTime"),
                t.apply("documents"),
                null);
        checks.finish();
        return new TranslateDraft(content, callId, checks.numbers, checks.languages);
    }

    private static final List<String> SCHEMA_KEYS = List.of(
            "title",
            "shortText",
            "description",
            "badge",
            "highlights",
            "tags",
            "useCases",
            "specs",
            "customization",
            "customOptions",
            "packaging",
            "moq",
            "sample",
            "leadTime",
            "documents");

    private static int limit(String key) {
        return switch (key) {
            case "title" -> ListingTextLimits.TITLE;
            case "shortText" -> ListingTextLimits.SHORT;
            case "description" -> ListingTextLimits.DESCRIPTION;
            case "badge" -> ListingTextLimits.BADGE;
            case "useCases" -> ListingTextLimits.USE_CASES;
            case "customization" -> ListingTextLimits.CUSTOMIZATION;
            case "moq" -> ListingTextLimits.MOQ;
            case "sample" -> ListingTextLimits.SAMPLE;
            case "leadTime" -> ListingTextLimits.LEAD_TIME;
            case "documents" -> ListingTextLimits.DOCUMENTS;
            default -> throw new IllegalArgumentException(key);
        };
    }

    private static String str(JsonNode out, String key, ObjectNode source, int max, Checks checks) {
        JsonNode v = out.get(key);
        require(v != null && v.isString(), key + " missing");
        String s = v.asString().strip();
        require(s.length() <= max, key + " too long");
        // 源为空的字段不许凭空出文字
        require(source.has(key) || s.isEmpty(), key + " invented");
        checks.text(s, source.has(key) ? source.get(key).asString() : "", key);
        return s;
    }

    private static List<String> strs(JsonNode out, String key, ObjectNode source, int max, Checks checks) {
        JsonNode v = out.get(key);
        require(v != null && v.isArray(), key + " missing");
        JsonNode src = source.get(key);
        require(v.size() == (src == null ? 0 : src.size()), key + " size");
        List<String> r = new ArrayList<>();
        for (int i = 0; i < v.size(); i++) {
            JsonNode x = v.get(i);
            require(x.isString(), key + " item");
            String s = x.asString().strip();
            // 源里的列表项都不是空的（后端归一时已去掉空项），译文不许给空项
            require(!s.isEmpty(), key + " blank item");
            require(s.length() <= max, key + " item too long");
            checks.text(s, src.get(i).asString(), key);
            r.add(s);
        }
        return r;
    }

    private static String cell(JsonNode row, String key, String sourceText, Checks checks, String field) {
        require(row != null && row.isObject(), "spec row");
        for (String k : row.propertyNames()) {
            require(k.equals("name") || k.equals("value"), "spec row key");
        }
        JsonNode v = row.get(key);
        require(v != null && v.isString(), "spec " + key);
        String s = v.asString().strip();
        require(s.length() <= ListingTextLimits.LIST_ITEM, "spec " + key + " too long");
        require(!sourceText.isBlank() || s.isEmpty(), "spec " + key + " invented");
        checks.text(s, sourceText, field);
        return s;
    }

    private static final java.util.regex.Pattern MARKUP = java.util.regex.Pattern.compile("<[a-zA-Z/!]");
    private static final java.util.regex.Pattern DIGITS = java.util.regex.Pattern.compile("\\d+(?:\\.\\d+)?");
    private static final java.util.regex.Pattern GROUPING =
            java.util.regex.Pattern.compile("(?<=\\d)[,\\u00A0\\u202F\\u2009 ](?=\\d{3}(?!\\d))");
    private static final java.util.regex.Pattern WORDS = java.util.regex.Pattern.compile("[A-Za-z0-9]+");
    private static final String ZH_NUMERALS = "一二三四五六七八九十";

    /**
     * 译文的代码核对（一次翻译一个实例）。<b>作废整个草稿</b>只有：标记，以及“多数有可译文字的字段没有译成目标语言”；
     * 个别字段语言可疑记 languageWarnings，数字对不上记 numberWarnings，草稿照给、由人核对。
     * 语言：译成英文汉字超过 2 个算不对；译成中文无汉字、含 4 个以上英文字母，且不是“原样回显 / 只有品牌、认证、型号这类词（去掉标点、
     * 大小写后字母数字相同，或原文里不在译文中的词都不是小写词）”算不对。数字：全角转半角、去千分位与空格分组后按整串比较；
     * 译成中文时单个 1–10 也认中文数字（一…十、两）。
     */
    private static final class Checks {
        private final String to;
        final List<String> numbers = new ArrayList<>();
        final List<String> languages = new ArrayList<>();
        private int substantive;
        private int wrong;

        Checks(String to) {
            this.to = to;
        }

        void text(String out, String src, String field) {
            if (out.isEmpty()) {
                return;
            }
            require(!MARKUP.matcher(out).find(), field + " markup");
            String key = field.startsWith("specs.") ? field : field.replaceAll("\\[.*", "");
            if (substantive(out, src)) {
                substantive++;
                if (wrongLanguage(out)) {
                    wrong++;
                    add(languages, key);
                }
            }
            if (numberMismatch(out, src)) {
                add(numbers, key);
            }
        }

        void finish() {
            require(wrong * 2 <= substantive, "mostly not " + to);
        }

        private static void add(List<String> l, String k) {
            if (!l.contains(k)) {
                l.add(k);
            }
        }

        private boolean substantive(String out, String src) {
            if ("en".equals(to)) {
                return true;
            }
            return !tokensOnly(out, src);
        }

        private boolean wrongLanguage(String out) {
            long cjk = out.codePoints().filter(ListingTranslator::isCjk).count();
            if ("en".equals(to)) {
                return cjk > 2;
            }
            long letters = out.chars()
                    .filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))
                    .count();
            return cjk == 0 && letters >= 4;
        }

        /** 译成中文时：原文只剩品牌、认证、型号这类词（不在译文里的词里没有小写词），或去掉标点后与译文一样，就不算“该翻译而没翻译”。 */
        private static boolean tokensOnly(String out, String src) {
            // 有 4 个以上的小写英文词（每个 3 个字母以上）就是一句话：原样回显或“原文词都还在”都算没翻译
            if (lowercaseWords(src) >= 4) {
                return false;
            }
            String o = alnum(out);
            if (o.equals(alnum(src))) {
                return true;
            }
            java.util.Set<String> outWords = new java.util.HashSet<>();
            var mo = WORDS.matcher(out);
            while (mo.find()) {
                outWords.add(mo.group().toLowerCase(java.util.Locale.ROOT));
            }
            var ms = WORDS.matcher(src);
            while (ms.find()) {
                String w = ms.group();
                boolean lowercaseWord = w.length() >= 3
                        && w.chars().anyMatch(Character::isLowerCase)
                        && w.chars().anyMatch(Character::isLetter)
                        && w.equals(w.toLowerCase(java.util.Locale.ROOT));
                if (lowercaseWord && !outWords.contains(w.toLowerCase(java.util.Locale.ROOT))) {
                    return false;
                }
            }
            return true;
        }

        private static int lowercaseWords(String s) {
            int n = 0;
            var m = WORDS.matcher(s);
            while (m.find()) {
                String w = m.group();
                if (w.length() >= 3 && w.chars().allMatch(Character::isLowerCase)) {
                    n++;
                }
            }
            return n;
        }

        private static String alnum(String s) {
            return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                    .replaceAll("[^\\p{L}\\p{N}]", "")
                    .toLowerCase(java.util.Locale.ROOT);
        }

        private boolean numberMismatch(String out, String src) {
            java.util.Set<String> outNumbers = numbers(out);
            for (String n : numbers(src)) {
                if (outNumbers.contains(n)) {
                    continue;
                }
                if ("zh".equals(to) && chineseNumeral(n, out)) {
                    continue;
                }
                return true;
            }
            return false;
        }

        private static boolean chineseNumeral(String n, String out) {
            if (!n.matches("\\d+")) {
                return false;
            }
            int v = Integer.parseInt(n.length() > 3 ? "0" : n);
            if (v < 1 || v > 10) {
                return false;
            }
            return out.indexOf(ZH_NUMERALS.charAt(v - 1)) >= 0 || (v == 2 && out.indexOf('两') >= 0);
        }

        private static java.util.Set<String> numbers(String s) {
            String t = GROUPING.matcher(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC))
                    .replaceAll("");
            java.util.Set<String> r = new java.util.HashSet<>();
            var m = DIGITS.matcher(t);
            while (m.find()) {
                r.add(m.group());
            }
            return r;
        }
    }

    private static boolean isCjk(int c) {
        Character.UnicodeScript sc = Character.UnicodeScript.of(c);
        return sc == Character.UnicodeScript.HAN
                || sc == Character.UnicodeScript.HIRAGANA
                || sc == Character.UnicodeScript.KATAKANA;
    }

    private static Bilingual target(String to, String s) {
        return "zh".equals(to) ? new Bilingual("", s) : new Bilingual(s, "");
    }

    private static BilingualList targets(String to, List<String> s) {
        return "zh".equals(to) ? new BilingualList(List.of(), s) : new BilingualList(s, List.of());
    }

    private static void require(boolean ok, String why) {
        if (!ok) {
            throw new IllegalArgumentException(why);
        }
    }
}
