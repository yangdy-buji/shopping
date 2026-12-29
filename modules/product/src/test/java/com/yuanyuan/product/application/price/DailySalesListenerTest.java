package com.yuanyuan.product.application.price;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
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
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.product.infrastructure.price.OfferDailySalesMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** 每日净销量（iteration-4 #338）：付款按洛杉矶业务日累加商品行，退款按退款日冲减，赠品不计，事件幂等。 */
class DailySalesListenerTest {

    OfferDailySalesMapper sales = mock(OfferDailySalesMapper.class);
    ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    DailySalesListener listener =
            new DailySalesListener(sales, guard, Clock.fixed(Instant.parse("2026-11-03T12:00:00Z"), ZoneOffset.UTC));

    static OrderLineBrief line(long offer, String type, int qty) {
        return new OrderLineBrief(
                "S1",
                offer,
                type,
                null,
                offer,
                1,
                "t",
                null,
                Quantity.of(qty),
                Money.usd("1"),
                Money.usd("1"),
                Map.of());
    }

    @Test
    void paidGoodsLinesCountOnTheLosAngelesBusinessDay() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        Money z = Money.zero();
        // 2026-11-03 06:00 UTC = 洛杉矶 11-02 22:00
        Instant paidAt = Instant.parse("2026-11-03T06:00:00Z");
        listener.on(new OrderPaid(
                "e1",
                "P1",
                paidAt,
                "P1",
                1,
                1,
                1,
                FulfillmentType.PHYSICAL,
                "pay",
                "ch",
                z,
                paidAt,
                List.of(),
                List.of(line(7, "GOODS", 2), line(7, "GOODS", 1), line(8, "GIFT", 1)),
                z,
                z,
                z,
                z,
                z,
                false,
                false,
                false,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c"));
        verify(sales)
                .add(eq(7L), eq(LocalDate.of(2026, 11, 2)), argThat(v -> v.compareTo(new BigDecimal("3")) == 0), any());
        verify(sales).syncPriceDaily(7L, LocalDate.of(2026, 11, 2));
        verify(sales, never()).add(eq(8L), any(), any(), any());
    }

    @Test
    void refundsSubtractAndDuplicatesAreIgnored() {
        when(guard.firstTime("e2", "product.dailySales.refunded")).thenReturn(true);
        Money z = Money.zero();
        AftersaleRefunded e = new AftersaleRefunded(
                "e2",
                "A1",
                Instant.parse("2026-11-03T20:00:00Z"),
                "A1",
                "S1",
                "P1",
                1,
                1,
                "R1",
                z,
                z,
                z,
                List.of(),
                z,
                z,
                z,
                "BUYER",
                true,
                List.of(new RefundedItem(1, 7, 1, "GOODS", Quantity.of(1), z, true, List.of())),
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
        listener.on(e);
        verify(sales)
                .add(
                        eq(7L),
                        eq(LocalDate.of(2026, 11, 3)),
                        argThat(v -> v.compareTo(new BigDecimal("-1")) == 0),
                        any());

        when(guard.firstTime("e3", "product.dailySales.paid")).thenReturn(false);
        listener.on(new OrderPaid(
                "e3",
                "P2",
                Instant.EPOCH,
                "P2",
                1,
                1,
                1,
                FulfillmentType.PHYSICAL,
                "pay",
                "ch",
                z,
                Instant.EPOCH,
                List.of(),
                List.of(line(9, "GOODS", 1)),
                z,
                z,
                z,
                z,
                z,
                false,
                false,
                false,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c"));
        verify(sales, never()).add(eq(9L), any(), any(), any());
        verify(sales, never()).syncPriceDaily(eq(9L), any());
        verify(sales, never()).add(anyLong(), eq(LocalDate.of(1969, 12, 31)), any(), any());
    }

    /** 付款后补标：先补回退款冲减，再扣付款累加（顺序反了会被“不低于 0”截断）。 */
    @Test
    void markingAPaidOrderAsTestReversesPaymentAndRefunds() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        Money z = Money.usd("0");
        Instant paidAt = Instant.parse("2026-11-03T20:00:00Z");
        listener.on(new OrderMarkedTest(
                "e9",
                "S1",
                paidAt,
                "P1",
                1,
                1,
                paidAt,
                List.of(line(7, "GOODS", 3), line(8, "GIFT", 1)),
                z,
                z,
                z,
                List.of(new OrderMarkedTest.Refund(
                        paidAt, z, List.of(new OrderMarkedTest.RefundedLine(7, 7, "GOODS", Quantity.of(2), z)))),
                true,
                "self.vsmall.2c"));
        InOrder order = inOrder(sales);
        order.verify(sales)
                .add(eq(7L), any(LocalDate.class), argThat(q -> q.compareTo(new BigDecimal("2")) == 0), any());
        order.verify(sales)
                .add(eq(7L), any(LocalDate.class), argThat(q -> q.compareTo(new BigDecimal("-3")) == 0), any());
        verify(sales, never()).add(eq(8L), any(), any(), any());
    }
}
