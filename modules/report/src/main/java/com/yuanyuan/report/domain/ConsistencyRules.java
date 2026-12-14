package com.yuanyuan.report.domain;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 钱货互锁禁止组合（专题“交易状态机与钱货一致性”§3“禁止组合”）。纯函数：输入一张子单的五个维度事实，返回命中的组合编号。
 * 迭代 3 在交易模块只判定交易能看到的部分（变更 iteration-3 #106）；迭代 4 随用户决定 #4（报表模块跨模块只读例外）迁到报表模块并补齐 2、7、8、10，
 * 9 补上支付交易部分（变更 iteration-4 #23）。
 *
 * <ul>
 *   <li>1：发货单已打单或已出库，而父单不是已支付
 *   <li>2：包裹已出库（挂交接批次或有揽收），而同一行的未发货仅退款售后已 REFUNDED（按件：已退件数 + 已出库件数 > 行件数）
 *   <li>3：发货单全部拦截 / 取消，而正向包裹已有揽收轨迹
 *   <li>4：已付款子单关闭但退款账本合计 + 拒付扣回（trade_order_dispute 败诉 / 接受的拆分金额，变更 iteration-4 #130）小于实付；
 *       已出库却关闭（券码 / 凭证子单未核销、未查看时全额退款关单除外，变更 iteration-5 #720）；refund_status / refunded_amount 与账本合计不一致（拒付败诉取消的子单 refund_status 应为 CHARGEBACK）
 *   <li>5：自动完成却不满足条件（签收满 T2；或无签收且已过承诺送达上限 + T1，没有承诺时发货 + 10 天）
 *   <li>6：自动完成的子单仍有暂停原因
 *   <li>7：清分为 SETTLEABLE，而子单有进行中的售后单或支付交易 refund_hold = 1
 *   <li>8：商家配送的清分为 SETTLEABLE，而没有签收轨迹
 *   <li>9：退款账本某组件累计已退超过原值；或支付交易已退 + 退款中 + 拒付扣回大于实收
 *   <li>10：售后单 REFUNDED，而对应退款单不是 SUCCEEDED / OFFLINE_DONE
 *   <li>11：待发货已超过发货期限（商家配送承诺发货 + 5 天；平台配送最近一次同意的发货期限）且没有取消请求
 *   <li>12：发货单已出库，而它使用的地址版本低于子单当前地址版本
 *   <li>13（虚拟子单，迭代 5 切片 5A）：已关闭（全额退款）却已交付价值（券已核销 / 凭证已查看）或仍有可用权益（券有剩余次数、凭证未作废）；
 *       或已全额退款且没有进行中的售后，权益仍未撤销
 *   <li>14（虚拟子单）：按权益终态完成（VIRTUAL_SETTLED），而权益未到终态；或已交付（SHIPPED / COMPLETED）却没有发放记录；
 *       或服务券到期超过 3 天仍有剩余次数未退（过期自动退款没有发起）
 * </ul>
 * 7、8 的清分事实来自结算清分表；一期只有自营即时到账（settle_account = INTERNAL + INSTANT），结算模块尚无清分表，取数方传空列表，
 * 规则保留以便二期接入（变更 iteration-4 #24）。
 */
public final class ConsistencyRules {

    /** 售后单终态（不再“进行中”）。 */
    static final Set<String> AFTERSALE_FINAL = Set.of("REFUNDED", "RESHIPPED", "CLOSED", "REJECTED");
    /** 退款单视为已退的状态。 */
    static final Set<String> REFUND_DONE = Set.of("SUCCEEDED", "OFFLINE_DONE");

    private ConsistencyRules() {}

    /** 发货单事实（来自履约 delivery_order）。 */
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
     * 订单行的件数事实（组合 2）。
     *
     * @param unshippedRefunded 未发货仅退款售后已 REFUNDED 的件数
     * @param outbound 已出库（挂交接批次或有揽收、未作废）的正向包裹中的件数
     */
    public record LineFact(long itemId, BigDecimal quantity, BigDecimal unshippedRefunded, BigDecimal outbound) {}

    /** 售后单事实（组合 7、10）；refundOrderStatus 为对应退款单状态，无退款单为空。 */
    public record AftersaleFact(String aftersaleNo, String type, String status, String refundOrderStatus) {
        boolean inProgress() {
            return !AFTERSALE_FINAL.contains(status);
        }
    }

    /**
     * 虚拟子单的权益事实（组合 13、14；来自履约 voucher / credential_delivery，迭代 5 切片 5A）。
     *
     * @param units 券张数或凭证份数（0 = 未发放）
     * @param activeUnits 仍可用的张 / 份（券有可用剩余次数且未到终态；凭证 SENT / VIEWED）
     * @param valueDelivered 有核销或已查看
     * @param settled 全部到终态（与交易完成判定同口径）
     * @param staleExpired 到期超过 3 天仍有剩余次数未退的券（过期自动退的系统退款没有建成）
     */
    public record VirtualFact(int units, int activeUnits, boolean valueDelivered, boolean settled, int staleExpired) {

        /** 不带“到期未退”计数的构造器。 */
        public VirtualFact(int units, int activeUnits, boolean valueDelivered, boolean settled) {
            this(units, activeUnits, valueDelivered, settled, 0);
        }
    }

    /**
     * 含上门服务子单的工单事实（组合 15–17；来自履约 service_work_order，迭代 6 切片 6A，变更 iteration-5 #134）。
     *
     * @param openOriginal 未终结的原工单数（返工单不算：返工可以发生在子单完成之后）
     * @param failedUnrefunded 已 FAILED 或超期取消超过 1 小时、服务行实付大于 0，却没有任何未关闭的售后单
     * @param refundedStillOpen 服务行已全额退款，工单却未终结（师傅仍可能上门）
     */
    public record ServiceFact(int openOriginal, int failedUnrefunded, int refundedStillOpen) {}

    /** 结算清分事实（组合 7、8）：status 为 PENDING / HELD / SETTLEABLE / SETTLED。 */
    public record ClearanceFact(String status) {}

    /** 支付交易事实（组合 7、9）：认定为货款的那笔成功交易。 */
    public record PaymentFact(
            BigDecimal amount, BigDecimal refunded, BigDecimal refunding, BigDecimal disputeLost, boolean refundHold) {}

    /** 跨模块事实（售后、支付、结算、包裹行）；迭代 4 由报表模块只读查询提供。 */
    public record CrossFacts(
            List<LineFact> lines, List<AftersaleFact> aftersales, List<ClearanceFact> clearances, PaymentFact payment) {
        public static final CrossFacts NONE = new CrossFacts(List.of(), List.of(), List.of(), null);

        List<LineFact> safeLines() {
            return lines == null ? List.of() : lines;
        }

        List<AftersaleFact> safeAftersales() {
            return aftersales == null ? List.of() : aftersales;
        }

        List<ClearanceFact> safeClearances() {
            return clearances == null ? List.of() : clearances;
        }
    }

    /**
     * @param componentOverRefunded 退款账本有组件累计已退超过原值
     * @param forwardPickedUp 有正向包裹已有揽收轨迹
     * @param disputeLost 该子单拒付败诉 / 接受被扣回的金额（迭代 4 追加，组合 4：钱由发卡行退回，不进退款账本）
     */
    public record Facts(
            String status,
            String payStatus,
            DeliveryBy deliveryBy,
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
            List<DeliveryFact> deliveries,
            CrossFacts cross,
            BigDecimal disputeLost,
            VirtualFact virtual,
            ServiceFact service,
            FulfillmentType fulfillmentType) {

        /** 履约类型为空（历史调用方）按实物。 */
        public Facts {
            fulfillmentType = FulfillmentType.orPhysical(fulfillmentType);
        }

        /** 不带履约类型的构造（UAT E17 之前，按实物）。 */
        public Facts(
                String status,
                String payStatus,
                DeliveryBy deliveryBy,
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
                List<DeliveryFact> deliveries,
                CrossFacts cross,
                BigDecimal disputeLost,
                VirtualFact virtual,
                ServiceFact service) {
            this(
                    status,
                    payStatus,
                    deliveryBy,
                    payAmount,
                    refundedAmount,
                    refundStatus,
                    ledgerRefunded,
                    outboundAt,
                    shippedAt,
                    deliveredAt,
                    completedAt,
                    completeType,
                    promisedShipBy,
                    promisedDeliveryLatest,
                    addressVersion,
                    cancelRequested,
                    holdCount,
                    componentOverRefunded,
                    forwardPickedUp,
                    deliveries,
                    cross,
                    disputeLost,
                    virtual,
                    service,
                    FulfillmentType.PHYSICAL);
        }

        /** 迭代 6 之前的构造（无工单事实）。 */
        public Facts(
                String status,
                String payStatus,
                DeliveryBy deliveryBy,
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
                List<DeliveryFact> deliveries,
                CrossFacts cross,
                BigDecimal disputeLost,
                VirtualFact virtual) {
            this(
                    status,
                    payStatus,
                    deliveryBy,
                    payAmount,
                    refundedAmount,
                    refundStatus,
                    ledgerRefunded,
                    outboundAt,
                    shippedAt,
                    deliveredAt,
                    completedAt,
                    completeType,
                    promisedShipBy,
                    promisedDeliveryLatest,
                    addressVersion,
                    cancelRequested,
                    holdCount,
                    componentOverRefunded,
                    forwardPickedUp,
                    deliveries,
                    cross,
                    disputeLost,
                    virtual,
                    null);
        }

        /** 迭代 5 之前的构造（无虚拟权益事实：实物子单）。 */
        public Facts(
                String status,
                String payStatus,
                DeliveryBy deliveryBy,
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
                List<DeliveryFact> deliveries,
                CrossFacts cross,
                BigDecimal disputeLost) {
            this(
                    status,
                    payStatus,
                    deliveryBy,
                    payAmount,
                    refundedAmount,
                    refundStatus,
                    ledgerRefunded,
                    outboundAt,
                    shippedAt,
                    deliveredAt,
                    completedAt,
                    completeType,
                    promisedShipBy,
                    promisedDeliveryLatest,
                    addressVersion,
                    cancelRequested,
                    holdCount,
                    componentOverRefunded,
                    forwardPickedUp,
                    deliveries,
                    cross,
                    disputeLost,
                    null);
        }

        /** 迭代 4 之前的构造（无拒付扣回）。 */
        public Facts(
                String status,
                String payStatus,
                DeliveryBy deliveryBy,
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
                List<DeliveryFact> deliveries,
                CrossFacts cross) {
            this(
                    status,
                    payStatus,
                    deliveryBy,
                    payAmount,
                    refundedAmount,
                    refundStatus,
                    ledgerRefunded,
                    outboundAt,
                    shippedAt,
                    deliveredAt,
                    completedAt,
                    completeType,
                    promisedShipBy,
                    promisedDeliveryLatest,
                    addressVersion,
                    cancelRequested,
                    holdCount,
                    componentOverRefunded,
                    forwardPickedUp,
                    deliveries,
                    cross,
                    BigDecimal.ZERO);
        }

        CrossFacts safeCross() {
            return cross == null ? CrossFacts.NONE : cross;
        }
    }

    /** 时长参数（与自动完成同一组 sys_config）。 */
    public record Durations(
            Duration afterDelivered, Duration promiseBuffer, Duration noPromise, Duration sellerShipGrace) {}

    /**
     * 对一张子单按钱货互锁禁止组合逐条判定，返回命中的组合编号（1–14 见类注释，15–17 为服务子单的工单与退款联动）。
     * 自动完成（排除 OPS 与中国站 BUYER_CONFIRMED）才判 5、6，虚拟子单的完成方式不判 5；13、14 只对虚拟子单。
     * 时长参数由调用方传入（签收后、承诺缓冲、无承诺、商家发货宽限）；11 用 now 判定待发货是否超期。
     */
    public static List<Integer> check(Facts f, Durations d, Instant now) {
        List<Integer> hits = new ArrayList<>();
        List<DeliveryFact> ds = f.deliveries() == null ? List.of() : f.deliveries();
        CrossFacts x = f.safeCross();
        if (!"PAID".equals(f.payStatus()) && ds.stream().anyMatch(DeliveryFact::labeledOrLater)) {
            hits.add(1);
        }
        if (violates2(x)) {
            hits.add(2);
        }
        if (!ds.isEmpty() && ds.stream().allMatch(DeliveryFact::stopped) && f.forwardPickedUp()) {
            hits.add(3);
        }
        if (violates4(f)) {
            hits.add(4);
        }
        // 运营代为完成与买家确认收货（中国站，C4-1a，cn-#40）不是自动完成：不看截止时间（规则 5）
        boolean auto = "COMPLETED".equals(f.status())
                && f.completeType() != null
                && !"OPS".equals(f.completeType())
                && !"BUYER_CONFIRMED".equals(f.completeType());
        boolean virtualCompletion = f.completeType() != null && VIRTUAL_COMPLETION.contains(f.completeType());
        if (auto && !virtualCompletion && !completionAllowed(f, d)) {
            hits.add(5);
        }
        if (auto && f.holdCount() > 0) {
            hits.add(6);
        }
        boolean settleable = x.safeClearances().stream().anyMatch(c -> "SETTLEABLE".equals(c.status()));
        if (settleable
                && (x.safeAftersales().stream().anyMatch(AftersaleFact::inProgress)
                        || (x.payment() != null && x.payment().refundHold()))) {
            hits.add(7);
        }
        if (settleable && f.deliveryBy() == DeliveryBy.SELLER && f.deliveredAt() == null) {
            hits.add(8);
        }
        if (f.componentOverRefunded() || paymentOverRefunded(x.payment())) {
            hits.add(9);
        }
        if (x.safeAftersales().stream()
                .anyMatch(a -> "REFUNDED".equals(a.status())
                        && (a.refundOrderStatus() == null || !REFUND_DONE.contains(a.refundOrderStatus())))) {
            hits.add(10);
        }
        if ("WAIT_SHIP".equals(f.status()) && !f.cancelRequested() && shipOverdue(f, d, now)) {
            hits.add(11);
        }
        if (ds.stream().anyMatch(v -> v.outbound() && v.addressVersion() < f.addressVersion())) {
            hits.add(12);
        }
        if (f.virtual() != null) {
            if (violates13(f, x)) {
                hits.add(13);
            }
            if (violates14(f)) {
                hits.add(14);
            }
        }
        if (f.service() != null) {
            // 15 子单已完成但原工单未终结；16 工单失败 / 超期取消却没有联动退款；17 服务费已全退工单仍在途
            if ("COMPLETED".equals(f.status()) && f.service().openOriginal() > 0) {
                hits.add(15);
            }
            if (f.service().failedUnrefunded() > 0) {
                hits.add(16);
            }
            if (f.service().refundedStillOpen() > 0) {
                hits.add(17);
            }
        }
        return hits;
    }

    /** 虚拟子单的完成方式（不按签收 / 承诺送达判定，组合 5 跳过，由组合 14 判定）。 */
    static final Set<String> VIRTUAL_COMPLETION = Set.of("VIRTUAL_SETTLED", "ISSUED_PLUS_N");

    static boolean violates13(Facts f, CrossFacts x) {
        VirtualFact v = f.virtual();
        if ("CLOSED".equals(f.status()) && "PAID".equals(f.payStatus()) && v.units() > 0) {
            if (v.valueDelivered() || v.activeUnits() > 0) {
                return true;
            }
        }
        boolean fullyRefunded = "FULL".equals(f.refundStatus());
        boolean openAftersale = x.safeAftersales().stream().anyMatch(AftersaleFact::inProgress);
        return fullyRefunded && !openAftersale && v.activeUnits() > 0 && !v.valueDelivered();
    }

    static boolean violates14(Facts f) {
        VirtualFact v = f.virtual();
        if ("COMPLETED".equals(f.status()) && "VIRTUAL_SETTLED".equals(f.completeType()) && !v.settled()) {
            return true;
        }
        if (v.staleExpired() > 0) {
            return true;
        }
        return ("SHIPPED".equals(f.status()) || "COMPLETED".equals(f.status())) && v.units() == 0;
    }

    static boolean violates2(CrossFacts x) {
        for (LineFact l : x.safeLines()) {
            BigDecimal refunded = nz(l.unshippedRefunded());
            if (refunded.signum() > 0 && refunded.add(nz(l.outbound())).compareTo(nz(l.quantity())) > 0) {
                return true;
            }
        }
        return false;
    }

    static boolean paymentOverRefunded(PaymentFact p) {
        if (p == null) {
            return false;
        }
        return nz(p.refunded()).add(nz(p.refunding())).add(nz(p.disputeLost())).compareTo(nz(p.amount())) > 0;
    }

    static boolean violates4(Facts f) {
        BigDecimal ledger = nz(f.ledgerRefunded());
        BigDecimal pay = nz(f.payAmount());
        if ("CLOSED".equals(f.status()) && "PAID".equals(f.payStatus())) {
            if (ledger.add(nz(f.disputeLost())).compareTo(pay) < 0
                    || (f.outboundAt() != null && !virtualClosableAfterIssue(f))) {
                return true;
            }
        }
        if (nz(f.refundedAmount()).compareTo(ledger) != 0) {
            return true;
        }
        String expected = ledger.signum() == 0 ? "NONE" : ledger.compareTo(pay) >= 0 ? "FULL" : "PARTIAL";
        if ("CLOSED".equals(f.status())
                && nz(f.disputeLost()).signum() > 0
                && ledger.compareTo(pay) < 0
                && ledger.add(nz(f.disputeLost())).compareTo(pay) >= 0) {
            // 拒付败诉取消的子单：refund_status = CHARGEBACK（拒付扣回，变更 iteration-4 #135）
            expected = "CHARGEBACK";
        }
        return !expected.equals(f.refundStatus() == null ? "NONE" : f.refundStatus());
    }

    /** 发放即写 outbound_at 的虚拟履约类型（券码、数字凭证）；上门服务不在内（变更 iteration-5 #720）。 */
    static final Set<FulfillmentType> ISSUED_ON_OUTBOUND = Set.of(FulfillmentType.VOUCHER, FulfillmentType.CREDENTIAL);

    /**
     * 组合 4“已出库却关闭”的虚拟例外（UAT E17，变更 iteration-5 #720）：券码 / 凭证发放时也写 outbound_at，未核销、未查看时全额退款关单是设计允许的
     * （交易 closeVirtualAllRefunded）。没有权益事实时从严按出库处理；已交付价值时仍命中（同时命中 13）。“账本 + 拒付扣回 ≥ 实付”另行判定，不受影响。
     */
    static boolean virtualClosableAfterIssue(Facts f) {
        return ISSUED_ON_OUTBOUND.contains(f.fulfillmentType())
                && f.virtual() != null
                && !f.virtual().valueDelivered();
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
        if (f.deliveryBy() == DeliveryBy.SELLER) {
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
