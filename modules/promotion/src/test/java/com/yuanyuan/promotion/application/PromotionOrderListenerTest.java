package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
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
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.infrastructure.PromotionRefundMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PromotionOrderListenerTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    final PromotionCalcApi calc = mock(PromotionCalcApi.class);
    final PromotionCalcService service = mock(PromotionCalcService.class);
    final PromotionRefundMapper refunds = mock(PromotionRefundMapper.class);
    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final PromotionOrderListener listener =
            new PromotionOrderListener(calc, service, refunds, guard, Clock.fixed(NOW, ZoneOffset.UTC));

    static AftersaleRefunded refunded(String eventId) {
        RefundedItem goods = new RefundedItem(
                11L,
                1L,
                1L,
                "GOODS",
                Quantity.of(2),
                Money.usd("26.00"),
                true,
                List.of(
                        new RefundSplitBrief(11L, "ITEM_PRICE", "", null, Money.usd("30.00")),
                        new RefundSplitBrief(11L, "ORDER_PROMO", "5", "PLATFORM", Money.usd("-2.73")),
                        new RefundSplitBrief(11L, "COUPON", "7", "PLATFORM", Money.usd("-1.36")),
                        new RefundSplitBrief(11L, "COUPON", "", "PLATFORM", Money.usd("-0.01")),
                        new RefundSplitBrief(11L, "COUPON", "abc", null, Money.usd("-0.01"))));
        RefundedItem noQty = new RefundedItem(12L, 1L, 1L, "GIFT", null, Money.zero(), false, null);
        return new AftersaleRefunded(
                eventId,
                "AS1",
                NOW,
                "AS1",
                "S1",
                "P1",
                42L,
                1L,
                "R1",
                Money.usd("26.00"),
                Money.zero(),
                Money.zero(),
                List.of(new RefundSplitBrief(0L, "SHIPPING_PROMO", "8", "SELLER", Money.usd("-3.00"))),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                "BUYER",
                true,
                List.of(goods, noQty),
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }

    @Test
    void refundDerivesWholeOrderAndPromoSplits() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(service.hasUsage("P1")).thenReturn(true);
        when(refunds.goodsCount("P1")).thenReturn(1);
        when(refunds.remainingGoods("P1")).thenReturn(0);
        listener.on(refunded("e1"));
        ArgumentCaptor<PromotionCalcApi.RefundNotice> notice =
                ArgumentCaptor.forClass(PromotionCalcApi.RefundNotice.class);
        verify(calc).onRefund(notice.capture());
        assertThat(notice.getValue().wholeOrderFullyRefunded()).isTrue();
        assertThat(notice.getValue().refundedAllocations())
                .extracting(a -> a.kind() + ":" + a.refId() + ":" + a.amount().toPlainString())
                .containsExactly("ORDER_PROMO:5:2.73", "COUPON:7:1.36", "SHIPPING_PROMO:8:3.00");
        verify(refunds).addRefunded(eq(11L), eq(new BigDecimal("2")), any());

        // 还有未退完的 GOODS 行：不是整单退款
        when(refunds.remainingGoods("P1")).thenReturn(1);
        listener.on(refunded("e2"));
        verify(calc, org.mockito.Mockito.times(2)).onRefund(notice.capture());
        assertThat(notice.getValue().wholeOrderFullyRefunded()).isFalse();
    }

    @Test
    void refundWithoutUsageOrDuplicateIsSkipped() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(service.hasUsage("P1")).thenReturn(false);
        listener.on(refunded("e3"));
        when(guard.firstTime(eq("e4"), anyString())).thenReturn(false);
        listener.on(refunded("e4"));
        verify(calc, never()).onRefund(any());
    }

    @Test
    void paidRecordsLinesOnlyWithUsageAndClosedReleasesUnpaid() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(service.hasUsage("P1")).thenReturn(true);
        OrderPaid paid = new OrderPaid(
                "p1",
                "S1",
                NOW,
                "P1",
                1,
                42L,
                1L,
                FulfillmentType.PHYSICAL,
                "PAY1",
                "ch",
                Money.usd("10.00"),
                NOW,
                List.of(),
                List.of(new OrderLineBrief(
                        "S1",
                        11L,
                        "GOODS",
                        null,
                        1L,
                        1L,
                        "t",
                        null,
                        Quantity.ONE,
                        Money.usd("10.00"),
                        Money.usd("10.00"),
                        Map.of())),
                Money.usd("10.00"),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                false,
                true,
                true,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c");
        listener.on(paid);
        verify(calc).markUsed("P1");
        verify(refunds).insertItem(eq(11L), eq("P1"), eq("S1"), eq("GOODS"), any(), any());
        when(guard.firstTime(eq("p2"), anyString())).thenReturn(false);
        listener.on(new OrderPaid(
                "p2",
                "S1",
                NOW,
                "P1",
                1,
                42L,
                1L,
                FulfillmentType.PHYSICAL,
                "PAY1",
                "ch",
                Money.usd("10.00"),
                NOW,
                List.of(),
                List.of(),
                Money.usd("10.00"),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                false,
                true,
                true,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c"));
        verify(calc).markUsed("P1");

        OrderClosed closed = mock(OrderClosed.class);
        when(closed.eventId()).thenReturn("c1");
        when(closed.parentOrderNo()).thenReturn("P2");
        when(closed.wasPaid()).thenReturn(false);
        listener.on(closed);
        verify(calc).release("P2");
        assertThat(PromoKind.valueOf("SHIPPING_PROMO")).isNotNull();
    }

    /** 全局 review 2026-12-19 C-03：OrderPaid 的核销还没到时退款事件不处理、不记消费，抛错交重投。 */
    @Test
    void refundBeforeMarkUsedIsRetriedNotSkipped() {
        when(service.awaitingMarkUsed("P1")).thenReturn(true);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> listener.on(refunded("e-early")))
                .isInstanceOf(IllegalStateException.class);
        org.mockito.Mockito.verifyNoInteractions(guard, calc, refunds);
    }
}
