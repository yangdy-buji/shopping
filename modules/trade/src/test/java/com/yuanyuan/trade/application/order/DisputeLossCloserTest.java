package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryItemView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLineResult;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/** 拒付败诉后取消未出库子单（变更 iteration-4 #130）。 */
class DisputeLossCloserTest {

    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final OrderLines orders = mock(OrderLines.class);
    final OrderProgressMapper progress = mock(OrderProgressMapper.class);
    final DisputeShares shares = mock(DisputeShares.class);
    final FulfillmentApi fulfillment = mock(FulfillmentApi.class);
    final StockApi stock = mock(StockApi.class);
    final IdGenerator ids = mock(IdGenerator.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final DisputeLossCloser closer = new DisputeLossCloser(
            guard,
            orders,
            progress,
            shares,
            fulfillment,
            stock,
            ids,
            events,
            Clock.fixed(Instant.parse("2026-12-22T00:00:00Z"), ZoneOffset.UTC));
    final TradeOrderRow order = new TradeOrderRow();
    final OrderItemRow item = new OrderItemRow();

    @BeforeEach
    void setUp() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(ids.nextId()).thenReturn(42L);
        order.orderNo = "S1";
        order.parentOrderNo = "P1";
        order.status = "WAIT_SHIP";
        order.currency = "USD";
        order.userId = 7L;
        order.sellerId = 1L;
        order.payAmount = new BigDecimal("50.00");
        order.refundedAmount = BigDecimal.ZERO;
        order.taxAmount = BigDecimal.ZERO;
        order.regulatoryFeeAmount = BigDecimal.ZERO;
        order.paidAt = LocalDateTime.of(2026, 12, 21, 0, 0);
        item.itemId = 11L;
        item.orderNo = "S1";
        item.itemType = "GOODS";
        item.quantity = new BigDecimal("2");
        item.refundedQuantity = BigDecimal.ZERO;
        item.offerId = 5L;
        item.productId = 6L;
        item.unitPrice = new BigDecimal("25.00");
        item.payAmount = new BigDecimal("50.00");
        when(orders.ordersOf("P1")).thenReturn(List.of(order));
        when(orders.itemsOf("S1")).thenReturn(List.of(item));
        // 拒付额 50.00 全落在 S1（DisputeShares 按剩余额拆分，见 DisputeSharesTest）
        when(shares.parts(anyString(), any(), any()))
                .thenReturn(Map.of("S1", new DisputeSplit.Part("S1", Money.usd("50.00"), Money.usd("0.00"))));
    }

    static DisputeClosed closed(String outcome, String amount) {
        return new DisputeClosed(
                "e1", "DP1", Instant.EPOCH, "DP1", "PAY1", "P1", "TX1", outcome, Money.usd(amount), "self.vsmall.2c");
    }

    static DeliveryView delivery(DeliveryStatus status, String shipped) {
        return new DeliveryView(
                "D1",
                "S1",
                1L,
                9L,
                DeliveryBy.PLATFORM,
                "NORMAL",
                status,
                null,
                null,
                false,
                1,
                null,
                null,
                null,
                null,
                null,
                List.of(new DeliveryItemView(
                        11L, 5L, 6L, new Quantity(new BigDecimal("2")), new Quantity(new BigDecimal(shipped)))));
    }

    @Test
    void fullyChargedBackUnshippedOrderIsCanceled() {
        when(fulfillment.listDeliveries("S1")).thenReturn(List.of(delivery(DeliveryStatus.LABELED, "0")));
        when(fulfillment.interceptDelivery(any()))
                .thenReturn(new InterceptResultView(
                        false,
                        List.of(new InterceptLineResult(
                                11L, new Quantity(new BigDecimal("2")), new Quantity(new BigDecimal("2")), true, null)),
                        List.of("PK1")));
        when(progress.closeDisputeLost(eq("S1"), any())).thenReturn(1);

        closer.on(closed("LOST", "50.00"));

        ArgumentCaptor<InterceptCommand> cmd = ArgumentCaptor.forClass(InterceptCommand.class);
        verify(fulfillment).interceptDelivery(cmd.capture());
        assertThat(cmd.getValue().aftersaleNo()).isEqualTo("DL42");
        assertThat(cmd.getValue().lines()).singleElement().satisfies(l -> {
            assertThat(l.itemId()).isEqualTo(11L);
            assertThat(l.quantity().value()).isEqualByComparingTo("2");
        });
        verify(stock).releaseUnshipped("DP1:S1", "S1");
        ArgumentCaptor<Object> evt = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(evt.capture());
        OrderClosed oc = (OrderClosed) evt.getValue();
        assertThat(oc.reason()).isEqualTo("DISPUTE_LOST");
        assertThat(oc.wasPaid()).isTrue();
        assertThat(oc.bizNo()).isEqualTo("S1");
        verify(orders)
                .log(
                        eq("S1"),
                        eq("WAIT_SHIP"),
                        eq("CLOSED"),
                        eq("DISPUTE_LOST"),
                        eq("SYSTEM"),
                        any(),
                        eq("DP1"),
                        any());
    }

    @Test
    void wonOrDuplicateDoesNothing() {
        closer.on(closed("WON", "50.00"));
        when(guard.firstTime(anyString(), anyString())).thenReturn(false);
        closer.on(closed("LOST", "50.00"));
        verify(fulfillment, never()).listDeliveries(anyString());
        verify(progress, never()).closeDisputeLost(anyString(), any());
    }

    @Test
    void partialShippedOrInterceptFailureGoesToManual() {
        // 部分出库：不拦截、不关单
        when(fulfillment.listDeliveries("S1")).thenReturn(List.of(delivery(DeliveryStatus.PARTIALLY_SHIPPED, "1")));
        closer.on(closed("ACCEPTED", "50.00"));
        verify(fulfillment, never()).interceptDelivery(any());
        verify(progress, never()).closeDisputeLost(anyString(), any());
        verify(orders)
                .log(
                        eq("S1"),
                        eq("WAIT_SHIP"),
                        eq("WAIT_SHIP"),
                        eq("DISPUTE_LOST_MANUAL"),
                        eq("SYSTEM"),
                        any(),
                        eq("DP1:OUTBOUND"),
                        any());

        // 拦截失败（并发出库）：已拦截部分释放库存，不关单
        when(fulfillment.listDeliveries("S1")).thenReturn(List.of(delivery(DeliveryStatus.PENDING_LABEL, "0")));
        when(fulfillment.interceptDelivery(any()))
                .thenReturn(new InterceptResultView(
                        false,
                        List.of(new InterceptLineResult(
                                11L,
                                new Quantity(new BigDecimal("2")),
                                new Quantity(new BigDecimal("1")),
                                false,
                                "OUTBOUND")),
                        List.of()));
        closer.on(new DisputeClosed(
                "e2", "DP2", Instant.EPOCH, "DP2", "PAY1", "P1", "TX1", "LOST", Money.usd("50.00"), "self.vsmall.2c"));
        verify(stock).releaseUnshipped("DP2:S1", "S1");
        verify(progress, never()).closeDisputeLost(anyString(), any());
    }

    @Test
    void concurrentChangeRollsBack() {
        when(fulfillment.listDeliveries("S1")).thenReturn(List.of());
        when(progress.closeDisputeLost(eq("S1"), any())).thenReturn(0);
        assertThatThrownBy(() -> closer.on(closed("LOST", "50.00"))).isInstanceOf(IllegalStateException.class);
        verify(fulfillment, never()).interceptDelivery(any());
    }

    @Test
    void skipReasons() {
        DisputeSplit.Part full = new DisputeSplit.Part("S1", Money.usd("50.00"), Money.usd("0.00"));
        assertThat(DisputeLossCloser.skipReason(order, full)).isNull();
        assertThat(DisputeLossCloser.skipReason(order, new DisputeSplit.Part("S1", Money.usd("20.00"), Money.usd("0"))))
                .isEqualTo("PARTIAL_DISPUTE");
        assertThat(DisputeLossCloser.skipReason(order, null)).isEqualTo("PARTIAL_DISPUTE");
        order.refundedAmount = new BigDecimal("30.00");
        assertThat(DisputeLossCloser.skipReason(order, new DisputeSplit.Part("S1", Money.usd("20.00"), Money.usd("0"))))
                .isNull();
        order.aftersaleStatus = "IN_PROGRESS";
        assertThat(DisputeLossCloser.skipReason(order, full)).isEqualTo("AFTERSALE_IN_PROGRESS");
        order.outboundAt = LocalDateTime.of(2026, 12, 21, 1, 0);
        assertThat(DisputeLossCloser.skipReason(order, full)).isEqualTo("OUTBOUND");
        order.status = "SHIPPED";
        assertThat(DisputeLossCloser.skipReason(order, full)).isEqualTo("NOT_WAIT_SHIP");
        order.status = "CLOSED";
        assertThat(DisputeLossCloser.skipReason(order, full)).isEqualTo("CLOSED");
        assertThat(DisputeLossCloser.loss("WON")).isFalse();
        assertThat(DisputeLossCloser.loss("ACCEPTED")).isTrue();
    }
}
