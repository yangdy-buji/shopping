package com.yuanyuan.agent.application.tools;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.ReadTool;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.OpsDashboardApi;
import com.yuanyuan.spi.BizContext;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * {@code reports.dashboard}：经 report {@link OpsDashboardApi#metrics}（一期自营 sellerId = 1；平台 SPI 计划 N3 步骤 2）：指定业务日（站点业务日时区）的
 * GMV、实付、支付单数、买家数、退款、支付成功率、退款率，近 7 日合计与逐日、类目下钻。数字与后台工作台同一接口同一口径。
 */
@Component
class ReportReadTool implements ReadTool<ReportReadTool.Query, ReportReadTool.Output> {

    static final long SELLER_ID = 1L;

    private final OpsDashboardApi dashboard;

    ReportReadTool(OpsDashboardApi dashboard) {
        this.dashboard = dashboard;
    }

    /** @param businessDay yyyy-MM-dd（站点业务日），为空取今天；@param bizCode 业务身份（含子身份），为空不筛选 */
    record Query(String businessDay, String bizCode) {}

    record Period(
            ToolViews.Amount gmv,
            ToolViews.Amount paidAmount,
            int paidOrders,
            String paidUnits,
            int buyers,
            ToolViews.Amount refundAmount,
            String paySuccessRate,
            String refundRate) {}

    record Day(LocalDate businessDay, ToolViews.Amount gmv, int paidOrders, ToolViews.Amount refundAmount) {}

    record Category(
            long categoryId,
            String categoryName,
            ToolViews.Amount gmv,
            int paidOrders,
            ToolViews.Amount refundAmount) {}

    record Output(LocalDate businessDay, Period day, Period last7Days, List<Day> daily, List<Category> topCategories) {}

    @Override
    public String name() {
        return "reports.dashboard";
    }

    @Override
    public String description() {
        return "Store metrics for one business day ("
                + SiteContext.businessZone().getId() + ") and the 7 days up to it: GMV, paid orders, refunds, "
                + "payment success rate, refund rate, top categories. Rates are fractions between 0 and 1.";
    }

    @Override
    public String inputSchema() {
        return """
                {"type":"object","properties":{"businessDay":{"type":"string","format":"date"},"bizCode":{"type":"string"}},\
                "additionalProperties":false}""";
    }

    @Override
    public Class<Query> queryType() {
        return Query.class;
    }

    @Override
    public Output run(Query q, BizContext biz) {
        LocalDate day;
        try {
            day = q.businessDay() == null || q.businessDay().isBlank()
                    ? null
                    : LocalDate.parse(q.businessDay().strip());
        } catch (DateTimeParseException e) {
            throw new BizException(AgentError.AGT_TOOL_INVALID_INPUT);
        }
        String bizCode = q.bizCode() == null || q.bizCode().isBlank()
                ? null
                : q.bizCode().strip();
        OpsDashboardApi.DashboardMetrics m = dashboard.metrics(day, SELLER_ID, bizCode);
        return new Output(
                m.businessDay(),
                period(m.today()),
                period(m.last7Days()),
                m.daily() == null
                        ? List.of()
                        : m.daily().stream()
                                .map(d -> new Day(
                                        d.businessDay(),
                                        ToolViews.amount(d.gmv()),
                                        d.paidOrders(),
                                        ToolViews.amount(d.refundAmount())))
                                .toList(),
                m.topCategories() == null
                        ? List.of()
                        : m.topCategories().stream()
                                .map(c -> new Category(
                                        c.categoryId(),
                                        c.categoryName(),
                                        ToolViews.amount(c.gmv()),
                                        c.paidOrders(),
                                        ToolViews.amount(c.refundAmount())))
                                .toList());
    }

    private static Period period(OpsDashboardApi.Period p) {
        if (p == null) {
            return null;
        }
        return new Period(
                ToolViews.amount(p.gmv()),
                ToolViews.amount(p.paidAmount()),
                p.paidOrders(),
                ToolViews.decimal(p.paidUnits()),
                p.buyers(),
                ToolViews.amount(p.refundAmount()),
                ToolViews.decimal(p.paySuccessRate()),
                ToolViews.decimal(p.refundRate()));
    }
}
