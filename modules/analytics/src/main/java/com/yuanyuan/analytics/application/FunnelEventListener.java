package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.domain.FunnelEvents;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.trade.CartItemAdded;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.trade.api.OrderTagApi;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 加购之后的漏斗事件（引流页「交易漏斗分析」：在业务事务提交后通过 Modulith 事件异步转发；平台 SPI 计划 K2 步骤 3）：订阅现有领域事件，转换后写发件箱
 * （{@link ServerEventService#enqueue}），不调用外部、不改交易链路。幂等：发件箱的事件 id 由「领域事件 id + 事件名」确定、唯一键去重（重放不重复），
 * 所以不另登记 ConsumedEventGuard。开关 {@code analytics.posthog} 关闭时直接返回。
 *
 * <ul>
 *   <li>CartItemAdded → cart_item_added（登录买家；游客加购由 web-buyer 记）：cart_amount 为本次加购行金额（事件不带整车金额）
 *   <li>OrderCreated → order_submitted（父单）：amount 应付、discount 优惠合计；payment_method 转发时按父单号补（web-buyer 提交时记下）
 *   <li>OrderPaid → order_paid（子单）：attributed_source 转发时取订单归因（最后非直接），避免与归因监听器的先后竞争
 *   <li>PayFailed → payment_failed：error_code 为失败原因枚举名
 *   <li>OrderShipped（allShipped）/ OrderDelivered → order_shipped / order_delivered：hours_since_paid 在转发前按 order_paid 的时间算
 * </ul>
 *
 * <p>测试商品的加购与测试单的全部事件不转发（变更 iteration-5 #1056）。
 */
@Component
class FunnelEventListener {

    private final ServerEventService events;
    private final FunnelTiming timing;
    private final OrderTagApi orderTags;

    FunnelEventListener(ServerEventService events, FunnelTiming timing, OrderTagApi orderTags) {
        this.orderTags = orderTags;
        this.events = events;
        this.timing = timing;
    }

    @ApplicationModuleListener
    void on(CartItemAdded e) {
        if (e.testProduct()) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("offer_id", e.offerId());
        p.put("product_id", e.productId());
        BigDecimal qty = e.quantity() == null ? null : e.quantity().value();
        p.put("quantity", qty);
        if (qty != null && e.currentPrice() != null) {
            p.put("cart_amount", e.currentPrice().amount().multiply(qty));
        }
        events.enqueue(FunnelEvents.CART_ITEM_ADDED, e.eventId(), null, e.userId(), e.bizNo(), p, e.occurredAt());
    }

    @ApplicationModuleListener
    void on(OrderCreated e) {
        if (e.testOrder()) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("amount", amount(e.payAmount()));
        BigDecimal discount = BigDecimal.ZERO;
        if (e.discounts() != null) {
            for (OrderCreated.AppliedDiscount d : e.discounts()) {
                if (d.amount() != null) {
                    discount = discount.add(d.amount().amount().abs());
                }
            }
        }
        p.put("discount", discount);
        events.enqueue(FunnelEvents.ORDER_SUBMITTED, e.eventId(), null, e.userId(), e.bizNo(), p, e.occurredAt());
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        if (e.testOrder()) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("order_no", e.bizNo());
        p.put("pay_amount", amount(e.payAmount()));
        events.enqueue(FunnelEvents.ORDER_PAID, e.eventId(), null, e.userId(), e.bizNo(), p, e.occurredAt());
    }

    @ApplicationModuleListener
    void on(PayFailed e) {
        if (e.userId() <= 0 || orderTags.isTestOrder(e.parentOrderNo())) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("error_code", e.failReason());
        events.enqueue(
                FunnelEvents.PAYMENT_FAILED, e.eventId(), null, e.userId(), e.parentOrderNo(), p, e.occurredAt());
    }

    @ApplicationModuleListener
    void on(OrderShipped e) {
        if (!e.allShipped() || orderTags.isTestOrder(e.orderNo())) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        timing.hoursSincePaid(e.orderNo(), e.shippedAt() == null ? e.occurredAt() : e.shippedAt())
                .ifPresent(h -> p.put("hours_since_paid", h));
        events.enqueue(FunnelEvents.ORDER_SHIPPED, e.eventId(), null, e.buyerId(), e.orderNo(), p, e.occurredAt());
    }

    @ApplicationModuleListener
    void on(OrderDelivered e) {
        if (orderTags.isTestOrder(e.orderNo())) {
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        timing.hoursSincePaid(e.orderNo(), e.deliveredAt() == null ? e.occurredAt() : e.deliveredAt())
                .ifPresent(h -> p.put("hours_since_paid", h));
        events.enqueue(FunnelEvents.ORDER_DELIVERED, e.eventId(), null, e.buyerId(), e.orderNo(), p, e.occurredAt());
    }

    /** 付款后才标为测试单：还没转发的漏斗事件不再发；已经发出去的收不回。 */
    @ApplicationModuleListener
    void on(OrderMarkedTest e) {
        events.dropPending(e.bizNo(), "test order");
        events.dropPending(e.parentOrderNo(), "test order");
    }

    private static BigDecimal amount(Money m) {
        return m == null ? null : m.amount();
    }
}
