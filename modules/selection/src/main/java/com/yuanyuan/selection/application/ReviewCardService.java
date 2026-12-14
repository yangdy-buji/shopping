package com.yuanyuan.selection.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.selection.application.ReviewMetricsAssembler.Channel;
import com.yuanyuan.selection.application.ReviewMetricsAssembler.Metrics;
import com.yuanyuan.selection.domain.ReviewPeriods;
import com.yuanyuan.selection.domain.ReviewPeriods.Period;
import com.yuanyuan.selection.domain.ReviewRules;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ListedRow;
import com.yuanyuan.selection.infrastructure.ReviewRepository.ReviewRow;
import com.yuanyuan.supply.api.SourceHealthApi;
import com.yuanyuan.supply.api.SourceHealthApi.OfferSourceHealth;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * 生成复盘卡片（平台 SPI 计划 X4 步骤 1、2；设计变更 platform-spi #662、#663、#666）：对在架的选品商品，按到期周期生成 {@code sel_review}——
 * 指标经 {@link ReviewMetricsAssembler}（只经各模块 api），AI 建议经 {@link SelectionAi}（角色 selector，提示词 {@code selection-review/v1}，
 * STANDARD），再过确定性护栏 {@link ReviewRules}。AI 不可用时只出指标卡片（建议为空）。同时每天按 {@link SourceHealthApi} 的可售数维护
 * {@code sel_listing.oos_since}（货源连续缺货的起点）。外部调用不在事务里；一张卡片一条 INSERT（同商品同周期唯一）。
 */
@Component
class ReviewCardService {

    private static final Logger log = LoggerFactory.getLogger(ReviewCardService.class);

    static final String PROMPT = "selection-review";
    static final String PURPOSE = "selection.review";
    static final int MAX_LISTINGS = 500;
    static final int MAX_PERIODS_PER_RUN = 3;

    static final String SCHEMA = """
            {"type":"object","properties":{\
            "recommendation":{"type":"string","enum":["BOOST","KEEP","ADJUST","WATCH","DELIST"]},\
            "reasons":{"type":"array","items":{"type":"string"}},\
            "adjustments":{"type":"object","properties":{"title":{"type":"string"},"imageHint":{"type":"string"},\
            "priceHint":{"type":"string"}},"required":["title","imageHint","priceHint"],"additionalProperties":false}},\
            "required":["recommendation","reasons","adjustments"],"additionalProperties":false}""";

    private final ReviewRepository repo;
    private final PipelineRepository pipeline;
    private final ReviewMetricsAssembler assembler;
    private final SourceHealthApi health;
    private final SelectionAi ai;
    private final ReviewSettings settings;
    private final SelectionSettings selection;
    private final IdGenerator ids;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    ReviewCardService(
            ReviewRepository repo,
            PipelineRepository pipeline,
            ReviewMetricsAssembler assembler,
            SourceHealthApi health,
            SelectionAi ai,
            ReviewSettings settings,
            SelectionSettings selection,
            IdGenerator ids,
            Clock clock) {
        this.repo = repo;
        this.pipeline = pipeline;
        this.assembler = assembler;
        this.health = health;
        this.ai = ai;
        this.settings = settings;
        this.selection = selection;
        this.ids = ids;
        this.clock = clock;
    }

    /** 生成到期卡片，返回生成张数。 */
    int generateDue() {
        if (!settings.enabled()) {
            return 0;
        }
        LocalDate today = selection.today();
        List<ListedRow> listings = repo.activeListings(MAX_LISTINGS);
        Map<Long, LocalDate> oos = trackStock(listings, today);
        int n = 0;
        for (ListedRow l : listings) {
            LocalDate listedDate = l.listedAt()
                    .atOffset(ZoneOffset.UTC)
                    .atZoneSameInstant(SelectionSettings.BUSINESS_ZONE)
                    .toLocalDate();
            for (Period p : ReviewPeriods.due(listedDate, today, repo.periodsOf(l.listingId()), MAX_PERIODS_PER_RUN)) {
                try {
                    if (generate(l, p, today, oos.getOrDefault(l.listingId(), l.oosSince()))) {
                        n++;
                    }
                } catch (RuntimeException e) {
                    log.warn(
                            "review card failed listing={} period={} error={}",
                            l.listingId(),
                            p.code(),
                            e.getClass().getSimpleName());
                }
            }
        }
        return n;
    }

    /** 按当前可售数维护缺货起点：报过库存且为 0 → 记今天（已有不变）；有货 → 清空。返回各实例的缺货起点（有货为空）。 */
    Map<Long, LocalDate> trackStock(List<ListedRow> listings, LocalDate today) {
        Map<Long, LocalDate> out = new LinkedHashMap<>();
        Map<Long, List<ListedRow>> byOffer = listings.stream()
                .collect(Collectors.groupingBy(ListedRow::offerId, LinkedHashMap::new, Collectors.toList()));
        List<Long> offers = new ArrayList<>(byOffer.keySet());
        Instant to = clock.instant();
        Instant from = to.minus(Duration.ofDays(1));
        for (int i = 0; i < offers.size(); i += SourceHealthApi.MAX_IDS) {
            Map<Long, OfferSourceHealth> h;
            try {
                h = health.byOffer(offers.subList(i, Math.min(offers.size(), i + SourceHealthApi.MAX_IDS)), from, to);
            } catch (RuntimeException e) {
                log.warn(
                        "review stock tracking unavailable error={}",
                        e.getClass().getSimpleName());
                continue;
            }
            h.forEach((offerId, v) -> {
                for (ListedRow l : byOffer.getOrDefault(offerId, List.of())) {
                    LocalDate since =
                            v.stockKnown() && v.available() <= 0 ? (l.oosSince() == null ? today : l.oosSince()) : null;
                    if (!java.util.Objects.equals(since, l.oosSince())) {
                        repo.setOosSince(l.listingId(), since);
                    }
                    out.put(l.listingId(), since);
                }
            });
        }
        return out;
    }

    /**
     * 为一个已上架实例生成某个复盘周期的卡片：按上架时间算统计窗口、汇总指标，按预期销量给出 verdict，并取上一周期结论与同类目同周期的中位数。
     * 调 STANDARD 档提示词 selection-review 取建议，不在 ReviewRules.RECOMMENDATIONS 内视为无效输出；
     * 结果不是 DISABLED 或有调用 id 时写一条 sel_ai_run。
     * 再由 ReviewRules.apply 定最终建议与下架条件，INSERT IGNORE 写 sel_review（唯一键 listing_id + period，同周期只写一次）；返回是否新写入。
     */
    boolean generate(ListedRow l, Period p, LocalDate today, LocalDate oosSince) {
        Instant listedAt = l.listedAt().toInstant(ZoneOffset.UTC);
        Instant from = listedAt.plus(Duration.ofDays(p.windowStartDay()));
        Instant to = listedAt.plus(Duration.ofDays(p.days()));
        Metrics m = assembler.assemble(l.offerId(), l.productId(), l.topicId(), from, to, today);
        ReviewRules.Expectation exp = expectation(l.expectationJson()).orElse(null);
        ReviewRules.Verdict verdict = ReviewRules.verdict(exp, p.windowDays(), m.units());
        ReviewRules.Verdict previous = previousVerdict(l, p);
        int oosDays = oosSince == null ? 0 : (int) ChronoUnit.DAYS.between(oosSince, today);
        String categoryId = text(l.contentJson(), "categoryId");
        List<String> peerRows = repo.peerMetrics(l.listingId(), categoryId, p.code());
        Optional<BigDecimal> peerMedian = assembler.medianUnits(peerRows);
        String metricsJson = assembler.toJson(m, exp, p.windowDays(), verdict, oosDays, peerMedian, peerRows.size());

        long reviewId = ids.nextId();
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Map<String, String> vars = variables(l, p, m, exp, verdict, previous, oosDays, peerMedian);
        AiAdvice advice = askAi(vars);
        Long runId = recordAiRun(advice, reviewId, today, now);
        ReviewRules.Result rules = applyRules(advice.raw(), verdict, previous, m, oosDays);
        boolean inserted = repo.insertReview(
                reviewRow(reviewId, l, p, from, to, today, metricsJson, verdict, advice, rules, runId, now), now);
        if (inserted) {
            log.info(
                    "review card listing={} period={} verdict={} ai={} final={}",
                    l.listingId(),
                    p.code(),
                    verdict,
                    advice.raw(),
                    rules.recommendation());
        }
        return inserted;
    }

    /** AI 建议：调用结果、解析出的输出（无效时为空）与建议的原始取值（不在 RECOMMENDATIONS 内时为空）。 */
    private record AiAdvice(SelectionAi.Reply reply, JsonNode out, String raw) {}

    /** 上一复盘周期的结论；没有上一周期或上一周期没有卡片时为空。 */
    private ReviewRules.Verdict previousVerdict(ListedRow l, Period p) {
        Period prev = ReviewPeriods.previous(p);
        return prev == null
                ? null
                : repo.byPeriod(l.listingId(), prev.code())
                        .map(r -> ReviewRules.Verdict.valueOf(r.verdict()))
                        .orElse(null);
    }

    /** 调 STANDARD 档提示词 selection-review 取建议；建议不在 ReviewRules.RECOMMENDATIONS 内视为无效输出。 */
    private AiAdvice askAi(Map<String, String> vars) {
        SelectionAi.Reply reply = ai.complete(PURPOSE, PROMPT, vars, SCHEMA, "STANDARD", 1500, 0);
        JsonNode out = reply.ok() ? parse(reply.text()) : null;
        String raw = out == null ? null : out.path("recommendation").asString(null);
        if (raw != null && !ReviewRules.RECOMMENDATIONS.contains(raw)) {
            out = null;
            raw = null;
        }
        return new AiAdvice(reply, out, raw);
    }

    /** 结果不是 DISABLED 或有调用 id 时写一条 sel_ai_run（调用成功但输出无效记 INVALID_OUTPUT），返回其 id；否则为空。 */
    private Long recordAiRun(AiAdvice advice, long reviewId, LocalDate today, LocalDateTime now) {
        SelectionAi.Reply reply = advice.reply();
        JsonNode out = advice.out();
        Long runId = null;
        if (!"DISABLED".equals(reply.outcome()) || reply.callId() != null) {
            runId = ids.nextId();
            pipeline.insertAiRun(
                    runId,
                    "REVIEW",
                    reviewId,
                    today,
                    PURPOSE,
                    reply.model(),
                    PROMPT,
                    1,
                    reply.inputHash(),
                    out == null && reply.ok() ? "INVALID_OUTPUT" : reply.outcome(),
                    out == null ? null : out.toString(),
                    null,
                    null,
                    reply.costUsd(),
                    reply.callId(),
                    now);
        }
        return runId;
    }

    /** 由 ReviewRules.apply 按 AI 建议、结论、趋势、漏斗、售后与缺货天数定最终建议与下架条件。 */
    private ReviewRules.Result applyRules(
            String raw, ReviewRules.Verdict verdict, ReviewRules.Verdict previous, Metrics m, int oosDays) {
        return ReviewRules.apply(
                new ReviewRules.Inputs(
                        raw,
                        verdict,
                        previous,
                        m.trend(),
                        m.exposure(),
                        m.clicks(),
                        m.orders(),
                        m.returns(),
                        m.disputes(),
                        oosDays),
                settings.limits());
    }

    /** 组装要写入 sel_review 的卡片行（未处理状态，下架条件转成 JSON 数组）。 */
    private ReviewRow reviewRow(
            long reviewId,
            ListedRow l,
            Period p,
            Instant from,
            Instant to,
            LocalDate today,
            String metricsJson,
            ReviewRules.Verdict verdict,
            AiAdvice advice,
            ReviewRules.Result rules,
            Long runId,
            LocalDateTime now) {
        JsonNode out = advice.out();
        String raw = advice.raw();
        ArrayNode conds = json.createArrayNode();
        rules.delistConditions().forEach(conds::add);
        return new ReviewRow(
                reviewId,
                l.listingId(),
                l.decisionId(),
                l.offerId(),
                l.productId(),
                p.code(),
                p.days(),
                LocalDateTime.ofInstant(from, ZoneOffset.UTC),
                LocalDateTime.ofInstant(to, ZoneOffset.UTC),
                today,
                metricsJson,
                verdict.name(),
                out == null ? "NOT_GENERATED" : "OK",
                rules.recommendation(),
                raw,
                rules.guardCode(),
                conds.toString(),
                out == null ? null : out.toString(),
                runId,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                now);
    }

    /** 发给 AI 的变量：只放数字、比率、标题与主题名（不放任何雪花 id：个人信息守卫会把 19 位数字当成卡号，#634）。 */
    Map<String, String> variables(
            ListedRow l,
            Period p,
            Metrics m,
            ReviewRules.Expectation exp,
            ReviewRules.Verdict verdict,
            ReviewRules.Verdict previous,
            int oosDays,
            Optional<BigDecimal> peerMedian) {
        Map<String, String> v = new LinkedHashMap<>();
        putExpectation(v, p, exp, verdict, previous);
        putSales(v, m);
        putAftersale(v, m);
        putSupply(v, m, oosDays);
        putContext(v, l, m, peerMedian);
        return v;
    }

    /** 周期、预期销量与转化（没有预期时为 unknown）、本期与上一期结论。 */
    private static void putExpectation(
            Map<String, String> v,
            Period p,
            ReviewRules.Expectation exp,
            ReviewRules.Verdict verdict,
            ReviewRules.Verdict previous) {
        v.put("period", p.code());
        v.put("days", String.valueOf(p.windowDays()));
        v.put("expected_low", exp == null ? "unknown" : plain(exp.unitsLow()));
        v.put("expected_high", exp == null ? "unknown" : plain(exp.unitsHigh()));
        v.put("conversion_low", exp == null ? "unknown" : plain(exp.conversionLow()));
        v.put("conversion_high", exp == null ? "unknown" : plain(exp.conversionHigh()));
        v.put("window_low", exp == null ? "unknown" : plain(exp.lowFor(p.windowDays())));
        v.put("verdict", verdict.name());
        v.put("previous_verdict", previous == null ? "none" : previous.name());
    }

    /** 单量、件数、销售额、优惠、采购实付、毛利、点击与渠道（最多 8 个）。 */
    private static void putSales(Map<String, String> v, Metrics m) {
        v.put("orders", String.valueOf(m.orders()));
        v.put("units", String.valueOf(m.units()));
        v.put("revenue", m.sales() == null ? "unknown" : m.sales().revenue().toPlainString());
        v.put("discount", m.sales() == null ? "unknown" : m.sales().discount().toPlainString());
        v.put(
                "purchase_paid",
                m.supply() == null ? "unknown" : m.supply().purchasePaid().toPlainString());
        v.put("margin", m.margin() == null ? "unknown" : m.margin().toPlainString());
        v.put("clicks", String.valueOf(m.clicks()));
        v.put("funnel", "not available");
        v.put(
                "channels",
                m.channels().isEmpty()
                        ? "none"
                        : m.channels().stream()
                                .limit(8)
                                .map((Channel c) -> c.source()
                                        + (c.content() != null && c.content().startsWith("pv_") ? " (post)" : "")
                                        + "|" + plain(c.orders()))
                                .collect(Collectors.joining("; ")));
    }

    /** 退货、未收到、纠纷、退货率与纠纷率、评分。 */
    private static void putAftersale(Map<String, String> v, Metrics m) {
        v.put("returns", String.valueOf(m.returns()));
        v.put(
                "not_received",
                m.aftersale() == null ? "unknown" : String.valueOf(m.aftersale().notReceived()));
        v.put("disputes", String.valueOf(m.disputes()));
        v.put("return_rate", plain(ReviewRules.rate(m.returns(), m.orders())));
        v.put("dispute_rate", plain(ReviewRules.rate(m.disputes(), m.orders())));
        v.put(
                "rating",
                m.rating()
                        .map(r ->
                                (r.average() == null ? "none" : plain(r.average())) + " from " + r.count() + " reviews")
                        .orElse("none"));
    }

    /** 货源可售、缺货次数与天数、成本变化、索赔。 */
    private static void putSupply(Map<String, String> v, Metrics m, int oosDays) {
        v.put(
                "available",
                m.supply() == null ? "unknown" : String.valueOf(m.supply().available()));
        v.put(
                "stockouts",
                m.supply() == null ? "unknown" : String.valueOf(m.supply().stockouts()));
        v.put("oos_days", String.valueOf(oosDays));
        v.put(
                "cost_change",
                m.supply() == null || m.supply().costChangeRatio() == null
                        ? "none"
                        : plain(m.supply().costChangeRatio()));
        v.put(
                "claims",
                m.supply() == null ? "unknown" : String.valueOf(m.supply().claims()));
    }

    /** 主题名、趋势、同类中位数、标题与图片张数。 */
    private void putContext(Map<String, String> v, ListedRow l, Metrics m, Optional<BigDecimal> peerMedian) {
        v.put(
                "topic",
                pipeline.topic(l.topicId())
                        .map(PipelineRepository.TopicRow::name)
                        .orElse(""));
        v.put("trend", m.trend().name());
        v.put("recent_daily", plain(m.recentDaily()));
        v.put("base_daily", plain(m.baseDaily()));
        v.put("peer_units", peerMedian.map(ReviewCardService::plain).orElse("none"));
        v.put(
                "title",
                m.product().map(ReviewMetricsAssembler.ProductFacts::title).orElse(""));
        v.put(
                "image_count",
                String.valueOf(m.product().map(f -> f.images().size()).orElse(0)));
    }

    Optional<ReviewRules.Expectation> expectation(String expectationJson) {
        if (expectationJson == null || expectationJson.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode n = json.readTree(expectationJson);
            if (!n.path("sales30dLow").isNumber() || !n.path("sales30dHigh").isNumber()) {
                return Optional.empty();
            }
            return Optional.of(new ReviewRules.Expectation(
                    n.path("sales30dLow").decimalValue(),
                    n.path("sales30dHigh").decimalValue(),
                    n.path("conversionLow").isNumber() ? n.path("conversionLow").decimalValue() : BigDecimal.ZERO,
                    n.path("conversionHigh").isNumber()
                            ? n.path("conversionHigh").decimalValue()
                            : BigDecimal.ZERO));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private JsonNode parse(String text) {
        try {
            JsonNode n = json.readTree(text);
            return n.isObject() ? n : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String text(String jsonText, String field) {
        try {
            JsonNode n = json.readTree(jsonText).path(field);
            return n.isMissingNode() || n.isNull() ? null : n.asString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String plain(BigDecimal v) {
        return v == null ? "0" : v.stripTrailingZeros().toPlainString();
    }
}
