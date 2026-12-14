package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.domain.PlatformRules;
import com.yuanyuan.spi.BizContext;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * AI 生成创意与各平台变体（平台 SPI 计划 G2 步骤 2）：只经 agent 的 {@link AiCompletionApi}（角色 marketer、技能 post.creative、STANDARD 档、
 * 提示词 growth-creative/v1，红线写在系统提示里），结构化输出。变量只放主题、活动编码、趋势证据摘要、商品标题与售价、素材的短编号
 * （P1 / A1，不放雪花 id：长数字会被个人信息守卫当成卡号）。
 *
 * <p>变体按运营勾选的平台逐个取：AI 返回里同名平台的那一条，没有则按下标，再没有用通用正文；每个变体按 {@link PlatformRules#fit} 截断。
 * AI 未开启、超预算、不可用或输出不可用时返回空白模板（aiStatus UNAVAILABLE / FALLBACK），由人来写。不在事务里调用。
 */
@Component
class CreativeGenerator {

    private static final Logger log = LoggerFactory.getLogger(CreativeGenerator.class);

    static BizContext biz() {
        return BizContext.of(SiteIdentity.self());
    }

    static final String PROMPT = "growth-creative";
    static final int PROMPT_VERSION = 1;

    static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "required":["title","body","sellingPoints","cta","hashtags","variants"],
             "properties":{
               "title":{"type":"string"},
               "body":{"type":"string"},
               "sellingPoints":{"type":"array","items":{"type":"string"}},
               "cta":{"type":"string"},
               "hashtags":{"type":"array","items":{"type":"string"}},
               "variants":{"type":"array","items":{"type":"object","additionalProperties":false,
                 "required":["platform","text","hashtags","suggestedImageRefs","overlayText"],
                 "properties":{
                   "platform":{"type":"string"},
                   "text":{"type":"string"},
                   "hashtags":{"type":"array","items":{"type":"string"}},
                   "suggestedImageRefs":{"type":"array","items":{"type":"string"}},
                   "overlayText":{"type":"string"}}}}}}
            """;

    /** 一个商品给 AI 的事实。 */
    record ProductInput(long productId, String title, String price) {}

    record AssetInput(long assetId, Long productId) {}

    record VariantDraft(String text, List<String> hashtags, List<Long> assetIds, String overlayText) {}

    /** @param aiStatus OK / FALLBACK / UNAVAILABLE / NONE */
    record Creative(
            String aiStatus,
            Long aiCallId,
            String title,
            String body,
            List<String> sellingPoints,
            String cta,
            List<String> hashtags,
            Map<Platform, VariantDraft> variants) {}

    private final AiCompletionApi ai;
    private final GrowthSettings settings;

    CreativeGenerator(AiCompletionApi ai, GrowthSettings settings) {
        this.ai = ai;
        this.settings = settings;
    }

    /**
     * 生成帖子文案：不用 AI 时给空白模板（aiStatus NONE），开关 growth.ai-creative 关闭为 UNAVAILABLE。
     * 商品与素材编成 P1、A1 等引用，调 STANDARD 档提示词 growth-creative（结构化输出）；调用抛错为 UNAVAILABLE，结果不可用或解析失败为 FALLBACK，都给空白模板。
     * 解析时按平台匹配变体（找不到按顺序取），图片引用换回素材 id（没有则用第一张候选），按平台规则截字数、标签与图片数；空白模板每个平台带第一张候选素材。
     */
    Creative generate(
            boolean useAi,
            String topic,
            String campaignCode,
            String trendEvidence,
            List<ProductInput> products,
            List<AssetInput> assets,
            List<Platform> platforms) {
        if (!useAi) {
            return blank("NONE", null, topic, platforms, assets);
        }
        if (!settings.aiCreative()) {
            return blank("UNAVAILABLE", null, topic, platforms, assets);
        }
        Map<String, Long> imageRefs = new LinkedHashMap<>();
        Map<Long, String> productRefs = new LinkedHashMap<>();
        StringBuilder ps = new StringBuilder();
        for (int i = 0; i < products.size(); i++) {
            ProductInput p = products.get(i);
            String ref = "P" + (i + 1);
            productRefs.put(p.productId(), ref);
            ps.append(ref)
                    .append('|')
                    .append(oneLine(p.title()))
                    .append('|')
                    .append(p.price() == null ? "(no price)" : "$" + p.price())
                    .append('\n');
        }
        StringBuilder as = new StringBuilder();
        for (int i = 0; i < assets.size(); i++) {
            AssetInput a = assets.get(i);
            String ref = "A" + (i + 1);
            imageRefs.put(ref, a.assetId());
            as.append(ref)
                    .append('|')
                    .append(a.productId() == null ? "-" : productRefs.getOrDefault(a.productId(), "-"))
                    .append('\n');
        }
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("topic", oneLine(topic));
        vars.put("campaign", campaignCode == null ? "(none)" : campaignCode);
        vars.put("trendEvidence", trendEvidence == null || trendEvidence.isBlank() ? "(none)" : trendEvidence.strip());
        vars.put("products", ps.isEmpty() ? "(none)" : ps.toString().strip());
        vars.put("assets", as.isEmpty() ? "(none)" : as.toString().strip());
        vars.put(
                "platforms",
                String.join(", ", platforms.stream().map(Platform::name).toList()));
        AiCallResult r;
        try {
            r = ai.complete(new AiCallCommand(
                    biz(), "marketer", "post.creative", PROMPT, PROMPT_VERSION, vars, Optional.of(SCHEMA), "STANDARD"));
        } catch (BizException e) {
            log.info("帖子 AI 生成不可用（{}），给空白模板", e.code());
            return blank("UNAVAILABLE", null, topic, platforms, assets);
        }
        if (!r.ok()) {
            log.info("帖子 AI 生成结果不可用（{}，call {}），给空白模板", r.outcome(), r.callId());
            return blank("FALLBACK", r.callId(), topic, platforms, assets);
        }
        try {
            return parse(r, platforms, imageRefs, assets);
        } catch (RuntimeException e) {
            log.warn("帖子 AI 输出解析失败（call {}），给空白模板", r.callId());
            return blank("FALLBACK", r.callId(), topic, platforms, assets);
        }
    }

    private Creative parse(
            AiCallResult r, List<Platform> platforms, Map<String, Long> imageRefs, List<AssetInput> assets) {
        JsonNode root = GrowthJson.JSON.readTree(r.text());
        String body = text(root, "body");
        List<String> tags = strings(root.get("hashtags"));
        List<JsonNode> raw = new ArrayList<>();
        JsonNode vs = root.get("variants");
        if (vs != null && vs.isArray()) {
            vs.forEach(raw::add);
        }
        Map<Platform, VariantDraft> out = new EnumMap<>(Platform.class);
        for (int i = 0; i < platforms.size(); i++) {
            Platform p = platforms.get(i);
            JsonNode match = raw.stream()
                    .filter(n -> p == Platform.parse(text(n, "platform")))
                    .findFirst()
                    .orElse(i < raw.size() ? raw.get(i) : null);
            String t = match == null ? body : text(match, "text");
            List<String> ht = match == null ? tags : strings(match.get("hashtags"));
            List<Long> ids = new ArrayList<>();
            if (match != null) {
                for (String ref : strings(match.get("suggestedImageRefs"))) {
                    Long id = imageRefs.get(ref.strip().toUpperCase());
                    if (id != null && !ids.contains(id)) {
                        ids.add(id);
                    }
                }
            }
            if (ids.isEmpty() && !assets.isEmpty()) {
                ids.add(assets.getFirst().assetId());
            }
            int max = PlatformRules.limits(p).maxMedia();
            PlatformRules.Fitted f = PlatformRules.fit(p, t, ht, null);
            out.put(
                    p,
                    new VariantDraft(
                            f.text(),
                            f.hashtags(),
                            ids.size() > max ? ids.subList(0, max) : ids,
                            match == null ? null : limit(text(match, "overlayText"), 120)));
        }
        return new Creative(
                "OK",
                r.callId(),
                limit(text(root, "title"), 255),
                body,
                strings(root.get("sellingPoints")),
                limit(text(root, "cta"), 255),
                PlatformRules.normalizeHashtags(tags),
                out);
    }

    private static Creative blank(
            String aiStatus, Long callId, String topic, List<Platform> platforms, List<AssetInput> assets) {
        Map<Platform, VariantDraft> out = new EnumMap<>(Platform.class);
        for (Platform p : platforms) {
            List<Long> ids =
                    assets.isEmpty() ? List.of() : List.of(assets.getFirst().assetId());
            out.put(p, new VariantDraft("", List.of(), ids, null));
        }
        return new Creative(aiStatus, callId, limit(topic, 255), null, List.of(), null, List.of(), out);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? "" : v.asString();
    }

    private static List<String> strings(JsonNode n) {
        List<String> out = new ArrayList<>();
        if (n != null && n.isArray()) {
            n.forEach(x -> {
                if (x.isString() && !x.asString().isBlank()) {
                    out.add(x.asString().strip());
                }
            });
        }
        return out;
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n|]+", " ").strip();
    }

    private static String limit(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        return t.length() <= max ? t : t.substring(0, max);
    }
}
