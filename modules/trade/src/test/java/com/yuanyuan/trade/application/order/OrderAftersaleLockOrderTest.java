package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 锁序约定（review 跟进 C，变更 iteration-4 #192）：售后状态变化与售后退款两个监听都先锁 trade_order 子单行，再写 order_item，
 * 并发处理同一子单时只会排队、不会互相死锁。
 */
class OrderAftersaleLockOrderTest {

    static final Instant NOW = Instant.parse("2026-11-02T10:00:00Z");

    ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    OrderLines orders = mock(OrderLines.class);
    OrderProgressMapper progress = mock(OrderProgressMapper.class);
    RefundLedger ledger = mock(RefundLedger.class);
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    OrderAftersaleListener listener = new OrderAftersaleListener(
            guard,
            orders,
            progress,
            ledger,
            mock(OrderCompletionService.class),
            events,
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(com.yuanyuan.fulfillment.api.FulfillmentApi.class));

    @BeforeEach
    void setUp() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(progress.lockOrder("S1")).thenReturn("S1");
        OrderItemRow item = new OrderItemRow();
        item.itemId = 11L;
        item.itemType = "GOODS";
        item.payAmount = new BigDecimal("10.00");
        item.quantity = BigDecimal.ONE;
        item.refundedAmount = BigDecimal.ZERO;
        item.refundedQuantity = BigDecimal.ZERO;
        when(orders.itemsOf("S1")).thenReturn(List.of(item));
        TradeOrderRow o = new TradeOrderRow();
        o.orderNo = "S1";
        o.parentOrderNo = "P1";
        o.sellerId = 1L;
        when(orders.requireOrder("S1")).thenReturn(o);
    }

    @Test
    void statusChangeLocksTheOrderBeforeWritingItems() {
        listener.on(statusChanged("REFUNDING"));
        InOrder order = inOrder(progress);
        order.verify(progress).lockOrder("S1");
        order.verify(progress).setItemAftersale(eq("S1"), anyList(), anyString(), any());
        order.verify(progress).setOrderAftersale(eq("S1"), anyString(), any());
    }

    @Test
    void refundLocksTheOrderBeforeTheLedgerAndItems() {
        when(ledger.record(eq("S1"), anyString(), anyString(), anyString(), anyList(), any()))
                .thenReturn(true);
        when(progress.addItemRefunded(eq(11L), any(), any(), any())).thenReturn(1);
        listener.on(refunded());
        InOrder order = inOrder(progress, ledger);
        order.verify(progress).lockOrder("S1");
        order.verify(ledger).record(eq("S1"), anyString(), anyString(), anyString(), anyList(), any());
        order.verify(progress).addItemRefunded(eq(11L), any(), any(), any());
    }

    @Test
    void refundRecordedEventFollowsTheItemUpdate() {
        // cn-#53：发票等需要“已退之后”子单的订阅方等这个事件，而不是与交易并行消费 AftersaleRefunded
        when(ledger.record(eq("S1"), anyString(), anyString(), anyString(), anyList(), any()))
                .thenReturn(true);
        when(progress.addItemRefunded(eq(11L), any(), any(), any())).thenReturn(1);
        listener.on(refunded());
        InOrder order = inOrder(progress, events);
        order.verify(progress).addItemRefunded(eq(11L), any(), any(), any());
        org.mockito.ArgumentCaptor<Object> sent = org.mockito.ArgumentCaptor.forClass(Object.class);
        order.verify(events, org.mockito.Mockito.atLeastOnce()).publishEvent(sent.capture());
        assertThat(sent.getAllValues())
                .filteredOn(com.yuanyuan.events.trade.OrderRefundRecorded.class::isInstance)
                .singleElement()
                .satisfies(ev -> {
                    var r = (com.yuanyuan.events.trade.OrderRefundRecorded) ev;
                    assertThat(r.bizNo()).isEqualTo("S1");
                    assertThat(r.parentOrderNo()).isEqualTo("P1");
                    assertThat(r.aftersaleNo()).isEqualTo("A1");
                    assertThat(r.refundNo()).isEqualTo("R1");
                });
    }

    @Test
    void duplicateLedgerEntryPublishesNothing() {
        when(ledger.record(eq("S1"), anyString(), anyString(), anyString(), anyList(), any()))
                .thenReturn(false);
        listener.on(refunded());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void missingOrderIsSkippedWithoutTouchingItems() {
        when(progress.lockOrder("S1")).thenReturn(null);
        listener.on(statusChanged("REFUNDING"));
        verify(progress, never()).setItemAftersale(anyString(), anyList(), anyString(), any());
    }

    private static AftersaleStatusChanged statusChanged(String to) {
        return new AftersaleStatusChanged(
                "e1",
                "A1",
                NOW,
                "A1",
                "S1",
                1L,
                1L,
                "RETURN_REFUND",
                "APPROVED",
                to,
                List.of(11L),
                null,
                null,
                null,
                null,
                "self.vsmall.2c",
                List.of());
    }

    private static AftersaleRefunded refunded() {
        return new AftersaleRefunded(
                "e2",
                "A1",
                NOW,
                "A1",
                "S1",
                "P1",
                1L,
                1L,
                "R1",
                Money.usd("10.00"),
                Money.zero(),
                Money.zero(),
                List.of(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                "BUYER",
                true,
                List.of(new RefundedItem(
                        11L,
                        1L,
                        1L,
                        "GOODS",
                        new Quantity(BigDecimal.ONE),
                        Money.usd("10.00"),
                        true,
                        List.of(new RefundSplitBrief(11L, "ITEM_PRICE", "", null, Money.usd("10.00"))))),
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }
}
