package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.AnalyticsError;
import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.DailyAgg;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 流量分析报表（平台 SPI 计划 K3 步骤 5）：渠道表与折线读日汇总；自报来源直接读问卷与归因表（量小，不另做汇总）；
 * 漏斗待 K2 的分析接入包提供查询端口，未接入时返回 connected = false。
 */
@Service
class TrafficReportService implements TrafficReportApi {

    static final int MAX_DAYS = 366;

    private final AnalyticsReportRepository repo;
    private final FunnelReportService funnels;

    TrafficReportService(AnalyticsReportRepository repo, FunnelReportService funnels) {
        this.repo = repo;
        this.funnels = funnels;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChannelRow> channels(LocalDate from, LocalDate to, Model model, Level level) {
        check(from, to);
        Level lv = level == null ? Level.SOURCE : level;
        Model m = model == null ? Model.LAST_NON_DIRECT : model;
        return repo.channels(from, to, m.name(), lv != Level.SOURCE, lv == Level.CONTENT).stream()
                .map(a -> new ChannelRow(
                        a.dims().source(),
                        a.dims().medium(),
                        a.dims().campaign(),
                        a.dims().content(),
                        a.clicks(),
                        a.sessions(),
                        nz(a.orders()),
                        money(a.revenue(), a.currency()),
                        a.margin() == null ? null : money(a.margin(), a.currency()),
                        nz(a.marginOrders()),
                        a.newCustomers()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DailyPoint> daily(LocalDate from, LocalDate to, Model model) {
        check(from, to);
        Model m = model == null ? Model.LAST_NON_DIRECT : model;
        Map<LocalDate, DailyAgg> byDay = new HashMap<>();
        repo.daily(from, to, m.name()).forEach(d -> byDay.put(d.date(), d));
        List<DailyPoint> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            DailyAgg a = byDay.get(d);
            out.add(
                    a == null
                            ? new DailyPoint(d, 0, 0, BigDecimal.ZERO, Money.zero(SiteContext.currency()))
                            : new DailyPoint(d, a.clicks(), a.sessions(), nz(a.orders()), money(a.revenue(), null)));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SelfReportedRow> selfReported(LocalDate from, LocalDate to) {
        check(from, to);
        return repo
                .selfReported(DailyChannelStatsService.startOf(from), DailyChannelStatsService.startOf(to.plusDays(1)))
                .stream()
                .map(a -> new SelfReportedRow(a.answer(), a.autoSource(), a.orders(), money(a.revenue(), a.currency())))
                .toList();
    }

    @Override
    public FunnelView funnel(LocalDate from, LocalDate to) {
        check(from, to);
        // 漏斗数据来自分析服务（K2：接入包的 FunnelQueryPort，开关 analytics.posthog 打开才查，结果缓存）
        return funnels.funnel(from, to);
    }

    private static void check(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw new BizException(AnalyticsError.ANA_REPORT_RANGE_INVALID);
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null
                ? BigDecimal.ZERO
                : v.stripTrailingZeros().scale() < 0 ? v.setScale(0) : v.stripTrailingZeros();
    }

    private static Money money(BigDecimal amount, String currency) {
        return Money.of(
                amount == null ? BigDecimal.ZERO : amount,
                currency == null || currency.isBlank() ? SiteContext.currency() : Currency.getInstance(currency));
    }
}
