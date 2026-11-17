package com.yuanyuan.trade.application.order;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.CancelRequestReason;
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 拒付事件乱序与欺诈预警转人工（变更 iteration-4 #41、#49）。 */
class OrderDisputeListenerTest {

    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final OrderLines orders = mock(OrderLines.class);
    final OrderDisputeMapper disputes = mock(OrderDisputeMapper.class);
    final OrderCompletionService completion = mock(OrderCompletionService.class);
    final OrderCancelService cancels = mock(OrderCancelService.class);
    final OrderDisputeListener listener = new OrderDisputeListener(
            guard,
            orders,
            disputes,
            completion,
            cancels,
            mock(TaxProvider.class),
            mock(TaxRecalcMapper.class),
            Clock.fixed(Instant.parse("2026-12-22T00:00:00Z"), ZoneOffset.UTC));
    final TradeOrderRow order = new TradeOrderRow();

    @BeforeEach
    void setUp() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        order.orderNo = "S1";
        order.parentOrderNo = "P1";
        order.status = "WAIT_SHIP";
        order.currency = "USD";
        order.payAmount = new BigDecimal("50.00");
        order.taxAmount = BigDecimal.ZERO;
        order.regulatoryFeeAmount = BigDecimal.ZERO;
        order.paidAt = LocalDateTime.of(2026, 12, 21, 0, 0);
        when(orders.ordersOf("P1")).thenReturn(List.of(order));
    }

    @Test
    void openedAfterClosedDoesNotLeaveHold() {
        listener.on(new DisputeClosed(
                "e1", "DP1", Instant.EPOCH, "DP1", "PAY1", "P1", "TX1", "WON", Money.usd("50.00"), "self.vsmall.2c"));
        verify(completion).resume("S1", AutoCompleteHoldReason.DISPUTE, "DP1", "SYSTEM");
        // 开立事件后到：台账行已存在（open 影响 0 行），不再写暂停
        when(disputes.open(eq("S1"), eq("DP1"), eq("P1"), eq("USD"), any())).thenReturn(0);
        listener.on(new DisputeOpened(
                "e2",
                "DP1",
                Instant.EPOCH,
                "DP1",
                "PAY1",
                "P1",
                "TX1",
                Money.usd("50.00"),
                "fraudulent",
                null,
                null,
                "self.vsmall.2c"));
        verify(completion, never()).pause(anyString(), any(), anyString(), anyString());
    }

    @Test
    void openedFirstWritesHold() {
        when(disputes.open(eq("S1"), eq("DP1"), eq("P1"), eq("USD"), any())).thenReturn(1);
        listener.on(new DisputeOpened(
                "e2",
                "DP1",
                Instant.EPOCH,
                "DP1",
                "PAY1",
                "P1",
                "TX1",
                Money.usd("50.00"),
                "fraudulent",
                null,
                null,
                "self.vsmall.2c"));
        verify(completion).pause("S1", AutoCompleteHoldReason.DISPUTE, "DP1", "SYSTEM");
    }

    @Test
    void fraudWarningGoesManualWhenDisputeOrAftersaleOpen() {
        when(disputes.countOpen("S1")).thenReturn(1);
        listener.on(new EarlyFraudWarningReceived(
                "e3", "w1", Instant.EPOCH, "PAY1", "P1", "TX1", "w1", "x", null, "self.vsmall.2c"));
        when(disputes.countOpen("S1")).thenReturn(0);
        order.aftersaleStatus = "IN_PROGRESS";
        listener.on(new EarlyFraudWarningReceived(
                "e4", "w2", Instant.EPOCH, "PAY1", "P1", "TX1", "w2", "x", null, "self.vsmall.2c"));
        verify(cancels, never()).requestSystemCancel(any(), any(), anyString());
        order.aftersaleStatus = null;
        listener.on(new EarlyFraudWarningReceived(
                "e5", "w3", Instant.EPOCH, "PAY1", "P1", "TX1", "w3", "x", null, "self.vsmall.2c"));
        verify(cancels).requestSystemCancel(eq(order), eq(CancelRequestReason.EARLY_FRAUD_WARNING), anyString());
    }
}
