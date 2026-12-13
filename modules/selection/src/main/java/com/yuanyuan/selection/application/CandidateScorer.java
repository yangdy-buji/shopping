package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.selection.domain.HardFilters;
import com.yuanyuan.selection.domain.HardFilters.BrandRisk;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.domain.ScoreModel;
import com.yuanyuan.selection.domain.ScoreWeights;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.AiRunRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.SignalRow;
import com.yuanyuan.selection.infrastructure.PipelineRepository.TopicRow;
import com.yuanyuan.supply.api.SourceHealthApi;
import com.yuanyuan.supply.api.SourceQuoteApi;
import com.yuanyuan.supply.api.SourceQuoteApi.QuoteDestination;
import com.yuanyuan.supply.api.SourceQuoteApi.QuoteOption;
import com.yuanyuan.supply.api.SourceQuoteApi.SourceProductDetail;
import com.yuanyuan.supply.api.SourceQuoteApi.SourceVariantDetail;
import com.yuanyuan.supply.api.SourceQuoteApi.VariantStock;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 测算、硬过滤与打分（平台 SPI 计划 X2 步骤 4–6；设计变更 platform-spi #620–#623、#626）。全部由代码完成：
 *
 * <ol>
 *   <li>货源详情、美国仓库存、运费试算都只经 {@link SourceQuoteApi}（supply :: api）；首选变体 = 库存达标的最低价变体（都不达标取最低价），同价按外部 id；
 *       运费取不超过承诺时效的最便宜方式（没有时取最便宜的方式并淘汰），目的地是 sys_config 的参考州与邮编；
 *   <li>{@link LandedCost} 算到手成本、建议价底线与毛利（市场上限 = 主题当天信号里商品观察价的中位数与最大加价倍数取小）；
 *   <li>品牌 / IP：品牌表（{@code CatalogAdminApi.listBrands}）整词命中 + Haiku 初筛（{@code selection-brand-screen/v1}，一个主题一次，宁严勿松）；
 *   <li>{@link HardFilters} 五条 + feed 必填项，命中即 FILTERED 并记原因；通过的按 {@link ScoreModel} 打分（竞争维中性 50，报告后重算），
 *       分数相同按候选 id 排名，当天结果先清后写（重跑可重复）。
 * </ol>
 */
@Component
class CandidateScorer {

    private static final Logger log = LoggerFactory.getLogger(CandidateScorer.class);

    static final String BRAND_PROMPT = "selection-brand-screen";
    static final String BRAND_PURPOSE = "selection.brand-screen";
    static final String BRAND_SCHEMA = """
            {"type":"object","properties":{"results":{"type":"array","items":{"type":"object","properties":{\
            "index":{"type":"integer"},"risk":{"type":"string","enum":["LIKELY","POSSIBLE","NONE"]},"brand":{"type":"string"}},\
            "required":["index","risk","brand"],"additionalProperties":false}}},"required":["results"],"additionalProperties":false}""";

    /** 测算没做成（货源详情取不到）的原因码（不是硬过滤，候选标 UNPRICED、不进推荐）。 */
    static final String SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";

    record Counts(int candidates, int filtered, int scored) {}

    /** 一个候选的测算（通过硬过滤的才有 inputs）。 */
    record Measured(CandidateRow candidate, Optional<ScoreModel.Inputs> inputs) {}

    private final PipelineRepository repo;
    private final SourceQuoteApi quotes;
    private final SourceHealthApi health;
    private final CatalogAdminApi catalog;
    private final SelectionAi ai;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();

    CandidateScorer(
            PipelineRepository repo,
            SourceQuoteApi quotes,
            SourceHealthApi health,
            CatalogAdminApi catalog,
            SelectionAi ai,
            IdGenerator ids,
            TransactionTemplate tx) {
        this.repo = repo;
        this.quotes = quotes;
        this.health = health;
        this.catalog = catalog;
        this.ai = ai;
        this.ids = ids;
        this.tx = tx;
    }

    /**
     * 对业务日的全部候选按主题分组：逐个取货源事实，每个主题做一次品牌初筛，再逐个测算与硬过滤（见 measure）。
     * 通过的按 selection.score.weights 打分（有供应商历史的补上供应维 v2），总分倒序、同分按候选 id 排名；主题已不存在的候选跳过。
     * 在一个事务里先删当天 sel_score 再逐条写入（重跑可重复）；返回候选数、未通过数（含 UNPRICED）与打分数。
     */
    Counts scoreDay(LocalDate bizDate, CategoryIndex categories, PipelineSettings s, LocalDateTime now) {
        List<CandidateRow> all = repo.candidatesOf(bizDate);
        List<String> brandWords = brandWords();
        Map<String, BigDecimal> sourceWeights = repo.sourceWeights();
        LandedCost.Params params = s.costParams();
        HardFilters.Limits limits = s.limits();
        Set<Long> focus = s.focusCategoryIds();
        QuoteDestination dest = new QuoteDestination("US", s.referenceState(), s.referenceZip());

        Map<Long, List<CandidateRow>> byTopic = new TreeMap<>();
        all.forEach(c ->
                byTopic.computeIfAbsent(c.topicId(), k -> new ArrayList<>()).add(c));

        Map<Long, ScoreModel.SupplierRecord> suppliers = supplierRecords(all, s, now);
        List<Measured> passed = new ArrayList<>();
        int filtered = 0;
        for (Map.Entry<Long, List<CandidateRow>> e : byTopic.entrySet()) {
            TopicRow topic = repo.topic(e.getKey()).orElse(null);
            if (topic == null) {
                continue;
            }
            TopicStats stats = stats(topic, bizDate, sourceWeights);
            Map<Long, Detail> details = new LinkedHashMap<>();
            for (CandidateRow c : e.getValue()) {
                details.put(c.id(), detail(c, limits, dest));
            }
            Map<Long, BrandRisk> risks = brandScreen(topic, e.getValue(), details, bizDate, now);
            for (CandidateRow c : e.getValue()) {
                Measured m = measure(
                        c,
                        topic,
                        stats,
                        details.get(c.id()),
                        risks.getOrDefault(c.id(), BrandRisk.UNCHECKED),
                        brandWords,
                        categories,
                        focus,
                        params,
                        limits,
                        now);
                if (m.inputs().isPresent()) {
                    ScoreModel.SupplierRecord h = suppliers.get(c.supplierId());
                    passed.add(
                            h == null
                                    ? m
                                    : new Measured(
                                            m.candidate(),
                                            Optional.of(m.inputs().orElseThrow().withSupplier(h))));
                } else {
                    filtered++;
                }
            }
        }
        ScoreWeights weights = s.weights();
        String version = weights.version();
        List<Scored> scored = scoreAndSort(passed, weights);
        saveScores(bizDate, version, weights, scored, now);
        return new Counts(all.size(), filtered, scored.size());
    }

    /** 通过硬过滤的候选与其分数。 */
    private record Scored(Measured m, ScoreModel.Score score) {}

    /** 按权重给通过的候选打分，总分倒序、同分按候选 id 排。 */
    private static List<Scored> scoreAndSort(List<Measured> passed, ScoreWeights weights) {
        return passed.stream()
                .map(m -> new Scored(m, ScoreModel.score(m.inputs().orElseThrow(), weights)))
                .sorted(Comparator.comparing((Scored x) -> x.score().total())
                        .reversed()
                        .thenComparingLong(x -> x.m().candidate().id()))
                .toList();
    }

    /** 在一个事务里先删当天 sel_score，再按名次逐条写入（重跑可重复）。 */
    private void saveScores(
            LocalDate bizDate, String version, ScoreWeights weights, List<Scored> scored, LocalDateTime now) {
        tx.executeWithoutResult(st -> {
            repo.deleteScores(bizDate);
            int rank = 1;
            for (Scored x : scored) {
                repo.insertScore(
                        ids.nextId(),
                        x.m().candidate().id(),
                        bizDate,
                        version,
                        x.score().total(),
                        x.score().weighted(),
                        x.score().confidence(),
                        x.m().inputs().orElseThrow().sourceCount(),
                        dimensionsJson(x.score(), weights),
                        rank++,
                        now);
            }
        });
    }

    /**
     * 供应维 v2 的供应商历史（只经 supply 的只读 {@link SourceHealthApi#bySupplier}；设计变更 platform-spi #660）：近 N 天已提交的采购单数达到下限的
     * 供应商才给出缺货率（缺货拒单 ÷ 采购单）与纠纷率（索赔 ÷ 采购单）；查询失败时全部按没有历史计（供应维退回 v1 的两项）。
     */
    Map<Long, ScoreModel.SupplierRecord> supplierRecords(
            List<CandidateRow> all, PipelineSettings s, LocalDateTime now) {
        Set<Long> ids = new java.util.TreeSet<>();
        all.forEach(c -> ids.add(c.supplierId()));
        if (ids.isEmpty()) {
            return Map.of();
        }
        java.time.Instant to = now.toInstant(java.time.ZoneOffset.UTC);
        java.time.Instant from = to.minus(java.time.Duration.ofDays(s.supplierHistoryDays()));
        Map<Long, ScoreModel.SupplierRecord> out = new LinkedHashMap<>();
        try {
            List<Long> list = new ArrayList<>(ids);
            for (int i = 0; i < list.size(); i += SourceHealthApi.MAX_IDS) {
                health.bySupplier(list.subList(i, Math.min(list.size(), i + SourceHealthApi.MAX_IDS)), from, to)
                        .forEach((id, h) -> {
                            if (h.purchaseOrders() >= s.supplierHistoryMinOrders()) {
                                BigDecimal n = BigDecimal.valueOf(h.purchaseOrders());
                                out.put(
                                        id,
                                        new ScoreModel.SupplierRecord(
                                                h.purchaseOrders(),
                                                BigDecimal.valueOf(h.stockouts())
                                                        .divide(n, 4, RoundingMode.HALF_UP),
                                                BigDecimal.valueOf(Math.min(h.claims(), h.purchaseOrders()))
                                                        .divide(n, 4, RoundingMode.HALF_UP)));
                            }
                        });
            }
        } catch (RuntimeException e) {
            log.warn("supplier history unavailable error={}", e.getClass().getSimpleName());
            return Map.of();
        }
        return out;
    }

    // ---------------------------------------------------------------- 主题统计

    /**
     * @param todayStrength 当天信号强度的加权均值
     * @param marketPrice 当天信号里商品观察价的中位数
     */
    record TopicStats(
            BigDecimal todayStrength,
            int todaySignals,
            int sourceCount,
            BigDecimal recentDaily,
            BigDecimal baseDaily,
            int activeDays7,
            Optional<Money> marketPrice) {}

    TopicStats stats(TopicRow topic, LocalDate bizDate, Map<String, BigDecimal> sourceWeights) {
        List<SignalRow> rows = repo.topicSignals(topic.id(), bizDate.minusDays(27), bizDate);
        BigDecimal wSum = BigDecimal.ZERO;
        BigDecimal sSum = BigDecimal.ZERO;
        int today = 0;
        Map<LocalDate, BigDecimal> daily = new TreeMap<>();
        Set<String> sources7 = new LinkedHashSet<>();
        Set<LocalDate> days7 = new LinkedHashSet<>();
        List<BigDecimal> prices = new ArrayList<>();
        LocalDate recentFrom = bizDate.minusDays(6);
        for (SignalRow r : rows) {
            BigDecimal strength = r.strength() == null ? new BigDecimal("0.5") : r.strength();
            daily.merge(r.bizDate(), strength, BigDecimal::add);
            if (!r.bizDate().isBefore(recentFrom)) {
                sources7.add(r.sourceCode());
                days7.add(r.bizDate());
            }
            if (r.bizDate().equals(bizDate)) {
                BigDecimal w = sourceWeights.getOrDefault(r.sourceCode(), BigDecimal.ONE);
                wSum = wSum.add(w);
                sSum = sSum.add(w.multiply(strength));
                today++;
                observedPrice(r.productHintJson()).ifPresent(prices::add);
            }
        }
        BigDecimal mean = wSum.signum() == 0 ? BigDecimal.ZERO : sSum.divide(wSum, 4, RoundingMode.HALF_UP);
        BigDecimal recent = BigDecimal.ZERO;
        BigDecimal base = BigDecimal.ZERO;
        for (Map.Entry<LocalDate, BigDecimal> d : daily.entrySet()) {
            if (d.getKey().isBefore(recentFrom)) {
                base = base.add(d.getValue());
            } else {
                recent = recent.add(d.getValue());
            }
        }
        Optional<Money> market = Optional.empty();
        if (!prices.isEmpty()) {
            prices.sort(Comparator.naturalOrder());
            int n = prices.size();
            BigDecimal median = n % 2 == 1
                    ? prices.get(n / 2)
                    : prices.get(n / 2 - 1)
                            .add(prices.get(n / 2))
                            .divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
            market = Optional.of(Money.of(median, SiteContext.currency()));
        }
        return new TopicStats(
                mean,
                today,
                Math.max(1, sources7.size()),
                recent.divide(BigDecimal.valueOf(7), 4, RoundingMode.HALF_UP),
                base.divide(BigDecimal.valueOf(21), 4, RoundingMode.HALF_UP),
                days7.size(),
                market);
    }

    private Optional<BigDecimal> observedPrice(String productHintJson) {
        if (productHintJson == null || productHintJson.isBlank()) {
            return Optional.empty();
        }
        try {
            String v = json.readTree(productHintJson)
                    .path("observedPrice")
                    .asString("")
                    .strip();
            String[] parts = v.split("\\s+");
            if (parts.length == 2 && "USD".equals(parts[1])) {
                BigDecimal p = new BigDecimal(parts[0]);
                return p.signum() > 0 ? Optional.of(p) : Optional.empty();
            }
        } catch (RuntimeException e) {
            // 格式不对的观察价忽略
        }
        return Optional.empty();
    }

    // ---------------------------------------------------------------- 货源详情、库存、运费

    /** 一个候选从 supply 取到的事实（取不到的项为空）。 */
    record Detail(
            Optional<SourceProductDetail> product,
            Optional<SourceVariantDetail> variant,
            Optional<Long> stock,
            List<QuoteOption> options,
            Optional<QuoteOption> chosen,
            Optional<Integer> fastestQualifyingDays,
            String error) {}

    /**
     * 经 SourceQuoteApi 取一个候选的货源详情、各变体库存，并按传入的目的地试算首选变体的运费。
     * 首选变体 = 库存达到 limits.minStock（selection.stock.min）的最低价变体，都不达标取最低价，同价按外部变体 id；库存查询失败时库存记为未知。
     * 运费方式按价格、时效、编码排序，取时效不超过 selection.delivery.max-days 的最便宜一个，没有就取最便宜的；试算失败只记日志。
     * 取不到货源详情时记其错误码，没有变体时记 NO_VARIANT。
     */
    Detail detail(CandidateRow c, HardFilters.Limits limits, QuoteDestination dest) {
        SourceProductDetail p;
        try {
            p = quotes.product(c.supplierId(), c.extProductId());
        } catch (BizException e) {
            return new Detail(
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    List.of(),
                    Optional.empty(),
                    Optional.empty(),
                    e.code());
        }
        if (p.variants().isEmpty()) {
            return new Detail(
                    Optional.of(p),
                    Optional.empty(),
                    Optional.empty(),
                    List.of(),
                    Optional.empty(),
                    Optional.empty(),
                    "NO_VARIANT");
        }
        Map<String, Long> stock = new HashMap<>();
        boolean stockKnown = true;
        try {
            for (VariantStock v : quotes.stock(
                    c.supplierId(),
                    p.variants().stream().map(SourceVariantDetail::extVariantId).toList())) {
                stock.put(v.extVariantId(), v.available());
            }
        } catch (BizException e) {
            stockKnown = false;
            log.info("selection: stock unavailable for candidate {}: {}", c.id(), e.code());
        }
        List<SourceVariantDetail> byPrice = p.variants().stream()
                .sorted(Comparator.comparing(SourceVariantDetail::cost)
                        .thenComparing(SourceVariantDetail::extVariantId))
                .toList();
        SourceVariantDetail v = byPrice.stream()
                .filter(x -> stock.getOrDefault(x.extVariantId(), 0L) >= limits.minStock())
                .findFirst()
                .orElse(byPrice.getFirst());
        Optional<Long> variantStock =
                stockKnown ? Optional.of(stock.getOrDefault(v.extVariantId(), 0L)) : Optional.empty();
        List<QuoteOption> options = List.of();
        try {
            options = quotes.quote(c.supplierId(), v.extVariantId(), dest);
        } catch (BizException e) {
            log.info("selection: quote unavailable for candidate {}: {}", c.id(), e.code());
        }
        List<QuoteOption> sorted = options.stream()
                .sorted(Comparator.comparing(QuoteOption::cost)
                        .thenComparingInt(QuoteOption::maxDays)
                        .thenComparing(QuoteOption::optionCode))
                .toList();
        Optional<QuoteOption> qualifying = sorted.stream()
                .filter(o -> o.maxDays() <= limits.maxDeliveryDays())
                .findFirst();
        Optional<QuoteOption> chosen = qualifying.or(() -> sorted.stream().findFirst());
        Optional<Integer> fastest = sorted.stream().map(QuoteOption::maxDays).min(Integer::compare);
        return new Detail(Optional.of(p), Optional.of(v), variantStock, sorted, chosen, fastest, null);
    }

    // ---------------------------------------------------------------- 品牌初筛

    private List<String> brandWords() {
        try {
            return catalog.listBrands().stream()
                    .filter(b -> b.status() == null || !"DISABLED".equalsIgnoreCase(b.status()))
                    .map(CatalogAdminApi.BrandView::name)
                    .filter(n -> n != null && !n.isBlank())
                    .sorted()
                    .toList();
        } catch (RuntimeException e) {
            log.warn("selection: brand list unavailable, brand words not checked");
            return List.of();
        }
    }

    /**
     * 一个主题的品牌 / IP 初筛：把各候选标题（优先货源标题，空标题跳过）编号拼成一份，用 LIGHT 档提示词 selection-brand-screen。
     * 按主题、输入哈希与业务日复用 sel_ai_run 里已有的输出；没有才调模型并写一条 sel_ai_run（失败也记，输出为空）。
     * 输出映射为各候选的 NONE / POSSIBLE / LIKELY（其他值为 UNCHECKED），同一候选多条取枚举序靠后的；没有输出或解析失败返回空表。
     */
    Map<Long, BrandRisk> brandScreen(
            TopicRow topic, List<CandidateRow> rows, Map<Long, Detail> details, LocalDate bizDate, LocalDateTime now) {
        StringBuilder titles = new StringBuilder();
        List<Long> order = new ArrayList<>();
        for (CandidateRow c : rows) {
            String t = title(c, details.get(c.id()));
            if (t.isBlank()) {
                continue;
            }
            titles.append(order.size()).append('|').append(t.replace('|', ' ')).append('\n');
            order.add(c.id());
        }
        Map<Long, BrandRisk> out = new HashMap<>();
        if (order.isEmpty()) {
            return out;
        }
        Map<String, String> vars = new TreeMap<>();
        vars.put("titles", titles.toString().strip());
        String hash = SelectionAi.inputHash(BRAND_PROMPT, vars);
        Optional<String> text = repo.latestRun("TOPIC", topic.id(), BRAND_PURPOSE, hash, bizDate)
                .map(AiRunRow::outputJson);
        if (text.isEmpty()) {
            SelectionAi.Reply r = ai.complete(BRAND_PURPOSE, BRAND_PROMPT, vars, BRAND_SCHEMA, "LIGHT", 1024, 0);
            repo.insertAiRun(
                    ids.nextId(),
                    "TOPIC",
                    topic.id(),
                    bizDate,
                    BRAND_PURPOSE,
                    r.model(),
                    BRAND_PROMPT,
                    1,
                    hash,
                    r.outcome(),
                    r.ok() ? r.text() : null,
                    null,
                    null,
                    r.costUsd(),
                    r.callId(),
                    now);
            if (r.ok()) {
                text = Optional.of(r.text());
            }
        }
        if (text.isEmpty()) {
            return out;
        }
        try {
            for (JsonNode n : json.readTree(text.get()).path("results")) {
                int i = n.path("index").asInt(-1);
                if (i < 0 || i >= order.size()) {
                    continue;
                }
                BrandRisk risk = switch (n.path("risk").asString("")) {
                    case "NONE" -> BrandRisk.NONE;
                    case "POSSIBLE" -> BrandRisk.POSSIBLE;
                    case "LIKELY" -> BrandRisk.LIKELY;
                    default -> BrandRisk.UNCHECKED;
                };
                out.merge(order.get(i), risk, (a, b) -> a.ordinal() >= b.ordinal() ? a : b);
            }
        } catch (RuntimeException e) {
            return Map.of();
        }
        return out;
    }

    private static String title(CandidateRow c, Detail d) {
        return d != null
                        && d.product().isPresent()
                        && !d.product().get().title().isBlank()
                ? d.product().get().title()
                : c.title();
    }

    // ---------------------------------------------------------------- 测算与过滤

    /**
     * 对一个候选做测算与硬过滤，结果写回 sel_candidate（变体、成本、建议价、毛利、cost_detail、filter_result 与状态）。
     * 货源详情或首选变体取不到时记 SOURCE_UNAVAILABLE、状态 UNPRICED；否则按 LandedCost 算到手成本、建议价与毛利，
     * 连同类目、品牌词命中、品牌初筛风险、库存、达标时效、重量尺寸交给 HardFilters.check，命中为 FILTERED，通过为 PASSED。
     * 只有 PASSED 返回打分输入，是否在关注类目按 selection.focus-category-ids（为空视为全部在内）。
     */
    Measured measure(
            CandidateRow c,
            TopicRow topic,
            TopicStats stats,
            Detail d,
            BrandRisk brandRisk,
            List<String> brandWords,
            CategoryIndex categories,
            Set<Long> focus,
            LandedCost.Params params,
            HardFilters.Limits limits,
            LocalDateTime now) {
        String title = title(c, d);
        if (d.product().isEmpty() || d.variant().isEmpty()) {
            return markUnpriced(c, d, now);
        }
        SourceVariantDetail v = d.variant().get();
        Money shipping = d.chosen().map(QuoteOption::cost).orElse(Money.zero(SiteContext.currency()));
        LandedCost.Result cost = LandedCost.evaluate(v.cost(), shipping, stats.marketPrice(), params);
        LandedCost.Breakdown b = cost.suggested();
        Optional<CategoryIndex.Info> cat = categories.leaf(topic.platformCategoryId());
        String image = d.product().get().images().isEmpty()
                ? null
                : d.product().get().images().getFirst().toString();
        List<String> wordHits = HardFilters.brandWordHits(title, brandWords);
        HardFilters.Facts facts = facts(d, v, cat, wordHits, brandRisk, cost, limits, title, image);
        HardFilters.Outcome outcome = HardFilters.check(facts, limits);

        ObjectNode detail = costDetail(d, v, cost, stats, brandRisk, wordHits, params);
        ObjectNode fr = filterResult(outcome);

        repo.updateMeasurement(
                c.id(),
                v.extVariantId(),
                image,
                v.cost().amount(),
                shipping.amount(),
                b.landedCost().amount(),
                cost.floorPrice().map(Money::amount).orElse(null),
                b.price().amount(),
                b.marginAmount().amount(),
                b.marginRate(),
                detail.toString(),
                fr.toString(),
                outcome.passed() ? "PASSED" : "FILTERED",
                now);
        if (!outcome.passed()) {
            return new Measured(c, Optional.empty());
        }
        boolean inFocus = focus.isEmpty() || categories.within(topic.platformCategoryId(), focus);
        return new Measured(c, Optional.of(scoreInputs(stats, d, b, params, limits, cat, inFocus, brandRisk)));
    }

    /** 货源详情或首选变体取不到：filter_result 记 SOURCE_UNAVAILABLE，状态 UNPRICED，不给打分输入。 */
    private Measured markUnpriced(CandidateRow c, Detail d, LocalDateTime now) {
        ObjectNode fr = json.createObjectNode();
        fr.put("passed", false);
        fr.putArray("hits").addObject().put("code", SOURCE_UNAVAILABLE).put("detail", String.valueOf(d.error()));
        fr.putArray("notes");
        repo.updateMeasurement(
                c.id(), null, null, null, null, null, null, null, null, null, null, fr.toString(), "UNPRICED", now);
        return new Measured(c, Optional.empty());
    }

    /** 组装硬过滤要检查的事实：类目、品牌词命中与初筛风险、毛利、库存、达标时效、重量尺寸、标题与主图。 */
    private static HardFilters.Facts facts(
            Detail d,
            SourceVariantDetail v,
            Optional<CategoryIndex.Info> cat,
            List<String> wordHits,
            BrandRisk brandRisk,
            LandedCost.Result cost,
            HardFilters.Limits limits,
            String title,
            String image) {
        LandedCost.Breakdown b = cost.suggested();
        return new HardFilters.Facts(
                cat.map(CategoryIndex.Info::ancestors).orElse(Set.of()),
                cat.map(CategoryIndex.Info::restrictedType).orElse(null),
                cat.map(CategoryIndex.Info::flags).orElse(Set.of()),
                wordHits,
                brandRisk,
                cost.meetsFloor(),
                b.marginRate(),
                d.stock(),
                d.chosen().isPresent() && d.chosen().get().maxDays() <= limits.maxDeliveryDays()
                        ? Optional.of(d.chosen().get().maxDays())
                        : Optional.empty(),
                v.weightGrams(),
                v.dimsMm(),
                title,
                image,
                b.price().isPositive(),
                false);
    }

    /** sel_candidate.cost_detail：变体、库存、运费选项、费用拆分、价格上限、市场价、品牌风险与测算参数。 */
    private ObjectNode costDetail(
            Detail d,
            SourceVariantDetail v,
            LandedCost.Result cost,
            TopicStats stats,
            BrandRisk brandRisk,
            List<String> wordHits,
            LandedCost.Params params) {
        LandedCost.Breakdown b = cost.suggested();
        ObjectNode detail = json.createObjectNode();
        detail.put("variantSku", v.sku());
        detail.put("stock", d.stock().map(String::valueOf).orElse(null));
        detail.put("weightGrams", v.weightGrams());
        detail.put("dimsMm", v.dimsMm());
        detail.put("shippingOption", d.chosen().map(QuoteOption::optionCode).orElse(null));
        detail.put("shippingMaxDays", d.chosen().map(QuoteOption::maxDays).orElse(null));
        detail.put("quoteOptions", d.options().size());
        detail.put("paymentFee", b.paymentFee().toPlainString());
        detail.put("returnReserve", b.returnReserve().toPlainString());
        detail.put("cac", b.cac().toPlainString());
        detail.put("ceiling", cost.ceiling().toPlainString());
        detail.put("marketPrice", stats.marketPrice().map(Money::toPlainString).orElse(null));
        detail.put("brandRisk", brandRisk.name());
        ArrayNode hitsWords = detail.putArray("brandWordHits");
        wordHits.forEach(hitsWords::add);
        ObjectNode p = detail.putObject("params");
        p.put("paymentFeeRate", params.paymentFeeRate().toPlainString());
        p.put("paymentFeeFixed", params.paymentFeeFixed().toPlainString());
        p.put("returnReserveRate", params.returnReserveRate().toPlainString());
        p.put("cac", params.cac().toPlainString());
        p.put("marginFloor", params.marginFloor().toPlainString());
        p.put("maxMarkup", params.maxMarkup().toPlainString());
        return detail;
    }

    /** sel_candidate.filter_result：是否通过、命中项（code + detail）与提示。 */
    private ObjectNode filterResult(HardFilters.Outcome outcome) {
        ObjectNode fr = json.createObjectNode();
        fr.put("passed", outcome.passed());
        ArrayNode hits = fr.putArray("hits");
        outcome.hits().forEach(h -> hits.addObject().put("code", h.code()).put("detail", h.detail()));
        ArrayNode notes = fr.putArray("notes");
        outcome.notes().forEach(notes::add);
        return fr;
    }

    /** 通过硬过滤的候选的打分输入：热度、毛利、库存与时效、价格、类目与关注类目、品牌是否未初筛。 */
    private static ScoreModel.Inputs scoreInputs(
            TopicStats stats,
            Detail d,
            LandedCost.Breakdown b,
            LandedCost.Params params,
            HardFilters.Limits limits,
            Optional<CategoryIndex.Info> cat,
            boolean inFocus,
            BrandRisk brandRisk) {
        return new ScoreModel.Inputs(
                stats.todayStrength(),
                stats.todaySignals(),
                stats.sourceCount(),
                stats.recentDaily(),
                stats.baseDaily(),
                stats.activeDays7(),
                b.marginRate(),
                b.marginAmount().amount(),
                params.marginFloor(),
                d.stock().orElse(0L),
                d.chosen().map(QuoteOption::maxDays).orElse(limits.maxDeliveryDays()),
                limits.maxDeliveryDays(),
                List.of(),
                b.price().amount(),
                cat.isPresent(),
                inFocus,
                cat.map(CategoryIndex.Info::flags).orElse(Set.of()),
                brandRisk == BrandRisk.UNCHECKED);
    }

    String dimensionsJson(ScoreModel.Score score, ScoreWeights weights) {
        ArrayNode arr = json.createArrayNode();
        for (ScoreModel.Dimension d : score.dimensions()) {
            ObjectNode o = arr.addObject();
            o.put("code", d.code());
            o.put("score", d.score());
            o.put("weight", weights.weight(d.code()));
            o.put("basisKey", d.basisKey());
            ArrayNode a = o.putArray("basisArgs");
            d.basisArgs().forEach(a::add);
        }
        return arr.toString();
    }
}
