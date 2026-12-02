package com.yuanyuan.agent.application.patrol;

import com.yuanyuan.aftersale.api.AftersaleStatsApi;
import com.yuanyuan.agent.api.ActionPolicyAdminApi;
import com.yuanyuan.agent.domain.DigestNumbers;
import com.yuanyuan.agent.domain.PatrolFinding;
import com.yuanyuan.agent.infrastructure.PatrolRepository;
import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.api.ProductTrafficApi.ProductOrders;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.OpsCaseApi.CaseQueueQuery;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockManageApi.StockListQuery;
import com.yuanyuan.inventory.api.StockManageApi.StockRowView;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.SourceHealthApi;
import com.yuanyuan.supply.api.SourceHealthApi.OfferSourceHealth;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.trade.api.OpsOrderApi.OpsOrderQuery;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.SellerOrderRowView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 巡检规则（平台 SPI 计划 AI1 第二批步骤 5；AI 自动化页「主动巡检」六类）。数字全部来自各模块只读接口，阈值在 sys_config {@code agent.patrol.*}：
 *
 * <ul>
 *   <li>OVERDUE：{@link ShipOverdue}（待发货且超过承诺发货时间，没有承诺时间的按付款后 {@code ship-overdue-hours}，缺省 48 小时）、
 *       {@link CaseSlaBreached}（工单已超时）；
 *   <li>MARGIN：{@link LowMargin}（近 30 天采购实付单价算出的毛利率低于 {@code selection.margin.floor}，建议动作 {@code pricing.follow-cost}，
 *       新价 = 达到底线所需的价，截到 +{@code maxPctPerChange}）、{@link CostRising}（首选货源近 30 天成本涨幅 ≥ {@code cost-rise-ratio}，缺省 10%）；
 *   <li>STOCK：{@link LowStockBestseller}（低于预警阈值且近 7 天订单 ≥ {@code bestseller-orders}，缺省 3）、{@link LongOutOfStock}（无货超过
 *       {@code out-of-stock-days}，缺省 14 天）；
 *   <li>AFTERSALE：{@link ReturnRateHigh}（近 30 天订单 ≥ {@code return-min-orders}（10）且退货退款率 ≥ {@code return-rate}（15%））；
 *   <li>SPEND：{@link AiSpendSpike}（昨天的 AI 花费 ≥ 前 7 天日均 × {@code ai-spend-ratio}（2）且 ≥ {@code ai-spend-min-usd}（5 美元））。
 * </ul>
 *
 * 「有流量没转化 / 转化突降」没有做：没有按商品的访问数据（K2 漏斗只到全站、短链点击按款，X4 #673 ③），等按商品的流量数据接入后补（platform-spi #586）。
 * 「差评率异常」：评价按款汇总、没有按时间的差评数，本批不做。
 */
final class PatrolRules {

    static final long SELLER = 1L;
    static final int PAGE = 200;

    private PatrolRules() {}

    static BigDecimal decimal(SysConfig c, String key, String dflt) {
        return new BigDecimal(c.getString(key, dflt).strip());
    }

    // ---------------------------------------------------------------- OVERDUE

    @Component
    static class ShipOverdue implements PatrolRule {

        private final OpsOrderApi orders;
        private final SysConfig config;

        ShipOverdue(OpsOrderApi orders, SysConfig config) {
            this.orders = orders;
            this.config = config;
        }

        @Override
        public String code() {
            return "SHIP_OVERDUE";
        }

        @Override
        public String name() {
            return "超时未发货的订单";
        }

        @Override
        public String family() {
            return "OVERDUE";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            int hours = config.getInt("agent.patrol.ship-overdue-hours", 48);
            List<PatrolFinding> out = new ArrayList<>();
            for (SellerOrderRowView o : orders.search(new OpsOrderQuery(
                            null, null, null, null, Set.of(OrderStatus.WAIT_SHIP), null, now, new PageQuery(1, PAGE)))
                    .items()) {
                Instant due = o.promisedShipBy() != null
                        ? o.promisedShipBy()
                        : o.paidAt() == null ? null : o.paidAt().plus(Duration.ofHours(hours));
                if (due == null || !due.isBefore(now)) {
                    continue;
                }
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("orderNo", o.orderNo());
                facts.put("paidAt", String.valueOf(o.paidAt()));
                facts.put("shipBy", String.valueOf(due));
                facts.put(
                        "hoursOverdue",
                        String.valueOf(Duration.between(due, now).toHours()));
                out.add(new PatrolFinding(
                        code(), "order:" + o.orderNo(), "Order not shipped past its ship-by time", facts, null, null));
            }
            return out;
        }
    }

    @Component
    static class CaseSlaBreached implements PatrolRule {

        private final OpsCaseApi cases;

        CaseSlaBreached(OpsCaseApi cases) {
            this.cases = cases;
        }

        @Override
        public String code() {
            return "CASE_SLA_BREACHED";
        }

        @Override
        public String name() {
            return "超时未处理的工单";
        }

        @Override
        public String family() {
            return "OVERDUE";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            List<PatrolFinding> out = new ArrayList<>();
            for (CaseSummaryView c : cases.queue(
                            new CaseQueueQuery(null, null, null, null, "BREACHED", null, new PageQuery(1, PAGE)))
                    .items()) {
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("caseNo", c.caseNo());
                facts.put("type", String.valueOf(c.type()));
                facts.put("status", String.valueOf(c.status()));
                facts.put("resolveBy", String.valueOf(c.slaResolveAt()));
                facts.put("assigned", String.valueOf(c.assigneeId() != null));
                out.add(new PatrolFinding(
                        code(), "case:" + c.caseNo(), "Customer case past its SLA", facts, null, null));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- MARGIN

    /** 启用中的绑定的 offer 与近 30 天货源健康（采购实付、成本变化）。 */
    @Component
    static class SourceData {

        private final BindingApi bindings;
        private final SourceHealthApi health;
        private final PriceSellerApi prices;

        SourceData(BindingApi bindings, SourceHealthApi health, PriceSellerApi prices) {
            this.bindings = bindings;
            this.health = health;
            this.prices = prices;
        }

        Map<Long, OfferSourceHealth> health(Instant now) {
            List<Long> offers = bindings.list(null, true, SourceHealthApi.MAX_IDS).stream()
                    .map(BindingApi.BindingView::offerId)
                    .distinct()
                    .limit(SourceHealthApi.MAX_IDS)
                    .toList();
            return offers.isEmpty() ? Map.of() : health.byOffer(offers, now.minus(Duration.ofDays(30)), now);
        }

        Optional<BigDecimal> price(long offerId) {
            try {
                return prices.getOfferPrices(SELLER, offerId).lines().stream()
                        .filter(l -> l.type() == PriceType.REGULAR && "ACTIVE".equals(l.status()))
                        .map(l -> l.amount().amount())
                        .findFirst();
            } catch (BizException e) {
                return Optional.empty();
            }
        }
    }

    @Component
    static class LowMargin implements PatrolRule {

        private final SourceData data;
        private final SysConfig config;
        private final ActionPolicyAdminApi policies;

        LowMargin(SourceData data, SysConfig config, ActionPolicyAdminApi policies) {
            this.data = data;
            this.config = config;
            this.policies = policies;
        }

        @Override
        public String code() {
            return "LOW_MARGIN";
        }

        @Override
        public String name() {
            return "毛利低于底线的商品";
        }

        @Override
        public String family() {
            return "MARGIN";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            BigDecimal floor = decimal(config, "selection.margin.floor", "0.30");
            BigDecimal maxPct = policies.effectiveLimits("pricing.follow-cost", SiteIdentity.self())
                    .getOrDefault("maxPctPerChange", new BigDecimal("0.05"));
            List<PatrolFinding> out = new ArrayList<>();
            for (Map.Entry<Long, OfferSourceHealth> e : data.health(now).entrySet()) {
                OfferSourceHealth h = e.getValue();
                if (h.purchaseUnits() <= 0 || h.purchasePaid() == null) {
                    continue;
                }
                BigDecimal cost = h.purchasePaid()
                        .amount()
                        .divide(BigDecimal.valueOf(h.purchaseUnits()), 2, RoundingMode.HALF_UP);
                Optional<BigDecimal> price = data.price(e.getKey());
                if (price.isEmpty() || price.get().signum() <= 0) {
                    continue;
                }
                BigDecimal margin = price.get().subtract(cost).divide(price.get(), 4, RoundingMode.HALF_UP);
                if (margin.compareTo(floor) >= 0) {
                    continue;
                }
                BigDecimal needed = cost.divide(BigDecimal.ONE.subtract(floor), 2, RoundingMode.UP);
                BigDecimal capped =
                        price.get().multiply(BigDecimal.ONE.add(maxPct)).setScale(2, RoundingMode.DOWN);
                BigDecimal newPrice = needed.min(capped);
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("offerId", String.valueOf(e.getKey()));
                facts.put("price", DigestNumbers.money(Money.of(price.get(), SiteContext.currency())));
                facts.put("unitCost30d", DigestNumbers.money(Money.of(cost, SiteContext.currency())));
                facts.put("margin", DigestNumbers.percent(margin));
                facts.put("floor", DigestNumbers.percent(floor));
                facts.put("suggestedPrice", DigestNumbers.money(Money.of(newPrice, SiteContext.currency())));
                Map<String, Object> suggested = new LinkedHashMap<>();
                suggested.put("offerId", e.getKey());
                suggested.put("currentPrice", price.get());
                suggested.put("newPrice", newPrice);
                suggested.put("oldCost", cost);
                suggested.put("newCost", cost);
                out.add(new PatrolFinding(
                        code(),
                        "offer:" + e.getKey(),
                        "Margin below the floor",
                        facts,
                        newPrice.compareTo(price.get()) > 0 ? "pricing.follow-cost" : null,
                        newPrice.compareTo(price.get()) > 0 ? suggested : null));
            }
            return out;
        }
    }

    @Component
    static class CostRising implements PatrolRule {

        private final SourceData data;
        private final SysConfig config;

        CostRising(SourceData data, SysConfig config) {
            this.data = data;
            this.config = config;
        }

        @Override
        public String code() {
            return "COST_RISING";
        }

        @Override
        public String name() {
            return "成本持续上涨的货源";
        }

        @Override
        public String family() {
            return "MARGIN";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            BigDecimal threshold = decimal(config, "agent.patrol.cost-rise-ratio", "0.10");
            List<PatrolFinding> out = new ArrayList<>();
            for (Map.Entry<Long, OfferSourceHealth> e : data.health(now).entrySet()) {
                BigDecimal r = e.getValue().costChangeRatio();
                if (r == null || r.compareTo(threshold) < 0) {
                    continue;
                }
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("offerId", String.valueOf(e.getKey()));
                facts.put("costChange30d", DigestNumbers.percent(r));
                out.add(new PatrolFinding(
                        code(), "offer:" + e.getKey(), "Supplier cost keeps rising", facts, null, null));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- STOCK

    @Component
    static class LowStockBestseller implements PatrolRule {

        private final StockManageApi stock;
        private final ProductTrafficApi traffic;
        private final SysConfig config;

        LowStockBestseller(StockManageApi stock, ProductTrafficApi traffic, SysConfig config) {
            this.stock = stock;
            this.traffic = traffic;
            this.config = config;
        }

        @Override
        public String code() {
            return "LOW_STOCK_BESTSELLER";
        }

        @Override
        public String name() {
            return "库存即将耗尽的畅销品";
        }

        @Override
        public String family() {
            return "STOCK";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            int min = config.getInt("agent.patrol.bestseller-orders", 3);
            Map<Long, Long> orders =
                    traffic.ordersByProduct(now.minus(Duration.ofDays(7)), now, ProductTrafficApi.MAX_LIMIT).stream()
                            .collect(Collectors.toMap(ProductOrders::productId, ProductOrders::orders, Long::sum));
            List<PatrolFinding> out = new ArrayList<>();
            for (StockRowView s : stock.listStock(
                            new StockListQuery(SELLER, null, null, true, null, new PageQuery(1, PAGE)))
                    .items()) {
                long o = orders.getOrDefault(s.productId(), 0L);
                if (!s.lowStock() || o < min) {
                    continue;
                }
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("offerId", String.valueOf(s.offerId()));
                facts.put("warehouse", s.warehouseCode());
                facts.put("available", s.available().stripTrailingZeros().toPlainString());
                facts.put("orders7d", String.valueOf(o));
                out.add(new PatrolFinding(
                        code(),
                        "offer:" + s.offerId() + "@" + s.warehouseId(),
                        "Bestseller running low on stock",
                        facts,
                        null,
                        null));
            }
            return out;
        }
    }

    @Component
    static class LongOutOfStock implements PatrolRule {

        private final StockManageApi stock;
        private final SysConfig config;

        LongOutOfStock(StockManageApi stock, SysConfig config) {
            this.stock = stock;
            this.config = config;
        }

        @Override
        public String code() {
            return "LONG_OUT_OF_STOCK";
        }

        @Override
        public String name() {
            return "长期缺货的商品";
        }

        @Override
        public String family() {
            return "STOCK";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            int days = config.getInt("agent.patrol.out-of-stock-days", 14);
            Instant before = now.minus(Duration.ofDays(days));
            List<PatrolFinding> out = new ArrayList<>();
            for (StockRowView s : stock.listStock(
                            new StockListQuery(SELLER, null, null, null, null, new PageQuery(1, PAGE)))
                    .items()) {
                if (s.inStock() || s.updatedAt() == null || s.updatedAt().isAfter(before)) {
                    continue;
                }
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("offerId", String.valueOf(s.offerId()));
                facts.put("warehouse", s.warehouseCode());
                facts.put("outOfStockSince", String.valueOf(s.updatedAt()));
                out.add(new PatrolFinding(
                        code(),
                        "offer:" + s.offerId() + "@" + s.warehouseId(),
                        "Out of stock for a long time",
                        facts,
                        null,
                        null));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- AFTERSALE

    @Component
    static class ReturnRateHigh implements PatrolRule {

        private final ProductTrafficApi traffic;
        private final StockManageApi stock;
        private final AftersaleStatsApi aftersale;
        private final SysConfig config;

        ReturnRateHigh(ProductTrafficApi traffic, StockManageApi stock, AftersaleStatsApi aftersale, SysConfig config) {
            this.traffic = traffic;
            this.stock = stock;
            this.aftersale = aftersale;
            this.config = config;
        }

        @Override
        public String code() {
            return "RETURN_RATE_HIGH";
        }

        @Override
        public String name() {
            return "退货率异常的商品";
        }

        @Override
        public String family() {
            return "AFTERSALE";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            int minOrders = config.getInt("agent.patrol.return-min-orders", 10);
            BigDecimal threshold = decimal(config, "agent.patrol.return-rate", "0.15");
            Instant from = now.minus(Duration.ofDays(30));
            Map<Long, Long> orders = traffic.ordersByProduct(from, now, ProductTrafficApi.MAX_LIMIT).stream()
                    .filter(p -> p.orders() >= minOrders)
                    .collect(Collectors.toMap(ProductOrders::productId, ProductOrders::orders, Long::sum));
            if (orders.isEmpty()) {
                return List.of();
            }
            Map<Long, Long> offerToProduct = new LinkedHashMap<>();
            for (StockRowView s : stock.listStock(
                            new StockListQuery(SELLER, null, null, null, null, new PageQuery(1, PAGE)))
                    .items()) {
                if (orders.containsKey(s.productId())) {
                    offerToProduct.putIfAbsent(s.offerId(), s.productId());
                }
            }
            if (offerToProduct.isEmpty()) {
                return List.of();
            }
            Map<Long, Long> returns = new LinkedHashMap<>();
            aftersale
                    .byOffer(
                            offerToProduct.keySet().stream()
                                    .limit(AftersaleStatsApi.MAX_OFFERS)
                                    .toList(),
                            from,
                            now)
                    .forEach((offer, a) -> returns.merge(offerToProduct.get(offer), a.returns(), Long::sum));
            List<PatrolFinding> out = new ArrayList<>();
            for (Map.Entry<Long, Long> e : returns.entrySet()) {
                long o = orders.getOrDefault(e.getKey(), 0L);
                if (o == 0) {
                    continue;
                }
                BigDecimal rate =
                        BigDecimal.valueOf(e.getValue()).divide(BigDecimal.valueOf(o), 4, RoundingMode.HALF_UP);
                if (rate.compareTo(threshold) < 0) {
                    continue;
                }
                Map<String, String> facts = new LinkedHashMap<>();
                facts.put("productId", String.valueOf(e.getKey()));
                facts.put("orders30d", String.valueOf(o));
                facts.put("returns30d", String.valueOf(e.getValue()));
                facts.put("returnRate", DigestNumbers.percent(rate));
                out.add(new PatrolFinding(
                        code(), "product:" + e.getKey(), "Return rate above normal", facts, null, null));
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- SPEND

    @Component
    static class AiSpendSpike implements PatrolRule {

        private final PatrolRepository repo;
        private final SysConfig config;

        AiSpendSpike(PatrolRepository repo, SysConfig config) {
            this.repo = repo;
            this.config = config;
        }

        @Override
        public String code() {
            return "AI_SPEND_SPIKE";
        }

        @Override
        public String name() {
            return "花费异常的外部服务（AI）";
        }

        @Override
        public String family() {
            return "SPEND";
        }

        @Override
        public List<PatrolFinding> find(Instant now) {
            ZoneId la = ZoneId.of("America/Los_Angeles");
            LocalDate today = LocalDate.ofInstant(now, la);
            LocalDateTime yStart = utc(today.minusDays(1), la);
            LocalDateTime yEnd = utc(today, la);
            BigDecimal yesterday = repo.aiCost(yStart, yEnd);
            BigDecimal week = repo.aiCost(utc(today.minusDays(8), la), yStart);
            BigDecimal avg = week.divide(BigDecimal.valueOf(7), 6, RoundingMode.HALF_UP);
            BigDecimal ratio = decimal(config, "agent.patrol.ai-spend-ratio", "2");
            BigDecimal min = decimal(config, "agent.patrol.ai-spend-min-usd", "5");
            if (yesterday.compareTo(min) < 0 || yesterday.compareTo(avg.multiply(ratio)) < 0) {
                return List.of();
            }
            Map<String, String> facts = new LinkedHashMap<>();
            facts.put("day", String.valueOf(today.minusDays(1)));
            facts.put(
                    "aiCost",
                    DigestNumbers.money(Money.of(yesterday.setScale(2, RoundingMode.HALF_UP), SiteContext.currency())));
            facts.put(
                    "dailyAverage7d",
                    DigestNumbers.money(Money.of(avg.setScale(2, RoundingMode.HALF_UP), SiteContext.currency())));
            return List.of(new PatrolFinding(
                    code(), "ai-spend:" + today.minusDays(1), "AI spend spiked yesterday", facts, null, null));
        }

        private static LocalDateTime utc(LocalDate day, ZoneId zone) {
            return day.atStartOfDay(zone).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }
    }
}
