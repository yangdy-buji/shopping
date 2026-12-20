package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 拒付税务冲回从结案监听拆出（变更 iteration-4 #47 修订）：按剩余额冲回，渠道失败只重试本监听。 */
class DisputeTaxReverseListenerTest {

    final OrderLines orders = mock(OrderLines.class);
    final DisputeShares shares = mock(DisputeShares.class);
    final TaxProvider tax = mock(TaxProvider.class);
    final DisputeTaxReverseListener listener = new DisputeTaxReverseListener(
            orders,
            shares,
            new com.yuanyuan.trade.application.tax.PendingTaxReversals(
                    mock(com.yuanyuan.trade.infrastructure.TaxReversePendingMapper.class),
                    mock(TaxRecalcMapper.class),
                    tax,
                    key -> java.util.Optional.empty(),
                    () -> 1L,
                    java.time.Clock.systemUTC()));

    @BeforeEach
    void setUp() {
        TradeOrderRow o = new TradeOrderRow();
        o.orderNo = "S1";
        o.parentOrderNo = "P1";
        o.paidAt = LocalDateTime.of(2026, 12, 4, 0, 0);
        when(orders.ordersOf("P1")).thenReturn(List.of(o));
        OrderItemRow i1 = new OrderItemRow();
        i1.itemId = 11L;
        i1.lineKey = "L1";
        OrderItemRow i2 = new OrderItemRow();
        i2.itemId = 12L;
        i2.lineKey = "L2";
        when(orders.itemsOf("S1")).thenReturn(List.of(i1, i2));
        when(shares.refundable("S1")).thenReturn(DisputeSharesTest.view());
        when(shares.parts(eq("DP1"), any(), any()))
                .thenReturn(Map.of("S1", new DisputeSplit.Part("S1", Money.usd("134.47"), Money.usd("10.52"))));
    }

    static DisputeClosed closed(String outcome) {
        return new DisputeClosed(
                "e1", "DP1", Instant.EPOCH, "DP1", "PAY1", "P1", "TX1", outcome, Money.usd("134.47"), "self.vsmall.2c");
    }

    @Test
    @SuppressWarnings("unchecked")
    void reversesOnlyTheRemainingPerLine() {
        listener.on(closed("LOST"));
        ArgumentCaptor<List<TaxProvider.TaxReverseLine>> lines = ArgumentCaptor.forClass(List.class);
        verify(tax).reverse(eq("S1"), eq("DP1-1"), lines.capture());
        assertThat(lines.getValue())
                .extracting(TaxProvider.TaxReverseLine::lineRef)
                .containsExactlyInAnyOrder("L1", "L2", "SHIPPING:S1");
        TaxProvider.TaxReverseLine l1 = lines.getValue().stream()
                .filter(l -> l.lineRef().equals("L1"))
                .findFirst()
                .orElseThrow();
        assertThat(l1.taxAmount()).isEqualTo(Money.usd("6.27"));
    }

    @Test
    void wonDoesNothingAndChannelFailurePropagatesForRetry() {
        listener.on(closed("WON"));
        verify(tax, never()).reverse(anyString(), anyString(), any());
        doThrow(new IllegalStateException("tax engine down")).when(tax).reverse(anyString(), anyString(), any());
        assertThatThrownBy(() -> listener.on(closed("ACCEPTED"))).isInstanceOf(IllegalStateException.class);
    }
}
