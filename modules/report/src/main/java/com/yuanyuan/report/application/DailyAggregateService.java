package com.yuanyuan.report.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderLineBrief;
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
 * 类目经只读例外按 product.category_id 归集（事件不带类目）；业务日按 America/Los_Angeles（付款按 paidAt，退款按事件时间）。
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
        List<OrderLineBrief> lines = e.lines() == null ? List.of() : e.lines();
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
        BigDecimal net =
                amount(e.payAmount()).subtract(amount(e.taxAmount())).subtract(amount(e.regulatoryFeeAmount()));
        LocalDateTime now = now();
        // 业务身份取子单的（平台 SPI A7，platform-spi #64）；A3 之前登记的旧事件为空串，记入未区分的桶
        boolean newBuyer = mapper.registerBuyer(day, e.sellerId(), e.bizCode(), e.userId(), now) == 1;
        for (Increment i : DailyAggregates.forPaid(ls, net)) {
            mapper.add(
                    day,
                    e.sellerId(),
                    i.categoryId(),
                    e.bizCode(),
                    i.orders(),
                    i.units(),
                    i.gmv(),
                    i.paidAmount(),
                    BigDecimal.ZERO,
                    i.primary() && newBuyer ? 1 : 0,
                    now);
        }
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (!guard.firstTime(e.eventId(), LISTENER)) {
            return;
        }
        LocalDate day = BusinessDay.of(e.occurredAt());
        List<RefundedItem> items = e.items() == null ? List.of() : e.items();
        Set<Long> products = new HashSet<>();
        items.forEach(i -> products.add(i.productId()));
        Map<Long, Long> cats = queries.categoriesOf(products);
        List<DailyAggregates.RefundLine> ls = new ArrayList<>();
        for (RefundedItem i : items) {
            ls.add(new DailyAggregates.RefundLine(cats.getOrDefault(i.productId(), 0L), amount(i.amount())));
        }
        LocalDateTime now = now();
        for (Map.Entry<Long, BigDecimal> r :
                DailyAggregates.forRefund(ls, amount(e.refundTotal())).entrySet()) {
            mapper.add(
                    day,
                    e.sellerId(),
                    r.getKey(),
                    e.bizCode(),
                    0,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    r.getValue(),
                    0,
                    now);
        }
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public DashboardMetrics metrics(LocalDate today, Long sellerId, String bizCode) {
        LocalDate day = today == null ? BusinessDay.of(clock.instant()) : today;
        LocalDate from = day.minusDays(6);
        String biz = bizCode == null || bizCode.isBlank() ? null : bizCode.trim();
        Map<LocalDate, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> r : mapper.byDay(from, day, sellerId, biz)) {
            rows.put(toDate(r.get("bizDate")), r);
        }
        List<DayPoint> daily = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(day); d = d.plusDays(1)) {
            Map<String, Object> r = rows.get(d);
            daily.add(new DayPoint(d, usd(r, "gmv"), integer(r, "paidOrders"), usd(r, "refundAmount")));
        }
        Period todayPeriod = period(List.of(rowOrEmpty(rows.get(day))), day, day, sellerId, biz);
        Period week = period(new ArrayList<>(rows.values()), from, day, sellerId, biz);
        List<Map<String, Object>> catRows =
                mapper.byCategory(from, day, sellerId, biz).stream().limit(10).toList();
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
    private Period period(List<Map<String, Object>> rows, LocalDate from, LocalDate to, Long sellerId, String biz) {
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
        int buyers = mapper.countBuyers(from, to, sellerId, biz);
        long[] pay = queries.payOrderCounts(BusinessDay.start(from), BusinessDay.end(to), biz);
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
