package com.yuanyuan.trade.application.order;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

/** 变更 iteration-5 #830：自动完成的暂停与恢复先锁子单行，再读写原因表与暂停标记。 */
class OrderCompletionLockingTest {

    final OrderProgressMapper progress = mock(OrderProgressMapper.class);
    final OrderLines orders = mock(OrderLines.class);
    final SysConfig config = mock(SysConfig.class);
    final OrderCompletionService service = new OrderCompletionService(
            progress,
            orders,
            config,
            mock(ApplicationEventPublisher.class),
            Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC),
            mock(FulfillmentApi.class),
            mock(com.yuanyuan.fulfillment.api.PickupApi.class));

    @Test
    void pauseLocksTheOrderBeforeWritingTheHold() {
        TradeOrderRow o = new TradeOrderRow();
        o.status = "SHIPPED";
        when(orders.requireOrder("S1")).thenReturn(o);
        when(progress.insertHold(anyString(), anyString(), anyString(), any())).thenReturn(1);

        service.pause("S1", AutoCompleteHoldReason.values()[0], "AS1", "SYSTEM");

        InOrder order = inOrder(progress, orders);
        order.verify(progress).lockOrder("S1");
        order.verify(orders).requireOrder("S1");
        order.verify(progress).insertHold(anyString(), anyString(), anyString(), any());
        order.verify(progress).markHeld(anyString(), any());
    }

    @Test
    void resumeLocksTheOrderBeforeDeletingAndCounting() {
        when(progress.deleteHold(anyString(), anyString(), anyString())).thenReturn(1);
        when(progress.countHolds("S1")).thenReturn(0);
        when(config.getDuration(anyString(), any())).thenReturn(Duration.ofDays(3));

        service.resume("S1", AutoCompleteHoldReason.values()[0], "AS1", "SYSTEM");

        InOrder order = inOrder(progress);
        order.verify(progress).lockOrder("S1");
        order.verify(progress).deleteHold(anyString(), anyString(), anyString());
        order.verify(progress).countHolds("S1");
        order.verify(progress).release(anyString(), any(), any());
    }
}
