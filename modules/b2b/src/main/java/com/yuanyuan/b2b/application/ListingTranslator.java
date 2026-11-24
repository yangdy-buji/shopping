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
            return new TranslateDraft(ListingContent.empty(), 0L);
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
            return new TranslateDraft(parse(r.text(), source, to), r.callId());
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

    private static ListingContent parse(String raw, ObjectNode source, String to) {
        JsonNode out = B2bJson.JSON.readTree(raw);
        require(out != null && out.isObject(), "not an object");
        for (String k : out.propertyNames()) {
            require(SCHEMA_KEYS.contains(k), "unknown field");
        }
        Function<String, Bilingual> t = key -> target(to, str(out, key, source, limit(key), to));
        Function<String, BilingualList> l = key -> targets(to, strs(out, key, source, ListingTextLimits.LIST_ITEM, to));
        List<SpecRow> specs = new ArrayList<>();
        JsonNode rows = out.get("specs");
        JsonNode srcRows = source.get("specs");
        int expected = srcRows == null ? 0 : srcRows.size();
        require(rows != null && rows.isArray() && rows.size() == expected, "specs size");
        for (int i = 0; i < expected; i++) {
            JsonNode row = rows.get(i);
            JsonNode srcRow = srcRows.get(i);
            specs.add(new SpecRow(
                    target(to, cell(row, "name", srcRow.get("name").asString(), to)),
                    target(to, cell(row, "value", srcRow.get("value").asString(), to))));
        }
        return new ListingContent(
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

    private static String str(JsonNode out, String key, ObjectNode source, int max, String to) {
        JsonNode v = out.get(key);
        require(v != null && v.isString(), key + " missing");
        String s = v.asString().strip();
        require(s.length() <= max, key + " too long");
        // 源为空的字段不许凭空出文字
        require(source.has(key) || s.isEmpty(), key + " invented");
        checkText(s, source.has(key) ? source.get(key).asString() : "", to, key);
        return s;
    }

    private static List<String> strs(JsonNode out, String key, ObjectNode source, int max, String to) {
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
            checkText(s, src.get(i).asString(), to, key);
            r.add(s);
        }
        return r;
    }

    private static String cell(JsonNode row, String key, String sourceText, String to) {
        require(row != null && row.isObject(), "spec row");
        for (String k : row.propertyNames()) {
            require(k.equals("name") || k.equals("value"), "spec row key");
        }
        JsonNode v = row.get(key);
        require(v != null && v.isString(), "spec " + key);
        String s = v.asString().strip();
        require(s.length() <= ListingTextLimits.LIST_ITEM, "spec " + key + " too long");
        require(!sourceText.isBlank() || s.isEmpty(), "spec " + key + " invented");
        checkText(s, sourceText, to, "spec " + key);
        return s;
    }

    private static final java.util.regex.Pattern MARKUP = java.util.regex.Pattern.compile("<[a-zA-Z/!]");
    private static final java.util.regex.Pattern THOUSANDS = java.util.regex.Pattern.compile("(?<=\\d),(?=\\d{3})");
    private static final java.util.regex.Pattern DIGITS = java.util.regex.Pattern.compile("\\d+");

    /**
     * 单段译文的代码核对：不含标记；语言对（译成英文不能夹大段汉字，译成中文不能还是英文短语——品牌、数字、单位这类没有可译文字的、
     * 与原文一样的回显放行）；源里出现的数字串译文里都要有（数字、尺寸、数量不能被改）。
     */
    private static void checkText(String out, String src, String to, String what) {
        if (out.isEmpty()) {
            return;
        }
        require(!MARKUP.matcher(out).find(), what + " markup");
        long cjk = out.codePoints().filter(ListingTranslator::isCjk).count();
        if ("en".equals(to)) {
            require(cjk <= 2, what + " not English");
        } else {
            long letters = out.chars()
                    .filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))
                    .count();
            require(cjk > 0 || letters < 4 || out.equals(src.strip()), what + " not Chinese");
        }
        // 千分位逗号不算（1,000 与 1000 同一个数）；按整串数字比较，100 不能变成 1000
        java.util.Set<String> outNumbers = new java.util.HashSet<>();
        var o = DIGITS.matcher(THOUSANDS.matcher(out).replaceAll(""));
        while (o.find()) {
            outNumbers.add(o.group());
        }
        var m = DIGITS.matcher(THOUSANDS.matcher(src).replaceAll(""));
        while (m.find()) {
            require(outNumbers.contains(m.group()), what + " number changed");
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
