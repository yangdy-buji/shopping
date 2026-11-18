package com.yuanyuan.supply.domain;

import static com.yuanyuan.supply.domain.PurchaseOrderStatus.ACCEPTED;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.AWAITING_FUNDS;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.AWAITING_PAYMENT;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.CANCELLED;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.DELIVERED;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.IN_FULFILLMENT;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.NEEDS_ACTION;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.PENDING;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.REJECTED;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.SHIPPED;
import static com.yuanyuan.supply.domain.PurchaseOrderStatus.SUBMITTING;

import com.yuanyuan.common.BizException;
import com.yuanyuan.supply.api.SupplyError;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 采购单状态迁移表（纯函数）。状态只由核心推进：接入包只报告供应商侧发生了什么，由核心映射到这张表上；写库一律条件更新
 * {@code WHERE status = ? AND version = ?}，影响 0 行即并发冲突。
 *
 * <p>状态图（{@code docs/design/images/supply-po-state-machine.jsx}）的 12 条边加卡 S3 步骤 3 补充的 5 条（待定 S3-2，platform-spi #322），
 * 其他迁移一律拒绝。
 */
public final class PurchaseOrderTransitions {

    /** 一条允许的边。 */
    public record Edge(PurchaseOrderStatus from, PurchaseOrderStatus to, String label, boolean supplementary) {}

    /** 全部允许的边：前 12 条为状态图，后 5 条为补充。 */
    public static final List<Edge> EDGES = List.of(
            new Edge(PENDING, SUBMITTING, "提交", false),
            new Edge(SUBMITTING, AWAITING_PAYMENT, "待付款", false),
            new Edge(AWAITING_PAYMENT, ACCEPTED, "已付", false),
            new Edge(ACCEPTED, IN_FULFILLMENT, "仓库开始处理", false),
            new Edge(IN_FULFILLMENT, SHIPPED, "发货（可部分）", false),
            new Edge(SHIPPED, DELIVERED, "签收", false),
            new Edge(PENDING, CANCELLED, "作废", false),
            new Edge(SUBMITTING, NEEDS_ACTION, "拦截", false),
            new Edge(NEEDS_ACTION, SUBMITTING, "继续", false),
            new Edge(NEEDS_ACTION, CANCELLED, "删除", false),
            new Edge(AWAITING_PAYMENT, AWAITING_FUNDS, "余额不足", false),
            new Edge(AWAITING_FUNDS, AWAITING_PAYMENT, "充值后重试", false),
            new Edge(SUBMITTING, ACCEPTED, "提交即受理（无付款端口或自动付款）", true),
            new Edge(SUBMITTING, REJECTED, "供应商拒单", true),
            new Edge(AWAITING_PAYMENT, CANCELLED, "付款前取消", true),
            new Edge(ACCEPTED, CANCELLED, "付款后取消（取消能力或人工拦截成功）", true),
            new Edge(IN_FULFILLMENT, CANCELLED, "履约中取消（取消能力或人工拦截成功）", true));

    private static final Map<PurchaseOrderStatus, Set<PurchaseOrderStatus>> ALLOWED = build();

    private PurchaseOrderTransitions() {}

    private static Map<PurchaseOrderStatus, Set<PurchaseOrderStatus>> build() {
        Map<PurchaseOrderStatus, Set<PurchaseOrderStatus>> m = new java.util.EnumMap<>(PurchaseOrderStatus.class);
        for (PurchaseOrderStatus s : PurchaseOrderStatus.values()) {
            m.put(
                    s,
                    Set.copyOf(EDGES.stream()
                            .filter(e -> e.from() == s)
                            .map(Edge::to)
                            .toList()));
        }
        return Map.copyOf(m);
    }

    public static boolean allowed(PurchaseOrderStatus from, PurchaseOrderStatus to) {
        return ALLOWED.get(from).contains(to);
    }

    /** 允许的目标状态。 */
    public static Set<PurchaseOrderStatus> targets(PurchaseOrderStatus from) {
        return ALLOWED.get(from);
    }

    /** 不允许时抛 {@code SUP_PO_ILLEGAL_TRANSITION}。 */
    public static void check(PurchaseOrderStatus from, PurchaseOrderStatus to) {
        if (!allowed(from, to)) {
            throw new BizException(SupplyError.SUP_PO_ILLEGAL_TRANSITION)
                    .withDetails(Map.of("from", from.name(), "to", to.name()));
        }
    }
}
