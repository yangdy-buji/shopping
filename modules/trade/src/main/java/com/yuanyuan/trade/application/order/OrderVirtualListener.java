package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.fulfillment.CredentialViewed;
import com.yuanyuan.events.fulfillment.FulfillmentFailed;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.VoucherExpired;
import com.yuanyuan.events.fulfillment.VoucherRedeemed;
import com.yuanyuan.events.fulfillment.VoucherRedemptionReversed;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 虚拟子单推进（交易“消费的事件”：FulfillmentSucceeded / FulfillmentFailed / VoucherExpired / CredentialViewed；专题“虚拟商品与租赁”
 * “订单状态”；迭代 5 切片 5A，变更 iteration-5 #19、#20）：
 * <ul>
 *   <li>FulfillmentSucceeded：WAIT_SHIP → SHIPPED（买家看到 Ready to use / Code issued）；凭证设 auto_complete_at = 发放 + N 天（默认 3 天），
 *       服务券不设（按权益终态完成）
 *   <li>FulfillmentFailed：订单日志（客服待办由履约异常队列承担）
 *   <li>VoucherRedeemed、VoucherExpired、CredentialViewed：读履约交付事实，权益到终态即完成（VIRTUAL_SETTLED）
 * </ul>
 * 退款后的完成 / 关单在 {@link OrderAftersaleListener}。
 */
@Component
class OrderVirtualListener {

    private static final Logger log = LoggerFactory.getLogger(OrderVirtualListener.class);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final OrderProgressMapper progress;
    private final OrderCompletionService completion;
    private final FulfillmentApi fulfillment;
    private final Clock clock;

    OrderVirtualListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            OrderProgressMapper progress,
            OrderCompletionService completion,
            FulfillmentApi fulfillment,
            Clock clock) {
        this.guard = guard;
        this.orders = orders;
        this.progress = progress;
        this.completion = completion;
        this.fulfillment = fulfillment;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(FulfillmentSucceeded e) {
        if (!guard.firstTime(e.eventId(), "trade.fulfillmentSucceeded")) {
            return;
        }
        TradeOrderRow o = orders.order(e.orderNo());
        if (o == null) {
            log.error("FulfillmentSucceeded for unknown order: order={}", e.orderNo());
            return;
        }
        if (!OrderStatus.WAIT_SHIP.name().equals(o.status)) {
            if (!OrderStatus.SHIPPED.name().equals(o.status)
                    && !OrderStatus.COMPLETED.name().equals(o.status)) {
                log.error(
                        "illegal_transition: FulfillmentSucceeded on order in status {}, manual review required: order={}",
                        o.status,
                        o.orderNo);
            }
            return;
        }
        Instant at = e.fulfilledAt() == null ? e.occurredAt() : e.fulfilledAt();
        Instant deadline = null;
        if (e.type() == FulfillmentType.CREDENTIAL) {
            FulfillmentApi.VirtualOrderState st = fulfillment.virtualState(o.orderNo);
            int days = st == null || st.autoCompleteDays() <= 0 ? 3 : st.autoCompleteDays();
            deadline = at.plus(Duration.ofDays(days));
        }
        LocalDateTime now = now();
        if (progress.markShipped(
                        o.orderNo,
                        utc(at),
                        utc(deadline),
                        completion.afterDelivered().toSeconds(),
                        now)
                == 1) {
            orders.log(
                    o.orderNo,
                    OrderStatus.WAIT_SHIP.name(),
                    OrderStatus.SHIPPED.name(),
                    OrderTrigger.SHIP.name(),
                    "SYSTEM",
                    null,
                    e.fulfillmentNo(),
                    now);
        }
    }

    @ApplicationModuleListener
    void on(FulfillmentFailed e) {
        if (!guard.firstTime(e.eventId(), "trade.fulfillmentFailed")) {
            return;
        }
        TradeOrderRow o = orders.order(e.orderNo());
        if (o == null) {
            return;
        }
        LocalDateTime now = now();
        orders.log(
                o.orderNo,
                o.status,
                o.status,
                "FULFILLMENT_FAILED",
                "SYSTEM",
                null,
                e.error() + (e.manualRequired() ? ":MANUAL" : ":RETRY"),
                now);
        if (e.manualRequired()) {
            log.warn("ALERT virtual fulfillment needs manual handling: order={} error={}", o.orderNo, e.error());
        }
    }

    @ApplicationModuleListener
    void on(VoucherRedeemed e) {
        if (guard.firstTime(e.eventId(), "trade.voucherRedeemed")) {
            completion.completeVirtualIfSettled(e.orderNo());
        }
    }

    @ApplicationModuleListener
    void on(VoucherRedemptionReversed e) {
        if (guard.firstTime(e.eventId(), "trade.voucherReversed")) {
            completion.reopenVirtualIfUnsettled(e.orderNo());
        }
    }

    @ApplicationModuleListener
    void on(VoucherExpired e) {
        if (guard.firstTime(e.eventId(), "trade.voucherExpired")) {
            completion.completeVirtualIfSettled(e.orderNo());
        }
    }

    @ApplicationModuleListener
    void on(CredentialViewed e) {
        if (e.allViewed() && guard.firstTime(e.eventId(), "trade.credentialViewed")) {
            completion.completeVirtualIfSettled(e.orderNo());
        }
    }

    private LocalDateTime now() {
        return utc(clock.instant());
    }

    private static LocalDateTime utc(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
