package com.yuanyuan.selection.application.sources;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.common.Money;
import com.yuanyuan.search.api.SearchQueryStatsApi;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.trend.TrendSourceBehaviorTck;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 站内来源（平台默认提供方）通过热度来源 TCK 的行为用例（没有包产物，不跑 PackageTck 的产物检查）；没有外部服务，故障场景跳过。 */
class InternalTrendSourceTckTest implements TrendSourceBehaviorTck {

    final SearchQueryStatsApi search = mock(SearchQueryStatsApi.class);
    final ProductTrafficApi traffic = mock(ProductTrafficApi.class);
    final TrafficReportApi reports = mock(TrafficReportApi.class);
    final InternalTrendSource source = new InternalTrendSource(search, traffic, reports);

    InternalTrendSourceTckTest() {
        LocalDate d = LocalDate.of(2026, 11, 15);
        when(search.queryStats(any(), any(), anyInt()))
                .thenReturn(List.of(
                        new SearchQueryStatsApi.QueryDayStat(d, "neck fan", 40, 5, 9),
                        new SearchQueryStatsApi.QueryDayStat(d.plusDays(1), "neck fan", 30, 2, 4),
                        new SearchQueryStatsApi.QueryDayStat(d, "heated vest", 12, 12, 0),
                        new SearchQueryStatsApi.QueryDayStat(d, "call 415-555-0100", 3, 3, 0)));
        when(traffic.ordersByProduct(any(), any(), anyInt()))
                .thenReturn(List.of(new ProductTrafficApi.ProductOrders(
                        101, "Portable Neck Fan", 7, new BigDecimal("3.5"), Money.usd("120.00"))));
        when(traffic.shortLinkClicksByFamily(any(), any(), anyInt()))
                .thenReturn(List.of(new ProductTrafficApi.FamilyClicks(55, "mini-projector", 31)));
        when(reports.selfReported(any(), any()))
                .thenReturn(List.of(new TrafficReportApi.SelfReportedRow("tiktok", "direct", 4, Money.usd("80.00"))));
    }

    @Override
    public TrendSourceProvider trendProvider() {
        return source;
    }

    @Override
    public CallContext trendContext(CallBudget budget) {
        return PlatformContexts.of(InternalTrendSource.CODE, Map.of(), budget, Clock.systemUTC());
    }

    @Override
    public boolean simulate(Scenario scenario) {
        return scenario == Scenario.OK;
    }
}
