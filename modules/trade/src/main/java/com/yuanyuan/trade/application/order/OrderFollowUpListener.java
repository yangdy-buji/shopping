package com.yuanyuan.trade.application.order;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.events.trade.CartItemRemoved;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.trade.application.cart.CartModel;
import com.yuanyuan.trade.application.cart.CartStores;
import com.yuanyuan.trade.application.tax.TaxRecalcService;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 交易订阅自身事件的后续动作（失败经事件发布登记重试，不阻塞主流程）：
 * <ul>
 *   <li>OrderCreated：按“user_id + cart_item_id”删除本次结算选中的购物车行（其他项不受影响），发 CartItemRemoved（reason = ORDERED）</li>
 *   <li>OrderPaid：把子单的税务计算提交为正式交易（TaxProvider.commit，幂等键 calculationId）；降级估算的子单登记到税务补算
 *       （order_tax_recalc），由补算任务 trade.tax-recalc 在 Stripe Tax 可用时重算后再提交（变更 #99、#101）</li>
 * </ul>
 */
@Component
class OrderFollowUpListener {

    private final ConsumedEventGuard guard;
    private final CartStores carts;
    private final OrderLines orders;
    private final TaxProvider tax;
    private final TaxRecalcService taxRecalc;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderFollowUpListener(
            ConsumedEventGuard guard,
            CartStores carts,
            OrderLines orders,
            TaxProvider tax,
            TaxRecalcService taxRecalc,
            ApplicationEventPublisher events,
            Clock clock) {
        this.guard = guard;
        this.carts = carts;
        this.orders = orders;
        this.tax = tax;
        this.taxRecalc = taxRecalc;
        this.events = events;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(OrderCreated e) {
        if (e.cartItemIds() == null
                || e.cartItemIds().isEmpty()
                || !guard.firstTime(e.eventId(), "trade.cartOrdered")) {
            return;
        }
        List<CartModel.Line> removed = carts.deleteUserLines(e.userId(), e.cartItemIds());
        for (CartModel.Line l : removed) {
            events.publishEvent(new CartItemRemoved(
                    UUID.randomUUID().toString(),
                    String.valueOf(e.userId()),
                    clock.instant(),
                    e.userId(),
                    l.lineKey,
                    l.offerId,
                    "ORDERED",
                    BizCoded.NONE));
        }
    }

    // 调税务渠道（外部 HTTP）：不包在监听事务里、走慢监听通道；幂等靠渠道层按 calculationId（变更 iteration-5 #846），不写消费记录
    @Async(ListenerExecutors.SLOW)
    @TransactionalEventListener
    void on(OrderPaid e) {
        if (e.taxEstimated()) {
            // 登记幂等（INSERT IGNORE），不需要消费记录
            taxRecalc.enroll(e.bizNo());
            return;
        }
        Set<String> calculations = new LinkedHashSet<>();
        for (AmountDetailRow d : orders.detailsOf(e.bizNo())) {
            if ("TAX".equals(d.type) && d.sourceId != null && !d.sourceId.isBlank()) {
                calculations.add(d.sourceId);
            }
        }
        for (String calc : calculations) {
            tax.commit(calc, e.bizNo());
        }
    }
}
