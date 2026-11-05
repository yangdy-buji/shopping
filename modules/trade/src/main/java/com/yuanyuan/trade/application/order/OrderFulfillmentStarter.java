package com.yuanyuan.trade.application.order;

import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 支付成功后建履约单（迭代 3 变更 #10、#113）：监听本模块的 OrderPaid，在支付推进事务提交后调用 {@link FulfillmentApi#fulfill}。
 *
 * <p>不放进支付推进的同一事务：fulfill 校验失败（如库存分配缺失）会把整个支付成功推进回滚，钱已收而订单停在待支付。放在事件监听里，
 * 失败时事件发布登记保持未完成并重投；履约按 (orderNo, periodNo, type) 幂等，重复调用安全。钱货互锁“先收钱再发货”仍成立：
 * OrderPaid 只在支付推进提交后发出。
 */
@Component
class OrderFulfillmentStarter {

    private static final Logger log = LoggerFactory.getLogger(OrderFulfillmentStarter.class);

    private final OrderLines orders;
    private final FulfillmentApi fulfillment;

    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;

    OrderFulfillmentStarter(
            OrderLines orders,
            FulfillmentApi fulfillment,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions) {
        this.extDefinitions = extDefinitions;
        this.orders = orders;
        this.fulfillment = fulfillment;
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        // 迭代 5 切片 5A：服务券、数字凭证子单同一入口建履约单（发券 / 发凭证），结果由 FulfillmentSucceeded / FulfillmentFailed 回推
        TradeOrderRow o = orders.order(e.bizNo());
        if (o == null || OrderStatus.CLOSED.name().equals(o.status)) {
            // 付款后已全额取消关单（如冷静期一键取消先于本监听执行）：不再建履约单
            log.info("skip fulfill for closed or missing order: order={}", e.bizNo());
            return;
        }
        ParentOrderRow p = orders.parent(e.parentOrderNo());
        fulfillment.fulfill(FulfillCommands.of(p, o, orders.itemsOf(o.orderNo), e.paidAt(), extDefinitions.all()));
    }
}
