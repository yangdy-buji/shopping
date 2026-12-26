package com.yuanyuan.report.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.report.api.OpsDashboardApi;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.DailyAggregates;
import com.yuanyuan.report.domain.DailyAggregates.Increment;
import com.yuanyuan.report.infrastructure.DailyAggregateMapper;
import com.yuanyuan.report.infrastructure.readonly.DashboardQueries;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 经营汇总（通知与统计 §7：OrderPaid / AftersaleRefunded → report_daily_seller_category；累加幂等用公共 consumed_event，
 * listener_id = report.daily-aggregate，与累加同一事务；变更 iteration-4 #387）与工作台指标查询（OpsDashboardApi）。
 * 测试单（plat.test）单独累计，查询缺省不含（变更 iteration-5 #1056）。
 * 类目经只读例外按 product.category_id 归集（事件不带类目）；业务日按站点业务日时区（付款按 paidAt，退款按事件时间）。
 */
@Service
class DailyAggregateService implements OpsDashboardApi {

    static final String LISTENER = "report.daily-aggregate";

    private final DailyAggregateMapper mapper;
    private final DashboardQueries queries;
    private final ConsumedEventGuard guard;
    private final Clock clock;

    DailyAggregateService(
            DailyAggregateMapper mapper, DashboardQueries queries, ConsumedEventGuard guard, Clock clock) {
        this.mapper = mapper;
        this.queries = queries;
        this.guard = guard;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        if (!guard.firstTime(e.eventId(), LISTENER)) {
            return;
        }
        LocalDate day = BusinessDay.of(e.paidAt() == null ? e.occurredAt() : e.paidAt());
        // 业务身份取子单的（平台 SPI A7，platform-spi #64）；A3 之前登记的旧事件为空串，记入未区分的桶
        boolean newBuyer = mapper.registerBuyer(day, e.sellerId(), e.bizCode(), e.testOrder(), e.userId(), now()) == 1;
        addPaid(
                new Bucket(day, e.sellerId(), e.bizCode(), e.testOrder()),
                e.lines(),
                net(e.payAmount(), e.taxAmount(), e.regulatoryFeeAmount()),
                newBuyer ? 1 : 0,
                false);
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (!guard.firstTime(e.eventId(), LISTENER)) {
            return;
        }
        Map<Long, List<BigDecimal>> byProduct = new LinkedHashMap<>();
        for (RefundedItem i : e.items() == null ? List.<RefundedItem>of() : e.items()) {
            byProduct.computeIfAbsent(i.productId(), k -> new ArrayList<>()).add(amount(i.amount()));
        }
        addRefund(
                new Bucket(BusinessDay.of(e.occurredAt()), e.sellerId(), e.bizCode(), e.testOrder()),
                byProduct,
                amount(e.refundTotal()),
                false);
    }

    /**
     * 付款后才标为测试单（变更 iteration-5 #1056）：从普通单里减掉、加到测试单里，付款与退款各记回原来的业务日。
     * 累加可交换，与原付款事件谁先处理都得到同样结果。
     */
    @ApplicationModuleListener
    void on(OrderMarkedTest e) {
        if (!guard.firstTime(e.eventId(), LISTENER)) {
            return;
        }
        LocalDate day = BusinessDay.of(e.paidAt());
        BigDecimal net = net(e.payAmount(), e.taxAmount(), e.regulatoryFeeAmount());
        int removed = e.soleOrderOfDay() ? mapper.removeBuyer(day, e.sellerId(), e.bizCode(), e.userId()) : 0;
        int added = mapper.registerBuyer(day, e.sellerId(), e.bizCode(), true, e.userId(), now());
        addPaid(new Bucket(day, e.sellerId(), e.bizCode(), false), e.lines(), net, removed, true);
        addPaid(new Bucket(day, e.sellerId(), e.bizCode(), true), e.lines(), net, added, false);
        for (OrderMarkedTest.Refund r : e.refunds()) {
            Map<Long, List<BigDecimal>> byProduct = new LinkedHashMap<>();
            r.items()
                    .forEach(i -> byProduct
                            .computeIfAbsent(i.productId(), k -> new ArrayList<>())
                            .add(amount(i.amount())));
            LocalDate refundDay = BusinessDay.of(r.refundedAt());
            addRefund(new Bucket(refundDay, e.sellerId(), e.bizCode(), false), byProduct, amount(r.total()), true);
            addRefund(new Bucket(refundDay, e.sellerId(), e.bizCode(), true), byProduct, amount(r.total()), false);
        }
    }

    /** 汇总行的维度（类目之外）。 */
    private record Bucket(LocalDate day, long sellerId, String bizCode, boolean testOrder) {}

    private void addPaid(Bucket b, List<OrderLineBrief> eventLines, BigDecimal net, int buyers, boolean reverse) {
        List<OrderLineBrief> lines = eventLines == null ? List.of() : eventLines;
        Set<Long> products = new HashSet<>();
        lines.forEach(l -> products.add(l.productId()));
        Map<Long, Long> cats = queries.categoriesOf(products);
        List<DailyAggregates.Line> ls = new ArrayList<>();
        for (OrderLineBrief l : lines) {
            ls.add(new DailyAggregates.Line(
                    cats.getOrDefault(l.productId(), 0L),
                    l.itemType(),
                    l.quantity() == null ? BigDecimal.ZERO : l.quantity().value(),
                    l.unitPrice() == null ? BigDecimal.ZERO : l.unitPrice().amount()));
        }
        int sign = reverse ? -1 : 1;
        BigDecimal factor = BigDecimal.valueOf(sign);
        for (Increment i : DailyAggregates.forPaid(ls, net)) {
            mapper.add(
                    b.day(),
                    b.sellerId(),
                    i.categoryId(),
                    b.bizCode(),
                    b.testOrder(),
                    sign * i.orders(),
                    i.units().multiply(factor),
                    i.gmv().multiply(factor),
                    i.paidAmount().multiply(factor),
                    BigDecimal.ZERO,
                    i.primary() ? sign * buyers : 0,
                    now());
        }
    }

    private void addRefund(Bucket b, Map<Long, List<BigDecimal>> byProduct, BigDecimal total, boolean reverse) {
        Map<Long, Long> cats = queries.categoriesOf(byProduct.keySet());
        List<DailyAggregates.RefundLine> ls = new ArrayList<>();
        byProduct.forEach((productId, amounts) ->
                amounts.forEach(a -> ls.add(new DailyAggregates.RefundLine(cats.getOrDefault(productId, 0L), a))));
        for (Map.Entry<Long, BigDecimal> r :
                DailyAggregates.forRefund(ls, total).entrySet()) {
            mapper.add(
                    b.day(),
                    b.sellerId(),
                    r.getKey(),
                    b.bizCode(),
                    b.testOrder(),
                    0,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    reverse ? r.getValue().negate() : r.getValue(),
                    0,
                    now());
        }
    }

    private static BigDecimal net(Money pay, Money tax, Money regulatoryFee) {
        return amount(pay).subtract(amount(tax)).subtract(amount(regulatoryFee));
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public DashboardMetrics metrics(LocalDate today, Long sellerId, String bizCode, boolean includeTest) {
        LocalDate day = today == null ? BusinessDay.of(clock.instant()) : today;
        LocalDate from = day.minusDays(6);
        String biz = bizCode == null || bizCode.isBlank() ? null : bizCode.trim();
        Map<LocalDate, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> r : mapper.byDay(from, day, sellerId, biz, includeTest)) {
            rows.put(toDate(r.get("bizDate")), r);
        }
        List<DayPoint> daily = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(day); d = d.plusDays(1)) {
            Map<String, Object> r = rows.get(d);
            daily.add(new DayPoint(d, usd(r, "gmv"), integer(r, "paidOrders"), usd(r, "refundAmount")));
        }
        Period todayPeriod = period(List.of(rowOrEmpty(rows.get(day))), day, day, sellerId, biz, includeTest);
        Period week = period(new ArrayList<>(rows.values()), from, day, sellerId, biz, includeTest);
        List<Map<String, Object>> catRows = mapper.byCategory(from, day, sellerId, biz, includeTest).stream()
                .limit(10)
                .toList();
        Set<Long> catIds = new HashSet<>();
        catRows.forEach(r -> catIds.add(((Number) r.get("categoryId")).longValue()));
        Map<Long, String> names = queries.categoryNames(catIds);
        List<CategoryPoint> cats = catRows.stream()
                .map(r -> new CategoryPoint(
                        ((Number) r.get("categoryId")).longValue(),
                        names.get(((Number) r.get("categoryId")).longValue()),
                        usd(r, "gmv"),
                        integer(r, "paidOrders"),
                        usd(r, "refundAmount")))
                .toList();
        return new DashboardMetrics(day, todayPeriod, week, daily, cats);
    }

    /** 买家数按 report_daily_buyer 每日去重后相加（平台 SPI A7 起，可按业务身份筛选，platform-spi #64）。 */
    private Period period(
            List<Map<String, Object>> rows,
            LocalDate from,
            LocalDate to,
            Long sellerId,
            String biz,
            boolean includeTest) {
        BigDecimal gmv = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;
        BigDecimal units = BigDecimal.ZERO;
        int orders = 0;
        for (Map<String, Object> r : rows) {
            gmv = gmv.add(decimal(r, "gmv"));
            paid = paid.add(decimal(r, "paidAmount"));
            refund = refund.add(decimal(r, "refundAmount"));
            units = units.add(decimal(r, "paidUnits"));
            orders += integer(r, "paidOrders");
        }
        int buyers = mapper.countBuyers(from, to, sellerId, biz, includeTest);
        long[] pay = queries.payOrderCounts(BusinessDay.start(from), BusinessDay.end(to), biz, includeTest);
        BigDecimal payRate = pay[0] == 0
                ? null
                : BigDecimal.valueOf(pay[1]).divide(BigDecimal.valueOf(pay[0]), 4, RoundingMode.HALF_UP);
        BigDecimal refundRate = paid.signum() == 0 ? null : refund.divide(paid, 4, RoundingMode.HALF_UP);
        return new Period(
                Money.of(gmv, SiteContext.currency()),
                Money.of(paid, SiteContext.currency()),
                orders,
                units,
                buyers,
                Money.of(refund, SiteContext.currency()),
                payRate,
                refundRate);
    }

    private static Map<String, Object> rowOrEmpty(Map<String, Object> r) {
        return r == null ? Map.of() : r;
    }

    private static Money usd(Map<String, Object> r, String key) {
        return Money.of(decimal(r, key), SiteContext.currency());
    }

    private static BigDecimal decimal(Map<String, Object> r, String key) {
        Object v = r == null ? null : r.get(key);
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    private static int integer(Map<String, Object> r, String key) {
        Object v = r == null ? null : r.get(key);
        return v == null ? 0 : ((Number) v).intValue();
    }

    private static LocalDate toDate(Object v) {
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (v instanceof LocalDate d) {
            return d;
        }
        return LocalDate.parse(v.toString());
    }

    private static BigDecimal amount(Money m) {
        return m == null ? BigDecimal.ZERO : m.amount();
    }

    private LocalDateTime now() {
        Instant i = clock.instant();
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
