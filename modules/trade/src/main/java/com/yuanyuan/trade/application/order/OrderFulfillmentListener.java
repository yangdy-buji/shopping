package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageDelivered;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.fulfillment.PackageRecovered;
import com.yuanyuan.events.fulfillment.PackageReturnedToSender;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.PackageTrackingRecovered;
import com.yuanyuan.events.fulfillment.ShipmentPickedUp;
import com.yuanyuan.events.fulfillment.WorkOrderCancelled;
import com.yuanyuan.events.fulfillment.WorkOrderCompleted;
import com.yuanyuan.events.fulfillment.WorkOrderCreated;
import com.yuanyuan.events.fulfillment.WorkOrderFailed;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 交易消费履约事件推进子单（交易“订单状态机”“订单完成判定”；专题“交易状态机与钱货一致性”§5-4 消费事件时校验状态）：
 * <ul>
 *   <li>PackageShipped：记首个包裹出库时间 outbound_at（改地址与付款后取消的“已出库”判定）
 *   <li>OrderShipped（allShipped）：WAIT_SHIP → SHIPPED、shipped_at；平台配送设 auto_complete_at，商家配送等首条揽收（ShipmentPickedUp）
 *   <li>OrderDelivered：delivered_at，截止 = min(当前, 签收 + T2)；PackageDelivered：行级 signed_at（售后期按行起算）
 *   <li>LogisticsException / PackageReturnedToSender / PackageLost：写暂停原因（bizNo = 包裹号）；PackageTrackingRecovered 解除 LOGISTICS_EXCEPTION，
 *       PackageRecovered 解除 PACKAGE_LOST（RETURN_TO_SENDER 与 PACKAGE_LOST 另在对应售后退款 / 补发完成后解除）
 * </ul>
 * 不允许的迁移（如已关闭的子单收到 OrderShipped，禁止组合 2 / 3）记 illegal_transition 日志并告警，不覆盖、不重试。
 *
 * <p>承运商轨迹里的时间早于子单付款时间时（测试环境的模拟轨迹、承运商时钟错误），发货 / 签收时间改按收到事件的时间记，并记 WARN
 * （后台验收 2026-12-18 D7）：付款前不可能发货或签收，时间线不能倒序。
 */
@Component
class OrderFulfillmentListener {

    private static final Logger log = LoggerFactory.getLogger(OrderFulfillmentListener.class);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final OrderProgressMapper progress;
    private final OrderCompletionService completion;
    private final Clock clock;

    OrderFulfillmentListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            OrderProgressMapper progress,
            OrderCompletionService completion,
            Clock clock) {
        this.guard = guard;
        this.orders = orders;
        this.progress = progress;
        this.completion = completion;
        this.clock = clock;
    }

    /**
     * 履约事件里的业务时间：为空取事件时间；早于付款时间（{@code paidAt} 非空）时也取事件时间（D7）。
     *
     * @param reported 事件带的承运商时间，可空
     * @param received 事件发生（收到）的时间
     */
    static Instant notBeforePaid(Instant reported, Instant received, LocalDateTime paidAt) {
        if (reported == null) {
            return received;
        }
        if (paidAt != null && reported.isBefore(paidAt.toInstant(ZoneOffset.UTC))) {
            return received;
        }
        return reported;
    }

    private Instant eventTime(String orderNo, TradeOrderRow known, Instant reported, Instant received, String kind) {
        TradeOrderRow o = known != null ? known : reported == null ? null : orders.order(orderNo);
        Instant at = notBeforePaid(reported, received, o == null ? null : o.paidAt);
        if (reported != null && at != reported) {
            log.warn(
                    "{} time {} is before payment, using event receipt time {}: order={}", kind, reported, at, orderNo);
        }
        return at;
    }

    @ApplicationModuleListener
    void on(PackageShipped e) {
        if (!guard.firstTime(e.eventId(), "trade.packageShipped")) {
            return;
        }
        progress.markOutbound(
                e.orderNo(), utc(eventTime(e.orderNo(), null, e.shippedAt(), e.occurredAt(), "shipped")), now());
    }

    @ApplicationModuleListener
    void on(OrderShipped e) {
        if (!e.allShipped() || !guard.firstTime(e.eventId(), "trade.orderShipped")) {
            return;
        }
        TradeOrderRow o = orders.order(e.orderNo());
        if (o == null) {
            log.error("OrderShipped for unknown order: order={}", e.orderNo());
            return;
        }
        if (!OrderStatus.WAIT_SHIP.name().equals(o.status)) {
            if (!OrderStatus.SHIPPED.name().equals(o.status)
                    && !OrderStatus.COMPLETED.name().equals(o.status)) {
                log.error(
                        "illegal_transition: OrderShipped on order in status {}, manual review required: order={}",
                        o.status,
                        o.orderNo);
            }
            return;
        }
        Instant shippedAt = eventTime(o.orderNo, o, e.shippedAt(), e.occurredAt(), "shipped");
        Instant deadline = e.deliveryBy() == DeliveryBy.SELLER
                ? null
                : OrderCompletionService.shippedDeadline(
                        o.promisedDeliveryTo, shippedAt, completion.promiseBuffer(), completion.noPromise());
        LocalDateTime now = now();
        if (progress.markShipped(
                        o.orderNo,
                        utc(shippedAt),
                        utc(deadline),
                        completion.afterDelivered().toSeconds(),
                        now)
                == 1) {
            orders.log(
                    o.orderNo,
                    OrderStatus.WAIT_SHIP.name(),
                    OrderStatus.SHIPPED.name(),
                    "SHIP",
                    "SYSTEM",
                    null,
                    String.join(",", e.deliveryNos() == null ? java.util.List.of() : e.deliveryNos()),
                    now);
        }
    }

    @ApplicationModuleListener
    void on(ShipmentPickedUp e) {
        if (e.deliveryBy() != DeliveryBy.SELLER || !guard.firstTime(e.eventId(), "trade.shipmentPickedUp")) {
            return;
        }
        TradeOrderRow o = orders.order(e.orderNo());
        if (o == null) {
            return;
        }
        Instant at = e.pickedUpAt() == null ? e.occurredAt() : e.pickedUpAt();
        Instant deadline = OrderCompletionService.pickedUpDeadline(
                o.promisedDeliveryTo,
                o.promisedShipBy == null ? null : o.promisedShipBy.toInstant(ZoneOffset.UTC),
                at,
                completion.promiseBuffer(),
                completion.noPromise());
        progress.setAutoCompleteIfAbsent(o.orderNo, utc(deadline), now());
    }

    @ApplicationModuleListener
    void on(OrderDelivered e) {
        if (!guard.firstTime(e.eventId(), "trade.orderDelivered")) {
            return;
        }
        Instant at = eventTime(e.orderNo(), null, e.deliveredAt(), e.occurredAt(), "delivered");
        if (progress.markDelivered(e.orderNo(), utc(at), utc(at.plus(completion.afterDelivered())), now()) == 0) {
            log.error("illegal_transition: OrderDelivered on missing or closed order: order={}", e.orderNo());
        }
    }

    @ApplicationModuleListener
    void on(PackageDelivered e) {
        if (!guard.firstTime(e.eventId(), "trade.packageDelivered")) {
            return;
        }
        Instant at = eventTime(e.orderNo(), null, e.deliveredAt(), e.occurredAt(), "signed");
        progress.signItems(e.orderNo(), e.itemIds(), utc(at), now());
    }

    @ApplicationModuleListener
    void on(LogisticsException e) {
        if (guard.firstTime(e.eventId(), "trade.logisticsException")) {
            completion.pause(e.orderNo(), AutoCompleteHoldReason.LOGISTICS_EXCEPTION, e.packageNo(), "SYSTEM");
        }
    }

    @ApplicationModuleListener
    void on(PackageTrackingRecovered e) {
        if (guard.firstTime(e.eventId(), "trade.packageTrackingRecovered")) {
            completion.resume(e.orderNo(), AutoCompleteHoldReason.LOGISTICS_EXCEPTION, e.packageNo(), "SYSTEM");
        }
    }

    @ApplicationModuleListener
    void on(PackageReturnedToSender e) {
        if (guard.firstTime(e.eventId(), "trade.packageReturnedToSender")) {
            completion.pause(e.orderNo(), AutoCompleteHoldReason.RETURN_TO_SENDER, e.packageNo(), "SYSTEM");
        }
    }

    @ApplicationModuleListener
    void on(PackageLost e) {
        if (guard.firstTime(e.eventId(), "trade.packageLost")) {
            completion.pause(e.orderNo(), AutoCompleteHoldReason.PACKAGE_LOST, e.packageNo(), "SYSTEM");
        }
    }

    @ApplicationModuleListener
    void on(PackageRecovered e) {
        if (guard.firstTime(e.eventId(), "trade.packageRecovered")) {
            completion.resume(e.orderNo(), AutoCompleteHoldReason.PACKAGE_LOST, e.packageNo(), "SYSTEM");
        }
    }

    // ---------------- 上门服务（迭代 6 切片 6A）：未终结工单暂停自动完成，bizNo = 工单号；全部解除才恢复计时

    @ApplicationModuleListener
    void on(WorkOrderCreated e) {
        if (!guard.firstTime(e.eventId(), "trade.workOrderCreated")) {
            return;
        }
        TradeOrderRow o = orders.order(e.orderNo());
        // 返工单可能发生在子单已完成之后：不重开订单（变更 iteration-5 #130）
        if (o == null
                || !List.of(OrderStatus.WAIT_SHIP.name(), OrderStatus.SHIPPED.name())
                        .contains(o.status)) {
            return;
        }
        completion.pause(e.orderNo(), AutoCompleteHoldReason.SERVICE_PENDING, e.bizNo(), "SYSTEM");
    }

    @ApplicationModuleListener
    void on(WorkOrderCompleted e) {
        if (guard.firstTime(e.eventId(), "trade.workOrderCompleted")) {
            completion.resume(e.orderNo(), AutoCompleteHoldReason.SERVICE_PENDING, e.bizNo(), "SYSTEM");
        }
    }

    @ApplicationModuleListener
    void on(WorkOrderCancelled e) {
        if (guard.firstTime(e.eventId(), "trade.workOrderCancelled")) {
            completion.resume(e.orderNo(), AutoCompleteHoldReason.SERVICE_PENDING, e.bizNo(), "SYSTEM");
        }
    }

    @ApplicationModuleListener
    void on(WorkOrderFailed e) {
        if (guard.firstTime(e.eventId(), "trade.workOrderFailed")) {
            completion.resume(e.orderNo(), AutoCompleteHoldReason.SERVICE_PENDING, e.bizNo(), "SYSTEM");
        }
    }

    private LocalDateTime now() {
        return utc(clock.instant());
    }

    private static LocalDateTime utc(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
