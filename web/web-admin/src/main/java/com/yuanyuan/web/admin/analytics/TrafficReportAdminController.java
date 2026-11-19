package com.yuanyuan.web.admin.analytics;

import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.analytics.api.TrafficReportApi.Level;
import com.yuanyuan.analytics.api.TrafficReportApi.Model;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 流量分析报表（平台 SPI 计划 K3；引流页「来源归因」报表、「交易漏斗分析」看板）：日期为业务日（America/Los_Angeles，含两端，最多 366 天）。
 * 权限 analytics:read（无权限 403）。金额以字符串返回（两位小数）。
 */
@Tag(name = "admin-analytics")
@RestController
@RequestMapping("/api/admin/v1/analytics")
class TrafficReportAdminController {

    private final TrafficReportApi reports;

    TrafficReportAdminController(TrafficReportApi reports) {
        this.reports = reports;
    }

    /**
     * @param orders 归因子单数（线性模型为权重和，最多 6 位小数）
     * @param margin 只含已发货且成本已入账的子单；没有为空
     * @param marginOrders 计入毛利的子单数
     */
    record ChannelRowResponse(
            String source,
            String medium,
            String campaign,
            String content,
            long clicks,
            long sessions,
            String orders,
            String revenue,
            String margin,
            String marginOrders,
            long newCustomers,
            String currency) {}

    record DailyPointResponse(LocalDate date, long clicks, long sessions, String orders, String revenue) {}

    record SelfReportedRowResponse(String answer, String autoSource, long orders, String revenue) {}

    record FunnelStepResponse(String step, long count) {}

    /** @param connected 漏斗数据源（PostHog，K2）已接入；未接入时页面显示“未接入” */
    record FunnelResponse(boolean connected, List<FunnelStepResponse> steps) {}

    @Operation(operationId = "analyticsChannels", summary = "按渠道 / 活动 / 帖子汇总的点击、访问、订单、销售额、毛利与新客")
    @GetMapping("/channels")
    @RequirePermission(Permissions.ANALYTICS_READ)
    List<ChannelRowResponse> channels(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) String level) {
        return reports.channels(from, to, model(model), level(level)).stream()
                .map(r -> new ChannelRowResponse(
                        r.source(),
                        r.medium(),
                        r.campaign(),
                        r.content(),
                        r.clicks(),
                        r.sessions(),
                        r.orders().toPlainString(),
                        amount(r.revenue()),
                        r.margin() == null ? null : amount(r.margin()),
                        r.marginOrders().toPlainString(),
                        r.newCustomers(),
                        r.revenue().currency().getCurrencyCode()))
                .toList();
    }

    @Operation(operationId = "analyticsDaily", summary = "每日合计（折线），没有数据的日期为 0")
    @GetMapping("/daily")
    @RequirePermission(Permissions.ANALYTICS_READ)
    List<DailyPointResponse> daily(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String model) {
        return reports.daily(from, to, model(model)).stream()
                .map(p -> new DailyPointResponse(
                        p.date(), p.clicks(), p.sessions(), p.orders().toPlainString(), amount(p.revenue())))
                .toList();
    }

    @Operation(operationId = "analyticsSelfReported", summary = "支付后自报来源与自动归因（最后一次非直接访问）并排")
    @GetMapping("/self-reported")
    @RequirePermission(Permissions.ANALYTICS_READ)
    List<SelfReportedRowResponse> selfReported(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return reports.selfReported(from, to).stream()
                .map(r -> new SelfReportedRowResponse(r.answer(), r.autoSource(), r.orders(), amount(r.revenue())))
                .toList();
    }

    @Operation(operationId = "analyticsFunnel", summary = "交易漏斗（PostHog 每日拉取；未接入时 connected = false）")
    @GetMapping("/funnel")
    @RequirePermission(Permissions.ANALYTICS_READ)
    FunnelResponse funnel(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        TrafficReportApi.FunnelView f = reports.funnel(from, to);
        return new FunnelResponse(
                f.connected(),
                f.steps().stream()
                        .map(s -> new FunnelStepResponse(s.step(), s.count()))
                        .toList());
    }

    private static String amount(Money m) {
        return m.amount().toPlainString();
    }

    private static Model model(String v) {
        return v == null || v.isBlank() ? Model.LAST_NON_DIRECT : parse(Model.class, v);
    }

    private static Level level(String v) {
        return v == null || v.isBlank() ? Level.SOURCE : parse(Level.class, v);
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String v) {
        try {
            return Enum.valueOf(type, v.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
