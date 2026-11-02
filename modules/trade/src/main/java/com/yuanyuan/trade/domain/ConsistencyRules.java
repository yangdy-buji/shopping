package com.yuanyuan.trade.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 钱货互锁禁止组合（专题“交易状态机与钱货一致性”§3“禁止组合”）中交易能判定的部分。纯函数：输入一张子单的事实，返回命中的组合编号。
 *
 * <ul>
 *   <li>1：发货单已打单或已出库，而父单不是已支付
 *   <li>3：发货单全部拦截 / 取消，而正向包裹已有揽收轨迹
 *   <li>4：已付款子单关闭但退款账本合计小于实付；已出库却关闭；refund_status / refunded_amount 与账本合计不一致
 *   <li>5：自动完成却不满足条件（签收满 T2；或无签收且已过承诺送达上限 + T1，没有承诺时发货 + 10 天）
 *   <li>6：自动完成的子单仍有暂停原因
 *   <li>9（交易部分）：退款账本某组件累计已退超过原值
 *   <li>11：待发货已超过发货期限（商家配送承诺发货 + 5 天；平台配送最近一次同意的发货期限）且没有取消请求
 *   <li>12：发货单已出库，而它使用的地址版本低于子单当前地址版本
 * </ul>
 * 组合 2、7、8、10 依赖售后单与结算清分，由报表模块巡检（跨模块只读）落地后接入，见变更 iteration-3 #106。
 */
public final class ConsistencyRules {

    private ConsistencyRules() {}

    /** 发货单事实（来自履约 listDeliveries / listPackages）。 */
    public record DeliveryFact(String status, int addressVersion, Instant shipBy) {
        boolean labeledOrLater() {
            return switch (status) {
                case "LABELED", "PARTIALLY_SHIPPED", "SHIPPED", "DELIVERED" -> true;
                default -> false;
            };
        }

        boolean outbound() {
            return switch (status) {
                case "PARTIALLY_SHIPPED", "SHIPPED", "DELIVERED" -> true;
                default -> false;
            };
        }

        boolean stopped() {
            return "INTERCEPTED".equals(status) || "CANCELLED".equals(status);
        }
    }

    /**
     * @param componentOverRefunded 退款账本有组件累计已退超过原值
     * @param forwardPickedUp 有正向包裹已有揽收轨迹
     */
    public record Facts(
            String status,
            String payStatus,
            String deliveryBy,
            BigDecimal payAmount,
            BigDecimal refundedAmount,
            String refundStatus,
            BigDecimal ledgerRefunded,
            Instant outboundAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant completedAt,
            String completeType,
            Instant promisedShipBy,
            Instant promisedDeliveryLatest,
            int addressVersion,
            boolean cancelRequested,
            int holdCount,
            boolean componentOverRefunded,
            boolean forwardPickedUp,
            List<DeliveryFact> deliveries) {}

    /** 时长参数（与自动完成同一组 sys_config）。 */
    public record Durations(
            Duration afterDelivered, Duration promiseBuffer, Duration noPromise, Duration sellerShipGrace) {}

    public static List<Integer> check(Facts f, Durations d, Instant now) {
        List<Integer> hits = new ArrayList<>();
        List<DeliveryFact> ds = f.deliveries() == null ? List.of() : f.deliveries();
        if (!"PAID".equals(f.payStatus()) && ds.stream().anyMatch(DeliveryFact::labeledOrLater)) {
            hits.add(1);
        }
        if (!ds.isEmpty() && ds.stream().allMatch(DeliveryFact::stopped) && f.forwardPickedUp()) {
            hits.add(3);
        }
        if (violates4(f)) {
            hits.add(4);
        }
        boolean auto = "COMPLETED".equals(f.status()) && f.completeType() != null && !"OPS".equals(f.completeType());
        if (auto && !completionAllowed(f, d)) {
            hits.add(5);
        }
        if (auto && f.holdCount() > 0) {
            hits.add(6);
        }
        if (f.componentOverRefunded()) {
            hits.add(9);
        }
        if ("WAIT_SHIP".equals(f.status()) && !f.cancelRequested() && shipOverdue(f, d, now)) {
            hits.add(11);
        }
        if (ds.stream().anyMatch(x -> x.outbound() && x.addressVersion() < f.addressVersion())) {
            hits.add(12);
        }
        return hits;
    }

    static boolean violates4(Facts f) {
        BigDecimal ledger = nz(f.ledgerRefunded());
        BigDecimal pay = nz(f.payAmount());
        if ("CLOSED".equals(f.status()) && "PAID".equals(f.payStatus())) {
            if (ledger.compareTo(pay) < 0 || f.outboundAt() != null) {
                return true;
            }
        }
        if (nz(f.refundedAmount()).compareTo(ledger) != 0) {
            return true;
        }
        String expected = ledger.signum() == 0 ? "NONE" : ledger.compareTo(pay) >= 0 ? "FULL" : "PARTIAL";
        return !expected.equals(f.refundStatus() == null ? "NONE" : f.refundStatus());
    }

    static boolean completionAllowed(Facts f, Durations d) {
        Instant at = f.completedAt();
        if (at == null) {
            return false;
        }
        if (f.deliveredAt() != null) {
            return !at.isBefore(f.deliveredAt().plus(d.afterDelivered()));
        }
        if (f.promisedDeliveryLatest() != null) {
            return !at.isBefore(f.promisedDeliveryLatest().plus(d.promiseBuffer()));
        }
        return f.shippedAt() != null && !at.isBefore(f.shippedAt().plus(d.noPromise()));
    }

    static boolean shipOverdue(Facts f, Durations d, Instant now) {
        if ("SELLER".equals(f.deliveryBy())) {
            return f.promisedShipBy() != null && now.isAfter(f.promisedShipBy().plus(d.sellerShipGrace()));
        }
        Instant latest = f.promisedShipBy();
        for (DeliveryFact x : f.deliveries() == null ? List.<DeliveryFact>of() : f.deliveries()) {
            if (x.shipBy() != null && (latest == null || x.shipBy().isAfter(latest))) {
                latest = x.shipBy();
            }
        }
        return latest != null && now.isAfter(latest);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
