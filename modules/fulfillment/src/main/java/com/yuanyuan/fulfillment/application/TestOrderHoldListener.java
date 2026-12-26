package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 付款后才补标的测试单：还没出库的发货单补上暂停，与下单时就带标的一致，由运营放行（变更 iteration-5 #1056）。 */
@Component
class TestOrderHoldListener {

    private static final Logger log = LoggerFactory.getLogger(TestOrderHoldListener.class);

    private final FulfillmentStore s;
    private final ConsumedEventGuard guard;

    TestOrderHoldListener(FulfillmentStore s, ConsumedEventGuard guard) {
        this.s = s;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(OrderMarkedTest e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.testOrderHold")) {
            return;
        }
        int held = s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("risk_hold", 1)
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("order_no", e.bizNo())
                        .in("status", FulfillmentStore.INTERCEPTABLE)
                        .eq("risk_hold", 0));
        log.info("test order hold: order={} deliveries={}", e.bizNo(), held);
    }
}
