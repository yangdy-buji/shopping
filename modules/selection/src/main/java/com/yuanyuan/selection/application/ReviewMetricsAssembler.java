package com.yuanyuan.selection.application;

import com.yuanyuan.aftersale.api.AftersaleStatsApi;
import com.yuanyuan.aftersale.api.AftersaleStatsApi.OfferAftersale;
import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.api.ProductTrafficApi.OfferChannel;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.ProductAdminView;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.CustomerReviewApi.RatingSummary;
import com.yuanyuan.product.api.MediaView;
import com.yuanyuan.selection.domain.ReviewRules;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.SignalRow;
import com.yuanyuan.supply.api.SourceHealthApi;
import com.yuanyuan.supply.api.SourceHealthApi.OfferSourceHealth;
import com.yuanyuan.trade.api.ProductSalesQueryApi;
import com.yuanyuan.trade.api.ProductSalesQueryApi.OfferSales;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 复盘卡片的指标（选品页「上架后复盘」指标表；平台 SPI 计划 X4 步骤 1；设计变更 platform-spi #665）。**全部经各模块 api，不查别的模块的表**：
 * 销量 / 销售额 / 优惠分摊（trade {@link ProductSalesQueryApi}）、退货 / 未收到货 / 纠纷 / 退款（aftersale {@link AftersaleStatsApi}）、
 * 可售数 / 缺货 / 成本变化 / 索赔 / 采购实付（supply {@link SourceHealthApi}）、渠道与帖子、商品短链点击（analytics {@link ProductTrafficApi}）、
 * 评分（{@link CustomerReviewApi#summaries} 按款）、商品标题与图片（{@link CatalogAdminApi#getProduct}）、热度走势（selection 自己的信号）。
 * 实际毛利 = 销售额 − 优惠分摊 − 采购实付（待定 X4-2 推荐口径）。按商品的曝光、详情页访问与加购暂不可得（分析漏斗只到全站），为空并标注。
 * 某个来源取不到时该部分为空，卡片照常生成并在 notes 里标注。
 */
@Component
class ReviewMetricsAssembler {

    private static final Logger log = LoggerFactory.getLogger(ReviewMetricsAssembler.class);

    static final String FUNNEL_NOTE = "SELECTION_REVIEW_NOTE.FUNNEL_BY_PRODUCT_UNAVAILABLE";
    static final String RATING_NOTE = "SELECTION_REVIEW_NOTE.RATING_FAMILY_LEVEL";

    private final ProductSalesQueryApi sales;
    private final AftersaleStatsApi aftersale;
    private final SourceHealthApi health;
    private final ProductTrafficApi traffic;
    private final CustomerReviewApi ratings;
    private final CatalogAdminApi catalog;
    private final PipelineRepository pipeline;
    private final JsonMapper json = JsonMapper.builder().build();

    ReviewMetricsAssembler(
            ProductSalesQueryApi sales,
            AftersaleStatsApi aftersale,
            SourceHealthApi health,
            ProductTrafficApi traffic,
            CustomerReviewApi ratings,
            CatalogAdminApi catalog,
            PipelineRepository pipeline) {
        this.sales = sales;
        this.aftersale = aftersale;
        this.health = health;
        this.traffic = traffic;
        this.ratings = ratings;
        this.catalog = catalog;
        this.pipeline = pipeline;
    }

    /** 商品当前的标题、主图、全部图片与款 id（取不到为空）。 */
    record ProductFacts(long familyId, String title, String mainImage, List<String> images) {}

    /** 一个渠道（来源四元组）的归因订单。 */
    record Channel(String source, String medium, String campaign, String content, BigDecimal orders, Money revenue) {}

    /**
     * 卡片指标（数字都由代码算出）。
     *
     * @param exposure 按商品的曝光或详情页访问（暂不可得，恒为空）
     * @param disputes 售后纠纷 + 拒付
     * @param margin 实际毛利（销售额 − 优惠分摊 − 采购实付；trade 或 supply 取不到为空）
     */
    record Metrics(
            Instant from,
            Instant to,
            OfferSales sales,
            OfferAftersale aftersale,
            OfferSourceHealth supply,
            List<Channel> channels,
            long clicks,
            Long exposure,
            Optional<RatingSummary> rating,
            Optional<ProductFacts> product,
            ReviewRules.Trend trend,
            BigDecimal recentDaily,
            BigDecimal baseDaily,
            Money margin,
            List<String> unavailable) {

        long orders() {
            return sales == null ? 0 : sales.orders();
        }

        long units() {
            return sales == null ? 0 : sales.units();
        }

        long returns() {
            return aftersale == null ? 0 : aftersale.returns();
        }

        long disputes() {
            return (aftersale == null ? 0 : aftersale.disputes()) + (sales == null ? 0 : sales.chargebacks());
        }
    }

    Optional<ProductFacts> product(long productId) {
        try {
            ProductAdminView p = catalog.getProduct(productId);
            Set<String> images = new LinkedHashSet<>();
            if (p.mainImage() != null && !p.mainImage().isBlank()) {
                images.add(p.mainImage());
            }
            if (p.media() != null) {
                for (MediaView m : p.media()) {
                    if (m.url() != null
                            && !m.url().isBlank()
                            && (m.mediaType() == null || "IMAGE".equalsIgnoreCase(m.mediaType()))) {
                        images.add(m.url());
                    }
                }
            }
            return Optional.of(new ProductFacts(p.familyId(), p.title(), p.mainImage(), List.copyOf(images)));
        } catch (RuntimeException e) {
            log.warn(
                    "review product facts unavailable product={} error={}",
                    productId,
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    Metrics assemble(long offerId, long productId, long topicId, Instant from, Instant to, LocalDate today) {
        List<String> unavailable = new ArrayList<>();
        List<Long> offers = List.of(offerId);
        OfferSales s = call("trade", unavailable, () -> sales.salesByOffer(offers, from, to))
                .map(m -> m.getOrDefault(offerId, emptySales()))
                .orElse(null);
        OfferAftersale a = call("aftersale", unavailable, () -> aftersale.byOffer(offers, from, to))
                .map(m -> m.getOrDefault(
                        offerId, new OfferAftersale(0, 0, 0, 0, Money.of("0.00", SiteContext.currency()))))
                .orElse(null);
        OfferSourceHealth h = call("supply", unavailable, () -> health.byOffer(offers, from, to))
                .map(m -> m.get(offerId))
                .orElse(null);
        List<Channel> channels = call("analytics", unavailable, () -> traffic.channelsByOffers(offers, from, to))
                .map(list -> list.stream()
                        .map((OfferChannel c) ->
                                new Channel(c.source(), c.medium(), c.campaign(), c.content(), c.orders(), c.revenue()))
                        .toList())
                .orElse(List.of());
        Optional<ProductFacts> p = product(productId);
        if (p.isEmpty()) {
            unavailable.add("product");
        }
        long clicks = p.flatMap(f -> call(
                        "analytics",
                        unavailable,
                        () -> traffic.shortLinkClicksForFamilies(List.of(f.familyId()), from, to)))
                .map(m -> m.values().stream().mapToLong(Long::longValue).sum())
                .orElse(0L);
        Optional<RatingSummary> rating =
                p.flatMap(f -> call("review", unavailable, () -> ratings.summaries(List.of(f.familyId())))
                        .map(m -> m.get(f.familyId())));

        BigDecimal[] daily = trend(topicId, today);
        Money margin =
                s == null || h == null ? null : s.revenue().minus(s.discount()).minus(h.purchasePaid());
        return new Metrics(
                from,
                to,
                s,
                a,
                h,
                channels,
                clicks,
                null,
                rating,
                p,
                ReviewRules.Trend.of(daily[0], daily[1]),
                daily[0],
                daily[1],
                margin,
                List.copyOf(new LinkedHashSet<>(unavailable)));
    }

    /** 主题近 7 天与之前 21 天的日均信号强度（selection 自己的信号序列，热度来源 SPI ⑧ 复盘调 series 的落库结果）。 */
    BigDecimal[] trend(long topicId, LocalDate today) {
        List<SignalRow> rows = pipeline.topicSignals(topicId, today.minusDays(27), today);
        Map<LocalDate, BigDecimal> byDay = new TreeMap<>();
        for (SignalRow r : rows) {
            byDay.merge(r.bizDate(), r.strength() == null ? new BigDecimal("0.5") : r.strength(), BigDecimal::add);
        }
        LocalDate recentFrom = today.minusDays(6);
        BigDecimal recent = BigDecimal.ZERO;
        BigDecimal base = BigDecimal.ZERO;
        for (Map.Entry<LocalDate, BigDecimal> e : byDay.entrySet()) {
            if (e.getKey().isBefore(recentFrom)) {
                base = base.add(e.getValue());
            } else {
                recent = recent.add(e.getValue());
            }
        }
        return new BigDecimal[] {
            recent.divide(BigDecimal.valueOf(7), 4, RoundingMode.HALF_UP),
            base.divide(BigDecimal.valueOf(21), 4, RoundingMode.HALF_UP)
        };
    }

    /** 卡片 metrics 列的 JSON（数字与口径；不含个人信息）。 */
    String toJson(
            Metrics m,
            ReviewRules.Expectation expectation,
            int windowDays,
            ReviewRules.Verdict verdict,
            int oosDays,
            Optional<BigDecimal> peerMedianUnits,
            int peerCount) {
        ObjectNode root = json.createObjectNode();
        ObjectNode w = root.putObject("window");
        w.put("from", m.from().toString());
        w.put("to", m.to().toString());
        w.put("days", windowDays);

        putSales(root, m);
        putTraffic(root, m);
        putAftersale(root, m);
        putRating(root, m);
        putSupply(root, m, oosDays);

        ObjectNode trend = root.putObject("trend");
        trend.put("direction", m.trend().name());
        trend.put("recentDaily", m.recentDaily().toPlainString());
        trend.put("baseDaily", m.baseDaily().toPlainString());

        putExpectation(root, expectation, windowDays, verdict);

        ObjectNode peers = root.putObject("peers");
        peers.put("count", peerCount);
        peers.put("medianUnits", peerMedianUnits.map(BigDecimal::toPlainString).orElse(null));

        ArrayNode notes = root.putArray("unavailable");
        m.unavailable().forEach(notes::add);
        return root.toString();
    }

    /** sales 与 margin 两节：交易口径的单量、件数、金额，实际毛利与毛利率。 */
    private static void putSales(ObjectNode root, Metrics m) {
        ObjectNode sales = root.putObject("sales");
        sales.put("source", "trade");
        if (m.sales() != null) {
            sales.put("orders", m.sales().orders());
            sales.put("units", m.sales().units());
            sales.put("revenue", m.sales().revenue().toPlainString());
            sales.put("discount", m.sales().discount().toPlainString());
            sales.put("refunded", m.sales().refunded().toPlainString());
            sales.put("chargebacks", m.sales().chargebacks());
        }
        ObjectNode margin = root.putObject("margin");
        margin.put("basis", "revenue - discount - purchasePaid");
        margin.put("amount", m.margin() == null ? null : m.margin().toPlainString());
        if (m.margin() != null && m.sales() != null && m.sales().revenue().isPositive()) {
            margin.put(
                    "rate",
                    m.margin()
                            .amount()
                            .divide(m.sales().revenue().amount(), 4, RoundingMode.HALF_UP)
                            .toPlainString());
        }
    }

    /** traffic 与 channels 两节：短链点击（漏斗不可得）与按渠道的单量、金额。 */
    private static void putTraffic(ObjectNode root, Metrics m) {
        ObjectNode traffic = root.putObject("traffic");
        traffic.put("clicks", m.clicks());
        traffic.putNull("exposure");
        traffic.putNull("detailViews");
        traffic.putNull("addToCart");
        traffic.putNull("conversion");
        traffic.put("funnelAvailable", false);
        traffic.put("note", FUNNEL_NOTE);
        ArrayNode channels = root.putArray("channels");
        for (Channel c : m.channels()) {
            ObjectNode n = channels.addObject();
            n.put("source", c.source());
            n.put("medium", c.medium());
            n.put("campaign", c.campaign());
            n.put("content", c.content());
            n.put("postVariant", c.content() != null && c.content().startsWith("pv_"));
            n.put(
                    "orders",
                    c.orders() == null ? "0" : c.orders().stripTrailingZeros().toPlainString());
            n.put("revenue", c.revenue() == null ? "0.00" : c.revenue().toPlainString());
        }
    }

    /** aftersale 一节：售后、退货、未收到、纠纷与退款，退货率与纠纷率。 */
    private static void putAftersale(ObjectNode root, Metrics m) {
        ObjectNode as = root.putObject("aftersale");
        as.put("source", "aftersale");
        if (m.aftersale() != null) {
            as.put("aftersales", m.aftersale().aftersales());
            as.put("returns", m.aftersale().returns());
            as.put("notReceived", m.aftersale().notReceived());
            as.put("disputes", m.aftersale().disputes());
            as.put("refunded", m.aftersale().refunded().toPlainString());
        }
        as.put("returnRate", ReviewRules.rate(m.returns(), m.orders()).toPlainString());
        as.put("disputeRate", ReviewRules.rate(m.disputes(), m.orders()).toPlainString());
    }

    /** rating 一节：按款的评分均值与条数。 */
    private static void putRating(ObjectNode root, Metrics m) {
        ObjectNode rating = root.putObject("rating");
        rating.put("note", RATING_NOTE);
        m.rating().ifPresent(r -> {
            rating.put("average", r.average() == null ? null : r.average().toPlainString());
            rating.put("count", r.count());
        });
    }

    /** supply 一节：货源可售、采购、缺货、索赔、采购实付、成本变化与缺货天数。 */
    private static void putSupply(ObjectNode root, Metrics m, int oosDays) {
        ObjectNode supply = root.putObject("supply");
        supply.put("source", "supply");
        if (m.supply() != null) {
            supply.put("available", m.supply().available());
            supply.put("stockKnown", m.supply().stockKnown());
            supply.put("purchaseOrders", m.supply().purchaseOrders());
            supply.put("stockouts", m.supply().stockouts());
            supply.put("claims", m.supply().claims());
            supply.put("purchasePaid", m.supply().purchasePaid().toPlainString());
            supply.put("purchaseUnits", m.supply().purchaseUnits());
            supply.put(
                    "costChangeRatio",
                    m.supply().costChangeRatio() == null
                            ? null
                            : m.supply().costChangeRatio().toPlainString());
        }
        supply.put("oosDays", oosDays);
    }

    /** expectation 一节：预期销量与转化（含按窗口折算）和对比结论。 */
    private static void putExpectation(
            ObjectNode root, ReviewRules.Expectation expectation, int windowDays, ReviewRules.Verdict verdict) {
        ObjectNode exp = root.putObject("expectation");
        if (expectation != null) {
            exp.put("sales30dLow", expectation.unitsLow().toPlainString());
            exp.put("sales30dHigh", expectation.unitsHigh().toPlainString());
            exp.put("conversionLow", expectation.conversionLow().toPlainString());
            exp.put("conversionHigh", expectation.conversionHigh().toPlainString());
            exp.put("windowLow", expectation.lowFor(windowDays).toPlainString());
            exp.put("windowHigh", expectation.highFor(windowDays).toPlainString());
        }
        exp.put("verdict", verdict.name());
    }

    /** 同类对照：其他选品商品同周期卡片的销量中位数。 */
    Optional<BigDecimal> medianUnits(List<String> peerMetricsJson) {
        List<BigDecimal> units = new ArrayList<>();
        for (String s : peerMetricsJson) {
            try {
                var n = json.readTree(s).path("sales").path("units");
                if (n.isNumber()) {
                    units.add(n.decimalValue());
                }
            } catch (RuntimeException e) {
                // 坏行忽略
            }
        }
        if (units.isEmpty()) {
            return Optional.empty();
        }
        units.sort(BigDecimal::compareTo);
        int k = units.size();
        return Optional.of(
                k % 2 == 1
                        ? units.get(k / 2)
                        : units.get(k / 2 - 1)
                                .add(units.get(k / 2))
                                .divide(BigDecimal.valueOf(2), 1, RoundingMode.HALF_UP));
    }

    private static OfferSales emptySales() {
        return new OfferSales(
                0,
                0,
                Money.of("0.00", SiteContext.currency()),
                Money.of("0.00", SiteContext.currency()),
                Money.of("0.00", SiteContext.currency()),
                0);
    }

    private <T> Optional<T> call(String source, List<String> unavailable, java.util.function.Supplier<T> f) {
        try {
            return Optional.ofNullable(f.get());
        } catch (RuntimeException e) {
            log.warn(
                    "review metrics source unavailable source={} error={}",
                    source,
                    e.getClass().getSimpleName());
            unavailable.add(source);
            return Optional.empty();
        }
    }
}
