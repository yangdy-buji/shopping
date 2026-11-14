package com.yuanyuan.web.admin.dashboard;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.report.api.OpsDashboardApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台工作台（#1 运营首页；变更 iteration-4 #386、#387）：待办按员工权限过滤（TodoCatalog），计数由 {@link TodoAggregator} 并行聚合；
 * 核心指标（GMV、订单数、支付成功率、退款率，今日与近 7 日、逐日与类目下钻）只给有订单查询或财务只读权限的员工。员工均可访问（@StaffOnly），
 * 无权限的卡片不返回。
 */
@Tag(name = "admin-dashboard")
@RestController
@RequestMapping("/api/admin/v1/dashboard")
class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);
    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    /** 指标缓存 60 秒（只读报表连接池小，工作台每分钟自动刷新、多人同时打开）。 */
    static final java.time.Duration METRICS_TTL = java.time.Duration.ofSeconds(60);

    private final TodoAggregator todos;
    private final OpsDashboardApi metrics;
    private volatile CachedMetrics cached;

    private record CachedMetrics(DashMetrics value, java.time.Instant expiresAt) {}

    DashboardController(TodoAggregator todos, OpsDashboardApi metrics) {
        this.todos = todos;
        this.metrics = metrics;
    }

    record DashMoney(String amount, String currency) {
        static DashMoney of(Money m) {
            return m == null
                    ? null
                    : new DashMoney(m.amount().toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /** @param count 为空表示该来源暂时不可用 */
    record DashTodo(String type, String group, String title, Long count, String link) {}

    record DashPeriod(
            DashMoney gmv,
            DashMoney paidAmount,
            int paidOrders,
            String paidUnits,
            int buyers,
            DashMoney refundAmount,
            String paySuccessRate,
            String refundRate) {
        static DashPeriod of(OpsDashboardApi.Period p) {
            return new DashPeriod(
                    DashMoney.of(p.gmv()),
                    DashMoney.of(p.paidAmount()),
                    p.paidOrders(),
                    plain(p.paidUnits()),
                    p.buyers(),
                    DashMoney.of(p.refundAmount()),
                    plain(p.paySuccessRate()),
                    plain(p.refundRate()));
        }
    }

    record DashDay(LocalDate businessDay, DashMoney gmv, int paidOrders, DashMoney refundAmount) {}

    record DashCategory(
            String categoryId, String categoryName, DashMoney gmv, int paidOrders, DashMoney refundAmount) {}

    record DashMetrics(
            LocalDate businessDay,
            DashPeriod today,
            DashPeriod last7Days,
            List<DashDay> daily,
            List<DashCategory> topCategories) {}

    /** @param metrics 无权限或报表暂不可用时为空 */
    record DashboardView(List<DashTodo> todos, DashMetrics metrics) {}

    @Operation(summary = "工作台：按权限过滤的待办计数（缓存 30 秒）与核心经营指标")
    @StaffOnly
    @GetMapping
    DashboardView dashboard(HttpServletRequest http) {
        SessionPrincipal me = Auth.admin(http);
        List<TodoCatalog.Entry> visible = new ArrayList<>();
        for (TodoCatalog.Entry e : TodoCatalog.ENTRIES) {
            if (e.permissions().stream().anyMatch(me::hasPermission)) {
                visible.add(e);
            }
        }
        Set<String> wanted = new LinkedHashSet<>();
        visible.forEach(e -> wanted.add(e.type()));
        Map<String, Long> counts = wanted.isEmpty() ? Map.of() : todos.counts(TodoScope.OPS, SELLER, wanted);
        List<DashTodo> out = new ArrayList<>();
        for (TodoCatalog.Entry e : visible) {
            if (counts.containsKey(e.type())) {
                out.add(new DashTodo(e.type(), e.group(), e.title(), counts.get(e.type()), e.link()));
            }
        }
        DashMetrics m = null;
        // 经营指标单独授权（report:dashboard）：有订单查看权限的客服不再顺带看到 GMV 与退款率（变更 iteration-5 #770）
        if (me.hasPermission(Permissions.REPORT_DASHBOARD)) {
            try {
                m = cachedMetrics();
            } catch (RuntimeException ex) {
                // 指标来自只读报表连接：不可用时只降级指标区，待办照常返回
                log.warn("dashboard metrics unavailable: {}", ex.toString());
            }
        }
        return new DashboardView(out, m);
    }

    private DashMetrics cachedMetrics() {
        java.time.Instant now = java.time.Instant.now();
        CachedMetrics c = cached;
        if (c != null && c.expiresAt().isAfter(now)) {
            return c.value();
        }
        DashMetrics fresh = of(metrics.metrics(null, SELLER));
        cached = new CachedMetrics(fresh, now.plus(METRICS_TTL));
        return fresh;
    }

    static DashMetrics of(OpsDashboardApi.DashboardMetrics d) {
        return new DashMetrics(
                d.businessDay(),
                DashPeriod.of(d.today()),
                DashPeriod.of(d.last7Days()),
                d.daily().stream()
                        .map(x -> new DashDay(
                                x.businessDay(), DashMoney.of(x.gmv()), x.paidOrders(), DashMoney.of(x.refundAmount())))
                        .toList(),
                d.topCategories().stream()
                        .map(x -> new DashCategory(
                                String.valueOf(x.categoryId()),
                                x.categoryName(),
                                DashMoney.of(x.gmv()),
                                x.paidOrders(),
                                DashMoney.of(x.refundAmount())))
                        .toList());
    }

    static String plain(BigDecimal v) {
        return v == null ? null : v.toPlainString();
    }
}
