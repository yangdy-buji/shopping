package com.yuanyuan.selection.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceVariantView;
import com.yuanyuan.supply.api.SourceQuoteApi;
import com.yuanyuan.supply.api.SourceQuoteApi.SourceProductDetail;
import com.yuanyuan.supply.api.SourceQuoteApi.SourceVariantDetail;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 一键上架的 listing-md/v1 草稿（平台 SPI 计划 X3；选品页「人工确认与一键上架」第 3 步）：
 *
 * <ul>
 *   <li>{@link #generate}：经供应链只读接口取货源图片、变体选项与重量尺寸，AI（{@code selection-listing-draft/v1}，LIGHT 档）写标题、卖点、描述与类目属性；
 *       AI 不可用时以货源标题为草稿。草稿与货源图片存 {@code sel_ai_run}（purpose {@code selection.listing-draft}，ref = 候选），预览以最近一次为缺省值。
 *   <li>{@link #markdown}：把人确认过的上架内容拼成 listing-md/v1（单变体 = 首选货源变体，卖家 SKU {@code SEL-<决策 id>}，publish: false——
 *       审核通过后由流程在绑定与设价之后显式上架）。人改过的以人为准：流程只用 {@code sel_listing.content}。
 * </ul>
 */
@Component
class ListingDraftWriter {

    private static final Logger log = LoggerFactory.getLogger(ListingDraftWriter.class);

    static final String PROMPT = "selection-listing-draft";
    static final String PURPOSE = "selection.listing-draft";
    static final String SCHEMA = """
            {"type":"object","properties":{"title":{"type":"string"},"features":{"type":"array","items":{"type":"string"}},\
            "description":{"type":"string"},"attributes":{"type":"array","items":{"type":"object","properties":{\
            "code":{"type":"string"},"value":{"type":"string"}},"required":["code","value"],"additionalProperties":false}}},\
            "required":["title","features","description","attributes"],"additionalProperties":false}""";

    static final String GENERIC_BRAND = "Generic";
    static final int MAX_IMAGES = 9;

    /** 草稿：上架内容、可选的货源图片、来源（AI / DEFAULT）、最近一次生成的结果。 */
    record Draft(ListingContent content, List<String> sourceImages, String source, String outcome) {}

    private final PipelineRepository repo;
    private final SourceQuoteApi quotes;
    private final ListingProtocolApi listing;
    private final SelectionAi ai;
    private final IdGenerator ids;
    private final JsonMapper json = JsonMapper.builder().build();

    ListingDraftWriter(
            PipelineRepository repo,
            SourceQuoteApi quotes,
            ListingProtocolApi listing,
            SelectionAi ai,
            IdGenerator ids) {
        this.repo = repo;
        this.quotes = quotes;
        this.listing = listing;
        this.ai = ai;
        this.ids = ids;
    }

    /** 最近一次保存的草稿；没有时为缺省草稿（货源标题与主图）。 */
    Draft current(CandidateRow c, TopicRow topic) {
        return repo.latestByPurpose("CANDIDATE", c.id(), PURPOSE)
                .flatMap(r -> parse(r, topic))
                .orElseGet(() -> fallback(c, topic, List.of()));
    }

    /** 生成草稿（不在事务里调用：要调供应链与 AI）。 */
    Draft generate(CandidateRow c, TopicRow topic, String categoryPath, LocalDate bizDate, LocalDateTime now) {
        Optional<SourceProductDetail> detail = sourceDetail(c);
        List<String> images = sourceImages(detail, c);
        Map<String, String> vars = promptVariables(c, topic, categoryPath, detail);
        SelectionAi.Reply r = ai.complete(PURPOSE, PROMPT, vars, SCHEMA, "LIGHT", 2048, 0);
        ObjectNode out = json.createObjectNode();
        Draft draft;
        if (r.ok()) {
            draft = aiDraft(r, c, topic, images);
        } else {
            draft = fallback(c, topic, images);
            draft = new Draft(draft.content(), draft.sourceImages(), "DEFAULT", r.outcome());
        }
        saveDraft(out, draft, images, r, c, bizDate, now);
        return draft;
    }

    /** 经供应链只读接口取货源详情；取不到时记日志并返回空。 */
    private Optional<SourceProductDetail> sourceDetail(CandidateRow c) {
        Optional<SourceProductDetail> detail = Optional.empty();
        try {
            detail = Optional.of(quotes.product(c.supplierId(), c.extProductId()));
        } catch (RuntimeException e) {
            log.warn(
                    "listing draft: source detail unavailable candidate={} error={}",
                    c.id(),
                    e.getClass().getSimpleName());
        }
        return detail;
    }

    /** 货源图片：只取 http(s)、去重、最多 MAX_IMAGES 张；没有时用候选主图。 */
    private static List<String> sourceImages(Optional<SourceProductDetail> detail, CandidateRow c) {
        List<String> images = new ArrayList<>();
        detail.ifPresent(d -> d.images().stream()
                .map(URI::toString)
                .filter(u -> u.startsWith("https://") || u.startsWith("http://"))
                .distinct()
                .limit(MAX_IMAGES)
                .forEach(images::add));
        if (images.isEmpty() && c.imageUrl() != null && !c.imageUrl().isBlank()) {
            images.add(c.imageUrl());
        }
        return images;
    }

    /** 发给 AI 的变量：主题、类目路径、货源标题、首选变体的选项与包裹、类目属性清单。 */
    private Map<String, String> promptVariables(
            CandidateRow c, TopicRow topic, String categoryPath, Optional<SourceProductDetail> detail) {
        Optional<SourceVariantDetail> variant = detail.flatMap(d -> d.variants().stream()
                .filter(v -> v.extVariantId().equals(c.extVariantId()))
                .findFirst());
        Map<String, String> vars = new TreeMap<>();
        vars.put("topic", topic == null ? "" : topic.displayName());
        vars.put("categoryPath", categoryPath == null ? "(not mapped)" : categoryPath);
        vars.put("sourceTitle", oneLine(c.title()));
        vars.put(
                "options",
                variant.map(v -> v.options().toString())
                        .filter(s -> !s.equals("{}"))
                        .orElse("(none)"));
        vars.put(
                "parcel",
                variant.map(v -> (v.weightGrams() > 0 ? v.weightGrams() + " g" : "weight unknown") + ", "
                                + (v.dimsMm() == null || v.dimsMm().isBlank() ? "size unknown" : v.dimsMm() + " mm"))
                        .orElse("unknown"));
        vars.put("attributes", attributeLines(topic));
        return vars;
    }

    /** 由 AI 输出组装草稿：属性与卖点去空，标题为空时用货源标题，品牌 Generic。 */
    private Draft aiDraft(SelectionAi.Reply r, CandidateRow c, TopicRow topic, List<String> images) {
        JsonNode n = readTree(r.text());
        Map<String, String> attrs = new LinkedHashMap<>();
        n.path("attributes").forEach(a -> {
            String code = a.path("code").asString("").strip();
            String value = a.path("value").asString("").strip();
            if (!code.isEmpty() && !value.isEmpty()) {
                attrs.put(code, value);
            }
        });
        List<String> features = new ArrayList<>();
        n.path("features").forEach(f -> {
            String t = oneLine(f.asString(""));
            if (!t.isEmpty()) {
                features.add(t);
            }
        });
        String title = oneLine(n.path("title").asString(""));
        return new Draft(
                new ListingContent(
                        title.isEmpty() ? oneLine(c.title()) : title,
                        features,
                        n.path("description").asString("").strip(),
                        images,
                        topic == null ? null : topic.platformCategoryId(),
                        GENERIC_BRAND,
                        attrs,
                        false),
                images,
                "AI",
                r.outcome());
    }

    /** 草稿与货源图片写一条 sel_ai_run（purpose selection.listing-draft，ref = 候选）。 */
    private void saveDraft(
            ObjectNode out,
            Draft draft,
            List<String> images,
            SelectionAi.Reply r,
            CandidateRow c,
            LocalDate bizDate,
            LocalDateTime now) {
        out.put("source", draft.source());
        out.put("title", draft.content().title());
        ArrayNode fs = out.putArray("features");
        draft.content().features().forEach(fs::add);
        out.put("description", draft.content().description());
        ObjectNode attrs = out.putObject("attributes");
        draft.content().attributes().forEach(attrs::put);
        ArrayNode imgs = out.putArray("images");
        images.forEach(imgs::add);
        repo.insertAiRun(
                ids.nextId(),
                "CANDIDATE",
                c.id(),
                bizDate,
                PURPOSE,
                r.model(),
                PROMPT,
                1,
                r.inputHash(),
                r.outcome(),
                json.writeValueAsString(out),
                null,
                null,
                r.costUsd(),
                r.callId(),
                now);
    }

    /** 类目属性清单（code|type|required|allowed），发给 AI；类目未映射或取不到规格时为 (none)。 */
    private String attributeLines(TopicRow topic) {
        if (topic == null || topic.platformCategoryId() == null) {
            return "(none)";
        }
        try {
            StringBuilder sb = new StringBuilder();
            for (FieldDoc f : listing.getSpec(topic.platformCategoryId(), null).fields()) {
                if (!f.path().startsWith("attributes.")) {
                    continue;
                }
                sb.append(f.path().substring("attributes.".length()))
                        .append('|')
                        .append(f.type())
                        .append('|')
                        .append(f.required() ? "required" : "optional")
                        .append('|')
                        .append(f.allowedValues() == null ? "" : String.join(", ", f.allowedValues()))
                        .append('\n');
            }
            return sb.isEmpty() ? "(none)" : sb.toString().strip();
        } catch (RuntimeException e) {
            return "(none)";
        }
    }

    private Optional<Draft> parse(AiRunRow r, TopicRow topic) {
        if (r.outputJson() == null) {
            return Optional.empty();
        }
        JsonNode n = readTree(r.outputJson());
        List<String> features = new ArrayList<>();
        n.path("features").forEach(f -> features.add(f.asString("")));
        List<String> images = new ArrayList<>();
        n.path("images").forEach(i -> images.add(i.asString("")));
        Map<String, String> attrs = new LinkedHashMap<>();
        n.path("attributes")
                .properties()
                .forEach(e -> attrs.put(e.getKey(), e.getValue().asString("")));
        return Optional.of(new Draft(
                new ListingContent(
                        n.path("title").asString(""),
                        features,
                        n.path("description").asString(""),
                        images,
                        topic == null ? null : topic.platformCategoryId(),
                        GENERIC_BRAND,
                        attrs,
                        false),
                images,
                n.path("source").asString("DEFAULT"),
                r.outcome()));
    }

    private static Draft fallback(CandidateRow c, TopicRow topic, List<String> images) {
        List<String> imgs = images;
        if (imgs.isEmpty() && c.imageUrl() != null && !c.imageUrl().isBlank()) {
            imgs = List.of(c.imageUrl());
        }
        return new Draft(
                new ListingContent(
                        oneLine(c.title()),
                        List.of(),
                        "",
                        imgs,
                        topic == null ? null : topic.platformCategoryId(),
                        GENERIC_BRAND,
                        Map.of(),
                        false),
                imgs,
                "DEFAULT",
                null);
    }

    private JsonNode readTree(String s) {
        try {
            return json.readTree(s);
        } catch (RuntimeException e) {
            return json.createObjectNode();
        }
    }

    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    // ------------------------------------------------------------------ listing-md/v1

    private static final JsonMapper YAML_SCALARS = JsonMapper.builder().build();
    private static final BigDecimal GRAMS_PER_LB = new BigDecimal("453.59237");
    private static final BigDecimal MM_PER_IN = new BigDecimal("25.4");
    private static final Pattern DIMS = Pattern.compile(
            "^\\s*(\\d+(?:\\.\\d+)?)\\s*[xX*×]\\s*(\\d+(?:\\.\\d+)?)\\s*[xX*×]\\s*(\\d+(?:\\.\\d+)?)\\s*$");

    /**
     * 文档的输入。
     *
     * @param complianceFlags 类目要求申报的合规项（PROP65 / HAZMAT / BATTERIES）：按运营确认的「无需警示、非危险品、不含电池」申报
     * @param attributeTypes 类目属性编码 → 类型（enum[] 的值按 ", " 拆成列表）
     */
    record DocInput(
            long decisionId,
            int revision,
            String categorySpecEtag,
            ListingContent content,
            SourceVariantView variant,
            String extProductId,
            Set<String> complianceFlags,
            Map<String, String> attributeTypes) {}

    static String externalRef(long decisionId) {
        return "SEL-" + decisionId;
    }

    /**
     * 生成发品协议文档：YAML 头写规格版本、类目规格 etag、externalRef（SEL-决策 id）、revision、类目与品牌（空为 Generic），
     * 唯一变体的 sellerSku 同 externalRef，重量克换算为磅、尺寸毫米换算为英寸；属性只保留类目规格里有的编码，按类型写数组、数字或字符串。
     * 图片首张 MAIN、其余 GALLERY，来源 SUPPLIER_LICENSED；类目要求的合规项按无需警示、非危险品、不含电池申报；offer 固定全新、实物、平台配送，publish: false。
     * 正文为 Title、Key Features、Description（去掉行首 #）与 Sources（货源商品 id）。
     */
    static String markdown(DocInput in) {
        ListingContent c = in.content();
        StringBuilder y = new StringBuilder("---\n");
        y.append("specVersion: ").append(ListingProtocolApi.SPEC_VERSION).append('\n');
        y.append("categorySpecEtag: ").append(q(in.categorySpecEtag())).append('\n');
        y.append("externalRef: ").append(externalRef(in.decisionId())).append('\n');
        y.append("revision: ").append(in.revision()).append('\n');
        y.append("categoryId: ").append(q(String.valueOf(c.categoryId()))).append('\n');
        y.append("brand: ")
                .append(q(c.brand() == null || c.brand().isBlank() ? GENERIC_BRAND : oneLine(c.brand())))
                .append('\n');
        y.append("variants:\n");
        appendVariant(y, in);
        appendAttributes(y, c, in);
        appendImages(y, c);
        appendCompliance(y, in);
        y.append("offer:\n");
        y.append("  itemCondition: NEW\n");
        y.append("  fulfillmentType: PHYSICAL\n");
        y.append("  deliveryModes: [PLATFORM]\n");
        y.append("publish: false\n");
        y.append("---\n");
        appendBody(y, c, in);
        return y.toString();
    }

    /** 唯一变体：sellerSku 同 externalRef，重量克换算为磅（不足 0.01 记 0.01）、尺寸毫米换算为英寸。 */
    private static void appendVariant(StringBuilder y, DocInput in) {
        y.append("  - sellerSku: ").append(externalRef(in.decisionId())).append('\n');
        SourceVariantView v = in.variant();
        if (v != null && v.weightG() != null && v.weightG() > 0) {
            BigDecimal lb = BigDecimal.valueOf(v.weightG()).divide(GRAMS_PER_LB, 2, RoundingMode.HALF_UP);
            if (lb.signum() == 0) {
                lb = new BigDecimal("0.01");
            }
            y.append("    weightLb: ").append(lb.toPlainString()).append('\n');
        }
        if (v != null && v.dimsMm() != null) {
            Matcher m = DIMS.matcher(v.dimsMm());
            if (m.matches()) {
                y.append("    packageDimsIn: [")
                        .append(inches(m.group(1)))
                        .append(", ")
                        .append(inches(m.group(2)))
                        .append(", ")
                        .append(inches(m.group(3)))
                        .append("]\n");
            }
        }
    }

    /** 属性：只保留类目规格里有的编码，按类型写数组、数字或字符串。 */
    private static void appendAttributes(StringBuilder y, ListingContent c, DocInput in) {
        // 只写类目规格里有的属性（AI 或人填了类目没有的编码时丢掉，否则整份校验不过）
        Map<String, String> attrs = new TreeMap<>();
        c.attributes().forEach((code, value) -> {
            if (in.attributeTypes().containsKey(code) && value != null && !value.isBlank()) {
                attrs.put(code, value);
            }
        });
        if (!attrs.isEmpty()) {
            y.append("attributes:\n");
            attrs.forEach((code, value) -> {
                String type = in.attributeTypes().getOrDefault(code, "string");
                y.append("  ").append(code).append(": ");
                if (type.endsWith("[]")) {
                    List<String> parts = new ArrayList<>();
                    for (String p : value.split(",")) {
                        if (!p.isBlank()) {
                            parts.add(q(p.strip()));
                        }
                    }
                    y.append('[').append(String.join(", ", parts)).append(']');
                } else if (type.equals("number") && value.strip().matches("-?\\d+(\\.\\d+)?")) {
                    y.append(value.strip());
                } else {
                    y.append(q(value.strip()));
                }
                y.append('\n');
            });
        }
    }

    /** 图片：首张 MAIN、其余 GALLERY，替代文本为标题前 120 字，来源 SUPPLIER_LICENSED。 */
    private static void appendImages(StringBuilder y, ListingContent c) {
        y.append("images:\n");
        for (int i = 0; i < c.imageUrls().size(); i++) {
            y.append("  - url: ").append(q(c.imageUrls().get(i))).append('\n');
            y.append("    role: ").append(i == 0 ? "MAIN" : "GALLERY").append('\n');
            y.append("    altText: ")
                    .append(q(truncate(oneLine(c.title()), 120)))
                    .append('\n');
            y.append("    source: SUPPLIER_LICENSED\n");
        }
    }

    /** 合规：类目要求的合规项按无需警示、非危险品、不含电池申报。 */
    private static void appendCompliance(StringBuilder y, DocInput in) {
        if (!in.complianceFlags().isEmpty()) {
            y.append("compliance:\n");
            if (in.complianceFlags().contains("PROP65")) {
                y.append("  prop65: { required: false }\n");
            }
            if (in.complianceFlags().contains("HAZMAT")) {
                y.append("  hazmat: NONE\n");
            }
            if (in.complianceFlags().contains("BATTERIES")) {
                y.append("  batteries: { type: NONE }\n");
            }
        }
    }

    /** 正文：Title、Key Features、Description（去掉行首 #）与 Sources（货源商品 id）。 */
    private static void appendBody(StringBuilder y, ListingContent c, DocInput in) {
        y.append("## Title\n").append(oneLine(c.title())).append("\n\n");
        y.append("## Key Features\n");
        for (String f : c.features()) {
            y.append("- ").append(oneLine(f)).append('\n');
        }
        y.append("\n## Description\n");
        for (String line : c.description().strip().split("\\R")) {
            // 正文里不允许出现二级标题（会被当成新章节）
            y.append(line.startsWith("#") ? line.replaceFirst("^#+\\s*", "") : line)
                    .append('\n');
        }
        y.append("\n## Sources\n");
        y.append("- supplier source ")
                .append(oneLine(in.extProductId()).replaceAll("[^A-Za-z0-9._-]", "-"))
                .append(" (images, variant, weight, dimensions)\n");
    }

    private static String q(String s) {
        return YAML_SCALARS.writeValueAsString(s == null ? "" : s);
    }

    private static String inches(String mm) {
        BigDecimal v = new BigDecimal(mm).divide(MM_PER_IN, 1, RoundingMode.HALF_UP);
        return (v.signum() == 0 ? new BigDecimal("0.1") : v).toPlainString();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
