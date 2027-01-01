package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 拒付败诉 / 接受后取消未出库子单（变更 iteration-4 #130，用户决定 2026-11-02：按主流电商做法——钱已由发卡行扣回给买家，商家不再发货）。
 *
 * <p>DisputeClosed（LOST / ACCEPTED）时，父单下每张子单按 pricing-core {@link DisputeSplit}（与台账、结算、税务冲回同一口径）判定：
 * 拒付份额 + 已退 ≥ 实付（整笔扣回）、子单 WAIT_SHIP 且未出库、没有进行中的售后、所有正向发货单都还没有出库件 → 自动取消：
 *
 * <ol>
 *   <li>同步调履约 interceptDelivery 拦截全部剩余行（先锁货；已买面单由履约作废）；任一行拦截失败（并发出库）→ 不关单，告警转人工
 *   <li>库存 {@link StockApi#releaseUnshipped} 把已扣减未出库的数量释放回可售（幂等键 拒付号:子单号）
 *   <li>子单条件更新 WAIT_SHIP → CLOSED（close_reason = DISPUTE_LOST，refund_status = CHARGEBACK 拒付扣回）；退款账本与 refunded_amount 不变——
 *       钱是发卡行扣回的，不是售后退款，扣回金额记在 trade_order_dispute（钱货巡检组合 4 按“账本已退 + 拒付扣回 ≥ 实付”判定）
 *   <li>发 OrderClosed（reason = DISPUTE_LOST，wasPaid = true）：结算据此把该子单剩余合同负债冲到 DISPUTE_LOSS；通知按关单站内信
 * </ol>
 * 部分拒付、已出库 / 部分出库、售后进行中的子单保持现状：发货单仍是拒付暂停，由运营在“拒付暂停”队列人工处理。
 * 整个处理与事件消费登记在同一事务内，失败整体回滚由事件发布登记重投。
 */
@Component
class DisputeLossCloser {

    private static final Logger log = LoggerFactory.getLogger(DisputeLossCloser.class);
    static final Set<DeliveryStatus> NOT_OUT = Set.of(
            DeliveryStatus.PENDING_LABEL,
            DeliveryStatus.PENDING_SELLER_SHIP,
            DeliveryStatus.PENDING_PICKUP_PREP,
            DeliveryStatus.READY_FOR_PICKUP,
            DeliveryStatus.PENDING_INSTANT_PREP,
            DeliveryStatus.READY_FOR_RIDER,
            DeliveryStatus.LABELED);
    static final Set<DeliveryStatus> STOPPED = Set.of(DeliveryStatus.INTERCEPTED, DeliveryStatus.CANCELLED);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final OrderProgressMapper progress;
    private final DisputeShares shares;
    private final FulfillmentApi fulfillment;
    private final StockApi stock;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    DisputeLossCloser(
            ConsumedEventGuard guard,
            OrderLines orders,
            OrderProgressMapper progress,
            DisputeShares shares,
            FulfillmentApi fulfillment,
            StockApi stock,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.guard = guard;
        this.orders = orders;
        this.progress = progress;
        this.shares = shares;
        this.fulfillment = fulfillment;
        this.stock = stock;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!loss(e.outcome())
                || e.parentOrderNo() == null
                || !guard.firstTime(e.eventId(), "trade.disputeLossClose")) {
            return;
        }
        List<TradeOrderRow> subs = orders.ordersOf(e.parentOrderNo()).stream()
                .filter(o -> o.paidAt != null)
                .toList();
        // 与台账、税务冲回同一拆分（按子单剩余额；台账已结案时读台账）
        Map<String, DisputeSplit.Part> parts = shares.parts(e.disputeNo(), e.amount(), subs);
        for (TradeOrderRow o : subs) {
            DisputeSplit.Part p = parts.get(o.orderNo);
            String skip = skipReason(o, p);
            if (skip == null) {
                skip = closeOne(o, e.disputeNo());
            }
            if (skip != null && !"CLOSED".equals(skip)) {
                orders.log(
                        o.orderNo,
                        o.status,
                        o.status,
                        "DISPUTE_LOST_MANUAL",
                        OperatorType.SYSTEM.name(),
                        null,
                        e.disputeNo() + ":" + skip,
                        now());
                log.warn(
                        "dispute {} {}: order {} not auto-canceled ({}), manual handling required",
                        e.disputeNo(),
                        e.outcome(),
                        o.orderNo,
                        skip);
            }
        }
    }

    static boolean loss(String outcome) {
        return "LOST".equals(outcome) || "ACCEPTED".equals(outcome);
    }

    /**
     * 不满足自动取消条件的原因；null = 满足。CLOSED / COMPLETED 等已终结的子单返回 "CLOSED"（不处理也不告警）。
     */
    static String skipReason(TradeOrderRow o, DisputeSplit.Part p) {
        if (!OrderStatus.WAIT_SHIP.name().equals(o.status)) {
            return OrderStatus.CLOSED.name().equals(o.status) ? "CLOSED" : "NOT_WAIT_SHIP";
        }
        if (o.outboundAt != null) {
            return "OUTBOUND";
        }
        if ("IN_PROGRESS".equals(o.aftersaleStatus)) {
            return "AFTERSALE_IN_PROGRESS";
        }
        BigDecimal pay = nz(o.payAmount);
        BigDecimal covered = (p == null ? BigDecimal.ZERO : p.amount().amount()).add(nz(o.refundedAmount));
        if (pay.signum() <= 0 || covered.compareTo(pay) < 0) {
            return "PARTIAL_DISPUTE";
        }
        return null;
    }

    /** @return null = 已取消；否则为转人工原因 */
    private String closeOne(TradeOrderRow o, String disputeNo) {
        List<DeliveryView> ds = fulfillment.listDeliveries(o.orderNo).stream()
                .filter(d -> "NORMAL".equals(d.deliveryType()))
                .toList();
        for (DeliveryView d : ds) {
            boolean anyShipped = d.items().stream()
                    .anyMatch(i -> i.shippedQuantity() != null
                            && i.shippedQuantity().value().signum() > 0);
            if (anyShipped || !(NOT_OUT.contains(d.status()) || STOPPED.contains(d.status()))) {
                return "OUTBOUND";
            }
        }
        List<InterceptLine> lines = interceptLines(orders.itemsOf(o.orderNo), ds);
        if (!lines.isEmpty()) {
            InterceptResultView r = fulfillment.interceptDelivery(
                    new FulfillmentApi.InterceptCommand("DL" + ids.nextId(), o.orderNo, lines));
            if (r.pending() || r.lines().stream().anyMatch(l -> !l.success())) {
                // 并发出库（极少见：拒付暂停期间出库入口已拒绝）：已拦截的行释放库存，子单不关，转人工
                stock.releaseUnshipped(disputeNo + ":" + o.orderNo, o.orderNo);
                log.error(
                        "dispute {} intercept incomplete for order {}, manual handling required", disputeNo, o.orderNo);
                return "INTERCEPT_FAILED";
            }
        }
        stock.releaseUnshipped(disputeNo + ":" + o.orderNo, o.orderNo);
        LocalDateTime now = now();
        if (progress.closeDisputeLost(o.orderNo, now) == 0) {
            throw new IllegalStateException("order changed concurrently: " + o.orderNo);
        }
        orders.log(
                o.orderNo,
                OrderStatus.WAIT_SHIP.name(),
                OrderStatus.CLOSED.name(),
                OrderTrigger.DISPUTE_LOST.name(),
                OperatorType.SYSTEM.name(),
                null,
                disputeNo,
                now);
        events.publishEvent(new OrderClosed(
                UUID.randomUUID().toString(),
                o.orderNo,
                clock.instant(),
                o.parentOrderNo,
                o.userId,
                o.sellerId,
                CloseReason.DISPUTE_LOST.name(),
                true,
                OrderEvents.lines(orders.itemsOf(o.orderNo)),
                o.bizCode));
        return null;
    }

    /** 拦截行：发货单里出现的行，数量 = 行件数 − 已退件数（交付前已退的件已被售后拦截）。 */
    static List<InterceptLine> interceptLines(List<OrderItemRow> items, List<DeliveryView> ds) {
        Set<Long> inDelivery = ds.stream()
                .filter(d -> NOT_OUT.contains(d.status()))
                .flatMap(d -> d.items().stream())
                .map(FulfillmentApi.DeliveryItemView::itemId)
                .collect(Collectors.toSet());
        List<InterceptLine> out = new ArrayList<>();
        for (OrderItemRow i : items) {
            if (!inDelivery.contains(i.itemId)) {
                continue;
            }
            BigDecimal left = nz(i.quantity).subtract(nz(i.refundedQuantity));
            if (left.signum() > 0) {
                out.add(new InterceptLine(i.itemId, new Quantity(left)));
            }
        }
        return out;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
